package org.soutalab.facet.vulkan;

import static org.lwjgl.system.MemoryStack.stackPush;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_STENCIL_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_NOT_READY;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_TIMEOUT;
import static org.lwjgl.vulkan.VK10.vkAllocateMemory;
import static org.lwjgl.vulkan.VK10.vkCmdBlitImage;
import static org.lwjgl.vulkan.VK10.vkCmdClearAttachments;
import static org.lwjgl.vulkan.VK10.vkCmdClearColorImage;
import static org.lwjgl.vulkan.VK10.vkCmdClearDepthStencilImage;
import static org.lwjgl.vulkan.VK10.vkCmdCopyImage;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;
import static org.lwjgl.vulkan.VK10.vkCreateImage;
import static org.lwjgl.vulkan.VK10.vkCreateImageView;
import static org.lwjgl.vulkan.VK10.vkDestroyImage;
import static org.lwjgl.vulkan.VK10.vkDestroyImageView;
import static org.lwjgl.vulkan.VK10.vkGetImageMemoryRequirements;

import java.nio.LongBuffer;
import org.lwjgl.system.MemoryStack;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;
import org.soutalab.facet.vulkan.hal.PresentEngine;
import org.soutalab.facet.vulkan.hal.SlabAllocator;
import org.lwjgl.vulkan.VkClearColorValue;
import org.lwjgl.vulkan.VkClearDepthStencilValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;

/**
 * The frame image when no OpenGL context exists: the colour and depth images are created, not imported, and there
 * is no GL side to hand them to.
 * <p>
 * There is no semaphore pair to cycle (Stage 2 submit unification): the wait/done binary semaphores this
 * target used to signal at {@link #beginFrame()} and consume at {@link #endFrame()} synchronized the renderer
 * with itself on one queue, where submission order already gives the same ordering, so the pair - and the
 * signal-only and wait-only queue packets that carried it - were removed. {@code beginFrame} and
 * {@code endFrame} now only keep this class's own frame-open bookkeeping.
 * <p>
 * The images never leave our queue family: the acquire/release barriers still perform the layout transitions a
 * frame needs but carry no external-family transfer. The colour image rests in its render layout across the
 * whole bracket - the depth image has always done this, and the colour image joins it so the render layout's
 * tile compression (DCC/CCS) stays live on discrete GPUs.
 * <p>
 * Two independent pairs of images live beside the frame's own, one per stream of draws that is not addressed to
 * the main framebuffer - the split, and the measurement that forced it, are in the section comment on {@link Pair}.
 * Dynamic rendering attaches each pair's current color and depth views in the declared attachment layouts;
 * {@link #clearOffTarget} and {@link #clearChainPair} record the clears the game's own framebuffer would have
 * received, and {@link #offTargetSelfTest} and {@link #chainPairSelfTest} record a clear-and-barrier sequence the
 * validation layer can check end to end.
 */
public final class GllessFrameTarget implements FrameImageTarget {

    /**
     * The layout the frame's colour image renders in and rests in, across the whole frame bracket: the
     * attachment-optimal layout, not GENERAL. GENERAL disables tile compression (AMD DCC, Intel/NVIDIA CCS)
     * for every vendor, so at 4K the terrain passes and the immediate windows paid uncompressed bandwidth on
     * an image they load and store six-plus times a frame (the residual breakdown on PR #548). The depth
     * image below made this move already; the colour image's clears, copies and readbacks move it to their
     * transfer layouts and back, exactly as the depth side does. Chain-pair colour images keep their own
     * GENERAL home - they are published and sampled as GL textures, which is a different contract (see
     * {@link Pair}).
     */
    static final int COLOR_RENDER_LAYOUT = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    /**
     * Depth rests in the attachment layout, not GENERAL: on Intel gfx9 a writable GENERAL depth image has no HiZ
     * (no hierarchical depth culling, no fast depth clears), and nothing outside this renderer reads it - the GL-less
     * target is never handed to OpenGL. Clears and readbacks move it to their transfer layouts and back.
     */
    static final int DEPTH_RENDER_LAYOUT = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
    private static final int DEPTH_TRANSFER_LAYOUT = org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;

    /** What the game clears its own framebuffers to before drawing into them: transparent black, depth 1. */
    private static final float OFF_TARGET_CLEAR_RED = 0.0f;
    private static final float OFF_TARGET_CLEAR_GREEN = 0.0f;
    private static final float OFF_TARGET_CLEAR_BLUE = 0.0f;
    private static final float OFF_TARGET_CLEAR_ALPHA = 0.0f;
    private static final float OFF_TARGET_CLEAR_DEPTH = 1.0f;

    private final VulkanContext context;
    private final int width;
    private final int height;

    /** The masked clear form's pipelines for this target's context, created on first use; see {@link MaskedClearDraw}. */
    private MaskedClearDraw maskedClearDraw;

    /** {@return the masked clear form for this target's context}, creating it on first use. */
    MaskedClearDraw facet$maskedClearDraw() {
        if (this.maskedClearDraw == null) {
            this.maskedClearDraw = new MaskedClearDraw(this.context);
        }
        return this.maskedClearDraw;
    }
    /**
     * The format this target's frame colour image is allocated in, and its class (Stage 1 BGRA ignition,
     * QUEUE 404 rule R1 revised): {@code VK_FORMAT_R8G8B8A8_UNORM} on a classic surface, {@code
     * VK_FORMAT_B8G8R8A8_UNORM} when the frame followed a BGRA surface so its generations can be borrowed.
     * Fixed at construction - a target never changes format; a recreation builds a new target, and the
     * context's noted decision gives it the same format.
     */
    private final int colorFormat;
    private final TargetFormatClass frameFormatClass;

    private long colorImage;
    private SlabAllocator.SlabAllocation colorAllocation;
    private long colorView;
    private long depthImage;
    private SlabAllocator.SlabAllocation depthAllocation;
    private long depthView;
    /**
     * The depth image's attachment view (depth and stencil aspects) beside {@link #depthView}, the
     * sampling view (depth aspect alone): a stencil-bearing depth image needs both, because a sampled
     * descriptor may only name the depth aspect (VUID-VkDescriptorImageInfo-imageView-01976) while a
     * dynamic-rendering stencil attachment must name both (VUID-VkRenderingInfo-pStencilAttachment-06090).
     * The same handle as {@link #depthView} when the chosen format has no stencil.
     */
    private long depthStencilView;
    /**
     * The default-framebuffer pair: created by {@link #ensureOffTarget(int, int)} on first use, replaced when the
     * requested size changes, and released by {@link #delete()} like every other resource here. It is never handed
     * to GL and never leaves this queue family, so its only layout bookkeeping is the one-time UNDEFINED to GENERAL
     * move {@link #clearOffTarget} records before the first clear.
     * <p>
     * Its one writer is the game's draw stream with no framebuffer bound (identity 0).
     */
    private final Pair defaultPair;
    /**
     * The chain pair per framebuffer identity. Two non-main identities used to share one Pair: the second one's
     * clear or draw then reached the first one's content between its draw and the read that sampled it - measured
     * as the world going black when the loading overlay's FBO and the frame's own passes alternated (legs
     * bisect4/5: acceptedForOtherTargets=11942 with pairClearsRefusedOtherIdentity=3), and as the fixture's second
     * framebuffer never holding its quad (leg fboalias-amd: every pixel check failed). Each identity now owns its
     * own pair, which is what the BH-14 census's "widest pair must fall to 1" acceptance meant. A live framebuffer
     * keeps its pair until its owner deletes it; an arbitrary size cap would discard images still needed by later passes.
     */
    // Primitive-keyed: existingChainPair runs per drawn group.
    private final it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<Pair> chainPairs =
            new it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<Pair>();
    /** Reverse lookup for the sampling hot path; only live colour images have entries. */
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap chainPairOwners =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    /**
     * Chain-pair image-set changes so far; the source of {@link #chainPairGeneration}. Created <em>and</em> retired
     * count, because the number a framebuffer is stamped with has to change for either - see
     * {@link #facet$nextPairGeneration}.
     */
    private long chainPairGenerations;

    /**
     * {@return the next value of the chain-pair generation counter}.
     * <p>
     * Both construction and retirement advance the generation so observers can detect when the pair's views changed.
     */
    static long facet$nextPairGeneration(long counter) {
        return counter + 1;
    }

    /** Takes the next chain-pair generation, for a pair whose images were just created or just retired. */
    private long nextChainPairGeneration() {
        return this.chainPairGenerations = facet$nextPairGeneration(this.chainPairGenerations);
    }

    private boolean frameOpen;
    private boolean deleted;
    private boolean firstAcquire = true;
    /** The first acquire clears both images whatever the game asked: their content starts undefined. */
    private boolean neverCleared = true;

    /**
     * The clear the game issued while <em>its own main framebuffer</em> was bound, latched by
     * {@code Lane2ImmediateRecorder.bindFramebuffer} at the binding change that ends it.
     * <p>
     * The game clears three different framebuffers and only one of them is this image: its own main framebuffer is
     * the delivered frame, the entity-outline framebuffer is {@link #chainPairs} and the default framebuffer is
     * {@link #defaultPair}. The stub records a clear's buffer mask and the colour it would use, but neither says
     * <em>which</em> framebuffer was bound when the game asked for it, and the request is consumed at the next
     * frame's acquire - by which time the previous frame's last {@code glClearColor} is the outline framebuffer's
     * transparent black. Applying that request here cleared the whole delivered image black once per glow frame, and
     * the sky kept that black wherever nothing drew over it (measured: {@code presentedBlackFraction=0.18984}, run
     * {@code glow688}). The latch is taken where both facts are still true, and is the only clear this image is
     * cleared with while one is held. Its record lives in the shared frame state's ClearState
     * (GLSM stage 2), under the frame identity below - this class's own latch fields were the
     * pre-stage-2 form and were deleted with the route switch in stage 5 stage 7.
     * <p>
     * The shared frame state is attached by the backend at creation. The frame identity is
     * resolved through the supplier at call time - the registry's main identity is only
     * established after targets exist, so capturing its value here would freeze a stale key.
     * Both stay null only until the backend attaches them.
     */
    private GlsmFrameState glsmFrameState;
    private java.util.function.LongSupplier glsmFrameIdentity;

    /**
     * Attaches the shared GLSM frame state (stage 2). The backend calls this when it creates
     * the target, so the frame latch has exactly one home: the ClearState.
     */
    public void facet$attachGlsmFrameState(GlsmFrameState state,
                                             java.util.function.LongSupplier frameIdentity) {
        this.glsmFrameState = state;
        this.glsmFrameIdentity = frameIdentity;
    }

    /** How many clears came from the latch and how many still had to be read live, for this target's summary. */
    private int latchedGameClears;
    private int liveGameClears;
    /** Frames whose acquire found no clear request, which leave the previous frame's picture in place. */
    private int framesWithoutClear;

    /** {@return how many clears this image has been given}, read at frame boundaries to see a frame that had none. */
    public int clearsApplied() {
        return this.latchedGameClears + this.liveGameClears;
    }

    /** Colour clears only: the ones that erase what was drawn before them. See {@link #colourClearsApplied()}. */
    private int colourClears;

    /** Frames the backend saw start without any clear in between; counted at the frame boundary and reported here. */
    private long framesWithNoClear;

    /** Sets the count the summary reports. */
    public void setFramesWithNoClear(long frames) {
        this.framesWithNoClear = frames;
    }

    /** How far behind the game the presented frame was, as {max, at most one, more than one}. */
    private long presentLagMax;
    private long presentLagOne;
    private long presentLagMore;

    /** Sets the present-lag counters the summary reports. */
    public void setPresentLag(long max, long one, long more) {
        this.presentLagMax = max;
        this.presentLagOne = one;
        this.presentLagMore = more;
    }
    /**
     * The tracked layout of the image {@link #colorImage()} currently answers for - the borrowed
     * swapchain image while a borrow is live, the owned image otherwise. Every barrier and clear in
     * this class that moves or uses the frame colour image acts on that same image: the two must
     * never diverge, because a barrier recorded against the owned image while the ledger describes
     * the borrowed one (or the reverse) leaves the image the frame actually draws into in a layout
     * nobody recorded - the VUID-vkCmdDraw-None-09600 family the borrow legs reported around
     * swapchain images, and a present that transitions the borrowed image from a layout it is not in.
     */
    private int colorImageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    private int depthImageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    /**
     * The swapchain image the current frame borrows as its colour target (direct present path, A→B
     * overhaul Stage 1; lanechat #8830 (3)(4)), or null while the frame renders into the owned image.
     * While a borrow is live, {@link #colorImage()} / {@link #colorView()} answer the borrowed handles
     * and {@link #colorImageLayout} tracks the borrowed image; the owned image's resting layout is kept
     * in {@link #ownedColorImageLayout} and restored when the borrow ends. The borrowed image and its
     * view are the lender's (the context's {@code PresentEngine}): this class never destroys them.
     */
    private PresentEngine.BorrowedImage presentBorrow;
    /**
     * The fatal verdict of the most recent failed borrow acquire (drawpath audit DP-16), waiting for
     * {@link #facet$takeBorrowAcquireVerdict()}: {@code VK_ERROR_OUT_OF_DATE_KHR},
     * {@code VK_ERROR_SURFACE_LOST_KHR} or {@code VK_ERROR_DEVICE_LOST}, or {@code VK_SUCCESS} when no
     * verdict is waiting. Recorded only at the acquire seat itself - the synchronous borrow seats read
     * the engine's own {@code lastAcquireResult} and the async pre-acquire reads its dedicated
     * non-blocking result, while the borrow's earlier refusals (the format gate, an exhausted semaphore
     * pool) never reach an acquire, so a verdict read after them would name a previous call's result.
     * Every read and write holds {@link #presentAcquireLock}, because the async pre-acquire records its
     * verdict on the present worker while the render thread consumes it. The verdict has to be carried
     * out of this method explicitly: the caller used to see only the boolean, so an out-of-date borrow
     * acquire latched no rebuild anywhere and a frame whose present was then skip-gated dropped the
     * verdict entirely.
     */
    private int pendingBorrowAcquireVerdict = VK_SUCCESS;
    /** The owned colour image's tracked layout, saved at borrow time and restored when the borrow ends. */
    private int ownedColorImageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    /**
     * Whether this frame recorded a pass that attaches the borrowed swapchain image (#1494 residual):
     * set only at {@link #recordAcquireBarriers} with {@code frameImageAttached} while a borrow is live,
     * reset at borrow acquire and at borrow release, and rolled back with the recording snapshot when a
     * recording is discarded. Deliberately independent of the acquire semaphore's consume-on-read state:
     * {@code FrameCoordinator.facet$presentAcquireWait()} hands that semaphore to the first submission
     * whatever image it touches, so semaphore consumption cannot prove the borrowed image was written.
     */
    private boolean borrowedColorWritten;
    /**
     * Whether the current frame has written the owned colour image (#1494): the composed
     * present's counterpart to {@link #borrowedColorWritten}. Set at
     * {@link #recordAcquireBarriers} when a pass attaches the frame image while no borrow is
     * live, when {@link #applyGameClears} records a colour clear into the owned image, and
     * when {@link #materializeBorrowedColorToOwned} copies the live borrow into it; reset at
     * every frame head by the borrow seat ({@code PresentSwapchain.facet$ensureBorrowedFrameImage})
     * and when a borrow is installed, and rolled back with the recording snapshot when a
     * recording is discarded. The composed present refuses to serve the owned image while
     * this stands false: unlike the direct present, which has the untouched-borrow gate, the
     * composed path used to blit whatever the owned image still held - and while frames
     * borrow, nothing overwrites it, so one stale frame could be served indefinitely.
     */
    private boolean ownedColorWritten;
    /**
     * Whether a game colour clear has already been recorded into the live borrow (#1494 seat G'):
     * set at {@link #recordAcquireBarriers} when {@link #applyGameClears} records a colour clear
     * while a borrow is live, reset at borrow acquire and at borrow release, and rolled back with
     * the recording snapshot. Together with {@link #borrowContentBegun} it is the state the borrow
     * clear gate reads: once either stands, a further game colour clear in the same borrow would
     * erase content the frame already recorded into the borrowed image - measured on the
     * pause-open frame of #1494, where two such clears left the presented image pure black.
     */
    private boolean borrowColourClearApplied;
    /**
     * Whether a pass attaching the frame image has begun recording into the live borrow without a
     * colour clear being recorded first (#1494 seat G'): the content half of the borrow clear
     * gate's state, set at {@link #recordAcquireBarriers} and kept under the same reset and
     * rollback discipline as {@link #borrowColourClearApplied}.
     */
    private boolean borrowContentBegun;
    /** Game colour clears the borrow clear gate has dropped in this target's lifetime (#1494 seat G'). */
    private int borrowPostContentColourClearsSuppressed;
    /**
     * Whether the most recent {@link #applyGameClears} recorded a colour clear into the colour
     * image (the native or the masked form): reset at that method's head and read by
     * {@link #recordAcquireBarriers} immediately after the call, to advance the borrow clear
     * gate's state. Transient within the one call, so it is not part of the recording snapshot.
     */
    private boolean lastClearsRecordedColour;

    /**
     * {@return whether a game colour clear landing on the frame target must be dropped because the
     * live borrow already carries this frame's content}. Pure. The first-initialisation clear is
     * exempt (it initialises an undefined image, it does not erase content), as is any clear with no
     * borrow live (the owned image's clears are the game's own business). With a borrow live, the
     * borrow's own initial clear and any content pass both close the gate: a later colour clear
     * erases what the frame recorded into the borrowed image, which is the #1494 seat G' loss.
     */
    static boolean facet$suppressBorrowPostContentColourClear(boolean first, boolean borrowLive,
            boolean colourClearApplied, boolean contentBegun) {
        return !first && borrowLive && (colourClearApplied || contentBegun);
    }

    /** Game colour clears the borrow clear gate has dropped so far (#1494 seat G'). */
    public int facet$borrowPostContentColourClearsSuppressed() {
        return this.borrowPostContentColourClearsSuppressed;
    }

    /**
     * The per-image acquire semaphore pool for borrowed images, handed out under the ownership
     * discipline the swapchain's own acquire pool uses: a semaphore is owned by the image its acquire
     * returned until that image is acquired again - that acquire returning proves the image's previous
     * present was consumed, and the submission that waited on the old semaphore was ordered before
     * that present. Plain cursor cycling reused a semaphore whose waiting submission the GPU had not
     * executed yet whenever the frames ran behind, which is
     * VUID-vkAcquireNextImageKHR-semaphore-01779 (the owned pool's l8switch-amd measurement, and ten
     * messages inside one second of the run-s2borrow legs for this pool). Sized to the lender's image
     * count at first; grows by one when every semaphore is owned.
     */
    /** Wave 14A: speculative non-blocking swapchain pre-acquire on the async present worker. */
    static final boolean ASYNC_PRE_ACQUIRE_ENABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.asyncPreAcquire", true);

    private final Object presentAcquireLock = new Object();
    private long[] presentAcquireSemaphores = new long[0];
    private long[] presentAcquireOwnerImage = new long[0];
    private PresentEngine.BorrowedImage preAcquiredBorrow;
    private long preAcquiredSemaphore = VK_NULL_HANDLE;
    private int preAcquiredSlot = -1;
    private int presentAcquireCursor;
    private int poolTargetImageCount;
    /** The semaphore the live borrow's acquire signals; handed out once by {@link #presentAcquireSemaphore()}. */
    private long presentAcquireSemaphoreUsed = VK_NULL_HANDLE;
    private boolean presentAcquireWaitPending;
    private int abandonedFrames;
    private String lastAbandonReason = "none";

    private GllessFrameTarget(VulkanContext context, int width, int height) {
        this.context = context;
        this.width = width;
        this.height = height;
        // The frame's own format (Stage 1 BGRA ignition, QUEUE 404 rule R1 revised): decided by the
        // context from the surface's adopted format - the caller (CopyReadSide.ensureFrameTarget) gives
        // the present path its chance to create a generation first, so this reads the informed decision.
        // Assigned before the default pair exists because a pair's initial class is the frame's class:
        // the default pair is identity 0's pair, and identity 0 is pinned to the frame.
        this.frameFormatClass = context.facet$frameFormatClass();
        this.colorFormat = this.frameFormatClass.vkFormat();
        this.defaultPair = new Pair("default", false);
        context.facet$noteFrameColorFormat(this.colorFormat);
    }

    public static GllessFrameTarget create(VulkanContext context, int width, int height) {
        if (context == null || width <= 0 || height <= 0) {
            throw new IllegalArgumentException("context, width and height must be set");
        }
        GllessFrameTarget target = new GllessFrameTarget(context, width, height);
        try {
            // The frame's own colour is the frame's class (QUEUE 404 rule R1, revised by Stage 1's BGRA
            // ignition): the image the finished frame is composed into and presented from follows the
            // surface's format, whatever a mod's own framebuffer asked for.
            AllocatedImage color = target.allocateImage(true, width, height, target.frameFormatClass, false);
            target.colorImage = color.image;
            // #1494 / 01197 redesign: register the owned colour image and this target's owner
            // layout record with the foreign-layout ledger, so the choke-point reconcile in
            // VulkanGlTexture's transition recording drives every barrier on this image from the
            // owner's fact (the saved owned layout while a present borrow is live, the live tracked
            // layout otherwise), not only the published-name walk's sampling-side branch.
            VulkanForeignLayoutLedger.registerOwnedFrameImage(target.colorImage,
                    () -> target.hasLivePresentBorrow()
                            ? target.facet$ownedColorImageLayout()
                            : target.colorImageLayout(),
                    target::facet$repairOwnedLayoutFromLedger);
            target.colorAllocation = color.allocation;
            target.colorView = color.view;
            AllocatedImage depth = target.allocateImage(false, width, height, TargetFormatClass.RGBA8_UNORM,
                    false);
            target.depthImage = depth.image;
            target.depthAllocation = depth.allocation;
            target.depthView = depth.view;
            target.depthStencilView = depth.attachmentView;
            // #1879: splash can submit a reader before the first frame recording reaches
            // the queue. Establish the owned layout before any recorder can advance it.
            target.initializeFrameImageForSampling();
            return target;
        } catch (RuntimeException | LinkageError error) {
            target.delete();
            throw error;
        }
    }

    /**
     * One image created by {@link #allocateImage}: the image, its views and the slab sub-allocation backing it.
     * A colour image has the one view. A depth image has two when the chosen format carries stencil:
     * {@code view}, the sampling view over the depth aspect alone, and {@code attachmentView}, the view over
     * both aspects a render pass or dynamic rendering attaches; without stencil the two are the same handle.
     */
    private static final class AllocatedImage {
        private final long image;
        private final long view;
        private final long attachmentView;
        private final SlabAllocator.SlabAllocation allocation;

        private AllocatedImage(long image, long view, long attachmentView,
                SlabAllocator.SlabAllocation allocation) {
            this.image = image;
            this.view = view;
            this.attachmentView = attachmentView;
            this.allocation = allocation;
        }
    }

    /**
     * Creates one image of a pair at the given size - the image, its slab-backed memory and a 2D view - and
     * returns them as an {@link AllocatedImage}. The reason this is one method rather than one per pair: the
     * off-target pair is the same pair of usages as the frame's own, only at the size the game's framebuffer
     * asks for. The colour format is {@code colorClass}'s - the frame's own format for the frame and the
     * default pair, the resolved class for a chain pair (QUEUE 404) - and is ignored for depth, whose format
     * {@link VulkanDepthFormat} chooses.
     * <p>
     * The backing memory is a slab sub-allocation (R-54): there is no dedicated {@code vkAllocateMemory}
     * per frame-target image, so the allocation census counts slabs rather than images, and a pool refusal
     * surfaces as the allocator's own exception - there is no dedicated-allocation fallback behind it.
     * Which of the context's two image pools serves the allocation is the caller's {@code frameTargetPool}
     * argument (prescription (f)): chain-pair and shared-depth images - the population a shader pack's
     * framebuffer identities drive, unbounded by any count - go to the dedicated frame-target image pool,
     * so their growth cannot refuse the frame's own images or the default pair, which stay in the
     * device-local image slab pool with the mirrored textures. The usage is deliberately not
     * transient-attachment: every image here is sampled and copied after it is drawn, which that flag forbids.
     * <p>
     * A failure after the image or the allocation exists releases what was created here before it propagates, so the
     * caller only ever adopts complete handles and {@link #delete()} never has to know about a half-created image.
     */
    private AllocatedImage allocateImage(boolean color, int imageWidth, int imageHeight,
            TargetFormatClass colorClass, boolean frameTargetPool) {
        VkDevice device = this.context.device();
        long image = VK_NULL_HANDLE;
        SlabAllocator.SlabAllocation allocation = null;
        try (MemoryStack stack = stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            // The depth format is chosen from what this device can do rather than fixed: AMD's RADV has no 24-bit
            // depth format at all and Intel's UHD 630 has no D16_UNORM_S8_UINT, so a constant is wrong on one of the
            // two GPUs this project verifies on. The usage gains SAMPLED_BIT because the contract the choice is made
            // against is "a depth attachment that can also be sampled", and an image created without it would not be
            // the image that predicate was verified for.
            // The colour format is the caller's class (QUEUE 404, S3): the frame and the default pair pass
            // the frame's class (RGBA8_UNORM, or BGRA8_UNORM when the frame followed a BGRA surface), a
            // chain pair passes the class its identity resolved. The class was device-checked by the
            // resolver (VulkanColorFormat.usable) before it reached a pair, so creation does not re-decide it.
            int format = color ? colorClass.vkFormat()
                    : VulkanDepthFormat.chosen(this.context.physicalDevice());
            int usage = color
                    ? VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT
                    : VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                            | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT;
            VkImageCreateInfo createImage = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(VK_IMAGE_TYPE_2D).format(format).mipLevels(1).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            createImage.extent().set(imageWidth, imageHeight, 1);
            if (vkCreateImage(device, createImage, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImage(glless " + (color ? "colour" : "depth") + ") failed");
            }
            image = handle.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.malloc(stack);
            vkGetImageMemoryRequirements(device, image, requirements);
            // The pool picks the memory type from the requirements bits, and the bind goes through the
            // allocator, so the slab offset arithmetic lives in exactly one place (the mirrored textures'
            // shape). The ownership record is the allocation, which the destroy paths hand back to the pool.
            SlabAllocator imageAllocator = frameTargetPool
                    ? this.context.facet$frameTargetImageSlabs(requirements.memoryTypeBits())
                    : this.context.facet$deviceLocalImageSlabs(requirements.memoryTypeBits());
            allocation = imageAllocator.allocate(requirements.size(), requirements.alignment());
            imageAllocator.bindImage(image, allocation);
            if (VulkanAllocationFault.shouldFail("GllessFrameTarget:afterBind")) {
                // After the bind, so the cleanup has an image AND its allocation to release - the frame-target
                // twin of the mirrored texture's afterBind site, so the rollback above stays exercisable.
                throw new IllegalStateException(
                        "injected allocation failure after vkBindImageMemory: GllessFrameTarget");
            }

            VkImageViewCreateInfo createView = VkImageViewCreateInfo.calloc(stack).sType$Default()
                    .image(image).viewType(VK_IMAGE_VIEW_TYPE_2D).format(format);
            createView.subresourceRange().set(color ? VK_IMAGE_ASPECT_COLOR_BIT : VK_IMAGE_ASPECT_DEPTH_BIT, 0, 1, 0, 1);
            if (vkCreateImageView(device, createView, null, handle) != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImageView(glless " + (color ? "colour" : "depth") + ") failed");
            }
            long view = handle.get(0);
            long attachmentView = view;
            if (!color && VulkanDepthFormat.hasStencil(format)) {
                // The attachment twin of the sampling view above: dynamic rendering names one view for both
                // its depth and stencil attachments, and that view must carry both aspects
                // (VUID-VkRenderingInfo-pStencilAttachment-06090), while a sampled descriptor over the
                // both-aspect view would itself be invalid (VUID-VkDescriptorImageInfo-imageView-01976) -
                // so a stencil-bearing depth image is created with both views and each consumer takes its own.
                createView.subresourceRange().set(
                        VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT, 0, 1, 0, 1);
                if (vkCreateImageView(device, createView, null, handle) != VK_SUCCESS) {
                    vkDestroyImageView(device, view, null);
                    throw new IllegalStateException("vkCreateImageView(glless depth attachment) failed");
                }
                attachmentView = handle.get(0);
            }
            return new AllocatedImage(image, view, attachmentView, allocation);
        } catch (RuntimeException | LinkageError error) {
            releaseAllocation(allocation);
            if (image != VK_NULL_HANDLE) {
                vkDestroyImage(device, image, null);
            }
            throw error;
        }
    }

    /**
     * {@return the aspect mask every barrier, copy and full clear over one of this class's depth images
     * names}: both aspects when the depth format carries stencil, the depth aspect alone when it does not.
     * A layout transition naming only the depth aspect of a stencil-bearing image leaves the stencil plane
     * outside the transition (VUID-VkImageMemoryBarrier-image-03320), and a clear or copy naming only the
     * depth aspect silently leaves the stencil plane behind - so the mask follows the format, through the
     * one helper, rather than being restated per seat. Pure: the format is the caller's (pin-tested).
     */
    static int facet$depthAspectMask(int depthFormat) {
        return VulkanDepthFormat.hasStencil(depthFormat)
                ? VK_IMAGE_ASPECT_DEPTH_BIT | VK_IMAGE_ASPECT_STENCIL_BIT
                : VK_IMAGE_ASPECT_DEPTH_BIT;
    }

    /**
     * {@return the aspect mask a game clear of the depth image records}: the buffers the game's
     * {@code glClear} actually named - the depth aspect when the depth buffer was named, the stencil
     * aspect when the stencil buffer was named and the format has a stencil plane for it to land on.
     * A depth-only clear leaves the stencil plane alone, exactly as GL does. Pure (pin-tested).
     */
    static int facet$gameClearAspect(boolean depth, boolean stencil, int depthFormat) {
        return (depth ? VK_IMAGE_ASPECT_DEPTH_BIT : 0)
                | (stencil && VulkanDepthFormat.hasStencil(depthFormat) ? VK_IMAGE_ASPECT_STENCIL_BIT : 0);
    }

    /** {@link #facet$depthAspectMask} for the format this target's depth images were allocated in. */
    private int depthAspectMask() {
        return facet$depthAspectMask(VulkanDepthFormat.chosen(this.context.physicalDevice()));
    }

    /**
     * Hands one of this target's slab sub-allocations back to its pool, as a deferred release keyed on the
     * context's current slab release value - the one currency every slab tenant releases against, so a
     * frame-target range is neither reused before the submissions that could still name it have completed
     * nor stranded by a scale change (audit #2, Q7). The release is a ledger operation: the range only
     * becomes reusable once collection sees the completion currency pass the keyed value, which is what
     * makes the same call correct on the settled paths ({@link #delete()}, {@code Pair.release()}) and on
     * the mid-session ones ({@code Pair.retire()}), where the view and image go through the retire queue
     * but the range itself needs no second delay. There is no {@code vkFreeMemory} - the slab is not this
     * target's to free.
     */
    private void releaseAllocation(SlabAllocator.SlabAllocation allocation) {
        if (allocation != null) {
            this.context.facet$releaseSlabAfterQueuedFrames(allocation);
        }
    }

    private void checkAlive() {
        if (this.deleted) {
            throw new IllegalStateException("GllessFrameTarget was deleted");
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " failed with VkResult " + result);
        }
    }

    /*
     * #1879: the frame-level recording snapshot. beginFrame() captures the owner state before any
     * recording of this frame advances it, and abandonFrame() rolls back to it, because an abandoned
     * frame's recordings are discarded without ever reaching the queue. Before this wiring the
     * rollback existed only on the Lane 2 window-flush seats: a first acquire recorded into a frame
     * that was then discarded (the coordinator's stall branch, a refused submit, a fence-wait
     * abandon) left the tracked layout at COLOR_RENDER_LAYOUT while the real image stayed UNDEFINED,
     * and every later acquire took the self-transition fast path and never re-recorded the transition.
     */
    private RecordingSnapshot frameRecordingSnapshot;
    private boolean frameRecordingSnapshotArmed;

    @Override
    public void beginFrame() {
        checkAlive();
        if (this.frameOpen) {
            this.frameOpen = false;
            this.abandonedFrames++;
            this.lastAbandonReason = "beginFrame found the previous frame open";
            // No rollback here. A frame left open is not a discarded one: the Lane 2 window flush begins a
            // frame for every window, and the earlier windows' commands stay in the frame's unified buffer
            // and reach the queue with it. Rolling back put the first-acquire flag and the tracked layouts
            // behind commands that were still submitted: the next acquire then skipped the wait on the
            // depth the converter had written (SYNC-HAZARD-WRITE-AFTER-WRITE on the first loading frame)
            // and took the self-transition path for a colour image that a present had moved to
            // PRESENT_SRC_KHR (VUID-vkCmdBeginRendering-pRenderingInfo-09592 at the title screen). The
            // seats that do discard a recording roll back themselves: abandonFrame, the coordinator's
            // stall and refused-submit seats, and the Lane 2 window-flush seats.
        }
        this.frameRecordingSnapshot = snapshotRecording(this.frameRecordingSnapshot);
        this.frameRecordingSnapshotArmed = true;
        this.frameOpen = true;
    }

    /** Rolls the owner state back to the {@link #beginFrame()} snapshot and disarms it, if armed. */
    private void rollbackFrameRecording() {
        if (this.frameRecordingSnapshotArmed) {
            this.frameRecordingSnapshotArmed = false;
            rollbackRecording(this.frameRecordingSnapshot);
        }
    }

    @Override
    public void beginFrameForPresent() {
        beginFrame();
    }

    @Override
    public void endFrame() {
        checkAlive();
        if (!this.frameOpen) {
            return;
        }
        this.frameOpen = false;
    }

    @Override
    public void abandonFrame() {
        abandonFrame("unspecified");
    }

    @Override
    public void abandonFrame(String reason) {
        if (this.frameOpen) {
            this.frameOpen = false;
            this.abandonedFrames++;
            this.lastAbandonReason = reason;
            // #1879: the abandoned frame's recordings are discarded, so the owner state they
            // advanced (above all a first acquire's tracked layout) goes back with them.
            rollbackFrameRecording();
        }
    }

    @Override
    public int adoptableFramebuffer(int width, int height) {
        return 0;
    }

    @Override
    public String currentFramebufferViolation() {
        return null;
    }

    @Override
    public long colorImage() {
        checkAlive();
        PresentEngine.BorrowedImage borrow = livePresentBorrow();
        return borrow != null ? borrow.image() : this.colorImage;
    }

    /**
     * {@return the owned colour image, regardless of any live present borrow}: the image
     * {@link #colorImage()} answers only while no borrow is live. Readback seats that compare
     * against {@link #colorImage()} need the two apart - the accessor's answer changes with the
     * borrow state, so a serve that prints only the accessor cannot say which image it read
     * (the black-F2 seat: the serve read the owned image while the frame's passes had attached
     * the borrowed one).
     */
    public long facet$ownedColorImage() {
        checkAlive();
        return this.colorImage;
    }

    /** {@return the owned colour view, regardless of any live present borrow}. */
    public long facet$ownedColorView() {
        checkAlive();
        return this.colorView;
    }

