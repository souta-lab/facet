package org.soutalab.facet.vulkan.hal;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongRBTreeMap;
import it.unimi.dsi.fastutil.longs.Long2LongSortedMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.LongSupplier;

/**
 * A pure ledger for fixed-size slabs, sub-allocated in page-sized units. This class knows nothing about Vulkan: it
 * tracks which page runs of which slab are live, and the owning allocator (see {@link SlabAllocator}) mirrors the
 * slab count with real {@code VkDeviceMemory}. Keeping the ledger free of native calls is what makes the placement
 * rules testable without a device.
 * <p>
 * <b>Growth:</b> a slab is created lazily, the first time no existing slab can serve a request, and growth stops at
 * {@code maxSlabs}. A full pool is never grown by copying: copying a slab would move every offset inside it, and an
 * offset is exactly what a buffer or image was bound with, so a move would silently invalidate bindings that are
 * already recorded. The only growth is a new, empty slab appended after the existing ones; existing allocations
 * never change slab or offset. One step runs before the append when the owner has wired a completion-currency
 * source ({@link #setCompletedValueSource}): while deferred releases are pending, they are collected first and
 * the search retried, because a slab the owner mirrors costs a whole device memory allocation and is never given
 * back - appending one for ranges the GPU has already finished with would raise the owner's memory peak for
 * bytes that were free in everything but bookkeeping. The collection is gated by the same timeline values as
 * every other drive point, so a release whose value has not completed stays pending and the growth proceeds.
 * <p>
 * <b>Placement:</b> first fit within a size class, inside slabs dedicated to a size band. A request whose paged
 * size reaches a sixteenth of a slab is <i>large</i>: slabs are scanned newest first, so a large
 * request lands in the tail slabs where long free runs survive, instead of failing on a hole that a long-lived
 * allocation pins open in an old slab. Every smaller request is <i>small</i>: slabs are scanned in creation order,
 * so small requests fill the earliest holes - including the holes small short-lived churn leaves behind when it is
 * collected, which are exactly small-request-sized. Within a slab, free runs are scanned in offset order for both
 * classes. First fit is not the tightest packing, but it is deterministic - the same sequence of requests always
 * produces the same layout. Requests are rounded up to whole pages and placed at an offset that satisfies the
 * requested alignment; the alignment does not have to be a power of two, and the padding skipped to reach it stays
 * a free run.
 * <p>
 * <b>Size bands:</b> scan direction alone did not stop the Phase 1 leg fragmentation crash (r7: a 65536-byte
 * request refused at the slab cap with 135,168 bytes free in runs too small to serve it). Direction only orders
 * the search; it does not stop a small long-lived allocation from being placed inside a slab whose long runs a
 * larger request will later need, pinning that slab open at a small offset. So each slab also carries a band -
 * small (paged size below {@link #CHUNK_SIZE_BYTES}), medium (below the large threshold), large, or chunk (paged
 * size exactly {@link #CHUNK_SIZE_BYTES}) - taken from the first request that creates it, and a request only
 * searches slabs of its own band while the pool can still grow a slab of that band. Bands are a placement guide,
 * not a capacity partition: when the slab cap has been reached and no slab of the request's band can serve it,
 * the search falls back to every slab, so segregation never makes a request fail that the unsegregated pool
 * would have served. The 64 KiB boundary is the staging chunk the crash turned on: per-frame staging churn of
 * at most 64 KiB recycles inside small-band slabs, and its holes are never carved out of the slabs that serve
 * medium and large requests.
 * <p>
 * <b>The chunk band (R-60):</b> band segregation alone did not protect the exactly-64 KiB class once the
 * fixed-page pool filled: the overflow fell into the small band, whose 4 KiB page ledger can strand every free
 * run one page short of the 16 consecutive pages a chunk needs (the drain-confirm leg measured a largest free
 * run of 61,440 bytes against a 65,536-byte request, with 307,200 bytes free in total). A chunk-band slab is
 * therefore sub-allocated in whole chunks only: every allocation inside it starts on a chunk boundary and spans
 * a whole number of chunks, so every free run in a chunk slab is a whole number of chunks - a free run is either
 * absent or at least one full chunk, never a page short. Chunk requests also scan newest first (the large
 * class's tail order), so simultaneously created chunks cohort in the youngest slab and their simultaneous
 * releases merge back into whole runs. The chunk band is the one deliberate exception to the fallback rule
 * above: at the cap, a request whose paged size is not a whole number of chunks is never served from a chunk
 * slab, even when a free run there would fit it, because one sub-chunk placement would pin a single page inside
 * a chunk and break the invariant every later chunk request relies on. This is the same exactness the
 * {@link FixedPagePool} applies to the same 64 KiB class, kept inside this ledger so the ordinary pool's slab
 * budget - and therefore its allocation census - does not grow.
 * <p>
 * <b>Release:</b> {@link #free(Allocation)} returns a range at once, merging it with any neighbouring free runs.
 * {@link #freeDeferred(Allocation, long)} only records the release against a timeline value: the range stays counted
 * as used and cannot be handed out again until {@link #collectCompleted(long)} is told the timeline has passed that
 * value. The deferral exists because the CPU learns about a release before the GPU has finished reading the memory -
 * the submission that last used the range may still be in flight - so reuse has to wait for the completion signal,
 * not for the call that requested the release.
 * <p>
 * <b>Oversized requests:</b> a request larger than one slab is refused with {@code null} and does not consume a slab.
 * Serving it is the owning allocator's decision (it creates a dedicated slab of the request's own size), because this
 * ledger's slabs are all the same size by construction.
 * <p>
 * <b>Threading:</b> the owning allocator calls it under its own monitor.
 */
