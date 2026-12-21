package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the contract of the per-texture parameter record extracted from {@code GlsmFrontend}
 * (refactor/giant-split-1): GL's defaults for unset pnames, the recorded/absent distinction the mirror
 * relies on, the per-name version the sampler re-confirm compares, the forget that a recycled name goes
 * through, and the record cap.
 */
class TextureParameterRecordTest {

    private static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    private static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    private static final int GL_TEXTURE_WRAP_S = 0x2802;
    private static final int GL_TEXTURE_WRAP_T = 0x2803;
    private static final int GL_TEXTURE_BORDER_COLOR = 0x1004;
    private static final int GL_LINEAR = 0x2601;
    private static final int GL_NEAREST_MIPMAP_LINEAR = 0x2702;
    private static final int GL_REPEAT = 0x2901;
    private static final int GL_CLAMP_TO_EDGE = 0x812F;
    private static final int GL_TEXTURE_MIN_LOD = 0x813A;
    private static final int GL_TEXTURE_MAX_LOD = 0x813B;
    private static final int GL_TEXTURE_LOD_BIAS = 0x8501;
    private static final int GL_TEXTURE_MAX_ANISOTROPY_EXT = 0x84FE;

    @Test
    void unsetPnamesAnswerGlDefaultsAndAreNotRecorded() {
        TextureParameterRecord record = new TextureParameterRecord();
        assertEquals(GL_REPEAT, record.valueOrDefault(7, GL_TEXTURE_WRAP_S));
        assertEquals(GL_REPEAT, record.valueOrDefault(7, GL_TEXTURE_WRAP_T));
        assertEquals(GL_LINEAR, record.valueOrDefault(7, GL_TEXTURE_MAG_FILTER));
        assertEquals(GL_NEAREST_MIPMAP_LINEAR, record.valueOrDefault(7, GL_TEXTURE_MIN_FILTER));
        assertEquals(0, record.valueOrDefault(7, 0x84CD));
        assertEquals(-1, record.recordedValue(7, GL_TEXTURE_WRAP_S));
        assertFalse(record.isRecorded(7, GL_TEXTURE_WRAP_S));
        assertEquals(0, record.version(7));
    }

