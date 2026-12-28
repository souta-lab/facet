package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.vulkan.GlsmImmediateState;

/**
 * A refused {@code glNewList} records its GL error and opens nothing, and
 * {@code glEndList} with no list open records {@code GL_INVALID_OPERATION}
 * instead of throwing. The manager seat used to accept a name of zero
 * (recording commands into a phantom compile stored under name 0, where
 * no {@code glCallList} can reach them) and any undefined mode (treated
 * as {@code GL_COMPILE} by the record-mode derivation), both with
 * {@code GL_NO_ERROR}; the matching {@code glEndList} after a refused
 * open then had to close that phantom or throw. GL defines a zero name
 * as {@code GL_INVALID_VALUE}, a mode other than {@code GL_COMPILE} /
 * {@code GL_COMPILE_AND_EXECUTE} as {@code GL_INVALID_ENUM} (checked
 * first, so both-bad records the enum error), and {@code glEndList}
 * outside a list as {@code GL_INVALID_OPERATION}. A refusal moves no
 * compilation state: no recorder, no register publish, no cached list,
 * and an enclosing compilation stays the open one. These calls define
 * lists rather than being display-list commands, so there is no
 * compile/replay form; the GLSM, capture-dispatch and direct-manager
 * routes all converge on the one seat. {@code GL_LIST_INDEX} answers 0
 * when none is open, as the capture and hint query routes already do.
 */
