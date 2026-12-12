package org.soutalab.facet.forge.terrain;

import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.FacetBackend;
import org.soutalab.facet.vulkan.FacetBackends;
import org.soutalab.facet.vulkan.TestInstances;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DS-AUDIT F-3 / F-5: the backend's texture cell/rect tables are pushed through a
 * size-only gate ({@code pushTextureCellTableIfGrown}), so a rebuilt sprite index
 * whose size happens to equal the old one leaves the backend sampling the previous
 * numbering while remeshed sections already resolve through the new one. The fix
 * re-arms the gate (count back to -1) at the two seats that can invalidate the
 * pushed numbering - the sprite-index rebuild inside {@code ensureBuildSide} and
 * {@code setWorld} - and re-checks the gate after the build drain, whose
 * LittleTiles appends grow the index after the frame's first push (F-5).
 *
 * <p>The gate itself is exercised behaviourally against a recording backend. The
 * re-arm seats live inside world-bound methods (the rebuild needs the live atlas
 * and block registry), so - like the other forge wiring pins - their placement is
 * pinned by source shape, and the behavioural half proves what the re-arm buys:
 * once the count is back at -1, the same-size remap is pushed.
 * <p>
 * Structural pins (AGENTS.md: source-string grep only where the code's shape itself
 * is the contract): the rebuild seat's re-arm placement inside the world-bound
 * {@code ensureBuildSide}, {@code setWorld}'s re-arm text beside its behavioural
 * half, and the post-drain gate call's placement/count inside
 * {@code setupTerrain}. Everything else here executes the gate, {@code setWorld}
 * and {@code reload} directly against a recording backend.
 */
class TextureCellTableRearmContractTest {

    /** A backend that records the two table pushes; every other seat is a default. */
    private static final class RecordingBackend implements FacetBackend {
        final List<int[]> cellPushes = new ArrayList<>();
        final List<float[]> rectPushes = new ArrayList<>();

        @Override
        public String getName() {
            return "recording";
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
        public void facet$setTextureCellTable(int[] packedCells) {
            cellPushes.add(packedCells.clone());
        }

        @Override
        public void facet$setTextureRectTable(float[] packedRects) {
            rectPushes.add(packedRects.clone());
        }
    }

    private RecordingBackend backend;
    private FacetBackend previousBackend;

    @BeforeEach
    void installRecordingBackend() {
        previousBackend = FacetBackends.current();
        backend = new RecordingBackend();
        FacetBackends.install(backend);
    }

    @AfterEach
    void restoreBackend() {
        FacetBackends.install(previousBackend);
    }

