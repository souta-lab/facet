package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * A float/double texgen generation mode must name the mode exactly:
 * GL_EYE_LINEAR + 0.5 truncated to GL_EYE_LINEAR in the tracked state
 * while the raw/capture mirrors rounded it to GL_OBJECT_LINEAR, with
 * GL_NO_ERROR either way. Every float/double spelling (scalar f/d and
 * the fv/dv buffers) now records GL_INVALID_ENUM and moves no mode,
 * mirror or generation, in both cache modes; an integral defined mode
 * still lands. Display-list recording is record-first: compile-only is
 * silent and replay refuses, compile-and-execute errors at once and
 * again on replay.
 */
final class TexGenModeNonIntegralRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780238;

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        DirectGlExecutor.EXECUTOR.getError();
    }

    private static int[] nativeModes() throws Exception {
        var texGen = org.soutalab.facet.vulkan.NativeTexGen.current();
        var field = org.soutalab.facet.vulkan.NativeTexGen.class.getDeclaredField("mode");
        field.setAccessible(true);
        return (int[]) field.get(texGen);
    }

    @Test
    void nonIntegralModeRefusedOnEveryFloatSpellingInBothCacheModes() throws Exception {
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        int savedMode = GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE);
        int[] savedNativeModes = nativeModes().clone();
        try {
            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                assertTrue(GLSMTexEnvGen.glTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        GL11.GL_OBJECT_LINEAR));
                DirectGlExecutor.EXECUTOR.getError();
                int generation = GLStateManager.getTexGenGeneration();
                int nativeMode = nativeModes()[org.soutalab.facet.vulkan.NativeTexGen.S];

                assertFalse(GLSMTexEnvGen.glTexGenf(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        GL11.GL_EYE_LINEAR + 0.5f), "scalar float non-integral mode");
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "scalar float non-integral mode (BYPASS_CACHE=" + bypass + ")");
                assertFalse(GLSMTexEnvGen.glTexGend(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        GL11.GL_EYE_LINEAR + 0.5), "scalar double non-integral mode");
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "scalar double non-integral mode (BYPASS_CACHE=" + bypass + ")");
                assertFalse(GLSMTexEnvGen.glTexGen(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        FloatBuffer.wrap(new float[] {GL11.GL_EYE_LINEAR + 0.5f})),
                        "float-buffer non-integral mode");
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "float-buffer non-integral mode (BYPASS_CACHE=" + bypass + ")");
                assertFalse(GLSMTexEnvGen.glTexGen(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        DoubleBuffer.wrap(new double[] {GL11.GL_EYE_LINEAR + 0.5})),
                        "double-buffer non-integral mode");
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "double-buffer non-integral mode (BYPASS_CACHE=" + bypass + ")");
                // Just below a defined mode truncates to no mode either way;
                // it must refuse the same, not round up into the mode.
                assertFalse(GLSMTexEnvGen.glTexGenf(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        GL11.GL_OBJECT_LINEAR - 0.5f), "scalar float below-mode value");
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "scalar float below-mode value (BYPASS_CACHE=" + bypass + ")");

                assertEquals(GL11.GL_OBJECT_LINEAR,
                        GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                        "a refused non-integral mode must not move the mode (BYPASS_CACHE="
                                + bypass + ")");
                assertEquals(nativeMode, nativeModes()[org.soutalab.facet.vulkan.NativeTexGen.S],
                        "a refused non-integral mode must not move the mirror (BYPASS_CACHE="
                                + bypass + ")");
                assertEquals(generation, GLStateManager.getTexGenGeneration(),
                        "a refused non-integral mode must not bump the generation (BYPASS_CACHE="
                                + bypass + ")");

                // Integral defined modes stay valid on the float spellings,
                // including a mode buffer carrying extra components.
                assertTrue(GLSMTexEnvGen.glTexGenf(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        GL11.GL_SPHERE_MAP), "integral float mode stays valid");
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "integral float mode (BYPASS_CACHE=" + bypass + ")");
                assertTrue(GLSMTexEnvGen.glTexGen(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                        FloatBuffer.wrap(new float[] {GL13.GL_NORMAL_MAP, 0, 0, 0})),
                        "integral mode in a four-component buffer stays valid");
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "integral buffer mode (BYPASS_CACHE=" + bypass + ")");
                if (!bypass) {
                    assertEquals(GL13.GL_NORMAL_MAP,
                            GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                            "an integral buffer mode lands");
                }
            }
        } finally {
            GLStateManager.BYPASS_CACHE = bypassCache;
            int restoreMode = savedMode != 0 ? savedMode : GL11.GL_EYE_LINEAR;
            GLSMTexEnvGen.glTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE, restoreMode);
            System.arraycopy(savedNativeModes, 0, nativeModes(), 0, savedNativeModes.length);
            DirectGlExecutor.EXECUTOR.getError();
        }
    }

    @Test
    void compiledNonIntegralModeErrorsOnReplayNotAtCompileTime() throws Exception {
        int savedMode = GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE);
        int[] savedNativeModes = nativeModes().clone();
        try {
            GLSMTexEnvGen.glTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE, GL11.GL_OBJECT_LINEAR);
            DirectGlExecutor.EXECUTOR.getError();

            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMTexEnvGen.glTexGenf(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE, GL11.GL_EYE_LINEAR + 0.5f);
            GLSMTexEnvGen.glTexGen(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE,
                    FloatBuffer.wrap(new float[] {GL11.GL_SPHERE_MAP + 0.5f}));
            DisplayListManager.glEndList();
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "COMPILE-only non-integral modes record no error at compile time");
            assertEquals(GL11.GL_OBJECT_LINEAR,
                    GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                    "a COMPILE-only refusal does not execute yet");
            DisplayListManager.glCallList(LIST_ID);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying the compiled non-integral modes records their error");
            assertEquals(GL11.GL_OBJECT_LINEAR,
                    GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                    "replay of a non-integral mode moves no mode");

            DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
            GLSMTexEnvGen.glTexGend(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE, GL11.GL_EYE_LINEAR + 0.5);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "COMPILE_AND_EXECUTE records the refusal error at once");
            assertEquals(GL11.GL_OBJECT_LINEAR,
                    GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                    "COMPILE_AND_EXECUTE refusal moves no mode");
            DisplayListManager.glEndList();
            DisplayListManager.glCallList(LIST_ID);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying the COMPILE_AND_EXECUTE refusal records its error again");

            // A compiled integral float mode still records and lands on replay.
            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMTexEnvGen.glTexGenf(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE, GL11.GL_SPHERE_MAP);
            DisplayListManager.glEndList();
            assertEquals(GL11.GL_OBJECT_LINEAR,
                    GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                    "a COMPILE-only integral mode does not execute yet");
            DisplayListManager.glCallList(LIST_ID);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError());
            assertEquals(GL11.GL_SPHERE_MAP,
                    GLSMTexEnvGen.glGetTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE),
                    "a compiled integral float mode lands on replay");
        } finally {
            int restoreMode = savedMode != 0 ? savedMode : GL11.GL_EYE_LINEAR;
            GLSMTexEnvGen.glTexGeni(GL11.GL_S, GL11.GL_TEXTURE_GEN_MODE, restoreMode);
            System.arraycopy(savedNativeModes, 0, nativeModes(), 0, savedNativeModes.length);
            DirectGlExecutor.EXECUTOR.getError();
        }
    }
}