    /** {@return the owned colour image's saved resting layout while a borrow is live (discrim1957 probe)}. */
    public int facet$ownedColorImageLayout() {
        return this.ownedColorImageLayout;
    }

    @Override
    public boolean facet$borrowedColorWritten() {
        return this.borrowedColorWritten;
    }

    /** {@return whether the current frame has written the owned colour image} (#1494). */
    public boolean facet$ownedColorWritten() {
        return this.ownedColorWritten;
    }

    /** Marks the owned colour image unwritten: a new frame head starts here (#1494). */
    public void facet$resetOwnedColorWritten() {
        this.ownedColorWritten = false;
    }

    /**
     * Resets this target's owner layout record to the foreign-layout ledger's confirmed fact,
     * called by the ledger's choke-point reconcile when it rejects the record as stale (#1494
     * residual after PR #1940: a record-time advance from a recording that was abandoned at the
     * ledger level, whose move never executed). While a borrow is live only the saved owned
     * layout is repaired - the live tracked layout describes the borrowed image - and otherwise
     * both records are reset, because the saved owned layout is what the next borrow saves from
     * the live one.
     */
    void facet$repairOwnedLayoutFromLedger(int confirmedLayout) {
        this.ownedColorImageLayout = confirmedLayout;
        if (!hasLivePresentBorrow()) {
            this.colorImageLayout = confirmedLayout;
        }
    }

    /** {@return the borrowed swapchain image while a present borrow is live, or 0 when none is}. */
    public long facet$borrowedColorImage() {
        PresentEngine.BorrowedImage borrow = livePresentBorrow();
        return borrow != null ? borrow.image() : 0L;
    }

    /** The image the last successful present put on screen, with the layout it rests in. */
    private long lastPresentedColorImage;
    private int lastPresentedColorLayout = VK_IMAGE_LAYOUT_GENERAL;
    private boolean lastPresentedWasBorrowed;

    @Override
    public void facet$notePresentedFrame(long image, int layout, boolean borrowed) {
        this.lastPresentedColorImage = image;
        this.lastPresentedColorLayout = layout;
        this.lastPresentedWasBorrowed = borrowed;
    }

    @Override
    public long facet$lastPresentedColorImage() {
        return this.lastPresentedColorImage;
    }

    @Override
    public int facet$lastPresentedColorLayout() {
        return this.lastPresentedColorLayout;
    }

    @Override
    public boolean facet$lastPresentedWasBorrowed() {
        return this.lastPresentedWasBorrowed;
    }

    /** {@return the VkFormat this target's frame colour image is allocated in}. */
    public int colorFormat() {
        return this.colorFormat;
    }

    /** {@return the format class of this target's frame colour image}: the class the frame pin serves. */
    public TargetFormatClass frameFormatClass() {
        return this.frameFormatClass;
    }

    /**
     * {@return the format class of a colour image this target owns} - the frame image (owned or, while a
     * borrow is live, the borrowed swapchain image, which the borrow gate only accepts in this target's
     * own format), the default pair's images, or a chain pair's images - or {@code null} when the image
     * is none of those (a texture, another target's image). The readback path asks it to unpack in the
     * image's own byte order and to refuse classes its 4-byte expansion cannot read.
     */
    public TargetFormatClass facet$imageFormatClass(long image) {
        if (image == 0L) {
            return null;
        }
        PresentEngine.BorrowedImage borrow = livePresentBorrow();
        if (borrow != null && image == borrow.image()) {
            return this.frameFormatClass;
        }
        if (this.lastPresentedWasBorrowed && image == this.lastPresentedColorImage) {
            // The last presented frame's borrowed swapchain image, read back between frames
            // (play-report item 1): a swapchain image in this target's own format class, exactly
            // as while the borrow was live.
            return this.frameFormatClass;
        }
        if (image == this.colorImage) {
            return this.frameFormatClass;
        }
        if (this.defaultPair.ownsColorImage(image)) {
            return this.defaultPair.formatClass;
        }
        long identity = chainPairIdentityForImage(image);
        return identity == Long.MIN_VALUE ? null : chainPairFormatClass(identity);
    }

    /** {@return the delivered image's width}, which the probe reports instead of assuming the capture's size. */
    public int width() {
        return this.width;
    }

    /** {@return the delivered image's height}. */
    public int height() {
        return this.height;
    }


    @Override
    public long colorView() {
        checkAlive();
        PresentEngine.BorrowedImage borrow = livePresentBorrow();
        return borrow != null ? borrow.view() : this.colorView;
    }

    @Override
    public boolean colorImageSampled() {
        if (!hasLivePresentBorrow()) {
            return true;
        }
        PresentEngine engine = this.context.presentEngine();
        return engine != null && (engine.swapchainUsage() & SwapchainCreateArguments.USAGE_SAMPLED) != 0;
    }

    @Override
    public long depthImage() {
        checkAlive();
        return this.depthImage;
    }

    @Override
    public long depthView() {
        checkAlive();
        return this.depthView;
    }

    @Override
    public long depthStencilView() {
        checkAlive();
        return this.depthStencilView;
    }

    @Override
    public int colorImageLayout() {
        return this.colorImageLayout;
    }

    @Override
    public void noteColorImageLayout(int layout) {
        this.colorImageLayout = layout;
        // #1494 q-2102 journal: this single-argument form is the owner-side write that carries
        // no ledger note (the walk's sampling-side report in PresentSwapchain and the present
        // fold's reports go through it), so the ledger journal records it explicitly - otherwise
        // an owner advance through here is invisible to every ledger-side diagnostic.
        VulkanForeignLayoutLedger.facet$journalOwned("OWNER_NOTE layout=" + layout
                + " borrowLive=" + hasLivePresentBorrow()
                + " ownedSaved=" + this.ownedColorImageLayout);
    }

    /**
     * Records where the frame colour image has been moved to by a barrier in {@code command}, keeping both
     * this target's tracked layout and any published {@link VulkanGlTexture} foreign-layout ledger in step
     * (the frame-colour counterpart to {@link Pair#depthLayout(VkCommandBuffer, int)}).
     */
    void noteColorImageLayout(VkCommandBuffer command, int layout) {
        facet$noteColorImageLayout(command == null ? 0L : command.address(), layout);
    }

    /**
     * Command-address form of {@link #noteColorImageLayout(VkCommandBuffer, int)}, device-free so contract
     * tests can execute the production sync path without a native {@code VkCommandBuffer}.
     */
    void facet$noteColorImageLayout(long commandBuffer, int layout) {
        this.colorImageLayout = layout;
        long image = colorImage();
        if (commandBuffer != 0L && image != VK_NULL_HANDLE) {
            VulkanGlTexture.noteExternalForeignLayout(commandBuffer, image, layout);
            Discrim1957Probe.logOwner("noteColorImageLayout", image, layout, true, commandBuffer);
        }
    }

    /**
     * Borrows the next swapchain image from {@code engine} as this frame's colour target.
     * <p>
     * On success the borrowed image becomes what {@link #colorImage()} / {@link #colorView()} answer, the
     * tracked colour layout is switched to the layout the lender reports the image in
     * ({@link PresentEngine.BorrowedImage#initialLayout()}), and the acquire semaphore the borrow signals
     * is held for the frame's first submission ({@link #presentAcquireSemaphore()}). The owned image's
     * tracked layout is saved for {@link #releasePresentBorrow()} to restore. A borrow already live is
     * kept (one frame borrows one image); a failed acquire leaves the frame on the owned image and
     * returns false, with the acquire verdict readable from the engine.
     *
     * @return whether a borrow is live after the call
     */
    public boolean borrowNextPresentImage(PresentEngine engine, int frameSlot) {
        checkAlive();
        if (this.presentBorrow != null && !this.presentBorrow.isValid()) {
            // The lender retired the generation under this borrow (a swapchain rebuild): forget the stale
            // handle and fall through to a fresh borrow from the live generation.
            releasePresentBorrow();
        }
        if (this.presentBorrow != null) {
            return true;
        }
        // The format gate (Stage 1, overhaul): the frame's render passes are built for the frame colour
        // format (R1 revised: the surface's format, followed at target creation - see the constructor),
        // so a swapchain generation in any other format can never be borrowed as the render target; its
        // frames take the composed present instead. Borrowing through the mismatch built framebuffers the
        // validation layer rejected (VUID-VkFramebufferCreateInfo-pAttachments-00880) and ANV crashed on.
        if (engine == null
                || !PresentEngine.formatAllowsBorrow(engine.swapchainFormat(), this.colorFormat)) {
            return false;
        }
        int slot;
        long acquireSemaphore;
        synchronized (this.presentAcquireLock) {
            if (this.preAcquiredBorrow != null) {
                PresentEngine.BorrowedImage pre = this.preAcquiredBorrow;
                long preSem = this.preAcquiredSemaphore;
                int preSlot = this.preAcquiredSlot;
                this.preAcquiredBorrow = null;
                this.preAcquiredSemaphore = VK_NULL_HANDLE;
                this.preAcquiredSlot = -1;
                if (pre.isValid()) {
                    this.ownedColorImageLayout = this.colorImageLayout;
                    this.presentBorrow = pre;
                    this.borrowedColorWritten = false;
                    this.ownedColorWritten = false;
                    this.borrowColourClearApplied = false;
                    this.borrowContentBegun = false;
                    this.colorImageLayout = pre.initialLayout();
                    this.presentAcquireSemaphoreUsed = preSem;
                    this.presentAcquireWaitPending = true;
                    // #1494 K5 instrument: the installed borrow mints its acquire serial.
                    Discrim1494PresentProbe.noteBorrowAcquired(pre.image(), pre.view());
                    return true;
                }
                engine.abandon(pre);
                if (preSlot >= 0 && preSlot < this.presentAcquireOwnerImage.length) {
                    this.presentAcquireOwnerImage[preSlot] = -1L;
                }
                if (preSem != VK_NULL_HANDLE
                        && preSlot >= 0 && preSlot < this.presentAcquireSemaphores.length
                        && this.presentAcquireSemaphores[preSlot] == preSem) {
                    // The stale pre-acquired handle's acquire signaled its semaphore: replace it
                    // through the retire queue rather than flushing the submit queue while holding
                    // presentAcquireLock, where the present worker's pre-acquire hook could be
                    // waiting for this lock inside its own in-flight job.
                    replacePresentAcquireSemaphore(preSlot);
                }
            }
            if (!ensurePresentAcquirePool(engine.imageCount())) {
                return false;
            }
            slot = VulkanSwapchain.freeAcquireSlot(this.presentAcquireOwnerImage,
                    this.presentAcquireCursor);
            if (slot < 0 && growPresentAcquirePool()) {
                slot = this.presentAcquireSemaphores.length - 1;
            }
            if (slot < 0) {
                return false;
            }
            this.presentAcquireOwnerImage[slot] = Long.MAX_VALUE;
            this.presentAcquireCursor = slot + 1;
            acquireSemaphore = this.presentAcquireSemaphores[slot];
        }
        PresentEngine.BorrowedImage borrowed = engine.acquireNextImage(acquireSemaphore, frameSlot);
        if (borrowed == null) {
            // The fatal verdicts are kept for the caller (DP-16): they are the swapchain's own
            // recovery signals, and this is the one seat where the result is known to be this
            // acquire's. Non-fatal failures (a device-local error the composed present's own acquire
            // will meet and classify) are not carried.
            int acquireResult = engine.lastAcquireResult();
            synchronized (this.presentAcquireLock) {
                if (slot < this.presentAcquireOwnerImage.length) {
                    this.presentAcquireOwnerImage[slot] = -1L;
                }
                // A failed acquire may leave its semaphore signaled (the spec allows it), and the slot
                // would hand that pending signal to a later acquire: replace the semaphore, the owned
                // pool's replaceAcquireSemaphore discipline. The slot stays unowned.
                replacePresentAcquireSemaphore(slot);
                if (facet$isFatalBorrowVerdict(acquireResult)) {
                    this.pendingBorrowAcquireVerdict = acquireResult;
                }
            }
            return false;
        }
        synchronized (this.presentAcquireLock) {
            VulkanSwapchain.assignAcquireOwner(this.presentAcquireOwnerImage, slot, borrowed.index());
        }
        this.ownedColorImageLayout = this.colorImageLayout;
        this.presentBorrow = borrowed;
        this.borrowedColorWritten = false;
        this.ownedColorWritten = false;
        this.borrowColourClearApplied = false;
        this.borrowContentBegun = false;
        this.colorImageLayout = borrowed.initialLayout();
        this.presentAcquireSemaphoreUsed = acquireSemaphore;
        this.presentAcquireWaitPending = true;
        // #1494 K5 instrument: the installed borrow mints its acquire serial.
        Discrim1494PresentProbe.noteBorrowAcquired(borrowed.image(), borrowed.view());
        return true;
    }

    /**
     * Wave 14A: speculatively pre-acquires the next swapchain image on the async present worker
     * thread using a non-blocking ({@code timeout = 0}) acquire, hiding {@code vkAcquireNextImageKHR}
     * WSI latency off the Minecraft client thread.
     * <p>
     * This runs as the present worker's post-direct-present hook, while the job that invoked it is
     * still counted in flight: it must never flush batched submits or wait for async present idleness,
     * because that wait would block the very worker whose job has to finish to answer it. Failed and
     * orphaned acquires therefore release their slot and retire their semaphore through the retire
     * queue instead of draining the orphaned signal on the queue.
     */
    public boolean tryPreAcquireNextPresentImage(PresentEngine engine) {
        if (!ASYNC_PRE_ACQUIRE_ENABLED || this.deleted || engine == null
                || !PresentEngine.formatAllowsBorrow(engine.swapchainFormat(), this.colorFormat)) {
            return false;
        }
        int slot;
        long acquireSemaphore;
        synchronized (this.presentAcquireLock) {
            if (this.deleted) {
                return false;
            }
            if (this.preAcquiredBorrow != null) {
                if (this.preAcquiredBorrow.isValid()) {
                    return true;
                }
                PresentEngine.BorrowedImage stale = this.preAcquiredBorrow;
                long staleSem = this.preAcquiredSemaphore;
                int staleSlot = this.preAcquiredSlot;
                this.preAcquiredBorrow = null;
                this.preAcquiredSemaphore = VK_NULL_HANDLE;
                this.preAcquiredSlot = -1;
                engine.abandon(stale);
                if (staleSlot >= 0 && staleSlot < this.presentAcquireOwnerImage.length) {
                    this.presentAcquireOwnerImage[staleSlot] = -1L;
                }
                if (staleSem != VK_NULL_HANDLE
                        && staleSlot >= 0 && staleSlot < this.presentAcquireSemaphores.length
                        && this.presentAcquireSemaphores[staleSlot] == staleSem) {
                    // The stale handle's acquire signaled its semaphore; retire it with a replacement
                    // rather than consuming the signal on the present worker's own thread.
                    replacePresentAcquireSemaphore(staleSlot);
                }
            }
            if (this.presentAcquireSemaphores.length == 0
                    || !presentAcquirePoolSatisfies(this.poolTargetImageCount,
                            this.presentAcquireSemaphores.length, engine.imageCount())) {
                return false;
            }
            slot = VulkanSwapchain.freeAcquireSlot(this.presentAcquireOwnerImage,
                    this.presentAcquireCursor);
            if (slot < 0) {
                return false;
            }
            this.presentAcquireOwnerImage[slot] = Long.MAX_VALUE;
            this.presentAcquireCursor = slot + 1;
            acquireSemaphore = this.presentAcquireSemaphores[slot];
        }
        PresentEngine.BorrowedImage borrowed = engine.tryAcquireNextImageNonBlocking(acquireSemaphore, 0);
        int attemptResult = engine.lastTryAcquireResult();
        if (borrowed == null) {
            synchronized (this.presentAcquireLock) {
                boolean ownsSlot = slot >= 0 && slot < this.presentAcquireOwnerImage.length
                        && slot < this.presentAcquireSemaphores.length
                        && this.presentAcquireSemaphores[slot] == acquireSemaphore
                        && this.presentAcquireOwnerImage[slot] == Long.MAX_VALUE;
                if (ownsSlot) {
                    this.presentAcquireOwnerImage[slot] = -1L;
                    // A failed acquire may leave its semaphore signaled (the spec allows it), and an
                    // acquire that succeeded with a rejected image index (#6771) has signaled it:
                    // the slot would hand that pending signal to a later acquire, so replace the
                    // semaphore, the owned pool's replaceAcquireSemaphore discipline. The old
                    // semaphore stays retired until the device is idle, where destroying a signaled
                    // semaphore with no waiter is safe; replacing never touches the submit queue
                    // from this present worker, whose job is still counted in flight. A timeout or
                    // not-ready result never signaled it, so keeping the slot's semaphore avoids
                    // replacing one on every speculative frame.
                    if (attemptResult != VK_TIMEOUT && attemptResult != VK_NOT_READY) {
                        replacePresentAcquireSemaphore(slot);
                    }
                }
                // The fatal verdicts are kept for the caller (DP-16), and an acquire that succeeded
                // with an out-of-range index is an out-of-date generation (#6771).
                int verdict = facet$preAcquireVerdict(attemptResult);
                if (facet$isFatalBorrowVerdict(verdict)) {
                    this.pendingBorrowAcquireVerdict = verdict;
                }
            }
            return false;
        }
        synchronized (this.presentAcquireLock) {
            if (this.deleted || !borrowed.isValid()) {
                engine.abandon(borrowed);
                boolean ownsSlot = slot >= 0 && slot < this.presentAcquireOwnerImage.length
                        && slot < this.presentAcquireSemaphores.length
                        && this.presentAcquireSemaphores[slot] == acquireSemaphore
                        && this.presentAcquireOwnerImage[slot] == Long.MAX_VALUE;
                if (ownsSlot) {
                    if (!this.deleted) {
                        // The acquire signaled its semaphore but the handle is unusable: replace
                        // the slot's semaphore rather than consuming the signal on this worker's
                        // own thread.
                        replacePresentAcquireSemaphore(slot);
                    }
                    this.presentAcquireOwnerImage[slot] = -1L;
                }
                return false;
            }
            VulkanSwapchain.assignAcquireOwner(this.presentAcquireOwnerImage, slot, borrowed.index());
            this.preAcquiredBorrow = borrowed;
            this.preAcquiredSemaphore = acquireSemaphore;
            this.preAcquiredSlot = slot;
            return true;
        }
    }

    /**
     * {@return the verdict a failed speculative pre-acquire carries for the caller} (#6771): an acquire
     * that succeeded but whose image index the engine rejected is an out-of-date generation, matching the
     * synchronous seat's retelling of that failure; every other failure keeps its raw result so
     * {@link #facet$isFatalBorrowVerdict(int)} decides whether the caller must act. Pure and static so the
     * mapping is a testable contract.
     */
    static int facet$preAcquireVerdict(int attemptResult) {
        if (attemptResult == VK_SUCCESS || attemptResult == VK_SUBOPTIMAL_KHR) {
            return VK_ERROR_OUT_OF_DATE_KHR;
        }
        return attemptResult;
    }

    /**
     * {@return whether a borrow acquire result is one of the fatal verdicts the caller must act on}
     * (DP-16): out-of-date (the generation is stale and must be rebuilt), surface lost (the surface is
     * dead and must be recreated with the swapchain) or device lost (the context's loss funnel must
     * hear of it). Every other failure is not carried: the frame keeps its owned image and takes the
     * composed present, whose own acquire meets and classifies the same surface state. Pure and
     * static, so the classification the production seat takes is the one a test can pin.
     */
    static boolean facet$isFatalBorrowVerdict(int acquireResult) {
        return acquireResult == VK_ERROR_OUT_OF_DATE_KHR || acquireResult == VK_ERROR_SURFACE_LOST_KHR
                || acquireResult == VK_ERROR_DEVICE_LOST;
    }

    /**
     * {@return the fatal verdict a failed borrow acquire left (DP-16), clearing it}: one of
     * {@code VK_ERROR_OUT_OF_DATE_KHR}, {@code VK_ERROR_SURFACE_LOST_KHR} or
     * {@code VK_ERROR_DEVICE_LOST}, or {@code VK_SUCCESS} when no verdict is waiting. Consume-on-read,
     * like the lender's {@code borrowAbandoned()}: the recovery the verdict asks for is requested once,
     * by the caller that owns the swapchain wrapper this target borrows through.
     */
    public int facet$takeBorrowAcquireVerdict() {
        synchronized (this.presentAcquireLock) {
            int verdict = this.pendingBorrowAcquireVerdict;
            this.pendingBorrowAcquireVerdict = VK_SUCCESS;
            return verdict;
        }
    }

    /**
     * {@return the live present borrow, read once, or {@code null} when none is live}: the
     * borrow field is released by the present/client thread while other threads (the pack
     * async worker among them) read it, so a check-then-act pair on the field can dereference
     * {@code null} after a concurrent release (#3080). Readers that need the borrow's image
     * or view go through this snapshot instead.
     */
    private PresentEngine.BorrowedImage livePresentBorrow() {
        PresentEngine.BorrowedImage borrow = this.presentBorrow;
        return borrow != null && borrow.isValid() ? borrow : null;
    }

    /** {@return whether a swapchain borrow is live and still valid}. */
    public boolean hasLivePresentBorrow() {
        return livePresentBorrow() != null;
    }

    /**
     * {@return the live present borrow as one validity-checked snapshot, or {@code null} when
     * the field's handle is absent or its generation was retired}: the present bodies take
     * their image, layout and borrowed-ness from this single read (#2087), so a handle a
     * swapchain recreation invalidated - the field keeps it until the present thread releases
     * it - selects the composed present instead of a direct present of a retired image.
     */
    @Override
    public PresentEngine.BorrowedImage liveBorrowedPresentImage() {
        return livePresentBorrow();
    }

    @Override
    public PresentEngine.BorrowedImage borrowedPresentImage() {
        return this.presentBorrow;
    }

