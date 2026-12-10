/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.core.shader;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * The Lane 2 capture ledger: the pure accounting half of the Lane2Windows wiring
 * (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29). During the world pass the frame's
 * Lane 2 draw inputs are captured here with sequential input ids; at the pass' return
 * the capture is sealed, and the pack windows consume each input exactly once - drawn
 * into its program, or skipped under a named reason. Capture and real draws are counted
 * as separate units, as the ruling's acceptance requires: a captured input is not a
 * draw, and the readings keep the two apart per window and per kind.
 *
 * <p>The state machine is deliberately small and total: a session is OPEN (capturing),
 * then SEALED (consumable), then CLOSED (settled). Capturing into a sealed session,
 * consuming from an open one, consuming one input twice, or opening a session over an
 * unsettled one are all refused and counted - they are the fault shapes the ruling's
 * fault-injection acceptance names (early release, carry-over, unclosed scope), and the
 * counters are how a leg proves they stayed at zero.
 *
 * <p>Program resolution is the catalog's own naming (the non-terrain catalog resolves
 * each program id through its fallback chain at compile time, so the name asked for
 * here is the name the catalog carries): the sky splits on whether the draw samples a
 * texture (the dome and the horizon plane are {@code gbuffers_skybasic}; the sun, moon
 * and stars are {@code gbuffers_skytextured}), entities and block entities split on the
 * draw's translucency, the destroy-progress tail draws under
 * {@code gbuffers_damagedblock} and the world border under
 * {@code gbuffers_textured_lit} (the programs Iris's own render conditions select for
 * those phases), and an input whose kind names no program is consumed as
 * {@link SkipReason#UNCLASSIFIED} - counted, never guessed into a program.
 */
public final class Lane2CaptureLedger {

    /** What a captured input is, as the capture seat classified it. */
    public enum InputKind {
        SKY, ENTITY, BLOCK_ENTITY, PARTICLE, TESR, MODEL, HAND, CLOUD, WEATHER, WATER,
        DESTROY, WORLD_BORDER, OTHER
    }

    /**
     * The sub-stage of a {@link InputKind#SKY} input, as the capture seat classified
     * it (render-stage subdivision, EXE-08): vanilla's {@code renderSky} draws the
     * sky as several distinct parts - the dome and horizon plane, the sunset glow
     * fan, the sun quad, the moon quad, the star field and, below the horizon, the
     * void - and pack sky programs branch on exactly that distinction through the
     * {@code renderStage} uniform ({@code MC_RENDER_STAGE_SUNSET} and its siblings).
     * The capture seat reads the sub-stage from the sky sub-section open at the
     * draw's submit; {@link #NONE} is both the non-sky inputs' value and a sky
     * input drawn outside every sub-section (the dome and the horizon plane), which
     * the window side reads as the plain sky stage. The value is carried
     * uninterpreted like the texture facts: the ordinal mapping lives with the
     * consumer ({@code PackLane2Windows}), so this table cannot drift from the
     * pack compiler's define table unnoticed - the render-stage contract test pins
     * the two against each other.
     */
    public enum SkySubStage {
        NONE, SUNSET, SUN, MOON, STARS, VOID
    }

    /** The window a kind belongs to in the main view. */
    public enum Window {
        SHADOW, SKY, ENTITIES, TRANSLUCENT_TAIL
    }

    /** Why an input was consumed without a draw. */
    public enum SkipReason {
        /** The pack does not define the input's program for this stage. */
        NO_PROGRAM,
        /** The captured layout or draw mode has no pack equivalent. */
        ABI_UNSUPPORTED,
        /** The kind names no program; counted rather than guessed. */
        UNCLASSIFIED,
        /** A shadow caster whose viewpoint cannot be supplied (kept for census use). */
        VIEWPOINT_UNAVAILABLE,
        /** The window's per-frame staging (vertex bytes or uniform slices) ran out. */
        STAGING_OVERFLOW,
        /** The pack's own directives turned this input's kind off for the stage. */
        DISABLED_BY_DIRECTIVE,
        /**
         * An entity caster beyond the pack's entity shadow distance
         * ({@code entityShadowDistanceMul} scaled base distance): the caster
         * is real and enabled, but too far from the viewpoint to enter the
         * shadow map (issue #442).
         */
        DISTANCE_CULLED,
        /**
         * The shadow stage was skipped because the S-4 shadow map cache reused
         * the previous shadow map for this frame; the caster is accounted for
         * as skipped rather than lost.
         */
        SHADOW_CACHE_REUSED
    }

    /**
     * One captured input's identity: its sequential id and its classification facts.
     * The two texture components are the draw's raw texture state at the capture seat
     * (the bound texture name and whether texturing was enabled), carried uninterpreted
     * so a leg can read the classification's inputs beside its result: the sky split
     * turns on them, and a bound name alone does not mean the draw sampled. The sky
     * sub-stage is the one the capture seat read for a {@link InputKind#SKY} input
     * ({@link SkySubStage#NONE} for every other kind). The last component marks an
     * input the shadow supply sweep drove (R-176 ruling, NEON-R176-RULING-2026-12-01):
     * it exists for the shadow window alone, its {@link #window()} is
     * {@link Window#SHADOW} ahead of every kind classification, and the main windows
     * refuse it - it was never part of the game's own main pass.
     */
    public record Input(long id, InputKind kind, boolean translucent, boolean samplesTexture,
                        int formatId, int vertexCount, int drawMode,
                        int boundTextureName, boolean texture2dEnabled,
                        SkySubStage skySubStage, boolean shadowOnly,
                        boolean polygonOffsetEnabled, float polygonOffsetFactor,
                        float polygonOffsetUnits) {

        /**
         * The pre-item25 form: no polygon offset was captured for the input
         * (the offset the game had in effect for the draw, vanilla's destroy
         * overlay issuing {@code glPolygonOffset(-3, -3)} being the seat that
         * matters, is carried by the 15-component form the capture seat now
         * uses; every other seat keeps this form and its meaning).
         */
        public Input(long id, InputKind kind, boolean translucent, boolean samplesTexture,
                     int formatId, int vertexCount, int drawMode,
                     int boundTextureName, boolean texture2dEnabled,
                     SkySubStage skySubStage, boolean shadowOnly) {
            this(id, kind, translucent, samplesTexture, formatId, vertexCount, drawMode,
                    boundTextureName, texture2dEnabled, skySubStage, shadowOnly,
                    false, 0.0f, 0.0f);
        }

        /** The window of the main view this input is consumed by. */
        public Window window() {
            if (shadowOnly) {
                return Window.SHADOW;
            }
            return switch (kind) {
                case SKY -> Window.SKY;
                case ENTITY, BLOCK_ENTITY, TESR, MODEL, DESTROY -> Window.ENTITIES;
                case PARTICLE, HAND, CLOUD, WEATHER, WATER, WORLD_BORDER -> Window.TRANSLUCENT_TAIL;
                case OTHER -> Window.ENTITIES;
            };
        }

        /** Whether this input's kind casts into the shadow window. */
        public boolean castsShadow() {
            return switch (kind) {
                case ENTITY, BLOCK_ENTITY, TESR, MODEL, WATER -> true;
                default -> false;
            };
        }

        /**
         * The non-terrain program this input draws under in the main view, or null when
         * the kind names none (consumed as {@link SkipReason#UNCLASSIFIED}).
         */
        public String programName() {
            return switch (kind) {
                case SKY -> samplesTexture ? "gbuffers_skytextured" : "gbuffers_skybasic";
                case ENTITY, MODEL -> translucent
                        ? "gbuffers_entities_translucent" : "gbuffers_entities";
                case BLOCK_ENTITY, TESR -> translucent
                        ? "gbuffers_block_translucent" : "gbuffers_block";
                case PARTICLE -> translucent
                        ? "gbuffers_particles_translucent" : "gbuffers_particles";
                case HAND -> translucent
                        ? "gbuffers_hand_water" : "gbuffers_hand";
                case CLOUD -> "gbuffers_clouds";
                case WEATHER -> "gbuffers_weather";
                case WATER -> "gbuffers_water";
                case DESTROY -> "gbuffers_damagedblock";
                case WORLD_BORDER -> "gbuffers_textured_lit";
                case OTHER -> null;
            };
        }

        /**
         * The program this input draws under in the shadow window: water casts
         * through the pack's {@code shadow_water} program (the translucent-caster
         * form), every other caster through the plain {@code shadow} program.
         */
        public String shadowProgramName() {
            return kind == InputKind.WATER ? "shadow_water" : "shadow";
        }
    }

    /** The session's lifecycle states. */
    public enum State {
        OPEN, SEALED, CLOSED
    }

    /**
     * A point-in-time copy of the session's counters, for the verification summary.
     * The capture side splits into the main pass' own inputs and the shadow supply
     * sweep's (R-176 ruling): {@code captured == capturedMain + capturedShadowOnly}
     * holds by construction, and each view's conservation law is stated over its
     * own population - the main law over {@code capturedMain}, the shadow law over
     * {@code shadowEligible} (the inputs the shadow window may consume: the kind
     * casters and every shadow-only input).
     */
    public record Counters(
            long captured,
            Map<InputKind, Long> capturedByKind,
            Map<String, Long> capturedByProgram,
            Map<SkySubStage, Long> capturedBySkySubStage,
            long drawnMain,
            long drawnShadow,
            Map<SkipReason, Long> skippedMain,
            Map<SkipReason, Long> skippedShadow,
            long duplicateConsume,
            long consumeBeforeSeal,
            long unmatchedConsume,
            long captureAfterSeal,
            long capturedMain,
            long capturedShadowOnly,
            long shadowEligible) {

        /** Main-pass inputs captured but not yet consumed in the main view. */
        public long unconsumedMain() {
            long skipped = skippedMain.values().stream().mapToLong(Long::longValue).sum();
            return capturedMain - drawnMain - skipped;
        }

        /**
         * Shadow-eligible inputs not yet consumed in the shadow view. On a frame
         * whose shadow window ran this reads zero once every eligible input was
         * drawn or skipped; on a frame with no shadow pass it simply reports the
         * unrun window's population - the sweep never runs there, so
         * {@code capturedShadowOnly} is zero and the reading is not a defect.
         */
        public long unconsumedShadow() {
            long skipped = skippedShadow.values().stream().mapToLong(Long::longValue).sum();
            return shadowEligible - drawnShadow - skipped;
        }
    }

    private static final SkipReason[] SKIP_REASONS = SkipReason.values();

    private final List<Input> inputs = new ArrayList<>();
    private final List<Input> inputsView = java.util.Collections.unmodifiableList(inputs);
    private boolean[] consumedMain;
    private boolean[] consumedShadow;
    private State state = State.OPEN;
    private long nextId = 1L;

    private long drawnMain;
    private long drawnShadow;
    private final long[] skippedMain = new long[SKIP_REASONS.length];
    private final long[] skippedShadow = new long[SKIP_REASONS.length];
    private long duplicateConsume;
    private long consumeBeforeSeal;
    private long unmatchedConsume;
    private long captureAfterSeal;

    /**
     * @param capacityHint how many inputs a frame of this scene shape usually carries;
     *                     the consumption marks start there and grow with the capture, so
     *                     an unexpectedly large frame still accounts exactly
     */
    public Lane2CaptureLedger(int capacityHint) {
        int capacity = Math.max(64, capacityHint);
        this.consumedMain = new boolean[capacity];
        this.consumedShadow = new boolean[capacity];
    }

    private void ensureMarkCapacity(int index) {
        if (index < consumedMain.length) {
            return;
        }
        int grown = Math.max(index + 1, consumedMain.length * 2);
        consumedMain = java.util.Arrays.copyOf(consumedMain, grown);
        consumedShadow = java.util.Arrays.copyOf(consumedShadow, grown);
    }

    public State state() {
        return state;
    }

    /**
     * Records one captured input and returns its id (sequential from 1 within the
     * session). Returns -1 and counts the attempt when the session is no longer open -
     * a capture landing after the seal belongs to no frame and must not join this one.
     */
    public long capture(InputKind kind, boolean translucent, boolean samplesTexture,
                        int formatId, int vertexCount, int drawMode,
                        int boundTextureName, boolean texture2dEnabled,
                        SkySubStage skySubStage) {
        return capture(kind, translucent, samplesTexture, formatId, vertexCount, drawMode,
                boundTextureName, texture2dEnabled, skySubStage, false);
    }

    /**
     * The shadow supply sweep's form of {@link #capture}: the input is marked
     * shadow-only (R-176 ruling) - the shadow window is its only consumer, and the
     * main windows refuse it. The plain form above delegates here with
     * {@code shadowOnly = false}, so every pre-ruling capture keeps its meaning.
     */
    public long capture(InputKind kind, boolean translucent, boolean samplesTexture,
                        int formatId, int vertexCount, int drawMode,
                        int boundTextureName, boolean texture2dEnabled,
                        SkySubStage skySubStage, boolean shadowOnly) {
        return capture(kind, translucent, samplesTexture, formatId, vertexCount, drawMode,
                boundTextureName, texture2dEnabled, skySubStage, shadowOnly,
                false, 0.0f, 0.0f);
    }

    /**
     * The polygon-offset-carrying form of {@link #capture} (item 25 residue):
     * the offset the game had in effect for the draw rides on the input so the
     * pack window that replays it can re-issue it as a Vulkan depth bias -
     * before this form existed the value was snapshot on the capture seat's
     * group but fell at this ledger boundary, so pack DESTROY replays drew
     * with no bias at all.
     */
    public long capture(InputKind kind, boolean translucent, boolean samplesTexture,
                        int formatId, int vertexCount, int drawMode,
                        int boundTextureName, boolean texture2dEnabled,
                        SkySubStage skySubStage, boolean shadowOnly,
                        boolean polygonOffsetEnabled, float polygonOffsetFactor,
                        float polygonOffsetUnits) {
        if (state != State.OPEN) {
            captureAfterSeal++;
            return -1L;
        }
        long id = nextId++;
        ensureMarkCapacity((int) (id - 1L));
        inputs.add(new Input(id, kind, translucent, samplesTexture,
                formatId, vertexCount, drawMode, boundTextureName, texture2dEnabled,
                skySubStage == null ? SkySubStage.NONE : skySubStage, shadowOnly,
                polygonOffsetEnabled, polygonOffsetFactor, polygonOffsetUnits));
        return id;
    }

    /** The captured inputs, in capture order (ids ascending). */
    public List<Input> inputs() {
        return inputsView;
    }

    /** Seals the capture: no more inputs; consumption may begin. Idempotent. */
    public void seal() {
        if (state == State.OPEN) {
            state = State.SEALED;
        }
    }

    /** Closes the session at settlement; consumption after this is unmatched by rule. */
    public void close() {
        state = State.CLOSED;
    }

    /**
     * Resets this ledger to a fresh {@link State#OPEN} state so the owning frame coordinator
     * can reuse its backing list and consumption mark arrays across frames without per-frame
     * reallocation.
     */
    public void reset() {
        int used = (int) Math.min(nextId - 1L, consumedMain.length);
        if (used > 0) {
            java.util.Arrays.fill(consumedMain, 0, used, false);
            java.util.Arrays.fill(consumedShadow, 0, used, false);
        }
        inputs.clear();
        state = State.OPEN;
        nextId = 1L;
        drawnMain = 0L;
        drawnShadow = 0L;
        java.util.Arrays.fill(skippedMain, 0L);
        java.util.Arrays.fill(skippedShadow, 0L);
        duplicateConsume = 0L;
        consumeBeforeSeal = 0L;
        unmatchedConsume = 0L;
        captureAfterSeal = 0L;
    }

    private boolean markConsumed(boolean[] marks, long id) {
        if (state == State.OPEN) {
            consumeBeforeSeal++;
            return false;
        }
        if (state == State.CLOSED || id < 1L || id > inputs.size()) {
            unmatchedConsume++;
            return false;
        }
        int index = (int) (id - 1L);
        if (marks[index]) {
            duplicateConsume++;
            return false;
        }
        marks[index] = true;
        return true;
    }

    /**
     * Whether a main-view consumption of this id names a shadow-only input. The
     * main windows must never consume one (R-176 ruling): the attempt is refused
     * and counted as unmatched, beside the ledger's other refusal counters, so a
     * window bug that reached for one stays visible instead of silently absorbing
     * a shadow supply input into the main view's accounting.
     */
    private boolean refuseShadowOnlyForMain(long id) {
        int index = (int) (id - 1L);
        if (index >= 0 && index < inputs.size() && inputs.get(index).shadowOnly()) {
            unmatchedConsume++;
            return true;
        }
        return false;
    }

    /** Consumes one input in the main view as drawn. */
    public boolean consumeDrawnMain(long id) {
        if (refuseShadowOnlyForMain(id)) {
            return false;
        }
        if (markConsumed(consumedMain, id)) {
            drawnMain++;
            return true;
        }
        return false;
    }

    /** Consumes one input in the main view as skipped under a named reason. */
    public boolean consumeSkippedMain(long id, SkipReason reason) {
        if (refuseShadowOnlyForMain(id)) {
            return false;
        }
        if (markConsumed(consumedMain, id)) {
            skippedMain[reason.ordinal()]++;
            return true;
        }
        return false;
    }

    /** Consumes one input in the shadow window as drawn. */
    public boolean consumeDrawnShadow(long id) {
        if (markConsumed(consumedShadow, id)) {
            drawnShadow++;
            return true;
        }
        return false;
    }

    /** Consumes one input in the shadow window as skipped under a named reason. */
    public boolean consumeSkippedShadow(long id, SkipReason reason) {
        if (markConsumed(consumedShadow, id)) {
            skippedShadow[reason.ordinal()]++;
            return true;
        }
        return false;
    }

    /** Whether an input was already consumed in the main view. */
    public boolean consumedMain(long id) {
        int index = (int) (id - 1L);
        return index >= 0 && index < consumedMain.length && consumedMain[index];
    }

    /** The session's counters, copied. */
    public Counters counters() {
        EnumMap<InputKind, Long> byKind = new EnumMap<>(InputKind.class);
        Map<String, Long> byProgram = new java.util.LinkedHashMap<>();
        EnumMap<SkySubStage, Long> bySkySubStage = new EnumMap<>(SkySubStage.class);
        long shadowOnlyCount = 0L;
        long eligible = 0L;
        for (Input input : inputs) {
            byKind.merge(input.kind(), 1L, Long::sum);
            String program = input.programName();
            byProgram.merge(program == null ? "unclassified" : program, 1L, Long::sum);
            if (input.kind() == InputKind.SKY) {
                // The sky sub-stage breakdown (q-facet-v040-0853): byProgram alone
                // cannot separate the dome (NONE) from the sun quad (SUN) inside
                // gbuffers_skytextured's population, and the sun's renderStage
                // supply is exactly what a sky leg has to verify per input.
                bySkySubStage.merge(input.skySubStage(), 1L, Long::sum);
            }
            if (input.shadowOnly()) {
                shadowOnlyCount++;
            }
            if (input.shadowOnly() || input.castsShadow()) {
                eligible++;
            }
        }
        EnumMap<SkipReason, Long> skippedMainMap = new EnumMap<>(SkipReason.class);
        EnumMap<SkipReason, Long> skippedShadowMap = new EnumMap<>(SkipReason.class);
        for (int i = 0; i < SKIP_REASONS.length; i++) {
            if (skippedMain[i] != 0L) {
                skippedMainMap.put(SKIP_REASONS[i], skippedMain[i]);
            }
            if (skippedShadow[i] != 0L) {
                skippedShadowMap.put(SKIP_REASONS[i], skippedShadow[i]);
            }
        }
        return new Counters(inputs.size(), java.util.Collections.unmodifiableMap(byKind),
                java.util.Collections.unmodifiableMap(byProgram),
                java.util.Collections.unmodifiableMap(bySkySubStage),
                drawnMain, drawnShadow,
                Map.copyOf(skippedMainMap), Map.copyOf(skippedShadowMap),
                duplicateConsume, consumeBeforeSeal, unmatchedConsume, captureAfterSeal,
                inputs.size() - shadowOnlyCount, shadowOnlyCount, eligible);
    }
}
