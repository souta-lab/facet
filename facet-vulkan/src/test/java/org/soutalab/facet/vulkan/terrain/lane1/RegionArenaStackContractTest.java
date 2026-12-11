package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Contract for the H4 region-arena rewrite: the UMA page is 16 KiB, the per-class
 * page stacks are primitive int stacks (no {@code ArrayDeque} / {@code Integer}
 * anywhere in the ledger), and the observable behaviour - allocation success and
 * offsets, byte accounting, page eviction - matches a simple reference model of
 * the ledger semantics over randomized churn scripts (allocate, deferred release,
 * collect). The safety invariants themselves (disjoint, aligned, accounted) are
 * covered independently by {@link RegionArenaTest}. The no-boxing seat is a
 * banned-identifier shape contract (checked by reflection plus source shape,
 * per AGENTS.md); everything else here executes the arena directly.
 */
class RegionArenaStackContractTest {

    private static final String ARENA =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/RegionArena.java";

    @Test
    void pageBytesIs16KiB() {
        assertEquals(16L * 1024L, RegionArena.PAGE_BYTES, "the UMA page is 16 KiB (H4)");
    }

    @Test
    void classStacksCarryNoBoxedPageIndices() throws Exception {
        for (Field field : RegionArena.class.getDeclaredFields()) {
            assertFalse(ArrayDeque.class.isAssignableFrom(field.getType()),
                    "field " + field.getName() + " must not be an ArrayDeque");
            assertFalse(field.getType() == Integer.class
                            || field.getType().getComponentType() == Integer.class,
                    "field " + field.getName() + " must not box page indices");
        }
        String source = read(ARENA);
        assertFalse(source.contains("ArrayDeque"), "the ledger source carries no ArrayDeque");
        assertFalse(source.contains("Integer"), "the ledger source never boxes an index");
    }

    @Test
    void refusalsAndExactCapacityBoundariesExecute() {
        assertThrows(IllegalArgumentException.class, () -> new RegionArena(0L));
        assertThrows(IllegalArgumentException.class, () -> new RegionArena(-1L));
        RegionArena arena = new RegionArena(RegionArena.PAGE_BYTES);
        assertEquals(RegionArena.PAGE_BYTES, arena.capacity());
        assertEquals(RegionArena.PAGE_BYTES, arena.freeBytes());
        assertThrows(IllegalArgumentException.class, () -> arena.allocate(0L, 1L));
        assertThrows(IllegalArgumentException.class, () -> arena.allocate(16L, 0L));
        assertEquals(-1L, arena.allocate(RegionArena.PAGE_BYTES + 1L, 1L),
                "an allocation larger than the whole arena is refused, not thrown");
        long offset = arena.allocate(RegionArena.PAGE_BYTES, RegionArena.PAGE_BYTES);
        assertEquals(0L, offset, "an exact-capacity allocation lands at the region start");
        assertEquals(RegionArena.PAGE_BYTES, arena.usedBytes());
        assertEquals(0L, arena.freeBytes());
        assertEquals(-1L, arena.allocate(1L, 1L), "a full arena refuses further allocations");
    }

