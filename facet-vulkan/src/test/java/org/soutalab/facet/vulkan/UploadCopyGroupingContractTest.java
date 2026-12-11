package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for D-2 (q-facet-v040-0162): {@code VulkanContext.flushUploads} must regroup the
 * pending staging copies by destination buffer before recording, instead of batching only
 * consecutive same-destination runs. Terrain section uploads interleave general/axis/aux
 * destinations per section, so consecutive-only batching recorded one {@code vkCmdCopyBuffer}
 * per column per section (48 calls for 16 sections) where one call per destination (3)
 * records the same regions. The regrouping is pinned by source shape because the mechanism
 * lives inside a device-bound method: destinations are resolved once up front, visited in
 * first-appearance order, copies within one destination keep their record order, deleted
 * destinations are still skipped and counted, and the 64-region chunk limit still applies
 * per recorded call. The regrouping seats inside the device-bound method remain
 * structural pins (documented here per AGENTS.md); the upload-ring slot selection
 * they feed is a pure function and is executed exhaustively below.
 */
class UploadCopyGroupingContractTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static String flushUploadsBody() throws IOException {
        String source = read(CONTEXT);
        int start = source.indexOf("public void flushUploads()");
        assertTrue(start >= 0, "flushUploads must exist");
        int end = source.indexOf("public void awaitUploads()", start);
        assertTrue(end > start, "flushUploads body must be delimited by awaitUploads");
        return source.substring(start, end);
    }

    @Test
    void destinationsAreResolvedOnceUpFrontAndDeletedOnesSkipped() throws IOException {
        String body = flushUploadsBody();
        assertTrue(body.contains("destinations[i] = this.pendingUploads.get(i).target.buffer();"),
                "each pending copy's destination handle is resolved once, before recording");
        assertTrue(body.contains("this.uploadSkippedDeletedDestinations++;"),
                "a destination that resolved to VK_NULL_HANDLE is still skipped and counted");
    }

    @Test
    void copiesAreRegroupedByDestinationInFirstAppearanceOrder() throws IOException {
        String body = flushUploadsBody();
        assertTrue(body.contains("distinctDestinations[distinctCount++] = destination;"),
                "distinct destinations are collected in first-appearance order");
        assertTrue(body.contains("long batchDestination = distinctDestinations[d];"),
                "recording iterates one destination group at a time");
        assertTrue(body.contains("if (destinations[i] != batchDestination)"),
                "within a group only that destination's copies are recorded");
        assertFalse(body.contains("destination != batchDestination || batchCount == maxBatchRegions"),
                "the old consecutive-run split (one call per destination switch) is gone");
    }

    @Test
    void regionChunkLimitStillAppliesPerRecordedCall() throws IOException {
        String body = flushUploadsBody();
        assertTrue(body.contains("int maxBatchRegions = Math.min(64, this.pendingUploads.size());"),
                "the 64-region cap per vkCmdCopyBuffer is unchanged");
        assertTrue(body.contains("if (batchCount == maxBatchRegions)"),
                "a full chunk is flushed before recording the next region of the same destination");
    }

    @Test
    void uploadRingPacksConsecutiveCopiesIntoCurrentSlotBeforeAdvancing() {
        boolean[] free = new boolean[16];
        java.util.Arrays.fill(free, true);
        long[] cursor = new long[16];
        long slotBytes = 1L << 20;

        int first = VulkanContext.facet$selectWritableSlot(-1, free, cursor, slotBytes, 64 * 1024);
        org.junit.jupiter.api.Assertions.assertEquals(0, first);
        cursor[0] += 64 * 1024;

        // Second small copy must pack into slot 0 instead of round-robining into slot 1.
        int second = VulkanContext.facet$selectWritableSlot(first, free, cursor, slotBytes, 64 * 1024);
        org.junit.jupiter.api.Assertions.assertEquals(0, second);
        cursor[0] += 64 * 1024;

        // Only once slot 0 cannot fit the copy does selection advance to slot 1.
        int overflow = VulkanContext.facet$selectWritableSlot(second, free, cursor, slotBytes, 960 * 1024);
        org.junit.jupiter.api.Assertions.assertEquals(1, overflow);

        // In-flight slots (free == false) are skipped.
        free[0] = false;
        free[1] = false;
        int nextFree = VulkanContext.facet$selectWritableSlot(1, free, cursor, slotBytes, 64 * 1024);
        org.junit.jupiter.api.Assertions.assertEquals(2, nextFree);
    }
    @Test
    void uploadRingSelectionWrapsExactFitsAndRefusesWhenNothingFits() {
        long slotBytes = 1000L;
        boolean[] free = {true, true, true, true};
        long[] cursor = {1000, 999, 0, 500};
        // Exact fit counts: cursor + bytes == slotBytes is writable.
        assertEquals(1, VulkanContext.facet$selectWritableSlot(0, free, cursor, slotBytes, 1));
        assertEquals(3, VulkanContext.facet$selectWritableSlot(3, free, cursor, slotBytes, 500));
        // Wrap-around: starting past the last usable slot cycles to the first free fit.
        assertEquals(2, VulkanContext.facet$selectWritableSlot(3, free, cursor, slotBytes, 501));
        // An out-of-range current slot restarts the scan at slot 0.
        assertEquals(2, VulkanContext.facet$selectWritableSlot(99, free, cursor, slotBytes, 501));
        assertEquals(1, VulkanContext.facet$selectWritableSlot(-5, free, cursor, slotBytes, 1));
        // Nothing fits an oversize copy, and nothing is chosen when every slot is in flight.
        assertEquals(-1, VulkanContext.facet$selectWritableSlot(0, free, cursor, slotBytes, 1001));
        boolean[] busy = {false, false, false, false};
        assertEquals(-1, VulkanContext.facet$selectWritableSlot(0, busy, cursor, slotBytes, 1));
        // A zero-byte copy still needs a free slot, and packs into the current one.
        assertEquals(3, VulkanContext.facet$selectWritableSlot(3, free, cursor, slotBytes, 0));
        // Selection is a pure query: cursors and free flags are untouched.
        assertEquals(999L, cursor[1]);
        assertTrue(free[1]);
    }

    @Test
    void uploadRingSelectionPrefersCurrentThenEarliestFreeFit() {
        boolean[] free = {true, false, true, true};
        long[] cursor = {0, 0, 0, 0};
        for (int current = 0; current < 4; current++) {
            int chosen = VulkanContext.facet$selectWritableSlot(current, free, cursor, 100L, 10L);
            int expected = current;
            while (!free[expected]) {
                expected = (expected + 1) % 4;
            }
            assertEquals(expected, chosen, "current slot " + current);
        }
    }

}
