package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Counting behaviour of the S-2 per-pass vertex census: the sink seat splits
 * shadow from main, the stage seat carries the quad denominator of the
 * x4 / x6 ratio, and the GPU-cull seat counts issuances only (its vertex
 * volume is GPU-generated and must never be estimated into the totals).
 */
class ShadowVertexCensusTest {

    @BeforeEach
    void reset() {
        ShadowVertexCensus.resetForTest();
    }

    @Test
    void sinkNotesSplitShadowFromMain() {
        ShadowVertexCensus.noteSinkDraw(true, 3, 720L);
        ShadowVertexCensus.noteSinkDraw(true, 1, 24L);
        ShadowVertexCensus.noteSinkDraw(false, 5, 900L);

        assertEquals(744L, ShadowVertexCensus.shadowVertices());
        assertEquals(4L, ShadowVertexCensus.shadowCommands());
        assertEquals(900L, ShadowVertexCensus.mainVertices());
    }

    @Test
    void stageQuadsGiveTheVerticesPerQuadRatio() {
        // index4 form: 100 quads submit 400 vertex invocations.
        ShadowVertexCensus.noteStagePass(true, 2, 100L);
        ShadowVertexCensus.noteSinkDraw(true, 2, 400L);

        assertEquals(100L, ShadowVertexCensus.shadowQuads());
        assertEquals(4L, ShadowVertexCensus.shadowVertices() / ShadowVertexCensus.shadowQuads());
    }

    @Test
    void gpuCullNotesCountIssuancesWithoutInventingVertices() {
        ShadowVertexCensus.noteGpuCullDraw(true);
        ShadowVertexCensus.noteGpuCullDraw(true);
        ShadowVertexCensus.noteGpuCullDraw(false);

        assertEquals(2L, ShadowVertexCensus.gpuCullShadowDraws());
        assertEquals(0L, ShadowVertexCensus.shadowVertices());
    }

    @Test
    void reportLineCarriesTheVerdictKeys() {
        ShadowVertexCensus.noteSinkDraw(true, 2, 400L);
        ShadowVertexCensus.noteStagePass(true, 2, 100L);
        ShadowVertexCensus.noteGpuCullDraw(true);

        String line = ShadowVertexCensus.formatLine(200L, 200L, 400L);

        assertTrue(line.startsWith("[Facet] FACET_PASS_VERTICES frame=200"), line);
        assertTrue(line.contains("shadowVertices=400"), line);
        assertTrue(line.contains("shadowQuads=100"), line);
        assertTrue(line.contains("gpuCullShadowDraws=1"), line);
        assertTrue(line.contains("shadowPerFrame=2"), line);
    }
}
