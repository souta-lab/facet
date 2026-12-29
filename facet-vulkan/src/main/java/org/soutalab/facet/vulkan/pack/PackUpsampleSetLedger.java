/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import java.util.Arrays;

/**
 * Decides which of {@link PackBilateralUpsampler}'s descriptor sets a pass binds, and whether
 * that set may be written first.
 *
 * <p>The executor records runs of fullscreen passes once and submits the same command buffer
 * again in later frames. Writing a descriptor set invalidates every command buffer it is bound
 * in, so a set must stay untouched for as long as such a recording can be submitted. Those
 * recordings are valid for one graph epoch ({@code PackFrameExecutor.graphPoolRetires}), so
 * each set is stamped with the epoch it was handed out in:
 *
 * <ul>
 *   <li>within that epoch a set only ever serves the views it was written with;</li>
 *   <li>it is written again only when its epoch ended before the current frame began. No
 *       recording that binds it can be submitted any more, and the slot's previous frame has
 *       finished on the GPU;</li>
 *   <li>when no such set is left, the slot grows.</li>
 * </ul>
 *
 * <p>The context's image view retire generation must not decide this. It moves for every
 * texture the game drops, while the recordings stay valid.
 */
final class PackUpsampleSetLedger {

    static final int VIEWS_PER_SET = 5;

    private final long[][] views;
    private final long[][] epochs;
    private final int[] counts;
    private boolean needsWrite;

    PackUpsampleSetLedger(int slots) {
        this.views = new long[slots][VIEWS_PER_SET * 4];
        this.epochs = new long[slots][4];
        this.counts = new int[slots];
    }

    /**
     * Returns the index within {@code slot} of the set to bind for these views.
     *
     * @param epochAtFrameHead the graph epoch when the current frame began
     * @param epoch            the graph epoch now
     */
    int acquire(int slot, long epochAtFrameHead, long epoch,
                long v0, long v1, long v2, long v3, long v4) {
        if (epoch < epochAtFrameHead) {
            // The frame head is in the past, so a current epoch before it means the
            // caller's epoch went backwards. Trusting the head would mark sets
            // stamped in later epochs as ended and hand one back for rewriting
            // while its recording can still be submitted.
            throw new IllegalArgumentException(
                    "epoch " + epoch + " is before the epoch at frame head " + epochAtFrameHead);
        }
        long[] slotViews = views[slot];
        long[] slotEpochs = epochs[slot];
        int count = counts[slot];
        int reusable = -1;
        for (int i = 0; i < count; i++) {
            if (slotEpochs[i] == epoch) {
                int base = i * VIEWS_PER_SET;
                if (slotViews[base] == v0 && slotViews[base + 1] == v1 && slotViews[base + 2] == v2
                        && slotViews[base + 3] == v3 && slotViews[base + 4] == v4) {
                    needsWrite = false;
                    return i;
                }
            } else if (reusable < 0 && slotEpochs[i] < epochAtFrameHead) {
                reusable = i;
            }
        }
        int index = reusable;
        if (index < 0) {
            index = count;
            counts[slot] = count + 1;
            if (index == slotEpochs.length) {
                slotEpochs = epochs[slot] = Arrays.copyOf(slotEpochs, index * 2);
                slotViews = views[slot] = Arrays.copyOf(slotViews, index * 2 * VIEWS_PER_SET);
            }
        }
        int base = index * VIEWS_PER_SET;
        slotViews[base] = v0;
        slotViews[base + 1] = v1;
        slotViews[base + 2] = v2;
        slotViews[base + 3] = v3;
        slotViews[base + 4] = v4;
        slotEpochs[index] = epoch;
        needsWrite = true;
        return index;
    }

    /** Whether the set the last {@link #acquire} returned must be written before it is bound. */
    boolean needsWrite() {
        return needsWrite;
    }

    void clear() {
        Arrays.fill(counts, 0);
    }
}
