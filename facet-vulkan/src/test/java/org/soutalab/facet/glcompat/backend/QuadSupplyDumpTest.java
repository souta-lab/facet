package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockBufferDesc;
import org.soutalab.facet.glcompat.backend.QuadSupplyDump.AttribView;

/**
 * The QUAD supply readout's contract (R-287 C6 discrimination instrument,
 * DIAG-R287-PRESENTATION section 4 row 4): the per-location decodes read the
 * first vertex's bytes in the shadow's own (native) order; the span and
 * block difference scans name the first disagreeing offset and report
 * agreement as {@code -1}; the block seat is change-only per (program,
 * block), so the family's thousands of draws print one line per distinct
 * supply state, and the byte-less forms (the sink's zero stand-in, a
 * materialised buffer with no CPU shadow) print as themselves; the
 * attribute seat prints its early detail window, spends its anomaly budget
 * on all-zero-colour draws past that window, and censuses on its period.
 */
final class QuadSupplyDumpTest {

    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_UNSIGNED_INT = 0x1405;

    @AfterEach
    void disarm() {
        QuadSupplyDump.setEnabledForTest(false);
        QuadSupplyDump.resetForTest();
    }

    private static String capture(Runnable body) {
        PrintStream original = System.out;
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        System.setOut(new PrintStream(sink, true, StandardCharsets.UTF_8));
        try {
            body.run();
        } finally {
            System.setOut(original);
        }
        return sink.toString(StandardCharsets.UTF_8);
    }

    private static AttribView attrib(int index, byte[] firstVertex) {
        return new AttribView(index, 7, 4, GL_UNSIGNED_BYTE, true, false, 4, 0L, 0, false,
                1024, 4096L, 3, 2048, 3, 1024, firstVertex, -1L);
    }

    // -- the decodes -----------------------------------------------------------

    @Test
    void decodesTheFamilyLocationsInNativeOrder() {
        ByteBuffer tile = ByteBuffer.allocate(12).order(ByteOrder.nativeOrder());
        tile.putInt(0, -3).putInt(4, 41).putInt(8, 2);
        assertEquals("tile=(-3,41,2)", QuadSupplyDump.decodeFirstVertex(attrib(0, tile.array())));

        ByteBuffer state = ByteBuffer.allocate(4).order(ByteOrder.nativeOrder());
        state.putInt(0, -1);
        assertEquals("state=4294967295", QuadSupplyDump.decodeFirstVertex(attrib(1, state.array())));

        assertEquals("light=(255,17)",
                QuadSupplyDump.decodeFirstVertex(attrib(2, new byte[] {(byte) 0xFF, 17})));
        assertEquals("color=(0,0,0,255)",
                QuadSupplyDump.decodeFirstVertex(attrib(3, new byte[] {0, 0, 0, (byte) 0xFF})));
        assertEquals("heightFrac=200",
                QuadSupplyDump.decodeFirstVertex(attrib(6, new byte[] {(byte) 200})));
        assertEquals("", QuadSupplyDump.decodeFirstVertex(attrib(9, new byte[] {1, 2, 3, 4})));
    }

    @Test
    void colorAllZeroReadsTheColourSignatureOnly() {
        assertTrue(attrib(3, new byte[] {0, 0, 0, (byte) 0xFF}).colorAllZero());
        // A zero light pair is not the colour signature, and a generic colour
        // column is the pipeline's own constant, not guest data gone missing.
        org.junit.jupiter.api.Assertions.assertFalse(
                attrib(2, new byte[] {0, 0}).colorAllZero());
        org.junit.jupiter.api.Assertions.assertFalse(
                new AttribView(3, 0, 4, GL_UNSIGNED_BYTE, true, false, 16, 0L, 0, true,
                        -1, -1L, -2, -1, -1, -1, new byte[] {0, 0, 0, 0}, -2L).colorAllZero());
    }

    // -- the difference scans ----------------------------------------------------

