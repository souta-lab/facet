/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.shader.ShadowCulling;
import org.soutalab.facet.core.shader.TerrainFetchBuffers;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Immutable per-frame terrain snapshot for pack worker recording (P-3).
 *
 * <p>Captures both the main and shadow views, the defensively cloned
 * {@link TerrainSectionStore.SlotTableSnapshot}, slot-scoped {@link TerrainFetchBuffers}, and
 * any shadow block entities once on the main thread. Holds zero references to live
 * {@link TerrainWorld}, {@link TerrainSectionStore}, or {@link TerrainSectionStore.SlotView}
 * instances, eliminating Frame N vs Frame N+1 races when the pack worker records terrain passes.
 */
public final class PackTerrainSnapshot {

    /** Immutable camera + frustum snapshot for one view (main or shadow). */
    public record ViewSnapshot(
            CameraPose pose,
            FrustumPlanes frustum,
            float shadowDistance,
            long frameId) {

        public ViewSnapshot {
            // A frozen view is its pose and frustum together: captureFrom
            // builds one only when the world holds both (a view the world
            // does not hold yet stays a null ViewSnapshot on the snapshot,
            // which is the shape consumers already branch on), and the
            // snapshot driver refuses a view missing either half at draw
            // time. Refuse the half-built pair where it is frozen instead
            // of carrying it to the worker. shadowDistance and frameId
            // stay unjudged: the main view carries 0 and a world that has
            // not presented yet reports frameId -1.
            Objects.requireNonNull(pose, "pose");
            Objects.requireNonNull(frustum, "frustum");
        }
    }

    /** Immutable block entity record gathered for the shadow stage. */
    public record ShadowBlockEntitySnapshot(int blockX, int blockY, int blockZ, int typeId) {
    }

    private final long frameId;
    private final int frameSlot;
    private final TerrainSectionStore.SlotTableSnapshot slotTable;
    private final ViewSnapshot mainView;
    private final ViewSnapshot shadowView;
    private final ShadowCulling shadowCulling;
    private final float shadowGateDistance;
    private final TerrainFetchBuffers fetchBuffers;
    private final List<ShadowBlockEntitySnapshot> shadowBlockEntities;
    private final boolean mainGpuIndirectArmed;
    private final boolean shadowGpuIndirectArmed;

    public PackTerrainSnapshot(
            long frameId,
            int frameSlot,
            TerrainSectionStore.SlotTableSnapshot slotTable,
            ViewSnapshot mainView,
            ViewSnapshot shadowView,
            ShadowCulling shadowCulling,
            float shadowGateDistance,
            TerrainFetchBuffers fetchBuffers,
            List<ShadowBlockEntitySnapshot> shadowBlockEntities) {
        this(frameId, frameSlot, slotTable, mainView, shadowView, shadowCulling,
                shadowGateDistance, fetchBuffers, shadowBlockEntities, false, false);
    }

    public PackTerrainSnapshot(
            long frameId,
            int frameSlot,
            TerrainSectionStore.SlotTableSnapshot slotTable,
            ViewSnapshot mainView,
            ViewSnapshot shadowView,
            ShadowCulling shadowCulling,
            float shadowGateDistance,
            TerrainFetchBuffers fetchBuffers,
            List<ShadowBlockEntitySnapshot> shadowBlockEntities,
            boolean mainGpuIndirectArmed,
            boolean shadowGpuIndirectArmed) {
        this(frameId, frameSlot, slotTable, mainView, shadowView, shadowCulling,
                shadowGateDistance, fetchBuffers, shadowBlockEntities,
                mainGpuIndirectArmed, shadowGpuIndirectArmed, false);
    }

