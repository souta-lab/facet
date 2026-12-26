package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.vulkan.VK10;

/**
 * The client thread and the full-frame worker both confirm a texture's sampler on lookup. A filter
 * flip swaps the live sampler with the spare; two unguarded flips could leave the same handle in
 * both fields, and it was later destroyed twice inside the driver. Both filters' samplers exist
 * from the start here, so a correct run only ever swaps them; without a device any attempt to build
 * a third one throws.
 */
class SamplerSwapTwoThreadsTest {

    private static final int NAME = 987_410;
    private static final long NEAREST_SAMPLER = 11L;
    private static final long LINEAR_SAMPLER = 22L;

    @Test
    void twoThreadsNeverPutOneSamplerInBothPlaces() throws Exception {
        VulkanGlTexture texture = VulkanGlTexture.uncreatedForTest();
        set(texture, "addressModeU", VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        set(texture, "addressModeV", VK10.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        set(texture, "samplerMaxLod", 0);
        set(texture, "reachHeldByMinFilter", 1);
        set(texture, "nearestMinFilter", false);
        Method config = VulkanGlTexture.class.getDeclaredMethod("samplerConfig");
        config.setAccessible(true);
        set(texture, "spareSamplerConfig", config.invoke(texture));
        set(texture, "spareSampler", LINEAR_SAMPLER);
        set(texture, "nearestMinFilter", true);
        set(texture, "sampler", NEAREST_SAMPLER);

        AtomicBoolean running = new AtomicBoolean(true);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                while (running.get()) {
                    texture.confirmSamplerStateFromRecord(NAME);
                }
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, "sampler-swap-worker");
        worker.start();
        try {
            TextureParameterRecord parameters = VulkanTextureRegistry.captureStore().parameters();
            for (int flip = 0; flip < 300_000 && failure.get() == null; flip++) {
                parameters.set(NAME, GL11.GL_TEXTURE_MIN_FILTER,
                        (flip & 1) == 0 ? GL11.GL_LINEAR : GL11.GL_NEAREST, "SamplerSwapTwoThreadsTest");
                texture.confirmSamplerStateFromRecord(NAME);
            }
        } catch (Throwable error) {
            failure.compareAndSet(null, error);
        } finally {
            running.set(false);
            worker.join();
        }
        assertNull(failure.get(), () -> "a flip between two existing samplers built a third: " + failure.get());
        long spare = (long) get(texture, "spareSampler");
        assertEquals(Set.of(NEAREST_SAMPLER, LINEAR_SAMPLER), new java.util.HashSet<>(
                java.util.List.of(texture.sampler(), spare)), "each sampler is held in exactly one place");
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = VulkanGlTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object get(Object target, String name) throws Exception {
        Field field = VulkanGlTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
