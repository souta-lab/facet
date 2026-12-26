package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;

/**
 * The Lane 1 terrain world (design V040-FINAL-PLAN section 2.1): the registry the draw stage
 * serves - the resident {@link TerrainSectionStore}, the block-entity registry the shadow gather
 * walks (gap G-7), and the per-frame view state the two {@code prepare*} calls install. The world
 * owns no GPU objects of its own; it is the CPU-side bookkeeping the cull and draw stages share.
 */
public final class TerrainWorld {

    /** One registered block entity: block position and the registry type id the sink reports. */
    public record BlockEntityEntry(int blockX, int blockY, int blockZ, int typeId) {
    }

    private final TerrainSectionStore store;
    // #1822 next37: the registry is a dense snapshot maintained on the
    // (rare) put/remove path, not a fastutil values() walk on the
    // (per-frame) gather path. indexByKey maps blockKey -> dense slot;
    // denseEntries[0..denseSize) holds exactly the live entries, so the
    // gather is a plain array scan with no iterator allocation. Removal
    // is swap-remove: the last entry fills the vacated slot and its
    // index is rewritten. Iteration order was already unspecified (the
    // previous order was fastutil hash order), so swap-remove changes
    // no observable contract beyond order.
    private final Long2IntOpenHashMap indexByKey = new Long2IntOpenHashMap();
    private BlockEntityEntry[] denseEntries = new BlockEntityEntry[8];
    private long[] denseKeys = new long[8];
    private int denseSize;

    private volatile TerrainSectionStore.SlotView frameView;
    private CameraPose mainPose;
    private FrustumPlanes mainFrustum;
    private long mainFrameId = -1L;
    private CameraPose shadowPose;
    private FrustumPlanes shadowFrustum;
    private float shadowDistance;
    private long shadowFrameId = -1L;
    private org.soutalab.facet.core.shader.ShadowCulling shadowCulling =
            org.soutalab.facet.core.shader.ShadowCulling.DEFAULTS;

    public TerrainWorld(TerrainSectionStore store) {
        this.store = store;
        this.indexByKey.defaultReturnValue(-1);
    }

    public TerrainSectionStore store() {
        return store;
    }

    // -- block entities (G-7) -------------------------------------------------

