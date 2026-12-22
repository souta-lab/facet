package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

/**
 * glColorMaterial guard contract: an invalid face or mode is GL_INVALID_ENUM
 * with state unchanged, the same answer glMaterial gives for an invalid
 * face. Storing the bad pair left enableColorMaterial tracking nothing, and
 * recording it into a compiling display list made replay install it again.
 */
final class ColorMaterialInvalidPairContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int BAD = 0x1234;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780215;

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
    }

    @Test
    void invalidFaceOrModeIsDroppedWithoutMutating() {
        int face = GLStateManager.ctx().colorMaterialFace.getValue();
        int mode = GLStateManager.ctx().colorMaterialParameter.getValue();
        int generation = GLSMLighting.getLightingGeneration();
        assertDoesNotThrow(() -> {
            GLSMLighting.glColorMaterial(BAD, GL11.GL_AMBIENT_AND_DIFFUSE);
            GLSMLighting.glColorMaterial(GL11.GL_FRONT, BAD);
            GLSMLighting.glColorMaterial(GL11.GL_FRONT, GL11.GL_SHININESS);
        });
        assertEquals(face, GLStateManager.ctx().colorMaterialFace.getValue(),
                "invalid glColorMaterial must not move the face");
        assertEquals(mode, GLStateManager.ctx().colorMaterialParameter.getValue(),
                "invalid glColorMaterial must not move the mode");
        assertEquals(generation, GLSMLighting.getLightingGeneration(),
                "invalid glColorMaterial must not move generation");
    }

    @Test
    void invalidPairIsNotRecordedIntoADisplayList() {
        int face = GLStateManager.ctx().colorMaterialFace.getValue();
        int mode = GLStateManager.ctx().colorMaterialParameter.getValue();
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        assertDoesNotThrow(() -> GLSMLighting.glColorMaterial(BAD, BAD));
        DisplayListManager.glEndList();
        assertDoesNotThrow(() -> DisplayListManager.glCallList(LIST_ID));
        assertEquals(face, GLStateManager.ctx().colorMaterialFace.getValue());
        assertEquals(mode, GLStateManager.ctx().colorMaterialParameter.getValue());
    }

    @Test
    void validPairStillApplies() {
        int face = GLStateManager.ctx().colorMaterialFace.getValue();
        int mode = GLStateManager.ctx().colorMaterialParameter.getValue();
        try {
            GLSMLighting.glColorMaterial(GL11.GL_BACK, GL11.GL_EMISSION);
            assertEquals(GL11.GL_BACK, GLStateManager.ctx().colorMaterialFace.getValue());
            assertEquals(GL11.GL_EMISSION,
                    GLStateManager.ctx().colorMaterialParameter.getValue());
        } finally {
            GLSMLighting.glColorMaterial(face, mode);
        }
    }
}
