package org.soutalab.facet.shader.block_rendering;

import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.materialmap.BlockEntry;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.shaderpack.materialmap.PropertiesTokenizer;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract for the precomputed NBT shader-id order in
 * {@link BlockRenderingSettings} (#1822): the item/entity NBT tables are
 * frozen at construction, so resolution walks their shader ids in the
 * ascending order built once there instead of materialising and sorting
 * that array on every lookup. The lowest matching shader id must still
 * win, NBT paths must still be read in ascending shader-id order, and a
 * gated lower id that fails must still fall through to the next match.
 */
class BlockRenderingSettingsNbtSortedIdsContractTest {

    private static final NamespacedId STICK = new NamespacedId("minecraft", "stick");
    private static final NamespacedId PIG = new NamespacedId("minecraft", "pig");

    private static Object2IntMap<NamespacedId> ids() {
        Object2IntOpenHashMap<NamespacedId> map = new Object2IntOpenHashMap<>();
        map.defaultReturnValue(BlockRenderingSettings.UNMAPPED_ID);
        return map;
    }

    /** An entry gated on the bare existence of {@code nbt.<path>}. */
    private static BlockEntry gated(NamespacedId id, String path) {
        Map<String, PropertiesTokenizer.NbtValue> predicates = new HashMap<>();
        predicates.put("nbt." + path, null);
        return new BlockEntry(id, Set.of(), Map.of(), predicates);
    }

    private static BlockRenderingSettings settings(
            Int2ObjectMap<List<BlockEntry>> itemNbt,
            Int2ObjectMap<List<BlockEntry>> entityNbt) {
        Object2IntMap<NamespacedId> itemIds = ids();
        itemIds.put(STICK, 42);
        Object2IntMap<NamespacedId> entityIds = ids();
        entityIds.put(PIG, 90);
        return new BlockRenderingSettings(
                Map.of(), ids(), Map.of(), entityIds, itemIds,
                itemNbt, entityNbt, 1.0f, false, true, true);
    }

    @Test
    void lowestMatchingShaderIdWinsAndGatedLowerIdFallsThrough() {
        Int2ObjectMap<List<BlockEntry>> itemNbt = new Int2ObjectOpenHashMap<>();
        // Inserted out of order on purpose: insertion order must not decide.
        itemNbt.put(900, List.of(new BlockEntry(STICK, Set.of())));
        itemNbt.put(30, List.of(gated(STICK, "display.Name")));
        itemNbt.put(400, List.of(new BlockEntry(STICK, Set.of())));
        BlockRenderingSettings settings = settings(itemNbt, new Int2ObjectOpenHashMap<>());

        assertEquals(30, settings.resolveItemId(STICK, path -> "Excalibur"));
        // The gated lowest id fails, so the next matching id wins - on
        // every call, not just the first.
        assertEquals(400, settings.resolveItemId(STICK, path -> null));
        assertEquals(400, settings.resolveItemId(STICK, path -> null));
        // No NBT access at all keeps the plain mapping.
        assertEquals(42, settings.resolveItemId(STICK, null));
    }

    @Test
    void nbtPathsAreReadInAscendingShaderIdOrder() {
        Int2ObjectMap<List<BlockEntry>> entityNbt = new Int2ObjectOpenHashMap<>();
        entityNbt.put(700, List.of(gated(PIG, "c")));
        entityNbt.put(50, List.of(gated(PIG, "a")));
        entityNbt.put(300, List.of(gated(PIG, "b")));
        BlockRenderingSettings settings = settings(new Int2ObjectOpenHashMap<>(), entityNbt);

        List<String> read = new ArrayList<>();
        assertEquals(90, settings.resolveEntityId(PIG, path -> {
            read.add(path);
            return null;
        }));
        assertEquals(List.of("a", "b", "c"), read);
    }

    @Test
    void randomizedTablesResolveToTheLowestMatchingId() {
        Random random = new Random(1822);
        for (int trial = 0; trial < 200; trial++) {
            int count = 1 + random.nextInt(12);
            List<Integer> shaderIds = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                shaderIds.add(10 + i * 37 + random.nextInt(20));
            }
            Collections.shuffle(shaderIds, random);
            Map<String, String> tags = new HashMap<>();
            Int2ObjectMap<List<BlockEntry>> itemNbt = new Int2ObjectOpenHashMap<>();
            int expected = 42;
            for (int shaderId : shaderIds) {
                String path = "tag" + shaderId;
                boolean present = random.nextBoolean();
                if (present) {
                    tags.put(path, "x");
                }
                itemNbt.put(shaderId, List.of(gated(STICK, path)));
                if (present && (expected == 42 || shaderId < expected)) {
                    expected = shaderId;
                }
            }
            BlockRenderingSettings settings = settings(itemNbt, new Int2ObjectOpenHashMap<>());
            assertEquals(expected, settings.resolveItemId(STICK, tags::get),
                    "trial " + trial + " ids " + shaderIds);
            assertEquals(expected, settings.resolveItemId(STICK, tags::get),
                    "repeat trial " + trial);
        }
    }
}
