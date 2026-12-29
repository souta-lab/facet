package org.soutalab.facet.vulkan.terrain.lane1;

/**
 * The byte-range ledger contract behind one slab region of the terrain store: first-fit
 * allocation over a fixed capacity, timeline-deferred release, and completion collection.
 * Two ledgers implement it - {@link SlabRegion} (the historical offset-ordered run map) and
 * {@link RegionArena} (the final-form Step 6 page pool) - and the store picks one per slab
 * at construction through the {@code facet.terrain.regionHierarchy} probe, so every caller
 * above this contract is indifferent to which ledger serves it.
 * <p>
 * The shared semantics every implementation keeps: an allocation is refused with -1 (never
 * an exception) when no run fits; a released range is NOT reusable until
 * {@link #collectCompleted(long)} proves the GPU passed its timeline value; {@code usedBytes}
 * counts requested bytes of allocations whose release has not yet been collected.
 */
public interface SlabAllocator {

    /** The fixed byte capacity this ledger carves ranges out of. */
    long capacity();

    /** Requested bytes of allocations not yet collected as released. */
    long usedBytes();

    /** Bytes currently available to satisfy an allocation (before alignment padding). */
    long freeBytes();

    /**
     * Allocates {@code sizeBytes} aligned to {@code alignment} (which need not be a power of
     * two); returns the offset, or -1 when no run fits.
     */
    long allocate(long sizeBytes, long alignment);

    /** Defers the return of a range until the completion currency passes {@code timelineValue}. */
    void releaseDeferred(long offset, long sizeBytes, long timelineValue);

    /**
     * Returns a range to the free runs at once. Only for a range that was
     * allocated but never published - no descriptor, copy or draw ever named
     * it, so no submission can read it and the deferred rule has nothing to
     * protect (a refused upload's partial allocations). A range a resident
     * section ever exposed must go through {@link #releaseDeferred}.
     */
    void releaseImmediate(long offset, long sizeBytes);

    /** Makes every deferred release whose timeline value has completed reusable. */
    void collectCompleted(long completedTimelineValue);

    /** Deferred releases not yet collected. */
    int pendingFreeCount();
}
