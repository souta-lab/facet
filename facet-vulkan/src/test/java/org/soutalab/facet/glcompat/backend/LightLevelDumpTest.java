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
        assertArrayEquals(new long[]{2, 200, 60, 80, 70, 0}, surface);
        long[] otherPass = table.get(LightLevelDump.key(41, 1, 2));
        assertArrayEquals(new long[]{1, 50, 0, 0, 0, 0}, otherPass);
        long[] unreadable = table.get(LightLevelDump.key(41, 0, 5));
        assertArrayEquals(new long[]{1, 0, 0, 0, 0, 1}, unreadable);
    }

    @Test
    void tableLineDecodesItsBucketKey() {
        Map<Long, long[]> table = Map.of(LightLevelDump.key(41, 3, 5),
                new long[]{7, 1000, 250, 300, 280, 0});
        List<String> lines = LightLevelDump.tableLines(32768, table);
        assertEquals("SNAPSHOT draws=32768 buckets=1", lines.get(0));
        assertEquals("prog=41 pass=3 level=5 draws=7 verts=1000 dark=250 darkPct=25.0"
                + " c0z=300 c1z=280 unreadable=0", lines.get(1));
    }

    @Test
    void tableLineReportsNoPercentageWithoutVertices() {
        long[] bucket = new long[]{1, 0, 0, 0, 0, 1};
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

    @Test
    void pairedScanSplitsShadowOnlyZerosFromGuestZeros() {
        // stride 12, light pair at offset 4: vertex 0 dark on both sides,
        // vertex 1 dark only in the shadow, vertex 2 healthy on both.
        java.nio.ByteBuffer shadow = java.nio.ByteBuffer.allocate(36);
        java.nio.ByteBuffer mirror = java.nio.ByteBuffer.allocate(36);
        shadow.put(17, (byte) 0); // vertex 1 shadow comp1 = 0 (dark with comp0)
        mirror.put(16, (byte) 34);
        mirror.put(17, (byte) 255); // vertex 1 mirror healthy
        shadow.put(28, (byte) 34);
        shadow.put(29, (byte) 255);
        mirror.put(28, (byte) 34);
        mirror.put(29, (byte) 255);
        long[] pair = LightLevelDump.scanLightPair(shadow, mirror, 4, 12, 3);
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                new long[]{3, 2, 2, 1, 1, 1, 1}, pair);
    }

    @Test
    void pairedScanRefusesASpanPastEitherBuffer() {
        java.nio.ByteBuffer shadow = java.nio.ByteBuffer.allocate(36);
        java.nio.ByteBuffer mirror = java.nio.ByteBuffer.allocate(24);
        assertEquals(null, LightLevelDump.scanLightPair(shadow, mirror, 4, 12, 3));
    }

    @Test
    void mirrorNoteAggregatesIntoItsOwnTable() {
        LightLevelDump.noteMirrorDraw(41, 0, 48, new long[]{100, 40, 48, 5, 9, 12, 3});
        LightLevelDump.noteMirrorDraw(41, 0, 96, null);
        long[] bucket = LightLevelDump.mirrorTableForTest().get(LightLevelDump.key(41, 0, -2));
        org.junit.jupiter.api.Assertions.assertArrayEquals(
                new long[]{2, 100, 40, 5, 48, 9, 12, 1, 1}, bucket);
        assertTrue(LightLevelDump.mirrorTableLine(41, 0, bucket).contains("noMirror=1"));
    }
}
