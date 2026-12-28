package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;

/**
 * An out-of-range lighting scalar records its GL_INVALID_VALUE, not just
 * the refusal: GL_SPOT_EXPONENT and GL_SHININESS are defined in [0, 128],
 * GL_SPOT_CUTOFF in [0, 90] or exactly 180, and the attenuation factors
 * are finite and non-negative. The LightState/MaterialState setters
 * already refused such values silently, so state stood, but the GLSM
 * seat recorded no error and still bumped the lighting generation for a
 * call that changed nothing. Every spelling (scalar, float buffer, int
 * buffer) now refuses in the seat after display-list recording, so a
 * COMPILE-only refusal errors on replay, compile-and-execute errors at
 * once and again on replay, and neither state nor generation moves in
 * either cache mode. An invalid light/face still wins GL_INVALID_ENUM
 * over the range refusal.
 */
final class LightingScalarRangeRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    private static final int BAD = 0x1234;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780230;

    @AfterEach
    void cleanup() {
        DisplayListManager.glDeleteLists(LIST_ID, 1);
        DisplayListManager.abortIfLeaked();
        DirectGlExecutor.EXECUTOR.getError();
    }

    @Test
    void outOfRangeScalarsRecordInvalidValueInEverySpellingAndCacheMode() {
        boolean bypassCache = GLStateManager.BYPASS_CACHE;
        var light = GLStateManager.ctx().lightDataStates[0];
        float exponent = light.spotExponent;
        float cutoff = light.spotCutoff;
        float cosCutoff = light.spotCosCutoff;
        float constant = light.constantAttenuation;
        float linear = light.linearAttenuation;
        float quadratic = light.quadraticAttenuation;
        float frontShininess = GLStateManager.ctx().frontMaterial.shininess;
        float backShininess = GLStateManager.ctx().backMaterial.shininess;
        try {
            GLStateManager.BYPASS_CACHE = false;
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT, 64.0f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 45.0f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_CONSTANT_ATTENUATION, 2.0f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_LINEAR_ATTENUATION, 0.5f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_QUADRATIC_ATTENUATION, 0.25f);
            GLSMLighting.glMaterialf(GL11.GL_FRONT_AND_BACK, GL11.GL_SHININESS, 32.0f);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "seeding valid scalars records no error");
            int generation = GLSMLighting.getLightingGeneration();

            for (boolean bypass : new boolean[] {false, true}) {
                GLStateManager.BYPASS_CACHE = bypass;
                GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT, 129.0f);
                assertInvalidValue("spot exponent above 128, glLightf", bypass);
                GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 91.0f);
                assertInvalidValue("spot cutoff in (90, 180), glLightf", bypass);
                GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 179.0f);
                assertInvalidValue("spot cutoff just under 180, glLightf", bypass);
                GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_CONSTANT_ATTENUATION, -1.0f);
                assertInvalidValue("negative constant attenuation, glLightf", bypass);
                GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_LINEAR_ATTENUATION, Float.NaN);
                assertInvalidValue("NaN linear attenuation, glLightf", bypass);
                GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_QUADRATIC_ATTENUATION,
                        Float.POSITIVE_INFINITY);
                assertInvalidValue("infinite quadratic attenuation, glLightf", bypass);
                GLSMLighting.glLighti(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT, -1);
                assertInvalidValue("negative spot exponent, glLighti", bypass);
                GLSMLighting.glLighti(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 181);
                assertInvalidValue("spot cutoff above 180, glLighti", bypass);
                GLSMLighting.glLight(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT,
                        FloatBuffer.wrap(new float[] {129.0f}));
                assertInvalidValue("spot exponent above 128, float buffer", bypass);
                GLSMLighting.glLight(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF,
                        FloatBuffer.wrap(new float[] {Float.NaN}));
                assertInvalidValue("NaN spot cutoff, float buffer", bypass);
                GLSMLighting.glLight(GL11.GL_LIGHT0, GL11.GL_CONSTANT_ATTENUATION,
                        FloatBuffer.wrap(new float[] {-0.5f}));
                assertInvalidValue("negative attenuation, float buffer", bypass);
                GLSMLighting.glLight(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF,
                        IntBuffer.wrap(new int[] {91}));
                assertInvalidValue("spot cutoff in (90, 180), int buffer", bypass);
                GLSMLighting.glLight(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT,
                        IntBuffer.wrap(new int[] {200}));
                assertInvalidValue("spot exponent above 128, int buffer", bypass);

                GLSMLighting.glMaterialf(GL11.GL_FRONT, GL11.GL_SHININESS, 129.0f);
                assertInvalidValue("shininess above 128, glMaterialf", bypass);
                GLSMLighting.glMaterialf(GL11.GL_FRONT, GL11.GL_SHININESS, -1.0f);
                assertInvalidValue("negative shininess, glMaterialf", bypass);
                GLSMLighting.glMaterialf(GL11.GL_FRONT_AND_BACK, GL11.GL_SHININESS, Float.NaN);
                assertInvalidValue("NaN shininess, glMaterialf front-and-back", bypass);
                GLSMLighting.glMateriali(GL11.GL_FRONT, GL11.GL_SHININESS, 129);
                assertInvalidValue("shininess above 128, glMateriali", bypass);
                GLSMLighting.glMaterial(GL11.GL_FRONT, GL11.GL_SHININESS,
                        FloatBuffer.wrap(new float[] {Float.POSITIVE_INFINITY}));
                assertInvalidValue("infinite shininess, float buffer", bypass);
                GLSMLighting.glMaterial(GL11.GL_BACK, GL11.GL_SHININESS,
                        IntBuffer.wrap(new int[] {-1}));
                assertInvalidValue("negative shininess, int buffer", bypass);

                // The enum refusal wins over the range refusal.
                GLSMLighting.glLightf(GL11.GL_LIGHT0 + 8, GL11.GL_SPOT_EXPONENT, 129.0f);
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "invalid light beats out-of-range value (BYPASS_CACHE=" + bypass + ")");
                GLSMLighting.glMaterialf(BAD, GL11.GL_SHININESS, 129.0f);
                assertEquals(GL11.GL_INVALID_ENUM, DirectGlExecutor.EXECUTOR.getError(),
                        "invalid face beats out-of-range value (BYPASS_CACHE=" + bypass + ")");

                assertEquals(generation, GLSMLighting.getLightingGeneration(),
                        "range refusals move no generation (BYPASS_CACHE=" + bypass + ")");
                assertEquals(64.0f, light.spotExponent, 1e-6f, "spot exponent stands");
                assertEquals(45.0f, light.spotCutoff, 1e-6f, "spot cutoff stands");
                assertEquals(2.0f, light.constantAttenuation, 1e-6f, "constant attenuation stands");
                assertEquals(0.5f, light.linearAttenuation, 1e-6f, "linear attenuation stands");
                assertEquals(0.25f, light.quadraticAttenuation, 1e-6f,
                        "quadratic attenuation stands");
                assertEquals(32.0f, GLStateManager.ctx().frontMaterial.shininess, 1e-6f,
                        "front shininess stands");
                assertEquals(32.0f, GLStateManager.ctx().backMaterial.shininess, 1e-6f,
                        "back shininess stands");
            }

            // Boundary values stay valid and land.
            GLStateManager.BYPASS_CACHE = false;
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT, 128.0f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 180.0f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 90.0f);
            GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_CONSTANT_ATTENUATION, 0.0f);
            GLSMLighting.glMaterialf(GL11.GL_FRONT, GL11.GL_SHININESS, 0.0f);
            GLSMLighting.glMaterialf(GL11.GL_FRONT, GL11.GL_SHININESS, 128.0f);
            assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                    "boundary scalars record no error");
            assertEquals(128.0f, light.spotExponent, 1e-6f, "exponent boundary lands");
            assertEquals(90.0f, light.spotCutoff, 1e-6f, "cutoff boundary lands");
            assertEquals(128.0f, GLStateManager.ctx().frontMaterial.shininess, 1e-6f,
                    "shininess boundary lands");
        } finally {
            GLStateManager.BYPASS_CACHE = bypassCache;
            light.spotExponent = exponent;
            light.spotCutoff = cutoff;
            light.spotCosCutoff = cosCutoff;
            light.constantAttenuation = constant;
            light.linearAttenuation = linear;
            light.quadraticAttenuation = quadratic;
            GLStateManager.ctx().frontMaterial.shininess = frontShininess;
            GLStateManager.ctx().backMaterial.shininess = backShininess;
            DirectGlExecutor.EXECUTOR.getError();
        }
    }

    @Test
    void compiledRangeRefusalsErrorOnReplayNotAtCompileTime() {
        int generation = GLSMLighting.getLightingGeneration();
        DirectGlExecutor.EXECUTOR.getError();
        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMLighting.glLightf(GL11.GL_LIGHT0, GL11.GL_SPOT_CUTOFF, 91.0f);
        GLSMLighting.glMaterialf(GL11.GL_FRONT, GL11.GL_SHININESS, 129.0f);
        DisplayListManager.glEndList();
        assertEquals(GL11.GL_NO_ERROR, DirectGlExecutor.EXECUTOR.getError(),
                "a COMPILE-only range refusal records no error at compile time");
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "replaying the compiled range refusal records GL_INVALID_VALUE");
        DirectGlExecutor.EXECUTOR.getError();
        assertEquals(generation, GLSMLighting.getLightingGeneration(),
                "the replayed range refusals move no generation");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMLighting.glLighti(GL11.GL_LIGHT0, GL11.GL_SPOT_EXPONENT, 129);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "COMPILE_AND_EXECUTE records the range refusal error at once");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                "replaying the COMPILE_AND_EXECUTE range refusal records its error again");
        assertEquals(generation, GLSMLighting.getLightingGeneration(),
                "neither execution nor replay of a range refusal moves generation");
    }

    private static void assertInvalidValue(String what, boolean bypass) {
        assertEquals(GL11.GL_INVALID_VALUE, DirectGlExecutor.EXECUTOR.getError(),
                what + " records GL_INVALID_VALUE (BYPASS_CACHE=" + bypass + ")");
    }
}
