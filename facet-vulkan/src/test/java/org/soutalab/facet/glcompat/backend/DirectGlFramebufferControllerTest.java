package org.soutalab.facet.glcompat.backend;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.vulkan.FramebufferAttachmentTable;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral unit tests for {@link DirectGlFramebufferController} (R-320 / #452).
 */
class DirectGlFramebufferControllerTest {

    private static final int GL_FRAMEBUFFER = 0x8D40;
    private static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_FRAMEBUFFER_COMPLETE = 0x8CD5;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_RGBA = 0x1908;
    private static final int GL_UNSIGNED_BYTE = 0x1401;

    @Test
    void lifecycleBindAttachCompletenessAndDeleteWorkCleanly() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        DirectGlFramebufferController fb = runtime.framebufferController;

        assertEquals(GL_FRAMEBUFFER_COMPLETE, fb.checkFramebufferStatus(GL_FRAMEBUFFER),
                "default framebuffer 0 must always report complete");

        int fbo = fb.genFramebuffers();
        assertTrue(fbo > 0);
        fb.bindFramebuffer(GL_FRAMEBUFFER, fbo);
        assertEquals(fbo, fb.boundFramebufferId(GL_FRAMEBUFFER));

        // Empty FBO with no attachments is not complete
        assertNotEquals(GL_FRAMEBUFFER_COMPLETE, fb.checkFramebufferStatus(GL_FRAMEBUFFER));

        int tex = runtime.resourceStore.genTextures();
        runtime.resourceStore.bindTexture(GL_TEXTURE_2D, tex);
        runtime.resourceStore.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 16, 16, 0, GL_RGBA, GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        fb.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
        assertEquals(GL_FRAMEBUFFER_COMPLETE, fb.checkFramebufferStatus(GL_FRAMEBUFFER));

        fb.deleteFramebuffers(fbo);
        assertFalse(fb.framebuffers.containsKey(fbo));
        assertEquals(0, fb.boundFramebufferId(GL_FRAMEBUFFER), "deleting bound FBO must unbind to 0");
    }

    @Test
    void checkFramebufferStatusRejectsZeroHeightAttachment() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        DirectGlFramebufferController fb = runtime.framebufferController;

        int fbo = fb.genFramebuffers();
        fb.bindFramebuffer(GL_FRAMEBUFFER, fbo);
        int tex = runtime.resourceStore.genTextures();
        runtime.resourceStore.bindTexture(GL_TEXTURE_2D, tex);
        runtime.resourceStore.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 16, 0, 0, GL_RGBA, GL_UNSIGNED_BYTE, (java.nio.ByteBuffer) null);
        fb.framebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);

        assertNotEquals(GL_FRAMEBUFFER_COMPLETE, fb.checkFramebufferStatus(GL_FRAMEBUFFER),
                "16x0 texture attachment must not report GL_FRAMEBUFFER_COMPLETE");
    }

    @Test
    void ensureSinkFramebufferRealizesExternalTableFboAndTracksLifecycle() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        List<long[]> createdColors = new ArrayList<>();
        List<int[]> createdExtents = new ArrayList<>();
        List<Long> destroyedIds = new ArrayList<>();
        long[] nextSinkId = {100L};

        DirectGlVulkanSink.FramebufferOps fbOps = new DirectGlVulkanSink.FramebufferOps() {
            @Override
            public long createFramebuffer(long[] colorTextureIds, long depthTextureId, int width, int height) {
                createdColors.add(colorTextureIds.clone());
                createdExtents.add(new int[] {width, height});
                return nextSinkId[0]++;
            }

            @Override
            public void destroyFramebuffer(long framebufferId) {
                destroyedIds.add(framebufferId);
            }

            @Override
            public void clearFramebuffer(long framebufferId, DirectGlVulkanSink.ClearSpec spec) {
            }

            @Override
            public void blitFramebuffer(long srcFramebufferId, long dstFramebufferId,
                                        DirectGlVulkanSink.BlitRegion region) {
            }
        };
        DirectGlVulkanSink sink = (DirectGlVulkanSink) java.lang.reflect.Proxy.newProxyInstance(
                DirectGlVulkanSink.class.getClassLoader(),
                new Class<?>[] {DirectGlVulkanSink.class},
                (proxy, method, args) -> "framebufferOps".equals(method.getName()) ? fbOps : null);
        runtime.setSink(sink);

        int externalFbo = 50472;
        int externalTex = 50473;
        FramebufferAttachmentTable table = FramebufferAttachmentTable.current();
        try {
            VulkanTextureRegistry.captureStore().texLevels().put(((long) externalTex) << 16, new int[] {944, 1018, GL_RGBA});
            table.attachColor(externalFbo, 0, externalTex);

            long firstId = runtime.framebufferController.ensureSinkFramebuffer(externalFbo);
            assertEquals(100L, firstId, "external game FBO recorded in FramebufferAttachmentTable must realize");
            assertEquals(1, createdColors.size());
            assertEquals(externalTex, createdColors.get(0)[0]);
            assertEquals(944, createdExtents.get(0)[0]);
            assertEquals(1018, createdExtents.get(0)[1]);

            // Second call with unchanged table version and extent hits cache
            assertEquals(firstId, runtime.framebufferController.ensureSinkFramebuffer(externalFbo));
            assertEquals(1, createdColors.size());

            // Resize invalidates and recreates
            VulkanTextureRegistry.captureStore().texLevels().put(((long) externalTex) << 16, new int[] {472, 509, GL_RGBA});
            long resizedId = runtime.framebufferController.ensureSinkFramebuffer(externalFbo);
            assertEquals(101L, resizedId);
            assertEquals(List.of(100L), destroyedIds);
            assertEquals(472, createdExtents.get(1)[0]);
            assertEquals(509, createdExtents.get(1)[1]);

            // Deleting the FBO destroys the cached sink FBO
            runtime.framebufferController.deleteFramebuffers(externalFbo);
            assertEquals(List.of(100L, 101L), destroyedIds);

            // Re-realize, then forgetSinkIdentities drops cache without destroying on the outgoing sink
            long thirdId = runtime.framebufferController.ensureSinkFramebuffer(externalFbo);
            assertEquals(102L, thirdId);
            runtime.framebufferController.forgetSinkIdentities();
            long fourthId = runtime.framebufferController.ensureSinkFramebuffer(externalFbo);
            assertEquals(103L, fourthId);
            assertEquals(List.of(100L, 101L), destroyedIds);
        } finally {
            table.framebufferDeleted(externalFbo);
            VulkanTextureRegistry.captureStore().texLevels().remove(((long) externalTex) << 16);
        }
    }
}
