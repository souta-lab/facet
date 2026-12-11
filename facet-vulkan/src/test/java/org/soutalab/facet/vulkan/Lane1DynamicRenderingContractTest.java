package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract pin for Dynamic Rendering migration Slice 1:
 * <ul>
 *   <li>{@link VulkanContext} fails closed at logical device creation if Vulkan 1.3
 *       {@code dynamicRendering} is not supported.</li>
 *   <li>{@link VulkanBackendAdapter} records Lane 1 terrain layers through
 *       {@code VulkanDynamicRendering.beginRendering} / {@code endRendering} rather than
 *       {@code vkCmdBeginRenderPass} / {@code vkCmdEndRenderPass}.</li>
 *   <li>{@link org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend} builds its graphics
 *       pipelines against {@code VkPipelineRenderingCreateInfo} keyed by attachment formats
 *       (with stencil format synced via {@link VulkanDepthFormat#hasStencil(int)}) instead of a
 *       {@code VkRenderPass} handle.</li>
 * </ul>
 */
class Lane1DynamicRenderingContractTest {

    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct).replace("\r\n", "\n");
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule).replace("\r\n", "\n");
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    @DisplayName("VulkanBackendAdapter Lane 1 terrain pass uses VulkanDynamicRendering with no legacy render pass calls")
    void adapterUsesDynamicRenderingForLane1() throws IOException {
        String source = read(ADAPTER);
        assertFalse(source.contains("vkCmdBeginRenderPass("),
                "VulkanBackendAdapter must not call vkCmdBeginRenderPass");
        assertFalse(source.contains("vkCmdEndRenderPass("),
                "VulkanBackendAdapter must not call vkCmdEndRenderPass");
        assertTrue(source.contains("VulkanDynamicRendering.beginRendering("),
                "Lane 1 terrain pass must open via VulkanDynamicRendering.beginRendering");
        assertTrue(source.contains("VulkanDynamicRendering.endRendering("),
                "Lane 1 terrain pass must close via VulkanDynamicRendering.endRendering");
        assertTrue(source.contains("VulkanDepthFormat.hasStencil(depthFormat)"),
                "Lane 1 dynamic rendering must pass stencil attachment presence from VulkanDepthFormat.hasStencil");
    }

    @Test
    @DisplayName("Lane1TerrainFrontend pipelines use VkPipelineRenderingCreateInfo keyed by attachment formats")
    void frontendPipelinesUsePipelineRenderingCreateInfo() throws IOException {
        String source = read(FRONTEND);
        assertTrue(source.contains("private record PipelineKey(int colorFormat, int depthFormat, int kindOrdinal, boolean general,"),
                "Lane 1 pipeline cache must key on (colorFormat, depthFormat, kindOrdinal, general, ...)");
        assertTrue(source.contains("VkPipelineRenderingCreateInfo"),
                "Lane 1 pipelines must declare attachment formats via VkPipelineRenderingCreateInfo");
        assertTrue(source.contains(".pNext(rendering.address())"),
                "VkPipelineRenderingCreateInfo must be chained on VkGraphicsPipelineCreateInfo.pNext");
        assertTrue(source.contains("VulkanDepthFormat.hasStencil(depthFormat)"),
                "Lane 1 pipeline stencilAttachmentFormat must follow VulkanDepthFormat.hasStencil");
        assertFalse(source.contains(".renderPass("),
                "Lane 1 pipelines must not bind a legacy VkRenderPass");
    }

    @Test
    @DisplayName("hasStencil is true exactly for the three S8 depth formats")
    void stencilPresenceFollowsTheFormat() {
        assertTrue(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT));
        assertTrue(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT));
        assertTrue(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM_S8_UINT));
        assertFalse(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT),
                "depth-only D32 carries no stencil plane");
        assertFalse(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_X8_D24_UNORM_PACK32),
                "X8 padding is not a stencil aspect");
        assertFalse(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM));
        assertFalse(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED));
        assertFalse(VulkanDepthFormat.hasStencil(
                org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM),
                "a colour format is never a stencil format");
    }

    @Test
    @DisplayName("the candidate walk probes lazily in preference order and stops at the first usable")
    void candidateWalkIsLazyAndOrdered() {
        List<Integer> probed = new ArrayList<>();
        int index = VulkanDepthFormat.firstUsableIndex(format -> {
            probed.add(format);
            return format == org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM_S8_UINT;
        });
        assertEquals(2, index);
        assertEquals(List.of(org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT_S8_UINT,
                        org.lwjgl.vulkan.VK10.VK_FORMAT_D24_UNORM_S8_UINT,
                        org.lwjgl.vulkan.VK10.VK_FORMAT_D16_UNORM_S8_UINT), probed,
                "candidates are probed in preference order, never past the first acceptance");
        assertEquals(0, VulkanDepthFormat.firstUsableIndex(format -> true),
                "the most preferred candidate wins when usable");
        assertEquals(-1, VulkanDepthFormat.firstUsableIndex(format -> false),
                "no usable candidate is reported, not guessed");
    }

    @Test
    @DisplayName("VulkanContext fails closed if dynamicRendering is unsupported on the selected device")
    void contextRequiresDynamicRendering() throws IOException {
        String source = read(CONTEXT);
        assertTrue(source.contains("if (!this.dynamicRenderingSupported)"),
                "VulkanContext must enforce a fail-closed dynamicRendering guard at device creation");
    }
}
