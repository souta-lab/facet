package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.List;

/**
 * The region-arena page pool (final-form Step 6): the {@link SlabAllocator} ledger that
 * replaces {@link SlabRegion}'s single global offset-ordered run map behind the
 * {@code facet.terrain.regionHierarchy} probe. The capacity is carved into fixed
 * {@link #PAGE_BYTES} pages; a small allocation is served entirely inside one page, found
 * through per-size-class page stacks, so allocation is O(1) amortised and fragmentation is
 * localised to the page that produced it - a page's waste can never strand space in another
 * page, and a page whose allocations have all been collected returns to the free-page pool
 * whole and can be re-let to any other size class (eviction). An allocation too large for
 * one page (or aligned too coarsely for one) takes a run of consecutive free pages.
 * <p>
 * Within a page, space is a bump pointer plus a small free-run list that coalesces inside
 * the page only. Deferred releases follow the {@link SlabRegion} rule exactly: a range is
 * reusable only once {@link #collectCompleted(long)} passes its timeline value, and only
 * then does its page's live count fall - a page is evicted at the collect that brings its
 * live count to zero, never earlier, so a range the GPU may still read is never re-let
 * (TP-4's collect-then-retry contract holds at this ledger just as at the old one).
 * <p>
 * Pure ledger: no memory, no Vulkan. Thread confinement is the caller's (the store
 * synchronizes), exactly like {@link SlabRegion}.
 */
public final class RegionArena implements SlabAllocator {

    /** Fixed page size: the granularity at which space is pooled, evicted and re-let. */
    public static final long PAGE_BYTES = 16L * 1024L;

    /** Size classes are powers of two from 16 B to {@link #PAGE_BYTES}. */
    private static final int CLASS_COUNT = 11;

    private static final class Page {
        /** Next never-allocated in-page offset. */
        int bump;
        /** Allocations handed out of this page and not yet collected as released. */
        int liveCount;
        /** Free runs inside the page, offset-ordered: parallel arrays of offset and size. */
        int[] runOffset = new int[4];
        int[] runSize = new int[4];
        int runCount;
        /** Whether this page is currently let to the small-allocation pool. */
        boolean active;

        int largestFree(int pageLimit) {
            int largest = pageLimit - bump;
            for (int i = 0; i < runCount; i++) {
                largest = Math.max(largest, runSize[i]);
            }
            return largest;
        }

        void reset() {
            bump = 0;
            liveCount = 0;
            runCount = 0;
            active = false;
        }
    }

    private final long capacity;
    private final int pageCount;
    private final Page[] pages;
    /**
     * Per-size-class stacks of page indices that may serve that class (validated on
     * pop): primitive int stacks grown geometrically, so the churn path never boxes.
     * Entries sit below {@link #classHeads}; stale entries above a head are ignored.
     */
    private final int[][] classStacks;
    /** Live entry count of each class stack. */
    private final int[] classHeads;
    /** Coalesced runs of free pages, [startPage, count] pairs ordered by start page. */
    private final List<int[]> freePageRuns = new ArrayList<>();
    /**
     * Large allocations by start offset: [startPage, pageCountTaken]. Keyed
     * primitively because {@link #reclaim} probes this table with the released
     * offset on every reclaim - small in-page ranges included, since only a hit
     * here tells a page-run take from an in-page one - so a boxed map paid a
     * Long box per range of every section teardown. Stored values are never
     * null, so a null remove answer still means exactly "not a large take".
     */
    private final Long2ObjectOpenHashMap<int[]> largeTakes = new Long2ObjectOpenHashMap<>();
    // Deferred releases as primitive parallel arrays (offset / size / timelineValue),
    // grown geometrically: the release path runs per slab range of every section
    // residency teardown, so it must not allocate a long[3] per release.
    private long[] pendingOffsets = new long[8];
    private long[] pendingSizes = new long[8];
    private long[] pendingTimelines = new long[8];
    private int pendingCount;
    /**
     * Reusable scratch for {@link #allocateInPage}: the page indices whose pages
     * were popped off a class stack and refused the request, restored to their
     * stacks before the call returns. Grown geometrically, never shrunk, so the
     * in-page allocation path - run once per slab range of every section upload
     * (up to six ranges per upload in TerrainSectionStore) - allocates nothing
     * per call once it has reached the working set's size. Reuse is safe under
     * the ledger's thread confinement: allocateInPage never re-enters itself
     * (tryPage / pushPage / restoreScratch / takeFreePage call no allocation),
     * and the scratch contents are dead between calls (only the count local to
     * each call indexes it).
     */
    private int[] allocateScratch = new int[8];
    private long usedBytes;

