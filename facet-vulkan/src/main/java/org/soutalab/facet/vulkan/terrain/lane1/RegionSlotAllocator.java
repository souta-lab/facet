package org.soutalab.facet.vulkan.terrain.lane1;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.Arrays;

/**
 * The logical-region slot ledger (redesign PR-4, verdict item 1): while the
 * {@code facet.terrain.logicalRegions} probe is on, the section store hands out its stable
 * slots through this allocator instead of the flat free stack. Slots come in blocks of
 * {@link #BLOCK_SLOTS} - one block per 8x4x8 logical region (256 sections at most) - so all
 * sections of a region occupy one contiguous, 256-aligned slot range: slot locality for the
 * descriptor table, and one allocation act per region instead of one per section (batched
 * allocation).
 * <p>
 * Block release is where the span is won back (the verdict's compaction prerequisite): when a
 * block's last section leaves, the block is released whole. A released top block shrinks the
 * span ({@link #span()}, the store's slot high-water) by a whole block, and pooled blocks that
 * become the top shrink in the same pass; a released interior block goes to the pooled list and
 * is reused whole by the next region. Holes in the span therefore exist only as whole dead
 * blocks or as the unfilled tail of a live block, never as the single-slot scatter the flat
 * free stack leaves behind.
 * <p>
 * The span is capped at {@link #MAX_BLOCKS} blocks - the descriptor table's capacity in slots
 * (the frontend's MAX_SECTIONS) - because a slot past the table has no descriptor to write.
 * The last block ({@link #OVERFLOW_BLOCK_INDEX}) is reserved as the overflow block: sections
 * whose region cannot get a block of its own land there first-fit, and the block's region
 * record is always written inert (active count 0), so those sections lose locality and the
 * GPU region pre-test but never correctness. When even the overflow block is full,
 * {@link #canAccommodate(int, int, int)} reports false and the store refuses the upload
 * before any slab range is taken (the cannot-fit contract).
 * <p>
 * Pure ledger: no memory, no Vulkan. Thread confinement is the caller's (the store
 * synchronizes), exactly like {@link SlabRegion}.
 */
public final class RegionSlotAllocator {

    /** Slots per region block: the 8x4x8 region's section ceiling. */
    public static final int BLOCK_SLOTS = 256;
    /** Block index bits of a slot: {@code slot >> BLOCK_SHIFT} is the block, {@code slot & BLOCK_MASK} the seat. */
    public static final int BLOCK_SHIFT = 8;
    public static final int BLOCK_MASK = BLOCK_SLOTS - 1;
    /** Total blocks the span may ever hold: the descriptor table's 32768 slots in blocks. */
    public static final int MAX_BLOCKS = 128;
    /** Regular (per-region) blocks: every block but the reserved overflow block. */
    public static final int MAX_REGULAR_BLOCKS = MAX_BLOCKS - 1;
    /** The reserved overflow block's index. */
    public static final int OVERFLOW_BLOCK_INDEX = MAX_BLOCKS - 1;
    /** Byte size of one region record (uvec4) in the GPU region table. */
    public static final long RECORD_BYTES = 16L;
    /** Byte size of the whole GPU region table. */
    public static final long TABLE_BYTES = MAX_BLOCKS * RECORD_BYTES;

    /** Region geometry: sections per region axis. */
    public static final int REGION_SECTIONS_X = 8;
    public static final int REGION_SECTIONS_Y = 4;
    public static final int REGION_SECTIONS_Z = 8;

    private static final class Block {
        final int index;
        final long regionKey;
        final int originX;
        final int originY;
        final int originZ;
        final long[] occupancy = new long[BLOCK_SLOTS / Long.SIZE];
        int activeCount;

        Block(int index, long regionKey, int originX, int originY, int originZ) {
            this.index = index;
            this.regionKey = regionKey;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
        }

