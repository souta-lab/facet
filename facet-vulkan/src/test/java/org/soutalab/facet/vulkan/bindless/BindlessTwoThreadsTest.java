package org.soutalab.facet.vulkan.bindless;

import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The game thread and the frame worker both look textures up, and a lookup that finds a new filter moves the name to
 * its other slot. Two moves at once used to leave a name on a slot already being retired, and every later lookup of
 * that name then failed with index -1.
 */
class BindlessTwoThreadsTest {

    private static final int ROUNDS = 40_000;
    private static final int NAMES = 3;

    @Test
    void aNameKeepsALiveSlotWhileTwoThreadsFlipItsFilter() throws Exception {
        AtomicLong clock = new AtomicLong();
        BindlessTextureBinding binding = new BindlessTextureBinding(null, (slot, view, sampler) -> assertTrue(slot >= 0),
                clock::get);
        CyclicBarrier start = new CyclicBarrier(2);
        ExecutorService threads = Executors.newFixedThreadPool(2);
        try {
            Future<?> game = threads.submit(() -> flip(binding, clock, start, 0));
            Future<?> worker = threads.submit(() -> flip(binding, clock, start, 1));
            game.get(60, TimeUnit.SECONDS);
            worker.get(60, TimeUnit.SECONDS);
        } finally {
            threads.shutdownNow();
        }

        for (int name = 1; name <= NAMES; name++) {
            int handle = binding.onTextureRegistered(name, 100L + name, 7L);
            assertTrue(binding.slotOf(handle) >= 0, "name " + name + " has no live slot");
        }
        assertEquals(NAMES, binding.registeredCount());
        binding.advance(Long.MAX_VALUE);
        assertEquals(0, binding.pendingReleases());
    }

    private static Void flip(BindlessTextureBinding binding, AtomicLong clock, CyclicBarrier start, int offset)
            throws Exception {
        start.await();
        for (int round = 0; round < ROUNDS; round++) {
            int name = 1 + round % NAMES;
            // Two filters that alternate, and now and then a third that retires the spare slot.
            long sampler = round % 7 == 0 ? 3L : 1L + (round + offset & 1);
            binding.onTextureRegistered(name, 100L + name, sampler);
            if (round % 50 == 0) {
                binding.onTextureReleased(name);
            }
            if (round % 16 == 0) {
                binding.advance(clock.getAndIncrement());
            }
        }
        return null;
    }
}
