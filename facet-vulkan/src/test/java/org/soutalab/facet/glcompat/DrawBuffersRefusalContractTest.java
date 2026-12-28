package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.IntBuffer;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.glcompat.dsa.DSAARB;
import org.soutalab.facet.glcompat.dsa.DSAUnsupported;

/**
 * Refusal contract for glDrawBuffers (plural): every element must name
 * a buffer the draw seat accepts, and the same non-GL_NONE buffer may
 * not be listed twice. An undefined element records GL_INVALID_ENUM
 * and a duplicate records GL_INVALID_OPERATION, with the recorded
 * selection, the GL_DRAW_BUFFER answer and the batch-state generation
 * all standing, on the scalar, IntBuffer and int[] forms, the named
 * DSA routes and the capture route alike. GL_NONE may repeat, and
 * GL_BACK and the boundary colour attachments stay accepted. Display
 * lists record first: GL_COMPILE records silently and errors on
 * replay, GL_COMPILE_AND_EXECUTE errors at once and again on replay.
 * A list longer than the advertised GL_MAX_DRAW_BUFFERS (8) is
 * GL_INVALID_VALUE on count alone, before any element is read, on
 * every form and route; exactly eight stays accepted.
 */
final class DrawBuffersRefusalContractTest {

    private static final int GL_NONE = 0;
    private static final int GL_FRONT = 0x0404;
    private static final int GL_BACK = 0x0405;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_INVALID_OPERATION = 0x0502;
    private static final int GL_INVALID_VALUE = 0x0501;
    private static final int GL_NO_ERROR = 0;
    private static final int GL_DRAW_BUFFER = 0x0C01;
    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    private static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    private static final int GL_DRAW_FRAMEBUFFER = 0x8CA9;
    private static final int BAD = 0x1234;

    private static final class CaptureHarness implements AutoCloseable {
        private final DirectGlCaptureEntry stub;
        private final Field installed;
        private final DirectGlCaptureEntry previous;

        CaptureHarness() throws Exception {
            var constructor = DirectGlCaptureEntry.class.getDeclaredConstructor();
            constructor.setAccessible(true);
            this.stub = constructor.newInstance();
            this.installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
            this.installed.setAccessible(true);
            this.previous = (DirectGlCaptureEntry) this.installed.get(null);
            this.installed.set(null, this.stub);
        }

        void call(String name, long... callArgs) throws Exception {
            Method dispatch = DirectGlCaptureEntry.class.getDeclaredMethod(
                    "dispatchArgs", GlFn.class, long[].class);
            dispatch.setAccessible(true);
            long[] args = new long[16];
            System.arraycopy(callArgs, 0, args, 0, callArgs.length);
            dispatch.invoke(this.stub, DirectGlCaptureEntry.row(DirectGlCaptureEntry.ids().get(name)), args);
        }

        @Override
        public void close() throws Exception {
            this.installed.set(null, this.previous);
        }
    }

    /** Saved process-wide state every test here touches, restored in finally. */
    private static final class Saved implements AutoCloseable {
        private final Thread holder = GLStateManager.getDrawableGLHolder();
        private final boolean bypass = GLStateManager.BYPASS_CACHE;
        private final int drawFramebuffer = GLSMFramebuffer.getDrawFramebuffer();
        private int defaultDrawBuffer;

        Saved() {
            GLStateManager.setDrawableGLHolder(Thread.currentThread());
            GLStateManager.BYPASS_CACHE = false;
            GLSMFramebuffer.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
            this.defaultDrawBuffer = GLSMQueries.glGetInteger(GL_DRAW_BUFFER);
            GLSMFramebuffer.glDrawBuffer(GL_BACK);
            DirectGlExecutor.EXECUTOR.getError();
        }