        int firstFreeBit() {
            for (int word = 0; word < occupancy.length; word++) {
                long free = ~occupancy[word];
                if (free != 0L) {
                    return word * Long.SIZE + Long.numberOfTrailingZeros(free);
                }
            }
            return -1;
        }
    }

    private final Long2ObjectOpenHashMap<Block> blocksByRegion = new Long2ObjectOpenHashMap<>();
    // Block indices are bounded by MAX_BLOCKS, so the by-index table is a direct array:
    // release() and writeRecords() answer with one bounds-checked load instead of a
    // boxed hash probe per freed section / per record.
    private final Block[] blocksByIndex = new Block[MAX_BLOCKS];
    // Pooled indices in release order (FIFO reuse); at most MAX_REGULAR_BLOCKS entries.
    private final IntArrayList pooledBlocks = new IntArrayList();
    private Block overflowBlock;
    /** Next never-allocated regular block index; pooled indices always sit below it. */
    private int frontier;

    /** The region key of a section: its region coordinates packed like a section key. */
    public static long regionKey(int sectionX, int sectionY, int sectionZ) {
        return TerrainSectionStore.sectionKey(sectionX >> 3, sectionY >> 2, sectionZ >> 3);
    }

    /** The region's minimum-corner section coordinates, from any member section's coordinates. */
    public static int regionOriginX(int sectionX) {
        return (sectionX >> 3) << 3;
    }

    public static int regionOriginY(int sectionY) {
        return (sectionY >> 2) << 2;
    }

    public static int regionOriginZ(int sectionZ) {
        return (sectionZ >> 3) << 3;
    }

    /**
     * The current span: the store's slot high-water while this allocator owns the table.
     * Derived, never stored: the frontier's end while no overflow block exists, and the
     * full table while one does (the overflow block sits at the table's top by
     * construction, so seating a section there extends the span to the capacity).
     */
    public int span() {
        return overflowBlock != null ? MAX_BLOCKS * BLOCK_SLOTS : frontier << BLOCK_SHIFT;
    }

    /** Live (region-owned, at least one section) blocks. */
    public int liveBlockCount() {
        return blocksByRegion.size();
    }

    /** Released blocks held for whole-block reuse. */
    public int pooledBlockCount() {
        return pooledBlocks.size();
    }

    /** Sections currently seated in the overflow block. */
    public int overflowCount() {
        return overflowBlock == null ? 0 : overflowBlock.activeCount;
    }

    /** Whether a section at the given coordinates could be seated right now (see the class doc). */
    public boolean canAccommodate(int sectionX, int sectionY, int sectionZ) {
        Block block = blocksByRegion.get(regionKey(sectionX, sectionY, sectionZ));
        if (block != null) {
            return block.activeCount < BLOCK_SLOTS;
        }
        if (!pooledBlocks.isEmpty() || frontier < MAX_REGULAR_BLOCKS) {
            return true;
        }
        return overflowBlock == null || overflowBlock.activeCount < BLOCK_SLOTS;
    }

    /**
     * Seats one section at the given coordinates and returns its slot, or -1 when no seat
     * exists (the caller pre-checks with {@link #canAccommodate(int, int, int)}, so a -1 here
     * is a contract violation, not a routine outcome).
     */
    public int acquire(int sectionX, int sectionY, int sectionZ) {
        long key = regionKey(sectionX, sectionY, sectionZ);
        Block block = blocksByRegion.get(key);
        if (block == null) {
            int index = takeBlockIndex();
            if (index >= 0) {
                block = new Block(index, key,
                        regionOriginX(sectionX), regionOriginY(sectionY), regionOriginZ(sectionZ));
                blocksByRegion.put(key, block);
                blocksByIndex[index] = block;
            } else {
                block = overflowBlock();
            }
        }
        int bit = block.firstFreeBit();
        if (bit < 0) {
            return -1;
        }
        block.occupancy[bit >>> 6] |= 1L << (bit & 63);
        block.activeCount++;
        return (block.index << BLOCK_SHIFT) | bit;
    }

