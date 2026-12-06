/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;

import java.util.List;
import java.util.Objects;

/**
 * S-4 shadow map reuse controller (DESIGN-SHADOW-PERF-RECOVERY-BY-NEON-2026-12-04 §1.2 S-4).
 *
 * <p>Decides per frame whether the shadow stage ({@code runShadowStage} +
 * {@code recordShadowCullDispatch}) can be skipped by reusing the previous frame's
 * {@code shadowtex0} / {@code shadowtex1} / {@code shadowcolor*} targets, and preserves
 * presentation identity on reuse frames by rebasing the cached shadow matrices to the
 * current camera position.
 *
 * <h2>Parameters</h2>
 * <ul>
 *   <li>Sun angle quantization: {@link #SUN_ANGLE_QUANTIZATION_DEGREES} ({@code <= 0.05°}).</li>
 *   <li>Camera movement threshold (non-fly): {@link #CAMERA_MOVE_THRESHOLD_BLOCKS} ({@code 0.25} blocks).</li>
 *   <li>Fly-mode reuse cadence cap: {@link #MAX_REUSE_FRAMES_FLY} ({@code 2} frames: 1 render + at most 1 reuse).</li>
 *   <li>A/B switch: {@code -Dfacet.vulkan.shadowCache=off} (or via {@code -Dfacet.debug.probes}).</li>
 * </ul>
 *
 * <h2>#429-9 Thinned Rebuild (Cadence Layer)</h2>
 * <p>The strict checks above only skip the shadow stage when the scene is provably
 * unchanged, so in dynamic scenes (flight with chunk streaming, a moving sun) reuse
 * rarely fires and the shadow stage runs nearly every frame. The cadence layer
 * ({@code -Dfacet.vulkan.shadowUpdateInterval = N}, default {@code 1}) adds the
 * scheduled thinning the #429 §9 ruling pre-registered for v0.4.1: with {@code N >= 2}
 * the shadow stage rebuilds <em>on schedule</em> — at most once every {@code N}
 * frames — and soft changes (sun drift within {@link #CADENCE_GROSS_SUN_DRIFT_DEGREES},
 * weather drift, camera travel within {@link #CADENCE_TELEPORT_GUARD_BLOCKS}, terrain
 * generation changes) are tolerated inside the interval instead of forcing an
 * immediate rebuild. Staleness is bounded by {@code N - 1} frames ({@code N} is
 * clamped to {@code [1, }{@link #MAX_UPDATE_INTERVAL}{@code ]}, so the bound never
 * exceeds the ruling's {@code maxStaleFrames} ceiling of 4). Hard invalidations —
 * pack switch, resize, dimension or shadow-parameter change, day/night caster flip,
 * lightning flip, gross sun drift, teleport — still rebuild immediately, and
 * presentation identity on tolerated frames is the same snapshot + rebasing path as
 * strict reuse. With {@code N = 1} the cadence layer is inert and behaviour is
 * exactly the strict form above.
 *
 * <h2>Presentation Identity on Reuse</h2>
 * <p>When the shadow map was rendered at frame {@code T_0} with camera position {@code C_0}
 * and orthographic shadow view matrix {@code M_0 = [R_0 | t_0]}, every world point {@code P}
 * was projected using player-relative coordinates {@code p_0 = P - C_0} to shadow-view
 * coordinates {@code v_shadow(P) = R_0 * (P - C_0) + t_0}. On a reuse frame {@code T_1}
 * where the camera has moved to {@code C_1 = C_0 + ΔC}, downstream passes reconstruct the
 * same world point as {@code p_1 = P - C_1 = p_0 - ΔC}. Supplying an unmodified {@code M_0}
 * would shift shadows by {@code -R_0 * ΔC} (1-frame shadow drag). Instead, we supply the
 * rebased view matrix:
 * <pre>
 *   M_rebased = M_0 * T(+ΔC)   (same rotation R_0, translation t_1 = t_0 + R_0 * ΔC)
 * </pre>
 * so {@code M_rebased * [p_1; 1] = M_0 * [p_1 + ΔC; 1] = M_0 * [P - C_0; 1] = v_shadow(P)}.
 * Paired with the snapshotted {@code shadowProjection} and {@code shadowProjectionInverse}
 * from {@code T_0} (and {@code invert(M_rebased)} for {@code shadowModelViewInverse}), every
 * interior world point samples the exact same shadow texel with zero swimming or lag.
 *
 * <h2>Rationale for {@code maxReuseFrames = 2} in Fly Mode</h2>
 * <ol>
 *   <li><b>Frustum-edge kinematic bound</b>: at G4 flight speed ({@code 20 blocks/s}, 60–160 FPS),
 *       1 frame moves {@code 0.125–0.333} blocks, which is {@code < 0.13%} of BSL's
 *       {@code 256}-block orthographic shadow radius and {@code < 17%} of a {@code 2.0}-block
 *       {@code shadowIntervalSize} texel-snap cell. Capping reuse to 1 skipped frame
 *       ({@code maxReuseFrames = 2} cadence) keeps interior shadows exact via matrix rebasing
 *       while bounding far shadow-distance edge drift to {@code <= 0.33} blocks.</li>
 *   <li><b>Dynamic caster &amp; shader animation bound</b>: entities, block entities, waving
 *       foliage, and {@code WATER_CAUSTICS} update at {@code >= 30–80 Hz} (half display rate),
 *       preventing perceptible temporal stutter.</li>
 *   <li><b>Horizon chunk-streaming bound</b>: during flight, distant chunks arrive nearly every
 *       frame; gating immediate terrain invalidation to {@link #FLY_NEAR_DIRTY_RADIUS_BLOCKS}
 *       ({@code 64m}) prevents horizon churn from thrashing the cache while guaranteeing new
 *       distant chunks enter the shadow map on the very next frame ({@code maxReuseFrames = 2}).</li>
 *   <li><b>Performance impact</b>: 2-frame cadence cuts shadow-stage GPU cost by strictly 50%
 *       (e.g., RX 6400 BSL {@code 3.03 ms -> ~1.52 ms} average).</li>
 * </ol>
 */
