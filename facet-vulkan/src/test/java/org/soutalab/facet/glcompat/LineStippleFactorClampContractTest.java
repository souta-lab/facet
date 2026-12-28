package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * {@code glLineStipple} rejects a repeat factor outside [1,256] with
 * {@code GL_INVALID_VALUE}; it does not clamp. The GLSM seat used to store
 * the raw factor, so {@code GL_LINE_STIPPLE_REPEAT} answered values GL
 * never held (0, negative, 1000), the stipple uniform packed the
 * out-of-range repeat, and the bypass-cache query route had no stipple
 * record at all, answering the blanket 0 for both repeat and pattern.
 * The seat now refuses an out-of-range factor after display-list
 * recording (compile-only records silently, replay refuses and records
 * the error, compile-and-execute refuses at once and again on replay),
 * moving neither the recorded pair nor its executor-tracker mirror, and
 * mirrors an accepted pair into the tracker. The mirror is replayed from
 * the bound context on a context rebind and re-issued when an attribute
 * pop restores the line state, so the bypass-cache queries never answer
 * a previous context's or a popped level's stipple.
 */
final class LineStippleFactorClampContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780263;

    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;
    private final int savedFactor = GLStateManager.ctx().lineState.getStippleFactor();
    private final short savedPattern = GLStateManager.ctx().lineState.getStipplePattern();
    private final int savedAttribDepth = GLSMAttribStack.getAttribDepth();
    // The executor tracker's mirror, read through its own query answers.
    private final int savedTrackerFactor =
            DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT);
    private final int savedTrackerPattern =
            DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_PATTERN);

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        while (GLSMAttribStack.getAttribDepth() > savedAttribDepth) {
            GLStateManager.glPopAttrib();
        }
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        // Put the executor tracker's mirror back as found through the
        // seat. A saved factor outside [1,256] cannot be restored that
        // way: the seat refuses it and moves nothing, so only call the
        // seat when the saved pair is one it accepts.
        if (savedTrackerFactor >= 1 && savedTrackerFactor <= 256) {
            GLSMRasterizer.glLineStipple(savedTrackerFactor, (short) savedTrackerPattern);
        }
        // Restore the recorded pair exactly as found.
        GLStateManager.ctx().lineState.setStippleFactor(savedFactor);
        GLStateManager.ctx().lineState.setStipplePattern(savedPattern);
        DirectGlExecutor.EXECUTOR.getError();
    }

    private static int queriedFactor() {
        return GLSMQueries.glGetInteger(GL11.GL_LINE_STIPPLE_REPEAT);
    }

    private static int queriedPattern() {
        return GLSMQueries.glGetInteger(GL11.GL_LINE_STIPPLE_PATTERN);
    }

    @Test
    void outOfRangeFactorsAreRefusedAndMoveNothingInBothCacheModes() {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
            DirectGlExecutor.EXECUTOR.getError();

            for (int factor : new int[] {0, -5, Integer.MIN_VALUE, 257, 1000, Integer.MAX_VALUE}) {
                GLSMRasterizer.glLineStipple(factor, (short) 0x0F0F);
                assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "a factor of " + factor + " is refused, not clamped (BYPASS_CACHE="
                                + bypass + ")");
                assertEquals(7, queriedFactor(),
                        "a refused factor of " + factor + " leaves the recorded factor unchanged");
                assertEquals(0xAAAA, queriedPattern(),
                        "a refused factor of " + factor + " leaves the recorded pattern unchanged");
            }

            GLSMRasterizer.glLineStipple(1, (short) 0xAAAA);
            assertEquals(1, queriedFactor(), "the 1 boundary stays valid");
            GLSMRasterizer.glLineStipple(256, (short) 0);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "boundary factors record no error");
            assertEquals(256, queriedFactor(), "the 256 boundary stays valid");
            assertEquals(0, queriedPattern(), "a zero pattern lands unchanged");
            assertFalse(GLSMQueries.glGetBoolean(GL11.GL_LINE_STIPPLE_PATTERN),
                    "a zero pattern answers false as a boolean");
            assertTrue(GLSMQueries.glGetBoolean(GL11.GL_LINE_STIPPLE_REPEAT),
                    "a valid factor answers true as a boolean");
            assertEquals(256.0f, GLSMQueries.glGetFloat(GL11.GL_LINE_STIPPLE_REPEAT),
                    "the float query answers the valid factor");

            GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
            GLStateManager.glLineStipple(1000, (short) 0x1234);
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "the GLStateManager spelling converges on the same refusal");
            assertEquals(7, queriedFactor(), "the facade refusal leaves the factor unchanged");
            assertEquals(0xAAAA, queriedPattern(), "the facade refusal leaves the pattern unchanged");
            GLStateManager.glLineStipple(9, (short) 0x1234);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a valid facade call records no error");
            assertEquals(9, queriedFactor(), "the facade spelling lands its factor");
            assertEquals(0x1234, queriedPattern(), "the facade spelling lands its pattern");
        }
    }

    @Test
    void displayListRecordsFirstThenRefusesOnReplay() {
        GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
        DirectGlExecutor.EXECUTOR.getError();

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMRasterizer.glLineStipple(1000, (short) 0x0F0F);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "compile-only records an out-of-range factor silently, with no error");
        DisplayListManager.glEndList();
        assertEquals(7, queriedFactor(), "compile-only does not execute the call");
        assertEquals(0xAAAA, queriedPattern(), "compile-only does not execute the pattern");
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "replaying an out-of-range factor refuses and records the error");
        assertEquals(7, queriedFactor(), "replay refusal leaves the factor unchanged");
        assertEquals(0xAAAA, queriedPattern(), "replay refusal leaves the pattern unchanged");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMRasterizer.glLineStipple(0, (short) 0x3333);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "compile-and-execute refuses at once");
        assertEquals(7, queriedFactor(), "compile-and-execute refusal leaves the factor unchanged");
        assertEquals(0xAAAA, queriedPattern(),
                "compile-and-execute refusal leaves the pattern unchanged");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "compile-and-execute refuses again on replay");
        assertEquals(7, queriedFactor(), "replay refusal still leaves the factor unchanged");
        assertEquals(0xAAAA, queriedPattern(), "replay refusal still leaves the pattern unchanged");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMRasterizer.glLineStipple(9, (short) 0x1357);
        DisplayListManager.glEndList();
        assertEquals(7, queriedFactor(), "compile-only does not execute a valid call either");
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "replaying a valid factor records no error");
        assertEquals(9, queriedFactor(), "replay lands the recorded valid factor");
        assertEquals(0x1357, queriedPattern(), "replay lands the recorded valid pattern");
    }

    @Test
    void attributePopRestoresTrackerPairWithLineState() {
        GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
        GLStateManager.glPushAttrib(GL11.GL_LINE_BIT);
        try {
            GLSMRasterizer.glLineStipple(200, (short) 0x0F0F);
            assertEquals(200, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT),
                    "the tracker holds the pushed level's factor");
            GLSMRasterizer.glLineStipple(1000, (short) 0x3333);
            assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "a refused call inside the pushed level records the error");
            assertEquals(200, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT),
                    "a refused call inside the pushed level moves no tracker factor");
            assertEquals(0x0F0F, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_PATTERN),
                    "a refused call inside the pushed level moves no tracker pattern");
        } finally {
            GLStateManager.glPopAttrib();
        }
        assertEquals(7, queriedFactor(), "the pop restores the recorded factor");
        assertEquals(0xAAAA, queriedPattern(), "the pop restores the recorded pattern");
        GLStateManager.BYPASS_CACHE = true;
        assertEquals(7, queriedFactor(),
                "the bypass-cache query answers the restored factor, not the popped level's");
        assertEquals(0xAAAA, queriedPattern(),
                "the bypass-cache query answers the restored pattern, not the popped level's");
    }

    @Test
    void contextRebindReplayRestoresTrackerPairFromBoundContext() {
        // Context A sets a non-default pair; the seat mirrors it into the
        // executor tracker that answers the bypass-cache queries.
        GLSMRasterizer.glLineStipple(200, (short) 0x0F0F);
        assertEquals(200, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT),
                "the tracker holds context A's factor before the rebind");
        assertEquals(0x0F0F, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_PATTERN),
                "the tracker holds context A's pattern before the rebind");

        // Binding context B swaps the recorded pair without an executor
        // call; the rebind replay is what must move the tracker mirror.
        GLStateManager.ctx().lineState.setStippleFactor(1);
        GLStateManager.ctx().lineState.setStipplePattern((short) 0xFFFF);
        GLSMAttribStack.replayStateToBackend();
        assertEquals(1, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT),
                "after rebinding to the default context the tracker answers its factor, not A's");
        assertEquals(0xFFFF, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_PATTERN),
                "after rebinding to the default context the tracker answers its pattern, not A's");

        // And back the other way: a non-default bound pair replaces a
        // stale default tracker pair on replay.
        GLStateManager.ctx().lineState.setStippleFactor(9);
        GLStateManager.ctx().lineState.setStipplePattern((short) 0x1357);
        GLSMAttribStack.replayStateToBackend();
        GLStateManager.BYPASS_CACHE = true;
        assertEquals(9, queriedFactor(),
                "the bypass-cache query answers the bound context's factor after replay");
        assertEquals(0x1357, queriedPattern(),
                "the bypass-cache query answers the bound context's pattern after replay");
    }
}
