package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.soutalab.facet.vulkan.hud.HudCacheTarget;
import org.soutalab.facet.vulkan.hud.HudGroupClass;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK;
import static org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS;
import static org.lwjgl.vulkan.VK10.VK_FILTER_LINEAR;
import static org.lwjgl.vulkan.VK10.VK_FILTER_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_LINEAR;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkCreateSampler;
import static org.lwjgl.vulkan.VK10.vkDestroySampler;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ATTACHMENT_LOAD_OP_LOAD;
import static org.lwjgl.vulkan.VK13.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.vkCmdBeginRendering;
import static org.lwjgl.vulkan.VK13.vkCmdEndRendering;

/**
 * Premultiplied-over fullscreen composite pass for {@link HudCacheTarget} (Neon ruling §2.2.1):
 * composites the cache's completed front face onto the frame image with
 * {@code (ONE, ONE_MINUS_SRC_ALPHA)} blending and depth off.
 * <p>
 * Reuses the bundled {@code post_blit.vert} / {@code post_blit.frag} SPIR-V modules and
 * {@link FullscreenPassPipeline} (+1 pipeline, well within the K5 ≤ 64 budget). Resources are
 * created lazily on first composite, so sessions with {@code useHudCache = false} pay 0 pipelines
 * and 0 samplers.
 * <p>
 * Sampler choice is per source shape, not per pass: the HUD cache front face is allocated at
 * the frame's own size, so its composite is a 1:1 texel-exact copy and NEAREST is the correct
 * (and cheapest) filter there. The native panorama composite image is 256x256
 * ({@code NativePanoramaPlan.FACE_SIZE}) and this pass upscales it to the presented size; the
 * capture path it replaces draws the panorama at presented resolution, so sampling the
 * upscale with NEAREST is the one stage of the native path that does not match the reference
 * presentation (#1178: the q-1658 acceptance leg measured the native presented frame
 * 95.38/96.01/93.04 against the 101.4/103.7/100.3 band while the capture arm stayed in band,
 * with every sink-internal stage already sampling LINEAR). The source-explicit overload
 * therefore uses a LINEAR sampler; the cache overload keeps NEAREST.
 */
final class HudCacheCompositePass {

    /** Push constant layout of {@code post_blit.vert} / {@code post_blit.frag}: 28 floats = 112 B. */
    static final int PUSH_BYTES = 112;

    /** Premultiplied-over blend state: {@code ONE, ONE_MINUS_SRC_ALPHA} on RGB and alpha. */
    static final VulkanColorBlendState PREMULTIPLIED_OVER = VulkanColorBlendState.of(
            true,
            HudGroupClass.COMPOSITE_SRC_FACTOR,
            HudGroupClass.COMPOSITE_DST_FACTOR,
            HudGroupClass.COMPOSITE_SRC_FACTOR,
            HudGroupClass.COMPOSITE_DST_FACTOR,
            org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD,
            org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD,
            VulkanColorBlendState.allChannels());

    private final VulkanContext context;
    private FullscreenPassPipeline pipeline;
    private int pipelineFormat;
    private long sampler;
    private long scaledSampler;
    private boolean scaledCompositeLogged;

    HudCacheCompositePass(VulkanContext context) {
        this.context = context;
    }

    /** Mag/min filter for a composite source: NEAREST only for the 1:1 HUD cache copy. */
    static int compositeFilter(boolean scaledSource) {
        return scaledSource ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
    }

    /** Mipmap mode paired with {@link #compositeFilter(boolean)}. */
    static int compositeMipmapMode(boolean scaledSource) {
        return scaledSource ? VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST;
    }

    /**
     * Records the front-face transition (when needed — 0 barriers on HIT frames where the front
     * face is already in {@code SHADER_READ_ONLY_OPTIMAL}) and the single fullscreen quad draw
     * into {@code dstColorView}.
     */
    boolean record(VkCommandBuffer cmd, MemoryStack stack, HudCacheTarget hudTarget, int frontFace,
                   long dstColorView, int dstColorFormat, int width, int height,
                   boolean dstDisplayOrder) {
        if (hudTarget == null || !hudTarget.allocated()) {
            return false;
        }
        return recordInto(cmd, stack, hudTarget.faceImage(frontFace), hudTarget.faceView(frontFace),
                hudTarget.faceLayout(frontFace),
                layout -> hudTarget.noteFaceLayout(frontFace, layout),
                dstColorView, dstColorFormat, width, height, dstDisplayOrder, false);
    }

