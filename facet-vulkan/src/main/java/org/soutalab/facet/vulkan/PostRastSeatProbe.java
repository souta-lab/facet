package org.soutalab.facet.vulkan;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.soutalab.facet.core.FacetDebugFlags;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Bounded one-shot frame-boundary color + depth readback probe for R-360 seat identification.
 * <p>
 * Gated off by default ({@code -Dfacet.debug.probes=r360Seat=true,r360SeatFrame=45}).
 * When armed on a single world frame, records lightweight in-command-buffer copies of the
 * R-360 signature region (covering both top-down {@code y[266..409]} and bottom-up
 * {@code y[310..453]} at 1280x720) from both the color and depth attachments at every
 * render-pass boundary (Lane 2 immediate windows, Lane 1 terrain passes, and pre-present),
 * without breaking the unified command buffer. At pre-present, waits idle once, decodes
 * every snapshot, logs the exact transition timeline (geometry vs pixel/persistence/blit
 * binary split + depth census), and saves PNG crops at transitions plus the pre-present
 * full frame.
 */
final class PostRastSeatProbe {

    static final boolean ENABLED = FacetDebugFlags.probeBool("r360Seat");
    static final long TARGET_FRAME = FacetDebugFlags.probeLong("r360SeatFrame", 45L);

    /** Signature rect at 1280x720 covering both top-down y[266..409] and bottom-up y[310..453]. */
    static final int RECT_X = 355;
    static final int RECT_Y = 266;
    static final int RECT_W = 197;
    static final int RECT_H = 189; // 266..454 inclusive

    /** Sub-band offsets inside RECT_H for top-down (y 266..409) and bottom-up (y 310..453). */
    static final int TOP_BAND_START = 0;
    static final int TOP_BAND_HEIGHT = 144;
    static final int BOT_BAND_START = 44;   // 310 - 266
    static final int BOT_BAND_HEIGHT = 144;

    /** Calibrated centroids on fp2-presented-world-run3.png (1280x720 top-down). */
    static final int GRASS_X = 411;
    static final int GRASS_Y_TOP = 372;
    static final int GRASS_Y_BOT = 719 - GRASS_Y_TOP; // 347
    static final int SAND_X = 484;
    static final int SAND_Y_TOP = 313;
    static final int SAND_Y_BOT = 719 - SAND_Y_TOP;   // 406

    private static final int MAX_SLOTS = 64;
    private static final int COLOR_BYTES = align16(RECT_W * RECT_H * 4);
    private static final int DEPTH_BYTES = align16(RECT_W * RECT_H * 4);
    private static final int SLOT_STRIDE = COLOR_BYTES + DEPTH_BYTES;

    private static int align16(int n) {
        return (n + 15) & ~15;
    }

    static final class SlotMeta {
        final int index;
        final String label;
        final String detail;
        final long colorImage;
        final int colorLayout;
        final boolean colorCopied;
        final boolean swapRedBlue;
        final long depthImage;
        final int depthLayout;
        final int depthFormat;
        final boolean depthCopied;
        final int copyX;
        final int copyY;
        final int copyW;
        final int copyH;

        SlotMeta(int index, String label, String detail,
                 long colorImage, int colorLayout, boolean colorCopied, boolean swapRedBlue,
                 long depthImage, int depthLayout, int depthFormat, boolean depthCopied,
                 int copyX, int copyY, int copyW, int copyH) {
            this.index = index;
            this.label = label;
            this.detail = detail;
            this.colorImage = colorImage;
            this.colorLayout = colorLayout;
            this.colorCopied = colorCopied;
            this.swapRedBlue = swapRedBlue;
            this.depthImage = depthImage;
            this.depthLayout = depthLayout;
            this.depthFormat = depthFormat;
            this.depthCopied = depthCopied;
            this.copyX = copyX;
            this.copyY = copyY;
            this.copyW = copyW;
            this.copyH = copyH;
        }
    }

    static final class BandStats {
        final int grassPx;
        final int sandPx;
        final int sigPx;
        final int grassSampleRgb;
        final int sandSampleRgb;
        final float depthGrass;
        final float depthSand;
        final float minDepth;
        final float maxDepth;
        final int depthLt098;

