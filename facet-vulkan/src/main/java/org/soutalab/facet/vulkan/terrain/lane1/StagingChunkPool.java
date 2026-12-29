package org.soutalab.facet.vulkan.terrain.lane1;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.soutalab.facet.vulkan.VulkanContext;

import java.lang.foreign.MemorySegment;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.vkBindBufferMemory;
import static org.lwjgl.vulkan.VK10.vkCreateBuffer;
import static org.lwjgl.vulkan.VK10.vkDestroyBuffer;
import static org.lwjgl.vulkan.VK10.vkGetBufferMemoryRequirements;
import static org.lwjgl.vulkan.VK10.vkMapMemory;
import static org.lwjgl.vulkan.VK10.vkUnmapMemory;

/**
 * The pooled, persistently mapped staging buffer of the zero-copy terrain upload path
 * (final-form Step 5, probe {@code facet.terrain.zeroCopyStaging}): one host-visible,
 * host-coherent {@code VkBuffer} divided into fixed-size {@link StagingChunk}s, each
 * backing one section build at a time.
 * <p>
 * A mesh worker checks a chunk out and writes the section's slab payload straight into
 * its mapping; the render thread records {@code vkCmdCopyBuffer} runs from the chunk
 * into the device-local slabs and {@linkplain #retire retires} the chunk under the
 * submit sequence of the frame whose upload batch carries the copies. A retired chunk
 * is handed out again only after {@link #collectCompleted} observes that sequence in
 * the completed watermark (contract UO-2 - the same deferred-release discipline the
 * slab ranges themselves live under). A build that is dropped before its copies are
 * recorded returns its chunk through {@link #releaseUnused}, which is always safe:
 * nothing has read the chunk yet.
 * <p>
 * Exhaustion never blocks: {@link #acquire} returns {@code null} and the build keeps
 * the legacy {@code MeshBuffers} path, so a full pool degrades to the old upload cost
 * instead of deadlocking a worker against a drain that is itself waiting for workers
 * (UO-2's no-deadlock clause, discharged by fallback rather than by a blocking wait).
 * <p>
 * The pool exists only where the terrain slabs are device-local
 * ({@code DeviceLocalSlabSpace}); on host-visible UMA slabs the store's segment write
 * already is the single allowed copy, so no pool is created there.
 */
public final class StagingChunkPool implements AutoCloseable {

    /** Bytes per chunk: ~17k quads of worst-case columns (118 B/quad) fit one section. */
    public static final long DEFAULT_CHUNK_BYTES = 2L * 1024L * 1024L;
    /** Chunks in the pool: mesh workers plus the frames a retirement can span. */
    public static final int DEFAULT_CHUNK_COUNT = 24;

    private final long bufferHandle;
    private final long chunkBytes;
    private final StagingChunk[] chunks;
    private final Runnable closeAction;
    private volatile boolean closed;
    private boolean closeCompleted;
    private int activeWriters;
    private long completedWatermark = Long.MIN_VALUE;
    private long acquireCount;
    private long exhaustionCount;
    private long retireCount;
    private long releaseUnusedCount;

    private StagingChunkPool(long bufferHandle, MemorySegment mapped, long chunkBytes,
                             int chunkCount, Runnable closeAction) {
        if (chunkBytes <= 0L || (chunkBytes & 3L) != 0L) {
            throw new IllegalArgumentException("chunkBytes must be a positive multiple of 4: " + chunkBytes);
        }
        if (chunkCount < 1) {
            throw new IllegalArgumentException("chunkCount must be positive: " + chunkCount);
        }
        this.bufferHandle = bufferHandle;
        this.chunkBytes = chunkBytes;
        this.chunks = new StagingChunk[chunkCount];
        for (int i = 0; i < chunkCount; i++) {
            long offset = (long) i * chunkBytes;
            this.chunks[i] = new StagingChunk(this, i, offset, chunkBytes,
                    mapped.asSlice(offset, chunkBytes));
        }
        this.closeAction = closeAction;
    }

    /**
     * A pool over caller-supplied mapping (tests, and any future non-Vulkan backing):
     * {@code bufferHandle} is the handle copies will name as their source, {@code mapped}
     * must cover {@code chunkBytes * chunkCount} bytes.
     */
    public static StagingChunkPool overMemory(long bufferHandle, MemorySegment mapped,
                                              long chunkBytes, int chunkCount, Runnable closeAction) {
        if (mapped.byteSize() < chunkBytes * (long) chunkCount) {
            throw new IllegalArgumentException("mapped segment of " + mapped.byteSize()
                    + " bytes cannot hold " + chunkCount + " chunks of " + chunkBytes + " bytes");
        }
        return new StagingChunkPool(bufferHandle, mapped, chunkBytes, chunkCount, closeAction);
    }

