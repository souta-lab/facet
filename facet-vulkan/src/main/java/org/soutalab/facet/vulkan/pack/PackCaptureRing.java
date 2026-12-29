/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.shader.PackVertexRepack;

/**
 * The off-heap byte ring behind the exclusive Lane 2 capture (final-form Step 4,
 * NEON-FINALFORM-2026-12-08): while a capture session is armed exclusive, every
 * captured input's vertex bytes are copied exactly once - game memory straight
 * into this ring, native to native - and its payload facts are appended to the
 * SoA metadata arrays beside the bytes. No {@code byte[]} is allocated at capture
 * time and no {@link Lane2CaptureSession.Payload} is built; the session
 * materializes a payload from the ring only when a window first asks for it, and
 * memoizes it from then on.
 *
 * <p>Entries are append-only within a frame and addressed by their sequential
 * index, which the session keeps equal to {@code capture id - 1}: the ring is
 * reset at the capture's open, entries land in capture order, and the ledger's
 * ids are sequential from 1, so the alignment needs no side table. The byte
 * store grows by doubling (native realloc) and is reused across frames; the
 * metadata arrays grow the same way on the heap side (they are plain arrays,
 * grown rarely and never per input once warm).
 *
 * <p>Matrices are copied into the SoA float arrays at append time - the caller's
 * arrays are the recorder's live mirrors and may change with the next draw - and
 * copied back out on materialization, so a materialized payload owns its matrices
 * exactly as a legacy payload owns its clones. The {@link PackVertexRepack.DrawConstants}
 * reference is carried as-is: the legacy capture constructs the same small object
 * at the seat and hands it over, so carrying it is not a new allocation shape.
 *
 * <p>The producer fills one ring per frame slot. After sealing, the pack worker
 * can read that slot while the producer fills another. The coordinator waits for
 * recording before reuse or {@link #close()}.
 */
public final class PackCaptureRing {

    private static final int INITIAL_BYTE_CAPACITY = 1 << 20;
    private static final int INITIAL_ENTRY_CAPACITY = 256;
    private static final java.lang.foreign.MemorySegment EMPTY_SEGMENT =
            java.lang.foreign.MemorySegment.ofArray(new byte[0]);

    private long address;
    private int byteCapacity;
    private int byteSize;

    private int entryCount;
    private int[] byteOffsets = new int[0];
    private int[] byteLengths = new int[0];
    private int[] formatIds = new int[0];
    private int[] drawModes = new int[0];
    private float[] modelViews = new float[0];
    private float[] projections = new float[0];
    private long[] textureViews = new long[0];
    private long[] textureSamplers = new long[0];
    private int[] entityIds = new int[0];
    private int[] blockEntityIds = new int[0];
    private int[] renderedItemIds = new int[0];
    private boolean[] players = new boolean[0];
    private PackVertexRepack.DrawConstants[] constants = new PackVertexRepack.DrawConstants[0];
    private java.lang.foreign.MemorySegment[] segments =
            new java.lang.foreign.MemorySegment[0];

