package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.vulkan.GlsmBufferState;

/**
 * A negative index to {@code glBindBufferBase}/{@code glBindBufferRange}
 * still landed the generic target bind and stored the buffer in the
 * executor's indexed ledger under the negative index, with
 * {@code glGetError} answering {@code GL_NO_ERROR}. GL records
 * {@code GL_INVALID_VALUE} for an index past the indexed binding point's
 * range (a negative Java int is that unsigned index) and moves no state.
 * An indexed buffer bind has no display-list command here (a valid call
 * executes at once, compile included), so the refusal errors at once in
 * every record mode.
 */
final class IndexedBufferBindNegativeIndexRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    private static final int GL_UNIFORM_BUFFER = 0x8A11;
    private static final int GL_SHADER_STORAGE_BUFFER = 0x90D2;
    private static final int GL_UNIFORM_BUFFER_BINDING = 0x8A28;
    private static final int GL_SHADER_STORAGE_BUFFER_BINDING = 0x90D6;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 791749;

    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;

    // Captured generic and indexed answers, restored exactly in cleanup.
    private int savedUniformGeneric;
    private int savedStorageGeneric;
    private int savedUniformIndexed3;
    private int savedStorageIndexed3;

    @BeforeEach
    void capture() {
        savedUniformGeneric = GlsmBufferState.current().bound(GL_UNIFORM_BUFFER);
        savedStorageGeneric = GlsmBufferState.current().bound(GL_SHADER_STORAGE_BUFFER);
        savedUniformIndexed3 = GLSMBuffers.getIndexedBufferBinding(GL_UNIFORM_BUFFER, 3);
        savedStorageIndexed3 = GLSMBuffers.getIndexedBufferBinding(GL_SHADER_STORAGE_BUFFER, 3);
        DirectGlExecutor.EXECUTOR.getError();
    }

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        // Restore the indexed slots first (those writes also bind the
        // generic target), then the captured generic answers.
        GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, 3, savedUniformIndexed3);
        GLSMBuffers.glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, savedStorageIndexed3);
        GLSMBuffers.glBindBuffer(GL_UNIFORM_BUFFER, savedUniformGeneric);
        GLSMBuffers.glBindBuffer(GL_SHADER_STORAGE_BUFFER, savedStorageGeneric);
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        DirectGlExecutor.EXECUTOR.getError();
    }

    private void assertInvalidValue(String spelling) {
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                spelling + " records GL_INVALID_VALUE");
    }

    @Test
    void negativeIndexBindsRecordInvalidValueAndMoveNoStateInBothCacheModes() {
        int seeded = GLSMBuffers.glGenBuffers();
        int refused = GLSMBuffers.glGenBuffers();
        try {
            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                // Valid boundary indices land with no error.
                GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, 3, seeded);
                GLSMBuffers.glBindBufferRange(GL_SHADER_STORAGE_BUFFER, 3, seeded, 0L, 16L);
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "valid indexed binds record no error (BYPASS_CACHE=" + bypass + ")");
                assertEquals(seeded, GLSMBuffers.getIndexedBufferBinding(GL_UNIFORM_BUFFER, 3));
                assertEquals(seeded,
                        GLSMBuffers.getIndexedBufferBinding(GL_SHADER_STORAGE_BUFFER, 3));
                assertEquals(seeded, GlsmBufferState.current().bound(GL_UNIFORM_BUFFER));
                assertEquals(seeded, GlsmBufferState.current().bound(GL_SHADER_STORAGE_BUFFER));

                for (int index : new int[] {-1, Integer.MIN_VALUE}) {
                    GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, index, refused);
                    assertInvalidValue("glBindBufferBase(GL_UNIFORM_BUFFER, " + index + ")");
                    GLSMBuffers.glBindBufferRange(GL_SHADER_STORAGE_BUFFER, index, refused, 0L, 16L);
                    assertInvalidValue("glBindBufferRange(GL_SHADER_STORAGE_BUFFER, " + index + ")");
                    // The refused buffer must not be stored under the negative index.
                    assertEquals(0, DirectGlExecutor.EXECUTOR.getIndexedBufferBinding(
                            GL_UNIFORM_BUFFER, index));
                    assertEquals(0, DirectGlExecutor.EXECUTOR.getIndexedBufferBinding(
                            GL_SHADER_STORAGE_BUFFER, index));
                }

                assertEquals(seeded, GLSMBuffers.getIndexedBufferBinding(GL_UNIFORM_BUFFER, 3),
                        "the refused calls must not move the indexed uniform answer");
                assertEquals(seeded,
                        GLSMBuffers.getIndexedBufferBinding(GL_SHADER_STORAGE_BUFFER, 3),
                        "the refused calls must not move the indexed storage answer");
                assertEquals(seeded, GlsmBufferState.current().bound(GL_UNIFORM_BUFFER),
                        "a refused indexed bind must not move the generic uniform bind");
                assertEquals(seeded, GlsmBufferState.current().bound(GL_SHADER_STORAGE_BUFFER),
                        "a refused indexed bind must not move the generic storage bind");
                assertEquals(seeded, DirectGlExecutor.EXECUTOR.getInteger(GL_UNIFORM_BUFFER_BINDING));
                assertEquals(seeded,
                        DirectGlExecutor.EXECUTOR.getInteger(GL_SHADER_STORAGE_BUFFER_BINDING));
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "the recorded error is read-and-clear");
            }
        } finally {
            GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, 3, savedUniformIndexed3);
            GLSMBuffers.glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 3, savedStorageIndexed3);
            GLSMBuffers.glBindBuffer(GL_UNIFORM_BUFFER, savedUniformGeneric);
            GLSMBuffers.glBindBuffer(GL_SHADER_STORAGE_BUFFER, savedStorageGeneric);
            GLSMBuffers.glDeleteBuffers(seeded);
            GLSMBuffers.glDeleteBuffers(refused);
            DirectGlExecutor.EXECUTOR.getError();
        }
    }

    @Test
    void displayListCompileAndCompileAndExecuteBothErrorAtOnce() {
        int seeded = GLSMBuffers.glGenBuffers();
        int refused = GLSMBuffers.glGenBuffers();
        try {
            GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, 3, seeded);
            DirectGlExecutor.EXECUTOR.getError();

            // No display-list command exists for an indexed buffer bind, so
            // compile-only neither records nor silences the refusal.
            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, -1, refused);
            assertInvalidValue("glBindBufferBase(GL_UNIFORM_BUFFER, -1) during GL_COMPILE");
            DisplayListManager.glEndList();
            assertEquals(seeded, GLSMBuffers.getIndexedBufferBinding(GL_UNIFORM_BUFFER, 3));
            assertEquals(seeded, GlsmBufferState.current().bound(GL_UNIFORM_BUFFER));

            DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
            GLSMBuffers.glBindBufferRange(GL_UNIFORM_BUFFER, -1, refused, 0L, 16L);
            assertInvalidValue(
                    "glBindBufferRange(GL_UNIFORM_BUFFER, -1) during GL_COMPILE_AND_EXECUTE");
            DisplayListManager.glEndList();
            assertEquals(seeded, GLSMBuffers.getIndexedBufferBinding(GL_UNIFORM_BUFFER, 3));
            assertEquals(seeded, GlsmBufferState.current().bound(GL_UNIFORM_BUFFER));
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError());
        } finally {
            GLSMBuffers.glBindBufferBase(GL_UNIFORM_BUFFER, 3, savedUniformIndexed3);
            GLSMBuffers.glBindBuffer(GL_UNIFORM_BUFFER, savedUniformGeneric);
            GLSMBuffers.glDeleteBuffers(seeded);
            GLSMBuffers.glDeleteBuffers(refused);
            DirectGlExecutor.EXECUTOR.getError();
        }
    }
}
