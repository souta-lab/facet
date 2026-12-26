package org.soutalab.facet.vulkan.hal;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.soutalab.facet.vulkan.VulkanContext;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkBindBufferMemory;
import static org.lwjgl.vulkan.VK10.vkBindImageMemory;
import static org.lwjgl.vulkan.VK10.vkMapMemory;
import static org.lwjgl.vulkan.VK10.vkUnmapMemory;

/**
 * The Vulkan-owning half of the slab allocator: a {@link SlabPool} ledger decides where every allocation goes, and
 * this class holds the real {@code VkDeviceMemory} behind each slab the ledger creates.
 * <p>
 * <b>Handles:</b> as everywhere in this backend, LWJGL represents non-dispatchable handles such as {@code VkBuffer},
 * {@code VkImage} and {@code VkDeviceMemory} as plain {@code long} values, so {@link #bindBuffer(long, SlabAllocation)}
 * and {@link #bindImage(long, SlabAllocation)} take the raw handle.
 * <p>
 * <b>Ledger/device linkage:</b> {@link SlabPool} has no hook that fires before it appends a slab, so the linkage is
 * driven by observation instead: {@link #allocate(long, long)} records {@link SlabPool#slabCount()} before and after
 * the ledger call and creates the {@code VkDeviceMemory} for every slab index that appeared. This is sound because
 * the ledger is append-only - a slab index, once created, keeps its meaning for the life of the pool, and slabs are
 * created in index order - so the device slabs can be kept in a list indexed exactly like the ledger's slabs, filling
 * in only the missing tail. If the ledger call returns {@code null}, no device memory has been created for it yet at
 * the point of the check, so there is nothing to roll back; if creating the device memory for a fresh slab fails, the
 * ledger allocation that prompted it is freed back to the pool before the failure propagates, so the ledger never
 * points at a slab this class does not hold.
 * <p>
 * <b>Oversized requests:</b> a request larger than one slab is not dropped to an individual allocation outside the
 * slab system. It gets a dedicated slab of its own - one {@code VkDeviceMemory} sized to the request rounded up to
 * whole pages - so it is counted by {@link #liveSlabCount()} like every other slab and follows the same deferred
 * release rule; the only difference is that {@link #collectCompleted(long)} frees its memory once it is empty,
 * because a slab shaped for one request is unlikely to fit the next one, while ordinary slabs are kept for reuse.
 * <p>
 * <b>Fragmentation refusals:</b> the dedicated shape also serves a request the ordinary ledger refuses out of
 * fragmentation rather than size. A ledger at its slab cap can hold more free bytes than the request needs
 * while no single free run can hold it - measured in the fp2 acceptance leg (rerun #13, 2026-12-01): a
 * 41,435,136-byte sink-buffer sync refused with 270,401,536 bytes free and a largest free run of 39,170,048,
 * crashing the client over memory the pool provably held. {@link #allocate(long, long)} therefore serves such
 * a refusal from a dedicated slab once the collect-on-allocate retry has run. The gate is the ledger's own
 * figures ({@link #servesViaDedicatedSlab(long, long, long)}): a refusal whose free bytes do not cover the
 * request is genuine exhaustion and still throws, so the dedicated shape never converts a leak or a true
 * capacity wall into silent device-memory growth.
 * <p>
 * <b>Large-request pre-routing (shadow-diff-sync ruling, 2026-12-01):</b> a request at or past a quarter
 * of a slab ({@link #routesDirectlyToDedicatedSlab(long, long)} - 16 MiB at the production 64 MiB slab
 * size) never enters the ordinary ledger at all: {@link #allocate(long, long)} serves it from a dedicated
 * slab on the first attempt. A slab fits at most four such blocks, so sub-allocation buys almost no
 * sharing at that size while carrying the whole fragmentation exposure above; the fragmentation
 * fallback stays as the safety net for sub-threshold requests, whose refusals it still classifies.
 * <p>
 * <b>Fixed-page path (r8 ruling #8945 (A)):</b> a request whose 4096-page-rounded size is exactly
 * {@link FixedPagePool#FIXED_PAGE_SIZE_BYTES} (the 64 KiB staging class) is served first by a
 * {@link FixedPagePool} whose pages are exactly that size, so a free page is always a contiguous run of the
 * full request size and the r8 refusal (151,552 bytes free, largest run 28,672) cannot recur on this path.
 * The fixed pool's slabs are ordinary slabs of this allocator - same memory type, same
 * {@code VulkanContext.allocateMemory} accounting, same deferred release rule, counted in
 * {@link #liveSlabCount()} and {@link #usedBytes()} - so the path adds no allocation outside the slab census.
 * When the fixed pool cannot serve (its cap is reached, or the alignment does not divide the page size), the
 * request falls back to the ordinary pool, so this path never makes a request fail that the ordinary pool
 * would have served. Fixed slabs are numbered above the ordinary range with a wide offset
 * ({@link #FIXED_SLAB_INDEX_BASE}) so an index never collides with an ordinary or oversized slab index.
 * <p>
 * <b>Memory accounting:</b> every allocation goes through
 * {@link VulkanContext#allocateMemory(VkDevice, VkMemoryAllocateInfo, LongBuffer, String)} and every free through
 * {@link VulkanContext#freeMemory(VkDevice, long)}, never the raw {@code vkAllocateMemory}/{@code vkFreeMemory}, so
 * each slab is counted in the context's live-allocation census - the count a frame pays for on submit.
 * <p>
 * <b>Release:</b> there is deliberately no immediate release. {@link #release(SlabAllocation, long)} defers to a
 * completion value through the ledger, because a buffer or image bound from a slab may still be read by an
 * in-flight submission; {@link #collectCompleted(long)} is what makes the bytes reusable, once the completion
 * currency proves the GPU is done with them. The currency is the context's slab completion value
 * ({@link VulkanContext#facet$slabReleaseValue()} / {@link VulkanContext#facet$slabCompletedValue()}): on a
 * timeline device it is the frame timeline - a release keyed on value {@code V} becomes reusable once the
 * timeline's GPU-confirmed counter passes {@code V} - and where the device has no timeline it is the drain
 * serial, under which a release keyed on serial {@code S} becomes reusable once a retired-buffer drain has
 * completed with the queue idle after the release was recorded. The ledger itself is currency-agnostic (a
 * monotone {@code long}), so the re-keying touched only the context's two value methods, not this class.
 * <p>
 * <b>Pool naming and OOM identification (r10 follow-up):</b> every allocator carries a {@link #name()} given by
 * its factory (the context pools are {@code deviceLocal}, {@code hostVisible} and {@code deviceLocalImage} per
 * memory type; the terrain geometry allocator is {@code terrainGeometry}). The Phase 1 leg r10 died on a
 * 32768-byte request refused by an unnamed ordinary ledger at its 8-slab cap, and the final census could not
 * attribute the failure: the per-pool summary aggregates the ordinary and fixed-page ledgers, so a healthy
 * fixed ledger's free runs masked the ordinary ledger's exhaustion in the same allocator. The out-of-memory
 * refusal therefore names its pool and reports the two ledgers separately, and the context summary reports
 * the same split, so a refusal is attributable from the crash text alone.
 * <p>
 * <b>Threading:</b> the game thread and the frame worker both allocate and release here, so everything that reads or
 * changes the ledgers holds this allocator's monitor. Nothing done under it waits for another thread.
 * {@link #delete()} must happen before the context is deleted.
 */
