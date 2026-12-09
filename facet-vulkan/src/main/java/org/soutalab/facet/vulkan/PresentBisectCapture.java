package org.soutalab.facet.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;

import java.nio.LongBuffer;
import java.util.HashSet;

/**
 * q-facet-v040-0929: the present bisect. The two ends are already decided (q-0928, leg outcap-1209):
 * the Lane 1 fragment shader's final output holds real terrain colours while the presented frame is
 * byte-identical pure black, so the seat is downstream of the FS output. This instrument cuts the
 * interval in the middle: it samples the frame target's colour image at two points of the SAME frame -
 * point A immediately after Lane 1's endRendering, point B in the present funnel immediately before
 * the present call - and files one line per pair carrying both samples and both image handles.
 *
 * <p>Point A cannot use the synchronous readback ({@code facet$readImageRectangle}): at endRendering
 * the frame's command buffer is still open, so a separate submission would read the image before
 * Lane 1's draws execute. Instead point A records three {@code vkCmdCopyImageToBuffer} regions (the
 * fixed centre-column bands: lower / centre / top) into a host-visible staging buffer inside the
 * frame's own command buffer, bracketed by the minimal layout barriers, and point B maps the
 * staging buffer and reads point B's bands through the ordinary synchronous readback. This branch
 * is the q-facet-v040-0937 fence variant of point B's wait: the original waited the queue idle
 * once, which serialized the whole present funnel and - per leg attachleg-1209 - made the black
 * presentation vanish; the variant waits only on the newest deferred submission's fence (the
 * batch that carried the frame's own entries), so the leg can tell a fence-grade ordering mask
 * from a full-drain mask. One pair therefore costs one fence wait and four small copies, on at
 * most {@link #MAX_PAIRS} frames, and only while the probe is armed; the steady-state cost when
 * disarmed is one boolean read per Lane 1 pass.
 *
 * <p>Verdict reading (NEON-PRESENT-BLACK-2026-12-09): A already black with matching handles puts the
 * seat inside Lane 1's begin/endRendering; A bright and B black puts it in the post-Lane-1 passes
 * (applyGameClears, Lane 2, DirectGlFrameBridge, Lane 4 prepass); differing handles between A and B
 * is a target-routing fault. Armed with {@code -Dfacet.debug.probes=facet.vulkan.presentBisect}.
 */
final class PresentBisectCapture {

    static final boolean ENABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.presentBisect");

    private static final int BAND_WIDTH = 256;
    private static final int BAND_HEIGHT = 128;
    private static final int BANDS = 3;
    private static final int MAX_PAIRS = 4;
    private static final long STAGING_BYTES = (long) BAND_WIDTH * BAND_HEIGHT * 4L * BANDS;

    // Staging allocation, created on the first armed frame and kept for the process lifetime: this is
    // a one-question diagnostic, and never freeing it is what keeps the capture path free of the
    // release/quarantine bookkeeping the general readback path needs.
    private static long stagingBuffer = VK10.VK_NULL_HANDLE;
    private static long stagingMemory = VK10.VK_NULL_HANDLE;

    // The pending point-A sample. pendingFrame < 0 means no sample is waiting; point A refuses to
    // overwrite an unconsumed sample, because the present of frame N can lag the Lane 1 pass of
    // frame N+1 and a silent overwrite would pair two different frames under one line.
    private static long pendingFrame = -1L;
    private static long pendingImage;
    private static long pendingView;
    private static boolean pendingBorrowed;
    private static int pendingLayout;
    private static boolean pendingSwapRedBlue;
    private static int bandX;
    private static int bandWidth;
    private static int bandHeight;
    private static final int[] bandYs = new int[BANDS];
    private static int pairsFiled;

    private PresentBisectCapture() {
    }

