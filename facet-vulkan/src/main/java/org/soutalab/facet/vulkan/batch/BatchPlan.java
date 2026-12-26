package org.soutalab.facet.vulkan.batch;

/**
 * The compiled output of one frame of deferred captures: the argument array for a single
 * {@code vkCmdDrawIndexedIndirect} over the shared quad index buffer, in
 * {@code VkDrawIndexedIndirectCommand} field order (indexCount, instanceCount, firstIndex,
 * vertexOffset, firstInstance), plus the pipeline key each entry belongs to so the executor can
 * bind a pipeline whenever the key changes between consecutive entries.
 *
 * <p>Entries come from {@link ImmediateBatcher#endFrame()}: opaque items sorted by
 * {@link DrawSortKey}, ordered items in capture sequence (world-space ordered items carrying
 * a distance key rank back-to-front by it instead), and adjacent entries fused when they
 * describe one contiguous, identically-stated run (see the batcher). Only the first
 * {@link #entryCount()} slots of each array are live; a plan the batcher produced is a view
 * over the batcher's kept workspace, so it stays valid only until that batcher's next
 * {@code endFrame} - every consumer in the tree reads the plan inside the frame that
 * produced it, while it is recorded.
 *
 * <p>Each entry also carries the texture slot of its first item and whether that item's
 * texture rides in its instance record ({@link #textureInRecord(int)}). For a record-riding
 * entry the executor ignores the slot (the texture array is bound with the entry's pipeline);
 * for a per-texture entry, entries never fuse across a texture change, so a change in this
 * value between consecutive entries is exactly where the executor rebinds the per-texture
 * descriptor set - and a record-riding entry in between rebinds too, because it leaves the
 * texture array bound where the per-texture set was.
 *
 * <p>Each entry likewise carries the state key of its first item (the scissor / draw-state
 * bucket the caller captured with the item). Entries never fuse across a state change, so a
 * change in this value between consecutive entries is exactly where the executor re-issues
 * the entry's command state (viewport, scissor, depth bias) through its sink.
 */
public final class BatchPlan {

    private final int[] pipelineKeys;
    private final int[] indexCounts;
    private final int[] instanceCounts;
    private final int[] firstIndices;
    private final int[] vertexOffsets;
    private final int[] firstInstances;
    private final int[] textureSlots;
    private final int[] stateKeys;
    private final boolean[] textureInRecord;
    private final int entryCount;
    private final int sourceItems;

    BatchPlan(int[] pipelineKeys, int[] indexCounts, int[] instanceCounts, int[] firstIndices,
              int[] vertexOffsets, int[] firstInstances, int[] textureSlots, int[] stateKeys,
              boolean[] textureInRecord, int sourceItems) {
        this(pipelineKeys, indexCounts, instanceCounts, firstIndices, vertexOffsets,
                firstInstances, textureSlots, stateKeys, textureInRecord,
                lengthOf(pipelineKeys), sourceItems);
    }

    private static int lengthOf(int[] pipelineKeys) {
        if (pipelineKeys == null) {
            throw new IllegalArgumentException("BatchPlan pipelineKeys must not be null");
        }
        return pipelineKeys.length;
    }

    private static void requireCovering(String name, int length, int entryCount) {
        if (length < entryCount) {
            throw new IllegalArgumentException("BatchPlan " + name + " length " + length
                    + " does not cover entryCount " + entryCount);
        }
    }