    @Test
    void recordedValuesWinOverDefaultsAndBumpOnlyTheirOwnName() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.set(7, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        assertEquals(GL_CLAMP_TO_EDGE, record.valueOrDefault(7, GL_TEXTURE_WRAP_S));
        assertEquals(GL_CLAMP_TO_EDGE, record.recordedValue(7, GL_TEXTURE_WRAP_S));
        assertTrue(record.isRecorded(7, GL_TEXTURE_WRAP_S));
        assertEquals(1, record.version(7));
        record.set(7, GL_TEXTURE_MAG_FILTER, GL_LINEAR, "test");
        assertEquals(2, record.version(7));
        record.set(8, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        assertEquals(2, record.version(7));
        assertEquals(1, record.version(8));
        assertEquals(3, record.calls());
    }

    @Test
    void scalarBorderColorAndUnboundCallsAreNotRecorded() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.set(7, GL_TEXTURE_BORDER_COLOR, 123, "test");
        assertFalse(record.isRecorded(7, GL_TEXTURE_BORDER_COLOR));
        assertEquals(0, record.version(7));
        record.set(0, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        record.set(-3, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        assertEquals(0, record.calls());
        assertTrue(record.summary().contains("unbound=2"), record.summary());
    }

    @Test
    void vectorBorderColorIsRecordedVersionedAndForgotten() {
        TextureParameterRecord record = new TextureParameterRecord();
        float[] out = {9.0f, 9.0f, 9.0f, 9.0f};
        assertFalse(record.borderColor(7, out), "unrecorded reads GL's initial colour");
        assertEquals(0.0f, out[0]);
        assertEquals(0.0f, out[3]);
        record.setBorderColor(7, 1.0f, 0.5f, 0.25f, 1.0f, "test");
        assertEquals(1, record.version(7),
                "a border change bumps the version so the mirror re-confirms its sampler");
        assertTrue(record.borderColor(7, out));
        assertEquals(1.0f, out[0]);
        assertEquals(0.5f, out[1]);
        assertEquals(0.25f, out[2]);
        assertEquals(1.0f, out[3]);
        assertFalse(record.borderColor(8, out), "the colour is per texture name");
        record.forget(7);
        assertFalse(record.borderColor(7, out), "a recycled name must not inherit the colour");
        assertEquals(0.0f, out[0]);
    }

    @Test
    void forgetDropsOnlyThatNamesValuesAndKeepsVersionMonotonic() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.set(7, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        record.set(8, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        int confirmedBeforeForget = record.version(7);
        record.forget(7);
        assertFalse(record.isRecorded(7, GL_TEXTURE_WRAP_S));
        // Monotonic: never back to a count a surviving mirror may have confirmed (#1178 sampler collision).
        assertEquals(confirmedBeforeForget + 1, record.version(7));
        record.set(7, GL_TEXTURE_MIN_FILTER, 0x2600, "test");
        assertTrue(record.version(7) > confirmedBeforeForget + 1);
        assertEquals(GL_REPEAT, record.valueOrDefault(7, GL_TEXTURE_WRAP_S));
        assertTrue(record.isRecorded(8, GL_TEXTURE_WRAP_S));
        assertEquals(1, record.version(8));
    }

    @Test
    void versionTableGrowsPastItsInitialSize() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.set(5000, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE, "test");
        assertEquals(1, record.version(5000));
        assertEquals(GL_CLAMP_TO_EDGE, record.recordedValue(5000, GL_TEXTURE_WRAP_T));
    }

    @Test
    void summaryCountsTheRecord() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.set(7, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        record.set(7, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE, "test");
        String summary = record.summary();
        assertTrue(summary.startsWith("texture params: recorded=2 textures=1"), summary);
        assertTrue(summary.contains("wrapRepeat=1 wrapClamp=1"), summary);
        assertTrue(summary.contains("calls=2"), summary);
    }

    @Test
    void fractionalFloatParametersSurviveUnrounded() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.setFloat(7, GL_TEXTURE_LOD_BIAS, -0.5f, "test");
        record.setFloat(7, GL_TEXTURE_MAX_LOD, 2.5f, "test");
        record.setFloat(7, GL_TEXTURE_MAX_ANISOTROPY_EXT, 1.5f, "test");
        record.setFloat(7, GL_TEXTURE_MIN_LOD, 0.25f, "test");
        assertEquals(-0.5f, record.floatValueOr(7, GL_TEXTURE_LOD_BIAS, 0.0f));
        assertEquals(2.5f, record.floatValueOr(7, GL_TEXTURE_MAX_LOD, 1000.0f));
        assertEquals(1.5f, record.floatValueOr(7, GL_TEXTURE_MAX_ANISOTROPY_EXT, 1.0f));
        assertEquals(0.25f, record.floatValueOr(7, GL_TEXTURE_MIN_LOD, -1000.0f));
        // Int readers keep the rounded seat, and the recorded distinction still holds.
        assertEquals(0, record.recordedValue(7, GL_TEXTURE_LOD_BIAS));
        assertTrue(record.isRecorded(7, GL_TEXTURE_LOD_BIAS));
        assertEquals(4, record.version(7));
        assertTrue(record.summary().contains("floatRecorded=4"), record.summary());
    }

    @Test
    void lastWriteWinsAcrossIntAndFloatSpellings() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.setFloat(7, GL_TEXTURE_LOD_BIAS, -0.5f, "test");
        record.set(7, GL_TEXTURE_LOD_BIAS, -2, "test");
        assertEquals(-2.0f, record.floatValueOr(7, GL_TEXTURE_LOD_BIAS, 0.0f));
        record.setFloat(7, GL_TEXTURE_LOD_BIAS, 0.75f, "test");
        assertEquals(0.75f, record.floatValueOr(7, GL_TEXTURE_LOD_BIAS, 0.0f));
        assertEquals(1, record.recordedValue(7, GL_TEXTURE_LOD_BIAS));
    }