    public RegionArena(long capacityBytes) {
        if (capacityBytes <= 0L) {
            throw new IllegalArgumentException("capacity must be positive, was " + capacityBytes);
        }
        this.capacity = capacityBytes;
        this.pageCount = (int) ((capacityBytes + PAGE_BYTES - 1L) / PAGE_BYTES);
        this.pages = new Page[pageCount];
        for (int i = 0; i < pageCount; i++) {
            pages[i] = new Page();
        }
        this.classStacks = new int[CLASS_COUNT][];
        this.classHeads = new int[CLASS_COUNT];
        for (int c = 0; c < CLASS_COUNT; c++) {
            classStacks[c] = new int[4];
        }
        freePageRuns.add(new int[]{0, pageCount});
    }

    @Override
    public long capacity() {
        return capacity;
    }

    @Override
    public long usedBytes() {
        return usedBytes;
    }

    @Override
    public long freeBytes() {
        long free = 0L;
        for (int i = 0; i < pageCount; i++) {
            Page page = pages[i];
            if (!page.active) {
                continue;
            }
            free += pageLimit(i) - page.bump;
            for (int r = 0; r < page.runCount; r++) {
                free += page.runSize[r];
            }
        }
        for (int[] run : freePageRuns) {
            for (int i = 0; i < run[1]; i++) {
                free += pageLimit(run[0] + i);
            }
        }
        return free;
    }

    @Override
    public long allocate(long sizeBytes, long alignment) {
        if (sizeBytes <= 0L) {
            throw new IllegalArgumentException("sizeBytes must be positive, was " + sizeBytes);
        }
        if (alignment < 1L) {
            throw new IllegalArgumentException("alignment must be positive, was " + alignment);
        }
        if (sizeBytes <= PAGE_BYTES && alignment <= PAGE_BYTES) {
            long offset = allocateInPage(sizeBytes, alignment);
            if (offset >= 0L) {
                return offset;
            }
        }
        return allocatePageRun(sizeBytes, alignment);
    }

    @Override
    public void releaseDeferred(long offset, long sizeBytes, long timelineValue) {
        if (offset < 0L || sizeBytes <= 0L || offset + sizeBytes > capacity) {
            throw new IllegalArgumentException("release range [" + offset + ", +" + sizeBytes
                    + ") is outside the region of " + capacity + " bytes");
        }
        if (pendingCount == pendingOffsets.length) {
            int grown = pendingOffsets.length * 2;
            pendingOffsets = java.util.Arrays.copyOf(pendingOffsets, grown);
            pendingSizes = java.util.Arrays.copyOf(pendingSizes, grown);
            pendingTimelines = java.util.Arrays.copyOf(pendingTimelines, grown);
        }
        pendingOffsets[pendingCount] = offset;
        pendingSizes[pendingCount] = sizeBytes;
        pendingTimelines[pendingCount] = timelineValue;
        pendingCount++;
    }

    @Override
    public void collectCompleted(long completedTimelineValue) {
        // The pending set is a bag, exactly as in SlabRegion: a completed entry is
        // removed by swapping the tail into its slot.
        for (int i = pendingCount - 1; i >= 0; i--) {
            if (pendingTimelines[i] > completedTimelineValue) {
                continue;
            }
            long offset = pendingOffsets[i];
            long size = pendingSizes[i];
            int last = --pendingCount;
            pendingOffsets[i] = pendingOffsets[last];
            pendingSizes[i] = pendingSizes[last];
            pendingTimelines[i] = pendingTimelines[last];
            reclaim(offset, size);
        }
    }

    /**
     * Returns a never-published range at once (see
     * {@link SlabAllocator#releaseImmediate}), through the same reclaim the
     * collection path runs, so page eviction and usedBytes behave exactly
     * as if its timeline had already passed.
     */
    @Override
    public void releaseImmediate(long offset, long sizeBytes) {
        if (offset < 0L || sizeBytes <= 0L || offset + sizeBytes > capacity) {
            throw new IllegalArgumentException("release range [" + offset + ", +" + sizeBytes
                    + ") is outside the region of " + capacity + " bytes");
        }
        reclaim(offset, sizeBytes);
    }

