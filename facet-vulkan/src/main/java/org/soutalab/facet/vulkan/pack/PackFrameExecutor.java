/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.NonTerrainPackTarget;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackStageSlice;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.NamedDescriptorBinding;
import org.soutalab.facet.shader.compiler.NonTerrainProgramCatalog;
import org.soutalab.facet.shader.shaderpack.FilledIndirectPointer;
import org.soutalab.facet.shader.shaderpack.IndirectPointer;
import org.soutalab.facet.vulkan.FrameCoordinator;
import org.soutalab.facet.vulkan.GpuPassTimingReport;
import org.soutalab.facet.vulkan.PresentFlip;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;
import org.soutalab.facet.vulkan.terrain.lane1.Lane1CommandStream;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

import static org.lwjgl.vulkan.VK13.*;

/**
 * The shader pack Vulkan 1.3 executor (plan section 2.3, stage S5-b): walks a compiled pack's
 * {@link PackExecutionPlan} in the fixed P0-P5 template and records the whole frame natively -
 * pack uniforms and views (P0), begin compute (P1), the shadow stage with the non-terrain
 * lane's window between CUTOUT and TRANSLUCENT (P2), the gbuffer stage with its two windows
 * and the depth copies (P3), the deferred/composite fullscreen chain over ping-pong targets
 * (P4) and the final pass straight into the swapchain (P5). No stage ever passes through the
 * GL converter: terrain goes through {@link PackTerrainDriver}, non-terrain programs through
 * {@link NonTerrainPackTarget}, everything else is recorded here directly.
 *
 * <p>The executor is deliberately self-contained: it receives the frame's command buffer and
 * a {@link PackFrameEnvironment} and owns every pack-side GPU object (attachments in the
 * shared slab, the uniform ring, descriptor sets, pipelines, SSBO arena, custom textures).
 * Final frame integration - who calls {@link #executeFrame} and in which command buffer -
 * belongs to the frame coordinator.
 */
public final class PackFrameExecutor implements AutoCloseable {

    /** Per-program descriptor knowledge: layout bindings plus the name of each binding. */
    private static final class ProgramInfo {
        final List<PackDescriptorManager.LayoutBinding> layoutBindings = new ArrayList<>();
        final Map<Integer, String> nameByBinding = new HashMap<>();
        final Map<Integer, DescriptorBindingPlan.Kind> kindByBinding = new HashMap<>();
        /** Bindings declared {@code sampler*Shadow} in GLSL (diagnosis T0-5f). */
        final Map<Integer, Boolean> shadowByBinding = new HashMap<>();
        /** The GLSL type spelling of each image/sampler binding, when its route surfaces one. */
        final Map<Integer, String> imageTypeByBinding = new HashMap<>();
        /**
         * The texture stage this program's custom-texture declarations belong
         * to (hunt H3-05 evidence 3): image resolution consults the stage's
         * own table before the frame's attachments, so a stage-scoped
         * declaration under a render target's name wins for this program only.
         */
        org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage =
                org.soutalab.facet.shader.shaderpack.texture.TextureStage.GBUFFERS_AND_SHADOW;
        /**
         * Whether this program's descriptor set has been written for each
         * (frame slot, stage slice) of the frame in flight: the once-per-frame
         * write guard {@code bindSet} consults, reset at the head of every
         * {@code executeFrame}. Sized once after registration (DS PERF P-8:
         * this replaces a per-call string key in a hash set).
         */
        boolean[] writtenBySlotSlice;

        void add(int binding, DescriptorBindingPlan.Kind kind, int stageMask, int count,
                 String name, String declaredType) {
            layoutBindings.add(new PackDescriptorManager.LayoutBinding(binding, kind, stageMask, count));
            kindByBinding.put(binding, kind);
            if (name != null) {
                // The one seat every name consumer reads: a target addressed
                // by its storage-image spelling (colorimg<N>) is registered
                // under the canonical target name, so resolution, input
                // transitions and storage-write notes all see the target the
                // frame actually owns (shadow hunt H2-04). A sampled binding
                // addressed by a hardware-sampler spelling (shadowtex0HW /
                // shadowtex1HW) is registered under the depth target it
                // samples the same way: under the raw spelling the name
                // matched no attachment and the binding fell to the 1x1 white
                // fallback - under a comparison sampler every sample read
                // "fully lit" and the pack's shadows vanished whole (ledger
                // R-208, Complementary audit C4-03). The comparison follows
                // the declaration, recorded in shadowByBinding, never the
                // name. Storage bindings keep the canonical name only: an HW
                // spelling is never a write target.
                String resolved =
                        org.soutalab.facet.core.shader.PackImageNames.canonical(name);
                if (kind == DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                        || kind == DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
                    resolved = org.soutalab.facet.core.shader.PackImageNames
                            .hardwareSamplerTarget(resolved);
                }
                nameByBinding.put(binding, resolved);
            }
            if (declaredType != null) {
                imageTypeByBinding.put(binding, declaredType);
            }
        }
    }

    private final VulkanContext context;
    private final CompiledShaderPack pack;
    private final PackTerrainDriver terrainDriver;
    private final int framesInFlight;

    private final PackUniformBuffer uniforms;
    private final PackAttachments attachments;
    private final PackDescriptorManager descriptors;
    private final PackPipelineFactory pipelines;
    private final PackSsboArena ssboArena;
    private final PackTextures textures;
    private final PackCustomImages customImages;
    private PackGpuBuffer dummyStorageBuffer;
    private final PackCenterDepthSampler centerDepthSampler;
    /**
     * The attachment readback probe (debug instrument, the hunt-lg
     * escalation): null unless armed by its debug gate, so a disarmed
     * executor pays only the null checks at the probe's seats.
     */
    private final PackAttachmentReadbackProbe attachmentReadback;

    private final Map<String, ProgramInfo> programs = new LinkedHashMap<>();
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongMap> nonTerrainPipelines =
            new HashMap<>();

    // Frame-recording scratch (DS PERF P-8): lists and maps the frame path used
    // to allocate per frame / per stage / per draw, held on the executor and
    // cleared at each use. Every consumer reads its scratch synchronously
    // before the next use (the correspondence note joins the stage names, the
    // stage-target binder copies the handle map, descriptor writes are applied
    // by writeSet on the spot), so no scratch content ever escapes its seat.
    private static final int SLICE_COUNT = PackStageSlice.values().length;
    private final List<String> stagesRanScratch = new ArrayList<>();
    private final List<String> alternateOutputsScratch = new ArrayList<>();
    private final List<PackFrameEnvironment.ShadowBlockEntity> shadowGatherScratch =
            new ArrayList<>();
    private final Map<String, Long> stageHandlesScratch = new LinkedHashMap<>();
    private final ArrayList<PackDescriptorManager.Write> writesScratch = new ArrayList<>();

    // GPU stage timings: one timestamp pool, 2 queries per stage boundary per slot.
    private static final int MAX_STAGE_QUERIES = 32;
    private long timestampPool;
    private double timestampPeriodNanos = 1.0;
    private final Map<String, Long> stageTimingsNanos = new LinkedHashMap<>();
    private int stageQueryCursor;
    private final List<String> stageQueryNames = new ArrayList<>();

    private int skippedComputePasses;
    private int skippedFinalPasses;
    /**
     * Rendering instances this executor has opened and not yet closed (ruling Q-A
     * section 2): every begin/end in this class goes through the tracked helpers
     * below, whose finally pairing returns the depth to 0 even when a stage throws -
     * a failed frame must not leave a rendering instance open on the caller's command
     * buffer. Readable through {@link #openRenderingDepth()}.
     */
    private int renderingDepth;

    /**
     * Whether the most recent {@link #executeFrame} call ran its final stage to the
     * frame target (the stage ran and was not skipped): the promotion signal of the
     * Q-B ruling (OPUS-PACK-RUNTIME-RULING-2026-11-29). False before any frame and
     * after a frame that recorded nothing or skipped its final.
     */
    private boolean lastFinalCompleted;
    /** The frame id of the executeFrame call in flight: the fallback census' frame stamp. */
    private long currentFrameId = -1L;
    private boolean sized;
    private int lastViewWidth;
    private int lastViewHeight;
    /**
     * The setup stage's execution state: the plan's SETUP passes are load-time
     * work, dispatched on the first recorded frame and again whenever the
     * frame extent changes (the state they initialise is extent-shaped), and
     * skipped on every other frame. The extent they last ran at is part of
     * the state, so a frame recorded at an unchanged extent never re-runs
     * them and a resize always does.
     */
    private boolean setupDispatched;
    private int setupExtentWidth = -1;
    private int setupExtentHeight = -1;
    private final Map<Integer, List<String>> pendingSpansBySlot = new HashMap<>();

