package org.soutalab.facet.vulkan.hal;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;

import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.vulkan.BackendCallCounters;
import org.soutalab.facet.vulkan.VulkanDepthFormat;

import java.nio.IntBuffer;

import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_CLEAR;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_LOAD_OP_LOAD;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE;
import static org.lwjgl.vulkan.VK10.VK_ATTACHMENT_STORE_OP_STORE;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;

/**
 * The thin Vulkan 1.3 dynamic-rendering surface the frame executor and the pack executor record
 * through (design section 2.2/2.4): {@code vkCmdBeginRendering} / {@code vkCmdEndRendering} built
 * from the core contract's {@link ActiveRenderTargets}, and the {@code synchronization2} memory
 * barrier built from a plan's precomputed {@link PackExecutionPlan.BarrierSpec}. There are no
 * render-pass or framebuffer objects anywhere in this HAL - this class is where that shows.
 * <p>
 * Clear values are the caller's: {@code clearColors} runs parallel to the target's colour
 * attachments (a null entry, or a short list, means that attachment is not cleared even when its
 * load op says CLEAR - the caller owns that consistency), and the depth/stencil clear applies
 * when the target has a depth attachment.
 */
public final class VulkanDynamicRendering {

    private VulkanDynamicRendering() {
    }

    public static void beginRendering(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets targets,
                                      float[][] clearColors, float clearDepth, int clearStencil) {
        beginRendering(cmd, stack, targets, clearColors, clearDepth, clearStencil,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL, false);
    }

    public static void beginRendering(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets targets,
                                      float[][] clearColors, float clearDepth, int clearStencil,
                                      int colorLayout, int depthLayout, boolean stencilAttached) {
        beginRendering(cmd, stack, targets, clearColors, clearDepth, clearStencil,
                colorLayout, depthLayout, stencilAttached, false);
    }

    public static void beginRendering(VkCommandBuffer cmd, MemoryStack stack, ActiveRenderTargets targets,
                                      float[][] clearColors, float clearDepth, int clearStencil,
                                      int colorLayout, int depthLayout, boolean stencilAttached,
                                      boolean secondaryContents) {
        VkRenderingAttachmentInfo.Buffer colourInfos = null;
        if (!targets.colorAttachments().isEmpty()) {
            colourInfos = VkRenderingAttachmentInfo.calloc(targets.colorAttachments().size(), stack);
            for (int i = 0; i < targets.colorAttachments().size(); i++) {
                ActiveRenderTargets.RenderTargetView view = targets.colorAttachments().get(i);
                VkRenderingAttachmentInfo info = colourInfos.get(i).sType$Default()
                        .imageView(view.imageViewHandle())
                        .imageLayout(colorLayout)
                        .loadOp(loadOp(view.loadOp()))
                        .storeOp(storeOp(view.storeOp()));
                if (view.loadOp() == ActiveRenderTargets.LoadOp.CLEAR
                        && clearColors != null && i < clearColors.length && clearColors[i] != null) {
                    VkClearValue clear = info.clearValue();
                    clear.color().float32(stack.floats(clearColors[i][0], clearColors[i][1],
                            clearColors[i][2], clearColors[i][3]));
                }
            }
        }
        VkRenderingInfo rendering = VkRenderingInfo.calloc(stack).sType$Default()
                .flags(secondaryContents ? VK13.VK_RENDERING_CONTENTS_SECONDARY_COMMAND_BUFFERS_BIT : 0)
                .renderArea(org.lwjgl.vulkan.VkRect2D.calloc(stack)
                        .offset(org.lwjgl.vulkan.VkOffset2D.calloc(stack).set(0, 0))
                        .extent(org.lwjgl.vulkan.VkExtent2D.calloc(stack)
                                .set(targets.width(), targets.height())))
                .layerCount(1)
                .pColorAttachments(colourInfos);
        if (targets.depthAttachment() != null) {
            ActiveRenderTargets.RenderTargetView depth = targets.depthAttachment();
            VkRenderingAttachmentInfo depthInfo = VkRenderingAttachmentInfo.calloc(stack).sType$Default()
                    .imageView(depth.imageViewHandle())
                    .imageLayout(depthLayout)
                    .loadOp(loadOp(depth.loadOp()))
                    .storeOp(storeOp(depth.storeOp()));
            if (depth.loadOp() == ActiveRenderTargets.LoadOp.CLEAR) {
                depthInfo.clearValue().depthStencil().set(clearDepth, clearStencil);
            }
            rendering.pDepthAttachment(depthInfo);
            if (stencilAttached) {
                rendering.pStencilAttachment(depthInfo);
            }
        }
        VK13.vkCmdBeginRendering(cmd, rendering);
    }

    public static VkPipelineRenderingCreateInfo pipelineRenderingInfo(MemoryStack stack, int colorFormat,
                                                                       int colorCount, int depthFormat) {
        int[] colorFormats = new int[colorCount];
        java.util.Arrays.fill(colorFormats, colorFormat);
        return pipelineRenderingInfo(stack, colorFormats, depthFormat,
                VulkanDepthFormat.hasStencil(depthFormat) ? depthFormat : VK_FORMAT_UNDEFINED);
    }

    /** The per-attachment-format form, for targets whose colour attachments differ (MRT). */
    public static VkPipelineRenderingCreateInfo pipelineRenderingInfo(MemoryStack stack, int[] colorFormats,
                                                                       int depthFormat, int stencilFormat) {
        IntBuffer formats = stack.mallocInt(colorFormats.length);
        for (int i = 0; i < colorFormats.length; i++) {
            formats.put(i, colorFormats[i]);
        }
        return VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
                .colorAttachmentCount(colorFormats.length)
                .pColorAttachmentFormats(formats)
                .depthAttachmentFormat(depthFormat)
                .stencilAttachmentFormat(stencilFormat);
    }

    public static void endRendering(VkCommandBuffer cmd) {
        VK13.vkCmdEndRendering(cmd);
    }

    /**
     * A global memory barrier from a plan's precomputed spec ({@code vkCmdPipelineBarrier2}):
     * the deferred/composite chain's edges are memory dependencies only - image layout transitions
     * ride on the attachment declarations of the passes themselves.
     */
    public static void pipelineBarrier2Memory(VkCommandBuffer cmd, MemoryStack stack,
                                              PackExecutionPlan.BarrierSpec spec) {
        VkMemoryBarrier2.Buffer barriers = VkMemoryBarrier2.calloc(1, stack);
        barriers.get(0).sType$Default()
                .srcStageMask(spec.srcStageMask())
                .srcAccessMask(spec.srcAccessMask())
                .dstStageMask(spec.dstStageMask())
                .dstAccessMask(spec.dstAccessMask());
        VkDependencyInfo dependency = VkDependencyInfo.calloc(stack).sType$Default()
                .pMemoryBarriers(barriers);
        BackendCallCounters.noteBarrier();
        VK13.vkCmdPipelineBarrier2(cmd, dependency);
    }

    private static int loadOp(ActiveRenderTargets.LoadOp op) {
        return switch (op) {
            case LOAD -> VK_ATTACHMENT_LOAD_OP_LOAD;
            case CLEAR -> VK_ATTACHMENT_LOAD_OP_CLEAR;
            case DONT_CARE -> VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        };
    }

    private static int storeOp(ActiveRenderTargets.StoreOp op) {
        return switch (op) {
            case STORE -> VK_ATTACHMENT_STORE_OP_STORE;
            case DONT_CARE -> VK_ATTACHMENT_STORE_OP_DONT_CARE;
            case NONE -> VK13.VK_ATTACHMENT_STORE_OP_NONE;
        };
    }
}
