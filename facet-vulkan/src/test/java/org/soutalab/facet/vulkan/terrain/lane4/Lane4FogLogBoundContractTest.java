package org.soutalab.facet.vulkan.terrain.lane4;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the FACET_LOD_FOG bound: fog values animate continuously, so the old
 * formatted-line comparison printed on nearly every frame of a transition.
 * The quantized key absorbs sub-chunk / sub-0.0005 drift, continuous changes
 * print at most once per interval, and discrete changes print immediately.
 */
class Lane4FogLogBoundContractTest {

    private static String key(float rawStart, float rawDensity, int rawMode, int rdChunks) {
        return Lane4LodFrontend.fogLogKey(rawMode, rawStart, 192.0f, rawDensity,
                1, 1536.0f, 2048.0f, 0.0015f, 2048.0f, 128, rdChunks);
    }

    @Test
    void subChunkAndSubDensityDriftKeepsTheSameKey() {
        assertEquals(key(144.0f, 0.0010f, 1, 12), key(147.9f, 0.0012f, 1, 12),
                "animated drift inside one bucket must not print");
        assertNotEquals(key(144.0f, 0.0010f, 1, 12), key(160.0f, 0.0010f, 1, 12),
                "a chunk-scale move is a material change");
        assertNotEquals(key(144.0f, 0.0010f, 1, 12), key(144.0f, 0.0020f, 1, 12),
                "a density move past the bucket is a material change");
    }

    @Test
    void firstAndDiscreteChangesPrintImmediately() {
        String base = key(144.0f, 0.0010f, 1, 12);
        assertTrue(Lane4LodFrontend.fogLineDue(null, base, 1L), "first line prints");
        assertFalse(Lane4LodFrontend.fogLineDue(base, base,
                Lane4LodFrontend.FOG_LOG_MIN_INTERVAL_CALLS * 10L),
                "unchanged key never prints, however long since the last line");
        assertTrue(Lane4LodFrontend.fogLineDue(base, key(144.0f, 0.0010f, 2, 12), 1L),
                "a mode change prints without waiting out the interval");
        assertTrue(Lane4LodFrontend.fogLineDue(base, key(144.0f, 0.0010f, 1, 16), 1L),
                "a render-distance change prints without waiting out the interval");
    }

    @Test
    void continuousChangeWaitsOutTheInterval() {
        String base = key(144.0f, 0.0010f, 1, 12);
        String moved = key(160.0f, 0.0010f, 1, 12);
        assertFalse(Lane4LodFrontend.fogLineDue(base, moved, 1L),
                "boundary oscillation cannot print per frame");
        assertFalse(Lane4LodFrontend.fogLineDue(base, moved,
                Lane4LodFrontend.FOG_LOG_MIN_INTERVAL_CALLS - 1L));
        assertTrue(Lane4LodFrontend.fogLineDue(base, moved,
                Lane4LodFrontend.FOG_LOG_MIN_INTERVAL_CALLS),
                "the suppressed change prints once due, carrying the current line");
    }
}
