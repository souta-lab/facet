package org.soutalab.facet.vulkan.terrain.lane1;

import java.lang.foreign.MemorySegment;

/**
 * One slice of a {@link StagingChunkPool}'s persistently mapped staging buffer: the write
 * target of one section build on the zero-copy terrain upload path (final-form Step 5,
 * probe {@code facet.terrain.zeroCopyStaging}).
 * <p>
 * A chunk is owned by exactly one build at a time. The owning mesh worker writes the
 * section's slab payload into {@link #segment()} while the chunk is checked out; the
 * render thread then records {@code vkCmdCopyBuffer} runs out of it (never a CPU copy)
 * and retires the chunk under the frame's submit sequence. The chunk returns to the
 * pool only once that sequence has completed (contract UO-2): a chunk the GPU may
 * still be reading is never handed to another build.
 * <p>
 * State transitions are driven exclusively by the owning pool, under its monitor;
 * the segment itself is written by the owning worker without the monitor, the
 * hand-off being ordered by the pool checkout and the build future's completion.
 */
public final class StagingChunk {

    /** Lifecycle states; transitions happen only through {@link StagingChunkPool}. */
    enum State {
        FREE,
        /** Checked out to one build (being written, filled, or awaiting its drain). */
        CHECKED_OUT,
        /** Copies out of this chunk were recorded; reusable once the stamp completes. */
        RETIRED
    }

    private final StagingChunkPool pool;
    private final int index;
    private final long offset;
    private final long capacity;
    private final MemorySegment segment;
    State state = State.FREE;
    long retireStamp;

    StagingChunk(StagingChunkPool pool, int index, long offset, long capacity, MemorySegment segment) {
        this.pool = pool;
        this.index = index;
        this.offset = offset;
        this.capacity = capacity;
        this.segment = segment;
    }

    /** The owning pool (disposition goes through it, never directly). */
    public StagingChunkPool pool() {
        return pool;
    }

    /** This chunk's slot index inside the pool. */
    public int index() {
        return index;
    }

    /** Byte offset of this chunk inside the pool's {@code VkBuffer}. */
    public long offset() {
        return offset;
    }

    /** Usable bytes in this chunk. */
    public long capacity() {
        return capacity;
    }

    /** The {@code VkBuffer} handle backing the whole pool. */
    public long bufferHandle() {
        return pool.bufferHandle();
    }

    /**
     * The writable mapped view of this chunk. Valid only while the chunk is checked
     * out to the caller (or, for readback within the same upload, while the upload
     * that consumed it is still being assembled on the render thread).
     */
    public MemorySegment segment() {
        return segment;
    }
}