    @Test
    void floatSpellingOfAnEnumPnameRecordsAsIntAndUnsetFloatsAnswerFallback() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.setFloat(7, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        assertEquals(GL_CLAMP_TO_EDGE, record.recordedValue(7, GL_TEXTURE_WRAP_S));
        assertEquals(1.0f, record.floatValueOr(7, GL_TEXTURE_MAX_ANISOTROPY_EXT, 1.0f));
        assertEquals(-1000.0f, TextureParameterRecord.defaultFloatValue(GL_TEXTURE_MIN_LOD));
        assertEquals(1000.0f, TextureParameterRecord.defaultFloatValue(GL_TEXTURE_MAX_LOD));
        assertEquals(1.0f, TextureParameterRecord.defaultFloatValue(GL_TEXTURE_MAX_ANISOTROPY_EXT));
        assertEquals(0.0f, TextureParameterRecord.defaultFloatValue(GL_TEXTURE_LOD_BIAS));
        record.setFloat(0, GL_TEXTURE_LOD_BIAS, -0.5f, "test");
        assertEquals(0.0f, record.floatValueOr(0, GL_TEXTURE_LOD_BIAS, 0.0f));
    }

    @Test
    void forgetDropsFloatValuesToo() {
        TextureParameterRecord record = new TextureParameterRecord();
        record.setFloat(7, GL_TEXTURE_LOD_BIAS, -0.5f, "test");
        record.setFloat(8, GL_TEXTURE_LOD_BIAS, -0.5f, "test");
        record.forget(7);
        assertEquals(0.0f, record.floatValueOr(7, GL_TEXTURE_LOD_BIAS, 0.0f));
        assertEquals(-0.5f, record.floatValueOr(8, GL_TEXTURE_LOD_BIAS, 0.0f));
    }

    @Test
    void pastTheCapNewKeysAreCountedNotRecordedButExistingKeysStillUpdate() {
        TextureParameterRecord record = new TextureParameterRecord();
        for (int name = 1; name <= (1 << 16); name++) {
            record.set(name, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        }
        record.set(70000, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        assertFalse(record.isRecorded(70000, GL_TEXTURE_WRAP_S));
        assertTrue(record.summary().contains("overflow=1"), record.summary());
        record.set(1, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        assertEquals(GL_CLAMP_TO_EDGE, record.recordedValue(1, GL_TEXTURE_WRAP_S));
    }

    @Test
    void hugeTextureNamesRecordVersionAndForgetWithoutSizingTheTableToTheName() {
        TextureParameterRecord record = new TextureParameterRecord();
        int huge = Integer.MAX_VALUE;
        assertEquals(0, record.version(huge));
        record.forget(huge);
        assertEquals(0, record.version(huge), "forgetting a never-recorded name creates no version seat");
        record.set(huge, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        assertEquals(GL_CLAMP_TO_EDGE, record.recordedValue(huge, GL_TEXTURE_WRAP_S));
        assertEquals(1, record.version(huge));
        record.setBorderColor(huge, 1.0f, 0.0f, 0.0f, 1.0f, "test");
        assertEquals(2, record.version(huge));
        int confirmedBeforeForget = record.version(huge);
        record.forget(huge);
        assertFalse(record.isRecorded(huge, GL_TEXTURE_WRAP_S));
        assertEquals(confirmedBeforeForget + 1, record.version(huge),
                "the sparse seat keeps the monotonic forget bump (#1178)");
        record.set(huge, GL_TEXTURE_WRAP_T, GL_REPEAT, "test");
        assertEquals(confirmedBeforeForget + 2, record.version(huge));
        // Ordinary names keep their own seats beside the sparse one.
        record.set(7, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        assertEquals(1, record.version(7));
    }

    @Test
    void floatSetterCannotGrowTheIntRecordPastItsCap() {
        TextureParameterRecord record = new TextureParameterRecord();
        for (int name = 1; name <= (1 << 16); name++) {
            record.set(name, GL_TEXTURE_WRAP_S, GL_REPEAT, "test");
        }
        record.setFloat(70000, GL_TEXTURE_LOD_BIAS, -0.5f, "test");
        assertFalse(record.isRecorded(70000, GL_TEXTURE_LOD_BIAS),
                "a float-spelled call must not put the int record past its cap");
        assertEquals(0.0f, record.floatValueOr(70000, GL_TEXTURE_LOD_BIAS, 0.0f),
                "a refused call puts neither record");
        assertTrue(record.summary().contains("overflow=1"), record.summary());
        // An existing key still updates at the cap, float spelling included.
        record.setFloat(1, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE, "test");
        assertEquals(GL_CLAMP_TO_EDGE, record.recordedValue(1, GL_TEXTURE_WRAP_S));
    }
}
