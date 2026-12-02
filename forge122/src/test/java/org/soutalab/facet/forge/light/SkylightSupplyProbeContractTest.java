package org.soutalab.facet.forge.light;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the R-287 skylight supply probe's counting core
 * (DIAG-R287-BAKER-INPUT section 4): the surface sample must follow
 * {@code Chunk.getLightFor}'s null-storage rule (an absent section reads as
 * fully lit, never as zero), the nibble reads must follow the vanilla
 * packing (index {@code y' << 8 | z << 4 | x}, even indices in the low
 * nibble), and the all-zero count must cover present sections only.
 */
final class SkylightSupplyProbeContractTest {

    /** Builds one section of skylight data with a single nibble set. */
    private static byte[] sectionWith(int x, int yInSection, int z, int value) {
        byte[] data = new byte[2048];
        // Fill with 0xFF (all nibbles 15) so only the addressed nibble differs.
        java.util.Arrays.fill(data, (byte) 0xFF);
        int index = yInSection << 8 | z << 4 | x;
        if ((index & 1) == 0) {
            data[index >> 1] = (byte) (data[index >> 1] & 0xF0 | value & 0x0F);
        } else {
            data[index >> 1] = (byte) (data[index >> 1] & 0x0F | (value & 0x0F) << 4);
        }
        return data;
    }

    private static int[] flatHeightMap(int h) {
        int[] heightMap = new int[256];
        java.util.Arrays.fill(heightMap, h);
        return heightMap;
    }

    @Test
    void absentSectionsReadAsLitNotZero() {
        byte[][] sky = new byte[16][];
        SkylightSupplyProbe.Stats stats = SkylightSupplyProbe.count(sky, 0, flatHeightMap(70));
        assertEquals(0, stats.surfZeros);
        assertEquals(0, stats.surfBelowZeros);
        assertEquals(0, stats.allZeros);
        assertEquals(0, stats.sections);
    }

    @Test
    void surfaceSampleReadsTheBakersHeight() {
        // Surface at y=64..79 section (index 4): heightmap 70 means the baker
        // reads at y=70, in-section y=6. Zero exactly one column there.
        byte[][] sky = new byte[16][];
        sky[4] = sectionWith(3, 6, 5, 0);
        int[] heightMap = flatHeightMap(70);
        SkylightSupplyProbe.Stats stats = SkylightSupplyProbe.count(sky, 1, heightMap);
        assertEquals(1, stats.surfZeros);
        // The below sample (y=69, in-section 5) is untouched: still lit.
        assertEquals(0, stats.surfBelowZeros);
        // Exactly one zero nibble exists in the whole section.
        assertEquals(1, stats.allZeros);
    }

    @Test
    void oddIndexNibbleLivesInTheHighHalf() {
        // x=1 makes the index odd: the value must come from the high nibble.
        byte[][] sky = new byte[16][];
        sky[4] = sectionWith(1, 6, 0, 0);
        SkylightSupplyProbe.Stats stats =
                SkylightSupplyProbe.count(sky, 1, flatHeightMap(70));
        assertEquals(1, stats.surfZeros);
        assertEquals(1, stats.allZeros);
    }

    @Test
    void allZeroCountsEveryNibbleOfPresentSectionsOnly() {
        byte[][] sky = new byte[16][];
        sky[0] = new byte[2048]; // all zero: 4096 nibbles
        sky[1] = sectionWith(0, 0, 0, 15); // all 15 except none zero
        SkylightSupplyProbe.Stats stats = SkylightSupplyProbe.count(sky, 2, flatHeightMap(70));
        assertEquals(4096, stats.allZeros);
        assertEquals(2, stats.sections);
        // Surface samples sit in absent sections (height 70 -> section 4): lit.
        assertEquals(0, stats.surfZeros);
    }

    @Test
    void belowSurfaceSampleReadsOneCellDown() {
        // Zero at y=69 (in-section 5 of section 4), lit at y=70.
        byte[][] sky = new byte[16][];
        sky[4] = sectionWith(0, 5, 0, 0);
        SkylightSupplyProbe.Stats stats =
                SkylightSupplyProbe.count(sky, 1, flatHeightMap(70));
        assertEquals(0, stats.surfZeros);
        assertEquals(1, stats.surfBelowZeros);
    }
}
