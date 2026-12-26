package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.TerrainPassKind;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the frozen pass-kind entry of {@link TerrainWorkerPacket}:
 * the packet carries the kind as both the enum and its ordinal, and the worker
 * indexes its per-kind secondary buffers by the ordinal, so the two copies
 * must agree at construction. Device-free: the packet is a pure value holder.
 */
final class TerrainWorkerPacketKindFrozenEntryContractTest {

    private static TerrainWorkerPacket packet(int kindOrdinal, TerrainPassKind kind) {
        return new TerrainWorkerPacket(
                10L, 1, kindOrdinal, kind,
                44, 126, false,
                0, 0, 1280, 720, false, 1, false,
                100L, 200L, 300L, 400L, 500L, 600L, 0, 700L, 0,
                new byte[] {1, 2, 3, 4}, new int[] {36, 0, 7, 0}, 1, 123L);
    }

    @Test
    void agreeingKindAndOrdinalFreezeUnchanged() {
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            TerrainWorkerPacket pkt = packet(kind.ordinal(), kind);
            assertEquals(kind, pkt.kind);
            assertEquals(kind.ordinal(), pkt.kindOrdinal);
            assertEquals(1, pkt.commandCount);
        }
    }

    @Test
    void disagreeingKindAndOrdinalAreRefusedByName() {
        IllegalArgumentException shadowAsMain = assertThrows(IllegalArgumentException.class,
                () -> packet(0, TerrainPassKind.SHADOW_SOLID));
        assertTrue(shadowAsMain.getMessage().contains("SHADOW_SOLID"),
                shadowAsMain.getMessage());
        assertTrue(shadowAsMain.getMessage().contains("kindOrdinal=0"),
                shadowAsMain.getMessage());
        // An ordinal past the closed kind set disagrees with every kind and
        // must not freeze in for the worker's clamp to fold onto the last pass.
        assertThrows(IllegalArgumentException.class,
                () -> packet(TerrainPassKind.values().length, TerrainPassKind.MAIN_SOLID));
        assertThrows(NullPointerException.class, () -> packet(0, null));
    }
}
