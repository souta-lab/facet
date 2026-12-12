package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the R-213 remainder: the window capacities that BH10-4
 * left as fixed budgets after it demand-sized the window uniform ring. The
 * descriptor window pool's set cap (8192) and the vertex staging ring's byte
 * cap (16 MiB) each dropped window draws once a frame outgrew them - counted
 * in the capture ledger, but gone from the presentation all the same. The
 * pool now sizes to the frame's counted demand (the form BH10-4 prescribed
 * for it) and the staging ring is a chain that grows by appending buffers,
 * so no window draw is refused for size.
 */
class PackWindowCapacityContractTest {

    private static final long STAGING_BUFFER_BYTES = 16L * 1024L * 1024L;

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    // ------------------------------------------------------------ pool sizing

    @Test
    void windowPoolMaxSetsIsTheQuietFloorUntilDemandOutgrowsIt() {
        assertEquals(8192, PackDescriptorManager.windowPoolMaxSets(0));
        assertEquals(8192, PackDescriptorManager.windowPoolMaxSets(1));
        assertEquals(8192, PackDescriptorManager.windowPoolMaxSets(6000),
                "the reported failure shape (hundreds of entities, demand <= ~6000) "
                        + "keeps the historical pool");
        assertEquals(8192, PackDescriptorManager.windowPoolMaxSets(8192));
        assertEquals(16384, PackDescriptorManager.windowPoolMaxSets(8193));
        assertEquals(32768, PackDescriptorManager.windowPoolMaxSets(20000));
    }

    @Test
    void windowPoolDescriptorCountScalesWithSetsAndProgramNeed() {
        assertEquals(65536, PackDescriptorManager.windowPoolDescriptorCount(8192, 0),
                "a quiet frame's pool is byte-identical to the pre-growth budget");
        assertEquals(65536, PackDescriptorManager.windowPoolDescriptorCount(8192, 8));
        assertEquals(131072, PackDescriptorManager.windowPoolDescriptorCount(16384, 0),
                "a doubled set cap doubles the per-type budget with it");
        assertEquals(131072, PackDescriptorManager.windowPoolDescriptorCount(16384, 8));
        assertEquals(163840, PackDescriptorManager.windowPoolDescriptorCount(8192, 20),
                "a program carrying 20 of one type per set raises that type's budget");
        assertEquals(327680, PackDescriptorManager.windowPoolDescriptorCount(16384, 20));
    }

    // ------------------------------------------------------- staging placement

    @Test
    void stagingPlacementAppendsAStandardBufferForTheFirstDraw() {
        PackFrameExecutor.StagingPlacement placement =
                PackFrameExecutor.placeWindowStaging(List.of(), 0, 0L, 100);
        assertEquals(0, placement.bufferIndex());
        assertEquals(0L, placement.offset());
        assertEquals(STAGING_BUFFER_BYTES, placement.appendSize());
        assertEquals(100L, placement.nextCursor());
    }

    @Test
    void stagingPlacementSizesAnAppendedBufferToAnOversizedDraw() {
        long big = STAGING_BUFFER_BYTES + 12345L;
        PackFrameExecutor.StagingPlacement placement =
                PackFrameExecutor.placeWindowStaging(List.of(), 0, 0L, big);
        assertEquals(big, placement.appendSize(),
                "a draw larger than the standard buffer gets a buffer of its own size");
        assertEquals(0L, placement.offset());
    }

    @Test
    void stagingPlacementAlignsIntoTheCurrentBuffersTail() {
        PackFrameExecutor.StagingPlacement placement = PackFrameExecutor.placeWindowStaging(
                List.of(STAGING_BUFFER_BYTES), 0, 10L, 100);
        assertEquals(0, placement.bufferIndex());
        assertEquals(16L, placement.offset(), "the tail cursor aligns to 16 bytes");
        assertEquals(0L, placement.appendSize());
        assertEquals(116L, placement.nextCursor());
    }

    @Test
    void stagingPlacementMovesToTheNextBufferWhenTheTailIsFull() {
        PackFrameExecutor.StagingPlacement placement = PackFrameExecutor.placeWindowStaging(
                List.of(100L, 100L), 0, 95L, 16);
        assertEquals(1, placement.bufferIndex());
        assertEquals(0L, placement.offset());
        assertEquals(0L, placement.appendSize());
        assertEquals(16L, placement.nextCursor());
    }

