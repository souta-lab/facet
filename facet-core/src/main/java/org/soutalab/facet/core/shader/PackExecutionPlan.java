package org.soutalab.facet.core.shader;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Interface 2 (design V040-FINAL-PLAN section 2.3): a loaded pack's complete, pre-resolved frame
 * graph. The pack compiler builds exactly one plan per pack load; the frame executor then runs it
 * verbatim - every render target, the whole uniform layout and every pass with its barriers
 * precomputed - without consulting the GLSM-shaped machinery this replaces. A plan is immutable:
 * a pack reload builds a new one.
 * <p>
 * Targets are named ({@code shadowtex0}, {@code colortex0..15}, {@code depthtex0..2}, custom
 * textures) and the executor aliases them all into the HAL's {@code TransientAttachmentSlab} in one
 * allocation. Barriers are {@code synchronization2} masks, precomputed per pass edge.
 */
public record PackExecutionPlan(
        List<RenderTargetSpec> renderTargets,
        PackUniformLayout uniformLayout,
        List<OrderedPass> passes,
        List<CustomImageSpec> customImages,
        PackSkyWeatherDirectives skyWeatherDirectives,
        Map<String, RenderTargetSpec> targetsByName) {

    public PackExecutionPlan {
        renderTargets = List.copyOf(Objects.requireNonNull(renderTargets, "renderTargets"));
        Objects.requireNonNull(uniformLayout, "uniformLayout");
        passes = List.copyOf(Objects.requireNonNull(passes, "passes"));
        customImages = List.copyOf(Objects.requireNonNull(customImages, "customImages"));
        Objects.requireNonNull(skyWeatherDirectives, "skyWeatherDirectives");
        // targetsByName is a derived index, rebuilt here exactly once per plan so
        // callers pass null/Map.of(): first target wins, matching the semantics of
        // the linear findFirst scan this replaces (CPU lever C-2).
        Map<String, RenderTargetSpec> index = new LinkedHashMap<>();
        for (RenderTargetSpec target : renderTargets) {
            index.putIfAbsent(target.name(), target);
        }
        targetsByName = Collections.unmodifiableMap(index);
    }

    public PackExecutionPlan(
            List<RenderTargetSpec> renderTargets,
            PackUniformLayout uniformLayout,
            List<OrderedPass> passes,
            List<CustomImageSpec> customImages) {
        this(renderTargets, uniformLayout, passes, customImages,
                PackSkyWeatherDirectives.DEFAULTS, null);
    }

    public PackExecutionPlan(
            List<RenderTargetSpec> renderTargets,
            PackUniformLayout uniformLayout,
            List<OrderedPass> passes) {
        this(renderTargets, uniformLayout, passes, List.of());
    }

    public Optional<RenderTargetSpec> targetNamed(String name) {
        return Optional.ofNullable(targetsByName.get(name));
    }

    /**
     * One named render target of the plan.
     *
     * <p>Sizing is per-axis: {@code sizeScale} / {@code sizeScaleY} scale the view extent,
     * and a positive {@code fixedWidth} / {@code fixedHeight} pins that axis to an absolute
     * pixel extent instead (the pack's {@code size.buffer.*} directive in its two forms).
     * {@code clear} is the pack's per-target clear directive ({@code colortexNClear}):
     * a clearing target is cleared on its first write of each frame; a non-clearing
     * target is loaded after its first-ever write, so history buffers survive frames.
     * {@code mipmapEnabled} asks for a full mip chain, generated after writes and
     * before sampled reads (the pack's {@code colortexNMipmapEnabled} directive).
     * {@code clearColorFromFog} marks the one dynamic clear colour: the Iris
     * default for {@code colortex0} when the pack declares no clear colour of
     * its own - the target clears to the frame's fog colour at alpha 1.0,
     * resolved per frame through {@link #resolvedClearColor(float, float, float)};
     * the stored {@code clearColor} is then unused.
     * {@code nearestFilter} asks for nearest instead of linear filtering when the
     * target is sampled (the pack's per-buffer {@code *Nearest} directives; only
     * the shadow buffers carry such directives today).
     * {@code hardwareFiltering} is the shadow depth targets' sampling form (the
     * pack's {@code shadowHardwareFiltering} directive, already resolved against
     * the undeclared default by the compiler): a comparison sampler bound for
     * the target filters in hardware (linear) when true and takes a single
     * nearest comparison when false. It is only read for
     * {@link Kind#SHADOW_MAP} targets sampled through a shadow sampler; every
     * other target carries true and never consults it.
     */
    public record RenderTargetSpec(
            String name,
            Kind kind,
            int format,
            float sizeScale,
            boolean pingPong,
            float[] clearColor,
            boolean clear,
            boolean mipmapEnabled,
            float sizeScaleY,
            int fixedWidth,
            int fixedHeight,
            boolean clearColorFromFog,
            boolean nearestFilter,
            boolean hardwareFiltering) {

        public RenderTargetSpec {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(kind, "kind");
            if (sizeScale <= 0.0f) {
                throw new IllegalArgumentException("sizeScale must be positive: " + sizeScale);
            }
            if (sizeScaleY <= 0.0f) {
                throw new IllegalArgumentException("sizeScaleY must be positive: " + sizeScaleY);
            }
            if (fixedWidth < 0 || fixedHeight < 0) {
                throw new IllegalArgumentException("fixed extent must not be negative: "
                        + fixedWidth + "x" + fixedHeight);
            }
            clearColor = clearColor == null ? new float[4] : checkedClearColor(clearColor);
        }

        /** The pre-directive shape: clears every frame, no mip chain, uniform scale. */
        public RenderTargetSpec(
                String name, Kind kind, int format, float sizeScale, boolean pingPong,
                float[] clearColor) {
            this(name, kind, format, sizeScale, pingPong, clearColor,
                    true, false, sizeScale, 0, 0, false, false, true);
        }

        private static float[] checkedClearColor(float[] clearColor) {
            if (clearColor.length != 4) {
                throw new IllegalArgumentException("clearColor must be RGBA (4 floats)");
            }
            return clearColor.clone();
        }

        @Override
        public float[] clearColor() {
            return clearColor.clone();
        }

        /**
         * The colour this target actually clears with, given the frame's fog
         * colour: a fog-cleared target resolves to the fog RGB at alpha 1.0
         * (the Iris default for {@code colortex0}); every other target
         * resolves to its stored clear colour.
         */
        public float[] resolvedClearColor(float fogRed, float fogGreen, float fogBlue) {
            if (clearColorFromFog) {
                return new float[]{fogRed, fogGreen, fogBlue, 1.0f};
            }
            return clearColor();
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof RenderTargetSpec spec)) {
                return false;
            }
            return format == spec.format && pingPong == spec.pingPong
                    && clear == spec.clear && mipmapEnabled == spec.mipmapEnabled
                    && nearestFilter == spec.nearestFilter
                    && hardwareFiltering == spec.hardwareFiltering
                    && Float.compare(sizeScale, spec.sizeScale) == 0
                    && Float.compare(sizeScaleY, spec.sizeScaleY) == 0
                    && fixedWidth == spec.fixedWidth && fixedHeight == spec.fixedHeight
                    && clearColorFromFog == spec.clearColorFromFog
                    && name.equals(spec.name) && kind == spec.kind
                    && Arrays.equals(clearColor, spec.clearColor);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(name, kind, format, sizeScale, pingPong,
                    clear, mipmapEnabled, sizeScaleY, fixedWidth, fixedHeight,
                    clearColorFromFog, nearestFilter, hardwareFiltering);
            return 31 * result + Arrays.hashCode(clearColor);
        }

        public enum Kind {
            SHADOW_MAP,
            SHADOW_COLOR,
            COLOR_TEXTURE,
            DEPTH_TEXTURE,
            CUSTOM_TEXTURE
        }
    }

    /**
     * One custom image of the pack (the {@code image.*} directives): a storage-first image
     * the pack's compute and graphics programs address by {@code name} (their sampler /
     * image uniform name is {@code samplerName}). Extents are absolute pixels, or scaled
     * by the view extent when the matching {@code relative*} component is positive.
     * {@code dimensionality} is the directive's declared target: a one-extent directive
     * is a 1D image even though its height and depth are both 1, and a three-extent
     * directive is a 3D image whose {@code depth} is its third extent. {@code clear}
     * asks for a zero clear when the image is (re)created.
     * <p>
     * {@code samplerName} may be {@code null}: the directive grammar spells an
     * unaddressable image's sampler as {@code none} / {@code null}, and the parser
     * normalises those spellings to null. Such an image is still a declared resource
     * (the executor creates it), but no program can address it by name.
     */
    public record CustomImageSpec(
            String name,
            String samplerName,
            int format,
            int width,
            int height,
            int depth,
            boolean clear,
            float relativeWidth,
            float relativeHeight,
            Dimensionality dimensionality) {

        /** The directive's declared image target. */
        public enum Dimensionality {
            ONE,
            TWO,
            THREE
        }

        public CustomImageSpec {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(dimensionality, "dimensionality");
            if (relativeWidth < 0.0f || relativeHeight < 0.0f) {
                throw new IllegalArgumentException("relative extent must not be negative: "
                        + relativeWidth + "x" + relativeHeight);
            }
            // Each axis is sized either absolutely (positive extent) or
            // relatively (positive scale of the view extent); a relative
            // image carries a zero absolute extent on that axis.
            if (depth <= 0
                    || (width <= 0 && relativeWidth <= 0.0f)
                    || (height <= 0 && relativeHeight <= 0.0f)) {
                throw new IllegalArgumentException("custom image extent must be positive: "
                        + width + "x" + height + "x" + depth
                        + " (relative " + relativeWidth + "x" + relativeHeight + ")");
            }
            if (dimensionality == Dimensionality.ONE && depth != 1) {
                throw new IllegalArgumentException("a 1D custom image has depth 1: " + depth);
            }
            if (dimensionality == Dimensionality.TWO && depth != 1) {
                throw new IllegalArgumentException("a 2D custom image has depth 1: " + depth);
            }
        }

        /** The pre-dimensionality shape: the target inferred from the depth alone. */
        public CustomImageSpec(
                String name, String samplerName, int format, int width, int height,
                int depth, boolean clear, float relativeWidth, float relativeHeight) {
            this(name, samplerName, format, width, height, depth, clear,
                    relativeWidth, relativeHeight,
                    depth > 1 ? Dimensionality.THREE : Dimensionality.TWO);
        }
    }

    /**
     * Upsample filter used to reconstruct a full-resolution target from a half-resolution
     * fullscreen pass output (RenderGraph-selected low-frequency passes).
     */
    public enum UpsampleMode {
        /** Hardware bilinear upsample (non-depth-aligned auxiliary targets such as bloom tile atlases). */
        BILINEAR,
        /** 2x2 depth-guided bilateral upsample using full-res {@code depthtex0} (SSAO, volumetric light, fog). */
        DEPTH_BILATERAL,
        /**
         * 3x3 depth-weighted local-linear color-guided upsample using full-res {@code depthtex0}
         * and pre-pass {@code colortex0} (preserves native full-res texture detail for volumetric
         * shadow-raymarching passes that read and write {@code colortex0}).
         */
        DEPTH_COLOR_GUIDED
    }

    /**
     * RenderGraph-derived half-resolution execution plan for a single fullscreen pass.
     *
     * @param scale           execution resolution scale (currently {@code 0.5f})
     * @param outputUpsamples upsample filter per output target name
     * @param fragCoordScaled true when the pass's fragment shader reads {@code gl_FragCoord} and
     *                        was compiled with the {@code facet_fragCoordScaleBias} push constant
     * @param tier            1 = pure auxiliary low-frequency pass; 2 = volumetric shadow-raymarching pass
     * @param reason          human-readable RenderGraph classification reason for diagnostics
     */
    public record HalfResPassPlan(
            float scale,
            Map<String, UpsampleMode> outputUpsamples,
            boolean fragCoordScaled,
            int tier,
            String reason) {

        public static final float DEFAULT_SCALE = 0.5f;

        public HalfResPassPlan {
            if (!(scale > 0.0f && scale < 1.0f)) {
                throw new IllegalArgumentException("half-res scale must be in (0, 1): " + scale);
            }
            outputUpsamples = Map.copyOf(Objects.requireNonNull(outputUpsamples, "outputUpsamples"));
            reason = Objects.requireNonNull(reason, "reason");
        }
    }

    /**
     * A fullscreen pass' viewport inside its targets (the pack's {@code scale.*}
     * directive): the pass renders into the sub-rectangle of its targets whose size is
     * the targets' extent times {@code scale}, positioned at the fractional offset.
     */
    public record PassViewport(float scale, float offsetX, float offsetY) {

        public static final PassViewport FULL = new PassViewport(1.0f, 0.0f, 0.0f);

        public PassViewport {
            if (scale <= 0.0f) {
                throw new IllegalArgumentException("viewport scale must be positive: " + scale);
            }
        }

        public boolean isFull() {
            return scale == 1.0f && offsetX == 0.0f && offsetY == 0.0f;
        }
    }

    /**
     * The pack's single uniform block layout: the built-in uniforms and the pack's custom
     * ({@code stareval}) uniforms packed into one std140 block, written once per frame through a
     * {@code MemorySegment} (see {@code TerrainPackProgramSet.updateFrameUniforms}).
     */
    public record PackUniformLayout(List<UniformField> fields, int blockSizeBytes,
                                    Map<String, UniformField> fieldsByName) {

        public PackUniformLayout {
            fields = List.copyOf(Objects.requireNonNull(fields, "fields"));
            if (blockSizeBytes < 0) {
                throw new IllegalArgumentException("blockSizeBytes must not be negative");
            }
            // fieldsByName is a derived index, rebuilt here exactly once per
            // layout so callers pass null/Map.of(): first field wins, matching
            // the semantics of the linear findFirst scan this replaces (the
            // layout is frame-invariant, but fieldNamed runs per frame).
            Map<String, UniformField> index = new LinkedHashMap<>();
            for (UniformField field : fields) {
                index.putIfAbsent(field.name(), field);
            }
            fieldsByName = Collections.unmodifiableMap(index);
        }

        public PackUniformLayout(List<UniformField> fields, int blockSizeBytes) {
            this(fields, blockSizeBytes, null);
        }

        public Optional<UniformField> fieldNamed(String name) {
            return Optional.ofNullable(fieldsByName.get(name));
        }

        /**
         * One field of the block. {@code arrayLength} follows the lowering's
         * std140 convention: 0 is a scalar field, a positive value is an
         * array of that many elements (so a harvested {@code vec4 x[8]} and
         * even a one-element array declaration carry their length here -
         * the block re-emission and the reproducibility check both need the
         * array geometry, which differs from the scalar's).
         */
        public record UniformField(String name, UniformType type, int offsetBytes, int sizeBytes,
                                   int arrayLength) {
            public UniformField {
                Objects.requireNonNull(name, "name");
                Objects.requireNonNull(type, "type");
                if (offsetBytes < 0 || sizeBytes <= 0) {
                    throw new IllegalArgumentException("field extent must be positive");
                }
                if (arrayLength < 0) {
                    throw new IllegalArgumentException("arrayLength must not be negative");
                }
            }

            /** A scalar field. */
            public UniformField(String name, UniformType type, int offsetBytes, int sizeBytes) {
                this(name, type, offsetBytes, sizeBytes, 0);
            }
        }

        public enum UniformType {
            FLOAT, INT, UINT,
            VEC2, VEC3, VEC4,
            IVEC2, IVEC3, IVEC4,
            MAT2, MAT3, MAT4,
            DOUBLE, DVEC2, DVEC3, DVEC4,
            MAT2X3, MAT2X4, MAT3X2, MAT3X4, MAT4X2, MAT4X3,
            DMAT2, DMAT3, DMAT4,
            DMAT2X3, DMAT2X4, DMAT3X2, DMAT3X4, DMAT4X2, DMAT4X3
        }
    }

    /**
     * A precomputed {@code synchronization2} barrier for one pass edge: pipeline stage and access
     * masks (64-bit, {@code VkPipelineStageFlags2} / {@code VkAccessFlags2} values carried opaquely).
     */
    public record BarrierSpec(long srcStageMask, long srcAccessMask, long dstStageMask, long dstAccessMask) {
        public static final BarrierSpec NONE = new BarrierSpec(0L, 0L, 0L, 0L);
    }

    /**
     * One pass of the plan, fully resolved: its program (absent for pure copy/clear passes), the
     * target names it reads and writes, and the barrier that must precede it. The ten record
     * kinds are the closed pass vocabulary of the design's D+ executor template (P0..P5).
     *
     * <p>The fullscreen pass kinds (prepare / deferred / composite / final) also carry the
     * program's blend state, composed from its {@code blend.*} directives in its own
     * draw-buffer order. A {@code null} blend state means no state was composed (the
     * convenience constructors' default); the pipeline factory then applies its opaque
     * default, which is exactly the pre-wiring behaviour. The pack compiler always
     * composes a state, so a compiled plan never carries {@code null} here.
     */
    public sealed interface OrderedPass {

        String name();

        Optional<SpirvModuleBundle> program();

        List<String> inputTargets();

        List<String> outputTargets();

        BarrierSpec barrier();

        /**
         * The targets this pass' own program declares mipmapped
         * ({@code colortexNMipmapEnabled} in <em>its</em> directives), resolved to
         * target names. The executor generates a target's mip chain for a sampled
         * read only when the reading pass asks for it (C-1a): the plan's
         * per-target {@link RenderTargetSpec#mipmapEnabled()} stays the union the
         * pack declared anywhere, because that is what the chain's allocation is
         * sized from, but the chain is <em>refreshed</em> only for the readers that
         * can sample it. A non-requesting pass binds a level-0-only sampler
         * instead, so it never touches a stale chain. Pass kinds that never
         * sample a mip chain carry the empty list.
         */
        default List<String> mipmappedInputs() {
            return List.of();
        }

        /**
         * Colour output targets proven dead by {@link PackPlanOptimizer} (never read by
         * any later pass, or provably overwritten before the next read, and not a
         * cross-frame history buffer). The executor drops these attachments to
         * {@code VK_NULL_HANDLE} with {@code DONT_CARE/DONT_CARE} load/store ops and
         * skips transitioning or flipping them while preserving pipeline format
         * compatibility.
         */
        default List<String> deadOutputs() {
            return List.of();
        }

        /** The frame-graph position a compute pass belongs to. */
        enum ComputeStage {
            /**
             * The pack's {@code setup} programs: they initialise the state every
             * other pass consumes, so they head the plan, but they are not frame
             * work - the executor dispatches them on the first frame it records
             * for a plan and again whenever the frame extent changes, and skips
             * them on every other frame (the load-time execution the pack format
             * specifies, expressed in plan shape).
             */
            SETUP,
            /** Before every other pass (the template's {@code begin} programs). */
            BEGIN,
            /** After the shadow rendering stage (the template's {@code shadowcomp} programs). */
            SHADOW,
            /** After its prepare pass. */
            PREPARE,
            /** After its deferred pass. */
            DEFERRED,
            /** After its composite pass. */
            COMPOSITE,
            /** After the final pass. */
            FINAL
        }

        /**
         * How one compute pass' dispatch group counts are derived when it executes -
         * the resolved form of the pack's {@code workGroups} / {@code workGroupsRender}
         * const directives. An indirect pointer, when the pack declares one for the
         * program, still decides the dispatch on the GPU and supersedes this shape.
         */
        sealed interface ComputeDispatch {

            /**
             * The {@code workGroups} directive's exact group counts, dispatched
             * verbatim (each axis clamped to at least one group at dispatch time:
             * a zero-group dispatch is not a legal Vulkan command).
             */
            record Absolute(int groupsX, int groupsY, int groupsZ) implements ComputeDispatch {
                public Absolute {
                    if (groupsX < 0 || groupsY < 0 || groupsZ < 0) {
                        throw new IllegalArgumentException(
                                "work group counts must not be negative: "
                                        + groupsX + ", " + groupsY + ", " + groupsZ);
                    }
                }
            }

            /**
             * The {@code workGroupsRender} directive's fractions of the pass extent:
             * the group counts cover {@code extent * scale} at the shader's local
             * size, one group deep.
             */
            record Relative(float scaleX, float scaleY) implements ComputeDispatch {
                public Relative {
                    if (!Float.isFinite(scaleX) || !Float.isFinite(scaleY)
                            || !(scaleX > 0.0f) || !(scaleY > 0.0f)) {
                        throw new IllegalArgumentException(
                                "workGroupsRender scales must be finite and positive: " + scaleX + ", " + scaleY);
                    }
                }
            }

            /** No directive: the group counts cover the pass extent at the shader's local size, one group deep. */
            record Cover() implements ComputeDispatch {
            }
        }

        /**
         * One compute pass of the frame graph. The pass list's order is the execution
         * order; {@code stage} names the graph position the pass was compiled for, which
         * selects its uniform slice. Input targets are the render targets the program
         * samples or reads; output targets are the render targets it writes through
         * storage images (custom images are executor resources, not plan targets, and
         * never appear in either list). {@code dispatch} is the resolved shape of the
         * program's work-group directives.
         */
        record ComputePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                           List<String> outputTargets, BarrierSpec barrier,
                           ComputeStage stage, ComputeDispatch dispatch) implements OrderedPass {
            public ComputePass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(stage, "stage");
                Objects.requireNonNull(dispatch, "dispatch");
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }
        }

        /**
         * The shadow rendering stage: the terrain kinds it draws, in order, plus the shadow
         * entities. The terrain kinds already carry the pack's terrain / translucent shadow
         * directives (a kind the pack turned off is simply absent); {@code renderEntities},
         * {@code renderBlockEntities} and {@code renderPlayer} carry its entity /
         * block-entity / player shadow directives for the stage's Lane 2 window, whose
         * casters are captured draws the plan cannot enumerate - a caster kind the pack
         * turned off is consumed as skipped under {@code DISABLED_BY_DIRECTIVE} instead
         * of drawn. Unlike the two entity flags, {@code renderPlayer} defaults to the
         * grammar's own default: the player is not a shadow caster unless the pack's
         * {@code shadowPlayer} directive says so. {@code culling} carries the pack's
         * shadow-pass culling directives (the {@code shadow.culling} mode, the {@code
         * frustum.culling} switch and the reversed mode's safe-zone radius) to the
         * terrain culling seat.
         * <p>
         * The last three components carry the pack's shadow distance multipliers
         * ({@code shadowDistanceRenderMul} / {@code entityShadowDistanceMul}, issue #442):
         * the raw retained values, resolved against the frame's base shadow distance by
         * {@link #terrainCullDistance(float)} and {@link #entityCullDistance(float)} at the
         * consumption seats. The terrain multiplier's undeclared state is the directives'
         * own sentinel ({@code distanceRenderMulExplicit == false}, value -1): no distance
         * culling at all - which is NOT the same state as a declared 1.0 (cull at exactly
         * the base distance). The entity multiplier's undeclared state is its neutral 1.0.
         */
        record ShadowPass(String name, List<TerrainPassKind> terrainKinds, List<String> inputTargets,
                          List<String> outputTargets, BarrierSpec barrier,
                          boolean renderEntities, boolean renderBlockEntities,
                         float distanceRenderMul, boolean distanceRenderMulExplicit,
                         float entityShadowDistanceMul,
                         boolean renderPlayer, ShadowCulling culling) implements OrderedPass {
            public ShadowPass {
                name = requireName(name);
                terrainKinds = List.copyOf(terrainKinds);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(culling, "culling");
            }

            /** The pre-directive shape: every caster kind renders, no distance culling, culling at its defaults. */
            public ShadowPass(String name, List<TerrainPassKind> terrainKinds,
                              List<String> inputTargets, List<String> outputTargets,
                              BarrierSpec barrier) {
                this(name, terrainKinds, inputTargets, outputTargets, barrier, true, true,
                        -1.0f, false, 1.0f, false, ShadowCulling.DEFAULTS);
            }

            /** The directive shape without distance multipliers: no distance culling. */
            public ShadowPass(String name, List<TerrainPassKind> terrainKinds,
                              List<String> inputTargets, List<String> outputTargets,
                              BarrierSpec barrier, boolean renderEntities,
                              boolean renderBlockEntities) {
                this(name, terrainKinds, inputTargets, outputTargets, barrier,
                        renderEntities, renderBlockEntities, -1.0f, false, 1.0f,
                        false, ShadowCulling.DEFAULTS);
            }

            /** The distance shape without the player gate: multipliers as given, culling at its defaults. */
            public ShadowPass(String name, List<TerrainPassKind> terrainKinds,
                              List<String> inputTargets, List<String> outputTargets,
                              BarrierSpec barrier, boolean renderEntities,
                              boolean renderBlockEntities, float distanceRenderMul,
                              boolean distanceRenderMulExplicit, float entityShadowDistanceMul) {
                this(name, terrainKinds, inputTargets, outputTargets, barrier,
                        renderEntities, renderBlockEntities, distanceRenderMul,
                        distanceRenderMulExplicit, entityShadowDistanceMul,
                        false, ShadowCulling.DEFAULTS);
            }

            /**
             * The terrain shadow cull distance for one frame: the base shadow distance
             * scaled by {@code shadowDistanceRenderMul}, or a negative value when the
             * gate is off. The gate is on only when the pack declared the multiplier
             * with a positive value (the directives' own rule: a nonzero value enables
             * distance culling; undeclared is the -1 sentinel and culls nothing).
             */
            public float terrainCullDistance(float baseDistance) {
                return distanceRenderMulExplicit && distanceRenderMul > 0.0f
                        ? baseDistance * distanceRenderMul
                        : -1.0f;
            }

            /**
             * The entity shadow cull distance for one frame: the base shadow distance
             * scaled by {@code entityShadowDistanceMul}, or a negative value when the
             * gate is off. The multiplier's neutral value (1.0, declared or not) is
             * the off state, so an undeclared pack keeps the pre-directive behaviour
             * of no entity distance culling at all.
             */
            public float entityCullDistance(float baseDistance) {
                return entityShadowDistanceMul != 1.0f
                        ? baseDistance * entityShadowDistanceMul
                        : -1.0f;
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.empty();
            }
        }

        /**
         * A fullscreen begin pass at the head of the frame, ahead of its own compute
         * companions and of the shadow stage: the pack's {@code begin} programs prime
         * the colour targets the rest of the frame consumes.
         */
        record BeginPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                         List<String> outputTargets, BarrierSpec barrier,
                         List<String> flipTargets, PassViewport viewport,
                         List<String> deadOutputs) implements OrderedPass {
            public BeginPass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                flipTargets = List.copyOf(flipTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(viewport, "viewport");
                deadOutputs = deadOutputs == null ? List.of() : List.copyOf(deadOutputs);
            }

            public BeginPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             List<String> outputTargets, BarrierSpec barrier,
                             List<String> flipTargets, PassViewport viewport) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, List.of());
            }

            public BeginPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             List<String> outputTargets, BarrierSpec barrier,
                             List<String> flipTargets) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        PassViewport.FULL, List.of());
            }

            public BeginPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             List<String> outputTargets, BarrierSpec barrier) {
                this(name, spirv, inputTargets, outputTargets, barrier, outputTargets);
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }
        }

        /**
         * A fullscreen shadow-composite pass: one of the pack's {@code shadowcomp}
         * graphics programs, running after the shadow rendering stage (when the pack
         * has one) and ahead of its own compute companions. Its draw targets live in
         * the shadow colour namespace ({@code shadowcolor<i>}). The program group is
         * independent of the shadow graphics program: a pack may ship shadowcomp
         * programs without a shadow pass.
         */
        record ShadowCompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                   List<String> outputTargets, BarrierSpec barrier,
                                   List<String> flipTargets, PassViewport viewport,
                                   List<String> deadOutputs) implements OrderedPass {
            public ShadowCompositePass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                flipTargets = List.copyOf(flipTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(viewport, "viewport");
                deadOutputs = deadOutputs == null ? List.of() : List.copyOf(deadOutputs);
            }

            public ShadowCompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                       List<String> outputTargets, BarrierSpec barrier,
                                       List<String> flipTargets, PassViewport viewport) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, List.of());
            }

            public ShadowCompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                       List<String> outputTargets, BarrierSpec barrier,
                                       List<String> flipTargets) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        PassViewport.FULL, List.of());
            }

            public ShadowCompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                       List<String> outputTargets, BarrierSpec barrier) {
                this(name, spirv, inputTargets, outputTargets, barrier, outputTargets);
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }
        }

        /** A fullscreen prepare pass ahead of the G-buffer stage. */
        record PreparePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                           List<String> outputTargets, BarrierSpec barrier,
                           List<String> flipTargets, PassViewport viewport,
                           BlendStateSpec blendSpec, List<String> deadOutputs) implements OrderedPass {
            public PreparePass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                flipTargets = List.copyOf(flipTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(viewport, "viewport");
                deadOutputs = deadOutputs == null ? List.of() : List.copyOf(deadOutputs);
            }

            public PreparePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                               List<String> outputTargets, BarrierSpec barrier,
                               List<String> flipTargets, PassViewport viewport,
                               BlendStateSpec blendSpec) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, blendSpec, List.of());
            }

            public PreparePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier,
                                List<String> flipTargets, PassViewport viewport) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, null);
            }

            public PreparePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier,
                                List<String> flipTargets) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        PassViewport.FULL);
            }

            public PreparePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier) {
                this(name, spirv, inputTargets, outputTargets, barrier, outputTargets);
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }
        }

        /**
         * One half of the G-buffer stage. The Iris/OptiFine canonical order splits the stage
         * in two at the deferred passes: the opaque half ({@code translucent == false}, the
         * solid/cutout terrain kinds, the sky and the entity windows) runs first, then the
         * {@code depthtex0 -> depthtex1} copy and the deferred passes, then the translucent
         * half ({@code translucent == true}, the translucent terrain kind and the
         * weather/particle tail window) draws over the lit opaque scene. Both halves
         * declare the same input/output target lists - the stage's attachment scope is one
         * contract; only the terrain kinds and the window set differ per half. The hand is
         * not part of either half: it draws in its own {@link HandPass} after the
         * {@code depthtex0 -> depthtex2} snapshot, so the snapshot carries the
         * hand-free depth the Iris semantics define for {@code depthtex2}.
         */
        record GBufferPass(String name, List<TerrainPassKind> terrainKinds, List<String> inputTargets,
                           List<String> outputTargets, BarrierSpec barrier,
                           boolean translucent) implements OrderedPass {
            public GBufferPass {
                name = requireName(name);
                terrainKinds = List.copyOf(terrainKinds);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                Objects.requireNonNull(barrier, "barrier");
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.empty();
            }
        }

        /**
         * The hand window, seated after the {@code depthtex0 -> depthtex2} snapshot and
         * ahead of the composite passes. Iris defines {@code depthtex2} as the scene depth
         * before the hand is drawn, so the hand cannot ride inside the translucent
         * G-buffer half (whose draws the snapshot must include); it accumulates over the
         * same attachment scope instead, in its own pass. The input list is the hand
         * program's own sampled targets (not the G-buffer stage's union), so the
         * executor's feedback isolation engages exactly for the targets the hand itself
         * samples; every other output is written on its read image, over the translucent
         * half's result. Carries no program of its own - the draws are the Lane 2
         * window's, under the {@code gbuffers_hand} catalog program.
         */
        record HandPass(String name, List<String> inputTargets, List<String> outputTargets,
                        BarrierSpec barrier, boolean depthEchoToDepthtex1) implements OrderedPass {
            public HandPass(String name, List<String> inputTargets, List<String> outputTargets,
                            BarrierSpec barrier) {
                this(name, inputTargets, outputTargets, barrier, false);
            }

            public HandPass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                Objects.requireNonNull(barrier, "barrier");
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.empty();
            }
        }

        /**
         * A whole-image copy of one target into another (the {@code depthtex0 -> depthtex1}
         * snapshot ahead of the deferred passes). Carries no program; the executor performs
         * the copy through the attachment tracker's own transitions, so the barrier is
         * ordinarily {@link BarrierSpec#NONE}. {@code depthtex2} has no copy of its own:
         * its snapshot point is depthtex1's, so the name aliases depthtex1's image in the
         * attachment tracker (P0-2). The depth textures' semantics are
         * canonical for depth textures.
         */
        record DepthCopyPass(String name, String sourceTarget, String destinationTarget,
                             BarrierSpec barrier) implements OrderedPass {
            public DepthCopyPass {
                name = requireName(name);
                Objects.requireNonNull(sourceTarget, "sourceTarget");
                Objects.requireNonNull(destinationTarget, "destinationTarget");
                Objects.requireNonNull(barrier, "barrier");
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.empty();
            }

            @Override
            public List<String> inputTargets() {
                return List.of(sourceTarget);
            }

            @Override
            public List<String> outputTargets() {
                return List.of(destinationTarget);
            }
        }

        /** A deferred lighting pass over the G-buffers. */
        record DeferredPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                            List<String> outputTargets, BarrierSpec barrier,
                            List<String> flipTargets, PassViewport viewport,
                            BlendStateSpec blendSpec, List<String> mipmappedInputs,
                            HalfResPassPlan halfResPlan, List<String> deadOutputs)
                implements OrderedPass {
            public DeferredPass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                flipTargets = List.copyOf(flipTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(viewport, "viewport");
                mipmappedInputs = mipmappedInputs == null ? List.of() : List.copyOf(mipmappedInputs);
                deadOutputs = deadOutputs == null ? List.of() : List.copyOf(deadOutputs);
            }

            public DeferredPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier,
                                List<String> flipTargets, PassViewport viewport,
                                BlendStateSpec blendSpec, List<String> mipmappedInputs) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, blendSpec, mipmappedInputs, null, List.of());
            }

            public DeferredPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier,
                                List<String> flipTargets, PassViewport viewport,
                                BlendStateSpec blendSpec) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, blendSpec, List.of(), null, List.of());
            }

            public DeferredPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier,
                                List<String> flipTargets, PassViewport viewport) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, null, List.of(), null, List.of());
            }

            public DeferredPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier,
                                List<String> flipTargets) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        PassViewport.FULL);
            }

            public DeferredPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                List<String> outputTargets, BarrierSpec barrier) {
                this(name, spirv, inputTargets, outputTargets, barrier, outputTargets);
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }
        }

        /** One composite pass of the post chain with per-target swaps. */
        record CompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             List<String> outputTargets, BarrierSpec barrier,
                             List<String> flipTargets, PassViewport viewport,
                             BlendStateSpec blendSpec, List<String> mipmappedInputs,
                             HalfResPassPlan halfResPlan, List<String> deadOutputs)
                implements OrderedPass {
            public CompositePass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                outputTargets = List.copyOf(outputTargets);
                flipTargets = List.copyOf(flipTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(viewport, "viewport");
                mipmappedInputs = mipmappedInputs == null ? List.of() : List.copyOf(mipmappedInputs);
                deadOutputs = deadOutputs == null ? List.of() : List.copyOf(deadOutputs);
            }

            public CompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                 List<String> outputTargets, BarrierSpec barrier,
                                 List<String> flipTargets, PassViewport viewport,
                                 BlendStateSpec blendSpec, List<String> mipmappedInputs) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, blendSpec, mipmappedInputs, null, List.of());
            }

            public CompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                 List<String> outputTargets, BarrierSpec barrier,
                                 List<String> flipTargets, PassViewport viewport,
                                 BlendStateSpec blendSpec) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, blendSpec, List.of(), null, List.of());
            }

            public CompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                 List<String> outputTargets, BarrierSpec barrier,
                                 List<String> flipTargets, PassViewport viewport) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        viewport, null, List.of(), null, List.of());
            }

            public CompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                 List<String> outputTargets, BarrierSpec barrier,
                                 List<String> flipTargets) {
                this(name, spirv, inputTargets, outputTargets, barrier, flipTargets,
                        PassViewport.FULL);
            }

            public CompositePass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                                 List<String> outputTargets, BarrierSpec barrier, boolean flip) {
                this(name, spirv, inputTargets, outputTargets, barrier, flip ? outputTargets : List.of());
            }

            public boolean flip() {
                return !flipTargets.isEmpty();
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }
        }

        /** The final pass: writes the swapchain image directly (the template's P5). */
        record FinalPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                         BarrierSpec barrier, PassViewport viewport,
                         BlendStateSpec blendSpec, List<String> mipmappedInputs)
                implements OrderedPass {
            /** The reserved output name of the swapchain image. */
            public static final String SWAPCHAIN = "swapchain";

            public FinalPass {
                name = requireName(name);
                inputTargets = List.copyOf(inputTargets);
                Objects.requireNonNull(barrier, "barrier");
                Objects.requireNonNull(viewport, "viewport");
                mipmappedInputs = mipmappedInputs == null ? List.of() : List.copyOf(mipmappedInputs);
            }

            public FinalPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             BarrierSpec barrier, PassViewport viewport,
                             BlendStateSpec blendSpec) {
                this(name, spirv, inputTargets, barrier, viewport, blendSpec, List.of());
            }

            public FinalPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             BarrierSpec barrier, PassViewport viewport) {
                this(name, spirv, inputTargets, barrier, viewport, null, List.of());
            }

            public FinalPass(String name, SpirvModuleBundle spirv, List<String> inputTargets,
                             BarrierSpec barrier) {
                this(name, spirv, inputTargets, barrier, PassViewport.FULL);
            }

            @Override
            public Optional<SpirvModuleBundle> program() {
                return Optional.ofNullable(spirv);
            }

            @Override
            public List<String> outputTargets() {
                return List.of(SWAPCHAIN);
            }
        }

        private static String requireName(String name) {
            Objects.requireNonNull(name, "name");
            if (name.isEmpty()) {
                throw new IllegalArgumentException("a pass needs a name");
            }
            return name;
        }
    }
}