final class NewListRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;

    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;
    private LightStateRegister register;
    private int allocated;

    @BeforeEach
    void attach() {
        this.register = new LightStateRegister();
        DirectGlDispatcher.attachRegister(this.register);
        DirectGlExecutor.EXECUTOR.getError();
    }

    @AfterEach
    void cleanup() {
        DisplayListManager.abortIfLeaked();
        if (allocated > 0) {
            GLSMDraws.glDeleteLists(allocated, 1);
            allocated = 0;
        }
        DirectGlDispatcher.attachRegister(null);
        this.register.close();
        GlsmImmediateState.current().discardCompileSave();
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        DirectGlExecutor.EXECUTOR.getError();
    }

    private int allocate() {
        int base = GLSMDraws.glGenLists(1);
        assertTrue(base > 0, "a positive range generates a name");
        allocated = base;
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "glGenLists(1) records no error");
        return base;
    }

    private void assertNothingOpen(String spelling) {
        assertFalse(DisplayListManager.isRecording(), spelling + " opens no recorder");
        assertEquals(0, DisplayListManager.getRecordingListId(),
                spelling + " leaves GL_LIST_INDEX at 0");
        assertEquals(0, DisplayListManager.getListMode(),
                spelling + " leaves GL_LIST_MODE at 0");
        assertEquals(0, register.compilingListId(),
                spelling + " publishes no compiling list");
    }

    @Test
    void zeroNameAndUndefinedModeRefuseInBothCacheModes() {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            int list = allocate();

            for (int mode : new int[] {GL_COMPILE, GL_COMPILE_AND_EXECUTE}) {
                DisplayListManager.glNewList(0, mode);
                assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "glNewList(0, mode) records GL_INVALID_VALUE (BYPASS_CACHE=" + bypass + ")");
                assertNothingOpen("glNewList(0, mode)");
                assertFalse(DisplayListManager.displayListExists(0),
                        "no list is stored under name 0");
            }

            for (int mode : new int[] {0, 0x1302, -1, GL11.GL_TRIANGLES}) {
                DisplayListManager.glNewList(list, mode);
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "glNewList(list, " + mode + ") records GL_INVALID_ENUM (BYPASS_CACHE=" + bypass + ")");
                assertNothingOpen("glNewList(list, undefined mode)");
                assertFalse(DisplayListManager.displayListExists(list),
                        "a refused open stores no list under the name");
                assertTrue(GLSMDraws.glIsList(list),
                        "a refused open leaves the generated name allocated");
            }

            DisplayListManager.glNewList(0, 0);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "both-bad records the enum error first");
            assertNothingOpen("glNewList(0, 0)");

            GLSMDraws.glDeleteLists(list, 1);
            allocated = 0;
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "cleanup delete records no error");
        }
    }

    @Test
    void endListWithNoListOpenRecordsInvalidOperation() {
        assertNothingOpen("idle state");
        DisplayListManager.glEndList();
        assertEquals(GL11.GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                "glEndList with none open records GL_INVALID_OPERATION");
        assertNothingOpen("glEndList with none open");

        GLSMDraws.glEndList();
        assertEquals(GL11.GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                "the GLSM route records the same error");
        assertNothingOpen("GLSM glEndList with none open");

        // The close that matches a refused open errors the same way and
        // still opens/stores nothing.
        DisplayListManager.glNewList(0, GL_COMPILE);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "the refused open records GL_INVALID_VALUE");
        DisplayListManager.glEndList();
        assertEquals(GL11.GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                "its matching close records GL_INVALID_OPERATION");
        assertNothingOpen("refused open/close pair");
    }

    @Test
    void validModesStillOpenAndClose() {
        GLStateManager.BYPASS_CACHE = false;
        int list = allocate();
        for (int mode : new int[] {GL_COMPILE, GL_COMPILE_AND_EXECUTE}) {
            DisplayListManager.glNewList(list, mode);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a valid mode records no error");
            assertTrue(DisplayListManager.isRecording(), "a valid mode opens the recorder");
            assertEquals(list, DisplayListManager.getRecordingListId(),
                    "GL_LIST_INDEX names the open list");
            assertEquals(mode, DisplayListManager.getListMode(),
                    "GL_LIST_MODE names the open mode");
            assertEquals(list, register.compilingListId(),
                    "the register publishes the open list");
            assertEquals(list, GLSMQueries.glGetInteger(GL11.GL_LIST_INDEX),
                    "the GLSM query names the open list");
            assertEquals(mode, GLSMQueries.glGetInteger(GL11.GL_LIST_MODE),
                    "the GLSM query names the open mode");
            DisplayListManager.glEndList();
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "closing a valid list records no error");
            assertNothingOpen("closed valid list");
            assertTrue(DisplayListManager.displayListExists(list),
                    "the closed list is stored under its name");
            assertEquals(0, GLSMQueries.glGetInteger(GL11.GL_LIST_INDEX),
                    "GL_LIST_INDEX answers 0 once closed");
            assertEquals(0, GLSMQueries.glGetInteger(GL11.GL_LIST_MODE),
                    "GL_LIST_MODE answers 0 once closed");
        }
    }

    @Test
    void refusedNestedOpenLeavesTheEnclosingListOpen() {
        int outer = allocate();
        DisplayListManager.glNewList(outer, GL_COMPILE);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "the outer open records no error");

        DisplayListManager.glNewList(0, GL_COMPILE);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "a refused nested open records GL_INVALID_VALUE");
        assertTrue(DisplayListManager.isRecording(), "the outer recorder stays open");
        assertEquals(outer, DisplayListManager.getRecordingListId(),
                "the outer list stays the compiling one");
        assertEquals(GL_COMPILE, DisplayListManager.getListMode(),
                "the outer mode stays current");
        assertEquals(outer, register.compilingListId(),
                "the register still publishes the outer list");

        DisplayListManager.glNewList(outer, 0);
        assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                "a refused nested mode records GL_INVALID_ENUM");
        assertEquals(outer, DisplayListManager.getRecordingListId(),
                "the outer list is still the compiling one");

        DisplayListManager.glEndList();
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "one close closes the outer list");
        assertNothingOpen("outer list closed");
        assertTrue(DisplayListManager.displayListExists(outer),
                "the outer list is stored");
    }

    @Test
    void captureDispatchConvergesWithTheSeat() throws Exception {
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        DirectGlCaptureEntry entry = ctor.newInstance();
        Method dispatch = DirectGlCaptureEntry.class
                .getDeclaredMethod("dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        Map<String, Integer> ids = DirectGlCaptureEntry.ids();

        long[] args = new long[16];
        args[0] = 0;
        args[1] = GL_COMPILE;
        dispatch.invoke(entry, DirectGlCaptureEntry.row(ids.get("glNewList")), args);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "capture glNewList(0, GL_COMPILE) records GL_INVALID_VALUE");
        assertNothingOpen("capture glNewList(0, GL_COMPILE)");

        int list = allocate();
        args[0] = list;
        args[1] = 0;
        dispatch.invoke(entry, DirectGlCaptureEntry.row(ids.get("glNewList")), args);
        assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                "capture glNewList(list, 0) records GL_INVALID_ENUM");
        assertNothingOpen("capture glNewList(list, 0)");
        assertFalse(DisplayListManager.displayListExists(list),
                "a refused capture open stores no list");

        dispatch.invoke(entry, DirectGlCaptureEntry.row(ids.get("glEndList")), args);
        assertEquals(GL11.GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                "capture glEndList with none open records GL_INVALID_OPERATION");
        assertNothingOpen("capture glEndList with none open");
    }
}
