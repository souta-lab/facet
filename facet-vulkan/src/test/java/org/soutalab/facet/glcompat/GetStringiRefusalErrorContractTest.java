package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;

/**
 * glGetStringi defines exactly one name, GL_EXTENSIONS. Any other name
 * answered "" with GL_NO_ERROR instead of GL_INVALID_ENUM, and an index
 * outside the advertised extension count answered "" with GL_NO_ERROR
 * instead of GL_INVALID_VALUE. A getter is an immediate query, so the
 * refusal records its error at once in every record mode, compile
 * included, in both cache modes, and on the GLStateManager spelling
 * that delegates to this seat. Boundary indices stay valid.
 */
final class GetStringiRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_VENDOR = 0x1F00;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780859;

    private Thread savedHolder;
    private boolean savedBypass;

    @BeforeEach
    void holder() {
        savedHolder = GLStateManager.getDrawableGLHolder();
        savedBypass = GLStateManager.BYPASS_CACHE;
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        DirectGlExecutor.EXECUTOR.getError();
    }

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        GLStateManager.BYPASS_CACHE = savedBypass;
        GLStateManager.setDrawableGLHolder(savedHolder);
        DirectGlExecutor.EXECUTOR.getError();
    }

    @Test
    void undefinedNameAndOutOfRangeIndexRecordTheirErrorsAndBoundariesStayValid() {
        int count = DirectGlCaptureEntry.advertisedExtensions().size();
        assertFalse(count == 0, "the advertised extension list is not empty");
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            // Valid boundaries answer a real name with no error.
            assertFalse(GLSMQueries.glGetStringi(GL11.GL_EXTENSIONS, 0).isEmpty(),
                    "first advertised extension answers, bypass=" + bypass);
            assertFalse(GLSMQueries.glGetStringi(GL11.GL_EXTENSIONS, count - 1).isEmpty(),
                    "last advertised extension answers, bypass=" + bypass);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "boundary indices stay valid, bypass=" + bypass);

            assertEquals("", GLSMQueries.glGetStringi(GL_VENDOR, 0),
                    "undefined name answers empty, bypass=" + bypass);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "undefined name records GL_INVALID_ENUM, bypass=" + bypass);
            // Name is judged before the index when both are wrong.
            assertEquals("", GLSMQueries.glGetStringi(GL_VENDOR, -1),
                    "undefined name with a bad index answers empty, bypass=" + bypass);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "undefined name wins over the bad index, bypass=" + bypass);

            assertEquals("", GLSMQueries.glGetStringi(GL11.GL_EXTENSIONS, -1),
                    "negative index answers empty, bypass=" + bypass);
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "negative index records GL_INVALID_VALUE, bypass=" + bypass);
            assertEquals("", GLSMQueries.glGetStringi(GL11.GL_EXTENSIONS, count),
                    "index at the advertised count answers empty, bypass=" + bypass);
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "index at the advertised count records GL_INVALID_VALUE, bypass=" + bypass);
            assertEquals("", GLSMQueries.glGetStringi(GL11.GL_EXTENSIONS, Integer.MAX_VALUE),
                    "huge index answers empty, bypass=" + bypass);
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "huge index records GL_INVALID_VALUE, bypass=" + bypass);
        }

        // The GLStateManager spelling delegates to this seat and refuses
        // the same way.
        assertEquals("", GLStateManager.glGetStringi(GL_VENDOR, 0),
                "GLStateManager undefined name answers empty");
        assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                "GLStateManager undefined name records GL_INVALID_ENUM");
        assertEquals("", GLStateManager.glGetStringi(GL11.GL_EXTENSIONS, -1),
                "GLStateManager negative index answers empty");
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "GLStateManager negative index records GL_INVALID_VALUE");
    }

    @Test
    void refusalInsideCompileRecordsItsErrorAtOnce() {
        GLStateManager.BYPASS_CACHE = false;
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        assertEquals("", GLSMQueries.glGetStringi(GL_VENDOR, 0),
                "undefined name inside compile answers empty");
        assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                "a getter is immediate, so compile refuses at once");
        assertEquals("", GLSMQueries.glGetStringi(GL11.GL_EXTENSIONS, -1),
                "negative index inside compile answers empty");
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "negative index inside compile records at once");
        DisplayListManager.glEndList();
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "ending the list records no further error");
    }
}
