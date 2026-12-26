package org.soutalab.facet.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.MapAtlas;
import org.soutalab.facet.core.frame.MapAtlasWiring;

/**
 * A directly built {@link MapAtlasWiring.Upload} must refuse a slot, tile
 * origin or version no drained upload can carry, by name, where it freezes.
 */
class MapAtlasUploadFrozenEntryContractTest {

    @Test
    void refusesSlotOriginAndVersionOutsideTheDrainedContractByName() {
        IllegalArgumentException slot = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasWiring.Upload(-1, 0, 0, 1));
        assertTrue(slot.getMessage().contains("slot"), slot.getMessage());
        IllegalArgumentException pixelX = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasWiring.Upload(0, -128, 0, 1));
        assertTrue(pixelX.getMessage().contains("pixelX"), pixelX.getMessage());
        IllegalArgumentException misaligned = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasWiring.Upload(0, 1, 0, 1));
        assertTrue(misaligned.getMessage().contains("pixelX"), misaligned.getMessage());
        IllegalArgumentException pixelY = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasWiring.Upload(0, 0, 64, 1));
        assertTrue(pixelY.getMessage().contains("pixelY"), pixelY.getMessage());
        IllegalArgumentException version = assertThrows(IllegalArgumentException.class,
                () -> new MapAtlasWiring.Upload(0, 0, 0, 0));
        assertTrue(version.getMessage().contains("version"), version.getMessage());
    }

    @Test
    void drainedUploadStillFreezesUnchanged() {
        MapAtlasWiring wiring = new MapAtlasWiring(new MapAtlas(2));
        wiring.registerMapTexture(77, 5);
        int[] pixels = new int[MapAtlas.TILE_PIXELS * MapAtlas.TILE_PIXELS];
        assertEquals(0, wiring.onMapPixels(77, pixels, 128, 128));
        List<MapAtlasWiring.Upload> drained = wiring.drainUploads();
        assertEquals(1, drained.size());
        assertEquals(new MapAtlasWiring.Upload(0, 0, 0, 1), drained.get(0));
    }

    @Test
    void alignedLaterTileOriginIsAccepted() {
        MapAtlasWiring.Upload upload = new MapAtlasWiring.Upload(3, 128, 256, 7);
        assertEquals(3, upload.slot());
        assertEquals(128, upload.pixelX());
        assertEquals(256, upload.pixelY());
        assertEquals(7, upload.version());
    }
}