public final class SlabPool {

    /** The page size callers are expected to use unless they have a reason to differ: 4096 bytes. */
    public static final int DEFAULT_PAGE_SIZE_BYTES = 4096;

    /**
     * The size-class divisor: a request whose paged size is at least one {@code LARGE_REQUEST_SLAB_DIVISOR}th of a
     * slab counts as large and is placed tail-first (see the class documentation). A divisor rather than an absolute
     * byte threshold keeps the class boundary proportional when the slab size changes.
     */
    private static final int LARGE_REQUEST_SLAB_DIVISOR = 16;

    /**
     * The chunk size in bytes: a request whose paged size is exactly this belongs to the chunk band and is
     * sub-allocated in whole chunks (see the class documentation). 64 KiB is the per-frame staging chunk size
     * whose refusal at the slab cap ended the Phase 1 legs and whose overflow refusal after the fixed-page pool
     * filled is R-60, so the class boundary is stated in the units that request is made in, not as a slab
     * fraction.
     */
    static final long CHUNK_SIZE_BYTES = 64L * 1024;

    /**
     * The small band's ceiling in bytes: a request whose paged size is below this (and below the large
     * threshold) is small-band. The ceiling coincides with {@link #CHUNK_SIZE_BYTES} on purpose: the class the
     * fixed-page pool serves first is exactly the class that overflows into this ledger, so the boundary between
     * the small and chunk bands is the fixed-page size itself.
     */
    static final long SMALL_BAND_MAX_BYTES = CHUNK_SIZE_BYTES;

    /** Band index for requests below {@link #SMALL_BAND_MAX_BYTES} and below the large threshold. */
    private static final int BAND_SMALL = 0;

    /** Band index for requests between the small ceiling and the large threshold. */
    private static final int BAND_MEDIUM = 1;

    /** Band index for requests at or above the large threshold. */
    private static final int BAND_LARGE = 2;

    /** Band index for requests of exactly {@link #CHUNK_SIZE_BYTES}; its slabs hold whole chunks only. */
    private static final int BAND_CHUNK = 3;

    private final long slabSizeBytes;
    private final int pageSizeBytes;
    private final int maxSlabs;