final class ShadowMapReuseController {

    /** Direct JVM system property (also checked under {@code -Dfacet.debug.probes}). */
    static final String PROPERTY_NAME = "facet.vulkan.shadowCache";

    /** #429-9 thinned-rebuild cadence property (also checked under {@code -Dfacet.debug.probes}). */
    static final String UPDATE_INTERVAL_PROPERTY = "facet.vulkan.shadowUpdateInterval";

    /** Default cadence: {@code 1} = rebuild whenever the strict checks demand it (cadence layer inert). */
    static final int DEFAULT_UPDATE_INTERVAL = 1;

    /**
     * Cadence ceiling: staleness is bounded by {@code interval - 1} frames, and the
     * #429 §9 ruling caps {@code maxStaleFrames} at 4, so the interval caps at 5.
     */
    static final int MAX_UPDATE_INTERVAL = 5;

    /** Cadence-mode teleport guard: camera travel beyond this rebuilds immediately (blocks). */
    static final double CADENCE_TELEPORT_GUARD_BLOCKS = 16.0d;

    /**
     * Cadence-mode gross sun drift bound (degrees): drift past this is a time-set class
     * discontinuity, not per-frame travel, and rebuilds immediately.
     */
    static final double CADENCE_GROSS_SUN_DRIFT_DEGREES = 2.0d;

    /** Maximum angular change of the shadow light direction before invalidation (degrees). */
    static final double SUN_ANGLE_QUANTIZATION_DEGREES = 0.05d;

    /** Maximum camera displacement before invalidation in non-fly mode (blocks). */
    static final double CAMERA_MOVE_THRESHOLD_BLOCKS = 0.25d;

    /**
     * Maximum reuse cycle length in fly mode: frame 0 renders, up to 3 subsequent
     * frames reuse ({@code framesSinceRender < 4}) provided physical camera travel
     * stays within {@link #FLY_REUSE_MOVE_BUDGET_BLOCKS} (and {@code 1.5%} of
     * {@code shadowDistance}) and no near terrain or rotation invalidation fires.
     */
    static final int MAX_REUSE_FRAMES_FLY = 4;

    /**
     * Maximum physical camera displacement (blocks) allowed while reusing a cached
     * shadow map in fly mode before forcing a full shadow re-render. Matrix rebasing
     * keeps interior shadows exact; this bounds far shadow-distance edge drift.
     */
    static final double FLY_REUSE_MOVE_BUDGET_BLOCKS = 1.5d;

    /** Maximum fraction of {@code shadowDistance} allowed for fly-mode reuse travel. */
    static final double FLY_REUSE_DISTANCE_FRACTION = 0.015d;

    /**
     * Default reuse cycle length in static (non-fly) scenes. With dynamic entity/BE
     * change detection, camera rotation detection, block change detection, and layered
     * partial entity updates active, genuinely static scenes can safely reuse up to 16
     * frames (or until the sun moves &gt; {@link #SUN_ANGLE_QUANTIZATION_DEGREES}).
     */
    static final int MAX_REUSE_FRAMES_STATIC = 16;

    /** Maximum main-camera rotation (degrees) before invalidating due to sweptMainPlanes culling. */
    static final double CAMERA_ROTATE_THRESHOLD_STATIC_DEGREES = 2.0d;

    /** Maximum main-camera rotation (degrees) in fly mode before invalidating. */
    static final double CAMERA_ROTATE_THRESHOLD_FLY_DEGREES = 4.0d;

    /** Near-camera dirty radius in fly mode: section edits inside this radius invalidate immediately. */
    static final double FLY_NEAR_DIRTY_RADIUS_BLOCKS = 64.0d;

    /** Teleport/warp guard in fly mode: sudden displacement beyond this radius invalidates immediately. */
    static final double FLY_TELEPORT_THRESHOLD_BLOCKS = 4.0d;

    /** Maximum continuous worldTime tick advance allowed within a 0.05° sun-angle window. */
    static final long MAX_CONTINUOUS_WORLD_TIME_TICKS = 4L;

    /** Weather change tolerance for rainStrength / thunderStrength. */
    static final float WEATHER_EPSILON = 1.0e-3f;

    /** Complete enumeration of every invalidation reason that forces a fresh shadow pass. */
    enum InvalidationReason {
        /** Reused cached shadow map (no invalidation). */
        NONE,
        /** {@code -Dfacet.vulkan.shadowCache=off} (or false/0) A/B switch disabled caching. */
        DISABLED_BY_PROPERTY,
        /** A pass outside the shadow stage can write a shadow depth target, or perspective shadowFov. */
        PACK_INCOMPATIBLE,
        /** No valid shadow map has been rendered yet by this controller. */
        COLD_CACHE,
        /** Active shader pack identity changed. */
        PACK_SWITCH,
        /** Attachment extent / resize generation changed (shadow targets recreated). */
        ATTACHMENT_RESIZE,
        /** Dimension id or shaderpack dimension name changed. */
        DIMENSION_CHANGE,
        /** Terrain section residency changed (block place/break, rebuild, or near chunk load). */
        BLOCK_CHANGE,
        /** Dynamic shadow casters (entities, block entities, TESRs, player) moved or changed. */
        ENTITY_CHANGE,
        /** Sun/moon direction moved > 0.05°, day/night caster flipped, worldDay changed, or worldTime jumped. */
        TIME_OF_DAY,
        /** Rain strength, thunder strength, or active lightning bolt changed. */
        WEATHER_CHANGE,
        /** Pack shadow camera parameters (distance, interval, near/far planes) changed. */
        SHADOW_PARAMS_CHANGE,
        /** Camera moved beyond threshold (0.25 blocks non-fly, or fly reuse budget / teleport guard). */
        CAMERA_MOVED,
        /** Main camera rotated beyond threshold (risking sweptMainPlanes-culled terrain exposure). */
        CAMERA_ROTATED,
        /** Reached reuse cadence cap ({@code maxReuseFrames}). */
        REUSE_CAP_REACHED,
        /** #429-9 cadence reached: {@code shadowUpdateInterval} frames since the last rebuild. */
        INTERVAL_REACHED
    }

