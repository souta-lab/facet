/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.soutalab.facet.core.FacetDebugFlags;

import java.util.function.Function;

/**
 * #429-9: the shadow map's thinning rebuild (cadence cap plus change detection).
 * <p>
 * The pack engine used to redraw the whole shadow map every frame - every resident
 * caster into a 2048 squared depth target - which made the shadow stage the largest
 * single GPU stage of a BSL frame (RX 6400 median 11.31 ms, 64% of the stage total,
 * S7 wave-2 step 2). This tracker decides, per frame, whether the shadow stage has to
 * be rebuilt or whether the previous frame's map can be sampled unchanged.
 * <p>
 * <b>Correctness boundary.</b> A reused frame is <em>not</em> allowed to sample a frozen
 * map through this frame's matrices. The map is drawn under one shadow camera; sampling
 * it with a different pair of matrices shifts every shadow. So a rebuild frame captures
 * the four shadow matrices it drew with, and a reuse frame installs exactly that snapshot
 * into the frame state before the uniforms are packed (the invariant Neon's S-4 ruling
 * states). What stays stale is only what a frozen camera implies: the sun direction lags
 * by at most {@code cadenceFrames - 1} frames (0.05 degrees of game-angle travel is well
 * beyond a frame at the default 2), and dynamic casters (entities, block entities, the
 * player) keep their previous frame's position for the same bound. At the default cadence
 * of 2 the map is at most one frame old, which is the "every other frame" form the ruling
 * specifies and a strict -50% of the shadow cost.
 * <p>
 * <b>Signals (each one verified to exist in the tree, inventory in
 * IMPL-V041-SHADOW-THIN-2026-12-04.md):</b>
 * <ol>
 *   <li>{@code ShaderFrameState.celestialAngle} - the frame's raw celestial angle, the
 *       single input the shadow view rotation and the caster side are built from.</li>
 *   <li>{@code ShaderFrameState.cameraPosition} - the shadow camera's centre before the
 *       pack's {@code shadowIntervalSize} texel snap; a teleport-sized move past the
 *       threshold rebuilds so the frozen map keeps covering the view.</li>
 *   <li>{@code PackTerrainDriver.terrainGeneration()} - the resident
 *       {@code TerrainSectionStore}'s monotonic generation (section add / remove /
 *       rebuild, i.e. block edits and chunk arrivals).</li>
 *   <li>the frame's shadow configuration - {@code shadowDistance}, {@code shadowNearPlane},
 *       {@code shadowFarPlane}, {@code shadowFov}, {@code shadowIntervalSize},
 *       {@code sunPathRotation}, the attachment resize generation and the pack identity.</li>
 * </ol>
 * There is no per-section dirty event queue and no per-caster motion signal at the frame
 * head (the Lane 2 capture ledger carries no model views), so the store generation is
 * treated as one whole-store dirty signal and caster motion is bounded by the cadence
 * instead of triggering rebuilds - a rebuild on every moving caster would give back the
 * whole win.
 * <p>
 * <b>Switch.</b> Enabled by default. The kill switch and the knobs ride the single
 * consolidated {@code -Dfacet.debug.probes} property (R-352's minimal set), so no new
 * direct {@code -Dfacet.*} key is registered:
 * {@code facet.debug.shadowMapReuse=off} (also {@code 0}/{@code false}/{@code no}),
 * {@code facet.debug.shadowMapReuseFrames=N} (1..8, default 2),
 * {@code facet.debug.shadowMapReuseAngleDeg=D} (default 0.05),
 * {@code facet.debug.shadowMapReuseMoveBlocks=B} (default 16).
 * {@code facet.debug.shadowMapReuseFrames=1} rebuilds every frame - the exact pre-#429-9
 * behaviour - which is the A/B arm a leg uses.
 */
final class ShadowMapReuse {