    /** Paged size at or above which a request counts as large; never below one page. */
    private final long largeRequestThresholdBytes;

    /**
     * Free runs per slab, keyed by start offset; the value is the run length in bytes. Primitive
     * sorted maps (#1822 seat 95): every allocate splits a run (one remove, up to two puts) and
     * every release merges one back (floor probe, get, up to two removes, one put), and offsets
     * and lengths are page multiples far outside the {@code Long} cache, so the boxed
     * {@code TreeMap<Long, Long>} allocated a {@code Long} per key and value on the staging
     * churn path. Run lengths are always positive - a slab starts whole, splits keep only
     * positive remainders, merges sum positives - so the map's 0 default return is an exact
     * absent answer for the after-run probe in {@link #insertFreeRun}.
     */
    private final List<Long2LongRBTreeMap> freeRunsBySlab = new ArrayList<Long2LongRBTreeMap>();

    /** Size band per slab, in the same index order as {@link #freeRunsBySlab}; set when the slab is created. */
    private final IntArrayList bandBySlab = new IntArrayList();

    /** Every allocation whose bytes are still counted as used, including ones pending a deferred release. */
    private final Set<Allocation> live = new HashSet<Allocation>();

    /** Allocations released through {@link #freeDeferred}, in the order they were released. */
    private final List<DeferredRelease> deferredReleases = new ArrayList<DeferredRelease>();

    /** Membership view of {@link #deferredReleases}, for rejecting a second release of the same allocation. */
    private final Set<Allocation> deferredPending = new HashSet<Allocation>();

    /**
     * The owner's completion-currency source, consulted only at the growth point of {@link #allocate}:
     * while deferred releases are pending, the pool collects them against this value before it appends a
     * slab. Null when the owner has not wired one, in which case growth never collects - the behaviour
     * this ledger had before the hook existed.
     */
    private LongSupplier completedValueSource;

    private long usedBytes;
    /**
     * Cumulative allocations served, attributed to the band of the slab that served them - so a
     * cap-fallback serve counts for the serving slab's band, not the request's (R-60 confirmation
     * instrument: the per-band serve counts are what shows whether the chunk band carries the
     * whole-chunk traffic or the traffic still lands on the other bands).
     */
    private final long[] bandServes = new long[BAND_CHUNK + 1];

    /**
     * Creates an empty pool. No slab exists until the first allocation needs one.
     *
     * @param slabSizeBytes size of every slab; must be a positive multiple of {@code pageSizeBytes}, because a slab
     *                      that ended mid-page would strand a partial page no allocation could ever claim
     * @param pageSizeBytes the allocation granularity; every allocation occupies a whole number of pages
     * @param maxSlabs      the slab cap; once reached, an allocation that fits nowhere returns {@code null} instead
     *                      of growing, so the cap is a hard bound on the memory the owner will hold
     * @throws IllegalArgumentException when a size is not positive, {@code maxSlabs} is below 1, or the slab size is
     *                                  not a multiple of the page size
     */
    public SlabPool(long slabSizeBytes, int pageSizeBytes, int maxSlabs) {
        if (slabSizeBytes <= 0L) {
            throw new IllegalArgumentException("slabSizeBytes must be positive, was " + slabSizeBytes);
        }
        if (pageSizeBytes <= 0) {
            throw new IllegalArgumentException("pageSizeBytes must be positive, was " + pageSizeBytes);
        }
        if (maxSlabs < 1) {
            throw new IllegalArgumentException("maxSlabs must be at least 1, was " + maxSlabs);
        }
        if (slabSizeBytes % pageSizeBytes != 0L) {
            throw new IllegalArgumentException("slabSizeBytes (" + slabSizeBytes + ") must be a multiple of "
                    + "pageSizeBytes (" + pageSizeBytes + ")");
        }
        this.slabSizeBytes = slabSizeBytes;
        this.pageSizeBytes = pageSizeBytes;
        this.maxSlabs = maxSlabs;
        this.largeRequestThresholdBytes = Math.max((long) pageSizeBytes,
                slabSizeBytes / LARGE_REQUEST_SLAB_DIVISOR);
    }