    @Test
    void gatePushesOnceAndStaysQuietWhileTheSizeIsStable() {
        // Pin 2: the perf gate survives the fix - with no rebuild and no growth,
        // a count-stable index is pushed exactly once, however often the gate runs.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex index = indexA();
        setField(driver, "spriteIndex", index);
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size(), "the first gate run pushes the tables");
        assertEquals(1, backend.rectPushes.size());
        assertArrayEquals(index.cellTable(), backend.cellPushes.get(0));
        assertArrayEquals(index.rectTable(), backend.rectPushes.get(0));
        assertEquals(index.size(), intField(driver, "pushedTextureCellCount"));
        pushGate(driver);
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size(), "size unchanged: no re-push");
        assertEquals(1, backend.rectPushes.size());
    }

    @Test
    void sameSizeRemapIsPushedOnceTheCountIsRearmed() {
        // Pin 1, operative half: a same-size index with a different mapping is
        // exactly what the size-only gate cannot see (the defect form); writing
        // the count back to -1 - the one write the rebuild and setWorld seats
        // perform - makes the very next gate run push the new numbering.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex first = indexA();
        setField(driver, "spriteIndex", first);
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size());

        AtlasSpriteIndex rebuilt = indexB();
        assertEquals(first.size(), rebuilt.size(), "the remap keeps the size");
        assertFalse(java.util.Arrays.equals(first.cellTable(), rebuilt.cellTable()),
                "the remap changes the cell table");
        setField(driver, "spriteIndex", rebuilt);
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size(),
                "size-only gate: the remap alone does not re-push (the F-3 defect form)");

        setIntField(driver, "pushedTextureCellCount", -1);
        pushGate(driver);
        assertEquals(2, backend.cellPushes.size(), "re-armed: the remap is pushed");
        assertArrayEquals(rebuilt.cellTable(), backend.cellPushes.get(1));
        assertArrayEquals(rebuilt.rectTable(), backend.rectPushes.get(1));
    }

    @Test
    void rebuildSeatRearmsNextToTheAnimationLedgerClear() throws Exception {
        // Pin 1, wiring half: reload() drops faceData, and the rebuild block in
        // ensureBuildSide is where the fresh index is born - the re-arm must sit
        // in that block, beside the animation ledger clear that the renumbering
        // already forces.
        String source = driverSource();
        String reload = methodBody(source, "public void reload()", 1200);
        assertTrue(reload.contains("faceData = null;"),
                "reload drops the face table, so the rebuild seat runs again");
        String ensure = methodBody(source, "private boolean ensureBuildSide()", 6000);
        int block = ensure.indexOf("if (faceData == null) {");
        assertTrue(block >= 0, "the rebuild block is present");
        // The window is wider than the original 1200: the rebuild block on
        // current main carries the per-axis allocation wait before the clear,
        // so the re-arm beside the clear sits further from the block head.
        String rebuild = ensure.substring(block, block + 2000);
        int clear = rebuild.indexOf("animatedTextures.clear();");
        int rearm = rebuild.indexOf("pushedTextureCellCount = -1;");
        assertTrue(clear >= 0, "the rebuild clears the animation ledger");
        assertTrue(rearm > clear,
                "the rebuild re-arms the table push next to the animation clear");
    }

    @Test
    void setWorldRearmsThePush() throws Exception {
        // Pin 3: setWorld does not drop faceData, so its re-arm is its own write.
        // Behaviourally: after a push, a world switch returns the count to -1 and
        // the next gate run pushes again.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setField(driver, "spriteIndex", indexA());
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size());

        driver.setWorld(allocateWorldClient());
        assertEquals(-1, intField(driver, "pushedTextureCellCount"),
                "setWorld re-arms the table push");
        pushGate(driver);
        assertEquals(2, backend.cellPushes.size(), "the push follows the re-arm");

        // The window must reach past the whole state clear: at 1600 chars
        // the re-arm (offset ~1542 in an LF checkout) fell off the end on
        // CRLF checkouts, which is how this pin failed on Windows while
        // the re-arm sat in setWorld all along (baseline failure too).
        String setWorld = methodBody(driverSource(), "public void setWorld(", 2400);
        int rearm = setWorld.indexOf("pushedTextureCellCount = -1;");
        assertTrue(rearm >= 0,
                "the re-arm is written in setWorld itself");
        assertTrue(rearm < setWorld.indexOf("this.world = world;"),
                "the re-arm lands before the new world is installed");
    }

    @Test
    void drainGrowthIsPushedByThePostDrainGateCall() throws Exception {
        // Pin 4 (F-5): the drain appends fresh sprite numbers after the frame's
        // first push. The second gate call is effective against exactly that
        // growth - and setupTerrain must place it after the drain.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex index = indexA();
        setField(driver, "spriteIndex", index);
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size(), "the frame's first push (ensureBuildSide)");

        index.indexFor(sprite("minecraft:blocks/littletiles_late", 0.875f, 0.0f));
        pushGate(driver);
        assertEquals(2, backend.cellPushes.size(),
                "the post-drain gate call pushes the drain's growth in the same frame");
        assertArrayEquals(index.cellTable(), backend.cellPushes.get(1));

        String source = driverSource();
        assertEquals(2, countOccurrences(source, "pushTextureCellTableIfGrown();"),
                "exactly two gate call sites: ensureBuildSide and post-drain");
        String frame = methodBody(source, "public void setupTerrain(", 8000);
        int drain = frame.indexOf("drainFinishedBuilds();");
        int postDrainPush = frame.indexOf("pushTextureCellTableIfGrown();");
        assertTrue(drain >= 0, "setupTerrain drains finished builds");
        assertTrue(postDrainPush > drain,
                "the second gate call sits after the drain inside setupTerrain");
    }

    // ------------------------------------------------------------------
    // Fixtures
    // ------------------------------------------------------------------

    /** Two sprites on the left half of a 1024px atlas (16px cells, 64 across). */
    private static AtlasSpriteIndex indexA() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        index.indexFor(sprite("minecraft:blocks/a_first", 0.0f, 0.0f));
        index.indexFor(sprite("minecraft:blocks/a_second", 0.25f, 0.0f));
        return index;
    }

    /** The same sprite count as {@link #indexA()}, mapped to different cells. */
    private static AtlasSpriteIndex indexB() {
        AtlasSpriteIndex index = new AtlasSpriteIndex();
        index.setAtlasSize(1024, 1024);
        index.indexFor(sprite("minecraft:blocks/b_first", 0.5f, 0.0f));
        index.indexFor(sprite("minecraft:blocks/b_second", 0.75f, 0.0f));
        return index;
    }

    /** A sprite with a fixed UV origin, the AtlasSpriteIndexTest fabrication. */
    private static TextureAtlasSprite sprite(String name, float minU, float minV) {
        return new TextureAtlasSprite(name) {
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

    private static WorldClient allocateWorldClient() throws Exception {
        // setWorld only identity-compares the world and clears driver state; no
        // world method is ever called, so an unconstructed instance is enough
        // (the TestInstances idiom of the vulkan contract tests).
        return TestInstances.allocate(WorldClient.class);
    }

    // ------------------------------------------------------------------
    // Reflection / source helpers (the FacetTerrainDriverTest idiom)
    // ------------------------------------------------------------------

    private static void pushGate(FacetTerrainDriver driver) {
        try {
            Method gate = FacetTerrainDriver.class
                    .getDeclaredMethod("pushTextureCellTableIfGrown");
            gate.setAccessible(true);
            gate.invoke(driver);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setField(Object target, String fieldName, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void setIntField(Object target, String fieldName, int value) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            field.setInt(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static int intField(Object target, String fieldName) {
        try {
            Field field = target.getClass().getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getInt(target);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static String driverSource() throws Exception {
        Path moduleRelative = Path.of("src/main/java",
                "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        String source = Files.exists(moduleRelative)
                ? Files.readString(moduleRelative)
                : Files.readString(Path.of("forge122/src/main/java",
                        "org/soutalab/facet/forge/terrain/FacetTerrainDriver.java"));
        // Normalise line endings: the methodBody windows below are char
        // offsets, and a CRLF checkout inflates every offset by the line
        // count, pushing late seats out of their windows.
        return source.replace("\r\n", "\n");
    }

    /** The method's source window starting at its declaration. */
    private static String methodBody(String source, String declaration, int window) {
        int at = source.indexOf(declaration);
        assertTrue(at >= 0, "declaration present: " + declaration);
        return source.substring(at, Math.min(source.length(), at + window));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    void gateWithoutABackendDoesNotConsumeTheRearm() {
        // The push must not be marked done when nobody received it: with no
        // backend installed the count stays re-armed, so the first gate run
        // after a backend appears still pushes the current numbering.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setField(driver, "spriteIndex", indexA());
        FacetBackends.install(null);
        pushGate(driver);
        assertEquals(-1, intField(driver, "pushedTextureCellCount"),
                "no backend: the re-arm survives for the backend that appears");
        FacetBackends.install(backend);
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size(),
                "the first gate run with a backend pushes");
    }

    @Test
    void gateWithoutASpriteIndexIsAQuietNoOp() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        pushGate(driver);
        assertEquals(0, backend.cellPushes.size(), "no index: nothing to push");
        assertEquals(0, backend.rectPushes.size());
        assertEquals(-1, intField(driver, "pushedTextureCellCount"),
                "the re-arm is not consumed by an index-less gate run");
    }

    @Test
    void reloadDropsTheFaceTableButLeavesTheRearmToTheRebuild() throws Exception {
        // reload() itself does not re-arm: the re-arm belongs to the rebuild
        // seat reload provokes. What reload must do is drop faceData (so the
        // rebuild runs) and re-dirty every resident section.
        FacetTerrainDriver driver = new FacetTerrainDriver();
        setField(driver, "spriteIndex", indexA());
        pushGate(driver);
        assertEquals(1, backend.cellPushes.size());
        int pushed = intField(driver, "pushedTextureCellCount");
        setField(driver, "faceData",
                TestInstances.allocate(ForgeBlockFaceData.class));
        it.unimi.dsi.fastutil.longs.LongOpenHashSet resident =
                (it.unimi.dsi.fastutil.longs.LongOpenHashSet) fieldOf(driver, "resident");
        resident.add(5L);
        driver.reload();
        assertTrue(fieldOf(driver, "faceData") == null,
                "reload drops the face table, provoking the rebuild seat");
        it.unimi.dsi.fastutil.longs.LongOpenHashSet dirty =
                (it.unimi.dsi.fastutil.longs.LongOpenHashSet) fieldOf(driver, "dirty");
        assertTrue(dirty.contains(5L), "residents are re-dirtied for the rebuild");
        assertEquals(pushed, intField(driver, "pushedTextureCellCount"),
                "reload alone does not re-arm; the rebuild seat does");
    }

    @Test
    void growthPushCarriesTheGrownTables() {
        FacetTerrainDriver driver = new FacetTerrainDriver();
        AtlasSpriteIndex index = indexA();
        setField(driver, "spriteIndex", index);
        pushGate(driver);
        int firstCells = backend.cellPushes.get(0).length;
        index.indexFor(sprite("minecraft:blocks/late", 0.875f, 0.0f));
        pushGate(driver);
        assertEquals(2, backend.cellPushes.size());
        assertEquals(firstCells + 1, backend.cellPushes.get(1).length,
                "the grown push carries one more cell entry");
        assertEquals((firstCells + 1) * 4, backend.rectPushes.get(1).length,
                "and four more rect floats, in the same push");
        assertArrayEquals(index.cellTable(), backend.cellPushes.get(1));
        assertArrayEquals(index.rectTable(), backend.rectPushes.get(1));
    }

    private static Object fieldOf(Object target, String fieldName) throws Exception {
        Field field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }

}
