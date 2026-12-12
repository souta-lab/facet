package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source pins for the portal-animation fix's wiring (the behaviour itself is pinned by
 * {@link AnimatedTextureActivityTest} and {@link MeshBuffersTextureUseTest}): the
 * residency ledger must be fed at the seats where residency itself is decided - an
 * accepted upload registers, a residency removal unregisters, a world change and an
 * atlas renumbering clear - and the per-tick upkeep must run on the animation pass's
 * own consumption side, behind the same option that gates the pass. A ledger fed from
 * any other seat drifts from the store it describes, which is how the original freeze
 * happened (the set was a side effect of building, not of residency). The upkeep's
 * seat moved from the driver's render-frame-rate-limited tick block to the mixin's
 * pass by NEON-PORTAL-B2-RULING-2026-11-30 section 4.1: the tick block ran once per
 * render frame while the pass consumes once per client tick, so catch-up ticks
 * dropped whole sprites (seat 3A).
 * <p>
 * Structural pins (AGENTS.md: source-string grep only where the code's shape itself
 * is the contract): the registration/removal/clear seats inside the world-bound
 * drain, diff and rebuild, the upkeep's consumption-side placement in the atlas
 * mixin (a game-bound seat), and the two quad paths' note calls. The execution
 * tests drive the offline seats directly: the driver's registration filter and
 * replace semantics over real {@link MeshBuffers} distinct records, the ledger's
 * removal/clear through {@code setWorld}, and both quad paths feeding the record.
 */
class PortalAnimationWiringTest {

    private static final String DRIVER =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java";
    private static final String BUFFERS =
            "forge122/src/main/java/org/soutalab/facet/forge/terrain/MeshBuffers.java";
    private static final String MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java";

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

    /** The source between two markers, both required to exist in order. */
    private static String region(String source, String from, String to) {
        int start = source.indexOf(from);
        int end = source.indexOf(to, start < 0 ? 0 : start);
        assertTrue(start >= 0, "missing region start: " + from);
        assertTrue(end > start, "missing region end after start: " + to);
        return source.substring(start, end);
    }

    @Test
    void acceptedUploadRegistersBeforeTheBuffersReturnToThePool() throws IOException {
        String drain = region(read(DRIVER), "private void drainFinishedBuilds()", "private static Throwable buildError");
        int resident = drain.indexOf("resident.add(k);");
        int register = drain.indexOf("noteSectionAnimatedTextures(k, buffers);");
        int release = drain.indexOf("scheduler.releaseBuffers(buffers);");
        assertTrue(resident >= 0 && register > resident,
                "registration rides the residency acceptance, not the upload attempt");
        assertTrue(release > register,
                "the buffers' distinct set is read before the pool takes them back");
    }

    @Test
    void residencyRemovalUnregisters() throws IOException {
        String diff = region(read(DRIVER), "private void diffLoadedSections()", "private void scheduleBuilds(");
        assertTrue(diff.contains("animatedTextures.removeSection(k);"),
                "a section leaving the store takes its textures out of the active set");
    }

    @Test
    void worldChangeAndAtlasRenumberingClearTheLedger() throws IOException {
        String driver = read(DRIVER);
        String setWorld = region(driver, "public void setWorld(", "public void reload() {");
        assertTrue(setWorld.contains("animatedTextures.clear();"),
                "a world change drops every registration with the residency itself");
        int generation = driver.indexOf("faceDataGeneration++;");
        int clear = driver.indexOf("animatedTextures.clear();", generation);
        assertTrue(generation >= 0 && clear > generation && clear - generation < 600,
                "a rebuilt face table renumbers the sprites, so the ledger is cleared at the same seat");
    }

