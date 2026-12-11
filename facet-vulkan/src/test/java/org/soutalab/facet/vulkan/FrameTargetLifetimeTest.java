package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkRenderingInfo;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;

/**
 * Execution conversion (issue #451): the window rendering-info construction and the
 * pair-generation counter are executed directly below. The resize ordering itself
 * (guard the recording, settle the GPU, then release the views and invalidate the
 * registry) only exists inside a live frame recording, so that seat stays a
 * documented structural pin.
 */
class FrameTargetLifetimeTest {
    @Test
    void resizingGuardsTheRecordingAndSettlesBeforeReleasingTheViews() throws IOException {
        String source = Lane2DynamicRenderingContractTest.readSource("CopyReadSide.java");
        int start = source.indexOf("boolean ensureFrameTarget(int width, int height)");
        int openGuard = source.indexOf("funnel.facet$recordingOpen()", start);
        int settle = source.indexOf("!funnel.facet$settleGpuForReadSide(\"frame target recreation\")", openGuard);
        int release = source.indexOf("funnel.frameTarget.delete()", settle);
        int invalidate = source.indexOf("funnel.targetRegistry.noteFrameTargetReplaced()", release);
        assertTrue(start >= 0 && openGuard > start && settle > openGuard && release > settle && invalidate > release);
        assertTrue(source.substring(settle, release).contains("return false;"));
    }

    @Test
    void aWindowRejectsMissingColorOrDepthViews() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var missingColor = stack.longs(11, 0);
            var liveColor = stack.longs(11);
            assertThrows(IllegalStateException.class, () -> Lane2ImmediateRecorder.facet$windowRenderingInfo(
                    stack, missingColor, 12, VK_FORMAT_D32_SFLOAT, 256, 256, true));
            assertThrows(IllegalStateException.class, () -> Lane2ImmediateRecorder.facet$windowRenderingInfo(
                    stack, liveColor, 0, VK_FORMAT_D32_SFLOAT, 256, 256, false));
        }
    }

    @Test
    void aValidWindowDeclaresItsViewsExtentAndLoadStoreOps() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderingInfo info = Lane2ImmediateRecorder.facet$windowRenderingInfo(
                    stack, stack.longs(11, 13), 12, VK_FORMAT_D32_SFLOAT, 320, 200, true);
            assertEquals(1, info.layerCount());
            assertEquals(320, info.renderArea().extent().width());
            assertEquals(200, info.renderArea().extent().height());
            assertEquals(2, info.pColorAttachments().remaining());
            assertEquals(11L, info.pColorAttachments().get(0).imageView());
            assertEquals(13L, info.pColorAttachments().get(1).imageView());
            assertEquals(VK10.VK_ATTACHMENT_LOAD_OP_LOAD,
                    info.pColorAttachments().get(0).loadOp());
            assertEquals(VK10.VK_ATTACHMENT_STORE_OP_STORE,
                    info.pColorAttachments().get(0).storeOp());
            assertEquals(12L, info.pDepthAttachment().imageView());
            // Discarded depth clears on load and is not stored back.
            assertEquals(VK10.VK_ATTACHMENT_LOAD_OP_CLEAR, info.pDepthAttachment().loadOp());
            assertEquals(VK10.VK_ATTACHMENT_STORE_OP_DONT_CARE, info.pDepthAttachment().storeOp());
            assertEquals(1.0f, info.pDepthAttachment().clearValue().depthStencil().depth());
            assertNull(info.pStencilAttachment(), "D32_SFLOAT carries no stencil attachment");
        }
    }

    @Test
    void keptDepthLoadsAndStoresInsteadOfClearing() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRenderingInfo info = Lane2ImmediateRecorder.facet$windowRenderingInfo(
                    stack, stack.longs(11), 12, VK_FORMAT_D32_SFLOAT, 64, 64, false);
            assertEquals(VK10.VK_ATTACHMENT_LOAD_OP_LOAD, info.pDepthAttachment().loadOp());
            assertEquals(VK10.VK_ATTACHMENT_STORE_OP_STORE, info.pDepthAttachment().storeOp());
        }
    }

    @Test
    void creationAndRetirementHaveDifferentPairGenerations() {
        long created = GllessFrameTarget.facet$nextPairGeneration(0L);
        assertEquals(1L, created);
        assertEquals(2L, GllessFrameTarget.facet$nextPairGeneration(created));
        long generation = 0L;
        for (long expected = 1L; expected <= 100L; expected++) {
            generation = GllessFrameTarget.facet$nextPairGeneration(generation);
            assertEquals(expected, generation,
                    "every creation/retirement takes a fresh, never-repeated generation");
        }
    }
}