    /** Point A: record the band copies into {@code commands}, right after Lane 1's endRendering. */
    static void facet$captureAfterLane1(VulkanContext context, VkCommandBuffer commands,
                                        FrameImageTarget target, int width, int height, long frameId) {
        if (!ENABLED || pendingFrame >= 0L || pairsFiled >= MAX_PAIRS
                || width < 64 || height < 64 || target == null) {
            return;
        }
        long image = target.colorImage();
        if (image == VK10.VK_NULL_HANDLE || !ensureStaging(context)) {
            return;
        }
        int bw = Math.min(BAND_WIDTH, width);
        int bh = Math.min(BAND_HEIGHT, height);
        int x = Math.max(0, width / 2 - bw / 2);
        // Image row 0 is the picture's bottom (the present flips once), so the bands are named by
        // picture position: lower is the terrain foreground, top is the horizon band.
        int[] ys = {0, Math.max(0, height / 2 - bh / 2), Math.max(0, height - bh)};
        int layout = target.colorImageLayout();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageMemoryBarrier.Buffer toTransfer = VkImageMemoryBarrier.calloc(1, stack);
            toTransfer.get(0).sType$Default()
                    .oldLayout(layout)
                    .newLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT);
            toTransfer.get(0).subresourceRange().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            VK10.vkCmdPipelineBarrier(commands,
                    VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, null, toTransfer);
            VkBufferImageCopy.Buffer copies = VkBufferImageCopy.calloc(BANDS, stack);
            long bandBytes = (long) bw * bh * 4L;
            for (int band = 0; band < BANDS; band++) {
                copies.get(band).bufferOffset(band * bandBytes)
                        .bufferRowLength(0).bufferImageHeight(0);
                copies.get(band).imageSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                copies.get(band).imageOffset().set(x, ys[band], 0);
                copies.get(band).imageExtent().set(bw, bh, 1);
            }
            VK10.vkCmdCopyImageToBuffer(commands, image,
                    VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, stagingBuffer, copies);
            VkImageMemoryBarrier.Buffer restore = VkImageMemoryBarrier.calloc(1, stack);
            restore.get(0).sType$Default()
                    .oldLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                    .newLayout(layout)
                    .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                    .image(image)
                    .srcAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                            | VK10.VK_ACCESS_MEMORY_READ_BIT);
            restore.get(0).subresourceRange().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            BackendCallCounters.noteBarrier();
            VK10.vkCmdPipelineBarrier(commands, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                    VK10.VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT
                            | VK10.VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                    0, null, null, restore);
        }
        // The format class lives on the GL-less implementation; any other target keeps the classic
        // RGBA assumption the general readback path uses for images it does not own.
        pendingSwapRedBlue = !(target instanceof GllessFrameTarget glless)
                || glless.facet$imageFormatClass(image)
                        != RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM;
        pendingFrame = frameId;
        pendingImage = image;
        pendingView = target.colorView();
        pendingBorrowed = target instanceof GllessFrameTarget glless && glless.hasLivePresentBorrow();
        pendingLayout = layout;
        bandX = x;
        bandWidth = bw;
        bandHeight = bh;
        System.arraycopy(ys, 0, bandYs, 0, BANDS);
    }

    /**
     * Point B: file the pair for the pending point-A sample, immediately before the present call.
     * {@code presentFrameId} is the frame being drawn now and {@code queuedFrameId} the frame this
     * present actually serves; both are printed so a lagged pairing is visible rather than implied.
     */
    static void facet$captureBeforePresent(VulkanContext context, VulkanBackendAdapter seatOwner,
                                           FrameImageTarget target, long presentFrameId,
                                           long queuedFrameId) {
        if (!ENABLED || pendingFrame < 0L || pairsFiled >= MAX_PAIRS || target == null) {
            return;
        }
        long aFrame = pendingFrame;
        pendingFrame = -1L;
        pairsFiled++;
        // q-facet-v040-0937 fence variant: the original point B paid a queue-wide idle here, which
        // drains every submission the queue holds - prior frames, uploads, anything - before the
        // present. The variant flushes the held batch and waits only on the newest deferred
        // submission's fence, the batch that carried frame aFrame's own entries (the point-A copies
        // rode that frame's command buffer), so the staging buffer's contents are a fact for exactly
        // the frame the pair names and nothing else is serialized. Whether the presented frame
        // stays clean under this weaker wait is the A/B this variant exists to run; the pair line
        // carries bWait so the arm is named in the evidence rather than implied by the branch.
        boolean bWaited = context.facet$waitNewestDeferredSubmit(
                "present bisect point B (fence variant)");
        StringBuilder line = new StringBuilder(512);
        line.append("FACET_PRESENT_BISECT pair=").append(pairsFiled)
                .append(" aFrame=").append(aFrame)
                .append(" presentFrame=").append(presentFrameId)
                .append(" queuedFrame=").append(queuedFrameId)
                .append(" aImage=0x").append(Long.toHexString(pendingImage))
                .append(" aView=0x").append(Long.toHexString(pendingView))
                .append(" aBorrowed=").append(pendingBorrowed)
                .append(" aLayout=").append(pendingLayout)
                .append(" bWait=fenceNewest:").append(bWaited);
        long bImage = target.colorImage();
        line.append(" bImage=0x").append(Long.toHexString(bImage))
                .append(" bView=0x").append(Long.toHexString(target.colorView()))
                .append(" bBorrowed=").append(target instanceof GllessFrameTarget glless && glless.hasLivePresentBorrow())
                .append(" bLayout=").append(target.colorImageLayout())
                .append(" sameImage=").append(bImage == pendingImage);
        int[] aPixels = readStaging(context);
        int bandPixels = bandWidth * bandHeight;
        String[] bandNames = {"lower", "centre", "top"};
        for (int band = 0; band < BANDS; band++) {
            int[] aBand = null;
            if (aPixels != null && aPixels.length >= (band + 1) * bandPixels) {
                aBand = new int[bandPixels];
                System.arraycopy(aPixels, band * bandPixels, aBand, 0, bandPixels);
                if (pendingSwapRedBlue) {
                    swapRedBlue(aBand);
                }
            }
            int[] bBand = bImage == VK10.VK_NULL_HANDLE ? null
                    : seatOwner.facet$readImageRectangle(bImage, bandX, bandYs[band],
                            bandWidth, bandHeight, target.colorImageLayout());
            line.append(' ').append(bandNames[band])
                    .append("A=").append(bandStats(aBand))
                    .append(' ').append(bandNames[band])
                    .append("B=").append(bandStats(bBand));
        }
        System.out.println("[Facet] " + line);
    }

    private static boolean ensureStaging(VulkanContext context) {
        if (stagingBuffer != VK10.VK_NULL_HANDLE) {
            return true;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType$Default().size(STAGING_BYTES)
                    .usage(VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            if (VK10.vkCreateBuffer(context.device(), bufferInfo, null, handle) != VK10.VK_SUCCESS) {
                return false;
            }
            stagingBuffer = handle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            VK10.vkGetBufferMemoryRequirements(context.device(), stagingBuffer, requirements);
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default().allocationSize(requirements.size())
                    .memoryTypeIndex(context.memoryTypeIndex(requirements.memoryTypeBits(),
                            VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT
                                    | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "the present-bisect staging buffer"));
            if (VulkanContext.allocateMemory(context.device(), allocate, handle,
                    "presentBisectStaging") != VK10.VK_SUCCESS) {
                return false;
            }
            stagingMemory = handle.get(0);
            if (VK10.vkBindBufferMemory(context.device(), stagingBuffer, stagingMemory, 0)
                    != VK10.VK_SUCCESS) {
                context.releaseReadbackAllocation(stagingBuffer, stagingMemory);
                stagingBuffer = VK10.VK_NULL_HANDLE;
                stagingMemory = VK10.VK_NULL_HANDLE;
                return false;
            }
            return true;
        }
    }

    private static int[] readStaging(VulkanContext context) {
        int count = bandWidth * bandHeight * BANDS;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer mapped = stack.mallocPointer(1);
            if (VK10.vkMapMemory(context.device(), stagingMemory, 0,
                    (long) count * 4L, 0, mapped) != VK10.VK_SUCCESS) {
                return null;
            }
            int[] pixels = new int[count];
            org.lwjgl.system.MemoryUtil.memIntBuffer(mapped.get(0), count).get(pixels);
            VK10.vkUnmapMemory(context.device(), stagingMemory);
            return pixels;
        }
    }

    private static void swapRedBlue(int[] pixels) {
        for (int i = 0; i < pixels.length; i++) {
            int rgba = pixels[i];
            int r = rgba & 0xFF;
            int g = (rgba >>> 8) & 0xFF;
            int b = (rgba >>> 16) & 0xFF;
            int a = (rgba >>> 24) & 0xFF;
            pixels[i] = (a << 24) | (r << 16) | (g << 8) | b;
        }
    }

    /** {@code nonzero/meanR,meanG,meanB/distinct} over one band, or {@code unreadable}. */
    private static String bandStats(int[] pixels) {
        if (pixels == null || pixels.length == 0) {
            return "unreadable";
        }
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        int nonzero = 0;
        HashSet<Integer> distinct = new HashSet<>();
        for (int value : pixels) {
            int r = (value >> 16) & 0xFF;
            int g = (value >> 8) & 0xFF;
            int b = value & 0xFF;
            red += r;
            green += g;
            blue += b;
            if (Math.max(r, Math.max(g, b)) > 8) {
                nonzero++;
            }
            distinct.add(value & 0xFFFFFF);
        }
        long n = pixels.length;
        return nonzero + "/" + (red / n) + "," + (green / n) + "," + (blue / n) + "/" + distinct.size();
    }
}