        BandStats(int grassPx, int sandPx, int grassSampleRgb, int sandSampleRgb,
                  float depthGrass, float depthSand, float minDepth, float maxDepth, int depthLt098) {
            this.grassPx = grassPx;
            this.sandPx = sandPx;
            this.sigPx = grassPx + sandPx;
            this.grassSampleRgb = grassSampleRgb;
            this.sandSampleRgb = sandSampleRgb;
            this.depthGrass = depthGrass;
            this.depthSand = depthSand;
            this.minDepth = minDepth;
            this.maxDepth = maxDepth;
            this.depthLt098 = depthLt098;
        }
    }

    private long armedFrameId = -1L;
    private boolean completed;
    private boolean allocFailed;
    private long stagingBuffer = VK10.VK_NULL_HANDLE;
    private long stagingMemory = VK10.VK_NULL_HANDLE;
    private final List<SlotMeta> slots = new ArrayList<>();
    private int l2WindowCounter;

    boolean isArmedFor(long frameId) {
        if (!ENABLED || this.completed || this.allocFailed) {
            return false;
        }
        if (this.armedFrameId >= 0L) {
            return frameId == this.armedFrameId;
        }
        return frameId >= TARGET_FRAME;
    }

    int nextL2WindowIndex() {
        return this.l2WindowCounter++;
    }

    private boolean ensureArmed(VulkanContext context, long frameId) {
        if (!ENABLED || this.completed || this.allocFailed) {
            return false;
        }
        if (this.armedFrameId < 0L) {
            if (frameId < TARGET_FRAME) {
                return false;
            }
            if (!allocateStaging(context)) {
                this.allocFailed = true;
                System.out.println("[Facet] FACET_R360_SEAT_ERROR reason=staging_alloc_failed frame=" + frameId);
                return false;
            }
            this.armedFrameId = frameId;
            this.l2WindowCounter = 0;
            System.out.println("[Facet] FACET_R360_SEAT_ARM frame=" + frameId
                    + " rect=" + RECT_X + "," + RECT_Y + "+" + RECT_W + "x" + RECT_H
                    + " maxSlots=" + MAX_SLOTS);
        }
        return frameId == this.armedFrameId;
    }

    private boolean allocateStaging(VulkanContext context) {
        long totalBytes = (long) MAX_SLOTS * (long) SLOT_STRIDE;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack)
                    .sType$Default()
                    .size(totalBytes)
                    .usage(VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT)
                    .sharingMode(VK10.VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer handle = stack.mallocLong(1);
            if (VK10.vkCreateBuffer(context.device(), bufferInfo, null, handle) != VK10.VK_SUCCESS) {
                return false;
            }
            long buf = handle.get(0);
            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            VK10.vkGetBufferMemoryRequirements(context.device(), buf, req);
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType$Default()
                    .allocationSize(req.size())
                    .memoryTypeIndex(context.memoryTypeIndex(
                            req.memoryTypeBits(),
                            VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "r360-seat-probe staging"));
            if (VulkanContext.allocateMemory(context.device(), alloc, handle, "r360SeatStaging") != VK10.VK_SUCCESS) {
                VK10.vkDestroyBuffer(context.device(), buf, null);
                return false;
            }
            long mem = handle.get(0);
            if (VK10.vkBindBufferMemory(context.device(), buf, mem, 0L) != VK10.VK_SUCCESS) {
                context.releaseReadbackAllocation(buf, mem);
                return false;
            }
            this.stagingBuffer = buf;
            this.stagingMemory = mem;
            return true;
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }

