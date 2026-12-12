package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.vulkan.terrain.lane1.SectionGeometryRaw;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

/**
 * The S2-b-perf CPU-1/CPU-2 pieces of the terrain driver that are testable without a world:
 * the tick gate's state machine (the diff and the light sweep are due only when the world
 * time advances) and the word-parallel light fingerprint's contract (same bytes, same value;
 * a changed byte changes the value - it is an internal change detector, nothing more).
 * <p>
 * Structural pins (AGENTS.md: source-string grep only where the code's shape itself
 * is the contract): the LittleTiles census fragment's splice into the census line,
 * the drain/debug-string wiring text, the generation stamp's issue/drain/reset
 * seats, the vanilla-notification cut in the mixin and settings screen (game-bound
 * seats with no offline runtime), the scheduleBuilds in-flight refusal text, and
 * the diff's loaded-column gate on the vanish fan-out. Each of those contracts also
 * has an execution test below driving the production seat directly (drain, picker,
 * setWorld, reflection over the driver class); the grep pins remain only for the
 * seat placement that execution cannot observe.
 */
class FacetTerrainDriverTest {

    @Test
    void coldAttemptsAndPicksSkippedAtTheDeadlineAreDistinct() {
        FacetTerrainDriver.SetupStats stats = new FacetTerrainDriver.SetupStats();
        stats.noteSnapshotAttempt(true);
        stats.noteSnapshotAttempt(false);
        stats.noteSnapshotBudgetStop(3);
        stats.noteFrame(false, 1, 0, 0, 4, 1);
        String first = stats.drainLine(0, 0);
        assertTrue(first.contains("snapshotAttempts=2 warmDeferrals=1 snapshotBudgetStops=1 snapshotBudgetSkipped=3"), first);
        stats.noteFrame(false, 0, 0, 0, 0, 0);
        String next = stats.drainLine(0, 0);
        assertTrue(next.contains("snapshotAttempts=0 warmDeferrals=0 snapshotBudgetStops=0 snapshotBudgetSkipped=0"), next);
    }

    @Test
    void setupStatsDrainLineReportsTheWindowAndResets() {
        FacetTerrainDriver.SetupStats stats = new FacetTerrainDriver.SetupStats();
        assertNull(stats.drainLine(0L, 0L), "no frames counted: no line");
        stats.noteFrame(true, 3, 2, 1, 10, 4);
        stats.noteFrame(false, 5, 1, 0, 20, 6);
        stats.noteMarkArea(7);
        stats.noteMarkArea(0);
        stats.noteDirtyAddedByDiff(4);
        stats.noteDirtyAddedByDiff(1);
        stats.noteDirtyAddedBySweep(2);
        stats.noteBuildFailure(true);
        stats.noteBuildFailure(false);
        stats.noteBuildFailure(false);
        stats.noteTerrainUpdateAll();
        String line = stats.drainLine(11L, 2_500_000L);
        assertTrue(line.contains("frames=2"), line);
        assertTrue(line.contains("tickFrames=1"), line);
        assertTrue(line.contains("snapshots=8"), line);
        assertTrue(line.contains("snapshotsMax=5"), line);
        assertTrue(line.contains("dirtyAvg=15"), line);
        assertTrue(line.contains("dirtyMax=20"), line);
        assertTrue(line.contains("pendingAvg=5"), line);
        assertTrue(line.contains("uploads=3"), line);
        assertTrue(line.contains("uploadsMax=2"), line);
        assertTrue(line.contains("refusedUploads=1"), line);
        assertTrue(line.contains("markAreaCalls=2"), line);
        assertTrue(line.contains("markAreaAdded=7"), line);
        assertTrue(line.contains("dirtyAddedByDiff=5"), line);
        assertTrue(line.contains("dirtyAddedBySweep=2"), line);
        assertTrue(line.contains("buildFailures=3"), line);
        assertTrue(line.contains("buildFailuresExceptional=1"), line);
        assertTrue(line.contains("buildFailuresCancelled=2"), line);
        assertTrue(line.contains("terrainUpdateAllCalls=1"), line);
        assertTrue(line.contains("tintCells=11"), line);
        assertTrue(line.contains("tintMs=2.500"), line);
        assertNull(stats.drainLine(0L, 0L), "the drain reset the window");
    }

    @Test
    void dirtyAgeTracksTheCurrentStayAndTheCensusLineCarriesTheR124Readouts() {
        // R-124: the oldest dirty age is the tail-starvation evidence, and the census
        // line is the terminal seat for the call count, the failure split and the
        // awaiting-light population. A section queued at frame 0 ages with the frame
        // counter; the readout keys must all be present even at zero.
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(5, 5, 5, 5, 5, 5, false);
        assertEquals(0L, driver.oldestDirtyAgeFrames(), "queued this frame: no age yet");
        setLongField(driver, "frameCounter", 25L);
        assertEquals(25L, driver.oldestDirtyAgeFrames());
        String line = driver.censusLine();
        assertTrue(line.contains("awaitingLight=0"), line);
        assertTrue(line.contains("terrainSetupCalls=0"), line);
        assertTrue(line.contains("buildFailures=0"), line);
        assertTrue(line.contains("buildFailuresExceptional=0"), line);
        assertTrue(line.contains("buildFailuresCancelled=0"), line);
        assertTrue(line.contains("oldestDirtyAgeFrames=25"), line);
        assertTrue(line.contains("oldestPendingAgeMs=0"), line);
    }

    @Test
    void buildFailureSurfaceReachesTheCensusLine() {
        // R-124 path 3 surface: the census carries the failure-type readout at zero
        // (keys present, like the failure split), and a surfaced failure moves it.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        String calm = driver.censusLine();
        assertTrue(calm.contains("buildFailureTypes=0"), calm);
        assertTrue(calm.contains("buildFailureTop=none"), calm);
        BuildFailureSurface surface =
                (BuildFailureSurface) field(driver, "buildFailureSurface");
        surface.note(3, 4, 5, new java.util.concurrent.CompletionException(
                new ArrayIndexOutOfBoundsException("Index -324 out of bounds for length 5832")));
        String line = driver.censusLine();
        assertTrue(line.contains("buildFailureTypes=1"), line);
        assertTrue(line.contains(
                "buildFailureTop=java.lang.ArrayIndexOutOfBoundsException:1"), line);
    }

    @Test
    void littleTilesCensusRidesTheCensusLineOnlyWithTheMod() throws Exception {
        // COMPAT-LT-PATH-DISCRIM: the form A adapter's census is the probe-free
        // reading of whether it consumed anything, so it rides this line - but
        // only when LittleTiles is loaded. Without the mod (this test env) the
        // fragment is empty and the line carries no LT keys at all.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        String line = driver.censusLine();
        assertFalse(line.contains("ltTracked"), line);
        assertFalse(line.contains("ltQuads"), line);
        String source = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertTrue(source.contains("+ littleTiles.censusFragment();"),
                "the census line carries the adapter census fragment");
    }

    @Test
    void drainSurfacesTheExceptionItDrops() throws Exception {
        // The wiring pin: the drain's exceptional branch hands the future's own
        // error to the surface (not a paraphrase), and the debug strings - the
        // validation fixture's VERIFY seat - carry the surface's detail lines.
        String driver = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertTrue(driver.contains(
                "buildFailureSurface.note(keyX(k), keyY(k), keyZ(k), buildError(future))"),
                "the drain surfaces the dropped build's exception");
        assertTrue(driver.contains("lines.addAll(buildFailureSurface.detailLines())"),
                "the debug strings carry the failure detail");
        assertTrue(driver.contains("+ buildFailureSurface.censusFragment()"),
                "the census line carries the failure-type fragment");
    }

    /** A backend that only exists so the drain runs; every seat is a default. */
    private static final class DrainBackend implements org.soutalab.facet.vulkan.FacetBackend {
        @Override
        public String getName() {
            return "drain-test";
        }

        @Override
        public void updateTimings() {
        }

        @Override
        public String getTransferQueueDebugString() {
            return "";
        }

        @Override
        public void delete() {
        }
    }

