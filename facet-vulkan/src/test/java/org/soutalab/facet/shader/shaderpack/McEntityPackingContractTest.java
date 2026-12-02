package org.soutalab.facet.shader.shaderpack;

import com.google.common.collect.ImmutableList;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.block_rendering.BlockRenderingSettings;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the 16-bit {@code mc_Entity} packing under the form-B specification
 * (design ruling NEON-MCENTITY-RULING-2026-12-02): a block the pack does not map
 * reads {@code mc_Entity = (-1, isFluid)}; the shader decode is
 * {@code x = (raw >> 1) - 1}, {@code y = raw & 1} over the unsigned raw value.
 * Ids outside the lossless range [-1, 32766] clamp to unmapped instead of wrapping.
 */
class McEntityPackingContractTest {

    private static NamespacedId id(String namespace, String name) {
        return new NamespacedId(namespace, name);
    }

    private static Object2IntMap<NamespacedId> emptyIds() {
        Object2IntOpenHashMap<NamespacedId> map = new Object2IntOpenHashMap<>();
        map.defaultReturnValue(BlockRenderingSettings.UNMAPPED_ID);
        return map;
    }

    private static BlockRenderingSettings settingsWithDefaults(Object2IntMap<NamespacedId> defaultIds) {
        return new BlockRenderingSettings(
                Map.of(), defaultIds, Map.of(), emptyIds(), emptyIds(),
                1.0f, false, true, true);
    }

    private static int decodeX(short packed) {
        return ((packed & 0xFFFF) >> 1) - 1;
    }

    private static int decodeY(short packed) {
        return packed & 1;
    }

    private static void assertRoundTrip(BlockRenderingSettings settings, NamespacedId block,
                                        int meta, boolean fluid, int expectedX) {
        short packed = settings.packMcEntityShort(block, meta, fluid);
        assertEquals(expectedX, decodeX(packed), "decoded x for " + block + ":" + meta);
        assertEquals(fluid ? 1 : 0, decodeY(packed), "decoded y for " + block + ":" + meta);
    }

    @Test
    void unmappedBlocksPackToMinusOneWithOnlyTheFluidBit() {
        BlockRenderingSettings settings = settingsWithDefaults(emptyIds());
        NamespacedId stone = id("minecraft", "stone");
        assertEquals(BlockRenderingSettings.UNMAPPED_ID, settings.resolveBlockId(stone, 0));
        assertEquals((short) 0, settings.packMcEntityShort(stone, 0, false));
        assertEquals((short) 1, settings.packMcEntityShort(stone, 0, true));
        assertRoundTrip(settings, stone, 0, false, -1);
        assertRoundTrip(settings, stone, 0, true, -1);
    }

    @Test
    void mappedZeroAndRepresentativeIdsRoundTrip() {
        Object2IntMap<NamespacedId> defaults = emptyIds();
        defaults.put(id("minecraft", "air_like_zero"), 0);
        defaults.put(id("minecraft", "water"), 10008);
        BlockRenderingSettings settings = settingsWithDefaults(defaults);
        assertEquals((short) 2, settings.packMcEntityShort(id("minecraft", "air_like_zero"), 0, false));
        assertEquals((short) 3, settings.packMcEntityShort(id("minecraft", "air_like_zero"), 0, true));
        assertRoundTrip(settings, id("minecraft", "air_like_zero"), 0, false, 0);
        assertRoundTrip(settings, id("minecraft", "air_like_zero"), 0, true, 0);
        // ((10008 + 1) << 1) | 1 == 20019
        assertEquals((short) 20019, settings.packMcEntityShort(id("minecraft", "water"), 0, true));
        assertRoundTrip(settings, id("minecraft", "water"), 0, true, 10008);
    }

    @Test
    void upperBoundaryIdsPackWithoutLoss() {
        Object2IntMap<NamespacedId> defaults = emptyIds();
        defaults.put(id("minecraft", "boundary"), BlockRenderingSettings.MAX_PACKABLE_ID);
        BlockRenderingSettings settings = settingsWithDefaults(defaults);
        assertEquals(65534, settings.packMcEntityShort(id("minecraft", "boundary"), 0, false) & 0xFFFF);
        assertEquals(65535, settings.packMcEntityShort(id("minecraft", "boundary"), 0, true) & 0xFFFF);
        assertRoundTrip(settings, id("minecraft", "boundary"), 0, false, 32766);
        assertRoundTrip(settings, id("minecraft", "boundary"), 0, true, 32766);
    }

    @Test
    void outOfRangeIdsClampToUnmappedInsteadOfWrapping() {
        Object2IntMap<NamespacedId> defaults = emptyIds();
        defaults.put(id("minecraft", "just_over"), 32767);
        defaults.put(id("minecraft", "far_over"), 40000);
        defaults.put(id("minecraft", "huge"), 1_000_000);
        defaults.put(id("minecraft", "below_minus_one"), -2);
        defaults.put(id("minecraft", "legacy_quirk_negative"), -123);
        BlockRenderingSettings settings = settingsWithDefaults(defaults);
        for (String name : List.of("just_over", "far_over", "huge", "below_minus_one", "legacy_quirk_negative")) {
            NamespacedId block = id("minecraft", name);
            // Resolution itself keeps the declared value; the clamp lives in the packing funnel.
            assertEquals((short) 0, settings.packMcEntityShort(block, 0, false), name);
            assertEquals((short) 1, settings.packMcEntityShort(block, 0, true), name);
            assertRoundTrip(settings, block, 0, false, -1);
            assertRoundTrip(settings, block, 0, true, -1);
        }
    }

