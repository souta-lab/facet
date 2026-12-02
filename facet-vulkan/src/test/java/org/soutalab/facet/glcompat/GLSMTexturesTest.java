package org.soutalab.facet.glcompat;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Behavioral unit tests for {@link GLSMTextures} (R-320 / #452).
 */
class GLSMTexturesTest {

    private static final int GL_TEXTURE0 = 0x84C0;
    private static final int GL_TEXTURE1 = 0x84C1;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    private static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    private static final int GL_NEAREST = 0x2600;
    private static final int GL_LINEAR = 0x2601;

    @Test
    void genBindParametersAndDeleteTrackStatePerTexture() {
        GLSMTextures.glActiveTexture(GL_TEXTURE0);
        int texA = GLSMTextures.glGenTextures();
        int texB = GLSMTextures.glGenTextures();
        assertTrue(texA > 0, "generated texture id must be positive");
        assertTrue(texB > 0 && texB != texA, "generated texture ids must be unique");

        try {
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, texA);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            assertEquals(GL_LINEAR, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER));
            assertEquals(GL_NEAREST, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER));

            GLSMTextures.glActiveTexture(GL_TEXTURE1);
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, texB);
            GLSMTextures.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            assertEquals(GL_NEAREST, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER));

            GLSMTextures.glActiveTexture(GL_TEXTURE0);
            assertEquals(GL_LINEAR, GLSMTextures.glGetTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER),
                    "unit 0 binding and parameters must remain isolated from unit 1");
            assertNotEquals(texA, texB);
        } finally {
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, 0);
            GLSMTextures.glActiveTexture(GL_TEXTURE1);
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, 0);
            GLSMTextures.glActiveTexture(GL_TEXTURE0);
            GLSMTextures.glDeleteTextures(texA);
            GLSMTextures.glDeleteTextures(texB);
        }
    }
}
