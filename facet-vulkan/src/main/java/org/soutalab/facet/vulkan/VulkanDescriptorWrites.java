package org.soutalab.facet.vulkan;

import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;
import org.soutalab.facet.core.DebugProps;

/**
 * Bounded census of the image layouts descriptor writes declare.
 * <p>
 * One {@code VUID-vkCmdDraw-None-09600} survives in the menu/splash phase: a descriptor that declares
 * {@code TRANSFER_DST_OPTIMAL} for an image that is actually {@code SHADER_READ_ONLY_OPTIMAL}. The immediate pipelines
 * were measured clean (28 SHADER_READ_ONLY, 1 GENERAL, no TRANSFER_DST), so the write that trips the check is written
 * somewhere else - the post chain, the UI pipeline, the terrain pipeline or the registry's publish path. This reads
 * the layout out of the write structure itself, so wherever the offender is, it names itself on the same line as its
 * class, and the earlier call-site search cannot miss a write that builds its image info indirectly.
 * <p>
 * Off unless {@code -Dfacet.vulkan.descWriteCensus=true}: a per-write line is diagnostic, and the finding it
 * belongs to is one message at frame 0.
 */
public final class VulkanDescriptorWrites {
    /** Whether the census prints; off by default because it is one line per descriptor write. */
    private static final boolean ENABLED = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.descWriteCensus");
    /**
     * Whether the frame-image write trace prints; separate from the census because the census is a
     * bounded sample and the writer this hunts hides behind the bound (q-facet-v040-0421).
     */
    private static final boolean FRAME_TRACE = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.frameWriteTrace");
    /**
     * The frame colour images and their views, keyed by view: every image that can be the
     * frame's colour target - the owned image and each borrowed swapchain image - registered
     * where the target's identity is decided (stage 5, q-facet-v040-0428). A set, not a single
     * slot: a swapchain generation alternates between its images, and a single-slot registry
     * would forget the previous image the moment the next borrow registered.
     */
    private static final java.util.Map<Long, Long> FRAME_IMAGES =
            new java.util.concurrent.ConcurrentHashMap<Long, Long>();
    /** How many frame-image writes were printed; reported on the line, never used as a cap. */
    private static int framePrinted;

    /**
     * Registers one frame colour image and view, so descriptor writes can be matched against
     * the frame images themselves. A {@code VkWriteDescriptorSet} names only the view, so the
     * view is the match key and the image rides along for the printed line.
     * <p>
     * Stage 5 moved the registration seats off the publish path: stage 4 proved the publish
     * seat blind (LEG667 published only the chain-pair name, so the main frame image was never
     * registered and a zero-line trace proved nothing). The seats are now where the identity
     * is decided - {@code GllessFrameTarget.create} for the owned image and the borrow
     * confirmation in {@code GllessFrameTarget.borrowNextPresentImage} for swapchain images -
     * so a write issued before any publish, in the frame-0 initialisation phase, is matched.
     */
    public static void noteFrameImageIdentity(long image, long view) {
        if (image == 0L || view == 0L) {
            return;
        }
        FRAME_IMAGES.put(view, image);
    }

    /** Forgets a registered frame image view whose image is being destroyed. */
    public static void forgetFrameImageIdentity(long view) {
        if (view != 0L) {
            FRAME_IMAGES.remove(view);
        }
    }

    /**
     * Prints, with no sample cap, every write in {@code writes} whose image info names the frame
     * image's view (stage 3 of the VUID-vkCmdDraw-None-09600 hunt, q-facet-v040-0421).
     * <p>
     * The bounded census above erased itself twice: LEG661/LEG665 showed the violation surviving
     * while no censused write touched the frame image, leaving a writer that is either unwired or
     * reached only through a descriptor set cached from frame 0. This trace is wired at every
     * {@code vkUpdateDescriptorSets} call site and prints unconditionally on a frame-image match,
     * so whichever call issues the GENERAL declaration for the frame image names its owner class
     * on the line. Off unless {@code facet.vulkan.frameWriteTrace} is set in the probes list.
     */
    public static void noteFrameImage(VkWriteDescriptorSet.Buffer writes, String owner) {
        if (!FRAME_TRACE || writes == null || FRAME_IMAGES.isEmpty()) {
            return;
        }
        for (int i = 0; i < writes.remaining(); i++) {
            VkWriteDescriptorSet write = writes.get(i);
            VkDescriptorImageInfo.Buffer images = write.pImageInfo();
            if (images == null) {
                continue;
            }
            for (int j = 0; j < images.remaining(); j++) {
                VkDescriptorImageInfo info = images.get(j);
                Long frameImage = FRAME_IMAGES.get(info.imageView());
                if (frameImage == null) {
                    continue;
                }
                framePrinted++;
                System.out.println("[Facet] FACET_DESC_FRAME_WRITE owner=" + owner
                        + " seq=" + framePrinted
                        + " set=" + Long.toHexString(write.dstSet())
                        + " binding=" + write.dstBinding()
                        + " arrayElement=" + write.dstArrayElement()
                        + " count=" + write.descriptorCount()
                        + " layout=" + nameOf(info.imageLayout())
                        + " image=" + Long.toHexString(frameImage.longValue())
                        + " view=" + Long.toHexString(info.imageView()));
            }
        }
    }
    /** How many writes were printed, so a long run cannot flood the log. */
    private static int printed;

