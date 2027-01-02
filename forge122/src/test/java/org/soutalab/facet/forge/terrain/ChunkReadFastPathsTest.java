package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the packed-id counting core of {@link ChunkReadFastPaths}. The core is pure
 * arithmetic over the {@code BitArray} backing layout (entries of {@code bits} bits packed
 * {@code 64 / bits} per long, never crossing a long boundary), so it is exercised here directly
 * with hand-packed longs - the production code path, not a reimplementation of it.
 */
class ChunkReadFastPathsTest {

    /** Packs {@code ids} into backing longs exactly the way vanilla's BitArray writes them. */
    private static long[] pack(int bits, int[] ids) {
        int valuesPerLong = 64 / bits;
        long[] longs = new long[(ids.length + valuesPerLong - 1) / valuesPerLong];
        for (int i = 0; i < ids.length; i++) {
            longs[i / valuesPerLong] |= (long) ids[i] << ((i % valuesPerLong) * bits);
        }
        return longs;
    }

    @Test
    void countsEveryEntryAtFourBits() {
        int[] ids = new int[4096];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = i % 5;
        }
        int[] counts = new int[16];
        assertTrue(ChunkReadFastPaths.countPaletteIds(pack(4, ids), 4, 4096, counts));
        // 4096 = 5 * 819 + 1, so id 0 occurs once more than ids 1..4.
        assertArrayEquals(new int[]{820, 819, 819, 819, 819, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}, counts);
    }

    @Test
    void countsEveryEntryAtEightBitsAcrossLongBoundaries() {
        int[] ids = new int[4096];
        for (int i = 0; i < ids.length; i++) {
            ids[i] = (i * 7) % 251;
        }
        int[] counts = new int[256];
        assertTrue(ChunkReadFastPaths.countPaletteIds(pack(8, ids), 8, 4096, counts));
        int total = 0;
        for (int n : counts) {
            total += n;
        }
        org.junit.jupiter.api.Assertions.assertEquals(4096, total);
        // id of entry 0 is 0, of entry 1 is 7: both must be present with at least one hit.
        assertTrue(counts[0] > 0 && counts[7] > 0);
    }

    @Test
    void declinesAnIdOutsideTheCountsArray() {
        int[] ids = new int[4096];
        ids[123] = 9;
        int[] counts = new int[8];
        assertFalse(ChunkReadFastPaths.countPaletteIds(pack(4, ids), 4, 4096, counts));
    }

    @Test
    void declinesAShortBackingArray() {
        int[] counts = new int[16];
        assertFalse(ChunkReadFastPaths.countPaletteIds(new long[4], 4, 4096, counts));
    }
}
