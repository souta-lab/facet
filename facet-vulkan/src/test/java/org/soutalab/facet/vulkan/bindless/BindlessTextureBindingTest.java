package org.soutalab.facet.vulkan.bindless;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class BindlessTextureBindingTest {

    /** One recorded slot write: (slot, imageView, sampler). */
    private static final class Writes implements BindlessTextureBinding.SlotWriter {
        final List<long[]> calls = new ArrayList<long[]>();

        @Override
        public void writeSlot(int slot, long imageView, long sampler) {
            this.calls.add(new long[]{slot, imageView, sampler});
        }
    }

    private static BindlessTextureBinding binding(Writes writes, AtomicLong retireValue) {
        return new BindlessTextureBinding(null, writes, retireValue::get);
    }

    @Test
    void registrationWritesTheSlotAndReturnsTheHandle() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        int handle = binding.onTextureRegistered(7, 111L, 222L);
        assertEquals(0, binding.slotOf(handle));
        assertEquals(handle, binding.handleOf(7));
        assertEquals(1, binding.registeredCount());
        assertEquals(1, writes.calls.size());
        assertEquals(0L, writes.calls.get(0)[0]);
        assertEquals(111L, writes.calls.get(0)[1]);
        assertEquals(222L, writes.calls.get(0)[2]);
    }

    @Test
    void reregistrationRewritesTheSameSlotWithTheNewImage() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        int first = binding.onTextureRegistered(7, 111L, 222L);
        // The mirror's image was replaced (a resize recreates the view): same handle, same
        // slot, new handles written.
        int second = binding.onTextureRegistered(7, 333L, 444L);
        assertEquals(first, second);
        assertEquals(1, binding.registeredCount());
        assertEquals(2, writes.calls.size());
        assertEquals(0L, writes.calls.get(1)[0]);
        assertEquals(333L, writes.calls.get(1)[1]);
        assertEquals(444L, writes.calls.get(1)[2]);
    }

    @Test
    void releaseIsDeferredUntilTheRetireValueCompletes() {
        Writes writes = new Writes();
        AtomicLong retireValue = new AtomicLong(5L);
        BindlessTextureBinding binding = binding(writes, retireValue);
        binding.onTextureRegistered(7, 111L, 222L);
        binding.onTextureReleased(7);
        assertEquals(0, binding.registeredCount());
        assertEquals(1, binding.pendingReleases());
        // The retired slot is not handed out while its frame may still be in flight.
        int other = binding.onTextureRegistered(8, 555L, 666L);
        assertEquals(1, binding.slotOf(other));
        assertEquals(0, binding.advance(4L));
        assertEquals(1, binding.pendingReleases());
        assertEquals(1, binding.advance(5L));
        assertEquals(0, binding.pendingReleases());
        // Only now may a registration reuse slot 0.
        int third = binding.onTextureRegistered(9, 777L, 888L);
        assertEquals(0, binding.slotOf(third));
    }

    @Test
    void registrationWithTheImageNamedWritesTheSameSlotAsWithout() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        // The four-argument form the registry uses (it names the image behind the view for
        // the slot dump instrument) must behave exactly like the three-argument form:
        // same handle, same slot, same descriptor write.
        int handle = binding.onTextureRegistered(7, 111L, 222L, 999L);
        assertEquals(0, binding.slotOf(handle));
        assertEquals(handle, binding.handleOf(7));
        assertEquals(1, writes.calls.size());
        assertEquals(0L, writes.calls.get(0)[0]);
        assertEquals(111L, writes.calls.get(0)[1]);
        assertEquals(222L, writes.calls.get(0)[2]);
        int again = binding.onTextureRegistered(7, 333L, 444L, 1000L);
        assertEquals(handle, again);
        assertEquals(2, writes.calls.size());
        assertEquals(333L, writes.calls.get(1)[1]);
        assertEquals(444L, writes.calls.get(1)[2]);
    }

    @Test
    void slotDumpBookkeepingStaysEmptyWhileTheInstrumentIsDisabled() {
        // The test JVM never sets -Dfacet.debug.bindlessSlotDump, so the instrument is
        // disabled here: registrations must leave no bookkeeping behind, which is what
        // keeps the production path exactly as it was before the instrument existed.
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        int handle = binding.onTextureRegistered(7, 111L, 222L, 999L);
        int slot = binding.slotOf(handle);
        assertEquals(0L, binding.writtenImageAt(slot));
        assertEquals(0L, binding.writtenViewAt(slot));
        assertEquals(0L, binding.writtenSamplerAt(slot));
        assertEquals(-1, binding.writtenGlIdAt(slot));
        assertEquals(0, binding.slotJournal().size());
        binding.onTextureReleased(7);
        assertEquals(0, binding.slotJournal().size());
    }

    @Test
    void registrationWithAReleasedViewIsRefusedAndCounted() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        // Row X8: a mirror whose view was already released must not be written into the
        // descriptor array - the slot would name a destroyed handle and a draw sampling it
        // faults the device. The name stays unregistered, so its draws take the per-texture
        // fallback exactly as for a full table.
        int refused = binding.onTextureRegistered(7, 0L, 222L);
        assertEquals(BindlessTextureTable.INVALID_HANDLE, refused);
        assertEquals(BindlessTextureTable.INVALID_HANDLE, binding.handleOf(7));
        assertEquals(0, binding.registeredCount());
        assertEquals(0, writes.calls.size());
        assertEquals(1, binding.deadRegistrations());
    }

    @Test
    void registrationWithAReleasedSamplerIsRefusedAndCounted() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        int refused = binding.onTextureRegistered(7, 111L, 0L, 999L);
        assertEquals(BindlessTextureTable.INVALID_HANDLE, refused);
        assertEquals(0, binding.registeredCount());
        assertEquals(0, writes.calls.size());
        assertEquals(1, binding.deadRegistrations());
    }

    @Test
    void aRefusedRewriteLeavesTheStandingSlotUntouched() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        int handle = binding.onTextureRegistered(7, 111L, 222L);
        // The mirror's replacement image was released before the rewrite arrived: the slot
        // keeps the standing handles and the standing handle is the answer.
        int again = binding.onTextureRegistered(7, 0L, 0L);
        assertEquals(handle, again);
        assertEquals(1, binding.registeredCount());
        assertEquals(1, writes.calls.size());
        assertEquals(111L, writes.calls.get(0)[1]);
        assertEquals(222L, writes.calls.get(0)[2]);
        assertEquals(1, binding.deadRegistrations());
        // A later live rewrite still lands on the same slot.
        int third = binding.onTextureRegistered(7, 333L, 444L);
        assertEquals(handle, third);
        assertEquals(2, writes.calls.size());
        assertEquals(333L, writes.calls.get(1)[1]);
    }

    @Test
    void registrationWithANegativeNameIsRefusedAndCounted() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        // A negative name's slot could never resolve (the table's free-slot sentinel is
        // -1), so registering it used to reach the descriptor array as writeSlot(-1, ...)
        // and throw, with the slot left consumed. It is refused like the dead/overflow
        // registrations instead: nothing written, no slot consumed, counted separately.
        assertEquals(BindlessTextureTable.INVALID_HANDLE,
                binding.onTextureRegistered(-1, 111L, 222L));
        assertEquals(BindlessTextureTable.INVALID_HANDLE,
                binding.onTextureRegistered(-5, 111L, 222L, 999L));
        assertEquals(BindlessTextureTable.INVALID_HANDLE, binding.handleOf(-1));
        assertEquals(0, binding.registeredCount());
        assertEquals(0, writes.calls.size());
        assertEquals(2, binding.invalidRegistrations());
        assertEquals(0, binding.deadRegistrations());
        assertEquals(0, binding.overflowRegistrations());
        // A later valid registration still takes slot 0.
        int handle = binding.onTextureRegistered(7, 111L, 222L);
        assertEquals(0, binding.slotOf(handle));
        assertEquals(1, writes.calls.size());
        assertEquals(0L, writes.calls.get(0)[0]);
    }

    @Test
    void aFullTableRefusesAndCountsTheOverflow() {
        Writes writes = new Writes();
        BindlessTextureBinding binding = binding(writes, new AtomicLong(0L));
        for (int glId = 1; glId <= BindlessTextureTable.CAPACITY; glId++) {
            binding.onTextureRegistered(glId, glId, glId);
        }
        assertEquals(BindlessTextureTable.CAPACITY, binding.registeredCount());
        int refused = binding.onTextureRegistered(99999, 1L, 1L);
        assertEquals(BindlessTextureTable.INVALID_HANDLE, refused);
        assertEquals(1, binding.overflowRegistrations());
        // An existing registration still rewrites fine on a full table.
        binding.onTextureRegistered(1, 42L, 43L);
        assertEquals(1, binding.overflowRegistrations());
    }
}