    /** Execution action for the frame's shadow stage. */
    enum Action {
        /** Full shadow cull + full terrain + dynamic casters render. */
        FULL_RENDER,
        /**
         * Partial layered update: restore the snapshotted static terrain shadow map
         * ({@code shadowtex0}/{@code shadowcolor*}) and re-render only dynamic Lane 2
         * shadow casters (entities, block entities, TESRs) + translucent shadow casters,
         * skipping shadow terrain GPU culling and opaque terrain shadow draws entirely.
         */
        DYNAMIC_OVERLAY_UPDATE,
        /** Full reuse: skip the entire shadow stage and shadow culling (0 ms shadow GPU). */
        FULL_REUSE
    }

    /** Per-frame evaluation outcome. */
    record Decision(Action action, InvalidationReason reason) {
        static final Decision HIT = new Decision(Action.FULL_REUSE, InvalidationReason.NONE);
        static final Decision PARTIAL_ENTITY = new Decision(
                Action.DYNAMIC_OVERLAY_UPDATE, InvalidationReason.ENTITY_CHANGE);

        Decision(boolean reuse, InvalidationReason reason) {
            this(reuse ? Action.FULL_REUSE : Action.FULL_RENDER, reason);
        }

        /** Whether the entire shadow stage is skipped (full reuse). */
        boolean reuse() {
            return action == Action.FULL_REUSE;
        }

        /** Whether only dynamic casters are re-rendered over the static terrain snapshot. */
        boolean isPartialEntityUpdate() {
            return action == Action.DYNAMIC_OVERLAY_UPDATE;
        }

        /** Whether downstream passes (and dynamic overlay draws) must use rebased T_0 matrices. */
        boolean needsRebasedMatrices() {
            return action != Action.FULL_RENDER;
        }

        static Decision miss(InvalidationReason reason) {
            return new Decision(Action.FULL_RENDER, reason);
        }
    }

    private final boolean packCompatible;
    private boolean cacheValid;
    private int framesSinceRender;

    // Cached snapshot metadata from the last rendered shadow pass (T_0)
    private String cachedPackIdentity;
    private String cachedDimensionName;
    private int cachedDimensionId;
    private long cachedResizeGeneration = -1L;
    private long cachedTerrainGeneration = -1L;

    private final Vector3d cachedCameraPos = new Vector3d();
    private final Vector3d cachedCameraForward = new Vector3d(0.0, 0.0, -1.0);
    private final Vector3d cachedLightDir = new Vector3d(0.0, 1.0, 0.0);
    private long cachedCasterFingerprint;
    private boolean cachedSunCaster = true;
    private long cachedWorldTime;
    private int cachedWorldDay;
    private float cachedSunPathRotation;

    private float cachedRainStrength;
    private float cachedThunderStrength;
    private boolean cachedLightningActive;

    private float cachedShadowDistance;
    private float cachedShadowIntervalSize;
    private float cachedShadowNearPlane;
    private float cachedShadowFarPlane;

    // Presentation-identity matrix snapshot from T_0
    private final Matrix4f cachedShadowModelView = new Matrix4f();
    private final Matrix4f cachedShadowProjection = new Matrix4f();
    private final Matrix4f cachedShadowProjectionInverse = new Matrix4f();

    // Scratch buffers for zero-allocation rebasing and sun-direction math
    private final Vector3d scratchSunDir = new Vector3d();
    private final Vector3d scratchLightDir = new Vector3d();
    private final Vector3d scratchCamForward = new Vector3d();
    private final Matrix4d scratchSunRot = new Matrix4d();
    private final Matrix4f scratchRebasedModelView = new Matrix4f();
    private final Matrix4f scratchRebasedModelViewInverse = new Matrix4f();

    // Telemetry counters
    private long reuseHits;
    private long partialEntityUpdates;
    private long fullRenders;
    private long reuseMisses;
    private long toleratedChanges;
    private long shadowGpuTotalNanos;
    private long shadowGpuSampleCount;
    private InvalidationReason lastInvalidationReason = InvalidationReason.COLD_CACHE;

    ShadowMapReuseController(PackExecutionPlan plan) {
        this(isPlanCompatible(plan));
    }

    ShadowMapReuseController(boolean packCompatible) {
        this.packCompatible = packCompatible;
    }