    /** Size of one slab in bytes; every slab in the pool has exactly this size. */
    public long slabSize() {
        return this.slabSizeBytes;
    }

    /** The allocation granularity in bytes. */
    public int pageSize() {
        return this.pageSizeBytes;
    }

    /** The slab cap this pool was created with. */
    public int maxSlabs() {
        return this.maxSlabs;
    }

    /** Cumulative allocations served by slabs of the given band, cap-fallback serves included. */
    public synchronized long bandServeCount(int band) {
        return this.bandServes[band];
    }

    /** The per-band serve counts as summary text: {@code small:N,medium:N,large:N,chunk:N}. */
    public synchronized String bandServeSummary() {
        return "small:" + this.bandServes[BAND_SMALL]
                + ",medium:" + this.bandServes[BAND_MEDIUM]
                + ",large:" + this.bandServes[BAND_LARGE]
                + ",chunk:" + this.bandServes[BAND_CHUNK];
    }

    /**
     * Allocates {@code sizeBytes} rounded up to whole pages, at an offset that is a multiple of {@code alignment}.
     * <p>
     * Slabs are searched in the request's size-class order (large and chunk: newest first; small and medium:
     * creation order) and free
     * runs in offset order; the first run that can hold the aligned request wins. When no slab fits and the pool
     * is below its cap, exactly one new slab is appended and the search is retried against it - appended, never
     * copied into, so the offsets of everything already allocated stay put. When a completion-currency source
     * is wired and deferred releases are pending, the append is preceded by one collection against that source
     * and one retry of the search (see the class documentation's growth paragraph).
     *
     * @param sizeBytes the requested size; must be positive
     * @param alignment the required offset alignment; must be at least 1 and need not be a power of two
     * @return the allocation, or {@code null} when the request is larger than one slab or when every slab is too
     *         fragmented and the slab cap has been reached
     */
    public synchronized Allocation allocate(long sizeBytes, long alignment) {
        if (sizeBytes <= 0L) {
            throw new IllegalArgumentException("sizeBytes must be positive, was " + sizeBytes);
        }
        if (alignment < 1L) {
            throw new IllegalArgumentException("alignment must be at least 1, was " + alignment);
        }
        long pagedSize = alignUp(sizeBytes, this.pageSizeBytes);
        if (pagedSize > this.slabSizeBytes) {
            // Larger than any slab this ledger will ever hold; the owner decides how to serve it.
            return null;
        }
        int band = bandFor(pagedSize);
        boolean tailFirst = band == BAND_LARGE || band == BAND_CHUNK;
        Allocation allocation = tryAllocate(pagedSize, sizeBytes, alignment, tailFirst, band);
        if (allocation != null) {
            return allocation;
        }
        if (this.freeRunsBySlab.size() >= this.maxSlabs) {
            // At the cap no slab of this band can be grown, so segregation yields: any slab may serve,
            // subject to the chunk slabs' whole-chunk rule (see tryAllocate).
            return tryAllocate(pagedSize, sizeBytes, alignment, tailFirst, -1);
        }
        if (this.completedValueSource != null && !this.deferredReleases.isEmpty()) {
            // Collect before grow: ranges whose deferred releases the completion currency has already
            // passed are capacity this pool already owns, and the slab about to be appended is one the
            // owner mirrors with a whole device memory allocation and never gives back. A release whose
            // value has not completed is not collected here - the gate is the timeline value, exactly as
            // at every other collection drive point - and the growth below proceeds without it.
            collectCompleted(this.completedValueSource.getAsLong());
            allocation = tryAllocate(pagedSize, sizeBytes, alignment, tailFirst, band);
            if (allocation != null) {
                return allocation;
            }
        }
        addSlab(band);
        return tryAllocate(pagedSize, sizeBytes, alignment, tailFirst, band);
    }