    /**
     * Creates the pool's own persistently mapped {@code VkBuffer}: transfer-source,
     * host-visible and host-coherent (device-local preferred, so a ReBAR device keeps
     * the worker's writes in VRAM; without ReBAR the buffer is system RAM, which is
     * exactly the staging role). Render thread only (device work).
     *
     * @throws IllegalStateException when the buffer, its memory or the mapping cannot
     *                               be created - the caller treats staging as
     *                               unavailable and keeps the legacy path
     */
    public static StagingChunkPool create(VulkanContext context) {
        return create(context, DEFAULT_CHUNK_COUNT, DEFAULT_CHUNK_BYTES);
    }

    /** The sized form of {@link #create(VulkanContext)}. */
    public static StagingChunkPool create(VulkanContext context, int chunkCount, long chunkBytes) {
        long bytes = chunkBytes * (long) chunkCount;
        long buffer = VK_NULL_HANDLE;
        long memory = VK_NULL_HANDLE;
        long mapped = 0L;
        org.lwjgl.vulkan.VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo createInfo = VkBufferCreateInfo.calloc(stack).sType$Default()
                    .size(bytes)
                    .usage(VK_BUFFER_USAGE_TRANSFER_SRC_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer bufferHandle = stack.mallocLong(1);
            int result = vkCreateBuffer(device, createInfo, null, bufferHandle);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateBuffer(staging chunk pool, " + bytes
                        + " bytes) failed with VkResult " + result);
            }
            buffer = bufferHandle.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, buffer, requirements);
            int memoryType = context.memoryTypeIndexPreferring(requirements.memoryTypeBits(),
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT,
                    VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                    "a host-visible, host-coherent staging chunk pool of " + bytes + " bytes");
            VkMemoryAllocateInfo allocate = VkMemoryAllocateInfo.calloc(stack).sType$Default()
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType);
            LongBuffer memoryHandle = stack.mallocLong(1);
            result = VulkanContext.allocateMemory(device, allocate, memoryHandle, "stagingChunkPool");
            if (result != VK_SUCCESS) {
                vkDestroyBuffer(device, buffer, null);
                throw new IllegalStateException("vkAllocateMemory(staging chunk pool, "
                        + requirements.size() + " bytes) failed with VkResult " + result);
            }
            memory = memoryHandle.get(0);
            if (vkBindBufferMemory(device, buffer, memory, 0L) != VK_SUCCESS) {
                vkDestroyBuffer(device, buffer, null);
                VulkanContext.freeMemory(device, memory);
                throw new IllegalStateException("vkBindBufferMemory(staging chunk pool) failed");
            }
            PointerBuffer pointer = stack.mallocPointer(1);
            if (vkMapMemory(device, memory, 0L, bytes, 0, pointer) != VK_SUCCESS) {
                vkDestroyBuffer(device, buffer, null);
                VulkanContext.freeMemory(device, memory);
                throw new IllegalStateException("vkMapMemory(staging chunk pool) failed");
            }
            mapped = pointer.get(0);
        }
        final long poolBuffer = buffer;
        final long poolMemory = memory;
        MemorySegment segment = MemorySegment.ofAddress(mapped).reinterpret(bytes);
        return new StagingChunkPool(poolBuffer, segment, chunkBytes, chunkCount, () -> {
            vkUnmapMemory(device, poolMemory);
            vkDestroyBuffer(device, poolBuffer, null);
            VulkanContext.freeMemory(device, poolMemory);
        });
    }

    /** The {@code VkBuffer} handle every chunk's copies name as their source. */
    public long bufferHandle() {
        return bufferHandle;
    }

    /** Whether close has closed the pool to new acquisitions and writers. */
    public boolean isClosed() {
        return closed;
    }

    /** Bytes in one chunk. */
    public long chunkBytes() {
        return chunkBytes;
    }

    /** How many chunks the pool holds. */
    public int chunkCount() {
        return chunks.length;
    }

    /**
     * Checks one chunk out to a build, or returns {@code null} when every chunk is
     * checked out or retired (the caller then keeps the legacy path for that build).
     * Retired chunks whose stamp the last {@link #collectCompleted} already covered
     * are reclaimed inline first, so a caller that runs ahead of the frame's collect
     * still finds them.
     */
    public synchronized StagingChunk acquire() {
        if (closed) {
            return null;
        }
        reclaimLocked();
        for (StagingChunk chunk : chunks) {
            if (chunk.state == StagingChunk.State.FREE) {
                chunk.state = StagingChunk.State.CHECKED_OUT;
                acquireCount++;
                return chunk;
            }
        }
        exhaustionCount++;
        return null;
    }

    /**
     * Marks the start of a producer's write into a checked-out chunk. Close waits
     * for every begun write to end before freeing the mapped backing buffer, so a
     * worker's serializer never writes into an unmapped segment.
     *
     * @return false when the pool is already closing; the caller must not touch the chunk
     */
    public synchronized boolean beginWrite(StagingChunk chunk) {
        if (chunk == null || chunk.pool() != this) {
            throw new IllegalArgumentException("chunk does not belong to this pool");
        }
        if (closed) {
            return false;
        }
        if (chunk.state != StagingChunk.State.CHECKED_OUT) {
            throw new IllegalStateException("chunk " + chunk.index() + " write begun while "
                    + chunk.state + "; only a checked-out chunk can be written");
        }
        activeWriters++;
        return true;
    }

    /**
     * Marks the end of a producer's write into a chunk. {@return whether the pool is
     * still open; false means the close is waiting for this writer and will free the
     * backing buffer as soon as it returns}
     */
    public synchronized boolean endWrite(StagingChunk chunk) {
        if (chunk == null || chunk.pool() != this) {
            throw new IllegalArgumentException("chunk does not belong to this pool");
        }
        if (activeWriters <= 0) {
            throw new IllegalStateException("no active staging write to end");
        }
        activeWriters--;
        if (activeWriters == 0) {
            notifyAll();
        }
        return !closed;
    }

    /**
     * Returns a checked-out chunk whose copies were never recorded (a dropped build,
     * a refused upload): immediately reusable, because nothing has read it. After close
     * the backing mapping is already gone, so a late drop from an abandoned build is a
     * bookkeeping no-op instead of touching freed memory.
     */
    public synchronized void releaseUnused(StagingChunk chunk) {
        if (chunk == null || chunk.pool() != this) {
            throw new IllegalArgumentException("chunk does not belong to this pool");
        }
        if (closed) {
            if (chunk.state == StagingChunk.State.CHECKED_OUT) {
                chunk.state = StagingChunk.State.FREE;
                releaseUnusedCount++;
            }
            return;
        }
        if (chunk.state != StagingChunk.State.CHECKED_OUT) {
            throw new IllegalStateException("chunk " + chunk.index() + " released unused while "
                    + chunk.state + "; only a checked-out chunk can come back this way");
        }
        chunk.state = StagingChunk.State.FREE;
        releaseUnusedCount++;
    }

    /**
     * Retires a checked-out chunk whose copies have been recorded: it becomes
     * reusable only once {@code stamp} is covered by the completed watermark
     * (contract UO-2 - never at record time, which would let a later build
     * overwrite bytes the GPU is still copying out of).
     */
    public synchronized void retire(StagingChunk chunk, long stamp) {
        if (chunk == null || chunk.pool() != this) {
            throw new IllegalArgumentException("chunk does not belong to this pool");
        }
        if (closed) {
            // The pool has been torn down and its mapping freed; a late GPU retirement
            // has nothing left to protect and must not fail the teardown callback.
            return;
        }
        if (chunk.state != StagingChunk.State.CHECKED_OUT) {
            throw new IllegalStateException("chunk " + chunk.index() + " retired while "
                    + chunk.state + "; only a checked-out chunk can retire");
        }
        chunk.state = StagingChunk.State.RETIRED;
        chunk.retireStamp = stamp;
        retireCount++;
    }

    /**
     * Advances the completed watermark and frees every retired chunk it covers.
     * Called with the frame scheduler's completed sequence, the same watermark the
     * slab ranges are collected under. A watermark never moves backwards.
     */
    public synchronized void collectCompleted(long watermark) {
        if (watermark > completedWatermark) {
            completedWatermark = watermark;
        }
        reclaimLocked();
    }

    private void reclaimLocked() {
        for (StagingChunk chunk : chunks) {
            if (chunk.state == StagingChunk.State.RETIRED && chunk.retireStamp <= completedWatermark) {
                chunk.state = StagingChunk.State.FREE;
            }
        }
    }

    /** Chunks currently checked out or retired (not available to a new build). */
    public synchronized int inUseCount() {
        int count = 0;
        for (StagingChunk chunk : chunks) {
            if (chunk.state != StagingChunk.State.FREE) {
                count++;
            }
        }
        return count;
    }

    /** Builds that checked a chunk out. */
    public synchronized long acquireCount() {
        return acquireCount;
    }

    /** Builds that found the pool empty and kept the legacy path. */
    public synchronized long exhaustionCount() {
        return exhaustionCount;
    }

    /** Chunks retired under a submit sequence. */
    public synchronized long retireCount() {
        return retireCount;
    }

    /** Chunks returned unused (dropped builds and refused uploads). */
    public synchronized long releaseUnusedCount() {
        return releaseUnusedCount;
    }

    /** One-line pool state for run reports. */
    public synchronized String summary() {
        return "chunks=" + chunks.length + " inUse=" + inUseCount()
                + " acquired=" + acquireCount + " exhausted=" + exhaustionCount
                + " retired=" + retireCount + " releasedUnused=" + releaseUnusedCount
                + " watermark=" + (completedWatermark == Long.MIN_VALUE ? "none" : completedWatermark);
    }

    /**
     * Destroys the backing buffer. The owner must have drained the queue first (the
     * frontend's teardown order already waits for the device to go idle before it
     * closes the slab spaces this pool feeds).
     */
    @Override
    public void close() {
        boolean interrupted = false;
        synchronized (this) {
            if (closed) {
                while (!closeCompleted) {
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            closed = true;
            while (activeWriters > 0) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        try {
            if (closeAction != null) {
                closeAction.run();
            }
        } finally {
            synchronized (this) {
                closeCompleted = true;
                notifyAll();
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
