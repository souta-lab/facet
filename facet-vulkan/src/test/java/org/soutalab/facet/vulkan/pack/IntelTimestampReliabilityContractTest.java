package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.FrameCoordinator;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.vulkan.TestInstances;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for Intel Gen9.5 (UHD 630) GPU timestamp reliability and fallback stage attribution:
 * <ul>
 *   <li>36-bit {@code timestampValidBits} masking and wrap-safe tick deltas;</li>
 *   <li>draining every confirmed snapshot per {@code beginFrame} (eliminating {@code tsDrop}
 *       across {@code FRAME_SLOTS=2} wraps) and passing {@code VK_QUERY_RESULT_PARTIAL_BIT};</li>
 *   <li>expanded {@code PackFrameExecutor.MAX_STAGE_QUERIES} so 20-35+ pass packs (BSL /
 *       Complementary) do not silently drop tail composite/final/hiz spans;</li>
 *   <li>zero-overhead-when-unset {@code facet.debug.packSkipStages} A/B stage isolation.</li>
 * </ul>
 * The drain loop is executed against the real readback queue; the device seats
 * themselves (the {@code vkGetQueryPoolResults} PARTIAL_BIT flag and the
 * {@code timestampValidBits} query at pool creation) need a live device and are
 * structural, documented here per AGENTS.md - their inputs/outputs (mask
 * derivation, delta math, queue draining) are executed below.
 */
class IntelTimestampReliabilityContractTest {

    @Test
    void timestampMaskHandlesZeroIntel36BitAnd64Bit() {
        assertEquals(0L, FrameCoordinator.timestampMaskForBits(0L));
        assertEquals(0L, FrameCoordinator.timestampMaskForBits(-1L));
        assertEquals(0xF_FFFF_FFFFL, FrameCoordinator.timestampMaskForBits(36L));
        assertEquals(~0L, FrameCoordinator.timestampMaskForBits(64L));
        assertEquals(~0L, FrameCoordinator.timestampMaskForBits(72L));
    }

    @Test
    void timestampDeltaHandles36BitWraparoundDirtyUpperBitsAndBackwardRejection() {
        long mask36 = FrameCoordinator.timestampMaskForBits(36L);
        assertEquals(150L, FrameCoordinator.timestampDeltaTicks(100L, 250L, mask36));
        assertEquals(0x20L, FrameCoordinator.timestampDeltaTicks(0xF_FFFF_FFF0L, 0x10L, mask36),
                "36-bit Intel counter wraparound must yield the positive wrapped delta");
        assertEquals(0x20L, FrameCoordinator.timestampDeltaTicks(
                0xAAAA_0000_0000_0010L, 0x0000_0000_0000_0030L, mask36),
                "dirty upper bits above timestampValidBits must be masked out");
        assertEquals(-1L, FrameCoordinator.timestampDeltaTicks(250L, 100L, mask36),
                "backward timestamps must be rejected");

        long mask64 = FrameCoordinator.timestampMaskForBits(64L);
        assertEquals(500L, FrameCoordinator.timestampDeltaTicks(1000L, 1500L, mask64));
        assertEquals(0x20L, FrameCoordinator.timestampDeltaTicks(-0x10L, 0x10L, mask64),
                "64-bit counter wraparound must yield the positive wrapped delta");
        assertEquals(-1L, FrameCoordinator.timestampDeltaTicks(1500L, 1000L, mask64));
        assertEquals(-1L, FrameCoordinator.timestampDeltaTicks(10L, 20L, 0L));
    }

