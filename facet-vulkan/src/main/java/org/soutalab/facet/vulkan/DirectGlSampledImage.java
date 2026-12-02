package org.soutalab.facet.vulkan;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_BLIT_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_BLIT_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

import java.lang.foreign.MemorySegment;
import java.nio.LongBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFormatProperties;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureSpec;
import org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus;
import org.soutalab.facet.vulkan.hal.SlabAllocator;

/**
 * One sink-held sampled image of the direct-GL converter: a 1D or 3D texture, or a
 * BC-compressed 2D texture (R-355/R-356). These shapes live outside the bindless 2D
 * texture table - the table's contract is 2D RGBA8 - so the sink holds them here, one
 * slab sub-allocation each, with their own view and their own per-level layout record.
 * They are never registered in the texture registry, which is also what keeps them
 * out of framebuffer attachment: the sink's framebuffer seat resolves attachments
 * through the registry, and an id it does not know answers as no texture.
 * <p>
 * Uploads stage through a transient host buffer and record into the frame's command
 * buffer when one is recording, or into a one-shot buffer submitted through the
 * context's deferred entry when none is - the same two roads the texture batch
 * submitter takes. Layouts are tracked per mip level on the CPU side; submissions
 * stay in queue order, so a later barrier may lawfully start from the layout an
 * earlier submission's barrier ended in.
 * <p>
 * A compressed image is upload-only in the mip sense: its usage carries no
 * TRANSFER_SRC and no blit feature is ever asked of it, because a guest supplies a
 * compressed chain level by level - mip generation over block data is the guest's
 * own content, and asking the device to blit it would need features the format may
 * not have. {@link #generateMipmaps()} on a compressed image is therefore a counted
 * refusal, not a silent no-op.
 */
public final class DirectGlSampledImage {

    /** The byte alignment every staging offset keeps (VUID-vkCmdCopyBufferToImage-bufferOffset-01558). */
    static final int STAGING_ALIGNMENT = 16;

    // The transfer format-feature bits, by value: LWJGL 3.4 carries them only as the
    // 64-bit FORMAT_FEATURE_2 flags, while VkFormatProperties still reports them in
    // these bit positions of the 32-bit tiling-features fields.
    private static final int FORMAT_FEATURE_TRANSFER_SRC_BIT = 0x00004000;
    private static final int FORMAT_FEATURE_TRANSFER_DST_BIT = 0x00008000;

    private final VulkanContext context;
    private final VkDevice device;
    private final long image;
    private final long view;
    private final SlabAllocator.SlabAllocation allocation;
    private final TextureDim dim;
    private final int format;
    private final int width;
    private final int height;
    private final int depth;
    private final int mipLevels;
    private final boolean compressed;
    private final boolean filterLinearSupported;
    private final int[] levelLayouts;
    private final boolean[] levelWritten;
    private int writtenPrefix;

    private DirectGlSampledImage(VulkanContext context, long image, long view,
                                 SlabAllocator.SlabAllocation allocation, TextureSpec spec,
                                 int mipLevels, boolean filterLinearSupported) {
        this.context = context;
        this.device = context.device();
        this.image = image;
        this.view = view;
        this.allocation = allocation;
        this.dim = spec.dim();
        this.format = spec.vkFormat();
        this.width = spec.width();
        this.height = spec.height();
        this.depth = spec.depth();
        this.mipLevels = mipLevels;
        this.compressed = spec.compressed();
        this.filterLinearSupported = filterLinearSupported;
        this.levelLayouts = new int[mipLevels];
        java.util.Arrays.fill(this.levelLayouts, VK_IMAGE_LAYOUT_UNDEFINED);
        this.levelWritten = new boolean[mipLevels];
    }

    // -- pure shape arithmetic (the unit-tested half of this class) ----------------

    /** The full mip chain length for a base extent: 1 + floor(log2 of the longest axis). */
    public static int fullMipLevels(int width, int height, int depth) {
        int longest = Math.max(width, Math.max(height, depth));
        return longest <= 1 ? 1 : 32 - Integer.numberOfLeadingZeros(longest);
    }

    /** One axis of a mip level's extent: halved per level, never below one texel. */
    public static int mipExtent(int baseExtent, int level) {
        return Math.max(1, baseExtent >> level);
    }

    /** The bytes of one 4x4 block of a BC format (VkFormat 131..146), or -1 when not BC. */
    public static int bcBlockBytes(int vkFormat) {
        if (vkFormat < 131 || vkFormat > 146) {
            return -1;
        }
        // BC1 (131-134) and BC4 (139-140) blocks are 8 bytes; BC2/BC3/BC5/BC6H/BC7 are 16.
        return vkFormat <= 134 || vkFormat == 139 || vkFormat == 140 ? 8 : 16;
    }

