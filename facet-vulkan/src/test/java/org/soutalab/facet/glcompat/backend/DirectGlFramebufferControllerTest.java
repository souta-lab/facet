package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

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
}
