package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S3R-2: the arena's paged growth. The behavioural contract the replacement has to keep is the old
 * growth contract minus the copy: existing segments keep their offset, their length and their bytes
 * when the arena grows. The arena cannot be constructed without a device, so the equivalence is
 * pinned at the level the implementation is built from - the page resolution
 * (executed exhaustively below, including the count bound and the fragmentation
 * combination identity; the growth-copy absence is a banned-shape structural pin,
 * documented here per AGENTS.md because a deleted method cannot be executed) -
 * ({@link VulkanArena#pageIndexFor}) over bases accumulated from
 * {@link VulkanArena#pageCapacityBytes} - plus the source contracts that keep the copy path out,
 * and the per-page fragmentation readings' combination.
 */
class VulkanArenaPagingTest {

    @Test
    void anOffsetResolvesToTheLastPageWhoseBaseIsAtOrBelowIt() {
        int[] bases = {0, 100, 250};
        assertEquals(0, VulkanArena.pageIndexFor(bases, 3, 0));
        assertEquals(0, VulkanArena.pageIndexFor(bases, 3, 99));
        // Exactly at capacity: the first byte past page 0's end is page 1's first byte.
        assertEquals(1, VulkanArena.pageIndexFor(bases, 3, 100));
        assertEquals(1, VulkanArena.pageIndexFor(bases, 3, 249));
        assertEquals(2, VulkanArena.pageIndexFor(bases, 3, 250));
        assertEquals(2, VulkanArena.pageIndexFor(bases, 3, 1_000_000));
    }

    @Test
    void aSinglePageResolvesEveryOffsetToPageZero() {
        int[] bases = {0};
        assertEquals(0, VulkanArena.pageIndexFor(bases, 1, 0));
        assertEquals(0, VulkanArena.pageIndexFor(bases, 1, 67_108_863));
    }

    @Test
    void appendingPagesNeverMovesAnExistingOffsetToAnotherPage() {
        // The growth equivalence, stated on the resolution the draws use: bases are append-only,
        // so an offset's page - and with it the segment's buffer and page-local offset - is the
        // same before and after any number of page additions.
        int unit = 4096;
        int[] onePage = {0};
        int[] threePages = {0, 4096, 8192};
        for (int offset : new int[]{0, 1, 2048, 4095}) {
            assertEquals(VulkanArena.pageIndexFor(onePage, 1, offset),
                    VulkanArena.pageIndexFor(threePages, 3, offset),
                    "offset " + offset + " must stay on page 0 when pages are appended");
        }
        // And the bases themselves are the page capacities accumulated, each on the unit.
        long first = VulkanArena.pageCapacityBytes(unit, 0, 4);
        long second = VulkanArena.pageCapacityBytes(unit, 0, 4);
        assertEquals(4096L, first);
        assertEquals(first, (long) threePages[1]);
        assertEquals(first + second, (long) threePages[2]);
    }

    @Test
    void combinedFragmentationKeepsTheIdentityAcrossPages() {
        // Page A: 60 used, then a 40-byte free tail. Page B: a 30-byte hole, then 70 used.
        VulkanArena.Fragmentation a = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 60}, new int[]{60, 40}, new boolean[]{false, true}, 2);
        VulkanArena.Fragmentation b = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 30}, new int[]{30, 70}, new boolean[]{true, false}, 2);
        VulkanArena.Fragmentation combined = VulkanArena.Fragmentation.combine(a, b);
        assertEquals(200, combined.capacity);
        assertEquals(130L, combined.usedBytes);
        assertEquals(30L, combined.holeBytes);
        assertEquals(1, combined.holeCount);
        // The tails add (each page's end slack is growth slack of the same kind); the largest
        // free run does not - no run spans pages, so it is the larger page's run.
        assertEquals(40L, combined.tailBytes);
        assertEquals(40L, combined.largestFreeRunBytes);
        assertEquals(combined.capacity,
                combined.usedBytes + combined.holeBytes + combined.tailBytes,
                "used + holes + tail == capacity survives the combination");
    }

    @Test
    void pageResolutionMatchesALinearReferenceForEveryOffset() {
        int[] bases = {0, 100, 250, 251, 4096};
        for (int offset = -10; offset <= 5000; offset++) {
            int expected = 0;
            for (int i = 0; i < bases.length; i++) {
                if (bases[i] <= offset) {
                    expected = i;
                }
            }
            assertEquals(expected, VulkanArena.pageIndexFor(bases, bases.length, offset),
                    "offset " + offset);
        }
        // Bases past the live page count are scratch from a grown array, never pages.
        assertEquals(1, VulkanArena.pageIndexFor(bases, 2, 5000),
                "only the first pageCount bases resolve");
        assertEquals(0, VulkanArena.pageIndexFor(bases, 1, 5000));
    }

    @Test
    void fragmentationSummaryIgnoresScratchAndRejectsBrokenSnapshots() {
        // Entries past count are caller scratch: a stale free tail there must not
        // be promoted into this page's tail.
        VulkanArena.Fragmentation f = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 60, 60}, new int[]{60, 40, 40},
                new boolean[]{false, false, true}, 2);
        assertEquals(100L, f.usedBytes);
        assertEquals(0L, f.tailBytes);
        assertEquals(0, f.holeCount);
        assertEquals("FACET_ARENA_FRAGMENTATION capacity=100 used=100 holes=0 holeBytes=0"
                + " largestHole=0 tailBytes=0 largestFreeRun=0", f.line());
        assertThrows(IllegalArgumentException.class, () ->
                VulkanArena.summarizeFragmentation(100, null, new int[0], new boolean[0], 0));
        assertThrows(IllegalArgumentException.class, () ->
                VulkanArena.summarizeFragmentation(100, new int[1], new int[1], new boolean[1], 2));
        assertThrows(IllegalArgumentException.class, () ->
                VulkanArena.summarizeFragmentation(100, new int[1], new int[2], new boolean[1]));
        // An empty page is all tail when its one free range reaches the end.
        VulkanArena.Fragmentation empty = VulkanArena.summarizeFragmentation(64,
                new int[]{0}, new int[]{64}, new boolean[]{true}, 1);
        assertEquals(64L, empty.tailBytes);
        assertEquals(64L, empty.largestFreeRunBytes);
        assertEquals(0L, empty.usedBytes);
    }

    @Test
    void fragmentationCombineIsAssociativeAndKeepsTheIdentity() {
        VulkanArena.Fragmentation a = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 60}, new int[]{60, 40}, new boolean[]{false, true}, 2);
        VulkanArena.Fragmentation b = VulkanArena.summarizeFragmentation(50,
                new int[]{0, 10, 40}, new int[]{10, 30, 10},
                new boolean[]{true, false, false}, 3);
        VulkanArena.Fragmentation c = VulkanArena.summarizeFragmentation(30,
                new int[]{0}, new int[]{30}, new boolean[]{false}, 1);
        VulkanArena.Fragmentation left = VulkanArena.Fragmentation.combine(
                VulkanArena.Fragmentation.combine(a, b), c);
        VulkanArena.Fragmentation right = VulkanArena.Fragmentation.combine(a,
                VulkanArena.Fragmentation.combine(b, c));
        assertEquals(left.capacity, right.capacity);
        assertEquals(left.usedBytes, right.usedBytes);
        assertEquals(left.holeBytes, right.holeBytes);
        assertEquals(left.holeCount, right.holeCount);
        assertEquals(left.tailBytes, right.tailBytes);
        assertEquals(left.largestFreeRunBytes, right.largestFreeRunBytes);
        assertEquals(180, left.capacity);
        assertEquals(left.capacity, left.usedBytes + left.holeBytes + left.tailBytes);
        assertEquals(40L, left.largestFreeRunBytes,
                "the largest run is a page's own run, never a sum across pages");
    }

    @Test
    void theArenaHasNoGrowthCopyLeft() throws java.io.IOException {
        String source = java.nio.file.Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java"));
        // The one capacity call allowed to remain is the readback verify buffer's own growth;
        // a page buffer growing by capacity would be the copy path returning.
        assertTrue(source.contains("this.verifyBuffer.ensureCapacity"),
                "the readback verify buffer still grows by capacity");
        assertFalse(source.replace("this.verifyBuffer.ensureCapacity", "").contains("ensureCapacity"),
                "the verify buffer's call is the only ensureCapacity left in the arena");
        assertFalse(source.contains("private void grow("),
                "the doubling grow is deleted, not bypassed");
        assertTrue(source.contains("private Page addPage(int neededBytes)"),
                "page addition is the arena's one growth path");
        assertTrue(source.contains("public VulkanBuffer buffer()"),
                "a segment resolves its own page's buffer");
        assertTrue(source.contains("public int pageByteOffset()"),
                "a segment names its offset inside its page, which is what binds and copies use");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static java.nio.file.Path findRepoFile(String repoRelative) {
        java.nio.file.Path direct = java.nio.file.Paths.get(repoRelative);
        if (java.nio.file.Files.exists(direct)) {
            return direct;
        }
        java.nio.file.Path fromModule = java.nio.file.Paths.get("..").resolve(repoRelative);
        if (java.nio.file.Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + java.nio.file.Paths.get("").toAbsolutePath());
    }
}
