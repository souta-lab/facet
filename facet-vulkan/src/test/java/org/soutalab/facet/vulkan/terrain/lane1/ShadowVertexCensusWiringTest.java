package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the S-2 per-pass vertex census: every seat carries its
 * note (the frontend sink for submitted vertex invocations, the draw stage
 * for the quad denominator, the GPU-cull {@code drawPass} for issuance
 * coverage), the adapter's frame boundary carries the periodic report next to
 * {@code FACET_DRAWS}', and the test-only reset seam is never called from
 * production code. The counting behaviour itself is covered by
 * {@link ShadowVertexCensusTest}.
 * <p>
 * Execution half: the census seats and report cadence are driven directly
 * below (sink/stage/GPU-cull notes split shadow from main, the permanent
 * line formats its counters, reporting fires only on cadence and once per
 * frame, reset returns every counter to zero). The source pins are the
 * structural remainder per AGENTS.md: the call seats themselves live inside
 * device-bound draw recording.
 */
class ShadowVertexCensusWiringTest {

    private static final String CENSUS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java";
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
    void sinkSeatNotesEverySinkDraw() throws IOException {
        String frontend = read(FRONTEND);
        assertEquals(1, occurrences(frontend,
                "ShadowVertexCensus.noteSinkDraw(kind.isShadow(), commandCount, vertexSum)"));
    }

    @Test
    void stageSeatNotesTheQuadDenominator() throws IOException {
        String stage = read(DRAW_STAGE);
        assertEquals(1, occurrences(stage,
                "ShadowVertexCensus.noteStagePass(kind.isShadow(), count, quads)"));
    }

    @Test
    void gpuCullSeatNotesIssuancesOnly() throws IOException {
        String frontend = read(FRONTEND);
        assertEquals(1, occurrences(frontend,
                "ShadowVertexCensus.noteGpuCullDraw(kind.isShadow())"));
    }

    @Test
    void adapterReportsNextToFacetDraws() throws IOException {
        String adapter = read(ADAPTER);
        assertEquals(1, occurrences(adapter,
                "ShadowVertexCensus.reportIfDue(this.frameCoordinator.frameId)"));
    }

    @Test
    void reportMarkerIsThePermanentLine() throws IOException {
        String census = read(CENSUS);
        assertTrue(census.contains("\"[Facet] FACET_PASS_VERTICES frame=\""), census);
    }

    @Test
    void censusSeatsSplitShadowFromMain() {
        ShadowVertexCensus.resetForTest();
        try {
            ShadowVertexCensus.noteSinkDraw(true, 3, 240L);
            ShadowVertexCensus.noteSinkDraw(false, 5, 600L);
            ShadowVertexCensus.noteStagePass(true, 3, 60L);
            ShadowVertexCensus.noteStagePass(false, 5, 150L);
            ShadowVertexCensus.noteGpuCullDraw(true);
            ShadowVertexCensus.noteGpuCullDraw(true);
            ShadowVertexCensus.noteGpuCullDraw(false);
            assertEquals(240L, ShadowVertexCensus.shadowVertices());
            assertEquals(3L, ShadowVertexCensus.shadowCommands());
            assertEquals(60L, ShadowVertexCensus.shadowQuads());
            assertEquals(600L, ShadowVertexCensus.mainVertices());
            assertEquals(150L, ShadowVertexCensus.mainQuads());
            assertEquals(2L, ShadowVertexCensus.gpuCullShadowDraws());
            assertEquals(4L, ShadowVertexCensus.shadowVertices() / ShadowVertexCensus.shadowQuads(),
                    "the S-2 verdict ratio: indexed drawing submits 4 vertices per quad");
        } finally {
            ShadowVertexCensus.resetForTest();
        }
    }

    @Test
    void permanentLineFormatsTheCountersItCarries() {
        ShadowVertexCensus.resetForTest();
        try {
            ShadowVertexCensus.noteSinkDraw(true, 2, 96L);
            ShadowVertexCensus.noteStagePass(true, 2, 24L);
            ShadowVertexCensus.noteSinkDraw(false, 1, 48L);
            ShadowVertexCensus.noteStagePass(false, 1, 12L);
            ShadowVertexCensus.noteGpuCullDraw(true);
            String line = ShadowVertexCensus.formatLine(200L, 200L, 96L);
            assertTrue(line.startsWith("[Facet] FACET_PASS_VERTICES frame=200"), line);
            assertTrue(line.contains("shadowVertices=96"), line);
            assertTrue(line.contains("shadowCommands=2"), line);
            assertTrue(line.contains("shadowQuads=24"), line);
            assertTrue(line.contains("mainVertices=48"), line);
            assertTrue(line.contains("mainQuads=12"), line);
            assertTrue(line.contains("gpuCullShadowDraws=1"), line);
            assertTrue(line.contains("gpuCullMainDraws=0"), line);
        } finally {
            ShadowVertexCensus.resetForTest();
        }
    }

    @Test
    void reportingFiresOnlyOnCadenceAndOncePerFrame() {
        ShadowVertexCensus.resetForTest();
        try {
            assertFalse(ShadowVertexCensus.reportPassVerticesIfDue(0L),
                    "frame zero never reports");
            assertFalse(ShadowVertexCensus.reportPassVerticesIfDue(199L),
                    "off-cadence frames stay silent");
            assertTrue(ShadowVertexCensus.reportPassVerticesIfDue(200L),
                    "the cadence frame reports");
            assertFalse(ShadowVertexCensus.reportPassVerticesIfDue(200L),
                    "the same frame never reports twice");
            assertTrue(ShadowVertexCensus.reportPassVerticesIfDue(400L));
            assertFalse(ShadowVertexCensus.reportShadowPassIfDue(400L),
                    "no completed GPU shadow sample, no shadow-pass line");
        } finally {
            ShadowVertexCensus.resetForTest();
        }
        assertEquals(0L, ShadowVertexCensus.shadowVertices(),
                "reset returns the census to its zero state");
        assertEquals(0L, ShadowVertexCensus.mainQuads());
        assertEquals(0L, ShadowVertexCensus.gpuCullShadowDraws());
    }

    @Test
    void resetSeamIsTestOnly() throws IOException {
        for (String main : new String[]{CENSUS, DRAW_STAGE, FRONTEND, ADAPTER}) {
            assertEquals(0, occurrences(read(main), "ShadowVertexCensus.resetForTest"),
                    main + " must not call the test seam");
        }
    }
}
