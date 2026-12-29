package org.soutalab.facet.vulkan.hud;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for {@link HudCacheRuntime}: the OFF guarantee, the measured cycle drive the forge
 * controller performs, and the invalidation census. Device-free: the scheduler seat is bound
 * through the test hook, so no target is ever created and allocatedBytes must read 0 throughout.
 */
class HudCacheRuntimeContractTest {

    @BeforeEach
    void setUp() {
        HudCacheRuntime.resetForTest();
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000L, 4));
    }

    @AfterEach
    void tearDown() {
        HudCacheRuntime.resetForTest();
    }

    @Test
    void disabledRuntimeIsFullyInert() {
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 12));
        HudCacheRuntime.onFrameEnd(5_000L);
        HudCacheRuntime.Snapshot snapshot = HudCacheRuntime.snapshot();
        assertFalse(snapshot.enabled());
        assertEquals(0L, snapshot.allocatedBytes());
        assertEquals(0L, snapshot.cyclesCompleted());
        assertEquals(0L, snapshot.framesHeaded());
        assertFalse(HudCacheRuntime.presentable());
    }

    @Test
    void enabledCyclesFlipOnlyAtCycleEnd() {
        HudCacheRuntime.configure(true, 20);
        // 2000 groups at the scheduler's 1us fallback cost against the runtime's 1.5ms budget:
        // the partition needs two passes, so the first pass end must not flip the faces.
        assertFalse(HudCacheRuntime.cycleActive(),
                "a merely pending first cycle has captured nothing yet");
        HudPassPartition.Range first = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(first);
        int frontBefore = HudCacheRuntime.snapshot().frontFace();
        HudCacheRuntime.onFrameEnd(9_000L);
        assertEquals(0L, HudCacheRuntime.snapshot().cyclesCompleted(),
                "a multi-pass cycle must not flip before its last pass");
        // Between pass frames: no pass in flight and nothing presentable,
        // but the cycle is active with pass 0 already captured.
        assertFalse(HudCacheRuntime.rebuilding());
        assertFalse(HudCacheRuntime.presentable());
        assertTrue(HudCacheRuntime.cycleActive(),
                "cycle stays active between its pass frames");
        HudPassPartition.Range second = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(second);
        HudCacheRuntime.onFrameEnd(9_000L);
        HudCacheRuntime.Snapshot done = HudCacheRuntime.snapshot();
        assertTrue(done.cyclesCompleted() >= 1L, "cycle completes once its passes are filed");
        assertEquals(frontBefore == HudCacheTarget.FRONT ? HudCacheTarget.BACK : HudCacheTarget.FRONT,
                done.frontFace(), "the front face flips when the cycle completes");
    }

    @Test
    void invalidateRestartsAndIsCounted() {
        HudCacheRuntime.configure(true, 20);
        // Complete the first cycle so no cycle is in flight when the fingerprint fires.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        HudCacheRuntime.Snapshot snapshot = HudCacheRuntime.snapshot();
        assertEquals(1L, snapshot.invalidations());
        assertEquals(HudScheduler.StartReason.INVALIDATED, snapshot.lastStartReason());
        // The next head starts a fresh cycle immediately (zero frames of delay).
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
    }

    @Test
    void redrawGateCapsCachedRepaintAtMeasuredRefreshWhenVsyncOff() {
        // #3410: with vsync off, a fingerprint change inside the display interval is
        // recorded at once but the repaint waits for the next interval; the front
        // face keeps presenting on the held frames (HIT, no cycle handed out).
        HudCacheRuntime.configure(true, 20);
        long t0 = 1_000_000_000L;
        long interval = 16_700_000L;
        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);

        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "first repaint is due at once and anchors the window");
        HudCacheRuntime.onFrameEnd(4_000L);
        assertEquals(0L, HudCacheRuntime.redrawGateDeferred());

        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0 + 1_000_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "repaint inside the display interval is held; front face presents");
        assertEquals(2L, HudCacheRuntime.redrawGateDeferred(),
                "each held request is counted, coalesced into one repaint");

        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0 + interval);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "held repaint releases on the interval boundary frame");
        assertEquals(1L, HudCacheRuntime.redrawGateReleased());
        HudCacheRuntime.onFrameEnd(4_000L);
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "no second repaint follows the released one");
    }

    @Test
    void redrawGateLeavesVsyncOnAndUnknownRefreshUncapped() {
        HudCacheRuntime.configure(true, 20);
        long t0 = 2_000_000_000L;
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);

        // Vsync on: presentation already runs at refresh, zero-delay stands.
        HudCacheRuntime.setRedrawGateInputsForTest(true, 16_700_000L, t0);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.setRedrawGateInputsForTest(true, 16_700_000L, t0 + 1_000_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "vsync on never holds a repaint");
        HudCacheRuntime.onFrameEnd(4_000L);

        // Unknown measured refresh (0): uncapped, never a guessed cap.
        HudCacheRuntime.setRedrawGateInputsForTest(false, 0L, t0 + 2_000_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.setRedrawGateInputsForTest(false, 0L, t0 + 3_000_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "unknown refresh never holds a repaint");
        assertEquals(0L, HudCacheRuntime.redrawGateDeferred());
    }

    @Test
    void redrawGateStructuralBypassesAndAnchorsAndRefreshDefers() {
        HudCacheRuntime.configure(true, 20);
        long t0 = 3_000_000_000L;
        long interval = 16_700_000L;
        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);

        // Structural change inside the interval: never capped.
        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0 + 1_000_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "structural invalidation bypasses the gate");
        HudCacheRuntime.onFrameEnd(4_000L);

        // It anchored the window: a bounded refresh 1 ms later is held, then
        // releases at the interval boundary from the structural frame.
        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0 + 2_000_000L);
        HudCacheRuntime.requestRefresh();
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "bounded refresh inside the anchored interval is held");
        HudCacheRuntime.setRedrawGateInputsForTest(false, interval,
                t0 + 1_000_000L + interval);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "held refresh releases at the anchored boundary");
        assertEquals(1L, HudCacheRuntime.redrawGateReleased());
    }

    @Test
    void redrawGateReleasesHeldRepaintWhenVsyncTurnsOn() {
        HudCacheRuntime.configure(true, 20);
        long t0 = 4_000_000_000L;
        long interval = 16_700_000L;
        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);

        HudCacheRuntime.setRedrawGateInputsForTest(false, interval, t0 + 1_000_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedrawGateInputsForTest(true, interval, t0 + 2_000_000L);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "cap no longer applies: held repaint releases at once");
        assertEquals(1L, HudCacheRuntime.redrawGateReleased());
    }

    @Test
    void perTickVanillaInvalidationDoesNotStarveAMultiPassCycle() {
        // Fingerprint fields such as air (underwater) and hurt time change on consecutive
        // ticks. At one tick per frame - any frame rate below 20 fps per pass - a hard
        // invalidation per tick abandons a multi-pass cycle before its last pass, every
        // time: pass 0 recaptures forever and the front face never flips.
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 1_500_000L, 4));
        HudCacheRuntime.configure(true, 20);
        // Complete an initial cycle; 2000 groups against the 1.5 ms budget then need 2 passes.
        // Each pass is filed at 1 ms for its 1000 groups, so the measured per-group cost
        // (and therefore the 2-pass partition) is stable across restarts.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        long completedBefore = HudCacheRuntime.snapshot().cyclesCompleted();

        int frames = 0;
        while (HudCacheRuntime.snapshot().cyclesCompleted() == completedBefore && frames < 8) {
            HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
            assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000),
                    "a rebuilding pass is due on every frame while state keeps changing");
            HudCacheRuntime.onFrameEnd(1_000_000L);
            frames++;
        }
        assertEquals(completedBefore + 1L, HudCacheRuntime.snapshot().cyclesCompleted(),
                "the multi-pass cycle completes despite a fingerprint change every frame");
        assertEquals(2, frames, "two passes, two frames: no pass was recaptured");
        assertEquals(0L, HudCacheRuntime.snapshot().cyclesAbandoned(),
                "coalesced fingerprint invalidation abandons nothing");

        // The changes that landed mid-cycle queue exactly one fresh cycle behind the flip:
        // it starts with no further invalidation, and once it completes a HIT frame opens
        // instead of the restart repeating.
        long completedAfterFlip = HudCacheRuntime.snapshot().cyclesCompleted();
        int restartFrames = 0;
        while (HudCacheRuntime.snapshot().cyclesCompleted() == completedAfterFlip
                && restartFrames < 8) {
            assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000),
                    "one fresh cycle follows the flip to capture the newest state");
            HudCacheRuntime.onFrameEnd(1_000_000L);
            restartFrames++;
        }
        assertEquals(completedAfterFlip + 1L, HudCacheRuntime.snapshot().cyclesCompleted(),
                "the queued restart cycle completes with no further invalidation");
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 2000),
                "no perpetual restart: the frame after that cycle is a HIT frame");
    }

    @Test
    void structuralInvalidationStillAbandonsAMultiPassCycle() {
        // The coalescing above is fingerprint-only: a structural change invalidates the
        // passes already captured, so it must still abandon the cycle at once.
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 1_500_000L, 4));
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        HudPassPartition.Range first = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(first);
        assertEquals(0, first.startInclusive());
        HudCacheRuntime.onFrameEnd(9_000L);

        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertEquals(1L, HudCacheRuntime.snapshot().cyclesAbandoned());
        HudPassPartition.Range restarted = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(restarted);
        assertEquals(0, restarted.startInclusive(),
                "structural invalidation restarts from pass 0, not the next pass");
    }

    @Test
    void abandonFramePassAbandonsCycleWithoutFlipAndQueuesFreshCycle() {
        // Pre(ALL) cancelled by another mod on the cycle's final pass: completing
        // that pass would flip to a back face missing its elements. Abandoning must
        // leave the front face and completion census untouched and queue a fresh
        // cycle from pass 0 for the next head.
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 1_500_000L, 4));
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        long completedBefore = HudCacheRuntime.snapshot().cyclesCompleted();
        int frontBefore = HudCacheRuntime.snapshot().frontFace();
        long passesBefore = HudCacheRuntime.snapshot().passesCompleted();

        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000));
        HudCacheRuntime.onFrameEnd(9_000L);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000),
                "second pass of the cycle is in flight");
        HudCacheRuntime.abandonFramePass();

        HudCacheRuntime.Snapshot abandoned = HudCacheRuntime.snapshot();
        assertEquals(completedBefore, abandoned.cyclesCompleted(),
                "an abandoned final pass must not flip the faces");
        assertEquals(frontBefore, abandoned.frontFace());
        assertEquals(1L, abandoned.cyclesAbandoned());
        assertEquals(passesBefore + 1L, abandoned.passesCompleted(),
                "only the pass that actually drew counts as completed");
        assertFalse(HudCacheRuntime.rebuilding(), "no pass remains in flight");

        HudPassPartition.Range restarted = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(restarted, "a fresh cycle is queued for the next head");
        assertEquals(0, restarted.startInclusive(), "the fresh cycle starts from pass 0");
        int frames = 0;
        while (HudCacheRuntime.snapshot().cyclesCompleted() == completedBefore && frames < 8) {
            HudCacheRuntime.onFrameEnd(9_000L);
            frames++;
            if (HudCacheRuntime.snapshot().cyclesCompleted() == completedBefore) {
                assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000));
            }
        }
        assertEquals(completedBefore + 1L, HudCacheRuntime.snapshot().cyclesCompleted(),
                "the fresh cycle completes normally");

        // Neighbour: abandoning on a HIT frame (no pass in flight) changes nothing.
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 2000), "HIT frame");
        HudCacheRuntime.abandonFramePass();
        assertEquals(1L, HudCacheRuntime.snapshot().cyclesAbandoned());
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 2000),
                "a HIT-frame abandon must not queue a rebuild");
    }

    @Test
    void refreshHzIsClampedToTheRulingRange() {
        HudCacheRuntime.configure(true, 500);
        assertEquals(60, HudCacheRuntime.snapshot().refreshHz());
        HudCacheRuntime.configure(true, 1);
        assertEquals(10, HudCacheRuntime.snapshot().refreshHz());
    }

    @Test
    void groupClassCensusCountsOnlyWhileEnabledButHintAlwaysMoves() {
        // OFF: the frame-group hint still feeds the scheduler, but no group enters the
        // census population, so a later enable is not diluted by pre-enable groups.
        HudCacheRuntime.noteGuiFrameGroups(23);
        assertEquals(23, HudCacheRuntime.groupCountHint());
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.OVER);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH);
        assertEquals(0L, HudCacheRuntime.groupsClassified());
        assertEquals(0L, HudCacheRuntime.groupsCacheable());
        assertEquals(0L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.OVER));
        assertEquals(0L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.DEPTH));

        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.OVER);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH);
        assertEquals(2L, HudCacheRuntime.groupsClassified());
        assertEquals(1L, HudCacheRuntime.groupsCacheable());

        // An OFF period in between adds nothing; re-enabling resumes the same population.
        HudCacheRuntime.configure(false, 20);
        HudCacheRuntime.noteGuiFrameGroups(7);
        assertEquals(7, HudCacheRuntime.groupCountHint());
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.OVER);
        assertEquals(2L, HudCacheRuntime.groupsClassified());

        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.REPLACE);
        assertEquals(3L, HudCacheRuntime.groupsClassified());
        assertEquals(2L, HudCacheRuntime.groupsCacheable());
        assertEquals(1L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.REPLACE));
    }

    @Test
    void recorderFeedMovesTheHintAndClassCounters() {
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.noteGuiFrameGroups(23);
        assertEquals(23, HudCacheRuntime.groupCountHint());
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.OVER);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.TARGET);
        assertEquals(4L, HudCacheRuntime.groupsClassified());
        assertEquals(1L, HudCacheRuntime.groupsCacheable());
        assertEquals(2L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.DEPTH));
        assertEquals(1L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.TARGET));
        assertEquals(0L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.BLEND));
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("groupsClassified=4"), line);
        assertTrue(line.contains("groupsDepth=2"), line);
        assertTrue(line.contains("groupsTarget=1"), line);
        assertTrue(line.contains("groupsOver=1"), line);
    }

    @Test
    void depthGroupsSplitByRouteSoLiveAndCaptureSharesAreReadable() {
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, true);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, true);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.OVER, true);
        assertEquals(3L, HudCacheRuntime.groupsInClass(HudGroupClass.Category.DEPTH));
        assertEquals(1L, HudCacheRuntime.groupsDepthLive());
        assertEquals(2L, HudCacheRuntime.groupsDepthCaptured());
        assertEquals(HudCacheRuntime.groupsInClass(HudGroupClass.Category.DEPTH),
                HudCacheRuntime.groupsDepthLive() + HudCacheRuntime.groupsDepthCaptured());
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("groupsDepthLive=1"), line);
        assertTrue(line.contains("groupsDepthCaptured=2"), line);
        // The route split is part of the census population: while disabled nothing moves.
        HudCacheRuntime.configure(false, 20);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, true);
        assertEquals(2L, HudCacheRuntime.groupsDepthCaptured());
    }

    @Test
    void depthLiveGroupsAreAttributedToTheElementInFlight() {
        HudCacheRuntime.configure(true, 20);
        // No element window open: groups land in the NONE slot.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        HudCacheRuntime.noteCurrentElement(3, "HEALTH");
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        // Captured-route groups are not live and must not be attributed.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, true);
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        assertEquals(2L, HudCacheRuntime.groupsDepthLiveForElement(3));
        assertEquals(2L, HudCacheRuntime.groupsDepthLiveForElement(HudCacheRuntime.NO_ELEMENT));
        // The per-element split sums exactly to the live total.
        assertEquals(HudCacheRuntime.groupsDepthLive(),
                HudCacheRuntime.groupsDepthLiveForElement(3)
                        + HudCacheRuntime.groupsDepthLiveForElement(HudCacheRuntime.NO_ELEMENT));
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("depthLiveByElement=NONE:2,HEALTH:2")
                || line.contains("depthLiveByElement=HEALTH:2,NONE:2"), line);
        // The recorder passes the slot snapshotted at group open, which may differ from
        // the window open at close time: attribution follows the snapshot.
        HudCacheRuntime.noteCurrentElement(5, "TEXT");
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false, 3);
        assertEquals(3L, HudCacheRuntime.groupsDepthLiveForElement(3));
        assertEquals(0L, HudCacheRuntime.groupsDepthLiveForElement(5));
    }

    @Test
    void dispatchSurroundDefersTheElementClearUntilTheDispatchEnds() {
        HudCacheRuntime.configure(true, 20);
        // A Post dispatch in flight (q-2580): the element window opened at Pre,
        // the LOWEST Post seat clears it mid-dispatch, and a listener running
        // after that seat in the same dispatch still draws under the element.
        HudCacheRuntime.noteOverlayDispatchBegin();
        HudCacheRuntime.noteCurrentElement(3, "HEALTH");
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveForElement(3));
        assertEquals(0L, HudCacheRuntime.groupsDepthLiveForElement(HudCacheRuntime.NO_ELEMENT));
        // The dispatch returning applies the deferred clear: later groups are NONE.
        HudCacheRuntime.noteOverlayDispatchEnd();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveForElement(HudCacheRuntime.NO_ELEMENT));
        // Nested dispatches (an element Post inside the ALL bracket) apply the
        // clear only when the outermost surround ends.
        HudCacheRuntime.noteOverlayDispatchBegin();
        HudCacheRuntime.noteOverlayDispatchBegin();
        HudCacheRuntime.noteCurrentElement(5, "TEXT");
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteOverlayDispatchEnd();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveForElement(5));
        HudCacheRuntime.noteOverlayDispatchEnd();
        // A leaked surround (cancelled dispatch, throwing listener) is reset
        // at the frame boundary instead of deferring clears forever.
        HudCacheRuntime.noteOverlayDispatchBegin();
        HudCacheRuntime.noteCurrentElement(3, "HEALTH");
        HudCacheRuntime.resetOverlayDispatch();
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false);
        assertEquals(2L, HudCacheRuntime.groupsDepthLiveForElement(HudCacheRuntime.NO_ELEMENT));
    }

    @Test
    void depthLiveNoneGroupsAreSplitByCallSiteTag() {
        HudCacheRuntime.configure(true, 20);
        // HEAD_MAIN: no element window has opened yet this frame, no redirect, no screen.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, HudCacheRuntime.currentSiteTag(false, false));
        // MID_MAIN: an element window opened and closed before this group opened.
        HudCacheRuntime.noteCurrentElement(3, "HEALTH");
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, HudCacheRuntime.currentSiteTag(false, false));
        // A second clear with no window open is the frame-head clear: HEAD again,
        // now under redirect + screen.
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, HudCacheRuntime.currentSiteTag(true, true));
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveNoneForSite(0));
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveNoneForSite(1));
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveNoneForSite(6));
        // Element-attributed and captured-route groups never enter the NONE site split.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false, 3,
                HudCacheRuntime.currentSiteTag(false, false));
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, true,
                HudCacheRuntime.NO_ELEMENT, HudCacheRuntime.currentSiteTag(false, false));
        long siteSum = 0L;
        for (int tag = 0; tag < 8; tag++) {
            siteSum += HudCacheRuntime.groupsDepthLiveNoneForSite(tag);
        }
        assertEquals(3L, siteSum);
        assertEquals(siteSum, HudCacheRuntime.groupsDepthLiveForElement(HudCacheRuntime.NO_ELEMENT));
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains(
                "depthLiveNoneBySite=HEAD_MAIN:1,MID_MAIN:1,HEAD_SCREEN_REDIR:1"), line);
    }

    @Test
    void depthLiveNoneGroupsAreSplitByCallerKey() {
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.setCallerCensusForTest(true);
        int site = HudCacheRuntime.currentSiteTag(false, false);
        // (a) a mod HUD hook: an event-bus dispatch frame is on the stack.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, "XaeroMinimap@EVENTBUS");
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, "XaeroMinimap@EVENTBUS");
        // (b) a direct draw inside GuiIngameForge, outside its element loop.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, "GuiIngameForge@FORGE_DIRECT");
        assertEquals(2L, HudCacheRuntime.groupsDepthLiveNoneForCaller("XaeroMinimap@EVENTBUS"));
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveNoneForCaller("GuiIngameForge@FORGE_DIRECT"));
        assertEquals(0L, HudCacheRuntime.groupsDepthLiveNoneForCaller("Missing@DIRECT"));
        // Element-attributed and captured-route groups never enter the NONE caller split.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false, 3, site,
                "XaeroMinimap@EVENTBUS");
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, true,
                HudCacheRuntime.NO_ELEMENT, site, "XaeroMinimap@EVENTBUS");
        assertEquals(2L, HudCacheRuntime.groupsDepthLiveNoneForCaller("XaeroMinimap@EVENTBUS"));
        // A missing snapshot key is filed under UNKNOWN@DIRECT, never dropped.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, null);
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveNoneForCaller("UNKNOWN@DIRECT"));
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains(
                "depthLiveNoneByCaller=XaeroMinimap@EVENTBUS:2,GuiIngameForge@FORGE_DIRECT:1"
                        + ",UNKNOWN@DIRECT:1"), line);
    }

    @Test
    void callerCensusIsOptInAndDefaultPathBuildsNoKey() {
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.setCallerCensusForTest(false);
        int site = HudCacheRuntime.currentSiteTag(false, false);
        // Cache on, gui section open, no element window: the caller census' eligible seat.
        String key = HudCacheRuntime.currentCallerKey(true, HudCacheRuntime.NO_ELEMENT);
        assertEquals("UNKNOWN@DIRECT", key);
        ThreadMXBean mx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();
        int rounds = 100_000;
        int drifted = 0;
        long before = mx.getThreadAllocatedBytes(tid);
        for (int i = 0; i < rounds; i++) {
            if (HudCacheRuntime.currentCallerKey(true, HudCacheRuntime.NO_ELEMENT) != key) {
                drifted++;
            }
        }
        long allocated = mx.getThreadAllocatedBytes(tid) - before;
        assertEquals(0, drifted, "the default caller key must stay the stable constant");
        assertTrue(allocated < rounds,
                "the default caller key must not walk the stack or allocate, allocated " + allocated);
        // Recording the stable key is gated too: the site split advances, the caller split does not.
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, key);
        assertEquals(1L, HudCacheRuntime.groupsDepthLiveNoneForSite(site));
        assertEquals(0L, HudCacheRuntime.groupsDepthLiveNoneForCaller(key));
        assertTrue(HudCacheRuntime.hudCacheLine().contains("depthLiveNoneByCaller= groupsMask="));
    }

    @Test
    void armedCallerCensusSnapshotsStackAndRecordsCallerBreakdown() {
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.setCallerCensusForTest(true);
        String key = HudCacheRuntime.currentCallerKey(true, HudCacheRuntime.NO_ELEMENT);
        assertEquals("HudCacheRuntimeContractTest@DIRECT", key);
        int site = HudCacheRuntime.currentSiteTag(false, false);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, key);
        HudCacheRuntime.noteGuiGroupClass(HudGroupClass.Category.DEPTH, false,
                HudCacheRuntime.NO_ELEMENT, site, key);
        assertEquals(2L, HudCacheRuntime.groupsDepthLiveNoneForCaller(key));
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("depthLiveNoneByCaller=" + key + ":2"), line);
        // The disabled-cache seat still returns null without walking while the census is armed.
        HudCacheRuntime.configure(false, 20);
        assertNull(HudCacheRuntime.currentCallerKey(true, HudCacheRuntime.NO_ELEMENT));
    }

    @Test
    void callerKeyClassifiesStackContext() {
        StackTraceElement[] eventBusStack = {
                new StackTraceElement("org.soutalab.facet.vulkan.Lane2ImmediateRecorder",
                        "open", "Lane2ImmediateRecorder.java", 1),
                new StackTraceElement("com.example.ModHud", "draw", "ModHud.java", 2),
                new StackTraceElement("net.minecraftforge.fml.common.eventhandler.EventBus",
                        "post", "EventBus.java", 3),
                new StackTraceElement("net.minecraftforge.client.GuiIngameForge",
                        "post", "GuiIngameForge.java", 4)};
        assertEquals("ModHud@EVENTBUS_OVERLAY", HudCacheRuntime.callerKeyForStack(eventBusStack));
        // A bus dispatch that never passes through the overlay funnel (here a
        // tick-style caller side) is the OTHER phase: this split is what the
        // next census leg reads to place the MiniMapOverlayHandler seat
        // (q-2575; the Post(ALL) seat itself never runs live).
        StackTraceElement[] otherBusStack = {
                new StackTraceElement("org.soutalab.facet.vulkan.Lane2ImmediateRecorder",
                        "open", "Lane2ImmediateRecorder.java", 1),
                new StackTraceElement("com.example.ModHud", "draw", "ModHud.java", 2),
                new StackTraceElement("net.minecraftforge.fml.common.eventhandler.EventBus",
                        "post", "EventBus.java", 3),
                new StackTraceElement("net.minecraftforge.fml.common.FMLCommonHandler",
                        "onRenderTickStart", "FMLCommonHandler.java", 4)};
        assertEquals("ModHud@EVENTBUS_OTHER", HudCacheRuntime.callerKeyForStack(otherBusStack));
        StackTraceElement[] forgeDirectStack = {
                new StackTraceElement("org.soutalab.facet.vulkan.Lane2ImmediateRecorder",
                        "open", "Lane2ImmediateRecorder.java", 1),
                new StackTraceElement("net.minecraftforge.client.GuiIngameForge",
                        "func_175180_a", "GuiIngameForge.java", 2)};
        assertEquals("GuiIngameForge@FORGE_DIRECT",
                HudCacheRuntime.callerKeyForStack(forgeDirectStack));
        StackTraceElement[] directStack = {
                new StackTraceElement("com.example.PlainDraw", "draw", "PlainDraw.java", 1)};
        assertEquals("PlainDraw@DIRECT", HudCacheRuntime.callerKeyForStack(directStack));
    }

    @Test
    void callerKeyNamesTheEventListenerPastTheProductionPlumbing() {
        // The production stack shape (GuiIngameForge posts Post(type); a mod
        // listener draws through the vanilla pipeline into the recorder funnel):
        // the first non-infrastructure frame is always VulkanBackendAdapter,
        // which named the whole 63,521-group NONE population of the 2026-12-24
        // census leg and no listener at all. The key must name the listener
        // entry on the caller side of the bus dispatch instead.
        StackTraceElement[] productionStack = {
                new StackTraceElement("org.soutalab.facet.vulkan.Lane2ImmediateRecorder",
                        "submitImmediateBatch", "Lane2ImmediateRecorder.java", 1),
                new StackTraceElement("org.soutalab.facet.vulkan.VulkanBackendAdapter",
                        "submitImmediateBatch", "VulkanBackendAdapter.java", 2),
                new StackTraceElement("org.soutalab.facet.forge.mixin.core.WorldVertexBufferUploaderMixin",
                        "upload", "WorldVertexBufferUploaderMixin.java", 3),
                new StackTraceElement("net.minecraft.client.renderer.Tessellator",
                        "func_78381_a", "Tessellator.java", 4),
                new StackTraceElement("net.minecraft.client.renderer.BufferBuilder",
                        "func_181668_a", "BufferBuilder.java", 5),
                new StackTraceElement("com.example.ModHudOverlay", "drawBar", "ModHudOverlay.java", 6),
                new StackTraceElement("com.example.ModHudOverlay", "onOverlayPost", "ModHudOverlay.java", 7),
                new StackTraceElement("net.minecraftforge.fml.common.eventhandler.ASMEventHandler_1_ModHudOverlay_onOverlayPost_RenderGameOverlayEvent_Post",
                        "invoke", "ASMEventHandler.java", 8),
                new StackTraceElement("net.minecraftforge.fml.common.eventhandler.EventBus",
                        "post", "EventBus.java", 9),
                new StackTraceElement("net.minecraftforge.client.GuiIngameForge",
                        "post", "GuiIngameForge.java", 10)};
        assertEquals("ModHudOverlay@EVENTBUS_OVERLAY", HudCacheRuntime.callerKeyForStack(productionStack));
        // A bus stack whose caller side is plumbing only keeps the coarse key.
        StackTraceElement[] plumbingOnlyStack = {
                new StackTraceElement("org.soutalab.facet.vulkan.Lane2ImmediateRecorder",
                        "submitImmediateBatch", "Lane2ImmediateRecorder.java", 1),
                new StackTraceElement("org.soutalab.facet.vulkan.VulkanBackendAdapter",
                        "submitImmediateBatch", "VulkanBackendAdapter.java", 2),
                new StackTraceElement("net.minecraftforge.fml.common.eventhandler.EventBus",
                        "post", "EventBus.java", 3)};
        assertEquals("VulkanBackendAdapter@EVENTBUS_OTHER",
                HudCacheRuntime.callerKeyForStack(plumbingOnlyStack));
    }

    @Test
    void callerKeyIsOnlySnapshottedForGroupsTheCensusFiles() {
        // The recorder asks at every group open, world groups included, and the cache is on by
        // default: a stack walk there allocated about a third of the client thread's garbage in a
        // scene with burning mobs. Groups outside the gui section or already named by an element
        // window are skipped without a walk even when the caller census is armed.
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.setCallerCensusForTest(false);
        assertNotNull(HudCacheRuntime.currentCallerKey(true, HudCacheRuntime.NO_ELEMENT));
        int named = 0;
        for (int i = 0; i < 20_000; i++) {
            assertNull(HudCacheRuntime.currentCallerKey(false, HudCacheRuntime.NO_ELEMENT));
            assertNull(HudCacheRuntime.currentCallerKey(true, named));
        }

        ThreadMXBean mx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();
        int rounds = 100_000;
        int keys = 0;
        long before = mx.getThreadAllocatedBytes(tid);
        for (int i = 0; i < rounds; i++) {
            if (HudCacheRuntime.currentCallerKey(false, HudCacheRuntime.NO_ELEMENT) != null) {
                keys++;
            }
            if (HudCacheRuntime.currentCallerKey(true, named) != null) {
                keys++;
            }
        }
        long allocated = mx.getThreadAllocatedBytes(tid) - before;
        assertEquals(0, keys);
        assertTrue(allocated < rounds, "a skipped caller key must not walk the stack, allocated " + allocated);
    }

    @Test
    void perGroupClassCounterIsExactAndDoesNotAllocate() {
        // The recorder calls noteGuiGroupClass once per gui group, every frame. The counts are
        // cumulative, so they leave the Long.valueOf cache (-128..127) within a few frames; past that
        // point a boxed counter allocates one Long per group. This drives every category far past
        // 127 first, then measures. Counting is gated on enabled, so enable first.
        HudCacheRuntime.configure(true, 20);
        HudGroupClass.Category[] categories = HudGroupClass.Category.values();
        int warm = 20_000;
        for (int i = 0; i < warm; i++) {
            HudCacheRuntime.noteGuiGroupClass(categories[i % categories.length]);
        }

        ThreadMXBean mx = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().threadId();
        int rounds = 100_000;
        long before = mx.getThreadAllocatedBytes(tid);
        for (int i = 0; i < rounds; i++) {
            HudCacheRuntime.noteGuiGroupClass(categories[i % categories.length]);
        }
        long allocated = mx.getThreadAllocatedBytes(tid) - before;

        // Exact state: every call is classified, each category got its round-robin share, and the
        // cacheable total is the OVER + REPLACE shares.
        int total = warm + rounds;
        assertEquals(total, HudCacheRuntime.groupsClassified());
        long cacheable = 0L;
        for (int c = 0; c < categories.length; c++) {
            long expected = warm / categories.length + (c < warm % categories.length ? 1 : 0)
                    + rounds / categories.length + (c < rounds % categories.length ? 1 : 0);
            assertEquals(expected, HudCacheRuntime.groupsInClass(categories[c]), categories[c].name());
            if (categories[c].cacheable()) {
                cacheable += expected;
            }
        }
        assertEquals(cacheable, HudCacheRuntime.groupsCacheable());
        assertTrue(HudCacheRuntime.hudCacheLine().contains(
                " groupsOver=" + HudCacheRuntime.groupsInClass(HudGroupClass.Category.OVER) + " "));

        // A null category is classified but lands in no class, and reads back as 0.
        HudCacheRuntime.noteGuiGroupClass(null);
        assertEquals(total + 1L, HudCacheRuntime.groupsClassified());
        assertEquals(0L, HudCacheRuntime.groupsInClass(null));

        // A boxed EnumMap merge allocates a 16-byte Long per call here (1.6 MB over the rounds);
        // the bound leaves room for JIT/TLAB noise only.
        assertTrue(allocated < 64 * 1024,
                "noteGuiGroupClass allocated " + allocated + " bytes over " + rounds + " calls");
    }

    @Test
    void captureWindowCensusCountsSuppressedFlips() {
        // Item 18 (q-1134): the leg reads captureFlipSuppressed to prove the back-face guard
        // fired; a zero there with a displaced hotbar moves the seat elsewhere.
        HudCacheRuntime.noteCaptureWindow(true);
        HudCacheRuntime.noteCaptureWindow(false);
        HudCacheRuntime.noteCaptureWindow(true);
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("captureWindows=3"), line);
        assertTrue(line.contains("captureFlipSuppressed=2"), line);
    }

    @Test
    void elementDecisionCountersAndHotbarStateAreExactAndReset() {
        HudCacheRuntime.noteLiveElementDraw();
        HudCacheRuntime.noteLiveElementDraw();
        HudCacheRuntime.noteCachedElementCapture();
        HudCacheRuntime.noteCachedElementSkip();
        HudCacheRuntime.noteCachedElementSkip();
        HudCacheRuntime.noteCachedElementSkip();
        HudCacheRuntime.noteGatedElementSkip();
        HudCacheRuntime.noteHotbarTransitionSkip();
        HudCacheRuntime.notePostAllSkipped();
        HudCacheRuntime.notePostAllCaptured();
        HudCacheRuntime.notePostAllLiveDraw();
        HudCacheRuntime.noteHotbarLiveState(true, Boolean.FALSE);

        assertEquals(2L, HudCacheRuntime.liveElementDraws());
        assertEquals(1L, HudCacheRuntime.cachedElementCaptures());
        assertEquals(3L, HudCacheRuntime.cachedElementSkips());
        assertEquals(1L, HudCacheRuntime.gatedElementSkips());
        assertEquals(1L, HudCacheRuntime.hotbarTransitionSkips());
        assertEquals(1L, HudCacheRuntime.postAllSkipped());
        assertEquals(1L, HudCacheRuntime.postAllCaptured());
        assertEquals(1L, HudCacheRuntime.postAllLiveDraws());
        assertTrue(HudCacheRuntime.hotbarLiveAnimated());
        assertEquals(Boolean.FALSE, HudCacheRuntime.hotbarTransitionPending());
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("liveElementDraws=2"), line);
        // No element window was open, so both live draws attribute to NONE (#3410).
        assertEquals(2L, HudCacheRuntime.liveDrawsForElement(HudCacheRuntime.NO_ELEMENT));
        assertTrue(line.contains("liveDrawsByElement=NONE:2@"), line);
        assertTrue(line.contains("cachedElementCaptures=1"), line);
        assertTrue(line.contains("cachedElementSkips=3"), line);
        assertTrue(line.contains("gatedElementSkips=1"), line);
        assertTrue(line.contains("hotbarTransitionSkips=1"), line);
        assertTrue(line.contains("postAllLiveDraws=1"), line);
        assertTrue(line.contains("hotbarLiveAnimated=true"), line);
        assertTrue(line.contains("hotbarTransitionPending=false"), line);

        HudCacheRuntime.resetForTest();
        assertEquals(0L, HudCacheRuntime.liveElementDraws());
        assertEquals(0L, HudCacheRuntime.liveDrawsForElement(HudCacheRuntime.NO_ELEMENT));
        assertEquals(0L, HudCacheRuntime.cachedElementCaptures());
        assertEquals(0L, HudCacheRuntime.cachedElementSkips());
        assertEquals(0L, HudCacheRuntime.gatedElementSkips());
        assertEquals(0L, HudCacheRuntime.hotbarTransitionSkips());
        assertEquals(0L, HudCacheRuntime.postAllSkipped());
        assertEquals(0L, HudCacheRuntime.postAllCaptured());
        assertEquals(0L, HudCacheRuntime.postAllLiveDraws());
        assertFalse(HudCacheRuntime.hotbarLiveAnimated());
        assertNull(HudCacheRuntime.hotbarTransitionPending());
        assertTrue(HudCacheRuntime.hudCacheLine().contains("hotbarTransitionPending=none"));
    }

    @Test
    void liveDrawCensusAttributesToTheOpenElementWindow() {
        // #3410 slice 1: the forge controller publishes the element window before the
        // live/capture decision, so a live draw notes under that element, not NONE.
        HudCacheRuntime.noteCurrentElement(3, "HOTBAR");
        HudCacheRuntime.noteLiveElementDraw();
        HudCacheRuntime.noteLiveElementDraw();
        HudCacheRuntime.clearCurrentElement();
        HudCacheRuntime.noteLiveElementDraw();
        assertEquals(3L, HudCacheRuntime.liveElementDraws());
        assertEquals(2L, HudCacheRuntime.liveDrawsForElement(3));
        assertEquals(1L, HudCacheRuntime.liveDrawsForElement(HudCacheRuntime.NO_ELEMENT));
        String line = HudCacheRuntime.hudCacheLine();
        assertTrue(line.contains("liveDrawsByElement=HOTBAR:2@"), line);
        assertTrue(line.contains(",NONE:1@"), line);
    }

    @Test
    void refreshDuringACycleDoesNotQueueAnotherCycleBehindIt() {
        // leg1071b: refresh re-pending mid-cycle restarted capture the frame after each flip,
        // so no HIT frame ever opened. The in-flight cycle is the fresh capture.
        HudScheduler scheduler = new HudScheduler(1_000L, 10_000_000L, 1);
        assertNotNull(scheduler.beginFrame(4, null));
        scheduler.requestRefresh();
        scheduler.completePass(4_000L);
        assertEquals(1L, scheduler.cyclesCompleted());
        assertNull(scheduler.beginFrame(4, null),
                "the frame after a completed cycle is a HIT frame, not a queued recapture");
        scheduler.requestRefresh();
        assertNotNull(scheduler.beginFrame(4, null),
                "a refresh with no cycle in flight still starts one at the next frame");
    }

    @Test
    void compositeGateStaysClosedUntilTheRecorderSeatExists() {
        assertFalse(HudCacheRuntime.compositeWired(),
                "no composite seat registered yet; compositeWired must be false");
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "the skip gate must stay closed without a bound composite seat");
    }

    /** Device-free slab + image backing so contract tests can exercise allocated targets and composite seats. */
    private static HudCacheTarget allocatedFakeTarget(int width, int height) {
        TransientAttachmentSlab slab = new TransientAttachmentSlab(new TransientAttachmentSlab.Backing() {
            private long next = 0x1000L;
            @Override public long allocate(long bytes) { long h = next; next += 0x1000L; return h; }
            @Override public void free(long handle) {}
        });
        HudCacheTarget.Backing backing = new HudCacheTarget.Backing() {
            private long next = 1L;
            @Override public long createImage(int f, int w, int h, boolean d) { return next++; }
            @Override public long createView(long img, int f, boolean d) { return 1000L + img; }
            @Override public void destroyView(long v) {}
            @Override public void destroyImage(long img) {}
            @Override public long memorySize(long img) { return (long) width * height * 4L; }
            @Override public int memoryAlignment(long img) { return 256; }
            @Override public void bindImage(long img, long mem, long off) {}
        };
        HudCacheTarget target = new HudCacheTarget(backing, slab, 44, 130);
        target.allocate(width, height, 44, 130);
        return target;
    }

    /** Recording slab backing: counts the segments freed when the slab closes. */
    private static final class RecordingSlabBacking implements TransientAttachmentSlab.Backing {
        final List<Long> frees = new ArrayList<>();
        private long next = 0x1000L;

        @Override
        public long allocate(long bytes) {
            long handle = this.next;
            this.next += 0x1000L;
            return handle;
        }

        @Override
        public void free(long handle) {
            this.frees.add(handle);
        }
    }

    /** Recording image backing: tracks destroys and can hold releases retired until the GPU is done. */
    private static final class RecordingTargetBacking implements HudCacheTarget.Backing {
        final List<String> calls = new ArrayList<>();
        List<Runnable> retired;
        private long next = 1L;
        private int lastWidth;
        private int lastHeight;

        @Override
        public long createImage(int format, int width, int height, boolean depth) {
            this.lastWidth = width;
            this.lastHeight = height;
            return this.next++;
        }

        @Override
        public long createView(long image, int format, boolean depth) {
            return 1000L + image;
        }

        @Override
        public void destroyView(long view) {
            this.calls.add("destroyView");
        }

        @Override
        public void destroyImage(long image) {
            this.calls.add("destroyImage");
        }

        @Override
        public long memorySize(long image) {
            return (long) this.lastWidth * this.lastHeight * 4L;
        }

        @Override
        public int memoryAlignment(long image) {
            return 256;
        }

        @Override
        public void bindImage(long image, long memory, long offset) {
        }

        @Override
        public void retire(Runnable release) {
            if (this.retired == null) {
                release.run();
            } else {
                this.retired.add(release);
            }
        }
    }

    private static HudCacheTarget recordingTarget(RecordingSlabBacking slabBacking,
                                                   RecordingTargetBacking backing,
                                                   TransientAttachmentSlab[] slabOut) {
        TransientAttachmentSlab slab = new TransientAttachmentSlab(slabBacking);
        slabOut[0] = slab;
        HudCacheTarget target = new HudCacheTarget(backing, slab, 44, 130);
        assertTrue(target.allocate(854, 480, 44, 130));
        return target;
    }

    private static final class RecordingCompositeSeat implements HudCacheRuntime.CompositeSeat {
        final List<Boolean> redirects = new ArrayList<>();
        final List<Integer> compositedFaces = new ArrayList<>();

        @Override
        public void setHudCacheRedirect(boolean active) {
            this.redirects.add(active);
        }

        @Override
        public void compositeHudCacheFront(HudCacheTarget target, int frontFace) {
            this.compositedFaces.add(frontFace);
        }
    }

    @Test
    void unwiredCompositeNeverOpensElementSkipEvenWhenPresentable() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        HudCacheRuntime.configure(true, 20);

        // Complete one full cycle so a front face is allocated and presentable.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable(), "front face is complete and allocated");

        // Next frame is a HIT frame (no cycle due), yet no composite seat is registered.
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertFalse(HudCacheRuntime.compositeWired());
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "(i) element skip must NEVER open when composite seat is unwired");
    }

    @Test
    void elementSkipOpensOnlyWhenCompositeWiredPresentableAndHitFrame() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        assertTrue(HudCacheRuntime.compositeWired());
        HudCacheRuntime.configure(true, 20);

        // Frame 1: MISS frame (first cycle) -> not presentable yet, skip closed, redirect works.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.rebuilding());
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "cannot skip on a MISS frame or before first cycle completes");
        assertTrue(HudCacheRuntime.consumeBackFaceClear(), "first pass of rebuild frame clears back face");
        assertFalse(HudCacheRuntime.consumeBackFaceClear(), "subsequent pass in same frame loads back face");
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(List.of(true, false), seat.redirects,
                "redirect turns on for cached elements and flushes off before cycle flip");
        assertEquals(1, seat.compositedFaces.size());
        assertEquals(HudCacheRuntime.snapshot().frontFace(), seat.compositedFaces.get(0));

        // Frame 2: HIT frame (no invalidation/refresh) -> presentable + wired + not rebuilding => skip opens!
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertFalse(HudCacheRuntime.rebuilding());
        assertTrue(HudCacheRuntime.presentable());
        assertTrue(HudCacheRuntime.canSkipCachedElements(),
                "(ii) element skip opens on a HIT frame when composite is wired and front face is presentable");
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(2, seat.compositedFaces.size());

        // Frame 3: Invalidate -> MISS frame again => skip closes so elements rebuild into back face.
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.rebuilding());
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "skip must close on a MISS frame so cached elements redraw into back face");

        // Unregistering the seat closes compositeWired and skip immediately.
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.unregisterCompositeSeat(seat);
        assertFalse(HudCacheRuntime.compositeWired());
        assertFalse(HudCacheRuntime.canSkipCachedElements());
    }

    @Test
    void frontFaceDoesNotSwapBeforeMultiPassCycleCompletes() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 1_500_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);

        // Complete an initial 1-pass cycle so frontFace is valid, known, and non-empty.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.consumeBackFaceClear(), "initial cycle writes a non-empty face");
        HudCacheRuntime.onFrameEnd(4_000L);
        int stableFront = HudCacheRuntime.snapshot().frontFace();
        int rebuildBack = HudCacheRuntime.backFace();
        assertTrue(HudCacheRuntime.presentable());

        // Start a multi-pass cycle (2000 groups against 1.5ms budget -> 2 passes).
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.VANILLA);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000));
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.onFrameEnd(9_000L);
        HudCacheRuntime.compositeFrontIfReady();

        // After pass 1 of 2: frontFace MUST NOT have flipped to the half-built back face.
        assertEquals(stableFront, HudCacheRuntime.snapshot().frontFace(),
                "(iii) front face must not swap before the cycle's final pass completes");
        assertEquals(List.of(stableFront), seat.compositedFaces,
                "composite must present the previous complete front face, never the half-built back face");

        // Pass 2 of 2 completes -> now frontFace flips to rebuildBack and composite presents it.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000));
        HudCacheRuntime.setRedirectToBackFace(true);
        assertTrue(HudCacheRuntime.consumeBackFaceClear());
        HudCacheRuntime.onFrameEnd(9_000L);
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(rebuildBack, HudCacheRuntime.snapshot().frontFace());
        assertEquals(List.of(stableFront, rebuildBack), seat.compositedFaces);
    }

    @Test
    void reallocatingTheTargetClosesPresentableUntilAFreshCycleCompletes() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);

        // Complete one cycle into the already-allocated fake: the front face is presentable,
        // the next frame is a HIT frame, and the composite presents it.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.consumeBackFaceClear(), "initial cycle writes a non-empty face");
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.canSkipCachedElements());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size());

        // Re-allocating the shape and formats already held is a no-op: the same faces stand,
        // so the completed front face stays presentable.
        target.allocate(854, 480, 44, 130);
        assertTrue(HudCacheRuntime.presentable(),
                "same-shape allocate must not invalidate the completed front face");

        // A resize replaces both faces with undefined images. The scheduler still counts the
        // completed cycle and the target stands allocated, but there is no front face to
        // present: presentable and the skip gate close and the composite is a no-op. The
        // realloc is driven directly on the target here (ensureTarget needs a live context),
        // so the generation gate is what has to catch it.
        target.allocate(1280, 720, 44, 130);
        assertTrue(target.allocated());
        assertFalse(HudCacheRuntime.presentable(),
                "a resized target holds undefined faces, not the completed front face");
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "element skip must close until a fresh cycle completes at the new size");
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size(),
                "composite must not present the undefined resized faces");

        // A fresh cycle into the resized faces restores presentation.
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertNotNull(HudCacheRuntime.onFrameHead(1280, 720, 4));
        assertTrue(HudCacheRuntime.consumeBackFaceClear(), "fresh cycle writes a non-empty face");
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        assertNull(HudCacheRuntime.onFrameHead(1280, 720, 4));
        assertTrue(HudCacheRuntime.canSkipCachedElements());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(2, seat.compositedFaces.size());

        // A format change at the same size reallocates just the same, and closes it again
        // until the next fresh cycle completes.
        target.allocate(1280, 720, 50, 130);
        assertFalse(HudCacheRuntime.presentable(),
                "a format change replaces the faces just as a resize does");
        assertFalse(HudCacheRuntime.canSkipCachedElements());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(2, seat.compositedFaces.size());
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertNotNull(HudCacheRuntime.onFrameHead(1280, 720, 4));
        assertTrue(HudCacheRuntime.consumeBackFaceClear(), "fresh cycle writes a non-empty face");
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(3, seat.compositedFaces.size());
    }

    @Test
    void disabledRuntimeNeverRedirectsOrCompositesEvenWhenWired() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        // Leave useHudCache=false (default).

        assertNull(HudCacheRuntime.onFrameHead(854, 480, 12));
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.setRedirectToBackFace(false);
        HudCacheRuntime.onFrameEnd(5_000L);
        HudCacheRuntime.compositeFrontIfReady();

        assertFalse(HudCacheRuntime.rebuilding());
        assertFalse(HudCacheRuntime.canSkipCachedElements());
        assertTrue(seat.redirects.isEmpty(), "(iv) OFF must never trigger target redirect");
        assertTrue(seat.compositedFaces.isEmpty(), "(iv) OFF must never trigger composite");
        assertEquals(0L, HudCacheRuntime.compositesRecorded());
        assertEquals(0L, HudCacheRuntime.redirectTransitions());
    }

    @Test
    void failedCaptureKeepsTheLastCompleteHudUntilRetry() {
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), allocatedFakeTarget(854, 480));
        HudCacheRuntime.registerCompositeSeat(new RecordingCompositeSeat());
        HudCacheRuntime.configure(true, 20);
        var pass = new HudCacheRuntime.BackFacePass();
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedirectToBackFace(true);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        HudCacheRuntime.onFrameEnd(4_000L);
        int front = HudCacheRuntime.snapshot().frontFace();
        HudCacheRuntime.requestRefresh();
        for (boolean partial : new boolean[]{false, true}) {
            assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
            HudCacheRuntime.setRedirectToBackFace(true);
            HudCacheRuntime.noteRedirectedDraw();
            if (partial) {
                assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
                assertFalse(HudCacheRuntime.acquireBackFacePass(854, 480, 99, 130, pass));
            }
            HudCacheRuntime.onFrameEnd(4_000L);
            assertEquals(front, HudCacheRuntime.snapshot().frontFace());
            assertTrue(HudCacheRuntime.presentable());
        }
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedirectToBackFace(true);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear);
        HudCacheRuntime.onFrameEnd(4_000L);
        assertNotEquals(front, HudCacheRuntime.snapshot().frontFace());
    }

    @Test
    void emptyHudReplacesTheLastHudInsteadOfKeepingItOnScreen() {
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), allocatedFakeTarget(854, 480));
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);
        var pass = new HudCacheRuntime.BackFacePass();

        // F3 is open: its text is captured and composited.
        captureHud(pass, true);
        assertEquals(1, seat.compositedFaces.size());

        // F3 closes and nothing else is captured (creative mode with an animated hotbar item).
        HudCacheRuntime.requestRefresh();
        captureHud(pass, false);
        assertEquals(1, seat.compositedFaces.size(), "the old HUD must not be composited again");
        assertTrue(HudCacheRuntime.presentable());
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4), "an empty HUD is complete and needs no retry");
        assertTrue(HudCacheRuntime.canSkipCachedElements());
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size());

        // Something is drawn again: the face is cleared first, then composited.
        HudCacheRuntime.requestRefresh();
        captureHud(pass, true);
        assertTrue(pass.needsClear);
        assertEquals(2, seat.compositedFaces.size());
    }

    @Test
    void cycleWithoutRedirectNeverCompositesTheStaleFace() {
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), allocatedFakeTarget(854, 480));
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);
        var pass = new HudCacheRuntime.BackFacePass();

        // Complete one non-empty cycle so both faces hold old data.
        captureHud(pass, true);
        assertEquals(1L, HudCacheRuntime.snapshot().cyclesCompleted());
        assertEquals(1, seat.compositedFaces.size());

        // Next cycle: no cached element enters redirect (all live-excluded/POST_ALL, or no event),
        // so no capture window opens and the back face holds the face from two cycles ago.
        HudCacheRuntime.requestRefresh();
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertEquals(2L, HudCacheRuntime.snapshot().cyclesCompleted(), "an empty cycle still completes");
        assertTrue(HudCacheRuntime.presentable());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size(),
                "an unwritten face must not composite the stale HUD over live drawing");

        // The following cycle writes and presents a new face.
        HudCacheRuntime.requestRefresh();
        captureHud(pass, true);
        assertTrue(pass.needsClear, "the next cycle's clear is owed again");
        assertEquals(3L, HudCacheRuntime.snapshot().cyclesCompleted());
        assertEquals(2, seat.compositedFaces.size());
        assertEquals(HudCacheRuntime.snapshot().frontFace(), seat.compositedFaces.get(1));
    }

    @Test
    void redirectedCycleWithoutAcquireIsStillPresentedAsEmpty() {
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), allocatedFakeTarget(854, 480));
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);
        var pass = new HudCacheRuntime.BackFacePass();

        captureHud(pass, true);
        assertEquals(1, seat.compositedFaces.size());

        // Redirect switched on for cached elements, but no capture window ever opens: the
        // one-shot clear is never consumed and the back face is unwritten.
        HudCacheRuntime.requestRefresh();
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.onFrameEnd(4_000L);
        assertEquals(2L, HudCacheRuntime.snapshot().cyclesCompleted());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size(),
                "a redirected cycle that never acquired the back face must not composite");

        // The next cycle acquires, clears, and composites a fresh face.
        HudCacheRuntime.requestRefresh();
        captureHud(pass, true);
        assertTrue(pass.needsClear);
        assertEquals(2, seat.compositedFaces.size());
        assertEquals(HudCacheRuntime.snapshot().frontFace(), seat.compositedFaces.get(1));
    }

    @Test
    void multiPassCycleWithNoCaptureWindowPresentsAsEmpty() {
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 1_500_000L, 4), allocatedFakeTarget(854, 480));
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);
        var pass = new HudCacheRuntime.BackFacePass();

        // Non-empty two-pass cycle: each pass captures part of the HUD.
        HudPassPartition.Range first = headPass(0L);
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.noteRedirectedDraw();
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear);
        endPass(first);
        HudPassPartition.Range second = headPass(1500L);
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.noteRedirectedDraw();
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertFalse(pass.needsClear, "later pass loads the earlier pass's capture");
        endPass(second);
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size());

        // Next two-pass cycle opens no capture window in either pass: the clear carries to the
        // flip unconsumed, so the flipped face must present as empty.
        HudCacheRuntime.requestRefresh();
        endPass(headPass(0L));
        endPass(headPass(1500L));
        assertEquals(2L, HudCacheRuntime.snapshot().cyclesCompleted());
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size(),
                "a multi-pass cycle with no capture window must not composite the stale face");

        // A cycle whose first capture window opens on pass 1 clears and presents a fresh face.
        HudCacheRuntime.requestRefresh();
        endPass(headPass(0L));
        HudPassPartition.Range latePass = headPass(1500L);
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.noteRedirectedDraw();
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear, "the clear owed by pass 0 must carry to the first window");
        endPass(latePass);
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(2, seat.compositedFaces.size());
        assertEquals(HudCacheRuntime.snapshot().frontFace(), seat.compositedFaces.get(1));
    }

    @Test
    void drawOutsideTheRedirectDoesNotMakeAnEmptyHudAFailedCapture() {
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), allocatedFakeTarget(854, 480));
        HudCacheRuntime.registerCompositeSeat(new RecordingCompositeSeat());
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedirectToBackFace(true);
        HudCacheRuntime.setRedirectToBackFace(false);
        HudCacheRuntime.noteRedirectedDraw();
        HudCacheRuntime.onFrameEnd(4_000L);
        assertEquals(1L, HudCacheRuntime.snapshot().cyclesCompleted());
        assertEquals(0L, HudCacheRuntime.snapshot().cyclesAbandoned());
    }

    private static void captureHud(HudCacheRuntime.BackFacePass pass, boolean draws) {
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedirectToBackFace(true);
        if (draws) {
            HudCacheRuntime.noteRedirectedDraw();
            assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        }
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.compositeFrontIfReady();
    }

    @Test
    void acquireBackFacePassConsolidatesLookupAndOneShotClear() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        HudCacheRuntime.BackFacePass pass = new HudCacheRuntime.BackFacePass();

        // Disabled -> fails cleanly.
        assertFalse(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertNull(pass.target);
        assertFalse(pass.needsClear);

        // Enabled + rebuild frame -> mismatched format/size fails WITHOUT consuming clear flag.
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertFalse(HudCacheRuntime.acquireBackFacePass(854, 480, 99, 130, pass));
        assertFalse(HudCacheRuntime.acquireBackFacePass(640, 480, 44, 130, pass));

        // Matching shape/format -> succeeds and consumes the one-shot clear on first call only.
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertEquals(target, pass.target);
        assertEquals(HudCacheRuntime.backFace(), pass.backFace);
        assertTrue(pass.needsClear, "first back-face pass of rebuild frame must request clear");

        // Second pass in the same rebuild frame -> succeeds with needsClear=false.
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertEquals(target, pass.target);
        assertFalse(pass.needsClear, "subsequent back-face pass in same frame must load, not clear");
    }

    /** Binds a fake target and enables the runtime; 2000 groups at 1us against the 1.5ms
     *  budget partition into two passes, so pass 0 is [0,1500) and pass 1 is [1500,2000). */
    private static HudCacheTarget bindMultiPassRuntime() {
        HudCacheRuntime.resetForTest();
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        HudCacheRuntime.configure(true, 20);
        return target;
    }

    private static HudPassPartition.Range headPass(long expectedStart) {
        HudPassPartition.Range range = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(range);
        assertEquals(expectedStart, range.startInclusive());
        return range;
    }

    private static void endPass(HudPassPartition.Range range) {
        // File exactly the fallback cost per group so the partition stays two-pass.
        HudCacheRuntime.onFrameEnd(range.size() * 1_000L);
    }

    @Test
    void backFaceClearCarriesPastPassZeroFrameWithNoCaptureWindow() {
        bindMultiPassRuntime();
        HudCacheRuntime.BackFacePass pass = new HudCacheRuntime.BackFacePass();

        // Pass-0 frame opens no capture window at all (every early slot live-excluded
        // or absent, e.g. creative mode with a glinting hotbar): nothing acquires.
        endPass(headPass(0L));

        // The cycle's first capture window opens on pass 1: it must still clear the
        // back face, or the flip presents two-cycles-ago ghosts of the elements this
        // cycle never redrew.
        HudPassPartition.Range second = headPass(1500L);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear,
                "clear owed by pass 0 must carry to the cycle's first capture window");
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertFalse(pass.needsClear, "the carried clear is still consumed exactly once");
        endPass(second);
    }

    @Test
    void backFaceClearEndsWithTheCycleWhenNoPassCaptures() {
        bindMultiPassRuntime();
        HudCacheRuntime.BackFacePass pass = new HudCacheRuntime.BackFacePass();

        // No capture window in the whole cycle: the flip ends the clear's life, so a
        // stray acquire after the flip must not clear the (new) back face.
        endPass(headPass(0L));
        endPass(headPass(1500L));
        assertEquals(1L, HudCacheRuntime.snapshot().cyclesCompleted());
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertFalse(pass.needsClear, "an unconsumed clear must not outlive its cycle");

        // The next cycle re-arms it at its own pass 0.
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        HudPassPartition.Range range = headPass(0L);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear);
        endPass(range);
    }

    @Test
    void backFaceClearDroppedOnStructuralAbandonAndRearmedNextCycle() {
        bindMultiPassRuntime();
        HudCacheRuntime.BackFacePass pass = new HudCacheRuntime.BackFacePass();

        endPass(headPass(0L));
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertFalse(pass.needsClear, "abandoning the cycle drops its owed clear");

        HudPassPartition.Range range = headPass(0L);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear, "the fresh cycle re-arms the clear at pass 0");
        endPass(range);
    }

    @Test
    void backFaceClearRearmedAfterDisable() {
        HudCacheTarget target = bindMultiPassRuntime();
        HudCacheRuntime.BackFacePass pass = new HudCacheRuntime.BackFacePass();

        // Disable releases the faces and drops the owed clear; re-enabling starts a
        // cycle whose first capture clears the freshly allocated back face.
        endPass(headPass(0L));
        HudCacheRuntime.configure(false, 20);
        assertFalse(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        HudCacheRuntime.configure(true, 20);
        target.allocate(854, 480, 44, 130);
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        HudPassPartition.Range afterEnable = headPass(0L);
        assertTrue(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass));
        assertTrue(pass.needsClear, "first capture after re-enable must clear");
        endPass(afterEnable);
    }

    @Test
    void compositeSeatChangeInvalidatesAndClosesPresentable() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);

        // Complete one wired cycle: the front face is presentable and skippable.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.canSkipCachedElements());

        // Unregistering the seat drops the front face: nothing may present or skip
        // behind a composite that no longer exists, and a fresh cycle is owed.
        HudCacheRuntime.unregisterCompositeSeat(seat);
        assertFalse(HudCacheRuntime.presentable(),
                "seat unregister must close presentable");
        assertFalse(HudCacheRuntime.canSkipCachedElements());
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "seat unregister must invalidate so a fresh cycle starts");
        HudCacheRuntime.onFrameEnd(4_000L);
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "a cycle completed unwired must never open element skip");

        // Re-registering (a new backend adapter) must not resurrect the face captured
        // before or during the unwired interval: presentable stays closed until a
        // fresh wired cycle completes.
        RecordingCompositeSeat newSeat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(newSeat);
        assertFalse(HudCacheRuntime.presentable(),
                "seat register must close presentable until a fresh wired cycle completes");
        assertFalse(HudCacheRuntime.canSkipCachedElements());
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "seat register must invalidate so a fresh cycle starts");
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable(),
                "a fresh wired cycle makes the front face presentable again");
    }

    @Test
    void disableDefersReleaseUntilNextFrameHead() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());

        // Disable (settings Apply, between frames): presentation closes at once, but
        // the face images must survive until the next frame head - a deferred
        // composite captured earlier may still replay against them, and submitted
        // GPU work may still read the front face.
        HudCacheRuntime.configure(false, 20);
        assertFalse(HudCacheRuntime.presentable(),
                "disable clears presentable synchronously");
        assertFalse(HudCacheRuntime.canSkipCachedElements());
        HudCacheRuntime.compositeFrontIfReady();
        assertTrue(seat.compositedFaces.isEmpty(),
                "nothing composites after disable, even while the images stand");
        assertTrue(target.allocated(),
                "disable must not destroy the face images synchronously");
        assertEquals(0L, target.releasesMade());

        // The next frame head performs the deferred release exactly once.
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertFalse(target.allocated(), "the frame head releases the deferred images");
        assertEquals(3L, target.releasesMade(), "both faces and the depth claim");
        assertEquals(0L, HudCacheRuntime.snapshot().allocatedBytes());
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertEquals(3L, target.releasesMade(), "the release is one-shot");
    }

    @Test
    void reEnableBeforeFrameHeadCancelsPendingRelease() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        long allocations = target.allocationsMade();

        // Off and back on within one settings Apply (or a save-failure rollback)
        // before any frame head runs: the pending release is cancelled, the images
        // stand, but the face cleared at disable must not present again - only a
        // fresh cycle reopens presentable, into the same allocation.
        HudCacheRuntime.configure(false, 20);
        HudCacheRuntime.configure(true, 20);
        HudCacheRuntime.onFrameHead(854, 480, 4);
        assertTrue(target.allocated(),
                "re-enable before the frame head cancels the pending release");
        assertEquals(0L, target.releasesMade());
        assertEquals(allocations, target.allocationsMade());
        assertFalse(HudCacheRuntime.presentable(),
                "the cancelled release does not resurrect the cleared front face");
        assertFalse(HudCacheRuntime.canSkipCachedElements());

        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable(),
                "a fresh cycle presents again into the retained allocation");
        assertEquals(allocations, target.allocationsMade());
    }

    @Test
    void cancelReleaseMidCycleRestartsFromPassZero() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 1_500_000L, 4), target);
        HudCacheRuntime.registerCompositeSeat(new RecordingCompositeSeat());
        HudCacheRuntime.configure(true, 20);

        // Multi-pass cycle whose pass 0 opens no capture window, so its back-face
        // clear is never consumed. Filing each pass at 1 ms for its 1000 groups
        // keeps the measured cost (and the 2-pass partition) stable.
        HudPassPartition.Range first = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(first);
        assertEquals(0, first.startInclusive());
        HudCacheRuntime.onFrameEnd(1_000_000L);

        // Disable and re-enable between pass frames, with no frame head between
        // them: the pending release is cancelled and the allocation retained, so
        // no realloc invalidates the scheduler. The cycle must still restart -
        // resuming at pass 1 would capture over the back face's stale contents
        // with the pass-0 clear dropped at disable, and present the ghost.
        HudCacheRuntime.configure(false, 20);
        HudCacheRuntime.configure(true, 20);
        HudPassPartition.Range restarted = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(restarted);
        assertEquals(0, restarted.startInclusive(),
                "cancel-release must restart the cycle at pass 0, not resume mid-cycle");
        assertTrue(HudCacheRuntime.consumeBackFaceClear(),
                "the restarted pass 0 re-arms the back-face clear");
        assertTrue(target.allocated(), "the release stays cancelled");
        assertEquals(0L, target.releasesMade());
        HudCacheRuntime.onFrameEnd(1_000_000L);

        // Run the restarted cycle out (its pass count follows the measured cost):
        // it must complete and present into the retained allocation.
        for (int frames = 0; !HudCacheRuntime.presentable() && frames < 4; frames++) {
            assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 2000),
                    "the restarted cycle keeps filing passes until it flips");
            HudCacheRuntime.onFrameEnd(1_000_000L);
        }
        assertTrue(HudCacheRuntime.presentable(),
                "the restarted cycle presents into the retained allocation");
    }

    @Test
    void unbindReleasesTargetImagesAndClosesItsSlab() {
        RecordingSlabBacking slabBacking = new RecordingSlabBacking();
        RecordingTargetBacking images = new RecordingTargetBacking();
        TransientAttachmentSlab[] slab = new TransientAttachmentSlab[1];
        HudCacheTarget target = recordingTarget(slabBacking, images, slab);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        assertEquals(target, HudCacheRuntime.target());

        HudCacheRuntime.unbind();

        assertNull(HudCacheRuntime.target(), "unbind must drop the target reference");
        assertFalse(HudCacheRuntime.snapshot().bound());
        assertFalse(HudCacheRuntime.presentable());
        assertEquals(0L, HudCacheRuntime.snapshot().allocatedBytes());
        assertFalse(target.allocated(), "the target's images must be released");
        assertEquals(3L, target.releasesMade());
        assertEquals(6, images.calls.size(),
                "both face views/images and the depth view/image are destroyed");
        assertEquals(1, slabBacking.frees.size(), "the slab's segment must be closed");
        assertEquals(0L, slab[0].allocatedBytes());
        assertEquals(0, slab[0].liveAllocations());

        HudCacheRuntime.unbind();
        assertEquals(6, images.calls.size(), "a second unbind is a no-op");
        assertEquals(1, slabBacking.frees.size(), "the slab is closed once");
    }

    @Test
    void rebindWithNoContextReleasesThePriorTargetAndClearsSchedulerState() {
        RecordingSlabBacking slabBacking = new RecordingSlabBacking();
        RecordingTargetBacking images = new RecordingTargetBacking();
        TransientAttachmentSlab[] slab = new TransientAttachmentSlab[1];
        HudCacheTarget target = recordingTarget(slabBacking, images, slab);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        HudCacheRuntime.configure(true, 20);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.snapshot().cyclesCompleted() >= 1L);

        HudCacheRuntime.bind(null);

        assertNull(HudCacheRuntime.target(), "binding no context releases the prior target");
        assertFalse(HudCacheRuntime.snapshot().bound());
        assertEquals(0L, HudCacheRuntime.snapshot().cyclesCompleted(), "scheduler state is cleared");
        assertEquals(0L, HudCacheRuntime.snapshot().allocatedBytes());
        assertEquals(6, images.calls.size());
        assertEquals(1, slabBacking.frees.size());

        HudCacheRuntime.bind(null);
        assertEquals(1, slabBacking.frees.size(), "rebinding null is idempotent");
    }

    @Test
    void targetCloseDefersSlabFreeBehindItsRetiredImages() {
        RecordingSlabBacking slabBacking = new RecordingSlabBacking();
        RecordingTargetBacking images = new RecordingTargetBacking();
        images.retired = new ArrayList<>();
        TransientAttachmentSlab[] slab = new TransientAttachmentSlab[1];
        HudCacheTarget target = recordingTarget(slabBacking, images, slab);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);

        HudCacheRuntime.unbind();

        assertEquals(0, images.calls.size(), "image destruction stays retired until the GPU is done");
        assertTrue(slabBacking.frees.isEmpty(),
                "slab memory must not be freed while its image destroys are still queued");
        assertEquals(1, images.retired.size());
        images.retired.forEach(Runnable::run);
        assertEquals(6, images.calls.size());
        assertEquals(1, slabBacking.frees.size());
        assertEquals(0, slab[0].liveAllocations());
    }

    @Test
    void backendDeleteSettledUnbindsHudCacheBeforeDeviceTeardown() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java"));
        int settled = source.indexOf("void facet$deleteSettled() {");
        assertTrue(settled >= 0, "the release sequence is declared");
        int next = source.indexOf("boolean ensureSwapchain()", settled);
        assertTrue(next > settled, "the release sequence has an end");
        String body = source.substring(settled, next);
        int windowExit = body.indexOf("if (this.windowOwned) {");
        int unbind = body.indexOf("HudCacheRuntime.unbind(this.context)");
        int completed = body.indexOf("this.fullyDeleted = true;");
        assertTrue(windowExit >= 0, "the window-owned exit is inside the sequence");
        assertTrue(unbind > windowExit,
                "the full teardown path, past the window-owned return, unbinds the HUD cache");
        assertTrue(completed > unbind,
                "the HUD cache is unbound before the sequence completes and the device goes away");
        assertTrue(body.contains("HudCacheRuntime.unregisterCompositeSeat(this.funnel)"),
                "the composite seat is still unregistered on teardown");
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
        throw new IllegalStateException("cannot locate " + repoRelative
                + " from " + Paths.get("").toAbsolutePath());
    }
}
