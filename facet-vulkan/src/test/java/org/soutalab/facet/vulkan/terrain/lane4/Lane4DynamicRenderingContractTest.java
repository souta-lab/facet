package org.soutalab.facet.vulkan.terrain.lane4;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lane4 Option A records inside the caller's dynamic-rendering scope: its
 * pipelines derive from colour/depth format, blend mode and depth convention
 * (never a render pass), and the backend records it in the pack-off solid
 * scope after the sky flush.
 *
 * <p>Execution conversion (issue #451): the depth-convention seats
 * ({@link Lane4LodFrontend#farClearDepth} / {@link Lane4LodFrontend#lodDepthCompareOp}),
 * the pipeline-key identity and the dynamic-rendering info struct are executed
 * directly. The recording order inside the backend and the pre-pass is a
 * device-bound seat, so those halves stay documented structural pins.
 */
class Lane4DynamicRenderingContractTest {
    private static final String VULKAN_SOURCES =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

    @Test
    void farClearDepthMatchesTheDepthConvention() {
        assertEquals(0.0f, Lane4LodFrontend.farClearDepth(true),
                "reversed (zero-to-one) depth clears to the far value 0");
        assertEquals(1.0f, Lane4LodFrontend.farClearDepth(false),
                "forward depth clears to the far value 1");
    }

    @Test
    void depthCompareOpIsTheTwinOfTheClearDepth() {
        assertEquals(VK10.VK_COMPARE_OP_GREATER_OR_EQUAL,
                Lane4LodFrontend.lodDepthCompareOp(true),
                "reversed depth keeps fragments at or above the cleared far value");
        assertEquals(VK10.VK_COMPARE_OP_LESS_OR_EQUAL,
                Lane4LodFrontend.lodDepthCompareOp(false),
                "forward depth keeps fragments at or below the cleared far value");
    }

    @Test
    void pipelineKeySeparatesEveryComponent() throws Exception {
        Class<?> keyType = Class.forName(
                "org.soutalab.facet.vulkan.terrain.lane4.Lane4LodFrontend$VanillaPipelineKey");
        Constructor<?> ctor = keyType.getDeclaredConstructor(
                int.class, int.class, boolean.class, boolean.class);
        ctor.setAccessible(true);
        Object base = ctor.newInstance(44, 126, false, true);
        assertEquals(base, ctor.newInstance(44, 126, false, true),
                "identical colour/depth/blend/convention share one pipeline");
        assertEquals(base.hashCode(), ctor.newInstance(44, 126, false, true).hashCode());
        assertNotEquals(base, ctor.newInstance(43, 126, false, true),
                "a different colour format is a different pipeline");
        assertNotEquals(base, ctor.newInstance(44, 125, false, true),
                "a different depth format is a different pipeline");
        assertNotEquals(base, ctor.newInstance(44, 126, true, true),
                "translucent blend is a different pipeline");
        assertNotEquals(base, ctor.newInstance(44, 126, false, false),
                "the depth convention is part of the pipeline identity");
    }

    @Test
    void renderingInfoCarriesTheTargetFormats() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkPipelineRenderingCreateInfo info = VulkanDynamicRendering.pipelineRenderingInfo(
                    stack, VK10.VK_FORMAT_B8G8R8A8_SRGB, 1, VK10.VK_FORMAT_D32_SFLOAT);
            assertEquals(1, info.colorAttachmentCount());
            assertEquals(VK10.VK_FORMAT_B8G8R8A8_SRGB, info.pColorAttachmentFormats().get(0));
            assertEquals(VK10.VK_FORMAT_D32_SFLOAT, info.depthAttachmentFormat());
            assertEquals(VK10.VK_FORMAT_UNDEFINED, info.stencilAttachmentFormat(),
                    "a stencil-less depth format declares no stencil attachment");
        }
    }

    @Test
    void optionAPipelinesDeriveFromColorDepthAndBlendMode() throws IOException {
        String source = readSource("terrain/lane4/Lane4LodFrontend.java");
        assertFalse(source.contains("long renderPass"));
        assertFalse(source.contains(".renderPass("));
        assertTrue(source.contains("new VanillaPipelineKey(colorFormat, depthFormat, translucent, zeroToOne)"));
        assertTrue(source.contains("createGraphicsPipeline(k.colorFormat(), k.depthFormat(), "
                + "fragVanillaModule, k.translucent(),"));
        assertTrue(source.contains("false, lodDepthCompareOp(k.reversedDepth())"));
        assertTrue(source.contains("VulkanDynamicRendering.pipelineRenderingInfo(stack, colorFormat, 1, depthFormat)"));
        assertTrue(source.contains(".pNext(rendering.address())"));

        String optionA = source.substring(source.indexOf("public boolean recordOptionAPrePass("),
                source.indexOf("public void recordPackComposePass("));
        int opaque = optionA.indexOf("vanillaPipelineFor(colorTargetFormat, depthTargetFormat, false, zeroToOne)");
        int translucent = optionA.indexOf("vanillaPipelineFor(colorTargetFormat, depthTargetFormat, true, zeroToOne)");
        int clear = optionA.indexOf("vkCmdClearAttachments(cmd, clearAtt, clearRect)");
        assertTrue(opaque >= 0 && opaque < translucent && translucent < clear);
        assertTrue(optionA.contains("clearAtt.aspectMask(VK10.VK_IMAGE_ASPECT_DEPTH_BIT)"));
        assertTrue(optionA.contains("clearAtt.clearValue().depthStencil().depth(farClearDepth(zeroToOne))"));
        assertFalse(optionA.contains("beginRendering(") || optionA.contains("vkCmdBeginRendering("));
        assertFalse(optionA.contains("endRendering(") || optionA.contains("vkCmdEndRendering("));
        assertFalse(optionA.contains("ensureTransientLodDepth("));
    }

    @Test
    void backendRecordsOptionAInThePackOffSolidScopeAfterSkyFlush() throws IOException {
        String source = readSource("VulkanBackendAdapter.java");
        String layerDraw = source.substring(source.indexOf("public void facet$lane1DrawLayer("),
                source.indexOf("void facet$lane1PrepareFrame("));
        int skyFlush = layerDraw.indexOf("this.funnel.facet$preflushBeforeTerrain()");
        int begin = layerDraw.indexOf("VulkanDynamicRendering.beginRendering(");
        int lod = layerDraw.indexOf("this.lane4.recordOptionAPrePass(");
        int solid = layerDraw.indexOf("frontend.recordPass(");
        int end = layerDraw.indexOf("VulkanDynamicRendering.endRendering(");
        assertTrue(skyFlush >= 0 && skyFlush < begin && begin < lod && lod < solid && solid < end);
        assertTrue(layerDraw.substring(begin, lod).contains("TerrainPassKind.MAIN_SOLID"));
        assertTrue(layerDraw.substring(begin, lod)
                .contains("this.lane4Enabled && this.lane4 != null && !ShaderPackRuntime.builtInPackActive()"));
        assertTrue(layerDraw.substring(lod, solid).contains("commandBuffer, colorFormat, depthFormat,"));
    }

    private static String readSource(String relative) throws IOException {
        Path path = Path.of(VULKAN_SOURCES, relative);
        return Files.readString(Files.isRegularFile(path) ? path : Path.of("..").resolve(path));
    }
}
