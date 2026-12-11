package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The D11-a candidate E contracts: the named-timestamp slot discipline (a span opened
 * inside another span takes its own slot at begin, so both names survive the readback
 * and no ghost slot inflates the unavailable count - the K3 census defect), and the
 * frame budget's terrain GPU column definition (exactly the three Lane 1 main-layer
 * passes, 1:1 with the {@code FACET_PASS_GPU} sum). The recording seats themselves
 * (the top/bottom-of-pipe writes into a live command buffer, and the cull/HiZ seats
 * filing S1_cull_lightgrid / S3_hiz with no outer lane1_barriers nest) need a live
 * frame and are structural, documented here per AGENTS.md; the slot accounting at
 * begin/close and the name predicate are executed below.
 */
class TimestampSlotDisciplineContractTest {

    private static Lane2ImmediateRecorder recorderWithFrame() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        FrameCoordinator frame = TestInstances.allocate(FrameCoordinator.class);
        Field field = Lane2ImmediateRecorder.class.getDeclaredField("frame");
        field.setAccessible(true);
        field.set(recorder, frame);
        return recorder;
    }

    @Test
    void namedSlotIsTakenAtBeginNotAtClose() throws Exception {
        Lane2ImmediateRecorder recorder = recorderWithFrame();

        // No usable pool: begin refuses and consumes no slot, close of the
        // refused slot is a no-op that advances nothing.
        recorder.timestampSlots = 3;
        assertEquals(-1, recorder.facet$beginNamedPassTimestamp());
        assertEquals(3, recorder.timestampSlots,
                "a refused begin takes no slot");
        recorder.facet$closeNamedPassTimestamp(-1, "lane1_solid");
        assertEquals(3, recorder.timestampSlots,
                "the close must not advance the count (that was the ghost-slot half of the defect)");

        // Pool usable but the buffer is not recording: begin still refuses
        // without consuming a slot, so a nested span can never share or
        // skip one; the attempt is counted on the closed counter.
        recorder.frame.timestampPool = 42L;
        recorder.frame.timestampsUsable = true;
        assertEquals(-1, recorder.facet$beginNamedPassTimestamp());
        assertEquals(3, recorder.timestampSlots,
                "the begin takes its slot only when it writes, never peeking one for a later close");
        assertEquals(1L, recorder.tsClosedBeginAttempts);

        // A close that finds the buffer ended discards the pair
        // unregistered and likewise advances no count.
        recorder.facet$closeNamedPassTimestamp(3, "S1_cull_lightgrid");
        assertEquals(3, recorder.timestampSlots,
                "a discarded close consumes no slot");
        assertEquals(1L, recorder.tsClosedCloseAttempts);

        // The slot space is bounded: at the window base, begin refuses
        // even before the recording check.
        recorder.timestampSlots = Lane2ImmediateRecorder.WINDOW_SLOT_BASE;
        assertEquals(-1, recorder.facet$beginNamedPassTimestamp());
        assertEquals(Lane2ImmediateRecorder.WINDOW_SLOT_BASE, recorder.timestampSlots);
    }

    @Test
    void barrierNestIsGoneFromBothK3Seats() {
        // The cull and HiZ spans file under their own names alone; no
        // outer lane1_barriers nest counts toward anything.
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("lane1_barriers"),
                "the barrier nest is not a terrain pass");
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("S1_cull_lightgrid"),
                "the cull seat files S1_cull_lightgrid alone");
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("S3_hiz"),
                "the HiZ seat files S3_hiz alone");
    }

    @Test
    void terrainGpuColumnCountsExactlyTheThreeLane1Passes() {
        assertTrue(FrameCoordinator.facet$countsTowardTerrainGpu("lane1_solid"));
        assertTrue(FrameCoordinator.facet$countsTowardTerrainGpu("lane1_cutout"));
        assertTrue(FrameCoordinator.facet$countsTowardTerrainGpu("lane1_translucent"));
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("S1_cull_lightgrid"));
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("S3_hiz"));
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("lane1_barriers"));
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu("shadow"));
        assertFalse(FrameCoordinator.facet$countsTowardTerrainGpu(null));
    }
}
