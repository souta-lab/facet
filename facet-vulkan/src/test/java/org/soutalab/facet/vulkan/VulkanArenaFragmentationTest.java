package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 433: the arena fragmentation instrument (D6's missing meter).
 * <p>
 * The D6 record left the 40/13 MiB allocation-versus-use headroom as a monitoring item because no meter
 * separated the free space into holes stranded between live segments and the tail at the end of the
 * capacity. The instrument's core is a pure aggregation over a segment-list snapshot
 * ({@code VulkanArena.summarizeFragmentation}), because the arena itself cannot be constructed without a
 * device; these tests pin the split on synthetic snapshots shaped like the lists the arena produces
 * (offset order, contiguous, free ranges merged), the identity every reading must satisfy, and the census
 * line's format. The wiring - the arena walking its own list and the line riding the upload census - is
 * pinned as a source contract, and the first measured values are a fixture leg's to record.
 * <p>
 * Structural pin retained per AGENTS.md: {@code theCensusReportRidesTheUploadCensus} is a source-string
 * assertion because its seats are device-bound - {@code fragmentation()} walks a live arena's segment
 * list and {@code reportUploadCensus()} is private census output, and an arena cannot be constructed
 * without a Vulkan device, so neither can be executed here; the shape of that wiring (the fragmentation
 * line riding the same gated census report, the reading coming from the pure aggregation) is itself the
 * contract. Everything reachable without a device - both {@code summarizeFragmentation} forms,
 * {@code Fragmentation.combine}, the {@code largestFreeRunBytes} derivation, and {@code line()} - is
 * executed directly below, including boundary snapshots.
 */
class VulkanArenaFragmentationTest {

    private static VulkanArena.Fragmentation summarize(int capacity, int[] offsets, int[] lengths,
            boolean[] free) {
        VulkanArena.Fragmentation reading =
                VulkanArena.summarizeFragmentation(capacity, offsets, lengths, free);
        assertEquals(capacity, reading.usedBytes + reading.holeBytes + reading.tailBytes,
                "every reading satisfies used + holes + tail == capacity");
        return reading;
    }

    @Test
    void noFreeSpaceAtAll() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 60}, new int[]{60, 40}, new boolean[]{false, false});

        assertEquals(100L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(0L, reading.holeBytes);
        assertEquals(0L, reading.largestHoleBytes);
        assertEquals(0L, reading.tailBytes);
    }

    @Test
    void tailOnlyWhenTheLastRangeIsFreeAndReachesTheEnd() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 60}, new int[]{60, 40}, new boolean[]{false, true});

        assertEquals(60L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(0L, reading.holeBytes);
        assertEquals(40L, reading.tailBytes, "the free range at the end is growth slack, not a hole");
    }

    @Test
    void holesOnlyWhenUsedSpaceReachesTheEnd() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 30, 50}, new int[]{30, 20, 50}, new boolean[]{false, true, false});

        assertEquals(80L, reading.usedBytes);
        assertEquals(1, reading.holeCount);
        assertEquals(20L, reading.holeBytes);
        assertEquals(20L, reading.largestHoleBytes);
        assertEquals(0L, reading.tailBytes);
    }

    @Test
    void holesAndTailTogetherWithTheLargestHoleNamed() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 20, 40, 50, 80},
                new int[]{10, 10, 20, 10, 30, 20},
                new boolean[]{false, true, false, true, false, true});

        assertEquals(60L, reading.usedBytes);
        assertEquals(2, reading.holeCount);
        assertEquals(20L, reading.holeBytes);
        assertEquals(10L, reading.largestHoleBytes);
        assertEquals(20L, reading.tailBytes);
    }

    @Test
    void theLargestHoleIsTheMaximumNotTheFirst() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 35, 45, 70},
                new int[]{10, 25, 10, 25, 30},
                new boolean[]{false, true, false, true, false});

        assertEquals(2, reading.holeCount);
        assertEquals(50L, reading.holeBytes);
        assertEquals(25L, reading.largestHoleBytes);
        assertEquals(0L, reading.tailBytes);
    }

    @Test
    void aPristineArenaIsAllTail() {
        // A fresh arena is one free range over the whole capacity: nothing is stranded, everything is tail.
        VulkanArena.Fragmentation reading = summarize(1048576,
                new int[]{0}, new int[]{1048576}, new boolean[]{true});

        assertEquals(0L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(1048576L, reading.tailBytes);
    }

    @Test
    void justGrownShapeKeepsTheAppendedSlackInTheTail() {
        // Growth appends a free tail behind the live ranges; a hole left by an earlier free stays a hole.
        VulkanArena.Fragmentation reading = summarize(1048576,
                new int[]{0, 100000, 200000, 524288},
                new int[]{100000, 100000, 324288, 524288},
                new boolean[]{false, true, false, true});

        assertEquals(424288L, reading.usedBytes);
        assertEquals(1, reading.holeCount);
        assertEquals(100000L, reading.holeBytes);
        assertEquals(524288L, reading.tailBytes,
                "the appended half is tail: growth slack, not fragmentation");
    }

    @Test
    void aFreeLastRangeThatStopsShortOfTheEndIsAHole() {
        // The tail is defined by reaching the capacity's end; a snapshot whose last range is free but
        // stops short (not a shape the arena produces - its list always covers the capacity) counts that
        // range as a hole rather than inventing tail bytes beyond it.
        VulkanArena.Fragmentation reading = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 60}, new int[]{60, 30}, new boolean[]{false, true});

        assertEquals(1, reading.holeCount);
        assertEquals(30L, reading.holeBytes);
        assertEquals(0L, reading.tailBytes);
    }

    @Test
    void anEmptySnapshotReadsAsAllZero() {
        VulkanArena.Fragmentation reading =
                VulkanArena.summarizeFragmentation(0, new int[0], new int[0], new boolean[0]);

        assertEquals(0L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(0L, reading.tailBytes);
    }

    @Test
    void theCountBoundedFormIgnoresScratchPastTheCount() {
        // The arena's snapshot scratch is grown, never shrunk: after a call with many segments, a later
        // call with fewer leaves stale entries past the count. Poison them with a free range that would
        // read as a tail if the aggregation walked the array length instead of the count.
        int[] offsets = {0, 60, 90};
        int[] lengths = {60, 40, 10};
        boolean[] free = {false, false, true};
        VulkanArena.Fragmentation reading =
                VulkanArena.summarizeFragmentation(100, offsets, lengths, free, 2);

        assertEquals(100L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(0L, reading.tailBytes, "the stale third entry is scratch, not a range");
    }

    @Test
    void raggedSnapshotArraysAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> VulkanArena.summarizeFragmentation(100,
                new int[]{0}, new int[]{10, 20}, new boolean[]{true}),
                "a snapshot whose arrays disagree names no ranges and must not be aggregated");
    }

    @Test
    void theCensusLineNamesEveryField() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 20, 40, 50, 80},
                new int[]{10, 10, 20, 10, 30, 20},
                new boolean[]{false, true, false, true, false, true});

        assertEquals("FACET_ARENA_FRAGMENTATION capacity=100 used=60 holes=2 holeBytes=20 "
                + "largestHole=10 tailBytes=20 largestFreeRun=20", reading.line());
    }

    @Test
    void largestFreeRunIsTheTailWhenTheTailBeatsEveryHole() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 20, 30}, new int[]{10, 10, 10, 70},
                new boolean[]{false, true, false, true});

        assertEquals(20L, reading.usedBytes);
        assertEquals(10L, reading.largestHoleBytes);
        assertEquals(70L, reading.tailBytes);
        assertEquals(70L, reading.largestFreeRunBytes,
                "the largest contiguous free run counts the tail, not only holes");
    }

    @Test
    void largestFreeRunIsTheHoleWhenTheHoleBeatsTheTail() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 70, 90}, new int[]{10, 60, 20, 10},
                new boolean[]{false, true, false, true});

        assertEquals(60L, reading.largestHoleBytes);
        assertEquals(10L, reading.tailBytes);
        assertEquals(60L, reading.largestFreeRunBytes);
    }

    @Test
    void largestFreeRunBoundariesWithNoFreeSpaceAndAPristineArena() {
        VulkanArena.Fragmentation full = summarize(100,
                new int[]{0}, new int[]{100}, new boolean[]{false});
        assertEquals(0L, full.largestFreeRunBytes, "no free range means no free run");

        VulkanArena.Fragmentation pristine = summarize(100,
                new int[]{0}, new int[]{100}, new boolean[]{true});
        assertEquals(100L, pristine.largestFreeRunBytes,
                "a pristine arena's whole capacity is one free run");
        assertEquals(100, pristine.capacity);
    }

    @Test
    void aLeadingFreeRangeIsAHoleNotTail() {
        VulkanArena.Fragmentation reading = summarize(50,
                new int[]{0, 20}, new int[]{20, 30}, new boolean[]{true, false});

        assertEquals(30L, reading.usedBytes);
        assertEquals(1, reading.holeCount);
        assertEquals(20L, reading.holeBytes);
        assertEquals(0L, reading.tailBytes, "only a free range reaching the end is tail");
        assertEquals(20L, reading.largestFreeRunBytes);
    }

    @Test
    void adjacentUnmergedFreeRangesCountSeparatelyExceptTheTail() {
        // The arena merges adjacent free ranges, but the aggregation must not silently merge a
        // snapshot that arrives unmerged: each non-tail free range is its own hole.
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 20, 30, 40}, new int[]{10, 10, 10, 10, 60},
                new boolean[]{false, true, true, false, true});

        assertEquals(20L, reading.usedBytes);
        assertEquals(2, reading.holeCount);
        assertEquals(20L, reading.holeBytes);
        assertEquals(10L, reading.largestHoleBytes);
        assertEquals(60L, reading.tailBytes);
        assertEquals(60L, reading.largestFreeRunBytes);
    }

    @Test
    void everyFreeRangeButTheLastIsAHoleWhenNothingIsUsed() {
        VulkanArena.Fragmentation reading = summarize(90,
                new int[]{0, 30}, new int[]{30, 60}, new boolean[]{true, true});

        assertEquals(0L, reading.usedBytes);
        assertEquals(1, reading.holeCount);
        assertEquals(30L, reading.holeBytes);
        assertEquals(60L, reading.tailBytes);
    }

    @Test
    void zeroLengthRangesContributeNoBytes() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 0, 0, 60}, new int[]{0, 0, 60, 40},
                new boolean[]{false, true, false, true});

        assertEquals(60L, reading.usedBytes);
        assertEquals(1, reading.holeCount, "the zero-length free range still counts as a hole range");
        assertEquals(0L, reading.holeBytes);
        assertEquals(0L, reading.largestHoleBytes);
        assertEquals(40L, reading.tailBytes);
        assertEquals(40L, reading.largestFreeRunBytes);

        VulkanArena.Fragmentation emptyTail = summarize(60,
                new int[]{0, 60}, new int[]{60, 0}, new boolean[]{false, true});
        assertEquals(0, emptyTail.holeCount,
                "a zero-length free range at the very end is the tail, not a hole");
        assertEquals(0L, emptyTail.tailBytes);
        assertEquals(0L, emptyTail.largestFreeRunBytes);
    }

    @Test
    void aCountOfZeroIgnoresEveryScratchEntry() {
        VulkanArena.Fragmentation reading = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 60}, new int[]{60, 40}, new boolean[]{false, true}, 0);

        assertEquals(100, reading.capacity, "the capacity is reported as given");
        assertEquals(0L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(0L, reading.holeBytes);
        assertEquals(0L, reading.tailBytes);
        assertEquals(0L, reading.largestFreeRunBytes);
    }

    @Test
    void theCountBoundedTailIsTheLastCountedRangeNotTheScratch() {
        // The counted last range reaches the end, so it is the tail even though poisoned scratch
        // follows it in the arrays.
        VulkanArena.Fragmentation reading = VulkanArena.summarizeFragmentation(100,
                new int[]{0, 60, 100}, new int[]{60, 40, 999},
                new boolean[]{false, true, true}, 2);

        assertEquals(60L, reading.usedBytes);
        assertEquals(0, reading.holeCount);
        assertEquals(40L, reading.tailBytes);
        assertEquals(40L, reading.largestFreeRunBytes);
    }

    @Test
    void nullSnapshotArraysAreRefusedInBothForms() {
        int[] offsets = {0};
        int[] lengths = {10};
        boolean[] free = {true};
        assertThrows(IllegalArgumentException.class,
                () -> VulkanArena.summarizeFragmentation(10, null, lengths, free));
        assertThrows(IllegalArgumentException.class,
                () -> VulkanArena.summarizeFragmentation(10, offsets, null, free));
        assertThrows(IllegalArgumentException.class,
                () -> VulkanArena.summarizeFragmentation(10, offsets, lengths, null));
        assertThrows(IllegalArgumentException.class,
                () -> VulkanArena.summarizeFragmentation(10, null, lengths, free, 1));
        assertThrows(IllegalArgumentException.class,
                () -> VulkanArena.summarizeFragmentation(10, offsets, null, free, 1));
        assertThrows(IllegalArgumentException.class,
                () -> VulkanArena.summarizeFragmentation(10, offsets, lengths, null, 1));
    }

    @Test
    void raggedFreeArrayAndOutOfRangeCountsAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> VulkanArena.summarizeFragmentation(100,
                new int[]{0, 50}, new int[]{50, 50}, new boolean[]{true}),
                "a short free array is as ragged as a short lengths array");
        assertThrows(IllegalArgumentException.class, () -> VulkanArena.summarizeFragmentation(100,
                new int[]{0}, new int[]{100}, new boolean[]{true}, -1),
                "a negative count names no snapshot");
        assertThrows(IllegalArgumentException.class, () -> VulkanArena.summarizeFragmentation(100,
                new int[]{0}, new int[]{50, 50}, new boolean[]{true, true}, 2),
                "the count may not run past the offsets array");
        assertThrows(IllegalArgumentException.class, () -> VulkanArena.summarizeFragmentation(100,
                new int[]{0, 50}, new int[]{100}, new boolean[]{true, true}, 2),
                "the count may not run past the lengths array");
        assertThrows(IllegalArgumentException.class, () -> VulkanArena.summarizeFragmentation(100,
                new int[]{0, 50}, new int[]{50, 50}, new boolean[]{true}, 2),
                "the count may not run past the free array");
    }

    @Test
    void theTailTestDoesNotOverflowNearIntegerMax() {
        int capacity = Integer.MAX_VALUE;
        VulkanArena.Fragmentation reading = summarize(capacity,
                new int[]{0, capacity - 10}, new int[]{capacity - 10, 10},
                new boolean[]{false, true});

        assertEquals((long) capacity - 10, reading.usedBytes);
        assertEquals(10L, reading.tailBytes,
                "offset + length is compared in long, so reaching Integer.MAX_VALUE is still tail");
        assertEquals(0, reading.holeCount);

        // A last free range overshooting the capacity is not the tail: it stops nowhere the
        // capacity ends, so it counts as a hole rather than wrapping into a match.
        VulkanArena.Fragmentation overshoot = VulkanArena.summarizeFragmentation(capacity,
                new int[]{0, capacity - 5}, new int[]{capacity - 5, 10},
                new boolean[]{false, true});
        assertEquals(1, overshoot.holeCount);
        assertEquals(10L, overshoot.holeBytes);
        assertEquals(0L, overshoot.tailBytes);
    }

    @Test
    void byteSumsAccumulateAsLongBeyondTheIntRange() {
        // Not a snapshot one arena page can produce (its capacity is an int); this pins that the
        // aggregation itself accumulates in long, which the multi-page combine relies on.
        VulkanArena.Fragmentation reading = VulkanArena.summarizeFragmentation(Integer.MAX_VALUE,
                new int[]{0, 2000000000}, new int[]{2000000000, 2000000000},
                new boolean[]{false, false});

        assertEquals(4000000000L, reading.usedBytes);
    }

    @Test
    void combineAddsBytesAndTailsButMaxesTheLargestRuns() {
        VulkanArena.Fragmentation a = summarize(100,
                new int[]{0, 60, 70}, new int[]{60, 10, 30},
                new boolean[]{false, true, true});
        VulkanArena.Fragmentation b = summarize(50,
                new int[]{0, 10, 35}, new int[]{10, 25, 15},
                new boolean[]{false, true, true});

        VulkanArena.Fragmentation combined = VulkanArena.Fragmentation.combine(a, b);

        assertEquals(150, combined.capacity);
        assertEquals(70L, combined.usedBytes);
        assertEquals(2, combined.holeCount);
        assertEquals(35L, combined.holeBytes);
        assertEquals(25L, combined.largestHoleBytes, "the largest hole is the larger page's, not the sum");
        assertEquals(45L, combined.tailBytes, "each page's end slack is growth slack, so tails add");
        assertEquals(30L, combined.largestFreeRunBytes,
                "a free run never spans pages: the larger run wins, not the summed tails");
        assertEquals(combined.capacity,
                combined.usedBytes + combined.holeBytes + combined.tailBytes,
                "the identity survives combining");
        assertEquals("FACET_ARENA_FRAGMENTATION capacity=150 used=70 holes=2 holeBytes=35 "
                + "largestHole=25 tailBytes=45 largestFreeRun=30", combined.line());
    }

    @Test
    void combiningWithAnEmptyReadingIsTheIdentity() {
        VulkanArena.Fragmentation reading = summarize(100,
                new int[]{0, 10, 20, 40, 50, 80},
                new int[]{10, 10, 20, 10, 30, 20},
                new boolean[]{false, true, false, true, false, true});
        VulkanArena.Fragmentation empty =
                VulkanArena.summarizeFragmentation(0, new int[0], new int[0], new boolean[0]);

        for (VulkanArena.Fragmentation combined : new VulkanArena.Fragmentation[]{
                VulkanArena.Fragmentation.combine(reading, empty),
                VulkanArena.Fragmentation.combine(empty, reading)}) {
            assertEquals(reading.capacity, combined.capacity);
            assertEquals(reading.usedBytes, combined.usedBytes);
            assertEquals(reading.holeCount, combined.holeCount);
            assertEquals(reading.holeBytes, combined.holeBytes);
            assertEquals(reading.largestHoleBytes, combined.largestHoleBytes);
            assertEquals(reading.tailBytes, combined.tailBytes);
            assertEquals(reading.largestFreeRunBytes, combined.largestFreeRunBytes);
            assertEquals(reading.line(), combined.line());
        }
    }

    @Test
    void combineIsAssociativeAcrossThreePages() {
        VulkanArena.Fragmentation a = summarize(100,
                new int[]{0, 60}, new int[]{60, 40}, new boolean[]{false, true});
        VulkanArena.Fragmentation b = summarize(80,
                new int[]{0, 30, 50}, new int[]{30, 20, 30},
                new boolean[]{false, true, false});
        VulkanArena.Fragmentation c = summarize(64,
                new int[]{0}, new int[]{64}, new boolean[]{true});

        VulkanArena.Fragmentation left = VulkanArena.Fragmentation.combine(
                VulkanArena.Fragmentation.combine(a, b), c);
        VulkanArena.Fragmentation right = VulkanArena.Fragmentation.combine(a,
                VulkanArena.Fragmentation.combine(b, c));

        assertEquals(244, left.capacity);
        assertEquals(left.capacity, right.capacity);
        assertEquals(left.usedBytes, right.usedBytes);
        assertEquals(left.holeCount, right.holeCount);
        assertEquals(left.holeBytes, right.holeBytes);
        assertEquals(left.largestHoleBytes, right.largestHoleBytes);
        assertEquals(left.tailBytes, right.tailBytes);
        assertEquals(left.largestFreeRunBytes, right.largestFreeRunBytes);
        assertEquals(left.line(), right.line());
        assertEquals(left.capacity, left.usedBytes + left.holeBytes + left.tailBytes);
    }

    @Test
    void theCensusLineForAnEmptyReadingIsAllZero() {
        VulkanArena.Fragmentation reading =
                VulkanArena.summarizeFragmentation(0, new int[0], new int[0], new boolean[0]);

        assertEquals("FACET_ARENA_FRAGMENTATION capacity=0 used=0 holes=0 holeBytes=0 "
                + "largestHole=0 tailBytes=0 largestFreeRun=0", reading.line());
    }

    @Test
    void theCensusReportRidesTheUploadCensus() throws java.io.IOException {
        String source = java.nio.file.Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java"));
        int census = source.indexOf("private void reportUploadCensus()");
        assertTrue(census >= 0, "reportUploadCensus is declared");
        String body = source.substring(census, census + 2500);
        assertTrue(body.contains("FACET_ARENA_UPLOAD"), "the upload line is the census this rides");
        assertTrue(body.contains("fragmentationLine()"),
                "the same report prints the fragmentation line, under the same census gate");
        int snapshot = source.indexOf("public Fragmentation fragmentation()");
        assertTrue(snapshot >= 0, "the arena exposes its current fragmentation");
        assertTrue(source.substring(snapshot, snapshot + 1600).contains("summarizeFragmentation("),
                "the arena's reading is the pure aggregation over its walked segment list");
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