    @Test
    void unmappedBlocksNeverInheritARegisteredId() {
        Object2IntMap<NamespacedId> defaults = emptyIds();
        defaults.put(id("minecraft", "stone"), 1);
        defaults.put(id("minecraft", "dirt"), 256);
        defaults.put(id("minecraft", "water"), 10008);
        Int2IntOpenHashMap woolMetas = new Int2IntOpenHashMap();
        woolMetas.defaultReturnValue(BlockRenderingSettings.UNMAPPED_ID);
        woolMetas.put(5, 35);
        BlockRenderingSettings settings = new BlockRenderingSettings(
                Map.of(id("minecraft", "wool"), woolMetas), defaults, Map.of(),
                emptyIds(), emptyIds(), 1.0f, false, true, true);

        // Registered names keep their ids, through the default table and the meta table.
        assertRoundTrip(settings, id("minecraft", "stone"), 0, false, 1);
        assertRoundTrip(settings, id("minecraft", "dirt"), 0, false, 256);
        assertRoundTrip(settings, id("minecraft", "water"), 0, true, 10008);
        assertRoundTrip(settings, id("minecraft", "wool"), 5, false, 35);

        // Resolution is by name + meta only: an unmapped block never picks up the id
        // another block registered, whatever its own registry id would be, and an
        // unmapped meta falls through to the (here unmapped) default.
        assertRoundTrip(settings, id("minecraft", "glass"), 0, false, -1);
        assertRoundTrip(settings, id("examplemod", "widget"), 0, false, -1);
        assertRoundTrip(settings, id("examplemod", "widget"), 0, true, -1);
        assertRoundTrip(settings, id("minecraft", "wool"), 6, false, -1);
    }

    @Test
    void legacyDefaultsCoverVanillaWhenPackHasNoBlockProperties(@TempDir Path tempDir) {
        // No block.properties in the pack directory at all: IdMap synthesizes the
        // legacy default map (LegacyIdMap) and BlockRenderingSettings flattens its
        // modern names to the 1.12.2 registry names the terrain side looks up.
        List<StringPair> env = List.of(new StringPair("MC_VERSION", "11202"));
        ShaderPackOptions options = new ShaderPackOptions(new IncludeGraph(tempDir, ImmutableList.of()), Map.of());
        IdMap idMap = new IdMap(tempDir, options, env);
        BlockRenderingSettings settings = BlockRenderingSettings.fromIdMap(
                idMap, 1.0f, false, true, true);

        assertEquals(1, settings.resolveBlockId(id("minecraft", "stone"), 0));
        assertEquals(2, settings.resolveBlockId(id("minecraft", "grass"), 0));
        assertEquals(9, settings.resolveBlockId(id("minecraft", "water"), 0));
        assertEquals(9, settings.resolveBlockId(id("minecraft", "flowing_water"), 0));
        assertEquals(11, settings.resolveBlockId(id("minecraft", "lava"), 0));
        assertEquals(18, settings.resolveBlockId(id("minecraft", "leaves"), 0));
        assertEquals(18, settings.resolveBlockId(id("minecraft", "leaves"), 1));
        assertEquals(31, settings.resolveBlockId(id("minecraft", "tallgrass"), 1));
        assertEquals(50, settings.resolveBlockId(id("minecraft", "torch"), 0));
        assertEquals(79, settings.resolveBlockId(id("minecraft", "ice"), 0));
        assertEquals(89, settings.resolveBlockId(id("minecraft", "glowstone"), 0));

        // Water through the packing funnel: ((9 + 1) << 1) | 1 == 21.
        assertEquals((short) 21, settings.packMcEntityShort(id("minecraft", "water"), 0, true));
        assertRoundTrip(settings, id("minecraft", "water"), 0, true, 9);

        // The legacy map is vanilla-only: mod blocks stay unmapped.
        assertEquals(BlockRenderingSettings.UNMAPPED_ID,
                settings.resolveBlockId(id("examplemod", "widget"), 0));
        assertRoundTrip(settings, id("examplemod", "widget"), 0, false, -1);

        // The legacy map's one negative quirk value (emerald_block at -123, a SEUS-era
        // expectation) survives resolution verbatim but cannot be represented in the
        // packing, so the funnel clamps it to unmapped instead of wrapping.
        assertEquals(-123, settings.resolveBlockId(id("minecraft", "emerald_block"), 0));
        assertEquals((short) 0, settings.packMcEntityShort(id("minecraft", "emerald_block"), 0, false));
    }
}
