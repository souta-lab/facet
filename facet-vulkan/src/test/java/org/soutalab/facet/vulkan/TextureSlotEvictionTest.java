package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The slot-clearing placement in the textured pipeline's eviction, executed
 * against the real {@code descriptorSetFor} cache.
 * <p>
 * The descriptor cache's eviction retires the eldest entry's set into the completion-gated free (audit D2).
 * The single-slot cache in front of the map is consulted before the map, so if the slot's own key ages into
 * the eldest entry and is evicted, a slot left pointing at the retired set hands back a set that has been
 * freed - and, once the pool reallocates it, a set belonging to another texture. The item and block families
 * clear their slots on eviction; these tests drive the textured family through the same sequence: a full
 * cache, a miss, and the eldest entry being the slot's own. The allocation that follows the eviction needs
 * a device and refuses (returns 0) here; the eviction itself is what is judged.
 */
class TextureSlotEvictionTest {

    private static final long POOL = 777L;
    private static final long FIRST_KEY = 1000L;
    private static final long FIRST_SET = 5000L;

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

    /** A pipeline whose descriptor cache is full, eldest first, with no device behind it. */
    private static VulkanImmediateTextureRecordsPipeline fullCachePipeline() throws Exception {
        VulkanImmediateTextureRecordsPipeline pipeline =
                TestInstances.allocate(VulkanImmediateTextureRecordsPipeline.class);
        int limit = VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_CACHE_LIMIT;
        Long2LongOpenHashMap sets = new Long2LongOpenHashMap();
        Long2LongOpenHashMap pools = new Long2LongOpenHashMap();
        long[] ring = new long[limit * 2];
        for (int i = 0; i < limit; i++) {
            sets.put(FIRST_KEY + i, FIRST_SET + i);
            pools.put(FIRST_SET + i, POOL);
            ring[i] = FIRST_KEY + i;
        }
        set(pipeline, "context", TestInstances.allocate(VulkanContext.class));
        set(pipeline, "descriptorPools", new ArrayList<>(List.of(POOL)));
        set(pipeline, "setsByTextureView", sets);
        set(pipeline, "poolByDescriptorSet", pools);
        set(pipeline, "descriptorSetTextureKeys", new Long2LongOpenHashMap());
        set(pipeline, "insertionOrderRing", ring);
        set(pipeline, "insertionOrderHead", 0);
        set(pipeline, "insertionOrderTail", limit % ring.length);
        set(pipeline, "insertionOrderCount", limit);
        set(pipeline, "retiredSets",
                new VulkanImmediateTextureRecordsPipeline.RetiredDescriptorSets());
        return pipeline;
    }

    private static VulkanGlTexture texture(long view) throws Exception {
        VulkanGlTexture texture = TestInstances.allocate(VulkanGlTexture.class);
        set(texture, "view", view);
        set(texture, "generation", 1L);
        set(texture, "width", 16);
        set(texture, "height", 16);
        return texture;
    }

    @Test
    void evictingTheSlotsSetClearsTheSlotAndRetiresTheSet() throws Exception {
        VulkanImmediateTextureRecordsPipeline pipeline = fullCachePipeline();
        // The slot names the eldest entry: the next miss evicts exactly it.
        set(pipeline, "lastDescriptorKey", FIRST_KEY);
        set(pipeline, "lastDescriptorSet", FIRST_SET);

        long result = pipeline.descriptorSetFor(texture(424242L));

        assertEquals(0L, result, "the device-less allocation after the eviction refuses");
        assertEquals(0L, get(pipeline, "lastDescriptorSet"),
                "the slot is cleared when its set is evicted, never left naming a retired set");
        assertEquals(-1L, get(pipeline, "lastDescriptorKey"));
        Long2LongOpenHashMap sets = (Long2LongOpenHashMap) get(pipeline, "setsByTextureView");
        assertFalse(sets.containsKey(FIRST_KEY), "the eldest entry is evicted");
        assertEquals(VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_CACHE_LIMIT - 1, sets.size());
        VulkanImmediateTextureRecordsPipeline.RetiredDescriptorSets retired =
                (VulkanImmediateTextureRecordsPipeline.RetiredDescriptorSets)
                        get(pipeline, "retiredSets");
        assertEquals(1, retired.size(), "the evicted set is handed to the retired store");
        Map<Long, long[]> grouped = retired.drainGrouped();
        assertArrayEquals(new long[]{FIRST_SET}, grouped.get(POOL),
                "the retired set keeps the pool it was allocated from");
    }

    @Test
    void evictingAnotherEntryLeavesTheSlotStanding() throws Exception {
        VulkanImmediateTextureRecordsPipeline pipeline = fullCachePipeline();
        long slotKey = FIRST_KEY + 5;
        long slotSet = FIRST_SET + 5;
        set(pipeline, "lastDescriptorKey", slotKey);
        set(pipeline, "lastDescriptorSet", slotSet);

        pipeline.descriptorSetFor(texture(515151L));

        assertEquals(slotSet, get(pipeline, "lastDescriptorSet"),
                "evicting a different entry does not clear a still-live slot");
        assertEquals(slotKey, get(pipeline, "lastDescriptorKey"));
    }

    @Test
    void aSlotHitReturnsTheCachedSetWithoutEvicting() throws Exception {
        VulkanImmediateTextureRecordsPipeline pipeline = fullCachePipeline();
        VulkanGlTexture texture = texture(626262L);
        set(pipeline, "lastDescriptorKey", texture.key());
        set(pipeline, "lastDescriptorSet", 98765L);

        assertEquals(98765L, pipeline.descriptorSetFor(texture),
                "the single-slot cache answers before the map");
        Long2LongOpenHashMap sets = (Long2LongOpenHashMap) get(pipeline, "setsByTextureView");
        assertEquals(VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_CACHE_LIMIT, sets.size(),
                "a hit evicts nothing");
    }

    @Test
    void aZeroViewTextureIsRefusedWithoutTouchingTheCache() throws Exception {
        VulkanImmediateTextureRecordsPipeline pipeline = fullCachePipeline();
        set(pipeline, "lastDescriptorKey", FIRST_KEY);
        set(pipeline, "lastDescriptorSet", FIRST_SET);
        assertEquals(0L, pipeline.descriptorSetFor(texture(0L)),
                "a released view is refused, never bound");
        assertEquals(FIRST_SET, get(pipeline, "lastDescriptorSet"));
        Long2LongOpenHashMap sets = (Long2LongOpenHashMap) get(pipeline, "setsByTextureView");
        assertEquals(VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_CACHE_LIMIT, sets.size());
    }
}
