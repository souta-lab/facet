package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for the R-125 driver seats: the face-table census is noted at the
 * build (with the generation the stamp will quote), the build stamp is noted only where
 * an upload was accepted into residency, and the sprite names ride the same growth event
 * as the texture tables. These seats live inside world-bound methods, so - like the
 * other forge wiring pins - they are pinned by source shape; the census behaviour
 * itself is pinned by the census tests in the vulkan module and by
 * {@link SectionMesherPathCensusTest}.
 * <p>
 * Structural pins (AGENTS.md: source-string grep only where the code's shape itself
 * is the contract): the census note's placement at the world-bound face-table
 * build, the atlas-allocation reads feeding it, the stamp's placement after the
 * residency add, and the names note riding the table push. The execution tests
 * drive the offline seats: the drain's accepted/refused upload stamp behaviour,
 * the table-push gate carrying the sprite names, the per-axis cell basis, and the
 * census records themselves.
 */
class R125DriverWiringTest {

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

    @Test
    void faceTableCensusIsNotedAtTheBuildWithTheGeneration() throws IOException {
        String driver = read(DRIVER);
        int build = driver.indexOf(
                "faceData = ForgeBlockFaceData.build(spriteIndex, configuredPackBlockSettings);");
        int generation = driver.indexOf("faceDataGeneration++;", build);
        int note = driver.indexOf("noteFaceTableCensus(width, height);", build);
        assertTrue(build >= 0 && generation > build && note > generation,
                "the build increments the generation and notes the census, in that order");
        assertTrue(driver.contains("FaceTableCensus.noteBuild("),
                "the census note carries the built table's readings");
        assertTrue(driver.contains("SectionQuadCensus.noteWatchedStates(stateIds);"),
                "the watched state ids for the path census are noted at the same build");
    }

    @Test
    void faceCellsUseBothDimensionsOfTheRecordedAtlasAllocation() throws IOException {
        String driver = read(DRIVER);
        int width = driver.indexOf("textures.textureLevelParameter(atlasId, 0, GL11.GL_TEXTURE_WIDTH)");
        int height = driver.indexOf("textures.textureLevelParameter(atlasId, 0, GL11.GL_TEXTURE_HEIGHT)");
        int set = driver.indexOf("spriteIndex.setAtlasSize(width, height);");
        int build = driver.indexOf("faceData = ForgeBlockFaceData.build", set);
        assertTrue(width >= 0 && height > width && set > height && build > set);
    }

    @Test
    void buildStampIsNotedOnlyForAcceptedUploads() throws IOException {
        String driver = read(DRIVER);
        int resident = driver.indexOf("resident.add(k);");
        int stamp = driver.indexOf("SectionQuadCensus.noteBuildStamp(", resident);
        assertTrue(resident >= 0 && stamp > resident,
                "the stamp follows the residency add, so a refused upload leaves no stamp");
        String stampCall = driver.substring(stamp, Math.min(driver.length(), stamp + 220));
        assertTrue(stampCall.contains("faceDataGeneration"), "the stamp quotes the build generation");
        assertTrue(stampCall.contains("world.getTotalWorldTime()"), "the stamp quotes the world tick");
    }

    @Test
    void spriteNamesRideTheTablePush() throws IOException {
        String driver = read(DRIVER);
        int push = driver.indexOf("backend.facet$setTextureRectTable(spriteIndex.rectTable());");
        int names = driver.indexOf("AtlasRectHashCensus.noteSpriteNames(spriteIndex.spriteNames());", push);
        assertTrue(push >= 0 && names > push,
                "the names are noted with the table push they index");
    }

    // ------------------------------------------------------------------
    // Execution counterparts of the structural pins above (#451 conversion)