    /** The bytes one whole BC region occupies: edge blocks still cost a whole block. */
    public static long bcExpectedBytes(int vkFormat, int width, int height) {
        int blockBytes = bcBlockBytes(vkFormat);
        if (blockBytes < 0 || width <= 0 || height <= 0) {
            return 0L;
        }
        return ((width + 3L) / 4L) * ((height + 3L) / 4L) * blockBytes;
    }

    /**
     * Validates one compressed upload region against the image, answering the refusal
     * reason or null when the region may be recorded. The checks are the Vulkan rules
     * the copy would otherwise violate, answered as counted refusals here rather than
     * as validation errors there: block-aligned offsets (…-06218), whole blocks except
     * where the region reaches the mip's own edge (…-06219), and a source at least the
     * block arithmetic long (…-00171).
     */
    public static String bcRegionRefusal(int vkFormat, int baseWidth, int baseHeight, int mipLevels,
                                         TextureRegion region, long byteSize) {
        int level = region.level();
        if (level < 0 || level >= mipLevels) {
            return "compressed upload names mip level " + level + " of " + mipLevels;
        }
        if (region.x() < 0 || region.y() < 0 || region.width() <= 0 || region.height() <= 0) {
            return "compressed upload region is empty or negatively offset";
        }
        int mipWidth = mipExtent(baseWidth, level);
        int mipHeight = mipExtent(baseHeight, level);
        if (region.x() + region.width() > mipWidth || region.y() + region.height() > mipHeight) {
            return "compressed upload region overruns mip level " + level;
        }
        if (region.x() % 4 != 0 || region.y() % 4 != 0) {
            return "compressed upload offset is not block-aligned"
                    + " (VUID-vkCmdCopyBufferToImage-imageSubresource-06218)";
        }
        if ((region.width() % 4 != 0 && region.x() + region.width() != mipWidth)
                || (region.height() % 4 != 0 && region.y() + region.height() != mipHeight)) {
            return "compressed upload extent is not block-aligned away from the mip edge"
                    + " (VUID-vkCmdCopyBufferToImage-imageSubresource-06219)";
        }
        if (byteSize < bcExpectedBytes(vkFormat, region.width(), region.height())) {
            return "compressed upload source is shorter than its blocks require"
                    + " (VUID-vkCmdCopyBufferToImage-pRegions-00171)";
        }
        return null;
    }

    /** Validates one uncompressed upload region's bounds, answering the refusal or null. */
    public static String regionRefusal(int baseWidth, int baseHeight, int baseDepth, int mipLevels,
                                       TextureRegion region, long byteSize) {
        int level = region.level();
        if (level < 0 || level >= mipLevels) {
            return "upload names mip level " + level + " of " + mipLevels;
        }
        if (region.x() < 0 || region.y() < 0 || region.z() < 0
                || region.width() <= 0 || region.height() <= 0 || region.depth() <= 0) {
            return "upload region is empty or negatively offset";
        }
        if (region.x() + region.width() > mipExtent(baseWidth, level)
                || region.y() + region.height() > mipExtent(baseHeight, level)
                || region.z() + region.depth() > mipExtent(baseDepth, level)) {
            return "upload region overruns mip level " + level;
        }
        long texelBytes = (long) region.width() * region.height() * region.depth() * 4L;
        if (byteSize < texelBytes) {
            return "upload source is shorter than its RGBA8 extent requires";
        }
        return null;
    }

    // -- creation -------------------------------------------------------------------

