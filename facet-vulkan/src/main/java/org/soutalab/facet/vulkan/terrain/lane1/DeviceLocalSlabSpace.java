package org.soutalab.facet.vulkan.terrain.lane1;

import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.vulkan.VulkanBuffer;
import org.soutalab.facet.vulkan.VulkanContext;

import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;

/**
 * A {@link SlabSpace} backed by a {@code DEVICE_LOCAL} {@link VulkanBuffer} for discrete GPUs
 * without ReBAR ({@link org.soutalab.facet.vulkan.hal.VulkanMemoryProfile#DGPU_STAGED}).
 *
 * <p>Writes land in CPU-side staging and {@link #flushRange(long, long)} enqueues a
 * batched async {@code vkCmdCopyBuffer} via {@link VulkanContext#uploadToBuffer} (flushed once per
 * frame before draws), keeping every Lane 1 terrain vertex pull in fast device-local VRAM instead
 * of traversing PCIe.
 *
 * <p>D-5 (q-facet-v040-0157): the original shape kept a full-capacity CPU shadow mirror of every
 * slab (96+192+160 = 448 MiB of native memory regardless of residency) and every flush copied
 * out of it. A space created with {@code transientStaging} instead backs each {@link #segment}
 * call with a staging chunk sized to that call and drops the chunk at {@link #flushRange}: in
 * every current flow a range is written in full, optionally read back within the same upload
 * (face bucketing, the watched-section census), flushed, and never read again, so a persistent
 * mirror of it buys nothing. The transient path is taken only for 4-byte aligned ranges, where
 * flushRange's alignment expansion is the identity; anything else falls back to the persistent
 * shadow, which is then allocated lazily on first use. Since q-facet-v040-0189 every terrain
 * space is transient: TerrainSectionStore allocates every aux column 4-byte aligned with
 * 4-byte-multiple sizes (the mc_Entity column was the last 2-byte holdout), so the aux slab's
 * 160 MiB mirror is gone as well and the shadow fallback survives only as a safety net for
 * ranges outside the discipline, which no current column produces.
 */
public final class DeviceLocalSlabSpace implements SlabSpace, AutoCloseable {

    private final VulkanContext context;
    private final VulkanBuffer deviceBuffer;
    private final boolean transientStaging;
    private final long capacity;
    private Arena shadowArena;
    private MemorySegment shadow;
    // Transient staging ledger, keyed by slab offset: segment() files a chunk
    // and flushRange() probes/removes it on every staged terrain upload range,
    // so the tables are primitive-keyed (no Long box per probe) and the
    // address table primitive-valued too. A stored address is never 0
    // (segment() throws when the allocation returns 0), so 0 is the exact
    // absent answer put/remove hand back, replacing the old null checks.
    private final Long2LongOpenHashMap stagingAddresses = new Long2LongOpenHashMap();
    private final Long2ObjectOpenHashMap<MemorySegment> stagingSegments = new Long2ObjectOpenHashMap<>();
    private final LongArrayList retiredAddresses = new LongArrayList();

    public DeviceLocalSlabSpace(VulkanContext context, long capacityBytes) {
        this(context, capacityBytes, false);
    }

