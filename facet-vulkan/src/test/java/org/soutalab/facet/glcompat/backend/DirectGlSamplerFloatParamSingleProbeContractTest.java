package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf seat 62 under #1822: {@code samplerParamsOf} read its four float
 * parameters (min/max LOD, LOD bias, max anisotropy) through a helper that
 * probed {@code floatParams} twice for every recorded pname -
 * {@code containsKey}, then {@code get} - while the int parameters beside
 * them already answered with one {@code getOrDefault} probe. The helper's
 * whole question is "the recorded value, or GL's initial when never set",
 * which is exactly {@code getOrDefault(pname, fallback)}: a recorded value
 * equal to the fallback answers the same either way, so no
 * absent-vs-recorded distinction is lost. (The sampler cross-ledger
 * fallback and the max/base-level forwards do need that distinction and
 * keep {@code containsKey}.) These tests pin the answers that must not
 * move: unset fallbacks, recorded values including 0, fallback-equal
 * values, signed zero, NaN and infinities, overwrite, and removal back to
 * the fallback.
 */
class DirectGlSamplerFloatParamSingleProbeContractTest {

    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_MIN_LOD = 0x813A;
    private static final int GL_TEXTURE_MAX_LOD = 0x813B;
    private static final int GL_TEXTURE_LOD_BIAS = 0x8501;
    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;

    private static final int[] PNAMES = {
            GL_TEXTURE_MIN_LOD, GL_TEXTURE_MAX_LOD,
            GL_TEXTURE_LOD_BIAS, GL_TEXTURE_MAX_ANISOTROPY_EXT};
    private static final float[] FALLBACKS = {-1000.0f, 1000.0f, 0.0f, 1.0f};

    private static float[] answers(SamplerParams params) {
        return new float[]{params.minLod(), params.maxLod(),
                params.lodBias(), params.maxAnisotropy()};
    }

    private static void assertBits(float expected, float actual, String what) {
        assertEquals(Float.floatToRawIntBits(expected), Float.floatToRawIntBits(actual),
                what + ": expected " + expected + " but got " + actual);
    }

    private static void assertAnswers(DirectGlRecords.Texture rec, float[] expected, String what) {
        float[] actual = answers(DirectGlResourceStore.samplerParamsOf(rec));
        for (int i = 0; i < PNAMES.length; i++) {
            assertBits(expected[i], actual[i],
                    what + " pname 0x" + Integer.toHexString(PNAMES[i]));
        }
    }

    @Test
    void unsetFloatParamsAnswerGlInitials() {
        DirectGlResourceStore store = new DirectGlRuntime().resourceStore;
        int texture = store.genTextures();
        store.bindTexture(GL_TEXTURE_2D, texture);
        assertAnswers(store.textures.get(texture), FALLBACKS, "unset");
    }

    @Test
    void recordedFloatParamsAnswerRecordedValues() {
        DirectGlResourceStore store = new DirectGlRuntime().resourceStore;
        int texture = store.genTextures();
        store.bindTexture(GL_TEXTURE_2D, texture);
        DirectGlRecords.Texture rec = store.textures.get(texture);

        // Distinct values, then recorded zeros (which must not read as the
        // -1000 / 1000 / 1 fallbacks), then values exactly equal to each
        // fallback (which answer the same recorded or absent).
        float[][] rounds = {
                {-2.5f, 7.25f, 0.5f, 8.0f},
                {0.0f, 0.0f, -0.0f, 0.0f},
                {-1000.0f, 1000.0f, 0.0f, 1.0f},
                {Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NaN, Float.NaN},
        };
        for (float[] round : rounds) {
            for (int i = 0; i < PNAMES.length; i++) {
                store.texParameterf(GL_TEXTURE_2D, PNAMES[i], round[i]);
            }
            assertAnswers(rec, round, "recorded round");
        }
        assertTrue(Float.isNaN(DirectGlResourceStore.samplerParamsOf(rec).lodBias()),
                "a recorded NaN bias stays NaN, not the 0 fallback");

        // Overwrite wins, and removing the record returns to the fallback.
        store.texParameterf(GL_TEXTURE_2D, GL_TEXTURE_MIN_LOD, 3.0f);
        assertBits(3.0f, DirectGlResourceStore.samplerParamsOf(rec).minLod(), "overwrite");
        rec.floatParams.remove(GL_TEXTURE_MIN_LOD);
        assertBits(-1000.0f, DirectGlResourceStore.samplerParamsOf(rec).minLod(),
                "removed record falls back");
    }

