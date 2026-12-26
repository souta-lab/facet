package org.soutalab.facet.vulkan.bindless;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Parked-handle transitions ({@code resume} / {@code detachParked}) must refuse a handle that
 * does not name a parked slot instead of corrupting the table: detaching a still-resolving
 * handle left its name mapped to a retiring slot that no longer resolves yet kept being handed
 * back by {@code register}, an invalid or stale handle indexed slot -1, a second detach counted
 * one retiring slot twice, and resuming over a name that already resolves orphaned that slot.
 */
class BindlessParkedHandleContractTest {

    @Test
    void detachParkedRefusesLiveInvalidAndStaleHandles() {
        BindlessTextureTable table = new BindlessTextureTable(4);
        int live = table.register(100);
        int stale = table.register(200);
        table.release(200);
        int reused = table.register(300);
        assertEquals(table.slotOf(reused), 1);

        table.detachParked(live);
        table.detachParked(BindlessTextureTable.INVALID_HANDLE);
        table.detachParked(stale);

        // Nothing moved: both names still resolve, nothing is retiring.
        assertEquals(live, table.handleOf(100));
        assertEquals(0, table.slotOf(live));
        assertEquals(reused, table.handleOf(300));
        assertEquals(2, table.size());
        assertEquals(0, table.retiringCount());

        // A genuinely parked slot still detaches, exactly once.
        int parked = table.park(100);
        table.detachParked(parked);
        table.detachParked(parked);
        assertEquals(BindlessTextureTable.INVALID_HANDLE, table.handleOf(100));
        assertEquals(1, table.size());
        assertEquals(1, table.retiringCount());
        assertTrue(table.completeDeferredRelease(parked));
        assertEquals(0, table.retiringCount());
        assertEquals(0, table.slotOf(table.register(100)));
    }

    @Test
    void resumeRefusesInvalidStaleAndResolvingHandles() {
        BindlessTextureTable table = new BindlessTextureTable(4);
        int live = table.register(100);
        int stale = table.register(200);
        table.release(200);
        table.register(300);

        table.resume(BindlessTextureTable.INVALID_HANDLE);
        table.resume(stale);
        table.resume(live);

        // The resolving registration was not counted a second time.
        assertEquals(live, table.handleOf(100));
        assertEquals(2, table.size());

        // A genuinely parked slot still resumes.
        int parked = table.park(100);
        assertEquals(BindlessTextureTable.INVALID_HANDLE, table.handleOf(100));
        assertEquals(1, table.size());
        table.resume(parked);
        assertEquals(parked, table.handleOf(100));
        assertEquals(0, table.slotOf(parked));
        assertEquals(2, table.size());
    }

    @Test
    void resumeRefusesWhenTheNameAlreadyResolvesToAnotherSlot() {
        BindlessTextureTable table = new BindlessTextureTable(4);
        int first = table.register(100);
        int parked = table.park(100);
        int current = table.register(100);
        assertEquals(1, table.slotOf(current));

        // Resuming the parked slot here would orphan the current registration.
        table.resume(parked);
        assertEquals(current, table.handleOf(100));
        assertEquals(1, table.slotOf(current));
        assertEquals(0, table.slotOf(parked));
        assertEquals(1, table.size());

        // The parked slot is still parked, so it can still be retired normally.
        BindlessDeferredReleaseQueue queue = new BindlessDeferredReleaseQueue();
        queue.deferParked(table, parked, 10L);
        queue.deferParked(table, current, 10L);
        assertEquals(1, queue.pending());
        assertEquals(1, table.retiringCount());
        assertEquals(current, table.handleOf(100));
        assertEquals(1, queue.drain(table, 10L, () -> 10L));
        assertEquals(0, table.retiringCount());
        assertEquals(current, table.handleOf(100));
        assertEquals(1, table.size());
        // The freed parked slot is reusable; the current registration is untouched.
        assertEquals(0, table.slotOf(table.register(400)));
        assertEquals(first, parked);
    }
}