    public DeviceLocalSlabSpace(VulkanContext context, long capacityBytes, boolean transientStaging) {
        this.context = context;
        this.capacity = capacityBytes;
        this.transientStaging = transientStaging;
        this.deviceBuffer = new VulkanBuffer(context, capacityBytes,
                VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_DST_BIT
                        | VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        if (!transientStaging) {
            this.shadowArena = Arena.ofShared();
            this.shadow = shadowArena.allocate(capacityBytes, 16L);
        }
    }

    @Override
    public long capacity() {
        return capacity;
    }

    private MemorySegment shadow() {
        if (shadow == null) {
            shadowArena = Arena.ofShared();
            shadow = shadowArena.allocate(capacity, 16L);
        }
        return shadow;
    }

    @Override
    public MemorySegment segment(long offset, long length) {
        if (offset < 0L || length < 0L || offset + length > capacity) {
            throw new IndexOutOfBoundsException("range [" + offset + ", +" + length
                    + ") is outside the device-local slab space of " + capacity + " bytes");
        }
        if (transientStaging && (offset & 3L) == 0L && (length & 3L) == 0L && length > 0L) {
            // Use direct native allocation instead of Arena.ofShared(): closing a shared Arena
            // triggers a global JVM thread-local handshake safepoint on every chunk upload.
            long addr = MemoryUtil.nmemAlignedAlloc(16L, length);
            if (addr == 0L) {
                throw new OutOfMemoryError("nmemAlignedAlloc(" + length + ") failed for transient terrain staging");
            }
            MemorySegment segment = MemorySegment.ofAddress(addr).reinterpret(length);
            long previous = stagingAddresses.put(offset, addr);
            stagingSegments.put(offset, segment);
            if (previous != 0L) {
                // A range re-segmented before its flush: the earlier chunk's segment may
                // still be referenced by its writer, so it is retired at close() instead.
                retiredAddresses.add(previous);
            }
            return segment;
        }
        return shadow().asSlice(offset, length);
    }

    /**
     * A transient space has no persistent CPU mirror: after {@link #flushRange} drops the
     * per-range chunk the bytes exist only in device memory, so a read-back cannot hand out a
     * stored CPU view and refuses with {@code null} instead of calling {@link #segment(long, long)}
     * (which would allocate a fresh uninitialized chunk and file it in the staging ledger
     * without a flush, leaking it and feeding garbage to the census). A non-transient space
     * still serves its persistent shadow mirror.
     */
    @Override
    public MemorySegment readSegment(long offset, long length) {
        if (offset < 0L || length < 0L || offset + length > capacity) {
            throw new IndexOutOfBoundsException("range [" + offset + ", +" + length
                    + ") is outside the device-local slab space of " + capacity + " bytes");
        }
        if (transientStaging) {
            return null;
        }
        return shadow().asSlice(offset, length);
    }

    @Override
    public void flushRange(long offset, long length) {
        if (length <= 0L) {
            return;
        }
        if (offset < 0L || offset + length > capacity) {
            throw new IndexOutOfBoundsException("flush range [" + offset + ", +" + length
                    + ") is outside the device-local slab space of " + capacity + " bytes");
        }
        // vkCmdCopyBuffer / VulkanContext.uploadToBuffer requires 4-byte aligned destinationOffset
        // and pads length up to a multiple of 4. Expand to enclosing 4-byte boundaries in the
        // complete CPU shadow so a range outside the 4-byte discipline never throws or
        // overwrites neighboring bytes with zero padding. (Every current terrain column is
        // inside the discipline, so this expansion is the identity in practice.)
        long alignedStart = offset & ~3L;
        long alignedEnd = Math.min(capacity, (offset + length + 3L) & ~3L);
        long alignedLength = alignedEnd - alignedStart;
        MemorySegment staging = stagingSegments.get(offset);
        if (staging != null && alignedStart == offset && alignedEnd == offset + length) {
            // Transient path: upload out of the per-segment chunk, then drop it. The chunk is
            // removed before the upload is enqueued so a re-entrant flush cannot reuse it; the
            // upload itself copies out of the chunk synchronously into the upload ring
            // (VulkanContext.uploadToBuffer memCopy), so freeing the chunk afterwards is safe.
            stagingSegments.remove(offset);
            long addr = stagingAddresses.remove(offset);
            try {
                context.uploadToBuffer(deviceBuffer, offset, staging.address(), length, 0);
            } finally {
                if (addr != 0L) {
                    MemoryUtil.nmemAlignedFree(addr);
                }
            }
            return;
        }
        context.uploadToBuffer(deviceBuffer, alignedStart, shadow().address() + alignedStart, alignedLength, 0);
    }

    @Override
    public long bufferHandle() {
        return deviceBuffer.buffer();
    }

    /**
     * The backing buffer object itself, for producers that record copies into this
     * space through {@link VulkanContext#uploadFromBuffer} (the zero-copy staging
     * path, final-form Step 5): the context resolves the handle at flush time, like
     * every other batched upload destination.
     */
    public VulkanBuffer deviceBuffer() {
        return deviceBuffer;
    }

    /** The context this space uploads through (the staged path records its copies there). */
    public VulkanContext context() {
        return context;
    }

    @Override
    public long bufferBaseOffset() {
        return 0L;
    }

    @Override
    public void close() {
        deviceBuffer.delete();
        for (LongIterator it = stagingAddresses.values().iterator(); it.hasNext(); ) {
            MemoryUtil.nmemAlignedFree(it.nextLong());
        }
        stagingAddresses.clear();
        stagingSegments.clear();
        for (LongIterator it = retiredAddresses.iterator(); it.hasNext(); ) {
            MemoryUtil.nmemAlignedFree(it.nextLong());
        }
        retiredAddresses.clear();
        if (shadowArena != null) {
            shadowArena.close();
        }
    }
}
