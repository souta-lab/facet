package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frame boundary serves the queue before it drops it (G2-21, the branch form of the XA
 * row-8 prescription, chosen by {@code XA-FORM-DECISION-VERDICTS-2026-11-29.md}).
 * <p>
 * The defect this guards against is the one the discrimination and decision legs measured: a
 * group closed inside the screen phase - a fullscreen GUI's composite and its UI, closed for
 * the main target - enters the queue after the frame's last drain opportunity, so the first
 * receiver it ever met was {@code facet$frameBoundary}'s drop, at ~269 batches a frame for
 * the whole map-open interval, and the picture never reached the frame image. The boundary now
 * runs one frame-end drain (the swap-point drain's form) after closing the open group and
 * before the drop, so the bound target's groups are drawn by that drain and only what it
 * cannot draw is dropped, under the drop's existing per-target counting.
 * <p>
 * What this proves and what it does not: it proves the ordering at the recorder level - the
 * boundary reaches the flush holding the queued main group, and the boundary drop, the
 * counter the defect was measured by, takes nothing for it. This harness has no device, so
 * the drain's window cannot open here and the group is consumed by the flush's own failure
 * accounting instead of being recorded into a frame image; that the served groups actually
 * land in the image is the re-proof leg's acceptance, not this test's. The second test proves
 * the drop itself is unchanged: when the drain cannot run (a window already mid-flush), the
 * queued group is still dropped at the same seat, with the same batches-per-target counting
 * as before the serve existed.
 */
class FrameBoundaryServeBeforeDropTest {

    /** The main framebuffer's identity in the measured XA runs. */
    private static final long MAIN_IDENTITY = 0x45144fdfL;

    private static Lane2ImmediateRecorder newBackendForBoundaryTest() throws Exception {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Unsafe unsafe = (Unsafe) theUnsafe.get(null);
        Lane2ImmediateRecorder backend =
                (Lane2ImmediateRecorder) unsafe.allocateInstance(Lane2ImmediateRecorder.class);

        setField(backend, "packCaptureBridge", new Lane2PackCaptureBridge(backend));
        setField(backend, "targetRegistry", new RenderTargetRegistry());
        setField(backend, "immediateStatistics", new ImmediateStatistics());
        setField(backend, "targetStatistics", new TargetStatistics());
        setField(backend, "fontBatch", new FontBatch());
        setField(backend, "immediateGroups", new ArrayList<ImmediateGroup>());
        setField(backend, "reports", new BackendDiagnostics());
        // Unsafe allocation skips the field initializers, so the collections the boundary and
        // the drop touch are installed by hand, as in FlushPendingBeforeGlDrawTest.
        setField(backend, "postAcceptDroppedByFormat", new int[VulkanImmediateFormats.COUNT]);
        setField(backend, "unflushedTargetDroppedByTarget",
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        setField(backend, "unflushedTargetDroppedBatchesByTarget",
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        setField(backend, "batchReuseThisFrame", new HashSet<Long>());
        setField(backend, "batchReuseLastFrame", new HashSet<Long>());
        // The frame state lives on the FrameCoordinator; a bare instance is the menu-frame
        // shape the boundary exists for (no snapshot since the boundary, no arena, not stalled,
        // no command state - which is also why the drain's window cannot open in this harness).
        setField(backend, "frame",
                (FrameCoordinator) unsafe.allocateInstance(FrameCoordinator.class));
        return backend;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = Lane2ImmediateRecorder.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** Queues one already-closed group for the identity bound as main, as the screen phase leaves it. */
    private static ImmediateGroup queueMainGroup(Lane2ImmediateRecorder backend, int batches) {
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        ImmediateGroup queued = ImmediateGroup.obtain(
                null, new float[16], new float[16], VulkanImmediateFormats.ITEM, 7, 11L, null,
                MAIN_IDENTITY);
        queued.batches = batches;
        queued.postClears = null;
        backend.immediateGroups.add(queued);
        return queued;
    }

    @Test
    void boundaryServesQueuedMainGroupBeforeTheDrop() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForBoundaryTest();
        queueMainGroup(backend, 3);

        backend.facet$frameBoundary();

        assertEquals(1L, backend.flushBeforeGlDrawWithGroups,
                "the boundary must run its drain holding the queued group before the drop runs");
        assertEquals(0, backend.targetStatistics.unflushedTargetGroupsDropped(),
                "the boundary drop must take nothing for a group the drain was given first");
        assertTrue(backend.unflushedTargetDroppedByTarget.isEmpty(),
                "no per-target boundary drop may be recorded for the served group");
        assertTrue(backend.immediateGroups.isEmpty(),
                "the served group is consumed by the drain, not left for the drop");
        assertEquals(3L, backend.immediateStatistics.orderingFlushDroppedBatches(),
                "with no device the drain's window cannot open, so the flush's failure accounting "
                        + "is what consumes the group in this harness - the drop never sees it");
    }

    @Test
    void boundaryDropStillTakesWhatTheDrainCannotRunFor() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForBoundaryTest();
        queueMainGroup(backend, 3);
        // A window already mid-flush: the drain's own guard returns without touching the queue,
        // which is the device-less stand-in for every "the drain could not draw this" case.
        backend.immediateWindowBusy = true;

        backend.facet$frameBoundary();

        assertEquals(0L, backend.flushBeforeGlDrawWithGroups,
                "the drain must not claim a group it could not run for");
        assertEquals(3, backend.targetStatistics.unflushedTargetGroupsDropped(),
                "what the drain cannot draw is still dropped at the boundary, counted in batches");
        assertEquals(1, backend.unflushedTargetDroppedByTarget.get(MAIN_IDENTITY),
                "the drop still records the frame against the target that never got its pass");
        assertEquals(3, backend.unflushedTargetDroppedBatchesByTarget.get(MAIN_IDENTITY),
                "the drop still records the batches against that target");
        assertTrue(backend.immediateGroups.isEmpty(),
                "the dropped group leaves the queue at the boundary, as before");
    }

    @Test
    void boundaryWithAnEmptyQueueServesAndDropsNothing() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForBoundaryTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");

        backend.facet$frameBoundary();

        assertEquals(0L, backend.flushBeforeGlDrawWithGroups);
        assertEquals(0, backend.targetStatistics.unflushedTargetGroupsDropped());
        assertTrue(backend.unflushedTargetDroppedByTarget.isEmpty());
    }
}
