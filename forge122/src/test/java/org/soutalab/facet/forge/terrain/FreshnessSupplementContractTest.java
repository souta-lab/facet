package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DS FRESHNESS supplement (DS-AUDIT-FRESHNESS-2026-12-01) remainders F-5 and F-7,
 * plus the source pin for F-3's already-landed half. F-5: the drain's LittleTiles
 * appends register sprites after the frame's texture-cell push (which runs inside
 * ensureBuildSide, before the drain), so the table went out missing the indices the
 * same frame's uploads reference; the driver now pushes again after the drain. F-7:
 * a build future cancelled while its supplier was running had its checked-out
 * {@link MeshBuffers} dropped with the refused completion - the scheduler now
 * guarantees the checkout on every completion path, and the driver's two discard
 * seats return an already-finished build's buffers synchronously.
 * <p>
 * Structural pins (AGENTS.md: source-string grep only where the code's shape itself
 * is the contract): the sprite-index rebuild's re-arm placement inside the
 * world-bound {@code ensureBuildSide}, the post-drain push's ordering inside
 * {@code setupTerrain} (a live world/atlas seat), and the exactly-one-direct-cancel
 * census over the driver. The execution tests drive the seats that can run
 * offline: the scheduler/driver discard paths, {@code setWorld}'s discard and
 * re-arm, {@code reload}'s dirtying, and {@code setupTerrain}'s no-world return.
 */
class FreshnessSupplementContractTest {

    private static final Path DRIVER = Path.of(
            "src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");