    @Test
    void randomRecordedSubsetsMatchPresenceModel() {
        DirectGlResourceStore store = new DirectGlRuntime().resourceStore;
        int texture = store.genTextures();
        store.bindTexture(GL_TEXTURE_2D, texture);
        DirectGlRecords.Texture rec = store.textures.get(texture);

        float[] pool = {0.0f, -0.0f, 1.0f, -1000.0f, 1000.0f, Float.NaN,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 2.5f, -7.25f};
        Random random = new Random(182262L);
        for (int trial = 0; trial < 2000; trial++) {
            float[] expected = FALLBACKS.clone();
            for (int i = 0; i < PNAMES.length; i++) {
                if (random.nextInt(10) < 7) {
                    float value = random.nextBoolean()
                            ? pool[random.nextInt(pool.length)]
                            : (random.nextFloat() - 0.5f) * 4000.0f;
                    rec.floatParams.put(PNAMES[i], value);
                    expected[i] = value;
                } else {
                    rec.floatParams.remove(PNAMES[i]);
                }
            }
            assertAnswers(rec, expected, "random trial " + trial);
        }
    }

    @Test
    void absentFloatParamQueriesAnswerZeroNotTheNaNDefault() {
        // The ledger's default return value is NaN (floatParamOr's absence
        // signal), so the query readers must not route through
        // getOrDefault: fastutil 8's primitive dispatch compares the
        // fetched value to that default, and NaN != NaN would answer an
        // absent pname as a recorded NaN. Absent answers 0f; a recorded
        // NaN, -0 and value answer as recorded; removal returns to 0f.
        DirectGlResourceStore store = new DirectGlRuntime().resourceStore;
        int texture = store.genTextures();
        store.bindTexture(GL_TEXTURE_2D, texture);
        DirectGlRecords.Texture rec = store.textures.get(texture);
        for (int pname : PNAMES) {
            assertBits(0f, store.getTexParameterf(GL_TEXTURE_2D, pname),
                    "absent getTexParameterf 0x" + Integer.toHexString(pname));
            assertBits(0f, store.getTextureParameterf(texture, GL_TEXTURE_2D, pname),
                    "absent getTextureParameterf 0x" + Integer.toHexString(pname));
        }
        store.texParameterf(GL_TEXTURE_2D, GL_TEXTURE_LOD_BIAS, Float.NaN);
        store.texParameterf(GL_TEXTURE_2D, GL_TEXTURE_MIN_LOD, -0.0f);
        store.texParameterf(GL_TEXTURE_2D, GL_TEXTURE_MAX_ANISOTROPY_EXT, 8.0f);
        assertTrue(Float.isNaN(store.getTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_LOD_BIAS)),
                "recorded NaN answers as recorded");
        assertTrue(Float.isNaN(store.getTextureParameterf(texture, GL_TEXTURE_2D,
                GL_TEXTURE_LOD_BIAS)), "recorded NaN answers as recorded (DSA)");
        assertBits(-0.0f, store.getTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_MIN_LOD),
                "recorded -0 answers bit-exact");
        assertBits(8.0f, store.getTextureParameterf(texture, GL_TEXTURE_2D,
                GL_TEXTURE_MAX_ANISOTROPY_EXT), "recorded value answers as recorded");
        rec.floatParams.remove(GL_TEXTURE_LOD_BIAS);
        assertBits(0f, store.getTexParameterf(GL_TEXTURE_2D, GL_TEXTURE_LOD_BIAS),
                "removed record answers 0f again");
        assertBits(0f, store.getTextureParameterf(texture, GL_TEXTURE_2D,
                GL_TEXTURE_LOD_BIAS), "removed record answers 0f again (DSA)");
    }
}
