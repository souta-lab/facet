package org.soutalab.facet.vulkan.hud;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The contract of the measured-time HUD split (q-facet-v041-0014) and of the cache's group gate
 * (q-facet-v041-0010): the partition is always a cover, the flip happens only on a complete cycle,
 * and the classifier's exclusion precedence matches the design's §2.2.2 set.
 */
class HudSchedulingContractTest {

    // --- HudPassPartition -------------------------------------------------

    @Test
    void partitionIsAlwaysAContiguousCover() {
        long[] costs = {100, 500, 100, 900, 100, 100, 700};
        List<HudPassPartition.Range> ranges =
                HudPassPartition.partition(7, costs, 100, 1000, 8);
        assertFalse(ranges.isEmpty());
        assertEquals(0, ranges.get(0).startInclusive());
        assertEquals(7, ranges.get(ranges.size() - 1).endExclusive());
        for (int i = 1; i < ranges.size(); i++) {
            assertEquals(ranges.get(i - 1).endExclusive(), ranges.get(i).startInclusive());
        }
        assertEquals(7, HudPassPartition.groupCover(ranges));
    }

    @Test
    void partitionRespectsThePassCapAndTheLastPassAbsorbsTheRemainder() {
        List<HudPassPartition.Range> ranges =
                HudPassPartition.partition(10, null, 1000, 100, 3);
        assertTrue(ranges.size() <= 3);
        assertEquals(10, HudPassPartition.groupCover(ranges));
    }

    @Test
    void aGroupAloneOverBudgetStillGetsItsOwnPass() {
        List<HudPassPartition.Range> ranges =
                HudPassPartition.partition(3, new long[]{50, 5000, 50}, 100, 1000, 8);
        assertEquals(3, ranges.size());
        assertEquals(1, ranges.get(1).size());
        assertEquals(3, HudPassPartition.groupCover(ranges));
    }

    @Test
    void hugeCostsStillSplitInsteadOfWrapping() {
        long max = Long.MAX_VALUE;
        List<HudPassPartition.Range> ranges =
                HudPassPartition.partition(3, new long[]{max, max, max}, 100, 1000, 8);
        assertEquals(3, ranges.size());
        assertEquals(3, HudPassPartition.groupCover(ranges));
        // Same wrap through the fallback cost.
        List<HudPassPartition.Range> fallback =
                HudPassPartition.partition(3, null, max, max, 8);
        assertEquals(3, fallback.size());
        assertEquals(3, HudPassPartition.groupCover(fallback));
    }

    @Test
    void exactFitAtTheLongCeilingStaysTogetherAndOneOverSplits() {
        long max = Long.MAX_VALUE;
        assertEquals(1, HudPassPartition.partition(
                2, new long[]{max - 10, 10}, 100, max, 8).size());
        assertEquals(2, HudPassPartition.partition(
                2, new long[]{max - 10, 11}, 100, max, 8).size());
    }

    @Test
    void capAbsorbsHugeRemainder() {
        long max = Long.MAX_VALUE;
        List<HudPassPartition.Range> ranges =
                HudPassPartition.partition(4, new long[]{max, max, max, max}, 100, 1000, 2);
        assertEquals(2, ranges.size());
        assertEquals(4, HudPassPartition.groupCover(ranges));
    }

    @Test
    void noBudgetMeansOnePassAndNoGroupsMeansNoPass() {
        assertEquals(1, HudPassPartition.partition(9, null, 100, 0, 4).size());
        assertTrue(HudPassPartition.partition(0, null, 100, 1000, 4).isEmpty());
    }

    @Test
    void measuredCostsMoveTheBoundaries() {
        // Even costs: the budget splits 6 groups of 100 into passes of at most 300.
        List<HudPassPartition.Range> even =
                HudPassPartition.partition(6, null, 100, 300, 8);
        assertEquals(2, even.size());
        // One expensive group at the head pulls the first boundary in front of it.
        List<HudPassPartition.Range> skewed = HudPassPartition.partition(
                6, new long[]{100, 100, 5000, 100, 100, 100}, 100, 300, 8);
        assertEquals(0, HudPassPartition.passOf(skewed, 0));
        assertNotEquals(HudPassPartition.passOf(skewed, 1), HudPassPartition.passOf(skewed, 2));
        assertEquals(6, HudPassPartition.groupCover(skewed));
    }

