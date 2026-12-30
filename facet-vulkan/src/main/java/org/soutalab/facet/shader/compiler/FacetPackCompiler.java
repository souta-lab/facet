/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 * Central Stage S5-a deliverable: compiles a parsed Iris/OptiFine shader pack directly into
 * Facet's native Vulkan 1.3 contracts (PackExecutionPlan, TerrainPackProgramSet,
 * NonTerrainProgramCatalog / NonTerrainPackTarget) with zero GLSM or legacy supplier-interface
 * residue (V040-FINAL-PLAN sections 2.2, 2.3 & 4.2 S5-a).
 */
package org.soutalab.facet.shader.compiler;

import org.jetbrains.annotations.Nullable;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DepthCompareOp;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackPlanOptimizer;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;
import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout.UniformType;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec;
import org.soutalab.facet.core.shader.ShadowCulling;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPackProgramSet;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.core.shader.TerrainVertexRequirements;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.block_rendering.BlockRenderingSettings;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.model.AlphaTest;
import org.soutalab.facet.shader.model.AlphaTestFunction;
import org.soutalab.facet.shader.model.AlphaTestOverride;
import org.soutalab.facet.shader.model.BlendModeOverride;
import org.soutalab.facet.shader.model.BufferBlendInformation;
import org.soutalab.facet.shader.model.BufferBlendOverride;
import org.soutalab.facet.shader.model.InputAvailability;
import org.soutalab.facet.shader.model.InternalTextureFormat;
import org.soutalab.facet.shader.shaderpack.ComputeSource;
import org.soutalab.facet.shader.shaderpack.ConstDirectiveParser;
import org.soutalab.facet.shader.shaderpack.IrisLimits;
import org.soutalab.facet.shader.shaderpack.PackDirectives;
import org.soutalab.facet.shader.shaderpack.PackRenderTargetDirectives;
import org.soutalab.facet.shader.shaderpack.PackShadowDirectives;
import org.soutalab.facet.shader.shaderpack.ProgramDirectives;
import org.soutalab.facet.shader.shaderpack.ProgramEnablement;
import org.soutalab.facet.shader.shaderpack.ProgramFallbackResolver;
import org.soutalab.facet.shader.shaderpack.ProgramSet;
import org.soutalab.facet.shader.shaderpack.ProgramSource;
import org.soutalab.facet.shader.shaderpack.ShaderPack;
import org.soutalab.facet.shader.shaderpack.StringPair;
import org.soutalab.facet.shader.texture.format.TextureFormat;
import org.soutalab.facet.shader.shaderpack.loading.ProgramId;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;
import org.soutalab.facet.shader.transform.FacetTerrainFetch;
import org.soutalab.facet.shader.transform.FacetTerrainTransformer;
import org.soutalab.facet.shader.transform.PatchShaderType;
import org.soutalab.facet.shader.transform.TransformPatcher;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.Std140UniformPacker;
import org.soutalab.facet.shader.texture.AtlasPbrCompanionSource;
import org.soutalab.facet.vulkan.LightmapIdSource;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

public final class FacetPackCompiler {
    private volatile String loadStage = "Reading shaders";

    public String loadStage() {
        return loadStage;
    }


    /**
     * How far the first-person hand's depth is squeezed towards the middle of the
     * depth range, published to packs as {@code MC_HAND_DEPTH}. Iris scales the hand
     * projection's clip z by the same factor; here the hand window's viewport does it.
     */
    public static final float HAND_DEPTH_SCALE = 0.125f;

    private static final int DEPTH_VK_FORMAT = VK10.VK_FORMAT_D32_SFLOAT;

