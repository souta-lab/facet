package org.soutalab.facet.forge;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.FrustumPlanes;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Harvest B1: the shadow frustum extraction is skipped on an unchanged
 * quantized key. These tests pin the cache to the direct extraction it
 * replaces - same key returns the very instance the extraction built, a
 * key change rebuilds, sub-quantum motion never accumulates drift past the
 * stored (last-run) key, and non-finite matrices never cache.
 */
class ShadowFrustumInitCacheTest {

    /** A flat combined matrix whose only non-zero component is {@code [0]}. */
    private static float[] flat(float component0) {
        float[] flat = new float[16];
        flat[0] = component0;
        flat[5] = 1.0f;
        flat[10] = 1.0f;
        flat[15] = 1.0f;
        return flat;
    }

    private static Supplier<FrustumPlanes> countingBuilder(AtomicInteger builds) {
        return () -> {
            builds.incrementAndGet();
            return FrustumPlanes.permissive();
        };
    }

    @Test
    void quantizedKeyRoundsToTheMatrixQuantum() {
        float step = 1.0f / ShadowFrustumInitCache.MATRIX_QUANTUM;
        assertArrayEquals(ShadowFrustumInitCache.quantizedKey(flat(1.0f)),
                ShadowFrustumInitCache.quantizedKey(flat(1.0f + 0.4f * step)),
                "a sub-quantum move stays on the same key");
        assertEquals(1, ShadowFrustumInitCache.quantizedKey(flat(1.0f + step))[0]
                - ShadowFrustumInitCache.quantizedKey(flat(1.0f))[0],
                "one full quantum moves the key by one step");
    }

    @Test
    void unchangedKeyReturnsTheBuiltInstanceWithoutRebuilding() {
        ShadowFrustumInitCache cache = new ShadowFrustumInitCache();
        AtomicInteger builds = new AtomicInteger();
        Supplier<FrustumPlanes> builder = countingBuilder(builds);

        FrustumPlanes first = cache.frustum(flat(2.0f), builder);
        FrustumPlanes second = cache.frustum(flat(2.0f), builder);

        assertSame(first, second);
        assertEquals(1, builds.get());
        assertEquals(1, cache.extractionsRun());
        assertEquals(1, cache.extractionsSkipped());
    }

    @Test
    void changedKeyRebuilds() {
        ShadowFrustumInitCache cache = new ShadowFrustumInitCache();
        AtomicInteger builds = new AtomicInteger();
        Supplier<FrustumPlanes> builder = () -> {
            builds.incrementAndGet();
            return FrustumPlanes.of(new float[FrustumPlanes.FLOAT_COUNT]);
        };

        FrustumPlanes first = cache.frustum(flat(2.0f), builder);
        FrustumPlanes second = cache.frustum(flat(3.0f), builder);

        assertNotSame(first, second);
        assertEquals(2, builds.get());
        assertEquals(2, cache.extractionsRun());
        assertEquals(0, cache.extractionsSkipped());
    }

    @Test
    void driftIsBoundedByOneQuantumAgainstTheLastRunKey() {
        // Walk the component in 0.4-quantum steps. The stored key is the last
        // extraction that ran, so the held planes are never more than one
        // quantum behind the current matrix - the walk rebuilds whenever the
        // accumulated move crosses a quantum boundary from the stored key,
        // instead of drifting without bound.
        ShadowFrustumInitCache cache = new ShadowFrustumInitCache();
        AtomicInteger builds = new AtomicInteger();
        Supplier<FrustumPlanes> builder = countingBuilder(builds);
        float step = 0.4f / ShadowFrustumInitCache.MATRIX_QUANTUM;

        cache.frustum(flat(0.0f), builder);
        int lastBuiltStep = 0;
        for (int k = 1; k <= 10; k++) {
            int buildsBefore = builds.get();
            cache.frustum(flat(k * step), builder);
            if (builds.get() > buildsBefore) {
                lastBuiltStep = k;
            }
            int heldKey = ShadowFrustumInitCache.quantizedKey(flat(lastBuiltStep * step))[0];
            int nowKey = ShadowFrustumInitCache.quantizedKey(flat(k * step))[0];
            assertTrue(Math.abs(nowKey - heldKey) <= 1,
                    "held key " + heldKey + " vs current key " + nowKey + " at step " + k);
        }
    }

    @Test
    void hugeComponentNeverCachesOnASaturatedKey() {
        // Math.round saturates at Integer.MAX_VALUE, so every component
        // past ~8.4e6 (a tiny shadowDistance's ortho scale, say) used to
        // share one key and distinct matrices returned the first matrix's
        // planes. An unkeyable component must never cache, like a
        // non-finite one.
        assertNull(ShadowFrustumInitCache.quantizedKey(flat(1.0e10f)));
        assertNull(ShadowFrustumInitCache.quantizedKey(flat(-1.0e10f)));

        ShadowFrustumInitCache cache = new ShadowFrustumInitCache();
        AtomicInteger builds = new AtomicInteger();
        Supplier<FrustumPlanes> builder = countingBuilder(builds);
        cache.frustum(flat(1.0e10f), builder);
        cache.frustum(flat(2.0e10f), builder);
        assertEquals(2, builds.get(), "distinct huge matrices rebuild every call");
        assertEquals(0, cache.extractionsSkipped());
    }

    @Test
    void nonFiniteMatrixNeverCaches() {
        assertNull(ShadowFrustumInitCache.quantizedKey(flat(Float.NaN)));
        assertNull(ShadowFrustumInitCache.quantizedKey(flat(Float.POSITIVE_INFINITY)));

        ShadowFrustumInitCache cache = new ShadowFrustumInitCache();
        AtomicInteger builds = new AtomicInteger();
        Supplier<FrustumPlanes> builder = countingBuilder(builds);
        cache.frustum(flat(Float.NaN), builder);
        cache.frustum(flat(Float.NaN), builder);
        assertEquals(2, builds.get(), "a non-finite matrix rebuilds every call");
        assertEquals(0, cache.extractionsSkipped());
    }
}