    @Test
    void deferredReleaseWaitsForItsTimelineValue() {
        RegionArena arena = new RegionArena(2L * RegionArena.PAGE_BYTES);
        long offset = arena.allocate(4096L, 256L);
        assertTrue(offset >= 0L && offset % 256L == 0L, "the offset honours the alignment");
        arena.releaseDeferred(offset, 4096L, 10L);
        assertEquals(1, arena.pendingFreeCount());
        arena.collectCompleted(9L);
        assertEquals(1, arena.pendingFreeCount(),
                "a release tagged ahead of the completed value stays pending");
        assertEquals(4096L, arena.usedBytes());
        arena.collectCompleted(10L);
        assertEquals(0, arena.pendingFreeCount());
        assertEquals(0L, arena.usedBytes(), "collecting at the tag returns the bytes");
        assertThrows(IllegalArgumentException.class,
                () -> arena.releaseDeferred(-1L, 16L, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> arena.releaseDeferred(0L, 3L * RegionArena.PAGE_BYTES, 0L));
    }

    @Test
    void churnMatchesTheReferenceModel() {
        runChurn(0x4843_4D4FL, 6);
        runChurn(0x51AB_2026L, 3);
    }

    private static void runChurn(long seed, int pages) {
        long capacity = pages * RegionArena.PAGE_BYTES;
        RegionArena arena = new RegionArena(capacity);
        ModelArena model = new ModelArena(capacity);
        Random random = new Random(seed);
        long[] alignments = {1L, 16L, 84L, 256L, 4096L, RegionArena.PAGE_BYTES};
        List<long[]> live = new ArrayList<>(); // [offset, size]
        long timeline = 0L;
        for (int step = 0; step < 6000; step++) {
            int op = random.nextInt(100);
            if (op < 55) {
                long size;
                int bucket = random.nextInt(100);
                if (bucket < 60) {
                    size = 16L + random.nextInt(8192);
                } else if (bucket < 85) {
                    size = 8193L + random.nextInt(8192);
                } else {
                    // Over one page: exercises the page-run path the 16 KiB page
                    // size makes common (design wave B point 2).
                    size = RegionArena.PAGE_BYTES + 1L + random.nextInt(33_000);
                }
                long alignment = alignments[random.nextInt(alignments.length)];
                long expected = model.allocate(size, alignment);
                long actual = arena.allocate(size, alignment);
                assertEquals(expected, actual,
                        "allocation outcome matches the model at step " + step
                                + " (size " + size + ", alignment " + alignment + ")");
                if (actual >= 0L) {
                    live.add(new long[]{actual, size});
                }
            } else if (op < 80 && !live.isEmpty()) {
                long[] victim = live.remove(random.nextInt(live.size()));
                long at = timeline + random.nextInt(3);
                arena.releaseDeferred(victim[0], victim[1], at);
                model.releaseDeferred(victim[0], victim[1], at);
            } else {
                timeline += random.nextInt(3);
                arena.collectCompleted(timeline);
                model.collectCompleted(timeline);
            }
            assertEquals(model.usedBytes(), arena.usedBytes(), "usedBytes at step " + step);
            assertEquals(model.pendingFreeCount(), arena.pendingFreeCount(),
                    "pendingFreeCount at step " + step);
            assertEquals(model.activePageCount(), arena.activePageCount(),
                    "activePageCount at step " + step);
            assertEquals(model.freePageCount(), arena.freePageCount(),
                    "freePageCount at step " + step);
            assertEquals(model.freeBytes(), arena.freeBytes(), "freeBytes at step " + step);
        }
    }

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

    /**
     * A deliberately simple re-implementation of the ledger semantics: the same
     * page pool, size classes, first-fit carving and TP-4 collect discipline, but
     * written with plain lists and linear scans throughout, so the production
     * rewrite (int stacks, 16 KiB pages) is checked against the semantics rather
     * than against its own data structures.
     */
    private static final class ModelArena {
        private static final long PAGE = RegionArena.PAGE_BYTES;
        private static final int CLASSES = classCount();

        private static int classCount() {
            int count = 0;
            for (long size = 16L; ; size <<= 1) {
                count++;
                if (size >= PAGE) {
                    return count;
                }
            }
        }

        private final long capacity;
        private final int pageCount;
        private final int[] bump;
        private final int[] liveCount;
        private final boolean[] active;
        /** Per-page free runs, offset-ordered [offset, size] pairs. */
        private final List<int[]>[] pageRuns;
        /** Per-class page stacks; the head is index 0. */
        private final List<Integer>[] stacks;
        private final List<int[]> freePageRuns = new ArrayList<>();
        private final Map<Long, int[]> largeTakes = new HashMap<>();
        private final List<long[]> pendingFrees = new ArrayList<>();
        private long usedBytes;

        @SuppressWarnings("unchecked")
        ModelArena(long capacityBytes) {
            this.capacity = capacityBytes;
            this.pageCount = (int) ((capacityBytes + PAGE - 1L) / PAGE);
            this.bump = new int[pageCount];
            this.liveCount = new int[pageCount];
            this.active = new boolean[pageCount];
            this.pageRuns = new List[pageCount];
            for (int i = 0; i < pageCount; i++) {
                pageRuns[i] = new ArrayList<>();
            }
            this.stacks = new List[CLASSES];
            for (int c = 0; c < CLASSES; c++) {
                stacks[c] = new ArrayList<>();
            }
            freePageRuns.add(new int[]{0, pageCount});
        }

        long usedBytes() {
            return usedBytes;
        }

        int pendingFreeCount() {
            return pendingFrees.size();
        }

        int activePageCount() {
            int count = 0;
            for (boolean isActive : active) {
                if (isActive) {
                    count++;
                }
            }
            return count;
        }

        int freePageCount() {
            int count = 0;
            for (int[] run : freePageRuns) {
                count += run[1];
            }
            return count;
        }

        long freeBytes() {
            long free = 0L;
            for (int i = 0; i < pageCount; i++) {
                if (!active[i]) {
                    continue;
                }
                free += pageLimit(i) - bump[i];
                for (int[] run : pageRuns[i]) {
                    free += run[1];
                }
            }
            for (int[] run : freePageRuns) {
                for (int i = 0; i < run[1]; i++) {
                    free += pageLimit(run[0] + i);
                }
            }
            return free;
        }

        long allocate(long sizeBytes, long alignment) {
            if (sizeBytes <= PAGE && alignment <= PAGE) {
                long offset = allocateInPage(sizeBytes, alignment);
                if (offset >= 0L) {
                    return offset;
                }
            }
            return allocatePageRun(sizeBytes, alignment);
        }

        void releaseDeferred(long offset, long sizeBytes, long timelineValue) {
            pendingFrees.add(new long[]{offset, sizeBytes, timelineValue});
        }

        void collectCompleted(long completedTimelineValue) {
            for (int i = pendingFrees.size() - 1; i >= 0; i--) {
                long[] pending = pendingFrees.get(i);
                if (pending[2] > completedTimelineValue) {
                    continue;
                }
                int last = pendingFrees.size() - 1;
                pendingFrees.set(i, pendingFrees.get(last));
                pendingFrees.remove(last);
                usedBytes -= pending[1];
                long offset = pending[0];
                int[] large = largeTakes.remove(offset);
                if (large != null) {
                    insertFreePageRun(large[0], large[1]);
                    continue;
                }
                int pageIndex = (int) (offset / PAGE);
                insertPageRun(pageIndex, (int) (offset - (long) pageIndex * PAGE),
                        (int) pending[1]);
                liveCount[pageIndex]--;
                if (liveCount[pageIndex] == 0) {
                    bump[pageIndex] = 0;
                    pageRuns[pageIndex].clear();
                    active[pageIndex] = false;
                    insertFreePageRun(pageIndex, 1);
                } else {
                    pushPage(pageIndex);
                }
            }
        }

        private long allocateInPage(long sizeBytes, long alignment) {
            List<Integer> scratch = new ArrayList<>();
            for (int c = classOf(sizeBytes); c < CLASSES; c++) {
                List<Integer> stack = stacks[c];
                while (!stack.isEmpty()) {
                    int pageIndex = stack.remove(0);
                    if (!active[pageIndex]) {
                        continue;
                    }
                    long offset = tryPage(pageIndex, sizeBytes, alignment);
                    if (offset >= 0L) {
                        restoreScratch(scratch);
                        pushPage(pageIndex);
                        usedBytes += sizeBytes;
                        return offset;
                    }
                    scratch.add(pageIndex);
                }
            }
            restoreScratch(scratch);
            int pageIndex = takeFreePage(sizeBytes);
            if (pageIndex < 0) {
                return -1L;
            }
            active[pageIndex] = true;
            long offset = tryPage(pageIndex, sizeBytes, alignment);
            if (offset < 0L) {
                bump[pageIndex] = 0;
                pageRuns[pageIndex].clear();
                active[pageIndex] = false;
                insertFreePageRun(pageIndex, 1);
                return -1L;
            }
            pushPage(pageIndex);
            usedBytes += sizeBytes;
            return offset;
        }

        private long allocatePageRun(long sizeBytes, long alignment) {
            for (int r = 0; r < freePageRuns.size(); r++) {
                int[] run = freePageRuns.get(r);
                long runStartByte = (long) run[0] * PAGE;
                long runBytes = 0L;
                for (int i = 0; i < run[1]; i++) {
                    runBytes += pageLimit(run[0] + i);
                }
                long start = alignUp(runStartByte, alignment);
                long end = start + sizeBytes;
                if (end > runStartByte + runBytes) {
                    continue;
                }
                int lastPage = (int) ((end - 1L) / PAGE);
                int taken = lastPage - run[0] + 1;
                largeTakes.put(start, new int[]{run[0], taken});
                if (taken == run[1]) {
                    freePageRuns.remove(r);
                } else {
                    run[0] += taken;
                    run[1] -= taken;
                }
                usedBytes += sizeBytes;
                return start;
            }
            return -1L;
        }

        private long tryPage(int pageIndex, long sizeBytes, long alignment) {
            long pageBase = (long) pageIndex * PAGE;
            int limit = pageLimit(pageIndex);
            List<int[]> runs = pageRuns[pageIndex];
            for (int i = 0; i < runs.size(); i++) {
                int[] run = runs.get(i);
                long runStart = pageBase + run[0];
                long start = alignUp(runStart, alignment);
                long end = start + sizeBytes;
                if (end > runStart + run[1]) {
                    continue;
                }
                int inPageStart = (int) (start - pageBase);
                int inPageEnd = (int) (end - pageBase);
                int runEnd = run[0] + run[1];
                if (inPageStart == run[0] && inPageEnd == runEnd) {
                    runs.remove(i);
                } else if (inPageStart == run[0]) {
                    run[0] = inPageEnd;
                    run[1] = runEnd - inPageEnd;
                } else if (inPageEnd == runEnd) {
                    run[1] = inPageStart - run[0];
                } else {
                    insertPageRun(pageIndex, inPageEnd, runEnd - inPageEnd);
                    run[1] = inPageStart - run[0];
                }
                liveCount[pageIndex]++;
                return start;
            }
            long start = alignUp(pageBase + bump[pageIndex], alignment);
            if (start + sizeBytes <= pageBase + limit) {
                bump[pageIndex] = (int) (start + sizeBytes - pageBase);
                liveCount[pageIndex]++;
                return start;
            }
            return -1L;
        }

        private void insertPageRun(int pageIndex, int offset, int size) {
            List<int[]> runs = pageRuns[pageIndex];
            int at = 0;
            while (at < runs.size() && runs.get(at)[0] < offset) {
                at++;
            }
            if (at < runs.size() && offset + size == runs.get(at)[0]) {
                size += runs.get(at)[1];
                runs.remove(at);
            }
            if (at > 0 && runs.get(at - 1)[0] + runs.get(at - 1)[1] == offset) {
                runs.get(at - 1)[1] += size;
                return;
            }
            runs.add(at, new int[]{offset, size});
        }

        private void pushPage(int pageIndex) {
            int largest = pageLimit(pageIndex) - bump[pageIndex];
            for (int[] run : pageRuns[pageIndex]) {
                largest = Math.max(largest, run[1]);
            }
            if (largest <= 0) {
                return;
            }
            stacks[classOf(largest)].add(0, pageIndex);
        }

        private void restoreScratch(List<Integer> scratch) {
            for (int pageIndex : scratch) {
                pushPage(pageIndex);
            }
        }

        private int takeFreePage(long sizeBytes) {
            for (int r = 0; r < freePageRuns.size(); r++) {
                int[] run = freePageRuns.get(r);
                int candidate = run[0];
                if (pageLimit(candidate) < sizeBytes) {
                    continue;
                }
                if (run[1] == 1) {
                    freePageRuns.remove(r);
                } else {
                    run[0]++;
                    run[1]--;
                }
                return candidate;
            }
            return -1;
        }

        private void insertFreePageRun(int startPage, int count) {
            int at = 0;
            while (at < freePageRuns.size() && freePageRuns.get(at)[0] < startPage) {
                at++;
            }
            if (at < freePageRuns.size() && startPage + count == freePageRuns.get(at)[0]) {
                int[] following = freePageRuns.get(at);
                count += following[1];
                freePageRuns.remove(at);
            }
            if (at > 0) {
                int[] preceding = freePageRuns.get(at - 1);
                if (preceding[0] + preceding[1] == startPage) {
                    preceding[1] += count;
                    return;
                }
            }
            freePageRuns.add(at, new int[]{startPage, count});
        }

        private int pageLimit(int pageIndex) {
            long remaining = capacity - (long) pageIndex * PAGE;
            return (int) Math.min(PAGE, remaining);
        }

        private static int classOf(long sizeBytes) {
            int c = 0;
            long size = 16L;
            while (size < sizeBytes) {
                size <<= 1;
                c++;
            }
            return c;
        }

        private static long alignUp(long value, long alignment) {
            return ((value + alignment - 1L) / alignment) * alignment;
        }
    }
}
