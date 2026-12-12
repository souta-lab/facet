package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.soutalab.facet.core.nativecomp.NativePanoramaPlan;
import org.soutalab.facet.core.nativecomp.PanoramaNativeGate;
import org.soutalab.facet.vulkan.nativecomp.PanoramaCommandSink;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_LOAD;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_VIEW_TYPE_2D_ARRAY;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_FAMILY_IGNORED;
import static org.lwjgl.vulkan.VK10.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_LINEAR;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK10.vkBindBufferMemory;
import static org.lwjgl.vulkan.VK10.vkBindImageMemory;
import static org.lwjgl.vulkan.VK13.vkCmdBeginRendering;
import static org.lwjgl.vulkan.VK10.vkCmdCopyBufferToImage;
import static org.lwjgl.vulkan.VK10.vkCmdCopyImage;
import static org.lwjgl.vulkan.VK13.vkCmdEndRendering;
import static org.lwjgl.vulkan.VK10.vkCreateBuffer;
import static org.lwjgl.vulkan.VK10.vkCreateImage;
import static org.lwjgl.vulkan.VK10.vkCreateImageView;
import static org.lwjgl.vulkan.VK10.vkCreateSampler;
import static org.lwjgl.vulkan.VK10.vkDestroyBuffer;
import static org.lwjgl.vulkan.VK10.vkDestroyImage;
import static org.lwjgl.vulkan.VK10.vkDestroyImageView;
import static org.lwjgl.vulkan.VK10.vkDestroySampler;
import static org.lwjgl.vulkan.VK10.vkGetBufferMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkGetImageMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkMapMemory;
import static org.lwjgl.vulkan.VK10.vkUnmapMemory;
import static org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2;

/**
 * Production LWJGL Vulkan sink for the native panorama (#1609 step 3).
 *
 * <p>Owns the device objects the plan executes against:
 *
 * <ul>
 *   <li>a 6-layer 2D array texture (256x256 per face) holding the six vanilla
 *       faces, uploaded from decoded face pixels through a staging buffer
 *       inside the frame's single command buffer;</li>
 *   <li>two single-layer working images ping-ponged by the blur iterations
 *       (copy in {@code BLUR_COPY}, tent-filter draw in {@code BLUR_DRAW});</li>
 *   <li>three {@link FullscreenPassPipeline}s built from the panorama shaders
 *       (faces / blur / composite), all recorded into the one command buffer
 *       opened by {@link #beginFrame()} and submitted exactly once by
 *       {@link #submitFrame()} through {@link VulkanContext#beginCommands()} /
 *       {@link VulkanContext#endCommands(VkCommandBuffer)};</li>
 *   <li>a composite target image the final quad lands in. The composite step
 *       renders there with alpha pinned opaque (the #1178 seat).</li>
 * </ul>
 *
 * <p>Face pixels arrive through {@link FacePixels}: the forge wiring decodes
 * the six faces through the normal resource manager (resource packs keep
 * working) and hands over packed ARGB pixels tagged with the resource
 * generation they were decoded at; a generation change re-uploads.
 *
 * <p>Frame-reader honesty: {@link #frameReaderGuaranteed()} is true only
 * while the composite target is the sink's own presented image, whose view
 * and layout the wiring can hand to frame readers. Until the forge wiring
 * binds this sink (backend install seat), production stays on capture.
 */
public final class PanoramaVulkanSink implements PanoramaCommandSink {

    /** Decoded face pixels, supplied by the forge wiring. */
    public interface FacePixels {
        /** Packed ARGB pixels of face {@code face}, row-major, FACE_SIZE x FACE_SIZE. */
        int[] faceArgb(int face);

        /** Resource generation the pixels were decoded at. */
        long generation();
    }

    private static final int FORMAT = VK_FORMAT_R8G8B8A8_UNORM;
    private static final int SIZE = NativePanoramaPlan.FACE_SIZE;
    private static final int FACE_BYTES = SIZE * SIZE * 4;
    private static final int PUSH_BYTES = 16;
    private static final VulkanColorBlendState NO_BLEND = VulkanColorBlendState.of(
            false, 0, 0, 0, 0, 0, 0, VulkanColorBlendState.allChannels());

