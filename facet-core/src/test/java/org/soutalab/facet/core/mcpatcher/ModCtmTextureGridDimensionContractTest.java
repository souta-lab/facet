package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * {@link ModCtmTexture}'s grid extents are frozen at construction: the
 * pattern/random tile pickers divide by {@code width}/{@code height}, so a
 * zero or negative extent must be refused by name instead of dying unnamed
 * in that arithmetic or picking a wrong slot. A non-grid texture carries
 * 1x1, a quartered sheet 2x2, and a grid the positive size the atlas reader
 * proved against the picture.
 */
class ModCtmTextureGridDimensionContractTest {

    @Test
    void aZeroOrNegativeWidthIsRefusedByName() {
        for (int width : new int[] {0, -2}) {
            var refused = assertThrows(IllegalArgumentException.class, () ->
                    new ModCtmTexture(ModCtmTexture.Type.PATTERN, "chisel:blocks/x",
                            width, 2, List.of()));
            assertTrue(refused.getMessage().contains("width"), refused.getMessage());
            assertTrue(refused.getMessage().contains(Integer.toString(width)),
                    refused.getMessage());
        }
    }

    @Test
    void aZeroOrNegativeHeightIsRefusedByName() {
        for (int height : new int[] {0, -3}) {
            var refused = assertThrows(IllegalArgumentException.class, () ->
                    new ModCtmTexture(ModCtmTexture.Type.RANDOM, "chisel:blocks/x",
                            2, height, List.of()));
            assertTrue(refused.getMessage().contains("height"), refused.getMessage());
            assertTrue(refused.getMessage().contains(Integer.toString(height)),
                    refused.getMessage());
        }
    }

    @Test
    void positiveExtentsStayExact() {
        var plain = new ModCtmTexture(ModCtmTexture.Type.PLAIN, "chisel:blocks/x", 1, 1,
                List.of());
        assertEquals(1, plain.width());
        assertEquals(1, plain.height());
        var tiles = List.of(TileRef.sprite("a.png"), TileRef.sprite("b.png"),
                TileRef.sprite("c.png"), TileRef.sprite("d.png"));
        var grid = new ModCtmTexture(ModCtmTexture.Type.PATTERN, "chisel:blocks/x", 2, 2,
                tiles);
        assertEquals(2, grid.width());
        assertEquals(2, grid.height());
        // South face at (1, 1, 0): the existing row-major pin.
        assertEquals(3, grid.gridTile(3, 1, 1, 0, 0L));
    }
}