    /**
     * Records an in-command-buffer copy of the signature rect from color and depth images
     * outside any render pass on the armed frame.
     */
    void recordCheckpoint(
            VulkanContext context,
            VkCommandBuffer cmd,
            long frameId,
            String label,
            String detail,
            FrameImageTarget frameTarget,
            GllessFrameTarget gllessTarget,
            int targetWidth,
            int targetHeight) {
        if (!ENABLED || this.completed || this.allocFailed || cmd == null || frameTarget == null) {
            return;
        }
        if (!ensureArmed(context, frameId)) {
            return;
        }
        if (this.slots.size() >= MAX_SLOTS) {
            return;
        }
        int copyX = Math.min(RECT_X, Math.max(0, targetWidth - 1));
        int copyY = Math.min(RECT_Y, Math.max(0, targetHeight - 1));
        int copyW = Math.min(RECT_W, Math.max(0, targetWidth - copyX));
        int copyH = Math.min(RECT_H, Math.max(0, targetHeight - copyY));
        if (copyW <= 0 || copyH <= 0) {
            return;
        }

        long colorImg = frameTarget.colorImage();
        int colorLayout = frameTarget.colorImageLayout();
        long depthImg = frameTarget.depthImage();
        int depthLayout = gllessTarget != null ? gllessTarget.depthLayout() : GllessFrameTarget.DEPTH_RENDER_LAYOUT;
        int depthFormat = VulkanDepthFormat.chosen(context.physicalDevice());

        RenderTargetRegistry.TargetFormatClass fmtClass = gllessTarget == null ? null
                : gllessTarget.facet$imageFormatClass(colorImg);
        boolean swapRedBlue = fmtClass != RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM;
        boolean colorReadable = colorImg != 0L
                && colorLayout != VK10.VK_IMAGE_LAYOUT_UNDEFINED
                && (fmtClass == null
                || fmtClass == RenderTargetRegistry.TargetFormatClass.RGBA8_UNORM
                || fmtClass == RenderTargetRegistry.TargetFormatClass.BGRA8_UNORM);
        boolean depthReadable = depthImg != 0L && depthLayout != VK10.VK_IMAGE_LAYOUT_UNDEFINED;

        int slotIndex = this.slots.size();
        long baseOffset = (long) slotIndex * (long) SLOT_STRIDE;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (colorReadable) {
                VkImageMemoryBarrier.Buffer toSrc = VkImageMemoryBarrier.calloc(1, stack);
                toSrc.get(0).sType$Default()
                        .oldLayout(colorLayout)
                        .newLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .image(colorImg)
                        .srcAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                | VK10.VK_ACCESS_TRANSFER_WRITE_BIT
                                | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT);
                toSrc.get(0).subresourceRange().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
                BackendCallCounters.noteBarrier();
                VK10.vkCmdPipelineBarrier(cmd,
                        VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, toSrc);

                VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
                copy.get(0).bufferOffset(baseOffset).bufferRowLength(0).bufferImageHeight(0);
                copy.get(0).imageSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                copy.get(0).imageOffset().set(copyX, copyY, 0);
                copy.get(0).imageExtent().set(copyW, copyH, 1);
                VK10.vkCmdCopyImageToBuffer(cmd, colorImg,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, this.stagingBuffer, copy);

                VkImageMemoryBarrier.Buffer back = VkImageMemoryBarrier.calloc(1, stack);
                back.get(0).sType$Default()
                        .oldLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .newLayout(colorLayout)
                        .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .image(colorImg)
                        .srcAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT)
                        .dstAccessMask(VK10.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
                                | VK10.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                                | VK10.VK_ACCESS_SHADER_READ_BIT
                                | VK10.VK_ACCESS_TRANSFER_READ_BIT
                                | VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
                back.get(0).subresourceRange().aspectMask(VK10.VK_IMAGE_ASPECT_COLOR_BIT)
                        .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
                BackendCallCounters.noteBarrier();
                VK10.vkCmdPipelineBarrier(cmd,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        0, null, null, back);
            }

