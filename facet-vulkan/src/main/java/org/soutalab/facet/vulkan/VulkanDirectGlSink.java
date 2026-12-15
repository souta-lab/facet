package org.soutalab.facet.vulkan;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_INDEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_VERTEX_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC;
import static org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason.*;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkClearAttachment;
import org.lwjgl.vulkan.VkClearRect;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCopy;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkStencilOpState;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;
import org.lwjgl.vulkan.VkViewport;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.glcompat.ComputeProgramHandle;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureSpec;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.IndexSpan;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;
import org.soutalab.facet.vulkan.hal.FrameLinearRing;
import org.soutalab.facet.vulkan.hal.FrameLinearRingAccess;
import org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;

/**
 * Facet's own Vulkan 1.3 sink for the direct-GL converter lane (v0.4.0 plan section 2.3,
 * interface 3): the implementation behind {@link DirectGlVulkanSink}. It replaces the supplier's
 * 276-declaration per-function backend SPI with this one class, which owns:
 * <ul>
 *   <li>a pipeline cache keyed by the full draw state (the core {@link DirectGlDrawState} plus
 *   the converter's extended fixed state and the program's vertex layout), so equal states share
 *   one {@code VkPipeline};</li>
 *   <li>the converter's texture seat on the HAL's single texture registry - converter textures
 *   are registry textures, and a texture a mod renders into is published into the same registry
 *   as an external image, so sampling later sees the very image the draw wrote (the blackness
 *   fixes' {@code SAMPLED} invariant is carried in every attachment image's usage flags);</li>
 *   <li>custom-framebuffer attachments backed by the {@link TransientAttachmentSlab};</li>
 *   <li>buffers as {@link VulkanHostBuffer}s - persistently mapped host-visible buffers backed
 *   by sub-allocations of the context's shared host-visible slabs, so a converter buffer never
 *   issues its own {@code vkAllocateMemory} (plan section 2.4: zero per-buffer allocations at
 *   runtime) and a delete hands the slab range back as a timeline-deferred release instead of
 *   freeing memory under a possibly in-flight submission;</li>
 *   <li>per-program uniform blocks: the executor packs a program's uniform values into one block
 *   and hands it over through {@link ShaderOps#uploadUniforms}. Each draw snapshots the packed
 *   bytes into its own aligned slice at set 0, binding 0.</li>
 *   <li>a program's own named guest blocks (declared through {@link ShaderOps#registerProgramBlocks}):
 *   the program gets its own pipeline layout - set 0 widened with the blocks' bindings beside
 *   the packed block, shared by every program whose block table has the same shape - and each
 *   draw allocates a fresh set 0 whose block descriptors name the guest buffers the executor
 *   resolved for that draw through {@link ShaderOps#setProgramBlockBuffers}, so a guest rebind
 *   between draws takes effect exactly as GL says. A block with nothing bound reads through a
 *   zero stand-in buffer. Programs without blocks never touch any of this: the shared layout
 *   and the cached uniform set stay exactly as they were.</li>
 * </ul>
 * Draws record into the frame's own command buffer, published per frame through
 * {@link DirectGlFrameBridge}: the bridge publishes a recording buffer, not an open rendering
 * instance - the frame's stage machinery opens and closes its own instances around its own
 * recording, and converter submissions arrive between stages, so every draw brackets its own
 * recording. A draw into a mod framebuffer ends the main rendering, renders into the side
 * target, and resumes the main rendering with a load; a draw whose target is the frame's main
 * target opens that target's rendering with a load (the resume's begin construction), records,
 * and ends it, so a custom FBO never hijacks the frame structure and a main-target draw never
 * lands outside an instance. When no frame is bound the draw is counted as dropped and nothing
 * is recorded.
 * <p>
 * Render-thread only, like everything it touches.
 */
public final class VulkanDirectGlSink implements DirectGlVulkanSink {

    /** The converter's uniform-block convention: set 0, binding 0, one block per program. */
    static final int UNIFORM_SET = 0;
    static final int UNIFORM_BINDING = 0;
    private static final int SAMPLER_SET = 1;
    private static final int MAX_SAMPLERS = 16;
    private static final int SAMPLER_SETS = 512;
    /** Max cached sampler sets per frame recording (reused within the same frame, DS-2 / q-0169). */
    static final int MAX_CACHED_SAMPLER_SETS_PER_FRAME = 512;
    /** Per-draw program sets (set 0 of a block program's own layout) one pool hands out. */
    private static final int PROGRAM_SETS = 512;
    /** Max cached program sets per (program, frame slot) before LRU eviction + retire. */
    static final int MAX_CACHED_PROGRAM_SETS_PER_SLOT = 16;
    /** Max pooled capture-held draw entries reused across frames (DS-21 / q-0180). */
    static final int MAX_POOLED_HELD_ENTRIES = 256;
    /** Max size of the reusable read-only zero buffer for createTexture2D (DS-10 / q-0175). */
    private static final int MAX_RETAINED_ZERO_TEX_BYTES = 1 << 20;
    /** Size of the zero stand-in buffer an unbound guest block reads through. */
    private static final int DUMMY_BYTES = 65536;

    private final VulkanContext context;
    private final VkDevice device;
    private final VulkanTextureRegistry textures;
    private final TransientAttachmentSlab attachmentSlab;
    /**
     * Opens the frame's recording on demand, installed by the funnel that owns the frame
     * (item 14-kei). A direct-GL draw can arrive while no recording is open - the menu phase
     * is the standing example: the GUI draws before any window flush opens the frame, so
     * CustomMainMenu's raw glBegin/glEnd image quads were refused NO_FRAME every menu frame
     * (no_frame=1547 by world join in legcamp-e-ftb1211f) while Lane 2 text queued and
     * presented over the white clear. The opener first drains queued Lane 2 groups (so draw
     * order against geometry offered before this draw is kept), then opens the recording the
     * same way the terrain entry does; the frame's ordinary present close ends it.
     */
    private java.util.function.BooleanSupplier frameRecordingOpener;

    /** Installs the funnel's frame-recording opener; see {@link #frameRecordingOpener}. */
    public void setFrameRecordingOpener(java.util.function.BooleanSupplier opener) {
        this.frameRecordingOpener = opener;
    }

    /**
     * Serves the Lane 2 immediate groups queued before a main-target draw,
     * installed by the funnel that owns them (the C-03 ordering seat). Lane 3
     * records synchronously at issue time, while a Lane 2 group is only queued
     * at offer time and recorded at a serve boundary - a bind, a clear, the
     * end of the world pass, the frame boundary. The GL draw boundary this
     * class is never was one of those seats, so a main-target draw issued
     * after Lane 2 geometry in program order was recorded UNDER that geometry:
     * in the C-03 scene the screen's queued background gradient and markers
     * were served at the frame boundary, over the raw-GL shapes the same
     * drawScreen had already drawn. The frame-recording opener above drains
     * the queue only when it has to open the recording; this seat drains it
     * before every main-target draw that records into an already-open frame.
     * The funnel's own guards (window busy, capture hold, framebuffer
     * replacement) decide whether a serve happens, so the call is inert
     * exactly where a serve would be wrong, and capture-held draws never
     * reach it - their emit at the settle follows the capture contract, not
     * this seat.
     */
    private Runnable pendingImmediateFlush;

    /** Installs the funnel's pending-group serve; see {@link #pendingImmediateFlush}. */
    public void setPendingImmediateFlush(Runnable flush) {
        this.pendingImmediateFlush = flush;
    }

    /**
     * Runs the installed pending-group serve, if one is installed. Package
     * private so the ordering contract test can drive this seat on an
     * unconstructed sink: the full submitDraw path to this seat needs a live
     * device, which the test documents instead.
     */
    void flushPendingImmediateBeforeMainDraw() {
        Runnable flush = this.pendingImmediateFlush;
        if (flush != null) {
            flush.run();
        }
    }

    /**
     * The open frame's slot, opening the recording first when none is open and an opener is
     * installed. Returns -1 when no recording could be opened (the caller refuses NO_FRAME,
     * as before). The command buffer is re-read by the caller after this returns, since an
     * opener that just ran is what published it.
     */
    private int frameSlotOpeningIfNeeded() {
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        int slot = cmd == null ? -1 : this.context.directGlFrameSlot();
        if (slot >= 0 || this.frameRecordingOpener == null) {
            return slot;
        }
        if (!this.frameRecordingOpener.getAsBoolean()) {
            return -1;
        }
        cmd = DirectGlFrameBridge.commandBuffer();
        return cmd == null ? -1 : this.context.directGlFrameSlot();
    }

    private final Long2ObjectOpenHashMap<BufferRec> buffers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<TextureRec> textureRecs = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<FboRec> framebuffers = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<ProgramRec> programs = new Long2ObjectOpenHashMap<>();
    private final Map<PipelineKey, Long> pipelineCache = new HashMap<>();
    /** Reusable lookup key for pipelineCache so cache hits allocate zero objects (DS-3 / q-0176). */
    private final PipelineKey pipelineLookup = new PipelineKey(16);
    private long nextBufferId = 1L;
    private long nextFramebufferId = 1L;
    private long nextProgramHandle = 1L;

    private long uniformAlignment;
    /** The device's maxUniformBufferRange: a Vulkan uint32, held unsigned in a long (see ensurePipelineLayout). */
    private long maxUniformRange;
    private long uniformSetLayout;
    private long pipelineLayout;
    private long samplerSetLayout;
    /**
     * Every sampler pool created for per-draw sampler sets, oldest first, with the number of
     * sets each has handed out and not yet taken back. Pools are only ever appended, never
     * destroyed or replaced while the sink lives - the same discipline as the uniform
     * {@link #descriptorPools}: a set stays valid for its pool's whole life, so growing past
     * one pool's {@link #SAMPLER_SETS} capacity appends a fresh pool instead of refusing the
     * draw (R4-16: the single fixed pool answered exhaustion with DESCRIPTOR_EXHAUSTED).
     * New allocations always come from the newest pool; a set's retire free returns its slot
     * to the pool it came from.
     */
    private final List<Long> samplerPools = new ArrayList<>();
    private final List<Integer> samplerPoolUsed = new ArrayList<>();
    /** Per-frame sampler descriptor set cache keyed by (imageView, sampler, imageLayout) tuple. */
    private final SamplerSetFrameCache samplerSetCache = new SamplerSetFrameCache(MAX_CACHED_SAMPLER_SETS_PER_FRAME);
    /** Pipeline layouts of programs with guest blocks, by block-plan signature. */
    private final Map<String, BlockLayout> blockLayouts = new HashMap<>();
    /** The pools per-draw program sets are allocated from; appended on growth, like {@link #samplerPools}. */
    private final List<Long> programSetPools = new ArrayList<>();
    private final List<Integer> programSetPoolUsed = new ArrayList<>();
    /** Reusable per-draw block resolution scratch (render-thread only, avoids per-draw arrays). */
    private final BufferRec[] scratchBlockGuests = new BufferRec[DirectGlBlockPlan.MAX_BLOCKS];
    private final long[] scratchBlockBuffers = new long[DirectGlBlockPlan.MAX_BLOCKS];
    private final long[] scratchBlockOffsets = new long[DirectGlBlockPlan.MAX_BLOCKS];
    private final long[] scratchBlockRanges = new long[DirectGlBlockPlan.MAX_BLOCKS];
    /** The zero stand-in an unbound guest block reads through; created on first need. */
    private VulkanHostBuffer dummyBuffer;
    /** Reusable read-only zero buffer for RGBA8 createTexture2D uploads up to 1 MiB. */
    private ByteBuffer zeroTextureScratch;
    /**
     * Every descriptor pool created for program uniform sets, oldest first. Pools are only ever
     * appended, never destroyed or replaced while the sink lives: a set allocated from an earlier
     * pool stays valid for the pool's whole life, so growing past one pool's capacity must not
     * invalidate the sets programs already hold (audit #16 F-1).
     */
    private final List<Long> descriptorPools = new ArrayList<>();
    /** How many sets the newest pool can still hand out / has handed out. */
    private int descriptorPoolCapacity;
    private int descriptorPoolUsed;

    /** Pool of capture-held main-target draw entries, reused across frames on the render thread. */
    private final HeldMainDrawEntry[] heldEntryPool = new HeldMainDrawEntry[MAX_POOLED_HELD_ENTRIES];
    /** #1542: frame generation whose pack-settled hand overlay already cleared main depth. */
    private long packHandOverlayDepthClearedGeneration = -1L;
    /** #1542: transient hand-overlay flag set by HeldMainDrawEntry.settle() for emitHeldMainDraw. */
    private boolean clearDepthForHandOverlay;
    private int heldEntryPoolSize;
    private ExtendedFixedState extendedState = ExtendedFixedState.DEFAULT;
    /** V-1 ledger of the dynamic state last recorded into the current command buffer. */
    private final DynamicStateLedger dynamicStateLedger = new DynamicStateLedger();
    /** The masked form of a partial-{@code glColorMask} clear, created on first use. */
    private MaskedClearDraw maskedClearDraw;

    public VulkanDirectGlSink(VulkanContext context, VulkanTextureRegistry textures,
                              TransientAttachmentSlab attachmentSlab) {
        this.context = context;
        this.device = context.device();
        this.textures = textures;
        this.attachmentSlab = attachmentSlab;
        this.context.setDirectGlTeardown(this::destroyShaderResourcesIdle);
    }

    // -- draws ---------------------------------------------------------------

