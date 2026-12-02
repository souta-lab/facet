package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The level/pass light census's contract: the span scan counts both-zero and
 * per-component-zero vertices in the family's ubyte-pair form, the
 * aggregation splits by (program, pass, level) with the unreadable form
 * counted rather than dropped, and the table lines decode their bucket keys
 * back to the coordinates they were aggregated under.
 */
class LightLevelDumpTest {

    @BeforeEach
    void setUp() {
        LightLevelDump.resetForTest();
        LightLevelDump.setEnabledForTest(true);
    }

    @AfterEach
    void tearDown() {
        LightLevelDump.setEnabledForTest(false);
        LightLevelDump.resetForTest();
    }

    /** A packed vertex span: 12-byte vertices, the light pair at offset 4. */
    private static ByteBuffer span(int[][] lightPairs) {
        ByteBuffer shadow = ByteBuffer.allocate(lightPairs.length * 12);
        for (int v = 0; v < lightPairs.length; v++) {
            shadow.put(v * 12 + 4, (byte) lightPairs[v][0]);
            shadow.put(v * 12 + 5, (byte) lightPairs[v][1]);
        }
        return shadow;
    }

    @Test
    void scanCountsDarkAndPerComponentZeros() {
        ByteBuffer shadow = span(new int[][]{{0, 0}, {14, 200}, {0, 5}, {0, 0}, {255, 255}});
        long[] scan = LightLevelDump.scanLight(shadow, 4, 12, 5);
        assertArrayEquals(new long[]{5, 2, 3, 2}, scan);
    }

    @Test
    void referencedScanCountsOnlyDistinctReferencedVertices() {
        // Vertices 0..4 as in span(); indices reference {4,1,4,0} with baseVertex 0:
        // distinct referenced = {0,1,4}, of which vertex 0 alone is dark.
        ByteBuffer shadow = span(new int[][]{{0, 0}, {14, 200}, {0, 5}, {0, 0}, {255, 255}});
        long[] ref = LightLevelDump.scanReferenced(shadow, 4, 12, new int[]{4, 1, 4, 0}, 4, 0);
        assertArrayEquals(new long[]{3, 1}, ref);
        // Unreferenced vertices are never counted, however dark they are.
        long[] ref2 = LightLevelDump.scanReferenced(shadow, 4, 12, new int[]{1, 4}, 2, 0);
        assertArrayEquals(new long[]{2, 0}, ref2);
        assertNull(LightLevelDump.scanReferenced(shadow, 4, 12, new int[]{}, 0, 0));
    }

    @Test
    void scanRefusesSpansOutsideTheShadow() {
        ByteBuffer shadow = span(new int[][]{{0, 0}, {1, 1}});
        assertNull(LightLevelDump.scanLight(shadow, 4, 12, 3));
        assertNull(LightLevelDump.scanLight(shadow, 4, 12, 0));
        assertNull(LightLevelDump.scanLight(shadow, -1, 12, 2));
    }

    @Test
    void scanCapsTheVertexCount() {
        ByteBuffer shadow = ByteBuffer.allocate((LightLevelDump.SCAN_CAP + 100) * 2);
        long[] scan = LightLevelDump.scanLight(shadow, 0, 2, LightLevelDump.SCAN_CAP + 100);
        assertEquals(LightLevelDump.SCAN_CAP, scan[0]);
        assertEquals(LightLevelDump.SCAN_CAP, scan[1]);
    }

    @Test
    void aggregationSplitsByPassAndLevel() {
        LightLevelDump.noteDraw(41, 0, 2, 10, -3, 100, 30, 40, 35);
        LightLevelDump.noteDraw(41, 0, 2, 11, -3, 100, 30, 40, 35);
        LightLevelDump.noteDraw(41, 1, 2, 10, -3, 50, 0, 0, 0);
        LightLevelDump.noteDraw(41, 0, 5, 0, 0, -1, 0, 0, 0);
        Map<Long, long[]> table = LightLevelDump.tableForTest();
        assertEquals(4, LightLevelDump.familyDrawsForTest());
        long[] surface = table.get(LightLevelDump.key(41, 0, 2));
        assertArrayEquals(new long[]{2, 200, 60, 80, 70, 0, 0, 0}, surface);
        long[] otherPass = table.get(LightLevelDump.key(41, 1, 2));
        assertArrayEquals(new long[]{1, 50, 0, 0, 0, 0, 0, 0}, otherPass);
        long[] unreadable = table.get(LightLevelDump.key(41, 0, 5));
        assertArrayEquals(new long[]{1, 0, 0, 0, 0, 1, 0, 0}, unreadable);
    }

    @Test
    void tableLineDecodesItsBucketKey() {
        Map<Long, long[]> table = Map.of(LightLevelDump.key(41, 3, 5),
                new long[]{7, 1000, 250, 300, 280, 0, 800, 200});
        List<String> lines = LightLevelDump.tableLines(32768, table);
        assertEquals("SNAPSHOT draws=32768 buckets=1", lines.get(0));
        assertEquals("prog=41 pass=3 level=5 draws=7 verts=1000 dark=250 darkPct=25.0"
                + " c0z=300 c1z=280 unreadable=0 refVerts=800 refDark=200 refDarkPct=25.0", lines.get(1));
    }

    @Test
    void tableLineReportsNoPercentageWithoutVertices() {
        long[] bucket = new long[]{1, 0, 0, 0, 0, 1, 0, 0};
        assertTrue(LightLevelDump.tableLine(41, -1, -2, bucket)
                .contains("darkPct=n/a"));
    }

    @Test
    void detailLineCarriesTheTileCoordinates() {
        assertEquals("prog=41 pass=0 level=2 tile=10,-3 verts=64 dark=64 darkPct=100.0",
                LightLevelDump.detailLine(41, 0, 2, 10, -3, 64, 64));
    }

    @Test
    void shapeLineIsOwedOncePerProgram() {
        assertTrue(LightLevelDump.shapeWanted(41));
        LightLevelDump.noteShape(41, "compiled=1 attrs=[] resolved=[] via=none");
        assertFalse(LightLevelDump.shapeWanted(41));
        assertTrue(LightLevelDump.shapeWanted(42));
        LightLevelDump.setEnabledForTest(false);
        assertFalse(LightLevelDump.shapeWanted(43));
    }

    @Test
    void disabledNoteDrawAggregatesNothing() {
        LightLevelDump.setEnabledForTest(false);
        LightLevelDump.noteDraw(41, 0, 2, 0, 0, 10, 5, 5, 5);
        assertEquals(0, LightLevelDump.familyDrawsForTest());
        assertTrue(LightLevelDump.tableForTest().isEmpty());
    }
}