    /** The kill switch / mode. {@code off} turns the reuse off (rebuild every frame). */
    static final String PROBE_ENABLED = "facet.debug.shadowMapReuse";
    /** The cadence: the map is rebuilt once every N frames. */
    static final String PROBE_CADENCE = "facet.debug.shadowMapReuseFrames";
    /** The sun-angle threshold, in degrees of game-angle travel. */
    static final String PROBE_ANGLE_DEG = "facet.debug.shadowMapReuseAngleDeg";
    /** The camera-move threshold, in blocks of shadow-camera centre travel. */
    static final String PROBE_MOVE_BLOCKS = "facet.debug.shadowMapReuseMoveBlocks";

    /** The default cadence: rebuild every second frame, reuse exactly one frame. */
    static final int DEFAULT_CADENCE = 2;
    /** The default sun-angle threshold: 0.05 degrees of game angle (the ruling's figure). */
    static final float DEFAULT_ANGLE_DEGREES = 0.05f;
    /** The default camera-move threshold, in blocks (the ortho window is 2 * shadowDistance). */
    static final double DEFAULT_MOVE_BLOCKS = 16.0;
    /**
     * The cadence ceiling. A typo in a probe must not be able to make the map
     * arbitrarily stale: the guarantee "staleness <= cadence - 1 frames" is only
     * useful while the cadence is small, and 8 frames of a frozen sun is already
     * far past anything a pack's shadow filter tolerates.
     */
    static final int MAX_CADENCE = 8;

    /** The frame's shadow settings that make a frozen map invalid when they change. */
    record Config(boolean enabled, int cadenceFrames, float angleStep, double moveBlocks) {

        Config {
            if (cadenceFrames < 1) {
                throw new IllegalArgumentException("cadenceFrames must be >= 1, got " + cadenceFrames);
            }
            if (!(angleStep >= 0.0f) || !(moveBlocks >= 0.0f)) {
                throw new IllegalArgumentException(
                        "thresholds must be finite and non-negative, got angle=" + angleStep
                                + " move=" + moveBlocks);
            }
        }

        /** The shipped default: enabled, rebuild every second frame. */
        static Config defaults() {
            return new Config(true, DEFAULT_CADENCE,
                    DEFAULT_ANGLE_DEGREES / 360.0f, DEFAULT_MOVE_BLOCKS);
        }

        /**
         * Reads the config through {@code lookup}, which returns the raw probe value or
         * null. The seam exists so tests pin the parsing and the clamps without touching
         * the JVM's system properties.
         */
        static Config from(Function<String, String> lookup) {
            boolean enabled = parseEnabled(lookup.apply(PROBE_ENABLED));
            int cadence = clamp(parseInt(lookup.apply(PROBE_CADENCE), DEFAULT_CADENCE),
                    1, MAX_CADENCE);
            float degrees = clampFloat(parseFloat(lookup.apply(PROBE_ANGLE_DEG),
                    DEFAULT_ANGLE_DEGREES), 0.0f, 90.0f);
            double blocks = clampDouble(parseDouble(lookup.apply(PROBE_MOVE_BLOCKS),
                    DEFAULT_MOVE_BLOCKS), 0.0, 4096.0);
            return new Config(enabled, cadence, degrees / 360.0f, blocks);
        }

        /** The live config: the consolidated probes property, the shipped default when absent. */
        static Config current() {
            return from(key -> FacetDebugFlags.probeString(key));
        }

        /** The cadence a disabled config still reports; 1 is the honest "no reuse". */
        int effectiveCadence() {
            return enabled ? cadenceFrames : 1;
        }

        private static boolean parseEnabled(String raw) {
            if (raw == null || raw.isEmpty()) {
                return true;
            }
            String value = raw.trim().toLowerCase(java.util.Locale.ROOT);
            return switch (value) {
                case "off", "false", "0", "no", "disabled", "none" -> false;
                default -> true;
            };
        }

