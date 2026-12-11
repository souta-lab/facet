package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * tds sink staging scratch (e261, e257 pi candidate 1): every visible terrain
 * command/quad paid 5-6 individual FFM {@code setAtIndex} writes (bounds +
 * alignment checked) into the mapped indirect/sorted segments, plus a
 * {@code new long[2]} per coalesced run. Records are now built in retained
 * heap scratch arrays and land with one {@code MemorySegment.copy} per run.
 * The record/quad layout is a pure function and is exercised directly; the
 * sink seat is device-bound, so its wiring is pinned by source contracts.
 * <p>
 * Execution conversion (issue #451): the record/quad layout functions are executed at
 * non-zero staging offsets (the coalesced-run shape), with sentinel neighbours proving
 * a fill touches exactly its own record, and at the short-index wrap boundary. The
 * one-copy-per-run seat itself needs a live mapped segment, so it stays a documented
 * structural pin.
 */
class Lane1TdsStageScratchContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        throw new IllegalStateException("cannot locate " + repoRelative);
    }

    @Test
    void indirectRecordLayoutIsUnchanged() {
        int[] dst = new int[12];
        // Normal staging shape: firstIndex 0, vertexOffset = firstQuad * 4.
        Lane1TerrainFrontend.fillIndirectRecord(dst, 5, 36, 0, 7 * 4, 42);
        assertArrayEquals(new int[]{0, 0, 0, 0, 0, 36, 1, 0, 28, 42, 0, 0}, dst);
        // Coalesced shape: firstIndex is the sorted-index cursor.
        Lane1TerrainFrontend.fillIndirectRecord(dst, 0, 120, 600, 3 * 4, 9);
        assertArrayEquals(new int[]{120, 1, 600, 12, 9}, java.util.Arrays.copyOf(dst, 5));
    }

    @Test
    void sortedQuadWindingPerStream() {
        short[] dst = new short[6];
        Lane1TerrainFrontend.fillSortedQuad(dst, 0, 40, true);
        assertArrayEquals(new short[]{40, 41, 42, 40, 42, 43}, dst);
        Lane1TerrainFrontend.fillSortedQuad(dst, 0, 40, false);
        assertArrayEquals(new short[]{40, 41, 42, 42, 41, 43}, dst);
    }

    @Test
    void fillsAtStagingOffsetsTouchOnlyTheirOwnRecord() {
        int[] dst = new int[15];
        java.util.Arrays.fill(dst, -777);
        Lane1TerrainFrontend.fillIndirectRecord(dst, 5, 36, 600, 28, 42);
        assertArrayEquals(new int[]{-777, -777, -777, -777, -777,
                36, 1, 600, 28, 42, -777, -777, -777, -777, -777}, dst,
                "a record staged mid-scratch leaves its neighbours untouched");
        // Back-to-back records tile the scratch with no gap or overlap.
        Lane1TerrainFrontend.fillIndirectRecord(dst, 0, 12, 0, 0, 1);
        Lane1TerrainFrontend.fillIndirectRecord(dst, 10, 24, 12, 16, 2);
        assertArrayEquals(new int[]{12, 1, 0, 0, 1, 36, 1, 600, 28, 42, 24, 1, 12, 16, 2}, dst);

        short[] quads = new short[18];
        java.util.Arrays.fill(quads, (short) -9);
        Lane1TerrainFrontend.fillSortedQuad(quads, 6, 100, true);
        Lane1TerrainFrontend.fillSortedQuad(quads, 12, 200, false);
        assertArrayEquals(new short[]{-9, -9, -9, -9, -9, -9,
                100, 101, 102, 100, 102, 103,
                200, 201, 202, 202, 201, 203}, quads,
                "quads staged at run offsets tile exactly and keep their stream winding");
    }

    @Test
    void sortedQuadIndicesWrapAsShortsAtTheBoundary() {
        short[] dst = new short[6];
        // The last quad whose indices still fit a signed short, and the first past it:
        // the fill is a plain narrowing cast, so the wrap is the documented behaviour
        // the span guard upstream keeps production runs away from.
        Lane1TerrainFrontend.fillSortedQuad(dst, 0, 32764, true);
        assertArrayEquals(new short[]{32764, 32765, 32766, 32764, 32766, 32767}, dst);
        Lane1TerrainFrontend.fillSortedQuad(dst, 0, 32765, false);
        assertArrayEquals(new short[]{32765, 32766, 32767, 32767, 32766, -32768}, dst);
    }

    @Test
    void stagingCopiesOncePerRunAndAllocatesNoResult() throws IOException {
        String src = read(FRONTEND);
        assertFalse(src.contains(".setAtIndex("),
                "tds staging must not return to per-element FFM writes");
        assertFalse(src.contains("return new long[]{"),
                "coalesced result must not allocate per run");
        assertTrue(src.contains("MemorySegment.copy(stage, 0, segment, ValueLayout.JAVA_INT,"),
                "normal run lands with one copy");
        assertTrue(src.contains(
                "MemorySegment.copy(tdsSortedScratch, 0, sortedSeg, ValueLayout.JAVA_SHORT,"),
                "coalesced sorted indices land with one copy");
        assertTrue(src.contains(
                "MemorySegment.copy(tdsIndirectScratch, 0, indirectSeg, ValueLayout.JAVA_INT,"),
                "coalesced indirect records land with one copy");
        // Failure path: the copies sit after the span/capacity guard loop, so
        // a rejected coalesce leaves both mapped segments untouched and the
        // caller's fallback staging overwrites from a clean slate.
        int guard = src.indexOf("span > 16_383");
        int sortedCopy = src.indexOf("MemorySegment.copy(tdsSortedScratch");
        assertTrue(guard >= 0 && sortedCopy > guard,
                "segment copies must happen only after every group passed the guard");
    }
}