    /**
     * The band a request of this paged size belongs to. The chunk test comes first: exactly one chunk is the
     * chunk class on every slab size, even where the large threshold sits at or below the chunk size (there the
     * chunk class used to be large, whose newest-first scan the chunk band keeps). The large test comes second,
     * so on a slab small enough that the large threshold sits below the small ceiling, a request at the
     * threshold is large - the same classification the scan direction has always used.
     */
    private int bandFor(long pagedSize) {
        if (pagedSize == CHUNK_SIZE_BYTES) {
            return BAND_CHUNK;
        }
        if (pagedSize >= this.largeRequestThresholdBytes) {
            return BAND_LARGE;
        }
        return pagedSize < SMALL_BAND_MAX_BYTES ? BAND_SMALL : BAND_MEDIUM;
    }

    /**
     * Returns an allocation's range to its slab at once, merging it with any free runs it touches.
     * <p>
     * The merge is what keeps {@link #largestFreeRun()} honest: without it, a slab released page by page would look
     * permanently fragmented even though it is entirely free.
     *
     * @throws IllegalStateException when the allocation was already freed, is already pending a deferred release, or
     *                               was never issued by this pool - a double free here would hand the same bytes to
     *                               two owners, so it is rejected rather than absorbed
     */
    public synchronized void free(Allocation allocation) {
        requireLive(allocation, "free");
        if (this.deferredPending.contains(allocation)) {
            throw new IllegalStateException("This allocation is already pending a deferred release; freeing it "
                    + "again would return the same range twice.");
        }
        releaseRange(allocation);
    }

    /**
     * Records an allocation for release once the timeline reaches {@code timelineValue}. Until
     * {@link #collectCompleted(long)} collects it, the range stays counted as used and is never handed out again:
     * the GPU may still be reading it, and the timeline value is the only evidence that it has stopped.
     *
     * @throws IllegalStateException when the allocation was already freed or is already pending a deferred release
     */
    public synchronized void freeDeferred(Allocation allocation, long timelineValue) {
        requireLive(allocation, "freeDeferred");
        if (!this.deferredPending.add(allocation)) {
            throw new IllegalStateException("This allocation is already pending a deferred release.");
        }
        this.deferredReleases.add(new DeferredRelease(allocation, timelineValue));
    }

    /**
     * Actually releases every deferred allocation whose timeline value is at or below
     * {@code completedTimelineValue}, merging each range back into its slab's free runs.
     *
     * @return how many deferred allocations this call released
     */
    public synchronized int collectCompleted(long completedTimelineValue) {
        int released = 0;
        // Completed entries are removed by swapping the tail into their slot instead
        // of an iterator remove (an ArrayList remove shifts the tail per removal).
        // The pending list's order carries no meaning: each release returns its own
        // range and insertFreeRun coalesces by offset, so the resulting free runs
        // are the same whatever order the releases are applied in.
        int index = 0;
        while (index < this.deferredReleases.size()) {
            DeferredRelease pending = this.deferredReleases.get(index);
            if (pending.timelineValue <= completedTimelineValue) {
                int last = this.deferredReleases.size() - 1;
                this.deferredReleases.set(index, this.deferredReleases.get(last));
                this.deferredReleases.remove(last);
                this.deferredPending.remove(pending.allocation);
                releaseRange(pending.allocation);
                released++;
            } else {
                index++;
            }
        }
        return released;
    }

    /**
     * Wires the completion-currency source consulted at the growth point of {@link #allocate} (see the
     * class documentation's growth paragraph). The owner sets this once, at construction; the value is
     * read only when an allocation is about to append a slab while deferred releases are pending.
     */
    public synchronized void setCompletedValueSource(LongSupplier completedValueSource) {
        this.completedValueSource = completedValueSource;
    }

    /** Number of slabs the pool currently holds; grows lazily up to {@link #maxSlabs()}. */
    public synchronized int slabCount() {
        return this.freeRunsBySlab.size();
    }