    @Override
    public void submitDraw(DirectGlDrawState state, VertexBindingSpan vertices, IndexSpan indices,
                           DrawCommand draw) {
        BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.DRAW);
        flushPendingCompute();
        int slot = frameSlotOpeningIfNeeded();
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        if (slot < 0) {
            refuseDraw(NO_FRAME, "draw outside a frame recording");
            return;
        }
        ProgramRec program = this.programs.get(state.programHandle());
        BufferRec vertexBuffer = vertices == null ? null : this.buffers.get(vertices.bufferHandle());
        BufferRec indexBuffer = !draw.indexed() || indices == null ? null : this.buffers.get(indices.bufferHandle());
        if (program == null || vertexBuffer == null || (draw.indexed() && indexBuffer == null)) {
            refuseDraw(TARGET_INCOMPATIBLE, "program or geometry unavailable");
            return;
        }
        boolean mainTarget = state.renderTargetId() == 0;
        ActiveRenderTargets main = DirectGlFrameBridge.mainTargets();
        FboRec fbo = mainTarget ? null : this.framebuffers.get((long) state.renderTargetId());
        ActiveRenderTargets targets;
        if (mainTarget) {
            // The frame's main target stays the single published attachment it has always
            // been: a program with several fragment outputs is refused exactly as before,
            // because the Lane 2 overlay contract is built on the one main target.
            if (main == null || program.fragmentOutputs > 1) {
                refuseDraw(TARGET_INCOMPATIBLE, "color target or fragment output tuple unsupported");
                return;
            }
            targets = main;
        } else {
            if (fbo == null || (fbo.hasStaleExternalAttachment(this.textures)
                    && !refreshStaleExternalAttachments(fbo))) {
                refuseDraw(TARGET_INCOMPATIBLE, "color target or fragment output tuple unsupported");
                return;
            }
            // A guest framebuffer renders through its draw-buffer routing: fragment
            // output location i lands on the attachment point the routing names, and an
            // output the routing discards (or never reaches) never lands. The one tuple
            // mismatch left is a routing entry naming a point the framebuffer does not
            // supply - counted here, never silently served from point 0.
            targets = effectiveTargets(fbo);
            if (targets == null) {
                refuseDraw(TARGET_INCOMPATIBLE,
                        "draw buffer names an attachment the framebuffer does not supply");
                return;
            }
        }
        if (!program.blockPlan.supported()) {
            refuseDraw(TARGET_INCOMPATIBLE, program.blockPlan.unsupportedReason());
            return;
        }
        boolean hasBlocks = program.blockPlan.hasBlocks();
        ResolvedSampler[] samplers = null;
        if (program.samplerCount > 0) {
            samplers = resolveSamplers(cmd, program, fbo);
            if (samplers == null) return;
        }
        // Diagnostic claim (issue #1560, q-facet-v040-1858): bloomContentTrack armed
        // the pending extract target during this call's sampler resolution when this
        // draw is the bloom window's extraction draw.
        final boolean bloomExtractSubmit = bloomPendingExtractTarget != 0L && fbo != null
                && fbo.color != null && fbo.color.handle() == bloomPendingExtractTarget;
        if (bloomExtractSubmit) {
            bloomPendingExtractTarget = 0L;
            bloomPendingExtractProgram = state.programHandle();
        }
        ExtendedFixedState drawState = this.extendedState;
        long pipeline;
        try {
            pipeline = pipelineFor(state, drawState, program, targets, vertices);
        } catch (RuntimeException | LinkageError failure) {
            if (bloomExtractSubmit) {
                bloomExtractCensus("extract-submit",
                        "stage=pipeline result=refused error=" + failure);
            }
            refuseDraw(PIPELINE_FAILED, failure.toString());
            return;
        }
        if (pipeline == VK_NULL_HANDLE) {
            if (bloomExtractSubmit) {
                bloomExtractCensus("extract-submit", "stage=pipeline result=refused-null");
            }
            refuseDraw(PIPELINE_FAILED, "graphics pipeline creation failed");
            return;
        }
        if (GuiDrawCensus.ENABLED) {
            // The R-118 census's Lane 3 seat: one note per accepted draw, taken here - after the
            // pipeline exists, before the direct/held split - so a held draw counts exactly once.
            GuiDrawCensus.noteLane3Draw(state, vertices, draw);
        }
        // The C-03 target census's seat (q-facet-v040-1613), at the same point for the
        // same reason: which target this accepted draw records into - the frame's main
        // target (named by its colour image) or a guest framebuffer.
        DirectGlFrameBridge.MainImages lane3MainImages = mainTarget ? DirectGlFrameBridge.mainImages() : null;
        Lane3FrameTargetCensus.noteDraw(mainTarget,
                lane3MainImages == null ? 0L : lane3MainImages.colorImage());
        if (mainTarget) {
            // The C-03 arm census's seat (facet-c03seat2-1213 section 3), at the same
            // point for the same reason: the fixed state this main draw records under
            // and its vertex bounds under the GLSM matrices, so a re-run leg can
            // separate the depth / transform / frame-boundary / fixed-state seats.
            Lane3ArmCensus.noteMainDraw(FrameCoordinator.currentFrameIdAny(),
                    state.renderState().depthTestEnabled(), drawState.depthFunc(),
                    state.renderState().cullMode(),
                    PresentFlip.frontFace(frontFaceOf(drawState.frontFaceCcw()),
                            FrameCoordinator.mainTargetBorrowedAny()),
                    state.renderState().colorWriteMask(), state.renderState().blendEnabled(),
                    drawState.srcRgb(), drawState.dstRgb(), drawState.srcAlpha(), drawState.dstAlpha(),
                    Lane3ArmCensus.LINES
                            ? armNdcBounds(program, vertexBuffer, vertices, draw) : null,
                    lane3MainImages == null ? 0L : lane3MainImages.colorImage());
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            UniformDraw uniforms;
            ProgramSetDraw programSet = null;
            long samplerSet;
            long drawLayout = programLayoutFor(program);
            try {
                if (hasBlocks) {
                    programSet = allocateProgramSet(stack, program, slot);
                    uniforms = null;
                } else {
                    uniforms = snapshotUniforms(program, slot, stack);
                }
                samplerSet = samplers == null ? VK_NULL_HANDLE : allocateSamplerSet(stack, samplers);
            } catch (RuntimeException | LinkageError failure) {
                if (bloomExtractSubmit) {
                    bloomExtractCensus("extract-submit",
                            "stage=descriptor result=refused error=" + failure);
                }
                refuseDraw(descriptorStageReason(failure), failure.toString());
                return;
            }
            if (mainTarget && FrameCoordinator.captureActiveAny()) {
                // The Lane 2 capture hold (Sol ruling): a main-target draw inside the
                // capture zone is held with everything it resolved to - pipeline, the
                // uniform snapshot (a dynamic-offset set over the frame ring, valid
                // for the frame), the sampler set and the immutable draw state. It is
                // emitted once at the settle:
                // on pack success as an overlay over the final (the Q-B overlay
                // contract), on failure in capture order at this draw's own position.
                boolean inHandSection = FramePassTimings.handSectionActive();
                HeldMainDrawEntry heldEntry = acquireHeldMainDrawEntry(pipeline, uniforms, programSet,
                        drawLayout, samplerSet, vertexBuffer, indexBuffer, vertices, indices, draw, drawState,
                        inHandSection);
                boolean held = FrameCoordinator.holdEntryAny(heldEntry);
                if (held) {
                    // Pin both buffers for the hold's life: a destroy that lands
                    // before the settle (the assembler's stream replacement, or the
                    // guest deleting its own buffer) defers to the settle's release
                    // instead of zeroing the handle the emit is about to bind. The
                    // held entry's callbacks are the coordinator's exactly-once
                    // settle contract, so the pins always come back. One pin per
                    // reference: a buffer serving as both vertex and index source
                    // is pinned and released twice. The program set's block buffers
                    // take the same pins, one per descriptor reference: their
                    // destroy path is the guest's own orphaning or delete, and the
                    // emit's dead-handle net only inspects the vertex/index pair.
                    vertexBuffer.hold.pin();
                    if (indexBuffer != null) {
                        indexBuffer.hold.pin();
                    }
                    if (programSet != null) {
                        for (BufferRec blockBuffer : programSet.blockBuffers()) {
                            blockBuffer.hold.pin();
                        }
                    }
                    BackendCallCounters.noteLane3Draw();
                    Lane3FrameTargetCensus.noteHeldMainDraw();
                    return;
                }
                recycleHeldMainDrawEntry(heldEntry);
            }
            DirectGlFrameBridge.MainImages mainImages = DirectGlFrameBridge.mainImages();
            VulkanGlTexture mainSampledTexture = prepareExternalSamplers(cmd, samplers, mainImages);
            boolean sideOpen = false;
            try {
                if (!mainTarget) {
                    // A side-FBO draw is not held: it executes now, during the capture,
                    // and is censused as such (the ruling's Lane 3 census).
                    if (FrameCoordinator.captureActiveAny()) {
                        FrameCoordinator.noteLane3SideFboDuringCaptureAny();
                    }
                    closeOpenMainRendering(cmd);
                    beginSideRendering(cmd, stack, fbo, targets);
                    sideOpen = true;
                    this.dynamicStateLedger.invalidate();
                } else {
                    // The C-03 ordering seat: Lane 2 groups offered before this draw
                    // in program order are served first, so this draw records over
                    // them - the order GL promises - instead of being painted over
                    // when the queue drains at the frame boundary.
                    flushPendingImmediateBeforeMainDraw();
                    // The pack window's Lane 3 overlay (Q-B ruling): a direct-GL mod's draw
                    // on the main target passes during the window - ordinary mods keep
                    // working outranks the depth fidelity the overlay loses against the
                    // pack's own depth - and the pass is counted, not hidden. The count
                    // sits here, past every refusal exit, so it names draws that record.
                    if (FrameCoordinator.packWindowOpenAny()) {
                        FrameCoordinator.notePackLane3OverlayAny();
                    }
                    ensureMainRendering(cmd, stack, main);
                }
                VK10.vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                pushPointSize(cmd, stack, drawLayout, drawState);
                applyDynamicState(cmd, stack, targets, drawState, drawLayout, mainTarget);
                if (programSet != null) {
                    VK10.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, drawLayout,
                            UNIFORM_SET, stack.longs(programSet.set()), stack.ints(programSet.dynamicOffset()));
                } else if (uniforms != null) {
                    VK10.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, drawLayout,
                            UNIFORM_SET, stack.longs(uniforms.set()), stack.ints(uniforms.offset()));
                }
                if (samplerSet != VK_NULL_HANDLE) {
                    VK10.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, drawLayout,
                            SAMPLER_SET, stack.longs(samplerSet), null);
                }
                VK10.vkCmdBindVertexBuffers(cmd, 0, stack.longs(vertexBuffer.buffer.buffer()),
                        stack.longs(vertices.offsetBytes()));
                if (draw.indexed()) {
                    VK10.vkCmdBindIndexBuffer(cmd, indexBuffer.buffer.buffer(), indices.offsetBytes(),
                            indices.indexType() == IndexSpan.IndexType.UINT32
                                    ? VK10.VK_INDEX_TYPE_UINT32 : VK10.VK_INDEX_TYPE_UINT16);
                    VK10.vkCmdDrawIndexed(cmd, draw.indexCount(), draw.instanceCount(), draw.firstIndex(),
                            draw.vertexOffset(), draw.firstInstance());
                } else {
                    VK10.vkCmdDraw(cmd, draw.vertexCount(), draw.instanceCount(), draw.firstVertex(),
                            draw.firstInstance());
                }
                if (bloomExtractSubmit) {
                    // The attachment actually bound at recording time: the framebuffer's
                    // current colour image (re-read now, past beginSideRendering) and
                    // the effective targets' first colour view/format, compared in the
                    // leg analysis against the readback image named at resolution time.
                    long attachImage = fbo == null || fbo.color == null ? 0L : fbo.color.handle();
                    long attachView = targets == null || targets.colorAttachments().isEmpty()
                            ? 0L : targets.colorAttachments().get(0).imageViewHandle();
                    int attachFormat = targets == null || targets.colorAttachments().isEmpty()
                            ? 0 : targets.colorAttachments().get(0).format();
                    bloomExtractCensus("extract-submit",
                            "stage=recorded indexed=" + draw.indexed()
                                    + " indexCount=" + draw.indexCount()
                                    + " vertexCount=" + draw.vertexCount()
                                    + " instanceCount=" + draw.instanceCount()
                                    + " pipeline=0x" + Long.toHexString(pipeline)
                                    + " program=" + bloomPendingExtractProgram
                                    + " attachImage=0x" + Long.toHexString(attachImage)
                                    + " attachView=0x" + Long.toHexString(attachView)
                                    + " attachFormat=" + attachFormat
                                    + " extent=" + (targets == null ? 0 : targets.width())
                                    + "x" + (targets == null ? 0 : targets.height())
                                    + " colorWriteMask=" + state.renderState().colorWriteMask()
                                    + " blend=" + state.renderState().blendEnabled()
                                    + " depthTest=" + state.renderState().depthTestEnabled()
                                    + " uniformSet=" + (programSet != null ? "blocks"
                                            : uniforms == null ? "none"
                                            : "0x" + Long.toHexString(uniforms.set())
                                                    + "@" + uniforms.offset()));
                    // Eighth stage (q-facet-v040-1862): the recorded draw's execution
                    // interior - the packed uniform values this draw's snapshot carried,
                    // the sampler set's per-seat bindings as resolved for this draw, and
                    // the side target's depth state the pipeline was recorded against.
                    bloomExtractBindCensus(bloomBindDetail(program, programSet, uniforms,
                            samplers, samplerSet, drawLayout, fbo, targets, state, drawState));
                    // Ninth stage (q-facet-v040-1865): the pipeline/fragment identity
                    // and the effective colour state this draw was recorded under.
                    bloomExtractPipeCensus(bloomPipeDetail(pipeline, program, targets, state, drawState));
                    bloomExtractSpirvCensus(program);
                    // Twelfth stage (#1560): the emitted draw's descriptor set
                    // read back through the set-to-seat reverse table, plus the
                    // main colour image at this moment, so the leg can separate
                    // the descriptor / layout / content-timing seats.
                    bloomExtractExecCensus(bloomPendingExtractProgram, pipeline,
                            samplerSet, mainImages);
                }
            } finally {
                if (!mainTarget && sideOpen) {
                    finishSideRendering(cmd, stack, fbo);
                }
                if (mainSampledTexture != null && mainImages != null) {
                    mainSampledTexture.ensureHandBackLayout(cmd, mainImages.colorLayout());
                }
                // A main draw leaves the coalesced bracket open: the next main entrance
                // joins it, and the next other-kind entrance closes it first.
            }
        }
        BackendCallCounters.noteLane3Draw();
    }

    private HeldMainDrawEntry acquireHeldMainDrawEntry(long pipeline, UniformDraw uniforms,
                                                       ProgramSetDraw programSet, long drawLayout, long samplerSet,
                                                       BufferRec vertexBuffer, BufferRec indexBuffer,
                                                       VertexBindingSpan vertices, IndexSpan indices,
                                                       DrawCommand draw, ExtendedFixedState drawState,
                                                       boolean inHandSection) {
        HeldMainDrawEntry entry;
        if (this.heldEntryPoolSize > 0) {
            entry = this.heldEntryPool[--this.heldEntryPoolSize];
            this.heldEntryPool[this.heldEntryPoolSize] = null;
        } else {
            entry = new HeldMainDrawEntry(this);
        }
        entry.init(pipeline, uniforms, programSet, drawLayout, samplerSet,
                vertexBuffer, indexBuffer, vertices, indices, draw, drawState, inHandSection);
        return entry;
    }

    private void recycleHeldMainDrawEntry(HeldMainDrawEntry entry) {
        entry.clear();
        if (this.heldEntryPoolSize < this.heldEntryPool.length) {
            this.heldEntryPool[this.heldEntryPoolSize++] = entry;
        }
    }

    /**
     * Reusable {@link FrameCoordinator.HeldEntry} for capture-held main-target draws
     * (DS-21 / q-0180). Pooled per sink and cleared on settle so capture intervals do not
     * allocate an anonymous closure per draw.
     */
    private static final class HeldMainDrawEntry implements FrameCoordinator.HeldEntry {
        private final VulkanDirectGlSink owner;
        private long pipeline;
        private UniformDraw uniforms;
        private ProgramSetDraw programSet;
        private long drawLayout;
        private long samplerSet;
        private BufferRec vertexBuffer;
        private BufferRec indexBuffer;
        private VertexBindingSpan vertices;
        private IndexSpan indices;
        private DrawCommand draw;
        private ExtendedFixedState drawState;
        private boolean inHandSection;

        HeldMainDrawEntry(VulkanDirectGlSink owner) {
            this.owner = owner;
        }

        void init(long pipeline, UniformDraw uniforms, ProgramSetDraw programSet, long drawLayout,
                  long samplerSet, BufferRec vertexBuffer, BufferRec indexBuffer,
                  VertexBindingSpan vertices, IndexSpan indices, DrawCommand draw,
                  ExtendedFixedState drawState, boolean inHandSection) {
            this.pipeline = pipeline;
            this.uniforms = uniforms;
            this.programSet = programSet;
            this.drawLayout = drawLayout;
            this.samplerSet = samplerSet;
            this.vertexBuffer = vertexBuffer;
            this.indexBuffer = indexBuffer;
            this.vertices = vertices;
            this.indices = indices;
            this.draw = draw;
            this.drawState = drawState;
            this.inHandSection = inHandSection;
        }

        void clear() {
            this.pipeline = VK_NULL_HANDLE;
            this.uniforms = null;
            this.programSet = null;
            this.drawLayout = VK_NULL_HANDLE;
            this.samplerSet = VK_NULL_HANDLE;
            this.vertexBuffer = null;
            this.indexBuffer = null;
            this.vertices = null;
            this.indices = null;
            this.draw = null;
            this.drawState = null;
            this.inHandSection = false;
        }

        @Override
        public FrameCoordinator.HeldKind kind() {
            return FrameCoordinator.HeldKind.LANE3;
        }

        @Override
        public void onPackSuccess() {
            settle(true);
        }

        @Override
        public void onPackFailure() {
            settle(false);
        }

        private void settle(boolean packSucceeded) {
            this.owner.clearDepthForHandOverlay = packSucceeded && this.inHandSection;
            try {
                this.owner.emitHeldMainDraw(this.pipeline, this.uniforms, this.programSet,
                        this.drawLayout, this.samplerSet, this.vertexBuffer, this.indexBuffer,
                        this.vertices, this.indices, this.draw, this.drawState);
            } finally {
                this.owner.clearDepthForHandOverlay = false;
                releaseHeldBuffer(this.vertexBuffer);
                if (this.indexBuffer != null) {
                    releaseHeldBuffer(this.indexBuffer);
                }
                releaseHeldBlockBuffers(this.programSet);
                this.owner.recycleHeldMainDrawEntry(this);
            }
        }
    }

    /**
     * Emits one main-target draw held by the Lane 2 capture, against the settle's
     * live frame bridge: the same bind / draw the immediate path records, inside
     * the coalesced main bracket (the settle fires held emits back to back, and
     * consecutive entries join the one open instance), counted as a Lane 3
     * overlay pass. A bridge that is no longer
     * recording drops the draw silently - the settle runs inside the frame's own
     * recording, so this is a guard, not an expected path.
     *
     * <p>The hold pin (see {@link HoldPin}) keeps the draw's buffers alive to this
     * point; the dead-handle check below is the safety net behind it. Binding a
     * zero handle is never a recoverable draw - on Intel it is a validation burst,
     * on RADV it loses the device - so a buffer found dead here drops the draw as
     * a counted, provenance-logged loss instead. The live path needs no such net:
     * it resolves and binds in one call stack, and a deleted buffer is already
     * absent from the map there, refused at lookup.
     */
    private void emitHeldMainDraw(long pipeline, UniformDraw uniforms, ProgramSetDraw programSet,
                                  long layout, long samplerSet,
                                  BufferRec vertexBuffer, BufferRec indexBuffer,
                                  VertexBindingSpan vertices, IndexSpan indices,
                                  DrawCommand draw, ExtendedFixedState drawState) {
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        ActiveRenderTargets main = DirectGlFrameBridge.mainTargets();
        if (cmd == null || main == null) {
            return;
        }
        long vertexHandle = vertexBuffer.buffer.buffer();
        boolean vertexDead = vertexHandle == VK_NULL_HANDLE;
        boolean indexDead = draw.indexed() && indexBuffer.buffer.buffer() == VK_NULL_HANDLE;
        if (vertexDead || indexDead) {
            BackendCallCounters.noteLane3DroppedDraw();
            DirectGlRefusalCensus.noteHeldDeadBufferDrop("dead="
                    + (vertexDead ? indexDead ? "vertex+index" : "vertex" : "index")
                    + " vertexSink=" + vertices.bufferHandle() + " (" + originOf(vertexBuffer) + ")"
                    + (draw.indexed()
                            ? " indexSink=" + indices.bufferHandle() + " (" + originOf(indexBuffer) + ")"
                            : ""));
            return;
        }
        FrameCoordinator.notePackLane3OverlayAny();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ensureMainRendering(cmd, stack, main);
            if (this.clearDepthForHandOverlay && main.depthAttachment() != null) {
                long gen = DirectGlFrameBridge.frameGeneration();
                if (gen != this.packHandOverlayDepthClearedGeneration) {
                    this.packHandOverlayDepthClearedGeneration = gen;
                    int w = main.width();
                    int h = main.height();
                    if (w > 0 && h > 0) {
                        VkClearAttachment.Buffer clearAtt = VkClearAttachment.calloc(1, stack);
                        clearAtt.get(0).aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT)
                                .clearValue().depthStencil().set(1.0f, 0);
                        VkClearRect.Buffer clearRect = VkClearRect.calloc(1, stack);
                        VkClearRect r = clearRect.get(0).baseArrayLayer(0).layerCount(1);
                        r.rect().offset().set(0, 0);
                        r.rect().extent().set(w, h);
                        VK10.vkCmdClearAttachments(cmd, clearAtt, clearRect);
                    }
                }
            }
            VK10.vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            pushPointSize(cmd, stack, layout, drawState);
            applyDynamicState(cmd, stack, main, drawState, layout, true);
            if (programSet != null) {
                VK10.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                        UNIFORM_SET, stack.longs(programSet.set()), stack.ints(programSet.dynamicOffset()));
            } else if (uniforms != null) {
                VK10.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                        UNIFORM_SET, stack.longs(uniforms.set()), stack.ints(uniforms.offset()));
            }
            if (samplerSet != VK_NULL_HANDLE) {
                VK10.vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout,
                        SAMPLER_SET, stack.longs(samplerSet), null);
            }
            VK10.vkCmdBindVertexBuffers(cmd, 0, stack.longs(vertexHandle),
                    stack.longs(vertices.offsetBytes()));
            if (draw.indexed()) {
                VK10.vkCmdBindIndexBuffer(cmd, indexBuffer.buffer.buffer(), indices.offsetBytes(),
                        indices.indexType() == IndexSpan.IndexType.UINT32
                                ? VK10.VK_INDEX_TYPE_UINT32 : VK10.VK_INDEX_TYPE_UINT16);
                VK10.vkCmdDrawIndexed(cmd, draw.indexCount(), draw.instanceCount(), draw.firstIndex(),
                        draw.vertexOffset(), draw.firstInstance());
            } else {
                VK10.vkCmdDraw(cmd, draw.vertexCount(), draw.instanceCount(), draw.firstVertex(),
                        draw.firstInstance());
            }
        }
    }

    /**
     * One resolved sampler seat: the descriptor triple a sampler set is written from,
     * whether the image behind it is a registry texture or a sink-held sampled image.
     * The resolution keeps the two families apart so the dimension guard can compare
     * what the program declared against what is actually bound.
     */
    record ResolvedSampler(long image, long imageView, long sampler, int imageLayout,
                           VulkanGlTexture externalTexture) {
        ResolvedSampler(long image, long imageView, long sampler, int imageLayout) {
            this(image, imageView, sampler, imageLayout, null);
        }
    }

    private ResolvedSampler[] resolveSamplers(VkCommandBuffer cmd, ProgramRec program, FboRec fbo) {
        if (program.samplerCount > MAX_SAMPLERS || program.samplerTextures == null) {
            refuseDraw(SAMPLER_UNBOUND, "sampler bindings are missing or exceed the available layout");
            return null;
        }
        // Reuse the program's scratch (prodwave26 candidate 6): both call sites consume
        // the result synchronously through allocateSamplerSet, whose frame cache copies
        // the values into its key (SamplerSetKey.copyOf) and never retains the array,
        // and no nested resolveSamplers call intervenes. A refusal returns null with the
        // scratch partially filled; the next call refills every seat before any use.
        ResolvedSampler[] resolved = program.resolvedSamplersScratch;
        if (resolved == null || resolved.length != program.samplerCount) {
            resolved = new ResolvedSampler[program.samplerCount];
            program.resolvedSamplersScratch = resolved;
        }
        var main = DirectGlFrameBridge.mainImages();
        for (int i = 0; i < resolved.length; i++) {
            long id = program.samplerTextures[i];
            TextureDim expected = program.samplerDims == null || i >= program.samplerDims.length
                    ? null : program.samplerDims[i];
            TextureRec rec = id == 0 ? null : this.textureRecs.get(id);
            if (rec != null && rec.sampled != null) {
                // A sink-held sampled image (1D/3D/BC): the dimension guard is the
                // whole seat - a view whose type the shader does not expect is a
                // validation error (VUID-vkCmdDraw/Dispatch-viewType-07752), so a
                // mismatch refuses here instead of reaching the descriptor write.
                if (expected != null && expected != rec.sampled.dim()) {
                    refuseDraw(TARGET_INCOMPATIBLE, "sampler " + i + " declares " + expected
                            + " but the bound image is " + rec.sampled.dim());
                    return null;
                }
                long image = rec.sampled.image();
                if ((fbo != null && fbo.namesImage(image))
                        || (fbo == null && main != null
                                && (main.colorImage() == image || main.depthImage() == image))) {
                    refuseDraw(FEEDBACK, "sampler " + i + " aliases the draw attachment");
                    return null;
                }
                resolved[i] = new ResolvedSampler(image, rec.sampled.view(), samplerFor(rec),
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                continue;
            }
            VulkanGlTexture texture = id == 0 ? null : this.textures.existingExternal((int) id);
            if (texture == null && id != 0) {
                texture = this.textures.existing((int) id);
            }
            // A live external wrapper can still be stale (#1560, GTCEu Unreal Bloom recurrence):
            // the main framebuffer's colour name was published once at startup over the frame
            // target's owned image, and while later frames draw the world into a borrowed
            // direct-present image the wrapper kept naming the owned image nothing draws into.
            // The old gate never re-published a live external name, so the bloom composite
            // sampled the black owned image and overwrote the whole 3D world with it. The
            // publication is re-run when the wrapper's image is not the image the open main
            // rendering is drawing into: the publish resolves the name against the live frame
            // image (and, over a live borrow, refuses while noting the sampling demand that
            // bypasses the borrow from the next frame), so a refusal here refuses this draw
            // instead of compositing black over the world.
            //
            // The draw-target exemption the first form of this gate carried (skip the
            // re-publish when the wrapper's image names the draw target) is removed: an
            // FboRec realized from the same stale publication names the stale image as its
            // own attachment, so the exemption masked exactly the main-name case it was
            // meant to leave alone - on the 3b49d5f36 confirmation leg the gate fired on
            // the first bloom frame (two borrow-live publish refusals) and then never
            // again while the presented world stayed black. The genuine feedback case
            // needs no exemption here: the FEEDBACK refusal below runs on the resolved
            // image after this branch, so a name the re-publish resolves onto the draw
            // target's own current attachment is still refused there.
            boolean stalePublication = id != 0
                    && VulkanDescriptorWrites.facet$isLive(texture) && texture.isExternal()
                    && !texture.isDepthExternal() && main != null
                    && facet$staleFramebufferPublication(texture.image(), main.colorImage());
            // Diagnostic instrument (issue #1560, q-facet-v040-1845): the gate above is the bloom
            // composite's only re-publication trigger, and the q-1844 leg showed exactly two
            // borrow-live refusals and no attempt afterwards. Name the gate's inputs at the seat
            // so a leg can tell "never called for this name" from "called, gate closed" and from
            // "called, gate open, publish refused". Bounded; the counter is the census.
            if (id != 0 && texture != null && texture.isExternal() && !texture.isDepthExternal()
                    && FramebufferAttachmentTable.current().framebufferOfTexture((int) id) != 0
                    && SINK_GATE_PROBE_LINES++ < 48) {
                System.out.println("[Facet] FACET_SINK_GATE_PROBE id=" + id
                        + " image=0x" + Long.toHexString(texture.image())
                        + " main=" + (main == null ? "null" : "0x" + Long.toHexString(main.colorImage()))
                        + " stale=" + stalePublication
                        + " fbo=" + (fbo == null ? "null" : "set"));
            }
            if (id != 0 && ((!VulkanDescriptorWrites.facet$isLive(texture) || !texture.isExternal())
                    || stalePublication)
                    && FramebufferAttachmentTable.current().framebufferOfTexture((int) id) != 0
                    && DirectGlFrameBridge.hasFramebufferColorTexturePublisher()) {
                closeOpenMainRendering(cmd);
                if (!DirectGlFrameBridge.publishFramebufferColorTexture((int) id)) {
                    refuseDraw(SAMPLER_UNBOUND, "framebuffer sampler " + i + " could not be published");
                    return null;
                }
                texture = this.textures.existingExternal((int) id);
            }
            if (!VulkanDescriptorWrites.facet$isLive(texture)) {
                // The name can stand for pixels only the capture store holds: a guest
                // that uploaded through raw GL calls announced no image, and no Lane 2
                // lookup has materialized the mirror yet, so the non-creating lookup
                // above misses a texture that does exist. The registry's creating
                // lookup fills the mirror from the captured upload - the same supply
                // Lane 2's draws take - and a name with nothing behind it still
                // answers null there, refusing below exactly as before (glprobe
                // checker family, residual hunt (b)).
                texture = id == 0 ? null : this.textures.get((int) id);
            }
            if (!VulkanDescriptorWrites.facet$isLive(texture) || texture.isDepthExternal()) {
                refuseDraw(SAMPLER_UNBOUND, "sampler " + i + " lacks a live color texture");
                return null;
            }
            if (expected != null && expected != TextureDim.TEX_2D) {
                refuseDraw(TARGET_INCOMPATIBLE, "sampler " + i + " declares " + expected
                        + " but the bound texture is a 2D table texture");
                return null;
            }
            long image = texture.image();
            if ((fbo != null && fbo.namesImage(image))
                    || (fbo == null && main != null && (main.colorImage() == image || main.depthImage() == image))) {
                refuseDraw(FEEDBACK, "sampler " + i + " aliases the draw attachment");
                return null;
            }
            texture.facet$issueQueuedUploads();
            resolved[i] = new ResolvedSampler(image, texture.view(), texture.sampler(),
                    texture.samplingLayout(), texture.isExternal() ? texture : null);
            if (i == 1 && org.soutalab.facet.core.DebugProps.bool("facet.debug.samplerResolve")
                    && SAMPLER1_IMAGE_LINES++ < 64) {
                System.out.println("[Facet] FACET_SAMPLER1_IMAGE id=" + id + " image=" + image
                        + " view=" + texture.view() + " serial=" + texture.instanceSerial()
                        + " size=" + texture.width() + "x" + texture.height());
            }
        }
        // Diagnostic instrument (issue #1560, q-facet-v040-1847): the q-1846 leg excluded
        // every stale-publication gate branch - name=3 converges onto the live main image
        // before the bloom scene and the presentation is still identically black - so the
        // seat is downstream of the sink's name=3 resolution: the bloom composite's other
        // sampler inputs, the PingPong external FBO images, or the main image's content at
        // composite time. Name every resolved seat of any draw that samples at least one
        // external (published framebuffer) texture, together with the draw target's own
        // attachments and the bridge's main images. The q-1845/q-1846 probes exhausted a
        // plain 48-line cap before world entry; this probe instead deduplicates by the
        // draw's full resolution signature, so pre-world repetition costs one line per
        // distinct signature and bloom-frame signatures (new PingPong/main pairings) are
        // still recorded when they first occur. Bounded at 128 distinct signatures.
        boolean anyExternal = false;
        for (ResolvedSampler seat : resolved) {
            if (seat != null && seat.externalTexture() != null) { anyExternal = true; break; }
        }
        if (anyExternal) {
            StringBuilder sig = new StringBuilder();
            sig.append("fbo=");
            if (fbo == null) { sig.append("main"); }
            else {
                for (FramebufferImage c : fbo.colorImages) sig.append(c == null ? "0" : Long.toHexString(c.handle())).append(',');
                sig.append("/d=").append(fbo.depth == null ? "0" : Long.toHexString(fbo.depth.handle()));
            }
            sig.append(" seats=");
            for (int i = 0; i < resolved.length; i++) {
                sig.append(i).append(':').append(program.samplerTextures[i]).append('=')
                   .append(resolved[i] == null ? "0" : Long.toHexString(resolved[i].image()))
                   .append(resolved[i] != null && resolved[i].externalTexture() != null ? "X" : "").append(',');
            }
            String signature = sig.toString();
            boolean fresh;
            synchronized (BLOOM_INPUT_PROBE_SIGNATURES) {
                fresh = BLOOM_INPUT_PROBE_SIGNATURES.size() < 128
                        && BLOOM_INPUT_PROBE_SIGNATURES.add(signature);
            }
            if (fresh) {
                System.out.println("[Facet] FACET_BLOOM_INPUT_PROBE " + signature
                        + " main=" + (main == null ? "null"
                            : "0x" + Long.toHexString(main.colorImage())
                              + "/0x" + Long.toHexString(main.depthImage())));
            }
        }
        // Diagnostic instrument (issue #1560, q-facet-v040-1849): the q-1847 leg proved every
        // sampler resolution in the bloom chain correct, so the seat is downstream of
        // resolution: the CONTENT of the main image at composite time, the content of the
        // composite output, or a clear/copy that overwrites main after the composite. Track
        // the bloom window's main-target operations with sequence numbers and, once a
        // frame's final composite-back draw is seen, read the previous frame's extraction
        // image, composite output and main image back at the next frame's first stage draw
        // (by then that frame is submitted, so the synchronous copy reads a complete frame).
        bloomContentTrack(fbo, resolved, main, anyExternal);
        return resolved;
    }

    /** Distinct FACET_BLOOM_INPUT_PROBE signatures seen (issue #1560 diagnostic, q-facet-v040-1847). */
    private static final java.util.Set<String> BLOOM_INPUT_PROBE_SIGNATURES = new java.util.HashSet<>();

    // ---- FACET_BLOOM_CONTENT_PROBE state (issue #1560 diagnostic, q-facet-v040-1849) ----
    private static long bloomSeq;
    private static boolean bloomWindowOpen;
    private static boolean bloomFinalSeen;
    private static int bloomCensusLines;
    private static long bloomFirstStageImage;
    private static int bloomFirstStageW, bloomFirstStageH, bloomFirstStageLayout;
    private static long bloomLastStageImage;
    private static int bloomLastStageW, bloomLastStageH, bloomLastStageLayout;
    private static boolean bloomReadbackPending;
    private static long bloomSnapExtract, bloomSnapComposite, bloomSnapMain;
    private static int bloomSnapExtractW, bloomSnapExtractH, bloomSnapExtractLayout;
    private static int bloomSnapCompositeW, bloomSnapCompositeH, bloomSnapCompositeLayout;
    private static int bloomSnapMainW, bloomSnapMainH, bloomSnapMainLayout;
    private static int bloomReadbackSamples;

    // ---- FACET_BLOOM_EXTRACT_PROBE state (issue #1560 diagnostic, q-facet-v040-1851) ----
    // Sixth stage: the 1849 leg proved the extraction image (first stage target) is
    // completely empty in all 4 samples while main holds real content, and no clear/copy
    // in the bloom window writes main. Open questions: (a) is an extraction draw recorded
    // at all in each bloom window, and (b) who last wrote the extraction draw's input
    // image(s) before it ran. bloomLastWriter maps an image handle to the most recent
    // tracked writer event (draw / clear / blit) in recording order, updated for every
    // tracked target whether or not the bloom window is open, so the writer of main at
    // extraction time names the world-side draw that produced its content.
    private static final java.util.Map<Long, String> bloomLastWriter = new java.util.HashMap<>();
    private static long bloomWriterSeq;
    private static int bloomExtractLines;
    private static boolean bloomWindowExtractSeen;
    private static long bloomWindowExtractTarget;
    // Seventh stage (q-facet-v040-1858): bloomContentTrack runs inside resolveSamplers,
    // i.e. before pipeline creation, descriptor allocation and the actual vkCmdDraw
    // recording in submitDraw. It arms this pending target; submitDraw claims it when
    // the same call's framebuffer colour image matches, and then reports the draw's
    // fate past resolution: refused (with the stage), held, or recorded (with the
    // draw counts, the pipeline handle, the fixed state that could blacken every
    // pixel, and the attachment image/view actually bound at recording time).
    private static long bloomPendingExtractTarget;
    private static long bloomPendingExtractProgram;

    private static void bloomNoteWriter(long image, String kind) {
        if (image != 0L) {
            bloomLastWriter.put(Long.valueOf(image),
                    "event=" + (++bloomWriterSeq) + " kind=" + kind);
        }
    }

    private static void bloomExtractCensus(String kind, String detail) {
        if (bloomExtractLines++ > 220) {
            return;
        }
        System.out.println("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=" + kind + " " + detail);
    }

    // Eighth stage (q-facet-v040-1862): the bind census has its own line budget so
    // the stage-7 kinds keep the budget they were measured with.
    private static int bloomBindLines;

    private static void bloomExtractBindCensus(String detail) {
        if (bloomBindLines++ > 260) {
            return;
        }
        System.out.println("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=extract-bind " + detail);
    }

    // Twelfth stage (q-facet-v040-1868, spec in facet-1868static-1215 RESULT (b)):
    // the bind census reads the resolution at recording time, but the descriptor
    // set actually bound at emit time is a SamplerSetFrameCache product whose
    // written contents were never read back. bloomSetSeats is the reverse table
    // from set handle to the seats vkUpdateDescriptorSets wrote into it, recorded
    // in allocateSamplerSet and cleared on the cache's frame-generation rule, so
    // the extract-exec census below can name what the emitted draw's set really
    // holds. The extract draw's seat 0 image at emit time is also captured here
    // for the extract-input content readback (the snapshot the window-final
    // section hands to bloomReadbackOne alongside main-final).
    private static final java.util.Map<Long, ResolvedSampler[]> bloomSetSeats =
            new java.util.HashMap<>();
    private static long bloomSetSeatsGeneration;
    private static int bloomExecLines;
    private static long bloomExecInputImage;
    private static int bloomExecInputW, bloomExecInputH, bloomExecInputLayout;
    private static long bloomSnapExtractInput;
    private static int bloomSnapExtractInputW, bloomSnapExtractInputH, bloomSnapExtractInputLayout;

    private static void bloomSetSeatsSyncGeneration(long generation) {
        if (generation != bloomSetSeatsGeneration) {
            bloomSetSeatsGeneration = generation;
            bloomSetSeats.clear();
        }
    }

    private void bloomExtractExecCensus(long programHandle, long pipeline, long samplerSet,
                                        DirectGlFrameBridge.MainImages mainImages) {
        if (bloomExecLines++ > 260) {
            return;
        }
        ResolvedSampler[] seats = samplerSet == VK_NULL_HANDLE
                ? null : bloomSetSeats.get(Long.valueOf(samplerSet));
        ResolvedSampler seat0 = seats == null || seats.length == 0 ? null : seats[0];
        long mainColor = mainImages == null ? 0L : mainImages.colorImage();
        StringBuilder out = new StringBuilder(256);
        out.append("program=").append(programHandle)
                .append(" pipeline=0x").append(Long.toHexString(pipeline))
                .append(" samplerSet=")
                .append(samplerSet == VK_NULL_HANDLE ? "none" : "0x" + Long.toHexString(samplerSet))
                .append(" mainColor=0x").append(Long.toHexString(mainColor));
        if (seat0 == null) {
            out.append(" seat0=unrecorded");
        } else {
            out.append(" seat0.image=0x").append(Long.toHexString(seat0.image()))
                    .append(" seat0.view=0x").append(Long.toHexString(seat0.imageView()))
                    .append(" seat0.sampler=0x").append(Long.toHexString(seat0.sampler()))
                    .append(" seat0.layout=").append(seat0.imageLayout());
            String writer = bloomLastWriter.get(Long.valueOf(seat0.image()));
            out.append(" seat0.lastWriter=").append(writer == null ? "none-recorded" : writer);
            // The tracked layout of the main image is the bridge's MainImages
            // colour layout (the sink has no per-image layout map of its own);
            // it is only meaningful when seat 0 is the main image itself.
            int tracked = seat0.image() == mainColor && mainImages != null
                    ? mainImages.colorLayout() : -1;
            out.append(" seat0.trackedLayout=").append(tracked);
            bloomExecInputImage = seat0.image();
            bloomExecInputLayout = tracked >= 0 ? tracked : seat0.imageLayout();
            if (seat0.image() == mainColor) {
                ActiveRenderTargets mainTargets = DirectGlFrameBridge.mainTargets();
                bloomExecInputW = mainTargets == null ? 0 : mainTargets.width();
                bloomExecInputH = mainTargets == null ? 0 : mainTargets.height();
            } else {
                bloomExecInputW = 0;
                bloomExecInputH = 0;
            }
        }
        System.out.println("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=extract-exec " + out);
    }

    /**
     * The execution interior of the identified extraction draw, read at its recording
     * point: the packed uniform bytes the draw's snapshot carried (the exact values
     * the extract shader consumes, dumped as raw hex plus a little-endian float
     * reading), the per-seat sampler bindings resolved for this draw together with
     * the descriptor set and pipeline layout they were bound through, and the side
     * target's depth state (the effective targets' depth attachment, the guest
     * framebuffer's depth image, and the pipeline's depth test/write/compare state).
     */
    private static String bloomBindDetail(ProgramRec program, ProgramSetDraw programSet,
                                          UniformDraw uniforms, ResolvedSampler[] samplers,
                                          long samplerSet, long drawLayout, FboRec fbo,
                                          ActiveRenderTargets targets,
                                          DirectGlDrawState state, ExtendedFixedState drawState) {
        StringBuilder out = new StringBuilder(512);
        out.append("pipelineLayout=0x").append(Long.toHexString(drawLayout));
        if (programSet != null) {
            out.append(" uniformMode=blocks blockSet=0x")
                    .append(Long.toHexString(programSet.set()))
                    .append(" dynOffset=").append(programSet.dynamicOffset())
                    .append(" blockBuffers=").append(programSet.blockBuffers().size());
            for (BufferRec blockBuffer : programSet.blockBuffers()) {
                out.append(" bb=0x").append(Long.toHexString(blockBuffer.buffer.buffer()));
            }
        } else if (uniforms != null && program != null && program.uniforms != null) {
            byte[] values = program.uniforms;
            out.append(" uniformMode=packed uniformSet=0x")
                    .append(Long.toHexString(uniforms.set()))
                    .append('@').append(uniforms.offset())
                    .append(" uniformBytes=").append(values.length)
                    .append(" uniformHex=");
            int hexBytes = values.length; // stage 9 (q-facet-v040-1865): the full block, not the first 48B
            for (int i = 0; i < hexBytes; i++) {
                out.append(Character.forDigit((values[i] >> 4) & 0xF, 16))
                        .append(Character.forDigit(values[i] & 0xF, 16));
            }
            out.append(" uniformF32=");
            int floats = values.length / 4; // stage 9: every float in the block
            java.nio.ByteBuffer packed = java.nio.ByteBuffer.wrap(values)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < floats; i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(Float.toString(packed.getFloat(i * 4)));
            }
        } else {
            out.append(" uniformMode=none");
        }
        out.append(" samplerSet=")
                .append(samplerSet == VK_NULL_HANDLE ? "none" : "0x" + Long.toHexString(samplerSet))
                .append(" samplerCount=").append(samplers == null ? 0 : samplers.length);
        if (samplers != null) {
            for (int i = 0; i < samplers.length; i++) {
                ResolvedSampler sampler = samplers[i];
                if (sampler == null) {
                    out.append(" s").append(i).append("=null");
                    continue;
                }
                out.append(" s").append(i)
                        .append(".image=0x").append(Long.toHexString(sampler.image()))
                        .append(" s").append(i)
                        .append(".view=0x").append(Long.toHexString(sampler.imageView()))
                        .append(" s").append(i)
                        .append(".sampler=0x").append(Long.toHexString(sampler.sampler()))
                        .append(" s").append(i)
                        .append(".layout=").append(sampler.imageLayout());
            }
        }
        ActiveRenderTargets.RenderTargetView depth = targets == null ? null : targets.depthAttachment();
        out.append(" depthTest=").append(state.renderState().depthTestEnabled())
                .append(" depthWrite=").append(state.renderState().depthWriteEnabled())
                .append(" depthFunc=").append(drawState.depthFunc())
                .append(" depthAttach=").append(depth == null ? "none" : "present");
        if (depth != null) {
            out.append(" depthView=0x").append(Long.toHexString(depth.imageViewHandle()))
                    .append(" depthFormat=").append(depth.format())
                    .append(" depthLoad=").append(depth.loadOp())
                    .append(" depthStore=").append(depth.storeOp());
        }
        if (fbo != null && fbo.depth != null) {
            out.append(" fboDepthImage=0x").append(Long.toHexString(fbo.depth.handle()))
                    .append(" fboDepthFormat=").append(fbo.depth.format())
                    .append(" fboDepthAspects=").append(fbo.depth.aspects())
                    .append(" fboDepthLayout=").append(fbo.depth.layout())
                    .append(" stencil=").append(hasStencil(fbo.depth));
        } else {
            out.append(" fboDepthImage=none");
        }
        return out.toString();
    }

    /** FNV-1a 64 over the SPIR-V words, for module identity comparison across draws and runs. */
    private static long spirvWordsHash(int[] words) {
        if (words == null) {
            return 0L;
        }
        long hash = 0xcbf29ce484222325L;
        for (int word : words) {
            for (int shift = 0; shift < 32; shift += 8) {
                hash ^= (word >>> shift) & 0xFF;
                hash *= 0x100000001b3L;
            }
        }
        return hash;
    }

    // Ninth stage (q-facet-v040-1865): the pipeline/fragment identity census has its
    // own line budget, like the bind census before it.
    private static int bloomPipeLines;

    private static void bloomExtractPipeCensus(String detail) {
        if (bloomPipeLines++ > 260) {
            return;
        }
        System.out.println("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=extract-pipe " + detail);
    }

    // Eleventh stage (q-facet-v040-1868): full SPIR-V word dump of the one program
    // whose fragment module matches the stage-9 identity (335 words, FNV-1a
    // 0x5674b132e4eeb6e7). Dumped once per JVM, only at the extract draw's
    // recording point, so the census stays silent for every other program.
    private static boolean bloomSpirvDumped;

    private static void bloomExtractSpirvCensus(ProgramRec program) {
        if (program == null || bloomSpirvDumped) {
            return;
        }
        if (program.fragmentWordCount != 335
                || program.fragmentWordsHash != 0x5674b132e4eeb6e7L
                || program.fragmentWords == null) {
            return;
        }
        bloomSpirvDumped = true;
        System.out.println("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=extract-spirv stage=header"
                + " fragWords=" + program.fragmentWordCount
                + " fragWordsHash=0x" + Long.toHexString(program.fragmentWordsHash)
                + " vertWords=" + program.vertexWordCount
                + " vertWordsHash=0x" + Long.toHexString(program.vertexWordsHash));
        dumpSpirvWords("frag", program.fragmentWords);
        dumpSpirvWords("vert", program.vertexWords);
    }

    private static void dumpSpirvWords(String stage, int[] words) {
        if (words == null) {
            System.out.println("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=extract-spirv stage=" + stage + " words=none");
            return;
        }
        for (int base = 0; base < words.length; base += 16) {
            StringBuilder line = new StringBuilder(160);
            line.append("[Facet] FACET_BLOOM_EXTRACT_CENSUS kind=extract-spirv stage=").append(stage)
                    .append(" off=").append(base).append(" words=");
            int n = Math.min(16, words.length - base);
            for (int i = 0; i < n; i++) {
                if (i > 0) {
                    line.append(',');
                }
                line.append(String.format("%08x", words[base + i]));
            }
            System.out.println(line);
        }
    }

    /**
     * The pipeline-side identity of the identified extraction draw, read at its
     * recording point: the bound pipeline handle, the shader module handles the
     * program was created with together with the FNV-1a identity and word count of
     * the SPIR-V each module was created from, the colour format tuple the pipeline
     * was keyed on, and the effective colour state (blend enable/factors/equations,
     * colour write mask, logic op, per-attachment overrides) the pipeline creation
     * consumed for this draw.
     */
    private static String bloomPipeDetail(long pipeline, ProgramRec program,
                                          ActiveRenderTargets targets,
                                          DirectGlDrawState state, ExtendedFixedState drawState) {
        StringBuilder out = new StringBuilder(384);
        out.append("pipeline=0x").append(Long.toHexString(pipeline));
        if (program != null) {
            out.append(" vertModule=0x").append(Long.toHexString(program.vertexModule))
                    .append(" fragModule=0x").append(Long.toHexString(program.fragmentModule))
                    .append(" geomModule=0x").append(Long.toHexString(program.geometryModule))
                    .append(" vertWords=").append(program.vertexWordCount)
                    .append(" vertWordsHash=0x").append(Long.toHexString(program.vertexWordsHash))
                    .append(" fragWords=").append(program.fragmentWordCount)
                    .append(" fragWordsHash=0x").append(Long.toHexString(program.fragmentWordsHash));
        } else {
            out.append(" program=none");
        }
        out.append(" colorFormats=");
        if (targets == null || targets.colorAttachments().isEmpty()) {
            out.append("none");
        } else {
            for (int i = 0; i < targets.colorAttachments().size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(targets.colorAttachments().get(i).format());
            }
        }
        out.append(" depthFormat=").append(targets == null || targets.depthAttachment() == null
                ? VK10.VK_FORMAT_UNDEFINED : targets.depthAttachment().format());
        RenderStateKey key = state.renderState();
        out.append(" blend=").append(key.blendEnabled())
                .append(" colorWriteMask=").append(key.colorWriteMask())
                .append(" srcRgb=").append(drawState.srcRgb())
                .append(" dstRgb=").append(drawState.dstRgb())
                .append(" srcAlpha=").append(drawState.srcAlpha())
                .append(" dstAlpha=").append(drawState.dstAlpha())
                .append(" eqRgb=").append(drawState.blendEquationRgb())
                .append(" eqAlpha=").append(drawState.blendEquationAlpha())
                .append(" logicOpEnabled=").append(key.logicOpEnabled())
                .append(" logicOp=").append(drawState.logicOp())
                .append(" extHash=0x").append(Long.toHexString(drawState.hash()))
                .append(" perAttachBlend=").append(drawState.perAttachmentBlend().size());
        for (int i = 0; i < drawState.perAttachmentBlend().size(); i++) {
            ExtendedFixedState.AttachmentBlend per = drawState.perAttachmentBlend().get(i);
            out.append(" pa").append(i)
                    .append(".blend=").append(per.blendEnable())
                    .append(" pa").append(i)
                    .append(".mask=").append(per.colorWriteMask())
                    .append(" pa").append(i)
                    .append(".srcRgb=").append(per.srcRgb())
                    .append(" pa").append(i)
                    .append(".dstRgb=").append(per.dstRgb())
                    .append(" pa").append(i)
                    .append(".eqRgb=").append(per.equationRgb());
        }
        return out.toString();
    }

    private static void bloomCensus(String kind, String detail) {
        if (bloomCensusLines++ > 400) {
            return;
        }
        System.out.println("[Facet] FACET_BLOOM_CONTENT_CENSUS seq=" + (++bloomSeq)
                + " kind=" + kind + " " + detail);
    }

    private void bloomContentTrack(FboRec fbo, ResolvedSampler[] resolved,
                                   DirectGlFrameBridge.MainImages main, boolean anyExternal) {
        try {
            long mainColor = main == null ? 0L : main.colorImage();
            boolean seatsMain = false;
            for (ResolvedSampler seat : resolved) {
                if (seat != null && mainColor != 0L && seat.image() == mainColor) {
                    seatsMain = true;
                    break;
                }
            }
            // A guest framebuffer realised over the published main texture aliases the
            // main image (the pi census' side-alias case): its draws land on main too.
            boolean targetIsMain = fbo == null
                    || (mainColor != 0L && fbo.namesImage(mainColor));
            if (!targetIsMain && seatsMain) {
                // A bloom stage (extraction or composite) sampling the main image.
                if (bloomReadbackPending && bloomReadbackSamples < 4) {
                    bloomReadbackPending = false;
                    bloomReadbackSamples++;
                    bloomReadbackOne("extract", bloomSnapExtract, bloomSnapExtractW,
                            bloomSnapExtractH, bloomSnapExtractLayout);
                    bloomReadbackOne("composite", bloomSnapComposite, bloomSnapCompositeW,
                            bloomSnapCompositeH, bloomSnapCompositeLayout);
                    bloomReadbackOne("main-final", bloomSnapMain, bloomSnapMainW,
                            bloomSnapMainH, bloomSnapMainLayout);
                    bloomReadbackOne("extract-input", bloomSnapExtractInput,
                            bloomSnapExtractInputW, bloomSnapExtractInputH,
                            bloomSnapExtractInputLayout);
                }
                if (!bloomWindowOpen || bloomFinalSeen) {
                    // A stage draw after the previous frame's final draw opens the next
                    // frame's window; the census stays open across the final draw so a
                    // clear/copy landing after it is still recorded in sequence.
                    bloomWindowOpen = true;
                    bloomFinalSeen = false;
                    bloomFirstStageImage = 0L;
                    bloomExecInputImage = 0L;
                    bloomExecInputW = 0;
                    bloomExecInputH = 0;
                    bloomExecInputLayout = 0;
                    bloomWindowExtractSeen = false;
                    bloomWindowExtractTarget = 0L;
                    bloomCensus("window-open", "target=0x"
                            + Long.toHexString(fbo.color == null ? 0L : fbo.color.handle()));
                }
                long targetImage = fbo.color == null ? 0L : fbo.color.handle();
                int tw = fbo.targets == null ? 0 : fbo.targets.width();
                int th = fbo.targets == null ? 0 : fbo.targets.height();
                int tl = fbo.color == null ? 0 : fbo.color.layout();
                if (bloomFirstStageImage == 0L) {
                    // The window's first main-sampling stage draw is the extraction draw:
                    // it is the only stage whose input is the main image itself (later
                    // stages sample the previous stage's PingPong image). Record that it
                    // was recorded at all, and name the last tracked writer of every
                    // input image it samples, before noting this draw as the writer of
                    // its own target.
                    StringBuilder extractDetail = new StringBuilder();
                    extractDetail.append("target=0x").append(Long.toHexString(targetImage))
                            .append(" extent=").append(tw).append('x').append(th)
                            .append(" seats=");
                    for (int i = 0; i < resolved.length; i++) {
                        long seatImage = resolved[i] == null ? 0L : resolved[i].image();
                        extractDetail.append(i).append("=0x").append(Long.toHexString(seatImage))
                                .append(resolved[i] != null && resolved[i].externalTexture() != null
                                        ? "X" : "").append(',');
                    }
                    extractDetail.append(" writers=");
                    for (int i = 0; i < resolved.length; i++) {
                        long seatImage = resolved[i] == null ? 0L : resolved[i].image();
                        if (seatImage != 0L) {
                            String writer = bloomLastWriter.get(Long.valueOf(seatImage));
                            extractDetail.append(i).append("=0x").append(Long.toHexString(seatImage))
                                    .append('[').append(writer == null ? "none-recorded" : writer)
                                    .append("],");
                        }
                    }
                    bloomExtractCensus("extract-draw", extractDetail.toString());
                    bloomPendingExtractTarget = targetImage;
                    bloomWindowExtractSeen = true;
                    bloomWindowExtractTarget = targetImage;
                    bloomFirstStageImage = targetImage;
                    bloomFirstStageW = tw;
                    bloomFirstStageH = th;
                    bloomFirstStageLayout = tl;
                }
                bloomNoteWriter(targetImage, "stage-draw");
                bloomLastStageImage = targetImage;
                bloomLastStageW = tw;
                bloomLastStageH = th;
                bloomLastStageLayout = tl;
                bloomCensus("stage", "target=0x" + Long.toHexString(targetImage)
                        + " extent=" + tw + "x" + th);
                return;
            }
            if (targetIsMain) {
                // Track the writer of main even outside the bloom window: the world-side
                // draws that fill main precede the window, and the extraction census
                // names the last of them as its input writer.
                bloomNoteWriter(mainColor, anyExternal ? "main-draw-ext" : "main-draw");
            }
            if (targetIsMain && bloomWindowOpen) {
                StringBuilder seats = new StringBuilder();
                for (int i = 0; i < resolved.length; i++) {
                    seats.append(i).append('=')
                            .append(resolved[i] == null ? "0" : Long.toHexString(resolved[i].image()))
                            .append(',');
                }
                if (anyExternal && !bloomFinalSeen) {
                    bloomFinalSeen = true;
                    bloomExtractCensus("window-final",
                            "extractRecorded=" + bloomWindowExtractSeen
                                    + " extractTarget=0x"
                                    + Long.toHexString(bloomWindowExtractTarget));
                    bloomCensus("final", "seats=" + seats);
                    // Snapshot this frame's three images; they are read back at the next
                    // frame's first stage draw, when this frame has been submitted whole.
                    bloomSnapExtract = bloomFirstStageImage;
                    bloomSnapExtractW = bloomFirstStageW;
                    bloomSnapExtractH = bloomFirstStageH;
                    bloomSnapExtractLayout = bloomFirstStageLayout;
                    bloomSnapComposite = bloomLastStageImage;
                    bloomSnapCompositeW = bloomLastStageW;
                    bloomSnapCompositeH = bloomLastStageH;
                    bloomSnapCompositeLayout = bloomLastStageLayout;
                    ActiveRenderTargets mainTargets = DirectGlFrameBridge.mainTargets();
                    bloomSnapMain = mainColor;
                    bloomSnapMainW = mainTargets == null ? 0 : mainTargets.width();
                    bloomSnapMainH = mainTargets == null ? 0 : mainTargets.height();
                    bloomSnapMainLayout = main == null ? 0 : main.colorLayout();
                    bloomSnapExtractInput = bloomExecInputImage;
                    bloomSnapExtractInputW = bloomExecInputW;
                    bloomSnapExtractInputH = bloomExecInputH;
                    bloomSnapExtractInputLayout = bloomExecInputLayout;
                    bloomReadbackPending = bloomSnapComposite != 0L;
                } else {
                    bloomCensus(anyExternal ? "main-draw-after-final" : "main-draw",
                            "seats=" + seats);
                }
            }
            if (!targetIsMain && fbo != null && fbo.color != null) {
                // Any other guest draw (blur/downsample stages sampling the previous
                // PingPong image, or an unrelated writer) also writes its target: track
                // it so the writer named for an image is never silently a stage draw
                // when another draw wrote it last. The main-sampling stage branch above
                // returns before this point and notes its own writer there.
                bloomNoteWriter(fbo.color.handle(), "guest-draw");
            }
        } catch (Throwable error) {
            System.out.println("[Facet] FACET_BLOOM_CONTENT_CENSUS kind=track-failed error=" + error);
        }
    }

    /**
     * Synchronous one-image readback for the bloom content probe: copies {@code image} (resting
     * in {@code restingLayout}) to a host buffer through the context's one-shot command path
     * (which submits and waits), then prints per-byte-channel means, the black fraction and the
     * bright fraction. Byte channels are reported positionally (b0..b3) so the numbers are
     * valid for both RGBA8 and BGRA8 images. Diagnostic only; never throws.
     */
    private void bloomReadbackOne(String label, long image, int width, int height, int restingLayout) {
        if (image == 0L || width <= 0 || height <= 0) {
            System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK sample=" + bloomReadbackSamples
                    + " label=" + label + " skipped image=0x" + Long.toHexString(image)
                    + " extent=" + width + "x" + height);
            return;
        }
        long buffer = 0L;
        long memory = 0L;
        boolean submitted = false;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long bytes = (long) width * (long) height * 4L;
            org.lwjgl.vulkan.VkBufferCreateInfo bufferInfo = org.lwjgl.vulkan.VkBufferCreateInfo
                    .calloc(stack).sType$Default().size(bytes)
                    .usage(VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            if (VK10.vkCreateBuffer(this.device, bufferInfo, null, handle) != VK_SUCCESS) {
                System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK label=" + label + " createBuffer failed");
                return;
            }
            buffer = handle.get(0);
            org.lwjgl.vulkan.VkMemoryRequirements requirements =
                    org.lwjgl.vulkan.VkMemoryRequirements.calloc(stack);
            VK10.vkGetBufferMemoryRequirements(this.device, buffer, requirements);
            org.lwjgl.vulkan.VkMemoryAllocateInfo allocate = org.lwjgl.vulkan.VkMemoryAllocateInfo
                    .calloc(stack).sType$Default().allocationSize(requirements.size())
                    .memoryTypeIndex(this.context.memoryTypeIndex(requirements.memoryTypeBits(),
                            VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                    | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "the bloom content probe readback buffer"));
            if (VulkanContext.allocateMemory(this.device, allocate, handle, "readbackStaging") != VK_SUCCESS) {
                System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK label=" + label + " allocate failed");
                return;
            }
            memory = handle.get(0);
            if (VK10.vkBindBufferMemory(this.device, buffer, memory, 0) != VK_SUCCESS) {
                this.context.releaseReadbackAllocation(buffer, memory);
                buffer = 0L;
                memory = 0L;
                System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK label=" + label + " bind failed");
                return;
            }
            VkCommandBuffer commands = this.context.beginCommands();
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer toTransfer =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            toTransfer.get(0).sType$Default()
                    .oldLayout(restingLayout)
                    .newLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT);
            toTransfer.get(0).subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            VK10.vkCmdPipelineBarrier(commands,
                    VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toTransfer);
            org.lwjgl.vulkan.VkBufferImageCopy.Buffer copy =
                    org.lwjgl.vulkan.VkBufferImageCopy.calloc(1, stack);
            copy.get(0).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            copy.get(0).imageSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            copy.get(0).imageOffset().set(0, 0, 0);
            copy.get(0).imageExtent().set(width, height, 1);
            VK10.vkCmdCopyImageToBuffer(commands, image,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, copy);
            org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer back =
                    org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
            back.get(0).sType$Default()
                    .oldLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(restingLayout)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK10.VK_ACCESS_MEMORY_READ_BIT);
            back.get(0).subresourceRange()
                    .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            VK10.vkCmdPipelineBarrier(commands, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
                            | VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, back);
            this.context.endCommands(commands, "bloom-content-probe");
            submitted = true;
            org.lwjgl.PointerBuffer mapped = stack.mallocPointer(1);
            if (VK10.vkMapMemory(this.device, memory, 0, bytes, 0, mapped) != VK_SUCCESS) {
                System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK label=" + label + " map failed");
                return;
            }
            try {
                ByteBuffer pixels = MemoryUtil.memByteBuffer(mapped.get(0), (int) bytes);
                long[] sums = new long[4];
                long black = 0L;
                long bright = 0L;
                java.util.Set<Integer> distinct = new java.util.HashSet<>();
                long count = (long) width * (long) height;
                for (long p = 0; p < count; p++) {
                    int base = (int) (p * 4L);
                    int b0 = pixels.get(base) & 0xFF;
                    int b1 = pixels.get(base + 1) & 0xFF;
                    int b2 = pixels.get(base + 2) & 0xFF;
                    int b3 = pixels.get(base + 3) & 0xFF;
                    sums[0] += b0;
                    sums[1] += b1;
                    sums[2] += b2;
                    sums[3] += b3;
                    if (b0 <= 8 && b1 <= 8 && b2 <= 8) {
                        black++;
                    }
                    if (Math.max(b0, Math.max(b1, b2)) >= 32) {
                        bright++;
                    }
                    if (p % 13L == 0L) {
                        distinct.add(Integer.valueOf((b3 << 24) | (b0 << 16) | (b1 << 8) | b2));
                    }
                }
                System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK sample=" + bloomReadbackSamples
                        + " label=" + label + " image=0x" + Long.toHexString(image)
                        + " extent=" + width + "x" + height
                        + " mean=" + (sums[0] / count) + "," + (sums[1] / count) + ","
                        + (sums[2] / count) + "," + (sums[3] / count)
                        + " blackFrac=" + String.format(java.util.Locale.ROOT, "%.4f",
                                Double.valueOf((double) black / (double) count))
                        + " brightFrac=" + String.format(java.util.Locale.ROOT, "%.4f",
                                Double.valueOf((double) bright / (double) count))
                        + " distinctSampled=" + distinct.size());
            } finally {
                VK10.vkUnmapMemory(this.device, memory);
            }
        } catch (Throwable error) {
            System.out.println("[Facet] FACET_BLOOM_CONTENT_READBACK label=" + label
                    + " failed error=" + error);
        } finally {
            if (buffer != 0L || memory != 0L) {
                if (submitted) {
                    this.context.quarantineReadbackBuffer(buffer, memory, "bloom content probe");
                } else {
                    this.context.releaseReadbackAllocation(buffer, memory);
                }
            }
        }
    }

    /**
     * {@return whether a live external wrapper's image is stale as a framebuffer colour
     * publication}: the open main rendering is drawing into a different colour image than
     * the one the wrapper names. The draw target's own attachment is not exempted here:
     * an FboRec realized from the stale publication names the stale image itself, which
     * masked the main-name case on the 3b49d5f36 leg, and the feedback case is refused
     * by the dedicated FEEDBACK check on the resolved image in
     * {@link #resolveSamplers}. Static and pure so the rule is pinned without a device.
     */
    static boolean facet$staleFramebufferPublication(long publishedImage, long mainColorImage) {
        return publishedImage != 0L && mainColorImage != 0L && publishedImage != mainColorImage;
    }

    /** The cache key of one sampled image's VkSampler: its guest parameters, its LOD cap, and the device fact. */
    private record SamplerKey(SamplerParams params, int maxLodLevel, boolean filterLinearSupported) {
    }

    private static int SAMPLER1_IMAGE_LINES;

    /** Bounded FACET_SINK_GATE_PROBE lines (issue #1560 diagnostic, q-facet-v040-1845). */
    private static int SINK_GATE_PROBE_LINES;

    private final Map<SamplerKey, Long> samplerCache = new HashMap<>();

    /**
     * The VkSampler a sampled image is sampled with, from the sink's cache: the guest's
     * parameters as the store last pushed them, with the LOD clamped to the levels the
     * guest actually wrote (and to its GL_TEXTURE_MAX_LEVEL where it set one), so an
     * unwritten level's undefined texels are never addressed. Sampler objects are
     * shared by key and destroyed with the sink, so a 2D-only guest - which never
     * creates a sampled image - never pays for one.
     */
    private long samplerFor(TextureRec rec) {
        DirectGlSampledImage image = rec.sampled;
        int maxLodLevel = Math.max(0, Math.min(image.writtenPrefix() - 1, image.mipLevels() - 1));
        if (rec.guestMaxLevel >= 0) {
            maxLodLevel = Math.min(maxLodLevel, rec.guestMaxLevel);
        }
        SamplerKey key = new SamplerKey(rec.samplerParams, maxLodLevel, image.filterLinearSupported());
        Long cached = this.samplerCache.get(key);
        if (cached != null) {
            return cached;
        }
        long sampler = createSampler(key);
        this.samplerCache.put(key, sampler);
        return sampler;
    }

    private long createSampler(SamplerKey key) {
        SamplerParams params = key.params();
        boolean linear = key.filterLinearSupported();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var info = org.lwjgl.vulkan.VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(params.magLinear() && linear ? VK10.VK_FILTER_LINEAR : VK10.VK_FILTER_NEAREST)
                    .minFilter(params.minLinear() && linear ? VK10.VK_FILTER_LINEAR : VK10.VK_FILTER_NEAREST)
                    .mipmapMode(params.mipmapEnabled()
                            ? (params.mipmapLinear() ? VK10.VK_SAMPLER_MIPMAP_MODE_LINEAR
                                    : VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST)
                            : VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST)
                    .addressModeU(addressModeOf(params.wrapS()))
                    .addressModeV(addressModeOf(params.wrapT()))
                    .addressModeW(addressModeOf(params.wrapR()))
                    .minLod(0.0f)
                    .maxLod(params.mipmapEnabled() ? (float) key.maxLodLevel() : 0.0f)
                    .borderColor(VK10.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK)
                    .unnormalizedCoordinates(false);
            LongBuffer handle = stack.longs(0L);
            check(VK10.vkCreateSampler(this.device, info, null, handle), "vkCreateSampler(converter sampled image)");
            return handle.get(0);
        }
    }

    /** A GL wrap enum's VkSamplerAddressMode; anything unlisted keeps GL's own default, REPEAT. */
    private static int addressModeOf(int glWrap) {
        return switch (glWrap) {
            case 0x812F -> VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
            case 0x8370 -> VK10.VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
            case 0x812D -> VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_BORDER;
            default -> VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT;
        };
    }

    /**
     * Makes sure the newest sampler pool still has a free set, appending a fresh pool when it
     * does not. The previous pool is left fully alive - sets already allocated from it stay
     * valid - so crossing a pool boundary can never refuse a draw or dangle an in-flight set.
     */
    private void ensureSamplerPool(MemoryStack stack, LongBuffer handle) {
        if (!this.samplerPools.isEmpty()
                && this.samplerPoolUsed.get(this.samplerPoolUsed.size() - 1) < SAMPLER_SETS) {
            return;
        }
        var sizes = VkDescriptorPoolSize.calloc(1, stack);
        sizes.get(0).type(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                .descriptorCount(SAMPLER_SETS * MAX_SAMPLERS);
        var poolInfo = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                .flags(VK10.VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT).maxSets(SAMPLER_SETS).pPoolSizes(sizes);
        check(VK10.vkCreateDescriptorPool(this.device, poolInfo, null, handle), "create converter sampler pool");
        this.samplerPools.add(handle.get(0));
        this.samplerPoolUsed.add(0);
    }

    private long allocateSamplerSet(MemoryStack stack, ResolvedSampler[] textures) {
        long generation = DirectGlFrameBridge.frameGeneration();
        bloomSetSeatsSyncGeneration(generation);
        long cached = this.samplerSetCache.find(generation, textures);
        if (cached != VK_NULL_HANDLE) {
            return cached;
        }
        LongBuffer handle = stack.mallocLong(1);
        ensureSamplerPool(stack, handle);
        int poolIndex = this.samplerPools.size() - 1;
        long pool = this.samplerPools.get(poolIndex);
        var allocate = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                .descriptorPool(pool).pSetLayouts(stack.longs(this.samplerSetLayout));
        check(VK10.vkAllocateDescriptorSets(this.device, allocate, handle), "allocate converter sampler set");
        long set = handle.get(0);
        this.samplerPoolUsed.set(poolIndex, this.samplerPoolUsed.get(poolIndex) + 1);
        this.context.facet$retireCleanup("Lane 3 sampler set", () -> {
            int idx = samplerPools.indexOf(pool);
            if (idx >= 0) {
                VK10.vkFreeDescriptorSets(device, pool, set);
                samplerPoolUsed.set(idx, samplerPoolUsed.get(idx) - 1);
            }
        });

        var infos = VkDescriptorImageInfo.calloc(textures.length, stack);
        var writes = VkWriteDescriptorSet.calloc(textures.length, stack);
        for (int i = 0; i < textures.length; i++) {
            ResolvedSampler texture = textures[i];
            infos.get(i).imageView(texture.imageView()).sampler(texture.sampler()).imageLayout(texture.imageLayout());
            writes.get(i).sType$Default().dstSet(set).dstBinding(i).descriptorCount(1)
                    .descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .pImageInfo(VkDescriptorImageInfo.create(infos.get(i).address(), 1));
        }
        if (textures.length > 0) {
            VulkanDescriptorWrites.note(writes, "VulkanDirectGlSink", textures[0].image());
        }
        VK10.vkUpdateDescriptorSets(this.device, writes, null);
        this.samplerSetCache.put(generation, textures, set);
        // Twelfth stage (#1560): record what was actually written into this set
        // so the extract-exec census can read the emitted set's seats back.
        bloomSetSeats.put(Long.valueOf(set), textures.clone());
        return set;
    }

    static void refuseDraw(DirectGlRefusalCensus.Reason reason, String detail) {
        BackendCallCounters.noteLane3DroppedDraw();
        DirectGlRefusalCensus.note(reason, detail);
    }

    /**
     * Pending one-shot command buffer batching buffer-only compute dispatches
     * (no sampled images) so their SSBO writes can be flushed and read back to
     * CPU shadow memory within the same frame when {@link BufferOps#readBuffer}
     * runs (R-287: fp2 GPU frustum/vanilla culling -> CPU indirect decode).
     */
    private VkCommandBuffer pendingComputeCmd;

    private void flushPendingCompute() {
        VkCommandBuffer toSubmit = this.pendingComputeCmd;
        if (toSubmit == null) {
            return;
        }
        this.pendingComputeCmd = null;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier2.Buffer barriers = VkMemoryBarrier2.calloc(1, stack);
            barriers.get(0).sType$Default()
                    .srcStageMask(VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT)
                    .srcAccessMask(VK13.VK_ACCESS_2_SHADER_WRITE_BIT)
                    .dstStageMask(VK13.VK_PIPELINE_STAGE_2_HOST_BIT
                            | VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT)
                    .dstAccessMask(VK13.VK_ACCESS_2_HOST_READ_BIT
                            | VK13.VK_ACCESS_2_MEMORY_READ_BIT
                            | VK13.VK_ACCESS_2_MEMORY_WRITE_BIT);
            VK13.vkCmdPipelineBarrier2(toSubmit,
                    VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barriers));
            BackendCallCounters.noteBarrier();
        }
        this.context.endCommands(toSubmit, "directGlCompute");
    }

    @Override
    public void dispatchCompute(ComputeProgramHandle program, int groupsX, int groupsY, int groupsZ) {
        BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.DISPATCH);
        int slot = frameSlotOpeningIfNeeded();
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        if (slot < 0) {
            DirectGlRefusalCensus.note(NO_FRAME, "compute dispatch outside a frame recording");
            return;
        }
        ProgramRec rec = program == null ? null : this.programs.get(program.handle());
        if (rec == null || rec.vertexModule == VK_NULL_HANDLE) return;
        if (!rec.blockPlan.supported()) {
            refuseDraw(TARGET_INCOMPATIBLE, rec.blockPlan.unsupportedReason());
            return;
        }
        if (!ensureComputePipeline(rec)) {
            refuseDraw(PIPELINE_FAILED, "compute pipeline creation failed");
            return;
        }
        boolean hasBlocks = rec.blockPlan.hasBlocks();
        boolean hostReadableCompute = rec.samplerCount == 0 && hasBlocks;
        ResolvedSampler[] samplers = null;
        if (rec.samplerCount > 0) {
            samplers = resolveSamplers(cmd, rec, null);
            if (samplers == null) return;
        }
        VkCommandBuffer targetCmd;
        if (hostReadableCompute) {
            if (this.pendingComputeCmd == null) {
                this.pendingComputeCmd = this.context.beginCommands();
            }
            targetCmd = this.pendingComputeCmd;
        } else {
            flushPendingCompute();
            // A dispatch is recorded outside any rendering instance: close the coalesced
            // main bracket first if a main entrance left it open (bundle K, R-229). The
            // refusal returns above record nothing, so they leave the bracket untouched -
            // the same placement the pre-compute dispatch had relative to its own
            // no-pipeline return.
            closeOpenMainRendering(cmd);
            targetCmd = cmd;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ProgramSetDraw programSet = null;
            UniformDraw uniforms = null;
            long samplerSet = VK_NULL_HANDLE;
            long layout = programLayoutFor(rec);
            try {
                if (hasBlocks) {
                    programSet = allocateProgramSet(stack, rec, slot);
                } else {
                    uniforms = snapshotUniforms(rec, slot, stack);
                }
                samplerSet = samplers == null ? VK_NULL_HANDLE : allocateSamplerSet(stack, samplers);
            } catch (RuntimeException | LinkageError failure) {
                DirectGlRefusalCensus.note(descriptorStageReason(failure), failure.toString());
                return;
            }
            DirectGlFrameBridge.MainImages mainImages = DirectGlFrameBridge.mainImages();
            VulkanGlTexture mainSampledTexture = prepareExternalSamplers(targetCmd, samplers, mainImages);
            try {
                VK10.vkCmdBindPipeline(targetCmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, rec.computePipeline);
                if (programSet != null) {
                    VK10.vkCmdBindDescriptorSets(targetCmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, layout,
                            UNIFORM_SET, stack.longs(programSet.set()), stack.ints(programSet.dynamicOffset()));
                } else if (uniforms != null) {
                    VK10.vkCmdBindDescriptorSets(targetCmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, layout,
                            UNIFORM_SET, stack.longs(uniforms.set()), stack.ints(uniforms.offset()));
                }
                if (samplerSet != VK_NULL_HANDLE) {
                    VK10.vkCmdBindDescriptorSets(targetCmd, VK10.VK_PIPELINE_BIND_POINT_COMPUTE, layout,
                            SAMPLER_SET, stack.longs(samplerSet), null);
                }
                VK10.vkCmdDispatch(targetCmd, groupsX, groupsY, groupsZ);
            } finally {
                if (mainSampledTexture != null && mainImages != null) {
                    mainSampledTexture.ensureHandBackLayout(targetCmd, mainImages.colorLayout());
                }
            }
        }
        BackendCallCounters.noteLane3Dispatch();
    }

    /**
     * Builds the compute pipeline on first dispatch, against the layout the program's
     * registered block plan dictates. Creation cannot happen at
     * {@link ShaderOps#createComputeProgram}: the program store registers the program's
     * blocks after creating the sink program, so the layout is only final once the
     * registration has landed - the same reason the graphics path builds its pipelines
     * at draw time. A failed creation is latched on the record and reported once per
     * dispatch through the refusal census, like a failed graphics pipeline.
     */
    private boolean ensureComputePipeline(ProgramRec rec) {
        if (rec.computePipeline != VK_NULL_HANDLE) {
            return true;
        }
        if (rec.computePipelineFailed) {
            return false;
        }
        long layout = programLayoutFor(rec);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineShaderStageCreateInfo stage = VkPipelineShaderStageCreateInfo.calloc(stack)
                    .sType$Default().stage(VK10.VK_SHADER_STAGE_COMPUTE_BIT)
                    .module(rec.vertexModule).pName(stack.UTF8("main"));
            VkComputePipelineCreateInfo.Buffer createInfo =
                    VkComputePipelineCreateInfo.calloc(1, stack);
            createInfo.get(0).sType$Default().stage(stage).layout(layout);
            // Pipeline handles are 64-bit: the LWJGL binding takes a LongBuffer here.
            // (A PointerBuffer argument is a plain type error, but JDK 25's javac
            // reports it as an internal TransTypes NPE instead of an error.)
            java.nio.LongBuffer pipelines = stack.callocLong(1);
            int result = PipelineCreateCensus.createComputeUncached(this.device,
                    createInfo, pipelines, "directgl-compute");
            if (result == VK_SUCCESS) {
                rec.computePipeline = pipelines.get(0);
                return true;
            }
        } catch (RuntimeException | LinkageError failure) {
            // Latched below: the dispatch reports the failure through the census.
        }
        rec.computePipelineFailed = true;
        return false;
    }

    @Override
    public String facet$mirrorSourceFor(int glTextureId) {
        // The registry's own read-only census, reached through the sink seat so
        // the assembler's sampler-resolve readout can state what filled the
        // guest name's mirror beside the sink/guest branch bit (q-facet-v040-1084).
        return this.textures.facet$mirrorSourceFor(glTextureId);
    }

    @Override
    public void memoryBarrier(int barrierBits) {
        BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.BARRIER);
        if (barrierBits == 0) {
            return;
        }
        flushPendingCompute();
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        if (cmd == null) {
            DirectGlRefusalCensus.note(NO_FRAME, "memory barrier outside a frame recording");
            return;
        }
        // Close-first, like every other non-main entrance (the fp2 rerun #11
        // vkCmdPipelineBarrier2 09553 family): a barrier recorded inside the
        // held main instance is invalid, and this entrance was the one barrier
        // entrance the coalescing census missed - it arrived with the compute
        // bundle after the census was written and, until the surface routing
        // landed, no guest call reached it. The guest's barrier orders work
        // that includes the draws the held instance holds, so ending the
        // instance (its STORE) ahead of the barrier keeps the guest's
        // ordering intact and puts the barrier outside any instance; the
        // next main entrance reopens through the resume construction.
        closeOpenMainRendering(cmd);
        long[] masks = DirectGlBarrierMapping.map(barrierBits);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier2.Buffer barriers = VkMemoryBarrier2.calloc(1, stack);
            barriers.get(0).sType$Default()
                    .srcStageMask(masks[0]).srcAccessMask(masks[1])
                    .dstStageMask(masks[2]).dstAccessMask(masks[3]);
            VK13.vkCmdPipelineBarrier2(cmd,
                    VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barriers));
        }
        BackendCallCounters.noteBarrier();
    }

    // -- the coalesced main bracket (bundle K, R-229) --------------------------
    //
    // The sink holds at most one main-target rendering instance open, across
    // consecutive main entrances: a main draw, a main clear and a capture-settle
    // held emit join the instance the previous main entrance opened instead of
    // paying a begin/end pair each. The held state is keyed by the recording's
    // identity - the bridge's command buffer and the published targets object.
    // The coordinator builds a fresh targets object at every frame-head
    // publication (FrameCoordinator's publication seat), so a key can match
    // only the publication it was taken from: state left over from an earlier
    // frame never joins, it is forgotten without recording (its buffer has
    // already been ended by its owner) or, when the same buffer is named with
    // a different target, closed before the new instance opens.
    //
    // Every other recording entrance closes the held instance before it
    // records: a side draw, a side clear, a framebuffer blit, a compute
    // dispatch and a guest memory barrier all call closeOpenMainRendering
    // first, so no recording of another kind ever lands inside the held
    // instance, and no other-kind
    // entrance ever finds one open. The side bracket itself stays paired
    // (begin/end around its own recording) exactly as before; what changed is
    // that finishing a side recording no longer resumes the main instance -
    // the next main entrance reopens it through the same resume construction.
    //
    // The one boundary this shape cannot close from inside the sink is the
    // frame's own end: if a frame's last converter entrance is a main one, the
    // instance is still open when the owner ends the buffer. No frame-end
    // signal reaches the sink - the bridge publishes and withdraws without
    // listeners, and the context's only sink hook is the device-idle teardown
    // - so the guarantee is the keying above (nothing stale is ever joined or
    // recorded into) plus the close-first rule at every other entrance. The
    // exposure itself is older than the coalescing: the side bracket's resume
    // and the blit's resume have always left the instance open in exactly the
    // frames whose last converter entrance was a side draw, a side clear or a
    // blit, with no closer running there either. The fix record
    // (BUNDLE-K-RECORDING-SHAPE-FIX-2026-12-01) carries this in full, and the
    // acceptance ridealong is where the shape is exercised on a real device.
    // Render thread only, like every recording seat in this class.

    /** The buffer the held main instance was recorded into, or null when none is held. */
    private VkCommandBuffer openMainCmd;

    /** The published targets the held main instance was opened for. */
    private ActiveRenderTargets openMainTarget;

    /**
     * Joins the main instance already held open on {@code cmd} for the published {@code main}
     * targets, or opens it - the resume construction - when none is held for this recording.
     * Callers reach here only with a non-null main (the target resolution above refuses or
     * returns otherwise). The instance stays open when this returns; see the bracket note
     * above for what closes it.
     */
    private void ensureMainRendering(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets main) {
        if (main == null) {
            return;
        }
        FrameCoordinator.applyWaitingMainClearAny(cmd);
        if (this.openMainCmd == cmd && this.openMainTarget == main) {
            applyDeferredMainDepthClearIfAny(cmd, stack, main);
            return;
        }
        closeOpenMainRendering(cmd);
        beginMainRendering(cmd, stack, main);
        this.dynamicStateLedger.invalidate();
        this.openMainCmd = cmd;
        this.openMainTarget = main;
        applyDeferredMainDepthClearIfAny(cmd, stack, main);
    }

    /** Most vertices the arm census projects per draw; a bounds sample, not a replay. */
    private static final int ARM_NDC_MAX_VERTICES = 8192;

    /**
     * The C-03 arm census's NDC read: the draw's vertex bounds under the GLSM
     * fixed-function matrices (projection x modelView) as they stand at this
     * acceptance seat - the snapshot the streaming re-issue takes, which is seat
     * S2's suspect variable. Returns {minX, minY, maxX, maxY} over the vertices in
     * front of the camera, or null when the bounds cannot be read at this seat:
     * no span, no mapped buffer, no float3/float4 position at location 0, or every
     * vertex at or behind the camera. The census counts a null as unknown rather
     * than letting the seat invent a number.
     */
    private static float[] armNdcBounds(ProgramRec program, BufferRec vertexBuffer,
                                        VertexBindingSpan vertices, DrawCommand draw) {
        if (program == null || vertexBuffer == null || vertices == null
                || vertexBuffer.buffer == null || vertexBuffer.buffer.mappedAddress() == 0L) {
            return null;
        }
        AttribDesc[] layout = vertices.attribs() != null && vertices.attribs().length > 0
                ? vertices.attribs() : program.attribs;
        if (layout == null) {
            return null;
        }
        int positionOffset = -1;
        int offset = 0;
        for (AttribDesc attrib : layout) {
            if (attrib.location() == 0) {
                if (attrib.vkFormat() == VK10.VK_FORMAT_R32G32B32_SFLOAT
                        || attrib.vkFormat() == VK10.VK_FORMAT_R32G32B32A32_SFLOAT) {
                    positionOffset = offset;
                }
                break;
            }
            offset += attribByteSize(attrib.vkFormat());
        }
        if (positionOffset < 0) {
            return null;
        }
        int spanVertices = vertices.vertexCount();
        int first = draw.indexed() ? 0 : Math.max(0, draw.firstVertex());
        int count = draw.indexed() ? spanVertices
                : Math.min(spanVertices - first, Math.max(0, draw.vertexCount()));
        if (count <= 0) {
            return null;
        }
        count = Math.min(count, ARM_NDC_MAX_VERTICES);
        float[] projection = new float[16];
        float[] modelView = new float[16];
        org.soutalab.facet.glcompat.GLSMMatrices.getProjectionMatrix().get(projection);
        org.soutalab.facet.glcompat.GLSMMatrices.getModelViewMatrix().get(modelView);
        float[] mvp = new float[16];
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0.0f;
                for (int k = 0; k < 4; k++) {
                    sum += projection[k * 4 + row] * modelView[column * 4 + k];
                }
                mvp[column * 4 + row] = sum;
            }
        }
        long base = vertexBuffer.buffer.mappedAddress() + vertices.offsetBytes() + positionOffset;
        int stride = vertices.strideBytes();
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        boolean any = false;
        for (int i = 0; i < count; i++) {
            long address = base + (long) (first + i) * stride;
            float x = MemoryUtil.memGetFloat(address);
            float y = MemoryUtil.memGetFloat(address + 4);
            float z = MemoryUtil.memGetFloat(address + 8);
            float cx = mvp[0] * x + mvp[4] * y + mvp[8] * z + mvp[12];
            float cy = mvp[1] * x + mvp[5] * y + mvp[9] * z + mvp[13];
            float cw = mvp[3] * x + mvp[7] * y + mvp[11] * z + mvp[15];
            if (cw <= 0.0f) {
                continue;
            }
            any = true;
            minX = Math.min(minX, cx / cw);
            maxX = Math.max(maxX, cx / cw);
            minY = Math.min(minY, cy / cw);
            maxY = Math.max(maxY, cy / cw);
        }
        return any ? new float[] {minX, minY, maxX, maxY} : null;
    }

    private void applyDeferredMainDepthClearIfAny(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets main) {
        if (main.depthAttachment() == null) {
            return;
        }
        double depth = DirectGlFrameBridge.consumeDeferredMainDepthClear();
        if (Double.isNaN(depth)) {
            return;
        }
        int w = main.width();
        int h = main.height();
        if (w <= 0 || h <= 0) {
            return;
        }
        VkClearAttachment.Buffer attachments = VkClearAttachment.calloc(1, stack);
        attachments.get(0).aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT)
                .clearValue().depthStencil().set((float) depth, 0);
        VkClearRect.Buffer rectangles = VkClearRect.calloc(1, stack);
        VkClearRect rect = rectangles.get(0).baseArrayLayer(0).layerCount(1);
        rect.rect().offset().set(0, 0);
        rect.rect().extent().set(w, h);
        VK10.vkCmdClearAttachments(cmd, attachments, rectangles);
    }

    /**
     * Closes the held main instance in {@code cmd} for a foreign recording
     * boundary - the frame machinery's pass begins, reached through
     * {@link DirectGlFrameBridge#closeConverterRendering}. The held state is
     * keyed by buffer, so a buffer the instance was not opened on is
     * untouched; the close is the same end the other-kind entrances record,
     * and the next main entrance reopens through the resume construction.
     */
    public void closeHeldMainRendering(VkCommandBuffer cmd) {
        flushPendingCompute();
        if (cmd != null) {
            endHeldMainRendering(cmd);
        }
    }

    /**
     * K-7: drops every value the dynamic-state ledger believes is recorded, ahead of a
     * new recording of the frame's unified buffer. The frame owner calls this at its
     * recording-begin seat (through {@link DirectGlFrameBridge}), beside the push-cache
     * invalidation that guards the same hazard: a reset buffer keeps its address, so
     * the ledger's address key alone cannot see the re-recording, and a stale ledger
     * would elide dynamic state the new recording never received. Bracket reopens
     * already invalidate per draw; this seat makes the recording boundary explicit
     * instead of depending on the published targets being a fresh object each frame.
     */
    void invalidateDynamicStateLedger() {
        this.dynamicStateLedger.invalidate();
    }

    /**
     * Leaves {@code cmd} outside any main instance: the frame's coalesced pass, which a Lane 2
     * window or a terrain layer may have left open for its successor, and the one held here.
     * Every entrance of this sink that records a barrier or begins an instance comes through
     * here first. {@link #closeHeldMainRendering} does not: the frame machinery calls it on
     * the way to joining its own coalesced pass.
     */
    private void closeOpenMainRendering(VkCommandBuffer cmd) {
        FrameCoordinator.closeMainCoalescedPassAny(cmd);
        endHeldMainRendering(cmd);
    }

    /**
     * Closes the held main instance if it was recorded into {@code cmd}, and forgets the held
     * state either way. A held instance on a different buffer belongs to a recording its owner
     * has already ended; recording an end into {@code cmd} for it would close an instance this
     * recording never opened, so that state is dropped silently.
     */
    private void endHeldMainRendering(VkCommandBuffer cmd) {
        if (this.openMainCmd == cmd && this.openMainTarget != null) {
            VulkanDynamicRendering.endRendering(cmd);
        }
        this.openMainCmd = null;
        this.openMainTarget = null;
    }

    /**
     * Opens the published main target's rendering instance. No frame code keeps an instance
     * open on the converter's behalf: the stage machinery opens and closes its own instances
     * around its own recording and never re-enters the converter while one is open - the
     * converter's only entrance is the runtime's interception of game GL calls, which arrive
     * in game phases (RenderWorldLast, entity, GUI), never inside a stage's recording. The
     * begin is {@link #resumeMain}'s construction - the memory barrier plus a LOAD begin in
     * the published images' layouts - so the recording continues the main target's contents
     * rather than discarding them. This is the one opener behind {@link #ensureMainRendering};
     * the bracket's shape is pinned by the DirectGlMainTargetBracketContractTest contract test.
     */
    private void beginMainRendering(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets main) {
        resumeMain(cmd, stack, main);
    }

    private void resumeMain(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets main) {
        if (main == null) {
            return;
        }
        // LOAD in the next rendering instance must see the previous instance's STORE.
        long stages = VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                | VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
        VkMemoryBarrier2.Buffer barriers = VkMemoryBarrier2.calloc(1, stack);
        barriers.get(0).sType$Default().srcStageMask(stages).dstStageMask(stages)
                .srcAccessMask(VK13.VK_ACCESS_2_MEMORY_WRITE_BIT)
                .dstAccessMask(VK13.VK_ACCESS_2_MEMORY_READ_BIT | VK13.VK_ACCESS_2_MEMORY_WRITE_BIT);
        VK13.vkCmdPipelineBarrier2(cmd, VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barriers));
        BackendCallCounters.noteBarrier();

        ActiveRenderTargets resumed = new ActiveRenderTargets(
                main.colorAttachments().stream().map(VulkanDirectGlSink::loadView).toList(),
                main.depthAttachment() == null ? null : loadView(main.depthAttachment()),
                main.width(), main.height());
        DirectGlFrameBridge.MainImages images = DirectGlFrameBridge.mainImages();
        VulkanDynamicRendering.beginRendering(cmd, stack, resumed, null, 1.0f, 0,
                images == null ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : images.colorLayout(),
                images == null ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL : images.depthLayout(),
                images != null && images.stencilAttached());
    }

    private static ActiveRenderTargets.RenderTargetView loadView(ActiveRenderTargets.RenderTargetView view) {
        return new ActiveRenderTargets.RenderTargetView(view.imageViewHandle(), view.format(),
                ActiveRenderTargets.LoadOp.LOAD, view.storeOp());
    }

    // The side bracket's dependency shape (bundle K, R-229): a side image's consumers are its
    // own rendering (the attachment stages) and later sampling through the registry (the
    // fragment stage). Transfers reach a side image only through the blit path, whose own
    // transitions keep the whole-pipeline form, so the four transitions of the side bracket
    // name exactly the attachment and sampling stages and accesses. The consumer census
    // behind this is in the bundle's fix record.
    private static final long SIDE_SAMPLING_STAGE = VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
    private static final long SIDE_SAMPLING_ACCESS = VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT;
    private static final long SIDE_COLOR_ATTACHMENT_STAGE =
            VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT;
    private static final long SIDE_COLOR_ATTACHMENT_ACCESS =
            VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT;
    private static final long SIDE_DEPTH_ATTACHMENT_STAGE =
            VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
    private static final long SIDE_DEPTH_ATTACHMENT_ACCESS = VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
            | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;

    private static void beginSideRendering(VkCommandBuffer cmd, MemoryStack stack, FboRec fbo,
                                           ActiveRenderTargets targets) {
        int depthLayout = restingLayout(cmd, fbo.depth);
        // Every colour point the framebuffer carries transitions, not only point 0: a
        // point the current routing does not name keeps its contents, and leaving it in
        // the attachment layout would be as wrong as leaving a routed one in the
        // sampling layout for its next reader.
        for (FramebufferImage color : fbo.colorImages) {
            if (color != null && color.externalTexture() != null) {
                color.externalTexture().ensureHandBackLayout(cmd, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            } else {
                transition(cmd, stack, color, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                        SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS,
                        SIDE_COLOR_ATTACHMENT_STAGE, SIDE_COLOR_ATTACHMENT_ACCESS);
            }
        }
        transition(cmd, stack, fbo.depth, depthLayout, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS,
                SIDE_DEPTH_ATTACHMENT_STAGE, SIDE_DEPTH_ATTACHMENT_ACCESS);
        if (fbo.depth != null && depthLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
            ActiveRenderTargets.RenderTargetView depth = targets.depthAttachment();
            targets = new ActiveRenderTargets(targets.colorAttachments(),
                    new ActiveRenderTargets.RenderTargetView(depth.imageViewHandle(), depth.format(),
                            ActiveRenderTargets.LoadOp.DONT_CARE, depth.storeOp()), targets.width(), targets.height());
        }
        VulkanDynamicRendering.beginRendering(cmd, stack, targets, null, 1.0f, 0,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                hasStencil(fbo.depth));
    }

    private void finishSideRendering(VkCommandBuffer cmd, MemoryStack stack, FboRec fbo) {
        VulkanDynamicRendering.endRendering(cmd);
        for (FramebufferImage color : fbo.colorImages) {
            if (color != null && color.externalTexture() != null) {
                color.externalTexture().ensureSampledLayout(cmd);
            } else {
                transition(cmd, stack, color, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        SIDE_COLOR_ATTACHMENT_STAGE, SIDE_COLOR_ATTACHMENT_ACCESS,
                        SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS);
            }
        }
        transition(cmd, stack, fbo.depth, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                SIDE_DEPTH_ATTACHMENT_STAGE, SIDE_DEPTH_ATTACHMENT_ACCESS,
                SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS);
        // The main instance is not resumed here: under the coalesced bracket the next main
        // entrance reopens it through ensureMainRendering, which runs the same resume
        // construction this method used to run eagerly.
    }

    /**
     * The whole-pipeline form of {@link #transition(VkCommandBuffer, MemoryStack, FramebufferImage,
     * int, int, long, long, long, long)}: include attachment LOAD/STORE, shader sampling, and
     * transfer commands in the dependency. The blit path keeps this form - its transfers name
     * layouts on both sides of the copy, and narrowing it is a separate seat's question.
     */
    private static void transition(VkCommandBuffer cmd, MemoryStack stack, FramebufferImage image,
                                   int oldLayout, int newLayout) {
        long memoryAccess = VK13.VK_ACCESS_2_MEMORY_READ_BIT | VK13.VK_ACCESS_2_MEMORY_WRITE_BIT;
        transition(cmd, stack, image, oldLayout, newLayout,
                VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, memoryAccess,
                VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, memoryAccess);
    }

    /**
     * One side image's layout transition with the dependency named by the caller. An {@code
     * UNDEFINED} old layout has no prior access to order, so the source side of the dependency
     * is empty whatever the caller passes - the same special case the whole-pipeline form has
     * always carried.
     */
    private static void transition(VkCommandBuffer cmd, MemoryStack stack, FramebufferImage image,
                                   int oldLayout, int newLayout,
                                   long srcStageMask, long srcAccessMask,
                                   long dstStageMask, long dstAccessMask) {
        if (image == null) {
            return;
        }
        try (MemoryStack barrierStack = stack.push()) {
            VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(1, barrierStack);
            barriers.get(0).sType$Default()
                    .srcStageMask(oldLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : srcStageMask)
                    .srcAccessMask(oldLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : srcAccessMask)
                    .dstStageMask(dstStageMask).dstAccessMask(dstAccessMask)
                    .oldLayout(oldLayout).newLayout(newLayout)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image.handle())
                    .subresourceRange().set(image.aspects(), 0, 1, 0, 1);
            VK13.vkCmdPipelineBarrier2(cmd,
                    VkDependencyInfo.calloc(barrierStack).sType$Default().pImageMemoryBarriers(barriers));
        }
        VulkanGlTexture.noteExternalForeignLayout(cmd, image.handle(), newLayout);
        BackendCallCounters.noteBarrier();
    }

    /** The P21 flip push range every sink pipeline layout declares: facet_fragCoordY, 8 bytes of fragment stage at offset 0. */
    private static VkPushConstantRange.Buffer flipPushRange(MemoryStack stack) {
        VkPushConstantRange.Buffer range = VkPushConstantRange.calloc(1, stack);
        range.get(0).stageFlags(VK10.VK_SHADER_STAGE_FRAGMENT_BIT).offset(0).size(8);
        return range;
    }

    private void applyDynamicState(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets targets,
                                          ExtendedFixedState state, long pipelineLayout, boolean mainTarget) {
        // P21: a main-target draw over the borrowed present image takes the flipped form -
        // the guest's GL-order viewport and scissor convert to the image's display order.
        // An offscreen draw (renderTargetId != 0) keeps the positive form and (+1, 0) even
        // during a borrowed frame: its FBO image is owned and stays in GL order.
        boolean flip = mainTarget && FrameCoordinator.mainTargetBorrowedAny();
        int frameHeight = targets.height();
        int vpWidth = state.viewportWidth() > 0 ? state.viewportWidth() : targets.width();
        int vpHeight = state.viewportHeight() > 0 ? state.viewportHeight() : targets.height();
        // V-1: the six recordings below are dynamic state the pipeline declares, and the
        // steady-state draw repeats the same values draw after draw. The ledger remembers
        // what this command buffer was last told, so an unchanged group is not recorded
        // again; the ledger is invalidated at every command-buffer boundary and every
        // rendering-bracket reopen (see DynamicStateLedger), so a skipped recording is
        // always one whose value is still in effect for this recording.
        DynamicStateLedger ledger = this.dynamicStateLedger;
        ledger.bindCommandBuffer(cmd.address());
        float vpY = flip ? PresentFlip.flipViewportY(frameHeight, state.viewportY()) : state.viewportY();
        float vpH = flip ? -vpHeight : vpHeight;
        if (ledger.markViewport(state.viewportX(), vpY, vpWidth, vpH,
                state.depthRangeNear(), state.depthRangeFar())) {
            VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
            viewport.get(0)
                    .x(state.viewportX())
                    .y(vpY)
                    .width(vpWidth)
                    .height(vpH)
                    // The guest's glDepthRange, carried in the extended state: this seat
                    // used to hardcode the full range, so a narrowed range never reached
                    // the viewport (state census A-1).
                    .minDepth(state.depthRangeNear()).maxDepth(state.depthRangeFar());
            VK10.vkCmdSetViewport(cmd, 0, viewport);
        }
        VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
        writeDrawScissor(scissor.get(0), state, targets.width(), targets.height(), flip);
        if (ledger.markScissor(scissor.get(0).offset().x(), scissor.get(0).offset().y(),
                scissor.get(0).extent().width(), scissor.get(0).extent().height())) {
            VK10.vkCmdSetScissor(cmd, 0, scissor);
        }
        // The tracked blend constants ride the dynamic state (VK_DYNAMIC_STATE_BLEND_CONSTANTS
        // is in the pipeline's dynamic list): without this call a guest's glBlendColor
        // was recorded in the extended state and never reached a draw (state census A-2).
        if (ledger.markBlendConstants(state.blendConstantR(), state.blendConstantG(),
                state.blendConstantB(), state.blendConstantA())) {
            VK10.vkCmdSetBlendConstants(cmd, stack.floats(
                    state.blendConstantR(), state.blendConstantG(),
                    state.blendConstantB(), state.blendConstantA()));
        }
        // The tracked line width rides the dynamic state too (VK_DYNAMIC_STATE_LINE_WIDTH
        // is in the pipeline's dynamic list): the snapshot carries GL's unclamped width,
        // and the clamp into the device's effective range happens only here, at the issue
        // seat, so the stored width glGetFloatv answers is never rewritten by the range
        // (and a device without wideLines always receives exactly 1.0, VUID-00788).
        float lineWidth = GlDeviceLimits.clampLineWidth(state.lineWidth());
        if (ledger.markLineWidth(lineWidth)) {
            VK10.vkCmdSetLineWidth(cmd, lineWidth);
        }
        // The pipelines declare VK_DYNAMIC_STATE_FRONT_FACE, so the face is issued at every
        // draw: the state's baked base, inverted on the borrowed target (whose negative
        // viewport mirrors the winding). The facet_fragCoordY push is likewise always
        // written, so a fragment that took the translator's flip injection never reads an
        // unwritten push constant.
        int frontFace = PresentFlip.frontFace(frontFaceOf(state.frontFaceCcw()), flip);
        if (ledger.markFrontFace(frontFace)) {
            VK13.vkCmdSetFrontFace(cmd, frontFace);
        }
        float fragScale = PresentFlip.fragCoordScale(flip);
        float fragBias = PresentFlip.fragCoordBias(flip, frameHeight);
        if (ledger.markFragCoordPush(pipelineLayout, fragScale, fragBias)) {
            VK10.vkCmdPushConstants(cmd, pipelineLayout, VK10.VK_SHADER_STAGE_FRAGMENT_BIT, 0,
                    stack.floats(fragScale, fragBias));
        }

    }

    /**
     * V-1: the ledger of dynamic-state values last recorded into the command buffer
     * currently being recorded by {@link #applyDynamicState}. Each {@code mark*} call
     * answers whether its group must be recorded now (first use, or a value different
     * from the one last recorded) and remembers the value when it answers true.
     * Floats compare by {@link Float#floatToIntBits}, so a NaN or a signed zero can
     * never alias a different bit pattern the guest actually set.
     *
     * <p>Invalidation is deliberately conservative - wider than the Vulkan letter
     * requires, never narrower: a new command buffer address invalidates everything
     * (a reset recording starts with undefined dynamic state), the sink invalidates
     * explicitly at every rendering-bracket reopen (main resume and side begin), and
     * the frame owner invalidates explicitly at its recording-begin seat through
     * {@link #invalidateDynamicStateLedger()} (K-7), so a same-address re-recording
     * starts empty even before its first bracket reopen. The
     * fragCoord push is keyed by pipeline layout as well as value, because a push only
     * lands in the layout it was issued against. Anything the ledger has not seen in
     * this recording is recorded unconditionally.
     */
    static final class DynamicStateLedger {
        private long commandBuffer;
        private boolean viewportSet;
        private float viewportX, viewportY, viewportWidth, viewportHeight, viewportMinDepth, viewportMaxDepth;
        private boolean scissorSet;
        private int scissorX, scissorY, scissorWidth, scissorHeight;
        private boolean blendSet;
        private float blendR, blendG, blendB, blendA;
        private boolean lineWidthSet;
        private float lineWidth;
        private boolean frontFaceSet;
        private int frontFace;
        private boolean fragPushSet;
        private long fragPushLayout;
        private float fragPushScale, fragPushBias;

        void bindCommandBuffer(long address) {
            if (address != this.commandBuffer) {
                this.commandBuffer = address;
                invalidate();
            }
        }

        void invalidate() {
            this.viewportSet = false;
            this.scissorSet = false;
            this.blendSet = false;
            this.lineWidthSet = false;
            this.frontFaceSet = false;
            this.fragPushSet = false;
        }

        boolean markViewport(float x, float y, float width, float height, float minDepth, float maxDepth) {
            if (this.viewportSet && same(x, this.viewportX) && same(y, this.viewportY)
                    && same(width, this.viewportWidth) && same(height, this.viewportHeight)
                    && same(minDepth, this.viewportMinDepth) && same(maxDepth, this.viewportMaxDepth)) {
                return false;
            }
            this.viewportSet = true;
            this.viewportX = x; this.viewportY = y; this.viewportWidth = width;
            this.viewportHeight = height; this.viewportMinDepth = minDepth; this.viewportMaxDepth = maxDepth;
            return true;
        }

        boolean markScissor(int x, int y, int width, int height) {
            if (this.scissorSet && x == this.scissorX && y == this.scissorY
                    && width == this.scissorWidth && height == this.scissorHeight) {
                return false;
            }
            this.scissorSet = true;
            this.scissorX = x; this.scissorY = y; this.scissorWidth = width; this.scissorHeight = height;
            return true;
        }

        boolean markBlendConstants(float r, float g, float b, float a) {
            if (this.blendSet && same(r, this.blendR) && same(g, this.blendG)
                    && same(b, this.blendB) && same(a, this.blendA)) {
                return false;
            }
            this.blendSet = true;
            this.blendR = r; this.blendG = g; this.blendB = b; this.blendA = a;
            return true;
        }

        boolean markLineWidth(float width) {
            if (this.lineWidthSet && same(width, this.lineWidth)) {
                return false;
            }
            this.lineWidthSet = true;
            this.lineWidth = width;
            return true;
        }

        boolean markFrontFace(int face) {
            if (this.frontFaceSet && face == this.frontFace) {
                return false;
            }
            this.frontFaceSet = true;
            this.frontFace = face;
            return true;
        }

        boolean markFragCoordPush(long layout, float scale, float bias) {
            if (this.fragPushSet && layout == this.fragPushLayout
                    && same(scale, this.fragPushScale) && same(bias, this.fragPushBias)) {
                return false;
            }
            this.fragPushSet = true;
            this.fragPushLayout = layout; this.fragPushScale = scale; this.fragPushBias = bias;
            return true;
        }

        private static boolean same(float a, float b) {
            return Float.floatToIntBits(a) == Float.floatToIntBits(b);
        }
    }

    static void writeDrawScissor(VkRect2D rect, ExtendedFixedState state, int width, int height) {
        writeDrawScissor(rect, state, width, height, false);
    }

    static void writeDrawScissor(VkRect2D rect, ExtendedFixedState state, int width, int height,
                                 boolean flip) {
        if (!state.scissorTestEnabled() || state.scissorWidth() < 0 || state.scissorHeight() < 0) {
            rect.offset().set(0, 0);
            rect.extent().set(width, height);
            return;
        }

        int x = Math.clamp(state.scissorX(), 0, width);
        int y = Math.clamp(state.scissorY(), 0, height);
        int right = Math.clamp((long) state.scissorX() + state.scissorWidth(), x, width);
        int bottom = Math.clamp((long) state.scissorY() + state.scissorHeight(), y, height);
        // The clamped box is GL order; on the borrowed target its rows convert to display order.
        rect.offset().set(x, flip ? PresentFlip.flipY(height, y, bottom - y) : y);
        rect.extent().set(right - x, bottom - y);
    }

    // -- pipeline cache --------------------------------------------------------

    static final class PipelineKey {
        private DirectGlDrawState state;
        private long extendedHash;
        private long vertexLayoutHash;
        private int[] colorFormats;
        private int colorFormatCount;
        private int depthFormat;
        private boolean stencilAttached;
        private long pipelineLayout;
        private int hash;

        PipelineKey(int initialCapacity) {
            this.colorFormats = new int[initialCapacity];
        }

        private PipelineKey(DirectGlDrawState state, long extendedHash, long vertexLayoutHash,
                            int[] colorFormats, int depthFormat, boolean stencilAttached,
                            long pipelineLayout, int hash) {
            this.state = state;
            this.extendedHash = extendedHash;
            this.vertexLayoutHash = vertexLayoutHash;
            this.colorFormats = colorFormats;
            this.colorFormatCount = colorFormats.length;
            this.depthFormat = depthFormat;
            this.stencilAttached = stencilAttached;
            this.pipelineLayout = pipelineLayout;
            this.hash = hash;
        }

        DirectGlDrawState state() {
            return this.state;
        }

        int[] colorFormats() {
            return this.colorFormats;
        }

        void set(DirectGlDrawState state, long extendedHash, long vertexLayoutHash,
                 List<ActiveRenderTargets.RenderTargetView> attachments, int depthFormat,
                 boolean stencilAttached, long pipelineLayout) {
            int n = attachments.size();
            if (this.colorFormats.length < n) {
                this.colorFormats = new int[n];
            }
            int fmtHash = 1;
            for (int i = 0; i < n; i++) {
                int fmt = attachments.get(i).format();
                this.colorFormats[i] = fmt;
                fmtHash = 31 * fmtHash + fmt;
            }
            this.state = state;
            this.extendedHash = extendedHash;
            this.vertexLayoutHash = vertexLayoutHash;
            this.colorFormatCount = n;
            this.depthFormat = depthFormat;
            this.stencilAttached = stencilAttached;
            this.pipelineLayout = pipelineLayout;
            int h = state.hashCode();
            h = 31 * h + Long.hashCode(extendedHash);
            h = 31 * h + Long.hashCode(vertexLayoutHash);
            h = 31 * h + fmtHash;
            h = 31 * h + depthFormat;
            h = 31 * h + Boolean.hashCode(stencilAttached);
            h = 31 * h + Long.hashCode(pipelineLayout);
            this.hash = h;
        }

        PipelineKey copy() {
            int[] formats = new int[this.colorFormatCount];
            System.arraycopy(this.colorFormats, 0, formats, 0, this.colorFormatCount);
            return new PipelineKey(this.state, this.extendedHash, this.vertexLayoutHash,
                    formats, this.depthFormat, this.stencilAttached, this.pipelineLayout, this.hash);
        }

        void clearStateRef() {
            this.state = null;
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof PipelineKey other)
                    || this.hash != other.hash
                    || this.extendedHash != other.extendedHash
                    || this.vertexLayoutHash != other.vertexLayoutHash
                    || this.depthFormat != other.depthFormat
                    || this.stencilAttached != other.stencilAttached
                    || this.pipelineLayout != other.pipelineLayout
                    || this.colorFormatCount != other.colorFormatCount) {
                return false;
            }
            for (int i = 0; i < this.colorFormatCount; i++) {
                if (this.colorFormats[i] != other.colorFormats[i]) {
                    return false;
                }
            }
            return java.util.Objects.equals(this.state, other.state);
        }
    }

    private long pipelineFor(DirectGlDrawState state, ExtendedFixedState ext,
                             ProgramRec program, ActiveRenderTargets targets,
                             VertexBindingSpan vertices) {
        // R-287 F2' instrument: record the effective compareOp this draw resolves
        // under GL_ZERO_TO_ONE, so a leg can read whether a guest Mixin's depthFunc
        // inversion (FP2's Reversed-Z) actually reached the tracker.
        R287DepthCensus.noteEffectiveCompareOp(state.renderState().depthTestEnabled(), ext.depthFunc());
        // R-287 residual instruments (bundle 3 candidates B/C): the effective
        // depth-write and cull/front-face this draw resolves under ZERO_TO_ONE.
        if (org.soutalab.facet.vulkan.ClipControlState.current().depthMode()
                == org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE
                && state.renderState().depthTestEnabled()) {
            R287DepthCensus.noteDepthWriteDraw(state.renderState().depthWriteEnabled());
            R287DepthCensus.noteCullDraw(cullOf(state.renderState().cullMode()),
                    PresentFlip.frontFace(frontFaceOf(ext.frontFaceCcw()),
                            FrameCoordinator.mainTargetBorrowedAny()),
                    FrameCoordinator.mainTargetBorrowedAny());
        }
        // The pipeline's colour tuple is the targets' whole format list, in location
        // order (VK_FORMAT_UNDEFINED where a routed location has no attachment): two
        // draws whose outputs land on different points are different pipelines, and a
        // single-attachment draw keeps the one-element tuple it has always keyed on.
        int depthFormat = targets.depthAttachment() == null
                ? VK10.VK_FORMAT_UNDEFINED : targets.depthAttachment().format();
        // The pipeline's vertex input follows the layout the span carries - the layout the
        // producer actually arranged - so that layout, not the program's declared one, is
        // what the cache key must separate on. Spans without a layout fall back to the
        // program's registered (declared) hash.
        long layoutHash = vertices != null && vertices.attribs() != null && vertices.attribs().length > 0
                ? layoutHashOf(vertices.attribs()) ^ vertices.strideBytes()
                : program.vertexLayoutHash ^ (vertices == null ? 0L : vertices.strideBytes());
        FboRec fbo = this.framebuffers.get((long) state.renderTargetId());
        DirectGlFrameBridge.MainImages main = DirectGlFrameBridge.mainImages();
        boolean stencil = fbo == null ? main != null && main.stencilAttached() : hasStencil(fbo.depth);
        long pipelineLayout = programLayoutFor(program);
        this.pipelineLookup.set(state, ext.hash(), layoutHash, targets.colorAttachments(), depthFormat,
                stencil, pipelineLayout);
        Long cached = this.pipelineCache.get(this.pipelineLookup);
        if (cached != null) {
            this.pipelineLookup.clearStateRef();
            return cached;
        }
        PipelineKey stored = this.pipelineLookup.copy();
        this.pipelineLookup.clearStateRef();
        long created = createPipeline(state, ext, program, targets, vertices, stored.colorFormats(), depthFormat,
                stencil, pipelineLayout);
        if (created != VK_NULL_HANDLE) {
            this.pipelineCache.put(stored, created);
        }
        return created;
    }

    private long createPipeline(DirectGlDrawState state, ExtendedFixedState ext,
                                ProgramRec program, ActiveRenderTargets targets,
                                VertexBindingSpan vertices, int[] colorFormats, int depthFormat,
                                boolean stencilAttached, long pipelineLayout) {
        RenderStateKey key = state.renderState();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // A program with a geometry stage carries it as the middle stage of
            // the same pipeline - Vulkan's own shape for the stage, matching the
            // interface the translator linked the three modules against. The
            // input assembly topology is the draw's own: the geometry stage's
            // declared input primitive must match the primitive the draw feeds,
            // the same correspondence GL itself enforces between a geometry
            // shader's input layout and the draw mode.
            boolean hasGeometry = program.geometryModule != VK_NULL_HANDLE;
            VkPipelineShaderStageCreateInfo.Buffer stages =
                    VkPipelineShaderStageCreateInfo.calloc(hasGeometry ? 3 : 2, stack);
            stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT)
                    .module(program.vertexModule).pName(stack.UTF8("main"));
            if (hasGeometry) {
                stages.get(1).sType$Default().stage(VK10.VK_SHADER_STAGE_GEOMETRY_BIT)
                        .module(program.geometryModule).pName(stack.UTF8("main"));
            }
            stages.get(hasGeometry ? 2 : 1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT)
                    .module(program.fragmentModule).pName(stack.UTF8("main"));

            VkVertexInputBindingDescription.Buffer bindings = null;
            VkVertexInputAttributeDescription.Buffer attributes = null;
            // The vertex input describes the data's layout: the span's own attribute list
            // when the producer supplied one (the assembler's real GL formats, packed in
            // ascending location order, so cumulative real byte sizes are the offsets),
            // and the program's registered declared list only for spans that carry none.
            AttribDesc[] layout = vertices != null && vertices.attribs() != null
                    && vertices.attribs().length > 0 ? vertices.attribs() : program.attribs;
            if (vertices != null && layout.length > 0) {
                bindings = VkVertexInputBindingDescription.calloc(1, stack);
                bindings.get(0).binding(0).stride(vertices.strideBytes())
                        .inputRate(VK10.VK_VERTEX_INPUT_RATE_VERTEX);
                attributes = VkVertexInputAttributeDescription.calloc(layout.length, stack);
                int offset = 0;
                for (int i = 0; i < layout.length; i++) {
                    AttribDesc attrib = layout[i];
                    attributes.get(i).location(attrib.location()).binding(0)
                            .format(attrib.vkFormat()).offset(offset);
                    offset += attribByteSize(attrib.vkFormat());
                }
            }
            VkPipelineVertexInputStateCreateInfo vertexInput = VkPipelineVertexInputStateCreateInfo
                    .calloc(stack).sType$Default()
                    .pVertexBindingDescriptions(bindings).pVertexAttributeDescriptions(attributes);
            VkPipelineInputAssemblyStateCreateInfo inputAssembly = VkPipelineInputAssemblyStateCreateInfo
                    .calloc(stack).sType$Default().topology(topologyOf(state.topology()));
            VkPipelineViewportStateCreateInfo viewportState = VkPipelineViewportStateCreateInfo
                    .calloc(stack).sType$Default().viewportCount(1).scissorCount(1);
            VkPipelineRasterizationStateCreateInfo raster = VkPipelineRasterizationStateCreateInfo
                    .calloc(stack).sType$Default()
                    .polygonMode(polygonOf(key.polygonMode()))
                    .cullMode(cullOf(key.cullMode()))
                    .frontFace(frontFaceOf(ext.frontFaceCcw()))
                    .depthBiasEnable(useFillDepthBias(ext, key, state.topology()))
                    .depthBiasConstantFactor(ext.polygonOffsetUnits())
                    .depthBiasSlopeFactor(ext.polygonOffsetFactor());
            VkPipelineMultisampleStateCreateInfo multisample = VkPipelineMultisampleStateCreateInfo
                    .calloc(stack).sType$Default().rasterizationSamples(VK10.VK_SAMPLE_COUNT_1_BIT);
            VkStencilOpState stencilFront = VkStencilOpState
                    .calloc(stack)
                    .failOp(ext.stencilFail()).passOp(ext.stencilPass())
                    .depthFailOp(ext.stencilDepthFail()).compareOp(ext.stencilFunc())
                    .compareMask(ext.stencilFuncMask()).writeMask(ext.stencilWriteMask())
                    .reference(ext.stencilRef());
            VkStencilOpState stencilBack = VkStencilOpState
                    .calloc(stack)
                    .failOp(ext.backStencilFail()).passOp(ext.backStencilPass())
                    .depthFailOp(ext.backStencilDepthFail()).compareOp(ext.backStencilFunc())
                    .compareMask(ext.backStencilFuncMask()).writeMask(ext.backStencilWriteMask())
                    .reference(ext.backStencilRef());
            VkPipelineDepthStencilStateCreateInfo depthStencil = VkPipelineDepthStencilStateCreateInfo
                    .calloc(stack).sType$Default()
                    .depthTestEnable(key.depthTestEnabled())
                    .depthWriteEnable(key.depthWriteEnabled())
                    .depthCompareOp(ext.depthFunc())
                    .stencilTestEnable(stencilAttached && key.stencilTestEnabled())
                    .front(stencilFront)
                    .back(stencilBack);
            VkPipelineColorBlendAttachmentState.Buffer attachment = null;
            VkPipelineColorBlendStateCreateInfo blending = VkPipelineColorBlendStateCreateInfo
                    .calloc(stack).sType$Default()
                    // logicOpEnable is only valid where the device was created with the
                    // logicOp feature; setting it unconditionally was
                    // VUID-VkPipelineColorBlendStateCreateInfo-logicOpEnable-00607 on
                    // any device that does not report the feature (state census B-4).
                    .logicOpEnable(key.logicOpEnabled() && this.context.logicOpEnabled())
                    .logicOp(ext.logicOp());
            if (colorFormats.length > 0) {
                // One blend state per colour location. While no indexed blend state
                // deviates, each entry is a copy of the draw's single fixed state and
                // identical entries keep the pipeline legal whether or not the device
                // exposes independent blending. When the guest did write per-buffer
                // state (glEnablei(GL_BLEND, i) / glBlendFuncSeparatei /
                // glBlendEquationSeparatei, carried in ext.perAttachmentBlend()), each
                // location takes its own entry - but only where the device was created
                // with independentBlend: differing entries without the feature are
                // illegal, so such a device keeps the uniform form (buffer 0's state
                // everywhere) rather than failing pipeline creation. A location with no
                // attachment (VK_FORMAT_UNDEFINED in the tuple) still takes its entry -
                // the blend array runs parallel to the rendering tuple - and never blends.
                boolean independent = !ext.perAttachmentBlend().isEmpty()
                        && this.context.independentBlendEnabled();
                attachment = VkPipelineColorBlendAttachmentState.calloc(colorFormats.length, stack);
                for (int i = 0; i < colorFormats.length; i++) {
                    ExtendedFixedState.AttachmentBlend perBuffer = independent
                            && i < ext.perAttachmentBlend().size()
                            ? ext.perAttachmentBlend().get(i) : null;
                    // colorWriteMask may differ per attachment without the
                    // independentBlend feature (only the blend enable/factors/ops
                    // must agree), so a recorded glColorMaski (q-1224) applies even
                    // where the blend fields above fall back to the uniform form.
                    ExtendedFixedState.AttachmentBlend maskSource =
                            i < ext.perAttachmentBlend().size()
                                    ? ext.perAttachmentBlend().get(i) : null;
                    attachment.get(i)
                            .blendEnable(perBuffer != null
                                    ? perBuffer.blendEnable() : key.blendEnabled())
                            .srcColorBlendFactor(perBuffer != null ? perBuffer.srcRgb() : ext.srcRgb())
                            .dstColorBlendFactor(perBuffer != null ? perBuffer.dstRgb() : ext.dstRgb())
                            .colorBlendOp(perBuffer != null
                                    ? perBuffer.equationRgb() : ext.blendEquationRgb())
                            .srcAlphaBlendFactor(perBuffer != null ? perBuffer.srcAlpha() : ext.srcAlpha())
                            .dstAlphaBlendFactor(perBuffer != null ? perBuffer.dstAlpha() : ext.dstAlpha())
                            .alphaBlendOp(perBuffer != null
                                    ? perBuffer.equationAlpha() : ext.blendEquationAlpha())
                            .colorWriteMask(maskSource != null
                                    ? maskSource.colorWriteMask() : key.colorWriteMask());
                }
                blending.pAttachments(attachment);
            }
            VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                    .sType$Default().pDynamicStates(stack.ints(VK10.VK_DYNAMIC_STATE_VIEWPORT,
                            VK10.VK_DYNAMIC_STATE_SCISSOR, VK10.VK_DYNAMIC_STATE_BLEND_CONSTANTS,
                            VK10.VK_DYNAMIC_STATE_LINE_WIDTH,
                            VK13.VK_DYNAMIC_STATE_FRONT_FACE));
            VkPipelineRenderingCreateInfo rendering = VkPipelineRenderingCreateInfo.calloc(stack)
                    .sType$Default()
                    .colorAttachmentCount(colorFormats.length)
                    .depthAttachmentFormat(depthFormat)
                    .stencilAttachmentFormat(stencilAttached ? depthFormat : VK10.VK_FORMAT_UNDEFINED);
            if (colorFormats.length > 0) {
                rendering.pColorAttachmentFormats(stack.ints(colorFormats));
            }
            VkGraphicsPipelineCreateInfo.Buffer createInfo = VkGraphicsPipelineCreateInfo.calloc(1, stack);
            createInfo.get(0).sType$Default()
                    .pNext(rendering.address())
                    .pStages(stages)
                    .pVertexInputState(vertexInput)
                    .pInputAssemblyState(inputAssembly)
                    .pViewportState(viewportState)
                    .pRasterizationState(raster)
                    .pMultisampleState(multisample)
                    .pDepthStencilState(depthStencil)
                    .pColorBlendState(blending)
                    .pDynamicState(dynamic)
                    .layout(pipelineLayout);
            // VulkanContext's wrapper supplies the persistent VkPipelineCache (and the
            // FACET_PIPELINE_CREATE identity line) - the converter's pipelines ride it.
            LongBuffer pipelines = stack.longs(0);
            int result = VulkanContext.createGraphicsPipelines(this.device, createInfo, pipelines, "directgl");
            if (result != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            return pipelines.get(0);
        }
    }

    static boolean useFillDepthBias(ExtendedFixedState state, RenderStateKey key, PrimitiveTopology topology) {
        return state.polygonOffsetFillEnabled() && key.polygonMode() == RenderStateKey.POLYGON_FILL
                && switch (topology) {
                    case TRIANGLES, TRIANGLE_STRIP, TRIANGLE_FAN,
                            TRIANGLES_ADJACENCY, TRIANGLE_STRIP_ADJACENCY -> true;
                    default -> false;
                };
    }

    private static int topologyOf(PrimitiveTopology topology) {
        return switch (topology) {
            case POINTS -> VK10.VK_PRIMITIVE_TOPOLOGY_POINT_LIST;
            case LINES -> VK10.VK_PRIMITIVE_TOPOLOGY_LINE_LIST;
            case LINE_STRIP -> VK10.VK_PRIMITIVE_TOPOLOGY_LINE_STRIP;
            case TRIANGLES -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            case TRIANGLE_STRIP -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP;
            case TRIANGLE_FAN -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_FAN;
            case LINES_ADJACENCY -> VK10.VK_PRIMITIVE_TOPOLOGY_LINE_LIST_WITH_ADJACENCY;
            case LINE_STRIP_ADJACENCY -> VK10.VK_PRIMITIVE_TOPOLOGY_LINE_STRIP_WITH_ADJACENCY;
            case TRIANGLES_ADJACENCY -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST_WITH_ADJACENCY;
            case TRIANGLE_STRIP_ADJACENCY -> VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_STRIP_WITH_ADJACENCY;
        };
    }

    private int polygonOf(int mode) {
        // LINE and POINT modes require the fillModeNonSolid feature; where the device
        // was not created with it, the mode degrades to FILL rather than naming a mode
        // the device cannot execute (state census B-5).
        if (!this.context.fillModeNonSolidEnabled()) {
            return VK10.VK_POLYGON_MODE_FILL;
        }
        return switch (mode) {
            case RenderStateKey.POLYGON_LINE -> VK10.VK_POLYGON_MODE_LINE;
            case RenderStateKey.POLYGON_POINT -> VK10.VK_POLYGON_MODE_POINT;
            default -> VK10.VK_POLYGON_MODE_FILL;
        };
    }

    private static int cullOf(int mode) {
        return switch (mode) {
            case RenderStateKey.CULL_BACK -> VK10.VK_CULL_MODE_BACK_BIT;
            case RenderStateKey.CULL_FRONT -> VK10.VK_CULL_MODE_FRONT_BIT;
            case RenderStateKey.CULL_FRONT_AND_BACK -> VK10.VK_CULL_MODE_FRONT_AND_BACK;
            default -> VK10.VK_CULL_MODE_NONE;
        };
    }

    /**
     * The push-constant ranges every direct layout declares: the P21 flip pair (fragment,
     * offset 0, 8 bytes) and the 4-byte vertex point size (the R-239 A-6 supply), seated
     * directly behind it at offset 8. The two ranges must not overlap: a push's stageFlags
     * have to cover every stage of every range its bytes touch
     * (VUID-vkCmdPushConstants-offset-01796), so two ranges sharing offset 0 would make
     * each stage's own push violate the other stage's range - the layout itself may hold
     * overlapping ranges legally, but no single-stage push against it can. Adjacent ranges
     * keep both pushes stage-pure. Both layout seats declare them identically, so a
     * program's draws may push against either layout, and a program whose shader never
     * declares a block is unaffected - pushed values a stage does not declare are simply
     * never read.
     */
    private static VkPushConstantRange.Buffer pointSizePushRange(MemoryStack stack) {
        VkPushConstantRange.Buffer ranges = VkPushConstantRange.calloc(2, stack);
        ranges.get(0).stageFlags(VK10.VK_SHADER_STAGE_FRAGMENT_BIT).offset(0).size(8);
        ranges.get(1).stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT).offset(8).size(4);
        return ranges;
    }

    /**
     * The point size a draw pushes: the tracked value clamped to the device's effective range.
     * The tracker keeps the raw GL value (the GL_POINT_SIZE query must answer it unclamped), so
     * the sanitation lives here, at the one seat that consumes the value for rasterization: a
     * non-positive, NaN or infinite tracked value falls back to 1.0 before the clamp.
     */
    static float clampPointSize(float value, float min, float max) {
        if (!(value > 0.0f) || Float.isInfinite(value)) {
            value = 1.0f;
        }
        return Math.min(Math.max(value, min), max);
    }

    /**
     * Pushes the draw state's point size into the vertex push constant the translator
     * declares, at offset 8 - the point size's own range, directly behind the fragment
     * flip pair (see {@link #pointSizePushRange}).
     */
    private void pushPointSize(VkCommandBuffer cmd, MemoryStack stack, long layout, ExtendedFixedState state) {
        float size = clampPointSize(state.pointSize(),
                this.context.pointSizeRangeMin(), this.context.pointSizeRangeMax());
        java.nio.ByteBuffer push = stack.malloc(4);
        push.putFloat(0, size);
        VK10.vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 8, push);
    }

    private void ensurePipelineLayout() {
        if (this.pipelineLayout != VK_NULL_HANDLE) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var properties = org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            VK10.vkGetPhysicalDeviceProperties(this.context.physicalDevice(), properties);
            this.uniformAlignment = Math.max(1, properties.limits().minUniformBufferOffsetAlignment());
            // maxUniformBufferRange is a uint32, so it is read unsigned, the same form the terrain pipeline
            // uses: as a signed int, a device reporting 0xFFFFFFFF (RADV) reads as a limit of -1 and every
            // packed block is refused as oversized.
            this.maxUniformRange = Integer.toUnsignedLong(properties.limits().maxUniformBufferRange());
            VkDescriptorSetLayoutBinding.Buffer binding = VkDescriptorSetLayoutBinding.calloc(1, stack);
            binding.get(0).binding(UNIFORM_BINDING).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT | VK10.VK_SHADER_STAGE_COMPUTE_BIT
                            | VK10.VK_SHADER_STAGE_GEOMETRY_BIT);
            VkDescriptorSetLayoutCreateInfo layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack)
                    .sType$Default().pBindings(binding);
            LongBuffer layout = stack.longs(0);
            check(VK10.vkCreateDescriptorSetLayout(this.device, layoutInfo, null, layout),
                    "vkCreateDescriptorSetLayout(converter uniforms)");
            this.uniformSetLayout = layout.get(0);
            try {
                var samplerBindings = VkDescriptorSetLayoutBinding.calloc(MAX_SAMPLERS, stack);
                for (int i = 0; i < MAX_SAMPLERS; i++) {
                    samplerBindings.get(i).binding(i).descriptorType(VK10.VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .descriptorCount(1).stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
                                    | VK10.VK_SHADER_STAGE_COMPUTE_BIT | VK10.VK_SHADER_STAGE_GEOMETRY_BIT);
                }
                layoutInfo.pBindings(samplerBindings);
                check(VK10.vkCreateDescriptorSetLayout(this.device, layoutInfo, null, layout),
                        "vkCreateDescriptorSetLayout(converter samplers)");
                this.samplerSetLayout = layout.get(0);
                var pipelineLayoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                        .pSetLayouts(stack.longs(this.uniformSetLayout, this.samplerSetLayout))
                        .pPushConstantRanges(pointSizePushRange(stack));
                LongBuffer handle = stack.longs(0);
                check(VK10.vkCreatePipelineLayout(this.device, pipelineLayoutInfo, null, handle),
                        "vkCreatePipelineLayout(converter)");
                this.pipelineLayout = handle.get(0);
            } catch (RuntimeException | LinkageError failure) {
                if (this.samplerSetLayout != VK_NULL_HANDLE) {
                    VK10.vkDestroyDescriptorSetLayout(this.device, this.samplerSetLayout, null);
                    this.samplerSetLayout = VK_NULL_HANDLE;
                }
                VK10.vkDestroyDescriptorSetLayout(this.device, this.uniformSetLayout, null);
                this.uniformSetLayout = VK_NULL_HANDLE;
                throw failure;
            }
        }
    }

    /**
     * Makes sure the newest descriptor pool still has a free set, appending a fresh pool when it
     * does not. The previous pool is left fully alive - sets already allocated from it stay valid -
     * so crossing a pool boundary can never leave a program holding a destroyed pool's set
     * (audit #16 F-1: the old code destroyed the pool at 65 programs and dangled every existing
     * snapshot sets).
     * <p>
     * The pools carry the free-set bit so a replaced or destroyed program's uniform sets can be
     * handed back ({@link #retireUniformSet}); without it {@code vkFreeDescriptorSets} is invalid
     * against them and every replacement leaked its set for the pool's whole life (DS audit L-2).
     *
     * @param setsHint how many programs exist, used only to size a newly appended pool
     */
    private void ensureDescriptorPool(int setsHint) {
        if (!this.descriptorPools.isEmpty() && this.descriptorPoolUsed < this.descriptorPoolCapacity) {
            return;
        }
        int capacity = Math.max(64, setsHint * 2);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkDescriptorPoolSize.Buffer sizes = VkDescriptorPoolSize.calloc(1, stack);
            sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).descriptorCount(capacity);
            VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                    .sType$Default().flags(VK10.VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                    .maxSets(capacity).pPoolSizes(sizes);
            LongBuffer handle = stack.longs(0);
            check(VK10.vkCreateDescriptorPool(this.device, poolInfo, null, handle),
                    "vkCreateDescriptorPool(converter)");
            this.descriptorPools.add(handle.get(0));
            this.descriptorPoolCapacity = capacity;
            this.descriptorPoolUsed = 0;
        }
    }

    /** The pool new descriptor sets are allocated from: always the newest appended pool. */
    private long currentDescriptorPool() {
        return this.descriptorPools.get(this.descriptorPools.size() - 1);
    }

    // -- extended fixed state ---------------------------------------------------

    @Override
    public void setExtendedFixedState(ExtendedFixedState state) {
        this.extendedState = state == null ? ExtendedFixedState.DEFAULT : state;
    }

    /** The byte size of one attribute, from its Vulkan format's component shape. */
    /**
     * GL's front-face winding, translated into the framebuffer's winding: Facet keeps GL's
     * row-major Y-up matrices while presenting into a Vulkan framebuffer whose Y axis runs
     * the other way, so a GL counter-clockwise front reads as CLOCKWISE here - the same
     * convention every other pipeline in the renderer follows (VulkanCullState,
     * VulkanTerrainPipeline, Lane1TerrainFrontend, PackPipelineFactory). Lane 3 alone had
     * the pair swapped, which culled every front-facing converted draw under CULL_BACK
     * (glprobe seat 2).
     */
    static int frontFaceOf(boolean frontFaceCcw) {
        return frontFaceCcw ? VK10.VK_FRONT_FACE_CLOCKWISE : VK10.VK_FRONT_FACE_COUNTER_CLOCKWISE;
    }

    /** The mix the pipeline cache separates vertex layouts by, over (location, format) pairs. */
    private static long layoutHashOf(AttribDesc[] attribs) {
        long hash = 0x9E3779B97F4A7C15L;
        for (AttribDesc attrib : attribs) {
            hash = (hash ^ attrib.location()) * 0xBF58476D1CE4E5B9L;
            hash = (hash ^ attrib.vkFormat()) * 0x94D049BB133111EBL;
        }
        return hash;
    }

    private static int attribByteSize(int vkFormat) {
        return switch (vkFormat) {
            case VK10.VK_FORMAT_R8_UNORM, VK10.VK_FORMAT_R8_SNORM,
                 VK10.VK_FORMAT_R8_UINT, VK10.VK_FORMAT_R8_SINT,
                 VK10.VK_FORMAT_R8_USCALED, VK10.VK_FORMAT_R8_SSCALED -> 1;
            case VK10.VK_FORMAT_R8G8_UNORM, VK10.VK_FORMAT_R8G8_SNORM,
                 VK10.VK_FORMAT_R8G8_UINT, VK10.VK_FORMAT_R8G8_SINT,
                 VK10.VK_FORMAT_R8G8_USCALED, VK10.VK_FORMAT_R8G8_SSCALED,
                 VK10.VK_FORMAT_R16_UNORM, VK10.VK_FORMAT_R16_SNORM,
                 VK10.VK_FORMAT_R16_UINT, VK10.VK_FORMAT_R16_SINT,
                 VK10.VK_FORMAT_R16_USCALED, VK10.VK_FORMAT_R16_SSCALED,
                 VK10.VK_FORMAT_R16_SFLOAT -> 2;
            case VK10.VK_FORMAT_R8G8B8_UNORM, VK10.VK_FORMAT_R8G8B8_SNORM,
                 VK10.VK_FORMAT_R8G8B8_UINT, VK10.VK_FORMAT_R8G8B8_SINT,
                 VK10.VK_FORMAT_R8G8B8_USCALED, VK10.VK_FORMAT_R8G8B8_SSCALED -> 3;
            case VK10.VK_FORMAT_R8G8B8A8_UNORM,
                 VK10.VK_FORMAT_R8G8B8A8_SNORM,
                 VK10.VK_FORMAT_R8G8B8A8_UINT,
                 VK10.VK_FORMAT_R8G8B8A8_SINT,
                 VK10.VK_FORMAT_R8G8B8A8_USCALED,
                 VK10.VK_FORMAT_R8G8B8A8_SSCALED,
                 VK10.VK_FORMAT_R16G16_UNORM, VK10.VK_FORMAT_R16G16_SNORM,
                 VK10.VK_FORMAT_R16G16_UINT, VK10.VK_FORMAT_R16G16_SINT,
                 VK10.VK_FORMAT_R16G16_USCALED, VK10.VK_FORMAT_R16G16_SSCALED,
                 VK10.VK_FORMAT_R16G16_SFLOAT,
                 VK10.VK_FORMAT_R32_SFLOAT, VK10.VK_FORMAT_R32_UINT, VK10.VK_FORMAT_R32_SINT -> 4;
            case VK10.VK_FORMAT_R16G16B16_UNORM, VK10.VK_FORMAT_R16G16B16_SNORM,
                 VK10.VK_FORMAT_R16G16B16_UINT, VK10.VK_FORMAT_R16G16B16_SINT,
                 VK10.VK_FORMAT_R16G16B16_USCALED, VK10.VK_FORMAT_R16G16B16_SSCALED,
                 VK10.VK_FORMAT_R16G16B16_SFLOAT -> 6;
            case VK10.VK_FORMAT_R16G16B16A16_UNORM, VK10.VK_FORMAT_R16G16B16A16_SNORM,
                 VK10.VK_FORMAT_R16G16B16A16_UINT, VK10.VK_FORMAT_R16G16B16A16_SINT,
                 VK10.VK_FORMAT_R16G16B16A16_USCALED, VK10.VK_FORMAT_R16G16B16A16_SSCALED,
                 VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                 VK10.VK_FORMAT_R32G32_SFLOAT,
                 VK10.VK_FORMAT_R32G32_UINT, VK10.VK_FORMAT_R32G32_SINT,
                 VK10.VK_FORMAT_R64_SFLOAT -> 8;
            case VK10.VK_FORMAT_R32G32B32_SFLOAT,
                 VK10.VK_FORMAT_R32G32B32_UINT, VK10.VK_FORMAT_R32G32B32_SINT -> 12;
            case VK10.VK_FORMAT_R32G32B32A32_SFLOAT,
                 VK10.VK_FORMAT_R32G32B32A32_UINT, VK10.VK_FORMAT_R32G32B32A32_SINT,
                 VK10.VK_FORMAT_R64G64_SFLOAT -> 16;
            case VK10.VK_FORMAT_R64G64B64_SFLOAT -> 24;
            case VK10.VK_FORMAT_R64G64B64A64_SFLOAT -> 32;
            default -> 16;
        };
    }

    private void stageUniforms(long programHandle, MemorySegment values) {
        ProgramRec rec = this.programs.get(programHandle);
        if (rec == null || values == null || values.byteSize() == 0L) return;
        int bytes = Math.toIntExact(values.byteSize());
        if (rec.uniforms == null || rec.uniforms.length != bytes) rec.uniforms = new byte[bytes];
        MemorySegment.copy(values, 0L, MemorySegment.ofArray(rec.uniforms), 0L, bytes);
    }

    private record UniformDraw(long set, int offset) {}
    /** One slot's uniform set, the block size it was written for, and the pool it was allocated from. */
    private record UniformSet(long handle, int bytes, long pool) {}

    /** One frame's snapshot of a program's packed uniforms in the frame ring. */
    private record UniformSnapshot(long ringBuffer, int offset, int bytes) {}

    /** A block program's own layout pair: its widened set-0 layout and its pipeline layout. */
    private record BlockLayout(long setLayout, long pipelineLayout) {}

    /**
     * A per-draw program set, the dynamic offset its packed block binds with, and the
     * guest buffers its block descriptors name, one entry per descriptor reference.
     * The descriptors point straight at the guests' Vulkan buffers, so a capture hold
     * must pin those records the way it pins the vertex and index buffers: an
     * orphaning bufferData or a delete from the guest during the hold would otherwise
     * retire a buffer the settle's emit is about to draw through - the descriptor
     * side of the DrawIndexed family, which the emit's vertex/index dead-handle net
     * cannot see (R1-5).
     */
    private record ProgramSetDraw(long set, int dynamicOffset, List<BufferRec> blockBuffers) {}

    /**
     * Whether a packed uniform block of {@code bytes} exceeds the device's uniform range. The range is the
     * Vulkan uint32 limit held unsigned, so a device reporting 0xFFFFFFFF refuses nothing on this guard,
     * while a device whose true limit is small still refuses a block past it.
     */
    static boolean uniformBlockExceedsRange(int bytes, long maxUniformRange) {
        return bytes > maxUniformRange;
    }

    /** The program's packed uniform block is larger than the device's maxUniformBufferRange. */
    static final class UniformRangeExceededException extends IllegalStateException {
        UniformRangeExceededException() {
            super("uniform block exceeds maxUniformBufferRange");
        }
    }

    /** The frame's uniform snapshot ring could not fit this draw's snapshot. */
    static final class FrameRingExhaustedException extends IllegalStateException {
        FrameRingExhaustedException() {
            super("frame uniform ring exhausted");
        }
    }

    /**
     * The refusal reason for a failure out of the per-draw descriptor stage (the snapshot
     * plus the descriptor allocations serving one draw or dispatch). The stage's snapshot
     * failures are not descriptor failures and keep their own names: a full frame ring is
     * FRAME_RING_EXHAUSTED (R-279: fp2 rerun #12 counted 3 ring failures as
     * descriptor_exhausted) and an oversized uniform block is TARGET_INCOMPATIBLE, the
     * program-vs-device bucket. Only a failure of the Vulkan descriptor allocations
     * themselves (pool creation, set allocation) is DESCRIPTOR_EXHAUSTED.
     */
    static DirectGlRefusalCensus.Reason descriptorStageReason(Throwable failure) {
        if (failure instanceof FrameRingExhaustedException) return FRAME_RING_EXHAUSTED;
        if (failure instanceof UniformRangeExceededException) return TARGET_INCOMPATIBLE;
        return DESCRIPTOR_EXHAUSTED;
    }

    /** Writes this frame's snapshot of the program's packed uniforms into the frame ring. */
    private UniformSnapshot snapshotUniformBytes(ProgramRec program, int slot) {
        if (program.uniforms == null) return null;
        int bytes = program.uniforms.length;
        if (uniformBlockExceedsRange(bytes, this.maxUniformRange)) throw new UniformRangeExceededException();
        FrameLinearRing ring = this.context.facet$frameLinearRing();
        long offset = writeUniformSnapshot(ring, slot, this.uniformAlignment, MemorySegment.ofArray(program.uniforms));
        if (offset < 0) throw new FrameRingExhaustedException();
        return new UniformSnapshot(ring.buffer(slot), Math.toIntExact(offset), bytes);
    }

    private UniformDraw snapshotUniforms(ProgramRec program, int slot, MemoryStack stack) {
        UniformSnapshot snapshot = snapshotUniformBytes(program, slot);
        if (snapshot == null) return null;
        int bytes = snapshot.bytes();
        UniformSet set = program.uniformSets[slot];
        if (set == null || set.bytes() != bytes) {
            UniformSet replaced = set;
            ensureDescriptorPool(this.programs.size());
            long pool = currentDescriptorPool();
            var alloc = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                    .descriptorPool(pool).pSetLayouts(stack.longs(this.uniformSetLayout));
            LongBuffer handle = stack.mallocLong(1);
            check(VK10.vkAllocateDescriptorSets(this.device, alloc, handle), "vkAllocateDescriptorSets(converter)");
            this.descriptorPoolUsed++;
            set = new UniformSet(handle.get(0), bytes, pool);
            var info = VkDescriptorBufferInfo.calloc(1, stack);
            info.get(0).buffer(snapshot.ringBuffer()).offset(0).range(bytes);
            var write = VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType$Default().dstSet(set.handle()).dstBinding(UNIFORM_BINDING).descriptorCount(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).pBufferInfo(info);
            VK10.vkUpdateDescriptorSets(this.device, write, null);
            program.uniformSets[slot] = set;
            if (replaced != null) {
                retireUniformSet(replaced);
            }
        }
        return new UniformDraw(set.handle(), snapshot.offset());
    }

    /**
     * Hands a uniform set back to its pool through the retire cleanup: a recorded frame may still
     * name it, so the free runs only once that recording's submission is confirmed complete - the
     * same discipline the sampler and program sets in this sink follow. A set whose pool is already
     * gone (the teardown destroyed the pool list) is not freed: destroying the pool reclaimed it.
     * Freeing a set of the current pool also returns its slot to the pool accounting, so a program
     * whose block keeps changing size cannot walk the accounting into appending pools forever
     * (DS audit L-2: replaced sets were overwritten unfreed and grew the pools monotonically).
     */
    private void retireUniformSet(UniformSet set) {
        this.context.facet$retireCleanup("Lane 3 uniform set", () -> {
            if (!this.descriptorPools.contains(set.pool())) {
                return;
            }
            VK10.vkFreeDescriptorSets(this.device, set.pool(), set.handle());
            if (!this.descriptorPools.isEmpty()
                    && set.pool() == currentDescriptorPool() && this.descriptorPoolUsed > 0) {
                this.descriptorPoolUsed--;
            }
        });
    }

    static long writeUniformSnapshot(FrameLinearRingAccess ring, int slot, long alignment, MemorySegment values) {
        long offset = ring.alloc(slot, values.byteSize(), alignment);
        if (offset < 0) return offset;
        MemorySegment mapped = MemorySegment.ofAddress(ring.mappedAddress(slot, offset)).reinterpret(values.byteSize());
        MemorySegment.copy(values, 0, mapped, 0, values.byteSize());
        return offset;
    }

    // -- guest block layouts and per-draw program sets --------------------------------

    /**
     * The pipeline layout a program's draws and pipelines are created against: the shared
     * layout for a program without blocks, the program's own widened layout for one with.
     * Callers have already refused an unsupported plan, so this never returns null here.
     */
    private long programLayoutFor(ProgramRec program) {
        if (!program.blockPlan.hasBlocks()) {
            ensurePipelineLayout();
            return this.pipelineLayout;
        }
        if (program.programLayout != VK_NULL_HANDLE) {
            return program.programLayout;
        }
        BlockLayout layout = this.blockLayouts.get(program.blockPlan.signature());
        if (layout == null) {
            layout = buildBlockLayout(program.blockPlan);
            this.blockLayouts.put(program.blockPlan.signature(), layout);
        }
        program.programLayout = layout.pipelineLayout();
        return program.programLayout;
    }

    /** Builds one block shape's set-0 layout (binding 0 plus the plan's bindings) and pipeline layout. */
    private BlockLayout buildBlockLayout(DirectGlBlockPlan.Plan plan) {
        ensurePipelineLayout();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            List<DirectGlBlockPlan.Binding> planBindings = plan.bindings();
            var bindings = VkDescriptorSetLayoutBinding.calloc(1 + planBindings.size(), stack);
            bindings.get(0).binding(UNIFORM_BINDING).descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                    .descriptorCount(1)
                    .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
                            | VK10.VK_SHADER_STAGE_COMPUTE_BIT | VK10.VK_SHADER_STAGE_GEOMETRY_BIT);
            for (int i = 0; i < planBindings.size(); i++) {
                DirectGlBlockPlan.Binding binding = planBindings.get(i);
                bindings.get(i + 1).binding(binding.binding())
                        .descriptorType(binding.storage()
                                ? VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
                                | VK10.VK_SHADER_STAGE_COMPUTE_BIT | VK10.VK_SHADER_STAGE_GEOMETRY_BIT);
            }
            var layoutInfo = VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default().pBindings(bindings);
            LongBuffer handle = stack.longs(0);
            check(VK10.vkCreateDescriptorSetLayout(this.device, layoutInfo, null, handle),
                    "vkCreateDescriptorSetLayout(converter program blocks)");
            long setLayout = handle.get(0);
            try {
                var pipelineLayoutInfo = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default()
                        .pSetLayouts(stack.longs(setLayout, this.samplerSetLayout))
                        .pPushConstantRanges(pointSizePushRange(stack));
                check(VK10.vkCreatePipelineLayout(this.device, pipelineLayoutInfo, null, handle),
                        "vkCreatePipelineLayout(converter program blocks)");
                return new BlockLayout(setLayout, handle.get(0));
            } catch (RuntimeException | LinkageError failure) {
                VK10.vkDestroyDescriptorSetLayout(this.device, setLayout, null);
                throw failure;
            }
        }
    }

    /** The zero stand-in's VkBuffer: an unbound block reads zeros, never an invalid descriptor. */
    private long ensureDummyBuffer() {
        if (this.dummyBuffer == null) {
            this.dummyBuffer = new VulkanHostBuffer(this.context, DUMMY_BYTES,
                    VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            MemorySegment.ofAddress(this.dummyBuffer.mappedAddress()).reinterpret(DUMMY_BYTES).fill((byte) 0);
        }
        return this.dummyBuffer.buffer();
    }

    /**
     * Allocates and writes one draw's program set: binding 0 over this frame's uniform
     * snapshot (or the zero stand-in when the program has no packed uniforms), and one
     * descriptor per plan binding naming the guest buffer the executor resolved for this
     * draw - or the stand-in where the guest bound nothing usable, so the descriptor is
     * always valid. The set is freed through the retire cleanup, like the sampler set:
     * the next draw allocates its own, which is what makes a guest rebind between draws
     * take effect. The returned draw also carries every guest record a descriptor
     * actually named, so the capture hold can pin them (see {@link ProgramSetDraw}).
     */
    /** The program-set counterpart of {@link #ensureSamplerPool}: append on growth, never replace. */
    private void ensureProgramSetPool(MemoryStack stack, LongBuffer handle) {
        if (!this.programSetPools.isEmpty()
                && this.programSetPoolUsed.get(this.programSetPoolUsed.size() - 1) < PROGRAM_SETS) {
            return;
        }
        var sizes = VkDescriptorPoolSize.calloc(3, stack);
        sizes.get(0).type(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC).descriptorCount(PROGRAM_SETS);
        sizes.get(1).type(VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                .descriptorCount(PROGRAM_SETS * DirectGlBlockPlan.MAX_BLOCKS);
        sizes.get(2).type(VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                .descriptorCount(PROGRAM_SETS * DirectGlBlockPlan.MAX_BLOCKS);
        var poolInfo = VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                .flags(VK10.VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                .maxSets(PROGRAM_SETS).pPoolSizes(sizes);
        check(VK10.vkCreateDescriptorPool(this.device, poolInfo, null, handle),
                "create converter program set pool");
        this.programSetPools.add(handle.get(0));
        this.programSetPoolUsed.add(0);
    }

    private ProgramSetDraw allocateProgramSet(MemoryStack stack, ProgramRec program, int slot) {
        UniformSnapshot snapshot = snapshotUniformBytes(program, slot);
        long uniformBuffer = snapshot != null ? snapshot.ringBuffer() : ensureDummyBuffer();
        int uniformRange = snapshot != null ? snapshot.bytes() : DUMMY_BYTES;
        List<DirectGlBlockPlan.Binding> planBindings = program.blockPlan.bindings();
        int blockCount = planBindings.size();
        for (int i = 0; i < blockCount; i++) {
            DirectGlBlockPlan.Binding binding = planBindings.get(i);
            BlockBufferDesc resolved = resolvedBlockBuffer(program, binding.binding());
            BufferRec guest = resolved == null || resolved.bufferHandle() == 0L
                    ? null : this.buffers.get(resolved.bufferHandle());
            if (guest == null || resolved.offsetBytes() < 0 || resolved.offsetBytes() >= guest.size) {
                this.scratchBlockGuests[i] = null;
                this.scratchBlockBuffers[i] = ensureDummyBuffer();
                this.scratchBlockOffsets[i] = 0L;
                this.scratchBlockRanges[i] = DUMMY_BYTES;
            } else {
                long offset = resolved.offsetBytes();
                long available = guest.size - offset;
                this.scratchBlockGuests[i] = guest;
                this.scratchBlockBuffers[i] = guest.buffer.buffer();
                this.scratchBlockOffsets[i] = offset;
                this.scratchBlockRanges[i] = resolved.sizeBytes() > 0
                        ? Math.min(resolved.sizeBytes(), available) : available;
            }
        }
        ProgramSetSlotCache cache = program.programSetCaches[slot];
        if (cache == null) {
            cache = new ProgramSetSlotCache(MAX_CACHED_PROGRAM_SETS_PER_SLOT);
            program.programSetCaches[slot] = cache;
        } else {
            CachedProgramSet hit = cache.find(uniformBuffer, uniformRange, blockCount,
                    this.scratchBlockGuests, this.scratchBlockBuffers,
                    this.scratchBlockOffsets, this.scratchBlockRanges);
            if (hit != null) {
                clearBlockScratchGuests(blockCount);
                return new ProgramSetDraw(hit.set, snapshot == null ? 0 : snapshot.offset(), hit.referenced);
            }
        }
        LongBuffer handle = stack.mallocLong(1);
        ensureProgramSetPool(stack, handle);
        int poolIndex = this.programSetPools.size() - 1;
        long pool = this.programSetPools.get(poolIndex);
        programLayoutFor(program);
        BlockLayout layout = this.blockLayouts.get(program.blockPlan.signature());
        var allocate = VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                .descriptorPool(pool).pSetLayouts(stack.longs(layout.setLayout()));
        check(VK10.vkAllocateDescriptorSets(this.device, allocate, handle), "allocate converter program set");
        long set = handle.get(0);
        this.programSetPoolUsed.set(poolIndex, this.programSetPoolUsed.get(poolIndex) + 1);

        var infos = VkDescriptorBufferInfo.calloc(1 + blockCount, stack);
        var writes = VkWriteDescriptorSet.calloc(1 + blockCount, stack);
        infos.get(0).buffer(uniformBuffer).offset(0).range(uniformRange);
        writes.get(0).sType$Default().dstSet(set).dstBinding(UNIFORM_BINDING).descriptorCount(1)
                .descriptorType(VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC)
                .pBufferInfo(VkDescriptorBufferInfo.create(infos.get(0).address(), 1));
        for (int i = 0; i < blockCount; i++) {
            DirectGlBlockPlan.Binding binding = planBindings.get(i);
            infos.get(i + 1).buffer(this.scratchBlockBuffers[i])
                    .offset(this.scratchBlockOffsets[i]).range(this.scratchBlockRanges[i]);
            writes.get(i + 1).sType$Default().dstSet(set).dstBinding(binding.binding()).descriptorCount(1)
                    .descriptorType(binding.storage()
                            ? VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER)
                    .pBufferInfo(VkDescriptorBufferInfo.create(infos.get(i + 1).address(), 1));
        }
        VK10.vkUpdateDescriptorSets(this.device, writes, null);
        CachedProgramSet entry = CachedProgramSet.create(set, pool, uniformBuffer, uniformRange, blockCount,
                this.scratchBlockGuests, this.scratchBlockBuffers,
                this.scratchBlockOffsets, this.scratchBlockRanges);
        clearBlockScratchGuests(blockCount);
        CachedProgramSet evicted = cache.put(entry);
        if (evicted != null) {
            retireProgramSet(evicted);
        }
        return new ProgramSetDraw(set, snapshot == null ? 0 : snapshot.offset(), entry.referenced);
    }

    private void retireProgramSet(CachedProgramSet entry) {
        long pool = entry.pool;
        long set = entry.set;
        this.context.facet$retireCleanup("Lane 3 program set", () -> {
            int idx = programSetPools.indexOf(pool);
            if (idx >= 0) {
                VK10.vkFreeDescriptorSets(device, pool, set);
                programSetPoolUsed.set(idx, programSetPoolUsed.get(idx) - 1);
            }
        });
    }

    private void clearBlockScratchGuests(int count) {
        for (int i = 0; i < count; i++) {
            this.scratchBlockGuests[i] = null;
        }
    }

    private void evictProgramSetsReferencing(BufferRec dead) {
        for (ProgramRec program : this.programs.values()) {
            for (ProgramSetSlotCache cache : program.programSetCaches) {
                if (cache != null) {
                    cache.evictReferencing(dead, this::retireProgramSet);
                }
            }
        }
    }

    /** The executor's resolved buffer for the block at one set-0 binding, or null when unbound. */
    private static BlockBufferDesc resolvedBlockBuffer(ProgramRec program, int binding) {
        if (program.blockBuffers == null) {
            return null;
        }
        for (int i = 0; i < program.blocks.length; i++) {
            if (program.blocks[i].binding() == binding) {
                BlockBufferDesc resolved = i < program.blockBuffers.length ? program.blockBuffers[i] : null;
                return resolved != null && resolved.blockIndex() == i ? resolved : null;
            }
        }
        return null;
    }

    private ByteBuffer ensureZeroTextureScratch(int neededBytes) {
        if (this.zeroTextureScratch == null || this.zeroTextureScratch.capacity() < neededBytes) {
            if (this.zeroTextureScratch != null) {
                MemoryUtil.memFree(this.zeroTextureScratch);
            }
            this.zeroTextureScratch = MemoryUtil.memCalloc(neededBytes);
        }
        return this.zeroTextureScratch;
    }

    // -- texture ops -------------------------------------------------------------

    private final TextureOps textureOps = new TextureOps() {
        @Override
        public long createTexture2D(int width, int height, int format, int mipLevels) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = new TextureRec();
            rec.width = width;
            rec.height = height;
            rec.format = attachmentFormat(format);
            int id;
            if (rec.format == VK_FORMAT_R8G8B8A8_UNORM) {
                int bytes = Math.max(4, Math.multiplyExact(Math.multiplyExact(width, height), 4));
                if (bytes <= MAX_RETAINED_ZERO_TEX_BYTES) {
                    ByteBuffer zeros = ensureZeroTextureScratch(bytes);
                    zeros.position(0).limit(bytes);
                    id = textures.createTexture2d(width, height, false, zeros, true);
                } else {
                    ByteBuffer zeros = MemoryUtil.memCalloc(bytes);
                    try {
                        id = textures.createTexture2d(width, height, false, zeros, true);
                    } finally {
                        MemoryUtil.memFree(zeros);
                    }
                }
            } else {
                id = RenderObjectIds.reserve(1);
                int aspects = depthAspects(rec.format);
                rec.depth = createAttachmentImage(width, height, rec.format,
                        VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT, aspects);
                try {
                    if (textures.publishDirectGlDepthAttachment(id, rec.depth.image(), rec.depth.sampleView(),
                            width, height, aspects) == null) {
                        retireAttachment(rec.depth);
                        return 0;
                    }
                } catch (RuntimeException | Error failure) {
                    retireAttachment(rec.depth);
                    throw failure;
                }
            }
            textureRecs.put((long) id, rec);
            return id;
        }

        @Override
        public long createTexture(TextureSpec spec) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            DirectGlSampledImage image = DirectGlSampledImage.create(
                    VulkanDirectGlSink.this.context, spec);
            if (image == null) {
                return 0L;
            }
            TextureRec rec = new TextureRec();
            rec.width = spec.width();
            rec.height = spec.height();
            rec.format = spec.vkFormat();
            rec.sampled = image;
            int id = RenderObjectIds.reserve(1);
            textureRecs.put((long) id, rec);
            return id;
        }

        @Override
        public void uploadTextureRegion(long textureId, TextureRegion region, MemorySegment data) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = textureRecs.get(textureId);
            if (rec != null && rec.sampled != null && data != null) {
                rec.sampled.uploadRegion(region, data);
            }
        }

        @Override
        public void setTextureSamplerParams(long textureId, SamplerParams params) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = textureRecs.get(textureId);
            if (rec != null && rec.sampled != null && params != null) {
                rec.samplerParams = params;
            }
        }

        @Override
        public void writeTexture(long textureId, int level, int x, int y, int width, int height,
                                 MemorySegment pixels) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = textureRecs.get(textureId);
            VulkanGlTexture texture = textures.existing((int) textureId);
            if (rec == null || rec.depth != null || texture == null || pixels == null) {
                return;
            }
            if (level == 0) {
                texture.uploadPatchFromPixels(width, height, x, y, pixels.asByteBuffer());
            } else if (level > 0) {
                // BH11-5: a guest's own mip level used to fall on the floor here -
                // the level == 0 guard was the whole body - so a texture whose
                // levels the guest supplied sampled a chain generated from
                // level 0 (or nothing) instead of its own data.
                texture.uploadGuestMipLevel(level, x, y, width, height, pixels.asByteBuffer());
            }
        }

        @Override
        public void generateMipmap(long textureId) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = textureRecs.get(textureId);
            if (rec != null && rec.sampled != null) {
                rec.sampled.generateMipmaps();
                return;
            }
            VulkanGlTexture texture = textures.existing((int) textureId);
            if (rec != null && rec.depth == null && texture != null) {
                texture.generateMipChainFromLevel0();
            }
        }

        @Override
        public void setTextureMaxLevel(long textureId, int maxLevel) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = textureRecs.get(textureId);
            if (rec != null && rec.sampled != null) {
                rec.guestMaxLevel = maxLevel;
                return;
            }
            VulkanGlTexture texture = textures.existing((int) textureId);
            if (texture != null) {
                texture.setGuestMaxLevel(maxLevel);
            }
        }

        @Override
        public void destroyTexture(long textureId) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.TEXTURE);
            TextureRec rec = textureRecs.remove(textureId);
            if (rec != null) {
                if (rec.sampled != null) {
                    // A sampled image was never registered in the texture table, so
                    // there is nothing to forget there; it retires as itself.
                    rec.sampled.retire();
                    return;
                }
                textures.forgetTexture((int) textureId);
                if (rec.depth != null) {
                    retireAttachment(rec.depth);
                }
            }
        }
    };

    @Override
    public TextureOps textureOps() {
        return this.textureOps;
    }

    // -- buffer ops ---------------------------------------------------------------

    private final BufferOps bufferOps = new BufferOps() {
        @Override
        public long createBuffer(long sizeBytes, int usageFlags) {
            return createSinkBuffer(sizeBytes, usageFlags, false);
        }

        @Override
        public long createStreamBuffer(long sizeBytes, int usageFlags) {
            return createSinkBuffer(sizeBytes, usageFlags, true);
        }

        @Override
        public void writeBuffer(long bufferId, long offsetBytes, MemorySegment data) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.BUFFER);
            flushPendingCompute();
            BufferRec rec = VulkanDirectGlSink.this.buffers.get(bufferId);
            if (rec == null || data == null || rec.buffer.mappedAddress() == 0L) {
                return;
            }
            long writable = Math.min(data.byteSize(), rec.size - offsetBytes);
            if (writable <= 0L) {
                return;
            }
            MemorySegment.copy(data, 0L,
                    MemorySegment.ofAddress(rec.buffer.mappedAddress()).reinterpret(rec.size),
                    offsetBytes, writable);
        }

        @Override
        public boolean readBuffer(long bufferId, long offsetBytes, MemorySegment destination) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.BUFFER);
            flushPendingCompute();
            BufferRec rec = VulkanDirectGlSink.this.buffers.get(bufferId);
            if (rec == null || destination == null || rec.buffer.mappedAddress() == 0L) {
                return false;
            }
            long readable = Math.min(destination.byteSize(), Math.max(0L, rec.size - offsetBytes));
            if (readable <= 0L) {
                return false;
            }
            MemorySegment.copy(
                    MemorySegment.ofAddress(rec.buffer.mappedAddress()).reinterpret(rec.size),
                    offsetBytes, destination, 0L, readable);
            return true;
        }

        @Override
        public void destroyBuffer(long bufferId) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.BUFFER);
            flushPendingCompute();
            BufferRec rec = VulkanDirectGlSink.this.buffers.remove(bufferId);
            if (rec != null) {
                if (rec.referencedByProgramSets) {
                    VulkanDirectGlSink.this.evictProgramSetsReferencing(rec);
                }
                if (rec.hold.destroyRequested()) {
                    // VulkanHostBuffer.delete() never frees memory immediately: with a recording
                    // open the handle joins the context's retired list, and the slab range itself
                    // is released against the timeline completion value (audit #16 F-1).
                    rec.buffer.delete();
                }
            }
            // A capture-held rec (hold pins outstanding) keeps its buffer instead: the
            // pin recorded the destroy, and the settle's emit release runs it - a held
            // draw must never settle onto a handle delete() already zeroed (the
            // DrawIndexed null-bind family, PACK-DRAWINDEXED-FAMILY-DIAGNOSIS).
        }
    };

    /** Creates one sink buffer record, guest or stream provenance (see BufferOps). */
    private long createSinkBuffer(long sizeBytes, int usageFlags, boolean stream) {
        BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.BUFFER);
        BufferRec rec = new BufferRec();
        rec.size = Math.max(16L, sizeBytes);
        rec.stream = stream;
        rec.buffer = new VulkanHostBuffer(this.context, rec.size,
                usageFlags | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT
                        | VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        long id = this.nextBufferId++;
        this.buffers.put(id, rec);
        return id;
    }

    /**
     * Releases one capture-hold pin on a resolved buffer, running the destroy the
     * hold deferred when this was the last pin. Called from the held entry's settle
     * callbacks, which the coordinator runs exactly once per held entry.
     */
    private static void releaseHeldBuffer(BufferRec rec) {
        if (rec != null && rec.hold.release()) {
            rec.buffer.delete();
        }
    }

    /**
     * Releases the hold pins on every guest buffer a held draw's program set named,
     * one per descriptor reference, mirroring the pins the hold took.
     */
    private static void releaseHeldBlockBuffers(ProgramSetDraw programSet) {
        if (programSet == null) {
            return;
        }
        for (BufferRec blockBuffer : programSet.blockBuffers()) {
            releaseHeldBuffer(blockBuffer);
        }
    }

    /** The provenance word the dead-buffer census line names: {@code stream} or {@code guest}. */
    private static String originOf(BufferRec rec) {
        return rec.stream ? "stream" : "guest";
    }

    @Override
    public BufferOps bufferOps() {
        return this.bufferOps;
    }

    // -- framebuffer ops ------------------------------------------------------------

    private final FramebufferOps framebufferOps = new FramebufferOps() {
        @Override
        public long createFramebuffer(long[] colorTextureIds, long depthTextureId, int width, int height) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.FRAMEBUFFER);
            long[] colorIds = colorTextureIds == null ? new long[0] : colorTextureIds;
            if (colorIds.length > MAX_COLOR_POINTS) {
                return 0;
            }
            TextureRec depthRec = textureRecs.get(depthTextureId);
            if (depthTextureId != 0 && (depthRec == null || depthRec.depth == null
                    || depthRec.width < width || depthRec.height < height)) {
                return 0;
            }
            // Every named point is validated before any view exists: a point whose
            // texture is missing, is a depth texture, or does not cover the framebuffer
            // fails the whole creation, and the executor answers that unrealized
            // framebuffer with its counted refusal at draw time. A 0 entry is a point
            // with no image - legal to create, refused only if a routing names it.
            for (long colorTextureId : colorIds) {
                if (colorTextureId == 0) {
                    continue;
                }
                TextureRec colorRec = textureRecs.get(colorTextureId);
                if (colorRec != null) {
                    VulkanGlTexture colorTexture = textures.existing((int) colorTextureId);
                    if (colorTexture == null || colorRec.depth != null
                            || colorRec.width < width || colorRec.height < height) {
                        return 0;
                    }
                } else {
                    VulkanGlTexture ext = resolveExternalColorAttachment((int) colorTextureId);
                    if (ext == null || ext.width() < width || ext.height() < height) {
                        return 0;
                    }
                }
            }

            FboRec rec = new FboRec();
            rec.colorImages = new FramebufferImage[colorIds.length];
            rec.colorViews = new long[colorIds.length];
            List<ActiveRenderTargets.RenderTargetView> colorViews = new ArrayList<>(colorIds.length);
            boolean anyColor = false;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                for (int point = 0; point < colorIds.length; point++) {
                    long colorTextureId = colorIds[point];
                    if (colorTextureId == 0) {
                        colorViews.add(NO_ATTACHMENT);
                        continue;
                    }
                    TextureRec colorRec = textureRecs.get(colorTextureId);
                    if (colorRec != null) {
                        VulkanGlTexture colorTexture = textures.existing((int) colorTextureId);
                        long view = attachmentView(stack, colorTexture.image(), colorRec.format,
                                VK10.VK_IMAGE_ASPECT_COLOR_BIT);
                        rec.colorImages[point] = new FramebufferImage(colorTexture.image(), colorRec.format,
                                VK10.VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                        rec.colorViews[point] = view;
                        colorViews.add(targetView(view, colorRec.format));
                    } else {
                        VulkanGlTexture ext = textures.existingExternal((int) colorTextureId);
                        int format = ext.format();
                        long view = attachmentView(stack, ext.image(), format,
                                VK10.VK_IMAGE_ASPECT_COLOR_BIT);
                        rec.colorImages[point] = new FramebufferImage(ext.image(), format,
                                VK10.VK_IMAGE_ASPECT_COLOR_BIT, ext.samplingLayout(), ext, (int) colorTextureId);
                        rec.colorViews[point] = view;
                        colorViews.add(targetView(view, format));
                    }
                    anyColor = true;
                }
            }
            if (colorIds.length > 0) {
                rec.color = rec.colorImages[0];
                rec.colorView = rec.colorViews[0];
            }
            ActiveRenderTargets.RenderTargetView depthView = null;
            if (depthRec != null) {
                rec.depth = new FramebufferImage(depthRec.depth.image(), depthRec.format, depthAspects(depthRec.format),
                        VK_IMAGE_LAYOUT_UNDEFINED);
                depthView = targetView(depthRec.depth.view(), depthRec.format);
            }
            if (!anyColor && depthView == null) {
                return 0;
            }
            rec.targets = new ActiveRenderTargets(colorViews, depthView, width, height);
            long id = nextFramebufferId++;
            framebuffers.put(id, rec);
            return id;
        }

        @Override
        public void setDrawBuffers(long framebufferId, int[] attachmentPoints) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.FRAMEBUFFER);
            FboRec rec = framebuffers.get(framebufferId);
            if (rec == null || attachmentPoints == null || attachmentPoints.length == 0) {
                return;
            }
            rec.drawRouting = attachmentPoints.clone();
        }

        @Override
        public void destroyFramebuffer(long framebufferId) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.FRAMEBUFFER);
            FboRec rec = framebuffers.remove(framebufferId);
            if (rec != null) {
                for (long view : rec.colorViews) {
                    if (view != VK_NULL_HANDLE) {
                        final long handle = view;
                        VulkanRetireQueue.retire(device.address(),
                                () -> VK10.vkDestroyImageView(device, handle, null));
                    }
                }
            }
        }

        @Override
        public void clearFramebuffer(long framebufferId, ClearSpec spec) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.FRAMEBUFFER);
            // The pack window's clear gate (Q-B ruling, OPUS-PACK-RUNTIME-RULING-2026-11-29):
            // framebuffer 0 is the frame's main target, so a Lane 3 clear of it while the
            // window is open would erase the final the pack recorded - suppressed and
            // counted by the gate. A colour clear after a promoted frame's window closed
            // is recorded but counted as post-final by the same gate. A mod's own
            // framebuffers are not the frame target and are never gated.
            if (framebufferId == 0L
                    && FrameCoordinator.packClearGateAny((spec.clearMask() & COLOR_ASPECT) != 0)
                            == FrameCoordinator.PackClearGate.SUPPRESS) {
                // Diagnostic (issue #1560, q-facet-v040-1849): a main colour clear the pack
                // gate suppresses is still a census event inside the bloom window.
                if (bloomWindowOpen && (spec.clearMask() & COLOR_ASPECT) != 0) {
                    bloomCensus(bloomFinalSeen ? "main-clear-suppressed-after-final"
                                    : "main-clear-suppressed",
                            "rgba=" + spec.r() + "," + spec.g() + "," + spec.b() + "," + spec.a());
                }
                return;
            }
            recordFramebufferClear(framebufferId, spec);
        }

        @Override
        public void blitFramebuffer(long srcFramebufferId, long dstFramebufferId, BlitRegion region) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.FRAMEBUFFER);
            recordFramebufferBlit(srcFramebufferId, dstFramebufferId, region);
        }
    };

    @Override
    public FramebufferOps framebufferOps() {
        return this.framebufferOps;
    }

    private void recordFramebufferClear(long framebufferId, ClearSpec spec) {
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        ActiveRenderTargets main = DirectGlFrameBridge.mainTargets();
        FboRec fbo = this.framebuffers.get(framebufferId);
        if (fbo != null && fbo.hasStaleExternalAttachment(this.textures)
                && !refreshStaleExternalAttachments(fbo)) {
            return;
        }
        // A guest framebuffer clears through the same draw-buffer routing its draws
        // take - GL clears the draw buffers, not every attachment point - so the
        // routed targets are the clear's targets too, and an unsuppliable routing
        // clears nothing (the draw-side refusal census names that state at draw time).
        ActiveRenderTargets targets = framebufferId == 0 ? main
                : fbo == null ? null : effectiveTargets(fbo);
        if (cmd == null || targets == null) {
            return;
        }
        DirectGlFrameBridge.MainImages mainImages = DirectGlFrameBridge.mainImages();
        boolean stencil = fbo == null ? mainImages != null && mainImages.stencilAttached() : hasStencil(fbo.depth);
        int depthStencil = targets.depthAttachment() == null ? 0
                : vkAspects(spec.clearMask()) & (VK10.VK_IMAGE_ASPECT_DEPTH_BIT
                        | (stencil ? VK10.VK_IMAGE_ASPECT_STENCIL_BIT : 0));
        // A partial glColorMask cannot ride vkCmdClearAttachments - it erases every
        // channel, including the ones GL masked off (an alpha-only mask clear used
        // to blacken the RGB it was told to keep, q-facet-v040-1150). The colour
        // half takes the masked draw form; depth/stencil stay native beside it.
        // Past the masked shader's attachment width the colour clear is dropped
        // rather than erased unmasked - GL's draw-buffer count keeps real guests
        // inside that width.
        // A glClearBufferfv colour clear names one draw-buffer slot
        // (colorAttachment >= 0); glClear names them all. A slot past the
        // routing, or one routed to GL_NONE (no format), clears nothing -
        // never a neighbouring attachment (q-facet-v040-1155).
        boolean singleSlot = spec.colorAttachment() >= 0;
        boolean slotLive = !singleSlot || (spec.colorAttachment() < targets.colorAttachments().size()
                && targets.colorAttachments().get(spec.colorAttachment()).format()
                        != VK10.VK_FORMAT_UNDEFINED);
        boolean maskedColor = (spec.clearMask() & COLOR_ASPECT) != 0 && slotLive
                && MaskedClearDraw.requiresMaskedForm(spec.colorWriteMask())
                && !targets.colorAttachments().isEmpty()
                && targets.colorAttachments().size() <= MaskedClearDraw.MAX_ATTACHMENTS;
        boolean dropColor = (spec.clearMask() & COLOR_ASPECT) != 0
                && (!slotLive || (MaskedClearDraw.requiresMaskedForm(spec.colorWriteMask()) && !maskedColor))
                && !targets.colorAttachments().isEmpty();
        // A partial glStencilMask is the same violation on the stencil bits
        // (q-facet-v040-1153): the stencil half takes the masked draw (one draw
        // carries both partial masks when both are partial), and where the masked
        // form cannot run - no colour attachment to draw through, or past the
        // shader width - the stencil clear is dropped rather than erased unmasked.
        boolean maskedStencil = (spec.clearMask() & STENCIL_ASPECT) != 0 && stencil
                && targets.depthAttachment() != null
                && MaskedClearDraw.requiresMaskedStencilForm(spec.stencilWriteMask())
                && !targets.colorAttachments().isEmpty()
                && targets.colorAttachments().size() <= MaskedClearDraw.MAX_ATTACHMENTS;
        boolean dropStencil = (spec.clearMask() & STENCIL_ASPECT) != 0 && stencil
                && MaskedClearDraw.requiresMaskedStencilForm(spec.stencilWriteMask())
                && !maskedStencil;
        if (maskedStencil || dropStencil) {
            depthStencil &= ~VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
        }
        int colorCount = (spec.clearMask() & COLOR_ASPECT) == 0 || maskedColor || dropColor
                ? 0 : singleSlot ? 1 : targets.colorAttachments().size();
        int count = colorCount + (depthStencil == 0 ? 0 : 1);
        if (count == 0 && !maskedColor && !maskedStencil) {
            return;
        }

        // Diagnostic (issue #1560, q-facet-v040-1851): a main colour clear is a writer of
        // the main image whether or not the bloom window is open.
        if (framebufferId == 0L && (spec.clearMask() & COLOR_ASPECT) != 0
                && (colorCount > 0 || maskedColor)) {
            DirectGlFrameBridge.MainImages clearMain = DirectGlFrameBridge.mainImages();
            if (clearMain != null) {
                bloomNoteWriter(clearMain.colorImage(), "main-clear");
            }
        }
        // Diagnostic (issue #1560, q-facet-v040-1849): census every recorded main-target
        // write inside the bloom window, in sequence with the stage/final draws.
        if (framebufferId == 0L && bloomWindowOpen) {
            if ((spec.clearMask() & COLOR_ASPECT) != 0 && (colorCount > 0 || maskedColor)) {
                bloomCensus(bloomFinalSeen ? "main-clear-after-final" : "main-clear",
                        "rgba=" + spec.r() + "," + spec.g() + "," + spec.b() + "," + spec.a()
                                + " masked=" + maskedColor + " slot=" + spec.colorAttachment());
            }
            if (depthStencil != 0) {
                bloomCensus(bloomFinalSeen ? "main-depthclear-after-final" : "main-depthclear",
                        "depth=" + spec.depth());
            }
        }

        int x0 = 0, y0 = 0, x1 = targets.width(), y1 = targets.height();
        if (spec.scissorEnabled()) {
            x0 = Math.max(0, spec.scissorX());
            y0 = Math.max(0, spec.scissorY());
            x1 = (int) Math.min(x1, (long) spec.scissorX() + Math.max(0, spec.scissorWidth()));
            y1 = (int) Math.min(y1, (long) spec.scissorY() + Math.max(0, spec.scissorHeight()));
        }
        if (x0 >= x1 || y0 >= y1) {
            return;
        }
        if (framebufferId == 0 && FrameCoordinator.mainTargetBorrowedAny()) {
            // P21: the borrowed image is display order and the clear rectangle (the guest's
            // GL scissor box) is GL order: convert its Y to display rows. The full-frame
            // rectangle is its own conversion and passes through unchanged in effect.
            int displayY = PresentFlip.flipY(targets.height(), y0, y1 - y0);
            y1 = displayY + (y1 - y0);
            y0 = displayY;
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkClearAttachment.Buffer attachments = VkClearAttachment.calloc(count, stack);
            for (int slot = 0; slot < colorCount; slot++) {
                VkClearAttachment attachment = attachments.get(slot)
                        .aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .colorAttachment(singleSlot ? spec.colorAttachment() : slot);
                attachment.clearValue().color()
                        .float32(0, spec.r()).float32(1, spec.g()).float32(2, spec.b()).float32(3, spec.a());
            }
            if (depthStencil != 0) {
                attachments.get(colorCount).aspectMask(depthStencil).clearValue().depthStencil()
                        .set(spec.depth(), spec.stencil());
            }
            VkClearRect.Buffer rectangles = VkClearRect.calloc(1, stack);
            VkClearRect rect = rectangles.get(0).baseArrayLayer(0).layerCount(1);
            rect.rect().offset().set(x0, y0);
            rect.rect().extent().set(x1 - x0, y1 - y0);

            if (fbo != null) {
                closeOpenMainRendering(cmd);
                beginSideRendering(cmd, stack, fbo, targets);
            } else {
                // A main-target clear names the same target as the coalesced bracket:
                // it joins the held instance when one is open for this recording.
                ensureMainRendering(cmd, stack, main);
            }
            try {
                if (maskedColor || maskedStencil) {
                    if (this.maskedClearDraw == null) {
                        this.maskedClearDraw = new MaskedClearDraw(this.context);
                    }
                    int[] colorFormats = targets.colorAttachments().stream()
                            .mapToInt(ActiveRenderTargets.RenderTargetView::format).toArray();
                    int depthFormat = targets.depthAttachment() == null
                            ? VK10.VK_FORMAT_UNDEFINED : targets.depthAttachment().format();
                    this.maskedClearDraw.recordInPassDynamicFormats(cmd, stack, colorFormats,
                            depthFormat, stencil ? depthFormat : VK10.VK_FORMAT_UNDEFINED,
                            maskedColor ? spec.colorWriteMask() : 0,
                            new float[] {spec.r(), spec.g(), spec.b(), spec.a()},
                            maskedStencil ? spec.stencilWriteMask() : 0, spec.stencil(),
                            x0, y0, x1 - x0, y1 - y0, spec.colorAttachment());
                    // The masked draw overwrote the viewport/scissor the ledger
                    // believes are recorded; the next draw must re-issue both.
                    this.dynamicStateLedger.invalidate();
                }
                if (count > 0) {
                    VK10.vkCmdClearAttachments(cmd, attachments, rectangles);
                }
            } finally {
                if (fbo != null) {
                    finishSideRendering(cmd, stack, fbo);
                }
            }
        }
    }

    private static int vkAspects(int aspects) {
        int mask = 0;
        if ((aspects & COLOR_ASPECT) != 0) {
            mask |= VK10.VK_IMAGE_ASPECT_COLOR_BIT;
        }
        if ((aspects & DEPTH_ASPECT) != 0) {
            mask |= VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
        }
        if ((aspects & STENCIL_ASPECT) != 0) {
            mask |= VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
        }
        return mask;
    }

    private void recordFramebufferBlit(long srcId, long dstId, BlitRegion region) {
        // Diagnostic (issue #1560, q-facet-v040-1851): a blit onto main is a writer of
        // the main image whether or not the bloom window is open.
        if (dstId == 0L) {
            DirectGlFrameBridge.MainImages blitMain = DirectGlFrameBridge.mainImages();
            if (blitMain != null) {
                bloomNoteWriter(blitMain.colorImage(), "main-blit");
            }
        }
        // Diagnostic (issue #1560, q-facet-v040-1849): census blits/copies landing on main
        // inside the bloom window, in sequence with the stage/final draws and clears.
        if (dstId == 0L && bloomWindowOpen) {
            bloomCensus(bloomFinalSeen ? "main-blit-after-final" : "main-blit",
                    "src=" + srcId + " region=" + region.srcX0() + "," + region.srcY0()
                            + "-" + region.srcX1() + "," + region.srcY1());
        }
        VkCommandBuffer cmd = DirectGlFrameBridge.commandBuffer();
        if (cmd == null) {
            return;
        }
        ActiveRenderTargets main = DirectGlFrameBridge.mainTargets();
        FboRec src = srcId == 0 ? mainFramebuffer(main) : this.framebuffers.get(srcId);
        FboRec dst = dstId == 0 ? mainFramebuffer(main) : this.framebuffers.get(dstId);
        if (src == null || dst == null) {
            return;
        }
        region = clipBlitRegion(region, src.targets, dst.targets);
        if (region == null) {
            return;
        }
        // P21: exactly one side borrowed (FBO 0 over a live borrow) means the two images
        // disagree about row order: the borrowed side's GL-order Y endpoints convert to
        // display order, and the transfer must run as a blit - a plain copy cannot flip.
        // Both sides borrowed is the same image (refused below as a self-blit); neither
        // borrowed is the GL-order pair the straight conversion already serves.
        boolean srcBorrowed = srcId == 0 && FrameCoordinator.mainTargetBorrowedAny();
        boolean dstBorrowed = dstId == 0 && FrameCoordinator.mainTargetBorrowedAny();
        boolean forceBlit = srcBorrowed != dstBorrowed;
        if (forceBlit) {
            region = facet$flipBlitRegionY(region, srcBorrowed, dstBorrowed,
                    src.targets.height(), dst.targets.height());
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            BlitTransfer color = blitTransfer(cmd, stack, src.color, dst.color, region, VK10.VK_IMAGE_ASPECT_COLOR_BIT,
                    forceBlit);
            BlitTransfer depthStencil = blitTransfer(cmd, stack, src.depth, dst.depth, region,
                    VK10.VK_IMAGE_ASPECT_DEPTH_BIT | VK10.VK_IMAGE_ASPECT_STENCIL_BIT, forceBlit);
            if (color == null && depthStencil == null) {
                return;
            }
            closeOpenMainRendering(cmd);
            recordBlitTransfer(cmd, stack, color, region);
            recordBlitTransfer(cmd, stack, depthStencil, region);
            // The main instance is not resumed after a blit: the next main entrance
            // reopens it through ensureMainRendering, which runs the resume construction.
        }
    }

    private static FboRec mainFramebuffer(ActiveRenderTargets main) {
        DirectGlFrameBridge.MainImages images = DirectGlFrameBridge.mainImages();
        if (main == null || images == null) {
            return null;
        }
        FboRec target = new FboRec();
        target.targets = main;
        if (images.colorImage() != VK_NULL_HANDLE && !main.colorAttachments().isEmpty()) {
            target.color = new FramebufferImage(images.colorImage(), main.colorAttachments().getFirst().format(),
                    VK10.VK_IMAGE_ASPECT_COLOR_BIT, images.colorLayout());
        }
        if (images.depthImage() != VK_NULL_HANDLE && main.depthAttachment() != null) {
            int format = main.depthAttachment().format();
            target.depth = new FramebufferImage(images.depthImage(), format, depthAspects(format), images.depthLayout());
        }
        return target;
    }

    private static BlitRegion clipBlitRegion(BlitRegion region, ActiveRenderTargets source, ActiveRenderTargets destination) {
        BlitAxis x = clipAxis(region.srcX0(), region.srcX1(), source.width(),
                region.dstX0(), region.dstX1(), destination.width());
        BlitAxis y = clipAxis(region.srcY0(), region.srcY1(), source.height(),
                region.dstY0(), region.dstY1(), destination.height());
        return x == null || y == null ? null : new BlitRegion(x.src0(), y.src0(), x.src1(), y.src1(),
                x.dst0(), y.dst0(), x.dst1(), y.dst1(), region.aspectMask(), region.linearFilter());
    }

    private record BlitAxis(int src0, int src1, int dst0, int dst1) {
    }

    private static BlitAxis clipAxis(int src0, int src1, int srcLimit, int dst0, int dst1, int dstLimit) {
        double srcDelta = (double) src1 - src0;
        double dstDelta = (double) dst1 - dst0;
        if (srcDelta == 0 || dstDelta == 0) {
            return null;
        }
        double srcAtZero = -(double) src0 / srcDelta;
        double srcAtLimit = (srcLimit - (double) src0) / srcDelta;
        double dstAtZero = -(double) dst0 / dstDelta;
        double dstAtLimit = (dstLimit - (double) dst0) / dstDelta;
        double start = Math.max(0, Math.max(Math.min(srcAtZero, srcAtLimit), Math.min(dstAtZero, dstAtLimit)));
        double end = Math.min(1, Math.min(Math.max(srcAtZero, srcAtLimit), Math.max(dstAtZero, dstAtLimit)));
        if (start >= end) {
            return null;
        }
        double startSrc = Math.fma(start, srcDelta, src0);
        double endSrc = Math.fma(end, srcDelta, src0);
        double startDst = Math.fma(start, dstDelta, dst0);
        double endDst = Math.fma(end, dstDelta, dst0);
        // VkImageBlit describes integer texel edges. Fractional intersections would change the GL scale if rounded.
        if (!isTexelEdge(startSrc) || !isTexelEdge(endSrc) || !isTexelEdge(startDst) || !isTexelEdge(endDst)) {
            return null;
        }
        return new BlitAxis((int) Math.round(startSrc), (int) Math.round(endSrc),
                (int) Math.round(startDst), (int) Math.round(endDst));
    }

    private static boolean isTexelEdge(double value) {
        return Math.abs(value - Math.rint(value)) < 0.000001;
    }

    private record BlitTransfer(FramebufferImage source, FramebufferImage destination, int aspects,
                                int sourceLayout, int destinationLayout, boolean copy, int filter) {
    }

    /**
     * The P21 blit conversion: the borrowed side's GL-order Y endpoints become
     * display-order endpoints (the other side's rows already agree with its image).
     */
    static BlitRegion facet$flipBlitRegionY(BlitRegion region, boolean srcBorrowed, boolean dstBorrowed,
                                            int srcHeight, int dstHeight) {
        int srcY0 = region.srcY0();
        int srcY1 = region.srcY1();
        int dstY0 = region.dstY0();
        int dstY1 = region.dstY1();
        if (srcBorrowed) {
            int[] flipped = PresentFlip.flipBlitAxis(srcHeight, srcY0, srcY1);
            srcY0 = flipped[0];
            srcY1 = flipped[1];
        }
        if (dstBorrowed) {
            int[] flipped = PresentFlip.flipBlitAxis(dstHeight, dstY0, dstY1);
            dstY0 = flipped[0];
            dstY1 = flipped[1];
        }
        return new BlitRegion(region.srcX0(), srcY0, region.srcX1(), srcY1,
                region.dstX0(), dstY0, region.dstX1(), dstY1,
                region.aspectMask(), region.linearFilter());
    }

    private BlitTransfer blitTransfer(VkCommandBuffer cmd, MemoryStack stack, FramebufferImage source,
                                      FramebufferImage destination, BlitRegion region, int requestedAspects,
                                      boolean forceBlit) {
        if (source == null || destination == null || source.handle() == destination.handle()) {
            return null;
        }
        int aspects = requestedAspects & vkAspects(region.aspectMask()) & source.aspects() & destination.aspects();
        int sourceLayout = restingLayout(cmd, source);
        if (aspects == 0 || sourceLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
            return null;
        }
        boolean color = aspects == VK10.VK_IMAGE_ASPECT_COLOR_BIT;
        boolean sameFormat = source.format() == destination.format();
        if (!color && !sameFormat) {
            return null; // Vulkan requires identical depth/stencil formats.
        }
        int srcFeatures = formatFeatures(stack, source.format());
        int dstFeatures = sameFormat ? srcFeatures : formatFeatures(stack, destination.format());
        if ((srcFeatures & VK11.VK_FORMAT_FEATURE_TRANSFER_SRC_BIT) == 0
                || (dstFeatures & VK11.VK_FORMAT_FEATURE_TRANSFER_DST_BIT) == 0) {
            return null;
        }
        boolean copy = !forceBlit && sameFormat && region.srcX1() - region.srcX0() == region.dstX1() - region.dstX0()
                && region.srcY1() - region.srcY0() == region.dstY1() - region.dstY0();
        boolean linear = color && region.linearFilter();
        if (!copy && ((srcFeatures & VK10.VK_FORMAT_FEATURE_BLIT_SRC_BIT) == 0
                || (dstFeatures & VK10.VK_FORMAT_FEATURE_BLIT_DST_BIT) == 0
                || linear && (srcFeatures & VK10.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) == 0)) {
            return null;
        }
        return new BlitTransfer(source, destination, aspects, sourceLayout, restingLayout(cmd, destination), copy,
                linear ? VK10.VK_FILTER_LINEAR : VK10.VK_FILTER_NEAREST);
    }

    private int formatFeatures(MemoryStack stack, int format) {
        VkFormatProperties properties = VkFormatProperties.calloc(stack);
        VK10.vkGetPhysicalDeviceFormatProperties(this.context.physicalDevice(), format, properties);
        return properties.optimalTilingFeatures();
    }

    private static void recordBlitTransfer(VkCommandBuffer cmd, MemoryStack stack,
                                           BlitTransfer transfer, BlitRegion region) {
        if (transfer == null) {
            return;
        }
        int srcLayout = VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        int dstLayout = VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        FramebufferImage source = transfer.source();
        FramebufferImage destination = transfer.destination();
        transition(cmd, stack, source, transfer.sourceLayout(), srcLayout);
        transition(cmd, stack, destination, transfer.destinationLayout(), dstLayout);
        for (int aspects = transfer.aspects(); aspects != 0; aspects &= aspects - 1) {
            int aspect = Integer.lowestOneBit(aspects);
            if (transfer.copy()) {
                VkImageCopy.Buffer copies = VkImageCopy.calloc(1, stack);
                VkImageCopy copy = copies.get(0);
                copy.srcSubresource().set(aspect, 0, 0, 1);
                copy.dstSubresource().set(aspect, 0, 0, 1);
                copy.srcOffset().set(Math.min(region.srcX0(), region.srcX1()), Math.min(region.srcY0(), region.srcY1()), 0);
                copy.dstOffset().set(Math.min(region.dstX0(), region.dstX1()), Math.min(region.dstY0(), region.dstY1()), 0);
                copy.extent().set(Math.abs(region.srcX1() - region.srcX0()), Math.abs(region.srcY1() - region.srcY0()), 1);
                VK10.vkCmdCopyImage(cmd, source.handle(), srcLayout, destination.handle(), dstLayout, copies);
            } else {
                VkImageBlit.Buffer blits = VkImageBlit.calloc(1, stack);
                VkImageBlit blit = blits.get(0);
                blit.srcSubresource().set(aspect, 0, 0, 1);
                blit.dstSubresource().set(aspect, 0, 0, 1);
                blit.srcOffsets(0).set(region.srcX0(), region.srcY0(), 0);
                blit.srcOffsets(1).set(region.srcX1(), region.srcY1(), 1);
                blit.dstOffsets(0).set(region.dstX0(), region.dstY0(), 0);
                blit.dstOffsets(1).set(region.dstX1(), region.dstY1(), 1);
                VK10.vkCmdBlitImage(cmd, source.handle(), srcLayout, destination.handle(), dstLayout,
                        blits, transfer.filter());
            }
        }
        transition(cmd, stack, source, srcLayout, transfer.sourceLayout());
        transition(cmd, stack, destination, dstLayout, transfer.destinationLayout() == VK_IMAGE_LAYOUT_UNDEFINED
                ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL : transfer.destinationLayout());
    }

    private static ActiveRenderTargets.RenderTargetView targetView(long view, int format) {
        return new ActiveRenderTargets.RenderTargetView(view, format, ActiveRenderTargets.LoadOp.LOAD,
                ActiveRenderTargets.StoreOp.STORE);
    }

    /** The most colour points a guest framebuffer can carry here (the translator's output cap). */
    private static final int MAX_COLOR_POINTS = 8;

    /**
     * The view a discarded output location renders into: no image and no format, which is
     * how dynamic rendering names a location with no attachment - the fragment output is
     * dropped by construction, never rerouted to another point.
     */
    private static final ActiveRenderTargets.RenderTargetView NO_ATTACHMENT =
            new ActiveRenderTargets.RenderTargetView(VK_NULL_HANDLE, VK10.VK_FORMAT_UNDEFINED,
                    ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);

    /**
     * Whether every entry of {@code routing} lands somewhere real: an entry is either a
     * discard (-1) or the index of a point of {@code points} that carries an image. A
     * routing longer than the point cap is unsatisfied as a whole.
     */
    static boolean routingSatisfied(ActiveRenderTargets points, int[] routing) {
        if (routing.length > MAX_COLOR_POINTS) {
            return false;
        }
        for (int point : routing) {
            if (point < -1 || point >= points.colorAttachments().size()) {
                return false;
            }
            if (point >= 0 && points.colorAttachments().get(point).imageViewHandle() == VK_NULL_HANDLE) {
                return false;
            }
        }
        return true;
    }

    /**
     * The targets one draw (or clear) on a guest framebuffer renders into: one entry per
     * routing slot, in output-location order - the named point's view, or
     * {@link #NO_ATTACHMENT} where the routing discards the output. The caller has
     * already established {@link #routingSatisfied} for the routing.
     */
    static ActiveRenderTargets routedTargets(ActiveRenderTargets points, int[] routing) {
        List<ActiveRenderTargets.RenderTargetView> colors = new ArrayList<>(routing.length);
        for (int point : routing) {
            colors.add(point < 0 ? NO_ATTACHMENT : points.colorAttachments().get(point));
        }
        return new ActiveRenderTargets(colors, points.depthAttachment(), points.width(), points.height());
    }

    /**
     * The targets a guest framebuffer's draws and clears render into, or null when its
     * draw-buffer routing names a point it does not supply. A framebuffer with no colour
     * points at all keeps its recorded targets untouched: every colour output is
     * discarded there whatever the routing says, which is the depth-only seat.
     */
    private static ActiveRenderTargets effectiveTargets(FboRec fbo) {
        if (fbo.targets.colorAttachments().isEmpty()) {
            return fbo.targets;
        }
        return routingSatisfied(fbo.targets, fbo.drawRouting)
                ? routedTargets(fbo.targets, fbo.drawRouting) : null;
    }

    private int attachmentFormat(int glFormat) {
        return switch (glFormat) {
            case 0x81A5 -> depthFormatOr(VK10.VK_FORMAT_D16_UNORM, VK_FORMAT_D32_SFLOAT);
            case 0x81A6 -> depthFormatOr(VK10.VK_FORMAT_X8_D24_UNORM_PACK32, VK_FORMAT_D32_SFLOAT);
            case 0x1902, 0x81A7, 0x8CAC -> VK_FORMAT_D32_SFLOAT; // GL_DEPTH_COMPONENT, 32, 32F
            case 0x84F9, 0x88F0 -> depthFormatOr(VK10.VK_FORMAT_D24_UNORM_S8_UINT, VK10.VK_FORMAT_D32_SFLOAT_S8_UINT);
            case 0x8CAD -> VK10.VK_FORMAT_D32_SFLOAT_S8_UINT; // GL_DEPTH32F_STENCIL8
            default -> VK_FORMAT_R8G8B8A8_UNORM;
        };
    }

    private int depthFormatOr(int preferred, int fallback) {
        int needed = VK10.VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT | VK10.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT
                | VK11.VK_FORMAT_FEATURE_TRANSFER_SRC_BIT | VK11.VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return (formatFeatures(stack, preferred) & needed) == needed ? preferred : fallback;
        }
    }

    private static int depthAspects(int format) {
        return switch (format) {
            case VK10.VK_FORMAT_D16_UNORM_S8_UINT, VK10.VK_FORMAT_D24_UNORM_S8_UINT,
                    VK10.VK_FORMAT_D32_SFLOAT_S8_UINT -> VK10.VK_IMAGE_ASPECT_DEPTH_BIT | VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
            default -> VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
        };
    }

    private static boolean hasStencil(FramebufferImage image) {
        return image != null && (image.aspects() & VK10.VK_IMAGE_ASPECT_STENCIL_BIT) != 0;
    }

    private VulkanGlTexture resolveExternalColorAttachment(int glTextureId) {
        VulkanGlTexture ext = this.textures.existingExternal(glTextureId);
        if ((!VulkanDescriptorWrites.facet$isLive(ext) || !ext.isExternal())
                && DirectGlFrameBridge.hasFramebufferColorTexturePublisher()) {
            VkCommandBuffer openCmd = DirectGlFrameBridge.commandBuffer();
            if (openCmd != null) {
                closeOpenMainRendering(openCmd);
            }
            DirectGlFrameBridge.publishFramebufferColorTexture(glTextureId);
            ext = this.textures.existingExternal(glTextureId);
        }
        return VulkanDescriptorWrites.facet$isLive(ext) && ext.isExternal() && !ext.isDepthExternal() ? ext : null;
    }

    private boolean refreshStaleExternalAttachments(FboRec fbo) {
        int width = fbo.targets.width();
        int height = fbo.targets.height();
        List<ActiveRenderTargets.RenderTargetView> updatedViews = new ArrayList<>(fbo.colorImages.length);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int point = 0; point < fbo.colorImages.length; point++) {
                FramebufferImage current = fbo.colorImages[point];
                if (current == null) {
                    updatedViews.add(NO_ATTACHMENT);
                    continue;
                }
                if (current.externalTexture() == null) {
                    updatedViews.add(fbo.targets.colorAttachments().get(point));
                    continue;
                }
                VulkanGlTexture live = resolveExternalColorAttachment(current.externalGlTextureId());
                if (live == null || live.width() < width || live.height() < height) {
                    return false;
                }
                if (live == current.externalTexture()) {
                    updatedViews.add(fbo.targets.colorAttachments().get(point));
                    continue;
                }
                int format = live.format();
                long newView = attachmentView(stack, live.image(), format, VK10.VK_IMAGE_ASPECT_COLOR_BIT);
                long oldView = fbo.colorViews[point];
                if (oldView != VK_NULL_HANDLE) {
                    final long handle = oldView;
                    VulkanRetireQueue.retire(this.device.address(),
                            () -> VK10.vkDestroyImageView(this.device, handle, null));
                }
                fbo.colorImages[point] = new FramebufferImage(live.image(), format,
                        VK10.VK_IMAGE_ASPECT_COLOR_BIT, live.samplingLayout(), live, current.externalGlTextureId());
                fbo.colorViews[point] = newView;
                updatedViews.add(targetView(newView, format));
            }
        }
        if (fbo.colorImages.length > 0) {
            fbo.color = fbo.colorImages[0];
            fbo.colorView = fbo.colorViews[0];
        }
        fbo.targets = new ActiveRenderTargets(updatedViews, fbo.targets.depthAttachment(), width, height);
        return true;
    }

    /**
     * Transitions any external sampled images (such as {@code mainFBO} or a chain-pair FBO) into
     * their declared sampling layout ahead of a draw or dispatch (#1560). Returns the external
     * texture standing for {@code main.colorImage()} when it was transitioned, so the caller can
     * hand it back to {@code main.colorLayout()} once rendering finishes.
     */
    private VulkanGlTexture prepareExternalSamplers(VkCommandBuffer cmd, ResolvedSampler[] samplers,
                                                    DirectGlFrameBridge.MainImages main) {
        if (samplers == null) {
            return null;
        }
        VulkanGlTexture mainSampled = null;
        for (ResolvedSampler sampler : samplers) {
            if (sampler == null || sampler.externalTexture() == null) {
                continue;
            }
            VulkanGlTexture ext = sampler.externalTexture();
            if (VulkanGlTexture.foreignTransitionFrom(cmd.address(), sampler.image(), sampler.imageLayout()) != -1) {
                closeOpenMainRendering(cmd);
                ext.ensureSampledLayout(cmd);
                if (main != null && sampler.image() == main.colorImage()) {
                    mainSampled = ext;
                }
            }
        }
        return mainSampled;
    }

    private record FramebufferImage(long handle, int format, int aspects, int layout,
                                    VulkanGlTexture externalTexture, int externalGlTextureId) {
        FramebufferImage(long handle, int format, int aspects, int layout) {
            this(handle, format, aspects, layout, null, 0);
        }
    }

    private static int restingLayout(VkCommandBuffer cmd, FramebufferImage image) {
        if (image == null) {
            return VK_IMAGE_LAYOUT_UNDEFINED;
        }
        // Slab attachments use the registry's submission-aware layout record, including their first UNDEFINED use.
        return image.layout() == VK_IMAGE_LAYOUT_UNDEFINED
                ? VulkanGlTexture.recordingLayoutOf(cmd.address(), image.handle()) : image.layout();
    }

    /** Slab-backed depth attachment. The sampled view selects the depth aspect alone. */
    private record AttachmentImage(long image, long view, long sampleView, TransientAttachmentSlab.Allocation allocation) {
    }

    private void retireAttachment(AttachmentImage attachment) {
        VulkanRetireQueue.retire(this.device.address(), () -> {
            if (attachment.sampleView() != attachment.view()) {
                VK10.vkDestroyImageView(this.device, attachment.sampleView(), null);
            }
            VK10.vkDestroyImageView(this.device, attachment.view(), null);
            VK10.vkDestroyImage(this.device, attachment.image(), null);
            this.attachmentSlab.release(attachment.allocation());
        });
    }

    private long attachmentView(MemoryStack stack, long image, int format, int aspects) {
        VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                .image(image).viewType(VK10.VK_IMAGE_VIEW_TYPE_2D).format(format);
        viewInfo.subresourceRange().set(aspects, 0, 1, 0, 1);
        LongBuffer view = stack.longs(0);
        check(VK10.vkCreateImageView(this.device, viewInfo, null, view), "vkCreateImageView(converter fbo)");
        return view.get(0);
    }

    private AttachmentImage createAttachmentImage(int width, int height, int format, int usage, int aspects) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(VK10.VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(1).arrayLayers(1)
                    .samples(VK10.VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK10.VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(width, height, 1);
            LongBuffer handle = stack.longs(0);
            check(VK10.vkCreateImage(this.device, imageInfo, null, handle), "vkCreateImage(converter fbo)");
            long image = handle.get(0);
            long view = VK_NULL_HANDLE;
            TransientAttachmentSlab.Allocation allocation = null;
            try {
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                VK10.vkGetImageMemoryRequirements(this.device, image, requirements);
                allocation = this.attachmentSlab.acquire(requirements.size(), requirements.alignment());
                check(VK10.vkBindImageMemory(this.device, image, allocation.memory(), allocation.offset()),
                        "vkBindImageMemory(converter fbo)");
                view = attachmentView(stack, image, format, aspects);
                long sampleView = (aspects & VK10.VK_IMAGE_ASPECT_STENCIL_BIT) != 0
                        ? attachmentView(stack, image, format, VK10.VK_IMAGE_ASPECT_DEPTH_BIT) : view;
                return new AttachmentImage(image, view, sampleView, allocation);
            } catch (RuntimeException | Error failure) {
                VK10.vkDestroyImageView(this.device, view, null);
                VK10.vkDestroyImage(this.device, image, null);
                if (allocation != null) {
                    this.attachmentSlab.release(allocation);
                }
                throw failure;
            }
        }
    }

    // -- shader ops -------------------------------------------------------------------

    private final ShaderOps shaderOps = new ShaderOps() {
        @Override
        public void uploadUniforms(long programHandle, MemorySegment values) {
            stageUniforms(programHandle, values);
        }

        @Override
        public void registerProgramAttribs(long programHandle, AttribDesc[] attribs) {
            ProgramRec rec = VulkanDirectGlSink.this.programs.get(programHandle);
            if (rec != null) {
                rec.attribs = attribs == null ? new AttribDesc[0] : attribs.clone();
                rec.vertexLayoutHash = layoutHashOf(rec.attribs);
            }
        }

        @Override
        public void registerProgramResources(long programHandle, int samplerCount, int fragmentOutputs) {
            ProgramRec rec = VulkanDirectGlSink.this.programs.get(programHandle);
            if (rec != null) {
                rec.samplerCount = samplerCount;
                rec.fragmentOutputs = fragmentOutputs;
            }
        }

        @Override
        public void registerProgramSamplers(long programHandle, TextureDim[] samplerDims) {
            ProgramRec rec = VulkanDirectGlSink.this.programs.get(programHandle);
            if (rec != null) {
                rec.samplerDims = samplerDims == null ? null : samplerDims.clone();
            }
        }

        @Override
        public void setProgramSamplerTextures(long programHandle, long[] textures) {
            ProgramRec rec = VulkanDirectGlSink.this.programs.get(programHandle);
            if (rec != null && textures.length == rec.samplerCount) rec.samplerTextures = textures;
        }

        @Override
        public void registerProgramBlocks(long programHandle, BlockDesc[] blocks) {
            ProgramRec rec = VulkanDirectGlSink.this.programs.get(programHandle);
            if (rec != null) {
                rec.blocks = blocks == null ? new BlockDesc[0] : blocks.clone();
                rec.blockPlan = DirectGlBlockPlan.plan(rec.blocks);
                rec.blockBuffers = null;
                rec.programLayout = VK_NULL_HANDLE;
            }
        }

        @Override
        public void setProgramBlockBuffers(long programHandle, BlockBufferDesc[] buffers) {
            ProgramRec rec = VulkanDirectGlSink.this.programs.get(programHandle);
            if (rec != null && buffers != null && buffers.length == rec.blocks.length && rec.blocks.length > 0) {
                rec.blockBuffers = buffers.clone();
            }
        }

        @Override
        public long createProgram(SpirvModuleBundle bundle) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.SHADER);
            if (bundle.hasGeometry()
                    && !VulkanDirectGlSink.this.context.geometryShaderSupported()) {
                // The ground-truth gate, on this device's own reported fact:
                // the compiler refuses geometry programs against the published
                // capabilities, and this check keeps a geometry stage from ever
                // reaching pipeline creation on a device that did not enable
                // the feature, whatever path the bundle arrived by. The throw
                // is the store's counted PIPELINE_FAILED refusal at link time.
                throw new IllegalStateException(
                        "geometry shader stage unsupported: this device reports no geometryShader feature");
            }
            ProgramRec rec = new ProgramRec();
            rec.vertexWordsHash = spirvWordsHash(bundle.vertexWords());
            rec.vertexWordCount = bundle.vertexWords() == null ? 0 : bundle.vertexWords().length;
            rec.fragmentWordsHash = spirvWordsHash(bundle.fragmentWords());
            rec.fragmentWordCount = bundle.fragmentWords() == null ? 0 : bundle.fragmentWords().length;
            rec.vertexWords = bundle.vertexWords() == null ? null : bundle.vertexWords().clone();
            rec.fragmentWords = bundle.fragmentWords() == null ? null : bundle.fragmentWords().clone();
            rec.vertexModule = createShaderModule(bundle.vertexWords());
            try {
                rec.fragmentModule = createShaderModule(bundle.fragmentWords());
                if (bundle.hasGeometry()) {
                    rec.geometryModule = createShaderModule(bundle.geometryWords());
                }
            } catch (RuntimeException | LinkageError failure) {
                VK10.vkDestroyShaderModule(VulkanDirectGlSink.this.device, rec.vertexModule, null);
                if (rec.fragmentModule != VK_NULL_HANDLE) {
                    VK10.vkDestroyShaderModule(VulkanDirectGlSink.this.device, rec.fragmentModule, null);
                }
                throw failure;
            }
            long handle = VulkanDirectGlSink.this.nextProgramHandle++;
            VulkanDirectGlSink.this.programs.put(handle, rec);
            return handle;
        }

        @Override
        public ComputeProgramHandle createComputeProgram(SpirvModuleBundle bundle) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.SHADER);
            if (!bundle.hasCompute()) {
                throw new IllegalStateException("a compute program needs a bundle with a compute module");
            }
            ProgramRec rec = new ProgramRec();
            // The compute module rides the vertex module field: it is the record's one
            // stage module a compute program has, and the destroy paths already free it.
            // The pipeline itself is built at first dispatch (see ensureComputePipeline):
            // the program's blocks are registered after this call, and the pipeline's
            // layout must be the one that registration settles.
            rec.vertexModule = createShaderModule(bundle.computeWords());
            long handle = VulkanDirectGlSink.this.nextProgramHandle++;
            VulkanDirectGlSink.this.programs.put(handle, rec);
            return new ComputeProgramHandle(handle);
        }

        @Override
        public void destroyProgram(long programHandle) {
            BackendCallCounters.noteLane3SinkCall(BackendCallCounters.Lane3Op.SHADER);
            ProgramRec rec = VulkanDirectGlSink.this.programs.remove(programHandle);
            if (rec == null) {
                return;
            }
            for (UniformSet set : rec.uniformSets) {
                if (set != null) {
                    VulkanDirectGlSink.this.retireUniformSet(set);
                }
            }
            for (ProgramSetSlotCache cache : rec.programSetCaches) {
                if (cache != null) {
                    cache.drainAll(VulkanDirectGlSink.this::retireProgramSet);
                }
            }
            // Nothing here is destroyed on the spot (R4-15): a submission recorded earlier in
            // this frame can still name the modules and pipelines (VUID-vkDestroyPipeline-
            // pipeline-00765), so the destroys run in the retire cleanup, once the submission
            // sequence that could name them has completed - the descriptor-set frees' contract.
            long vertexModule = rec.vertexModule;
            long fragmentModule = rec.fragmentModule;
            long geometryModule = rec.geometryModule;
            long computePipeline = rec.computePipeline;
            VulkanDirectGlSink.this.context.facet$retireCleanup("Lane 3 program destroy", () -> {
                VkDevice device = VulkanDirectGlSink.this.device;
                if (vertexModule != VK_NULL_HANDLE) VK10.vkDestroyShaderModule(device, vertexModule, null);
                if (fragmentModule != VK_NULL_HANDLE) VK10.vkDestroyShaderModule(device, fragmentModule, null);
                if (geometryModule != VK_NULL_HANDLE) VK10.vkDestroyShaderModule(device, geometryModule, null);
                if (computePipeline != VK_NULL_HANDLE) VK10.vkDestroyPipeline(device, computePipeline, null);
            });
            // The graphics pipelines this program baked stay in the cache keyed by its handle
            // (PipelineKey.state.programHandle): evict and retire them here, or they leak.
            var cacheIt = VulkanDirectGlSink.this.pipelineCache.entrySet().iterator();
            while (cacheIt.hasNext()) {
                var entry = cacheIt.next();
                if (entry.getKey().state().programHandle() != programHandle) {
                    continue;
                }
                cacheIt.remove();
                long pipeline = entry.getValue();
                VulkanDirectGlSink.this.context.facet$retireCleanup("Lane 3 program pipeline destroy",
                        () -> VK10.vkDestroyPipeline(VulkanDirectGlSink.this.device, pipeline, null));
            }
        }
    };

    @Override
    public ShaderOps shaderOps() {
        return this.shaderOps;
    }

    private void destroyShaderResourcesIdle() {
        for (long sampler : this.samplerCache.values()) VK10.vkDestroySampler(this.device, sampler, null);
        this.samplerCache.clear();
        for (long pipeline : this.pipelineCache.values()) VK10.vkDestroyPipeline(this.device, pipeline, null);
        this.pipelineCache.clear();
        for (ProgramRec program : this.programs.values()) {
            if (program.computePipeline != VK_NULL_HANDLE) VK10.vkDestroyPipeline(this.device, program.computePipeline, null);
            if (program.vertexModule != VK_NULL_HANDLE) VK10.vkDestroyShaderModule(this.device, program.vertexModule, null);
            if (program.fragmentModule != VK_NULL_HANDLE) VK10.vkDestroyShaderModule(this.device, program.fragmentModule, null);
            if (program.geometryModule != VK_NULL_HANDLE) VK10.vkDestroyShaderModule(this.device, program.geometryModule, null);
        }
        this.programs.clear();
        for (long pool : this.samplerPools) VK10.vkDestroyDescriptorPool(this.device, pool, null);
        this.samplerPools.clear();
        this.samplerPoolUsed.clear();
        this.samplerSetCache.clear();
        for (long pool : this.programSetPools) VK10.vkDestroyDescriptorPool(this.device, pool, null);
        this.programSetPools.clear();
        this.programSetPoolUsed.clear();
        for (long pool : this.descriptorPools) VK10.vkDestroyDescriptorPool(this.device, pool, null);
        this.descriptorPools.clear();
        for (BlockLayout layout : this.blockLayouts.values()) {
            VK10.vkDestroyPipelineLayout(this.device, layout.pipelineLayout(), null);
            VK10.vkDestroyDescriptorSetLayout(this.device, layout.setLayout(), null);
        }
        this.blockLayouts.clear();
        if (this.dummyBuffer != null) {
            this.dummyBuffer.delete();
            this.dummyBuffer = null;
        }
        if (this.zeroTextureScratch != null) {
            MemoryUtil.memFree(this.zeroTextureScratch);
            this.zeroTextureScratch = null;
        }
        if (this.pipelineLayout != VK_NULL_HANDLE) VK10.vkDestroyPipelineLayout(this.device, this.pipelineLayout, null);
        if (this.samplerSetLayout != VK_NULL_HANDLE) VK10.vkDestroyDescriptorSetLayout(this.device, this.samplerSetLayout, null);
        if (this.uniformSetLayout != VK_NULL_HANDLE) VK10.vkDestroyDescriptorSetLayout(this.device, this.uniformSetLayout, null);
    }

    private long createShaderModule(int[] words) {
        // The compiled SPIR-V is input-sized with no bound, so the code buffer lives on the heap:
        // the thread MemoryStack is 64 KiB and a large module copied onto it overflows the frame
        // (the crash class S5-b hit on the pack path). The small create-info structs stay on the
        // stack, as in VulkanModProgramPipeline's heap-shaped equivalent of this same work.
        ByteBuffer code = MemoryUtil.memAlloc(words.length * Integer.BYTES);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int word : words) {
                code.putInt(word);
            }
            code.flip();
            VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType$Default().pCode(code);
            LongBuffer module = stack.longs(0);
            check(VK10.vkCreateShaderModule(this.device, moduleInfo, null, module),
                    "vkCreateShaderModule(converter)");
            return module.get(0);
        } finally {
            MemoryUtil.memFree(code);
        }
    }

    private void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with Vulkan result " + result);
        }
    }

    // -- records ------------------------------------------------------------------------

    /**
     * Per-frame sampler descriptor set cache (DS-2 / q-0169): within a single frame
     * recording, image views and samplers stay alive until retire cleanup after submission,
     * so draws sharing the exact same (imageView, sampler, imageLayout) tuple reuse one
     * descriptor set instead of allocating, updating, and registering a retire lambda on
     * every draw. Advancing to a new frame generation clears the cache immediately so no
     * set is ever reused after its frame's retire cleanup frees it.
     */
    static final class SamplerSetFrameCache {
        private final int maxEntries;
        private final Map<SamplerSetKey, Long> sets = new HashMap<>();
        private final SamplerSetKey lookup = new SamplerSetKey(MAX_SAMPLERS);
        private long generation;

        SamplerSetFrameCache(int maxEntries) {
            this.maxEntries = maxEntries;
        }

        long find(long frameGeneration, ResolvedSampler[] textures) {
            if (frameGeneration == 0L || textures == null || textures.length == 0 || textures.length > MAX_SAMPLERS) {
                return VK_NULL_HANDLE;
            }
            if (frameGeneration != this.generation) {
                this.sets.clear();
                this.generation = frameGeneration;
                return VK_NULL_HANDLE;
            }
            if (this.sets.isEmpty()) {
                return VK_NULL_HANDLE;
            }
            this.lookup.set(textures);
            Long hit = this.sets.get(this.lookup);
            return hit == null ? VK_NULL_HANDLE : hit;
        }

        void put(long frameGeneration, ResolvedSampler[] textures, long set) {
            if (frameGeneration == 0L || set == VK_NULL_HANDLE
                    || textures == null || textures.length == 0 || textures.length > MAX_SAMPLERS) {
                return;
            }
            if (frameGeneration != this.generation) {
                this.sets.clear();
                this.generation = frameGeneration;
            }
            if (this.sets.size() >= this.maxEntries) {
                return;
            }
            this.sets.put(SamplerSetKey.copyOf(textures), set);
        }

        void clear() {
            this.sets.clear();
            this.generation = 0L;
        }

        int size() {
            return this.sets.size();
        }
    }

    private static final class SamplerSetKey {
        private int count;
        private final long[] imageViews;
        private final long[] samplers;
        private final int[] layouts;
        private int hash;

        SamplerSetKey(int capacity) {
            this.imageViews = new long[capacity];
            this.samplers = new long[capacity];
            this.layouts = new int[capacity];
        }

        private SamplerSetKey(int count, long[] imageViews, long[] samplers, int[] layouts, int hash) {
            this.count = count;
            this.imageViews = imageViews;
            this.samplers = samplers;
            this.layouts = layouts;
            this.hash = hash;
        }

        void set(ResolvedSampler[] textures) {
            int n = textures.length;
            this.count = n;
            int h = n;
            for (int i = 0; i < n; i++) {
                ResolvedSampler t = textures[i];
                long view = t.imageView();
                long sampler = t.sampler();
                int layout = t.imageLayout();
                this.imageViews[i] = view;
                this.samplers[i] = sampler;
                this.layouts[i] = layout;
                h = 31 * h + Long.hashCode(view);
                h = 31 * h + Long.hashCode(sampler);
                h = 31 * h + layout;
            }
            this.hash = h;
        }

        static SamplerSetKey copyOf(ResolvedSampler[] textures) {
            int n = textures.length;
            long[] views = new long[n];
            long[] samplers = new long[n];
            int[] layouts = new int[n];
            int h = n;
            for (int i = 0; i < n; i++) {
                ResolvedSampler t = textures[i];
                long view = t.imageView();
                long sampler = t.sampler();
                int layout = t.imageLayout();
                views[i] = view;
                samplers[i] = sampler;
                layouts[i] = layout;
                h = 31 * h + Long.hashCode(view);
                h = 31 * h + Long.hashCode(sampler);
                h = 31 * h + layout;
            }
            return new SamplerSetKey(n, views, samplers, layouts, h);
        }

        @Override
        public int hashCode() {
            return this.hash;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof SamplerSetKey other) || this.hash != other.hash || this.count != other.count) {
                return false;
            }
            for (int i = 0; i < this.count; i++) {
                if (this.imageViews[i] != other.imageViews[i]
                        || this.samplers[i] != other.samplers[i]
                        || this.layouts[i] != other.layouts[i]) {
                    return false;
                }
            }
            return true;
        }
    }

    static final class BufferRec {
        /** Slab-backed, persistently mapped; owns no device memory of its own. */
        VulkanHostBuffer buffer;
        long size;
        /** True for converter stream buffers, false for guest buffers (provenance only). */
        boolean stream;
        /** True once any cached program descriptor set references this buffer. */
        boolean referencedByProgramSets;
        /** Capture-hold pins: a destroy while pinned is deferred to the last release. */
        final HoldPin hold = new HoldPin();
    }

    /**
     * One cached set-0 descriptor for a block-bearing program in a single frame slot.
     * Reused across draws whose uniform ring buffer/range and resolved block buffers
     * match exactly, so steady-state draws avoid per-draw vkAllocateDescriptorSets,
     * vkUpdateDescriptorSets, List.copyOf, and retire lambda allocations (DS-1 / q-0168).
     */
    static final class CachedProgramSet {
        final long set;
        final long pool;
        final long uniformBuffer;
        final int uniformRange;
        final BufferRec[] guests;
        final long[] vkBuffers;
        final long[] offsets;
        final long[] ranges;
        final List<BufferRec> referenced;

        private CachedProgramSet(long set, long pool, long uniformBuffer, int uniformRange,
                                 BufferRec[] guests, long[] vkBuffers, long[] offsets, long[] ranges,
                                 List<BufferRec> referenced) {
            this.set = set;
            this.pool = pool;
            this.uniformBuffer = uniformBuffer;
            this.uniformRange = uniformRange;
            this.guests = guests;
            this.vkBuffers = vkBuffers;
            this.offsets = offsets;
            this.ranges = ranges;
            this.referenced = referenced;
        }

        static CachedProgramSet create(long set, long pool, long uniformBuffer, int uniformRange,
                                       int blockCount, BufferRec[] scratchGuests, long[] scratchBuffers,
                                       long[] scratchOffsets, long[] scratchRanges) {
            BufferRec[] guests = new BufferRec[blockCount];
            long[] vkBuffers = new long[blockCount];
            long[] offsets = new long[blockCount];
            long[] ranges = new long[blockCount];
            int refCount = 0;
            for (int i = 0; i < blockCount; i++) {
                BufferRec g = scratchGuests[i];
                guests[i] = g;
                vkBuffers[i] = scratchBuffers[i];
                offsets[i] = scratchOffsets[i];
                ranges[i] = scratchRanges[i];
                if (g != null) {
                    g.referencedByProgramSets = true;
                    refCount++;
                }
            }
            List<BufferRec> referenced;
            if (refCount == 0) {
                referenced = List.of();
            } else if (refCount == 1) {
                BufferRec single = null;
                for (BufferRec g : guests) {
                    if (g != null) {
                        single = g;
                        break;
                    }
                }
                referenced = List.of(single);
            } else {
                BufferRec[] refs = new BufferRec[refCount];
                int idx = 0;
                for (BufferRec g : guests) {
                    if (g != null) {
                        refs[idx++] = g;
                    }
                }
                referenced = List.of(refs);
            }
            return new CachedProgramSet(set, pool, uniformBuffer, uniformRange,
                    guests, vkBuffers, offsets, ranges, referenced);
        }

        boolean matches(long uniformBuffer, int uniformRange, int blockCount,
                        BufferRec[] scratchGuests, long[] scratchBuffers,
                        long[] scratchOffsets, long[] scratchRanges) {
            if (this.uniformBuffer != uniformBuffer || this.uniformRange != uniformRange
                    || this.guests.length != blockCount) {
                return false;
            }
            for (int i = 0; i < blockCount; i++) {
                if (this.guests[i] != scratchGuests[i]
                        || this.vkBuffers[i] != scratchBuffers[i]
                        || this.offsets[i] != scratchOffsets[i]
                        || this.ranges[i] != scratchRanges[i]) {
                    return false;
                }
            }
            return true;
        }

        boolean references(BufferRec target) {
            for (BufferRec g : this.guests) {
                if (g == target) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Bounded MRU cache of {@link CachedProgramSet}s for one (program, frame slot).
     * Zero-allocation on hit; evicts the least-recently-used entry on overflow so the
     * caller can retire it through {@code facet$retireCleanup}.
     */
    static final class ProgramSetSlotCache {
        private final CachedProgramSet[] entries;
        private int size;

        ProgramSetSlotCache(int capacity) {
            this.entries = new CachedProgramSet[capacity];
        }

        CachedProgramSet find(long uniformBuffer, int uniformRange, int blockCount,
                              BufferRec[] scratchGuests, long[] scratchBuffers,
                              long[] scratchOffsets, long[] scratchRanges) {
            for (int i = 0; i < this.size; i++) {
                CachedProgramSet entry = this.entries[i];
                if (entry.matches(uniformBuffer, uniformRange, blockCount,
                        scratchGuests, scratchBuffers, scratchOffsets, scratchRanges)) {
                    if (i > 0) {
                        System.arraycopy(this.entries, 0, this.entries, 1, i);
                        this.entries[0] = entry;
                    }
                    return entry;
                }
            }
            return null;
        }

        CachedProgramSet put(CachedProgramSet entry) {
            CachedProgramSet evicted = null;
            int shiftCount;
            if (this.size == this.entries.length) {
                evicted = this.entries[this.size - 1];
                shiftCount = this.size - 1;
            } else {
                shiftCount = this.size;
                this.size++;
            }
            if (shiftCount > 0) {
                System.arraycopy(this.entries, 0, this.entries, 1, shiftCount);
            }
            this.entries[0] = entry;
            return evicted;
        }

        void evictReferencing(BufferRec target, java.util.function.Consumer<CachedProgramSet> onEvict) {
            int write = 0;
            for (int i = 0; i < this.size; i++) {
                CachedProgramSet entry = this.entries[i];
                if (entry.references(target)) {
                    onEvict.accept(entry);
                } else {
                    this.entries[write++] = entry;
                }
            }
            for (int i = write; i < this.size; i++) {
                this.entries[i] = null;
            }
            this.size = write;
        }

        void drainAll(java.util.function.Consumer<CachedProgramSet> onEvict) {
            for (int i = 0; i < this.size; i++) {
                onEvict.accept(this.entries[i]);
                this.entries[i] = null;
            }
            this.size = 0;
        }

        int size() {
            return this.size;
        }
    }

    /**
     * The capture-hold lifetime pin on one buffer: while any pin is outstanding, a
     * destroy request is recorded instead of run, and the release that drops the
     * count to zero discharges it - exactly once. This is what guarantees a draw the
     * pack window held still names a live buffer when the settle emits it: both
     * killers of a held buffer (the assembler's stream replacement and the guest's
     * own delete) funnel through the one destroy seat that consults this pin.
     * Extracted as a value with no Vulkan state so the sequence is CPU-testable,
     * mirroring {@link VulkanHostBuffer.SupersededBuffers}.
     */
    static final class HoldPin {
        private int pins;
        private boolean destroyDeferred;

        /** Takes one pin: the buffer must outlive the caller's pending use. */
        void pin() {
            this.pins++;
        }

        /**
         * A destroy arrived.
         *
         * @return true when the destroy may run now; false when pins are
         *         outstanding and it is deferred to the last {@link #release()}
         */
        boolean destroyRequested() {
            if (this.pins > 0) {
                this.destroyDeferred = true;
                return false;
            }
            return true;
        }

        /**
         * Gives one pin back.
         *
         * @return true when this release discharges a deferred destroy, which the
         *         caller must run now (exactly once per deferred destroy)
         */
        boolean release() {
            if (this.pins > 0) {
                this.pins--;
            }
            if (this.pins == 0 && this.destroyDeferred) {
                this.destroyDeferred = false;
                return true;
            }
            return false;
        }

        int pins() {
            return this.pins;
        }

        boolean destroyDeferred() {
            return this.destroyDeferred;
        }
    }

    private static final class TextureRec {
        int width;
        int height;
        int format;
        AttachmentImage depth;
        /** The sink-held sampled image behind this id (1D/3D/BC), or null for a table/depth texture. */
        DirectGlSampledImage sampled;
        /** The guest's sampler parameters for a sampled image, as the store last pushed them. */
        SamplerParams samplerParams = SamplerParams.DEFAULT;
        /** The guest's GL_TEXTURE_MAX_LEVEL for a sampled image; -1 while it never set one. */
        int guestMaxLevel = -1;
    }

    private static final class FboRec {
        /** Every attachment point's view, in point order; a point with no image is a null-view entry. */
        ActiveRenderTargets targets;
        /** Point 0's image: the blit seat keeps naming the one image it copies. */
        FramebufferImage color;
        FramebufferImage depth;
        /** Point 0's view (also {@code colorViews[0]}); kept for the single-attachment seats. */
        long colorView;
        /** Every point's image, in point order; null where the point has no image. */
        FramebufferImage[] colorImages = new FramebufferImage[0];
        /** Every point's view, in point order; VK_NULL_HANDLE where the point has no image. */
        long[] colorViews = new long[0];
        /**
         * The current draw-buffer routing (see {@code FramebufferOps.setDrawBuffers}):
         * output location -> attachment point, -1 where the output is discarded. GL's
         * default for a fresh framebuffer - the single entry for point 0 - until the
         * executor pushes the guest's own.
         */
        int[] drawRouting = {0};

        /** Whether {@code image} is one of this framebuffer's own attachments, colour or depth. */
        boolean namesImage(long image) {
            for (FramebufferImage color : this.colorImages) {
                if (color != null && color.handle() == image) {
                    return true;
                }
            }
            return this.depth != null && this.depth.handle() == image;
        }

        boolean hasStaleExternalAttachment(VulkanTextureRegistry textures) {
            for (FramebufferImage color : this.colorImages) {
                if (color != null && color.externalTexture() != null
                        && textures.existingExternal(color.externalGlTextureId()) != color.externalTexture()) {
                    return true;
                }
            }
            return false;
        }
    }

    private static final class ProgramRec {
        long vertexModule;
        long fragmentModule;
        /** Stage 9 (q-facet-v040-1865): FNV-1a identity of the SPIR-V words each module was created from. */
        long vertexWordsHash;
        int vertexWordCount;
        long fragmentWordsHash;
        int fragmentWordCount;
        /** Stage 11 (q-facet-v040-1868): retained SPIR-V words for the extract-spirv dump. */
        int[] vertexWords;
        int[] fragmentWords;
        /** The geometry stage's module, or 0 when the program declares none. */
        long geometryModule;
        long computePipeline;
        /** Latched when the lazy compute pipeline build failed; the dispatch refuses. */
        boolean computePipelineFailed;
        AttribDesc[] attribs = new AttribDesc[0];
        long vertexLayoutHash = 0x9E3779B97F4A7C15L;
        byte[] uniforms;
        int samplerCount;
        long[] samplerTextures;
        /** The declared dimension of each sampler, in binding order; null entries are unguarded. */
        TextureDim[] samplerDims;
        int fragmentOutputs;
        final UniformSet[] uniformSets = new UniformSet[FrameSubmissionScheduler.FRAME_SLOTS];
        final ProgramSetSlotCache[] programSetCaches = new ProgramSetSlotCache[FrameSubmissionScheduler.FRAME_SLOTS];
        /** The program's named guest blocks, in the translator's table order. */
        BlockDesc[] blocks = new BlockDesc[0];
        /** The descriptor plan over {@link #blocks}; supported-empty for a block-free program. */
        DirectGlBlockPlan.Plan blockPlan = DirectGlBlockPlan.plan(null);
        /** The executor's per-draw resolved block buffers, in {@link #blocks} order. */
        BlockBufferDesc[] blockBuffers;
        /** Reusable per-draw resolved sampler scratch, sized to {@link #samplerCount} (prodwave26 candidate 6). */
        ResolvedSampler[] resolvedSamplersScratch;
        /** The program's own pipeline layout when it has blocks; the shared one otherwise. */
        long programLayout = VK_NULL_HANDLE;
    }
}
