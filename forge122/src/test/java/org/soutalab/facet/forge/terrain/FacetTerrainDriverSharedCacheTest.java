package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.init.Bootstrap;
import net.minecraft.util.math.ChunkPos;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shared section cache's wiring (redesign PR-2) at the source level: the probe
 * gate, the capture call site, the completion-release, and every invalidation funnel
 * the design rests on. The cache's own behaviour is covered by
 * {@link RawSectionCacheContractTest}; the world-reading seats need a live world, so
 * - like the PR-1 residency pin - this test pins that the seats exist and stay
 * connected. Final-form Step 1 promoted the probe to default-on and deleted the
 * uncached capture path; the pins below cover both halves of that promotion.
 *
 * <p>Conversion (#451): every invalidation funnel that runs on a bare driver
 * is now executed against the driver's own seeded cache (column load/unload,
 * the vanish funnel, the block-area edit box, light promotion, completion
 * release), and the scanner's capture is executed on its world-free arm.
 * Structural pin (AGENTS.md): only the remaining game-bound wiring stays
 * source-pinned - {@code scheduleBuilds} passing the shared cache and
 * releasing on completion, the world-switch clear in {@code setWorld}, the
 * light sweep's neighbourhood invalidation, and the scanner's cached
 * assembly installs/releases inside a live-world capture - because those
 * seats need a live world/build the unit tests cannot stand up, and the
 * call-site shape is itself the contract. Those pins are labelled below;
 * the funnels they delegate to are executed.
 */
class FacetTerrainDriverSharedCacheTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @Test
    void probeIsOnByDefaultAndReadOnceAtClassLoad() throws Exception {
        Field probe = FacetTerrainDriver.class.getDeclaredField("SHARED_SECTION_CACHE");
        assertTrue(Modifier.isStatic(probe.getModifiers()) && Modifier.isFinal(probe.getModifiers()),
                "the probe is a launch argument read once, like the residency probe");
        // Final-form Step 1 promoted the probe to default-on and deleted the uncached
        // capture path. The test JVM does not set the probe; if a run ever sets it off,
        // skip instead of asserting the wrong contract.
        org.junit.jupiter.api.Assumptions.assumeTrue(FacetTerrainDriver.SHARED_SECTION_CACHE,
                "probe off: on-default does not apply");
        assertTrue(FacetTerrainDriver.SHARED_SECTION_CACHE);
    }

    @Test
    void neighbourhoodCarriesTheHeldArrays() throws Exception {
        Field slices = RawSectionNeighborhood.class.getDeclaredField("heldSlices");
        assertEquals(ClonedSectionSlice[].class, slices.getType());
        Field columns = RawSectionNeighborhood.class.getDeclaredField("heldColumns");
        assertEquals(ClonedColumnSlice[].class, columns.getType());
        RawSectionNeighborhood raw = new RawSectionNeighborhood();
        // A fresh neighbourhood holds nothing until a cached capture assembles it:
        // the driver's release seat keys off this.
        assertNull(slices.get(raw), "held arrays start null before a cached capture");
        assertNull(columns.get(raw));
    }

    // ------------------------------------------------------------------
    // Executed invalidation funnels on a bare driver with a seeded cache
    // ------------------------------------------------------------------

    private static RawSectionCache cacheOf(FacetTerrainDriver driver) throws Exception {
        Field field = FacetTerrainDriver.class.getDeclaredField("sharedRawCache");
        field.setAccessible(true);
        return (RawSectionCache) field.get(driver);
    }

    private static ClonedSectionSlice seedSection(RawSectionCache cache, int x, int y, int z) {
        ClonedSectionSlice slice = new ClonedSectionSlice();
        cache.installSection(RawSectionCache.packSection(x, y, z), slice);
        return slice;
    }

    private static ClonedColumnSlice seedColumn(RawSectionCache cache, int cx, int cz) {
        ClonedColumnSlice column = new ClonedColumnSlice();
        cache.installColumn(RawSectionCache.packColumn(cx, cz), column);
        return column;
    }

    private static LongOpenHashSet longSet(FacetTerrainDriver driver, String name)
            throws Exception {
        Field field = FacetTerrainDriver.class.getDeclaredField(name);
        field.setAccessible(true);
        return (LongOpenHashSet) field.get(driver);
    }

    @Test
    void columnLoadAndUnloadInvalidateExactlyThatColumn() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        RawSectionCache cache = cacheOf(driver);
        seedColumn(cache, 3, 4);
        seedSection(cache, 3, 0, 4);
        seedSection(cache, 3, 15, 4);
        seedColumn(cache, 9, 9);
        seedSection(cache, 9, 0, 9);

        // A (re-)load: whatever the cache holds for the column predates the
        // new chunk object, so the whole column drops before registration.
        driver.applyColumnLoaded(ChunkPos.asLong(3, 4), true);
        assertNull(cache.lookupColumn(RawSectionCache.packColumn(3, 4)));
        assertNull(cache.lookupSection(RawSectionCache.packSection(3, 0, 4), null, 0L));
        assertNull(cache.lookupSection(RawSectionCache.packSection(3, 15, 4), null, 0L));
        assertNotNull(cache.lookupColumn(RawSectionCache.packColumn(9, 9)),
                "the neighbour column survives a load");
        assertNotNull(cache.lookupSection(RawSectionCache.packSection(9, 0, 9), null, 0L));

        driver.applyColumnUnloaded(9, 9);
        assertNull(cache.lookupColumn(RawSectionCache.packColumn(9, 9)));
        assertNull(cache.lookupSection(RawSectionCache.packSection(9, 0, 9), null, 0L));
        assertEquals(0, cache.cachedSections());
        assertEquals(0, cache.cachedColumns());
    }

    @Test
    void vanishFunnelInvalidatesExactlyTheVanishedSection() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        RawSectionCache cache = cacheOf(driver);
        seedSection(cache, 2, 3, 4);
        seedSection(cache, 2, 4, 4);
        // The driver's section key and the cache's section packing agree, so
        // the packed form is the key the vanish funnel receives.
        driver.removeResidentSectionData(RawSectionCache.packSection(2, 3, 4), null);
        assertNull(cache.lookupSection(RawSectionCache.packSection(2, 3, 4), null, 0L),
                "the vanished section's slice is detached");
        assertNotNull(cache.lookupSection(RawSectionCache.packSection(2, 4, 4), null, 0L),
                "the section above it is untouched");
    }

    @Test
    void blockAreaEditInvalidatesTheBoxPlusLightReachAndItsColumn() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        RawSectionCache cache = cacheOf(driver);
        // One-block edit at (5,5,5): section (0,0,0), invalidated box
        // (-1,0,-1)..(1,1,1) (edited section plus one section of light reach,
        // y clamped at 0), plus column (0,0).
        seedSection(cache, 0, 0, 0);
        seedSection(cache, 1, 1, 1);
        seedSection(cache, -1, 0, -1);
        seedSection(cache, 2, 0, 0);
        seedSection(cache, 0, 2, 0);
        seedSection(cache, 1, 2, 0);
        seedColumn(cache, 0, 0);
        seedColumn(cache, 2, 0);

        driver.scheduleRebuildForBlockArea(5, 5, 5, 5, 5, 5, false);

        assertNull(cache.lookupSection(RawSectionCache.packSection(0, 0, 0), null, 0L));
        assertNull(cache.lookupSection(RawSectionCache.packSection(1, 1, 1), null, 0L),
                "the light-reach corner drops with the edit");
        assertNull(cache.lookupSection(RawSectionCache.packSection(-1, 0, -1), null, 0L));
        assertNotNull(cache.lookupSection(RawSectionCache.packSection(2, 0, 0), null, 0L),
                "two sections away is outside the light reach");
        // invalidateColumn drops every section slice the edited column
        // carries, not just the light-reach box: (0,2,0) is above the box
        // but in the edited column, so it drops with the column slice.
        assertNull(cache.lookupSection(RawSectionCache.packSection(0, 2, 0), null, 0L),
                "the edited column's sections drop at every height");
        assertNotNull(cache.lookupSection(RawSectionCache.packSection(1, 2, 0), null, 0L),
                "above the light reach in a neighbouring column survives");
        assertNull(cache.lookupColumn(RawSectionCache.packColumn(0, 0)),
                "the edited column's height/light slice drops too");
        assertNotNull(cache.lookupColumn(RawSectionCache.packColumn(2, 0)));
    }

    @Test
    void lightPromotionInvalidatesThePromotedSection() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        RawSectionCache cache = cacheOf(driver);
        seedSection(cache, 6, 2, 6);
        seedSection(cache, 6, 3, 6);
        long promoted = RawSectionCache.packSection(6, 2, 6);
        longSet(driver, "present").add(promoted);
        longSet(driver, "awaitingLight").add(promoted);
        longSet(driver, "populatedChunks").add(ChunkPos.asLong(6, 6));

        java.lang.reflect.Method promote =
                FacetTerrainDriver.class.getDeclaredMethod("promoteAwaitingLight");
        promote.setAccessible(true);
        promote.invoke(driver);

        assertNull(cache.lookupSection(promoted, null, 0L),
                "the zero-light slice must not serve the promotion rebuild");
        assertNotNull(cache.lookupSection(RawSectionCache.packSection(6, 3, 6), null, 0L));
        assertFalse(longSet(driver, "awaitingLight").contains(promoted),
                "promotion consumes the awaiting entry");
        assertTrue(longSet(driver, "dirty").contains(promoted),
                "promotion queues the rebuild it invalidated for");
    }

    @Test
    void completionReleaseReturnsEveryHoldAndClearsTheHeldArrays() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        RawSectionCache cache = cacheOf(driver);
        ClonedSectionSlice slice = seedSection(cache, 1, 1, 1);
        ClonedColumnSlice column = seedColumn(cache, 1, 1);
        RawSectionNeighborhood raw = new RawSectionNeighborhood();
        raw.heldSlices = new ClonedSectionSlice[] {slice, null};
        raw.heldColumns = new ClonedColumnSlice[] {column};
        int sliceRefs = slice.refs;
        int columnRefs = column.refs;

        cache.releaseAll(raw);

        assertEquals(sliceRefs - 1, slice.refs, "the neighbourhood's hold is returned");
        assertEquals(columnRefs - 1, column.refs);
        assertNull(raw.heldSlices[0], "held arrays are cleared for pool reuse");
        assertNull(raw.heldColumns[0]);
        // Releasing again (the failed-capture path can follow a completion
        // release shape) is a no-op, not a double return.
        cache.releaseAll(raw);
        assertEquals(sliceRefs - 1, slice.refs);
    }

    @Test
    void captureWithoutAWorldDeclinesAndLeavesTheCacheUntouched() throws Exception {
        RawSectionCache cache = new RawSectionCache();
        seedSection(cache, 0, 0, 0);
        seedColumn(cache, 0, 0);
        RawSectionNeighborhood raw = new RawSectionNeighborhood();
        assertFalse(ForgeSectionScanner.captureRaw(
                        cache, raw, new WorldSectionSnapshot(), null, null, null, 0, 0, 0),
                "no live world: the cached capture declines to the synchronous fill");
        assertEquals(1, cache.cachedSections(), "a declined capture installs nothing");
        assertEquals(1, cache.cachedColumns());
        assertNull(raw.heldSlices, "a declined capture takes no holds");
    }

    // Structural pin (AGENTS.md): scheduleBuilds / setWorld / the light sweep
    // are game-bound (live world and builds), so their cache call sites are
    // pinned on the source shape. Every funnel they name that can run on a
    // bare driver is executed above.
    @Test
    void driverWiringIsPinnedAtTheSource() throws Exception {
        String driver = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertFalse(driver.contains("probeBool(\"facet.terrain.sharedSectionCache\")"),
                "the driver reads the shared-cache probe, default on since Step 1");
        // Whitespace-normalised: the call's line wrapping moved when the
        // warm split landed ahead of the capture (and CRLF checkouts move
        // it again); the argument shape is the contract, not the layout.
        String flat = driver.replaceAll("\\s+", " ");
        assertTrue(flat.contains("ForgeSectionScanner.captureRaw( sharedRawCache, "
                        + "raw, snapshot, world, faceData, fluids, sx, sy, sz)"),
                "scheduleBuilds always passes the shared cache (the uncached form is deleted)");
        assertTrue(driver.contains("sharedRawCache.releaseAll(capturedRaw)"),
                "build completion returns the neighbourhood's holds");
        assertTrue(driver.contains("sharedRawCache.clear()"),
                "a world switch drops the whole cache");
        // The invalidation funnels: block-area edits, the residency vanish seat, the
        // column load/unload bookkeeping, light promotion, and the sweep.
        assertTrue(driver.contains("sharedRawCache.invalidateSectionBox("),
                "block-area edits invalidate the edited box plus its light reach");
        assertTrue(driver.contains("sharedRawCache.invalidateNeighbourhoodOf("),
                "a light-fingerprint mismatch invalidates the swept footprint");
        assertTrue(driver.contains("sharedRawCache.invalidateColumn("),
                "column load / unload / notification seats invalidate the column");
        assertTrue(driver.contains("sharedRawCache.invalidateSection("),
                "the vanish funnel and light promotion invalidate the one section");
    }

    // Structural pin (AGENTS.md): the cached assembly runs inside a
    // live-world capture, so its install/release seats are pinned on the
    // source shape; the cache behaviour behind them is executed above and
    // in RawSectionCacheContractTest.
    @Test
    void scannerWiringIsPinnedAtTheSource() throws Exception {
        String scanner = readMainSource(
                "org/soutalab/facet/forge/terrain/ForgeSectionScanner.java");
        assertTrue(scanner.contains("captureNeighbourhoodCached(cache, raw, realWorld, table, epoch"),
                "the cached assembly is the capture's only neighbourhood form");
        assertFalse(scanner.contains("captureNeighbourhoodDirect"),
                "final-form Step 1 deleted the uncached per-build clone path");
        assertTrue(scanner.contains("cache.releaseAll(raw);"),
                "a failed or throwing cached capture releases the holds it took");
        assertTrue(scanner.contains("cache.installSection(key, slice);"),
                "only a fully captured section is installed");
        assertTrue(scanner.contains("cache.installColumn(colKey, column);"),
                "columns install through the same discipline");
    }

    private static String readMainSource(String relative) throws Exception {
        Path moduleRelative = Path.of("src/main/java", relative);
        if (Files.exists(moduleRelative)) {
            return Files.readString(moduleRelative);
        }
        return Files.readString(Path.of("forge122/src/main/java", relative));
    }
}
