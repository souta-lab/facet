package org.soutalab.facet.vulkan;

import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * The image a frame's content lands in. The one implementation is {@link GllessFrameTarget}, which owns the
 * images outright when no GL context exists.
 * <p>
 * There is no semaphore contract on this interface (Stage 2 submit unification): the wait/done binary
 * semaphore pair the frame's submissions used to carry synchronized the renderer with itself on one queue,
 * where submission order already gives the same ordering, so the pair and its signal-only / wait-only queue
 * packets were removed rather than carried. A frame's ordering is the queue's own, and its completion is the
 * frame timeline's.
 */
public interface FrameImageTarget {
    /**
     * {@return the swapchain image this frame is borrowing as its colour target}, or {@code null} when the
     * frame renders into an owned image.
     * <p>
     * The direct present path (design section 2.5, lanechat #8830 (3)(4)): the frame target borrows one
     * swapchain image per frame from the context's {@code PresentEngine} and every pass attaches it through
     * {@link #colorImage()} / {@link #colorView()} exactly as it attached the owned image, so the finished
     * frame is already in the swapchain when the frame ends and the present is a layout transition and a
     * {@code vkQueuePresentKHR}, never a blit. The handle is the lender's: it is invalidated by the present
     * that ends the borrow, and a caller must not destroy the image or its view. The default is the owned
     * shape - no borrow - for a target with no lender.
     */
    default org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage borrowedPresentImage() {
        return null;
    }

    /**
     * {@return the borrowed image as one validity-checked snapshot}, or {@code null} when no
     * borrow is live: the present bodies derive the presented image, its layout and the
     * direct-vs-composed decision from this single read (#2087), never from repeated
     * {@link #borrowedPresentImage()} reads, whose raw handle a swapchain recreation may
     * already have retired. The default target holds no lender, so its raw read is the
     * snapshot; {@link GllessFrameTarget} overrides this with its validity-checked read.
     */
    default org.soutalab.facet.vulkan.hal.PresentEngine.BorrowedImage liveBorrowedPresentImage() {
        return borrowedPresentImage();
    }

    /**
     * Ends the frame's borrow of a swapchain image: the target forgets the handle and destroys nothing
     * (the image and its view are the lender's). Called by the present path once the present that ends the
     * borrow has been attempted, and when a borrow is dropped unpresented.
     */
    default void releasePresentBorrow() {
    }

    /**
     * Records the image a successful present just put on screen: the frame the player is looking
     * at until the next present succeeds. A readback that arrives between frames (the game's own
     * F2 screenshot is processed in the tick, outside the frame) must serve this image - the
     * {@link #colorImage()} accessor has already moved on by then: on the direct-present path it
     * answers the owned image once the borrow is released, while the frame the player saw lives
     * in the borrowed swapchain image the present released. Serving the accessor there returned
     * the owned image's empty content as a successful read (the black F2 screenshots of
     * play-report item 1). The default target presents nothing, so it records nothing.
     */
    default void facet$notePresentedFrame(long image, int layout, boolean borrowed) {
    }

    /** {@return the image the last successful present put on screen}, or 0 when none has. */
    default long facet$lastPresentedColorImage() {
        return 0L;
    }

    /** {@return the layout the last presented image rests in} (present-src for a borrowed image). */
    default int facet$lastPresentedColorLayout() {
        return org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
    }

    /** {@return whether the last presented image was a borrowed swapchain image}. */
    default boolean facet$lastPresentedWasBorrowed() {
        return false;
    }

    /**
     * {@return whether the active colour image was created with {@code VK_IMAGE_USAGE_SAMPLED_BIT}}.
     * An owned frame target always carries sampled usage; a borrowed swapchain image carries it only
     * when the surface offered it at swapchain creation time.
     */
    default boolean colorImageSampled() {
        return true;
    }

    /**
     * {@return the acquire semaphore the next submission touching the frame's colour image must wait on},
     * or {@code VK_NULL_HANDLE} when no wait is owed. Consume-on-read: a borrow's acquire is waited on
     * exactly once, by the first submission recorded after the borrow, so only that reader is handed the
     * semaphore; every later reader gets {@code VK_NULL_HANDLE}.
     */
    default long presentAcquireSemaphore() {
        return org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
    }

