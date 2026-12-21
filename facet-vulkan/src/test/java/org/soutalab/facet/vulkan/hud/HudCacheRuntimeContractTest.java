package org.soutalab.facet.vulkan.hud;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
        HudPassPartition.Range first = HudCacheRuntime.onFrameHead(854, 480, 2000);
        assertNotNull(first);
        int frontBefore = HudCacheRuntime.snapshot().frontFace();
        HudCacheRuntime.onFrameEnd(9_000L);
        assertEquals(0L, HudCacheRuntime.snapshot().cyclesCompleted(),
                "a multi-pass cycle must not flip before its last pass");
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
    void refreshHzIsClampedToTheRulingRange() {
        HudCacheRuntime.configure(true, 500);
        assertEquals(60, HudCacheRuntime.snapshot().refreshHz());
        HudCacheRuntime.configure(true, 1);
        assertEquals(10, HudCacheRuntime.snapshot().refreshHz());
    }

    @Test
    void recorderFeedMovesTheHintAndClassCounters() {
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
    void perGroupClassCounterIsExactAndDoesNotAllocate() {
        // The recorder calls noteGuiGroupClass once per gui group, every frame. The counts are
        // cumulative, so they leave the Long.valueOf cache (-128..127) within a few frames; past that
        // point a boxed counter allocates one Long per group. This drives every category far past
        // 127 first, then measures.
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

        // Complete an initial 1-pass cycle so frontFace is valid and known.
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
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

    @Test
    void screenBypassStopsCaptureCompositeAndSkipUntilClosed() {
        HudCacheTarget target = allocatedFakeTarget(854, 480);
        HudCacheRuntime.bindForTest(new HudScheduler(1_000L, 10_000_000L, 4), target);
        RecordingCompositeSeat seat = new RecordingCompositeSeat();
        HudCacheRuntime.registerCompositeSeat(seat);
        HudCacheRuntime.configure(true, 20);

        // Complete one cycle so a front face is presentable, then start a rebuild
        // pass with the redirect on: the state a screen opening interrupts (#2547).
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.onFrameEnd(4_000L);
        assertTrue(HudCacheRuntime.presentable());
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        HudCacheRuntime.setRedirectToBackFace(true);
        assertTrue(HudCacheRuntime.rebuilding());

        // Screen opens: bypass drops the pass and the redirect, and neither the
        // composite nor element skipping may engage behind the screen.
        HudCacheRuntime.onScreenBypass();
        assertFalse(HudCacheRuntime.rebuilding());
        assertEquals(List.of(true, false), seat.redirects,
                "screen bypass must restore main-target recording");
        assertFalse(HudCacheRuntime.canSkipCachedElements(),
                "element skip must stay closed while a screen is open");
        assertNull(HudCacheRuntime.onFrameHead(854, 480, 4),
                "no capture cycle may start while a screen is open");
        HudCacheRuntime.BackFacePass pass = new HudCacheRuntime.BackFacePass();
        assertFalse(HudCacheRuntime.acquireBackFacePass(854, 480, 44, 130, pass),
                "no back-face capture window may open while a screen is open");
        HudCacheRuntime.compositeFrontIfReady();
        assertTrue(seat.compositedFaces.isEmpty(),
                "front face must not composite behind an open screen");
        assertEquals(1L, HudCacheRuntime.screenBypassFrames());

        // Screen closes: the retained front face is still presentable and the
        // structural invalidation starts a fresh capture cycle.
        HudCacheRuntime.noteScreenClosed();
        assertTrue(HudCacheRuntime.presentable(), "front face survives the bypass");
        HudCacheRuntime.invalidate(HudCacheRuntime.Invalidation.STRUCTURAL);
        assertNotNull(HudCacheRuntime.onFrameHead(854, 480, 4));
        assertTrue(HudCacheRuntime.rebuilding());
        HudCacheRuntime.onFrameEnd(4_000L);
        HudCacheRuntime.compositeFrontIfReady();
        assertEquals(1, seat.compositedFaces.size(),
                "composite resumes once the screen has closed");
    }
}
