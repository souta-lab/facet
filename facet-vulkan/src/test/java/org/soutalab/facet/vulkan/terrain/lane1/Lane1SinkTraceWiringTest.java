package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the Lane 1 sink trace (GLPROBE-LANE1-LOSS-DIAG-2026-11-30):
 * every seat the diagnosis localised the loss to carries its note, the sink's
 * production issuances are untouched (one {@code vkCmdDrawIndirect} per staged
 * run, one {@code vkCmdDrawIndirectCount} per stream in {@code drawPass}), the
 * trace's notes all sit behind the disarmed return (the default-OFF identity),
 * and the test-only arming seam is never called from production code. The
 * counting behaviour itself is covered by {@link Lane1SinkTraceTest}.
 */
class Lane1SinkTraceWiringTest {

    private static final String TRACE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java";
    private static final String DRAW_STAGE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand back CRLF; the pins below are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    @Test
    void adapterEntryNotesEveryOutcomePerLayer() throws IOException {
        String adapter = read(ADAPTER);
        assertTrue(adapter.contains("Lane1SinkTrace.noteEntry("), "entry note missing");
        assertTrue(adapter.contains("Lane1SinkTrace.notePackSuppressed(layerOrdinal)"),
                "pack suppression note missing");
        assertTrue(adapter.contains("Lane1SinkTrace.noteCaptureHeld(layerOrdinal)"),
                "capture hold note missing");
        for (String guard : new String[]{"GUARD_CMD", "GUARD_STALL", "GUARD_TARGET",
                "GUARD_PASS", "GUARD_NOT_RECORDING", "GUARD_VIEWS"}) {
            assertTrue(adapter.contains("Lane1SinkTrace.noteGuard(layerOrdinal,\n"
                            + "                    org.soutalab.facet.vulkan.terrain.lane1.Lane1SinkTrace."
                            + guard + ")")
                            || adapter.contains("Lane1SinkTrace." + guard),
                    "guard note missing for " + guard);
        }
        assertTrue(adapter.contains("Lane1SinkTrace.noteRecord(layerOrdinal,"),
                "record seat note missing");
        assertTrue(adapter.contains("this.funnel.frameTarget.colorImage(), framebuffer"),
                "record note must pair the target image with the opened framebuffer");
        assertTrue(adapter.contains("Lane1SinkTrace.summary()"),
                "diagnostics summary must ride the trace summary");
    }

    @Test
    void drawStageNotesBothIssuancePaths() throws IOException {
        String stage = read(DRAW_STAGE);
        assertTrue(stage.contains("Lane1SinkTrace.noteCpuPass("), "CPU pass note missing");
        assertTrue(stage.contains("Lane1SinkTrace.noteIndirectPass("),
                "indirect pass note missing");
    }

    @Test
    void sinkNotesStagingAndCountDrawsWithoutTouchingTheIssuances() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains("Lane1SinkTrace.noteSink(this.frameId"),
                "sink note missing");
        assertTrue(frontend.contains("Lane1SinkTrace.noteCountDraw(this.frameId, layer)"),
                "count-draw note missing");
        assertTrue(frontend.contains("boolean sinkTrace = Lane1SinkTrace.armed();"),
                "sink locals must be gated on the armed flag");
        assertEquals(1, occurrences(frontend,
                "VK10.vkCmdDrawIndirect(cmd, indirectBuffers[slot].buffer()"),
                "the staged-run issuance must stay exactly one call site");
        assertEquals(1, occurrences(frontend, "VK12.vkCmdDrawIndirectCount(cmd, cmds.buffer()"),
                "the count-draw issuance must stay exactly one call site (main + shadow dual-cull)");
    }

    @Test
    void everyNoteSitsBehindTheDisarmedReturn() throws IOException {
        String trace = read(TRACE);
        assertTrue(trace.contains("public static final String PROPERTY = \"facet.debug.lane1SinkTrace\";"),
                "arming property drifted");
        // Nine public notes (entry, pack, hold, guard, record, cpu, indirect, sink,
        // countDraw) each open with the disarmed return; the guard note's condition
        // additionally range-checks the guard index.
        assertEquals(8, occurrences(trace, "if (!armed || !validLayer(layer))"),
                "a note lost its disarmed return");
        assertTrue(trace.contains("if (!armed || !validLayer(layer) || guard < 0 || guard >= GUARDS)"),
                "the guard note lost its disarmed return");
        assertTrue(trace.contains("if (!armed) {\n            return \"\";"),
                "summary must be empty while disarmed");
    }

    @Test
    void testSeamIsNeverCalledFromProductionCode() throws IOException {
        for (String main : new String[]{TRACE, DRAW_STAGE, FRONTEND, ADAPTER}) {
            String source = read(main);
            if (!main.equals(TRACE)) {
                assertEquals(0, occurrences(source, "setArmedForTest"),
                        main + " must not touch the test seam");
                assertEquals(0, occurrences(source, "resetForTest"),
                        main + " must not touch the test seam");
            }
        }
        String trace = read(TRACE);
        assertEquals(1, occurrences(trace, "static void setArmedForTest"),
                "the seam itself lives only in the trace class");
    }
}
