package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Perf seat 115 under #1822: {@code cacheFor} runs on every graphics pipeline
 * creation, so the per-device pipeline-cache registry is a primitive
 * {@code Long2LongOpenHashMap} instead of a boxed
 * {@code ConcurrentHashMap<Long, Long>} that allocated a {@code Long} for the
 * device address on every probe. The answers stay exact: an absent device
 * reads {@code 0} ({@code VK_NULL_HANDLE}), a device only ever gets its own
 * cache, re-registration replaces, the conditional unregister removes only
 * the entry naming that cache - including a registered {@code 0} handle,
 * told from an absent entry by presence, not by value - and drop removes
 * whatever the entry names. Fake device addresses are this test's own, so
 * the static registry never leaks into other tests.
 */
class VulkanPipelineCachePrimitiveRegistryContractTest {

    private static long device(int n) {
        return 0xDE71CE100000L + n;
    }

    private static long cache(int n) {
        return 0xCA5E10000000L + n;
    }

    @Test
    void registryTableIsPrimitive() throws Exception {
        Field field = VulkanPipelineCache.class.getDeclaredField("CACHES_BY_DEVICE");
        field.setAccessible(true);
        Object raw = field.get(null);
        assertTrue(raw instanceof Long2LongOpenHashMap,
                "CACHES_BY_DEVICE must be a primitive Long2Long table, was " + raw.getClass());
    }

    @Test
    void absentDeviceReadsNoCacheAndOwnCacheOnly() {
        long mine = device(1);
        long other = device(2);
        try {
            assertEquals(0L, VulkanPipelineCache.cacheFor(mine),
                    "an unregistered device has no cache");
            VulkanPipelineCache.register(mine, cache(1));
            VulkanPipelineCache.register(other, cache(2));
            assertEquals(cache(1), VulkanPipelineCache.cacheFor(mine));
            assertEquals(cache(2), VulkanPipelineCache.cacheFor(other),
                    "a device must never be handed another device's cache");
            VulkanPipelineCache.register(mine, cache(3));
            assertEquals(cache(3), VulkanPipelineCache.cacheFor(mine),
                    "re-registration replaces the previous cache");
        } finally {
            VulkanPipelineCache.drop(mine);
            VulkanPipelineCache.drop(other);
        }
        assertEquals(0L, VulkanPipelineCache.cacheFor(mine),
                "drop removes the entry whatever it names");
    }

    @Test
    void lastRegisteredSlotNeverServesARemovedOrForeignDevice() {
        long mine = device(6);
        long other = device(7);
        try {
            // The slot names the last registration; the other device still
            // answers from the table, never from the slot.
            VulkanPipelineCache.register(mine, cache(6));
            VulkanPipelineCache.register(other, cache(7));
            assertEquals(cache(6), VulkanPipelineCache.cacheFor(mine));
            assertEquals(cache(7), VulkanPipelineCache.cacheFor(other));
            // Dropping the slotted device clears the slot: it reads no
            // cache, and the surviving device is unaffected.
            VulkanPipelineCache.drop(other);
            assertEquals(0L, VulkanPipelineCache.cacheFor(other),
                    "a dropped device is never served from the slot");
            assertEquals(cache(6), VulkanPipelineCache.cacheFor(mine));
            // An unregister naming a different cache removes nothing, slot
            // included; the matching unregister removes the entry for good,
            // so a successor reusing the address starts from no cache.
            VulkanPipelineCache.register(mine, cache(8));
            VulkanPipelineCache.unregister(mine, cache(6));
            assertEquals(cache(8), VulkanPipelineCache.cacheFor(mine),
                    "a non-matching unregister keeps the live entry");
            VulkanPipelineCache.unregister(mine, cache(8));
            assertEquals(0L, VulkanPipelineCache.cacheFor(mine),
                    "a successor reusing the address is not served the dead cache");
            VulkanPipelineCache.register(mine, cache(9));
            assertEquals(cache(9), VulkanPipelineCache.cacheFor(mine));
        } finally {
            VulkanPipelineCache.drop(mine);
            VulkanPipelineCache.drop(other);
        }
    }

    @Test
    void conditionalUnregisterRemovesOnlyTheEntryNamingThatCache() {
        long dev = device(4);
        try {
            VulkanPipelineCache.register(dev, cache(4));
            VulkanPipelineCache.unregister(dev, cache(99));
            assertEquals(cache(4), VulkanPipelineCache.cacheFor(dev),
                    "an unregister naming a different cache must not drop the live entry");
            VulkanPipelineCache.unregister(dev, cache(4));
            assertEquals(0L, VulkanPipelineCache.cacheFor(dev));
        } finally {
            VulkanPipelineCache.drop(dev);
        }
    }

    @Test
    void registeredZeroHandleUnregistersByPresenceNotValue() throws Exception {
        long dev = device(5);
        Field field = VulkanPipelineCache.class.getDeclaredField("CACHES_BY_DEVICE");
        field.setAccessible(true);
        Long2LongOpenHashMap table = (Long2LongOpenHashMap) field.get(null);
        try {
            VulkanPipelineCache.register(dev, 0L);
            synchronized (table) {
                assertTrue(table.containsKey(dev), "a registered 0 handle is a live entry");
            }
            VulkanPipelineCache.unregister(dev, cache(5));
            synchronized (table) {
                assertTrue(table.containsKey(dev),
                        "an unregister naming another cache keeps the 0-handle entry");
            }
            VulkanPipelineCache.unregister(dev, 0L);
            synchronized (table) {
                assertTrue(!table.containsKey(dev),
                        "an unregister naming the 0 handle removes its entry");
            }
        } finally {
            VulkanPipelineCache.drop(dev);
        }
    }
}
