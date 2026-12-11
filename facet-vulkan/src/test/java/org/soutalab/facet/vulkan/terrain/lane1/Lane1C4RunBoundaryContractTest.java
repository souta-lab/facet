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
 * C4 run-boundary reuse (q-facet-v040-1243): sinkDraw's MAIN_CUTOUT partition
 * already classified every command into (axis-near, axis-distant,
 * general-near, general-distant) buckets, but the run scan then re-derived
 * the distant verdict per command (descriptor lookup + distance math). The
 * partition boundaries are the run boundaries, so the scan now reads them
 * directly. The boundary arithmetic is a pure function and is exercised
 * directly; the sink seat is device-bound, so its wiring is pinned by source
 * contracts. The remaining source pin is a shape contract: which scan the
 * device-bound sink seat selects cannot be observed without a live device,
 * so the seat's shape itself is the contract (AGENTS.md).
 */
class Lane1C4RunBoundaryContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        throw new IllegalStateException("cannot locate " + repoRelative);
    }

    @Test
    void runEndsAreBucketBoundaries() {
        // Buckets [0,3) [3,5) [5,9) [9,10).
        assertEquals(3, Lane1TerrainFrontend.c4RunEnd(0, 3, 5, 9, 10));
        assertEquals(3, Lane1TerrainFrontend.c4RunEnd(2, 3, 5, 9, 10));
        assertEquals(5, Lane1TerrainFrontend.c4RunEnd(3, 3, 5, 9, 10));
        assertEquals(9, Lane1TerrainFrontend.c4RunEnd(8, 3, 5, 9, 10));
        assertEquals(10, Lane1TerrainFrontend.c4RunEnd(9, 3, 5, 9, 10));
    }

    @Test
    void emptyBucketsCollapse() {
        // Only axis-near [0,4) and general-distant [4,7): boundaries 4,4,4.
        assertEquals(4, Lane1TerrainFrontend.c4RunEnd(0, 4, 4, 4, 7));
        assertEquals(7, Lane1TerrainFrontend.c4RunEnd(4, 4, 4, 4, 7));
        // Only general-near: boundaries 0,0,6 with limit 6.
        assertEquals(6, Lane1TerrainFrontend.c4RunEnd(0, 0, 0, 6, 6));
        // Only axis-distant: boundaries 0,5,5.
        assertEquals(5, Lane1TerrainFrontend.c4RunEnd(0, 0, 5, 5, 5));
    }

    @Test
    void distantVerdictFollowsBucket() {
        assertFalse(Lane1TerrainFrontend.c4RunDistant(2, 3, 5, 9));
        assertTrue(Lane1TerrainFrontend.c4RunDistant(3, 3, 5, 9));
        assertTrue(Lane1TerrainFrontend.c4RunDistant(4, 3, 5, 9));
        assertFalse(Lane1TerrainFrontend.c4RunDistant(5, 3, 5, 9));
        assertTrue(Lane1TerrainFrontend.c4RunDistant(9, 3, 5, 9));
        // Empty distant buckets: nothing is distant.
        assertFalse(Lane1TerrainFrontend.c4RunDistant(0, 4, 4, 7));
        assertFalse(Lane1TerrainFrontend.c4RunDistant(6, 4, 4, 7));
    }

    @Test
    void everyIndexLandsInExactlyOneBucketRun() {
        // Exhaustive over small partitions: runs tile [0, limit) with no gaps,
        // each run end is a bucket boundary (or the limit), and the distant
        // verdict is constant across a run.
        for (int limit = 0; limit <= 8; limit++) {
            for (int b1 = 0; b1 <= limit; b1++) {
                for (int b2 = b1; b2 <= limit; b2++) {
                    for (int b3 = b2; b3 <= limit; b3++) {
                        int index = 0;
                        while (index < limit) {
                            int end = Lane1TerrainFrontend.c4RunEnd(index, b1, b2, b3, limit);
                            assertTrue(end > index && end <= limit,
                                    "run must advance within the limit");
                            assertTrue(end == b1 || end == b2 || end == b3 || end == limit,
                                    "run end is a bucket boundary");
                            boolean distant = Lane1TerrainFrontend.c4RunDistant(index, b1, b2, b3);
                            for (int i = index; i < end; i++) {
                                assertEquals(distant,
                                        Lane1TerrainFrontend.c4RunDistant(i, b1, b2, b3),
                                        "distant verdict is constant across a run");
                            }
                            index = end;
                        }
                    }
                }
            }
        }
    }

    @Test
    void partitionedScanSkipsPerCommandDistanceRecompute() throws IOException {
        String src = read(FRONTEND);
        assertTrue(src.contains("c4Boundary1 = p1;"), "partition must publish its boundaries");
        assertTrue(src.contains("end = c4RunEnd(index, c4Boundary1, c4Boundary2, c4Boundary3, limit);"));
        assertTrue(src.contains(
                "distantCutout = c4RunDistant(index, c4Boundary1, c4Boundary2, c4Boundary3);"));
        assertTrue(src.contains("while (c4Boundary1 < 0 && end < limit)"),
                "the per-command run scan must not run on the partitioned shape");
    }
}