    /**
     * The block-entity map key, in the {@code BlockPos.toLong()} layout
     * (26 / 12 / 26 bits): x and z cover [-33,554,432, +33,554,431] - the
     * whole world border at +-30,000,000 - and y covers [-2,048, +2,047].
     * The 22-bit x/z packing this replaces collided every 2,097,152 blocks,
     * so two block entities a world apart silently shared one registry
     * entry (CS-7). Package-private so the collision freedom is pinned by
     * direct test.
     */
    static long blockKey(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38)
                | (((long) y & 0xFFFL) << 26)
                | ((long) z & 0x3FFFFFFL);
    }

    public synchronized void putBlockEntity(int blockX, int blockY, int blockZ, int typeId) {
        long key = blockKey(blockX, blockY, blockZ);
        BlockEntityEntry entry = new BlockEntityEntry(blockX, blockY, blockZ, typeId);
        int idx = indexByKey.get(key);
        if (idx >= 0) {
            denseEntries[idx] = entry;
            return;
        }
        if (denseSize == denseEntries.length) {
            int cap = denseEntries.length * 2;
            denseEntries = java.util.Arrays.copyOf(denseEntries, cap);
            denseKeys = java.util.Arrays.copyOf(denseKeys, cap);
        }
        denseEntries[denseSize] = entry;
        denseKeys[denseSize] = key;
        indexByKey.put(key, denseSize);
        denseSize++;
    }

    public synchronized boolean removeBlockEntity(int blockX, int blockY, int blockZ) {
        long key = blockKey(blockX, blockY, blockZ);
        int idx = indexByKey.get(key);
        if (idx < 0) {
            return false;
        }
        indexByKey.remove(key);
        int last = --denseSize;
        if (idx != last) {
            denseEntries[idx] = denseEntries[last];
            denseKeys[idx] = denseKeys[last];
            indexByKey.put(denseKeys[idx], idx);
        }
        denseEntries[last] = null;
        denseKeys[last] = 0L;
        return true;
    }

    public synchronized int blockEntityCount() {
        return denseSize;
    }

    /** Every registered block entity within the origin-relative frustum's culling tolerance. */
    public synchronized java.util.List<BlockEntityEntry> blockEntitiesIn(FrustumPlanes frustum, CameraPose origin) {
        java.util.List<BlockEntityEntry> inside = new java.util.ArrayList<>();
        forEachBlockEntityIn(frustum, origin, inside::add);
        return inside;
    }

    /**
     * Callback form of {@link #blockEntitiesIn} (prodscan4): the shadow
     * gather consumes each entry immediately and discards the list, so it
     * avoids the per-frame ArrayList allocation entirely. The consumer runs
     * inside this world's monitor, exactly as the list build did before.
     */
    public synchronized void forEachBlockEntityIn(FrustumPlanes frustum, CameraPose origin,
            java.util.function.Consumer<BlockEntityEntry> consumer) {
        // #1822 next37: array scan over the dense snapshot - no
        // fastutil values() iterator is allocated per call.
        for (int i = 0; i < denseSize; i++) {
            BlockEntityEntry entry = denseEntries[i];
            double x = entry.blockX() + 0.5 - origin.x();
            double y = entry.blockY() + 0.5 - origin.y();
            double z = entry.blockZ() + 0.5 - origin.z();
            boolean in = true;
            for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
                if (frustum.signedDistance(plane, x, y, z) < -1.0f) {
                    in = false;
                    break;
                }
            }
            if (in) {
                consumer.accept(entry);
            }
        }
    }

    // -- view state -------------------------------------------------------------

    /**
     * Fixes the residency every main pass of the frame being recorded draws from. The game thread uploads and removes
     * sections while the full-frame worker records, so passes that each read the live store mix two versions.
     *
     * The next {@link #setMainView} ends it.
     *
     * @param view a {@link TerrainSectionStore#snapshotSlotView()}, or null when each pass reads the store itself
     */
    void setFrameView(TerrainSectionStore.SlotView view) {
        this.frameView = view;
    }

    /** {@return the residency this frame's main passes draw from, or null when each pass reads the store itself}. */
    TerrainSectionStore.SlotView frameView() {
        return this.frameView;
    }

    public synchronized void setMainView(CameraPose pose, FrustumPlanes frustum, long frameId) {
        this.mainPose = pose;
        this.mainFrustum = frustum;
        this.mainFrameId = frameId;
        this.frameView = null;
    }

    public synchronized void setShadowView(CameraPose pose, FrustumPlanes frustum, float distance, long frameId) {
        this.shadowPose = pose;
        this.shadowFrustum = frustum;
        this.shadowDistance = distance;
        this.shadowFrameId = frameId;
    }

    public synchronized CameraPose mainPose() {
        return mainPose;
    }

    public synchronized FrustumPlanes mainFrustum() {
        return mainFrustum;
    }

    public synchronized long mainFrameId() {
        return mainFrameId;
    }

    public synchronized CameraPose shadowPose() {
        return shadowPose;
    }

    public synchronized FrustumPlanes shadowFrustum() {
        return shadowFrustum;
    }

    public synchronized float shadowDistance() {
        return shadowDistance;
    }

    public synchronized long shadowFrameId() {
        return shadowFrameId;
    }

    public synchronized boolean hasShadowView() {
        return shadowFrustum != null;
    }

    /** Installs the pack's shadow-pass culling directives for the coming shadow stage. */
    public synchronized void setShadowCulling(
            org.soutalab.facet.core.shader.ShadowCulling culling) {
        this.shadowCulling = culling;
    }

    public synchronized org.soutalab.facet.core.shader.ShadowCulling shadowCulling() {
        return shadowCulling;
    }
}
