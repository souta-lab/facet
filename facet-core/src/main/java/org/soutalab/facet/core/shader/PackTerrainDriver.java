package org.soutalab.facet.core.shader;

import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.BlockEntitySink;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;

/**
 * Interface 1, the terrain lane's side (design V040-FINAL-PLAN section 2.3): the five operations
 * the pack executor drives terrain with. This replaces the twelve {@code WorldRendererCompat}
 * callbacks, which assumed a CPU chunk-graph search; here culling is a per-frame GPU operation
 * against the resident slab, so the surface is prepare-two-views, record-a-pass, gather the shadow
 * block entities, report.
 * <p>
 * Call order within a frame is the frame executor's fixed template: {@link #prepareMainView},
 * then {@link #prepareShadowView} when the pack has a shadow pass, then one
 * {@link #recordTerrainPass} per {@link TerrainPassKind} the stage draws, with
 * {@link #gatherShadowBlockEntities} feeding the non-terrain lane's shadow rendering.
 */
public interface PackTerrainDriver {

    /** Makes the main view the culling input for this frame. The pose supplies the frustum origin. */
    void prepareMainView(CameraPose cam, FrustumPlanes frustum, long frameId);

    /** Makes the shadow view the culling input for the shadow stage. The pose supplies the frustum origin. */
    void prepareShadowView(CameraPose shadowCam, FrustumPlanes shadowFrustum, float shadowDistance, long frameId);

    /**
     * Installs the shadow stage's terrain distance gate for this frame (issue #442):
     * the pack's {@code shadowDistanceRenderMul} resolved against the frame's base
     * shadow distance by the executor. Shadow sections whose centre lies beyond
     * {@code maxDistance} from the shadow view's origin are culled from the shadow
     * passes; a negative value disables the gate (the undeclared state - no distance
     * culling at all). The executor calls this once per frame, after {@link
     * #prepareShadowView}; drivers that record no CPU visible set leave the default
     * no-op.
     */
    default void prepareShadowDistanceGate(float maxDistance) {
    }

    /**
     * Installs the pack's shadow-pass culling directives for this frame (the plan's
     * {@link ShadowCulling}: the {@code shadow.culling} mode, the {@code frustum.culling}
     * switch and the reversed mode's safe-zone radius). The executor calls this once per
     * frame ahead of the shadow stage, alongside {@link #prepareShadowView}. Drivers whose
     * culling seat does not consume the directives leave the default no-op.
     */
    default void prepareShadowCulling(ShadowCulling culling) {
    }

    /** Records one terrain pass: binds the program and draws the culled sections for {@code kind}. */
    void recordTerrainPass(VulkanCommandStream cmd, TerrainPassKind kind,
                           TerrainStageProgram program, ActiveRenderTargets targets);

    /**
     * Records one terrain pass's draws inside a rendering scope the caller
     * already opened on the same stream (P0-3): the same emission
     * {@link #recordTerrainPass} records, without the per-pass
     * begin/end bracket, so a stage's kinds share one scope. The caller
     * owns the bracket and the targets it declares.
     */
    void recordTerrainDrawsInScope(VulkanCommandStream cmd, TerrainPassKind kind,
                                   TerrainStageProgram program);

    /**
     * The terrain lane's fetch buffers for one frame slot, for the pack executor to write
     * into the terrain programs' descriptor sets (Method A, diagnosis T0-2): pack terrain
     * vertex shaders pull their vertices from the same resident slabs the lane's own
     * programs read, so the executor needs the lane's buffer handles per frame. The slot
     * is the frame owner's seat slot (the same slot the command stream presents). Drivers
     * that cannot supply the buffers return {@code null}; the executor then leaves the
     * fetch bindings unwritten and the terrain programs cannot draw.
     */
    default TerrainFetchBuffers terrainFetchBuffers(int frameSlot) {
        return null;
    }

    /**
     * Supplies the descriptor snapshot {@link #terrainFetchBuffers(int)} exposes for one
     * frame slot with the current residency. The pack executor calls this once per frame,
     * after {@link #prepareMainView} and before any terrain pass records: the normal
     * path's own supply runs inside frame preparation the pack path never reaches, so
     * without this call the snapshot stays unpopulated and the vertex pull decodes every
     * section at the world origin. Drivers whose snapshots need no supply leave the
     * default no-op.
     */
    default void supplyFrameDescriptors(int frameSlot) {
    }

    /**
     * The resident terrain store's change generation: a monotonic counter the terrain lane
     * bumps whenever a section is added, removed or rebuilt - block edits, chunk arrivals,
     * and the dirty-section rebuilds they trigger. Consumers that cache a product of the
     * terrain content across frames (the shadow map's thinning rebuild, #429-9) compare this
     * value against the one they last used and treat any movement as "the casters changed".
     * Drivers with no resident store answer 0, which never changes and therefore never
     * forces a rebuild by itself.
     */
    default long terrainGeneration() {
        return 0L;
    }

    /**
     * Dispatches main-view GPU frustum culling into the slot's dual indirect draw buffers
     * outside any rendering scope (P1-1 / R-369). Drivers without GPU culling leave no-op.
     */
    default void recordMainCullDispatch(long nativeCommandBuffer, int frameSlot) {
    }

    /**
     * Dispatches shadow-view GPU frustum culling into the slot's shadow dual indirect draw
     * buffers outside any rendering scope (P1-1 / R-369 / §1 S5-A). Drivers without shadow
     * GPU culling leave no-op and fall back to CPU culling.
     */
    default void recordShadowCullDispatch(long nativeCommandBuffer, int frameSlot) {
    }

    /**
     * Hands every block entity inside the shadow frustum to the sink, for the non-terrain lane to
     * draw into the shadow pass (gap G-7: this collection is explicit because the predecessor
     * design dropped these entities silently). Uses the origin installed by {@link #prepareShadowView}.
     */
    void gatherShadowBlockEntities(FrustumPlanes shadowFrustum, BlockEntitySink sink);

    /** A one-line human summary of the driver's state, for the F3 panel and telemetry. */
    String diagnosticsSummary();
}