    // --- HudCostModel ------------------------------------------------------

    @Test
    void costModelSmoothsAndIgnoresImpossibleSamples() {
        HudCostModel model = new HudCostModel();
        model.observe(0, 4, 4000);
        assertEquals(1000, model.groupNanos());
        assertEquals(4000, model.passNanos(0));
        model.observe(0, 4, 8000);
        // EWMA alpha 0.25: 0.75*4000 + 0.25*8000 = 5000.
        assertEquals(5000, model.passNanos(0));
        model.observe(0, 4, 0);
        model.observe(0, 4, -5);
        model.observe(99, 4, 1000);
        assertEquals(5000, model.passNanos(0));
        assertEquals(1, model.passesSeen());
        model.reset();
        assertEquals(0, model.groupNanos());
        assertEquals(0, model.passesSeen());
    }

    // --- HudScheduler ------------------------------------------------------

    @Test
    void facesFlipOnlyWhenTheLastPassCompletes() {
        HudScheduler scheduler = new HudScheduler(100, 250, 8);
        int front = scheduler.frontFace();
        HudPassPartition.Range pass = scheduler.beginFrame(6, null);
        assertNotNull(pass);
        assertEquals(0, pass.startInclusive());
        while (scheduler.cycleActive()) {
            scheduler.completePass(200);
            if (scheduler.cycleActive()) {
                assertEquals(front, scheduler.frontFace(), "no flip mid-cycle");
                assertNotNull(scheduler.beginFrame(6, null));
            }
        }
        assertNotEquals(front, scheduler.frontFace());
        assertEquals(1, scheduler.cyclesCompleted());
        // No refresh requested: no new cycle is due.
        assertNull(scheduler.beginFrame(6, null));
    }

    @Test
    void invalidateAbandonsTheCycleAndRestartsAtOnce() {
        HudScheduler scheduler = new HudScheduler(100, 250, 8);
        assertNotNull(scheduler.beginFrame(6, null));
        scheduler.completePass(200);
        int front = scheduler.frontFace();
        scheduler.invalidate();
        assertEquals(1, scheduler.cyclesAbandoned());
        HudPassPartition.Range restarted = scheduler.beginFrame(6, null);
        assertNotNull(restarted);
        assertEquals(0, restarted.startInclusive());
        assertEquals(front, scheduler.frontFace(), "the stale-but-complete front face keeps presenting");
    }

    @Test
    void coalescedInvalidationLetsTheCycleFinishThenRestartsOnce() {
        HudScheduler scheduler = new HudScheduler(100, 250, 8);
        // 6 groups at the 100 ns fallback against a 250 ns budget: a multi-pass cycle.
        assertNotNull(scheduler.beginFrame(6, null));
        assertTrue(scheduler.partition().size() > 1, "the cycle under test is multi-pass");
        int front = scheduler.frontFace();
        // A fingerprint change on every frame of the cycle, tick-per-frame worst case.
        while (scheduler.cycleActive()) {
            scheduler.invalidateCoalesced();
            scheduler.completePass(200);
            if (scheduler.cycleActive()) {
                assertNotNull(scheduler.beginFrame(6, null));
            }
        }
        assertEquals(1, scheduler.cyclesCompleted(), "the cycle was not starved");
        assertEquals(0, scheduler.cyclesAbandoned(), "nothing was abandoned");
        assertNotEquals(front, scheduler.frontFace(), "the completed cycle flipped");
        // Exactly one fresh cycle is queued behind the flip, named INVALIDATED.
        HudPassPartition.Range restarted = scheduler.beginFrame(6, null);
        assertNotNull(restarted);
        assertEquals(0, restarted.startInclusive());
        assertEquals(HudScheduler.StartReason.INVALIDATED, scheduler.lastStartReason());
        while (scheduler.cycleActive()) {
            scheduler.completePass(200);
            if (scheduler.cycleActive()) {
                assertNotNull(scheduler.beginFrame(6, null));
            }
        }
        assertNull(scheduler.beginFrame(6, null),
                "the queued restart happens once, not once per coalesced invalidation");
        // With no cycle in flight, a coalesced invalidation is an immediate restart.
        scheduler.invalidateCoalesced();
        assertNotNull(scheduler.beginFrame(6, null));
        assertEquals(HudScheduler.StartReason.INVALIDATED, scheduler.lastStartReason());
    }