    @Test
    void firstDiffRangeNamesTheAbsoluteOffset() {
        ByteBuffer a = ByteBuffer.wrap(new byte[] {1, 2, 3, 4, 5, 6});
        ByteBuffer b = ByteBuffer.wrap(new byte[] {1, 2, 3, 9, 5, 6});
        assertEquals(3L, QuadSupplyDump.firstDiffRange(a, b, 0L, 6));
        assertEquals(3L, QuadSupplyDump.firstDiffRange(a, b, 2L, 4));
        assertEquals(-1L, QuadSupplyDump.firstDiffRange(a, b, 4L, 2));
        assertEquals(-1L, QuadSupplyDump.firstDiffRange(a, a, 0L, 6));
        assertEquals(-1L, QuadSupplyDump.firstDiffRange(a, b, 6L, 4));
        assertEquals(-1L, QuadSupplyDump.firstDiffRange(a, b, 0L, 0));
    }

    @Test
    void firstDiffComparesOnlyTheBoundedExtent() {
        ByteBuffer a = ByteBuffer.allocateDirect(64);
        ByteBuffer b = ByteBuffer.allocateDirect(64);
        b.put(40, (byte) 7);
        assertEquals(-1L, QuadSupplyDump.firstDiff(a, b, 32));
        assertEquals(40L, QuadSupplyDump.firstDiff(a, b, 64));
    }

    // -- the block seat ------------------------------------------------------------