    @Test
    void upkeepRunsOnTheConsumptionSideNotTheFrameLimitedTickBlock() throws IOException {
        String driver = read(DRIVER);
        int sweep = driver.indexOf("sweepLightFingerprints();");
        int mark = driver.indexOf("markAnimatedTexturesActive();", sweep);
        assertTrue(sweep >= 0 && mark < 0,
                "the frame-limited tick block no longer re-marks: at m>=2 catch-up ticks in "
                        + "one frame the consume-once flags were spent by the first pass and "
                        + "the rest dropped (ruling section 3A)");
        String helper = region(driver, "public void markAnimatedTexturesActive()",
                "private static Throwable buildError");
        assertTrue(helper.contains("FacetMod.options().performance.animateOnlyVisibleTextures"),
                "with the option off nothing is marked - the vanilla pass needs no feed");
        assertTrue(helper.contains("SpriteUtil.markSpriteActive(sprite)"),
                "the upkeep feeds the same activity flag the gate's pass consumes");
        assertTrue(helper.contains("spriteIndex.spriteAt(index)"),
                "ledger indices resolve through the atlas index that numbered them");
        String mixin = read(MIXIN);
        String pass = region(mixin, "private void facet$animateOnlyVisible(",
                "private void facet$countAnimationTicks(");
        int feed = pass.indexOf("facet$feedResidentTerrainSprites();");
        int loop = pass.indexOf("for (TextureAtlasSprite sprite : this.listAnimatedSprites)");
        assertTrue(feed >= 0 && loop > feed,
                "the pass feeds the resident set immediately before the loop that consumes it, "
                        + "so every catch-up pass re-marks what it is about to spend");
        String feedBody = region(mixin, "private void facet$feedResidentTerrainSprites()",
                "private void facet$animateOnlyVisible(");
        assertTrue(feedBody.contains("getTextureMapBlocks()"),
                "only the block atlas is fed - item and entity atlases keep vanilla behaviour");
        assertTrue(feedBody.contains("RenderGlobalDriverHolder"),
                "the feed needs the terrain driver; without one there is no resident set");
        assertTrue(feedBody.contains("driver.markAnimatedTexturesActive();"),
                "the feed is the driver's upkeep entry, owned by the consumption side");
    }

    @Test
    void registrationFiltersToAnimatedSprites() throws IOException {
        String note = region(read(DRIVER), "private void noteSectionAnimatedTextures(",
                "public void markAnimatedTexturesActive()");
        assertTrue(note.contains("buffers.distinctTextureCount()"),
                "the section's set comes from the build's own distinct record");
        assertTrue(note.contains("sprite.hasAnimationMetadata()"),
                "only animated sprites enter the ledger - the gate's whole population");
        assertTrue(note.contains("animatedTextures.setSection(k,"),
                "registration replaces per section, so a rebuild cannot double-count");
    }

    @Test
    void bothQuadPathsFeedTheDistinctRecord() throws IOException {
        String buffers = read(BUFFERS);
        String axis = region(buffers, "public void addAxisQuad(", "public void addGeneralQuad(");
        assertTrue(axis.contains("noteTextureIndex(quad.textureIndex());"),
                "axis quads note the index packed in the quad word");
        String general = region(buffers, "public void addGeneralQuad(", "public int axisCount(");
        assertTrue(general.contains("noteTextureIndex(textureIndex);"),
                "general quads note their texture parameter");
        String reset = region(buffers, "public void reset(boolean aux, boolean mid)", "private void noteTextureIndex(");
        assertTrue(reset.contains("distinctTextureCount = 0;"),
                "a new build starts a fresh record");
    }

    // ------------------------------------------------------------------
    // Execution counterparts of the structural pins above (#451 conversion)

    /** A sprite carrying (or not) animation metadata, recording activity marks. */
    private static final class TestSprite
            extends net.minecraft.client.renderer.texture.TextureAtlasSprite
            implements org.soutalab.facet.impl.extensions.SpriteExtension {
        private final boolean animated;
        int marks;

        TestSprite(String name, boolean animated) {
            super(name);
            this.animated = animated;
        }

        @Override
        public boolean hasAnimationMetadata() {
            return animated;
        }

        @Override
        public void celeritas$markActive() {
            marks++;
        }

        @Override
        public boolean celeritas$shouldUpdate() {
            return marks > 0;
        }
    }

    private static MeshBuffers buffersSampling(int... textureIndices) {
        MeshBuffers buffers = new MeshBuffers();
        buffers.reset(false, false);
        for (int textureIndex : textureIndices) {
            buffers.addGeneralQuad(TerrainLayer.SOLID.ordinal(), new float[12],
                    textureIndex, 0, 0, 0, new int[4], 255, 0, 0, 0.0f, 0.0f);
        }
        return buffers;
    }

