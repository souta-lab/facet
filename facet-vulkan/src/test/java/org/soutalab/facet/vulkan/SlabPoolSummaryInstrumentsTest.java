package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BO convergence design §5.1 (2026-11-26): the slab pool summary gains the two readings the
 * convergence measurement turns on - every oversized slab's size next to its count, and the
 * terrain geometry allocator's row (device live slabs and used bytes against the logical
 * ledger's slab count and live bytes, with the host's shared slab buffer count).
 * <p>
 * Issue #451 conversion: the wiring was pinned as source contracts because the device side
 * cannot be built without a GPU. The summary seats themselves need no device, so they are now
 * executed on unconstructed allocator/context instances with only the summary's own seats
 * initialised; the size list's text form remains exercised directly.
 */
class SlabPoolSummaryInstrumentsTest {

    @Test
    void oversizedSlabSizesTextFormatsTheList() {
        assertEquals("[]", VulkanContext.oversizedSlabSizesText(new long[0]));
        assertEquals("[7]", VulkanContext.oversizedSlabSizesText(new long[]{7L}));
        assertEquals("[1,22,333]", VulkanContext.oversizedSlabSizesText(new long[]{1L, 22L, 333L}));
    }

    @Test
    void oversizedSlabSizesReadsEveryHeldSlabsRecordSize() throws Exception {
        org.soutalab.facet.vulkan.hal.SlabAllocator allocator = allocatorWithOversized(111L, 222L);
        assertArrayEquals(new long[]{111L, 222L}, allocator.oversizedSlabSizes(),
                "the sizes come from the held oversized slabs' records, in order");
        assertEquals(2, allocator.oversizedSlabCount());
    }

    @Test
    void poolSummaryAppendsOversizedSizesNextToTheCount() throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        setField(context, "deviceLocalSlabsByType",
                Map.of(3, allocatorWithOversized(111L, 222L)));
        setField(context, "hostVisibleSlabsByType", Map.of());
        setField(context, "deviceLocalImageSlabsByType", Map.of());
        setField(context, "frameTargetImageSlabsByType", Map.of());
        String summary = context.facet$slabPoolSummary();
        assertTrue(summary.contains(",oversizedSlabs=2"),
                "the existing count key is unchanged: " + summary);
        assertTrue(summary.contains(",oversizedSlabSizes=[111,222]"),
                "the sizes key follows the count with the allocator's own held sizes: " + summary);
    }

    @Test
    void poolSummaryAppendsTheRegisteredTerrainEntry() throws Exception {
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        setField(context, "deviceLocalSlabsByType", Map.of());
        setField(context, "hostVisibleSlabsByType", Map.of());
        setField(context, "deviceLocalImageSlabsByType", Map.of());
        setField(context, "frameTargetImageSlabsByType", Map.of());
        assertEquals("slabPools=[]", context.facet$slabPoolSummary(),
                "no terrain entry before the backend registers its source");
        context.facet$setTerrainSlabSummarySource(() -> "terrain(liveSlabs=4)");
        assertEquals("slabPools=[terrain(liveSlabs=4)]", context.facet$slabPoolSummary(),
                "the terrain entry is read from the registered source at summary time");
    }

    /** An allocator holding oversized records of the given sizes, no device behind it. */
    private static org.soutalab.facet.vulkan.hal.SlabAllocator allocatorWithOversized(long... sizes)
            throws Exception {
        org.soutalab.facet.vulkan.hal.SlabAllocator allocator =
                TestInstances.allocate(org.soutalab.facet.vulkan.hal.SlabAllocator.class);
        setField(allocator, "pool", emptyCollections(
                TestInstances.allocate(org.soutalab.facet.vulkan.hal.SlabPool.class)));
        setField(allocator, "fixedPool", emptyCollections(
                TestInstances.allocate(org.soutalab.facet.vulkan.hal.FixedPagePool.class)));
        setField(allocator, "poolSlabs", new ArrayList<>());
        setField(allocator, "fixedSlabs", new ArrayList<>());
        Class<?> recordClass = Class.forName(
                "org.soutalab.facet.vulkan.hal.SlabAllocator$SlabRecord");
        java.lang.reflect.Constructor<?> ctor = recordClass.getDeclaredConstructor(
                int.class, long.class, boolean.class, long.class, long.class);
        ctor.setAccessible(true);
        List<Object> oversized = new ArrayList<>();
        for (int i = 0; i < sizes.length; i++) {
            oversized.add(ctor.newInstance(i, sizes[i], true, 0L, 0L));
        }
        setField(allocator, "oversizedSlabs", oversized);
        Class<?> censusClass = Class.forName(
                "org.soutalab.facet.vulkan.hal.SlabAllocator$SiteCensus");
        java.lang.reflect.Constructor<?> censusCtor = censusClass.getDeclaredConstructor();
        censusCtor.setAccessible(true);
        setField(allocator, "siteCensus", censusCtor.newInstance());
        return allocator;
    }

    /** Initialises every collection/array field of an unconstructed pool to empty. */
    private static Object emptyCollections(Object target) throws Exception {
        for (java.lang.reflect.Field field : target.getClass().getDeclaredFields()) {
            Class<?> type = field.getType();
            Object empty = null;
            if (java.util.List.class.isAssignableFrom(type)) {
                empty = new ArrayList<>();
            } else if (java.util.Set.class.isAssignableFrom(type)) {
                empty = new java.util.HashSet<>();
            } else if (java.util.Map.class.isAssignableFrom(type)) {
                empty = new java.util.HashMap<>();
            } else if (type == long[].class) {
                empty = new long[64];
            } else if (type == int[].class) {
                empty = new int[64];
            }
            if (empty != null) {
                field.setAccessible(true);
                field.set(target, empty);
            }
        }
        return target;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
