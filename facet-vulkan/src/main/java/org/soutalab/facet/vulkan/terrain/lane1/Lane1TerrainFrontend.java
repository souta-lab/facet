package org.soutalab.facet.vulkan.terrain.lane1;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkBufferMemoryBarrier;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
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
import org.soutalab.facet.vulkan.SelectionMatrixDump;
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
import org.soutalab.facet.vulkan.FrameImageTarget;
import org.soutalab.facet.vulkan.FrameSubmissionScheduler;
import org.soutalab.facet.vulkan.GllessFrameTarget;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.VulkanHostBuffer;
import org.soutalab.facet.vulkan.VulkanRetireQueue;
import org.soutalab.facet.vulkan.hal.SlabAllocator;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
     * The rasterizer front face for every Lane 1 pipeline. The axis stream winds
     * counter-clockwise seen from a quad's outward side in OpenGL terms (the vertex
     * stage mirrors corner U by word0 bit 20 to make it so), the frame transform
     * chain flips Y nowhere (the projection only remaps depth, the viewport is
     * positive-height), and Vulkan's framebuffer Y axis runs the other way from
     * OpenGL's window coordinates - so GL's counter-clockwise front faces are
     * Vulkan's clockwise ones. This is the same mapping {@code VulkanCullState}
     * encodes for the immediate path, verified against real GL in
     * docs/evidence/cull-face-2026-11-03.md. Declaring the OpenGL value here
     * marks every outward terrain face as back-facing and culls it (the inside-out
     * terrain of 2026-11-29); {@code Lane1FrontFaceContractTest} pins this value
     * together with the shader's winding arithmetic.
     */
    public static final int FRONT_FACE = VK10.VK_FRONT_FACE_CLOCKWISE;
    /** DrawPush byte offsets: mat4 0, camera section 64, grid origin 80, metadata 96, camera fraction 112. */
    private static final int PUSH_BYTES = 128;
    /** FogBlock: vec4 fogColor (0) + vec3 camera (16) + start (28) + end (32) + density (36) + mode (40) + cutoff (44) + vec2 atlasCells (48). */
    private static final int FOG_BYTES = 64;
    /** Texture-cell table capacity: one uvec2 (cellU, cellV) per sprite texture index. */
    private static final int MAX_TEXTURE_CELLS = 8192;
    private static final long TEXTURE_CELL_BYTES = (long) MAX_TEXTURE_CELLS * 8L;
    /** Sprite-rectangle table capacity: one vec4 (uvMin, uvSize) per sprite texture index. */
    private static final long TEXTURE_RECT_BYTES = (long) MAX_TEXTURE_CELLS * 16L;
    /** Per-slot indirect-draw staging capacity: 16 B VkDrawIndirectCommand records. */
    private static final int MAX_INDIRECT_COMMANDS = 16384;
    private static final long INDIRECT_BYTES = (long) MAX_INDIRECT_COMMANDS * 16L;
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
     */
    static boolean facet$gpuFeatureDefault(String explicitValue, int deviceType) {
        if (explicitValue != null) {
            return DebugProps.parse(explicitValue, false);
        }
        return deviceType != VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
    }

    private final boolean gpuCull;
    private final boolean hiZ;
    /**
     * The reach of the atlas sampler built at construction, before any pass has named an
     * atlas: level 0 only. The placeholder is never the steady state - the first pass that
     * binds an atlas replaces it with that image's own supplied chain depth through
     * {@link #ensureAtlasSampler(int, float)} - and level 0 is the one reach that cannot read a
     * level no producer wrote, so an atlas bound before its depth is known is still safe.
     */
    static final int ATLAS_SAMPLER_INITIAL_MAX_LOD = 0;
    private static final int COMMAND_STRIDE = 16;
    private static final long CULL_COMMAND_BYTES = 6L * MAX_SECTIONS * COMMAND_STRIDE;
    private static final long COUNTER_BYTES = 8L * Integer.BYTES;
    private static final int MAX_HIZ_LEVELS = 31;
    private static final int KIND_COUNT = 3;

    private final VulkanContext context;
    private final boolean computeQueue;
    private final VulkanSlabSpace axisSpace;
    private final VulkanSlabSpace generalSpace;
    private final VulkanSlabSpace auxSpace;
    private TerrainSectionStore store;
    private TerrainWorld world;
    private TerrainDrawStage drawStage;
    /**
     * The vertex requirements last pushed through the backend seat, remembered
     * across {@link #clearWorld()}: a world drop rebuilds the store, and a
     * fresh store starts at NONE - without this memory the pack active across
     * the drop would silently lose its auxiliary columns until the next pack
     * switch pushed them again (diagnosis T1-2).
     */
    private org.soutalab.facet.core.shader.TerrainVertexRequirements appliedRequirements =
            org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE;

    // W2: the descriptor/ranges staging is pure CPU-side scratch - the GPU only ever
    // reads the per-slot snapshots below - so it lives in ordinary cached off-heap
    // memory instead of write-combining host buffers. The per-change upload copy then
    // reads cached memory and writes the WC snapshot sequentially, the direction WC
    // is fast in; staging into WC and copying back out of it charged an uncached read
    // per byte on every residency change (warmrise seat 2). The two staging buffers'
    // ~3.5 MB of host-visible allocation goes away with them.
    private final MemorySegment descStaging;
    private final MemorySegment rangesStaging;
    private final VulkanHostBuffer[] frameDescs = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] frameRanges = new VulkanHostBuffer[FRAME_SLOTS];
    private final long[] uploadedDescVersions = new long[FRAME_SLOTS];
    private long descVersion;
    private int descCount;
    private final VulkanHostBuffer lightBuffer;
    private final VulkanHostBuffer maskBuffer;
    private final VulkanHostBuffer textureCellBuffer;
    private final VulkanHostBuffer textureRectBuffer;
    private final VulkanHostBuffer[] indirectBuffers = new VulkanHostBuffer[FRAME_SLOTS];
    private final int[] indirectCursor = new int[FRAME_SLOTS];
    private long indirectFrame = -1L;
    /** The sink's own cursor-reset key: the frame id presented by the stream being consumed.
     *  recordPass's reset keys on the frontend's frameId field; in the shell flow both keys
     *  name the same coordinator counter, so whichever fires first zeroes the cursors and the
     *  other is a no-op. In the executor flow recordPass never runs, so this is the only
     *  reset that fires. */
    private long sinkFrameId = Long.MIN_VALUE;
    private final VulkanHostBuffer[] fogBuffers = new VulkanHostBuffer[KIND_COUNT];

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
    private final long[][] boundViews = new long[FRAME_SLOTS][2];

    private final TerrainStageProgram[] axisPrograms = new TerrainStageProgram[KIND_COUNT];
    private final TerrainStageProgram[] generalPrograms = new TerrainStageProgram[KIND_COUNT];
    private final Map<Long, Long> shaderModules = new HashMap<>();
    private final Map<PipelineKey, Long> pipelines = new HashMap<>();

    private TerrainSectionStore descStore;
    private long descGeneration = -1L;

    // Per-frame state, written by prepareFrame and consumed by recordPass / push constants.
    private final float[] viewProj = new float[16];
    private CameraSection cameraSection;
    private FrustumPlanes frustum;
    private long indirectCommandBuffer;
    private int indirectSlot;
    private ComputeProgram cullProgram;
    private ComputeProgram hiZProgram;
    private final VulkanHostBuffer[] cullCommands = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] cullCounters = new VulkanHostBuffer[FRAME_SLOTS];
    /** P1-1 / R-369 (§1 S5-A): shadow-view dual-cull indirect buffers & descriptor binding state. */
    private final VulkanHostBuffer[] shadowCullCommands = new VulkanHostBuffer[FRAME_SLOTS];
    private final VulkanHostBuffer[] shadowCullCounters = new VulkanHostBuffer[FRAME_SLOTS];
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
    /** Whether the slot's cull-command readback has captured at least once. */
    private final boolean[] cullCaptured = new boolean[FRAME_SLOTS];
    /** The store generation the slot's cull-command readback last captured. */
    private final long[] cullCaptureGeneration = new long[FRAME_SLOTS];
    private final HiZImage[] cullImages = new HiZImage[FRAME_SLOTS];
    private final HiZSlot[] hiZSlots = new HiZSlot[FRAME_SLOTS];
    private HiZImage dummyDepth;
    private HiZImage pyramid;
    private long hiZSampler;
    private boolean hiZGuarded;
    private boolean hiZValid;
    private int hiZGuardCount;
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
    private int refusedUploads;
    /** Refusals at the resident-section cap, split out of {@link #refusedUploads} (D11-a). */
    private int refusedCap;

    private record PipelineKey(long renderPass, int kindOrdinal, boolean general) {
    }

    public Lane1TerrainFrontend(VulkanContext context) {
        this.context = context;
        this.gpuCull = facet$gpuFeatureDefault(System.getProperty("facet.lane1.gpuCull"),
                context.deviceType());
        this.hiZ = facet$gpuFeatureDefault(System.getProperty("facet.lane1.hiZ"),
                context.deviceType());
        this.computeQueue = (this.gpuCull || this.hiZ) && supportsCompute(context);
        this.axisSpace = new VulkanSlabSpace(context, AXIS_SLAB_BYTES);
        this.generalSpace = new VulkanSlabSpace(context, GENERAL_SLAB_BYTES);
        this.auxSpace = new VulkanSlabSpace(context, AUX_SLAB_BYTES);
        this.store = new TerrainSectionStore(axisSpace, generalSpace, auxSpace);
        this.world = new TerrainWorld(store);
        this.descStaging = MemorySegment.ofBuffer(
                java.nio.ByteBuffer.allocateDirect((int) DESC_BYTES));
        this.rangesStaging = canCull() ? MemorySegment.ofBuffer(
                java.nio.ByteBuffer.allocateDirect((int) RANGES_BYTES)) : null;
        this.textureCellBuffer = new VulkanHostBuffer(context, TEXTURE_CELL_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        this.textureRectBuffer = new VulkanHostBuffer(context, TEXTURE_RECT_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        for (int slot = 0; slot < FRAME_SLOTS; slot++) {
            frameDescs[slot] = new VulkanHostBuffer(context, DESC_BYTES, VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            if (rangesStaging != null) {
                frameRanges[slot] = new VulkanHostBuffer(context, RANGES_BYTES, VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            }
            this.indirectBuffers[slot] = new VulkanHostBuffer(context, INDIRECT_BYTES,
                    VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT);
        }
        this.lightBuffer = new VulkanHostBuffer(context, LightGridBuilder.UBO_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        this.maskBuffer = new VulkanHostBuffer(context, LightGridBuilder.CLUSTER_MASK_BYTES,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        for (int kind = 0; kind < KIND_COUNT; kind++) {
            this.fogBuffers[kind] = new VulkanHostBuffer(context, FOG_BYTES,
                    VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT);
        }
        this.setLayout = createSetLayout(false);
        this.pipelineLayout = createPipelineLayout(setLayout);
        this.descriptorPool = createDescriptorPool(false);
        allocateSets(sets, setLayout, descriptorPool);
        // R-125 sampling instrument: the parallel capture machinery exists only when
        // armed; the production path above is built identically either way.
        this.sampleCaptureArmed = SampledTexelCapture.armed();
        if (sampleCaptureArmed) {
            this.sampleCaptureBuffer = new VulkanHostBuffer(context, SampledTexelCapture.BUFFER_BYTES,
                    VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            this.captureSetLayout = createSetLayout(true);
            this.capturePipelineLayout = createPipelineLayout(captureSetLayout);
            this.captureDescriptorPool = createDescriptorPool(true);
            allocateSets(captureSets, captureSetLayout, captureDescriptorPool);
            writeBufferDescriptors(captureSets, true);
        } else {
            this.sampleCaptureBuffer = null;
            this.captureSetLayout = 0L;
            this.capturePipelineLayout = 0L;
            this.captureDescriptorPool = 0L;
        }
        this.atlasSampler = createAtlasSampler(ATLAS_SAMPLER_INITIAL_MAX_LOD);
        this.lightmapSampler = createSampler(VK10.VK_FILTER_LINEAR, false);
        buildPrograms();
        rebuildDrawStage();
        writeBufferDescriptors(sets, false);
    }

    private void rebuildDrawStage() {
        TerrainCullStage cullStage = new TerrainCullStage(world);
        this.drawStage = new TerrainDrawStage(world, cullStage, this::sinkDraw);
        this.drawStage.setIndirectDrawSink(this);
        this.drawStage.setFetchBuffersProvider(this::terrainFetchBuffers);
        this.drawStage.setDescriptorSupply(this::supplyFrameDescriptors);
        this.drawStage.setMainCullDispatcher(this::recordMainCullDispatchFromWorld);
        this.drawStage.setShadowCullDispatcher(this::recordShadowCullDispatchFromWorld);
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
        return new org.soutalab.facet.core.shader.TerrainFetchBuffers(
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
    }

    /** Drops every resident section and rebuilds the store over the same slab spaces. */
    public synchronized void clearWorld() {
        this.store = new TerrainSectionStore(axisSpace, generalSpace, auxSpace);
        if (appliedRequirements != org.soutalab.facet.core.shader.TerrainVertexRequirements.NONE) {
            this.store.setRequirements(appliedRequirements, 0L);
        }
        this.world = new TerrainWorld(store);
        rebuildDrawStage();
        cameraSection = null;
        frustum = null;
        hiZValid = false;
        if (pyramid != null) {
            pyramid.built = false;
        }
    }

    public synchronized void uploadSection(int x, int y, int z, SectionGeometry geometry, long timeline) {
        if (store.sectionCount() >= MAX_SECTIONS && !store.contains(x, y, z)) {
            refusedUploads++;
            refusedCap++;
            return;
        }
        try {
            store.upload(x, y, z, geometry, timeline);
        } catch (IllegalStateException cannotFit) {
            // The store's contract is to throw when no region can fit the geometry; the
            // frontend's contract is a refusal the driver can retry once space frees.
            refusedUploads++;
        }
    }

    /** The raw-array counterpart of {@link #uploadSection} (S2-b-perf CPU-4). */
    public synchronized void uploadSectionRaw(int x, int y, int z, SectionGeometryRaw raw, long timeline) {
        if (store.sectionCount() >= MAX_SECTIONS && !store.contains(x, y, z)) {
            refusedUploads++;
            refusedCap++;
            return;
        }
        try {
            store.uploadRaw(x, y, z, raw, timeline);
        } catch (IllegalStateException cannotFit) {
            refusedUploads++;
        }
    }

    public synchronized void removeSection(int x, int y, int z, long timeline) {
        store.remove(x, y, z, timeline);
    }

    public synchronized boolean hasSection(int x, int y, int z) {
        return store.contains(x, y, z);
    }

    public synchronized int sectionCount() {
        return store.sectionCount();
    }

    public synchronized void collectCompleted(long completedSubmitWatermark) {
        store.collectCompleted(completedSubmitWatermark);
    }

    /**
     * Replaces the texture-cell table the general stream's shaders read (binding 3): one
     * {@code (cellU, cellV)} pair per texture index, unpacked from the driver's
     * {@link org.soutalab.facet.core.geometry.PackedAxisQuad#packCell} packing. Indices past the table resolve to cell 0 in the shader.
     */
    public synchronized void setTextureCellTable(int[] packedCells) {
        int count = Math.min(packedCells.length, MAX_TEXTURE_CELLS);
        MemorySegment segment = MemorySegment.ofAddress(textureCellBuffer.mappedAddress())
                .reinterpret(TEXTURE_CELL_BYTES);
        for (int i = 0; i < count; i++) {
            segment.set(ValueLayout.JAVA_INT, (long) i * 8L, org.soutalab.facet.core.geometry.PackedAxisQuad.cellU(packedCells[i]));
            segment.set(ValueLayout.JAVA_INT, (long) i * 8L + 4L, org.soutalab.facet.core.geometry.PackedAxisQuad.cellV(packedCells[i]));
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
        MemorySegment segment = MemorySegment.ofAddress(textureRectBuffer.mappedAddress())
                .reinterpret(TEXTURE_RECT_BYTES);
        for (int i = 0; i < count * 4; i++) {
            segment.set(ValueLayout.JAVA_FLOAT, (long) i * 4L, rects[i]);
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
        return refusedUploads;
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
                + " refusedUploads=" + refusedUploads
                + " refusedAxis=" + store.refusedAxis()
                + " refusedGeneral=" + store.refusedGeneral()
                + " refusedAux=" + store.refusedAux()
                + " refusedCap=" + refusedCap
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
                + " refusedCap=" + refusedCap;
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
        prepareFrame(view.viewProj(), view.origin(), view.planes(), lights, fogColorRgba,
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
        prepareFrame(view.viewProj(), view.origin(), view.planes(), lights, fogColorRgba,
                fogStart, fogEnd, fogDensity, fogMode, fogShape, frameId);
    }

    private void prepareFrame(float[] viewProj16, CameraPose origin, FrustumPlanes frustum,
                              List<LightGridBuilder.PointLight> lights, float[] fogColorRgba,
                              float fogStart, float fogEnd, float fogDensity, int fogMode,
                              int fogShape, long frameId) {
        CameraSection nextCamera = CameraSection.of(origin);
        if (cameraSection == null || this.frameId != frameId) {
            hiZGuarded = cameraSection != null && (
                    Math.abs(viewProj16[5] - viewProj[5]) > 0.15f * Math.abs(viewProj[5])
                    || Math.abs((long) nextCamera.x() - cameraSection.x()) > 4
                    || Math.abs((long) nextCamera.y() - cameraSection.y()) > 4
                    || Math.abs((long) nextCamera.z() - cameraSection.z()) > 4);
            if (hiZGuarded && hiZGuardCount < Integer.MAX_VALUE) {
                hiZGuardCount++;
            }
            hiZValid = pyramid != null && pyramid.built && !hiZGuarded;
        }
        drawStage.disarmIndirect();
        System.arraycopy(viewProj16, 0, this.viewProj, 0, 16);
        this.cameraSection = nextCamera;
        this.frustum = frustum;
        this.frameId = frameId;
        world.setMainView(origin, frustum, frameId);
        double camX = origin.x();
        double camY = origin.y();
        double camZ = origin.z();
        if (VertexDataCensus.ENABLED && VertexDataCensus.shouldScan(frameId)) {
            // R-360 vertex-data census: one-shot presented-state scan of every
            // resident section's stored quads against this frame's projection.
            // Observation only - the census reads the store and prints.
            TerrainSectionStore current = store;
            if (current != null) {
                VertexDataCensus.scan(current, viewProj16, camX, camY, camZ, frameId);
            }
        }
        if (org.soutalab.facet.vulkan.ArenaCensus.ENABLED) {
            // R-360 frame-arena census: this prepareFrame opens the census's
            // one-frame window (and closes the previous one); the recorder's
            // draw seats report every Lane 2 draw recorded inside it.
            // Observation only - the census reads mapped memory and prints.
            org.soutalab.facet.vulkan.ArenaCensus.beginFrame(frameId);
        }
        stageDescriptors();
        MemorySegment lightSegment = MemorySegment.ofAddress(lightBuffer.mappedAddress())
                .reinterpret(LightGridBuilder.UBO_BYTES);
        MemorySegment maskSegment = MemorySegment.ofAddress(maskBuffer.mappedAddress())
                .reinterpret(LightGridBuilder.CLUSTER_MASK_BYTES);
        LightGridBuilder.Result result = LightGridBuilder.build(lights, camX, camY, camZ,
                lightSegment, maskSegment);
        this.gridOriginX = result.originX();
        this.gridOriginY = result.originY();
        this.gridOriginZ = result.originZ();
        this.lightCount = result.lightCount();
        // R-105 applied record: the tuple this prepare is about to write into every kind's
        // FogBlock, noted once on the shared fog owner so the terminal summary can show the
        // applied end of the fog chain beside the feed/latch census.
        org.soutalab.facet.vulkan.ImmediateFogState.current().noteApplied(
                fogMode, fogStart, fogEnd, fogDensity, fogColorRgba[0], fogColorRgba[1], fogColorRgba[2]);
        for (int kind = 0; kind < KIND_COUNT; kind++) {
            MemorySegment fog = MemorySegment.ofAddress(fogBuffers[kind].mappedAddress())
                    .reinterpret(FOG_BYTES);
            fog.set(ValueLayout.JAVA_FLOAT, 0L, fogColorRgba[0]);
            fog.set(ValueLayout.JAVA_FLOAT, 4L, fogColorRgba[1]);
            fog.set(ValueLayout.JAVA_FLOAT, 8L, fogColorRgba[2]);
            fog.set(ValueLayout.JAVA_FLOAT, 12L, fogColorRgba[3]);
            fog.set(ValueLayout.JAVA_INT, 16L, fogShape);
            fog.set(ValueLayout.JAVA_INT, 20L, 0);
            fog.set(ValueLayout.JAVA_INT, 24L, 0);
            fog.set(ValueLayout.JAVA_FLOAT, 28L, fogStart);
            fog.set(ValueLayout.JAVA_FLOAT, 32L, fogEnd);
            fog.set(ValueLayout.JAVA_FLOAT, 36L, fogDensity);
            fog.set(ValueLayout.JAVA_INT, 40L, fogMode);
            fog.set(ValueLayout.JAVA_FLOAT, 44L, alphaCutoff(kind));
            fog.set(ValueLayout.JAVA_FLOAT, 48L, atlasCellsU);
            fog.set(ValueLayout.JAVA_FLOAT, 52L, atlasCellsV);
        }
    }

    private static float alphaCutoff(int kindOrdinal) {
        return switch (kindOrdinal) {
            case 0 -> 0.0f;
            case 1 -> 0.1f;
            default -> 0.0001f;
        };
    }

    /**
     * Records one main-view terrain layer into the frame's already-open render pass. The pass
     * bracket belongs to the backend's shell, so the command stream handed to the draw stage has
     * no-op begin/end rendering.
     */
    public synchronized void recordPass(TerrainPassKind kind, VkCommandBuffer commandBuffer,
                                        long renderPass, int frameSlot, long atlasView, long lightmapView,
                                        int atlasWidth, int atlasHeight, int atlasMaxLod, long atlasKey,
                                        float atlasAnisotropy) {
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
            indirectFrame = this.frameId;
        }
        int kindOrdinal = kind.ordinal();
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        uploadFrameDescriptors(slot);
        if (boundViews[slot][0] != atlasView || boundViews[slot][1] != lightmapView) {
            writeImageDescriptors(slot, atlasView, lightmapView);
            boundViews[slot][0] = atlasView;
            boundViews[slot][1] = lightmapView;
        }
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
        ShellStream stream = new ShellStream(commandBuffer, renderPass, slot, kindOrdinal);
        if (kind.isMain() && drawStage.indirectArmed(frameId)
                && indirectSlot == slot && indirectCommandBuffer == commandBuffer.address()) {
            drawStage.recordTerrainPassIndirect(stream, kind, axisPrograms[kindOrdinal], null);
        } else {
            drawStage.recordTerrainPass(stream, kind, axisPrograms[kindOrdinal], null);
        }
    }

    /**
     * The draw stage's sink: one indirect draw per same-stream run. The per-section
     * {@code vkCmdDraw} issuance this replaces cost more CPU than the rest of the pass combined at
     * Gate G1 (~3.5k draws per frame through the LWJGL/JNI seam); the commands are pure data, so
     * they are staged into the frame slot's host-visible indirect buffer and issued with a single
     * {@code vkCmdDrawIndirect} per run (the design's production sink shape; the GPU-side count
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
    private void sinkDraw(VulkanCommandStream stream, TerrainPassKind kind,
                          int[] packed, int offset, int commandCount) {
        ShellStream shell = stream instanceof ShellStream s ? s : null;
        VkCommandBuffer cmd = shell != null
                ? shell.commandBuffer()
                : new VkCommandBuffer(stream.nativeCommandBuffer(), context.device());
        int slot = Math.floorMod(stream.frameSlot(), FRAME_SLOTS);
        if (stream.frameId() != sinkFrameId) {
            java.util.Arrays.fill(indirectCursor, 0);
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
        int index = offset;
        int limit = offset + commandCount;
        while (index < limit) {
            boolean general = packed[index * 4 + 3] != 0;
            int end = index + 1;
            while (end < limit && (packed[end * 4 + 3] != 0) == general) {
                end++;
            }
            if (shell != null) {
                shell.bindTerrainProgram(general
                        ? generalPrograms[kind.ordinal()] : axisPrograms[kind.ordinal()]);
            }
            int count = end - index;
            if (useIndirect && indirectCursor[slot] + count <= MAX_INDIRECT_COMMANDS
                    && Integer.compareUnsigned(count, context.maxDrawIndirectCount()) <= 0) {
                int base = indirectCursor[slot];
                MemorySegment segment = MemorySegment.ofAddress(indirectBuffers[slot].mappedAddress())
                        .reinterpret(INDIRECT_BYTES);
                for (int i = 0; i < count; i++) {
                    int command = (index + i) * 4;
                    long byteOffset = (long) (base + i) * 16L;
                    segment.set(ValueLayout.JAVA_INT, byteOffset, packed[command]);
                    segment.set(ValueLayout.JAVA_INT, byteOffset + 4L, 1);
                    segment.set(ValueLayout.JAVA_INT, byteOffset + 8L, packed[command + 1] * 6);
                    segment.set(ValueLayout.JAVA_INT, byteOffset + 12L, packed[command + 2]);
                }
                if (sampleCaptureArmed) {
                    anyIndirect = true;
                    stagedTotal += count;
                    stagedMismatches += readBackStagedRun(segment, base, count, packed, index,
                            general, kind, watchedBySlot);
                }
                VK10.vkCmdDrawIndirect(cmd, indirectBuffers[slot].buffer(), (long) base * 16L, count, 16);
                indirectCursor[slot] = base + count;
                if (sinkTrace) {
                    traceStagedRuns++;
                    traceStagedCommands += count;
                    traceDrawIndirectCalls++;
                }
            } else {
                if (sampleCaptureArmed) {
                    anyDirect = true;
                    directTotal += count;
                }
                for (int i = index; i < end; i++) {
                    int command = i * 4;
                    VK10.vkCmdDraw(cmd, packed[command], 1, packed[command + 1] * 6,
                            packed[command + 2]);
                }
                if (sinkTrace) {
                    traceDirectRuns++;
                    traceDirectCommands += count;
                    traceDrawCalls += count;
                }
            }
            index = end;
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
        int[] staged = new int[count * 4];
        for (int i = 0; i < count; i++) {
            long offset = (long) (base + i) * 16L;
            for (int w = 0; w < 4; w++) {
                staged[i * 4 + w] = segment.get(ValueLayout.JAVA_INT, offset + (long) w * 4L);
            }
        }
        int mismatches = 0;
        for (int i = 0; i < count; i++) {
            int command = (index + i) * 4;
            boolean match = SampledTexelCapture.stagedMatches(staged, i * 4,
                    packed[command], packed[command + 1], packed[command + 2]);
            if (!match) {
                mismatches++;
            }
            int[] coords = watchedBySlot.get(packed[command + 2]);
            if (coords != null) {
                int[] expected = SampledTexelCapture.expectedStaged(
                        packed[command], packed[command + 1], packed[command + 2]);
                System.out.println("[Facet] FACET_INDIRECT_READBACK section=("
                        + coords[0] + ',' + coords[1] + ',' + coords[2] + ')'
                        + " stream=" + (general ? "general" : "axis")
                        + " kind=" + kind
                        + " staged=(" + staged[i * 4] + ',' + staged[i * 4 + 1] + ','
                        + staged[i * 4 + 2] + ',' + staged[i * 4 + 3] + ')'
                        + " expected=(" + expected[0] + ',' + expected[1] + ','
                        + expected[2] + ',' + expected[3] + ')'
                        + " match=" + match);
            }
        }
        return mismatches;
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

    private static MemorySegment mapped(VulkanHostBuffer buffer, long bytes) {
        return MemorySegment.ofAddress(buffer.mappedAddress()).reinterpret(bytes);
    }

    /**
     * Stages the resident store's descriptor block into the CPU staging segment when
     * residency has moved since the last staging. The block only changes when
     * residency does; rewriting its ~140 KB every frame was pure overhead in a steady
     * view (Gate G1 profile), so the generation gate makes repeat calls free.
     */
    private void stageDescriptors() {
        if (descStore != store || descGeneration != store.generation()) {
            descCount = store.writeDescriptors(descStaging, 0L);
            if (rangesStaging != null) {
                store.writeLayerRanges(rangesStaging);
            }
            descVersion++;
            descStore = store;
            descGeneration = store.generation();
        }
    }

    /**
     * Supplies one seat slot's descriptor snapshot with the current residency: stages the
     * store if it moved, then uploads the staged block into the slot's snapshot. Both
     * steps are host writes behind version gates, so calling this every frame is free
     * unless residency changed, and calling it alongside the normal path's own supply
     * (prepareFrame's staging, recordPass's upload) is idempotent.
     * <p>
     * The pack path needs this seat because its frames never reach prepareFrame or
     * recordPass: the adapter entrance that leads to both early-returns while a pack
     * window is open or a capture is active, so without a supply call from the pack
     * executor itself the snapshot the vertex pull reads stays unpopulated and every
     * section decodes at the world origin (Wave 4 seat A diagnosis).
     */
    public synchronized void supplyFrameDescriptors(int seatSlot) {
        int slot = Math.floorMod(seatSlot, FRAME_SLOTS);
        stageDescriptors();
        uploadFrameDescriptors(slot);
    }

    private void uploadFrameDescriptors(int slot) {
        if (uploadedDescVersions[slot] == descVersion) {
            return;
        }
        // prepareFrame stages the latest residency. Each slot keeps its own snapshot until
        // the scheduler has waited for that slot, including when another frame changes the store.
        long descBytes = descCount
                * org.soutalab.facet.core.geometry.SectionDesc.BYTE_SIZE;
        mapped(frameDescs[slot], descBytes).copyFrom(descStaging.asSlice(0L, descBytes));
        if (rangesStaging != null) {
            long rangeBytes = descCount * 48L;
            mapped(frameRanges[slot], rangeBytes).copyFrom(rangesStaging.asSlice(0L, rangeBytes));
        }
        uploadedDescVersions[slot] = descVersion;
    }

    /**
     * Records the main-view cull outside rendering, before the terrain passes in this command
     * buffer. The caller has acquired the scheduler slot for recording.
     */
    public synchronized void recordCullDispatch(VkCommandBuffer commandBuffer, int frameSlot) {
        if (!canCull() || frustum == null || descStore != store || descCount == 0) {
            drawStage.disarmIndirect();
            return;
        }
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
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
        if (cullRecorded[slot] && cullCommands[slot] != null && cullCounters[slot] != null
                && (!cullCaptured[slot] || cullCaptureGeneration[slot] != store.generation())) {
            cullCaptured[slot] = true;
            cullCaptureGeneration[slot] = store.generation();
            captureIssuedCullCommands(slot);
        }
        uploadFrameDescriptors(slot);
        ensureCullResources(slot);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long commands = cullCommands[slot].buffer();
            long counters = cullCounters[slot].buffer();
            VK10.vkCmdFillBuffer(commandBuffer, counters, 0, COUNTER_BYTES, 0);
            VkBufferMemoryBarrier.Buffer reset = VkBufferMemoryBarrier.calloc(1, stack);
            bufferBarrier(reset.get(0), counters, COUNTER_BYTES, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
            VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, reset, null);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();

            HiZImage source = pyramid != null && pyramid.built ? pyramid : dummyDepth;
            source.toGeneral(commandBuffer, stack);
            if (cullImages[slot] != source) {
                long set = cullProgram.sets[slot];
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, stack);
                writes.put(0, bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                writes.put(1, bufferWrite(stack, set, 1, commands, CULL_COMMAND_BYTES));
                writes.put(2, bufferWrite(stack, set, 2, counters, COUNTER_BYTES));
                imageWrite(stack, writes.get(3), set, 3, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        source.fullView, hiZSampler);
                writes.put(4, bufferWrite(stack, set, 4, frameRanges[slot].buffer(), RANGES_BYTES));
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
            VK10.vkCmdDispatch(commandBuffer, (descCount + 63) / 64, 1, 1);
            cullRecorded[slot] = true;

            VkBufferMemoryBarrier.Buffer ready = VkBufferMemoryBarrier.calloc(2, stack);
            bufferBarrier(ready.get(0), commands, CULL_COMMAND_BYTES,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier(ready.get(1), counters, COUNTER_BYTES,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK10.VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0, null, ready, null);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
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
        this.frustum = mainFrustum;
        this.cameraSection = CameraSection.of(mainPose);
        this.frameId = world.mainFrameId();
        recordCullDispatch(new VkCommandBuffer(cmdHandle, context.device()), frameSlot);
    }

    /**
     * Pack-path entry for shadow-view GPU frustum culling (P1-1 / R-369 / §1 S5-A):
     * runs the exact same {@link Lane1Shaders#CULL_COMPUTE} shader against the shadow
     * frustum & shadow camera origin, writing compacted axis + general indirect draw
     * commands into {@link #shadowCullCommands} / {@link #shadowCullCounters} (without
     * main-view Hi-Z occlusion) and arming {@link TerrainDrawStage#armShadowIndirect}.
     */
    private synchronized void recordShadowCullDispatchFromWorld(long cmdHandle, int frameSlot) {
        if (cmdHandle == VK10.VK_NULL_HANDLE) {
            return;
        }
        recordShadowCullDispatch(new VkCommandBuffer(cmdHandle, context.device()), frameSlot);
    }

    public synchronized void recordShadowCullDispatch(VkCommandBuffer commandBuffer, int frameSlot) {
        FrustumPlanes shadowFrustum = world.shadowFrustum();
        CameraPose shadowPose = world.shadowPose();
        long shadowFrameId = world.shadowFrameId();
        if (!canCull() || shadowFrustum == null || shadowPose == null
                || descStore != store || descCount == 0) {
            drawStage.disarmShadowIndirect();
            return;
        }
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        if (drawStage.shadowIndirectArmed(shadowFrameId) && shadowIndirectSlot == slot
                && shadowIndirectCommandBuffer == commandBuffer.address()) {
            return;
        }
        uploadFrameDescriptors(slot);
        ensureCullResources(slot);
        CameraSection shadowOrigin = CameraSection.of(shadowPose);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long commands = shadowCullCommands[slot].buffer();
            long counters = shadowCullCounters[slot].buffer();
            VK10.vkCmdFillBuffer(commandBuffer, counters, 0, COUNTER_BYTES, 0);
            VkBufferMemoryBarrier.Buffer reset = VkBufferMemoryBarrier.calloc(1, stack);
            bufferBarrier(reset.get(0), counters, COUNTER_BYTES, VK10.VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
            VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, null, reset, null);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();

            // Shadow frustum never uses main-view Hi-Z; bind dummyDepth in GENERAL.
            dummyDepth.toGeneral(commandBuffer, stack);
            int shadowSetIndex = FRAME_SLOTS + slot;
            if (!shadowCullSetBound[slot]) {
                long set = cullProgram.sets[shadowSetIndex];
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(5, stack);
                writes.put(0, bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                writes.put(1, bufferWrite(stack, set, 1, commands, CULL_COMMAND_BYTES));
                writes.put(2, bufferWrite(stack, set, 2, counters, COUNTER_BYTES));
                imageWrite(stack, writes.get(3), set, 3, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        dummyDepth.fullView, hiZSampler);
                writes.put(4, bufferWrite(stack, set, 4, frameRanges[slot].buffer(), RANGES_BYTES));
                VK10.vkUpdateDescriptorSets(context.device(), writes, null);
                shadowCullSetBound[slot] = true;
            }
            cullProgram.bind(commandBuffer, shadowSetIndex, stack);
            ByteBuffer push = stack.malloc(PUSH_BYTES);
            for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
                for (int component = 0; component < 4; component++) {
                    push.putFloat(shadowFrustum.coefficient(plane, component));
                }
            }
            push.putInt(shadowOrigin.x()).putInt(shadowOrigin.y()).putInt(shadowOrigin.z()).putInt(descCount);
            push.putFloat(shadowOrigin.fracX()).putFloat(shadowOrigin.fracY()).putFloat(shadowOrigin.fracZ());
            push.putInt(MAX_SECTIONS).flip();
            VK10.vkCmdPushConstants(commandBuffer, cullProgram.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
            VK10.vkCmdDispatch(commandBuffer, (descCount + 63) / 64, 1, 1);

            VkBufferMemoryBarrier.Buffer ready = VkBufferMemoryBarrier.calloc(2, stack);
            bufferBarrier(ready.get(0), commands, CULL_COMMAND_BYTES,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            bufferBarrier(ready.get(1), counters, COUNTER_BYTES,
                    VK10.VK_ACCESS_SHADER_WRITE_BIT, VK10.VK_ACCESS_INDIRECT_COMMAND_READ_BIT);
            VK10.vkCmdPipelineBarrier(commandBuffer, VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                    VK10.VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT, 0, null, ready, null);
            org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
        }
        shadowIndirectCommandBuffer = commandBuffer.address();
        shadowIndirectSlot = slot;
        drawStage.armShadowIndirect(shadowFrameId);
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
        if (watchedSlots.isEmpty()) {
            return;
        }
        MemorySegment counters = mapped(cullCounters[slot], COUNTER_BYTES);
        MemorySegment commands = mapped(cullCommands[slot], CULL_COMMAND_BYTES);
        for (int region = 0; region < 6; region++) {
            int count = counters.get(ValueLayout.JAVA_INT, (long) region * Integer.BYTES);
            if (count < 0 || count > MAX_SECTIONS) {
                continue;
            }
            long regionBase = (long) region * MAX_SECTIONS * COMMAND_STRIDE;
            for (int i = 0; i < count; i++) {
                long base = regionBase + (long) i * COMMAND_STRIDE;
                int firstInstance = commands.get(ValueLayout.JAVA_INT, base + 12L);
                org.soutalab.facet.core.geometry.SectionDesc desc = watchedSlots.get(firstInstance);
                if (desc == null) {
                    continue;
                }
                int vertexCount = commands.get(ValueLayout.JAVA_INT, base);
                int firstVertex = commands.get(ValueLayout.JAVA_INT, base + 8L);
                org.soutalab.facet.vulkan.SectionQuadCensus.noteIssuedCommand(
                        desc.sectionX(), desc.sectionY(), desc.sectionZ(),
                        region / 2, region % 2, firstVertex / 6, vertexCount / 6,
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

    @Override
    public boolean canDrawIndirect() {
        return context.drawIndirectCountEnabled();
    }

    @Override
    public void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer) {
        drawPass(stream, kind, layer, null);
    }

    @Override
    public void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer,
                         TerrainStageProgram program) {
        if (!context.drawIndirectCountEnabled()) {
            return;
        }
        ShellStream shell = stream instanceof ShellStream s ? s : null;
        VkCommandBuffer cmd = shell != null
                ? shell.commandBuffer()
                : new VkCommandBuffer(stream.nativeCommandBuffer(), context.device());
        int slot = Math.floorMod(stream.frameSlot(), FRAME_SLOTS);
        VulkanHostBuffer cmds = kind.isShadow() ? shadowCullCommands[slot] : cullCommands[slot];
        VulkanHostBuffer ctrs = kind.isShadow() ? shadowCullCounters[slot] : cullCounters[slot];
        for (int streamIndex = 0; streamIndex < 2; streamIndex++) {
            if (shell != null) {
                shell.bindTerrainProgram(streamIndex == 0
                        ? axisPrograms[kind.ordinal()] : generalPrograms[kind.ordinal()]);
            } else if (program != null) {
                TerrainStageProgram streamProgram = streamIndex == 0
                        ? program
                        : (program.generalStreamVariant() != null
                                ? program.generalStreamVariant() : program);
                stream.bindTerrainProgram(streamProgram);
            }
            int region = layer * 2 + streamIndex;
            VK12.vkCmdDrawIndirectCount(cmd, cmds.buffer(),
                    (long) region * MAX_SECTIONS * COMMAND_STRIDE, ctrs.buffer(),
                    (long) region * Integer.BYTES, MAX_SECTIONS, COMMAND_STRIDE);
            Lane1SinkTrace.noteCountDraw(this.frameId, layer);
        }
    }

    public synchronized boolean hiZValid() {
        return hiZValid;
    }

    public synchronized int hiZGuardCount() {
        return hiZGuardCount;
    }

    /**
     * Records a depth seed and its MAX-reduced mips outside rendering, after the frame's
     * depth writes. Call once per frame on the acquired scheduler slot.
     */
    public synchronized void recordHiZBuild(VkCommandBuffer commandBuffer, FrameImageTarget target, int frameSlot) {
        if (!this.hiZ || !computeQueue || !(target instanceof GllessFrameTarget owned)
                || owned.width() <= 0 || owned.height() <= 0 || target.depthImage() == VK10.VK_NULL_HANDLE) {
            return;
        }
        int slot = Math.floorMod(frameSlot, FRAME_SLOTS);
        int width = owned.width();
        int height = owned.height();
        int depthFormat = VulkanFormatDepth();
        ensureHiZResources(slot, owned, depthFormat);
        int depthLayout = target.depthLayout();
        int depthAspect = depthAspectMask(depthFormat);
        int compute = VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
        int allCommands = VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
        int shaderRead = VK10.VK_ACCESS_SHADER_READ_BIT;
        int shaderReadWrite = shaderRead | VK10.VK_ACCESS_SHADER_WRITE_BIT;
        int memoryReadWrite = VK10.VK_ACCESS_MEMORY_READ_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT;
        int general = VK10.VK_IMAGE_LAYOUT_GENERAL;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // This also orders depth writes when the target already rests in GENERAL.
            imageBarrier(commandBuffer, stack, target.depthImage(), depthAspect, 1,
                    depthLayout, general, allCommands, compute, memoryReadWrite, shaderRead);
            if (pyramid.inGeneral) {
                imageBarrier(commandBuffer, stack, pyramid.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT, pyramid.levels,
                        general, general, compute, compute, shaderReadWrite, shaderReadWrite);
            } else {
                pyramid.toGeneral(commandBuffer, stack);
            }
            ByteBuffer push = stack.malloc(Integer.BYTES);
            for (int level = 0; level < pyramid.levels; level++) {
                hiZProgram.bind(commandBuffer, slot * MAX_HIZ_LEVELS + level, stack);
                push.putInt(0, level);
                VK10.vkCmdPushConstants(commandBuffer, hiZProgram.layout, VK10.VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                int w = Math.max(1, width >> level);
                int h = Math.max(1, height >> level);
                VK10.vkCmdDispatch(commandBuffer, (w + 7) / 8, (h + 7) / 8, 1);
                if (level + 1 < pyramid.levels) {
                    imageBarrier(commandBuffer, stack, pyramid.image, VK10.VK_IMAGE_ASPECT_COLOR_BIT, pyramid.levels,
                            general, general, compute, compute, shaderReadWrite, shaderReadWrite);
                }
            }
            imageBarrier(commandBuffer, stack, target.depthImage(), depthAspect, 1,
                    general, depthLayout, compute, allCommands, shaderRead, memoryReadWrite);
        }
        pyramid.built = true;
        hiZValid = !hiZGuarded;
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
        VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(1, stack);
        VkImageMemoryBarrier barrier = barriers.get(0).sType$Default().image(image)
                .oldLayout(oldLayout).newLayout(newLayout).srcAccessMask(srcAccess).dstAccessMask(dstAccess)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED);
        barrier.subresourceRange().set(aspect, 0, levels, 0, 1);
        VK10.vkCmdPipelineBarrier(cmd, srcStage, dstStage, 0, null, null, barriers);
        org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
    }

    private void ensureCullResources(int slot) {
        int storage = VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        if (cullProgram == null) {
            ensureHiZSampler();
            int depthFormat = VulkanFormatDepth();
            if (dummyDepth == null) {
                dummyDepth = new HiZImage(1, 1, 1, depthFormat,
                        VK10.VK_IMAGE_ASPECT_DEPTH_BIT, depthAspectMask(depthFormat),
                        VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT);
            }
            cullProgram = new ComputeProgram(Lane1Shaders.CULL_COMPUTE, PUSH_BYTES, FRAME_SLOTS * 2,
                    storage, storage, storage, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, storage);
        }
        int indirectStorage = VK10.VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        if (cullCommands[slot] == null) {
            cullCommands[slot] = new VulkanHostBuffer(context, CULL_COMMAND_BYTES, indirectStorage);
        }
        if (cullCounters[slot] == null) {
            cullCounters[slot] = new VulkanHostBuffer(context, COUNTER_BYTES, indirectStorage);
        }
        if (shadowCullCommands[slot] == null) {
            shadowCullCommands[slot] = new VulkanHostBuffer(context, CULL_COMMAND_BYTES, indirectStorage);
        }
        if (shadowCullCounters[slot] == null) {
            shadowCullCounters[slot] = new VulkanHostBuffer(context, COUNTER_BYTES, indirectStorage);
        }
    }

    private void ensureHiZSampler() {
        if (hiZSampler == VK10.VK_NULL_HANDLE) {
            // Sampled depth formats need not support linear filtering.
            hiZSampler = createSampler(VK10.VK_FILTER_NEAREST, true, VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST);
        }
    }

    private void ensureHiZResources(int slot, GllessFrameTarget target, int depthFormat) {
        int width = target.width();
        int height = target.height();
        long depthImage = target.depthImage();
        ensureHiZSampler();
        if (hiZProgram == null) {
            hiZProgram = new ComputeProgram(Lane1Shaders.HIZ_COMPUTE, Integer.BYTES, FRAME_SLOTS * MAX_HIZ_LEVELS,
                    VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE);
        }
        if (pyramid == null || width != pyramid.width || height != pyramid.height) {
            // The helper counts the levels from the half-resolution reduction. Include the full-resolution seed.
            int levels = width == 1 && height == 1 ? 1 : 1 + TerrainCullStage.hiZPyramidLevels(width, height);
            HiZImage next = new HiZImage(width, height, levels, VK10.VK_FORMAT_R32_SFLOAT,
                    VK10.VK_IMAGE_ASPECT_COLOR_BIT, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
                    VK10.VK_IMAGE_USAGE_SAMPLED_BIT | VK10.VK_IMAGE_USAGE_STORAGE_BIT);
            if (pyramid != null) {
                pyramid.release();
            }
            pyramid = next;
            hiZValid = false;
        }
        HiZSlot bound = hiZSlots[slot];
        if (bound == null) {
            bound = new HiZSlot();
            hiZSlots[slot] = bound;
        }
        boolean sameDepth = bound.target == target && bound.depthImage == depthImage;
        if (sameDepth && bound.pyramid == pyramid) {
            return;
        }
        if (!sameDepth) {
            long depthView = createImageView(depthImage, depthFormat, VK10.VK_IMAGE_ASPECT_DEPTH_BIT, 0, 1);
            VK10.vkDestroyImageView(context.device(), bound.depthView, null);
            bound.depthView = depthView;
            bound.depthImage = depthImage;
            bound.target = target;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(pyramid.levels * 2, stack);
            for (int level = 0; level < pyramid.levels; level++) {
                long set = hiZProgram.sets[slot * MAX_HIZ_LEVELS + level];
                imageWrite(stack, writes.get(level * 2), set, 0, VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
                        level == 0 ? bound.depthView : pyramid.fullView, hiZSampler);
                imageWrite(stack, writes.get(level * 2 + 1), set, 1, VK10.VK_DESCRIPTOR_TYPE_STORAGE_IMAGE,
                        pyramid.levelViews[level], VK10.VK_NULL_HANDLE);
            }
            VK10.vkUpdateDescriptorSets(context.device(), writes, null);
        }
        pyramid.retain();
        if (bound.pyramid != null) {
            bound.pyramid.release();
        }
        bound.pyramid = pyramid;
    }

    private static final class HiZSlot {
        FrameImageTarget target;
        long depthImage;
        long depthView;
        HiZImage pyramid;
    }

    private static void imageWrite(MemoryStack stack, VkWriteDescriptorSet write, long set, int binding,
                                   int type, long view, long sampler) {
        VkDescriptorImageInfo.Buffer info = VkDescriptorImageInfo.calloc(1, stack);
        info.get(0).imageLayout(VK10.VK_IMAGE_LAYOUT_GENERAL).imageView(view).sampler(sampler);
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

        HiZImage(int width, int height, int levels, int format, int viewAspect, int barrierAspect, int usage) {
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
                imageBarrier(cmd, stack, image, barrierAspect, levels, VK10.VK_IMAGE_LAYOUT_UNDEFINED,
                        VK10.VK_IMAGE_LAYOUT_GENERAL, VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                        VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                        VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT);
                inGeneral = true;
            }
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
                check(VK10.vkCreateComputePipelines(context.device(), VK10.VK_NULL_HANDLE, pipelineInfo, null, out),
                        "create lane1 compute pipeline");
                pipeline = out.get(0);
            } catch (RuntimeException | LinkageError error) {
                delete();
                throw error;
            } finally {
                VK10.vkDestroyShaderModule(context.device(), module, null);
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
        private final VkCommandBuffer commandBuffer;
        private final long renderPass;
        private final int slot;
        private final int kindOrdinal;

        ShellStream(VkCommandBuffer commandBuffer, long renderPass, int slot, int kindOrdinal) {
            this.commandBuffer = commandBuffer;
            this.renderPass = renderPass;
            this.slot = slot;
            this.kindOrdinal = kindOrdinal;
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
            boolean general = program == generalPrograms[kindOrdinal];
            long pipeline = pipelineFor(renderPass, kindOrdinal, general, program);
            VK10.vkCmdBindPipeline(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            // P21: the terrain pipelines declare VK_DYNAMIC_STATE_FRONT_FACE. A main-view pass
            // over the borrowed present image runs under the inverted face (the viewport/scissor
            // flip is Lane 2's seats - the shell owns the pass bracket); shadow kinds draw into
            // the owned pair and keep the baked face. Issued at every bind: the state is dynamic,
            // and the seats that share this buffer issue their own at their binds.
            boolean flip = kindOrdinal < TerrainPassKind.SHADOW_SOLID.ordinal()
                    && FrameCoordinator.mainTargetBorrowedAny();
            org.lwjgl.vulkan.VK13.vkCmdSetFrontFace(commandBuffer,
                    org.soutalab.facet.vulkan.PresentFlip.frontFace(FRONT_FACE, flip));
            // R-125 sampling instrument: armed draws bind the capture set family
            // through the capture pipeline layout; off, the production pair as before.
            long layout = sampleCaptureArmed ? capturePipelineLayout : pipelineLayout;
            long boundSet = sampleCaptureArmed
                    ? captureSets[slot][kindOrdinal][general ? 1 : 0]
                    : sets[slot][kindOrdinal][general ? 1 : 0];
            try (MemoryStack stack = MemoryStack.stackPush()) {
                java.nio.LongBuffer set = stack.longs(boundSet);
                VK10.vkCmdBindDescriptorSets(commandBuffer, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                        layout, 0, set, null);
                ByteBuffer push = stack.malloc(PUSH_BYTES);
                writePushConstants(push);
                VK10.vkCmdPushConstants(commandBuffer, layout,
                        VK10.VK_SHADER_STAGE_VERTEX_BIT, 0, push);
            }
        }
    }

    /** Snapshot the values supplied to the native terrain vertex shader. */
    public synchronized SelectionMatrixDump.Terrain selectionMatrixSnapshot(SelectionMatrixDump.Viewport viewport) {
        return new SelectionMatrixDump.Terrain(viewProj, cameraSection.x(), cameraSection.y(), cameraSection.z(),
                cameraSection.fracX(), cameraSection.fracY(), cameraSection.fracZ(), viewport);
    }

    private void writePushConstants(ByteBuffer push) {
        FloatBuffer floats = push.asFloatBuffer();
        floats.put(viewProj, 0, 16);
        IntBuffer ints = push.asIntBuffer();
        ints.position(16);
        ints.put(cameraSection.x()).put(cameraSection.y()).put(cameraSection.z()).put(0);
        // The grid origin rides as SECTION coordinates (CS-4): the shader
        // subtracts them from the quad's section in int32, exact at any
        // world coordinate. The block-coordinate origin is always a
        // multiple of 16 (sectionFloor minus whole cells), so the shift is
        // exact, negative origins included.
        ints.put(gridOriginX >> 4).put(gridOriginY >> 4).put(gridOriginZ >> 4).put(0);
        ints.position(24);
        ints.put(lightCount);
        floats.position(25);
        floats.put(0.0f);
        ints.position(26);
        ints.put(textureCellCount).put(0);
        floats.position(28);
        floats.put(cameraSection.fracX()).put(cameraSection.fracY()).put(cameraSection.fracZ()).put(0.0f);
        push.position(0);
    }

    // ------------------------------------------------------------------
    // Programs, pipelines, descriptors
    // ------------------------------------------------------------------

    private void buildPrograms() {
        int[] axisWords = words(ModShaderCompiler.compile(Lane1Shaders.AXIS_VERTEX, true));
        int[] generalWords = words(ModShaderCompiler.compile(Lane1Shaders.GENERAL_VERTEX, true));
        // R-125 sampling instrument Part A: when armed, the capture fragment variants
        // replace the production fragment stages (same vertex stages, same shading);
        // when off, the production sources compile exactly as before.
        int[] fragmentWords = words(ModShaderCompiler.compile(sampleCaptureArmed
                ? Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE : Lane1Shaders.TERRAIN_FRAGMENT, false));
        int[] generalFragmentWords = words(ModShaderCompiler.compile(sampleCaptureArmed
                ? Lane1Shaders.GENERAL_FRAGMENT_CAPTURE : Lane1Shaders.GENERAL_FRAGMENT, false));
        AttachmentFormatKey formats = AttachmentFormatKey.of(
                new int[]{context.facet$frameColorFormat()}, VulkanFormatDepth(), 0);
        DescriptorBindingPlan plan = sampleCaptureArmed ? captureBindingPlan() : bindingPlan();
        for (int kind = 0; kind < KIND_COUNT; kind++) {
            TerrainPassKind passKind = TerrainPassKind.values()[kind];
            boolean translucent = kind == 2;
            BlendStateSpec blend = BlendStateSpec.uniform(
                    translucent ? AttachmentBlendSpec.alphaBlend() : AttachmentBlendSpec.opaque(), 1);
            // The records carry the cull decision the pipelines are built with
            // (pipelineFor reads faceCullEnabled and nothing else): the axis stream
            // culls back faces - its winding guarantee (see pipelineFor) makes every
            // packed quad front-facing from its outward side only - while the general
            // stream carries arbitrary model geometry and stays double-sided.
            axisPrograms[kind] = new TerrainStageProgram(passKind,
                    SpirvModuleBundle.of(axisWords, fragmentWords), formats, blend,
                    alphaCutoff(kind), !translucent, true, plan);
            generalPrograms[kind] = new TerrainStageProgram(passKind,
                    SpirvModuleBundle.of(generalWords, generalFragmentWords), formats, blend,
                    alphaCutoff(kind), !translucent, false, plan);
        }
    }

    private static int VulkanFormatDepth() {
        return org.soutalab.facet.vulkan.VulkanDepthFormat.chosen();
    }

    private static DescriptorBindingPlan bindingPlan() {
        EnumSet<ShaderStage> vertex = EnumSet.of(ShaderStage.VERTEX);
        EnumSet<ShaderStage> fragment = EnumSet.of(ShaderStage.FRAGMENT);
        List<DescriptorBindingPlan.Binding> bindings = new ArrayList<>();
        bindings.add(new DescriptorBindingPlan.Binding(0, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(1, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(2, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(3, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(4, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(5, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        bindings.add(new DescriptorBindingPlan.Binding(6, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER, fragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(7, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER, fragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(8, DescriptorBindingPlan.Kind.UNIFORM_BUFFER, fragment, 1));
        bindings.add(new DescriptorBindingPlan.Binding(9, DescriptorBindingPlan.Kind.STORAGE_BUFFER, vertex, 1));
        return new DescriptorBindingPlan(bindings);
    }

    /** The production plan plus the capture buffer's binding (R-125 sampling instrument). */
    private static DescriptorBindingPlan captureBindingPlan() {
        List<DescriptorBindingPlan.Binding> bindings = new ArrayList<>(bindingPlan().bindings());
        bindings.add(new DescriptorBindingPlan.Binding(SampledTexelCapture.CAPTURE_BINDING,
                DescriptorBindingPlan.Kind.STORAGE_BUFFER, EnumSet.of(ShaderStage.FRAGMENT), 1));
        return new DescriptorBindingPlan(bindings);
    }

    private static int[] words(byte[] spirv) {
        int[] words = new int[spirv.length / 4];
        ByteBuffer buffer = ByteBuffer.wrap(spirv).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        buffer.asIntBuffer().get(words);
        return words;
    }

    private long shaderModule(int[] spirvWords) {
        long key = (long) spirvWords.hashCode() << 32 | spirvWords.length;
        Long cached = shaderModules.get(key);
        if (cached != null) {
            return cached;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer code = stack.malloc(spirvWords.length * 4);
            code.asIntBuffer().put(spirvWords);
            VkShaderModuleCreateInfo info = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(code);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateShaderModule(context.device(), info, null, out), "create terrain shader module");
            long module = out.get(0);
            shaderModules.put(key, module);
            return module;
        }
    }

    /**
     * The cull mode the pipeline for {@code program} is built with, derived from the
     * program record alone: {@code faceCullEnabled} maps to back-face culling, disabled
     * maps to no culling. This is the only place the record's cull declaration becomes
     * pipeline state, so the declared value and the built pipeline cannot diverge
     * (BH17-C3: the axis records declared no culling while this seat hardcoded it on).
     */
    static int cullModeFor(TerrainStageProgram program) {
        return program.faceCullEnabled()
                ? VK10.VK_CULL_MODE_BACK_BIT
                : VK10.VK_CULL_MODE_NONE;
    }

    private long pipelineFor(long renderPass, int kindOrdinal, boolean general,
                             TerrainStageProgram program) {
        PipelineKey key = new PipelineKey(renderPass, kindOrdinal, general);
        Long cached = pipelines.get(key);
        if (cached != null) {
            return cached;
        }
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
                    .depthCompareOp(VK10.VK_COMPARE_OP_LESS_OR_EQUAL)
                    .depthBoundsTestEnable(false)
                    .stencilTestEnable(false);
            AttachmentBlendSpec blendSpec = program.blendSpec().forAttachment(0);
            VkPipelineColorBlendAttachmentState.Buffer attachment =
                    VkPipelineColorBlendAttachmentState.calloc(1, stack);
            attachment.get(0)
                    .blendEnable(blendSpec.blendEnabled())
                    .srcColorBlendFactor(blendFactor(blendSpec.srcColorFactor()))
                    .dstColorBlendFactor(blendFactor(blendSpec.dstColorFactor()))
                    .colorBlendOp(blendOp(blendSpec.colorOp()))
                    .srcAlphaBlendFactor(blendFactor(blendSpec.srcAlphaFactor()))
                    .dstAlphaBlendFactor(blendFactor(blendSpec.dstAlphaFactor()))
                    .alphaBlendOp(blendOp(blendSpec.alphaOp()))
                    .colorWriteMask(blendSpec.colorWriteMask());
            VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo
                    .calloc(stack)
                    .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO)
                    .pAttachments(attachment);
            IntBuffer dynamicStates = stack.ints(VK10.VK_DYNAMIC_STATE_VIEWPORT,
                    VK10.VK_DYNAMIC_STATE_SCISSOR, org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_FRONT_FACE);
            org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo dynamic =
                    org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo.calloc(stack)
                            .sType(VK10.VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO)
                            .pDynamicStates(dynamicStates);
            VkGraphicsPipelineCreateInfo.Buffer createInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            createInfo.get(0)
                    .sType(VK10.VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO)
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(assembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(raster)
                    .pMultisampleState(multisample)
                    .pDepthStencilState(depth)
                    .pColorBlendState(blend)
                    .pDynamicState(dynamic)
                    .layout(sampleCaptureArmed ? capturePipelineLayout : pipelineLayout)
                    .renderPass(renderPass)
                    .subpass(0);
            java.nio.LongBuffer out = stack.mallocLong(1);
            check(VK10.vkCreateGraphicsPipelines(context.device(), VK10.VK_NULL_HANDLE,
                    createInfo, null, out), "create lane1 terrain pipeline");
            long pipeline = out.get(0);
            pipelines.put(key, pipeline);
            return pipeline;
        }
    }

    private static int blendFactor(BlendFactor factor) {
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
            case SRC1_COLOR -> VK10.VK_BLEND_FACTOR_SRC1_COLOR;
            case ONE_MINUS_SRC1_COLOR -> VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC1_COLOR;
            case SRC1_ALPHA -> VK10.VK_BLEND_FACTOR_SRC1_ALPHA;
            case ONE_MINUS_SRC1_ALPHA -> VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC1_ALPHA;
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

    private long createSetLayout(boolean capture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int[] bindings = capture
                    ? new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9, SampledTexelCapture.CAPTURE_BINDING}
                    : new int[]{0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
            VkDescriptorSetLayoutBinding.Buffer layoutBindings =
                    VkDescriptorSetLayoutBinding.calloc(bindings.length, stack);
            for (int i = 0; i < bindings.length; i++) {
                int binding = bindings[i];
                boolean storage = binding <= 5 || binding == 9
                        || binding == SampledTexelCapture.CAPTURE_BINDING;
                layoutBindings.get(i)
                        .binding(binding)
                        .descriptorCount(1)
                        .descriptorType(storage
                                ? VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER
                                : binding <= 7
                                ? VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER
                                : VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                        // The capture buffer is written by the fragment stage alone;
                        // every other storage binding is a vertex-stage read.
                        .stageFlags(binding == SampledTexelCapture.CAPTURE_BINDING
                                ? VK10.VK_SHADER_STAGE_FRAGMENT_BIT
                                : storage
                                ? VK10.VK_SHADER_STAGE_VERTEX_BIT
                                : VK10.VK_SHADER_STAGE_FRAGMENT_BIT);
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
                    .stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT)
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

    private long createDescriptorPool(boolean capture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int setCount = FRAME_SLOTS * KIND_COUNT * 2;
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(3, stack);
            // Seven storage buffers per production set; the capture family adds the
            // binding-10 capture buffer as an eighth.
            sizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                    .descriptorCount(setCount * (capture ? 8 : 7));
            sizes.get(1).type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER).descriptorCount(setCount * 2);
            sizes.get(2).type(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER).descriptorCount(setCount);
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

    private void writeBufferDescriptors(long[][][] target, boolean capture) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            List<VkWriteDescriptorSet> writes = new ArrayList<>();
            for (int slot = 0; slot < FRAME_SLOTS; slot++) {
                for (int kind = 0; kind < KIND_COUNT; kind++) {
                    for (int stream = 0; stream < 2; stream++) {
                        long set = target[slot][kind][stream];
                        writes.add(bufferWrite(stack, set, 0, frameDescs[slot].buffer(), DESC_BYTES));
                        writes.add(bufferWrite(stack, set, 1, stream == 0
                                ? axisSpace.bufferHandle() : generalSpace.bufferHandle(),
                                stream == 0 ? AXIS_SLAB_BYTES : GENERAL_SLAB_BYTES));
                        writes.add(bufferWrite(stack, set, 2, auxSpace.bufferHandle(), AUX_SLAB_BYTES));
                        writes.add(bufferWrite(stack, set, 3, textureCellBuffer.buffer(), TEXTURE_CELL_BYTES));
                        writes.add(bufferWrite(stack, set, 9, textureRectBuffer.buffer(), TEXTURE_RECT_BYTES));
                        writes.add(bufferWrite(stack, set, 4, lightBuffer.buffer(),
                                LightGridBuilder.UBO_BYTES));
                        writes.add(bufferWrite(stack, set, 5, maskBuffer.buffer(),
                                LightGridBuilder.CLUSTER_MASK_BYTES));
                        writes.add(bufferWrite(stack, set, 8, fogBuffers[kind].buffer(), FOG_BYTES));
                        if (capture) {
                            writes.add(bufferWrite(stack, set, SampledTexelCapture.CAPTURE_BINDING,
                                    sampleCaptureBuffer.buffer(), SampledTexelCapture.BUFFER_BYTES));
                        }
                    }
                }
            }
            VkWriteDescriptorSet.Buffer buffer = VkWriteDescriptorSet.calloc(writes.size(), stack);
            for (int i = 0; i < writes.size(); i++) {
                buffer.put(i, writes.get(i));
            }
            VK10.vkUpdateDescriptorSets(context.device(), buffer, null);
        }
    }

    private VkWriteDescriptorSet bufferWrite(MemoryStack stack, long set, int binding,
                                             long bufferHandle, long range) {
        VkDescriptorBufferInfo.Buffer info = VkDescriptorBufferInfo.calloc(1, stack);
        info.get(0).buffer(bufferHandle).offset(0L).range(range);
        VkWriteDescriptorSet write = VkWriteDescriptorSet.calloc(stack);
        write.sType(VK10.VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                .dstSet(set)
                .dstBinding(binding)
                .descriptorCount(1)
                .descriptorType(binding == 8
                        ? VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER
                        : VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .pBufferInfo(info);
        return write;
    }

    private void writeImageDescriptors(int slot, long atlasView, long lightmapView) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // The capture set family (R-125 sampling instrument) binds the same images;
            // it is written alongside the production family whenever the views change.
            int families = sampleCaptureArmed ? 2 : 1;
            VkWriteDescriptorSet.Buffer writes =
                    VkWriteDescriptorSet.calloc(KIND_COUNT * 2 * 2 * families, stack);
            int index = 0;
            for (int family = 0; family < families; family++) {
                long[][][] familySets = family == 0 ? sets : captureSets;
                for (int kind = 0; kind < KIND_COUNT; kind++) {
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
        long created = createAtlasSampler(wanted, suppliedAnisotropy);
        long retired = this.atlasSampler;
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
        if (cullProgram != null) {
            cullProgram.delete();
        }
        if (hiZProgram != null) {
            hiZProgram.delete();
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
            if (shadowCullCommands[slot] != null) {
                shadowCullCommands[slot].delete();
            }
            if (shadowCullCounters[slot] != null) {
                shadowCullCounters[slot].delete();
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
        for (long module : shaderModules.values()) {
            VK10.vkDestroyShaderModule(context.device(), module, null);
        }
        shaderModules.clear();
        VK10.vkDestroySampler(context.device(), atlasSampler, null);
        VK10.vkDestroySampler(context.device(), lightmapSampler, null);
        VK10.vkDestroyDescriptorPool(context.device(), descriptorPool, null);
        VK10.vkDestroyPipelineLayout(context.device(), pipelineLayout, null);
        VK10.vkDestroyDescriptorSetLayout(context.device(), setLayout, null);
        if (sampleCaptureArmed) {
            // R-125 sampling instrument: the capture family's teardown mirrors its
            // construction; nothing here exists when the instrument is off.
            sampleCaptureBuffer.delete();
            VK10.vkDestroyDescriptorPool(context.device(), captureDescriptorPool, null);
            VK10.vkDestroyPipelineLayout(context.device(), capturePipelineLayout, null);
            VK10.vkDestroyDescriptorSetLayout(context.device(), captureSetLayout, null);
        }
        for (VulkanHostBuffer fog : fogBuffers) {
            fog.delete();
        }
        textureCellBuffer.delete();
        textureRectBuffer.delete();
        for (VulkanHostBuffer indirect : indirectBuffers) {
            indirect.delete();
        }
        lightBuffer.delete();
        maskBuffer.delete();
        axisSpace.close();
        generalSpace.close();
        auxSpace.close();
    }
}
