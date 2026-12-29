package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

/**
 * #2761: the pure hand-light core and its cache key. {@code dynamicHandLight}
 * is a hard off, {@code oldHandLight} selects the contributing-hand set
 * (main only vs max of both), and the eye-space payload cache must invalidate
 * when a held item's light level changes within the same light generation.
 */
final class HandLightContributionContractTest {

    private static float contribution(int main, int off, boolean dynamic, boolean old) {
        return GroupLighting.handLightContribution(main, off, dynamic, old)[0];
    }

    @Test
    void dynamicOffYieldsZeroForEveryCombination() {
        for (boolean old : new boolean[]{true, false}) {
            assertEquals(0f, contribution(15, 15, false, old));
            assertEquals(0f, contribution(15, 0, false, old));
            assertEquals(0f, contribution(0, 15, false, old));
        }
    }

    @Test
    void oldHandLightReadsMainHandOnly() {
        assertEquals(0f, contribution(0, 15, true, true), "off-hand torch is ignored");
        assertEquals(15f, contribution(15, 0, true, true));
    }

    @Test
    void bothHandsCombineAsMax() {
        assertEquals(15f, contribution(0, 15, true, false));
        assertEquals(15f, contribution(15, 7, true, false));
        assertEquals(7f, contribution(3, 7, true, false));
    }

    @Test
    void noLightEmittingHeldItemYieldsZero() {
        assertEquals(0f, contribution(0, 0, true, true));
        assertEquals(0f, contribution(0, 0, true, false));
    }

    @Test
    void cacheKeyChangesWithHeldLightWithinSameGeneration() {
        long base = GroupLighting.facet$handLightCacheKey(42L, 0, 0, true, true);
        assertNotEquals(base, GroupLighting.facet$handLightCacheKey(42L, 15, 0, true, true),
                "a main-hand torch swap must invalidate within the same generation");
        assertNotEquals(base, GroupLighting.facet$handLightCacheKey(42L, 0, 15, true, false),
                "an off-hand torch swap must invalidate within the same generation");
        assertNotEquals(base, GroupLighting.facet$handLightCacheKey(42L, 0, 0, false, true),
                "a dynamicHandLight toggle must invalidate");
        assertEquals(base, GroupLighting.facet$handLightCacheKey(42L, 0, 0, true, true),
                "identical inputs keep the cached payload");
    }
}
