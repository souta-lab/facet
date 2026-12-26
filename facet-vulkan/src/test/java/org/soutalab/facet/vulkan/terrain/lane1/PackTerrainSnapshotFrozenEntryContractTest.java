package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A frozen shadow-entity list is read entry by entry on the worker, which
 * dereferences each record. A null entry therefore has to be refused where
 * the snapshot freezes, by name, in both constructor forms; a null or empty
 * list and real records keep their existing shapes.
 */
class PackTerrainSnapshotFrozenEntryContractTest {

    private static PackTerrainSnapshot.ShadowBlockEntitySnapshot entity(int x) {
        return new PackTerrainSnapshot.ShadowBlockEntitySnapshot(x, 64, -x, 7);
    }

    private static PackTerrainSnapshot snapshot(
            List<PackTerrainSnapshot.ShadowBlockEntitySnapshot> list, boolean takeOwnership) {
        return new PackTerrainSnapshot(
                1L, 0, TerrainSectionStore.SlotTableSnapshot.EMPTY,
                null, null, null, 0.0f, null, list, false, false, takeOwnership);
    }

    @Test
    @DisplayName("a null shadow entity entry is refused by name in both forms")
    void nullEntryRefusedByName() {
        List<PackTerrainSnapshot.ShadowBlockEntitySnapshot> withNull = new ArrayList<>();
        withNull.add(entity(1));
        withNull.add(null);
        for (boolean takeOwnership : new boolean[] {false, true}) {
            NullPointerException e = assertThrows(NullPointerException.class,
                    () -> snapshot(withNull, takeOwnership));
            assertTrue(e.getMessage().contains("shadowBlockEntities[1]"), e.getMessage());
        }
        NullPointerException pub = assertThrows(NullPointerException.class,
                () -> new PackTerrainSnapshot(
                        1L, 0, TerrainSectionStore.SlotTableSnapshot.EMPTY,
                        null, null, null, 0.0f, null, withNull));
        assertTrue(pub.getMessage().contains("shadowBlockEntities[1]"), pub.getMessage());
    }

    @Test
    @DisplayName("real records and a null or empty list keep their shapes")
    void realEntriesKeepTheirShape() {
        assertEquals(List.of(entity(1), entity(2)),
                snapshot(List.of(entity(1), entity(2)), false).shadowBlockEntities());
        assertEquals(List.of(), snapshot(null, false).shadowBlockEntities());
        assertEquals(List.of(), snapshot(List.of(), true).shadowBlockEntities());
    }
}
