package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The frozen 47-slot table's two index entry points refuse indices
 * outside the table by name: a slot outside 0..46 died as an unnamed
 * array-index error, and a quadrant outside 0..3 silently wrapped
 * through its two bits onto another corner.
 */
class CtmNeighbourhoodSlotQuadrantContractTest {

    @Test
    void inRangeSlotsAndQuadrantsAreUnchanged() {
        assertEquals(47, CtmNeighbourhood.distinctTiles());
        for (int slot = 0; slot < CtmNeighbourhood.distinctTiles(); slot++) {
            assertEquals(slot, CtmNeighbourhood.tileIndex47(CtmNeighbourhood.slotMask(slot)));
            for (int quadrant = 0; quadrant < 4; quadrant++) {
                int tile = CtmNeighbourhood.compactTile(slot, quadrant);
                assertTrue(tile >= 0 && tile <= 4, "slot " + slot + " quadrant " + quadrant);
            }
        }
        assertEquals(0, CtmNeighbourhood.compactTile(1, 0));
        assertEquals(3, CtmNeighbourhood.compactTile(1, 1));
        assertEquals(2, CtmNeighbourhood.compactTile(12, 2));
        assertEquals(4, CtmNeighbourhood.compactTile(46, 3));
    }

    @Test
    void slotOutsideTableRefusedByName() {
        for (int slot : new int[] {-1, 47, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> CtmNeighbourhood.slotMask(slot));
            assertTrue(e.getMessage().contains("slot"), e.getMessage());
            assertTrue(e.getMessage().contains(String.valueOf(slot)), e.getMessage());
            IllegalArgumentException e2 = assertThrows(IllegalArgumentException.class,
                    () -> CtmNeighbourhood.compactTile(slot, 0));
            assertTrue(e2.getMessage().contains("slot"), e2.getMessage());
        }
    }

    @Test
    void quadrantOutsideCornersRefusedByName() {
        for (int quadrant : new int[] {-1, 4, 5, Integer.MAX_VALUE}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> CtmNeighbourhood.compactTile(0, quadrant));
            assertTrue(e.getMessage().contains("quadrant"), e.getMessage());
            assertTrue(e.getMessage().contains(String.valueOf(quadrant)), e.getMessage());
        }
    }
}