    /**
     * Appends one captured input: copies {@code byteLength} bytes out of
     * {@code sourceAddress} into the ring and records the payload facts in the
     * SoA arrays. A zero length (or a null source address) records an empty byte
     * span, the ring form of the legacy capture's empty {@code byte[]}.
     *
     * @return the entry's sequential index (the session's {@code capture id - 1})
     */
    public int appendEntry(long sourceAddress, int byteLength, int formatId, int drawMode,
                           float[] modelView, float[] projection,
                           long textureView, long textureSampler, int entityId,
                           int blockEntityId,
                           PackVertexRepack.DrawConstants constants, boolean player,
                           int renderedItemId) {
        int index = this.entryCount;
        ensureEntryCapacity(index + 1);
        int offset = this.byteSize;
        if (byteLength > 0 && sourceAddress != 0L) {
            ensureByteCapacity(offset + byteLength);
            MemoryUtil.memCopy(sourceAddress, this.address + offset, byteLength);
            this.byteSize = offset + byteLength;
        } else {
            byteLength = 0;
        }
        this.byteOffsets[index] = offset;
        this.byteLengths[index] = byteLength;
        this.formatIds[index] = formatId;
        this.drawModes[index] = drawMode;
        System.arraycopy(modelView, 0, this.modelViews, index * 16, 16);
        System.arraycopy(projection, 0, this.projections, index * 16, 16);
        this.textureViews[index] = textureView;
        this.textureSamplers[index] = textureSampler;
        this.entityIds[index] = entityId;
        this.blockEntityIds[index] = blockEntityId;
        this.renderedItemIds[index] = renderedItemId;
        this.players[index] = player;
        this.constants[index] = constants;
        this.segments[index] = byteLength > 0
                ? java.lang.foreign.MemorySegment.ofAddress(this.address + offset)
                        .reinterpret(byteLength)
                : null;
        this.entryCount = index + 1;
        return index;
    }

    /** How many entries the ring currently holds. */
    public int entryCount() {
        return this.entryCount;
    }

    /** How many vertex bytes the ring currently holds. */
    public int byteSize() {
        return this.byteSize;
    }

    /** The native address of one entry's bytes, or 0 for an empty/out-of-range entry. */
    public long entryAddress(int index) {
        return index >= 0 && index < this.entryCount && this.byteLengths[index] > 0
                ? this.address + this.byteOffsets[index] : 0L;
    }

    /** One entry's byte length (0 for an out-of-range index). */
    public int entryByteLength(int index) {
        return index >= 0 && index < this.entryCount ? this.byteLengths[index] : 0;
    }

    /**
     * One entry's bytes as a native segment view over the ring's store - the
     * direct input the repack and its cache consume without a heap copy (H5,
     * q-facet-v040-0892). The view is cached per entry, so repeated reads of
     * the same entry state return the same instance. The view aliases the ring:
     * it is valid only until the ring is reset or grown, which is exactly the
     * consuming window's lifetime (entries are consumed within their capture
     * frame); growth rebuilds every view over the ring's current address. An
     * empty or out-of-range entry answers one shared zero-length segment.
     */
    public java.lang.foreign.MemorySegment entrySegment(int index) {
        if (index < 0 || index >= this.entryCount || this.byteLengths[index] <= 0) {
            return EMPTY_SEGMENT;
        }
        return this.segments[index];
    }

    /**
     * Copies one entry's bytes into a fresh {@code byte[]} - the materialization
     * the session performs the first time a window asks for the payload. This is
     * the only place the ring's bytes return to the heap, and it happens at most
     * once per entry (the session memoizes the payload it builds from it).
     */
    public byte[] copyEntryBytes(int index) {
        int length = entryByteLength(index);
        if (length <= 0) {
            return new byte[0];
        }
        byte[] out = new byte[length];
        MemoryUtil.memByteBuffer(this.address + this.byteOffsets[index], length).get(out);
        return out;
    }

    /** One entry's model view, copied out (the materialized payload owns the copy). */
    public float[] copyEntryModelView(int index) {
        float[] out = new float[16];
        System.arraycopy(this.modelViews, index * 16, out, 0, 16);
        return out;
    }

    /** One entry's projection, copied out (the materialized payload owns the copy). */
    public float[] copyEntryProjection(int index) {
        float[] out = new float[16];
        System.arraycopy(this.projections, index * 16, out, 0, 16);
        return out;
    }

    /**
     * Copies one entry's model view into the caller's array (zero-copy read
     * migration, audit Step 4 finding 4): the consumer supplies the scratch, so
     * reading the matrix allocates nothing and the ring keeps ownership.
     */
    public void modelViewInto(int index, float[] dest) {
        System.arraycopy(this.modelViews, index * 16, dest, 0, 16);
    }

    /** The projection twin of {@link #modelViewInto(int, float[])}. */
    public void projectionInto(int index, float[] dest) {
        System.arraycopy(this.projections, index * 16, dest, 0, 16);
    }