    @Test
    void drainRemovesCompletedBuildsWithoutReadingTheRemovedEntry() throws Exception {
        // Regression (2026-12-01): item 22 converted pending from a java.util.HashMap
        // to a fastutil Long2ObjectOpenHashMap. A fastutil entry is a live view of its
        // table slot and the iterator's remove() invalidates it (index -1), so the
        // drain's old order - remove first, then entry.getLongKey() - threw
        // ArrayIndexOutOfBoundsException ("Index -1 out of bounds for length 33") on
        // the first completed build, in game on both fixtures, four runs out of four.
        // Under HashMap the entry was a detached node and the same order was safe.
        // This runs the real drain over completed builds: key 0 rides the table's
        // null-key slot, (1,0,1) an ordinary slot; neither section is present, so the
        // drain releases the buffers without any upload call - the seat under test is
        // the removal itself.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2);
        org.soutalab.facet.vulkan.FacetBackend previous =
                org.soutalab.facet.vulkan.FacetBackends.current();
        org.soutalab.facet.vulkan.FacetBackends.install(new DrainBackend());
        try {
            setFieldValue(driver, "scheduler", scheduler);
            setFieldValue(driver, "faceDataGeneration", Integer.valueOf(2));
            @SuppressWarnings("unchecked")
            Map<Long, CompletableFuture<?>> pending =
                    (Map<Long, CompletableFuture<?>>) field(driver, "pending");
            it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap stamps =
                    (it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap)
                            field(driver, "pendingSinceMillis");
            it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap generations =
                    (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap)
                            field(driver, "pendingBuildGenerations");
            for (long k : new long[] {key(0, 0, 0), key(1, 0, 1)}) {
                pending.put(k, CompletableFuture.completedFuture(new MeshBuffers()));
                stamps.put(k, System.currentTimeMillis());
                generations.put(k, 2);
            }
            Method drain = FacetTerrainDriver.class.getDeclaredMethod("drainFinishedBuilds");
            drain.setAccessible(true);
            // Cold iterator/class initialization can consume the 400 us frame budget.
            // Exercise the real per-frame drain until both entries have been removed.
            for (int frame = 0; frame < 8 && !pending.isEmpty(); frame++) {
                drain.invoke(driver);
            }
            assertTrue(pending.isEmpty(), "both completed builds drained");
            assertTrue(stamps.isEmpty() && generations.isEmpty(),
                    "the drain takes the stamps out with the entries");
        } finally {
            org.soutalab.facet.vulkan.FacetBackends.install(previous);
            scheduler.close();
        }
    }

    @Test
    void pendingAgeReadsTheIssueStamp() {
        // R-124: the pending reading's cross-check - an in-flight build issued five
        // seconds ago must report an age in that neighbourhood, not the constant 12
        // the tick-phase census used to show.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        @SuppressWarnings("unchecked")
        Map<Long, CompletableFuture<?>> pending =
                (Map<Long, CompletableFuture<?>>) field(driver, "pending");
        pending.put(key(0, 0, 0), CompletableFuture.completedFuture(null));
        it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap stamps =
                (it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap) field(driver, "pendingSinceMillis");
        stamps.put(key(0, 0, 0), System.currentTimeMillis() - 5_000L);
        long age = driver.oldestPendingAgeMillis();
        assertTrue(age >= 4_000L && age < 60_000L, "age was " + age);
    }

    @Test
    void aBuildFromAnOlderFaceDataGenerationIsDroppedNotUploaded() {
        // BH3-2: reload() replaces the sprite index, and a build issued against the old
        // generation that completes afterwards carries buffers baked from that index.
        // The drain's gate (dropStaleBuild) must drop it - buffers back to the pool, the
        // drop counted, a still-present section re-dirtied for a current-generation
        // rebuild - instead of installing it as resident under the new atlas.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2);
        try {
            setFieldValue(driver, "scheduler", scheduler);
            setFieldValue(driver, "faceDataGeneration", Integer.valueOf(2));
            long k = key(1, 0, 1);
            longSet(driver, "present").add(k);

            assertTrue(driver.dropStaleBuild(k, new MeshBuffers(), 1),
                    "a generation-1 build under generation 2 is stale");
            assertTrue(longSet(driver, "dirty").contains(k),
                    "the dropped section is re-dirtied for a current-generation rebuild");
            assertTrue(driver.censusLine().contains("staleGenerationDrops=1"),
                    driver.censusLine());

            assertFalse(driver.dropStaleBuild(k, new MeshBuffers(), 2),
                    "a current-generation build passes the gate");
            assertTrue(driver.censusLine().contains("staleGenerationDrops=1"),
                    "the passing build is not counted as a drop");
        } finally {
            scheduler.close();
        }
    }

    @Test
    void anUnstampedPendingBuildReadsAsStale() {
        // BH3-2: the generation map's default is -1, a generation no issued build can
        // carry, so a pending entry with no stamp reads as stale, never as current.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap generations =
                (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap)
                        field(driver, "pendingBuildGenerations");
        assertEquals(-1, generations.get(key(0, 0, 0)));
    }

    @Test
    void theGenerationStampIsWiredThroughIssueDrainAndWorldReset() throws Exception {
        // BH3-2's wiring pins, in the drainSurfacesTheExceptionItDrops form: the issue
        // stamps, the drain consults the stamp before the upload, and the world reset
        // clears the stamps with the pending builds it cancels.
        String driver = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertTrue(driver.contains("pendingBuildGenerations.put(k, faceDataGeneration)"),
                "scheduleBuilds stamps each issued build with the current generation");
        assertTrue(driver.contains("int buildGeneration = pendingBuildGenerations.remove(k);"),
                "the drain takes the stamp out with the pending entry");
        assertTrue(driver.contains("if (dropStaleBuild(k, buffers, buildGeneration))"),
                "the drain gates the upload on the generation comparison");
        assertTrue(driver.contains("pendingBuildGenerations.clear();"),
                "setWorld clears the stamps with the pending builds");
    }

