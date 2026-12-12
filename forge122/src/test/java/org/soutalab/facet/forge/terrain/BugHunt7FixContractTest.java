package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for the bug-hunt round 7 fixes. BH7-2 is pinned by behaviour (a failed
 * build's buffers must come back to the pool - observable as instance identity on the
 * next build). BH7-3's fan-out helper and the census line run on a bare driver
 * instance, so they are executed here too. What stays source-pinned, as structural
 * exceptions, is only the wiring inside the two
 * world-bound driver methods (the fill seat in {@code scheduleBuilds} and the
 * vanish/appear branches of {@code diffLoadedSections}): both need a live
 * {@code World} and chunk provider, which no test here can stand up.
 * Structural pin (AGENTS.md): those two call-site shapes are the contract;
 * every recovery funnel they delegate to is executed directly below.
 */
class BugHunt7FixContractTest {

    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";
    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    // ---------------------------------------------------------------------------------------------
    // BH7-2: an exception-completed build returns its MeshBuffers to the pool
    // ---------------------------------------------------------------------------------------------

    @Test
    void failedBuildReturnsItsBuffersToThePool() throws Exception {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        try (TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2)) {
            MeshBuffers first = scheduler.build(snap, new SectionMesherTest.Stub(),
                    MesherOptions.PACK_OFF).get(30, TimeUnit.SECONDS);
            scheduler.releaseBuffers(first);
            // A null snapshot throws after the checkout (the render-light rule
            // dereferences it), so the future completes exceptionally - the exact
            // shape whose buffers used to leak out of the pool.
            CompletableFuture<MeshBuffers> failed = scheduler.build(null,
                    new SectionMesherTest.Stub(), MesherOptions.PACK_OFF);
            assertThrows(ExecutionException.class, () -> failed.get(30, TimeUnit.SECONDS),
                    "the throwing build completes exceptionally");
            MeshBuffers again = scheduler.build(snap, new SectionMesherTest.Stub(),
                    MesherOptions.PACK_OFF).get(30, TimeUnit.SECONDS);
            assertSame(first, again,
                    "the failed build's buffers came back: the next build reuses the instance");
            scheduler.releaseBuffers(again);
        }
    }

    // The scheduler's exception guard itself is not source-pinned: its only
    // observable contract is that a failed build's buffers come back, which
    // failedBuildReturnsItsBuffersToThePool above already executes end to end.

    // ---------------------------------------------------------------------------------------------
    // BH7-1: a throwing fill is isolated per section and the section is re-dirtied
    // ---------------------------------------------------------------------------------------------

    // Structural exception: the fill seat sits inside
    // scheduleBuilds, which reads a live World through ForgeSectionScanner - no
    // device-free or world-free path reaches it, so the catch's shape is pinned
    // here while its recovery funnel (markDirty) is exercised by the BH7-3 tests.
    @Test
    void fillFailureIsCaughtPerSectionAndRequeues() throws IOException {
        String driver = read(DRIVER);
        int fill = driver.indexOf(
                "ForgeSectionScanner.fill(snapshot, world, faceData, fluids, sx, sy, sz);");
        int caught = driver.indexOf("catch (Throwable", fill);
        assertTrue(fill >= 0 && caught > fill,
                "the fill call sits inside a catch (Throwable), not just the timings try/finally");
        String failurePath = driver.substring(caught, Math.min(driver.length(), caught + 2200));
        assertTrue(failurePath.contains("fillFailures++;"),
                "the failure path counts the fill failure");
        assertTrue(failurePath.contains("buildFailureSurface.note(sx, sy, sz,"),
                "the failure path surfaces what threw");
        assertTrue(failurePath.contains("markDirty(k);"),
                "the failure path re-dirties the section (the upload-refusal recovery)");
        assertTrue(failurePath.contains("if (!filled) {") && failurePath.contains("continue;"),
                "the failure path skips the rest of the issue for this section");
    }

    @Test
    void fillFailuresRideTheCensusLine() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        java.lang.reflect.Field fillFailures =
                FacetTerrainDriver.class.getDeclaredField("fillFailures");
        fillFailures.setAccessible(true);
        fillFailures.setLong(driver, 7L);
        assertTrue(driver.censusLine().contains(" fillFailures=7"),
                "the census line reads the fill-failure count");
    }

    // ---------------------------------------------------------------------------------------------
    // BH7-3: a vanished section re-queues its still-loaded neighbours; appearances do not
    // (the fan-out was narrowed by warmrise W1-2: still-loaded column only, six face
    // neighbours only - the 26-neighbour cube was a quarter of all dirty supply in
    // sustained flight, and the diagonal neighbours share no face with the vanished
    // section, so the occlusion culling never reads them against it)
    // ---------------------------------------------------------------------------------------------

    // Structural exception: the vanish branch itself sits
    // inside diffLoadedSections, which walks a live world's loaded chunks. The
    // fan-out it delegates to runs on a bare driver, so that part is executed
    // below; this pin only certifies the branch's gate and its delegation.
    @Test
    void vanishBranchGatesOnTheLoadedColumnAndDelegates() throws IOException {
        String driver = read(DRIVER);
        int vanish = driver.indexOf("// Sections that vanished");
        int purge = driver.indexOf("int purgedGhosts = purgeVanishedGhosts();", vanish);
        String branch = driver.substring(vanish, purge);
        assertTrue(branch.contains("loadedChunkColumns.contains("),
                "the fan-out only fires when the vanished section's column stayed loaded");
        assertTrue(branch.contains("requeueFaceNeighbours(x, y, z)"),
                "the vanish branch re-queues through the face-neighbour helper");
    }

    @Test
    void vanishFanOutRequeuesOnlyLoadedFaceNeighbours() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet present = longSet(driver, "present");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet resident = longSet(driver, "resident");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet dirty = longSet(driver, "dirty");
        @SuppressWarnings("unchecked")
        it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<CompletableFuture<MeshBuffers>> pending =
                (it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<CompletableFuture<MeshBuffers>>)
                        field(driver, "pending");
        long eastResident = key(6, 5, 5);
        present.add(eastResident);
        resident.add(eastResident);
        long westPending = key(4, 5, 5);
        present.add(westPending);
        pending.put(westPending, new CompletableFuture<>());
        long northPresentOnly = key(5, 5, 6);
        present.add(northPresentOnly);
        long diagonalResident = key(6, 6, 5);
        present.add(diagonalResident);
        resident.add(diagonalResident);

        assertEquals(2, driver.requeueFaceNeighbours(5, 5, 5),
                "the resident and the in-flight face neighbours are re-queued, nothing else");
        assertTrue(dirty.contains(eastResident), "the resident neighbour is re-dirtied");
        assertTrue(dirty.contains(westPending), "the in-flight neighbour is re-dirtied");
        assertFalse(dirty.contains(northPresentOnly),
                "a neighbour that is neither resident nor in flight is not re-queued");
        assertFalse(dirty.contains(diagonalResident),
                "diagonal neighbours share no face with the vanished section: no fan-out to them");
        assertEquals(0, driver.requeueFaceNeighbours(5, 5, 5),
                "a second fan-out re-queues nothing: the marks are already dirty");
    }

    @Test
    void vanishFanOutStaysInsideTheSectionColumn() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet present = longSet(driver, "present");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet resident = longSet(driver, "resident");
        long below = key(5, -1, 5);
        present.add(below);
        resident.add(below);
        long above = key(5, 1, 5);
        present.add(above);
        resident.add(above);
        assertEquals(1, driver.requeueFaceNeighbours(5, 0, 5),
                "the neighbour below the bottom section does not exist; only the one above re-queues");
    }

    private static Object field(FacetTerrainDriver driver, String name) throws Exception {
        java.lang.reflect.Field field = FacetTerrainDriver.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(driver);
    }

    private static it.unimi.dsi.fastutil.longs.LongOpenHashSet longSet(
            FacetTerrainDriver driver, String name) throws Exception {
        return (it.unimi.dsi.fastutil.longs.LongOpenHashSet) field(driver, name);
    }

    private static long key(int x, int y, int z) throws Exception {
        java.lang.reflect.Method key =
                FacetTerrainDriver.class.getDeclaredMethod("key", int.class, int.class, int.class);
        key.setAccessible(true);
        return (Long) key.invoke(null, x, y, z);
    }

    // Structural exception: the appear seat is a branch of
    // the same world-bound diff as the vanish branch; the contract is an absence
    // (no fan-out), which only the branch's shape can state.
    @Test
    void appearBranchHasNoNeighbourFanOut() throws IOException {
        String driver = read(DRIVER);
        // The appearance seat moved into the chunk pass (single-pass diff):
        // a newly present section queues itself there, still with no fan-out.
        int appear = driver.indexOf("if (present.add(k)) {");
        int passEnd = driver.indexOf("FacetBackend backend = FacetBackends.current();", appear);
        String branch = driver.substring(appear, passEnd);
        assertFalse(branch.contains("markDirty(nk)"),
                "appearances deliberately get no neighbour fan-out (the asymmetry is the scope)");
        assertFalse(branch.contains("for (int dx"),
                "appearances deliberately get no neighbour scan");
    }

    @Test
    void vanishFanOutRequeuesAllSixFaceNeighbours() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet present = longSet(driver, "present");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet resident = longSet(driver, "resident");
        int[][] faces = {{6, 5, 5}, {4, 5, 5}, {5, 6, 5}, {5, 4, 5}, {5, 5, 6}, {5, 5, 4}};
        for (int[] face : faces) {
            long k = key(face[0], face[1], face[2]);
            present.add(k);
            resident.add(k);
        }
        assertEquals(6, driver.requeueFaceNeighbours(5, 5, 5),
                "every loaded face neighbour re-queues exactly once");
        assertEquals(0, driver.requeueFaceNeighbours(5, 5, 5),
                "already-dirty neighbours are not re-counted");
    }

    @Test
    void vanishFanOutStaysBelowTheTopSection() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        it.unimi.dsi.fastutil.longs.LongOpenHashSet present = longSet(driver, "present");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet resident = longSet(driver, "resident");
        long aboveTop = key(5, 16, 5);
        present.add(aboveTop);
        resident.add(aboveTop);
        long below = key(5, 14, 5);
        present.add(below);
        resident.add(below);
        assertEquals(1, driver.requeueFaceNeighbours(5, 15, 5),
                "the neighbour above the top section does not exist; only the one below re-queues");
    }

    @Test
    void sectionKeysRoundTripNegativeCoordinates() throws Exception {
        java.lang.reflect.Method keyX =
                FacetTerrainDriver.class.getDeclaredMethod("keyX", long.class);
        java.lang.reflect.Method keyZ =
                FacetTerrainDriver.class.getDeclaredMethod("keyZ", long.class);
        keyX.setAccessible(true);
        keyZ.setAccessible(true);
        int[][] coords = {{0, 0, 0}, {-1, 5, -1}, {-100, 15, 200}, {300, 0, -400}};
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int[] c : coords) {
            long k = key(c[0], c[1], c[2]);
            assertTrue(seen.add(k), "distinct sections must not share a key");
            assertEquals(c[0], keyX.invoke(null, k));
            assertEquals(c[2], keyZ.invoke(null, k));
        }
    }

    @Test
    void censusLineStartsWithZeroFillFailures() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        assertTrue(driver.censusLine().contains(" fillFailures=0"),
                "a fresh driver reports no fill failures");
        assertTrue(driver.censusLine().contains("driver resident=0 present=0"),
                "a fresh driver census reads empty");
    }
}
