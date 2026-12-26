package org.soutalab.facet.vulkan.hal;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.soutalab.facet.vulkan.TestInstances;
import org.soutalab.facet.vulkan.VulkanContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The game thread and the frame worker share one allocator. Without a lock both could be handed the same 64 KiB page,
 * so one texture or buffer was written over another.
 */
@Timeout(60)
class SlabAllocatorTwoThreadsTest {
    private static final int PAGES_PER_THREAD = 64;
    private static final int ROUNDS = 400;

    @Test
    void twoThreadsNeverHoldTheSamePage() throws Exception {
        SlabAllocator allocator = allocatorWithoutDevice();
        java.util.Set<Long> held = java.util.concurrent.ConcurrentHashMap.newKeySet();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < 2; t++) {
            Thread thread = new Thread(() -> churn(allocator, held, start, failure));
            threads.add(thread);
            thread.start();
        }
        start.countDown();
        for (Thread thread : threads) {
            thread.join();
        }

        assertNull(failure.get(), () -> "sharing the allocator failed: " + failure.get());
        allocator.collectCompleted(Long.MAX_VALUE);
        assertEquals(0L, allocator.usedBytes(), "every page must be back in the pool");
    }

    private static void churn(SlabAllocator allocator, java.util.Set<Long> held, CountDownLatch start,
            AtomicReference<Throwable> failure) {
        try {
            start.await();
            List<SlabAllocator.SlabAllocation> mine = new ArrayList<>();
            for (int round = 0; round < ROUNDS && failure.get() == null; round++) {
                for (int i = 0; i < PAGES_PER_THREAD; i++) {
                    SlabAllocator.SlabAllocation page =
                            allocator.allocate(FixedPagePool.FIXED_PAGE_SIZE_BYTES, 256L, "test");
                    if (!held.add(key(page))) {
                        throw new IllegalStateException("one page was handed to both threads: " + key(page));
                    }
                    mine.add(page);
                }
                for (SlabAllocator.SlabAllocation page : mine) {
                    held.remove(key(page));
                    allocator.release(page, 0L);
                }
                mine.clear();
                allocator.collectCompleted(1L);
            }
        } catch (Throwable error) {
            failure.compareAndSet(null, error);
        }
    }

    private static long key(SlabAllocator.SlabAllocation page) {
        return page.offset();
    }

    /** One slab is enough for the test and is put in place by hand, so no Vulkan device is needed. */
    private static SlabAllocator allocatorWithoutDevice() throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        SlabAllocator allocator = new SlabAllocator(context, "test", 0, SlabAllocator.DEFAULT_SLAB_SIZE, 1, false);
        java.lang.reflect.Field slabs = SlabAllocator.class.getDeclaredField("fixedSlabs");
        slabs.setAccessible(true);
        Class<?> record = Class.forName(SlabAllocator.class.getName() + "$SlabRecord");
        java.lang.reflect.Constructor<?> constructor = record.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        @SuppressWarnings("unchecked")
        List<Object> list = (List<Object>) slabs.get(allocator);
        list.add(constructor.newInstance(0, SlabAllocator.DEFAULT_SLAB_SIZE, false, 1L, 0L));
        return allocator;
    }
}
