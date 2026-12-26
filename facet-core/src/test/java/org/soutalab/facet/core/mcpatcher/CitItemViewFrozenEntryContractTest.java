package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * A null item id must be refused by name at construction: the empty
 * hand is spelled {@code ""} and the matcher normalizes null to that
 * same empty form, so a frozen null was a second spelling of empty
 * that matched like the {@code ""} view while equals/hashCode split
 * the two. The empty id and the documented null-map/null-supplier
 * empty halves stay legal.
 */
class CitItemViewFrozenEntryContractTest {

    @Test
    void nullItemIdRefusedByNameInEagerConstructors() {
        NullPointerException seven = assertThrows(NullPointerException.class,
                () -> new CitItemView(null, 0, 0, 0, Map.of(), Map.of(), Map.of()));
        assertEquals("itemId", seven.getMessage());
        NullPointerException six = assertThrows(NullPointerException.class,
                () -> new CitItemView(null, 0, 0, 0, Map.of(), Map.of()));
        assertEquals("itemId", six.getMessage());
    }

    @Test
    void nullItemIdRefusedByNameInLazyView() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> CitItemView.lazy(null, 0, 0, 0, null, null));
        assertEquals("itemId", e.getMessage());
    }

    @Test
    void emptyItemIdStaysTheLegalEmptyHand() {
        CitItemView empty = new CitItemView("", 0, 0, 0, Map.of(), Map.of(), Map.of());
        assertEquals("", empty.itemId());
        assertEquals(empty, CitItemView.lazy("", 0, 0, 0, null, null));
        assertEquals(empty.hashCode(), CitItemView.lazy("", 0, 0, 0, null, null).hashCode());
    }

    @Test
    void nullMapsAndSuppliersKeepTheirEmptyHalfMeaning() {
        CitItemView eager = new CitItemView("minecraft:bow", 1, 100, 1, null, null, null);
        assertTrue(eager.enchantments().isEmpty());
        assertTrue(eager.enchantmentNames().isEmpty());
        assertTrue(eager.nbt().isEmpty());
        CitItemView lazy = CitItemView.lazy("minecraft:bow", 1, 100, 1, null, () -> null);
        assertEquals(eager, lazy);
    }

    @Test
    void validEntryIsExact() {
        CitItemView view = new CitItemView("minecraft:diamond_sword", 12, 1561, 1,
                Map.of(16, 5), Map.of("display", Map.of("Name", "x")),
                Map.of("minecraft:sharpness", 5));
        assertEquals("minecraft:diamond_sword", view.itemId());
        assertEquals(12, view.damage());
        assertEquals(Map.of(16, 5), view.enchantments());
        assertEquals(Map.of("minecraft:sharpness", 5), view.enchantmentNames());
    }
}
