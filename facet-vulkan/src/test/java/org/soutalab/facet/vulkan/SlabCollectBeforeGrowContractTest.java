package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.hal.FixedPagePool;
import org.soutalab.facet.vulkan.hal.SlabAllocator;
import org.soutalab.facet.vulkan.hal.SlabPool;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Execution contracts for the two halves of collect-before-grow (BO convergence lever 2): the gated drain
 * collects its own releases at its tail, so the ranges it frees re-enter the ledgers in the same frame
 * instead of at the next frame boundary's head-of-drain collect; and the owning allocator wires both
 * ledgers' growth points to the context's slab completed value - the same currency the collect-on-allocate
 * retry uses. A different or weaker currency at the growth point would either stall reuse or, worse,
 * collect ranges the GPU has not finished with. The ledgers' growth-point behaviour itself is covered by
 * {@code SlabCollectBeforeGrowTest}; here the allocator and context are the real objects, driven through
 * the context's own completion currency (the fallback serial: completed is one behind it).
 */
class SlabCollectBeforeGrowContractTest {

    private static final long PAGE = SlabPool.DEFAULT_PAGE_SIZE_BYTES;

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

    /** A device-less context whose slab completed value is {@code serial - 1}. */
    private static VulkanContext context(long serial) throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        set(context, "slabReleaseSerial", serial);
        return context;
    }

    @Test
    void theOrdinaryPoolsGrowthPointCollectsAgainstTheContextsCompletedValue() throws Exception {
        VulkanContext context = context(1L);
        SlabAllocator allocator = new SlabAllocator(context, "contract", 0, 64 * PAGE, 4, false);
        SlabPool pool = (SlabPool) get(allocator, "pool");
        SlabPool.Allocation[] fill = new SlabPool.Allocation[64];
        for (int i = 0; i < fill.length; i++) {
            fill[i] = pool.allocate(PAGE, 1L);
            assertNotNull(fill[i]);
        }
        assertEquals(1, pool.slabCount());
        pool.freeDeferred(fill[0], 5L);
        // The context's completed value (serial - 1) has not passed the release
        // yet: growth proceeds and the release stays pending.
        SlabPool.Allocation grown = pool.allocate(PAGE, 1L);
        assertNotNull(grown);
        assertEquals(2, pool.slabCount(),
                "an uncompleted release is not collected at the growth point");
        assertEquals(1, pool.pendingDeferredCount());
        // Advance the context currency past the release and fill the second
        // slab: the next growth point must collect through the allocator's
        // wiring and reuse the range instead of appending a third slab.
        set(context, "slabReleaseSerial", 11L);
        for (int i = 1; i < 64; i++) {
            assertNotNull(pool.allocate(PAGE, 1L));
        }
        SlabPool.Allocation reused = pool.allocate(PAGE, 1L);
        assertNotNull(reused);
        assertEquals(2, pool.slabCount(),
                "the completed release is collected at the growth point; no slab is appended");
        assertEquals(fill[0].offset(), reused.offset());
        assertEquals(0, pool.pendingDeferredCount());
    }

    @Test
    void theFixedPoolsGrowthPointCollectsAgainstTheContextsCompletedValue() throws Exception {
        long page = FixedPagePool.FIXED_PAGE_SIZE_BYTES;
        VulkanContext context = context(1L);
        SlabAllocator allocator = new SlabAllocator(context, "contract", 0, 4 * page, 4, false);
        FixedPagePool pool = (FixedPagePool) get(allocator, "fixedPool");
        FixedPagePool.Allocation[] fill = new FixedPagePool.Allocation[4];
        for (int i = 0; i < fill.length; i++) {
            fill[i] = pool.allocate(page, 64L);
            assertNotNull(fill[i]);
        }
        assertEquals(1, pool.slabCount());
        pool.freeDeferred(fill[0], 5L);
        set(context, "slabReleaseSerial", 11L);
        FixedPagePool.Allocation reused = pool.allocate(page, 64L);
        assertNotNull(reused);
        assertEquals(1, pool.slabCount(),
                "the fixed pool collects through the same context currency before growing");
        assertEquals(fill[0].offset(), reused.offset());
        assertEquals(0, pool.pendingDeferredCount());
    }

    @Test
    void theGatedDrainCollectsItsOwnReleasesAtItsTail() throws Exception {
        VulkanContext context = context(11L);
        SlabAllocator allocator = new SlabAllocator(context, "contract", 0, 64 * PAGE, 4, false);
        SlabPool pool = (SlabPool) get(allocator, "pool");
        SlabPool.Allocation pooled = pool.allocate(PAGE, 1L);
        assertNotNull(pooled);
        Constructor<SlabAllocator.SlabAllocation> ctor = SlabAllocator.SlabAllocation.class
                .getDeclaredConstructor(SlabAllocator.class,
                        Class.forName("org.soutalab.facet.vulkan.hal.SlabAllocator$SlabRecord"),
                        SlabPool.Allocation.class);
        ctor.setAccessible(true);
        SlabAllocator.SlabAllocation allocation = ctor.newInstance(allocator, null, pooled);

        set(context, "deviceLocalSlabsByType", new HashMap<>(Map.of(0, allocator)));
        set(context, "hostVisibleSlabsByType", new HashMap<>());
        set(context, "deviceLocalImageSlabsByType", new HashMap<>());
        set(context, "frameTargetImageSlabsByType", new HashMap<>());
        set(context, "completedSequenceSource", (LongSupplier) () -> 5L);
        List<VulkanContext.RetiredSlabBuffer> retired = new ArrayList<>(List.of(
                new VulkanContext.RetiredSlabBuffer(0L, allocation, 1L, System.nanoTime())));
        set(context, "retiredSlabBuffers", retired);

        int freed = context.facet$drainRetiredSlabBuffers();

        assertEquals(1, freed, "the gate-passed entry is destroyed by the drain");
        assertTrue(retired.isEmpty());
        assertEquals(0, pool.pendingDeferredCount(),
                "the drain's own release is collected at its tail, not left for the next frame");
        SlabPool.Allocation reused = pool.allocate(PAGE, 1L);
        assertNotNull(reused);
        assertEquals(pooled.offset(), reused.offset(),
                "the freed range re-enters the ledger in the same frame");
        assertTrue(context.facet$slabDrainSummary().contains("gatedFreed=1"),
                context.facet$slabDrainSummary());
    }

    @Test
    void theGatedDrainLeavesUnconfirmedEntriesAlone() throws Exception {
        VulkanContext context = context(11L);
        SlabAllocator allocator = new SlabAllocator(context, "contract", 0, 64 * PAGE, 4, false);
        SlabPool pool = (SlabPool) get(allocator, "pool");
        SlabPool.Allocation pooled = pool.allocate(PAGE, 1L);
        Constructor<SlabAllocator.SlabAllocation> ctor = SlabAllocator.SlabAllocation.class
                .getDeclaredConstructor(SlabAllocator.class,
                        Class.forName("org.soutalab.facet.vulkan.hal.SlabAllocator$SlabRecord"),
                        SlabPool.Allocation.class);
        ctor.setAccessible(true);
        SlabAllocator.SlabAllocation allocation = ctor.newInstance(allocator, null, pooled);
        set(context, "deviceLocalSlabsByType", new HashMap<>(Map.of(0, allocator)));
        set(context, "hostVisibleSlabsByType", new HashMap<>());
        set(context, "deviceLocalImageSlabsByType", new HashMap<>());
        set(context, "frameTargetImageSlabsByType", new HashMap<>());
        set(context, "completedSequenceSource", (LongSupplier) () -> 5L);
        List<VulkanContext.RetiredSlabBuffer> retired = new ArrayList<>(List.of(
                new VulkanContext.RetiredSlabBuffer(0L, allocation, 5L, System.nanoTime())));
        set(context, "retiredSlabBuffers", retired);

        assertEquals(0, context.facet$drainRetiredSlabBuffers(),
                "an entry whose naming submission is unconfirmed is not destroyed");
        assertEquals(1, retired.size());
        assertEquals(0, pool.pendingDeferredCount(), "nothing was released");
    }
}
