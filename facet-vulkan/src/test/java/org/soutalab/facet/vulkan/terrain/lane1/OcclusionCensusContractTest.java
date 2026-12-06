package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the FACET_OCCLUSION_CENSUS promotion (q-facet-v041-0059): the occlusion manager
 * must count its own verdicts, so an acceptance leg can read "culling is actually
 * happening" as numbers instead of inferring it from presentation evidence
 * (LEG-ENTITY-CULLING-ACCEPT-2026-12-04 handover). Drives the manager through its public
 * API with a far-away subject the GPU verdicts keep occluded.
 */
class OcclusionCensusContractTest {

    private static MemorySegment directSegment(int bytes) {
        return MemorySegment.ofBuffer(ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN));
    }

    @Test
    void culledSubjectShowsInCensusCounts() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        long entityKey = 42L;
        MemorySegment dstBoxes = directSegment(OcclusionCullManager.BOX_RECORD_BYTES);
        long[] slotKeys = new long[1];
        MemorySegment zeroBits = directSegment(16);

        // Frame 1: first query enqueues the GPU test; verdict still visible (no streak yet).
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(entityKey, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(zeroBits, slotKeys, 1);

        // Frame 2: not due yet; verdict stands (streak 1, still visible).
        mgr.onFrameBegin(2L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(entityKey, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));

        // Frame 3: due again; second occluded GPU verdict reaches the hysteresis threshold.
        mgr.onFrameBegin(3L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(entityKey, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(zeroBits, slotKeys, 1);

        // Frame 4: the subject is now reported occluded - the culling the census must show.
        mgr.onFrameBegin(4L, true, false, 0.0, 64.0, 0.0);
        assertFalse(mgr.queryBoxVisible(entityKey, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));

        // Sections: two occluded GPU verdicts cull the distant section; the camera section
        // stays exempt-visible.
        long[] secKeys = new long[]{OcclusionCullManager.sectionKey(10, 4, 0)};
        mgr.drainSectionVisibility(zeroBits, secKeys, 1);
        mgr.drainSectionVisibility(zeroBits, secKeys, 1);
        assertFalse(mgr.isSectionVisible(10, 4, 0));
        assertTrue(mgr.isSectionVisible(0, 4, 0));

        // Exemptions: a non-finite box and a near-camera box are visible without a verdict.
        assertTrue(mgr.queryBoxVisible(7L, Double.NaN, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));
        assertTrue(mgr.queryBoxVisible(8L, 1.0, 64.0, 1.0, 2.0, 65.0, 2.0, 0.0, 0.0, 0.0));

        String summary = mgr.censusSummary();
        assertTrue(summary.contains("frame=4"), summary);
        assertTrue(summary.contains("boxVerdicts=4"), summary);
        assertTrue(summary.contains("boxOccluded=1"), summary);
        assertTrue(summary.contains("boxExempt=2"), summary);
        assertTrue(summary.contains("boxTests=2"), summary);
        assertTrue(summary.contains("boxGpuOccluded=2"), summary);
        assertTrue(summary.contains("sectionVerdicts=2"), summary);
        assertTrue(summary.contains("sectionOccluded=1"), summary);
        assertTrue(summary.contains("sectionTests=2"), summary);
        assertTrue(summary.contains("sectionGpuOccluded=2"), summary);
        assertTrue(summary.contains("hiZActiveFrames=4"), summary);
        assertTrue(summary.contains("hiZGuardedFrames=0"), summary);
        assertTrue(summary.contains("trackedBoxes=1"), summary);
        assertTrue(summary.contains("occludedBoxes=1"), summary);
        assertTrue(summary.contains("trackedSections=1"), summary);
        assertTrue(summary.contains("occludedSections=1"), summary);
    }

    @Test
    void censusCadenceIsStartupPlusPeriodic() {
        assertTrue(OcclusionCullManager.censusDue(1L));
        assertFalse(OcclusionCullManager.censusDue(2L));
        assertFalse(OcclusionCullManager.censusDue(OcclusionCullManager.CENSUS_INTERVAL_FRAMES - 1L));
        assertTrue(OcclusionCullManager.censusDue(OcclusionCullManager.CENSUS_INTERVAL_FRAMES));
        assertTrue(OcclusionCullManager.censusDue(OcclusionCullManager.CENSUS_INTERVAL_FRAMES * 2L));
    }

    @Test
    void censusPrintsEvenWhenHiZNeverActiveOrAlwaysGuarded() {
        // K-9 (q-facet-v040-0338): the print drive must not sit inside the occlusionActive
        // window, or the two runs the Hi-Z counters exist to discriminate print nothing.
        java.io.PrintStream original = System.out;
        java.io.ByteArrayOutputStream captured = new java.io.ByteArrayOutputStream();
        System.setOut(new java.io.PrintStream(captured));
        try {
            OcclusionCullManager neverActive = new OcclusionCullManager();
            neverActive.onFrameBegin(1L, false, false, 0.0, 64.0, 0.0);
            OcclusionCullManager alwaysGuarded = new OcclusionCullManager();
            alwaysGuarded.onFrameBegin(1L, true, true, 0.0, 64.0, 0.0);
        } finally {
            System.setOut(original);
        }
        String out = captured.toString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(out.contains("FACET_OCCLUSION_CENSUS"), out);
        assertTrue(out.contains("hiZActiveFrames=0"), out);
        assertTrue(out.contains("hiZGuardedFrames=1"), out);
    }

    @Test
    void hiZFrameCountersTrackRawInputsIndependently() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        // The raw-input counters are what separates "Hi-Z never active" / "always guarded"
        // from "active but nothing occluded" (q-facet-v040-0321).
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        mgr.onFrameBegin(2L, true, true, 0.0, 64.0, 0.0);
        mgr.onFrameBegin(3L, false, true, 0.0, 64.0, 0.0);
        mgr.onFrameBegin(4L, false, false, 0.0, 64.0, 0.0);
        String summary = mgr.censusSummary();
        assertTrue(summary.contains("hiZActiveFrames=2"), summary);
        assertTrue(summary.contains("hiZGuardedFrames=2"), summary);
        mgr.clearWorld();
        summary = mgr.censusSummary();
        assertTrue(summary.contains("hiZActiveFrames=0"), summary);
        assertTrue(summary.contains("hiZGuardedFrames=0"), summary);
    }

    @Test
    void passedAndBudgetCoverageShowsInCensusCounts() {
        // W-2 (q-facet-shadow-0014): the coverage complement of the culled counts.
        // tested = culled + passed must be readable from the census line, and a due
        // subject turned away by the per-frame test budget must leave a count.
        OcclusionCullManager mgr = new OcclusionCullManager();
        MemorySegment dstBoxes = directSegment(
                OcclusionCullManager.BOX_RECORD_BYTES * OcclusionCullManager.MAX_OCCLUSION_BOXES);
        long[] slotKeys = new long[OcclusionCullManager.MAX_OCCLUSION_BOXES];
        MemorySegment allVisibleBits = directSegment(16);
        allVisibleBits.set(java.lang.foreign.ValueLayout.JAVA_INT, 0L, -1);

        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);

        // One box test that comes back visible: tested 1, culled 0, passed 1.
        assertTrue(mgr.queryBoxVisible(42L, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));
        mgr.stageBoxQueries(dstBoxes, slotKeys, 0.0, 64.0, 0.0);
        mgr.drainBoxVisibility(allVisibleBits, slotKeys, 1);

        // One section test that comes back visible: tested 1, culled 0, passed 1.
        long[] secKeys = new long[]{OcclusionCullManager.sectionKey(10, 4, 0)};
        mgr.drainSectionVisibility(allVisibleBits, secKeys, 1);

        // Fill the frame's test budget with distinct due subjects, then one more due
        // subject must be deferred untested - and counted, not silently dropped.
        // The fill keys start at 100_000 so none of them collides with key 42 above:
        // a subject already tested this frame returns early in queryBoxVisible
        // without consuming budget, so reusing 1..MAX would leave the budget one
        // short and the last subject would be enqueued instead of deferred.
        for (long key = 100_000L; key < 100_000L + OcclusionCullManager.MAX_OCCLUSION_BOXES; key++) {
            mgr.queryBoxVisible(key, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                    0.0, 0.0, 0.0);
        }
        assertTrue(mgr.queryBoxVisible(777_777L, 100.0, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));

        String summary = mgr.censusSummary();
        assertTrue(summary.contains("boxTests=1"), summary);
        assertTrue(summary.contains("boxGpuOccluded=0"), summary);
        assertTrue(summary.contains("boxPassed=1"), summary);
        assertTrue(summary.contains("sectionTests=1"), summary);
        assertTrue(summary.contains("sectionGpuOccluded=0"), summary);
        assertTrue(summary.contains("sectionPassed=1"), summary);
        assertTrue(summary.contains("boxBudgetDeferred=1"), summary);

        mgr.clearWorld();
        summary = mgr.censusSummary();
        assertTrue(summary.contains("boxPassed=0"), summary);
        assertTrue(summary.contains("sectionPassed=0"), summary);
        assertTrue(summary.contains("boxBudgetDeferred=0"), summary);
    }

    @Test
    void clearWorldStartsANewCensus() {
        OcclusionCullManager mgr = new OcclusionCullManager();
        mgr.onFrameBegin(1L, true, false, 0.0, 64.0, 0.0);
        assertTrue(mgr.queryBoxVisible(9L, Double.NaN, 64.0, 100.0, 101.0, 65.0, 101.0,
                0.0, 0.0, 0.0));
        assertTrue(mgr.censusSummary().contains("boxExempt=1"), mgr.censusSummary());
        mgr.clearWorld();
        String summary = mgr.censusSummary();
        assertTrue(summary.contains("boxExempt=0"), summary);
        assertTrue(summary.contains("boxVerdicts=0"), summary);
        assertTrue(summary.contains("trackedBoxes=0"), summary);
    }
}
