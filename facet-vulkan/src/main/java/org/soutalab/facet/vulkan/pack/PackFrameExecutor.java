/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.PointerBuffer;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.DrawCounters;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.frame.VulkanCommandStream;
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
import org.soutalab.facet.vulkan.DirectGlFrameBridge;
import org.soutalab.facet.vulkan.FrameCoordinator;
import org.soutalab.facet.vulkan.GpuPassTimingReport;
import org.soutalab.facet.vulkan.PresentFlip;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanDepthFormat;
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
import java.util.function.Function;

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
         * (frame slot, stage slice) of the frame in flight (P1-4: invalidated
         * on attachment resize generation rather than unconditionally every
         * frame, with per-binding diff caching in {@code lastWritesBySlotSlice}).
         */
        boolean[] writtenBySlotSlice;
        long[] writtenResizeGenBySlotSlice;
        PackDescriptorManager.Write[][] lastWritesBySlotSlice;
        /**
         * The U-2 resolution stamp of the writes the snapshot above was
         * resolved from, per (slot, slice): while the live input stamp
         * still equals it, the snapshot is what resolution would produce
         * again, so {@code bindSet} skips the resolution (and the write
         * diff) entirely and only records the bind.
         */
        long[] resolvedStampBySlotSlice;
        /**
         * The pre-bound flip-state variants of this program's seats
         * (final-form Step 7): per (slot, slice) a fixed budget table of
         * {@link CompiledPackGraph.Variant} keyed by the seat's realised
         * phase key (q-0978: every program is admitted, whatever its
         * ping-pong selection size - the H3 phase-count cap that excluded
         * wide programs wholesale is gone). Null only when the compiled
         * graph is off.
         */
        CompiledPackGraph.Variant[][] graphVariantsBySlotSlice;
        /** Pool sets built per seat (the MAX_VARIANTS_PER_SEAT admission count). */
        int[] graphBuiltCountsBySlotSlice;
        /** The structure stamp the seat's live variants were built under (H3). */
        long[] graphStructureBySlotSlice;
        boolean[] graphStructureSetBySlotSlice;
        /**
         * The number of ping-pong targets this program's bindings can name
         * (its k), fixed with the C-11 read mask by
         * {@link #ensurePingPongReadShape}. Read by the registration census
         * (FACET_GRAPH_CENSUS); the graph itself keys variants by the
         * masked parity hash, not by k.
         */
        int pingPongReadTargetCount;
        /**
         * The fallback-census notes the snapshot's resolution recorded, per
         * (slot, slice) (K-13): a U-2 cache hit skips the resolution, so it
         * replays these notes instead - the census counts one fall per bind
         * resolution, exactly as it did before the cache existed, and its
         * readings do not shrink just because the cache is working.
         */
        java.util.List<PackTextures.FallbackReason>[] fallbackNotesBySlotSlice;
        /** Whether any storage binding of this program is a terrain fetch binding. */
        boolean hasFetchBindings;
        /**
         * C-11: the selection of ping-pong targets this program's bindings can name,
         * as bits in {@link PackAttachments.PingPongState} space (low word plus spill
         * words). Built lazily on the first stamp computation, after registration has
         * fixed {@link #nameByBinding}; resolution can only read a target through a
         * named binding, so flips outside this selection cannot change its writes.
         */
        long pingPongReadMaskLow;
        long[] pingPongReadMaskExtra;
        boolean pingPongReadMaskComputed;
        /**
         * The distinct target names this program can read, as a set
         * (prodscan4): {@code programReadsTarget} runs per output per
         * fullscreen pass and used to linear-scan {@code nameByBinding}
         * values with String.equals. Built lazily on first use, after
         * registration has fixed {@link #nameByBinding} (same pattern as
         * the C-11 ping-pong mask above).
         */
        java.util.Set<String> readTargetNames;
        boolean readTargetNamesComputed;
        /** Whether this program's fragment SPIR-V contains OpKill / OpDemote / OpTerminate (B-9). */
        boolean fragmentHasDiscard;
        /** Bitmask of fragment Output locations declared in SPIR-V (-1 = unknown/all). */
        int fragmentOutputMask = -1;
        /** Cached compute shader local workgroup size from load-time SPIR-V reflection (B-6a). */
        int[] computeLocalSize;
        /**
         * Whether this program is a Lane 2 catalog (window) program: the
         * only family whose draws carry per-draw values, so the only one
         * whose binding plan carries the draw record array and whose atlas
         * bindings split into the material set (pack conversion audit P0-4).
         */
        boolean windowProgram;
        /** The binding numbers of this program's material (set 1) bindings. */
        final java.util.Set<Integer> materialBindings = new java.util.HashSet<>();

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
    private volatile org.soutalab.facet.core.lod.PackLodDriver lodDriver;

    public void setLodDriver(org.soutalab.facet.core.lod.PackLodDriver driver) {
        this.lodDriver = driver;
    }
    private final int framesInFlight;

    private final PackUniformBuffer uniforms;
    private final PackAttachments attachments;
    /**
     * Bound method references reused across passes (#1822): a bound
     * {@code attachments::dontCareAttachmentView} / {@code this::windowAttributes}
     * expression allocates a fresh lambda object at every evaluation, so the
     * two hot ones are captured once in the constructor and the same instance
     * is handed to every pass.
     */
    private final DontCareViewLookup dontCareViewLookup;
    private final Function<String, List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute>>
            windowAttributesLookup;
    private final EarlyZWrapCache earlyZWrapCache = new EarlyZWrapCache();
    private final PrewarmPipelineKeyMemo prewarmKeys;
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
    /**
     * Each fullscreen pass program's own mipmapped inputs, by pass key (C-1a):
     * the executor refreshes a target's mip chain only for a reader whose program
     * declared {@code colortexNMipmapEnabled} for it. See
     * {@link PackExecutionPlan.OrderedPass#mipmappedInputs()}.
     */
    private final Map<String, List<String>> mipmappedInputsByProgram = new java.util.HashMap<>();
    /**
     * Per-substage active colour targets within the shared G-buffer attachment union.
     * Colour slots outside the active set are bound with {@code VK_NULL_HANDLE} under
     * Vulkan 1.3 dynamic rendering so the GPU skips all load/clear/store bandwidth for
     * attachments that no program in that substage writes (e.g. Complementary's
     * {@code colortex8} RGBA16F and {@code colortex12} during opaque gbuffers/hand).
     */
    private java.util.Set<String> opaqueGbufferActiveColors;
    private java.util.Set<String> translucentGbufferActiveColors;
    private java.util.Set<String> handActiveColors;
    /**
     * PR-A: {@code clear=true} custom images bound as {@code STORAGE_IMAGE} exclusively
     * by {@code ShadowPass} programs (e.g. Complementary's {@code voxel_img}). On shadow
     * reuse frames their per-frame clear is suppressed so downstream {@code shadowcomp}
     * keeps reading the cached voxel volume from {@code T_0}.
     */
    private final java.util.Set<String> shadowOnlyClearCustomImages;
    /**
     * PR-A: {@code shadowcolor*} targets in {@code ShadowPass.outputTargets()} that are
     * never bound (sampled or storage) by any shader or flipped by {@code shadowcomp}.
     * Rewritten to {@code LoadOp.DONT_CARE} / {@code StoreOp.DONT_CARE} in the shadow stage.
     */
    private final java.util.Set<String> unreadShadowColorTargets;

    /**
     * In-scope depth-only prepass mode for opaque pack terrain ({@code MAIN_SOLID} and
     * {@code MAIN_CUTOUT}). Eliminates solid and cutout overdraw (notably Late-Z foliage /
     * grass / unsorted GPU-cull sections) before running heavy pack {@code gbuffers_terrain}
     * fragment shaders, with zero render-pass split. Programs without {@code discard} use a
     * NULL fragment shader; programs with {@code discard} run the frame bucket's
     * state-folded colour fragment module with {@code colorWriteMask = 0}, so the
     * prepass discards exactly where the EQUAL-tested colour pass does.
     */
    private enum TerrainBindMode { NORMAL, DEPTH_PREPASS, EQUAL_COLOR }
    private boolean mainSolidDepthPrepass;
    private boolean mainCutoutDepthPrepass;
    private TerrainBindMode terrainBindMode = TerrainBindMode.NORMAL;
    /**
     * The colour formats of the rendering scope the terrain binder is currently
     * recording into, as the scope's views carry them (VK_FORMAT_UNDEFINED at a
     * null-view slot). Set at each terrain stage's entry from its scope targets;
     * {@link #bindTerrainProgram} must mirror UNDEFINED into the pipeline's
     * rendering formats at those slots, or the draw is
     * VUID-vkCmdDraw-dynamicRenderingUnusedAttachments-08912 (the
     * dynamicRenderingUnusedAttachments feature is not enabled).
     */
    private it.unimi.dsi.fastutil.ints.IntArrayList terrainScopeColorFormats;
    /** Reused scratch behind {@link #scopeColorFormatsOf} (C-6): refilled at each stage entry. */
    private final it.unimi.dsi.fastutil.ints.IntArrayList scopeColorFormatsScratch =
            new it.unimi.dsi.fastutil.ints.IntArrayList();
    /**
     * Reused clear-colour scratch for lane-1 streams (C-6): the outer array grows
     * to the widest stage's output count once, each slot owns a {@code float[4]},
     * and entries past a stage's colour count are nulled before the stream is
     * handed out, mirroring the fresh-array shape this replaces. The stream's
     * only reader ({@code beginRendering}) consumes the values synchronously
     * during the stage's own recording, and stages record sequentially, so one
     * executor-owned scratch is safe.
     */
    private float[][] lane1ClearColorsScratch = new float[0][];
    /**
     * Stored (non-fog) clear colours per target spec (C-6): a spec's stored
     * colour never changes, and {@code clearColor()} clones on every call, so
     * the first clone is kept and copied into the scratch slots instead.
     */
    private final java.util.IdentityHashMap<PackExecutionPlan.RenderTargetSpec, float[]>
            staticClearColors = new java.util.IdentityHashMap<>();
    /**
     * Bind context for {@link #lane1Binder} (C-6): set by {@link #newLane1Stream}
     * immediately before the stream is handed out; the binder only runs during
     * that stage's synchronous recording, before any later stage overwrites it.
     */
    private VkCommandBuffer lane1BindCmd;
    private int lane1BindSlot;
    private PackFrameEnvironment lane1BindEnv;
    private PackStageSlice lane1BindSlice;
    private int lane1BindTargetWidth;
    private int lane1BindTargetHeight;
    /** Whether front-face / viewport / scissor were already issued for the current Lane 1 stream (prodscan18). */
    private boolean lane1DynamicStateSet;
    /**
     * Executor-owned heap viewport/scissor for the Lane 1 dynamic-state issue
     * (prodwave24 C4). vkCmdSetViewport / vkCmdSetScissor copy the values at
     * record time, so one reusable pair replaces the per-stream MemoryStack
     * push + two callocs; the values are rewritten on every issue.
     */
    private org.lwjgl.vulkan.VkViewport.Buffer lane1ViewportScratch;
    private org.lwjgl.vulkan.VkRect2D.Buffer lane1ScissorScratch;
    /**
     * The single Lane 1 stream this executor hands out (#1822 next31, census
     * rank 17): re-armed by {@link #newLane1Stream} per stage instead of
     * allocated per stage. Safe because a stream is consumed synchronously
     * inside its stage - the same premise the {@code lane1Bind*} context
     * above already relies on - and no driver retains it past the stage.
     */
    private Lane1CommandStream lane1Stream;
    /** The single capture-free binder every lane-1 stream shares (C-6). */
    private final Consumer<TerrainStageProgram> lane1Binder = program ->
            bindTerrainProgram(lane1BindCmd, program, lane1BindSlot, lane1BindEnv,
                    lane1BindSlice, lane1BindTargetWidth, lane1BindTargetHeight);
    /** The program whose descriptors are being resolved right now (the sampler LOD seat). */
    private String resolvingProgramKey;
    /**
     * The fallback notes of the frame-set resolution in flight (K-13):
     * {@link #resolveWrites} arms the capture, {@link #noteImageFallback}
     * appends to it, and {@code bindSet} stores a copy beside the snapshot
     * it came from. Material resolution disarms it - its notes are live on
     * every call and are never replayed.
     */
    private final java.util.List<PackTextures.FallbackReason> fallbackCaptureScratch =
            new java.util.ArrayList<>();
    private boolean capturingFallbacks;
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongMap> nonTerrainPipelines =
            new HashMap<>();
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongMap> terrainPipelines =
            new HashMap<>();
    private final Map<String, it.unimi.dsi.fastutil.longs.Long2LongMap> fullscreenPipelines =
            new HashMap<>();

    // Frame-recording scratch (DS PERF P-8): lists and maps the frame path used
    // to allocate per frame / per stage / per draw, held on the executor and
    // cleared at each use. Every consumer reads its scratch synchronously
    // before the next use (the correspondence note joins the stage names, the
    // stage-target binder copies the handle map, descriptor writes are applied
    // by writeSet on the spot), so no scratch content ever escapes its seat.
    private static final int SLICE_COUNT = PackStageSlice.values().length;
    /**
     * Final-form Step 7 probe ({@code -Dfacet.debug.probes=facet.pack.compiledGraph=true},
     * default on since final-form Step 1): set-0 binds are served by {@link CompiledPackGraph}'s
     * pre-bound flip-state variants and program-input transitions by its
     * precomputed plans. Off, both seats run the legacy per-frame derivation
     * (U-2 stamp cache, per-call transition walk) unchanged.
     */
    private static final boolean COMPILED_PACK_GRAPH =
            true;
    /**
     * H3 (NEON-FINALFORM 問4-H3): the compiled graph no longer keys variants
     * by the U-2 resolution stamp and no longer drops the whole variant
     * table on any image-view retire generation move. Variants are keyed
     * by the seat's realised phase key (the masked ping-pong parity hash),
     * guarded per seat by a structure stamp, and the pool is retired only
     * when a retirement actually names a view or sampler a live variant
     * references (or carries no handle at all). The counters below feed
     * the FACET_GRAPH_VARIANT telemetry line.
     */
    private long graphHits;
    private long graphBuilds;
    private long graphSeatDrops;
    private long graphPoolRetires;
    /** {@link #graphPoolRetires} when the frame being recorded began. */
    private long graphEpochAtFrameHead;
    private long graphRetireChecks;
    private long graphRetireHits;
    /**
     * Seats excluded from the graph at registration by the phase cap (H3).
     * The cap is abolished (q-0978): every program is admitted, so this
     * stays 0; the field remains on the FACET_GRAPH_VARIANT line so
     * existing parsers keep their shape.
     */
    private int graphPhaseOverflowSeats;
    /** Binds whose realised phase found the seat's variant budget spent (q-0978). */
    private long graphBudgetMisses;
    /** The retirement-drain watermark: records at or below it are consumed. */
    private long graphRetireWatermark;
    /**
     * The retirement check's reusable drain target (#1822 next50): the check
     * is the context drain's single production caller, runs once per frame,
     * and reads the drained handles synchronously before anything it calls
     * can drain again, so the target's scratch never aliases across frames.
     */
    private final VulkanContext.RetiredViewsDrain graphRetireDrain =
            new VulkanContext.RetiredViewsDrain();
    /** The frame the retirement check last ran for (it runs once per frame). */
    private long graphRetireCheckedFrame = -1L;
    /**
     * The union of view/sampler handles live variants name - the graph's
     * pack-referenced retire surface. Seat drops leave their handles in
     * (an over-approximation: a drop is always safe); a full table clear
     * empties it.
     */
    // Primitive set: handles are Vulkan view/sampler longs far outside the Long
    // cache, added per built variant and probed per retired handle in the
    // once-per-frame retirement check, so the boxed set allocated a Long per
    // add and per probe. LongOpenHashSet keeps the same add/contains/clear
    // semantics (duplicates collapse, clear empties) with no boxing.
    private final it.unimi.dsi.fastutil.longs.LongOpenHashSet graphLiveHandles =
            new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
    /** The frame-cached global part of the structure stamp (H3). */
    private long frameStructureBase;
    private long frameStructureBaseFrame = -1L;
    /** Precomputed input-transition plans by program key (probe only, built lazily). */
    private final Map<String, List<CompiledPackGraph.TransitionOp>> graphTransitionPlans =
            new HashMap<>();
    // prodwave18b (PRODWAVE17 C5): values() clones the enum array on every call; the
    // per-frame uniform loop iterates this cached copy instead (enum order is fixed).
    private static final PackStageSlice[] SLICES = PackStageSlice.values();
    private final List<String> stagesRanScratch = new ArrayList<>();
    private final List<String> alternateOutputsScratch = new ArrayList<>();
    private final List<PackFrameEnvironment.ShadowBlockEntity> shadowGatherScratch =
            new ArrayList<>();
    /** Fill cursor for the in-flight shadow gather (#1822 next33); see drawShadowWindow. */
    private int shadowGatherFill;
    private final Map<String, Long> stageHandlesScratch = new LinkedHashMap<>();
    private final ArrayList<PackDescriptorManager.Write> writesScratch = new ArrayList<>();
    private final ArrayList<PackDescriptorManager.Write> diffWritesScratch = new ArrayList<>();
    private final ArrayList<PackDescriptorManager.Write> materialWritesScratch =
            new ArrayList<>();
    /** R-353: reusable mutable Write slots for frame-set resolution (zero per-frame allocs). */
    private final ArrayList<PackDescriptorManager.Write> writeSlotPool = new ArrayList<>();
    private final ArrayList<PackDescriptorManager.Write> materialWriteSlotPool = new ArrayList<>();
    private long lastObservedResizeGeneration = -1L;

    private static PackDescriptorManager.Write borrowWriteSlot(
            ArrayList<PackDescriptorManager.Write> pool, int index) {
        while (pool.size() <= index) {
            pool.add(new PackDescriptorManager.Write());
        }
        return pool.get(index);
    }

    // GPU stage timings: one timestamp pool, 2 queries per stage boundary per slot.
    // 128 queries = up to 63 stage spans per frame (BSL/Complementary carry 20-35+ passes).
    static final int MAX_STAGE_QUERIES = 128;
    private static final String COMPOSITE_TIMING_PREFIX = "composite:";
    private static final String DEFERRED_TIMING_PREFIX = "deferred:";
    private static final String GBUFFERS_TIMING_PREFIX = "gbuffers:";
    static final String SKIP_STAGES_PROPERTY = "facet.debug.packSkipStages";
    // #1822 next23: the depth-snapshot destination set and the hand depth-echo
    // output set are frame-invariant constants. Building them with List.of at
    // each call site allocated a fresh immutable list (and its backing array)
    // on every DepthCopyPass / depth-echo frame; both callees
    // (PackAttachments.copyReadToWrites / activeTargets) only read these
    // lists, so one shared immutable instance is semantics-preserving.
    static final List<String> DEPTHTEX1_AND_DEPTHTEX2 = List.of("depthtex1", "depthtex2");
    static final List<String> DEPTHTEX1_ONLY = List.of("depthtex1");
    private long timestampPool;
    private static final boolean FULLSCREEN_CHAIN_CACHE_ENABLED =
            !DebugProps.bool("facet.vulkan.disableFullscreenChainCache");
    private static final int FS_CHAIN_MAX_VARIANTS_PER_SLOT = 8;
    private PackFrameSink activeFrameSink;
    private PackCommandBatch.SpliceTarget activeSpliceTarget;
    private PackDepthSeedSnapshot activeDepthSeedSnapshot;
    private PackTerrainDriver activeTerrainDriverOverride;
    private org.soutalab.facet.shader.uniforms.ShaderFrameState activeFrameState;
    private volatile Thread workerOwnerThread;
    private long[] fsCacheCommandPools;
    private final java.util.Map<Integer, CachedFullscreenChainSlot[]> fsChainCache =
            new java.util.HashMap<>();
    private long fsChainHits;
    private long fsChainMisses;
    private boolean recordingFsChain;
    private boolean fsChainUsedMutableSet;
    // Static-scene Pack Hi-Z reuse: when camera, projection, terrain residency, shadow casters,
    // and depth target identity are unchanged, the shared Hi-Z pyramid built on the previous
    // frame is already exact.
    private boolean lastPackHiZValid;
    private String lastPackHiZTarget;
    private long lastPackHiZImage;
    private int lastPackHiZWidth;
    private int lastPackHiZHeight;
    private int lastPackHiZFormat;
    private long lastPackHiZResizeGen = -1L;
    private long lastPackHiZTerrainGen = -1L;
    private long lastPackHiZGraphEpoch = -1L;
    private long lastPackHiZShadowFingerprint;
    private String lastPackHiZDimension;
    private double lastPackHiZCamX = Double.NaN;
    private double lastPackHiZCamY = Double.NaN;
    private double lastPackHiZCamZ = Double.NaN;
    private final float[] lastPackHiZViewProj = new float[16];
    private long packHiZSkippedFrames;
    private boolean currentFrameHiZStaticEligible;
    private long currentFrameHiZTerrainGen;
    private long currentFrameHiZShadowFingerprint;
    private long currentFrameHiZResizeGen;
    private String currentFrameHiZDimension;
    private double currentFrameHiZCamX;
    private double currentFrameHiZCamY;
    private double currentFrameHiZCamZ;

    static final class CachedFullscreenChain {
        final VkCommandBuffer cmd;
        PackAttachments.StateSnapshot entryState;
        PackAttachments.StateSnapshot postState;
        long combinedStructureStamp;
        long graphEpoch;
        int stateBucketOrdinal;
        long swapchainColorView;
        int swapchainWidth;
        int swapchainHeight;
        int swapchainColorFormat;
        int swapchainLoadOp;
        int swapchainStoreOp;
        boolean mainTargetBorrowed;
        int nearPlaneBits;
        int farPlaneBits;
        int fogRBits;
        int fogGBits;
        int fogBBits;
        boolean seenDeferred;
        boolean finalDrawn;
        int skippedFinalCount;
        boolean valid;

        CachedFullscreenChain(VkCommandBuffer cmd) {
            this.cmd = cmd;
        }
    }

    private static final class CachedFullscreenChainSlot {
        final CachedFullscreenChain[] variants = new CachedFullscreenChain[FS_CHAIN_MAX_VARIANTS_PER_SLOT];
        int nextEvict;
    }
    private double timestampPeriodNanos = 1.0;
    private long timestampMask = ~0L;
    private long timingSpansDroppedCapacity;
    private long timingSpansUnavailable;
    private final java.util.Set<String> diagnosticSkipStages;
    // The published stage timings keep the Map<String, Long> shape (#1822 next41
    // premise check): the type is the public contract of stageTimingsNanos() and of
    // GpuPassTimingReport.printIfDue, and the values change on essentially every
    // harvested frame, so putAllInto's per-label box is retained deliberately -
    // the primitive StageTimingSums scratch already removed the per-span boxing.
    private final Map<String, Long> stageTimingsNanos = new LinkedHashMap<>();
    private final StageTimingSums timingSumsScratch = new StageTimingSums();
    // Prefixed (parent-aggregated) labels currently published in stageTimingsNanos, tracked
    // explicitly so a later harvest can drop stale sub-spans with plain Map.remove calls
    // instead of a keySet().removeIf iterator (next25 census rank 21).
    private final String[] publishedPrefixedLabels = new String[64];
    private int publishedPrefixedCount;
    // SHADOW83 §4 window aggregate for the pack shadow stage, accumulated per harvested frame in
    // readBackTimings and reset when GpuPassTimingReport actually prints: rendered frames are those
    // whose harvest held a real shadow span (before the synthetic reuse 0 is inserted); reuse frames
    // are counted separately so the G4 median never sees their zeroes.
    private long shadowWindowRenderedNanos;
    private long shadowWindowRenderedCount;
    private long shadowWindowReuseCount;
    private int stageQueryCursor;
    private int activeTimingSlot = -1;
    private final String[][] pendingSpanNames;
    // C8 (prodwave29e): per-pass spans park the OrderedPass reference here instead
    // of an eagerly concatenated timing label; timingLabel is resolved once at
    // readBackTimings/mergeStageTiming time. Entries with a pass reference have a
    // null pendingSpanNames entry; literal spans (lodCompose/hiz) keep name-only.
    private final PackExecutionPlan.OrderedPass[][] pendingSpanPasses;
    private final int[][] pendingSpanStarts;
    private final int[][] pendingSpanEnds;
    private final int[] pendingSpanCounts;
    // Permanent pipeline statistics pool (collects by default, q-facet-shadow-0080): 2 queries/slot (0=shadow, 1=gbuffers).
    private static final int PACK_STATS_QUERIES_PER_SLOT = 2;
    private long pipelineStatsPool;
    private final boolean[] statsShadowRecorded;
    private final boolean[] statsGbufRecorded;
    private final long[] lastShadowStats = new long[org.soutalab.facet.vulkan.TerrainStatisticsReport.COUNTERS];
    private final long[] lastGbufStats = new long[org.soutalab.facet.vulkan.TerrainStatisticsReport.COUNTERS];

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
    private static final org.joml.Matrix4f VK_Z_REMAP = new org.joml.Matrix4f()
            .m22(0.5f).m32(0.5f);
    private final org.joml.Matrix4f packViewProjScratch = new org.joml.Matrix4f();
    private final float[] packViewProjArr = new float[16];

    /**
     * Computes the pack main view-projection ({@code VK_Z_REMAP * projection * modelView})
     * into caller-owned scratch: {@code scratchMatrix} receives the product and {@code out}
     * (length 16) receives its elements. Allocates nothing; the consumer of {@code out}
     * must copy synchronously and must not retain the array (the terrain frontend's
     * {@code prepareMainViewProj} consumer array-copies it in place). Shared by the
     * synchronous execute path and the per-frame snapshot capture path (#1822), which
     * previously allocated a fresh {@code Matrix4f} and {@code float[16]} every frame.
     *
     * @return {@code out}
     */
    static float[] computePackMainViewProj(org.joml.Matrix4f projection,
                                           org.joml.Matrix4f modelView,
                                           org.joml.Matrix4f scratchMatrix,
                                           float[] out) {
        VK_Z_REMAP.mul(projection, scratchMatrix).mul(modelView).get(out);
        return out;
    }
    /** S-4 shadow map reuse controller and scratch buffers for matrix save/restore on reuse frames. */
    private final ShadowMapReuseController shadowReuse;
    /** Frames with a shadow decision so far; drives the FACET_SHADOW_CACHE summary cadence. */
    private long shadowDecisionFrames;
    /** Cadence (in executed frames) for periodic FACET_U2_STAMP telemetry lines (matches FACET_SHADOW_CACHE). */
    static final long U2_STAMP_LOG_CADENCE_FRAMES = 300L;
    /** Executed pack frames so far; drives the FACET_U2_STAMP summary cadence. */
    private long u2StampLogFrames;
    /** Cumulative U-2 descriptor resolution stamp cache hits (read-only telemetry). */
    private long u2StampHits;
    /** Cumulative U-2 descriptor resolution stamp cache misses (read-only telemetry). */
    private long u2StampMisses;
    /** Cumulative bindSet calls outside the U-2 cacheable path (read-only telemetry). */
    private long u2StampUncacheable;
    /**
     * Active pack's name, installed by the runtime's shared per-frame setup before a
     * Stage 1 worker submit and read during shadow-reuse evaluation/recording. Volatile so
     * the pack worker observes the identity written on the main thread through the SPSC
     * hand-off.
     */
    private volatile String activePackIdentity;
    private final org.joml.Matrix4f savedShadowModelView = new org.joml.Matrix4f();
    private final org.joml.Matrix4f savedShadowModelViewInverse = new org.joml.Matrix4f();
    private final org.joml.Matrix4f savedShadowProjection = new org.joml.Matrix4f();
    private final org.joml.Matrix4f savedShadowProjectionInverse = new org.joml.Matrix4f();
    private boolean setupDispatched;
    private int setupExtentWidth = -1;
    private int setupExtentHeight = -1;
    private final boolean hasPlannedShadowPass;
    /** All ShadowPasses of the (immutable) plan, in plan order (D-5, q-facet-v040-0530). */
    private final java.util.List<PackExecutionPlan.OrderedPass.ShadowPass> shadowPasses;
    /** The last ShadowPass of the plan, or null: the frame directives use last-wins semantics. */
    private final PackExecutionPlan.OrderedPass.ShadowPass lastShadowPass;
    private final boolean needsShadowUniformSlice;
    private final boolean needsFullscreenUniformSlice;
    private final boolean usesCenterDepthSmooth;
    /**
     * State-bucket variant selection (q-facet-v040-0487, SPEC-CONST-FULL
     * section 4 item 1): true only when the compiled pack carries a
     * {@link org.soutalab.facet.shader.compiler.PackStateVariants} table,
     * which {@code FacetPackCompiler} builds only under probe
     * {@code facet.pack.stateSpec}. While false every pipeline seat below
     * takes exactly the legacy path - same fragment words, same cache keys.
     */
    private final boolean stateSpecEnabled;
    /** The bucket of the frame in flight, captured at {@link #executeFrame} entry. */
    private int currentFrameBucket;
    private final PackBilateralUpsampler bilateralUpsampler;
    private final PackMainDepthSeed mainDepthSeed;
    private final boolean halfResCompositeEnabled;
    private final boolean halfResTier2Enabled;
    // C-4 (CPU-LEVER-SCAN-PACKRECORD-2026-12-07): probe flags that used to be
    // re-read on per-pass / per-bind hot paths - every probeBool call re-scans
    // System.getProperty("facet.debug.probes") (synchronized Hashtable lookup
    // plus a substring-allocating token scan). They are resolved once here, at
    // construction, in the same shape as the half-res flags above; the executor
    // is rebuilt on pack reload, so a changed -D value still takes effect then.
    private final boolean readOnlyDepthEarlyZEnabled;
    private final boolean noAnvOpt;
    private final boolean shadowZeroTranslucentSkipEnabled;
    private final boolean shadowDeadMrtElisionEnabled;
    private final boolean shadowReusePreserveCustomImagesEnabled;
    private final boolean shadowCacheEnabled;
    private final ArrayList<PackAttachments.HalfResScratch> halfResScratchList = new ArrayList<>();
    private final float[] lodComposeMvScratch = new float[16];
    private final float[] lodComposeProjScratch = new float[16];
    /**
     * The draw windows the pack's {@code skipAllRendering} directive (#2744)
     * suppresses, in frame execution order: the gbuffer stage's sky window,
     * its terrain kinds, its entity window and its translucent tail window,
     * and the hand stage's hand window. This is the judgement's one
     * enumeration seat - the stage code below refers here instead of
     * restating the set, and the contract test pins the seats against it.
     * Stages outside the list (shadow, depth copy, deferred, composite and
     * the rest of the post chain) are never suppressed.
     */
    static final List<String> SKIP_ALL_RENDERING_WINDOWS =
            List.of("sky", "terrain", "entities", "translucentTail", "hand");

    private final boolean cloudsOff;
    private final org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings particleOrdering;
    private final boolean skipAllRendering;

    public PackFrameExecutor(VulkanContext context, CompiledShaderPack pack,
                             PackTerrainDriver terrainDriver, PackSubmitter submitter,
                             int framesInFlight, int shadowExtent) {
        this.context = context;
        this.pack = pack;
        this.terrainDriver = terrainDriver;
        this.framesInFlight = Math.max(1, framesInFlight);
        this.statsShadowRecorded = new boolean[this.framesInFlight];
        this.statsGbufRecorded = new boolean[this.framesInFlight];
        this.pendingSpanNames = new String[this.framesInFlight][MAX_STAGE_QUERIES];
        this.pendingSpanPasses = new PackExecutionPlan.OrderedPass[this.framesInFlight][MAX_STAGE_QUERIES];
        this.pendingSpanStarts = new int[this.framesInFlight][MAX_STAGE_QUERIES];
        this.pendingSpanEnds = new int[this.framesInFlight][MAX_STAGE_QUERIES];
        this.pendingSpanCounts = new int[this.framesInFlight];

        PackExecutionPlan plan = pack.executionPlan();
        // D-5: the plan is immutable for this executor's lifetime, so resolve its
        // ShadowPasses once here instead of scanning passes() twice per frame.
        java.util.List<PackExecutionPlan.OrderedPass.ShadowPass> resolvedShadowPasses =
                new java.util.ArrayList<>();
        for (PackExecutionPlan.OrderedPass ordered : plan.passes()) {
            if (ordered instanceof PackExecutionPlan.OrderedPass.ShadowPass shadowPass) {
                resolvedShadowPasses.add(shadowPass);
            }
        }
        this.shadowPasses = java.util.List.copyOf(resolvedShadowPasses);
        this.lastShadowPass = resolvedShadowPasses.isEmpty()
                ? null : resolvedShadowPasses.get(resolvedShadowPasses.size() - 1);
        this.shadowReuse = new ShadowMapReuseController(plan);
        this.hasPlannedShadowPass = hasPlannedShadowPass(plan);
        this.needsShadowUniformSlice = needsShadowUniformSlice(plan);
        this.needsFullscreenUniformSlice = needsFullscreenUniformSlice(plan);
        this.usesCenterDepthSmooth = pack.usesCenterDepthSmooth();
        this.stateSpecEnabled = pack.stateVariants() != null;
        this.halfResCompositeEnabled = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.debug.packHalfResComposite", true);
        this.halfResTier2Enabled = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.debug.packHalfResTier2", true);
        this.readOnlyDepthEarlyZEnabled = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                READ_ONLY_DEPTH_EARLY_Z_PROBE, true);
        this.noAnvOpt = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.pack.noAnvOpt", false);
        this.shadowZeroTranslucentSkipEnabled = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.vulkan.shadowZeroTranslucentSkip", true);
        this.shadowDeadMrtElisionEnabled = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.vulkan.shadowDeadMrtElision", true);
        this.shadowReusePreserveCustomImagesEnabled = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.vulkan.shadowReusePreserveCustomImages", true);
        this.shadowCacheEnabled = ShadowMapReuseController.isCacheEnabled();
        this.diagnosticSkipStages = parseSkipStages(
                org.soutalab.facet.core.FacetDebugFlags.probeString(SKIP_STAGES_PROPERTY));
        org.soutalab.facet.shader.shaderpack.PackDirectives directives =
                pack.sourcePack().getProgramSet(pack.dimensionName()).getPackDirectives();
        this.cloudsOff = directives.getCloudSetting()
                == org.soutalab.facet.shader.shaderpack.CloudSetting.OFF;
        this.particleOrdering = directives.getParticleRenderingSettings().orElse(
                org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings.MIXED);
        this.skipAllRendering = directives.shouldSkipAllRendering();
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
        PackBilateralUpsampler builtBilateralUpsampler = null;
        try {
            builtUniforms = new PackUniformBuffer(context.physicalDevice(), context.device(),
                    plan, this.framesInFlight);

            Set<String> storageTargets = new java.util.HashSet<>();
            Set<String> boundTargetNames = new java.util.HashSet<>();
            for (List<NamedDescriptorBinding> bindings : pack.namedBindings().values()) {
                for (NamedDescriptorBinding binding : bindings) {
                    if (binding.kind() == DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                        storageTargets.add(binding.name());
                    }
                    String canonical = org.soutalab.facet.core.shader.PackImageNames.canonical(
                            binding.name());
                    if (binding.kind() != DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                        canonical = org.soutalab.facet.core.shader.PackImageNames
                                .hardwareSamplerTarget(canonical);
                    }
                    boundTargetNames.add(canonical);
                }
            }
            builtAttachments = new PackAttachments(
                    context, plan, shadowExtent, storageTargets, boundTargetNames);
            builtDescriptors = new PackDescriptorManager(context, this.framesInFlight);
            builtPipelines = new PackPipelineFactory(context);
            builtSsboArena = new PackSsboArena(context, pack.sourcePack().getBufferObjects());
            builtTextures = new PackTextures(context, submitter, this.framesInFlight);
            builtCustomImages = new PackCustomImages(context, plan.customImages());
            builtAttachmentReadback = PackAttachmentReadbackProbe.create(context, this.framesInFlight);
            builtBilateralUpsampler = new PackBilateralUpsampler(context, this.framesInFlight);
            builtCenterDepthSampler = new PackCenterDepthSampler(context, this.framesInFlight);
            builtCenterDepthSampler.setHalfLifeSeconds(pack.centerDepthHalfLifeSeconds());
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
            closePartlyBuilt(failure, builtCenterDepthSampler, builtBilateralUpsampler,
                    builtAttachmentReadback, builtCustomImages, builtTextures,
                    builtSsboArena, builtPipelines, builtDescriptors, builtAttachments,
                    builtUniforms);
            throw failure;
        }
        this.uniforms = builtUniforms;
        this.attachments = builtAttachments;
        this.dontCareViewLookup = builtAttachments::dontCareAttachmentView;
        this.windowAttributesLookup = this::windowAttributes;
        this.prewarmKeys = new PrewarmPipelineKeyMemo(builtAttachments::formatShapeOf);
        this.descriptors = builtDescriptors;
        this.pipelines = builtPipelines;
        this.ssboArena = builtSsboArena;
        this.textures = builtTextures;
        this.customImages = builtCustomImages;
        this.shadowOnlyClearCustomImages = findShadowOnlyClearCustomImages(
                plan.customImages(), pack.namedBindings());
        this.unreadShadowColorTargets = findUnreadShadowColorTargets(
                plan, pack.namedBindings());
        this.centerDepthSampler = builtCenterDepthSampler;
        this.attachmentReadback = builtAttachmentReadback;
        this.bilateralUpsampler = builtBilateralUpsampler;
        this.mainDepthSeed = new PackMainDepthSeed(context);
        if (ShaderPackRuntime.packWorkerStage1Enabled()) {
            this.textures.prewarmAllPlaceholders();
            this.textures.sealForRecording();
        }
        try {
            registerPrograms();
            for (ProgramInfo info : programs.values()) {
                int count = this.framesInFlight * SLICE_COUNT;
                info.writtenBySlotSlice = new boolean[count];
                info.writtenResizeGenBySlotSlice = new long[count];
                java.util.Arrays.fill(info.writtenResizeGenBySlotSlice, -1L);
                info.lastWritesBySlotSlice = new PackDescriptorManager.Write[count][];
                info.resolvedStampBySlotSlice = new long[count];
                if (COMPILED_PACK_GRAPH) {
                    ensurePingPongReadShape(info);
                    info.graphBuiltCountsBySlotSlice = new int[count];
                    info.graphStructureBySlotSlice = new long[count];
                    info.graphStructureSetBySlotSlice = new boolean[count];
                    // q-0978: no phase-count cap - every program carries
                    // the fixed realised-phase budget table, whatever its k.
                    info.graphVariantsBySlotSlice =
                            new CompiledPackGraph.Variant[count][];
                    for (int seat = 0; seat < count; seat++) {
                        CompiledPackGraph.Variant[] variants =
                                new CompiledPackGraph.Variant[
                                        CompiledPackGraph.MAX_VARIANTS_PER_SEAT];
                        for (int v = 0; v < variants.length; v++) {
                            variants[v] = new CompiledPackGraph.Variant();
                        }
                        info.graphVariantsBySlotSlice[seat] = variants;
                    }
                }
                info.fallbackNotesBySlotSlice = new java.util.List[count];
                for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
                    if (binding.kind() == DescriptorBindingPlan.Kind.STORAGE_BUFFER
                            && org.soutalab.facet.shader.transform.FacetTerrainFetch
                                    .isFetchBinding(info.nameByBinding.get(binding.binding()))) {
                        info.hasFetchBindings = true;
                        break;
                    }
                }
            }
            if (COMPILED_PACK_GRAPH) {
                logGraphRegistrationCensus();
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
            info.windowProgram = true;
            // The material split (P0-4): an atlas-named image binding's value
            // is the draw's own texture, so it leaves the frame set for the
            // material set; every other binding's value is the frame's and
            // stays in set 0. The split is computed here, where the binding
            // names live - the descriptor manager only sees the two lists.
            List<PackDescriptorManager.LayoutBinding> frameBindings = new ArrayList<>();
            List<PackDescriptorManager.LayoutBinding> materialBindings = new ArrayList<>();
            for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
                boolean material = (binding.kind()
                        == DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                        || binding.kind() == DescriptorBindingPlan.Kind.SAMPLED_IMAGE)
                        && PackFrameEnvironment.isAtlasTextureName(
                                info.nameByBinding.get(binding.binding()));
                if (material) {
                    info.materialBindings.add(binding.binding());
                    materialBindings.add(binding);
                } else {
                    frameBindings.add(binding);
                }
            }
            programs.put(spec.programName(), info);
            descriptors.registerProgram(spec.programName(), frameBindings, materialBindings);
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
                var bundle = pass.programOrNull();
                if (bundle != null) {
                    info.fragmentHasDiscard = fragmentHasDiscard(bundle.fragmentWords());
                    info.fragmentOutputMask = fragmentOutputLocationMask(bundle.fragmentWords());
                    Map<Integer, SpirvReflection.DescriptorVariable> varByBinding = new LinkedHashMap<>();
                    Map<Integer, Integer> stageByBinding = new LinkedHashMap<>();
                    SpirvReflection.ModuleInfo vertMod = SpirvReflection.reflect(bundle.vertexWords());
                    for (SpirvReflection.DescriptorVariable variable : vertMod.descriptors()) {
                        varByBinding.putIfAbsent(variable.binding(), variable);
                        stageByBinding.merge(variable.binding(), VK_SHADER_STAGE_VERTEX_BIT, (a, b) -> a | b);
                    }
                    SpirvReflection.ModuleInfo fragMod = SpirvReflection.reflect(bundle.fragmentWords());
                    for (SpirvReflection.DescriptorVariable variable : fragMod.descriptors()) {
                        varByBinding.putIfAbsent(variable.binding(), variable);
                        stageByBinding.merge(variable.binding(), VK_SHADER_STAGE_FRAGMENT_BIT, (a, b) -> a | b);
                    }
                    for (Map.Entry<Integer, SpirvReflection.DescriptorVariable> entry : varByBinding.entrySet()) {
                        int bindingNum = entry.getKey();
                        SpirvReflection.DescriptorVariable variable = entry.getValue();
                        int stageFlags = stageByBinding.getOrDefault(
                                bindingNum, VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT);
                        info.add(bindingNum, kindOf(variable.kind()), stageFlags,
                                1, names.getOrDefault(bindingNum, variable.name()),
                                types.get(bindingNum));
                    }
                }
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
                    SpirvReflection.ModuleInfo reflected = SpirvReflection.reflect(words);
                    info.computeLocalSize = reflected.computeLocalSize();
                    for (SpirvReflection.DescriptorVariable variable : reflected.descriptors()) {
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
        mipmappedInputsByProgram.putAll(buildPrunedMipmappedInputsMap(pack, programs));
        GbufferActiveColorSets gbufferActive = computeGbufferActiveColorSets(pack);
        this.opaqueGbufferActiveColors = gbufferActive.opaque();
        this.translucentGbufferActiveColors = gbufferActive.translucent();
        this.handActiveColors = gbufferActive.hand();
        boolean depthPrepassProbe = org.soutalab.facet.core.FacetDebugFlags.probeBool(
                "facet.debug.packDepthPrepass", true);
        this.mainSolidDepthPrepass = depthPrepassProbe
                && shouldUseOpaqueTerrainDepthPrepass(
                pack.terrainPrograms().programOrNull(TerrainPassKind.MAIN_SOLID));
        this.mainCutoutDepthPrepass = depthPrepassProbe && shouldUseOpaqueTerrainDepthPrepass(
                pack.terrainPrograms().programOrNull(TerrainPassKind.MAIN_CUTOUT));
    }

    /**
     * Whether an opaque pack terrain pass ({@code MAIN_SOLID} or {@code MAIN_CUTOUT}) should
     * run an in-scope depth-only prepass ({@code colorWriteMask = 0}, {@code depthWrite = true},
     * {@code LESS_OR_EQUAL}) followed by the colour pass ({@code depthWrite = false},
     * {@code EQUAL}).
     * <p>
     * Enabled across all Vulkan devices whenever both axis and general variants are provably
     * depth-prepass-safe: no geometry shader, no {@code gl_FragDepth} replacement, no blending,
     * no vertex- or fragment-stage writable storage. A fragment that contains
     * {@code discard} is not stripped down: the prepass runs the colour fragment
     * module itself ({@link #depthPrepassUsesColourFragment}), so it discards
     * exactly where the EQUAL-tested colour pass does. The exception is
     * {@code MAIN_SOLID}: a discard-carrying solid program gets no prepass
     * at all ({@link #isTerrainVariantDepthPrepassSafe}) - its null-fragment
     * prepass held far depth where the solid colour pass then discarded
     * (the measured residual sky hole), and a colour-fragment prepass over
     * every opaque-solid fragment costs more than the fast-Z rate it saves.
     */
    static boolean shouldUseOpaqueTerrainDepthPrepass(TerrainStageProgram program) {
        if (program == null
                || (program.passKind() != TerrainPassKind.MAIN_SOLID
                        && program.passKind() != TerrainPassKind.MAIN_CUTOUT)
                || !program.depthWrite()
                || program.targetFormats() == null
                || !program.targetFormats().hasDepth()) {
            return false;
        }
        if (!isTerrainVariantDepthPrepassSafe(program)) {
            return false;
        }
        TerrainStageProgram general = program.generalStreamVariant();
        return general == null || isTerrainVariantDepthPrepassSafe(general);
    }

    /** Backwards-compatible delegate for existing callers/tests. */
    static boolean shouldUseMainSolidDepthPrepass(int deviceType, TerrainStageProgram solidProgram) {
        return solidProgram != null
                && solidProgram.passKind() == TerrainPassKind.MAIN_SOLID
                && shouldUseOpaqueTerrainDepthPrepass(solidProgram);
    }

    /**
     * Whether a depth-prepass draw runs the colour fragment module (the frame
     * bucket's state-folded variant) instead of no fragment at all. The
     * colour pass depth test is {@code EQUAL}: a prepass that discards
     * anywhere the colour pass does not leaves far depth behind and the
     * colour fragment then fails the test - so a discard-carrying program's
     * prepass must run the identical fragment. A discard-free program
     * keeps the NULL-fragment fast-Z prepass; a discard-carrying
     * {@code MAIN_SOLID} never reaches here - the safety gate refuses it
     * ({@link #isTerrainVariantDepthPrepassSafe}), so {@code fragmentHasDiscard}
     * alone decides.
     */
    static boolean depthPrepassUsesColourFragment(boolean fragmentHasDiscard) {
        return fragmentHasDiscard;
    }

    private static boolean isTerrainVariantDepthPrepassSafe(TerrainStageProgram program) {
        var spirv = program.spirv();
        if (spirv == null || spirv.vertexWords() == null || spirv.fragmentWords() == null
                || spirv.geometryWords() != null) {
            return false;
        }
        if (fragmentWritesDepth(spirv.fragmentWords())
                || hasAnyBlendEnabled(program.blendSpec())) {
            return false;
        }
        if (SpirvReflection.declaresWritableStorage(spirv.vertexWords())
                || SpirvReflection.declaresWritableStorage(spirv.fragmentWords())) {
            return false;
        }
        // A discard-carrying MAIN_SOLID gets no depth prepass: its null-fragment
        // prepass wrote depth for every fragment the solid colour pass then
        // discarded (the shared terrain shader's fades), and those writes hold
        // far depth where every EQUAL-tested colour fragment fails - sky through
        // solid (the residual leaf-hole contributor, measured Dec 19, 2026:
        // disabling it took the pinned-canopy sky metric to zero). The only
        // discard-exact prepass fragment is the colour fragment itself, and
        // paying a full fragment pass over every opaque-solid fragment costs
        // more than the fast-Z rate the null module bought - so this program
        // draws solid terrain without a prepass, as before the feature.
        if (program.passKind() == TerrainPassKind.MAIN_SOLID
                && fragmentHasDiscard(spirv.fragmentWords())) {
            return false;
        }
        return true;
    }

    private static BlendStateSpec noWriteBlendSpec(int colorAttachmentCount) {
        if (colorAttachmentCount <= 0) {
            return null;
        }
        List<org.soutalab.facet.core.shader.AttachmentBlendSpec> list =
                new ArrayList<>(colorAttachmentCount);
        for (int i = 0; i < colorAttachmentCount; i++) {
            list.add(org.soutalab.facet.core.shader.AttachmentBlendSpec.noWrite());
        }
        return new BlendStateSpec(list);
    }

    private static boolean hasAnyBlendEnabled(BlendStateSpec spec) {
        if (spec == null) {
            return false;
        }
        for (int i = 0; i < spec.attachmentCount(); i++) {
            if (spec.forAttachment(i).blendEnabled()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Scans a SPIR-V fragment module for {@code OpExecutionMode ... DepthReplacing}
     * (opcode 16, mode 12 = {@code gl_FragDepth} write). Returns {@code true} conservatively
     * when the module is null or malformed.
     */
    static boolean fragmentWritesDepth(int[] words) {
        if (words == null || words.length < 5 || words[0] != 0x07230203) {
            return true;
        }
        int i = 5;
        while (i < words.length) {
            int wordCount = words[i] >>> 16;
            int opcode = words[i] & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                return true;
            }
            if (opcode == 16 && wordCount >= 3 && words[i + 2] == 12) {
                return true;
            }
            i += wordCount;
        }
        return false;
    }

    private record GbufferActiveColorSets(
            java.util.Set<String> opaque,
            java.util.Set<String> translucent,
            java.util.Set<String> hand) {}

    /**
     * The index of {@code name} within the colour attachments of a pass scope:
     * {@link PackAttachments#activeTargets} appends one colour view per
     * non-depth output, in output order, so the view for a target sits at its
     * position among the non-depth outputs. Returns -1 when the target is not
     * a colour output of the pass. Pure; the depth test is injected so the
     * mapping can be contract-tested without a device.
     */
    static int colorAttachmentIndexOf(List<String> outputTargets,
                                      java.util.function.Predicate<String> isDepthTarget,
                                      String name) {
        int colorIndex = 0;
        for (String out : outputTargets) {
            if (isDepthTarget.test(out)) {
                continue;
            }
            if (out.equals(name)) {
                return colorIndex;
            }
            colorIndex++;
        }
        return -1;
    }

    private static GbufferActiveColorSets computeGbufferActiveColorSets(CompiledShaderPack pack) {
        List<String> gbufferColorOutputs = List.of();
        for (PackExecutionPlan.OrderedPass pass : pack.executionPlan().passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.GBufferPass g && !g.translucent()) {
                List<String> cols = new ArrayList<>();
                for (String out : g.outputTargets()) {
                    if (!out.startsWith("depthtex")) {
                        cols.add(out);
                    }
                }
                gbufferColorOutputs = cols;
                break;
            }
        }
        if (gbufferColorOutputs.size() <= 1) {
            return new GbufferActiveColorSets(null, null, null);
        }
        java.util.Set<String> opaque = new java.util.LinkedHashSet<>();
        java.util.Set<String> translucent = new java.util.LinkedHashSet<>();
        java.util.Set<String> hand = new java.util.LinkedHashSet<>();

        final List<String> colorOutputs = List.copyOf(gbufferColorOutputs);
        for (TerrainPassKind kind : List.of(TerrainPassKind.MAIN_SOLID, TerrainPassKind.MAIN_CUTOUT)) {
            pack.terrainPrograms().programFor(kind).ifPresent(
                    p -> addWrittenTargets(opaque, colorOutputs, p.blendSpec()));
        }
        pack.terrainPrograms().programFor(TerrainPassKind.MAIN_TRANSLUCENT).ifPresent(
                p -> addWrittenTargets(translucent, colorOutputs, p.blendSpec()));

        for (String programName : pack.nonTerrainPrograms().programNames()) {
            if (programName.startsWith("shadow")) {
                continue;
            }
            var specOpt = pack.nonTerrainPrograms().program(programName);
            if (specOpt.isEmpty()) {
                continue;
            }
            BlendStateSpec blend = specOpt.get().blendSpec();
            if ("gbuffers_hand".equals(programName) || "gbuffers_hand_water".equals(programName)) {
                addWrittenTargets(hand, colorOutputs, blend);
            } else if (isTranslucentOnlyCatalogProgram(programName)) {
                addWrittenTargets(translucent, colorOutputs, blend);
            } else {
                addWrittenTargets(opaque, colorOutputs, blend);
                // Shared/fallback programs (e.g. gbuffers_textured, gbuffers_basic) can be
                // routed into the translucent tail window as well (particles/overlays).
                if ("gbuffers_textured".equals(programName) || "gbuffers_textured_lit".equals(programName)
                        || "gbuffers_basic".equals(programName)) {
                    addWrittenTargets(translucent, colorOutputs, blend);
                }
            }
        }
        // Any target sampled by a deferred pass before gbuffers_translucent must be
        // cleared in the opaque pass even if only translucent programs write it.
        boolean beforeTranslucent = true;
        for (PackExecutionPlan.OrderedPass pass : pack.executionPlan().passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.GBufferPass g && g.translucent()) {
                beforeTranslucent = false;
                break;
            }
            if (beforeTranslucent && (pass instanceof PackExecutionPlan.OrderedPass.DeferredPass
                    || (pass instanceof PackExecutionPlan.OrderedPass.ComputePass c
                        && c.stage() == PackExecutionPlan.OrderedPass.ComputeStage.DEFERRED))) {
                for (String in : pass.inputTargets()) {
                    if (gbufferColorOutputs.contains(in)) {
                        opaque.add(in);
                    }
                }
            }
        }
        // Guarantee every target in the G-buffer union is cleared at least once by
        // either opaque or translucent if nothing in opaque already covers it.
        for (String col : gbufferColorOutputs) {
            if (!opaque.contains(col) && !translucent.contains(col)) {
                translucent.add(col);
            }
        }
        return new GbufferActiveColorSets(
                opaque.size() < gbufferColorOutputs.size() ? java.util.Set.copyOf(opaque) : null,
                translucent.size() < gbufferColorOutputs.size() ? java.util.Set.copyOf(translucent) : null,
                !hand.isEmpty() && hand.size() < gbufferColorOutputs.size() ? java.util.Set.copyOf(hand) : null);
    }

    private static boolean isCoarse2x2WindowProgram(String name) {
        return "gbuffers_skybasic".equals(name)
                || "gbuffers_skytextured".equals(name)
                || "gbuffers_clouds".equals(name)
                || "gbuffers_weather".equals(name)
                || "gbuffers_particles".equals(name)
                || "gbuffers_particles_translucent".equals(name);
    }

    private static boolean isTranslucentOnlyCatalogProgram(String name) {
        return "gbuffers_water".equals(name)
                || "gbuffers_weather".equals(name)
                || "gbuffers_clouds".equals(name)
                || "gbuffers_entities_translucent".equals(name)
                || "gbuffers_block_translucent".equals(name)
                || "gbuffers_particles_translucent".equals(name);
    }

    private static void addWrittenTargets(java.util.Set<String> dst, List<String> colorOutputs,
                                          BlendStateSpec blendSpec) {
        if (blendSpec == null) {
            dst.addAll(colorOutputs);
            return;
        }
        BlendStateSpec covering = blendSpec.covering(colorOutputs.size());
        for (int i = 0; i < colorOutputs.size(); i++) {
            if (covering.forAttachment(i).colorWriteMask() != 0) {
                dst.add(colorOutputs.get(i));
            }
        }
    }

    static Map<String, List<String>> buildMipmappedInputsMap(PackExecutionPlan plan) {
        Map<String, List<String>> map = new HashMap<>();
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass.programOrNull() != null) {
                map.put(passKey(pass.name()), pass.mipmappedInputs());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass) {
                map.put(computeKey(pass.name()), pass.mipmappedInputs());
            }
        }
        return map;
    }

    private static Map<String, List<String>> buildPrunedMipmappedInputsMap(
            CompiledShaderPack pack, Map<String, ProgramInfo> programs) {
        Map<String, List<String>> map = new HashMap<>();
        List<String> prunedLog = new ArrayList<>();
        for (PackExecutionPlan.OrderedPass pass : pack.executionPlan().passes()) {
            List<String> declared = pass.mipmappedInputs();
            var bundle = pass.programOrNull();
            if (bundle != null) {
                String key = passKey(pass.name());
                if (declared.isEmpty()) {
                    map.put(key, declared);
                    continue;
                }
                ProgramInfo info = programs.get(key);
                List<String> kept = pruneUnusedMipTargets(
                        pass.name(), declared, info, bundle.vertexWords(), bundle.fragmentWords(), null, prunedLog);
                map.put(key, kept);
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass) {
                String key = computeKey(pass.name());
                if (declared.isEmpty()) {
                    map.put(key, declared);
                    continue;
                }
                int[] computeWords = pack.computeModules().get(pass.name());
                ProgramInfo info = programs.get(key);
                List<String> kept = pruneUnusedMipTargets(
                        pass.name(), declared, info, null, null, computeWords, prunedLog);
                map.put(key, kept);
            }
        }
        if (!prunedLog.isEmpty()) {
            System.out.println("[Facet] FACET_MIP_PRUNE pruned=" + prunedLog);
        }
        return map;
    }

    private static List<String> pruneUnusedMipTargets(
            String passName, List<String> declared, ProgramInfo info,
            int[] vertWords, int[] fragWords, int[] computeWords, List<String> prunedLog) {
        if (info == null) {
            return declared;
        }
        List<String> kept = new ArrayList<>(declared.size());
        for (String target : declared) {
            if (target == null || target.startsWith("shadowtex") || target.startsWith("shadowcolor")) {
                kept.add(target);
                continue;
            }
            String canonicalTarget = org.soutalab.facet.core.shader.PackImageNames.canonical(target);
            boolean needed = false;
            for (Map.Entry<Integer, String> entry : info.nameByBinding.entrySet()) {
                String bName = entry.getValue();
                if (bName == null || bName.isEmpty()) {
                    continue;
                }
                String canonicalBinding = org.soutalab.facet.core.shader.PackImageNames.hardwareSamplerTarget(
                        org.soutalab.facet.core.shader.PackImageNames.canonical(bName));
                if (!canonicalTarget.equals(canonicalBinding)) {
                    continue;
                }
                int binding = entry.getKey();
                if (computeWords != null) {
                    if (SpirvReflection.bindingNeedsMipmaps(computeWords, binding)) {
                        needed = true;
                        break;
                    }
                } else {
                    if ((vertWords != null && SpirvReflection.bindingNeedsMipmaps(vertWords, binding))
                            || (fragWords != null && SpirvReflection.bindingNeedsMipmaps(fragWords, binding))) {
                        needed = true;
                        break;
                    }
                }
            }
            if (needed) {
                kept.add(target);
            } else {
                prunedLog.add(passName + ":" + target);
            }
        }
        return kept.size() == declared.size() ? declared : List.copyOf(kept);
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

    // Terrain keys are baked once per enum constant (CPU lever, prodscan4):
    // TerrainPassKind is a closed 6-value enum, so the per-stage lookups in
    // transitionProgramInputs / bindTerrainProgram reuse identity-stable
    // String instances instead of concatenating (and re-hashing) two fresh
    // Strings per kind per stage every frame.
    private static final String[] TERRAIN_KEYS = buildTerrainKeys(false);
    private static final String[] TERRAIN_GENERAL_KEYS = buildTerrainKeys(true);

    private static String[] buildTerrainKeys(boolean general) {
        TerrainPassKind[] kinds = TerrainPassKind.values();
        String[] keys = new String[kinds.length];
        for (TerrainPassKind kind : kinds) {
            keys[kind.ordinal()] = "terrain:" + kind.name() + (general ? ":general" : "");
        }
        return keys;
    }

    static String terrainKey(TerrainPassKind kind) {
        return TERRAIN_KEYS[kind.ordinal()];
    }

    static String terrainGeneralKey(TerrainPassKind kind) {
        return TERRAIN_GENERAL_KEYS[kind.ordinal()];
    }

    // Pass keys are baked once per distinct pass name and the same String
    // instance is reused every frame (CPU lever C-3): pass names come from the
    // immutable plan, so the key set is bounded by the pack's pass table.
    private static final Map<String, String> PASS_KEY_CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, String> COMPUTE_KEY_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    // get + putIfAbsent instead of computeIfAbsent: the mapping lambda of
    // computeIfAbsent is allocated on every call, cache hit included, so the
    // baked-key cache itself was allocating ~24 B per call (#1822). On a
    // first-sight race two threads may both build the key string; putIfAbsent
    // keeps the first instance and every caller returns that same instance.
    static String passKey(String passName) {
        String key = PASS_KEY_CACHE.get(passName);
        if (key == null) {
            String built = "pass:" + passName;
            String prior = PASS_KEY_CACHE.putIfAbsent(passName, built);
            key = prior != null ? prior : built;
        }
        return key;
    }

    static String computeKey(String passName) {
        String key = COMPUTE_KEY_CACHE.get(passName);
        if (key == null) {
            String built = "compute:" + passName;
            String prior = COMPUTE_KEY_CACHE.putIfAbsent(passName, built);
            key = prior != null ? prior : built;
        }
        return key;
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
    private static final int FRAME_TARGET_COLOR_LAYOUT = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;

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
        beginRendering(cmd, stack, targets, clearColors, colorLayout,
                VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
    }

    private void beginRendering(VkCommandBuffer cmd, MemoryStack stack,
                                  ActiveRenderTargets targets, float[][] clearColors,
                                  int colorLayout, int depthLayout) {
        // Every accumulated transition lands before the scope opens (P0-1):
        // the scope's attachments and sampled inputs are in their layouts
        // from this point, and no barrier is ever recorded inside a scope.
        attachments.flushBarriers(cmd);
        // #1494 K2: begins recorded through this seat are the pack seat's.
        int previousSeat = org.soutalab.facet.vulkan.Discrim1494PresentProbe.pushDeclareSeatHint(
                org.soutalab.facet.vulkan.Discrim1494PresentProbe.SEAT_PACK);
        try {
            VulkanDynamicRendering.beginRendering(cmd, stack, targets, clearColors, 1.0f, 0,
                    colorLayout, depthLayout, false);
        } finally {
            org.soutalab.facet.vulkan.Discrim1494PresentProbe.popDeclareSeatHint(previousSeat);
        }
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

    /**
     * Pure read-only prediction of whether the upcoming {@link #executeFrame} will reuse the
     * cached shadow map and skip the shadow stage.
     *
     * <p>Invariant: invoked during {@code RenderGlobal.renderEntities}, strictly after
     * {@code setupCameraTransform}, {@code setupTerrain}, and {@code updateChunks} have
     * completed for this frame, so {@code frameState()} (all non-fog fields) and
     * {@code terrainDriver.terrainResidencyGeneration()} match what {@link #executeFrame} will
     * observe at world-pass end. When the swapchain extent differs from the last sized extent
     * (meaning {@code attachments.resize} will advance {@code resizeGeneration}) or the
     * executor is not yet sized, this conservatively returns {@code false} so the shadow supply
     * sweep runs and no entity shadow can ever be dropped on a shadow-render frame.
     */
    public boolean willReuseShadowThisFrame(String packIdentity, ActiveRenderTargets swapchain) {
        if (!hasPlannedShadowPass || !pack.terrainPrograms().hasShadowPass() || !sized) {
            return false;
        }
        if (swapchain != null
                && (swapchain.width() != lastViewWidth || swapchain.height() != lastViewHeight)) {
            return false;
        }
        return shadowReuse.peekWouldReuse(
                frameState(), packIdentity, pack.dimensionName(),
                attachments.resizeGeneration(), terrainDriver);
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
    public void setActiveFrameSink(PackFrameSink sink) {
        this.activeFrameSink = sink;
    }

    /**
     * Installs a worker-local fullscreen-chain splice target (P-1). When non-null, fullscreen
     * chain splices append into the worker's own {@link PackCommandBatch} without calling
     * {@link PackFrameSink#spliceExternalPrimary(VkCommandBuffer)}.
     */
    public void setActiveSpliceTarget(PackCommandBatch.SpliceTarget target) {
        this.activeSpliceTarget = target;
    }

    /**
     * Installs a frozen main-target depth-seed snapshot (P-4). When non-null, worker recording
     * reads depth-seed parameters exclusively from the snapshot instead of polling live static
     * state on {@link FrameCoordinator} and {@link org.soutalab.facet.vulkan.DirectGlFrameBridge}.
     */
    public void setActiveDepthSeedSnapshot(PackDepthSeedSnapshot snapshot) {
        this.activeDepthSeedSnapshot = snapshot;
    }

    /**
     * Installs a snapshot-backed {@link PackTerrainDriver} override for worker recording (P-3).
     * When null (default), the executor uses its constructor-bound {@link #terrainDriver}.
     */
    public void setActiveTerrainDriverOverride(PackTerrainDriver driver) {
        this.activeTerrainDriverOverride = driver;
    }

    /**
     * Installs the frame-boundary frozen {@code ShaderFrameState} copy carried by a
     * {@link PackWorkerPacket}. While non-null, every frame-state read and write in this
     * executor (uniform packing, centre-depth smoothing, the shadow rebase swap) goes to the
     * packet copy only, so the main thread may already refill the live
     * {@code frameState()} for the next frame. Null (default) keeps the legacy live read.
     */
    public void setActiveFrameState(
            org.soutalab.facet.shader.uniforms.ShaderFrameState frameState) {
        this.activeFrameState = frameState;
    }

    /**
     * Captures the P-3 terrain snapshot for a worker packet from this executor's live terrain
     * driver, on the main thread. Returns null when the driver is not snapshot-capable
     * (the caller then falls back to the synchronous path rather than letting the worker
     * read live terrain state).
     */
    public boolean canCaptureTerrainSnapshot() {
        return activeTerrainDriver() instanceof org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage;
    }

    public org.soutalab.facet.vulkan.terrain.lane1.PackTerrainSnapshot captureTerrainSnapshot(
            long frameId, int frameSlot, boolean gatherShadowBlockEntities) {
        return captureTerrainSnapshot(null, null, frameId, frameSlot, gatherShadowBlockEntities);
    }

    public org.soutalab.facet.vulkan.terrain.lane1.PackTerrainSnapshot captureTerrainSnapshot(
            PackFrameEnvironment env, long frameId, int frameSlot, boolean gatherShadowBlockEntities) {
        return captureTerrainSnapshot(env, null, frameId, frameSlot, gatherShadowBlockEntities);
    }

    public org.soutalab.facet.vulkan.terrain.lane1.PackTerrainSnapshot captureTerrainSnapshot(
            PackFrameEnvironment env, VkCommandBuffer prePackCmd,
            long frameId, int frameSlot, boolean gatherShadowBlockEntities) {
        PackTerrainDriver driver = activeTerrainDriver();
        if (driver instanceof org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage stage) {
            boolean mainGpuIndirectArmed = false;
            boolean shadowGpuIndirectArmed = false;
            if (env != null) {
                driver.prepareMainView(env.mainCamera(), env.mainFrustum(), frameId);
                float[] mainViewProj = computePackMainViewProj(
                        pack.frameState().gbufferProjection, pack.frameState().gbufferModelView,
                        packViewProjScratch, packViewProjArr);
                driver.prepareMainViewProj(mainViewProj);
                driver.supplyFrameDescriptors(frameSlot);
                boolean hasShadowView = env.shadowCamera() != null && env.shadowFrustum() != null;
                if (hasShadowView) {
                    driver.prepareShadowView(env.shadowCamera(), env.shadowFrustum(),
                            env.shadowDistance(), frameId);
                    for (int shadowPassIdx = 0; shadowPassIdx < shadowPasses.size(); shadowPassIdx++) {
                        var shadowPass = shadowPasses.get(shadowPassIdx);
                        driver.prepareShadowDistanceGate(
                                shadowPass.terrainCullDistance(env.shadowDistance()));
                        driver.prepareShadowCulling(shadowPass.culling());
                    }
                }
                if (prePackCmd != null) {
                    if (!shadowPasses.isEmpty() && gatherShadowBlockEntities && hasShadowView) {
                        driver.recordDualCullDispatch(prePackCmd.address(), frameSlot);
                    } else {
                        driver.recordMainCullDispatch(prePackCmd.address(), frameSlot);
                    }
                    mainGpuIndirectArmed = stage.indirectArmed(frameId);
                    shadowGpuIndirectArmed = stage.shadowIndirectArmed(frameId);
                }
            }
            return stage.capturePackSnapshot(frameId, frameSlot, gatherShadowBlockEntities,
                    mainGpuIndirectArmed, shadowGpuIndirectArmed);
        }
        return null;
    }

    /** The live driver's draw sink for the worker backend, or null when not a draw stage. */
    public org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage.DrawSink terrainDrawSinkForWorker() {
        PackTerrainDriver driver = activeTerrainDriver();
        if (driver instanceof org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage stage) {
            return stage.drawSink();
        }
        return null;
    }

    /** The live driver's GPU-indirect draw sink for the worker backend, or null when unavailable. */
    public org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage.IndirectDrawSink terrainIndirectSinkForWorker() {
        PackTerrainDriver driver = activeTerrainDriver();
        if (driver instanceof org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage stage) {
            return stage.indirectDrawSink();
        }
        return null;
    }

    /** The frame state this executor must read: the packet copy when installed, else live. */
    org.soutalab.facet.shader.uniforms.ShaderFrameState frameState() {
        org.soutalab.facet.shader.uniforms.ShaderFrameState active = this.activeFrameState;
        return active != null ? active : pack.frameState();
    }

    /**
     * Binds exclusive recording ownership of this executor to {@code ownerThread} (Stage 1
     * worker ownership guard). Passing {@code null} releases the thread affinity check.
     */
    public void setWorkerOwnerThread(Thread ownerThread) {
        this.workerOwnerThread = ownerThread;
    }

    public Thread workerOwnerThread() {
        return workerOwnerThread;
    }

    void assertWorkerOwnership() {
        Thread owner = this.workerOwnerThread;
        if (owner != null && Thread.currentThread() != owner) {
            throw new IllegalStateException(
                    "PackFrameExecutor owned exclusively by worker thread '"
                            + owner.getName() + "', accessed from '"
                            + Thread.currentThread().getName() + "'");
        }
    }

    private PackTerrainDriver activeTerrainDriver() {
        PackTerrainDriver override = this.activeTerrainDriverOverride;
        return override != null ? override : this.terrainDriver;
    }

    public boolean executeFrame(VkCommandBuffer cmd, FrameContext ctx, PackFrameEnvironment env,
                                long seatFrameId, int seatFrameSlot) {
        assertWorkerOwnership();
        // The packExec interior brackets (FramePassTimings' INSIDE table has carried the
        // names since the attribution table was built; the call sites land here): the
        // executor's own spans inside the runtime's packExec bracket, so a packRecord
        // reading can be split into head / uniforms / view-prepare / per-kind pass /
        // hiz / tail instead of standing as one unattributed block.
        org.soutalab.facet.vulkan.FramePassTimings.begin("packExecHead");
        lastFinalCompleted = false;
        currentFrameId = ctx.frameId();
        graphEpochAtFrameHead = graphPoolRetires;
        cachedEnvTextureOwner = null;
        // The frame's state bucket (q-facet-v040-0487): captured once, at the
        // frame head, from the frame state the runtime already fed - every
        // pipeline this frame selects is the variant for this bucket, and a
        // bucket transition mid-frame never splits a frame across variants.
        currentFrameBucket = stateSpecEnabled
                ? org.soutalab.facet.shader.uniforms.PackStateBucket.of(frameState())
                : org.soutalab.facet.shader.uniforms.PackStateBucket.CLEAR;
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
            // The arena's buffers are device-local (audit row S2): their
            // zero initialisation is recorded here, at the frame head,
            // before any pass can read them.
            recordArenaZeroFills(cmd);
        } else if (!sized) {
            org.soutalab.facet.vulkan.FramePassTimings.end("packExecHead");
            return false; // no extent known yet: nothing can be recorded honestly
        }
        long currentResizeGen = attachments.resizeGeneration();
        // S-4 + PR-A: evaluate shadow reuse BEFORE clearFrameImages so shadow-reuse frames
        // can suppress clearing ShadowPass-only clear=true custom images (e.g. voxel_img)
        // that shadowcomp.csh still reads from T_0.
        // S-4: evaluate whether the previous shadow map can be reused or partially updated
        // (dynamic entity overlay over snapshotted static terrain). When reusing or partially
        // updating, downstream passes and dynamic overlay draws sample/render with the cached
        // shadow matrices rebased to the current camera origin so world-space alignment stays exact.
        boolean hasShadow = hasPlannedShadowPass && pack.terrainPrograms().hasShadowPass();
        ShadowMapReuseController.Action shadowAction = ShadowMapReuseController.Action.FULL_RENDER;
        PackTerrainDriver activeTerrain = activeTerrainDriver();
        long terrainGenAtShadowDecision = hasShadow ? activeTerrain.terrainResidencyGeneration() : -1L;
        long shadowCasterFingerprint = 0L;
        int activeShadowCasters = 0;
        if (hasShadow) {
            if (env.lane2() instanceof PackLane2Windows windows) {
                var fs = frameState();
                shadowCasterFingerprint = windows.computeShadowCasterFingerprint(
                        fs.gbufferModelViewInverse,
                        fs.cameraPosition.x, fs.cameraPosition.y, fs.cameraPosition.z);
                activeShadowCasters = windows.activeShadowCasterCount();
            }
            ShadowMapReuseController.Decision shadowDecision = shadowReuse.evaluate(
                    frameState(), activePackIdentity, pack.dimensionName(),
                    currentResizeGen, terrainDriver,
                    shadowCasterFingerprint, attachments.hasTerrainShadowSnapshot());
            shadowAction = shadowDecision.action();
            // FACET_FRAME_TAIL correlation seat: publish this frame's shadow decision so the
            // frame filing path can put it on the same line as the frame's fence wait. One
            // volatile store; the values are already computed for the frame's own control flow.
            org.soutalab.facet.vulkan.FrameTailTimings.noteShadowDecision(
                    switch (shadowAction) {
                        case FULL_RENDER -> org.soutalab.facet.vulkan.FrameTailTimings.SHADOW_REBUILT;
                        case FULL_REUSE -> org.soutalab.facet.vulkan.FrameTailTimings.SHADOW_REUSED;
                        case DYNAMIC_OVERLAY_UPDATE ->
                                org.soutalab.facet.vulkan.FrameTailTimings.SHADOW_PARTIAL;
                    });
            // q-0185 instrument gap: print shadow cache diagnostics on a fixed cadence
            // (first shadow frame, then every 300th).
            if (++shadowDecisionFrames % 300L == 1L
                    && (shadowDecisionFrames == 1L || org.soutalab.facet.vulkan.PeriodicLog.enabled())) {
                System.out.println("[Facet] FACET_SHADOW_CACHE shadowCache=["
                        + shadowReuse.diagnosticsSummary() + "]");
            }
        }
        boolean reuseShadowThisFrame = shadowAction == ShadowMapReuseController.Action.FULL_REUSE;
        boolean partialShadowOverlayThisFrame =
                shadowAction == ShadowMapReuseController.Action.DYNAMIC_OVERLAY_UPDATE;
        boolean rebaseShadowMatricesThisFrame = reuseShadowThisFrame || partialShadowOverlayThisFrame;
        // Custom images flagged clear=true start every frame at zero, not
        // just the resize frame: their storage writes would otherwise
        // accumulate across frames (shadow hunt H2-03). On shadow reuse frames,
        // skip ShadowPass-only clear=true images so cached voxel data survives.
        java.util.Set<String> skipCustomImageClears =
                reuseShadowThisFrame && shadowReusePreserveCustomImagesEnabled
                        ? shadowOnlyClearCustomImages : java.util.Set.of();
        customImages.clearFrameImages(cmd, skipCustomImageClears);
        attachments.beginFrame();
        // Reuse only the resources whose command-buffer slot the frame owner has waited.
        int slot = seatFrameSlot >= 0 ? java.util.Objects.checkIndex(seatFrameSlot, framesInFlight)
                : Math.floorMod(ctx.frameId(), framesInFlight);
        if (currentResizeGen != lastObservedResizeGeneration) {
            for (ProgramInfo info : programs.values()) {
                java.util.Arrays.fill(info.writtenBySlotSlice, false);
            }
            lastObservedResizeGeneration = currentResizeGen;
        }
        // The centre-depth value computation (ledger R-171): fold the sample
        // this slot's previous frame recorded into the frame state, under the
        // same slot discipline readBackTimings relies on - before the supply
        // below reads the state, so the freshest smoothed value reaches both
        // supply paths in this same frame.
        if (usesCenterDepthSmooth) {
            centerDepthSampler.pollSample(slot, frameState());
        }
        if (attachmentReadback != null) {
            // The readback probe's poll (debug instrument): prints the
            // regions this slot captured on its previous use and advances
            // the probe's frame window, under the same slot discipline.
            attachmentReadback.poll(slot);
        }
        // P1-3: centerDepthSmooth is supplied directly in the frame std140 UBO;
        // mirror the value for verify telemetry without any 1x1 texture transfer.
        textures.setCenterDepthSmooth(frameState().centerDepthSmooth);
        if (env.lane2() instanceof PackLane2Windows windows) {
            // The Lane 2 windows draw through this executor for this frame: the
            // per-slot window rings reset here, under the frames-in-flight discipline.
            // The uniform ring's demand is the sealed capture's own count: one
            // main-view draw per captured input, plus one shadow draw per caster
            // (BH10-4).
            int windowDrawDemand = 0;
            java.util.List<org.soutalab.facet.core.shader.Lane2CaptureLedger.Input> ledgerInputs =
                    windows.session().ledger().inputs();
            for (int inputIdx = 0; inputIdx < ledgerInputs.size(); inputIdx++) {
                var input = ledgerInputs.get(inputIdx);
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

            // D-5: last-wins over the plan's ShadowPasses, resolved at construction.
            PackExecutionPlan.OrderedPass.ShadowPass shadowPass = lastShadowPass;
            if (shadowPass != null) {
                shadowEntities = shadowPass.renderEntities();
                shadowBlockEntities = shadowPass.renderBlockEntities();
                // The entity shadow distance (issue #442): the plan's
                // multiplier resolved against the frame's base shadow
                // distance; negative leaves every caster ungated.
                shadowEntityCullDistance =
                        shadowPass.entityCullDistance(env.shadowDistance());
                shadowPlayer = shadowPass.renderPlayer();
            }
            // The main-window directives (clouds, particles.ordering) are cached
            // at executor construction from PackDirectives; bind the full window
            // policy in one call.
            windows.bind(this, slot, env, shadowEntities, shadowBlockEntities, shadowPlayer,
                    shadowEntityCullDistance, cloudsOff, particleOrdering,
                    pack.executionPlan().skyWeatherDirectives());
        }
        readBackTimings(slot);
        pipelines.noteFrame(ctx.frameId());

        // P0: pack uniforms for this frame (built-ins + custom), then the weather feed.
        // One write per stage slice: the matrix aliases are stage-relative (diagnosis
        // T0-4b), so the shadow and fullscreen stages bind their own slices, written here
        // before any pass records.
        org.soutalab.facet.vulkan.FramePassTimings.end("packExecHead");
        org.soutalab.facet.vulkan.FramePassTimings.begin("packUniforms");
        if (rebaseShadowMatricesThisFrame) {
            var frameState = frameState();
            savedShadowModelView.set(frameState.shadowModelView);
            savedShadowModelViewInverse.set(frameState.shadowModelViewInverse);
            savedShadowProjection.set(frameState.shadowProjection);
            savedShadowProjectionInverse.set(frameState.shadowProjectionInverse);
            shadowReuse.applyRebasedShadowMatrices(frameState);
        }
        try {
            // V040-FINAL-PLAN §2.2 P0: pack all built-in, custom, harvested, and weather
            // uniforms once per frame into the GBUFFER slice, then copy and patch only the
            // stage-relative matrix/vector fields for SHADOW and FULLSCREEN slices.
            java.lang.foreign.MemorySegment gbufferCpuSegment =
                    uniforms.stageSegment(slot, PackStageSlice.GBUFFER);
            // The state must be this recording's own: on the pack worker the live state
            // carries neither the rebased shadow matrices nor this frame's values.
            pack.terrainPrograms().updateFrameUniforms(
                    gbufferCpuSegment, ctx, PackStageSlice.GBUFFER, frameState());
            PackWeatherFeed.writeInto(pack.executionPlan().uniformLayout(), gbufferCpuSegment,
                    env.weather());
            uniforms.commitStageSlice(slot, PackStageSlice.GBUFFER);
            for (PackStageSlice slice : SLICES) {
                if (slice == PackStageSlice.GBUFFER) {
                    continue;
                }
                if (slice == PackStageSlice.SHADOW && !needsShadowUniformSlice) {
                    continue;
                }
                if (slice == PackStageSlice.FULLSCREEN && !needsFullscreenUniformSlice) {
                    continue;
                }
                java.lang.foreign.MemorySegment sliceCpuSegment = uniforms.stageSegment(slot, slice);
                pack.terrainPrograms().patchStageUniforms(
                        sliceCpuSegment, gbufferCpuSegment, ctx, slice, frameState());
                uniforms.commitStageSlice(slot, slice);
            }
        } finally {
            if (rebaseShadowMatricesThisFrame) {
                var frameState = frameState();
                frameState.shadowModelView.set(savedShadowModelView);
                frameState.shadowModelViewInverse.set(savedShadowModelViewInverse);
                frameState.shadowProjection.set(savedShadowProjection);
                frameState.shadowProjectionInverse.set(savedShadowProjectionInverse);
            }
        }

        org.soutalab.facet.vulkan.FramePassTimings.end("packUniforms");
        org.soutalab.facet.vulkan.FramePassTimings.begin("packPrepView");
        activeTerrain.prepareMainView(env.mainCamera(), env.mainFrustum(), ctx.frameId());
        computePackMainViewProj(frameState().gbufferProjection, frameState().gbufferModelView,
                packViewProjScratch, packViewProjArr);
        activeTerrain.prepareMainViewProj(packViewProjArr);
        org.soutalab.facet.core.lod.PackLodDriver activeLod = this.lodDriver;
        if (activeLod != null && activeLod.isLodActive()) {
            activeLod.prepareMainView(env.mainCamera(), env.mainFrustum(),
                    Math.max(2, Math.round(frameState().farPlane / 16.0f)), ctx.frameId());
        }
        // The descriptor snapshot supply (Wave 4 seat A): the pack path never reaches
        // the normal path's prepareFrame/recordPass supply seats, so the snapshot the
        // terrain vertex pull reads is supplied here, for this frame's seat slot,
        // before any terrain pass records.
        activeTerrain.supplyFrameDescriptors(slot);
        // P1-1 / R-369 (§2.2 P1 DualCull): dispatch GPU compute culling for main and
        // shadow views outside any rendering scope. When shadow is active and not reused,
        // prepare the shadow view up front and record both views in one DualCull batch
        // (1 reset barrier + concurrent compute dispatches + 1 indirect-ready barrier).
        if (hasShadow && shadowAction == ShadowMapReuseController.Action.FULL_RENDER) {
            activeTerrain.prepareShadowView(env.shadowCamera(), env.shadowFrustum(),
                    env.shadowDistance(), ctx.frameId());
            // D-5: every ShadowPass prepares, in plan order (resolved at construction).
            for (int shadowPassIdx = 0; shadowPassIdx < shadowPasses.size(); shadowPassIdx++) {
                var shadowPass = shadowPasses.get(shadowPassIdx);
                activeTerrain.prepareShadowDistanceGate(
                        shadowPass.terrainCullDistance(env.shadowDistance()));
                activeTerrain.prepareShadowCulling(shadowPass.culling());
            }
            activeTerrain.recordDualCullDispatch(cmd.address(), slot);
        } else {
            if (partialShadowOverlayThisFrame) {
                // Keep shadowPose synchronized with current camera origin for SHADOW_TRANSLUCENT
                // (which draws with rebased T_0 shadowModelView = M_0 * T(C_1 - C_0)), without
                // running shadow terrain GPU culling.
                activeTerrain.prepareShadowView(env.shadowCamera(), env.shadowFrustum(),
                        env.shadowDistance(), ctx.frameId());
            }
            activeTerrain.recordMainCullDispatch(cmd.address(), slot);
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("packPrepView");
        // GPU compute vertex repack for large Lane 2 draws (outside any render pass):
        // stages unique raw captured buffers and dispatches pack_vertex_repack.comp
        // once per frame with a single COMPUTE -> VERTEX_INPUT barrier.
        if (env.lane2() instanceof PackLane2Windows windows) {
            ensureGpuVertexRepack().prepareAndDispatch(cmd, slot, ctx.frameId(), windows.session(),
                    windowAttributesLookup, hasShadow && !reuseShadowThisFrame);
        }
        // Flush any deferred DEVICE_LOCAL persistent repack-cache uploads outside any render pass.
        if (repackCache != null) {
            repackCache.flushPendingUploads(cmd);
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
            activeTimingSlot = slot;
            pendingSpanCounts[slot] = 0;
        } else {
            activeTimingSlot = -1;
        }
        if (pipelineStatsPool != 0L) {
            vkCmdResetQueryPool(cmd, pipelineStatsPool,
                    slot * PACK_STATS_QUERIES_PER_SLOT, PACK_STATS_QUERIES_PER_SLOT);
            statsShadowRecorded[slot] = false;
            statsGbufRecorded[slot] = false;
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
        boolean attachmentReadbackRecorded = false;
        boolean seenDeferred = false;
        boolean lodComposedThisFrame = false;
        // Pack pipeline prewarm (q-facet-v040-1697): submit this frame's
        // fullscreen passes' base pipelines to the factory's background pool
        // before the loop starts recording, so their compiles overlap the
        // shadow/gbuffer work ahead of them. Passes the loop will divert to
        // the half-res path are skipped - their requests are built from the
        // half-res targets, not these.
        java.util.List<PackExecutionPlan.OrderedPass> prewarmPasses = pack.executionPlan().passes();
        for (int passIdx2 = 0; passIdx2 < prewarmPasses.size(); passIdx2++) {
            var pass = prewarmPasses.get(passIdx2);
            if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass begin) {
                prewarmFullscreenPipeline(passKey(begin.name()), begin.programOrNull(),
                        begin.outputTargets(), null);
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass shadowcomp) {
                prewarmFullscreenPipeline(passKey(shadowcomp.name()), shadowcomp.programOrNull(),
                        shadowcomp.outputTargets(), null);
            } else if (pass instanceof PackExecutionPlan.OrderedPass.PreparePass prepare) {
                prewarmFullscreenPipeline(passKey(prepare.name()), prepare.programOrNull(),
                        prepare.outputTargets(), prepare.blendSpec());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.DeferredPass deferred
                    && !shouldRunHalfRes(deferred.halfResPlan(), deferred.outputTargets())) {
                prewarmFullscreenPipeline(passKey(deferred.name()), deferred.programOrNull(),
                        deferred.outputTargets(), deferred.blendSpec());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.CompositePass composite
                    && !shouldRunHalfRes(composite.halfResPlan(), composite.outputTargets())) {
                prewarmFullscreenPipeline(passKey(composite.name()), composite.programOrNull(),
                        composite.outputTargets(), composite.blendSpec());
            }
        }
        List<PackExecutionPlan.OrderedPass> orderedPasses = pack.executionPlan().passes();
        for (int passIdx = 0; passIdx < orderedPasses.size(); passIdx++) {
            PackExecutionPlan.OrderedPass pass = orderedPasses.get(passIdx);
            if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass compute
                    && compute.stage() == PackExecutionPlan.OrderedPass.ComputeStage.SETUP
                    && !setupDue) {
                continue;
            }
            if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass && reuseShadowThisFrame) {
                // S-4: reuse the cached shadowtex0/shadowtex1/shadowcolor* from T_0;
                // account for Lane 2 shadow-eligible capture inputs so the ledger stays balanced.
                env.lane2().skipShadowForCacheReuse();
                continue;
            }
            // Lane 4 Tier 1 pack compose (DESIGN-LANE4 §3.2, D-L4-5):
            // runs immediately after the deferred passes finish and before translucent gbuffers /
            // composite0 / final, reading depthtex1 as occlusion mask and blending into colortex0.
            // Never writes depthtex0/1/2 and never joins the P2 shadow pass.
            if (!lodComposedThisFrame && activeLod != null && activeLod.isLodActive()
                    && ((seenDeferred && !(pass instanceof PackExecutionPlan.OrderedPass.DeferredPass))
                        || (!seenDeferred && (pass instanceof PackExecutionPlan.OrderedPass.CompositePass
                            || pass instanceof PackExecutionPlan.OrderedPass.FinalPass)))) {
                lodComposedThisFrame = true;
                int lodStart = writeTimestamp(cmd, slot);
                org.soutalab.facet.vulkan.FramePassTimings.begin("packExecLod");
                runLodTier1Compose(cmd, activeLod, seatFrameSlot, seatFrameId);
                org.soutalab.facet.vulkan.FramePassTimings.end("packExecLod");
                int lodEnd = writeTimestamp(cmd, slot);
                recordStageSpan("lodCompose", lodStart, lodEnd);
            }
            String stage = stageNameOf(pass);
            // The timing label is only consumed by the diagnostic skip check
            // above the steady state (and by recordStageSpan below, which
            // reuses this value): build it only when the skip set is armed,
            // otherwise recordStageSpan parks the pass reference and the
            // label (incl. composite/deferred/gbuffers prefixes) is resolved
            // once at readback (C8, prodwave29e).
            String label = diagnosticSkipStages.isEmpty() ? null : timingLabel(pass);
            if (label != null && shouldSkipStage(diagnosticSkipStages, stage, label, pass.name())) {
                if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass) {
                    env.lane2().skipShadowForCacheReuse();
                }
                continue;
            }
            PackFrameSink sink = this.activeFrameSink;
            PackCommandBatch.SpliceTarget spliceTarget = this.activeSpliceTarget;
            if (FULLSCREEN_CHAIN_CACHE_ENABLED
                    && (spliceTarget != null || sink != null)
                    && attachmentReadback == null
                    && diagnosticSkipStages.isEmpty()
                    && slot >= 0 && slot < framesInFlight
                    && isCacheableFullscreenPass(pass, swapchain)) {
                int endIdx = findCacheableFullscreenChainEnd(
                        orderedPasses, passIdx, swapchain,
                        !lodComposedThisFrame && activeLod != null && activeLod.isLodActive(),
                        seenDeferred);
                if (endIdx >= passIdx) {
                    VkCommandBuffer spliced = tryReplayOrRecordFullscreenChain(
                            cmd, sink, spliceTarget, orderedPasses, passIdx, endIdx, slot, env, swapchain,
                            stagesRan);
                    if (spliced != null) {
                        cmd = spliced;
                        if (lastChainSeenDeferred) {
                            seenDeferred = true;
                        }
                        if (lastChainFinalDrawn) {
                            finalDrawn = true;
                        }
                        skippedFinalPasses += lastChainSkippedFinal;
                        passIdx = endIdx;
                        continue;
                    }
                }
            }
            stagesRan.add(stage);
            int stageStartQuery = writeTimestamp(cmd, slot);
            String packExecKind = packExecKindBracket(pass);
            org.soutalab.facet.vulkan.FramePassTimings.begin(packExecKind);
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
                if (pipelineStatsPool != 0L) {
                    vkCmdBeginQuery(cmd, pipelineStatsPool, slot * PACK_STATS_QUERIES_PER_SLOT, 0);
                }
                if (partialShadowOverlayThisFrame) {
                    runShadowDynamicOverlayStage(cmd, shadow, slot, env, seatFrameId, seatFrameSlot);
                    shadowReuse.recordDynamicOverlayRendered(shadowCasterFingerprint);
                } else {
                    boolean captureTerrainSnapshot = shadowReuse.isPackCompatible()
                            && shadowCacheEnabled;
                    // Harvest B3: while the rebuild budget is on, the shadow stage's CPU
                    // record time is the budget's adaptation signal (the 0.3 budget read
                    // its rebuilds the same way, off the record call itself).
                    long shadowStageStarted = ShadowMapReuseController.isRebuildBudgetEnabled()
                            ? System.nanoTime() : 0L;
                    runShadowStage(cmd, shadow, slot, env, seatFrameId, seatFrameSlot,
                            captureTerrainSnapshot, activeShadowCasters);
                    if (shadowStageStarted != 0L) {
                        shadowReuse.noteShadowStageCpuNanos(System.nanoTime() - shadowStageStarted);
                    }
                    shadowReuse.recordShadowRendered(frameState(), activePackIdentity,
                            pack.dimensionName(), currentResizeGen, terrainGenAtShadowDecision,
                            shadowCasterFingerprint);
                }
                if (pipelineStatsPool != 0L) {
                    vkCmdEndQuery(cmd, pipelineStatsPool, slot * PACK_STATS_QUERIES_PER_SLOT);
                    statsShadowRecorded[slot] = true;
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass begin) {
                runFullscreenPass(cmd, passKey(begin.name()), begin.programOrNull(),
                        begin.inputTargets(), begin.outputTargets(), begin.barrier(),
                        slot, env, null, begin.flipTargets(), null, begin.viewport(), null,
                        begin.deadOutputs());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass shadowcomp) {
                runFullscreenPass(cmd, passKey(shadowcomp.name()), shadowcomp.programOrNull(),
                        shadowcomp.inputTargets(), shadowcomp.outputTargets(), shadowcomp.barrier(),
                        slot, env, null, shadowcomp.flipTargets(), null, shadowcomp.viewport(), null,
                        shadowcomp.deadOutputs());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.PreparePass prepare) {
                runFullscreenPass(cmd, passKey(prepare.name()), prepare.programOrNull(),
                        prepare.inputTargets(), prepare.outputTargets(), prepare.barrier(),
                        slot, env, null, prepare.flipTargets(), prepare.blendSpec(),
                        prepare.viewport(), null, prepare.deadOutputs());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.GBufferPass gbuffer) {
                // One statistics query per slot, reset once at the frame head, but two
                // gbuffer passes per frame (opaque + translucent): beginning the same
                // query for the second pass is VUID-vkCmdBeginQuery-None-00807 (query
                // not reset between uses, issue #1606). The first pass records the
                // statistics; the second runs unmeasured.
                boolean recordGbufStats = pipelineStatsPool != 0L && !statsGbufRecorded[slot];
                if (recordGbufStats) {
                    vkCmdBeginQuery(cmd, pipelineStatsPool, slot * PACK_STATS_QUERIES_PER_SLOT + 1, 0);
                }
                runGBufferStage(cmd, gbuffer, slot, env, seatFrameId, seatFrameSlot);
                if (attachmentReadback != null && !gbuffer.translucent()) {
                    // The probe's gbuffers-terrain exit seat (issue #1879):
                    // the opaque half has just written the G-buffer targets,
                    // before the depth snapshot and any deferred pass reads
                    // or flips them. colortex2 (gnormal) read here separates
                    // "the gbuffers stage never wrote it" from "deferred1
                    // sampled a different image than the one written".
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.GBUFFERS_TERRAIN_EXIT, slot, ctx.frameId());
                }
                if (recordGbufStats) {
                    vkCmdEndQuery(cmd, pipelineStatsPool, slot * PACK_STATS_QUERIES_PER_SLOT + 1);
                    statsGbufRecorded[slot] = true;
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.DepthCopyPass copy) {
                applyBarrier(cmd, copy.barrier());
                if ("depthtex0".equals(copy.sourceTarget())
                        && "depthtex1".equals(copy.destinationTarget())
                        && attachments.hasDistinctDepthtex2()) {
                    // R-333 Plan D + §2.2 P3/P4: snapshot opaque-only depth into both
                    // depthtex1 and depthtex2 under a single vkCmdPipelineBarrier2 so
                    // HandPass can echo hand depth into depthtex1 without altering depthtex2.
                    attachments.copyReadToWrites(cmd, "depthtex0", DEPTHTEX1_AND_DEPTHTEX2);
                } else {
                    attachments.copyReadToWrite(cmd, copy.sourceTarget(), copy.destinationTarget());
                }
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
                seenDeferred = true;
                runFullscreenPass(cmd, passKey(deferred.name()), deferred.programOrNull(),
                        deferred.inputTargets(), deferred.outputTargets(), deferred.barrier(),
                        slot, env, null, deferred.flipTargets(), deferred.blendSpec(),
                        deferred.viewport(), deferred.halfResPlan(), deferred.deadOutputs());
                if (attachmentReadback != null) {
                    // The probe's deferred exit seat (issue #1879): the
                    // deferred pass's own output (colortex0 for deferred1)
                    // as that pass left it, before the translucent half,
                    // the hand and the composite head can touch it.
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.DEFERRED_EXIT, slot, ctx.frameId());
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.CompositePass composite) {
                if (!attachmentReadbackRecorded && attachmentReadback != null) {
                    // The probe's composite-head seat: the configured
                    // targets as the composite programs are about to read
                    // them.
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD, slot, ctx.frameId());
                    attachmentReadbackRecorded = true;
                }
                runFullscreenPass(cmd, passKey(composite.name()), composite.programOrNull(),
                        composite.inputTargets(), composite.outputTargets(), composite.barrier(),
                        slot, env, null, composite.flipTargets(), composite.blendSpec(),
                        composite.viewport(), composite.halfResPlan(), composite.deadOutputs());
            } else if (pass instanceof PackExecutionPlan.OrderedPass.FinalPass finalPass) {
                if (!attachmentReadbackRecorded && attachmentReadback != null) {
                    attachmentReadback.capturePoint(cmd, attachments,
                            PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD, slot, ctx.frameId());
                    attachmentReadbackRecorded = true;
                }
                if (swapchain == null) {
                    skippedFinalPasses++;
                } else if (runFullscreenPass(cmd, passKey(finalPass.name()),
                        finalPass.programOrNull(),
                        finalPass.inputTargets(), List.of(), finalPass.barrier(),
                        slot, env, swapchain, List.of(), finalPass.blendSpec(),
                        finalPass.viewport(), null, List.of())) {
                    finalDrawn = true;
                } else {
                    // The stage was reached but its program is absent: the final write
                    // did not happen, which the Q-B promotion contract must see as a
                    // skip, not as a completion (Sol ruling: promotion only when the
                    // final was actually drawn).
                    skippedFinalPasses++;
                }
            }
            org.soutalab.facet.vulkan.FramePassTimings.end(packExecKind);
            int stageEndQuery = writeTimestamp(cmd, slot);
            if (stageStartQuery >= 0 && stageEndQuery >= 0) {
                if (label != null) {
                    // Already built for the diagnostic skip check above; reuse it.
                    recordStageSpan(label, stageStartQuery, stageEndQuery);
                } else {
                    // C8: park the pass reference; timingLabel(pass) is resolved
                    // once at readback instead of concatenating per pass per frame.
                    recordStageSpan(pass, stageStartQuery, stageEndQuery);
                }
            }
        }
        // Nothing pending may outlive the pass list (P0-1): the probes and
        // the Lane 2 tail below record their own commands, and a barrier
        // left accumulated would land in the NEXT frame's command buffer,
        // ahead of uses it was never ordered against.
        org.soutalab.facet.vulkan.FramePassTimings.begin("packExecTail");
        attachments.flushBarriers(cmd);
        if (setupRanThisFrame) {
            // The frame recorded through its setup passes: setup is done at
            // this extent until the extent changes. A frame that threw out of
            // the pass loop never reaches here, so a failed setup stays due.
            setupDispatched = true;
            setupExtentWidth = lastViewWidth;
            setupExtentHeight = lastViewHeight;
        }
        // Next-frame consumers (centerDepthSmooth readback + Hi-Z pyramid) read
        // depthtex0 (immutable after HandPass) at the frame tail after FinalPass,
        // eliminating the Graphics->Transfer->Compute->Graphics stall ahead of
        // composite0 while keeping the `hiz` timestamp span isolated.
        if (diagnosticSkipStages.isEmpty() || !shouldSkipStage(diagnosticSkipStages, "hiz", "hiz", "hiz")) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("packExecHiz");
            int hizStartQuery = writeTimestamp(cmd, slot);
            if (usesCenterDepthSmooth) {
                centerDepthSampler.recordSample(cmd, attachments, slot);
            }
            var hiZCam = frameState().cameraPosition;
            currentFrameHiZStaticEligible = reuseShadowThisFrame;
            currentFrameHiZTerrainGen = activeTerrainDriver().terrainResidencyGeneration();
            currentFrameHiZShadowFingerprint = shadowCasterFingerprint;
            currentFrameHiZResizeGen = currentResizeGen;
            currentFrameHiZDimension = pack.dimensionName();
            currentFrameHiZCamX = hiZCam.x;
            currentFrameHiZCamY = hiZCam.y;
            currentFrameHiZCamZ = hiZCam.z;
            recordPackHiZFromDepth(cmd, slot);
            attachments.flushBarriers(cmd);
            int hizEndQuery = writeTimestamp(cmd, slot);
            if (hizStartQuery >= 0 && hizEndQuery >= 0) {
                recordStageSpan("hiz", hizStartQuery, hizEndQuery);
            }
            org.soutalab.facet.vulkan.FramePassTimings.end("packExecHiz");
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
        cachedEnvTextureOwner = null;
        if (finalDrawn) {
            // #1542: When held Lane 3 DirectGL draws (e.g. GVCR2 / Flan's Mod vehicles)
            // will settle onto the main target right after recordFrame() returns, seed
            // the main depth buffer from the pack's hand-free opaque world depth so
            // vehicles depth-test against foreground leaves/terrain instead of depth=1.0.
            // P-4: when an immutable PackDepthSeedSnapshot is active (worker mode), read
            // exclusively from the snapshot instead of polling live FrameCoordinator static state.
            PackDepthSeedSnapshot depthSeedSnap = this.activeDepthSeedSnapshot;
            boolean needDepthSeed = depthSeedSnap != null
                    ? depthSeedSnap.needed()
                    : FrameCoordinator.hasHeldLane3EntriesAny();
            if (needDepthSeed) {
                recordPackDepthSeedToMainTarget(cmd, slot, depthSeedSnap);
            }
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
        activeTimingSlot = -1;
        boolean finalSkipped = skippedFinalPasses > skippedFinalBefore;
        PackFrameCorrespondence.notePackFrame(ctx.frameId(), stagesRan, finalSkipped);
        // The explicit form (Sol ruling): the final stage's own pass reports whether
        // its draw was recorded. A plan without a final stage, a missing swapchain
        // target and a missing final program all leave this false.
        lastFinalCompleted = finalDrawn;
        maybeLogU2StampSummary();
        org.soutalab.facet.vulkan.FramePassTimings.end("packExecTail");
        return true;
    }

    /**
     * Emits the periodic FACET_U2_STAMP telemetry line on the same cadence as
     * FACET_SHADOW_CACHE (frame 1, then every 300th frame). Read-only telemetry;
     * does not alter rendering or presentation paths.
     */
    private void maybeLogU2StampSummary() {
        if (++u2StampLogFrames % U2_STAMP_LOG_CADENCE_FRAMES == 1L
                && (u2StampLogFrames == 1L || org.soutalab.facet.vulkan.PeriodicLog.enabled())) {
            System.out.println(formatU2StampSummary(
                    u2StampHits, u2StampMisses, u2StampUncacheable, u2StampLogFrames));
            System.out.println(formatGraphVariantSummary(
                    graphHits, graphBuilds, graphSeatDrops, graphPoolRetires,
                    graphRetireChecks, graphRetireHits, graphPhaseOverflowSeats,
                    graphBudgetMisses));
        }
    }

    static String formatU2StampSummary(long hits, long misses, long uncacheable, long frames) {
        long total = hits + misses;
        double hitPct = total > 0L ? (hits * 100.0) / total : 0.0;
        return String.format(java.util.Locale.ROOT,
                "[Facet] FACET_U2_STAMP hits=%d misses=%d hitRate=%.1f%% uncacheable=%d frames=%d",
                hits, misses, hitPct, uncacheable, frames);
    }

    /**
     * The H3 compiled-graph census (NEON-FINALFORM 問4-H3): how often the
     * graph served a bind, how often it rebuilt, and - the seat this lane
     * exists to close - how often a retirement forced a whole-pool retire.
     * A healthy steady state has poolRetires flat while retireChecks grow.
     * budgetMisses (q-0978) counts the binds whose realised phase found
     * their seat's variant budget spent and rode the legacy path alone;
     * phaseOverflowSeats stays on the line for parser compatibility and
     * is always 0 since the phase cap was abolished.
     */
    static String formatGraphVariantSummary(long hits, long builds, long seatDrops,
                                            long poolRetires, long retireChecks,
                                            long retireHits, int phaseOverflowSeats,
                                            long budgetMisses) {
        return String.format(java.util.Locale.ROOT,
                "[Facet] FACET_GRAPH_VARIANT hits=%d builds=%d seatDrops=%d poolRetires=%d"
                        + " retireChecks=%d retireHits=%d phaseOverflowSeats=%d budgetMisses=%d",
                hits, builds, seatDrops, poolRetires, retireChecks, retireHits,
                phaseOverflowSeats, budgetMisses);
    }

    /**
     * The registration-time graph census line (q-0976, form per the
     * H3-cap ruling q-0978): the registered program count, the total seat
     * count, the widest ping-pong selection maxK, how many programs the
     * abolished H3 phase cap would have excluded (kGt4: k &gt;= 5), the
     * full k distribution as {@code <k>x<count>} entries in ascending k,
     * and the would-be-excluded programs as {@code <name>:<k>} entries in
     * registration order (empty when none). One line per pack load, so a
     * single leg run identifies every program the old cap dropped and its
     * k. Read-only telemetry; does not alter rendering or presentation
     * paths.
     */
    static String formatGraphCensusSummary(int programs, int seats, int maxK, int kGt4,
                                           String dist, String kGt4Programs) {
        return String.format(java.util.Locale.ROOT,
                "[Facet] FACET_GRAPH_CENSUS programs=%d seats=%d maxK=%d kGt4=%d"
                        + " dist=%s kGt4Programs=%s",
                programs, seats, maxK, kGt4, dist, kGt4Programs);
    }

    /**
     * Emits the FACET_GRAPH_CENSUS line, once at registration after every
     * program's ping-pong read shape is fixed.
     */
    private void logGraphRegistrationCensus() {
        java.util.TreeMap<Integer, Integer> byK = new java.util.TreeMap<>();
        StringBuilder gt4 = new StringBuilder();
        int maxK = 0;
        int kGt4 = 0;
        for (Map.Entry<String, ProgramInfo> entry : programs.entrySet()) {
            int k = entry.getValue().pingPongReadTargetCount;
            byK.merge(k, 1, Integer::sum);
            if (k > maxK) {
                maxK = k;
            }
            if (k >= 5) {
                kGt4++;
                if (gt4.length() > 0) {
                    gt4.append(',');
                }
                gt4.append(entry.getKey()).append(':').append(k);
            }
        }
        StringBuilder dist = new StringBuilder();
        for (Map.Entry<Integer, Integer> e : byK.entrySet()) {
            if (dist.length() > 0) {
                dist.append(',');
            }
            dist.append(e.getKey().intValue()).append('x').append(e.getValue().intValue());
        }
        int seats = programs.size() * this.framesInFlight * SLICE_COUNT;
        System.out.println(formatGraphCensusSummary(
                programs.size(), seats, maxK, kGt4,
                dist.toString(), gt4.toString()));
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
    /**
     * The targets {@link #applyFinalPoison} renders into: the swapchain's colour
     * views re-declared with a CLEAR load op, and its depth view re-declared
     * LOAD when it is not already. Pure function of the input record, extracted
     * so the shape is testable without a device. The colour list is built into a
     * plain array and finished through
     * {@link ActiveRenderTargets#immutableColorList} (#1822): the previous
     * {@code ArrayList} plus the record constructor's defensive
     * {@code List.copyOf} paid a list object and two backing arrays per poison
     * application; the trusted array is the list's only backing store.
     */
    static ActiveRenderTargets finalPoisonTargets(ActiveRenderTargets swapchain) {
        int count = swapchain.colorAttachments().size();
        ActiveRenderTargets.RenderTargetView[] views =
                new ActiveRenderTargets.RenderTargetView[count];
        for (int i = 0; i < count; i++) {
            ActiveRenderTargets.RenderTargetView view = swapchain.colorAttachments().get(i);
            views[i] = new ActiveRenderTargets.RenderTargetView(
                    view.imageViewHandle(), view.format(),
                    ActiveRenderTargets.LoadOp.CLEAR, view.storeOp());
        }
        ActiveRenderTargets.RenderTargetView depth = swapchain.depthAttachment();
        if (depth != null && depth.loadOp() != ActiveRenderTargets.LoadOp.LOAD) {
            depth = new ActiveRenderTargets.RenderTargetView(
                    depth.imageViewHandle(), depth.format(),
                    ActiveRenderTargets.LoadOp.LOAD, depth.storeOp());
        }
        return new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(views, count),
                depth, swapchain.width(), swapchain.height());
    }

    private void applyFinalPoison(VkCommandBuffer cmd, ActiveRenderTargets swapchain,
                                  PackFinalPoison.Spec poison) {
        float[][] clearColors = new float[swapchain.colorAttachments().size()][];
        for (int i = 0; i < clearColors.length; i++) {
            clearColors[i] = poison.rgba();
        }
        ActiveRenderTargets targets = finalPoisonTargets(swapchain);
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

    /**
     * The packExec per-kind bracket for one pass of the frame loop: fullscreen-shaped
     * passes (begin / prepare / shadowcomp / deferred / composite / final) share
     * {@code packExecFullscreen}; the terrain and compute kinds keep their own names.
     * The returned names are string literals so the timings' identity cache hits.
     */
    private static String packExecKindBracket(PackExecutionPlan.OrderedPass pass) {
        if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass) {
            return "packExecCompute";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass) {
            return "packExecShadow";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.GBufferPass) {
            return "packExecGbuffers";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.DepthCopyPass) {
            return "packExecCopy";
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.HandPass) {
            return "packExecHand";
        }
        return "packExecFullscreen";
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
                                  long seatFrameId, int seatFrameSlot,
                                  boolean captureTerrainSnapshot, int activeShadowCasters) {
        applyBarrier(cmd, pass.barrier());
        for (int inputIdx = 0; inputIdx < pass.inputTargets().size(); inputIdx++) {
            var input = pass.inputTargets().get(inputIdx);
            attachments.transitionReadToSampled(cmd, input);
        }
        // Every attachment the stage's programs bind is transitioned here, ahead
        // of any rendering scope: descriptor resolution itself records no
        // transitions, so a storage-bound target reaches its GENERAL layout
        // here or nowhere (the renderpass-barrier seat).
        for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
            var kind = pass.terrainKinds().get(kindIdx);
            transitionProgramInputs(cmd, terrainKey(kind));
            transitionProgramInputs(cmd, terrainGeneralKey(kind));
        }
        for (int outputIdx = 0; outputIdx < pass.outputTargets().size(); outputIdx++) {
            var output = pass.outputTargets().get(outputIdx);
            attachments.transitionWriteToAttachment(cmd, output);
        }
        ActiveRenderTargets clear = attachments.activeTargets(pass.outputTargets(), true);
        // P-1 (PRODPACK-2026-12-07): the load variant is derived from the clear
        // variant instead of a second activeTargets build. The clear=false build
        // differs only in that every view's loadOp is LOAD: it consumes no
        // clearArmed (consumption is gated on clear=true) and its only other
        // side effect is the idempotent mipDirty re-mark, so deriving by
        // rewriting loadOps is semantically identical and saves one targets-map
        // walk plus one ActiveRenderTargets allocation per shadow stage.
        ActiveRenderTargets load = PackAttachments.deriveLoadVariant(clear);
        if (shadowDeadMrtElisionEnabled && !unreadShadowColorTargets.isEmpty()) {
            clear = PackAttachments.discardUnusedColorAttachments(
                    clear, pass.outputTargets(), unreadShadowColorTargets);
            load = PackAttachments.discardUnusedColorAttachments(
                    load, pass.outputTargets(), unreadShadowColorTargets);
        }
        terrainScopeColorFormats = scopeColorFormatsOf(clear);
        Lane1CommandStream stream = newLane1Stream(cmd, pass.outputTargets(), slot, env,
                seatFrameId, seatFrameSlot, PackStageSlice.SHADOW, clear.width(), clear.height());
        // One rendering scope per snapshot segment (P0-3): the opaque
        // casters - the opaque terrain kinds and the shadow window's opaque
        // phase - draw in the first scope, which carries the stage clear;
        // the shadowtex1 snapshot copies between the scopes (a copy cannot
        // sit inside a scope); the translucent casters - the window's
        // translucent phase and the translucent kind - draw in the second.
        // PR-A: when zero translucent shadow casters exist this frame (neither
        // SHADOW_TRANSLUCENT terrain sections nor Lane 2 translucent shadow
        // draws), skip snapshotShadowDepth (16 MB copy + HTILE decompress) and
        // the 2nd rendering scope, and alias shadowtex1 reads to shadowtex0.
        boolean hasTranslucentTerrainKind =
                pass.terrainKinds().contains(TerrainPassKind.SHADOW_TRANSLUCENT)
                        && pack.terrainPrograms().programOrNull(TerrainPassKind.SHADOW_TRANSLUCENT) != null;
        boolean hasTranslucentShadowWork = !shadowZeroTranslucentSkipEnabled
                || (hasTranslucentTerrainKind && activeTerrainDriver().hasShadowTranslucentSections())
                || env.lane2().hasTranslucentShadowDraws();
        boolean hasShadowTex1 = attachments.has("shadowtex1");
        boolean needsShadowDepthSnapshot = hasShadowTex1 && hasTranslucentShadowWork;
        attachments.setShadowTex1AliasedToShadowTex0(hasShadowTex1 && !hasTranslucentShadowWork);
        boolean splitForTerrainSnapshot = captureTerrainSnapshot
                && (activeShadowCasters > 0 || hasTranslucentTerrainKind);
        attachments.flushBarriers(cmd);
        stream.beginRendering(clear);
        boolean inScope = true;
        try {
            for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
                var kind = pass.terrainKinds().get(kindIdx);
                if (kind == TerrainPassKind.SHADOW_TRANSLUCENT) {
                    continue;
                }
                var program = pack.terrainPrograms().programOrNull(kind);
                if (program != null) {
                    activeTerrainDriver().recordTerrainDrawsInScope(stream, kind, program);
                }
            }
            if (splitForTerrainSnapshot) {
                // S-4 layered cache: snapshot pure static opaque terrain shadow targets
                // before dynamic casters draw so subsequent entity-only updates can restore
                // this snapshot via vkCmdCopyImage and skip opaque terrain entirely.
                stream.endRendering();
                inScope = false;
                attachments.snapshotStaticTerrainShadow(cmd, pass.outputTargets(), true);
                attachments.flushBarriers(cmd);
                stream.beginRendering(load);
                inScope = true;
            }
            drawShadowWindow(cmd, load, slot, env, pass, false);
            if (needsShadowDepthSnapshot) {
                stream.endRendering();
                inScope = false;
                snapshotShadowDepth(cmd);
                attachments.flushBarriers(cmd);
                stream.beginRendering(load);
                inScope = true;
            }
            drawShadowWindow(cmd, load, slot, env, pass, true);
            for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
                var kind = pass.terrainKinds().get(kindIdx);
                if (kind != TerrainPassKind.SHADOW_TRANSLUCENT) {
                    continue;
                }
                var program = pack.terrainPrograms().programOrNull(kind);
                if (program != null) {
                    activeTerrainDriver().recordTerrainDrawsInScope(stream, kind, program);
                }
            }
        } finally {
            if (inScope) {
                stream.endRendering();
            }
        }
        if (captureTerrainSnapshot && !splitForTerrainSnapshot) {
            // No dynamic casters or translucent terrain ran: shadowtex0/shadowcolor* already
            // hold pure static terrain, so snapshot once after the scope with zero extra split.
            attachments.snapshotStaticTerrainShadow(cmd, pass.outputTargets(), false);
        }
    }

    /**
     * S-4 partial layered shadow update ({@link ShadowMapReuseController.Action#DYNAMIC_OVERLAY_UPDATE}):
     * restores the snapshotted static terrain shadow map into {@code shadowtex0}/{@code shadowcolor*},
     * skips all opaque terrain culling and draws, and renders only dynamic Lane 2 casters +
     * {@code shadowtex1} snapshot + translucent shadow casters.
     */
    private void runShadowDynamicOverlayStage(VkCommandBuffer cmd,
                                              PackExecutionPlan.OrderedPass.ShadowPass pass,
                                              int slot, PackFrameEnvironment env,
                                              long seatFrameId, int seatFrameSlot) {
        applyBarrier(cmd, pass.barrier());
        for (int inputIdx = 0; inputIdx < pass.inputTargets().size(); inputIdx++) {
            var input = pass.inputTargets().get(inputIdx);
            attachments.transitionReadToSampled(cmd, input);
        }
        if (pass.terrainKinds().contains(TerrainPassKind.SHADOW_TRANSLUCENT)) {
            transitionProgramInputs(cmd, terrainKey(TerrainPassKind.SHADOW_TRANSLUCENT));
            transitionProgramInputs(cmd, terrainGeneralKey(TerrainPassKind.SHADOW_TRANSLUCENT));
        }
        attachments.restoreStaticTerrainShadow(cmd, pass.outputTargets());
        ActiveRenderTargets load = attachments.activeTargets(pass.outputTargets(), false);
        Lane1CommandStream stream = newLane1Stream(cmd, pass.outputTargets(), slot, env,
                seatFrameId, seatFrameSlot, PackStageSlice.SHADOW, load.width(), load.height());
        boolean hasTranslucentTerrainKind =
                pass.terrainKinds().contains(TerrainPassKind.SHADOW_TRANSLUCENT)
                        && pack.terrainPrograms().programOrNull(TerrainPassKind.SHADOW_TRANSLUCENT) != null;
        boolean hasTranslucentShadowWork = !shadowZeroTranslucentSkipEnabled
                || (hasTranslucentTerrainKind && activeTerrainDriver().hasShadowTranslucentSections())
                || env.lane2().hasTranslucentShadowDraws();
        boolean hasShadowTex1 = attachments.has("shadowtex1");
        boolean needsShadowDepthSnapshot = hasShadowTex1 && hasTranslucentShadowWork;
        attachments.setShadowTex1AliasedToShadowTex0(hasShadowTex1 && !hasTranslucentShadowWork);
        attachments.flushBarriers(cmd);
        stream.beginRendering(load);
        boolean inScope = true;
        try {
            drawShadowWindow(cmd, load, slot, env, pass, false);
            if (hasTranslucentShadowWork) {
                if (needsShadowDepthSnapshot) {
                    stream.endRendering();
                    inScope = false;
                    snapshotShadowDepth(cmd);
                    attachments.flushBarriers(cmd);
                    stream.beginRendering(load);
                    inScope = true;
                }
                drawShadowWindow(cmd, load, slot, env, pass, true);
                for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
                    var kind = pass.terrainKinds().get(kindIdx);
                    if (kind != TerrainPassKind.SHADOW_TRANSLUCENT) {
                        continue;
                    }
                    var program = pack.terrainPrograms().programOrNull(kind);
                    if (program != null) {
                        activeTerrainDriver().recordTerrainDrawsInScope(stream, kind, program);
                    }
                }
            } else {
                // Keep Lane2CaptureLedger balanced for any translucent shadow
                // inputs that were skipped by directive or distance culling.
                env.lane2().consumeSkippedTranslucentShadowDraws();
            }
        } finally {
            if (inScope) {
                stream.endRendering();
            }
        }
    }

    // The PR-A shadow kill switches (facet.vulkan.shadowZeroTranslucentSkip /
    // shadowDeadMrtElision / shadowReusePreserveCustomImages) are read from the
    // constructor-resolved fields above since C-4; see the field block comment.

    /** Whether {@code programKey} belongs to {@code ShadowPass} (terrain or Lane 2 shadow catalog). */
    static boolean isShadowPassProgramKey(String programKey) {
        if (programKey == null) {
            return false;
        }
        return programKey.startsWith("terrain:SHADOW_")
                || "shadow".equals(programKey)
                || "shadow_water".equals(programKey);
    }

    /**
     * PR-A: identifies {@code clear=true} custom images that are bound as
     * {@code STORAGE_IMAGE} exclusively by {@code ShadowPass} programs (never by
     * any non-shadow pass). On shadow reuse frames, skipping their per-frame clear
     * preserves the cached shadow-stage writes (e.g. Complementary's {@code voxel_img})
     * for downstream {@code shadowcomp.csh} floodfill.
     */
    static java.util.Set<String> findShadowOnlyClearCustomImages(
            List<PackExecutionPlan.CustomImageSpec> customImageSpecs,
            Map<String, List<org.soutalab.facet.shader.compiler.NamedDescriptorBinding>> namedBindings) {
        if (customImageSpecs == null || customImageSpecs.isEmpty()
                || namedBindings == null || namedBindings.isEmpty()) {
            return java.util.Set.of();
        }
        Map<String, String> aliasToClearImageName = new LinkedHashMap<>();
        for (PackExecutionPlan.CustomImageSpec spec : customImageSpecs) {
            if (spec == null || !spec.clear()) {
                continue;
            }
            aliasToClearImageName.put(
                    org.soutalab.facet.core.shader.PackImageNames.canonical(spec.name()),
                    spec.name());
            if (spec.samplerName() != null) {
                aliasToClearImageName.put(
                        org.soutalab.facet.core.shader.PackImageNames.canonical(spec.samplerName()),
                        spec.name());
            }
        }
        if (aliasToClearImageName.isEmpty()) {
            return java.util.Set.of();
        }
        java.util.Set<String> writtenByShadow = new java.util.LinkedHashSet<>();
        java.util.Set<String> writtenByNonShadow = new java.util.LinkedHashSet<>();
        for (Map.Entry<String, List<org.soutalab.facet.shader.compiler.NamedDescriptorBinding>> entry
                : namedBindings.entrySet()) {
            List<org.soutalab.facet.shader.compiler.NamedDescriptorBinding> bindings = entry.getValue();
            if (bindings == null) {
                continue;
            }
            boolean isShadow = isShadowPassProgramKey(entry.getKey());
            for (org.soutalab.facet.shader.compiler.NamedDescriptorBinding binding : bindings) {
                if (binding == null
                        || binding.kind() != DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                    continue;
                }
                String canonical = org.soutalab.facet.core.shader.PackImageNames.canonical(binding.name());
                String imageName = aliasToClearImageName.get(canonical);
                if (imageName != null) {
                    if (isShadow) {
                        writtenByShadow.add(imageName);
                    } else {
                        writtenByNonShadow.add(imageName);
                    }
                }
            }
        }
        writtenByShadow.removeAll(writtenByNonShadow);
        return writtenByShadow.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(writtenByShadow);
    }

    /**
     * PR-A: identifies {@code shadowcolor*} targets in {@code ShadowPass.outputTargets()}
     * that are never referenced (sampled or storage-bound) by any shader in the pack and
     * never flipped by {@code shadowcomp}. Only provably pack-wide unread targets enter
     * this set; any {@code shadowcolor*} read anywhere downstream stays untouched.
     */
    static java.util.Set<String> findUnreadShadowColorTargets(
            PackExecutionPlan plan,
            Map<String, List<org.soutalab.facet.shader.compiler.NamedDescriptorBinding>> namedBindings) {
        if (plan == null) {
            return java.util.Set.of();
        }
        java.util.Set<String> shadowColors = new java.util.LinkedHashSet<>();
        java.util.Set<String> referenced = new java.util.LinkedHashSet<>();
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass sp) {
                for (String out : sp.outputTargets()) {
                    if (out != null && out.startsWith("shadowcolor")) {
                        shadowColors.add(out);
                    }
                }
            } else if (pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass scp) {
                referenced.addAll(scp.flipTargets());
            }
        }
        if (shadowColors.isEmpty()) {
            return java.util.Set.of();
        }
        if (namedBindings != null) {
            for (List<org.soutalab.facet.shader.compiler.NamedDescriptorBinding> bindings
                    : namedBindings.values()) {
                if (bindings == null) {
                    continue;
                }
                for (org.soutalab.facet.shader.compiler.NamedDescriptorBinding binding : bindings) {
                    if (binding == null) {
                        continue;
                    }
                    String target = org.soutalab.facet.core.shader.PackImageNames.canonical(binding.name());
                    if (target != null && target.startsWith("shadowcolor")) {
                        referenced.add(target);
                    }
                }
            }
        }
        shadowColors.removeAll(referenced);
        return shadowColors.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(shadowColors);
    }

    private void snapshotShadowDepth(VkCommandBuffer cmd) {
        if (attachments.has("shadowtex1")) {
            attachments.copyReadToWrite(cmd, "shadowtex0", "shadowtex1");
            attachments.transitionWriteToAttachment(cmd, "shadowtex0");
            attachments.transitionReadToSampled(cmd, "shadowtex1");
        }
    }

    /**
     * The shadow window's draw, inside the caller's segment scope (P0-3):
     * the block-entity gather (opaque phase only) and the Lane 2 shadow
     * draw. The window's two phases keep their seats around the shadowtex1
     * snapshot (BH10-3) - the opaque casters draw, the snapshot copies
     * shadowtex0 into shadowtex1, and only then do the translucent casters
     * draw, so their depth cannot reach shadowtex1. The targets argument
     * only shapes the stage target's pipelines; the scope's own targets
     * govern the attachments, so both phases pass the load set.
     */
    private void drawShadowWindow(VkCommandBuffer cmd, ActiveRenderTargets targets,
                                  int slot, PackFrameEnvironment env,
                                  PackExecutionPlan.OrderedPass.ShadowPass pass,
                                  boolean translucentPhase) {
        // The gather is a world walk for the census pair the window reports;
        // it belongs to the opaque phase's call alone - the window reads only
        // the gathered count, and reports it on that call (BH10-3) - and to a
        // shadow pass whose directives keep block entities on.
        List<PackFrameEnvironment.ShadowBlockEntity> entities = shadowGatherScratch;
        // The scratch slots are re-armed in place (#1822 next33): the gathered
        // list is consumed synchronously by drawShadow below - its only reader
        // records the size - and no element is retained, so a per-entity record
        // allocation per gather was pure waste. Slots past this gather's count
        // are trimmed after the gather, before the list is handed over.
        shadowGatherFill = 0;
        if (shouldGatherShadowBlockEntities(translucentPhase, pass.renderBlockEntities(),
                PackFrameCorrespondence.PRINT)) {
            // The gather walks the shadow frustum itself for telemetry only (B-6b):
            // PackLane2Windows.drawShadow only records blockEntities.size() and draws
            // from the captured TESR inputs, so normal frames skip the synchronized
            // world walk and per-BE object allocations.
            activeTerrainDriver().gatherShadowBlockEntities(env.shadowFrustum(),
                    (x, y, z, typeId) -> {
                        if (shadowGatherFill < entities.size()) {
                            entities.get(shadowGatherFill).set(x, y, z, typeId);
                        } else {
                            entities.add(new PackFrameEnvironment.ShadowBlockEntity(x, y, z, typeId));
                        }
                        shadowGatherFill++;
                    });
        }
        while (entities.size() > shadowGatherFill) {
            entities.remove(entities.size() - 1);
        }
        env.lane2().drawShadow(cmd,
                stageTarget("shadow", targets, slot), entities, translucentPhase);
    }

    static boolean shouldGatherShadowBlockEntities(
            boolean translucentPhase, boolean renderBlockEntities, boolean telemetryEnabled) {
        return telemetryEnabled && !translucentPhase && renderBlockEntities;
    }

    private void runGBufferStage(VkCommandBuffer cmd, PackExecutionPlan.OrderedPass.GBufferPass pass,
                                   int slot, PackFrameEnvironment env,
                                   long seatFrameId, int seatFrameSlot) {
        org.soutalab.facet.vulkan.FramePassTimings.begin("gbPrep");
        applyBarrier(cmd, pass.barrier());
        for (int inputIdx = 0; inputIdx < pass.inputTargets().size(); inputIdx++) {
            var input = pass.inputTargets().get(inputIdx);
            attachments.transitionReadToSampled(cmd, input);
        }
        // Binding-driven transitions for the stage's programs, ahead of any
        // rendering scope (see runShadowStage).
        for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
            var kind = pass.terrainKinds().get(kindIdx);
            transitionProgramInputs(cmd, terrainKey(kind));
            transitionProgramInputs(cmd, terrainGeneralKey(kind));
        }
        // Gbuffers ordinarily write the current image. Isolate explicit feedback
        // from a sampler in this scope on the alternate image.
        java.util.Set<String> activeColors = pass.translucent()
                ? translucentGbufferActiveColors : opaqueGbufferActiveColors;
        List<String> alternateOutputs = alternateOutputsOf(
                pass.outputTargets(), pass.inputTargets(), activeColors);
        if (pass.translucent()) {
            // The translucent half composites over the deferred-lit opaque
            // scene, which lives on the read side: a feedback target's write
            // side must start as a snapshot of that scene, not as its stale
            // pre-flip content - otherwise the stage-end flip replaces the
            // lit scene with the stale image plus this half's draws alone
            // (ledger R-200, hunt O-3). The opaque half builds the frame's
            // picture from scratch, so it needs no snapshot.
            attachments.copyReadsToOwnWrites(cmd, alternateOutputs);
        }
        for (int outputIdx = 0; outputIdx < pass.outputTargets().size(); outputIdx++) {
            var output = pass.outputTargets().get(outputIdx);
            if (activeColors != null && !output.startsWith("depthtex")
                    && !activeColors.contains(output)) {
                continue;
            }
            attachments.transitionToAttachment(cmd, output, alternateOutputs.contains(output));
        }
        // Pass clear=true for both halves: targets already written by the opaque half
        // have clearArmed=false and therefore load (LOAD_OP_LOAD), while translucent-only
        // targets skipped via VK_NULL_HANDLE in the opaque half still have clearArmed=true
        // and clear here on their first actual write (LOAD_OP_CLEAR).
        ActiveRenderTargets clear = attachments.activeTargets(
                pass.outputTargets(), true, alternateOutputs, activeColors);
        // Issue #1879 correlation instrument: for the opaque half, remember how
        // colortex2 (gnormal) entered this scope - its bound view and load op -
        // so the end-of-stage FACET_1879_GBUF line can be read beside the
        // readback probe's per-frame colortex2 values. A frame whose terrain
        // draws wrote normals must show a real view here; a null/DONT_CARE view
        // or a driver summary with zero draws separates "never bound" from
        // "bound and cleared but nothing drew".
        long seatColortex2View = 0L;
        String seatColortex2Load = "absent";
        if (!pass.translucent() && attachmentReadback != null) {
            int colorIndex = colorAttachmentIndexOf(pass.outputTargets(),
                    out -> {
                        // specOrNull, not spec: activeTargets skips an output
                        // whose target entry is missing, so the index mapping
                        // must skip it too - spec() would throw on it instead
                        // of letting the target count as "not a colour here".
                        var spec = attachments.specOrNull(out);
                        return spec == null || PackAttachments.isDepth(spec);
                    }, "colortex2");
            if (colorIndex >= 0 && colorIndex < clear.colorAttachments().size()) {
                var view = clear.colorAttachments().get(colorIndex);
                seatColortex2View = view.imageViewHandle();
                seatColortex2Load = view.loadOp().name();
            }
        }
        terrainScopeColorFormats = scopeColorFormatsOf(clear);
        Lane1CommandStream stream = newLane1Stream(cmd, pass.outputTargets(), slot, env,
                seatFrameId, seatFrameSlot, PackStageSlice.GBUFFER,
                clear.width(), clear.height());
        // The split stage's two halves (T0-7), one rendering scope per half
        // (P0-3): the opaque half owns the sky window, the stage clear and
        // the entity window; the translucent half owns only its terrain
        // kind and the translucent tail window, and never clears - it draws
        // over the deferred-lit opaque scene. The windows and the terrain
        // kinds used to open a scope each (four brackets on the opaque
        // side, two on the translucent side); they now draw inside the
        // half's single scope, in the same order - sky, terrain kinds,
        // entities on the opaque side, where Iris puts them; the scope
        // itself carries the clear, so a half with no draws at all still
        // clears exactly as the old empty clear scope did.
        boolean translucent = pass.translucent();
        attachments.flushBarriers(cmd);
        org.soutalab.facet.vulkan.FramePassTimings.end("gbPrep");
        stream.beginRendering(clear);
        try {
            if (skipAllRendering) {
                // skipAllRendering (#2744): the scope still runs - it carries
                // this half's clear - but no draw window records into it
                // (SKIP_ALL_RENDERING_WINDOWS: on the opaque half the sky
                // window, the terrain kinds and the entity window; on the
                // translucent half the tail window). The half's captured
                // inputs are consumed as skipped instead, so the frame's
                // ledger accounting stays exact.
                env.lane2().consumeSkippedMainDraws(translucent);
            } else {
                if (!translucent && env.lane2() != PackFrameEnvironment.Lane2Windows.NONE) {
                    // The sky window (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29):
                    // ahead of every terrain kind on the opaque side - the sky is
                    // the frame's first writer, as in the fixed path's order. With
                    // the NONE windows (no capture session bound) the seat does
                    // not exist.
                    org.soutalab.facet.vulkan.FramePassTimings.begin("gbSky");
                    env.lane2().drawMainSky(cmd, stageTarget("gbuffers", clear, slot));
                    org.soutalab.facet.vulkan.FramePassTimings.end("gbSky");
                }
                org.soutalab.facet.vulkan.FramePassTimings.begin("gbTerrain");
                if (!translucent && (mainSolidDepthPrepass || mainCutoutDepthPrepass)) {
                    // Unified in-scope depth prepass: resolve the winning frontmost depth across
                    // both MAIN_SOLID and MAIN_CUTOUT first, then shade surviving fragments with
                    // EQUAL depth test (depthWrite = false). Eliminates SOLID-behind-CUTOUT and
                    // CUTOUT-behind-CUTOUT overdraw with zero render-pass splits.
                    try {
                        terrainBindMode = TerrainBindMode.DEPTH_PREPASS;
                        stream.setCoarseShadingRateAllowed(false);
                        for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
                            var kind = pass.terrainKinds().get(kindIdx);
                            boolean prepassKind = (kind == TerrainPassKind.MAIN_SOLID && mainSolidDepthPrepass)
                                    || (kind == TerrainPassKind.MAIN_CUTOUT && mainCutoutDepthPrepass);
                            if (!prepassKind) {
                                continue;
                            }
                            var program = pack.terrainPrograms().programOrNull(kind);
                            if (program != null) {
                                activeTerrainDriver().recordTerrainDrawsInScope(stream, kind, program);
                            }
                        }
                        for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
                            var kind = pass.terrainKinds().get(kindIdx);
                            var program = pack.terrainPrograms().programOrNull(kind);
                            if (program == null) {
                                continue;
                            }
                            boolean prepassKind = (kind == TerrainPassKind.MAIN_SOLID && mainSolidDepthPrepass)
                                    || (kind == TerrainPassKind.MAIN_CUTOUT && mainCutoutDepthPrepass);
                            stream.setCoarseShadingRateLevel(0);
                            terrainBindMode = prepassKind ? TerrainBindMode.EQUAL_COLOR : TerrainBindMode.NORMAL;
                            activeTerrainDriver().recordTerrainDrawsInScope(stream, kind, program);
                        }
                    } finally {
                        terrainBindMode = TerrainBindMode.NORMAL;
                        stream.setCoarseShadingRateAllowed(true);
                    }
                } else {
                    try {
                        for (int kindIdx = 0; kindIdx < pass.terrainKinds().size(); kindIdx++) {
                            var kind = pass.terrainKinds().get(kindIdx);
                            var program = pack.terrainPrograms().programOrNull(kind);
                            if (program != null) {
                                stream.setCoarseShadingRateLevel(0);
                                activeTerrainDriver().recordTerrainDrawsInScope(stream, kind, program);
                            }
                        }
                    } finally {
                        stream.setCoarseShadingRateLevel(1);
                    }
                }
                org.soutalab.facet.vulkan.FramePassTimings.end("gbTerrain");
                org.soutalab.facet.vulkan.FramePassTimings.begin("gbLane2");
                if (!translucent) {
                    env.lane2().drawMainEntities(cmd, stageTarget("gbuffers", clear, slot));
                } else {
                    env.lane2().drawMainTranslucentTail(cmd, stageTarget("gbuffers", clear, slot));
                }
                org.soutalab.facet.vulkan.FramePassTimings.end("gbLane2");
            }
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.begin("gbEnd");
            stream.endRendering();
        }
        if (!translucent && attachmentReadback != null) {
            // Issue #1879 correlation line, one per opaque G-buffer stage,
            // printed after the draws so the driver summary describes this
            // frame's terrain work. Read beside the probe's colortex2 rows
            // for the same frame id: view=0/DONT_CARE means the scope never
            // bound colortex2, load=CLEAR with lastPassQuads=0 means the
            // scope cleared it and no terrain quad was emitted, and a real
            // view with quads > 0 means the write path was live.
            System.out.println("[Facet] FACET_1879_GBUF frame=" + seatFrameId
                    + " slot=" + seatFrameSlot
                    + " colortex2View=" + seatColortex2View
                    + " colortex2Load=" + seatColortex2Load
                    + " colortex2Active=" + (activeColors == null || activeColors.contains("colortex2"))
                    + " activeColorsNull=" + (activeColors == null)
                    + " outputs=" + pass.outputTargets()
                    + " diag=[" + activeTerrainDriver().diagnosticsSummary() + "]");
        }
        for (int flipIdx = 0; flipIdx < alternateOutputs.size(); flipIdx++) {
            attachments.flip(alternateOutputs.get(flipIdx));
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("gbEnd");

        // The depth snapshot (depthtex1, ahead of the deferred passes - the
        // no-translucent snapshot of the OptiFine depth contract; depthtex2
        // names the same image under its alias and is fixed at the same
        // point, additionally ahead of the hand pass) is a plan record now
        // (DepthCopyPass, T0-7): the executor runs it at its plan position,
        // not as this stage's tail.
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
        if (skipAllRendering) {
            // skipAllRendering (#2744): the hand window is suppressed (see
            // SKIP_ALL_RENDERING_WINDOWS), so the stage ends at its barrier.
            // The hand inputs are consumed as skipped, and the depth echo
            // below cannot fire either - depthtex1 keeps the depthtex2
            // content, exactly the no-hand state.
            env.lane2().consumeSkippedHandDraws();
            return;
        }
        if (!env.lane2().hasMainHandInputs()) {
            // Nothing to draw: the scene stays on the read side, so neither the
            // snapshot nor the flip below is needed.
            return;
        }
        for (int inputIdx = 0; inputIdx < pass.inputTargets().size(); inputIdx++) {
            var input = pass.inputTargets().get(inputIdx);
            attachments.transitionReadToSampled(cmd, input);
        }
        java.util.Set<String> activeColors = handActiveColors;
        List<String> alternateOutputs = alternateOutputsOf(
                pass.outputTargets(), pass.inputTargets(), activeColors);
        // The hand never clears and draws over the scene the translucent half
        // produced, so every feedback-isolated target's write side must start
        // as a snapshot of the current image, as in the G-buffer stage's
        // translucent half. That half's own flip leaves the opaque scene from
        // before the water on the write side: flipping a colour target here
        // without the snapshot removed all translucent colour (#3545).
        attachments.copyReadsToOwnWrites(cmd, alternateOutputs);
        for (int outputIdx = 0; outputIdx < pass.outputTargets().size(); outputIdx++) {
            var output = pass.outputTargets().get(outputIdx);
            if (activeColors != null && !output.startsWith("depthtex")
                    && !activeColors.contains(output)) {
                continue;
            }
            attachments.transitionToAttachment(cmd, output, alternateOutputs.contains(output));
        }
        ActiveRenderTargets load = attachments.activeTargets(
                pass.outputTargets(), false, alternateOutputs, activeColors);
        runHandWindow(cmd, load, slot, env);
        for (int flipIdx = 0; flipIdx < alternateOutputs.size(); flipIdx++) {
            attachments.flip(alternateOutputs.get(flipIdx));
        }
        // R-333 Plan D (hand depth echo): when the pack consumes both depthtex1
        // and depthtex2 and hand inputs exist this frame, replay hand geometry
        // depth-only into depthtex1 so depthtex1 = opaque + hand (no translucent)
        // while depthtex2 remains opaque-only.
        if (pass.depthEchoToDepthtex1() && attachments.hasDistinctDepthtex2()) {
            attachments.transitionToAttachment(cmd, "depthtex1", false);
            ActiveRenderTargets depthOnly = attachments.activeTargets(
                    DEPTHTEX1_ONLY, false, List.of());
            try (MemoryStack stack = MemoryStack.stackPush()) {
                beginRendering(cmd, stack, depthOnly, null);
                try {
                    env.lane2().drawMainHandDepthOnly(cmd, stageTarget("gbuffers", depthOnly, slot));
                } finally {
                    endRendering(cmd);
                }
            }
        }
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

    /**
     * The outputs of one stage that isolate on their alternate image: targets
     * the stage both samples and writes on a ping-pong pair, in output order.
     * The returned list is the executor's scratch, refilled per call; both
     * stage seats consume it within their own recording, never across stages.
     */

    private List<String> alternateOutputsOf(List<String> outputs, List<String> inputs,
                                            java.util.Collection<String> activeColors) {
        List<String> alternate = alternateOutputsScratch;
        alternate.clear();
        for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
            var output = outputs.get(outputIdx);
            if (activeColors != null && !output.startsWith("depthtex")
                    && !activeColors.contains(output)) {
                continue;
            }
            if (attachments.pingPong(output) && inputs.contains(output)) {
                alternate.add(output);
            }
        }
        return alternate;
    }

    /** Reusable NonTerrainPackTarget avoiding per-window anonymous object and Map.copyOf allocations. */
    private final class ReusableStageTarget implements NonTerrainPackTarget {
        private final String passName;
        private ActiveRenderTargets renderTargets;
        private java.lang.foreign.MemorySegment uniformBuffer;
        private StageHandles handles = new StageHandles(Map.of());

        ReusableStageTarget(String passName) {
            this.passName = passName;
        }

        ReusableStageTarget update(ActiveRenderTargets renderTargets,
                                   java.lang.foreign.MemorySegment uniformBuffer,
                                   StageHandles handles) {
            this.renderTargets = renderTargets;
            this.uniformBuffer = uniformBuffer;
            this.handles = handles;
            return this;
        }

        @Override
        public String passName() {
            return passName;
        }

        @Override
        public ActiveRenderTargets renderTargets() {
            return renderTargets;
        }

        @Override
        public java.lang.foreign.MemorySegment uniformBuffer() {
            return uniformBuffer;
        }

        @Override
        public long pipelineHandle(String programName) {
            return handles.plain.getOrDefault(programName, NO_PIPELINE);
        }

        @Override
        public long pipelineHandle(String programName, int gameBlend) {
            if (gameBlend == org.soutalab.facet.core.shader.GameBlendState.UNKNOWN) {
                return pipelineHandle(programName);
            }
            var byBlend = handles.byGameBlend.get(programName);
            if (byBlend == null) {
                byBlend = new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();
                handles.byGameBlend.put(programName, byBlend);
            }
            long handle = byBlend.get(gameBlend);
            if (handle == NO_PIPELINE) {
                handle = pipelineHandle(programName);
                if (handle != NO_PIPELINE) {
                    handle = gameBlendPipeline(programName, renderTargets, gameBlend, handle);
                    byBlend.put(gameBlend, handle);
                }
            }
            return handle;
        }
    }

    /**
     * One target shape's pipelines: the program's plain one, and the ones the game's own blend
     * states asked for, created the first time a draw needs them.
     */
    private static final class StageHandles {
        final Map<String, Long> plain;
        final Map<String, it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap> byGameBlend =
                new java.util.HashMap<>();

        StageHandles(Map<String, Long> plain) {
            this.plain = plain;
        }
    }

    private final ReusableStageTarget shadowStageTarget = new ReusableStageTarget("shadow");
    private final ReusableStageTarget gbuffersStageTarget = new ReusableStageTarget("gbuffers");
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<StageHandles>
            shadowStageHandleCache = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<StageHandles>
            gbuffersStageHandleCache = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    /** The interface-2 target of a stage: cached stage pipelines + this frame's uniform block. */
    private NonTerrainPackTarget stageTarget(String stageName, ActiveRenderTargets targets, int slot) {
        boolean isShadow = "shadow".equals(stageName);
        int depthFormat = targets.depthAttachment() != null ? targets.depthAttachment().format() : 0;
        long shapeKey = stageHandleKeyOf(targets.width(), targets.height(),
                targets.colorAttachments(), depthFormat, stateSpecEnabled, currentFrameBucket);
        var cache = isShadow ? shadowStageHandleCache : gbuffersStageHandleCache;
        StageHandles handles = cache.get(shapeKey);
        if (handles == null) {
            // Miss-only: populate the executor's scratch map and cache an immutable
            // snapshot keyed by target shape so steady-state windows allocate nothing.
            Map<String, Long> scratch = stageHandlesScratch;
            scratch.clear();
            for (String programName : pack.nonTerrainPrograms().programNames()) {
                boolean shadowProgram = programName.startsWith("shadow");
                if (isShadow != shadowProgram) {
                    continue;
                }
                scratch.put(programName, nonTerrainPipeline(programName, targets));
            }
            handles = new StageHandles(Map.copyOf(scratch));
            cache.put(shapeKey, handles);
        }
        // The stage's own uniform slice: the shadow window's programs read the shadow
        // matrices through the aliases, the gbuffer windows' the world camera's (T0-4b).
        PackStageSlice slice = isShadow ? PackStageSlice.SHADOW : PackStageSlice.GBUFFER;
        ReusableStageTarget target = isShadow ? shadowStageTarget : gbuffersStageTarget;
        return target.update(targets, uniforms.stageSegment(slot, slice), handles);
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

    /**
     * The cache identity of one stage's non-terrain handle map. It must distinguish
     * everything {@link #nonTerrainPipeline} distinguishes, because the map's values
     * are that method's pipelines: the colour formats as the scope's views carry
     * them (VK_FORMAT_UNDEFINED at a null-view slot) and the frame's state bucket,
     * on top of the extent/count/depth shape. Keying on the shape alone handed a
     * scope with an inactive (null-view) colour slot the pipelines built for a
     * scope where that slot was real - a pipeline declaring a real format at a
     * null attachment, VUID-vkCmdDraw-dynamicRenderingUnusedAttachments-08912
     * (issue #1606: the opaque/translucent/hand gbuffer scopes share extent,
     * colour count and depth format but differ in their active colour sets).
     */
    static long stageHandleKeyOf(int width, int height,
            List<ActiveRenderTargets.RenderTargetView> colors, int depthFormat,
            boolean bucketEnabled, int bucket) {
        return shapeKeyOf(width, height, colors.size(), depthFormat)
                ^ fullscreenFormatKeyOf(colors, depthFormat)
                ^ stateBucketKeyMix(bucketEnabled, bucket);
    }

    // -------------------------------------------------- state-bucket variants (q-0487)

    /**
     * The fragment words {@code key}'s pipeline for the current frame must be
     * built from: the (program, bucket) variant of the base words when state
     * specialization is enabled and the program is registered, else the base
     * words themselves. Variant production is the pure word fold of
     * {@link org.soutalab.facet.shader.compiler.PackStateVariants} - a bucket
     * transition never recompiles GLSL.
     */
    private int[] stateVariantFragmentWords(String key, int[] baseFragmentWords) {
        if (!stateSpecEnabled || baseFragmentWords == null) {
            return baseFragmentWords;
        }
        int[] variant = pack.stateVariants().wordsFor(key, currentFrameBucket);
        return variant != null ? variant : baseFragmentWords;
    }

    /** The bucket's contribution to a long pipeline cache key: 0 while disabled, so legacy keys are bit-identical. */
    static long stateBucketKeyMix(boolean enabled, int bucket) {
        return enabled ? 0x9E3779B97F4A7C15L * (bucket + 1L) : 0L;
    }

    /** The bucket's contribution to a string pipeline cache key: empty while disabled, so legacy keys are identical. */
    static String stateBucketKeySuffix(boolean enabled, int bucket) {
        return enabled ? "#state" + bucket : "";
    }

    private long nonTerrainPipeline(String programName, ActiveRenderTargets targets) {
        int depthFormat = targets.depthAttachment() != null ? targets.depthAttachment().format() : 0;
        // The format hash rides along: two scopes of the same extent/count can
        // differ at a slot (a real format vs UNDEFINED for a null view), and
        // those need different pipelines (VUID-08912) - the extent/count key
        // alone would hand back the first variant for both.
        long shapeKey = shapeKeyOf(targets.width(), targets.height(),
                targets.colorAttachments().size(), depthFormat)
                ^ fullscreenFormatKeyOf(targets.colorAttachments(), depthFormat)
                ^ stateBucketKeyMix(stateSpecEnabled, currentFrameBucket);
        it.unimi.dsi.fastutil.longs.Long2LongMap byShape = nonTerrainPipelines.get(programName);
        if (byShape != null) {
            long existing = byShape.get(shapeKey);
            if (existing != 0L) {
                return existing;
            }
        }
        var spec = pack.nonTerrainPrograms().program(programName).orElseThrow();
        long pipeline = createNonTerrainPipeline(programName, targets, spec, spec.blendSpec(),
                spec.depthWrite(), "");
        if (byShape == null) {
            byShape = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
            nonTerrainPipelines.put(programName, byShape);
        }
        byShape.put(shapeKey, pipeline);
        return pipeline;
    }

    /**
     * The pipeline of a program under one draw's own blend state, or {@code plain} when that state
     * changes nothing for it - the common case, so ordinary draws keep sharing one pipeline.
     */
    private long gameBlendPipeline(String programName, ActiveRenderTargets targets, int gameBlend,
                                   long plain) {
        var spec = pack.nonTerrainPrograms().program(programName).orElseThrow();
        var blendSpec = spec.blendSpec().underGameState(gameBlend, spec.gameBlendSlots());
        boolean depthWrite = writesDepth(programName, spec.depthWrite(), gameBlend);
        return blendSpec == spec.blendSpec() && depthWrite == spec.depthWrite() ? plain
                : createNonTerrainPipeline(programName, targets, spec, blendSpec, depthWrite,
                        "/gameBlend" + Integer.toHexString(gameBlend));
    }

    /**
     * Whether one draw of a program writes depth. {@code beacon.beam.depth} speaks of the beam's
     * opaque core only: the game draws the blended glow around it with depth writes off, and a glow
     * that writes depth cuts out whatever is drawn behind it afterwards.
     */
    static boolean writesDepth(String programName, boolean programWritesDepth, int gameBlend) {
        return programWritesDepth && !("gbuffers_beaconbeam".equals(programName)
                && org.soutalab.facet.core.shader.GameBlendState.blends(gameBlend));
    }

    private long createNonTerrainPipeline(String programName, ActiveRenderTargets targets,
            org.soutalab.facet.shader.compiler.NonTerrainProgramCatalog.ProgramSpec spec,
            org.soutalab.facet.core.shader.BlendStateSpec blendSpec, boolean depthWrite,
            String gameStateKeySuffix) {
        int depthFormat = targets.depthAttachment() != null ? targets.depthAttachment().format() : 0;
        List<Integer> colorFormats = new ArrayList<>();
        for (int viewIdx = 0; viewIdx < targets.colorAttachments().size(); viewIdx++) {
            var view = targets.colorAttachments().get(viewIdx);
            colorFormats.add(view.format());
        }
        // The factory caches by this string, so the formats ride in it: a scope
        // whose slot is UNDEFINED (null view) is a different pipeline from the
        // same shape with a real format there (VUID-08912).
        // Item 25 residual (q-facet-v040-1051): the destroy-progress overlay is the
        // one pack window whose GL bracket carries a polygon offset - vanilla's
        // glPolygonOffset(-3, -3) around the break overlay. The captured offset
        // never reached the pack path (the factory fixed depthBiasEnable(false)),
        // so the DESTROY window drew at the block surface's own depth. The window
        // is single-program by construction, so the bias is baked statically into
        // the gbuffers_damagedblock pipeline instead of propagated per group; the
        // suffix keeps its pipeline distinct in the factory cache.
        boolean destroyBias = "gbuffers_damagedblock".equals(programName);
        String cacheKey = programName + "@" + targets.width() + "x" + targets.height()
                + "/" + colorFormats
                + "/" + depthFormat
                + (destroyBias ? "/destroyBias" : "")
                + gameStateKeySuffix
                + stateBucketKeySuffix(stateSpecEnabled, currentFrameBucket);
        PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                cacheKey,
                spec.spirv().vertexWords(),
                stateVariantFragmentWords(programName, spec.spirv().fragmentWords()),
                spec.spirv().geometryWords(),
                descriptors.pipelineLayout(programName),
                // The blend spec is composed to the scope it will draw into: the spec is
                // sized by the program's declared draw buffers, the scope by the stage's
                // attached colours, and the slots the program does not declare are
                // no-write (GL draw-buffer selection). Before this the two counts met
                // unchecked in the factory - a 1-entry spec against the shadow scope's
                // 2 colours was BSL's IndexOutOfBounds at generation time.
                colorFormats, depthFormat, blendSpec.covering(colorFormats.size()),
                depthFormat != 0, depthWrite, spec.faceCullEnabled(),
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, spec.depthCompareOp(),
                false, false, 0.0f, 1.0f,
                context.pipelineFragmentShadingRateSupported(),
                destroyBias ? PackPipelineFactory.DESTROY_DEPTH_BIAS_CONSTANT_FACTOR : 0.0f,
                destroyBias ? PackPipelineFactory.DESTROY_DEPTH_BIAS_SLOPE_FACTOR : 0.0f);
        return pipelines.graphicsPipeline(request);
    }

    private Lane1CommandStream newLane1Stream(VkCommandBuffer cmd, List<String> outputs,
                                              int slot, PackFrameEnvironment env,
                                              long seatFrameId, int seatFrameSlot,
                                              PackStageSlice slice,
                                              int targetWidth, int targetHeight) {
        float[][] clearColors = lane1ClearColors(outputs.size());
        float clearDepth = 1.0f;
        int colorIndex = 0;
        for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
            var output = outputs.get(outputIdx);
            var spec = attachments.specOrNull(output);
            if (spec == null) {
                continue;
            }
            if (PackAttachments.isDepth(spec)) {
                clearDepth = staticClearColorOf(spec)[0];
            } else {
                resolvedClearColor(spec, clearColors[colorIndex]);
                colorIndex++;
            }
        }
        for (int i = colorIndex; i < outputs.size(); i++) {
            clearColors[i] = null;
        }
        lane1BindCmd = cmd;
        lane1BindSlot = slot;
        lane1BindEnv = env;
        lane1BindSlice = slice;
        lane1BindTargetWidth = targetWidth;
        lane1BindTargetHeight = targetHeight;
        lane1DynamicStateSet = false;
        if (lane1Stream == null) {
            lane1Stream = new Lane1CommandStream(cmd, lane1Binder, clearColors, clearDepth, 0,
                    seatFrameId, seatFrameSlot);
        } else {
            lane1Stream.reset(cmd, lane1Binder, clearColors, clearDepth, 0,
                    seatFrameId, seatFrameSlot);
        }
        return lane1Stream;
    }

    /** The executor's clear-colour scratch, grown to {@code size} slots of {@code float[4]}. */
    private float[][] lane1ClearColors(int size) {
        if (lane1ClearColorsScratch.length < size) {
            float[][] grown = new float[size][];
            System.arraycopy(lane1ClearColorsScratch, 0, grown, 0,
                    lane1ClearColorsScratch.length);
            lane1ClearColorsScratch = grown;
        }
        for (int i = 0; i < size; i++) {
            if (lane1ClearColorsScratch[i] == null) {
                lane1ClearColorsScratch[i] = new float[4];
            }
        }
        return lane1ClearColorsScratch;
    }

    /** A spec's stored clear colour, cloned once and then served from the cache (C-6). */
    private float[] staticClearColorOf(PackExecutionPlan.RenderTargetSpec spec) {
        return staticClearColors.computeIfAbsent(spec,
                PackExecutionPlan.RenderTargetSpec::clearColor);
    }

    /**
     * The resolved clear colour written into a reused slot
     * instead of a fresh array (C-6): fog targets resolve against the frame's
     * fog colour, every other target copies its (immutable) stored colour.
     */
    private void resolvedClearColor(PackExecutionPlan.RenderTargetSpec spec, float[] out) {
        if (spec.clearColorFromFog()) {
            var fog = frameState().fogColor();
            out[0] = fog.x();
            out[1] = fog.y();
            out[2] = fog.z();
            out[3] = 1.0f;
        } else {
            System.arraycopy(staticClearColorOf(spec), 0, out, 0, 4);
        }
    }

    /** The scope's colour formats as its views carry them (UNDEFINED at null-view slots). */
    private it.unimi.dsi.fastutil.ints.IntArrayList scopeColorFormatsOf(
            ActiveRenderTargets targets) {
        scopeColorFormatsScratch.clear();
        for (int viewIdx = 0; viewIdx < targets.colorAttachments().size(); viewIdx++) {
            var view = targets.colorAttachments().get(viewIdx);
            scopeColorFormatsScratch.add(view.format());
        }
        return scopeColorFormatsScratch;
    }

    /** Packs colour formats + depth format + raster state flags into a 64-bit cache key. */
    static long pipelineFormatKeyOf(List<Integer> colorFormats, int depthFormat, boolean depthWrite,
                                    boolean faceCull, int depthCompareOrdinal) {
        long h = 0x9E3779B97F4A7C15L;
        int n = colorFormats.size();
        for (int i = 0; i < n; i++) {
            h = (h ^ colorFormats.get(i)) * 0xBF58476D1CE4E5B9L;
        }
        return finishPipelineFormatKey(h, n, depthFormat, depthWrite, faceCull, depthCompareOrdinal);
    }

    /**
     * The masked twin of {@link #pipelineFormatKeyOf(List, int, boolean, boolean, int)}:
     * folds the program's colour formats with the terrain scope mask applied
     * (a zero scope entry masks the format to {@code VK_FORMAT_UNDEFINED}),
     * in primitive arithmetic, so a cache-hit bind under an active scope
     * override never materialises the masked list (#1822). The fold is
     * term-for-term identical to building the masked list and folding it
     * with the plain key.
     */
    static long pipelineFormatKeyOfMasked(List<Integer> colorFormats,
                                          it.unimi.dsi.fastutil.ints.IntArrayList scopeColorFormats,
                                          int depthFormat, boolean depthWrite,
                                          boolean faceCull, int depthCompareOrdinal) {
        long h = 0x9E3779B97F4A7C15L;
        int n = colorFormats.size();
        for (int i = 0; i < n; i++) {
            int format = colorFormats.get(i);
            if (i < scopeColorFormats.size() && scopeColorFormats.getInt(i) == 0) {
                format = 0;
            }
            h = (h ^ format) * 0xBF58476D1CE4E5B9L;
        }
        return finishPipelineFormatKey(h, n, depthFormat, depthWrite, faceCull, depthCompareOrdinal);
    }

    private static long finishPipelineFormatKey(long h, int n, int depthFormat, boolean depthWrite,
                                                boolean faceCull, int depthCompareOrdinal) {
        h = (h ^ ((long) n << 32) ^ (depthFormat & 0xFFFFFFFFL)) * 0x94D049BB133111EBL;
        int flags = (depthWrite ? 1 : 0) | (faceCull ? 2 : 0) | ((depthCompareOrdinal & 0xF) << 2);
        return h ^ flags;
    }

    /** Packs fullscreen target formats into a 64-bit cache key without per-pass list/string allocations. */
    static long fullscreenFormatKeyOf(List<ActiveRenderTargets.RenderTargetView> colors, int depthFormat) {
        long h = 0x9E3779B97F4A7C15L;
        int n = colors.size();
        for (int i = 0; i < n; i++) {
            h = (h ^ colors.get(i).format()) * 0xBF58476D1CE4E5B9L;
        }
        return (h ^ ((long) n << 32) ^ (depthFormat & 0xFFFFFFFFL)) * 0x94D049BB133111EBL;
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
        TerrainBindMode mode = terrainBindMode;
        boolean depthPrepass = mode == TerrainBindMode.DEPTH_PREPASS;
        boolean equalColor = mode == TerrainBindMode.EQUAL_COLOR;
        boolean effectiveDepthWrite = depthPrepass ? true : (equalColor ? false : program.depthWrite());
        org.soutalab.facet.core.shader.DepthCompareOp effectiveDepthOp = depthPrepass
                ? org.soutalab.facet.core.shader.DepthCompareOp.LESS_OR_EQUAL
                : (equalColor ? org.soutalab.facet.core.shader.DepthCompareOp.EQUAL : program.depthCompareOp());
        int depthFormat = program.targetFormats().hasDepth()
                ? program.targetFormats().depthFormat() : 0;
        // The pipeline's rendering formats must mirror the scope it draws into:
        // at a slot the scope carries as a null view (VK_FORMAT_UNDEFINED), the
        // pipeline format must be UNDEFINED too, or the draw violates
        // VUID-vkCmdDraw-dynamicRenderingUnusedAttachments-08912. The variant is
        // keyed on the effective list, so a program gets one pipeline per
        // active-colour mask it actually draws under.
        // C-9 (CPU-LEVER-SCAN-PACKRECORD-2026-12-07): with no terrain scope
        // override the effective list IS the program's own format list, so use
        // it directly instead of rebuilding an ArrayList with boxed Integers
        // on every bind. The masked copy is only built when a scope override
        // is active. The program's list is registration-time data and is never
        // mutated here; the miss path below only reads it.
        // #1822 next39: under a scope override the masked list is only
        // needed on a pipeline-cache miss (the cacheKey string and the
        // GraphicsRequest), so the hit path folds the masked shape key in
        // primitive arithmetic and the ArrayList with its boxed Integers
        // is built inside the miss branch below only. With no override the
        // program's own list is used directly, as before.
        List<Integer> colorFormats;
        long shapeKey;
        if (terrainScopeColorFormats == null) {
            colorFormats = program.targetFormats().colorFormats();
            shapeKey = pipelineFormatKeyOf(colorFormats, depthFormat,
                    effectiveDepthWrite, program.faceCullEnabled(), effectiveDepthOp.ordinal());
        } else {
            colorFormats = null;
            shapeKey = pipelineFormatKeyOfMasked(program.targetFormats().colorFormats(),
                    terrainScopeColorFormats, depthFormat,
                    effectiveDepthWrite, program.faceCullEnabled(), effectiveDepthOp.ordinal());
        }
        boolean bucketKeyed = stateSpecEnabled
                && (mode != TerrainBindMode.DEPTH_PREPASS
                        || program.passKind() != TerrainPassKind.MAIN_SOLID);
        shapeKey ^= ((long) mode.ordinal() << 48)
                ^ stateBucketKeyMix(bucketKeyed, currentFrameBucket);
        it.unimi.dsi.fastutil.longs.Long2LongMap byShape = terrainPipelines.get(key);
        long pipeline = byShape != null ? byShape.get(shapeKey) : 0L;
        if (pipeline == 0L) {
            // PRODSCAN13: defer fragment module scanning (fragmentHasDiscard),
            // early-fragment-tests SPIR-V injection (full array scan+copy), and
            // blend-spec derivation to pipeline-cache misses only. None of them
            // contribute to shapeKey, so steady-state cache hits skip all of them.
            int[] effectiveFragmentWords;
            BlendStateSpec effectiveBlendSpec;
            boolean colourFragPrepass = depthPrepass
                    && depthPrepassUsesColourFragment(
                            fragmentHasDiscard(program.spirv().fragmentWords()));
            if (depthPrepass) {
                if (colourFragPrepass) {
                    // Discard-carrying (cutout) prepass runs the frame bucket's
                    // state-folded colour fragment module - the same words the
                    // EQUAL-tested colour pass draws with, so the two discard
                    // exactly the same fragments. The removed DCE-stripped module
                    // under-sampled the alpha test and dropped fade discards,
                    // holding far depth where the colour pass then failed EQUAL
                    // (the Dec 19 leaf sky holes).
                    effectiveFragmentWords = stateVariantFragmentWords(
                            key, program.spirv().fragmentWords());
                } else {
                    // The colour fragment provably cannot discard here (see the
                    // safety gate for the MAIN_SOLID exclusion), so a NULL
                    // fragment shader keeps the hardware 2x fast-Z depth-only
                    // rate without any discard divergence.
                    effectiveFragmentWords = null;
                }
                effectiveBlendSpec = noWriteBlendSpec(program.targetFormats().colorAttachmentCount());
            } else {
                // The (program, bucket) variant is the colour pass' fragment
                // module (q-0487); the EQUAL colour pass' early-fragment-tests
                // injection composes on top of whichever variant was selected.
                // The depth prepass branch above runs this same state-folded
                // colour fragment for discard-carrying programs, so its
                // discard set is identical to the EQUAL colour pass'.
                effectiveFragmentWords = stateVariantFragmentWords(key, program.spirv().fragmentWords());
                if (equalColor && effectiveFragmentWords != null
                        && !noAnvOpt) {
                    effectiveFragmentWords = org.soutalab.facet.shader.compiler.SpirvAnvOptimizer
                            .injectEarlyFragmentTests(effectiveFragmentWords);
                }
                effectiveBlendSpec = program.blendSpec();
            }
            if (colorFormats == null) {
                // Miss-only materialisation of the masked list (#1822 next39).
                colorFormats = new ArrayList<>();
                for (int i = 0; i < program.targetFormats().colorFormats().size(); i++) {
                    int format = program.targetFormats().colorFormats().get(i);
                    if (i < terrainScopeColorFormats.size()
                            && terrainScopeColorFormats.getInt(i) == 0) {
                        format = 0;
                    }
                    colorFormats.add(format);
                }
            }
            String cacheKey = key + "@" + colorFormats + "/" + depthFormat
                    + "/" + effectiveDepthWrite + "/" + program.faceCullEnabled()
                    + "/" + effectiveDepthOp + "/" + mode
                    + stateBucketKeySuffix(bucketKeyed, currentFrameBucket);
            int[] effectiveVertexWords = (depthPrepass && !colourFragPrepass
                    && program.depthPrepassVertexWords() != null)
                    ? program.depthPrepassVertexWords()
                    : program.spirv().vertexWords();
            PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                    cacheKey,
                    effectiveVertexWords, effectiveFragmentWords,
                    program.spirv().geometryWords(),
                    descriptors.pipelineLayout(key),
                    colorFormats, depthFormat, effectiveBlendSpec,
                    depthFormat != 0, effectiveDepthWrite, program.faceCullEnabled(),
                    VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, effectiveDepthOp,
                    false, false, 0.0f, 1.0f,
                    context.pipelineFragmentShadingRateSupported());
            pipeline = pipelines.graphicsPipeline(request);
            if (byShape == null) {
                byShape = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
                terrainPipelines.put(key, byShape);
            }
            byShape.put(shapeKey, pipeline);
        }
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        // The factory's pipelines declare VK_DYNAMIC_STATE_FRONT_FACE: issue the baked base
        // at the first bind of each Lane 1 stage stream (reset in newLane1Stream), as
        // bindGraphics does for the fullscreen seats. These passes render into owned
        // attachments, so the base stands (no present flip reaches this seat); without the
        // call the face is undefined and the draw is VUID-*-07841. Subsequent binds in the
        // same stream share cmd, constant FRONT_FACE, and target extent (prodscan18).
        if (!lane1DynamicStateSet) {
            vkCmdSetFrontFace(cmd, PackPipelineFactory.FRONT_FACE);
        }
        if (context.pipelineFragmentShadingRateSupported()) {
            VulkanContext.setFragmentShadingRate(cmd, 1, 1);
        }
        bindSet(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, key, slot, env, slice);
        if (!lane1DynamicStateSet) {
            lane1DynamicStateSet = true;
            if (lane1ViewportScratch == null) {
                lane1ViewportScratch = org.lwjgl.vulkan.VkViewport.malloc(1);
                lane1ScissorScratch = org.lwjgl.vulkan.VkRect2D.malloc(1);
            }
            lane1ViewportScratch.get(0).x(0f).y(0f).width(targetWidth).height(targetHeight)
                    .minDepth(0f).maxDepth(1f);
            vkCmdSetViewport(cmd, 0, lane1ViewportScratch);
            lane1ScissorScratch.get(0).offset().set(0, 0);
            lane1ScissorScratch.get(0).extent().set(targetWidth, targetHeight);
            vkCmdSetScissor(cmd, 0, lane1ScissorScratch);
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
    /**
     * C-3a: swaps this pass' colour {@code LOAD_OP_CLEAR}s for {@code DONT_CARE} when
     * the pass provably overwrites every pixel of every colour attachment it declares
     * - blending disabled, full RGBA write mask, full viewport (the caller checks the
     * viewport before calling). A {@code null} blend spec is the pipeline factory's
     * opaque default, which is exactly the same overwrite.
     */
    /**
     * Optimizes colour attachment load/store ops for one fullscreen pass per attachment:
     * <ul>
     *   <li>An attachment with {@code colorWriteMask == 0}, or an unflipped attachment
     *       whose fragment output location is statically unwritten by the SPIR-V module,
     *       skips both load and store via {@code VK_NULL_HANDLE} + {@code DONT_CARE/DONT_CARE}
     *       when not awaiting its frame-head clear (preserving Vulkan 1.3 dynamic rendering
     *       pipeline format compatibility).</li>
     *   <li>On a full-viewport pass, each individually opaque attachment (blending off,
     *       full RGBA write mask) drops {@code LOAD_OP_CLEAR} (and {@code LOAD_OP_LOAD} when
     *       the fragment shader has no discard) to {@code DONT_CARE}, even when another
     *       attachment in the same multi-MRT pass blends.</li>
     * </ul>
     */
    static ActiveRenderTargets optimizeFullscreenColorTargets(
            ActiveRenderTargets targets,
            List<String> outputs,
            List<String> flipTargets,
            BlendStateSpec blendSpec,
            boolean fullViewport,
            boolean fragmentHasDiscard,
            int fragmentOutputMask) {
        return optimizeFullscreenColorTargets(targets, outputs, flipTargets, blendSpec,
                fullViewport, fragmentHasDiscard, fragmentOutputMask, List.of());
    }

    /**
     * Name-keyed lookup of the per-image cached {@code DONT_CARE}-load variant of a
     * colour view (#1822): {@code PackAttachments.dontCareAttachmentView} is the
     * production implementation. Returns {@code null} on a miss, in which case the
     * optimizer allocates the rewritten view exactly as before.
     */
    @FunctionalInterface
    interface DontCareViewLookup {
        ActiveRenderTargets.RenderTargetView lookup(
                String name, boolean alternate, ActiveRenderTargets.RenderTargetView current);
    }

    private static List<String> freezeOptimizerNames(java.util.Collection<String> names) {
        if (names == null) {
            return null;
        }
        return java.util.Collections.unmodifiableList(
                new java.util.ArrayList<>(names));
    }

    private static boolean optimizerNamesEqual(List<String> frozen,
                                               java.util.Collection<String> names) {
        if (frozen == names) {
            return true;
        }
        if (frozen == null || names == null || frozen.size() != names.size()) {
            return false;
        }
        if (names instanceof List<?> list) {
            for (int i = 0; i < frozen.size(); i++) {
                if (!java.util.Objects.equals(frozen.get(i), list.get(i))) {
                    return false;
                }
            }
            return true;
        }
        int i = 0;
        for (String name : names) {
            if (!java.util.Objects.equals(frozen.get(i++), name)) {
                return false;
            }
        }
        return true;
    }

    private static boolean optimizerLookupMatches(
            java.lang.ref.WeakReference<?> lookupRef, Object lookup) {
        if (lookup == null) {
            return lookupRef == null;
        }
        return lookupRef != null && lookupRef.get() == lookup;
    }

    /**
     * Result memo for {@link #optimizeFullscreenColorTargets}: the rewritten
     * {@link ActiveRenderTargets} is a pure value of the input targets, the
     * pass' output/flip/dead shape, the blend state and the optimizer flags,
     * so a matching call reuses the previously built record, list and views.
     * The key tables are frozen at store time so caller mutation cannot move
     * a key; the lookup identity is held weakly so a closed executor's
     * attachments are not retained by this process-wide memo.
     */
    static final class FullscreenColorTargetsMemo {
        private static final int CAPACITY = 64;

        private static final class Entry {
            private final ActiveRenderTargets input;
            private final List<String> outputs;
            private final List<String> flipTargets;
            private final BlendStateSpec blendSpec;
            private final boolean fullViewport;
            private final boolean fragmentHasDiscard;
            private final int fragmentOutputMask;
            private final List<String> deadOutputs;
            private final java.lang.ref.WeakReference<DontCareViewLookup> lookupRef;
            private final ActiveRenderTargets result;

            private Entry(ActiveRenderTargets input, List<String> outputs,
                          List<String> flipTargets, BlendStateSpec blendSpec,
                          boolean fullViewport, boolean fragmentHasDiscard,
                          int fragmentOutputMask,
                          java.util.Collection<String> deadOutputs,
                          java.lang.ref.WeakReference<DontCareViewLookup> lookupRef,
                          ActiveRenderTargets result) {
                this.input = input;
                this.outputs = freezeOptimizerNames(outputs);
                this.flipTargets = freezeOptimizerNames(flipTargets);
                this.blendSpec = blendSpec;
                this.fullViewport = fullViewport;
                this.fragmentHasDiscard = fragmentHasDiscard;
                this.fragmentOutputMask = fragmentOutputMask;
                this.deadOutputs = freezeOptimizerNames(deadOutputs);
                this.lookupRef = lookupRef;
                this.result = result;
            }

            private boolean matches(ActiveRenderTargets input, List<String> outputs,
                                    List<String> flipTargets, BlendStateSpec blendSpec,
                                    boolean fullViewport, boolean fragmentHasDiscard,
                                    int fragmentOutputMask,
                                    java.util.Collection<String> deadOutputs,
                                    DontCareViewLookup lookup) {
                return (this.input == input || this.input.equals(input))
                        && optimizerNamesEqual(this.outputs, outputs)
                        && optimizerNamesEqual(this.flipTargets, flipTargets)
                        && java.util.Objects.equals(this.blendSpec, blendSpec)
                        && this.fullViewport == fullViewport
                        && this.fragmentHasDiscard == fragmentHasDiscard
                        && this.fragmentOutputMask == fragmentOutputMask
                        && optimizerNamesEqual(this.deadOutputs, deadOutputs)
                        && optimizerLookupMatches(this.lookupRef, lookup);
            }
        }

        private final Entry[] entries = new Entry[CAPACITY];
        private int size;
        private int victim;

        synchronized ActiveRenderTargets lookup(
                ActiveRenderTargets input, List<String> outputs, List<String> flipTargets,
                BlendStateSpec blendSpec, boolean fullViewport, boolean fragmentHasDiscard,
                int fragmentOutputMask, java.util.Collection<String> deadOutputs,
                DontCareViewLookup lookup) {
            for (int i = 0; i < size; i++) {
                Entry entry = entries[i];
                if (entry.matches(input, outputs, flipTargets, blendSpec, fullViewport,
                        fragmentHasDiscard, fragmentOutputMask, deadOutputs, lookup)) {
                    return entry.result;
                }
            }
            return null;
        }

        synchronized void store(
                ActiveRenderTargets input, List<String> outputs, List<String> flipTargets,
                BlendStateSpec blendSpec, boolean fullViewport, boolean fragmentHasDiscard,
                int fragmentOutputMask, java.util.Collection<String> deadOutputs,
                DontCareViewLookup lookup, ActiveRenderTargets result) {
            entries[victim] = new Entry(input, outputs, flipTargets, blendSpec, fullViewport,
                    fragmentHasDiscard, fragmentOutputMask, deadOutputs,
                    lookup == null ? null : new java.lang.ref.WeakReference<>(lookup), result);
            victim = (victim + 1) % CAPACITY;
            if (size < CAPACITY) {
                size++;
            }
        }
    }

    private static final FullscreenColorTargetsMemo FULLSCREEN_COLOR_TARGETS_MEMO =
            new FullscreenColorTargetsMemo();

    static ActiveRenderTargets optimizeFullscreenColorTargets(
            ActiveRenderTargets targets,
            List<String> outputs,
            List<String> flipTargets,
            BlendStateSpec blendSpec,
            boolean fullViewport,
            boolean fragmentHasDiscard,
            int fragmentOutputMask,
            java.util.Collection<String> deadOutputs) {
        return optimizeFullscreenColorTargets(targets, outputs, flipTargets, blendSpec,
                fullViewport, fragmentHasDiscard, fragmentOutputMask, deadOutputs, null);
    }

    static ActiveRenderTargets optimizeFullscreenColorTargets(
            ActiveRenderTargets targets,
            List<String> outputs,
            List<String> flipTargets,
            BlendStateSpec blendSpec,
            boolean fullViewport,
            boolean fragmentHasDiscard,
            int fragmentOutputMask,
            java.util.Collection<String> deadOutputs,
            DontCareViewLookup dontCareViews) {
        List<ActiveRenderTargets.RenderTargetView> origColors = targets.colorAttachments();
        int colors = origColors.size();
        if (colors == 0) {
            return targets;
        }
        ActiveRenderTargets memoized = FULLSCREEN_COLOR_TARGETS_MEMO.lookup(
                targets, outputs, flipTargets, blendSpec, fullViewport, fragmentHasDiscard,
                fragmentOutputMask, deadOutputs, dontCareViews);
        if (memoized != null) {
            return memoized;
        }
        BlendStateSpec covering = blendSpec == null ? null : blendSpec.covering(colors);
        boolean includeLoad = !fragmentHasDiscard;
        int nonDepthOutputs = 0;
        if (outputs != null) {
            for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
                var outputName = outputs.get(outputIdx);
                if (!outputName.startsWith("depthtex") && !outputName.startsWith("shadowtex")) {
                    nonDepthOutputs++;
                }
            }
        }
        boolean namesAligned = outputs != null && nonDepthOutputs == colors;
        // Lazily filled plain array, finished through the trusted-list
        // factory: the old ArrayList copy plus the record's List.copyOf paid
        // for two backing arrays on every rewritten pass (#1822).
        ActiveRenderTargets.RenderTargetView[] updated = null;
        // The no-spec fallback is the same pure value for every attachment;
        // build it once per call instead of once per attachment (#1822).
        AttachmentBlendSpec opaqueFallback = covering == null ? AttachmentBlendSpec.opaque() : null;
        int outIdx = 0;
        for (int colorIdx = 0; colorIdx < colors; colorIdx++) {
            String outputName = null;
            if (namesAligned) {
                while (outIdx < outputs.size()) {
                    String candidate = outputs.get(outIdx++);
                    if (!candidate.startsWith("depthtex") && !candidate.startsWith("shadowtex")) {
                        outputName = candidate;
                        break;
                    }
                }
            }
            ActiveRenderTargets.RenderTargetView view = origColors.get(colorIdx);
            AttachmentBlendSpec state = covering != null
                    ? covering.forAttachment(colorIdx)
                    : opaqueFallback;
            boolean writtenByShader = fragmentOutputMask < 0
                    || fragmentOutputWritesColorLocation(fragmentOutputMask, colorIdx);
            boolean flipped = !namesAligned
                    || (flipTargets != null && outputName != null && flipTargets.contains(outputName));
            boolean dead = deadOutputs != null && outputName != null && deadOutputs.contains(outputName);

            ActiveRenderTargets.RenderTargetView next = view;
            if (dead && view.imageViewHandle() != 0L) {
                // A nulled view must carry VK_FORMAT_UNDEFINED: without the
                // dynamicRenderingUnusedAttachments feature, a pipeline whose
                // rendering format at this slot is a real format violates
                // VUID-vkCmdDraw-dynamicRenderingUnusedAttachments-08912. The
                // fullscreen pipeline key reads formats from these views, so
                // the UNDEFINED here is what keys the matching variant.
                // The value is a pure constant, so every nulled slot in every
                // pass shares the one instance (#1822).
                next = PackAttachments.NULL_COLOR_VIEW;
            } else if (view.imageViewHandle() != 0L
                    && view.loadOp() == ActiveRenderTargets.LoadOp.LOAD
                    && (state.colorWriteMask() == 0 || (!writtenByShader && !flipped))) {
                // Same pure-constant nulled value as the dead-output branch
                // above: share the one instance instead of allocating (#1822).
                next = PackAttachments.NULL_COLOR_VIEW;
            } else if (fullViewport
                    && writtenByShader
                    && view.imageViewHandle() != 0L
                    && !state.blendEnabled()
                    && state.colorWriteMask() == AttachmentBlendSpec.WRITE_RGBA
                    && (view.loadOp() == ActiveRenderTargets.LoadOp.CLEAR
                        || (includeLoad && view.loadOp() == ActiveRenderTargets.LoadOp.LOAD))) {
                // The rewritten view is a pure function of the input view, so the
                // per-image cache in PackAttachments can serve the same instance on
                // every pass (#1822); a lookup miss allocates it as before.
                ActiveRenderTargets.RenderTargetView cached = dontCareViews != null
                        && outputName != null
                        ? dontCareViews.lookup(outputName, flipped, view)
                        : null;
                next = cached != null ? cached : new ActiveRenderTargets.RenderTargetView(
                        view.imageViewHandle(), view.format(),
                        ActiveRenderTargets.LoadOp.DONT_CARE, view.storeOp());
            }

            if (next != view) {
                if (updated == null) {
                    updated = origColors.toArray(new ActiveRenderTargets.RenderTargetView[0]);
                }
                updated[colorIdx] = next;
            }
        }
        if (updated == null) {
            return targets;
        }
        ActiveRenderTargets result = new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(updated, updated.length),
                targets.depthAttachment(), targets.width(), targets.height());
        FULLSCREEN_COLOR_TARGETS_MEMO.store(
                targets, outputs, flipTargets, blendSpec, fullViewport, fragmentHasDiscard,
                fragmentOutputMask, deadOutputs, dontCareViews, result);
        return result;
    }

    /**
     * Per-swapchain-image cache of the {@code DONT_CARE}-load colour view the
     * swapchain optimizer rewrites to (#1822). The rewritten view is a pure
     * function of (image view handle, format, store op), and a swapchain has
     * only a handful of images, so a tiny linear-scan table serves every
     * rewritten final pass the same instance instead of allocating a new
     * 32 B {@code RenderTargetView} per pass - the same per-image caching
     * pattern as {@code PackAttachments.TargetImage.dontCareView}, without a
     * boxed-key map lookup on the frame path. A handle re-presented with a
     * different format or store op rebuilds its slot, so a stale entry is
     * never returned.
     */
    static final class SwapchainDontCareViewCache {
        private static final int CAPACITY = 8;
        private final long[] handles = new long[CAPACITY];
        private final ActiveRenderTargets.RenderTargetView[] views =
                new ActiveRenderTargets.RenderTargetView[CAPACITY];
        private int size;

        ActiveRenderTargets.RenderTargetView dontCareView(
                ActiveRenderTargets.RenderTargetView current) {
            long handle = current.imageViewHandle();
            for (int i = 0; i < size; i++) {
                if (handles[i] == handle) {
                    ActiveRenderTargets.RenderTargetView cached = views[i];
                    if (cached.format() == current.format()
                            && cached.storeOp() == current.storeOp()) {
                        return cached;
                    }
                    cached = new ActiveRenderTargets.RenderTargetView(handle, current.format(),
                            ActiveRenderTargets.LoadOp.DONT_CARE, current.storeOp());
                    views[i] = cached;
                    return cached;
                }
            }
            ActiveRenderTargets.RenderTargetView created =
                    new ActiveRenderTargets.RenderTargetView(handle, current.format(),
                            ActiveRenderTargets.LoadOp.DONT_CARE, current.storeOp());
            if (size < CAPACITY) {
                handles[size] = handle;
                views[size] = created;
                size++;
            }
            return created;
        }
    }

    /**
     * Result memo for {@link #optimizeSwapchainColorTargets}: the rewritten
     * swapchain targets are a pure value of the swapchain views, blend state
     * and optimizer flags, so a matching call reuses the previously built
     * record and colour list. The view cache is held weakly (production
     * passes one executor-owned cache instance).
     */
    static final class SwapchainColorTargetsMemo {
        private static final int CAPACITY = 16;

        private record Entry(ActiveRenderTargets input, BlendStateSpec blendSpec,
                             boolean fullViewport, boolean fragmentHasDiscard,
                             java.lang.ref.WeakReference<SwapchainDontCareViewCache> cacheRef,
                             ActiveRenderTargets result) {
            private boolean matches(ActiveRenderTargets input, BlendStateSpec blendSpec,
                                    boolean fullViewport, boolean fragmentHasDiscard,
                                    SwapchainDontCareViewCache dontCareViews) {
                return (this.input == input || this.input.equals(input))
                        && java.util.Objects.equals(this.blendSpec, blendSpec)
                        && this.fullViewport == fullViewport
                        && this.fragmentHasDiscard == fragmentHasDiscard
                        && optimizerLookupMatches(this.cacheRef, dontCareViews);
            }
        }

        private final Entry[] entries = new Entry[CAPACITY];
        private int size;
        private int victim;

        synchronized ActiveRenderTargets lookup(
                ActiveRenderTargets input, BlendStateSpec blendSpec,
                boolean fullViewport, boolean fragmentHasDiscard,
                SwapchainDontCareViewCache dontCareViews) {
            for (int i = 0; i < size; i++) {
                Entry entry = entries[i];
                if (entry.matches(input, blendSpec, fullViewport, fragmentHasDiscard,
                        dontCareViews)) {
                    return entry.result();
                }
            }
            return null;
        }

        synchronized void store(
                ActiveRenderTargets input, BlendStateSpec blendSpec,
                boolean fullViewport, boolean fragmentHasDiscard,
                SwapchainDontCareViewCache dontCareViews, ActiveRenderTargets result) {
            entries[victim] = new Entry(input, blendSpec, fullViewport, fragmentHasDiscard,
                    dontCareViews == null ? null
                            : new java.lang.ref.WeakReference<>(dontCareViews), result);
            victim = (victim + 1) % CAPACITY;
            if (size < CAPACITY) {
                size++;
            }
        }
    }

    private static final SwapchainColorTargetsMemo SWAPCHAIN_COLOR_TARGETS_MEMO =
            new SwapchainColorTargetsMemo();

    /**
     * Rewrites {@code FinalPass} swapchain colour attachment {@code LoadOp} to
     * {@code DONT_CARE} when the pass is full-viewport, opaque (blending off, full RGBA
     * write mask), and its fragment shader has no discard. Never nulls the image view or
     * drops {@code StoreOp.STORE}, and never touches the depth attachment.
     */
    static ActiveRenderTargets optimizeSwapchainColorTargets(
            ActiveRenderTargets swapchain,
            BlendStateSpec blendSpec,
            boolean fullViewport,
            boolean fragmentHasDiscard) {
        return optimizeSwapchainColorTargets(swapchain, blendSpec, fullViewport,
                fragmentHasDiscard, null);
    }

    static ActiveRenderTargets optimizeSwapchainColorTargets(
            ActiveRenderTargets swapchain,
            BlendStateSpec blendSpec,
            boolean fullViewport,
            boolean fragmentHasDiscard,
            SwapchainDontCareViewCache dontCareViews) {
        if (swapchain == null || !fullViewport || fragmentHasDiscard) {
            return swapchain;
        }
        List<ActiveRenderTargets.RenderTargetView> origColors = swapchain.colorAttachments();
        int colors = origColors.size();
        if (colors == 0) {
            return swapchain;
        }
        ActiveRenderTargets memoized = SWAPCHAIN_COLOR_TARGETS_MEMO.lookup(
                swapchain, blendSpec, fullViewport, fragmentHasDiscard, dontCareViews);
        if (memoized != null) {
            return memoized;
        }
        BlendStateSpec covering = blendSpec == null ? null : blendSpec.covering(colors);
        // Same trusted-array shape as optimizeFullscreenColorTargets (#1822).
        ActiveRenderTargets.RenderTargetView[] updated = null;
        // Same pure fallback value for every attachment; build once (#1822).
        AttachmentBlendSpec opaqueFallback = covering == null ? AttachmentBlendSpec.opaque() : null;
        for (int colorIdx = 0; colorIdx < colors; colorIdx++) {
            ActiveRenderTargets.RenderTargetView view = origColors.get(colorIdx);
            AttachmentBlendSpec state = covering != null
                    ? covering.forAttachment(colorIdx)
                    : opaqueFallback;
            if (view.imageViewHandle() != 0L
                    && !state.blendEnabled()
                    && state.colorWriteMask() == AttachmentBlendSpec.WRITE_RGBA
                    && (view.loadOp() == ActiveRenderTargets.LoadOp.LOAD
                        || view.loadOp() == ActiveRenderTargets.LoadOp.CLEAR)) {
                if (updated == null) {
                    updated = origColors.toArray(new ActiveRenderTargets.RenderTargetView[0]);
                }
                updated[colorIdx] = dontCareViews != null
                        ? dontCareViews.dontCareView(view)
                        : new ActiveRenderTargets.RenderTargetView(
                                view.imageViewHandle(), view.format(),
                                ActiveRenderTargets.LoadOp.DONT_CARE, view.storeOp());
            }
        }
        if (updated == null) {
            return swapchain;
        }
        ActiveRenderTargets result = new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(updated, updated.length),
                swapchain.depthAttachment(), swapchain.width(), swapchain.height());
        SWAPCHAIN_COLOR_TARGETS_MEMO.store(
                swapchain, blendSpec, fullViewport, fragmentHasDiscard, dontCareViews, result);
        return result;
    }

    /**
     * Scans a SPIR-V fragment module for {@code OpVariable ... Output} declarations and
     * returns a bitmask of their {@code Location} decorations (bit {@code i} = location
     * {@code i}, for {@code 0 <= i < 31}). Returns {@code -1} (conservatively treating all
     * locations as written) when the module is null, malformed, or declares no located
     * outputs.
     */
    static int fragmentOutputLocationMask(int[] words) {
        if (words == null || words.length < 5 || words[0] != 0x07230203) {
            return -1;
        }
        java.util.Map<Integer, Integer> idToLocation = new java.util.HashMap<>();
        int mask = 0;
        int i = 5;
        while (i < words.length) {
            int wordCount = words[i] >>> 16;
            int opcode = words[i] & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                return -1;
            }
            if (opcode == 71 && wordCount >= 4 && words[i + 2] == 30) {
                // OpDecorate <target> Location <loc>
                idToLocation.put(words[i + 1], words[i + 3]);
            } else if (opcode == 59 && wordCount >= 4 && words[i + 3] == 3) {
                // OpVariable <type> <id> Output (StorageClassOutput = 3)
                Integer loc = idToLocation.get(words[i + 2]);
                if (loc != null && loc >= 0 && loc < 31) {
                    mask |= (1 << loc);
                }
            }
            i += wordCount;
        }
        return mask == 0 ? -1 : mask;
    }

    /**
     * Whether location {@code colorIndex} is statically declared by a fragment
     * module's {@code fragmentOutputMask}. A negative mask (unknown/all - the
     * {@link #fragmentOutputLocationMask} fallback) and an out-of-range slot
     * answer false: an overwrite/discard proof needs certainty, unlike the
     * load-op optimizer which treats an unknown mask as possibly written.
     */
    static boolean fragmentOutputWritesColorLocation(int fragmentOutputMask, int colorIndex) {
        return fragmentOutputMask >= 0
                && colorIndex >= 0
                && colorIndex < 31
                && (fragmentOutputMask & (1 << colorIndex)) != 0;
    }

    /**
     * Whether the attachment transition of one fullscreen colour output may
     * declare {@code oldLayout = VK_IMAGE_LAYOUT_UNDEFINED} and discard the
     * image's previous contents. Requires the output's location to be
     * statically written by the fragment module and either a flipped output
     * (the write side is published by the flip) or a target the program does
     * not sample. A slot the fragment module does not write keeps its tracked
     * layout and previous contents (the pass may have nulled its view or kept
     * a LOAD/CLEAR for it).
     */
    static boolean shouldDiscardPreviousAttachment(int fragmentOutputMask, int colorIndex,
                                                   boolean flip, boolean programReadsOutput) {
        return fragmentOutputWritesColorLocation(fragmentOutputMask, colorIndex)
                && (flip || !programReadsOutput);
    }

    /**
     * Whether every colour location {@code 0..colorCount-1} is statically
     * written by the fragment module. The half-res upsample path overwrites
     * every full-res output from scratch, so a partially written pass must
     * fall back to the full-res path where unwritten slots are preserved. An
     * unknown mask answers false.
     */
    static boolean allColorOutputsWritten(int fragmentOutputMask, int colorCount) {
        if (colorCount <= 0 || fragmentOutputMask < 0) {
            return false;
        }
        for (int colorIndex = 0; colorIndex < colorCount; colorIndex++) {
            if (!fragmentOutputWritesColorLocation(fragmentOutputMask, colorIndex)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Single-entry cache of the read-only Early-Z depth wrap built in
     * {@code runFullscreenPass} (#1822). The wrapped targets are a pure
     * function of the base pass' colour list (compared by value - the views
     * are records), the read-only depth view's handle and format, and the
     * render area: on a hit the same {@link ActiveRenderTargets} instance
     * (32 B) and the same read-only depth {@code RenderTargetView} (32 B)
     * are served again instead of allocating both per eligible fullscreen
     * pass. Any component change rebuilds the entry, so a stale wrap is
     * never returned. The base pass' own depth attachment plays no part:
     * the wrap replaces it unconditionally, exactly as the uncached build
     * did.
     */
    static final class EarlyZWrapCache {
        private List<ActiveRenderTargets.RenderTargetView> colors;
        private long depthHandle;
        private int depthFormat;
        private int width;
        private int height;
        private ActiveRenderTargets wrapped;

        ActiveRenderTargets wrap(ActiveRenderTargets base, long readViewHandle, int readFormat) {
            ActiveRenderTargets hit = wrapped;
            if (hit != null
                    && depthHandle == readViewHandle
                    && depthFormat == readFormat
                    && width == base.width()
                    && height == base.height()
                    && colors.equals(base.colorAttachments())) {
                return hit;
            }
            ActiveRenderTargets.RenderTargetView roDepth = new ActiveRenderTargets.RenderTargetView(
                    readViewHandle, readFormat,
                    ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.NONE);
            ActiveRenderTargets built = new ActiveRenderTargets(
                    base.colorAttachments(), roDepth, base.width(), base.height());
            colors = base.colorAttachments();
            depthHandle = readViewHandle;
            depthFormat = readFormat;
            width = base.width();
            height = base.height();
            wrapped = built;
            return built;
        }
    }

    private ActiveRenderTargets discardClearLoadsWhenOpaque(String programKey,
                                                            ActiveRenderTargets targets,
                                                            List<String> outputs,
                                                            List<String> flipTargets,
                                                            BlendStateSpec blendSpec,
                                                            boolean fullViewport,
                                                            List<String> deadOutputs) {
        ProgramInfo info = programs.get(programKey);
        boolean hasDiscard = info == null || info.fragmentHasDiscard;
        int outputMask = info == null ? -1 : info.fragmentOutputMask;
        return optimizeFullscreenColorTargets(
                targets, outputs, flipTargets, blendSpec, fullViewport, hasDiscard, outputMask,
                deadOutputs, dontCareViewLookup);
    }

    /**
     * Whether this fullscreen pass' blend state overwrites every colour output
     * opaquely: blending disabled and a full RGBA write mask on every colour
     * attachment, and a fragment program with no discard. Only then may an
     * output whose location the fragment module statically writes drop its
     * prior contents at its attachment transition (UNDEFINED discard, PR #571
     * seat 4a; the per-output written-location proof is
     * {@link #shouldDiscardPreviousAttachment}) - the C-3a load-op twin of this
     * predicate lives in {@link #discardClearLoadsWhenOpaque}.
     */
    private boolean isOpaqueFullOverwrite(String programKey, List<String> outputs,
                                          BlendStateSpec blendSpec) {
        if (outputs == null || outputs.isEmpty()) {
            return false;
        }
        int colorCount = 0;
        for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
            var output = outputs.get(outputIdx);
            var spec = attachments.specOrNull(output);
            if (spec != null && !PackAttachments.isDepth(spec)) {
                colorCount++;
            }
        }
        if (colorCount == 0) {
            return false;
        }
        if (blendSpec != null) {
            BlendStateSpec covering = blendSpec.covering(colorCount);
            for (int i = 0; i < colorCount; i++) {
                AttachmentBlendSpec state = covering.forAttachment(i);
                if (state.blendEnabled() || state.colorWriteMask() != AttachmentBlendSpec.WRITE_RGBA) {
                    return false;
                }
            }
        }
        ProgramInfo info = programs.get(programKey);
        return info != null && !info.fragmentHasDiscard;
    }

    /**
     * Whether every colour output of this fullscreen pass is statically written
     * by the fragment module: the half-res upsample path's precondition. An
     * unknown mask or an unwritten slot sends the pass down the full-res path,
     * which preserves that slot's previous contents instead of discarding it.
     */
    private boolean halfResOutputsFullyWritten(String programKey, List<String> outputs) {
        ProgramInfo info = programs.get(programKey);
        if (info == null) {
            return false;
        }
        int colorCount = 0;
        for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
            var spec = attachments.specOrNull(outputs.get(outputIdx));
            if (spec != null && !PackAttachments.isDepth(spec)) {
                colorCount++;
            }
        }
        return allColorOutputsWritten(info.fragmentOutputMask, colorCount);
    }

    private boolean programReadsTarget(String programKey, String targetName) {
        ProgramInfo info = programs.get(programKey);
        if (info == null) {
            return false;
        }
        if (!info.readTargetNamesComputed) {
            info.readTargetNames = new java.util.HashSet<>(info.nameByBinding.values());
            info.readTargetNamesComputed = true;
        }
        return info.readTargetNames.contains(targetName);
    }

    /**
     * Scans a SPIR-V module header+instructions for fragment discard opcodes
     * ({@code OpKill}=252, {@code OpDemoteToHelperInvocation}=238,
     * {@code OpTerminateInvocation}=4416). Returns {@code true} conservatively
     * when the module is null or malformed.
     */
    static boolean fragmentHasDiscard(int[] words) {
        if (words == null || words.length < 5 || words[0] != 0x07230203) {
            return true;
        }
        int i = 5;
        while (i < words.length) {
            int wordCount = words[i] >>> 16;
            int opcode = words[i] & 0xFFFF;
            if (wordCount <= 0) {
                return true;
            }
            if (opcode == 252 || opcode == 238 || opcode == 4416) {
                return true;
            }
            i += wordCount;
        }
        return false;
    }

    /** Upper depth bound for hardware Early-Z sky rejection (strictly below cleared sky 1.0). */
    static final float SKY_EARLY_Z_MAX_DEPTH_BOUNDS = 0.999999f;
    /** Probe name under {@code -Dfacet.debug.probes} for toggling read-only depth Early-Z (default on). */
    static final String READ_ONLY_DEPTH_EARLY_Z_PROBE = "facet.pack.readOnlyDepthEarlyZ";

    private final Map<String, String> earlyZDepthTargetCache = new HashMap<>();
    private final SwapchainDontCareViewCache swapchainDontCareViews =
            new SwapchainDontCareViewCache();
    private final Map<String, Boolean> fragCoordZReadCache = new HashMap<>();

    /**
     * Pure-function eligibility gate for binding {@code depthtex0} as a read-only depth
     * attachment ({@code VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL}, {@code STORE_OP_NONE})
     * with hardware Depth Bounds Test {@code [0.0, 0.999999]} on a fullscreen pass.
     */
    static boolean isFullscreenReadOnlyDepthEarlyZEligible(
            boolean probeEnabled,
            boolean depthBoundsEnabled,
            boolean isSwapchain,
            boolean depthAvailable,
            boolean outputsContainsDepth,
            boolean flipTargetsContainsDepth,
            int depthWidth,
            int depthHeight,
            ActiveRenderTargets colorTargets,
            BlendStateSpec blendSpec,
            boolean readsDepthAsSampled,
            boolean readsDepthAsStorage,
            boolean skyDiscardProven) {
        if (!probeEnabled || !depthBoundsEnabled || isSwapchain || !depthAvailable
                || outputsContainsDepth || flipTargetsContainsDepth
                || !readsDepthAsSampled || readsDepthAsStorage || !skyDiscardProven
                || colorTargets == null || colorTargets.depthAttachment() != null) {
            return false;
        }
        if (depthWidth != colorTargets.width() || depthHeight != colorTargets.height()) {
            return false;
        }
        List<ActiveRenderTargets.RenderTargetView> colors = colorTargets.colorAttachments();
        for (int i = 0; i < colors.size(); i++) {
            if (colors.get(i).loadOp() == ActiveRenderTargets.LoadOp.CLEAR) {
                return false;
            }
            if (blendSpec != null && blendSpec.forAttachment(i).blendEnabled()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Universal Vulkan 1.0 read-only Early-Z gate for GPUs without {@code depthBounds}
     * (including Intel Gen9.5 UHD 630 ANV and software/mobile drivers): binds {@code depthtex0}
     * as {@code DEPTH_READ_ONLY_OPTIMAL} ({@code STORE_OP_NONE}) with {@code depthTest=true},
     * {@code depthWrite=false}, {@code depthCompareOp=GREATER}, and viewport
     * {@code minDepth=maxDepth=1.0f} so hardware Early-Z rejects sky pixels ({@code depth == 1.0})
     * before invoking the fragment shader.
     */
    static boolean isFullscreenReadOnlyDepthTestEarlyZEligible(
            boolean probeEnabled,
            boolean isSwapchain,
            boolean depthAvailable,
            boolean outputsContainsDepth,
            boolean flipTargetsContainsDepth,
            int depthWidth,
            int depthHeight,
            ActiveRenderTargets colorTargets,
            BlendStateSpec blendSpec,
            boolean readsDepthAsSampled,
            boolean readsDepthAsStorage,
            boolean skyDiscardProven,
            boolean readsFragCoordZ) {
        if (readsFragCoordZ) {
            return false;
        }
        return isFullscreenReadOnlyDepthEarlyZEligible(
                probeEnabled, true, isSwapchain, depthAvailable,
                outputsContainsDepth, flipTargetsContainsDepth,
                depthWidth, depthHeight, colorTargets, blendSpec,
                readsDepthAsSampled, readsDepthAsStorage, skyDiscardProven);
    }

    // get + put instead of computeIfAbsent: the mapping lambda of
    // computeIfAbsent captures the program and is allocated on every call,
    // cache hit included, so this per-pass cache itself was allocating
    // ~24 B per eligible fullscreen pass (#1822). The scan is a pure
    // function of the fragment words, so computing it only on a miss and
    // storing the result preserves the cached values exactly. The cache
    // is a plain HashMap used from the same thread context as the
    // neighbouring earlyZDepthTargetCache, so no synchronisation is added.
    static boolean fragCoordZRead(Map<String, Boolean> cache, String key, int[] fragWords) {
        Boolean cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        boolean computed = fragmentReadsFragCoordZ(fragWords);
        cache.put(key, computed);
        return computed;
    }

    /**
     * Conservatively checks whether a fragment SPIR-V module may read {@code gl_FragCoord.z}.
     * Returns {@code false} when {@code BuiltIn FragCoord} is absent or only lanes 0/1 (xy) are read.
     */
    static boolean fragmentReadsFragCoordZ(int[] fragWords) {
        if (fragWords == null || fragWords.length < 5 || fragWords[0] != 0x07230203) {
            return true;
        }
        java.util.Set<Integer> fragCoordVars = new java.util.HashSet<>();
        Map<Integer, Integer> intConsts = new HashMap<>();
        int i = 5;
        while (i < fragWords.length) {
            int word0 = fragWords[i];
            int opcode = word0 & 0xFFFF;
            int count = word0 >>> 16;
            if (count <= 0 || i + count > fragWords.length) {
                return true;
            }
            // OpDecorate(71): target, decoration(11=BuiltIn), BuiltIn(15=FragCoord)
            if (opcode == 71 && count >= 4 && fragWords[i + 2] == 11 && fragWords[i + 3] == 15) {
                fragCoordVars.add(fragWords[i + 1]);
            } else if (opcode == 43 && count == 4) { // OpConstant (32-bit int/uint)
                intConsts.put(fragWords[i + 2], fragWords[i + 3]);
            }
            i += count;
        }
        if (fragCoordVars.isEmpty()) {
            return false;
        }
        java.util.Set<Integer> fragCoordLoads = new java.util.HashSet<>();
        i = 5;
        while (i < fragWords.length) {
            int word0 = fragWords[i];
            int opcode = word0 & 0xFFFF;
            int count = word0 >>> 16;
            if (opcode == 65 && count >= 5 && fragCoordVars.contains(fragWords[i + 3])) {
                // OpAccessChain: base is FragCoord, check first index
                Integer lane = intConsts.get(fragWords[i + 4]);
                if (lane == null || lane < 0 || lane > 1) {
                    return true;
                }
            } else if (opcode == 61 && count >= 4 && fragCoordVars.contains(fragWords[i + 3])) {
                // OpLoad of whole FragCoord vec4
                fragCoordLoads.add(fragWords[i + 2]);
            }
            i += count;
        }
        if (fragCoordLoads.isEmpty()) {
            return false;
        }
        // Verify every use of a loaded FragCoord vec4 only extracts lanes 0 or 1.
        i = 5;
        while (i < fragWords.length) {
            int word0 = fragWords[i];
            int opcode = word0 & 0xFFFF;
            int count = word0 >>> 16;
            if (opcode == 81 && count >= 5 && fragCoordLoads.contains(fragWords[i + 3])) {
                // OpCompositeExtract: allow only lane 0 or 1
                int lane = fragWords[i + 4];
                if (lane < 0 || lane > 1) {
                    return true;
                }
            } else if (opcode == 79 && count >= 6
                    && (fragCoordLoads.contains(fragWords[i + 3]) || fragCoordLoads.contains(fragWords[i + 4]))) {
                // OpVectorShuffle: allow only lanes 0 or 1
                for (int k = 5; k < count; k++) {
                    int lane = fragWords[i + k];
                    if (lane < 0 || lane > 1) {
                        return true;
                    }
                }
            } else if (opcode != 61) {
                for (int k = 1; k < count; k++) {
                    if (fragCoordLoads.contains(fragWords[i + k])) {
                        return true;
                    }
                }
            }
            i += count;
        }
        return false;
    }

    /**
     * Conservatively checks whether a fragment SPIR-V module provably discards sky pixels
     * ({@code depth >= 1.0} / {@code depth == 1.0} read from a binding in {@code depthBindings})
     * before storing any fragment output, without writing {@code gl_FragDepth}.
     */
    /**
     * Resolves which depth attachment ({@code "depthtex0"} or {@code "depthtex1"}) the shader
     * provably uses for sky discard (sampled-only, non-storage), or {@code ""} when none.
     */
    private static String resolveEarlyZDepthTarget(ProgramInfo info, int[] fragWords) {
        if (info == null || fragWords == null) {
            return "";
        }
        String[] candidates = {"depthtex0", "depthtex1"};
        for (String candidate : candidates) {
            boolean sampled = false;
            boolean storage = false;
            Set<Integer> bindings = null;
            for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
                String name = info.nameByBinding.get(binding.binding());
                if (candidate.equals(name)) {
                    if (binding.kind() == DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
                        storage = true;
                    } else if (binding.kind() == DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER
                            || binding.kind() == DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
                        sampled = true;
                        if (bindings == null) {
                            bindings = new java.util.HashSet<>(2);
                        }
                        bindings.add(binding.binding());
                    }
                }
            }
            if (sampled && !storage && bindings != null && spirvProvesSkyDiscard(fragWords, bindings)) {
                return candidate;
            }
        }
        return "";
    }

    static boolean spirvProvesSkyDiscard(int[] fragWords, Set<Integer> depthBindings) {
        if (fragWords == null || fragWords.length < 5 || fragWords[0] != 0x07230203
                || depthBindings == null || depthBindings.isEmpty()) {
            return false;
        }
        if (fragmentWritesDepth(fragWords)) {
            return false;
        }
        Map<Integer, Integer> varToBinding = new HashMap<>();
        Map<Integer, Integer> varToSet = new HashMap<>();
        Set<Integer> outputVars = new java.util.HashSet<>();
        Set<Integer> functionVars = new java.util.HashSet<>();
        int float32TypeId = 0;
        Set<Integer> skyThresholdConsts = new java.util.HashSet<>();
        Set<Integer> depthDerivedIds = new java.util.HashSet<>();
        Set<Integer> skyCondIds = new java.util.HashSet<>();

        int i = 5;
        while (i < fragWords.length) {
            int wc = (fragWords[i] >>> 16) & 0xFFFF;
            int op = fragWords[i] & 0xFFFF;
            if (wc <= 0 || i + wc > fragWords.length) {
                return false;
            }
            if (op == 71 && wc >= 4) {
                if (fragWords[i + 2] == 33) {
                    varToBinding.put(fragWords[i + 1], fragWords[i + 3]);
                } else if (fragWords[i + 2] == 34) {
                    varToSet.put(fragWords[i + 1], fragWords[i + 3]);
                }
            } else if (op == 22 && wc == 3 && fragWords[i + 2] == 32 && float32TypeId == 0) {
                float32TypeId = fragWords[i + 1];
            } else if (op == 43 && wc == 4 && float32TypeId != 0 && fragWords[i + 1] == float32TypeId) {
                float val = Float.intBitsToFloat(fragWords[i + 3]);
                if (val >= 0.9999f && val <= 1.0f) {
                    skyThresholdConsts.add(fragWords[i + 2]);
                }
            } else if (op == 59 && wc >= 4 && fragWords[i + 3] == 3) {
                // OpVariable ... Output (StorageClass 3)
                outputVars.add(fragWords[i + 2]);
            } else if (op == 59 && wc >= 4 && fragWords[i + 3] == 7) {
                // OpVariable ... Function (StorageClass 7)
                functionVars.add(fragWords[i + 2]);
            }
            i += wc;
        }
        if (skyThresholdConsts.isEmpty()) {
            return false;
        }
        for (Map.Entry<Integer, Integer> e : varToBinding.entrySet()) {
            if (varToSet.getOrDefault(e.getKey(), 0) == 0 && depthBindings.contains(e.getValue())) {
                depthDerivedIds.add(e.getKey());
            }
        }
        if (depthDerivedIds.isEmpty()) {
            return false;
        }

        // Collect blocks that immediately discard before any Output store, plus
        // pure trampoline blocks (no Output store, unconditional OpBranch to a discard block).
        Set<Integer> immediateDiscardBlocks = new java.util.HashSet<>();
        Map<Integer, Integer> pureBranchTarget = new HashMap<>();
        int currentBlock = -1;
        boolean blockWroteOutput = false;
        i = 5;
        while (i < fragWords.length) {
            int wc = (fragWords[i] >>> 16) & 0xFFFF;
            int op = fragWords[i] & 0xFFFF;
            if (op == 248 && wc >= 2) {
                // OpLabel
                currentBlock = fragWords[i + 1];
                blockWroteOutput = false;
            } else if (op == 62 && wc >= 3 && outputVars.contains(fragWords[i + 1])) {
                // OpStore to Output
                blockWroteOutput = true;
            } else if ((op == 252 || op == 4416 || op == 5380) && currentBlock >= 0 && !blockWroteOutput) {
                // OpKill / OpTerminateInvocation / OpDemoteToHelperInvocation
                immediateDiscardBlocks.add(currentBlock);
            } else if (op == 249 && wc >= 2 && currentBlock >= 0 && !blockWroteOutput) {
                // OpBranch <targetLabel>
                pureBranchTarget.put(currentBlock, fragWords[i + 1]);
            }
            i += wc;
        }
        if (immediateDiscardBlocks.isEmpty()) {
            return false;
        }
        for (int hop = 0; hop < 3; hop++) {
            boolean added = false;
            for (Map.Entry<Integer, Integer> e : pureBranchTarget.entrySet()) {
                if (immediateDiscardBlocks.contains(e.getValue()) && immediateDiscardBlocks.add(e.getKey())) {
                    added = true;
                }
            }
            if (!added) {
                break;
            }
        }

        // Track depth sample -> scalar extract -> comparison against >= 0.9999f..1.0f -> conditional discard
        // before any Output store in the entry block.
        Set<Integer> nonSkyCondIds = new java.util.HashSet<>();
        boolean sawOutputStore = false;
        i = 5;
        while (i < fragWords.length) {
            int wc = (fragWords[i] >>> 16) & 0xFFFF;
            int op = fragWords[i] & 0xFFFF;
            if (op == 62 && wc >= 3) {
                int ptr = fragWords[i + 1];
                int obj = fragWords[i + 2];
                if (outputVars.contains(ptr)) {
                    sawOutputStore = true;
                } else if (functionVars.contains(ptr)) {
                    if (depthDerivedIds.contains(obj)) {
                        depthDerivedIds.add(ptr);
                    } else {
                        depthDerivedIds.remove(ptr);
                    }
                    if (skyCondIds.contains(obj)) {
                        skyCondIds.add(ptr);
                        nonSkyCondIds.remove(ptr);
                    } else if (nonSkyCondIds.contains(obj)) {
                        nonSkyCondIds.add(ptr);
                        skyCondIds.remove(ptr);
                    } else {
                        skyCondIds.remove(ptr);
                        nonSkyCondIds.remove(ptr);
                    }
                }
            } else if (op == 61 && wc >= 4) {
                int resId = fragWords[i + 2];
                int ptr = fragWords[i + 3];
                if (depthDerivedIds.contains(ptr)) {
                    depthDerivedIds.add(resId);
                }
                if (skyCondIds.contains(ptr)) {
                    skyCondIds.add(resId);
                }
                if (nonSkyCondIds.contains(ptr)) {
                    nonSkyCondIds.add(resId);
                }
            } else if ((op == 65 || op == 66 || op == 79 || op == 81 || op == 83
                    || op == 100 || op == 115 || op == 86 || op == 87 || op == 88 || op == 89
                    || op == 90 || op == 95)
                    && wc >= 4 && depthDerivedIds.contains(fragWords[i + 3])) {
                // OpLoad / AccessChain / VectorShuffle / CompositeExtract / CopyObject / FConvert / Sample / Fetch
                depthDerivedIds.add(fragWords[i + 2]);
            } else if (op == 168 && wc >= 4) {
                // OpLogicalNot: invert sky / non-sky predicate
                if (skyCondIds.contains(fragWords[i + 3])) {
                    nonSkyCondIds.add(fragWords[i + 2]);
                } else if (nonSkyCondIds.contains(fragWords[i + 3])) {
                    skyCondIds.add(fragWords[i + 2]);
                }
            } else if ((op == 180 || op == 181 || op == 186 || op == 187 || op == 190 || op == 191) && wc >= 5) {
                // OpFOrdEqual(180)/OpFUnordEqual(181) / OpFOrdGreaterThan(186)/Unord(187)
                // / OpFOrdGreaterThanEqual(190)/Unord(191): depth >= 1.0 (or depth == 1.0 / depth > 0.9999)
                int lhs = fragWords[i + 3];
                int rhs = fragWords[i + 4];
                if ((depthDerivedIds.contains(lhs) && skyThresholdConsts.contains(rhs))
                        || ((op == 180 || op == 181) && depthDerivedIds.contains(rhs) && skyThresholdConsts.contains(lhs))) {
                    skyCondIds.add(fragWords[i + 2]);
                }
            } else if ((op == 184 || op == 185 || op == 188 || op == 189) && wc >= 5) {
                // OpFOrdLessThan(184)/Unord(185) / OpFOrdLessThanEqual(188)/Unord(189)
                int lhs = fragWords[i + 3];
                int rhs = fragWords[i + 4];
                if (skyThresholdConsts.contains(lhs) && depthDerivedIds.contains(rhs)) {
                    // 1.0 <= depth or 0.9999 < depth -> true means sky
                    skyCondIds.add(fragWords[i + 2]);
                } else if ((op == 184 || op == 185) && depthDerivedIds.contains(lhs) && skyThresholdConsts.contains(rhs)) {
                    // depth < 1.0 -> false means sky
                    nonSkyCondIds.add(fragWords[i + 2]);
                }
            } else if (op == 250 && wc >= 4 && !sawOutputStore) {
                // OpBranchConditional <cond> <trueLabel> <falseLabel>
                if (skyCondIds.contains(fragWords[i + 1])
                        && immediateDiscardBlocks.contains(fragWords[i + 2])) {
                    return true;
                }
                if (nonSkyCondIds.contains(fragWords[i + 1])
                        && immediateDiscardBlocks.contains(fragWords[i + 3])) {
                    return true;
                }
            }
            i += wc;
        }
        return false;
    }

    /**
     * Pack pipeline prewarm (q-facet-v040-1697, seat: issue #1654): hands the
     * factory one fullscreen pass' base request at the head of the frame's
     * pass loop, so its driver compile overlaps the shadow and gbuffer
     * recording that runs before the pass instead of stalling the pass on the
     * client thread (single lazy creations measured up to 148 ms). The
     * request mirrors the fullscreen seat's base case exactly - same cache
     * key, same words, layout, formats and state - so a warmed pipeline is
     * the pipeline the seat would have created; the seat's early-Z variants
     * (whose keys carry the {@code #roDepth*} suffixes) and the half-res
     * diversion keep their synchronous creation, and any prewarm failure
     * leaves the seat's own creation and error untouched. The format shape
     * comes from {@link PackAttachments#formatShapeOf}, which reads specs
     * only and consumes no per-frame state.
     */
    private void prewarmFullscreenPipeline(String key,
            org.soutalab.facet.core.shader.SpirvModuleBundle program,
            List<String> outputs, BlendStateSpec blendSpec) {
        if (program == null) {
            return;
        }
        try {
            PrewarmPipelineKeyMemo.KeyedShape keyed = prewarmKeys.resolve(
                    key, outputs, stateSpecEnabled, currentFrameBucket);
            PackAttachments.FormatShape shape = keyed.shape();
            List<Integer> colorFormats = shape.colorFormats();
            int depthFormat = shape.depthFormat();
            String cacheKey = keyed.cacheKey();
            if (pipelines.isGraphicsPipelineCached(cacheKey)) {
                return;
            }
            PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                    cacheKey,
                    program.vertexWords(),
                    stateVariantFragmentWords(key, program.fragmentWords()), null,
                    descriptors.pipelineLayout(key),
                    colorFormats, depthFormat,
                    blendSpec == null ? null : blendSpec.covering(colorFormats.size()),
                    false, false, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                    org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                    true, false, 0.0f, SKY_EARLY_Z_MAX_DEPTH_BOUNDS, true);
            pipelines.prewarmGraphicsPipeline(request);
        } catch (RuntimeException speculative) {
            // Prewarm is speculative: the seat re-derives the request on its
            // own path and surfaces any real failure there.
        }
    }

    private boolean runFullscreenPass(VkCommandBuffer cmd, String key,
                                   org.soutalab.facet.core.shader.SpirvModuleBundle program,
                                   List<String> inputs, List<String> outputs,
                                   PackExecutionPlan.BarrierSpec barrier,
                                   int slot, PackFrameEnvironment env,
                                   ActiveRenderTargets swapchain, List<String> flipTargets,
                                   BlendStateSpec blendSpec,
                                   PackExecutionPlan.PassViewport viewport,
                                   PackExecutionPlan.HalfResPassPlan halfResPlan,
                                   List<String> deadOutputs) {
        if (program == null) {
            return false;
        }
        if (swapchain == null && shouldRunHalfRes(halfResPlan, outputs)
                && halfResOutputsFullyWritten(key, outputs)) {
            return runHalfResFullscreenPass(cmd, key, program, outputs, barrier, slot, env,
                    flipTargets, blendSpec, halfResPlan);
        }
        applyBarrier(cmd, barrier);
        ActiveRenderTargets targets;
        boolean useReadOnlyDepthBoundsEarlyZ = false;
        boolean useReadOnlyDepthTestEarlyZ = false;
        boolean useReadOnlyDepthEarlyZ = false;
        if (swapchain != null) {
            ProgramInfo info = programs.get(key);
            boolean hasDiscard = info == null || info.fragmentHasDiscard;
            boolean fullViewport = viewport == null || viewport.isFull();
            transitionProgramInputs(cmd, key);
            targets = optimizeSwapchainColorTargets(swapchain, blendSpec, fullViewport, hasDiscard,
                    swapchainDontCareViews);
        } else {
            targets = attachments.activeTargets(outputs, true, flipTargets);
            boolean fullViewport = viewport == null || viewport.isFull();
            targets = discardClearLoadsWhenOpaque(key, targets, outputs, flipTargets, blendSpec, fullViewport, deadOutputs);

            String earlyZDepthTarget = earlyZDepthTargetCache.get(key);
            if (earlyZDepthTarget == null) {
                earlyZDepthTarget = resolveEarlyZDepthTarget(programs.get(key), program.fragmentWords());
                earlyZDepthTargetCache.put(key, earlyZDepthTarget);
            }
            boolean skyDiscardProven = !earlyZDepthTarget.isEmpty();
            boolean depthAvailable = skyDiscardProven
                    && attachments.has(earlyZDepthTarget)
                    && attachments.readView(earlyZDepthTarget) != VK_NULL_HANDLE
                    && attachments.formatOf(earlyZDepthTarget) != 0;
            int depthW = depthAvailable ? attachments.widthOf(earlyZDepthTarget) : 0;
            int depthH = depthAvailable ? attachments.heightOf(earlyZDepthTarget) : 0;
            boolean outHasDepth = skyDiscardProven && outputs.contains(earlyZDepthTarget);
            boolean flipHasDepth = skyDiscardProven && flipTargets.contains(earlyZDepthTarget);
            useReadOnlyDepthBoundsEarlyZ = isFullscreenReadOnlyDepthEarlyZEligible(
                    readOnlyDepthEarlyZEnabled,
                    context.depthBoundsEnabled(),
                    false,
                    depthAvailable,
                    outHasDepth,
                    flipHasDepth,
                    depthW,
                    depthH,
                    targets,
                    blendSpec,
                    skyDiscardProven,
                    false,
                    skyDiscardProven);
            if (!useReadOnlyDepthBoundsEarlyZ && skyDiscardProven) {
                boolean readsFragCoordZ = fragCoordZRead(fragCoordZReadCache, key,
                        program.fragmentWords());
                useReadOnlyDepthTestEarlyZ = isFullscreenReadOnlyDepthTestEarlyZEligible(
                        readOnlyDepthEarlyZEnabled,
                        false,
                        depthAvailable,
                        outHasDepth,
                        flipHasDepth,
                        depthW,
                        depthH,
                        targets,
                        blendSpec,
                        skyDiscardProven,
                        false,
                        skyDiscardProven,
                        readsFragCoordZ);
            }
            useReadOnlyDepthEarlyZ = useReadOnlyDepthBoundsEarlyZ || useReadOnlyDepthTestEarlyZ;
            // Every attachment this program binds reaches its read layout here,
            // before the rendering scope opens; descriptor resolution inside the
            // scope records no transitions (the renderpass-barrier seat). When
            // read-only depth Early-Z is active, the chosen depth target transitions
            // directly to VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL so the depth
            // attachment and sampled descriptor share the exact same legal layout (VUID=0).
            transitionProgramInputs(cmd, key, useReadOnlyDepthEarlyZ ? earlyZDepthTarget : null);
            // A flipped output renders into the alternate (write) image and is
            // published by the flip after the pass; an unflipped output renders
            // into the image later passes read - writing it to the alternate
            // image would bury it where no reader looks. The flip list itself
            // is decided once, at plan construction (flip parity); this seat only applies it.
            boolean fullOpaqueNoDiscard = (viewport == null || viewport.isFull())
                    && isOpaqueFullOverwrite(key, outputs, blendSpec);
            ProgramInfo outputProgram = programs.get(key);
            int outputMask = outputProgram == null ? -1 : outputProgram.fragmentOutputMask;
            // Dead outputs are dropped to VK_NULL_HANDLE and never touched by
            // the rendering scope, so skip their attachment layout transitions.
            // The colour index follows activeTargets: only targets present in
            // the attachment map advance it, in output order, skipping depth.
            int colorIdx = 0;
            for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
                var output = outputs.get(outputIdx);
                var outputSpec = attachments.specOrNull(output);
                int outputColorIdx = -1;
                if (outputSpec != null && !PackAttachments.isDepth(outputSpec)) {
                    outputColorIdx = colorIdx++;
                }
                if (deadOutputs != null && deadOutputs.contains(output)) {
                    continue;
                }
                boolean flip = flipTargets.contains(output);
                boolean discardPrev = fullOpaqueNoDiscard
                        && shouldDiscardPreviousAttachment(outputMask, outputColorIdx,
                                flip, flip || programReadsTarget(key, output));
                attachments.transitionToAttachment(cmd, output, flip, discardPrev);
            }
            // C-1 (q-facet-v040-0510): reuse the targets built above instead of
            // building them a second time. activeTargets consumes the armed
            // clear state (clearArmed) as a side effect, so the old second
            // build always downgraded an armed LOAD_OP_CLEAR to LOAD_OP_LOAD;
            // reusing the first build restores the intended clear semantics.
            if (useReadOnlyDepthEarlyZ) {
                targets = earlyZWrapCache.wrap(targets,
                        attachments.readView(earlyZDepthTarget),
                        attachments.formatOf(earlyZDepthTarget));
            }
        }
        int depthFormat = targets.depthAttachment() != null ? targets.depthAttachment().format() : 0;
        long fsKey = fullscreenFormatKeyOf(targets.colorAttachments(), depthFormat)
                ^ (useReadOnlyDepthBoundsEarlyZ ? 0x9E3779B97F4A7C15L : 0L)
                ^ (useReadOnlyDepthTestEarlyZ ? 0xBF58476D1CE4E5B9L : 0L)
                ^ stateBucketKeyMix(stateSpecEnabled, currentFrameBucket);
        it.unimi.dsi.fastutil.longs.Long2LongMap fsByShape = fullscreenPipelines.get(key);
        long pipeline = fsByShape != null ? fsByShape.get(fsKey) : 0L;
        if (pipeline == 0L) {
            List<Integer> colorFormats = new ArrayList<>();
            for (int viewIdx = 0; viewIdx < targets.colorAttachments().size(); viewIdx++) {
                var view = targets.colorAttachments().get(viewIdx);
                colorFormats.add(view.format());
            }
            String cacheKey = key + "@" + colorFormats + "/" + depthFormat
                    + (useReadOnlyDepthBoundsEarlyZ ? "#roDepthBounds"
                            : (useReadOnlyDepthTestEarlyZ ? "#roDepthTestGreater" : ""))
                    + stateBucketKeySuffix(stateSpecEnabled, currentFrameBucket);
            PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                    cacheKey,
                    program.vertexWords(),
                    stateVariantFragmentWords(key, program.fragmentWords()), null,
                    descriptors.pipelineLayout(key),
                    // The pass' blend state, composed from its blend.* directives in
                    // draw-buffer order (audit EXE-03): the spec is widened to the
                    // attached colour count the same way the non-terrain path widens
                    // its own, so a scope attaching more colours than the program
                    // declares pads with no-write instead of reading past the spec.
                    // Before this the request hardwired null - the factory's opaque
                    // default - and every fullscreen draw overwrote opaquely.
                    // EST-02 (c): the depth comparison is spec-carried; universal
                    // read-only Early-Z uses GREATER against viewport depth=1.0f.
                    colorFormats, depthFormat,
                    blendSpec == null ? null : blendSpec.covering(colorFormats.size()),
                    useReadOnlyDepthTestEarlyZ, false, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                    useReadOnlyDepthTestEarlyZ
                            ? org.soutalab.facet.core.shader.DepthCompareOp.GREATER
                            : org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                    true,
                    useReadOnlyDepthBoundsEarlyZ,
                    0.0f,
                    SKY_EARLY_Z_MAX_DEPTH_BOUNDS,
                    swapchain == null);
            pipeline = pipelines.graphicsPipeline(request);
            if (fsByShape == null) {
                fsByShape = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
                fullscreenPipelines.put(key, fsByShape);
            }
            fsByShape.put(fsKey, pipeline);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (swapchain != null) {
                // The final stage renders into the shared frame target, whose colour
                // image sits in GENERAL for the whole pack window: declare the layout
                // it is in (FRAME_TARGET_COLOR_LAYOUT), not the attachment-optimal
                // layout the pack-owned targets are transitioned to.
                beginRendering(cmd, stack, targets, null, FRAME_TARGET_COLOR_LAYOUT);
            } else if (useReadOnlyDepthEarlyZ) {
                beginRendering(cmd, stack, targets, clearColorsOf(outputs),
                        VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                        VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL);
            } else {
                beginRendering(cmd, stack, targets, clearColorsOf(outputs));
            }
            try {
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
                }
                float minD = useReadOnlyDepthTestEarlyZ ? 1.0f : 0.0f;
                PackPipelineFactory.bindGraphics(cmd, stack, pipeline,
                        vpX, vpY, vpW, vpH, minD, 1.0f, targets.width(), targets.height());
                if (swapchain != null) {
                    applyFinalPresentFlip(cmd, stack, key, targets,
                            env.swapchainTargetsFlipped(), vpX, vpY, vpW, vpH);
                } else if (halfResPlan != null && halfResPlan.fragCoordScaled()) {
                    // Compiled with facet_fragCoordScaleBias push constant, running at full-res:
                    // push identity (1.0, 0.0) so gl_FragCoord.xy is untouched.
                    vkCmdPushConstants(cmd, descriptors.pipelineLayout(key),
                            PackDescriptorManager.PACK_PUSH_STAGE_FLAGS, 0,
                            stack.floats(1.0f, 0.0f));
                }
                bindSet(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, key, slot, env,
                        PackStageSlice.FULLSCREEN);
                // S4 final form: VBO-less fullscreen triangle synthesized from gl_VertexIndex.
                vkCmdDraw(cmd, 3, 1, 0, 0);
                DrawCounters.notePackDraw(cmd.address());
                // #1494 K19a: identity of this pack fullscreen draw.
                org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK19Draw(cmd.address(),
                        pipeline, 0L, 0L, 3L, 1L,
                        org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_CLASS_PACK, 0, 0);
            } finally {
                endRendering(cmd);
            }
        }
        // Indexed loop, not forEach(attachments::flip): the bound method
        // reference and the list iterator both allocated per pass (#1822).
        for (int flipIdx = 0; flipIdx < flipTargets.size(); flipIdx++) {
            attachments.flip(flipTargets.get(flipIdx));
        }
        return true;
    }

    private boolean runFullscreenPass(VkCommandBuffer cmd, String key,
                                   org.soutalab.facet.core.shader.SpirvModuleBundle program,
                                   List<String> inputs, List<String> outputs,
                                   PackExecutionPlan.BarrierSpec barrier,
                                   int slot, PackFrameEnvironment env,
                                   ActiveRenderTargets swapchain, List<String> flipTargets,
                                   BlendStateSpec blendSpec,
                                   PackExecutionPlan.PassViewport viewport) {
        return runFullscreenPass(cmd, key, program, inputs, outputs, barrier, slot, env,
                swapchain, flipTargets, blendSpec, viewport, null, List.of());
    }

    private boolean shouldRunHalfRes(PackExecutionPlan.HalfResPassPlan plan, List<String> outputs) {
        if (plan == null || !halfResCompositeEnabled || outputs.isEmpty()) {
            return false;
        }
        if (plan.tier() >= 2 && !halfResTier2Enabled) {
            return false;
        }
        return lastViewWidth >= 4 && lastViewHeight >= 4;
    }

    /**
     * Executes a RenderGraph-selected low-frequency fullscreen pass into pooled half-resolution
     * scratch targets and immediately reconstructs each full-resolution output target via
     * {@link PackBilateralUpsampler} (bilinear, depth-guided bilateral, or depth+color guided).
     */
    private boolean runHalfResFullscreenPass(
            VkCommandBuffer cmd,
            String key,
            org.soutalab.facet.core.shader.SpirvModuleBundle program,
            List<String> outputs,
            PackExecutionPlan.BarrierSpec barrier,
            int slot,
            PackFrameEnvironment env,
            List<String> flipTargets,
            BlendStateSpec blendSpec,
            PackExecutionPlan.HalfResPassPlan halfResPlan) {
        applyBarrier(cmd, barrier);
        transitionProgramInputs(cmd, key);

        // 1. Acquire pooled half-res scratch targets matching each output's VkFormat.
        halfResScratchList.clear();
        for (int i = 0; i < outputs.size(); i++) {
            String outName = outputs.get(i);
            if (!attachments.has(outName)) {
                return false;
            }
            int fmt = attachments.formatOf(outName);
            PackAttachments.HalfResScratch scratch = attachments.acquireHalfResScratch(fmt, i);
            attachments.transitionHalfResToAttachment(scratch);
            halfResScratchList.add(scratch);
        }
        ActiveRenderTargets halfTargets = attachments.halfResActiveTargets(halfResScratchList);

        // 2. Look up or build the fullscreen graphics pipeline (same VkFormat list as full-res).
        long fsKey = fullscreenFormatKeyOf(halfTargets.colorAttachments(), 0)
                ^ stateBucketKeyMix(stateSpecEnabled, currentFrameBucket);
        it.unimi.dsi.fastutil.longs.Long2LongMap fsByShape = fullscreenPipelines.get(key);
        long pipeline = fsByShape != null ? fsByShape.get(fsKey) : 0L;
        if (pipeline == 0L) {
            List<Integer> colorFormats = new ArrayList<>();
            for (ActiveRenderTargets.RenderTargetView view : halfTargets.colorAttachments()) {
                colorFormats.add(view.format());
            }
            String cacheKey = key + "@" + colorFormats + "/0"
                    + stateBucketKeySuffix(stateSpecEnabled, currentFrameBucket);
            PackPipelineFactory.GraphicsRequest request = new PackPipelineFactory.GraphicsRequest(
                    cacheKey,
                    program.vertexWords(),
                    stateVariantFragmentWords(key, program.fragmentWords()), null,
                    descriptors.pipelineLayout(key),
                    colorFormats, 0,
                    blendSpec == null ? null : blendSpec.covering(colorFormats.size()),
                    false, false, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                    org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                    true, false, 0.0f, 1.0f, true);
            pipeline = pipelines.graphicsPipeline(request);
            if (fsByShape == null) {
                fsByShape = new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
                fullscreenPipelines.put(key, fsByShape);
            }
            fsByShape.put(fsKey, pipeline);
        }

        // 3. Execute the pass at half resolution into the scratch targets.
        try (MemoryStack stack = MemoryStack.stackPush()) {
            beginRendering(cmd, stack, halfTargets, null);
            try {
                PackPipelineFactory.bindGraphics(cmd, pipeline, halfTargets.width(), halfTargets.height());
                if (halfResPlan.fragCoordScaled()) {
                    // Maps half-res pixel center (ix+0.5, iy+0.5) to full-res (2*ix+1.5, 2*iy+1.5),
                    // hitting the 2x2 block interior and exact (W-0.5, H-0.5) at the top-right corner.
                    vkCmdPushConstants(cmd, descriptors.pipelineLayout(key),
                            PackDescriptorManager.PACK_PUSH_STAGE_FLAGS, 0,
                            stack.floats(2.0f, 0.5f));
                }
                bindSet(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, key, slot, env,
                        PackStageSlice.FULLSCREEN);
                vkCmdDraw(cmd, 3, 1, 0, 0);
                DrawCounters.notePackDraw(cmd.address());
                org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK19Draw(cmd.address(),
                        pipeline, 0L, 0L, 3L, 1L,
                        org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_CLASS_PACK, 0, 0);
            } finally {
                endRendering(cmd);
            }
        }

        // 4. Transition scratch targets to SHADER_READ_ONLY_OPTIMAL, ensure depth/guide inputs are
        //    readable, and transition full-res destination outputs to COLOR_ATTACHMENT_OPTIMAL.
        boolean needsDepth = false;
        boolean needsColor0Guide = false;
        for (int i = 0; i < outputs.size(); i++) {
            attachments.transitionHalfResToSampled(halfResScratchList.get(i));
            String outName = outputs.get(i);
            // PackBilateralUpsampler overwrites every pixel with blending off and LOAD_OP_DONT_CARE.
            attachments.transitionToAttachment(cmd, outName, flipTargets.contains(outName), true);
            PackExecutionPlan.UpsampleMode mode = halfResPlan.outputUpsamples().getOrDefault(
                    org.soutalab.facet.core.shader.PackImageNames.canonical(outName),
                    PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL);
            if (mode == PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL
                    || mode == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED) {
                needsDepth = true;
            }
            if (mode == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED) {
                needsColor0Guide = true;
            }
        }
        if (needsDepth && attachments.has("depthtex0")) {
            attachments.transitionReadToSampled(cmd, "depthtex0", false);
        }
        if (needsColor0Guide && attachments.has("colortex0")) {
            attachments.transitionReadToSampled(cmd, "colortex0", false);
        }
        attachments.flushBarriers(cmd);

        // The upsampler's sets live as long as the graph epoch, so the epoch must already
        // reflect this frame's retired views. A no-op once the frame has checked.
        checkGraphRetirements();

        // 5. Acquire full-res destination views (updates clearArmed / mipDirty identically to full-res)
        //    and run the graphics upsampler per output target.
        ActiveRenderTargets fullTargets = attachments.activeTargets(outputs, true, flipTargets);
        long fullDepthView = (needsDepth && attachments.has("depthtex0"))
                ? attachments.readView("depthtex0") : VK_NULL_HANDLE;
        long fullColor0GuideView = (needsColor0Guide && attachments.has("colortex0"))
                ? attachments.readView("colortex0") : VK_NULL_HANDLE;
        var fs = frameState();
        float nearPlane = fs.nearPlane;
        float farPlane = fs.farPlane;

        List<ActiveRenderTargets.RenderTargetView> fullColorViews = fullTargets.colorAttachments();
        boolean fusedDispatched = false;
        if (outputs.size() == 2 && fullColorViews.size() == 2
                && fullDepthView != VK_NULL_HANDLE && fullColor0GuideView != VK_NULL_HANDLE) {
            String out0 = outputs.get(0);
            String out1 = outputs.get(1);
            PackExecutionPlan.UpsampleMode mode0 = halfResPlan.outputUpsamples().getOrDefault(
                    org.soutalab.facet.core.shader.PackImageNames.canonical(out0),
                    PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL);
            PackExecutionPlan.UpsampleMode mode1 = halfResPlan.outputUpsamples().getOrDefault(
                    org.soutalab.facet.core.shader.PackImageNames.canonical(out1),
                    PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL);
            int w0 = attachments.width(out0), h0 = attachments.height(out0);
            int w1 = attachments.width(out1), h1 = attachments.height(out1);
            if (w0 == w1 && h0 == h1) {
                int guidedIdx = -1;
                int auxIdx = -1;
                if (mode0 == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED
                        && mode1 == PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL) {
                    guidedIdx = 0;
                    auxIdx = 1;
                } else if (mode1 == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED
                        && mode0 == PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL) {
                    guidedIdx = 1;
                    auxIdx = 0;
                }
                if (guidedIdx >= 0) {
                    PackAttachments.HalfResScratch guidedScratch = halfResScratchList.get(guidedIdx);
                    PackAttachments.HalfResScratch auxScratch = halfResScratchList.get(auxIdx);
                    ActiveRenderTargets.RenderTargetView guidedDst = fullColorViews.get(guidedIdx);
                    ActiveRenderTargets.RenderTargetView auxDst = fullColorViews.get(auxIdx);
                    bilateralUpsampler.recordFusedGuidedBilateralUpsample(
                            cmd, slot, graphEpochAtFrameHead, graphPoolRetires,
                            guidedDst.format(), guidedDst.imageViewHandle(),
                            auxDst.format(), auxDst.imageViewHandle(),
                            guidedScratch.view, auxScratch.view,
                            fullDepthView, fullColor0GuideView,
                            guidedScratch.width, guidedScratch.height,
                            w0, h0, nearPlane, farPlane);
                    fusedDispatched = true;
                }
            }
        } else if (outputs.size() == 3 && fullColorViews.size() == 3
                && fullDepthView != VK_NULL_HANDLE && fullColor0GuideView != VK_NULL_HANDLE) {
            int w0 = attachments.width(outputs.get(0)), h0 = attachments.height(outputs.get(0));
            boolean sameSize = attachments.width(outputs.get(1)) == w0 && attachments.height(outputs.get(1)) == h0
                    && attachments.width(outputs.get(2)) == w0 && attachments.height(outputs.get(2)) == h0;
            if (sameSize) {
                int guidedIdx = -1;
                int aux0Idx = -1;
                int aux1Idx = -1;
                boolean allMatch = true;
                for (int i = 0; i < 3; i++) {
                    PackExecutionPlan.UpsampleMode m = halfResPlan.outputUpsamples().getOrDefault(
                            org.soutalab.facet.core.shader.PackImageNames.canonical(outputs.get(i)),
                            PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL);
                    if (m == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED && guidedIdx < 0) {
                        guidedIdx = i;
                    } else if (m == PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL) {
                        if (aux0Idx < 0) {
                            aux0Idx = i;
                        } else if (aux1Idx < 0) {
                            aux1Idx = i;
                        } else {
                            allMatch = false;
                        }
                    } else {
                        allMatch = false;
                    }
                }
                if (allMatch && guidedIdx >= 0 && aux0Idx >= 0 && aux1Idx >= 0) {
                    PackAttachments.HalfResScratch guidedScratch = halfResScratchList.get(guidedIdx);
                    PackAttachments.HalfResScratch aux0Scratch = halfResScratchList.get(aux0Idx);
                    PackAttachments.HalfResScratch aux1Scratch = halfResScratchList.get(aux1Idx);
                    ActiveRenderTargets.RenderTargetView guidedDst = fullColorViews.get(guidedIdx);
                    ActiveRenderTargets.RenderTargetView aux0Dst = fullColorViews.get(aux0Idx);
                    ActiveRenderTargets.RenderTargetView aux1Dst = fullColorViews.get(aux1Idx);
                    bilateralUpsampler.recordFusedGuided2BilateralUpsample(
                            cmd, slot, graphEpochAtFrameHead, graphPoolRetires,
                            guidedDst.format(), guidedDst.imageViewHandle(),
                            aux0Dst.format(), aux0Dst.imageViewHandle(),
                            aux1Dst.format(), aux1Dst.imageViewHandle(),
                            guidedScratch.view, aux0Scratch.view, aux1Scratch.view,
                            fullDepthView, fullColor0GuideView,
                            guidedScratch.width, guidedScratch.height,
                            w0, h0, nearPlane, farPlane);
                    fusedDispatched = true;
                }
            }
        }
        for (int i = 0; !fusedDispatched && i < outputs.size() && i < fullColorViews.size(); i++) {
            String outName = outputs.get(i);
            PackAttachments.HalfResScratch scratch = halfResScratchList.get(i);
            ActiveRenderTargets.RenderTargetView dstView = fullColorViews.get(i);
            PackExecutionPlan.UpsampleMode mode = halfResPlan.outputUpsamples().getOrDefault(
                    org.soutalab.facet.core.shader.PackImageNames.canonical(outName),
                    PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL);
            long guideView = (mode == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED)
                    ? fullColor0GuideView : VK_NULL_HANDLE;
            if (mode == PackExecutionPlan.UpsampleMode.DEPTH_COLOR_GUIDED
                    && guideView == VK_NULL_HANDLE) {
                mode = PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL;
            }
            if (mode == PackExecutionPlan.UpsampleMode.DEPTH_BILATERAL
                    && fullDepthView == VK_NULL_HANDLE) {
                mode = PackExecutionPlan.UpsampleMode.BILINEAR;
            }
            bilateralUpsampler.recordUpsample(
                    cmd, slot, graphEpochAtFrameHead, graphPoolRetires, mode,
                    dstView.format(), dstView.imageViewHandle(),
                    scratch.view, fullDepthView, guideView,
                    scratch.width, scratch.height,
                    attachments.width(outName), attachments.height(outName),
                    nearPlane, farPlane);
        }

        // Indexed loop, not forEach(attachments::flip): the bound method
        // reference and the list iterator both allocated per pass (#1822).
        for (int flipIdx = 0; flipIdx < flipTargets.size(); flipIdx++) {
            attachments.flip(flipTargets.get(flipIdx));
        }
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
                                       ActiveRenderTargets targets, boolean borrowed,
                                       float vpX, float vpY, float vpW, float vpH) {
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
        vkCmdPushConstants(cmd, descriptors.pipelineLayout(key),
                PackDescriptorManager.PACK_PUSH_STAGE_FLAGS, 0,
                stack.floats(PresentFlip.fragCoordScale(borrowed),
                        PresentFlip.fragCoordBias(borrowed, height)));
    }

    /** The fullscreen path's clear-colour scratch, twin of {@link #lane1ClearColorsScratch}. */
    private float[][] fullscreenClearColorsScratch = new float[0][];

    private float[][] clearColorsOf(List<String> outputs) {
        // P-2 (q-facet-v040-0667): serve the clear colours from the executor's
        // reused scratch instead of allocating an outer array (plus one
        // float[4] per fog-cleared output) on every fullscreen pass of every
        // frame. The only reader (beginRendering, both call sites below)
        // consumes the values synchronously before this method can run again,
        // the same discipline the Lane 1 path's scratch already relies on.
        // Slots past the filled prefix are nulled exactly as the fresh array's
        // untouched slots were.
        float[][] clearColors = fullscreenClearColorsScratch;
        if (clearColors.length < outputs.size()) {
            float[][] grown = new float[outputs.size()][];
            System.arraycopy(clearColors, 0, grown, 0, clearColors.length);
            clearColors = grown;
            fullscreenClearColorsScratch = grown;
        }
        int colorIndex = 0;
        for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
            var output = outputs.get(outputIdx);
            var spec = attachments.specOrNull(output);
            if (spec != null && !PackAttachments.isDepth(spec)) {
                if (clearColors[colorIndex] == null) {
                    clearColors[colorIndex] = new float[4];
                }
                resolvedClearColor(spec, clearColors[colorIndex]);
                colorIndex++;
            }
        }
        for (int i = colorIndex; i < outputs.size(); i++) {
            clearColors[i] = null;
        }
        return clearColors;
    }

    /**
     * The clear colour a target actually clears with this frame: a fog-cleared
     * target (the Iris default for {@code colortex0} with no pack directive)
     * resolves against the frame state's fog colour; every other target uses
     * its spec colour unchanged.
     */
    /**
     * Reusable command stream for the LOD tier-1 compose pass (#1822 next30,
     * census rank 26): the anonymous {@code VulkanCommandStream} this replaces
     * allocated per compose call. The callee
     * ({@code Lane4LodFrontend.recordPackComposePass}) only calls
     * {@code nativeCommandBuffer()} / {@code frameSlot()} / {@code frameId()}
     * synchronously, so one executor-owned instance re-armed per call is
     * indistinguishable from a fresh one.
     */
    private static final class LodComposeStream implements VulkanCommandStream {
        private long commandBufferAddress;
        private int slot;
        private long frame;

        LodComposeStream reset(long commandBufferAddress, int slot, long frame) {
            this.commandBufferAddress = commandBufferAddress;
            this.slot = slot;
            this.frame = frame;
            return this;
        }

        @Override public long nativeCommandBuffer() { return commandBufferAddress; }
        @Override public void beginRendering(ActiveRenderTargets targets) {}
        @Override public void endRendering() {}
        @Override public void bindTerrainProgram(org.soutalab.facet.core.shader.TerrainStageProgram p) {}
        @Override public int frameSlot() { return slot; }
        @Override public long frameId() { return frame; }
    }

    private final LodComposeStream lodComposeStream = new LodComposeStream();

    private void runLodTier1Compose(VkCommandBuffer cmd,
                                    org.soutalab.facet.core.lod.PackLodDriver driver,
                                    int seatFrameSlot,
                                    long seatFrameId) {
        if (!attachments.has("colortex0") || !attachments.has("depthtex1")) {
            return;
        }
        attachments.transitionToAttachment(cmd, "colortex0", false);
        attachments.transitionReadToSampled(cmd, "depthtex1");
        attachments.flushBarriers(cmd);

        long colorView = attachments.readAttachmentView("colortex0");
        int colorFmt = attachments.formatOf("colortex0");
        long depth1View = attachments.readView("depthtex1");
        int w = attachments.width("colortex0");
        int h = attachments.height("colortex0");
        if (colorView == 0L || depth1View == 0L || w <= 0 || h <= 0) {
            return;
        }

        var fs = frameState();
        float[] mv = lodComposeMvScratch;
        float[] proj = lodComposeProjScratch;
        org.joml.Matrix4fc gmv = fs.gbufferModelView();
        mv[0] = gmv.m00(); mv[1] = gmv.m01(); mv[2] = gmv.m02(); mv[3] = gmv.m03();
        mv[4] = gmv.m10(); mv[5] = gmv.m11(); mv[6] = gmv.m12(); mv[7] = gmv.m13();
        mv[8] = gmv.m20(); mv[9] = gmv.m21(); mv[10] = gmv.m22(); mv[11] = gmv.m23();
        mv[12] = gmv.m30(); mv[13] = gmv.m31(); mv[14] = gmv.m32(); mv[15] = gmv.m33();
        org.joml.Matrix4fc gp = fs.gbufferProjection();
        proj[0] = gp.m00(); proj[1] = gp.m01(); proj[2] = gp.m02(); proj[3] = gp.m03();
        proj[4] = gp.m10(); proj[5] = gp.m11(); proj[6] = gp.m12(); proj[7] = gp.m13();
        proj[8] = gp.m20(); proj[9] = gp.m21(); proj[10] = gp.m22(); proj[11] = gp.m23();
        proj[12] = gp.m30(); proj[13] = gp.m31(); proj[14] = gp.m32(); proj[15] = gp.m33();

        var sun = fs.shadowLightPosition;
        var fog = fs.fogColor();
        float fogEnd = Math.max(128.0f, fs.farPlane);
        float fogStart = fogEnd * 0.55f;

        // #1822 next26->30: the compose stream is the executor's one reusable
        // LodComposeStream, re-armed per call; recordPackComposePass consumes
        // it synchronously and retains nothing.
        VulkanCommandStream stream = lodComposeStream.reset(cmd.address(), seatFrameSlot, seatFrameId);

        driver.recordPackComposePass(
                stream, seatFrameSlot, null,
                colorView, colorFmt, depth1View, 0L,
                w, h, mv, proj,
                sun.x(), sun.y(), sun.z(),
                fog.x(), fog.y(), fog.z(), fogStart, fogEnd);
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
        for (int outputIdx = 0; outputIdx < outputs.size(); outputIdx++) {
            var output = outputs.get(outputIdx);
            attachments.noteStorageWrite(output);
        }
        // The dispatch consumes the transitions above: they land first (P0-1).
        attachments.flushBarriers(cmd);

        IndirectPointer pointer = pack.computeIndirectPointers().get(passName);
        if (pointer != null) {
            FilledIndirectPointer filled = ssboArena.fill(pointer, lastViewWidth, lastViewHeight);
            // A scratch slot the fill just created owes its zero fill before
            // the dispatch below reads it as the indirect source.
            recordArenaZeroFills(cmd);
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
        ProgramInfo info = programs.get(key);
        int[] localSize = info != null && info.computeLocalSize != null
                ? info.computeLocalSize
                : SpirvReflection.reflect(words).computeLocalSize();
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
    /**
     * Whether the pass program {@code programKey} asks for {@code name}'s mip chain
     * (C-1a / B-2). Shadow targets follow pack-wide shadow mipmap directives and
     * stay enabled; registered passes with an empty {@code mipmappedInputs} list
     * return {@code false} for colour targets so mip generation is skipped.
     */
    private boolean mipRequested(String programKey, String name) {
        return isMipRequested(mipmappedInputsByProgram, programKey, name);
    }

    static boolean isMipRequested(Map<String, List<String>> mipmappedInputsByProgram,
                                  String programKey, String targetName) {
        if (targetName != null
                && (targetName.startsWith("shadowtex") || targetName.startsWith("shadowcolor"))) {
            return true;
        }
        List<String> needed = mipmappedInputsByProgram.get(programKey);
        return needed == null || needed.contains(targetName);
    }

    private void transitionProgramInputs(VkCommandBuffer cmd, String programKey) {
        transitionProgramInputs(cmd, programKey, null);
    }

    private void transitionProgramInputs(VkCommandBuffer cmd, String programKey,
                                         String readOnlyDepthTarget) {
        ProgramInfo info = programs.get(programKey);
        if (info == null) {
            return;
        }
        if (COMPILED_PACK_GRAPH) {
            transitionProgramInputsCompiled(cmd, programKey, info, readOnlyDepthTarget);
            return;
        }
        for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
            String name = info.nameByBinding.get(binding.binding());
            if (name == null || !attachments.has(name)) {
                continue;
            }
            switch (binding.kind()) {
                case STORAGE_IMAGE -> attachments.transitionReadToGeneral(cmd, name);
                case SAMPLED_IMAGE, COMBINED_IMAGE_SAMPLER -> {
                    if (readOnlyDepthTarget != null && readOnlyDepthTarget.equals(name)) {
                        attachments.transitionReadToDepthReadOnly(cmd, name);
                    } else {
                        long consumerStages =
                                PackAttachments.pipelineStageMaskForShaderStages(binding.stageMask());
                        attachments.transitionReadToSampled(cmd, name,
                                mipRequested(programKey, name), consumerStages);
                    }
                }
                default -> {
                }
            }
        }
    }

    /**
     * The compiled-graph form of {@link #transitionProgramInputs}
     * (final-form Step 7, probe only): the walk's per-binding derivation -
     * the name lookup, the attachment existence check, the consumer stage
     * mask, the mip answer - was flattened into {@link CompiledPackGraph}'s
     * op list from registration data that cannot change for this executor's
     * lifetime, so this loop only replays it, in the walk's order. The one
     * per-call input, the early-Z read-only depth target, is still compared
     * against each op's name at the call.
     */
    private void transitionProgramInputsCompiled(VkCommandBuffer cmd, String programKey,
                                                 ProgramInfo info, String readOnlyDepthTarget) {
        List<CompiledPackGraph.TransitionOp> ops = graphTransitionPlans.get(programKey);
        if (ops == null) {
            ops = CompiledPackGraph.buildTransitionOps(info.layoutBindings, info.nameByBinding,
                    attachments::has, programKey, mipmappedInputsByProgram);
            graphTransitionPlans.put(programKey, ops);
        }
        for (int opIdx = 0; opIdx < ops.size(); opIdx++) {
            var op = ops.get(opIdx);
            switch (op.kind()) {
                case STORAGE_IMAGE -> attachments.transitionReadToGeneral(cmd, op.name());
                case SAMPLED_IMAGE, COMBINED_IMAGE_SAMPLER -> {
                    if (readOnlyDepthTarget != null && readOnlyDepthTarget.equals(op.name())) {
                        attachments.transitionReadToDepthReadOnly(cmd, op.name());
                    } else {
                        attachments.transitionReadToSampled(cmd, op.name(),
                                op.mipNeeded(), op.consumerStages());
                    }
                }
                default -> {
                }
            }
        }
    }

    /**
     * Accumulates one pass-boundary memory barrier into the attachments'
     * pending set (P0-1): it records with the boundary's image transitions
     * as one {@code vkCmdPipelineBarrier2} at the next flush point, instead
     * of a standalone global barrier per pass edge. The {@code cmd}
     * parameter is retained for call-shape stability; the flush points
     * (rendering scopes, dispatches, terrain stages, copies) do the
     * recording.
     */
    private void applyBarrier(VkCommandBuffer cmd, PackExecutionPlan.BarrierSpec barrier) {
        if (barrier == null || barrier.equals(PackExecutionPlan.BarrierSpec.NONE)) {
            return;
        }
        attachments.accumulateMemoryBarrier(barrier);
    }

    // ------------------------------------------------------------------ descriptors

    /**
     * Records the SSBO arena's owed zero fills into {@code cmd}, with the
     * barrier that orders them before every later read of the arena in this
     * command buffer (shader reads and writes, and the indirect read of a
     * scratch slot). The arena is device-local (audit row S2), so a fresh
     * buffer's deterministic zero is a transfer fill, not a host write; the
     * debt exists only on allocation frames (the first frame, a resize, an
     * undeclared index's scratch), so the steady-state frame records none.
     */
    private String selectPackWorldDepthTarget() {
        return PackMainDepthSeed.selectWorldDepthTarget(
                attachments.hasDistinctDepthtex2(),
                attachments.readImage("depthtex2"), attachments.readLayout("depthtex2"),
                attachments.readImage("depthtex1"), attachments.readLayout("depthtex1"),
                attachments.readImage("depthtex0"), attachments.readLayout("depthtex0"));
    }

    private void recordPackHiZFromDepth(VkCommandBuffer cmd, int slot) {
        boolean staticSceneEligible = currentFrameHiZStaticEligible;
        long terrainGen = currentFrameHiZTerrainGen;
        long shadowCasterFingerprint = currentFrameHiZShadowFingerprint;
        long resizeGen = currentFrameHiZResizeGen;
        String dimensionName = currentFrameHiZDimension;
        double camX = currentFrameHiZCamX;
        double camY = currentFrameHiZCamY;
        double camZ = currentFrameHiZCamZ;
        // #1542: Prefer hand-free opaque world depth (depthtex2, or depthtex1 when
        // HandPass does not echo into it) over depthtex0 so close-up first-person hand
        // depth never pollutes the Hi-Z pyramid and culls world entities/terrain.
        String depthTarget = selectPackWorldDepthTarget();
        if (depthTarget == null) {
            lastPackHiZValid = false;
            return;
        }
        long depthImg = attachments.readImage(depthTarget);
        if (depthImg != VK_NULL_HANDLE) {
            int w = attachments.widthOf(depthTarget);
            int h = attachments.heightOf(depthTarget);
            int fmt = attachments.formatOf(depthTarget);
            int layout = attachments.readLayout(depthTarget);
            if (w > 0 && h > 0 && fmt != 0 && layout != VK_IMAGE_LAYOUT_UNDEFINED) {
                if (staticSceneEligible && lastPackHiZValid
                        && depthTarget.equals(lastPackHiZTarget)
                        && depthImg == lastPackHiZImage
                        && w == lastPackHiZWidth
                        && h == lastPackHiZHeight
                        && fmt == lastPackHiZFormat
                        && resizeGen == lastPackHiZResizeGen
                        && terrainGen == lastPackHiZTerrainGen
                        && graphPoolRetires == lastPackHiZGraphEpoch
                        && shadowCasterFingerprint == lastPackHiZShadowFingerprint
                        && java.util.Objects.equals(dimensionName, lastPackHiZDimension)
                        && Double.doubleToRawLongBits(camX) == Double.doubleToRawLongBits(lastPackHiZCamX)
                        && Double.doubleToRawLongBits(camY) == Double.doubleToRawLongBits(lastPackHiZCamY)
                        && Double.doubleToRawLongBits(camZ) == Double.doubleToRawLongBits(lastPackHiZCamZ)
                        && java.util.Arrays.equals(packViewProjArr, lastPackHiZViewProj)) {
                    packHiZSkippedFrames++;
                    return;
                }
                if (activeTerrainDriver().recordPackHiZBuild(cmd.address(), depthImg, w, h, fmt, layout, slot)) {
                    // C-2a: the Hi-Z build leaves the depth target in SHADER_READ_ONLY_OPTIMAL
                    // (it only samples it), never in GENERAL - the round trip to a
                    // storage layout is what forced Gen9.5 to decompress and resync
                    // the Hi-Z/CCS state every frame. Publishing the layout here keeps
                    // the tracker's next boundary a no-op.
                    attachments.noteReadLayout(depthTarget, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                    lastPackHiZValid = true;
                    lastPackHiZTarget = depthTarget;
                    lastPackHiZImage = depthImg;
                    lastPackHiZWidth = w;
                    lastPackHiZHeight = h;
                    lastPackHiZFormat = fmt;
                    lastPackHiZResizeGen = resizeGen;
                    lastPackHiZTerrainGen = terrainGen;
                    lastPackHiZGraphEpoch = graphPoolRetires;
                    lastPackHiZShadowFingerprint = shadowCasterFingerprint;
                    lastPackHiZDimension = dimensionName;
                    lastPackHiZCamX = camX;
                    lastPackHiZCamY = camY;
                    lastPackHiZCamZ = camZ;
                    System.arraycopy(packViewProjArr, 0, lastPackHiZViewProj, 0, 16);
                } else {
                    lastPackHiZValid = false;
                }
            } else {
                lastPackHiZValid = false;
            }
        } else {
            lastPackHiZValid = false;
        }
    }

    private void recordPackDepthSeedToMainTarget(VkCommandBuffer cmd, int slot,
                                                 PackDepthSeedSnapshot snapshot) {
        ActiveRenderTargets mainTargets = snapshot != null
                ? snapshot.mainTargets()
                : org.soutalab.facet.vulkan.DirectGlFrameBridge.mainTargets();
        org.soutalab.facet.vulkan.DirectGlFrameBridge.MainImages mainImages = snapshot != null
                ? snapshot.mainImages()
                : org.soutalab.facet.vulkan.DirectGlFrameBridge.mainImages();
        boolean borrowed = snapshot != null
                ? snapshot.mainTargetBorrowed()
                : FrameCoordinator.mainTargetFlipLatchedAny();
        // P-4: validate main depth target before emitting any layout transition / barrier so
        // an unbound bridge never leaves a stray transition on the pack depth attachment.
        if (mainTargets == null || mainTargets.depthAttachment() == null
                || mainTargets.width() <= 0 || mainTargets.height() <= 0
                || mainImages == null || mainImages.depthImage() == VK_NULL_HANDLE) {
            return;
        }
        String depthTarget = selectPackWorldDepthTarget();
        if (depthTarget == null) {
            return;
        }
        long srcDepthView = attachments.readView(depthTarget);
        if (srcDepthView == VK_NULL_HANDLE) {
            return;
        }
        attachments.transitionReadToSampled(cmd, depthTarget);
        attachments.flushBarriers(cmd);
        mainDepthSeed.record(cmd, slot, srcDepthView, mainTargets, mainImages, borrowed);
    }

    private void recordArenaZeroFills(VkCommandBuffer cmd) {
        List<PackSsboArena.PendingZeroFill> fills = ssboArena.drainPendingZeroFills();
        if (fills.isEmpty()) {
            return;
        }
        // #1822 next32: index loop - the drained list is consumed synchronously
        // here and discarded, so the for-each iterator is pure per-call waste
        // on the frames that owe fills.
        for (int i = 0; i < fills.size(); i++) {
            PackSsboArena.PendingZeroFill fill = fills.get(i);
            vkCmdFillBuffer(cmd, fill.buffer(), 0L, fill.sizeBytes(), 0);
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkMemoryBarrier2.Buffer barrier =
                    org.lwjgl.vulkan.VkMemoryBarrier2.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .srcStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT)
                    .srcAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT)
                    .dstStageMask(org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT)
                    .dstAccessMask(org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_READ_BIT
                            | org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT
                            | org.lwjgl.vulkan.VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            org.lwjgl.vulkan.VkDependencyInfo dep = org.lwjgl.vulkan.VkDependencyInfo.calloc(stack)
                    .sType$Default()
                    .pMemoryBarriers(barrier);
            org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(cmd, dep);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        }
    }

    // Reusable native buffers for zero-allocation descriptor binds and draw-index push constants
    // on the Lane 2 window hot path (C-12, q-facet-v040-0765).
    private final java.nio.LongBuffer descriptorSetBind1 =
            org.lwjgl.BufferUtils.createLongBuffer(1);
    private final long descriptorSetBind1Addr =
            org.lwjgl.system.MemoryUtil.memAddress(descriptorSetBind1);
    private final java.nio.LongBuffer descriptorSetBind2 =
            org.lwjgl.BufferUtils.createLongBuffer(2);
    private final long descriptorSetBind2Addr =
            org.lwjgl.system.MemoryUtil.memAddress(descriptorSetBind2);
    private final java.nio.ByteBuffer windowPushBuf =
            org.lwjgl.BufferUtils.createByteBuffer(Integer.BYTES)
                    .order(java.nio.ByteOrder.nativeOrder());
    private final long windowPushBufAddr =
            org.lwjgl.system.MemoryUtil.memAddress(windowPushBuf);
    private PackFrameEnvironment cachedEnvTextureOwner;
    private long cachedEnvTextureStamp;

    private long lastPreparedSet0;

    private long prepareSet0(String programKey, int slot, PackFrameEnvironment env, PackStageSlice slice) {
        bindSet(null, VK_PIPELINE_BIND_POINT_GRAPHICS, programKey, slot, env, slice);
        return lastPreparedSet0;
    }

    private void bindSet(VkCommandBuffer cmd, int bindPoint, String programKey,
                         int slot, PackFrameEnvironment env, PackStageSlice slice) {
        long set = descriptors.set(programKey, slot);
        ProgramInfo info = programs.get(programKey);
        boolean cacheable = info != null && slot >= 0 && slot < framesInFlight;
        int flag = cacheable ? slot * SLICE_COUNT + slice.ordinal() : -1;
        if (COMPILED_PACK_GRAPH && cacheable
                && tryGraphBind(cmd, bindPoint, programKey, info, flag, slot, env, slice)) {
            return;
        }
        if (recordingFsChain) {
            fsChainUsedMutableSet = true;
        }
        long stamp = 0L;
        if (cacheable) {
            // U-2: while every input resolution reads is unchanged since the
            // snapshot for this (slot, slice) was resolved, the set already
            // carries exactly those writes - skip the resolution and the
            // write diff, and record only the bind below (or return via
            // lastPreparedSet0 when cmd == null for merged Set 0+1 bind).
            stamp = resolutionStamp(info, slot, env);
            if (info.writtenBySlotSlice[flag]
                    && info.lastWritesBySlotSlice[flag] != null
                    && info.resolvedStampBySlotSlice[flag] == stamp) {
                org.soutalab.facet.vulkan.BackendCallCounters.noteU2StampHit();
                u2StampHits++;
                // K-13: the skipped resolution would have re-noted every
                // fallback its writes fell to; replay the stored notes so
                // the census keeps its per-resolution counting.
                java.util.List<PackTextures.FallbackReason> notes =
                        info.fallbackNotesBySlotSlice[flag];
                if (notes != null) {
                    // #1822 next32: index loop - the stored notes list itself is
                    // retained beside the snapshot (see the capture below) and
                    // stays; only the replay's iterator allocation goes.
                    for (int i = 0; i < notes.size(); i++) {
                        PackTextures.noteFallback(notes.get(i), currentFrameId);
                    }
                }
                lastPreparedSet0 = set;
                if (cmd != null) {
                    descriptorSetBind1.put(0, set);
                    nvkCmdBindDescriptorSets(cmd, bindPoint, descriptors.pipelineLayout(programKey),
                            0, 1, descriptorSetBind1Addr, 0, 0L);
                }
                return;
            }
            u2StampMisses++;
        } else {
            u2StampUncacheable++;
        }
        if (cacheable) {
            org.soutalab.facet.vulkan.BackendCallCounters.noteU2StampMiss();
        }
        List<PackDescriptorManager.Write> resolved = resolveWrites(programKey, slot, env, slice);
        capturingFallbacks = false;
        if (cacheable) {
            // K-13: keep the resolution's fallback notes beside its snapshot.
            // A slot's existing notes list is refilled in place (the list is
            // owned by this slot and its stale contents are superseded now).
            List<PackTextures.FallbackReason> existingNotes =
                    info.fallbackNotesBySlotSlice[flag];
            info.fallbackNotesBySlotSlice[flag] = existingNotes != null
                    ? reuseFallbackNotes(existingNotes)
                    : fallbackCaptureScratch.isEmpty()
                            ? null : new java.util.ArrayList<>(fallbackCaptureScratch);
        }
        if (!cacheable) {
            descriptors.writeSet(set, resolved);
        } else {
            long resizeGen = attachments.resizeGeneration();
            boolean forceFull = !info.writtenBySlotSlice[flag]
                    || info.writtenResizeGenBySlotSlice[flag] != resizeGen
                    || info.lastWritesBySlotSlice[flag] == null
                    || info.lastWritesBySlotSlice[flag].length != resolved.size();
            if (forceFull) {
                descriptors.writeSet(set, resolved);
                PackDescriptorManager.Write[] snapshot = info.lastWritesBySlotSlice[flag];
                if (snapshot == null || snapshot.length != resolved.size()) {
                    snapshot = new PackDescriptorManager.Write[resolved.size()];
                    for (int i = 0; i < snapshot.length; i++) {
                        snapshot[i] = new PackDescriptorManager.Write();
                    }
                    info.lastWritesBySlotSlice[flag] = snapshot;
                }
                for (int i = 0; i < resolved.size(); i++) {
                    snapshot[i].copyFrom(resolved.get(i));
                }
                info.writtenBySlotSlice[flag] = true;
                info.writtenResizeGenBySlotSlice[flag] = resizeGen;
            } else {
                // P1-4: diff against the last written descriptor snapshot for this
                // (slot, slice) so steady-state frames emit 0 vkUpdateDescriptorSets
                // calls and ping-pong / dynamic-handle changes update only the diff.
                PackDescriptorManager.Write[] snapshot = info.lastWritesBySlotSlice[flag];
                ArrayList<PackDescriptorManager.Write> diff = diffWritesScratch;
                diff.clear();
                for (int i = 0; i < resolved.size(); i++) {
                    PackDescriptorManager.Write cur = resolved.get(i);
                    if (!cur.matches(snapshot[i])) {
                        diff.add(cur);
                        snapshot[i].copyFrom(cur);
                    }
                }
                if (!diff.isEmpty()) {
                    descriptors.writeSet(set, diff);
                }
            }
            // The set now carries the snapshot's writes, resolved from the
            // inputs the stamp was taken over (U-2).
            info.resolvedStampBySlotSlice[flag] = stamp;
        }
        lastPreparedSet0 = set;
        if (cmd != null) {
            descriptorSetBind1.put(0, set);
            nvkCmdBindDescriptorSets(cmd, bindPoint, descriptors.pipelineLayout(programKey),
                    0, 1, descriptorSetBind1Addr, 0, 0L);
        }
    }

    /**
     * Serves one set-0 bind from the compiled graph's pre-bound variants
     * (final-form Step 7). Returns false when the seat cannot be served -
     * it has no variant table (graph off), its variant budget is spent
     * for this bind's phase, or the variant pool is exhausted - and the
     * caller falls back to the legacy
     * shared-set path, whose snapshot bookkeeping this method never
     * touches: the two mechanisms own disjoint sets, so a fallback bind and
     * a variant bind of one seat cannot contaminate each other's contents.
     *
     * <p>H3 (NEON-FINALFORM 問4-H3), cap revision q-0978: the variant key
     * is the seat's flip phase as a long phase key - the read-side
     * parities of the ping-pong targets this program can read, masked out
     * of the live ping-pong state by
     * {@link PackAttachments#pingPongStateHashMasked} over the program's
     * C-11 read mask - looked up by linear comparison over the seat's
     * built variants (at most {@link CompiledPackGraph#MAX_VARIANTS_PER_SEAT}).
     * The seat's structure stamp, the U-2 resolution stamp minus its
     * ping-pong component ({@link #structureStamp}), guards the seat as a
     * whole and never enters the key. The pair is exactly as strong as
     * the stamp it replaces: for up to 64 targets the masked hash is the
     * parity pattern itself, a lossless compression of the stamp's masked
     * parity component, and the structure stamp folds every other
     * component verbatim, so a phase hit under an unchanged structure
     * stamp carries exactly the writes resolution would reproduce. What
     * the graph adds over the stamp cache is that a flip back to a
     * previously seen phase is served by the set pre-bound for it, with
     * no resolution and no descriptor update at all. A phase the seat's
     * budget cannot admit falls back per bind only - the built variants
     * keep serving theirs.
     */
    private boolean tryGraphBind(VkCommandBuffer cmd, int bindPoint, String programKey,
                                 ProgramInfo info, int flag, int slot,
                                 PackFrameEnvironment env, PackStageSlice slice) {
        if (info.graphVariantsBySlotSlice == null) {
            return false;
        }
        checkGraphRetirements();
        CompiledPackGraph.Variant[] variants = info.graphVariantsBySlotSlice[flag];
        long structure = structureStamp(info, slot, env);
        if (!info.graphStructureSetBySlotSlice[flag]
                || info.graphStructureBySlotSlice[flag] != structure) {
            // The seat's structural inputs moved (or were never taken):
            // its variants name stale writes. Drop them; the phases this
            // frame needs rebuild below, the rest on first use.
            if (clearGraphSeat(info, flag)) {
                graphSeatDrops++;
            }
            info.graphStructureBySlotSlice[flag] = structure;
            info.graphStructureSetBySlotSlice[flag] = true;
        }
        long phaseKey = attachments.pingPongStateHashMasked(
                info.pingPongReadMaskLow, info.pingPongReadMaskExtra);
        int builtCount = info.graphBuiltCountsBySlotSlice[flag];
        CompiledPackGraph.Variant variant =
                CompiledPackGraph.findByPhaseKey(variants, builtCount, phaseKey);
        if (variant != null) {
            graphHits++;
            // K-13, as on a U-2 stamp hit: replay the resolution's fallback
            // notes so the census keeps its per-resolution counting.
            if (variant.fallbackNotes != null) {
                // #1822 next32: index loop, as in bindSet - the variant's notes
                // list is retained for the variant's lifetime and stays; only
                // the replay's iterator allocation goes.
                for (int i = 0; i < variant.fallbackNotes.size(); i++) {
                    PackTextures.noteFallback(variant.fallbackNotes.get(i), currentFrameId);
                }
            }
            lastPreparedSet0 = variant.set;
            if (cmd != null) {
                descriptorSetBind1.put(0, variant.set);
                nvkCmdBindDescriptorSets(cmd, bindPoint, descriptors.pipelineLayout(programKey),
                        0, 1, descriptorSetBind1Addr, 0, 0L);
            }
            return true;
        }
        if (!CompiledPackGraph.admitsVariant(builtCount)) {
            // The seat's realised-phase budget is spent: this bind alone
            // rides the legacy path (q-0978 per-bind fallback). The built
            // variants keep serving their phases, and a later structure
            // change re-opens the budget by clearing the seat.
            graphBudgetMisses++;
            return false;
        }
        variant = variants[builtCount];
        long graphSet = descriptors.graphSet(programKey);
        if (graphSet == 0L) {
            // The variant pool is exhausted - the orphaned sets of dropped
            // seats are only reclaimable whole. Retire the pool (UO-2) and
            // let this bind ride the legacy path; later binds rebuild in
            // the fresh pool.
            retireGraphPoolAndClear();
            return false;
        }
        List<PackDescriptorManager.Write> resolved = resolveWrites(programKey, slot, env, slice);
        capturingFallbacks = false;
        // K-13: keep the resolution's fallback notes beside its variant; a
        // variant slot's existing list is refilled in place when the slot is
        // rebuilt after a seat clear.
        List<PackTextures.FallbackReason> existingNotes = variant.fallbackNotes;
        List<PackTextures.FallbackReason> notes = existingNotes != null
                ? reuseFallbackNotes(existingNotes)
                : fallbackCaptureScratch.isEmpty()
                        ? null : new java.util.ArrayList<>(fallbackCaptureScratch);
        descriptors.writeSet(graphSet, resolved);
        variant.set = graphSet;
        variant.phaseKey = phaseKey;
        variant.viewHandles = harvestViewHandles(resolved);
        variant.fallbackNotes = notes;
        variant.built = true;
        info.graphBuiltCountsBySlotSlice[flag]++;
        graphBuilds++;
        for (long handle : variant.viewHandles) {
            graphLiveHandles.add(handle);
        }
        lastPreparedSet0 = graphSet;
        if (cmd != null) {
            descriptorSetBind1.put(0, graphSet);
            nvkCmdBindDescriptorSets(cmd, bindPoint, descriptors.pipelineLayout(programKey),
                    0, 1, descriptorSetBind1Addr, 0, 0L);
        }
        return true;
    }

    /**
     * The once-per-frame retirement check (H3): drains the context's
     * handle-carrying retirement records since the last check and retires
     * the variant pool only when a retirement names a view or sampler a
     * live variant references - or carries no handle at all, the
     * conservative unattributed form. The pre-H3 code dropped the whole
     * table on ANY retire-generation move, and the context retires views
     * for every GL texture in the game, so steady flight rebuilt every
     * variant whenever an unrelated texture recycled a sampler or a view.
     */
    private void checkGraphRetirements() {
        if (graphRetireCheckedFrame == currentFrameId) {
            return;
        }
        graphRetireCheckedFrame = currentFrameId;
        graphRetireChecks++;
        context.drainRetiredViewsInto(graphRetireDrain, graphRetireWatermark);
        graphRetireWatermark = graphRetireDrain.watermark();
        if (graphRetireDrain.count() == 0 && !graphRetireDrain.unattributed()) {
            return;
        }
        boolean hit = graphRetireDrain.unattributed();
        if (!hit) {
            for (int i = 0; i < graphRetireDrain.count(); i++) {
                if (graphLiveHandles.contains(graphRetireDrain.handleAt(i))) {
                    hit = true;
                    break;
                }
            }
        }
        if (hit) {
            graphRetireHits++;
            retireGraphPoolAndClear();
        }
    }

    /**
     * Puts the view a saved chain draws into under the retirement check, next to the views it samples.
     * The chain's key names the view by handle, and a driver may reuse a destroyed view's handle for a
     * new image: without this, a chain saved before a swapchain rebuild could match the new image and
     * replay its draws into the destroyed one.
     */
    void saveChainOutput(CachedFullscreenChain entry, long view, boolean flipped) {
        entry.graphEpoch = graphPoolRetires;
        entry.swapchainColorView = view;
        entry.mainTargetBorrowed = flipped;
        if (view != 0L) {
            graphLiveHandles.add(view);
        }
    }

    boolean matchesChainOutput(CachedFullscreenChain entry, long view, boolean flipped) {
        return entry.graphEpoch == graphPoolRetires
                && entry.swapchainColorView == view
                && entry.mainTargetBorrowed == flipped;
    }

    /**
     * Drops one seat's variants; their pool sets are orphaned and
     * reclaimed at the next pool retire. Returns whether any live variant
     * was dropped. The seat's handles stay in {@link #graphLiveHandles}
     * (an over-approximation - a drop is always safe).
     */
    private boolean clearGraphSeat(ProgramInfo info, int flag) {
        CompiledPackGraph.Variant[] variants = info.graphVariantsBySlotSlice[flag];
        int builtCount = info.graphBuiltCountsBySlotSlice[flag];
        for (int i = 0; i < builtCount; i++) {
            CompiledPackGraph.Variant variant = variants[i];
            variant.built = false;
            variant.set = 0L;
            variant.phaseKey = 0L;
            variant.viewHandles = null;
            if (variant.fallbackNotes != null) {
                variant.fallbackNotes.clear();
            }
        }
        info.graphBuiltCountsBySlotSlice[flag] = 0;
        return builtCount > 0;
    }

    /** Retires the variant pool and drops every variant table (UO-2). */
    private void retireGraphPoolAndClear() {
        graphPoolRetires++;
        descriptors.retireGraphPool();
        graphLiveHandles.clear();
        for (ProgramInfo program : programs.values()) {
            if (program.graphVariantsBySlotSlice == null) {
                continue;
            }
            for (int seat = 0; seat < program.graphVariantsBySlotSlice.length; seat++) {
                clearGraphSeat(program, seat);
            }
            java.util.Arrays.fill(program.graphStructureSetBySlotSlice, false);
        }
    }

    /** The distinct nonzero view/sampler handles one resolved write list names (H3). */
    private static long[] harvestViewHandles(List<PackDescriptorManager.Write> resolved) {
        long[] handles = new long[resolved.size() * 2];
        int count = 0;
        for (PackDescriptorManager.Write write : resolved) {
            long view = write.imageView();
            if (view != 0L && !containsHandle(handles, count, view)) {
                handles[count++] = view;
            }
            long sampler = write.sampler();
            if (sampler != 0L && !containsHandle(handles, count, sampler)) {
                handles[count++] = sampler;
            }
        }
        return count == handles.length ? handles : java.util.Arrays.copyOf(handles, count);
    }

    private static boolean containsHandle(long[] handles, int count, long handle) {
        for (int i = 0; i < count; i++) {
            if (handles[i] == handle) {
                return true;
            }
        }
        return false;
    }

    /**
     * The H3 structure stamp: every component of the U-2 resolution stamp
     * except its ping-pong parity term, folded in the same order. The
     * compiled-graph seats guard their variants with it; the legacy path
     * keeps the full {@link #resolutionStamp}. The two folds must stay
     * component-identical apart from the parity term - together with the
     * flip phase (the parity term's lossless compression) the pair is
     * exactly the stamp's soundness contract.
     */
    private long structureStamp(ProgramInfo info, int slot, PackFrameEnvironment env) {
        long stamp = structureBase() * 31 + (attachments.isShadowTex1AliasedToShadowTex0() ? 1L : 0L);
        if (env != null) {
            stamp = stamp * 31 + envTextureStamp(env);
        }
        if (info.hasFetchBindings) {
            org.soutalab.facet.core.shader.TerrainFetchBuffers fetchBuffers =
                    activeTerrainDriver().terrainFetchBuffers(slot);
            if (fetchBuffers == null) {
                stamp = stamp * 31 + 0x5eedL;
            } else {
                stamp = stamp * 31 + fetchBuffers.descs().buffer();
                stamp = stamp * 31 + fetchBuffers.descs().range();
                stamp = stamp * 31 + fetchBuffers.axisQuads().buffer();
                stamp = stamp * 31 + fetchBuffers.axisQuads().range();
                stamp = stamp * 31 + fetchBuffers.generalQuads().buffer();
                stamp = stamp * 31 + fetchBuffers.generalQuads().range();
                stamp = stamp * 31 + fetchBuffers.auxColumn().buffer();
                stamp = stamp * 31 + fetchBuffers.auxColumn().range();
                stamp = stamp * 31 + fetchBuffers.textureRects().buffer();
                stamp = stamp * 31 + fetchBuffers.textureRects().range();
            }
        }
        return stamp;
    }

    /**
     * The frame-global part of the structure stamp, computed once per
     * frame: every component is an owner version or a buffer handle that
     * only moves at structural events (resize, texture or image rebuild,
     * buffer reallocation), never in steady-state recording. The one
     * structural event that can land mid-frame - a view retirement - is
     * covered by the retirement check, not by this stamp.
     */
    private long structureBase() {
        if (frameStructureBaseFrame == currentFrameId) {
            return frameStructureBase;
        }
        long stamp = attachments.resizeGeneration();
        stamp = stamp * 31 + textures.textureVersion();
        stamp = stamp * 31 + customImages.imageVersion();
        stamp = stamp * 31 + uniforms.bufferHandle();
        stamp = stamp * 31 + ssboArena.arenaVersion();
        stamp = stamp * 31 + (windowDrawRing != null ? windowDrawRing.bufferHandle() : 0L);
        stamp = stamp * 31 + (dummyStorageBuffer != null ? dummyStorageBuffer.bufferHandle() : 0L);
        frameStructureBase = stamp;
        frameStructureBaseFrame = currentFrameId;
        return stamp;
    }

    /**
     * Builds (once) the C-11 ping-pong read mask of one program: the
     * selection of ping-pong targets its bindings can name, as mask words
     * for the U-2 stamp and the compiled graph's phase key, plus the
     * selection's size (the program's k, read by the registration census).
     * Registration has fixed {@code nameByBinding} before this runs -
     * resolution can only read a target through a named binding, so flips
     * outside this selection cannot change its writes.
     */
    private void ensurePingPongReadShape(ProgramInfo info) {
        if (info.pingPongReadMaskComputed) {
            return;
        }
        // C-11: restrict the ping-pong component to the targets this program
        // can read. The global hash invalidated every program's snapshot when
        // any single target flipped (fullscreen passes flip at their tail, so
        // later programs re-resolved in full even when the flipped target was
        // not among their inputs).
        long low = 0L;
        long[] extra = null;
        java.util.TreeSet<Integer> bits = new java.util.TreeSet<>();
        for (String name : new java.util.HashSet<>(info.nameByBinding.values())) {
            if (name == null) {
                continue;
            }
            int bit = attachments.pingPongBitOf(name);
            if (bit < 0) {
                continue;
            }
            bits.add(bit);
            if (bit < 64) {
                low |= 1L << bit;
            } else {
                int word = (bit - 64) >>> 6;
                if (extra == null) {
                    extra = new long[word + 1];
                } else if (word >= extra.length) {
                    extra = java.util.Arrays.copyOf(extra, word + 1);
                }
                extra[word] |= 1L << (bit & 63);
            }
        }
        info.pingPongReadMaskLow = low;
        info.pingPongReadMaskExtra = extra;
        info.pingPongReadTargetCount = bits.size();
        info.pingPongReadMaskComputed = true;
    }

    /**
     * The U-2 resolution stamp: a fold of every input {@link #resolveWrites}
     * and {@link #imageWriteInto} can read for one (program, slot), taken in
     * O(1) field reads - the owners' mutation versions (attachments, custom
     * textures, custom images, the SSBO arena), the uniform ring's buffer
     * handle (its stage offset is a pure function of slot and slice), the
     * window draw ring's and the dummy's handles, the environment's four
     * outside-plan supplies (atlas, lightmap, normals, specular - the only
     * names {@code env.texture} can answer), and, for a program with terrain
     * fetch bindings, this slot's fetch buffer handles and ranges (the fetch
     * write carries {@code range.range()} alongside the handle, so a
     * capacity-only change must move the stamp too). Any change to a
     * resolved write moves at least one component, so an equal stamp means
     * resolution would reproduce the cached snapshot exactly.
     */
    private long resolutionStamp(ProgramInfo info, int slot, PackFrameEnvironment env) {
        long stamp = attachments.resizeGeneration();
        ensurePingPongReadShape(info);
        stamp = stamp * 31 + attachments.pingPongStateHashMasked(
                info.pingPongReadMaskLow, info.pingPongReadMaskExtra);
        stamp = stamp * 31 + textures.textureVersion();
        stamp = stamp * 31 + customImages.imageVersion();
        stamp = stamp * 31 + uniforms.bufferHandle();
        stamp = stamp * 31 + ssboArena.arenaVersion();
        stamp = stamp * 31 + (windowDrawRing != null ? windowDrawRing.bufferHandle() : 0L);
        stamp = stamp * 31 + (dummyStorageBuffer != null ? dummyStorageBuffer.bufferHandle() : 0L);
        if (env != null) {
            stamp = stamp * 31 + envTextureStamp(env);
        }
        if (info.hasFetchBindings) {
            org.soutalab.facet.core.shader.TerrainFetchBuffers fetchBuffers =
                    activeTerrainDriver().terrainFetchBuffers(slot);
            if (fetchBuffers == null) {
                stamp = stamp * 31 + 0x5eedL;
            } else {
                stamp = stamp * 31 + fetchBuffers.descs().buffer();
                stamp = stamp * 31 + fetchBuffers.descs().range();
                stamp = stamp * 31 + fetchBuffers.axisQuads().buffer();
                stamp = stamp * 31 + fetchBuffers.axisQuads().range();
                stamp = stamp * 31 + fetchBuffers.generalQuads().buffer();
                stamp = stamp * 31 + fetchBuffers.generalQuads().range();
                stamp = stamp * 31 + fetchBuffers.auxColumn().buffer();
                stamp = stamp * 31 + fetchBuffers.auxColumn().range();
                stamp = stamp * 31 + fetchBuffers.textureRects().buffer();
                stamp = stamp * 31 + fetchBuffers.textureRects().range();
            }
        }
        return stamp;
    }

    private long envTextureStamp(PackFrameEnvironment env) {
        if (env == cachedEnvTextureOwner) {
            return cachedEnvTextureStamp;
        }
        long s = 1L;
        s = foldEnvTexture(s, env, "tex");
        s = foldEnvTexture(s, env, "lightmap");
        s = foldEnvTexture(s, env, "normals");
        s = foldEnvTexture(s, env, "specular");
        cachedEnvTextureOwner = env;
        cachedEnvTextureStamp = s;
        return s;
    }

    private static long foldEnvTexture(long stamp, PackFrameEnvironment env, String name) {
        // #1822 next19: textureOrNull answers without an Optional wrapper.
        var resolved = env.textureOrNull(name);
        if (resolved == null) {
            return stamp * 31;
        }
        stamp = stamp * 31 + resolved.imageView();
        return stamp * 31 + resolved.sampler();
    }

    /**
     * Resolves every frame-set descriptor of one program against this frame's state: the pack uniform
     * block, the plan's targets by name, pack custom textures, environment textures (atlas,
     * lightmap), and the SSBO arena for storage buffers - by the binding number the shader
     * itself declared, which is the pack's buffer-object index. A window program's material
     * bindings are not resolved here: they live in the material set and are resolved per
     * draw by {@link #resolveMaterialWrites}.
     *
     * <p>The returned list is the executor's scratch (DS PERF P-8): the call
     * seat ({@code bindSet}) hands it straight to {@code writeSet}, which
     * applies it synchronously before any other resolution can refill it, so
     * the scratch never escapes its seat.
     */
    private List<PackDescriptorManager.Write> resolveWrites(
            String programKey, int slot, PackFrameEnvironment env, PackStageSlice slice) {
        resolvingProgramKey = programKey;
        fallbackCaptureScratch.clear();
        capturingFallbacks = true;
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
            if (info.materialBindings.contains(binding.binding())) {
                continue;
            }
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
                    fetchBuffers = activeTerrainDriver().terrainFetchBuffers(slot);
                    fetchBuffersResolved = true;
                }
                if (fetchBuffers != null) {
                    org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange range =
                            fetchRange(fetchBuffers, name, programKey.endsWith(":general"));
                    writes.add(borrowWriteSlot(writeSlotPool, writes.size())
                            .setStorageBuffer(binding.binding(), range.buffer(), 0L, range.range()));
                }
                continue;
            }
            switch (binding.kind()) {
                case UNIFORM_BUFFER -> writes.add(borrowWriteSlot(writeSlotPool, writes.size())
                        .setUniformBuffer(binding.binding(), uniforms.bufferHandle(),
                                uniforms.stageOffset(slot, slice), uniforms.blockSizeBytes()));
                case STORAGE_BUFFER -> {
                    if (info.windowProgram && binding.binding()
                            == org.soutalab.facet.core.shader.PackDrawData.BINDING) {
                        // The draw record array (P0-4): the frame's draw ring,
                        // read in-shader at the pushed draw index - never the
                        // pack's SSBO arena, whose indices are the pack's own
                        // buffer objects. The ring exists by the time a window
                        // program's set is written (its frame's first window
                        // draw created it); the dummy answers a bind recorded
                        // before any window draw of the frame.
                        long ring = windowDrawRing != null
                                ? windowDrawRing.bufferHandle() : dummyStorageBuffer();
                        writes.add(borrowWriteSlot(writeSlotPool, writes.size())
                                .setStorageBuffer(binding.binding(), ring, 0L, VK_WHOLE_SIZE));
                        continue;
                    }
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
                    writes.add(borrowWriteSlot(writeSlotPool, writes.size())
                            .setStorageBuffer(binding.binding(), buffer, 0L, VK_WHOLE_SIZE));
                }
                case SAMPLER -> writes.add(borrowWriteSlot(writeSlotPool, writes.size())
                        .setSamplerOnly(binding.binding(),
                                textures.sampler(true, true, false,
                                        samplerMipChain(name, info.textureStage))));
                case COMBINED_IMAGE_SAMPLER, SAMPLED_IMAGE, STORAGE_IMAGE ->
                        writes.add(imageWriteInto(borrowWriteSlot(writeSlotPool, writes.size()),
                                binding, name,
                                info.shadowByBinding.getOrDefault(binding.binding(), false),
                                env, null,
                                info.imageTypeByBinding.get(binding.binding()), info.textureStage));
            }
        }
        return writes;
    }

    /**
     * Resolves one window program's material (set 1) writes for one draw: the
     * atlas bindings only, answered with the draw's captured texture when it
     * has one and with the frame's own resolution when it does not - the same
     * {@link #imageWrite} resolution the frame set runs, narrowed to the
     * bindings that moved sets. The returned list is the executor's scratch:
     * the descriptor manager's material seat consumes it synchronously (on a
     * cache miss it writes exactly these writes; on a hit the set already
     * carries them, the cache key being the resolved texture itself).
     */
    private List<PackDescriptorManager.Write> resolveMaterialWrites(
            String programKey, PackFrameEnvironment env,
            PackFrameEnvironment.ResolvedTexture drawTexture) {
        return resolveMaterialWrites(programKey, env,
                drawTexture != null ? drawTexture.imageView() : 0L,
                drawTexture != null ? drawTexture.sampler() : 0L,
                drawTexture != null);
    }

    /**
     * Primitive form (#1822 next30, census rank 25): the window-draw seat
     * already carries the texture as two longs, so it no longer boxes them
     * into a {@code ResolvedTexture} record per material-set cache miss.
     */
    private List<PackDescriptorManager.Write> resolveMaterialWrites(
            String programKey, PackFrameEnvironment env,
            long drawImageView, long drawSampler, boolean hasDrawTexture) {
        // K-12: material resolution reads resolvingProgramKey at the
        // imageWriteInto sampler LOD seat, so it must name its own program -
        // never whatever program resolved last. Before U-2 the bindSet call
        // ahead of this seat always re-ran resolveWrites for this program;
        // a U-2 cache hit skips that, so the ambient key could otherwise be
        // a different program's. (Today's material split is atlas-only and
        // atlas spellings name no attachment, so the LOD seat is not
        // reached from here - but that is an invariant of the split, not of
        // this seat, and this line is what enforces it here.)
        resolvingProgramKey = programKey;
        capturingFallbacks = false;
        ProgramInfo info = programs.get(programKey);
        ArrayList<PackDescriptorManager.Write> writes = materialWritesScratch;
        writes.clear();
        if (info == null) {
            return writes;
        }
        for (PackDescriptorManager.LayoutBinding binding : info.layoutBindings) {
            if (!info.materialBindings.contains(binding.binding())) {
                continue;
            }
            writes.add(imageWriteInto(borrowWriteSlot(materialWriteSlotPool, writes.size()),
                    binding, info.nameByBinding.get(binding.binding()),
                    info.shadowByBinding.getOrDefault(binding.binding(), false),
                    env, drawImageView, drawSampler, hasDrawTexture,
                    info.imageTypeByBinding.get(binding.binding()), info.textureStage));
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
            return attachments.hasMipChain(name) && mipRequested(resolvingProgramKey, name);
        }
        if (customImages.has(name)) {
            return false;
        }
        return textures.customForStage(textureStage, name) == null;
    }

    /**
     * Whether an attachment bound for a pack sampler takes the nearest form: the plan's
     * explicit {@code *Nearest} directive wins, and a shadow-map target sampled through a
     * shadow sampler additionally takes nearest unless it opted into hardware filtering
     * (in which case the comparison filters in hardware). A missing target (null spec) is
     * neither.
     */
    static boolean samplerNearestFilter(
            PackExecutionPlan.RenderTargetSpec targetSpec, boolean shadowSampler) {
        if (targetSpec == null) {
            return false;
        }
        if (targetSpec.nearestFilter()) {
            return true;
        }
        return shadowSampler
                && targetSpec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.SHADOW_MAP
                && !targetSpec.hardwareFiltering();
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
            PackFrameEnvironment env, PackFrameEnvironment.ResolvedTexture drawTexture,
            String declaredType,
            org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage) {
        return imageWriteInto(new PackDescriptorManager.Write(), binding, name, shadowSampler,
                env, drawTexture, declaredType, textureStage);
    }

    private PackDescriptorManager.Write imageWriteInto(
            PackDescriptorManager.Write slot,
            PackDescriptorManager.LayoutBinding binding, String name, boolean shadowSampler,
            PackFrameEnvironment env, PackFrameEnvironment.ResolvedTexture drawTexture,
            String declaredType,
            org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage) {
        return imageWriteInto(slot, binding, name, shadowSampler, env,
                drawTexture != null ? drawTexture.imageView() : 0L,
                drawTexture != null ? drawTexture.sampler() : 0L,
                drawTexture != null, declaredType, textureStage);
    }

    private PackDescriptorManager.Write imageWriteInto(
            PackDescriptorManager.Write slot,
            PackDescriptorManager.LayoutBinding binding, String name, boolean shadowSampler,
            PackFrameEnvironment env, long drawImageView, long drawSampler, boolean hasDrawTexture,
            String declaredType,
            org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage) {
        DescriptorBindingPlan.Kind kind = binding.kind();
        if (kind == DescriptorBindingPlan.Kind.STORAGE_IMAGE) {
            if (name != null && attachments.has(name)) {
                return slot.setStorageImage(binding.binding(),
                        attachments.readView(name));
            }
            if (name != null && customImages.has(name)) {
                return slot.setStorageImage(binding.binding(),
                        customImages.view(name));
            }
            noteImageFallback(name, true, textureStage);
            return slot.setStorageImage(binding.binding(),
                    textures.storagePlaceholder(declaredType).imageView());
        }
        if (kind == DescriptorBindingPlan.Kind.SAMPLED_IMAGE) {
            if (hasDrawTexture && name != null
                    && PackFrameEnvironment.isAtlasTextureName(name)) {
                return slot.setSampledImage(binding.binding(),
                        drawImageView);
            }
            if (name != null) {
                // Declaration precedence, narrowest first: the stage's own
                // texture, the stage's lightmap marker, the stage-less
                // texture, the stage-less marker. Flattening the marker
                // into one set let a stage marker leak to other stages and
                // lose to a stage-less same-name texture in its own stage.
                PackTextures.TextureImage custom = textures.stageCustom(textureStage, name);
                if (custom != null) {
                    return slot.setSampledImage(binding.binding(),
                            custom.imageView());
                }
                if (textures.isStageLightmapMarker(textureStage, name)) {
                    var lightmap = env.textureOrNull("lightmap");
                    if (lightmap != null) {
                        return slot.setSampledImage(binding.binding(),
                                lightmap.imageView());
                    }
                }
                custom = textures.custom(name);
                if (custom != null) {
                    return slot.setSampledImage(binding.binding(),
                            custom.imageView());
                }
                if (textures.isLightmapMarker(name)) {
                    var lightmap = env.textureOrNull("lightmap");
                    if (lightmap != null) {
                        return slot.setSampledImage(binding.binding(),
                                lightmap.imageView());
                    }
                }
            }
            if (name != null && attachments.has(name)) {
                int layout = attachments.readLayout(name) == VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL
                        ? VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL
                        : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
                return slot.setSampledImage(binding.binding(),
                        attachments.readView(name), layout);
            }
            if (name != null && customImages.has(name)) {
                return slot.setSampledImageGeneral(binding.binding(),
                        customImages.view(name));
            }
            if (name != null) {
                var resolved = env.textureOrNull(name);
                if (resolved != null) {
                    return slot.setSampledImage(binding.binding(),
                            resolved.imageView());
                }
                if (PackFrameEnvironment.isNormalsTextureName(name)) {
                    return slot.setSampledImage(binding.binding(),
                            textures.flatNormals().imageView());
                }
                if (PackFrameEnvironment.isSpecularTextureName(name)) {
                    return slot.setSampledImage(binding.binding(),
                            textures.zeroSpecular().imageView());
                }
            }
            noteImageFallback(name, false, textureStage);
            return slot.setSampledImage(binding.binding(),
                    textures.fallback(declaredType).imageView());
        }
        if (hasDrawTexture && name != null
                && PackFrameEnvironment.isAtlasTextureName(name)) {
            return slot.setCombinedImage(binding.binding(),
                    drawImageView, drawSampler);
        }
        if (name != null) {
            // Same narrowest-first declaration precedence as the sampled
            // branch above: stage texture, stage lightmap marker,
            // stage-less texture, stage-less marker.
            PackTextures.TextureImage custom = textures.stageCustom(textureStage, name);
            if (custom != null) {
                return slot.setCombinedImage(binding.binding(),
                        custom.imageView(), custom.sampler());
            }
            if (textures.isStageLightmapMarker(textureStage, name)) {
                var lightmap = env.textureOrNull("lightmap");
                if (lightmap != null) {
                    return slot.setCombinedImage(binding.binding(),
                            lightmap.imageView(), lightmap.sampler());
                }
            }
            custom = textures.custom(name);
            if (custom != null) {
                return slot.setCombinedImage(binding.binding(),
                        custom.imageView(), custom.sampler());
            }
            if (textures.isLightmapMarker(name)) {
                var lightmap = env.textureOrNull("lightmap");
                if (lightmap != null) {
                    return slot.setCombinedImage(binding.binding(),
                            lightmap.imageView(), lightmap.sampler());
                }
            }
        }
        if (name != null && attachments.has(name)) {
            var targetSpec = pack.executionPlan().targetNamedOrNull(name);
            boolean nearest = samplerNearestFilter(targetSpec, shadowSampler);
            long sampler = textures.sampler(
                    !nearest && !PackCustomImages.isIntegerFormat(attachments.formatOf(name)),
                    true,
                    shadowSampler,
                    attachments.hasMipChain(name) && mipRequested(resolvingProgramKey, name));
            int layout = attachments.readLayout(name) == VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL
                    ? VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL
                    : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            return slot.setCombinedImage(binding.binding(),
                    attachments.readView(name), sampler, layout);
        }
        if (name != null) {
            PackCustomImages.ResolvedImage custom = customImages.resolved(name);
            if (custom != null) {
                long sampler = textures.sampler(
                        !PackCustomImages.isIntegerFormat(custom.format()),
                        true,
                        shadowSampler, false);
                return slot.setCombinedImageGeneral(binding.binding(),
                        custom.view(), sampler);
            }
        }
        if (name != null) {
            var resolved = env.textureOrNull(name);
            if (resolved != null) {
                return slot.setCombinedImage(binding.binding(),
                        resolved.imageView(), resolved.sampler());
            }
            if (PackFrameEnvironment.isNormalsTextureName(name)) {
                PackTextures.TextureImage normals = textures.flatNormals();
                return slot.setCombinedImage(binding.binding(),
                        normals.imageView(), normals.sampler());
            }
            if (PackFrameEnvironment.isSpecularTextureName(name)) {
                PackTextures.TextureImage specular = textures.zeroSpecular();
                return slot.setCombinedImage(binding.binding(),
                        specular.imageView(), specular.sampler());
            }
        }
        noteImageFallback(name, false, textureStage);
        PackTextures.TextureImage fallback = textures.fallback(declaredType);
        long fallbackSampler = shadowSampler
                ? textures.sampler(false, true, true, false)
                : fallback.sampler();
        return slot.setCombinedImage(binding.binding(),
                fallback.imageView(), fallbackSampler);
    }

    /**
     * Refills a slot/variant-owned fallback-note list from the current capture
     * scratch, clearing the old contents first. The list stays owned by that
     * one slot (never shared with the scratch or another slot), so reusing it
     * avoids a fresh ArrayList per resolution without reviving the retained
     * snapshot aliasing hazard.
     */
    private List<PackTextures.FallbackReason> reuseFallbackNotes(
            List<PackTextures.FallbackReason> reusable) {
        reusable.clear();
        reusable.addAll(fallbackCaptureScratch);
        return reusable;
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
    private void noteImageFallback(String name, boolean storageBinding,
            org.soutalab.facet.shader.shaderpack.texture.TextureStage textureStage) {
        PackTextures.FallbackReason reason;
        if (name == null) {
            reason = PackTextures.FallbackReason.OTHER;
        } else if (!storageBinding && (PackFrameEnvironment.isAtlasTextureName(name)
                || PackFrameEnvironment.isLightmapTextureName(name)
                || textures.isLightmapMarker(textureStage, name))) {
            reason = PackTextures.FallbackReason.NULL_SUPPLY;
        } else {
            reason = PackTextures.FallbackReason.NAME_UNRESOLVED;
        }
        PackTextures.noteFallback(reason, currentFrameId);
        if (capturingFallbacks) {
            fallbackCaptureScratch.add(reason);
        }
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

    // The per-draw machinery of the Lane2Windows wiring, in the native form
    // of pack conversion audit P0-4: a window draw's values - its captured
    // model view, its projection, its colour - are per draw, so they travel
    // in the draw record ring (one std430 record per draw in a storage
    // buffer, named by the pushed draw index), its own texture rides the
    // material set (one set per program and texture, cached for the frame
    // slot), and its repacked vertices are written straight into a per-slot
    // staging chain. The frame's own values - the uniform block, the frame
    // textures, the SSBO arena - ride the program's frame set, written once
    // per (program, slot, slice) by bindSet exactly as the passes' sets are.
    // Every window capacity is sized to the frame's own demand - the pool
    // and the draw ring to its counted draws (BH10-4), the staging chain by
    // appending buffers to its bytes - so no fixed budget remains that a
    // dense frame can exhaust (R-213): a draw is skipped only under a named,
    // counted reason in the capture ledger, never dropped for size, and
    // never drawn with a live allocation's values.

    /**
     * Window draws per frame slot the draw ring holds records for, as a
     * floor: the ring grows to the frame's own demand (see
     * {@link #beginWindowFrame}), so this is the capacity of a quiet frame,
     * not a budget the windows share (BH10-4).
     */
    private static final int WINDOW_DRAWS = 1024;
    /** Vertex staging bytes per frame slot. */
    private static final long WINDOW_STAGING_BYTES = 16L * 1024L * 1024L;

    private WindowStaging[] windowStaging;
    private PackGpuVertexRepack gpuVertexRepack;

    private PackGpuVertexRepack ensureGpuVertexRepack() {
        if (gpuVertexRepack == null) {
            gpuVertexRepack = new PackGpuVertexRepack(context, framesInFlight);
        }
        return gpuVertexRepack;
    }

    PackGpuVertexRepack.PreparedDraw lookupGpuRepacked(long inputId, boolean shadow) {
        return gpuVertexRepack != null ? gpuVertexRepack.lookup(inputId, shadow) : null;
    }
    private PackRepackCache repackCache;

    PackRepackCache repackCache() {
        if (repackCache == null) {
            repackCache = new PackRepackCache(context.physicalDevice(), context.device(),
                    framesInFlight);
        }
        return repackCache;
    }
    private PackGpuBuffer windowDrawRing;
    private int windowDrawCursor;
    private int handDrawTraceCount;
    private int windowDrawCapacity = WINDOW_DRAWS;
    private long windowFrameSerial;
    private final List<RetiredWindowDrawRing> retiredWindowDrawRings = new ArrayList<>();

    /** A draw ring replaced by a larger one, with the frame serial at its retirement. */
    record RetiredWindowDrawRing(PackGpuBuffer ring, long retiredAtSerial) {
    }
    private final Map<String, List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute>>
            windowAttributeCache = new HashMap<>();
    private Map<String, Integer> windowUniformOffsets;

    /** One window draw's record: its index in the draw ring and the mapped segment to patch. */
    record WindowDraw(int index, java.lang.foreign.MemorySegment segment) {
    }

    /** One window draw's staged vertex span: buffer and offset for the vertex bind,
     * and the mapped segment the repack writes into. */
    record WindowStagingLease(long buffer, long offset,
                              java.lang.foreign.MemorySegment segment) {
    }

    /** One frame slot's vertex staging chain, with its pure placement state. */
    private static final class WindowStaging {
        final List<PackGpuBuffer> buffers = new ArrayList<>();
        final List<Long> sizes = new ArrayList<>();
        int current;
        long cursor;
    }

    /**
     * Where one draw's vertex bytes land in a slot's staging chain. A reusable
     * scratch, not a per-draw record (#1822 next71): {@code stageWindowVertices}
     * refills the executor's single slot through
     * {@link #facet$placeWindowStagingIntoScratch} on every window draw, and its
     * only production consumer reads the five values synchronously inside that
     * one call and never stores the placement, so the next refill cannot disturb
     * a live reader. Equivalence-only: the values are read by value only, and a
     * refilled scratch carries exactly the values a fresh record would have
     * carried. {@link #placeWindowStaging} keeps the allocating form for
     * device-free callers that hold placements across calls.
     */
    static final class StagingPlacement {
        private int bufferIndex;
        private long offset;
        private long appendSize;
        private int nextCurrent;
        private long nextCursor;

        int bufferIndex() {
            return this.bufferIndex;
        }

        long offset() {
            return this.offset;
        }

        long appendSize() {
            return this.appendSize;
        }

        int nextCurrent() {
            return this.nextCurrent;
        }

        long nextCursor() {
            return this.nextCursor;
        }
    }

    /**
     * The refill half of the staging placement scratch (#1822 next71): an
     * existing scratch is refilled in place and returned, and only a null
     * scratch allocates. Static and pure apart from the refill itself, so the
     * rule is pinned without a device.
     */
    static StagingPlacement facet$placeWindowStagingIntoScratch(StagingPlacement prev,
            List<Long> bufferSizes, int current, long cursor, long dataLength) {
        StagingPlacement target = prev != null ? prev : new StagingPlacement();
        if (bufferSizes.isEmpty()) {
            target.bufferIndex = 0;
            target.offset = 0L;
            target.appendSize = Math.max(WINDOW_STAGING_BYTES, dataLength);
            target.nextCurrent = 0;
            target.nextCursor = dataLength;
            return target;
        }
        long aligned = (cursor + 15L) & ~15L;
        if (aligned + dataLength <= bufferSizes.get(current)) {
            target.bufferIndex = current;
            target.offset = aligned;
            target.appendSize = 0L;
            target.nextCurrent = current;
            target.nextCursor = aligned + dataLength;
            return target;
        }
        for (int candidate = current + 1; candidate < bufferSizes.size(); candidate++) {
            if (dataLength <= bufferSizes.get(candidate)) {
                target.bufferIndex = candidate;
                target.offset = 0L;
                target.appendSize = 0L;
                target.nextCurrent = candidate;
                target.nextCursor = dataLength;
                return target;
            }
        }
        int appended = bufferSizes.size();
        target.bufferIndex = appended;
        target.offset = 0L;
        target.appendSize = Math.max(WINDOW_STAGING_BYTES, dataLength);
        target.nextCurrent = appended;
        target.nextCursor = dataLength;
        return target;
    }

    /** The single staging placement scratch (#1822 next71), refilled per window draw. */
    private StagingPlacement windowStagingPlacementScratch;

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
        return facet$placeWindowStagingIntoScratch(null, bufferSizes, current, cursor, dataLength);
    }

    /**
     * Resets the window rings of one slot at the head of its frame recording.
     * {@code windowDrawDemand} is this frame's exact window-draw count, read
     * from the sealed capture at the recording head, and the draw ring is
     * sized to it (BH10-4): as a fixed shared budget of 1024 records, the ring
     * let the shadow window - which runs first - consume the whole frame's
     * records, and dense scenes lost their later windows' draws one counted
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
        if (repackCache != null) {
            repackCache.beginFrame();
        }
        windowDrawCursor = 0;
        windowFrameSerial++;
        java.util.Arrays.fill(windowDrawTemplateSerial, -1L);
        retireExpiredWindowDrawRings(retiredWindowDrawRings, windowFrameSerial, framesInFlight,
                PackFrameExecutor::closeRetiredWindowDrawRing);
        if (windowDrawDemand > windowDrawCapacity) {
            if (windowDrawRing != null) {
                retiredWindowDrawRings.add(
                        new RetiredWindowDrawRing(windowDrawRing, windowFrameSerial));
                windowDrawRing = null;
            }
            int grown = windowDrawCapacity;
            while (grown < windowDrawDemand) {
                grown <<= 1;
            }
            windowDrawCapacity = grown;
        }
    }

    // Index loop with a static-method-reference closer instead of removeIf
    // with a capturing lambda: the lambda captured this (it read
    // windowFrameSerial and framesInFlight) and was allocated on every
    // beginWindowFrame call - once per frame on the windows path - even
    // when no ring had ever retired (#1822). The sweep walks the list in
    // the same order removeIf did, closes each expired ring as it removes
    // it, and returns how many rings it removed; the closer is a
    // non-capturing method reference, so this per-frame path allocates
    // nothing. A ring is expired exactly when the pre-change predicate
    // held: currentSerial - retiredAtSerial > framesInFlight.
    static int retireExpiredWindowDrawRings(List<RetiredWindowDrawRing> rings,
                                            long currentSerial, int framesInFlight,
                                            java.util.function.Consumer<RetiredWindowDrawRing> closer) {
        int removed = 0;
        for (int i = 0; i < rings.size(); ) {
            RetiredWindowDrawRing retired = rings.get(i);
            if (currentSerial - retired.retiredAtSerial() > framesInFlight) {
                closer.accept(retired);
                rings.remove(i);
                removed++;
            } else {
                i++;
            }
        }
        return removed;
    }

    private static void closeRetiredWindowDrawRing(RetiredWindowDrawRing retired) {
        retired.ring().close();
    }

    /**
     * The reflected vertex attributes of a non-terrain program, in pipeline packing
     * order (location order) - the attribute list a captured draw is repacked against.
     * Null when the pack does not define the program.
     */
    private static final List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> ABSENT_WINDOW_ATTRIBUTES =
            new ArrayList<>(0);

    List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> windowAttributes(
            String programName) {
        List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> cached =
                windowAttributeCache.get(programName);
        if (cached != null) {
            return cached == ABSENT_WINDOW_ATTRIBUTES ? null : cached;
        }
        List<org.soutalab.facet.core.shader.PackVertexRepack.Attribute> attributes = null;
        var spec = pack.nonTerrainPrograms().program(programName);
        if (spec.isPresent()) {
            attributes = attributesOf(
                    SpirvReflection.reflect(spec.get().spirv().vertexWords()).inputs());
        }
        windowAttributeCache.put(programName,
                attributes != null ? attributes : ABSENT_WINDOW_ATTRIBUTES);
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

    private java.lang.foreign.MemorySegment[][] cachedFrameUniformSegments;
    private long cachedFrameUniformBufferHandle;

    /** The frame block segment of one stage slice of one frame slot (the windows' read seat). */
    java.lang.foreign.MemorySegment frameUniformSegment(int slot, PackStageSlice slice) {
        long handle = uniforms.bufferHandle();
        int slotIdx = Math.floorMod(slot, framesInFlight);
        int sliceIdx = slice.ordinal();
        if (cachedFrameUniformSegments == null || cachedFrameUniformBufferHandle != handle) {
            cachedFrameUniformSegments = new java.lang.foreign.MemorySegment[framesInFlight][SLICE_COUNT];
            cachedFrameUniformBufferHandle = handle;
        }
        java.lang.foreign.MemorySegment seg = cachedFrameUniformSegments[slotIdx][sliceIdx];
        if (seg == null) {
            seg = uniforms.stageSegment(slotIdx, slice);
            cachedFrameUniformSegments[slotIdx][sliceIdx] = seg;
        }
        return seg;
    }

    /**
     * The next draw record of this frame, initialised from the frame block of
     * the window's own stage slice - the shadow window's records start from
     * the SHADOW slice, the main windows' from the GBUFFER slice (hunt L-E
     * S-4, kept in the new form: the initialisation used to copy the whole
     * slice so a field the patch does not touch carried the right stage's
     * value; the record now starts from the same values, copied field by
     * field - the nine per-draw fields only, never the whole 2.5-4 KB
     * block). A field the plan does not declare starts at zero, the record's
     * defined default. The window patches the record with the draw's own
     * values before binding. Null when the ring is full for this frame (a
     * counted staging skip).
     */
    /**
     * Global record index inside {@code windowDrawRing} for a frame slot's local draw
     * index. Because {@code windowDrawRing} is bound at byte offset 0 with
     * {@code VK_WHOLE_SIZE}, the pushed {@code facetDrawIndex} must include the slot base
     * {@code floorMod(slot, framesInFlight) * windowDrawCapacity} so non-zero frame slots
     * read their own records rather than slot 0's.
     */
    static int windowDrawRecordIndex(int slot, int framesInFlight, int windowDrawCapacity,
                                     int localIndex) {
        return Math.floorMod(slot, framesInFlight) * windowDrawCapacity + localIndex;
    }

    /** Per-(frame, stageSlice) pre-built 352B draw-record templates: populated once per slice per frame. */
    private final java.lang.foreign.MemorySegment[] windowDrawTemplates =
            new java.lang.foreign.MemorySegment[SLICE_COUNT];
    private final long[] windowDrawTemplateSerial = new long[SLICE_COUNT];
    private int[] windowDrawFieldPlanOffsets;

    /**
     * Reserves the next draw record index in {@code windowDrawRing} without allocating
     * a {@link WindowDraw} or {@link java.lang.foreign.MemorySegment} slice (C-12).
     * Returns {@code -1} when the uniform block is empty or the ring is full.
     */
    int reserveWindowDrawIndex(int slot) {
        if (pack.executionPlan().uniformLayout().blockSizeBytes() <= 0) {
            return -1;
        }
        if (windowDrawRing == null) {
            windowDrawRing = new PackGpuBuffer(context.physicalDevice(), context.device(),
                    (long) org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES
                            * windowDrawCapacity * framesInFlight,
                    PackGpuBuffer.USAGE_STORAGE);
        }
        int index = windowDrawCursor++;
        if (index >= windowDrawCapacity) {
            return -1;
        }
        return windowDrawRecordIndex(slot, framesInFlight, windowDrawCapacity, index);
    }

    /**
     * Commits one CPU-staged 352-byte draw record into {@code windowDrawRing} with a
     * single sequential copy into mapped GPU memory, avoiding write-combining double writes.
     */
    void commitWindowDrawRecord(int recordIndex, java.lang.foreign.MemorySegment src) {
        long offset = (long) recordIndex
                * org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES;
        java.lang.foreign.MemorySegment.copy(src, 0L, windowDrawRing.mapped(), offset,
                org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES);
    }

    WindowDraw nextWindowDraw(int slot, PackStageSlice stageSlice) {
        int recordIndex = reserveWindowDrawIndex(slot);
        if (recordIndex < 0) {
            return null;
        }
        long offset = (long) recordIndex
                * org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES;
        java.lang.foreign.MemorySegment record = windowDrawRing.slice(offset,
                org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES);
        java.lang.foreign.MemorySegment template = windowDrawTemplate(slot, stageSlice);
        java.lang.foreign.MemorySegment.copy(template, 0L, record, 0L,
                org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES);
        return new WindowDraw(recordIndex, record);
    }

    java.lang.foreign.MemorySegment windowDrawTemplate(int slot, PackStageSlice stageSlice) {
        int sliceIdx = stageSlice.ordinal();
        java.lang.foreign.MemorySegment template = windowDrawTemplates[sliceIdx];
        if (template == null) {
            template = java.lang.foreign.MemorySegment.ofArray(
                    new byte[org.soutalab.facet.core.shader.PackDrawData.STRIDE_BYTES]);
            windowDrawTemplates[sliceIdx] = template;
            windowDrawTemplateSerial[sliceIdx] = -1L;
        }
        if (windowDrawTemplateSerial[sliceIdx] != windowFrameSerial) {
            if (windowDrawFieldPlanOffsets == null) {
                var fields = org.soutalab.facet.core.shader.PackDrawData.FIELDS;
                windowDrawFieldPlanOffsets = new int[fields.size()];
                for (int i = 0; i < fields.size(); i++) {
                    windowDrawFieldPlanOffsets[i] = windowUniformFieldOffset(fields.get(i).planName());
                }
            }
            java.lang.foreign.MemorySegment frame = uniforms.stageSegment(slot, stageSlice);
            var fields = org.soutalab.facet.core.shader.PackDrawData.FIELDS;
            for (int i = 0; i < fields.size(); i++) {
                var field = fields.get(i);
                int planOffset = windowDrawFieldPlanOffsets[i];
                if (planOffset >= 0) {
                    java.lang.foreign.MemorySegment.copy(frame, planOffset, template,
                            field.offsetBytes(), field.sizeBytes());
                } else {
                    template.asSlice(field.offsetBytes(), field.sizeBytes()).fill((byte) 0);
                }
            }
            windowDrawTemplateSerial[sliceIdx] = windowFrameSerial;
        }
        return template;
    }

    /**
     * Reserves one window draw's vertex span in the slot's staging chain,
     * appending a buffer when the chain's tail cannot hold it: the chain
     * grows to the frame's own bytes, so staging size never refuses a draw
     * (R-213). The lease's segment is where the repack writes the draw's
     * expanded vertices - no intermediate array, no second copy (P0-4).
     */
    WindowStagingLease stageWindowVertices(int slot, long byteSize) {
        int index = Math.floorMod(slot, framesInFlight);
        if (windowStaging == null) {
            windowStaging = new WindowStaging[framesInFlight];
            for (int i = 0; i < framesInFlight; i++) {
                windowStaging[i] = new WindowStaging();
            }
        }
        WindowStaging staging = windowStaging[index];
        StagingPlacement placement = this.windowStagingPlacementScratch =
                facet$placeWindowStagingIntoScratch(this.windowStagingPlacementScratch,
                        staging.sizes, staging.current, staging.cursor, byteSize);
        if (placement.appendSize() > 0L) {
            staging.buffers.add(new PackGpuBuffer(context.physicalDevice(), context.device(),
                    placement.appendSize(), PackGpuBuffer.USAGE_VERTEX));
            staging.sizes.add(placement.appendSize());
        }
        staging.current = placement.nextCurrent();
        staging.cursor = placement.nextCursor();
        PackGpuBuffer buffer = staging.buffers.get(placement.bufferIndex());
        return new WindowStagingLease(buffer.bufferHandle(), placement.offset(),
                buffer.slice(placement.offset(), byteSize));
    }

    /**
     * Reserves a vertex span in the slot's staging chain and copies {@code byteSize}
     * bytes sequentially from a CPU-staged byte array into mapped GPU memory without
     * allocating {@link StagingPlacement}, {@link WindowStagingLease}, or a
     * {@link java.lang.foreign.MemorySegment} slice (C-12).
     */
    boolean stageWindowVerticesFrom(int slot, byte[] src, long byteSize, long[] outBufferOffset) {
        int index = Math.floorMod(slot, framesInFlight);
        if (windowStaging == null) {
            windowStaging = new WindowStaging[framesInFlight];
            for (int i = 0; i < framesInFlight; i++) {
                windowStaging[i] = new WindowStaging();
            }
        }
        WindowStaging staging = windowStaging[index];
        int bufferIndex;
        long offset;
        long appendSize = 0L;
        int nextCurrent;
        long nextCursor;
        int numBuffers = staging.sizes.size();
        if (numBuffers == 0) {
            bufferIndex = 0;
            offset = 0L;
            appendSize = Math.max(WINDOW_STAGING_BYTES, byteSize);
            nextCurrent = 0;
            nextCursor = byteSize;
        } else {
            long aligned = (staging.cursor + 15L) & ~15L;
            if (aligned + byteSize <= staging.sizes.get(staging.current)) {
                bufferIndex = staging.current;
                offset = aligned;
                nextCurrent = staging.current;
                nextCursor = aligned + byteSize;
            } else {
                bufferIndex = -1;
                offset = 0L;
                nextCurrent = 0;
                nextCursor = byteSize;
                for (int candidate = staging.current + 1; candidate < numBuffers; candidate++) {
                    if (byteSize <= staging.sizes.get(candidate)) {
                        bufferIndex = candidate;
                        nextCurrent = candidate;
                        break;
                    }
                }
                if (bufferIndex < 0) {
                    bufferIndex = numBuffers;
                    appendSize = Math.max(WINDOW_STAGING_BYTES, byteSize);
                    nextCurrent = bufferIndex;
                }
            }
        }
        if (appendSize > 0L) {
            staging.buffers.add(new PackGpuBuffer(context.physicalDevice(), context.device(),
                    appendSize, PackGpuBuffer.USAGE_VERTEX));
            staging.sizes.add(appendSize);
        }
        staging.current = nextCurrent;
        staging.cursor = nextCursor;
        PackGpuBuffer buffer = staging.buffers.get(bufferIndex);
        java.lang.foreign.MemorySegment.copy(src, 0, buffer.mapped(),
                java.lang.foreign.ValueLayout.JAVA_BYTE, offset, (int) byteSize);
        outBufferOffset[0] = buffer.bufferHandle();
        outBufferOffset[1] = offset;
        return true;
    }

    /**
     * Binds one window draw's descriptor state and pushes its draw index
     * (P0-4). Set 0 is the program's frame set, written once per (program,
     * slot, slice) by {@link #bindSet}: it carries the frame block, the draw
     * ring and every frame texture, so a window draw binds exactly what a
     * pass binds. Set 1 - when the program has material bindings - is the
     * material set of the draw's texture, cached per (program, texture) for
     * the slot's frame. The draw index rides the pipeline layout's draw push
     * range, at the offset the lowered program's push block declares. False
     * when the material allocation failed (a counted staging skip).
     */
    // Per-window Set 0 / Set 1 descriptor bind diff: avoids re-resolving and
    // re-binding identical frame & material descriptor sets on consecutive Lane 2
    // draws within one window call (reset on every window entry via resetWindowBindDiff).
    private String diffWindowProgram;
    private int diffWindowSlot = -1;
    private PackStageSlice diffWindowSlice;
    private long diffWindowRingHandle;
    private long diffWindowLayout;
    private ProgramInfo diffWindowProgramInfo;
    private long diffWindowSet1;
    private long diffWindowTexView;
    private long diffWindowTexSampler;
    private boolean diffWindowTexValid;

    void resetWindowBindDiff() {
        diffWindowProgram = null;
        diffWindowSlot = -1;
        diffWindowSlice = null;
        diffWindowRingHandle = 0L;
        diffWindowLayout = 0L;
        diffWindowProgramInfo = null;
        diffWindowSet1 = 0L;
        diffWindowTexView = 0L;
        diffWindowTexSampler = 0L;
        diffWindowTexValid = false;
    }

    boolean bindWindowDrawSets(VkCommandBuffer cmd, String programName, int slot,
                               PackStageSlice slice, PackFrameEnvironment env,
                               PackFrameEnvironment.ResolvedTexture drawTexture,
                               int drawIndex) {
        return bindWindowDrawSets(cmd, null, programName, slot, slice, env,
                drawTexture != null ? drawTexture.imageView() : 0L,
                drawTexture != null ? drawTexture.sampler() : 0L,
                drawIndex);
    }

    boolean bindWindowDrawSets(VkCommandBuffer cmd, MemoryStack stack, String programName,
                               int slot, PackStageSlice slice, PackFrameEnvironment env,
                               long textureView, long textureSampler, int drawIndex) {
        long ringHandle = windowDrawRing != null ? windowDrawRing.bufferHandle() : 0L;
        boolean set0Same = programName.equals(diffWindowProgram)
                && slot == diffWindowSlot
                && slice == diffWindowSlice
                && ringHandle == diffWindowRingHandle;
        long layout;
        ProgramInfo info;
        long set0 = 0L;
        if (!set0Same) {
            layout = descriptors.pipelineLayout(programName);
            info = programs.get(programName);
            set0 = prepareSet0(programName, slot, env, slice);
            diffWindowProgram = programName;
            diffWindowSlot = slot;
            diffWindowSlice = slice;
            diffWindowRingHandle = ringHandle;
            diffWindowLayout = layout;
            diffWindowProgramInfo = info;
            diffWindowSet1 = 0L;
            diffWindowTexValid = false;
            if (context.pipelineFragmentShadingRateSupported()) {
                VulkanContext.setFragmentShadingRate(cmd, 1, 1);
            }
        } else {
            layout = diffWindowLayout;
            info = diffWindowProgramInfo;
        }
        if (info != null && !info.materialBindings.isEmpty()) {
            boolean sameTexture = set0Same && diffWindowTexValid && diffWindowSet1 != 0L
                    && textureView == diffWindowTexView
                    && textureSampler == diffWindowTexSampler;
            if (!sameTexture) {
                // Fast path: probe the slot's persistent material-set cache before
                // allocating ResolvedTexture or resolving material writes.
                long set = textureView != 0L
                        ? descriptors.cachedMaterialSet(programName, textureView, textureSampler)
                        : 0L;
                if (set == 0L) {
                    List<PackDescriptorManager.Write> writes =
                            resolveMaterialWrites(programName, env,
                                    textureView, textureSampler, textureView != 0L);
                    if (writes.isEmpty()) {
                        if (!set0Same) {
                            diffWindowProgram = null;
                        }
                        return false;
                    }
                    // Every material write of a program names the same resolved
                    // texture (the atlas spellings all resolve to the one atlas or
                    // the one captured texture), so the first write's handles are
                    // the cache key the whole list stands for.
                    PackDescriptorManager.Write first = writes.get(0);
                    set = descriptors.materialSet(programName,
                            first.imageView(), first.sampler(), writes);
                    if (set == 0L) {
                        if (!set0Same) {
                            diffWindowProgram = null;
                        }
                        return false;
                    }
                    if (programName.startsWith("gbuffers_hand") && handDrawTraceCount < 4) {
                        handDrawTraceCount++;
                        org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_HAND_TRACE_DRAW #" + handDrawTraceCount
                                + " program=" + programName + " slot=" + slot + " drawIndex=" + drawIndex
                                + " drawTexView=0x" + Long.toHexString(textureView)
                                + " matBindings=" + info.materialBindings
                                + " firstWriteBinding=" + first.binding()
                                + " firstWriteName=" + info.nameByBinding.get(first.binding())
                                + " firstWriteView=0x" + Long.toHexString(first.imageView())
                                + " firstWriteSampler=0x" + Long.toHexString(first.sampler())
                                + " set1=0x" + Long.toHexString(set));
                    }
                }
                if (!set0Same) {
                    // C-12: bind Set 0 and Set 1 together in one Vulkan call.
                    descriptorSetBind2.put(0, set0);
                    descriptorSetBind2.put(1, set);
                    nvkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                            0, 2, descriptorSetBind2Addr, 0, 0L);
                    diffWindowSet1 = set;
                } else if (set != diffWindowSet1) {
                    descriptorSetBind1.put(0, set);
                    nvkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                            1, 1, descriptorSetBind1Addr, 0, 0L);
                    diffWindowSet1 = set;
                }
                diffWindowTexView = textureView;
                diffWindowTexSampler = textureSampler;
                diffWindowTexValid = true;
            }
        } else {
            if (!set0Same) {
                descriptorSetBind1.put(0, set0);
                nvkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                        0, 1, descriptorSetBind1Addr, 0, 0L);
            }
            if (programName.startsWith("gbuffers_hand") && handDrawTraceCount < 4) {
                handDrawTraceCount++;
                org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_HAND_TRACE_DRAW #" + handDrawTraceCount
                        + " program=" + programName + " slot=" + slot + " drawIndex=" + drawIndex
                        + " NO_MATERIAL_BINDINGS drawTexView=0x"
                        + Long.toHexString(textureView)
                        + " allBindings=" + (info != null ? info.nameByBinding : "null"));
            }
        }
        windowPushBuf.putInt(0, drawIndex);
        nvkCmdPushConstants(cmd, layout,
                PackDescriptorManager.PACK_PUSH_STAGE_FLAGS,
                org.soutalab.facet.core.shader.PackDrawData.PUSH_OFFSET_BYTES,
                Integer.BYTES, windowPushBufAddr);
        return true;
    }

    // ------------------------------------------------------------------ timings

    static java.util.Set<String> parseSkipStages(String raw) {
        if (raw == null || raw.isBlank()) {
            return java.util.Set.of();
        }
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        for (String part : raw.split(",")) {
            // Property whitespace and case folding are ASCII: String.trim
            // also removes every control at or below space and toLowerCase
            // folds a Kelvin sign onto k, so a control-padded or
            // Kelvin-sign entry canonicalised onto a real stage and skipped
            // it instead of reading as a mistyped name matching nothing.
            String trimmed = asciiLowerCase(asciiTrim(part));
            if (!trimmed.isEmpty()) {
                out.add(trimmed);
            }
        }
        return out.isEmpty() ? java.util.Set.of() : java.util.Set.copyOf(out);
    }

    static boolean shouldSkipStage(java.util.Set<String> skipStages, String stage, String label, String passName) {
        if (skipStages.isEmpty()) {
            return false;
        }
        // Same ASCII fold as parseSkipStages, so a Unicode fold in a stage,
        // label or pass name cannot land on an ASCII entry either.
        if (stage != null && skipStages.contains(asciiLowerCase(stage))) {
            return true;
        }
        if (label != null && skipStages.contains(asciiLowerCase(label))) {
            return true;
        }
        return passName != null && skipStages.contains(asciiLowerCase(passName));
    }

    /** Trims ASCII whitespace only; a control pad is not property whitespace. */
    private static String asciiTrim(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000b' || c == '\f' || c == '\r';
    }

    /** Lowercases ASCII A-Z only; every other character is kept as written. */
    private static String asciiLowerCase(String value) {
        StringBuilder out = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (out == null) {
                    out = new StringBuilder(value.length());
                    out.append(value, 0, i);
                }
                out.append((char) (c + ('a' - 'A')));
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? value : out.toString();
    }

    private void createTimestampPool() {
        // The pipeline-statistics pool is NOT nested under the pass-timing gate any more
        // (q-facet-shadow-0080): terrain statistics collect permanently, so the pack shadow
        // pass's measured IA/VS counts must exist even on legs that never armed gpuPassTimings.
        boolean timingsEnabled = GpuPassTimingReport.enabled();
        boolean statsEnabled = org.soutalab.facet.vulkan.TerrainStatisticsReport.enabled();
        if (!timingsEnabled && !statsEnabled) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkPhysicalDeviceProperties properties =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(context.physicalDevice(), properties);
            timestampPeriodNanos = properties.limits().timestampPeriod();
            java.nio.IntBuffer familyCount = stack.mallocInt(1);
            vkGetPhysicalDeviceQueueFamilyProperties(context.physicalDevice(), familyCount, null);
            org.lwjgl.vulkan.VkQueueFamilyProperties.Buffer families =
                    org.lwjgl.vulkan.VkQueueFamilyProperties.calloc(familyCount.get(0), stack);
            vkGetPhysicalDeviceQueueFamilyProperties(context.physicalDevice(), familyCount, families);
            int family = Math.min(context.queueFamilyIndex(), families.capacity() - 1);
            long validBits = family >= 0
                    ? Integer.toUnsignedLong(families.get(family).timestampValidBits()) : 0L;
            timestampMask = org.soutalab.facet.vulkan.FrameCoordinator.timestampMaskForBits(validBits);
            java.nio.LongBuffer handle = stack.mallocLong(1);
            if (timingsEnabled && timestampMask != 0L && timestampPeriodNanos > 0.0) {
                org.lwjgl.vulkan.VkQueryPoolCreateInfo poolInfo =
                        org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO)
                                .queryType(VK_QUERY_TYPE_TIMESTAMP)
                                .queryCount(MAX_STAGE_QUERIES * framesInFlight);
                if (vkCreateQueryPool(context.device(), poolInfo, null, handle) == VK_SUCCESS) {
                    timestampPool = handle.get(0);
                }
            }
            if (statsEnabled
                    && context.pipelineStatisticsQuerySupported()) {
                org.lwjgl.vulkan.VkQueryPoolCreateInfo statsInfo =
                        org.lwjgl.vulkan.VkQueryPoolCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_QUERY_POOL_CREATE_INFO)
                                .queryType(VK_QUERY_TYPE_PIPELINE_STATISTICS)
                                .queryCount(PACK_STATS_QUERIES_PER_SLOT * framesInFlight)
                                .pipelineStatistics(org.soutalab.facet.vulkan.TerrainStatisticsReport.STATISTICS_MASK);
                if (vkCreateQueryPool(context.device(), statsInfo, null, handle) == VK_SUCCESS) {
                    pipelineStatsPool = handle.get(0);
                }
            }
        }
    }

    private int writeTimestamp(VkCommandBuffer cmd, int slot) {
        if (timestampPool == 0L) {
            return -1;
        }
        if (stageQueryCursor >= MAX_STAGE_QUERIES - 1) {
            timingSpansDroppedCapacity++;
            return -1;
        }
        int index = slot * MAX_STAGE_QUERIES + stageQueryCursor++;
        vkCmdWriteTimestamp(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, timestampPool, index);
        return index;
    }

    // Rank 3 (next25 census): the prefixed label is a String concatenation allocated once
    // per harvested span. Passes are plan-owned and reused every frame, so the label is
    // resolved once per distinct pass (by value, in a weak map so dead plans do not pin it)
    // and the identical String instance is reused as the sums key afterwards.
    private static final Map<PackExecutionPlan.OrderedPass, String> TIMING_LABEL_CACHE =
            new java.util.WeakHashMap<>();

    static String timingLabel(PackExecutionPlan.OrderedPass pass) {
        String cached = TIMING_LABEL_CACHE.get(pass);
        if (cached != null) {
            return cached;
        }
        String stage = stageNameOf(pass);
        String label;
        if (stage.equals("composite")) {
            label = COMPOSITE_TIMING_PREFIX + pass.name();
        } else if (stage.equals("deferred")) {
            label = DEFERRED_TIMING_PREFIX + pass.name();
        } else if (stage.equals("gbuffers")) {
            label = GBUFFERS_TIMING_PREFIX + pass.name();
        } else {
            label = stage;
        }
        TIMING_LABEL_CACHE.put(pass, label);
        return label;
    }

    private void recordStageSpan(String label, int startQuery, int endQuery) {
        if (activeTimingSlot < 0) {
            return;
        }
        int count = pendingSpanCounts[activeTimingSlot];
        if (count < MAX_STAGE_QUERIES) {
            pendingSpanNames[activeTimingSlot][count] = label;
            pendingSpanPasses[activeTimingSlot][count] = null;
            pendingSpanStarts[activeTimingSlot][count] = startQuery;
            pendingSpanEnds[activeTimingSlot][count] = endQuery;
            pendingSpanCounts[activeTimingSlot] = count + 1;
        }
    }

    private void recordStageSpan(PackExecutionPlan.OrderedPass pass, int startQuery, int endQuery) {
        if (activeTimingSlot < 0) {
            return;
        }
        int count = pendingSpanCounts[activeTimingSlot];
        if (count < MAX_STAGE_QUERIES) {
            pendingSpanNames[activeTimingSlot][count] = null;
            pendingSpanPasses[activeTimingSlot][count] = pass;
            pendingSpanStarts[activeTimingSlot][count] = startQuery;
            pendingSpanEnds[activeTimingSlot][count] = endQuery;
            pendingSpanCounts[activeTimingSlot] = count + 1;
        }
    }

    static void mergeStageTiming(Map<String, Long> sums, String label, long delta) {
        sums.merge(label, delta, Long::sum);
        if (label.startsWith(COMPOSITE_TIMING_PREFIX)) {
            sums.merge("composite", delta, Long::sum);
        } else if (label.startsWith(DEFERRED_TIMING_PREFIX)) {
            sums.merge("deferred", delta, Long::sum);
        } else if (label.startsWith(GBUFFERS_TIMING_PREFIX)) {
            sums.merge("gbuffers", delta, Long::sum);
        }
    }

    /**
     * Primitive per-harvest accumulator for stage timings (next25 census rank 1):
     * the old scratch was a {@code Map<String, Long>} cleared every frame, so every
     * merge boxed its delta and result and every distinct label recreated its map
     * entry (~1.7-2.2 KB/frame). This scratch keeps labels and primitive sums in
     * parallel arrays that are reused across frames; boxing happens only in
     * {@link #putAllInto(Map)}, once per distinct final label. The label count per
     * harvest is bounded by the span count plus the three parent totals, so the
     * linear scan is a handful of comparisons.
     */
    static final class StageTimingSums {
        private String[] labels = new String[64];
        private long[] values = new long[64];
        private int count;

        void clear() {
            for (int i = 0; i < count; i++) {
                labels[i] = null;
            }
            count = 0;
        }

        int size() {
            return count;
        }

        String labelAt(int index) {
            return labels[index];
        }

        private int indexOf(String label) {
            for (int i = 0; i < count; i++) {
                if (labels[i].equals(label)) {
                    return i;
                }
            }
            return -1;
        }

        private void addRaw(String label, long delta) {
            int index = indexOf(label);
            if (index >= 0) {
                values[index] += delta;
                return;
            }
            if (count == labels.length) {
                labels = java.util.Arrays.copyOf(labels, labels.length * 2);
                values = java.util.Arrays.copyOf(values, values.length * 2);
            }
            labels[count] = label;
            values[count] = delta;
            count++;
        }

        void add(String label, long delta) {
            addRaw(label, delta);
            if (label.startsWith(COMPOSITE_TIMING_PREFIX)) {
                addRaw("composite", delta);
            } else if (label.startsWith(DEFERRED_TIMING_PREFIX)) {
                addRaw("deferred", delta);
            } else if (label.startsWith(GBUFFERS_TIMING_PREFIX)) {
                addRaw("gbuffers", delta);
            }
        }

        boolean containsKey(String label) {
            return indexOf(label) >= 0;
        }

        Long get(String label) {
            int index = indexOf(label);
            return index >= 0 ? Long.valueOf(values[index]) : null;
        }

        void put(String label, long value) {
            int index = indexOf(label);
            if (index >= 0) {
                values[index] = value;
            } else {
                addRaw(label, value);
            }
        }

        long getOrDefault(String label, long defaultValue) {
            int index = indexOf(label);
            return index >= 0 ? values[index] : defaultValue;
        }

        void putAllInto(Map<String, Long> target) {
            for (int i = 0; i < count; i++) {
                target.put(labels[i], Long.valueOf(values[i]));
            }
        }
    }

    static void mergeStageTiming(StageTimingSums sums, String label, long delta) {
        if (sums == null) {
            throw new NullPointerException("sums");
        }
        if (label == null) {
            throw new NullPointerException("label");
        }
        sums.add(label, delta);
    }

    private void removePublishedPrefixedTimings(String prefix) {
        int kept = 0;
        for (int i = 0; i < publishedPrefixedCount; i++) {
            String label = publishedPrefixedLabels[i];
            if (label.startsWith(prefix)) {
                stageTimingsNanos.remove(label);
            } else {
                publishedPrefixedLabels[kept++] = label;
            }
        }
        for (int i = kept; i < publishedPrefixedCount; i++) {
            publishedPrefixedLabels[i] = null;
        }
        publishedPrefixedCount = kept;
    }

    private void trackPublishedPrefixedTimings(StageTimingSums sums) {
        for (int i = 0; i < sums.size(); i++) {
            String label = sums.labelAt(i);
            if (!label.startsWith(COMPOSITE_TIMING_PREFIX)
                    && !label.startsWith(DEFERRED_TIMING_PREFIX)
                    && !label.startsWith(GBUFFERS_TIMING_PREFIX)) {
                continue;
            }
            boolean tracked = false;
            for (int j = 0; j < publishedPrefixedCount; j++) {
                if (publishedPrefixedLabels[j].equals(label)) {
                    tracked = true;
                    break;
                }
            }
            if (!tracked && publishedPrefixedCount < publishedPrefixedLabels.length) {
                publishedPrefixedLabels[publishedPrefixedCount++] = label;
            }
        }
    }

    private void readBackTimings(int slot) {
        readBackPipelineStats(slot);
        if (timestampPool == 0L || slot < 0 || slot >= framesInFlight) {
            return;
        }
        int spanCount = pendingSpanCounts[slot];
        if (spanCount <= 0) {
            return;
        }
        // Read only the written prefix of this slot's query range. The frame
        // writes queries sequentially from index 0 and writeTimestamp stops
        // one short of MAX_STAGE_QUERIES, so the tail of the range is reset
        // but never written; a whole-range read returns
        // VK_NOT_READY forever on that unwritten tail and the harvest stays
        // empty (S7 wave 1 diagnosis, S7-WAVE1-2026-12-03 §2.3). The prefix
        // length is the largest span end the frame actually recorded, plus
        // one; every query below it was written by construction.
        String[] spanNames = pendingSpanNames[slot];
        PackExecutionPlan.OrderedPass[] spanPasses = pendingSpanPasses[slot];
        int[] spanStarts = pendingSpanStarts[slot];
        int[] spanEnds = pendingSpanEnds[slot];
        int slotBase = slot * MAX_STAGE_QUERIES;
        int queryCount = 0;
        for (int i = 0; i < spanCount; i++) {
            int end = spanEnds[i] - slotBase;
            queryCount = Math.max(queryCount, end + 1);
        }
        if (queryCount <= 0) {
            pendingSpanCounts[slot] = 0;
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // With WITH_AVAILABILITY_BIT each result is (value, availability)
            // at a 16-byte stride. Timestamp queries forbid partial results.
            // VK_NOT_READY still supplies availability words for every endpoint.
            java.nio.LongBuffer results = stack.mallocLong(queryCount * 2);
            int result = vkGetQueryPoolResults(context.device(), timestampPool,
                    slotBase, queryCount,
                    results, 16L, VK_QUERY_RESULT_64_BIT
                            | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT);
            if (result != VK_SUCCESS && result != org.lwjgl.vulkan.VK10.VK_NOT_READY) {
                return;
            }
            StageTimingSums sums = timingSumsScratch;
            sums.clear();
            for (int i = 0; i < spanCount; i++) {
                int start = spanStarts[i] - slotBase;
                int end = spanEnds[i] - slotBase;
                if (results.get(start * 2 + 1) == 0L || results.get(end * 2 + 1) == 0L) {
                    timingSpansUnavailable++;
                    continue;
                }
                long ticks = org.soutalab.facet.vulkan.FrameCoordinator.timestampDeltaTicks(
                        results.get(start * 2), results.get(end * 2), timestampMask);
                if (ticks > 0L) {
                    long delta = (long) (ticks * timestampPeriodNanos);
                    if (delta > 0L) {
                        // C8: pass-parked spans resolve their label here, once
                        // per harvested span, producing the identical string
                        // (and identical parent-key aggregation in
                        // mergeStageTiming) as the old eager concatenation.
                        String spanLabel = spanPasses[i] != null
                                ? timingLabel(spanPasses[i]) : spanNames[i];
                        mergeStageTiming(sums, spanLabel, delta);
                    }
                }
            }
            if (sums.containsKey("composite")) {
                // Keep the total and all visible sub-spans from the same harvest.
                removePublishedPrefixedTimings(COMPOSITE_TIMING_PREFIX);
            }
            if (sums.containsKey("deferred")) {
                removePublishedPrefixedTimings(DEFERRED_TIMING_PREFIX);
            }
            if (sums.containsKey("gbuffers")) {
                removePublishedPrefixedTimings(GBUFFERS_TIMING_PREFIX);
            }
            if (pack.terrainPrograms().hasShadowPass()) {
                // Judge the real span BEFORE the synthetic 0 below is inserted: a present "shadow"
                // sum means this frame actually rendered (full or partial) shadow work, an absent
                // one means the S-4 cache reused the previous map and no span was recorded.
                if (sums.containsKey("shadow")) {
                    // Primitive read (#1822 next41): the boxed Long from sums.get
                    // was unboxed on the next line; containsKey + getOrDefault
                    // keeps the same rendered/reuse split with no box.
                    shadowWindowRenderedNanos += sums.getOrDefault("shadow", 0L);
                    shadowWindowRenderedCount++;
                } else {
                    shadowWindowReuseCount++;
                }
            }
            if (pack.terrainPrograms().hasShadowPass() && !sums.containsKey("shadow")) {
                // S-4 reuse frames omit the shadow pass; report 0 ns rather than carrying over
                // the previous rendered shadow frame's duration.
                sums.put("shadow", 0L);
            }
            if (pack.terrainPrograms().hasShadowPass()) {
                shadowReuse.noteShadowGpuTimeNanos(sums.getOrDefault("shadow", 0L));
            }
            // FACET_FRAME_TAIL correlation seat: publish this harvested frame's GPU stage
            // split. The fullscreen stages have no single stage name - the fullscreen chain
            // is the deferred, composite and final stages - so their sum is the fullscreen
            // part. A stage absent from the harvest stays -1 (unmeasured); the shadow entry
            // above already carries a real 0 for reuse frames by the time this runs.
            long gpuFullscreen = -1L;
            long deferredNanos = sums.getOrDefault("deferred", -1L);
            if (deferredNanos >= 0L) {
                gpuFullscreen = (gpuFullscreen < 0L ? 0L : gpuFullscreen) + deferredNanos;
            }
            long compositeNanos = sums.getOrDefault("composite", -1L);
            if (compositeNanos >= 0L) {
                gpuFullscreen = (gpuFullscreen < 0L ? 0L : gpuFullscreen) + compositeNanos;
            }
            long finalNanos = sums.getOrDefault("final", -1L);
            if (finalNanos >= 0L) {
                gpuFullscreen = (gpuFullscreen < 0L ? 0L : gpuFullscreen) + finalNanos;
            }
            org.soutalab.facet.vulkan.FrameTailTimings.notePackGpuTimings(
                    sums.getOrDefault("shadow", -1L),
                    sums.getOrDefault("gbuffers", -1L),
                    gpuFullscreen);
            sums.putAllInto(stageTimingsNanos);
            trackPublishedPrefixedTimings(sums);
            pendingSpanCounts[slot] = 0;
        }
    }

    /** Stage totals and individual composite pass timings, in nanoseconds. */
    public Map<String, Long> stageTimingsNanos() {
        return Map.copyOf(stageTimingsNanos);
    }

    /** Feeds the executor's stage timings into the FACET_PASS_GPU report seat. */
    public void reportTimings(long frameId) {
        boolean printed = GpuPassTimingReport.printIfDue(frameId, Map.of(), stageTimingsNanos,
                0L, 0L, 0L, 0L, 0, 0L, 0L, 0L, "",
                shadowWindowRenderedNanos, shadowWindowRenderedCount, shadowWindowReuseCount);
        if (printed) {
            // The window is the span since the previous printed line; only a printed line closes it.
            shadowWindowRenderedNanos = 0L;
            shadowWindowRenderedCount = 0L;
            shadowWindowReuseCount = 0L;
        }
        if (pipelineStatsPool != 0L
                && org.soutalab.facet.vulkan.TerrainStatisticsReport.windowDue(frameId)) {
            int resident = -1;
            int mainVis = -1;
            int shadowVis = -1;
            if (terrainDriver instanceof org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage ds) {
                var vg = ds.visibilityGraph();
                resident = vg.lastMainSectionCount();
                mainVis = vg.lastMainVisibleCount();
                shadowVis = vg.lastShadowVisibleCount();
            }
            System.out.printf(java.util.Locale.ROOT,
                    "[Facet] FACET_PACK_TERRAIN_STATS frame=%d visGraph=%b resident=%d mainVis=%d shadowVis=%d"
                            + " shadowIaVerts=%d shadowVs=%d shadowFs=%d shadowVsiPerQuad=%.3f"
                            + " gbufIaVerts=%d gbufVs=%d gbufFs=%d gbufVsiPerQuad=%.3f%n",
                    frameId,
                    org.soutalab.facet.vulkan.terrain.lane1.SectionVisibilityGraph.isEnabled(),
                    resident, mainVis, shadowVis,
                    lastShadowStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.IA_VERTICES],
                    lastShadowStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.VS_INVOCATIONS],
                    lastShadowStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.FS_INVOCATIONS],
                    org.soutalab.facet.vulkan.TerrainStatisticsReport.vsiPerQuad(lastShadowStats),
                    lastGbufStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.IA_VERTICES],
                    lastGbufStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.VS_INVOCATIONS],
                    lastGbufStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.FS_INVOCATIONS],
                    org.soutalab.facet.vulkan.TerrainStatisticsReport.vsiPerQuad(lastGbufStats));
        }
    }

    private void readBackPipelineStats(int slot) {
        if (pipelineStatsPool == 0L || slot < 0 || slot >= framesInFlight) {
            return;
        }
        int strideLongs = org.soutalab.facet.vulkan.TerrainStatisticsReport.RESULT_LONGS_PER_QUERY;
        long strideBytes = org.soutalab.facet.vulkan.TerrainStatisticsReport.RESULT_STRIDE_BYTES;
        int flags = VK_QUERY_RESULT_64_BIT | VK_QUERY_RESULT_PARTIAL_BIT | VK_QUERY_RESULT_WITH_AVAILABILITY_BIT;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            java.nio.LongBuffer buf = stack.mallocLong(strideLongs);
            if (statsShadowRecorded[slot]) {
                int rc = vkGetQueryPoolResults(context.device(), pipelineStatsPool,
                        slot * PACK_STATS_QUERIES_PER_SLOT, 1, buf, strideBytes, flags);
                if (rc == VK_SUCCESS && buf.get(org.soutalab.facet.vulkan.TerrainStatisticsReport.COUNTERS) != 0L) {
                    for (int i = 0; i < lastShadowStats.length; i++) {
                        lastShadowStats[i] = buf.get(i);
                    }
                    // Measured (not derived) shadow-pass counts for FACET_SHADOW_PASS (q-facet-shadow-0080).
                    org.soutalab.facet.vulkan.terrain.lane1.ShadowVertexCensus.noteMeasuredShadowPipelineStats(
                            lastShadowStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.IA_VERTICES],
                            lastShadowStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.IA_PRIMITIVES],
                            lastShadowStats[org.soutalab.facet.vulkan.TerrainStatisticsReport.VS_INVOCATIONS]);
                }
            }
            if (statsGbufRecorded[slot]) {
                int rc = vkGetQueryPoolResults(context.device(), pipelineStatsPool,
                        slot * PACK_STATS_QUERIES_PER_SLOT + 1, 1, buf, strideBytes, flags);
                if (rc == VK_SUCCESS && buf.get(org.soutalab.facet.vulkan.TerrainStatisticsReport.COUNTERS) != 0L) {
                    for (int i = 0; i < lastGbufStats.length; i++) {
                        lastGbufStats[i] = buf.get(i);
                    }
                }
            }
        }
    }

    /** Notes the active pack's name for the pipeline creation record (Q9-5). */
    public void notePackIdentity(String packName) {
        if (!java.util.Objects.equals(this.activePackIdentity, packName)) {
            this.activePackIdentity = packName;
            shadowReuse.invalidate();
            attachments.invalidateTerrainShadowSnapshot();
        }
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
                + " fsChainHits=" + fsChainHits + " packHiZSkips=" + packHiZSkippedFrames
                + " fsChainMisses=" + fsChainMisses
                + " openRenderingDepth=" + renderingDepth
                + " stageTimings=" + stageTimingsNanos.keySet()
                + " shadowCache=[" + shadowReuse.diagnosticsSummary() + "]"
                + " correspondence=[" + PackFrameCorrespondence.summary() + "]";
    }

    private boolean lastChainSeenDeferred;
    private boolean lastChainFinalDrawn;
    private int lastChainSkippedFinal;

    private boolean isCacheableFullscreenPass(PackExecutionPlan.OrderedPass pass,
                                              ActiveRenderTargets swapchain) {
        if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass b) {
            return b.programOrNull() != null;
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass sc) {
            return sc.programOrNull() != null;
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.PreparePass p) {
            return p.programOrNull() != null;
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.DeferredPass d) {
            return d.programOrNull() != null;
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.CompositePass c) {
            return c.programOrNull() != null;
        }
        if (pass instanceof PackExecutionPlan.OrderedPass.FinalPass f) {
            return swapchain != null && !swapchain.colorAttachments().isEmpty()
                    && f.programOrNull() != null;
        }
        return false;
    }

    private int findCacheableFullscreenChainEnd(
            List<PackExecutionPlan.OrderedPass> passes, int startIdx,
            ActiveRenderTargets swapchain,
            boolean lodPending,
            boolean seenDeferredBefore) {
        boolean chainHasDeferred = seenDeferredBefore
                || passes.get(startIdx) instanceof PackExecutionPlan.OrderedPass.DeferredPass;
        int endIdx = startIdx;
        for (int i = startIdx + 1; i < passes.size(); i++) {
            PackExecutionPlan.OrderedPass next = passes.get(i);
            if (!isCacheableFullscreenPass(next, swapchain)) {
                break;
            }
            if (lodPending && chainHasDeferred
                    && !(next instanceof PackExecutionPlan.OrderedPass.DeferredPass)) {
                break;
            }
            if (next instanceof PackExecutionPlan.OrderedPass.DeferredPass) {
                chainHasDeferred = true;
            }
            endIdx = i;
        }
        return endIdx;
    }

    private long computeChainStructureStamp(List<PackExecutionPlan.OrderedPass> passes,
                                            int startIdx, int endIdx,
                                            int slot, PackFrameEnvironment env) {
        long h = 0x517CC1B727220A95L;
        for (int i = startIdx; i <= endIdx; i++) {
            String key = passKey(passes.get(i).name());
            ProgramInfo info = programs.get(key);
            if (info == null) {
                return 0L;
            }
            h = Long.rotateLeft(h ^ structureStamp(info, slot, env), 13) * 0xBF58476D1CE4E5B9L;
        }
        return h;
    }

    private long ensureFsCachePool(int slot) {
        if (fsCacheCommandPools == null) {
            fsCacheCommandPools = new long[framesInFlight];
        }
        long pool = fsCacheCommandPools[slot];
        if (pool != 0L) {
            return pool;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                    .queueFamilyIndex(context.queueFamilyIndex());
            java.nio.LongBuffer handle = stack.mallocLong(1);
            int res = vkCreateCommandPool(context.device(), poolInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateCommandPool(fsChain) failed: " + res);
            }
            pool = handle.get(0);
            fsCacheCommandPools[slot] = pool;
            return pool;
        }
    }

    private VkCommandBuffer allocateFsCacheCmd(int slot) {
        long pool = ensureFsCachePool(slot);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBufferAllocateInfo alloc = VkCommandBufferAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                    .commandPool(pool)
                    .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                    .commandBufferCount(1);
            PointerBuffer ptr = stack.mallocPointer(1);
            int res = vkAllocateCommandBuffers(context.device(), alloc, ptr);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkAllocateCommandBuffers(fsChain) failed: " + res);
            }
            return new VkCommandBuffer(ptr.get(0), context.device());
        }
    }

    private VkCommandBuffer tryReplayOrRecordFullscreenChain(
            VkCommandBuffer cmd, PackFrameSink sink, PackCommandBatch.SpliceTarget spliceTarget,
            List<PackExecutionPlan.OrderedPass> passes, int startIdx, int endIdx,
            int slot, PackFrameEnvironment env, ActiveRenderTargets swapchain,
            List<String> stagesRan) {
        // Ensure no barriers from earlier passes remain un-flushed before splitting cmd,
        // and drain retired image views so graphPoolRetires reflects any view retirement.
        attachments.flushBarriers(cmd);
        checkGraphRetirements();

        long structureHash = computeChainStructureStamp(passes, startIdx, endIdx, slot, env);
        int bucketOrd = stateSpecEnabled ? currentFrameBucket : 0;
        var chainFs = frameState();
        int nearBits = Float.floatToRawIntBits(chainFs.nearPlane);
        int farBits = Float.floatToRawIntBits(chainFs.farPlane);
        int fogRBits = Float.floatToRawIntBits(chainFs.fogColor.x);
        int fogGBits = Float.floatToRawIntBits(chainFs.fogColor.y);
        int fogBBits = Float.floatToRawIntBits(chainFs.fogColor.z);
        boolean hasFinal = false;
        for (int i = startIdx; i <= endIdx; i++) {
            if (passes.get(i) instanceof PackExecutionPlan.OrderedPass.FinalPass) {
                hasFinal = true;
                break;
            }
        }
        long scView = 0L;
        int scW = 0, scH = 0, scFmt = 0, scLoad = 0, scStore = 0;
        boolean mainBorrowed = false;
        if (hasFinal && swapchain != null && !swapchain.colorAttachments().isEmpty()) {
            ActiveRenderTargets.RenderTargetView rv = swapchain.colorAttachments().get(0);
            scView = rv.imageViewHandle();
            scW = swapchain.width();
            scH = swapchain.height();
            scFmt = rv.format();
            scLoad = rv.loadOp().ordinal();
            scStore = rv.storeOp().ordinal();
            // The same answer the final pass is recorded with, so a replay always has the target's direction.
            mainBorrowed = env.swapchainTargetsFlipped();
        }

        CachedFullscreenChainSlot[] bySlot = fsChainCache.get(startIdx);
        if (bySlot == null) {
            bySlot = new CachedFullscreenChainSlot[framesInFlight];
            fsChainCache.put(startIdx, bySlot);
        }
        CachedFullscreenChainSlot slotBucket = bySlot[slot];
        if (slotBucket == null) {
            slotBucket = new CachedFullscreenChainSlot();
            bySlot[slot] = slotBucket;
        }

        // Fast lookup across the per-slot variants (handles rotating swapchain image views).
        CachedFullscreenChain hit = null;
        for (int v = 0; v < FS_CHAIN_MAX_VARIANTS_PER_SLOT; v++) {
            CachedFullscreenChain cand = slotBucket.variants[v];
            if (cand != null && cand.valid
                    && matchesChainOutput(cand, scView, mainBorrowed)
                    && cand.combinedStructureStamp == structureHash
                    && cand.stateBucketOrdinal == bucketOrd
                    && cand.swapchainWidth == scW
                    && cand.swapchainHeight == scH
                    && cand.swapchainColorFormat == scFmt
                    && cand.swapchainLoadOp == scLoad
                    && cand.swapchainStoreOp == scStore
                    && cand.nearPlaneBits == nearBits
                    && cand.farPlaneBits == farBits
                    && cand.fogRBits == fogRBits
                    && cand.fogGBits == fogGBits
                    && cand.fogBBits == fogBBits
                    && attachments.matchesStateSnapshot(cand.entryState)) {
                hit = cand;
                break;
            }
        }

        if (hit != null) {
            int chainStart = writeTimestamp(cmd, slot);
            org.soutalab.facet.vulkan.FramePassTimings.begin("packExecFullscreen");
            VkCommandBuffer nextCmd = spliceTarget != null
                    ? spliceTarget.spliceExternalPrimary(cmd, hit.cmd)
                    : sink.spliceExternalPrimary(hit.cmd);
            if (nextCmd == null) {
                org.soutalab.facet.vulkan.FramePassTimings.end("packExecFullscreen");
                return null;
            }
            attachments.applyStateSnapshot(hit.postState);
            for (int i = startIdx; i <= endIdx; i++) {
                stagesRan.add(stageNameOf(passes.get(i)));
            }
            lastChainSeenDeferred = hit.seenDeferred;
            lastChainFinalDrawn = hit.finalDrawn;
            lastChainSkippedFinal = hit.skippedFinalCount;
            fsChainHits++;
            org.soutalab.facet.vulkan.FramePassTimings.end("packExecFullscreen");
            int chainEnd = writeTimestamp(nextCmd, slot);
            if (chainStart >= 0 && chainEnd >= 0) {
                recordStageSpan(passes.get(startIdx), chainStart, chainEnd);
            }
            return nextCmd;
        }

        // Cache miss: select an empty or round-robin variant slot and record the chain once.
        int targetIdx = -1;
        for (int v = 0; v < FS_CHAIN_MAX_VARIANTS_PER_SLOT; v++) {
            if (slotBucket.variants[v] == null) {
                targetIdx = v;
                break;
            }
        }
        if (targetIdx < 0) {
            targetIdx = slotBucket.nextEvict;
            slotBucket.nextEvict = (slotBucket.nextEvict + 1) % FS_CHAIN_MAX_VARIANTS_PER_SLOT;
        }
        CachedFullscreenChain entry = slotBucket.variants[targetIdx];
        if (entry == null) {
            entry = new CachedFullscreenChain(allocateFsCacheCmd(slot));
            slotBucket.variants[targetIdx] = entry;
        }
        entry.valid = false;
        PackAttachments.StateSnapshot previousEntryState = entry.entryState;
        PackAttachments.StateSnapshot previousPostState = entry.postState;
        PackAttachments.StateSnapshot entryState =
                attachments.captureStateSnapshot(previousEntryState);
        VkCommandBuffer cachedCmd = entry.cmd;
        int chainStart = writeTimestamp(cmd, slot);
        org.soutalab.facet.vulkan.FramePassTimings.begin("packExecFullscreen");
        boolean recordedOk = false;
        boolean chainSeenDeferred = false;
        boolean chainFinalDrawn = false;
        int chainSkippedFinal = 0;
        long epochBefore = graphPoolRetires;
        recordingFsChain = true;
        fsChainUsedMutableSet = false;
        try {
            int resetRes = vkResetCommandBuffer(cachedCmd, 0);
            if (resetRes != VK_SUCCESS) {
                throw new IllegalStateException("vkResetCommandBuffer(fsChain) failed: " + resetRes);
            }
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO)
                        .flags(0);
                int beginRes = vkBeginCommandBuffer(cachedCmd, beginInfo);
                if (beginRes != VK_SUCCESS) {
                    throw new IllegalStateException("vkBeginCommandBuffer(fsChain) failed: " + beginRes);
                }
            }
            for (int i = startIdx; i <= endIdx; i++) {
                PackExecutionPlan.OrderedPass p = passes.get(i);
                if (p instanceof PackExecutionPlan.OrderedPass.BeginPass begin) {
                    runFullscreenPass(cachedCmd, passKey(begin.name()),
                            begin.programOrNull(),
                            begin.inputTargets(), begin.outputTargets(), begin.barrier(),
                            slot, env, null, begin.flipTargets(), null,
                            begin.viewport(), null, begin.deadOutputs());
                } else if (p instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass shadowcomp) {
                    runFullscreenPass(cachedCmd, passKey(shadowcomp.name()),
                            shadowcomp.programOrNull(),
                            shadowcomp.inputTargets(), shadowcomp.outputTargets(), shadowcomp.barrier(),
                            slot, env, null, shadowcomp.flipTargets(), null,
                            shadowcomp.viewport(), null, shadowcomp.deadOutputs());
                } else if (p instanceof PackExecutionPlan.OrderedPass.PreparePass prepare) {
                    runFullscreenPass(cachedCmd, passKey(prepare.name()),
                            prepare.programOrNull(),
                            prepare.inputTargets(), prepare.outputTargets(), prepare.barrier(),
                            slot, env, null, prepare.flipTargets(), prepare.blendSpec(),
                            prepare.viewport(), null, prepare.deadOutputs());
                } else if (p instanceof PackExecutionPlan.OrderedPass.DeferredPass deferred) {
                    chainSeenDeferred = true;
                    runFullscreenPass(cachedCmd, passKey(deferred.name()),
                            deferred.programOrNull(),
                            deferred.inputTargets(), deferred.outputTargets(), deferred.barrier(),
                            slot, env, null, deferred.flipTargets(), deferred.blendSpec(),
                            deferred.viewport(), deferred.halfResPlan(), deferred.deadOutputs());
                } else if (p instanceof PackExecutionPlan.OrderedPass.CompositePass composite) {
                    runFullscreenPass(cachedCmd, passKey(composite.name()),
                            composite.programOrNull(),
                            composite.inputTargets(), composite.outputTargets(), composite.barrier(),
                            slot, env, null, composite.flipTargets(), composite.blendSpec(),
                            composite.viewport(), composite.halfResPlan(), composite.deadOutputs());
                } else if (p instanceof PackExecutionPlan.OrderedPass.FinalPass finalPass) {
                    if (swapchain == null) {
                        chainSkippedFinal++;
                    } else if (runFullscreenPass(cachedCmd, passKey(finalPass.name()),
                            finalPass.programOrNull(),
                            finalPass.inputTargets(), List.of(), finalPass.barrier(),
                            slot, env, swapchain, List.of(), finalPass.blendSpec(),
                            finalPass.viewport(), null, List.of())) {
                        chainFinalDrawn = true;
                    } else {
                        chainSkippedFinal++;
                    }
                }
            }
            attachments.flushBarriers(cachedCmd);
            int endRes = vkEndCommandBuffer(cachedCmd);
            if (endRes != VK_SUCCESS) {
                throw new IllegalStateException("vkEndCommandBuffer(fsChain) failed: " + endRes);
            }
            recordedOk = true;
        } finally {
            recordingFsChain = false;
            if (!recordedOk) {
                vkResetCommandBuffer(cachedCmd, 0);
                org.soutalab.facet.vulkan.FramePassTimings.end("packExecFullscreen");
            }
        }
        entry.entryState = entryState;
        entry.postState = attachments.capturePostState(entryState, previousPostState);
        entry.combinedStructureStamp = structureHash;
        entry.stateBucketOrdinal = bucketOrd;
        saveChainOutput(entry, scView, mainBorrowed);
        entry.swapchainWidth = scW;
        entry.swapchainHeight = scH;
        entry.swapchainColorFormat = scFmt;
        entry.swapchainLoadOp = scLoad;
        entry.swapchainStoreOp = scStore;
        entry.nearPlaneBits = nearBits;
        entry.farPlaneBits = farBits;
        entry.fogRBits = fogRBits;
        entry.fogGBits = fogGBits;
        entry.fogBBits = fogBBits;
        entry.seenDeferred = chainSeenDeferred;
        entry.finalDrawn = chainFinalDrawn;
        entry.skippedFinalCount = chainSkippedFinal;
        entry.valid = (graphPoolRetires == epochBefore && !fsChainUsedMutableSet);

        VkCommandBuffer nextCmd = spliceTarget != null
                ? spliceTarget.spliceExternalPrimary(cmd, cachedCmd)
                : sink.spliceExternalPrimary(cachedCmd);
        if (nextCmd == null) {
            org.soutalab.facet.vulkan.FramePassTimings.end("packExecFullscreen");
            attachments.applyStateSnapshot(entryState);
            return null;
        }
        for (int i = startIdx; i <= endIdx; i++) {
            stagesRan.add(stageNameOf(passes.get(i)));
        }
        lastChainSeenDeferred = chainSeenDeferred;
        lastChainFinalDrawn = chainFinalDrawn;
        lastChainSkippedFinal = chainSkippedFinal;
        fsChainMisses++;
        org.soutalab.facet.vulkan.FramePassTimings.end("packExecFullscreen");
        int chainEnd = writeTimestamp(nextCmd, slot);
        if (chainStart >= 0 && chainEnd >= 0) {
            recordStageSpan(passes.get(startIdx), chainStart, chainEnd);
        }
        return nextCmd;
    }

    @Override
    public void close() {
        if (fsCacheCommandPools != null) {
            for (int i = 0; i < fsCacheCommandPools.length; i++) {
                if (fsCacheCommandPools[i] != 0L) {
                    vkDestroyCommandPool(context.device(), fsCacheCommandPools[i], null);
                    fsCacheCommandPools[i] = 0L;
                }
            }
            fsChainCache.clear();
            lastPackHiZValid = false;
        }
        if (timestampPool != 0L) {
            vkDestroyQueryPool(context.device(), timestampPool, null);
            timestampPool = 0L;
        }
        if (pipelineStatsPool != 0L) {
            vkDestroyQueryPool(context.device(), pipelineStatsPool, null);
            pipelineStatsPool = 0L;
        }
        // Pipelines/creation pool close before the descriptor manager: a prewarm
        // compile that outlived the bounded wait may still be inside the driver
        // with a descriptor pipeline layout, so defer that teardown until the
        // factory's active creations drain rather than destroying the layout
        // underneath the worker.
        boolean descriptorsSafeToClose = pipelines.closeAndReportDrained();
        if (descriptorsSafeToClose) {
            context.facet$runWhileDeviceLive(descriptors::close);
        } else {
            // Deferred until the prewarm compile drains, then run under the context's
            // device-use guard: context teardown may destroy the device first, in which
            // case the context's descriptor pools and layouts die with it and this close
            // must be skipped rather than run against a dead device.
            pipelines.whenCreationsDrained(() ->
                    context.facet$runWhileDeviceLive(descriptors::close));
        }
        mainDepthSeed.close();
        bilateralUpsampler.close();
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
        if (gpuVertexRepack != null) {
            gpuVertexRepack.close();
            gpuVertexRepack = null;
        }
        if (repackCache != null) {
            repackCache.close();
            repackCache = null;
        }
        if (windowStaging != null) {
            for (WindowStaging staging : windowStaging) {
                for (PackGpuBuffer buffer : staging.buffers) {
                    buffer.close();
                }
            }
            windowStaging = null;
        }
        if (windowDrawRing != null) {
            windowDrawRing.close();
            windowDrawRing = null;
        }
        for (RetiredWindowDrawRing retired : retiredWindowDrawRings) {
            retired.ring().close();
        }
        retiredWindowDrawRings.clear();
    }

    static boolean hasPlannedShadowPass(PackExecutionPlan plan) {
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass) {
                return true;
            }
        }
        return false;
    }

    /**
     * W2-05: the FULLSCREEN slice is consumed only by the fullscreen pass kinds
     * (begin / shadow-composite / prepare / deferred / composite / final, all routed
     * through runFullscreenPass) and by compute passes outside the shadow stage
     * (runComputePass binds FULLSCREEN for every non-SHADOW stage). A plan with
     * none of those — a terrain-only pack — never reads the slice, so patching it
     * (a full block copy plus the stage-dependent field writes) every frame is
     * pure packUniforms cost. Mirrors {@link #needsShadowUniformSlice}.
     */
    static boolean needsFullscreenUniformSlice(PackExecutionPlan plan) {
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.BeginPass
                    || pass instanceof PackExecutionPlan.OrderedPass.ShadowCompositePass
                    || pass instanceof PackExecutionPlan.OrderedPass.PreparePass
                    || pass instanceof PackExecutionPlan.OrderedPass.DeferredPass
                    || pass instanceof PackExecutionPlan.OrderedPass.CompositePass
                    || pass instanceof PackExecutionPlan.OrderedPass.FinalPass) {
                return true;
            }
            if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass compute
                    && compute.stage() != PackExecutionPlan.OrderedPass.ComputeStage.SHADOW) {
                return true;
            }
        }
        return false;
    }

    static boolean needsShadowUniformSlice(PackExecutionPlan plan) {
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass) {
                return true;
            }
            if (pass instanceof PackExecutionPlan.OrderedPass.ComputePass compute
                    && compute.stage() == PackExecutionPlan.OrderedPass.ComputeStage.SHADOW) {
                return true;
            }
        }
        return false;
    }
}