    private static ByteBuffer filled(int capacity, int seed) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(capacity).order(ByteOrder.nativeOrder());
        for (int i = 0; i < capacity; i++) {
            buffer.put(i, (byte) (seed + i));
        }
        return buffer;
    }

    @Test
    void blockSeatIsChangeOnlyAndNamesTheFreshnessState() {
        QuadSupplyDump.setEnabledForTest(true);
        ByteBuffer shadow = filled(256, 3);
        ByteBuffer mirror = filled(256, 3);
        BlockBufferDesc desc = new BlockBufferDesc(0, 99L, 0L, -1L);
        String out = capture(() -> {
            QuadSupplyDump.noteBlockState(5, 1, "QUAD_DATA", 1, 7, desc, shadow, 4096L, 4, 2,
                    mirror, 256, 4, 2);
            // The identical state again: the family's next ten thousand draws
            // must not print it again.
            QuadSupplyDump.noteBlockState(5, 1, "QUAD_DATA", 1, 7, desc, shadow, 4096L, 4, 2,
                    mirror, 256, 4, 2);
        });
        assertEquals(1, QuadSupplyDump.linesForTest());
        assertTrue(out.contains("name=QUAD_DATA"), out);
        assertTrue(out.contains("gen=4/4"), out);
        assertTrue(out.contains("rgen=2/2"), out);
        assertTrue(out.contains("firstDiff=-1"), out);

        // The mirror advances (a guest rewrite the adoption has not picked
        // up): the generation pair and the first differing offset both move,
        // and the new state prints.
        mirror.put(100, (byte) 0x7E);
        String stale = capture(() -> QuadSupplyDump.noteBlockState(5, 1, "QUAD_DATA", 1, 7, desc,
                shadow, 4096L, 4, 2, mirror, 256, 5, 2));
        assertEquals(2, QuadSupplyDump.linesForTest());
        assertTrue(stale.contains("gen=4/5"), stale);
        assertTrue(stale.contains("firstDiff=100"), stale);
    }

    @Test
    void blockSeatPrintsTheBytelessFormsAsThemselves() {
        QuadSupplyDump.setEnabledForTest(true);
        String standin = capture(() -> QuadSupplyDump.noteBlockState(5, 0, "QUAD_LISTS", 0, 0,
                new BlockBufferDesc(0, 0L, 0L, -1L), null, -1L, -2, -2, null, -1, -1, -1));
        assertTrue(standin.contains("form=standin-zero"), standin);

        String noShadow = capture(() -> QuadSupplyDump.noteBlockState(5, 1, "QUAD_DATA", 1, 7,
                new BlockBufferDesc(1, 99L, 0L, -1L), null, -1L, -1, -2, null, -1, -1, -1));
        assertTrue(noShadow.contains("form=no-shadow"), noShadow);
    }

    // -- the attribute seat ---------------------------------------------------------

    @Test
    void drawSeatPrintsDetailThenCensusOnItsPeriod() {
        QuadSupplyDump.setEnabledForTest(true);
        List<AttribView> attribs = List.of(attrib(3, new byte[] {10, 20, 30, (byte) 0xFF}));
        capture(() -> {
            for (int i = 0; i < QuadSupplyDump.CENSUS_EVERY; i++) {
                QuadSupplyDump.noteDraw(5, attribs, 0, 36, 0, 1);
            }
        });
        // The detail window's lines plus exactly one census line at the period.
        assertEquals(QuadSupplyDump.DETAIL_DRAWS + 1, QuadSupplyDump.linesForTest());
    }

    @Test
    void drawSeatSpendsItsAnomalyBudgetOnZeroColourPastTheDetailWindow() {
        QuadSupplyDump.setEnabledForTest(true);
        List<AttribView> healthy = List.of(attrib(3, new byte[] {10, 20, 30, (byte) 0xFF}));
        List<AttribView> black = List.of(attrib(3, new byte[] {0, 0, 0, (byte) 0xFF}));
        String out = capture(() -> {
            for (int i = 0; i < QuadSupplyDump.DETAIL_DRAWS + 10; i++) {
                QuadSupplyDump.noteDraw(5, healthy, 0, 36, 0, 1);
            }
            QuadSupplyDump.noteDraw(5, black, 0, 36, 0, 1);
        });
        // Past the detail window a healthy draw prints nothing, but the
        // all-zero colour - the defect's own signature - still earns a line.
        assertEquals(QuadSupplyDump.DETAIL_DRAWS + 1, QuadSupplyDump.linesForTest());
        assertTrue(out.contains("color=(0,0,0,255)"), out);
    }

    @Test
    void censusCountsZeroColourAndMirrorDivergence() {
        QuadSupplyDump.setEnabledForTest(true);
        AttribView diverged = new AttribView(3, 7, 4, GL_UNSIGNED_BYTE, true, false, 4, 0L, 0,
                false, 1024, 4096L, 3, 2048, 4, 1024, new byte[] {0, 0, 0, 0}, 128L);
        String out = capture(() -> {
            for (int i = 0; i < QuadSupplyDump.CENSUS_EVERY; i++) {
                QuadSupplyDump.noteDraw(9, List.of(diverged), 0, 36, 0, 1);
            }
        });
        assertTrue(out.contains("FACET_QUAD_SUPPLY_CENSUS prog=9 draws=" + QuadSupplyDump.CENSUS_EVERY
                + " colorZero=" + QuadSupplyDump.CENSUS_EVERY
                + " diffDraws=" + QuadSupplyDump.CENSUS_EVERY), out);
    }

    @Test
    void lineBoundSuppressesAndMarksTheCapOnce() {
        QuadSupplyDump.setEnabledForTest(true);
        ByteBuffer shadow = filled(64, 1);
        ByteBuffer mirror = filled(64, 1);
        BlockBufferDesc desc = new BlockBufferDesc(0, 99L, 0L, -1L);
        capture(() -> {
            // Distinct programs sidestep the change-only rule; the shared
            // bound is what is under test.
            for (int program = 0; program < QuadSupplyDump.MAX_LINES + 8; program++) {
                QuadSupplyDump.noteBlockState(program, 1, "QUAD_DATA", 1, 7, desc, shadow, 4096L,
                        4, 2, mirror, 64, 4, 2);
            }
        });
        assertEquals(QuadSupplyDump.MAX_LINES, QuadSupplyDump.linesForTest());
        assertEquals(8, QuadSupplyDump.suppressedForTest());
        assertTrue(QuadSupplyDump.capMarkedForTest());
    }
}
