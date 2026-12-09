package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * q-facet-v040-0931: the attach readback's whole-frame statistics are a pure function over
 * AARRGGBB pixels, pinned here so the leg's blackFraction / nearBlackFraction numbers rest on
 * the same thresholds the outcap verdict used (black: max channel at most 8; near-black: at
 * most 24), and so the mode colour is the terrain colour a bright frame must report.
 */
class Lane1AttachReadbackStatsTest {

    @Test
    void emptyInputReportsZeroSamples() {
        Lane1AttachReadback.Stats stats = Lane1AttachReadback.Stats.of(null);
        assertEquals(0, stats.samples);
        assertEquals(0, stats.modeCount);
    }

    @Test
    void blackAndNearBlackThresholdsAreSeparated() {
        int[] pixels = {
                0xFF000000, // pure black
                0xFF080808, // max channel 8: black
                0xFF180000, // max channel 24: near-black only
                0xFF7E2419, // dirt colour from the outcap verdict: neither
        };
        Lane1AttachReadback.Stats stats = Lane1AttachReadback.Stats.of(pixels);
        assertEquals(4, stats.samples);
        assertEquals(0.5, stats.blackFraction);
        assertEquals(0.75, stats.nearBlackFraction);
    }

    @Test
    void modeIsTheMostFrequentColour() {
        int dirt = 0xFF7E2419;
        int grass = 0xFF336D54;
        Lane1AttachReadback.Stats stats = Lane1AttachReadback.Stats.of(
                new int[]{dirt, grass, dirt, 0xFF000000});
        assertEquals(dirt, stats.modeArgb);
        assertEquals(2, stats.modeCount);
        assertEquals(0.25, stats.blackFraction);
    }
}
