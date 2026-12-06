package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the S-2 per-pass vertex census: every seat carries its
 * note (the frontend sink for submitted vertex invocations, the draw stage
 * for the quad denominator, the GPU-cull {@code drawPass} for issuance
 * coverage), the adapter's frame boundary carries the periodic report next to
 * {@code FACET_DRAWS}', and the test-only reset seam is never called from
 * production code. The counting behaviour itself is covered by
 * {@link ShadowVertexCensusTest}.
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
    void resetSeamIsTestOnly() throws IOException {
        for (String main : new String[]{CENSUS, DRAW_STAGE, FRONTEND, ADAPTER}) {
            assertEquals(0, occurrences(read(main), "ShadowVertexCensus.resetForTest"),
                    main + " must not call the test seam");
        }
    }
}