    /** One element of one entry's model view, read in place (no copy at all). */
    public float modelViewElement(int index, int element) {
        return this.modelViews[index * 16 + element];
    }

    public int entryFormatId(int index) {
        return this.formatIds[index];
    }

    public int entryDrawMode(int index) {
        return this.drawModes[index];
    }

    public long entryTextureView(int index) {
        return this.textureViews[index];
    }

    public long entryTextureSampler(int index) {
        return this.textureSamplers[index];
    }

    public int entryEntityId(int index) {
        return this.entityIds[index];
    }

    public int entryBlockEntityId(int index) {
        return this.blockEntityIds[index];
    }

    public int entryRenderedItemId(int index) {
        return this.renderedItemIds[index];
    }

    public boolean entryPlayer(int index) {
        return this.players[index];
    }

    public PackVertexRepack.DrawConstants entryConstants(int index) {
        return this.constants[index];
    }

    /** Empties the ring for the next capture, retaining both stores' capacities. */
    public void reset() {
        this.byteSize = 0;
        this.entryCount = 0;
        java.util.Arrays.fill(this.segments, null);
    }

    /** Frees the native byte store. The ring must not be used afterwards. */
    public void close() {
        if (this.address != 0L) {
            MemoryUtil.nmemFree(this.address);
            this.address = 0L;
            this.byteCapacity = 0;
        }
        this.byteSize = 0;
        this.entryCount = 0;
        java.util.Arrays.fill(this.segments, null);
    }

    private void ensureByteCapacity(int needed) {
        if (needed <= this.byteCapacity) {
            return;
        }
        int grown = this.byteCapacity == 0 ? INITIAL_BYTE_CAPACITY : this.byteCapacity;
        while (grown < needed) {
            grown *= 2;
        }
        this.address = this.address == 0L
                ? MemoryUtil.nmemAlloc(grown)
                : MemoryUtil.nmemRealloc(this.address, grown);
        if (this.address == 0L) {
            throw new OutOfMemoryError("PackCaptureRing byte store: native allocation of "
                    + grown + " bytes failed");
        }
        this.byteCapacity = grown;
        for (int i = 0; i < this.entryCount; i++) {
            int length = this.byteLengths[i];
            this.segments[i] = length > 0
                    ? java.lang.foreign.MemorySegment.ofAddress(this.address + this.byteOffsets[i])
                            .reinterpret(length)
                    : null;
        }
    }

    private void ensureEntryCapacity(int needed) {
        if (needed <= this.byteOffsets.length) {
            return;
        }
        int grown = this.byteOffsets.length == 0 ? INITIAL_ENTRY_CAPACITY : this.byteOffsets.length;
        while (grown < needed) {
            grown *= 2;
        }
        this.byteOffsets = java.util.Arrays.copyOf(this.byteOffsets, grown);
        this.byteLengths = java.util.Arrays.copyOf(this.byteLengths, grown);
        this.formatIds = java.util.Arrays.copyOf(this.formatIds, grown);
        this.drawModes = java.util.Arrays.copyOf(this.drawModes, grown);
        this.modelViews = java.util.Arrays.copyOf(this.modelViews, grown * 16);
        this.projections = java.util.Arrays.copyOf(this.projections, grown * 16);
        this.textureViews = java.util.Arrays.copyOf(this.textureViews, grown);
        this.textureSamplers = java.util.Arrays.copyOf(this.textureSamplers, grown);
        this.entityIds = java.util.Arrays.copyOf(this.entityIds, grown);
        this.blockEntityIds = java.util.Arrays.copyOf(this.blockEntityIds, grown);
        this.renderedItemIds = java.util.Arrays.copyOf(this.renderedItemIds, grown);
        this.players = java.util.Arrays.copyOf(this.players, grown);
        this.constants = java.util.Arrays.copyOf(this.constants, grown);
        this.segments = java.util.Arrays.copyOf(this.segments, grown);
    }
}
