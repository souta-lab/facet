package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * {@code glLineStipple} clamps its repeat factor into [1,256] in GL rather
 * than erroring, and the GLSM seat's recorded factor (mirrored into the
 * executor tracker for the bypass-cache query route, and packed into the
 * stipple uniform) is what {@code GL_LINE_STIPPLE_REPEAT} answers from, so
 * storing the raw factor made the query answer a repeat GL never held.
 * The clamp now happens once in the seat, so both records and both query
 * routes agree, the pattern still lands beside a clamped factor, and
 * display-list recording still comes first, so compile-only records
 * silently and the clamp lands on replay. The tracker mirror is replayed
 * from the bound context on a context rebind and re-issued when an
 * attribute pop restores the line state, so the bypass-cache queries
 * never answer a previous context's or a popped level's stipple.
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
        // Put the executor tracker's mirror back as found through the seat,
        // then restore the recorded pair exactly as found.
        GLSMRasterizer.glLineStipple(savedTrackerFactor, (short) savedTrackerPattern);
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
    void outOfRangeFactorsClampOnceInBothCacheModes() {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            DirectGlExecutor.EXECUTOR.getError();

            GLSMRasterizer.glLineStipple(0, (short) 0x0F0F);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a factor of 0 clamps, it does not error (BYPASS_CACHE=" + bypass + ")");
            assertEquals(1, queriedFactor(), "a factor of 0 answers as 1");
            assertEquals(0x0F0F, queriedPattern(), "the pattern still lands with a clamped factor");

            GLSMRasterizer.glLineStipple(-5, (short) 0x3333);
            assertEquals(1, queriedFactor(), "a negative factor answers as 1");
            GLSMRasterizer.glLineStipple(Integer.MIN_VALUE, (short) 0x3333);
            assertEquals(1, queriedFactor(), "the smallest factor answers as 1");

            GLSMRasterizer.glLineStipple(257, (short) 0x5555);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a factor above 256 clamps, it does not error");
            assertEquals(256, queriedFactor(), "a factor of 257 answers as 256");
            assertEquals(0x5555, queriedPattern(), "the pattern still lands with a clamped factor");
            GLSMRasterizer.glLineStipple(Integer.MAX_VALUE, (short) 0);
            assertEquals(256, queriedFactor(), "the largest factor answers as 256");
            assertEquals(0, queriedPattern(), "a zero pattern lands unchanged");
            assertFalse(GLSMQueries.glGetBoolean(GL11.GL_LINE_STIPPLE_PATTERN),
                    "a zero pattern answers false as a boolean");
            assertTrue(GLSMQueries.glGetBoolean(GL11.GL_LINE_STIPPLE_REPEAT),
                    "a clamped factor answers true as a boolean");
            assertEquals(256.0f, GLSMQueries.glGetFloat(GL11.GL_LINE_STIPPLE_REPEAT),
                    "the float query answers the clamped factor");

            GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
            assertEquals(7, queriedFactor(), "an in-range factor lands unchanged");
            GLSMRasterizer.glLineStipple(1, (short) 0xAAAA);
            assertEquals(1, queriedFactor(), "the 1 boundary stays valid");
            GLSMRasterizer.glLineStipple(256, (short) 0xAAAA);
            assertEquals(256, queriedFactor(), "the 256 boundary stays valid");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "boundary factors record no error");

            GLStateManager.glLineStipple(1000, (short) 0x1234);
            assertEquals(256, queriedFactor(),
                    "the GLStateManager spelling converges on the same clamp");
            assertEquals(0x1234, queriedPattern(), "the facade spelling lands its pattern");
        }
    }

    @Test
    void displayListRecordsFirstThenClampsOnReplay() {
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
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "replaying an out-of-range factor clamps, it does not error");
        assertEquals(256, queriedFactor(), "replay clamps the recorded factor to 256");
        assertEquals(0x0F0F, queriedPattern(), "replay lands the recorded pattern");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMRasterizer.glLineStipple(0, (short) 0x3333);
        assertEquals(1, queriedFactor(), "compile-and-execute clamps at once");
        DisplayListManager.glEndList();
        GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(1, queriedFactor(), "compile-and-execute clamps again on replay");
        assertEquals(0x3333, queriedPattern(), "replay lands the recorded pattern again");
    }

    @Test
    void attributePopRestoresTrackerPairWithLineState() {
        GLSMRasterizer.glLineStipple(7, (short) 0xAAAA);
        GLStateManager.glPushAttrib(GL11.GL_LINE_BIT);
        try {
            GLSMRasterizer.glLineStipple(1000, (short) 0x0F0F);
            assertEquals(256, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT),
                    "the tracker holds the pushed level's clamped factor");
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
        GLSMRasterizer.glLineStipple(1000, (short) 0x0F0F);
        assertEquals(256, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_LINE_STIPPLE_REPEAT),
                "the tracker holds context A's clamped factor before the rebind");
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
