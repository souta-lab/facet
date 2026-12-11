package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Structural seats: the recorder routing pins (no render-pass calls, dynamic
 * begin/end seats, masked-clear signature) read source text because issuing
 * them needs a live command buffer; that shape is the contract there, per
 * AGENTS.md. The rendering-info construction is executed directly.
 */
class Lane2DynamicRenderingContractTest {
    @Test
    void theWindowAndEmergencyCloseUseDynamicRendering() throws IOException {
        String recorder = readSource("Lane2ImmediateRecorder.java");
        assertFalse(recorder.contains("vkCmdBeginRenderPass"));
        assertFalse(recorder.contains("vkCmdEndRenderPass"));
        assertTrue(recorder.contains("BackendCallCounters.noteFboSwitch();\n"
                + "        VK13.vkCmdBeginRendering(this.frame.commandBuffer, begin);"));
        int submit = recorder.indexOf("void submitOpenFrameBuffer()");
        assertTrue(submit >= 0 && recorder.substring(submit).contains(
                "VulkanDynamicRendering.endRendering(this.frame.commandBuffer);"));
        assertTrue(recorder.contains("discardDepth = true;"));
        assertTrue(recorder.contains("offTarget.offTargetColorView()"));
        assertTrue(recorder.contains("offTarget.offTargetDepthView()"));
        assertTrue(recorder.contains("offTarget.chainPairColorViewAt(chainIdentityValue, slot)"));
    }

    @Test
    void maskedClearsUseTheOpenWindowSignature() throws IOException {
        String recorder = readSource("Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains(".recordInPassDynamic(this.frame.commandBuffer, stack,\n"
                + "                            this.openPassColorFormat, this.openPassColorCount, this.openPassDepthFormat, 0,"));
        assertTrue(readSource("GllessFrameTarget.java").contains(
                "maskedDraw.recordInPassDynamic(command, stack, colorFormat, openColorCount, depthFormat, -1,"));
    }

    @Test
    void chainPairClearsDepthAndDiscardsBothPlanesIndependently() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var window = Lane2ImmediateRecorder.facet$windowRenderingInfo(stack, stack.longs(11, 12),
                    21, VK_FORMAT_D32_SFLOAT_S8_UINT, 256, 128, true);
            var depth = window.pDepthAttachment();
            var stencil = window.pStencilAttachment();
            assertEquals(VulkanTerrainPipeline.DEPTH_ATTACHMENT_LAYOUT, depth.imageLayout());
            assertEquals(VulkanTerrainPipeline.DEPTH_ATTACHMENT_LAYOUT, stencil.imageLayout());
            assertEquals(VK_ATTACHMENT_LOAD_OP_CLEAR, depth.loadOp());
            assertEquals(VK_ATTACHMENT_STORE_OP_DONT_CARE, depth.storeOp());
            assertEquals(1.0f, depth.clearValue().depthStencil().depth());
            assertEquals(0, depth.clearValue().depthStencil().stencil());
            assertEquals(21, stencil.imageView());
            assertEquals(VK_ATTACHMENT_LOAD_OP_DONT_CARE, stencil.loadOp());
            assertEquals(VK_ATTACHMENT_STORE_OP_DONT_CARE, stencil.storeOp());
        }
    }

    @Test
    void frameAndDefaultPairPreserveDepthAndOptionalStencil() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var window = Lane2ImmediateRecorder.facet$windowRenderingInfo(stack, stack.longs(11),
                    21, VK_FORMAT_D32_SFLOAT_S8_UINT, 800, 600, false);
            assertEquals(VK_ATTACHMENT_LOAD_OP_LOAD, window.pDepthAttachment().loadOp());
            assertEquals(VK_ATTACHMENT_STORE_OP_STORE, window.pDepthAttachment().storeOp());
            assertEquals(VK_ATTACHMENT_LOAD_OP_LOAD, window.pStencilAttachment().loadOp());
            assertEquals(VK_ATTACHMENT_STORE_OP_STORE, window.pStencilAttachment().storeOp());
            assertEquals(21, window.pStencilAttachment().imageView());
            var depthOnly = Lane2ImmediateRecorder.facet$windowRenderingInfo(stack, stack.longs(11),
                    21, VK_FORMAT_D32_SFLOAT, 800, 600, false);
            assertNull(depthOnly.pStencilAttachment());
        }
    }

    @Test
    void pipelineFormatsMatchTheWindowAttachmentSignature() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mrt = VulkanDynamicRendering.pipelineRenderingInfo(stack, VK_FORMAT_R16G16B16A16_SFLOAT,
                    8, VK_FORMAT_D32_SFLOAT_S8_UINT);
            assertEquals(8, mrt.colorAttachmentCount());
            for (int slot = 0; slot < 8; slot++) {
                assertEquals(VK_FORMAT_R16G16B16A16_SFLOAT, mrt.pColorAttachmentFormats().get(slot));
            }
            assertEquals(VK_FORMAT_D32_SFLOAT_S8_UINT, mrt.depthAttachmentFormat());
            assertEquals(VK_FORMAT_D32_SFLOAT_S8_UINT, mrt.stencilAttachmentFormat());
            var depthOnly = VulkanDynamicRendering.pipelineRenderingInfo(stack, VK_FORMAT_B8G8R8A8_UNORM,
                    1, VK_FORMAT_D32_SFLOAT);
            assertEquals(VK_FORMAT_D32_SFLOAT, depthOnly.depthAttachmentFormat());
            assertEquals(VK_FORMAT_UNDEFINED, depthOnly.stencilAttachmentFormat());
        }
    }

    @Test
    void windowInfoCarriesColourAttachmentsAndExtent() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var window = Lane2ImmediateRecorder.facet$windowRenderingInfo(stack, stack.longs(11, 12),
                    21, VK_FORMAT_D32_SFLOAT, 640, 480, false);
            assertEquals(2, window.colorAttachmentCount());
            assertEquals(11, window.pColorAttachments().get(0).imageView());
            assertEquals(12, window.pColorAttachments().get(1).imageView());
            assertEquals(640, window.renderArea().extent().width());
            assertEquals(480, window.renderArea().extent().height());
            assertNull(window.pStencilAttachment(), "depth-only format has no stencil attachment");
        }
    }

    static String readSource(String name) throws IOException {
        Path source = Path.of("src/main/java/org/soutalab/facet/vulkan", name);
        if (!Files.exists(source)) {
            source = Path.of("facet-vulkan").resolve(source);
        }
        return Files.readString(source).replace("\r\n", "\n");
    }
}