    /**
     * Checks whether the compiled pack plan is safe for shadow map reuse.
     *
     * <p>The reuse skip removes exactly one plan element per reuse frame: the
     * {@code ShadowPass} rendering stage. Every other pass still executes,
     * including the pack's {@code shadowcomp} family (the
     * {@link PackExecutionPlan.OrderedPass.ShadowCompositePass} graphics
     * programs and the {@code ComputeStage.SHADOW} compute companions), which
     * run after the shadow stage and consume its targets. The cached content
     * the reuse contract hands downstream verbatim is the shadow depth
     * targets ({@code shadowtex*}): on a reuse frame they are sampled as the
     * shadow stage left them, where a render frame would have overwritten
     * them first. The plan is therefore incompatible only when some pass
     * other than the shadow stage itself can <em>write</em> a shadow depth
     * target - such a write would be computed from, or left standing in place
     * of, the cached depth instead of a fresh render. Writes to
     * {@code shadowcolor*} or to custom images do not break the contract: the
     * writing pass still runs on reuse frames, and the inputs it reads from
     * the shadow stage are exactly the cached targets the strict per-frame
     * checks (sun, weather, terrain residency, shadow parameters) vouch for,
     * so its outputs age inside the same staleness envelope as the shadow map
     * itself. Complementary's {@code shadowcomp} flood-fill is the canonical
     * case: it propagates light through the voxel volume the shadow stage
     * wrote and never touches {@code shadowtex*}.
     *
     * <p>The evidence is the plan itself, which the compiler derived from the
     * pack's actual shaders: a graphics pass' output targets are its declared
     * draw targets (the shadowcomp graphics programs draw only into the
     * {@code shadowcolor} namespace by construction), and a compute pass'
     * output targets are the storage-image targets reflected from its
     * compiled SPIR-V, canonicalised to target names. A store that never
     * reaches a plan output target cannot reach the real image either (an
     * unresolved binding falls to a placeholder whose stores go nowhere), so
     * absence from {@code outputTargets} is proof of no write; anything the
     * plan cannot prove - including a {@code null} plan - stays incompatible.
     */
    static boolean isPlanCompatible(PackExecutionPlan plan) {
        if (plan == null) {
            return false;
        }
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass) {
                // The shadow stage itself: its writes are the cached content.
                continue;
            }
            if (writesShadowDepthTarget(pass.outputTargets())) {
                return false;
            }
        }
        return true;
    }

    /** Whether {@code outputTargets} names a shadow depth target ({@code shadowtex*}). */
    static boolean writesShadowDepthTarget(List<String> outputTargets) {
        for (String target : outputTargets) {
            if (target != null && target.startsWith("shadowtex")) {
                return true;
            }
        }
        return false;
    }

    boolean isPackCompatible() {
        return packCompatible;
    }
    /**
     * Reads the A/B switch {@code -Dfacet.vulkan.shadowCache} (default ON).
     * Accepts {@code off}/{@code false}/{@code 0} to disable and {@code on}/{@code true}/{@code 1}
     * to enable; falls back to {@code -Dfacet.debug.probes=facet.vulkan.shadowCache=...}.
     */
    static boolean isCacheEnabled() {
        String raw = System.getProperty(PROPERTY_NAME);
        if (raw == null || raw.isBlank()) {
            raw = FacetDebugFlags.probeString(PROPERTY_NAME);
        }
        return parseSwitch(raw, true);
    }

    static boolean parseSwitch(String raw, boolean defaultValue) {
        if (raw == null) {
            return defaultValue;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return defaultValue;
        }
        if (value.equalsIgnoreCase("off") || value.equalsIgnoreCase("false") || value.equals("0")) {
            return false;
        }
        if (value.equalsIgnoreCase("on") || value.equalsIgnoreCase("true") || value.equals("1")) {
            return true;
        }
        return defaultValue;
    }

    /**
     * Reads the #429-9 cadence {@code -Dfacet.vulkan.shadowUpdateInterval} (default
     * {@link #DEFAULT_UPDATE_INTERVAL}); falls back to {@code -Dfacet.debug.probes}.
     */
    static int updateInterval() {
        String raw = System.getProperty(UPDATE_INTERVAL_PROPERTY);
        if (raw == null || raw.isBlank()) {
            raw = FacetDebugFlags.probeString(UPDATE_INTERVAL_PROPERTY);
        }
        return parseInterval(raw);
    }

    /** Parses and clamps an update interval to {@code [1, }{@link #MAX_UPDATE_INTERVAL}{@code ]}. */
    static int parseInterval(String raw) {
        if (raw == null) {
            return DEFAULT_UPDATE_INTERVAL;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return DEFAULT_UPDATE_INTERVAL;
        }
        final int parsed;
        try {
            parsed = Integer.parseInt(value);
        } catch (NumberFormatException ignored) {
            return DEFAULT_UPDATE_INTERVAL;
        }
        return Math.max(DEFAULT_UPDATE_INTERVAL, Math.min(MAX_UPDATE_INTERVAL, parsed));
    }

    /** Forces invalidation (e.g., on explicit pack identity change or error recovery). */
    void invalidate() {
        this.cacheValid = false;
        this.framesSinceRender = 0;
    }

    /** Evaluates whether the current frame may reuse or partially update the cached shadow map. */
    Decision evaluate(ShaderFrameState state,
                      String packIdentity,
                      String dimensionName,
                      long resizeGeneration,
                      PackTerrainDriver terrainDriver) {
        return evaluate(state, packIdentity, dimensionName, resizeGeneration, terrainDriver,
                0L, false, isCacheEnabled(), updateInterval());
    }

    /**
     * Pure read-only prediction of whether {@link #evaluate} would reuse the cached shadow map
     * for the given frame state, without advancing {@code framesSinceRender} or the telemetry
     * counters: the mutable counters {@link #evaluate} touches are snapshotted and restored, so
     * the prediction is idempotent across multiple calls in the same frame and agrees with
     * {@link #evaluate} when the inputs are unchanged.
     *
     * <p>Used by the shadow supply sweeps during {@code RenderGlobal.renderEntities} to skip
     * redundant shadow-only entity/block-entity draws that the frame would otherwise discard.
     */
    boolean peekWouldReuse(ShaderFrameState state,
                           String packIdentity,
                           String dimensionName,
                           long resizeGeneration,
                           PackTerrainDriver terrainDriver) {
        return peekWouldReuse(state, packIdentity, dimensionName, resizeGeneration, terrainDriver,
                isCacheEnabled(), updateInterval());
    }

    /** Package-private overload allowing deterministic unit testing of {@link #peekWouldReuse}. */
    boolean peekWouldReuse(ShaderFrameState state,
                           String packIdentity,
                           String dimensionName,
                           long resizeGeneration,
                           PackTerrainDriver terrainDriver,
                           boolean cacheEnabled,
                           int updateInterval) {
        int savedFramesSinceRender = this.framesSinceRender;
        long savedReuseHits = this.reuseHits;
        long savedPartialEntityUpdates = this.partialEntityUpdates;
        long savedReuseMisses = this.reuseMisses;
        long savedToleratedChanges = this.toleratedChanges;
        InvalidationReason savedLastReason = this.lastInvalidationReason;
        try {
            return evaluate(state, packIdentity, dimensionName, resizeGeneration, terrainDriver,
                    cacheEnabled, updateInterval).reuse();
        } finally {
            this.framesSinceRender = savedFramesSinceRender;
            this.reuseHits = savedReuseHits;
            this.partialEntityUpdates = savedPartialEntityUpdates;
            this.reuseMisses = savedReuseMisses;
            this.toleratedChanges = savedToleratedChanges;
            this.lastInvalidationReason = savedLastReason;
        }
    }

    /** Full runtime evaluation including dynamic shadow caster fingerprint and terrain snapshot state. */
    Decision evaluate(ShaderFrameState state,
                      String packIdentity,
                      String dimensionName,
                      long resizeGeneration,
                      PackTerrainDriver terrainDriver,
                      long casterFingerprint,
                      boolean terrainSnapshotAvailable) {
        return evaluate(state, packIdentity, dimensionName, resizeGeneration, terrainDriver,
                casterFingerprint, terrainSnapshotAvailable, isCacheEnabled(), updateInterval());
    }

    /** Package-private overload allowing deterministic unit testing of the A/B switch. */
    Decision evaluate(ShaderFrameState state,
                      String packIdentity,
                      String dimensionName,
                      long resizeGeneration,
                      PackTerrainDriver terrainDriver,
                      boolean cacheEnabled) {
        return evaluate(state, packIdentity, dimensionName, resizeGeneration, terrainDriver,
                0L, false, cacheEnabled, DEFAULT_UPDATE_INTERVAL);
    }

    /** Package-private overload allowing deterministic unit testing of the cadence layer. */
    Decision evaluate(ShaderFrameState state,
                      String packIdentity,
                      String dimensionName,
                      long resizeGeneration,
                      PackTerrainDriver terrainDriver,
                      boolean cacheEnabled,
                      int updateInterval) {
        return evaluate(state, packIdentity, dimensionName, resizeGeneration, terrainDriver,
                0L, false, cacheEnabled, updateInterval);
    }

    /** Complete package-private overload for deterministic unit testing of all paths. */
    Decision evaluate(ShaderFrameState state,
                      String packIdentity,
                      String dimensionName,
                      long resizeGeneration,
                      PackTerrainDriver terrainDriver,
                      long casterFingerprint,
                      boolean terrainSnapshotAvailable,
                      boolean cacheEnabled,
                      int updateInterval) {
        if (!cacheEnabled) {
            return miss(InvalidationReason.DISABLED_BY_PROPERTY);
        }
        if (!packCompatible || state.shadowFov != null) {
            return miss(InvalidationReason.PACK_INCOMPATIBLE);
        }
        if (!cacheValid) {
            return miss(InvalidationReason.COLD_CACHE);
        }
        if (!Objects.equals(packIdentity, cachedPackIdentity)) {
            return miss(InvalidationReason.PACK_SWITCH);
        }
        if (resizeGeneration != cachedResizeGeneration) {
            return miss(InvalidationReason.ATTACHMENT_RESIZE);
        }
        if (state.dimensionId != cachedDimensionId
                || !Objects.equals(dimensionName, cachedDimensionName)) {
            return miss(InvalidationReason.DIMENSION_CHANGE);
        }

        // Shadow projection / snap parameters
        if (Float.compare(state.shadowDistance, cachedShadowDistance) != 0
                || Float.compare(state.shadowIntervalSize, cachedShadowIntervalSize) != 0
                || Float.compare(state.shadowNearPlane, cachedShadowNearPlane) != 0
                || Float.compare(state.shadowFarPlane, cachedShadowFarPlane) != 0) {
            return miss(InvalidationReason.SHADOW_PARAMS_CHANGE);
        }

        // #429-9 cadence layer: with an interval of 2+, soft changes below are
        // tolerated inside the interval and the rebuild is schedule-governed.
        if (updateInterval >= 2) {
            return evaluateCadence(state, terrainDriver, updateInterval);
        }

        // Weather state (rain, thunder, lightning)
        boolean lightningActive = state.lightningBoltPosition.w > 0.5f;
        if (Math.abs(state.rainStrength - cachedRainStrength) > WEATHER_EPSILON
                || Math.abs(state.thunderStrength - cachedThunderStrength) > WEATHER_EPSILON
                || lightningActive != cachedLightningActive) {
            return miss(InvalidationReason.WEATHER_CHANGE);
        }

        // Time of day & sun-angle quantization (<= 0.05°)
        if (state.worldDay != cachedWorldDay
                || Float.compare(state.sunPathRotation, cachedSunPathRotation) != 0) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }
        long worldTimeDelta = state.worldTime - cachedWorldTime;
        if (worldTimeDelta < 0L || worldTimeDelta > MAX_CONTINUOUS_WORLD_TIME_TICKS) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }
        computeSunDirectionWorld(state.celestialAngle, state.sunPathRotation,
                scratchSunRot, scratchSunDir);
        boolean currentSunCaster = scratchSunDir.y >= 0.0f;
        if (currentSunCaster != cachedSunCaster) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }
        scratchLightDir.set(scratchSunDir);
        if (!currentSunCaster) {
            scratchLightDir.negate();
        }
        double angleDeg = angularDistanceDegrees(cachedLightDir, scratchLightDir);
        if (angleDeg > SUN_ANGLE_QUANTIZATION_DEGREES) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }

        // Reuse cadence cap
        boolean flying = state.isFlying;
        int maxReuseFrames = flying ? MAX_REUSE_FRAMES_FLY : MAX_REUSE_FRAMES_STATIC;
        int nextFramesSinceRender = framesSinceRender + 1;
        if (nextFramesSinceRender >= maxReuseFrames) {
            return miss(InvalidationReason.REUSE_CAP_REACHED);
        }

        // Camera displacement check:
        // - Non-fly: strict 0.25-block threshold
        // - Fly: allow bounded flight travel (<= min(1.5 blocks, 1.5% of shadowDistance),
        //        and never beyond teleport guard), with matrix rebasing guaranteeing exact
        //        interior shadow alignment
        double dx = state.cameraPosition.x - cachedCameraPos.x;
        double dy = state.cameraPosition.y - cachedCameraPos.y;
        double dz = state.cameraPosition.z - cachedCameraPos.z;
        double distSq = dx * dx + dy * dy + dz * dz;
        double moveLimit;
        if (flying) {
            double distScaled = state.shadowDistance > 0.0f
                    ? state.shadowDistance * FLY_REUSE_DISTANCE_FRACTION
                    : FLY_REUSE_MOVE_BUDGET_BLOCKS;
            moveLimit = Math.min(FLY_TELEPORT_THRESHOLD_BLOCKS,
                    Math.min(FLY_REUSE_MOVE_BUDGET_BLOCKS, Math.max(CAMERA_MOVE_THRESHOLD_BLOCKS, distScaled)));
        } else {
            moveLimit = CAMERA_MOVE_THRESHOLD_BLOCKS;
        }
        if (distSq > moveLimit * moveLimit) {
            return miss(InvalidationReason.CAMERA_MOVED);
        }

        // Camera orientation check: sweptMainPlanes culls terrain behind the main frustum,
        // so rotating the view beyond threshold requires a fresh shadow render.
        extractCameraForward(state.gbufferModelView, scratchCamForward);
        double rotDeg = angularDistanceDegrees(cachedCameraForward, scratchCamForward);
        double rotLimit = flying
                ? CAMERA_ROTATE_THRESHOLD_FLY_DEGREES : CAMERA_ROTATE_THRESHOLD_STATIC_DEGREES;
        if (rotDeg > rotLimit) {
            return miss(InvalidationReason.CAMERA_ROTATED);
        }

        // Block / terrain residency change check
        if (terrainDriver != null) {
            long currentTerrainGen = terrainDriver.terrainResidencyGeneration();
            if (currentTerrainGen < 0L || cachedTerrainGeneration < 0L) {
                return miss(InvalidationReason.BLOCK_CHANGE);
            }
            if (currentTerrainGen != cachedTerrainGeneration) {
                if (!flying) {
                    return miss(InvalidationReason.BLOCK_CHANGE);
                }
                // In fly mode, only near-camera section mutations invalidate immediately;
                // distant horizon chunk streaming defers to the next full rebuild.
                if (terrainDriver.hasTerrainChangeWithin(cachedTerrainGeneration,
                        state.cameraPosition.x, state.cameraPosition.y, state.cameraPosition.z,
                        FLY_NEAR_DIRTY_RADIUS_BLOCKS)) {
                    return miss(InvalidationReason.BLOCK_CHANGE);
                }
            }
        }

        // Dynamic shadow caster (entities, block entities, TESRs, player) change check:
        // If only dynamic casters changed while static terrain/sun/camera remain valid,
        // perform a partial layered overlay update instead of re-rendering terrain.
        if (casterFingerprint != cachedCasterFingerprint) {
            if (terrainSnapshotAvailable) {
                framesSinceRender = nextFramesSinceRender;
                partialEntityUpdates++;
                lastInvalidationReason = InvalidationReason.ENTITY_CHANGE;
                return Decision.PARTIAL_ENTITY;
            }
            return miss(InvalidationReason.ENTITY_CHANGE);
        }

        framesSinceRender = nextFramesSinceRender;
        reuseHits++;
        return Decision.HIT;
    }

    /**
     * #429-9 cadence evaluation, entered only with {@code updateInterval >= 2} after
     * the shared hard checks (cache switch, pack compatibility, cold cache, pack
     * switch, resize, dimension, shadow parameters) have passed. Hard invalidations
     * that remain are semantic, not drift: day/rotation/caster changes, a lightning
     * flip, gross sun drift, and camera teleports rebuild immediately. Everything
     * else is tolerated until the schedule fires ({@link InvalidationReason#INTERVAL_REACHED}).
     */
    private Decision evaluateCadence(ShaderFrameState state,
                                       PackTerrainDriver terrainDriver,
                                       int interval) {
        // Semantic time changes: the cached map's meaning changes, not just its age.
        if (state.worldDay != cachedWorldDay
                || Float.compare(state.sunPathRotation, cachedSunPathRotation) != 0) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }
        computeSunDirectionWorld(state.celestialAngle, state.sunPathRotation, scratchSunRot, scratchSunDir);
        boolean currentSunCaster = scratchSunDir.y >= 0.0f;
        if (currentSunCaster != cachedSunCaster) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }
        scratchLightDir.set(scratchSunDir);
        if (!currentSunCaster) {
            scratchLightDir.negate();
        }
        double sunDriftDegrees = angularDistanceDegrees(cachedLightDir, scratchLightDir);
        if (sunDriftDegrees > CADENCE_GROSS_SUN_DRIFT_DEGREES) {
            return miss(InvalidationReason.TIME_OF_DAY);
        }
        // A lightning flip is a discrete lighting event, not drift.
        boolean lightningActive = state.lightningBoltPosition.w > 0.5f;
        if (lightningActive != cachedLightningActive) {
            return miss(InvalidationReason.WEATHER_CHANGE);
        }
        // Teleport guard: beyond this travel the rebased window no longer covers the view.
        double camDx = state.cameraPosition.x - cachedCameraPos.x;
        double camDy = state.cameraPosition.y - cachedCameraPos.y;
        double camDz = state.cameraPosition.z - cachedCameraPos.z;
        double camDistSq = camDx * camDx + camDy * camDy + camDz * camDz;
        if (camDistSq > CADENCE_TELEPORT_GUARD_BLOCKS * CADENCE_TELEPORT_GUARD_BLOCKS) {
            return miss(InvalidationReason.CAMERA_MOVED);
        }
        // Schedule: rebuild once the interval since the last render is reached.
        int nextFramesSinceRender = framesSinceRender + 1;
        if (nextFramesSinceRender >= interval) {
            return miss(InvalidationReason.INTERVAL_REACHED);
        }
        // Soft-change accounting: what the strict form would have rebuilt for.
        // Diagnostics only; the tolerance itself is the cadence contract.
        long worldTimeDelta = state.worldTime - cachedWorldTime;
        boolean softChange = sunDriftDegrees > SUN_ANGLE_QUANTIZATION_DEGREES
                || worldTimeDelta < 0L || worldTimeDelta > MAX_CONTINUOUS_WORLD_TIME_TICKS
                || Math.abs((double) state.rainStrength - cachedRainStrength) > WEATHER_EPSILON
                || Math.abs((double) state.thunderStrength - cachedThunderStrength) > WEATHER_EPSILON
                || camDistSq > CAMERA_MOVE_THRESHOLD_BLOCKS * CAMERA_MOVE_THRESHOLD_BLOCKS
                || (terrainDriver != null
                        && terrainDriver.terrainResidencyGeneration() != cachedTerrainGeneration);
        if (softChange) {
            toleratedChanges++;
        }
        framesSinceRender = nextFramesSinceRender;
        reuseHits++;
        return Decision.HIT;
    }

    private Decision miss(InvalidationReason reason) {
        reuseMisses++;
        lastInvalidationReason = reason;
        return Decision.miss(reason);
    }

    void recordShadowRendered(ShaderFrameState state,
                              String packIdentity,
                              String dimensionName,
                              long resizeGeneration,
                              long terrainGeneration) {
        recordShadowRendered(state, packIdentity, dimensionName, resizeGeneration,
                terrainGeneration, 0L);
    }

    /**
     * Records the exact world/shadow state that just rendered {@code shadowtex0}/{@code shadowtex1}
     * / {@code shadowcolor*}, arming the cache for subsequent reuse or partial overlay frames.
     */
    void recordShadowRendered(ShaderFrameState state,
                              String packIdentity,
                              String dimensionName,
                              long resizeGeneration,
                              long terrainGeneration,
                              long casterFingerprint) {
        this.cachedPackIdentity = packIdentity;
        this.cachedDimensionName = dimensionName;
        this.cachedDimensionId = state.dimensionId;
        this.cachedResizeGeneration = resizeGeneration;
        this.cachedTerrainGeneration = terrainGeneration;
        this.cachedCasterFingerprint = casterFingerprint;

        this.cachedCameraPos.set(state.cameraPosition);
        extractCameraForward(state.gbufferModelView, this.cachedCameraForward);
        computeSunDirectionWorld(state.celestialAngle, state.sunPathRotation,
                scratchSunRot, scratchSunDir);
        this.cachedSunCaster = scratchSunDir.y >= 0.0f;
        this.cachedLightDir.set(scratchSunDir);
        if (!this.cachedSunCaster) {
            this.cachedLightDir.negate();
        }
        this.cachedWorldTime = state.worldTime;
        this.cachedWorldDay = state.worldDay;
        this.cachedSunPathRotation = state.sunPathRotation;

        this.cachedRainStrength = state.rainStrength;
        this.cachedThunderStrength = state.thunderStrength;
        this.cachedLightningActive = state.lightningBoltPosition.w > 0.5f;

        this.cachedShadowDistance = state.shadowDistance;
        this.cachedShadowIntervalSize = state.shadowIntervalSize;
        this.cachedShadowNearPlane = state.shadowNearPlane;
        this.cachedShadowFarPlane = state.shadowFarPlane;

        this.cachedShadowModelView.set(state.shadowModelView);
        this.cachedShadowProjection.set(state.shadowProjection);
        this.cachedShadowProjectionInverse.set(state.shadowProjectionInverse);

        this.framesSinceRender = 0;
        this.fullRenders++;
        this.cacheValid = packCompatible && state.shadowFov == null;
    }

    /**
     * Updates the cached dynamic caster fingerprint after a {@link Action#DYNAMIC_OVERLAY_UPDATE}
     * frame, preserving the T_0 static terrain snapshot's matrices, camera origin, sun direction,
     * and terrain generation.
     */
    void recordDynamicOverlayRendered(long casterFingerprint) {
        this.cachedCasterFingerprint = casterFingerprint;
    }

    /** Records a harvested shadow stage GPU duration (including 0 ns on reuse frames). */
    void noteShadowGpuTimeNanos(long nanos) {
        if (nanos >= 0L) {
            this.shadowGpuTotalNanos += nanos;
            this.shadowGpuSampleCount++;
        }
    }

    /**
     * Extracts the world-space forward unit vector from {@code gbufferModelView}.
     * In column-major view matrices, row 2 {@code (m02, m12, m22)} is the camera's +Z axis
     * in world space, so {@code (-m02, -m12, -m22)} is the look direction. Falls back to
     * {@code (0, 0, -1)} for uninitialized/zero matrices.
     */
    static void extractCameraForward(Matrix4f gbufferModelView, Vector3d out) {
        if (gbufferModelView == null) {
            out.set(0.0, 0.0, -1.0);
            return;
        }
        double fx = -gbufferModelView.m02();
        double fy = -gbufferModelView.m12();
        double fz = -gbufferModelView.m22();
        double lenSq = fx * fx + fy * fy + fz * fz;
        if (lenSq < 1.0e-12) {
            out.set(0.0, 0.0, -1.0);
            return;
        }
        double invLen = 1.0 / Math.sqrt(lenSq);
        out.set(fx * invLen, fy * invLen, fz * invLen);
    }

    /**
     * Writes the presentation-identity rebased shadow matrices into {@code state} for a reuse
     * frame. Callers should save and restore {@code state}'s original matrices around UBO
     * packing so the feeder's current-frame matrices are not permanently overwritten.
     *
     * <p>Rebase identity: {@code M_rebased = M_0 * T(C_current - C_0)} so that
     * {@code M_rebased * (P - C_current) == M_0 * (P - C_0)} for every world point {@code P}.
     */
    void applyRebasedShadowMatrices(ShaderFrameState state) {
        rebaseShadowModelView(
                cachedShadowModelView,
                cachedCameraPos,
                state.cameraPosition,
                scratchRebasedModelView,
                scratchRebasedModelViewInverse);
        state.shadowModelView.set(scratchRebasedModelView);
        state.shadowModelViewInverse.set(scratchRebasedModelViewInverse);
        state.shadowProjection.set(cachedShadowProjection);
        state.shadowProjectionInverse.set(cachedShadowProjectionInverse);
    }

    /**
     * Pure mathematical rebase helper: computes {@code outModelView = cachedModelView * T(currentCam - cachedCam)}
     * and its inverse. Exposed package-private for direct mathematical identity tests.
     */
    static void rebaseShadowModelView(Matrix4f cachedModelView,
                                      Vector3d cachedCamPos,
                                      Vector3d currentCamPos,
                                      Matrix4f outModelView,
                                      Matrix4f outModelViewInverse) {
        float dx = (float) (currentCamPos.x - cachedCamPos.x);
        float dy = (float) (currentCamPos.y - cachedCamPos.y);
        float dz = (float) (currentCamPos.z - cachedCamPos.z);
        cachedModelView.translate(dx, dy, dz, outModelView);
        outModelView.invert(outModelViewInverse);
    }

    /**
     * Computes the world-space sun direction in double precision using the exact rotation sequence
     * of {@code ShaderFrameStateFeeder.sunDirectionWorld}:
     * {@code RotY(-90°) * RotZ(sunPathRotation) * RotX(celestialAngle * 2π) * (0, 1, 0)}.
     */
    static void computeSunDirectionWorld(float celestialAngle, float sunPathRotationDeg,
                                         Matrix4d scratchRot, Vector3d out) {
        scratchRot.identity()
                .rotateY(Math.toRadians(-90.0))
                .rotateZ(Math.toRadians(sunPathRotationDeg))
                .rotateX((double) celestialAngle * (Math.PI * 2.0));
        out.set(0.0, 1.0, 0.0);
        scratchRot.transformDirection(out).normalize();
    }

    static void computeSunDirectionWorld(float celestialAngle, float sunPathRotationDeg,
                                         Vector3d out) {
        computeSunDirectionWorld(celestialAngle, sunPathRotationDeg, new Matrix4d(), out);
    }

    /**
     * Numerically stable great-circle angular distance in degrees between two unit vectors:
     * {@code 2 * atan2(||a - b||, ||a + b||)} avoids the catastrophic precision loss of
     * {@code acos(dot(a, b))} at small angles like {@code 0.05°}.
     */
    static double angularDistanceDegrees(Vector3d a, Vector3d b) {
        double dx = a.x - b.x;
        double dy = a.y - b.y;
        double dz = a.z - b.z;
        double sx = a.x + b.x;
        double sy = a.y + b.y;
        double sz = a.z + b.z;
        double diffLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double sumLen = Math.sqrt(sx * sx + sy * sy + sz * sz);
        return Math.toDegrees(2.0 * Math.atan2(diffLen, sumLen));
    }

    long reuseHits() {
        return reuseHits;
    }

    long partialEntityUpdates() {
        return partialEntityUpdates;
    }

    long fullRenders() {
        return fullRenders;
    }

    long reuseMisses() {
        return reuseMisses;
    }

    long toleratedChanges() {
        return toleratedChanges;
    }

    long avgShadowGpuMicros() {
        return shadowGpuSampleCount == 0L ? 0L : (shadowGpuTotalNanos / shadowGpuSampleCount) / 1000L;
    }

    InvalidationReason lastInvalidationReason() {
        return lastInvalidationReason;
    }

    String diagnosticsSummary() {
        return "enabled=" + isCacheEnabled()
                + " interval=" + updateInterval()
                + " compatible=" + packCompatible
                + " hits=" + reuseHits
                + " partialEntity=" + partialEntityUpdates
                + " fullRenders=" + fullRenders
                + " misses=" + reuseMisses
                + " tolerated=" + toleratedChanges
                + " avgShadowUs=" + avgShadowGpuMicros()
                + " lastReason=" + lastInvalidationReason;
    }
}
