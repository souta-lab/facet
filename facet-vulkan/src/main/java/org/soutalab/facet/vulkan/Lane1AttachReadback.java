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
import java.util.HashMap;
import java.util.Map;

/**
 * q-facet-v040-0931: the Lane 1 attachment readback (design: leg-evidence/attachread-1209/
 * AUDIT-DESIGN-2026-12-09). The two ends are already decided (q-0928, leg outcap-1209): the
 * Lane 1 fragment shader's final output holds real terrain colours while the presented frame is
 * pure black. Lane 1 owns no colour attachment of its own - it draws straight into the shell's
 * borrowed present image - so this instrument reads that very image at the moment the terrain
 * layers finish: point A records one full-extent {@code vkCmdCopyImageToBuffer} into a
 * host-visible staging buffer inside the frame's own command buffer (a synchronous readback
 * cannot run there, the buffer is still open), and point B, in the present funnel immediately
 * before the present call, waits the queue idle once, maps the staging buffer and files the
 * whole-frame statistics under the point-A frame number, alongside the present and queued frame
 * numbers, so the leg can pair the line with the presented dump written for the same frame
 * ({@code facet$presentedDumpWrittenFrameFor}).
 *
 * <p>Verdict reading: attach readback bright while the paired presented dump is black puts the
 * seat in the present/blit stage; attach readback already black puts it in the attachment write
 * itself (mask/blend/pipeline state - cross-check the FACET_LANE1_BLEND_SPEC lines the pipeline
 * builder files once per key while this probe is armed). Armed with
 * {@code -Dfacet.debug.probes=facet.vulkan.lane1AttachReadback}; disarmed, the steady-state cost
 * is one boolean read per Lane 1 pass plus one per present.
 */
public final class Lane1AttachReadback {

    public static final boolean ENABLED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.lane1AttachReadback");

    private static final int MAX_READS = 4;

    // Staging allocation, created on the first armed frame and kept for the process lifetime
    // (same one-question-diagnostic reasoning as PresentBisectCapture).
    private static long stagingBuffer = VK10.VK_NULL_HANDLE;
    private static long stagingMemory = VK10.VK_NULL_HANDLE;
    private static long stagingBytes;

    private static long pendingFrame = -1L;
    private static long pendingImage;
    private static boolean pendingSwapRedBlue;
    private static int pendingWidth;
    private static int pendingHeight;
    private static int readsFiled;

    private Lane1AttachReadback() {
    }

    /** Point A: record the full-image copy into {@code commands}, right after Lane 1's endRendering. */
    static void facet$captureAfterLane1(VulkanContext context, VkCommandBuffer commands,
                                        FrameImageTarget target, int width, int height, long frameId) {
        if (!ENABLED || pendingFrame >= 0L || readsFiled >= MAX_READS
                || width < 64 || height < 64 || target == null) {
            return;
        }
        long image = target.colorImage();
        if (image == VK10.VK_NULL_HANDLE || !ensureStaging(context, (long) width * height * 4L)) {
            return;
        }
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
            VkBufferImageCopy.Buffer copies = VkBufferImageCopy.calloc(1, stack);
            copies.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0);
            copies.get(0).imageSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            copies.get(0).imageOffset().set(0, 0, 0);
            copies.get(0).imageExtent().set(width, height, 1);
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
        pendingSwapRedBlue = !(target instanceof GllessFrameTarget glless)
                || glless.facet$imageFormatClass(image)
                        != RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM;
        pendingFrame = frameId;
        pendingImage = image;
        pendingWidth = width;
        pendingHeight = height;
    }

    /** Point B: file the readback for the pending point-A sample, immediately before the present call. */
    static void facet$captureBeforePresent(VulkanContext context, long presentFrameId,
                                           long queuedFrameId) {
        if (!ENABLED || pendingFrame < 0L || readsFiled >= MAX_READS) {
            return;
        }
        long aFrame = pendingFrame;
        pendingFrame = -1L;
        readsFiled++;
        VK10.vkQueueWaitIdle(context.queue());
        int[] pixels = readStaging(context, pendingWidth * pendingHeight);
        if (pixels != null && pendingSwapRedBlue) {
            swapRedBlue(pixels);
        }
        Stats stats = Stats.of(pixels);
        System.out.println("[Facet] FACET_LANE1_ATTACH_READBACK frame=" + aFrame
                + " presentFrame=" + presentFrameId
                + " queuedFrame=" + queuedFrameId
                + " image=0x" + Long.toHexString(pendingImage)
                + " size=" + pendingWidth + "x" + pendingHeight
                + " samples=" + stats.samples
                + " blackFraction=" + stats.blackFraction
                + " nearBlackFraction=" + stats.nearBlackFraction
                + " mode=#" + String.format("%08X", stats.modeArgb)
                + " modeCount=" + stats.modeCount);
    }

    private static boolean ensureStaging(VulkanContext context, long bytes) {
        if (stagingBuffer != VK10.VK_NULL_HANDLE) {
            return bytes <= stagingBytes;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType$Default().size(bytes)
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
                            "the lane1-attach-readback staging buffer"));
            if (VulkanContext.allocateMemory(context.device(), allocate, handle,
                    "lane1AttachReadbackStaging") != VK10.VK_SUCCESS) {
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
            stagingBytes = bytes;
            return true;
        }
    }

    private static int[] readStaging(VulkanContext context, int count) {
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

    /**
     * Whole-frame statistics over AARRGGBB pixels, using the outcap leg's thresholds: black is a
     * max channel of at most 8, near-black at most 24. Pure, so the leg's numbers can be checked
     * against unit fixtures without a device.
     */
    static final class Stats {
        final int samples;
        final double blackFraction;
        final double nearBlackFraction;
        final int modeArgb;
        final int modeCount;

        private Stats(int samples, double blackFraction, double nearBlackFraction,
                      int modeArgb, int modeCount) {
            this.samples = samples;
            this.blackFraction = blackFraction;
            this.nearBlackFraction = nearBlackFraction;
            this.modeArgb = modeArgb;
            this.modeCount = modeCount;
        }

        static Stats of(int[] pixels) {
            if (pixels == null || pixels.length == 0) {
                return new Stats(0, 0.0, 0.0, 0, 0);
            }
            long black = 0L;
            long nearBlack = 0L;
            Map<Integer, Integer> counts = new HashMap<>();
            int mode = 0;
            int modeCount = 0;
            for (int value : pixels) {
                int r = (value >> 16) & 0xFF;
                int g = (value >> 8) & 0xFF;
                int b = value & 0xFF;
                int max = Math.max(r, Math.max(g, b));
                if (max <= 8) {
                    black++;
                }
                if (max <= 24) {
                    nearBlack++;
                }
                int count = counts.merge(value, 1, Integer::sum);
                if (count > modeCount) {
                    modeCount = count;
                    mode = value;
                }
            }
            double n = pixels.length;
            return new Stats(pixels.length, black / n, nearBlack / n, mode, modeCount);
        }
    }
}