    private static String read(Path relative) throws IOException {
        Path moduleRelative = Path.of("forge122").resolve(relative);
        Path path = Files.exists(relative) ? relative : moduleRelative;
        return Files.readString(path, StandardCharsets.UTF_8);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int i = text.indexOf(needle); i >= 0; i = text.indexOf(needle, i + 1)) {
            count++;
        }
        return count;
    }

    private static void setFieldValue(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /** F-3's landed half: the one seat that replaces the sprite index re-arms the push. */
    @Test
    void spriteIndexRebuildRearmsTheTextureCellPush() throws IOException {
        String driver = read(DRIVER);
        int rebuild = driver.indexOf("spriteIndex = new AtlasSpriteIndex();");
        int rearm = driver.indexOf("pushedTextureCellCount = -1;", rebuild);
        assertTrue(rebuild >= 0 && rearm > rebuild,
                "rebuilding the sprite index must reset the pushed-cell count so the next"
                        + " ensureBuildSide re-pushes the renumbered table");
    }

    /** F-5: setupTerrain pushes the cell table again after the drain, before issuing builds. */
    @Test
    void setupTerrainPushesTheTextureCellTableAgainAfterTheDrain() throws IOException {
        String driver = read(DRIVER);
        int seat = driver.indexOf("public void setupTerrain(");
        int drain = driver.indexOf("drainFinishedBuilds();", seat);
        int push = driver.indexOf("pushTextureCellTableIfGrown();", drain);
        int schedule = driver.indexOf("scheduleBuilds(cameraX, cameraY, cameraZ);", seat);
        assertTrue(seat >= 0 && drain > seat && push > drain && schedule > push,
                "the post-drain push must sit between the drain and scheduleBuilds so the"
                        + " frame's draws see the indices the drain registered");
        assertEquals(2, occurrences(driver, "pushTextureCellTableIfGrown();"),
                "the push has exactly two call sites: ensureBuildSide and post-drain");
    }

    /** F-7: a build cancelled while its supplier is meshing returns its buffers. */
    @Test
    void buildCancelledWhileMeshingReturnsItsBuffers() throws Exception {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        try (TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2)) {
            MeshBuffers pooled = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            scheduler.releaseBuffers(pooled);

            LatchData data = new LatchData();
            CompletableFuture<MeshBuffers> inFlight =
                    scheduler.build(data.snapshot(), data, MesherOptions.PACK_OFF);
            assertTrue(data.entered.await(30, TimeUnit.SECONDS),
                    "the build reached the mesher with its buffers checked out");
            assertTrue(inFlight.cancel(false), "the in-flight build accepts the cancel");
            data.release.countDown();
            awaitIdle(scheduler);

            MeshBuffers again = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            assertSame(pooled, again,
                    "the cancelled build's buffers came back to the pool instead of"
                            + " being dropped with the refused completion");
            scheduler.releaseBuffers(again);
        }
    }

    /** F-7: a build cancelled while queued checks nothing out and strands nothing. */
    @Test
    void buildCancelledWhileQueuedStrandsNoBuffers() throws Exception {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        try (TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2)) {
            MeshBuffers pooled = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            scheduler.releaseBuffers(pooled);

            CountDownLatch busy = new CountDownLatch(2);
            CountDownLatch block = new CountDownLatch(1);
            Runnable hog = () -> {
                busy.countDown();
                try {
                    block.await(30, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            };
            scheduler.meshExecutor().execute(hog);
            scheduler.meshExecutor().execute(hog);
            assertTrue(busy.await(30, TimeUnit.SECONDS), "both mesh workers are occupied");

            CompletableFuture<MeshBuffers> queued =
                    scheduler.build(snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF);
            assertTrue(queued.cancel(false), "the queued build accepts the cancel");
            block.countDown();
            awaitIdle(scheduler);

            MeshBuffers again = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            assertSame(pooled, again, "the queued-then-cancelled build stranded no buffers");
            scheduler.releaseBuffers(again);
        }
    }

    /** F-7: the driver's discard seat returns an already-finished build's buffers. */
    @Test
    void discardedCompletedBuildReturnsItsBuffers() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        try (TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2)) {
            setFieldValue(driver, "scheduler", scheduler);
            CompletableFuture<MeshBuffers> done = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF);
            MeshBuffers carried = done.get(30, TimeUnit.SECONDS);

            driver.discardPendingBuild(done);

            MeshBuffers again = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            assertSame(carried, again,
                    "discarding a finished build returns the buffers it was carrying");
            scheduler.releaseBuffers(again);
        }
    }

    /** F-7: discarding a running build cancels it; the scheduler guarantee returns the buffers. */
    @Test
    void discardedRunningBuildReturnsItsBuffersThroughTheScheduler() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        try (TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2)) {
            setFieldValue(driver, "scheduler", scheduler);
            MeshBuffers pooled = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            scheduler.releaseBuffers(pooled);

            LatchData data = new LatchData();
            CompletableFuture<MeshBuffers> inFlight =
                    scheduler.build(data.snapshot(), data, MesherOptions.PACK_OFF);
            assertTrue(data.entered.await(30, TimeUnit.SECONDS),
                    "the build reached the mesher with its buffers checked out");
            driver.discardPendingBuild(inFlight);
            assertTrue(inFlight.isCancelled(), "the discard cancels the running build");
            data.release.countDown();
            awaitIdle(scheduler);

            MeshBuffers again = scheduler.build(
                    snap, new SectionMesherTest.Stub(), MesherOptions.PACK_OFF)
                    .get(30, TimeUnit.SECONDS);
            assertSame(pooled, again,
                    "the running build's buffers came back when its completion was refused");
            scheduler.releaseBuffers(again);
        }
    }

    /** F-7: every pending-future discard in the driver goes through the returning helper. */
    @Test
    void pendingDiscardsGoThroughTheBufferReturningHelper() throws IOException {
        String driver = read(DRIVER);
        assertEquals(1, occurrences(driver, ".cancel(false)"),
                "only the discard helper cancels a pending future directly");
        assertTrue(driver.contains("discardPendingBuild(future);"),
                "the world-switch seat discards through the helper");
        assertTrue(driver.contains("discardPendingBuild(stale);"),
                "the vanished-section seat discards through the helper");
    }

    private static void awaitIdle(TerrainBuildScheduler scheduler) throws Exception {
        ThreadPoolExecutor pool = (ThreadPoolExecutor) scheduler.meshExecutor();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (System.nanoTime() < deadline) {
            if (pool.getActiveCount() == 0 && pool.getQueue().isEmpty()) {
                return;
            }
            Thread.sleep(10);
        }
        throw new AssertionError("the mesh pool did not go idle");
    }

    /**
     * A face-data table whose first {@code isAir} call blocks until the test opens the
     * release latch: the mesher is then provably inside the build, past the checkout,
     * when the test cancels. Every state is non-air with no quads, so once released the
     * mesh completes immediately with empty buffers.
     */
    private static final class LatchData implements BlockFaceData {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        private final WorldSectionSnapshot snapshot = new WorldSectionSnapshot();

        LatchData() {
            snapshot.fill(0, 0, 0);
            for (int i = 0; i < 8; i++) {
                snapshot.setCell(i, 1, 0, 0, 0);
            }
        }

        WorldSectionSnapshot snapshot() {
            return snapshot;
        }

        @Override
        public boolean isAir(int state) {
            entered.countDown();
            try {
                release.await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return state == AIR;
        }

        @Override
        public boolean isFullCube(int state) {
            return false;
        }

        @Override
        public boolean occludes(int state, int dir) {
            return false;
        }

        @Override
        public boolean cullsSameState(int state) {
            return false;
        }

        @Override
        public int sameBlockCullGroup(int state) {
            return 0;
        }

        @Override
        public int liquidMaterialGroup(int state) {
            return 0;
        }

        @Override
        public int layer(int state) {
            return 0;
        }

        @Override
        public int faceTexture(int state, int dir) {
            return 0;
        }

        @Override
        public int faceCell(int state, int dir) {
            return 0;
        }

        @Override
        public void spriteRect(int textureIndex, float[] out) {
            out[0] = 0;
            out[1] = 0;
            out[2] = 1;
            out[3] = 1;
        }

        @Override
        public int faceTintIndex(int state, int dir) {
            return -1;
        }

        @Override
        public boolean faceEscapesToGeneral(int state, int dir) {
            return false;
        }

        @Override
        public boolean isLeaves(int state) {
            return false;
        }

        @Override
        public boolean isLiquid(int state) {
            return false;
        }

        @Override
        public boolean isSideSolid(int state, int dir) {
            return false;
        }

        @Override
        public boolean noGreedyWhenPack(int state) {
            return false;
        }

        @Override
        public short mcEntityId(int state) {
            return 0;
        }

        @Override
        public int lightValue(int state) {
            return 0;
        }

        @Override
        public float aoLightValue(int state) {
            return 0;
        }

        @Override
        public boolean isTranslucent(int state) {
            return false;
        }

        @Override
        public int generalQuadCount(int state) {
            return 0;
        }

        @Override
        public void readGeneralQuad(int state, int quadIndex, ModelQuadView out) {
        }
    }

    /** F-3/F-5 executed at the world seat: setWorld re-arms and discards pending. */
    @Test
    void setWorldDiscardsPendingBuildsAndRearmsThePush() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setFieldValue(driver, "pushedTextureCellCount", Integer.valueOf(9));
        java.util.concurrent.CompletableFuture<MeshBuffers> inFlight =
                new java.util.concurrent.CompletableFuture<>();
        @SuppressWarnings("unchecked")
        java.util.Map<Long, java.util.concurrent.CompletableFuture<?>> pending =
                (java.util.Map<Long, java.util.concurrent.CompletableFuture<?>>)
                        fieldValue(driver, "pending");
        pending.put(42L, inFlight);
        driver.setWorld(org.soutalab.facet.vulkan.TestInstances.allocate(
                net.minecraft.client.multiplayer.WorldClient.class));
        assertTrue(inFlight.isCancelled(),
                "the world-switch discard goes through the buffer-returning helper");
        assertTrue(pending.isEmpty(), "no pending build survives the world switch");
        assertEquals(-1, intFieldValue(driver, "pushedTextureCellCount"),
                "setWorld re-arms the texture-cell push for the new numbering");
    }

    /** F-3 executed at the reload seat: face table dropped, residents re-dirtied. */
    @Test
    void reloadDropsTheFaceTableAndRedirtiesResidents() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setFieldValue(driver, "faceData",
                org.soutalab.facet.vulkan.TestInstances.allocate(ForgeBlockFaceData.class));
        it.unimi.dsi.fastutil.longs.LongOpenHashSet resident =
                (it.unimi.dsi.fastutil.longs.LongOpenHashSet) fieldValue(driver, "resident");
        resident.add(7L);
        resident.add(9L);
        driver.reload();
        assertTrue(fieldValue(driver, "faceData") == null,
                "reload drops the face table so the rebuild (and its re-arm) runs");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet dirty =
                (it.unimi.dsi.fastutil.longs.LongOpenHashSet) fieldValue(driver, "dirty");
        assertTrue(dirty.contains(7L) && dirty.contains(9L),
                "every resident section is re-dirtied for the renumbered rebuild");
    }

    /** F-5's frame seat without a world: setupTerrain returns before any push. */
    @Test
    void setupTerrainWithoutAWorldPushesAndSchedulesNothing() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setFieldValue(driver, "spriteIndex", new AtlasSpriteIndex());
        setFieldValue(driver, "pushedTextureCellCount", Integer.valueOf(-1));
        driver.setupTerrain(0.0, 64.0, 0.0);
        assertEquals(-1, intFieldValue(driver, "pushedTextureCellCount"),
                "no world: the gate never runs, so the re-arm is not consumed");
        assertTrue(driver.censusLine().contains("terrainSetupCalls=1"),
                driver.censusLine());
    }

    private static Object fieldValue(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static int intFieldValue(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }

}
