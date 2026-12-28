package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;
import org.soutalab.facet.vulkan.lane2.RenderStateTable;

/**
 * GL clamps the clear depth, the alpha reference and both depth-range ends
 * to [0, 1] before recording them. The GLSM setters recorded the raw value
 * (only the FramebufferClearState ledger clamped the clear depth), so
 * {@code GL_DEPTH_CLEAR_VALUE} / {@code GL_ALPHA_TEST_REF} /
 * {@code GL_DEPTH_RANGE} answered a value no clear or test ever used, and
 * NaN poisoned the recorded state outright.
 */
final class GLSMDepthAlphaClampContractTest {

    @Test
    void outOfRangeScalarsClampAndNaNLeavesTheRecordedStateStanding() {
        try {
            GLSMDepthStencilAlpha.glClearDepth(0.25);
            GLSMDepthStencilAlpha.glClearDepth(Double.NaN);
            assertEquals(0.25, GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE),
                    "a NaN clear depth must not replace the recorded one");
            GLSMDepthStencilAlpha.glClearDepth(-2.0);
            assertEquals(0.0, GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE),
                    "a clear depth below 0 clamps to 0, as the clear ledger already did");
            GLSMDepthStencilAlpha.glClearDepth(3.0);
            assertEquals(1.0, GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE),
                    "a clear depth above 1 clamps to 1, as the clear ledger already did");
            GLSMDepthStencilAlpha.glClearDepth(Double.POSITIVE_INFINITY);
            assertEquals(1.0, GLSMQueries.glGetDouble(GL11.GL_DEPTH_CLEAR_VALUE));

            GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_GREATER, 0.25f);
            GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_LESS, Float.NaN);
            assertEquals(GL11.GL_GREATER, GLSMQueries.glGetInteger(GL11.GL_ALPHA_TEST_FUNC),
                    "a NaN alpha reference must not move the recorded function either");
            assertEquals(0.25f, GLSMQueries.glGetFloat(GL11.GL_ALPHA_TEST_REF),
                    "a NaN alpha reference must not replace the recorded one");
            GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_GREATER, 2.5f);
            assertEquals(1.0f, GLSMQueries.glGetFloat(GL11.GL_ALPHA_TEST_REF),
                    "an alpha reference above 1 clamps to 1");
            GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_GREATER, -0.5f);
            assertEquals(0.0f, GLSMQueries.glGetFloat(GL11.GL_ALPHA_TEST_REF),
                    "an alpha reference below 0 clamps to 0");

            double[] range = new double[2];
            GLSMDepthStencilAlpha.glDepthRange(0.2, 0.8);
            GLSMDepthStencilAlpha.glDepthRange(Double.NaN, 0.5);
            GLSMQueries.glGetDouble(GL11.GL_DEPTH_RANGE, range);
            assertEquals(0.2, range[0], "a NaN near end must not move the recorded range");
            assertEquals(0.8, range[1], "a NaN near end must not move the far end either");
            GLSMDepthStencilAlpha.glDepthRange(0.5, Double.NaN);
            GLSMQueries.glGetDouble(GL11.GL_DEPTH_RANGE, range);
            assertEquals(0.2, range[0], "a NaN far end must not move the near end either");
            assertEquals(0.8, range[1], "a NaN far end must not move the recorded range");
            GLSMDepthStencilAlpha.glDepthRange(-1.0, 2.0);
            GLSMQueries.glGetDouble(GL11.GL_DEPTH_RANGE, range);
            assertEquals(0.0, range[0], "a near end below 0 clamps to 0");
            assertEquals(1.0, range[1], "a far end above 1 clamps to 1");
        } finally {
            GLSMDepthStencilAlpha.glClearDepth(1.0);
            GLSMDepthStencilAlpha.glAlphaFunc(GL11.GL_ALWAYS, 0.0f);
            GLSMDepthStencilAlpha.glDepthRange(0.0, 1.0);
            // The NaN clear-depth/alpha refusals above record
            // GL_INVALID_VALUE on the shared executor; drain it so the
            // pending error cannot fail a later clean-state assertion.
            DirectGlExecutor.EXECUTOR.getError();
        }
    }

    /**
     * The raw/capture and funnel routes write the alpha pair into mirrors the GLSM
     * setter never touches (Lane 2 table, immediate state, state mirror, capture
     * query record). Those owners clamp/refuse NaN themselves, so a raw
     * {@code glAlphaFunc(GL_GREATER, 2.5f)} cannot leave them reporting 2.5 while
     * {@code GL_ALPHA_TEST_REF} reports 1.0, and NaN moves none of them.
     */
    @Test
    void alphaMirrorsClampAndRefuseNaNOnTheRawRoutes() throws Exception {
        RenderStateTable table = RenderStateTable.current();
        int savedTableFunc = table.alphaFunc();
        float savedTableRef = table.alphaRef();
        Lane2StateMirror mirror = Lane2StateMirror.current();
        int savedMirrorFunc = mirror.alphaFunc();
        float savedMirrorRef = mirror.alphaRef();
        Field installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installed.setAccessible(true);
        Object previousInstalled = installed.get(null);
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        DirectGlCaptureEntry stub = ctor.newInstance();
        installed.set(null, stub);
        Field attribFunc = DirectGlCaptureEntry.class.getDeclaredField("attribAlphaFunc");
        attribFunc.setAccessible(true);
        Field attribRef = DirectGlCaptureEntry.class.getDeclaredField("attribAlphaReference");
        attribRef.setAccessible(true);
        try {
            Lane2ImmediateState immediate = new Lane2ImmediateState();

            table.setAlphaFunc(GL11.GL_GREATER, 2.5f);
            immediate.alphaFunc(GL11.GL_GREATER, 2.5f);
            mirror.setAlphaFunc(GL11.GL_GREATER, 2.5f);
            DirectGlCaptureEntry.noteAlphaFunc(GL11.GL_GREATER, 2.5f);
            assertEquals(1.0f, table.alphaRef(), "the Lane 2 table clamps a raw reference above 1");
            assertEquals(1.0f, immediate.alphaRef(), "the immediate state clamps above 1");
            assertEquals(1.0f, immediate.alphaFuncReference(), "both immediate spellings clamp");
            assertEquals(1.0f, mirror.alphaRef(), "the state mirror clamps above 1");
            assertEquals(1.0f, attribRef.getFloat(stub), "the capture query record clamps above 1");

            table.setAlphaFunc(GL11.GL_GREATER, -0.5f);
            immediate.alphaFunc(GL11.GL_GREATER, -0.5f);
            immediate.alphaFuncReference(2.5f);
            assertEquals(1.0f, immediate.alphaFuncReference(), "the reference-only write clamps above 1");
            immediate.alphaFuncReference(-0.5f);
            mirror.setAlphaFunc(GL11.GL_GREATER, -0.5f);
            DirectGlCaptureEntry.noteAlphaFunc(GL11.GL_GREATER, -0.5f);
            assertEquals(0.0f, table.alphaRef(), "the Lane 2 table clamps a raw reference below 0");
            assertEquals(0.0f, immediate.alphaFuncReference(), "the reference-only write clamps below 0");
            assertEquals(0.0f, mirror.alphaRef(), "the state mirror clamps below 0");
            assertEquals(0.0f, attribRef.getFloat(stub), "the capture query record clamps below 0");

            table.setAlphaFunc(GL11.GL_LESS, Float.NaN);
            immediate.alphaFunc(GL11.GL_LESS, Float.NaN);
            immediate.alphaFuncReference(Float.NaN);
            mirror.setAlphaFunc(GL11.GL_LESS, Float.NaN);
            DirectGlCaptureEntry.noteAlphaFunc(GL11.GL_LESS, Float.NaN);
            assertEquals(GL11.GL_GREATER, table.alphaFunc(), "NaN must not move the table function");
            assertEquals(0.0f, table.alphaRef(), "NaN must not replace the table reference");
            assertEquals(GL11.GL_GREATER, immediate.alphaFunc(), "NaN must not move the immediate function");
            assertEquals(0.0f, immediate.alphaRef(), "NaN must not replace the immediate reference");
            assertEquals(GL11.GL_GREATER, mirror.alphaFunc(), "NaN must not move the mirror function");
            assertEquals(0.0f, mirror.alphaRef(), "NaN must not replace the mirror reference");
            assertEquals(GL11.GL_GREATER, attribFunc.getInt(stub), "NaN must not move the capture function");
            assertEquals(0.0f, attribRef.getFloat(stub), "NaN must not replace the capture reference");
        } finally {
            installed.set(null, previousInstalled);
            table.setAlphaFunc(savedTableFunc, savedTableRef);
            mirror.setAlphaFunc(savedMirrorFunc, savedMirrorRef);
        }
    }
}