    /**
     * Hands back an acquire wait {@link #presentAcquireSemaphore()} gave out whose submission never
     * reached the queue (a failure between the hand-out and the submit): the wait is owed again, so
     * the next reader - a later submission, the present's own transition submission, or the borrow
     * release's drain - takes it exactly as if the failed hand-out had not happened. Without the
     * hand-back the signaled semaphore is waited by nobody and drained by nobody: later submissions
     * write the borrowed image unordered, and the release cannot give the pool slot back (BH1-2).
     * The default target owes no acquire wait, so there is nothing to hand back.
     */
    default void facet$restorePresentAcquireWait() {
    }

    /**
     * {@return whether this frame recorded a pass that attaches the borrowed swapchain image} (#1494
     * residual). This is the direct present gate's touched fact: it is recorded at the frame target's
     * acquire seat for attached windows only, and is independent of whether the borrow's acquire
     * semaphore was consumed - that semaphore is handed to the first submission whatever image it
     * touches, so its consumption proves nothing about the borrowed image. The default target
     * borrows nothing, so it writes nothing borrowed.
     */
    default boolean facet$borrowedColorWritten() {
        return false;
    }
    void beginFrame();

    /** {@link #beginFrame()} variant for the composite moment, when the game framebuffer is not the bound one. */
    void beginFrameForPresent();

    /** Closes the frame. */
    void endFrame();

    /** Drops an open frame without a present; the reason is recorded for the debug report. */
    void abandonFrame();

    /** Drops an open frame without a present; the reason is recorded for the debug report. */
    void abandonFrame(String reason);

    /** The framebuffer object the game's main framebuffer may adopt, or 0 - always 0 under the owned target. */
    int adoptableFramebuffer(int width, int height);

    /** Preflight of the current bound framebuffer against the bridge contract; null means no violation. */
    String currentFramebufferViolation();

    /** The colour image this frame's passes render into, as the {@code long} Vulkan calls take. */
    long colorImage();

    /** The colour image view for framebuffer construction. */
    long colorView();

    /** The depth image. */
    long depthImage();

    /**
     * The depth image's sampling view: the depth aspect alone, always. A descriptor sampling a
     * stencil-bearing depth image through a view that also names the stencil aspect is invalid
     * (VUID-VkDescriptorImageInfo-imageView-01976), so this is the only view a shader may be handed.
     */
    long depthView();

    /**
     * {@return the depth image's attachment view}: the depth and stencil aspects together when the
     * depth format carries stencil, the depth aspect alone when it does not. Dynamic rendering names
     * this one view for both its depth and stencil attachments (a stencil attachment over a
     * depth-only view is VUID-VkRenderingInfo-pStencilAttachment-06090), and a legacy framebuffer
     * attaches it for the same reason. Defaults to {@link #depthView()} for a target whose depth has
     * only the one view.
     */
    default long depthStencilView() {
        return depthView();
    }

    /** {@return the layout the depth image rests in between passes}, for a readback that must name it. */
    default int depthLayout() {
        return org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
    }

    /** The layout the colour image is currently in, as far as this class's bookkeeping knows. */
    int colorImageLayout();

    /** Records the layout a caller left the colour image in. */
    void noteColorImageLayout(int layout);

    /** Records the commands that make the images usable for this frame's rendering. */
    void recordAcquireBarriers(VkCommandBuffer commandBuffer);

    /** Records the commands that hand the images over after this frame's rendering. */
    void recordReleaseBarriers(VkCommandBuffer commandBuffer);

    /** Whether the target still matches the given size. */
    boolean matches(int width, int height);

    /** The first error seen entering a frame, or null. */
    String firstEntryGlError();

    /** The shared colour GL texture name, or 0 under the owned target. */
    int sharedColorTexture();

    /** The shared depth GL texture name, or 0 under the owned target. */
    int sharedDepthTexture();

    /** Whether the framebuffer object is the shared one; always false under the owned target. */
    boolean isSharedFramebuffer(int framebufferObject);

    /** Records that the game's framebuffer has been pointed at the shared images. */
    void noteGameFramebufferAdopted();

    /** The per-phase timing summary, for the debug report. */
    String takeTimingSummary();

    /** Releases every owned resource. */
    void delete();
}