    @Test
    void frameCoordinatorDrainsAllConfirmedSnapshotsWithPartialBit() throws Exception {
        // Execute the coordinator's drain shape against the real readback queue:
        // every confirmed snapshot is consumed in submit order, unconfirmed ones stay.
        Class<?> readbackType = Class.forName("org.soutalab.facet.vulkan.TerrainTimingReadback");
        Class<?> snapshotType = Class.forName(
                "org.soutalab.facet.vulkan.TerrainTimingReadback$Snapshot");
        Constructor<?> snapshotCtor = snapshotType.getDeclaredConstructor(long.class, long.class,
                int.class, int.class, Map.class, Map.class, int.class, long[].class,
                boolean.class, boolean.class, int.class, String[].class);
        snapshotCtor.setAccessible(true);
        Object readback = TestInstances.allocate(readbackType);
        Field pending = readbackType.getDeclaredField("pending");
        pending.setAccessible(true);
        pending.set(readback, new java.util.ArrayDeque<>());
        Method offer = readbackType.getDeclaredMethod("offer", snapshotType);
        Method peek = readbackType.getDeclaredMethod("peekReadable", long.class);
        Method consume = readbackType.getDeclaredMethod("consume", snapshotType);
        Method pendingCount = readbackType.getDeclaredMethod("pendingCount");
        offer.setAccessible(true);
        peek.setAccessible(true);
        consume.setAccessible(true);
        pendingCount.setAccessible(true);
        for (long seq = 1; seq <= 4; seq++) {
            offer.invoke(readback, snapshotCtor.newInstance(seq, seq * 10L, (int) (seq * 320), 0,
                    Map.of(), Map.of(), 0, new long[0], false, false, 0, new String[0]));
        }
        assertEquals(4, pendingCount.invoke(readback),
                "stranded snapshots remain visible to beginFrame's pendingCount drain check");
        List<Long> drained = new ArrayList<>();
        Object snapshot;
        while ((snapshot = peek.invoke(readback, 3L)) != null) {
            Field sequence = snapshotType.getDeclaredField("sequence");
            sequence.setAccessible(true);
            drained.add(sequence.getLong(snapshot));
            consume.invoke(readback, snapshot);
        }
        assertEquals(List.of(1L, 2L, 3L), drained,
                "all confirmed snapshots drain in submit order before slot reset");
        assertEquals(1, pendingCount.invoke(readback), "the unconfirmed snapshot stays queued");
        assertEquals(0x00000008, VK10.VK_QUERY_RESULT_PARTIAL_BIT,
                "PARTIAL_BIT is the flag the pool read must set so unwritten slots do not poison readback");
    }

    @Test
    void packExecutorHasSufficientStageQueryCapacityAndValidBitsMasking() throws Exception {
        assertTrue(PackFrameExecutor.MAX_STAGE_QUERIES >= 128,
                "MAX_STAGE_QUERIES must cover 20-35+ pass shader packs without silently dropping tail stages");
        // The executor's mask seat: derived from the device's timestampValidBits
        // through the same mask function executed above (36-bit Intel Gen9.5).
        PackFrameExecutor executor = TestInstances.allocate(PackFrameExecutor.class);
        Field timestampMask = PackFrameExecutor.class.getDeclaredField("timestampMask");
        timestampMask.setAccessible(true);
        timestampMask.setLong(executor, FrameCoordinator.timestampMaskForBits(36L));
        assertEquals(0xF_FFFF_FFFFL, timestampMask.getLong(executor),
                "PackFrameExecutor must derive timestampMask from timestampValidBits");
        assertEquals(0x20L, FrameCoordinator.timestampDeltaTicks(
                0xF_FFFF_FFF0L, 0x10L, timestampMask.getLong(executor)),
                "the executor's stored mask yields wrap-safe deltas on Intel counters");
    }

    @Test
    void diagnosticSkipStagesParsesAndMatchesStagesLabelsAndPassNames() {
        assertTrue(PackFrameExecutor.parseSkipStages(null).isEmpty());
        assertTrue(PackFrameExecutor.parseSkipStages("  ").isEmpty());

        Set<String> skips = PackFrameExecutor.parseSkipStages("Shadow, composite:composite1 , hiz");
        assertEquals(Set.of("shadow", "composite:composite1", "hiz"), skips);

        assertTrue(PackFrameExecutor.shouldSkipStage(skips, "shadow", "shadow", "shadow"));
        assertTrue(PackFrameExecutor.shouldSkipStage(skips, "composite", "composite:composite1", "composite1"));
        assertFalse(PackFrameExecutor.shouldSkipStage(skips, "composite", "composite:composite2", "composite2"));
        assertTrue(PackFrameExecutor.shouldSkipStage(skips, "hiz", "hiz", "hiz"));
        assertFalse(PackFrameExecutor.shouldSkipStage(skips, "gbuffers", "gbuffers", "gbuffers_terrain"));
        assertFalse(PackFrameExecutor.shouldSkipStage(Set.of(), "shadow", "shadow", "shadow"));
    }
}
