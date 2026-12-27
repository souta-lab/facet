package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.vulkan.terrain.lane1.PackTerrainSnapshot;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainSectionStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pack worker packet carries its frame's identity three times: the
 * packet's own frameId/frameSlot (the outcome, batch and timings are
 * filed under them), the frameContext the worker records from, and the
 * terrain snapshot's frameId/frameSlot. A packet frozen from mismatched
 * pieces recorded one frame and settled it as another; the desync is
 * refused where the packet freezes.
 */
class PackWorkerPacketFrameIdentityContractTest {

    private static PackFrameEnvironmentSnapshot environment() {
        return new PackFrameEnvironmentSnapshot(
                null, null, null, null, 0.0f, null, false, null, null,
                null, null, null, null);
    }

    private static PackTerrainSnapshot terrain(long frameId, int frameSlot) {
        return new PackTerrainSnapshot(frameId, frameSlot,
                TerrainSectionStore.SlotTableSnapshot.EMPTY,
                null, null, null, 0.0f, null, null);
    }

    @Test
    void agreeingIdentitiesFreezeAsBefore() {
        PackWorkerPacket packet = new PackWorkerPacket(9L, 1,
                new FrameContext(9L, 0, 0.0f), environment(), terrain(9L, 1),
                PackDepthSeedSnapshot.NONE);
        assertEquals(9L, packet.frameId);
        assertEquals(1, packet.frameSlot);
        assertEquals(9L, packet.terrainSnapshot.frameId());

        // No terrain snapshot stays legal, as the existing packets use it.
        PackWorkerPacket noTerrain = new PackWorkerPacket(9L, 1,
                new FrameContext(9L, 0, 0.0f), environment(), null,
                PackDepthSeedSnapshot.NONE);
        assertNull(noTerrain.terrainSnapshot);
    }

    @Test
    void frameContextNamingAnotherFrameIsRefusedByName() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new PackWorkerPacket(9L, 1,
                        new FrameContext(10L, 0, 0.0f), environment(), null,
                        PackDepthSeedSnapshot.NONE));
        assertTrue(refused.getMessage().contains("frameContext names frame 10"),
                refused.getMessage());
        assertTrue(refused.getMessage().contains("packet names frame 9"),
                refused.getMessage());
    }

    @Test
    void terrainSnapshotNamingAnotherFrameIsRefusedByName() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new PackWorkerPacket(9L, 1,
                        new FrameContext(9L, 0, 0.0f), environment(), terrain(8L, 1),
                        PackDepthSeedSnapshot.NONE));
        assertTrue(refused.getMessage().contains("terrain snapshot names frame 8 slot 1"),
                refused.getMessage());
    }

    @Test
    void terrainSnapshotNamingAnotherSlotIsRefusedByName() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> new PackWorkerPacket(9L, 1,
                        new FrameContext(9L, 0, 0.0f), environment(), terrain(9L, 2),
                        PackDepthSeedSnapshot.NONE));
        assertTrue(refused.getMessage().contains("terrain snapshot names frame 9 slot 2"),
                refused.getMessage());
        assertTrue(refused.getMessage().contains("packet names frame 9 slot 1"),
                refused.getMessage());
    }
}