    /** A backend whose upload outcome the test scripts; records table pushes. */
    private static final class ScriptedBackend
            implements org.soutalab.facet.vulkan.FacetBackend {
        boolean accept;
        final java.util.List<int[]> cellPushes = new java.util.ArrayList<>();
        final java.util.List<float[]> rectPushes = new java.util.ArrayList<>();

        @Override
        public String getName() {
            return "r125-scripted";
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

        @Override
        public boolean facet$lane1UploadSectionRaw(int x, int y, int z,
                org.soutalab.facet.vulkan.terrain.lane1.SectionGeometryRaw raw) {
            return accept;
        }

        @Override
        public boolean facet$lane1HasSection(int x, int y, int z) {
            return accept;
        }

        @Override
        public void facet$setTextureCellTable(int[] packedCells) {
            cellPushes.add(packedCells.clone());
        }

        @Override
        public void facet$setTextureRectTable(float[] packedRects) {
            rectPushes.add(packedRects.clone());
        }
    }

    private static void setField(Object target, String name, Object value)
            throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    private static long sectionKey(int x, int y, int z) throws Exception {
        java.lang.reflect.Method key = FacetTerrainDriver.class.getDeclaredMethod(
                "key", int.class, int.class, int.class);
        key.setAccessible(true);
        return (long) key.invoke(null, x, y, z);
    }

    @SuppressWarnings("unchecked")
    private static long[] stampAt(int x, int y, int z) throws Exception {
        java.lang.reflect.Field stamps = org.soutalab.facet.vulkan.SectionQuadCensus.class
                .getDeclaredField("STAMPS");
        stamps.setAccessible(true);
        java.util.Map<Long, long[]> map = (java.util.Map<Long, long[]>) stamps.get(null);
        return map.get(org.soutalab.facet.vulkan.SectionQuadCensus.key(x, y, z));
    }

    private static void drainOne(FacetTerrainDriver driver, long key) throws Exception {
        @SuppressWarnings("unchecked")
        java.util.Map<Long, java.util.concurrent.CompletableFuture<?>> pending =
                (java.util.Map<Long, java.util.concurrent.CompletableFuture<?>>)
                        getField(driver, "pending");
        pending.put(key, java.util.concurrent.CompletableFuture
                .completedFuture(new MeshBuffers()));
        // The drain's stale-generation gate (BH3-2) drops a build whose
        // issued generation no longer equals the driver's current one;
        // an unseeded entry reads the map's -1 default and is dropped as
        // stale before any upload. Seed the generation scheduleBuilds
        // would have recorded at issue time.
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap generations =
                (it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap)
                        getField(driver, "pendingBuildGenerations");
        generations.put(key, ((Integer) getField(driver, "faceDataGeneration")).intValue());
        java.lang.reflect.Method drain =
                FacetTerrainDriver.class.getDeclaredMethod("drainFinishedBuilds");
        drain.setAccessible(true);
        drain.invoke(driver);
    }

    @Test
    void buildStampIsNotedOnlyForAcceptedUploadsExecuted() throws Exception {
        // The drain seat itself: an accepted upload becomes resident and is
        // stamped with the face-data generation; a refused one is re-dirtied
        // and leaves no stamp.
        org.soutalab.facet.vulkan.SectionQuadCensus.clearSection(3, 1, -2);
        org.soutalab.facet.vulkan.SectionQuadCensus.clearSection(4, 1, -2);
        FacetTerrainDriver driver = new FacetTerrainDriver();
        TerrainBuildScheduler scheduler = new TerrainBuildScheduler(2);
        ScriptedBackend backend = new ScriptedBackend();
        org.soutalab.facet.vulkan.FacetBackend previous =
                org.soutalab.facet.vulkan.FacetBackends.current();
        org.soutalab.facet.vulkan.FacetBackends.install(backend);
        try {
            setField(driver, "scheduler", scheduler);
            setField(driver, "faceDataGeneration", Integer.valueOf(7));
            it.unimi.dsi.fastutil.longs.LongOpenHashSet present =
                    (it.unimi.dsi.fastutil.longs.LongOpenHashSet) getField(driver, "present");
            it.unimi.dsi.fastutil.longs.LongOpenHashSet resident =
                    (it.unimi.dsi.fastutil.longs.LongOpenHashSet) getField(driver, "resident");
            it.unimi.dsi.fastutil.longs.LongOpenHashSet dirty =
                    (it.unimi.dsi.fastutil.longs.LongOpenHashSet) getField(driver, "dirty");

            backend.accept = true;
            long accepted = sectionKey(3, 1, -2);
            present.add(accepted);
            drainOne(driver, accepted);
            assertTrue(resident.contains(accepted),
                    "the accepted upload enters residency");
            long[] stamp = stampAt(3, 1, -2);
            assertTrue(stamp != null && stamp[0] == 7L,
                    "the stamp quotes the build generation");
            assertTrue(stamp[1] == -1L,
                    "with no world the stamp's tick reads -1, never a guess");

            backend.accept = false;
            long refused = sectionKey(4, 1, -2);
            present.add(refused);
            drainOne(driver, refused);
            assertTrue(!resident.contains(refused),
                    "a refused upload does not become resident");
            assertTrue(dirty.contains(refused),
                    "a refused upload is re-dirtied for a later retry");
            assertTrue(stampAt(4, 1, -2) == null,
                    "a refused upload leaves no build stamp");
        } finally {
            org.soutalab.facet.vulkan.FacetBackends.install(previous);
            scheduler.close();
            org.soutalab.facet.vulkan.SectionQuadCensus.clearSection(3, 1, -2);
            org.soutalab.facet.vulkan.SectionQuadCensus.clearSection(4, 1, -2);
        }
    }

    @Test
    void spriteNamesRideTheTablePushExecuted() throws Exception {
        // The push gate itself: cell/rect tables and the sprite names they
        // index reach the backend/census in the same growth event, and a
        // size-stable gate re-pushes none of them.
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 512);
        index.indexFor(sprite("test:alpha", 0.0f, 0.0f));
        index.indexFor(sprite("test:beta", 0.25f, 0.5f));
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setField(driver, "spriteIndex", index);
        ScriptedBackend backend = new ScriptedBackend();
        org.soutalab.facet.vulkan.FacetBackend previous =
                org.soutalab.facet.vulkan.FacetBackends.current();
        java.lang.reflect.Field namesField =
                org.soutalab.facet.vulkan.AtlasRectHashCensus.class
                        .getDeclaredField("spriteNames");
        namesField.setAccessible(true);
        String[] previousNames = (String[]) namesField.get(null);
        org.soutalab.facet.vulkan.FacetBackends.install(backend);
        try {
            java.lang.reflect.Method gate = FacetTerrainDriver.class
                    .getDeclaredMethod("pushTextureCellTableIfGrown");
            gate.setAccessible(true);
            gate.invoke(driver);
            org.junit.jupiter.api.Assertions.assertEquals(1, backend.cellPushes.size());
            org.junit.jupiter.api.Assertions.assertEquals(1, backend.rectPushes.size());
            org.junit.jupiter.api.Assertions.assertArrayEquals(
                    index.cellTable(), backend.cellPushes.get(0));
            org.junit.jupiter.api.Assertions.assertArrayEquals(
                    index.spriteNames(), (String[]) namesField.get(null),
                    "the names noted are the pushed table's own index names");
            gate.invoke(driver);
            org.junit.jupiter.api.Assertions.assertEquals(1, backend.cellPushes.size(),
                    "size-stable: no second push, names included");
        } finally {
            org.soutalab.facet.vulkan.FacetBackends.install(previous);
            org.soutalab.facet.vulkan.AtlasRectHashCensus.noteSpriteNames(previousNames);
        }
    }