    /**
     * Frees {@code slot}. Returns false when the slot is not this allocator's (not seated, or
     * seated in no live block), so a caller mixing allocation forms can fall back.
     */
    public boolean release(int slot) {
        if (slot < 0) {
            return false;
        }
        int blockIndex = slot >>> BLOCK_SHIFT;
        if (blockIndex >= MAX_BLOCKS) {
            return false;
        }
        Block block = blocksByIndex[blockIndex];
        if (block == null) {
            return false;
        }
        int bit = slot & BLOCK_MASK;
        long mask = 1L << (bit & 63);
        if ((block.occupancy[bit >>> 6] & mask) == 0L) {
            return false;
        }
        block.occupancy[bit >>> 6] &= ~mask;
        block.activeCount--;
        if (block.activeCount == 0) {
            blocksByIndex[block.index] = null;
            if (block == overflowBlock) {
                // The overflow index is reserved, never pooled or frontier-managed;
                // dropping the block is all (span() derives the shrink).
                overflowBlock = null;
            } else {
                blocksByRegion.remove(block.regionKey);
                releaseBlockIndex(block.index);
            }
        }
        return true;
    }

    /** Drops every block and resets the span; the store's empty-world reset. */
    public void clear() {
        blocksByRegion.clear();
        Arrays.fill(blocksByIndex, null);
        pooledBlocks.clear();
        overflowBlock = null;
        frontier = 0;
    }

    /**
     * Writes the GPU region table: {@link #MAX_BLOCKS} records of {@link #RECORD_BYTES} at
     * block-index order. A live block writes its region origin (in section coordinates) and
     * active count; every other index (pooled, overflow, never allocated) writes zeros, which
     * the cull shaders read as "no region pre-test" - the overflow block's sections are
     * deliberately inert here even while seated.
     */
    public void writeRecords(MemorySegment out) {
        for (int index = 0; index < MAX_BLOCKS; index++) {
            long offset = (long) index * RECORD_BYTES;
            Block block = blocksByIndex[index];
            if (block == null || block == overflowBlock) {
                out.set(ValueLayout.JAVA_LONG, offset, 0L);
                out.set(ValueLayout.JAVA_LONG, offset + 8L, 0L);
                continue;
            }
            out.set(ValueLayout.JAVA_INT, offset, block.originX);
            out.set(ValueLayout.JAVA_INT, offset + 4L, block.originY);
            out.set(ValueLayout.JAVA_INT, offset + 8L, block.originZ);
            out.set(ValueLayout.JAVA_INT, offset + 12L, block.activeCount);
        }
    }

    private Block overflowBlock() {
        if (overflowBlock == null) {
            overflowBlock = new Block(OVERFLOW_BLOCK_INDEX, Long.MIN_VALUE, 0, 0, 0);
            blocksByIndex[OVERFLOW_BLOCK_INDEX] = overflowBlock;
        }
        return overflowBlock;
    }

    /** A block index for a new region block: pooled first, then the frontier; -1 when capped. */
    private int takeBlockIndex() {
        if (!pooledBlocks.isEmpty()) {
            return pooledBlocks.removeInt(0);
        }
        if (frontier >= MAX_REGULAR_BLOCKS) {
            return -1;
        }
        return frontier++;
    }

    /** Returns a dead block's index: shrink the frontier from the top, else pool the block whole. */
    private void releaseBlockIndex(int index) {
        if (index == frontier - 1) {
            frontier--;
            // Pooled blocks that the shrink just made the top leave the pool in the
            // same pass, so a run of releases at the frontier compacts fully.
            while (frontier > 0 && removePooled(frontier - 1)) {
                frontier--;
            }
        } else {
            pooledBlocks.add(index);
        }
    }

    /** Removes the first pooled occurrence of {@code index}, keeping FIFO order of the rest. */
    private boolean removePooled(int index) {
        int at = pooledBlocks.indexOf(index);
        if (at < 0) {
            return false;
        }
        pooledBlocks.removeInt(at);
        return true;
    }
}
