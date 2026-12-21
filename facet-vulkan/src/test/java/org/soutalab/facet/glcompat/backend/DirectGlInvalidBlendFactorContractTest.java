package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * glBlendFunc, glBlendFuncSeparate and glBlendFuncSeparatei accept
 * only the blend factors; any other value generates GL_INVALID_ENUM
 * and leaves the recorded state unchanged. The tracker recorded any
 * value verbatim, so the GL_BLEND_SRC_* and GL_BLEND_DST_* queries
 * answered the garbage back and blendFactor() silently mapped it to
 * ONE. Valid factors, the SRC1 dual-source set included, stay legal.
 */
class DirectGlInvalidBlendFactorContractTest {

    private static final int GL_ZERO = 0;
    private static final int GL_ONE = 1;
    private static final int GL_SRC_ALPHA = 0x0302;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 0x0303;
    private static final int GL_BLEND_SRC_RGB = 0x80C9;
    private static final int GL_BLEND_DST_RGB = 0x80C8;
    private static final int GL_BLEND_SRC_ALPHA = 0x80CB;
    private static final int GL_BLEND_DST_ALPHA = 0x80CA;
    private static final int GL_INVALID_ENUM = 0x0500;
    private static final int GL_NO_ERROR = 0;

    private static DirectGlStateTracker freshTracker() {
        return new DirectGlRuntime().stateTracker;
    }

    private static void assertDefaults(DirectGlStateTracker tracker) {
        assertEquals(GL_ONE, tracker.getInteger(GL_BLEND_SRC_RGB));
        assertEquals(GL_ZERO, tracker.getInteger(GL_BLEND_DST_RGB));
        assertEquals(GL_ONE, tracker.getInteger(GL_BLEND_SRC_ALPHA));
        assertEquals(GL_ZERO, tracker.getInteger(GL_BLEND_DST_ALPHA));
        assertArrayEquals(new int[] {GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO},
                tracker.blendFuncForBuffer(1),
                "invalid factor leaves per-buffer factors unchanged");
    }

    @Test
    void invalidFactorsAreRefusedAndRecordedAsError() {
        DirectGlStateTracker tracker = freshTracker();
        assertEquals(GL_NO_ERROR, tracker.getError());
        // A recorded per-buffer deviation must survive a refused call too.
        tracker.blendFuncSeparatei(1, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO);
        for (int bad : new int[] {2, 0x0309, 0x8006, 0x88F8, -1}) {
            tracker.blendFunc(bad, GL_ONE);
            assertDefaults(tracker);
            assertEquals(GL_INVALID_ENUM, tracker.getError());
            assertEquals(GL_NO_ERROR, tracker.getError(), "error is read-and-clear");

            tracker.blendFunc(GL_ONE, bad);
            assertDefaults(tracker);
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendFuncSeparate(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, bad);
            assertDefaults(tracker);
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendFuncSeparate(bad, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ZERO);
            assertDefaults(tracker);
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendFuncSeparatei(0, GL_SRC_ALPHA, bad, GL_ONE, GL_ZERO);
            assertDefaults(tracker);
            assertEquals(GL_INVALID_ENUM, tracker.getError());

            tracker.blendFuncSeparatei(1, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, bad, GL_ZERO);
            assertDefaults(tracker);
            assertEquals(GL_INVALID_ENUM, tracker.getError());
        }
    }

    @Test
    void validFactorsStayLegal() {
        DirectGlStateTracker tracker = freshTracker();
        for (int factor : new int[] {GL_ZERO, GL_ONE, 0x0300, 0x0301, GL_SRC_ALPHA,
                GL_ONE_MINUS_SRC_ALPHA, 0x0304, 0x0305, 0x0306, 0x0307, 0x0308,
                0x8001, 0x8002, 0x8003, 0x8004, 0x88F9, 0x88FA, 0x8589, 0x88FB}) {
            tracker.blendFuncSeparate(factor, GL_ONE, GL_ONE, GL_ZERO);
            assertEquals(factor, tracker.getInteger(GL_BLEND_SRC_RGB));
        }
        tracker.blendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        assertEquals(GL_SRC_ALPHA, tracker.getInteger(GL_BLEND_SRC_RGB));
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, tracker.getInteger(GL_BLEND_DST_RGB));
        assertEquals(GL_SRC_ALPHA, tracker.getInteger(GL_BLEND_SRC_ALPHA));
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, tracker.getInteger(GL_BLEND_DST_ALPHA));
        tracker.blendFuncSeparatei(1, 0x88F9, GL_ONE_MINUS_SRC_ALPHA, 0x8589, GL_ZERO);
        assertArrayEquals(new int[] {0x88F9, GL_ONE_MINUS_SRC_ALPHA, 0x8589, GL_ZERO},
                tracker.blendFuncForBuffer(1));
        assertEquals(GL_NO_ERROR, tracker.getError());
    }
}