    /** Makes one released range reusable: the shared tail of collection and immediate release. */
    private void reclaim(long offset, long size) {
        usedBytes -= size;
        int[] large = largeTakes.remove(offset);
        if (large != null) {
            insertFreePageRun(large[0], large[1]);
            return;
        }
        int pageIndex = (int) (offset / PAGE_BYTES);
        Page page = pages[pageIndex];
        insertPageRun(page, (int) (offset - (long) pageIndex * PAGE_BYTES), (int) size);
        page.liveCount--;
        if (page.liveCount == 0) {
            // Eviction: the page is whole again, so it leaves the class stacks
            // (stale entries are validated away on pop) and returns to the
            // free-page pool, to be re-let to any size class or page run.
            page.reset();
            insertFreePageRun(pageIndex, 1);
        } else {
            pushPage(pageIndex, page);
        }
    }

    @Override
    public int pendingFreeCount() {
        return pendingCount;
    }

    /** Number of pages currently let to the small-allocation pool. */
    public int activePageCount() {
        int count = 0;
        for (Page page : pages) {
            if (page.active) {
                count++;
            }
        }
        return count;
    }

    /** Number of pages sitting in the free-page pool (whole, unlet). */
    public int freePageCount() {
        int count = 0;
        for (int[] run : freePageRuns) {
            count += run[1];
        }
        return count;
    }

    private long allocateInPage(long sizeBytes, long alignment) {
        int[] scratch = allocateScratch;
        int scratchCount = 0;
        for (int c = classOf(sizeBytes); c < CLASS_COUNT; c++) {
            while (classHeads[c] > 0) {
                int pageIndex = classStacks[c][--classHeads[c]];
                Page page = pages[pageIndex];
                if (!page.active) {
                    continue; // stale entry: the page was evicted after being stacked
                }
                long offset = tryPage(pageIndex, page, sizeBytes, alignment);
                if (offset >= 0L) {
                    restoreScratch(scratch, scratchCount);
                    pushPage(pageIndex, page);
                    usedBytes += sizeBytes;
                    return offset;
                }
                if (scratchCount == scratch.length) {
                    scratch = java.util.Arrays.copyOf(scratch, scratch.length * 2);
                    allocateScratch = scratch;
                }
                scratch[scratchCount++] = pageIndex;
            }
        }
        restoreScratch(scratch, scratchCount);
        int pageIndex = takeFreePage(sizeBytes);
        if (pageIndex < 0) {
            return -1L;
        }
        Page page = pages[pageIndex];
        page.active = true;
        long offset = tryPage(pageIndex, page, sizeBytes, alignment);
        if (offset < 0L) {
            // A fresh page can only refuse on the partial last page's limit; put it
            // back whole rather than strand it as an active empty page.
            page.reset();
            insertFreePageRun(pageIndex, 1);
            return -1L;
        }
        pushPage(pageIndex, page);
        usedBytes += sizeBytes;
        return offset;
    }

