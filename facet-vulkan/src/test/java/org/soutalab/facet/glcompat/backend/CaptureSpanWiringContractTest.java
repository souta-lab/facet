package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * The capture-span census's wiring pins (DIAG-R287-B-LEG section 6): the
 * call-time copy is taken at the capture entry's three funnels - the
 * {@code glBufferData} dispatch, the transformer {@code glBufferData}
 * route, and {@code bufferSubDataFor}, the one funnel every sub-data door
 * passes - ahead of the mirror and executor reads of the same payload; the
 * comparison runs at the LightLevelDump seat in the assembler on the same
 * span; and the arming follows the R-352 probes-switch form rather than
 * adding a direct {@code -Dfacet.*} property.
 *
 * <p>Execution half: the census's bucket-key packing and line formatting are driven
 * directly below. The source pins are the structural remainder per AGENTS.md: hook
 * placement at the capture funnels is code shape a headless test cannot observe.
 */
final class CaptureSpanWiringContractTest {

    private static final String CAPTURE_ENTRY =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java";
    private static final String ASSEMBLER =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java";
    private static final String DUMP =
            "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java";

    @Test
    void theSnapshotHooksSitAtTheThreeCaptureFunnels() throws IOException {
        String source = Files.readString(findRepoFile(CAPTURE_ENTRY)).replace("\r\n", "\n");
        assertTrue(source.contains("CaptureSpanDump.noteBufferData(bufferFor(fn, c), c[1], c[2])"),
                "the glBufferData dispatch snapshots the payload at call time");
        assertTrue(source.contains("CaptureSpanDump.noteBufferData(entry.boundBuffer(target), size, data)"),
                "the transformer glBufferData route snapshots the payload at call time");
        assertTrue(source.contains("CaptureSpanDump.noteBufferSubData(name, offset, size, data)"),
                "the sub-data funnel snapshots the payload at call time");
    }

    @Test
    void theSubDataSnapshotPrecedesTheMirrorWrite() throws IOException {
        String source = Files.readString(findRepoFile(CAPTURE_ENTRY)).replace("\r\n", "\n");
        int funnel = source.indexOf("private void bufferSubDataFor(int name, long offset, long size, long data)");
        assertTrue(funnel >= 0, "the sub-data funnel exists");
        String body = source.substring(funnel, source.indexOf("private long mapBuffer", funnel));
        int hook = body.indexOf("CaptureSpanDump.noteBufferSubData(name, offset, size, data)");
        int mirrorWrite = body.indexOf("storage.put(source)");
        assertTrue(hook >= 0 && mirrorWrite > hook,
                "the call-time copy is taken before the mirror reads the same guest memory");
    }

    @Test
    void theComparisonRunsAtTheLightLevelSeat() throws IOException {
        String source = Files.readString(findRepoFile(ASSEMBLER)).replace("\r\n", "\n");
        assertTrue(source.contains("LightLevelDump.enabled() || CaptureSpanDump.enabled()"),
                "the seat runs when either census is armed");
        assertTrue(source.contains("CaptureSpanDump.scanCompare(light.buffer(), shadow, base"),
                "the same span the light census scanned is read against the call-time image");
        assertTrue(source.contains("CaptureSpanDump.noteUnreadable(prog, pass)"),
                "unreadable spans are counted by the capture-span census too");
    }

    @Test
    void armingUsesTheProbesSwitchNotADirectProperty() throws IOException {
        String source = Files.readString(findRepoFile(DUMP)).replace("\r\n", "\n");
        assertTrue(source.contains("FacetDebugFlags.probeBool(\"facet.debug.captureSpanDump\")"),
                "the census arms through the consolidated probes switch (R-352)");
        assertFalse(source.contains("DebugProps.bool(\"facet.debug.captureSpanDump\")"),
                "no new direct -Dfacet.* property for the arming switch");
        assertFalse(source.contains("System.getProperty(\"facet.debug.captureSpanDump\")"),
                "no new direct -Dfacet.* property for the arming switch");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    @Test
    void bucketKeyRoundTripsThroughTheTableLines() {
        java.util.Map<Long, long[]> table = new java.util.HashMap<>();
        table.put(CaptureSpanDump.key(7, -1), new long[11]);
        table.put(CaptureSpanDump.key(7, 3), new long[11]);
        table.put(CaptureSpanDump.key(9, 0), new long[11]);
        java.util.List<String> lines = CaptureSpanDump.tableLines(42L, table, 2, 1024L, 1L);
        assertEquals(4, lines.size());
        assertEquals("CSNAPSHOT draws=42 buckets=3 snapBuffers=2 snapBytes=1024 snapSkipped=1",
                lines.get(0));
        assertTrue(lines.get(1).startsWith("prog=7 pass=-1 "), lines.get(1));
        assertTrue(lines.get(2).startsWith("prog=7 pass=3 "), lines.get(2));
        assertTrue(lines.get(3).startsWith("prog=9 pass=0 "), lines.get(3));
        assertTrue(CaptureSpanDump.key(7, -1) != CaptureSpanDump.key(7, 3));
        assertTrue(CaptureSpanDump.key(7, 3) != CaptureSpanDump.key(8, 3));
    }

    @Test
    void detailAndTableLinesCarryEveryReading() {
        long[] cmp = new long[9];
        cmp[CaptureSpanDump.S_SCANNED] = 100;
        cmp[CaptureSpanDump.S_LATEDARK] = 5;
        cmp[CaptureSpanDump.S_DIFF] = 3;
        cmp[CaptureSpanDump.S_NOSNAP] = 2;
        assertEquals("prog=7 pass=3 buffer=11 spanOff=256 lastSeq=9 verts=100 lateDark=5"
                + " diffVerts=3 noSnap=2", CaptureSpanDump.detailLine(7, 3, 11, 256L, 9L, cmp));
        long[] bucket = new long[11];
        bucket[0] = 4;    // draws
        bucket[1] = 200;  // verts
        bucket[2] = 50;   // snapDark
        bucket[3] = 25;   // shadDark
        String line = CaptureSpanDump.tableLine(7, 3, bucket);
        assertTrue(line.contains("draws=4 verts=200 snapDark=50 snapDarkPct=25.0"), line);
        assertTrue(line.contains("shadDark=25 shadDarkPct=12.5"), line);
        String empty = CaptureSpanDump.tableLine(7, 3, new long[11]);
        assertTrue(empty.contains("snapDarkPct=n/a"), empty);
        assertTrue(empty.contains("shadDarkPct=n/a"), empty);
    }
}