public final class SlabAllocator {

    /** Default size of one ordinary slab: 64 MiB. */
    public static final long DEFAULT_SLAB_SIZE = 64L * 1024 * 1024;

    /**
     * Slab index base for fixed-page slabs: fixed slab {@code i} of an allocator is numbered
     * {@code maxSlabs + FIXED_SLAB_INDEX_BASE + i}, far above the ordinary range and the oversized range that
     * grows upward from {@code maxSlabs}, so an index always names exactly one kind of slab.
     */
    static final int FIXED_SLAB_INDEX_BASE = 1024;

    /**
     * Slabs created by every allocator of every pool since the process started. The per-allocator
     * censuses answer "which pool grew"; this one answers the threshold instruments' narrower question
     * - "did any slab come into existence inside this interval" - without walking every pool, which a
     * per-window delta cannot pay for. Incremented only where a slab's memory actually exists
     * ({@link #createSlab}'s success exit), so a refused allocation never counts as a creation.
     */
    private static final java.util.concurrent.atomic.AtomicLong SLABS_CREATED =
            new java.util.concurrent.atomic.AtomicLong();

    /** {@return slabs created so far across all allocators}; see {@link #SLABS_CREATED}. */
    public static long totalSlabsCreated() {
        return SLABS_CREATED.get();
    }

    private final VulkanContext context;
    private final String name;
    private final int memoryTypeIndex;
    private final long slabSizeBytes;
    private final int maxSlabs;
    private final boolean hostVisible;
    private final SlabPool pool;
    private final FixedPagePool fixedPool;

    /** Device slabs backing the ledger's slabs, in the same index order; entries are appended, never removed. */
    private final List<SlabRecord> poolSlabs = new ArrayList<SlabRecord>();

    /** Device slabs backing the fixed-page ledger's slabs, in the same index order; appended, never removed. */
    private final List<SlabRecord> fixedSlabs = new ArrayList<SlabRecord>();

    /** Dedicated slabs created for oversized requests; an entry is removed when its memory is freed. */
    private final List<SlabRecord> oversizedSlabs = new ArrayList<SlabRecord>();

    /** Oversized allocations released through {@link #release} and waiting for their timeline value. */
    private final List<PendingOversizedRelease> pendingOversized = new ArrayList<PendingOversizedRelease>();

    private boolean deleted;

    /** Per-site allocation census for this allocator (see {@link #allocate(long, long, String)}). */
    private final SiteCensus siteCensus = new SiteCensus();

    /** {@return per-site live/allocated/released counts as summary text, sites sorted by live bytes}. */
    public synchronized String siteCensusSummary() {
        return this.siteCensus.summary();
    }

    /**
     * Allocation/release accounting keyed by caller site. Device-less and allocation-free in steady
     * state (one small entry per distinct site), so the contract tests can pin its truth table and a
     * leg's pool summary can name the site whose live count grows monotonically.
     */
    static final class SiteCensus {
        private final java.util.Map<String, long[]> bySite = new java.util.TreeMap<String, long[]>();

