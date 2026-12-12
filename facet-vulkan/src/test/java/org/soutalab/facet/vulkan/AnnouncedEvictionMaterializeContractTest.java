package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Contract test for item 14-kei (FTB custom-menu background missing, leg
 * q-facet-v040-1064): an unconsumed announcement can be the sole copy of a
 * texture's pixels, so the announced-image byte cap must consume the oldest
 * announcement into its mirror at eviction time instead of dropping it.
 * Dropping it left the menu's first draw with no source, sampling white.
 * <p>
 * Execution form: the byte-cap eviction itself is driven on an unconstructed
 * registry - the oldest announcement is evicted first, the newest is kept,
 * and the eviction is counted. The materialization success seat (building
 * the mirror from the evicted image, then marking its generation consumed
 * so the first draw is a plain hit) needs a live device; device-less, the
 * conversion fails and the eviction must read as evicted-without-materialized
 * rather than silently materialized. The diagnostics summary line carrying
 * {@code announcedEvictedMaterialized=} beside the eviction count is
 * structural, documented here per AGENTS.md; its counter accessor is
 * executed below.
 */
class AnnouncedEvictionMaterializeContractTest {

    private static VulkanTextureRegistry registry() throws Exception {
        VulkanTextureRegistry registry = TestInstances.allocate(VulkanTextureRegistry.class);
        setField(registry, "announcedImages",
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<BufferedImage>());
        setField(registry, "announcedImageOrder",
                new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet());
        setField(registry, "announcedLeaseGenerations",
                new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap());
        setField(registry, "entries",
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>());
        setField(registry, "staleIds", new it.unimi.dsi.fastutil.ints.IntOpenHashSet());
        setField(registry, "announcedGenerationByTexture", new int[64]);
        setField(registry, "consumedGenerationByTexture", new int[64]);
        setField(registry, "lastFailure", "none");
        return registry;
    }

    @Test
    void evictionConsumesOldestAnnouncementIntoItsMirror() throws Exception {
        VulkanTextureRegistry registry = registry();
        BufferedImage oldest = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        BufferedImage newest = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        putAnnounced(registry, 11, oldest);
        assertEquals(0L, registry.evictedAnnouncedImages(), "under the cap nothing is evicted");

        // Stand at the byte cap, then announce once more: the oldest
        // announcement is the one the cap evicts, never the newest.
        setField(registry, "announcedImageBytes", VulkanTextureRegistry.MAX_ANNOUNCED_IMAGE_BYTES);
        putAnnounced(registry, 12, newest);

        assertEquals(1L, registry.evictedAnnouncedImages(),
                "putAnnouncedImage must evict the oldest announcement under the byte cap");
        assertEquals(0L, registry.evictedAnnouncedMaterialized(),
                "device-less the mirror conversion cannot succeed, and the eviction"
                        + " must not claim materialization it did not do");
        assertNull(removeAnnounced(registry, 11), "the oldest announcement left the pending set");
        assertNotNull(removeAnnounced(registry, 12), "the newest announcement is kept");
    }

    @Test
    void consumedGenerationMarkingIsRecordedPerTexture() throws Exception {
        VulkanTextureRegistry registry = registry();
        Method setConsumed = VulkanTextureRegistry.class
                .getDeclaredMethod("setConsumedGeneration", int.class, int.class);
        setConsumed.setAccessible(true);
        setConsumed.invoke(registry, 11, 7);
        int[] consumed = (int[]) getField(registry, "consumedGenerationByTexture");
        assertEquals(7, consumed[11],
                "the materialized generation is marked consumed so the first draw is a plain hit");
        assertEquals(0, consumed[12], "other textures' generations are untouched");
    }

    @Test
    void diagnosticsExposeMaterializedEvictions() throws Exception {
        VulkanTextureRegistry registry = registry();
        assertEquals(0L, registry.evictedAnnouncedMaterialized());
        setField(registry, "evictedAnnouncedMaterialized", 3L);
        assertEquals(3L, registry.evictedAnnouncedMaterialized(),
                "materialized evictions are counted separately from dropped ones"
                        + " for the diagnostics line");
    }

    private static void putAnnounced(VulkanTextureRegistry registry, int id, BufferedImage image)
            throws Exception {
        Method put = VulkanTextureRegistry.class
                .getDeclaredMethod("putAnnouncedImage", int.class, BufferedImage.class);
        put.setAccessible(true);
        put.invoke(registry, id, image);
    }

    private static BufferedImage removeAnnounced(VulkanTextureRegistry registry, int id)
            throws Exception {
        Method remove = VulkanTextureRegistry.class
                .getDeclaredMethod("removeAnnouncedImage", int.class);
        remove.setAccessible(true);
        return (BufferedImage) remove.invoke(registry, id);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
