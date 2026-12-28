package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * A glBindAttribLocation index outside the advertised
 * GL_MAX_VERTEX_ATTRIBS (16) was stored in the program's pre-link
 * table, and a glBindFragDataLocation colour number outside the
 * advertised GL_MAX_DRAW_BUFFERS (8) vanished into the empty store,
 * both with GL_NO_ERROR. GL refuses both with GL_INVALID_VALUE and
 * moves no binding. Neither call has a display-list command here (a
 * valid call executes at once, compile included), so the refusal
 * records its error at once in every record mode, in both cache
 * modes, and on the executor route that bypasses the GLSM seat.
 * Boundary indices stay valid.
 */
final class BindLocationIndexRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780312;

    private int program;

    @BeforeEach
    void holder() {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        program = GLSMPrograms.glCreateProgram();
        DirectGlExecutor.EXECUTOR.getError();
    }

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        GLSMPrograms.glDeleteProgram(program);
        DirectGlExecutor.EXECUTOR.getError();
    }

    @Test
    void outOfRangeBindLocationIndicesRecordInvalidValueAndBoundariesStayValid() {
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        try {
            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                // Valid boundaries land with no error.
                GLSMPrograms.glBindAttribLocation(program, 0, "position");
                GLSMPrograms.glBindAttribLocation(program, 15, "position");
                GLSMPrograms.glBindFragDataLocation(program, 0, "colour");
                GLSMPrograms.glBindFragDataLocation(program, 7, "colour");
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "boundary bind-location indices stay valid, bypass=" + bypass);

                GLSMPrograms.glBindAttribLocation(program, -1, "position");
                assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "negative attribute index records GL_INVALID_VALUE, bypass=" + bypass);
                GLSMPrograms.glBindAttribLocation(program, 16, "position");
                assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "attribute index at the advertised maximum records GL_INVALID_VALUE, bypass=" + bypass);
                GLSMPrograms.glBindFragDataLocation(program, -1, "colour");
                assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "negative colour number records GL_INVALID_VALUE, bypass=" + bypass);
                GLSMPrograms.glBindFragDataLocation(program, 8, "colour");
                assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "colour number at the advertised maximum records GL_INVALID_VALUE, bypass=" + bypass);
            }

            // The executor route that bypasses the GLSM seat (the
            // GLStateManager fragment form and RenderSystem enter
            // there) converges on the same refusal.
            DirectGlExecutor.EXECUTOR.bindAttribLocation(program, -1, "position");
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "executor-route negative attribute index records GL_INVALID_VALUE");
            DirectGlExecutor.EXECUTOR.bindFragDataLocation(program, 8, "colour");
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "executor-route over-max colour number records GL_INVALID_VALUE");
        } finally {
            GLStateManager.BYPASS_CACHE = bypassCache;
        }
    }

    @Test
    void refusalInsideCompileRecordsItsErrorAtOnce() {
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        try {
            GLStateManager.BYPASS_CACHE = false;
            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMPrograms.glBindAttribLocation(program, 16, "position");
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "no display-list command exists for bind-location, so compile refuses at once");
            GLSMPrograms.glBindFragDataLocation(program, -1, "colour");
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "fragment bind-location refusal inside compile records at once");
            DisplayListManager.glEndList();
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "ending the list records no further error");
        } finally {
            GLStateManager.BYPASS_CACHE = bypassCache;
        }
    }
}
