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
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.glcompat.recording.ImmediateModeRecorder;

/**
 * A refused {@code glBegin}/{@code glEnd} records its GL error and moves
 * no state: an undefined primitive mode is {@code GL_INVALID_ENUM}, a
 * nested {@code glBegin} and a {@code glEnd} with no open pair are
 * {@code GL_INVALID_OPERATION}. The seat previously opened the
 * tessellator for any mode (baking a bogus primitive into a compiling
 * display list), reset it on a nested {@code glBegin} (silently
 * discarding the open primitive's vertices), and let a stray
 * {@code glEnd} throw {@code IllegalStateException} out of the GL call,
 * with {@code glGetError} reporting {@code GL_NO_ERROR} throughout.
 * Immediate geometry is captured at compile time rather than recorded
 * as a display-list command, so a refused call inside {@code GL_COMPILE}
 * records its error at once and bakes no draw; there is no replay
 * re-entry to defer it to.
 */
final class BeginEndRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780349;

    private DirectGlCaptureEntry previousEntry;
    private DirectGlCaptureEntry stub;
    private Field installedField;
    private Thread savedHolder;
    private boolean savedBypass;
    private boolean savedUnit23;

    private static int error() {
        return DirectGlExecutor.EXECUTOR.getError();
    }

    @BeforeEach
    void saveAndInstall() throws Exception {
        savedHolder = GLStateManager.getDrawableGLHolder();
        savedBypass = GLStateManager.BYPASS_CACHE;
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        savedUnit23 = GLStateManager.ctx().unit23TexCoordSetDuringDraw;
        // Normalise the shared tessellator: an empty begin/end pair leaves it not drawing,
        // and the reset empties it, so a compiling list's capture callback cannot bake a
        // stale draw left by an earlier test into this test's list at glEndList.
        if (ImmediateModeRecorder.isDrawing()) {
            ImmediateModeRecorder.end();
        }
        ImmediateModeRecorder.reset();
        error();

        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        installedField = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installedField.setAccessible(true);
        previousEntry = (DirectGlCaptureEntry) installedField.get(null);
        stub = ctor.newInstance();
        installedField.set(null, stub);
    }

    @AfterEach
    void restore() throws Exception {
        try {
            if (ImmediateModeRecorder.isDrawing()) {
                ImmediateModeRecorder.end();
            }
            ImmediateModeRecorder.reset();
            DisplayListManager.glDeleteLists(LIST_ID, 1);
            DisplayListManager.abortIfLeaked();
            GLStateManager.ctx().unit23TexCoordSetDuringDraw = savedUnit23;
            error();
        } finally {
            installedField.set(null, previousEntry);
            GLStateManager.BYPASS_CACHE = savedBypass;
            GLStateManager.setDrawableGLHolder(savedHolder);
        }
    }

    @Test
    void undefinedModeRecordsInvalidEnumAndOpensNothingInBothCacheModes() throws Exception {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            final String where = "(BYPASS_CACHE=" + bypass + ")";
            GLStateManager.ctx().unit23TexCoordSetDuringDraw = true;

            // Just outside the defined GL_POINTS..GL_POLYGON block on both
            // sides, a defined non-primitive enum, and the raw capture route.
            GLSMDraws.glBegin(GL11.GL_POINTS - 1);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "mode below GL_POINTS records GL_INVALID_ENUM " + where);
            GLSMDraws.glBegin(GL11.GL_POLYGON + 1);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "mode above GL_POLYGON records GL_INVALID_ENUM " + where);
            GLStateManager.glBegin(GL11.GL_TEXTURE_2D);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "a defined non-primitive enum records GL_INVALID_ENUM " + where);
            dispatch("glBegin", 0x1234);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "the raw capture route records GL_INVALID_ENUM " + where);

            assertFalse(ImmediateModeRecorder.isDrawing(),
                    "a refused glBegin opens no primitive " + where);
            assertTrue(GLStateManager.ctx().unit23TexCoordSetDuringDraw,
                    "a refused glBegin moves no texcoord flag " + where);
            assertEquals(GL11.GL_NO_ERROR, error(), "the recorded error is read-and-clear");
        }
    }

    @Test
    void nestedBeginAndStrayEndRecordInvalidOperationAndKeepTheOpenPrimitive() throws Exception {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            final String where = "(BYPASS_CACHE=" + bypass + ")";

            // A stray glEnd, through the seat and the raw capture route:
            // GL_INVALID_OPERATION, no throw, still not drawing.
            GLSMDraws.glEnd();
            assertEquals(GL11.GL_INVALID_OPERATION, error(),
                    "glEnd with no glBegin records GL_INVALID_OPERATION " + where);
            dispatch("glEnd");
            assertEquals(GL11.GL_INVALID_OPERATION, error(),
                    "the raw capture glEnd records GL_INVALID_OPERATION " + where);
            assertFalse(ImmediateModeRecorder.isDrawing(),
                    "a stray glEnd opens nothing " + where);

            // Open a quad, emit one vertex, then nest: the refusal keeps
            // the open primitive's mode and vertices.
            GLSMDraws.glBegin(GL11.GL_QUADS);
            GLSMDraws.glVertex3f(1f, 2f, 3f);
            assertEquals(GL11.GL_NO_ERROR, error(), "a valid glBegin records no error " + where);
            GLSMDraws.glBegin(GL11.GL_TRIANGLES);
            assertEquals(GL11.GL_INVALID_OPERATION, error(),
                    "a nested glBegin records GL_INVALID_OPERATION " + where);
            assertTrue(ImmediateModeRecorder.isDrawing(),
                    "the open primitive survives a nested glBegin " + where);
            assertEquals(GL11.GL_QUADS,
                    ImmediateModeRecorder.getInternalTessellator().getDrawMode(),
                    "the open primitive keeps its mode " + where);
            assertEquals(1, ImmediateModeRecorder.getInternalTessellator().getVertexCount(),
                    "the open primitive keeps its vertices " + where);

            // An undefined mode inside the pair is the enum error first,
            // and still moves nothing.
            GLSMDraws.glBegin(0x1234);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "an undefined nested mode records GL_INVALID_ENUM " + where);
            assertEquals(1, ImmediateModeRecorder.getInternalTessellator().getVertexCount(),
                    "an undefined nested mode keeps the vertices " + where);

            GLSMDraws.glEnd();
            assertEquals(GL11.GL_NO_ERROR, error(), "the matching glEnd records no error " + where);
            assertFalse(ImmediateModeRecorder.isDrawing(),
                    "the matching glEnd closes the pair " + where);
        }
    }

    @Test
    void validBoundaryModesStillOpenAndClose() {
        for (int mode : new int[] {GL11.GL_POINTS, GL11.GL_POLYGON}) {
            GLSMDraws.glBegin(mode);
            assertTrue(ImmediateModeRecorder.isDrawing(), "valid mode " + mode + " opens");
            assertEquals(mode, ImmediateModeRecorder.getInternalTessellator().getDrawMode(),
                    "valid mode " + mode + " lands");
            assertEquals(GL11.GL_NO_ERROR, error(), "valid mode " + mode + " records no error");
            GLSMDraws.glEnd();
            assertFalse(ImmediateModeRecorder.isDrawing(), "valid mode " + mode + " closes");
            assertEquals(GL11.GL_NO_ERROR, error(), "closing mode " + mode + " records no error");
        }
    }

    @Test
    void refusedBeginInsideCompileBakesNoDrawAndErrorsAtOnce() {
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMDraws.glBegin(0x1234);
        assertEquals(GL11.GL_INVALID_ENUM, error(),
                "a refused glBegin inside GL_COMPILE records GL_INVALID_ENUM at once");
        assertFalse(ImmediateModeRecorder.isDrawing(),
                "a refused glBegin inside GL_COMPILE opens no primitive to bake");
        GLSMDraws.glEnd();
        assertEquals(GL11.GL_INVALID_OPERATION, error(),
                "the matching glEnd is a stray glEnd and records GL_INVALID_OPERATION");
        DisplayListManager.glEndList();
        assertEquals(GL11.GL_NO_ERROR, error(), "glEndList itself records no error");

        // Replay draws nothing the refused pair would have baked and
        // records no second error: the geometry was never captured.
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_NO_ERROR, error(), "replay of the refused pair records no error");
        assertFalse(ImmediateModeRecorder.isDrawing(), "replay opens no primitive");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMDraws.glBegin(GL11.GL_QUADS);
        GLSMDraws.glVertex3f(0f, 0f, 0f);
        GLSMDraws.glBegin(GL11.GL_TRIANGLES);
        assertEquals(GL11.GL_INVALID_OPERATION, error(),
                "a nested glBegin inside GL_COMPILE_AND_EXECUTE records GL_INVALID_OPERATION");
        assertEquals(1, ImmediateModeRecorder.getInternalTessellator().getVertexCount(),
                "the compiling primitive keeps its vertices");
        GLSMDraws.glEnd();
        assertEquals(GL11.GL_NO_ERROR, error(), "the valid compiling pair records no error");
        // Abort instead of glEndList: closing a list that holds a valid draw builds its
        // baked VBOs through native GL, which a headless test JVM cannot do.
        DisplayListManager.abortIfLeaked();
        org.soutalab.facet.vulkan.GlsmImmediateState.current().discardCompileSave();
    }

    private void dispatch(String name, long... callArgs) throws Exception {
        var dispatch = DirectGlCaptureEntry.class.getDeclaredMethod(
                "dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        long[] args = new long[16];
        System.arraycopy(callArgs, 0, args, 0, callArgs.length);
        dispatch.invoke(stub, DirectGlCaptureEntry.row(
                DirectGlCaptureEntry.ids().get(name)), args);
    }
}
