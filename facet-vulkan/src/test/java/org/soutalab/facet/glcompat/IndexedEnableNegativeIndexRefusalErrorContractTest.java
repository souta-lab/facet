package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;
import org.soutalab.facet.glcompat.states.BooleanState;

/**
 * A negative index to {@code glEnablei}/{@code glDisablei} was dropped
 * silently by the executor tracker ({@code glGetError} answered
 * {@code GL_NO_ERROR}) while the GLSM seat still marked the cached scalar
 * blend/scissor enable unknown, so a refused call moved state.
 * {@code glIsEnabledi} with a negative index likewise answered false with
 * no error. GL records {@code GL_INVALID_VALUE} for an index past the
 * indexed capability's range (a negative Java int is that unsigned index)
 * and moves no state. The setters record into a display list first:
 * compile-only stays silent, compile-and-execute errors at once; the
 * getter is an immediate query and errors even during {@code GL_COMPILE}.
 */
final class IndexedEnableNegativeIndexRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    private static final int GL_SCISSOR_TEST = 0x0C11;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780261;

    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;

    // Captured cached scalar enables and tracker indexed answers, restored
    // exactly (not defaults) in cleanup.
    private boolean savedBlendEnabled;
    private boolean savedBlendUnknown;
    private boolean savedScissorEnabled;
    private boolean savedScissorUnknown;
    private boolean savedBlend0;
    private boolean savedBlend2;
    private boolean savedScissor0;
    private boolean savedScissor2;

    private static boolean unknown(BooleanState state) throws Exception {
        Field f = BooleanState.class.getDeclaredField("stateUnknown");
        f.setAccessible(true);
        return f.getBoolean(state);
    }

    private static void restore(BooleanState state, boolean enabled, boolean unknown)
            throws Exception {
        Field enabledField = BooleanState.class.getDeclaredField("enabled");
        enabledField.setAccessible(true);
        enabledField.setBoolean(state, enabled);
        Field unknownField = BooleanState.class.getDeclaredField("stateUnknown");
        unknownField.setAccessible(true);
        unknownField.setBoolean(state, unknown);
    }

    @BeforeEach
    void capture() throws Exception {
        GLContextState ctx = GLStateManager.ctx();
        savedBlendEnabled = ctx.blendMode.isEnabled();
        savedBlendUnknown = unknown(ctx.blendMode);
        savedScissorEnabled = ctx.scissorTest.isEnabled();
        savedScissorUnknown = unknown(ctx.scissorTest);
        savedBlend0 = GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 0);
        savedBlend2 = GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 2);
        savedScissor0 = GLSMEnable.glIsEnabledi(GL_SCISSOR_TEST, 0);
        savedScissor2 = GLSMEnable.glIsEnabledi(GL_SCISSOR_TEST, 2);
        if (ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.end();
        }
        ImmediateModeRecorder.reset();
        DirectGlExecutor.EXECUTOR.getError();
    }

    @AfterEach
    void cleanup() throws Exception {
        if (ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.end();
        }
        ImmediateModeRecorder.reset();
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        // Restore the tracker indexed answers first (those writes mark the
        // cached scalar enables unknown), then the captured cached pair.
        restoreIndexed(GL11.GL_BLEND, 0, savedBlend0);
        restoreIndexed(GL11.GL_BLEND, 2, savedBlend2);
        restoreIndexed(GL_SCISSOR_TEST, 0, savedScissor0);
        restoreIndexed(GL_SCISSOR_TEST, 2, savedScissor2);
        GLContextState ctx = GLStateManager.ctx();
        restore(ctx.blendMode, savedBlendEnabled, savedBlendUnknown);
        restore(ctx.scissorTest, savedScissorEnabled, savedScissorUnknown);
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        DirectGlExecutor.EXECUTOR.getError();
    }

    private static void restoreIndexed(int cap, int index, boolean enabled) {
        if (enabled) {
            GLSMEnable.glEnablei(cap, index);
        } else {
            GLSMEnable.glDisablei(cap, index);
        }
    }

    private void assertInvalidValue(String spelling) {
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                spelling + " records GL_INVALID_VALUE");
    }

    @Test
    void negativeIndexSettersRecordInvalidValueAndMoveNoStateInBothCacheModes()
            throws Exception {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            // Valid boundary indices land with no error.
            GLSMEnable.glEnablei(GL11.GL_BLEND, 0);
            GLSMEnable.glEnablei(GL11.GL_BLEND, 2);
            GLSMEnable.glDisablei(GL_SCISSOR_TEST, 0);
            GLSMEnable.glEnablei(GL_SCISSOR_TEST, 2);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "valid indexed enables record no error (BYPASS_CACHE=" + bypass + ")");
            assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 0));
            assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 2));
            assertFalse(GLSMEnable.glIsEnabledi(GL_SCISSOR_TEST, 0));
            assertTrue(GLSMEnable.glIsEnabledi(GL_SCISSOR_TEST, 2));

            // Seed the cached scalar enables confirmed, so a refusal that
            // marks them unknown is visible.
            GLContextState ctx = GLStateManager.ctx();
            restore(ctx.blendMode, true, false);
            restore(ctx.scissorTest, false, false);

            for (int index : new int[] {-1, Integer.MIN_VALUE}) {
                GLSMEnable.glDisablei(GL11.GL_BLEND, index);
                assertInvalidValue("glDisablei(GL_BLEND, " + index + ")");
                GLSMEnable.glEnablei(GL_SCISSOR_TEST, index);
                assertInvalidValue("glEnablei(GL_SCISSOR_TEST, " + index + ")");
                GLSMEnable.glEnablei(GL11.GL_BLEND, index);
                assertInvalidValue("glEnablei(GL_BLEND, " + index + ")");
                GLSMEnable.glDisablei(GL_SCISSOR_TEST, index);
                assertInvalidValue("glDisablei(GL_SCISSOR_TEST, " + index + ")");
            }

            assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 0),
                    "the refused calls must not move the indexed blend answers");
            assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 2));
            assertFalse(GLSMEnable.glIsEnabledi(GL_SCISSOR_TEST, 0),
                    "the refused calls must not move the indexed scissor answers");
            assertTrue(GLSMEnable.glIsEnabledi(GL_SCISSOR_TEST, 2));
            assertTrue(ctx.blendMode.isEnabled());
            assertFalse(unknown(ctx.blendMode),
                    "a refused glEnablei/glDisablei must not mark the cached blend enable unknown");
            assertFalse(ctx.scissorTest.isEnabled());
            assertFalse(unknown(ctx.scissorTest),
                    "a refused glEnablei/glDisablei must not mark the cached scissor enable unknown");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "the recorded error is read-and-clear");
        }
    }

    @Test
    void negativeIndexGetterRecordsInvalidValueAtOnce() {
        GLSMEnable.glEnablei(GL11.GL_BLEND, 0);
        DirectGlExecutor.EXECUTOR.getError();

        assertFalse(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, -1),
                "a refused getter answers false");
        assertInvalidValue("glIsEnabledi(GL_BLEND, -1)");
        assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 0),
                "the refused getter must not move the indexed answer");
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError());
    }

    @Test
    void displayListCompileStaysSilentAndCompileAndExecuteErrorsAtOnce() throws Exception {
        GLSMEnable.glEnablei(GL11.GL_BLEND, 0);
        GLContextState ctx = GLStateManager.ctx();
        restore(ctx.blendMode, true, false);
        DirectGlExecutor.EXECUTOR.getError();

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMEnable.glDisablei(GL11.GL_BLEND, -1);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "compile-only records the refused call silently");
        // The getter is an immediate query, not a display-list command.
        assertFalse(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, -1));
        assertInvalidValue("glIsEnabledi(GL_BLEND, -1) during GL_COMPILE");
        DisplayListManager.glEndList();
        assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 0),
                "compile must not execute the refused call");
        assertFalse(unknown(ctx.blendMode));

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMEnable.glDisablei(GL11.GL_BLEND, -1);
        assertInvalidValue("glDisablei(GL_BLEND, -1) during GL_COMPILE_AND_EXECUTE");
        DisplayListManager.glEndList();
        assertTrue(GLSMEnable.glIsEnabledi(GL11.GL_BLEND, 0),
                "the executing refusal must not move the indexed answer");
        assertFalse(unknown(ctx.blendMode),
                "the executing refusal must not mark the cached blend enable unknown");
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError());
    }
}
