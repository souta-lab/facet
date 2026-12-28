package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL14;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.glcompat.ffp.VAOManager;

/**
 * A refused {@code glGetPointerv} pname records {@code GL_INVALID_ENUM}.
 * Only the eight conventional client-array pointer pnames and the
 * feedback/selection buffer pointer pnames are defined for this query; the
 * GLSM seat answered null for everything else (an undefined enum, a
 * client-array size/type/stride/binding pname,
 * {@code GL_VERTEX_ATTRIB_ARRAY_POINTER}) and recorded no error, the
 * transformer route wrote a silent 0, and the capture route dropped the
 * call entirely, so {@code glGetError} answered {@code GL_NO_ERROR} for a
 * call GL defines as an error on every route. A getter is an immediate
 * query, not a display-list command, so the refusal errors at once inside
 * {@code GL_COMPILE} and replay records nothing; a refused raw call writes
 * nothing into the caller's slot. The defined pnames still answer with no
 * error, including an address-form client pointer, which the query used
 * to miss because it read only {@code offset}.
 */
final class GetPointerRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    private static final int GL_FEEDBACK_BUFFER_POINTER = 0x0DF0;
    private static final int GL_SELECTION_BUFFER_POINTER = 0x0DF3;
    private static final int GL_VERTEX_ATTRIB_ARRAY_POINTER = 0x8645;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780271;

    private static Object savedInstalledEntry;
    private final boolean savedBypassCache = GLStateManager.BYPASS_CACHE;
    private final int savedClientActiveTextureUnit = GLStateManager.ctx().clientActiveTextureUnit;

    @AfterEach
    void cleanup() throws Exception {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        GLStateManager.ctx().clientActiveTextureUnit = savedClientActiveTextureUnit;
        GLStateManager.BYPASS_CACHE = savedBypassCache;
        uninstallEntry();
        DirectGlExecutor.EXECUTOR.getError();
    }

    private void assertRefused(String spelling) {
        assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                spelling + " records GL_INVALID_ENUM");
    }

    @Test
    void undefinedPnamesRecordInvalidEnumInBothCacheModes() {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            DirectGlExecutor.EXECUTOR.getError();
            for (int bad : new int[] {0, -1, GL11.GL_VERTEX_ARRAY, GL11.GL_VERTEX_ARRAY_SIZE,
                    GL11.GL_VERTEX_ARRAY_TYPE, GL11.GL_VERTEX_ARRAY_STRIDE,
                    GL11.GL_TEXTURE_COORD_ARRAY_SIZE, GL_VERTEX_ATTRIB_ARRAY_POINTER,
                    GL_FEEDBACK_BUFFER_POINTER - 1, GL_SELECTION_BUFFER_POINTER + 1}) {
                assertNull(GLSMVertexInput.glGetPointer(bad, 8),
                        "a refused pname answers null (BYPASS_CACHE=" + bypass + ")");
                assertRefused("glGetPointer pname " + bad + " (BYPASS_CACHE=" + bypass + ")");
                assertEquals(-1L, GLSMVertexInput.glGetPointerv(bad),
                        "the raw-route seat refuses pname " + bad);
                assertRefused("glGetPointerv pname " + bad + " (BYPASS_CACHE=" + bypass + ")");
            }
        }
    }

    @Test
    void definedPnamesAnswerWithNoError() {
        DirectGlExecutor.EXECUTOR.getError();
        for (int pname : new int[] {GL11.GL_VERTEX_ARRAY_POINTER, GL11.GL_NORMAL_ARRAY_POINTER,
                GL11.GL_COLOR_ARRAY_POINTER, GL11.GL_INDEX_ARRAY_POINTER,
                GL11.GL_TEXTURE_COORD_ARRAY_POINTER, GL11.GL_EDGE_FLAG_ARRAY_POINTER,
                GL14.GL_SECONDARY_COLOR_ARRAY_POINTER, GL14.GL_FOG_COORDINATE_ARRAY_POINTER,
                GL_FEEDBACK_BUFFER_POINTER, GL_SELECTION_BUFFER_POINTER}) {
            GLSMVertexInput.glGetPointer(pname, 8);
            GLSMVertexInput.glGetPointerv(pname);
        }
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "defined pointer pnames record no error");
        assertEquals(0L, GLSMVertexInput.glGetPointerv(GL_FEEDBACK_BUFFER_POINTER),
                "the defined-but-untracked feedback pointer answers 0");
        assertEquals(0L, GLSMVertexInput.glGetPointerv(GL_SELECTION_BUFFER_POINTER),
                "the defined-but-untracked selection pointer answers 0");
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "feedback/selection pointers are accepted, not refused as undefined");
    }

    @Test
    void addressFormClientPointerIsAnswered() {
        VAOManager.Attrib attrib = GLStateManager.ctx().vaos.conventional(VAOManager.CONV_POSITION);
        if (attrib == null) {
            // No VAO bound in this JVM order: the defined pname answers 0.
            assertEquals(0L, GLSMVertexInput.glGetPointerv(GL11.GL_VERTEX_ARRAY_POINTER));
            return;
        }
        ByteBuffer savedPointer = attrib.clientPointer;
        long savedAddress = attrib.clientAddress;
        long savedOffset = attrib.offset;
        try {
            attrib.clientPointer = null;
            attrib.clientAddress = 0x12345000L;
            attrib.offset = 0x99L;
            DirectGlExecutor.EXECUTOR.getError();
            assertEquals(0x12345000L, GLSMVertexInput.glGetPointerv(GL11.GL_VERTEX_ARRAY_POINTER),
                    "an address-form client pointer is the answered address, not the offset");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a defined pointer query records no error");
        } finally {
            attrib.clientPointer = savedPointer;
            attrib.clientAddress = savedAddress;
            attrib.offset = savedOffset;
        }
    }

    @Test
    void captureRouteWritesDefinedAnswerAndNothingForRefused() throws Exception {
        installEntry();
        ByteBuffer out = MemoryUtil.memAlloc(8);
        try {
            long addr = MemoryUtil.memAddress(out);
            DirectGlExecutor.EXECUTOR.getError();

            MemoryUtil.memPutLong(addr, 0x5EEDL);
            call("glGetPointerv", 0, addr);
            assertEquals(0x5EEDL, MemoryUtil.memGetLong(addr),
                    "a refused capture pname writes nothing into the caller's slot");
            assertRefused("capture glGetPointerv undefined pname");

            MemoryUtil.memPutLong(addr, 0x5EEDL);
            call("glGetPointerv", GL_VERTEX_ATTRIB_ARRAY_POINTER, addr);
            assertEquals(0x5EEDL, MemoryUtil.memGetLong(addr),
                    "GL_VERTEX_ATTRIB_ARRAY_POINTER is refused here, slot untouched");
            assertRefused("capture glGetPointerv GL_VERTEX_ATTRIB_ARRAY_POINTER");

            MemoryUtil.memPutLong(addr, 0x5EEDL);
            call("glGetPointerv", GL_FEEDBACK_BUFFER_POINTER, addr);
            assertEquals(0L, MemoryUtil.memGetLong(addr),
                    "a defined capture pname writes its answered address");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a defined capture pname records no error");
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    @Test
    void refusalInsideDisplayListCompileErrorsAtOnce() {
        DirectGlExecutor.EXECUTOR.getError();

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        assertNull(GLSMVertexInput.glGetPointer(0, 8));
        assertRefused("glGetPointer undefined pname inside GL_COMPILE");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "a getter is not compiled, so replay records nothing");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        assertNull(GLSMVertexInput.glGetPointer(GL11.GL_VERTEX_ARRAY_SIZE, 8));
        assertRefused("glGetPointer size pname inside GL_COMPILE_AND_EXECUTE");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "replaying the list does not record the refusal again");
    }

    // Same reflection harness as CaptureFloatStateRouteContractTest.
    private static void installEntry() throws Exception {
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        Field installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installed.setAccessible(true);
        savedInstalledEntry = installed.get(null);
        installed.set(null, ctor.newInstance());
    }

    private static void uninstallEntry() throws Exception {
        Field installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installed.setAccessible(true);
        installed.set(null, savedInstalledEntry);
        savedInstalledEntry = null;
    }

    private static void call(String name, long... callArgs) throws Exception {
        Method dispatch = DirectGlCaptureEntry.class.getDeclaredMethod(
                "dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        long[] args = new long[16];
        System.arraycopy(callArgs, 0, args, 0, callArgs.length);
        dispatch.invoke(DirectGlCaptureEntry.installed(),
                DirectGlCaptureEntry.row(DirectGlCaptureEntry.ids().get(name)), args);
    }
}