    private final VulkanContext context;
    private final FacePixels faces;
    private final VkDevice device;

    private long sampler;
    private long faceImage;
    private long faceMemory;
    private long faceArrayView;
    private long workImageA;
    private long workMemoryA;
    private long workViewA;
    private long workImageB;
    private long workMemoryB;
    private long workViewB;
    private long compositeImage;
    private long compositeMemory;
    private long compositeView;
    private FullscreenPassPipeline facePipeline;
    private FullscreenPassPipeline blurPipeline;
    private FullscreenPassPipeline compositePipeline;
    private long uploadedGeneration = Long.MIN_VALUE;

    private VkCommandBuffer cmd;
    private MemoryStack frameStack;

    public PanoramaVulkanSink(VulkanContext context, FacePixels faces) {
        this.context = context;
        this.faces = faces;
        this.device = context.device();
    }

    /** The composite target's image view, for frame readers; 0 until the first frame. */
    public long compositeView() {
        return compositeView;
    }

    /** The composite target's image; 0 until the first frame. */
    public long compositeImage() {
        return compositeImage;
    }

    @Override
    public boolean frameReaderGuaranteed() {
        // The composite lands in a sink-owned image at a known layout before
        // submit; readers can sample compositeView() after the frame's submit.
        return true;
    }

    @Override
    public void beginFrame() {
        if (cmd != null) {
            throw new IllegalStateException("panorama frame already open");
        }
        frameStack = MemoryStack.stackPush();
        try {
            ensureResources(frameStack);
            cmd = context.beginCommands();
        } catch (RuntimeException | Error e) {
            frameStack.close();
            frameStack = null;
            throw e;
        }
    }

    @Override
    public void renderFaces() {
        requireCmd();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (uploadedGeneration != faces.generation()) {
                uploadFaces(stack);
            }
            transition(stack, faceImage, PanoramaNativeGate.FACE_COUNT,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
            transition(stack, workImageA, 1,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0);
            // The plan's two draws over static geometry: two array layers,
            // the second blended over the first with the jitter weight.
            for (int draw = 0; draw < NativePanoramaPlan.FACE_DRAWS; draw++) {
                long set = facePipeline.descriptorSet(stack,
                        new FullscreenPassPipeline.Image[]{
                                new FullscreenPassPipeline.Image(faceArrayView, sampler,
                                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)},
                        0L, 0L, 0);
                beginRendering(stack, workViewA, draw == 0);
                try {
                    FullscreenPassPipeline.viewport(cmd, stack, SIZE, SIZE);
                    ByteBuffer push = stack.malloc(PUSH_BYTES);
                    push.asFloatBuffer().put(0, draw).put(1, draw * 0.5f).put(2, 0.25f)
                            .put(3, draw == 0 ? 1.0f : 0.5f);
                    facePipeline.draw(cmd, stack, null, push, set);
                } finally {
                    vkCmdEndRendering(cmd);
                }
            }
            transition(stack, workImageA, 1,
                    VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
        }
    }

    @Override
    public void copyBlurInput(int iteration) {
        requireCmd();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transition(stack, workImageA, 1,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,
                    VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_READ_BIT);
            transition(stack, workImageB, 1,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT);
            org.lwjgl.vulkan.VkImageCopy.Buffer region = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
            region.get(0).srcSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).dstSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
            region.get(0).extent().set(SIZE, SIZE, 1);
            vkCmdCopyImage(cmd, workImageA, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                    workImageB, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, region);
            transition(stack, workImageB, 1,
                    VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
            transition(stack, workImageA, 1,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_READ_BIT,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0);
        }
    }

    @Override
    public void drawBlur(int iteration) {
        requireCmd();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long set = blurPipeline.descriptorSet(stack,
                    new FullscreenPassPipeline.Image[]{
                            new FullscreenPassPipeline.Image(workViewB, sampler,
                                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)},
                    0L, 0L, 0);
            beginRendering(stack, workViewA, false);
            try {
                FullscreenPassPipeline.viewport(cmd, stack, SIZE, SIZE);
                ByteBuffer push = stack.malloc(PUSH_BYTES);
                push.asFloatBuffer().put(0, iteration).put(1, 1.0f / SIZE).put(2, 0).put(3, 0);
                blurPipeline.draw(cmd, stack, null, push, set);
            } finally {
                vkCmdEndRendering(cmd);
            }
            transition(stack, workImageA, 1,
                    VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
        }
    }

