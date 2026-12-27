package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Contract for {@code PackPipelineFactory.shaderModules}: the cache key must
 * distinguish shader modules by their complete SPIR-V word sequence. The old key
 * was {@code Arrays.hashCode(words) * 31 + words.length}, so two distinct modules
 * with the same 32-bit hash aliased and the second lookup returned the first
 * module's {@code VkShaderModule}.
 */
class ShaderModuleCacheKeyContractTest {

    @Test
    @DisplayName("distinct word sequences with the old scalar key collision do not alias")
    void distinctSameHashWordsAreDistinctKeys() {
        int[][] pair = sameHashDistinctPair();
        int[] first = pair[0];
        int[] second = pair[1];

        assertEquals(first.length, second.length);
        assertFalse(Arrays.equals(first, second));
        assertEquals(Arrays.hashCode(first), Arrays.hashCode(second));
        assertEquals(oldHashKey(first), oldHashKey(second));

        PackPipelineFactory.ShaderModuleKey firstKey =
                new PackPipelineFactory.ShaderModuleKey(first);
        PackPipelineFactory.ShaderModuleKey secondKey =
                new PackPipelineFactory.ShaderModuleKey(second);
        assertNotEquals(firstKey, secondKey);

        PackPipelineFactory.ShaderModuleKey firstCopy =
                new PackPipelineFactory.ShaderModuleKey(first.clone());
        assertEquals(firstKey, firstCopy);
        assertEquals(firstKey.hashCode(), firstCopy.hashCode());
    }

    @Test
    @DisplayName("key clones its words so later caller mutation cannot corrupt it")
    void keyIsImmuneToCallerMutation() {
        int[] words = {1, 2, 3, 4};
        PackPipelineFactory.ShaderModuleKey key =
                new PackPipelineFactory.ShaderModuleKey(words);
        PackPipelineFactory.ShaderModuleKey originalContent =
                new PackPipelineFactory.ShaderModuleKey(words);
        words[0] = 0x7fff_ffff;

        assertEquals(originalContent, key);
        assertEquals(originalContent.hashCode(), key.hashCode());
        assertNotEquals(key, new PackPipelineFactory.ShaderModuleKey(words));
    }

    @Test
    @DisplayName("cache returns distinct handles for colliding modules and hits for equal words")
    void cacheReturnsDistinctHandlesForCollidingModules() {
        int[][] pair = sameHashDistinctPair();
        int[] originalFirst = pair[0].clone();
        Map<PackPipelineFactory.ShaderModuleKey, Long> cache = new HashMap<>();
        AtomicInteger creations = new AtomicInteger();

        long first = PackPipelineFactory.cachedShaderModule(cache, pair[0], () -> {
            creations.incrementAndGet();
            return 0x1000L;
        });
        long second = PackPipelineFactory.cachedShaderModule(cache, pair[1], () -> {
            creations.incrementAndGet();
            return 0x2000L;
        });

        assertEquals(0x1000L, first);
        assertEquals(0x2000L, second);
        assertNotEquals(first, second);
        assertEquals(2, creations.get());
        assertEquals(2, cache.size());

        long hit = PackPipelineFactory.cachedShaderModule(cache, originalFirst, () -> {
            creations.incrementAndGet();
            return 0x3000L;
        });
        assertEquals(first, hit);
        assertEquals(2, creations.get());

        // Mutating the caller's buffer after keying must not change the stored key:
        // the original content still hits, and the mutated words miss into a new entry.
        int[] mutated = pair[0];
        mutated[0] = mutated[0] + 1;
        long createdForMutated = PackPipelineFactory.cachedShaderModule(cache, mutated, () -> {
            creations.incrementAndGet();
            return 0x4000L;
        });
        assertEquals(0x4000L, createdForMutated);
        assertEquals(3, creations.get());
        assertEquals(3, cache.size());

        long originalHit = PackPipelineFactory.cachedShaderModule(cache, originalFirst, () -> {
            creations.incrementAndGet();
            return 0x5000L;
        });
        assertEquals(first, originalHit);
        assertEquals(3, creations.get());
    }

    /** Deterministic collision search over small 3-word arrays. */
    private static int[][] sameHashDistinctPair() {
        Map<Integer, int[]> seen = new HashMap<>();
        for (int a = 0; a <= 31; a++) {
            for (int b = 0; b <= 31; b++) {
                for (int c = 0; c <= 31; c++) {
                    int[] candidate = {a, b, c};
                    int hash = Arrays.hashCode(candidate);
                    int[] previous = seen.putIfAbsent(hash, candidate);
                    if (previous != null && !Arrays.equals(previous, candidate)) {
                        return new int[][] {previous, candidate};
                    }
                }
            }
        }
        throw new AssertionError("no same-hash distinct 3-word pair found in [0, 31]^3");
    }

    private static int oldHashKey(int[] words) {
        return Arrays.hashCode(words) * 31 + words.length;
    }
}