    private static void setFieldValue(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setLongField(Object target, String fieldName, long value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.setLong(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void reloadMarksEveryResidentSectionDirty() {
        // P0-1: reload() is the one remaining all-sections trigger - a resource
        // reload or an explicit settings hook, never the vanilla notification.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        LongOpenHashSet resident = longSet(driver, "resident");
        resident.add(key(0, 0, 0));
        resident.add(key(3, 1, -2));
        driver.reload();
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(2, dirty.size());
        assertTrue(dirty.contains(key(0, 0, 0)));
        assertTrue(dirty.contains(key(3, 1, -2)));
    }

    @Test
    void vanillaNotificationNoLongerReachesTheDriver() throws Exception {
        // P0-1's cut, pinned at the source: the mixin must not observe
        // setDisplayListEntitiesDirty, the driver must not offer the old
        // scheduleTerrainUpdate entry, and dirty.addAll(resident) survives
        // in reload() only.
        String mixin = readMainSource(
                "org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java");
        assertFalse(mixin.contains("setDisplayListEntitiesDirty"),
                "the notification injection is gone");
        assertFalse(mixin.contains("scheduleTerrainUpdate"),
                "the mixin no longer calls the all-sections update");
        String driver = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertFalse(driver.contains("scheduleTerrainUpdate"),
                "the notification entry point itself is gone");
        assertEquals(1, countOccurrences(driver, "dirty.addAll(resident)"),
                "the all-sections dirtying remains in reload() only");
        String screen = readMainSource(
                "org/soutalab/facet/forge/ui/FacetVideoSettingsScreen.java");
        assertFalse(screen.contains("renderGlobal.setDisplayListEntitiesDirty()"),
                "the settings screen no longer pokes the vanilla notification");
        assertTrue(screen.contains("driver.reload()"),
                "the settings hook calls the driver's reload explicitly");
    }

    @Test
    void markAreaMidSectionAddsNoNeighbors() {
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(5, 5, 5, 5, 5, 5, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(1, dirty.size());
        assertTrue(dirty.contains(key(0, 0, 0)));
    }

    @Test
    void markAreaLowEdgeAddsOnlyTheLowNeighbor() {
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(0, 5, 5, 0, 5, 5, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(2, dirty.size());
        assertTrue(dirty.contains(key(0, 0, 0)));
        assertTrue(dirty.contains(key(-1, 0, 0)), "the touched low neighbor joins");
        assertFalse(dirty.contains(key(1, 0, 0)), "the untouched high neighbor does not");
    }

    @Test
    void markAreaHighEdgeAddsOnlyTheHighNeighbor() {
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(15, 5, 5, 15, 5, 5, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(2, dirty.size());
        assertTrue(dirty.contains(key(0, 0, 0)));
        assertTrue(dirty.contains(key(1, 0, 0)), "the touched high neighbor joins");
        assertFalse(dirty.contains(key(-1, 0, 0)), "the untouched low neighbor does not");
    }

    @Test
    void markAreaCornerTouchesBothLowNeighborsAndTheDiagonal() {
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(0, 5, 0, 0, 5, 0, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(4, dirty.size());
        assertTrue(dirty.contains(key(-1, 0, -1)), "both axes touch: the diagonal joins");
        assertFalse(dirty.contains(key(1, 0, 1)));
    }

    @Test
    void markAreaSkipsSectionsAlreadyQueued() {
        FacetTerrainDriver driver = driverWithPresentShell();
        LongOpenHashSet dirty = longSet(driver, "dirty");
        dirty.add(key(0, 0, 0));
        driver.scheduleRebuildForBlockArea(5, 5, 5, 5, 5, 5, false);
        assertEquals(1, dirty.size(), "already dirty: not re-queued");
    }

    @Test
    void markAreaRequeuesASectionWhoseBuildIsInFlight() {
        // R2-7: a block change landing while the section's build is in flight
        // must re-queue the section in dirty. The in-flight build meshed a
        // snapshot taken before the change; treating it as the rebuild (the
        // old gate) dropped the change and the stale mesh stayed resident.
        FacetTerrainDriver driver = driverWithPresentShell();
        @SuppressWarnings("unchecked")
        Map<Long, CompletableFuture<?>> pending =
                (Map<Long, CompletableFuture<?>>) field(driver, "pending");
        pending.put(key(0, 0, 0), CompletableFuture.completedFuture(null));
        driver.scheduleRebuildForBlockArea(5, 5, 5, 5, 5, 5, false);
        assertTrue(longSet(driver, "dirty").contains(key(0, 0, 0)),
                "in flight is not up to date: the section is re-queued for a rebuild "
                        + "once the in-flight build drains");
    }

    @Test
    void scheduleBuildsNeverIssuesASecondBuildForAnInFlightSection() throws Exception {
        // The other half of R2-7: the re-queue above is safe only because
        // scheduleBuilds skips keys still in pending (issuing would overwrite
        // the in-flight future and lose its buffers), leaving the key in dirty
        // for the frame after the drain.
        String source = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        int seat = source.indexOf("private void scheduleBuilds");
        assertTrue(seat >= 0);
        String body = source.substring(seat, seat + 6000);
        assertTrue(body.contains("if (pending.containsKey(k))"),
                "scheduleBuilds skips in-flight sections instead of double-issuing");
        assertFalse(source.contains(
                "present.contains(k) && !pending.containsKey(k) && markDirty(k)"),
                "the block-area gate no longer drops re-dirtying during a build");
    }

    @Test
    void markAreaClampsTheVerticalRange() {
        FacetTerrainDriver driver = driverWithPresentShell();
        // y=0 is the low edge of section y=0; the would-be neighbor y=-1 is clamped.
        driver.scheduleRebuildForBlockArea(5, 0, 5, 5, 0, 5, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(1, dirty.size());
        assertTrue(dirty.contains(key(0, 0, 0)));
    }

    /** A driver whose present set covers sections -2..2 on x/z and 0..1 on y. */
    private static FacetTerrainDriver driverWithPresentShell() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        LongOpenHashSet present = longSet(driver, "present");
        for (int x = -2; x <= 2; x++) {
            for (int y = 0; y <= 1; y++) {
                for (int z = -2; z <= 2; z++) {
                    present.add(key(x, y, z));
                }
            }
        }
        return driver;
    }

    private static long key(int x, int y, int z) {
        try {
            Method key = FacetTerrainDriver.class.getDeclaredMethod("key", int.class, int.class, int.class);
            key.setAccessible(true);
            return (long) key.invoke(null, x, y, z);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static LongOpenHashSet longSet(Object target, String fieldName) {
        return (LongOpenHashSet) field(target, fieldName);
    }

    private static Object field(Object target, String fieldName) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.get(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static String readMainSource(String relative) throws Exception {
        Path moduleRelative = Path.of("src/main/java", relative);
        if (Files.exists(moduleRelative)) {
            return Files.readString(moduleRelative);
        }
        return Files.readString(Path.of("forge122/src/main/java", relative));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    void tickGateAdvancesOnlyWhenTheWorldTimeChanges() {
        FacetTerrainDriver.TickGate gate = new FacetTerrainDriver.TickGate();
        assertTrue(gate.advance(100L), "the first frame of a world always syncs");
        assertFalse(gate.advance(100L), "same tick: nothing new can have loaded or relit");
        assertFalse(gate.advance(100L));
        assertTrue(gate.advance(101L));
        assertFalse(gate.advance(101L));
        assertTrue(gate.advance(99L), "time moving backwards (set / new world) also syncs");
        gate.reset();
        assertTrue(gate.advance(99L), "a reset gate accepts the next frame unconditionally");
    }

    @Test
    void fingerprintIsDeterministicForEqualBytes() {
        byte[] data = patterned(2048);
        assertEquals(FacetTerrainDriver.fingerprintWords(data),
                FacetTerrainDriver.fingerprintWords(patterned(2048)));
        assertEquals(FacetTerrainDriver.fingerprintWords(new byte[2048]),
                FacetTerrainDriver.fingerprintWords(new byte[2048]));
    }

    @Test
    void fingerprintChangesWithAnySingleByte() {
        byte[] base = patterned(2048);
        int expected = FacetTerrainDriver.fingerprintWords(base);
        // One probe per accumulator lane, the word seams and the very last byte.
        for (int position : new int[]{0, 1, 7, 8, 9, 100, 511, 1024, 2040, 2047}) {
            byte[] changed = base.clone();
            changed[position] ^= 0x5A;
            assertNotEquals(expected, FacetTerrainDriver.fingerprintWords(changed),
                    "byte " + position + " changed but the fingerprint did not");
        }
    }

    @Test
    void fingerprintWordsMatchesTheScalarWordAssembly() {
        // earlyS7: wordAt reads each word through a little-endian view handle
        // instead of eight shifted byte loads. The values must be bit-identical -
        // the fingerprint is a recorded change detector, so a silent value change
        // would re-dirty every resident section once and read as a light change.
        // The reference below is the pre-change scalar form, kept as the oracle.
        for (int length : new int[]{0, 1, 7, 8, 9, 2048, 2051}) {
            assertEquals(referenceFingerprintWords(patterned(length)),
                    FacetTerrainDriver.fingerprintWords(patterned(length)),
                    "length " + length);
        }
    }

    private static int referenceFingerprintWords(byte[] data) {
        long h0 = 0x9E3779B97F4A7C15L;
        long h1 = 0xC2B2AE3D27D4EB4FL;
        long h2 = 0x165667B19E3779F9L;
        long h3 = 0x85EBCA77C2B2AE63L;
        int words = data.length >>> 3;
        int w = 0;
        for (; w + 4 <= words; w += 4) {
            h0 = referenceMix(h0, referenceWordAt(data, w));
            h1 = referenceMix(h1, referenceWordAt(data, w + 1));
            h2 = referenceMix(h2, referenceWordAt(data, w + 2));
            h3 = referenceMix(h3, referenceWordAt(data, w + 3));
        }
        for (; w < words; w++) {
            h0 = referenceMix(h0, referenceWordAt(data, w));
        }
        int tail = data.length & 7;
        if (tail != 0) {
            long partial = 0L;
            for (int i = 0; i < tail; i++) {
                partial |= (long) (data[(words << 3) + i] & 0xFF) << (i * 8);
            }
            h1 = referenceMix(h1, partial ^ ((long) tail << 56));
        }
        long combined = referenceSplitMix(h0) ^ referenceSplitMix(h1)
                ^ referenceSplitMix(h2) ^ referenceSplitMix(h3) ^ data.length;
        return (int) (combined ^ (combined >>> 32));
    }

    private static long referenceWordAt(byte[] data, int wordIndex) {
        int base = wordIndex << 3;
        return (long) (data[base] & 0xFF)
                | ((long) (data[base + 1] & 0xFF) << 8)
                | ((long) (data[base + 2] & 0xFF) << 16)
                | ((long) (data[base + 3] & 0xFF) << 24)
                | ((long) (data[base + 4] & 0xFF) << 32)
                | ((long) (data[base + 5] & 0xFF) << 40)
                | ((long) (data[base + 6] & 0xFF) << 48)
                | ((long) (data[base + 7] & 0xFF) << 56);
    }

    private static long referenceMix(long hash, long word) {
        return Long.rotateLeft(hash ^ word, 27) * 5L + 0x52DCE729L;
    }

    private static long referenceSplitMix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    @Test
    void fingerprintHandlesTheTailBytes() {
        // Lengths that are not whole words take the tail path; changes there count too.
        byte[] base = patterned(2051);
        int expected = FacetTerrainDriver.fingerprintWords(base);
        assertEquals(expected, FacetTerrainDriver.fingerprintWords(patterned(2051)));
        for (int position : new int[]{2048, 2049, 2050}) {
            byte[] changed = base.clone();
            changed[position] ^= 0x33;
            assertNotEquals(expected, FacetTerrainDriver.fingerprintWords(changed),
                    "tail byte " + position + " changed but the fingerprint did not");
        }
        assertNotEquals(FacetTerrainDriver.fingerprintWords(patterned(2048)),
                FacetTerrainDriver.fingerprintWords(patterned(2051)),
                "different lengths must not collide on this pattern");
    }

    @Test
    void stripHashIsDeterministicForEqualBytes() {
        byte[] data = lightArray();
        assertEquals(FacetTerrainDriver.stripHash(data, 15, 15, 0, 15),
                FacetTerrainDriver.stripHash(lightArray(), 15, 15, 0, 15));
        assertEquals(FacetTerrainDriver.stripHash(data, 0, 0, 0, 0),
                FacetTerrainDriver.stripHash(lightArray(), 0, 0, 0, 0));
    }

    @Test
    void stripHashChangesWithAnyNibbleInsideTheStrip() {
        byte[] data = lightArray();
        // The west plane of an east neighbour (x = 15), a cell in its middle.
        int plane = FacetTerrainDriver.stripHash(data, 15, 15, 0, 15);
        byte[] changed = data.clone();
        setNibble(changed, 15, 3, 7, nibbleAt(changed, 15, 3, 7) ^ 9);
        assertNotEquals(plane, FacetTerrainDriver.stripHash(changed, 15, 15, 0, 15),
                "a changed nibble inside the plane must change the strip hash");
        // The corner column of a diagonal neighbour (x = 0, z = 0), its top cell.
        int column = FacetTerrainDriver.stripHash(data, 0, 0, 0, 0);
        byte[] columnChanged = data.clone();
        setNibble(columnChanged, 0, 15, 0, nibbleAt(columnChanged, 0, 15, 0) ^ 5);
        assertNotEquals(column, FacetTerrainDriver.stripHash(columnChanged, 0, 0, 0, 0),
                "a changed nibble inside the column must change the strip hash");
    }

    @Test
    void stripHashIgnoresNibblesOutsideTheStrip() {
        byte[] data = lightArray();
        int plane = FacetTerrainDriver.stripHash(data, 15, 15, 0, 15);
        byte[] changed = data.clone();
        // x = 14 shares a byte with x = 15 but is not part of the x = 15 plane:
        // the strip reads only its own nibbles, so the neighbour cell's light
        // (which belongs to a different section's strip) cannot leak in.
        setNibble(changed, 14, 5, 3, nibbleAt(changed, 14, 5, 3) ^ 6);
        assertEquals(plane, FacetTerrainDriver.stripHash(changed, 15, 15, 0, 15),
                "a nibble outside the strip must not change the strip hash");
        int column = FacetTerrainDriver.stripHash(data, 0, 0, 0, 0);
        byte[] columnChanged = data.clone();
        setNibble(columnChanged, 1, 15, 0, nibbleAt(columnChanged, 1, 15, 0) ^ 6);
        assertEquals(column, FacetTerrainDriver.stripHash(columnChanged, 0, 0, 0, 0),
                "the column beside the corner column is a different strip");
    }

    @Test
    void stripHashDistinguishesExtents() {
        // Nibble value = x: the x = 0 plane is all zeros, the x = 15 plane all
        // fifteens, the corner column all zeros at a shorter length.
        byte[] data = new byte[2048];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    setNibble(data, x, y, z, x);
                }
            }
        }
        assertNotEquals(FacetTerrainDriver.stripHash(data, 0, 0, 0, 15),
                FacetTerrainDriver.stripHash(data, 15, 15, 0, 15),
                "different planes hold different light and must hash differently");
        assertNotEquals(FacetTerrainDriver.stripHash(data, 0, 0, 0, 15),
                FacetTerrainDriver.stripHash(data, 0, 0, 0, 0),
                "a plane and its corner column differ in extent and content");
    }

    /** A light array whose nibble at (x, y, z) is a varied function of the position. */
    private static byte[] lightArray() {
        byte[] data = new byte[2048];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    setNibble(data, x, y, z, (x * 3 + z * 5 + y * 7) & 15);
                }
            }
        }
        return data;
    }

    private static int nibbleAt(byte[] data, int x, int y, int z) {
        int index = (y << 8) | (z << 4) | x;
        int b = data[index >> 1];
        return (index & 1) == 0 ? b & 15 : (b >> 4) & 15;
    }

    private static void setNibble(byte[] data, int x, int y, int z, int value) {
        int index = (y << 8) | (z << 4) | x;
        if ((index & 1) == 0) {
            data[index >> 1] = (byte) ((data[index >> 1] & 0xF0) | value);
        } else {
            data[index >> 1] = (byte) ((data[index >> 1] & 0x0F) | (value << 4));
        }
    }

    @Test
    void toRawRePreparesTranslucentMetaAfterPostBuildAppend() throws Exception {
        // q-facet-v041-0031: the build task prepares the translucent reduction on the
        // worker thread, but the drain may still append to the buffers afterwards
        // (LittleTiles appends on the render thread, before toRaw). A translucent-layer
        // append must invalidate the prepared reduction - the raw carrier rejects a
        // centroid array whose length disagrees with the final counts - and toRaw must
        // re-prepare against the final counts instead of handing over the stale one.
        MeshBuffers buffers = new MeshBuffers();
        buffers.reset(false, true);
        float[] positions = new float[12];
        int[] uv = new int[4];
        buffers.addGeneralQuad(2, positions, 1, 0, 0, 0, uv, 255, 2200, 2201, 0.50f, 0.51f);
        buffers.prepareTranslucentMeta();
        assertEquals(3, buffers.translucentMeta().centroids().length);

        buffers.addGeneralQuad(2, positions, 1, 0, 0, 0, uv, 255, 2200, 2201, 0.50f, 0.51f);
        assertNull(buffers.translucentMeta(), "translucent general append invalidates");
        SectionGeometryRaw raw = toRaw(buffers);
        assertEquals(6, raw.preparedTranslucent().centroids().length,
                "re-prepared against the appended counts");

        PackedAxisQuad quad = PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 3, 0, 0, 15, 15,
                255, 0, 0, 0, 0);
        buffers.addAxisQuad(2, quad, (short) 0, 1000, 1001, 0.10f, 0.11f);
        assertNull(buffers.translucentMeta(), "translucent axis append invalidates");
        assertEquals(9, toRaw(buffers).preparedTranslucent().centroids().length);

        // Appends on other layers leave the prepared reduction untouched.
        var prepared = buffers.translucentMeta();
        buffers.addGeneralQuad(0, positions, 1, 0, 0, 0, uv, 255, 2000, 2001, 0.40f, 0.41f);
        buffers.addAxisQuad(1, quad, (short) 0, 1100, 1101, 0.30f, 0.31f);
        assertSame(prepared, buffers.translucentMeta());
        assertSame(prepared, toRaw(buffers).preparedTranslucent());
    }

    @Test
    void toRawCarriesTheCornerLightColumnInStoreLayout() throws Exception {
        // R-107, ruling #15648 condition 1: the driver's toRaw handoff must carry the
        // per-corner light column into the raw carrier, in the store's layout - every
        // axis quad's two words in layer order, then every general quad's.
        MeshBuffers buffers = new MeshBuffers();
        buffers.reset(false, true);
        PackedAxisQuad quad = PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 3, 0, 0, 15, 15,
                255, 0, 0, 0, 0);
        buffers.addAxisQuad(0, quad, (short) 0, 1000, 1001, 0.10f, 0.11f);
        buffers.addAxisQuad(0, quad, (short) 0, 1010, 1011, 0.20f, 0.21f);
        buffers.addAxisQuad(1, quad, (short) 0, 1100, 1101, 0.30f, 0.31f);
        float[] positions = new float[12];
        int[] uv = new int[4];
        buffers.addGeneralQuad(0, positions, 1, 0, 0, 0, uv, 255, 2000, 2001, 0.40f, 0.41f);
        buffers.addGeneralQuad(2, positions, 1, 0, 0, 0, uv, 255, 2200, 2201, 0.50f, 0.51f);

        buffers.prepareTranslucentMeta();
        SectionGeometryRaw raw = toRaw(buffers);
        assertSame(buffers.translucentMeta(), raw.preparedTranslucent());
        assertEquals(3, raw.axisQuadCount());
        assertEquals(2, raw.generalQuadCount());
        // earlyS7: the column rides per layer, as references to the buffers' own light
        // arrays - no concatenated copy is materialised on the upload path.
        assertTrue(raw.hasCornerLight(), "the carrier holds the light column");
        for (int layer = 0; layer < 3; layer++) {
            assertSame(buffers.generalWords(layer), raw.generalWords()[layer]);
            assertSame(buffers.axisLightArray(layer), raw.axisLight()[layer],
                    "axis light layer " + layer + " is the buffers' own array");
            assertSame(buffers.generalLightArray(layer), raw.generalLight()[layer],
                    "general light layer " + layer + " is the buffers' own array");
        }
        int[] writtenRuns = new int[10];
        int cursor = 0;
        for (int layer = 0; layer < 3; layer++) {
            int words = raw.axisCounts()[layer] * 2;
            System.arraycopy(raw.axisLight()[layer], 0, writtenRuns, cursor, words);
            cursor += words;
        }
        for (int layer = 0; layer < 3; layer++) {
            int words = raw.generalCounts()[layer] * 2;
            System.arraycopy(raw.generalLight()[layer], 0, writtenRuns, cursor, words);
            cursor += words;
        }
        assertArrayEquals(new int[]{1000, 1001, 1010, 1011, 1100, 1101, 2000, 2001, 2200, 2201},
                writtenRuns, "axis layers first, then general layers, two words per quad");
        assertArrayEquals(buffers.cornerLightColumn(), writtenRuns,
                "the runs the store writes are the buffers' column, in its layout");
        // Q8: the mid-texcoord column rides in the same layout - axis layers first, then
        // general layers, two floats per quad.
        assertArrayEquals(new float[]{0.10f, 0.11f, 0.20f, 0.21f, 0.30f, 0.31f,
                        0.40f, 0.41f, 0.50f, 0.51f},
                raw.midTexCoords(), "axis layers first, then general layers, two floats per quad");
        assertArrayEquals(buffers.midTexCoordColumn(), raw.midTexCoords(),
                "the carrier holds the buffers' concatenated mid column itself");
    }

    // ------------------------------------------------------------------
    // Bundle M (R4-20 / R4-22): the scheduleBuilds top-K selection and the
    // block-entity index's containment rule.
    // ------------------------------------------------------------------

    /** The driver's section-key packing, mirrored so tests can name sections. */
    private static long sectionKey(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 42) | ((long) (z & 0x3FFFFF) << 20) | (y & 0xFFFFF);
    }

    @Test
    void pickNearestBuildsTakesTheNearestUpToTheLimit() {
        LongOpenHashSet dirty = new LongOpenHashSet();
        dirty.add(sectionKey(4, 0, 0));
        dirty.add(sectionKey(2, 0, 0));
        dirty.add(sectionKey(0, 0, 0));
        dirty.add(sectionKey(1, 0, 0));
        long[] keys = new long[12];
        double[] distances = new double[12];
        // Camera at section (0,0,0)'s centre: distances grow with the section's x.
        int picks = FacetTerrainDriver.pickNearestBuilds(dirty, new Long2LongOpenHashMap(),
                new LongOpenHashSet(), 100L, 8, 8, 8, 2, keys, distances);
        assertEquals(2, picks);
        assertEquals(sectionKey(0, 0, 0), keys[0]);
        assertEquals(sectionKey(1, 0, 0), keys[1]);
        assertTrue(distances[0] < distances[1], "ascending by distance");
    }

    @Test
    void pickNearestBuildsNeverGivesASlotToACooledDownSection() {
        LongOpenHashSet dirty = new LongOpenHashSet();
        dirty.add(sectionKey(0, 0, 0));
        dirty.add(sectionKey(1, 0, 0));
        dirty.add(sectionKey(2, 0, 0));
        long[] keys = new long[12];
        double[] distances = new double[12];
        // The nearest section is on refusal cooldown past this frame; the second's
        // cooldown has expired, so it is schedulable again.
        Long2LongOpenHashMap starved = new Long2LongOpenHashMap();
        starved.put(sectionKey(0, 0, 0), 101L);
        starved.put(sectionKey(1, 0, 0), 100L);
        int picks = FacetTerrainDriver.pickNearestBuilds(dirty, starved,
                new LongOpenHashSet(), 100L, 8, 8, 8, 12, keys, distances);
        assertEquals(2, picks);
        assertEquals(sectionKey(1, 0, 0), keys[0]);
        assertEquals(sectionKey(2, 0, 0), keys[1]);
    }

    @Test
    void pickNearestBuildsNeverGivesASlotToAnInFlightSection() {
        // Merge composition pin (bundle M x R2-7): a section re-dirtied while its
        // build is in flight stays in dirty but must not be re-issued, and it must
        // not consume a window slot either - the selection reaches past it to the
        // next nearest schedulable section, as the sorted walk's continue did.
        LongOpenHashSet dirty = new LongOpenHashSet();
        dirty.add(sectionKey(0, 0, 0));
        dirty.add(sectionKey(1, 0, 0));
        dirty.add(sectionKey(2, 0, 0));
        long[] keys = new long[12];
        double[] distances = new double[12];
        LongOpenHashSet inFlight = new LongOpenHashSet();
        inFlight.add(sectionKey(0, 0, 0));
        int picks = FacetTerrainDriver.pickNearestBuilds(dirty, new Long2LongOpenHashMap(),
                inFlight, 100L,
                8, 8, 8, 2, keys, distances);
        assertEquals(2, picks);
        assertEquals(sectionKey(1, 0, 0), keys[0]);
        assertEquals(sectionKey(2, 0, 0), keys[1]);
    }

    @Test
    void pickNearestBuildsPrefersInFrustumSectionsOverNearerOffFrustumOnes() {
        // D-7 (q-facet-v040-0152): with a frustum predicate, a farther visible
        // section takes the frame's slots ahead of nearer sections behind the
        // camera; off-frustum sections still fill the slots the view does not
        // need, nearest first among themselves.
        LongOpenHashSet dirty = new LongOpenHashSet();
        dirty.add(sectionKey(0, 0, 0)); // nearest, off-frustum
        dirty.add(sectionKey(1, 0, 0)); // near, off-frustum
        dirty.add(sectionKey(6, 0, 0)); // far, in frustum
        dirty.add(sectionKey(4, 0, 0)); // mid, in frustum
        long[] keys = new long[12];
        double[] distances = new double[12];
        java.util.function.LongPredicate inFrustum =
                k -> k == sectionKey(6, 0, 0) || k == sectionKey(4, 0, 0);
        int picks = FacetTerrainDriver.pickNearestBuilds(dirty, new Long2LongOpenHashMap(),
                new LongOpenHashSet(), 100L, 8, 8, 8, 3, keys, distances,
                inFrustum);
        assertEquals(3, picks);
        assertEquals(sectionKey(4, 0, 0), keys[0], "nearest visible first");
        assertEquals(sectionKey(6, 0, 0), keys[1], "then the farther visible one");
        assertEquals(sectionKey(0, 0, 0), keys[2],
                "the nearest off-frustum section fills the leftover slot");
    }

    @Test
    void pickNearestBuildsMatchesTheSortedWalkOracle() {
        // The oracle is the old form: every schedulable key, stable-sorted by distance
        // over the set's own iteration order, first `limit` taken. Random sections on a
        // coarse grid (ties included) with a random cooled-down subset.
        java.util.Random random = new java.util.Random(20261201L);
        for (int trial = 0; trial < 3; trial++) {
            LongOpenHashSet dirty = new LongOpenHashSet();
            Map<Long, int[]> coords = new java.util.HashMap<>();
            Map<Long, Long> starved = new java.util.HashMap<>();
            for (int i = 0; i < 200; i++) {
                int x = random.nextInt(9) - 4;
                int y = random.nextInt(4);
                int z = random.nextInt(9) - 4;
                long k = sectionKey(x, y, z);
                dirty.add(k);
                coords.put(k, new int[]{x, y, z});
                if (random.nextInt(5) == 0) {
                    starved.put(k, 500L + random.nextInt(50));
                }
            }
            long frame = 520L;
            double camX = 8, camY = 8, camZ = 8;
            java.util.List<Long> oracle = new java.util.ArrayList<>();
            for (long k : dirty) {
                Long until = starved.get(k);
                if (until != null && until > frame) {
                    continue;
                }
                oracle.add(k);
            }
            oracle.sort((a, b) -> Double.compare(
                    oracleDistance(coords.get(a), camX, camY, camZ),
                    oracleDistance(coords.get(b), camX, camY, camZ)));
            Long2LongOpenHashMap starvedPrimitive = new Long2LongOpenHashMap();
            // Not starvedPrimitive::put as a method reference: sourced from a
            // Map<Long, Long>, it would bind the deprecated boxed put(Long, Long).
            starved.forEach((key, until) -> starvedPrimitive.put(key.longValue(), until.longValue()));
            long[] keys = new long[12];
            double[] distances = new double[12];
            int picks = FacetTerrainDriver.pickNearestBuilds(dirty, starvedPrimitive,
                    new LongOpenHashSet(), frame, camX, camY, camZ, 12, keys, distances);
            int expected = Math.min(12, oracle.size());
            assertEquals(expected, picks, "trial " + trial);
            for (int i = 0; i < expected; i++) {
                assertEquals((long) oracle.get(i), keys[i], "trial " + trial + " pick " + i);
                assertEquals(oracleDistance(coords.get(keys[i]), camX, camY, camZ),
                        distances[i], 0.0, "trial " + trial + " distance " + i);
            }
        }
    }

    private static double oracleDistance(int[] section, double camX, double camY, double camZ) {
        double dx = section[0] * 16.0 + 8.0 - camX;
        double dy = section[1] * 16.0 + 8.0 - camY;
        double dz = section[2] * 16.0 + 8.0 - camZ;
        return dx * dx + dy * dy + dz * dz;
    }

    @Test
    void pickNearestBuildsHandlesZeroLimitAndEmptySet() {
        long[] keys = new long[12];
        double[] distances = new double[12];
        assertEquals(0, FacetTerrainDriver.pickNearestBuilds(
                new LongOpenHashSet(), new Long2LongOpenHashMap(), new LongOpenHashSet(), 0L,
                0, 0, 0, 12, keys, distances));
        LongOpenHashSet dirty = new LongOpenHashSet();
        dirty.add(sectionKey(0, 0, 0));
        assertEquals(0, FacetTerrainDriver.pickNearestBuilds(
                dirty, new Long2LongOpenHashMap(), new LongOpenHashSet(), 0L,
                0, 0, 0, 0, keys, distances));
    }

    // ------------------------------------------------------------------
    // Warmrise W1: the build supply's fan-out brakes (W1-1/W1-2), the
    // never-built ghost purge (W1-3), the snapshot budget cap and the
    // zero-allocation strip hash (W1-4), the supply split readouts (W1-5).
    // ------------------------------------------------------------------

    @Test
    void markAreaFullColumnArrivalForAnUnseenColumnAddsNothing() {
        // W1-1: the vanilla chunk-arrival notification reports one whole new
        // column as a full-height block area. For a column the loaded-set diff
        // has never registered, the neighbour expansion would re-queue the
        // eight already-resident neighbour columns wholesale (the measured
        // 4.6x supply amplification); the column's own sections are the
        // diff's seat, so nothing is queued here at all.
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(0, 0, 0, 15, 255, 15, false);
        assertEquals(0, longSet(driver, "dirty").size(),
                "a brand-new column's arrival queues no neighbour fan-out");
    }

    @Test
    void markAreaExpandedFullColumnArrivalForAnUnseenColumnAddsNothing() {
        // RenderGlobal.markBlockRangeForRenderUpdate expands (cx<<4, 0, cz<<4, cx<<4+15, 256, cz<<4+15)
        // by +-1 block before calling markBlocksForUpdate; live chunk arrivals reach
        // scheduleRebuildForBlockArea as (-1, -1, -1, 16, 257, 16) for column (0, 0).
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(-1, -1, -1, 16, 257, 16, false);
        assertEquals(0, longSet(driver, "dirty").size(),
                "RenderGlobal +-1-expanded chunk arrival for an unseen column must be suppressed");
    }

    @Test
    void markAreaExpandedFullColumnResendForAKnownColumnExpandsToNeighbours() {
        // Diff-mode seat shape: in event mode (the default since final-form
        // Step 1) a full-column box is a chunk notification the residency
        // events already applied, and the seat suppresses it instead.
        assumeFalse(FacetTerrainDriver.EVENT_RESIDENCY, "probe on: the diff seat does not run");
        FacetTerrainDriver driver = driverWithPresentShell();
        longSet(driver, "loadedChunkColumns")
                .add(net.minecraft.util.math.ChunkPos.asLong(0, 0));
        driver.scheduleRebuildForBlockArea(-1, -1, -1, 16, 257, 16, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertTrue(dirty.contains(key(-1, 0, 0)), "the low neighbour column joins");
        assertTrue(dirty.contains(key(1, 0, 0)), "the high neighbour column joins");
        assertTrue(dirty.contains(key(0, 1, 0)), "the column's own sections join");
        assertEquals(18, dirty.size(),
                "the 3x3 columns over the shell's two section heights");
    }

    @Test
    void markAreaFullColumnResendForAKnownColumnExpandsToNeighbours() {
        // Diff-mode seat shape, like the expanded form above.
        assumeFalse(FacetTerrainDriver.EVENT_RESIDENCY, "probe on: the diff seat does not run");
        // W1-1: a full-column call for a column the diff already knows (a
        // re-send, not an arrival) keeps the expansion exactly as before.
        FacetTerrainDriver driver = driverWithPresentShell();
        longSet(driver, "loadedChunkColumns")
                .add(net.minecraft.util.math.ChunkPos.asLong(0, 0));
        driver.scheduleRebuildForBlockArea(0, 0, 0, 15, 255, 15, false);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertTrue(dirty.contains(key(-1, 0, 0)), "the low neighbour column joins");
        assertTrue(dirty.contains(key(1, 0, 0)), "the high neighbour column joins");
        assertTrue(dirty.contains(key(0, 1, 0)), "the column's own sections join");
        assertEquals(18, dirty.size(),
                "the 3x3 columns over the shell's two section heights");
    }

    @Test
    void markAreaTallPartialAreaIsNeverSuppressed() {
        // W1-1: only the exact full-column shape is an arrival. A tall area
        // that is not block-aligned on every axis (here minX = 1) is a
        // genuine edit shape and keeps the expansion even for a column the
        // diff has not registered.
        FacetTerrainDriver driver = driverWithPresentShell();
        driver.scheduleRebuildForBlockArea(1, 0, 0, 15, 255, 15, false);
        assertFalse(longSet(driver, "dirty").isEmpty(),
                "a partial area is never mistaken for a chunk arrival");
    }

    @Test
    void vanishFanOutRequeuesOnlyTheSixFaceNeighbours() {
        // W1-2: a section that emptied inside its still-loaded column
        // re-queues the six face neighbours only. The diagonal neighbours
        // share no face with it and stay out even when present and resident.
        FacetTerrainDriver driver = driverWithPresentShell();
        LongOpenHashSet resident = longSet(driver, "resident");
        // Every neighbour of (0, 1, 0) the shell holds, diagonals included.
        for (int x = -1; x <= 1; x++) {
            for (int y = 0; y <= 1; y++) {
                for (int z = -1; z <= 1; z++) {
                    if (x != 0 || y != 1 || z != 0) {
                        resident.add(key(x, y, z));
                    }
                }
            }
        }
        int requeued = driver.requeueFaceNeighbours(0, 1, 0);
        LongOpenHashSet dirty = longSet(driver, "dirty");
        assertEquals(5, requeued, "the +Y face neighbour is outside the shell");
        assertEquals(5, dirty.size());
        assertTrue(dirty.contains(key(1, 1, 0)));
        assertTrue(dirty.contains(key(-1, 1, 0)));
        assertTrue(dirty.contains(key(0, 0, 0)));
        assertTrue(dirty.contains(key(0, 1, 1)));
        assertTrue(dirty.contains(key(0, 1, -1)));
        assertFalse(dirty.contains(key(1, 1, 1)), "a diagonal shares no face");
        assertFalse(dirty.contains(key(1, 0, 0)), "a diagonal shares no face");
    }

    @Test
    void vanishFanOutIsGatedOnTheColumnStayingLoaded() throws Exception {
        // W1-2's other half, pinned at the source like the R2-7 pin: the
        // diff consults loadedChunkColumns before fanning out, so a vanish
        // caused by the column unloading itself re-queues nothing - the
        // neighbours are at the view's edge and unload right behind it.
        String source = readMainSource(
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        int seat = source.indexOf("private void diffLoadedSections");
        assertTrue(seat >= 0);
        String body = source.substring(seat, seat + 9000);
        assertTrue(body.contains("loadedChunkColumns.contains"),
                "the vanish fan-out is gated on the column staying loaded");
        assertTrue(body.contains("requeueFaceNeighbours(x, y, z)"),
                "the fan-out goes through the six-face seat");
    }

    @Test
    void purgeVanishedGhostsDropsNeverBuiltQueueEntries() {
        // W1-3: a section queued at the view edge and unloaded before its
        // build ever issued is a ghost. The purge takes it out of dirty
        // (with its age and cooldown stamps) and out of pending (cancelled),
        // while a queued section that is still present is untouched.
        FacetTerrainDriver driver = driverWithPresentShell();
        LongOpenHashSet dirty = longSet(driver, "dirty");
        long live = key(0, 0, 0);
        long ghost = key(9, 9, 9);
        long ghostPending = key(10, 9, 9);
        dirty.add(live);
        dirty.add(ghost);
        @SuppressWarnings("unchecked")
        Long2ObjectMap<CompletableFuture<MeshBuffers>> pending =
                (Long2ObjectMap<CompletableFuture<MeshBuffers>>) field(driver, "pending");
        pending.put(ghostPending, CompletableFuture.completedFuture(null));
        Long2LongOpenHashMap since =
                (Long2LongOpenHashMap) field(driver, "dirtySinceFrame");
        since.put(ghost, 3L);
        Long2LongOpenHashMap starved =
                (Long2LongOpenHashMap) field(driver, "starvedUntil");
        starved.put(ghost, 999L);

        int purged = driver.purgeVanishedGhosts();

        assertEquals(2, purged);
        assertTrue(dirty.contains(live), "a present section keeps its queue seat");
        assertFalse(dirty.contains(ghost), "the ghost leaves the queue");
        assertFalse(since.containsKey(ghost), "the ghost's age stamp goes with it");
        assertFalse(starved.containsKey(ghost), "the ghost's cooldown goes with it");
        assertTrue(pending.isEmpty(), "the ghost's pending build is cancelled out");
    }

    @Test
    void deferredWarmupSpendsTheSameBudgetAsASubmittedSnapshot() {
        for (int residents : new int[] {0, 255, 256}) {
            long budget = FacetTerrainDriver.snapshotBudgetNanos(residents);
            assertTrue(FacetTerrainDriver.snapshotAttemptAllowed(0, budget, residents));
            assertTrue(FacetTerrainDriver.snapshotAttemptAllowed(1, budget - 1, residents));
            assertFalse(FacetTerrainDriver.snapshotAttemptAllowed(1, budget, residents));
            assertFalse(FacetTerrainDriver.snapshotAttemptAllowed(2, budget + 1, residents));
        }
    }

    @Test
    void snapshotFrameCapKeepsTheFullRateWhileLoadingIn() {
        // W1-4: the initial fill streams at the full count cap; once the
        // world is loaded the flight cap applies and the wall budget bounds.
        assertEquals(12, FacetTerrainDriver.snapshotFrameCap(0));
        assertEquals(12, FacetTerrainDriver.snapshotFrameCap(255));
        assertEquals(4, FacetTerrainDriver.snapshotFrameCap(256));
        assertEquals(4, FacetTerrainDriver.snapshotFrameCap(4096));
    }

    @Test
    void snapshotBudgetBoundsTheLoadInPhaseToo() {
        // q-facet-v040-0842: the wall budget used to be checked only once the
        // world was loaded (resident >= 256), leaving join frames to pay the
        // full count cap of cold fills unbounded (one join frame measured
        // 1713 ms inside stAsync). Load-in now has its own, larger budget on
        // the same 256-resident boundary as the count cap, and it must stay
        // strictly above the flight budget so the initial fill still streams.
        assertTrue(FacetTerrainDriver.snapshotBudgetNanos(0)
                > FacetTerrainDriver.snapshotBudgetNanos(256));
        assertEquals(FacetTerrainDriver.snapshotBudgetNanos(0),
                FacetTerrainDriver.snapshotBudgetNanos(255));
        assertEquals(FacetTerrainDriver.snapshotBudgetNanos(256),
                FacetTerrainDriver.snapshotBudgetNanos(4096));
        assertTrue(FacetTerrainDriver.snapshotBudgetNanos(256) > 0L);
    }

    @Test
    void stripHashMatchesTheAllocatingReference() {
        // W1-4: the reused-scratch form must produce bit-identical values to
        // the allocating form it replaced - the fingerprint is a recorded
        // change detector, so a silent value change would re-dirty every
        // resident section once and read as a light change. The widest
        // extent also walks the scratch's growth path.
        byte[] data = lightArray();
        for (int[] extent : new int[][]{{15, 15, 0, 15}, {0, 0, 0, 0},
                {0, 15, 0, 15}, {3, 12, 2, 9}, {0, 0, 0, 15}}) {
            assertEquals(referenceStripHash(data, extent[0], extent[1], extent[2], extent[3]),
                    FacetTerrainDriver.stripHash(data, extent[0], extent[1], extent[2], extent[3]),
                    "extent " + java.util.Arrays.toString(extent));
        }
    }

    /** The pre-W1-4 allocating strip hash, kept as the value oracle. */
    private static int referenceStripHash(byte[] data, int x0, int x1, int z0, int z1) {
        int cells = 16 * (x1 - x0 + 1) * (z1 - z0 + 1);
        byte[] packed = new byte[(cells + 1) >>> 1];
        int i = 0;
        for (int y = 0; y < 16; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    int index = (y << 8) | (z << 4) | x;
                    int b = data[index >> 1];
                    int nibble = (index & 1) == 0 ? b & 15 : (b >> 4) & 15;
                    if ((i & 1) == 0) {
                        packed[i >> 1] = (byte) nibble;
                    } else {
                        packed[i >> 1] |= (byte) (nibble << 4);
                    }
                    i++;
                }
            }
        }
        return FacetTerrainDriver.fingerprintWords(packed);
    }

    @Test
    void setupStatsDrainLineCarriesTheWarmriseSupplySplit() {
        // W1-5: the acceptance leg reads the suppressed arrivals, the vanish
        // share and the ghost purge as their own keys on the stats line.
        FacetTerrainDriver.SetupStats stats = new FacetTerrainDriver.SetupStats();
        stats.noteFrame(false, 0, 0, 0, 0, 0);
        stats.noteMarkAreaSuppressed();
        stats.noteVanishRequeued(7);
        stats.noteDirtyPurged(4);
        String line = stats.drainLine(0L, 0L);
        assertTrue(line.contains("markAreaCalls=1"), line);
        assertTrue(line.contains("markAreaSuppressed=1"), line);
        assertTrue(line.contains("vanishRequeued=7"), line);
        assertTrue(line.contains("dirtyPurged=4"), line);
        assertNull(stats.drainLine(0L, 0L), "the drain reset the window");
    }

    @Test
    void renderBoxContainmentIsTheExactCellTest() {
        // Section (2, 3, -1) spans x [32,48], y [48,64], z [-16,0].
        assertTrue(FacetTerrainDriver.renderBoxContainedInSection(
                new net.minecraft.util.math.AxisAlignedBB(32, 48, -16, 48, 64, 0), 2, 3, -1),
                "a box equal to the cell is contained");
        assertTrue(FacetTerrainDriver.renderBoxContainedInSection(
                new net.minecraft.util.math.AxisAlignedBB(33, 49, -15, 47, 63, -1), 2, 3, -1),
                "a box inside the cell is contained");
        assertFalse(FacetTerrainDriver.renderBoxContainedInSection(
                new net.minecraft.util.math.AxisAlignedBB(32, 48, -16, 48.5, 64, 0), 2, 3, -1),
                "spilling past the high face is not contained");
        assertFalse(FacetTerrainDriver.renderBoxContainedInSection(
                new net.minecraft.util.math.AxisAlignedBB(32, 47.5, -16, 48, 64, 0), 2, 3, -1),
                "spilling below the low face is not contained");
        assertFalse(FacetTerrainDriver.renderBoxContainedInSection(
                net.minecraft.tileentity.TileEntity.INFINITE_EXTENT_AABB, 2, 3, -1),
                "the infinite box is never contained");
        assertFalse(FacetTerrainDriver.renderBoxContainedInSection(null, 2, 3, -1),
                "a null box cannot be proven contained");
    }

    private static SectionGeometryRaw toRaw(MeshBuffers buffers) throws Exception {
        Method toRaw = FacetTerrainDriver.class.getDeclaredMethod("toRaw", MeshBuffers.class);
        toRaw.setAccessible(true);
        return (SectionGeometryRaw) toRaw.invoke(null, buffers);
    }

    private static byte[] patterned(int length) {
        byte[] data = new byte[length];
        for (int i = 0; i < length; i++) {
            data[i] = (byte) (i * 31 + (i >>> 3));
        }
        return data;
    }

    // ------------------------------------------------------------------
    // Execution counterparts of the structural pins above (#451 conversion)

    @Test
    void drainSurfacesAnExceptionalBuildAndCountsIt() throws Exception {
        // The drain seat itself, not its source text: an exception-completed
        // pending build is removed, counted exceptional, and its own error
        // reaches the failure surface the census/debug strings read.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2);
        org.soutalab.facet.vulkan.FacetBackend previous =
                org.soutalab.facet.vulkan.FacetBackends.current();
        org.soutalab.facet.vulkan.FacetBackends.install(new DrainBackend());
        try {
            setFieldValue(driver, "scheduler", scheduler);
            @SuppressWarnings("unchecked")
            Map<Long, CompletableFuture<?>> pending =
                    (Map<Long, CompletableFuture<?>>) field(driver, "pending");
            CompletableFuture<MeshBuffers> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("mesh blew up"));
            pending.put(key(2, 0, 2), failed);
            Method drain = FacetTerrainDriver.class.getDeclaredMethod("drainFinishedBuilds");
            drain.setAccessible(true);
            drain.invoke(driver);
            assertTrue(pending.isEmpty(), "the exceptional build drained");
            String line = driver.censusLine();
            assertTrue(line.contains("buildFailuresExceptional=1"), line);
            assertTrue(line.contains("buildFailureTypes=1"), line);
            assertTrue(line.contains(
                    "buildFailureTop=java.lang.IllegalStateException:1"), line);
            BuildFailureSurface surface =
                    (BuildFailureSurface) field(driver, "buildFailureSurface");
            assertTrue(surface.detailLines().stream()
                            .anyMatch(l -> l.contains("IllegalStateException")),
                    "the detail lines carry the dropped build's own error: "
                            + surface.detailLines());
        } finally {
            org.soutalab.facet.vulkan.FacetBackends.install(previous);
            scheduler.close();
        }
    }

    @Test
    void scheduleBuildsLeavesAnInFlightSectionQueuedAndUntouched() throws Exception {
        // R2-7 executed: a re-dirtied section whose build is still in flight
        // is not issued a second build; it stays dirty and the in-flight
        // future keeps its pending seat.
        FacetTerrainDriver driver = driverWithPresentShell();
        long k = key(0, 0, 0);
        CompletableFuture<MeshBuffers> inFlight = new CompletableFuture<>();
        @SuppressWarnings("unchecked")
        Map<Long, CompletableFuture<?>> pending =
                (Map<Long, CompletableFuture<?>>) field(driver, "pending");
        pending.put(k, inFlight);
        longSet(driver, "dirty").add(k);
        Method schedule = FacetTerrainDriver.class.getDeclaredMethod(
                "scheduleBuilds", double.class, double.class, double.class);
        schedule.setAccessible(true);
        schedule.invoke(driver, 8.0, 8.0, 8.0);
        assertSame(inFlight, pending.get(k),
                "the in-flight future was not overwritten by a second issue");
        assertTrue(longSet(driver, "dirty").contains(k),
                "the section stays dirty for the frame after the drain");
    }

    @Test
    void setWorldCancelsPendingBuildsAndClearsTheirGenerationStamps() throws Exception {
        // The world-reset half of the generation-stamp wiring, executed:
        // pending builds are discarded (cancelled) and their stamps go with
        // them, so no old-world build can drain into the new world.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        long k = key(1, 0, 1);
        CompletableFuture<MeshBuffers> inFlight = new CompletableFuture<>();
        @SuppressWarnings("unchecked")
        Map<Long, CompletableFuture<?>> pending =
                (Map<Long, CompletableFuture<?>>) field(driver, "pending");
        pending.put(k, inFlight);
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap generations =
                (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap)
                        field(driver, "pendingBuildGenerations");
        generations.put(k, 3);
        driver.setWorld(org.soutalab.facet.vulkan.TestInstances.allocate(
                net.minecraft.client.multiplayer.WorldClient.class));
        assertTrue(inFlight.isCancelled(), "setWorld discards the pending build");
        assertTrue(pending.isEmpty(), "pending is cleared with the world");
        assertTrue(generations.isEmpty(), "the generation stamps are cleared too");
    }

    @Test
    void driverClassOffersNoVanillaNotificationEntryPoint() {
        // P0-1 by class resolution rather than source text: no method on the
        // driver answers to the old all-sections notification name, while
        // reload() - the one remaining all-sections trigger - exists.
        boolean reloadPresent = false;
        for (Method method : FacetTerrainDriver.class.getDeclaredMethods()) {
            assertFalse(method.getName().equals("scheduleTerrainUpdate"),
                    "the notification entry point itself is gone");
            reloadPresent |= method.getName().equals("reload");
        }
        assertTrue(reloadPresent, "reload() remains the explicit all-sections seat");
    }

}
