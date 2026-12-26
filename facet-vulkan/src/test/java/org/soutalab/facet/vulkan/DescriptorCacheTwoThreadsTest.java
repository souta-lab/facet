package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.ToLongFunction;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The client thread prepares groups while the full-frame worker rebuilds the sets of queued ones. The cache's last
 * lookup is a key and a set in two fields, so without a lock one thread's key could stand beside the other's set and
 * every later draw of that texture was given the wrong one.
 */
@Timeout(60)
class DescriptorCacheTwoThreadsTest {
    private static final int LOOKUPS = 400_000;

    private final VulkanGlTexture light = texture(0x900L);
    private final VulkanGlTexture[] textures = {texture(0x100L), texture(0x200L)};

    @Test
    void theTexturedFamily() throws Exception {
        VulkanImmediateTextureRecordsPipeline pipeline =
                TestInstances.allocate(VulkanImmediateTextureRecordsPipeline.class);
        set(pipeline, "descriptorPools", new ArrayList<>(List.of(1L)));
        set(pipeline, "descriptorSetTextureKeys", new Long2LongOpenHashMap());
        hammer(pipeline, VulkanGlTexture::key, pipeline::descriptorSetFor);
    }

    @Test
    void theBlockFamily() throws Exception {
        VulkanImmediateBlockRecordsPipeline pipeline = TestInstances.allocate(VulkanImmediateBlockRecordsPipeline.class);
        set(pipeline, "descriptorPool", 1L);
        hammer(pipeline, this::pairKey, texture -> pipeline.descriptorSetFor(texture, this.light));
    }

    @Test
    void theItemFamily() throws Exception {
        VulkanImmediateItemRecordsPipeline pipeline = TestInstances.allocate(VulkanImmediateItemRecordsPipeline.class);
        set(pipeline, "descriptorPools", new ArrayList<>(List.of(1L)));
        hammer(pipeline, VulkanGlTexture::key, pipeline::descriptorSetFor);
    }

    @Test
    void theParticleFamily() throws Exception {
        VulkanImmediateParticleRecordsPipeline pipeline =
                TestInstances.allocate(VulkanImmediateParticleRecordsPipeline.class);
        set(pipeline, "descriptorPool", 1L);
        hammer(pipeline, this::pairKey, texture -> pipeline.descriptorSetFor(texture, this.light));
    }

    private void hammer(Object pipeline, ToLongFunction<VulkanGlTexture> key, ToLongFunction<VulkanGlTexture> lookup)
            throws Exception {
        Long2LongOpenHashMap sets = new Long2LongOpenHashMap();
        for (VulkanGlTexture texture : this.textures) {
            sets.put(key.applyAsLong(texture), setOf(texture));
        }
        set(pipeline, "setsByTextureView", sets);

        AtomicLong wrong = new AtomicLong();
        CyclicBarrier start = new CyclicBarrier(2);
        List<Thread> threads = new ArrayList<>();
        for (VulkanGlTexture texture : this.textures) {
            Thread thread = new Thread(() -> {
                try {
                    start.await();
                    for (int i = 0; i < LOOKUPS; i++) {
                        if (lookup.applyAsLong(texture) != setOf(texture)) {
                            wrong.incrementAndGet();
                        }
                    }
                } catch (Exception failure) {
                    wrong.incrementAndGet();
                }
            });
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(0L, wrong.get(), "lookups answered with the other texture's set");
    }

    private long pairKey(VulkanGlTexture texture) {
        return texture.key() * 31L + this.light.key();
    }

    private static long setOf(VulkanGlTexture texture) {
        return texture.view() + 7L;
    }

    private static VulkanGlTexture texture(long view) {
        try {
            VulkanGlTexture texture = VulkanGlTexture.uncreatedForTest();
            set(texture, "view", view);
            set(texture, "sampler", 5L);
            return texture;
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