    /**
     * Consumes one orphaned borrow acquire signal with a submission that only waits on it, the shape
     * {@code consumeDone} uses for the bridge's done semaphore. The signal has already fired (the image
     * was acquired), so the wait completes without touching any image.
     */
    private void drainUnconsumedAcquire(long semaphore) {
        try (MemoryStack stack = stackPush()) {
            LongBuffer wait = stack.mallocLong(1);
            wait.put(0, semaphore);
            this.context.facet$flushBatchedSubmits();
            VkSubmitInfo submit = VkSubmitInfo.calloc(stack).sType$Default()
                    .waitSemaphoreCount(wait.remaining()).pWaitSemaphores(wait)
                    .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT));
            VulkanContext.queueSubmitCalls++;
            VulkanContext.rawBorrowDrainSubmits++;
            check(this.context.queueAccess().submit(this.context.queue(), submit, VK_NULL_HANDLE),
                    "vkQueueSubmit (borrow acquire drain)");
        }
    }

    @Override
    public void releasePresentBorrow() {
        if (this.presentBorrow == null) {
            return;
        }
        this.presentBorrow = null;
        this.borrowedColorWritten = false;
        this.borrowColourClearApplied = false;
        this.borrowContentBegun = false;
        if (this.presentAcquireWaitPending) {
            // The borrow ends with its acquire never consumed: no submission waited the signal and no
            // present took it (a dropped frame, or a borrow the present dropped when its generation
            // retired). Clearing the bookkeeping without consuming the signal orphans it: ownership
            // alone cannot free this slot, because the ownership release rule - the image being
            // acquired again - proves a previous present was consumed, and a dropped borrow has no
            // present. Drain the signal here, at the one point every borrow release passes, and give
            // the slot back: the drain is the wait that makes the semaphore reusable.
            drainUnconsumedAcquire(this.presentAcquireSemaphoreUsed);
            synchronized (this.presentAcquireLock) {
                for (int slot = 0; slot < this.presentAcquireSemaphores.length; slot++) {
                    if (this.presentAcquireSemaphores[slot] == this.presentAcquireSemaphoreUsed) {
                        this.presentAcquireOwnerImage[slot] = -1L;
                    }
                }
            }
        }
        this.presentAcquireWaitPending = false;
        this.presentAcquireSemaphoreUsed = VK_NULL_HANDLE;
        // The tracked layout goes back to describing the owned image, which nothing touched while the
        // borrow was live.
        this.colorImageLayout = this.ownedColorImageLayout;
    }

    @Override
    public long presentAcquireSemaphore() {
        if (!this.presentAcquireWaitPending) {
            return VK_NULL_HANDLE;
        }
        this.presentAcquireWaitPending = false;
        return this.presentAcquireSemaphoreUsed;
    }

    /**
     * Takes back a handed-out acquire wait whose submission never reached the queue (BH1-2): the
     * pending flag is the one bit every later consumer keys on - the next submission and the present
     * path read it through {@link #presentAcquireSemaphore()}, and {@link #releasePresentBorrow()}
     * drains only while it stands - so restoring it returns the semaphore to all three. A borrow
     * that already ended, or a hand-out that never happened, has nothing to take back.
     */
    @Override
    public void facet$restorePresentAcquireWait() {
        if (this.presentBorrow != null && this.presentAcquireSemaphoreUsed != VK_NULL_HANDLE) {
            this.presentAcquireWaitPending = true;
        }
    }

    /**
     * {@return whether the current acquire semaphore pool already covers {@code imageCount}} without
     * needing recreation: a pool grown past {@code imageCount} by {@link #growPresentAcquirePool()}
     * stays valid for the same swapchain image count instead of thrashing every frame.
     */
    static boolean presentAcquirePoolSatisfies(int poolTargetImageCount, int currentLength, int imageCount) {
        return imageCount > 0 && poolTargetImageCount == imageCount && currentLength >= imageCount;
    }

    /**
     * Sizes the acquire semaphore pool to the lender's image count. A pool of the previous size is retired
     * through the retire queue rather than destroyed in place: a replaced semaphore can still be the one a
     * queued submission waits on, the same hazard the swapchain's own pool replacement guards against.
     *
     * @return whether a usable pool exists
     */
    private boolean ensurePresentAcquirePool(int imageCount) {
        if (imageCount <= 0) {
            return false;
        }
        if (presentAcquirePoolSatisfies(this.poolTargetImageCount, this.presentAcquireSemaphores.length, imageCount)) {
            return true;
        }
        VkDevice device = this.context.device();
        long[] created = new long[imageCount];
        try (MemoryStack stack = stackPush()) {
            org.lwjgl.vulkan.VkSemaphoreCreateInfo semaphoreInfo = org.lwjgl.vulkan.VkSemaphoreCreateInfo
                    .calloc(stack).sType$Default();
            LongBuffer pointer = stack.mallocLong(1);
            for (int i = 0; i < imageCount; i++) {
                int result = org.lwjgl.vulkan.VK10.vkCreateSemaphore(device, semaphoreInfo, null, pointer);
                if (result != VK_SUCCESS) {
                    for (int j = 0; j < i; j++) {
                        org.lwjgl.vulkan.VK10.vkDestroySemaphore(device, created[j], null);
                    }
                    return false;
                }
                created[i] = pointer.get(0);
            }
        }
        long[] replaced = this.presentAcquireSemaphores;
        this.presentAcquireSemaphores = created;
        this.presentAcquireOwnerImage = new long[imageCount];
        java.util.Arrays.fill(this.presentAcquireOwnerImage, -1L);
        this.presentAcquireCursor = 0;
        this.poolTargetImageCount = imageCount;
        if (replaced.length > 0) {
            final long[] retired = replaced;
            VulkanRetireQueue.retire(device.address(), () -> {
                for (long semaphore : retired) {
                    org.lwjgl.vulkan.VK10.vkDestroySemaphore(device, semaphore, null);
                }
            });
        }
        return true;
    }

    /** Grows the acquire pool by one semaphore when every slot is owned, with its ownership slot. */
    private boolean growPresentAcquirePool() {
        VkDevice device = this.context.device();
        long created;
        try (MemoryStack stack = stackPush()) {
            org.lwjgl.vulkan.VkSemaphoreCreateInfo semaphoreInfo = org.lwjgl.vulkan.VkSemaphoreCreateInfo
                    .calloc(stack).sType$Default();
            LongBuffer pointer = stack.mallocLong(1);
            if (org.lwjgl.vulkan.VK10.vkCreateSemaphore(device, semaphoreInfo, null, pointer)
                    != VK_SUCCESS) {
                return false;
            }
            created = pointer.get(0);
        }
        long[] pool = new long[this.presentAcquireSemaphores.length + 1];
        System.arraycopy(this.presentAcquireSemaphores, 0, pool, 0,
                this.presentAcquireSemaphores.length);
        pool[pool.length - 1] = created;
        this.presentAcquireSemaphores = pool;
        long[] owners = new long[pool.length];
        java.util.Arrays.fill(owners, -1L);
        System.arraycopy(this.presentAcquireOwnerImage, 0, owners, 0,
                this.presentAcquireOwnerImage.length);
        this.presentAcquireOwnerImage = owners;
        return true;
    }

    /**
     * Replaces one pool slot's semaphore with a fresh one, retiring the old through the retire queue:
     * a pending wait may still name it. Used after a failed acquire, which may leave its semaphore
     * signaled. If the replacement cannot be created the old semaphore stays - a degraded pool beats
     * an empty slot.
     */
    private void replacePresentAcquireSemaphore(int slot) {
        VkDevice device = this.context.device();
        long created;
        try (MemoryStack stack = stackPush()) {
            org.lwjgl.vulkan.VkSemaphoreCreateInfo semaphoreInfo = org.lwjgl.vulkan.VkSemaphoreCreateInfo
                    .calloc(stack).sType$Default();
            LongBuffer pointer = stack.mallocLong(1);
            if (org.lwjgl.vulkan.VK10.vkCreateSemaphore(device, semaphoreInfo, null, pointer)
                    != VK_SUCCESS) {
                return;
            }
            created = pointer.get(0);
        }
        final long retired = this.presentAcquireSemaphores[slot];
        this.presentAcquireSemaphores[slot] = created;
        VulkanRetireQueue.retire(device.address(),
                () -> org.lwjgl.vulkan.VK10.vkDestroySemaphore(device, retired, null));
    }


    @Override
    public void recordAcquireBarriers(VkCommandBuffer commandBuffer) {
        recordAcquireBarriers(commandBuffer, true);
    }

    /**
     * The acquire for a window whose pass may not attach the frame image at all.
     * <p>
     * An off-target window (a mod's own framebuffer, the entity outline, GregTech's bloom chain) records its pass
     * against one of the owned pairs, so the frame image is neither attached nor written by it. The two layout
     * barriers this method used to record unconditionally - GENERAL to the attachment layout and back - were then a
     * matched pair around a pass that never touched the image: 26 {@code vkCmdPipelineBarrier} calls a frame on the
     * measured scene, where 13 of 23 windows are GregTech's post chain. Skipping both leaves the image in GENERAL,
     * which is exactly where the release leaves it, so the next window that does attach it finds the layout it
     * expects.
     * <p>
     * The clear path is the one thing that still needs the attachment layout, so it is asked first: a window with a
     * game clear pending (or an image that has never been cleared) keeps the full acquire. The caller passes the same
     * answer to {@link #recordReleaseBarriers(VkCommandBuffer, boolean)}, so the two are always a pair.
     *
     * @param frameImageAttached whether this window's pass attaches the frame image (or a clear needs its layout)
     */
    public void recordAcquireBarriers(VkCommandBuffer commandBuffer, boolean frameImageAttached) {
        // The converter boundary (fp2 rerun #11, the VUID 09553 family):
        // every pass begin in the frame's unified buffer is preceded by this
        // acquire - the terrain layers, the Lane 2 windows and the
        // coordinator's pack recording all enter here - and the barriers
        // recorded below, and the pass begin that follows them, are invalid
        // inside a dynamic rendering instance. The converter may hold its
        // coalesced main instance open in this buffer (its draws arrive in
        // game phases, between the machinery's own recordings), so the
        // instance ends here, before the first barrier records; the next
        // converter entrance reopens it through the resume construction.
        DirectGlFrameBridge.closeConverterRendering(commandBuffer);
        // Guard seat for the W2-16 deferred release (q-facet-v040-1032): a release deferred by an earlier
        // window of this frame must be recorded before this acquire's barriers, because the acquire's
        // premise is the released layout/owner state. Placing the discharge here covers every acquire call
        // site (the Lane 2 window seats and the coordinator's pack seat) with one ordering guarantee.
        // When both the deferred release and this acquire attach the frame image in steady-state render
        // layouts (self-transitions, !firstAcquire), the acquire barrier below
        // immediately records a CONSUMER_STAGES -> RENDER_STAGES memory barrier whose srcStage and
        // srcAccessMask are a strict superset of the deferred release's barrier; absorbing the obligation
        // eliminates a redundant back-to-back vkCmdPipelineBarrier with zero commands between them.
        if (canAbsorbDeferredReleaseIntoAcquire(frameImageAttached)) {
            this.deferredReleaseOwed = false;
        } else {
            dischargeDeferredRelease(commandBuffer);
        }
        if (frameImageAttached) {
            if (hasLivePresentBorrow()) {
                this.borrowedColorWritten = true;
                // #1494 instr: record the attach *declaration* separately from any real
                // pass begin on the borrowed image (Discrim1494PresentProbe), so a leg can
                // tell a gate pass on declaration alone from content actually recorded.
                if (Discrim1494PresentProbe.enabled()) {
                    Discrim1494PresentProbe.noteAttachDeclare(FramebufferClearState.current().hasPending()
                            || mainClearLatched() || this.neverCleared);
                }
            } else {
                this.ownedColorWritten = true; // #1494: an attach on the owned image is a write
            }
            recordLayoutBarriers(commandBuffer, false);
            this.firstAcquire = false;
            noteColorImageLayout(commandBuffer, COLOR_RENDER_LAYOUT);
            this.depthImageLayout = DEPTH_RENDER_LAYOUT;
        }
        applyGameClears(commandBuffer);
        boolean colourClearRecorded = this.lastClearsRecordedColour;
        if (!hasLivePresentBorrow() && colourClearRecorded) {
            // #1494: a colour clear recorded into the owned image is a write even when no
            // pass attached it (a frame that only clears still has content to serve).
            this.ownedColorWritten = true;
        }
        if (hasLivePresentBorrow()) {
            // #1494 seat G': the borrow clear gate's state advances with what this
            // acquire actually recorded - a colour clear into the borrowed image
            // closes the gate, and a content pass beginning without one does too.
            if (colourClearRecorded) {
                this.borrowColourClearApplied = true;
            } else if (frameImageAttached) {
                this.borrowContentBegun = true;
            }
        }
    }

    /**
     * {@return whether this window's acquire has to move the frame image into its attachment layout}.
     * <p>
     * True when the image has never been cleared (the first attachment loads it) or when a game clear is waiting to
     * be applied to it - {@link #applyGameClears} records its clear in the attachment layout, so a window that skips
     * the acquire must not be one that carries a clear. The answer is read before the window records, because the
     * release has to make the same decision.
     * <p>
     * The waiting clear is not only the stub's: a main clear latched at a framebuffer change sits in the GLSM clear
     * table with the stub already empty, and on the replay worker it is the installed override. Both are applied by
     * the same {@link #applyGameClears}, so both keep the acquire - read through {@link #mainClearLatched()}, the
     * same reading {@link #mainClearWaiting()} makes, so a waiting main clear always keeps the acquire. The stub term
     * stays the whole pending mask, whoever owns it: this answer may be wider than {@link #mainClearWaiting()}, never
     * narrower.
     */
    public boolean frameImageAcquireNeeded() {
        return facet$frameImageAcquireNeeded(this.neverCleared, FramebufferClearState.current().hasPending(),
                mainClearLatched());
    }

    /**
     * {@return whether the acquire has to move the frame image}, from its three reasons: the image was never
     * cleared, the stub holds a clear (of any framebuffer), or a main clear is latched for this image. Pure.
     */
    static boolean facet$frameImageAcquireNeeded(boolean neverCleared, boolean stubPending,
                                                 boolean mainClearLatched) {
        return neverCleared || stubPending || mainClearLatched;
    }

    private GlsmFrameState.PendingClear replayGlsmClearOverride;
    private volatile Thread replayGlsmClearThread;
    /** Worker thread only: a queued frame is replaying (see {@link #beginPacketReplay()}). */
    private boolean replayingPacket;

    /** Wave 15: consumes any pending GLSM clear on the MC thread for deferred worker replay. */
    GlsmFrameState.PendingClear consumeGlsmClearOnMainThread() {
        if (this.glsmFrameState == null) {
            return null;
        }
        return this.glsmFrameState.clearState().consume(this.glsmFrameIdentity.getAsLong());
    }

    /** Wave 15: installs the snapshotted GLSM clear before worker-thread acquire/clear replay. */
    void installReplayGlsmClear(GlsmFrameState.PendingClear pending) {
        this.replayGlsmClearOverride = pending;
        this.replayGlsmClearThread = Thread.currentThread();
    }

    /** Wave 15: clears the worker-thread GLSM clear override after replay. */
    void clearReplayGlsmClear() {
        this.replayGlsmClearOverride = null;
        if (!this.replayingPacket) {
            this.replayGlsmClearThread = null;
        }
    }

    /**
     * Opens the replay of one queued frame: until {@link #endPacketReplay()} the calling worker answers from its
     * override alone, so a clear the game thread latched for a later frame stays in the table for that frame.
     */
    void beginPacketReplay() {
        this.replayingPacket = true;
        installReplayGlsmClear(null);
    }

    void endPacketReplay() {
        this.replayingPacket = false;
        clearReplayGlsmClear();
    }

    /** {@return whether a {@code glClear} of this image was issued, or latched, and not recorded yet}. */
    boolean mainClearWaiting() {
        return this.neverCleared || FramebufferClearState.current().pendingBelongsToMain() || mainClearLatched();
    }

    /**
     * {@return whether a main clear is latched for this image}: the override installed for the replay worker on the
     * thread that installed it, the GLSM clear table's record under the frame identity everywhere else - the same
     * source {@link #applyGameClears} takes the latch from on that thread.
     */
    private boolean mainClearLatched() {
        if (Thread.currentThread() == this.replayGlsmClearThread) {
            return this.replayGlsmClearOverride != null;
        }
        return this.glsmFrameState != null
                && this.glsmFrameState.clearState().hasPending(this.glsmFrameIdentity.getAsLong());
    }

    /**
     * The owner state a recording mutates, so a recording that is thrown away can put it back (BH-26).
     * <p>
     * {@link #recordAcquireBarriers} does not only record: it also advances this object's idea of the world - the
     * first-acquire flag, the two image layouts, the "never cleared" flag, the latched clear it consumes, and both
     * pairs' acquired flags. When the command buffer is reset before any submission (the backend's abort path), the
     * recorded commands are gone but those flags stayed advanced, so the re-record skipped the first transition and
     * the clear it had already consumed. The snapshot is taken before the record and handed back on the abort.
     */
    public static final class RecordingSnapshot {
        private boolean firstAcquire;
        private boolean neverCleared;
        private int colorImageLayout;
        private int depthImageLayout;
        private int ownedColorImageLayout;
        private boolean borrowedColorWritten;
        private boolean ownedColorWritten;
        private boolean borrowColourClearApplied;
        private boolean borrowContentBegun;
        // GLSM stage 2 (S2-2): the frame latch's ClearState record, and the applied count its
        // consumption moved, captured and restored as a pair.
        private GlsmFrameState.PendingClear glsmLatched;
        private long glsmAppliedTotal;
        private boolean glsmSnapshot;
        private boolean defaultAcquired;
        private boolean deferredReleaseOwed;
        // Parallel arrays, not two boxed maps: a snapshot is taken for every window flush (~10 a frame) and covers
        // every chain pair, while a rollback that reads it back is rare.
        private int chainCount;
        // The pairs themselves, not their identities: a pair can change identity after the snapshot.
        private Pair[] chain;
        private boolean[] chainAcquired;
        private int[] chainColorLayouts;
    }

    /**
     * Fills {@code snapshot} (or a new one when null) and returns it. The window flush takes one snapshot per window
     * (~10 a frame); reusing the object keeps its chain arrays too - they are grown only when more pairs appear.
     */
    public RecordingSnapshot snapshotRecording(RecordingSnapshot snapshot) {
        if (snapshot == null) {
            snapshot = new RecordingSnapshot();
        }
        snapshot.firstAcquire = this.firstAcquire;
        snapshot.neverCleared = this.neverCleared;
        snapshot.colorImageLayout = this.colorImageLayout;
        snapshot.depthImageLayout = this.depthImageLayout;
        snapshot.ownedColorImageLayout = this.ownedColorImageLayout;
        snapshot.borrowedColorWritten = this.borrowedColorWritten;
        snapshot.ownedColorWritten = this.ownedColorWritten;
        snapshot.borrowColourClearApplied = this.borrowColourClearApplied;
        snapshot.borrowContentBegun = this.borrowContentBegun;
        if (this.glsmFrameState != null) {
            snapshot.glsmLatched = this.glsmFrameState.clearState()
                    .peek(this.glsmFrameIdentity.getAsLong());
            snapshot.glsmAppliedTotal = this.glsmFrameState.clearState().appliedTotal();
            snapshot.glsmSnapshot = true;
        } else {
            snapshot.glsmSnapshot = false;
            snapshot.glsmLatched = null;
        }
        snapshot.defaultAcquired = this.defaultPair.acquired;
        snapshot.deferredReleaseOwed = this.deferredReleaseOwed;
        int size = this.chainPairs.size();
        if (snapshot.chain == null || snapshot.chain.length < size) {
            snapshot.chain = new Pair[size];
            snapshot.chainAcquired = new boolean[size];
            snapshot.chainColorLayouts = new int[size];
        }
        int n = 0;
        it.unimi.dsi.fastutil.objects.ObjectIterator<it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<Pair>> it =
                this.chainPairs.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<Pair> entry = it.next();
            Pair pair = entry.getValue();
            snapshot.chain[n] = pair;
            snapshot.chainAcquired[n] = pair.acquired;
            snapshot.chainColorLayouts[n] = pair.colorImageLayout;
            n++;
        }
        snapshot.chainCount = n;
        return snapshot;
    }

    /**
     * Puts the owner state back to what {@link #snapshotRecording} saw, because the commands that advanced it were
     * never submitted. Counted ({@code recordingRollbacks}) so a run says how often a recording was discarded.
     */
    public void rollbackRecording(RecordingSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        this.firstAcquire = snapshot.firstAcquire;
        this.neverCleared = snapshot.neverCleared;
        this.colorImageLayout = snapshot.colorImageLayout;
        this.depthImageLayout = snapshot.depthImageLayout;
        this.ownedColorImageLayout = snapshot.ownedColorImageLayout;
        this.borrowedColorWritten = snapshot.borrowedColorWritten;
        this.ownedColorWritten = snapshot.ownedColorWritten;
        this.borrowColourClearApplied = snapshot.borrowColourClearApplied;
        this.borrowContentBegun = snapshot.borrowContentBegun;
        if (snapshot.glsmSnapshot && this.glsmFrameState != null) {
            this.glsmFrameState.clearState().restore(this.glsmFrameIdentity.getAsLong(),
                    snapshot.glsmLatched);
            this.glsmFrameState.clearState().restoreAppliedTotal(snapshot.glsmAppliedTotal);
        }
        this.defaultPair.acquired = snapshot.defaultAcquired;
        this.deferredReleaseOwed = snapshot.deferredReleaseOwed;
        for (int i = 0; i < snapshot.chainCount; i++) {
            Pair pair = snapshot.chain[i];
            pair.acquired = snapshot.chainAcquired[i];
            pair.colorImageLayout = snapshot.chainColorLayouts[i];
        }
        this.recordingRollbacks++;
    }

    /** Recordings discarded before submission and rolled back (BH-26). */
    private int recordingRollbacks;

    /*
     * W2-16 remainder (q-facet-v040-1032): deferred release obligation. On the unified-buffer window path
     * (frameBufferOpen) a window's release barrier pair performs no layout transition in steady state - it is
     * purely the visibility dependency - so consecutive windows in one frame each pay it for nothing the next
     * window's acquire does not re-establish. The window path therefore defers its release into this obligation
     * instead of recording it, and the obligation is discharged exactly once: at the frame boundary
     * (FrameCoordinator.facet$finishFrameBuffer, the main seat) or, if the same target is acquired again first,
     * at the head of recordAcquireBarriers (the guard seat, covering every acquire call site). The obligation
     * lives on the target, not the window, and endFrame() must not clear it: a window's endFrame runs per window,
     * so clearing there would evaporate the obligation before the boundary seat can record it.
     */
    private boolean deferredReleaseOwed;
    private boolean deferredReleaseFrameImageAttached;

    /** Defers this window's release: the barrier pair is recorded later by {@link #dischargeDeferredRelease}. */
    public void deferReleaseBarriers(boolean frameImageAttached) {
        this.deferredReleaseOwed = true;
        this.deferredReleaseFrameImageAttached = frameImageAttached;
    }

    /** {@return whether a deferred release is still owed}. */
    public boolean hasDeferredReleaseOwed() {
        return this.deferredReleaseOwed;
    }

    boolean canAbsorbDeferredReleaseIntoAcquire(boolean frameImageAttached) {
        return this.deferredReleaseOwed
                && this.deferredReleaseFrameImageAttached
                && frameImageAttached
                && !this.firstAcquire
                && layoutsAreSelfTransitions(
                        this.colorImageLayout, COLOR_RENDER_LAYOUT,
                        this.depthImageLayout, DEPTH_RENDER_LAYOUT);
    }

    /**
     * Records the deferred release into {@code commandBuffer} and clears the obligation. A no-op when nothing
     * is owed, so both discharge seats can call it unconditionally.
     */
    public void dischargeDeferredRelease(VkCommandBuffer commandBuffer) {
        if (!this.deferredReleaseOwed) {
            return;
        }
        boolean attached = this.deferredReleaseFrameImageAttached;
        this.deferredReleaseOwed = false;
        recordReleaseBarriers(commandBuffer, attached);
    }

    /** Drops the obligation without recording it: the recording that carried it was discarded unsubmitted. */
    void dropDeferredRelease() {
        this.deferredReleaseOwed = false;
    }

    /** {@return how many recordings were discarded and rolled back}. */
    public int recordingRollbacks() {
        return this.recordingRollbacks;
    }

    /*
     * Depth-only pending clear attribution (q-facet-v040-0769, item 20-継): the pending route's half
     * of the census Lane2ImmediateRecorder keeps for depth-only main clears. A depth-only clear the
     * queue refused stays pending and is applied here, at the next window acquire; these counters say
     * how many of those applications happened, with which resolved depth value, and how many the
     * pack clear gate suppressed instead. The first few print individually as
     * FACET_DEPTH_CLEAR_APPLY.
     */
    private long depthOnlyPendingAppliedZero;
    private long depthOnlyPendingAppliedNonZero;
    private long depthOnlyPendingSuppressed;
    private long depthClearApplyPrints;

    /** {@return depth-only pending clears applied at an acquire, split by resolved depth value}. */
    public String depthOnlyPendingClearSummary() {
        return "applied0=" + this.depthOnlyPendingAppliedZero
                + " appliedNon0=" + this.depthOnlyPendingAppliedNonZero
                + " suppressed=" + this.depthOnlyPendingSuppressed;
    }

    private void noteDepthOnlyPendingApplied(double depthValue, boolean latched) {
        if (depthValue == 0.0D) {
            this.depthOnlyPendingAppliedZero++;
        } else {
            this.depthOnlyPendingAppliedNonZero++;
        }
        if (this.depthClearApplyPrints < 24) {
            this.depthClearApplyPrints++;
            System.out.println("[Facet] FACET_DEPTH_CLEAR_APPLY route=pending-acquire latched=" + latched
                    + " depth=" + depthValue);
        }
    }

    /** Clears dropped because they named one of the game's own framebuffers rather than the delivered frame. */
    private int gameClearsDroppedForeignTarget;
    /** The last such clear's framebuffer name, so the drop is attributable. */
    private int lastDroppedClearOwner;

    /** {@return clears dropped because they named one of the game's own framebuffers, not the delivered frame}. */
    public int gameClearsDroppedForeignTargetCount() {
        return this.gameClearsDroppedForeignTarget;
    }

    /** {@return the framebuffer name of the last dropped clear}, or -1 when none was dropped. */
    public int lastDroppedClearOwnerName() {
        return this.lastDroppedClearOwner;
    }

    /** Scratch for the clear colour a replay reads; refilled before every use. */
    private final float[] clearColourScratch = new float[4];

    /**
     * Scratch for the masked-clear colour and its single colour view (#1822 next51).
     * {@link MaskedClearDraw#recordDynamic} reads both synchronously - the colour into
     * push constants, the view into the attachment list - and retains neither, and
     * nothing reachable from it re-enters a masked clear on this target, so one
     * instance pair, refilled before every use, cannot alias across clears.
     */
    private final float[] maskedClearColourScratch = new float[4];

    private final long[] maskedClearViewScratch = new long[1];

    /**
     * Scratches for the borrow-to-owned materialization blit's source and destination
     * offsets (#1822 next61). {@link #materializeBorrowedColorToOwned} refills both in
     * place through {@code facet$borrowMaterializeSourceOffsetsInto} /
     * {@code facet$borrowMaterializeDestOffsetsInto} and reads all four components of
     * each synchronously into the stack {@code VkImageBlit} offsets before
     * {@code vkCmdBlitImage}; neither array is retained, and the materialization does
     * not re-enter itself, so one instance pair cannot alias across materializations.
     * Source and destination get separate scratches because both stay live until the
     * blit region is fully written.
     */
    private final int[] borrowMaterializeSrcOffsetsScratch = new int[4];

    private final int[] borrowMaterializeDstOffsetsScratch = new int[4];

    /** Fills {@code scratch} with {@code rgba}'s colour and the masked form's alpha of 1. */
    static float[] fillMaskedClearColour(float[] scratch, float[] rgba) {
        scratch[0] = rgba[0];
        scratch[1] = rgba[1];
        scratch[2] = rgba[2];
        scratch[3] = 1.0f;
        return scratch;
    }

    /** Fills {@code scratch} as the single-view array naming {@code view}. */
    static long[] fillSingleView(long[] scratch, long view) {
        scratch[0] = view;
        return scratch;
    }

    /**
     * Fills {@code scratch} as a masked pair clear's view array (#1822 next60):
     * the pair's own colour view at slot 0, then the first {@code extraCount}
     * extra views. The array's length is part of the value -
     * {@link MaskedClearDraw#recordDynamic} reads it as the attachment count -
     * so the caller sizes the scratch exactly and this fill writes every slot.
     */
    static long[] fillMaskedClearViews(long[] scratch, long colorView, long[] extraViews,
                                       int extraCount) {
        scratch[0] = colorView;
        for (int i = 0; i < extraCount; i++) {
            scratch[i + 1] = extraViews[i];
        }
        return scratch;
    }

    /**
     * Clears what the game asked {@code glClear} to clear while no GL framebuffer existed to clear.
     * <p>
     * This is not a nicety: a depth buffer that is never cleared holds undefined values for the whole session, and
     * every draw that tests depth against them fails, which is a frame of nothing rather than a wrong pixel. The
     * request is carried over from the stub because {@code glClear} is the game's, not ours - the colour it names is
     * the sky or the menu background, and the depth is what makes the next draw's test meaningful.
     * <p>
     * A latched clear - one the game issued while its own main framebuffer was bound - is preferred, and carries the
     * colour and depth of the moment it was asked for. The live read is the fallback for a clear that was issued with
     * no binding change after it, and it is the path that used to run always: it reads {@code glClearColor} at the
     * acquire, one frame late, which is how the entity-outline framebuffer's transparent black came to clear the
     * delivered image (the black region). Both counts are reported, so a run says which path its frames took.
     * <p>
     * The image is in {@link #COLOR_RENDER_LAYOUT} here; {@code vkCmdClear*Image} does not accept the
     * attachment layout, so the clear path moves the image to its transfer layout and back.
     */
    /**
     * R-287 F3': the depth value a frame-head main clear uses. While the
     * clip-control ledger is in {@code GL_ZERO_TO_ONE} mode the guest's live
     * clearDepth is read at clear time (FP2's Reversed-Z sets 0.0 during its
     * enable, which may land after the clear was latched); the latched value
     * and the silent default-1.0 fallback do not apply in that mode. Outside
     * the mode the resolution is the historical one: latched value first,
     * then the last main-issued depth, then the live value.
     */
    static double facet$resolveMainDepth(boolean zeroToOne, boolean latched, boolean initializeOnly,
                                         double latchedDepth, double mainLatchedDepth, double liveDepth) {
        if (zeroToOne) {
            return liveDepth;
        }
        if (latched || initializeOnly) {
            return latchedDepth;
        }
        return Double.isNaN(mainLatchedDepth) ? liveDepth : mainLatchedDepth;
    }

    /**
     * R-287 F3': deferred pair clear depth resolution. While the ledger is in
     * {@code GL_ZERO_TO_ONE} mode, read the guest's live clearDepth at clear
     * execution time rather than the value snapshotted at defer time.
     */
    static float facet$resolveDeferredDepth(boolean zeroToOne, float deferredDepth, double liveDepth) {
        return zeroToOne ? (float) liveDepth : deferredDepth;
    }

    private double facet$mainDepthForClear(boolean latched, boolean initializeOnly, double latchedDepth) {
        boolean zeroToOne = ClipControlState.current().depthMode() == ClipControlState.ZERO_TO_ONE;
        double mainDepth = zeroToOne ? Double.NaN
                : FramebufferClearState.current().mainClearValues(this.clearColourScratch);
        double effective = facet$resolveMainDepth(zeroToOne, latched, initializeOnly, latchedDepth,
                mainDepth, FramebufferClearState.current().depth());
        if (zeroToOne) {
            R287DepthCensus.noteMainClear(latchedDepth, effective);
        }
        return effective;
    }

    private void applyGameClears(VkCommandBuffer command) {
        this.lastClearsRecordedColour = false;
        boolean first = this.neverCleared;
        // GLSM stage 2 (S2-2): the latch is the ClearState's pending record for the frame
        // identity, consumed here at the point the pre-stage-2 latch fields were read before
        // stage 5 stage 7 deleted them.
        GlsmFrameState.PendingClear stateLatched = null;
        if (Thread.currentThread() == this.replayGlsmClearThread) {
            stateLatched = this.replayGlsmClearOverride;
            this.replayGlsmClearOverride = null;
        } else if (this.glsmFrameState != null) {
            stateLatched = this.glsmFrameState.clearState()
                    .consume(this.glsmFrameIdentity.getAsLong());
        }
        boolean latched = stateLatched != null;
        // The channel mask this clear was issued under: the latched record carries it; the
        // live path reads the stub's issue-time snapshot, taken here before consumePending
        // spends the latch it belongs to.
        int channelMask = latched ? stateLatched.channelMask
                : FramebufferClearState.current().pendingChannelMask();
        int stencilValue = latched ? stateLatched.stencil
                : FramebufferClearState.current().pendingStencil();
        boolean initializeOnly = false;
        int clears;
        float latchedRed = 0.0F;
        float latchedGreen = 0.0F;
        float latchedBlue = 0.0F;
        float latchedAlpha = 0.0F;
        double latchedDepth = 1.0D;
        if (latched) {
            clears = stateLatched.mask;
            latchedRed = stateLatched.red;
            latchedGreen = stateLatched.green;
            latchedBlue = stateLatched.blue;
            latchedAlpha = stateLatched.alpha;
            latchedDepth = stateLatched.depth;
        } else {
            int owner = FramebufferClearState.current().pendingDrawFbo();
            boolean ownerIsMain = FramebufferClearState.current().pendingBelongsToMain();
            if (owner >= 0 && !ownerIsMain) {
                // The clear names one of the game's own framebuffers. Every non-main identity shares the chain pair,
                // so applying it here wipes whatever another identity drew into that image - measured as the
                // panorama's faces being cleared to white between their draw and the copy that reads them. The clear
                // belongs to an image this path does not own, so it is dropped and counted rather than applied.
                clears = FramebufferClearState.current().consumePending();
                this.gameClearsDroppedForeignTarget++;
                this.lastDroppedClearOwner = owner;
                if (!first) {
                    return;
                }
                // Dropping another target's request must not leave our first attachment load undefined.
                // Initialize this image with its own safe defaults, not the foreign target's live clear values.
                initializeOnly = true;
                clears = 0;
            } else {
                clears = FramebufferClearState.current().consumePending();
            }
        }
        if (clears == 0 && !first) {
            // The game cleared none of its framebuffers this frame, so this image keeps the previous frame's pixels.
            // Counted rather than assumed absent: a frame that draws the world always clears, and a frame that does
            // not is exactly the shape a ghosted picture leaves behind (moving text staying behind the new frame).
            this.framesWithoutClear++;
            return;
        }
        this.neverCleared = false;
        if (latched) {
            this.latchedGameClears++;
        } else {
            this.liveGameClears++;
        }
        // GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT | GL_STENCIL_BUFFER_BIT
        // The frame's depth carries a stencil plane whenever the chosen format has one (the main
        // target's contract since the R-239 ruling), so a stencil-named clear is a real clear of this
        // depth image - it moves the image and clears the stencil aspect alone - not a request to drop.
        // Accum requests still name no image here and must not repaint the colour image.
        boolean color = first || (clears & 0x4000) != 0;
        boolean depth = first || (clears & 0x0100) != 0;
        boolean stencil = first || (clears & 0x0400) != 0;
        boolean depthTouched = depth || stencil;
        // The pack window's clear gate (Q-B ruling, OPUS-PACK-RUNTIME-RULING-2026-11-29):
        // this method is the frame target's own clear seat, so a game clear landing here
        // while the window is open would erase the final the pack recorded into these
        // images - it is dropped (the latch above was already consumed: the drop is the
        // ruling's "suppressed and counted", counted by the gate itself). A colour clear
        // after a promoted frame's window closed is recorded but counted as post-final
        // by the same gate. The first-initialization clear is exempt: it initialises an
        // undefined image, it does not erase a final.
        if (!first && (color || depthTouched)
                && FrameCoordinator.packClearGateAny(color) == FrameCoordinator.PackClearGate.SUPPRESS) {
            if (clears == 0x0100) {
                this.depthOnlyPendingSuppressed++;
            }
            return;
        }
        // The borrow clear gate (#1494 seat G', leg2180): while a present borrow is
        // live, colorImage() is the borrowed swapchain image, and a game colour clear
        // landing after this borrow's initial clear - or after content passes began
        // recording into it - erases the frame's own content out of the image the
        // present is about to serve. The pause-open frame measured exactly this: two
        // post-begin vkCmdClearColorImage recordings from this seat, and the presented
        // image pure black at the audit and at the settle re-read. The colour half is
        // dropped and counted (the latch above was already consumed, the same
        // suppressed-and-counted shape as the pack gate); the depth half proceeds,
        // because the depth image is not presented.
        if (color && facet$suppressBorrowPostContentColourClear(first, hasLivePresentBorrow(),
                this.borrowColourClearApplied, this.borrowContentBegun)) {
            this.borrowPostContentColourClearsSuppressed++;
            color = false;
            if (!depthTouched) {
                return;
            }
        }
        // The Lane 2 capture hold (Sol ruling): a game clear landing inside the
        // capture zone is held with its values resolved now - the latch and pending
        // state above are already consumed, so the held entry is the only copy of
        // this clear. Pack success discards it (the coordinator counts the drop);
        // failure replays it in hold order against the settle's command buffer.
        if (!first && (color || depthTouched) && FrameCoordinator.captureActiveAny()) {
            float[] heldRgba = null;
            if (color) {
                heldRgba = new float[4];
                if (latched || initializeOnly) {
                    heldRgba[0] = latchedRed;
                    heldRgba[1] = latchedGreen;
                    heldRgba[2] = latchedBlue;
                    heldRgba[3] = latchedAlpha;
                } else {
                    FramebufferClearState.current().mainClearValues(heldRgba);
                }
            }
            double heldDepth = 1.0D;
            if (depth) {
                heldDepth = facet$mainDepthForClear(latched, initializeOnly, latchedDepth);
            }
            final boolean heldColor = color;
            final boolean heldDepthFlag = depth;
            final boolean heldStencilFlag = stencil;
            final float[] rgbaSnapshot = heldRgba;
            final double depthSnapshot = heldDepth;
            final int heldChannelMask = channelMask;
            final int heldStencilValue = stencilValue;
            final GllessFrameTarget self = this;
            boolean held = FrameCoordinator.holdEntryAny(new FrameCoordinator.HeldEntry() {
                @Override
                public FrameCoordinator.HeldKind kind() {
                    return FrameCoordinator.HeldKind.CLEAR;
                }

                @Override
                public void onPackSuccess() {
                    // Discarded: the pack frame owns these images now.
                }

                @Override
                public void onPackFailure() {
                    VkCommandBuffer cmd = FrameCoordinator.currentCommandBufferAny();
                    if (cmd != null) {
                        self.replayHeldClear(cmd, heldColor, heldDepthFlag, heldStencilFlag,
                                rgbaSnapshot, depthSnapshot, heldChannelMask, heldStencilValue);
                    }
                }
            });
            if (held) {
                return;
            }
        }
        // A partial channel mask takes the masked form for the colour half: the image stays
        // in GENERAL (no transfer move) and the depth half is untouched by the choice. The
        // first clear is exempt - it initialises an undefined image, and a masked
        // initialisation would leave the masked-off channels undefined for later reads.
        boolean maskedColor = color && !first && MaskedClearDraw.requiresMaskedForm(channelMask);
        try (MemoryStack stack = stackPush()) {
            org.lwjgl.vulkan.VkImageSubresourceRange range =
                    org.lwjgl.vulkan.VkImageSubresourceRange.calloc(stack).levelCount(1).layerCount(1);
            // Both transitions are recorded before either clear: they share the one dependency below, and the
            // colour clear sitting between them used to split them into two barrier calls for no ordering gain.
            // A masked colour clear records no colour transition: its image stays in GENERAL.
            recordGameClearsToTransfer(command, color && !maskedColor, depthTouched);
            if (maskedColor) {
                float[] rgba = this.clearColourScratch;
                if (latched || initializeOnly) {
                    rgba[0] = latchedRed;
                    rgba[1] = latchedGreen;
                    rgba[2] = latchedBlue;
                    rgba[3] = latchedAlpha;
                } else {
                    FramebufferClearState.current().mainClearValues(rgba);
                }
                // Alpha 1 on the same default-framebuffer rule the native clear below states:
                // where the mask names alpha, the masked draw writes 1 there, not the game's
                // clear alpha.
                float[] maskedRgba = fillMaskedClearColour(this.maskedClearColourScratch, rgba);
                recordMaskedColorPreBarrier(command);
                facet$maskedClearDraw().recordDynamic(command, stack,
                        fillSingleView(this.maskedClearViewScratch, colorView()),
                        this.colorFormat, COLOR_RENDER_LAYOUT, channelMask, maskedRgba,
                        this.width, this.height);
            } else if (color) {
                float[] rgba = this.clearColourScratch;
                if (latched || initializeOnly) {
                    rgba[0] = latchedRed;
                    rgba[1] = latchedGreen;
                    rgba[2] = latchedBlue;
                    rgba[3] = latchedAlpha;
                } else {
                    // The frame image is the main framebuffer: its clear uses the values that clear was issued with.
                    FramebufferClearState.current().mainClearValues(rgba);
                }
                org.lwjgl.vulkan.VkClearColorValue value =
                        org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
                value.float32(0, rgba[0]);
                value.float32(1, rgba[1]);
                value.float32(2, rgba[2]);
                // Alpha 1 whatever the game's clear colour says, because this image *is* the default framebuffer.
                // GL's default framebuffer normally has no alpha bits, so the alpha a clear writes there is not
                // observable and every read of it - a copy into a texture, a shader sampling the FBO colour texture -
                // yields 1. Measured on the main menu (round 215): the game clears with (1,1,1,0), this image kept
                // alpha 0, `glCopyTexSubImage2D` carried that 0 into the panorama's DynamicTexture, and the blur and
                // final composite quads there blend with SRC_ALPHA - so they drew nothing at all and the menu's
                // background stayed the cleared white instead of the panorama (menu dump mean=(169,168,169) with the
                // cube visible only where it was drawn directly, against the accepted (98,102,96)).
                value.float32(3, 1.0f);
                range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                org.lwjgl.vulkan.VK10.vkCmdClearColorImage(command, colorImage(),
                        DEPTH_TRANSFER_LAYOUT, value, range);
                // #1494 K8: while a borrow is live colorImage() IS the borrowed
                // image, so this game clear is one of the seat G' recordings.
                if (Discrim1494PresentProbe.enabled() && borrowedPresentImage() != null) {
                    Discrim1494PresentProbe.notePostBeginClear(
                            Discrim1494PresentProbe.CLEAR_COLOR_IMAGE, "GllessFrameTarget.applyGameClears");
                }
            }
            if (depthTouched) {
                double depthValue = facet$mainDepthForClear(latched, initializeOnly, latchedDepth);
                if (!first && clears == 0x0100) {
                    noteDepthOnlyPendingApplied(depthValue, latched);
                }
                org.lwjgl.vulkan.VkClearDepthStencilValue value =
                        org.lwjgl.vulkan.VkClearDepthStencilValue.calloc(stack);
                value.depth((float) depthValue).stencil(stencilValue);
                range.aspectMask(facet$gameClearAspect(depth, stencil,
                        VulkanDepthFormat.chosen(this.context.physicalDevice())));
                org.lwjgl.vulkan.VK10.vkCmdClearDepthStencilImage(command, this.depthImage, DEPTH_TRANSFER_LAYOUT,
                        value, range);
            }
            if (maskedColor) {
                recordMaskedFrameClearToAttachment(command, depthTouched);
            } else {
                recordClearToAttachment(command, color, depthTouched);
            }
            if (color) {
                this.colourClears++;
            }
        }
        this.lastClearsRecordedColour = color;
    }

    /**
     * The barrier a masked frame clear records before its draw: the ordering the native
     * path gets from the colour image's transfer move, without the move. {@code GENERAL} to
     * {@code GENERAL} - the dependency is the content: every prior attachment, transfer and
     * shader access (the transfer move's own source set) completes and is made available
     * before the draw's colour-attachment writes. The destination scope is the one stage
     * that access happens in ({@link #maskedColorPreBarrierDstStage()}), not the whole
     * consumer set: the source side keeps the full set because its accesses span it.
     */
    private void recordMaskedColorPreBarrier(VkCommandBuffer command) {
        // GENERAL-to-GENERAL in the frame target's terms (COLOR_RENDER_LAYOUT on both sides): a pure
        // self-transition, so the dependency is recorded as one memory barrier (harvest B2).
        try (MemoryStack stack = stackPush()) {
            recordSelfTransitionMemoryBarrier(command, stack, CONSUMER_STAGES,
                    maskedColorPreBarrierDstStage(), colorToTransferSrcAccessMask(),
                    VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        }
    }

    /**
     * The masked form's hand-back for the frame image, mirroring
     * {@link #recordClearToAttachment}: the colour image never left {@link #COLOR_RENDER_LAYOUT}, so its
     * barrier is the visibility half alone - the draw's colour-attachment writes published
     * to the same consumers the native hand-back names (attachment, transfer read, shader
     * read) - and the depth half is the native one's, from the transfer layout the depth
     * clear used to the attachment layout. The source scope is the stages the accesses it
     * publishes happen in ({@link #maskedClearToAttachmentSrcStage(boolean)}); the
     * destination side keeps the full consumer set because its accesses span it.
     */
    private void recordMaskedFrameClearToAttachment(VkCommandBuffer command, boolean depth) {
        if (!depth) {
            // Colour only, and its barrier below is COLOR_RENDER_LAYOUT to itself: a pure
            // self-transition, recorded as one memory barrier (harvest B2). With depth the depth
            // half owes a real transition and the pair keeps the image form.
            try (MemoryStack stack = stackPush()) {
                recordSelfTransitionMemoryBarrier(command, stack, maskedClearToAttachmentSrcStage(false),
                        CONSUMER_STAGES, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                        VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_SHADER_READ_BIT);
            }
            return;
        }
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barriers =
                    VkImageMemoryBarrier.calloc(depth ? 2 : 1, stack);
            VkImageMemoryBarrier colorBarrier = barriers.get(0);
            colorBarrier.sType$Default().image(colorImage())
                    .oldLayout(COLOR_RENDER_LAYOUT).newLayout(COLOR_RENDER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_SHADER_READ_BIT);
            colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            if (depth) {
                VkImageMemoryBarrier depthBarrier = barriers.get(1);
                depthBarrier.sType$Default().image(this.depthImage)
                        .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(DEPTH_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                                | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
                // Same 03320 rule as the pair hand-back: the native recordClearToAttachment
                // names depthAspectMask() for this exact transition; a depth-only mask on a
                // D32_SFLOAT_S8_UINT image is invalid.
                depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            }
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, maskedClearToAttachmentSrcStage(depth),
                    CONSUMER_STAGES, 0, null, null, barriers);
        }
    }

    /**
     * Replays one clear held by the Lane 2 capture, with the values resolved when
     * it was held: the same transitions and clear commands {@link #applyGameClears}
     * records, against the settle's command buffer.
     */
    void replayHeldClear(VkCommandBuffer command, boolean color, boolean depth, boolean stencil,
                         float[] rgba, double depthValue, int channelMask, int stencilValue) {
        boolean depthTouched = depth || stencil;
        // The held clear was resolved at hold time, channel mask included; a partial mask
        // takes the masked form here exactly as the live path would have.
        boolean maskedColor = color && MaskedClearDraw.requiresMaskedForm(channelMask);
        try (MemoryStack stack = stackPush()) {
            org.lwjgl.vulkan.VkImageSubresourceRange range =
                    org.lwjgl.vulkan.VkImageSubresourceRange.calloc(stack).levelCount(1).layerCount(1);
            recordGameClearsToTransfer(command, color && !maskedColor, depthTouched);
            if (maskedColor) {
                // Alpha 1, on the same default-framebuffer rule as the live path.
                float[] maskedRgba = fillMaskedClearColour(this.maskedClearColourScratch, rgba);
                recordMaskedColorPreBarrier(command);
                facet$maskedClearDraw().recordDynamic(command, stack,
                        fillSingleView(this.maskedClearViewScratch, colorView()),
                        this.colorFormat, COLOR_RENDER_LAYOUT, channelMask, maskedRgba,
                        this.width, this.height);
            } else if (color) {
                org.lwjgl.vulkan.VkClearColorValue value =
                        org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
                value.float32(0, rgba[0]);
                value.float32(1, rgba[1]);
                value.float32(2, rgba[2]);
                // Alpha 1, on the same default-framebuffer rule as the live path.
                value.float32(3, 1.0f);
                range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                org.lwjgl.vulkan.VK10.vkCmdClearColorImage(command, colorImage(),
                        DEPTH_TRANSFER_LAYOUT, value, range);
            }
            if (depthTouched) {
                org.lwjgl.vulkan.VkClearDepthStencilValue value =
                        org.lwjgl.vulkan.VkClearDepthStencilValue.calloc(stack);
                value.depth((float) depthValue).stencil(stencilValue);
                range.aspectMask(facet$gameClearAspect(depth, stencil,
                        VulkanDepthFormat.chosen(this.context.physicalDevice())));
                org.lwjgl.vulkan.VK10.vkCmdClearDepthStencilImage(command, this.depthImage,
                        DEPTH_TRANSFER_LAYOUT, value, range);
            }
            if (maskedColor) {
                recordMaskedFrameClearToAttachment(command, depthTouched);
            } else {
                recordClearToAttachment(command, color, depthTouched);
            }
            if (color) {
                this.colourClears++;
            }
        }
    }

    /**
     * How many of this image's clears named the colour buffer.
     * <p>
     * The frame's colour clear is the one that erases whatever was drawn before it, and the sky plane is the frame's
     * first draw: a colour clear that lands after it leaves the clear colour in the sky band, which is the fog colour -
     * the same value a fully fogged plane would have. The count beside the draw is what tells those apart without a
     * second guess, and it is cumulative like {@link #clearsApplied()} so a caller compares two readings.
     */
    public int colourClearsApplied() {
        return this.colourClears;
    }

    /**
     * Moves the images {@link #applyGameClears} is about to clear into the transfer layout those clears need, in
     * one {@code vkCmdPipelineBarrier} when both are cleared.
     * <p>
     * The colour and depth transitions are the same dependency - {@code ALL_COMMANDS} to {@code TRANSFER} - on two
     * images of one frame, the same shape {@code Pair.toTransfer} already fuses for the pair clear. They used to be
     * two calls, one per image, with the colour clear recorded between them; both clears that follow are
     * {@code TRANSFER}-stage writes, so recording the depth transition before the colour clear changes no ordering
     * the GPU has to honour, and it waits for less, because the barrier's source stage is {@code ALL_COMMANDS} and
     * the colour clear has not been recorded yet. Everything that can have touched either image before - earlier
     * windows' attachment and depth tests and writes, an earlier clear - is covered by {@code ALL_COMMANDS}.
     * <p>
     * The colour half moves a GENERAL image to the transfer layout a clear uses, after whatever touched it before.
     * Colour clears run in TRANSFER_DST_OPTIMAL instead of GENERAL, which lets Intel's driver use a CCS fast clear
     * where it otherwise writes the whole surface: under INTEL_MEASURE on the UHD 630 the three "slow color clear"s
     * a frame (263 us) became fast clears (17 us) plus partial resolves (62 us), and the draws that follow on the
     * compressed surface cost less as well. The depth half starts from {@link #DEPTH_RENDER_LAYOUT}, the layout
     * {@link #applyGameClears} always clears from, so its source mask is the non-UNDEFINED one the old per-image
     * helper computed for that caller.
     */
    private void recordGameClearsToTransfer(VkCommandBuffer command, boolean color, boolean depth) {
        if (!color && !depth) {
            // Neither image is cleared (the callers pass the depth image's touched flag, which a
            // stencil-named clear also sets), so nothing moves.
            return;
        }
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barriers =
                    VkImageMemoryBarrier.calloc((color ? 1 : 0) + (depth ? 1 : 0), stack);
            int index = 0;
            if (color) {
                VkImageMemoryBarrier barrier = barriers.get(index++);
                barrier.sType$Default().image(colorImage())
                        .oldLayout(COLOR_RENDER_LAYOUT).newLayout(DEPTH_TRANSFER_LAYOUT)
                        .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                        .srcAccessMask(colorToTransferSrcAccessMask())
                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                barrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            }
            if (depth) {
                VkImageMemoryBarrier barrier = barriers.get(index);
                barrier.sType$Default().image(this.depthImage)
                        .oldLayout(DEPTH_RENDER_LAYOUT).newLayout(DEPTH_TRANSFER_LAYOUT)
                        .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                        .srcAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                                | VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                barrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            }
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, CONSUMER_STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, barriers);
            if (color) {
                VulkanGlTexture.noteExternalForeignLayout(command, colorImage(), DEPTH_TRANSFER_LAYOUT);
            }
        }
    }

    /** {@link #facet$transferImages} bit: the pair's colour image needs the transition. */
    static final int TRANSFER_COLOR = 1;
    /** {@link #facet$transferImages} bit: the pair's depth image needs the transition. */
    static final int TRANSFER_DEPTH = 2;

    /**
     * {@return which of a pair's images a clear still has to move into the transfer layout}, as
     * {@link #TRANSFER_COLOR} and {@link #TRANSFER_DEPTH} bits.
     * <p>
     * The pure half of {@code Pair.toTransfer}, package-private and static so the rule is pinned without a device. The
     * case that matters is the one that must record <em>no</em> barrier at all - an image already in the transfer
     * layout - because a barrier recorded for an image that is already where the clear wants it is a driver call
     * that buys nothing.
     */
    static int facet$transferImages(boolean wantColor, boolean wantDepth,
            boolean colorInTransfer, boolean depthInTransfer) {
        int images = 0;
        if (wantColor && !colorInTransfer) {
            images |= TRANSFER_COLOR;
        }
        if (wantDepth && !depthInTransfer) {
            images |= TRANSFER_DEPTH;
        }
        return images;
    }

    /**
     * {@return the source access mask for {@link #recordGameClearsToTransfer}}, covering prior colour attachment,
     * transfer, and shader accesses so RDNA3/PAL flushes and resolves DCC/CB caches cleanly (issue #422 (a)).
     */
    static int colorToTransferSrcAccessMask() {
        return VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT;
    }

    /**
     * {@return the destination stage of {@link #recordMaskedColorPreBarrier}}: the barrier's only
     * destination access is the masked draw's colour-attachment write, an access that happens in
     * exactly one pipeline stage - the same one-sided narrowing {@link #recordGameClearsToTransfer}
     * applies with {@code TRANSFER} on its destination side. Naming the whole consumer set there
     * ordered every later stage against the draw for no access the barrier declares (DS-11).
     */
    static int maskedColorPreBarrierDstStage() {
        return org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
    }

    /**
     * {@return the source stage of {@link #recordMaskedFrameClearToAttachment}}: the accesses that
     * barrier makes available are the masked draw's colour-attachment write (the colour half) and,
     * when the depth half rides along, the depth clear's transfer write - the stages those two
     * accesses happen in, and no others (DS-11).
     */
    static int maskedClearToAttachmentSrcStage(boolean depth) {
        int stage = org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        if (depth) {
            stage |= VK_PIPELINE_STAGE_TRANSFER_BIT;
        }
        return stage;
    }

    /**
     * {@return the {@code [srcAccessMask, dstAccessMask]} pair for {@link #recordLayoutBarriers}}.
     * <p>
     * First-acquire transitions run from {@code TOP_OF_PIPE_BIT} where non-zero {@code srcAccessMask} is invalid
     * ({@code VUID-vkCmdPipelineBarrier-pImageMemoryBarriers-02819}); every subsequent acquire and every release
     * carries full attachment, transfer, and shader masks so layout transitions across {@code GENERAL} cannot skip
     * CB/DCC cache flushes or invalidations (issue #422 (a)).
     */
    static int[] layoutBarrierAccessMasks(boolean release, boolean firstAcquire, boolean depth) {
        return new int[] {
                layoutBarrierSrcAccessMask(release, firstAcquire, depth),
                layoutBarrierDstAccessMask(release, firstAcquire, depth) };
    }

    private static int layoutBarrierAttachmentAccess(boolean depth) {
        return depth
                ? (VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT)
                : (VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
    }

    private static int layoutBarrierGeneralAccess(boolean depth) {
        return layoutBarrierAttachmentAccess(depth) | VK_ACCESS_SHADER_READ_BIT
                | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
    }

    /**
     * {@return the source access mask of the {@link #layoutBarrierAccessMasks} pair}, computed
     * without allocating the pair: {@link #recordLayoutBarriers} runs on every frame's acquire
     * and release and reads the two masks as scalars only (#1822 next52).
     */
    static int layoutBarrierSrcAccessMask(boolean release, boolean firstAcquire, boolean depth) {
        if (release) {
            return layoutBarrierAttachmentAccess(depth) | VK_ACCESS_TRANSFER_WRITE_BIT;
        }
        return firstAcquire ? 0 : layoutBarrierGeneralAccess(depth);
    }

    /** {@return the destination access mask of the {@link #layoutBarrierAccessMasks} pair}. */
    static int layoutBarrierDstAccessMask(boolean release, boolean firstAcquire, boolean depth) {
        if (release) {
            return layoutBarrierGeneralAccess(depth);
        }
        return layoutBarrierAttachmentAccess(depth) | VK_ACCESS_TRANSFER_WRITE_BIT;
    }

    /** {@return the layout the main depth image rests in}, for a readback that must name it. */
    public int depthLayout() {
        return this.depthImageLayout == VK_IMAGE_LAYOUT_UNDEFINED ? DEPTH_RENDER_LAYOUT : this.depthImageLayout;
    }

    /** Transfer clears run after acquire; their writes must be visible to the following attachment loads. */
    private void recordClearToAttachment(VkCommandBuffer command, boolean color, boolean depth) {
        if (!color && !depth) {
            return;
        }
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc((color ? 1 : 0) + (depth ? 1 : 0), stack);
            int index = 0;
            if (color) {
                VkImageMemoryBarrier barrier = barriers.get(index++);
                barrier.sType$Default().image(colorImage())
                        .oldLayout(DEPTH_TRANSFER_LAYOUT)
                        .newLayout(COLOR_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        // The readback (glReadPixels' copy) and the composite's sampling are the consumers a
                        // mid-frame clear must publish to, not only the attachment the next pass draws through.
                        .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_SHADER_READ_BIT);
                barrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            }
            if (depth) {
                VkImageMemoryBarrier barrier = barriers.get(index);
                barrier.sType$Default().image(this.depthImage)
                        .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(DEPTH_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                                | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
                barrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            }
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                    0, null, null, barriers);
            if (color) {
                VulkanGlTexture.noteExternalForeignLayout(command, colorImage(), COLOR_RENDER_LAYOUT);
            }
        }
    }

    @Override
    public void recordReleaseBarriers(VkCommandBuffer commandBuffer) {
        recordReleaseBarriers(commandBuffer, true);
    }

    /**
     * The release that matches {@link #recordAcquireBarriers(VkCommandBuffer, boolean)}.
     * <p>
     * With {@code frameImageAttached} false the acquire recorded no layout barrier, so the image is still in
     * {@link #COLOR_RENDER_LAYOUT} and there is nothing to hand back. The colour image's layout is unchanged
     * either way - both of its barriers now name the render layout, the release being the visibility half
     * alone - so only the bookkeeping line stays.
     */
    public void recordReleaseBarriers(VkCommandBuffer commandBuffer, boolean frameImageAttached) {
        if (frameImageAttached) {
            recordLayoutBarriers(commandBuffer, true);
            // recordLayoutBarriers(command, true) is a visibility-only memory barrier when the image is
            // already in COLOR_RENDER_LAYOUT and emits no image layout transition. Do not overwrite a
            // non-render layout (such as SHADER_READ_ONLY_OPTIMAL left by a published-texture sampling pass
            // while a deferred release was owed), or the following acquire will falsely take the
            // self-transition fast path and skip the transition back to COLOR_RENDER_LAYOUT.
            if (this.colorImageLayout == COLOR_RENDER_LAYOUT) {
                noteColorImageLayout(commandBuffer, COLOR_RENDER_LAYOUT);
            }
        }
        // Colour and depth both stay in their render layouts across windows: moving either to GENERAL and
        // back at every window would resolve its tile compression (DCC/CCS, HiZ) each time on the hardware
        // these layouts exist for.
        this.depthImageLayout = DEPTH_RENDER_LAYOUT;
    }

    /**
     * The same layout transitions the shared target's ownership barriers perform, minus the queue-family
     * transfers: the images belong to this queue in every phase, so the barrier only moves layouts.
     */
    private static final int RENDER_STAGES =
            org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT
            | VK_PIPELINE_STAGE_TRANSFER_BIT;
    private static final int CONSUMER_STAGES =
            RENDER_STAGES
            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT
            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
            | org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;

    /**
     * {@return the source stages of {@link #recordLayoutBarriers}}.
     * <p>
     * The first acquire names the stages the frame's submission waits for the present engine in: a borrowed
     * swapchain image may still be in its hands, and a transition from {@code TOP_OF_PIPE} does not wait for that.
     */
    static int layoutBarrierSourceStages(boolean release, boolean firstAcquire) {
        if (firstAcquire) {
            return org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                    | VK_PIPELINE_STAGE_TRANSFER_BIT;
        }
        return release ? RENDER_STAGES : CONSUMER_STAGES;
    }

    private void recordLayoutBarriers(VkCommandBuffer command, boolean release) {
        boolean first = this.firstAcquire && !release;
        int colorOldLayout = release ? COLOR_RENDER_LAYOUT : this.colorImageLayout;
        if (!release) {
            // #1494 q-2105 seat: this recorder is the one owner-side barrier path that never
            // passes through VulkanGlTexture.transitionForeignLayout, so the choke-point
            // reconcile there cannot repair a stale tracked layout before this barrier declares
            // it - and the acquire's noteColorImageLayout right after this call resets the
            // record, hiding the divergence from every later reconcile (the q-2105 leg's 01197
            // came with zero RECONCILE and zero REJECTED lines). For the owned colour image,
            // take the barrier's source layout from the ledger's confirmed fact after the
            // reconcile has judged the tracked record; any other image (the borrowed swapchain
            // image while a borrow is live) keeps the tracked layout unchanged.
            colorOldLayout = VulkanForeignLayoutLedger.facet$ownedBarrierSourceLayout(
                    colorImage(), colorOldLayout);
        }
        int colorNewLayout = COLOR_RENDER_LAYOUT;
        int depthOldLayout = release ? DEPTH_RENDER_LAYOUT : this.depthImageLayout;
        int srcStage = layoutBarrierSourceStages(release, first);
        int dstStage = release ? CONSUMER_STAGES : RENDER_STAGES;
        if (layoutsAreSelfTransitions(colorOldLayout, colorNewLayout, depthOldLayout, DEPTH_RENDER_LAYOUT)) {
            // Steady state (every terrain pass after the first, and every release): both images already sit
            // in the layout this barrier would move them to, so the two image barriers perform no layout
            // transition at all - they are purely the execution and memory dependency the frame render pass
            // relies on.
            // One memory barrier with the union of the two images' access masks carries a dependency that is
            // at least as strong, at the same stages, and skips the per-image transition bookkeeping the
            // driver records for each image barrier. The queue families are this queue on both sides of the
            // image form, which a memory barrier leaves untouched either way.
            int selfSrcMask = layoutBarrierSrcAccessMask(release, first, false)
                    | layoutBarrierSrcAccessMask(release, first, true);
            int selfDstMask = layoutBarrierDstAccessMask(release, first, false)
                    | layoutBarrierDstAccessMask(release, first, true);
            try (MemoryStack stack = stackPush()) {
                VkMemoryBarrier.Buffer memoryBarrier = VkMemoryBarrier.calloc(1, stack);
                memoryBarrier.get(0).sType$Default()
                        .srcAccessMask(selfSrcMask)
                        .dstAccessMask(selfDstMask);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, srcStage, dstStage,
                        0, memoryBarrier, null, null);
            }
            return;
        }
        int colorSrcMask = layoutBarrierSrcAccessMask(release, first, false);
        int colorDstMask = layoutBarrierDstAccessMask(release, first, false);
        int depthSrcMask = layoutBarrierSrcAccessMask(release, first, true);
        int depthDstMask = layoutBarrierDstAccessMask(release, first, true);
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(2, stack);

            VkImageMemoryBarrier colorBarrier = barriers.get(0);
            colorBarrier.sType$Default()
                    .image(colorImage())
                    // The colour image's true layout is whatever the last phase left it in - acquire, release or the
                    // present's own transition - so it is tracked rather than assumed, the way the present path
                    // reports the layout it restored through noteColorImageLayout. The image named is the one
                    // colorImage() answers for: while a borrow is live that is the borrowed swapchain image,
                    // and the tracked layout describes it too (see the field's note). Naming the owned image
                    // here instead moved an image nothing was drawing into while the borrowed image kept the
                    // layout the lender handed it in, which the sampling draws then reported as 09600.
                    .oldLayout(colorOldLayout)
                    .newLayout(colorNewLayout)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(colorSrcMask)
                    // Acquire can be followed by a game transfer clear before the attachment pass.
                    .dstAccessMask(colorDstMask);
            colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

            VkImageMemoryBarrier depthBarrier = barriers.get(1);
            depthBarrier.sType$Default()
                    .image(this.depthImage)
                    .oldLayout(depthOldLayout)
                    .newLayout(DEPTH_RENDER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(depthSrcMask)
                    .dstAccessMask(depthDstMask);
            depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);

            BackendCallCounters.noteBarrier();
            // #1494 K8: an UNDEFINED-oldLayout barrier on the (borrowed) colour
            // image discards its contents; counted only after a borrow begin.
            if (colorOldLayout == VK_IMAGE_LAYOUT_UNDEFINED
                    && Discrim1494PresentProbe.enabled() && borrowedPresentImage() != null) {
                Discrim1494PresentProbe.notePostBeginClear(
                        Discrim1494PresentProbe.UNDEFINED_BARRIER, "GllessFrameTarget.recordLayoutBarriers");
            }
            vkCmdPipelineBarrier(command, srcStage,
                    dstStage, 0, null, null, barriers);
        }
    }

    /**
     * {@return whether both layout moves {@link #recordLayoutBarriers} is about to record leave their image in
     * the layout it already occupies}.
     * <p>
     * Only then may the pair of image barriers be recorded as one memory barrier: a memory barrier performs
     * no layout transition, so substituting it where a real transition is owed (the first acquire out of
     * {@code UNDEFINED}, or an acquire after the present path left the colour image elsewhere) would lose the
     * transition itself, not just its cost.
     */
    static boolean layoutsAreSelfTransitions(int colorOldLayout, int colorNewLayout,
            int depthOldLayout, int depthNewLayout) {
        return colorOldLayout == colorNewLayout && depthOldLayout == depthNewLayout;
    }

    /**
     * {@return the {@code [srcAccessMask, dstAccessMask]} pair for the memory-barrier form of
     * {@link #recordLayoutBarriers}}: the union of the colour and depth pairs from
     * {@link #layoutBarrierAccessMasks(boolean, boolean, boolean)}.
     * <p>
     * The union is deliberate: a memory barrier scopes its dependency to all memory rather than to one image,
     * so its masks must cover every access either image barrier covered. The result is a dependency at least
     * as strong as the pair it replaces - never a narrowing - which is what keeps the substitution inside the
     * issue #422 (a) full-mask rule.
     */
    static int[] selfTransitionBarrierMasks(boolean release, boolean firstAcquire) {
        return new int[] {
                layoutBarrierSrcAccessMask(release, firstAcquire, false)
                        | layoutBarrierSrcAccessMask(release, firstAcquire, true),
                layoutBarrierDstAccessMask(release, firstAcquire, false)
                        | layoutBarrierDstAccessMask(release, firstAcquire, true) };
    }

    /**
     * Records a dependency whose image barriers would all be self-transitions (every old layout equal to
     * its new layout) as one {@link VkMemoryBarrier} instead: the memory-barrier form of
     * {@link #recordLayoutBarriers}' settled case, applied to the remaining seats the frame target and its
     * pairs still recorded as image barriers (harvest B2: the 0.3 commits 6fdd1ffd9 / 7442ebd38 ported to
     * the seats that outlived them).
     * <p>
     * A memory barrier performs no layout transition, so this may only replace barriers that owe none;
     * callers pass the union of the replaced barriers' access masks, which makes the dependency at least
     * as strong as the image form at the same stages (the issue #422 (a) full-mask rule), and the queue
     * families are this queue on both sides of the image form, which a memory barrier leaves untouched.
     */
    static void recordSelfTransitionMemoryBarrier(VkCommandBuffer command, MemoryStack stack,
            int srcStage, int dstStage, int srcAccessMask, int dstAccessMask) {
        VkMemoryBarrier.Buffer memoryBarrier = VkMemoryBarrier.calloc(1, stack);
        memoryBarrier.get(0).sType$Default()
                .srcAccessMask(srcAccessMask)
                .dstAccessMask(dstAccessMask);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier(command, srcStage, dstStage, 0, memoryBarrier, null, null);
    }

    /** {@return whether a single layout move leaves its image in the layout it already occupies}. */
    static boolean isSelfTransition(int oldLayout, int newLayout) {
        return oldLayout == newLayout;
    }

    @Override
    public boolean matches(int width, int height) {
        return this.width == width && this.height == height;
    }

    // ----------------------------------------------------------------------------------------------------------
    // The two off-target image pairs
    //
    // Not every draw the game issues is addressed to the main framebuffer, and the draws that are not do not all
    // belong to the same producer. The measured case is the entity outline: the silhouette is drawn into the game's
    // own entityOutlineFramebuffer before the chain that turns it into a glow, while the finished-frame composite -
    // issued with no framebuffer bound at all - is drawn once per frame into the default framebuffer. Both used to
    // land in one owned pair, so the outline chain, whose input is that pair, blurred a per-frame copy of the whole
    // scene rather than the silhouette (audit N04). There are two pairs now: {@link #defaultPair} takes identity 0
    // and {@link #chainPairs} takes every other non-main identity, which is what makes each pair have exactly one
    // writer and the chain's input the silhouette.
    //
    // Both repeat the frame images' usages. The default pair uses the frame format and a chain pair uses
    // its identity's resolved format class. Pairs are allocated on demand at the game's framebuffer extent.
    // ----------------------------------------------------------------------------------------------------------

    /**
     * {@return whether the default pair has been acquired}, i.e. moved out of UNDEFINED into the layout its render
     * pass assumes.
     * <p>
     * A caller that only remembers "this frame already cleared it" cannot see a pair that was recreated after that
     * clear: the new images are UNDEFINED again while the frame flag still says otherwise, and the next pass that
     * attaches or samples them is a layout error. This asks the pair itself.
     */
    public boolean offTargetAcquired() {
        return this.defaultPair.acquired;
    }

    /** The colour image the default pair renders into, or 0 before it exists. */
    public long offTargetColorImage() {
        checkAlive();
        return this.defaultPair.colorImage;
    }

    /** Zero-allocation width getter for the default pair; returns 0 before the pair exists. */
    public int offTargetWidth() {
        return this.defaultPair.exists() ? this.defaultPair.width : 0;
    }

    /** Zero-allocation height getter for the default pair; returns 0 before the pair exists. */
    public int offTargetHeight() {
        return this.defaultPair.exists() ? this.defaultPair.height : 0;
    }

    public long offTargetColorView() {
        checkAlive();
        return this.defaultPair.colorView;
    }

    /**
     * {@return the default pair's generation}: advances whenever the pair's images are created or
     * replaced, so a consumer that bound the pair's view can tell when it went stale - the same
     * contract {@link #chainPairGeneration} gives for chain pairs.
     */
    public long offTargetGeneration() {
        checkAlive();
        return this.defaultPair.generation;
    }

    /**
     * The depth attachment view the default pair tests against, or 0 before the first {@link #ensureOffTarget}:
     * the attachment view (both aspects on a stencil-bearing format), because every consumer of this accessor
     * attaches it to a framebuffer - the sampling view stays with {@code Pair.depthView} for descriptors.
     */
    public long offTargetDepthView() {
        checkAlive();
        return this.defaultPair.depthStencilView;
    }

    /** Makes the default pair exist at the requested size. See {@link Pair#ensure(int, int)}. */
    public void ensureOffTarget(int width, int height) {
        this.defaultPair.ensure(width, height);
    }

    /**
     * Records the depth clear the game gives the default framebuffer, and leaves its colour alone.
     * <p>
     * This is the game's own clear for this framebuffer, read from the sources: with no world loaded,
     * {@code EntityRenderer.updateCameraAndRender} runs {@code GlStateManager.clear(256)} - depth only - before
     * {@code currentScreen.drawScreen} (EntityRenderer.java:1171-1174). The colour is never cleared, which is what makes
     * the main menu's panorama work: {@code GuiMainMenu.renderSkybox} draws the six faces into this framebuffer and
     * copies them into the skybox texture, so each frame accumulates over the previous frame's faces (the classic
     * feedback loop the blur passes are built on). Clearing the colour to transparent black every frame - which is what
     * this pair used to receive - left that texture 28 % opaque and nearly black, so the menu's background stayed the
     * flat gradient: measured on the GL-less menu, the served copy of the 256x256 region read
     * {@code opaque=18763/65536 firstOpaque=0xff020101}.
     */
    public void clearOffTarget(VkCommandBuffer command) {
        this.defaultPair.clearDepthOnly(command);
    }

    /** Records and reports a pair's clear-and-barrier sequence. See {@link Pair#selfTest}. */
    public String offTargetSelfTest(VkCommandBuffer command) {
        return this.defaultPair.selfTest(command);
    }

    /**
     * {@return the chain pair an identity owns}, creating it on first ask. Creating is what a binding's ensures and pass attaches need; callers that only look up - the
     * census, the summary, a report - use {@link #existingChainPair} so the pool does not grow on a read.
     */
    private Pair chainPairFor(long identity) {
        Pair pair = this.chainPairs.get(identity);
        if (pair != null) {
            return pair;
        }
        Pair created = new Pair("chain-" + Long.toHexString(identity), true);
        this.chainPairs.put(identity, created);
        return created;
    }

    /** {@return the identity's chain pair without creating it}, null when none exists yet. */
    private Pair existingChainPair(long identity) {
        return this.chainPairs.get(identity);
    }

    /** Retire the pair after its framebuffer and owned texture have been deleted. */
    public void retireChainPair(long identity) {
        Pair pair = this.chainPairs.remove(identity);
        if (pair != null) {
            if (pair.colorImage != 0L) this.chainPairOwners.remove(pair.colorImage);
            long[] extras = pair.extraColorImageSnapshot();
            if (extras != null) {
                for (long extra : extras) {
                    this.chainPairOwners.remove(extra);
                }
            }
            pair.retire();
        }
    }

    /**
     * Hands the pair held under {@code from} to {@code to}, images and content included, when {@code to} has none.
     *
     * @return whether the pair moved
     */
    boolean handOverChainPair(long from, long to) {
        Pair pair = existingChainPair(from);
        if (from == to || pair == null || !pair.exists() || chainPairExists(to)) {
            return false;
        }
        this.chainPairs.remove(from);
        this.chainPairs.put(to, pair);
        this.chainPairOwners.put(pair.colorImage, to);
        long[] extras = pair.extraColorImageSnapshot();
        if (extras != null) {
            for (long extra : extras) {
                this.chainPairOwners.put(extra, to);
            }
        }
        return true;
    }

    /** {@return whether the identity's chain pair exists}, i.e. whether that framebuffer has drawn into it. */
    public boolean chainPairExists(long identity) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.exists();
    }

    /** Whether the identity's chain pair exists and is exactly the requested size. */
    public boolean chainPairMatches(long identity, int width, int height) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.matches(width, height);
    }

    /** {@return whether the identity's chain pair has been acquired}, i.e. moved out of UNDEFINED into its render layout. */
    public boolean chainPairAcquired(long identity) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.acquired;
    }

    /** {@return the key of the shared depth the identity's chain pair borrows}, or 0 when its depth is its own. */
    long chainPairSharedDepthKey(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null ? 0L : pair.sharedDepthKey;
    }

    /** {@return how many times the identity's chain pair has been created, or -1 before it exists}. */
    public int chainPairCreations(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null ? -1 : pair.creations;
    }

    /** {@return how many clears the identity's chain pair has recorded, or -1 before it exists}. */
    public int chainPairClears(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null ? -1 : pair.clears;
    }

    /** {@return whether the identity's chain pair still owes the one-shot self-test for its current images}. */
    public boolean chainPairNeedsSelfTest(long identity) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.needsSelfTest();
    }

    /** The colour image the identity's chain pair renders into and its consumers sample, or 0 before it exists. */
    /** {@return true iff the chain pair for {@code identity} was cleared to (0,0,0,0) and has not been drawn to since}. */
    public boolean isChainPairClearedTransparentBlack(long identity) {
        Pair pair = this.chainPairs.get(identity);
        return pair != null && pair.exists() && pair.acquired && pair.clearedTransparentBlack;
    }

    /** Marks a chain pair's color content as non-empty (rendered or copied into). */
    public void markChainPairDirty(long identity) {
        Pair pair = this.chainPairs.get(identity);
        if (pair != null) {
            pair.clearedTransparentBlack = false;
        }
    }

    public long chainPairColorImage(long identity) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? 0L : pair.colorImage;
    }

    /**
     * {@return the layout the chain pair's colour image is actually in}.
     * <p>
     * The fact the two sides of {@code VUID-vkCmdDraw-None-09600} are compared against: the pair's pass declares the
     * constant {@code GENERAL}, and a published wrapper that samples the same image records
     * {@code SHADER_READ_ONLY_OPTIMAL}. This is what the image itself was last moved to.
     */
    public int chainPairColorLayout(long identity) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? VK_IMAGE_LAYOUT_UNDEFINED : pair.colorLayout();
    }

    /**
     * {@return the layout a chain pair's render pass declares for its colour attachment}.
     * <p>
     * A constant ({@code COLOR_RENDER_LAYOUT}) rather than a per-frame value: the pass is built with it, so this is the
     * declaration side of the comparison the pair's actual layout is measured against.
     */
    public int chainPairDeclaredLayout() {
        return COLOR_RENDER_LAYOUT;
    }

    /**
     * Records a layout the chain pair's colour image has been moved to by someone outside this class.
     * <p>
     * The sampling side moves it through the published wrapper's own barrier
     * ({@code VulkanGlTexture.ensureSampledLayout}/{@code ensureGeneralLayout}), which this class cannot see, so the
     * caller that records those barriers reports them here. Without it the pair's record would claim GENERAL while the
     * image was left read-only, which is the message this field exists to make readable.
     */
    public void noteChainPairColorLayout(long identity, int layout) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair != null) {
            pair.noteColorLayout(layout);
        }
    }

    public long chainPairColorView(long identity) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? 0L : pair.colorView;
    }

    /**
     * The depth attachment view the identity's chain pair tests against, or 0 before it exists: the
     * attachment view, on the same framebuffer-attachment rule as {@link #offTargetDepthView()}.
     */
    public long chainPairDepthView(long identity) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? 0L : pair.depthStencilView;
    }

    /**
     * One depth image shared by every chain pair whose framebuffer attaches the same depth texture.
     * <p>
     * GL keys depth storage by the texture: Iris builds its whole shadow framebuffer family over one
     * mainDepth texture, and the pre-translucent depth copy moves that storage into a second depth texture.
     * A pair's depth is private to its framebuffer identity, so the shadow depth used to fragment across the
     * family's pairs and no single image was "the shadow depth" — the copy out of it was refused as not owned
     * and the depth samplers resolved to empty mirrors. The store is the texture-keyed storage GL describes:
     * one image per depth-texture identity ({@code RenderTargetRegistry.rawColorTextureIdentity}), allocated
     * with the pair depth's own allocation (device-chosen format, attachment | transfer | sampled usage), its
     * layout recorded here because every pair that borrows it must agree on where it is.
     */
    static final class SharedDepth {
        private long image;
        private SlabAllocator.SlabAllocation allocation;
        private long view;
        /** The attachment view (both aspects) beside {@link #view}, the sampling view; the same handle without stencil. */
        private long attachmentView;
        private int width;
        private int height;
        private int layout = VK_IMAGE_LAYOUT_UNDEFINED;
        /**
         * The frame serial this image was last cleared in, or -1 when it has not been cleared yet.
         * <p>
         * A GL shadow family is several framebuffers attaching one depth texture, so a clear of one identity's pair
         * is a clear of every family member's depth. The identity-keyed once-per-frame clear rule cannot see that -
         * it asks about the pair, and each family member has its own - so a second identity whose pair has just been
         * created (not acquired yet) clears the family's shadow depth in the middle of the frame. This record is the
         * depth-keyed half of that rule; see {@link #facet$sharedDepthClearNeeded(long, long, long)}.
         */
        private long clearedFrameSerial = -1L;
    }

    /** Shared depth images by depth-texture identity; see {@link SharedDepth}. */
    private final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<SharedDepth> sharedDepths =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    /**
     * Makes the shared depth image for {@code depthKey} exist at the requested extent and returns its
     * allocated image. A live entry at the same extent is returned as it stands; a
     * different extent retires the old image (through the retire queue — a pair may still be recorded against
     * it) and retires every pair that borrowed it, so no framebuffer keeps a view of the replaced image.
     */
    private AllocatedImage ensureSharedDepth(long depthKey, int width, int height) {
        checkAlive();
        SharedDepth existing = this.sharedDepths.get(depthKey);
        if (existing != null && existing.width == width && existing.height == height) {
            return new AllocatedImage(existing.image, existing.view, existing.attachmentView, existing.allocation);
        }
        if (existing != null) {
            retireSharedDepthHandles(existing);
            this.sharedDepths.remove(depthKey);
            retirePairsBorrowing(depthKey);
        }
        AllocatedImage allocated = allocateImage(false, width, height, TargetFormatClass.RGBA8_UNORM, true);
        SharedDepth created = new SharedDepth();
        created.image = allocated.image;
        created.allocation = allocated.allocation;
        created.view = allocated.view;
        created.attachmentView = allocated.attachmentView;
        created.width = width;
        created.height = height;
        this.sharedDepths.put(depthKey, created);
        return allocated;
    }

    /** Hands a shared depth entry's handles to the retire queue and forgets them in the entry. */
    private void retireSharedDepthHandles(SharedDepth entry) {
        VkDevice device = this.context.device();
        final long view = entry.view;
        final long attachmentView = entry.attachmentView;
        final long image = entry.image;
        final SlabAllocator.SlabAllocation allocation = entry.allocation;
        entry.view = VK_NULL_HANDLE;
        entry.attachmentView = VK_NULL_HANDLE;
        entry.image = VK_NULL_HANDLE;
        entry.allocation = null;
        entry.layout = VK_IMAGE_LAYOUT_UNDEFINED;
        if (view != VK_NULL_HANDLE) {
            VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, view, null));
        }
        if (attachmentView != VK_NULL_HANDLE && attachmentView != view) {
            VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, attachmentView, null));
        }
        if (image != VK_NULL_HANDLE) {
            VulkanRetireQueue.retire(device.address(), () -> vkDestroyImage(device, image, null));
        }
        releaseAllocation(allocation);
    }

    /** Retires every chain pair that borrowed the depth under {@code depthKey}; they re-ensure on next use. */
    private void retirePairsBorrowing(long depthKey) {
        java.util.List<Long> borrowing = new java.util.ArrayList<>();
        for (java.util.Map.Entry<Long, Pair> entry : this.chainPairs.entrySet()) {
            if (entry.getValue().sharedDepthKey == depthKey) {
                borrowing.add(entry.getKey());
            }
        }
        for (long identity : borrowing) {
            retireChainPair(identity);
        }
    }

    /**
     * Forgets the shared depth image for {@code depthKey} (its GL texture was deleted): the entry's handles
     * retire and every pair that borrowed it retires with it.
     */
    public void forgetSharedDepth(long depthKey) {
        SharedDepth existing = this.sharedDepths.remove(depthKey);
        if (existing != null) {
            retireSharedDepthHandles(existing);
        }
        retirePairsBorrowing(depthKey);
    }

    /** The shared depth image for {@code depthKey}, or 0 when none exists. */
    public long sharedDepthImage(long depthKey) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        return entry == null ? 0L : entry.image;
    }

    /** The shared depth image view for {@code depthKey}, or 0 when none exists. */
    public long sharedDepthView(long depthKey) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        return entry == null ? 0L : entry.view;
    }

    /** {@return the shared depth image's width}, or 0 when none exists. */
    public int sharedDepthWidth(long depthKey) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        return entry == null ? 0 : entry.width;
    }

    /** {@return the shared depth image's height}, or 0 when none exists. */
    public int sharedDepthHeight(long depthKey) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        return entry == null ? 0 : entry.height;
    }

    /**
     * {@return whether the scalar components from {@link #sharedDepthWidth} /
     * {@link #sharedDepthHeight} name a live shared depth entry}. A live entry's
     * extent is always positive (the only production path that creates one,
     * {@link #ensureChainPairSharedDepth}, refuses a non-positive depth size),
     * so a component of 0 means exactly what the former allocating form's null
     * meant: no entry for the key. Callers that only need the two components as
     * locals read them through the scalar getters and this predicate instead of
     * taking a fresh {@code int[2]} on every call (#1822).
     */
    static boolean facet$sharedDepthExtentPresent(int width, int height) {
        return width > 0 && height > 0;
    }

    /** {@return where the shared depth image for {@code depthKey} is}, UNDEFINED when none exists. */
    public int sharedDepthLayout(long depthKey) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        return entry == null ? VK_IMAGE_LAYOUT_UNDEFINED : entry.layout;
    }

    /** Records where the shared depth image for {@code depthKey} has been moved to, by whoever moved it. */
    public void noteSharedDepthLayout(long depthKey, int layout) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        if (entry != null) {
            entry.layout = layout;
        }
    }

    /**
     * The same record as {@link #noteSharedDepthLayout}, skipped when the store already names {@code layout}.
     *
     * @return whether the store's record changed
     */
    public boolean noteSharedDepthLayoutIfChanged(long depthKey, int layout) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        if (entry == null || entry.layout == layout) {
            return false;
        }
        entry.layout = layout;
        return true;
    }

    /** {@return the frame serial the shared depth image for {@code depthKey} was last cleared in}, -1 when never. */
    public long sharedDepthClearedFrameSerial(long depthKey) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        return entry == null ? -1L : entry.clearedFrameSerial;
    }

    /** Records that the shared depth image for {@code depthKey} was cleared in {@code frameSerial}. */
    public void noteSharedDepthCleared(long depthKey, long frameSerial) {
        SharedDepth entry = this.sharedDepths.get(depthKey);
        if (entry != null) {
            entry.clearedFrameSerial = frameSerial;
        }
    }

    /**
     * {@return whether a pair that renders into the shared depth image for {@code depthKey} may clear its depth in
     * {@code frameSerial}}.
     * <p>
     * Once per frame per depth image, not once per pair: the shadow family's framebuffers share one depth texture
     * (GL's own semantics - the game's {@code glClear} on any of them clears that texture), and every member
     * borrowing it here means the first member's clear is enough for the frame. Without this a member whose pair was
     * created later in the same frame clears the depth the earlier member's pass already wrote, and the copy that
     * follows reads a cleared image.
     * <p>
     * Package-private and static so the rule is pinned without a device. A {@code depthKey} of 0 means "no shared
     * depth" and answers {@code false}: there is nothing to guard, and the caller only asks when the pair borrows one.
     */
    static boolean facet$sharedDepthClearNeeded(long depthKey, long clearedFrameSerial, long frameSerial) {
        return depthKey != 0L && clearedFrameSerial != frameSerial;
    }

    /**
     * {@return the access mask an image last moved to {@code layout} may have pending}.
     * <p>
     * The one table both of a pair's own acquires use, so a barrier's {@code oldLayout} and {@code srcAccessMask}
     * cannot disagree: every layout the pair's images are ever left in by this class, by the clear's transfer move, or
     * by the sampling wrapper ({@code SHADER_READ_ONLY_OPTIMAL}) is answered here. A layout transition preserves
     * content, so naming the wrong source access leaves the previous writes unavailable rather than discarding them -
     * which is a synchronisation bug that only a validation layer or a wrong picture would show.
     */
    static int facet$layoutSourceAccess(int layout) {
        if (layout == VK_IMAGE_LAYOUT_UNDEFINED) {
            return 0;
        }
        if (layout == DEPTH_TRANSFER_LAYOUT) {
            return VK_ACCESS_TRANSFER_WRITE_BIT;
        }
        if (layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            return VK_ACCESS_SHADER_READ_BIT;
        }
        if (layout == DEPTH_RENDER_LAYOUT) {
            return VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        }
        return VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
    }

    /** {@return how many shared depth images the store holds}. */
    public int sharedDepthCount() {
        return this.sharedDepths.size();
    }

    /**
     * Points the identity's chain pair at the shared depth image for {@code depthKey}, creating the image at
     * the depth texture's own extent. Sharing engages only when the depth extent equals the pair's extent:
     * a Vulkan framebuffer's attachments share one extent, and a depth texture larger or smaller than the
     * colour target it is attached beside has no honest framebuffer here — the pair then keeps its private
     * depth and the caller counts the skip.
     *
     * @return whether the pair now renders into the shared depth image
     */
    public boolean ensureChainPairSharedDepth(long identity, long depthKey, int depthWidth, int depthHeight) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair == null || !pair.exists() || depthWidth <= 0 || depthHeight <= 0) {
            return false;
        }
        if (pair.width != depthWidth || pair.height != depthHeight) {
            return false;
        }
        AllocatedImage shared = ensureSharedDepth(depthKey, depthWidth, depthHeight);
        if (pair.sharedDepthKey == depthKey && pair.depthImage == shared.image) {
            return true;
        }
        int prevColorCount = pair.colorCount();
        long oldColor = pair.colorImage;
        long[] oldExtras = pair.extraColorImageSnapshot();
        if (oldColor != 0L) {
            this.chainPairOwners.remove(oldColor);
        }
        if (oldExtras != null) {
            for (long extra : oldExtras) {
                this.chainPairOwners.remove(extra);
            }
        }
        try {
            pair.ensure(pair.width, pair.height, depthKey, shared);
            if (prevColorCount > 1) {
                pair.ensureExtras(prevColorCount);
            }
        } finally {
            if (pair.colorImage != 0L) {
                this.chainPairOwners.put(pair.colorImage, identity);
            }
            if (pair.colorImage != oldColor) {
                Discrim1494PresentProbe.noteK37PairCreate(identity, oldColor, pair.colorImage, "ensure-shared-depth");
            }
            long[] newExtras = pair.extraColorImageSnapshot();
            if (newExtras != null) {
                for (long extra : newExtras) {
                    this.chainPairOwners.put(extra, identity);
                }
            }
        }
        return true;
    }

    /** {@return whether the identity's chain pair renders into the shared depth image for {@code depthKey}}. */
    public boolean chainPairUsesSharedDepth(long identity, long depthKey) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.sharedDepthKey == depthKey && pair.depthImage != 0L
                && pair.depthImage == sharedDepthImage(depthKey);
    }

    /** Makes the identity's chain pair exist at the requested size. See {@link Pair#ensure(int, int)}. */
    public void ensureChainPair(long identity, int width, int height) {
        Pair pair = chainPairFor(identity);
        if (pair.matches(width, height)) return;
        long oldColor = pair.colorImage;
        if (oldColor != 0L) this.chainPairOwners.remove(oldColor);
        try {
            pair.ensure(width, height);
        } finally {
            // Invalid dimensions can leave the old pair alive; allocation failure can leave no image.
            if (pair.colorImage != 0L) this.chainPairOwners.put(pair.colorImage, identity);
            if (pair.colorImage != oldColor) {
                Discrim1494PresentProbe.noteK37PairCreate(identity, oldColor, pair.colorImage, "ensure");
            }
        }
    }

    /**
     * Makes the identity's chain pair exist at the requested size in {@code formatClass} (QUEUE 404, S3): the
     * pair is rebuilt when its live class differs, through the same retire path a resize takes. This is the
     * one ensure that sets a pair's class, and a pair's class is written in exactly one of two places: the
     * registration junction, which resolves a raw pair's class from its GL request, and the off-target
     * window path, which passes the resolved class for pairs no junction resolves (a ShaderGroup group
     * pair has no GL request; see {@code Lane2ImmediateRecorder.facet$pairClassForWindow}). Every
     * consumer only follows the pair's recorded class and never re-reads a request (rule R5).
     */
    public void ensureChainPair(long identity, int width, int height, TargetFormatClass formatClass) {
        Pair pair = chainPairFor(identity);
        if (pair.matches(width, height) && pair.matchesFormat(formatClass)) return;
        long oldColor = pair.colorImage;
        if (oldColor != 0L) this.chainPairOwners.remove(oldColor);
        try {
            pair.ensure(width, height, 0L, null, formatClass);
        } finally {
            if (pair.colorImage != 0L) this.chainPairOwners.put(pair.colorImage, identity);
            if (pair.colorImage != oldColor) {
                Discrim1494PresentProbe.noteK37PairCreate(identity, oldColor, pair.colorImage, "ensure-fmt");
            }
        }
    }

    /**
     * {@return the class a pair reads as}: its own live class when it exists, and {@code frameClass}
     * before it exists. Pure and static so the rule is pinned without a device; both before-exists
     * answers in this class (the format-class query and the class-preserving ensure) go through here,
     * so the two can never disagree about what an unresolved pair is.
     */
    static TargetFormatClass facet$unresolvedPairClass(TargetFormatClass liveClass,
            TargetFormatClass frameClass) {
        return liveClass != null ? liveClass : frameClass;
    }

    /**
     * {@return the format class the identity's chain pair is allocated in}, or the frame's own class
     * before the pair exists - the answer consumers gate on (the window's render-pass choice, the post
     * chain's adoption refusal, the readback refusal). An unresolved pair has no byte order of its own:
     * the {@link Pair} constructor starts it in the frame's class, and every materialisation path that
     * no registration junction feeds builds it in that class, so the before-exists answer is the class
     * the pair will stand in. A junction's resolution replaces that answer at registration, where the
     * pair is ensured in the resolved class (rules R5 and R3).
     */
    public TargetFormatClass chainPairFormatClass(long identity) {
        Pair pair = existingChainPair(identity);
        return facet$unresolvedPairClass(pair == null ? null : pair.formatClass, this.frameFormatClass);
    }

    /**
     * {@return whether {@code image} is a colour image of a chain pair allocated in a format class the
     * 4-byte readback cannot expand}. The readback path asks this because it expands 4 bytes per pixel: a
     * 16F pair's image read that way is half read and wrong, not merely imprecise (QUEUE 404 rule R10).
     * Both 8-bit UNORM classes are readable - RGBA8 and, since Stage 1's BGRA ignition, BGRA8, whose byte
     * order the readback answers for - so "non-default" is no longer the question; readability is.
     */
    public boolean chainPairImageHasUnreadableFormat(long image) {
        long identity = chainPairIdentityForImage(image);
        if (identity == Long.MIN_VALUE) {
            return false;
        }
        TargetFormatClass formatClass = chainPairFormatClass(identity);
        return formatClass != TargetFormatClass.RGBA8_UNORM
                && formatClass != TargetFormatClass.BGRA8_UNORM;
    }

    /**
     * Makes the identity's chain pair exist at the requested size, holding colour images for {@code attachments}
     * colour targets: the pair itself first (its ensure retires any extras at the old size), then the tuple.
     * The owners map learns the extra images here, so the sampling side's membership questions
     * ({@link #isChainPairColorImage}, {@link #chainPairIdentityForImage}) cover every slot, not only slot 0.
     */
    public void ensureChainPairColors(long identity, int attachments, int width, int height) {
        // The class-preserving form: the pair keeps the class the registration junction resolved for it
        // (rule R5). A pair nobody resolved a class for is ensured in the frame's class: that is the
        // class its constructor starts in and the class every materialisation path builds an unresolved
        // pair in, so this ensure and the before-exists answer of chainPairFormatClass agree. A
        // junction-resolved pair is ensured at registration and never reads as unresolved here.
        Pair existing = existingChainPair(identity);
        ensureChainPairColors(identity, attachments, width, height,
                facet$unresolvedPairClass(existing == null ? null : existing.formatClass,
                        this.frameFormatClass));
    }

    /**
     * Pure steady-state predicate for {@link #ensureChainPairColors}: when the pair already
     * matches the requested extent and format class and its live extra-colour count already
     * satisfies {@code attachments}, neither {@code ensureChainPair} nor {@code ensureExtras}
     * mutates any image, so the two {@code extraColorImageSnapshot()} array copies and the
     * {@code chainPairOwners} reconcile loop can be skipped.
     */
    static boolean facet$chainPairColorsSteady(boolean pairMatchesExtent, boolean pairMatchesFormat,
            int liveExtraCount, int attachments) {
        return pairMatchesExtent && pairMatchesFormat && !facet$extrasNeedRebuild(liveExtraCount, attachments);
    }

    /**
     * {@link #ensureChainPairColors(long, int, int, int)} in a resolved format class (QUEUE 404, S3): the
     * pair is ensured in the class first, then the tuple - the extras are allocated in the pair's class, so
     * the whole tuple shares one format (rule R4).
     */
    public void ensureChainPairColors(long identity, int attachments, int width, int height,
            TargetFormatClass formatClass) {
        checkAlive();
        Pair pair = chainPairFor(identity);
        if (facet$chainPairColorsSteady(pair.matches(width, height), pair.matchesFormat(formatClass),
                pair.extraColorCount, attachments)) {
            return;
        }
        long[] before = pair.extraColorImageSnapshot();
        ensureChainPair(identity, width, height, formatClass);
        pair.ensureExtras(attachments);
        long[] after = pair.extraColorImageSnapshot();
        if (before != null) {
            for (long extra : before) {
                boolean kept = false;
                if (after != null) {
                    for (long live : after) {
                        if (live == extra) {
                            kept = true;
                            break;
                        }
                    }
                }
                if (!kept) {
                    this.chainPairOwners.remove(extra);
                }
            }
        }
        if (after != null) {
            for (long extra : after) {
                this.chainPairOwners.put(extra, identity);
            }
        }
    }

    /** {@return how many colour targets the identity's chain pair holds images for}, 0 before the pair exists. */
    public int chainPairColorCount(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null ? 0 : pair.colorCount();
    }

    /**
     * Ensures extra colour slot {@code slot} (1-based) exists on {@code identity}'s chain pair and initializes any
     * newly allocated {@code UNDEFINED} slot to {@code (0, 0, 0, 1)} in {@code GENERAL} layout outside a render pass,
     * so deferred/composite mod programs sampling an unwritten MRT slot (such as {@code shadowcolor1}) resolve a
     * valid native image instead of failing with {@code slot-image-zero}.
     */
    public boolean ensureAndInitializeExtraColor(long identity, int slot, int width, int height,
            VkCommandBuffer command) {
        checkAlive();
        if (slot <= 0 || slot >= 8 || width <= 0 || height <= 0 || command == null || command.address() == 0L) {
            return false;
        }
        int needed = Math.max(chainPairColorCount(identity), slot + 1);
        ensureChainPairColors(identity, needed, width, height, chainPairFormatClass(identity));
        Pair pair = existingChainPair(identity);
        if (pair == null || pair.extraColorImages == null || slot - 1 >= pair.extraColorCount) {
            return false;
        }
        return initializeExtraColorIfUndefined(identity, slot, command);
    }

    /**
     * Initializes extra colour slot {@code slot} (1-based) of an <em>existing</em> pair to {@code (0, 0, 0, 1)} in
     * the pair's {@code GENERAL} home layout when it is still {@code UNDEFINED}, without allocating or resizing
     * anything. The clear itself runs in the transfer layout, which {@code vkCmdClearColorImage} accepts. Extras
     * are allocated at framebuffer registration (outside any command buffer), so a slot that no pass has written yet
     * (e.g. {@code shadowcolor1}) is still {@code UNDEFINED} when a later pass samples it as {@code GENERAL}.
     * Must be called outside a render pass.
     *
     * @return whether the slot holds a live image (initialized now or before)
     */
    public boolean initializeExtraColorIfUndefined(long identity, int slot, VkCommandBuffer command) {
        checkAlive();
        if (slot <= 0 || slot >= 8 || command == null || command.address() == 0L) {
            return false;
        }
        Pair pair = existingChainPair(identity);
        if (pair == null || pair.extraColorImages == null || slot - 1 >= pair.extraColorCount) {
            return false;
        }
        int idx = slot - 1;
        long extraImage = pair.extraColorImages[idx];
        long extraView = pair.extraColorViews[idx];
        if (extraImage == 0L || extraView == 0L) {
            return false;
        }
        if (pair.extraColorLayouts[idx] == VK_IMAGE_LAYOUT_UNDEFINED) {
            int queueFamily = this.context.queueFamilyIndex();
            try (MemoryStack stack = stackPush()) {
                VkImageMemoryBarrier.Buffer toClear = VkImageMemoryBarrier.calloc(1, stack);
                toClear.get(0).sType$Default()
                        .image(extraImage)
                        .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED)
                        .newLayout(DEPTH_TRANSFER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily)
                        .dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(0)
                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                toClear.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, toClear);

                VkClearColorValue clear = VkClearColorValue.calloc(stack);
                clear.float32(0, 0.0f).float32(1, 0.0f).float32(2, 0.0f).float32(3, 1.0f);
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                        .set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                vkCmdClearColorImage(command, extraImage, DEPTH_TRANSFER_LAYOUT, clear, range);

                VkImageMemoryBarrier.Buffer toRead = VkImageMemoryBarrier.calloc(1, stack);
                toRead.get(0).sType$Default()
                        .image(extraImage)
                        .oldLayout(DEPTH_TRANSFER_LAYOUT)
                        .newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(queueFamily)
                        .dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                                | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                toRead.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                        0, null, null, toRead);
            }
            pair.extraColorLayouts[idx] = VK_IMAGE_LAYOUT_GENERAL;
        }
        return true;
    }

    /** The colour image at a slot of the identity's chain pair (0 = the pair's own), or 0 when it holds none. */
    public long chainPairColorImageAt(long identity, int slot) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? 0L : pair.colorImageAt(slot);
    }

    /** The colour view at a slot of the identity's chain pair (0 = the pair's own), or 0 when it holds none. */
    public long chainPairColorViewAt(long identity, int slot) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? 0L : pair.colorViewAt(slot);
    }

    /**
     * {@return the recorded layout of the colour image at a slot of the identity's chain pair}
     * (0 = the pair's own), {@code UNDEFINED} when the pair or the slot holds none - the slot-wise
     * form of {@link #chainPairColorLayout(long)}.
     */
    public int chainPairColorLayoutAt(long identity, int slot) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        return pair == null ? VK_IMAGE_LAYOUT_UNDEFINED : pair.colorLayoutAt(slot);
    }

    /**
     * Records the acquire the identity's chain pair needs before a render pass attaches it for draws, outside any
     * clear: the colour moves from wherever it is to {@code GENERAL} and the depth - borrowed from the shared store or
     * the pair's own - moves to the attachment layout the frame pass declares.
     * <p>
     * Distinct from {@link #clearChainPair} and {@link Pair#deferClear}: those are the clear's own entry points and
     * leave the depth in the clear's transfer layout, because a {@code vkCmdClearDepthStencilImage} needs it there. A
     * pass that draws into the pair without clearing it first (item 332's routed terrain pass) has to arrive at the
     * attachment layout directly, and must not discard what another pair sharing the same depth image already wrote -
     * so the barrier's old layout is the store's record rather than {@code UNDEFINED}.
     *
     * @param depthKey the shared depth store key this pair borrows, 0 when its depth is private
     */
    public void recordChainPairAttachAcquire(long identity, long depthKey, VkCommandBuffer command) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair != null && pair.exists()) {
            pair.recordAttachAcquire(command);
        }
    }

    /**
     * Records the hand-back a routed pass owes after its draws: the shared depth image is left in the attachment
     * layout and that layout is recorded in the store, which is what a later depth copy reads as its {@code oldLayout}.
     * No command is recorded - the pass' {@code finalLayout} is that same layout, so nothing has to move - but the
     * store's record is what makes the copy's source layout readable, and a copy whose record says
     * {@code UNDEFINED} discards the content it is supposed to serve.
     */
    public void recordChainPairAttachRelease(long identity, long depthKey) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair != null && pair.exists()) {
            pair.noteColorLayout(VK_IMAGE_LAYOUT_GENERAL);
        }
        if (depthKey != 0L) {
            noteSharedDepthLayout(depthKey, DEPTH_RENDER_LAYOUT);
        }
    }

    /** Records the acquire barriers the identity's tuple images need before a pass attaches them. */
    public void recordChainPairColorAcquire(long identity, VkCommandBuffer command) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair != null) {
            pair.recordExtrasAcquire(command);
        }
    }

    /**
     * Copies one colour slot from {@code srcIdentity}'s chain pair into {@code dstIdentity}'s chain pair outside
     * a render pass, through the transfer layouts: the copy runs with the source in
     * {@code TRANSFER_SRC_OPTIMAL} and the destination in {@code TRANSFER_DST_OPTIMAL}, and both images are
     * returned to the pair colour home ({@code GENERAL}) afterwards. (The frame image's render layout is the
     * attachment-optimal one, which neither a copy nor a blit accepts, so the pair copy cannot ride in it.)
     * <p>
     * Used when a depth-attached framebuffer (such as Iris {@code gbuffers_water} / {@code gbuffers_hand} attaching
     * {@code colortex0} ALT + {@code depthtex0}) draws on top of a colour texture whose most recent writer was a
     * different chain pair (such as depth-free {@code deferred1}) and therefore cannot directly share the pair
     * without destroying its colour image. Uses {@code vkCmdCopyImage} when both pairs share a format class and
     * {@code vkCmdBlitImage} otherwise.
     *
     * @return whether the copy was recorded
     */
    public boolean copyChainPairColorSlot(long srcIdentity, int srcSlot, long dstIdentity, int dstSlot,
            VkCommandBuffer command) {
        checkAlive();
        if (command == null || command.address() == 0L || srcIdentity == dstIdentity || srcSlot < 0 || dstSlot < 0) {
            return false;
        }
        Pair src = existingChainPair(srcIdentity);
        Pair dst = existingChainPair(dstIdentity);
        if (src == null || dst == null || !src.exists() || !dst.exists()) {
            return false;
        }
        if (src.width <= 0 || src.height <= 0 || src.width != dst.width || src.height != dst.height) {
            return false;
        }
        long srcImage = src.colorImageAt(srcSlot);
        long dstImage = dst.colorImageAt(dstSlot);
        if (srcImage == 0L || dstImage == 0L || srcImage == dstImage) {
            return false;
        }
        int srcLayout = srcSlot == 0 ? src.colorLayout()
                : (src.extraColorLayouts != null && srcSlot - 1 < src.extraColorCount
                        ? src.extraColorLayouts[srcSlot - 1] : VK_IMAGE_LAYOUT_UNDEFINED);
        if (srcLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
            return false;
        }
        int dstLayout = dstSlot == 0 ? dst.colorLayout()
                : (dst.extraColorLayouts != null && dstSlot - 1 < dst.extraColorCount
                        ? dst.extraColorLayouts[dstSlot - 1] : VK_IMAGE_LAYOUT_UNDEFINED);
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer pre = VkImageMemoryBarrier.calloc(2, stack);
            pre.get(0).sType$Default()
                    .image(srcImage)
                    .oldLayout(srcLayout).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(facet$layoutSourceAccess(srcLayout))
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            pre.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            pre.get(1).sType$Default()
                    .image(dstImage)
                    .oldLayout(dstLayout).newLayout(DEPTH_TRANSFER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(dstLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : facet$layoutSourceAccess(dstLayout))
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            pre.get(1).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, CONSUMER_STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, pre);

            if (src.formatClass == dst.formatClass) {
                org.lwjgl.vulkan.VkImageCopy.Buffer region = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
                region.get(0).srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
                region.get(0).srcOffset().set(0, 0, 0);
                region.get(0).dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
                region.get(0).dstOffset().set(0, 0, 0);
                region.get(0).extent().set(dst.width, dst.height, 1);
                vkCmdCopyImage(command, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, dstImage,
                        DEPTH_TRANSFER_LAYOUT, region);
            } else {
                org.lwjgl.vulkan.VkImageBlit.Buffer region = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
                region.get(0).srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
                region.get(0).srcOffsets(0).set(0, 0, 0);
                region.get(0).srcOffsets(1).set(src.width, src.height, 1);
                region.get(0).dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
                region.get(0).dstOffsets(0).set(0, 0, 0);
                region.get(0).dstOffsets(1).set(dst.width, dst.height, 1);
                vkCmdBlitImage(command, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, dstImage,
                        DEPTH_TRANSFER_LAYOUT, region, VK_FILTER_NEAREST);
            }

            VkImageMemoryBarrier.Buffer post = VkImageMemoryBarrier.calloc(2, stack);
            post.get(0).sType$Default()
                    .image(dstImage)
                    .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_SHADER_READ_BIT);
            post.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            post.get(1).sType$Default()
                    .image(srcImage)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_SHADER_READ_BIT);
            post.get(1).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                    0, null, null, post);
        }
        if (srcSlot == 0) {
            src.noteColorLayout(VK_IMAGE_LAYOUT_GENERAL);
        } else {
            src.noteExtraColorLayout(srcSlot, VK_IMAGE_LAYOUT_GENERAL);
        }
        if (dstSlot == 0) {
            dst.noteColorLayout(VK_IMAGE_LAYOUT_GENERAL);
        } else {
            dst.noteExtraColorLayout(dstSlot, VK_IMAGE_LAYOUT_GENERAL);
        }
        VulkanGlTexture.noteExternalForeignLayout(command, srcImage, VK_IMAGE_LAYOUT_GENERAL);
        VulkanGlTexture.noteExternalForeignLayout(command, dstImage, VK_IMAGE_LAYOUT_GENERAL);
        return true;
    }

    /**
     * Copies the depth image of {@code srcIdentity}'s chain pair into {@code dstIdentity}'s chain pair
     * outside a render pass (alpha-shadow-cache-form): the source returns to the layout it was found in and
     * the destination is left in {@link #DEPTH_RENDER_LAYOUT}, the layout a pass attaching it expects. The
     * colour twin is {@link #copyChainPairColorSlot}; depth has no slot axis and pair depths share the
     * one chosen format, so a plain {@code vkCmdCopyImage} always applies.
     * <p>
     * Used by the pack shadow result cache: capture copies the just-recorded shadow pair's depth into the
     * snapshot pair, restore copies it back. A borrowed (shared) source depth is only read, and its layout
     * record - held by the shared store, see {@code Pair.depthLayout()} - is restored by the post barrier,
     * so the copy leaves the sharing pairs' beliefs untouched.
     *
     * @return whether the copy was recorded
     */
    public boolean copyChainPairDepth(long srcIdentity, long dstIdentity, VkCommandBuffer command) {
        checkAlive();
        if (command == null || command.address() == 0L || srcIdentity == dstIdentity) {
            return false;
        }
        Pair src = existingChainPair(srcIdentity);
        Pair dst = existingChainPair(dstIdentity);
        if (src == null || dst == null || !src.exists() || !dst.exists()) {
            return false;
        }
        if (src.width <= 0 || src.height <= 0 || src.width != dst.width || src.height != dst.height) {
            return false;
        }
        long srcImage = src.depthImage;
        long dstImage = dst.depthImage;
        if (srcImage == 0L || dstImage == 0L || srcImage == dstImage) {
            return false;
        }
        int srcLayout = src.depthLayout();
        int dstLayout = dst.depthLayout();
        // A UNDEFINED source holds nothing worth copying; a UNDEFINED destination (a snapshot pair
        // created for this capture and never written) is fine - its barrier discards, as any
        // UNDEFINED-oldLayout transition does.
        if (srcLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
            return false;
        }
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer pre = VkImageMemoryBarrier.calloc(2, stack);
            pre.get(0).sType$Default()
                    .image(srcImage)
                    .oldLayout(srcLayout).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(facet$layoutSourceAccess(srcLayout))
                    .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
            pre.get(0).subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            pre.get(1).sType$Default()
                    .image(dstImage)
                    .oldLayout(dstLayout).newLayout(DEPTH_TRANSFER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(facet$layoutSourceAccess(dstLayout))
                    .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            pre.get(1).subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, CONSUMER_STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, null, pre);

            org.lwjgl.vulkan.VkImageCopy.Buffer region = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
            region.get(0).srcSubresource().set(depthAspectMask(), 0, 0, 1);
            region.get(0).srcOffset().set(0, 0, 0);
            region.get(0).dstSubresource().set(depthAspectMask(), 0, 0, 1);
            region.get(0).dstOffset().set(0, 0, 0);
            region.get(0).extent().set(dst.width, dst.height, 1);
            vkCmdCopyImage(command, srcImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    dstImage, DEPTH_TRANSFER_LAYOUT, region);

            VkImageMemoryBarrier.Buffer post = VkImageMemoryBarrier.calloc(2, stack);
            post.get(0).sType$Default()
                    .image(srcImage)
                    .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(srcLayout)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(facet$layoutSourceAccess(srcLayout));
            post.get(0).subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            post.get(1).sType$Default()
                    .image(dstImage)
                    .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(DEPTH_RENDER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                            | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_SHADER_READ_BIT);
            post.get(1).subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                    0, null, null, post);
        }
        src.depthLayout(command, srcLayout);
        dst.depthLayout(command, DEPTH_RENDER_LAYOUT);
        return true;
    }

    /** Records a layout an extra colour image of the identity's pair has been moved to by the sampling side. */
    public void noteChainPairColorLayoutAt(long identity, int slot, int layout) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair != null) {
            pair.noteExtraColorLayout(slot, layout);
        }
    }

    /** {@return the slot an image fills in the identity's chain pair}, or -1 when it fills none. */
    public int chainPairColorSlotForImage(long identity, long image) {
        Pair pair = existingChainPair(identity);
        return pair == null ? -1 : pair.colorSlotForImage(image);
    }

    /**
     * Records a layout at a slot the caller already resolved (the published walk resolves it once per
     * cache rebuild, when the pair generation changes), skipping the write when the pair's record
     * already names {@code layout}.
     * <p>
     * The walk used to pay two pair lookups and a slot scan per name per pass for this record
     * ({@code chainPairColorSlotForImage} plus the note's own lookup), and wrote the same value back
     * on every settled pass. One lookup remains - the record is read before it is trusted, because
     * the pair's own acquire and clear paths also write it between walks, so a caller's memo of the
     * last value it wrote would not be a sound reason to skip.
     *
     * @return whether the pair's record changed
     */
    public boolean noteChainPairColorLayoutAtSlotIfChanged(long identity, int slot, int layout) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair == null || slot < 0) {
            return false;
        }
        if (slot == 0) {
            if (pair.colorLayout() == layout) {
                return false;
            }
            pair.noteColorLayout(layout);
            return true;
        }
        if (pair.extraColorLayoutAt(slot) == layout) {
            return false;
        }
        pair.noteExtraColorLayout(slot, layout);
        return true;
    }

    /**
     * A framebuffer can be sampled before its first draw (vanilla's empty outline target does this every frame).
     * Initialize the owned attachment, rather than manufacturing an unwritten texture mirror under its name.
     * This one-time bootstrap completes before publication; subsequent sampling adds no submission or wait.
     */
    public void initializeChainPairForSampling(long identity) {
        Pair pair = existingChainPair(identity);
        if (pair == null || !pair.exists() || pair.colorLayout() != VK_IMAGE_LAYOUT_UNDEFINED) return;
        VkCommandBuffer command = this.context.beginCommands();
        pair.clearWith(command, 0x4100, new float[4], 1.0);
        this.context.endCommands(command, "initialize framebuffer before first sample");
    }

    /**
     * {@return whether a chain pair colour image has to be initialized before it is published for
     * sampling}. The pure half of {@link #initializeChainPairColorForSampling(long, int)},
     * package-private and static so the rule is pinned without a device: the bootstrap is owed
     * exactly in the one state where no submitted command buffer has ever transitioned the image -
     * its tracked layout is still {@code UNDEFINED}. Any other recorded layout is proof a
     * transition already happened, and a bootstrap there would only add a submission.
     */
    static boolean facet$chainPairColorSamplingInitNeeded(int trackedLayout) {
        return trackedLayout == VK_IMAGE_LAYOUT_UNDEFINED;
    }

    /**
     * Initializes the chain pair colour image at {@code slot} (0 = the pair's own) for sampling
     * when it has never been transitioned, completing the bootstrap in its own submission before
     * the caller publishes it - the discipline {@link #initializeChainPairForSampling(long)}
     * established for slot 0 at first publication, extended to every slot and to the seats that
     * <em>re</em>publish.
     * <p>
     * A recreated pair is born in {@code UNDEFINED} (see {@code Pair.ensure}), and the seats that
     * follow a recreation - the stale-name prune and the chain-output sync in the present path -
     * re-point a published name at the fresh image and mark the new wrapper as a pair image, whose
     * descriptor declares {@code GENERAL}. Without this call the name stands over an image no
     * submitted command buffer has ever transitioned, and the first sample draw trips
     * VUID-vkCmdDraw-None-09600 (the startup-window residue: five hits on one handle while the
     * loading screen's own framebuffer pair was recreated ahead of any draw into it). In every
     * settled state the rule above makes this a no-op, so republishing a living image pays no
     * submission and records no barrier.
     */
    public void initializeChainPairColorForSampling(long identity, int slot) {
        checkAlive();
        if (slot <= 0) {
            initializeChainPairForSampling(identity);
            return;
        }
        Pair pair = existingChainPair(identity);
        if (pair == null || !facet$chainPairColorSamplingInitNeeded(pair.extraColorLayoutAt(slot))
                || pair.extraColorImages == null || slot - 1 >= pair.extraColorCount
                || pair.extraColorImages[slot - 1] == 0L) {
            return;
        }
        VkCommandBuffer command = this.context.beginCommands();
        initializeExtraColorIfUndefined(identity, slot, command);
        this.context.endCommands(command, "initialize recreated framebuffer slot before republish");
    }

    /**
     * {@return whether the frame image has to be initialized before it is published for sampling}.
     * <p>
     * The pure half of {@link #initializeFrameImageForSampling()}, package-private and static so the
     * rule is pinned without a device. The owned colour image needs its one-time bootstrap only in
     * the one state where it has never been transitioned - its tracked layout is still
     * {@code UNDEFINED} - and no present borrow is live. While a borrow is live the tracked layout
     * describes the borrowed image rather than the owned one, and publication over a borrow is
     * refused at the publication entry, so the owned image's turn never comes in that state; in
     * every settled state the frame's own acquire has already moved the image, and a bootstrap
     * would only add a submission.
     */
    static boolean facet$frameImageSamplingInitNeeded(boolean liveBorrow, int trackedColorLayout) {
        return !liveBorrow && trackedColorLayout == VK_IMAGE_LAYOUT_UNDEFINED;
    }

    /**
     * The frame image's counterpart of {@link #initializeChainPairForSampling(long)}.
     * <p>
     * The owned colour image is created in {@code UNDEFINED}, and its only initial transition used
     * to be the frame's own acquire, recorded into a frame submission. A sampler can reach the
     * image ahead of that submission: the publication this call precedes hands it to a post chain
     * whose flush can submit first, and the descriptor - written against the published wrapper's
     * standing {@code GENERAL} declaration - then samples an image no submitted command buffer has
     * ever transitioned (VUID-vkCmdDraw-None-09600; one hit on the first frame a borrow bypass put
     * main-colour sampling back on the owned image, after a borrow-only stretch had left it in
     * {@code UNDEFINED} past the title screens). While frames borrow the swapchain image the owned
     * image is never touched, so that state can persist long past the first frame.
     * <p>
     * The bootstrap completes before publication, in its own submission like the pair's: the
     * initial transition in {@code Pair.recordAcquire}'s TOP_OF_PIPE form, then a clear so the
     * sampled content is defined rather than whatever the allocation's memory held. Only the
     * colour image is published, so only it is initialized; the depth's first transition stays with
     * the frame's own acquire. The barrier and the clear name {@link #colorImage()} - which, the
     * guard above having excluded a live borrow, answers the owned image - keeping the
     * borrow-lifetime discipline the landed guard pins: no barrier or clear in this class names
     * the owned image field behind a borrow. The game's own first clear still applies at the
     * first attach; this writes no game state, it only makes the image legal to sample.
     * <p>
     * The bootstrap lands the image in {@link #COLOR_RENDER_LAYOUT} - through the transfer layout the
     * clear needs, since {@code vkCmdClearColorImage} does not accept the attachment layout - which is
     * where the frame's own acquire would have put it, so a sampler that transitions from the tracked
     * layout finds the image where the record says it is.
     */
    public void initializeFrameImageForSampling() {
        checkAlive();
        if (!facet$frameImageSamplingInitNeeded(hasLivePresentBorrow(), this.colorImageLayout)) {
            return;
        }
        VkCommandBuffer command = this.context.beginCommands();
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
            barrier.get(0).sType$Default()
                    .image(colorImage())
                    .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(DEPTH_TRANSFER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
            barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                    VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barrier);
            // The barrier above is the move, so this is where the tracked record of it belongs -
            // the same placement Pair.recordAcquire keeps for its own record.
            noteColorImageLayout(command, DEPTH_TRANSFER_LAYOUT);
            VkClearColorValue color = VkClearColorValue.calloc(stack);
            VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
            vkCmdClearColorImage(command, colorImage(), DEPTH_TRANSFER_LAYOUT, color, range);
            VkImageMemoryBarrier.Buffer toRender = VkImageMemoryBarrier.calloc(1, stack);
            toRender.get(0).sType$Default()
                    .image(colorImage())
                    .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(COLOR_RENDER_LAYOUT)
                    .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                    .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                            | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_TRANSFER_READ_BIT);
            toRender.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
            BackendCallCounters.noteBarrier();
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    CONSUMER_STAGES, 0, null, null, toRender);
            noteColorImageLayout(command, COLOR_RENDER_LAYOUT);
            Discrim1957Probe.logOwner("initialize", colorImage(), COLOR_RENDER_LAYOUT, true,
                    command.address());
        }
        this.context.endCommands(command, "initialize frame image before first sample");
    }

    /**
     * {@return whether a live present borrow can be materialized into the target's owned SAMPLED
     * colour image on the active command buffer} (#1494): requires a live borrow whose swapchain
     * supports {@code TRANSFER_SRC}, valid borrowed/owned handles, an open command buffer outside
     * any dynamic rendering pass, and positive extent. Pure and static so contract tests pin the
     * full decision table without a device.
     */
    static boolean facet$canMaterializeBorrowToOwned(boolean borrowLive, int swapchainUsage,
            long borrowedImage, long ownedImage, long ownedView,
            boolean commandRecording, boolean inRenderPass, int width, int height) {
        return borrowLive
                && (swapchainUsage & SwapchainCreateArguments.USAGE_TRANSFER_SRC) != 0
                && borrowedImage != VK_NULL_HANDLE
                && ownedImage != VK_NULL_HANDLE
                && ownedView != VK_NULL_HANDLE
                && commandRecording
                && !inRenderPass
                && width > 0 && height > 0;
    }

    /**
     * {@return the Y-flipped source offsets {@code {x0, y0, x1, y1}} for materializing a display-order
     * borrowed swapchain image into the GL-order owned colour image}: exact inverse of
     * {@link VulkanSwapchain#presentBlitSourceOffsets}.
     */
    static int[] facet$borrowMaterializeSourceOffsets(int width, int height) {
        return facet$borrowMaterializeSourceOffsetsInto(width, height, new int[4]);
    }

    /**
     * Fills {@code out} with the Y-flipped source offsets {@code {0, height, width, 0}} and
     * returns it (#1822 next61). Every component is rewritten on every call, so a refill never
     * leaves a previous materialization's extent behind. Static and device-free so the fill
     * itself is executable in a contract test.
     */
    static int[] facet$borrowMaterializeSourceOffsetsInto(int width, int height, int[] out) {
        out[0] = 0;
        out[1] = height;
        out[2] = width;
        out[3] = 0;
        return out;
    }

    /** {@return the destination offsets {@code {x0, y0, x1, y1}} for borrow-to-owned materialization}. */
    static int[] facet$borrowMaterializeDestOffsets(int width, int height) {
        return facet$borrowMaterializeDestOffsetsInto(width, height, new int[4]);
    }

    /**
     * Fills {@code out} with the destination offsets {@code {0, 0, width, height}} and returns
     * it (#1822 next61). Every component is rewritten on every call, so a refill never leaves a
     * previous materialization's extent behind.
     */
    static int[] facet$borrowMaterializeDestOffsetsInto(int width, int height, int[] out) {
        out[0] = 0;
        out[1] = 0;
        out[2] = width;
        out[3] = height;
        return out;
    }

    /** Instance check delegating to {@link #facet$canMaterializeBorrowToOwned}. */
    public boolean canMaterializeBorrowToOwned(boolean commandRecording, boolean inRenderPass) {
        if (this.deleted) {
            return false;
        }
        PresentEngine engine = this.context == null ? null : this.context.presentEngine();
        int usage = engine == null ? 0 : engine.swapchainUsage();
        PresentEngine.BorrowedImage borrow = livePresentBorrow();
        long borrowed = borrow != null ? borrow.image() : VK_NULL_HANDLE;
        return facet$canMaterializeBorrowToOwned(borrow != null, usage, borrowed,
                this.colorImage, this.colorView, commandRecording, inRenderPass, this.width, this.height);
    }

    /**
     * Copies the live borrowed present image into this target's owned SAMPLED colour image on
     * {@code command} with a vertical flip (display-order -> GL-order), leaving the borrowed image
     * in its prior layout and the owned image in {@code VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL}
     * (#1494: avoids the 1-frame pure-black {@code borrow-live} publication refusal when a mod
     * such as Blur samples main on the first frame pause opens).
     *
     * @return {@code true} if the owned colour image now holds the materialized frame content
     */
    public boolean materializeBorrowedColorToOwned(VkCommandBuffer command) {
        checkAlive();
        if (command == null || command.address() == 0L || !canMaterializeBorrowToOwned(true, false)) {
            return false;
        }
        // Close any Lane 3 main dynamic rendering pass held on this buffer before emitting barriers/blit.
        DirectGlFrameBridge.closeConverterRendering(command);
        long borrowedImage = this.presentBorrow.image();
        long ownedImage = this.colorImage;
        long cmdAddr = command.address();
        int recordedBorrowed = VulkanGlTexture.recordingLayoutOf(cmdAddr, borrowedImage);
        int borrowedLayout = recordedBorrowed != VK_IMAGE_LAYOUT_UNDEFINED
                ? recordedBorrowed : this.colorImageLayout;
        int recordedOwned = VulkanGlTexture.recordingLayoutOf(cmdAddr, ownedImage);
        int ownedLayout = recordedOwned != VK_IMAGE_LAYOUT_UNDEFINED
                ? recordedOwned : this.ownedColorImageLayout;
        // #1494 K31 M31-A: the branch record at this entry - which layout
        // the borrowed image resolved to, and whether the UNDEFINED
        // clear-without-blit branch below is the one taken. Recording
        // only; the probe owns the gate and the cap.
        if (Discrim1494PresentProbe.k31ShouldRecordBranch()) {
            Discrim1494PresentProbe.noteK31Branch(recordedBorrowed, this.colorImageLayout,
                    ownedLayout, borrowedImage, ownedImage,
                    borrowedLayout == VK_IMAGE_LAYOUT_UNDEFINED);
        }
        int queueFamily = this.context.queueFamilyIndex();
        try (MemoryStack stack = stackPush()) {
            if (borrowedLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
                VkImageMemoryBarrier.Buffer toDst = VkImageMemoryBarrier.calloc(1, stack);
                toDst.get(0).sType$Default()
                        .image(ownedImage)
                        .oldLayout(ownedLayout).newLayout(DEPTH_TRANSFER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(ownedLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                                : (VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                        | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT))
                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                toDst.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command,
                        ownedLayout == VK_IMAGE_LAYOUT_UNDEFINED
                                ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT : VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toDst);
                VkClearColorValue opaqueBlack = VkClearColorValue.calloc(stack);
                opaqueBlack.float32(3, 1.0f);
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                        .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
                vkCmdClearColorImage(command, ownedImage, DEPTH_TRANSFER_LAYOUT, opaqueBlack, range);
                VkImageMemoryBarrier.Buffer toSampled = VkImageMemoryBarrier.calloc(1, stack);
                toSampled.get(0).sType$Default()
                        .image(ownedImage)
                        .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                toSampled.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                        0, null, null, toSampled);
            } else {
                VkImageMemoryBarrier.Buffer pre = VkImageMemoryBarrier.calloc(2, stack);
                pre.get(0).sType$Default()
                        .image(borrowedImage)
                        .oldLayout(borrowedLayout).newLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT);
                pre.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                pre.get(1).sType$Default()
                        .image(ownedImage)
                        .oldLayout(ownedLayout).newLayout(DEPTH_TRANSFER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(ownedLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                                : (VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                        | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT))
                        .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                pre.get(1).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, pre);

                int[] srcOff = facet$borrowMaterializeSourceOffsetsInto(this.width, this.height,
                        this.borrowMaterializeSrcOffsetsScratch);
                int[] dstOff = facet$borrowMaterializeDestOffsetsInto(this.width, this.height,
                        this.borrowMaterializeDstOffsetsScratch);
                org.lwjgl.vulkan.VkImageBlit.Buffer region = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
                region.get(0).srcSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.get(0).srcOffsets().get(0).set(srcOff[0], srcOff[1], 0);
                region.get(0).srcOffsets().get(1).set(srcOff[2], srcOff[3], 1);
                region.get(0).dstSubresource().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                region.get(0).dstOffsets().get(0).set(dstOff[0], dstOff[1], 0);
                region.get(0).dstOffsets().get(1).set(dstOff[2], dstOff[3], 1);
                vkCmdBlitImage(command, borrowedImage, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        ownedImage, DEPTH_TRANSFER_LAYOUT, region, VK_FILTER_NEAREST);

                VkImageMemoryBarrier.Buffer post = VkImageMemoryBarrier.calloc(2, stack);
                post.get(0).sType$Default()
                        .image(borrowedImage)
                        .oldLayout(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL).newLayout(borrowedLayout)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_READ_BIT)
                        .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                | VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT);
                post.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                post.get(1).sType$Default()
                        .image(ownedImage)
                        .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                post.get(1).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                        0, null, null, post);
            }
        }
        Discrim1957Probe.logOwner("materialize-post", ownedImage,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, true, cmdAddr);
        // #1494: the owned image now holds this frame's content, so a composed present of
        // this frame may serve it.
        this.ownedColorWritten = true;
        this.ownedColorImageLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        VulkanForeignLayoutLedger.facet$journalOwned("OWNER_ADVANCE site=materializeBorrowedColorToOwned"
                + " layout=" + VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        VulkanGlTexture.noteExternalForeignLayout(command, ownedImage, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        return true;
    }

    public void clearChainPair(long identity, VkCommandBuffer command) {
        Pair pair = existingChainPair(identity);
        if (pair != null) {
            DirectGlFrameBridge.closeConverterRendering(command);
            pair.clear(command);
        }
    }

    /**
     * {@return whether a pair clear is recorded inside the pass that follows it}.
     * <p>
     * The rule lives on {@code Pair} because that is the class whose clear it changes; this accessor is what the
     * backend and the test read, because {@code Pair} is private to this class.
     */
    static boolean facet$pairClearInPass() {
        return Pair.PAIR_CLEAR_IN_PASS;
    }

    /**
     * {@return whether a deferred clear has to move the depth to the attachment layout first}.
     * <p>
     * Package-private and static so the rule is pinned without a device; see
     * {@link Pair#facet$deferredClearNeedsDepthBarrier(int)}.
     */
    static boolean facet$deferredClearNeedsDepthBarrier(int depthLayout) {
        return Pair.facet$deferredClearNeedsDepthBarrier(depthLayout);
    }

    /**
     * {@return the deferred clear's extent along one axis, clamped to the attachment}; see
     * {@link Pair#facet$deferredClearExtent(int, int)}.
     */
    static int facet$deferredClearExtent(int passExtent, int pairExtent) {
        return Pair.facet$deferredClearExtent(passExtent, pairExtent);
    }

    /**
     * {@return whether a pair's colour tuple must be rebuilt for a draw into {@code attachments} targets};
     * package-private and static so the rule is pinned without a device; see
     * {@link Pair#facet$extrasNeedRebuild(int, int)}.
     */
    static boolean facet$extrasNeedRebuild(int liveExtraCount, int attachments) {
        return Pair.facet$extrasNeedRebuild(liveExtraCount, attachments);
    }

    /**
     * {@return whether a pair must be rebuilt for an ensure}; package-private and static so the rule is pinned
     * without a device; see {@link Pair#facet$pairRebuildNeeded(boolean, boolean, TargetFormatClass,
     * TargetFormatClass)}.
     */
    static boolean facet$pairRebuildNeeded(boolean sizeMatches, boolean sharedMatches,
            TargetFormatClass liveClass, TargetFormatClass wantedClass) {
        return Pair.facet$pairRebuildNeeded(sizeMatches, sharedMatches, liveClass, wantedClass);
    }

    /**
     * Defers the identity's chain-pair clear to the pass that follows it; see {@link Pair#PAIR_CLEAR_IN_PASS}.
     *
     * @return whether a pair existed and the clear was deferred
     */
    public boolean deferChainPairClear(long identity, VkCommandBuffer command) {
        Pair pair = existingChainPair(identity);
        if (pair == null) {
            return false;
        }
        pair.deferClear(command);
        return true;
    }

    /** {@return whether the identity's chain pair is waiting for a deferred clear}. */
    public boolean chainPairHasDeferredClear(long identity) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.hasDeferredClear();
    }

    /**
     * {@return the colour the identity's deferred chain-pair clear will apply, or null when no pair
     * exists} (#1880 pair-clear audit instrument: the deferred clear executes from this snapshot, so
     * logging it at defer time logs the applied rgba).
     */
    public float[] chainPairDeferredClearColour(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null ? null : pair.deferredClearColourCopy();
    }

    /**
     * The refill-scratch form of {@link #chainPairDeferredClearColour}: the
     * deferred colour is copied into the caller-owned {@code out} (all four
     * components rewritten) and {@code out} is returned, or null when no pair
     * exists. The sole production caller, the pair-clear audit read in
     * {@code Lane2ImmediateRecorder}, reads the components synchronously into
     * its audit line and retains nothing, so the per-clear clone the copying
     * form paid on every deferred chain-pair clear is removed (#1822); the
     * copying form keeps its copy semantics for every other caller.
     */
    public float[] chainPairDeferredClearColourInto(long identity, float[] out) {
        Pair pair = existingChainPair(identity);
        return pair == null ? null : pair.deferredClearColourInto(out);
    }

    /** Copies {@code source}'s four components into {@code out} and returns {@code out}. */
    static float[] facet$copyClearColourInto(float[] source, float[] out) {
        System.arraycopy(source, 0, out, 0, 4);
        return out;
    }

    /**
     * Records the identity's deferred chain-pair clear inside the pass that has just begun.
     *
     * @return whether a clear was waiting
     */
    public boolean recordChainPairDeferredClear(long identity, VkCommandBuffer command, int width, int height) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.recordDeferredClearAttachments(command, width, height);
    }

    /**
     * The deferred clear for a pass that attaches {@code colorAttachments} colour targets; see
     * {@link Pair#recordDeferredClearAttachments(VkCommandBuffer, int, int, int)}.
     *
     * @return whether a clear was waiting
     */
    public boolean recordChainPairDeferredClear(long identity, VkCommandBuffer command, int width, int height,
            int colorAttachments) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.recordDeferredClearAttachments(command, width, height, colorAttachments);
    }

    /**
     * Records a deferred clear using the open window's attachment signature for masked draws.
     *
     * @return whether a clear was waiting
     */
    public boolean recordChainPairDeferredClear(long identity, VkCommandBuffer command, int width, int height,
            int colorAttachments, int colorFormat, int openColorCount, int depthFormat, MaskedClearDraw maskedDraw) {
        Pair pair = existingChainPair(identity);
        return pair != null && pair.recordDeferredClearAttachments(command, width, height, colorAttachments,
                colorFormat, openColorCount, depthFormat, maskedDraw);
    }

    /**
     * A game's own {@code glClear} against the identity's pair, with the colour and depth the game latched.
     * <p>
     * Recorded at the point the clear was consumed, which keeps it between the draws before it and the draws after it
     * - the once-per-frame clear in {@link #clearChainPair} is the pair's initialisation, while this is an explicit
     * mid-frame clear: measured in the fixture's clear-order phase, where a second {@code framebufferClear} after a
     * drawn quad must erase that quad (before this route it was counted and dropped, and the quad survived).
     * The pair's {@code acquired} barrier is honoured: a pair that never recorded its acquire gets it here first,
     * exactly as {@link Pair#clear} does.
     *
     * @return whether any clear commands were recorded (false when the pair does not exist yet)
     */
    public boolean applyGameClearToChainPair(long identity, VkCommandBuffer command, int mask,
            float[] rgba, double depth) {
        return applyGameClearToChainPair(identity, command, mask, rgba, depth, 0xF);
    }

    /**
     * {@link #applyGameClearToChainPair(long, VkCommandBuffer, int, float[], double)} with the
     * channel mask the clear was issued under: a partial mask takes the masked form for the
     * colour half instead of erasing every channel.
     */
    public boolean applyGameClearToChainPair(long identity, VkCommandBuffer command, int mask,
            float[] rgba, double depth, int channelMask) {
        return applyGameClearToChainPair(identity, command, mask, rgba, depth, channelMask,
                FramebufferClearState.current().stencil());
    }

    public boolean applyGameClearToChainPair(long identity, VkCommandBuffer command, int mask,
            float[] rgba, double depth, int channelMask, int stencilValue) {
        checkAlive();
        Pair pair = existingChainPair(identity);
        if (pair == null || !pair.exists() || command == null || command.address() == 0L) {
            return false;
        }
        // Close any Lane 3 main dynamic rendering pass held on this buffer: pair.clearWith records
        // vkCmdPipelineBarrier + vkCmdClearColorImage/vkCmdClearDepthStencilImage (or MaskedClearDraw's
        // own vkCmdBeginRendering), all of which are invalid inside an active dynamic rendering pass
        // (#1494 Blur pause-phase VUID 09553/09554/09556/07891/01181/clear-renderpass).
        DirectGlFrameBridge.closeConverterRendering(command);
        pair.clearWith(command, mask, rgba, depth, channelMask, facet$maskedClearDraw(), stencilValue);
        return true;
    }

    /** {@return how many chain-pair image sets have been created}, the cache key for name-to-image resolutions. */
    public long chainPairGenerationTotal() {
        return this.chainPairGenerations;
    }

    /**
     * {@return which images the identity's chain pair holds now}, 0 before it exists. Changes whenever the pair is
     * created or replaced, at any size.
     */
    public long chainPairGeneration(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null || !pair.exists() ? 0L : pair.generation;
    }

    /** {@return the identity's chain-pair extent as {w, h}}, or null before the pair exists. */
    public long[] chainPairExtent(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null || !pair.exists() ? null : new long[] {pair.width, pair.height};
    }

    /** Zero-allocation width getter for hot-path off-target windows; returns 0 before the pair exists. */
    public int chainPairWidth(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null || !pair.exists() ? 0 : pair.width;
    }

    /** Zero-allocation height getter for hot-path off-target windows; returns 0 before the pair exists. */
    public int chainPairHeight(long identity) {
        Pair pair = existingChainPair(identity);
        return pair == null || !pair.exists() ? 0 : pair.height;
    }

    /**
     * {@return one component of a chain pair's extent, or {@code fallback} when the
     * scalar getters reported 0 for it}. A live pair's extent is always positive
     * ({@code Pair.ensure} refuses a non-positive size), so a component of 0 from
     * {@link #chainPairWidth} / {@link #chainPairHeight} means exactly what a null
     * {@link #chainPairExtent} meant: no pair, or a pair that does not exist yet.
     * Callers that only need the two components as locals read them through the
     * scalar getters and this fallback instead of taking a fresh {@code long[2]}
     * from {@code chainPairExtent} on every call (#1822).
     */
    static int facet$chainPairComponentOrFallback(int component, int fallback) {
        return component == 0 ? fallback : component;
    }

    public String chainPairSelfTest(long identity, VkCommandBuffer command) {
        Pair pair = existingChainPair(identity);
        if (pair == null) {
            return "no pair for identity";
        }
        DirectGlFrameBridge.closeConverterRendering(command);
        return pair.selfTest(command);
    }

    /**
     * {@return whether this image is a live chain pair's colour image}, across identities.
     * <p>
     * The checks that ask "is this published name sampling a chain image" predate the per-identity pairs and have no
     * identity in hand; their question is a membership test over the pool, not a lookup.
     */
    public boolean isChainPairColorImage(long image) {
        return image != 0L && this.chainPairOwners.containsKey(image);
    }

    /** {@return every chain pair's identity}, for iteration in the dump and summary paths. */
    public java.util.Set<Long> chainPairIdentities() {
        return this.chainPairs.keySet();
    }

    /** {@return the identity whose chain pair holds this colour image}, or {@code Long#MIN_VALUE} when none does. */
    public long chainPairIdentityForImage(long image) {
        return image == 0L ? Long.MIN_VALUE : this.chainPairOwners.getOrDefault(image, Long.MIN_VALUE);
    }

    /** #1494 K32 B1: the pair colour image owning {@code view} (default pair or any chain pair slot), or 0. */
    public long facet$pairColorImageForView(long view) {
        if (view == 0L) {
            return 0L;
        }
        if (this.defaultPair.colorView == view) {
            return this.defaultPair.colorImage;
        }
        for (Pair pair : this.chainPairs.values()) {
            if (pair.colorView == view) {
                return pair.colorImage;
            }
            for (int i = 0; i < pair.extraColorCount; i++) {
                if (pair.extraColorViews[i] == view) {
                    return pair.extraColorImages[i];
                }
            }
        }
        return 0L;
    }

    /** {@return one line per pair}, naming the counters that used to be one unlabelled set. */
    public String pairSummary() {
        StringBuilder summary = new StringBuilder(this.defaultPair.summary());
        for (java.util.Map.Entry<Long, Pair> entry : this.chainPairs.entrySet()) {
            summary.append(' ').append(entry.getValue().summary());
        }
        return summary.toString();
    }

    /**
     * Which of the two pairs an off-target draw identity renders into: {@link #defaultPair} for identity 0 - the
     * default framebuffer, which under the stub carries the game's finished-frame composites - and {@link #chainPairs}
     * for every other non-main identity, the game's own framebuffers, of which the entity-outline silhouette is the
     * measured case.
     * <p>
     * The rule lives here because this class owns the two pairs; the backend routes by it and labels its attribution
     * counters with it, so the counters and the drawing cannot disagree. It is public and static - and touches no
     * device - so the CPU contract test can exercise it without a GPU, which is the same reason
     * {@code ImmediateGroupQueue.retireGroupsForTarget} is written that way.
     *
     * @param identity the framebuffer identity the game bound, as the frame mixin reports it
     * @return the pair label, "default-pair" or "chain-pair"
     */
    public static String pairLabelForIdentity(long identity) {
        return identity == 0L ? "default-pair" : "chain-pair";
    }


    // ---- BH-14 census: how many identities share how few images --------------------------------------------------
    //
    // The routing rule below sends identity 0 to the default pair and *every other* non-main identity to the chain
    // pair, so two non-main identities in one frame draw into the same two images: one identity's clear or draw can
    // reach the other's content between its draw and the copy that reads it. That is a fact about the ownership, not
    // a symptom, and this census turns it into numbers the report can carry: the distinct non-main identities seen,
    // the distinct main identities, and the largest number of identities sharing one pair. When the per-identity
    // image lands, "widest pair" must fall to 1 and the pair count must rise to the identity count - that is the
    // acceptance this counter exists to make readable.
    private static final java.util.Set<Long> CENSUS_NON_MAIN = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Set<Long> CENSUS_MAIN = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final java.util.Map<String, java.util.Set<Long>> CENSUS_PAIR_MEMBERS =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.Set<Long>>();

    /** Records one routed bind: the identity, whether it is main, and which pair it therefore owns. */
    public static void noteIdentityForCensus(long identity, boolean isMain) {
        (isMain ? CENSUS_MAIN : CENSUS_NON_MAIN).add(Long.valueOf(identity));
        // The per-identity chain pair landed: a non-main identity's pair key is its own name, so the census's
        // "widest pair" falls to 1 when every identity owns its image - the acceptance the counter exists to read.
        // The frame-image and default-pair routes keep their shared labels; they are single-owner by design.
        String route = routeLabelForBinding(identity, isMain);
        String pair = "chain-pair".equals(route) ? route + ":" + Long.toHexString(identity) : route;
        java.util.Set<Long> members = CENSUS_PAIR_MEMBERS.get(pair);
        if (members == null) {
            members = java.util.concurrent.ConcurrentHashMap.newKeySet();
            java.util.Set<Long> existing = CENSUS_PAIR_MEMBERS.putIfAbsent(pair, members);
            if (existing != null) {
                members = existing;
            }
        }
        members.add(Long.valueOf(identity));
    }

    /** {@return the BH-14 census as one line}: identities, pairs, and the widest pair's member count. */
    public static String identityPairCensus() {
        int widest = 0;
        String widestPair = "none";
        StringBuilder pairs = new StringBuilder();
        for (java.util.Map.Entry<String, java.util.Set<Long>> entry : CENSUS_PAIR_MEMBERS.entrySet()) {
            if (pairs.length() > 0) {
                pairs.append(',');
            }
            pairs.append(entry.getKey()).append('=').append(entry.getValue().size());
            if (entry.getValue().size() > widest) {
                widest = entry.getValue().size();
                widestPair = entry.getKey();
            }
        }
        return "mainIdentities=" + CENSUS_MAIN.size()
                + " nonMainIdentities=" + CENSUS_NON_MAIN.size()
                + " pairs=" + CENSUS_PAIR_MEMBERS.size()
                + " widestPair=" + widestPair + "(" + widest + " identities share it)"
                + " perPair=[" + pairs + "]";
    }

    /**
     * Which image a bound framebuffer's draws actually render into, as the backend routes them - not which pair an
     * identity <em>would</em> take if it were off-target. The two answers differ for the main framebuffer, and the
     * census used to print only the second: the game's main framebuffer identity is a non-zero
     * {@code System.identityHashCode}, so a bind census line read {@code main=true pair=chain-pair}, which conflates
     * "this is the delivered image" with "these draws go to the outline pair". The routing itself never had that
     * ambiguity - {@code Lane2ImmediateRecorder} keys it on the main flag, {@code offTarget = !currentRenderTargetIsMain}
     * - so this is the label that was wrong, and this method is the one place the two questions are separated:
     * the main framebuffer renders into the frame image, identity 0 into {@link #defaultPair} and every other
     * non-main identity into {@link #chainPairs}.
     *
     * @param identity the framebuffer identity the game bound
     * @param isMain   whether that framebuffer is the game's own main one ({@code mc.getFramebuffer()})
     * @return "frame-image", "default-pair" or "chain-pair"
     */
    public static String routeLabelForBinding(long identity, boolean isMain) {
        // Identity 0 is the window (GL name 0 is the default framebuffer), so its draws go to the frame image in every
        // phase. Routing it to a pair instead made the window's own picture and the picture a name-0 copy reads two
        // different images: measured on the main menu, the panorama's faces were drawn into the frame image while the
        // copy that feeds the blur still read the pair, and the presented menu came out washed out and flat
        // (presentedDistinctColours 96k -> 21k, top mean (164,167,177) -> (203,201,198)). One image for the window in
        // both directions is vanilla's own semantics and removes the phase dependence the earlier rule had.
        return isMain || identity == 0L ? "frame-image" : pairLabelForIdentity(identity);
    }

    /**
     * One owned colour+depth pair and its whole lifecycle: created on first use at the size the caller asks for,
     * replaced when that size changes, cleared once per frame from UNDEFINED, and released by {@link #delete()}.
     * <p>
     * The two instances differ in one thing only - the identity whose draws they receive - and that is what the
     * label on every counter of theirs says. The pair itself has no idea which stream feeds it, so the lifecycle is
     * written once here rather than twice beside two sets of fields.
     */
    private final class Pair {

        /** How this pair is named in every counter that describes it. */
        private final String label;
        /**
         * Whether this pair's images allocate from the context's dedicated frame-target image pool
         * (prescription (f)). Chain pairs do: their population is identity-driven and unbounded, so it
         * is isolated in its own pool. The default pair does not - it is pinned to the frame and bounded
         * (its extras are slot-capped), so chain growth can never refuse it.
         */
        private final boolean dedicatedPool;
        private long colorImage;
        private SlabAllocator.SlabAllocation colorAllocation;
        private long colorView;
        private long depthImage;
        private SlabAllocator.SlabAllocation depthAllocation;
        private long depthView;
        /**
         * The depth image's attachment view (both aspects on a stencil-bearing format) beside
         * {@link #depthView}, the sampling view - the pair's twin of the main target's split, with the
         * same ownership rule: destroyed with the pair's own depth, only forgotten for a borrowed one.
         */
        private long depthStencilView;
        private int width;
        private int height;
        /**
         * Extra colour images for attachment slots 1.. of a multi-target framebuffer (index = slot - 1), with
         * their memories, views and recorded layouts. Null until the pair is asked to hold more than one colour
         * target; the pair's own colour image above is always slot 0. The extras live and die with the pair's
         * current size: {@link #ensure} retires them with the rest, and the caller re-asks for the count it needs
         * after every ensure, which is what keeps a resized pair from holding images at the old extent.
         */
        private long[] extraColorImages;
        private SlabAllocator.SlabAllocation[] extraColorAllocations;
        private long[] extraColorViews;
        private int[] extraColorLayouts;
        private int extraColorCount;
        /**
         * Scratch for the masked clear's view array (#1822 next60), sized exactly
         * {@code 1 + extraColorCount} - the length is the attachment count
         * {@link MaskedClearDraw#recordDynamic} records - and reallocated only when
         * that count changes, so a steady-state masked clear allocates nothing.
         * {@code recordDynamic} reads the views synchronously into stack attachment
         * structs and retains neither the array nor its values, and nothing
         * reachable from it re-enters a masked clear on this pair, so one
         * pair-owned array, refilled before every use, cannot alias across clears.
         */
        private long[] maskedClearViewsScratch;
        /** False until the first clear has moved the pair out of the layout it was created in (UNDEFINED). */
        private boolean acquired;
        /**
         * The layout this pair's colour image is actually in, moved by the same calls that move it.
         * <p>
         * The frame image has carried this since the present path needed it ({@code colorImageLayout} above); the pair
         * did not, and that asymmetry is what the chain pair's validation messages measure. The pair is attached by a
         * pass that declares the constant {@code GENERAL} ({@code COLOR_RENDER_LAYOUT}) while the published wrapper that
         * stands for the same image records {@code SHADER_READ_ONLY_OPTIMAL} whenever it is sampled
         * ({@code VulkanGlTexture.ensureSampledLayout}), and nothing recorded the image's own state between the two.
         * {@code VUID-vkCmdDraw-None-09600} on image 0x370000000037 then appears in both directions (legs
         * r212-world-hud18/hud24/hud26/hud27/hud28/hud29, 2 per leg): "expects GENERAL -- instead SHADER_READ_ONLY" and
         * the reverse. This field is the fact the two sides are compared against.
         */
        private int colorImageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        /**
         * The format class this pair's colour images are allocated in (QUEUE 404, S3). An attribute of the
         * pair, not of its slot: it is fixed for the pair's current images, and a different wanted class is a
         * rebuild, exactly like a different size (rule R3). A pair starts in the frame's own class - the
         * default pair is identity 0's pair and identity 0 is pinned to the frame (rule R1) - and a chain
         * pair's first ensure replaces it with the class its identity resolved, which is never the frame's
         * BGRA class: BGRA enters only through the pin.
         */
        private TargetFormatClass formatClass;
        private int creations;
        /** Unique across pairs and evictions: the generation of the pair's current images. */
        private long generation;
        private int clears;
        private int selfTests;
        /** True iff color image was cleared to (0,0,0,0) with full channel mask and has had no draws since. */
        private boolean clearedTransparentBlack;

        private Pair(String label, boolean dedicatedPool) {
            this.label = label;
            this.dedicatedPool = dedicatedPool;
            this.formatClass = GllessFrameTarget.this.frameFormatClass;
        }

        /** {@return whether {@code image} is one of this pair's colour images (slot 0 or an extra)}. */
        private boolean ownsColorImage(long image) {
            if (image == 0L) {
                return false;
            }
            if (image == this.colorImage) {
                return true;
            }
            if (this.extraColorImages != null) {
                for (int i = 0; i < this.extraColorCount; i++) {
                    if (this.extraColorImages[i] == image) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** {@return the layout this pair's colour image is actually in}. */
        private int colorLayout() {
            return this.colorImageLayout;
        }

        /** Records a layout this pair's colour image has been moved to, by whoever moved it. */
        private void noteColorLayout(int layout) {
            this.colorImageLayout = layout;
        }

        private boolean exists() {
            return this.colorView != VK_NULL_HANDLE && this.depthView != VK_NULL_HANDLE;
        }

        private boolean matches(int requestedWidth, int requestedHeight) {
            return exists() && this.width == requestedWidth && this.height == requestedHeight;
        }

        /** {@return whether this pair's colour images are allocated in {@code wanted}} (QUEUE 404's named rule). */
        private boolean matchesFormat(TargetFormatClass wanted) {
            return this.formatClass == wanted;
        }

        /**
         * {@return whether a pair must be rebuilt for an ensure}: the pure form of {@link #ensure}'s early
         * return, so the rule is pinned without a device. A live pair is kept only when the size matches, the
         * shared-depth borrow is the one asked for, and the format class is the one asked for - a class change
         * retires and recreates the pair, as a size change does (rule R3), because the existing framebuffers
         * and render passes name the old format.
         */
        static boolean facet$pairRebuildNeeded(boolean sizeMatches, boolean sharedMatches,
                TargetFormatClass liveClass, TargetFormatClass wantedClass) {
            return !(sizeMatches && sharedMatches && liveClass == wantedClass);
        }

        /** {@return whether the images this pair holds now have not had their one legal-use self-test yet}. */
        private boolean needsSelfTest() {
            return exists() && this.selfTests < this.creations;
        }

        /**
         * {@return whether the live extras are not the ones a draw into {@code attachments} colour targets needs}.
         * Pure and static so the rule is pinned without a device: the extras are exactly slots 1..attachments-1,
         * and their extent is the pair's own (a resize retires them, so a live set is never at a stale size).
         */
        static boolean facet$extrasNeedRebuild(int liveExtraCount, int attachments) {
            return liveExtraCount != Math.max(0, attachments - 1);
        }

        /** {@return how many colour targets this pair currently holds images for} (1 = the pair's own only). */
        private int colorCount() {
            return exists() ? 1 + this.extraColorCount : 0;
        }

        /** The colour image at a slot of this pair (0 = its own), or 0 when that slot holds none. */
        private long colorImageAt(int slot) {
            if (slot == 0) {
                return this.colorImage;
            }
            return slot > 0 && slot - 1 < this.extraColorCount ? this.extraColorImages[slot - 1] : 0L;
        }

        /** The colour view at a slot of this pair (0 = its own), or 0 when that slot holds none. */
        private long colorViewAt(int slot) {
            if (slot == 0) {
                return this.colorView;
            }
            return slot > 0 && slot - 1 < this.extraColorCount ? this.extraColorViews[slot - 1] : 0L;
        }

        /** The recorded layout of the colour image at a slot of this pair (0 = its own). */
        private int colorLayoutAt(int slot) {
            return slot <= 0 ? colorLayout() : extraColorLayoutAt(slot);
        }

        /** {@return the slot an image fills in this pair} (0 = its own colour image), or -1 when it fills none. */
        private int colorSlotForImage(long image) {
            if (image == 0L) {
                return -1;
            }
            if (image == this.colorImage) {
                return 0;
            }
            for (int i = 0; i < this.extraColorCount; i++) {
                if (this.extraColorImages[i] == image) {
                    return i + 1;
                }
            }
            return -1;
        }

        /** {@return a copy of the live extra colour images} (slots 1..), or null when there are none. */
        private long[] extraColorImageSnapshot() {
            if (this.extraColorCount == 0) {
                return null;
            }
            long[] snapshot = new long[this.extraColorCount];
            System.arraycopy(this.extraColorImages, 0, snapshot, 0, this.extraColorCount);
            return snapshot;
        }

        /**
         * Makes this pair hold colour images for {@code attachments} colour targets at its current size, building
         * the extras on first ask and rebuilding them when the count changes. Asking for 1 drops the extras.
         * A pair that does not exist yet is left alone - the extras belong to a pair, and {@link #ensure} is what
         * creates one; the window ensures the pair first and the colours second.
         */
        private void ensureExtras(int attachments) {
            checkAlive();
            if (!exists()) {
                return;
            }
            if (!facet$extrasNeedRebuild(this.extraColorCount, attachments)) {
                return;
            }
            retireExtras();
            if (attachments <= 1) {
                return;
            }
            int extras = attachments - 1;
            long[] images = new long[extras];
            SlabAllocator.SlabAllocation[] allocations = new SlabAllocator.SlabAllocation[extras];
            long[] views = new long[extras];
            int[] layouts = new int[extras];
            try {
                for (int i = 0; i < extras; i++) {
                    // The tuple's images are the pair's own class (rule R4): one class per tuple, because the
                    // render pass declares one format for every colour attachment.
                    AllocatedImage allocated = allocateImage(true, this.width, this.height, this.formatClass,
                            this.dedicatedPool);
                    images[i] = allocated.image;
                    allocations[i] = allocated.allocation;
                    views[i] = allocated.view;
                    layouts[i] = VK_IMAGE_LAYOUT_UNDEFINED;
                }
                this.extraColorImages = images;
                this.extraColorAllocations = allocations;
                this.extraColorViews = views;
                this.extraColorLayouts = layouts;
                this.extraColorCount = extras;
            } catch (RuntimeException | LinkageError error) {
                // No half tuple is left behind, as in ensure(): the images built so far live only in the
                // local arrays above (the fields adopt them after the loop, and releaseExtras() reads the
                // fields), so they are destroyed and released here in place - nothing has recorded
                // against them yet.
                VkDevice device = context.device();
                for (int i = 0; i < extras; i++) {
                    if (views[i] != VK_NULL_HANDLE) {
                        vkDestroyImageView(device, views[i], null);
                    }
                    if (images[i] != VK_NULL_HANDLE) {
                        vkDestroyImage(device, images[i], null);
                    }
                    releaseAllocation(allocations[i]);
                }
                releaseExtras();
                throw error;
            }
        }

        /**
         * Hands the extras to {@link VulkanRetireQueue}, like {@link #retire()} does for the pair's own images:
         * a rebuild runs mid-session, while a command buffer that recorded against these views may still be open.
         */
        private void retireExtras() {
            if (this.extraColorCount == 0) {
                return;
            }
            VkDevice device = context.device();
            final long[] images = this.extraColorImages;
            final SlabAllocator.SlabAllocation[] allocations = this.extraColorAllocations;
            final long[] views = this.extraColorViews;
            final int count = this.extraColorCount;
            this.extraColorImages = null;
            this.extraColorAllocations = null;
            this.extraColorViews = null;
            this.extraColorLayouts = null;
            this.extraColorCount = 0;
            for (int i = 0; i < count; i++) {
                final long view = views[i];
                final long image = images[i];
                if (view != VK_NULL_HANDLE) {
                    VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, view, null));
                }
                if (image != VK_NULL_HANDLE) {
                    VulkanRetireQueue.retire(device.address(), () -> vkDestroyImage(device, image, null));
                }
                releaseAllocation(allocations[i]);
            }
        }

        /** Destroys the extras in place; only for images no command buffer can still name (see {@link #release()}). */
        private void releaseExtras() {
            if (this.extraColorImages == null) {
                this.extraColorCount = 0;
                return;
            }
            VkDevice device = context.device();
            for (int i = 0; i < this.extraColorCount; i++) {
                if (this.extraColorViews[i] != VK_NULL_HANDLE) {
                    vkDestroyImageView(device, this.extraColorViews[i], null);
                }
                if (this.extraColorImages[i] != VK_NULL_HANDLE) {
                    vkDestroyImage(device, this.extraColorImages[i], null);
                }
                releaseAllocation(this.extraColorAllocations[i]);
            }
            this.extraColorImages = null;
            this.extraColorAllocations = null;
            this.extraColorViews = null;
            this.extraColorLayouts = null;
            this.extraColorCount = 0;
        }

        /** The recorded layout of an extra colour slot, UNDEFINED when the slot holds none. */
        private int extraColorLayoutAt(int slot) {
            return slot > 0 && slot - 1 < this.extraColorCount && this.extraColorLayouts != null
                    ? this.extraColorLayouts[slot - 1] : VK_IMAGE_LAYOUT_UNDEFINED;
        }

        /** Records a layout an extra colour image has been moved to, by whoever moved it (the sampling side). */
        private void noteExtraColorLayout(int slot, int layout) {
            if (slot > 0 && slot - 1 < this.extraColorCount) {
                this.extraColorLayouts[slot - 1] = layout;
            }
        }

        /**
         * Moves every extra colour image that is not in {@code GENERAL} there, in one barrier call: the move a
         * pass that attaches them requires first, because the pass declares {@code GENERAL} as their initial
         * layout. An extra the sampling side left read-only comes back the same way - its recorded layout is the
         * barrier's source, which is why the sampling side reports its moves through
         * {@link #noteExtraColorLayout}.
         */
        private void recordExtrasAcquire(VkCommandBuffer command) {
            if (this.extraColorCount == 0) {
                return;
            }
            int pending = 0;
            for (int i = 0; i < this.extraColorCount; i++) {
                if (this.extraColorLayouts[i] != VK_IMAGE_LAYOUT_GENERAL) {
                    pending++;
                }
            }
            if (pending == 0) {
                return;
            }
            int queueFamily = context.queueFamilyIndex();
            try (MemoryStack stack = stackPush()) {
                VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(pending, stack);
                int index = 0;
                for (int i = 0; i < this.extraColorCount; i++) {
                    int from = this.extraColorLayouts[i];
                    if (from == VK_IMAGE_LAYOUT_GENERAL) {
                        continue;
                    }
                    VkImageMemoryBarrier barrier = barriers.get(index++);
                    barrier.sType$Default()
                            .image(this.extraColorImages[i])
                            .oldLayout(from).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                            .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                            .srcAccessMask(from == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                                    : VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                                    | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                    barrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                    this.extraColorLayouts[i] = VK_IMAGE_LAYOUT_GENERAL;
                }
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, CONSUMER_STAGES,
                        CONSUMER_STAGES, 0, null, null, barriers);
            }
        }

        /**
         * Makes the extras' out-of-pass clears visible to the pass that follows, layouts unchanged: the extras are
         * cleared in {@code GENERAL} (not the transfer layout the pair's own colour may use), so this is the
         * transfer-write to attachment dependency {@link #recordClearToAttachment} records for the pair's images,
         * for the extras alone.
         */
        private void recordExtrasClearToAttachment(VkCommandBuffer command) {
            if (this.extraColorCount == 0) {
                return;
            }
            // Every extra's barrier here is GENERAL to GENERAL - all self-transitions with identical
            // masks - so the whole set is one memory barrier (harvest B2), however many extras ride.
            try (MemoryStack stack = stackPush()) {
                recordSelfTransitionMemoryBarrier(command, stack, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        CONSUMER_STAGES, VK_ACCESS_TRANSFER_WRITE_BIT,
                        VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            }
        }

        /** Clears every extra colour image with the pair's current clear colour, in {@code GENERAL}. */
        private void clearExtras(VkCommandBuffer command, VkClearColorValue color,
                VkImageSubresourceRange range) {
            if (this.extraColorCount == 0) {
                return;
            }
            recordExtrasAcquire(command);
            range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
            for (int i = 0; i < this.extraColorCount; i++) {
                vkCmdClearColorImage(command, this.extraColorImages[i], VK_IMAGE_LAYOUT_GENERAL, color, range);
            }
            recordExtrasClearToAttachment(command);
        }

        /**
         * Makes the pair exist at the requested size, creating it on first use and replacing it when the size
         * changes. A freed pair is destroyed here, so the caller must have settled the GPU before asking for a
         * different size - the same precondition the frame target's own re-creation has, and for the same reason:
         * the validation layer has already caught one destroy of an image still in use by a command buffer.
         * <p>
         * The images are created in {@code VK_IMAGE_LAYOUT_UNDEFINED}; {@link #clear} records the one-way move to
         * the {@code GENERAL} layout the render pass declares, so it (or {@link #selfTest}) must be recorded before
         * any render pass binds these views.
         */
        private void ensure(int requestedWidth, int requestedHeight) {
            ensure(requestedWidth, requestedHeight, 0L, null, this.formatClass);
        }

        /**
         * {@link #ensure(int, int)} with a borrowed depth: when {@code sharedDepth} is non-null it is the
         * shared store's allocated image for {@code sharedKey}, and the pair renders
         * into that depth instead of allocating its own. The store keeps ownership (see {@link #sharedDepthKey});
         * the pair's colour is rebuilt exactly as a resize rebuilds it, so engaging sharing costs one pair
         * recreation, on the first window that asks for it.
         */
        private void ensure(int requestedWidth, int requestedHeight, long sharedKey, AllocatedImage sharedDepth) {
            ensure(requestedWidth, requestedHeight, sharedKey, sharedDepth, this.formatClass);
        }

        /**
         * {@link #ensure(int, int, long, long[])} in a wanted format class: the pair is rebuilt when the class
         * differs from the live one, through the same retire path a resize takes (rule R3).
         */
        private void ensure(int requestedWidth, int requestedHeight, long sharedKey, AllocatedImage sharedDepth,
                TargetFormatClass wantedClass) {
            checkAlive();
            if (requestedWidth <= 0 || requestedHeight <= 0) {
                throw new IllegalArgumentException(this.label + " pair size must be positive, got "
                        + requestedWidth + "x" + requestedHeight);
            }
            boolean sharedMatches = this.sharedDepthKey == sharedKey
                    && (sharedDepth == null || this.depthImage == sharedDepth.image);
            if (!facet$pairRebuildNeeded(matches(requestedWidth, requestedHeight), sharedMatches,
                    this.formatClass, wantedClass)) {
                return;
            }
            retire();
            try {
                AllocatedImage color = allocateImage(true, requestedWidth, requestedHeight, wantedClass,
                        this.dedicatedPool);
                this.colorImage = color.image;
                this.colorAllocation = color.allocation;
                this.colorView = color.view;
                if (sharedDepth != null) {
                    this.depthImage = sharedDepth.image;
                    this.depthAllocation = null;
                    this.depthView = sharedDepth.view;
                    this.depthStencilView = sharedDepth.attachmentView;
                } else {
                    AllocatedImage depth = allocateImage(false, requestedWidth, requestedHeight,
                            TargetFormatClass.RGBA8_UNORM, this.dedicatedPool);
                    this.depthImage = depth.image;
                    this.depthAllocation = depth.allocation;
                    this.depthView = depth.view;
                    this.depthStencilView = depth.attachmentView;
                }
                this.width = requestedWidth;
                this.height = requestedHeight;
                this.acquired = false;
                // A pair that was just created holds images nothing has transitioned yet.
                this.colorImageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
                this.creations++;
                this.generation = GllessFrameTarget.this.nextChainPairGeneration();
                // Set with the depth ownership, last: until here the pair must still read as the pair it was,
                // so a failure above leaves release() freeing the old images under the old class.
                this.formatClass = wantedClass;
                // Set last: until here the pair must still read as owning whatever depth release() would free.
                this.sharedDepthKey = sharedDepth != null ? sharedKey : 0L;
            } catch (RuntimeException | LinkageError error) {
                // No half pair is left behind: a retry starts from nothing and delete() still frees whatever exists.
                release();
                throw error;
            }
        }

        /** Reused clear structures; see clear(). */
        private VkImageSubresourceRange clearRange;
        private VkClearColorValue clearColour;
        private VkClearDepthStencilValue clearDepthValue;
        private float[] clearColourFloats;

        /**
         * Records the clears the game's own framebuffer receives before it draws into it: colour (0,0,0,0) and
         * depth 1.0, the transparent black and far plane {@code glClear} leaves behind, in the {@code GENERAL}
         * layout both {@code vkCmdClearColorImage} and {@code vkCmdClearDepthStencilImage} accept.
         * <p>
         * Three things are recorded, in this order, because each one is what makes the next legal:
         * <ol>
         * <li>on first use only, one barrier per image moving UNDEFINED to GENERAL - the layout these images were
         * created in has undefined content, and a clear into an image the validation layer still believes is
         * UNDEFINED is a layout mismatch rather than a clear;</li>
         * <li>the colour clear and the depth/stencil clear, both in GENERAL;</li>
         * <li>a barrier from the transfer write the clears are to the attachment reads and writes the pass that
         * follows performs, so the pass cannot load the pre-clear content.</li>
         * </ol>
         * Recorded outside a render pass instance, as both clear commands require. The commands land in the
         * caller's command buffer, which is the one the pair's pass will be recorded into.
         */
        private void clear(VkCommandBuffer command) {
            // A recorded clear supersedes a deferred one: the two are the same clear, and leaving the flag set would
            // make the next pass clear an image it does not attach.
            this.deferredClearPending = false;
            checkAlive();
            if (command == null || command.address() == 0L) {
                throw new IllegalArgumentException(this.label + " pair clear needs a command buffer");
            }
            if (!exists()) {
                throw new IllegalStateException("ensure must run before the " + this.label + " pair is cleared");
            }
            try (MemoryStack stack = stackPush()) {
                if (!this.acquired) {
                    recordAcquire(command);
                    this.acquired = true;
                }
                // The clear's structures are the same every frame: one range, one colour, one depth value. Building them
                // on the stack per clear put three allocations and a float[4] on a path that runs once per pair per
                // frame; the values still come from GL every time, because a mod may change its clear colour.
                if (this.clearRange == null) {
                    this.clearRange = VkImageSubresourceRange.malloc();
                    // All four fields, not two: malloc memory is not zeroed, and the clear read a garbage baseArrayLayer
                    // (1163873110 in the validation message) because only the counts were set. The canonical gate caught
                    // it as VUID-vkCmdClearColorImage-baseArrayLayer-01472 on a plain leg.
                    this.clearRange.baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
                    this.clearColour = VkClearColorValue.malloc();
                    this.clearDepthValue = VkClearDepthStencilValue.malloc();
                    this.clearColourFloats = new float[4];
                }
                VkImageSubresourceRange range = this.clearRange;

                // The game's own clear colour and depth, not a renderer-chosen one: this pair is the framebuffer's
                // image, and glClear on a framebuffer clears with the current glClearColor - a mod's 256x256 target
                // keeps its own background (measured: the fixture's 0x081020 read back as 0 under the fixed pair
                // clear, every untouched pixel a mismatch).
                float[] clearColor = this.clearColourFloats;
                FramebufferClearState.current().clearColor(clearColor);
                VkClearColorValue color = this.clearColour;
                color.float32(0, clearColor[0]);
                color.float32(1, clearColor[1]);
                color.float32(2, clearColor[2]);
                color.float32(3, clearColor[3]);
                range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                // One barrier for both images, not two: the colour and depth transitions are the same
                // ALL_COMMANDS -> TRANSFER dependency on two images of one pair, and recording them separately put two
                // vkCmdPipelineBarrier calls on a path that runs once per pair per frame (12 a frame on the measured
                // world scene, where GregTech's bloom chain binds a mip pyramid of framebuffers). The clears below are
                // both TRANSFER-stage writes, so moving the depth transition ahead of the colour clear changes no
                // ordering the GPU has to honour.
                toTransfer(command, true, true);
                vkCmdClearColorImage(command, this.colorImage, colorClearLayout(), color, range);

                VkClearDepthStencilValue depth = this.clearDepthValue;
                depth.depth((float) FramebufferClearState.current().depth())
                        .stencil(FramebufferClearState.current().stencil());
                range.aspectMask(depthAspectMask());
                vkCmdClearDepthStencilImage(command, this.depthImage, DEPTH_TRANSFER_LAYOUT, depth, range);

                // The extra targets of a multi-target framebuffer clear with the same colour: glClear clears
                // every draw buffer, and a tuple whose later slots kept undefined content would hand the
                // composite exactly the garbage GL says cannot be there.
                clearExtras(command, color, range);

                recordClearToAttachment(command);
                this.clearedTransparentBlack = (clearColor[0] == 0.0f && clearColor[1] == 0.0f && clearColor[2] == 0.0f && clearColor[3] == 0.0f);
                this.clears++;
                // #1494 K34: every recorded clear of this pair takes the next
                // order tag, so a publish door can state whether the pair's
                // last clear was recorded before or after its producing
                // window. Audit interval only; a no-op in every other run.
                Discrim1494PresentProbe.noteK34PairClear(this.colorImage);
            }
        }

        /**
         * The pair's once-per-frame clear is recorded as one {@code vkCmdClearAttachments} inside the pass that
         * follows it, instead of two {@code vkCmdClear*Image} calls and the two barriers that make them legal.
         * <p>
         * Why: the window split put the pair clear at 19 us a window against 12 us for the command-buffer begin and
         * 10 us for the acquire, and the world scene clears 12 pairs a frame (GregTech's bloom chain binds a mip
         * pyramid of framebuffers). The clear is outside the pass because {@code vkCmdClear*Image} requires it, and
         * that is what costs the barriers: the image has to be moved to a transfer layout and back, and the transfer
         * write has to be made visible to the attachment reads that follow. Inside the pass none of that exists - the
         * attachment is already in the layout the pass declares, and the clear is ordered by the pass itself.
         * <p>
         * Adopted in round 54: the paired measurement (legs r53a/r53b, AMD) put {@code winHead} at 0.1 ms a frame
         * with the clear outside the pass and 0.0 with it inside, and the acceptance legs on both GPUs found no
         * validation message and no picture change. The colour is cleared in the attachment layout rather than in
         * {@code TRANSFER_DST_OPTIMAL}, the layout the colour clear uses for its fast clear on Intel, so the Intel
         * leg is the one that says the fast clear survives the move.
         */
        static final boolean PAIR_CLEAR_IN_PASS = true;

        /** Whether a clear is waiting for the pass that follows it; see {@link #PAIR_CLEAR_IN_PASS}. */
        private boolean deferredClearPending;
        private final float[] deferredClearColour = new float[4];
        private float deferredClearDepth;
        private int deferredClearStencil;
        /** The channel mask in force when the clear was deferred, snapshotted with the colour under deferClear's live-read rule. */
        private int deferredChannelMask = 0xF;

        /** {@return whether a clear is waiting for the pass that follows it}. */
        boolean hasDeferredClear() {
            return this.deferredClearPending;
        }

        /**
         * Records everything the deferred clear needs before the pass begins, and defers the clear itself.
         * <p>
         * The acquire is the same one {@link #clear} records. The depth's layout is the one thing that can still need
         * a barrier: a pair that was just created is in {@code TRANSFER_DST_OPTIMAL} after its acquire, and the pass
         * declares the attachment layout, so the move has to happen before rendering begins. In the steady
         * state the depth is already in the attachment layout (the pass's own finalLayout leaves it there), so this
         * records nothing at all.
         */
        /** {@return a copy of the colour snapshotted by {@link #deferClear} (#1880 pair-clear audit instrument)}. */
        float[] deferredClearColourCopy() {
            return this.deferredClearColour.clone();
        }

        /** The into-form of {@link #deferredClearColourCopy}: refills {@code out} and returns it. */
        float[] deferredClearColourInto(float[] out) {
            return facet$copyClearColourInto(this.deferredClearColour, out);
        }

        void deferClear(VkCommandBuffer command) {
            checkAlive();
            if (command == null || command.address() == 0L) {
                throw new IllegalArgumentException(this.label + " pair clear needs a command buffer");
            }
            if (!exists()) {
                throw new IllegalStateException("ensure must run before the " + this.label + " pair is cleared");
            }
            if (!this.acquired) {
                recordAcquire(command);
                this.acquired = true;
            }
            if (facet$deferredClearNeedsDepthBarrier(depthLayout())) {
                recordDepthToRender(command);
            }
            FramebufferClearState.current().clearColor(this.deferredClearColour);
            this.deferredClearDepth = (float) FramebufferClearState.current().depth();
            this.deferredClearStencil = FramebufferClearState.current().stencil();
            // The channel mask rides with the colour: this snapshot follows the same live-read
            // rule as the colour above (deferClear runs while the game's clear state is the
            // state the pair is being initialised under), and the in-pass recording honors a
            // partial mask with the masked form instead of erasing every channel.
            this.deferredChannelMask = NativeRasterState.current().colorMask();
            this.deferredClearPending = true;
            this.clearedTransparentBlack = !MaskedClearDraw.requiresMaskedForm(this.deferredChannelMask)
                    && this.deferredClearColour[0] == 0.0f && this.deferredClearColour[1] == 0.0f
                    && this.deferredClearColour[2] == 0.0f && this.deferredClearColour[3] == 0.0f;
            this.clears++;
            Discrim1494PresentProbe.noteK34PairClear(this.colorImage);
        }

        /**
         * {@return whether a deferred clear has to move the depth to the attachment layout first}.
         * <p>
         * Package-private and static so the rule is pinned without a device: the pass declares the attachment layout
         * as its initialLayout, and a clear recorded inside it cannot change that.
         */
        static boolean facet$deferredClearNeedsDepthBarrier(int depthLayout) {
            return depthLayout != DEPTH_RENDER_LAYOUT;
        }

        /**
         * {@return the clear rect's extent along one axis, clamped to the attachment}.
         * <p>
         * {@code vkCmdClearAttachments} requires every rect to lie inside the render area, and the render area is the
         * framebuffer's - which is built from the pair's views. The two agree in the ordinary case, but the caller
         * passes the pass's render area, and a pass whose area was taken from the frame rather than from the pair
         * would ask for a rect larger than the attachment. Clamping is the same clear over the pixels that exist;
         * an unknown pair extent ({@code <= 0}) leaves the caller's value alone rather than clearing nothing.
         */
        static int facet$deferredClearExtent(int passExtent, int pairExtent) {
            if (passExtent <= 0) {
                return 0;
            }
            return pairExtent > 0 ? Math.min(passExtent, pairExtent) : passExtent;
        }

        /** Moves the depth image to the attachment layout the pass declares, for a deferred clear. */
        private void recordDepthToRender(VkCommandBuffer command) {
            try (MemoryStack stack = stackPush()) {
                if (isSelfTransition(depthLayout(), DEPTH_RENDER_LAYOUT)) {
                    // The depth already rests in the attachment layout: the barrier is the dependency
                    // alone, recorded as one memory barrier (harvest B2). The layout record below
                    // still runs - it is this record's own bookkeeping, as in the image form.
                    recordSelfTransitionMemoryBarrier(command, stack, CONSUMER_STAGES,
                            CONSUMER_STAGES, VK_ACCESS_TRANSFER_WRITE_BIT,
                            VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                                    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
                    depthLayout(command, DEPTH_RENDER_LAYOUT);
                    return;
                }
                VkImageMemoryBarrier.Buffer barrier = VkImageMemoryBarrier.calloc(1, stack);
                barrier.get(0).sType$Default().image(this.depthImage)
                        .oldLayout(depthLayout()).newLayout(DEPTH_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                                | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
                barrier.get(0).subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, CONSUMER_STAGES,
                        CONSUMER_STAGES, 0, null, null, barrier);
                depthLayout(command, DEPTH_RENDER_LAYOUT);
            }
        }

        /**
         * Records the deferred clear inside the pass that has just begun, and returns whether one was waiting.
         * <p>
         * The rect is the pass's render area, which is the pair's own extent: the framebuffer this pass attaches is
         * built from the pair's views, so the clear covers exactly the attachment. {@code vkCmdClearAttachments} is
         * not affected by the scissor, so a state the game left behind cannot shrink it.
         * <p>
         * The rect is clamped to the pair's own extent ({@link #facet$deferredClearExtent}): the caller passes the
         * pass's render area, and a pass whose area came from the frame rather than from the pair would otherwise ask
         * for a rect larger than the attachment - VUID-vkCmdClearAttachments-pRects-00016. The clamp is the same clear
         * over the pixels that exist, so it cannot change the picture.
         */
        boolean recordDeferredClearAttachments(VkCommandBuffer command, int width, int height) {
            return recordDeferredClearAttachments(command, width, height, 1);
        }

        /**
         * The deferred clear for a pass with {@code colorAttachments} colour attachments: glClear clears every
         * draw buffer with the one latched colour, so a multi-target pass gets one clear attachment per colour
         * slot it attaches, then the depth. The count is clamped to the tuple this pair actually holds - a clear
         * attachment naming a slot the pass does not attach is a validation error, and the caller passes the
         * count of the pass it began, which the window sized from this same tuple.
         */
        boolean recordDeferredClearAttachments(VkCommandBuffer command, int width, int height,
                int colorAttachments) {
            return recordDeferredClearAttachments(command, width, height, colorAttachments,
                    VK_FORMAT_UNDEFINED, 0, VK_FORMAT_UNDEFINED, null);
        }

        /**
         * The deferred clear with the masked form available: when the clear was deferred under
         * a partial channel mask, the colour half is drawn through {@code maskedDraw} (every
         * colour slot, the one colour - the same footprint the native form has here) and only
         * the depth stays a native clear attachment. Without a pass/draw pair, or under a full
         * mask, the recording is the native one, unchanged.
         */
        boolean recordDeferredClearAttachments(VkCommandBuffer command, int width, int height,
                int colorAttachments, int colorFormat, int openColorCount, int depthFormat, MaskedClearDraw maskedDraw) {
            if (!this.deferredClearPending) {
                return false;
            }
            this.deferredClearPending = false;
            if (command == null || command.address() == 0L || width <= 0 || height <= 0) {
                return false;
            }
            int clearWidth = facet$deferredClearExtent(width, this.width);
            int clearHeight = facet$deferredClearExtent(height, this.height);
            if (clearWidth <= 0 || clearHeight <= 0) {
                return false;
            }
            int colours = Math.max(1, Math.min(colorAttachments, 1 + this.extraColorCount));
            boolean masked = maskedDraw != null && openColorCount > 0
                    && MaskedClearDraw.requiresMaskedForm(this.deferredChannelMask);
            try (MemoryStack stack = stackPush()) {
                org.lwjgl.vulkan.VkClearRect.Buffer rect = org.lwjgl.vulkan.VkClearRect.calloc(1, stack);
                rect.get(0).rect().offset().set(0, 0);
                rect.get(0).rect().extent().set(clearWidth, clearHeight);
                rect.get(0).baseArrayLayer(0).layerCount(1);
                float effectiveDeferredDepth = facet$resolveDeferredDepth(
                        ClipControlState.current().depthMode() == ClipControlState.ZERO_TO_ONE,
                        this.deferredClearDepth, FramebufferClearState.current().depth());
                if (masked) {
                    maskedDraw.recordInPassDynamic(command, stack, colorFormat, openColorCount, depthFormat, -1,
                            this.deferredChannelMask, this.deferredClearColour, 0, 0, clearWidth, clearHeight);
                    org.lwjgl.vulkan.VkClearAttachment.Buffer depthOnly =
                            org.lwjgl.vulkan.VkClearAttachment.calloc(1, stack);
                    depthOnly.get(0).aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
                    depthOnly.get(0).colorAttachment(0);
                    depthOnly.get(0).clearValue().depthStencil().depth(effectiveDeferredDepth).stencil(this.deferredClearStencil);
                    vkCmdClearAttachments(command, depthOnly, rect);
                    return true;
                }
                org.lwjgl.vulkan.VkClearAttachment.Buffer attachments =
                        org.lwjgl.vulkan.VkClearAttachment.calloc(colours + 1, stack);
                for (int slot = 0; slot < colours; slot++) {
                    org.lwjgl.vulkan.VkClearAttachment colour = attachments.get(slot);
                    colour.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                    colour.colorAttachment(slot);
                    colour.clearValue().color()
                            .float32(0, this.deferredClearColour[0])
                            .float32(1, this.deferredClearColour[1])
                            .float32(2, this.deferredClearColour[2])
                            .float32(3, this.deferredClearColour[3]);
                }
                org.lwjgl.vulkan.VkClearAttachment depth = attachments.get(colours);
                depth.aspectMask(depthAspectMask());
                depth.colorAttachment(0);
                depth.clearValue().depthStencil().depth(effectiveDeferredDepth).stencil(this.deferredClearStencil);
                vkCmdClearAttachments(command, attachments, rect);
            }
            return true;
        }

        /**
         * {@link #clear} with explicit values and a mask, for a game-issued {@code glClear} replayed mid-recording.
         * <p>
         * Same barriers, same acquire-before-clear order; the colour and depth are the ones latched when the game
         * issued the clear, and the mask says which buffers it names (0x4000 colour, 0x0100 depth, 0x0400 stencil -
         * a stencil-only mask clears the depth image's stencil aspect alone, as GL does). Unlike the
         * once-per-frame clear this may run several times in one frame - the game's own ordering, not a policy.
         */
        /**
         * The initialisation form of {@link #clearWith(VkCommandBuffer, int, float[], double,
         * int, MaskedClearDraw)}: Facet's own values on a fresh pair (the sampling bootstrap),
         * always the full mask - there is no issued game clear whose mask could apply.
         */
        private void clearWith(VkCommandBuffer command, int mask, float[] rgba, double depthValue) {
            clearWith(command, mask, rgba, depthValue, 0xF, facet$maskedClearDraw());
        }

        private void clearWith(VkCommandBuffer command, int mask, float[] rgba, double depthValue,
                               int channelMask, MaskedClearDraw maskedDraw) {
            clearWith(command, mask, rgba, depthValue, channelMask, maskedDraw,
                    FramebufferClearState.current().stencil());
        }

        private void clearWith(VkCommandBuffer command, int mask, float[] rgba, double depthValue,
                               int channelMask, MaskedClearDraw maskedDraw, int stencilValue) {
            this.deferredClearPending = false;
            checkAlive();
            if (command == null || command.address() == 0L) {
                throw new IllegalArgumentException(this.label + " pair clear needs a command buffer");
            }
            if (!exists()) {
                throw new IllegalStateException("ensure must run before the " + this.label + " pair is cleared");
            }
            try (MemoryStack stack = stackPush()) {
                if (!this.acquired) {
                    recordAcquire(command);
                    this.acquired = true;
                }
                if ((mask & 0x4000) != 0 && MaskedClearDraw.requiresMaskedForm(channelMask)) {
                    // A partial channel mask: the colour half takes the masked form (the
                    // native image clear would erase the masked-off channels), the depth
                    // half stays native. See recordMaskedClearWith.
                    recordMaskedClearWith(command, stack, rgba, depthValue,
                            (mask & 0x0100) != 0, channelMask, maskedDraw);
                    this.clearedTransparentBlack = false;
                    this.clears++;
                    Discrim1494PresentProbe.noteK34PairClear(this.colorImage);
                    return;
                }
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).levelCount(1).layerCount(1);
                // One barrier for whichever images this clear names; see the note in clear().
                boolean depthTouched = (mask & 0x0100) != 0 || (mask & 0x0400) != 0;
                toTransfer(command, (mask & 0x4000) != 0, depthTouched);
                if ((mask & 0x4000) != 0) {
                    VkClearColorValue color = VkClearColorValue.calloc(stack);
                    color.float32(0, rgba[0]);
                    color.float32(1, rgba[1]);
                    color.float32(2, rgba[2]);
                    color.float32(3, rgba[3]);
                    range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                vkCmdClearColorImage(command, this.colorImage, colorClearLayout(), color, range);
                }
                if (depthTouched) {
                    VkClearDepthStencilValue depth = VkClearDepthStencilValue.calloc(stack);
                    depth.depth((float) depthValue).stencil(stencilValue);
                    range.aspectMask(facet$gameClearAspect((mask & 0x0100) != 0, (mask & 0x0400) != 0,
                            VulkanDepthFormat.chosen(context.physicalDevice())));
                    vkCmdClearDepthStencilImage(command, this.depthImage, DEPTH_TRANSFER_LAYOUT, depth, range);
                }
                if ((mask & 0x4000) != 0 && this.extraColorCount > 0) {
                    VkClearColorValue extraColor = VkClearColorValue.calloc(stack);
                    extraColor.float32(0, rgba[0]);
                    extraColor.float32(1, rgba[1]);
                    extraColor.float32(2, rgba[2]);
                    extraColor.float32(3, rgba[3]);
                    clearExtras(command, extraColor, range);
                }
                recordClearToAttachment(command);
                if ((mask & 0x4000) != 0) {
                    this.clearedTransparentBlack = (rgba[0] == 0.0f && rgba[1] == 0.0f && rgba[2] == 0.0f && rgba[3] == 0.0f);
                }
                this.clears++;
                Discrim1494PresentProbe.noteK34PairClear(this.colorImage);
            }
        }

        /**
         * The masked form of {@link #clearWith}'s colour half, for a clear issued under a
         * partial channel mask: the colour images are NOT moved to the transfer layout (the
         * masked draw attaches them in {@code GENERAL}, the layout they rest in), the draw
         * writes the clear colour through the channel mask over the colour view and every
         * extra view in one dynamic-rendering instance (one format class per tuple, so one
         * pipeline serves them all), and the depth half - already moved to the transfer
         * layout alone - is cleared natively as in {@link #clearWith}.
         */
        private void recordMaskedClearWith(VkCommandBuffer command, MemoryStack stack, float[] rgba,
                                           double depthValue, boolean depthBit, int channelMask,
                                           MaskedClearDraw maskedDraw) {
            toTransfer(command, false, depthBit);
            if (this.colorInTransfer) {
                // A previous clear sequence left the colour in the transfer layout; its
                // hand-back is what normally returns it, so return it here before drawing.
                int queueFamily = context.queueFamilyIndex();
                VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(1, stack);
                barriers.get(0).sType$Default().image(this.colorImage)
                        .oldLayout(DEPTH_TRANSFER_LAYOUT).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                barriers.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, CONSUMER_STAGES,
                        CONSUMER_STAGES, 0, null, null, barriers);
                this.colorInTransfer = false;
            }
            if (this.extraColorCount > 0) {
                recordExtrasAcquire(command);
            }
            // The ordering the native path gets from the colour image's transfer move,
            // without the move: prior attachment, transfer and shader accesses complete and
            // are made available before the draw's writes. GENERAL to GENERAL, as in the
            // extras' own hand-back shape.
            {
                // GENERAL to GENERAL: a pure self-transition, recorded as one memory barrier
                // (harvest B2).
                recordSelfTransitionMemoryBarrier(command, stack, CONSUMER_STAGES,
                        CONSUMER_STAGES, GllessFrameTarget.colorToTransferSrcAccessMask(),
                        VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            }
            long[] views = this.maskedClearViewsScratch;
            if (views == null || views.length != 1 + this.extraColorCount) {
                views = new long[1 + this.extraColorCount];
                this.maskedClearViewsScratch = views;
            }
            views = fillMaskedClearViews(views, this.colorView, this.extraColorViews,
                    this.extraColorCount);
            maskedDraw.recordDynamic(command, stack, views, this.formatClass.vkFormat(),
                    VK_IMAGE_LAYOUT_GENERAL, channelMask, rgba, this.width, this.height);
            if (depthBit) {
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack)
                        .levelCount(1).layerCount(1);
                VkClearDepthStencilValue depth = VkClearDepthStencilValue.calloc(stack);
                depth.depth((float) depthValue)
                        .stencil(FramebufferClearState.current().stencil());
                range.aspectMask(VK_IMAGE_ASPECT_DEPTH_BIT);
                vkCmdClearDepthStencilImage(command, this.depthImage, DEPTH_TRANSFER_LAYOUT, depth, range);
            }
            recordMaskedClearToAttachment(command);
        }

        /**
         * The masked form's hand-back, mirroring {@link #recordClearToAttachment}: the colour
         * images stay in {@code GENERAL} (no layout move happened), so the barrier is the
         * visibility half alone - the draw's colour-attachment writes made available to the
         * attachment reads and writes that follow - and the depth half is the native one's,
         * from wherever the depth sits to the attachment layout.
         */
        private void recordMaskedClearToAttachment(VkCommandBuffer command) {
            int colorAccess = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            int depthAccess = VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            try (MemoryStack stack = stackPush()) {
                if (isSelfTransition(depthLayout(), DEPTH_RENDER_LAYOUT)) {
                    // The colour and every extra are GENERAL to GENERAL by construction here, and
                    // with the depth already in the attachment layout no half owes a transition:
                    // one memory barrier with the union of the halves' masks (harvest B2). The
                    // layout record below is the image form's own bookkeeping and still runs.
                    recordSelfTransitionMemoryBarrier(command, stack, CONSUMER_STAGES,
                            CONSUMER_STAGES,
                            VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT,
                            colorAccess | depthAccess);
                    depthLayout(command, DEPTH_RENDER_LAYOUT);
                    return;
                }
                int queueFamily = context.queueFamilyIndex();
                VkImageMemoryBarrier.Buffer barriers =
                        VkImageMemoryBarrier.calloc(2 + this.extraColorCount, stack);
                VkImageMemoryBarrier colorBarrier = barriers.get(0);
                colorBarrier.sType$Default().image(this.colorImage)
                        .oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT).dstAccessMask(colorAccess);
                colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                for (int i = 0; i < this.extraColorCount; i++) {
                    VkImageMemoryBarrier extraBarrier = barriers.get(1 + i);
                    extraBarrier.sType$Default().image(this.extraColorImages[i])
                            .oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                            .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                            .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT).dstAccessMask(colorAccess);
                    extraBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                }
                VkImageMemoryBarrier depthBarrier = barriers.get(1 + this.extraColorCount);
                depthBarrier.sType$Default().image(this.depthImage)
                        .oldLayout(depthLayout()).newLayout(DEPTH_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(depthAccess);
                // A layout transition of a stencil-bearing depth image must name both aspects
                // (VUID-VkImageMemoryBarrier-image-03320): the native hand-back this mirrors
                // (recordClearToAttachment) goes through depthAspectMask(), and this seat's raw
                // depth-only mask is what the s7sf fly leg reported at barriers[1] once the
                // PR #502 dynamic-rendering rework put the masked clear on that path.
                depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, CONSUMER_STAGES,
                        CONSUMER_STAGES, 0, null, null, barriers);
                depthLayout(command, DEPTH_RENDER_LAYOUT);
            }
        }

        /**
         * Clears the depth of the pair and keeps its colour, which is the clear the game gives the default framebuffer
         * ({@code GlStateManager.clear(256)}; see {@link GllessFrameTarget#clearOffTarget}).
         * <p>
         * The colour is cleared once, on the pair's first use, so the first frame does not sample undefined content;
         * after that it accumulates, exactly as the real default framebuffer does. The barrier the colour needs is the
         * hand-back of the previous frame's attachment writes, not a transfer-write barrier: nothing transferred into it
         * this frame.
         */
        private void clearDepthOnly(VkCommandBuffer command) {
            this.deferredClearPending = false;
            checkAlive();
            if (command == null || command.address() == 0L) {
                throw new IllegalArgumentException(this.label + " pair clear needs a command buffer");
            }
            if (!exists()) {
                throw new IllegalStateException("ensure must run before the " + this.label + " pair is cleared");
            }
            try (MemoryStack stack = stackPush()) {
                boolean first = !this.acquired;
                if (first) {
                    recordAcquire(command);
                    this.acquired = true;
                }
                VkImageSubresourceRange range = VkImageSubresourceRange.calloc(stack).levelCount(1).layerCount(1);
                // One barrier for whichever images this clear names; see the note in clear(). The colour is only
                // transferred on the first use, which is the only time this path clears it.
                toTransfer(command, first, true);
                if (first) {
                    // First-use initialisation keeps the same rule as {@link #clear}: the game's own clear colour,
                    // because this image is a framebuffer's content and GL's framebuffer starts from the game's
                    // state, not a renderer-chosen one.
                    float[] clearColor = new float[4];
                    FramebufferClearState.current().clearColor(clearColor);
                    VkClearColorValue color = VkClearColorValue.calloc(stack);
                    color.float32(0, clearColor[0]);
                    color.float32(1, clearColor[1]);
                    color.float32(2, clearColor[2]);
                    color.float32(3, clearColor[3]);
                    range.aspectMask(VK_IMAGE_ASPECT_COLOR_BIT);
                    vkCmdClearColorImage(command, this.colorImage, colorClearLayout(), color, range);
                } else {
                    recordColourHandBack(command);
                }

                // The game's glClearDepth, because this clear is the game's own "clear just the depth" - the real
                // default framebuffer answers it with the recorded value, not with 1.0.
                VkClearDepthStencilValue depth = VkClearDepthStencilValue.calloc(stack);
                depth.depth((float) FramebufferClearState.current().depth())
                        .stencil(FramebufferClearState.current().stencil());
                range.aspectMask(depthAspectMask());
                vkCmdClearDepthStencilImage(command, this.depthImage, DEPTH_TRANSFER_LAYOUT, depth, range);

                recordClearToAttachment(command);
                if (first) {
                    float[] cc = new float[4];
                    FramebufferClearState.current().clearColor(cc);
                    this.clearedTransparentBlack = (cc[0] == 0.0f && cc[1] == 0.0f && cc[2] == 0.0f && cc[3] == 0.0f);
                }
                this.clears++;
                Discrim1494PresentProbe.noteK34PairClear(this.colorImage);
            }
        }

        /**
         * Hands the colour image's previous attachment writes back to the attachment reads and writes that follow.
         * <p>
         * The pair's colour is written by a render pass in one frame and loaded by a render pass in the next, and this
         * pair is not covered by the frame images' own acquire/release barriers, so without this the next pass's
         * attachment load has an execution dependency but no availability or visibility for the writes it is loading.
         * The layouts do not change: the pair is {@code GENERAL} before and after.
         */
        private void recordColourHandBack(VkCommandBuffer command) {
            // GENERAL to GENERAL: a pure self-transition, recorded as one memory barrier (harvest B2).
            try (MemoryStack stack = stackPush()) {
                recordSelfTransitionMemoryBarrier(command, stack, CONSUMER_STAGES,
                        CONSUMER_STAGES, VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT,
                        VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
            }
        }

        /**
         * Proves a pair can actually be written, which nothing before this did: it records the clears a real pass
         * starts from and the barriers around them, so the validation layer checks the image handles, the image
         * layouts, the aspect masks and the queue-family use of the whole sequence, and returns what was recorded
         * as one line.
         * <p>
         * No staging buffer is involved and none is needed: the point is not to read a pixel back but to show that
         * the commands record and are legal, which is what a wrong format, usage, aspect or layout would break. The
         * line names the pair and carries the two images' and views' handles, so a report can show they exist, are
         * distinct from the frame's own images, and were cleared at the size the game asked for.
         */
        private String selfTest(VkCommandBuffer command) {
            clear(command);
            this.selfTests++;
            return "glless " + this.label + " pair self-test #" + this.selfTests
                    + ": size=" + this.width + "x" + this.height
                    + " clearColor=(" + OFF_TARGET_CLEAR_RED + "," + OFF_TARGET_CLEAR_GREEN + ","
                    + OFF_TARGET_CLEAR_BLUE + "," + OFF_TARGET_CLEAR_ALPHA + ")"
                    + " clearDepth=" + OFF_TARGET_CLEAR_DEPTH + " clearStencil=0"
                    + " layout=GENERAL->GENERAL"
                    + " barrier=clearTransferWrite->attachmentReadWrite"
                    + " colorImage=0x" + Long.toHexString(this.colorImage)
                    + " depthImage=0x" + Long.toHexString(this.depthImage)
                    + " colorView=0x" + Long.toHexString(this.colorView)
                    + " depthView=0x" + Long.toHexString(this.depthView)
                    + " readback=none";
        }

        /** Where this pair's private depth image is: UNDEFINED, the clear's transfer layout, or the attachment layout. */
        private int depthLayout = VK_IMAGE_LAYOUT_UNDEFINED;

        /**
         * The shared depth store key this pair's depth image is borrowed from, or 0 when the depth is the
         * pair's own. GL keys depth storage by the texture — every Iris shadow framebuffer attaches the same
         * mainDepth texture — while a pair's depth is its own, so without this the shadow depth fragments
         * across the pairs of whichever family members were bound and there is no single image to copy from
         * or sample. A borrowed image is owned by the store: {@link #retire()} and {@link #release()} hand
         * back the reference, never the handles, and the layout record lives in the store entry, because two
         * pairs sharing one image cannot each keep a private belief about where it is.
         */
        private long sharedDepthKey;

        /** {@return where this pair's depth image actually is}, the store's record for a borrowed image. */
        private int depthLayout() {
            if (this.sharedDepthKey != 0L) {
                SharedDepth shared = sharedDepths.get(this.sharedDepthKey);
                if (shared != null) {
                    return shared.layout;
                }
            }
            return this.depthLayout;
        }

        /** Records where this pair's depth image has been moved to, in the store for a borrowed image. */
        private void depthLayout(int layout) {
            if (this.sharedDepthKey != 0L) {
                SharedDepth shared = sharedDepths.get(this.sharedDepthKey);
                if (shared != null) {
                    shared.layout = layout;
                    return;
                }
            }
            this.depthLayout = layout;
        }

        /**
         * Records where this pair's depth image has been moved to by a barrier in {@code command}, keeping both
         * the shared depth store and any published {@link VulkanGlTexture} foreign-layout ledger in step.
         */
        private void depthLayout(VkCommandBuffer command, int layout) {
            depthLayout(layout);
            if (this.sharedDepthKey != 0L && this.depthImage != 0L) {
                VulkanGlTexture.noteExternalForeignLayout(command, this.depthImage, layout);
            }
        }

        /** Whether the pair's colour sits in the clear's transfer layout. */
        private boolean colorInTransfer;

        /**
         * Moves whichever of the pair's images a clear is about to write into the transfer layout, in one barrier.
         * <p>
         * The colour and depth transitions are the same dependency - {@code ALL_COMMANDS} to {@code TRANSFER} - on two
         * images of one pair, so they belong in one {@code vkCmdPipelineBarrier}. They used to be two calls, one per
         * image, and the pair clear runs once per pair per frame: 12 a frame on the measured world scene, where
         * GregTech's bloom chain binds a mip pyramid of framebuffers and each level's pair is cleared. The window split
         * put that clear at 19 us a window against 12 us for the command-buffer begin and 10 us for the acquire, which
         * made it the largest named per-window item; one of its three barriers is what this removes.
         * <p>
         * Both clears that follow are {@code TRANSFER}-stage writes, so recording the depth transition before the
         * colour clear changes no ordering the GPU has to honour - and it waits for less, because the barrier's source
         * stage is {@code ALL_COMMANDS} and the colour clear has not been recorded yet.
         *
         * @param wantColor whether the caller is about to clear the colour image
         * @param wantDepth whether the caller is about to clear the depth image
         */
        private void toTransfer(VkCommandBuffer command, boolean wantColor, boolean wantDepth) {
            int images = GllessFrameTarget.facet$transferImages(wantColor, wantDepth,
                    this.colorInTransfer, depthLayout() == DEPTH_TRANSFER_LAYOUT);
            if (images == 0) {
                return;
            }
            boolean color = (images & TRANSFER_COLOR) != 0;
            boolean depth = (images & TRANSFER_DEPTH) != 0;
            try (MemoryStack stack = stackPush()) {
                VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc((color ? 1 : 0) + (depth ? 1 : 0), stack);
                int index = 0;
                if (color) {
                    VkImageMemoryBarrier barrier = barriers.get(index++);
                    barrier.sType$Default().image(this.colorImage)
                            .oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(DEPTH_TRANSFER_LAYOUT)
                            .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                            .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                            .srcAccessMask(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    barrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);
                    this.colorInTransfer = true;
                }
                if (depth) {
                    int from = depthLayout();
                    VkImageMemoryBarrier barrier = barriers.get(index);
                    barrier.sType$Default().image(this.depthImage)
                            .oldLayout(from).newLayout(DEPTH_TRANSFER_LAYOUT)
                            .srcQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                            .dstQueueFamilyIndex(org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED)
                            .srcAccessMask(from == VK_IMAGE_LAYOUT_UNDEFINED ? 0
                                    : VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT | VK_ACCESS_TRANSFER_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    barrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);
                    depthLayout(command, DEPTH_TRANSFER_LAYOUT);
                }
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, CONSUMER_STAGES, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, barriers);
            }
        }

        private int colorClearLayout() {
            return this.colorInTransfer ? DEPTH_TRANSFER_LAYOUT : VK_IMAGE_LAYOUT_GENERAL;
        }

        /**
         * The one-time move from the layout the pair was created in to the {@code GENERAL} layout every later
         * command assumes, with the clears that follow execution-ordered behind it. {@code TOP_OF_PIPE} as the
         * source is the same statement the frame images' first acquire makes: nothing has touched these images yet,
         * and the move discards the undefined content rather than preserving it.
         * <p>
         * Both destination access masks are the transfer write the clear performs, not the attachment accesses the
         * pass will perform: this barrier's destination stage is {@code TRANSFER}, and an access flag not supported
         * by a stage in the destination mask is exactly the kind of mismatch the validation layer rejects. The
         * attachment visibility is the following barrier's job.
         */
        private void recordAcquire(VkCommandBuffer command) {
            int queueFamily = context.queueFamilyIndex();
            // A private depth is UNDEFINED here, as the colour is. A borrowed (shared) depth may already
            // hold another pair's pass: the barrier then starts from the store's recorded layout and waits
            // for those writes instead of discarding them - a layout transition preserves content unless
            // the old layout is UNDEFINED, which for a shared image it is only on its first pair's acquire.
            int depthFrom = depthLayout();
            try (MemoryStack stack = stackPush()) {
                if (depthFrom == VK_IMAGE_LAYOUT_UNDEFINED) {
                    // Both images arrive from UNDEFINED with a zero source access mask under the same
                    // TOP_OF_PIPE to TRANSFER dependency, so the two moves belong in one barrier call -
                    // the same fusion Pair.toTransfer already makes for the pair clear.
                    VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(2, stack);
                    VkImageMemoryBarrier colorBarrier = barriers.get(0);
                    colorBarrier.sType$Default()
                            .image(this.colorImage)
                            .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                            .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                            .srcAccessMask(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

                    VkImageMemoryBarrier depthBarrier = barriers.get(1);
                    depthBarrier.sType$Default()
                            .image(this.depthImage)
                            .oldLayout(depthFrom).newLayout(DEPTH_TRANSFER_LAYOUT)
                            .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                            .srcAccessMask(0)
                            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);

                    BackendCallCounters.noteBarrier();
                    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                            VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, barriers);
                } else {
                    VkImageMemoryBarrier.Buffer colorBarriers = VkImageMemoryBarrier.calloc(1, stack);
                    VkImageMemoryBarrier colorBarrier = colorBarriers.get(0);
                    colorBarrier.sType$Default()
                            .image(this.colorImage)
                            .oldLayout(VK_IMAGE_LAYOUT_UNDEFINED).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                            .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                            .srcAccessMask(0).dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

                    VkImageMemoryBarrier.Buffer depthBarriers = VkImageMemoryBarrier.calloc(1, stack);
                    VkImageMemoryBarrier depthBarrier = depthBarriers.get(0);
                    depthBarrier.sType$Default()
                            .image(this.depthImage)
                            .oldLayout(depthFrom).newLayout(DEPTH_TRANSFER_LAYOUT)
                            .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                            .srcAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                                    | VK_ACCESS_TRANSFER_WRITE_BIT | VK_ACCESS_SHADER_READ_BIT)
                            .dstAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT);
                    depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);

                    BackendCallCounters.noteBarrier();
                    vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,
                            VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, colorBarriers);
                    // The depth barrier rides in its own call when the depth already holds content: TOP_OF_PIPE
                    // supports no access flags at all, so a barrier that names the previous writes (the shared
                    // case above) under it is exactly VUID-vkCmdPipelineBarrier-pImageMemoryBarriers-02819 -
                    // measured on the first leg whose pairs borrowed a written shared depth (leg 16, item 333).
                    // ALL_COMMANDS as the source stage covers every stage those writes could have come from.
                    BackendCallCounters.noteBarrier();
                    vkCmdPipelineBarrier(command, CONSUMER_STAGES,
                            VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, depthBarriers);
                }
                // The barrier above is the move, so this is where the pair's own record of it belongs.
                this.colorImageLayout = VK_IMAGE_LAYOUT_GENERAL;
                depthLayout(command, DEPTH_TRANSFER_LAYOUT);
            }
        }

        /**
         * The acquire for a pass that attaches this pair to draw, without clearing it first.
         * <p>
         * Same two images, same two moves as {@link #recordAcquire}, except for where the depth arrives: the
         * attachment layout the frame pass declares rather than the clear's transfer layout. A borrowed depth starts
         * from the store's record, so a member of a shadow family arriving second does not discard what the first
         * member's pass wrote - a layout transition preserves content unless its old layout is {@code UNDEFINED}, which
         * for a shared image is only the first pair's acquire.
         * <p>
         * Both barriers use {@code ALL_COMMANDS} on both sides. {@code TOP_OF_PIPE} supports no access flags at all,
         * and a barrier that names the previous attachment or transfer writes under it is
         * {@code VUID-vkCmdPipelineBarrier-pImageMemoryBarriers-02819} - measured in item 333's first shared-depth leg.
         */
        private void recordAttachAcquire(VkCommandBuffer command) {
            checkAlive();
            if (command == null || command.address() == 0L) {
                throw new IllegalArgumentException(this.label + " pair acquire needs a command buffer");
            }
            if (!exists()) {
                throw new IllegalStateException("ensure must run before the " + this.label + " pair is acquired");
            }
            int queueFamily = context.queueFamilyIndex();
            try (MemoryStack stack = stackPush()) {
                VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(2, stack);
                int colorFrom = colorLayout();
                VkImageMemoryBarrier colorBarrier = barriers.get(0);
                colorBarrier.sType$Default()
                        .image(this.colorImage)
                        // The pair's colour home is GENERAL, not the frame's COLOR_RENDER_LAYOUT: pair images
                        // are published and sampled as GL textures, whose contract is the GENERAL home.
                        .oldLayout(colorFrom).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(GllessFrameTarget.facet$layoutSourceAccess(colorFrom))
                        .dstAccessMask(VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                                | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
                colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

                int depthFrom = depthLayout();
                VkImageMemoryBarrier depthBarrier = barriers.get(1);
                depthBarrier.sType$Default()
                        .image(this.depthImage)
                        .oldLayout(depthFrom).newLayout(DEPTH_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(GllessFrameTarget.facet$layoutSourceAccess(depthFrom))
                        .dstAccessMask(VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                                | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT);
                depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);

                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, CONSUMER_STAGES,
                        CONSUMER_STAGES, 0, null, null, barriers);
            }
            this.colorImageLayout = VK_IMAGE_LAYOUT_GENERAL;
            depthLayout(command, DEPTH_RENDER_LAYOUT);
            this.acquired = true;
        }

        /**
         * Makes the clears visible to what reads and writes the attachments afterwards. {@code vkCmdClearColorImage}
         * and {@code vkCmdClearDepthStencilImage} are transfer operations, so without this the pass that follows has
         * an execution dependency but no availability or visibility for the cleared values, and its attachment loads
         * may still see the content the clear replaced. The layouts do not change - the pair is GENERAL before and
         * after.
         */
        private void recordClearToAttachment(VkCommandBuffer command) {
            int colorAccess = VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            int depthAccess = VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            try (MemoryStack stack = stackPush()) {
                if (!this.colorInTransfer && isSelfTransition(depthLayout(), DEPTH_RENDER_LAYOUT)) {
                    // Neither half owes a transition: the colour never left GENERAL and the depth
                    // already rests in the attachment layout (the colour-only clear's shape). One
                    // memory barrier with the union of the two halves' masks (harvest B2); both
                    // halves name TRANSFER_WRITE as their source, so the union is that mask alone.
                    // The bookkeeping lines below are the image form's own and still run.
                    recordSelfTransitionMemoryBarrier(command, stack, VK_PIPELINE_STAGE_TRANSFER_BIT,
                            CONSUMER_STAGES, VK_ACCESS_TRANSFER_WRITE_BIT, colorAccess | depthAccess);
                    this.colorInTransfer = false;
                    depthLayout(command, DEPTH_RENDER_LAYOUT);
                    return;
                }
                int queueFamily = context.queueFamilyIndex();
                VkImageMemoryBarrier.Buffer barriers = VkImageMemoryBarrier.calloc(2, stack);
                VkImageMemoryBarrier colorBarrier = barriers.get(0);
                colorBarrier.sType$Default()
                        .image(this.colorImage)
                        .oldLayout(this.colorInTransfer ? DEPTH_TRANSFER_LAYOUT : VK_IMAGE_LAYOUT_GENERAL)
                        .newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(colorAccess);
                this.colorInTransfer = false;
                colorBarrier.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1);

                VkImageMemoryBarrier depthBarrier = barriers.get(1);
                depthBarrier.sType$Default()
                        .image(this.depthImage)
                        // From wherever the depth is - the transfer layout after a depth clear, the attachment layout
                        // when this clear named colour only - to the attachment layout the pass declares.
                        .oldLayout(depthLayout()).newLayout(DEPTH_RENDER_LAYOUT)
                        .srcQueueFamilyIndex(queueFamily).dstQueueFamilyIndex(queueFamily)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT).dstAccessMask(depthAccess);
                depthBarrier.subresourceRange().set(depthAspectMask(), 0, 1, 0, 1);

                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_TRANSFER_BIT, CONSUMER_STAGES,
                        0, null, null, barriers);
                depthLayout(command, DEPTH_RENDER_LAYOUT);
            }
        }

        /**
         * Like {@link #release()}, but hands the images, views and memory to {@link VulkanRetireQueue} instead of
         * destroying them: eviction and a resize run mid-session, while a command buffer that recorded against this
         * pair is still open or in flight. Destroying in place invalidated that command buffer and let the GPU read
         * freed memory - E2E-E leg e2ee-amd9, a mod's downsample chain evicting pairs mid-frame: "VkImage ... was
         * destroyed" on every later command, a GPUVM permission fault, then VK_ERROR_DEVICE_LOST.
         */
        private void retire() {
            VkDevice device = context.device();
            final long view = this.colorView;
            final long image = this.colorImage;
            final SlabAllocator.SlabAllocation allocation = this.colorAllocation;
            // A borrowed depth is the store's, not this pair's: retiring the pair hands back the reference
            // and leaves the handles (and the layout record) with the store.
            final boolean borrowedDepth = this.sharedDepthKey != 0L;
            final long depthView = borrowedDepth ? VK_NULL_HANDLE : this.depthView;
            final long depthStencilView = borrowedDepth ? VK_NULL_HANDLE : this.depthStencilView;
            final long depthImage = borrowedDepth ? VK_NULL_HANDLE : this.depthImage;
            final SlabAllocator.SlabAllocation depthAllocation = borrowedDepth ? null : this.depthAllocation;
            this.colorView = VK_NULL_HANDLE;
            this.colorImage = VK_NULL_HANDLE;
            this.colorAllocation = null;
            this.depthView = VK_NULL_HANDLE;
            this.depthStencilView = VK_NULL_HANDLE;
            this.depthImage = VK_NULL_HANDLE;
            this.depthAllocation = null;
            if (view != VK_NULL_HANDLE) {
                VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, view, null));
            }
            if (image != VK_NULL_HANDLE) {
                VulkanRetireQueue.retire(device.address(), () -> vkDestroyImage(device, image, null));
            }
            releaseAllocation(allocation);
            if (depthView != VK_NULL_HANDLE) {
                VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, depthView, null));
            }
            if (depthStencilView != VK_NULL_HANDLE && depthStencilView != depthView) {
                VulkanRetireQueue.retire(device.address(), () -> vkDestroyImageView(device, depthStencilView, null));
            }
            if (depthImage != VK_NULL_HANDLE) {
                VulkanRetireQueue.retire(device.address(), () -> vkDestroyImage(device, depthImage, null));
            }
            releaseAllocation(depthAllocation);
            retireExtras();
            // Retiring the images advances the pair generation tracked by diagnostics.
            this.generation = GllessFrameTarget.this.nextChainPairGeneration();
            // The handles are gone from this pair; release() now only forgets the size and layouts.
            release();
        }

        /**
         * Releases the pair and forgets its size, so the next {@link #ensure} builds it afresh. Safe to call with
         * nothing created and safe to call twice. Frees in place, so it is only for images no command buffer can
         * still name: {@link #delete()} after the GPU settled, and a failed {@link #ensure} that never recorded.
         * A pair the session may still be drawing with goes through {@link #retire()}.
         */
        private void release() {
            VkDevice device = context.device();
            releaseExtras();
            this.colorImageLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            // A borrowed depth's layout record belongs to the store and survives the pair; only the pair's
            // own depth forgets where it was.
            if (this.sharedDepthKey == 0L) {
                this.depthLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            }
            if (this.colorView != VK_NULL_HANDLE) {
                vkDestroyImageView(device, this.colorView, null);
                this.colorView = VK_NULL_HANDLE;
            }
            if (this.colorImage != VK_NULL_HANDLE) {
                vkDestroyImage(device, this.colorImage, null);
                this.colorImage = VK_NULL_HANDLE;
            }
            if (this.colorAllocation != null) {
                releaseAllocation(this.colorAllocation);
                this.colorAllocation = null;
            }
            if (this.sharedDepthKey == 0L) {
                long samplingView = this.depthView;
                if (samplingView != VK_NULL_HANDLE) {
                    vkDestroyImageView(device, samplingView, null);
                    this.depthView = VK_NULL_HANDLE;
                }
                if (this.depthStencilView != VK_NULL_HANDLE && this.depthStencilView != samplingView) {
                    vkDestroyImageView(device, this.depthStencilView, null);
                }
                this.depthStencilView = VK_NULL_HANDLE;
                if (this.depthImage != VK_NULL_HANDLE) {
                    vkDestroyImage(device, this.depthImage, null);
                    this.depthImage = VK_NULL_HANDLE;
                }
                if (this.depthAllocation != null) {
                    releaseAllocation(this.depthAllocation);
                    this.depthAllocation = null;
                }
            } else {
                this.depthView = VK_NULL_HANDLE;
                this.depthStencilView = VK_NULL_HANDLE;
                this.depthImage = VK_NULL_HANDLE;
                this.depthAllocation = null;
            }
            this.sharedDepthKey = 0L;
            this.width = 0;
            this.height = 0;
            this.acquired = false;
            this.clearedTransparentBlack = false;
        }

        /** {@return this pair's own counters, labelled with the identity stream that feeds it}. */
        private String summary() {
            return this.label + "(size=" + (exists() ? this.width + "x" + this.height : "none")
                    + " creations=" + this.creations + " clears=" + this.clears
                    + " selfTests=" + this.selfTests + " acquired=" + this.acquired
                    + " colors=" + colorCount() + ")";
        }
    }

    @Override
    public String firstEntryGlError() {
        return null;
    }

    @Override
    public int sharedColorTexture() {
        return 0;
    }

    @Override
    public int sharedDepthTexture() {
        return 0;
    }

    @Override
    public boolean isSharedFramebuffer(int framebufferObject) {
        return false;
    }

    @Override
    public void noteGameFramebufferAdopted() {
        // There is no GL framebuffer to point at the images.
    }

    @Override
    public String takeTimingSummary() {
        // Per pair and labelled: the counters this used to print unlabelled were the default pair's, and with a
        // second pair a bare "offTargetClears=" would be read as if it covered both images.
        return "glless target: no handoff, abandoned=" + this.abandonedFrames
                + " lastAbandon=[" + this.lastAbandonReason + "]"
                + " gameClears=[latched=" + this.latchedGameClears + ",live=" + this.liveGameClears
                + ",noClear=" + this.framesWithoutClear
                + ",framesNoClear=" + this.framesWithNoClear
                + " presentLag=[max=" + this.presentLagMax + ",one=" + this.presentLagOne
                + ",more=" + this.presentLagMore + "]"
                + " offTargetPairs=[" + pairSummary() + "]";
    }

    @Override
    public void delete() {
        if (this.deleted) {
            return;
        }
        this.deleted = true;
        VulkanForeignLayoutLedger.clearOwnedFrameImage(this.colorImage);
        VkDevice device = this.context.device();
        if (this.presentBorrow != null) {
            // The target dies holding an unpresented borrow. The image itself is the lender's and stays
            // acquired until the swapchain generation is retired; abandoning tells the lender, whose
            // borrowAbandoned flag makes the present path rebuild the generation before borrowing again.
            this.context.presentEngine().abandon(this.presentBorrow);
            this.presentBorrow = null;
            this.presentAcquireWaitPending = false;
        }
        synchronized (this.presentAcquireLock) {
            if (this.preAcquiredBorrow != null) {
                if (this.context.presentEngine() != null) { this.context.presentEngine().abandon(this.preAcquiredBorrow); }
                this.preAcquiredBorrow = null;
                this.preAcquiredSemaphore = VK_NULL_HANDLE;
                this.preAcquiredSlot = -1;
            }
            for (long semaphore : this.presentAcquireSemaphores) {
                org.lwjgl.vulkan.VK10.vkDestroySemaphore(device, semaphore, null);
            }
            this.presentAcquireSemaphores = new long[0];
            this.presentAcquireOwnerImage = new long[0];
        }
        this.poolTargetImageCount = 0;
        this.defaultPair.release();
        for (Pair pair : this.chainPairs.values()) {
            pair.release();
        }
        this.chainPairs.clear();
        this.chainPairOwners.clear();
        // The shared depth images are the store's own: pairs only borrowed them, so they are destroyed here,
        // after the pairs have handed their references back. delete() runs with the GPU settled, in place.
        for (SharedDepth entry : this.sharedDepths.values()) {
            if (entry.view != VK_NULL_HANDLE) {
                vkDestroyImageView(device, entry.view, null);
            }
            if (entry.attachmentView != VK_NULL_HANDLE && entry.attachmentView != entry.view) {
                vkDestroyImageView(device, entry.attachmentView, null);
            }
            if (entry.image != VK_NULL_HANDLE) {
                vkDestroyImage(device, entry.image, null);
            }
            releaseAllocation(entry.allocation);
        }
        this.sharedDepths.clear();
        if (this.colorView != VK_NULL_HANDLE) {
            // Same rule as the swapchain's views: a saved recording may still draw into this one.
            this.context.noteImageViewRetired(this.colorView);
            vkDestroyImageView(device, this.colorView, null);
            this.colorView = VK_NULL_HANDLE;
        }
        if (this.colorImage != VK_NULL_HANDLE) {
            vkDestroyImage(device, this.colorImage, null);
            this.colorImage = VK_NULL_HANDLE;
        }
        if (this.colorAllocation != null) {
            releaseAllocation(this.colorAllocation);
            this.colorAllocation = null;
        }
        long samplingDepthView = this.depthView;
        if (samplingDepthView != VK_NULL_HANDLE) {
            vkDestroyImageView(device, samplingDepthView, null);
            this.depthView = VK_NULL_HANDLE;
        }
        if (this.depthStencilView != VK_NULL_HANDLE && this.depthStencilView != samplingDepthView) {
            vkDestroyImageView(device, this.depthStencilView, null);
        }
        this.depthStencilView = VK_NULL_HANDLE;
        if (this.depthImage != VK_NULL_HANDLE) {
            vkDestroyImage(device, this.depthImage, null);
            this.depthImage = VK_NULL_HANDLE;
        }
        if (this.depthAllocation != null) {
            releaseAllocation(this.depthAllocation);
            this.depthAllocation = null;
        }
    }
}
