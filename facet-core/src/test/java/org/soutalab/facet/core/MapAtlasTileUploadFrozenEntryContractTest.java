package org.soutalab.facet.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.MapAtlas;
import org.soutalab.facet.core.frame.MapAtlasUploadScheduler;
import org.soutalab.facet.core.frame.MapAtlasWiring;

/**
 * Frozen-entry contract for {@link MapAtlasUploadScheduler.TileUpload}:
 * {@code onMapRender()} is the only producer and always hands out a whole
 * tile for a drained slot at its tile origin and drained version, so a
 * directly built entry outside that contract is refused by name where it
 * freezes instead of surfacing at sub-image upload time.
 */
class MapAtlasTileUploadFrozenEntryContractTest {

    private static int[] tile() {
        return new int[MapAtlas.TILE_PIXELS * MapAtlas.TILE_PIXELS];
    }

    @Test
    void entryOutsideTheDrainedContractIsRefusedByName() {
        IllegalArgumentException slot = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasUploadScheduler.TileUpload(-1, 0, 0, 1, tile()));
        assertTrue(slot.getMessage().contains("slot"), slot.getMessage());
        IllegalArgumentException pixelX = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasUploadScheduler.TileUpload(0, -128, 0, 1, tile()));
        assertTrue(pixelX.getMessage().contains("pixelX"), pixelX.getMessage());
        IllegalArgumentException misaligned = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasUploadScheduler.TileUpload(0, 0, 64, 1, tile()));
        assertTrue(misaligned.getMessage().contains("pixelY"), misaligned.getMessage());
        IllegalArgumentException version = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasUploadScheduler.TileUpload(0, 0, 0, 0, tile()));
        assertTrue(version.getMessage().contains("version"), version.getMessage());
        IllegalArgumentException nullPixels = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasUploadScheduler.TileUpload(0, 0, 0, 1, null));
        assertTrue(nullPixels.getMessage().contains("pixels"), nullPixels.getMessage());
        IllegalArgumentException shortPixels = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasUploadScheduler.TileUpload(0, 0, 0, 1, new int[128]));
        assertTrue(shortPixels.getMessage().contains("pixels"), shortPixels.getMessage());
    }

    @Test
    void drainedUploadAndAlignedLaterTileFreezeUnchanged() {
        MapAtlasWiring wiring = new MapAtlasWiring(new MapAtlas(2));
        wiring.registerMapTexture(77, 5);
        wiring.onMapPixels(77, tile(), 128, 128);
        List<MapAtlasUploadScheduler.TileUpload> plan =
                new MapAtlasUploadScheduler(wiring).onMapRender(1);
        assertEquals(1, plan.size());
        assertEquals(0, plan.get(0).slot());
        assertEquals(MapAtlas.TILE_PIXELS * MapAtlas.TILE_PIXELS,
                plan.get(0).pixels().length);
        MapAtlasUploadScheduler.TileUpload later =
                new MapAtlasUploadScheduler.TileUpload(3, 128, 256, 2, tile());
        assertEquals(3, later.slot());
        assertEquals(256, later.pixelY());
        assertEquals(2, later.version());
    }
}