    /**
     * Ownership-taking form: when {@code takeOwnership} is set the caller hands
     * over a list it created for this snapshot alone and will never touch again
     * (the {@link #captureFrom} gather), so the defensive copy the public form
     * makes is skipped and only the unmodifiable view is allocated. Without it
     * the list is defensively copied, exactly as the public constructors do.
     */
    PackTerrainSnapshot(
            long frameId,
            int frameSlot,
            TerrainSectionStore.SlotTableSnapshot slotTable,
            ViewSnapshot mainView,
            ViewSnapshot shadowView,
            ShadowCulling shadowCulling,
            float shadowGateDistance,
            TerrainFetchBuffers fetchBuffers,
            List<ShadowBlockEntitySnapshot> shadowBlockEntities,
            boolean mainGpuIndirectArmed,
            boolean shadowGpuIndirectArmed,
            boolean takeOwnership) {
        this.frameId = frameId;
        this.frameSlot = frameSlot;
        this.slotTable = Objects.requireNonNull(slotTable, "slotTable");
        this.mainView = mainView;
        this.shadowView = shadowView;
        this.shadowCulling = shadowCulling != null ? shadowCulling : ShadowCulling.DEFAULTS;
        this.shadowGateDistance = shadowGateDistance;
        this.fetchBuffers = fetchBuffers;
        // A frozen entity list is read entry by entry on the worker
        // (gatherShadowBlockEntities dereferences each record), so a null
        // entry froze in here only to die unnamed there. captureFrom
        // gathers a fresh record per entity and every other caller passes
        // real records (or a null/empty list, which stays the shared empty
        // list below); refuse a null entry by name where it is frozen.
        if (shadowBlockEntities != null) {
            for (int i = 0; i < shadowBlockEntities.size(); i++) {
                Objects.requireNonNull(shadowBlockEntities.get(i),
                        "shadowBlockEntities[" + i + "]");
            }
        }
        this.shadowBlockEntities = shadowBlockEntities == null || shadowBlockEntities.isEmpty()
                ? List.of()
                : takeOwnership
                        ? Collections.unmodifiableList(shadowBlockEntities)
                        : Collections.unmodifiableList(new ArrayList<>(shadowBlockEntities));
        this.mainGpuIndirectArmed = mainGpuIndirectArmed;
        this.shadowGpuIndirectArmed = shadowGpuIndirectArmed;
    }

    /**
     * Captures a complete immutable snapshot from a live {@link TerrainWorld} on the main thread.
     */
    public static PackTerrainSnapshot captureFrom(
            TerrainWorld world,
            long frameId,
            int frameSlot,
            float shadowGateDistance,
            TerrainFetchBuffers fetchBuffers,
            boolean gatherShadowBlockEntities) {
        return captureFrom(world, frameId, frameSlot, shadowGateDistance, fetchBuffers,
                gatherShadowBlockEntities, false, false);
    }

    public static PackTerrainSnapshot captureFrom(
            TerrainWorld world,
            long frameId,
            int frameSlot,
            float shadowGateDistance,
            TerrainFetchBuffers fetchBuffers,
            boolean gatherShadowBlockEntities,
            boolean mainGpuIndirectArmed,
            boolean shadowGpuIndirectArmed) {
        Objects.requireNonNull(world, "world");
        ViewSnapshot mainView;
        ViewSnapshot shadowView;
        ShadowCulling culling;
        List<ShadowBlockEntitySnapshot> gathered = List.of();
        synchronized (world) {
            CameraPose mp = world.mainPose();
            FrustumPlanes mf = world.mainFrustum();
            mainView = (mp != null && mf != null)
                    ? new ViewSnapshot(mp, mf, 0.0f, world.mainFrameId())
                    : null;
            CameraPose sp = world.shadowPose();
            FrustumPlanes sf = world.shadowFrustum();
            shadowView = (sp != null && sf != null)
                    ? new ViewSnapshot(sp, sf, world.shadowDistance(), world.shadowFrameId())
                    : null;
            culling = world.shadowCulling();
            if (gatherShadowBlockEntities && sp != null && sf != null) {
                List<ShadowBlockEntitySnapshot> list = new ArrayList<>();
                world.forEachBlockEntityIn(sf, sp, e -> list.add(
                        new ShadowBlockEntitySnapshot(e.blockX(), e.blockY(), e.blockZ(), e.typeId())));
                gathered = list;
            }
        }
        TerrainSectionStore.SlotTableSnapshot table = world.store().captureSlotTableSnapshot();
        // The gathered list was created above for this snapshot alone and is
        // never touched after this call, so the snapshot takes ownership of
        // it instead of paying a second defensive copy per frame (#1822).
        return new PackTerrainSnapshot(
                frameId,
                frameSlot,
                table,
                mainView,
                shadowView,
                culling,
                shadowGateDistance,
                fetchBuffers,
                gathered,
                mainGpuIndirectArmed,
                shadowGpuIndirectArmed,
                true);
    }

    public long frameId() {
        return frameId;
    }

    public int frameSlot() {
        return frameSlot;
    }

    public TerrainSectionStore.SlotTableSnapshot slotTable() {
        return slotTable;
    }

    public ViewSnapshot mainView() {
        return mainView;
    }

    public ViewSnapshot shadowView() {
        return shadowView;
    }

    public ShadowCulling shadowCulling() {
        return shadowCulling;
    }

    public float shadowGateDistance() {
        return shadowGateDistance;
    }

    public TerrainFetchBuffers fetchBuffers() {
        return fetchBuffers;
    }

    public List<ShadowBlockEntitySnapshot> shadowBlockEntities() {
        return shadowBlockEntities;
    }

    public long residencyGeneration() {
        return slotTable.generation();
    }

    public boolean mainGpuIndirectArmed() {
        return mainGpuIndirectArmed;
    }

    public boolean shadowGpuIndirectArmed() {
        return shadowGpuIndirectArmed;
    }
}