    private static AnimatedTextureActivity ledger(FacetTerrainDriver driver)
            throws Exception {
        java.lang.reflect.Field field =
                FacetTerrainDriver.class.getDeclaredField("animatedTextures");
        field.setAccessible(true);
        return (AnimatedTextureActivity) field.get(driver);
    }

    private static void setDriverField(FacetTerrainDriver driver, String name,
                                       Object value) throws Exception {
        java.lang.reflect.Field field = FacetTerrainDriver.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(driver, value);
    }

    private static void noteSection(FacetTerrainDriver driver, long key,
                                    MeshBuffers buffers) throws Exception {
        java.lang.reflect.Method note = FacetTerrainDriver.class.getDeclaredMethod(
                "noteSectionAnimatedTextures", long.class, MeshBuffers.class);
        note.setAccessible(true);
        note.invoke(driver, key, buffers);
    }

    @Test
    void registrationFiltersToAnimatedSpritesAndReplacesPerSection() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        int animated = index.indexFor(new TestSprite("test:portal", true));
        int still = index.indexFor(new TestSprite("test:stone", false));
        setDriverField(driver, "spriteIndex", index);

        noteSection(driver, 11L, buffersSampling(animated, still, animated));
        AnimatedTextureActivity ledger = ledger(driver);
        assertTrue(ledger.isActive(animated),
                "the animated sprite the section samples enters the ledger");
        assertTrue(!ledger.isActive(still),
                "a still sprite never enters the gate's population");
        assertEqualsCount(1, ledger.activeCount());
        assertEqualsCount(1, ledger.sectionCount());

        // A rebuild of the same section replaces, never double-counts: the
        // new build samples only the still sprite, so the section retires.
        noteSection(driver, 11L, buffersSampling(still));
        assertTrue(!ledger.isActive(animated),
                "re-registration replaces the section's set");
        assertEqualsCount(0, ledger.activeCount());
        assertEqualsCount(0, ledger.sectionCount());
    }

    @Test
    void registrationWithoutASpriteIndexRetiresTheSection() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        int animated = index.indexFor(new TestSprite("test:portal", true));
        setDriverField(driver, "spriteIndex", index);
        noteSection(driver, 12L, buffersSampling(animated));
        assertTrue(ledger(driver).isActive(animated));
        setDriverField(driver, "spriteIndex", null);
        noteSection(driver, 12L, buffersSampling(animated));
        assertTrue(!ledger(driver).isActive(animated),
                "with no index to resolve through, the section's entry is dropped");
    }

    @Test
    void worldChangeClearsTheLedger() throws Exception {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        int animated = index.indexFor(new TestSprite("test:portal", true));
        setDriverField(driver, "spriteIndex", index);
        noteSection(driver, 13L, buffersSampling(animated));
        assertTrue(ledger(driver).isActive(animated));
        driver.setWorld(org.soutalab.facet.vulkan.TestInstances.allocate(
                net.minecraft.client.multiplayer.WorldClient.class));
        assertEqualsCount(0, ledger(driver).activeCount());
        assertEqualsCount(0, ledger(driver).sectionCount());
    }

    @Test
    void bothQuadPathsFeedTheDistinctRecordAndResetClearsIt() {
        MeshBuffers buffers = new MeshBuffers();
        buffers.reset(false, false);
        buffers.addAxisQuad(TerrainLayer.SOLID.ordinal(),
                org.soutalab.facet.core.geometry.PackedAxisQuad.of(
                        0, 0, 0, 0, false, 16, 16, 7, 0, 0, 15, 0,
                        255, 255, 255, 255, 0),
                (short) 0, 0, 0, 0.0f, 0.0f);
        buffers.addGeneralQuad(TerrainLayer.SOLID.ordinal(), new float[12], 9,
                0, 0, 0, new int[4], 255, 0, 0, 0.0f, 0.0f);
        buffers.addGeneralQuad(TerrainLayer.SOLID.ordinal(), new float[12], 7,
                0, 0, 0, new int[4], 255, 0, 0, 0.0f, 0.0f);
        assertEqualsCount(2, buffers.distinctTextureCount());
        assertEqualsCount(7, buffers.distinctTextureAt(0));
        assertEqualsCount(9, buffers.distinctTextureAt(1));
        buffers.reset(false, false);
        assertEqualsCount(0, buffers.distinctTextureCount());
    }

    private static void assertEqualsCount(int expected, int actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }

}