    @Test
    void redrawGateCapsDeferrableCycleStartsAtTheDisplayInterval() {
        // #3410: single-pass cycles, 60 Hz interval. The first cycle is never gated;
        // a fingerprint restart inside the interval is held without being consumed,
        // then starts on the boundary frame.
        HudScheduler scheduler = new HudScheduler(100, 100_000, 8);
        long t0 = 1_000_000_000L;
        long interval = 16_700_000L;
        assertNotNull(scheduler.beginFrame(6, null, t0, interval));
        scheduler.completePass(600);
        scheduler.invalidateCoalesced();
        assertNotNull(scheduler.beginFrame(6, null, t0, interval),
                "first deferrable start anchors the window");
        scheduler.completePass(600);

        scheduler.invalidateCoalesced();
        assertNull(scheduler.beginFrame(6, null, t0 + 1_000_000L, interval),
                "start inside the display interval is held; front face presents");
        assertEquals(1, scheduler.gatedCycleStarts());
        assertNotNull(scheduler.beginFrame(6, null, t0 + interval, interval),
                "held start releases on the boundary frame, not consumed by the hold");
        scheduler.completePass(600);

        // Bounded refresh is deferrable the same way.
        scheduler.requestRefresh();
        assertNull(scheduler.beginFrame(6, null, t0 + interval + 1_000_000L, interval));
        assertNotNull(scheduler.beginFrame(6, null, t0 + 2 * interval, interval));
        scheduler.completePass(600);

        // Unknown/absurd interval is uncapped, never a guessed cap.
        scheduler.invalidateCoalesced();
        assertNotNull(scheduler.beginFrame(6, null, t0 + 2 * interval + 1_000_000L, 0L));
        scheduler.completePass(600);
        scheduler.invalidateCoalesced();
        assertNotNull(scheduler.beginFrame(6, null, t0 + 2 * interval + 2_000_000L, 5L));
    }

    @Test
    void redrawGateStructuralBypassAnchorsAndIsNotDowngraded() {
        HudScheduler scheduler = new HudScheduler(100, 100_000, 8);
        long t0 = 2_000_000_000L;
        long interval = 16_700_000L;
        assertNotNull(scheduler.beginFrame(6, null, t0, interval));
        scheduler.completePass(600);
        scheduler.invalidateCoalesced();
        assertNotNull(scheduler.beginFrame(6, null, t0, interval));
        scheduler.completePass(600);

        // Structural invalidation inside the interval starts at once; a later
        // fingerprint request must not downgrade that pending bypass.
        scheduler.invalidate();
        scheduler.invalidateCoalesced();
        scheduler.requestRefresh();
        assertNotNull(scheduler.beginFrame(6, null, t0 + 1_000_000L, interval),
                "structural start bypasses the gate");
        scheduler.completePass(600);

        // The bypass start anchored the window.
        scheduler.invalidateCoalesced();
        assertNull(scheduler.beginFrame(6, null, t0 + 2_000_000L, interval));
        assertNotNull(scheduler.beginFrame(6, null, t0 + 1_000_000L + interval, interval));
    }

    @Test
    void redrawGateHoldsCoalescedRestartAtItsStartNotItsQueueing() {
        // Multi-pass cycle: fingerprint changes queue a restart behind the flip;
        // the gate judges that restart when it would start, inside the interval.
        HudScheduler scheduler = new HudScheduler(100, 250, 8);
        long t0 = 3_000_000_000L;
        long interval = 16_700_000L;
        assertNotNull(scheduler.beginFrame(6, null, t0, interval));
        while (scheduler.cycleActive()) {
            scheduler.completePass(200);
            if (scheduler.cycleActive()) {
                assertNotNull(scheduler.beginFrame(6, null, t0, interval));
            }
        }
        scheduler.invalidateCoalesced();
        assertNotNull(scheduler.beginFrame(6, null, t0, interval));
        while (scheduler.cycleActive()) {
            scheduler.invalidateCoalesced();
            scheduler.completePass(200);
            if (scheduler.cycleActive()) {
                assertNotNull(scheduler.beginFrame(6, null, t0 + 1_000_000L, interval),
                        "passes of an in-flight cycle are never gated");
            }
        }
        assertNull(scheduler.beginFrame(6, null, t0 + 2_000_000L, interval),
                "restart queued behind the flip is held to the interval");
        assertNotNull(scheduler.beginFrame(6, null, t0 + interval, interval));
    }