    private long allocatePageRun(long sizeBytes, long alignment) {
        for (int r = 0; r < freePageRuns.size(); r++) {
            int[] run = freePageRuns.get(r);
            long runStartByte = (long) run[0] * PAGE_BYTES;
            long runBytes = 0L;
            for (int i = 0; i < run[1]; i++) {
                runBytes += pageLimit(run[0] + i);
            }
            long start = alignUp(runStartByte, alignment);
            long end = start + sizeBytes;
            if (end > runStartByte + runBytes) {
                continue;
            }
            int lastPage = (int) ((end - 1L) / PAGE_BYTES);
            int taken = lastPage - run[0] + 1;
            // The taken span starts at the run's first page: any alignment padding
            // before start stays consumed with the run, so the release returns
            // exactly the pages the allocation holds.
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

    /** First fit inside one page: free runs in offset order, then the bump tail. */
    private long tryPage(int pageIndex, Page page, long sizeBytes, long alignment) {
        long pageBase = (long) pageIndex * PAGE_BYTES;
        int limit = pageLimit(pageIndex);
        for (int i = 0; i < page.runCount; i++) {
            long runStart = pageBase + page.runOffset[i];
            long start = alignUp(runStart, alignment);
            long end = start + sizeBytes;
            if (end > runStart + page.runSize[i]) {
                continue;
            }
            int inPageStart = (int) (start - pageBase);
            int inPageEnd = (int) (end - pageBase);
            int runEnd = page.runOffset[i] + page.runSize[i];
            // Carve the fit out of the run: keep a head and/or tail remainder.
            if (inPageStart == page.runOffset[i] && inPageEnd == runEnd) {
                removePageRun(page, i);
            } else if (inPageStart == page.runOffset[i]) {
                page.runOffset[i] = inPageEnd;
                page.runSize[i] = runEnd - inPageEnd;
            } else if (inPageEnd == runEnd) {
                page.runSize[i] = inPageStart - page.runOffset[i];
            } else {
                insertPageRun(page, inPageEnd, runEnd - inPageEnd);
                page.runSize[i] = inPageStart - page.runOffset[i];
            }
            page.liveCount++;
            return start;
        }
        long start = alignUp(pageBase + page.bump, alignment);
        if (start + sizeBytes <= pageBase + limit) {
            page.bump = (int) (start + sizeBytes - pageBase);
            page.liveCount++;
            return start;
        }
        return -1L;
    }

    /** Inserts a free run into a page, coalescing with its in-page neighbours. */
    private void insertPageRun(Page page, int offset, int size) {
        int at = 0;
        while (at < page.runCount && page.runOffset[at] < offset) {
            at++;
        }
        // Coalesce with the following run.
        if (at < page.runCount && offset + size == page.runOffset[at]) {
            size += page.runSize[at];
            removePageRun(page, at);
        }
        // Coalesce with the preceding run.
        if (at > 0 && page.runOffset[at - 1] + page.runSize[at - 1] == offset) {
            page.runSize[at - 1] += size;
            return;
        }
        if (page.runCount == page.runOffset.length) {
            page.runOffset = java.util.Arrays.copyOf(page.runOffset, page.runOffset.length * 2);
            page.runSize = java.util.Arrays.copyOf(page.runSize, page.runSize.length * 2);
        }
        System.arraycopy(page.runOffset, at, page.runOffset, at + 1, page.runCount - at);
        System.arraycopy(page.runSize, at, page.runSize, at + 1, page.runCount - at);
        page.runOffset[at] = offset;
        page.runSize[at] = size;
        page.runCount++;
    }

    private void removePageRun(Page page, int at) {
        System.arraycopy(page.runOffset, at + 1, page.runOffset, at, page.runCount - at - 1);
        System.arraycopy(page.runSize, at + 1, page.runSize, at, page.runCount - at - 1);
        page.runCount--;
    }

    /** Stacks a page under the size class of its largest free run, if it can serve anything. */
    private void pushPage(int pageIndex, Page page) {
        int largest = page.largestFree(pageLimit(pageIndex));
        if (largest <= 0) {
            return;
        }
        int c = classOf(largest);
        if (classHeads[c] == classStacks[c].length) {
            classStacks[c] = java.util.Arrays.copyOf(
                    classStacks[c], classStacks[c].length * 2);
        }
        classStacks[c][classHeads[c]++] = pageIndex;
    }

    private void restoreScratch(int[] scratch, int scratchCount) {
        for (int i = 0; i < scratchCount; i++) {
            pushPage(scratch[i], pages[scratch[i]]);
        }
    }

    /**
     * Takes one whole page out of the free-page pool for the small-allocation pool,
     * preferring a page that can hold {@code sizeBytes}; -1 when the pool is empty (or
     * holds only the partial last page, too small for the request).
     */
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

    /** Returns a page span to the free-page pool, coalescing with neighbouring runs. */
    private void insertFreePageRun(int startPage, int count) {
        int at = 0;
        while (at < freePageRuns.size() && freePageRuns.get(at)[0] < startPage) {
            at++;
        }
        // Coalesce with the following run.
        if (at < freePageRuns.size() && startPage + count == freePageRuns.get(at)[0]) {
            int[] following = freePageRuns.get(at);
            count += following[1];
            freePageRuns.remove(at);
        }
        // Coalesce with the preceding run.
        if (at > 0) {
            int[] preceding = freePageRuns.get(at - 1);
            if (preceding[0] + preceding[1] == startPage) {
                preceding[1] += count;
                return;
            }
        }
        freePageRuns.add(at, new int[]{startPage, count});
    }

    /** Usable bytes of a page: the full page, or the capacity remainder for the last page. */
    private int pageLimit(int pageIndex) {
        long remaining = capacity - (long) pageIndex * PAGE_BYTES;
        return (int) Math.min(PAGE_BYTES, remaining);
    }

    /** The size class of a byte count in (0, PAGE_BYTES]: powers of two from 16 B up. */
    private static int classOf(long sizeBytes) {
        int c = 0;
        long size = 16L;
        while (size < sizeBytes) {
            size <<= 1;
            c++;
        }
        return c;
    }

    /** Rounds {@code value} up to a multiple of {@code alignment} (the division form: any positive alignment). */
    private static long alignUp(long value, long alignment) {
        return ((value + alignment - 1L) / alignment) * alignment;
    }
}