    private VulkanDescriptorWrites() {
    }

    /**
     * {@return whether a texture wrapper still holds a live image, view and sampler}.
     * <p>
     * A destroyed wrapper clears all three handles. Writing a descriptor from one hands the GPU a null or freed handle,
     * which validation reports and a driver without the layer may fault on - the measured case was a menu phase that
     * deletes and recreates its screen-sized framebuffers: a RADV GPUVM fault, device lost, and a black screen because
     * a lost device has nothing left to present. A batch whose texture is gone is refused and named instead.
     */
    static boolean facet$isLive(VulkanGlTexture texture) {
        return texture != null && texture.image() != 0L && texture.view() != 0L && texture.sampler() != 0L;
    }

    /** How many dead-texture refusals were printed, so a long run cannot flood the log. */
    private static int deadTextureRefusals;

    /** Prints one bounded line when a descriptor is refused because its wrapper no longer has an image. */
    static void facet$noteDeadTexture(String owner) {
        if (deadTextureRefusals >= 8) {
            return;
        }
        deadTextureRefusals++;
        System.out.println("[Facet] FACET_DEAD_TEXTURE_REFUSED owner=" + owner
                + " (the wrapper\'s image/view/sampler were released; the batch is refused instead of binding a"
                + " freed image)");
    }

    /** Writes whose image info could not be read, so a silent miss is a number rather than nothing. */
    private static int unreadable;

    /**
     * Prints the layout of one descriptor write about to be issued, with the caller's class name.
     * <p>
     * The first forty writes are printed as a sample, and beyond that only the transfer layouts are: the violation this
     * exists for declares {@code TRANSFER_DST_OPTIMAL}, which no sampling descriptor should ever declare, and a sample
     * that stops at forty writes never reaches the menu phase where it happens.
     */
    static void note(VkWriteDescriptorSet.Buffer write, String owner) {
        note(write, owner, 0L);
    }

    /**
     * The same census line with the {@code VkImage} handle behind the write's view named beside it
     * (q-facet-v040-0404): a layout declaration can only be attributed to an image - the frame image of
     * VUID-vkCmdDraw-None-09600, a pair image, any other - when the line carries the image handle itself,
     * not only the view, whose handle differs from the image's.
     */
    static void note(VkWriteDescriptorSet.Buffer write, String owner, long image) {
        if (!ENABLED) {
            return;
        }
        if (write == null || write.remaining() == 0) {
            unreadable++;
            return;
        }
        VkDescriptorImageInfo.Buffer images = write.get(0).pImageInfo();
        if (images == null || images.remaining() == 0) {
            unreadable++;
            return;
        }
        int layout = images.get(0).imageLayout();
        boolean transfer = layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL
                || layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        if (!transfer && printed >= 40) {
            return;
        }
        if (transfer && transferPrinted >= 20) {
            return;
        }
        if (transfer) {
            transferPrinted++;
        }
        printed++;
        System.out.println("[Facet] FACET_DESC_LAYOUT_WRITE owner=" + owner + " writes=" + write.remaining()
                + " layout=" + nameOf(layout) + " image=" + Long.toHexString(image)
                + " view=" + Long.toHexString(images.get(0).imageView())
                + " unreadable=" + unreadable);
    }

    /** How many transfer-layout writes were printed, which are the anomaly this census is for. */
    private static int transferPrinted;

    /** {@return the layout's name}, for a line that can be read without a table. */
    private static String nameOf(int layout) {
        switch (layout) {
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL: return "GENERAL";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL: return "SHADER_READ_ONLY";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL: return "TRANSFER_DST";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL: return "TRANSFER_SRC";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL: return "COLOR_ATTACHMENT";
            case org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED: return "UNDEFINED";
            default: return Integer.toString(layout);
        }
    }
}
