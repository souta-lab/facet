package org.soutalab.facet.glcompat.capture;

import org.joml.Matrix4f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.glcompat.GLSMMatrices;
import org.soutalab.facet.glcompat.GLStateManager;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * glprobe seat C, branch (a): the camera matrices never reached the FFP tracked stacks.
 * The transform entries sat in the capture entrance's no-op list, so of the calls that
 * build the camera matrices only glMatrixMode, glLoadIdentity and push/pop (forwarded
 * by the no-op name router) ever landed; the gluPerspective multiply was arrival-only
 * and the camera's translate/rotate sequence was discarded outright. The discriminator
 * leg measured both tracked stacks identity on all 64 dump lines while the generation
 * gate faithfully uploaded them. These tests pin the repair: the table rows and their
 * signatures, the dispatch landing on the tracked stacks in the shape vanilla's camera
 * setup issues the calls, and - for the dump's frame clock - that the frame loop calls
 * ShaderManager.endFrame (the advance itself is pinned by ShaderManagerEndFrameClockTest,
 * beside the dump's package-private test seams).
 */
class MatrixEntryWiringTest {
    private static final int GL_MODELVIEW = 0x1700;
    private static final int GL_PROJECTION = 0x1701;
    private static final float EPS = 1.0e-5f;

    private final DirectGlCaptureEntry stub;
    private final Method dispatch;
    private final Map<String, Integer> ids;

    MatrixEntryWiringTest() throws Exception {
        var constructor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        this.stub = constructor.newInstance();
        this.dispatch = DirectGlCaptureEntry.class.getDeclaredMethod("dispatchArgs", GlFn.class, long[].class);
        this.dispatch.setAccessible(true);
        this.ids = DirectGlCaptureEntry.ids();
    }

    @AfterEach
    void resetTrackedStacks() {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        GLSMMatrices.glMatrixMode(GL_PROJECTION);
        GLSMMatrices.glLoadIdentity();
        GLSMMatrices.glMatrixMode(GL_MODELVIEW);
        GLSMMatrices.glLoadIdentity();
    }

    private long call(String name, long... args) throws Exception {
        long[] slots = new long[16];
        System.arraycopy(args, 0, slots, 0, args.length);
        return (Long) this.dispatch.invoke(this.stub, DirectGlCaptureEntry.row(this.ids.get(name)), slots);
    }

    private static long fbits(float value) {
        return Float.floatToRawIntBits(value) & 0xFFFF_FFFFL;
    }

    private static long dbits(double value) {
        return Double.doubleToRawLongBits(value);
    }

    private static void putAsDoubles(Matrix4f matrix, DoubleBuffer out) {
        float[] values = new float[16];
        matrix.get(values);
        for (int i = 0; i < 16; i++) {
            out.put(i, values[i]);
        }
    }

    private static void assertMatrixEquals(Matrix4f expected, Matrix4f actual, String what) {
        float[] e = new float[16];
        float[] a = new float[16];
        expected.get(e);
        actual.get(a);
        for (int i = 0; i < 16; i++) {
            assertEquals(e[i], a[i], EPS, what + " element " + i);
        }
    }

    // ------------------------------------------------------------ table contract

    @Test
    void matrixEntriesAreRegisteredWithTheirSemanticsAndSignatures() {
        assertRow("glLoadMatrixf", DirectGlCaptureEntry.SEM_LOAD_MATRIX, GlFunctionTable.A_PTR);
        assertRow("glLoadMatrixd", DirectGlCaptureEntry.SEM_LOAD_MATRIX, GlFunctionTable.A_PTR);
        assertRow("glTranslatef", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT);
        assertRow("glTranslated", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE);
        assertRow("glRotatef", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT);
        assertRow("glRotated", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE);
        assertRow("glScalef", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT, GlFunctionTable.A_FLOAT);
        assertRow("glScaled", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE);
        assertRow("glOrtho", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE);
        assertRow("glFrustum", DirectGlCaptureEntry.SEM_MATRIX_XFORM,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE,
                GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE, GlFunctionTable.A_DOUBLE);
        assertRow("glMultMatrixf", DirectGlCaptureEntry.SEM_MULT_MATRIX, GlFunctionTable.A_PTR);
        assertRow("glMultMatrixd", DirectGlCaptureEntry.SEM_MULT_MATRIX, GlFunctionTable.A_PTR);
        assertRow("glMatrixMode", DirectGlCaptureEntry.SEM_MATRIX_MODE, GlFunctionTable.A_INT);
    }

    @Test
    void nameRoutedMatrixEntriesStayOnTheNoopRow() {
        // glLoadIdentity / glPushMatrix / glPopMatrix already reach GLSMMatrices
        // through the no-op name router; they must not move. (No-op rows carry the
        // table's fixed dummy signature, so only the semantics is pinned here.)
        assertSemantics("glLoadIdentity", DirectGlCaptureEntry.SEM_NOOP);
        assertSemantics("glPushMatrix", DirectGlCaptureEntry.SEM_NOOP);
        assertSemantics("glPopMatrix", DirectGlCaptureEntry.SEM_NOOP);
    }

    private void assertSemantics(String name, int semantics) {
        Integer id = this.ids.get(name);
        assertNotNull(id, name + " is registered");
        assertEquals(semantics, DirectGlCaptureEntry.row(id.intValue()).semantics, name + " semantics");
    }

    private void assertRow(String name, int semantics, byte... args) {
        Integer id = this.ids.get(name);
        assertNotNull(id, name + " is registered");
        GlFn row = DirectGlCaptureEntry.row(id.intValue());
        assertEquals(semantics, row.semantics, name + " semantics");
        assertArrayEquals(args, row.args, name + " signature");
    }

    // ------------------------------------------------------------ dispatch behaviour

    @Test
    void cameraSequenceLandsOnTheTrackedStacks() throws Exception {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        assertTrue(GLStateManager.isCachingEnabled(), "the tracked stacks accept writes on this thread");
        resetTrackedStacks();

        // The projection half of vanilla's frame setup: Project.gluPerspective
        // composes a frustum and multiplies it in through glMultMatrixf - the call
        // that used to be arrival-only.
        Matrix4f frustum = new Matrix4f().frustum(-0.5f, 0.5f, -0.375f, 0.375f, 0.05f, 2048.0f);
        FloatBuffer frustumBuf = MemoryUtil.memAllocFloat(16);
        DoubleBuffer frustumBufD = MemoryUtil.memAllocDouble(16);
        try {
            frustum.get(frustumBuf);
            putAsDoubles(frustum, frustumBufD);
            int projGenBefore = GLSMMatrices.getProjGeneration();
            long appliedBefore = DirectGlCaptureEntry.MATRIX_MULTIPLY_APPLIED.get();
            call("glMatrixMode", GL_PROJECTION);
            call("glLoadIdentity");
            call("glMultMatrixf", MemoryUtil.memAddress(frustumBuf));
            assertMatrixEquals(frustum, GLStateManager.getProjectionMatrix(),
                    "glMultMatrixf lands on the tracked projection");
            assertTrue(GLSMMatrices.getProjGeneration() > projGenBefore,
                    "the projection generation advances with the multiply");
            assertEquals(appliedBefore + 1, DirectGlCaptureEntry.MATRIX_MULTIPLY_APPLIED.get(),
                    "the multiply is counted as applied, not just arrived");

            call("glLoadIdentity");
            call("glMultMatrixd", MemoryUtil.memAddress(frustumBufD));
            assertMatrixEquals(frustum, GLStateManager.getProjectionMatrix(),
                    "glMultMatrixd lands on the tracked projection");

            // glOrtho composes on top of the active stack (the HUD projection path).
            call("glLoadIdentity");
            call("glOrtho", dbits(0.0), dbits(854.0), dbits(480.0), dbits(0.0), dbits(0.1), dbits(1000.0));
            assertMatrixEquals(new Matrix4f().ortho(0.0f, 854.0f, 480.0f, 0.0f, 0.1f, 1000.0f),
                    GLStateManager.getProjectionMatrix(), "glOrtho lands on the tracked projection");
        } finally {
            MemoryUtil.memFree(frustumBuf);
            MemoryUtil.memFree(frustumBufD);
        }

        // The model-view half: orientCamera's translate/rotate sequence, then a scale.
        int mvGenBefore = GLSMMatrices.getMvGeneration();
        call("glMatrixMode", GL_MODELVIEW);
        call("glLoadIdentity");
        call("glTranslatef", fbits(1.0f), fbits(2.0f), fbits(3.0f));
        call("glRotatef", fbits(90.0f), fbits(0.0f), fbits(1.0f), fbits(0.0f));
        call("glScalef", fbits(2.0f), fbits(2.0f), fbits(2.0f));
        Matrix4f expected = new Matrix4f().translate(1.0f, 2.0f, 3.0f)
                .rotate((float) Math.toRadians(90.0), 0.0f, 1.0f, 0.0f)
                .scale(2.0f, 2.0f, 2.0f);
        assertMatrixEquals(expected, GLStateManager.getModelViewMatrix(),
                "translate/rotate/scale compose on the tracked model-view");
        assertTrue(GLSMMatrices.getMvGeneration() > mvGenBefore,
                "the model-view generation advances with the transforms");

        // The double-precision sibling reaches the same stack.
        call("glLoadIdentity");
        call("glTranslated", dbits(0.5), dbits(-0.25), dbits(2.0));
        assertMatrixEquals(new Matrix4f().translate(0.5f, -0.25f, 2.0f),
                GLStateManager.getModelViewMatrix(), "glTranslated lands on the tracked model-view");
    }

    @Test
    void loadMatrixReplacesTheActiveStack() throws Exception {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        resetTrackedStacks();
        Matrix4f loaded = new Matrix4f().translate(-3.5f, 0.25f, 7.0f).scale(0.5f, 0.5f, 0.5f);
        FloatBuffer buf = MemoryUtil.memAllocFloat(16);
        DoubleBuffer bufD = MemoryUtil.memAllocDouble(16);
        try {
            loaded.get(buf);
            putAsDoubles(loaded, bufD);
            call("glMatrixMode", GL_MODELVIEW);
            call("glTranslatef", fbits(9.0f), fbits(9.0f), fbits(9.0f));
            call("glLoadMatrixf", MemoryUtil.memAddress(buf));
            assertMatrixEquals(loaded, GLStateManager.getModelViewMatrix(),
                    "glLoadMatrixf replaces, not composes");
            call("glLoadMatrixd", MemoryUtil.memAddress(bufD));
            assertMatrixEquals(loaded, GLStateManager.getModelViewMatrix(),
                    "glLoadMatrixd replaces, not composes");
        } finally {
            MemoryUtil.memFree(buf);
            MemoryUtil.memFree(bufD);
        }
    }

    @Test
    void pushPopIsolatesTransformsAndModesDoNotBleed() throws Exception {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        resetTrackedStacks();
        call("glMatrixMode", GL_PROJECTION);
        call("glLoadIdentity");
        call("glOrtho", dbits(0.0), dbits(100.0), dbits(100.0), dbits(0.0), dbits(0.1), dbits(10.0));
        Matrix4f projection = new Matrix4f(GLStateManager.getProjectionMatrix());

        call("glMatrixMode", GL_MODELVIEW);
        call("glLoadIdentity");
        call("glTranslatef", fbits(1.0f), fbits(0.0f), fbits(0.0f));
        call("glPushMatrix");
        call("glTranslatef", fbits(0.0f), fbits(5.0f), fbits(0.0f));
        assertMatrixEquals(new Matrix4f().translate(1.0f, 5.0f, 0.0f),
                GLStateManager.getModelViewMatrix(), "the pushed copy takes the extra transform");
        call("glPopMatrix");
        assertMatrixEquals(new Matrix4f().translate(1.0f, 0.0f, 0.0f),
                GLStateManager.getModelViewMatrix(), "pop restores the pre-push model-view");
        assertMatrixEquals(projection, GLStateManager.getProjectionMatrix(),
                "model-view traffic never bleeds into the projection stack");
    }

    @Test
    void doubleTransformsAndFrustumLandOnTheActiveStack() throws Exception {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        resetTrackedStacks();
        call("glMatrixMode", GL_MODELVIEW);
        call("glLoadIdentity");
        call("glRotated", dbits(90.0), dbits(0.0), dbits(0.0), dbits(1.0));
        call("glScaled", dbits(2.0), dbits(3.0), dbits(4.0));
        assertMatrixEquals(new Matrix4f().rotate((float) Math.toRadians(90.0), 0.0f, 0.0f, 1.0f)
                        .scale(2.0f, 3.0f, 4.0f),
                GLStateManager.getModelViewMatrix(), "glRotated/glScaled compose in issue order");

        call("glMatrixMode", GL_PROJECTION);
        call("glLoadIdentity");
        call("glFrustum", dbits(-1.0), dbits(1.0), dbits(-0.75), dbits(0.75), dbits(0.1), dbits(100.0));
        assertMatrixEquals(new Matrix4f().frustum(-1.0f, 1.0f, -0.75f, 0.75f, 0.1f, 100.0f),
                GLStateManager.getProjectionMatrix(), "glFrustum lands on the tracked projection");
    }

    @Test
    void multiplyComposesOnTopRatherThanReplacing() throws Exception {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        resetTrackedStacks();
        Matrix4f scale = new Matrix4f().scale(2.0f, 2.0f, 2.0f);
        FloatBuffer buf = MemoryUtil.memAllocFloat(16);
        try {
            scale.get(buf);
            call("glMatrixMode", GL_MODELVIEW);
            call("glLoadIdentity");
            call("glTranslatef", fbits(3.0f), fbits(0.0f), fbits(0.0f));
            call("glMultMatrixf", MemoryUtil.memAddress(buf));
            assertMatrixEquals(new Matrix4f().translate(3.0f, 0.0f, 0.0f).scale(2.0f, 2.0f, 2.0f),
                    GLStateManager.getModelViewMatrix(),
                    "glMultMatrixf composes onto the current stack top");
            call("glMultMatrixf", MemoryUtil.memAddress(buf));
            assertMatrixEquals(new Matrix4f().translate(3.0f, 0.0f, 0.0f).scale(4.0f, 4.0f, 4.0f),
                    GLStateManager.getModelViewMatrix(), "a second multiply composes again");
        } finally {
            MemoryUtil.memFree(buf);
        }
    }

    // ------------------------------------------------------------ frame clock wiring

    @Test
    void frameLoopCallsShaderManagerEndFrame() throws IOException {
        // The call site lives in a mixin in the forge122 module; it cannot be driven
        // on a CPU-only instance, so the pin is in source form (the shape
        // LandedFixGuardContractTest established for exactly this situation).
        String mixin = Files.readString(findRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java"));
        int frameEnd = mixin.indexOf("facet$frameEnd");
        assertTrue(frameEnd >= 0, "the frame-end bracket exists");
        assertTrue(mixin.indexOf("ShaderManager.endFrame()", frameEnd) > frameEnd,
                "the frame-end bracket advances the FFP frame clocks");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