    /** Bytes held by live allocations, including allocations pending a deferred release. */
    public synchronized long usedBytes() {
        return this.usedBytes;
    }

    /** Bytes not held by any live allocation, across all current slabs. */
    public synchronized long freeBytes() {
        return this.slabSizeBytes * this.freeRunsBySlab.size() - this.usedBytes;
    }

    /** Length of the longest single free run in any slab; 0 when there are no slabs or no free bytes. */
    public synchronized long largestFreeRun() {
        long largest = 0L;
        for (Long2LongRBTreeMap runs : this.freeRunsBySlab) {
            LongIterator lengths = runs.values().iterator();
            while (lengths.hasNext()) {
                long length = lengths.nextLong();
                if (length > largest) {
                    largest = length;
                }
            }
        }
        return largest;
    }

    /** Allocations released through {@link #freeDeferred} that no {@link #collectCompleted} call has collected yet. */
    public synchronized int pendingDeferredCount() {
        return this.deferredReleases.size();
    }

    /** Allocations not yet returned to a free run, including ones pending a deferred release. */
    public synchronized int liveAllocationCount() {
        return this.live.size();
    }

    /**
     * First fit over the slabs of one band, or over every slab when {@code band} is negative (the at-cap
     * fallback). Scan direction is the size-class one: large and chunk requests walk newest first, the rest
     * oldest first. A chunk slab serves only requests whose paged size is a whole number of chunks, placed on
     * a chunk boundary, so its free runs stay whole chunks however the other bands churn (see the class
     * documentation).
     */
    private Allocation tryAllocate(long pagedSize, long requestedSize, long alignment, boolean tailFirst,
            int band) {
        int slabCount = this.freeRunsBySlab.size();
        for (int index = 0; index < slabCount; index++) {
            // Size-class scan direction: large and chunk requests walk the slabs newest first, small ones
            // oldest first.
            int slab = tailFirst ? slabCount - 1 - index : index;
            int slabBand = this.bandBySlab.getInt(slab);
            if (band >= 0 && slabBand != band) {
                continue;
            }
            boolean chunkSlab = slabBand == BAND_CHUNK;
            if (chunkSlab && pagedSize % CHUNK_SIZE_BYTES != 0L) {
                // A sub-chunk placement would pin a page inside a chunk and break the whole-chunk invariant.
                continue;
            }
            Long2LongRBTreeMap runs = this.freeRunsBySlab.get(slab);
            // Two phases over the slab's runs (earlyS7 rank 4): the scan only reads -
            // a sorted map's entry set cannot be structurally modified while it is being
            // iterated, which is why this used to copy the entries into a list per
            // scan. The winning run is settled first and split only after the scan
            // has stopped, so the copy is gone and the fit is the same first fit.
            long fitStart = -1L;
            long fitEnd = 0L;
            long fitOffset = 0L;
            for (Long2LongMap.Entry run : runs.long2LongEntrySet()) {
                long runStart = run.getLongKey();
                long runEnd = runStart + run.getLongValue();
                long offset = chunkSlab
                        ? chunkOffset(runStart, runEnd, alignment)
                        : alignUp(runStart, alignment);
                if (offset < runStart || offset + pagedSize > runEnd) {
                    continue;
                }
                fitStart = runStart;
                fitEnd = runEnd;
                fitOffset = offset;
                break;
            }
            if (fitStart >= 0L) {
                runs.remove(fitStart);
                if (fitOffset > fitStart) {
                    // The alignment padding stays free; a later, smaller request may still fit in it.
                    runs.put(fitStart, fitOffset - fitStart);
                }
                long end = fitOffset + pagedSize;
                if (end < fitEnd) {
                    runs.put(end, fitEnd - end);
                }
                Allocation allocation = new Allocation(slab, fitOffset, pagedSize, requestedSize);
                this.live.add(allocation);
                this.usedBytes += pagedSize;
                this.bandServes[slabBand]++;
                return allocation;
            }
        }
        return null;
    }