    @Test
    void stagingPlacementAppendsWhenTheChainIsExhausted() {
        PackFrameExecutor.StagingPlacement placement = PackFrameExecutor.placeWindowStaging(
                List.of(100L), 0, 100L, 50);
        assertEquals(1, placement.bufferIndex());
        assertEquals(STAGING_BUFFER_BYTES, placement.appendSize());
        assertEquals(0L, placement.offset());
    }

    @Test
    void stagingPlacementSkipsAnExistingBufferTooSmallForTheDraw() {
        PackFrameExecutor.StagingPlacement placement = PackFrameExecutor.placeWindowStaging(
                List.of(100L, 60L), 0, 100L, 80);
        assertEquals(2, placement.bufferIndex(),
                "an existing buffer the draw cannot fit is skipped, never squeezed into");
        assertEquals(STAGING_BUFFER_BYTES, placement.appendSize());
    }

    @Test
    void stagingPlacementReplayFindsTheAppendedOversizedBuffer() {
        long mib = 1024L * 1024L;
        PackFrameExecutor.StagingPlacement first = PackFrameExecutor.placeWindowStaging(
                List.of(16 * mib, 20 * mib), 0, 16 * mib, 22 * mib);
        assertEquals(2, first.bufferIndex(),
                "a draw fitting no existing buffer appends its own at the chain's end");
        assertEquals(22 * mib, first.appendSize());
        PackFrameExecutor.StagingPlacement replay = PackFrameExecutor.placeWindowStaging(
                List.of(16 * mib, 20 * mib, 22 * mib), 0, 16 * mib, 22 * mib);
        assertEquals(2, replay.bufferIndex(),
                "the retained chain serves the same draw from the appended buffer");
        assertEquals(0L, replay.appendSize(), "the replay appends nothing");
    }

    @Test
    void stagingChainServesAWholeDenseFrameAndReplaysItWithoutGrowth() {
        List<Long> sizes = new ArrayList<>();
        int current = 0;
        long cursor = 0L;
        List<long[]> intervals = new ArrayList<>();
        List<PackFrameExecutor.StagingPlacement> firstFrame = new ArrayList<>();
        for (int i = 0; i < 5000; i++) {
            long length = 1024L + (i * 7919L) % 70000L;
            PackFrameExecutor.StagingPlacement placement =
                    PackFrameExecutor.placeWindowStaging(sizes, current, cursor, length);
            if (placement.appendSize() > 0L) {
                assertEquals(sizes.size(), placement.bufferIndex(),
                        "an appended buffer lands at the chain's end");
                sizes.add(placement.appendSize());
            }
            assertTrue(placement.offset() + length <= sizes.get(placement.bufferIndex()),
                    "every draw lands inside its buffer");
            for (long[] interval : intervals) {
                if (interval[0] == placement.bufferIndex()) {
                    assertTrue(placement.offset() + length <= interval[1]
                                    || interval[2] <= placement.offset(),
                            "two draws of one frame never share staging bytes");
                }
            }
            intervals.add(new long[] {placement.bufferIndex(), placement.offset(),
                    placement.offset() + length});
            firstFrame.add(placement);
            current = placement.nextCurrent();
            cursor = placement.nextCursor();
        }
        assertTrue(sizes.size() > 1, "the dense frame outgrew one buffer and the chain grew");

        // The retained chain serves the identical next frame with no growth
        // and the identical walk (the reset discipline the executor applies).
        current = 0;
        cursor = 0L;
        for (int i = 0; i < 5000; i++) {
            long length = 1024L + (i * 7919L) % 70000L;
            PackFrameExecutor.StagingPlacement placement =
                    PackFrameExecutor.placeWindowStaging(sizes, current, cursor, length);
            assertEquals(0L, placement.appendSize(), "the replayed frame appends nothing");
            assertEquals(firstFrame.get(i).bufferIndex(), placement.bufferIndex());
            assertEquals(firstFrame.get(i).offset(), placement.offset());
            current = placement.nextCurrent();
            cursor = placement.nextCursor();
        }
    }

    // ------------------------------------------------------------ source shape