    @Override
    public void composite() {
        requireCmd();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            transition(stack, compositeImage, 1,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0);
            long set = compositePipeline.descriptorSet(stack,
                    new FullscreenPassPipeline.Image[]{
                            new FullscreenPassPipeline.Image(workViewA, sampler,
                                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)},
                    0L, 0L, 0);
            beginRendering(stack, compositeView, true);
            try {
                FullscreenPassPipeline.viewport(cmd, stack, SIZE, SIZE);
                compositePipeline.draw(cmd, stack, null, null, set);
            } finally {
                vkCmdEndRendering(cmd);
            }
            transition(stack, compositeImage, 1,
                    VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
        }
    }

    @Override
    public void submitFrame() {
        requireCmd();
        VkCommandBuffer finished = cmd;
        cmd = null;
        try {
            context.endCommands(finished);
        } finally {
            frameStack.close();
            frameStack = null;
        }
    }

    // -- resources -----------------------------------------------------------

    private void ensureResources(MemoryStack stack) {
        if (sampler == 0) {
            VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                    .magFilter(org.lwjgl.vulkan.VK10.VK_FILTER_LINEAR)
                    .minFilter(org.lwjgl.vulkan.VK10.VK_FILTER_LINEAR)
                    .mipmapMode(VK_SAMPLER_MIPMAP_MODE_LINEAR)
                    .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                    .maxLod(0.0f);
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateSampler(device, info, null, handle), "panorama sampler");
            sampler = handle.get(0);
        }
        if (faceImage == 0) {
            long[] image = createImage(PanoramaNativeGate.FACE_COUNT,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, stack);
            faceImage = image[0];
            faceMemory = image[1];
            faceArrayView = createView(faceImage, VK_IMAGE_VIEW_TYPE_2D_ARRAY,
                    PanoramaNativeGate.FACE_COUNT, stack);
        }
        if (workImageA == 0) {
            long[] a = createImage(1, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                    | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, stack);
            workImageA = a[0];
            workMemoryA = a[1];
            workViewA = createView(workImageA, VK_IMAGE_VIEW_TYPE_2D, 1, stack);
            long[] b = createImage(1, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                    | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, stack);
            workImageB = b[0];
            workMemoryB = b[1];
            workViewB = createView(workImageB, VK_IMAGE_VIEW_TYPE_2D, 1, stack);
            long[] c = createImage(1, VK_IMAGE_USAGE_SAMPLED_BIT
                    | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT, stack);
            compositeImage = c[0];
            compositeMemory = c[1];
            compositeView = createView(compositeImage, VK_IMAGE_VIEW_TYPE_2D, 1, stack);
        }
        if (facePipeline == null) {
            byte[] vert = SpirvShaders.loadBytes(SpirvShaders.PANORAMA_FULLSCREEN_VERTEX);
            facePipeline = new FullscreenPassPipeline(context, vert,
                    SpirvShaders.loadBytes(SpirvShaders.PANORAMA_FACES_FRAGMENT),
                    1, PUSH_BYTES, false, false, FORMAT, org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED,
                    NO_BLEND, false, false, org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS,
                    VulkanCullState.NONE);
            blurPipeline = new FullscreenPassPipeline(context, vert,
                    SpirvShaders.loadBytes(SpirvShaders.PANORAMA_BLUR_FRAGMENT),
                    1, PUSH_BYTES, false, false, FORMAT, org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED,
                    NO_BLEND, false, false, org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS,
                    VulkanCullState.NONE);
            compositePipeline = new FullscreenPassPipeline(context, vert,
                    SpirvShaders.loadBytes(SpirvShaders.PANORAMA_COMPOSITE_FRAGMENT),
                    1, 0, false, false, FORMAT, org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED,
                    NO_BLEND, false, false, org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS,
                    VulkanCullState.NONE);
        }
    }

    private long[] createImage(int layers, int usage, MemoryStack stack) {
        LongBuffer handle = stack.mallocLong(1);
        VkImageCreateInfo info = VkImageCreateInfo.calloc(stack).sType$Default()
                .imageType(VK_IMAGE_TYPE_2D).format(FORMAT).mipLevels(1).arrayLayers(layers)
                .samples(VK_SAMPLE_COUNT_1_BIT).tiling(VK_IMAGE_TILING_OPTIMAL).usage(usage)
                .sharingMode(VK_SHARING_MODE_EXCLUSIVE).initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
        info.extent().set(SIZE, SIZE, 1);
        check(vkCreateImage(device, info, null, handle), "panorama image");
        long image = handle.get(0);
        VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
        vkGetImageMemoryRequirements(device, image, requirements);
        VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                .allocationSize(requirements.size())
                .memoryTypeIndex(context.memoryTypeIndex(requirements.memoryTypeBits(),
                        VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, "panorama image"));
        check(VulkanContext.allocateMemory(device, allocate, handle, "panoramaSink"),
                "panorama image memory");
        long memory = handle.get(0);
        check(vkBindImageMemory(device, image, memory, 0), "panorama image bind");
        return new long[]{image, memory};
    }

    private long createView(long image, int viewType, int layers, MemoryStack stack) {
        LongBuffer handle = stack.mallocLong(1);
        VkImageViewCreateInfo info = VkImageViewCreateInfo.calloc(stack).sType$Default()
                .image(image).viewType(viewType).format(FORMAT);
        info.subresourceRange().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, layers);
        check(vkCreateImageView(device, info, null, handle), "panorama view");
        return handle.get(0);
    }

    private void uploadFaces(MemoryStack stack) {
        long staging = 0;
        long stagingMemory = 0;
        try {
            LongBuffer handle = stack.mallocLong(1);
            int total = FACE_BYTES * PanoramaNativeGate.FACE_COUNT;
            VkBufferCreateInfo bufferInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(total).usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            check(vkCreateBuffer(device, bufferInfo, null, handle), "panorama staging buffer");
            staging = handle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, staging, requirements);
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(context.memoryTypeIndex(requirements.memoryTypeBits(),
                            VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                            "panorama staging"));
            check(VulkanContext.allocateMemory(device, allocate, handle, "panoramaSink"),
                    "panorama staging memory");
            stagingMemory = handle.get(0);
            check(vkBindBufferMemory(device, staging, stagingMemory, 0), "panorama staging bind");
            org.lwjgl.PointerBuffer data = stack.mallocPointer(1);
            check(vkMapMemory(device, stagingMemory, 0, total, 0, data), "panorama staging map");
            ByteBuffer mapped = org.lwjgl.system.MemoryUtil.memByteBuffer(data.get(0), total);
            for (int face = 0; face < PanoramaNativeGate.FACE_COUNT; face++) {
                int[] argb = faces.faceArgb(face);
                if (argb == null || argb.length != SIZE * SIZE) {
                    throw new IllegalStateException("face " + face + " pixels missing or wrong size");
                }
                ByteBuffer faceBuffer = mapped.slice();
                faceBuffer.position(face * FACE_BYTES);
                for (int px : argb) {
                    faceBuffer.put((byte) (px >> 16));
                    faceBuffer.put((byte) (px >> 8));
                    faceBuffer.put((byte) px);
                    faceBuffer.put((byte) (px >>> 24));
                }
            }
            vkUnmapMemory(device, stagingMemory);
            transition(stack, faceImage, PanoramaNativeGate.FACE_COUNT,
                    VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, 0,
                    VK_PIPELINE_STAGE_2_TRANSFER_BIT, VK_ACCESS_2_TRANSFER_WRITE_BIT);
            VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(PanoramaNativeGate.FACE_COUNT, stack);
            for (int face = 0; face < PanoramaNativeGate.FACE_COUNT; face++) {
                regions.get(face).bufferOffset((long) face * FACE_BYTES)
                        .bufferRowLength(0).bufferImageHeight(0);
                regions.get(face).imageSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, face, 1);
                regions.get(face).imageExtent().set(SIZE, SIZE, 1);
            }
            vkCmdCopyBufferToImage(cmd, staging, faceImage, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            uploadedGeneration = faces.generation();
            // Staging is freed by the retire queue after the submit completes:
            // endCommands waits on its fence, so by the next beginFrame this is idle.
            long s = staging;
            long sm = stagingMemory;
            context.facet$retireCleanup("panorama staging", () -> {
                vkDestroyBuffer(device, s, null);
                VulkanContext.freeMemory(device, sm);
            });
            staging = 0;
            stagingMemory = 0;
        } finally {
            if (staging != 0) {
                vkDestroyBuffer(device, staging, null);
            }
            if (stagingMemory != 0) {
                VulkanContext.freeMemory(device, stagingMemory);
            }
        }
    }

    private void beginRendering(MemoryStack stack, long view, boolean clear) {
        VkRenderingAttachmentInfo.Buffer attachment = VkRenderingAttachmentInfo.calloc(1, stack);
        attachment.get(0).sType$Default().imageView(view)
                .imageLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                .loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        VkRenderingInfo rendering = VkRenderingInfo.calloc(stack).sType$Default()
                .layerCount(1).pColorAttachments(attachment);
        rendering.renderArea().offset().set(0, 0);
        rendering.renderArea().extent().set(SIZE, SIZE);
        vkCmdBeginRendering(cmd, rendering);
    }

    /** Multi-layer-capable barrier (FullscreenPassPipeline.transition pins layerCount 1). */
    private void transition(MemoryStack stack, long image, int layers, int oldLayout, int newLayout,
                            long srcStage, long srcAccess, long dstStage, long dstAccess) {
        VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(1, stack);
        barriers.get(0).sType$Default().image(image).oldLayout(oldLayout).newLayout(newLayout)
                .srcStageMask(srcStage).srcAccessMask(srcAccess)
                .dstStageMask(dstStage).dstAccessMask(dstAccess)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED);
        barriers.get(0).subresourceRange().aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                .levelCount(1).layerCount(layers);
        BackendCallCounters.noteBarrier();
        vkCmdPipelineBarrier2(cmd, org.lwjgl.vulkan.VkDependencyInfo.calloc(stack).sType$Default()
                .pImageMemoryBarriers(barriers));
    }

    private void requireCmd() {
        if (cmd == null) {
            throw new IllegalStateException("panorama sink step outside beginFrame/submitFrame");
        }
    }

    private static void check(int result, String what) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(what + " failed with Vulkan result " + result);
        }
    }

    /** Destroys device objects; call only when the device is idle. */
    public void close() {
        if (facePipeline != null) {
            facePipeline.delete();
            blurPipeline.delete();
            compositePipeline.delete();
            facePipeline = null;
        }
        if (sampler != 0) {
            vkDestroySampler(device, sampler, null);
            sampler = 0;
        }
        if (faceArrayView != 0) {
            vkDestroyImageView(device, faceArrayView, null);
            faceArrayView = 0;
        }
        if (workViewA != 0) {
            vkDestroyImageView(device, workViewA, null);
            workViewA = 0;
        }
        if (workViewB != 0) {
            vkDestroyImageView(device, workViewB, null);
            workViewB = 0;
        }
        if (compositeView != 0) {
            vkDestroyImageView(device, compositeView, null);
            compositeView = 0;
        }
        if (faceImage != 0) {
            vkDestroyImage(device, faceImage, null);
            VulkanContext.freeMemory(device, faceMemory);
            faceImage = 0;
        }
        if (workImageA != 0) {
            vkDestroyImage(device, workImageA, null);
            VulkanContext.freeMemory(device, workMemoryA);
            workImageA = 0;
        }
        if (workImageB != 0) {
            vkDestroyImage(device, workImageB, null);
            VulkanContext.freeMemory(device, workMemoryB);
            workImageB = 0;
        }
        if (compositeImage != 0) {
            vkDestroyImage(device, compositeImage, null);
            VulkanContext.freeMemory(device, compositeMemory);
            compositeImage = 0;
        }
    }
}
