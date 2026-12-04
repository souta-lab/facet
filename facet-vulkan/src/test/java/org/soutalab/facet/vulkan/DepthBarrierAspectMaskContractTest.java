package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression pin for VUID-VkImageMemoryBarrier-image-03320 (q-facet-v040-0131): depth layout
 * transitions over stencil-bearing depth targets (such as D32_SFLOAT_S8_UINT on RX 6400 / RADV)
 * must include both depth and stencil aspects via {@link GllessFrameTarget#facet$depthAspectMask}.
 */
final class DepthBarrierAspectMaskContractTest {

    @Test
    void maskedClearBarriersInGllessFrameTargetUseDepthAspectMask() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
        assertFalse(source.contains("depthBarrier.subresourceRange().set(VK_IMAGE_ASPECT_DEPTH_BIT"),
                "GllessFrameTarget must use depthAspectMask() for every depthBarrier, never bare VK_IMAGE_ASPECT_DEPTH_BIT");
    }

    @Test
    void copyReadSideDepthCopyBarriersUseFormatDepthAspectMask() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java"));
        assertFalse(source.contains(".subresourceRange().set(org.lwjgl.vulkan.VK10.VK_IMAGE_ASPECT_DEPTH_BIT"),
                "CopyReadSide depth copy barriers must use facet$depthAspectMask");
        assertTrue(source.contains("GllessFrameTarget.facet$depthAspectMask("),
                "CopyReadSide must derive depth barrier aspect mask from VulkanDepthFormat");
    }

    @Test
    void shareExternalDepthUsesFormatDepthAspectMask() throws Exception {
        String source = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java"));
        int start = source.indexOf("public static VulkanGlTexture shareExternalDepth(");
        assertTrue(start >= 0);
        int end = source.indexOf("}", start);
        String body = source.substring(start, end);
        assertTrue(body.contains("GllessFrameTarget.facet$depthAspectMask("),
                "shareExternalDepth must pass stencil-aware depth aspect mask for foreign depth barriers");
        assertFalse(body.contains("VK_IMAGE_ASPECT_DEPTH_BIT"),
                "shareExternalDepth must not hardcode VK_IMAGE_ASPECT_DEPTH_BIT");
    }
}