    @Test
    void aChangedGroupSequenceRestartsTheCycle() {
        HudScheduler scheduler = new HudScheduler(100, 250, 8);
        assertNotNull(scheduler.beginFrame(6, null));
        scheduler.completePass(200);
        HudPassPartition.Range restarted = scheduler.beginFrame(9, null);
        assertNotNull(restarted);
        assertEquals(0, restarted.startInclusive());
        assertEquals(1, scheduler.cyclesAbandoned());
        assertEquals(HudScheduler.StartReason.SEQUENCE_CHANGED, scheduler.lastStartReason());
    }

    @Test
    void measuredPassCostsFeedTheNextCyclesPartition() {
        HudScheduler scheduler = new HudScheduler(100, 100_000, 8);
        // First cycle: one pass (budget is generous), measured at 6000 ns for 6 groups.
        assertNotNull(scheduler.beginFrame(6, null));
        scheduler.completePass(6000);
        assertEquals(1000, scheduler.costModel().groupNanos());
        // Tighten the budget to 2500: with the measured 1000/group the next cycle needs 3 passes.
        scheduler.setBudgetNanos(2500);
        HudPassPartition.Range first = scheduler.beginFrame(6, null);
        assertNotNull(first);
        assertEquals(3, scheduler.partition().size());
        assertEquals(6, HudPassPartition.groupCover(scheduler.partition()));
    }

    // --- HudGroupClass ------------------------------------------------------

    private static int[] overState() {
        int[] state = new int[16];
        state[0] = 1;
        state[1] = 6; // SRC_ALPHA
        state[2] = 7; // ONE_MINUS_SRC_ALPHA
        state[9] = 1; // ONE
        state[10] = 7; // ONE_MINUS_SRC_ALPHA
        state[11] = 0x7;
        state[12] = 0; // ADD
        state[13] = 0; // ADD
        return state;
    }

    @Test
    void groupGatePrecedenceMatchesTheDesignExclusions() {
        assertEquals(HudGroupClass.Category.OVER,
                HudGroupClass.classify(overState(), true, false));
        int[] depth = overState();
        depth[3] = 1;
        assertEquals(HudGroupClass.Category.DEPTH, HudGroupClass.classify(depth, true, false));
        int[] masked = overState();
        masked[11] = 0x3;
        assertEquals(HudGroupClass.Category.MASK, HudGroupClass.classify(masked, true, false));
        assertEquals(HudGroupClass.Category.TARGET,
                HudGroupClass.classify(overState(), false, false));
        assertEquals(HudGroupClass.Category.TARGET,
                HudGroupClass.classify(overState(), true, true));
        int[] replace = overState();
        replace[0] = 0;
        assertEquals(HudGroupClass.Category.REPLACE, HudGroupClass.classify(replace, true, false));
        assertEquals(HudGroupClass.Category.NO_STATE, HudGroupClass.classify(null, true, false));
        assertTrue(HudGroupClass.Category.OVER.cacheable());
        assertTrue(HudGroupClass.Category.REPLACE.cacheable());
        assertFalse(HudGroupClass.Category.DEPTH.cacheable());
    }

    @Test
    void destinationReadingBlendsAreDemoted() {
        int[] additive = overState();
        additive[1] = 1; // ONE
        additive[2] = 1; // ONE
        assertEquals(HudGroupClass.Category.BLEND, HudGroupClass.classify(additive, true, false));
        assertTrue(HudGroupClass.readsDestination(additive));
        int[] dstColor = overState();
        dstColor[1] = 4; // VK_BLEND_FACTOR_DST_COLOR
        assertTrue(HudGroupClass.readsDestination(dstColor));
        int[] srcColor = overState();
        srcColor[1] = 2; // VK_BLEND_FACTOR_SRC_COLOR
        assertTrue(HudGroupClass.readsDestination(srcColor));
        int[] reverseSub = overState();
        reverseSub[12] = 2; // VK_BLEND_OP_REVERSE_SUBTRACT
        assertTrue(HudGroupClass.readsDestination(reverseSub));
        assertFalse(HudGroupClass.readsDestination(overState()));
    }

    @Test
    void addedPipelineBudgetStaysInsideTheRulingCap() {
        assertEquals(6, HudGroupClass.ADDED_PIPELINES);
    }
}