    BatchPlan(int[] pipelineKeys, int[] indexCounts, int[] instanceCounts, int[] firstIndices,
              int[] vertexOffsets, int[] firstInstances, int[] textureSlots, int[] stateKeys,
              boolean[] textureInRecord, int entryCount, int sourceItems) {
        // The nine arrays are one frozen table read in lockstep by entry index, and
        // only the first entryCount slots are live (the batcher's workspace arrays
        // are longer). A null or short array otherwise dies unnamed mid-execute,
        // after earlier entries already issued their draws; a negative entryCount
        // silently executes nothing; and fusion only ever reduces the captured
        // items, so entryCount past sourceItems is a desync, not a plan. The
        // batcher only ever builds the accepted shape. Refuse by name.
        if (entryCount < 0) {
            throw new IllegalArgumentException(
                    "BatchPlan entryCount must not be negative: " + entryCount);
        }
        if (sourceItems < entryCount) {
            throw new IllegalArgumentException("BatchPlan sourceItems " + sourceItems
                    + " is below entryCount " + entryCount);
        }
        if (pipelineKeys == null) {
            throw new IllegalArgumentException("BatchPlan pipelineKeys must not be null");
        }
        requireCovering("pipelineKeys", pipelineKeys.length, entryCount);
        if (indexCounts == null) {
            throw new IllegalArgumentException("BatchPlan indexCounts must not be null");
        }
        requireCovering("indexCounts", indexCounts.length, entryCount);
        if (instanceCounts == null) {
            throw new IllegalArgumentException("BatchPlan instanceCounts must not be null");
        }
        requireCovering("instanceCounts", instanceCounts.length, entryCount);
        if (firstIndices == null) {
            throw new IllegalArgumentException("BatchPlan firstIndices must not be null");
        }
        requireCovering("firstIndices", firstIndices.length, entryCount);
        if (vertexOffsets == null) {
            throw new IllegalArgumentException("BatchPlan vertexOffsets must not be null");
        }
        requireCovering("vertexOffsets", vertexOffsets.length, entryCount);
        if (firstInstances == null) {
            throw new IllegalArgumentException("BatchPlan firstInstances must not be null");
        }
        requireCovering("firstInstances", firstInstances.length, entryCount);
        if (textureSlots == null) {
            throw new IllegalArgumentException("BatchPlan textureSlots must not be null");
        }
        requireCovering("textureSlots", textureSlots.length, entryCount);
        if (stateKeys == null) {
            throw new IllegalArgumentException("BatchPlan stateKeys must not be null");
        }
        requireCovering("stateKeys", stateKeys.length, entryCount);
        if (textureInRecord == null) {
            throw new IllegalArgumentException("BatchPlan textureInRecord must not be null");
        }
        requireCovering("textureInRecord", textureInRecord.length, entryCount);
        this.pipelineKeys = pipelineKeys;
        this.indexCounts = indexCounts;
        this.instanceCounts = instanceCounts;
        this.firstIndices = firstIndices;
        this.vertexOffsets = vertexOffsets;
        this.firstInstances = firstInstances;
        this.textureSlots = textureSlots;
        this.stateKeys = stateKeys;
        this.textureInRecord = textureInRecord;
        this.entryCount = entryCount;
        this.sourceItems = sourceItems;
    }

    public int entryCount() {
        return this.entryCount;
    }

    /** Captured items this plan was compiled from (before fusion). */
    public int sourceItems() {
        return this.sourceItems;
    }

    public int pipelineKey(int entry) {
        return this.pipelineKeys[entry];
    }

    public int indexCount(int entry) {
        return this.indexCounts[entry];
    }

    public int instanceCount(int entry) {
        return this.instanceCounts[entry];
    }

    public int firstIndex(int entry) {
        return this.firstIndices[entry];
    }

    public int vertexOffset(int entry) {
        return this.vertexOffsets[entry];
    }

    public int firstInstance(int entry) {
        return this.firstInstances[entry];
    }

    /** The texture slot of the entry's first item (a GL texture name on the fallback path). */
    public int textureSlot(int entry) {
        return this.textureSlots[entry];
    }

    /** The state key of the entry's first item (the caller's scissor / draw-state bucket). */
    public int stateKey(int entry) {
        return this.stateKeys[entry];
    }

    /**
     * Whether the entry's items sample through the bindless texture array, their texture
     * riding in each item's instance record: the executor binds no per-texture set for such
     * an entry, whatever {@link #textureSlot(int)} says.
     */
    public boolean textureInRecord(int entry) {
        return this.textureInRecord[entry];
    }
}
