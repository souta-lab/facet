package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The published point-size and line-width ranges are answered to GL queries exactly as
 * frozen, so {@link GlDeviceLimits#publish} refuses a range that is not finite, positive
 * and ordered (and a granularity that is not finite and non-negative) by name, leaving
 * the previous snapshot answering.
 */
class GlDeviceLimitsPublishRangeContractTest {

    @AfterEach
    void unpublish() {
        GlDeviceLimits.unpublish();
    }

    private static void publish(float pointMin, float pointMax, float granularity,
                                float lineMin, float lineMax) {
        GlDeviceLimits.publish(8192, 4096, 4096, 24, 48,
                pointMin, pointMax, granularity, lineMin, lineMax, true);
    }

    @Test
    void validRangesPublishAndAnswer() {
        publish(1.0f, 255.875f, 0.125f, 1.0f, 8.0f);
        assertEquals(1.0f, GlDeviceLimits.pointSizeRangeMin());
        assertEquals(255.875f, GlDeviceLimits.pointSizeRangeMax());
        assertEquals(0.125f, GlDeviceLimits.pointSizeGranularity());
        assertEquals(1.0f, GlDeviceLimits.lineWidthMin());
        assertEquals(8.0f, GlDeviceLimits.lineWidthMax());
    }

    @Test
    void collapsedRangesPublish() {
        publish(1.0f, 1.0f, 1.0f, 1.0f, 1.0f);
        assertEquals(1.0f, GlDeviceLimits.pointSizeRangeMax());
        assertEquals(1.0f, GlDeviceLimits.lineWidthMax());
    }

    @Test
    void nonFinitePointRangeRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> publish(Float.NaN, 8.0f, 0.125f, 1.0f, 8.0f));
        assertTrue(e.getMessage().contains("pointSizeRange"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> publish(1.0f, Float.POSITIVE_INFINITY, 0.125f, 1.0f, 8.0f));
    }

    @Test
    void invertedOrNonPositivePointRangeRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> publish(8.0f, 1.0f, 0.125f, 1.0f, 8.0f));
        assertTrue(e.getMessage().contains("pointSizeRange"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> publish(0.0f, 8.0f, 0.125f, 1.0f, 8.0f));
    }

    @Test
    void badGranularityRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> publish(1.0f, 8.0f, Float.NaN, 1.0f, 8.0f));
        assertTrue(e.getMessage().contains("pointSizeGranularity"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> publish(1.0f, 8.0f, -0.125f, 1.0f, 8.0f));
    }

    @Test
    void badLineRangeRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> publish(1.0f, 8.0f, 0.125f, 8.0f, 1.0f));
        assertTrue(e.getMessage().contains("lineWidthRange"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> publish(1.0f, 8.0f, 0.125f, Float.NaN, 8.0f));
    }

    @Test
    void refusedPublishLeavesPreviousSnapshotAnswering() {
        publish(1.0f, 64.0f, 0.25f, 1.0f, 4.0f);
        assertThrows(IllegalArgumentException.class,
                () -> publish(Float.NaN, 8.0f, 0.125f, 1.0f, 8.0f));
        assertEquals(64.0f, GlDeviceLimits.pointSizeRangeMax());
        assertEquals(0.25f, GlDeviceLimits.pointSizeGranularity());
        assertEquals(4.0f, GlDeviceLimits.lineWidthMax());
    }
}