        void noteAllocate(String site, long sizeBytes) {
            long[] counts = this.bySite.computeIfAbsent(site, key -> new long[4]);
            counts[0]++;
            counts[1] += sizeBytes;
        }

        void noteRelease(String site, long sizeBytes) {
            long[] counts = this.bySite.computeIfAbsent(site, key -> new long[4]);
            counts[2]++;
            counts[3] += sizeBytes;
        }

        /** Live (allocated minus released) allocation count for {@code site}; 0 when unseen. */
        long liveCount(String site) {
            long[] counts = this.bySite.get(site);
            return counts == null ? 0L : counts[0] - counts[2];
        }

        /** Live bytes for {@code site}; 0 when unseen. */
        long liveBytes(String site) {
            long[] counts = this.bySite.get(site);
            return counts == null ? 0L : counts[1] - counts[3];
        }

        String summary() {
            StringBuilder text = new StringBuilder("[");
            boolean first = true;
            for (java.util.Map.Entry<String, long[]> entry : this.bySite.entrySet()) {
                if (!first) {
                    text.append(' ');
                }
                first = false;
                long[] counts = entry.getValue();
                text.append(entry.getKey()).append(":live=").append(counts[0] - counts[2])
                        .append(",liveBytes=").append(counts[1] - counts[3])
                        .append(",allocs=").append(counts[0])
                        .append(",releases=").append(counts[2]);
            }
            return text.append(']').toString();
        }
    }

    /**
     * Creates an allocator over one memory type. No device memory is allocated yet: slabs are created lazily, the
     * first time the ledger needs one.
     *
     * @param context         owning context; the allocator must be deleted before the context is
     * @param memoryTypeIndex the memory type every slab is allocated from
     * @param slabSizeBytes   size of every ordinary slab; must be a multiple of
     *                        {@link SlabPool#DEFAULT_PAGE_SIZE_BYTES}
     * @param maxSlabs        cap on ordinary slabs; dedicated oversized slabs are not counted against it
     * @param hostVisible     when true, every slab is mapped for its whole lifetime and
     *                        {@link #mappedAddress(SlabAllocation)} is available
     */
    public SlabAllocator(VulkanContext context, int memoryTypeIndex, long slabSizeBytes, int maxSlabs,
            boolean hostVisible) {
        this(context, hostVisible ? "hostVisible" : "deviceLocal", memoryTypeIndex, slabSizeBytes, maxSlabs,
                hostVisible);
    }

