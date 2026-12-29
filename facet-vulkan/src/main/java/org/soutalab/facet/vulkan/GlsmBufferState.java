package org.soutalab.facet.vulkan;

import java.nio.ByteBuffer;

/**
 * GLSM stage 3, GAP-ST-2 (census S-3, plus S-5 pixel store and the S-24 readable-range
 * record as its in-count sub-parts, and the Q-7 map answers that read this storage):
 * the owner of buffer bindings and buffer storage.
 * <p>
 * Bindings keep the stub's flat shape (target constants are dense, well under 0x10000;
 * index 0 = unbound name 0). Storage is the same name -&gt; ByteBuffer store the stub's
 * BufferStorageRecord operates on; the record class keeps working on the map this owner
 * hands out, so the move changes ownership, not the storage mechanics. Pixel-store state
 * (S-5) and the readable-range record (S-24, the decode basis ReadableMemoryRanges reads)
 * move with it because every consumer of both is a buffer/pixel transfer.
 */
public final class GlsmBufferState {
    private static final int FLAT_MAP_SIZE = 0x10000;
    private static final GlsmBufferState CURRENT = new GlsmBufferState();

    public static GlsmBufferState current() { return CURRENT; }

    private final int[] bindings = new int[FLAT_MAP_SIZE];
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<ByteBuffer> store =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<ByteBuffer>();
    /**
     * Per-name content generations, bumped by every write the mirror routes make to a
     * name's storage (respec, sub-data write, map flush). The resource store's mirror
     * adoption is a point-in-time copy; the generation is the freshness signal that
     * tells it the copy went stale, the same role the native buffers' invalidation
     * hook plays for their adoptions.
     */
    private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap generations =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    /**
     * Per-name respec generations, bumped ONLY by {@code BufferStorageRecord.bufferDataFor} -
     * the one producer that redefines a buffer's size and contents wholesale. The resource
     * store's mirror adoption reads this beside {@link #generations}: a content generation
     * that advanced without a respec is a same-size rewrite the adoption can repair by
     * copying only the dirty range, while a respec (or a size change) still owes the full
     * re-adoption (shadow-diff-sync ruling, 2026-12-01).
     */
    private final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap respecGenerations =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    /**
     * The accumulated dirty envelope per name since the adoption last consumed it:
     * {@code {start, end}} as an envelope over every ranged write recorded, or the
     * {@link #DIRTY_FULL} sentinel when a write whose extent the recorder cannot name
     * (a respec, an unmap flush, a whole-storage replacement) makes the whole buffer
     * dirty. The envelope is an over-approximation by construction - it may cover bytes
     * no write touched, never the reverse - so a consumer copying exactly it misses
     * nothing.
     */
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]> dirtyRanges =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]>();
    /** Dirty-envelope sentinel: the whole buffer is dirty. */
    private static final long[] DIRTY_FULL = new long[] {0L, -1L};
    /**
     * Readable ranges per buffer name: {address, length} pairs, S-24. Primitive-keyed like
     * every sibling table in this owner (#1822 seat 86): the boxed map allocated an
     * {@code Integer} for any name past the cache on each record, read and - through
     * {@link #removeStorage} - every buffer deletion, recorded range or not. A range is
     * never stored null, so absent still answers null exactly as the boxed table did.
     */
    private final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]> readableRanges =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<long[]>();

    // Pixel store (S-5), at GL's initial values as the stub records them.
    private int unpackAlignment = 4;
    private int unpackRowLength;
    private int unpackSkipPixels, unpackSkipRows;
    private int unpackImageHeight, unpackSkipImages;
    private boolean unpackSwapBytes, unpackLsbFirst;
    private int packAlignment = 4;
    private int packRowLength;
    private int packSkipPixels, packSkipRows;
    private int packImageHeight, packSkipImages;
    private boolean packSwapBytes, packLsbFirst;

    private long version;

    private GlsmBufferState() {
    }

    public void bind(int target, int name) {
        if (target < 0 || target >= FLAT_MAP_SIZE) return;
        if (this.bindings[target] != name) {
            this.bindings[target] = name;
            this.version++;
        }
    }

    public int bound(int target) {
        return target >= 0 && target < FLAT_MAP_SIZE ? this.bindings[target] : 0;
    }

    /** The live storage map BufferStorageRecord operates on (the stub's fastutil shape). */
    public it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<ByteBuffer> store() { return this.store; }

    public void putStorage(int name, ByteBuffer buffer) {
        this.store.put(name, buffer);
        this.version++;
        noteStorageWrite(name);
    }

    public ByteBuffer storage(int name) { return this.store.get(name); }

    /** The content generation of {@code name}'s storage: 0 until the first recorded write. */
    public int generation(int name) { return this.generations.get(name); }

    /**
     * Records a write to {@code name}'s storage, so adopted copies of it read as stale.
     * The write's extent is not named, so the dirty envelope goes full-range: a consumer
     * repairing the adoption copies the whole buffer rather than risk missing bytes.
     * Every producer that cannot name its range - respec, unmap flush, whole-storage
     * replacement - lands here, which is what makes the differential path miss-free.
     */
    public void noteStorageWrite(int name) {
        this.generations.put(name, this.generations.get(name) + 1);
        this.dirtyRanges.put(name, DIRTY_FULL);
        this.version++;
    }

    /**
     * Records a write to {@code name}'s storage over {@code [offset, offset + length)}:
     * the generation advances and the dirty envelope grows to cover the range, so the
     * adoption's next repair copies only the envelope instead of the whole buffer.
     */
    public void noteStorageWrite(int name, long offset, long length) {
        this.generations.put(name, this.generations.get(name) + 1);
        if (length > 0L) {
            long[] envelope = this.dirtyRanges.get(name);
            if (envelope == null) {
                this.dirtyRanges.put(name, new long[] {offset, offset + length});
            } else if (envelope != DIRTY_FULL) {
                envelope[0] = Math.min(envelope[0], offset);
                envelope[1] = Math.max(envelope[1], offset + length);
            }
        } else {
            this.dirtyRanges.put(name, DIRTY_FULL);
        }
        this.version++;
    }

    /** Records a respec of {@code name}: its size/contents were redefined wholesale. */
    public void noteRespec(int name) {
        this.respecGenerations.put(name, this.respecGenerations.get(name) + 1);
        this.version++;
    }

    /** The respec generation of {@code name}'s storage: 0 until the first recorded respec. */
    public int respecGeneration(int name) { return this.respecGenerations.get(name); }

    /**
     * {@return and clears the dirty envelope accumulated for {@code name} since the last
     * consumption}: {@code {start, end}} for a ranged envelope, {@code {0, -1}} when a
     * full-range write was recorded, or null when nothing was recorded. The resource
     * store's mirror adoption is the one consumer: it calls this exactly when it brings
     * its copy current with the generation it adopts, so the next envelope starts empty.
     */
    public long[] consumeDirtyRange(int name) {
        return this.dirtyRanges.remove(name);
    }

    public ByteBuffer removeStorage(int name) {
        ByteBuffer removed = this.store.remove(name);
        this.readableRanges.remove(name);
        this.generations.remove(name);
        this.respecGenerations.remove(name);
        this.dirtyRanges.remove(name);
        if (removed != null) this.version++;
        return removed;
    }

    public void readableRange(int name, long address, long length) {
        this.readableRanges.put(name, new long[] {address, length});
    }

    /** @return {address, length} for the name, or null when no range was recorded. */
    public long[] readableRange(int name) { return this.readableRanges.get(name); }

    /**
     * Records a pixel-store value. The sixteen GL pixel-store pnames are all tracked; an
     * alignment outside 1/2/4/8, a negative length/skip, or a boolean outside 0/1 is refused
     * with GL_INVALID_VALUE and leaves the previously stored value untouched. Unknown pnames
     * are ignored.
     *
     * @return whether the value was accepted
     */
    public boolean pixelStore(int pname, int value) {
        if (!org.soutalab.facet.glcompat.states.PixelStoreState.isKnownPname(pname)) {
            return true;
        }
        if (!org.soutalab.facet.glcompat.states.PixelStoreState.isValidParam(pname, value)) {
            org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR.recordError(0x0501); // GL_INVALID_VALUE
            return false;
        }
        switch (pname) {
            case 0x0CF0: this.unpackSwapBytes = value != 0; break; // GL_UNPACK_SWAP_BYTES
            case 0x0CF1: this.unpackLsbFirst = value != 0; break; // GL_UNPACK_LSB_FIRST
            case 0x0CF2: this.unpackRowLength = value; break; // GL_UNPACK_ROW_LENGTH
            case 0x0CF3: this.unpackSkipRows = value; break; // GL_UNPACK_SKIP_ROWS
            case 0x0CF4: this.unpackSkipPixels = value; break; // GL_UNPACK_SKIP_PIXELS
            case 0x0CF5: this.unpackAlignment = value; break; // GL_UNPACK_ALIGNMENT
            case 0x806D: this.unpackSkipImages = value; break; // GL_UNPACK_SKIP_IMAGES
            case 0x806E: this.unpackImageHeight = value; break; // GL_UNPACK_IMAGE_HEIGHT
            case 0x0D00: this.packSwapBytes = value != 0; break; // GL_PACK_SWAP_BYTES
            case 0x0D01: this.packLsbFirst = value != 0; break; // GL_PACK_LSB_FIRST
            case 0x0D02: this.packRowLength = value; break; // GL_PACK_ROW_LENGTH
            case 0x0D03: this.packSkipRows = value; break; // GL_PACK_SKIP_ROWS
            case 0x0D04: this.packSkipPixels = value; break; // GL_PACK_SKIP_PIXELS
            case 0x0D05: this.packAlignment = value; break; // GL_PACK_ALIGNMENT
            case 0x806B: this.packSkipImages = value; break; // GL_PACK_SKIP_IMAGES
            case 0x806C: this.packImageHeight = value; break; // GL_PACK_IMAGE_HEIGHT
            default: return true;
        }
        this.version++;
        return true;
    }

    public int unpackAlignment() { return this.unpackAlignment; }
    public int unpackRowLength() { return this.unpackRowLength; }
    public int unpackSkipPixels() { return this.unpackSkipPixels; }
    public int unpackSkipRows() { return this.unpackSkipRows; }

    /** Clears every target binding that names {@code name} (the stub forgetBuffer sweep). */
    public void unbindName(int name) {
        for (int target = 0; target < FLAT_MAP_SIZE; target++) {
            if (this.bindings[target] == name) {
                this.bindings[target] = 0;
                this.version++;
            }
        }
    }

    public int pixelStore(int pname) {
        switch (pname) {
            case 0x0CF0: return this.unpackSwapBytes ? 1 : 0;
            case 0x0CF1: return this.unpackLsbFirst ? 1 : 0;
            case 0x0CF2: return this.unpackRowLength;
            case 0x0CF3: return this.unpackSkipRows;
            case 0x0CF4: return this.unpackSkipPixels;
            case 0x0CF5: return this.unpackAlignment;
            case 0x806D: return this.unpackSkipImages;
            case 0x806E: return this.unpackImageHeight;
            case 0x0D00: return this.packSwapBytes ? 1 : 0;
            case 0x0D01: return this.packLsbFirst ? 1 : 0;
            case 0x0D02: return this.packRowLength;
            case 0x0D03: return this.packSkipRows;
            case 0x0D04: return this.packSkipPixels;
            case 0x0D05: return this.packAlignment;
            case 0x806B: return this.packSkipImages;
            case 0x806C: return this.packImageHeight;
            default: return 0;
        }
    }

    public long version() { return this.version; }
}