        @Override
        public void close() {
            try {
                GLSMFramebuffer.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
                GLSMFramebuffer.glDrawBuffer(this.defaultDrawBuffer);
                if (this.drawFramebuffer != 0) {
                    GLSMFramebuffer.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, this.drawFramebuffer);
                }
            } finally {
                GLStateManager.BYPASS_CACHE = this.bypass;
                GLStateManager.setDrawableGLHolder(this.holder);
                DirectGlExecutor.EXECUTOR.getError();
            }
        }
    }

    @Test
    void undefinedAndDuplicateBuffersAreRefusedOnEveryForm() throws Exception {
        try (Saved saved = new Saved()) {
            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                GLSMFramebuffer.glDrawBuffer(GL_BACK);
                DirectGlExecutor.EXECUTOR.getError();
                int generation = GLStateManager.ctx().batchStateGeneration;

                GLSMFramebuffer.glDrawBuffers(BAD);
                assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "scalar undefined buffer records GL_INVALID_ENUM");
                GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(new int[] {GL_FRONT, BAD}));
                assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "an undefined element anywhere refuses the whole list");
                GLSMFramebuffer.glDrawBuffers(new int[] {BAD});
                assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "int[] undefined buffer records GL_INVALID_ENUM");
                GLSMFramebuffer.glDrawBuffers(new int[] {GL_COLOR_ATTACHMENT0 + 32});
                assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "one past the last colour attachment is undefined");
                GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(
                        new int[] {GL_COLOR_ATTACHMENT0, GL_NONE, GL_COLOR_ATTACHMENT0}));
                assertEquals(GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                        "the same buffer listed twice records GL_INVALID_OPERATION");
                assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                        "a refused list leaves the selection standing");
                assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                        "a refused list moves no generation");

                GLSMFramebuffer.glDrawBuffers(new int[] {GL_NONE, GL_NONE, GL_BACK});
                assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "GL_NONE may repeat and GL_BACK stays accepted");
                assertEquals(GL_NONE, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                        "the first listed buffer is the selection");
                GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(
                        new int[] {GL_COLOR_ATTACHMENT0 + 31, GL_NONE, GL_COLOR_ATTACHMENT0}));
                assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "boundary colour attachments stay accepted");
                assertEquals(GL_COLOR_ATTACHMENT0 + 31, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
                GLSMFramebuffer.glDrawBuffer(GL_BACK);
                DirectGlExecutor.EXECUTOR.getError();
            }
        }
    }

    @Test
    void refusedListLeavesBoundFboSelectionStanding() {
        try (Saved saved = new Saved()) {
            int framebuffer = GLSMFramebuffer.glGenFramebuffers();
            try {
                GLSMFramebuffer.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                GLSMFramebuffer.glDrawBuffers(new int[] {GL_COLOR_ATTACHMENT0 + 1, GL_NONE});
                assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError());
                int generation = GLStateManager.ctx().batchStateGeneration;
                GLSMFramebuffer.glDrawBuffers(new int[] {GL_COLOR_ATTACHMENT0 + 2, BAD});
                assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError());
                assertEquals(GL_COLOR_ATTACHMENT0 + 1, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                        "a refused list leaves the FBO selection standing");
                assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                        "a refused list moves no generation on an FBO either");
            } finally {
                GLSMFramebuffer.glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
                GLSMFramebuffer.glDeleteFramebuffers(framebuffer);
            }
        }
    }

    @Test
    void namedDsaAndCaptureRoutesRefuseTheSameWay() throws Exception {
        try (Saved saved = new Saved()) {
            int generation = GLStateManager.ctx().batchStateGeneration;
            new DSAARB().drawBuffers(0, IntBuffer.wrap(new int[] {BAD}));
            assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "the DSA named route records GL_INVALID_ENUM");
            new DSAUnsupported().drawBuffers(0, IntBuffer.wrap(
                    new int[] {GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT0}));
            assertEquals(GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                    "the bind-based DSA fallback records GL_INVALID_OPERATION");
            assertEquals(0, GLSMFramebuffer.getDrawFramebuffer(),
                    "a refused DSA list does not bind its framebuffer");
            GLSMFramebuffer.glNamedFramebufferDrawBuffers(0, IntBuffer.wrap(new int[] {GL_FRONT}));
            assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "a defined named list still lands");
            assertEquals(GL_FRONT, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
            GLSMFramebuffer.glDrawBuffer(GL_BACK);
            DirectGlExecutor.EXECUTOR.getError();
            generation = GLStateManager.ctx().batchStateGeneration;

            IntBuffer bad = MemoryUtil.memAllocInt(2);
            try {
                bad.put(0, GL_FRONT).put(1, BAD);
                try (CaptureHarness capture = new CaptureHarness()) {
                    capture.call("glDrawBuffers", 2L, MemoryUtil.memAddress(bad));
                }
            } finally {
                MemoryUtil.memFree(bad);
            }
            assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "captured glDrawBuffers records GL_INVALID_ENUM");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                    "captured refusal leaves the selection standing");
            assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                    "captured refusal moves no generation");
        }
    }

    @Test
    void refusedListCompilesSilentlyAndRecordsOnReplay() {
        int compileListId = 780271;
        int compileAndExecuteListId = 780272;
        try (Saved saved = new Saved()) {
            int generation = GLStateManager.ctx().batchStateGeneration;
            DisplayListManager.glNewList(compileListId, GL_COMPILE);
            GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(
                    new int[] {GL_COLOR_ATTACHMENT0, GL_COLOR_ATTACHMENT0}));
            DisplayListManager.glEndList();
            assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "compiling a refused list records no error");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                    "compiling a refused list leaves the selection standing");
            DisplayListManager.glCallList(compileListId);
            assertEquals(GL_INVALID_OPERATION, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying a duplicated list records GL_INVALID_OPERATION");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));

            DisplayListManager.glNewList(compileAndExecuteListId, GL_COMPILE_AND_EXECUTE);
            GLSMFramebuffer.glDrawBuffers(new int[] {GL_FRONT, BAD});
            DisplayListManager.glEndList();
            assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "compile-and-execute records GL_INVALID_ENUM at once");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
            DisplayListManager.glCallList(compileAndExecuteListId);
            assertEquals(GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying the compile-and-execute list records GL_INVALID_ENUM again");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
            assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                    "a refused list moves no generation at compile or replay");
        } finally {
            DisplayListManager.glDeleteLists(compileListId, 1);
            DisplayListManager.glDeleteLists(compileAndExecuteListId, 1);
            DisplayListManager.abortIfLeaked();
        }
    }

    @Test
    void overLongListIsRefusedOnCountAloneOnEveryRoute() throws Exception {
        int compileListId = 780273;
        int compileAndExecuteListId = 780274;
        try (Saved saved = new Saved()) {
            int[] nineNone = new int[9];
            int[] eightAttachments = new int[8];
            for (int i = 0; i < eightAttachments.length; i++) {
                eightAttachments[i] = GL_COLOR_ATTACHMENT0 + i;
            }
            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                GLSMFramebuffer.glDrawBuffer(GL_BACK);
                DirectGlExecutor.EXECUTOR.getError();
                int generation = GLStateManager.ctx().batchStateGeneration;

                GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(nineNone));
                assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "nine entries record GL_INVALID_VALUE even when every entry is GL_NONE");
                GLSMFramebuffer.glDrawBuffers(nineNone);
                assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "int[] over-long list records GL_INVALID_VALUE");
                int[] nineWithBad = nineNone.clone();
                nineWithBad[8] = BAD;
                GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(nineWithBad));
                assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "the count refusal decides before elements are read");
                GLSMFramebuffer.glDrawBuffers(-1, IntBuffer.allocate(0));
                assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "a negative count records GL_INVALID_VALUE");
                new DSAARB().drawBuffers(0, IntBuffer.wrap(nineNone));
                assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "the DSA named route records GL_INVALID_VALUE");
                new DSAUnsupported().drawBuffers(0, IntBuffer.wrap(nineNone));
                assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                        "the bind-based DSA fallback records GL_INVALID_VALUE");
                assertEquals(0, GLSMFramebuffer.getDrawFramebuffer(),
                        "a refused over-long DSA list does not bind its framebuffer");
                assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                        "a refused over-long list leaves the selection standing");
                assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                        "a refused over-long list moves no generation");

                GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(eightAttachments));
                assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "exactly GL_MAX_DRAW_BUFFERS entries stay accepted");
                assertEquals(GL_COLOR_ATTACHMENT0, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
                GLSMFramebuffer.glDrawBuffer(GL_BACK);
                DirectGlExecutor.EXECUTOR.getError();
            }

            int generation = GLStateManager.ctx().batchStateGeneration;
            IntBuffer nine = MemoryUtil.memAllocInt(9);
            try {
                for (int i = 0; i < 9; i++) {
                    nine.put(i, GL_NONE);
                }
                try (CaptureHarness capture = new CaptureHarness()) {
                    capture.call("glDrawBuffers", 9L, MemoryUtil.memAddress(nine));
                    assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                            "captured over-long glDrawBuffers records GL_INVALID_VALUE");
                    capture.call("glDrawBuffers", -1L, MemoryUtil.memAddress(nine));
                    assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                            "captured negative-count glDrawBuffers records GL_INVALID_VALUE");
                }
            } finally {
                MemoryUtil.memFree(nine);
            }
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                    "captured count refusal leaves the selection standing");
            assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                    "captured count refusal moves no generation");

            DisplayListManager.glNewList(compileListId, GL_COMPILE);
            GLSMFramebuffer.glDrawBuffers(IntBuffer.wrap(nineNone));
            DisplayListManager.glEndList();
            assertEquals(GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "compiling an over-long list records no error");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER),
                    "compiling an over-long list leaves the selection standing");
            DisplayListManager.glCallList(compileListId);
            assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying an over-long list records GL_INVALID_VALUE, not a clamped prefix");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));

            DisplayListManager.glNewList(compileAndExecuteListId, GL_COMPILE_AND_EXECUTE);
            GLSMFramebuffer.glDrawBuffers(nineNone);
            DisplayListManager.glEndList();
            assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "compile-and-execute records GL_INVALID_VALUE at once");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
            DisplayListManager.glCallList(compileAndExecuteListId);
            assertEquals(GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying the compile-and-execute list records GL_INVALID_VALUE again");
            assertEquals(GL_BACK, GLSMQueries.glGetInteger(GL_DRAW_BUFFER));
            assertEquals(generation, GLStateManager.ctx().batchStateGeneration,
                    "a refused over-long list moves no generation at compile or replay");
        } finally {
            DisplayListManager.glDeleteLists(compileListId, 1);
            DisplayListManager.glDeleteLists(compileAndExecuteListId, 1);
            DisplayListManager.abortIfLeaked();
        }
    }
}