            if (depthReadable) {
                int barrierAspect = VulkanDepthFormat.hasStencil(depthFormat)
                        ? VK10.VK_IMAGE_ASPECT_DEPTH_BIT | VK10.VK_IMAGE_ASPECT_STENCIL_BIT
                        : VK10.VK_IMAGE_ASPECT_DEPTH_BIT;
                VkImageMemoryBarrier.Buffer toSrc = VkImageMemoryBarrier.calloc(1, stack);
                toSrc.get(0).sType$Default()
                        .oldLayout(depthLayout)
                        .newLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .image(depthImg)
                        .srcAccessMask(VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                                | VK10.VK_ACCESS_TRANSFER_WRITE_BIT
                                | VK10.VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT);
                toSrc.get(0).subresourceRange().aspectMask(barrierAspect)
                        .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
                BackendCallCounters.noteBarrier();
                VK10.vkCmdPipelineBarrier(cmd,
                        VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        0, null, null, toSrc);

                VkBufferImageCopy.Buffer copy = VkBufferImageCopy.calloc(1, stack);
                copy.get(0).bufferOffset(baseOffset + COLOR_BYTES).bufferRowLength(0).bufferImageHeight(0);
                copy.get(0).imageSubresource().aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                copy.get(0).imageOffset().set(copyX, copyY, 0);
                copy.get(0).imageExtent().set(copyW, copyH, 1);
                VK10.vkCmdCopyImageToBuffer(cmd, depthImg,
                        VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, this.stagingBuffer, copy);

                VkImageMemoryBarrier.Buffer back = VkImageMemoryBarrier.calloc(1, stack);
                back.get(0).sType$Default()
                        .oldLayout(VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL)
                        .newLayout(depthLayout)
                        .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                        .image(depthImg)
                        .srcAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT)
                        .dstAccessMask(VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                                | VK10.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                                | VK10.VK_ACCESS_SHADER_READ_BIT
                                | VK10.VK_ACCESS_TRANSFER_READ_BIT
                                | VK10.VK_ACCESS_TRANSFER_WRITE_BIT);
                back.get(0).subresourceRange().aspectMask(barrierAspect)
                        .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
                BackendCallCounters.noteBarrier();
                VK10.vkCmdPipelineBarrier(cmd,
                        VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        0, null, null, back);
            }

            this.slots.add(new SlotMeta(
                    slotIndex, label, detail,
                    colorImg, colorLayout, colorReadable, swapRedBlue,
                    depthImg, depthLayout, depthFormat, depthReadable,
                    copyX, copyY, copyW, copyH));
        }
    }

    /**
     * Finalizes the armed frame at pre-present (after all submissions are idle):
     * decodes all in-command-buffer snapshots, performs a live pre-present readback
     * of the full color image, logs the complete timeline, and saves PNGs.
     */
    void finalizeAtPrePresent(
            VulkanContext context,
            Lane2ImmediateRecorder funnel,
            VulkanBackendAdapter owner,
            long frameId,
            boolean directPresent) {
        if (!ENABLED || this.completed || this.armedFrameId < 0L || frameId < this.armedFrameId) {
            return;
        }
        this.completed = true;
        try {
            funnel.waitForIdle();
            Path dumpDir = Paths.get("r360-seat");
            try {
                Files.createDirectories(dumpDir);
            } catch (IOException ignored) {
            }

            long mappedPtr = 0L;
            try (MemoryStack stack = MemoryStack.stackPush()) {
                PointerBuffer mapped = stack.mallocPointer(1);
                if (this.stagingMemory != VK10.VK_NULL_HANDLE
                        && VK10.vkMapMemory(context.device(), this.stagingMemory, 0L,
                                (long) MAX_SLOTS * (long) SLOT_STRIDE, 0, mapped) == VK10.VK_SUCCESS) {
                    mappedPtr = mapped.get(0);
                }
            }

            int prevTopSig = -1;
            int prevBotSig = -1;
            System.out.println("[Facet] FACET_R360_SEAT_BEGIN armedFrame=" + this.armedFrameId
                    + " presentFrame=" + frameId
                    + " directPresent=" + directPresent
                    + " target=" + funnel.targetWidth + "x" + funnel.targetHeight
                    + " slots=" + this.slots.size());

            for (SlotMeta slot : this.slots) {
                int count = slot.copyW * slot.copyH;
                int[] argb = null;
                float[] depth = null;
                if (mappedPtr != 0L) {
                    long base = mappedPtr + (long) slot.index * (long) SLOT_STRIDE;
                    if (slot.colorCopied) {
                        argb = decodeColor(base, count, slot.swapRedBlue);
                    }
                    if (slot.depthCopied) {
                        depth = decodeDepth(base + COLOR_BYTES, count, slot.depthFormat);
                    }
                }
                BandStats top = analyzeBand(argb, depth, slot.copyX, slot.copyY, slot.copyW, slot.copyH,
                        TOP_BAND_START, TOP_BAND_HEIGHT, GRASS_Y_TOP, SAND_Y_TOP);
                BandStats bot = analyzeBand(argb, depth, slot.copyX, slot.copyY, slot.copyW, slot.copyH,
                        BOT_BAND_START, BOT_BAND_HEIGHT, GRASS_Y_BOT, SAND_Y_BOT);

                System.out.println("[Facet] FACET_R360_SEAT_SLOT idx=" + slot.index
                        + " label=" + slot.label
                        + " colorImg=0x" + Long.toHexString(slot.colorImage)
                        + " top[sig=" + top.sigPx + " g=" + top.grassPx + " s=" + top.sandPx
                        + " gRGB=" + formatRgb(top.grassSampleRgb) + " sRGB=" + formatRgb(top.sandSampleRgb)
                        + " dG=" + formatF(top.depthGrass) + " dS=" + formatF(top.depthSand)
                        + " dMin=" + formatF(top.minDepth) + " dLt98=" + top.depthLt098 + "]"
                        + " bot[sig=" + bot.sigPx + " g=" + bot.grassPx + " s=" + bot.sandPx
                        + " gRGB=" + formatRgb(bot.grassSampleRgb) + " sRGB=" + formatRgb(bot.sandSampleRgb)
                        + " dG=" + formatF(bot.depthGrass) + " dS=" + formatF(bot.depthSand)
                        + " dMin=" + formatF(bot.minDepth) + " dLt98=" + bot.depthLt098 + "]"
                        + " " + slot.detail);

                boolean changed = slot.index == 0
                        || slot.index == this.slots.size() - 1
                        || Math.abs(top.sigPx - prevTopSig) >= 10
                        || Math.abs(bot.sigPx - prevBotSig) >= 10;
                if (changed && argb != null) {
                    writePng(dumpDir.resolve(String.format("slot-%02d-%s.png", slot.index, sanitize(slot.label))),
                            argb, slot.copyW, slot.copyH, false);
                }
                prevTopSig = top.sigPx;
                prevBotSig = bot.sigPx;
            }

            if (mappedPtr != 0L) {
                VK10.vkUnmapMemory(context.device(), this.stagingMemory);
            }

            // Live PRE_PRESENT full-frame readback of frameTarget.colorImage() right before presentDirect/presentImage.
            long preColorImg = funnel.frameTarget != null ? funnel.frameTarget.colorImage() : 0L;
            if (preColorImg != 0L && funnel.targetWidth > 0 && funnel.targetHeight > 0) {
                int[] fullPixels = owner.facet$readImageRectangle(preColorImg, 0, 0,
                        funnel.targetWidth, funnel.targetHeight);
                if (fullPixels != null) {
                    BandStats preTop = analyzeFullFrameBand(fullPixels, funnel.targetWidth, funnel.targetHeight,
                            RECT_X, RECT_Y, RECT_W, TOP_BAND_HEIGHT, GRASS_X, GRASS_Y_TOP, SAND_X, SAND_Y_TOP);
                    BandStats preBot = analyzeFullFrameBand(fullPixels, funnel.targetWidth, funnel.targetHeight,
                            RECT_X, RECT_Y + BOT_BAND_START, RECT_W, BOT_BAND_HEIGHT, GRASS_X, GRASS_Y_BOT, SAND_X, SAND_Y_BOT);
                    System.out.println("[Facet] FACET_R360_SEAT_PRE_PRESENT colorImg=0x" + Long.toHexString(preColorImg)
                            + " directPresent=" + directPresent
                            + " top[sig=" + preTop.sigPx + " g=" + preTop.grassPx + " s=" + preTop.sandPx
                            + " gRGB=" + formatRgb(preTop.grassSampleRgb) + " sRGB=" + formatRgb(preTop.sandSampleRgb) + "]"
                            + " bot[sig=" + preBot.sigPx + " g=" + preBot.grassPx + " s=" + preBot.sandPx
                            + " gRGB=" + formatRgb(preBot.grassSampleRgb) + " sRGB=" + formatRgb(preBot.sandSampleRgb) + "]");
                    writePng(dumpDir.resolve("pre-present-raw.png"), fullPixels, funnel.targetWidth, funnel.targetHeight, false);
                    writePng(dumpDir.resolve("pre-present-flipud.png"), fullPixels, funnel.targetWidth, funnel.targetHeight, true);
                } else {
                    System.out.println("[Facet] FACET_R360_SEAT_PRE_PRESENT readback=null colorImg=0x"
                            + Long.toHexString(preColorImg));
                }
            }

            System.out.println("[Facet] FACET_R360_SEAT_SUMMARY armedFrame=" + this.armedFrameId
                    + " slots=" + this.slots.size() + " directPresent=" + directPresent);
        } catch (RuntimeException | LinkageError error) {
            System.out.println("[Facet] FACET_R360_SEAT_ERROR reason=finalize_exception msg=" + error);
        } finally {
            release(context);
        }
    }

    void release(VulkanContext context) {
        if (this.stagingBuffer != VK10.VK_NULL_HANDLE || this.stagingMemory != VK10.VK_NULL_HANDLE) {
            if (context != null) {
                context.releaseReadbackAllocation(this.stagingBuffer, this.stagingMemory);
            }
            this.stagingBuffer = VK10.VK_NULL_HANDLE;
            this.stagingMemory = VK10.VK_NULL_HANDLE;
        }
        this.slots.clear();
    }

    static int[] decodeColor(long address, int count, boolean swapRedBlue) {
        int[] pixels = new int[count];
        MemoryUtil.memIntBuffer(address, count).get(pixels);
        if (swapRedBlue) {
            for (int i = 0; i < count; i++) {
                int rgba = pixels[i];
                int r = rgba & 0xFF;
                int g = (rgba >>> 8) & 0xFF;
                int b = (rgba >>> 16) & 0xFF;
                int a = (rgba >>> 24) & 0xFF;
                pixels[i] = (a << 24) | (r << 16) | (g << 8) | b;
            }
        }
        return pixels;
    }

    static float[] decodeDepth(long address, int count, int depthFormat) {
        float[] depths = new float[count];
        if (depthFormat == VK10.VK_FORMAT_D16_UNORM) {
            for (int i = 0; i < count; i++) {
                depths[i] = (MemoryUtil.memGetShort(address + (long) i * 2L) & 0xFFFF) / 65535.0f;
            }
        } else if (depthFormat == VK10.VK_FORMAT_D24_UNORM_S8_UINT
                || depthFormat == VK10.VK_FORMAT_X8_D24_UNORM_PACK32) {
            for (int i = 0; i < count; i++) {
                depths[i] = (MemoryUtil.memGetInt(address + (long) i * 4L) & 0x00FFFFFF) / 16777215.0f;
            }
        } else {
            for (int i = 0; i < count; i++) {
                depths[i] = MemoryUtil.memGetFloat(address + (long) i * 4L);
            }
        }
        return depths;
    }

    static boolean isGrassSig(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return Math.abs(r - 120) <= 15 && Math.abs(g - 177) <= 15 && Math.abs(b - 117) <= 15;
    }

    static boolean isSandSig(int argb) {
        int r = (argb >>> 16) & 0xFF;
        int g = (argb >>> 8) & 0xFF;
        int b = argb & 0xFF;
        return Math.abs(r - 227) <= 20 && Math.abs(g - 202) <= 20 && Math.abs(b - 172) <= 20;
    }

    static BandStats analyzeBand(
            int[] argb, float[] depth,
            int copyX, int copyY, int copyW, int copyH,
            int bandStartY, int bandHeight,
            int sampleGrassGlobalY, int sampleSandGlobalY) {
        int grassPx = 0;
        int sandPx = 0;
        float minDepth = Float.POSITIVE_INFINITY;
        float maxDepth = Float.NEGATIVE_INFINITY;
        int depthLt098 = 0;

        int yEnd = Math.min(copyH, bandStartY + bandHeight);
        for (int ly = Math.max(0, bandStartY); ly < yEnd; ly++) {
            int row = ly * copyW;
            for (int lx = 0; lx < copyW; lx++) {
                int idx = row + lx;
                if (argb != null) {
                    int p = argb[idx];
                    if (isGrassSig(p)) {
                        grassPx++;
                    }
                    if (isSandSig(p)) {
                        sandPx++;
                    }
                }
                if (depth != null) {
                    float d = depth[idx];
                    if (!Float.isNaN(d)) {
                        if (d < minDepth) minDepth = d;
                        if (d > maxDepth) maxDepth = d;
                        if (d < 0.98f) depthLt098++;
                    }
                }
            }
        }

        int gx = GRASS_X - copyX;
        int gy = sampleGrassGlobalY - copyY;
        int sx = SAND_X - copyX;
        int sy = sampleSandGlobalY - copyY;
        int gRgb = sampleRgb(argb, copyW, copyH, gx, gy);
        int sRgb = sampleRgb(argb, copyW, copyH, sx, sy);
        float dG = sampleDepth(depth, copyW, copyH, gx, gy);
        float dS = sampleDepth(depth, copyW, copyH, sx, sy);
        if (minDepth == Float.POSITIVE_INFINITY) minDepth = Float.NaN;
        if (maxDepth == Float.NEGATIVE_INFINITY) maxDepth = Float.NaN;
        return new BandStats(grassPx, sandPx, gRgb, sRgb, dG, dS, minDepth, maxDepth, depthLt098);
    }

    static BandStats analyzeFullFrameBand(
            int[] fullPixels, int fullW, int fullH,
            int rx, int ry, int rw, int rh,
            int gx, int gy, int sx, int sy) {
        int grassPx = 0;
        int sandPx = 0;
        int x1 = Math.min(fullW, rx + rw);
        int y1 = Math.min(fullH, ry + rh);
        for (int y = Math.max(0, ry); y < y1; y++) {
            int row = y * fullW;
            for (int x = Math.max(0, rx); x < x1; x++) {
                int p = fullPixels[row + x];
                if (isGrassSig(p)) grassPx++;
                if (isSandSig(p)) sandPx++;
            }
        }
        int gRgb = sampleRgb(fullPixels, fullW, fullH, gx, gy);
        int sRgb = sampleRgb(fullPixels, fullW, fullH, sx, sy);
        return new BandStats(grassPx, sandPx, gRgb, sRgb, Float.NaN, Float.NaN, Float.NaN, Float.NaN, 0);
    }

    private static int sampleRgb(int[] argb, int w, int h, int x, int y) {
        if (argb == null || x < 0 || x >= w || y < 0 || y >= h) {
            return -1;
        }
        return argb[y * w + x] & 0x00FFFFFF;
    }

    private static float sampleDepth(float[] depth, int w, int h, int x, int y) {
        if (depth == null || x < 0 || x >= w || y < 0 || y >= h) {
            return Float.NaN;
        }
        return depth[y * w + x];
    }

    private static String formatRgb(int rgb) {
        if (rgb < 0) return "none";
        return ((rgb >>> 16) & 0xFF) + "," + ((rgb >>> 8) & 0xFF) + "," + (rgb & 0xFF);
    }

    private static String formatF(float v) {
        return Float.isNaN(v) ? "nan" : String.format(java.util.Locale.ROOT, "%.5f", v);
    }

    private static String sanitize(String label) {
        return label.replaceAll("[^A-Za-z0-9_.-]", "_");
    }

    private static void writePng(Path path, int[] argb, int w, int h, boolean flipY) {
        try {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < h; y++) {
                int srcY = flipY ? (h - 1 - y) : y;
                int row = srcY * w;
                for (int x = 0; x < w; x++) {
                    img.setRGB(x, y, argb[row + x] & 0x00FFFFFF);
                }
            }
            ImageIO.write(img, "png", path.toFile());
        } catch (IOException ignored) {
        }
    }
}