    private void addSlab(int band) {
        Long2LongRBTreeMap runs = new Long2LongRBTreeMap();
        runs.put(0L, this.slabSizeBytes);
        this.freeRunsBySlab.add(runs);
        this.bandBySlab.add(band);
    }

    private void releaseRange(Allocation allocation) {
        this.live.remove(allocation);
        this.usedBytes -= allocation.size();
        insertFreeRun(allocation.slab(), allocation.offset(), allocation.size());
    }

    private void insertFreeRun(int slab, long offset, long length) {
        Long2LongRBTreeMap runs = this.freeRunsBySlab.get(slab);
        long start = offset;
        long end = offset + length;
        // The floor run - the last run starting at or before start - is the head map's
        // last key; fastutil 7.1's sorted map has no floorEntry. start + 1 cannot
        // overflow: the allocation being returned lies inside its slab with a positive
        // paged size, so start is at most slabSizeBytes - 1.
        Long2LongSortedMap atOrBefore = runs.headMap(start + 1L);
        if (!atOrBefore.isEmpty()) {
            long beforeStart = atOrBefore.lastLongKey();
            if (beforeStart + atOrBefore.get(beforeStart) == start) {
                start = beforeStart;
                runs.remove(beforeStart);
            }
        }
        long after = runs.get(end);
        if (after != 0L) {
            end += after;
            runs.remove(end - after);
        }
        runs.put(start, end - start);
    }

    private void requireLive(Allocation allocation, String operation) {
        if (allocation == null) {
            throw new IllegalArgumentException("allocation must not be null");
        }
        if (!this.live.contains(allocation)) {
            throw new IllegalStateException("Cannot " + operation + " an allocation that is not live in this pool "
                    + "(already freed, or issued by another pool).");
        }
    }

    private static long alignUp(long value, long alignment) {
        long remainder = value % alignment;
        return remainder == 0L ? value : value + (alignment - remainder);
    }

    /**
     * The first offset at or after {@code runStart} that starts a chunk and satisfies {@code alignment}:
     * chunk boundaries are stepped until one is aligned, because rounding an aligned offset up to the next
     * chunk boundary could break the alignment again. The search stops at {@code runEnd}; an offset there or
     * beyond it cannot serve, and the caller rejects it by the same run-end check as any other placement.
     * Alignments that divide the chunk size (the staging alignment 64 among them) are satisfied by the first
     * boundary at once.
     */
    private static long chunkOffset(long runStart, long runEnd, long alignment) {
        long offset = alignUp(runStart, CHUNK_SIZE_BYTES);
        while (offset < runEnd && offset % alignment != 0L) {
            offset += CHUNK_SIZE_BYTES;
        }
        return offset;
    }

    /** One recorded deferred release: the allocation and the timeline value that gates its actual return. */
    private static final class DeferredRelease {
        final Allocation allocation;
        final long timelineValue;

        DeferredRelease(Allocation allocation, long timelineValue) {
            this.allocation = allocation;
            this.timelineValue = timelineValue;
        }
    }

    /**
     * One allocation inside a slab. Identity is meaningful: two allocations are never {@code equals}, because the
     * pool tracks live allocations by the exact object it issued, which is what makes a double free detectable.
     */
    public static final class Allocation {
        private final int slab;
        private final long offset;
        private final long size;
        private final long requestedSize;

        Allocation(int slab, long offset, long size, long requestedSize) {
            this.slab = slab;
            this.offset = offset;
            this.size = size;
            this.requestedSize = requestedSize;
        }

        /** Index of the slab holding this allocation, in slab creation order. */
        public int slab() {
            return this.slab;
        }

        /** Byte offset of the allocation inside its slab; a multiple of the requested alignment. */
        public long offset() {
            return this.offset;
        }

        /** Size in bytes after rounding up to whole pages; the range actually reserved. */
        public long size() {
            return this.size;
        }

        /** Size in bytes the caller asked for, before page rounding. */
        public long requestedSize() {
            return this.requestedSize;
        }
    }
}