    public PackFrameExecutor(VulkanContext context, CompiledShaderPack pack,
                             PackTerrainDriver terrainDriver, PackSubmitter submitter,
                             int framesInFlight, int shadowExtent) {
        this.context = context;
        this.pack = pack;
        this.terrainDriver = terrainDriver;
        this.framesInFlight = Math.max(1, framesInFlight);

        PackExecutionPlan plan = pack.executionPlan();
        // Construction rolls back on failure (BH6-2): a constructor that throws
        // leaves the caller with no executor to retire - ShaderPackRuntime's
        // retireExecutor() is a no-op while its executor field is unassigned -
        // so whatever was already built would stay resident per failed attempt.
        // The components are therefore built into locals first and closed in
        // reverse order on any failure before the fields are assigned.
        PackUniformBuffer builtUniforms = null;
        PackAttachments builtAttachments = null;
        PackDescriptorManager builtDescriptors = null;
        PackPipelineFactory builtPipelines = null;
        PackSsboArena builtSsboArena = null;
        PackTextures builtTextures = null;
        PackCustomImages builtCustomImages = null;
        PackCenterDepthSampler builtCenterDepthSampler = null;
        PackAttachmentReadbackProbe builtAttachmentReadback = null;
        try {
            builtUniforms = new PackUniformBuffer(context.physicalDevice(), context.device(),
                    plan, this.framesInFlight);

            Set<String> storageTargets = new java.util.HashSet<>();
            for (List<NamedDescriptorBinding> bindings : pack.namedBindings().values()) {
                for (NamedDescriptorBinding binding : bindings) {
                    if (binding.kind() == DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                        storageTargets.add(binding.name());
                    }
                }
            }
            builtAttachments = new PackAttachments(context, plan, shadowExtent, storageTargets);
            builtDescriptors = new PackDescriptorManager(context, this.framesInFlight);
            builtPipelines = new PackPipelineFactory(context);
            builtSsboArena = new PackSsboArena(context, pack.sourcePack().getBufferObjects());
            builtTextures = new PackTextures(context, submitter, this.framesInFlight);
            builtCustomImages = new PackCustomImages(context, plan.customImages());
            builtAttachmentReadback = PackAttachmentReadbackProbe.create(context, this.framesInFlight);
            builtCenterDepthSampler = new PackCenterDepthSampler(context, this.framesInFlight);
            // Stage-scoped custom textures load into their stage's own table (hunt
            // H3-05 evidence 3): flattening them into one map made same-named
            // declarations collide across stages and left a stage's override of a
            // render target name unresolvable per stage.
            pack.sourcePack().getCustomTextureDataMap().forEach(builtTextures::loadCustomTextures);
            builtTextures.loadCustomTextures(pack.sourcePack().getIrisCustomTextureDataMap());
            // The noise texture (diagnosis T0-5c): the pack's texture.noise image, or
            // the generated field at the pack's declared resolution - "noisetex"
            // must never reach the 1x1 fallback.
            builtTextures.loadNoise(pack.sourcePack().getCustomNoiseTexture(),
                    pack.noiseTextureResolution());
        } catch (RuntimeException | Error failure) {
            closePartlyBuilt(failure, builtCenterDepthSampler, builtAttachmentReadback,
                    builtCustomImages, builtTextures,
                    builtSsboArena, builtPipelines, builtDescriptors, builtAttachments,
                    builtUniforms);
            throw failure;
        }
        this.uniforms = builtUniforms;
        this.attachments = builtAttachments;
        this.descriptors = builtDescriptors;
        this.pipelines = builtPipelines;
        this.ssboArena = builtSsboArena;
        this.textures = builtTextures;
        this.customImages = builtCustomImages;
        this.centerDepthSampler = builtCenterDepthSampler;
        this.attachmentReadback = builtAttachmentReadback;
        try {
            registerPrograms();
            for (ProgramInfo info : programs.values()) {
                info.writtenBySlotSlice = new boolean[this.framesInFlight * SLICE_COUNT];
            }
            createTimestampPool();
        } catch (RuntimeException | Error failure) {
            // Every component field is assigned here, so the ordinary close is
            // the rollback; the half-built executor never escapes.
            try {
                close();
            } catch (RuntimeException | Error closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /** Closes the non-null parts in the given (reverse-construction) order, suppressing close failures onto the original. */
    private static void closePartlyBuilt(Throwable failure, AutoCloseable... parts) {
        for (AutoCloseable part : parts) {
            if (part != null) {
                try {
                    part.close();
                } catch (Exception closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
        }
    }

    // ------------------------------------------------------------------ registration

    private void registerPrograms() {
        // Terrain programs: binding plans come from the stage programs themselves.
        // Method A (diagnosis T0-2): each kind is a pair of programs - the axis-stream
        // program under the kind's key and its general-stream variant under the
        // ":general" key - each with its own descriptor set, because the two sets'
        // quad-stream binding names different slab buffers.
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            pack.terrainPrograms().programFor(kind).ifPresent(program -> {
                registerTerrainProgram(terrainKey(kind), program);
                pack.terrainPrograms().generalProgramFor(kind).ifPresent(general ->
                        registerTerrainProgram(terrainGeneralKey(kind), general));
            });
        }
        // Non-terrain programs (Lane 2's catalog).
        for (NonTerrainProgramCatalog.ProgramSpec spec : pack.nonTerrainPrograms().allPrograms().values()) {
            ProgramInfo info = new ProgramInfo();
            List<NamedDescriptorBinding> named = pack.namedBindingsFor(spec.programName());
            Map<Integer, String> names = namesByBinding(named);
            Map<Integer, String> types = typesByBinding(named);
            info.shadowByBinding.putAll(shadowByBinding(named));
            for (DescriptorBindingPlan.Binding binding : spec.bindings().bindings()) {
                info.add(binding.binding(), binding.kind(),
                        PackDescriptorManager.stageMask(binding.stages()),
                        binding.descriptorCount(), names.get(binding.binding()),
                        types.get(binding.binding()));
            }
            programs.put(spec.programName(), info);
            descriptors.registerProgram(spec.programName(), info.layoutBindings);
        }
        // Fullscreen passes and compute passes: the plan carries no binding plan for them, so
        // the layout is reflected from the modules and named from the compiler's table.
        for (PackExecutionPlan.OrderedPass pass : pack.executionPlan().passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass
                    || pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass
                    || pass instanceof PackExecutionPlan.OrderedPass.PreparePass
                    || pass instanceof PackExecutionPlan.OrderedPass.DeferredPass
                    || pass instanceof PackExecutionPlan.OrderedPass.CompositePass
                    || pass instanceof PackExecutionPlan.OrderedPass.FinalPass) {
                String key = passKey(pass.name());
                if (programs.containsKey(key)) {
                    continue;
                }
                ProgramInfo info = new ProgramInfo();
                info.textureStage = pass instanceof PackExecutionPlan.OrderedPass.PreparePass
                        ? org.soutalab.facet.shader.shaderpack.texture.TextureStage.PREPARE
                        : pass instanceof PackExecutionPlan.OrderedPass.DeferredPass
                        ? org.soutalab.facet.shader.shaderpack.texture.TextureStage.DEFERRED
                        : org.soutalab.facet.shader.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL;
                List<NamedDescriptorBinding> named = pack.namedBindingsFor(pass.name());
                Map<Integer, String> names = namesByBinding(named);
                Map<Integer, String> types = typesByBinding(named);
                info.shadowByBinding.putAll(shadowByBinding(named));
                Set<Integer> seen = new java.util.HashSet<>();
                pass.program().ifPresent(bundle -> {
                    for (SpirvReflection.ModuleInfo module : List.of(
                            SpirvReflection.reflect(bundle.vertexWords()),
                            SpirvReflection.reflect(bundle.fragmentWords()))) {
                        for (SpirvReflection.DescriptorVariable variable : module.descriptors()) {
                            if (seen.add(variable.binding())) {
                                info.add(variable.binding(), kindOf(variable.kind()),
                                        VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT,
                                        1, names.getOrDefault(variable.binding(), variable.name()),
                                        types.get(variable.binding()));
                            }
                        }
                    }
                });
                programs.put(key, info);
                descriptors.registerProgram(key, info.layoutBindings);
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass) {
                String key = computeKey(pass.name());
                if (programs.containsKey(key)) {
                    continue;
                }
                ProgramInfo info = new ProgramInfo();
                info.textureStage = textureStageOf(
                        ((PackExecutionPlan.OrderedPass.ComputePass) pass).stage());
                List<NamedDescriptorBinding> named = pack.namedBindingsFor(pass.name());
                Map<Integer, String> names = namesByBinding(named);
                Map<Integer, String> types = typesByBinding(named);
                info.shadowByBinding.putAll(shadowByBinding(named));
                int[] words = pack.computeModules().get(pass.name());
                if (words != null) {
                    for (SpirvReflection.DescriptorVariable variable
                            : SpirvReflection.reflect(words).descriptors()) {
                        info.add(variable.binding(), kindOf(variable.kind()),
                                VK_SHADER_STAGE_COMPUTE_BIT, 1,
                                names.getOrDefault(variable.binding(), variable.name()),
                                types.get(variable.binding()));
                    }
                }
                programs.put(key, info);
                descriptors.registerProgram(key, info.layoutBindings);
            }
        }
    }

    /**
     * The texture stage a compute pass's custom-texture declarations belong
     * to: the pass's position in the frame graph. A shadow-position compute
     * pass is the shadowcomp program group, whose declarations live under
     * {@code texture.shadowcomp.*}.
     */
    private static org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStageOf(
            PackExecutionPlan.OrderedPass.ComputeStage stage) {
        return switch (stage) {
            case SETUP -> org.soutalab.facet.shader.shaderpack.texture.TextureStage.SETUP;
            case BEGIN -> org.soutalab.facet.shader.shaderpack.texture.TextureStage.BEGIN;
            case SHADOW -> org.soutalab.facet.shader.shaderpack.texture.TextureStage.SHADOWCOMP;
            case PREPARE -> org.soutalab.facet.shader.shaderpack.texture.TextureStage.PREPARE;
            case DEFERRED -> org.soutalab.facet.shader.shaderpack.texture.TextureStage.DEFERRED;
            case COMPOSITE, FINAL ->
                    org.soutalab.facet.shader.shaderpack.texture.TextureStage.COMPOSITE_AND_FINAL;
        };
    }

    private static Map<Integer, String> namesByBinding(List<NamedDescriptorBinding> named) {
        Map<Integer, String> names = new HashMap<>();
        for (NamedDescriptorBinding binding : named) {
            names.put(binding.binding(), binding.name());
        }
        return names;
    }

    /** The declared GLSL type spellings of one program's named bindings, by binding index. */
    private static Map<Integer, String> typesByBinding(List<NamedDescriptorBinding> named) {
        Map<Integer, String> types = new HashMap<>();
        for (NamedDescriptorBinding binding : named) {
            if (binding.declaredType() != null) {
                types.put(binding.binding(), binding.declaredType());
            }
        }
        return types;
    }

    /** The shadow-declared subset of one program's named bindings, by binding index. */
    private static Map<Integer, Boolean> shadowByBinding(List<NamedDescriptorBinding> named) {
        Map<Integer, Boolean> shadow = new HashMap<>();
        for (NamedDescriptorBinding binding : named) {
            if (binding.shadowSampler()) {
                shadow.put(binding.binding(), Boolean.TRUE);
            }
        }
        return shadow;
    }

    private static DescriptorBindingPlan.Kind kindOf(SpirvReflection.DescriptorKind kind) {
        return switch (kind) {
            case UNIFORM_BUFFER -> DescriptorBindingPlan.Kind.UNIFORM_BUFFER;
            case STORAGE_BUFFER -> DescriptorBindingPlan.Kind.STORAGE_BUFFER;
            case COMBINED_IMAGE_SAMPLER -> DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER;
            case SAMPLED_IMAGE -> DescriptorBindingPlan.Kind.SAMPLED_IMAGE;
            case STORAGE_IMAGE -> DescriptorBindingPlan.Kind.STORAGE_IMAGE;
            case SAMPLER -> DescriptorBindingPlan.Kind.SAMPLER;
        };
    }

    /** Registers one terrain program's binding plan under one program key. */
    private void registerTerrainProgram(String key, TerrainStageProgram program) {
        ProgramInfo info = new ProgramInfo();
        List<NamedDescriptorBinding> named = pack.namedBindingsFor(key);
        Map<Integer, String> names = namesByBinding(named);
        Map<Integer, String> types = typesByBinding(named);
        info.shadowByBinding.putAll(shadowByBinding(named));
        for (DescriptorBindingPlan.Binding binding : program.bindings().bindings()) {
            info.add(binding.binding(), binding.kind(),
                    PackDescriptorManager.stageMask(binding.stages()),
                    binding.descriptorCount(), names.get(binding.binding()),
                    types.get(binding.binding()));
        }
        programs.put(key, info);
        descriptors.registerProgram(key, info.layoutBindings);
    }

    static String terrainKey(TerrainPassKind kind) {
        return "terrain:" + kind.name();
    }

    static String terrainGeneralKey(TerrainPassKind kind) {
        return terrainKey(kind) + ":general";
    }

    static String passKey(String passName) {
        return "pass:" + passName;
    }

    static String computeKey(String passName) {
        return "compute:" + passName;
    }

    // ------------------------------------------------------ rendering depth contract

    /**
     * The colour layout the shared frame target's image sits in for the whole pack
     * window: {@code GllessFrameTarget}'s {@code COLOR_RENDER_LAYOUT}, which its
     * acquire/release barriers move the image to and keep it in while the pack
     * recording runs. The two seats that render into that target - the final stage
     * and the final poison - must declare this layout, because dynamic rendering
     * performs no implicit layout transition
     * (VUID-VkRenderingAttachmentInfo-imageLayout-09592).
     */
    private static final int FRAME_TARGET_COLOR_LAYOUT = VK_IMAGE_LAYOUT_GENERAL;

    private void beginRendering(VkCommandBuffer cmd, MemoryStack stack,
                                  ActiveRenderTargets targets, float[][] clearColors) {
        beginRendering(cmd, stack, targets, clearColors, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
    }

    /**
     * The layout-explicit form of the tracked begin helper. Pack-owned attachments
     * are transitioned to {@code VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL} before
     * they are rendered into, so their seats keep the default above; the shared
     * frame target's seats pass {@link #FRAME_TARGET_COLOR_LAYOUT}. Either family's
     * depth image sits in {@code VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL}
     * (the frame target's {@code DEPTH_RENDER_LAYOUT} is that same layout), and no
     * seat attaches stencil.
     */
    private void beginRendering(VkCommandBuffer cmd, MemoryStack stack,
                                  ActiveRenderTargets targets, float[][] clearColors, int colorLayout) {
        VulkanDynamicRendering.beginRendering(cmd, stack, targets, clearColors, 1.0f, 0,
                colorLayout, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, false);
        renderingDepth++;
    }

    private void endRendering(VkCommandBuffer cmd) {
        try {
            VulkanDynamicRendering.endRendering(cmd);
        } finally {
            renderingDepth--;
        }
    }

    /** Rendering instances currently open; 0 between frames, including after a failed one. */
    public int openRenderingDepth() {
        return renderingDepth;
    }

    // ------------------------------------------------------------------ frame entry

    /**
     * Records one full pack frame into {@code cmd}. The command buffer must be in recording
     * state and outside any rendering scope; submission and presentation stay with the caller.
     *
     * @return true when the frame was recorded through its pass list; false when nothing
     *         was recorded (no extent known yet). Whether the recording's final stage
     *         completed is reported separately by {@link #lastFrameFinalCompleted()} -
     *         the two facts are the promotion conditions of the Q-B ruling, and a frame
     *         that recorded without its final must not be promoted.
     */
    public boolean executeFrame(VkCommandBuffer cmd, FrameContext ctx, PackFrameEnvironment env,
                                long seatFrameId, int seatFrameSlot) {
        lastFinalCompleted = false;
        currentFrameId = ctx.frameId();
        ActiveRenderTargets swapchain = env.swapchainTargets();
        if (swapchain != null) {
            attachments.resize(swapchain.width(), swapchain.height());
            customImages.resize(cmd, swapchain.width(), swapchain.height());
            lastViewWidth = swapchain.width();
            lastViewHeight = swapchain.height();
            if (!sized || !ssboArena.allocatedFor(swapchain.width(), swapchain.height())) {
                // Relative SSBO sizes hang off the view extent, so a resize owes the
                // arena the same recreation attachments and custom images get every
                // frame above - allocating only on the first frame would leave every
                // relative buffer at its first-frame size for the session.
                ssboArena.allocate(swapchain.width(), swapchain.height());
                sized = true;
            }
        } else if (!sized) {
            return false; // no extent known yet: nothing can be recorded honestly
        }
        // Custom images flagged clear=true start every frame at zero, not
        // just the resize frame: their storage writes would otherwise
        // accumulate across frames (shadow hunt H2-03).
        customImages.clearFrameImages(cmd);
        attachments.beginFrame();
        // Reuse only the resources whose command-buffer slot the frame owner has waited.
        int slot = seatFrameSlot >= 0 ? java.util.Objects.checkIndex(seatFrameSlot, framesInFlight)
                : Math.floorMod(ctx.frameId(), framesInFlight);
        for (ProgramInfo info : programs.values()) {
            java.util.Arrays.fill(info.writtenBySlotSlice, false);
        }
        // The centre-depth value computation (ledger R-171): fold the sample
        // this slot's previous frame recorded into the frame state, under the
        // same slot discipline readBackTimings relies on - before the supply
        // below reads the state, so the freshest smoothed value reaches both
        // supply paths in this same frame.
        centerDepthSampler.pollSample(slot, pack.frameState());
        if (attachmentReadback != null) {
            // The readback probe's poll (debug instrument): prints the
            // regions this slot captured on its previous use and advances
            // the probe's frame window, under the same slot discipline.
            attachmentReadback.poll(slot);
        }
        // The centre-depth supply (diagnosis T0-5d): the frame state's smoothed
        // value into the executor's 1x1 float texture before any pass binds it.
        // A no-op while the value is unchanged. The transfer is recorded into
        // this frame's own command buffer (ledger R-214): the frame path
        // carries no synchronous submission.
        textures.setCenterDepthSmooth(pack.frameState().centerDepthSmooth);
        textures.recordCenterDepthUpload(cmd, slot);
        if (env.lane2() instanceof PackLane2Windows windows) {
            // The Lane 2 windows draw through this executor for this frame: the
            // per-slot window rings reset here, under the frames-in-flight discipline.
            // The uniform ring's demand is the sealed capture's own count: one
            // main-view draw per captured input, plus one shadow draw per caster
            // (BH10-4).
            int windowDrawDemand = 0;
            for (org.soutalab.facet.core.shader.Lane2CaptureLedger.Input input
                    : windows.session().ledger().inputs()) {
                windowDrawDemand++;
                if (input.castsShadow()) {
                    windowDrawDemand++;
                }
            }
            beginWindowFrame(slot, windowDrawDemand);
            // The pack's shadow content directives ride on the plan's shadow
            // pass; the window consumes casters of a turned-off kind as
            // skipped instead of drawing them. No shadow pass (or a pack
            // without directives) leaves every caster kind on - except the
            // player, whose grammar default is off (shadowPlayer undeclared).
            boolean shadowEntities = true;
            boolean shadowBlockEntities = true;
            float shadowEntityCullDistance = -1.0f;
            boolean shadowPlayer = false;

            for (PackExecutionPlan.OrderedPass ordered : pack.executionPlan().passes()) {
                if (ordered instanceof PackExecutionPlan.OrderedPass.ShadowPass shadowPass) {
                    shadowEntities = shadowPass.renderEntities();
                    shadowBlockEntities = shadowPass.renderBlockEntities();
                    // The entity shadow distance (issue #442): the plan's
                    // multiplier resolved against the frame's base shadow
                    // distance; negative leaves every caster ungated.
                    shadowEntityCullDistance =
                            shadowPass.entityCullDistance(env.shadowDistance());
                    shadowPlayer = shadowPass.renderPlayer();
                }
            }
            // The main-window directives (clouds, particles.ordering) are read
            // from the compiled pack's own directives: clouds=off suppresses
            // the captured vanilla clouds in the tail window, and the particle
            // ordering picks the window particles are consumed in. The sky /
            // weather display policy rides on the plan itself.
            org.soutalab.facet.shader.shaderpack.PackDirectives directives =
                    pack.sourcePack().getProgramSet(pack.dimensionName()).getPackDirectives();
            windows.bind(this, slot, env, shadowEntities, shadowBlockEntities, shadowPlayer,
                    directives.getCloudSetting()
                            == org.soutalab.facet.shader.shaderpack.CloudSetting.OFF,
                    directives.getParticleRenderingSettings().orElse(
                            org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings.MIXED),
                    pack.executionPlan().skyWeatherDirectives());
            windows.bind(this, slot, env, shadowEntities, shadowBlockEntities,
                    shadowEntityCullDistance);
        }
        readBackTimings(slot);
        pipelines.noteFrame(ctx.frameId());

        // P0: pack uniforms for this frame (built-ins + custom), then the weather feed.
        // One write per stage slice: the matrix aliases are stage-relative (diagnosis
        // T0-4b), so the shadow and fullscreen stages bind their own slices, written here
        // before any pass records.
        for (PackStageSlice slice : PackStageSlice.values()) {
            java.lang.foreign.MemorySegment uboSegment = uniforms.stageSegment(slot, slice);
            pack.terrainPrograms().updateFrameUniforms(uboSegment, ctx, slice);
            PackWeatherFeed.writeInto(pack.executionPlan().uniformLayout(), uboSegment,
                    env.weather());
        }

        terrainDriver.prepareMainView(env.mainCamera(), env.mainFrustum(), ctx.frameId());
        // The descriptor snapshot supply (Wave 4 seat A): the pack path never reaches
        // the normal path's prepareFrame/recordPass supply seats, so the snapshot the
        // terrain vertex pull reads is supplied here, for this frame's seat slot,
        // before any terrain pass records.
        terrainDriver.supplyFrameDescriptors(slot);
        boolean hasShadow = pack.terrainPrograms().hasShadowPass();
        if (hasShadow) {
            terrainDriver.prepareShadowView(env.shadowCamera(), env.shadowFrustum(),
                    env.shadowDistance(), ctx.frameId());
            // The pack's shadowDistanceRenderMul (issue #442), resolved against
            // this frame's base shadow distance - the environment's distance is
            // the directives' own distance. A negative result is the undeclared
            // state: the gate installs disabled and nothing is culled by distance.
            // The pack's shadow culling directives ride on the same plan pass:
            // the terrain lane's culling seat consumes the mode when the shadow
            // stage records.
            for (PackExecutionPlan.OrderedPass ordered : pack.executionPlan().passes()) {
                if (ordered instanceof PackExecutionPlan.OrderedPass.ShadowPass shadowPass) {
                    terrainDriver.prepareShadowDistanceGate(
                            shadowPass.terrainCullDistance(env.shadowDistance()));
                    terrainDriver.prepareShadowCulling(shadowPass.culling());
                }
            }
        }

        // The executor census' started half (diagnosis section 7.3): past the
        // extent gate, at the head of the recording whose first command is the
        // query-pool reset below. An execution counted here but never in
        // packFrames began recording and did not complete it.
        PackFrameCorrespondence.noteExecStarted();
        if (timestampPool != 0L) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                vkCmdResetQueryPool(cmd, timestampPool, slot * MAX_STAGE_QUERIES, MAX_STAGE_QUERIES);
            }
            stageQueryCursor = 0;
            stageQueryNames.clear();
        }

        // The setup stage is due on the first recorded frame and on any frame
        // whose extent differs from the extent setup last ran at; on every
        // other frame its passes are skipped outright (not recorded, and not
        // counted in the stage census below).
        boolean setupDue = !setupDispatched
                || lastViewWidth != setupExtentWidth
                || lastViewHeight != setupExtentHeight;
        boolean setupRanThisFrame = false;
        List<String> stagesRan = stagesRanScratch;
        stagesRan.clear();
        int skippedFinalBefore = skippedFinalPasses;
        boolean finalDrawn = false;
        boolean centerDepthSampleRecorded = false;
        boolean attachmentReadbackRecorded = false;
        for (PackExecutionPlan.OrderedPass pass : pack.executionPlan().passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass compute
                    && compute.stage() == PackExecutionPlan.OrderedPass.ComputeStage.SETUP
                    && !setupDue) {
                continue;
            }
            String stage = stageNameOf(pass);
            stagesRan.add(stage);
            int stageStartQuery = writeTimestamp(cmd, slot);
            if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass compute) {
                runComputePass(cmd, compute.name(), compute.barrier(),
                        compute.inputTargets(), compute.outputTargets(),
                        compute.dispatch(),
                        slot, env, compute.stage()
                                == PackExecutionPlan.OrderedPass.ComputeStage.SHADOW
                                ? PackStageSlice.SHADOW : PackStageSlice.FULLSCREEN);
                if (compute.stage() == PackExecutionPlan.OrderedPass.ComputeStage.SETUP) {
                    setupRanThisFrame = true;
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass shadow) {
                runShadowStage(cmd, shadow, slot, env, seatFrameId, seatFrameSlot);
            } else if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass begin) {
                runFullscreenPass(cmd, passKey(begin.name()), begin.program().orElse(null),
                        begin.inputTargets(), begin.outputTargets(), begin.barrier(),
                        slot, env, null, begin.flipTargets(), null, begin.viewport());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass shadowcomp) {
                runFullscreenPass(cmd, passKey(shadowcomp.name()), shadowcomp.program().orElse(null),
                        shadowcomp.inputTargets(), shadowcomp.outputTargets(), shadowcomp.barrier(),
                        slot, env, null, shadowcomp.flipTargets(), null, shadowcomp.viewport());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.PreparePass prepare) {
                runFullscreenPass(cmd, passKey(prepare.name()), prepare.program().orElse(null),
                        prepare.inputTargets(), prepare.outputTargets(), prepare.barrier(),
                        slot, env, null, prepare.flipTargets(), prepare.blendSpec(),
                        prepare.viewport());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.GBufferPass gbuffer) {
                runGBufferStage(cmd, gbuffer, slot, env, seatFrameId, seatFrameSlot);
            } else if (pass instanceof PackExecutionPlan.OrderedPass.DepthCopyPass copy) {
                applyBarrier(cmd, copy.barrier());
                attachments.copyReadToWrite(cmd, copy.sourceTarget(), copy.destinationTarget());
                if (attachmentReadback != null) {
                    // The probe's copy seat: source and destination as the
                    // copy left them, before any later pass touches either.
                    attachmentReadback.captureAfterCopy(cmd, attachments,
                            copy.sourceTarget(), copy.destinationTarget(), slot, ctx.frameId());
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.HandPass hand) {
                if (attachmentReadback != null) {
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.BEFORE_HAND, slot, ctx.frameId());
                }
                runHandStage(cmd, hand, slot, env);
                if (attachmentReadback != null) {
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.AFTER_HAND, slot, ctx.frameId());
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.DeferredPass deferred) {
                runFullscreenPass(cmd, passKey(deferred.name()), deferred.program().orElse(null),
                        deferred.inputTargets(), deferred.outputTargets(), deferred.barrier(),
                        slot, env, null, deferred.flipTargets(), deferred.blendSpec(),
                        deferred.viewport());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.CompositePass composite) {
                if (!centerDepthSampleRecorded) {
                    // The centre-depth sample (ledger R-171): the composite
                    // phase opens here, so depthtex0's content is final for
                    // this frame and equal to what the composite programs are
                    // about to read - sample its centre texel for the series.
                    centerDepthSampler.recordSample(cmd, attachments, slot);
                    centerDepthSampleRecorded = true;
                }
                if (!attachmentReadbackRecorded && attachmentReadback != null) {
                    // The probe's composite-head seat: the configured
                    // targets as the composite programs are about to read
                    // them, at the same point the centre-depth sample pins.
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD, slot, ctx.frameId());
                    attachmentReadbackRecorded = true;
                }
                runFullscreenPass(cmd, passKey(composite.name()), composite.program().orElse(null),
                        composite.inputTargets(), composite.outputTargets(), composite.barrier(),
                        slot, env, null, composite.flipTargets(), composite.blendSpec(),
                        composite.viewport());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.FinalPass finalPass) {
                if (!centerDepthSampleRecorded) {
                    // A plan whose first post-gbuffer stage is the final (no
                    // composite stage): depthtex0 is equally final here.
                    centerDepthSampler.recordSample(cmd, attachments, slot);
                    centerDepthSampleRecorded = true;
                }
                if (!attachmentReadbackRecorded && attachmentReadback != null) {
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD, slot, ctx.frameId());
                    attachmentReadbackRecorded = true;
                }
                if (swapchain == null) {
                    skippedFinalPasses++;
                } else if (runFullscreenPass(cmd, passKey(finalPass.name()),
                        finalPass.program().orElse(null),
                        finalPass.inputTargets(), List.of(), finalPass.barrier(),
                        slot, env, swapchain, List.of(), finalPass.blendSpec(),
                        finalPass.viewport())) {
                    finalDrawn = true;
                } else {
                    // The stage was reached but its program is absent: the final write
                    // did not happen, which the Q-B promotion contract must see as a
                    // skip, not as a completion (Sol ruling: promotion only when the
                    // final was actually drawn).
                    skippedFinalPasses++;
                }
            }
            int stageEndQuery = writeTimestamp(cmd, slot);
            recordStageSpan(stage, stageStartQuery, stageEndQuery);
        }
        if (setupRanThisFrame) {
            // The frame recorded through its setup passes: setup is done at
            // this extent until the extent changes. A frame that threw out of
            // the pass loop never reaches here, so a failed setup stays due.
            setupDispatched = true;
            setupExtentWidth = lastViewWidth;
            setupExtentHeight = lastViewHeight;
        }
        if (!centerDepthSampleRecorded) {
            // A plan with no composite or final stage still owes the series
            // its sample: depthtex0's content is final by now.
            centerDepthSampler.recordSample(cmd, attachments, slot);
        }
        if (!attachmentReadbackRecorded && attachmentReadback != null) {
            // The probe's fallback seat, mirroring the centre-depth one: a
            // plan with no composite or final stage still owes the readout
            // its composite-head capture.
            attachmentReadback.capturePoint(cmd, attachments,
                    PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD, slot, ctx.frameId());
        }
        if (env.lane2() instanceof PackLane2Windows windows) {
            windows.unbind();
        }
        if (finalDrawn) {
            // The final poison (B4 diagnostic control): overwrite the swapchain
            // image with the named colour, in this same command buffer, only on a
            // frame whose final stage actually drew - so the poison reaching the
            // presented image proves the final output reached present, and a frame
            // whose final was skipped can never manufacture that proof.
            PackFinalPoison.Spec poison = PackFinalPoison.current();
            if (poison.enabled()) {
                applyFinalPoison(cmd, swapchain, poison);
            }
        }
        if (timestampPool != 0L) {
            pendingSpansBySlot.put(slot, List.copyOf(stageQueryNames));
        }
        boolean finalSkipped = skippedFinalPasses > skippedFinalBefore;
        PackFrameCorrespondence.notePackFrame(ctx.frameId(), stagesRan, finalSkipped);
        // The explicit form (Sol ruling): the final stage's own pass reports whether
        // its draw was recorded. A plan without a final stage, a missing swapchain
        // target and a missing final program all leave this false.
        lastFinalCompleted = finalDrawn;
        return true;
    }

    /**
     * Records the final poison onto the swapchain image: one rendering scope over
     * the same targets whose colour views are re-declared with a CLEAR load op and
     * the poison colour as the clear value, and no draws - the clear is the whole
     * application, so every texel of the image takes the colour. The depth view,
     * when one exists, is re-declared LOAD: the poison is a colour control and
     * never touches depth. Recorded through the tracked begin/end helpers, like
     * every stage, so the rendering depth returns to 0 even if recording throws.
     */
    private void applyFinalPoison(VkCommandBuffer cmd, ActiveRenderTargets swapchain,
                                  PackFinalPoison.Spec poison) {
        List<ActiveRenderTargets.RenderTargetView> views = new ArrayList<>();
        float[][] clearColors = new float[swapchain.colorAttachments().size()][];
        for (int i = 0; i < swapchain.colorAttachments().size(); i++) {
            ActiveRenderTargets.RenderTargetView view = swapchain.colorAttachments().get(i);
            views.add(new ActiveRenderTargets.RenderTargetView(
                    view.imageViewHandle(), view.format(),
                    ActiveRenderTargets.LoadOp.CLEAR, view.storeOp()));
            clearColors[i] = poison.rgba();
        }
        ActiveRenderTargets.RenderTargetView depth = swapchain.depthAttachment();
        if (depth != null && depth.loadOp() != ActiveRenderTargets.LoadOp.LOAD) {
            depth = new ActiveRenderTargets.RenderTargetView(
                    depth.imageViewHandle(), depth.format(),
                    ActiveRenderTargets.LoadOp.LOAD, depth.storeOp());
        }
        ActiveRenderTargets targets = new ActiveRenderTargets(
                views, depth, swapchain.width(), swapchain.height());
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The poison scope renders into the same shared frame target as the
            // final stage, so it declares the same GENERAL colour layout.
            beginRendering(cmd, stack, targets, clearColors, FRAME_TARGET_COLOR_LAYOUT);
            try {
                // No draws: the CLEAR load op is the whole application.
            } finally {
                endRendering(cmd);
            }
        }
        PackFinalPoison.noteApplied();
    }

    /**
     * Whether the most recent {@link #executeFrame} call completed its final stage:
     * the stage ran (the pack's plan has one and it was reached), it was not skipped
     * for a missing swapchain target, and its program existed so the final draw was
     * actually recorded into the frame target.
     */
    public boolean lastFrameFinalCompleted() {
        return lastFinalCompleted;
    }

    private static String stageNameOf(PackExecutionPlan.OrderedPass pass) {
        if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass compute) {
            return switch (compute.stage()) {
                case SETUP -> "setup";
                case BEGIN -> "begin";
                case SHADOW -> "shadow";
                case PREPARE -> "prepare";
                case DEFERRED -> "deferred";
                case COMPOSITE -> "composite";
                case FINAL -> "final";
            };
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass) {
            return "shadow";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass) {
            return "begin";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass) {
            return "shadowcomp";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.GBufferPass) {
            return "gbuffers";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.DepthCopyPass) {
            return "depthcopy";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.HandPass) {
            return "hand";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.PreparePass
                || pass instanceof PackExecutionPlan.OrderedPass.DeferredPass) {
            return "deferred";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.CompositePass) {
            return "composite";
        }
        return "final";
    }

    // ------------------------------------------------------------------ terrain stages

    private void runShadowStage(VkCommandBuffer cmd, PackExecutionPlan.OrderedPass.ShadowPass pass,
                                  int slot, PackFrameEnvironment env,
                                  long seatFrameId, int seatFrameSlot) {
        applyBarrier(cmd, pass.barrier());
        for (String input : pass.inputTargets()) {
            attachments.transitionReadToSampled(cmd, input);
        }
        // Every attachment the stage's programs bind is transitioned here, ahead
        // of any rendering scope: descriptor resolution itself records no
        // transitions, so a storage-bound target reaches its GENERAL layout
        // here or nowhere (the renderpass-barrier seat).
        for (TerrainPassKind kind : pass.terrainKinds()) {
            transitionProgramInputs(cmd, terrainKey(kind));
            transitionProgramInputs(cmd, terrainGeneralKey(kind));
        }
        for (String output : pass.outputTargets()) {
            attachments.transitionWriteToAttachment(cmd, output);
        }
        ActiveRenderTargets clear = attachments.activeTargets(pass.outputTargets(), true);
        ActiveRenderTargets load = attachments.activeTargets(pass.outputTargets(), false);
        Lane1CommandStream stream = newLane1Stream(cmd, pass.outputTargets(), slot, env,
                seatFrameId, seatFrameSlot, PackStageSlice.SHADOW, clear.width(), clear.height());
        boolean first = true;
        boolean windowDone = false;
        for (TerrainPassKind kind : pass.terrainKinds()) {
            if (kind == TerrainPassKind.SHADOW_TRANSLUCENT && !windowDone) {
                first = runShadowWindowAroundSnapshot(cmd, first, clear, load, slot, env,
                        first ? clearColorsOf(pass.outputTargets()) : null, pass);
                windowDone = true;
            }
            var program = pack.terrainPrograms().programFor(kind);
            if (program.isEmpty()) {
                continue;
            }
            terrainDriver.recordTerrainPass(stream, kind, program.get(), first ? clear : load);
            first = false;
        }
        if (!windowDone) {
            runShadowWindowAroundSnapshot(cmd, first, clear, load, slot, env,
                    first ? clearColorsOf(pass.outputTargets()) : null, pass);
        }
    }

    /**
     * The shadow window in its two phases around the shadowtex1 snapshot
     * (BH10-3): the opaque casters draw, the snapshot copies shadowtex0 into
     * shadowtex1 - the copy the compiler's contract defines as opaque depth -
     * and only then do the translucent casters draw, so their depth cannot
     * reach shadowtex1. The order mirrors the terrain side's, whose snapshot
     * likewise precedes its SHADOW_TRANSLUCENT kind; both window phases keep
     * the seat the single window had, ahead of that kind. Returns the first
     * flag after the window: the opaque phase takes the stage clear when it
     * is the stage's first writer, the translucent phase always loads.
     */
    private boolean runShadowWindowAroundSnapshot(VkCommandBuffer cmd, boolean first,
                                                  ActiveRenderTargets clear,
                                                  ActiveRenderTargets load,
                                                  int slot, PackFrameEnvironment env,
                                                  float[][] clearColors,
                                                  PackExecutionPlan.OrderedPass.ShadowPass pass) {
        runShadowWindow(cmd, first ? clear : load, slot, env,
                first ? clearColors : null, pass, false);
        snapshotShadowDepth(cmd);
        runShadowWindow(cmd, load, slot, env, null, pass, true);
        return false;
    }

    private void snapshotShadowDepth(VkCommandBuffer cmd) {
        if (attachments.has("shadowtex1")) {
            attachments.copyReadToWrite(cmd, "shadowtex0", "shadowtex1");
            attachments.transitionWriteToAttachment(cmd, "shadowtex0");
            attachments.transitionReadToSampled(cmd, "shadowtex1");
        }
    }

    private void runShadowWindow(VkCommandBuffer cmd, ActiveRenderTargets targets,
                                 int slot, PackFrameEnvironment env, float[][] clearColors,
                                 PackExecutionPlan.OrderedPass.ShadowPass pass,
                                 boolean translucentPhase) {
        // The gather is a world walk for the census pair the window reports;
        // it belongs to the opaque phase's call alone - the window reads only
        // the gathered count, and reports it on that call (BH10-3) - and to a
        // shadow pass whose directives keep block entities on.
        List<PackFrameEnvironment.ShadowBlockEntity> entities = shadowGatherScratch;
        entities.clear();
        if (!translucentPhase && pass.renderBlockEntities()) {
            // The gather walks the same culling the terrain seat applies: with
            // the pack's culling off (the frustum.culling switch or the
            // shadow.culling DISTANCE mode) nothing inside the shadow distance
            // is culled, so the walk takes the permissive frustum.
            org.soutalab.facet.core.frame.FrustumPlanes gatherFrustum =
                    pass.culling().cullingActive()
                            ? env.shadowFrustum()
                            : org.soutalab.facet.core.frame.FrustumPlanes.permissive();
            terrainDriver.gatherShadowBlockEntities(gatherFrustum,
                    (x, y, z, typeId) -> entities.add(
                            new PackFrameEnvironment.ShadowBlockEntity(x, y, z, typeId)));
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            beginRendering(cmd, stack, targets, clearColors);
            try {
                env.lane2().drawShadow(cmd,
                        stageTarget("shadow", targets, slot), entities, translucentPhase);
            } finally {
                endRendering(cmd);
            }
        }
    }

    private void runGBufferStage(VkCommandBuffer cmd, PackExecutionPlan.OrderedPass.GBufferPass pass,
                                   int slot, PackFrameEnvironment env,
                                   long seatFrameId, int seatFrameSlot) {
        applyBarrier(cmd, pass.barrier());
        for (String input : pass.inputTargets()) {
            attachments.transitionReadToSampled(cmd, input);
        }
        // Binding-driven transitions for the stage's programs, ahead of any
        // rendering scope (see runShadowStage).
        for (TerrainPassKind kind : pass.terrainKinds()) {
            transitionProgramInputs(cmd, terrainKey(kind));
            transitionProgramInputs(cmd, terrainGeneralKey(kind));
        }
        // Gbuffers ordinarily write the current image. Isolate explicit feedback
        // from a sampler in this scope on the alternate image.
        List<String> alternateOutputs = alternateOutputsOf(
                pass.outputTargets(), pass.inputTargets());
        if (pass.translucent()) {
            // The translucent half composites over the deferred-lit opaque
            // scene, which lives on the read side: a feedback target's write
            // side must start as a snapshot of that scene, not as its stale
            // pre-flip content - otherwise the stage-end flip replaces the
            // lit scene with the stale image plus this half's draws alone
            // (ledger R-200, hunt O-3). The opaque half builds the frame's
            // picture from scratch, so it needs no snapshot.
            for (String output : alternateOutputs) {
                attachments.copyReadToOwnWrite(cmd, output);
            }
        }
        for (String output : pass.outputTargets()) {
            attachments.transitionToAttachment(cmd, output, alternateOutputs.contains(output));
        }
        ActiveRenderTargets clear = attachments.activeTargets(pass.outputTargets(), true, alternateOutputs);
        ActiveRenderTargets load = attachments.activeTargets(pass.outputTargets(), false, alternateOutputs);
        Lane1CommandStream stream = newLane1Stream(cmd, pass.outputTargets(), slot, env,
                seatFrameId, seatFrameSlot, PackStageSlice.GBUFFER, clear.width(), clear.height());
        // The split stage's two halves (T0-7): the opaque half owns the sky window,
        // the stage clear and the entity window; the translucent half owns only its
        // terrain kinds and the translucent tail window, and never clears - it draws
        // over the deferred-lit opaque scene. Seeding entitiesDone for the
        // translucent half keeps the entity window (and its in-loop seat ahead of
        // the translucent kind) on the opaque side, where Iris puts it.
        boolean translucent = pass.translucent();
        boolean first = !translucent;
        boolean entitiesDone = translucent;
        if (!translucent && env.lane2() != PackFrameEnvironment.Lane2Windows.NONE) {
            // The sky window (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29): ahead of
            // every terrain kind on the opaque side, taking the stage's clear - the sky
            // is the frame's first writer, as in the fixed path's order. With the NONE
            // windows (no capture session bound) the seat does not exist and the first
            // terrain kind keeps the clear, exactly as before this window was added.
            runSkyWindow(cmd, clear, slot, env, clearColorsOf(pass.outputTargets()));
            first = false;
        }
        for (TerrainPassKind kind : pass.terrainKinds()) {
            if (!translucent && kind == TerrainPassKind.MAIN_TRANSLUCENT && !entitiesDone) {
                if (first) {
                    clearTargets(cmd, clear, pass.outputTargets());
                    first = false;
                }
                runLane2Window(cmd, load, slot, env, true);
                entitiesDone = true;
            }
            var program = pack.terrainPrograms().programFor(kind);
            if (program.isEmpty()) {
                continue;
            }
            terrainDriver.recordTerrainPass(stream, kind, program.get(), first ? clear : load);
            first = false;
        }
        if (first) {
            clearTargets(cmd, clear, pass.outputTargets());
        }
        if (!entitiesDone) {
            runLane2Window(cmd, load, slot, env, true);
        }
        if (translucent) {
            runLane2Window(cmd, load, slot, env, false);
        }
        alternateOutputs.forEach(attachments::flip);

        // The depth snapshots (depthtex1 and depthtex2, both ahead of the
        // deferred passes - the no-translucent snapshots of the OptiFine depth
        // contract, depthtex2 additionally ahead of the hand pass) are plan
        // records now (DepthCopyPass, T0-7): the executor runs them at their
        // plan positions, not as this stage's tail.
    }

    /**
     * The hand stage (EXE-04): the hand window alone, over the G-buffer stage's
     * attachment scope, seated by the plan after the depthtex2 snapshot (taken at
     * the opaque boundary) and ahead of the composite passes - Iris defines
     * depthtex2 as the depth before the hand is drawn, and the snapshot precedes
     * the translucent half as well, so neither the tail nor the hand may ride
     * ahead of it. The stage never clears: the hand accumulates over the translucent
     * half's result. Feedback isolation mirrors the G-buffer stage's rule but is
     * computed from the hand pass's own input list (the hand program's sampled
     * targets): a target the hand both samples and writes goes to its alternate
     * image and flips afterwards, every other output is written on its read
     * image, where the scene it draws over lives.
     */
    private void runHandStage(VkCommandBuffer cmd, PackExecutionPlan.OrderedPass.HandPass pass,
                              int slot, PackFrameEnvironment env) {
        applyBarrier(cmd, pass.barrier());
        for (String input : pass.inputTargets()) {
            attachments.transitionReadToSampled(cmd, input);
        }
        List<String> alternateOutputs = alternateOutputsOf(
                pass.outputTargets(), pass.inputTargets());
        for (String output : pass.outputTargets()) {
            attachments.transitionToAttachment(cmd, output, alternateOutputs.contains(output));
        }
        ActiveRenderTargets load = attachments.activeTargets(pass.outputTargets(), false, alternateOutputs);
        runHandWindow(cmd, load, slot, env);
        alternateOutputs.forEach(attachments::flip);
    }

    private void runHandWindow(VkCommandBuffer cmd, ActiveRenderTargets targets,
                               int slot, PackFrameEnvironment env) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            beginRendering(cmd, stack, targets, null);
            try {
                env.lane2().drawMainHand(cmd, stageTarget("gbuffers", targets, slot));
            } finally {
                endRendering(cmd);
            }
        }
    }

    private void clearTargets(VkCommandBuffer cmd, ActiveRenderTargets targets, List<String> outputs) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            beginRendering(cmd, stack, targets, clearColorsOf(outputs));
            endRendering(cmd);
        }
    }

    private void runSkyWindow(VkCommandBuffer cmd, ActiveRenderTargets targets,
                              int slot, PackFrameEnvironment env, float[][] clearColors) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            beginRendering(cmd, stack, targets, clearColors);
            try {
                env.lane2().drawMainSky(cmd, stageTarget("gbuffers", targets, slot));
            } finally {
                endRendering(cmd);
            }
        }
    }

    private void runLane2Window(VkCommandBuffer cmd, ActiveRenderTargets targets,
                                int slot, PackFrameEnvironment env, boolean entities) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            beginRendering(cmd, stack, targets, null);
            try {
                NonTerrainPackTarget target = stageTarget("gbuffers", targets, slot);
                if (entities) {
                    env.lane2().drawMainEntities(cmd, target);
                } else {
                    env.lane2().drawMainTranslucentTail(cmd, target);
                }
            } finally {
                endRendering(cmd);
            }
        }
    }

    /**
     * The outputs of one stage that isolate on their alternate image: targets
     * the stage both samples and writes on a ping-pong pair, in output order.
     * The returned list is the executor's scratch, refilled per call; both
     * stage seats consume it within their own recording, never across stages.
     */
    private List<String> alternateOutputsOf(List<String> outputs, List<String> inputs) {
        List<String> alternate = alternateOutputsScratch;
        alternate.clear();
        for (String output : outputs) {
            if (attachments.pingPong(output) && inputs.contains(output)) {
                alternate.add(output);
            }
        }
        return alternate;
    }

    /** The interface-2 target of a stage: stage pipelines + this frame's uniform block. */
    private NonTerrainPackTarget stageTarget(String stageName, ActiveRenderTargets targets, int slot) {
        // The binder copies the handle map into the target it returns, so the
        // executor's scratch map survives no longer than this call (DS PERF P-8).
        Map<String, Long> handles = stageHandlesScratch;
        handles.clear();
        for (String programName : pack.nonTerrainPrograms().programNames()) {
            boolean shadowProgram = programName.startsWith("shadow");
            if ("shadow".equals(stageName) != shadowProgram) {
                continue;
            }
            handles.put(programName, nonTerrainPipeline(programName, targets));
        }
        // The stage's own uniform slice: the shadow window's programs read the shadow
        // matrices through the aliases, the gbuffer windows' the world camera's (T0-4b).
        PackStageSlice slice = "shadow".equals(stageName)
                ? PackStageSlice.SHADOW : PackStageSlice.GBUFFER;
        return pack.nonTerrainPrograms().bindStageTarget(
                stageName, targets, uniforms.stageSegment(slot, slice), handles);
    }

    /**
     * The cache identity of one non-terrain target shape: exactly the fields
     * the string cache key distinguished (extent, colour count, depth format),
     * packed into a long so the per-window lookup builds no string (DS PERF
     * P-8). Extents are masked at 20 bits - far beyond any real target.
     */
    static long shapeKeyOf(int width, int height, int colorCount, int depthFormat) {
        return ((long) (width & 0xFFFFF) << 44) | ((long) (height & 0xFFFFF) << 24)
                | ((long) (colorCount & 0xFF) << 16) | (depthFormat & 0xFFFFL);
    }

    private long nonTerrainPipeline(String programName, ActiveRenderTargets targets) {
        int depthFormat = targets.depthAttachment() != null ? targets.depthAttachment().format() : 0;
        long shapeKey = shapeKeyOf(targets.width(), targets.height(),
                targets.colorAttachments().size(), depthFormat);
        it.unimi.dsi.fastutil.longs.Long2LongMap byShape = nonTerrainPipelines.get(programName);
        if (byShape != null) {
            long existing = byShape.get(shapeKey);
            if (existing != 0L) {
                return existing;
            }
        }
        String cacheKey = programName + "@" + targets.width() + "x" + targets.height()
                + "/" + targets.colorAttachments().size()
                + "/" + depthFormat;
        var spec = pack.nonTerrainPrograms().program(programName).orElseThrow();
        List<Integer> colorFormats = new ArrayList<>();
        for (ActiveRenderTargets.RenderTargetView view : targets.colorAttachments()) {
            colorFormats.add(view.format());
        }
        PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                cacheKey,
                spec.spirv().vertexWords(), spec.spirv().fragmentWords(), spec.spirv().geometryWords(),
                descriptors.pipelineLayout(programName),
                // The blend spec is composed to the scope it will draw into: the spec is
                // sized by the program's declared draw buffers, the scope by the stage's
                // attached colours, and the slots the program does not declare are
                // no-write (GL draw-buffer selection). Before this the two counts met
                // unchecked in the factory - a 1-entry spec against the shadow scope's
                // 2 colours was BSL's IndexOutOfBounds at generation time.
                colorFormats, depthFormat, spec.blendSpec().covering(colorFormats.size()),
                depthFormat != 0, spec.depthWrite(), spec.faceCullEnabled(),
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, spec.depthCompareOp());
        long pipeline = pipelines.graphicsPipeline(request);
        if (byShape == null) {
            byShape = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
            nonTerrainPipelines.put(programName, byShape);
        }
        byShape.put(shapeKey, pipeline);
        return pipeline;
    }

    private Lane1CommandStream newLane1Stream(VkCommandBuffer cmd, List<String> outputs,
                                              int slot, PackFrameEnvironment env,
                                              long seatFrameId, int seatFrameSlot,
                                              PackStageSlice slice,
                                              int targetWidth, int targetHeight) {
        float[][] clearColors = new float[outputs.size()][];
        float clearDepth = 1.0f;
        int colorIndex = 0;
        for (String output : outputs) {
            if (!attachments.has(output)) {
                continue;
            }
            var spec = attachments.spec(output);
            if (PackAttachments.isDepth(spec)) {
                clearDepth = spec.clearColor()[0];
            } else {
                clearColors[colorIndex++] = resolvedClearColor(spec);
            }
        }
        Consumer<TerrainStageProgram> binder =
                program -> bindTerrainProgram(cmd, program, slot, env, slice,
                        targetWidth, targetHeight);
        return new Lane1CommandStream(context, cmd.address(), binder, clearColors, clearDepth, 0,
                seatFrameId, seatFrameSlot);
    }

    private void bindTerrainProgram(VkCommandBuffer cmd, TerrainStageProgram program,
                                    int slot, PackFrameEnvironment env, PackStageSlice slice,
                                    int targetWidth, int targetHeight) {
        // The binder runs inside recordTerrainPass, after beginRendering: the attachment set
        // is the one the driver was handed for this kind, recovered from the program's stage.
        // Method A (diagnosis T0-2): the program's own key selects the variant's pipeline
        // and descriptor set (the two variants' quad-stream bindings name different slab
        // buffers), and the stage's extent is written as the dynamic viewport/scissor -
        // the terrain pipelines declare both dynamic and no other pack-terrain code sets
        // them, which was half of the original disconnect (VUID 07831/07832).
        String key = program.generalStream()
                ? terrainGeneralKey(program.passKind()) : terrainKey(program.passKind());
        List<Integer> colorFormats = new ArrayList<>();
        for (int format : program.targetFormats().colorFormats()) {
            colorFormats.add(format);
        }
        int depthFormat = program.targetFormats().hasDepth()
                ? program.targetFormats().depthFormat() : 0;
        String cacheKey = key + "@" + colorFormats + "/" + depthFormat
                + "/" + program.depthWrite() + "/" + program.faceCullEnabled()
                + "/" + program.depthCompareOp();
        PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                cacheKey,
                program.spirv().vertexWords(), program.spirv().fragmentWords(),
                program.spirv().geometryWords(),
                descriptors.pipelineLayout(key),
                colorFormats, depthFormat, program.blendSpec(),
                depthFormat != 0, program.depthWrite(), program.faceCullEnabled(),
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, program.depthCompareOp());
        long pipeline = pipelines.graphicsPipeline(request);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        // The factory's pipelines declare VK_DYNAMIC_STATE_FRONT_FACE: issue the baked base
        // at the bind, as bindGraphics does for the fullscreen seats. These passes render
        // into owned attachments, so the base stands (no present flip reaches this seat);
        // without the call the face is undefined and the draw is VUID-*-07841.
        vkCmdSetFrontFace(cmd, PackPipelineFactory.FRONT_FACE);
        bindSet(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, key, slot, env, slice);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkViewport.Buffer viewport =
                    org.lwjgl.vulkan.VkViewport.calloc(1, stack);
            viewport.get(0).x(0f).y(0f).width(targetWidth).height(targetHeight)
                    .minDepth(0f).maxDepth(1f);
            vkCmdSetViewport(cmd, 0, viewport);
            org.lwjgl.vulkan.VkRect2D.Buffer scissor =
                    org.lwjgl.vulkan.VkRect2D.calloc(1, stack);
            scissor.get(0).offset().set(0, 0);
            scissor.get(0).extent().set(targetWidth, targetHeight);
            vkCmdSetScissor(cmd, 0, scissor);
        }
    }

    // ------------------------------------------------------------------ fullscreen + compute

    /**
     * Records one fullscreen pass.
     *
     * @return true when the pass' draw was actually recorded; false when the pass has
     *         no program and recorded nothing - the distinction the final stage's
     *         completion signal (and with it the Q-B promotion) is built on
     */
    private boolean runFullscreenPass(VkCommandBuffer cmd, String key,
                                   org.soutalab.facet.core.shader.SpirvModuleBundle program,
                                   List<String> inputs, List<String> outputs,
                                   PackExecutionPlan.BarrierSpec barrier,
                                   int slot, PackFrameEnvironment env,
                                   ActiveRenderTargets swapchain, List<String> flipTargets,
                                   BlendStateSpec blendSpec,
                                   PackExecutionPlan.PassViewport viewport) {
        if (program == null) {
            return false;
        }
        applyBarrier(cmd, barrier);
        // Every attachment this program binds reaches its read layout here,
        // before the rendering scope opens; descriptor resolution inside the
        // scope records no transitions (the renderpass-barrier seat). The
        // plan's input list stays as the graph record; the bindings are the
        // operative truth, including storage-bound inputs the list's sampled
        // reading would have missed.
        transitionProgramInputs(cmd, key);
        ActiveRenderTargets targets;
        if (swapchain != null) {
            targets = swapchain;
        } else {
            // A flipped output renders into the alternate (write) image and is
            // published by the flip after the pass; an unflipped output renders
            // into the image later passes read - writing it to the alternate
            // image would bury it where no reader looks. The flip list itself
            // is decided once, at plan construction (flip parity, canonical in
            // docs/shaderpack-semantics.md); this seat only applies it.
            for (String output : outputs) {
                attachments.transitionToAttachment(cmd, output, flipTargets.contains(output));
            }
            targets = attachments.activeTargets(outputs, true, flipTargets);
        }
        List<Integer> colorFormats = new ArrayList<>();
        for (ActiveRenderTargets.RenderTargetView view : targets.colorAttachments()) {
            colorFormats.add(view.format());
        }
        int depthFormat = targets.depthAttachment() != null ? targets.depthAttachment().format() : 0;
        String cacheKey = key + "@" + colorFormats + "/" + depthFormat;
        PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                cacheKey,
                program.vertexWords(), program.fragmentWords(), null,
                descriptors.pipelineLayout(key),
                // The pass' blend state, composed from its blend.* directives in
                // draw-buffer order (audit EXE-03): the spec is widened to the
                // attached colour count the same way the non-terrain path widens
                // its own, so a scope attaching more colours than the program
                // declares pads with no-write instead of reading past the spec.
                // Before this the request hardwired null - the factory's opaque
                // default - and every fullscreen draw overwrote opaquely.
                // EST-02 (c): the depth comparison is spec-carried; this seat
                // resolves no program value, so it passes DEFAULT.
                colorFormats, depthFormat,
                blendSpec == null ? null : blendSpec.covering(colorFormats.size()),
                false, false, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
        long pipeline = pipelines.graphicsPipeline(request);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (swapchain != null) {
                // The final stage renders into the shared frame target, whose colour
                // image sits in GENERAL for the whole pack window: declare the layout
                // it is in (FRAME_TARGET_COLOR_LAYOUT), not the attachment-optimal
                // layout the pack-owned targets are transitioned to.
                beginRendering(cmd, stack, targets, null, FRAME_TARGET_COLOR_LAYOUT);
            } else {
                beginRendering(cmd, stack, targets, clearColorsOf(outputs));
            }
            try {
                PackPipelineFactory.bindGraphics(cmd, pipeline, targets.width(), targets.height());
                float vpX = 0f;
                float vpY = 0f;
                float vpW = targets.width();
                float vpH = targets.height();
                if (viewport != null && !viewport.isFull()) {
                    // The pass' scale.* directive: the draw covers only the
                    // scaled sub-rectangle of its targets.
                    vpX = viewport.offsetX() * targets.width();
                    vpY = viewport.offsetY() * targets.height();
                    vpW = viewport.scale() * targets.width();
                    vpH = viewport.scale() * targets.height();
                    org.lwjgl.vulkan.VkViewport.Buffer scaled =
                            org.lwjgl.vulkan.VkViewport.calloc(1, stack);
                    scaled.get(0)
                            .x(vpX)
                            .y(vpY)
                            .width(vpW)
                            .height(vpH)
                            .minDepth(0f).maxDepth(1f);
                    vkCmdSetViewport(cmd, 0, scaled);
                }
                if (swapchain != null) {
                    applyFinalPresentFlip(cmd, stack, key, targets, vpX, vpY, vpW, vpH);
                }
                vkCmdBindVertexBuffers(cmd, 0,
                        stack.longs(pipelines.quadBuffer()), stack.longs(0L));
                bindSet(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, key, slot, env,
                        PackStageSlice.FULLSCREEN);
                vkCmdDraw(cmd, 4, 1, 0, 0);
            } finally {
                endRendering(cmd);
            }
        }
        flipTargets.forEach(attachments::flip);
        return true;
    }

    /**
     * The final pass' present form (P21): the pack pipelines declare
     * VK_DYNAMIC_STATE_FRONT_FACE, so the final's front face is issued at every final
     * draw - the factory's baked base, inverted while the swapchain target is the
     * borrowed present image - and the {@code facet_fragCoordY} push constant is always
     * written, {@code (-1, height)} borrowed and {@code (+1, 0)} owned, so a final whose
     * fragment took the flip injection never reads an unwritten push. Borrowed, the
     * viewport is also re-issued flipped (negative height at the converted origin of
     * the pass' effective rectangle); the full-target scissor bindGraphics set is its
     * own flip and stands. No other pass reaches this seat: mid passes render into
     * owned attachments and keep the positive viewport and the factory's base front
     * face (issued at their bind seats), and never write this push.
     */
    private void applyFinalPresentFlip(VkCommandBuffer cmd, MemoryStack stack, String key,
                                       ActiveRenderTargets targets,
                                       float vpX, float vpY, float vpW, float vpH) {
        boolean borrowed = FrameCoordinator.mainTargetBorrowedAny();
        int height = targets.height();
        if (borrowed) {
            org.lwjgl.vulkan.VkViewport.Buffer flipped =
                    org.lwjgl.vulkan.VkViewport.calloc(1, stack);
            flipped.get(0)
                    .x(vpX)
                    .y(PresentFlip.flipViewportY((float) height, vpY))
                    .width(vpW)
                    .height(-vpH)
                    .minDepth(0f).maxDepth(1f);
            vkCmdSetViewport(cmd, 0, flipped);
        }
        vkCmdSetFrontFace(cmd, PresentFlip.frontFace(PackPipelineFactory.FRONT_FACE, borrowed));
        vkCmdPushConstants(cmd, descriptors.pipelineLayout(key), VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                stack.floats(PresentFlip.fragCoordScale(borrowed),
                        PresentFlip.fragCoordBias(borrowed, height)));
    }

    private float[][] clearColorsOf(List<String> outputs) {
        float[][] clearColors = new float[outputs.size()][];
        int colorIndex = 0;
        for (String output : outputs) {
            if (attachments.has(output) && !PackAttachments.isDepth(attachments.spec(output))) {
                clearColors[colorIndex++] = resolvedClearColor(attachments.spec(output));
            }
        }
        return clearColors;
    }

    /**
     * The clear colour a target actually clears with this frame: a fog-cleared
     * target (the Iris default for {@code colortex0} with no pack directive)
     * resolves against the frame state's fog colour; every other target uses
     * its spec colour unchanged.
     */
    private float[] resolvedClearColor(PackExecutionPlan.RenderTargetSpec spec) {
        var fog = pack.frameState().fogColor();
        return spec.resolvedClearColor(fog.x(), fog.y(), fog.z());
    }

    private void runComputePass(VkCommandBuffer cmd, String passName,
                                PackExecutionPlan.BarrierSpec barrier,
                                List<String> inputs, List<String> outputs,
                                PackExecutionPlan.OrderedPass.ComputeDispatch dispatch,
                                int slot, PackFrameEnvironment env,
                                PackStageSlice slice) {
        applyBarrier(cmd, barrier);
        int[] words = pack.computeModules().get(passName);
        if (words == null) {
            skippedComputePasses++;
            return;
        }
        String key = computeKey(passName);
        long pipeline = pipelines.computePipeline(key, words, descriptors.pipelineLayout(key));
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
        // The inputs' layout transitions the graphics passes get from their
        // stage code: a compute pass that samples a target still sitting in an
        // attachment layout is the VUID-00344 seat, so every bound attachment
        // is transitioned here, ahead of the dispatch.
        transitionProgramInputs(cmd, key);
        bindSet(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, key, slot, env, slice);
        for (String output : outputs) {
            attachments.noteStorageWrite(output);
        }

        IndirectPointer pointer = pack.computeIndirectPointers().get(passName);
        if (pointer != null) {
            FilledIndirectPointer filled = ssboArena.fill(pointer, lastViewWidth, lastViewHeight);
            long buffer = ssboArena.bufferHandle(filled.buffer());
            if (buffer != 0L) {
                vkCmdDispatchIndirect(cmd, buffer, filled.offset());
                return;
            }
        }
        // The pack's workGroups directive fixes the group counts outright:
        // the local size and the frame extent play no part in them.
        if (dispatch instanceof PackExecutionPlan.OrderedPass.ComputeDispatch.Absolute absolute) {
            vkCmdDispatch(cmd,
                    Math.max(1, absolute.groupsX()),
                    Math.max(1, absolute.groupsY()),
                    Math.max(1, absolute.groupsZ()));
            return;
        }
        int[] localSize = SpirvReflection.reflect(words).computeLocalSize();
        int localX = localSize != null ? Math.max(localSize[0], 1) : 1;
        int localY = localSize != null ? Math.max(localSize[1], 1) : 1;
        int extentX = lastViewWidth;
        int extentY = lastViewHeight;
        if (!outputs.isEmpty() && attachments.has(outputs.get(0))) {
            extentX = attachments.width(outputs.get(0));
            extentY = attachments.height(outputs.get(0));
        }
        // workGroupsRender covers a fraction of the same extent the cover
        // default uses; with no directive the fraction is the whole extent.
        double scaleX = 1.0;
        double scaleY = 1.0;
        if (dispatch instanceof PackExecutionPlan.OrderedPass.ComputeDispatch.Relative relative) {
            scaleX = relative.scaleX();
            scaleY = relative.scaleY();
        }
        vkCmdDispatch(cmd,
                Math.max(1, (int) Math.ceil(extentX * scaleX / localX)),
                Math.max(1, (int) Math.ceil(extentY * scaleY / localY)),
                1);
    }

    /**
     * Transitions every render target one program binds into the layout its
     * binding kind reads: sampled kinds to shader-read, storage images to
     * GENERAL. Called at pass and stage heads, always outside any rendering
     * scope, because descriptor resolution itself records no transitions -
     * a transition recorded from inside a scope is the renderpass-barrier
     * violation, and one never recorded is the VUID-00344 family. Custom
     * images live in GENERAL permanently and need no transition.
     */
    private void transitionProgramInputs(VkCommandBuffer cmd, String programKey) {
        ProgramInfo info = programs.get(programKey);
        if (info == null) {
            return;
        }
        for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
            String name = info.nameByBinding.get(binding.binding());
            if (name == null || !attachments.has(name)) {
                continue;
            }
            switch (binding.kind()) {
                case STORAGE_IMAGE -> attachments.transitionReadToGeneral(cmd, name);
                case SAMPLED_IMAGE, COMBINED_IMAGE_SAMPLER ->
                        attachments.transitionReadToSampled(cmd, name);
                default -> {
                }
            }
        }
    }

    private void applyBarrier(VkCommandBuffer cmd, PackExecutionPlan.BarrierSpec barrier) {
        if (barrier == null || barrier.equals(PackExecutionPlan.BarrierSpec.NONE)) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VulkanDynamicRendering.pipelineBarrier2Memory(cmd, stack, barrier);
        }
    }

    // ------------------------------------------------------------------ descriptors

    private void bindSet(VkCommandBuffer cmd, int bindPoint, String programKey,
                         int slot, PackFrameEnvironment env, PackStageSlice slice) {
        long set = descriptors.set(programKey, slot);
        // The once-per-(program, slot, slice) write guard (DS PERF P-8): a flag
        // on the program's registration instead of a string key built per call.
        // An unregistered key resolves to no writes, exactly as before, so it
        // simply takes the write path every time and writes nothing.
        ProgramInfo info = programs.get(programKey);
        boolean firstWrite = true;
        if (info != null && slot >= 0 && slot < framesInFlight) {
            int flag = slot * SLICE_COUNT + slice.ordinal();
            firstWrite = !info.writtenBySlotSlice[flag];
            info.writtenBySlotSlice[flag] = true;
        }
        if (firstWrite) {
            descriptors.writeSet(set, resolveWrites(programKey, slot, env, null, slice));
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdBindDescriptorSets(cmd, bindPoint, descriptors.pipelineLayout(programKey),
                    0, stack.longs(set), null);
        }
    }

    /**
     * Resolves every descriptor of one program against this frame's state: the pack uniform
     * block, the plan's targets by name, pack custom textures, environment textures (atlas,
     * lightmap), and the SSBO arena for storage buffers - by the binding number the shader
     * itself declared, which is the pack's buffer-object index.
     *
     * <p>The returned list is the executor's scratch (DS PERF P-8): both call
     * seats ({@code bindSet} and {@code windowDrawSet}) hand it straight to
     * {@code writeSet}, which applies it synchronously before any other
     * resolution can refill it, so the scratch never escapes its seat.
     */
    private List<PackDescriptorManager.Write> resolveWrites(
            String programKey, int slot, PackFrameEnvironment env,
            WindowDrawOverrides overrides, PackStageSlice slice) {
        ProgramInfo info = programs.get(programKey);
        ArrayList<PackDescriptorManager.Write> writes = writesScratch;
        writes.clear();
        if (info == null) {
            return writes;
        }
        writes.ensureCapacity(info.layoutBindings.size());
        org.soutalab.facet.core.shader.TerrainFetchBuffers fetchBuffers = null;
        boolean fetchBuffersResolved = false;
        for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
            String name = info.nameByBinding.get(binding.binding());
            if (binding.kind() == DescriptorBindingPlan.Kind.STORAGE_BUFFER
                    && org.soutalab.facet.shader.transform.FacetTerrainFetch.isFetchBinding(name)) {
                // Method A (diagnosis T0-2): a terrain fetch binding is written from the
                // terrain lane's own buffers for this frame slot, never from the pack's
                // SSBO arena - the arena holds the pack's declared buffer objects, and
                // writing one of those here would point the vertex pull at unrelated
                // bytes without any signal. When the driver cannot supply the buffers
                // the binding is left unwritten instead (a visible validation fault at
                // the draw, not a silent wrong read).
                if (!fetchBuffersResolved) {
                    fetchBuffers = terrainDriver.terrainFetchBuffers(slot);
                    fetchBuffersResolved = true;
                }
                if (fetchBuffers != null) {
                    org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange range =
                            fetchRange(fetchBuffers, name, programKey.endsWith(":general"));
                    writes.add(PackDescriptorManager.Write.storageBuffer(
                            binding.binding(), range.buffer(), 0L, range.range()));
                }
                continue;
            }
            switch (binding.kind()) {
                case UNIFORM_BUFFER -> writes.add(overrides != null
                        ? PackDescriptorManager.Write.uniformBuffer(
                                binding.binding(), overrides.uboBuffer(),
                                overrides.uboOffset(), uniforms.blockSizeBytes())
                        : PackDescriptorManager.Write.uniformBuffer(
                                binding.binding(), uniforms.bufferHandle(),
                                uniforms.stageOffset(slot, slice), uniforms.blockSizeBytes()));
                case STORAGE_BUFFER -> {
                    // The arena is indexed by the pack's buffer-object index, and
                    // that index is the binding number the shader declared for the
                    // block (layout(binding = N)) - the compiled module carries it
                    // as this descriptor's binding. Resolve by the declared number,
                    // never by the order storage bindings appear in this program:
                    // two programs declaring the same buffers in different orders
                    // must still read and write the same arena slots.
                    long buffer = ssboArena.bufferHandle(binding.binding());
                    if (buffer == 0L) {
                        // Every declared storage binding is written: an arena
                        // with no buffer for the index (or no arena at all)
                        // falls back to the executor's dummy, never to an
                        // unwritten descriptor.
                        buffer = dummyStorageBuffer();
                    }
                    writes.add(PackDescriptorManager.Write.storageBuffer(
                            binding.binding(), buffer, 0L, VK_WHOLE_SIZE));
                }
                case SAMPLER -> writes.add(PackDescriptorManager.Write.samplerOnly(
                        binding.binding(),
                        textures.sampler(new org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData(true, true), false,
                                samplerMipChain(name, info.textureStage))));
                case COMBINED_IMAGE_SAMPLER, SAMPLED_IMAGE, STORAGE_IMAGE ->
                        writes.add(imageWrite(binding, name,
                                info.shadowByBinding.getOrDefault(binding.binding(), false),
                                env, overrides,
                                info.imageTypeByBinding.get(binding.binding()), info.textureStage));
            }
        }
        return writes;
    }

    /** The fetch buffer range one fetch binding name reads, per stream variant. */
    private static org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange fetchRange(
            org.soutalab.facet.core.shader.TerrainFetchBuffers buffers,
            String name, boolean generalStream) {
        if (org.soutalab.facet.shader.transform.FacetTerrainFetch.DESCS_NAME.equals(name)) {
            return buffers.descs();
        }
        if (org.soutalab.facet.shader.transform.FacetTerrainFetch.QUADS_NAME.equals(name)) {
            return generalStream ? buffers.generalQuads() : buffers.axisQuads();
        }
        if (org.soutalab.facet.shader.transform.FacetTerrainFetch.AUX_NAME.equals(name)) {
            return buffers.auxColumn();
        }
        return buffers.textureRects();
    }

    /**
     * Whether the supply answering {@code name} carries a mip chain - the
     * input of the sampler LOD pin (issue #429 section 8-4) at the seats that
     * resolve a sampler without resolving its image in the same write (the
     * standalone SAMPLER bindings). A render target answers with its own
     * chain state; a custom image and a custom texture are single-level by
     * construction, so their samplers pin to level 0. A name none of these
     * answer keeps the full reach: the environment's supplies carry their own
     * sampler semantics, and what a separate sampler is paired with inside
     * the shader is not visible at this seat.
     */
    private boolean samplerMipChain(String name,
            org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage) {
        if (name == null) {
            return true;
        }
        if (attachments.has(name)) {
            return attachments.hasMipChain(name);
        }
        if (customImages.has(name)) {
            return false;
        }
        return textures.customForStage(textureStage, name) == null;
    }

    /**
     * Resolves one image binding to a descriptor write OF THE BINDING'S OWN
     * KIND. The resolution is kind-first: a STORAGE_IMAGE binding is answered
     * by a storage image (a render target, a custom image, or the storage
     * placeholder), a SAMPLED_IMAGE binding by a sampled image, and only a
     * COMBINED_IMAGE_SAMPLER binding by a combined write. The previous shape
     * fell through to a combined write for every kind, which wrote a
     * COMBINED_IMAGE_SAMPLER descriptor into STORAGE_IMAGE and SAMPLED_IMAGE
     * layouts - VUID-VkWriteDescriptorSet-descriptorType-00337 - whenever a
     * name resolved to a custom texture, an environment texture, or nothing.
     * No layout transition is recorded here: the passes and stages transition
     * every bound target ahead of their scopes (see transitionProgramInputs).
     * <p>
     * Within the sampled and combined kinds, a pack-declared custom texture
     * under the binding's name resolves before the render target of the same
     * name (hunt H3-05 evidence 3 / O-7): the declaration is the pack's
     * explicit override of that slot for the declaring stage. A storage
     * binding is never answered by a custom texture - a store must land in
     * the target or a custom image, never in a read-only upload.
     */
    private PackDescriptorManager.Write imageWrite(
            PackDescriptorManager.LayoutBinding binding, String name, boolean shadowSampler,
            PackFrameEnvironment env, WindowDrawOverrides overrides, String declaredType,
            org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage) {
        DescriptorBindingPlan.Kind kind = binding.kind();
        if (kind == DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
            if (name != null && attachments.has(name)) {
                return PackDescriptorManager.Write.storageImage(binding.binding(),
                        attachments.readView(name));
            }
            if (name != null && customImages.has(name)) {
                return PackDescriptorManager.Write.storageImage(binding.binding(),
                        customImages.view(name));
            }
            noteImageFallback(name, true);
            return PackDescriptorManager.Write.storageImage(binding.binding(),
                    textures.storagePlaceholder(declaredType).imageView());
        }
        if (kind == DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
            if (overrides != null && overrides.texture() != null && name != null
                    && PackFrameEnvironment.isAtlasTextureName(name)) {
                return PackDescriptorManager.Write.sampledImage(binding.binding(),
                        overrides.texture().imageView());
            }
            if ("iris_centerDepthSmooth".equals(name)) {
                return PackDescriptorManager.Write.sampledImage(binding.binding(),
                        textures.centerDepthSmooth().imageView());
            }
            if (name != null) {
                // A pack-declared custom texture under this name wins over the
                // render target of the same name (hunt H3-05 evidence 3 / O-7):
                // BSL declares texture.composite.colortex7 = tex/dirt.png, and
                // resolving the attachment first bound the target instead. The
                // stage's own declaration is consulted first, then stage-less
                // ones; other stages' declarations are invisible here.
                PackTextures.TextureImage custom = textures.customForStage(textureStage, name);
                if (custom != null) {
                    return PackDescriptorManager.Write.sampledImage(binding.binding(),
                            custom.imageView());
                }
                // A name declared as the vanilla lightmap marker answers with
                // the frame environment's lightmap.
                if (textures.isLightmapMarker(name)) {
                    var lightmap = env.texture("lightmap");
                    if (lightmap.isPresent()) {
                        return PackDescriptorManager.Write.sampledImage(binding.binding(),
                                lightmap.get().imageView());
                    }
                }
            }
            if (name != null && attachments.has(name)) {
                return PackDescriptorManager.Write.sampledImage(binding.binding(),
                        attachments.readView(name));
            }
            if (name != null && customImages.has(name)) {
                return PackDescriptorManager.Write.sampledImageGeneral(binding.binding(),
                        customImages.view(name));
            }
            if (name != null) {
                var resolved = env.texture(name);
                if (resolved.isPresent()) {
                    return PackDescriptorManager.Write.sampledImage(binding.binding(),
                            resolved.get().imageView());
                }
                // The atlas's PBR companions: no PBR mirror exists in the
                // backend, so the executor's constant defaults answer them
                // (a real supply through the environment above wins). They
                // are supplies, not falls - they never reach the census.
                if (PackFrameEnvironment.isNormalsTextureName(name)) {
                    return PackDescriptorManager.Write.sampledImage(binding.binding(),
                            textures.flatNormals().imageView());
                }
                if (PackFrameEnvironment.isSpecularTextureName(name)) {
                    return PackDescriptorManager.Write.sampledImage(binding.binding(),
                            textures.zeroSpecular().imageView());
                }
            }
            noteImageFallback(name, false);
            // The fallback carries the binding's declared shape: a float 2D
            // view under an integer or 3D declaration is a dispatch-time
            // VUID (shadow hunt C4-07).
            return PackDescriptorManager.Write.sampledImage(binding.binding(),
                    textures.fallback(declaredType).imageView());
        }
        // A window draw's own texture: the diffuse binding of a non-terrain program
        // samples the draw's captured texture, not the frame's resolution of the name.
        // The diffuse is whichever atlas spelling the program kept (diagnosis T0-5b).
        if (overrides != null && overrides.texture() != null && name != null
                && PackFrameEnvironment.isAtlasTextureName(name)) {
            return PackDescriptorManager.Write.combinedImage(binding.binding(),
                    overrides.texture().imageView(), overrides.texture().sampler());
        }
        // The injected centre-depth sampler (diagnosis T0-5d): fed from the frame
        // state's value at the head of executeFrame, never a render target.
        if ("iris_centerDepthSmooth".equals(name)) {
            PackTextures.TextureImage centerDepth = textures.centerDepthSmooth();
            return PackDescriptorManager.Write.combinedImage(binding.binding(),
                    centerDepth.imageView(), centerDepth.sampler());
        }
        if (name != null) {
            // The same custom-texture priority as the sampled branch (hunt
            // H3-05 evidence 3 / O-7): a declared custom texture under a
            // render target's name wins for this program's stage.
            PackTextures.TextureImage custom = textures.customForStage(textureStage, name);
            if (custom != null) {
                return PackDescriptorManager.Write.combinedImage(binding.binding(),
                        custom.imageView(), custom.sampler());
            }
            if (textures.isLightmapMarker(name)) {
                var lightmap = env.texture("lightmap");
                if (lightmap.isPresent()) {
                    return PackDescriptorManager.Write.combinedImage(binding.binding(),
                            lightmap.get().imageView(), lightmap.get().sampler());
                }
            }
        }
        if (name != null && attachments.has(name)) {
            // The comparison sampler follows the GLSL declaration type the compiler
            // recorded (sampler*Shadow), never the name prefix: shadowcolor* are
            // colour images and a prefix test bound them compare samplers, while
            // plain sampler2D declarations of shadowtex* got them too (diagnosis
            // T0-5f). Render targets clamp: REPEAT wrapped blur/bloom/SSR/shadow
            // sampling across the screen and shadow-map edges. The filter follows
            // the plan: a target the pack declared nearest-filtered (the shadow
            // buffers' *Nearest directives, baked into the spec at compile time)
            // samples without blur. An integer-format target takes NEAREST
            // regardless of the plan: LINEAR filtering of an integer image is
            // invalid (shadow hunt C4-07).
            boolean nearest = pack.executionPlan().targetNamed(name)
                    .map(org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec::nearestFilter)
                    .orElse(false);
            // The shadow depth targets' hardware filtering form (the pack's
            // shadowHardwareFiltering directive, resolved into the spec at
            // compile time): a comparison sampler for a target whose pack
            // disabled hardware filtering takes a single nearest comparison
            // instead of the hardware-filtered (linear) form, so a pack doing
            // its own manual PCF is not filtered twice. The *Nearest word
            // above already forces the same form and keeps precedence; a
            // plain (non-shadow) read of the depth target is not a comparison
            // and keeps the plan's filtering.
            if (shadowSampler && !nearest && pack.executionPlan().targetNamed(name)
                    .map(spec -> spec.kind()
                                    == org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec.Kind.SHADOW_MAP
                            && !spec.hardwareFiltering())
                    .orElse(false)) {
                nearest = true;
            }
            long sampler = textures.sampler(
                    new org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData(
                            !nearest && !PackCustomImages.isIntegerFormat(attachments.formatOf(name)),
                            true),
                    shadowSampler, attachments.hasMipChain(name));
            return PackDescriptorManager.Write.combinedImage(binding.binding(),
                    attachments.readView(name), sampler);
        }
        if (name != null && customImages.has(name)) {
            long sampler = textures.sampler(
                    new org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData(
                            !PackCustomImages.isIntegerFormat(customImages.formatOf(name)), true),
                    shadowSampler, false);
            return PackDescriptorManager.Write.combinedImageGeneral(binding.binding(),
                    customImages.view(name), sampler);
        }
        if (name != null) {
            var resolved = env.texture(name);
            if (resolved.isPresent()) {
                return PackDescriptorManager.Write.combinedImage(binding.binding(),
                        resolved.get().imageView(), resolved.get().sampler());
            }
            // The atlas's PBR companions, as in the sampled branch: the
            // executor's constant defaults answer them after the
            // environment, so they never count as falls.
            if (PackFrameEnvironment.isNormalsTextureName(name)) {
                PackTextures.TextureImage normals = textures.flatNormals();
                return PackDescriptorManager.Write.combinedImage(binding.binding(),
                        normals.imageView(), normals.sampler());
            }
            if (PackFrameEnvironment.isSpecularTextureName(name)) {
                PackTextures.TextureImage specular = textures.zeroSpecular();
                return PackDescriptorManager.Write.combinedImage(binding.binding(),
                        specular.imageView(), specular.sampler());
            }
        }
        noteImageFallback(name, false);
        PackTextures.TextureImage fallback = textures.fallback(declaredType);
        // A shadow-declared binding that still reaches the fallback keeps a
        // comparison sampler: the shader's sampling form requires one at the draw.
        long fallbackSampler = shadowSampler
                ? textures.sampler(new org.soutalab.facet.shader.shaderpack.texture.TextureFilteringData(false, true), true, false)
                : fallback.sampler();
        return PackDescriptorManager.Write.combinedImage(binding.binding(),
                fallback.imageView(), fallbackSampler);
    }

    /**
     * Classifies and records one terminal fall of image resolution into the
     * {@link PackTextures} fallback census. An environment-owned spelling
     * (atlas, lightmap) the environment answered empty is a null supply - the
     * live hypothesis for the terrain gtexture reading flat - while a recorded
     * name nothing answers is unresolved, and a binding with no recorded name
     * is neither. A storage binding never consults the environment, so its
     * falls are never a null supply.
     */
    private void noteImageFallback(String name, boolean storageBinding) {
        PackTextures.FallbackReason reason;
        if (name == null) {
            reason = PackTextures.FallbackReason.OTHER;
        } else if (!storageBinding && (PackFrameEnvironment.isAtlasTextureName(name)
                || PackFrameEnvironment.isLightmapTextureName(name)
                || textures.isLightmapMarker(name))) {
            reason = PackTextures.FallbackReason.NULL_SUPPLY;
        } else {
            reason = PackTextures.FallbackReason.NAME_UNRESOLVED;
        }
        PackTextures.noteFallback(reason, currentFrameId);
    }

    /** The executor's dummy storage buffer: the always-written SSBO fallback. */
    private long dummyStorageBuffer() {
        if (dummyStorageBuffer == null) {
            dummyStorageBuffer = new PackGpuBuffer(context.physicalDevice(), context.device(),
                    256L, PackGpuBuffer.USAGE_STORAGE);
            // Zero-filled at construction, like every other SSBO seat: the
            // dummy's contents are the deterministic zero a pack reads for an
            // undeclared binding, and vkAllocateMemory alone leaves them undefined.
            dummyStorageBuffer.mapped().fill((byte) 0);
        }
        return dummyStorageBuffer.bufferHandle();
    }

    /** The descriptor set of a non-terrain program for a frame slot (Lane 2 integration seat). */
    public long descriptorSetFor(String programName, int slot) {
        return descriptors.set(programName, slot);
    }

    /** The pipeline layout of a program (Lane 2 integration seat). */
    public long pipelineLayoutFor(String programName) {
        return descriptors.pipelineLayout(programName);
    }

    // ------------------------------------------------------------------ Lane 2 windows

    // The per-draw machinery of the Lane2Windows wiring (Sol ruling, prerequisite):
    // a window draw's values - its captured model view patched into a uniform slice,
    // its own texture, its repacked vertices - are per draw, so they are bundled here
    // with a managed lifetime instead of riding the passes' one-write program@slot
    // sets: descriptor sets come from the descriptor manager's per-slot window pool
    // (reset when the slot records again), uniform slices from a per-slot ring of
    // frame-block copies, and vertex bytes from a per-slot staging chain. Every
    // window capacity is sized to the frame's own demand - the pool and the
    // uniform ring to its counted draws (BH10-4), the staging chain by appending
    // buffers to its bytes - so no fixed budget remains that a dense frame can
    // exhaust (R-213): a draw is skipped only under a named, counted reason in
    // the capture ledger, never dropped for size, and never drawn with a live
    // allocation's values.

    /**
     * Window draws per frame slot the uniform ring holds slices for, as a
     * floor: the ring grows to the frame's own demand (see
     * {@link #beginWindowFrame}), so this is the capacity of a quiet frame,
     * not a budget the windows share (BH10-4).
     */
    private static final int WINDOW_UBO_DRAWS = 1024;
    /** Vertex staging bytes per frame slot. */
    private static final long WINDOW_STAGING_BYTES = 16L * 1024L * 1024L;

    private WindowStaging[] windowStaging;
    private PackGpuBuffer windowUboRing;
    private long windowUboStride;
    private int windowUboCursor;
    private int windowUboCapacity = WINDOW_UBO_DRAWS;
    private long windowFrameSerial;
    private final List<RetiredWindowUboRing> retiredWindowUboRings = new ArrayList<>();

    /** A uniform ring replaced by a larger one, with the frame serial at its retirement. */
    private record RetiredWindowUboRing(PackGpuBuffer ring, long retiredAtSerial) {
    }
    private final Map<String, List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute>>
            windowAttributeCache = new HashMap<>();
    private Map<String, Integer> windowUniformOffsets;

    /** One window draw's uniform slice: buffer, offset, and the mapped segment to patch. */
    record WindowUbo(long buffer, long offset, java.lang.foreign.MemorySegment segment) {
    }

    /** One window draw's staged vertices: buffer and offset for the vertex bind. */
    record WindowVertices(long buffer, long offset) {
    }

    /**
     * The baked pipeline state of one window draw: the composition facts
     * {@link #nonTerrainPipeline} built the draw's pipeline from, carried
     * as values so an observer can print what the pipeline was baked with
     * beside what the draw submitted (the step-2 hand window dump).
     */
    record WindowBakedState(boolean depthTest, boolean depthWrite, boolean cullBack,
                            int topology,
                            org.soutalab.facet.core.shader.DepthCompareOp depthCompareOp,
                            int depthFormat) {
    }

    /** One frame slot's vertex staging chain, with its pure placement state. */
    private static final class WindowStaging {
        final List<PackGpuBuffer> buffers = new ArrayList<>();
        final List<Long> sizes = new ArrayList<>();
        int current;
        long cursor;
    }

    /** Where one draw's vertex bytes land in a slot's staging chain. */
    record StagingPlacement(int bufferIndex, long offset, long appendSize,
                            int nextCurrent, long nextCursor) {
    }

    /**
     * The placement of one draw's vertex bytes in a slot's staging chain: the
     * current buffer's aligned tail when the bytes fit there, the first later
     * buffer that holds them when the tail is full, or a buffer appended for
     * the frame (sized to the draw when the draw alone outgrows the standard
     * buffer). Pure, so the chain's growth is testable without a device;
     * {@code appendSize} is 0 when an existing buffer serves. A draw is never
     * refused for staging size (R-213): the chain grows to the frame's own
     * bytes the way the uniform ring grows to the frame's counted draws, and
     * a buffer already bound by an earlier draw of the frame is never resized
     * or reused.
     */
    static StagingPlacement placeWindowStaging(List<Long> bufferSizes, int current,
                                               long cursor, long dataLength) {
        if (bufferSizes.isEmpty()) {
            return new StagingPlacement(0, 0L,
                    Math.max(WINDOW_STAGING_BYTES, dataLength), 0, dataLength);
        }
        long aligned = (cursor + 15L) & ~15L;
        if (aligned + dataLength <= bufferSizes.get(current)) {
            return new StagingPlacement(current, aligned, 0L, current, aligned + dataLength);
        }
        for (int candidate = current + 1; candidate < bufferSizes.size(); candidate++) {
            if (dataLength <= bufferSizes.get(candidate)) {
                return new StagingPlacement(candidate, 0L, 0L, candidate, dataLength);
            }
        }
        int appended = bufferSizes.size();
        return new StagingPlacement(appended, 0L,
                Math.max(WINDOW_STAGING_BYTES, dataLength), appended, dataLength);
    }

    /**
     * Resets the window rings of one slot at the head of its frame recording.
     * {@code windowDrawDemand} is this frame's exact window-draw count, read
     * from the sealed capture at the recording head, and the uniform ring is
     * sized to it (BH10-4): as a fixed shared budget of 1024 slices, the ring
     * let the shadow window - which runs first - consume the whole frame's
     * slices, and dense scenes lost their later windows' draws one counted
     * skip at a time, the translucent tail first. Growth retires the old ring
     * instead of destroying it: submissions still in flight hold descriptor
     * sets pointing into it, so a retired ring is destroyed only after more
     * than framesInFlight further frames have begun - by then every slot has
     * been waited and re-recorded, the same discipline the cursor reset here
     * already relies on.
     */
    private void beginWindowFrame(int slot, int windowDrawDemand) {
        descriptors.beginWindowFrame(slot, windowDrawDemand);
        if (windowStaging != null) {
            WindowStaging staging = windowStaging[Math.floorMod(slot, framesInFlight)];
            staging.current = 0;
            staging.cursor = 0L;
        }
        windowUboCursor = 0;
        windowFrameSerial++;
        retiredWindowUboRings.removeIf(retired -> {
            if (windowFrameSerial - retired.retiredAtSerial() > framesInFlight) {
                retired.ring().close();
                return true;
            }
            return false;
        });
        if (windowDrawDemand > windowUboCapacity) {
            if (windowUboRing != null) {
                retiredWindowUboRings.add(
                        new RetiredWindowUboRing(windowUboRing, windowFrameSerial));
                windowUboRing = null;
            }
            int grown = windowUboCapacity;
            while (grown < windowDrawDemand) {
                grown <<= 1;
            }
            windowUboCapacity = grown;
        }
    }

    /**
     * The reflected vertex attributes of a non-terrain program, in pipeline packing
     * order (location order) - the attribute list a captured draw is repacked against.
     * Null when the pack does not define the program.
     */
    List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> windowAttributes(
            String programName) {
        if (windowAttributeCache.containsKey(programName)) {
            return windowAttributeCache.get(programName);
        }
        List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> attributes = null;
        var spec = pack.nonTerrainPrograms().program(programName);
        if (spec.isPresent()) {
            attributes = attributesOf(
                    SpirvReflection.reflect(spec.get().spirv().vertexWords()).inputs());
        }
        windowAttributeCache.put(programName, attributes);
        return attributes;
    }

    /**
     * The repack attribute list of one reflected vertex stage, in location order.
     * The reflected name is empty in production (shaderc's performance optimisation
     * strips {@code OpName}, T0-3), so the location rides along: it is the identity
     * the repack's fixed location contract resolves the attribute's semantic from.
     */
    static List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> attributesOf(
            List<SpirvReflection.InterfaceVariable> reflectedInputs) {
        List<SpirvReflection.InterfaceVariable> inputs = new ArrayList<>(reflectedInputs);
        inputs.sort(java.util.Comparator.comparingInt(SpirvReflection.InterfaceVariable::location));
        List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> attributes =
                new ArrayList<>();
        for (SpirvReflection.InterfaceVariable input : inputs) {
            var scalar = switch (input.scalarKind()) {
                case UNSIGNED_INT -> org.soutalab.facet.core.shader.PackVertexRepack.Scalar.UINT;
                case SIGNED_INT -> org.soutalab.facet.core.shader.PackVertexRepack.Scalar.SINT;
                default -> org.soutalab.facet.core.shader.PackVertexRepack.Scalar.FLOAT;
            };
            attributes.add(new org.soutalab.facet.core.shader.PackVertexRepack.Attribute(
                    input.name(), input.vectorWidth(), scalar, input.location()));
        }
        return List.copyOf(attributes);
    }

    /**
     * The baked pipeline state of one window draw of a program into a
     * target, read from the same spec and target {@link #nonTerrainPipeline}
     * composes the draw's pipeline request from - the depth test follows
     * the target's depth format, the depth write / face culling / depth
     * comparison are the program spec's, and the topology is the window
     * path's triangle list - so the values an observer reads here are the
     * values the pipeline was baked with, not a second derivation. Null
     * when the pack does not define the program.
     */
    WindowBakedState windowBakedState(String programName, ActiveRenderTargets targets) {
        var spec = pack.nonTerrainPrograms().program(programName);
        if (spec.isEmpty()) {
            return null;
        }
        int depthFormat = targets.depthAttachment() != null
                ? targets.depthAttachment().format() : 0;
        return new WindowBakedState(depthFormat != 0, spec.get().depthWrite(),
                spec.get().faceCullEnabled(), VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                spec.get().depthCompareOp(), depthFormat);
    }

    /** The byte offset of one field of the pack uniform block, or -1 when undeclared. */
    int windowUniformFieldOffset(String fieldName) {
        if (windowUniformOffsets == null) {
            windowUniformOffsets = new HashMap<>();
            for (var field : pack.executionPlan().uniformLayout().fields()) {
                windowUniformOffsets.put(field.name(), field.offsetBytes());
            }
        }
        return windowUniformOffsets.getOrDefault(fieldName, -1);
    }

    /**
     * The next per-draw uniform slice of this frame: a copy of the frame's block
     * for the window's own stage slice - the shadow window copies the SHADOW
     * slice, the main windows the GBUFFER slice (hunt L-E S-4: the copy used to
     * come from the gbuffer slice unconditionally, so a shadow draw's
     * stage-relative fields - the lowered {@code gl_ModelViewProjectionMatrix},
     * {@code cameraUp} and friends - carried the world camera's values). The
     * window patches the copy with the draw's matrices before binding. Null when
     * the ring is full for this frame (a counted staging skip).
     */
    WindowUbo nextWindowUbo(int slot, PackStageSlice stageSlice) {
        int blockSize = pack.executionPlan().uniformLayout().blockSizeBytes();
        if (blockSize <= 0) {
            return null;
        }
        if (windowUboRing == null) {
            windowUboStride = (blockSize + 255L) & ~255L;
            windowUboRing = new PackGpuBuffer(context.physicalDevice(), context.device(),
                    windowUboStride * windowUboCapacity * framesInFlight,
                    PackGpuBuffer.USAGE_UNIFORM);
        }
        int index = windowUboCursor++;
        if (index >= windowUboCapacity) {
            return null;
        }
        long offset = (Math.floorMod(slot, framesInFlight) * (long) windowUboCapacity + index)
                * windowUboStride;
        java.lang.foreign.MemorySegment slice = windowUboRing.slice(offset, blockSize);
        java.lang.foreign.MemorySegment.copy(
                uniforms.stageSegment(slot, stageSlice), 0L, slice, 0L, blockSize);
        return new WindowUbo(windowUboRing.bufferHandle(), offset, slice);
    }

    /**
     * Stages one window draw's repacked vertex bytes in the slot's staging
     * chain, appending a buffer when the chain's tail cannot hold them: the
     * chain grows to the frame's own bytes, so staging size never refuses a
     * draw (R-213).
     */
    WindowVertices stageWindowVertices(int slot, byte[] data) {
        int index = Math.floorMod(slot, framesInFlight);
        if (windowStaging == null) {
            windowStaging = new WindowStaging[framesInFlight];
            for (int i = 0; i < framesInFlight; i++) {
                windowStaging[i] = new WindowStaging();
            }
        }
        WindowStaging staging = windowStaging[index];
        StagingPlacement placement = placeWindowStaging(
                staging.sizes, staging.current, staging.cursor, data.length);
        if (placement.appendSize() > 0L) {
            staging.buffers.add(new PackGpuBuffer(context.physicalDevice(), context.device(),
                    placement.appendSize(), PackGpuBuffer.USAGE_VERTEX));
            staging.sizes.add(placement.appendSize());
        }
        staging.current = placement.nextCurrent();
        staging.cursor = placement.nextCursor();
        PackGpuBuffer buffer = staging.buffers.get(placement.bufferIndex());
        java.lang.foreign.MemorySegment.copy(
                java.lang.foreign.MemorySegment.ofArray(data), 0L,
                buffer.mapped(), placement.offset(), data.length);
        return new WindowVertices(buffer.bufferHandle(), placement.offset());
    }

    /**
     * Allocates and writes one window draw's descriptor set: the program's resolved
     * writes, with the uniform binding redirected to the draw's own slice and the
     * diffuse texture binding ({@code texture}) redirected to the draw's captured
     * texture when it has one. 0 when the window pool is exhausted for this frame.
     */
    long windowDrawSet(String programName, int slot, VkCommandBuffer cmd,
                       PackFrameEnvironment env, WindowUbo ubo,
                       PackFrameEnvironment.ResolvedTexture drawTexture) {
        long set = descriptors.allocateWindowSet(programName);
        if (set == 0L) {
            return 0L;
        }
        // Window draws always resolve through the overrides, whose uniform binding
        // redirects to the draw's own UBO slice; the stage slice is unused on that path.
        descriptors.writeSet(set, resolveWrites(programName, slot, env,
                new WindowDrawOverrides(ubo.buffer(), ubo.offset(), drawTexture),
                PackStageSlice.GBUFFER));
        return set;
    }

    /** Per-draw redirections applied over a program's resolved descriptor writes. */
    private record WindowDrawOverrides(long uboBuffer, long uboOffset,
                                       PackFrameEnvironment.ResolvedTexture texture) {
    }

    // ------------------------------------------------------------------ timings

    private void createTimestampPool() {
        if (!GpuPassTimingReport.enabled()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkQueryPoolCreateInfo poolInfo =
                    org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO)
                            .queryType(VK_QUERY_TYPE_TIMESTAMP)
                            .queryCount(MAX_STAGE_QUERIES * framesInFlight);
            java.nio.LongBuffer handle = stack.mallocLong(1);
            if (vkCreateQueryPool(context.device(), poolInfo, null, handle) == VK_SUCCESS) {
                timestampPool = handle.get(0);
            }
            org.lwjgl.vulkan.VkPhysicalDeviceProperties properties =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(context.physicalDevice(), properties);
            timestampPeriodNanos = properties.limits().timestampPeriod();
        }
    }

    private int writeTimestamp(VkCommandBuffer cmd, int slot) {
        if (timestampPool == 0L || stageQueryCursor >= MAX_STAGE_QUERIES - 1) {
            return -1;
        }
        int index = slot * MAX_STAGE_QUERIES + stageQueryCursor++;
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, timestampPool, index);
        return index;
    }

    private void recordStageSpan(String stage, int startQuery, int endQuery) {
        if (startQuery >= 0 && endQuery >= 0) {
            stageQueryNames.add(stage + "\n" + startQuery + "\n" + endQuery);
        }
    }

    private void readBackTimings(int slot) {
        List<String> pendingSpans = pendingSpansBySlot.getOrDefault(slot, List.of());
        if (timestampPool == 0L || pendingSpans.isEmpty()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.LongBuffer results = stack.mallocLong(MAX_STAGE_QUERIES);
            int result = vkGetQueryPoolResults(context.device(), timestampPool,
                    slot * MAX_STAGE_QUERIES, MAX_STAGE_QUERIES,
                    results, 8L, VK_QUERY_RESULT_64_BIT);
            if (result != VK_SUCCESS) {
                return;
            }
            Map<String, Long> sums = new LinkedHashMap<>();
            for (String span : pendingSpans) {
                String[] parts = span.split("\n");
                int start = Integer.parseInt(parts[1]) - slot * MAX_STAGE_QUERIES;
                int end = Integer.parseInt(parts[2]) - slot * MAX_STAGE_QUERIES;
                long delta = (long) ((results.get(end) - results.get(start)) * timestampPeriodNanos);
                if (delta > 0L) {
                    sums.merge(parts[0], delta, Long::sum);
                }
            }
            stageTimingsNanos.putAll(sums);
            pendingSpansBySlot.remove(slot);
        }
    }

    /** Stage timings in nanoseconds, keyed by stage (shadow/gbuffers/deferred/composite/final/begin). */
    public Map<String, Long> stageTimingsNanos() {
        return Map.copyOf(stageTimingsNanos);
    }

    /** Feeds the executor's stage timings into the FACET_PASS_GPU report seat. */
    public void reportTimings(long frameId) {
        GpuPassTimingReport.printIfDue(frameId, Map.of(), stageTimingsNanos,
                0L, 0L, 0L, 0L, 0, 0L, 0L, 0L, "");
    }

    /** Notes the active pack's name for the pipeline creation record (Q9-5). */
    public void notePackIdentity(String packName) {
        pipelines.notePack(packName);
    }

    public int skippedComputePasses() {
        return skippedComputePasses;
    }

    public int skippedFinalPasses() {
        return skippedFinalPasses;
    }

    public String diagnosticsSummary() {
        return "pack executor: programs=" + programs.size()
                + " skippedCompute=" + skippedComputePasses
                + " skippedFinal=" + skippedFinalPasses
                + " openRenderingDepth=" + renderingDepth
                + " stageTimings=" + stageTimingsNanos.keySet()
                + " correspondence=[" + PackFrameCorrespondence.summary() + "]";
    }

    @Override
    public void close() {
        if (timestampPool != 0L) {
            vkDestroyQueryPool(context.device(), timestampPool, null);
            timestampPool = 0L;
        }
        descriptors.close();
        pipelines.close();
        centerDepthSampler.close();
        if (attachmentReadback != null) {
            attachmentReadback.close();
        }
        attachments.close();
        customImages.close();
        uniforms.close();
        ssboArena.close();
        textures.close();
        if (dummyStorageBuffer != null) {
            dummyStorageBuffer.close();
            dummyStorageBuffer = null;
        }
        if (windowStaging != null) {
            for (WindowStaging staging : windowStaging) {
                for (PackGpuBuffer buffer : staging.buffers) {
                    buffer.close();
                }
            }
            windowStaging = null;
        }
        if (windowUboRing != null) {
            windowUboRing.close();
            windowUboRing = null;
        }
        for (RetiredWindowUboRing retired : retiredWindowUboRings) {
            retired.ring().close();
        }
        retiredWindowUboRings.clear();
    }
}
