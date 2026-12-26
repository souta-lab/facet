package org.soutalab.facet.core.frame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The store's only writers are {@code putBaked} (a positive quad count
 * under the renderer's class name and a {@code kind|...} signature) and
 * {@code putDecline} (zero quads, same naming). A directly built
 * {@link BakedGeometryStore.Entry} froze the rest unchecked: a negative
 * count is neither baked nor a decline, and a blank kind or signature
 * names no kind or state the freshness check can match. Those are now
 * refused by name where the entry freezes; baked and decline entries
 * keep working exactly as before.
 */
class BakedGeometryStoreEntryFrozenEntryContractTest {

    @Test
    void entryOutsideTheWrittenContractIsRefusedByName() {
        IllegalArgumentException count = assertThrows(IllegalArgumentException.class,
                () -> new BakedGeometryStore.Entry("TileEntityChestRenderer", -1, "chest|closed"));
        assertTrue(count.getMessage().contains("quadCount"), count.getMessage());
        IllegalArgumentException kind = assertThrows(IllegalArgumentException.class,
                () -> new BakedGeometryStore.Entry(" ", 18, "chest|closed"));
        assertTrue(kind.getMessage().contains("kind"), kind.getMessage());
        IllegalArgumentException signature = assertThrows(IllegalArgumentException.class,
                () -> new BakedGeometryStore.Entry("TileEntityChestRenderer", 0, ""));
        assertTrue(signature.getMessage().contains("signature"), signature.getMessage());

        BakedGeometryStore store = new BakedGeometryStore();
        store.putBaked(1, 64, -3, "TileEntityChestRenderer", 18, "chest|closed");
        assertThrows(IllegalArgumentException.class,
                () -> store.putDecline(1, 64, -3, "", "chest|animating"));
        assertThrows(IllegalArgumentException.class,
                () -> store.putBaked(1, 64, -3, "TileEntityChestRenderer", 18, " "));
        assertEquals("chest|closed", store.entry(1, 64, -3, "TileEntityChestRenderer").signature());
    }

    @Test
    void bakedAndDeclineEntriesStillFreeze() {
        BakedGeometryStore.Entry baked =
                new BakedGeometryStore.Entry("TileEntityChestRenderer", 18, "chest|closed");
        assertTrue(baked.baked());
        BakedGeometryStore.Entry decline =
                new BakedGeometryStore.Entry("TileEntityChestRenderer", 0, "chest|animating");
        assertFalse(decline.baked());
    }
}