    /**
     * Creates an allocator with an explicit pool {@code name}: the name the out-of-memory refusal and the
     * per-pool census summary attribute this allocator's ledgers to (see the class documentation). Factories
     * that keep several allocators of the same visibility apart (the context's buffer and image pools) pass
     * their own names; the unnamed constructor keeps a visibility-derived default.
     */
    public SlabAllocator(VulkanContext context, String name, int memoryTypeIndex, long slabSizeBytes,
            int maxSlabs, boolean hostVisible) {
        if (context == null) {
            throw new IllegalArgumentException("context must not be null");
        }
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("name must not be null or empty");
        }
        if (memoryTypeIndex < 0) {
            throw new IllegalArgumentException("memoryTypeIndex must not be negative, was " + memoryTypeIndex);
        }
        this.context = context;
        this.name = name;
        this.memoryTypeIndex = memoryTypeIndex;
        this.slabSizeBytes = slabSizeBytes;
        this.maxSlabs = maxSlabs;
        this.hostVisible = hostVisible;
        this.pool = new SlabPool(slabSizeBytes, SlabPool.DEFAULT_PAGE_SIZE_BYTES, maxSlabs);
        this.fixedPool = new FixedPagePool(slabSizeBytes, FixedPagePool.FIXED_PAGE_SIZE_BYTES, maxSlabs);
        // Collect-before-grow: when either ledger is about to append a slab while deferred releases are
        // pending, it first collects them against the context's slab completed value - the same currency
        // the collect-on-allocate retry further below uses - so a burst does not raise this allocator's
        // slab peak for ranges the GPU has already finished with.
        this.pool.setCompletedValueSource(() -> this.context.facet$slabCompletedValue());
        this.fixedPool.setCompletedValueSource(() -> this.context.facet$slabCompletedValue());
    }

    /**
     * Allocates {@code sizeBytes} from a slab, creating a slab first when the ledger grows.
     * <p>
     * A request larger than {@link #slabSize()} is served by a dedicated slab of its own size (see the class
     * documentation) rather than failing.
     * <p>
     * When the ledger refuses a request, the refusal is not reported at once: deferred releases nobody has
     * collected yet are the refusal's common cause (a per-frame staging churn can hold a whole pool hostage
     * between two collection drive points), so one collection against the context's current slab completed
     * value runs first and the ledger is retried. Only a refusal that survives that retry is real - and a real
     * refusal out of fragmentation (the ledger's free bytes cover the request but no single free run does) is
     * served from a dedicated slab instead of being reported (see the class documentation). Only a refusal
     * out of genuine exhaustion - free bytes below the request - is reported.
     *
     * @throws IllegalStateException when the ledger has no room, its slab cap has been reached and its free
     *                               bytes do not cover the request either, when the device memory for a fresh
     *                               slab cannot be allocated, or after {@link #delete()}
     */
    public synchronized SlabAllocation allocate(long sizeBytes, long alignment) {
        return allocate(sizeBytes, alignment, "unspecified");
    }

    /**
     * {@link #allocate(long, long)} with the allocation attributed to a caller {@code site} in the
     * per-site census ({@link #siteCensusSummary()}): the census counts allocations and releases per
     * site, so a pool that grows monotonically can be attributed to the site whose live count grows
     * with it (the R2 slab-exhaustion seat hunt, 2026-12-04: the aggregate census showed +4,096 bytes
     * per refusal cycle but could not name the leaking site).
     */
    public synchronized SlabAllocation allocate(long sizeBytes, long alignment, String site) {
        SlabAllocation allocation = allocateInternal(sizeBytes, alignment);
        allocation.site = site == null || site.isEmpty() ? "unspecified" : site;
        this.siteCensus.noteAllocate(allocation.site, allocation.size());
        return allocation;
    }

    private SlabAllocation allocateInternal(long sizeBytes, long alignment) {
        requireLive();
        if (sizeBytes <= 0L) {
            throw new IllegalArgumentException("sizeBytes must be positive, was " + sizeBytes);
        }
        if (alignment < 1L) {
            throw new IllegalArgumentException("alignment must be at least 1, was " + alignment);
        }
        long pagedSize = alignUp(sizeBytes, SlabPool.DEFAULT_PAGE_SIZE_BYTES);
        if (pagedSize > this.slabSizeBytes) {
            return allocateOversized(pagedSize);
        }
        if (routesDirectlyToDedicatedSlab(pagedSize, this.slabSizeBytes)) {
            // A request at or past a quarter of a slab goes straight to a dedicated
            // slab (shadow-diff-sync ruling, 2026-12-01): at that size the ordinary
            // pool can hold at most four such blocks per slab, so sub-allocating one
            // buys almost no sharing and pays the full fragmentation exposure - the
            // rerun #13 crash was a 41 MB request against 64 MiB slabs, under this
            // threshold's big sibling. The fragmentation fallback further below
            // stays as the safety net for sub-threshold requests.
            return allocateOversized(pagedSize);
        }
        if (pagedSize == FixedPagePool.FIXED_PAGE_SIZE_BYTES) {
            SlabAllocation fixed = allocateFixedPage(sizeBytes, alignment);
            if (fixed != null) {
                return fixed;
            }
            // The fixed pool is full or cannot honour the alignment: fall through to the ordinary pool, so
            // the fixed path never refuses a request the ordinary pool would have served.
        }
        SlabPool.Allocation pooled = this.pool.allocate(sizeBytes, alignment);
        if (pooled == null) {
            pooled = collectAndRetry(sizeBytes, alignment);
        }
        if (pooled == null && servesViaDedicatedSlab(this.pool.freeBytes(), this.pool.largestFreeRun(),
                pagedSize)) {
            // Fragmentation, not exhaustion: the ledger holds more free bytes than the request needs, but
            // no single free run can hold it, and at the slab cap no fresh slab can offer one either. A
            // dedicated slab is a contiguous run of exactly the request's shape, inside the same census and
            // deferred-release rule as an oversized request's - the caller is not crashed over memory the
            // pool provably holds.
            return allocateOversized(pagedSize);
        }
        if (pooled == null) {
            // The refusal names its pool and reports the ordinary and fixed-page ledgers separately: the
            // aggregated figures (usedBytes/freeBytes/largestFreeRun) mix the two ledgers, and in the r10 leg
            // that mix is exactly what hid this ledger's exhaustion behind the fixed ledger's free runs.
            throw new IllegalStateException("SlabAllocator is out of memory: pool " + this.name
                    + " (memoryType=" + this.memoryTypeIndex + ", hostVisible=" + this.hostVisible
                    + ") cannot serve " + sizeBytes + " bytes with alignment " + alignment
                    + " [ordinary: " + this.pool.slabCount() + " of " + this.maxSlabs + " slabs in use, "
                    + this.pool.usedBytes() + " bytes used, " + this.pool.freeBytes()
                    + " bytes free but fragmented, largest free run " + this.pool.largestFreeRun() + " bytes, "
                    + this.pool.liveAllocationCount() + " live allocations, " + this.pool.pendingDeferredCount()
                    + " pending deferred releases; fixedPage: " + this.fixedPool.slabCount() + " of "
                    + this.maxSlabs + " slabs in use, " + this.fixedPool.freeBytes()
                    + " bytes free, largest free run " + this.fixedPool.largestFreeRun()
                    + " bytes; oversized slabs: " + this.oversizedSlabs.size() + "]");
        }
        try {
            ensurePoolSlabs();
        } catch (RuntimeException | Error error) {
            // The ledger allocation names a slab whose device memory could not be created; hand the range back so
            // the ledger never counts bytes this class cannot bind.
            this.pool.free(pooled);
            throw error;
        }
        return new SlabAllocation(this, this.poolSlabs.get(pooled.slab()), pooled);
    }

    /**
     * Binds a buffer to an allocation's slab memory at the allocation's offset:
     * {@code vkBindBufferMemory(device, buffer, alloc.deviceMemory(), alloc.offset())}.
     */
    public void bindBuffer(long buffer, SlabAllocation allocation) {
        requireLive();
        requireAllocation(allocation);
        check(vkBindBufferMemory(this.context.device(), buffer, allocation.deviceMemory(), allocation.offset()),
                "vkBindBufferMemory(slab allocation)");
    }

    /**
     * Binds an image to an allocation's slab memory at the allocation's offset:
     * {@code vkBindImageMemory(device, image, alloc.deviceMemory(), alloc.offset())}.
     */
    public void bindImage(long image, SlabAllocation allocation) {
        requireLive();
        requireAllocation(allocation);
        check(vkBindImageMemory(this.context.device(), image, allocation.deviceMemory(), allocation.offset()),
                "vkBindImageMemory(slab allocation)");
    }

    /**
     * Releases an allocation once the completion currency reaches {@code timelineValue}. The bytes stay
     * reserved - and keep counting as used - until {@link #collectCompleted(long)} collects the release; see the
     * class documentation for why reuse waits for the completion proof rather than for this call.
     *
     * @throws IllegalStateException when the allocation was already released
     */
    public synchronized void release(SlabAllocation allocation, long timelineValue) {
        requireLive();
        requireAllocation(allocation);
        if (allocation.released) {
            throw new IllegalStateException("This SlabAllocation has already been released.");
        }
        allocation.released = true;
        this.siteCensus.noteRelease(allocation.site, allocation.size());
        if (allocation.fixed != null) {
            this.fixedPool.freeDeferred(allocation.fixed, timelineValue);
        } else if (allocation.pooled != null) {
            this.pool.freeDeferred(allocation.pooled, timelineValue);
        } else {
            // #1626: a dedicated slab's free unmaps the VA, so its release is keyed on BOTH
            // currencies - the timeline value the caller handed in and the frame scheduler's
            // submit sequence current now. See VulkanContext.facet$dedicatedSlabFreeGatePassed.
            long frameSequence = this.context == null ? 0L : this.context.facet$slabFrameReleaseSequence();
            this.pendingOversized.add(new PendingOversizedRelease(allocation.record, timelineValue, frameSequence));
        }
    }

    /**
     * Collects every release whose timeline value has completed. Pooled ranges become reusable; a dedicated
     * oversized slab whose only allocation was collected is freed outright, while ordinary slabs are kept (empty or
     * not) for reuse, because recreating one costs an allocation the next growth would pay again.
     */
    public synchronized void collectCompleted(long completedTimelineValue) {
        requireLive();
        this.pool.collectCompleted(completedTimelineValue);
        this.fixedPool.collectCompleted(completedTimelineValue);
        long completedFrameSequence = this.context == null ? Long.MAX_VALUE
                : this.context.facet$slabFrameCompletedSequence();
        Iterator<PendingOversizedRelease> iterator = this.pendingOversized.iterator();
        while (iterator.hasNext()) {
            PendingOversizedRelease pending = iterator.next();
            // #1626 merged currency: the timeline half alone let a dedicated slab be freed while a
            // fence-confirmed or timeline-less submission still sampled it (the VA unmap behind the
            // font-atlas GPUVM fault). Both halves must pass before freeSlab may run.
            if (VulkanContext.facet$dedicatedSlabFreeGatePassed(pending.timelineValue, completedTimelineValue,
                    pending.frameSequence, completedFrameSequence)) {
                iterator.remove();
                this.oversizedSlabs.remove(pending.record);
                // #1626 instrument: name the collection that frees a dedicated slab, with both
                // currency values at the moment of the free, so a leg log can prove which
                // collection site unmapped a still-sampled allocation's memory.
                if (org.soutalab.facet.vulkan.VulkanDiagnostics.enabled()) {
                    System.out.println("[Facet] FACET_SLAB_FREE site=collectCompleted slab="
                            + pending.record.slabIndex + " size=" + pending.record.size
                            + " keyed=" + pending.timelineValue + " completed=" + completedTimelineValue
                            + " frameKeyed=" + pending.frameSequence + " frameCompleted=" + completedFrameSequence);
                }
                freeSlab(pending.record);
            }
        }
    }

    /**
     * Host address of an allocation: the slab's mapping base plus the allocation's offset. Slabs are mapped once, at
     * creation, and stay mapped until {@link #delete()}, so the address is stable for the allocation's whole life.
     *
     * @throws IllegalStateException when this allocator is not host-visible - a device-local slab has no host
     *                               address to hand out, and returning one anyway would be a wild pointer
     */
    public synchronized long mappedAddress(SlabAllocation allocation) {
        requireAllocation(allocation);
        if (!this.hostVisible) {
            throw new IllegalStateException("mappedAddress is only available on a host-visible SlabAllocator.");
        }
        if (allocation.record.mapped == 0L) {
            throw new IllegalStateException("The slab backing this allocation is not mapped.");
        }
        return allocation.record.mapped + allocation.offset();
    }

    /** Number of live {@code VkDeviceMemory} objects held by this allocator, ordinary and oversized slabs alike. */
    public synchronized int liveSlabCount() {
        return this.poolSlabs.size() + this.fixedSlabs.size() + this.oversizedSlabs.size();
    }

    /** Number of live fixed-page slabs held by this allocator, a subset of {@link #liveSlabCount()}. */
    public synchronized int fixedSlabCount() {
        return this.fixedSlabs.size();
    }

    /** Size of one ordinary slab in bytes. */
    public long slabSize() {
        return this.slabSizeBytes;
    }

    /** The memory type every slab of this allocator is allocated from. */
    public int memoryTypeIndex() {
        return this.memoryTypeIndex;
    }

    /**
     * Bytes currently held by live allocations in this pool: the ledger's used bytes plus the full size of
     * every dedicated oversized slab still held (a dedicated slab is one allocation, so all of it is live
     * until its release is collected and the slab is freed). This is the per-pool live figure the memory
     * allocation summary reports, so a leg can say which pool holds the memory instead of only how much the
     * process holds in total.
     */
    public synchronized long usedBytes() {
        long used = this.pool.usedBytes() + this.fixedPool.usedBytes();
        for (SlabRecord record : this.oversizedSlabs) {
            used += record.size;
        }
        return used;
    }

    /** Bytes not held by any live allocation across this pool's ordinary and fixed-page slabs. */
    public synchronized long freeBytes() {
        return this.pool.freeBytes() + this.fixedPool.freeBytes();
    }

    /** Length of the longest single free run in any ordinary or fixed-page slab of this pool. */
    public synchronized long largestFreeRun() {
        return Math.max(this.pool.largestFreeRun(), this.fixedPool.largestFreeRun());
    }

    /** The pool name this allocator's refusals and census entries are attributed to. */
    public String name() {
        return this.name;
    }

    /** Whether this allocator's slabs are host-visible and mapped for their whole lifetime. */
    public boolean hostVisible() {
        return this.hostVisible;
    }

    /** Number of ordinary slabs the ledger currently holds, against the {@code maxSlabs} cap. */
    public synchronized int ordinarySlabCount() {
        return this.pool.slabCount();
    }

    /** The ordinary pool's per-band serve counts as summary text (see {@link SlabPool#bandServeSummary()}). */
    public synchronized String slabBandServeSummary() {
        return this.pool.bandServeSummary();
    }

    /** Cumulative allocations the fixed-page pool has served (see {@link FixedPagePool#serveCount()}). */
    public synchronized long fixedPageServeCount() {
        return this.fixedPool.serveCount();
    }

    /** Bytes held by live allocations in the ordinary ledger alone (see {@link #usedBytes()} for the total). */
    public synchronized long ordinaryUsedBytes() {
        return this.pool.usedBytes();
    }

    /** Bytes not held by any live allocation in the ordinary ledger alone. */
    public synchronized long ordinaryFreeBytes() {
        return this.pool.freeBytes();
    }

    /** Length of the longest single free run in the ordinary ledger alone. */
    public synchronized long ordinaryLargestFreeRun() {
        return this.pool.largestFreeRun();
    }

    /** Bytes held by live allocations in the fixed-page ledger alone. */
    public synchronized long fixedUsedBytes() {
        return this.fixedPool.usedBytes();
    }

    /** Bytes not held by any live allocation in the fixed-page ledger alone. */
    public synchronized long fixedFreeBytes() {
        return this.fixedPool.freeBytes();
    }

    /** Length of the longest run of consecutive free pages in the fixed-page ledger alone, in bytes. */
    public synchronized long fixedLargestFreeRun() {
        return this.fixedPool.largestFreeRun();
    }

    /** Number of dedicated oversized slabs currently held. */
    public synchronized int oversizedSlabCount() {
        return this.oversizedSlabs.size();
    }

    /**
     * {@return the size in bytes of every dedicated oversized slab currently held, in creation order}. The
     * census reported only the count, but the dispositions that turn on oversized slabs - absorbing them
     * into a larger ordinary slab size, or retiring the step-growth source - turn on how big each one is
     * (BO convergence design §5.1), so the sizes ride the same summary as the count.
     */
    public synchronized long[] oversizedSlabSizes() {
        long[] sizes = new long[this.oversizedSlabs.size()];
        for (int i = 0; i < sizes.length; i++) {
            sizes[i] = this.oversizedSlabs.get(i).size;
        }
        return sizes;
    }

    /**
     * Frees every slab, ordinary and oversized, mapped or not. This is teardown, not a release: allocations that
     * were never released are freed along with the rest, because once the allocator is gone nothing can collect them.
     * Idempotent, and safe to call after the context is gone (destroying the logical device frees its children
     * implicitly).
     */
    public synchronized void delete() {
        if (this.deleted) {
            return;
        }
        this.deleted = true;
        for (SlabRecord record : this.poolSlabs) {
            freeSlab(record);
        }
        for (SlabRecord record : this.fixedSlabs) {
            freeSlab(record);
        }
        for (SlabRecord record : this.oversizedSlabs) {
            freeSlab(record);
        }
        this.poolSlabs.clear();
        this.fixedSlabs.clear();
        this.oversizedSlabs.clear();
        this.pendingOversized.clear();
    }

    /**
     * Serves one fixed-page-class request from the fixed pool, with the same collect-on-allocate retry the
     * ordinary path gets: a refusal whose cause is uncollected deferred releases is retried once after a
     * collection against the context's slab completed value. Returns {@code null} when the fixed pool still
     * cannot serve, and the caller falls back to the ordinary pool.
     */
    private SlabAllocation allocateFixedPage(long sizeBytes, long alignment) {
        FixedPagePool.Allocation fixed = this.fixedPool.allocate(sizeBytes, alignment);
        if (fixed == null && this.fixedPool.pendingDeferredCount() > 0) {
            collectAndRetryFixed();
            fixed = this.fixedPool.allocate(sizeBytes, alignment);
        }
        if (fixed == null) {
            return null;
        }
        try {
            ensureFixedSlabs();
        } catch (RuntimeException | Error error) {
            this.fixedPool.free(fixed);
            throw error;
        }
        return new SlabAllocation(this, this.fixedSlabs.get(fixed.slab()), null, fixed);
    }

    /** Collection half of the fixed-page retry; mirrors {@link #collectAndRetry} without the ledger retry. */
    private void collectAndRetryFixed() {
        collectCompleted(this.context.facet$slabCompletedValue());
    }

    private SlabPool.Allocation collectAndRetry(long sizeBytes, long alignment) {
        if (this.pool.pendingDeferredCount() == 0 && this.pendingOversized.isEmpty()) {
            return null;
        }
        collectCompleted(this.context.facet$slabCompletedValue());
        return this.pool.allocate(sizeBytes, alignment);
    }

    /**
     * Whether a request the ordinary ledger refused is refused out of fragmentation rather than exhaustion:
     * the ledger's free bytes cover the page-rounded request while no single free run does. Only a
     * fragmentation refusal is served from a dedicated slab (see the class documentation); an exhaustion
     * refusal keeps the loud out-of-memory throw, and so does the alignment edge - a free run that could
     * hold the request's bytes but not its alignment stays diagnosable instead of being guessed around.
     * Package-private so the device-less tests can pin the gate's truth table against the ledger's figures.
     */
    static boolean servesViaDedicatedSlab(long ordinaryFreeBytes, long ordinaryLargestFreeRun,
            long pagedSizeBytes) {
        return ordinaryFreeBytes >= pagedSizeBytes && ordinaryLargestFreeRun < pagedSizeBytes;
    }

    /**
     * Whether a request is routed to a dedicated slab at the entrance of
     * {@link #allocate(long, long)}, before the ordinary ledger is consulted at all:
     * at or past a quarter of a slab (16 MiB at the production 64 MiB slab size).
     * Package-private so the device-less tests can pin the threshold's truth table.
     */
    static boolean routesDirectlyToDedicatedSlab(long pagedSizeBytes, long slabSizeBytes) {
        return pagedSizeBytes >= slabSizeBytes / 4L;
    }

    private SlabAllocation allocateOversized(long pagedSize) {
        // The slab index reported for a dedicated slab starts above the ordinary range, so an index always names
        // exactly one kind of slab and the ordinary indices keep matching the ledger's.
        SlabRecord record = createSlab(pagedSize, this.maxSlabs + this.oversizedSlabs.size(), true);
        this.oversizedSlabs.add(record);
        return new SlabAllocation(this, record, null);
    }

    /** Creates the device memory for every fixed-page slab that does not have one yet, in slab index order. */
    private void ensureFixedSlabs() {
        while (this.fixedSlabs.size() < this.fixedPool.slabCount()) {
            int slabIndex = this.fixedSlabs.size();
            this.fixedSlabs.add(createSlab(this.slabSizeBytes,
                    this.maxSlabs + FIXED_SLAB_INDEX_BASE + slabIndex, false));
        }
    }

    /** Creates the device memory for every ledger slab that does not have one yet, in slab index order. */
    private void ensurePoolSlabs() {
        while (this.poolSlabs.size() < this.pool.slabCount()) {
            int slabIndex = this.poolSlabs.size();
            this.poolSlabs.add(createSlab(this.slabSizeBytes, slabIndex, false));
        }
    }

    private SlabRecord createSlab(long sizeBytes, int slabIndex, boolean oversized) {
        VkDevice device = this.context.device();
        long memory = VK_NULL_HANDLE;
        long mapped = 0L;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryAllocateInfo allocateInfo = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(sizeBytes)
                    .memoryTypeIndex(this.memoryTypeIndex);
            LongBuffer memoryHandle = stack.mallocLong(1);
            check(VulkanContext.allocateMemory(device, allocateInfo, memoryHandle, "slab"),
                    "vkAllocateMemory(slab of " + sizeBytes + " bytes, memory type " + this.memoryTypeIndex + ")");
            memory = memoryHandle.get(0);
            if (this.hostVisible) {
                PointerBuffer pointer = stack.mallocPointer(1);
                check(vkMapMemory(device, memory, 0L, sizeBytes, 0, pointer),
                        "vkMapMemory(slab of " + sizeBytes + " bytes)");
                mapped = pointer.get(0);
            }
        } catch (RuntimeException | Error error) {
            if (memory != VK_NULL_HANDLE) {
                VulkanContext.freeMemory(device, memory);
            }
            throw error;
        }
        SLABS_CREATED.incrementAndGet();
        return new SlabRecord(slabIndex, sizeBytes, oversized, memory, mapped);
    }

    private void freeSlab(SlabRecord record) {
        if (record.oversized && org.soutalab.facet.vulkan.VulkanDiagnostics.enabled()) {
            // #1626 instrument: a dedicated (oversized) slab free is a vkFreeMemory, i.e. a VA
            // unmap; pooled slabs are kept for reuse and never reach here outside teardown.
            System.out.println("[Facet] FACET_SLAB_FREE site=freeSlab slab=" + record.slabIndex
                    + " size=" + record.size + " oversized=true");
        }
        VkDevice device = this.context.device();
        if (device == null) {
            record.mapped = 0L;
            record.memory = VK_NULL_HANDLE;
            return;
        }
        if (record.mapped != 0L) {
            vkUnmapMemory(device, record.memory);
            record.mapped = 0L;
        }
        if (record.memory != VK_NULL_HANDLE) {
            VulkanContext.freeMemory(device, record.memory);
            record.memory = VK_NULL_HANDLE;
        }
    }

    private void requireLive() {
        if (this.deleted) {
            throw new IllegalStateException("This SlabAllocator has been deleted.");
        }
    }

    private static void requireAllocation(SlabAllocation allocation) {
        if (allocation == null) {
            throw new IllegalArgumentException("allocation must not be null");
        }
    }

    private static long alignUp(long value, long alignment) {
        long remainder = value % alignment;
        return remainder == 0L ? value : value + (alignment - remainder);
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned VkResult " + result);
        }
    }

    /** One {@code VkDeviceMemory} held by this allocator, with its mapping when host-visible. */
    private static final class SlabRecord {
        final int slabIndex;
        final long size;
        final boolean oversized;
        long memory;
        long mapped;

        SlabRecord(int slabIndex, long size, boolean oversized, long memory, long mapped) {
            this.slabIndex = slabIndex;
            this.size = size;
            this.oversized = oversized;
            this.memory = memory;
            this.mapped = mapped;
        }
    }

    /**
     * One oversized allocation's deferred release: the slab to free and the two currency values that
     * gate it - the timeline value and the frame scheduler's submit sequence at release time (#1626
     * merged currency; see {@code VulkanContext.facet$dedicatedSlabFreeGatePassed}).
     */
    private static final class PendingOversizedRelease {
        final SlabRecord record;
        final long timelineValue;
        final long frameSequence;

        PendingOversizedRelease(SlabRecord record, long timelineValue, long frameSequence) {
            this.record = record;
            this.timelineValue = timelineValue;
            this.frameSequence = frameSequence;
        }
    }

    /**
     * One allocation handed out by {@link SlabAllocator#allocate(long, long)}: the slab memory to bind, and where
     * inside it the allocation lives. For an ordinary allocation this wraps the ledger's
     * {@link SlabPool.Allocation}; for a fixed-page allocation it wraps a {@link FixedPagePool.Allocation}; a
     * dedicated oversized slab has no ledger entry, so its offset is 0 and its size is the whole slab.
     */
    public static final class SlabAllocation {
        private final SlabAllocator owner;
        private final SlabRecord record;
        private final SlabPool.Allocation pooled;
        private final FixedPagePool.Allocation fixed;
        private boolean released;
        /** Caller site this allocation is attributed to in the owner's census. */
        private String site = "unspecified";

        /** The caller site this allocation is attributed to (see {@link SlabAllocator.SiteCensus}). */
        public String site() {
            return this.site;
        }

        SlabAllocation(SlabAllocator owner, SlabRecord record, SlabPool.Allocation pooled) {
            this(owner, record, pooled, null);
        }

        SlabAllocation(SlabAllocator owner, SlabRecord record, SlabPool.Allocation pooled,
                FixedPagePool.Allocation fixed) {
            this.owner = owner;
            this.record = record;
            this.pooled = pooled;
            this.fixed = fixed;
        }

        /** Whether this allocation is a fixed page of the 64 KiB staging class (see {@link FixedPagePool}). */
        public boolean fixedPage() {
            return this.fixed != null;
        }

        /** The allocator that created this allocation; the only allocator this allocation may be released to. */
        public SlabAllocator owner() {
            return this.owner;
        }

        /** The {@code VkDeviceMemory} of the slab holding this allocation. */
        public long deviceMemory() {
            return this.record.memory;
        }

        /** Byte offset of the allocation inside its slab. */
        public long offset() {
            if (this.fixed != null) {
                return this.fixed.offset();
            }
            return this.pooled != null ? this.pooled.offset() : 0L;
        }

        /** Size in bytes after rounding up to whole pages; the range actually reserved. */
        public long size() {
            if (this.fixed != null) {
                return this.fixed.size();
            }
            return this.pooled != null ? this.pooled.size() : this.record.size;
        }

        /**
         * Index of the backing slab. Ordinary slabs use the ledger's slab index; a dedicated oversized slab is
         * numbered above the ordinary range, starting at the allocator's slab cap, and a fixed-page slab is
         * numbered above that range plus {@link SlabAllocator#FIXED_SLAB_INDEX_BASE}.
         */
        public int slab() {
            return this.record.slabIndex;
        }
    }
}
