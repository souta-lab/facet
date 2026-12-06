package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the FACET_BAKE_CENSUS restoration after the lazy ForgeBlockFaceData change
 * (063d79167): the eager quad pool is gone, so {@code build()} used to print
 * {@code censusLine(0L, 0L, ...)} unconditionally and duplicateRate stayed a
 * structural 0.000 in every leg log (SHADOW-Q0041 verdict, section 3). The census
 * now accumulates the real totals in {@code populateStateRow} - the one place
 * {@code SpecialFaceCullRules.markDuplicateQuads} still runs, per state - and
 * {@code build()} passes the accumulated values to {@code censusLine}. A state
 * counts only on its first population: eviction clears {@code rowPopulated} and
 * a later re-population must not double-count the same state's quads, or the
 * census total would drift above the number of distinct quads that exist.
 */
class BakeCensusAccumulationContractTest {

    @Test
    void buildPassesAccumulatedTotalsNotZeroLiterals() throws Exception {
        String text = read(faceDataSource());

        assertFalse(text.contains("0L, 0L"),
                "ForgeBlockFaceData must not pass 0L, 0L to censusLine: that was the "
                        + "lazy-build regression that pinned duplicateRate at 0.000");

        int build = text.indexOf("public static ForgeBlockFaceData build(AtlasSpriteIndex sprites,");
        assertTrue(build >= 0, "the two-argument build overload is missing");
        int print = text.indexOf("System.out.println(data.bakeCensusLine());", build);
        assertTrue(print >= 0,
                "build() must print the census through data.bakeCensusLine(), which "
                        + "feeds the accumulated populateStateRow totals to ModelBakePolicy.censusLine");
    }

    @Test
    void populateStateRowAccumulatesMarkDuplicateQuadsResultOncePerState() throws Exception {
        String text = read(faceDataSource());

        assertTrue(text.contains("private long bakeCensusTotalQuads;"),
                "ForgeBlockFaceData must declare the cumulative bakeCensusTotalQuads counter");
        assertTrue(text.contains("private long bakeCensusDuplicateQuads;"),
                "ForgeBlockFaceData must declare the cumulative bakeCensusDuplicateQuads counter");
        assertTrue(text.contains("private final boolean[] bakeCensusCounted;"),
                "ForgeBlockFaceData must declare the per-state bakeCensusCounted guard "
                        + "that keeps an evicted-then-repopulated state from counting twice");

        int populate = text.indexOf("private synchronized void populateStateRow");
        assertTrue(populate >= 0, "populateStateRow is missing");
        int mark = text.indexOf("SpecialFaceCullRules.markDuplicateQuads", populate);
        int accumulate = text.indexOf("bakeCensusTotalQuads += quadCount;", populate);
        assertTrue(mark >= 0, "populateStateRow must still mark duplicates via markDuplicateQuads");
        assertTrue(accumulate > mark,
                "the quad total must be accumulated after markDuplicateQuads has run "
                        + "for the state, inside populateStateRow");
        int duplicates = text.indexOf("bakeCensusDuplicateQuads += duplicateCount;", populate);
        assertTrue(duplicates > mark,
                "the duplicate total must accumulate countMarked over the markDuplicateQuads "
                        + "result (duplicateCount) inside populateStateRow");

        int guard = text.indexOf("if (!bakeCensusCounted[id])", populate);
        assertTrue(guard >= 0 && guard < accumulate,
                "accumulation must be guarded by bakeCensusCounted[id] so only a state's "
                        + "first population counts toward the census");
        assertTrue(text.indexOf("bakeCensusCounted[id] = true;", populate) >= 0,
                "the guard must be set when the state is counted");
    }

    @Test
    void evictionDoesNotResetTheCensusCountedGuard() throws Exception {
        String text = read(faceDataSource());

        int evict = text.indexOf("private void evictColdQuadRowsLocked");
        assertTrue(evict >= 0, "evictColdQuadRowsLocked is missing");
        int end = text.indexOf("\n    }", evict);
        String evictBody = text.substring(evict, end);
        assertFalse(evictBody.contains("bakeCensus"),
                "eviction must not touch the census counters or the counted guard: "
                        + "a re-populated state would otherwise be counted a second time");
    }

    @Test
    void censusLineReprintsAsLazyPopulationGrows() throws Exception {
        String text = read(faceDataSource());

        assertTrue(text.contains("BAKE_CENSUS_REPRINT_ROWS"),
                "a reprint cadence constant must bound how often populateStateRow "
                        + "re-prints the census line as lazy population grows past build()");
        assertTrue(text.contains("System.out.println(bakeCensusLine());"),
                "populateStateRow must re-print the accumulated census line on the "
                        + "cadence, or a leg log would only ever carry the build-time "
                        + "probe states and never the real totals");
        assertTrue(text.contains("public long bakeCensusTotalQuads()"),
                "the accumulated total must be readable through bakeCensusTotalQuads()");
        assertTrue(text.contains("public long bakeCensusDuplicateQuads()"),
                "the accumulated duplicate count must be readable through bakeCensusDuplicateQuads()");
    }

    private static String read(Path source) throws Exception {
        return Files.readString(source).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path faceDataSource() {
        String relative = "org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java";
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relative),
                Paths.get("src/main/java").resolve(relative),
                Paths.get("../forge122/src/main/java").resolve(relative),
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
        }
        return candidates[0];
    }
}