    @Test
    void windowPoolIsCreatedAtTheDemandsSize() throws IOException {
        String manager = source("org/soutalab/facet/vulkan/pack/PackDescriptorManager.java");
        assertTrue(manager.contains("void beginWindowFrame(int slot, int windowDrawDemand)"),
                "R-213: the frame's counted demand reaches the descriptor manager");
        assertTrue(manager.contains("windowPoolMaxSets(windowDemand)"),
                "R-213: the pool is created at the demand's size, not a fixed budget");
        assertFalse(manager.contains(".maxSets(8192)"),
                "R-213: the fixed 8192 set cap is gone from pool creation");
        assertTrue(manager.contains("windowPoolCapacities[index] < windowPoolMaxSets(windowDrawDemand)"),
                "R-213: an undersized pool is recreated at the waited frame-head seat");
    }

    @Test
    void executorPassesTheCountedDemandToTheDescriptorManager() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("descriptors.beginWindowFrame(slot, windowDrawDemand)"),
                "R-213: the BH10-4 demand count feeds the window pool as well as the ring");
    }

    @Test
    void stagingNeverRefusesADrawForSize() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int start = executor.indexOf("WindowStagingLease stageWindowVertices(");
        int end = executor.indexOf("boolean bindWindowDrawSets(", start);
        assertTrue(start >= 0 && end > start, "the staging method keeps its seat");
        String body = executor.substring(start, end);
        assertTrue(body.contains("placeWindowStaging"),
                "R-213: staging places bytes through the growing chain");
        assertFalse(body.contains("return null"),
                "R-213: staging has no size refusal left - the chain always serves");
    }

    @Test
    void windowPoolSizingIsMonotonicPowerOfTwoAndAlwaysCoversDemand() {
        int previous = 0;
        for (int demand = 0; demand <= 300_000; demand += 977) {
            int sets = PackDescriptorManager.windowPoolMaxSets(demand);
            assertTrue(sets >= Math.max(8192, demand), "covers demand " + demand);
            assertEquals(0, sets & (sets - 1), "power of two at demand " + demand);
            assertTrue(sets >= previous, "monotonic at demand " + demand);
            assertTrue(sets == 8192 || sets / 2 < demand,
                    "smallest such power at demand " + demand);
            previous = sets;
        }
        // Descriptor budget: floor, per-set scaling, and saturation.
        for (int maxSets : new int[]{8192, 16384, 32768, 1 << 20}) {
            int previousCount = 0;
            for (int perSet = 0; perSet <= 64; perSet++) {
                int count = PackDescriptorManager.windowPoolDescriptorCount(maxSets, perSet);
                assertTrue(count >= 65536, "historical floor holds");
                assertTrue(count >= previousCount, "monotonic in per-set need");
                assertTrue(count >= Math.min(Integer.MAX_VALUE,
                        (long) maxSets * Math.max(8, perSet)) || count == Integer.MAX_VALUE);
                previousCount = count;
            }
        }
        assertEquals(Integer.MAX_VALUE,
                PackDescriptorManager.windowPoolDescriptorCount(Integer.MAX_VALUE, 64),
                "the budget saturates instead of overflowing");
    }

    @Test
    void stagingPlacementExactFitAndAlignmentBoundaries() {
        // Exact fit in the tail: no append, cursor lands on the buffer end.
        PackFrameExecutor.StagingPlacement exact = PackFrameExecutor.placeWindowStaging(
                List.of(128L), 0, 112L, 16);
        assertEquals(0, exact.bufferIndex());
        assertEquals(112L, exact.offset());
        assertEquals(0L, exact.appendSize());
        assertEquals(128L, exact.nextCursor());
        // One byte past exact fit moves on.
        PackFrameExecutor.StagingPlacement past = PackFrameExecutor.placeWindowStaging(
                List.of(128L, 128L), 0, 112L, 17);
        assertEquals(1, past.bufferIndex());
        assertEquals(0L, past.offset());
        // Alignment: every tail offset is 16-byte aligned, whatever the cursor.
        for (long cursor = 0; cursor < 64; cursor++) {
            PackFrameExecutor.StagingPlacement placed = PackFrameExecutor.placeWindowStaging(
                    List.of(STAGING_BUFFER_BYTES), 0, cursor, 8);
            assertEquals(0L, placed.offset() % 16L, "cursor " + cursor);
            assertTrue(placed.offset() >= cursor, "never overlaps the cursor");
            assertEquals(placed.offset() + 8, placed.nextCursor());
        }
        // A zero-length draw still places inside the chain without appending
        // past an existing buffer.
        PackFrameExecutor.StagingPlacement zero = PackFrameExecutor.placeWindowStaging(
                List.of(64L), 0, 64L, 0);
        assertTrue(zero.offset() + 0 <= 64L || zero.appendSize() > 0L);
    }
}
