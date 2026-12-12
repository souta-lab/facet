package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract pins for #1134 S3 (slab exhaustion recovery): when the terrain store
 * refuses an upload under slab pressure, {@link FacetTerrainDriver} must evict
 * strictly farther (and off-frustum first) resident sections so deferred slab
 * frees reclaim space for near-camera terrain instead of starving it forever.
 */
class SlabPressureEvictionContractTest {

    private static long key(int sx, int sy, int sz) {
        try {
            Method m = FacetTerrainDriver.class.getDeclaredMethod("key", int.class, int.class, int.class);
            m.setAccessible(true);
            return (Long) m.invoke(null, sx, sy, sz);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static double distanceSq(long k, double cx, double cy, double cz) {
        try {
            Method m = FacetTerrainDriver.class.getDeclaredMethod(
                    "distanceSq", long.class, double.class, double.class, double.class);
            m.setAccessible(true);
            return (Double) m.invoke(null, k, cx, cy, cz);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = FacetTerrainDriver.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field f = FacetTerrainDriver.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    @Test
    void pickFarthestEvictionsPrefersOffFrustumThenFarthestAndNeverEvictsCloser() {
        LongOpenHashSet resident = new LongOpenHashSet();
        long nearIn = key(1, 0, 0);
        long midIn = key(4, 0, 0);
        long farIn = key(10, 0, 0);
        long nearOut = key(-2, 0, 0);
        resident.add(nearIn);
        resident.add(midIn);
        resident.add(farIn);
        resident.add(nearOut);

        double camX = 0.0, camY = 8.0, camZ = 8.0;
        // Refused section sits at (3, 0, 0) in-frustum.
        double refusedDist = distanceSq(key(3, 0, 0), camX, camY, camZ);
        long[] outKeys = new long[4];
        double[] outDists = new double[4];

        int count = FacetTerrainDriver.pickFarthestEvictions(
                resident, camX, camY, camZ, refusedDist, 4, outKeys, outDists,
                k -> k != nearOut);

        assertEquals(3, count, "nearIn (closer than refused) must never be evicted");
        assertEquals(nearOut, outKeys[0], "off-frustum section must evict first");
        assertEquals(farIn, outKeys[1], "farthest in-frustum section next");
        assertEquals(midIn, outKeys[2], "mid in-frustum section last");
    }

    @Test
    void pickFarthestEvictionsReturnsZeroWhenRefusedSectionIsAlreadyFarthest() {
        LongOpenHashSet resident = new LongOpenHashSet();
        resident.add(key(0, 0, 0));
        resident.add(key(1, 0, 0));
        double refusedDist = distanceSq(key(12, 0, 0), 0.0, 8.0, 8.0);
        long[] outKeys = new long[4];
        double[] outDists = new double[4];

        int count = FacetTerrainDriver.pickFarthestEvictions(
                resident, 0.0, 8.0, 8.0, refusedDist, 4, outKeys, outDists, null);
        assertEquals(0, count);
    }

    @Test
    void drainRefusalEvictsFarthestResidentAndShortensNearRetryCooldown() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2);
        List<Long> removedFromBackend = new ArrayList<>();
        FacetBackend previous = FacetBackends.current();
        FacetBackend refusingBackend = (FacetBackend) Proxy.newProxyInstance(
                FacetBackend.class.getClassLoader(),
                new Class<?>[]{FacetBackend.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("facet$lane1UploadSectionRaw".equals(name)
                            || "facet$lane1UploadSectionStaged".equals(name)) {
                        return Boolean.FALSE;
                    }
                    if ("facet$lane1RemoveSection".equals(name)) {
                        removedFromBackend.add(key((Integer) args[0], (Integer) args[1], (Integer) args[2]));
                        return null;
                    }
                    Class<?> rt = method.getReturnType();
                    if (rt == boolean.class) return Boolean.FALSE;
                    if (rt == int.class) return 0;
                    if (rt == long.class) return 0L;
                    if (rt == float.class) return 0.0f;
                    if (rt == double.class) return 0.0;
                    return null;
                });
        FacetBackends.install(refusingBackend);
        try {
            setField(driver, "scheduler", scheduler);
            setField(driver, "faceDataGeneration", 1);
            setField(driver, "frameCounter", 100L);
            setField(driver, "lastCameraX", 8.0);
            setField(driver, "lastCameraY", 8.0);
            setField(driver, "lastCameraZ", 8.0);

            LongOpenHashSet present = (LongOpenHashSet) field(driver, "present");
            LongOpenHashSet resident = (LongOpenHashSet) field(driver, "resident");
            LongOpenHashSet dirty = (LongOpenHashSet) field(driver, "dirty");
            Long2LongOpenHashMap starvedUntil = (Long2LongOpenHashMap) field(driver, "starvedUntil");
            @SuppressWarnings("unchecked")
            Map<Long, CompletableFuture<?>> pending =
                    (Map<Long, CompletableFuture<?>>) field(driver, "pending");
            Long2LongOpenHashMap stamps = (Long2LongOpenHashMap) field(driver, "pendingSinceMillis");
            Long2IntOpenHashMap generations = (Long2IntOpenHashMap) field(driver, "pendingBuildGenerations");

            long nearRefused = key(0, 0, 0);
            long farResident = key(10, 0, 0);
            present.add(nearRefused);
            present.add(farResident);
            resident.add(farResident);

            pending.put(nearRefused, CompletableFuture.completedFuture(new MeshBuffers()));
            stamps.put(nearRefused, System.currentTimeMillis());
            generations.put(nearRefused, 1);

            Method drain = FacetTerrainDriver.class.getDeclaredMethod("drainFinishedBuilds");
            drain.setAccessible(true);
            for (int i = 0; i < 4 && !pending.isEmpty(); i++) {
                drain.invoke(driver);
            }

            assertTrue(pending.isEmpty(), "refused build drained");
            assertEquals(List.of(farResident), removedFromBackend,
                    "farthest resident section must be evicted from the backend store");
            assertFalse(resident.contains(farResident), "evicted section removed from resident set");
            assertTrue(dirty.contains(farResident), "evicted present section re-dirtied for later rebuild");
            assertEquals(100L + FacetTerrainDriver.SLAB_EVICTED_COOLDOWN_FRAMES,
                    starvedUntil.get(farResident),
                    "evicted far section cooled down so it does not re-steal slab space");
            assertTrue(dirty.contains(nearRefused), "refused near section stays dirty");
            assertEquals(100L + FacetTerrainDriver.SLAB_REFUSED_RETRY_AFTER_EVICT_FRAMES,
                    starvedUntil.get(nearRefused),
                    "refused near section gets shortened retry cooldown after eviction");
            assertEquals(1L, driver.evictedUnderSlabPressure());
        } finally {
            FacetBackends.install(previous);
            scheduler.close();
        }
    }
}
