package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.vulkan.FramebufferClearState;
import org.soutalab.facet.vulkan.NativeRasterState;

/**
 * The clamp-family setters ({@code glBlendColor}, {@code glClearColor},
 * {@code glClearDepth}, {@code glAlphaFunc}) clamp finite out-of-range
 * values to [0, 1] and refuse NaN whole, with the recorded state standing.
 * The refusal was silent, so {@code glGetError} reported
 * {@code GL_NO_ERROR} for a call that changed nothing; the
 * {@code glSampleCoverage} seat of the same family records
 * {@code GL_INVALID_VALUE} for its NaN refusal. These four seats now do
 * the same, after display-list recording, so compile-only stays silent
 * and replay records the error. Infinite and boundary values still clamp
 * or land with no error, and an undefined alpha function still wins
 * {@code GL_INVALID_ENUM} over a NaN reference.
 */
final class ClampNaNRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780281;

    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;
    private final Thread savedHolder = GLStateManager.getDrawableGLHolder();
    private final float[] savedBlend = query(GL14.GL_BLEND_COLOR);
    private final float[] savedClear = query(GL11.GL_COLOR_CLEAR_VALUE);
    private final double savedClearDepth = GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE);
    private final int savedAlphaFunc = GLStateManager.ctx().alphaState.getFunction();
    private final float savedAlphaRef = GLStateManager.ctx().alphaState.getReference();
    private final float[] savedLedger = ledger();
    private final float[] savedLatch = latch();
    private final int savedFragmentGeneration = GLStateManager.ctx().fragmentGeneration;
    private final int savedBatchGeneration = GLStateManager.ctx().batchStateGeneration;

    private static float[] query(int pname) {
        float[] out = new float[4];
        GLSMQueries.glGetFloat(pname, out);
        return out;
    }

    private static float[] ledger() {
        NativeRasterState raster = NativeRasterState.current();
        return new float[] {raster.blendColorR(), raster.blendColorG(),
                raster.blendColorB(), raster.blendColorA()};
    }

    private static float[] latch() {
        float[] out = new float[4];
        FramebufferClearState.current().clearColor(out);
        return out;
    }

    private static int error() {
        return DirectGlExecutor.EXECUTOR.getError();
    }

    @BeforeEach
    void pinCachingGate() {
        // The alpha pair only lands in the ctx the query reads when
        // caching is enabled (this thread is the drawable holder, or
        // splash is complete); pin the holder so the seed cannot
        // silently skip depending on which test class ran before.
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        error();
    }

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        GLSMBlend.glBlendColor(savedBlend[0], savedBlend[1], savedBlend[2], savedBlend[3]);
        GLSMBlend.glClearColor(savedClear[0], savedClear[1], savedClear[2], savedClear[3]);
        GLSMDepthStencilAlpha.glClearDepth(savedClearDepth);
        GLSMDepthStencilAlpha.glAlphaFunc(savedAlphaFunc, savedAlphaRef);
        NativeRasterState.current().blendColor(
                savedLedger[0], savedLedger[1], savedLedger[2], savedLedger[3]);
        FramebufferClearState.current().clearColor(
                savedLatch[0], savedLatch[1], savedLatch[2], savedLatch[3]);
        GLStateManager.ctx().fragmentGeneration = savedFragmentGeneration;
        GLStateManager.ctx().batchStateGeneration = savedBatchGeneration;
        GLStateManager.setDrawableGLHolder(savedHolder);
        error();
    }

    private static void seed() {
        GLSMBlend.glBlendColor(0.25f, 0.5f, 0.75f, 1.0f);
        GLSMBlend.glClearColor(0.125f, 0.375f, 0.625f, 0.875f);
        GLSMDepthStencilAlpha.glClearDepth(0.25);
        GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_GREATER, 0.25f);
        error();
    }

    private static void assertSeeded(String where) {
        assertArrayEquals(new float[] {0.25f, 0.5f, 0.75f, 1.0f},
                query(GL14.GL_BLEND_COLOR), "blend colour stands " + where);
        assertArrayEquals(new float[] {0.125f, 0.375f, 0.625f, 0.875f},
                query(GL11.GL_COLOR_CLEAR_VALUE), "clear colour stands " + where);
        assertEquals(0.25, GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE),
                "clear depth stands " + where);
        // Assert the alpha pair at its owning seat: in BYPASS_CACHE mode
        // the GLSM query routes to the executor, which never receives the
        // alpha function (its tracker has no GL_ALPHA_TEST_FUNC answer),
        // so querying through it answers 0 however well the seed landed.
        assertEquals(GL11.GL_GREATER, GLStateManager.ctx().alphaState.getFunction(),
                "alpha function stands " + where);
        assertEquals(0.25f, GLStateManager.ctx().alphaState.getReference(),
                "alpha reference stands " + where);
    }

    @Test
    void nanRefusalRecordsInvalidValueAndMovesNothingInBothCacheModes() {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            seed();
            final int fragmentGeneration = GLStateManager.ctx().fragmentGeneration;
            final int batchGeneration = GLStateManager.ctx().batchStateGeneration;
            final long latchVersion = FramebufferClearState.current().version();
            final float[] ledgerBefore = ledger();
            final String where = "(BYPASS_CACHE=" + bypass + ")";

            GLSMBlend.glBlendColor(Float.NaN, 0.0f, 0.0f, 0.0f);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "a NaN blend component records GL_INVALID_VALUE " + where);
            GLSMBlend.glBlendColor(0.0f, 0.0f, 0.0f, Float.NaN);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "a NaN blend alpha records GL_INVALID_VALUE " + where);
            GLStateManager.glBlendColor(0.0f, Float.NaN, 0.0f, 0.0f);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "the GLStateManager spelling converges " + where);
            NativeRasterState.glBlendColor(0.0f, 0.0f, Float.NaN, 0.0f);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "the transformer door converges " + where);
            assertArrayEquals(ledgerBefore, ledger(),
                    "a refused NaN moves no ledger colour " + where);

            GLSMBlend.glClearColor(0.0f, Float.NaN, 0.0f, 0.0f);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "a NaN clear component records GL_INVALID_VALUE " + where);
            GLStateManager.glClearColor(Float.NaN, 0.0f, 0.0f, 0.0f);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "the GLStateManager clear spelling converges " + where);

            GLSMDepthStencilAlpha.glClearDepth(Double.NaN);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "a NaN clear depth records GL_INVALID_VALUE " + where);
            GLStateManager.glClearDepth(Double.NaN);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "the GLStateManager depth spelling converges " + where);

            GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_LESS, Float.NaN);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "a NaN alpha reference records GL_INVALID_VALUE " + where);
            GLStateManager.glAlphaFunc(GL11.GL_LESS, Float.NaN);
            assertEquals(GL11.GL_INVALID_VALUE, error(),
                    "the GLStateManager alpha spelling converges " + where);
            GLSMDepthStencilAlpha.glAlphaFunc(0, Float.NaN);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "an undefined alpha function still wins GL_INVALID_ENUM " + where);

            assertSeeded(where);
            assertEquals(fragmentGeneration, GLStateManager.ctx().fragmentGeneration,
                    "a refused NaN bumps no fragment generation " + where);
            assertEquals(batchGeneration, GLStateManager.ctx().batchStateGeneration,
                    "a refused NaN bumps no batch generation " + where);
            assertEquals(latchVersion, FramebufferClearState.current().version(),
                    "a refused NaN bumps no clear-latch version " + where);
            assertEquals(GL11.GL_NO_ERROR, error(), "the recorded error is read-and-clear");
        }
    }

    @Test
    void infiniteAndBoundaryValuesClampOrLandWithNoError() {
        seed();
        GLSMBlend.glBlendColor(Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.0f, 1.0f);
        GLSMBlend.glClearColor(-2.0f, 3.0f, 0.0f, 1.0f);
        GLSMDepthStencilAlpha.glClearDepth(Double.POSITIVE_INFINITY);
        GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_LESS, Float.POSITIVE_INFINITY);
        assertEquals(GL11.GL_NO_ERROR, error(),
                "infinite values clamp, they do not error");
        assertArrayEquals(new float[] {1.0f, 0.0f, 0.0f, 1.0f},
                query(GL14.GL_BLEND_COLOR), "blend infinities clamp to the ends");
        assertArrayEquals(new float[] {0.0f, 1.0f, 0.0f, 1.0f},
                query(GL11.GL_COLOR_CLEAR_VALUE), "clear values clamp to the ends");
        assertEquals(1.0, GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE),
                "an infinite clear depth clamps to 1");
        assertEquals(GL11.GL_LESS, GLSMQueries.glGetInteger(GL11.GL_ALPHA_TEST_FUNC),
                "the alpha function lands with a clamped reference");
        assertEquals(1.0f, GLSMQueries.glGetFloat(GL11.GL_ALPHA_TEST_REF),
                "an infinite alpha reference clamps to 1");

        GLSMDepthStencilAlpha.glClearDepth(0.0);
        GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_ALWAYS, 0.0f);
        assertEquals(GL11.GL_NO_ERROR, error(), "the 0 boundaries stay valid");
        GLSMDepthStencilAlpha.glClearDepth(1.0);
        GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_ALWAYS, 1.0f);
        assertEquals(GL11.GL_NO_ERROR, error(), "the 1 boundaries stay valid");
    }

    @Test
    void displayListRecordsFirstThenRefusesOnReplay() {
        seed();
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMBlend.glBlendColor(Float.NaN, 0.0f, 0.0f, 0.0f);
        GLSMBlend.glClearColor(0.0f, Float.NaN, 0.0f, 0.0f);
        GLSMDepthStencilAlpha.glClearDepth(Double.NaN);
        GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_LESS, Float.NaN);
        assertEquals(GL11.GL_NO_ERROR, error(),
                "compile-only records NaN silently, with no error at record time");
        DisplayListManager.glEndList();
        assertSeeded("after compile-only recording");
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_VALUE, error(),
                "replay validates and records GL_INVALID_VALUE");
        assertSeeded("after replaying refused NaN calls");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMDepthStencilAlpha.glClearDepth(Double.NaN);
        assertEquals(GL11.GL_INVALID_VALUE, error(),
                "compile-and-execute errors at once");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_VALUE, error(),
                "compile-and-execute errors again on replay");
        assertSeeded("after compile-and-execute refusal");
    }
}