    /**
     * Source-explicit form for producers that own their image outside a
     * {@link HudCacheTarget} (the native panorama sink, #1609 step 3): the
     * caller states the source's current layout; a transition, when needed,
     * is recorded but no layout bookkeeping is written back.
     */
    boolean record(VkCommandBuffer cmd, MemoryStack stack, long srcImage, long srcView, int srcLayout,
                   long dstColorView, int dstColorFormat, int width, int height,
                   boolean dstDisplayOrder) {
        return recordInto(cmd, stack, srcImage, srcView, srcLayout, null,
                dstColorView, dstColorFormat, width, height, dstDisplayOrder, true);
    }

    private boolean recordInto(VkCommandBuffer cmd, MemoryStack stack, long srcImage, long srcView,
                               int currentLayout, java.util.function.IntConsumer layoutNote,
                               long dstColorView, int dstColorFormat, int width, int height,
                               boolean dstDisplayOrder, boolean scaledSource) {
        if (dstColorView == 0L || width <= 0 || height <= 0) {
            return false;
        }
        if (srcImage == 0L || srcView == 0L || currentLayout == VK_IMAGE_LAYOUT_UNDEFINED) {
            return false;
        }

        ensureResources(stack, dstColorFormat, scaledSource);
        if (scaledSource && !this.scaledCompositeLogged) {
            this.scaledCompositeLogged = true;
            System.out.println("[Facet] FACET_PANORAMA_COMPOSITE sampler=LINEAR"
                    + " dst=" + width + "x" + height + " dstDisplayOrder=" + dstDisplayOrder);
        }

        if (currentLayout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            FullscreenPassPipeline.transition(cmd, stack, srcImage, VK_IMAGE_ASPECT_COLOR_BIT,
                    currentLayout, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    FullscreenPassPipeline.hudCacheSrcStage(currentLayout),
                    FullscreenPassPipeline.hudCacheSrcAccess(currentLayout),
                    VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, VK_ACCESS_2_SHADER_SAMPLED_READ_BIT);
            if (layoutNote != null) {
                layoutNote.accept(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        }

        FullscreenPassPipeline.Image[] images = new FullscreenPassPipeline.Image[] {
                new FullscreenPassPipeline.Image(srcView,
                        scaledSource ? this.scaledSampler : this.sampler,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
        };
        long descriptorSet = this.pipeline.descriptorSet(stack, images, 0L, 0L, 0);

        VkRenderingAttachmentInfo.Buffer colorAttachment = VkRenderingAttachmentInfo.calloc(1, stack);
        colorAttachment.get(0).sType$Default()
                .imageView(dstColorView)
                .imageLayout(VulkanTerrainPipeline.COLOR_ATTACHMENT_LAYOUT)
                .loadOp(VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
        VkRenderingInfo rendering = VkRenderingInfo.calloc(stack)
                .sType$Default()
                .layerCount(1)
                .pColorAttachments(colorAttachment);
        rendering.renderArea().offset().set(0, 0);
        rendering.renderArea().extent().set(width, height);

        ByteBuffer push = stack.malloc(4, PUSH_BYTES);
        writeIdentityPush(push.asFloatBuffer(), dstDisplayOrder);

        BackendCallCounters.noteFboSwitch();
        vkCmdBeginRendering(cmd, rendering);
        try {
            FullscreenPassPipeline.viewport(cmd, stack, width, height);
            this.pipeline.draw(cmd, stack, null, push, descriptorSet);
        } finally {
            vkCmdEndRendering(cmd);
        }
        return true;
    }

    /**
     * Fills the 112-byte {@code post_blit} push constant block so the 4-vertex strip covers the
     * full viewport with 1:1 unflipped UVs and unit {@code ColorModulate}.
     * <p>
     * {@code post_blit.vert} emits {@code pos} in {@code [0,1]x[0,1]} with {@code texCoord = (pos.x, 1 - pos.y)}.
     * Mapping {@code x_ndc = 2*pos.x - 1} and {@code y_ndc = 1 - 2*pos.y} aligns {@code texCoord=(0,0)}
     * with Vulkan NDC {@code (-1,-1)} (row 0, left) and {@code texCoord=(1,1)} with {@code (+1,+1)}.
     * The front face is owned and always GL order (row 0 = picture bottom), so that mapping is
     * the identity exactly when the destination is also GL order. A borrowed present image is
     * display order (row 0 = picture top, P21): the same push lands the picture mirrored -
     * measured as the hotbar upside down at the screen top on item 18 (q-1134), while elements
     * drawn live through the DirectGl sink stayed correct. For a display-order destination the
     * Y mapping flips to {@code y_ndc = 2*pos.y - 1}, so its top row samples
     * {@code texCoord.y = 1} (the front face's picture top).
     */
    static void writeIdentityPush(FloatBuffer out, boolean dstDisplayOrder) {
        // ProjMat (column-major mat4, 16 floats @0..63)
        out.put(0, 2.0f);  out.put(1, 0.0f);  out.put(2, 0.0f); out.put(3, 0.0f);
        out.put(4, 0.0f);  out.put(5, dstDisplayOrder ? 2.0f : -2.0f); out.put(6, 0.0f); out.put(7, 0.0f);
        out.put(8, 0.0f);  out.put(9, 0.0f);  out.put(10, 1.0f); out.put(11, 0.0f);
        out.put(12, -1.0f); out.put(13, dstDisplayOrder ? -1.0f : 1.0f); out.put(14, 0.0f); out.put(15, 1.0f);
        // InSize @64, OutSize @72, Time @80, padding @84..95
        out.put(16, 1.0f); out.put(17, 1.0f);
        out.put(18, 1.0f); out.put(19, 1.0f);
        out.put(20, 0.0f); out.put(21, 0.0f); out.put(22, 0.0f); out.put(23, 0.0f);
        // ColorModulate @96..111
        out.put(24, 1.0f); out.put(25, 1.0f); out.put(26, 1.0f); out.put(27, 1.0f);
    }

    private static long createSampler(VkDevice device, MemoryStack stack, boolean scaledSource) {
        VkSamplerCreateInfo info = VkSamplerCreateInfo.calloc(stack).sType$Default()
                .magFilter(compositeFilter(scaledSource))
                .minFilter(compositeFilter(scaledSource))
                .mipmapMode(compositeMipmapMode(scaledSource))
                .addressModeU(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeV(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .addressModeW(VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE)
                .borderColor(VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK)
                .maxLod(0.0f);
        LongBuffer handle = stack.mallocLong(1);
        int result = vkCreateSampler(device, info, null, handle);
        if (result != VK_SUCCESS) {
            throw new IllegalStateException("vkCreateSampler(HUD cache composite) failed with " + result);
        }
        return handle.get(0);
    }

    private void ensureResources(MemoryStack stack, int colorFormat, boolean scaledSource) {
        VkDevice device = this.context.device();
        if (this.sampler == 0L) {
            this.sampler = createSampler(device, stack, false);
        }
        if (scaledSource && this.scaledSampler == 0L) {
            this.scaledSampler = createSampler(device, stack, true);
        }
        if (this.pipeline == null || this.pipelineFormat != colorFormat) {
            if (this.pipeline != null) {
                this.pipeline.delete();
                this.pipeline = null;
            }
            byte[] vert = SpirvShaders.loadBytes("post_blit.vert");
            byte[] frag = SpirvShaders.loadBytes("post_blit.frag");
            this.pipeline = new FullscreenPassPipeline(
                    this.context, vert, frag,
                    1, PUSH_BYTES, false, false,
                    colorFormat, VK_FORMAT_UNDEFINED,
                    PREMULTIPLIED_OVER,
                    false, false, VK_COMPARE_OP_ALWAYS,
                    VulkanCullState.NONE);
            this.pipelineFormat = colorFormat;
        }
    }

    void destroyIdle() {
        if (this.pipeline != null) {
            this.pipeline.destroyIdle();
            this.pipeline = null;
            this.pipelineFormat = 0;
        }
        if (this.sampler != 0L) {
            vkDestroySampler(this.context.device(), this.sampler, null);
            this.sampler = 0L;
        }
        if (this.scaledSampler != 0L) {
            vkDestroySampler(this.context.device(), this.scaledSampler, null);
            this.scaledSampler = 0L;
        }
        this.scaledCompositeLogged = false;
    }
}
