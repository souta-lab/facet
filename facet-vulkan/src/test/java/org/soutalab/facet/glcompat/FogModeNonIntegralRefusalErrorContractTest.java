package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.FloatBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.vulkan.ImmediateFogState;

/**
 * A float-carried fog enum must name its value exactly: GL_LINEAR + 0.5
 * truncated to GL_LINEAR in the tracked state (and in the raw owner's
 * mirror) and landed with GL_NO_ERROR, the texgen/texenv non-integral
 * shape. The scalar and buffer float spellings now record
 * GL_INVALID_ENUM and move no mode or generation, in both cache modes;
 * the NV fog-distance mode (0x855A) is exact the same way, while its
 * defined integral values stay accepted without error. An integral
 * defined mode still lands. Display-list recording is record-first:
 * compile-only is silent and replay refuses, compile-and-execute errors
 * at once and again on replay. The raw/capture route records the same
 * error instead of truncating in the owner.
 */
final class FogModeNonIntegralRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    private static final int GL_FOG_DISTANCE_MODE_NV = 0x855A;
    private static final int GL_EYE_RADIAL_NV = 0x855B;
    private static final int GL_EYE_PLANE_ABSOLUTE_NV = 0x855C;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780317;

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        DirectGlExecutor.EXECUTOR.getError();
    }

    @Test
    void nonIntegralModeRefusedOnFloatSpellingsInBothCacheModes() throws Exception {
        withFogSeat(() -> {
            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                GLSMFog.glFogi(GL11.GL_FOG_MODE, GL11.GL_EXP);
                DirectGlExecutor.EXECUTOR.getError();
                int generation = GLStateManager.ctx().fragmentGeneration;

                GLSMFog.glFogf(GL11.GL_FOG_MODE, GL11.GL_LINEAR + 0.5f);
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "scalar non-integral mode (BYPASS_CACHE=" + bypass + ")");
                // Just below a defined mode truncates to no mode either
                // way; it must refuse the same, not round up into it.
                GLSMFog.glFogf(GL11.GL_FOG_MODE, GL11.GL_LINEAR - 0.5f);
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "scalar below-mode value (BYPASS_CACHE=" + bypass + ")");
                GLSMFog.glFog(GL11.GL_FOG_MODE,
                        FloatBuffer.wrap(new float[] {GL11.GL_LINEAR + 0.5f}));
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "buffer non-integral mode (BYPASS_CACHE=" + bypass + ")");
                GLSMFog.glFog(GL11.GL_FOG_MODE,
                        FloatBuffer.wrap(new float[] {GL11.GL_EXP2 + 0.5f, 0, 0, 0}));
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "four-component buffer non-integral mode (BYPASS_CACHE=" + bypass + ")");
                GLSMFog.glFogf(GL_FOG_DISTANCE_MODE_NV, GL_EYE_RADIAL_NV + 0.5f);
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "non-integral NV distance mode (BYPASS_CACHE=" + bypass + ")");

                if (!bypass) {
                    assertEquals(GL11.GL_EXP, GLSMFog.getFogState().getFogMode(),
                            "a refused non-integral mode must not move the mode");
                    assertEquals(generation, GLStateManager.ctx().fragmentGeneration,
                            "a refused non-integral mode must not bump the generation");
                }

                // Integral defined modes stay valid on the float
                // spellings, and the defined NV values stay accepted
                // without error (defined-but-untracked at this seat).
                GLSMFog.glFogf(GL11.GL_FOG_MODE, GL11.GL_LINEAR);
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "integral float mode (BYPASS_CACHE=" + bypass + ")");
                GLSMFog.glFog(GL11.GL_FOG_MODE,
                        FloatBuffer.wrap(new float[] {GL11.GL_EXP2, 0, 0, 0}));
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "integral buffer mode (BYPASS_CACHE=" + bypass + ")");
                GLSMFog.glFogf(GL_FOG_DISTANCE_MODE_NV, GL_EYE_PLANE_ABSOLUTE_NV);
                assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                        "defined NV distance mode (BYPASS_CACHE=" + bypass + ")");
                if (!bypass) {
                    assertEquals(GL11.GL_EXP2, GLSMFog.getFogState().getFogMode(),
                            "an integral buffer mode lands");
                }
            }
        });
    }

    @Test
    void compiledNonIntegralModeErrorsOnReplayNotAtCompileTime() throws Exception {
        withFogSeat(() -> {
            GLSMFog.glFogi(GL11.GL_FOG_MODE, GL11.GL_EXP);
            DirectGlExecutor.EXECUTOR.getError();

            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMFog.glFogf(GL11.GL_FOG_MODE, GL11.GL_LINEAR + 0.5f);
            GLSMFog.glFog(GL11.GL_FOG_MODE,
                    FloatBuffer.wrap(new float[] {GL11.GL_LINEAR + 0.5f}));
            DisplayListManager.glEndList();
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "COMPILE-only non-integral modes record no error at compile time");
            assertEquals(GL11.GL_EXP, GLSMFog.getFogState().getFogMode(),
                    "a COMPILE-only refusal does not execute yet");
            DisplayListManager.glCallList(LIST_ID);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying the compiled non-integral modes records their error");
            assertEquals(GL11.GL_EXP, GLSMFog.getFogState().getFogMode(),
                    "replay of a non-integral mode moves no mode");

            DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
            GLSMFog.glFogf(GL11.GL_FOG_MODE, GL11.GL_LINEAR + 0.5f);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "COMPILE_AND_EXECUTE records the refusal error at once");
            assertEquals(GL11.GL_EXP, GLSMFog.getFogState().getFogMode(),
                    "COMPILE_AND_EXECUTE refusal moves no mode");
            DisplayListManager.glEndList();
            DisplayListManager.glCallList(LIST_ID);
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "replaying the COMPILE_AND_EXECUTE refusal records its error again");

            // A compiled integral float mode still records and lands on replay.
            DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
            GLSMFog.glFogf(GL11.GL_FOG_MODE, GL11.GL_LINEAR);
            DisplayListManager.glEndList();
            assertEquals(GL11.GL_EXP, GLSMFog.getFogState().getFogMode(),
                    "a COMPILE-only integral mode does not execute yet");
            DisplayListManager.glCallList(LIST_ID);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError());
            assertEquals(GL11.GL_LINEAR, GLSMFog.getFogState().getFogMode(),
                    "a compiled integral float mode lands on replay");
        });
    }

    @Test
    void rawCaptureNonIntegralModeRefusedBeforeOwner() throws Exception {
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        Field installed = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installed.setAccessible(true);
        DirectGlCaptureEntry previousInstalled = (DirectGlCaptureEntry) installed.get(null);
        DirectGlCaptureEntry stub = ctor.newInstance();
        installed.set(null, stub);
        ImmediateFogState fog = ImmediateFogState.current();
        float savedDensity = fog.getFogDensity();
        int savedMode = fog.glMode();
        boolean savedRadial = fog.radialRequested();
        float[] savedColor = fog.getFogColor().clone();
        try {
            call(stub, "glFogf", GL11.GL_FOG_MODE, Float.floatToRawIntBits(GL11.GL_EXP));
            assertEquals(GL11.GL_EXP, fog.glMode(),
                    "a valid raw fog mode still reaches the owner");
            DirectGlExecutor.EXECUTOR.getError();

            call(stub, "glFogf", GL11.GL_FOG_MODE,
                    Float.floatToRawIntBits(GL11.GL_LINEAR + 0.5f));
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "raw non-integral fog mode records GL_INVALID_ENUM");
            assertEquals(GL11.GL_EXP, fog.glMode(),
                    "raw refusal leaves the owner's mode standing");
            call(stub, "glFogf", GL_FOG_DISTANCE_MODE_NV,
                    Float.floatToRawIntBits(GL_EYE_RADIAL_NV + 0.5f));
            assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                    "raw non-integral NV distance mode records GL_INVALID_ENUM");
            assertEquals(savedRadial, fog.radialRequested(),
                    "raw refusal leaves the owner's distance mode standing");
        } finally {
            installed.set(null, previousInstalled);
            fog.parameter(GL11.GL_FOG_DENSITY, savedDensity);
            fog.parameter(GL11.GL_FOG_MODE, savedMode);
            fog.parameter(GL_FOG_DISTANCE_MODE_NV,
                    savedRadial ? GL_EYE_RADIAL_NV : GL_EYE_PLANE_ABSOLUTE_NV);
            fog.color(savedColor[0], savedColor[1], savedColor[2], savedColor[3]);
            DirectGlExecutor.EXECUTOR.getError();
        }
    }

    private static void call(DirectGlCaptureEntry entry, String name, long... callArgs)
            throws Exception {
        Method dispatch = DirectGlCaptureEntry.class.getDeclaredMethod(
                "dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        long[] args = new long[16];
        System.arraycopy(callArgs, 0, args, 0, callArgs.length);
        dispatch.invoke(entry, DirectGlCaptureEntry.row(DirectGlCaptureEntry.ids().get(name)), args);
    }

    private interface Body {
        void run() throws Exception;
    }

    private static void withFogSeat(Body body) throws Exception {
        Field splash = GLStateManager.class.getDeclaredField("splashComplete");
        splash.setAccessible(true);
        boolean previousSplash = splash.getBoolean(null);
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        var fog = GLSMFog.getFogState();
        float density = fog.getDensity(), start = fog.getStart(), end = fog.getEnd();
        int mode = fog.getFogMode();
        try {
            splash.setBoolean(null, true);
            // Setup must land in the cache the assertions read, whatever
            // another test in this JVM left in the flag.
            GLStateManager.BYPASS_CACHE = false;
            body.run();
        } finally {
            GLStateManager.BYPASS_CACHE = bypassCache;
            fog.setDensity(density);
            fog.setStart(start);
            fog.setEnd(end);
            fog.setFogMode(mode);
            splash.setBoolean(null, previousSplash);
            DirectGlExecutor.EXECUTOR.getError();
        }
    }
}
