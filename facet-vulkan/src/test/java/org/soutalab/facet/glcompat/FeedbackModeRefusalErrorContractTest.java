package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.nio.FloatBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;

/**
 * Two feedback-mode refusals record {@code GL_INVALID_OPERATION}: calling
 * {@code glFeedbackBuffer} with a defined type while already in
 * {@code GL_FEEDBACK} (the refusal only logged, so {@code glGetError}
 * answered {@code GL_NO_ERROR}), and entering {@code GL_FEEDBACK} before
 * {@code glFeedbackBuffer} has ever installed a buffer (the seat entered
 * feedback anyway, with feedback tokens having nowhere to land). Both
 * refusals move no state: the installed buffer, its size and mask, the
 * current mode and the collected feedback count all stand. Neither call is
 * a display-list command here (a valid call executes at once), so a refusal
 * inside {@code GL_COMPILE} errors at once and replay records nothing.
 */
final class FeedbackModeRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780254;

    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;

    // Captured FeedbackManager state, restored exactly (not defaults) so the
    // no-buffer leg can seed a never-installed buffer without leaking it.
    private int savedRenderMode;
    private FloatBuffer savedBuffer;
    private int savedBufferSize;
    private int savedMask;
    private int savedCount;

    private static Field field(String name) throws Exception {
        Field f = FeedbackManager.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @BeforeEach
    void capture() throws Exception {
        savedRenderMode = field("renderMode").getInt(null);
        savedBuffer = (FloatBuffer) field("feedbackBuffer").get(null);
        savedBufferSize = field("feedbackBufferSize").getInt(null);
        savedMask = field("feedbackMask").getInt(null);
        savedCount = field("feedbackCount").getInt(null);
        // Normalise the shared tessellator so a compiling list's capture
        // callback cannot bake a stale draw left by an earlier test.
        if (ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.end();
        }
        ImmediateModeRecorder.reset();
    }

    @AfterEach
    void cleanup() throws Exception {
        if (ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.end();
        }
        ImmediateModeRecorder.reset();
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        field("renderMode").setInt(null, savedRenderMode);
        field("feedbackBuffer").set(null, savedBuffer);
        field("feedbackBufferSize").setInt(null, savedBufferSize);
        field("feedbackMask").setInt(null, savedMask);
        field("feedbackCount").setInt(null, savedCount);
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        DirectGlExecutor.EXECUTOR.getError();
    }

    private void assertInvalidOperation(String spelling) {
        assertEquals(GL11.GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                spelling + " records GL_INVALID_OPERATION");
    }

    @Test
    void respecifyingBufferInsideFeedbackRecordsInvalidOperationInBothCacheModes() {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            FeedbackManager.glRenderMode(GL11.GL_RENDER);
            FloatBuffer installed = FloatBuffer.allocate(16);
            FeedbackManager.glFeedbackBuffer(GL11.GL_3D, installed);
            assertEquals(0, FeedbackManager.glRenderMode(GL11.GL_FEEDBACK));
            FeedbackManager.glPassThrough(7.0f);
            DirectGlExecutor.EXECUTOR.getError();

            FloatBuffer refused = FloatBuffer.allocate(1);
            refused.put(0, -99.0f);
            for (int type : new int[] {GL11.GL_2D, GL11.GL_3D, GL11.GL_3D_COLOR,
                    GL11.GL_3D_COLOR_TEXTURE, GL11.GL_4D_COLOR_TEXTURE}) {
                FeedbackManager.glFeedbackBuffer(type, refused);
                assertInvalidOperation("glFeedbackBuffer defined type " + type
                        + " inside GL_FEEDBACK (BYPASS_CACHE=" + bypass + ")");
                assertEquals(GL11.GL_FEEDBACK, FeedbackManager.getRenderMode(),
                        "the refused re-specification must not leave feedback mode");
            }
            // An undefined type inside feedback still records the enum error
            // first, ahead of the mode refusal.
            FeedbackManager.glFeedbackBuffer(0, refused);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "an undefined type inside GL_FEEDBACK records GL_INVALID_ENUM first");

            FeedbackManager.glPassThrough(9.0f);
            assertEquals(4, FeedbackManager.glRenderMode(GL11.GL_RENDER),
                    "the feedback collected around the refusals is still reported");
            assertEquals((float) GL11.GL_PASS_THROUGH_TOKEN, installed.get(0),
                    "feedback still lands in the installed buffer");
            assertEquals(7.0f, installed.get(1));
            assertEquals(9.0f, installed.get(3));
            assertEquals(-99.0f, refused.get(0),
                    "the refused buffer is never written");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "the recorded error is read-and-clear");
        }
    }

    @Test
    void enteringFeedbackWithNoBufferEverInstalledRecordsInvalidOperation() throws Exception {
        // Seed the never-installed state; cleanup restores the captured one.
        field("renderMode").setInt(null, GL11.GL_RENDER);
        field("feedbackBuffer").set(null, null);
        field("feedbackBufferSize").setInt(null, 0);
        field("feedbackMask").setInt(null, 0);
        field("feedbackCount").setInt(null, 0);
        DirectGlExecutor.EXECUTOR.getError();

        assertEquals(0, FeedbackManager.glRenderMode(GL11.GL_FEEDBACK),
                "entering feedback with no buffer installed is refused");
        assertInvalidOperation("glRenderMode(GL_FEEDBACK) with no buffer installed");
        assertEquals(GL11.GL_RENDER, FeedbackManager.getRenderMode(),
                "the refused entry must not replace the current mode");

        // The same refusal from GL_SELECT leaves that mode standing too.
        FeedbackManager.glRenderMode(GL11.GL_SELECT);
        assertEquals(0, FeedbackManager.glRenderMode(GL11.GL_FEEDBACK));
        assertInvalidOperation("glRenderMode(GL_FEEDBACK) from GL_SELECT with no buffer");
        assertEquals(GL11.GL_SELECT, FeedbackManager.getRenderMode());

        // Once a buffer is installed, entering feedback lands with no error.
        FeedbackManager.glRenderMode(GL11.GL_RENDER);
        FloatBuffer buffer = FloatBuffer.allocate(16);
        FeedbackManager.glFeedbackBuffer(GL11.GL_2D, buffer);
        assertEquals(0, FeedbackManager.glRenderMode(GL11.GL_FEEDBACK));
        FeedbackManager.glPassThrough(3.0f);
        assertEquals(2, FeedbackManager.glRenderMode(GL11.GL_RENDER),
                "feedback lands once a buffer has been installed");
        assertEquals(3.0f, buffer.get(1));
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "the valid entry records no error");
    }

    @Test
    void refusalInsideDisplayListCompileErrorsAtOnce() throws Exception {
        FeedbackManager.glRenderMode(GL11.GL_RENDER);
        FloatBuffer installed = FloatBuffer.allocate(16);
        FeedbackManager.glFeedbackBuffer(GL11.GL_3D, installed);
        assertEquals(0, FeedbackManager.glRenderMode(GL11.GL_FEEDBACK));
        DirectGlExecutor.EXECUTOR.getError();

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        FeedbackManager.glFeedbackBuffer(GL11.GL_2D, FloatBuffer.allocate(4));
        assertInvalidOperation("glFeedbackBuffer inside GL_FEEDBACK and GL_COMPILE");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "the call is not compiled, so replay records nothing");
        assertEquals(GL11.GL_FEEDBACK, FeedbackManager.getRenderMode(),
                "the refusal must not leave feedback mode");
        FeedbackManager.glRenderMode(GL11.GL_RENDER);

        // Entering feedback with no buffer inside a list errors at once too.
        field("feedbackBuffer").set(null, null);
        field("feedbackBufferSize").setInt(null, 0);
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        assertEquals(0, FeedbackManager.glRenderMode(GL11.GL_FEEDBACK));
        assertInvalidOperation("glRenderMode(GL_FEEDBACK) with no buffer inside "
                + "GL_COMPILE_AND_EXECUTE");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "replaying the list does not record the refusal again");
        assertEquals(GL11.GL_RENDER, FeedbackManager.getRenderMode());
    }
}