    @Test
    void faceCellsUseBothDimensionsOfTheAtlasAllocationExecuted() {
        // Per-axis basis: U resolves against the width, V against the height.
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 512);
        net.minecraft.client.renderer.texture.TextureAtlasSprite sprite =
                sprite("test:per-axis", 0.25f, 0.5f);
        index.indexFor(sprite);
        int cell = index.cellFor(sprite);
        org.junit.jupiter.api.Assertions.assertEquals(16,
                org.soutalab.facet.core.geometry.PackedAxisQuad.cellU(cell),
                "0.25 of a 1024px width is cell 16");
        org.junit.jupiter.api.Assertions.assertEquals(16,
                org.soutalab.facet.core.geometry.PackedAxisQuad.cellV(cell),
                "0.5 of a 512px height is cell 16, not the width-basis 32");
        float[] rects = index.rectTable();
        org.junit.jupiter.api.Assertions.assertEquals(16.0f / 1024.0f, rects[2], 0.0f);
        org.junit.jupiter.api.Assertions.assertEquals(16.0f / 512.0f, rects[3], 0.0f);
    }

    @Test
    void faceTableCensusRecordsTheBuildGenerationAndWatchedStates() {
        int previousGeneration =
                org.soutalab.facet.vulkan.FaceTableCensus.generation();
        int[] previousWatched =
                org.soutalab.facet.vulkan.SectionQuadCensus.watchedStates().clone();
        try {
            org.soutalab.facet.vulkan.FaceTableCensus.noteBuild(
                    125125, 1024, 512, 42, java.util.List.of(),
                    "minecraft:missingno", 1, 0, "test:alpha", 2, 1);
            org.junit.jupiter.api.Assertions.assertEquals(125125,
                    org.soutalab.facet.vulkan.FaceTableCensus.generation());
            assertTrue(org.soutalab.facet.vulkan.FaceTableCensus.summary()
                            .contains("atlas=1024x512"),
                    org.soutalab.facet.vulkan.FaceTableCensus.summary());
            org.soutalab.facet.vulkan.SectionQuadCensus
                    .noteWatchedStates(new int[]{11, 22});
            org.junit.jupiter.api.Assertions.assertArrayEquals(new int[]{11, 22},
                    org.soutalab.facet.vulkan.SectionQuadCensus.watchedStates());
        } finally {
            org.soutalab.facet.vulkan.FaceTableCensus.noteBuild(
                    previousGeneration, 0, 0, 0, java.util.List.of(),
                    null, -1, 0, null, -1, 0);
            org.soutalab.facet.vulkan.SectionQuadCensus
                    .noteWatchedStates(previousWatched);
        }
    }

    private static net.minecraft.client.renderer.texture.TextureAtlasSprite sprite(
            String name, float minU, float minV) {
        return new net.minecraft.client.renderer.texture.TextureAtlasSprite(name) {
            @Override
            public float getMinU() {
                return minU;
            }

            @Override
            public float getMinV() {
                return minV;
            }
        };
    }

}