    /**
     * Creates the image for {@code spec}, or returns null when the device cannot serve
     * the shape: a compressed format without the BC feature enabled at device creation,
     * or a format whose properties lack the sampled/transfer features the upload path
     * records with. A null here is the sink's counted-refusal input, not an error.
     */
    public static DirectGlSampledImage create(VulkanContext context, TextureSpec spec) {
        if (spec.width() <= 0 || spec.height() <= 0 || spec.depth() <= 0) {
            return null;
        }
        if (spec.compressed() && !context.textureCompressionBCSupported()) {
            return null;
        }
        VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkFormatProperties properties = VkFormatProperties.calloc(stack);
            VK10.vkGetPhysicalDeviceFormatProperties(context.physicalDevice(), spec.vkFormat(), properties);
            int features = properties.optimalTilingFeatures();
            int needed = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | FORMAT_FEATURE_TRANSFER_DST_BIT
                    | (spec.compressed() ? 0
                            : FORMAT_FEATURE_TRANSFER_SRC_BIT | VK_FORMAT_FEATURE_BLIT_SRC_BIT
                                    | VK_FORMAT_FEATURE_BLIT_DST_BIT);
            if ((features & needed) != needed) {
                return null;
            }
            boolean filterLinear = (features & VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT) != 0;
            int mipLevels = spec.mipLevels() > 0 ? spec.mipLevels()
                    : fullMipLevels(spec.width(), spec.height(), spec.depth());
            int imageType = switch (spec.dim()) {
                case TEX_1D -> VK10.VK_IMAGE_TYPE_1D;
                case TEX_2D -> VK10.VK_IMAGE_TYPE_2D;
                case TEX_3D -> VK10.VK_IMAGE_TYPE_3D;
            };
            int viewType = switch (spec.dim()) {
                case TEX_1D -> VK10.VK_IMAGE_VIEW_TYPE_1D;
                case TEX_2D -> VK10.VK_IMAGE_VIEW_TYPE_2D;
                case TEX_3D -> VK10.VK_IMAGE_VIEW_TYPE_3D;
            };
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack).sType$Default()
                    .imageType(imageType)
                    .format(spec.vkFormat())
                    .mipLevels(mipLevels).arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                            | (spec.compressed() ? 0 : VK_IMAGE_USAGE_TRANSFER_SRC_BIT))
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().set(spec.width(),
                    spec.dim() == TextureDim.TEX_1D ? 1 : spec.height(),
                    spec.dim() == TextureDim.TEX_3D ? spec.depth() : 1);
            LongBuffer handle = stack.longs(0L);
            if (VK10.vkCreateImage(device, imageInfo, null, handle) != VK_SUCCESS) {
                return null;
            }
            long image = handle.get(0);
            long view = VK_NULL_HANDLE;
            SlabAllocator.SlabAllocation allocation = null;
            try {
                VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
                VK10.vkGetImageMemoryRequirements(device, image, requirements);
                SlabAllocator allocator =
                        context.facet$deviceLocalImageSlabs(requirements.memoryTypeBits());
                allocation = allocator.allocate(requirements.size(), requirements.alignment());
                if (allocation == null) {
                    throw new IllegalStateException("sampled image slab allocation failed");
                }
                allocator.bindImage(image, allocation);
                VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack).sType$Default()
                        .image(image).viewType(viewType).format(spec.vkFormat());
                viewInfo.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, mipLevels, 0, 1);
                if (VK10.vkCreateImageView(device, viewInfo, null, handle) != VK_SUCCESS) {
                    throw new IllegalStateException("vkCreateImageView(sampled image) failed");
                }
                view = handle.get(0);
                return new DirectGlSampledImage(context, image, view, allocation, spec,
                        mipLevels, filterLinear);
            } catch (RuntimeException | Error failure) {
                if (view != VK_NULL_HANDLE) {
                    VK10.vkDestroyImageView(device, view, null);
                }
                VK10.vkDestroyImage(device, image, null);
                if (allocation != null) {
                    allocation.owner().release(allocation, context.facet$slabReleaseValue());
                }
                return null;
            }
        }
    }

    // -- accessors --------------------------------------------------------------------

    public long image() {
        return this.image;
    }

    public long view() {
        return this.view;
    }

    public TextureDim dim() {
        return this.dim;
    }

    public int mipLevels() {
        return this.mipLevels;
    }

    public boolean filterLinearSupported() {
        return this.filterLinearSupported;
    }

    /** How many mip levels the guest has written as a contiguous prefix from level 0. */
    public int writtenPrefix() {
        return this.writtenPrefix;
    }

    // -- uploads ----------------------------------------------------------------------

    /**
     * Records one region upload: validates, stages the bytes, transitions the level,
     * copies, and leaves the level in SHADER_READ_ONLY. A region the validation
     * refuses is counted and records nothing.
     */
    public void uploadRegion(TextureRegion region, MemorySegment data) {
        String refusal = this.compressed
                ? bcRegionRefusal(this.format, this.width, this.height, this.mipLevels, region,
                        data == null ? 0L : data.byteSize())
                : regionRefusal(this.width, this.height, this.depth, this.mipLevels, region,
                        data == null ? 0L : data.byteSize());
        if (refusal != null) {
            DirectGlRefusalCensus.note(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE,
                    "sampled image upload refused: " + refusal);
            return;
        }
        long byteSize = this.compressed
                ? bcExpectedBytes(this.format, region.width(), region.height())
                : (long) region.width() * region.height() * region.depth() * 4L;
        VulkanHostBuffer staging = new VulkanHostBuffer(this.context, byteSize,
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        MemoryUtil.memCopy(data.address(), staging.mappedAddress(), byteSize);
        VkCommandBuffer frame = DirectGlFrameBridge.commandBuffer();
        boolean ownBuffer = frame == null;
        VkCommandBuffer cmd = ownBuffer ? this.context.beginCommands() : frame;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transitionLevel(cmd, stack, region.level(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            var copy = VkBufferImageCopy.calloc(1, stack);
            copy.get(0).bufferOffset(0L).bufferRowLength(0).bufferImageHeight(0)
                    .imageSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, region.level(), 0, 1);
            copy.get(0).imageOffset().set(region.x(), region.y(), region.z());
            copy.get(0).imageExtent().set(region.width(), region.height(), region.depth());
            VK10.vkCmdCopyBufferToImage(cmd, staging.buffer(), this.image,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, copy);
            transitionLevel(cmd, stack, region.level(), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        if (ownBuffer) {
            this.context.facet$submitDeferred(cmd, 0L);
            this.context.facet$flushBatchedSubmits();
        }
        VulkanRetireQueue.retire(this.device.address(), staging::delete);
        this.levelWritten[region.level()] = true;
        while (this.writtenPrefix < this.mipLevels && this.levelWritten[this.writtenPrefix]) {
            this.writtenPrefix++;
        }
    }

    /**
     * Regenerates the mip chain from level 0 with a blit chain (glGenerateMipmap).
     * Compressed images refuse counted: their chains are guest content.
     */
    public void generateMipmaps() {
        if (this.compressed) {
            DirectGlRefusalCensus.note(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE,
                    "mip generation over a compressed image is the guest's own content;"
                            + " the chain is not generated");
            return;
        }
        if (this.mipLevels <= 1 || !this.levelWritten[0]) {
            return;
        }
        VkCommandBuffer frame = DirectGlFrameBridge.commandBuffer();
        boolean ownBuffer = frame == null;
        VkCommandBuffer cmd = ownBuffer ? this.context.beginCommands() : frame;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int level = 1; level < this.mipLevels; level++) {
                transitionLevel(cmd, stack, level - 1, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                transitionLevel(cmd, stack, level, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                var blit = VkImageBlit.calloc(1, stack);
                blit.get(0).srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, level - 1, 0, 1);
                blit.get(0).srcOffsets(1).set(mipExtent(this.width, level - 1),
                        this.dim == TextureDim.TEX_1D ? 1 : mipExtent(this.height, level - 1),
                        this.dim == TextureDim.TEX_3D ? mipExtent(this.depth, level - 1) : 1);
                blit.get(0).dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 0, 1);
                blit.get(0).dstOffsets(1).set(mipExtent(this.width, level),
                        this.dim == TextureDim.TEX_1D ? 1 : mipExtent(this.height, level),
                        this.dim == TextureDim.TEX_3D ? mipExtent(this.depth, level) : 1);
                VK10.vkCmdBlitImage(cmd, this.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        this.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, blit,
                        VK10.VK_FILTER_LINEAR);
                transitionLevel(cmd, stack, level - 1, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                transitionLevel(cmd, stack, level, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                this.levelWritten[level] = true;
            }
        }
        if (ownBuffer) {
            this.context.facet$submitDeferred(cmd, 0L);
            this.context.facet$flushBatchedSubmits();
        }
        while (this.writtenPrefix < this.mipLevels && this.levelWritten[this.writtenPrefix]) {
            this.writtenPrefix++;
        }
    }

    private void transitionLevel(VkCommandBuffer cmd, MemoryStack stack, int level, int newLayout) {
        int oldLayout = this.levelLayouts[level];
        if (oldLayout == newLayout) {
            return;
        }
        var barrier = VkImageMemoryBarrier.calloc(1, stack);
        barrier.get(0).sType$Default()
                .oldLayout(oldLayout).newLayout(newLayout)
                .srcQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK10.VK_QUEUE_FAMILY_IGNORED)
                .image(this.image)
                .srcAccessMask(accessMaskOf(oldLayout)).dstAccessMask(accessMaskOf(newLayout));
        barrier.get(0).subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, level, 1, 0, 1);
        BackendCallCounters.noteBarrier();
        VK10.vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0, null, null, barrier);
        this.levelLayouts[level] = newLayout;
    }

    private static int accessMaskOf(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK10.VK_ACCESS_TRANSFER_READ_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK10.VK_ACCESS_SHADER_READ_BIT;
            default -> 0;
        };
    }

    /** Destroys the view and image and hands the slab allocation back. Device-idle callers only. */
    public void destroy() {
        VK10.vkDestroyImageView(this.device, this.view, null);
        VK10.vkDestroyImage(this.device, this.image, null);
        this.allocation.owner().release(this.allocation, this.context.facet$slabReleaseValue());
    }

    /** Retires this image through the retire queue, the guest-delete disposition. */
    public void retire() {
        VulkanRetireQueue.retire(this.device.address(), this::destroy);
    }
}
