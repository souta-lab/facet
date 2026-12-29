package org.soutalab.facet.forge.terrain;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.Arrays;
import java.util.function.IntConsumer;

/**
 * The residency ledger behind the visible-only animation gate: which animated atlas
 * textures the terrain currently in the renderer actually samples, counted per texture
 * index over the sections that use them.
 * <p>
 * The gate's per-sprite activity flag is consume-once - the animation pass reads it and
 * it clears - so the set behind it has to be re-fed for as long as a sprite stays in use,
 * not only at the moment its geometry is built. Before this ledger the only feeds were
 * build-time UV queries and item renders: a section's sprites were marked while chunks
 * were still being built around the player and never again once building settled, so
 * terrain animation froze in steady state (the nether portal of the XA exhibit world,
 * XA-COMPARE-VERDICTS-2026-11-30 section 2). The driver now registers each accepted
 * section's animated textures here and re-marks the active set every client tick; an
 * entry lives exactly as long as some resident section samples the texture.
 * <p>
 * Pure bookkeeping over texture indices (the {@link AtlasSpriteIndex} numbering): no
 * Minecraft types, so the maintenance semantics are unit-testable without a runtime.
 * The caller hands over distinct indices per section (the mesh buffers' distinct set,
 * filtered to animated sprites); duplicates inside one array would double-count and
 * are outside the contract. All methods are confined to the render thread, like the
 * driver's other residency sets.
 */
public final class AnimatedTextureActivity {
    // Primitive-keyed: setSection runs on every accepted terrain build (an empty
    // count still probes remove for the section's previous set) and removeSection
    // on every section leaving the store, always with a packed section key far
    // outside the Long cache, so the boxed HashMap paid a Long box and a node
    // walk per build/leave. The driver's neighbouring residency ledgers
    // (lightFingerprints, liquidAwaitingColumns, pending) are already primitive;
    // this was the odd one out. No iteration order is consumed (only
    // remove/put/clear/size), stored arrays are never null, and absent still
    // answers null, so every answer is identical.
    private final Long2ObjectOpenHashMap<int[]> sections = new Long2ObjectOpenHashMap<>();
    private int[] refCounts = new int[64];
    private int activeCount;

    /**
     * Replaces the section's animated texture set with {@code animatedTextureIndices}
     * (a build accepted into the store, or a rebuild replacing the previous mesh). The
     * array is copied; an empty array retires the section's entry.
     */
    public void setSection(long sectionKey, int[] animatedTextureIndices) {
        setSection(sectionKey, animatedTextureIndices,
                animatedTextureIndices == null ? 0 : animatedTextureIndices.length);
    }

    /**
     * The counted variant of {@link #setSection(long, int[])}: only the first
     * {@code count} entries of {@code animatedTextureIndices} form the section's set.
     * The driver hands over its reusable scratch array with the live count, so the
     * single copy made here is the only copy on the registration path (earlyS7 - the
     * old form copied twice: the driver sized a copy of the scratch, and this ledger
     * cloned it again).
     */
    public void setSection(long sectionKey, int[] animatedTextureIndices, int count) {
        int[] previous = sections.remove(sectionKey);
        if (previous != null) {
            for (int index : previous) {
                release(index);
            }
        }
        if (animatedTextureIndices == null || count <= 0) {
            return;
        }
        int[] stored = Arrays.copyOf(animatedTextureIndices, count);
        sections.put(sectionKey, stored);
        for (int index : stored) {
            retain(index);
        }
    }

    /** Drops the section's set (the section left the store). Unknown keys are ignored. */
    public void removeSection(long sectionKey) {
        int[] previous = sections.remove(sectionKey);
        if (previous != null) {
            for (int index : previous) {
                release(index);
            }
        }
    }

    /** Drops every section (world change, or the atlas index was rebuilt and renumbered). */
    public void clear() {
        sections.clear();
        Arrays.fill(refCounts, 0);
        activeCount = 0;
    }

    /** Whether at least one registered section samples the texture. */
    public boolean isActive(int textureIndex) {
        return textureIndex >= 0 && textureIndex < refCounts.length && refCounts[textureIndex] > 0;
    }

    /** How many distinct textures are currently active. */
    public int activeCount() {
        return activeCount;
    }

    /** How many registered sections are tracked (only sections using animated textures appear). */
    public int sectionCount() {
        return sections.size();
    }

    /** Visits every active texture index, in index order. */
    public void forEachActive(IntConsumer action) {
        for (int index = 0; index < refCounts.length; index++) {
            if (refCounts[index] > 0) {
                action.accept(index);
            }
        }
    }

    private void retain(int textureIndex) {
        if (textureIndex >= refCounts.length) {
            int length = refCounts.length;
            while (textureIndex >= length) {
                length *= 2;
            }
            refCounts = Arrays.copyOf(refCounts, length);
        }
        if (refCounts[textureIndex]++ == 0) {
            activeCount++;
        }
    }

    private void release(int textureIndex) {
        if (textureIndex < 0 || textureIndex >= refCounts.length) {
            return;
        }
        if (refCounts[textureIndex] > 0 && --refCounts[textureIndex] == 0) {
            activeCount--;
        }
    }
}
