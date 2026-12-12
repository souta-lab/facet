package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for the D8-b instrument wiring (G2-30's added instruments and the G2-09 /
 * G2-31 readouts): the st* brackets sit on the terrain driver's real boundaries, the
 * setup-statistics line exists (with the D11-a slab segment), every recorded pipeline
 * barrier is counted, and the K3 spans are registered as two non-overlapping single
 * spans since D11-a - S1_cull_lightgrid at the cull seat, S3_hiz at the HiZ seat, the
 * outer lane1_barriers nest gone from both. The seats live inside device-bound
 * recording methods, so the wiring is pinned by source contracts in the shape
 * {@code DrawpathTerrainHealthContractTest} established.
 * <p>
 * Issue #451 conversion: bracket registration and the barrier counter seat
 * are executed below; the remaining pins are structural - the bracket seats
 * sit inside device-bound recording, so their placement shape is the
 * contract, per AGENTS.md.
 */
class Lane1SetupInstrumentsContractTest {

    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";
    private static final String SCANNER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeSectionScanner.java";
    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String MAIN_TREE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan";
    private static final String TIMINGS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java";
    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainSectionStore.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }

    @Test
    void stBracketsAreWiredOntoTheDriverBoundaries() throws IOException {
        String driver = read(DRIVER);
        // The five dead pass-split slots each gained exactly one begin seat in the driver:
        // stEvents/stUpdate inside the tick gate, stUpload around the drain, stPrepare
        // around the dirty copy and sort, stAsync around the scanner fill.
        for (String name : new String[]{"stEvents", "stUpdate", "stUpload", "stPrepare", "stAsync"}) {
            assertEquals(1, count(driver, "FramePassTimings.begin(\"" + name + "\")"),
                    name + " must open exactly once in the driver");
            assertEquals(1, count(driver, "FramePassTimings.end(\"" + name + "\")"),
                    name + " must close exactly once in the driver");
        }
    }

    @Test
    void earlyS7SecondLevelBracketsAreRegisteredAndWired() throws IOException {
        // earlyS7 slice 0: the second-level split of setupTerrain. The six names are
        // registered in the timings table; the driver's three sit on scheduleBuilds'
        // previously unbracketed spans (the fingerprint recording, the scheduler
        // hand-off) and on the drain's carrier conversion; the store's three split
        // stUpload's interior (allocation, the two write spans, the sorted insert).
        String timings = read(TIMINGS);
        for (String name : new String[]{"stLightFingerprint", "stBuildIssue", "stToRaw",
                "stSlabAlloc", "stSlabWrite", "stSortedPut"}) {
            assertTrue(timings.contains("\"" + name + "\""),
                    name + " is registered in FramePassTimings");
        }
        String driver = read(DRIVER);
        for (String name : new String[]{"stLightFingerprint", "stBuildIssue", "stToRaw"}) {
            assertEquals(1, count(driver, "FramePassTimings.begin(\"" + name + "\")"),
                    name + " must open exactly once in the driver");
            assertEquals(1, count(driver, "FramePassTimings.end(\"" + name + "\")"),
                    name + " must close exactly once in the driver");
        }
        String store = read(STORE);
        assertEquals(1, count(store, "FramePassTimings.begin(\"stSlabAlloc\")"),
                "the allocation span opens once in the store");
        assertEquals(1, count(store, "FramePassTimings.end(\"stSlabAlloc\")"),
                "the allocation span closes once in the store");
        assertEquals(2, count(store, "FramePassTimings.begin(\"stSlabWrite\")"),
                "the write span opens at the layer writers and at the auxiliary columns");
        assertEquals(2, count(store, "FramePassTimings.end(\"stSlabWrite\")"),
                "the write span closes at the layer writers and at the auxiliary columns");
        assertEquals(1, count(store, "FramePassTimings.begin(\"stSortedPut\")"),
                "the sorted-insert span opens once in the store's upload path");
        assertEquals(1, count(store, "FramePassTimings.end(\"stSortedPut\")"),
                "the sorted-insert span closes once in the store's upload path");
    }

    @Test
    void passSplitWindowCarriesTheSetupTickSplit() throws IOException {
        // q-0819: the pass split's own ring window files each frame's tick flag, and the
        // FACET_FRAME_PASS_SPLIT_TICK line splits the whole setupTerrain family (parent,
        // both levels) plus the per-frame stAsync+stEvents sum by that flag - the seat-#3
        // criterion (0.6 ms on tick frames) is otherwise unjudgeable on the split's basis.
        String timings = read(TIMINGS);
        assertTrue(timings.contains("tickFrameRing[slot] = tickSinceLastFrame"),
                "endFrame files the tick flag into the pass-split ring");
        assertTrue(timings.contains("FACET_FRAME_PASS_SPLIT_TICK"),
                "the report cadence prints the tick-split line beside the pass split");
        assertTrue(timings.contains("\"stAsyncPlusEvents\""),
                "the combined stAsync+stEvents sum is reported per frame");
        for (String name : new String[]{"setupTerrain", "stGraph", "stEvents", "stAsync",
                "stPrepare", "stUpload", "stUpdate", "stVisible", "stReclaim",
                "stLightFingerprint", "stBuildIssue", "stToRaw", "stSlabAlloc", "stSlabWrite",
                "stSortedPut"}) {
            assertTrue(timings.contains("\"" + name + "\""),
                    name + " is in the setup tick-split family");
        }
    }

    @Test
    void setupStatisticsLineAndTintAccumulationExist() throws IOException {
        String driver = read(DRIVER);
        assertTrue(driver.contains("FACET_LANE1_SETUP_STATS"),
                "the driver prints the setup-statistics line");
        String scanner = read(SCANNER);
        assertTrue(scanner.contains("tintNanos +="),
                "the scanner accumulates resolveTint time locally, never in a bracket");
        assertTrue(scanner.contains("tintCellsTotal"),
                "the scanner publishes tinted-cell totals for the driver's window");
    }

    @Test
    void everyRecordedBarrierIsCounted() throws IOException {
        // BackendCallCounters' own contract: one noteBarrier per vkCmdPipelineBarrier
        // invocation. The terrain frontend's three seats and the pack seats were the
        // census's gaps (G2-09); this walks the whole main tree so a new uncounted
        // seat fails here instead of silently undercounting a leg. The
        // synchronization2 form counts too: its needle differs ("vkCmdPipelineBarrier2("),
        // and counting only the 1.0 form let the pack plan's barrier seat in
        // VulkanDynamicRendering escape this test entirely (barrier census 2026-11-30).
        Path root = findRepoFile(MAIN_TREE);
        try (Stream<Path> files = Files.walk(root)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file);
                int barriers = count(text, "vkCmdPipelineBarrier(")
                        + count(text, "vkCmdPipelineBarrier2(");
                if (barriers == 0) {
                    continue;
                }
                if (file.getFileName().toString().equals("PresentSwapchain.java")) {
                    // Its single occurrence is a quoted validation message inside a
                    // javadoc, not a recording seat (G2-09 census, section 2.2).
                    continue;
                }
                assertEquals(barriers, count(text, "noteBarrier()"),
                        file.getFileName() + ": every recorded barrier must be counted");
            }
        }
    }

    @Test
    void k3SpansAreRegisteredWithoutTheBarrierNest() throws IOException {
        // D11-a shape: S1 and S3 file as non-overlapping spans under their own names;
        // the outer lane1_barriers nest that contained (and double-counted) them is gone.
        assertEquals(1, count(read(ADAPTER), "\"S1_cull_lightgrid\""),
                "the cull pass files under its own name as a standalone span");
        assertEquals(1, count(read(COORDINATOR), "\"S3_hiz\""),
                "the HiZ build files under its own name as a standalone span");
        assertEquals(0, count(read(ADAPTER), "\"lane1_barriers\""),
                "the barrier nest is gone from the cull seat");
        assertEquals(0, count(read(COORDINATOR), "\"lane1_barriers\""),
                "the barrier nest is gone from the HiZ seat");
        String frontend = read(FRONTEND);
        assertEquals(5, count(frontend, "BackendCallCounters.noteBarrier()"),
                "the frontend counts barriers at the recordBufferBarriers2 helper"
                        + " (one call per recorded barrier2: main, shadow and dual cull"
                        + " reset/ready barriers all route through it), the image-barrier"
                        + " helper, the R-125 fill barrier, the q-0909 vertex fill barrier"
                        + " and the q-0919 fragment fill barrier");
    }

    @Test
    void r124BuildStallReadoutsAreWiredInTheDriver() throws IOException {
        // R-124's five permanent instruments, pinned at their seats: the drain counts
        // the builds it used to drop silently (split by completion shape), the setup
        // window splits dirty supply by source beside the pre-existing markAreaAdded,
        // and the census line carries the call count, the awaiting-light population
        // and both oldest ages.
        String driver = read(DRIVER);
        for (String key : new String[]{"dirtyAddedByDiff=", "dirtyAddedBySweep=",
                "buildFailures=", "buildFailuresExceptional=", "buildFailuresCancelled=",
                "awaitingLight=", "terrainSetupCalls=", "oldestDirtyAgeFrames=",
                "oldestPendingAgeMs="}) {
            assertTrue(driver.contains(key), "the driver carries the readout " + key);
        }
        assertTrue(driver.contains("noteBuildFailure(false)"),
                "cancelled builds are counted at the drain");
        assertTrue(driver.contains("noteBuildFailure(true)"),
                "exception-completed builds are counted at the drain");
    }

    @Test
    void setupStatsLineCarriesTheSlabSegment() throws IOException {
        String driver = read(DRIVER);
        assertTrue(driver.contains("facet$lane1SlabSummary()"),
                "the driver appends the backend's slab segment to the drained line");
        String frontend = read(FRONTEND);
        for (String key : new String[]{"resident=", "axisUsedMB=", "generalUsedMB=",
                "auxUsedMB=", "refusedAxis=", "refusedGeneral=", "refusedAux=", "refusedCap="}) {
            assertTrue(frontend.contains(key), "the slab segment carries " + key);
        }
    }

    // ------------------------------------------------------------ execution

    @Test
    void setupBracketsAreRegisteredInTheTimingsTable() {
        for (String name : new String[]{"stEvents", "stUpdate", "stUpload", "stPrepare",
                "stAsync", "stLightFingerprint", "stBuildIssue", "stToRaw", "stSlabAlloc",
                "stSlabWrite", "stSortedPut", "setupTerrain"}) {
            assertTrue(FramePassTimings.passBeginCalls(name) >= 0,
                    name + " is a registered bracket (an unregistered name reads -1)");
        }
        assertEquals(-1L, FramePassTimings.passBeginCalls("stNoSuchBracket"),
                "an unregistered bracket name reads -1, never a neighbour's count");
        String summary = FramePassTimings.passBeginCallsSummary();
        for (String name : new String[]{"stEvents=", "stUpload=", "stSlabWrite="}) {
            assertTrue(summary.contains(name),
                    "the begin-calls summary names " + name + ": " + summary);
        }
    }

    @Test
    void setupBracketsOpenAndCloseWithoutAFrame() {
        // With the timings off and no frame open, a bracket pair is a counted
        // no-op: it must never throw into the driver's boundaries.
        for (String name : new String[]{"stEvents", "stUpload", "stSlabAlloc", "stSortedPut"}) {
            FramePassTimings.begin(name);
            FramePassTimings.end(name);
        }
        FramePassTimings.end("stEvents");
    }

    @Test
    void barrierCounterSeatAcceptsNotes() {
        BackendCallCounters.noteBarrier();
        BackendCallCounters.noteBarrier();
    }
}
