package org.soutalab.facet.shader.shaderpack.materialmap;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@code FlatteningMap.BY_MODERN_NAME} and {@code BY_STATE} — the
 * modern-to-legacy block tables every {@code block.properties}
 * lookup folds through — were plain {@code HashMap}s filled once in
 * the static block and only read after, so a stray write could
 * rebind a modern name (say {@code grass_block}) onto another legacy
 * block for every later pack load in the process. Both tables are
 * now frozen with {@code Map.copyOf} once registration finishes
 * (the builders are cleared, so no writable alias to the rows
 * remains, and late registration fails loudly); the rows and the
 * {@code toLegacy}/{@code getUnmappedStateProperties} rulings are
 * unchanged. Block counterpart of the {@code ItemFlatteningMap} and
 * {@code EntityFlatteningMap} tables.
 */
class FlatteningMapFrozenTablesContractTest {

    private static void assertRow(List<BlockEntry> row, String legacyName, Set<Integer> metas) {
        assertEquals(1, row.size());
        assertEquals("minecraft", row.get(0).getId().getNamespace());
        assertEquals(legacyName, row.get(0).getId().getName());
        assertEquals(metas, row.get(0).getMetas());
    }

    @Test
    void tablesHoldEveryRow() {
        assertEquals(399, FlatteningMap.BY_MODERN_NAME.size());
        assertEquals(1139, FlatteningMap.BY_STATE.size());
        assertRow(FlatteningMap.BY_MODERN_NAME.get("grass_block"), "grass", Set.of());
        assertRow(FlatteningMap.BY_MODERN_NAME.get("granite"), "stone", Set.of(1));
        assertRow(FlatteningMap.BY_MODERN_NAME.get("oak_pressure_plate"),
                "wooden_pressure_plate", Set.of());
        assertRow(FlatteningMap.BY_MODERN_NAME.get("white_wool"), "wool", Set.of(0));
        assertRow(FlatteningMap.BY_MODERN_NAME.get("black_wool"), "wool", Set.of(15));
        assertRow(FlatteningMap.BY_MODERN_NAME.get("potted_oak_sapling"),
                "flower_pot", Set.of());
        assertEquals("minecraft:sapling", FlatteningMap.BY_MODERN_NAME
                .get("potted_oak_sapling").get(0).getNbtProperties().get("Item").value());
        assertRow(FlatteningMap.BY_MODERN_NAME.get("zombie_head"), "skull", Set.of());
        assertEquals("2", FlatteningMap.BY_MODERN_NAME
                .get("zombie_head").get(0).getNbtProperties().get("SkullType").value());
        assertEquals(2, FlatteningMap.BY_MODERN_NAME.get("water").size());
        assertRow(FlatteningMap.BY_STATE.get("snow|layers=3"), "snow_layer", Set.of(2));
        assertRow(FlatteningMap.BY_STATE.get("snow|layers=1"), "snow_layer", Set.of(0));
        assertEquals(2, FlatteningMap.BY_STATE.get("water|level=0").size());
    }

    @Test
    void tablesRefuseWrites() {
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_MODERN_NAME.put("grass_block", List.of()));
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_MODERN_NAME.remove("grass_block"));
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_MODERN_NAME.clear());
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_STATE.put("snow|layers=3", List.of()));
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_STATE.remove("snow|layers=3"));
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_STATE.clear());
        // The row lists were already List.of; pin that they stay so.
        assertThrows(UnsupportedOperationException.class,
                () -> FlatteningMap.BY_MODERN_NAME.get("grass_block").add(
                        FlatteningMap.BY_MODERN_NAME.get("granite").get(0)));
    }

    @Test
    void rulingsUnchanged() {
        assertRow(FlatteningMap.toLegacy("grass_block"), "grass", Set.of());
        assertRow(FlatteningMap.toLegacy("granite"), "stone", Set.of(1));
        assertNull(FlatteningMap.toLegacy("no_such_block_xyz"));
        assertRow(FlatteningMap.toLegacy("snow", Map.of("layers", "3")),
                "snow_layer", Set.of(2));
        // A property no state row consumes falls back to the name row.
        assertRow(FlatteningMap.toLegacy("snow", Map.of("bogus", "1")),
                "snow_layer", Set.of());
        assertEquals(Map.of(), FlatteningMap.getUnmappedStateProperties(
                "snow", Map.of("layers", "3")));
        assertEquals(Map.of("bogus", "1"), FlatteningMap.getUnmappedStateProperties(
                "snow", Map.of("layers", "3", "bogus", "1")));
    }
}
