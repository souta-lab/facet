package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkBufferMemoryBarrier2;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDrawIndexedIndirectCommand;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkQueueFamilyProperties;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.vulkan.DrawCounters;
import org.soutalab.facet.vulkan.PipelineCreateCensus;
import org.soutalab.facet.vulkan.SelectionMatrixDump;
import org.soutalab.facet.vulkan.VulkanDepthFormat;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendFactor;
import org.soutalab.facet.core.shader.BlendOp;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.ShaderStage;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.vulkan.FrameCoordinator;
import org.soutalab.facet.vulkan.pack.ShaderPackRuntime;
import org.soutalab.facet.vulkan.FrameImageTarget;
import org.soutalab.facet.vulkan.FrameSubmissionScheduler;
import org.soutalab.facet.vulkan.GllessFrameTarget;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanHostBuffer;
import org.soutalab.facet.vulkan.VulkanRetireQueue;
import org.soutalab.facet.vulkan.hal.AsyncComputeQueue;
import org.soutalab.facet.vulkan.hal.SlabAllocator;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * The Lane 1 terrain frontend inside the window backend (S2-b): owns the resident section store,
 * the slab spaces, the descriptor sets and the built-in axis/general programs, and records Lane 1
 * draws into the frame's render pass through {@link TerrainDrawStage}. The backend's frame shell
 * (render pass, swapchain borrow, immediate flush ordering) stays in {@code VulkanRenderer}; this
 * class is only the terrain lane's HAL: it builds pipelines from {@link TerrainStageProgram}s and
 * decides nothing else.
 * <p>
 * Main draws can use the GPU frustum cull. Fog rides a per-kind uniform block (binding 8) written at
 * {@link #prepareFrame} from the backend's immediate fog state, so the built-in fragment matches
 * the vanilla fog the GL path applied.
 */
public final class Lane1TerrainFrontend implements TerrainDrawStage.IndirectDrawSink {

    // Sized from the Gate G1 flight scene's measured demand (2,269 sections resident):
    // axis 32.6 MB (~14 KB/section), general 67.1 MB and FULL at 64 MB (~30 KB/section -
    // the general quad is 64 B against the axis quad's 16 B, and un-packed geometry
    // (leaves, cutout, non-cube) lands there). General gets the headroom; axis keeps 2x.
    private static final long AXIS_SLAB_BYTES = 96L * 1024L * 1024L;
    /** Step 4 (Cluster GPU Culling): default-on 64-quad cluster AABB frustum/Hi-Z culling. */
    public static final boolean CLUSTER_CULL_ENABLED = ClusterBoundsPacker.CLUSTER_CULL_ENABLED;
    private static final int CLUSTER_BOUNDS_COUNT =
            (int) (AXIS_SLAB_BYTES / ClusterBoundsPacker.CLUSTER_ALIGNMENT_BYTES);
    private static final long CLUSTER_BOUNDS_BYTES =
            (long) CLUSTER_BOUNDS_COUNT * Integer.BYTES;
    private static final long GENERAL_SLAB_BYTES = 192L * 1024L * 1024L;
    // The auxiliary slab carries the pack mc_Entity columns (2 B per axis quad) and, since
    // R-107, the unconditional per-corner light columns (8 B per quad over both quad kinds),
    // and the requirement-driven columns that share this slab: mc_Entity (2 B per axis quad)
    // and mc_midTexCoord (8 B per logical quad over both kinds, Q8 / ledger D-137).
    // Worst-case sizing against the geometry slabs' quad ceilings: ~6M axis quads and ~2.4M
    // general quads of light (48 MB + 19 MB), the same again of mid-texcoord (48 MB + 19 MB),
    // plus ~12 MB of mc_Entity columns - ~146 MB at the simultaneous maximum, so the slab is
    // sized with headroom above it. Anything past the ceiling is refused per section by the
    // store's allocation accounting (the section stays unarmed, never garbage).
    private static final long AUX_SLAB_BYTES = 160L * 1024L * 1024L;
    private static final int MAX_SECTIONS = 32768;
    private static final long DESC_BYTES = (long) MAX_SECTIONS
            * org.soutalab.facet.core.geometry.SectionDesc.BYTE_SIZE;
    /** Layer-range block: three 16-byte ranges per section, independent of the descriptor size. */
    private static final long RANGES_BYTES = (long) MAX_SECTIONS * 48L;
    /**
     * PR-3 A/B probe ({@code -Dfacet.debug.probes=facet.vulkan.singleBoundaryUploadFlush=true}, default
     * off): the descriptor sync's mid-frame {@code flushUploads()} is skipped while the unified frame
     * buffer is open; the frame boundary's single flush lands the copies first by queue order. The
     * coordinator owns the flag's documentation; this is the same probe read on the Lane 1 seat.
     */
    /**
     * Terrain-only Render Worker Thread prototype switch
     * ({@code -Dfacet.debug.probes=facet.vulkan.terrainWorkerProto}, default off).
     * When off, zero worker threads are spawned and {@link #recordPass} executes the
     * existing inline recording path unchanged.
     */
    private static final boolean TERRAIN_WORKER_PROTO =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.terrainWorkerProto");

    public static boolean terrainWorkerProtoEnabled() {
        return TERRAIN_WORKER_PROTO;
    }

    private TerrainRenderWorker terrainWorker;
    private boolean workerCaptureActive;
    private int[] workerCapturePacked;
    private int workerCaptureCount;

    private static final boolean SINGLE_BOUNDARY_UPLOAD_FLUSH =
            true;
    /**
     * Final-form Step 7 probe ({@code -Dfacet.debug.probes=facet.vulkan.persistentDescriptors=true},
     * default on since final-form Step 1): the terrain image descriptors are treated as a persistent
     * per-slot table - a slot's sets are rewritten only when the full written
     * tuple (atlas view, lightmap view, atlas sampler, lightmap sampler,
     * capture family count) changes, not on the view pair alone. A sampler
     * recreation (TP-5) moves the tuple's sampler handle, so it forces the
     * rewrite through the same comparison rather than through the boundViews
     * reset alone. Off, the gate is the legacy view-pair check, unchanged.
     */
    private static final boolean PERSISTENT_DESCRIPTORS =
            true;
    /**
     * PR-4 (redesign): the logical-region hierarchy's master switch, owned by the store
     * ({@code -Dfacet.debug.probes=facet.terrain.logicalRegions=true}, default on since final-form Step 1). While
     * on, the cull programs are the region variants (one extra region-record binding) and
     * the record table is synced per frame slot; while off, every path below is the
     * historical one, untouched.
     */
    private static final boolean LOGICAL_REGIONS = TerrainSectionStore.LOGICAL_REGIONS;
    /**
     * Final-form Step 6: the region hierarchy switch, owned by the store
     * ({@code -Dfacet.debug.probes=facet.terrain.regionHierarchy=true}, default on since final-form Step 1). On the
     * CPU side it arms the draw stage's two-tier region walk; on this side it is one of the
     * arming inputs of the two-stage GPU cull below.
     */
    private static final boolean REGION_HIERARCHY = TerrainSectionStore.REGION_HIERARCHY;
    /**
     * Final-form Step 6 probe ({@code -Dfacet.debug.probes=facet.terrain.twoStageGpuCull=true},
     * default on since final-form Step 1): the main cull runs as two dispatches - a region cull that compacts the
     * frustum-surviving region blocks into a survivor list and sizes the section cull's
     * indirect dispatch - instead of the flat span-wide dispatch. Arming is resolved per
     * frontend by {@link #facet$twoStageCullArmed}; the shadow cull keeps the PR-4 form.
     */
    private static final boolean TWO_STAGE_GPU_CULL =
            true;
    /** Survivor list bytes: one count word plus one block index per region block. */
    private static final long SURVIVOR_BYTES =
            (1L + RegionSlotAllocator.MAX_BLOCKS) * Integer.BYTES;
    /** Indirect dispatch args of the two-stage section cull: one VkDispatchIndirectCommand. */
    private static final long DISPATCH_ARGS_BYTES = 3L * Integer.BYTES;
    /** Workgroups of the region cull dispatch: one invocation per region block. */
    private static final int REGION_CULL_GROUPS = (RegionSlotAllocator.MAX_BLOCKS + 63) / 64;
    private static final int FACE_COUNTS_PER_SECTION = 12;
    private static final long FACE_COUNTS_BYTES = (long) MAX_SECTIONS * FACE_COUNTS_PER_SECTION * Integer.BYTES;
    /**
     * The rasterizer front face for every Lane 1 pipeline. The axis stream winds
     * counter-clockwise seen from a quad's outward side in OpenGL terms (the vertex
     * stage mirrors corner U by word0 bit 20 to make it so), the frame transform
     * chain flips Y nowhere (the projection only remaps depth, the viewport is
     * positive-height), and Vulkan's framebuffer Y axis runs the other way from
     * OpenGL's window coordinates - so GL's counter-clockwise front faces are
     * Vulkan's clockwise ones. This is the same mapping {@code VulkanCullState}
     * encodes for the immediate path, verified against real GL. Declaring the OpenGL value here
     * marks every outward terrain face as back-facing and culls it (the inside-out
     * terrain of 2026-11-29); {@code Lane1FrontFaceContractTest} pins this value
     * together with the shader's winding arithmetic.
     */
    public static final int FRONT_FACE = VK10.VK_FRONT_FACE_CLOCKWISE;
    /** DrawPush byte offsets: mat4 0, camera section 64, grid origin 80, metadata 96, camera fraction 112. */
    private static final int PUSH_BYTES = 128;
    /** FogBlock: vec4 fogColor (0) + vec3 camera (16) + start (28) + end (32) + density (36) + mode (40) + cutoff (44) + vec2 atlasCells (48). */
    private static final int FOG_BYTES = 64;
    /**
     * C3-LUT: the light map republished as a uniform LUT - one vec4 per texel
     * of the 16x16 map (std140 array stride 16 B, 4 KiB total) at binding 11.
     * The 16-wide shape is not a new assumption: the corner-light sums the
     * vertex stage already consumed only make sense against a 16-texel map
     * (the retired sampler path mapped sum/64 + 1/32 into it), so the LUT
     * publishes exactly the grid the old fetch sampled.
     */
    static final int LIGHT_LUT_BINDING = 11;
    private static final int LIGHTMAP_SIDE = 16;
    private static final int LIGHT_LUT_BYTES = LIGHTMAP_SIDE * LIGHTMAP_SIDE * 16;
    /**
     * Texture-cell table capacity: one uvec2 (cellU, cellV) per sprite texture index. An index
     * past it resolves to cell 0, the atlas's first sprite, so it must hold every sprite a face
     * can name: a large pack, or CTM tiles Facet composes itself, can pass 8192 sprites.
     * 65536 is what a full 4096x4096 atlas of 16-pixel sprites holds; the entries cost 512 KiB
     * here and 1 MiB in the rectangle table. The tables are not grown in place: their buffers
     * are bound once and their handles must stay fixed for the frontend's lifetime (C-8).
     */
    static final int MAX_TEXTURE_CELLS = 1 << 16;
    /** The largest usage step {@link #setTextureCellTable} has logged, see {@link #textureTableStep}. */
    private int textureTableReportedStep;
    private static final long TEXTURE_CELL_BYTES = (long) MAX_TEXTURE_CELLS * 8L;
    /** Sprite-rectangle table capacity: one vec4 (uvMin, uvSize) per sprite texture index. */
    private static final long TEXTURE_RECT_BYTES = (long) MAX_TEXTURE_CELLS * 16L;
    /** Indirect draw commands for both the host staging and the GPU cull buffers. */
    private static final int COMMAND_STRIDE = VkDrawIndexedIndirectCommand.SIZEOF;
    private static final int MAX_INDIRECT_COMMANDS = 16384;
    private static final long INDIRECT_BYTES = (long) MAX_INDIRECT_COMMANDS * COMMAND_STRIDE;
    private static final int FRAME_SLOTS = FrameSubmissionScheduler.FRAME_SLOTS;
    /**
     * K3 retreat (governing plan section 5.4, Gate G2-31): the trigger fired at the
     * first remeasure on UHD 630 - the S1_cull_lightgrid + S3_hiz non-overlapping
     * steady sum was about 1.11 ms against the 0.60 ms line - so on integrated GPUs
     * the GPU cull dispatch and the Hi-Z build default off, and the frame is carried
     * by the draw stage's CPU visible-set path (the fallback recordCullDispatch
     * already disarms to when the dispatch cannot arm). An explicit
     * facet.lane1.gpuCull / facet.lane1.hiZ property wins in either direction;
     * every other device type (and an unreported type) keeps the historical on.
     *
     * Pack axis (GPUCULL-STATIC-2026-12-05, q-facet-v040-0282): the cull's
     * break-even is its fixed machinery cost (Hi-Z build + occlusion test +
     * indirect recording) against the draw work it avoids, and the measured
     * pair splits on scene draw weight - light BSL frames gain from off
     * (-12.0%), heavy Complementary frames lose (+3.0%). The first cut made
     * the non-integrated default follow whether a shader pack is active
     * (pack on -> on, vanilla -> off), but the acceptance leg
     * (ACCEPT-0283-GPUCULL-2026-12-06) measured the opposite sign on a
     * static vanilla scene: off cost 2317 us against on at 1101 us
     * (on -52%). GPUCULL-STATIC section 4 pre-registered exactly this
     * outcome - "if off worsens the static leg, return the vanilla branch
     * to on" - and ruling B (2026-12-06, #31310) applied it: the vanilla
     * branch is back to on, and the pack branch keeps its on. The pack
     * axis therefore no longer changes the resolved value outside the
     * integrated retreat, but the resolution still takes the pack-active
     * snapshot (and B-2 re-resolves it on every pack transition), so the
     * seat that would carry a future pack-side condition stays wired. The
     * integrated retreat above is unchanged and outranks the pack axis.
     * Hi-Z resolves through this same rule with its own explicit property,
     * so its default tracks the gpuCull resolution (measured: the Hi-Z
     * path is part of the GPU cull path, not an independent knob).
     *
     * Vendor narrowing (#2098): the retreat's only measurement is Intel
     * (UHD 630). Issue #2098 measured an AMD RDNA2 integrated GPU with the
     * cull forced on and found the heavy-scene terrain cost collapsing
     * (terrainGpu p50 7.7-11.0 ms to 1.2-1.6 ms, no false culling seen),
     * so the integrated leaf now splits on vendor: an AMD integrated GPU
     * (vendorID 0x1002) defaults on like every non-integrated class, and
     * every other integrated GPU - Intel, and any vendor this rule has no
     * measurement for, including an unreported vendor - keeps the retreat.
     * That measurement was validation-on with no same-setting repeat, so
     * the AMD leaf carries a pre-registered acceptance measurement
     * (PREREG-2098-AMD on issue #2098: direct S1/S3 timing, same-setting
     * repeat control, validation off); if that leg fails its registered
     * line, the AMD leaf reverts. The two-stage cull's hard integrated
     * exclusion ({@link #facet$twoStageCullArmed}) is a separate call and
     * is not narrowed here.
     */
    static boolean facet$gpuFeatureDefault(String explicitValue, int deviceType, boolean packActive) {
        return facet$gpuFeatureDefault(explicitValue, deviceType, 0, packActive);
    }

    /** The PCI vendor ID of AMD ({@code VkPhysicalDeviceProperties.vendorID}). */
    static final int AMD_VENDOR_ID = 0x1002;

    /**
     * The vendor-aware form of the resolution rule. {@code vendorId} is the
     * selected device's PCI vendor ID (0 = unreported, which is not AMD and
     * therefore keeps the retreat on integrated devices).
     */
    static boolean facet$gpuFeatureDefault(String explicitValue, int deviceType, int vendorId,
                                           boolean packActive) {
        if (explicitValue != null) {
            return DebugProps.parse(explicitValue, false);
        }
        if (deviceType == VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU
                && vendorId != AMD_VENDOR_ID) {
            return false;
        }
        // Ruling B: the vanilla leaf and the pack-active leaf both resolve
        // on (see the pack-axis note above). packActive stays a resolution
        // input - B-2 re-resolves on pack transitions through this rule -
        // so a future pack-side condition lands here without rewiring.
        return true;
    }

    /**
     * The (gpuCull, hiZ) pair resolved for one pack-active snapshot, through the
     * single rule above with each switch's own explicit property. The
     * constructor resolves the pair for the construction-time snapshot and
     * {@link #facet$applyPackActive(boolean)} re-resolves it for every later
     * snapshot, so both seats share exactly one resolution shape.
     */
    static boolean[] facet$resolvePackDefaults(String gpuCullExplicit, String hiZExplicit,
                                               int deviceType, boolean packActive) {
        return facet$resolvePackDefaults(gpuCullExplicit, hiZExplicit, deviceType, 0, packActive);
    }

    /** The vendor-aware form of {@link #facet$resolvePackDefaults(String, String, int, boolean)}. */
    static boolean[] facet$resolvePackDefaults(String gpuCullExplicit, String hiZExplicit,
                                               int deviceType, int vendorId, boolean packActive) {
        return new boolean[]{
                facet$gpuFeatureDefault(gpuCullExplicit, deviceType, vendorId, packActive),
                facet$gpuFeatureDefault(hiZExplicit, deviceType, vendorId, packActive)};
    }

    /**
     * Whether the two-stage GPU cull (final-form Step 6) may arm: every probe in its chain
     * is on - the store's region hierarchy, the logical-region slot layout the region
     * records describe, and the two-stage probe itself - and the device is not an
     * integrated GPU. The integrated exclusion is a hardware gate in the PC-5 sense, not a
     * fallback: on Gen9.5 parts the two-tier CPU region cull is the primary design and the
     * compute cull machinery (this stage included) stays off, exactly as the K3 retreat
     * resolved gpuCull / hiZ above - a resolution this gate never touches.
     */
    static boolean facet$twoStageCullArmed(boolean regionHierarchy, boolean twoStageProbe,
                                           boolean logicalRegions, int deviceType) {
        return regionHierarchy && twoStageProbe && logicalRegions
                && deviceType != VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
    }

    /** The two-stage cull's arming for this frontend's probes and device, resolved once per call from final inputs. */
    private boolean twoStageCullArmed() {
        return facet$twoStageCullArmed(REGION_HIERARCHY, TWO_STAGE_GPU_CULL, LOGICAL_REGIONS,
                resolutionDeviceType);
    }

    // Not final (B-2, bug-scout2-2026-12-06): the pack axis of the resolution
    // is session-mutable - a pack activates and deactivates while this
    // frontend lives - so the unspecified switches are re-resolved on every
    // pack transition through facet$applyPackActive. Volatile because the
    // re-resolution happens on the frame thread while census / diagnostic
    // readers may sample the switches off it.
    private volatile boolean gpuCull;
    private volatile boolean hiZ;
    /** The explicit gpuCull property captured at construction (null = unspecified). */
    private final String gpuCullExplicit;
    /** The explicit hiZ property captured at construction (null = unspecified). */
    private final String hiZExplicit;
    /** The device type the resolution was (and is re-) run against. */
    private final int resolutionDeviceType;
    /** The device vendor the resolution was (and is re-) run against (#2098 narrowing). */
    private final int resolutionVendorId;
    /** The pack-active snapshot the live gpuCull / hiZ pair was resolved for. */
    private boolean packActiveAtResolution;
    /** The device-local preference the cull staging buffers are created with. */
    private final boolean cullStagingDeviceLocal;
    /** True only when {@code -Dfacet.lane1.hiZ} was explicitly set on ({@code =1} / {@code =true}) by the user/harness. */
    private final boolean hiZExplicitlyForced;
    /** Adaptive yield gate for vanilla (non-pack) Hi-Z pyramid construction. */
    private final VanillaHiZAdaptiveGate vanillaHiZGate = new VanillaHiZAdaptiveGate();
    private final StaticCullReuseGate staticCullGate = new StaticCullReuseGate(FRAME_SLOTS);
    /** Whether the cull dispatch recorded into each frame slot ran vanilla Hi-Z occlusion tests. */
    private final boolean[] cullSlotVanillaHiZ = new boolean[FRAME_SLOTS];
    /**
     * The reach of the atlas sampler built at construction, before any pass has named an
     * atlas: level 0 only. The placeholder is never the steady state - the first pass that
     * binds an atlas replaces it with that image's own supplied chain depth through
     * {@link #ensureAtlasSampler(int, float)} - and level 0 is the one reach that cannot read a
     * level no producer wrote, so an atlas bound before its depth is known is still safe.
     */
    static final int ATLAS_SAMPLER_INITIAL_MAX_LOD = 0;
    private static final int MAX_AXIS_RUNS_PER_SECTION = 3;
    // A-9 (q-facet-v040-0153) + q-facet-v040-0193: both culls split both axis
    // streams (SOLID since A-9, CUTOUT since q-0193) into up to
    // MAX_AXIS_RUNS_PER_SECTION runs per section, so each axis region holds
    // that many sections' worth of commands. Region bases in MAX_SECTIONS
    // strides: 0 (SOLID axis), 3 (SOLID general), 4 (CUTOUT axis), 7 (CUTOUT
    // general); the block is 2 * RUNS + 2 strides in both culls, laid out
    // identically by the shaders' emitCommand, drawPass and the census capture.
    // Main cull adds front-to-back distance rings for SOLID axis (region 4 at 8, region 5 at 11)
    // and SOLID general far ring (region 7 at stride 14). comp-c1-rings appends
    // the CUTOUT rings after that block: axis mid (region 8 at stride
    // 4 * RUNS + 3), axis far (region 9 at 5 * RUNS + 3) and general far
    // (region 10 at 6 * RUNS + 3) - seven strides more, main block only.
    // C4 appends CUTOUT distant rings past C1's block: axis distant (region 11 at
    // stride 6 * RUNS + 4 = 22) and general distant (region 12 at stride 7 * RUNS + 4 = 25),
    // totalling 7 * RUNS + 5 = 26 strides and 13 counters (main block only).
    private static final long CULL_COMMAND_BYTES =
            (7L * MAX_AXIS_RUNS_PER_SECTION + 5L) * MAX_SECTIONS * COMMAND_STRIDE;
    private static final long SHADOW_CULL_COMMAND_BYTES =
            (2L * MAX_AXIS_RUNS_PER_SECTION + 2L) * MAX_SECTIONS * COMMAND_STRIDE;
    // 15 counters: the main cull's draw counters live at 0-5 and 7-12 (6 is
    // its surviving-section census), 13/14 are the #1748 S1 cluster census
    // (clusters tested / culled); the shadow cull uses the first 8 only
    // (there 7 is its emitted-quad census). Both counter buffers share this
    // size; the shadow shader simply never touches the tail.
    private static final long COUNTER_BYTES = 15L * Integer.BYTES;
    /**
     * Probe gate for the #1748 S1 cluster census ({@code facet.debug.clusterCullCensus},
     * default off): while on, the cull counter buffers stay host-mapped so
     * {@link #drainCompletedClusterCullCounters} can read counters 13/14 at
     * frame-slot reuse, and the census line prints from {@link ClusterCullCensus}.
     */
    private static final boolean CLUSTER_CULL_CENSUS_PROBE =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.clusterCullCensus");
    // 128 since Wave 23: the fog-occlusion tuple (fogCull) occupies offsets 112-127.
    private static final long HIZ_PARAMS_BYTES = 128L;
    private static final long SECTION_BITS_BYTES = (MAX_SECTIONS / 32L) * Integer.BYTES;
    private static final int MAX_HIZ_LEVELS = 31;
    private static final int KIND_COUNT = 3;

    private final VulkanContext context;
    private boolean computeQueue;
    private final SlabSpace axisSpace;
    private final SlabSpace generalSpace;
    private final SlabSpace auxSpace;
    /**
     * The zero-copy staging chunk pool (final-form Step 5): created only when the
     * slabs are device-local (the staged path's whole point) and the
     * {@code facet.terrain.zeroCopyStaging} probe is on; {@code null} otherwise,
     * in which case every build takes the legacy raw path. Workers acquire chunks
     * through the backend seat; this frontend owns the pool's lifecycle and its
     * timeline retirement (contract UO-2).
     */
    private final StagingChunkPool stagingPool;
    private final Lane1QuadIndices axisIndices;
    private final Lane1QuadIndices generalIndices;
    // Volatile: clearWorld swaps the store under the frontend monitor while the
    // upload/remove entry points read it lock-free (issue #446), so the swap
    // must be safely published to those readers.
    private volatile TerrainSectionStore store;
    private TerrainWorld world;
    private TerrainDrawStage drawStage;
    /**
     * The vertex requirements last pushed through the backend seat, remembered
     * across {@link #clearWorld()}: a world drop rebuilds the store, and a
     * fresh store starts at NONE - without this memory the pack active across
     * the drop would silently lose its auxiliary columns until the next pack
     * switch pushed them again (diagnosis T1-2).
     */
    // Volatile: clearWorld snapshots it outside the frontend monitor while
    // building the replacement store (issue #446).
    private volatile org.soutalab.facet.core.shader.TerrainVertexRequirements appliedRequirements =
            org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE;

    // W2: the descriptor/ranges staging is pure CPU-side scratch - the GPU only ever
    // reads the per-slot snapshots below - so it lives in ordinary cached off-heap
    // memory instead of write-combining host buffers. The per-change upload copy then
    // reads cached memory and writes the WC snapshot sequentially, the direction WC
    // is fast in; staging into WC and copying back out of it charged an uncached read
    // per byte on every residency change (warmrise seat 2). The two staging buffers'
    // ~3.5 MB of host-visible allocation goes away with them.
    private final MemorySegment descStaging;
    private MemorySegment rangesStaging;
    private final GpuOrHostBuffer[] frameDescs = new GpuOrHostBuffer[FRAME_SLOTS];
    /** #1494 K20c occlusion probe (facet-k20impl-1219); inert unless the present probe is enabled. */
    private final K20OcclusionProbe k20Occlusion;
    private final GpuOrHostBuffer[] frameRanges = new GpuOrHostBuffer[FRAME_SLOTS];
    /**
     * Per-slot cache for {@link #terrainFetchBuffers(int)} (C-8, q-facet-v040-0526).
     * Every component is a (handle, fixed capacity) pair whose handle is invariant for
     * this frontend's lifetime: frameDescs/textureRectBuffer are final and assigned only
     * in the constructor, the slab spaces are final with fixed capacity and a single
     * buffer created at construction (no growth/reallocation in VulkanSlabSpace or
     * DeviceLocalSlabSpace), and the sizes are compile-time constants. The invalidation
     * points (invalidateSlotSync, clearWorld, setVertexRequirements) mutate buffer
     * contents and sync sequences only, never handles, so a cached record can never go
     * stale while this frontend is alive; teardown deletes the buffers, after which the
     * uncached path would return dead handles too.
     */
    private final org.soutalab.facet.core.shader.TerrainFetchBuffers[] fetchBuffersCache =
            new org.soutalab.facet.core.shader.TerrainFetchBuffers[FRAME_SLOTS];
    /** Last store slotMutationSeq synced into each frame slot's frameDescs/frameRanges (-1 = full sync needed). */
    private final long[] syncedDescSeq = newFrameSlotSyncSeq();

    /**
     * One sync-sequence entry per frame slot, all starting at -1 (full sync needed). The length
     * must follow {@link #FRAME_SLOTS}: a hard-coded 3 crashed frameSlots=4 with an
     * ArrayIndexOutOfBoundsException on slot 3 (issue #1654).
     */
    static long[] newFrameSlotSyncSeq() {
        long[] seq = new long[FRAME_SLOTS];
        java.util.Arrays.fill(seq, -1L);
        return seq;
    }
    /** Last store slotMutationSeq synced into stagedSectionKeys (-1 = full sync needed). */
    private long stagedKeysSeq = -1L;
    /**
     * Last store slotMutationSeq {@link #stageDescriptors()} synced descCount and the
     * index-buffer capacities from (-1 = never). stageDescriptors' whole output is a
     * function of (store identity, slotMutationSeq) - the store bumps the sequence on
     * every change to slotHighWater / the per-layer quad maxima, as the last write of
     * the mutating critical section - so while the sequence stands, the monitor round
     * trip would re-read the values already in force and is skipped. Guarded by this
     * frontend's monitor (every stageDescriptors caller holds it), like the other sync
     * sequences; reset by {@link #invalidateSlotSync()}.
     */
    private long stagedStoreSeq = -1L;
    /** Scratch buffer for draining dirty slot indices from TerrainSectionStore. */
    private final int[] dirtySlotScratch = new int[4096];

    // C-10 supply monitor split (q-facet-v040-0606): while a supplyFrameDescriptors call is
    // being timed, the two synchronized (store) blocks on its path file their entry wait and
    // in-monitor work into these accumulators; the supply wrapper files the split into
    // BackendCallCounters once per call. All zero-cost while the measurement family is off
    // (supplyTiming is false then, and every hook below is one boolean check).
    private boolean supplyTiming;
    private long supplyStoreWaitNanos;
    private long supplyStoreWorkNanos;
    private final int[] dirtySlotVisit = new int[MAX_SECTIONS];
    private int dirtySlotVisitToken;
    private int descCount;
    /**
     * The light grid, one copy per frame slot: the CPU writes a frame's grid while the GPU may
     * still be drawing the frames before it, so a single copy could be rewritten under a frame
     * in flight. A slot's copy is written when the slot's first terrain program is bound, which
     * is after the slot's previous frame has finished, like the slot's other per-frame buffers.
     */
    private final VulkanHostBuffer[] lightBuffers = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] maskBuffers = new VulkanHostBuffer[FRAME_SLOTS];
    /** True once a slot's light and mask buffers hold all zeros (avoids 18 KiB WC memset per empty frame). */
    private final boolean[] lightGridZeroed = new boolean[FRAME_SLOTS];
    /** The prepare a slot's grid was last built for. */
    private final long[] lightGridPrepare = new long[FRAME_SLOTS];
    /** Counts prepares; the lights below are the latest prepare's. */
    private long lightPrepareSeq;
    /** The latest prepare's lights, copied so the caller may reuse its own records. */
    private final List<LightGridBuilder.PointLight> preparedLights = new ArrayList<>();
    private int preparedLightCount;
    private double lightCenterX;
    private double lightCenterY;
    private double lightCenterZ;
    private final GpuOrHostBuffer textureCellBuffer;
    private final GpuOrHostBuffer textureRectBuffer;
    private static final int SORTED_INDEX_MAX_QUADS = 131_072;
    private static final int SORTED_INDEX_MAX_INDICES = SORTED_INDEX_MAX_QUADS * 6;
    private static final long SORTED_INDEX_BYTES = (long) SORTED_INDEX_MAX_INDICES * Short.BYTES;
    private final VulkanHostBuffer[] indirectBuffers = new VulkanHostBuffer[FRAME_SLOTS];
    private final MemorySegment[] indirectSegments = new MemorySegment[FRAME_SLOTS];
    private final long[] indirectSegmentAddresses = new long[FRAME_SLOTS];
    private final int[] indirectCursor = new int[FRAME_SLOTS];
    private final VulkanHostBuffer[] sortedIndexBuffers = new VulkanHostBuffer[FRAME_SLOTS];
    private final MemorySegment[] sortedIndexSegments = new MemorySegment[FRAME_SLOTS];
    private final long[] sortedIndexSegmentAddresses = new long[FRAME_SLOTS];
    private final int[] sortedIndexCursor = new int[FRAME_SLOTS];
    private long indirectFrame = -1L;
    /** The sink's own cursor-reset key: the frame id presented by the stream being consumed.
     *  recordPass's reset keys on the frontend's frameId field; in the shell flow both keys
     *  name the same coordinator counter, so whichever fires first zeroes the cursors and the
     *  other is a no-op. In the executor flow recordPass never runs, so this is the only
     *  reset that fires. */
    private long sinkFrameId = Long.MIN_VALUE;
    private final VulkanHostBuffer[] fogBuffers = new VulkanHostBuffer[KIND_COUNT];
    /**
     * FogBlock tuple gate (VANILLA-CPU-SUPPLY-DESIGN-2026-12-10 section 3, unit 1):
     * the shared tuple last written into every kind's FogBlock, as raw bits
     * (colour x4, shape, start, end, density, mode, atlasCellsU/V = 11 words).
     * alphaCutoff is a pure function of kind, so it is not part of the tuple;
     * it rides along on the writes a tuple change triggers. {@code fogTupleValid}
     * is false until the first write and is cleared wherever the fog buffers are
     * (re)allocated, because a fresh buffer's contents are undefined.
     */
    private final int[] lastFogTuple = new int[11];
    private boolean fogTupleValid;
    /**
     * Scratch for the per-frame tuple build: prepareFrame fills this instead
     * of allocating a fresh {@code int[11]} on every call (the gate runs on
     * every prepared frame, and in steady state the tuple build is the only
     * FogBlock-seat work left). Guarded by this frontend's monitor, like
     * {@link #lastFogTuple}: every prepareFrame caller holds it, and the
     * scratch is consumed (compared / copied) before the call returns.
     */
    private final int[] fogTupleScratch = new int[11];
    /**
     * Scratch for the View-form prepareFrame overloads: the private prepareFrame
     * reads {@code viewProj16[5]} and copies all 16 floats into this frontend's
     * own {@link #viewProj} field before returning, and never retains or mutates
     * the argument, so one reused scratch replaces the per-frame clone the
     * record's defensive accessor used to hand over. Guarded by this frontend's
     * monitor: both View-form overloads are synchronized and consume the scratch
     * inside the call.
     */
    private final float[] viewProjScratch = new float[16];
    private int[] c4PartitionScratch = new int[0];
    // tds staging scratch (e261): indirect records / sorted indices are built
    // in heap arrays and land in the mapped segments with one
    // MemorySegment.copy per run, instead of 5-6 bounds/alignment-checked
    // FFM setAtIndex writes per command/quad. Grow-on-demand, retained.
    private int[] tdsIndirectScratch = new int[0];
    // Reused peak/vertex-sum out-scratch for the fused sink staging pass
    // (compactIndirectStage totals overload): preset from the run's running
    // totals before the call, read back after. Same seat/thread discipline
    // as tdsIndirectScratch above; retained, so no per-frame allocation.
    private final long[] sinkStageTotals = new long[2];
    private short[] tdsSortedScratch = new short[0];
    private int coalescedCmdCount;
    private long coalescedVertexSum;
    private byte[] c4BucketScratch = new byte[0];
    private final long[] uploadedVisMaskEpoch = new long[FRAME_SLOTS];
    private final int[] uploadedVisMaskWords = new int[FRAME_SLOTS];
    private final long[] uploadedShadowVisMaskEpoch = new long[FRAME_SLOTS];
    private final int[] uploadedShadowVisMaskWords = new int[FRAME_SLOTS];
    private final long[] stagedTranslucentEpoch = new long[FRAME_SLOTS];
    private final boolean[] stagedTranslucentGeneral = new boolean[FRAME_SLOTS];
    private final int[] stagedTranslucentEnd = new int[FRAME_SLOTS];
    private final int[] stagedTranslucentCmdCount = new int[FRAME_SLOTS];
    private final long[] stagedTranslucentVertexSum = new long[FRAME_SLOTS];
    private final int[] stagedTranslucentIdxCursor = new int[FRAME_SLOTS];
    private final long[] stagedTranslucentSortedAddr = new long[FRAME_SLOTS];
    private final long[] stagedTranslucentIndirectAddr = new long[FRAME_SLOTS];
    {
        java.util.Arrays.fill(uploadedVisMaskEpoch, -1L);
        java.util.Arrays.fill(uploadedShadowVisMaskEpoch, -1L);
    }

    /** The one C3-LUT buffer, shared by every set: its content is kind- and slot-independent. */
    private final VulkanHostBuffer lightLutBuffer;
    /**
     * C3-LUT content gate, the FogBlock tuple gate's shape: the owner light
     * map array last published into {@link #lightLutBuffer}, kept as a private
     * copy because the supplier's array is the game's live DynamicTexture
     * storage and is mutated in place between frames. {@code lightLutValid}
     * is false until the first publish; the buffer itself is pre-filled
     * full-bright at construction, so a frame recorded before the first
     * publishable array reads the defined full-bright answer the other
     * light map fallback seats give, never undefined memory.
     */
    private final int[] lastLightLutPixels = new int[LIGHTMAP_SIDE * LIGHTMAP_SIDE];
    private boolean lightLutValid;

    private final long setLayout;
    private final long pipelineLayout;
    private final long descriptorPool;
    /** [slot][kind][stream 0=axis, 1=general] */
    private final long[][][] sets = new long[FRAME_SLOTS][KIND_COUNT][2];
    /**
     * R-125 sampling instrument (Parts A-C), armed only by
     * {@code facet.debug.sampledTexelCapture} (see {@link SampledTexelCapture}). When
     * armed, the terrain programs carry the capture fragment variants and every draw
     * binds the capture set family - the production bindings plus the binding-10
     * capture buffer - through the capture pipeline layout; the capture buffer is
     * zero-filled at each frame's first pass so Part A's drain reads one frame's
     * fragments. When off, none of these exist (null / 0) and the production layout,
     * sets and programs are exactly the uninstrumented ones.
     */
    private final boolean sampleCaptureArmed;
    private final VulkanHostBuffer sampleCaptureBuffer;
    /** q-0909 vertex light capture: shares the capture set family, adds binding 11. */
    private final boolean vertexCaptureArmed;
    private final VulkanHostBuffer vertexCaptureBuffer;
    private long vertexCaptureFillFrame = Long.MIN_VALUE;
    /** q-0919 fragment varying capture: shares the capture set family, adds binding 13. */
    private final boolean fragmentCaptureArmed;
    private final VulkanHostBuffer fragmentCaptureBuffer;
    private long fragmentCaptureFillFrame = Long.MIN_VALUE;
    /** #1494 K21 fragment join capture: shares the capture set family, adds binding 14. */
    private final boolean k21CaptureArmed;
    private final VulkanHostBuffer k21CaptureBuffer;
    private long k21CaptureFillFrame = Long.MIN_VALUE;

    private boolean captureFamilyArmed() {
        return sampleCaptureArmed || vertexCaptureArmed || fragmentCaptureArmed || k21CaptureArmed;
    }
    private final long captureSetLayout;
    private final long capturePipelineLayout;
    private final long captureDescriptorPool;
    /** [slot][kind][stream 0=axis, 1=general]; allocated only when the instrument is armed. */
    private final long[][][] captureSets = new long[FRAME_SLOTS][KIND_COUNT][2];
    /** The frame id the capture buffer was last zero-filled for (Part A's per-frame reset). */
    private long sampleCaptureFillFrame = Long.MIN_VALUE;
    /**
     * The block-atlas sampler. Not final: it is recreated whenever the bound atlas's supplied
     * chain depth changes, because a Vulkan sampler's {@code maxLod} is fixed at creation and
     * the reach is a property of the image's content, not of this frontend - see
     * {@link #ensureAtlasSampler(int, float)}.
     */
    private long atlasSampler;
    // Keep the other frequently used mip reach resident across alternating layers.
    private long spareAtlasSampler;
    private int spareAtlasMaxLod;
    private float spareAtlasAnisotropy;
    /**
     * The {@code maxLod} the live {@link #atlasSampler} was created with: the atlas mirror's
     * supplied chain depth (the deepest level the game itself wrote into that image) as of the
     * last pass that bound an atlas.
     */
    private int atlasSamplerMaxLod = ATLAS_SAMPLER_INITIAL_MAX_LOD;
    /**
     * The anisotropy the live {@link #atlasSampler} was created with (BH-32): the atlas
     * mirror's own resolved answer ({@code VulkanGlTexture.effectiveAnisotropy()}), handed
     * in by every pass beside the reach. 1.0 is GL's initial request and disables the
     * filtering, which is the configuration every atlas sampler here was built with while
     * the recorded request went unread.
     */
    private float atlasSamplerAnisotropy = org.soutalab.facet.vulkan.SamplerAnisotropy.DISABLED;
    /** Bounded count of atlas-sampler rebuild reports, in the shape of the terrain pass's own. */
    private static int atlasSamplerReports;
    private final long lightmapSampler;
    private final long[][] boundViews = new long[FRAME_SLOTS * KIND_COUNT][2];
    /**
     * The written image-descriptor tuple per slot (persistent-descriptor
     * probe only): {atlas view, lightmap view, atlas sampler, lightmap
     * sampler, capture family count}, with {@link #imageTupleWritten}
     * marking slots whose sets carry the tuple.
     */
    private final long[][] writtenImageTuples = new long[FRAME_SLOTS * KIND_COUNT][5];
    private final boolean[] imageTupleWritten = new boolean[FRAME_SLOTS * KIND_COUNT];

    /**
     * Whether one slot's persistent image-descriptor table must be
     * (re)written for the given live tuple: always when the slot was never
     * written, otherwise exactly when one component moved - a view swap, a
     * sampler recreation (TP-5), or the capture family count changing.
     */
    static boolean imageDescriptorRewriteNeeded(boolean written, long[] writtenTuple,
                                                long atlasView, long lightmapView,
                                                long atlasSampler, long lightmapSampler,
                                                int families) {
        return !written
                || writtenTuple[0] != atlasView
                || writtenTuple[1] != lightmapView
                || writtenTuple[2] != atlasSampler
                || writtenTuple[3] != lightmapSampler
                || writtenTuple[4] != families;
    }

    private final TerrainStageProgram[] axisPrograms = new TerrainStageProgram[KIND_COUNT];
    private final TerrainStageProgram[] generalPrograms = new TerrainStageProgram[KIND_COUNT];
    private final TerrainStageProgram[] axisNoLightPrograms = new TerrainStageProgram[KIND_COUNT];
    private final TerrainStageProgram[] generalNoLightPrograms = new TerrainStageProgram[KIND_COUNT];
    // Content-keyed by the full SPIR-V word sequence (issue: same 32-bit hash
    // aliasing defect as #6586). Accessed on the frontend's monitor, like the
    // surrounding pipeline/cache state (shaderModule callers are synchronized).
    private final Map<ShaderModuleKey, Long> shaderModules = new HashMap<>();
    // Packed-key (#1822 perf seat 103, second round): pipelineFor probes this
    // table per terrain pass per frame. A colour/depth format pair that fits
    // 20 bits each, with a pass kind under 2^17, packs with the three flags
    // into one long key, so the hit path is one primitive probe with no key
    // object, hashCode or equals. VkFormat values are small and the pass
    // kinds are a handful, but a value outside that domain keeps the exact
    // field-for-field object-key table below as a fallback. -1 is the packed
    // table's absent answer, so a cached 0 (VK_NULL_HANDLE) is a single-probe
    // hit; a cached -1 handle, which no successful create returns, still
    // stays distinguishable through containsKey on that answer.
    private final Long2LongOpenHashMap pipelines = packedPipelineTable();
    private final Object2LongOpenHashMap<PipelineKey> pipelineFallback =
            new Object2LongOpenHashMap<>();

    static Long2LongOpenHashMap packedPipelineTable() {
        Long2LongOpenHashMap table = new Long2LongOpenHashMap();
        table.defaultReturnValue(-1L);
        return table;
    }

    /** Packed pipeline key, or -1 when a field does not fit its bit width. */
    static long pipelinePackedKey(int colorFormat, int depthFormat, int kindOrdinal,
                                  boolean general, boolean reversedDepth, boolean noDynLight) {
        if ((((colorFormat | depthFormat) >>> 20) | (kindOrdinal >>> 17)) != 0) {
            return -1L;
        }
        return ((long) colorFormat << 40) | ((long) depthFormat << 20)
                | ((long) kindOrdinal << 3) | (general ? 4L : 0L)
                | (reversedDepth ? 2L : 0L) | (noDynLight ? 1L : 0L);
    }

    /** The one reusable shell stream handed to the draw stage by {@link #recordPass}. */
    private final ShellStream shellStream = new ShellStream();

    private TerrainSectionStore descStore;

    // Per-frame state, written by prepareFrame and consumed by recordPass / push constants.
    private final float[] viewProj = new float[16];
    private final float[] prevViewProj = new float[16];
    private CameraSection cameraSection;
    private CameraSection prevCameraSection;
    private double currentCamX;
    private double currentCamY;
    private double currentCamZ;
    private double prevCamX;
    private double prevCamY;
    private double prevCamZ;
    private boolean hasPrevView;
    private long packViewProjFrameId = Long.MIN_VALUE;
    private boolean lastViewWasPack;
    private FrustumPlanes frustum;
    private long indirectCommandBuffer;
    private int indirectSlot;
    private ComputeProgram cullProgram;
    private ComputeProgram boxCullProgram;
    private ComputeProgram shadowCullProgram;
    /** Step 6: the region cull (stage 1) and the two-stage section cull (stage 2) programs. */
    private ComputeProgram regionCullProgram;
    private ComputeProgram sectionCullProgram;
    private ComputeProgram hiZProgram;
    private ComputeProgram hiZSpdProgram;
    /**
     * C-2b: the continuation SPD program. One set per (bank, slot, step): a step
     * reduces four pyramid levels out of the single-level view of the step's source
     * level, so the deep tail of the chain costs 1-3 dispatches instead of one
     * barriered dispatch per level.
     */
    private ComputeProgram hiZSpdContinueProgram;
    /** Continuation steps per pyramid (mip 4..7, 8..11, 12..15 at the largest extents). */
    private static final int HIZ_SPD_CONTINUE_STEPS = 3;
    private HiZReductionTiming hiZReductionTiming;
    private final GpuOrHostBuffer[] cullCommands = new GpuOrHostBuffer[FRAME_SLOTS];
    private final GpuOrHostBuffer[] cullCounters = new GpuOrHostBuffer[FRAME_SLOTS];
    /** Everything Culling (R-19 / R-173): shared Hi-Z UBO, section visibility bitset, and Lane 2 box cull buffers. */
    private final VulkanHostBuffer[] cullHiZParams = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] cullVisibleBits = new VulkanHostBuffer[FRAME_SLOTS];
    private final long[] stagedSectionKeys = new long[MAX_SECTIONS];
    private final long[][] cullSectionKeys = new long[FRAME_SLOTS][];
    private final int[] cullSectionCounts = new int[FRAME_SLOTS];
    private final VulkanHostBuffer[] boxCullQueries = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] boxCullBits = new VulkanHostBuffer[FRAME_SLOTS];
    private final long[][] boxCullKeys = new long[FRAME_SLOTS][];
    private final int[] boxCullCounts = new int[FRAME_SLOTS];
    private final HiZImage[] boxCullImages = new HiZImage[FRAME_SLOTS];
    private final OcclusionCullManager occlusionManager = new OcclusionCullManager();
    /** P1-1 / R-369 (§1 S5-A): shadow-view dual-cull indirect buffers, params UBO & descriptor state. */
    private final GpuOrHostBuffer[] shadowCullCommands = new GpuOrHostBuffer[FRAME_SLOTS];
    private final GpuOrHostBuffer[] shadowCullCounters = new GpuOrHostBuffer[FRAME_SLOTS];
    /** S-1/S-2 permanent shadow-pass telemetry: host-visible readback for DEVICE_LOCAL shadowCullCounters. */
    private final VulkanHostBuffer[] shadowCullCounterReadback = new VulkanHostBuffer[FRAME_SLOTS];
    private final boolean[] shadowCullRecorded = new boolean[FRAME_SLOTS];
    /**
     * #1494 sink fix: the frontend frame id at which the slot's shadow cull
     * was last recorded (the per-frame stamp {@link #gpuCullDrawReady} reads;
     * {@code Long.MIN_VALUE} = never). The boolean alone is sticky - it is
     * set at record and only cleared by the counter drain - so without the
     * stamp the drawPass guard cannot tell "recorded for this frame" from
     * "recorded once, some frames ago".
     */
    private final long[] shadowCullRecordedFrame = newFrameSlotFrameStamps();
    private final int[] shadowCullSubmittedSections = new int[FRAME_SLOTS];
    private final VulkanHostBuffer[] shadowCullParams = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] shadowCullFaceCounts = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] shadowCullVisMask = new VulkanHostBuffer[FRAME_SLOTS];
    private final long[] syncedShadowFaceSeq = newFrameSlotSyncSeq();
    /** A-9: the main cull's own face-count upload (the run split needs the counts too). */
    private final VulkanHostBuffer[] cullFaceCounts = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer clusterBoundsBuffer;
    private final VulkanHostBuffer[] cullVisMask = new VulkanHostBuffer[FRAME_SLOTS];
    private final long[] syncedCullFaceSeq = newFrameSlotSyncSeq();
    /** PR-4: the region record table per frame slot, bound by both cull variants. */
    private final VulkanHostBuffer[] cullRegionRecords = new VulkanHostBuffer[FRAME_SLOTS];
    /** Step 6: the two-stage cull's survivor list and indirect dispatch args per frame slot. */
    private final GpuOrHostBuffer[] cullSurvivors = new GpuOrHostBuffer[FRAME_SLOTS];
    private final GpuOrHostBuffer[] cullDispatchArgs = new GpuOrHostBuffer[FRAME_SLOTS];
    /** The pyramid image the two-stage section cull's set was last written against, per slot. */
    private final HiZImage[] twoStageCullImages = new HiZImage[FRAME_SLOTS];
    /** Whether the region cull's (stable) descriptor set was written, per frame slot. */
    private final boolean[] regionCullSetWritten = new boolean[FRAME_SLOTS];
    /** Last store generation synced into each frame slot's region table (-1 = never). */
    private final long[] syncedRegionGen = newFrameSlotSyncSeq();
    /** PR-4 A/B readings: workgroup counts of the most recent cull dispatches, and their sums. */
    private int lastMainCullGroups;
    private int lastShadowCullGroups;
    private long totalMainCullGroups;
    private long totalShadowCullGroups;
    /** Step 6 A/B reading: cumulative two-stage main cull dispatches (its group count is GPU-derived). */
    private long totalTwoStageCullDispatches;
    private final boolean[] shadowCullSetBound = new boolean[FRAME_SLOTS];
    private long shadowIndirectCommandBuffer;
    private int shadowIndirectSlot = -1;
    /**
     * R-125 discriminator (instrument 3): the atlas texture key the latest pass was handed,
     * recorded with every image-descriptor write so the census can tell a generation change
     * the frontend's raw-handle rewrite key let through.
     */
    private long lastAtlasKey;
    /** Whether a cull dispatch has ever been recorded into the frame slot (GPU readback gate). */
    private final boolean[] cullRecorded = new boolean[FRAME_SLOTS];
    /**
     * #1494 sink fix: the frontend frame id at which the slot's main cull
     * was last recorded or certified for reuse ({@code Long.MIN_VALUE} =
     * never). Unlike {@link #cullRecorded} - which stays set once true (the
     * readback gates and the static-reuse check read it that way, and the
     * slot's buffers do keep the completed dispatch) - this stamp is what
     * lets the drawPass guard require a producer record for the frame
     * actually being drawn. See {@link #gpuCullDrawReady}.
     */
    private final long[] cullRecordedFrame = newFrameSlotFrameStamps();

    /** Per-slot frame stamps before any record: no real frame id can equal the sentinel. */
    private static long[] newFrameSlotFrameStamps() {
        long[] stamps = new long[FRAME_SLOTS];
        java.util.Arrays.fill(stamps, Long.MIN_VALUE);
        return stamps;
    }
    /** Whether the slot's latest cull dispatch already fed the #1748 cluster census. */
    private final boolean[] clusterCullDrained = new boolean[FRAME_SLOTS];
    /** Whether the slot's cull-command readback has captured at least once. */
    private final boolean[] cullCaptured = new boolean[FRAME_SLOTS];
    /** The store generation the slot's cull-command readback last captured. */
    private final long[] cullCaptureGeneration = new long[FRAME_SLOTS];
    private final HiZImage[] cullImages = new HiZImage[FRAME_SLOTS];
    private final HiZSlot[] hiZSlots = new HiZSlot[FRAME_SLOTS];
    /**
     * The pack path's own Hi-Z binding bank (F-2): the pack build seeds from
     * depthtex0 while the vanilla build seeds from the frame target's depth,
     * and both record into the same command buffer in one frame. Sharing one
     * per-slot descriptor bank made the second build's
     * vkUpdateDescriptorSets rewrite sets the first build had already bound
     * to that still-recording buffer, invalidating it
     * (VUID-vkEndCommandBuffer-commandBuffer-00059). Each source therefore
     * owns a bank: bank 0 = vanilla (sets [0, FRAME_SLOTS)), bank 1 = pack
     * (sets [FRAME_SLOTS, 2*FRAME_SLOTS)), in both Hi-Z programs.
     */
    private final HiZSlot[] packHiZSlots = new HiZSlot[FRAME_SLOTS];
    private HiZImage dummyDepth;
    private HiZImage pyramid;
    private long hiZSampler;
    private boolean hiZGuarded;
    private boolean hiZValid;
    /** The frame slot whose tables hold {@link TerrainWorld#frameView()}. */
    private int frameViewSlot;
    /** Store generation when the current Hi-Z pyramid was built (-1 = none). */
    private long hiZPyramidStoreGeneration = -1L;
    private int hiZGuardCount;
    private long hiZInlineBuilds;
    private int gridOriginX;
    private int gridOriginY;
    private int gridOriginZ;
    private int lightCount;
    private float atlasCellsU = 64.0f;
    private float atlasCellsV = 64.0f;
    private int textureCellCount;
    /** CPU copy of the last pushed sprite-rectangle table, for the R-125 rect-hash census. */
    private volatile float[] textureRectSnapshot = new float[0];
    private long frameId;
    // Atomic since issue #446: the upload entry points bump these without the
    // frontend monitor (the store's monitor owns the upload itself now).
    private final java.util.concurrent.atomic.AtomicInteger refusedUploads =
            new java.util.concurrent.atomic.AtomicInteger();
    /** Refusals at the resident-section cap, split out of {@link #refusedUploads} (D11-a). */
    private final java.util.concurrent.atomic.AtomicInteger refusedCap =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * Pipeline cache key (#1822 next30). Mutable on purpose: {@code pipelineFor}
     * probes the cache through the single reusable {@link #pipelineLookup}
     * instance and allocates a {@link #copy()} only on a cache miss (an actual
     * pipeline creation), so the steady-state bind path allocates no key at
     * all. Stored copies are never mutated after insertion. Same seat shape as
     * {@code VulkanDirectGlSink}'s PipelineKey.
     */
    // Package-private so the contract test can execute the probe/snapshot
    // shape against a primitive table without a Vulkan device.
    static final class PipelineKey {
        private int colorFormat;
        private int depthFormat;
        private int kindOrdinal;
        private boolean general;
        private boolean reversedDepth;
        private boolean noDynLight;

        PipelineKey(int colorFormat, int depthFormat, int kindOrdinal, boolean general,
                    boolean reversedDepth, boolean noDynLight) {
            set(colorFormat, depthFormat, kindOrdinal, general, reversedDepth, noDynLight);
        }

        void set(int colorFormat, int depthFormat, int kindOrdinal, boolean general,
                 boolean reversedDepth, boolean noDynLight) {
            this.colorFormat = colorFormat;
            this.depthFormat = depthFormat;
            this.kindOrdinal = kindOrdinal;
            this.general = general;
            this.reversedDepth = reversedDepth;
            this.noDynLight = noDynLight;
        }

        PipelineKey copy() {
            return new PipelineKey(colorFormat, depthFormat, kindOrdinal, general,
                    reversedDepth, noDynLight);
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof PipelineKey other)) {
                return false;
            }
            return colorFormat == other.colorFormat
                    && depthFormat == other.depthFormat
                    && kindOrdinal == other.kindOrdinal
                    && general == other.general
                    && reversedDepth == other.reversedDepth
                    && noDynLight == other.noDynLight;
        }

        @Override
        public int hashCode() {
            int h = colorFormat;
            h = 31 * h + depthFormat;
            h = 31 * h + kindOrdinal;
            h = 31 * h + (general ? 1 : 0);
            h = 31 * h + (reversedDepth ? 1 : 0);
            h = 31 * h + (noDynLight ? 1 : 0);
            return h;
        }
    }

    /** Reusable probe key for {@link #pipelineFor}; never stored in the map. */
    private final PipelineKey pipelineLookup = new PipelineKey(0, 0, 0, false, false, false);

    public Lane1TerrainFrontend(VulkanContext context) {
        this.context = context;
        this.k20Occlusion = new K20OcclusionProbe(context);
        // q-facet-v040-1695: the occlusion census line carries the vanilla Hi-Z
        // gate's buildsAllowed/buildsSkipped/state, so a leg can judge how much
        // of the vanilla frame the HIZ_BUILD stage actually ran.
        this.occlusionManager.bindVanillaHiZGate(this.vanillaHiZGate);
        boolean packActive = ShaderPackRuntime.builtInPackActive();
        this.gpuCullExplicit = System.getProperty("facet.lane1.gpuCull");
        this.hiZExplicit = System.getProperty("facet.lane1.hiZ");
        this.resolutionDeviceType = context.deviceType();
        this.resolutionVendorId = context.vendorId();
        this.packActiveAtResolution = packActive;
        this.gpuCull = facet$gpuFeatureDefault(System.getProperty("facet.lane1.gpuCull"),
                context.deviceType(), context.vendorId(), packActive);
        this.hiZ = facet$gpuFeatureDefault(System.getProperty("facet.lane1.hiZ"),
                context.deviceType(), context.vendorId(), packActive);
        this.hiZExplicitlyForced = DebugProps.parse(System.getProperty("facet.lane1.hiZ"), false);
        this.computeQueue = this.gpuCull && supportsCompute(context);
        // q-facet-shadow-0110: one construction-time line carrying every input of
        // canCull(), so a leg log alone proves whether an explicit gpuCull flag
        // actually arrived (the HD BSL leg of q-facet-shadow-0103 ran the whole
        // frame on the CPU path with gpuCullShadowDraws=0 while the flag's JVM
        // delivery was only ever verified on the Complementary run's cmdline).
        System.out.println("[Facet] FACET_GPU_CULL_STATE gpuCull=" + this.gpuCull
                + " gpuCullExplicit=" + (this.gpuCullExplicit != null)
                + " hiZ=" + this.hiZ
                + " computeQueue=" + this.computeQueue
                + " deviceType=" + this.resolutionDeviceType
                + " vendorId=" + this.resolutionVendorId
                + " drawIndirectCount=" + context.drawIndirectCountEnabled()
                + " multiDrawIndirect=" + context.multiDrawIndirectEnabled()
                + " drawIndirectFirstInstance=" + context.drawIndirectFirstInstanceEnabled()
                + " maxDrawIndirectCount=" + Integer.toUnsignedLong(context.maxDrawIndirectCount())
                + " canCull=" + canCull());
        // VulkanSlabSpace wraps VulkanHostBuffer, which prefers HOST_CACHED system RAM rather
        // than DEVICE_LOCAL VRAM. On any discrete GPU (both DGPU_STAGED and DGPU_REBAR), use
        // DeviceLocalSlabSpace so terrain vertex/quad/aux pulls hit local VRAM instead of PCIe.
        boolean stagedDeviceLocal = context.memoryProfile()
                != org.soutalab.facet.vulkan.hal.VulkanMemoryProfile.UMA_ZERO_COPY;
        // D-5 (q-facet-v040-0157): axis/general ranges are always 4-byte aligned (16 B axis
        // quads, 84 B general quads) and are written, optionally read back within the same
        // upload, flushed and never read again, so they use transient per-segment staging
        // instead of a persistent full-capacity CPU shadow mirror. The aux space joins
        // them since q-facet-v040-0189: TerrainSectionStore now allocates every aux
        // column 4-byte aligned with 4-byte-multiple sizes (the mc_Entity column was the
        // last 2-byte holdout), so no aux range needs flushRange's neighbour-byte
        // expansion either and the aux mirror is gone too.
        this.axisSpace = stagedDeviceLocal
                ? new DeviceLocalSlabSpace(context, AXIS_SLAB_BYTES, true)
                : new VulkanSlabSpace(context, AXIS_SLAB_BYTES);
        this.generalSpace = stagedDeviceLocal
                ? new DeviceLocalSlabSpace(context, GENERAL_SLAB_BYTES, true)
                : new VulkanSlabSpace(context, GENERAL_SLAB_BYTES);
        this.auxSpace = stagedDeviceLocal
                ? new DeviceLocalSlabSpace(context, AUX_SLAB_BYTES, true)
                : new VulkanSlabSpace(context, AUX_SLAB_BYTES);
        this.axisIndices = new Lane1QuadIndices(context, false);
        this.generalIndices = new Lane1QuadIndices(context, true);
        this.clusterBoundsBuffer = new VulkanHostBuffer(context, CLUSTER_BOUNDS_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        this.clusterBoundsBuffer.mappedSegment(CLUSTER_BOUNDS_BYTES).fill((byte) 0);
        this.store = new TerrainSectionStore(axisSpace, generalSpace, auxSpace);
        attachClusterBoundsSink(this.store);
        this.world = new TerrainWorld(store);
        this.descStaging = MemorySegment.ofBuffer(
                java.nio.ByteBuffer.allocateDirect((int) DESC_BYTES));
        this.rangesStaging = canCull() ? MemorySegment.ofBuffer(
                java.nio.ByteBuffer.allocateDirect((int) RANGES_BYTES)) : null;
        boolean deviceLocalTables = shouldUseDeviceLocalBuffer(context.memoryProfile(), false);
        this.cullStagingDeviceLocal = deviceLocalTables;
        this.textureCellBuffer = new GpuOrHostBuffer(context, TEXTURE_CELL_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, deviceLocalTables);
        this.textureRectBuffer = new GpuOrHostBuffer(context, TEXTURE_RECT_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, deviceLocalTables);
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            frameDescs[slot] = new GpuOrHostBuffer(context, DESC_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, deviceLocalTables);
            if (rangesStaging != null) {
                frameRanges[slot] = new GpuOrHostBuffer(context, RANGES_BYTES,
                        VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, deviceLocalTables);
            }
            this.indirectBuffers[slot] = new VulkanHostBuffer(context, INDIRECT_BYTES,
                    VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
            this.sortedIndexBuffers[slot] = new VulkanHostBuffer(context, SORTED_INDEX_BYTES,
                    VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
        }
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            this.lightBuffers[slot] = new VulkanHostBuffer(context, LightGridBuilder.UBO_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            this.maskBuffers[slot] = new VulkanHostBuffer(context, LightGridBuilder.CLUSTER_MASK_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            this.lightGridPrepare[slot] = -1L;
        }
        for (int kind = 0; kind < KIND_COUNT; kind++) {
            this.fogBuffers[kind] = new VulkanHostBuffer(context, FOG_BYTES,
                    VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
        // Freshly allocated fog buffers hold undefined contents: the tuple gate
        // must not skip the first write into them.
        this.fogTupleValid = false;
        this.lightLutBuffer = new VulkanHostBuffer(context, LIGHT_LUT_BYTES,
                VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        // Pre-fill full-bright (see the field note): until the first owner
        // array is published, the LUT must answer a defined colour.
        MemorySegment lutFill = mapped(lightLutBuffer, LIGHT_LUT_BYTES);
        for (int i = 0; i < LIGHTMAP_SIDE * LIGHTMAP_SIDE; i++) {
            long base = (long) i * 16L;
            lutFill.set(ValueLayout.JAVA_FLOAT, base, 1.0f);
            lutFill.set(ValueLayout.JAVA_FLOAT, base + 4L, 1.0f);
            lutFill.set(ValueLayout.JAVA_FLOAT, base + 8L, 1.0f);
            lutFill.set(ValueLayout.JAVA_FLOAT, base + 12L, 1.0f);
        }
        this.lightLutValid = false;
        this.setLayout = createSetLayout(false);
        this.pipelineLayout = createPipelineLayout(setLayout);
        this.descriptorPool = createDescriptorPool(false, false, false);
        allocateSets(sets, setLayout, descriptorPool);
        // R-125 sampling instrument: the parallel capture machinery exists only when
        // armed; the production path above is built identically either way.
        this.sampleCaptureArmed = SampledTexelCapture.armed();
        this.vertexCaptureArmed = VertexLightCapture.armed();
        this.fragmentCaptureArmed = FragmentLightCapture.armed();
        this.k21CaptureArmed = org.soutalab.facet.vulkan.Discrim1494PresentProbe.enabled();
        if (k21CaptureArmed) {
            // #1494 K22 (PREREG-K22): register this frontend's capture drain
            // on the probe so every present-path audit snapshot drains the
            // K21 buffer before its text is computed. dumpK21Capture is a
            // no-op until the buffer exists, so registering here (before the
            // buffer is created below) is safe.
            org.soutalab.facet.vulkan.Discrim1494PresentProbe.registerK21DrainHook(
                    this::dumpK21Capture);
        }
        if (captureFamilyArmed()) {
            this.sampleCaptureBuffer = sampleCaptureArmed
                    ? new VulkanHostBuffer(context, SampledTexelCapture.BUFFER_BYTES,
                            VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    : null;
            this.vertexCaptureBuffer = vertexCaptureArmed
                    ? new VulkanHostBuffer(context, VertexLightCapture.BUFFER_BYTES,
                            VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    : null;
            this.fragmentCaptureBuffer = fragmentCaptureArmed
                    ? new VulkanHostBuffer(context, FragmentLightCapture.BUFFER_BYTES,
                            VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    : null;
            this.k21CaptureBuffer = k21CaptureArmed
                    ? new VulkanHostBuffer(context, K21FragmentCapture.BUFFER_BYTES,
                            VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    : null;
            this.captureSetLayout = createSetLayout(sampleCaptureArmed, vertexCaptureArmed, fragmentCaptureArmed, k21CaptureArmed);
            this.capturePipelineLayout = createPipelineLayout(captureSetLayout);
            this.captureDescriptorPool = createDescriptorPool(sampleCaptureArmed, vertexCaptureArmed, fragmentCaptureArmed, k21CaptureArmed);
            allocateSets(captureSets, captureSetLayout, captureDescriptorPool);
            writeBufferDescriptors(captureSets, sampleCaptureArmed, vertexCaptureArmed, fragmentCaptureArmed, k21CaptureArmed);
        } else {
            this.sampleCaptureBuffer = null;
            this.vertexCaptureBuffer = null;
            this.fragmentCaptureBuffer = null;
            this.k21CaptureBuffer = null;
            this.captureSetLayout = 0L;
            this.capturePipelineLayout = 0L;
            this.captureDescriptorPool = 0L;
        }
        this.atlasSampler = createAtlasSampler(ATLAS_SAMPLER_INITIAL_MAX_LOD);
        this.lightmapSampler = createSampler(VK10.VK_FILTER_LINEAR, false);
        org.soutalab.facet.vulkan.DrawSampleAudit.noteSamplerParams(
                "lightmapSampler=" + Long.toHexString(lightmapSampler)
                        + " filter=LINEAR mipmapMode=NEAREST maxLod=0.0 addr=CLAMP_TO_EDGE aniso=false");
        buildPrograms();
        rebuildDrawStage();
        writeBufferDescriptors(sets, false, false, false);
        // Final-form Step 5: the staging pool exists only for device-local slabs
        // (on UMA the legacy path already writes the final memory) and only with
        // the probe on; a creation failure degrades to the legacy path, never to
        // a broken frontend.
        StagingChunkPool pool = null;
        if (stagedDeviceLocal
                && true) {
            try {
                pool = StagingChunkPool.create(context);
            } catch (RuntimeException | LinkageError failure) {
                System.err.println("[facet] zero-copy staging pool unavailable, legacy uploads stay: "
                        + failure);
                pool = null;
            }
        }
        this.stagingPool = pool;
    }

    private void rebuildDrawStage() {
        TerrainCullStage cullStage = new TerrainCullStage(world);
        this.drawStage = new TerrainDrawStage(world, cullStage, this::sinkDraw);
        this.drawStage.setIndirectDrawSink(this);
        this.drawStage.setFetchBuffersProvider(this::terrainFetchBuffers);
        this.drawStage.setDescriptorSupply(this::supplyFrameDescriptors);
        this.drawStage.setMainCullDispatcher(this::recordMainCullDispatchFromWorld);
        this.drawStage.setShadowCullDispatcher(this::recordShadowCullDispatchFromWorld);
        this.drawStage.setDualCullDispatcher(this::recordDualCullDispatchFromWorld);
        this.drawStage.setMainViewProjConsumer(this::preparePackMainViewProj);
        this.drawStage.setPackHiZBuilder(this::recordPackHiZBuild);
        this.drawStage.setFaceBucketCulling(true);
    }

    /**
     * The fetch buffers a pack terrain program's vertex pull reads (Method A, diagnosis
     * T0-2), for one seat frame slot: this slot's descriptor snapshot plus the resident
     * slabs and the texture-rectangle table, with the same ranges this class's own
     * descriptor writes use. The slabs are slot-independent; the descriptor snapshot is
     * the per-slot copy {@link #uploadFrameDescriptors} maintains.
     */
    public org.soutalab.facet.core.shader.TerrainFetchBuffers terrainFetchBuffers(int seatSlot) {
        int slot = Math.floorMod(seatSlot, FRAME_SLOTS);
        org.soutalab.facet.core.shader.TerrainFetchBuffers cached = fetchBuffersCache[slot];
        if (cached != null) {
            return cached;
        }
        org.soutalab.facet.core.shader.TerrainFetchBuffers built =
                new org.soutalab.facet.core.shader.TerrainFetchBuffers(
                new org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange(
                        frameDescs[slot].buffer(), DESC_BYTES),
                new org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange(
                        axisSpace.bufferHandle(), AXIS_SLAB_BYTES),
                new org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange(
                        generalSpace.bufferHandle(), GENERAL_SLAB_BYTES),
                new org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange(
                        auxSpace.bufferHandle(), AUX_SLAB_BYTES),
                new org.soutalab.facet.core.shader.TerrainFetchBuffers.BufferRange(
                        textureRectBuffer.buffer(), TEXTURE_RECT_BYTES));
        fetchBuffersCache[slot] = built;
        return built;
    }

    // ------------------------------------------------------------------
    // World / section lifecycle (backend entry points)
    // ------------------------------------------------------------------

    /**
     * Applies the active pack's terrain vertex requirements to the resident
     * store (the backend seat's frontend end): the store materializes or
     * releases only the auxiliary columns whose requirement flipped, from the
     * sections' retained values where it can.
     */
    public synchronized void setVertexRequirements(
            org.soutalab.facet.core.shader.TerrainVertexRequirements requirements, long timeline) {
        this.appliedRequirements = requirements != null
                ? requirements : org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE;
        this.store.setRequirements(this.appliedRequirements, timeline);
        // TerrainSectionStore.setRequirements rewrites resident SectionDesc entries in place
        // (and queues auxSpace.flushRange on DeviceLocalSlabSpace); reset per-slot sync seqs
        // so each frame slot performs one full sync on next use.
        this.descStore = null;
        invalidateSlotSync();
    }

    private void invalidateSlotSync() {
        this.descStore = null;
        this.stagedKeysSeq = -1L;
        this.stagedStoreSeq = -1L;
        java.util.Arrays.fill(this.syncedDescSeq, -1L);
        java.util.Arrays.fill(this.syncedCullFaceSeq, -1L);
        java.util.Arrays.fill(this.syncedShadowFaceSeq, -1L);
        java.util.Arrays.fill(this.syncedRegionGen, -1L);
    }

    /**
     * Drops every resident section and rebuilds the store over the same slab spaces.
     *
     * <p>Issue #446: the replacement store is built and given its vertex
     * requirements while still unpublished, outside the frontend monitor, so
     * this path never nests the frontend monitor around a store monitor that
     * the lock-free upload path can contend - and no upload can observe the
     * fresh store before its requirements are applied. Only the swap and the
     * frontend-state reset take the frontend monitor. If a pack switch moved
     * {@code appliedRequirements} while the replacement was being built, the
     * newer requirements are applied to the still-unpublished store inside
     * the swap (unpublished, so its monitor is uncontended and no lock order
     * can invert) before it becomes visible.
     */
    private void attachClusterBoundsSink(TerrainSectionStore targetStore) {
        if (!CLUSTER_CULL_ENABLED) {
            return;
        }
        MemorySegment dest = clusterBoundsBuffer.mappedSegment(CLUSTER_BOUNDS_BYTES);
        targetStore.setClusterBoundsSink(new TerrainSectionStore.ClusterBoundsSink() {
            @Override
            public void publish(long axisOffsetBytes, MemorySegment axisSegment, int axisQuadCount) {
                int baseCluster = (int) (axisOffsetBytes / ClusterBoundsPacker.CLUSTER_ALIGNMENT_BYTES);
                ClusterBoundsPacker.packSection(axisSegment, axisQuadCount, dest, baseCluster, CLUSTER_BOUNDS_COUNT);
            }

            @Override
            public void publishPrecomputed(long axisOffsetBytes, int[] packedBounds, int packedCount) {
                if (packedBounds == null || packedCount <= 0) {
                    return;
                }
                int baseCluster = (int) (axisOffsetBytes / ClusterBoundsPacker.CLUSTER_ALIGNMENT_BYTES);
                if (baseCluster < 0 || baseCluster >= CLUSTER_BOUNDS_COUNT) {
                    return;
                }
                int count = Math.min(Math.min(packedCount, packedBounds.length),
                        CLUSTER_BOUNDS_COUNT - baseCluster);
                MemorySegment.copy(packedBounds, 0, dest, java.lang.foreign.ValueLayout.JAVA_INT_UNALIGNED,
                        (long) baseCluster * Integer.BYTES, count);
            }

            @Override
            public void publishPrecomputedSegment(long axisOffsetBytes, MemorySegment packedBounds,
                                                  int packedCount) {
                if (packedBounds == null || packedCount <= 0) {
                    return;
                }
                int baseCluster = (int) (axisOffsetBytes / ClusterBoundsPacker.CLUSTER_ALIGNMENT_BYTES);
                if (baseCluster < 0 || baseCluster >= CLUSTER_BOUNDS_COUNT) {
                    return;
                }
                int count = Math.min(packedCount, CLUSTER_BOUNDS_COUNT - baseCluster);
                MemorySegment.copy(packedBounds, 0L, dest, (long) baseCluster * Integer.BYTES,
                        (long) count * Integer.BYTES);
            }
        });
    }

    public void clearWorld() {
        org.soutalab.facet.core.shader.TerrainVertexRequirements snapshot = appliedRequirements;
        TerrainSectionStore replacement = new TerrainSectionStore(axisSpace, generalSpace, auxSpace);
        attachClusterBoundsSink(replacement);
        if (snapshot != org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE) {
            replacement.setRequirements(snapshot, 0L);
        }
        synchronized (this) {
            if (appliedRequirements != snapshot) {
                replacement.setRequirements(appliedRequirements, 0L);
            }
            this.clusterBoundsBuffer.mappedSegment(CLUSTER_BOUNDS_BYTES).fill((byte) 0);
            this.store = replacement;
            invalidateSlotSync();
            this.descCount = 0;
            this.world = new TerrainWorld(store);
            rebuildDrawStage();
            cameraSection = null;
            prevCameraSection = null;
            hasPrevView = false;
            frustum = null;
            hiZValid = false;
            hiZPyramidStoreGeneration = -1L;
            vanillaHiZGate.reset();
            staticCullGate.reset();
            occlusionManager.clearWorld();
            java.util.Arrays.fill(cullSectionCounts, 0);
            java.util.Arrays.fill(cullSlotVanillaHiZ, false);
            java.util.Arrays.fill(boxCullCounts, 0);
            if (pyramid != null) {
                pyramid.built = false;
            }
        }
    }

    // Issue #446: the upload path no longer nests this frontend's monitor around
    // the store's. The cap check and the upload are one atomic store operation
    // (TerrainSectionStore.uploadCapped / uploadRawCapped) under the store's
    // single monitor - the same monitor stageDescriptors() already takes
    // explicitly - and the refusal counters are atomic, so these entry points
    // need no frontend lock at all. The store is also reached directly through
    // TerrainWorld.store() by the draw stage, so its monitor is the one lock
    // ownership can converge on; semantics (cap rule, cannot-fit refusal, retry
    // contract) are unchanged.
    /**
     * @return true when the store accepted the upload; false on a cap or
     *         cannot-fit refusal (the previous residency, if any, is left
     *         untouched, so the caller can re-queue the section for a retry
     *         once space frees - presence in the store alone cannot tell a
     *         refused re-upload of a resident section from an accepted one).
     */
    public boolean uploadSection(int x, int y, int z, SectionGeometry geometry, long timeline) {
        int outcome = store.uploadCapped(x, y, z, geometry, timeline, MAX_SECTIONS);
        if (outcome == TerrainSectionStore.UPLOAD_REFUSED_CAP) {
            refusedUploads.incrementAndGet();
            refusedCap.incrementAndGet();
        } else if (outcome == TerrainSectionStore.UPLOAD_REFUSED_FIT) {
            // The store's contract is to refuse when no region can fit the geometry; the
            // frontend's contract is a refusal the driver can retry once space frees.
            refusedUploads.incrementAndGet();
        }
        return outcome == TerrainSectionStore.UPLOAD_OK;
    }

    /** The raw-array counterpart of {@link #uploadSection} (S2-b-perf CPU-4). */
    public boolean uploadSectionRaw(int x, int y, int z, SectionGeometryRaw raw, long timeline) {
        int outcome = store.uploadRawCapped(x, y, z, raw, timeline, MAX_SECTIONS);
        if (outcome == TerrainSectionStore.UPLOAD_REFUSED_CAP) {
            refusedUploads.incrementAndGet();
            refusedCap.incrementAndGet();
        } else if (outcome == TerrainSectionStore.UPLOAD_REFUSED_FIT) {
            refusedUploads.incrementAndGet();
        }
        return outcome == TerrainSectionStore.UPLOAD_OK;
    }

    /** One staged chunk's retirement, stamped by the flush that carries its copies. */
    private static final class ChunkRetirement implements VulkanContext.StagedRetirement {
        private final StagingChunkPool pool;
        private final StagingChunk chunk;

        ChunkRetirement(StagingChunkPool pool, StagingChunk chunk) {
            this.pool = pool;
            this.chunk = chunk;
        }

        @Override
        public void retireAt(long submitSequence) {
            this.pool.retire(this.chunk, submitSequence);
        }
    }

    /**
     * The staged counterpart of {@link #uploadSectionRaw} (final-form Step 5): the
     * payload already sits in a worker-filled {@link StagingChunk}; the store
     * records its runs as buffer-to-buffer copies into the fresh slab ranges.
     * The chunk's disposition is settled here in every outcome (contract UO-2):
     * uploaded sections retire it under the submit sequence of the submission
     * that actually carries its copies - it returns to the pool only once that
     * submit has completed - and refused sections hand it straight back, because
     * a refusal recorded no copy that reads it.
     */
    public boolean uploadSectionStaged(int x, int y, int z, StagedSectionUpload staged, long timeline) {
        if (stagingPool == null || stagingPool.isClosed()
                || staged.chunk().pool() != stagingPool) {
            staged.discard();
            return false;
        }
        // The retirement stamp (contract UO-2) is no longer named here. The
        // drain-time sequence only names the newest submission so far, and which
        // submission carries this frame's copies is decided later, by the flush
        // that binds them: an early flush (ring pressure) can spend the next
        // sequence on another batch and leave these copies to the frame's own
        // submission one sequence later, so a stamp fixed at record time could
        // free the chunk one submit before the GPU has read it - and the next
        // owner's writes are CPU host writes, which no queue order covers.
        // Instead the chunk's retirement is registered with the context BEFORE
        // the store records any copy (recording itself never flushes, so the
        // registration cannot miss its batch), and the flush stamps it with the
        // carrying submission's sequence (see VulkanContext.StagedRetirement).
        // (The store's own range releases can keep the bare timeline: their
        // reuse writes are GPU copies, ordered by the queue itself.)
        ChunkRetirement retirement = new ChunkRetirement(stagingPool, staged.chunk());
        int outcome;
        try {
            outcome = store.uploadStagedCapped(x, y, z, staged, timeline, MAX_SECTIONS);
        } catch (RuntimeException failure) {
            // The store refused by contract (IllegalStateException) or failed
            // midway; copies may already be recorded against the chunk, so the
            // conservative disposition stands: register retirement after any
            // recorded copies so a concurrent flush can never stamp it early.
            context.facet$registerStagedRetirement(retirement);
            staged.markConsumed();
            throw failure;
        }
        staged.markConsumed();
        if (outcome == TerrainSectionStore.UPLOAD_OK) {
            context.facet$registerStagedRetirement(retirement);
        } else {
            // A refusal recorded no copy that reads the chunk: hand it straight back.
            stagingPool.releaseUnused(staged.chunk());
            if (outcome == TerrainSectionStore.UPLOAD_REFUSED_CAP) {
                refusedUploads.incrementAndGet();
                refusedCap.incrementAndGet();
            } else if (outcome == TerrainSectionStore.UPLOAD_REFUSED_FIT) {
                refusedUploads.incrementAndGet();
            }
        }
        return outcome == TerrainSectionStore.UPLOAD_OK;
    }

    /** The staging pool workers stage into through the backend seat; null when the path is off. */
    public StagingChunkPool stagingPool() {
        return stagingPool;
    }

    /**
     * Issue #446: the store removal runs under the store's monitor alone,
     * outside the frontend monitor, so this path no longer nests the two.
     * Only the occlusion streak - which has no lock of its own and is
     * otherwise touched under the frontend monitor - is removed inside it.
     * A frame between the two steps can still see the streak of a section
     * that is no longer resident; residency in the store descriptors is the
     * truth for drawing, so the stale streak draws nothing, and if a
     * re-upload of the same section races the streak removal the streak is
     * merely reset, which is the conservative (visible) side.
     */
    public void removeSection(int x, int y, int z, long timeline) {
        TerrainSectionStore current = store;
        current.remove(x, y, z, timeline);
        synchronized (this) {
            occlusionManager.removeSection(x, y, z);
        }
    }

    public boolean hasSection(int x, int y, int z) {
        return store.contains(x, y, z);
    }

    /**
     * Whether the section was selected by the last main-view visibility query, i.e.
     * Lane 1 actually presents it — as opposed to {@link #hasSection}, which only
     * proves residency. The two diverge hard when the BFS selects almost nothing
     * (leg1080/1099 scene: 422 resident sections, 14 main-visible), and consumers
     * that suppress other geometry on residency alone punch holes there
     * (q-facet-v040-1105, item 3). Before the first main query (or with the graph
     * disabled, where every resident section is drawn) residency is the claim, so
     * startup keeps the legacy behaviour until the first query lands; the per-frame
     * mask refresh then corrects within one frame. A slot recycled since the last
     * query can likewise misreport for one frame.
     */
    public boolean isSectionMainVisible(int x, int y, int z) {
        int slot = store.slotOf(x, y, z);
        if (slot < 0) {
            return false;
        }
        if (drawStage == null || !SectionVisibilityGraph.isEnabled()) {
            return true;
        }
        SectionVisibilityGraph graph = drawStage.visibilityGraph();
        if (!graph.mainResultSlotIndexed()) {
            return true;
        }
        return graph.isMainVisible(slot);
    }

    public int sectionCount() {
        return store.sectionCount();
    }

    /** Sections the visibility graph selected for the last main query; -1 before the draw stage exists. */
    public int mainVisibleCount() {
        return drawStage == null ? -1 : drawStage.visibilityGraph().lastMainVisibleCount();
    }

    public void collectCompleted(long completedSubmitWatermark) {
        // A range is stamped with the newest submission, but a frame still being recorded can name it too and is
        // submitted after that. Its successor's upload must not land first, so wait for one submission more.
        store.collectCompleted(completedSubmitWatermark - 1L);
        if (stagingPool != null) {
            // UO-2: retired staging chunks return only at or below the completed
            // submit watermark - the same watermark the store's ranges retire by.
            stagingPool.collectCompleted(completedSubmitWatermark);
        }
    }

    /**
     * Replaces the texture-cell table the general stream's shaders read (binding 3): one
     * {@code (cellU, cellV)} pair per texture index, unpacked from the driver's
     * {@link org.soutalab.facet.core.geometry.PackedAxisQuad#packCell} packing. Indices past the table resolve to cell 0 in the shader.
     */
    /**
     * The usage step to log for {@code inUse} indexed sprites after {@code reported}: each power
     * of two from 1024 up, and past {@link #MAX_TEXTURE_CELLS} once more as an overflow, so a
     * session logs a handful of lines however often the table grows.
     */
    static int textureTableStep(int reported, int inUse) {
        if (inUse > MAX_TEXTURE_CELLS) {
            return MAX_TEXTURE_CELLS + 1;
        }
        int step = inUse < 1024 ? 0 : Integer.highestOneBit(inUse);
        return Math.max(step, reported);
    }

    public synchronized void setTextureCellTable(int[] packedCells) {
        int count = Math.min(packedCells.length, MAX_TEXTURE_CELLS);
        int step = textureTableStep(textureTableReportedStep, packedCells.length);
        if (step != textureTableReportedStep) {
            textureTableReportedStep = step;
            if (packedCells.length > MAX_TEXTURE_CELLS) {
                System.err.println("[Facet] texture table holds " + MAX_TEXTURE_CELLS + " sprites but "
                        + packedCells.length + " are in use: faces past it draw the atlas's first sprite.");
            } else {
                System.out.println("[Facet] texture table: " + packedCells.length + " of " + MAX_TEXTURE_CELLS
                        + " sprites in use.");
            }
        }
        if (textureCellBuffer.isHostMapped()) {
            MemorySegment segment = MemorySegment.ofAddress(textureCellBuffer.mappedAddress())
                    .reinterpret(TEXTURE_CELL_BYTES);
            for (int i = 0; i < count; i++) {
                segment.set(ValueLayout.JAVA_INT, (long) i * 8L, org.soutalab.facet.core.geometry.PackedAxisQuad.cellU(packedCells[i]));
                segment.set(ValueLayout.JAVA_INT, (long) i * 8L + 4L, org.soutalab.facet.core.geometry.PackedAxisQuad.cellV(packedCells[i]));
            }
        } else if (count > 0) {
            long bytes = (long) count * 8L;
            long scratch = MemoryUtil.nmemAlloc(bytes);
            if (scratch == 0L) {
                throw new OutOfMemoryError("Could not allocate " + bytes + " bytes for textureCellBuffer upload");
            }
            try {
                MemorySegment segment = MemorySegment.ofAddress(scratch).reinterpret(bytes);
                for (int i = 0; i < count; i++) {
                    segment.set(ValueLayout.JAVA_INT, (long) i * 8L, org.soutalab.facet.core.geometry.PackedAxisQuad.cellU(packedCells[i]));
                    segment.set(ValueLayout.JAVA_INT, (long) i * 8L + 4L, org.soutalab.facet.core.geometry.PackedAxisQuad.cellV(packedCells[i]));
                }
                textureCellBuffer.write(0L, scratch, bytes);
            } finally {
                MemoryUtil.nmemFree(scratch);
            }
        }
        this.textureCellCount = count;
    }

    /**
     * Replaces the sprite-rectangle table the general stream's vertex shader reads
     * (binding 9): one {@code (uvMin.xy, uvSize.zw)} vec4 per texture index, in the same
     * index space and count as the cell table. The general stream restores atlas UVs from
     * these real rectangles (UV ruling 5.4-2), never from a fixed cell size.
     */
    public synchronized void setTextureRectTable(float[] rects) {
        int count = Math.min(rects.length / 4, MAX_TEXTURE_CELLS);
        // The R-125 rect-hash census reads the same table back on the CPU (pattern naming
        // needs sprite rectangles long after the push), so the pushed snapshot is retained
        // alongside the GPU copy. Replaced wholesale per push, like the buffer itself.
        this.textureRectSnapshot = java.util.Arrays.copyOf(rects, count * 4);
        if (textureRectBuffer.isHostMapped()) {
            MemorySegment segment = MemorySegment.ofAddress(textureRectBuffer.mappedAddress())
                    .reinterpret(TEXTURE_RECT_BYTES);
            for (int i = 0; i < count * 4; i++) {
                segment.set(ValueLayout.JAVA_FLOAT, (long) i * 4L, rects[i]);
            }
        } else if (count > 0) {
            long bytes = (long) count * 4L * Float.BYTES;
            long scratch = MemoryUtil.nmemAlloc(bytes);
            if (scratch == 0L) {
                throw new OutOfMemoryError("Could not allocate " + bytes + " bytes for textureRectBuffer upload");
            }
            try {
                MemorySegment segment = MemorySegment.ofAddress(scratch).reinterpret(bytes);
                for (int i = 0; i < count * 4; i++) {
                    segment.set(ValueLayout.JAVA_FLOAT, (long) i * 4L, rects[i]);
                }
                textureRectBuffer.write(0L, scratch, bytes);
            } finally {
                MemoryUtil.nmemFree(scratch);
            }
        }
    }

    /** The last pushed sprite-rectangle table's CPU snapshot (four floats per index). */
    public float[] textureRectTableSnapshot() {
        return textureRectSnapshot;
    }

    /**
     * R-125 discriminator instrument 1's trigger: re-reads every watched section's slab
     * through the range its current descriptor points at, into the census' presented
     * reading. Called from the census' print seat (the verification summary), which is
     * what makes the re-read a presentation-time observation rather than another
     * upload-time one.
     */
    public void refreshPresentedSlabReadings() {
        TerrainSectionStore current = store;
        if (current == null) {
            return;
        }
        for (int[] coords : org.soutalab.facet.vulkan.SectionQuadCensus.watchedSections()) {
            current.capturePresentedSlab(coords[0], coords[1], coords[2]);
        }
        if (sampleCaptureArmed) {
            // R-125 sampling instrument Part C: the general stream's presented re-read
            // (cells resolved through the live sprite-rectangle table, the same table
            // the general vertex stage reads) plus the store's refusal counters and
            // generation, attached to the census summary beside the axis readings.
            float[] rects = textureRectTableSnapshot();
            for (int[] coords : org.soutalab.facet.vulkan.SectionQuadCensus.watchedSections()) {
                current.capturePresentedGeneralSlab(coords[0], coords[1], coords[2],
                        rects, atlasCellsU, atlasCellsV);
            }
            org.soutalab.facet.vulkan.SectionQuadCensus.noteStoreReadings(
                    current.refusedAxis(), current.refusedGeneral(), current.refusedAux(),
                    current.generation());
            // R-125 sampling instrument Part A: the capture buffer's drain, at the
            // same presentation-time seat as the slab re-reads above.
            dumpSampledTexelCapture();
        }
        // q-0909: the vertex drain rides the same seat but is gated on its own
        // instrument only - it must NOT inherit the fragment capture's gate
        // (the first q-0909 leg armed vertexLightCapture alone and read zero
        // lines because the call sat inside the sampleCaptureArmed block).
        dumpVertexLightCapture();
        dumpFragmentLightCapture();
        dumpK21Capture();
    }

    private void dumpK21Capture() {
        if (k21CaptureBuffer == null) {
            return;
        }
        MemorySegment segment = MemorySegment.ofAddress(k21CaptureBuffer.mappedAddress())
                .reinterpret(K21FragmentCapture.BUFFER_BYTES);
        IntBuffer entries = segment.asByteBuffer()
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK21Capture(
                K21FragmentCapture.aggregate(entries));
    }

    private void dumpFragmentLightCapture() {
        if (fragmentCaptureBuffer == null) {
            return;
        }
        MemorySegment segment = MemorySegment.ofAddress(fragmentCaptureBuffer.mappedAddress())
                .reinterpret(FragmentLightCapture.BUFFER_BYTES);
        IntBuffer entries = segment.asByteBuffer()
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        for (String line : FragmentLightCapture.aggregate(entries)) {
            System.out.println("[Facet] " + line);
        }
    }

    private void dumpVertexLightCapture() {
        if (vertexCaptureBuffer == null) {
            return;
        }
        MemorySegment segment = MemorySegment.ofAddress(vertexCaptureBuffer.mappedAddress())
                .reinterpret(VertexLightCapture.BUFFER_BYTES);
        IntBuffer entries = segment.asByteBuffer()
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        for (String line : VertexLightCapture.aggregate(entries)) {
            System.out.println("[Facet] " + line);
        }
    }

    /**
     * R-125 sampling instrument Part A's drain: aggregates the capture buffer's latest
     * frame (the buffer is zero-filled at each frame's head while armed) and prints
     * the aggregates - the cell at each sampled pixel group, the texel texture()
     * returned and the computed LOD range - through the log limiter's channel.
     */
    private void dumpSampledTexelCapture() {
        if (sampleCaptureBuffer == null) {
            return;
        }
        MemorySegment segment = MemorySegment.ofAddress(sampleCaptureBuffer.mappedAddress())
                .reinterpret(SampledTexelCapture.BUFFER_BYTES);
        IntBuffer entries = segment.asByteBuffer()
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        for (String line : SampledTexelCapture.aggregate(entries)) {
            System.out.println("[Facet] " + line);
        }
    }


    public int refusedUploads() {
        return refusedUploads.get();
    }

    /** The terrain driver the native pack frame seat records through (plan interface 1). */
    public org.soutalab.facet.core.shader.PackTerrainDriver terrainDriver() {
        return drawStage;
    }

    public String diagnosticsSummary() {
        return drawStage.diagnosticsSummary()
                + " sections=" + store.sectionCount()
                + " axisUsed=" + store.axisUsedBytes()
                + " generalUsed=" + store.generalUsedBytes()
                + " auxUsed=" + store.auxUsedBytes()
                + " refusedUploads=" + refusedUploads.get()
                + " refusedAxis=" + store.refusedAxis()
                + " refusedGeneral=" + store.refusedGeneral()
                + " refusedAux=" + store.refusedAux()
                + " refusedCap=" + refusedCap.get()
                + " atlasCells=" + atlasCellsU + "x" + atlasCellsV
                + " texCells=" + textureCellCount;
    }

    /**
     * {@link #diagnosticsSummary()}'s full key set with every value at zero, for a run whose
     * frontend never started (glprobe evolution stage 1, design section 4.4). The terminal
     * line's readers key on names like {@code refusedUploads} and {@code axisUsed}; a
     * generation whose summary omitted them when no terrain had started made those keys
     * unreadable from the run rather than zero (the E7-generation absence). The fixed form
     * carries the same keys - the draw stage's segment first, then this class's - with the
     * absence named at the end instead of the keys missing.
     */
    public static final String NOT_STARTED_SUMMARY =
            "lane1 terrain: sections=0 visible=0 lastPassQuads=0 axisBytes=0 generalBytes=0"
                    + " auxBytes=0 blockEntities=0"
                    + " sections=0 axisUsed=0 generalUsed=0 auxUsed=0 refusedUploads=0 refusedAxis=0"
                    + " refusedGeneral=0 refusedAux=0 refusedCap=0 atlasCells=0 texCells=0"
                    + " (lane1 not started)";

    /**
     * The slab segment the driver's {@code FACET_LANE1_SETUP_STATS} line carries (D11-a
     * instrument, redeliberation ruling A-1): resident count, per-slab occupancy in MB and
     * the refusal split, read live at the line's drain so a refusal regime is visible in
     * the same window that reports it.
     */
    public String slabSummary() {
        return "resident=" + store.sectionCount()
                + " axisUsedMB=" + mb(store.axisUsedBytes())
                + " generalUsedMB=" + mb(store.generalUsedBytes())
                + " auxUsedMB=" + mb(store.auxUsedBytes())
                + " refusedAxis=" + store.refusedAxis()
                + " refusedGeneral=" + store.refusedGeneral()
                + " refusedAux=" + store.refusedAux()
                + " refusedCap=" + refusedCap.get();
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.ROOT, "%.2f", bytes / 1_000_000.0);
    }

    // ------------------------------------------------------------------
    // Frame preparation + recording
    // ------------------------------------------------------------------

    /**
     * Publishes one frame's view state: the descriptor table, the dynamic-light grid and the fog
     * blocks. The Vulkan view-projection and frustum planes both operate on positions
     * relative to the supplied world origin.
     */
    public synchronized void prepareFrame(float[] viewProj16, double camX, double camY, double camZ,
                                          float[] frustumCoefficients, List<LightGridBuilder.PointLight> lights,
                                          float[] fogColorRgba, float fogStart, float fogEnd,
                                          float fogDensity, int fogMode, long frameId) {
        prepareFrame(viewProj16, new CameraPose(camX, camY, camZ, 0.0f, 0.0f),
                FrustumPlanes.of(frustumCoefficients), lights, fogColorRgba,
                fogStart, fogEnd, fogDensity, fogMode, 0, frameId);
    }

    /** Publishes the matching transform, origin and planes from the extractor. */
    public synchronized void prepareFrame(FrustumExtractor.View view, List<LightGridBuilder.PointLight> lights,
                                          float[] fogColorRgba, float fogStart, float fogEnd,
                                          float fogDensity, int fogMode, long frameId) {
        view.copyViewProjInto(viewProjScratch);
        prepareFrame(viewProjScratch, view.origin(), view.planes(), lights, fogColorRgba,
                fogStart, fogEnd, fogDensity, fogMode, 0, frameId);
    }

    /**
     * The fog-shape form: {@code fogShape} 0 is spherical (the vanilla
     * default), 1 is cylindrical. The shape occupies the FogBlock field the
     * camera position used to fill - the fragment stage now measures fog
     * distance over the camera-relative varying, so the absolute camera
     * position no longer rides the block at all (CS-4).
     */
    public synchronized void prepareFrame(FrustumExtractor.View view, List<LightGridBuilder.PointLight> lights,
                                          float[] fogColorRgba, float fogStart, float fogEnd,
                                          float fogDensity, int fogMode, int fogShape, long frameId) {
        view.copyViewProjInto(viewProjScratch);
        prepareFrame(viewProjScratch, view.origin(), view.planes(), lights, fogColorRgba,
                fogStart, fogEnd, fogDensity, fogMode, fogShape, frameId);
    }

    /**
     * The unwrapped form of {@link #prepareFrame(FrustumExtractor.View, List, float[], float, float,
     * float, int, long)} for callers that extracted through
     * {@link FrustumExtractor#extractPlanes}: {@code viewProj16} is copied into the
     * frontend's own storage inside this call and never retained, so a caller-owned
     * scratch reused across frames cannot alias retained state; {@code frustum} is the
     * fresh immutable planes value the extractor returned and is retained as the
     * frame's frustum, exactly as the {@code View} form retains {@code view.planes()}.
     */
    public synchronized void prepareFrame(float[] viewProj16, CameraPose origin, FrustumPlanes frustum,
                                          List<LightGridBuilder.PointLight> lights,
                                          float[] fogColorRgba, float fogStart, float fogEnd,
                                          float fogDensity, int fogMode, long frameId) {
        prepareFrame(viewProj16, origin, frustum, lights, fogColorRgba,
                fogStart, fogEnd, fogDensity, fogMode, 0, frameId);
    }

    private void prepareFrame(float[] viewProj16, CameraPose origin, FrustumPlanes frustum,
                              List<LightGridBuilder.PointLight> lights, float[] fogColorRgba,
                              float fogStart, float fogEnd, float fogDensity, int fogMode,
                              int fogShape, long frameId) {
        facet$refreshPackDefaults();
        CameraSection nextCamera = CameraSection.of(origin);
        boolean switchedMode = cameraSection != null && lastViewWasPack;
        if (switchedMode) {
            this.hasPrevView = false;
            this.occlusionManager.clearWorld();
        }
        if (cameraSection == null || this.frameId != frameId || switchedMode) {
            hiZGuarded = facet$shouldGuardTemporalHiZ(switchedMode, cameraSection != null,
                    viewProj, viewProj16,
                    currentCamX, currentCamY, currentCamZ,
                    origin.x(), origin.y(), origin.z(),
                    hiZPyramidStoreGeneration, store.generation());
            if (hiZGuarded && hiZGuardCount < Integer.MAX_VALUE) {
                hiZGuardCount++;
            }
            if (cameraSection != null && !switchedMode) {
                System.arraycopy(this.viewProj, 0, this.prevViewProj, 0, 16);
                this.prevCameraSection = this.cameraSection;
                this.prevCamX = this.currentCamX;
                this.prevCamY = this.currentCamY;
                this.prevCamZ = this.currentCamZ;
                this.hasPrevView = true;
            }
            hiZValid = pyramid != null && pyramid.built && !hiZGuarded;
        }
        this.lastViewWasPack = false;
        drawStage.disarmIndirect();
        System.arraycopy(viewProj16, 0, this.viewProj, 0, 16);
        this.cameraSection = nextCamera;
        this.frustum = frustum;
        this.frameId = frameId;
        world.setMainView(origin, frustum, frameId);
        double camX = origin.x();
        double camY = origin.y();
        double camZ = origin.z();
        this.currentCamX = camX;
        this.currentCamY = camY;
        this.currentCamZ = camZ;
        occlusionManager.onFrameBegin(frameId, this.hiZ && canCull() && hiZValid && hasPrevView,
                hiZGuarded, camX, camY, camZ);
        stageDescriptors();
        // The grid itself is written into the frame slot's own buffers when the slot's first
        // terrain program is bound (ensureLightGrid); here the lights are only kept. The grid
        // origin depends on the camera alone, so it is known now.
        LightGridBuilder.Result result = LightGridBuilder.emptyResult(camX, camY, camZ);
        keepPreparedLights(lights, camX, camY, camZ);
        this.gridOriginX = result.originX();
        this.gridOriginY = result.originY();
        this.gridOriginZ = result.originZ();
        this.lightCount = 0;
        // R-105 applied record: the tuple this prepare is about to write into every kind's
        // FogBlock, noted once on the shared fog owner so the terminal summary can show the
        // applied end of the fog chain beside the feed/latch census.
        org.soutalab.facet.vulkan.ImmediateFogState.current().noteApplied(
                fogMode, fogStart, fogEnd, fogDensity, fogColorRgba[0], fogColorRgba[1], fogColorRgba[2]);
        // FogBlock tuple gate: the tuple is identical for every kind (only
        // alphaCutoff differs, and it is a pure function of kind), so when the
        // whole tuple is bitwise unchanged since the last write, every kind's
        // buffer already holds exactly these values and the writes are skipped.
        // atlasCells still carries the previous frame's values here (recordPass
        // updates it after prepareFrame), exactly as the ungated writes did; a
        // change is picked up by the comparison on the following frame.
        int[] fogTuple = fillFogTupleBits(fogTupleScratch, fogColorRgba[0], fogColorRgba[1],
                fogColorRgba[2], fogColorRgba[3], fogShape, fogStart, fogEnd, fogDensity, fogMode,
                atlasCellsU, atlasCellsV);
        if (!fogTupleValid || !java.util.Arrays.equals(fogTuple, lastFogTuple)) {
            for (int kind = 0; kind < KIND_COUNT; kind++) {
                MemorySegment fog = mapped(fogBuffers[kind], FOG_BYTES);
                fog.set(ValueLayout.JAVA_FLOAT, 0L, fogColorRgba[0]);
                fog.set(ValueLayout.JAVA_FLOAT, 4L, fogColorRgba[1]);
                fog.set(ValueLayout.JAVA_FLOAT, 8L, fogColorRgba[2]);
                fog.set(ValueLayout.JAVA_FLOAT, 12L, fogColorRgba[3]);
                fog.set(ValueLayout.JAVA_INT, 16L, fogShape);
                fog.set(ValueLayout.JAVA_FLOAT, 20L, 1.0f / Math.max(fogEnd - fogStart, 0.001f));
                fog.set(ValueLayout.JAVA_INT, 24L, 0);
                fog.set(ValueLayout.JAVA_FLOAT, 28L, fogStart);
                fog.set(ValueLayout.JAVA_FLOAT, 32L, fogEnd);
                fog.set(ValueLayout.JAVA_FLOAT, 36L, fogDensity);
                fog.set(ValueLayout.JAVA_INT, 40L, fogMode);
                fog.set(ValueLayout.JAVA_FLOAT, 44L, alphaCutoff(kind));
                fog.set(ValueLayout.JAVA_FLOAT, 48L, atlasCellsU);
                fog.set(ValueLayout.JAVA_FLOAT, 52L, atlasCellsV);
                fog.set(ValueLayout.JAVA_FLOAT, 56L, 1.0f / Math.max(atlasCellsU, 1.0f));
                fog.set(ValueLayout.JAVA_FLOAT, 60L, 1.0f / Math.max(atlasCellsV, 1.0f));
            }
            System.arraycopy(fogTuple, 0, lastFogTuple, 0, fogTuple.length);
            fogTupleValid = true;
        }
        refreshLightLut();
    }

    /**
     * C3-LUT: republishes the owner's current light map array into the
     * binding-11 LUT when it changed. The source is the same owner array the
     * mirror's per-frame refresh uploads from ({@code LightmapIdSource}),
     * read at this seat so the LUT and the mirrored texture can never hold
     * different frames' content. The conversion is the mirror's own
     * ({@code facet$argbToRgba}'s channel order) carried into floats, and the
     * entry order is the upload's: entry {@code y * 16 + x} is the texel the
     * retired sampler read at lightUv component (x from the block sum, y
     * from the sky sum). An absent or non-16x16 answer leaves the previous
     * content standing, exactly as a skipped mirror refresh would.
     */
    private void refreshLightLut() {
        int[] pixels = org.soutalab.facet.vulkan.LightmapIdSource.lightmapPixels();
        if (pixels == null || pixels.length != LIGHTMAP_SIDE * LIGHTMAP_SIDE) {
            return;
        }
        if (lightLutValid && java.util.Arrays.equals(pixels, lastLightLutPixels)) {
            return;
        }
        MemorySegment lut = mapped(lightLutBuffer, LIGHT_LUT_BYTES);
        for (int i = 0; i < pixels.length; i++) {
            int argb = pixels[i];
            long base = (long) i * 16L;
            lut.set(ValueLayout.JAVA_FLOAT, base, ((argb >> 16) & 0xFF) * (1.0f / 255.0f));
            lut.set(ValueLayout.JAVA_FLOAT, base + 4L, ((argb >> 8) & 0xFF) * (1.0f / 255.0f));
            lut.set(ValueLayout.JAVA_FLOAT, base + 8L, (argb & 0xFF) * (1.0f / 255.0f));
            lut.set(ValueLayout.JAVA_FLOAT, base + 12L, ((argb >>> 24) & 0xFF) * (1.0f / 255.0f));
        }
        System.arraycopy(pixels, 0, lastLightLutPixels, 0, pixels.length);
        lightLutValid = true;
    }

    /**
     * The shared FogBlock tuple as raw bits, in write order: fog colour RGBA,
     * fogShape, fogStart, fogEnd, fogDensity, fogMode, atlasCellsU, atlasCellsV.
     * Bitwise (not numeric) comparison is the gate's equality: -0.0f and NaN
     * payloads must not be treated as equal to a different bit pattern that was
     * actually written last frame.
     */
    static int[] fogTupleBits(float r, float g, float b, float a, int fogShape,
                              float fogStart, float fogEnd, float fogDensity, int fogMode,
                              float cellsU, float cellsV) {
        return fillFogTupleBits(new int[11], r, g, b, a, fogShape,
                fogStart, fogEnd, fogDensity, fogMode, cellsU, cellsV);
    }

    /**
     * The same encoding as {@link #fogTupleBits}, written into {@code out}
     * (length 11) instead of a fresh array: the per-frame gate path reuses
     * one scratch array so the comparison itself allocates nothing.
     *
     * @return {@code out}
     */
    static int[] fillFogTupleBits(int[] out, float r, float g, float b, float a, int fogShape,
                                  float fogStart, float fogEnd, float fogDensity, int fogMode,
                                  float cellsU, float cellsV) {
        out[0] = Float.floatToRawIntBits(r);
        out[1] = Float.floatToRawIntBits(g);
        out[2] = Float.floatToRawIntBits(b);
        out[3] = Float.floatToRawIntBits(a);
        out[4] = fogShape;
        out[5] = Float.floatToRawIntBits(fogStart);
        out[6] = Float.floatToRawIntBits(fogEnd);
        out[7] = Float.floatToRawIntBits(fogDensity);
        out[8] = fogMode;
        out[9] = Float.floatToRawIntBits(cellsU);
        out[10] = Float.floatToRawIntBits(cellsV);
        return out;
    }

    private static float alphaCutoff(int kindOrdinal) {
        return switch (kindOrdinal) {
            case 0 -> 0.0f;
            case 1 -> 0.1f;
            default -> 0.0001f;
        };
    }

    /**
     * Records one main-view terrain layer into the frame's already-open dynamic rendering pass.
     * The pass bracket belongs to the backend's shell, so the command stream handed to the draw
     * stage has no-op begin/end rendering.
     */
    public synchronized void recordPass(TerrainPassKind kind, VkCommandBuffer commandBuffer,
                                        int colorFormat, int depthFormat, int frameSlot, long atlasView,
                                        long lightmapView, int atlasWidth, int atlasHeight, int atlasMaxLod,
                                        long atlasKey, float atlasAnisotropy, long lightmapKey) {
        this.atlasCellsU = atlasWidth / 16.0f;
        this.atlasCellsV = atlasHeight / 16.0f;
        // R-125 discriminator instrument 3: the (view, key) pair this pass was handed,
        // noted beside the bind record - the key is the texture's identity including its
        // generation, so a generation change is visible even when the view handle stands.
        this.lastAtlasKey = atlasKey;
        org.soutalab.facet.vulkan.SectionQuadCensus.noteAtlasObserved(atlasView, atlasKey);
        ensureAtlasSampler(atlasMaxLod, atlasAnisotropy);
        if (this.frameId != indirectFrame) {
            java.util.Arrays.fill(indirectCursor, 0);
            java.util.Arrays.fill(sortedIndexCursor, 0);
            indirectFrame = this.frameId;
        }
        int kindOrdinal = kind.ordinal();
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        if (world.frameView() == null || frameViewSlot != slot) {
            world.setFrameView(null);
            uploadFrameDescriptors(slot);
        }
        // The atlas mip reach can change between solid, cutout and translucent.
        // Earlier layers are already bound to this command buffer.
        int descriptorIndex = imageDescriptorIndex(slot, kindOrdinal);
        if (PERSISTENT_DESCRIPTORS) {
            int families = captureFamilyArmed() ? 2 : 1;
            boolean rewritten = imageDescriptorRewriteNeeded(imageTupleWritten[descriptorIndex], writtenImageTuples[descriptorIndex],
                    atlasView, lightmapView, atlasSampler, lightmapSampler, families);
            if (rewritten) {
                writeImageDescriptors(slot, kindOrdinal, atlasView, lightmapView);
                long[] tuple = writtenImageTuples[descriptorIndex];
                tuple[0] = atlasView;
                tuple[1] = lightmapView;
                tuple[2] = atlasSampler;
                tuple[3] = lightmapSampler;
                tuple[4] = families;
                imageTupleWritten[descriptorIndex] = true;
            }
            // q-facet-v040-0906: the rewrite check above is view-keyed only - the audit
            // shadows the written tuple with the generation-inclusive keys so a light
            // map generation moving behind a standing view handle is measured, not
            // assumed away. No-op unless facet.debug.drawSampleAudit is armed.
            org.soutalab.facet.vulkan.DrawSampleAudit.notePass(slot, atlasView, atlasKey,
                    lightmapView, lightmapKey, lightmapSampler, rewritten);
            boundViews[descriptorIndex][0] = atlasView;
            boundViews[descriptorIndex][1] = lightmapView;
        } else if (boundViews[descriptorIndex][0] != atlasView || boundViews[descriptorIndex][1] != lightmapView) {
            writeImageDescriptors(slot, kindOrdinal, atlasView, lightmapView);
            org.soutalab.facet.vulkan.DrawSampleAudit.notePass(slot, atlasView, atlasKey,
                    lightmapView, lightmapKey, lightmapSampler, true);
            boundViews[descriptorIndex][0] = atlasView;
            boundViews[descriptorIndex][1] = lightmapView;
        } else {
            org.soutalab.facet.vulkan.DrawSampleAudit.notePass(slot, atlasView, atlasKey,
                    lightmapView, lightmapKey, lightmapSampler, false);
        }
        // #1494 K22: the capture-family zero-fills used to be recorded here, inside
        // the already-open dynamic rendering pass - a buffer fill and its transfer
        // barrier are illegal inside a render pass instance (the K21 run logged
        // VUID-vkCmdFillBuffer-renderpass x20), so the counter reset the capture
        // design relies on was never guaranteed. The fills now record at the cull
        // dispatch seat (recordCaptureFills, called from recordCullDispatch),
        // which runs once per frame ahead of the first terrain pass, outside any
        // render pass. Do not move them back into this method.
        // #1822 next30: one reusable ShellStream per frontend. recordPass is
        // synchronized and the draw stage consumes the stream synchronously
        // inside this call (nothing retains it past the return), so reuse
        // cannot observe a stale pass; reset() re-arms every field.
        ShellStream stream = shellStream.reset(commandBuffer, colorFormat, depthFormat, slot, kindOrdinal);
        if (kind.isMain() && drawStage.indirectArmed(frameId)
                && indirectSlot == slot && indirectCommandBuffer == commandBuffer.address()) {
            drawStage.recordTerrainPassIndirect(stream, kind, axisProgramFor(kindOrdinal), null);
        } else {
            drawStage.recordTerrainPass(stream, kind, axisProgramFor(kindOrdinal), null);
        }
        // q-facet-v040-2460 census print seat: beside FACET_PASS_GPU's 200-frame
        // cadence, for the main cutout pass only. Resident quads are the store's
        // layer ranges over active slots (offered geometry, not the visible set);
        // the emitted/GPU counts ride in from the two draw seats.
        if (kind == TerrainPassKind.MAIN_CUTOUT && frameId > 0L && frameId % 200L == 0L) {
            TerrainSectionStore.ResidentQuads resident = store.residentQuads(TerrainSectionStore.LAYER_CUTOUT);
            String variant = axisProgramFor(kindOrdinal) == axisNoLightPrograms[kindOrdinal]
                    ? "NO_DYNLIGHT" : "lit";
            org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_CUTOUT_STREAM_CENSUS frame=" + frameId + " "
                    + org.soutalab.facet.vulkan.CutoutStreamCensus.formatWindowAndReset(
                            variant, this.preparedLightCount, resident.axis(), resident.general()));
        }
    }

    /**
     * Main-thread Phase 1 of the terrain-only Render Worker Thread prototype (default OFF):
     * resolves descriptors, pipelines, push constants, and CPU draw commands into an immutable
     * {@link TerrainWorkerPacket} and submits it lock-free to {@link TerrainRenderWorker}.
     */
    public synchronized TerrainRenderWorker.Ticket submitTerrainWorkerPass(
            TerrainPassKind kind, VkCommandBuffer primaryCommandBuffer,
            int colorFormat, int depthFormat, int frameSlot,
            int viewportX, int viewportY, int viewportWidth, int viewportHeight,
            long atlasView, long lightmapView, int atlasWidth, int atlasHeight,
            int atlasMaxLod, long atlasKey, float atlasAnisotropy, long lightmapKey) {
        if (terrainWorker == null) {
            terrainWorker = new TerrainRenderWorker(
                    new TerrainRenderWorker.VulkanSecondaryRecorderBackend(context, FRAME_SLOTS),
                    "Facet-Terrain-Worker");
        }
        this.atlasCellsU = atlasWidth / 16.0f;
        this.atlasCellsV = atlasHeight / 16.0f;
        this.lastAtlasKey = atlasKey;
        org.soutalab.facet.vulkan.SectionQuadCensus.noteAtlasObserved(atlasView, atlasKey);
        ensureAtlasSampler(atlasMaxLod, atlasAnisotropy);
        int kindOrdinal = kind.ordinal();
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        uploadFrameDescriptors(slot);
        int descriptorIndex = imageDescriptorIndex(slot, kindOrdinal);
        if (PERSISTENT_DESCRIPTORS) {
            int families = captureFamilyArmed() ? 2 : 1;
            boolean rewritten = imageDescriptorRewriteNeeded(
                    imageTupleWritten[descriptorIndex], writtenImageTuples[descriptorIndex],
                    atlasView, lightmapView, atlasSampler, lightmapSampler, families);
            if (rewritten) {
                writeImageDescriptors(slot, kindOrdinal, atlasView, lightmapView);
                long[] tuple = writtenImageTuples[descriptorIndex];
                tuple[0] = atlasView;
                tuple[1] = lightmapView;
                tuple[2] = atlasSampler;
                tuple[3] = lightmapSampler;
                tuple[4] = families;
                imageTupleWritten[descriptorIndex] = true;
            }
            boundViews[descriptorIndex][0] = atlasView;
            boundViews[descriptorIndex][1] = lightmapView;
        } else if (boundViews[descriptorIndex][0] != atlasView || boundViews[descriptorIndex][1] != lightmapView) {
            writeImageDescriptors(slot, kindOrdinal, atlasView, lightmapView);
            boundViews[descriptorIndex][0] = atlasView;
            boundViews[descriptorIndex][1] = lightmapView;
        }

        // Pre-resolve pipelines, descriptor sets, layout, and push constants on main thread.
        long axisPipe = pipelineFor(colorFormat, depthFormat, kindOrdinal, false, axisProgramFor(kindOrdinal));
        long generalPipe = pipelineFor(colorFormat, depthFormat, kindOrdinal, true, generalProgramFor(kindOrdinal));
        long layout = captureFamilyArmed() ? capturePipelineLayout : pipelineLayout;
        long axisSet = captureFamilyArmed() ? captureSets[slot][kindOrdinal][0] : sets[slot][kindOrdinal][0];
        long generalSet = captureFamilyArmed() ? captureSets[slot][kindOrdinal][1] : sets[slot][kindOrdinal][1];
        boolean flip = kindOrdinal < TerrainPassKind.SHADOW_SOLID.ordinal()
                && FrameCoordinator.mainTargetFlipLatchedAny();
        int frontFace = org.soutalab.facet.vulkan.PresentFlip.frontFace(FRONT_FACE, flip);
        byte[] pushBytes = new byte[PUSH_BYTES];
        ByteBuffer pushBuf = ByteBuffer.wrap(pushBytes).order(java.nio.ByteOrder.nativeOrder());
        writePushConstants(pushBuf);

        // Capture CPU draw-stage commands without touching primaryCommandBuffer.
        workerCaptureActive = true;
        workerCaptureCount = 0;
        try {
            VulkanCommandStream captureStream = new VulkanCommandStream() {
                @Override public long nativeCommandBuffer() { return primaryCommandBuffer.address(); }
                @Override public void beginRendering(ActiveRenderTargets targets) {}
                @Override public void endRendering() {}
                @Override public void bindTerrainProgram(TerrainStageProgram program) {}
                @Override public int frameSlot() { return slot; }
                @Override public long frameId() { return Lane1TerrainFrontend.this.frameId; }
            };
            drawStage.recordTerrainPass(captureStream, kind, axisProgramFor(kindOrdinal), null);
        } finally {
            workerCaptureActive = false;
        }

        // pushBytes is created fresh above, filled by writePushConstants, and never
        // retained or reused by this method, so the packet adopts it without a clone.
        TerrainWorkerPacket packet = TerrainWorkerPacket.adoptingPushConstants(
                this.frameId,
                slot,
                kindOrdinal,
                kind,
                colorFormat,
                depthFormat,
                VulkanDepthFormat.hasStencil(depthFormat),
                viewportX,
                viewportY,
                viewportWidth,
                viewportHeight,
                flip,
                frontFace,
                context.pipelineFragmentShadingRateSupported(),
                layout,
                axisPipe,
                generalPipe,
                axisSet,
                generalSet,
                axisIndices.bufferHandle(),
                axisIndices.indexType(),
                generalIndices.bufferHandle(),
                generalIndices.indexType(),
                pushBytes,
                workerCapturePacked,
                workerCaptureCount,
                System.nanoTime());
        return terrainWorker.submit(packet);
    }

    /**
     * Main-thread join seat for the terrain-only Render Worker Thread prototype: awaits
     * secondary command buffer recording, executes it inside the caller's open dynamic
     * rendering scope, and feeds {@link PipelineOverlapTimings}.
     */
    public void executeTerrainWorkerPass(VkCommandBuffer primaryCommandBuffer,
                                         TerrainRenderWorker.Ticket ticket,
                                         long mainStageStartNanos,
                                         long mainStageEndNanos) {
        long joinStart = System.nanoTime();
        TerrainRenderWorker.Completion completion = ticket.await();
        long joinEnd = System.nanoTime();
        if (!completion.succeeded()) {
            throw new IllegalStateException("TerrainRenderWorker recording failed for frame "
                    + completion.frameId(), completion.error());
        }
        long secondaryHandle = completion.secondaryCommandBufferHandle();
        if (secondaryHandle != VK10.VK_NULL_HANDLE) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                org.lwjgl.PointerBuffer pCmd = stack.pointers(secondaryHandle);
                VK10.vkCmdExecuteCommands(primaryCommandBuffer, pCmd);
            }
        }
        if (PipelineOverlapTimings.enabled()) {
            PipelineOverlapTimings.global().record(
                    completion.frameId(),
                    mainStageStartNanos,
                    mainStageEndNanos,
                    completion.workerStartNanos(),
                    completion.workerEndNanos(),
                    joinEnd - joinStart,
                    true);
        }
    }

    // This frontend owns one device. Keep only the last generic stream handle.
    private VkCommandBuffer foreignCommandBuffer;
    // D-6: raw command-buffer handle cache. The old single-entry cache
    // missed on consecutive frames: FrameCoordinator cycles one command
    // buffer per frame slot (FRAME_SLOTS slots), so the handle rotates
    // every frame and the wrapper was re-allocated per frame (#1822).
    // One entry per slot covers the whole rotation; the scan is over at
    // most FRAME_SLOTS entries and the wrapper is only a
    // VkCommandBuffer(address, device) view, so reuse is exact.
    private final long[] rawCommandBufferHandles = new long[FRAME_SLOTS];
    private final VkCommandBuffer[] rawCommandBuffers = new VkCommandBuffer[FRAME_SLOTS];
    private int rawCommandBufferCursor;

    private VkCommandBuffer wrapRawCommandBuffer(long handle) {
        for (int i = 0; i < rawCommandBuffers.length; i++) {
            VkCommandBuffer cached = rawCommandBuffers[i];
            if (cached != null && rawCommandBufferHandles[i] == handle) {
                return cached;
            }
        }
        int slot = rawCommandBufferCursor;
        rawCommandBufferCursor = (slot + 1) % rawCommandBuffers.length;
        VkCommandBuffer created = new VkCommandBuffer(handle, context.device());
        rawCommandBufferHandles[slot] = handle;
        rawCommandBuffers[slot] = created;
        return created;
    }

    private final ThreadLocal<VkCommandBuffer> foreignCommandBufferTls = new ThreadLocal<>();

    VkCommandBuffer commandBufferFor(VulkanCommandStream stream) {
        if (stream instanceof ShellStream shell) {
            return shell.commandBuffer();
        }
        if (stream instanceof Lane1CommandStream lane && lane.commandBuffer().getDevice() == context.device()) {
            return lane.commandBuffer();
        }
        long handle = stream.nativeCommandBuffer();
        VkCommandBuffer cached = foreignCommandBufferTls.get();
        if (cached != null && cached.address() == handle) {
            return cached;
        }
        VkCommandBuffer fresh = new VkCommandBuffer(handle, context.device());
        foreignCommandBufferTls.set(fresh);
        return fresh;
    }

    /**
     * The draw stage's sink: one indirect draw per same-stream run. The per-section
     * draw call per section cost more CPU than the rest of the pass combined at
     * Gate G1 (~3.5k draws per frame through the LWJGL/JNI seam); the commands are pure data, so
     * they are staged into the frame slot's host-visible indirect buffer and issued with a single
     * {@code vkCmdDrawIndexedIndirect} per run (the design's production sink shape; the GPU-side count
     * form stays S3-b's). Falls back to direct draws when the device lacks multiDrawIndirect or
     * the frame's command budget is exhausted.
     * <p>
     * The sink consumes the stream in the interface's terms only: the command buffer, the
     * frame slot and the frame id all come from {@link VulkanCommandStream}. Only for this
     * frontend's own flow (a {@code ShellStream}) does the sink re-bind per run, from its own
     * program table; for a foreign stream the stage has already bound the flow's program, so
     * the sink issues draws only and never re-binds (binding ownership stays with whichever
     * side owns the flow's {@code bindTerrainProgram}).
     */
    /**
     * q-facet-v040-1243: end (exclusive) of the C4 bucket run containing
     * {@code index}, given the partition boundaries between the four buckets
     * (axis-near | axis-distant | general-near | general-distant). Empty
     * buckets collapse: the first boundary past {@code index} is the run end,
     * or {@code limit} inside the last bucket.
     */
    static int c4RunEnd(int index, int boundary1, int boundary2, int boundary3, int limit) {
        if (index < boundary1) {
            return boundary1;
        }
        if (index < boundary2) {
            return boundary2;
        }
        if (index < boundary3) {
            return boundary3;
        }
        return limit;
    }

    /** q-facet-v040-1243: distant verdict of the C4 bucket containing {@code index}. */
    static boolean c4RunDistant(int index, int boundary1, int boundary2, int boundary3) {
        return (index >= boundary1 && index < boundary2) || index >= boundary3;
    }

    private void sinkDraw(VulkanCommandStream stream, TerrainPassKind kind,
                          int[] packed, int offset, int commandCount) {
        if (workerCaptureActive) {
            int words = commandCount * 4;
            if (words > 0) {
                int needed = (workerCaptureCount + commandCount) * 4;
                if (workerCapturePacked == null || workerCapturePacked.length < needed) {
                    int newCap = Math.max(needed, workerCapturePacked == null ? 256 : workerCapturePacked.length * 2);
                    workerCapturePacked = workerCapturePacked == null
                            ? new int[newCap]
                            : java.util.Arrays.copyOf(workerCapturePacked, newCap);
                }
                System.arraycopy(packed, offset, workerCapturePacked, workerCaptureCount * 4, words);
                workerCaptureCount += commandCount;
            }
            return;
        }
        boolean sinkBrackets = org.soutalab.facet.vulkan.FramePassTimings.enabled()
                || org.soutalab.facet.vulkan.FramePassTimings.countsCallsEnabled();
        if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkPrologue");
        // ShadowVertexCensus sink seat (S-2): every command in the packed range
        // is issued by the loop below, through the indirect staging or the
        // direct fallback alike, so the range's indexCount sum is the vertex
        // invocation count this call submits for the kind's pass. The sum rides
        // the run scan below - it already reads every command's indexCount word
        // for the run peak - instead of a separate walk over the range ahead of
        // it; the note itself lands after the scan, with the same totals.
        ShellStream shell = stream instanceof ShellStream s ? s : null;
        VkCommandBuffer cmd = commandBufferFor(stream);
        int slot = Math.floorMod(stream.frameSlot(), FRAME_SLOTS);
        if (stream.frameId() != sinkFrameId) {
            java.util.Arrays.fill(indirectCursor, 0);
            java.util.Arrays.fill(sortedIndexCursor, 0);
            sinkFrameId = stream.frameId();
        }
        boolean useIndirect = context.multiDrawIndirectEnabled() && context.drawIndirectFirstInstanceEnabled();
        // R-125 sampling instrument Part B: when armed, every staged run is read back
        // out of the indirect buffer and compared against the packed array it was
        // staged from, watched sections' commands are dumped individually, and the
        // call ends with one summary line. The watched map keys on the descriptor
        // slot - the packed command's firstInstance word.
        Map<Integer, int[]> watchedBySlot = null;
        int stagedTotal = 0;
        int stagedMismatches = 0;
        int directTotal = 0;
        boolean anyIndirect = false;
        boolean anyDirect = false;
        // Lane1SinkTrace (GLPROBE-LANE1-LOSS-DIAG): this call's staging outcome, noted
        // once at the end. The locals only move when the trace is armed.
        boolean sinkTrace = Lane1SinkTrace.armed();
        int traceStagedRuns = 0;
        int traceStagedCommands = 0;
        int traceDrawIndirectCalls = 0;
        int traceDirectRuns = 0;
        int traceDirectCommands = 0;
        int traceDrawCalls = 0;
        if (sampleCaptureArmed) {
            watchedBySlot = new HashMap<>();
            List<org.soutalab.facet.core.geometry.SectionDesc> descriptors = store.descriptors();
            for (int i = 0; i < descriptors.size(); i++) {
                org.soutalab.facet.core.geometry.SectionDesc desc = descriptors.get(i);
                if (org.soutalab.facet.vulkan.SectionQuadCensus.isWatched(
                        desc.sectionX(), desc.sectionY(), desc.sectionZ())) {
                    watchedBySlot.put(i, new int[]{desc.sectionX(), desc.sectionY(), desc.sectionZ()});
                }
            }
        }
        long vertexSum = 0L;
        int index = offset;
        int limit = offset + commandCount;
        // The run scan reads each command's general flag exactly once: the flag that ends
        // one run is carried into the next run instead of being re-read from packed[].
        boolean nextGeneral = commandCount > 0 && packed[offset * 4 + 3] != 0;
        if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkPrologue");
        // Cutout always keeps alpha-test discard (C4 opaque routing disabled).
        CameraPose c4Pose = null;
        List<org.soutalab.facet.core.geometry.SectionDesc> c4Descs =
                c4Pose != null ? store.descriptors() : null;
        double c4CamX = c4Pose != null ? c4Pose.x() : 0.0;
        double c4CamY = c4Pose != null ? c4Pose.y() : 0.0;
        double c4CamZ = c4Pose != null ? c4Pose.z() : 0.0;
        double c4DistSqThreshold = context.deviceType() == VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU
                ? 256.0 : 1024.0;
        // Wave 3I: bucket MAIN_CUTOUT commands into 4 contiguous runs
        // (axis-near, axis-distant, general-near, general-distant) so C4 distant-opaque
        // never splits into dozens of alternating pipeline binds / indirect draws.
        // q-facet-v040-1243: the partition already classified every command, so
        // its bucket boundaries are the run boundaries. Keeping them lets the
        // run scan below skip re-deriving the distant verdict per command
        // (descriptor lookup + distance math the bucket pass just paid).
        int c4Boundary1 = -1;
        int c4Boundary2 = -1;
        int c4Boundary3 = -1;
        if (c4Descs != null && commandCount > 1) {
            int needed = commandCount * 4;
            if (c4PartitionScratch.length < needed) {
                c4PartitionScratch = new int[Math.max(needed, c4PartitionScratch.length * 2)];
            }
            if (c4BucketScratch.length < commandCount) {
                c4BucketScratch = new byte[Math.max(commandCount, c4BucketScratch.length * 2)];
            }
            int c0 = 0, c1 = 0, c2 = 0;
            int descSize = c4Descs.size();
            for (int i = 0; i < commandCount; i++) {
                int base4 = (offset + i) * 4;
                int g = packed[base4 + 3] != 0 ? 2 : 0;
                int s = packed[base4 + 2];
                int d = 0;
                if (s >= 0 && s < descSize) {
                    org.soutalab.facet.core.geometry.SectionDesc sd = c4Descs.get(s);
                    double dx = sd.sectionX() * 16.0 + 8.0 - c4CamX;
                    double dy = sd.sectionY() * 16.0 + 8.0 - c4CamY;
                    double dz = sd.sectionZ() * 16.0 + 8.0 - c4CamZ;
                    if (dx * dx + dy * dy + dz * dz >= c4DistSqThreshold) d = 1;
                }
                int b = g | d;
                c4BucketScratch[i] = (byte) b;
                if (b == 0) c0++;
                else if (b == 1) c1++;
                else if (b == 2) c2++;
            }
            int p0 = 0, p1 = c0, p2 = c0 + c1, p3 = c0 + c1 + c2;
            for (int i = 0; i < commandCount; i++) {
                int src4 = (offset + i) * 4;
                int b = c4BucketScratch[i];
                int dst = (b == 0 ? p0++ : b == 1 ? p1++ : b == 2 ? p2++ : p3++) * 4;
                c4PartitionScratch[dst] = packed[src4];
                c4PartitionScratch[dst + 1] = packed[src4 + 1];
                c4PartitionScratch[dst + 2] = packed[src4 + 2];
                c4PartitionScratch[dst + 3] = packed[src4 + 3];
            }
            packed = c4PartitionScratch;
            index = 0;
            limit = commandCount;
            nextGeneral = packed[3] != 0;
            c4Boundary1 = p1;
            c4Boundary2 = p2;
            c4Boundary3 = p3;
        }
        while (index < limit) {
            boolean general = nextGeneral;
            boolean distantCutout = false;
            int end = index + 1;
            if (c4Boundary1 >= 0) {
                // Partitioned shape: buckets are (axis-near, axis-distant,
                // general-near, general-distant), so the run containing index
                // ends at the next non-empty bucket boundary and its distant
                // verdict is the bucket's. This reproduces the scan below
                // exactly - same runs, same order, same verdicts - without
                // touching a descriptor per command.
                end = c4RunEnd(index, c4Boundary1, c4Boundary2, c4Boundary3, limit);
                distantCutout = c4RunDistant(index, c4Boundary1, c4Boundary2, c4Boundary3);
                if (end < limit) {
                    nextGeneral = packed[end * 4 + 3] != 0;
                }
            } else if (c4Descs != null) {
                int s0 = packed[index * 4 + 2];
                if (s0 >= 0 && s0 < c4Descs.size()) {
                    org.soutalab.facet.core.geometry.SectionDesc d0 = c4Descs.get(s0);
                    double dx = d0.sectionX() * 16.0 + 8.0 - c4CamX;
                    double dy = d0.sectionY() * 16.0 + 8.0 - c4CamY;
                    double dz = d0.sectionZ() * 16.0 + 8.0 - c4CamZ;
                    distantCutout = (dx * dx + dy * dy + dz * dz) >= c4DistSqThreshold;
                }
            }
            while (c4Boundary1 < 0 && end < limit) {
                boolean endGeneral = packed[end * 4 + 3] != 0;
                if (endGeneral != general) {
                    nextGeneral = endGeneral;
                    break;
                }
                if (c4Descs != null) {
                    int se = packed[end * 4 + 2];
                    boolean endDistant = false;
                    if (se >= 0 && se < c4Descs.size()) {
                        org.soutalab.facet.core.geometry.SectionDesc de = c4Descs.get(se);
                        double dx = de.sectionX() * 16.0 + 8.0 - c4CamX;
                        double dy = de.sectionY() * 16.0 + 8.0 - c4CamY;
                        double dz = de.sectionZ() * 16.0 + 8.0 - c4CamZ;
                        endDistant = (dx * dx + dy * dy + dz * dz) >= c4DistSqThreshold;
                    }
                    if (endDistant != distantCutout) {
                        nextGeneral = endGeneral;
                        break;
                    }
                }
                end++;
            }
            if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkPrep");
            int maxDrawCount = context.maxDrawIndirectCount();
            int base = indirectCursor[slot];
            int count = useIndirect && maxDrawCount != 0
                    ? Math.min(end - index, MAX_INDIRECT_COMMANDS - base) : 0;
            if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkPrep");
            // comp-tds: a run that stages in full (the production shape wherever
            // multiDrawIndirect is live) no longer pays the separate scan pass
            // over its commands. Staging is a pure host-side write into the frame
            // slot's mapped buffer - it records nothing into the command buffer -
            // so it can run ahead of the bind, and the staging loop itself reads
            // every staged command's indexCount word: the run peak and the vertex
            // sum are accumulated there, in the same pass. The recorded command
            // stream is unchanged (program bind, index bind, indirect draws,
            // direct draws, in that order). A run with a direct remainder keeps
            // the original scan-then-bind order, because its peak must cover the
            // direct commands the staging loop never touches.
            boolean isTranslucent = kind == TerrainPassKind.MAIN_TRANSLUCENT
                    || kind == TerrainPassKind.SHADOW_TRANSLUCENT;
            boolean usedSortedIndices = false;
            int consumedCommands = count;
            // #1494 sink fix: how many indirect records this run actually
            // issues. The staging branch below compacts zero-vertex commands
            // out of the staged run, so this can drop below count (and to 0,
            // in which case no indirect draw is issued at all); the sorted
            // translucent path stages its own records, and its builder
            // likewise stages no record for an all-zero-vertex group, so
            // its count (reassigned below) is already the issued total.
            int issuedCount = count;
            int largestIndexCount = 0;
            if (isTranslucent && useIndirect && maxDrawCount != 0 && !sampleCaptureArmed
                    && (end - index) > 1 && sortedIndexBuffers[slot] != null) {
                long mappedAddr = indirectBuffers[slot].mappedAddress();
                MemorySegment segment = indirectSegments[slot];
                if (segment == null || indirectSegmentAddresses[slot] != mappedAddr) {
                    segment = MemorySegment.ofAddress(mappedAddr).reinterpret(INDIRECT_BYTES);
                    indirectSegments[slot] = segment;
                    indirectSegmentAddresses[slot] = mappedAddr;
                }
                long sortedAddr = sortedIndexBuffers[slot].mappedAddress();
                MemorySegment sortedSeg = sortedIndexSegments[slot];
                if (sortedSeg == null || sortedIndexSegmentAddresses[slot] != sortedAddr) {
                    sortedSeg = MemorySegment.ofAddress(sortedAddr).reinterpret(SORTED_INDEX_BYTES);
                    sortedIndexSegments[slot] = sortedSeg;
                    sortedIndexSegmentAddresses[slot] = sortedAddr;
                }
                long tEpoch = (kind == TerrainPassKind.MAIN_TRANSLUCENT
                        && index == 0 && base == 0 && sortedIndexCursor[slot] == 0)
                        ? drawStage.mainTranslucentPackedEpoch(packed) : 0L;
                if (tEpoch > 0L && stagedTranslucentEpoch[slot] == tEpoch
                        && stagedTranslucentGeneral[slot] == general
                        && stagedTranslucentEnd[slot] == end
                        && stagedTranslucentSortedAddr[slot] == sortedAddr
                        && stagedTranslucentIndirectAddr[slot] == mappedAddr) {
                    count = stagedTranslucentCmdCount[slot];
                    vertexSum += stagedTranslucentVertexSum[slot];
                    sortedIndexCursor[slot] = stagedTranslucentIdxCursor[slot];
                    consumedCommands = end - index;
                    usedSortedIndices = true;
                } else {
                    if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkStage");
                    boolean coalesced = facet$stageCoalescedTranslucent(
                            slot, general, packed, index, end, base, segment, sortedSeg);
                    if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkStage");
                    if (coalesced) {
                        count = coalescedCmdCount;
                        vertexSum += coalescedVertexSum;
                        consumedCommands = end - index;
                        usedSortedIndices = true;
                        if (tEpoch > 0L) {
                            stagedTranslucentEpoch[slot] = tEpoch;
                            stagedTranslucentGeneral[slot] = general;
                            stagedTranslucentEnd[slot] = end;
                            stagedTranslucentCmdCount[slot] = count;
                            stagedTranslucentVertexSum[slot] = coalescedVertexSum;
                            stagedTranslucentIdxCursor[slot] = sortedIndexCursor[slot];
                            stagedTranslucentSortedAddr[slot] = sortedAddr;
                            stagedTranslucentIndirectAddr[slot] = mappedAddr;
                        } else if (base == 0) {
                            // This run overwrote the commands the epoch vouches for.
                            stagedTranslucentEpoch[slot] = 0L;
                        }
                    } else {
                        stagedTranslucentEpoch[slot] = 0L;
                    }
                }
            }
            if (!usedSortedIndices) {
                boolean fuseScan = count == end - index;
                if (!fuseScan) {
                    if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkScan");
                    for (int i = index; i < end; i++) {
                        int indexCount = packed[i * 4];
                        largestIndexCount = Math.max(largestIndexCount, indexCount);
                        vertexSum += indexCount;
                    }
                    if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkScan");
                }
                if (count > 0) {
                    long mappedAddr = indirectBuffers[slot].mappedAddress();
                    MemorySegment segment = indirectSegments[slot];
                    if (segment == null || indirectSegmentAddresses[slot] != mappedAddr) {
                        segment = MemorySegment.ofAddress(mappedAddr).reinterpret(INDIRECT_BYTES);
                        indirectSegments[slot] = segment;
                        indirectSegmentAddresses[slot] = mappedAddr;
                    }
                    if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkStage");
                    int words = count * 5;
                    if (tdsIndirectScratch.length < words) {
                        tdsIndirectScratch = new int[Math.max(words, tdsIndirectScratch.length * 2)];
                    }
                    int[] stage = tdsIndirectScratch;
                    // #1494 sink fix: stage only commands that carry
                    // vertices, compacted to the front of the scratch. A
                    // zero-indexCount command draws zero fragments on any
                    // driver, so dropping it cannot change a correct frame;
                    // what it removes is the defect shape itself: on the
                    // pause-open frame whose GPU cull arm lapsed, this seat
                    // issued the presented image content window's only
                    // recorded draw (facet-1494bandb2-1219, branch (b)),
                    // in the zero-vertex K19 identity this seat reports
                    // (vertices hardcoded 0, instances 1). A staged run
                    // that carries no vertices at all now issues no draw,
                    // so an empty draw can no longer be a window's only
                    // recorded draw; the seat tag and staged-command
                    // identity noted at the issue seat below let the
                    // successor acceptance leg read what this seat staged
                    // directly. When the run stages in full (fuseScan),
                    // the staging loop itself accumulates the run peak
                    // and vertex sum over the same indexCount words it
                    // already reads - zero commands contribute 0 to both,
                    // so largestIndexCount and vertexSum are exactly the
                    // totals the separate scan loop produced, with one
                    // pass over the commands instead of two. A run with
                    // a direct remainder keeps the scan above, because
                    // its peak/sum must cover commands staging never
                    // touches, and passes no totals here.
                    int staged;
                    if (fuseScan) {
                        sinkStageTotals[0] = largestIndexCount;
                        sinkStageTotals[1] = vertexSum;
                        staged = compactIndirectStage(packed, index, count, stage,
                                sinkStageTotals);
                        largestIndexCount = (int) sinkStageTotals[0];
                        vertexSum = sinkStageTotals[1];
                    } else {
                        staged = compactIndirectStage(packed, index, count, stage);
                    }
                    issuedCount = staged;
                    if (staged > 0) {
                        if (base == 0) {
                            // This run overwrites the commands the epoch vouches for.
                            stagedTranslucentEpoch[slot] = 0L;
                        }
                        MemorySegment.copy(stage, 0, segment, ValueLayout.JAVA_INT,
                                (long) base * COMMAND_STRIDE, staged * 5);
                    }
                    if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkStage");
                    if (sampleCaptureArmed) {
                        anyIndirect = true;
                        stagedTotal += staged;
                        // The readback compares the staged run word-for-word
                        // against the packed range; that correspondence only
                        // holds when nothing was compacted out of the run.
                        if (staged == count) {
                            stagedMismatches += readBackStagedRun(segment, base, count, packed, index,
                                    general, kind, watchedBySlot);
                        }
                    }
                }
            }
            if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkBind");
            if (shell != null) {
                int progKind = distantCutout ? TerrainPassKind.MAIN_SOLID.ordinal() : kind.ordinal();
                shell.bindTerrainProgram(general
                        ? generalProgramFor(progKind) : axisProgramFor(progKind));
            }
            if (usedSortedIndices) {
                VK10.vkCmdBindIndexBuffer(cmd, sortedIndexBuffers[slot].buffer(), 0L,
                        VK10.VK_INDEX_TYPE_UINT16);
            } else {
                Lane1QuadIndices indices = general ? generalIndices : axisIndices;
                indices.ensureCapacity(largestIndexCount / 6);
                indices.bind(cmd);
            }
            if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkBind");
            // The sorted translucent path reassigns count after issuedCount
            // was initialised, so its issued total is count itself.
            int drawCount = usedSortedIndices ? count : issuedCount;
            if (drawCount > 0) {
                // #1494 sink fix instrument (facet-1494bandb2-1219 PREREG):
                // the first staged command's packed identity, noted on the
                // first batch so a successor leg reads what the sink staged
                // directly instead of inferring the seat from draw counts.
                // The sorted translucent path stages out of its own sorted
                // buffers; its first staged record is read back from the
                // indirect segment it was staged into (the cached-epoch
                // path stages nothing new, so the segment is the only
                // copy that exists on both paths).
                int firstStaged = usedSortedIndices ? -1 : firstNonZeroCommand(packed, index, count);
                long firstIndexCount = firstStaged >= 0 ? packed[firstStaged * 4] : -1L;
                long firstInstance = firstStaged >= 0 ? packed[firstStaged * 4 + 2] : -1L;
                if (usedSortedIndices) {
                    MemorySegment stagedSeg = indirectSegments[slot];
                    if (stagedSeg != null) {
                        int firstSorted = firstNonZeroStagedRecord(
                                r -> stagedSeg.get(ValueLayout.JAVA_INT,
                                        (long) (base + r) * COMMAND_STRIDE),
                                drawCount);
                        if (firstSorted >= 0) {
                            long off = (long) (base + firstSorted) * COMMAND_STRIDE;
                            firstIndexCount = stagedSeg.get(ValueLayout.JAVA_INT, off);
                            firstInstance = stagedSeg.get(ValueLayout.JAVA_INT,
                                    off + 4L * Integer.BYTES);
                        }
                    }
                }
                if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkIssue");
                // #1494 K20a/K20c (facet-k20impl-1219, PREREG-K20): snapshot
                // descs[firstInstance] as uploaded for this frame beside the
                // store's CPU-side expectation, and wrap this draw in the
                // occlusion query. Both are inert unless the probe is on.
                if (org.soutalab.facet.vulkan.Discrim1494PresentProbe.enabled()
                        && firstInstance >= 0L && firstInstance < MAX_SECTIONS && store != null) {
                    try {
                        int s = (int) firstInstance;
                        long descOff = (long) s
                                * org.soutalab.facet.core.geometry.SectionDesc.BYTE_SIZE;
                        MemorySegment uploadedSeg = frameDescs[slot].isHostMapped()
                                ? frameDescs[slot].mappedSegment(DESC_BYTES) : descStaging;
                        int[] uploadedWords = new int[org.soutalab.facet.vulkan
                                .Discrim1494PresentProbe.K20_DESC_WORDS];
                        for (int w = 0; w < uploadedWords.length; w++) {
                            uploadedWords[w] = uploadedSeg.get(ValueLayout.JAVA_INT,
                                    descOff + (long) w * Integer.BYTES);
                        }
                        int[] expectedWords = null;
                        // #1494 K20a fix (facet-1494seat289-1219): the expected
                        // descriptor must come from the stable slot table -
                        // store.descriptors() is the legacy KEY-ORDERED list,
                        // so indexing it by section slot compared slot 289's
                        // uploaded descriptor against an unrelated section
                        // and k20DescMatch=false was an instrument artifact
                        // (gens agreed, uploaded words were coherent).
                        org.soutalab.facet.core.geometry.SectionDesc d = store.slotDescriptor(s);
                        if (d != null) {
                            expectedWords = new int[]{d.sectionX(), d.sectionY(), d.sectionZ(),
                                    d.flags(), (int) d.axisSlabOffset(),
                                    (int) (d.axisSlabOffset() >>> 32), (int) d.generalSlabOffset(),
                                    (int) (d.generalSlabOffset() >>> 32), d.axisQuadCount(),
                                    d.generalQuadCount(), d.lightDataBase(), d.mcEntityBase(),
                                    d.midTexCoordBase(), d.midBlockBase(), 0, 0};
                        }
                        org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK20Desc(s,
                                uploadedWords, syncedDescSeq[slot], expectedWords,
                                store.slotMutationSeq());
                    } catch (RuntimeException k20aFailure) {
                        // An instrument must never break the draw path it observes.
                    }
                }
                boolean k20QueryOpen = k20Occlusion.begin(cmd);
                if (k20QueryOpen) {
                    // #1494 K21a: join this occlusion window to the batch
                    // identity it opened on (first sink-indirect batch).
                    org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK21Joined(
                            firstIndexCount, firstInstance, kind.ordinal(), general);
                    // #1494 K23c: tag the query with the same identity, so its
                    // result, polled one frame later, names this batch.
                    k20Occlusion.tag(this.frameId, firstIndexCount, firstInstance);
                }
                for (int submitted = 0; submitted < drawCount;) {
                    int batch = indirectBatchSize(drawCount - submitted, maxDrawCount);
                    VK10.vkCmdDrawIndexedIndirect(cmd, indirectBuffers[slot].buffer(),
                            (long) (base + submitted) * COMMAND_STRIDE, batch, COMMAND_STRIDE);
                    DrawCounters.noteLane1Draw(cmd.address());
                    // #1494 K19a: identity of this Lane 1 draw (bindless terrain:
                    // no per-draw sampled image or pipeline handle at this seat).
                    org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK19Draw(cmd.address(),
                            0L, 0L, 0L, 0L, 1L,
                            org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_CLASS_LANE1, 0, 0,
                            org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_SEAT_SINK_INDIRECT,
                            submitted == 0 ? firstIndexCount : -1L,
                            submitted == 0 ? firstInstance : -1L);
                    submitted += batch;
                    if (sinkTrace) {
                        traceDrawIndirectCalls++;
                    }
                }
                if (k20QueryOpen) k20Occlusion.end(cmd);
                if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkIssue");
                indirectCursor[slot] = base + drawCount;
                index += consumedCommands;
                if (sinkTrace) {
                    traceStagedRuns++;
                    traceStagedCommands += drawCount;
                }
            } else if (count > 0 && !usedSortedIndices) {
                // #1494 sink fix: the whole staged run was zero-vertex
                // commands; nothing is issued, but the run's commands are
                // still consumed so the caller's walk advances exactly as
                // before (and the direct remainder below stays empty,
                // because consumedCommands covers the full run here).
                index += consumedCommands;
            }
            if (index < end) {
                int directCount = 0;
                if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkIssue");
                for (int i = index; i < end; i++) {
                    int command = i * 4;
                    // #1494 sink fix: a zero-indexCount command is a
                    // zero-vertex draw at this seat too; it produces no
                    // fragments, so it is not issued (same suppression as
                    // the indirect staging above).
                    if (packed[command] == 0) {
                        continue;
                    }
                    VK10.vkCmdDrawIndexed(cmd, packed[command], 1, 0, packed[command + 1] * 4,
                            packed[command + 2]);
                    DrawCounters.noteLane1Draw(cmd.address());
                    org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK19Draw(cmd.address(),
                            0L, 0L, 0L, packed[command], 1L,
                            org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_CLASS_LANE1, 0, 0,
                            org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_SEAT_SINK_DIRECT, -1L, -1L);
                    directCount++;
                }
                if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkIssue");
                if (sampleCaptureArmed && directCount > 0) {
                    anyDirect = true;
                    directTotal += directCount;
                }
                if (sinkTrace && directCount > 0) {
                    traceDirectRuns++;
                    traceDirectCommands += directCount;
                    traceDrawCalls += directCount;
                }
            }
            index = end;
        }
        if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.beginUnclassified("tdsSinkEpilogue");
        if (commandCount > 0) {
            ShadowVertexCensus.noteSinkDraw(kind.isShadow(), commandCount, vertexSum);
        }
        if (sinkTrace) {
            Lane1SinkTrace.noteSink(this.frameId, TerrainDrawStage.layerOf(kind),
                    traceStagedRuns, traceStagedCommands, traceDrawIndirectCalls,
                    traceDirectRuns, traceDirectCommands, traceDrawCalls);
        }
        if (sampleCaptureArmed) {
            String mode = anyIndirect && anyDirect ? "mixed" : anyIndirect ? "indirect" : "direct";
            System.out.println("[Facet] FACET_INDIRECT_READBACK_SUMMARY mode=" + mode
                    + " staged=" + stagedTotal + " mismatches=" + stagedMismatches
                    + " direct=" + directTotal + " kind=" + kind);
        }
        if (sinkBrackets) org.soutalab.facet.vulkan.FramePassTimings.endUnclassified("tdsSinkEpilogue");
    }

    /**
     * #1494 sink fix: stages a run's packed commands into indirect records,
     * compacting out the zero-vertex commands (packed indexCount == 0).
     * Returns how many records were staged; the staged records occupy the
     * first {@code returned * 5} words of {@code stage}, in the run's
     * original order. Pure (the production staging path in
     * {@link #sinkDraw} calls exactly this), contract tested by
     * Discrim1494SinkFixContractTest.
     */
    static int compactIndirectStage(int[] packed, int index, int count, int[] stage) {
        return compactIndirectStage(packed, index, count, stage, null);
    }

    /**
     * As {@link #compactIndirectStage(int[], int, int, int[])}, optionally
     * accumulating the run peak and vertex sum in the same pass:
     * {@code peakAndVertexSum[0]} takes the max indexCount seen (preset by
     * the caller, widened to long) and {@code peakAndVertexSum[1]} the
     * running sum of every indexCount in the range, zero-vertex commands
     * included (they add 0 and never raise a non-negative peak) - exactly
     * the totals a separate scan over {@code packed[index, index + count)}
     * produced. Pass {@code null} when the caller already scanned a wider
     * range (a run with a direct remainder). Pure; contract tested by
     * SinkStageTotalsFoldContractTest.
     */
    static int compactIndirectStage(int[] packed, int index, int count, int[] stage,
                                    long[] peakAndVertexSum) {
        int staged = 0;
        for (int i = 0; i < count; i++) {
            int command = (index + i) * 4;
            int indexCount = packed[command];
            if (peakAndVertexSum != null) {
                if (indexCount > peakAndVertexSum[0]) {
                    peakAndVertexSum[0] = indexCount;
                }
                peakAndVertexSum[1] += indexCount;
            }
            if (indexCount == 0) {
                continue;
            }
            fillIndirectRecord(stage, staged * 5, indexCount, 0,
                    packed[command + 1] * 4, packed[command + 2]);
            staged++;
        }
        return staged;
    }

    /**
     * #1494 sink fix instrument: the packed index of the first command in
     * {@code packed[index, index + count)} that carries vertices, or -1
     * when the whole range is zero-vertex. Pure.
     */
    static int firstNonZeroCommand(int[] packed, int index, int count) {
        for (int i = 0; i < count; i++) {
            if (packed[(index + i) * 4] != 0) {
                return index + i;
            }
        }
        return -1;
    }

    /**
     * #1494 sorted fix instrument: the index of the first staged indirect
     * record (5-word records) whose indexCount carries vertices, or -1
     * when every staged record is zero-vertex. {@code indexCounts} reads
     * one record's indexCount word by record index, so the production
     * seat reads the mapped indirect segment with no copy and this
     * decision stays device-free testable. Pure.
     */
    static int firstNonZeroStagedRecord(java.util.function.IntUnaryOperator indexCounts, int count) {
        for (int i = 0; i < count; i++) {
            if (indexCounts.applyAsInt(i) != 0) {
                return i;
            }
        }
        return -1;
    }

    /** One VkDrawIndexedIndirectCommand record (5 words) into a heap scratch. */
    static void fillIndirectRecord(int[] dst, int off, int indexCount, int firstIndex,
                                   int vertexOffset, int firstInstance) {
        dst[off] = indexCount;
        dst[off + 1] = 1;
        dst[off + 2] = firstIndex;
        dst[off + 3] = vertexOffset;
        dst[off + 4] = firstInstance;
    }

    /** One sorted quad (6 indices); winding flips between general/axis streams. */
    static void fillSortedQuad(short[] dst, int off, int v, boolean general) {
        dst[off] = (short) v;
        dst[off + 1] = (short) (v + 1);
        dst[off + 2] = (short) (v + 2);
        if (general) {
            dst[off + 3] = (short) v;
            dst[off + 4] = (short) (v + 2);
            dst[off + 5] = (short) (v + 3);
        } else {
            dst[off + 3] = (short) (v + 2);
            dst[off + 4] = (short) (v + 1);
            dst[off + 5] = (short) (v + 3);
        }
    }

    private boolean facet$stageCoalescedTranslucent(
            int slot, boolean general, int[] packed, int index, int end, int indirectBase,
            MemorySegment indirectSeg, MemorySegment sortedSeg) {
        int idxCursor = sortedIndexCursor[slot];
        int startIdxCursor = idxCursor;
        int cmdCursor = indirectBase;
        long vSum = 0L;
        int k = index;
        while (k < end) {
            int sectionSlot = packed[k * 4 + 2];
            int gEnd = k + 1;
            int firstQ0 = packed[k * 4 + 1];
            int qCount0 = packed[k * 4] / 6;
            int minQuad = firstQ0;
            int maxQuadEnd = firstQ0 + qCount0;
            int totalQuads = qCount0;
            while (gEnd < end && packed[gEnd * 4 + 2] == sectionSlot) {
                int qCount = packed[gEnd * 4] / 6;
                int firstQ = packed[gEnd * 4 + 1];
                if (firstQ < minQuad) minQuad = firstQ;
                if (firstQ + qCount > maxQuadEnd) maxQuadEnd = firstQ + qCount;
                totalQuads += qCount;
                gEnd++;
            }
            int span = maxQuadEnd - minQuad;
            int totalIndices = totalQuads * 6;
            if (totalIndices == 0) {
                // #1494 sorted fix: a group whose commands carry no
                // vertices at all stages no indirect record, so no
                // zero-vertex draw is issued on the sorted translucent
                // path either (same suppression as PR #2091's compacted
                // staging and direct remainder). The group contributes
                // no sorted indices, so neither cursor advances.
                k = gEnd;
                continue;
            }
            if (span > 16_383 || idxCursor + totalIndices > SORTED_INDEX_MAX_INDICES
                    || cmdCursor >= MAX_INDIRECT_COMMANDS) {
                // Nothing has been copied into the mapped segments yet, so
                // the caller's fallback staging starts from a clean slate
                // (previously partial setAtIndex writes were overwritten).
                return false;
            }
            int scratchIdx = idxCursor - startIdxCursor;
            if (tdsSortedScratch.length < scratchIdx + totalIndices) {
                // Earlier groups of this pass are already in the scratch: growing keeps them.
                tdsSortedScratch = java.util.Arrays.copyOf(tdsSortedScratch,
                        Math.max(scratchIdx + totalIndices, tdsSortedScratch.length * 2));
            }
            int cmdWords = (cmdCursor - indirectBase + 1) * 5;
            if (tdsIndirectScratch.length < cmdWords) {
                tdsIndirectScratch = java.util.Arrays.copyOf(tdsIndirectScratch,
                        Math.max(cmdWords, tdsIndirectScratch.length * 2));
            }
            int firstIndex = idxCursor;
            for (int c = k; c < gEnd; c++) {
                int qCount = packed[c * 4] / 6;
                int relBase = packed[c * 4 + 1] - minQuad;
                for (int q = 0; q < qCount; q++) {
                    fillSortedQuad(tdsSortedScratch, idxCursor - startIdxCursor,
                            (relBase + q) * 4, general);
                    idxCursor += 6;
                }
            }
            fillIndirectRecord(tdsIndirectScratch, (cmdCursor - indirectBase) * 5,
                    totalIndices, firstIndex, minQuad * 4, sectionSlot);
            cmdCursor++;
            vSum += totalIndices;
            k = gEnd;
        }
        MemorySegment.copy(tdsSortedScratch, 0, sortedSeg, ValueLayout.JAVA_SHORT,
                (long) startIdxCursor * Short.BYTES, idxCursor - startIdxCursor);
        MemorySegment.copy(tdsIndirectScratch, 0, indirectSeg, ValueLayout.JAVA_INT,
                (long) indirectBase * COMMAND_STRIDE, (cmdCursor - indirectBase) * 5);
        sortedIndexCursor[slot] = idxCursor;
        coalescedCmdCount = cmdCursor - indirectBase;
        coalescedVertexSum = vSum;
        return true;
    }

    /**
     * R-125 sampling instrument Part B: reads one staged run back out of the frame
     * slot's indirect buffer - the buffer's actual contents, not the array they were
     * staged from - and compares every record against the packed command's transform
     * ({@link SampledTexelCapture#expectedStaged}). Commands whose descriptor slot
     * names a watched section are dumped individually with both forms; the return is
     * the run's mismatch count.
     */
    private int readBackStagedRun(MemorySegment segment, int base, int count, int[] packed,
                                  int index, boolean general, TerrainPassKind kind,
                                  Map<Integer, int[]> watchedBySlot) {
        int words = COMMAND_STRIDE / Integer.BYTES;
        int[] staged = new int[count * words];
        for (int i = 0; i < count; i++) {
            long offset = (long) (base + i) * COMMAND_STRIDE;
            for (int w = 0; w < words; w++) {
                staged[i * words + w] = segment.get(ValueLayout.JAVA_INT, offset + (long) w * 4L);
            }
        }
        int mismatches = 0;
        for (int i = 0; i < count; i++) {
            int command = (index + i) * 4;
            boolean match = SampledTexelCapture.stagedMatches(staged, i * words,
                    packed[command], packed[command + 1], packed[command + 2]);
            if (!match) {
                mismatches++;
            }
            int[] coords = watchedBySlot.get(packed[command + 2]);
            if (coords != null) {
                int[] expected = SampledTexelCapture.expectedStaged(
                        packed[command], packed[command + 1], packed[command + 2]);
                int word = i * words;
                System.out.println("[Facet] FACET_INDIRECT_READBACK section=("
                        + coords[0] + ',' + coords[1] + ',' + coords[2] + ')'
                        + " stream=" + (general ? "general" : "axis")
                        + " kind=" + kind
                        + " staged=(" + staged[word] + ',' + staged[word + 1] + ',' + staged[word + 2]
                        + ',' + staged[word + 3] + ',' + staged[word + 4] + ')'
                        + " expected=(" + expected[0] + ',' + expected[1] + ',' + expected[2]
                        + ',' + expected[3] + ',' + expected[4] + ')'
                        + " match=" + match);
            }
        }
        return mismatches;
    }

    static int indirectBatchSize(int remaining, int maxDrawCount) {
        return Integer.compareUnsigned(remaining, maxDrawCount) <= 0 ? remaining : maxDrawCount;
    }

    /**
     * Re-resolves the gpuCull / hiZ defaults against the live pack state
     * (B-2, bug-scout2-2026-12-06). The frontend is built once and reused
     * across worlds, but the pack axis it resolved at construction is
     * session-mutable: the pack screen can activate or deactivate a pack
     * mid-session, and before this seat existed the unspecified switches
     * kept the construction-time answer for the frontend's whole life -
     * the conditional default never took effect in the session it was
     * flipped in. Called at the head of both frame entries (the vanilla
     * path's prepareFrame and the pack path's supplyFrameDescriptors,
     * whose frames never reach prepareFrame), so a transition is followed
     * within one frame of the first frame recorded under the new state.
     *
     * @return true when the live switch pair changed
     */
    public synchronized boolean facet$refreshPackDefaults() {
        return facet$applyPackActive(ShaderPackRuntime.builtInPackActive());
    }

    /**
     * Applies one pack-active snapshot to the live switches. Only the
     * unspecified switches move: an explicit property captured at
     * construction keeps winning in either direction, and the integrated
     * retreat outranks the pack axis at every re-resolution, exactly as at
     * construction. Turning the cull on lazily creates the staging the
     * constructor skipped while it was off and forces a descriptor
     * re-stage, so the first armed frame uploads ranges and face counts
     * instead of reading the null staging of the off state. The Hi-Z
     * pyramid was built (or not) under the old pair, so its validity is
     * dropped and the next frames rebuild it under the new one.
     */
    synchronized boolean facet$applyPackActive(boolean packActive) {
        if (packActive == this.packActiveAtResolution) {
            return false;
        }
        this.packActiveAtResolution = packActive;
        boolean[] resolved = facet$resolvePackDefaults(gpuCullExplicit, hiZExplicit,
                resolutionDeviceType, resolutionVendorId, packActive);
        if (resolved[0] == this.gpuCull && resolved[1] == this.hiZ) {
            return false;
        }
        this.gpuCull = resolved[0];
        this.hiZ = resolved[1];
        this.computeQueue = resolved[0] && supportsCompute(context);
        if (canCull()) {
            ensureCullStaging();
        }
        this.hiZValid = false;
        return true;
    }

    /** Creates the cull staging skipped at construction while the cull defaulted off. */
    private void ensureCullStaging() {
        if (this.rangesStaging == null) {
            this.rangesStaging = MemorySegment.ofBuffer(
                    java.nio.ByteBuffer.allocateDirect((int) RANGES_BYTES));
        }
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            if (this.frameRanges[slot] == null) {
                this.frameRanges[slot] = new GpuOrHostBuffer(context, RANGES_BYTES,
                        VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, cullStagingDeviceLocal);
            }
        }
        // Force every frame slot to perform a full sync into the newly allocated range/face buffers.
        invalidateSlotSync();
    }

    private boolean canCull() {
        return this.gpuCull && computeQueue && context.drawIndirectCountEnabled() && context.multiDrawIndirectEnabled()
                && context.drawIndirectFirstInstanceEnabled()
                && Integer.compareUnsigned(context.maxDrawIndirectCount(), MAX_SECTIONS) >= 0;
    }

    private static boolean supportsCompute(VulkanContext context) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            IntBuffer count = stack.mallocInt(1);
            VK10.vkGetPhysicalDeviceQueueFamilyProperties(context.physicalDevice(), count, null);
            VkQueueFamilyProperties.Buffer families = VkQueueFamilyProperties.malloc(count.get(0), stack);
            VK10.vkGetPhysicalDeviceQueueFamilyProperties(context.physicalDevice(), count, families);
            return (families.get(context.queueFamilyIndex()).queueFlags() & VK10.VK_QUEUE_COMPUTE_BIT) != 0;
        }
    }

    // D-4: per-thread cache of reinterpreted mapped segments, keyed by
    // (address, bytes). The key must be the address, not the buffer object:
    // L6 (PERF-SCOUT5 D-4): each VulkanHostBuffer caches its own persistently-mapped MemorySegment
    // and invalidates it on growth or deletion, avoiding per-call MemorySegment allocation,
    // ThreadLocal lookups, and fixed-size ring-buffer thrashing across multi-slot frame buffers.
    private static MemorySegment mapped(VulkanHostBuffer buffer, long bytes) {
        return buffer.mappedSegment(bytes);
    }

    /** Callers must have checked {@code isHostMapped()} first (device-local buffers have no mapping). */
    private static MemorySegment mapped(GpuOrHostBuffer buffer, long bytes) {
        return buffer.mappedSegment(bytes);
    }

    /**
     * Updates the frontend's descriptor-table high-water mark and index-buffer capacities in O(1)
     * from the store's persistent stable slot table. Actual per-slot GPU buffer writes happen
     * incrementally in {@link #uploadFrameDescriptors(int)} for only the slots mutated since that
     * frame slot last synced.
     */
    private void stageDescriptors() {
        if (descStore != store) {
            invalidateSlotSync();
            descStore = store;
        }
        // Monitor shrink (RESIDUAL-1001 section 4-B): while the store's mutation
        // sequence stands at the value this method last synced, descCount and the
        // index-buffer capacities already hold that sequence's values - the store
        // bumps the sequence on every change to them, so an unchanged sequence
        // (read lock-free; the field is volatile) proves the synchronized block
        // below would re-read identical values. A mutation still in flight has
        // not bumped yet, so skipping linearizes this call before it; the next
        // call after its bump syncs. This drops one store-monitor round trip
        // from every prepareFrame / supplyFrameDescriptors in steady state,
        // where the sequence stands for long stretches.
        if (stagedStoreSeq == store.slotMutationSeqVolatile()) {
            return;
        }
        long stageStoreWaitBegin = supplyTiming ? System.nanoTime() : 0L;
        synchronized (store) {
            long stageStoreAcquired = supplyStoreAcquired(stageStoreWaitBegin);
            descCount = store.slotHighWater();
            if (rangesStaging != null) {
                axisIndices.ensureCapacity(store.maxAxisLayerQuads());
                generalIndices.ensureCapacity(store.maxGeneralLayerQuads());
            }
            stagedStoreSeq = store.slotMutationSeq();
            supplyStoreWorkEnd(stageStoreAcquired);
        }
    }

    /**
     * Supplies one seat slot's descriptor snapshot with the current residency: updates the
     * high-water mark and incrementally uploads only the slots mutated since this frame slot
     * last synced. Calling this every frame is O(1) when residency is unchanged and O(k) for
     * k changed sections.
     */
    public void supplyFrameDescriptors(int seatSlot) {
        // C-10 (q-facet-v040-0606): the entry wait for this frontend's monitor is part of
        // what the split measures, so the timing starts here, outside the synchronized body.
        // While the measurement family is off the call is the plain body with one branch.
        if (!org.soutalab.facet.vulkan.BackendCallCounters.enabled()) {
            supplyFrameDescriptorsBody(seatSlot, 0L);
            return;
        }
        supplyFrameDescriptorsBody(seatSlot, System.nanoTime());
    }

    private synchronized void supplyFrameDescriptorsBody(int seatSlot, long timingBegin) {
        long acquired = timingBegin == 0L ? 0L : System.nanoTime();
        supplyTiming = timingBegin != 0L;
        supplyStoreWaitNanos = 0L;
        supplyStoreWorkNanos = 0L;
        try {
            facet$refreshPackDefaults();
            int slot = Math.floorMod(seatSlot, FRAME_SLOTS);
            stageDescriptors();
            uploadFrameDescriptors(slot);
        } finally {
            if (timingBegin != 0L) {
                org.soutalab.facet.vulkan.BackendCallCounters.noteSupplyFrame(
                        System.nanoTime() - timingBegin, acquired - timingBegin,
                        supplyStoreWaitNanos, supplyStoreWorkNanos);
            }
            supplyTiming = false;
        }
    }

    /** Files one timed store-monitor entry: returns the acquisition stamp, or 0 untimed. */
    private long supplyStoreAcquired(long waitBegin) {
        if (!supplyTiming) {
            return 0L;
        }
        long now = System.nanoTime();
        supplyStoreWaitNanos += now - waitBegin;
        return now;
    }

    /** Closes a store-monitor segment opened by {@link #supplyStoreAcquired(long)}. */
    private void supplyStoreWorkEnd(long acquired) {
        if (supplyTiming && acquired != 0L) {
            supplyStoreWorkNanos += System.nanoTime() - acquired;
        }
    }

    /**
     * Brings the slot's tables to one version of the store and fixes the frame's main passes to it, so a section the
     * game thread replaces while this frame is recorded shows up whole in the next one. The pack path supplies its own
     * tables per pass and keeps reading the store.
     *
     * @param culled whether the GPU cull runs, which also reads the region and face-count tables
     * @return the store generation the slot's tables hold
     */
    long fixFrameTerrain(int slot, boolean culled) {
        // Most of the work happens before the store is held; inside, only what landed in between is left.
        uploadFrameDescriptors(slot);
        TerrainSectionStore.SlotView view;
        synchronized (store) {
            uploadFrameDescriptors(slot);
            if (culled) {
                syncRegionRecords(slot);
                // A-9: the main cull's run split reads the same per-section face counts
                // the shadow cull uploads for itself; incrementally sync dirty slots only.
                syncFaceCounts(slot, cullFaceCounts[slot], syncedCullFaceSeq);
            }
            view = store.snapshotSlotView();
        }
        if (!lastViewWasPack) {
            world.setFrameView(view);
            frameViewSlot = slot;
        }
        if (hiZPyramidStoreGeneration >= 0L && hiZPyramidStoreGeneration != view.generation) {
            // Same rule as facet$shouldGuardTemporalHiZ, for a section that landed after prepareFrame asked.
            hiZValid = false;
        }
        return view.generation;
    }

    private void uploadFrameDescriptors(int slot) {
        if (descStore != store) {
            invalidateSlotSync();
            descStore = store;
        }
        // Monitor shrink (RESIDUAL-1001 section 4-B): the locked path below early-
        // returns when this slot already synced the store's current mutation
        // sequence, and descCount already holds that sequence's high-water (the
        // sequence fixes the value - every store mutation bumps it). So when the
        // lock-free volatile read shows the sequence unchanged, the monitor round
        // trip is skipped entirely; the semantics are the locked early return's,
        // linearized before any mutation whose bump has not landed yet.
        if (syncedDescSeq[slot] == store.slotMutationSeqVolatile()) {
            return;
        }
        long currentSeq;
        int highWater;
        int delta;
        long uploadStoreWaitBegin = supplyTiming ? System.nanoTime() : 0L;
        synchronized (store) {
            long uploadStoreAcquired = supplyStoreAcquired(uploadStoreWaitBegin);
            currentSeq = store.slotMutationSeq();
            highWater = store.slotHighWater();
            descCount = highWater;
            if (syncedDescSeq[slot] == currentSeq) {
                supplyStoreWorkEnd(uploadStoreAcquired);
                return;
            }
            delta = store.collectDirtySlots(syncedDescSeq[slot], dirtySlotScratch);
            if (delta > 0) {
                int token = ++dirtySlotVisitToken;
                if (token == 0) {
                    java.util.Arrays.fill(dirtySlotVisit, 0);
                    token = ++dirtySlotVisitToken;
                }
                for (int i = 0; i < delta; i++) {
                    int s = dirtySlotScratch[i];
                    if (s < 0 || s >= MAX_SECTIONS || dirtySlotVisit[s] == token) {
                        continue;
                    }
                    dirtySlotVisit[s] = token;
                    store.writeSlotDescriptorAndRanges(s, descStaging, rangesStaging);
                    long descOff = (long) s * org.soutalab.facet.core.geometry.SectionDesc.BYTE_SIZE;
                    frameDescs[slot].write(descOff, descStaging.address() + descOff,
                            org.soutalab.facet.core.geometry.SectionDesc.BYTE_SIZE);
                    if (rangesStaging != null && frameRanges[slot] != null) {
                        long rangeOff = (long) s * 48L;
                        frameRanges[slot].write(rangeOff, rangesStaging.address() + rangeOff, 48L);
                    }
                    stagedSectionKeys[s] = store.slotOcclusionKey(s);
                }
                stagedKeysSeq = currentSeq;
            } else if (delta < 0) {
                int count = store.writeAllSlotDescriptorsAndRanges(descStaging, rangesStaging, stagedSectionKeys);
                if (count > 0) {
                    long descBytes = (long) count * org.soutalab.facet.core.geometry.SectionDesc.BYTE_SIZE;
                    frameDescs[slot].write(0L, descStaging.address(), descBytes);
                    if (rangesStaging != null && frameRanges[slot] != null) {
                        frameRanges[slot].write(0L, rangesStaging.address(), (long) count * 48L);
                    }
                }
                stagedKeysSeq = currentSeq;
            }
            supplyStoreWorkEnd(uploadStoreAcquired);
        }
        if (axisSpace instanceof DeviceLocalSlabSpace || !frameDescs[slot].isHostMapped()) {
            // Ensure batched vkCmdCopyBuffer uploads into DEVICE_LOCAL terrain slabs and
            // descriptor/range snapshots land before this frame's cull/draw reads them.
            // This method also runs from recordDraw after dynamic rendering has begun.
            // Keep late copies ahead of the draw but outside its rendering scope.
            if (!FrameCoordinator.frameBufferOpenAny() || VulkanContext.UNIFIED_TRANSFER_PRELUDE) {
                context.flushTerrainUploadsDuringRendering();
            }
        }
        syncedDescSeq[slot] = currentSeq;
        syncRegionRecords(slot);
    }

    /**
     * Step 6: records the two-stage main cull inside {@code recordCullDispatch} - stage 1
     * ({@link Lane1Shaders#REGION_CULL_COMPUTE}) frustum-tests the region blocks against
     * the frame's region record table and compacts the survivors, growing the indirect
     * dispatch args by four workgroups per surviving block; stage 2
     * ({@link Lane1Shaders#CULL_COMPUTE_TWO_STAGE}) then runs the flat section cull's body
     * over the survivors only, via {@code vkCmdDispatchIndirect}. The caller has already
     * zero-filled the survivor list and the args and barriered both for compute access;
     * the stage boundary below makes stage 1's writes visible to stage 2's reads and to
     * the indirect dispatch. The emitted command set is the flat cull's set (stage 2's
     * per-section tests are the flat program's own), so TP-3 conservativeness rests on the
     * region AABB test being the PR-4 pre-test's formula, which never culls a block holding
     * a frustum-visible section.
     */
    private void recordTwoStageCullDispatch(VkCommandBuffer commandBuffer, MemoryStack stack,
                                            int slot, HiZImage source, long commands,
                                            long counters, long visibleBits, int descCount) {
        if (!regionCullSetWritten[slot]) {
            long regionSet = regionCullProgram.sets[slot];
            VkWriteDescriptorSet.Buffer regionWrites = VkWriteDescriptorSet.calloc(3, stack);
            regionWrites.put(0, bufferWrite(stack, regionSet, 0, cullRegionRecords[slot].buffer(),
                    RegionSlotAllocator.TABLE_BYTES));
            regionWrites.put(1, bufferWrite(stack, regionSet, 1, cullSurvivors[slot].buffer(),
                    SURVIVOR_BYTES));
            regionWrites.put(2, bufferWrite(stack, regionSet, 2, cullDispatchArgs[slot].buffer(),
                    DISPATCH_ARGS_BYTES));
            VK10.vkUpdateDescriptorSets(context.device(), regionWrites, null);
            regionCullSetWritten[slot] = true;
        }
        regionCullProgram.bind(commandBuffer, slot, stack);
        ByteBuffer regionPush = stack.malloc(PUSH_BYTES);
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            for (int component = 0; component < 4; component++) {
                regionPush.putFloat(frustum.coefficient(plane, component));
            }
        }
        regionPush.putInt(cameraSection.x()).putInt(cameraSection.y()).putInt(cameraSection.z())
                .putInt(RegionSlotAllocator.MAX_BLOCKS);
        regionPush.putFloat(cameraSection.fracX()).putFloat(cameraSection.fracY())
                .putFloat(cameraSection.fracZ());
        regionPush.putInt(store.regionOverflowSections()).flip();
        VK10.vkCmdPushConstants(commandBuffer, regionCullProgram.layout,
                VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, regionPush);
        VK10.vkCmdDispatch(commandBuffer, REGION_CULL_GROUPS, 1, 1);

        VkBufferMemoryBarrier2.Buffer stageBoundary = VkBufferMemoryBarrier2.calloc(2, stack);
        bufferBarrier2(stageBoundary.get(0), cullSurvivors[slot].buffer(), SURVIVOR_BYTES,
                VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_READ_BIT);
        bufferBarrier2(stageBoundary.get(1), cullDispatchArgs[slot].buffer(), DISPATCH_ARGS_BYTES,
                VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
        recordBufferBarriers2(commandBuffer, stack, stageBoundary);

        if (twoStageCullImages[slot] != source) {
            long stageSet = sectionCullProgram.sets[slot];
            VkWriteDescriptorSet.Buffer stageWrites = VkWriteDescriptorSet.calloc(12, stack);
            stageWrites.put(0, bufferWrite(stack, stageSet, 0, frameDescs[slot].buffer(), DESC_BYTES));
            stageWrites.put(1, bufferWrite(stack, stageSet, 1, commands, CULL_COMMAND_BYTES));
            stageWrites.put(2, bufferWrite(stack, stageSet, 2, counters, COUNTER_BYTES));
            imageWrite(stack, stageWrites.get(3), stageSet, 3,
                    VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, source.fullView, hiZSampler);
            stageWrites.put(4, bufferWrite(stack, stageSet, 4, frameRanges[slot].buffer(), RANGES_BYTES));
            stageWrites.put(5, uniformBufferWrite(stack, stageSet, 5, cullHiZParams[slot].buffer(),
                    HIZ_PARAMS_BYTES));
            stageWrites.put(6, bufferWrite(stack, stageSet, 6, visibleBits, SECTION_BITS_BYTES));
            stageWrites.put(7, bufferWrite(stack, stageSet, 7, cullFaceCounts[slot].buffer(),
                    FACE_COUNTS_BYTES));
            stageWrites.put(8, bufferWrite(stack, stageSet, 8, cullVisMask[slot].buffer(),
                    SECTION_BITS_BYTES));
            stageWrites.put(9, bufferWrite(stack, stageSet, 9, cullRegionRecords[slot].buffer(),
                    RegionSlotAllocator.TABLE_BYTES));
            stageWrites.put(10, bufferWrite(stack, stageSet, 10, cullSurvivors[slot].buffer(),
                    SURVIVOR_BYTES));
            stageWrites.put(11, bufferWrite(stack, stageSet, 11, clusterBoundsBuffer.buffer(),
                    CLUSTER_BOUNDS_BYTES));
            VK10.vkUpdateDescriptorSets(context.device(), stageWrites, null);
            source.retain();
            if (twoStageCullImages[slot] != null) {
                twoStageCullImages[slot].release();
            }
            twoStageCullImages[slot] = source;
        }
        sectionCullProgram.bind(commandBuffer, slot, stack);
        ByteBuffer stagePush = stack.malloc(PUSH_BYTES);
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            for (int component = 0; component < 4; component++) {
                stagePush.putFloat(frustum.coefficient(plane, component));
            }
        }
        stagePush.putInt(cameraSection.x()).putInt(cameraSection.y()).putInt(cameraSection.z())
                .putInt(descCount);
        stagePush.putFloat(cameraSection.fracX()).putFloat(cameraSection.fracY())
                .putFloat(cameraSection.fracZ());
        stagePush.putInt(MAX_SECTIONS).flip();
        VK10.vkCmdPushConstants(commandBuffer, sectionCullProgram.layout,
                VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, stagePush);
        VK10.vkCmdDispatchIndirect(commandBuffer, cullDispatchArgs[slot].buffer(), 0L);
        // The section dispatch's group count is derived on the GPU (survivors x 4), so the
        // host-side reading reports the sentinel instead of the flat span-derived value.
        lastMainCullGroups = -1;
        totalTwoStageCullDispatches++;
    }

    /**
     * PR-4: syncs one frame slot's region record table from the store's block
     * directory, gated on the store generation (the currency the descriptor sync
     * above uses). No-op while the probe is off or the slot's table is not created
     * yet - a zeroed table reads as all-inert to the cull variants, so a dispatch
     * recorded before the first sync simply runs without the pre-test.
     */
    private void syncRegionRecords(int slot) {
        if (!LOGICAL_REGIONS || cullRegionRecords[slot] == null) {
            return;
        }
        synchronized (store) {
            long gen = store.generation();
            if (syncedRegionGen[slot] == gen) {
                return;
            }
            store.writeRegionRecords(mapped(cullRegionRecords[slot], RegionSlotAllocator.TABLE_BYTES));
            syncedRegionGen[slot] = gen;
        }
    }

    /** PR-4 A/B reading: workgroups of the most recent main cull dispatch (-1 when the two-stage cull derived it on the GPU). */
    public int lastMainCullDispatchGroups() {
        return lastMainCullGroups;
    }

    /** Step 6 A/B reading: cumulative two-stage main cull dispatches. */
    public long totalTwoStageCullDispatches() {
        return totalTwoStageCullDispatches;
    }

    /** PR-4 A/B reading: workgroups of the most recent shadow cull dispatch. */
    public int lastShadowCullDispatchGroups() {
        return lastShadowCullGroups;
    }

    /** PR-4 A/B reading: cumulative main cull dispatch workgroups. */
    public long totalMainCullDispatchGroups() {
        return totalMainCullGroups;
    }

    /** PR-4 A/B reading: cumulative shadow cull dispatch workgroups. */
    public long totalShadowCullDispatchGroups() {
        return totalShadowCullGroups;
    }

    /** Lazily syncs only dirty slots' face counts into a GPU-cull face-count buffer (zero cost when GPU cull is off). */
    private void syncFaceCounts(int slot, VulkanHostBuffer targetBuffer, long[] syncedSeqArray) {
        synchronized (store) {
            long currentSeq = store.slotMutationSeq();
            if (syncedSeqArray[slot] == currentSeq) {
                return;
            }
            MemorySegment faceCounts = mapped(targetBuffer, FACE_COUNTS_BYTES);
            int delta = store.collectDirtySlots(syncedSeqArray[slot], dirtySlotScratch);
            if (delta > 0) {
                int token = ++dirtySlotVisitToken;
                if (token == 0) {
                    java.util.Arrays.fill(dirtySlotVisit, 0);
                    token = ++dirtySlotVisitToken;
                }
                for (int i = 0; i < delta; i++) {
                    int s = dirtySlotScratch[i];
                    if (s < 0 || s >= MAX_SECTIONS || dirtySlotVisit[s] == token) {
                        continue;
                    }
                    dirtySlotVisit[s] = token;
                    store.writeSlotFaceCounts(s, faceCounts);
                }
            } else if (delta < 0) {
                store.writeAllSlotFaceCounts(faceCounts);
            }
            syncedSeqArray[slot] = currentSeq;
        }
    }

    /**
     * Records the main-view cull outside rendering, before the terrain passes in this command
     * buffer. The caller has acquired the scheduler slot for recording.
     */
    /**
     * #1494 K22 fill seat: zero-fills the armed capture buffers (sampled-texel,
     * vertex-light, fragment-light and the K21 per-draw fragment capture) once
     * per frame and barriers each fill ahead of the shader stages that append
     * to the buffer. This must be recorded outside any render pass instance:
     * vkCmdFillBuffer is illegal inside one (VUID-vkCmdFillBuffer-renderpass;
     * the K21 run's in-pass fills fired exactly that error 20 times, so the
     * reset was never guaranteed). The caller is recordCullDispatch, which the
     * backend records once per frame into the frame command buffer ahead of
     * the first terrain pass, with no pass open. The per-frame gate lives here
     * (not in the caller) so the reset still lands on frames where the cull
     * dispatch itself disarms to the CPU fallback below.
     */
    private void recordCaptureFills(VkCommandBuffer commandBuffer) {
        if (sampleCaptureArmed && this.frameId != sampleCaptureFillFrame) {
            // R-125 sampling instrument Part A: the capture buffer is zero-filled once
            // per frame, ahead of the frame's first terrain pass, so the drain at the
            // census' print seat reads exactly one frame's fragments (stream word 0 =
            // unwritten). The barrier orders the fill before the fragment writes.
            sampleCaptureFillFrame = this.frameId;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK10.vkCmdFillBuffer(commandBuffer, sampleCaptureBuffer.buffer(), 0L,
                        SampledTexelCapture.BUFFER_BYTES, 0);
                VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
                bufferBarrier(barrier.get(0), sampleCaptureBuffer.buffer(),
                        SampledTexelCapture.BUFFER_BYTES, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
                VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, barrier, null);
                org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
            }
        }
        if (vertexCaptureArmed && this.frameId != vertexCaptureFillFrame) {
            vertexCaptureFillFrame = this.frameId;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK10.vkCmdFillBuffer(commandBuffer, vertexCaptureBuffer.buffer(), 0L,
                        VertexLightCapture.BUFFER_BYTES, 0);
                VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
                bufferBarrier(barrier.get(0), vertexCaptureBuffer.buffer(),
                        VertexLightCapture.BUFFER_BYTES, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
                VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT, 0, null, barrier, null);
                org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
            }
        }
        if (fragmentCaptureArmed && this.frameId != fragmentCaptureFillFrame) {
            fragmentCaptureFillFrame = this.frameId;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK10.vkCmdFillBuffer(commandBuffer, fragmentCaptureBuffer.buffer(), 0L,
                        FragmentLightCapture.BUFFER_BYTES, 0);
                VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
                bufferBarrier(barrier.get(0), fragmentCaptureBuffer.buffer(),
                        FragmentLightCapture.BUFFER_BYTES, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
                VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, barrier, null);
                org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
            }
        }
        if (k21CaptureArmed && this.frameId != k21CaptureFillFrame) {
            k21CaptureFillFrame = this.frameId;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VK10.vkCmdFillBuffer(commandBuffer, k21CaptureBuffer.buffer(), 0L,
                        K21FragmentCapture.BUFFER_BYTES, 0);
                VkBufferMemoryBarrier.Buffer barrier = VkBufferMemoryBarrier.calloc(1, stack);
                bufferBarrier(barrier.get(0), k21CaptureBuffer.buffer(),
                        K21FragmentCapture.BUFFER_BYTES, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
                VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, barrier, null);
                org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
            }
        }
    }

    public synchronized void recordCullDispatch(VkCommandBuffer commandBuffer, int frameSlot) {
        // #1494 K22: the capture-family zero-fills record at this seat, before
        // any guard below can return - this dispatch is recorded once per frame
        // ahead of the first terrain pass and outside any render pass, which is
        // the only legal seat for vkCmdFillBuffer (see recordCaptureFills).
        recordCaptureFills(commandBuffer);
        // A-9: the run split can emit up to MAX_AXIS_RUNS_PER_SECTION commands
        // per section into each axis region; if the device's indirect-count
        // limit cannot draw them all, the tail runs would silently not draw,
        // so the GPU path disarms and the CPU emission (which has no such
        // limit) takes the pass - the same guard the shadow dispatch lives by.
        if (!canCull() || frustum == null || descStore != store || descCount == 0
                || descCount * MAX_AXIS_RUNS_PER_SECTION > maxAxisIndirectCount()) {
            drawStage.disarmIndirect();
            if (!lastViewWasPack) {
                fixFrameTerrain(Math.floorMod(frameSlot, FRAME_SLOTS), false);
            }
            return;
        }
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        // #1494 K20c: poll/reset the sink occlusion query here, outside
        // dynamic rendering, before this frame's draws are recorded.
        k20Occlusion.pollAndReset(commandBuffer);
        if (drawStage.indirectArmed(frameId) && indirectSlot == slot
                && indirectCommandBuffer == commandBuffer.address()) {
            return;
        }
        // R-125 discriminator instrument 2 (GPU path): read the previous dispatch's
        // commands for this slot back before this frame's recording overwrites them. The
        // slot was acquired only after the scheduler waited for its previous submission,
        // so the host-visible buffers hold completed results here. Captured on the first
        // dispatch into the slot and again whenever residency changes (the descriptor
        // order the commands' slot indices name is the current store's; in the static
        // residency the discriminator runs under, the two coincide).
        if (org.soutalab.facet.vulkan.SectionQuadCensus.hasWatchedSections()
                && cullRecorded[slot] && cullCommands[slot] != null && cullCounters[slot] != null
                && (!cullCaptured[slot] || cullCaptureGeneration[slot] != store.generation())) {
            cullCaptured[slot] = true;
            cullCaptureGeneration[slot] = store.generation();
            captureIssuedCullCommands(slot);
        }
        // Everything Culling Step 2/3: zero-stall drain of the completed GPU visibility bitsets
        // from this now-reused frame slot (the scheduler already waited on its fence).
        if (cullSectionCounts[slot] > 0 && cullVisibleBits[slot] != null) {
            MemorySegment visibleBits = mapped(cullVisibleBits[slot], SECTION_BITS_BYTES);
            int gpuOccluded = OcclusionCullManager.countGpuOccludedBits(visibleBits, cullSectionCounts[slot]);
            staticCullGate.onHiZDrain(slot, gpuOccluded);
            if (cullSlotVanillaHiZ[slot]) {
                vanillaHiZGate.onVanillaHiZDrain(gpuOccluded);
                cullSlotVanillaHiZ[slot] = false;
            }
            occlusionManager.drainSectionVisibility(
                    visibleBits,
                    cullSectionKeys[slot], cullSectionCounts[slot]);
            cullSectionCounts[slot] = 0;
        }
        if (boxCullCounts[slot] > 0 && boxCullBits[slot] != null) {
            occlusionManager.drainBoxVisibility(
                    mapped(boxCullBits[slot], OcclusionCullManager.BOX_BITS_BYTES),
                    boxCullKeys[slot], boxCullCounts[slot]);
            boxCullCounts[slot] = 0;
        }
        drainCompletedShadowCullCounters(slot);
        drainCompletedClusterCullCounters(slot);
        ensureCullResources(slot);
        long generation = fixFrameTerrain(slot, true);
        uploadMainVisMask(slot, world.mainPose(), frustum);

        boolean hiZActive = this.hiZ && hiZValid && hasPrevView
                && pyramid != null && pyramid.built && prevCameraSection != null;
        MemorySegment hiZParams = mapped(cullHiZParams[slot], HIZ_PARAMS_BYTES);
        for (int i = 0; i < 16; i++) {
            hiZParams.set(ValueLayout.JAVA_FLOAT, (long) i * 4L, hiZActive ? prevViewProj[i] : 0.0f);
        }
        if (hiZActive) {
            hiZParams.set(ValueLayout.JAVA_INT, 64L, prevCameraSection.x());
            hiZParams.set(ValueLayout.JAVA_INT, 68L, prevCameraSection.y());
            hiZParams.set(ValueLayout.JAVA_INT, 72L, prevCameraSection.z());
            hiZParams.set(ValueLayout.JAVA_INT, 76L, hiZActiveFlag(true, pyramid.yFlipped));
            hiZParams.set(ValueLayout.JAVA_FLOAT, 80L, prevCameraSection.fracX());
            hiZParams.set(ValueLayout.JAVA_FLOAT, 84L, prevCameraSection.fracY());
            hiZParams.set(ValueLayout.JAVA_FLOAT, 88L, prevCameraSection.fracZ());
            hiZParams.set(ValueLayout.JAVA_FLOAT, 92L, (float) Math.max(0, pyramid.levels - 1));
            hiZParams.set(ValueLayout.JAVA_FLOAT, 96L, (float) pyramid.width);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 100L, (float) pyramid.height);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 104L, 1.0f / Math.max(1, pyramid.width));
            hiZParams.set(ValueLayout.JAVA_FLOAT, 108L, 1.0f / Math.max(1, pyramid.height));
        } else {
            hiZParams.set(ValueLayout.JAVA_INT, 64L, 0);
            hiZParams.set(ValueLayout.JAVA_INT, 68L, 0);
            hiZParams.set(ValueLayout.JAVA_INT, 72L, 0);
            hiZParams.set(ValueLayout.JAVA_INT, 76L, 0);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 80L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 84L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 88L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 92L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 96L, 1.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 100L, 1.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 104L, 1.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 108L, 1.0f);
        }
        hiZParams.set(ValueLayout.JAVA_FLOAT, 112L, fogTupleValid ? Float.intBitsToFloat(lastFogTuple[6]) : 0.0f);
        hiZParams.set(ValueLayout.JAVA_FLOAT, 116L, fogTupleValid ? (float) lastFogTuple[8] : 0.0f);
        hiZParams.set(ValueLayout.JAVA_FLOAT, 120L, fogTupleValid ? (float) lastFogTuple[4] : 0.0f);
        hiZParams.set(ValueLayout.JAVA_FLOAT, 124L, 0.0f);
        if (hiZActive) {
            System.arraycopy(stagedSectionKeys, 0, cullSectionKeys[slot], 0, descCount);
            cullSectionCounts[slot] = descCount;
            cullSlotVanillaHiZ[slot] = !lastViewWasPack;
        } else {
            cullSectionCounts[slot] = 0;
            cullSlotVanillaHiZ[slot] = false;
        }
        int boxCount = hiZActive ? occlusionManager.stageBoxQueries(
                mapped(boxCullQueries[slot], OcclusionCullManager.BOX_BUFFER_BYTES),
                boxCullKeys[slot], prevCamX, prevCamY, prevCamZ) : 0;
        boxCullCounts[slot] = boxCount;

        boolean twoStageForGate = twoStageCullArmed();
        // The gate key carries the fogCull words exactly as written into hiZParams
        // above (112 fog-end bits = tuple[6], 116 fog mode = tuple[8], 120 fog
        // shape = tuple[4], all zero while the tuple is invalid): they are cull
        // inputs, so a fog-only change must not reuse the prior dispatch.
        if (cullRecorded[slot]
                && !org.soutalab.facet.vulkan.SectionQuadCensus.hasWatchedSections()
                && staticCullGate.canReuse(slot, generation, descCount,
                        cameraSection, frustum, twoStageForGate, hiZActive,
                        fogTupleValid,
                        fogTupleValid ? lastFogTuple[6] : 0,
                        fogTupleValid ? lastFogTuple[8] : 0,
                        fogTupleValid ? lastFogTuple[4] : 0,
                        boxCount)) {
            // Reusing the slot's already-completed indirect commands & counters on a bit-identical
            // static camera (and zero-occluded Hi-Z when Hi-Z is active). Keep feeding the adaptive
            // vanilla Hi-Z gate with 0 occluded so it can still enter backoff cleanly.
            if (hiZActive && !lastViewWasPack) {
                vanillaHiZGate.onVanillaHiZDrain(0);
            }
            cullSectionCounts[slot] = 0;
            cullSlotVanillaHiZ[slot] = false;
            // #1494 sink fix: reuse certifies the slot's completed dispatch
            // for THIS frame, so the per-frame stamp advances with the arm.
            cullRecordedFrame[slot] = frameId;
            indirectCommandBuffer = commandBuffer.address();
            indirectSlot = slot;
            drawStage.armIndirect(frameId);
            return;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            long commands = cullCommands[slot].buffer();
            long counters = cullCounters[slot].buffer();
            long visibleBits = cullVisibleBits[slot].buffer();
            VK10.vkCmdFillBuffer(commandBuffer, counters, 0, COUNTER_BYTES, 0);
            if (this.hiZ) {
                // A Hi-Z-enabled slot keeps frustum-culled sections visible, including
                // frames where the pyramid is temporarily guarded.
                VK10.vkCmdFillBuffer(commandBuffer, visibleBits, 0, SECTION_BITS_BYTES, ~0);
            }
            if (boxCount > 0) {
                VK10.vkCmdFillBuffer(commandBuffer, boxCullBits[slot].buffer(), 0,
                        OcclusionCullManager.BOX_BITS_BYTES, 0);
            }
            boolean twoStage = twoStageCullArmed();
            if (twoStage) {
                // The two-stage cull's per-frame state starts zeroed: an empty survivor
                // list and zeroed indirect args (stage 1 grows them; a frame whose region
                // cull never ran would dispatch zero section workgroups, never stale ones).
                VK10.vkCmdFillBuffer(commandBuffer, cullSurvivors[slot].buffer(), 0,
                        Integer.BYTES, 0);
                VK10.vkCmdFillBuffer(commandBuffer, cullDispatchArgs[slot].buffer(), 0,
                        DISPATCH_ARGS_BYTES, 0);
            }
            VkBufferMemoryBarrier2.Buffer reset = VkBufferMemoryBarrier2.calloc(
                    1 + (this.hiZ ? 1 : 0) + (boxCount > 0 ? 1 : 0) + (twoStage ? 2 : 0), stack);
            int resetIdx = 0;
            bufferBarrier2(reset.get(resetIdx++), counters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                    VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            if (this.hiZ) {
                bufferBarrier2(reset.get(resetIdx++), visibleBits, SECTION_BITS_BYTES,
                        VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                        VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                        VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            }
            if (boxCount > 0) {
                bufferBarrier2(reset.get(resetIdx++), boxCullBits[slot].buffer(), OcclusionCullManager.BOX_BITS_BYTES,
                        VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                        VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                        VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            }
            if (twoStage) {
                bufferBarrier2(reset.get(resetIdx++), cullSurvivors[slot].buffer(), Integer.BYTES,
                        VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                        VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                        VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
                bufferBarrier2(reset.get(resetIdx), cullDispatchArgs[slot].buffer(), DISPATCH_ARGS_BYTES,
                        VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                        VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                        VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            }
            recordBufferBarriers2(commandBuffer, stack, reset);

            if (context.hasDedicatedComputeQueue()) {
                context.facet$flushPendingHiZSeed();
            }
            HiZImage source = pyramid != null && pyramid.built ? pyramid : dummyDepth;
            if (source.computeValue != 0L) {
                waitForHiZ(source, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                        | VK10.VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT);
            }
            source.toGeneral(commandBuffer, stack);
            if (twoStage) {
                recordTwoStageCullDispatch(commandBuffer, stack, slot, source, commands, counters,
                        visibleBits, descCount);
            } else {
                if (cullImages[slot] != source) {
                    long set = cullProgram.sets[slot];
                    VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(LOGICAL_REGIONS ? 11 : 10, stack);
                    writes.put(0, bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                    writes.put(1, bufferWrite(stack, set, 1, commands, CULL_COMMAND_BYTES));
                    writes.put(2, bufferWrite(stack, set, 2, counters, COUNTER_BYTES));
                    imageWrite(stack, writes.get(3), set, 3, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                            source.fullView, hiZSampler);
                    writes.put(4, bufferWrite(stack, set, 4, frameRanges[slot].buffer(), RANGES_BYTES));
                    writes.put(5, uniformBufferWrite(stack, set, 5, cullHiZParams[slot].buffer(), HIZ_PARAMS_BYTES));
                    writes.put(6, bufferWrite(stack, set, 6, visibleBits, SECTION_BITS_BYTES));
                    writes.put(7, bufferWrite(stack, set, 7, cullFaceCounts[slot].buffer(), FACE_COUNTS_BYTES));
                    writes.put(8, bufferWrite(stack, set, 8, cullVisMask[slot].buffer(), SECTION_BITS_BYTES));
                    if (LOGICAL_REGIONS) {
                        writes.put(9, bufferWrite(stack, set, 9, cullRegionRecords[slot].buffer(),
                                RegionSlotAllocator.TABLE_BYTES));
                        writes.put(10, bufferWrite(stack, set, 10, clusterBoundsBuffer.buffer(),
                                CLUSTER_BOUNDS_BYTES));
                    } else {
                        writes.put(9, bufferWrite(stack, set, 9, clusterBoundsBuffer.buffer(),
                                CLUSTER_BOUNDS_BYTES));
                    }
                    VK10.vkUpdateDescriptorSets(context.device(), writes, null);
                    source.retain();
                    if (cullImages[slot] != null) {
                        cullImages[slot].release();
                    }
                    cullImages[slot] = source;
                }
                cullProgram.bind(commandBuffer, slot, stack);
                ByteBuffer push = stack.malloc(PUSH_BYTES);
                for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
                    for (int component = 0; component < 4; component++) {
                        push.putFloat(frustum.coefficient(plane, component));
                    }
                }
                push.putInt(cameraSection.x()).putInt(cameraSection.y()).putInt(cameraSection.z()).putInt(descCount);
                push.putFloat(cameraSection.fracX()).putFloat(cameraSection.fracY()).putFloat(cameraSection.fracZ());
                push.putInt(MAX_SECTIONS).flip();
                VK10.vkCmdPushConstants(commandBuffer, cullProgram.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                lastMainCullGroups = (descCount + 63) / 64;
                totalMainCullGroups += lastMainCullGroups;
                VK10.vkCmdDispatch(commandBuffer, lastMainCullGroups, 1, 1);
            }
            cullRecorded[slot] = true;
            cullRecordedFrame[slot] = frameId;
            clusterCullDrained[slot] = false;
            staticCullGate.recordDispatch(slot, generation, descCount,
                    cameraSection, frustum, twoStage, hiZActive,
                    fogTupleValid,
                    fogTupleValid ? lastFogTuple[6] : 0,
                    fogTupleValid ? lastFogTuple[8] : 0,
                    fogTupleValid ? lastFogTuple[4] : 0);

            if (boxCount > 0) {
                if (boxCullImages[slot] != source) {
                    long boxSet = boxCullProgram.sets[slot];
                    VkWriteDescriptorSet.Buffer boxWrites = VkWriteDescriptorSet.calloc(4, stack);
                    imageWrite(stack, boxWrites.get(0), boxSet, 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                            source.fullView, hiZSampler);
                    boxWrites.put(1, uniformBufferWrite(stack, boxSet, 1,
                            cullHiZParams[slot].buffer(), HIZ_PARAMS_BYTES));
                    boxWrites.put(2, bufferWrite(stack, boxSet, 2,
                            boxCullQueries[slot].buffer(), OcclusionCullManager.BOX_BUFFER_BYTES));
                    boxWrites.put(3, bufferWrite(stack, boxSet, 3,
                            boxCullBits[slot].buffer(), OcclusionCullManager.BOX_BITS_BYTES));
                    VK10.vkUpdateDescriptorSets(context.device(), boxWrites, null);
                    source.retain();
                    if (boxCullImages[slot] != null) {
                        boxCullImages[slot].release();
                    }
                    boxCullImages[slot] = source;
                }
                boxCullProgram.bind(commandBuffer, slot, stack);
                ByteBuffer boxPush = stack.malloc(Integer.BYTES);
                boxPush.putInt(0, boxCount);
                VK10.vkCmdPushConstants(commandBuffer, boxCullProgram.layout,
                        VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, boxPush);
                VK10.vkCmdDispatch(commandBuffer, (boxCount + 63) / 64, 1, 1);
            }

            VkBufferMemoryBarrier2.Buffer ready = VkBufferMemoryBarrier2.calloc(2, stack);
            bufferBarrier2(ready.get(0), commands, CULL_COMMAND_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier2(ready.get(1), counters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            recordBufferBarriers2(commandBuffer, stack, ready);
        }
        indirectCommandBuffer = commandBuffer.address();
        indirectSlot = slot;
        drawStage.armIndirect(frameId);
    }

    /**
     * Pack-path entry for main-view GPU frustum culling (P1-1 / R-369): syncs the
     * frontend's view fields from {@link TerrainWorld}'s main view (set by
     * {@code prepareMainView}) and dispatches {@link #recordCullDispatch}.
     */
    private synchronized void recordMainCullDispatchFromWorld(long cmdHandle, int frameSlot) {
        if (cmdHandle == VK10.VK_NULL_HANDLE) {
            return;
        }
        FrustumPlanes mainFrustum = world.mainFrustum();
        CameraPose mainPose = world.mainPose();
        if (mainFrustum == null || mainPose == null) {
            drawStage.disarmIndirect();
            return;
        }
        long mainFrame = world.mainFrameId();
        if (this.packViewProjFrameId != mainFrame) {
            // Pack did not supply viewProj this frame; conservatively reset occlusion state.
            this.hasPrevView = false;
            this.occlusionManager.clearWorld();
        }
        this.frustum = mainFrustum;
        this.cameraSection = CameraSection.of(mainPose);
        this.frameId = mainFrame;
        recordCullDispatch(wrapRawCommandBuffer(cmdHandle), frameSlot);
    }

    /**
     * Pack-path Everything Culling entry: receives the pack's Vulkan clip-space viewProj
     * alongside {@link TerrainWorld}'s main pose/frustum so Pack mode runs the exact same
     * shared Hi-Z occlusion culling (Steps 1-3) as built-in rendering.
     */
    private synchronized void preparePackMainViewProj(float[] viewProj16) {
        CameraPose origin = world.mainPose();
        FrustumPlanes mainFrustum = world.mainFrustum();
        long mainFrame = world.mainFrameId();
        if (origin == null || mainFrustum == null || viewProj16 == null || viewProj16.length < 16) {
            return;
        }
        CameraSection nextCamera = CameraSection.of(origin);
        boolean switchedMode = cameraSection != null && !lastViewWasPack;
        if (switchedMode) {
            this.hasPrevView = false;
            this.occlusionManager.clearWorld();
        }
        if (cameraSection == null || this.frameId != mainFrame || switchedMode) {
            hiZGuarded = facet$shouldGuardTemporalHiZ(switchedMode, cameraSection != null,
                    viewProj, viewProj16,
                    currentCamX, currentCamY, currentCamZ,
                    origin.x(), origin.y(), origin.z(),
                    hiZPyramidStoreGeneration, store.generation());
            if (hiZGuarded && hiZGuardCount < Integer.MAX_VALUE) {
                hiZGuardCount++;
            }
            if (cameraSection != null && !switchedMode) {
                System.arraycopy(this.viewProj, 0, this.prevViewProj, 0, 16);
                this.prevCameraSection = this.cameraSection;
                this.prevCamX = this.currentCamX;
                this.prevCamY = this.currentCamY;
                this.prevCamZ = this.currentCamZ;
                this.hasPrevView = true;
            }
            hiZValid = pyramid != null && pyramid.built && !hiZGuarded;
        }
        this.lastViewWasPack = true;
        System.arraycopy(viewProj16, 0, this.viewProj, 0, 16);
        this.cameraSection = nextCamera;
        this.frustum = mainFrustum;
        this.frameId = mainFrame;
        this.currentCamX = origin.x();
        this.currentCamY = origin.y();
        this.currentCamZ = origin.z();
        this.packViewProjFrameId = mainFrame;
        occlusionManager.onFrameBegin(mainFrame, this.hiZ && canCull() && hiZValid && hasPrevView,
                hiZGuarded, origin.x(), origin.y(), origin.z());
    }

    /**
     * Pack-path entry for shadow-view GPU frustum culling (P1-1 / R-369 / §1 S5-A):
     * runs {@link Lane1Shaders#SHADOW_CULL_COMPUTE} against the shadow frustum,
     * {@code shadow.culling} mode ({@code DEFAULT} / {@code DISTANCE} / {@code SAFE_ZONE} /
     * {@code ADVANCED}), {@code frustum.culling} switch, and {@code shadowDistanceRenderMul}
     * distance gate, writing compacted axis + general indirect draw commands into
     * {@link #shadowCullCommands} / {@link #shadowCullCounters} and arming
     * {@link TerrainDrawStage#armShadowIndirect}.
     */
    private synchronized void recordShadowCullDispatchFromWorld(long cmdHandle, int frameSlot) {
        if (cmdHandle == VK10.VK_NULL_HANDLE) {
            return;
        }
        recordShadowCullDispatch(wrapRawCommandBuffer(cmdHandle), frameSlot);
    }

    public synchronized void recordShadowCullDispatch(VkCommandBuffer commandBuffer, int frameSlot) {
        FrustumPlanes shadowFrustum = world.shadowFrustum();
        CameraPose shadowPose = world.shadowPose();
        long shadowFrameId = world.shadowFrameId();
        if (!canCull() || shadowFrustum == null || shadowPose == null
                || descStore != store || descCount == 0
                || descCount * MAX_AXIS_RUNS_PER_SECTION > maxAxisIndirectCount()) {
            drawStage.disarmShadowIndirect();
            return;
        }
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        if (drawStage.shadowIndirectArmed(shadowFrameId) && shadowIndirectSlot == slot
                && shadowIndirectCommandBuffer == commandBuffer.address()) {
            return;
        }
        drainCompletedShadowCullCounters(slot);
        uploadFrameDescriptors(slot);
        ensureShadowCullResources(slot);
        syncRegionRecords(slot);
        syncFaceCounts(slot, shadowCullFaceCounts[slot], syncedShadowFaceSeq);
        uploadShadowVisMask(slot, world.mainPose(), world.mainFrustum(), shadowPose);
        ShadowCullGpuParams.Packed params = ShadowCullGpuParams.pack(
                mapped(shadowCullParams[slot], ShadowCullGpuParams.UBO_BYTES),
                world.shadowCulling(),
                shadowFrustum,
                shadowPose,
                world.mainFrustum(),
                world.mainPose(),
                world.shadowDistance(),
                drawStage.shadowGateDistance());
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long commands = shadowCullCommands[slot].buffer();
            long counters = shadowCullCounters[slot].buffer();
            VK10.vkCmdFillBuffer(commandBuffer, counters, 0, COUNTER_BYTES, 0);
            VkBufferMemoryBarrier2.Buffer reset = VkBufferMemoryBarrier2.calloc(1, stack);
            bufferBarrier2(reset.get(0), counters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                    VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            recordBufferBarriers2(commandBuffer, stack, reset);

            if (!shadowCullSetBound[slot]) {
                long set = shadowCullProgram.sets[slot];
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(LOGICAL_REGIONS ? 9 : 8, stack);
                writes.put(0, bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                writes.put(1, bufferWrite(stack, set, 1, commands, SHADOW_CULL_COMMAND_BYTES));
                writes.put(2, bufferWrite(stack, set, 2, counters, COUNTER_BYTES));
                writes.put(3, uniformBufferWrite(stack, set, 3, shadowCullParams[slot].buffer(),
                        ShadowCullGpuParams.UBO_BYTES));
                writes.put(4, bufferWrite(stack, set, 4, frameRanges[slot].buffer(), RANGES_BYTES));
                writes.put(5, bufferWrite(stack, set, 5, shadowCullFaceCounts[slot].buffer(), FACE_COUNTS_BYTES));
                writes.put(6, bufferWrite(stack, set, 6, shadowCullVisMask[slot].buffer(), SECTION_BITS_BYTES));
                if (LOGICAL_REGIONS) {
                    writes.put(7, bufferWrite(stack, set, 7, cullRegionRecords[slot].buffer(),
                            RegionSlotAllocator.TABLE_BYTES));
                    writes.put(8, bufferWrite(stack, set, 8, clusterBoundsBuffer.buffer(),
                            CLUSTER_BOUNDS_BYTES));
                } else {
                    writes.put(7, bufferWrite(stack, set, 7, clusterBoundsBuffer.buffer(),
                            CLUSTER_BOUNDS_BYTES));
                }
                VK10.vkUpdateDescriptorSets(context.device(), writes, null);
                shadowCullSetBound[slot] = true;
            }
            shadowCullProgram.bind(commandBuffer, slot, stack);
            ByteBuffer push = params.writePushConstants(
                    stack.malloc(ShadowCullGpuParams.PUSH_BYTES), descCount, MAX_SECTIONS);
            VK10.vkCmdPushConstants(commandBuffer, shadowCullProgram.layout,
                    VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            lastShadowCullGroups = (descCount + 63) / 64;
            totalShadowCullGroups += lastShadowCullGroups;
            VK10.vkCmdDispatch(commandBuffer, lastShadowCullGroups, 1, 1);

            boolean copyReadback = !shadowCullCounters[slot].isHostMapped()
                    && shadowCullCounterReadback[slot] != null;
            long counterDstStage = VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT
                    | (copyReadback ? VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT : 0L);
            long counterDstAccess = VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT
                    | (copyReadback ? VK13.VK_ACCESS_2_TRANSFER_READ_BIT : 0L);
            VkBufferMemoryBarrier2.Buffer ready = VkBufferMemoryBarrier2.calloc(2, stack);
            bufferBarrier2(ready.get(0), commands, SHADOW_CULL_COMMAND_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier2(ready.get(1), counters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    counterDstStage, counterDstAccess);
            recordBufferBarriers2(commandBuffer, stack, ready);
            copyShadowCullCountersToReadback(commandBuffer, slot, stack);
        }
        shadowCullRecorded[slot] = true;
        shadowCullRecordedFrame[slot] = shadowFrameId;
        shadowCullSubmittedSections[slot] = descCount;
        shadowIndirectCommandBuffer = commandBuffer.address();
        shadowIndirectSlot = slot;
        drawStage.armShadowIndirect(shadowFrameId);
    }

    /**
     * Pack-path P1 DualCull entry (V040-FINAL-PLAN §2.2 P1): dispatches main-view and
     * shadow-view GPU frustum culling together in a single compute batch so both views share
     * one TRANSFER -> COMPUTE barrier and one COMPUTE -> DRAW_INDIRECT barrier (2 barriers
     * total instead of 4, with concurrent GPU execution of main and shadow cull shaders).
     */
    private synchronized void recordDualCullDispatchFromWorld(long cmdHandle, int frameSlot) {
        if (cmdHandle == VK10.VK_NULL_HANDLE) {
            return;
        }
        VkCommandBuffer commandBuffer = wrapRawCommandBuffer(cmdHandle);
        FrustumPlanes mainFrustum = world.mainFrustum();
        CameraPose mainPose = world.mainPose();
        FrustumPlanes shadowFrustum = world.shadowFrustum();
        CameraPose shadowPose = world.shadowPose();
        boolean mainEligible = mainFrustum != null && mainPose != null;
        boolean shadowEligible = shadowFrustum != null && shadowPose != null;
        if (!mainEligible) {
            drawStage.disarmIndirect();
            if (shadowEligible) {
                recordShadowCullDispatch(commandBuffer, frameSlot);
            } else {
                drawStage.disarmShadowIndirect();
            }
            return;
        }
        long mainFrame = world.mainFrameId();
        if (this.packViewProjFrameId != mainFrame) {
            this.hasPrevView = false;
            this.occlusionManager.clearWorld();
        }
        this.frustum = mainFrustum;
        this.cameraSection = CameraSection.of(mainPose);
        this.frameId = mainFrame;
        if (!shadowEligible) {
            drawStage.disarmShadowIndirect();
            recordCullDispatch(commandBuffer, frameSlot);
            return;
        }
        if (!canCull() || descStore != store || descCount == 0
                || descCount * MAX_AXIS_RUNS_PER_SECTION > maxAxisIndirectCount()) {
            drawStage.disarmIndirect();
            drawStage.disarmShadowIndirect();
            return;
        }
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        long shadowFrameId = world.shadowFrameId();
        boolean mainAlreadyArmed = drawStage.indirectArmed(frameId) && indirectSlot == slot
                && indirectCommandBuffer == cmdHandle;
        boolean shadowAlreadyArmed = drawStage.shadowIndirectArmed(shadowFrameId) && shadowIndirectSlot == slot
                && shadowIndirectCommandBuffer == cmdHandle;
        if (mainAlreadyArmed && shadowAlreadyArmed) {
            return;
        }
        if (mainAlreadyArmed) {
            recordShadowCullDispatch(commandBuffer, frameSlot);
            return;
        }
        if (shadowAlreadyArmed) {
            recordCullDispatch(commandBuffer, frameSlot);
            return;
        }

        if (org.soutalab.facet.vulkan.SectionQuadCensus.hasWatchedSections()
                && cullRecorded[slot] && cullCommands[slot] != null && cullCounters[slot] != null
                && (!cullCaptured[slot] || cullCaptureGeneration[slot] != store.generation())) {
            cullCaptured[slot] = true;
            cullCaptureGeneration[slot] = store.generation();
            captureIssuedCullCommands(slot);
        }
        if (cullSectionCounts[slot] > 0 && cullVisibleBits[slot] != null) {
            MemorySegment visibleBits = mapped(cullVisibleBits[slot], SECTION_BITS_BYTES);
            if (cullSlotVanillaHiZ[slot]) {
                int gpuOccluded = OcclusionCullManager.countGpuOccludedBits(visibleBits, cullSectionCounts[slot]);
                vanillaHiZGate.onVanillaHiZDrain(gpuOccluded);
                cullSlotVanillaHiZ[slot] = false;
            }
            occlusionManager.drainSectionVisibility(
                    visibleBits,
                    cullSectionKeys[slot], cullSectionCounts[slot]);
            cullSectionCounts[slot] = 0;
        }
        if (boxCullCounts[slot] > 0 && boxCullBits[slot] != null) {
            occlusionManager.drainBoxVisibility(
                    mapped(boxCullBits[slot], OcclusionCullManager.BOX_BITS_BYTES),
                    boxCullKeys[slot], boxCullCounts[slot]);
            boxCullCounts[slot] = 0;
        }
        drainCompletedShadowCullCounters(slot);
        drainCompletedClusterCullCounters(slot);
        uploadFrameDescriptors(slot);
        ensureCullResources(slot);
        ensureShadowCullResources(slot);
        syncRegionRecords(slot);
        syncFaceCounts(slot, cullFaceCounts[slot], syncedCullFaceSeq);
        uploadMainVisMask(slot, world.mainPose(), frustum);
        syncFaceCounts(slot, shadowCullFaceCounts[slot], syncedShadowFaceSeq);
        uploadShadowVisMask(slot, mainPose, mainFrustum, shadowPose);

        boolean hiZActive = this.hiZ && hiZValid && hasPrevView
                && pyramid != null && pyramid.built && prevCameraSection != null;
        MemorySegment hiZParams = mapped(cullHiZParams[slot], HIZ_PARAMS_BYTES);
        for (int i = 0; i < 16; i++) {
            hiZParams.set(ValueLayout.JAVA_FLOAT, (long) i * 4L, hiZActive ? prevViewProj[i] : 0.0f);
        }
        if (hiZActive) {
            hiZParams.set(ValueLayout.JAVA_INT, 64L, prevCameraSection.x());
            hiZParams.set(ValueLayout.JAVA_INT, 68L, prevCameraSection.y());
            hiZParams.set(ValueLayout.JAVA_INT, 72L, prevCameraSection.z());
            hiZParams.set(ValueLayout.JAVA_INT, 76L, hiZActiveFlag(true, pyramid.yFlipped));
            hiZParams.set(ValueLayout.JAVA_FLOAT, 80L, prevCameraSection.fracX());
            hiZParams.set(ValueLayout.JAVA_FLOAT, 84L, prevCameraSection.fracY());
            hiZParams.set(ValueLayout.JAVA_FLOAT, 88L, prevCameraSection.fracZ());
            hiZParams.set(ValueLayout.JAVA_FLOAT, 92L, (float) Math.max(0, pyramid.levels - 1));
            hiZParams.set(ValueLayout.JAVA_FLOAT, 96L, (float) pyramid.width);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 100L, (float) pyramid.height);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 104L, 1.0f / Math.max(1, pyramid.width));
            hiZParams.set(ValueLayout.JAVA_FLOAT, 108L, 1.0f / Math.max(1, pyramid.height));
        } else {
            hiZParams.set(ValueLayout.JAVA_INT, 64L, 0);
            hiZParams.set(ValueLayout.JAVA_INT, 68L, 0);
            hiZParams.set(ValueLayout.JAVA_INT, 72L, 0);
            hiZParams.set(ValueLayout.JAVA_INT, 76L, 0);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 80L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 84L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 88L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 92L, 0.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 96L, 1.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 100L, 1.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 104L, 1.0f);
            hiZParams.set(ValueLayout.JAVA_FLOAT, 108L, 1.0f);
        }
        hiZParams.set(ValueLayout.JAVA_FLOAT, 112L, fogTupleValid ? Float.intBitsToFloat(lastFogTuple[6]) : 0.0f);
        hiZParams.set(ValueLayout.JAVA_FLOAT, 116L, fogTupleValid ? (float) lastFogTuple[8] : 0.0f);
        hiZParams.set(ValueLayout.JAVA_FLOAT, 120L, fogTupleValid ? (float) lastFogTuple[4] : 0.0f);
        hiZParams.set(ValueLayout.JAVA_FLOAT, 124L, 0.0f);
        if (hiZActive) {
            System.arraycopy(stagedSectionKeys, 0, cullSectionKeys[slot], 0, descCount);
            cullSectionCounts[slot] = descCount;
            cullSlotVanillaHiZ[slot] = !lastViewWasPack;
        } else {
            cullSectionCounts[slot] = 0;
            cullSlotVanillaHiZ[slot] = false;
        }
        int boxCount = hiZActive ? occlusionManager.stageBoxQueries(
                mapped(boxCullQueries[slot], OcclusionCullManager.BOX_BUFFER_BYTES),
                boxCullKeys[slot], prevCamX, prevCamY, prevCamZ) : 0;
        boxCullCounts[slot] = boxCount;

        ShadowCullGpuParams.Packed shadowParams = ShadowCullGpuParams.pack(
                mapped(shadowCullParams[slot], ShadowCullGpuParams.UBO_BYTES),
                world.shadowCulling(),
                shadowFrustum,
                shadowPose,
                mainFrustum,
                mainPose,
                world.shadowDistance(),
                drawStage.shadowGateDistance());

        try (MemoryStack stack = MemoryStack.stackPush()) {
            long mainCommands = cullCommands[slot].buffer();
            long mainCounters = cullCounters[slot].buffer();
            long visibleBits = cullVisibleBits[slot].buffer();
            long shadowCommands = shadowCullCommands[slot].buffer();
            long shadowCounters = shadowCullCounters[slot].buffer();

            // 1) All counter / bitset resets in one transfer batch
            VK10.vkCmdFillBuffer(commandBuffer, mainCounters, 0, COUNTER_BYTES, 0);
            if (this.hiZ) {
                VK10.vkCmdFillBuffer(commandBuffer, visibleBits, 0, SECTION_BITS_BYTES, ~0);
            }
            if (boxCount > 0) {
                VK10.vkCmdFillBuffer(commandBuffer, boxCullBits[slot].buffer(), 0,
                        OcclusionCullManager.BOX_BITS_BYTES, 0);
            }
            VK10.vkCmdFillBuffer(commandBuffer, shadowCounters, 0, COUNTER_BYTES, 0);

            int resetCount = 2 + (this.hiZ ? 1 : 0) + (boxCount > 0 ? 1 : 0);
            VkBufferMemoryBarrier2.Buffer reset = VkBufferMemoryBarrier2.calloc(resetCount, stack);
            int resetIdx = 0;
            bufferBarrier2(reset.get(resetIdx++), mainCounters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                    VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            if (this.hiZ) {
                bufferBarrier2(reset.get(resetIdx++), visibleBits, SECTION_BITS_BYTES,
                        VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                        VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                        VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            }
            if (boxCount > 0) {
                bufferBarrier2(reset.get(resetIdx++), boxCullBits[slot].buffer(),
                        OcclusionCullManager.BOX_BITS_BYTES,
                        VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                        VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                        VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            }
            bufferBarrier2(reset.get(resetIdx), shadowCounters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                    VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_SHADER_WRITE_BIT);
            recordBufferBarriers2(commandBuffer, stack, reset);

            // 2) Main + box + shadow compute dispatches back-to-back in one batch
            if (context.hasDedicatedComputeQueue()) {
                context.facet$flushPendingHiZSeed();
            }
            HiZImage source = pyramid != null && pyramid.built ? pyramid : dummyDepth;
            if (source.computeValue != 0L) {
                waitForHiZ(source, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT
                        | VK10.VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT);
            }
            source.toGeneral(commandBuffer, stack);
            if (cullImages[slot] != source) {
                long set = cullProgram.sets[slot];
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(LOGICAL_REGIONS ? 11 : 10, stack);
                writes.put(0, bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                writes.put(1, bufferWrite(stack, set, 1, mainCommands, CULL_COMMAND_BYTES));
                writes.put(2, bufferWrite(stack, set, 2, mainCounters, COUNTER_BYTES));
                imageWrite(stack, writes.get(3), set, 3, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        source.fullView, hiZSampler);
                writes.put(4, bufferWrite(stack, set, 4, frameRanges[slot].buffer(), RANGES_BYTES));
                writes.put(5, uniformBufferWrite(stack, set, 5, cullHiZParams[slot].buffer(), HIZ_PARAMS_BYTES));
                writes.put(6, bufferWrite(stack, set, 6, visibleBits, SECTION_BITS_BYTES));
                writes.put(7, bufferWrite(stack, set, 7, cullFaceCounts[slot].buffer(), FACE_COUNTS_BYTES));
                writes.put(8, bufferWrite(stack, set, 8, cullVisMask[slot].buffer(), SECTION_BITS_BYTES));
                if (LOGICAL_REGIONS) {
                    writes.put(9, bufferWrite(stack, set, 9, cullRegionRecords[slot].buffer(),
                            RegionSlotAllocator.TABLE_BYTES));
                    writes.put(10, bufferWrite(stack, set, 10, clusterBoundsBuffer.buffer(),
                            CLUSTER_BOUNDS_BYTES));
                } else {
                    writes.put(9, bufferWrite(stack, set, 9, clusterBoundsBuffer.buffer(),
                            CLUSTER_BOUNDS_BYTES));
                }
                VK10.vkUpdateDescriptorSets(context.device(), writes, null);
                source.retain();
                if (cullImages[slot] != null) {
                    cullImages[slot].release();
                }
                cullImages[slot] = source;
            }
            cullProgram.bind(commandBuffer, slot, stack);
            ByteBuffer mainPush = stack.malloc(PUSH_BYTES);
            for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
                for (int component = 0; component < 4; component++) {
                    mainPush.putFloat(frustum.coefficient(plane, component));
                }
            }
            mainPush.putInt(cameraSection.x()).putInt(cameraSection.y()).putInt(cameraSection.z()).putInt(descCount);
            mainPush.putFloat(cameraSection.fracX()).putFloat(cameraSection.fracY()).putFloat(cameraSection.fracZ());
            mainPush.putInt(MAX_SECTIONS).flip();
            VK10.vkCmdPushConstants(commandBuffer, cullProgram.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, mainPush);
            lastMainCullGroups = (descCount + 63) / 64;
            totalMainCullGroups += lastMainCullGroups;
            VK10.vkCmdDispatch(commandBuffer, lastMainCullGroups, 1, 1);
            cullRecorded[slot] = true;
            cullRecordedFrame[slot] = frameId;
            clusterCullDrained[slot] = false;
            // This dual dispatch just overwrote the slot's cullCommands/counters
            // without recording a static-reuse key, and this path's drain does not
            // call staticCullGate.onHiZDrain, so any key/zero-occluded verification
            // from an earlier recordCullDispatch no longer describes the slot.
            // Invalidate it: the next recordCullDispatch must dispatch fresh (and
            // re-key the slot) instead of reusing these pack-path results.
            staticCullGate.invalidate(slot);

            if (boxCount > 0) {
                if (boxCullImages[slot] != source) {
                    long boxSet = boxCullProgram.sets[slot];
                    VkWriteDescriptorSet.Buffer boxWrites = VkWriteDescriptorSet.calloc(4, stack);
                    imageWrite(stack, boxWrites.get(0), boxSet, 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                            source.fullView, hiZSampler);
                    boxWrites.put(1, uniformBufferWrite(stack, boxSet, 1,
                            cullHiZParams[slot].buffer(), HIZ_PARAMS_BYTES));
                    boxWrites.put(2, bufferWrite(stack, boxSet, 2,
                            boxCullQueries[slot].buffer(), OcclusionCullManager.BOX_BUFFER_BYTES));
                    boxWrites.put(3, bufferWrite(stack, boxSet, 3,
                            boxCullBits[slot].buffer(), OcclusionCullManager.BOX_BITS_BYTES));
                    VK10.vkUpdateDescriptorSets(context.device(), boxWrites, null);
                    source.retain();
                    if (boxCullImages[slot] != null) {
                        boxCullImages[slot].release();
                    }
                    boxCullImages[slot] = source;
                }
                boxCullProgram.bind(commandBuffer, slot, stack);
                ByteBuffer boxPush = stack.malloc(Integer.BYTES);
                boxPush.putInt(0, boxCount);
                VK10.vkCmdPushConstants(commandBuffer, boxCullProgram.layout,
                        VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, boxPush);
                VK10.vkCmdDispatch(commandBuffer, (boxCount + 63) / 64, 1, 1);
            }

            if (!shadowCullSetBound[slot]) {
                long shadowSet = shadowCullProgram.sets[slot];
                VkWriteDescriptorSet.Buffer shadowWrites = VkWriteDescriptorSet.calloc(LOGICAL_REGIONS ? 9 : 8, stack);
                shadowWrites.put(0, bufferWrite(stack, shadowSet, 0, frameDescs[slot].buffer(), DESC_BYTES));
                shadowWrites.put(1, bufferWrite(stack, shadowSet, 1, shadowCommands, SHADOW_CULL_COMMAND_BYTES));
                shadowWrites.put(2, bufferWrite(stack, shadowSet, 2, shadowCounters, COUNTER_BYTES));
                shadowWrites.put(3, uniformBufferWrite(stack, shadowSet, 3, shadowCullParams[slot].buffer(),
                        ShadowCullGpuParams.UBO_BYTES));
                shadowWrites.put(4, bufferWrite(stack, shadowSet, 4, frameRanges[slot].buffer(), RANGES_BYTES));
                shadowWrites.put(5, bufferWrite(stack, shadowSet, 5, shadowCullFaceCounts[slot].buffer(),
                        FACE_COUNTS_BYTES));
                shadowWrites.put(6, bufferWrite(stack, shadowSet, 6, shadowCullVisMask[slot].buffer(),
                        SECTION_BITS_BYTES));
                if (LOGICAL_REGIONS) {
                    shadowWrites.put(7, bufferWrite(stack, shadowSet, 7, cullRegionRecords[slot].buffer(),
                            RegionSlotAllocator.TABLE_BYTES));
                    shadowWrites.put(8, bufferWrite(stack, shadowSet, 8, clusterBoundsBuffer.buffer(),
                            CLUSTER_BOUNDS_BYTES));
                } else {
                    shadowWrites.put(7, bufferWrite(stack, shadowSet, 7, clusterBoundsBuffer.buffer(),
                            CLUSTER_BOUNDS_BYTES));
                }
                VK10.vkUpdateDescriptorSets(context.device(), shadowWrites, null);
                shadowCullSetBound[slot] = true;
            }
            shadowCullProgram.bind(commandBuffer, slot, stack);
            ByteBuffer shadowPush = shadowParams.writePushConstants(
                    stack.malloc(ShadowCullGpuParams.PUSH_BYTES), descCount, MAX_SECTIONS);
            VK10.vkCmdPushConstants(commandBuffer, shadowCullProgram.layout,
                    VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, shadowPush);
            lastShadowCullGroups = (descCount + 63) / 64;
            totalShadowCullGroups += lastShadowCullGroups;
            VK10.vkCmdDispatch(commandBuffer, lastShadowCullGroups, 1, 1);

            boolean copyReadback = !shadowCullCounters[slot].isHostMapped()
                    && shadowCullCounterReadback[slot] != null;
            long shadowCounterDstStage = VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT
                    | (copyReadback ? VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT : 0L);
            long shadowCounterDstAccess = VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT
                    | (copyReadback ? VK13.VK_ACCESS_2_TRANSFER_READ_BIT : 0L);
            // 3) Single COMPUTE -> DRAW_INDIRECT barrier covering both main and shadow outputs
            VkBufferMemoryBarrier2.Buffer ready = VkBufferMemoryBarrier2.calloc(4, stack);
            bufferBarrier2(ready.get(0), mainCommands, CULL_COMMAND_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier2(ready.get(1), mainCounters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier2(ready.get(2), shadowCommands, SHADOW_CULL_COMMAND_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    VK13.VK_PIPELINE_STAGE_2_DRAW_INDIRECT_BIT, VK13.VK_ACCESS_2_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier2(ready.get(3), shadowCounters, COUNTER_BYTES,
                    VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, VK13.VK_ACCESS_2_SHADER_WRITE_BIT,
                    shadowCounterDstStage, shadowCounterDstAccess);
            recordBufferBarriers2(commandBuffer, stack, ready);
            copyShadowCullCountersToReadback(commandBuffer, slot, stack);
        }
        shadowCullRecorded[slot] = true;
        shadowCullRecordedFrame[slot] = shadowFrameId;
        shadowCullSubmittedSections[slot] = descCount;
        indirectCommandBuffer = cmdHandle;
        indirectSlot = slot;
        drawStage.armIndirect(frameId);
        shadowIndirectCommandBuffer = cmdHandle;
        shadowIndirectSlot = slot;
        drawStage.armShadowIndirect(shadowFrameId);
    }

    /**
     * S-1/S-2 permanent shadow-pass telemetry: drains the completed GPU shadow-cull counter
     * buffer for {@code slot} (already fence-awaited by the frame scheduler, zero stall) into
     * {@link ShadowVertexCensus}. Works identically on UMA/iGPU (host-mapped {@code shadowCullCounters})
     * and dGPU ({@code DEVICE_LOCAL} counters copied into {@code shadowCullCounterReadback}).
     */
    private void drainCompletedShadowCullCounters(int slot) {
        if (!shadowCullRecorded[slot] || shadowCullCounters[slot] == null) {
            return;
        }
        shadowCullRecorded[slot] = false;
        MemorySegment counters = shadowCullCounters[slot].isHostMapped()
                ? mapped(shadowCullCounters[slot], COUNTER_BYTES)
                : (shadowCullCounterReadback[slot] != null
                        ? mapped(shadowCullCounterReadback[slot], COUNTER_BYTES)
                        : null);
        if (counters == null) {
            return;
        }
        long drawCommands = Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 0L))
                + Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, Integer.BYTES))
                + Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 2L * Integer.BYTES))
                + Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 3L * Integer.BYTES));
        long survivingSections = Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 6L * Integer.BYTES));
        long emittedQuads = Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 7L * Integer.BYTES));
        ShadowVertexCensus.noteGpuShadowCullSample(
                shadowCullSubmittedSections[slot], survivingSections, drawCommands, emittedQuads);
    }

    /**
     * #1748 S1 census drain: reads the completed main cull dispatch's cluster
     * counters (13 = tested, 14 = culled) for {@code slot} into
     * {@link ClusterCullCensus}. Runs at frame-slot reuse, after the scheduler
     * waited on the slot's fence, so the host-mapped counters hold completed
     * results (the probe keeps the buffers host-mapped; see
     * {@link #CLUSTER_CULL_CENSUS_PROBE}). No-op while the probe is off.
     */
    private void drainCompletedClusterCullCounters(int slot) {
        if (!CLUSTER_CULL_CENSUS_PROBE || clusterCullDrained[slot]
                || !cullRecorded[slot] || cullCounters[slot] == null
                || !cullCounters[slot].isHostMapped()) {
            return;
        }
        clusterCullDrained[slot] = true;
        MemorySegment counters = mapped(cullCounters[slot], COUNTER_BYTES);
        long tested = Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 13L * Integer.BYTES));
        long culled = Integer.toUnsignedLong(counters.get(ValueLayout.JAVA_INT, 14L * Integer.BYTES));
        ClusterCullCensus.note(tested, culled);
    }

    /**
     * Copies the 32-byte {@code DEVICE_LOCAL} shadow cull counter buffer into the slot's
     * host-visible readback buffer (no-op when {@code shadowCullCounters[slot]} is already
     * host-mapped). Must be called after the COMPUTE -> DRAW_INDIRECT|TRANSFER barrier.
     */
    private void copyShadowCullCountersToReadback(VkCommandBuffer commandBuffer, int slot, MemoryStack stack) {
        if (shadowCullCounters[slot].isHostMapped() || shadowCullCounterReadback[slot] == null) {
            return;
        }
        org.lwjgl.vulkan.VkBufferCopy.Buffer copy = org.lwjgl.vulkan.VkBufferCopy.calloc(1, stack);
        copy.get(0).srcOffset(0L).dstOffset(0L).size(COUNTER_BYTES);
        VK10.vkCmdCopyBuffer(commandBuffer, shadowCullCounters[slot].buffer(),
                shadowCullCounterReadback[slot].buffer(), copy);
    }

    /**
     * R-125 discriminator instrument 2 (GPU path): scans one frame slot's completed cull
     * output for the watched sections' commands. The cull shader compacts commands per
     * region (layer * 2 + stream) by atomic counter, so a section's command is the entry
     * whose firstInstance names the section's descriptor slot; vertex counts and first
     * vertices are in vertices, six per quad, and are noted in quads like the CPU path's.
     */
    private void captureIssuedCullCommands(int slot) {
        java.util.List<org.soutalab.facet.core.geometry.SectionDesc> descriptors = store.descriptors();
        java.util.Map<Integer, org.soutalab.facet.core.geometry.SectionDesc> watchedSlots =
                new java.util.HashMap<>();
        for (int i = 0; i < descriptors.size(); i++) {
            org.soutalab.facet.core.geometry.SectionDesc desc = descriptors.get(i);
            if (org.soutalab.facet.vulkan.SectionQuadCensus.isWatched(
                    desc.sectionX(), desc.sectionY(), desc.sectionZ())) {
                watchedSlots.put(i, desc);
            }
        }
        if (watchedSlots.isEmpty() || !cullCounters[slot].isHostMapped() || !cullCommands[slot].isHostMapped()) {
            return;
        }
        MemorySegment counters = mapped(cullCounters[slot], COUNTER_BYTES);
        MemorySegment commands = mapped(cullCommands[slot], CULL_COMMAND_BYTES);
        // The A-9/q-0193 layout: the axis regions (0 = SOLID, 2 = CUTOUT) hold
        // up to MAX_AXIS_RUNS_PER_SECTION runs per section; region bases in
        // MAX_SECTIONS strides are 0, 3, 4, 7, exactly as the shader's
        // emitCommand and drawPass lay them out. comp-c1-rings: the CUTOUT
        // distance rings (8 = axis mid, 9 = axis far, 10 = general far) sit
        // at strides 4 * RUNS + 3, 5 * RUNS + 3 and 6 * RUNS + 3 and are
        // scanned as layer 1 (CUTOUT) commands like the near CUTOUT regions.
        for (int region : new int[] {0, 1, 2, 3, 8, 9, 10}) {
            int count = counters.get(ValueLayout.JAVA_INT, (long) region * Integer.BYTES);
            boolean generalRegion = region == 1 || region == 3 || region == 10;
            int countLimit = generalRegion
                    ? MAX_SECTIONS : MAX_AXIS_RUNS_PER_SECTION * MAX_SECTIONS;
            if (count < 0 || count > countLimit) {
                continue;
            }
            long regionBase = (long) (region == 0 ? 0
                    : region == 1 ? MAX_AXIS_RUNS_PER_SECTION
                    : region == 2 ? MAX_AXIS_RUNS_PER_SECTION + 1
                    : region == 3 ? 2 * MAX_AXIS_RUNS_PER_SECTION + 1
                    : region == 8 ? 4 * MAX_AXIS_RUNS_PER_SECTION + 3
                    : region == 9 ? 5 * MAX_AXIS_RUNS_PER_SECTION + 3
                    : 6 * MAX_AXIS_RUNS_PER_SECTION + 3)
                    * MAX_SECTIONS * COMMAND_STRIDE;
            int censusLayer = region <= 1 ? 0 : 1;
            int censusStream = generalRegion ? 1 : 0;
            for (int i = 0; i < count; i++) {
                long base = regionBase + (long) i * COMMAND_STRIDE;
                int firstInstance = commands.get(ValueLayout.JAVA_INT, base + VkDrawIndexedIndirectCommand.FIRSTINSTANCE);
                org.soutalab.facet.core.geometry.SectionDesc desc = watchedSlots.get(firstInstance);
                if (desc == null) {
                    continue;
                }
                int indexCount = commands.get(ValueLayout.JAVA_INT, base + VkDrawIndexedIndirectCommand.INDEXCOUNT);
                int vertexOffset = commands.get(ValueLayout.JAVA_INT, base + VkDrawIndexedIndirectCommand.VERTEXOFFSET);
                org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                        desc.sectionX(), desc.sectionY(), desc.sectionZ(),
                        censusLayer, censusStream, vertexOffset / 4, indexCount / 6,
                        firstInstance, true);
            }
        }
    }

    private static void bufferBarrier(VkBufferMemoryBarrier barrier, long buffer, long bytes,
                                      int srcAccess, int dstAccess) {
        barrier.sType$Default().buffer(buffer).offset(0).size(bytes)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .srcAccessMask(srcAccess).dstAccessMask(dstAccess);
    }

    private static void bufferBarrier2(VkBufferMemoryBarrier2 barrier, long buffer, long bytes,
                                       long srcStage, long srcAccess, long dstStage, long dstAccess) {
        barrier.sType$Default()
                .srcStageMask(srcStage).srcAccessMask(srcAccess)
                .dstStageMask(dstStage).dstAccessMask(dstAccess)
                .srcQueueFamilyIndex(VK13.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK13.VK_QUEUE_FAMILY_IGNORED)
                .buffer(buffer).offset(0).size(bytes);
    }

    private static void recordBufferBarriers2(VkCommandBuffer commandBuffer, MemoryStack stack,
                                              VkBufferMemoryBarrier2.Buffer barriers) {
        VkDependencyInfo dep = VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pBufferMemoryBarriers(barriers);
        VK13.vkCmdPipelineBarrier2(commandBuffer, dep);
        org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
    }

    @Override
    public boolean canDrawIndirect() {
        return context.drawIndirectCountEnabled();
    }

    @Override
    public void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer) {
        drawPass(stream, kind, layer, null);
    }

    /**
     * q-facet-v040-1875: whether the GPU-cull indirect draw must be suppressed.
     * While {@code submitTerrainWorkerPass} captures a pass for the terrain
     * worker, only CPU-emitted draws exist as data ({@code sinkDraw} packs
     * them into {@code workerCapturePacked}); a GPU-cull draw has no packed
     * representation in {@link TerrainWorkerPacket}, and the capture stream's
     * command buffer is the caller's primary buffer outside any rendering
     * scope with no pipeline bound, so issuing
     * {@code vkCmdDrawIndexedIndirectCount} there segfaulted in RADV
     * (hs_err on main 57b606075, libvulkan_radeon.so+0x1a3f49). During
     * capture the GPU-cull draw is therefore dropped, exactly as the CPU
     * sink drops its Vulkan emission while capturing.
     */
    static boolean suppressGpuCullDrawDuringCapture(boolean workerCaptureActive) {
        return workerCaptureActive;
    }

    /**
     * #1494 Band B: whether the GPU-cull indirect draw may be issued for a
     * frame slot. The draw's vertex/uniform inputs are produced entirely by
     * the cull dispatch recorded into the slot's commands/counters buffers
     * ({@code recordCullDispatch} / its shadow counterpart); if no cull was
     * ever recorded for the slot, those buffers hold no producer output for
     * any frame - the draw would consume uninitialised/stale commands and
     * counts and write whatever they decode to (the seq337 single Lane 1
     * draw behind the pause-open black frame). Pure decision, contract
     * tested by Discrim1494BandBContractTest.
     *
     * <p>#1494 sink fix (facet-1494bandb2-1219 secondary finding): the
     * recorded boolean alone is sticky - the main flag is set at record and
     * never reset (only the shadow flag is, by its counter drain) - so the
     * Band B guard as landed could not express "recorded for the frame
     * being drawn": after a slot's first-ever record it passed permanently,
     * including on a later frame whose own cull record never happened (the
     * pause-open lapse shape). The guard therefore also requires the
     * slot's per-frame stamp ({@code cullRecordedFrame} /
     * {@code shadowCullRecordedFrame}, stamped at every record and at the
     * static-reuse certification) to equal the current frame id. The
     * sticky boolean stays as the "ever recorded" conjunct so a slot whose
     * buffers were never produced into is rejected even if a stamp were
     * somehow current.
     */
    static boolean gpuCullDrawReady(boolean cullRecordedForSlot, long cullRecordedFrame,
                                    long currentFrameId) {
        return cullRecordedForSlot && cullRecordedFrame == currentFrameId;
    }

    @Override
    public void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer,
                         TerrainStageProgram program) {
        if (suppressGpuCullDrawDuringCapture(workerCaptureActive)) {
            return;
        }
        if (!context.drawIndirectCountEnabled()) {
            return;
        }
        ShellStream shell = stream instanceof ShellStream s ? s : null;
        VkCommandBuffer cmd = commandBufferFor(stream);
        int slot = Math.floorMod(stream.frameSlot(), FRAME_SLOTS);
        // #1494 Band B + sink fix: never issue the indirect-count draw for
        // a slot whose cull producer has not recorded into it for this
        // frame (see gpuCullDrawReady).
        if (!gpuCullDrawReady(kind.isShadow() ? shadowCullRecorded[slot] : cullRecorded[slot],
                kind.isShadow() ? shadowCullRecordedFrame[slot] : cullRecordedFrame[slot],
                kind.isShadow() ? world.shadowFrameId() : frameId)) {
            return;
        }
        GpuOrHostBuffer cmds = kind.isShadow() ? shadowCullCommands[slot] : cullCommands[slot];
        GpuOrHostBuffer ctrs = kind.isShadow() ? shadowCullCounters[slot] : cullCounters[slot];
        for (int streamIndex = 0; streamIndex < 2; streamIndex++) {
            if (shell != null) {
                shell.bindTerrainProgram(streamIndex == 0
                        ? axisProgramFor(kind.ordinal()) : generalProgramFor(kind.ordinal()));
            } else if (program != null) {
                TerrainStageProgram streamProgram = streamIndex == 0
                        ? program
                        : (program.generalStreamVariant() != null
                                ? program.generalStreamVariant() : program);
                stream.bindTerrainProgram(streamProgram);
            }
            int region = layer * 2 + streamIndex;
            int regionBase;
            int maxDraws = MAX_SECTIONS;
            // Both culls split both axis streams into up to
            // MAX_AXIS_RUNS_PER_SECTION runs per section (SOLID since A-9,
            // CUTOUT since q-facet-v040-0193), so the axis regions hold that
            // many sections' worth of commands. Region bases in MAX_SECTIONS
            // strides: 0, 3, 4, 7, in the shader layout and here alike.
            if (region % 2 == 0) {
                maxDraws = maxAxisIndirectCount();
                regionBase = region == 0 ? 0 : MAX_AXIS_RUNS_PER_SECTION + 1;
            } else {
                regionBase = region == 1
                        ? MAX_AXIS_RUNS_PER_SECTION
                        : 2 * MAX_AXIS_RUNS_PER_SECTION + 1;
            }
            (streamIndex == 0 ? axisIndices : generalIndices).bind(cmd);
            int ringCount = (!kind.isShadow() && region == 0) ? 3
                    : (!kind.isShadow() && region == 1) ? 2
                    : (!kind.isShadow() && region == 2) ? 4
                    : (!kind.isShadow() && region == 3) ? 3 : 1;
            // Native 1x1 shading rate for terrain (no coarse VRS quality degradation).
            for (int ring = 0; ring < ringCount; ring++) {
                int drawRegion;
                int drawBase;
                if (ring == 0) {
                    drawRegion = region;
                    drawBase = regionBase;
                } else if (region == 0) {
                    drawRegion = ring == 1 ? 4 : 5;
                    drawBase = ring == 1
                            ? (2 * MAX_AXIS_RUNS_PER_SECTION + 2)
                            : (3 * MAX_AXIS_RUNS_PER_SECTION + 2);
                } else if (region == 2) {
                    // comp-c1-rings + C4: CUTOUT axis mid (8), far (9), and distant opaque (11).
                    drawRegion = ring == 1 ? 8 : (ring == 2 ? 9 : 11);
                    drawBase = ring == 1
                            ? (4 * MAX_AXIS_RUNS_PER_SECTION + 3)
                            : (ring == 2
                                    ? (5 * MAX_AXIS_RUNS_PER_SECTION + 3)
                                    : (6 * MAX_AXIS_RUNS_PER_SECTION + 4));
                } else if (region == 3) {
                    // comp-c1-rings + C4: CUTOUT general far (10) and distant opaque (12).
                    drawRegion = ring == 1 ? 10 : 12;
                    drawBase = ring == 1
                            ? (6 * MAX_AXIS_RUNS_PER_SECTION + 3)
                            : (7 * MAX_AXIS_RUNS_PER_SECTION + 4);
                } else {
                    drawRegion = 7;
                    drawBase = 4 * MAX_AXIS_RUNS_PER_SECTION + 2;
                }
                DrawCounters.noteLane1Draw(cmd.address());
                org.soutalab.facet.vulkan.Discrim1494PresentProbe.noteK19Draw(cmd.address(),
                        0L, 0L, 0L, 0L, 1L,
                        org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_CLASS_LANE1, 0, 0,
                        org.soutalab.facet.vulkan.Discrim1494PresentProbe.K19_SEAT_GPUCULL, -1L, -1L);
                // q-facet-v040-2460 census: the suppression arm drops this stream's
                // MAIN_CUTOUT ring draws; the census counts both shapes so the leg
                // carries its own positive control. Unset property = always issued.
                boolean cutoutSuppressed = kind == TerrainPassKind.MAIN_CUTOUT
                        && org.soutalab.facet.vulkan.CutoutStreamCensus.suppresses(streamIndex);
                if (kind == TerrainPassKind.MAIN_CUTOUT) {
                    org.soutalab.facet.vulkan.CutoutStreamCensus.noteGpuDraw(streamIndex,
                            cutoutSuppressed);
                }
                if (!cutoutSuppressed) {
                    VK12.vkCmdDrawIndexedIndirectCount(cmd, cmds.buffer(),
                            (long) drawBase * MAX_SECTIONS * COMMAND_STRIDE, ctrs.buffer(),
                            (long) drawRegion * Integer.BYTES, maxDraws, COMMAND_STRIDE);
                }
            }
            Lane1SinkTrace.noteCountDraw(this.frameId, layer);
            ShadowVertexCensus.noteGpuCullDraw(kind.isShadow());
        }
    }

    private int maxAxisIndirectCount() {
        return (int) Math.min(MAX_AXIS_RUNS_PER_SECTION * MAX_SECTIONS,
                Integer.toUnsignedLong(context.maxDrawIndirectCount()));
    }

    public synchronized boolean hiZValid() {
        return hiZValid;
    }

    /**
     * #1121 R1: invalidate the pyramid without recording a build, so the next
     * frame's cull falls back to frustum-only. Same safe shape as the adaptive
     * gate's backoff in {@code recordHiZBuild}.
     */
    public synchronized void invalidateHiZPyramid() {
        hiZValid = false;
        hiZPyramidStoreGeneration = -1L;
        if (pyramid != null) {
            pyramid.built = false;
        }
    }

    public synchronized int hiZGuardCount() {
        return hiZGuardCount;
    }

    /**
     * q-facet-v040-1611: number of vanilla Hi-Z builds this frontend recorded
     * inline on the non-split path of {@code recordHiZBuildCore} (no async
     * compute queue, so the pyramid is built in place and the method returns
     * null even though a build was recorded). Lets callers tell an inline
     * build apart from a genuine no-build null return.
     */
    public synchronized long hiZInlineBuildCount() {
        return hiZInlineBuilds;
    }

    /**
     * Records a depth seed and its MAX-reduced mips outside rendering, after the frame's
     * depth writes. Call once per frame on the acquired scheduler slot.
     */
    public synchronized LongConsumer recordHiZBuild(VkCommandBuffer commandBuffer, FrameImageTarget target, int frameSlot) {
        if (!this.hiZ || !canCull() || !(target instanceof GllessFrameTarget owned)
                || owned.width() <= 0 || owned.height() <= 0 || target.depthImage() == VK10.VK_NULL_HANDLE) {
            return null;
        }
        if (!hiZExplicitlyForced && (hiZGuarded || !vanillaHiZGate.shouldBuild())) {
            hiZValid = false;
            hiZPyramidStoreGeneration = -1L;
            if (pyramid != null) {
                pyramid.built = false;
            }
            return null;
        }
        AsyncComputeQueue async = context.asyncComputeQueue();
        if (async != null && !async.isUsable()) {
            // #1878: a compute queue that stalled or was quarantined (see
            // submitHiZReduction's bounded await) must not receive further split
            // reductions; the pyramid is built inline on the graphics queue instead,
            // which is the configuration the SEAT-A leg proved DEVICE_LOST-free.
            async = null;
        }
        if (async != null) {
            context.facet$flushPendingHiZSeed();
        }
        return recordHiZBuildCore(commandBuffer, owned, target.depthImage(),
                owned.width(), owned.height(), VulkanFormatDepth(), target.depthLayout(), frameSlot,
                false, async);
    }

    /**
     * Pack-path Hi-Z build from finalized {@code depthtex0} (Everything Culling in shader
     * packs). {@return whether the build was recorded} - the caller publishes the
     * depth image's post-build layout (SHADER_READ_ONLY_OPTIMAL, C-2a) to its tracker
     * only when this returns true.
     */
    public synchronized boolean recordPackHiZBuild(long cmdHandle, long depthImage,
                                                int width, int height, int depthFormat,
                                                int depthLayout, int frameSlot) {
        if (!this.hiZ || !canCull() || cmdHandle == VK10.VK_NULL_HANDLE
                || depthImage == VK10.VK_NULL_HANDLE || width <= 0 || height <= 0) {
            return false;
        }
        recordHiZBuildCore(wrapRawCommandBuffer(cmdHandle), null, depthImage,
                width, height, depthFormat, depthLayout, frameSlot, true, null);
        return true;
    }

    private LongConsumer recordHiZBuildCore(VkCommandBuffer commandBuffer, FrameImageTarget target,
                                            long depthImage, int width, int height, int depthFormat,
                                            int depthLayout, int frameSlot, boolean packSource,
                                            AsyncComputeQueue async) {
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        int setBank = packSource ? 1 : 0;
        // C-2a + vanilla depth read-only: both HIZ_COMPUTE and HIZ_SPD_COMPUTE only ever
        // sample sourceDepth (uniform sampler2D via texelFetch), never as a storage image.
        // Pack stays in SHADER_READ_ONLY_OPTIMAL (matching downstream composite samplers).
        // Vanilla uses DEPTH_STENCIL_READ_ONLY_OPTIMAL instead of GENERAL so AMD RDNA2
        // (HTILE) and Intel Gen9.5 (Hi-Z/CCS) avoid a full-screen depth decompress and
        // re-sync round-trip every frame.
        int depthReadLayout = packSource
                ? VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                : VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_READ_ONLY_OPTIMAL;
        ensureHiZResources(slot, setBank, target, depthImage, width, height, depthFormat, depthReadLayout);
        HiZImage image = pyramid;
        boolean split = !packSource && async != null && image.levels > 1;
        if (split && image.computeValue != 0L) {
            // Mip 0 is still read by the preceding reduction, even without a cull this frame.
            waitForHiZ(image, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
        }
        int depthAspect = depthAspectMask(depthFormat);
        int compute = VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        int depthStages = VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
                | VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        boolean transferSrc = depthLayout == VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        int entryStages = depthStages | (transferSrc ? VK10.VK_PIPELINE_STAGE_TRANSFER_BIT : 0);
        int exitStages = depthStages | VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                | (transferSrc ? VK10.VK_PIPELINE_STAGE_TRANSFER_BIT : 0);
        int shaderRead = VK10.VK_ACCESS_SHADER_READ_BIT;
        int shaderWrite = VK10.VK_ACCESS_SHADER_WRITE_BIT;
        int depthWrite = VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        int depthExitAccess = VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | depthWrite | shaderRead
                | (transferSrc ? VK10.VK_ACCESS_TRANSFER_READ_BIT : 0);
        int general = VK10.VK_IMAGE_LAYOUT_GENERAL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Narrowed barriers (R-19): synchronize depth-test writes (and prior transfer reads on
            // pack depthtex0) -> compute reads, per-mip compute write -> compute read (including
            // final mip for next frame's cull), and compute read -> subsequent depth/fragment/transfer reads.
            imageBarrier(commandBuffer, stack, depthImage, depthAspect, 0, 1,
                    depthLayout, depthReadLayout, entryStages, compute, depthWrite, shaderRead);
            if (pyramid.inGeneral) {
                imageBarrier(commandBuffer, stack, pyramid.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, pyramid.levels,
                        general, general, compute, compute, shaderRead | shaderWrite, shaderWrite);
            } else if (split) {
                image.recordGeneralTransition(commandBuffer, stack);
            } else {
                pyramid.toGeneral(commandBuffer, stack);
            }
            if (split) {
                recordHiZLevels(commandBuffer, stack, image, slot, 0, 1);
            } else {
                int startLevel = 0;
                if (hiZSpdProgram != null && pyramid.levels >= 4) {
                    int spdLevels = hiZContinueExactStepLevels(pyramid.width, pyramid.height,
                            Math.min(4, pyramid.levels));
                    hiZSpdProgram.bind(commandBuffer, setBank * FRAME_SLOTS + slot, stack);
                    ByteBuffer spdPush = stack.malloc(3 * Integer.BYTES);
                    spdPush.putInt(0, width).putInt(4, height).putInt(8, spdLevels);
                    VK10.vkCmdPushConstants(commandBuffer, hiZSpdProgram.layout,
                            VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, spdPush);
                    VK10.vkCmdDispatch(commandBuffer, (pyramid.width + 15) / 16, (pyramid.height + 15) / 16, 1);
                    imageBarrier(commandBuffer, stack, pyramid.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT, 0, spdLevels,
                            general, general, compute, compute, shaderWrite, shaderRead);
                    startLevel = spdLevels;
                }
                // C-2b: the levels past the first SPD pass ride continuation SPD dispatches,
                // four levels per dispatch and one barrier per dispatch, instead of one
                // barriered dispatch per level (7 serial dispatches + 7 barriers -> 2).
                int level = startLevel;
                int continueStep = 0;
                while (hiZSpdContinueProgram != null && level >= 4 && level < pyramid.levels
                        && continueStep < HIZ_SPD_CONTINUE_STEPS) {
                    int sourceLevel = level - 1;
                    int srcW = Math.max(1, pyramid.width >> sourceLevel);
                    int srcH = Math.max(1, pyramid.height >> sourceLevel);
                    int dst0W = Math.max(1, srcW >> 1);
                    int dst0H = Math.max(1, srcH >> 1);
                    int stepLevels = hiZContinueExactStepLevels(dst0W, dst0H,
                            Math.min(4, pyramid.levels - level));
                    hiZSpdContinueProgram.bind(commandBuffer,
                            (setBank * FRAME_SLOTS + slot) * HIZ_SPD_CONTINUE_STEPS + continueStep, stack);
                    ByteBuffer continuePush = stack.malloc(3 * Integer.BYTES);
                    continuePush.putInt(0, srcW).putInt(4, srcH).putInt(8, stepLevels);
                    VK10.vkCmdPushConstants(commandBuffer, hiZSpdContinueProgram.layout,
                            VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, continuePush);
                    VK10.vkCmdDispatch(commandBuffer, (dst0W + 15) / 16, (dst0H + 15) / 16, 1);
                    imageBarrier(commandBuffer, stack, pyramid.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
                            level, stepLevels, general, general, compute, compute, shaderWrite, shaderRead);
                    level += stepLevels;
                    continueStep++;
                    if (stepLevels < 4) {
                        // Odd mip extent hit: hand remaining small tail levels to HIZ_COMPUTE
                        // so conservative MAX reduction includes every odd edge row/column.
                        break;
                    }
                }
                ByteBuffer push = stack.malloc(Integer.BYTES);
                for (; level < pyramid.levels; level++) {
                    hiZProgram.bind(commandBuffer,
                            (setBank * FRAME_SLOTS + slot) * MAX_HIZ_LEVELS + level, stack);
                    push.putInt(0, level);
                    VK10.vkCmdPushConstants(commandBuffer, hiZProgram.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                    int w = Math.max(1, pyramid.width >> level);
                    int h = Math.max(1, pyramid.height >> level);
                    VK10.vkCmdDispatch(commandBuffer, (w + 7) / 8, (h + 7) / 8, 1);
                    imageBarrier(commandBuffer, stack, pyramid.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT, level, 1,
                            general, general, compute, compute, shaderWrite, shaderRead);
                }
            }
            if (!packSource && depthReadLayout != depthLayout) {
                // Non-pack path only: the depth image is restored so the caller's
                // tracked layout still holds. The pack path stays in
                // SHADER_READ_ONLY_OPTIMAL and tells its attachment tracker
                // (C-2a): restoring there too used to put depthtex0 back into
                // its entry layout (DEPTH_STENCIL_ATTACHMENT_OPTIMAL after the
                // hand stage) while the tracker was told SRO, so the composite
                // passes sampled a depth image still in the attachment layout
                // (VUID 00344/09600, q-facet-v040-0228).
                imageBarrier(commandBuffer, stack, depthImage, depthAspect, 0, 1,
                        depthReadLayout, depthLayout, compute, exitStages, shaderRead, depthExitAccess);
            }
        }
        // #2087 follow-up: the pyramid's yFlipped must describe the orientation
        // the depth it reduces was rendered under - the frame's latched flip
        // (FrameCoordinator.mainTargetFlipLatchedAny), the same value the pass
        // bracket's viewport seat and the front-face seats consumed. This seat
        // was the one Lane 1 flip consumer PR #2093 left on a live re-read of
        // the borrow predicate: a borrow installed or released between the
        // terrain record and this build (the build runs at world end or frame
        // end, after the present machinery has moved on) made the next frame's
        // cull sample the vertically mirrored depth, so Hi-Z occlusion ate
        // terrain the flipped frame had actually drawn - the wall-culling half
        // of #2087 that survived the latch. The pack path keeps its constant
        // false (its depthtex0 is never the borrowed present image).
        boolean sourceYFlipped = !packSource
                && FrameCoordinator.mainTargetFlipLatchedAny();
        // The depth holds the sections this frame drew, not whatever the store took in since.
        TerrainSectionStore.SlotView drawn = world.frameView();
        long buildStoreGeneration = drawn != null ? drawn.generation : store.generation();
        if (split) {
            long seedFrame = frameId;
            return graphicsValue -> submitHiZReduction(async, graphicsValue, image, slot, seedFrame,
                    sourceYFlipped, buildStoreGeneration);
        }
        hiZPyramidStoreGeneration = buildStoreGeneration;
        image.yFlipped = sourceYFlipped;
        image.built = true;
        hiZValid = !hiZGuarded;
        if (!packSource) {
            // Non-split path: the pyramid was built inline above, so the null
            // return means "no async reduction to submit", not "no build".
            // Count it separately (q-facet-v040-1611) so world-end callers do
            // not file it as a null build.
            hiZInlineBuilds++;
        }
        return null;
    }

    private void recordHiZLevels(VkCommandBuffer commandBuffer, MemoryStack stack, HiZImage image,
                                 int slot, int firstLevel, int endLevel) {
        ByteBuffer push = stack.malloc(Integer.BYTES);
        int compute = VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        int shaderReadWrite = VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT;
        int general = VK10.VK_IMAGE_LAYOUT_GENERAL;
        for (int level = firstLevel; level < endLevel; level++) {
            hiZProgram.bind(commandBuffer, slot * MAX_HIZ_LEVELS + level, stack);
            push.putInt(0, level);
            VK10.vkCmdPushConstants(commandBuffer, hiZProgram.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            int w = Math.max(1, image.width >> level);
            int h = Math.max(1, image.height >> level);
            VK10.vkCmdDispatch(commandBuffer, (w + 7) / 8, (h + 7) / 8, 1);
            if (level + 1 < endLevel) {
                imageBarrier(commandBuffer, stack, image.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT, image.levels,
                        general, general, compute, compute, shaderReadWrite, shaderReadWrite);
            }
        }
    }

    private synchronized void submitHiZReduction(AsyncComputeQueue async, long graphicsValue, HiZImage image,
                                                 int slot, long seedFrame, boolean sourceYFlipped,
                                                 long buildStoreGeneration) {
        image.inGeneral = true;
        image.built = false;
        hiZValid = false;
        if (!awaitPreviousHiZReduction(async, image)) {
            // #1878: the previous reduction did not complete inside the bounded wait.
            // AsyncComputeQueue.awaitValue has already marked the queue unusable and
            // quarantined its in-flight buffers. Do not submit another reduction and
            // do not leave a compute value behind that a later graphics batch would
            // wait on without bound (the batch-1340 seat: graphics waited on compute
            // value 9 while the compute timeline never completed it, then the batch
            // submit returned VK_ERROR_DEVICE_LOST). The pyramid stays unbuilt, so
            // culling falls back to frustum-only / dummy depth, and recordHiZBuild
            // builds inline from the next frame on.
            image.computeValue = 0L;
            hiZSlots[slot].computeValue = 0L;
            return;
        }
        if (hiZReductionTiming == null && HiZReductionTiming.enabled()) {
            hiZReductionTiming = new HiZReductionTiming(context, FRAME_SLOTS);
        }
        VkCommandBuffer commandBuffer = async.beginCommands();
        boolean timed = hiZReductionTiming != null && hiZReductionTiming.begin(commandBuffer, async, slot);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            recordHiZLevels(commandBuffer, stack, image, slot, 1, image.levels);
        }
        if (timed) {
            hiZReductionTiming.end(commandBuffer, slot);
        }
        image.computeValue = async.submit(commandBuffer, context.frameTimeline().semaphore(),
                graphicsValue, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT);
        if (timed) {
            hiZReductionTiming.submitted(slot, seedFrame, image.computeValue);
        }
        hiZSlots[slot].computeValue = image.computeValue;
        hiZPyramidStoreGeneration = buildStoreGeneration;
        image.yFlipped = sourceYFlipped;
        image.built = true;
        hiZValid = !hiZGuarded;
    }

    /**
     * Encodes {@code hiz.prevCamSection.w} for {@link Lane1Shaders}'s Hi-Z visibility test:
     * {@code 0} when inactive, {@code 1} for GL-order depth (row 0 = bottom, {@code ndc.y = -1}),
     * and {@code -1} for {@link org.soutalab.facet.vulkan.PresentFlip} display-order depth
     * (row 0 = top, {@code ndc.y = +1}).
     */
    /**
     * Maximum camera translation (blocks squared) tolerated by 1-pass temporal Hi-Z
     * without disocclusion risk: any translation past 0.01 blocks can shift parallax
     * past a nearby foreground edge and expose previously occluded terrain sections.
     */
    static final double HIZ_MAX_TRANSLATION_SQ = 1.0e-4;

    /**
     * Maximum per-entry delta in the view-projection matrix tolerated by 1-pass temporal
     * Hi-Z without disocclusion risk (camera rotation or FOV change).
     */
    static final float HIZ_MAX_VIEWPROJ_DELTA = 1.0e-3f;

    /**
     * Returns {@code true} when 1-pass temporal Hi-Z must be guarded (skipped for this
     * frame) because disocclusion can occur between the previous frame's depth pyramid
     * and the current frame. Without a second-pass disocclusion redraw, any camera
     * translation, camera rotation, FOV change, mode switch, or terrain geometry change
     * ({@code currentStoreGeneration != pyramidStoreGeneration}) can expose sections
     * that were occluded in the previous frame's depth buffer, causing 1-frame
     * transparent holes in terrain.
     */
    static boolean facet$shouldGuardTemporalHiZ(boolean switchedMode,
                                                boolean hasPrevCamera,
                                                float[] prevViewProj, float[] nextViewProj,
                                                double prevCamX, double prevCamY, double prevCamZ,
                                                double nextCamX, double nextCamY, double nextCamZ,
                                                long pyramidStoreGeneration, long currentStoreGeneration) {
        if (switchedMode) {
            return true;
        }
        if (!hasPrevCamera) {
            return false;
        }
        if (pyramidStoreGeneration >= 0L && pyramidStoreGeneration != currentStoreGeneration) {
            return true;
        }
        double dx = nextCamX - prevCamX;
        double dy = nextCamY - prevCamY;
        double dz = nextCamZ - prevCamZ;
        if (dx * dx + dy * dy + dz * dz > HIZ_MAX_TRANSLATION_SQ) {
            return true;
        }
        if (prevViewProj != null && nextViewProj != null) {
            int len = Math.min(prevViewProj.length, nextViewProj.length);
            for (int i = 0; i < len; i++) {
                float delta = Math.abs(nextViewProj[i] - prevViewProj[i]);
                if (delta > HIZ_MAX_VIEWPROJ_DELTA || Float.isNaN(delta)) {
                    return true;
                }
            }
        }
        return false;
    }

    static int hiZActiveFlag(boolean hiZActive, boolean yFlipped) {
        if (!hiZActive) {
            return 0;
        }
        return yFlipped ? -1 : 1;
    }

    /**
     * #1878: bounded host confirmation that the pyramid's previous async reduction
     * finished before another one is submitted on top of it. Reductions for one
     * pyramid are strictly serialized by this gate, so at most one compute timeline
     * value per pyramid is ever outstanding; a stalled dedicated compute queue is
     * detected here (1 s bound, matching {@code facet$awaitHiZDescriptors}) and
     * quarantined by {@link AsyncComputeQueue#awaitValue} instead of wedging every
     * later graphics batch on a value that will never be signalled.
     *
     * @return false when the previous reduction did not complete in time
     */
    private static boolean awaitPreviousHiZReduction(AsyncComputeQueue async, HiZImage image) {
        long previous = image.computeValue;
        if (AsyncComputeQueue.previousComplete(async.completedValue(), previous)) {
            return true;
        }
        return async.awaitValue(previous, 1_000_000_000L);
    }

    private void waitForHiZ(HiZImage image, int stages) {
        context.facet$addGraphicsTimelineWait(context.asyncComputeQueue().timelineSemaphore(), image.computeValue, stages);
    }

    /** Everything Culling Step 2: coarse section occlusion query for Lane 2 block entities / entities. */
    public synchronized boolean isSectionOcclusionVisible(int sx, int sy, int sz) {
        return occlusionManager.isSectionVisible(sx, sy, sz);
    }

    /** Everything Culling Step 3: fine per-AABB occlusion query + async GPU queue insertion. */
    public synchronized boolean queryBoxOcclusionVisible(long objectKey,
                                                         double minX, double minY, double minZ,
                                                         double maxX, double maxY, double maxZ,
                                                         double vx, double vy, double vz) {
        return occlusionManager.queryBoxVisible(objectKey, minX, minY, minZ, maxX, maxY, maxZ, vx, vy, vz);
    }

    /** Issue #429 section 1: a section content change pulls occluded block entities there due for retest. */
    public synchronized void noteOcclusionNeighborhoodChanged(int sx, int sy, int sz) {
        occlusionManager.noteNeighborhoodChanged(sx, sy, sz);
    }

    private static int depthAspectMask(int format) {
        return switch (format) {
            case VK10.VK_FORMAT_D16_UNORM_S8_UINT, VK10.VK_FORMAT_D24_UNORM_S8_UINT, VK10.VK_FORMAT_D32_SFLOAT_S8_UINT ->
                    VK10.VK_IMAGE_ASPECT_DEPTH_BIT | VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
            default -> VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
        };
    }

    private static void imageBarrier(VkCommandBuffer cmd, MemoryStack stack, long image, int aspect, int levels,
                                     int oldLayout, int newLayout, int srcStage, int dstStage,
                                     int srcAccess, int dstAccess) {
        imageBarrier(cmd, stack, image, aspect, 0, levels, oldLayout, newLayout, srcStage, dstStage,
                srcAccess, dstAccess);
    }

    private static void imageBarrier(VkCommandBuffer cmd, MemoryStack stack, long image, int aspect,
                                     int baseLevel, int levels, int oldLayout, int newLayout,
                                     int srcStage, int dstStage, int srcAccess, int dstAccess) {
        VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(1, stack);
        VkImageMemoryBarrier barrier = barriers.get(0).sType$Default().image(image)
                .oldLayout(oldLayout).newLayout(newLayout).srcAccessMask(srcAccess).dstAccessMask(dstAccess)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED);
        barrier.subresourceRange().set(aspect, baseLevel, levels, 0, 1);
        VK10.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barriers);
        org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
    }

    private void ensureCullResources(int slot) {
        int storage = VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        int ubo = VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
        int sampler = VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        if (cullProgram == null) {
            ensureHiZSampler();
            int depthFormat = VulkanFormatDepth();
            if (dummyDepth == null) {
                dummyDepth = new HiZImage(1, 1, 1, depthFormat,
                        VK10.VK_IMAGE_ASPECT_DEPTH_BIT, depthAspectMask(depthFormat),
                        VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, false);
            }
            if (LOGICAL_REGIONS) {
                cullProgram = new ComputeProgram(Lane1Shaders.CULL_COMPUTE_REGIONS, PUSH_BYTES, FRAME_SLOTS,
                        storage, storage, storage, sampler, storage, ubo, storage, storage, storage, storage, storage);
            } else {
                cullProgram = new ComputeProgram(Lane1Shaders.CULL_COMPUTE, PUSH_BYTES, FRAME_SLOTS,
                        storage, storage, storage, sampler, storage, ubo, storage, storage, storage, storage);
            }
        }
        if (LOGICAL_REGIONS && cullRegionRecords[slot] == null) {
            cullRegionRecords[slot] = new VulkanHostBuffer(context, RegionSlotAllocator.TABLE_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        if (boxCullProgram == null) {
            boxCullProgram = new ComputeProgram(Lane1Shaders.OCCLUSION_BOX_COMPUTE, Integer.BYTES, FRAME_SLOTS,
                    sampler, ubo, storage, storage);
        }
        int indirectStorage = VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        int storageTransfer = VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        boolean deviceLocalCull = shouldUseDeviceLocalBuffer(context.memoryProfile(),
                org.soutalab.facet.vulkan.SectionQuadCensus.hasWatchedSections()
                        || CLUSTER_CULL_CENSUS_PROBE);
        if (cullCommands[slot] == null) {
            cullCommands[slot] = new GpuOrHostBuffer(context, CULL_COMMAND_BYTES, indirectStorage, deviceLocalCull);
        }
        if (cullCounters[slot] == null) {
            cullCounters[slot] = new GpuOrHostBuffer(context, COUNTER_BYTES, indirectStorage, deviceLocalCull);
        }
        if (cullHiZParams[slot] == null) {
            cullHiZParams[slot] = new VulkanHostBuffer(context, HIZ_PARAMS_BYTES,
                    VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
        if (cullVisibleBits[slot] == null) {
            cullVisibleBits[slot] = new VulkanHostBuffer(context, SECTION_BITS_BYTES, storageTransfer);
        }
        if (cullFaceCounts[slot] == null) {
            cullFaceCounts[slot] = new VulkanHostBuffer(context, FACE_COUNTS_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        if (cullVisMask[slot] == null) {
            cullVisMask[slot] = new VulkanHostBuffer(context, SECTION_BITS_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        if (cullSectionKeys[slot] == null) {
            cullSectionKeys[slot] = new long[MAX_SECTIONS];
        }
        if (boxCullQueries[slot] == null) {
            boxCullQueries[slot] = new VulkanHostBuffer(context, OcclusionCullManager.BOX_BUFFER_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        if (boxCullBits[slot] == null) {
            boxCullBits[slot] = new VulkanHostBuffer(context, OcclusionCullManager.BOX_BITS_BYTES, storageTransfer);
        }
        if (boxCullKeys[slot] == null) {
            boxCullKeys[slot] = new long[OcclusionCullManager.MAX_OCCLUSION_BOXES];
        }
        if (twoStageCullArmed()) {
            ensureTwoStageCullResources(slot, deviceLocalCull);
        }
    }

    /**
     * Step 6: lazily creates the two-stage cull's programs and per-slot buffers. Only ever
     * called while {@link #twoStageCullArmed()} holds, so the resources exist exactly on the
     * devices and probe combinations that can dispatch them (PC-5: nothing here is created,
     * let alone bound, on an integrated GPU).
     */
    private void ensureTwoStageCullResources(int slot, boolean deviceLocalCull) {
        int storage = VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        int ubo = VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
        int sampler = VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        if (regionCullProgram == null) {
            regionCullProgram = new ComputeProgram(Lane1Shaders.REGION_CULL_COMPUTE, PUSH_BYTES,
                    FRAME_SLOTS, storage, storage, storage);
        }
        if (sectionCullProgram == null) {
            sectionCullProgram = new ComputeProgram(Lane1Shaders.CULL_COMPUTE_TWO_STAGE, PUSH_BYTES,
                    FRAME_SLOTS, storage, storage, storage, sampler, storage, ubo, storage,
                    storage, storage, storage, storage, storage);
        }
        int storageTransfer = VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        if (cullSurvivors[slot] == null) {
            cullSurvivors[slot] = new GpuOrHostBuffer(context, SURVIVOR_BYTES, storageTransfer,
                    deviceLocalCull);
        }
        if (cullDispatchArgs[slot] == null) {
            cullDispatchArgs[slot] = new GpuOrHostBuffer(context, DISPATCH_ARGS_BYTES,
                    storageTransfer | VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT, deviceLocalCull);
        }
    }

    private void ensureShadowCullResources(int slot) {
        int storage = VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        if (shadowCullProgram == null) {
            if (LOGICAL_REGIONS) {
                shadowCullProgram = new ComputeProgram(Lane1Shaders.SHADOW_CULL_COMPUTE_REGIONS,
                        ShadowCullGpuParams.PUSH_BYTES, FRAME_SLOTS,
                        storage, storage, storage, VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                        storage, storage, storage, storage, storage);
            } else {
                shadowCullProgram = new ComputeProgram(Lane1Shaders.SHADOW_CULL_COMPUTE,
                        ShadowCullGpuParams.PUSH_BYTES, FRAME_SLOTS,
                        storage, storage, storage, VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
                        storage, storage, storage, storage);
            }
        }
        if (LOGICAL_REGIONS && cullRegionRecords[slot] == null) {
            cullRegionRecords[slot] = new VulkanHostBuffer(context, RegionSlotAllocator.TABLE_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        int indirectStorage = VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        boolean deviceLocalShadowCull = shouldUseDeviceLocalBuffer(context.memoryProfile(), false);
        if (shadowCullCommands[slot] == null) {
            shadowCullCommands[slot] = new GpuOrHostBuffer(context, SHADOW_CULL_COMMAND_BYTES, indirectStorage,
                    deviceLocalShadowCull);
        }
        if (shadowCullCounters[slot] == null) {
            shadowCullCounters[slot] = new GpuOrHostBuffer(context, COUNTER_BYTES,
                    indirectStorage | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT,
                    deviceLocalShadowCull);
        }
        if (!shadowCullCounters[slot].isHostMapped() && shadowCullCounterReadback[slot] == null) {
            shadowCullCounterReadback[slot] = new VulkanHostBuffer(context, COUNTER_BYTES,
                    VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
        }
        if (shadowCullFaceCounts[slot] == null) {
            shadowCullFaceCounts[slot] = new VulkanHostBuffer(context, FACE_COUNTS_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        if (shadowCullVisMask[slot] == null) {
            shadowCullVisMask[slot] = new VulkanHostBuffer(context, SECTION_BITS_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
        if (shadowCullParams[slot] == null) {
            shadowCullParams[slot] = new VulkanHostBuffer(context, ShadowCullGpuParams.UBO_BYTES,
                    VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
    }

    private void uploadMainVisMask(int slot, CameraPose pose, FrustumPlanes mainFrustum) {
        MemorySegment dst = mapped(cullVisMask[slot], SECTION_BITS_BYTES);
        int words = (descCount + 31) >>> 5;
        TerrainSectionStore.SlotView fixed = world.frameView();
        TerrainSectionStore.SlotView view = fixed != null ? fixed : store.snapshotSlotView();
        if (view.slotHighWater == descCount && pose != null && mainFrustum != null) {
            SectionVisibilityGraph vg = drawStage.visibilityGraph();
            int[] bits = vg.computeMainVisibility(view, pose, mainFrustum);
            long epoch = vg.mainCacheEpoch();
            if (uploadedVisMaskEpoch[slot] != epoch || uploadedVisMaskWords[slot] != words) {
                MemorySegment.copy(bits, 0, dst, ValueLayout.JAVA_INT, 0L, words);
                uploadedVisMaskEpoch[slot] = epoch;
                uploadedVisMaskWords[slot] = words;
            }
        } else {
            uploadedVisMaskEpoch[slot] = -1L;
            for (int i = 0; i < words; i++) {
                dst.set(ValueLayout.JAVA_INT, (long) i * Integer.BYTES, ~0);
            }
        }
    }

    private void uploadShadowVisMask(int slot, CameraPose mainPose,
                                     FrustumPlanes mainFrustum, CameraPose shadowPose) {
        MemorySegment dst = mapped(shadowCullVisMask[slot], SECTION_BITS_BYTES);
        int words = (descCount + 31) >>> 5;
        TerrainSectionStore.SlotView view = store.snapshotSlotView();
        if (view.slotHighWater == descCount) {
            SectionVisibilityGraph vg = drawStage.visibilityGraph();
            int[] bits = vg.computeShadowVisibility(view, mainPose, mainFrustum, shadowPose);
            long epoch = vg.shadowCacheEpoch();
            if (uploadedShadowVisMaskEpoch[slot] != epoch || uploadedShadowVisMaskWords[slot] != words) {
                MemorySegment.copy(bits, 0, dst, ValueLayout.JAVA_INT, 0L, words);
                uploadedShadowVisMaskEpoch[slot] = epoch;
                uploadedShadowVisMaskWords[slot] = words;
            }
        } else {
            uploadedShadowVisMaskEpoch[slot] = -1L;
            for (int i = 0; i < words; i++) {
                dst.set(ValueLayout.JAVA_INT, (long) i * Integer.BYTES, ~0);
            }
        }
    }

    private void ensureHiZSampler() {
        if (hiZSampler == VK10.VK_NULL_HANDLE) {
            // Sampled depth formats need not support linear filtering.
            hiZSampler = createSampler(VK10.VK_FILTER_NEAREST, true, VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST);
        }
    }

    private void ensureHiZResources(int slot, int setBank, FrameImageTarget target, long depthImage,
                                    int width, int height, int depthFormat, int depthSamplerLayout) {
        ensureHiZSampler();
        if (hiZProgram == null) {
            hiZProgram = new ComputeProgram(Lane1Shaders.HIZ_COMPUTE, Integer.BYTES,
                    2 * FRAME_SLOTS * MAX_HIZ_LEVELS,
                    VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
        }
        if (hiZSpdProgram == null) {
            int storageImg = VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            hiZSpdProgram = new ComputeProgram(Lane1Shaders.HIZ_SPD_COMPUTE, 3 * Integer.BYTES,
                    2 * FRAME_SLOTS,
                    VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, storageImg, storageImg, storageImg, storageImg);
        }
        if (hiZSpdContinueProgram == null) {
            int storageImg = VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
            hiZSpdContinueProgram = new ComputeProgram(Lane1Shaders.HIZ_SPD_CONTINUE, 3 * Integer.BYTES,
                    2 * FRAME_SLOTS * HIZ_SPD_CONTINUE_STEPS,
                    VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, storageImg, storageImg, storageImg, storageImg);
        }
        int pyrWidth = Math.max(1, width >> 1);
        int pyrHeight = Math.max(1, height >> 1);
        if (pyramid == null || pyrWidth != pyramid.width || pyrHeight != pyramid.height) {
            // Start the Hi-Z pyramid at half resolution (75% less VRAM/write bandwidth and 4x fewer
            // SPD workgroups on every GPU) via conservative 2x2 MAX reduction directly from depth.
            int levels = Math.max(1, TerrainCullStage.hiZPyramidLevels(width, height));
            HiZImage next = new HiZImage(pyrWidth, pyrHeight, levels, VK10.VK_FORMAT_R32_SFLOAT,
                    VK10.VK_IMAGE_ASPECT_COLOR_BIT, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
                    VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_STORAGE_BIT, levels > 1);
            if (pyramid != null) {
                pyramid.release();
            }
            pyramid = next;
            hiZValid = false;
        }
        HiZSlot[] slotsByBank = setBank == 1 ? packHiZSlots : hiZSlots;
        HiZSlot bound = slotsByBank[slot];
        if (bound == null) {
            bound = new HiZSlot();
            slotsByBank[slot] = bound;
        }
        boolean sameDepth = bound.target == target && bound.depthImage == depthImage;
        if (sameDepth && bound.pyramid == pyramid) {
            return;
        }
        if (bound.computeValue != 0L) {
            context.facet$awaitHiZDescriptors(bound.computeValue);
            bound.computeValue = 0L;
        }
        if (!sameDepth) {
            long depthView = createImageView(depthImage, depthFormat, VK10.VK_IMAGE_ASPECT_DEPTH_BIT, 0, 1);
            long oldView = bound.depthView;
            if (oldView != VK10.VK_NULL_HANDLE) {
                org.soutalab.facet.vulkan.VulkanRetireQueue.retire(
                        context.device().address(),
                        () -> VK10.vkDestroyImageView(context.device(), oldView, null));
            }
            bound.depthView = depthView;
            bound.depthImage = depthImage;
            bound.target = target;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(pyramid.levels * 2, stack);
            for (int level = 0; level < pyramid.levels; level++) {
                long set = hiZProgram.sets[(setBank * FRAME_SLOTS + slot) * MAX_HIZ_LEVELS + level];
                imageWrite(stack, writes.get(level * 2), set, 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        level == 0 ? bound.depthView : pyramid.fullView, hiZSampler,
                        level == 0 ? depthSamplerLayout : VK10.VK_IMAGE_LAYOUT_GENERAL);
                imageWrite(stack, writes.get(level * 2 + 1), set, 1, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        pyramid.levelViews[level], VK10.VK_NULL_HANDLE);
            }
            VK10.vkUpdateDescriptorSets(context.device(), writes, null);
            if (pyramid.levels >= 4) {
                long spdSet = hiZSpdProgram.sets[setBank * FRAME_SLOTS + slot];
                VkWriteDescriptorSet.Buffer spdWrites = VkWriteDescriptorSet.calloc(5, stack);
                imageWrite(stack, spdWrites.get(0), spdSet, 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        bound.depthView, hiZSampler, depthSamplerLayout);
                for (int m = 0; m < 4; m++) {
                    imageWrite(stack, spdWrites.get(1 + m), spdSet, 1 + m,
                            VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, pyramid.levelViews[m], VK10.VK_NULL_HANDLE);
                }
                VK10.vkUpdateDescriptorSets(context.device(), spdWrites, null);
            }
            if (pyramid.levels > 4) {
                // C-2b: each continuation step samples the single-level view of the
                // level below its write range and stores the next up-to-four levels.
                // Only the steps the dispatch loop can reach (firstLevel < levels)
                // get descriptor writes: a step past the last level would index
                // levelViews[levels] for its source (levels=11, step 2 -> index 11).
                // The indices of the steps that are written are clamped to
                // pyramid.levels - 1 by the helpers below, so no write can name a
                // level the pyramid does not have.
                int continueSteps = Math.min(HIZ_SPD_CONTINUE_STEPS,
                        (pyramid.levels - 4 + 3) / 4);
                VkWriteDescriptorSet.Buffer continueWrites =
                        VkWriteDescriptorSet.calloc(continueSteps * 5, stack);
                for (int step = 0; step < continueSteps; step++) {
                    int firstLevel = 4 + step * 4;
                    long set = hiZSpdContinueProgram.sets[
                            (setBank * FRAME_SLOTS + slot) * HIZ_SPD_CONTINUE_STEPS + step];
                    int base = step * 5;
                    int sourceLevel = hiZContinueSourceLevel(firstLevel, pyramid.levels);
                    imageWrite(stack, continueWrites.get(base), set, 0,
                            VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                            pyramid.levelViews[sourceLevel], hiZSampler);
                    for (int m = 0; m < 4; m++) {
                        int level = hiZContinueDestLevel(firstLevel, m, pyramid.levels);
                        imageWrite(stack, continueWrites.get(base + 1 + m), set, 1 + m,
                                VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE, pyramid.levelViews[level],
                                VK10.VK_NULL_HANDLE);
                    }
                }
                VK10.vkUpdateDescriptorSets(context.device(), continueWrites, null);
            }
        }
        pyramid.retain();
        if (bound.pyramid != null) {
            bound.pyramid.release();
        }
        bound.pyramid = pyramid;
    }

    static int hiZContinueSourceLevel(int firstLevel, int pyramidLevels) {
        return Math.min(Math.max(0, firstLevel - 1), pyramidLevels - 1);
    }

    static int hiZContinueDestLevel(int firstLevel, int offset, int pyramidLevels) {
        return Math.min(firstLevel + offset, pyramidLevels - 1);
    }

    /**
     * Number of mip levels {@link Lane1Shaders#HIZ_SPD_CONTINUE} can reduce conservatively in one
     * dispatch starting from destination mip 0 of size {@code (dst0W, dst0H)}. Mip 0 itself handles
     * odd source extents via explicit {@code lo..hi} bounds; subsequent LDS 2x2 reductions require
     * each input dimension to be either 1 or even so no odd edge row/column is dropped.
     */
    static int hiZContinueExactStepLevels(int dst0W, int dst0H, int maxLevels) {
        if (maxLevels <= 1) {
            return Math.max(0, maxLevels);
        }
        int levels = 1;
        int w = dst0W;
        int h = dst0H;
        while (levels < maxLevels) {
            if ((w > 1 && (w & 1) != 0) || (h > 1 && (h & 1) != 0)) {
                break;
            }
            w = Math.max(1, w >> 1);
            h = Math.max(1, h >> 1);
            levels++;
        }
        return levels;
    }

    private static final class HiZSlot {
        FrameImageTarget target;
        long depthImage;
        long depthView;
        long computeValue;
        HiZImage pyramid;
    }

    private static void imageWrite(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding,
                                   int type, long view, long sampler) {
        imageWrite(stack, write, set, binding, type, view, sampler, VK10.VK_IMAGE_LAYOUT_GENERAL);
    }

    /** The layout-explicit form: a sampled image's descriptor must name the layout it is in. */
    private static void imageWrite(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding,
                                   int type, long view, long sampler, int layout) {
        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
        info.get(0).imageLayout(layout).imageView(view).sampler(sampler);
        write.sType$Default().dstSet(set).dstBinding(binding).descriptorType(type)
                .descriptorCount(1).pImageInfo(info);
    }

    private long createImageView(long image, int format, int aspect, int baseLevel, int levels) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(image).format(format).viewType(VK10.VK_IMAGE_VIEW_TYPE_2D);
            info.subresourceRange().set(aspect, baseLevel, levels, 0, 1);
            LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateImageView(context.device(), info, null, out), "create lane1 compute image view");
            return out.get(0);
        }
    }

    /** The active image and each slot's descriptor bindings hold references until replaced. */
    private final class HiZImage {
        private final int width;
        private final int height;
        private final int levels;
        private final int barrierAspect;
        private final long[] levelViews;
        private long image;
        private long fullView;
        private SlabAllocator.SlabAllocation allocation;
        private int references = 1;
        private boolean inGeneral;
        private boolean built;
        private boolean yFlipped;
        private long computeValue;

        HiZImage(int width, int height, int levels, int format, int viewAspect, int barrierAspect, int usage,
                 boolean shareWithCompute) {
            this.width = width;
            this.height = height;
            this.levels = levels;
            this.barrierAspect = barrierAspect;
            this.levelViews = new long[(usage & VK10.VK_IMAGE_USAGE_STORAGE_BIT) != 0 ? levels : 0];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
                        .imageType(VK10.VK_IMAGE_TYPE_2D).format(format).mipLevels(levels).arrayLayers(1)
                        .samples(VK10.VK_SAMPLE_COUNT_1_BIT).tiling(VK10.VK_IMAGE_TILING_OPTIMAL).usage(usage)
                        .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK10.VK_IMAGE_LAYOUT_UNDEFINED);
                if (shareWithCompute && context.hasDedicatedComputeQueue()) {
                    info.sharingMode(VK10.VK_SHARING_MODE_CONCURRENT)
                            .pQueueFamilyIndices(stack.ints(context.queueFamilyIndex(), context.computeQueueFamilyIndex()));
                }
                info.extent().set(width, height, 1);
                LongBuffer out = stack.mallocLong(1);
                check(VK10.vkCreateImage(context.device(), info, null, out), "create lane1 compute image");
                image = out.get(0);
                VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
                VK10.vkGetImageMemoryRequirements(context.device(), image, requirements);
                SlabAllocator allocator = context.facet$deviceLocalImageSlabs(requirements.memoryTypeBits());
                allocation = allocator.allocate(requirements.size(), requirements.alignment());
                allocator.bindImage(image, allocation);
                fullView = createImageView(image, format, viewAspect, 0, levels);
                for (int i = 0; i < levelViews.length; i++) {
                    levelViews[i] = createImageView(image, format, viewAspect, i, 1);
                }
            } catch (RuntimeException | LinkageError error) {
                release();
                throw error;
            }
        }

        void toGeneral(VkCommandBuffer cmd, MemoryStack stack) {
            if (!inGeneral) {
                recordGeneralTransition(cmd, stack);
                inGeneral = true;
            }
        }

        void recordGeneralTransition(VkCommandBuffer cmd, MemoryStack stack) {
            imageBarrier(cmd, stack, image, barrierAspect, levels, VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                    VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                    VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
        }

        void retain() {
            references++;
        }

        void release() {
            if (--references == 0) {
                for (long view : levelViews) {
                    VK10.vkDestroyImageView(context.device(), view, null);
                }
                VK10.vkDestroyImageView(context.device(), fullView, null);
                VK10.vkDestroyImage(context.device(), image, null);
                if (allocation != null) {
                    allocation.owner().release(allocation, context.facet$slabReleaseValue());
                }
            }
        }
    }

    private final class ComputeProgram {
        private final long[] sets;
        private long setLayout;
        private long pool;
        private long layout;
        private long pipeline;

        ComputeProgram(String source, int pushBytes, int setCount, int... types) {
            sets = new long[setCount];
            // The module is owned by shaderModules until the frontend's delete();
            // destroying it here would leave a dangling cached handle and a second
            // destroy at close.
            long module = shaderModule(words(ModShaderCompiler.compileCompute(source)));
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorSetLayoutBinding.Buffer bindings = VkDescriptorSetLayoutBinding.calloc(types.length, stack);
                int[] counts = new int[VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER + 1];
                for (int i = 0; i < types.length; i++) {
                    bindings.get(i).binding(i).descriptorCount(1).descriptorType(types[i])
                            .stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT);
                    counts[types[i]] += setCount;
                }
                VkDescriptorSetLayoutCreateInfo setInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                        .sType$Default().pBindings(bindings);
                LongBuffer out = stack.mallocLong(1);
                check(VK10.vkCreateDescriptorSetLayout(context.device(), setInfo, null, out),
                        "create lane1 compute set layout");
                setLayout = out.get(0);

                VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(types.length, stack);
                int sizeCount = 0;
                for (int type = 0; type < counts.length; type++) {
                    if (counts[type] != 0) {
                        sizes.get(sizeCount++).type(type).descriptorCount(counts[type]);
                    }
                }
                sizes.limit(sizeCount);
                VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType$Default().maxSets(setCount).pPoolSizes(sizes);
                check(VK10.vkCreateDescriptorPool(context.device(), poolInfo, null, out),
                        "create lane1 compute descriptor pool");
                pool = out.get(0);
                LongBuffer layouts = stack.mallocLong(setCount);
                for (int i = 0; i < setCount; i++) {
                    layouts.put(i, setLayout);
                }
                VkDescriptorSetAllocateInfo allocate = VkDescriptorSetAllocateInfo.calloc(stack)
                        .sType$Default().descriptorPool(pool).pSetLayouts(layouts);
                LongBuffer allocated = stack.mallocLong(setCount);
                check(VK10.vkAllocateDescriptorSets(context.device(), allocate, allocated),
                        "allocate lane1 compute descriptor sets");
                allocated.get(sets);

                VkPushConstantRange.Buffer push = VkPushConstantRange.calloc(1, stack);
                push.get(0).stageFlags(VK10.VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(pushBytes);
                VkPipelineLayoutCreateInfo layoutInfo = VkPipelineLayoutCreateInfo.calloc(stack)
                        .sType$Default().pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(push);
                check(VK10.vkCreatePipelineLayout(context.device(), layoutInfo, null, out),
                        "create lane1 compute pipeline layout");
                layout = out.get(0);
                VkComputePipelineCreateInfo.Buffer pipelineInfo = VkComputePipelineCreateInfo.calloc(1, stack);
                pipelineInfo.get(0).sType$Default().layout(layout);
                pipelineInfo.get(0).stage().sType$Default().stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
                        .module(module).pName(stack.UTF8("main"));
                check(PipelineCreateCensus.createComputeUncached(context.device(), pipelineInfo, out, "lane1-compute"),
                        "create lane1 compute pipeline");
                pipeline = out.get(0);
            } catch (RuntimeException | LinkageError error) {
                delete();
                throw error;
            }
        }

        void bind(VkCommandBuffer commandBuffer, int set, MemoryStack stack) {
            VK10.vkCmdBindPipeline(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
            VK10.vkCmdBindDescriptorSets(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_COMPUTE,
                    layout, 0, stack.longs(sets[set]), null);
        }

        void delete() {
            VK10.vkDestroyPipeline(context.device(), pipeline, null);
            VK10.vkDestroyPipelineLayout(context.device(), layout, null);
            VK10.vkDestroyDescriptorPool(context.device(), pool, null);
            VK10.vkDestroyDescriptorSetLayout(context.device(), setLayout, null);
        }
    }

    /** A command stream whose rendering bracket is a no-op: the backend's shell owns the pass. */
    private final class ShellStream implements VulkanCommandStream {
        private VkCommandBuffer commandBuffer;
        private int colorFormat;
        private int depthFormat;
        private int slot;
        private int kindOrdinal;
        /** The program this stream most recently bound in full; see the dedupe in {@link #bindTerrainProgram}. */
        private TerrainStageProgram boundProgram;

        ShellStream() {
        }

        /**
         * Re-arms this stream for one pass (#1822 next30). {@code boundProgram}
         * resets with the pass: the bind dedupe it feeds must never outlive
         * the pass, exactly as with the fresh instance this replaces.
         */
        ShellStream reset(VkCommandBuffer commandBuffer, int colorFormat, int depthFormat,
                          int slot, int kindOrdinal) {
            this.commandBuffer = commandBuffer;
            this.colorFormat = colorFormat;
            this.depthFormat = depthFormat;
            this.slot = slot;
            this.kindOrdinal = kindOrdinal;
            this.boundProgram = null;
            return this;
        }

        VkCommandBuffer commandBuffer() {
            return commandBuffer;
        }

        int slot() {
            return slot;
        }

        /** The slot this stream was built with (already floorMod'ed at construction). */
        @Override
        public int frameSlot() {
            return slot;
        }

        /** The frontend's current frame id (the coordinator counter prepareFrame received). */
        @Override
        public long frameId() {
            return frameId;
        }

        @Override
        public long nativeCommandBuffer() {
            return commandBuffer.address();
        }

        @Override
        public void beginRendering(ActiveRenderTargets targets) {
            // The frame render pass is already open (backend shell); nothing to begin.
        }

        @Override
        public void endRendering() {
            // The backend shell ends the frame render pass after the terrain layers.
        }

        @Override
        public void bindTerrainProgram(TerrainStageProgram program) {
            if (program == boundProgram) {
                // One stream serves one pass: the draw stage binds the pass
                // program ahead of the sink, and the sink then re-binds per
                // same-stream run, so the first run's bind repeats the stage's
                // exactly. Between two binds of the same program on this stream
                // the only commands issued are index binds and draws, which
                // disturb none of the state a bind sets - and everything the
                // bind derives from is fixed for the pass (this stream's kind,
                // formats and slot; the frontend's frame state, which is
                // uploaded before the pass records). Re-issuing the identical
                // pipeline / front-face / descriptor-set / push-constant block
                // is pure recording cost, so it is skipped. Other seats that
                // share the command buffer bind through their own streams and
                // are unaffected: the dedupe never outlives this stream.
                return;
            }
            boolean general = program == generalPrograms[kindOrdinal]
                    || program == generalNoLightPrograms[kindOrdinal]
                    || (kindOrdinal > 0 && (program == generalPrograms[kindOrdinal - 1]
                            || program == generalNoLightPrograms[kindOrdinal - 1]));
            long pipeline = pipelineFor(colorFormat, depthFormat, kindOrdinal, general, program);
            VK10.vkCmdBindPipeline(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            // P21: the terrain pipelines declare VK_DYNAMIC_STATE_FRONT_FACE. A main-view pass
            // over the borrowed present image runs under the inverted face (the viewport/scissor
            // flip is Lane 2's seats - the shell owns the pass bracket); shadow kinds draw into
            // the owned pair and keep the baked face. Issued at every bind: the state is dynamic,
            // and the seats that share this buffer issue their own at their binds.
            // #2087: the front face consumes the frame's latched flip value - the
            // same value the pass bracket's viewport seat latched - never a live
            // re-read of the borrow predicate, so the pair cannot split mid-frame.
            boolean flip = kindOrdinal < TerrainPassKind.SHADOW_SOLID.ordinal()
                    && FrameCoordinator.mainTargetFlipLatchedAny();
            org.lwjgl.vulkan.VK13.vkCmdSetFrontFace(commandBuffer,
                    org.soutalab.facet.vulkan.PresentFlip.frontFace(FRONT_FACE, flip));
            if (context.pipelineFragmentShadingRateSupported()) {
                VulkanContext.setFragmentShadingRate(commandBuffer, 1, 1);
            }
            // R-125 sampling instrument: armed draws bind the capture set family
            // through the capture pipeline layout; off, the production pair as before.
            long layout = captureFamilyArmed() ? capturePipelineLayout : pipelineLayout;
            long boundSet = captureFamilyArmed()
                    ? captureSets[slot][kindOrdinal][general ? 1 : 0]
                    : sets[slot][kindOrdinal][general ? 1 : 0];
            org.soutalab.facet.vulkan.DrawSampleAudit.noteBind(slot, kindOrdinal, general, boundSet, layout);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                java.nio.LongBuffer set = stack.longs(boundSet);
                VK10.vkCmdBindDescriptorSets(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                        layout, 0, set, null);
                ByteBuffer push = stack.malloc(PUSH_BYTES);
                ensureLightGrid(slot);
                writePushConstants(push);
                // The fragment stages read the push block too, to light merged faces.
                VK10.vkCmdPushConstants(commandBuffer, layout,
                        VK10.VK_SHADER_STAGE_VERTEX_BIT | VK10.VK_SHADER_STAGE_FRAGMENT_BIT, 0, push);
            }
            boundProgram = program;
        }
    }

    /** Snapshot the values supplied to the native terrain vertex shader. */
    public synchronized SelectionMatrixDump.Terrain selectionMatrixSnapshot(SelectionMatrixDump.Viewport viewport) {
        return new SelectionMatrixDump.Terrain(viewProj, cameraSection.x(), cameraSection.y(), cameraSection.z(),
                cameraSection.fracX(), cameraSection.fracY(), cameraSection.fracZ(), viewport);
    }

    private void keepPreparedLights(List<LightGridBuilder.PointLight> lights, double camX, double camY,
                                    double camZ) {
        int count = lights == null ? 0 : lights.size();
        for (int i = 0; i < count; i++) {
            LightGridBuilder.PointLight light = lights.get(i);
            if (i < preparedLights.size()) {
                preparedLights.get(i).set(light.x(), light.y(), light.z(), light.radius(),
                        light.red(), light.green(), light.blue(), light.intensity());
            } else {
                preparedLights.add(new LightGridBuilder.PointLight(light.x(), light.y(), light.z(),
                        light.radius(), light.red(), light.green(), light.blue(), light.intensity()));
            }
        }
        while (preparedLights.size() > count) {
            preparedLights.remove(preparedLights.size() - 1);
        }
        preparedLightCount = count;
        lightCenterX = camX;
        lightCenterY = camY;
        lightCenterZ = camZ;
        lightPrepareSeq++;
    }

    /**
     * Writes the latest prepare's light grid into {@code slot}'s buffers, once per prepare, and
     * publishes its light count for the push block. Called at a program bind, when the slot's
     * previous frame has finished with the buffers.
     */
    private synchronized void ensureLightGrid(int slot) {
        if (lightGridPrepare[slot] == lightPrepareSeq) {
            return;
        }
        lightGridPrepare[slot] = lightPrepareSeq;
        if (preparedLightCount == 0 && lightGridZeroed[slot]) {
            this.lightCount = 0;
            return;
        }
        MemorySegment lightSegment = mapped(lightBuffers[slot], LightGridBuilder.UBO_BYTES);
        MemorySegment maskSegment = mapped(maskBuffers[slot], LightGridBuilder.CLUSTER_MASK_BYTES);
        LightGridBuilder.Result result = LightGridBuilder.build(preparedLights, lightCenterX, lightCenterY,
                lightCenterZ, lightSegment, maskSegment);
        lightGridZeroed[slot] = (result.lightCount() == 0);
        this.lightCount = result.lightCount();
    }

    private void writePushConstants(ByteBuffer push) {
        writePushBlock(push, viewProj, cameraSection, gridOriginX, gridOriginY, gridOriginZ,
                lightCount, textureCellCount);
        push.position(0);
    }

    /**
     * Writes the 128-byte terrain push block with absolute {@link ByteBuffer}
     * puts (issue #1822 next27). The previous form created a fresh
     * {@code FloatBuffer} and {@code IntBuffer} view of the caller's buffer on
     * every program bind (~6-16 binds/frame); absolute puts at the same byte
     * offsets (float/int index x 4) write identical bytes in the buffer's own
     * byte order and allocate nothing.
     */
    static void writePushBlock(ByteBuffer push, float[] viewProj, CameraSection section,
                               int gridOriginX, int gridOriginY, int gridOriginZ,
                               int lightCount, int textureCellCount) {
        for (int i = 0; i < 16; i++) {
            push.putFloat(i * 4, viewProj[i]);
        }
        push.putInt(64, section.x());
        push.putInt(68, section.y());
        push.putInt(72, section.z());
        push.putInt(76, 0);
        // The grid origin rides as SECTION coordinates (CS-4): the shader
        // subtracts them from the quad's section in int32, exact at any
        // world coordinate. The block-coordinate origin is always a
        // multiple of 16 (sectionFloor minus whole cells), so the shift is
        // exact, negative origins included.
        push.putInt(80, gridOriginX >> 4);
        push.putInt(84, gridOriginY >> 4);
        push.putInt(88, gridOriginZ >> 4);
        push.putInt(92, 0);
        push.putInt(96, lightCount);
        push.putFloat(100, 0.0f);
        push.putInt(104, textureCellCount);
        push.putInt(108, 0);
        push.putFloat(112, section.fracX());
        push.putFloat(116, section.fracY());
        push.putFloat(120, section.fracZ());
        push.putFloat(124, 0.0f);
    }

    // ------------------------------------------------------------------
    // Programs, pipelines, descriptors
    // ------------------------------------------------------------------

    private void buildPrograms() {
        int[] axisWords = words(ModShaderCompiler.compile(vertexCaptureArmed
                ? Lane1Shaders.AXIS_VERTEX_CAPTURE : Lane1Shaders.AXIS_VERTEX, true));
        int[] generalWords = words(ModShaderCompiler.compile(vertexCaptureArmed
                ? Lane1Shaders.GENERAL_VERTEX_CAPTURE : Lane1Shaders.GENERAL_VERTEX, true));
        // R-125 sampling instrument Part A: when armed, the capture fragment variants
        // replace the production fragment stages (same vertex stages, same shading);
        // when off, the production sources compile exactly as before.
        int[] fragmentWords = words(ModShaderCompiler.compile(k21CaptureArmed
                ? Lane1Shaders.TERRAIN_FRAGMENT_K21 : fragmentCaptureArmed
                ? Lane1Shaders.TERRAIN_FRAGMENT_FRAGLIGHT : sampleCaptureArmed
                ? Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE : Lane1Shaders.TERRAIN_FRAGMENT, false));
        int[] cutoutFragmentWords = words(ModShaderCompiler.compile(sampleCaptureArmed
                ? Lane1Shaders.TERRAIN_FRAGMENT_CUTOUT_CAPTURE : Lane1Shaders.TERRAIN_FRAGMENT_CUTOUT, false));
        int[] generalFragmentWords = words(ModShaderCompiler.compile(k21CaptureArmed
                ? Lane1Shaders.GENERAL_FRAGMENT_K21 : fragmentCaptureArmed
                ? Lane1Shaders.GENERAL_FRAGMENT_FRAGLIGHT : sampleCaptureArmed
                ? Lane1Shaders.GENERAL_FRAGMENT_CAPTURE : Lane1Shaders.GENERAL_FRAGMENT, false));
        // SOLID (kind == 0) has alphaCutoff == 0.0: bind dedicated no-discard Early-Z variants
        // when capture is off so hardware Early-Z / Hi-Z stays active on both dGPU and iGPU.
        int[] solidFragmentWords = (sampleCaptureArmed || fragmentCaptureArmed || k21CaptureArmed)
                ? fragmentWords
                : words(ModShaderCompiler.compile(Lane1Shaders.TERRAIN_FRAGMENT_OPAQUE, false));
        int[] solidGeneralFragmentWords = (sampleCaptureArmed || fragmentCaptureArmed || k21CaptureArmed)
                ? generalFragmentWords
                : words(ModShaderCompiler.compile(Lane1Shaders.GENERAL_FRAGMENT_OPAQUE, false));
        boolean buildNoLight = !captureFamilyArmed();
        boolean fp16NoLight = buildNoLight && context.shaderFloat16Enabled();
        int[] noLightAxisWords = buildNoLight
                ? words(ModShaderCompiler.compile(Lane1Shaders.AXIS_VERTEX_NO_DYNLIGHT, true)) : axisWords;
        int[] noLightAxisSolidWords = buildNoLight
                ? words(ModShaderCompiler.compile(Lane1Shaders.AXIS_VERTEX_OPAQUE_NO_DYNLIGHT, true)) : noLightAxisWords;
        int[] noLightAxisCutoutWords = buildNoLight
                ? words(ModShaderCompiler.compile(Lane1Shaders.AXIS_VERTEX_CUTOUT_NO_DYNLIGHT, true)) : noLightAxisWords;
        int[] noLightGeneralWords = buildNoLight
                ? words(ModShaderCompiler.compile(Lane1Shaders.GENERAL_VERTEX_NO_DYNLIGHT, true)) : generalWords;
        int[] noLightFragmentWords = buildNoLight
                ? words(ModShaderCompiler.compile(fp16NoLight
                        ? Lane1Shaders.fp16NoDynLightFragment(Lane1Shaders.TERRAIN_FRAGMENT_NO_DYNLIGHT)
                        : Lane1Shaders.TERRAIN_FRAGMENT_NO_DYNLIGHT, false)) : fragmentWords;
        int[] noLightCutoutFragmentWords = buildNoLight
                ? words(ModShaderCompiler.compile(fp16NoLight
                        ? Lane1Shaders.fp16NoDynLightFragment(Lane1Shaders.TERRAIN_FRAGMENT_CUTOUT_NO_DYNLIGHT)
                        : Lane1Shaders.TERRAIN_FRAGMENT_CUTOUT_NO_DYNLIGHT, false)) : cutoutFragmentWords;
        // q-2461 fragment diagnostic: when facet.debug.cutoutFragDiag names a
        // variant, the general NO_DYNLIGHT fragment stage is that variant
        // (fp16 conversion skipped; the diagnostic is a measurement instrument).
        String cutoutFragDiag = org.soutalab.facet.vulkan.CutoutStreamCensus.fragDiag();
        int[] noLightGeneralFragmentWords = buildNoLight
                ? words(ModShaderCompiler.compile(!cutoutFragDiag.isEmpty()
                        ? Lane1Shaders.cutoutFragDiagFragment(
                                Lane1Shaders.GENERAL_FRAGMENT_NO_DYNLIGHT, cutoutFragDiag)
                        : fp16NoLight
                        ? Lane1Shaders.fp16NoDynLightFragment(Lane1Shaders.GENERAL_FRAGMENT_NO_DYNLIGHT)
                        : Lane1Shaders.GENERAL_FRAGMENT_NO_DYNLIGHT, false)) : generalFragmentWords;
        int[] noLightSolidFragmentWords = buildNoLight
                ? words(ModShaderCompiler.compile(fp16NoLight
                        ? Lane1Shaders.fp16NoDynLightFragment(Lane1Shaders.TERRAIN_FRAGMENT_OPAQUE_NO_DYNLIGHT)
                        : Lane1Shaders.TERRAIN_FRAGMENT_OPAQUE_NO_DYNLIGHT, false)) : solidFragmentWords;
        int[] noLightSolidGeneralFragmentWords = buildNoLight
                ? words(ModShaderCompiler.compile(fp16NoLight
                        ? Lane1Shaders.fp16NoDynLightFragment(Lane1Shaders.GENERAL_FRAGMENT_OPAQUE_NO_DYNLIGHT)
                        : Lane1Shaders.GENERAL_FRAGMENT_OPAQUE_NO_DYNLIGHT, false)) : solidGeneralFragmentWords;
        AttachmentFormatKey formats = AttachmentFormatKey.of(
                new int[]{context.facet$frameColorFormat()}, VulkanFormatDepth(), 0);
        DescriptorBindingPlan plan = captureFamilyArmed() ? captureBindingPlan(sampleCaptureArmed, vertexCaptureArmed, fragmentCaptureArmed, k21CaptureArmed) : bindingPlan();
        for (int kind = 0; kind < KIND_COUNT; kind++) {
            TerrainPassKind passKind = TerrainPassKind.values()[kind];
            boolean solid = kind == 0;
            boolean cutout = kind == 1;
            boolean translucent = kind == 2;
            BlendStateSpec blend = BlendStateSpec.uniform(
                    translucent ? AttachmentBlendSpec.alphaBlend() : AttachmentBlendSpec.opaque(), 1);
            // The records carry the cull decision the pipelines are built with
            // (pipelineFor reads faceCullEnabled and nothing else): the axis stream
            // culls back faces - its winding guarantee (see pipelineFor) makes every
            // packed quad front-facing from its outward side only. The general stream
            // likewise culls back faces for every kind, matching vanilla OpenGL's
            // GL_CULL_FACE and FacetPackCompiler (whose terrain programs cull for
            // every non-shadow kind, gbuffers_water included): cross-model plants
            // (tallgrass, flowers) bake coplanar front/back quad pairs with mirrored
            // UVs, so leaving culling off causes 1-ULP Z-fighting flicker while moving.
            // TRANSLUCENT general draws cull too: the liquid top surface is a
            // single-sided quad wound for viewing from above, and vanilla does not
            // draw its underside - keeping culling off here rendered the bright
            // saturated water surface from underwater at ~2.1x vanilla's blue
            // (item 28, leg727/leg743).
            axisPrograms[kind] = new TerrainStageProgram(passKind,
                    SpirvModuleBundle.of(axisWords,
                            solid ? solidFragmentWords : cutout ? cutoutFragmentWords : fragmentWords),
                    formats, blend,
                    alphaCutoff(kind), !translucent, true, plan);
            generalPrograms[kind] = new TerrainStageProgram(passKind,
                    SpirvModuleBundle.of(generalWords, solid ? solidGeneralFragmentWords : generalFragmentWords), formats, blend,
                    alphaCutoff(kind), !translucent, true, plan);
            axisNoLightPrograms[kind] = buildNoLight
                    ? new TerrainStageProgram(passKind,
                            SpirvModuleBundle.of(
                                    solid ? noLightAxisSolidWords : cutout ? noLightAxisCutoutWords : noLightAxisWords,
                                    solid ? noLightSolidFragmentWords : cutout ? noLightCutoutFragmentWords : noLightFragmentWords),
                            formats, blend, alphaCutoff(kind), !translucent, true, plan)
                    : axisPrograms[kind];
            generalNoLightPrograms[kind] = buildNoLight
                    ? new TerrainStageProgram(passKind,
                            SpirvModuleBundle.of(noLightGeneralWords, solid ? noLightSolidGeneralFragmentWords : noLightGeneralFragmentWords),
                            formats, blend, alphaCutoff(kind), !translucent, true, plan)
                    : generalPrograms[kind];
        }
    }

    /**
     * Whether the Wave 23 NO_DYNLIGHT program may be selected for this frame. The
     * decision keys on the prepared light count, not {@code lightCount}:
     * {@code prepareFrame} resets {@code lightCount} to 0 and the real count is only
     * published inside {@code ensureLightGrid} during the bind, after the program has
     * been chosen, so the frame's first bind would always select the no-dynamic-light
     * program. {@code preparedLightCount} is set by {@code keepPreparedLights} in
     * {@code prepareFrame}, before any bind. A frame whose prepared lights all fail to
     * place in the grid takes the lit program with a published count of 0, which its
     * shader early-outs handle correctly.
     */
    static boolean noDynLightSelected(int preparedLightCount, boolean captureArmed,
                                      boolean programBuilt) {
        return preparedLightCount <= 0 && !captureArmed && programBuilt;
    }

    private TerrainStageProgram axisProgramFor(int kindOrdinal) {
        return noDynLightSelected(this.preparedLightCount, captureFamilyArmed(),
                axisNoLightPrograms[kindOrdinal] != null)
                ? axisNoLightPrograms[kindOrdinal] : axisPrograms[kindOrdinal];
    }

    private TerrainStageProgram generalProgramFor(int kindOrdinal) {
        return noDynLightSelected(this.preparedLightCount, captureFamilyArmed(),
                generalNoLightPrograms[kindOrdinal] != null)
                ? generalNoLightPrograms[kindOrdinal] : generalPrograms[kindOrdinal];
    }

    private static int VulkanFormatDepth() {
        return org.soutalab.facet.vulkan.VulkanDepthFormat.chosen();
    }

    static DescriptorBindingPlan bindingPlan() {
        EnumSet<ShaderStage> vertex = EnumSet.of(ShaderStage.VERTEX);
        EnumSet<ShaderStage> fragment = EnumSet.of(ShaderStage.FRAGMENT);
        List<DescriptorBindingPlan.Binding> bindings = new ArrayList<>();
        bindings.add(new DescriptorBindingPlan.Binding(0, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(1, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(2, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(3, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        // The light grid (4, 5) and the light-map table (11) are read by the fragment stages
        // too, which light merged faces near a dynamic light.
        EnumSet<ShaderStage> vertexAndFragment = EnumSet.of(ShaderStage.VERTEX, ShaderStage.FRAGMENT);
        bindings.add(new DescriptorBindingPlan.Binding(4, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertexAndFragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(5, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertexAndFragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(6, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER, fragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(7, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER, vertexAndFragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(8, DescriptorBindingPlan.Kind.UNIFORM_BUFFER, vertexAndFragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(9, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        // C3-LUT: read by the two built-in vertex shaders, and by the fragment
        // stages for merged faces near a dynamic light; the fragment stages keep
        // their binding-7 declarations but do not sample it on the built-in path.
        bindings.add(new DescriptorBindingPlan.Binding(LIGHT_LUT_BINDING,
                DescriptorBindingPlan.Kind.UNIFORM_BUFFER, vertexAndFragment, 1));
        return new DescriptorBindingPlan(bindings);
    }

    /** The production plan plus the capture buffer's binding (R-125 sampling instrument). */
    static DescriptorBindingPlan captureBindingPlan() {
        return captureBindingPlan(true, false);
    }

    private static DescriptorBindingPlan captureBindingPlan(boolean sampleCapture, boolean vertexCapture) {
        return captureBindingPlan(sampleCapture, vertexCapture, false);
    }

    private static DescriptorBindingPlan captureBindingPlan(boolean sampleCapture, boolean vertexCapture,
                                                              boolean fragmentCapture) {
        return captureBindingPlan(sampleCapture, vertexCapture, fragmentCapture, false);
    }

    private static DescriptorBindingPlan captureBindingPlan(boolean sampleCapture, boolean vertexCapture,
                                                              boolean fragmentCapture, boolean k21Capture) {
        List<DescriptorBindingPlan.Binding> bindings = new ArrayList<>(bindingPlan().bindings());
        if (sampleCapture) {
            bindings.add(new DescriptorBindingPlan.Binding(SampledTexelCapture.CAPTURE_BINDING,
                    DescriptorBindingPlan.Kind.STORAGE_BUFFER, EnumSet.of(ShaderStage.FRAGMENT), 1));
        }
        if (vertexCapture) {
            bindings.add(new DescriptorBindingPlan.Binding(VertexLightCapture.CAPTURE_BINDING,
                    DescriptorBindingPlan.Kind.STORAGE_BUFFER, EnumSet.of(ShaderStage.VERTEX), 1));
        }
        if (fragmentCapture) {
            bindings.add(new DescriptorBindingPlan.Binding(FragmentLightCapture.CAPTURE_BINDING,
                    DescriptorBindingPlan.Kind.STORAGE_BUFFER, EnumSet.of(ShaderStage.FRAGMENT), 1));
        }
        if (k21Capture) {
            bindings.add(new DescriptorBindingPlan.Binding(K21FragmentCapture.CAPTURE_BINDING,
                    DescriptorBindingPlan.Kind.STORAGE_BUFFER, EnumSet.of(ShaderStage.FRAGMENT), 1));
        }
        return new DescriptorBindingPlan(bindings);
    }

    private static int[] words(byte[] spirv) {
        int[] words = new int[spirv.length / 4];
        ByteBuffer buffer = ByteBuffer.wrap(spirv).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buffer.asIntBuffer().get(words);
        return words;
    }

    /**
     * Cache key for {@link #shaderModules}: equality compares the complete SPIR-V
     * word sequence. The previous {@code (long) spirvWords.hashCode() << 32 |
     * length} key used {@code int[]}'s identity hash, so equal-content modules from
     * recompiled word arrays missed the cache and an identity-hash collision at
     * equal length could alias two modules. The constructor clones the words so
     * mutation of the caller's array after keying cannot corrupt the key.
     */
    static final class ShaderModuleKey {
        private final int[] words;
        private final int hash;

        ShaderModuleKey(int[] words) {
            this.words = words.clone();
            this.hash = Arrays.hashCode(this.words);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof ShaderModuleKey key)) {
                return false;
            }
            return this.hash == key.hash && Arrays.equals(this.words, key.words);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }
    }

    /**
     * Cache hit/miss core of {@link #shaderModule(int[])}: looks the words up by
     * their full-content key, creates only on a miss, and stores the created handle
     * only after creation succeeds. Package-private so the cache contract is
     * testable without a Vulkan device; callers hold this frontend's monitor
     * (the map is a plain {@link HashMap}).
     */
    static long cachedShaderModule(Map<ShaderModuleKey, Long> cache, int[] words,
            LongSupplier creator) {
        ShaderModuleKey key = new ShaderModuleKey(words);
        Long existing = cache.get(key);
        if (existing != null) {
            return existing;
        }
        long module = creator.getAsLong();
        cache.put(key, module);
        return module;
    }

    private long shaderModule(int[] spirvWords) {
        return cachedShaderModule(this.shaderModules, spirvWords,
                () -> createShaderModule(spirvWords));
    }

    private long createShaderModule(int[] spirvWords) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer code = stack.malloc(spirvWords.length * 4);
            code.asIntBuffer().put(spirvWords);
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateShaderModule(context.device(), info, null, out), "create terrain shader module");
            return out.get(0);
        }
    }

    /**
     * The cull mode the pipeline for {@code program} is built with, derived from the
     * program record alone: {@code faceCullEnabled} maps to back-face culling, disabled
     * maps to no culling. This is the only place the record's cull declaration becomes
     * pipeline state, so the declared value and the built pipeline cannot diverge
     * (BH17-C3: the axis records declared no culling while this seat hardcoded it on).
     */
    /**
     * R-287 residual seat 1: whether the pass kind runs under the reversed-depth
     * compare. Main-view kinds only - shadow kinds keep the forward compare
     * (their projection and clear stay forward even while FP2's ReversedZ is in
     * force for the main pass).
     */
    static boolean isReversedDepth(int kindOrdinal, int clipDepthMode) {
        return kindOrdinal < TerrainPassKind.SHADOW_SOLID.ordinal()
                && clipDepthMode == org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE;
    }

    /** The terrain depth compare for the depth convention in force. */
    static int depthCompareOp(boolean reversedDepth) {
        return reversedDepth
                ? VK10.VK_COMPARE_OP_GREATER_OR_EQUAL
                : VK10.VK_COMPARE_OP_LESS_OR_EQUAL;
    }

    static int cullModeFor(TerrainStageProgram program) {
        return program.faceCullEnabled()
                ? VK10.VK_CULL_MODE_BACK_BIT
                : VK10.VK_CULL_MODE_NONE;
    }

    private long pipelineFor(int colorFormat, int depthFormat, int kindOrdinal, boolean general,
                             TerrainStageProgram program) {
        // R-287 residual seat 1: under a live GL_ZERO_TO_ONE clip control (FP2
        // ReversedZ, enabled per frame inside renderWorldPass) the frame's depth
        // is cleared to 0.0 and guest depth already spans [0, w], so the terrain
        // compare must flip to GREATER_OR_EQUAL - with LESS_OR_EQUAL every
        // fragment (z > 0.0) fails against the 0.0 clear and vanilla terrain
        // vanishes. The mode is part of the pipeline key because the compare is
        // baked at creation; the two variants coexist and the bind-time read
        // picks the one matching the state in force for this pass. Shadow kinds
        // are excluded (DESIGN-R287-RESIDUAL-BY-NEON-2026-12-03 bundle 1): the
        // shadow pass runs its own forward ortho projection and 1.0 clear.
        boolean reversedDepth = isReversedDepth(kindOrdinal,
                org.soutalab.facet.vulkan.ClipControlState.current().depthMode());
        if (reversedDepth) {
            org.soutalab.facet.vulkan.R287DepthCensus.noteLane1ReversedBind();
        }
        boolean noDynLight = program == axisNoLightPrograms[kindOrdinal]
                || program == generalNoLightPrograms[kindOrdinal];
        long packed = pipelinePackedKey(colorFormat, depthFormat, kindOrdinal, general,
                reversedDepth, noDynLight);
        if (packed >= 0L) {
            long cached = pipelines.get(packed);
            if (cached != -1L || pipelines.containsKey(packed)) {
                return cached;
            }
        } else {
            pipelineLookup.set(colorFormat, depthFormat, kindOrdinal, general, reversedDepth, noDynLight);
            long cached = pipelineFallback.getLong(pipelineLookup);
            if (cached != 0L || pipelineFallback.containsKey(pipelineLookup)) {
                return cached;
            }
        }
        PipelineKey key = packed >= 0L ? null : pipelineLookup.copy();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(2, stack);
            stages.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK10.VK_SHADER_STAGE_VERTEX_BIT)
                    .module(shaderModule(program.spirv().vertexWords()))
                    .pName(stack.UTF8("main"));
            stages.get(1)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                    .stage(VK10.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(shaderModule(program.spirv().fragmentWords()))
                    .pName(stack.UTF8("main"));
            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO);
            VkPipelineInputAssemblyStateCreateInfo assembly = VkPipelineInputAssemblyStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO)
                    .topology(VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO)
                    .viewportCount(1)
                    .scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO)
                    .polygonMode(VK10.VK_POLYGON_MODE_FILL)
                    // The cull mode comes from the program record alone (cullModeFor):
                    // the record is the single source of truth for pipeline state. The
                    // axis records carry faceCullEnabled because the vertex stage mirrors
                    // the corner U by word0 bit 20 (negativeFacing), so every packed quad
                    // winds CCW from its outward side (transmission item 14). That CCW is
                    // OpenGL's: the framebuffer test needs FRONT_FACE
                    // (VK_FRONT_FACE_CLOCKWISE). The general records leave culling off:
                    // that stream carries arbitrary model geometry and stays double-sided.
                    .cullMode(cullModeFor(program))
                    .frontFace(FRONT_FACE)
                    .lineWidth(1.0f);
            VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO)
                    .rasterizationSamples(VK10.VK_SAMPLE_COUNT_1_BIT);
            VkPipelineDepthStencilStateCreateInfo depth = VkPipelineDepthStencilStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO)
                    .depthTestEnable(true)
                    .depthWriteEnable(program.depthWrite())
                    // LESS_OR_EQUAL is the vanilla terrain compare: Minecraft itself
                    // sets depthFunc(515) (GL_LEQUAL) at startup and the terrain pass
                    // never switches it (SOL-XA-COLOR-2026-11-30 line 19; RenderGlobal
                    // line 703 also restores 515 explicitly). The LESS baked here before
                    // rested on ZFIGHT-STATIC-HUNT-2026-11-30 section 1, whose source
                    // set missed Minecraft.java; under LESS every exactly coplanar
                    // later quad (grass_side_overlay over grass_side, R-363) is
                    // discarded, where vanilla's LEQUAL lets the later draw win.
                    // Restored by the NEON-R363-DUAL-SPRITE-2026-12-02 ruling;
                    // pinned by TerrainDepthFuncContractTest.
                    // R-287 residual seat 1: that vanilla form holds only while
                    // the clip depth mode is NEGATIVE_ONE_TO_ONE. Under
                    // ZERO_TO_ONE (FP2 ReversedZ) the mirrored compare is
                    // GREATER_OR_EQUAL - the reversed-depth twin of LEQUAL,
                    // keeping the coplanar-later-draw-wins semantics.
                    .depthCompareOp(depthCompareOp(reversedDepth))
                    .depthBoundsTestEnable(false)
                    .stencilTestEnable(false);
            AttachmentBlendSpec blendSpec = program.blendSpec().forAttachment(0);
            boolean dualSrc = this.context != null && this.context.dualSrcBlendEnabled();
            VkPipelineColorBlendAttachmentState.Buffer attachment =
                    VkPipelineColorBlendAttachmentState.calloc(1, stack);
            attachment.get(0)
                    .blendEnable(blendSpec.blendEnabled())
                    .srcColorBlendFactor(blendFactor(blendSpec.srcColorFactor(), dualSrc))
                    .dstColorBlendFactor(blendFactor(blendSpec.dstColorFactor(), dualSrc))
                    .colorBlendOp(blendOp(blendSpec.colorOp()))
                    .srcAlphaBlendFactor(blendFactor(blendSpec.srcAlphaFactor(), dualSrc))
                    .dstAlphaBlendFactor(blendFactor(blendSpec.dstAlphaFactor(), dualSrc))
                    .alphaBlendOp(blendOp(blendSpec.alphaOp()))
                    .colorWriteMask(blendSpec.colorWriteMask());
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .pAttachments(attachment);
            IntBuffer dynamicStates = context.pipelineFragmentShadingRateSupported()
                    ? stack.ints(VK10.VK_DYNAMIC_STATE_VIEWPORT,
                            VK10.VK_DYNAMIC_STATE_SCISSOR,
                            org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_FRONT_FACE,
                            org.lwjgl.vulkan.KHRFragmentShadingRate.VK_DYNAMIC_STATE_FRAGMENT_SHADING_RATE_KHR)
                    : stack.ints(VK10.VK_DYNAMIC_STATE_VIEWPORT,
                            VK10.VK_DYNAMIC_STATE_SCISSOR,
                            org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_FRONT_FACE);
            org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo dynamic =
                    org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                            .pDynamicStates(dynamicStates);
            VkPipelineRenderingCreateInfo rendering = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType(VK13.VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO)
                    .colorAttachmentCount(1)
                    .pColorAttachmentFormats(stack.ints(colorFormat))
                    .depthAttachmentFormat(depthFormat)
                    .stencilAttachmentFormat(VulkanDepthFormat.hasStencil(depthFormat)
                            ? depthFormat : VK10.VK_FORMAT_UNDEFINED);
            VkGraphicsPipelineCreateInfo.Buffer createInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            createInfo.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pNext(rendering.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(assembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(raster)
                    .pMultisampleState(multisample)
                    .pDepthStencilState(depth)
                    .pColorBlendState(blend)
                    .pDynamicState(dynamic)
                    .layout(captureFamilyArmed() ? capturePipelineLayout : pipelineLayout);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(PipelineCreateCensus.createGraphicsUncached(context.device(),
                    createInfo, out, "lane1-terrain"), "create lane1 terrain pipeline");
            long pipeline = out.get(0);
            if (packed >= 0L) {
                pipelines.put(packed, pipeline);
            } else {
                pipelineFallback.put(key, pipeline);
            }
            return pipeline;
        }
    }

    static int blendFactor(BlendFactor factor, boolean dualSrcBlendEnabled) {
        return switch (factor) {
            case ZERO -> VK10.VK_BLEND_FACTOR_ZERO;
            case ONE -> VK10.VK_BLEND_FACTOR_ONE;
            case SRC_COLOR -> VK10.VK_BLEND_FACTOR_SRC_COLOR;
            case ONE_MINUS_SRC_COLOR -> VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case DST_COLOR -> VK10.VK_BLEND_FACTOR_DST_COLOR;
            case ONE_MINUS_DST_COLOR -> VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case SRC_ALPHA -> VK10.VK_BLEND_FACTOR_SRC_ALPHA;
            case ONE_MINUS_SRC_ALPHA -> VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case DST_ALPHA -> VK10.VK_BLEND_FACTOR_DST_ALPHA;
            case ONE_MINUS_DST_ALPHA -> VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case SRC_ALPHA_SATURATE -> VK10.VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            case CONSTANT_COLOR -> VK10.VK_BLEND_FACTOR_CONSTANT_COLOR;
            case ONE_MINUS_CONSTANT_COLOR -> VK10.VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
            case CONSTANT_ALPHA -> VK10.VK_BLEND_FACTOR_CONSTANT_ALPHA;
            case ONE_MINUS_CONSTANT_ALPHA -> VK10.VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
            case SRC1_COLOR -> dualSrcBlendEnabled
                    ? VK10.VK_BLEND_FACTOR_SRC1_COLOR : VK10.VK_BLEND_FACTOR_ONE;
            case ONE_MINUS_SRC1_COLOR -> dualSrcBlendEnabled
                    ? VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC1_COLOR : VK10.VK_BLEND_FACTOR_ONE;
            case SRC1_ALPHA -> dualSrcBlendEnabled
                    ? VK10.VK_BLEND_FACTOR_SRC1_ALPHA : VK10.VK_BLEND_FACTOR_ONE;
            case ONE_MINUS_SRC1_ALPHA -> dualSrcBlendEnabled
                    ? VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC1_ALPHA : VK10.VK_BLEND_FACTOR_ONE;
        };
    }

    private static int blendOp(BlendOp op) {
        return switch (op) {
            case ADD -> VK10.VK_BLEND_OP_ADD;
            case SUBTRACT -> VK10.VK_BLEND_OP_SUBTRACT;
            case REVERSE_SUBTRACT -> VK10.VK_BLEND_OP_REVERSE_SUBTRACT;
            case MIN -> VK10.VK_BLEND_OP_MIN;
            case MAX -> VK10.VK_BLEND_OP_MAX;
        };
    }

    /** One VkDescriptorSetLayoutBinding row, derived from the binding plan. */
    record SetLayoutBinding(int binding, int descriptorType, int descriptorCount, int stageFlags) {
    }

    /**
     * The set layout rows for the production ({@code capture=false}) or capture family, generated
     * from {@link #bindingPlan()} / {@link #captureBindingPlan()} so the Vulkan layout can never
     * drift from the plan again. The hand-written stageFlags this replaced gave bindings 7
     * (lightMap) and 8 (FogBlock) FRAGMENT only while the vertex shader reads both — a
     * VUID-VkGraphicsPipelineCreateInfo-layout-00756 violation that hid the lightmap from the
     * vertex stage and rendered vanilla terrain black (q-facet-v040-0913).
     */
    static List<SetLayoutBinding> setLayoutBindings(boolean capture) {
        return setLayoutBindings(capture ? captureBindingPlan() : bindingPlan());
    }

    static List<SetLayoutBinding> setLayoutBindings(DescriptorBindingPlan plan) {
        List<SetLayoutBinding> rows = new ArrayList<>();
        for (DescriptorBindingPlan.Binding binding : plan.bindings()) {
            rows.add(new SetLayoutBinding(binding.binding(), descriptorType(binding.kind()),
                    binding.descriptorCount(), stageFlags(binding.stages())));
        }
        return rows;
    }

    private static int descriptorType(DescriptorBindingPlan.Kind kind) {
        return switch (kind) {
            case STORAGE_BUFFER -> VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            case COMBINED_IMAGE_SAMPLER -> VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
            case UNIFORM_BUFFER -> VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case SAMPLER -> VK10.VK_DESCRIPTOR_TYPE_SAMPLER;
            case SAMPLED_IMAGE -> VK10.VK_DESCRIPTOR_TYPE_SAMPLED_IMAGE;
            case STORAGE_IMAGE -> VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE;
        };
    }

    private static int stageFlags(EnumSet<ShaderStage> stages) {
        int flags = 0;
        for (ShaderStage stage : stages) {
            flags |= switch (stage) {
                case VERTEX -> VK10.VK_SHADER_STAGE_VERTEX_BIT;
                case FRAGMENT -> VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
                case GEOMETRY -> VK10.VK_SHADER_STAGE_GEOMETRY_BIT;
                case COMPUTE -> VK10.VK_SHADER_STAGE_COMPUTE_BIT;
            };
        }
        return flags;
    }

    /** Capture-family layout for the actually-armed captures (q-0909 semantic port). */
    private long createSetLayout(boolean sampleCapture, boolean vertexCapture, boolean fragmentCapture) {
        return createSetLayout(sampleCapture, vertexCapture, fragmentCapture, false);
    }

    private long createSetLayout(boolean sampleCapture, boolean vertexCapture, boolean fragmentCapture,
                                   boolean k21Capture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            List<SetLayoutBinding> rows = setLayoutBindings(captureBindingPlan(sampleCapture, vertexCapture, fragmentCapture, k21Capture));
            VkDescriptorSetLayoutBinding.Buffer layoutBindings =
                    VkDescriptorSetLayoutBinding.calloc(rows.size(), stack);
            for (int i = 0; i < rows.size(); i++) {
                SetLayoutBinding row = rows.get(i);
                layoutBindings.get(i)
                        .binding(row.binding())
                        .descriptorCount(row.descriptorCount())
                        .descriptorType(row.descriptorType())
                        .stageFlags(row.stageFlags());
            }
            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(layoutBindings);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateDescriptorSetLayout(context.device(), info, null, out),
                    "create lane1 capture set layout");
            return out.get(0);
        }
    }

    private long createSetLayout(boolean capture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            List<SetLayoutBinding> rows = setLayoutBindings(capture);
            VkDescriptorSetLayoutBinding.Buffer layoutBindings =
                    VkDescriptorSetLayoutBinding.calloc(rows.size(), stack);
            for (int i = 0; i < rows.size(); i++) {
                SetLayoutBinding row = rows.get(i);
                layoutBindings.get(i)
                        .binding(row.binding())
                        .descriptorCount(row.descriptorCount())
                        .descriptorType(row.descriptorType())
                        .stageFlags(row.stageFlags());
            }
            VkDescriptorSetLayoutCreateInfo info = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                    .pBindings(layoutBindings);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateDescriptorSetLayout(context.device(), info, null, out),
                    "create lane1 set layout");
            return out.get(0);
        }
    }

    private long createPipelineLayout(long layout) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPushConstantRange.Buffer range = VkPushConstantRange.calloc(1, stack);
            range.get(0)
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT | VK10.VK_SHADER_STAGE_FRAGMENT_BIT)
                    .offset(0)
                    .size(PUSH_BYTES);
            VkPipelineLayoutCreateInfo info = VkPipelineLayoutCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                    .pSetLayouts(stack.longs(layout))
                    .pPushConstantRanges(range);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreatePipelineLayout(context.device(), info, null, out),
                    "create lane1 pipeline layout");
            return out.get(0);
        }
    }

    private long createDescriptorPool(boolean capture, boolean vertexCapture, boolean fragmentCapture) {
        return createDescriptorPool(capture, vertexCapture, fragmentCapture, false);
    }

    private long createDescriptorPool(boolean capture, boolean vertexCapture, boolean fragmentCapture,
                                        boolean k21Capture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int setCount = FRAME_SLOTS * KIND_COUNT * 2;
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            // Seven storage buffers per production set; the capture family adds the
            // binding-10 capture buffer as an eighth.
            sizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(setCount * (7 + (capture ? 1 : 0) + (vertexCapture ? 1 : 0) + (fragmentCapture ? 1 : 0) + (k21Capture ? 1 : 0)));
            sizes.get(1).type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(setCount * 2);
            // Two uniform buffers per set: FogBlock (binding 8) and the C3-LUT light LUT (binding 11).
            sizes.get(2).type(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(setCount * 2);
            VkDescriptorPoolCreateInfo info = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                    .maxSets(setCount)
                    .pPoolSizes(sizes);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateDescriptorPool(context.device(), info, null, out),
                    "create lane1 descriptor pool");
            return out.get(0);
        }
    }

    private void allocateSets(long[][][] target, long layout, long pool) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int setCount = FRAME_SLOTS * KIND_COUNT * 2;
            java.nio.LongBuffer layouts = stack.mallocLong(setCount);
            for (int i = 0; i < setCount; i++) {
                layouts.put(i, layout);
            }
            VkDescriptorSetAllocateInfo info = VkDescriptorSetAllocateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                    .descriptorPool(pool)
                    .pSetLayouts(layouts);
            java.nio.LongBuffer out = stack.mallocLong(setCount);
            check(VK10.vkAllocateDescriptorSets(context.device(), info, out), "allocate lane1 sets");
            int index = 0;
            for (int slot = 0; slot < FRAME_SLOTS; slot++) {
                for (int kind = 0; kind < KIND_COUNT; kind++) {
                    for (int stream = 0; stream < 2; stream++) {
                        target[slot][kind][stream] = out.get(index++);
                    }
                }
            }
        }
    }

    private void writeBufferDescriptors(long[][][] target, boolean capture, boolean vertexCapture, boolean fragmentCapture) {
        writeBufferDescriptors(target, capture, vertexCapture, fragmentCapture, false);
    }

    private void writeBufferDescriptors(long[][][] target, boolean capture, boolean vertexCapture, boolean fragmentCapture, boolean k21Capture) {
        // One stack frame and one vkUpdateDescriptorSets per set (q-facet-v040-1333): every
        // write and its buffer-info live on the stack until the update call, so building all
        // FRAME_SLOTS x KIND_COUNT x 2 sets first held 33-44 KiB in one scope. Per set it is
        // 9-12 writes, about 1 KiB, and the update consumes them before the frame pops.
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            for (int kind = 0; kind < KIND_COUNT; kind++) {
                for (int stream = 0; stream < 2; stream++) {
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        List<VkWriteDescriptorSet> writes = new ArrayList<>();
                        long set = target[slot][kind][stream];
                        writes.add(bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                        writes.add(bufferWrite(stack, set, 1, stream == 0
                                ? axisSpace.bufferHandle() : generalSpace.bufferHandle(),
                                stream == 0 ? AXIS_SLAB_BYTES : GENERAL_SLAB_BYTES));
                        writes.add(bufferWrite(stack, set, 2, auxSpace.bufferHandle(), AUX_SLAB_BYTES));
                        writes.add(bufferWrite(stack, set, 3, textureCellBuffer.buffer(), TEXTURE_CELL_BYTES));
                        writes.add(bufferWrite(stack, set, 9, textureRectBuffer.buffer(), TEXTURE_RECT_BYTES));
                        writes.add(bufferWrite(stack, set, 4, lightBuffers[slot].buffer(),
                                LightGridBuilder.UBO_BYTES));
                        writes.add(bufferWrite(stack, set, 5, maskBuffers[slot].buffer(),
                                LightGridBuilder.CLUSTER_MASK_BYTES));
                        writes.add(uniformBufferWrite(stack, set, 8, fogBuffers[kind].buffer(), FOG_BYTES));
                        writes.add(uniformBufferWrite(stack, set, LIGHT_LUT_BINDING,
                                lightLutBuffer.buffer(), LIGHT_LUT_BYTES));
                        if (capture) {
                            writes.add(bufferWrite(stack, set, SampledTexelCapture.CAPTURE_BINDING,
                                    sampleCaptureBuffer.buffer(), SampledTexelCapture.BUFFER_BYTES));
                        }
                        if (vertexCapture) {
                            writes.add(bufferWrite(stack, set, VertexLightCapture.CAPTURE_BINDING,
                                    vertexCaptureBuffer.buffer(), VertexLightCapture.BUFFER_BYTES));
                        }
                        if (fragmentCapture) {
                            writes.add(bufferWrite(stack, set, FragmentLightCapture.CAPTURE_BINDING,
                                    fragmentCaptureBuffer.buffer(), FragmentLightCapture.BUFFER_BYTES));
                        }
                        if (k21Capture) {
                            writes.add(bufferWrite(stack, set, K21FragmentCapture.CAPTURE_BINDING,
                                    k21CaptureBuffer.buffer(), K21FragmentCapture.BUFFER_BYTES));
                        }
                        VkWriteDescriptorSet.Buffer buffer =
                                VkWriteDescriptorSet.calloc(writes.size(), stack);
                        for (int i = 0; i < writes.size(); i++) {
                            buffer.put(i, writes.get(i));
                        }
                        VK10.vkUpdateDescriptorSets(context.device(), buffer, null);
                    }
                }
            }
        }
    }

    static VkWriteDescriptorSet bufferWrite(MemoryStack stack, long set, int binding,
                                             long bufferHandle, long range) {
        VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
        info.get(0).buffer(bufferHandle).offset(0L).range(range);
        VkWriteDescriptorSet write = VkWriteDescriptorSet.calloc(stack);
        write.sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(set)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .pBufferInfo(info);
        return write;
    }

    static VkWriteDescriptorSet uniformBufferWrite(MemoryStack stack, long set, int binding,
                                                    long bufferHandle, long range) {
        VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
        info.get(0).buffer(bufferHandle).offset(0L).range(range);
        VkWriteDescriptorSet write = VkWriteDescriptorSet.calloc(stack);
        write.sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(set)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                .pBufferInfo(info);
        return write;
    }

    static int imageDescriptorIndex(int slot, int kind) {
        return slot * KIND_COUNT + kind;
    }

    private void writeImageDescriptors(int slot, int kind, long atlasView, long lightmapView) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The capture set family (R-125 sampling instrument) binds the same images;
            // it is written alongside the production family whenever the views change.
            int families = captureFamilyArmed() ? 2 : 1;
            VkWriteDescriptorSet.Buffer writes =
                    VkWriteDescriptorSet.calloc(2 * 2 * families, stack);
            int index = 0;
            for (int family = 0; family < families; family++) {
                long[][][] familySets = family == 0 ? sets : captureSets;
                for (int stream = 0; stream < 2; stream++) {
                    for (int image = 0; image < 2; image++) {
                        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
                        info.get(0)
                                .imageLayout(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                                .imageView(image == 0 ? atlasView : lightmapView)
                                .sampler(image == 0 ? atlasSampler : lightmapSampler);
                        writes.get(index++)
                                .sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                                .dstSet(familySets[slot][kind][stream])
                                .dstBinding(6 + image)
                                .descriptorCount(1)
                                .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                                .pImageInfo(info);
                    }
                }
            }
            VK10.vkUpdateDescriptorSets(context.device(), writes, null);
        }
        // R-125 discriminator instrument 3: the bind as actually written - slot, the atlas
        // view handle, the atlas key (generation included) and the live sampler's maxLod.
        org.soutalab.facet.vulkan.SectionQuadCensus.noteAtlasBind(
                slot, atlasView, lastAtlasKey, atlasSamplerMaxLod);
    }

    private long createSampler(int filter, boolean mipmapped) {
        return createSampler(filter, mipmapped, mipmapped
                ? VK10.VK_SAMPLER_MIPMAP_MODE_LINEAR : VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST);
    }

    private long createSampler(int filter, boolean mipmapped, int mipmapMode) {
        return createSampler(filter, mipmapMode, mipmapped ? 1000.0f : 0.0f);
    }

    private long createSampler(int filter, int mipmapMode, float maxLod) {
        return createSampler(filter, mipmapMode, maxLod,
                org.soutalab.facet.vulkan.SamplerAnisotropy.DISABLED);
    }

    /**
     * The anisotropy-carrying form (BH-32). The value is an already-resolved effective
     * anisotropy (the atlas mirror's own answer, see {@link #ensureAtlasSampler(int, float)}),
     * folded back into the create pair by {@code SamplerAnisotropy.ofEffective}: a value of
     * 1.0 disables with the neutral 1.0, which is the configuration every sampler built
     * through the three-argument form has always had - calloc used to leave the pair at
     * (false, 0.0), and 0.0 is ignored while anisotropy is disabled, so the effective
     * configuration is unchanged. Only the atlas sampler passes a live value: the lightmap
     * sampler reaches no mip levels and the hi-Z sampler picks one level by design, so
     * anisotropic filtering has nothing to act on at either seat.
     */
    private long createSampler(int filter, int mipmapMode, float maxLod, float anisotropy) {
        org.soutalab.facet.vulkan.SamplerAnisotropy.Resolved resolved =
                org.soutalab.facet.vulkan.SamplerAnisotropy.ofEffective(anisotropy);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO)
                    .magFilter(filter)
                    .minFilter(filter)
                    .mipmapMode(mipmapMode)
                    .addressModeU(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .anisotropyEnable(resolved.enabled())
                    .maxAnisotropy(resolved.maxAnisotropy())
                    .maxLod(maxLod);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateSampler(context.device(), info, null, out), "create lane1 sampler");
            return out.get(0);
        }
    }

    /**
     * The {@code maxLod} the atlas sampler is created with for an atlas whose supplied chain
     * depth is {@code suppliedMaxLevel}: exactly that depth, never one level past it. The
     * value is the image's own - the atlas mirror's reach, which the mirror raises only for
     * levels the game itself wrote and clamps to its level count - so a shallow image and a
     * deep image each get their own reach and this frontend keeps no constant of its own.
     * A negative report (no depth known) reaches level 0 rather than falling back to an
     * unbounded sampler: reading only the base level is the safe direction of the supply
     * invariant, because level 0 is the one level every established atlas holds.
     */
    static int atlasSamplerMaxLodFor(int suppliedMaxLevel) {
        return Math.max(0, suppliedMaxLevel);
    }

    /** Whether a sampler built with {@code builtMaxLod} still matches the supplied depth. */
    static boolean atlasSamplerStale(int builtMaxLod, int suppliedMaxLevel) {
        return builtMaxLod != atlasSamplerMaxLodFor(suppliedMaxLevel);
    }

    /** Whether a sampler built with {@code builtAnisotropy} still matches the supplied value (BH-32). */
    static boolean atlasSamplerAnisotropyStale(float builtAnisotropy, float suppliedAnisotropy) {
        return Float.compare(builtAnisotropy, suppliedAnisotropy) != 0;
    }

    /**
     * The block-atlas sampler at one reach and one anisotropy: texel NEAREST, LINEAR mip
     * blend, clamp to edge. The anisotropy is the bound atlas mirror's resolved answer,
     * handed in by the pass; 1.0 disables the filtering, which is the placeholder's form.
     */
    private long createAtlasSampler(int maxLod, float anisotropy) {
        return createSampler(VK10.VK_FILTER_NEAREST, VK10.VK_SAMPLER_MIPMAP_MODE_LINEAR,
                (float) maxLod, anisotropy);
    }

    /** The block-atlas sampler at one reach: texel NEAREST, LINEAR mip blend, clamp to edge. */
    private long createAtlasSampler(int maxLod) {
        return createAtlasSampler(maxLod, org.soutalab.facet.vulkan.SamplerAnisotropy.DISABLED);
    }

    /**
     * Follows the bound atlas's supplied chain depth: when {@code suppliedMaxLevel} differs
     * from the reach the live sampler was built with, the sampler is recreated at the new
     * reach and every slot's image descriptors are invalidated so they are rewritten with
     * the new handle. Samplers are immutable, so following the image means rebuilding; the
     * replaced sampler is retired through the queue rather than destroyed in place, because
     * descriptor sets recorded into still-in-flight frame slots may name it. A failed
     * creation leaves the old sampler and its recorded reach untouched, so the next pass
     * retries instead of believing the work is done (the mirror's own discipline in
     * {@code VulkanGlTexture.setSamplerReach}).
     * <p>
     * BH-32: the sampler also follows the atlas's anisotropy. {@code suppliedAnisotropy} is
     * the atlas mirror's resolved answer for its recorded {@code GL_TEXTURE_MAX_ANISOTROPY_EXT}
     * request, handed in beside the reach on every pass, so a request the game (or a mod on
     * its behalf) sets after the first pass rebuilds this sampler on the same discipline as
     * a depth change - and a texture reload that drops the request rebuilds it back off.
     * <p>
     * This is the clamp the grass-seam dots verdict names (GRASS-SEAM-DOTS-DIAGNOSIS section
     * 6-1, MIRROR-READBACK-LEG-VERDICTS section 1): the mirror image is allocated with the
     * full mip chain but the game writes only its own levels (0..4 at the default mipmap
     * setting), and the levels past the game's chain are all-zero on the device. A sampler
     * reaching them blends real texels with zero at grazing LODs and darkens the surface in
     * a dotted seam along block borders. The texel filter stays NEAREST - widening the
     * filter to hide the seam would change the sampling contract and only smear the defect.
     */
    private void ensureAtlasSampler(int suppliedMaxLevel, float suppliedAnisotropy) {
        if (!atlasSamplerStale(this.atlasSamplerMaxLod, suppliedMaxLevel)
                && !atlasSamplerAnisotropyStale(this.atlasSamplerAnisotropy, suppliedAnisotropy)) {
            return;
        }
        int wanted = atlasSamplerMaxLodFor(suppliedMaxLevel);
        boolean reuse = spareAtlasSampler != 0L && spareAtlasMaxLod == wanted
                && !atlasSamplerAnisotropyStale(spareAtlasAnisotropy, suppliedAnisotropy);
        long created = reuse ? spareAtlasSampler : createAtlasSampler(wanted, suppliedAnisotropy);
        long retired = reuse ? 0L : spareAtlasSampler;
        spareAtlasSampler = atlasSampler;
        spareAtlasMaxLod = atlasSamplerMaxLod;
        spareAtlasAnisotropy = atlasSamplerAnisotropy;
        this.atlasSampler = created;
        this.atlasSamplerMaxLod = wanted;
        this.atlasSamplerAnisotropy = suppliedAnisotropy;
        if (retired != 0L) {
            org.lwjgl.vulkan.VkDevice device = context.device();
            VulkanRetireQueue.retire(device.address(),
                    () -> VK10.vkDestroySampler(device, retired, null));
        }
        for (long[] views : boundViews) {
            views[0] = 0L;
            views[1] = 0L;
        }
        if (atlasSamplerReports < 6) {
            atlasSamplerReports++;
            System.out.println("[Facet] FACET_LANE1_ATLAS_SAMPLER maxLod=" + wanted
                    + " aniso=" + suppliedAnisotropy
                    + " (the lane1 atlas sampler follows the bound image's supplied chain depth"
                    + " and its recorded anisotropy)");
        }
    }

    private static void check(int result, String what) {
        if (result != VK10.VK_SUCCESS) {
            throw new IllegalStateException("Vulkan call failed (" + result + "): " + what);
        }
    }

    /** Destroys every Vulkan object this frontend owns. The device must be idle. */
    public synchronized void delete() {
        // The worker records secondary command buffers naming this frontend's
        // pipelines, layouts, descriptor sets and vertex/index buffers. It must be
        // drained before any of those device children are destroyed. A poisoned
        // close throws out of the backend's settled teardown, which records the
        // early stop and leaves the live resources for process exit (the same
        // disposition as a stalled GPU) instead of destroying handles under a
        // still-running recording; terrainWorker stays set so a retry can drain it.
        if (terrainWorker != null) {
            terrainWorker.close();
            terrainWorker = null;
        }
        if (hiZReductionTiming != null) {
            hiZReductionTiming.delete();
        }
        clusterBoundsBuffer.delete();
        if (cullProgram != null) {
            cullProgram.delete();
        }
        if (boxCullProgram != null) {
            boxCullProgram.delete();
        }
        if (shadowCullProgram != null) {
            shadowCullProgram.delete();
        }
        if (regionCullProgram != null) {
            regionCullProgram.delete();
        }
        if (sectionCullProgram != null) {
            sectionCullProgram.delete();
        }
        if (hiZProgram != null) {
            hiZProgram.delete();
        }
        if (hiZSpdContinueProgram != null) {
            hiZSpdContinueProgram.delete();
            hiZSpdContinueProgram = null;
        }
        if (hiZSpdProgram != null) {
            hiZSpdProgram.delete();
        }
        VK10.vkDestroySampler(context.device(), hiZSampler, null);
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            frameDescs[slot].delete();
            if (frameRanges[slot] != null) {
                frameRanges[slot].delete();
            }
            if (cullCommands[slot] != null) {
                cullCommands[slot].delete();
            }
            if (cullCounters[slot] != null) {
                cullCounters[slot].delete();
            }
            if (cullHiZParams[slot] != null) {
                cullHiZParams[slot].delete();
            }
            if (cullVisibleBits[slot] != null) {
                cullVisibleBits[slot].delete();
            }
            if (boxCullQueries[slot] != null) {
                boxCullQueries[slot].delete();
            }
            if (boxCullBits[slot] != null) {
                boxCullBits[slot].delete();
            }
            if (boxCullImages[slot] != null) {
                boxCullImages[slot].release();
            }
            if (shadowCullCommands[slot] != null) {
                shadowCullCommands[slot].delete();
            }
            if (shadowCullCounters[slot] != null) {
                shadowCullCounters[slot].delete();
            }
            if (shadowCullCounterReadback[slot] != null) {
                shadowCullCounterReadback[slot].delete();
            }
            shadowCullRecorded[slot] = false;
            if (shadowCullFaceCounts[slot] != null) {
                shadowCullFaceCounts[slot].delete();
            }
            if (shadowCullVisMask[slot] != null) {
                shadowCullVisMask[slot].delete();
            }
            if (cullFaceCounts[slot] != null) {
                cullFaceCounts[slot].delete();
            }
            if (cullVisMask[slot] != null) {
                cullVisMask[slot].delete();
            }
            if (cullRegionRecords[slot] != null) {
                cullRegionRecords[slot].delete();
            }
            if (cullSurvivors[slot] != null) {
                cullSurvivors[slot].delete();
            }
            if (cullDispatchArgs[slot] != null) {
                cullDispatchArgs[slot].delete();
            }
            regionCullSetWritten[slot] = false;
            if (twoStageCullImages[slot] != null) {
                twoStageCullImages[slot].release();
                twoStageCullImages[slot] = null;
            }
            if (shadowCullParams[slot] != null) {
                shadowCullParams[slot].delete();
            }
            if (cullImages[slot] != null) {
                cullImages[slot].release();
            }
            if (hiZSlots[slot] != null) {
                VK10.vkDestroyImageView(context.device(), hiZSlots[slot].depthView, null);
                if (hiZSlots[slot].pyramid != null) {
                    hiZSlots[slot].pyramid.release();
                }
            }
            if (packHiZSlots[slot] != null) {
                VK10.vkDestroyImageView(context.device(), packHiZSlots[slot].depthView, null);
                if (packHiZSlots[slot].pyramid != null) {
                    packHiZSlots[slot].pyramid.release();
                }
            }
        }
        if (pyramid != null) {
            pyramid.release();
        }
        if (dummyDepth != null) {
            dummyDepth.release();
        }
        for (long pipeline : pipelines.values()) {
            VK10.vkDestroyPipeline(context.device(), pipeline, null);
        }
        pipelines.clear();
        for (long pipeline : pipelineFallback.values()) {
            VK10.vkDestroyPipeline(context.device(), pipeline, null);
        }
        pipelineFallback.clear();
        for (long module : shaderModules.values()) {
            VK10.vkDestroyShaderModule(context.device(), module, null);
        }
        shaderModules.clear();
        VK10.vkDestroySampler(context.device(), atlasSampler, null);
        if (spareAtlasSampler != 0L) {
            VK10.vkDestroySampler(context.device(), spareAtlasSampler, null);
            spareAtlasSampler = 0L;
        }
        VK10.vkDestroySampler(context.device(), lightmapSampler, null);
        VK10.vkDestroyDescriptorPool(context.device(), descriptorPool, null);
        VK10.vkDestroyPipelineLayout(context.device(), pipelineLayout, null);
        VK10.vkDestroyDescriptorSetLayout(context.device(), setLayout, null);
        if (captureFamilyArmed()) {
            // R-125 sampling instrument: the capture family's teardown mirrors its
            // construction; nothing here exists when the instrument is off.
            if (sampleCaptureBuffer != null) {
                sampleCaptureBuffer.delete();
            }
            if (vertexCaptureBuffer != null) {
                vertexCaptureBuffer.delete();
            }
            if (fragmentCaptureBuffer != null) {
                fragmentCaptureBuffer.delete();
            }
            if (k21CaptureBuffer != null) {
                k21CaptureBuffer.delete();
            }
            VK10.vkDestroyDescriptorPool(context.device(), captureDescriptorPool, null);
            VK10.vkDestroyPipelineLayout(context.device(), capturePipelineLayout, null);
            VK10.vkDestroyDescriptorSetLayout(context.device(), captureSetLayout, null);
        }
        for (VulkanHostBuffer fog : fogBuffers) {
            fog.delete();
        }
        lightLutBuffer.delete();
        textureCellBuffer.delete();
        textureRectBuffer.delete();
        for (VulkanHostBuffer indirect : indirectBuffers) {
            indirect.delete();
        }
        for (VulkanHostBuffer sorted : sortedIndexBuffers) {
            if (sorted != null) sorted.delete();
        }
        axisIndices.delete();
        generalIndices.delete();
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            lightBuffers[slot].delete();
            maskBuffers[slot].delete();
        }
        if (stagingPool != null) {
            // The frontend close runs after the device has drained (the backend
            // seat's teardown contract), so no retired chunk can still be read.
            stagingPool.close();
        }
        closeSlabSpace(axisSpace);
        closeSlabSpace(generalSpace);
        closeSlabSpace(auxSpace);
    }

    private static void closeSlabSpace(SlabSpace space) {
        if (space instanceof AutoCloseable c) {
            try {
                c.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * Placement rule for GPU-read/GPU-written buffers in {@link Lane1TerrainFrontend} (static atlas
     * lookup tables and indirect cull command/counter buffers). On discrete GPUs, keeping these
     * buffers in {@code DEVICE_LOCAL} VRAM avoids PCIe reads on every terrain vertex and indirect
     * draw; on UMA iGPUs, host-mapped memory is already unified zero-copy. When a debug census
     * requires CPU readback, host-mapped placement is kept.
     */
    public static boolean shouldUseDeviceLocalBuffer(
            org.soutalab.facet.vulkan.hal.VulkanMemoryProfile profile, boolean requiresHostReadback) {
        return !requiresHostReadback
                && profile != null
                && profile != org.soutalab.facet.vulkan.hal.VulkanMemoryProfile.UMA_ZERO_COPY;
    }

    private static final class GpuOrHostBuffer {
        private final VulkanHostBuffer host;
        private final org.soutalab.facet.vulkan.VulkanBuffer device;

        GpuOrHostBuffer(VulkanContext context, long sizeBytes, int usageFlags, boolean deviceLocal) {
            if (deviceLocal) {
                this.host = null;
                this.device = new org.soutalab.facet.vulkan.VulkanBuffer(context, sizeBytes, usageFlags);
            } else {
                this.host = new VulkanHostBuffer(context, sizeBytes, usageFlags);
                this.device = null;
            }
        }

        long buffer() {
            return device != null ? device.buffer() : host.buffer();
        }

        boolean isHostMapped() {
            return host != null;
        }

        long mappedAddress() {
            return host.mappedAddress();
        }

        MemorySegment mappedSegment(long bytes) {
            return host.mappedSegment(bytes);
        }

        void write(long offsetBytes, long sourceAddress, long length) {
            if (device != null) {
                device.write(offsetBytes, sourceAddress, length);
            } else {
                MemoryUtil.memCopy(sourceAddress, host.mappedAddress() + offsetBytes, length);
            }
        }

        void delete() {
            if (device != null) {
                device.delete();
            } else {
                host.delete();
            }
        }
    }
}