    // Vulkan 1.3 synchronization2 barrier masks for stage edges
    private static final BarrierSpec BARRIER_COMPUTE_TO_GRAPHICS = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT | VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_READ_BIT);

    // The compute-entry edge (EXE-02): a compute pass consumes whatever the
    // recorded stream before it produced - graphics attachment writes AND the
    // shader writes of any earlier compute pass. Naming only the graphics
    // stages here left consecutive compute passes unordered against each
    // other: a later dispatch could read storage images / buffers while an
    // earlier dispatch's writes were still in flight.
    private static final BarrierSpec BARRIER_TO_COMPUTE = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
            VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);

    // The shadow stage's exit edge (EXE-02): the gbuffer stage samples the
    // shadow targets, which the shadow stage produces through BOTH its
    // graphics pass (attachment writes) and its compute companions
    // (shadowcomp shader writes). The source mask must name the compute
    // stage and its shader writes, or the shadowcomp half is never waited on.
    private static final BarrierSpec BARRIER_SHADOW_TO_GBUFFER = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
            VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

    // PR-A: Graphics-only shadow-to-gbuffer edge when no ComputeStage.SHADOW
    // (shadowcomp) or preceding compute pass ran. Omits COMPUTE_SHADER_BIT and
    // SHADER_WRITE_BIT so the driver does not serialize against compute stages.
    private static final BarrierSpec BARRIER_SHADOW_TO_GBUFFER_GRAPHICS = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
            VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

    // PR-A: Graphics-only shadow-to-gbuffer edge when a graphics pass wrote a
    // storage image/SSBO without any preceding compute pass. Covers VS/FS
    // shader writes without COMPUTE_SHADER_BIT.
    private static final BarrierSpec BARRIER_SHADOW_TO_GBUFFER_GRAPHICS_STORAGE = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT
                    | VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
            VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                    | VK13.VK_ACCESS_2_SHADER_READ_BIT);

    // The src side also covers compute writes: a stage's compute companions write
    // render targets through storage images, and the next graphics pass samples
    // them - without the compute stage/access in the src mask that edge has no
    // barrier at all (hunt C4-06, the COMPUTE->GRAPHICS direction; the edge fires
    // every frame in Complementary, whose shadowcomp flood-fill output is sampled
    // by the gbuffer and composite stages).
    private static final BarrierSpec BARRIER_COLOR_TO_FRAGMENT_SAMPLE = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
            VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
            VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);

    // B-5: Graphics-only boundaries without pending compute/storage writes do not
    // need COMPUTE_SHADER_BIT or SHADER_WRITE_BIT in a global memory barrier.
    private static final BarrierSpec BARRIER_COLOR_ONLY = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
            VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
            VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT);

    private static final BarrierSpec BARRIER_GRAPHICS_TO_FRAGMENT = new BarrierSpec(
            VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
            VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
            VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                    | VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                    | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
            VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                    | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT
                    | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                    | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);

    private static final ProgramId[] NON_TERRAIN_PROGRAM_IDS = {
            ProgramId.Basic,
            ProgramId.Line,
            ProgramId.Textured,
            ProgramId.TexturedLit,
            ProgramId.SkyBasic,
            ProgramId.SkyTextured,
            ProgramId.Clouds,
            ProgramId.Entities,
            ProgramId.EntitiesTrans,
            ProgramId.EntitiesGlowing,
            ProgramId.ArmorGlint,
            ProgramId.SpiderEyes,
            ProgramId.Item,
            ProgramId.Block,
            ProgramId.BlockTrans,
            // The destroy-progress tail's own program (BH10-2): Iris's DESTROY
            // render condition selects DamagedBlock. A pack that omits
            // gbuffers_damagedblock is served by ProgramSet's inherited
            // substitution - the terrain-family source with its draw buffers
            // overridden to {0} - whose writes past buffer 0 the fragment
            // remap discards into noWrite union slots (see remapFragOutputs).
            // Without the id in this list the catalog carried no entry under
            // that name and the capture's destroy inputs had no program.
            ProgramId.DamagedBlock,
            ProgramId.BeaconBeam,
            ProgramId.Hand,
            ProgramId.Water,
            ProgramId.Weather,
            ProgramId.HandWater,
            // The Lane2Windows wiring (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29)
            // draws captured casters and particles through dedicated programs: the
            // shadow window's program and the particles pair join the catalog here.
            // Each resolves through its own fallback chain (ParticlesTrans falls back
            // to Particles, Shadow has none), and a pack that omits them simply has
            // no entry - the window then consumes its inputs as counted skips.
            // ShadowWater joins them with the WATER capture kind (diagnosis
            // T1-1 (1e)): a water caster draws through shadow_water, which
            // resolves through its fallback to Shadow.
            ProgramId.Shadow,
            ProgramId.ShadowWater,
            ProgramId.Particles,
            ProgramId.ParticlesTrans
    };

    private final PackSpirvCompiler spirvCompiler;

    /**
     * Program-level compile pool (q-facet-v040-0501, COMP-SHADERC-SEAT-2026-12-07
     * residual 3): the terrain and catalog program loops used to run strictly
     * serially on the calling thread, so between one program's stage compiles
     * the shared stage pool (PackSpirvCompiler.STAGE_COMPILE_POOL, 4 threads)
     * drained to the 2 stages a typical program offers. Running independent
     * programs concurrently on this separate pool keeps the stage pool fed.
     * Safety audit (the reason this waited for a dedicated pass): every helper
     * the two loops call is a pure function of its arguments (slotRemap,
     * remapFragOutputs, trimToLimits, buildBlendSpec, resolveAlphaTest,
     * resolveDepthWrite, withFetchNames, withFetchBindings - stateless apart
     * from the thread-safe ShaderLogger), PackSpirvCompiler's SHADERC
     * implementation is stateless with static helpers, and the state-variant
     * registry is ConcurrentHashMap-backed. The only shared mutable outputs
     * (namedBindings, terrainPrograms, nonTerrainSpecs) are merged on the
     * calling thread in the original program order, and registerStateVariant
     * is likewise deferred to that merge, so the observable result - map
     * iteration order, first-failure choice, log-visible registration order -
     * matches the serial form apart from the wall clock. Shaderc in-flight
     * concurrency stays bounded by the stage pool's 4 threads exactly as in
     * the serial form; the one caller-thread compile inside compileLowered
     * (the optional depth-prepass vertex) already swallows refusals into its
     * documented fallback. Probe {@code facet.pack.programParallel=false}
     * restores the serial form. Fullscreen and compute programs in
     * {@code buildOrderedPasses} are likewise pre-compiled concurrently on this
     * pool and merged sequentially in pass order so barrier tracking, state
     * variant registration, and failure ordering stay identical to the serial
     * form.
     */
    private static final java.util.concurrent.ExecutorService PROGRAM_COMPILE_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(4, runnable -> {
                Thread thread = new Thread(runnable, "facet-pack-program-compile");
                thread.setDaemon(true);
                return thread;
            });

    /** One terrain program's compiled output, merged in patch order. */
    private record TerrainCompiled(TerrainStageProgram axisProgram,
                                   TerrainStageProgram generalProgram,
                                   PackSpirvCompiler.CompiledProgram compiled,
                                   PackSpirvCompiler.CompiledProgram compiledGeneral) {
    }

    /** One catalog program's compiled output, merged in patch order. */
    private record CatalogCompiled(NonTerrainProgramCatalog.ProgramSpec spec,
                                   PackSpirvCompiler.CompiledProgram compiled) {
    }

    /** One compute program's compile outcome, merged in pass order. */
    private record ComputeCompileOutcome(PackSpirvCompiler.CompiledProgram compiled,
                                         RuntimeException failure) {
    }

    /**
     * State-variant registry of the compile in flight (q-facet-v040-0487):
     * non-null only while a {@code compile} call runs with probe
     * {@code facet.pack.stateSpec} on; program seats register their base
     * fragment words + lowered source here and the finished table rides the
     * {@link CompiledShaderPack}. With the probe off the field stays null,
     * nothing registers and the compiled pack is exactly the legacy shape.
     */
    private PackStateVariants activeStateVariants;
    /** S1 / P2-1: single-pass patch caches populated once per compile and cleared in finally. */
    private Map<ProgramSource, PatchedSources> activeFullscreenPatches;
    /** q-facet-v040-1000: fullscreen programs that never materialized in the
     * running compile, with reasons; consumed by the FACET_HALFRES_UNSEEN
     * readout in applyHalfResCompositePlans. Null outside a compile. */
    private List<UnseenProgram> activeUnseenPrograms;
    private Map<ComputeSource, String> activeComputePatches;
    /** Pre-compiled fullscreen/compute futures scoped to one buildOrderedPasses call. */
    private Map<ProgramSource, java.util.concurrent.Future<Optional<PackSpirvCompiler.CompiledProgram>>> activePrecompiledFullscreen;
    private Map<ComputeSource, java.util.concurrent.Future<ComputeCompileOutcome>> activePrecompiledCompute;
    /** Target names with mipLevels == 1 (mipmapEnabled == false) for explicit-LOD-0 rewriting. */
    private Set<String> activeSingleMipTargets;

    public FacetPackCompiler() {
        this(PackSpirvCompiler.SHADERC);
    }

    public FacetPackCompiler(PackSpirvCompiler spirvCompiler) {
        this.spirvCompiler = Objects.requireNonNull(spirvCompiler, "spirvCompiler");
    }

    /**
     * Loads a shader pack from {@code shadersRoot} (the pack's {@code shaders/} directory) and
     * compiles it directly into Facet's native Vulkan 1.3 contracts.
     */
    public CompiledShaderPack compile(
            Path shadersRoot,
            Map<String, String> optionOverrides,
            PackCompilerCapabilities capabilities) throws IOException {
        return compile(shadersRoot, optionOverrides, defaultEnvironmentDefines(capabilities), "overworld", capabilities);
    }

    public CompiledShaderPack compile(
            Path shadersRoot,
            Map<String, String> optionOverrides,
            Iterable<StringPair> environmentDefines,
            String dimensionName,
            PackCompilerCapabilities capabilities) throws IOException {
        Objects.requireNonNull(shadersRoot, "shadersRoot");
        PackCompilerCapabilities caps = capabilities == null
                ? PackCompilerCapabilities.DEFAULT_VULKAN_13
                : capabilities;
        PackCompilerCapabilities.setActive(caps);

        loadStage = "Reading shaders";
        ShaderPack pack = new ShaderPack(
                shadersRoot,
                optionOverrides == null ? Collections.emptyMap() : optionOverrides,
                environmentDefines == null ? defaultEnvironmentDefines(caps) : environmentDefines);
        return compile(pack, dimensionName, caps);
    }

    /**
     * Compiles an already-parsed {@link ShaderPack} for {@code dimensionName} into Facet's
     * native Vulkan 1.3 contracts.
     */
    public CompiledShaderPack compile(
            ShaderPack pack,
            String dimensionName,
            PackCompilerCapabilities capabilities) {
        Objects.requireNonNull(pack, "pack");
        PackCompilerCapabilities caps = capabilities == null
                ? PackCompilerCapabilities.DEFAULT_VULKAN_13
                : capabilities;
        PackCompilerCapabilities.setActive(caps);
        this.activeStateVariants = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.stateSpec", true)
                ? new PackStateVariants() : null;

        loadStage = "Preparing shaders";
        ProgramSet programSet = pack.getProgramSet(dimensionName == null ? "overworld" : dimensionName);
        PackDirectives directives = programSet.getPackDirectives();
        ProgramFallbackResolver resolver = new ProgramFallbackResolver(programSet);
        EnablementFilter enablement = new EnablementFilter(
                new LinkedHashSet<>(pack.getDisabledPrograms()), programSet.getFolderName());

        ShaderFrameState frameState = new ShaderFrameState();

        // S1 / P2-1 (R-374): single-pass AST patching & unified uniform collection.
        // Every terrain, catalog, fullscreen and compute program is patched ONCE up front,
        // loose uniforms (and their constant initializers) are collected in one pass across
        // all stages via PackSpirvCompiler.scanLooseUniforms (no second ModGlslTranslator
        // pass and no duplicate TransformPatcher invocations), and the compile phase reuses
        // the exact patched sources directly.
        Map<TerrainPassKind, List<String>> terrainDrawTargets = new EnumMap<>(TerrainPassKind.class);
        boolean reqMcEntity = false;
        boolean reqNormal = false;
        boolean reqTangent = false;
        boolean reqMidTex = false;
        boolean reqMidBlock = false;

        boolean shadowEnabled = directives.getShadowDirectives().isShadowEnabled().orElse(true);

        List<TerrainPatch> terrainPatches = new ArrayList<>();
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            if (!shadowEnabled && isShadowPass(kind)) {
                continue;
            }
            Optional<PatchedSources> patchedOpt = patchTerrainSource(
                    resolver, programSet, kind, directives, caps, enablement);
            if (patchedOpt.isEmpty()) {
                continue;
            }
            PatchedSources patched = patchedOpt.get();
            ProgramSource src = patched.source();
            String vsh = src.getVertexSource().orElse(null);

            TerrainVertexRequirements stageReqs = FacetTerrainTransformer.detectVertexRequirements(vsh);
            reqMcEntity |= stageReqs.mcEntity();
            reqNormal |= stageReqs.normal();
            reqTangent |= stageReqs.tangent();
            reqMidTex |= stageReqs.midTexCoord();
            reqMidBlock |= stageReqs.midBlock();

            PatchedSources patchedGeneral = patchTerrainSource(
                    resolver, programSet, kind, directives, caps,
                    org.soutalab.facet.shader.transform.parameter.FacetTerrainParameters.Stream.GENERAL,
                    enablement)
                    .orElse(patched);
            terrainDrawTargets.put(kind, drawTargetNames(src.getDirectives(), isShadowPass(kind)));
            terrainPatches.add(new TerrainPatch(kind, src, patched, patchedGeneral));
        }

        Map<String, List<String>> nonTerrainDrawTargets = new LinkedHashMap<>();
        List<CatalogPatch> catalogPatches = new ArrayList<>();
        for (ProgramId id : NON_TERRAIN_PROGRAM_IDS) {
            boolean isShadow = id.getSourceName().startsWith("shadow");
            if (!shadowEnabled && isShadow) {
                continue;
            }
            Optional<PatchedSources> patchedOpt = patchCatalogSource(resolver, id, caps, directives, enablement);
            if (patchedOpt.isEmpty()) {
                continue;
            }
            PatchedSources patched = patchedOpt.get();
            ProgramSource src = patched.source();
            nonTerrainDrawTargets.put(id.getSourceName(), drawTargetNames(src.getDirectives(), isShadow));
            catalogPatches.add(new CatalogPatch(id, src, patched, isShadow));
        }

        // A flip.* directive addressed to a terrain or catalog program has
        // no seat to land on (issue #429 section 8-1): those passes carry no
        // flipTargets - their feedback isolation is a separate executor
        // mechanism that never reads flip.* - so the directive is ignored,
        // with the ignore made visible here, the same treatment compute
        // passes get in addComputePasses. Fullscreen programs (begin /
        // shadowcomp / prepare / deferred / composite) are not in these
        // lists; the flip seat itself consumes their directives.
        {
            Set<String> warnedFlipPrograms = new LinkedHashSet<>();
            for (TerrainPatch patch : terrainPatches) {
                warnOnSeatlessFlips(patch.source(), warnedFlipPrograms);
            }
            for (CatalogPatch patch : catalogPatches) {
                warnOnSeatlessFlips(patch.source(), warnedFlipPrograms);
            }
        }

        Map<ProgramSource, PatchedSources> fullscreenPatches = new java.util.IdentityHashMap<>();
        List<PatchedSources> orderedFullscreenPatches = new ArrayList<>();
        List<UnseenProgram> unseenPrograms = new ArrayList<>();
        patchFullscreenGroup(programSet.getBegin(), directives, caps, TextureStage.BEGIN,
                enablement, fullscreenPatches, orderedFullscreenPatches, unseenPrograms);
        patchFullscreenGroup(programSet.getShadowComposite(), directives, caps, TextureStage.SHADOWCOMP,
                enablement, fullscreenPatches, orderedFullscreenPatches, unseenPrograms);
        patchFullscreenGroup(programSet.getPrepare(), directives, caps, TextureStage.PREPARE,
                enablement, fullscreenPatches, orderedFullscreenPatches, unseenPrograms);
        patchFullscreenGroup(programSet.getDeferred(), directives, caps, TextureStage.DEFERRED,
                enablement, fullscreenPatches, orderedFullscreenPatches, unseenPrograms);
        patchFullscreenGroup(programSet.getComposite(), directives, caps, TextureStage.COMPOSITE_AND_FINAL,
                enablement, fullscreenPatches, orderedFullscreenPatches, unseenPrograms);
        programSet.getCompositeFinal().ifPresent(src ->
                patchFullscreenSourceTraced(src, directives, caps, TextureStage.COMPOSITE_AND_FINAL,
                        enablement, unseenPrograms, "final")
                        .ifPresent(p -> {
                            fullscreenPatches.put(src, p);
                            orderedFullscreenPatches.add(p);
                        }));

        Map<ComputeSource, String> computePatches = new java.util.IdentityHashMap<>();
        List<String> orderedComputePatches = new ArrayList<>();
        for (ComputeGroup computeGroup : computeGroupsOf(programSet)) {
            ComputeSource[][] groups = computeGroup.sources();
            if (groups == null) {
                continue;
            }
            TextureStage texStage = textureStageOf(computeGroup.stage());
            for (ComputeSource[] group : groups) {
                if (group == null) {
                    continue;
                }
                for (ComputeSource cs : group) {
                    if (cs == null || !cs.isValid() || enablement.disabled(cs.getName())) {
                        continue;
                    }
                    String csSource = cs.getSource().orElse(null);
                    if (csSource == null) {
                        continue;
                    }
                    String patched = TransformPatcher.patchCompute(
                            cs.getName(), csSource, texStage, directives.getTextureMap());
                    if (patched != null) {
                        computePatches.put(cs, patched);
                        orderedComputePatches.add(patched);
                    }
                }
            }
        }

        List<Std140UniformPacker.ExtraUniform> collectedUniforms = collectUniformsFromPatched(
                terrainPatches, catalogPatches, orderedFullscreenPatches, orderedComputePatches);
        Std140UniformPacker uniformPacker = Std140UniformPacker.buildStandard(
                pack.customUniforms, frameState, collectedUniforms);

        // The pack's stained-glass property: the translucent terrain program is the
        // water program with blending forced off.
        boolean writeStainedGlassDepth = resolver.resolve(ProgramId.Water)
                .filter(source -> ProgramId.Water.getSourceName().equals(source.getName()))
                .flatMap(source -> source.getDirectives().getBlendModeOverride())
                .orElse(null) == BlendModeOverride.OFF;

        BlockRenderingSettings blockSettings = BlockRenderingSettings.fromIdMap(
                pack.getIdMap(),
                directives.getAmbientOcclusionLevel(),
                !directives.isOldLighting(),
                directives.shouldUseSeparateAo(),
                writeStainedGlassDepth);

        // 1. Render targets.
        // Every shadow program variant counts, not only shadow/shadowwater:
        // a pack shipping only shadow_solid or shadow_cutout still compiles
        // its shadow terrain kinds and plans a shadow pass, so the targets
        // that pass writes (and gbuffers programs sample) must be built.
        boolean hasShadow = shadowEnabled
                && (programSet.getShadow().isPresent() || programSet.getShadowSolid().isPresent()
                        || programSet.getShadowCutout().isPresent()
                        || programSet.getShadowWater().isPresent());
        Set<Integer> mipmappedBuffers = collectMipmappedBuffers(programSet, resolver);
        List<RenderTargetSpec> renderTargets = buildRenderTargets(directives, hasShadow, mipmappedBuffers);

        Map<String, List<NamedDescriptorBinding>> namedBindings = new LinkedHashMap<>();
        Map<String, int[]> computeModules = new LinkedHashMap<>();
        Map<String, org.soutalab.facet.shader.shaderpack.IndirectPointer> computeIndirectPointers =
                new LinkedHashMap<>();
        Map<TerrainPassKind, TerrainStageProgram> terrainPrograms = new EnumMap<>(TerrainPassKind.class);

        // The stage attachment unions and their format keys: the exact lists the
        // ordered passes attach (see buildOrderedPasses, which composes its
        // scopes from the same helpers), in target-index order.
        List<String> gbufferUnion = gbufferColorUnion(terrainDrawTargets, nonTerrainDrawTargets);
        List<String> shadowUnion = shadowColorUnion(terrainDrawTargets, nonTerrainDrawTargets);
        AttachmentFormatKey gbufferFormats = stageAttachmentFormats(directives, gbufferUnion, false);
        AttachmentFormatKey shadowFormats = stageAttachmentFormats(directives, shadowUnion, true);

        // Compile phase: every stage program is lowered with its fragment outputs
        // remapped to the union slots of its declared draw buffers, and carries
        // the stage's format key plus its blend spec scattered over the union
        // (no-write on the slots it does not declare). Terrain programs are
        // independent of each other, so they compile concurrently on
        // PROGRAM_COMPILE_POOL and merge here in patch order (q-0501).
        boolean programParallel = org.soutalab.facet.core.FacetDebugFlags
                .probeBool("facet.pack.programParallel", true);
        loadStage = "Compiling terrain shaders";
        List<java.util.concurrent.Future<TerrainCompiled>> terrainFutures = new ArrayList<>();
        for (TerrainPatch patch : terrainPatches) {
            TerrainPassKind kind = patch.kind();
            ProgramSource src = patch.source();
            PatchedSources patched = patch.axis();
            boolean isShadowKind = isShadowPass(kind);
            List<String> union = isShadowKind ? shadowUnion : gbufferUnion;
            AttachmentFormatKey formats = isShadowKind ? shadowFormats : gbufferFormats;
            java.util.concurrent.Callable<TerrainCompiled> task = () -> {
                int[] remap = slotRemap(terrainDrawTargets.get(kind), union, src.getName());
                String fragment = remapFragOutputs(patched.fragment(), remap, union.size(), src.getName());

                boolean isOpaqueMainTerrain = kind == TerrainPassKind.MAIN_SOLID
                        || kind == TerrainPassKind.MAIN_CUTOUT;
                PackSpirvCompiler.CompiledProgram compiled = trimToLimits(src.getName(),
                        isOpaqueMainTerrain
                                ? spirvCompiler.compileGraphicsOpaqueTerrain(src.getName(), patched.vertex(),
                                        fragment, patched.geometry(), uniformPacker.layout())
                                : spirvCompiler.compileGraphics(src.getName(), patched.vertex(), fragment,
                                        patched.geometry(), uniformPacker.layout()),
                        caps);
                PackSpirvCompiler.CompiledProgram compiledGeneral = trimToLimits(src.getName(),
                        isOpaqueMainTerrain
                                ? spirvCompiler.compileGraphicsOpaqueTerrain(src.getName(),
                                        patch.general().vertex(), fragment, patched.geometry(),
                                        uniformPacker.layout())
                                : spirvCompiler.compileGraphics(src.getName(), patch.general().vertex(),
                                        fragment, patched.geometry(), uniformPacker.layout()),
                        caps);

                BlendStateSpec blendSpec = buildBlendSpec(src.getDirectives(),
                        effectiveDrawBuffers(src.getDirectives(), isShadowKind), kind, null).scattered(remap, union.size());
                float alphaThreshold = resolveAlphaTest(src.getDirectives().getAlphaTestOverride(), kind)
                        .getReference();
                boolean depthWrite = resolveDepthWrite(kind);
                boolean faceCull = !isShadowKind && !rendersBackFaces(kind, directives);

                // Terrain programs carry LESS_OR_EQUAL explicitly, not the DEFAULT:
                // vanilla terrain runs under GL_LEQUAL (515), set by Minecraft at
                // startup, so an exactly coplanar overlay quad (grass_side_overlay)
                // must pass over its base. DepthCompareOp.DEFAULT stays LESS for the
                // non-terrain programs that share it (NEON-R363-DUAL-SPRITE ruling).
                TerrainStageProgram generalProgram = new TerrainStageProgram(
                        kind,
                        compiledGeneral.spirv(),
                        formats,
                        blendSpec,
                        alphaThreshold,
                        depthWrite,
                        faceCull,
                        withFetchBindings(src.getName(), compiledGeneral.bindings(), true),
                        true,
                        null,
                        DepthCompareOp.LESS_OR_EQUAL,
                        compiledGeneral.depthPrepassFragmentWords(),
                        compiledGeneral.depthPrepassVertexWords());
                TerrainStageProgram axisProgram = new TerrainStageProgram(
                        kind,
                        compiled.spirv(),
                        formats,
                        blendSpec,
                        alphaThreshold,
                        depthWrite,
                        faceCull,
                        withFetchBindings(src.getName(), compiled.bindings(), false),
                        false,
                        generalProgram,
                        DepthCompareOp.LESS_OR_EQUAL,
                        compiled.depthPrepassFragmentWords(),
                        compiled.depthPrepassVertexWords());
                return new TerrainCompiled(axisProgram, generalProgram, compiled, compiledGeneral);
            };
            terrainFutures.add(programParallel
                    ? PROGRAM_COMPILE_POOL.submit(task)
                    : java.util.concurrent.CompletableFuture.completedFuture(callUnchecked(task)));
        }
        for (int i = 0; i < terrainPatches.size(); i++) {
            TerrainPassKind kind = terrainPatches.get(i).kind();
            TerrainCompiled result = awaitProgram(terrainFutures.get(i));
            namedBindings.put("terrain:" + kind.name(),
                    withFetchNames(result.compiled().namedBindings(), false));
            namedBindings.put("terrain:" + kind.name() + ":general",
                    withFetchNames(result.compiledGeneral().namedBindings(), true));
            registerStateVariant("terrain:" + kind.name(), result.compiled());
            registerStateVariant("terrain:" + kind.name() + ":general", result.compiledGeneral());
            terrainPrograms.put(kind, result.axisProgram());
        }

        TerrainVertexRequirements combinedReqs = new TerrainVertexRequirements(
                reqMcEntity, reqNormal, reqTangent, reqMidTex, reqMidBlock);
        if (!shadowEnabled) {
            // Defensive guard: shadow terrain kinds were already skipped during patching/compilation.
            terrainPrograms.keySet().removeIf(FacetPackCompiler::isShadowPass);
        }
        CompiledTerrainProgramSet terrainProgramSet = new CompiledTerrainProgramSet(
                terrainPrograms, combinedReqs, uniformPacker, frameState);

        Map<String, NonTerrainProgramCatalog.ProgramSpec> nonTerrainSpecs = new LinkedHashMap<>();
        loadStage = "Compiling object shaders";
        List<java.util.concurrent.Future<CatalogCompiled>> catalogFutures = new ArrayList<>();
        for (CatalogPatch patch : catalogPatches) {
            ProgramId id = patch.id();
            ProgramSource src = patch.source();
            PatchedSources patched = patch.patched();
            List<String> union = patch.shadow() ? shadowUnion : gbufferUnion;
            AttachmentFormatKey formats = patch.shadow() ? shadowFormats : gbufferFormats;
            java.util.concurrent.Callable<CatalogCompiled> task = () -> {
            int[] remap = slotRemap(nonTerrainDrawTargets.get(id.getSourceName()), union, src.getName());
            String fragment = remapFragOutputs(patched.fragment(), remap, union.size(), src.getName());
            PackSpirvCompiler.CompiledProgram compiled = trimToLimits(id.getSourceName(),
                    spirvCompiler.compileGraphicsWindowSupply(id.getSourceName(), patched.vertex(),
                            fragment, patched.geometry(), uniformPacker.layout()),
                    caps);

            // The program id's built-in defaults are the last word before the
            // kind default: a pack that declares no blend (and no alpha test)
            // for a program inherits the vanilla state the id carries - the
            // armor glint's separate-function blend, the spider eyes' additive
            // blend and alpha floor. In the GL engines that state flows
            // through from the game's own renderer; here nothing flows, so the
            // declared defaults are the only seat it can land in. A pack
            // declaration always wins over the built-in.
            // The blend is carried per draw, though (GameBlendState), so the
            // spec below is only what a draw without a captured state gets:
            // gameBlendSlots names the attachments that take the game's own.
            int[] blendDrawBuffers = effectiveDrawBuffers(src.getDirectives(), patch.shadow());
            BlendStateSpec blendSpec = buildBlendSpec(src.getDirectives(),
                    blendDrawBuffers, defaultBlendOf(id),
                    id.getBlendModeOverride()).scattered(remap, union.size());
            int gameBlendSlots = patch.shadow() ? 0
                    : gameBlendSlots(id, src.getDirectives(), blendDrawBuffers, remap);
            float alphaThreshold = resolveAlphaTest(src.getDirectives().getAlphaTestOverride()
                    .or(() -> Optional.ofNullable(id.getDefaultAlphaTestOverride())))
                    .getReference();
            // The raster state the terrain programs already carry (diagnosis
            // T1-1 (1c)): every program writes depth except the unconditional
            // exceptions (the sky programs and the armor glint - see
            // resolveDepthWrite), exactly as the terrain kinds resolve, and
            // face culling is on everywhere except the shadow stage, the
            // terrain rule. The executor's pipeline factory used to hardcode
            // both off, so entities, block entities and shadow casters wrote
            // no depth and culled nothing. Two refinements on top of that
            // rule (shadow hunt 2, O-5): the stages the game itself draws
            // with culling disabled keep culling off here too
            // (isCullFreeStage), and a program that declares no blend mode
            // takes its stage's default blend (defaultBlendOf) instead of
            // the catalog-wide opaque overwrite.
            boolean depthWrite = resolveDepthWrite(id, directives);
            boolean faceCull = !patch.shadow() && !isCullFreeStage(id);
            DepthCompareOp depthCompareOp = resolveDepthCompareOp(id);
            return new CatalogCompiled(new NonTerrainProgramCatalog.ProgramSpec(
                    id.getSourceName(), compiled.spirv(), formats, blendSpec, alphaThreshold,
                    compiled.bindings(), depthWrite, faceCull, depthCompareOp,
                    gameBlendSlots), compiled);
            };
            catalogFutures.add(programParallel
                    ? PROGRAM_COMPILE_POOL.submit(task)
                    : java.util.concurrent.CompletableFuture.completedFuture(callUnchecked(task)));
        }
        for (int i = 0; i < catalogPatches.size(); i++) {
            String name = catalogPatches.get(i).id().getSourceName();
            CatalogCompiled result = awaitProgram(catalogFutures.get(i));
            namedBindings.put(name, result.compiled().namedBindings());
            registerStateVariant(name, result.compiled());
            nonTerrainSpecs.put(name, result.spec());
        }
        NonTerrainProgramCatalog nonTerrainCatalog = new NonTerrainProgramCatalog(nonTerrainSpecs);

        loadStage = "Building shader passes";
        // 4. Ordered pass graph (PackExecutionPlan)
        Set<String> renderTargetNames = new LinkedHashSet<>();
        Set<String> singleMipTargets = new LinkedHashSet<>();
        for (RenderTargetSpec spec : renderTargets) {
            renderTargetNames.add(spec.name());
            if (!spec.mipmapEnabled()) {
                singleMipTargets.add(spec.name());
            }
        }
        Set<String> translucentCatalogNames = new LinkedHashSet<>();
        for (CatalogPatch patch : catalogPatches) {
            if (!patch.shadow() && isTranslucentStage(patch.id())) {
                translucentCatalogNames.add(patch.id().getSourceName());
            }
        }
        List<OrderedPass> passes;
        this.activeFullscreenPatches = fullscreenPatches;
        this.activeUnseenPrograms = unseenPrograms;
        this.activeComputePatches = computePatches;
        this.activeSingleMipTargets = singleMipTargets;
        try {
            passes = buildOrderedPasses(programSet, directives, terrainProgramSet.hasShadowPass(),
                    caps, namedBindings, computeModules, computeIndirectPointers,
                    terrainDrawTargets, nonTerrainDrawTargets, renderTargetNames, uniformPacker.layout(),
                    enablement, translucentCatalogNames);
            applyHalfResCompositePlans(renderTargets, passes, namedBindings,
                    uniformPacker.layout(), caps);
        } finally {
            this.activeFullscreenPatches = null;
            this.activeUnseenPrograms = null;
            this.activeComputePatches = null;
            this.activeSingleMipTargets = null;
        }
        pruneUnreferencedSnapshots(renderTargets, passes, namedBindings);
        refineColorPingPong(renderTargets, passes);
        // The load-time RenderGraph optimizer (q-facet-v040-0195, stage 1): lifetime
        // analysis over the assembled pass list, dead-target pruning outside the
        // executor's fixed target vocabulary, and elimination of barriers that order
        // no declared target hazard. Appearance-invariant by construction; the counts
        // ride the compile log below.
        Map<String, Map<Integer, String>> bindingNamesByPass = new LinkedHashMap<>();
        namedBindings.forEach((passName, list) -> {
            if (list == null || list.isEmpty()) {
                return;
            }
            Map<Integer, String> bySlot = new LinkedHashMap<>();
            for (NamedDescriptorBinding b : list) {
                if (b != null && b.name() != null && !b.name().isEmpty()) {
                    bySlot.put(b.binding(), b.name());
                }
            }
            if (!bySlot.isEmpty()) {
                bindingNamesByPass.put(passName, bySlot);
            }
        });
        PackPlanOptimizer.Result optimizedPlan = PackPlanOptimizer.optimize(
                renderTargets, passes, bindingNamesByPass);
        renderTargets = optimizedPlan.renderTargets();
        passes = new ArrayList<>(optimizedPlan.passes());
        if (!optimizedPlan.deadOutputsByPass().isEmpty()
                && !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.noDeadOutputDce")) {
            this.activeSingleMipTargets = singleMipTargets;
            try {
                applyDeadOutputFragmentDce(passes, fullscreenPatches, namedBindings,
                        uniformPacker.layout(), caps);
            } finally {
                this.activeSingleMipTargets = null;
            }
        }
        PackExecutionPlan executionPlan = new PackExecutionPlan(
                renderTargets, uniformPacker.layout(), passes, buildCustomImages(pack),
                new PackSkyWeatherDirectives(
                        directives.shouldRenderSun(),
                        directives.shouldRenderMoon(),
                        directives.shouldRenderStars(),
                        directives.shouldRenderSkyDisc(),
                        directives.shouldRenderWeather(),
                        directives.shouldRenderWeatherParticles(),
                        directives.getSunPathRotation()),
                null);

        ShaderLogger.LOGGER.info(
                "Compiled shader pack: targets={}, uniforms={} ({} B), terrainPasses={}, nonTerrain={}, orderedPasses={}",
                renderTargets.size(),
                uniformPacker.layout().fields().size(),
                uniformPacker.layout().blockSizeBytes(),
                terrainPrograms.size(),
                nonTerrainSpecs.size(),
                passes.size());
        if (!optimizedPlan.prunedTargetNames().isEmpty()
                || !optimizedPlan.eliminatedBarrierPassNames().isEmpty()
                || !optimizedPlan.removedNoOpPassNames().isEmpty()
                || !optimizedPlan.deadOutputsByPass().isEmpty()) {
            ShaderLogger.LOGGER.info(
                    "[Facet] FACET_PACK_PLAN_OPTIMIZER prunedTargets={} eliminatedBarriers={} removedNoOpPasses={} deadOutputs={}",
                    optimizedPlan.prunedTargetNames(),
                    optimizedPlan.eliminatedBarrierPassNames(),
                    optimizedPlan.removedNoOpPassNames(),
                    optimizedPlan.deadOutputsByPass());
        }
        // The pack's unsupplied harvested members, once per compile (R-218):
        // members no builtin, custom or declared initializer supplies read
        // the zero writer's defined zeros, and the compile says which ones
        // instead of letting them read 0 silently. Compile-time only - the
        // per-frame cost is zero.
        ShaderLogger.LOGGER.info(
                "[Facet] FACET_PACK_UNSUPPLIED_UNIFORMS count={} names={}",
                uniformPacker.unsuppliedUniformCount(),
                uniformPacker.unsuppliedUniforms());
        // Provider-prefixed members of the unsupplied set (DistantHorizons
        // dh*, Colorwheel clrwl_*, Voxy vx*) are inert by design on 1.12.2:
        // the rendering mod that would feed them does not exist here. Said
        // once per compile so they read as an intentional gap, not an
        // accidental one.
        org.soutalab.facet.shader.uniforms.ProviderUniforms
                .groupByProvider(uniformPacker.unsuppliedUniforms())
                .forEach((provider, names) -> ShaderLogger.LOGGER.info(
                        "[Facet] FACET_PACK_PROVIDER_UNIFORMS_INERT provider={} count={} names={}"
                                + " (no {} render pass on MC 1.12.2; provider-gated pack effects"
                                + " stay off as they would on a host without the mod)",
                        provider, names.size(), names, provider));

        boolean usesCenterDepthSmooth = detectCenterDepthSmoothUsage(
                terrainPatches, catalogPatches, orderedFullscreenPatches,
                orderedComputePatches, namedBindings, pack.customUniforms);

        PackStateVariants stateVariants = this.activeStateVariants;
        this.activeStateVariants = null;
        return new CompiledShaderPack(
                executionPlan,
                terrainProgramSet,
                nonTerrainCatalog,
                blockSettings,
                frameState,
                pack,
                namedBindings,
                computeModules,
                computeIndirectPointers,
                directives.getNoiseTextureResolution(),
                dimensionName,
                uniformPacker.unsuppliedUniformCount(),
                usesCenterDepthSmooth,
                stateVariants);
    }

    /**
     * Registers one program's state-variant base with the compile's registry
     * (q-facet-v040-0487): only when the registry is live (probe
     * {@code facet.pack.stateSpec} on), the compiled program carries a base
     * (see {@link PackSpirvCompiler.CompiledProgram#stateVariantBaseFragmentWords()}),
     * and the program's final fragment words still equal that base in content
     * - a post-compile rewrite (clip/cull trim, explicit-LOD, RADV FP16) that
     * changed the fragment words invalidates the base, and the program simply
     * keeps the legacy single pipeline in the executor.
     * Keys are the executor's own program keys ({@code terrain:<kind>},
     * catalog program names, {@code pass:<pass name>}).
     */
    /** Runs one program-compile task inline (the serial fallback path). */
    private static <T> T callUnchecked(java.util.concurrent.Callable<T> task) {
        try {
            return task.call();
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("pack program compile failed", failure);
        }
    }

    /**
     * Awaits one program-compile future, keeping the serial form's exception
     * shape: a program's own RuntimeException is rethrown as-is.
     */
    private static <T> T awaitProgram(java.util.concurrent.Future<T> future) {
        try {
            return future.get();
        } catch (java.util.concurrent.ExecutionException failure) {
            Throwable cause = failure.getCause();
            throw cause instanceof RuntimeException runtime ? runtime
                    : new IllegalStateException("pack program compile failed", cause);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while compiling a pack program", interrupted);
        }
    }

    private void registerStateVariant(String executorKey, PackSpirvCompiler.CompiledProgram compiled) {
        PackStateVariants registry = this.activeStateVariants;
        if (registry == null || compiled == null) {
            return;
        }
        int[] base = compiled.stateVariantBaseFragmentWords();
        String lowered = compiled.stateVariantLoweredFragment();
        if (base == null || lowered == null || compiled.spirv() == null
                || !java.util.Arrays.equals(base, compiled.spirv().fragmentWords())) {
            return;
        }
        registry.register(executorKey, base, lowered);
    }

    /** The variant base a rewritten program keeps: its own, only when the rewrite left the fragment words unchanged in content. */
    private static int[] stateBaseFor(PackSpirvCompiler.CompiledProgram compiled, SpirvModuleBundle bundle) {
        int[] base = compiled.stateVariantBaseFragmentWords();
        if (base == null || bundle == null || bundle.fragmentWords() == null
                || !java.util.Arrays.equals(base, bundle.fragmentWords())) {
            return null;
        }
        return base;
    }

    private static String stateLoweredFor(PackSpirvCompiler.CompiledProgram compiled, SpirvModuleBundle bundle) {
        return stateBaseFor(compiled, bundle) == null ? null : compiled.stateVariantLoweredFragment();
    }

    private static boolean detectCenterDepthSmoothUsage(
            List<TerrainPatch> terrainPatches,
            List<CatalogPatch> catalogPatches,
            List<PatchedSources> fullscreenPatches,
            List<String> computePatches,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            org.soutalab.facet.shader.uniforms.custom.CustomUniforms.Builder customUniforms) {
        // A pack can consume centerDepthSmooth only through a custom
        // uniform definition in shaders.properties; no GLSL source or
        // descriptor binding names it then, so the definitions themselves
        // are part of the scan (shadow0132 audit section 2.2 item 3).
        if (customUniforms != null && customUniforms.referencesIdentifier("centerDepthSmooth")) {
            return true;
        }
        for (List<NamedDescriptorBinding> list : namedBindings.values()) {
            for (NamedDescriptorBinding b : list) {
                if ("iris_centerDepthSmooth".equals(b.name())
                        || "centerDepthSmooth".equals(b.name())) {
                    return true;
                }
            }
        }
        for (TerrainPatch p : terrainPatches) {
            if (patchedSourcesMentionCenterDepth(p.axis())
                    || patchedSourcesMentionCenterDepth(p.general())) {
                return true;
            }
        }
        for (CatalogPatch p : catalogPatches) {
            if (patchedSourcesMentionCenterDepth(p.patched())) {
                return true;
            }
        }
        for (PatchedSources p : fullscreenPatches) {
            if (patchedSourcesMentionCenterDepth(p)) {
                return true;
            }
        }
        for (String cs : computePatches) {
            if (cs != null && cs.contains("centerDepthSmooth")) {
                return true;
            }
        }
        return false;
    }

    private static boolean patchedSourcesMentionCenterDepth(PatchedSources p) {
        if (p == null) {
            return false;
        }
        return (p.vertex() != null && p.vertex().contains("centerDepthSmooth"))
                || (p.fragment() != null && p.fragment().contains("centerDepthSmooth"))
                || (p.geometry() != null && p.geometry().contains("centerDepthSmooth"));
    }

    public static List<StringPair> defaultEnvironmentDefines(PackCompilerCapabilities caps) {
        List<StringPair> defines = new ArrayList<>();
        defines.add(new StringPair("MC_VERSION", "11202"));
        defines.add(new StringPair("MC_GL_VERSION", String.valueOf(caps.maxGlslVersion())));
        defines.add(new StringPair("MC_GLSL_VERSION", String.valueOf(caps.maxGlslVersion())));
        // The OS macro names the host's actual OS (Complementary audit INT-18;
        // this was an unconditional MC_OS_LINUX). An OS outside the three Iris
        // names gets no MC_OS_* define rather than a guessed one.
        String osMacro = osMacroName(System.getProperty("os.name", ""));
        if (osMacro != null) {
            defines.add(new StringPair(osMacro, ""));
        }
        // MC_NORMAL_MAP / MC_SPECULAR_MAP are defined exactly when their supply
        // exists: the current block atlas's stitch offered PBR companions for the
        // atlas the packs will sample (AtlasPbrCompanionSource, keyed to the same
        // atlas name the frame environment resolves against) - the INT-06 honesty
        // rule applied to environment macros: each define arrives only together
        // with its supply, and a companion kind the atlas does not carry keeps its
        // macro undefined. IRIS_TAG_SUPPORT stays deliberately undefined: there is
        // still no tag-condition machinery, so defining it would publish a
        // capability that does not exist.
        AtlasPbrCompanionSource.Companions pbrSupply = AtlasPbrCompanionSource.current();
        if (pbrSupply != null
                && pbrSupply.atlasTextureId() == LightmapIdSource.atlasTextureId()) {
            if (pbrSupply.hasNormals()) {
                defines.add(new StringPair("MC_NORMAL_MAP", ""));
            }
            if (pbrSupply.hasSpecular()) {
                defines.add(new StringPair("MC_SPECULAR_MAP", ""));
            }
        }
        // The PBR companions decode as LabPBR: publish the format's own define
        // list so packs can #ifdef their decode paths on it (the MC_TEXTURE_FORMAT_*
        // family is a capability macro - Iris and OptiFine emit theirs
        // unconditionally - while the per-atlas data presence stays gated on
        // MC_NORMAL_MAP / MC_SPECULAR_MAP above). The registered instance
        // carries no version, so only the unversioned name is claimed; a
        // versioned MC_TEXTURE_FORMAT_LAB_PBR_* lands with a verified version
        // leg, never guessed.
        TextureFormat labPbrFormat = TextureFormat.Registry.INSTANCE.create("lab-pbr", null);
        if (labPbrFormat != null) {
            labPbrFormat.getDefines().forEach(define -> defines.add(new StringPair(define, "")));
        }
        defines.add(new StringPair("MC_RENDER_QUALITY", "1.0"));
        defines.add(new StringPair("MC_SHADOW_QUALITY", "1.0"));
        defines.add(new StringPair("MC_HAND_DEPTH", Float.toString(HAND_DEPTH_SCALE)));
        defines.add(new StringPair("IS_IRIS", ""));
        // The colour-buffer count packs branch on (#if MAX_COLOR_BUFFERS >= 8):
        // publish the same limit the render-target table is built from, so the
        // define can never claim buffers the plan does not allocate.
        // IRIS_VERSION stays undefined - its value is a compatibility claim
        // for the maintainer to pick, not a number to guess here.
        defines.add(new StringPair("MAX_COLOR_BUFFERS",
                String.valueOf(IrisLimits.MAX_COLOR_BUFFERS)));
        defines.add(new StringPair("FACET_VULKAN", "130"));
        // Iris's render-stage macros: the values are the WorldRenderingPhase
        // ordinals, which is what the host feeds into the pack's renderStage
        // uniform per draw (Complementary's sky programs compare against them).
        String[] renderStages = {
                "NONE", "SKY", "SUNSET", "CUSTOM_SKY", "SUN", "MOON", "STARS", "VOID",
                "TERRAIN_SOLID", "TERRAIN_CUTOUT_MIPPED", "TERRAIN_CUTOUT", "ENTITIES",
                "BLOCK_ENTITIES", "DESTROY", "OUTLINE", "DEBUG", "HAND_SOLID",
                "TERRAIN_TRANSLUCENT", "TRIPWIRE", "PARTICLES", "CLOUDS", "RAIN_SNOW",
                "WORLD_BORDER", "HAND_TRANSLUCENT"};
        for (int i = 0; i < renderStages.length; i++) {
            defines.add(new StringPair("MC_RENDER_STAGE_" + renderStages[i], String.valueOf(i)));
        }
        return defines;
    }

    /** The {@code MC_OS_*} macro for an {@code os.name} value, or null when the OS is none of the three. */
    private static String osMacroName(String osName) {
        String lower = osName.toLowerCase(Locale.ROOT);
        if (lower.contains("windows")) {
            return "MC_OS_WINDOWS";
        }
        if (lower.contains("mac") || lower.contains("darwin")) {
            return "MC_OS_MAC";
        }
        if (lower.contains("linux") || lower.contains("unix")) {
            return "MC_OS_LINUX";
        }
        return null;
    }

    /**
     * One pass program's own mipmapped inputs, as target names (C-1a): the
     * program's {@code colortexNMipmapEnabled} declarations, mapped to the
     * {@code colortex<N>} targets the plan actually allocates. The union in
     * {@link #collectMipmappedBuffers} stays the allocation's sizing input; this
     * list is the per-pass read contract the executor generates chains for.
     */
    private static List<String> mipmappedInputNames(
            ProgramSource source, java.util.Collection<String> renderTargetNames) {
        return mipmappedInputNames(source, renderTargetNames, null);
    }

    /**
     * Resolves the subset of declared {@code colortexNMipmapEnabled} targets that
     * this pass's compiled SPIR-V can actually sample beyond mip level 0.
     * <p>
     * Packs routinely carry pack-wide {@code const bool colortexNMipmapEnabled = true}
     * declarations into passes that only read level 0 (e.g. BSL {@code composite6}/
     * {@code composite7} calling {@code texture2DLod(colortex1, uv, 0.0)}, or
     * Complementary {@code deferred1}/{@code composite6} calling
     * {@code texelFetch(colortex0/3, coord, 0)}). Skipping mip regeneration when the
     * SPIR-V binary provably never reads level &gt; 0 eliminates wasted mip-chain
     * passes with zero visual change.
     */
    private static List<String> mipmappedInputNames(
            ProgramSource source, java.util.Collection<String> renderTargetNames,
            PackSpirvCompiler.CompiledProgram compiled) {
        java.util.TreeSet<Integer> indices =
                new java.util.TreeSet<>(source.getDirectives().getMipmappedBuffers());
        if (indices.isEmpty()) {
            return List.of();
        }
        java.util.Set<Integer> spirvMipBindings = null;
        java.util.Map<String, Integer> targetToBinding = null;
        if (compiled != null && compiled.spirv() != null && compiled.spirv().fragmentWords() != null) {
            spirvMipBindings = spirvBindingsNeedingMips(compiled.spirv().fragmentWords());
            if (compiled.spirv().vertexWords() != null) {
                spirvMipBindings.addAll(spirvBindingsNeedingMips(compiled.spirv().vertexWords()));
            }
            targetToBinding = new java.util.HashMap<>();
            for (NamedDescriptorBinding b : compiled.namedBindings()) {
                if (b != null) {
                    String canon = org.soutalab.facet.core.shader.PackImageNames.canonical(b.name());
                    targetToBinding.put(canon, b.binding());
                }
            }
        }
        List<String> names = new ArrayList<>(indices.size());
        for (int index : indices) {
            String name = "colortex" + index;
            if (!renderTargetNames.contains(name)) {
                continue;
            }
            if (targetToBinding != null) {
                Integer binding = targetToBinding.get(name);
                if (binding == null || !spirvMipBindings.contains(binding)) {
                    continue;
                }
            }
            names.add(name);
        }
        return List.copyOf(names);
    }

    /**
     * Conservatively collects descriptor binding numbers in a SPIR-V module that
     * may sample mip level &gt; 0. Returns all bindings on malformed modules.
     */
    public static java.util.Set<Integer> spirvBindingsNeedingMips(int[] words) {
        java.util.Set<Integer> needed = new java.util.HashSet<>();
        if (words == null || words.length < 5 || words[0] != 0x07230203) {
            return needed;
        }
        java.util.Map<Integer, Integer> idToBinding = new java.util.HashMap<>();
        java.util.Set<Integer> zeroConsts = new java.util.HashSet<>();
        // Pass 1: collect Binding decorations, zero constants, and pointer/image propagation.
        int i = 5;
        while (i < words.length) {
            int wc = words[i] >>> 16;
            int op = words[i] & 0xFFFF;
            if (wc <= 0 || i + wc > words.length) {
                return needed;
            }
            if (op == 71 && wc >= 4 && words[i + 2] == 33) {
                // OpDecorate <target> Binding <binding>
                idToBinding.put(words[i + 1], words[i + 3]);
            } else if (op == 43 && wc == 4) {
                // OpConstant <type> <id> <val>: 0 (int 0 or +0.0f / -0.0f)
                if ((words[i + 3] & 0x7FFFFFFF) == 0) {
                    zeroConsts.add(words[i + 2]);
                }
            } else if (op == 46 && wc >= 3) {
                // OpConstantNull <type> <id>
                zeroConsts.add(words[i + 2]);
            } else if ((op == 61 || op == 65 || op == 66 || op == 100) && wc >= 4) {
                // OpLoad / OpAccessChain / OpInBoundsAccessChain / OpImage
                Integer b = idToBinding.get(words[i + 3]);
                if (b != null) {
                    idToBinding.put(words[i + 2], b);
                }
            } else if (op == 86 && wc >= 5) {
                // OpSampledImage <type> <id> <image> <sampler>
                Integer b = idToBinding.get(words[i + 3]);
                if (b == null) {
                    b = idToBinding.get(words[i + 4]);
                }
                if (b != null) {
                    idToBinding.put(words[i + 2], b);
                }
            }
            i += wc;
        }
        if (idToBinding.isEmpty()) {
            return needed;
        }
        // Pass 2: inspect all uses of image/sampler IDs.
        i = 5;
        while (i < words.length) {
            int wc = words[i] >>> 16;
            int op = words[i] & 0xFFFF;
            switch (op) {
                case 87, 89, 91, 93, 305, 307 -> {
                    // Implicit-LOD sample ops: may always read mip > 0.
                    if (wc >= 4) {
                        Integer b = idToBinding.get(words[i + 3]);
                        if (b != null) {
                            needed.add(b);
                        }
                    }
                }
                case 88, 92, 306 -> {
                    // Explicit-LOD sample (no dref): imageOperands at i+5.
                    if (wc >= 6) {
                        Integer b = idToBinding.get(words[i + 3]);
                        if (b != null && !isExplicitZeroLodOnly(words, i + 5, wc - 5, zeroConsts)) {
                            needed.add(b);
                        }
                    }
                }
                case 90, 94, 308 -> {
                    // Explicit-LOD sample (with dref): imageOperands at i+6.
                    if (wc >= 7) {
                        Integer b = idToBinding.get(words[i + 3]);
                        if (b != null && !isExplicitZeroLodOnly(words, i + 6, wc - 6, zeroConsts)) {
                            needed.add(b);
                        }
                    }
                }
                case 95, 313 -> {
                    // OpImageFetch / OpImageSparseFetch: imageOperands optional at i+5.
                    if (wc >= 6) {
                        Integer b = idToBinding.get(words[i + 3]);
                        if (b != null && !isFetchZeroLodOnly(words, i + 5, wc - 5, zeroConsts)) {
                            needed.add(b);
                        }
                    }
                }
                case 57 -> {
                    // OpFunctionCall: conservatively mark any sampler/image passed as an argument.
                    for (int a = 4; a < wc; a++) {
                        Integer b = idToBinding.get(words[i + a]);
                        if (b != null) {
                            needed.add(b);
                        }
                    }
                }
                case 105, 106 -> {
                    // OpImageQueryLod / OpImageQueryLevels
                    if (wc >= 4) {
                        Integer b = idToBinding.get(words[i + 3]);
                        if (b != null) {
                            needed.add(b);
                        }
                    }
                }
                default -> {
                    // Non-sampling ops (decorations, loads, queries of size/samples, etc.)
                }
            }
            i += wc;
        }
        return needed;
    }

    private static boolean isExplicitZeroLodOnly(
            int[] words, int operandsIdx, int remaining, java.util.Set<Integer> zeroConsts) {
        if (remaining < 2) {
            return false;
        }
        int mask = words[operandsIdx];
        // Require Lod (0x02), forbid Bias (0x01) and Grad (0x04) and MinLod (0x80).
        if ((mask & 0x02) == 0 || (mask & (0x01 | 0x04 | 0x80)) != 0) {
            return false;
        }
        // Lod is the first operand when Bias (0x01) is absent.
        return zeroConsts.contains(words[operandsIdx + 1]);
    }

    private static boolean isFetchZeroLodOnly(
            int[] words, int operandsIdx, int remaining, java.util.Set<Integer> zeroConsts) {
        if (remaining < 1) {
            return true;
        }
        int mask = words[operandsIdx];
        if ((mask & (0x01 | 0x04 | 0x80)) != 0) {
            return false;
        }
        if ((mask & 0x02) == 0) {
            return true;
        }
        return remaining >= 2 && zeroConsts.contains(words[operandsIdx + 1]);
    }

    /**
     * The union of every program's declared mipmapped colour buffers
     * ({@code colortexNMipmapEnabled} const directives, gathered per program at
     * load): a buffer is mipmapped when any program of the pack asks for it.
     */
    private Set<Integer> collectMipmappedBuffers(ProgramSet programSet, ProgramFallbackResolver resolver) {
        Set<Integer> mipmapped = new LinkedHashSet<>();
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            resolveTerrainSource(resolver, programSet, kind)
                    .filter(ProgramSource::isValid)
                    .ifPresent(src -> mipmapped.addAll(src.getDirectives().getMipmappedBuffers()));
        }
        for (ProgramId id : NON_TERRAIN_PROGRAM_IDS) {
            resolver.resolve(id)
                    .filter(ProgramSource::isValid)
                    .ifPresent(src -> mipmapped.addAll(src.getDirectives().getMipmappedBuffers()));
        }
        for (ProgramSource src : programSet.getBegin()) {
            mipmapped.addAll(src.getDirectives().getMipmappedBuffers());
        }
        for (ProgramSource src : programSet.getShadowComposite()) {
            mipmapped.addAll(src.getDirectives().getMipmappedBuffers());
        }
        for (ProgramSource src : programSet.getPrepare()) {
            mipmapped.addAll(src.getDirectives().getMipmappedBuffers());
        }
        for (ProgramSource src : programSet.getDeferred()) {
            mipmapped.addAll(src.getDirectives().getMipmappedBuffers());
        }
        for (ProgramSource src : programSet.getComposite()) {
            mipmapped.addAll(src.getDirectives().getMipmappedBuffers());
        }
        programSet.getCompositeFinal()
                .ifPresent(src -> mipmapped.addAll(src.getDirectives().getMipmappedBuffers()));
        // Compute programs declare the same consts, but they carry no
        // ProgramDirectives of their own, so their declarations are read off
        // the source directly. The setup group joins too: it is a program of
        // the pack like any other, and a buffer it writes under a mipmap
        // declaration needs the chain to exist - on current main it rides
        // computeGroupsOf's SETUP group like every other compute group.
        for (ComputeGroup computeGroup : computeGroupsOf(programSet)) {
            ComputeSource[][] groups = computeGroup.sources();
            if (groups == null) {
                continue;
            }
            for (ComputeSource[] group : groups) {
                if (group == null) {
                    continue;
                }
                for (ComputeSource cs : group) {
                    mipmapped.addAll(computeMipmappedBuffers(cs));
                }
            }
        }
        return mipmapped;
    }

    /**
     * One compute source's declared mipmapped colour buffers, resolved with
     * the key rules the graphics directives holder applies: a
     * {@code colortex<N>MipmapEnabled} or legacy target-name
     * {@code <name>MipmapEnabled} const bool, a literal {@code true} adds the
     * buffer and a literal {@code false} removes it, in source order.
     */
    private static Set<Integer> computeMipmappedBuffers(ComputeSource source) {
        if (source == null || !source.isValid()) {
            return Set.of();
        }
        String text = source.getSource().orElse(null);
        if (text == null) {
            return Set.of();
        }
        Set<Integer> buffers = new LinkedHashSet<>();
        for (ConstDirectiveParser.ConstDirective directive : ConstDirectiveParser.findDirectives(text)) {
            if (directive.getType() != ConstDirectiveParser.Type.BOOL) {
                continue;
            }
            Integer index = mipmappedBufferIndex(directive.getKey());
            if (index == null) {
                continue;
            }
            if ("true".equals(directive.getValue())) {
                buffers.add(index);
            } else if ("false".equals(directive.getValue())) {
                buffers.remove(index);
            }
        }
        return buffers;
    }

    /** The colour buffer index a {@code *MipmapEnabled} directive key names, or null when it names none. */
    static Integer mipmappedBufferIndex(String key) {
        String suffix = "MipmapEnabled";
        if (!key.endsWith(suffix)) {
            return null;
        }
        // The name is read from bounds in the key: cutting it (and then its
        // index digits) out copied both on every directive scan. The
        // rulings are unchanged - canonical spelling below is the old
        // name.equals("colortex" + index) read in place, and the legacy
        // lookup is the old indexOf(name) over the same list in order.
        int nameEnd = key.length() - suffix.length();
        if (key.startsWith("colortex") && nameEnd >= "colortex".length()) {
            // A digit run past sign-plus-ten-digits can only overflow or
            // fail the canonical spelling below, so it names no buffer
            // without scanning the whole run through the parser.
            if (nameEnd - "colortex".length() > 11) {
                return null;
            }
            try {
                int index = Integer.parseInt(key, "colortex".length(), nameEnd, 10);
                // Only canonically spelled names denote a buffer, mirroring
                // the blend/flip directive seats: colortex01 would otherwise
                // alias colortex1 and enable its mip chain instead of naming
                // no buffer like any other unknown directive key.
                String canonical = Integer.toString(index);
                return PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS.contains(index)
                        && nameEnd - "colortex".length() == canonical.length()
                        && key.regionMatches("colortex".length(), canonical, 0, canonical.length())
                        ? index : null;
            } catch (NumberFormatException e) {
                return null;
            }
        }
        for (int legacy = 0; legacy < PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.size(); legacy++) {
            String legacyName = PackRenderTargetDirectives.LEGACY_RENDER_TARGETS.get(legacy);
            if (legacyName.length() == nameEnd && key.regionMatches(0, legacyName, 0, nameEnd)) {
                return PackRenderTargetDirectives.BASELINE_SUPPORTED_RENDER_TARGETS.contains(legacy)
                        ? legacy : null;
            }
        }
        return null;
    }

    private List<RenderTargetSpec> buildRenderTargets(
            PackDirectives directives, boolean hasShadow, Set<Integer> mipmappedBuffers) {
        List<RenderTargetSpec> specs = new ArrayList<>();

        if (hasShadow) {
            PackShadowDirectives shadowDir = directives.getShadowDirectives();
            var depthSettings = shadowDir.getDepthSamplingSettings();
            for (int i = 0; i < 2; i++) {
                // The pack's per-buffer sampling settings carry the spec whole:
                // clear flag and clear colour (shadowcolorNClear / ClearColor and
                // their depth counterparts), the mip chain and the nearest filter.
                // The settings' own defaults are the pre-directive shape (clear
                // every frame to white), so an undeclared buffer is unchanged.
                var setting = i < depthSettings.size() ? depthSettings.get(i) : null;
                var depthClear = setting != null ? setting.getClearColor() : null;
                // The hardware filtering form, resolved here: the settings'
                // own false is both "declared false" and "never declared",
                // and only the declared false disables filtering - an
                // undeclared pack keeps the filtered default the executor
                // has always bound (both yardstick packs declare true, which
                // lands on the same form). The *Nearest flag stays the
                // separate, stronger word at the sampler seat.
                boolean hardwareFiltering = setting == null
                        || !setting.isHardwareFilteringSpecified()
                        || setting.getHardwareFiltering();
                specs.add(new RenderTargetSpec(
                        "shadowtex" + i, RenderTargetSpec.Kind.SHADOW_MAP, DEPTH_VK_FORMAT,
                        1.0f, false,
                        depthClear != null
                                ? new float[]{depthClear.x, depthClear.y, depthClear.z, depthClear.w}
                                : new float[]{1, 1, 1, 1},
                        setting == null || setting.getClear(),
                        setting != null && setting.getMipmap(),
                        1.0f, 0, 0,
                        false,
                        setting != null && setting.getNearest(),
                        hardwareFiltering));
            }
            var buffers = shadowDir.getColorSamplingSettings();
            for (int i = 0; i < buffers.size(); i++) {
                var setting = buffers.get(i);
                int vkFormat = setting.getFormat().getColorRenderableFallback().getVkFormat();
                var clearColor = setting.getClearColor();
                specs.add(new RenderTargetSpec(
                        "shadowcolor" + i,
                        RenderTargetSpec.Kind.SHADOW_COLOR,
                        vkFormat,
                        1.0f,
                        false,
                        new float[]{clearColor.x, clearColor.y, clearColor.z, clearColor.w},
                        setting.getClear(),
                        setting.getMipmap(),
                        1.0f, 0, 0,
                        false,
                        setting.getNearest(),
                        true));
            }
        }

        // Depth targets
        specs.add(new RenderTargetSpec(
                "depthtex0", RenderTargetSpec.Kind.DEPTH_TEXTURE, DEPTH_VK_FORMAT, 1.0f, false, new float[]{1, 1, 1, 1}));
        specs.add(new RenderTargetSpec(
                "depthtex1", RenderTargetSpec.Kind.DEPTH_TEXTURE, DEPTH_VK_FORMAT, 1.0f, false, new float[]{1, 1, 1, 1}));
        specs.add(new RenderTargetSpec(
                "depthtex2", RenderTargetSpec.Kind.DEPTH_TEXTURE, DEPTH_VK_FORMAT, 1.0f, false, new float[]{1, 1, 1, 1}));

        // Color targets (colortex0..N)
        PackRenderTargetDirectives rtDir = directives.getRenderTargetDirectives();
        Map<Integer, PackRenderTargetDirectives.RenderTargetSettings> rtSettings = rtDir.getRenderTargetSettings();
        int maxColorIndex = 7;
        for (int idx : rtSettings.keySet()) {
            if (idx > maxColorIndex) {
                maxColorIndex = idx;
            }
        }
        for (int i = 0; i <= maxColorIndex; i++) {
            PackRenderTargetDirectives.RenderTargetSettings setting = rtSettings.get(i);
            InternalTextureFormat fmt = setting != null ? setting.getInternalFormat() : InternalTextureFormat.RGBA;
            int vkFormat = fmt.getColorRenderableFallback().getVkFormat();
            float[] clear = new float[]{0, 0, 0, 0};
            boolean clearFromFog = false;
            var declaredClear = setting != null ? setting.getClearColor().orElse(null) : null;
            if (declaredClear != null) {
                clear = new float[]{declaredClear.x, declaredClear.y, declaredClear.z, declaredClear.w};
            } else if (i == 0) {
                // The Iris defaults for a buffer with no clear-colour directive
                // of its own (ClearPassCreator): colortex0 clears to the frame's
                // fog colour at alpha 1.0, colortex1 to solid white, every other
                // buffer to black. The fog colour is per-frame, so the spec only
                // carries the mark and the executor resolves it. Without this,
                // the sky region no gbuffer draw covers - everything below the
                // horizon past the terrain's edge, which the dome plane does not
                // reach - started each frame from black instead of the fog
                // colour and presented as a near-black band (R-188).
                clearFromFog = true;
            } else if (i == 1) {
                clear = new float[]{1, 1, 1, 1};
            }
            // The pack's own per-target directives ride into the plan: the clear
            // flag (colortexNClear) decides load behaviour at the executor, the
            // mipmap union asks for a mip chain, and a size.buffer.* override
            // pins the target's extent per axis - relative axes scale the view
            // extent, absolute axes fix the pixel size.
            boolean clearTarget = setting == null || setting.shouldClear();
            float scaleX = 1.0f;
            float scaleY = 1.0f;
            int fixedWidth = 0;
            int fixedHeight = 0;
            var sizeOverride = directives.getTextureScaleOverride(i);
            if (sizeOverride.isPresent()) {
                org.soutalab.facet.shader.model.TextureScaleOverride override = sizeOverride.get();
                if (override.isXRelative) {
                    scaleX = override.relativeX;
                } else {
                    fixedWidth = override.sizeX;
                }
                if (override.isYRelative) {
                    scaleY = override.relativeY;
                } else {
                    fixedHeight = override.sizeY;
                }
            }
            specs.add(new RenderTargetSpec(
                    "colortex" + i,
                    RenderTargetSpec.Kind.COLOR_TEXTURE,
                    vkFormat,
                    scaleX,
                    true,
                    clear,
                    clearTarget,
                    mipmappedBuffers.contains(i),
                    scaleY,
                    fixedWidth,
                    fixedHeight,
                    clearFromFog,
                    false,
                    true));
        }

        return specs;
    }

    /**
     * The plan's custom images, from the pack's parsed {@code image.*}
     * directives: the executor allocates exactly these, in GENERAL layout, and
     * binds them by their sampler name.
     */
    private List<PackExecutionPlan.CustomImageSpec> buildCustomImages(ShaderPack pack) {
        List<PackExecutionPlan.CustomImageSpec> images = new ArrayList<>();
        pack.getCustomImages().forEach((name, info) -> images.add(new PackExecutionPlan.CustomImageSpec(
                info.name(),
                info.samplerName(),
                info.internalTextureFormat().getVkFormat(),
                info.width(),
                info.height(),
                info.depth(),
                info.clear(),
                info.isRelative() ? info.relativeWidth() : 0.0f,
                info.isRelative() ? info.relativeHeight() : 0.0f,
                switch (info.target()) {
                    case TEXTURE_1D -> PackExecutionPlan.CustomImageSpec.Dimensionality.ONE;
                    case TEXTURE_3D -> PackExecutionPlan.CustomImageSpec.Dimensionality.THREE;
                    case TEXTURE_2D, TEXTURE_RECTANGLE ->
                            PackExecutionPlan.CustomImageSpec.Dimensionality.TWO;
                })));
        return images;
    }

    /**
     * Drops the snapshot machinery no program of this pack samples (P0-2).
     * The reference oracle is the compiled programs' named bindings - the
     * same table the executor resolves descriptor writes from, so a sampler
     * absent from it cannot reach the target at all (it binds a placeholder)
     * - canonicalised exactly as {@link #addSampledTargets} canonicalises
     * (storage-image spellings fold to their target, hardware-sampler
     * spellings to the depth target they sample).
     * <p>
     * The depth snapshot is referenced under either of its two names:
     * {@code depthtex2} is {@code depthtex1}'s content under a second name
     * (the alias in {@code PackAttachments}), so a pack sampling only
     * {@code depthtex2} still needs the copy. When neither name is sampled,
     * the copy pass and both targets leave the plan - no image is allocated
     * and no per-frame copy is recorded. {@code shadowtex1} follows the same
     * rule: unreferenced, its spec leaves the plan and the executor's shadow
     * snapshot (which keys off the target's presence) never runs. A sampled
     * target's spec - and with it the pack's per-buffer sampling directives
     * the spec carries - is untouched.
     */
    private static void pruneUnreferencedSnapshots(
            List<RenderTargetSpec> renderTargets, List<OrderedPass> passes,
            Map<String, List<NamedDescriptorBinding>> namedBindings) {
        Set<String> referenced = new LinkedHashSet<>();
        for (List<NamedDescriptorBinding> bindings : namedBindings.values()) {
            if (bindings == null) {
                continue;
            }
            for (NamedDescriptorBinding binding : bindings) {
                if (binding == null) {
                    continue;
                }
                String targetName = org.soutalab.facet.core.shader.PackImageNames.canonical(
                        binding.name());
                if (binding.kind()
                        != org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                    targetName = org.soutalab.facet.core.shader.PackImageNames
                            .hardwareSamplerTarget(targetName);
                }
                referenced.add(targetName);
            }
        }
        if (!referenced.contains("depthtex1") && !referenced.contains("depthtex2")) {
            passes.removeIf(pass -> pass instanceof OrderedPass.DepthCopyPass copy
                    && copy.destinationTarget().equals("depthtex1"));
            renderTargets.removeIf(spec -> spec.name().equals("depthtex1")
                    || spec.name().equals("depthtex2"));
        } else if (referenced.contains("depthtex1") && referenced.contains("depthtex2")) {
            // R-333 (Plan D - hand depth echo): when a pack consumes both
            // depthtex1 (no-translucent, with-hand) and depthtex2 (no-translucent,
            // no-hand), keep depthtex2 distinct and arm the hand pass to echo
            // hand depth into depthtex1 after drawing into depthtex0.
            for (int i = 0; i < passes.size(); i++) {
                if (passes.get(i) instanceof OrderedPass.HandPass hand) {
                    passes.set(i, new OrderedPass.HandPass(
                            hand.name(), hand.inputTargets(), hand.outputTargets(),
                            hand.barrier(), true));
                }
            }
        }
        if (!referenced.contains("shadowtex1")) {
            renderTargets.removeIf(spec -> spec.name().equals("shadowtex1"));
        }
    }

    /**
     * P1-5: compute on-demand {@code pingPong} flags for {@code colortex0..N}
     * and {@code shadowcolor0..N} from the compiled pass graph. Only targets
     * actually flipped by a fullscreen pass (including {@code shadowcomp}) or
     * feedback-isolated (both sampled and written by a GBuffer/Hand stage)
     * allocate a ping-pong pair; all other color targets allocate a single
     * image, cutting VRAM and LLC pressure on iGPU/dGPU.
     *
     * <p>Depth targets are in scope for the same reason (q-facet-v040-0224,
     * the VUID 00344/09600 seat): the G-buffer stage's output list always
     * carries {@code depthtex0} as its depth attachment, and a stage whose
     * programs also sample {@code depthtex0} (the translucent half's soft
     * particles / water, the hand) would otherwise sample the very image the
     * scope attaches - a same-scope feedback loop no barrier folding can
     * legalise. {@code depthtex1}/{@code depthtex2} are never stage outputs,
     * so only {@code depthtex0} can enter the flipped set as a depth target.
     */
    private static void refineColorPingPong(
            List<RenderTargetSpec> renderTargets, List<OrderedPass> passes) {
        Set<String> flipped = new LinkedHashSet<>();
        for (OrderedPass pass : passes) {
            if (pass instanceof OrderedPass.BeginPass p) {
                flipped.addAll(p.flipTargets());
            } else if (pass instanceof OrderedPass.ShadowCompositePass p) {
                flipped.addAll(p.flipTargets());
            } else if (pass instanceof OrderedPass.PreparePass p) {
                flipped.addAll(p.flipTargets());
            } else if (pass instanceof OrderedPass.DeferredPass p) {
                flipped.addAll(p.flipTargets());
            } else if (pass instanceof OrderedPass.CompositePass p) {
                flipped.addAll(p.flipTargets());
            } else if (pass instanceof OrderedPass.GBufferPass p) {
                for (String out : p.outputTargets()) {
                    if (p.inputTargets().contains(out)) {
                        flipped.add(out);
                    }
                }
            } else if (pass instanceof OrderedPass.HandPass p) {
                for (String out : p.outputTargets()) {
                    if (p.inputTargets().contains(out)) {
                        flipped.add(out);
                    }
                }
            }
        }
        for (int i = 0; i < renderTargets.size(); i++) {
            RenderTargetSpec spec = renderTargets.get(i);
            if ((spec.kind() == RenderTargetSpec.Kind.COLOR_TEXTURE
                    || spec.kind() == RenderTargetSpec.Kind.SHADOW_COLOR
                    || spec.kind() == RenderTargetSpec.Kind.DEPTH_TEXTURE)
                    && spec.pingPong() != flipped.contains(spec.name())) {
                renderTargets.set(i, new RenderTargetSpec(
                        spec.name(),
                        spec.kind(),
                        spec.format(),
                        spec.sizeScale(),
                        flipped.contains(spec.name()),
                        spec.clearColor(),
                        spec.clear(),
                        spec.mipmapEnabled(),
                        spec.sizeScaleY(),
                        spec.fixedWidth(),
                        spec.fixedHeight(),
                        spec.clearColorFromFog(),
                        spec.nearestFilter(),
                        spec.hardwareFiltering()));
            }
        }
    }

    private List<OrderedPass> buildOrderedPasses(
            ProgramSet programSet,
            PackDirectives directives,
            boolean hasShadowPass,
            PackCompilerCapabilities caps,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            Map<String, int[]> computeModules,
            Map<String, org.soutalab.facet.shader.shaderpack.IndirectPointer> computeIndirectPointers,
            Map<TerrainPassKind, List<String>> terrainDrawTargets,
            Map<String, List<String>> nonTerrainDrawTargets,
            Set<String> renderTargetNames,
            PackUniformLayout uniformLayout,
            EnablementFilter enablement,
            Set<String> translucentCatalogNames) {
        boolean programParallel = org.soutalab.facet.core.FacetDebugFlags
                .probeBool("facet.pack.programParallel", true);
        if (programParallel) {
            precompileOrderedPassPrograms(programSet, directives, hasShadowPass, caps,
                    uniformLayout, enablement);
        }
        try {
        List<OrderedPass> passes = new ArrayList<>();
        BarrierTracker barriers = new BarrierTracker();

        // Setup compute passes head the plan: they initialise the state the
        // frame's passes consume. The executor dispatches them on its first
        // frame for the plan and on extent changes only (ComputeStage.SETUP),
        // which is the load-time execution the pack format specifies.
        addComputePasses(passes, new ComputeSource[][]{programSet.getSetup()},
                PackExecutionPlan.OrderedPass.ComputeStage.SETUP, directives,
                namedBindings, computeModules, computeIndirectPointers,
                renderTargetNames, uniformLayout, enablement, barriers);

        // Begin passes at the head of the frame, each graphics program ahead of
        // its own compute companions (hunt H2-05: the begin graphics programs
        // were never planned at all - only their compute companions were, so a
        // pack's begin.fsh silently never ran).
        ProgramSource[] beginSources = programSet.getBegin();
        ComputeSource[][] beginCompute = programSet.getBeginCompute();
        for (int i = 0; i < Math.max(beginSources.length, beginCompute.length); i++) {
            if (i < beginSources.length) {
                ProgramSource src = beginSources[i];
                compileFullscreenPass(src, directives, caps, uniformLayout, TextureStage.BEGIN,
                        enablement).ifPresent(compiled -> {
                    namedBindings.put(src.getName(), compiled.namedBindings());
                    List<String> outputs = drawBufferNames(src.getDirectives());
                    BarrierSpec barrier = passes.isEmpty()
                            ? BarrierSpec.NONE
                            : barriers.consumeBeginOrShadowBarrier();
                    barriers.noteGraphicsBindings(compiled.namedBindings());
                    passes.add(new OrderedPass.BeginPass(
                            src.getName(),
                            compiled.spirv(),
                            boundInputs(compiled.namedBindings(), renderTargetNames),
                            outputs,
                            barrier,
                            fullscreenFlips(src, outputs, renderTargetNames),
                            viewportOf(src)));
                });
            }
            if (i < beginCompute.length) {
                addComputePasses(passes, new ComputeSource[][]{beginCompute[i]},
                        PackExecutionPlan.OrderedPass.ComputeStage.BEGIN, directives,
                        namedBindings, computeModules, computeIndirectPointers,
                        renderTargetNames, uniformLayout, enablement, barriers);
            }
        }

        // The prepare block runs ahead of the shadow stage when the pack sets
        // prepareBeforeShadow, and in its canonical place after it otherwise.
        if (directives.isPrepareBeforeShadow()) {
            addPreparePasses(passes, programSet, directives, caps, namedBindings,
                    computeModules, computeIndirectPointers, renderTargetNames,
                    uniformLayout, enablement, barriers);
        }

        // Shadow stage
        if (hasShadowPass) {
            // The pack's content directives shape the stage: terrain shadow
            // rendering off empties the kind list (the stage then draws only
            // its Lane 2 casters), translucent shadow rendering off drops the
            // translucent kind, and the entity / block-entity directives ride
            // on the pass for the executor's shadow window.
            PackShadowDirectives shadowDir = directives.getShadowDirectives();
            List<TerrainPassKind> shadowKinds = new ArrayList<>();
            if (shadowDir.shouldRenderTerrain()) {
                shadowKinds.add(TerrainPassKind.SHADOW_SOLID);
                shadowKinds.add(TerrainPassKind.SHADOW_CUTOUT);
                if (shadowDir.shouldRenderTranslucent()) {
                    shadowKinds.add(TerrainPassKind.SHADOW_TRANSLUCENT);
                }
            }
            // The stage attaches exactly the shadow colours its programs declare as
            // draw targets - the union over the terrain shadow kinds and the shadow
            // program, in target-index order so attachment position == shadowcolor
            // index for every program in the stage. The executor copies opaque depth
            // into shadowtex1 outside rendering. Naming it as a second depth
            // attachment here made the scope builder demote it to a
            // colour attachment, the composition both packs died on at shadow
            // generation time (PACK-CONFIRM-LEG-VERDICTS-2026-11-29).
            List<String> shadowOutputs = new ArrayList<>();
            shadowOutputs.add("shadowtex0");
            shadowOutputs.addAll(shadowColorUnion(terrainDrawTargets, nonTerrainDrawTargets));
            List<String> shadowInputs = new ArrayList<>();
            for (TerrainPassKind kind : shadowKinds) {
                addSampledTargets(shadowInputs, namedBindings.get("terrain:" + kind.name()),
                        renderTargetNames);
            }
            addSampledTargets(shadowInputs, namedBindings.get("shadow"), renderTargetNames);
            BarrierSpec shadowBarrier = passes.isEmpty()
                    ? BarrierSpec.NONE
                    : barriers.consumeBeginOrShadowBarrier();
            barriers.noteDepthWrite();
            for (TerrainPassKind kind : shadowKinds) {
                barriers.noteGraphicsBindings(namedBindings.get("terrain:" + kind.name()));
            }
            barriers.noteGraphicsBindings(namedBindings.get("shadow"));
            barriers.noteGraphicsBindings(namedBindings.get("shadow_water"));
            passes.add(new OrderedPass.ShadowPass(
                    "shadow",
                    List.copyOf(shadowKinds),
                    List.copyOf(shadowInputs),
                    List.copyOf(shadowOutputs),
                    shadowBarrier,
                    shadowDir.shouldRenderEntities(),
                    shadowDir.shouldRenderBlockEntities(),
                    shadowDir.getDistanceRenderMul(),
                    shadowDir.isDistanceRenderMulExplicit(),
                    shadowDir.getEntityShadowDistanceMul(),
                    shadowDir.shouldRenderPlayer(),
                    new ShadowCulling(shadowDir.isSafeZoneRequested()
                            ? shadowDir.getVoxelDistance() : 0.0f)));

            // The shadow stage's compute runs AFTER the shadow rendering: the
            // shadow companions (shadow.csh) and the shadowcomp programs read
            // the shadow targets the stage just wrote. Placing them ahead of
            // the ShadowPass (the previous shape) made them consume the prior
            // frame's - or no - shadow data.
            addComputePasses(passes, new ComputeSource[][]{programSet.getShadowCompute()},
                    PackExecutionPlan.OrderedPass.ComputeStage.SHADOW, directives,
                    namedBindings, computeModules, computeIndirectPointers,
                    renderTargetNames, uniformLayout, enablement, barriers);
        }

        // The shadowcomp programs, graphics ahead of their compute companions,
        // planned whether or not the pack has a shadow graphics pass (hunt
        // C4-05: the group sat inside the hasShadowPass branch, so a pack
        // shipping shadowcomp without a shadow program lost it whole - and
        // hunt H2-05: the shadowcomp graphics programs were never planned at
        // all). A graphics program whose declared shadow colours do not exist
        // as render targets stays unplanned, the same end state the compute
        // side reaches by intersecting its edges with the target table.
        ProgramSource[] shadowCompSources = programSet.getShadowComposite();
        ComputeSource[][] shadowCompCompute = programSet.getShadowCompCompute();
        for (int i = 0; i < Math.max(shadowCompSources.length, shadowCompCompute.length); i++) {
            if (i < shadowCompSources.length) {
                ProgramSource src = shadowCompSources[i];
                compileFullscreenPass(src, directives, caps, uniformLayout, TextureStage.SHADOWCOMP,
                        enablement).ifPresent(compiled -> {
                    List<String> outputs = new ArrayList<>(
                            drawTargetNames(src.getDirectives(), true));
                    outputs.retainAll(renderTargetNames);
                    if (outputs.isEmpty()) {
                        return;
                    }
                    namedBindings.put(src.getName(), compiled.namedBindings());
                    BarrierSpec shadowCompBarrier = barriers.consumeFullscreenBarrier();
                    barriers.noteGraphicsBindings(compiled.namedBindings());
                    passes.add(new OrderedPass.ShadowCompositePass(
                            src.getName(),
                            compiled.spirv(),
                            boundInputs(compiled.namedBindings(), renderTargetNames),
                            List.copyOf(outputs),
                            shadowCompBarrier,
                            // The flip seat decides this pass's flips too
                            // (issue #429 section 8-1): the implicit draw-buffer
                            // flips plus the pack's explicit flip.shadowcomp.*
                            // directives, resolved by fullscreenFlips against
                            // the shadow colour namespace the targets already
                            // carry - no call-site decision of its own.
                            fullscreenFlips(src, outputs, renderTargetNames),
                            viewportOf(src)));
                });
            }
            if (i < shadowCompCompute.length) {
                addComputePasses(passes, new ComputeSource[][]{shadowCompCompute[i]},
                        PackExecutionPlan.OrderedPass.ComputeStage.SHADOW, directives,
                        namedBindings, computeModules, computeIndirectPointers,
                        renderTargetNames, uniformLayout, enablement, barriers);
            }
        }

        if (!directives.isPrepareBeforeShadow()) {
            addPreparePasses(passes, programSet, directives, caps, namedBindings,
                    computeModules, computeIndirectPointers, renderTargetNames,
                    uniformLayout, enablement, barriers);
        }

        // GBuffer stage
        // The stage's attachment set is the union of the draw targets its programs
        // declare (terrain kinds + the non-shadow catalog programs the stage's
        // windows draw), in target-index order, plus the depth target. The old
        // fixed [colortex0, depthtex0] scope left every wider program rendering
        // into attachments the scope never declared - its pipelines carry the
        // full draw-buffer format list - and its declared inputs covered only
        // three shadow names while sampling is name-driven in the executor
        // (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F2: the 00344/09592/09600 family).
        List<TerrainPassKind> opaqueKinds = List.of(
                TerrainPassKind.MAIN_SOLID, TerrainPassKind.MAIN_CUTOUT);
        List<TerrainPassKind> translucentKinds = List.of(TerrainPassKind.MAIN_TRANSLUCENT);
        // The halves' declared inputs are split by which half actually samples
        // them (ledger R-200, hunt O-3): the executor derives each half's
        // feedback-isolated targets from its declared inputs, and one union
        // list made the translucent half treat every ping-pong target any
        // opaque program samples as feedback - drawing into the stale back
        // image and flipping the deferred-lit opaque scene away. The shadow
        // catalog programs run in the shadow stage, not here, so neither half
        // inherits their sampled targets (the shadow stage's own input list
        // covers them). The attachment scope (outputs) stays one shared
        // contract; only the input lists are split in scope as well as time.
        List<String> shadowSeed = hasShadowPass
                ? List.of("shadowtex0", "shadowtex1", "shadowcolor0") : List.of();
        List<String> opaqueInputs = new ArrayList<>(shadowSeed);
        List<String> translucentInputs = new ArrayList<>(shadowSeed);
        for (TerrainPassKind kind : opaqueKinds) {
            addSampledTargets(opaqueInputs, namedBindings.get("terrain:" + kind.name()),
                    renderTargetNames);
        }
        addSampledTargets(translucentInputs,
                namedBindings.get("terrain:" + TerrainPassKind.MAIN_TRANSLUCENT.name()),
                renderTargetNames);
        for (Map.Entry<String, List<String>> catalog : nonTerrainDrawTargets.entrySet()) {
            if (isShadowCatalogProgram(catalog.getKey())) {
                continue;
            }
            addSampledTargets(translucentCatalogNames.contains(catalog.getKey())
                            ? translucentInputs : opaqueInputs,
                    namedBindings.get(catalog.getKey()), renderTargetNames);
        }
        List<String> gbufferOutputs = new ArrayList<>(
                gbufferColorUnion(terrainDrawTargets, nonTerrainDrawTargets));
        gbufferOutputs.add("depthtex0");
        // The Iris/OptiFine canonical stage order (T0-7): the G-buffer stage splits
        // around the deferred passes. The opaque half (solid/cutout terrain, sky,
        // entities) renders first; depthtex0 is then snapshotted into depthtex1,
        // so the deferred passes - and everything after them - read the depth of
        // the opaque scene only: depthtex1 is the no-translucent snapshot and
        // depthtex2 the no-translucent, no-handheld one (the OptiFine
        // depth-buffer contract, H3-07; both separations are built by snapshot
        // placement, never by withholding depth writes). The two names sit at
        // the same placement point, so they denote the same content by
        // construction: the plan carries ONE copy (into depthtex1) and
        // PackAttachments aliases depthtex2 onto depthtex1's image instead of
        // paying a second full-screen copy for a bit-identical result (P0-2;
        // if a future placement change ever seats the hand between the two
        // snapshot points, depthtex2 needs its own copy pass back). The deferred
        // passes light that scene; and only then does the translucent half
        // (water terrain, weather/particle tail) draw over it, its depth landing
        // in depthtex0 alone, followed by the hand in its own pass (EXE-04):
        // the hand is seated after the snapshot, so it leaks into neither name.
        // The halves share the output list - the stage's attachment scope is one
        // contract, split in time - while their input lists are split per half
        // (O-3, above). The depthtex semantics this order implements are
        // canonical for depth textures.
        BarrierSpec gbufferEntryBarrier = barriers.consumeGBufferEntryBarrier(hasShadowPass);
        barriers.noteDepthWrite();
        passes.add(new OrderedPass.GBufferPass(
                "gbuffers",
                opaqueKinds,
                List.copyOf(opaqueInputs),
                List.copyOf(gbufferOutputs),
                gbufferEntryBarrier,
                false));
        passes.add(new OrderedPass.DepthCopyPass(
                "depthtex1-copy", "depthtex0", "depthtex1", BarrierSpec.NONE));

        // Deferred passes, each followed by its own compute companions.
        ProgramSource[] deferredSources = programSet.getDeferred();
        ComputeSource[][] deferredCompute = programSet.getDeferredCompute();
        for (int i = 0; i < deferredSources.length; i++) {
            ProgramSource src = deferredSources[i];
            compileFullscreenPass(src, directives, caps, uniformLayout, TextureStage.DEFERRED, enablement)
                    .ifPresent(compiled -> {
                namedBindings.put(src.getName(), compiled.namedBindings());
                List<String> outputs = drawBufferNames(src.getDirectives());
                BarrierSpec deferredBarrier = barriers.consumeFullscreenBarrier();
                barriers.noteGraphicsBindings(compiled.namedBindings());
                passes.add(new OrderedPass.DeferredPass(
                        src.getName(),
                        compiled.spirv(),
                        boundInputs(compiled.namedBindings(), renderTargetNames),
                        outputs,
                        deferredBarrier,
                        fullscreenFlips(src, outputs, renderTargetNames),
                        viewportOf(src),
                        fullscreenBlendSpec(src),
                        mipmappedInputNames(src, renderTargetNames, compiled)));
            });
            if (i < deferredCompute.length) {
                addComputePasses(passes, new ComputeSource[][]{deferredCompute[i]},
                        PackExecutionPlan.OrderedPass.ComputeStage.DEFERRED, directives,
                        namedBindings, computeModules, computeIndirectPointers,
                        renderTargetNames, uniformLayout, enablement, barriers);
            }
        }

        BarrierSpec translucentBarrier = barriers.consumeGBufferSubpassBarrier();
        barriers.noteDepthWrite();
        passes.add(new OrderedPass.GBufferPass(
                "gbuffers_translucent",
                translucentKinds,
                List.copyOf(translucentInputs),
                List.copyOf(gbufferOutputs),
                translucentBarrier,
                true));

        // The hand pass (EXE-04), seated between the depthtex2 snapshot and the
        // composite passes over the G-buffer stage's attachment scope. Its input
        // list is the hand program's own sampled targets (over the same shadow
        // floor the G-buffer halves declare), not the stage union: the executor's
        // feedback isolation engages for exactly the targets the hand samples,
        // and every other output accumulates on the read image the translucent
        // half produced.
        List<String> handInputs = new ArrayList<>(
                hasShadowPass ? List.of("shadowtex0", "shadowtex1", "shadowcolor0") : List.of());
        addSampledTargets(handInputs, namedBindings.get("gbuffers_hand"), renderTargetNames);
        addSampledTargets(handInputs, namedBindings.get("gbuffers_hand_water"), renderTargetNames);
        BarrierSpec handBarrier = barriers.consumeGBufferSubpassBarrier();
        barriers.noteDepthWrite();
        passes.add(new OrderedPass.HandPass(
                "gbuffers_hand",
                List.copyOf(handInputs),
                List.copyOf(gbufferOutputs),
                handBarrier));

        // Composite passes, each followed by its own compute companions.
        ProgramSource[] compositeSources = programSet.getComposite();
        ComputeSource[][] compositeCompute = programSet.getCompositeCompute();
        for (int i = 0; i < compositeSources.length; i++) {
            ProgramSource src = compositeSources[i];
            compileFullscreenPass(src, directives, caps, uniformLayout,
                    TextureStage.COMPOSITE_AND_FINAL, enablement).ifPresent(compiled -> {
                namedBindings.put(src.getName(), compiled.namedBindings());
                List<String> outputs = drawBufferNames(src.getDirectives());
                BarrierSpec compositeBarrier = barriers.consumeFullscreenBarrier();
                barriers.noteGraphicsBindings(compiled.namedBindings());
                passes.add(new OrderedPass.CompositePass(
                        src.getName(),
                        compiled.spirv(),
                        boundInputs(compiled.namedBindings(), renderTargetNames),
                        outputs,
                        compositeBarrier,
                        fullscreenFlips(src, outputs, renderTargetNames),
                        viewportOf(src),
                        fullscreenBlendSpec(src),
                        mipmappedInputNames(src, renderTargetNames, compiled)));
            });
            if (i < compositeCompute.length) {
                addComputePasses(passes, new ComputeSource[][]{compositeCompute[i]},
                        PackExecutionPlan.OrderedPass.ComputeStage.COMPOSITE, directives,
                        namedBindings, computeModules, computeIndirectPointers,
                        renderTargetNames, uniformLayout, enablement, barriers);
            }
        }

        // Final pass -> Swapchain directly (P5), then its compute companions.
        boolean finalPlanned = false;
        Optional<ProgramSource> packFinal = programSet.getCompositeFinal();
        if (packFinal.isPresent()) {
            ProgramSource src = packFinal.get();
            Optional<PackSpirvCompiler.CompiledProgram> compiled = compileFullscreenPass(
                    src, directives, caps, uniformLayout,
                    TextureStage.COMPOSITE_AND_FINAL, enablement, true);
            if (compiled.isPresent()) {
                namedBindings.put(src.getName(), compiled.get().namedBindings());
                // Presentation adds no flip (semantics F4): a flip.final.*
                // directive is seatless here too, so warn instead of
                // dropping it silently (issue #429 section 8-1).
                warnOnSeatlessFlips(src, new LinkedHashSet<>());
                BarrierSpec finalBarrier = barriers.consumeFinalBarrier();
                barriers.noteGraphicsBindings(compiled.get().namedBindings());
                passes.add(new OrderedPass.FinalPass(
                        src.getName(),
                        compiled.get().spirv(),
                        boundInputs(compiled.get().namedBindings(), renderTargetNames),
                        finalBarrier,
                        viewportOf(src),
                        fullscreenBlendSpec(src),
                        mipmappedInputNames(src, renderTargetNames, compiled.get())));
                finalPlanned = true;
            }
        }
        if (!finalPlanned) {
            // The present fallback (BH19-1): in the Iris/OptiFine model the
            // final program is optional - a pack without one presents the
            // composite chain's output (colortex0) directly. A plan with no
            // FinalPass at all made the executor report every frame's final
            // as skipped, so the runtime settled each attempt as a frame
            // failure and the activation machine terminally FAILED the pack
            // after three strikes, at full recording cost per attempt. The
            // compiler therefore synthesizes the missing final from the
            // built-in passthrough program (compilePresentFinal below),
            // under the pack final's own name, whenever the pack's final did
            // not enter the plan - no final source, an invalid source, or
            // the final disabled through program.final.enabled=false. A
            // final that is present but fails to compile still fails the
            // whole pack compile, as before: compilation errors throw out of
            // compileFullscreenPass and never reach this fallback.
            Optional<PackSpirvCompiler.CompiledProgram> present = compilePresentFinal(
                    directives, caps, uniformLayout);
            if (present.isPresent()) {
                namedBindings.put(PRESENT_FINAL_NAME, present.get().namedBindings());
                passes.add(new OrderedPass.FinalPass(
                        PRESENT_FINAL_NAME,
                        present.get().spirv(),
                        boundInputs(present.get().namedBindings(), renderTargetNames),
                        barriers.consumeFinalBarrier(),
                        PackExecutionPlan.PassViewport.FULL));
            } else {
                ShaderLogger.LOGGER.warn(
                        "The built-in present program did not compile; this pack's plan"
                                + " carries no final pass and its frames cannot be presented");
            }
        }
        addComputePasses(passes, new ComputeSource[][]{programSet.getFinalCompute()},
                PackExecutionPlan.OrderedPass.ComputeStage.FINAL, directives,
                namedBindings, computeModules, computeIndirectPointers,
                renderTargetNames, uniformLayout, enablement, barriers);

        return passes;
        } finally {
            activePrecompiledFullscreen = null;
            activePrecompiledCompute = null;
        }
    }

    private void precompileOrderedPassPrograms(
            ProgramSet programSet,
            PackDirectives directives,
            boolean hasShadowPass,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout,
            EnablementFilter enablement) {
        Map<ProgramSource, java.util.concurrent.Future<Optional<PackSpirvCompiler.CompiledProgram>>> fsFutures =
                new java.util.IdentityHashMap<>();
        Map<ComputeSource, java.util.concurrent.Future<ComputeCompileOutcome>> csFutures =
                new java.util.IdentityHashMap<>();
        submitFullscreenArray(fsFutures, programSet.getBegin(), directives, caps, uniformLayout,
                TextureStage.BEGIN, enablement, false);
        if (directives.isPrepareBeforeShadow()) {
            submitFullscreenArray(fsFutures, programSet.getPrepare(), directives, caps, uniformLayout,
                    TextureStage.PREPARE, enablement, false);
        }
        submitFullscreenArray(fsFutures, programSet.getShadowComposite(), directives, caps, uniformLayout,
                TextureStage.SHADOWCOMP, enablement, false);
        if (!directives.isPrepareBeforeShadow()) {
            submitFullscreenArray(fsFutures, programSet.getPrepare(), directives, caps, uniformLayout,
                    TextureStage.PREPARE, enablement, false);
        }
        submitFullscreenArray(fsFutures, programSet.getDeferred(), directives, caps, uniformLayout,
                TextureStage.DEFERRED, enablement, false);
        submitFullscreenArray(fsFutures, programSet.getComposite(), directives, caps, uniformLayout,
                TextureStage.COMPOSITE_AND_FINAL, enablement, false);
        programSet.getCompositeFinal().ifPresent(src -> submitFullscreenOne(
                fsFutures, src, directives, caps, uniformLayout,
                TextureStage.COMPOSITE_AND_FINAL, enablement, true));

        submitComputeGroups(csFutures, new ComputeSource[][]{programSet.getSetup()},
                PackExecutionPlan.OrderedPass.ComputeStage.SETUP, directives, uniformLayout, enablement);
        submitComputeGroups(csFutures, programSet.getBeginCompute(),
                PackExecutionPlan.OrderedPass.ComputeStage.BEGIN, directives, uniformLayout, enablement);
        if (directives.isPrepareBeforeShadow()) {
            submitComputeGroups(csFutures, programSet.getPrepareCompute(),
                    PackExecutionPlan.OrderedPass.ComputeStage.PREPARE, directives, uniformLayout, enablement);
        }
        if (hasShadowPass) {
            submitComputeGroups(csFutures, new ComputeSource[][]{programSet.getShadowCompute()},
                    PackExecutionPlan.OrderedPass.ComputeStage.SHADOW, directives, uniformLayout, enablement);
        }
        submitComputeGroups(csFutures, programSet.getShadowCompCompute(),
                PackExecutionPlan.OrderedPass.ComputeStage.SHADOW, directives, uniformLayout, enablement);
        if (!directives.isPrepareBeforeShadow()) {
            submitComputeGroups(csFutures, programSet.getPrepareCompute(),
                    PackExecutionPlan.OrderedPass.ComputeStage.PREPARE, directives, uniformLayout, enablement);
        }
        submitComputeGroups(csFutures, programSet.getDeferredCompute(),
                PackExecutionPlan.OrderedPass.ComputeStage.DEFERRED, directives, uniformLayout, enablement);
        submitComputeGroups(csFutures, programSet.getCompositeCompute(),
                PackExecutionPlan.OrderedPass.ComputeStage.COMPOSITE, directives, uniformLayout, enablement);
        submitComputeGroups(csFutures, new ComputeSource[][]{programSet.getFinalCompute()},
                PackExecutionPlan.OrderedPass.ComputeStage.FINAL, directives, uniformLayout, enablement);

        activePrecompiledFullscreen = fsFutures;
        activePrecompiledCompute = csFutures;
    }

    private void submitFullscreenArray(
            Map<ProgramSource, java.util.concurrent.Future<Optional<PackSpirvCompiler.CompiledProgram>>> futures,
            ProgramSource[] sources,
            PackDirectives directives,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout,
            TextureStage stage,
            EnablementFilter enablement,
            boolean finalPass) {
        if (sources == null) {
            return;
        }
        for (ProgramSource src : sources) {
            submitFullscreenOne(futures, src, directives, caps, uniformLayout, stage, enablement, finalPass);
        }
    }

    private void submitFullscreenOne(
            Map<ProgramSource, java.util.concurrent.Future<Optional<PackSpirvCompiler.CompiledProgram>>> futures,
            ProgramSource src,
            PackDirectives directives,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout,
            TextureStage stage,
            EnablementFilter enablement,
            boolean finalPass) {
        if (src == null || futures.containsKey(src)) {
            return;
        }
        Optional<PatchedSources> patchedOpt = activeFullscreenPatches != null
                ? Optional.ofNullable(activeFullscreenPatches.get(src))
                : patchFullscreenSource(src, directives, caps, stage, enablement);
        if (patchedOpt.isEmpty()) {
            return;
        }
        PatchedSources patched = patchedOpt.get();
        futures.put(src, PROGRAM_COMPILE_POOL.submit(() ->
                Optional.of(compilePatchedFullscreenProgram(
                        src.getName(), patched, caps, uniformLayout, stage, finalPass))));
    }

    private void submitComputeGroups(
            Map<ComputeSource, java.util.concurrent.Future<ComputeCompileOutcome>> futures,
            ComputeSource[][] groups,
            PackExecutionPlan.OrderedPass.ComputeStage stage,
            PackDirectives directives,
            PackUniformLayout uniformLayout,
            EnablementFilter enablement) {
        if (groups == null) {
            return;
        }
        for (ComputeSource[] group : groups) {
            if (group == null) {
                continue;
            }
            for (ComputeSource cs : group) {
                if (cs == null || !cs.isValid() || enablement.disabled(cs.getName())
                        || futures.containsKey(cs)) {
                    continue;
                }
                String src = cs.getSource().orElse(null);
                if (src == null) {
                    continue;
                }
                String patched = activeComputePatches != null
                        ? activeComputePatches.get(cs)
                        : TransformPatcher.patchCompute(
                                cs.getName(), src, textureStageOf(stage), directives.getTextureMap());
                if (patched == null) {
                    continue;
                }
                futures.put(cs, PROGRAM_COMPILE_POOL.submit(() -> {
                    try {
                        return new ComputeCompileOutcome(
                                spirvCompiler.compileCompute(cs.getName(), patched, uniformLayout), null);
                    } catch (RuntimeException failure) {
                        return new ComputeCompileOutcome(null, failure);
                    }
                }));
            }
        }
    }

    /** The prepare passes, each followed by its own compute companions. */
    private void addPreparePasses(
            List<OrderedPass> passes,
            ProgramSet programSet,
            PackDirectives directives,
            PackCompilerCapabilities caps,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            Map<String, int[]> computeModules,
            Map<String, org.soutalab.facet.shader.shaderpack.IndirectPointer> computeIndirectPointers,
            Set<String> renderTargetNames,
            PackUniformLayout uniformLayout,
            EnablementFilter enablement,
            BarrierTracker barriers) {
        ProgramSource[] prepareSources = programSet.getPrepare();
        ComputeSource[][] prepareCompute = programSet.getPrepareCompute();
        for (int i = 0; i < prepareSources.length; i++) {
            ProgramSource src = prepareSources[i];
            compileFullscreenPass(src, directives, caps, uniformLayout, TextureStage.PREPARE, enablement)
                    .ifPresent(compiled -> {
                namedBindings.put(src.getName(), compiled.namedBindings());
                List<String> outputs = drawBufferNames(src.getDirectives());
                BarrierSpec prepareBarrier = barriers.consumeFullscreenBarrier();
                barriers.noteGraphicsBindings(compiled.namedBindings());
                passes.add(new OrderedPass.PreparePass(
                        src.getName(),
                        compiled.spirv(),
                        boundInputs(compiled.namedBindings(), renderTargetNames),
                        outputs,
                        prepareBarrier,
                        fullscreenFlips(src, outputs, renderTargetNames),
                        viewportOf(src),
                        fullscreenBlendSpec(src)));
            });
            if (i < prepareCompute.length) {
                addComputePasses(passes, new ComputeSource[][]{prepareCompute[i]},
                        PackExecutionPlan.OrderedPass.ComputeStage.PREPARE, directives,
                        namedBindings, computeModules, computeIndirectPointers,
                        renderTargetNames, uniformLayout, enablement, barriers);
            }
        }
    }

    /**
     * One fullscreen program's blend state, in PROGRAM-LOCAL indexing: one entry per
     * declared draw buffer, in DRAWBUFFERS order - the same order the pass' output
     * target list is built in ({@link #drawBufferNames}), so entry k of the spec is
     * the state of output k. Unlike the stage programs, a fullscreen pass draws into
     * its own declared scope only, so no union scatter applies; the executor widens
     * the spec to the attached colour count when it composes the pipeline request.
     * Before this wiring the fullscreen passes carried no blend state at all and
     * every composite/deferred/prepare/final draw was fixed to opaque overwrite,
     * whatever the pack's {@code blend.*} directives declared (audit EXE-03).
     */
    private static BlendStateSpec fullscreenBlendSpec(ProgramSource src) {
        // The null kind is the opaque default the fullscreen wiring was
        // written against; the cast picks the kind overload over the
        // caller-chosen-default overload the catalog path uses (O-5).
        return buildBlendSpec(src.getDirectives(), effectiveDrawBuffers(src.getDirectives()),
                (TerrainPassKind) null);
    }

    /** One fullscreen program's viewport inside its targets (its {@code scale.*} directive). */
    private static PackExecutionPlan.PassViewport viewportOf(ProgramSource src) {
        org.soutalab.facet.shader.model.ViewportData data = src.getDirectives().getViewportScale();
        return new PackExecutionPlan.PassViewport(data.scale(), data.viewportX(), data.viewportY());
    }

    /**
     * The single seat that decides a fullscreen pass's flip set (flip parity): the set starts as the pass's
     * draw-buffer outputs - the implicit flip - and the pack's explicit flip
     * directives then apply as absolutes. The plan carries the result as the
     * pass's flipTargets and the executor applies it mechanically; no other
     * seat re-decides it. Compute passes hold no flip at all (issue #429
     * §8-1(b)): a compute pass reads and writes its targets through the
     * read-side image in place, so it takes no part in flip parity and
     * {@code OrderedPass.ComputePass} carries no flip field.
     */
    private static List<String> fullscreenFlips(ProgramSource source, List<String> outputs,
                                                Set<String> renderTargetNames) {
        Set<String> flips = new LinkedHashSet<>(outputs);
        // The pack's explicit flip directives are absolute, not a toggle
        // (Iris semantics): true means the target flips after this pass -
        // including a target the draw buffers already flip, where the
        // previous remove-then-maybe-readd shape silently dropped the flip
        // (ledger R-200, hunt O-2) - and false means it does not. The target
        // name carries its own namespace (colortex / shadowcolor), so no
        // prefix is reconstructed here (hunt C4-05, flips part).
        source.getDirectives().getExplicitFlips().forEach((target, enabled) -> {
            if (enabled) {
                if (renderTargetNames.contains(target)) {
                    flips.add(target);
                }
            } else {
                flips.remove(target);
            }
        });
        return List.copyOf(flips);
    }

    /**
     * The visible ignore for a flip directive addressed to a pass with no
     * flip seat (issue #429 section 8-1): terrain, catalog and final passes
     * carry no {@code flipTargets}, so a {@code flip.<program>.*} directive
     * naming one of them is unsupported and ignored - never silently. The
     * {@code warned} set dedupes programs reached through several pass
     * kinds in one compile.
     */
    private static void warnOnSeatlessFlips(ProgramSource source, Set<String> warned) {
        if (!source.getDirectives().getExplicitFlips().isEmpty()
                && warned.add(source.getName())) {
            ShaderLogger.LOGGER.warn(
                    "flip.* directives addressed to {} are unsupported and ignored;"
                            + " that pass carries no flipTargets (flip parity lives"
                            + " in fullscreenFlips alone)",
                    source.getName());
        }
    }

    private void addComputePasses(
            List<OrderedPass> passes,
            ComputeSource[][] groups,
            PackExecutionPlan.OrderedPass.ComputeStage stage,
            PackDirectives directives,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            Map<String, int[]> computeModules,
            Map<String, org.soutalab.facet.shader.shaderpack.IndirectPointer> computeIndirectPointers,
            Set<String> renderTargetNames,
            PackUniformLayout uniformLayout,
            EnablementFilter enablement,
            BarrierTracker barriers) {
        if (groups == null) {
            return;
        }
        boolean concurrentCompute = directives.getConcurrentCompute();
        for (ComputeSource[] group : groups) {
            if (group == null) {
                continue;
            }
            boolean firstInGroup = true;
            for (ComputeSource cs : group) {
                if (cs == null || !cs.isValid()) {
                    continue;
                }
                if (enablement.disabled(cs.getName())) {
                    continue;
                }
                String src = cs.getSource().orElse(null);
                if (src == null) {
                    continue;
                }
                PackSpirvCompiler.CompiledProgram compiled = null;
                java.util.concurrent.Future<ComputeCompileOutcome> precompiledCs =
                        activePrecompiledCompute != null ? activePrecompiledCompute.get(cs) : null;
                if (precompiledCs != null) {
                    ComputeCompileOutcome outcome = awaitProgram(precompiledCs);
                    if (outcome.failure() != null) {
                        ShaderLogger.LOGGER.warn(
                                "Compute program {} failed to compile and is skipped: {}",
                                cs.getName(), outcome.failure().getMessage());
                    } else {
                        compiled = outcome.compiled();
                    }
                } else {
                    String patched = activeComputePatches != null
                            ? activeComputePatches.get(cs)
                            : TransformPatcher.patchCompute(
                                    cs.getName(), src, textureStageOf(stage), directives.getTextureMap());
                    if (patched != null) {
                        try {
                            compiled = spirvCompiler.compileCompute(cs.getName(), patched, uniformLayout);
                        } catch (RuntimeException failure) {
                            // One refused compute program must not take the whole
                            // pack compile with it: the pass simply never enters
                            // the plan, the same end state the executor's own
                            // skip path produces for a missing module.
                            ShaderLogger.LOGGER.warn(
                                    "Compute program {} failed to compile and is skipped: {}",
                                    cs.getName(), failure.getMessage());
                        }
                    }
                }
                if (compiled == null) {
                    continue;
                }
                List<String> inputs = List.of();
                List<String> outputs = List.of();
                if (compiled != null) {
                    // The graphics-shaped pass program stays null; the executor takes the
                    // compute module and bindings from these side tables.
                    computeModules.put(cs.getName(), PackSpirvCompiler.computeWords(compiled));
                    namedBindings.put(cs.getName(), compiled.namedBindings());
                    // The pass' graph edges come from the reflected name table:
                    // sampled render targets are its inputs, storage-bound render
                    // targets its outputs. Custom images are executor resources
                    // and never appear here.
                    List<String> sampled = new ArrayList<>();
                    List<String> stored = new ArrayList<>();
                    for (NamedDescriptorBinding binding : compiled.namedBindings()) {
                        // A target written through its storage-image spelling
                        // (colorimg<N> / shadowcolorimg<N>) is an edge on the
                        // canonical target: under the raw spelling the name
                        // matches no render target and the pass drops out of
                        // the graph entirely (shadow hunt H2-04).
                        String targetName =
                                org.soutalab.facet.core.shader.PackImageNames.canonical(
                                        binding.name());
                        if (binding.kind()
                                == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                                || binding.kind()
                                == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
                            // A hardware-sampler spelling is a sampled edge
                            // on the depth target it samples, never a stored
                            // one (ledger R-208).
                            targetName = org.soutalab.facet.core.shader.PackImageNames
                                    .hardwareSamplerTarget(targetName);
                        }
                        if (!renderTargetNames.contains(targetName)) {
                            continue;
                        }
                        if (binding.kind()
                                == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                            if (!stored.contains(targetName)) {
                                stored.add(targetName);
                            }
                        } else if (binding.kind()
                                == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                                || binding.kind()
                                == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
                            if (!sampled.contains(targetName)) {
                                sampled.add(targetName);
                            }
                        }
                    }
                    inputs = List.copyOf(sampled);
                    outputs = List.copyOf(stored);
                }
                if (cs.getIndirectPointer() != null) {
                    computeIndirectPointers.put(cs.getName(), cs.getIndirectPointer());
                }
                // Compute passes never flip (issue #429 §8-1(b)): a target
                // one compute pass both samples and stores is read and
                // written through the same read-side image, in place - the
                // executor's storage path binds the read view and records
                // the write on the read target. A pack expecting ping-pong
                // here would read its own writes back, so the shape is
                // named in the log instead of being flipped or refused.
                for (String target : inputs) {
                    if (outputs.contains(target)) {
                        ShaderLogger.LOGGER.warn(
                                "Compute pass {} binds target {} as both sampled and storage;"
                                        + " compute passes do not ping-pong, so the target is"
                                        + " treated as the same read image (in-place, no flip)",
                                cs.getName(), target);
                    }
                }
                // A flip.* directive addressed to a compute pass has no
                // meaning - flip parity lives in fullscreenFlips alone -
                // and is ignored rather than refused, with the ignore made
                // visible here.
                if (!directives.getExplicitFlips(cs.getName()).isEmpty()) {
                    ShaderLogger.LOGGER.warn(
                            "flip.* directives addressed to compute pass {} are unsupported"
                                    + " and ignored; compute passes never flip",
                            cs.getName());
                }
                // Every compute pass carries the compute-entry barrier,
                // BEGIN included (EXE-02): the executor records frame setup
                // into the same command buffer ahead of the pass loop, and a
                // NONE here recorded no barrier at all, leaving the frame's
                // first dispatch unordered against that work. When the pack
                // opts into allowConcurrentCompute=true (B-5), subsequent
                // dispatches inside the same compute group skip the
                // COMPUTE->COMPUTE serialization barrier.
                BarrierSpec computeBarrier = (!firstInGroup && concurrentCompute)
                        ? BarrierSpec.NONE
                        : BARRIER_TO_COMPUTE;
                firstInGroup = false;
                barriers.noteComputeWrite();
                passes.add(new OrderedPass.ComputePass(
                        cs.getName(),
                        null,
                        inputs,
                        outputs,
                        computeBarrier,
                        stage,
                        dispatchShapeOf(cs)));
            }
        }
    }

    /**
     * Tracks pending compute/storage writes along the planned pass sequence so
     * pure graphics-to-graphics boundaries emit {@link BarrierSpec#NONE} and
     * rely on {@code PackAttachments}' per-image {@code VkImageMemoryBarrier2}
     * (including equal-layout WAW/RAW attachment barriers) instead of global
     * {@code VkMemoryBarrier2} stalls. Compute and storage-writing boundaries
     * still emit the full compute-to-graphics global memory barrier.
     */
    private static final class BarrierTracker {
        private boolean pendingComputeWrite;
        private boolean pendingGraphicsStorageWrite;
        private boolean pendingDepthWrite;

        void noteComputeWrite() {
            pendingComputeWrite = true;
        }

        void noteDepthWrite() {
            // Depth attachment hazards on pure graphics boundaries are ordered
            // per-image by PackAttachments (layout transitions and equal-layout
            // attachment barriers).
        }

        void noteGraphicsBindings(List<NamedDescriptorBinding> bindings) {
            if (bindings == null) {
                return;
            }
            for (NamedDescriptorBinding binding : bindings) {
                if (binding.kind() == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                    pendingGraphicsStorageWrite = true;
                    return;
                }
                if (binding.kind() == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_BUFFER
                        && !org.soutalab.facet.shader.transform.FacetTerrainFetch.isFetchBinding(binding.name())
                        && !"facetDrawData".equals(binding.name())) {
                    pendingGraphicsStorageWrite = true;
                    return;
                }
            }
        }

        BarrierSpec consumeBeginOrShadowBarrier() {
            if (pendingComputeWrite || pendingGraphicsStorageWrite) {
                pendingComputeWrite = false;
                pendingGraphicsStorageWrite = false;
                pendingDepthWrite = false;
                return BARRIER_COMPUTE_TO_GRAPHICS;
            }
            return BarrierSpec.NONE;
        }

        BarrierSpec consumeGBufferEntryBarrier(boolean hasShadowPass) {
            if (pendingComputeWrite) {
                pendingComputeWrite = false;
                pendingGraphicsStorageWrite = false;
                pendingDepthWrite = false;
                return BARRIER_SHADOW_TO_GBUFFER;
            }
            if (pendingGraphicsStorageWrite) {
                pendingGraphicsStorageWrite = false;
                pendingDepthWrite = false;
                return BARRIER_SHADOW_TO_GBUFFER_GRAPHICS_STORAGE;
            }
            if (hasShadowPass) {
                pendingDepthWrite = false;
                return BARRIER_SHADOW_TO_GBUFFER_GRAPHICS;
            }
            if (pendingDepthWrite) {
                pendingDepthWrite = false;
                return BARRIER_GRAPHICS_TO_FRAGMENT;
            }
            return BarrierSpec.NONE;
        }

        BarrierSpec consumeGBufferSubpassBarrier() {
            if (pendingComputeWrite || pendingGraphicsStorageWrite) {
                pendingComputeWrite = false;
                pendingGraphicsStorageWrite = false;
                return BARRIER_COLOR_TO_FRAGMENT_SAMPLE;
            }
            return BarrierSpec.NONE;
        }

        BarrierSpec consumeFullscreenBarrier() {
            if (pendingComputeWrite || pendingGraphicsStorageWrite) {
                pendingComputeWrite = false;
                pendingGraphicsStorageWrite = false;
                pendingDepthWrite = false;
                return BARRIER_COLOR_TO_FRAGMENT_SAMPLE;
            }
            return BarrierSpec.NONE;
        }

        BarrierSpec consumeFinalBarrier() {
            if (pendingComputeWrite || pendingGraphicsStorageWrite) {
                pendingComputeWrite = false;
                pendingGraphicsStorageWrite = false;
                pendingDepthWrite = false;
                return BARRIER_COLOR_TO_FRAGMENT_SAMPLE;
            }
            return BarrierSpec.NONE;
        }
    }

    /**
     * One compute program's dispatch shape, resolved from its const directives.
     * The absolute {@code workGroups} counts win over the relative
     * {@code workGroupsRender} fractions when a program declares both: the
     * absolute form already fixes every axis, so the relative form could only
     * restate it less precisely. Neither directive leaves the cover default.
     */
    private static OrderedPass.ComputeDispatch dispatchShapeOf(ComputeSource cs) {
        org.joml.Vector3i absolute = cs.getWorkGroups();
        if (absolute != null && absolute.x > 0 && absolute.y > 0 && absolute.z > 0) {
            return new OrderedPass.ComputeDispatch.Absolute(absolute.x, absolute.y, absolute.z);
        }
        org.joml.Vector2f relative = cs.getWorkGroupRelative();
        if (relative != null && Float.isFinite(relative.x) && Float.isFinite(relative.y)
                && relative.x > 0.0f && relative.y > 0.0f) {
            return new OrderedPass.ComputeDispatch.Relative(relative.x, relative.y);
        }
        return new OrderedPass.ComputeDispatch.Cover();
    }

    /**
     * The pack's evaluated program enablement for one dimension folder: the
     * disabled set ShaderPack resolved from profiles and
     * {@code program.*.enabled} expressions. Entries keep the spelling the
     * pack wrote — folder-qualified or bare — and
     * {@link ProgramEnablement#isDisabled} matches both against the
     * folder-qualified name formed here. A program in the set never enters
     * the plan, whichever route would have compiled it.
     */
    record EnablementFilter(Set<String> disabledPrograms, String folderName) {

        EnablementFilter {
            // Freeze the table at the boundary: the producer hands in a
            // fresh mutable LinkedHashSet copy of the pack's disabled
            // list, and the record accessor would otherwise hand that
            // same live set back out, so a holder writing through it
            // could enable or disable programs mid-compile. Contents
            // and spelling are unchanged; matching only ever asks
            // contains, so Set.copyOf's unspecified order is invisible.
            disabledPrograms = Set.copyOf(disabledPrograms);
        }

        boolean disabled(String programName) {
            if (programName == null) {
                return false;
            }
            return ProgramEnablement.isDisabled(disabledPrograms,
                    folderName.isEmpty() ? programName : folderName + "/" + programName);
        }
    }

    /** One program's resolved source and its patched stage sources, ready to lower. */
    private record PatchedSources(ProgramSource source, String vertex, String fragment,
                                  @Nullable String geometry) {
    }

    /**
     * q-facet-v040-1000: one fullscreen program that never materialized in a
     * compile - its group label, program name, and the reason it dropped out
     * of the patch stage (invalid / disabled / transform-null / patched-null).
     */
    record UnseenProgram(String group, String program, String reason) {
    }

    /** A terrain kind's patch-phase result: both stream variants, held until the stage unions are known. */
    private record TerrainPatch(TerrainPassKind kind, ProgramSource source,
                                PatchedSources axis, PatchedSources general) {
    }

    /** A catalog program's patch-phase result, held until the stage unions are known. */
    private record CatalogPatch(ProgramId id, ProgramSource source,
                                PatchedSources patched, boolean shadow) {
    }

    /**
     * Adds the Method A fetch bindings (diagnosis T0-2) to a terrain program's descriptor
     * plan. A pack program whose own plan already occupies a fetch binding is refused
     * loudly: the lowering keeps the fetch blocks' spelled bindings, so an overlap would
     * silently re-point one of the two at the other's descriptor.
     */
    private static org.soutalab.facet.core.shader.DescriptorBindingPlan withFetchBindings(
            String programName,
            org.soutalab.facet.core.shader.DescriptorBindingPlan plan,
            boolean generalStream) {
        List<org.soutalab.facet.core.shader.DescriptorBindingPlan.Binding> bindings =
                new ArrayList<>(plan.bindings());
        for (org.soutalab.facet.core.shader.DescriptorBindingPlan.Binding fetch
                : FacetTerrainFetch.planBindings(generalStream)) {
            for (org.soutalab.facet.core.shader.DescriptorBindingPlan.Binding existing : bindings) {
                if (existing.binding() == fetch.binding()) {
                    throw new IllegalStateException("terrain program '" + programName
                            + "' already occupies terrain fetch binding " + fetch.binding()
                            + " (" + existing.kind() + "); the Method A fetch ABI cannot share it");
                }
            }
            bindings.add(fetch);
        }
        return new org.soutalab.facet.core.shader.DescriptorBindingPlan(bindings);
    }

    /** Adds the fetch bindings' names to a terrain program's named bindings. */
    private static List<NamedDescriptorBinding> withFetchNames(
            List<NamedDescriptorBinding> named, boolean generalStream) {
        List<NamedDescriptorBinding> all = new ArrayList<>(named);
        all.addAll(FacetTerrainFetch.namedBindings(generalStream));
        return List.copyOf(all);
    }

    private Optional<PatchedSources> patchTerrainSource(
            ProgramFallbackResolver resolver, ProgramSet programSet, TerrainPassKind kind,
            PackDirectives directives, PackCompilerCapabilities caps,
            EnablementFilter enablement) {
        return patchTerrainSource(resolver, programSet, kind, directives, caps,
                org.soutalab.facet.shader.transform.parameter.FacetTerrainParameters.Stream.AXIS,
                enablement);
    }

    private Optional<PatchedSources> patchTerrainSource(
            ProgramFallbackResolver resolver, ProgramSet programSet, TerrainPassKind kind,
            PackDirectives directives, PackCompilerCapabilities caps,
            org.soutalab.facet.shader.transform.parameter.FacetTerrainParameters.Stream stream,
            EnablementFilter enablement) {
        Optional<ProgramSource> resolved = resolveTerrainSource(resolver, programSet, kind);
        if (resolved.isEmpty() || !resolved.get().isValid()) {
            return Optional.empty();
        }
        ProgramSource src = resolved.get();
        if (enablement.disabled(src.getName())) {
            return Optional.empty();
        }
        String vsh = src.getVertexSource().orElse(null);
        String fsh = src.getFragmentSource().orElse(null);
        String gsh = caps.supportsGeometryShader() ? src.getGeometrySource().orElse(null) : null;
        if (vsh == null || fsh == null) {
            return Optional.empty();
        }
        Map<PatchShaderType, String> transformed = TransformPatcher.patchFacetTerrain(
                vsh, gsh, fsh, directives.getTextureMap(), stream,
                directives.shouldUseSeparateAo(), kind.isShadow());
        if (transformed == null) {
            return Optional.empty();
        }
        String patchedVsh = transformed.get(PatchShaderType.VERTEX);
        String patchedFsh = transformed.get(PatchShaderType.FRAGMENT);
        if (patchedVsh == null || patchedFsh == null) {
            return Optional.empty();
        }
        // Per-program constants baked over the transformer's uniform seats
        // (diagnosis T1-2): a terrain program's alpha discard threshold and
        // render stage are fixed by its pass kind for the pack's whole life,
        // so they compile as constants instead of travelling in the shared
        // frame block - the block is written once per frame for every stage
        // slice and could never carry a per-program value. The same patched
        // sources feed the uniform harvest, so the baked names never become
        // block members at all.
        int stage = renderStageOrdinal(kind);
        patchedVsh = bakeRenderStage(patchedVsh, stage);
        patchedFsh = bakeRenderStage(
                bakeAlphaTest(patchedFsh, resolveAlphaTest(src.getDirectives().getAlphaTestOverride(), kind)),
                stage);
        String patchedGsh = bakeRenderStage(transformed.get(PatchShaderType.GEOMETRY), stage);
        // PR-A: opaque terrain shadow passes (SHADOW_SOLID, SHADOW_CUTOUT) never render
        // entities or held items, so entityId and currentRenderedItemId are provably -1.
        // Baking them as compile-time constants lets shaderc -O dead-code-eliminate
        // entity/item discard branches (e.g. if (entityId > 0) ... discard;) and restore
        // hardware Early-Z on SHADOW_SOLID without changing the frame UBO layout.
        if ((kind == TerrainPassKind.SHADOW_SOLID || kind == TerrainPassKind.SHADOW_CUTOUT)
                && isShadowOpaqueEarlyZEnabled()) {
            patchedVsh = bakeShadowTerrainIds(patchedVsh);
            patchedFsh = bakeShadowTerrainIds(patchedFsh);
            patchedGsh = bakeShadowTerrainIds(patchedGsh);
        }
        return Optional.of(new PatchedSources(src, patchedVsh, patchedFsh, patchedGsh));
    }

    /** PR-A kill switch ({@code -Dfacet.debug.probes=facet.vulkan.shadowOpaqueEarlyZ=0}). */
    static boolean isShadowOpaqueEarlyZEnabled() {
        return org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.shadowOpaqueEarlyZ", true);
    }

    /**
     * Replaces {@code entityId} and {@code currentRenderedItemId} uniform declarations
     * with compile-time {@code const int ... = -1;} constants for opaque terrain shadow
     * variants ({@code SHADOW_SOLID} and {@code SHADOW_CUTOUT}).
     *
     * <p>The old patterns were
     * {@code uniform\s+(?:(?:highp|mediump|lowp)\s+)?int\s+<name>(?:\s*=\s*[^;,]+)?\s*;}
     * run as a full-source regex {@code replaceAll} per name on every stage
     * mentioning it. The splice below checks exactly those parts at each
     * {@code uniform} anchor instead, in the same per-name order: regex
     * whitespace only (a non-breaking space does not qualify), an optional
     * precision qualifier, a glued anchor still matches, a longer name such
     * as {@code entityIdExtra} never does, and an initializer runs to the
     * first {@code ;} (a {@code ,} before it, as in a second declarator,
     * refuses the match), so the rulings are the patterns' exactly.
     */
    static String bakeShadowTerrainIds(String source) {
        if (source == null) {
            return null;
        }
        // Each declaration requires its literal name, so a stage that never
        // mentions it cannot match and skips the anchor scan.
        String baked = source;
        if (baked.contains("entityId")) {
            baked = spliceShadowTerrainIdDeclaration(
                    baked, "entityId", "const int entityId = -1;");
        }
        if (baked.contains("currentRenderedItemId")) {
            baked = spliceShadowTerrainIdDeclaration(
                    baked, "currentRenderedItemId",
                    "const int currentRenderedItemId = -1;");
        }
        return baked;
    }

    /**
     * Splices {@code replacement} over every shadow-id declaration match for
     * {@code name}, leftmost and non-overlapping exactly as
     * {@code Matcher.replaceAll} did. A failed candidate resumes one
     * character later, so an anchor glued inside a failed candidate is
     * still found; no match returns the source itself.
     */
    private static String spliceShadowTerrainIdDeclaration(
            String source, String name, String replacement) {
        StringBuilder out = null;
        int copied = 0;
        int search = 0;
        int anchor;
        while ((anchor = source.indexOf("uniform", search)) >= 0) {
            int end = shadowTerrainIdDeclarationEnd(source, anchor, name);
            if (end < 0) {
                search = anchor + 1;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(source.length());
            }
            out.append(source, copied, anchor).append(replacement);
            copied = end;
            search = end;
        }
        return out == null ? source
                : out.append(source, copied, source.length()).toString();
    }

    /** End index of the shadow-id declaration match at {@code anchor}, or -1. */
    private static int shadowTerrainIdDeclarationEnd(
            String source, int anchor, String name) {
        int i = skipRegexWhitespace(source, anchor + "uniform".length());
        if (i == anchor + "uniform".length()) {
            return -1;
        }
        int precision = source.startsWith("highp", i) ? "highp".length()
                : source.startsWith("mediump", i) ? "mediump".length()
                : source.startsWith("lowp", i) ? "lowp".length() : 0;
        if (precision > 0) {
            int j = skipRegexWhitespace(source, i + precision);
            if (j == i + precision) {
                return -1;
            }
            i = j;
        }
        if (!source.startsWith("int", i)) {
            return -1;
        }
        i += "int".length();
        int j = skipRegexWhitespace(source, i);
        if (j == i || !source.startsWith(name, j)) {
            return -1;
        }
        i = j + name.length();
        j = skipRegexWhitespace(source, i);
        if (j < source.length() && source.charAt(j) == ';') {
            return j + 1;
        }
        if (j < source.length() && source.charAt(j) == '=') {
            // The initializer is [^;,]+ up to the closing semicolon: it
            // needs at least one character (whitespace counts, as the
            // pattern's \s* backtracks to give it one), and a comma first
            // refuses the match.
            int k = j + 1;
            while (k < source.length()
                    && source.charAt(k) != ',' && source.charAt(k) != ';') {
                k++;
            }
            if (k < source.length() && source.charAt(k) == ';' && k > j + 1) {
                return k + 1;
            }
        }
        return -1;
    }

    /** The MC_RENDER_STAGE_* ordinal a terrain pass kind draws under, main and shadow alike. */
    private static int renderStageOrdinal(TerrainPassKind kind) {
        return switch (kind) {
            case MAIN_SOLID, SHADOW_SOLID -> 8;
            case MAIN_CUTOUT, SHADOW_CUTOUT -> 10;
            case MAIN_TRANSLUCENT, SHADOW_TRANSLUCENT -> 17;
        };
    }

    /**
     * Replaces a stage's {@code renderStage} uniform declaration with the
     * compile-time constant of the same value, in whichever stage declares
     * it. A stage that does not declare it is returned unchanged.
     *
     * <p>The old pattern was {@code uniform\s+int\s+renderStage\s*;} run as
     * a full-source regex {@code replaceAll} on every stage that mentions
     * the name. The splice below checks exactly those parts at each
     * {@code uniform} anchor instead: regex whitespace only (a non-breaking
     * space does not qualify), a glued anchor still matches, and a longer
     * name such as {@code renderStageExtra} never does, so the rulings are
     * the pattern's exactly.
     */
    private static String bakeRenderStage(String source, int stageOrdinal) {
        if (source == null) {
            return null;
        }
        if (!source.contains("renderStage")) {
            return source;
        }
        return spliceUniformDeclaration(source, "int", "renderStage",
                "const int renderStage = " + stageOrdinal + ";");
    }

    /**
     * Splices {@code replacement} over every
     * {@code uniform\s+<type>\s+<name>\s*;} match, leftmost and
     * non-overlapping exactly as {@code Matcher.replaceAll} did. A failed
     * candidate resumes one character later, so an anchor glued inside a
     * failed candidate is still found; no match returns the source itself.
     */
    private static String spliceUniformDeclaration(
            String source, String type, String name, String replacement) {
        StringBuilder out = null;
        int copied = 0;
        int search = 0;
        int anchor;
        while ((anchor = source.indexOf("uniform", search)) >= 0) {
            int end = uniformDeclarationEnd(source, anchor, type, name);
            if (end < 0) {
                search = anchor + 1;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(source.length() + replacement.length());
            }
            out.append(source, copied, anchor).append(replacement);
            copied = end;
            search = end;
        }
        return out == null ? source
                : out.append(source, copied, source.length()).toString();
    }

    /** End index of the declaration match at {@code anchor}, or -1. */
    private static int uniformDeclarationEnd(
            String source, int anchor, String type, String name) {
        int i = skipRegexWhitespace(source, anchor + "uniform".length());
        if (i == anchor + "uniform".length() || !source.startsWith(type, i)) {
            return -1;
        }
        i += type.length();
        int j = skipRegexWhitespace(source, i);
        if (j == i || !source.startsWith(name, j)) {
            return -1;
        }
        i = skipRegexWhitespace(source, j + name.length());
        return i < source.length() && source.charAt(i) == ';' ? i + 1 : -1;
    }

    /** Skips exactly the Java regex {@code \s} set: space, tab, LF, VT, FF, CR. */
    private static int skipRegexWhitespace(String source, int i) {
        while (i < source.length()) {
            char c = source.charAt(i);
            if (c != ' ' && c != '\t' && c != '\n' && c != '\u000B' && c != '\f' && c != '\r') {
                break;
            }
            i++;
        }
        return i;
    }

    /**
     * Bakes the program's resolved alpha test over the transformer-injected
     * seats: the {@code iris_currentAlphaTest} uniform declaration becomes the
     * reference constant (until this bake the member fell to the harvest's
     * zero writer and the discard compared against 0.0), and the injected
     * discard statement - which the transformer writes with a fixed
     * {@code <=} comparison - is rewritten to the resolved comparison
     * function. A disabled test (the pack's {@code alphaTest.<program> = off}
     * or an ALWAYS override) removes the discard outright; NEVER makes it
     * unconditional. The declaration stays as a constant in every form so a
     * stray reference to the injected name still compiles.
     */
    static String bakeAlphaTest(String fragment, AlphaTest alphaTest) {
        if (fragment == null) {
            return null;
        }
        // Both the declaration and the discard pattern require this literal,
        // so a fragment without it cannot match either scan.
        if (!fragment.contains("iris_currentAlphaTest")) {
            return fragment;
        }
        // The old declaration pattern was
        // uniform\s+float\s+iris_currentAlphaTest\s*; and the discard
        // pattern if\s*\(\s*iris_FragData0\.a\s*<=\s*iris_currentAlphaTest
        // \s*\)\s*discard\s*;, each a full-source regex replaceAll. The
        // splices check exactly those literal parts and regex-whitespace
        // runs at each anchor, so glued anchors still match and longer
        // names, a bare < comparison, or a non-breaking space never do.
        String baked = spliceUniformDeclaration(fragment, "float", "iris_currentAlphaTest",
                "const float iris_currentAlphaTest = " + floatLiteral(alphaTest.getReference()) + ";");
        return switch (alphaTest.getFunction()) {
            case ALWAYS -> spliceAlphaTestDiscard(baked, "");
            case NEVER -> spliceAlphaTestDiscard(baked, "discard;");
            default -> spliceAlphaTestDiscard(baked,
                    alphaTest.toExpression("iris_FragData0.a", "iris_currentAlphaTest", ""));
        };
    }

    /**
     * Splices {@code replacement} over every injected alpha-test discard
     * match, leftmost and non-overlapping exactly as
     * {@code Matcher.replaceAll} did; no match returns the source itself.
     */
    private static String spliceAlphaTestDiscard(String source, String replacement) {
        StringBuilder out = null;
        int copied = 0;
        int search = 0;
        int anchor;
        while ((anchor = source.indexOf("if", search)) >= 0) {
            int end = alphaTestDiscardEnd(source, anchor);
            if (end < 0) {
                search = anchor + 1;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(source.length() + replacement.length());
            }
            out.append(source, copied, anchor).append(replacement);
            copied = end;
            search = end;
        }
        return out == null ? source
                : out.append(source, copied, source.length()).toString();
    }

    /** End index of the discard match at {@code anchor}, or -1. */
    private static int alphaTestDiscardEnd(String source, int anchor) {
        int i = skipRegexWhitespace(source, anchor + 2);
        if (i >= source.length() || source.charAt(i) != '(') {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 1);
        if (!source.startsWith("iris_FragData0.a", i)) {
            return -1;
        }
        i = skipRegexWhitespace(source, i + "iris_FragData0.a".length());
        if (!source.startsWith("<=", i)) {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 2);
        if (!source.startsWith("iris_currentAlphaTest", i)) {
            return -1;
        }
        i = skipRegexWhitespace(source, i + "iris_currentAlphaTest".length());
        if (i >= source.length() || source.charAt(i) != ')') {
            return -1;
        }
        i = skipRegexWhitespace(source, i + 1);
        if (!source.startsWith("discard", i)) {
            return -1;
        }
        i = skipRegexWhitespace(source, i + "discard".length());
        return i < source.length() && source.charAt(i) == ';' ? i + 1 : -1;
    }

    /**
     * A GLSL float literal for a compile-time constant: plain decimal,
     * always with a point. The spelling is read off the
     * {@code Float.toString} token in place instead of building a
     * {@code BigDecimal} per baked alpha-test reference: a plain token
     * returns as-is (except -0.0, whose sign BigDecimal dropped), and
     * an exponent token shifts its point into one exact-sized char
     * array, keeping the trailing mantissa zeros BigDecimal's scale
     * kept (1.0E-4 is 0.00010, 1.0E7 is 10000000.0 with the point the
     * literal needs).
     */
    static String floatLiteral(float value) {
        if (!Float.isFinite(value)) {
            value = 0.0f;
        }
        String token = Float.toString(value);
        int e = token.indexOf('E');
        if (e < 0) {
            return token.equals("-0.0") ? "0.0" : token;
        }
        int exponent = 0;
        int i = e + 1;
        boolean exponentNegative = false;
        if (token.charAt(i) == '-') {
            exponentNegative = true;
            i++;
        }
        for (; i < token.length(); i++) {
            exponent = exponent * 10 + (token.charAt(i) - '0');
        }
        if (exponentNegative) {
            exponent = -exponent;
        }
        int dot = token.indexOf('.');
        boolean negative = token.charAt(0) == '-';
        int start = negative ? 1 : 0;
        int intLength = dot - start;
        int fracLength = e - dot - 1;
        int digitsLength = intLength + fracLength;
        int scale = fracLength - exponent;
        int signLength = negative ? 1 : 0;
        char[] out;
        int p = 0;
        if (scale <= 0) {
            out = new char[signLength + digitsLength - scale + 2];
            if (negative) {
                out[p++] = '-';
            }
            token.getChars(start, dot, out, p);
            p += intLength;
            token.getChars(dot + 1, e, out, p);
            p += fracLength;
            Arrays.fill(out, p, out.length - 2, '0');
            out[out.length - 2] = '.';
            out[out.length - 1] = '0';
        } else {
            int point = digitsLength - scale;
            if (point > 0) {
                out = new char[signLength + digitsLength + 1];
                if (negative) {
                    out[p++] = '-';
                }
                if (point <= intLength) {
                    token.getChars(start, start + point, out, p);
                    p += point;
                    out[p++] = '.';
                    token.getChars(start + point, dot, out, p);
                    p += intLength - point;
                    token.getChars(dot + 1, e, out, p);
                } else {
                    token.getChars(start, dot, out, p);
                    p += intLength;
                    int take = point - intLength;
                    token.getChars(dot + 1, dot + 1 + take, out, p);
                    p += take;
                    out[p++] = '.';
                    token.getChars(dot + 1 + take, e, out, p);
                }
            } else {
                out = new char[signLength + 2 - point + digitsLength];
                if (negative) {
                    out[p++] = '-';
                }
                out[p++] = '0';
                out[p++] = '.';
                Arrays.fill(out, p, p - point, '0');
                p += -point;
                token.getChars(start, dot, out, p);
                p += intLength;
                token.getChars(dot + 1, e, out, p);
            }
        }
        return new String(out);
    }

    private Optional<PatchedSources> patchCatalogSource(
            ProgramFallbackResolver resolver, ProgramId id, PackCompilerCapabilities caps,
            PackDirectives directives, EnablementFilter enablement) {
        Optional<ProgramSource> resolved = resolver.resolve(id);
        if (resolved.isEmpty() || !resolved.get().isValid()) {
            return Optional.empty();
        }
        ProgramSource src = resolved.get();
        if (enablement.disabled(src.getName())) {
            return Optional.empty();
        }
        String vsh = src.getVertexSource().orElse(null);
        String fsh = src.getFragmentSource().orElse(null);
        String gsh = caps.supportsGeometryShader() ? src.getGeometrySource().orElse(null) : null;
        if (vsh == null || fsh == null) {
            return Optional.empty();
        }
        // The pack's texture map travels with the patch (hunt H3-05 evidence 1):
        // without it the catalog programs' custom-texture sampler renames never
        // fire, because AttributeParameters carried a null map and the texture
        // transformer returns immediately on one.
        // The clip-plane emulation follows the device's clip feature: with it,
        // the injection's zero writes stay (the R-358 seat); without it, the
        // injection would declare eight clip distances the device cannot
        // serve and every catalog program would fail the pipeline gate
        // (FIX-ANDROID-LAYER8-2026-12-03).
        Map<PatchShaderType, String> transformed = TransformPatcher.patchAttributes(
                vsh, gsh, fsh, InputAvailability.ALL, directives.getTextureMap(),
                caps.clipDistanceSupported());
        if (transformed == null) {
            return Optional.empty();
        }
        String patchedVsh = transformed.get(PatchShaderType.VERTEX);
        String patchedFsh = transformed.get(PatchShaderType.FRAGMENT);
        if (patchedVsh == null || patchedFsh == null) {
            return Optional.empty();
        }
        // The catalog program's alpha test is its own constant for the same
        // reason as the terrain one (see patchTerrainSource): the resolved
        // test its ProgramSpec record's reference comes from, baked over the
        // injected seats. The program id's built-in default participates in
        // the bake exactly as it already does in the catalog compile task's
        // threshold resolution: without it the baked discard kept the
        // historical GREATER 0.0 form while the record carried the id's
        // default (e.g. DamagedBlock's vanilla GREATER 0.1F), and the two
        // seats disagreed (q-facet-v040-0745). renderStage is NOT baked
        // here - a Lane 2 program's stage varies per captured draw, so the
        // member stays a uniform and the windows patch it per draw.
        AlphaTest alphaTest = resolveAlphaTest(src.getDirectives().getAlphaTestOverride()
                .or(() -> Optional.ofNullable(id.getDefaultAlphaTestOverride())));
        patchedFsh = bakeAlphaTest(patchedFsh, alphaTest);
        return Optional.of(new PatchedSources(src, patchedVsh, patchedFsh,
                transformed.get(PatchShaderType.GEOMETRY)));
    }

    private Optional<PatchedSources> patchFullscreenSource(
            ProgramSource src, PackDirectives directives, PackCompilerCapabilities caps,
            TextureStage stage, EnablementFilter enablement) {
        return patchFullscreenSourceTraced(src, directives, caps, stage, enablement, null, null);
    }

    /**
     * q-facet-v040-1000: the pre-patch reason a fullscreen program never
     * materializes, or null when the program is not an unseen candidate -
     * either it proceeds to the transform patch, or it is an absent
     * enumeration slot (no source files at all: the ProgramSet array holds
     * one slot per possible numbered name, and an absent slot is not a
     * program the pack ever had). The check order mirrors
     * {@link #patchFullscreenSource}: invalid before disabled.
     */
    static String unseenReasonBeforePatch(ProgramSource src, EnablementFilter enablement) {
        if (src == null) {
            return null;
        }
        if (!src.isValid()) {
            boolean absent = src.getVertexSource().isEmpty()
                    && src.getFragmentSource().isEmpty()
                    && src.getGeometrySource().isEmpty();
            return absent ? null : "invalid";
        }
        if (enablement.disabled(src.getName())) {
            return "disabled";
        }
        return null;
    }

    /**
     * As {@link #patchFullscreenSource}, additionally recording every
     * non-materialization into {@code unseen} (when non-null) as an
     * {@link UnseenProgram} under {@code group}, for the
     * FACET_HALFRES_UNSEEN readout. The recorded set is the patch-stage
     * silent drops (Q1000 census L-B): invalid / disabled / transform-null /
     * patched-null. SPIR-V compile failures are not silent - they propagate
     * as exceptions - so they never appear here.
     */
    Optional<PatchedSources> patchFullscreenSourceTraced(
            ProgramSource src, PackDirectives directives, PackCompilerCapabilities caps,
            TextureStage stage, EnablementFilter enablement,
            List<UnseenProgram> unseen, String group) {
        String earlyReason = unseenReasonBeforePatch(src, enablement);
        if (earlyReason != null) {
            if (unseen != null) {
                unseen.add(new UnseenProgram(group, src.getName(), earlyReason));
            }
            return Optional.empty();
        }
        if (src == null || !src.isValid()) {
            return Optional.empty();
        }
        if (enablement.disabled(src.getName())) {
            return Optional.empty();
        }
        String vsh = src.getVertexSource().orElse(null);
        String fsh = src.getFragmentSource().orElse(null);
        String gsh = caps.supportsGeometryShader() ? src.getGeometrySource().orElse(null) : null;
        if (vsh == null || fsh == null) {
            return Optional.empty();
        }
        // The texture stage is the pass group's own (prepare / deferred / composite):
        // patching every fullscreen program as COMPOSITE_AND_FINAL made stage-scoped
        // custom texture directives for the other groups (texture.deferred.*,
        // texture.prepare.*) structurally unreachable (diagnosis T0-5e).
        Map<PatchShaderType, String> transformed = TransformPatcher.patchComposite(
                vsh, gsh, fsh, stage, directives.getTextureMap());
        if (transformed == null) {
            if (unseen != null) {
                unseen.add(new UnseenProgram(group, src.getName(), "transform-null"));
            }
            return Optional.empty();
        }
        String patchedVsh = transformed.get(PatchShaderType.VERTEX);
        String patchedFsh = transformed.get(PatchShaderType.FRAGMENT);
        if (patchedVsh == null || patchedFsh == null) {
            if (unseen != null) {
                unseen.add(new UnseenProgram(group, src.getName(), "patched-null"));
            }
            return Optional.empty();
        }
        return Optional.of(new PatchedSources(src, patchedVsh, patchedFsh,
                transformed.get(PatchShaderType.GEOMETRY)));
    }

    /** The readout group label for a fullscreen texture stage. */
    private static String unseenGroupLabel(TextureStage stage) {
        return switch (stage) {
            case BEGIN -> "begin";
            case SHADOWCOMP -> "shadowcomp";
            case PREPARE -> "prepare";
            case DEFERRED -> "deferred";
            case COMPOSITE_AND_FINAL -> "composite";
            default -> stage.name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    /** The FACET_HALFRES_UNSEEN line body, in the FACET_HALFRES_REJECT shape. */
    static String formatUnseenSummary(List<UnseenProgram> unseen) {
        StringBuilder summary = new StringBuilder();
        for (UnseenProgram entry : unseen) {
            if (summary.length() > 0) {
                summary.append(", ");
            }
            summary.append(entry.group()).append('/').append(entry.program())
                    .append('[').append(entry.reason()).append(']');
        }
        return summary.toString();
    }

    private void patchFullscreenGroup(
            ProgramSource[] sources,
            PackDirectives directives,
            PackCompilerCapabilities caps,
            TextureStage stage,
            EnablementFilter enablement,
            Map<ProgramSource, PatchedSources> cache,
            List<PatchedSources> ordered,
            List<UnseenProgram> unseen) {
        if (sources == null) {
            return;
        }
        String group = unseenGroupLabel(stage);
        for (ProgramSource src : sources) {
            patchFullscreenSourceTraced(src, directives, caps, stage, enablement, unseen, group)
                    .ifPresent(p -> {
                        cache.put(src, p);
                        ordered.add(p);
                    });
        }
    }

    /**
     * S1 / P2-1 (R-374): single-pass unified uniform collection across all already-patched
     * graphics (vertex, fragment, geometry) and compute sources via
     * {@link PackSpirvCompiler#scanLooseUniforms(String)}. Eliminates the legacy 2-pass
     * re-patching and duplicate {@code ModGlslTranslator.translatePack} lowering during
     * uniform layout construction.
     */
    private static List<Std140UniformPacker.ExtraUniform> collectUniformsFromPatched(
            List<TerrainPatch> terrainPatches,
            List<CatalogPatch> catalogPatches,
            List<PatchedSources> fullscreenPatches,
            List<String> computePatches) {
        Map<String, Std140UniformPacker.ExtraUniform> collected = new LinkedHashMap<>();
        Map<String, float[]> declaredDefaults = new LinkedHashMap<>();

        for (TerrainPatch tp : terrainPatches) {
            scanPatchedGraphicsUniforms(tp.axis(), collected, declaredDefaults);
        }
        for (CatalogPatch cp : catalogPatches) {
            scanPatchedGraphicsUniforms(cp.patched(), collected, declaredDefaults);
        }
        for (PatchedSources fp : fullscreenPatches) {
            scanPatchedGraphicsUniforms(fp, collected, declaredDefaults);
        }
        for (String csGlsl : computePatches) {
            scanStageUniforms(csGlsl, collected, declaredDefaults);
        }

        List<Std140UniformPacker.ExtraUniform> extras = new ArrayList<>(collected.size());
        for (Std140UniformPacker.ExtraUniform extra : collected.values()) {
            float[] declared = declaredDefaults.get(extra.name());
            extras.add(declared == null ? extra : new Std140UniformPacker.ExtraUniform(
                    extra.name(), extra.type(), extra.alignmentBytes(), extra.sizeBytes(),
                    extra.arrayLength(), declared));
        }
        return List.copyOf(extras);
    }

    private static void scanPatchedGraphicsUniforms(
            PatchedSources patched,
            Map<String, Std140UniformPacker.ExtraUniform> collected,
            Map<String, float[]> declaredDefaults) {
        scanStageUniforms(patched.vertex(), collected, declaredDefaults);
        scanStageUniforms(patched.fragment(), collected, declaredDefaults);
        if (patched.geometry() != null) {
            scanStageUniforms(patched.geometry(), collected, declaredDefaults);
        }
    }

    private static void scanStageUniforms(
            String glsl,
            Map<String, Std140UniformPacker.ExtraUniform> collected,
            Map<String, float[]> declaredDefaults) {
        for (PackSpirvCompiler.LooseUniform loose : PackSpirvCompiler.scanLooseUniforms(glsl)) {
            int[] geometry = ModGlslTranslator.std140(loose.glslType(), loose.arrayLength());
            collected.putIfAbsent(loose.name(), new Std140UniformPacker.ExtraUniform(
                    loose.name(), uniformTypeOf(loose.glslType()), geometry[0], geometry[1],
                    loose.arrayLength(), null));
            if (loose.defaultValue() != null) {
                declaredDefaults.putIfAbsent(loose.name(), loose.defaultValue());
            }
        }
    }

    /** One compute group of the program set with the plan stage it runs at. */
    private record ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage stage,
                                  ComputeSource[][] sources) {
    }

    /**
     * The texture stage a compute program's patch resolves against: the
     * stage the program actually runs at, so stage-scoped custom textures
     * resolve to that stage's definitions. Patching every compute source
     * as COMPOSITE_AND_FINAL (the previous shape) resolved begin /
     * shadowcomp / prepare textures against the composite stage's table.
     * The shadow stage's compute (the shadow companions and the
     * shadowcomp programs) patches as SHADOWCOMP, the stage Iris assigns
     * those programs.
     */
    static TextureStage textureStageOf(
            PackExecutionPlan.OrderedPass.ComputeStage stage) {
        return switch (stage) {
            case SETUP -> TextureStage.SETUP;
            case BEGIN -> TextureStage.BEGIN;
            case SHADOW -> TextureStage.SHADOWCOMP;
            case PREPARE -> TextureStage.PREPARE;
            case DEFERRED -> TextureStage.DEFERRED;
            case COMPOSITE, FINAL -> TextureStage.COMPOSITE_AND_FINAL;
        };
    }

    /**
     * Every compute group of the program set, in plan order. Setup heads the
     * list like it heads the plan: its programs' loose uniforms are pack
     * uniforms the layout must carry, exactly like any other compute group's.
     */
    private static List<ComputeGroup> computeGroupsOf(ProgramSet programSet) {
        return List.of(
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.SETUP,
                        new ComputeSource[][]{programSet.getSetup()}),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.BEGIN,
                        programSet.getBeginCompute()),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.SHADOW,
                        new ComputeSource[][]{programSet.getShadowCompute()}),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.SHADOW,
                        programSet.getShadowCompCompute()),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.PREPARE,
                        programSet.getPrepareCompute()),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.DEFERRED,
                        programSet.getDeferredCompute()),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.COMPOSITE,
                        programSet.getCompositeCompute()),
                new ComputeGroup(PackExecutionPlan.OrderedPass.ComputeStage.FINAL,
                        new ComputeSource[][]{programSet.getFinalCompute()}));
    }

    /** The plan field type carrying a lowered GLSL uniform type of the same std140 size. */
    private static UniformType uniformTypeOf(String glslType) {
        return switch (glslType) {
            case "float" -> UniformType.FLOAT;
            case "int", "bool" -> UniformType.INT;
            case "uint" -> UniformType.UINT;
            case "vec2" -> UniformType.VEC2;
            case "vec3" -> UniformType.VEC3;
            case "vec4" -> UniformType.VEC4;
            case "ivec2", "uvec2", "bvec2" -> UniformType.IVEC2;
            case "ivec3", "uvec3", "bvec3" -> UniformType.IVEC3;
            case "ivec4", "uvec4", "bvec4" -> UniformType.IVEC4;
            case "mat2", "mat2x2" -> UniformType.MAT2;
            case "mat3", "mat3x3" -> UniformType.MAT3;
            case "mat4", "mat4x4" -> UniformType.MAT4;
            case "double" -> UniformType.DOUBLE;
            case "dvec2" -> UniformType.DVEC2;
            case "dvec3" -> UniformType.DVEC3;
            case "dvec4" -> UniformType.DVEC4;
            case "mat2x3" -> UniformType.MAT2X3;
            case "mat2x4" -> UniformType.MAT2X4;
            case "mat3x2" -> UniformType.MAT3X2;
            case "mat3x4" -> UniformType.MAT3X4;
            case "mat4x2" -> UniformType.MAT4X2;
            case "mat4x3" -> UniformType.MAT4X3;
            case "dmat2", "dmat2x2" -> UniformType.DMAT2;
            case "dmat3", "dmat3x3" -> UniformType.DMAT3;
            case "dmat4", "dmat4x4" -> UniformType.DMAT4;
            case "dmat2x3" -> UniformType.DMAT2X3;
            case "dmat2x4" -> UniformType.DMAT2X4;
            case "dmat3x2" -> UniformType.DMAT3X2;
            case "dmat3x4" -> UniformType.DMAT3X4;
            case "dmat4x2" -> UniformType.DMAT4X2;
            case "dmat4x3" -> UniformType.DMAT4X3;
            default -> throw new IllegalArgumentException(
                    "no plan field type for GLSL uniform type " + glslType);
        };
    }

    private Optional<PackSpirvCompiler.CompiledProgram> compileFullscreenPass(
            ProgramSource src,
            PackDirectives directives,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout,
            TextureStage stage,
            EnablementFilter enablement) {
        return compileFullscreenPass(src, directives, caps, uniformLayout, stage, enablement, false);
    }

    /**
     * As {@link #compileFullscreenPass(ProgramSource, PackDirectives, PackCompilerCapabilities,
     * PackUniformLayout, TextureStage, EnablementFilter)}, with {@code finalPass} naming the
     * pack's final stage: its program compiles through the FinalPass entry (P21), so a final
     * that reads window coordinates takes the borrowed-present flip injection. Every other
     * fullscreen stage compiles through the plain entry and is never injected.
     */
    private Optional<PackSpirvCompiler.CompiledProgram> compileFullscreenPass(
            ProgramSource src,
            PackDirectives directives,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout,
            TextureStage stage,
            EnablementFilter enablement,
            boolean finalPass) {
        java.util.concurrent.Future<Optional<PackSpirvCompiler.CompiledProgram>> precompiled =
                activePrecompiledFullscreen != null ? activePrecompiledFullscreen.get(src) : null;
        Optional<PackSpirvCompiler.CompiledProgram> result;
        if (precompiled != null) {
            result = awaitProgram(precompiled);
        } else {
            Optional<PatchedSources> patchedOpt = activeFullscreenPatches != null
                    ? Optional.ofNullable(activeFullscreenPatches.get(src))
                    : patchFullscreenSource(src, directives, caps, stage, enablement);
            result = patchedOpt.map(patched -> compilePatchedFullscreenProgram(
                    src.getName(), patched, caps, uniformLayout, stage, finalPass));
        }
        result.ifPresent(compiled -> registerStateVariant("pass:" + src.getName(), compiled));
        return result;
    }

    private PackSpirvCompiler.CompiledProgram compilePatchedFullscreenProgram(
            String programName,
            PatchedSources patched,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout,
            TextureStage stage,
            boolean finalPass) {
        PackSpirvCompiler.CompiledProgram compiled = applyExplicitLodZero(trimToLimits(programName,
                finalPass
                        ? spirvCompiler.compileGraphicsFinalPass(programName, patched.vertex(),
                                patched.fragment(), patched.geometry(), uniformLayout)
                        : spirvCompiler.compileGraphics(programName, patched.vertex(), patched.fragment(),
                                patched.geometry(), uniformLayout),
                caps));
        if ((stage == TextureStage.DEFERRED || stage == TextureStage.COMPOSITE_AND_FINAL)
                && !PackSpirvCompiler.fp16LoweringSuppressed(programName)) {
            // The RADV fullscreen lowering answers to the same FP16 gate as the
            // graphics-path lowerings (#3515): the deferred/composite/final
            // chain carries the sky gradient, so an excluded program - or the
            // facet.pack.noFp16 kill switch - must keep this pass off it too.
            SpirvModuleBundle optimized = SpirvRadvFp16Pass.applyToFullscreenPass(
                    compiled.spirv(), compiled.namedBindings(), caps);
            if (optimized != compiled.spirv()) {
                String loweredFrag = compiled.stateVariantLoweredFragment();
                return new PackSpirvCompiler.CompiledProgram(
                        optimized, compiled.bindings(), compiled.namedBindings(),
                        compiled.depthPrepassFragmentWords(), compiled.depthPrepassVertexWords(),
                        loweredFrag != null ? optimized.fragmentWords() : null, loweredFrag);
            }
        }
        return compiled;
    }

    /**
     * Runs {@link HalfResCompositePlanner} over the compiled RenderGraph and attaches
     * {@link PackExecutionPlan.HalfResPassPlan} to eligible low-frequency fullscreen passes.
     * Passes whose fragment shader reads {@code gl_FragCoord} are recompiled with the
     * {@code facet_fragCoordScaleBias} push constant so half-res execution maps cleanly to
     * full-res texel coordinates while full-res execution remains bit-identical.
     */
    private void applyHalfResCompositePlans(
            List<RenderTargetSpec> renderTargets,
            List<OrderedPass> passes,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            PackUniformLayout uniformLayout,
            PackCompilerCapabilities caps) {
        Set<String> storageTargetNames = new LinkedHashSet<>();
        for (List<NamedDescriptorBinding> list : namedBindings.values()) {
            for (NamedDescriptorBinding b : list) {
                if (b.kind() == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_IMAGE
                        && b.name() != null) {
                    storageTargetNames.add(org.soutalab.facet.core.shader.PackImageNames.canonical(b.name()));
                }
            }
        }
        HalfResCompositePlanner.Analysis halfResAnalysis = HalfResCompositePlanner.analyzeDetailed(
                renderTargets, passes, namedBindings, storageTargetNames);
        Map<String, PackExecutionPlan.HalfResPassPlan> plans = halfResAnalysis.plans();
        if (!halfResAnalysis.rejections().isEmpty()) {
            StringBuilder rejectSummary = new StringBuilder();
            for (HalfResCompositePlanner.Rejection rejection : halfResAnalysis.rejections()) {
                if (rejectSummary.length() > 0) {
                    rejectSummary.append(", ");
                }
                rejectSummary.append(rejection.passName()).append('[')
                        .append(rejection.reason()).append(']');
            }
            ShaderLogger.LOGGER.info("FACET_HALFRES_REJECT {}", rejectSummary);
        }
        if (activeUnseenPrograms != null && !activeUnseenPrograms.isEmpty()) {
            ShaderLogger.LOGGER.info("FACET_HALFRES_UNSEEN {}",
                    formatUnseenSummary(activeUnseenPrograms));
        }
        if (plans.isEmpty()) {
            return;
        }
        Map<String, PatchedSources> patchedByName = new LinkedHashMap<>();
        if (activeFullscreenPatches != null) {
            for (Map.Entry<ProgramSource, PatchedSources> entry : activeFullscreenPatches.entrySet()) {
                patchedByName.put(entry.getKey().getName(), entry.getValue());
            }
        }
        StringBuilder logSummary = new StringBuilder();
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            PackExecutionPlan.HalfResPassPlan basePlan = plans.get(pass.name());
            if (basePlan == null) {
                continue;
            }
            PatchedSources patched = patchedByName.get(pass.name());
            boolean usesFragCoord = patched != null
                    && patched.fragment() != null
                    && patched.fragment().contains("gl_FragCoord");
            SpirvModuleBundle spirv = pass.program().orElse(null);
            boolean fragCoordScaled = false;
            if (usesFragCoord && spirv != null) {
                PackSpirvCompiler.CompiledProgram recompiled = trimToLimits(pass.name(),
                        spirvCompiler.compileGraphicsHalfResPass(
                                pass.name(), patched.vertex(), patched.fragment(),
                                patched.geometry(), uniformLayout),
                        caps);
                spirv = recompiled.spirv();
                namedBindings.put(pass.name(), recompiled.namedBindings());
                // The half-res recompile replaces the pass' module, so its
                // registration replaces the fullscreen seat's (register()
                // overwrites by key).
                registerStateVariant("pass:" + pass.name(), recompiled);
                fragCoordScaled = true;
            }
            PackExecutionPlan.HalfResPassPlan finalPlan = new PackExecutionPlan.HalfResPassPlan(
                    basePlan.scale(), basePlan.outputUpsamples(), fragCoordScaled,
                    basePlan.tier(), basePlan.reason());
            if (pass instanceof OrderedPass.DeferredPass d) {
                passes.set(i, new OrderedPass.DeferredPass(
                        d.name(), spirv, d.inputTargets(), d.outputTargets(), d.barrier(),
                        d.flipTargets(), d.viewport(), d.blendSpec(), d.mipmappedInputs(),
                        finalPlan, d.deadOutputs()));
            } else if (pass instanceof OrderedPass.CompositePass c) {
                passes.set(i, new OrderedPass.CompositePass(
                        c.name(), spirv, c.inputTargets(), c.outputTargets(), c.barrier(),
                        c.flipTargets(), c.viewport(), c.blendSpec(), c.mipmappedInputs(),
                        finalPlan, c.deadOutputs()));
            }
            if (logSummary.length() > 0) {
                logSummary.append(", ");
            }
            logSummary.append(pass.name()).append("[t").append(finalPlan.tier())
                    .append('/').append(finalPlan.reason())
                    .append(",fc=").append(fragCoordScaled)
                    .append(",out=").append(finalPlan.outputUpsamples()).append(']');
        }
        if (logSummary.length() > 0) {
            ShaderLogger.LOGGER.info("FACET_HALFRES_PLAN {}", logSummary);
        }
    }

    /**
     * Recompiles fullscreen passes whose {@link OrderedPass#deadOutputs()} is non-empty with
     * those provably unread MRT output locations demoted to plain local globals, allowing
     * {@code shaderc -O} to dead-code-eliminate all ALU and texture fetches that only fed
     * discarded attachments. Visually bit-identical (those attachments are already nulled out
     * by {@code PackFrameExecutor}).
     */
    private void applyDeadOutputFragmentDce(
            List<OrderedPass> passes,
            Map<ProgramSource, PatchedSources> fullscreenPatches,
            Map<String, List<NamedDescriptorBinding>> namedBindings,
            PackUniformLayout uniformLayout,
            PackCompilerCapabilities caps) {
        if (fullscreenPatches == null || fullscreenPatches.isEmpty()) {
            return;
        }
        Map<String, PatchedSources> patchedByName = new LinkedHashMap<>();
        for (Map.Entry<ProgramSource, PatchedSources> entry : fullscreenPatches.entrySet()) {
            patchedByName.put(entry.getKey().getName(), entry.getValue());
        }
        int recompiledCount = 0;
        int totalWordsSaved = 0;
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            List<String> deadOutputs = pass.deadOutputs();
            if (deadOutputs == null || deadOutputs.isEmpty()) {
                continue;
            }
            SpirvModuleBundle origSpirv = pass.program().orElse(null);
            if (origSpirv == null || origSpirv.fragmentWords() == null) {
                continue;
            }
            PatchedSources patched = patchedByName.get(pass.name());
            if (patched == null || patched.fragment() == null) {
                continue;
            }
            Set<Integer> deadLocations = new LinkedHashSet<>();
            int colorIdx = 0;
            for (String outputName : pass.outputTargets()) {
                if (outputName != null && !outputName.startsWith("depthtex") && !outputName.startsWith("shadowtex")) {
                    if (deadOutputs.contains(outputName)) {
                        deadLocations.add(colorIdx);
                    }
                    colorIdx++;
                }
            }
            if (deadLocations.isEmpty()) {
                continue;
            }
            boolean halfResFragCoord = false;
            if (pass instanceof OrderedPass.DeferredPass d && d.halfResPlan() != null) {
                halfResFragCoord = d.halfResPlan().fragCoordScaled();
            } else if (pass instanceof OrderedPass.CompositePass c && c.halfResPlan() != null) {
                halfResFragCoord = c.halfResPlan().fragCoordScaled();
            }
            PackSpirvCompiler.CompiledProgram recompiled;
            try {
                recompiled = applyExplicitLodZero(trimToLimits(pass.name(),
                        spirvCompiler.compileGraphicsWithDeadOutputs(
                                pass.name(), patched.vertex(), patched.fragment(),
                                patched.geometry(), uniformLayout, deadLocations, halfResFragCoord),
                        caps));
            } catch (RuntimeException ignored) {
                continue;
            }
            SpirvModuleBundle newSpirv = recompiled.spirv();
            if (newSpirv == null || newSpirv.fragmentWords() == null
                    || newSpirv.fragmentWords().length >= origSpirv.fragmentWords().length) {
                continue;
            }
            int saved = origSpirv.fragmentWords().length - newSpirv.fragmentWords().length;
            OrderedPass updated = replaceFullscreenPassProgram(pass, newSpirv);
            if (updated == null) {
                continue;
            }
            passes.set(i, updated);
            namedBindings.put(pass.name(), recompiled.namedBindings());
            registerStateVariant("pass:" + pass.name(), recompiled);
            recompiledCount++;
            totalWordsSaved += saved;
        }
        if (recompiledCount > 0) {
            ShaderLogger.LOGGER.info(
                    "[Facet] FACET_DEAD_OUTPUT_DCE passes={} fragWordsSaved={}",
                    recompiledCount, totalWordsSaved);
        }
    }

    private static @Nullable OrderedPass replaceFullscreenPassProgram(
            OrderedPass pass, SpirvModuleBundle newSpirv) {
        if (pass instanceof OrderedPass.BeginPass b) {
            return new OrderedPass.BeginPass(b.name(), newSpirv, b.inputTargets(), b.outputTargets(),
                    b.barrier(), b.flipTargets(), b.viewport(), b.deadOutputs());
        }
        if (pass instanceof OrderedPass.ShadowCompositePass sc) {
            return new OrderedPass.ShadowCompositePass(sc.name(), newSpirv, sc.inputTargets(),
                    sc.outputTargets(), sc.barrier(), sc.flipTargets(), sc.viewport(), sc.deadOutputs());
        }
        if (pass instanceof OrderedPass.PreparePass p) {
            return new OrderedPass.PreparePass(p.name(), newSpirv, p.inputTargets(), p.outputTargets(),
                    p.barrier(), p.flipTargets(), p.viewport(), p.blendSpec(), p.deadOutputs());
        }
        if (pass instanceof OrderedPass.DeferredPass d) {
            return new OrderedPass.DeferredPass(d.name(), newSpirv, d.inputTargets(), d.outputTargets(),
                    d.barrier(), d.flipTargets(), d.viewport(), d.blendSpec(), d.mipmappedInputs(),
                    d.halfResPlan(), d.deadOutputs());
        }
        if (pass instanceof OrderedPass.CompositePass c) {
            return new OrderedPass.CompositePass(c.name(), newSpirv, c.inputTargets(), c.outputTargets(),
                    c.barrier(), c.flipTargets(), c.viewport(), c.blendSpec(), c.mipmappedInputs(),
                    c.halfResPlan(), c.deadOutputs());
        }
        return null;
    }

    /** The plan name of the synthesized present final: the pack final's own name. */
    private static final String PRESENT_FINAL_NAME = "final";

    /**
     * The built-in present program's vertex stage, in the Iris fullscreen form
     * every pack final uses: the quad's texcoord varying and the fixed-function
     * transform the patcher lowers.
     */
    private static final String PRESENT_FINAL_VERTEX = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    /**
     * The built-in present program's fragment stage: the composite chain's
     * output, sampled unchanged - the Iris meaning of an absent final.
     */
    private static final String PRESENT_FINAL_FRAGMENT = """
            #version 120
            uniform sampler2D colortex0;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord);
            }
            """;

    /**
     * Compiles the built-in present program (BH19-1) through the same patch and
     * compile machinery a pack's own fullscreen programs take, against the
     * pack's texture map and uniform layout. The program declares no uniform
     * beyond its colortex0 sampler, so it lowers against any pack's layout.
     * Deliberately NOT routed through {@link #patchFullscreenSource}: that
     * seat applies the pack's enablement gate, and a final the pack disabled
     * is exactly one of the shapes this fallback exists to present. Returns
     * empty only when the transform refuses the built-in sources themselves.
     */
    private Optional<PackSpirvCompiler.CompiledProgram> compilePresentFinal(
            PackDirectives directives,
            PackCompilerCapabilities caps,
            PackUniformLayout uniformLayout) {
        Map<PatchShaderType, String> transformed = TransformPatcher.patchComposite(
                PRESENT_FINAL_VERTEX, null, PRESENT_FINAL_FRAGMENT,
                TextureStage.COMPOSITE_AND_FINAL, directives.getTextureMap());
        if (transformed == null) {
            return Optional.empty();
        }
        String patchedVertex = transformed.get(PatchShaderType.VERTEX);
        String patchedFragment = transformed.get(PatchShaderType.FRAGMENT);
        if (patchedVertex == null || patchedFragment == null) {
            return Optional.empty();
        }
        Optional<PackSpirvCompiler.CompiledProgram> present = Optional.of(applyExplicitLodZero(trimToLimits(PRESENT_FINAL_NAME,
                spirvCompiler.compileGraphicsFinalPass(PRESENT_FINAL_NAME, patchedVertex, patchedFragment,
                        transformed.get(PatchShaderType.GEOMETRY), uniformLayout),
                caps)));
        present.ifPresent(compiled -> registerStateVariant("pass:" + PRESENT_FINAL_NAME, compiled));
        return present;
    }

    /**
     * Rewrites implicit-LOD fragment samples targeting single-mip render targets
     * ({@code mipmapEnabled == false}) to explicit LOD 0.0 via {@link SpirvExplicitLodZeroPass}.
     */
    private PackSpirvCompiler.CompiledProgram applyExplicitLodZero(
            PackSpirvCompiler.CompiledProgram compiled) {
        if (activeSingleMipTargets == null || activeSingleMipTargets.isEmpty()
                || !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.pack.explicitLodZero", true)) {
            return compiled;
        }
        SpirvModuleBundle bundle = compiled.spirv();
        if (bundle == null || bundle.fragmentWords() == null) {
            return compiled;
        }
        Set<Integer> singleMipBindings = new LinkedHashSet<>();
        for (NamedDescriptorBinding b : compiled.namedBindings()) {
            if (b == null) {
                continue;
            }
            if (b.kind() != org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                    && b.kind() != org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
                continue;
            }
            String canon = org.soutalab.facet.core.shader.PackImageNames.canonical(b.name());
            if (activeSingleMipTargets.contains(canon)) {
                singleMipBindings.add(b.binding());
            }
        }
        if (singleMipBindings.isEmpty()) {
            return compiled;
        }
        int[] origFrag = bundle.fragmentWords();
        int[] rewrittenFrag = SpirvExplicitLodZeroPass.rewrite(origFrag, singleMipBindings);
        if (rewrittenFrag == origFrag) {
            return compiled;
        }
        SpirvModuleBundle rewrittenBundle = new SpirvModuleBundle(
                bundle.vertexWords(), rewrittenFrag, bundle.geometryWords());
        String loweredFrag = compiled.stateVariantLoweredFragment();
        return new PackSpirvCompiler.CompiledProgram(
                rewrittenBundle, compiled.bindings(), compiled.namedBindings(),
                compiled.depthPrepassFragmentWords(), compiled.depthPrepassVertexWords(),
                loweredFrag != null ? rewrittenFrag : null, loweredFrag);
    }

    /**
     * Applies the compiler-seat clip/cull trim to one compiled program: when
     * reflection proves the module's accesses stay inside a smaller size, the
     * declared ClipDistance / CullDistance array lengths are rewritten to fit
     * the capabilities' device limits, so the generation gate's composition
     * accepts the program instead of refusing it (the packs' shadow programs
     * declare clip 8 + cull 1 against a combined limit of 8 while touching
     * far less - PACK-CONFIRM4-LEG-VERDICTS-2026-11-29). An unproven or
     * still-oversize declaration passes through untouched and the gate's
     * refusal stands. Compute modules are not trimmed: the built-ins are
     * vertex-processing outputs and cannot be declared there.
     *
     * <p>Ahead of the limits trim, the disabled-feature drop runs on the same
     * proof: on a device created without {@code shaderClipDistance} /
     * {@code shaderCullDistance} the declaration itself is uncreatable
     * whatever its size, so a provably-unused declaration (member and
     * capability together) is dropped instead of trimmed
     * (FIX-ANDROID-TERRAIN7-2026-12-03). A declaration the proof cannot clear
     * passes through and the gate refuses it, as before.
     */
    private PackSpirvCompiler.CompiledProgram trimToLimits(
            String programName,
            PackSpirvCompiler.CompiledProgram compiled,
            PackCompilerCapabilities caps) {
        SpirvModuleBundle bundle = compiled.spirv();
        SpirvModuleBundle dropped = SpirvClipCullTrim.dropDeclarationsForDisabledFeatures(bundle,
                caps.clipDistanceSupported(), caps.cullDistanceSupported());
        if (dropped != bundle) {
            ShaderLogger.LOGGER.info(
                    "Dropped clip/cull declarations of '{}' the device does not serve:"
                            + " shaderClipDistance={} shaderCullDistance={}"
                            + " (declarations proven unused)",
                    programName, caps.clipDistanceSupported(), caps.cullDistanceSupported());
        }
        SpirvModuleBundle trimmed = SpirvClipCullTrim.trim(dropped,
                caps.maxClipDistances(), caps.maxCullDistances(),
                caps.maxCombinedClipAndCullDistances());
        int[] origPrepassVert = compiled.depthPrepassVertexWords();
        int[] trimmedPrepassVert = origPrepassVert;
        if (origPrepassVert != null) {
            SpirvModuleBundle pvBundle = SpirvModuleBundle.of(origPrepassVert, bundle.fragmentWords());
            SpirvModuleBundle pvDropped = SpirvClipCullTrim.dropDeclarationsForDisabledFeatures(pvBundle,
                    caps.clipDistanceSupported(), caps.cullDistanceSupported());
            SpirvModuleBundle pvTrimmed = SpirvClipCullTrim.trim(pvDropped,
                    caps.maxClipDistances(), caps.maxCullDistances(),
                    caps.maxCombinedClipAndCullDistances());
            if (pvTrimmed != pvBundle) {
                trimmedPrepassVert = pvTrimmed.vertexWords();
            }
        }
        if (trimmed == dropped) {
            return (dropped == bundle && trimmedPrepassVert == origPrepassVert) ? compiled
                    : new PackSpirvCompiler.CompiledProgram(
                            dropped, compiled.bindings(), compiled.namedBindings(),
                            compiled.depthPrepassFragmentWords(), trimmedPrepassVert,
                            stateBaseFor(compiled, dropped), stateLoweredFor(compiled, dropped));
        }
        SpirvClipCullTrim.ModuleShape vertexBefore = SpirvClipCullTrim.analyze(bundle.vertexWords());
        SpirvClipCullTrim.ModuleShape vertexAfter = SpirvClipCullTrim.analyze(trimmed.vertexWords());
        ShaderLogger.LOGGER.info(
                "Trimmed clip/cull declarations of '{}' to the device limits:"
                        + " vertex clip {} -> {}, cull {} -> {} (limits clip {}, cull {}, combined {})",
                programName,
                vertexBefore.clipDeclared(), vertexAfter.clipDeclared(),
                vertexBefore.cullDeclared(), vertexAfter.cullDeclared(),
                caps.maxClipDistances(), caps.maxCullDistances(),
                caps.maxCombinedClipAndCullDistances());
        return new PackSpirvCompiler.CompiledProgram(
                trimmed, compiled.bindings(), compiled.namedBindings(),
                compiled.depthPrepassFragmentWords(), trimmedPrepassVert,
                stateBaseFor(compiled, trimmed), stateLoweredFor(compiled, trimmed));
    }

    /**
     * The draw buffers a program effectively declares: its DRAWBUFFERS /
     * RENDERTARGETS list, or buffer 0 when undeclared (the Iris default every
     * consumer of the list applies).
     */
    private static int[] effectiveDrawBuffers(ProgramDirectives directives) {
        return effectiveDrawBuffers(directives, false);
    }

    /**
     * The shadow-route form: a shadow program's draw buffers index the
     * shadow colour targets, of which only shadowcolor0..7 exist, so a
     * DRAWBUFFERS/RENDERTARGETS index of 8 or more names no target.
     * Keeping it composed a phantom shadowcolor8 attachment into the
     * stage union (with a fallback format and no render-target spec
     * behind it) instead of dropping the unusable output the way the
     * flip seat drops shadowcolor8. A list left empty by the drop
     * falls back to buffer 0, the undeclared default. The colour route
     * is unchanged: colortex8..15 are real targets.
     */
    private static int[] effectiveDrawBuffers(ProgramDirectives directives, boolean shadow) {
        int[] buffers = directives.getDrawBuffers();
        if (buffers == null || buffers.length == 0) {
            return new int[]{0};
        }
        if (!shadow) {
            return buffers;
        }
        int[] kept = java.util.Arrays.stream(buffers)
                .filter(buffer -> buffer >= 0
                        && buffer < PackShadowDirectives.MAX_SHADOW_COLOR_BUFFERS_IRIS)
                .toArray();
        return kept.length == 0 ? new int[]{0} : kept;
    }

    /**
     * The draw-target names one program declares: {@code colortex<i>} per draw-buffer
     * index, or {@code shadowcolor<i>} on the shadow route (a shadow program's draw
     * buffers index the shadow colour targets).
     */
    private static List<String> drawTargetNames(ProgramDirectives directives, boolean shadow) {
        int[] buffers = effectiveDrawBuffers(directives, shadow);
        List<String> out = new ArrayList<>(buffers.length);
        for (int b : buffers) {
            out.add((shadow ? "shadowcolor" : "colortex") + b);
        }
        return out;
    }

    private static List<List<String>> drawTargetsOf(
            Map<TerrainPassKind, List<String>> drawTargets, List<TerrainPassKind> kinds) {
        List<List<String>> out = new ArrayList<>();
        for (TerrainPassKind kind : kinds) {
            List<String> names = drawTargets.get(kind);
            if (names != null) {
                out.add(names);
            }
        }
        return out;
    }

    /**
     * The union of several draw-target lists in target-index order, so a stage scope
     * built from the union puts attachment position == target index for every program
     * sharing the stage.
     */
    private static List<String> sortedTargetUnion(List<List<String>> lists) {
        Set<String> names = new LinkedHashSet<>();
        for (List<String> list : lists) {
            names.addAll(list);
        }
        List<String> out = new ArrayList<>(names);
        out.sort(FacetPackCompiler::compareTargetNames);
        return out;
    }

    /**
     * The gbuffer stage's colour attachment union: the terrain kinds plus every
     * non-shadow catalog program, in target-index order. This is the ONE
     * composition both the ordered passes (the scope's attachments) and the
     * program lowering (fragment locations, formats, blend scatter) read, so the
     * two cannot drift apart (diagnosis T0-6).
     */
    private static List<String> gbufferColorUnion(
            Map<TerrainPassKind, List<String>> terrainDrawTargets,
            Map<String, List<String>> nonTerrainDrawTargets) {
        List<List<String>> draw = drawTargetsOf(terrainDrawTargets, List.of(
                TerrainPassKind.MAIN_SOLID, TerrainPassKind.MAIN_CUTOUT, TerrainPassKind.MAIN_TRANSLUCENT));
        for (Map.Entry<String, List<String>> catalog : nonTerrainDrawTargets.entrySet()) {
            if (!isShadowCatalogProgram(catalog.getKey())) {
                draw.add(catalog.getValue());
            }
        }
        return sortedTargetUnion(draw);
    }

    /**
     * Whether a catalog program belongs to the shadow stage: the plain shadow
     * program and its water variant. Their draw targets live in the shadow
     * colour namespace, so they compose the shadow union and never the gbuffer
     * union - counting them here would attach shadow targets to the main stage
     * (and its format key) that no main-stage program declares.
     */
    private static boolean isShadowCatalogProgram(String sourceName) {
        return "shadow".equals(sourceName) || "shadow_water".equals(sourceName);
    }

    /**
     * The shadow stage's colour attachment union: the shadow terrain kinds plus
     * the shadow catalog programs (the plain shadow program and its water
     * variant), in target-index order. The scope's depth entry (shadowtex0) is
     * not part of the colour union.
     */
    private static List<String> shadowColorUnion(
            Map<TerrainPassKind, List<String>> terrainDrawTargets,
            Map<String, List<String>> nonTerrainDrawTargets) {
        List<List<String>> draw = drawTargetsOf(terrainDrawTargets, List.of(
                TerrainPassKind.SHADOW_SOLID, TerrainPassKind.SHADOW_CUTOUT, TerrainPassKind.SHADOW_TRANSLUCENT));
        for (String name : List.of("shadow", "shadow_water")) {
            List<String> catalogTargets = nonTerrainDrawTargets.get(name);
            if (catalogTargets != null) {
                draw.add(catalogTargets);
            }
        }
        return sortedTargetUnion(draw);
    }

    /**
     * The slot remap for one program in a stage: {@code remap[k]} is the union
     * position of the program's k-th declared draw target - the attachment index
     * the fragment's k-th output must carry inside the stage scope. A target
     * missing from the union is a composition bug, not a skippable case: it would
     * silently drop the program's writes, so it fails the compile loudly.
     */
    private static int[] slotRemap(List<String> programTargets, List<String> stageUnion, String programName) {
        int[] remap = new int[programTargets.size()];
        for (int k = 0; k < remap.length; k++) {
            remap[k] = stageUnion.indexOf(programTargets.get(k));
            if (remap[k] < 0) {
                throw new IllegalStateException("program '" + programName + "' declares draw target "
                        + programTargets.get(k) + " which is missing from its stage union " + stageUnion);
            }
        }
        return remap;
    }

    /**
     * Matches a fragment-output declaration carrying an explicit location:
     * {@code layout (location = k) out <type> <name>;}. Two shapes land here:
     * the core transform's flattening of {@code gl_FragData[k]} writes
     * ({@code CommonTransformer} emits {@code iris_FragDataK} vec4s), and a
     * pack's own explicitly-located outputs, whose location is the
     * program-local draw-buffer index just the same.
     */
    // The location value is a GLSL integer constant, so hex (0x1), octal
    // (010 is 8) and the u suffix spell the same seat a decimal writes -
    // the grammar the layout-qualifier seats already read (#4587/#4589).
    // Capturing only decimal digits left those declarations unmatched
    // here, so the write kept its program-local location inside the stage
    // union and landed on a different attachment than the program
    // declared.

    /**
     * Rewrites a patched fragment's output locations from program-local draw-buffer
     * indices to stage union slots (diagnosis T0-6). The transform numbers
     * {@code gl_FragData[k]} by the program's own DRAWBUFFERS list, but inside the
     * stage scope attachment position k is the k-th member of the union of every
     * stage program's targets, so an unremapped write lands on a different
     * colortex than the program declared. A pack's own
     * {@code layout (location = k) out} declarations carry the same program-local
     * numbering and take the same remap (audit INT-05: they used to fall outside
     * the iris_FragData-only pattern and kept their local locations, silently
     * writing the union's first attachments instead of their declared buffers).
     * For the transform's own shape, only declarations whose location equals
     * their buffer index are rewritten; anything else is left untouched.
     * <p>
     * A transform write past the declared list is discarded, as GL discards it:
     * the program's draw-buffer routing never attached that buffer. The standing
     * case is the inherited damagedblock substitution in ProgramSet - a pack
     * without gbuffers_damagedblock gets the terrain-family source with its
     * draw buffers overridden to {0}, while the source's fragment still
     * writes its own buffers (BH10-2). Such a write is routed to a union
     * slot outside the program's remap, a slot whose blend entry for this
     * program is noWrite by the scatter's construction, so the value is
     * never stored; only a stage with no free slot left fails loudly, rather
     * than silently targeting a live attachment. A pack's own named output
     * past the declared list has no such inherited-substitution case and
     * fails loudly, as before.
     */
    private static String remapFragOutputs(String fragment, int[] remap, int unionSize,
                                           String programName) {
        // One indexOf candidate pass over the "layout" occurrences
        // instead of a whole-fragment regex scan plus a synchronized
        // StringBuffer copy of the entire fragment on every stage
        // compile, matched or not. parseFragOutputDeclaration parses
        // exactly the declaration grammar above where the literal
        // already matched; a refused candidate advances by one, so a
        // declaration starting inside it is still found, and a match
        // resumes after its ';' exactly as the matcher did. Text is
        // spliced into one presized builder only when a declaration
        // actually rewrites - an untouched fragment (no declaration,
        // an invalid-octal location left for the shader compiler, a
        // location/index mismatch) comes back as the same instance.
        // The discard-slot claim and both loud failures run in match
        // order, unchanged.
        int at = fragment.indexOf("layout");
        boolean[] claimed = new boolean[unionSize];
        for (int slot : remap) {
            claimed[slot] = true;
        }
        int nextFree = 0;
        StringBuilder out = null;
        int copied = 0;
        int[] bounds = new int[6];
        while (at >= 0) {
            int matchEnd = parseFragOutputDeclaration(fragment, at, bounds);
            if (matchEnd < 0) {
                at = fragment.indexOf("layout", at + 1);
                continue;
            }
            int declared = fragOutputLocation(fragment.substring(bounds[0], bounds[1]));
            String name = null;
            int slot = -1;
            boolean rewrite = false;
            if (declared >= 0) {
                name = fragment.substring(bounds[4], bounds[5]);
                Integer fragDataIndex = irisFragDataIndex(name);
                if (fragDataIndex != null) {
                    if (declared == fragDataIndex) {
                        if (fragDataIndex < remap.length) {
                            slot = remap[fragDataIndex];
                        } else {
                            // A write past the declared list is discarded, as GL
                            // discards it (BH10-2): routed to a union slot outside
                            // this program's remap, whose blend entry for the program
                            // is noWrite by the scatter's construction, so the value
                            // is never stored. Only a stage with no free slot left
                            // fails loudly, rather than silently targeting a live
                            // attachment.
                            while (nextFree < unionSize && claimed[nextFree]) {
                                nextFree++;
                            }
                            if (nextFree >= unionSize) {
                                throw new IllegalStateException("program '" + programName + "' writes gl_FragData["
                                        + fragDataIndex + "] but declares only " + remap.length
                                        + " draw buffers and the stage union has no free slot to discard it into");
                            }
                            slot = nextFree;
                            claimed[slot] = true;
                        }
                        rewrite = true;
                    }
                    // A location/index mismatch is left untouched.
                } else {
                    if (declared >= remap.length) {
                        throw new IllegalStateException("program '" + programName + "' declares fragment output '"
                                + name + "' at location " + declared + " but declares only " + remap.length
                                + " draw buffers; no stage slot exists for that write");
                    }
                    slot = remap[declared];
                    rewrite = true;
                }
            }
            // A negative declared is not a GLSL integer constant (08/09
            // are invalid octal): the declaration stays for the shader
            // compiler to reject instead of being remapped as a decimal
            // seat it never named.
            if (rewrite) {
                if (out == null) {
                    out = new StringBuilder(fragment.length() + 32);
                }
                out.append(fragment, copied, at)
                        .append("layout (location = ").append(slot).append(") out ")
                        .append(fragment, bounds[2], bounds[3]).append(' ').append(name).append(';');
                copied = matchEnd;
            }
            at = fragment.indexOf("layout", matchEnd);
        }
        if (out == null) {
            return fragment;
        }
        return out.append(fragment, copied, fragment.length()).toString();
    }

    /**
     * Parses one fragment-output declaration at a {@code layout}
     * occurrence: {@code layout\s*\(\s*location\s*=\s*TOKEN\s*\)\s*out\s+TYPE\s+NAME\s*;}
     * where TOKEN is a hex ({@code 0x} plus hex digits) or decimal
     * integer with an optional {@code u}/{@code U} suffix, and TYPE and
     * NAME are ASCII word runs. Whitespace is the regex {@code \s} set
     * (space, tab, newline, VT, FF, CR - a non-breaking-space gap never
     * matches). Returns the offset just past the {@code ;}, or -1 when
     * the candidate is not a declaration; on a match {@code bounds}
     * holds the location, type and name start/end pairs. The grammar's
     * runs are disjoint from what follows each of them, so this greedy
     * parse rules exactly as the regex did, including {@code 0x} with
     * no hex digit (the decimal reading then fails on the {@code x})
     * and a doubled {@code u} suffix.
     */
    private static int parseFragOutputDeclaration(String fragment, int at, int[] bounds) {
        int length = fragment.length();
        int i = skipRegexWhitespace(fragment, at + "layout".length());
        if (i >= length || fragment.charAt(i) != '(') {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i + 1);
        if (!fragment.startsWith("location", i)) {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i + "location".length());
        if (i >= length || fragment.charAt(i) != '=') {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i + 1);
        bounds[0] = i;
        if (i + 2 < length && fragment.charAt(i) == '0'
                && (fragment.charAt(i + 1) == 'x' || fragment.charAt(i + 1) == 'X')
                && isHexDigit(fragment.charAt(i + 2))) {
            i += 2;
            while (i < length && isHexDigit(fragment.charAt(i))) {
                i++;
            }
        } else {
            if (i >= length || fragment.charAt(i) < '0' || fragment.charAt(i) > '9') {
                return -1;
            }
            while (i < length && fragment.charAt(i) >= '0' && fragment.charAt(i) <= '9') {
                i++;
            }
        }
        if (i < length && (fragment.charAt(i) == 'u' || fragment.charAt(i) == 'U')) {
            i++;
        }
        bounds[1] = i;
        i = skipRegexWhitespace(fragment, i);
        if (i >= length || fragment.charAt(i) != ')') {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i + 1);
        if (!fragment.startsWith("out", i)) {
            return -1;
        }
        i += "out".length();
        if (i >= length || !isRegexWhitespace(fragment.charAt(i))) {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i);
        bounds[2] = i;
        while (i < length && isAsciiWordChar(fragment.charAt(i))) {
            i++;
        }
        bounds[3] = i;
        if (bounds[3] == bounds[2] || i >= length || !isRegexWhitespace(fragment.charAt(i))) {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i);
        bounds[4] = i;
        while (i < length && isAsciiWordChar(fragment.charAt(i))) {
            i++;
        }
        bounds[5] = i;
        if (bounds[5] == bounds[4]) {
            return -1;
        }
        i = skipRegexWhitespace(fragment, i);
        if (i >= length || fragment.charAt(i) != ';') {
            return -1;
        }
        return i + 1;
    }

    /** The regex {@code \s} set: space, tab, newline, VT, FF, CR. */
    private static boolean isRegexWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == 0x0B || c == '\f' || c == '\r';
    }

    /** The regex {@code \w} set: ASCII letters, digits and underscore. */
    private static boolean isAsciiWordChar(char c) {
        return c == '_' || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9');
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    /**
     * A fragment-output location constant in its written radix, or -1 for
     * a spelling GLSL rejects (08/09 are invalid octal). A value past the
     * int range saturates instead of throwing out of the remap: a named
     * output then fails loudly as past the declared buffers, and an
     * {@code iris_FragDataK} declaration reads as a location/index
     * mismatch and stays untouched, as smaller mismatches already do.
     */
    private static int fragOutputLocation(String token) {
        // Parsed in place from bounds: the u-suffix strip and the
        // hex-prefix strip each copied the token just to parse what was
        // left, and the bounds parseInt overload measured slower than
        // the substring form on these short tokens, so the digits are
        // read directly. Rulings are parseInt's: an optional sign, then
        // digits in the written radix (Character.digit for a non-ASCII
        // digit, as parseInt reads them), overflow past int saturating
        // through the same failure arm as an invalid digit.
        int end = token.endsWith("u") || token.endsWith("U")
                ? token.length() - 1 : token.length();
        int start = 0;
        int radix = 10;
        if (token.startsWith("0x") || token.startsWith("0X")) {
            start = 2;
            radix = 16;
        } else if (end > 1 && token.startsWith("0")) {
            radix = 8;
        }
        boolean negative = false;
        int i = start;
        if (i < end && (token.charAt(i) == '+' || token.charAt(i) == '-')) {
            negative = token.charAt(i) == '-';
            i++;
        }
        if (i >= end) {
            return fragOutputLocationFailure(token, end);
        }
        long value = 0;
        boolean overflow = false;
        for (; i < end; i++) {
            char c = token.charAt(i);
            int digit = c >= '0' && c <= '9' ? c - '0'
                    : c >= 'a' && c <= 'f' ? c - 'a' + 10
                    : c >= 'A' && c <= 'F' ? c - 'A' + 10
                    : c < 128 ? -1 : Character.digit(c, radix);
            if (digit < 0 || digit >= radix) {
                return fragOutputLocationFailure(token, end);
            }
            if (!overflow) {
                value = value * radix + digit;
                if (value > (negative ? 2147483648L : 2147483647L)) {
                    overflow = true;
                }
            }
        }
        return overflow ? fragOutputLocationFailure(token, end)
                : (int) (negative ? -value : value);
    }

    /** The old parse-failure arm: invalid octal reads -1, anything else saturates. */
    private static int fragOutputLocationFailure(String token, int end) {
        // The capture is digits in one radix, so the only failures are
        // an 8/9 inside an octal spelling and overflow past int.
        boolean invalidOctal = end > 1 && token.startsWith("0")
                && !token.startsWith("0x") && !token.startsWith("0X")
                && (token.indexOf('8') >= 0 && token.indexOf('8') < end
                        || token.indexOf('9') >= 0 && token.indexOf('9') < end);
        return invalidOctal ? -1 : Integer.MAX_VALUE;
    }

    /** The buffer index an {@code iris_FragDataK} name carries, or null for any other name. */
    private static Integer irisFragDataIndex(String name) {
        String prefix = "iris_FragData";
        if (!name.startsWith(prefix) || name.length() == prefix.length()) {
            return null;
        }
        for (int i = prefix.length(); i < name.length(); i++) {
            char c = name.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(name, prefix.length(), name.length(), 10);
        } catch (NumberFormatException e) {
            // Past the int range no declared location can equal it, so it
            // saturates like an overflowing location instead of throwing.
            return Integer.MAX_VALUE;
        }
    }

    private static int compareTargetNames(String a, String b) {
        int splitA = targetIndexSplit(a);
        int splitB = targetIndexSplit(b);
        // The prefix compare and both index parses read bounds in place:
        // cutting the prefixes and digit runs out copied four strings on
        // every sort comparison. The compare is String.compareTo over
        // the two prefixes, char by char, then by prefix length.
        // A long shared prefix keeps the intrinsic compareTo over the
        // cut prefixes: the char loop measured several times slower
        // there, while real target names are short and take the loop.
        if (Math.min(splitA, splitB) > 16) {
            int cmp = a.substring(0, splitA).compareTo(b.substring(0, splitB));
            if (cmp != 0) {
                return cmp;
            }
        } else {
            int shared = Math.min(splitA, splitB);
            for (int i = 0; i < shared; i++) {
                int cmp = a.charAt(i) - b.charAt(i);
                if (cmp != 0) {
                    return cmp;
                }
            }
            if (splitA != splitB) {
                return splitA - splitB;
            }
        }
        return Integer.compare(
                Integer.parseInt(a, splitA, a.length(), 10),
                Integer.parseInt(b, splitB, b.length(), 10));
    }

    private static int targetIndexSplit(String name) {
        int i = name.length();
        while (i > 0 && Character.isDigit(name.charAt(i - 1))) {
            i--;
        }
        return i;
    }

    /**
     * Adds every render target {@code bindings} names (the executor resolves descriptor
     * writes by name, so a named target is a sampled target) that is not already in
     * {@code into}. The pass input lists are the executor's ONLY source of read-side
     * layout transitions, so a sampled target missing from the list is bound in
     * whatever layout its last write left it in - the leg-6 00344/09592/09600 family
     * (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F2). The hardcoded floors at the call sites
     * stay: they cover names the lowering does not surface (the ping-pong read names).
     */
    private static void addSampledTargets(List<String> into, List<NamedDescriptorBinding> bindings,
                                          Set<String> renderTargetNames) {
        if (bindings == null) {
            return;
        }
        for (NamedDescriptorBinding binding : bindings) {
            if (binding == null) {
                continue;
            }
            String targetName = org.soutalab.facet.core.shader.PackImageNames.canonical(
                    binding.name());
            if (binding.kind()
                    != org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                // A hardware-sampler spelling (shadowtex0HW / shadowtex1HW)
                // samples the depth target, so the target is an input of the
                // pass: under the raw spelling it matched no render target
                // and the pass input lists - the executor's only source of
                // read-side layout transitions - silently omitted the shadow
                // map the program samples (ledger R-208).
                targetName = org.soutalab.facet.core.shader.PackImageNames
                        .hardwareSamplerTarget(targetName);
            }
            if (renderTargetNames.contains(targetName) && !into.contains(targetName)) {
                into.add(targetName);
            }
        }
    }

    private static List<String> boundInputs(List<NamedDescriptorBinding> bindings,
                                            Set<String> renderTargetNames) {
        List<String> out = new ArrayList<>();
        addSampledTargets(out, bindings, renderTargetNames);
        return List.copyOf(out);
    }

    private static List<String> drawBufferNames(ProgramDirectives directives) {
        int[] buffers = directives.getDrawBuffers();
        if (buffers == null || buffers.length == 0) {
            return List.of("colortex0");
        }
        List<String> out = new ArrayList<>(buffers.length);
        for (int b : buffers) {
            out.add("colortex" + b);
        }
        return out;
    }

    private static Optional<ProgramSource> resolveTerrainSource(
            ProgramFallbackResolver resolver, ProgramSet programSet, TerrainPassKind kind) {
        return switch (kind) {
            case MAIN_SOLID -> resolver.resolve(ProgramId.TerrainSolid);
            case MAIN_CUTOUT -> resolver.resolve(ProgramId.TerrainCutout);
            case MAIN_TRANSLUCENT -> resolver.resolve(ProgramId.Water);
            case SHADOW_SOLID -> resolver.resolve(ProgramId.ShadowSolid);
            case SHADOW_CUTOUT -> resolver.resolve(ProgramId.ShadowCutout);
            case SHADOW_TRANSLUCENT -> resolver.resolve(ProgramId.ShadowWater);
        };
    }

    private static boolean isShadowPass(TerrainPassKind kind) {
        return kind == TerrainPassKind.SHADOW_SOLID
                || kind == TerrainPassKind.SHADOW_CUTOUT
                || kind == TerrainPassKind.SHADOW_TRANSLUCENT;
    }

    /**
     * The format key of a whole stage scope: one colour format per union member,
     * in union order, over the stage's depth format. Every program of the stage
     * carries this key (diagnosis T0-6): the executor opens the scope with the
     * union's attachments, so a pipeline built from a program's own target list
     * disagrees with the open rendering in attachment count and order
     * (VUID-vkCmdDraw-colorAttachmentCount-06179/08910).
     */
    private static AttachmentFormatKey stageAttachmentFormats(
            PackDirectives packDirectives, List<String> unionTargets, boolean shadow) {
        int[] vkFormats = new int[unionTargets.size()];
        for (int i = 0; i < unionTargets.size(); i++) {
            String name = unionTargets.get(i);
            int targetIndex = Integer.parseInt(name, targetIndexSplit(name), name.length(), 10);
            vkFormats[i] = targetVkFormat(packDirectives, targetIndex, shadow);
        }
        return AttachmentFormatKey.of(vkFormats, DEPTH_VK_FORMAT, AttachmentFormatKey.FORMAT_UNDEFINED);
    }

    /**
     * One target's Vulkan colour format. A shadow target's format comes from the
     * SHADOW settings table - the same table buildRenderTargets builds the
     * shadowcolor specs from. Reading the colortex table for a shadow program
     * (what the pre-T0-6 per-program composition did) built shadow pipelines in
     * colortex formats over shadowcolor attachments: the leg-6 VUID-08910 shape,
     * pipeline B10G11R11_UFLOAT_PACK32 against an R8G8B8A8_UNORM attachment
     * (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F3).
     */
    private static int targetVkFormat(PackDirectives packDirectives, int targetIndex, boolean shadow) {
        InternalTextureFormat fmt;
        if (shadow) {
            var shadowSettings = packDirectives.getShadowDirectives().getColorSamplingSettings();
            var setting = targetIndex >= 0 && targetIndex < shadowSettings.size()
                    ? shadowSettings.get(targetIndex)
                    : null;
            fmt = setting != null ? setting.getFormat() : InternalTextureFormat.RGBA8;
        } else {
            var s = packDirectives.getRenderTargetDirectives().getRenderTargetSettings().get(targetIndex);
            fmt = s != null ? s.getInternalFormat() : InternalTextureFormat.RGBA8;
        }
        return fmt.getColorRenderableFallback().getVkFormat();
    }

    /**
     * A program's blend spec in PROGRAM-LOCAL indexing: one entry per declared
     * draw buffer, in DRAWBUFFERS order. Per-buffer overrides name their buffer
     * by COLORTEX NUMBER, so an override lands on the slot where that buffer sits
     * in the program's own list - not on the slot the number itself names
     * (diagnosis T0-6: with DRAWBUFFERS:03648 an override for colortex4 belongs
     * to slot 2, and overrides for colortex8/12 were dropped outright when the
     * list was program-sized). Overrides naming a buffer the program does not
     * draw are inapplicable and skipped. The caller scatters the result over the
     * stage union before it reaches a pipeline.
     */
    /**
     * The attachments of a program that take the game's own blend state, as a bit set over the
     * stage's attachment slots: none when the pack declares {@code blend.<program>} or the program
     * id fixes its state, otherwise every drawn slot without a {@code blend.<program>.<buffer>}.
     * The celestial program's built-in is not a fixed state but a stand-in for the sun and moon
     * draws; the End sky and mod skies draw through the same program with another function, so
     * there the draw's own state wins.
     */
    static int gameBlendSlots(ProgramId id, ProgramDirectives directives, int[] drawBuffers,
                              int[] remap) {
        if (directives.getBlendModeOverride().isPresent()
                || (id.getBlendModeOverride() != null && id != ProgramId.SkyTextured)) {
            return 0;
        }
        int slots = 0;
        for (int i = 0; i < remap.length; i++) {
            boolean declared = false;
            for (BufferBlendInformation info : directives.getBufferBlendOverrides()) {
                declared |= i < drawBuffers.length && info.getIndex() == drawBuffers[i];
            }
            if (!declared) {
                slots |= 1 << remap[i];
            }
        }
        return slots;
    }

    /** The pre-EST-02 call form: no built-in default override. */
    private static BlendStateSpec buildBlendSpec(
            ProgramDirectives directives, int[] drawBuffers, @Nullable TerrainPassKind kind) {
        return buildBlendSpec(directives, drawBuffers, kind, null);
    }

    private static BlendStateSpec buildBlendSpec(
            ProgramDirectives directives, int[] drawBuffers, @Nullable TerrainPassKind kind,
            @Nullable BlendModeOverride builtInDefault) {
        int count = Math.max(1, drawBuffers.length);
        AttachmentBlendSpec defaultSpec = (kind == TerrainPassKind.MAIN_TRANSLUCENT || kind == TerrainPassKind.SHADOW_TRANSLUCENT)
                ? AttachmentBlendSpec.alphaBlend()
                : AttachmentBlendSpec.opaque();
        return buildBlendSpec(directives, drawBuffers, defaultSpec, builtInDefault);
    }

    /**
     * The blend-spec composition over a caller-chosen default: a declared
     * program-wide override (shaders.properties, or the program's own
     * built-in default) replaces the default, and per-buffer overrides
     * replace individual slots of the result.
     */
    private static BlendStateSpec buildBlendSpec(
            ProgramDirectives directives, int[] drawBuffers, AttachmentBlendSpec defaultSpec,
            @Nullable BlendModeOverride builtInDefault) {
        int count = Math.max(1, drawBuffers.length);

        if (builtInDefault != null) {
            defaultSpec = builtInDefault.toAttachmentBlendSpec();
        }
        BlendModeOverride globalOverride = directives.getBlendModeOverride().orElse(null);
        if (globalOverride != null) {
            defaultSpec = globalOverride.toAttachmentBlendSpec();
        }

        List<AttachmentBlendSpec> list = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            list.add(defaultSpec);
        }
        for (BufferBlendInformation info : directives.getBufferBlendOverrides()) {
            BufferBlendOverride bo = new BufferBlendOverride(info.getIndex(), info.getBlendMode());
            int slot = -1;
            for (int i = 0; i < drawBuffers.length; i++) {
                if (drawBuffers[i] == bo.getIndex()) {
                    slot = i;
                    break;
                }
            }
            if (slot >= 0) {
                list.set(slot, bo.toAttachmentBlendSpec());
            }
        }
        return new BlendStateSpec(list);
    }

    /**
     * The terrain program's alpha test: the pack's {@code alphaTest.<program>}
     * override wins as declared - function and reference together, with the
     * OFF form resolving to a disabled test rather than a clamped threshold.
     * Without an override the pass kind's vanilla Minecraft default applies:
     * {@code SOLID} terrain renders with {@code GL_ALPHA_TEST} disabled
     * ({@link AlphaTest#ALWAYS}), which removes the injected fragment
     * {@code discard} and enables hardware Early-Z / HiZ on solid terrain
     * (and makes front-to-back sorting effective). {@code CUTOUT} and
     * {@code TRANSLUCENT} keep {@code GREATER} with their standard thresholds.
     */
    static AlphaTest resolveAlphaTest(Optional<AlphaTestOverride> override, TerrainPassKind kind) {
        if (override.isPresent()) {
            return override.get().getAlphaTest() == null
                    ? AlphaTest.ALWAYS
                    : override.get().getAlphaTest();
        }
        return switch (kind) {
            case MAIN_SOLID, SHADOW_SOLID -> AlphaTest.ALWAYS;
            case MAIN_CUTOUT, SHADOW_CUTOUT -> new AlphaTest(AlphaTestFunction.GREATER, 0.1f);
            case MAIN_TRANSLUCENT, SHADOW_TRANSLUCENT -> new AlphaTest(AlphaTestFunction.GREATER, 0.0001f);
        };
    }

    /**
     * The non-terrain program's alpha test: the pack's override as declared,
     * or the historical default (GREATER 0.0) when the pack declares none.
     */
    static AlphaTest resolveAlphaTest(Optional<AlphaTestOverride> override) {
        if (override.isPresent()) {
            return override.get().getAlphaTest() == null
                    ? AlphaTest.ALWAYS
                    : override.get().getAlphaTest();
        }
        return new AlphaTest(AlphaTestFunction.GREATER, 0.0f);
    }

    /**
     * The terrain depth-write rule: every kind writes depth. The OptiFine
     * depth-buffer contract makes depthtex0 (and shadowtex0) the EVERYTHING
     * textures - translucent terrain included - and builds the no-translucent
     * depthtex1 / depthtex2 by snapshot placement (both copies sit between
     * the opaque and translucent halves of the plan), never by withholding
     * the translucent half's writes. The previous rule resolved the
     * translucent kinds through the pack's stained-glass derivation, which
     * left water writing no depth at all in normally-blending packs (BSL,
     * Complementary): depthtex0 then equalled depthtex1 over water, and
     * every water-depth consumer (depth absorption, refraction, reflection,
     * underwater fog, shadowtex0's water contribution) read a scene with the
     * water surface missing (H2-02). Vanilla and Iris both draw translucent
     * terrain with depth writes on.
     */
    private static boolean resolveDepthWrite(TerrainPassKind kind) {
        return true;
    }

    /**
     * The non-terrain form of the depth-write rule: every program writes
     * depth, exactly as the terrain kinds resolve - the catalog programs
     * draw into the same depthtex0 the contract above describes, the water
     * programs and the other translucent-stage programs included. Two
     * unconditional exceptions stand ahead of the rule: the sky programs
     * (see {@link #isSkyStage}) and the armor glint, each grounded in its
     * vanilla renderer's masked depth writes. Two pack-declared exceptions
     * follow: {@code rain.depth} (OptiFine default false, matching vanilla's
     * {@code depthMask(false)} weather draws) drives the weather program's
     * depth write, and {@code beacon.beam.depth} (default false) drives the
     * beacon beam's. The answer here is program-wide; the executor drops the
     * write again for the beam's blended glow, which Iris and vanilla keep out
     * of depth. Iris's other split, rain writing only depthtex0, has no seat:
     * the gbuffer keeps a single depth target.
     */
    private static boolean resolveDepthWrite(ProgramId id, PackDirectives directives) {
        if (isSkyStage(id)) {
            return false;
        }
        if (id == ProgramId.ArmorGlint) {
            // The glint is drawn over the armor at the armor's own depth with
            // the depth test at EQUAL and writes masked off (vanilla
            // LayerArmorBase.renderGlint: depthFunc(514), depthMask(false)):
            // it decorates the surface the armor pass already stamped, and a
            // depth-writing glint would stamp its shimmer into the depth the
            // deferred passes read. Unconditional, like the sky rule - it is
            // not a translucent-stage question.
            return false;
        }
        if (id == ProgramId.Weather) {
            return directives.rainDepth();
        }
        if (id == ProgramId.BeaconBeam) {
            return directives.beaconBeamDepth();
        }
        return true;
    }

    /**
     * The terrain form of the {@code backFace.<layer>} directives (OptiFine
     * default false, back-face culling on - the vanilla terrain state): a
     * {@code true} declaration frees that layer's back faces, for packs whose
     * vertex work makes interior faces meaningful. Facet's single cutout
     * program serves both vanilla cutout layers (CUTOUT and CUTOUT_MIPPED
     * both route to {@code MAIN_CUTOUT}), so either cutout key frees it.
     * Shadow kinds never enter: the shadow pass keeps its own culling rule.
     */
    private static boolean rendersBackFaces(TerrainPassKind kind, PackDirectives directives) {
        return switch (kind) {
            case MAIN_SOLID -> directives.backFaceSolid();
            case MAIN_CUTOUT -> directives.backFaceCutout() || directives.backFaceCutoutMipped();
            case MAIN_TRANSLUCENT -> directives.backFaceTranslucent();
            default -> false;
        };
    }

    /**
     * The depth comparison a non-terrain program's pipeline is built with: the
     * program id's built-in default where one is declared (the armor glint's
     * EQUAL, the eyes layers' LESS_OR_EQUAL), {@link DepthCompareOp#DEFAULT} everywhere else - the value every
     * pipeline carried while the factory hardcoded it.
     */
    private static DepthCompareOp resolveDepthCompareOp(ProgramId id) {
        DepthCompareOp declared = id.getDefaultDepthCompareOp();
        return declared != null ? declared : DepthCompareOp.DEFAULT;
    }

    /**
     * The sky programs replay the vanilla dome, which the game itself draws
     * with depth writes masked off ({@code GlStateManager.depthMask(false)}
     * in {@code RenderGlobal.renderSky}): the dome is the frame's backdrop,
     * never an occluder. Letting it write depth stamps its ceiling (the
     * horizontal sky quad at y=+16) into depthtex0/1, and the deferred and
     * composite passes then read the whole sky above that ceiling as
     * occluded (CLOUD-01: volumetric clouds survived only in the horizon
     * band outside the dome quad). The exception is unconditional: it does
     * not follow any pack declaration, so no pack shape (a pack that forces
     * water blending off included) can resurrect the dome's depth write.
     */
    private static boolean isSkyStage(ProgramId id) {
        return id == ProgramId.SkyBasic || id == ProgramId.SkyTextured;
    }

    /**
     * The translucent-stage classification: the water programs, the
     * {@code *_translucent} variants, clouds and weather (the engine's own
     * stage taxonomy, the one {@code Lane2CaptureLedger} windows by). This
     * now serves only the G-buffer halves' input split (the translucent
     * catalog names fed to {@code buildOrderedPasses}); the depth-write rule
     * no longer consults it - see {@link #resolveDepthWrite(ProgramId)}.
     */
    private static boolean isTranslucentStage(ProgramId id) {
        return switch (id) {
            case Water, HandWater, BlockTrans, EntitiesTrans, ParticlesTrans,
                    Clouds, Weather -> true;
            default -> false;
        };
    }

    /**
     * The stages whose draws the game itself issues with face culling
     * disabled, so the pack pipelines must not cull them either (shadow
     * hunt 2, O-5): the clouds ({@code RenderGlobal.renderClouds} and
     * {@code renderCloudsFancy} both call {@code GlStateManager.disableCull})
     * and the weather ({@code EntityRenderer.renderRainSnow} disables
     * culling around the rain/snow draws). The sky joins them on the pack
     * side: the dome, the void plane under the world and the sun/moon quads
     * are inside-out geometry, and back-face culling eats the void plane
     * and the far side of the celestial quads (hunt 3, section 1.3).
     * Particles are deliberately NOT here: vanilla never disables culling
     * for them - their quads are camera-facing by construction - so the
     * hunt's prescription to free them as well does not match the vanilla
     * original and is not taken.
     */
    private static boolean isCullFreeStage(ProgramId id) {
        return switch (id) {
            case SkyBasic, SkyTextured, Clouds, Weather -> true;
            default -> false;
        };
    }

    /**
     * The catalog default blend for a program that declares none: the
     * translucent stages blend by alpha, exactly as the translucent
     * terrain kinds do, instead of overwriting opaquely (shadow hunt 2,
     * O-5: rain, snow, particles, translucent entities and translucent
     * blocks drew as opaque rectangles whenever a pack did not spell
     * {@code blend.*}). SkyTextured is deliberately not here: the sun and
     * moon textures have no alpha (RGB, near-black ground), so the
     * celestial quads are additive draws, not alpha draws - that state is
     * the program id's built-in blend override (item 6-継,
     * q-facet-v040-1095), and an alpha-blend default here painted the
     * texture ground over the sky as a dark plate. A declared override
     * (shaders.properties, or the program's built-in default) still wins
     * over this default inside {@code buildBlendSpec}.
     */
    private static AttachmentBlendSpec defaultBlendOf(ProgramId id) {
        return isTranslucentStage(id)
                ? AttachmentBlendSpec.alphaBlend()
                : AttachmentBlendSpec.opaque();
    }
}