        private static int parseInt(String raw, int fallback) {
            if (raw == null || raw.isEmpty()) {
                return fallback;
            }
            try {
                return Integer.parseInt(raw.trim());
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }

        private static float parseFloat(String raw, float fallback) {
            if (raw == null || raw.isEmpty()) {
                return fallback;
            }
            try {
                float value = Float.parseFloat(raw.trim());
                return Float.isFinite(value) ? value : fallback;
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }

        private static double parseDouble(String raw, double fallback) {
            if (raw == null || raw.isEmpty()) {
                return fallback;
            }
            try {
                double value = Double.parseDouble(raw.trim());
                return Double.isFinite(value) ? value : fallback;
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }

        private static int clamp(int value, int min, int max) {
            return Math.max(min, Math.min(max, value));
        }

        private static float clampFloat(float value, float min, float max) {
            return Math.max(min, Math.min(max, value));
        }

        private static double clampDouble(double value, double min, double max) {
            return Math.max(min, Math.min(max, value));
        }
    }

    /** Why a frame rebuilt (or reused) the map - reported, and pinned by the tests. */
    enum Trigger {
        /** Reuse is off: every frame rebuilds. */
        DISABLED,
        /** No map on record yet (the executor's first shadow frame). */
        FIRST_FRAME,
        /** The frame's shadow configuration changed (directives, resize, pack). */
        CONFIGURATION,
        /** The terrain store's generation moved (block edits, chunk arrivals). */
        TERRAIN,
        /** The sun moved past the angle threshold. */
        SUN_ANGLE,
        /** The shadow camera's centre moved past the block threshold. */
        CAMERA_MOVE,
        /** The cadence cap reached: the map may not be older than cadence - 1 frames. */
        CADENCE,
        /** Nothing that matters changed and the cadence has room: sample the old map. */
        REUSE;

        boolean rebuild() {
            return this != REUSE;
        }
    }

    /** One frame's decision: whether to rebuild, why, and the map's age in frames. */
    record Decision(boolean rebuild, Trigger trigger, int ageFrames) {
    }

    /**
     * The per-executor tracker: the last rebuild's inputs, the matrix snapshot that frame
     * drew with, and the census counters the diagnostics summary reads.
     */
    static final class Tracker {

        private final Config config;
        private boolean hasSnapshot;
        private long lastRebuildFrame = -1L;
        private float lastAngle;
        private double lastX;
        private double lastY;
        private double lastZ;
        private long lastTerrainGeneration;
        private long lastConfiguration;
        private long rebuilds;
        private long reuses;
        private Trigger lastTrigger = Trigger.FIRST_FRAME;
        private final float[] modelView = new float[16];
        private final float[] modelViewInverse = new float[16];
        private final float[] projection = new float[16];
        private final float[] projectionInverse = new float[16];

        Tracker(Config config) {
            this.config = java.util.Objects.requireNonNull(config, "config");
        }

        Tracker() {
            this(Config.current());
        }

        Config config() {
            return config;
        }

        /**
         * Decides this frame's rebuild. The checks run strongest-first so the reported
         * trigger is the one that actually mattered: an invalidation (configuration,
         * terrain) outranks the sun's drift, which outranks the cadence cap.
         *
         * @param frameId            the frame's id (the coordinator's monotonic counter)
         * @param celestialAngle     the frame's raw celestial angle
         * @param cameraX/Y/Z        the frame's camera position (the shadow camera's centre
         *                           before the pack's texel snap)
         * @param terrainGeneration  the resident terrain store's generation
         * @param configuration      the frame's shadow configuration key
         */
        Decision decide(long frameId, float celestialAngle,
                        double cameraX, double cameraY, double cameraZ,
                        long terrainGeneration, long configuration) {
            if (!config.enabled()) {
                lastRebuildFrame = frameId;
                lastTrigger = Trigger.DISABLED;
                rebuilds++;
                return new Decision(true, Trigger.DISABLED, 0);
            }
            int age = (int) Math.max(0L, frameId - lastRebuildFrame);
            if (!hasSnapshot) {
                return rebuild(frameId, Trigger.FIRST_FRAME, age);
            }
            if (frameId < lastRebuildFrame) {
                // The frame counter went backwards (a world reload): nothing on record
                // describes this frame's camera, so the map is rebuilt unconditionally.
                return rebuild(frameId, Trigger.FIRST_FRAME, 0);
            }
            if (configuration != lastConfiguration) {
                return rebuild(frameId, Trigger.CONFIGURATION, age);
            }
            if (terrainGeneration != lastTerrainGeneration) {
                return rebuild(frameId, Trigger.TERRAIN, age);
            }
            if (!(Math.abs(celestialAngle - lastAngle) <= config.angleStep())) {
                return rebuild(frameId, Trigger.SUN_ANGLE, age);
            }
            double dx = cameraX - lastX;
            double dy = cameraY - lastY;
            double dz = cameraZ - lastZ;
            if (dx * dx + dy * dy + dz * dz > config.moveBlocks() * config.moveBlocks()) {
                return rebuild(frameId, Trigger.CAMERA_MOVE, age);
            }
            if (age >= config.cadenceFrames()) {
                // The cap: a map drawn `cadence` frames ago is due, whatever else held.
                return rebuild(frameId, Trigger.CADENCE, age);
            }
            reuses++;
            lastTrigger = Trigger.REUSE;
            return new Decision(false, Trigger.REUSE, age);
        }

        private Decision rebuild(long frameId, Trigger trigger, int age) {
            hasSnapshot = true;
            lastRebuildFrame = frameId;
            lastTrigger = trigger;
            rebuilds++;
            return new Decision(true, trigger, age);
        }

        /**
         * Records the geometry of a rebuild: the frame's shadow inputs and the four
         * matrices the map is about to be drawn with. The executor calls this on the
         * rebuild branch, before the shadow stage records.
         */
        void noteRebuildInputs(float celestialAngle, double cameraX, double cameraY,
                               double cameraZ, long terrainGeneration, long configuration) {
            lastAngle = celestialAngle;
            lastX = cameraX;
            lastY = cameraY;
            lastZ = cameraZ;
            lastTerrainGeneration = terrainGeneration;
            lastConfiguration = configuration;
        }

        /** Copies the four shadow matrices of the frame that drew the map. */
        void captureMatrices(Matrix4fc shadowModelView, Matrix4fc shadowModelViewInverse,
                             Matrix4fc shadowProjection, Matrix4fc shadowProjectionInverse) {
            shadowModelView.get(modelView);
            shadowModelViewInverse.get(modelViewInverse);
            shadowProjection.get(projection);
            shadowProjectionInverse.get(projectionInverse);
        }

        /**
         * Installs the snapshot into the frame state a reuse frame packs its uniforms
         * from: the map and the matrices that sample it must come from the same frame,
         * or every shadow shifts by the camera's motion.
         *
         * @return false when no snapshot exists (the caller must then rebuild)
         */
        boolean installMatrices(Matrix4f shadowModelView, Matrix4f shadowModelViewInverse,
                                Matrix4f shadowProjection, Matrix4f shadowProjectionInverse) {
            if (!hasSnapshot) {
                return false;
            }
            shadowModelView.set(modelView);
            shadowModelViewInverse.set(modelViewInverse);
            shadowProjection.set(projection);
            shadowProjectionInverse.set(projectionInverse);
            return true;
        }

        long rebuilds() {
            return rebuilds;
        }

        long reuses() {
            return reuses;
        }

        Trigger lastTrigger() {
            return lastTrigger;
        }

        /** The frame age of the snapshot, or 0 before the first rebuild. */
        int snapshotAge(long frameId) {
            return hasSnapshot ? (int) Math.max(0L, frameId - lastRebuildFrame) : 0;
        }

        String summary() {
            return "enabled=" + config.enabled()
                    + " cadence=" + config.cadenceFrames()
                    + " rebuilds=" + rebuilds
                    + " reuses=" + reuses
                    + " last=" + lastTrigger.name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private ShadowMapReuse() {
    }
}
