package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.nio.IntBuffer;
import java.nio.ShortBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-facet-v040-0194: the 16-bit index pattern must be value-identical to the 32-bit
 * pattern (read as unsigned), for both stream windings, across the whole 16-bit range -
 * including the top quad, whose vertex indices cross the signed-short boundary - and
 * the width decision must flip exactly at {@link Lane1QuadIndices#UINT16_MAX_QUADS}.
 */
class Lane1QuadIndicesTest {

    @Test
    void fill16MatchesFillAsUnsignedForBothWindings() {
        int quads = Lane1QuadIndices.UINT16_MAX_QUADS;
        for (boolean general : new boolean[]{false, true}) {
            IntBuffer ints = IntBuffer.allocate(quads * 6);
            ShortBuffer shorts = ShortBuffer.allocate(quads * 6);
            Lane1QuadIndices.fill(ints, quads, general);
            Lane1QuadIndices.fill16(shorts, quads, general);
            for (int i = 0; i < quads * 6; i++) {
                assertEquals(ints.get(i), shorts.get(i) & 0xFFFF,
                        "index " + i + " (general=" + general + ") must carry the same value");
            }
        }
    }

    @Test
    void widthDecisionFlipsAtTheSixteenBitLimit() {
        assertEquals(16_384, Lane1QuadIndices.UINT16_MAX_QUADS);
        assertTrue(Lane1QuadIndices.sixteenBitForPeak(0));
        assertTrue(Lane1QuadIndices.sixteenBitForPeak(Lane1QuadIndices.UINT16_MAX_QUADS));
        assertFalse(Lane1QuadIndices.sixteenBitForPeak(Lane1QuadIndices.UINT16_MAX_QUADS + 1));
    }
}
