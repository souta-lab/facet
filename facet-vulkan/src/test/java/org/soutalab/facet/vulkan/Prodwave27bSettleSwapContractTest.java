package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.pack.Lane2CaptureSession;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for prodwave27b candidate 9, executed against the real
 * {@code FrameCoordinator.settleCapture}: the held-entry queue is detached by
 * swapping it with the drained spare list instead of allocating a copy per
 * capture settle, the settled list is drained before the method returns so it
 * can serve as the next spare, and entries added by settle callbacks land in
 * the spare-turned-live queue, as they landed in the cleared queue under the
 * copy form. List identity is the assertion: a copy would fail it.
 */
class Prodwave27bSettleSwapContractTest {

    private static FrameCoordinator coordinator(List<FrameCoordinator.HeldEntry> live,
                                                List<FrameCoordinator.HeldEntry> spare,
                                                long frameId) throws Exception {
        FrameCoordinator coordinator = TestInstances.allocate(FrameCoordinator.class);
        set(coordinator, "heldEntries", live);
        set(coordinator, "heldEntriesSpare", spare);
        set(coordinator, "captureSession", new Lane2CaptureSession(frameId));
        set(coordinator, "reports", new BackendDiagnostics());
        return coordinator;
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static FrameCoordinator.HeldEntry entry(FrameCoordinator.HeldKind kind,
                                                    List<String> calls, String name) {
        return new FrameCoordinator.HeldEntry() {
            @Override
            public FrameCoordinator.HeldKind kind() {
                return kind;
            }

            @Override
            public void onPackSuccess() {
                calls.add(name + ":success");
            }

            @Override
            public void onPackFailure() {
                calls.add(name + ":failure");
            }
        };
    }

    @Test
    void settleCaptureSwapsHeldQueueInsteadOfCopying() throws Exception {
        List<String> calls = new ArrayList<>();
        List<FrameCoordinator.HeldEntry> live = new ArrayList<>();
        List<FrameCoordinator.HeldEntry> spare = new ArrayList<>();
        FrameCoordinator coordinator = coordinator(live, spare, 7L);
        live.add(entry(FrameCoordinator.HeldKind.CLEAR, calls, "clear"));
        // A settle callback that holds new work: it must land in the
        // spare-turned-live queue and survive the settle's drain.
        FrameCoordinator.HeldEntry late = entry(FrameCoordinator.HeldKind.LANE3, calls, "late");
        live.add(new FrameCoordinator.HeldEntry() {
            @Override
            public FrameCoordinator.HeldKind kind() {
                return FrameCoordinator.HeldKind.LANE1;
            }

            @Override
            public void onPackSuccess() {
                calls.add("lane1:success");
                coordinator.holdEntry(late);
            }

            @Override
            public void onPackFailure() {
                calls.add("lane1:failure");
            }
        });

        coordinator.settleCapture(7L, true);

        assertEquals(List.of("clear:success", "lane1:success"), calls,
                "every held entry settles exactly once, in hold order");
        assertSame(spare, get(coordinator, "heldEntries"),
                "the spare list itself becomes the live queue - swapped, not copied");
        assertSame(live, get(coordinator, "heldEntriesSpare"),
                "the settled list itself becomes the next spare");
        assertTrue(live.isEmpty(), "the settled list is drained before settleCapture returns");
        assertEquals(List.of(late), spare,
                "entries held by settle callbacks land in the spare-turned-live queue");
        assertNull(get(coordinator, "captureSession"), "the session is closed and detached");
        assertEquals(1L, coordinator.lane2CapturesSettledSuccess());
        assertEquals(1L, coordinator.heldClearsDropped());
        assertEquals(1L, coordinator.heldLane1Dropped());
    }

    @Test
    void theNextSettleSwapsTheSameTwoListsBack() throws Exception {
        List<String> calls = new ArrayList<>();
        List<FrameCoordinator.HeldEntry> live = new ArrayList<>();
        List<FrameCoordinator.HeldEntry> spare = new ArrayList<>();
        FrameCoordinator coordinator = coordinator(live, spare, 1L);
        live.add(entry(FrameCoordinator.HeldKind.LANE2, calls, "first"));
        coordinator.settleCapture(1L, false);
        assertEquals(List.of("first:failure"), calls);
        assertEquals(1L, coordinator.heldEntriesReplayed());

        // Second capture on the swapped lists: no new queue is allocated.
        set(coordinator, "captureSession", new Lane2CaptureSession(2L));
        coordinator.holdEntry(entry(FrameCoordinator.HeldKind.CLEAR, calls, "second"));
        coordinator.settleCapture(2L, true);
        assertEquals(List.of("first:failure", "second:success"), calls);
        assertSame(live, get(coordinator, "heldEntries"),
                "the two lists alternate; settle allocates no queue copy");
        assertSame(spare, get(coordinator, "heldEntriesSpare"));
        assertTrue(spare.isEmpty(), "the second settled list is drained for the next swap");
    }

    @Test
    void aMismatchedSettleLeavesBothListsUntouched() throws Exception {
        List<String> calls = new ArrayList<>();
        List<FrameCoordinator.HeldEntry> live = new ArrayList<>();
        List<FrameCoordinator.HeldEntry> spare = new ArrayList<>();
        FrameCoordinator coordinator = coordinator(live, spare, 9L);
        live.add(entry(FrameCoordinator.HeldKind.CLEAR, calls, "held"));
        coordinator.settleCapture(8L, true);
        assertTrue(calls.isEmpty(), "a settle naming another frame runs no callbacks");
        assertSame(live, get(coordinator, "heldEntries"));
        assertSame(spare, get(coordinator, "heldEntriesSpare"));
        assertEquals(1, live.size(), "the held queue is not detached by a refused settle");
    }
}
