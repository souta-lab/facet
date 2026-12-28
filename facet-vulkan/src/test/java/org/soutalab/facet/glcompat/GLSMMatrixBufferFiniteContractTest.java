package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * A non-finite glLoadMatrix/glMultMatrix entry (or a finite double that
 * casts to float infinity, or a buffer holding fewer than sixteen
 * entries) wrote NaN/Infinity into the tracked stack top and baked it
 * into a compiling display list's recorded matrix or collapsed
 * relative transform, poisoning every later draw until pop/loadIdentity
 * — the glRotatef/glTranslatef hole in the two buffer entries. GL
 * defines no error for these inputs, so the refusal is silent like
 * glRotatef: stack, generation and error flag all stand, in both cache
 * modes, and a refused call is not recorded, so valid transforms
 * compiled around it still replay. Huge finite entries stay valid.
 */
final class GLSMMatrixBufferFiniteContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780311;

    @BeforeEach
    void holder() {
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
    }

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        DirectGlExecutor.EXECUTOR.getError();
    }

    @Test
    void nonFiniteAndShortMatrixBuffersLeaveStackAndGenerationStanding() {
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        int mode0 = GLStateManager.ctx().matrixMode.getMode();
        float[] top0 = modelViewTop();
        try {
            GLStateManager.BYPASS_CACHE = false;
            GLSMMatrices.glMatrixMode(GL11.GL_MODELVIEW);
            GLSMMatrices.glLoadIdentity();
            GLSMMatrices.glTranslatef(1.0f, 2.0f, 3.0f);
            DirectGlExecutor.EXECUTOR.getError();
            float[] seeded = modelViewTop();
            int generation = GLSMMatrices.getMvGeneration();

            // First, middle and last entry, both signs of infinity,
            // both buffer spellings of both entries, and the double
            // entries judged on the float cast.
            GLSMMatrices.glLoadMatrix(floatMatrix(0, Float.NaN));
            GLSMMatrices.glLoadMatrix(floatMatrix(7, Float.POSITIVE_INFINITY));
            GLSMMatrices.glLoadMatrix(doubleMatrix(15, Double.NEGATIVE_INFINITY));
            GLSMMatrices.glLoadMatrix(doubleMatrix(3, 1.0e308));
            GLSMMatrices.glMultMatrix(floatMatrix(12, Float.NEGATIVE_INFINITY));
            GLSMMatrices.glMultMatrix(floatMatrix(5, Float.NaN));
            GLSMMatrices.glMultMatrix(doubleMatrix(0, Double.NaN));
            GLSMMatrices.glMultMatrix(doubleMatrix(10, -1.0e308));
            // Short buffers refuse instead of reading past the end.
            GLSMMatrices.glLoadMatrix(BufferUtils.createFloatBuffer(0));
            GLSMMatrices.glLoadMatrix(BufferUtils.createDoubleBuffer(1));
            GLSMMatrices.glMultMatrix(BufferUtils.createFloatBuffer(15));
            GLSMMatrices.glMultMatrix(BufferUtils.createDoubleBuffer(15));
            assertTopEquals(seeded, "a refused matrix buffer leaves the stack top unchanged");
            assertEquals(generation, GLSMMatrices.getMvGeneration(),
                    "a refused matrix buffer does not bump the matrix generation");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "GL defines no error for a non-finite matrix; refusal is silent");

            // Bypass-cache mode refuses the same way: no generation, no error.
            GLStateManager.BYPASS_CACHE = true;
            GLSMMatrices.glLoadMatrix(floatMatrix(0, Float.NaN));
            GLSMMatrices.glMultMatrix(doubleMatrix(0, Double.POSITIVE_INFINITY));
            assertEquals(generation, GLSMMatrices.getMvGeneration(),
                    "bypass-cache refusal does not bump the generation");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "bypass-cache refusal records no error");
            GLStateManager.BYPASS_CACHE = false;

            // Valid boundaries still land: a huge finite load, a
            // double load, and a finite multiply.
            GLSMMatrices.glLoadMatrix(floatMatrix(12, 1.0e30f));
            assertEquals(1.0e30f, modelViewTop()[12], 0.0f, "huge finite load lands");
            GLSMMatrices.glLoadMatrix(doubleMatrix(13, -4.0));
            assertEquals(-4.0f, modelViewTop()[13], 0.0f, "finite double load lands");
            GLSMMatrices.glLoadIdentity();
            FloatBuffer scale = floatMatrix(0, 2.0f);
            scale.put(5, 3.0f);
            GLSMMatrices.glMultMatrix(scale);
            float[] scaled = modelViewTop();
            assertEquals(2.0f, scaled[0], 0.0f, "finite multiply lands");
            assertEquals(3.0f, scaled[5], 0.0f, "finite multiply lands");
            assertTrue(GLSMMatrices.getMvGeneration() != generation,
                    "valid calls still move the modelview generation");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "valid matrix buffers record no error");
        } finally {
            restoreModelView(mode0, top0, bypassCache);
        }
    }

    @Test
    void compileTimeRefusalsAreNotRecordedAndValidNeighboursReplay() {
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        int mode0 = GLStateManager.ctx().matrixMode.getMode();
        float[] top0 = modelViewTop();
        try {
            GLStateManager.BYPASS_CACHE = false;
            GLSMMatrices.glMatrixMode(GL11.GL_MODELVIEW);
            GLSMMatrices.glLoadIdentity();
            GLSMMatrices.glTranslatef(4.0f, 5.0f, 6.0f);
            DirectGlExecutor.EXECUTOR.getError();
            float[] seeded = modelViewTop();
            int generation = GLSMMatrices.getMvGeneration();

            // Merely compiling: the refused load/multiply are not
            // recorded, so the valid translates around them collapse
            // and replay without the poisoned matrix between them.
            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMMatrices.glTranslatef(1.0f, 0.0f, 0.0f);
            GLSMMatrices.glMultMatrix(floatMatrix(0, Float.NaN));
            GLSMMatrices.glLoadMatrix(doubleMatrix(0, Double.POSITIVE_INFINITY));
            GLSMMatrices.glTranslatef(0.0f, 2.0f, 0.0f);
            DisplayListManager.glEndList();
            assertTopEquals(seeded, "compiling does not execute the refused calls");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "refused calls merely compiled record no error");

            DisplayListManager.glCallList(LIST_ID);
            float[] replayed = modelViewTop();
            assertEquals(seeded[12] + 1.0f, replayed[12], 0.0f,
                    "replay applies the valid translates around the refused multiply");
            assertEquals(seeded[13] + 2.0f, replayed[13], 0.0f,
                    "replay applies the valid translates around the refused load");
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "replay of the list records no error");

            // Compile-and-execute refuses at once, records nothing
            // refused, and replay leaves the top standing again.
            GLSMMatrices.glLoadIdentity();
            GLSMMatrices.glTranslatef(4.0f, 5.0f, 6.0f);
            int generation2 = GLSMMatrices.getMvGeneration();
            DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
            GLSMMatrices.glLoadMatrix(floatMatrix(0, Float.POSITIVE_INFINITY));
            GLSMMatrices.glMultMatrix(doubleMatrix(9, Double.NaN));
            DisplayListManager.glEndList();
            assertTopEquals(seeded, "compile-and-execute does not apply the refused calls");
            DisplayListManager.glCallList(LIST_ID);
            assertTopEquals(seeded, "the refused calls were not recorded, so replay stands");
            assertEquals(generation2, GLSMMatrices.getMvGeneration(),
                    "compile-and-execute and replay refusals do not move the generation");
            assertTrue(generation2 != generation, "the reseeding valid calls moved the generation");
        } finally {
            restoreModelView(mode0, top0, bypassCache);
        }
    }

    /** An identity matrix buffer with one entry replaced. */
    private static FloatBuffer floatMatrix(int index, float value) {
        FloatBuffer buffer = BufferUtils.createFloatBuffer(16);
        for (int i = 0; i < 16; i++) {
            buffer.put(i, i % 5 == 0 ? 1.0f : 0.0f);
        }
        buffer.put(index, value);
        return buffer;
    }

    /** An identity matrix buffer with one entry replaced. */
    private static DoubleBuffer doubleMatrix(int index, double value) {
        DoubleBuffer buffer = BufferUtils.createDoubleBuffer(16);
        for (int i = 0; i < 16; i++) {
            buffer.put(i, i % 5 == 0 ? 1.0 : 0.0);
        }
        buffer.put(index, value);
        return buffer;
    }

    private static float[] modelViewTop() {
        float[] top = new float[16];
        GLSMMatrices.getModelViewMatrix().get(top);
        return top;
    }

    private static void assertTopEquals(float[] expected, String message) {
        float[] actual = modelViewTop();
        for (int i = 0; i < 16; i++) {
            assertEquals(expected[i], actual[i], 0.0f, message + ", element " + i);
        }
    }

    private static void restoreModelView(int mode0, float[] top0, boolean bypassCache) {
        GLStateManager.BYPASS_CACHE = false;
        GLSMMatrices.glMatrixMode(GL11.GL_MODELVIEW);
        // Direct buffer only: JOML's Matrix4f.set(FloatBuffer) reads via
        // Unsafe at the buffer address, so a heap FloatBuffer.wrap(...)
        // segfaults the test JVM instead of restoring the top. A top
        // captured non-finite (an earlier test's poison) cannot be
        // restored through the guarded load, so restore identity then.
        boolean finite = true;
        for (float value : top0) {
            finite &= Float.isFinite(value);
        }
        if (finite) {
            FloatBuffer restore = BufferUtils.createFloatBuffer(16);
            restore.put(top0.clone()).flip();
            GLSMMatrices.glLoadMatrix(restore);
        } else {
            GLSMMatrices.glLoadIdentity();
        }
        GLSMMatrices.glMatrixMode(mode0);
        GLStateManager.BYPASS_CACHE = bypassCache;
        DirectGlExecutor.EXECUTOR.getError();
    }
}
