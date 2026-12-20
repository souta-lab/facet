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
        DESTROY, WORLD_BORDER, BEACON_BEAM, ENTITY_GLOWING, ARMOR_GLINT, SPIDER_EYES,
        ITEM, OTHER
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
     *
     * <p>A mutable carrier with the former record's accessor shape and value
     * equality, like {@code LightGridBuilder.PointLight} (#1822 next33): the
     * ledger re-arms the slots of its reused slot pool through {@link #set}
     * instead of allocating one record per captured input per frame.
     */
    public static final class Input {
        private long id;
        private InputKind kind;
        private boolean translucent;
        private boolean samplesTexture;
        private int formatId;
        private int vertexCount;
        private int drawMode;
        private int boundTextureName;
        private boolean texture2dEnabled;
        private SkySubStage skySubStage;
        private boolean shadowOnly;

        public Input(long id, InputKind kind, boolean translucent, boolean samplesTexture,
                     int formatId, int vertexCount, int drawMode,
                     int boundTextureName, boolean texture2dEnabled,
                     SkySubStage skySubStage, boolean shadowOnly) {
            set(id, kind, translucent, samplesTexture, formatId, vertexCount, drawMode,
                    boundTextureName, texture2dEnabled, skySubStage, shadowOnly);
        }

        /**
         * Re-arms this slot with a new captured input's facts (#1822 next77).
         * The ledger owns a slot pool indexed by capture position: a frame's
         * inputs are simultaneously live in the ledger's list until the frame
         * settles, so each position keeps its own slot, and {@link #reset()}
         * returning the list to empty is what makes the slots reusable for the
         * next frame - no consumer reads an input after its frame's reset
         * (the windows, the repack and the counters all run inside the frame,
         * and the ledger's own {@code inputs()} view is cleared by the same
         * reset). The public constructor still allocates a standalone
         * instance, for tests and oracles that hold values side by side.
         * Callers must not retain a pooled instance across a reset.
         */
        void set(long id, InputKind kind, boolean translucent, boolean samplesTexture,
                 int formatId, int vertexCount, int drawMode,
                 int boundTextureName, boolean texture2dEnabled,
                 SkySubStage skySubStage, boolean shadowOnly) {
            this.id = id;
            this.kind = kind;
            this.translucent = translucent;
            this.samplesTexture = samplesTexture;
            this.formatId = formatId;
            this.vertexCount = vertexCount;
            this.drawMode = drawMode;
            this.boundTextureName = boundTextureName;
            this.texture2dEnabled = texture2dEnabled;
            this.skySubStage = skySubStage;
            this.shadowOnly = shadowOnly;
        }

        public long id() { return this.id; }
        public InputKind kind() { return this.kind; }
        public boolean translucent() { return this.translucent; }
        public boolean samplesTexture() { return this.samplesTexture; }
        public int formatId() { return this.formatId; }
        public int vertexCount() { return this.vertexCount; }
        public int drawMode() { return this.drawMode; }
        public int boundTextureName() { return this.boundTextureName; }
        public boolean texture2dEnabled() { return this.texture2dEnabled; }
        public SkySubStage skySubStage() { return this.skySubStage; }
        public boolean shadowOnly() { return this.shadowOnly; }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Input that)) {
                return false;
            }
            return this.id == that.id && this.kind == that.kind
                    && this.translucent == that.translucent
                    && this.samplesTexture == that.samplesTexture
                    && this.formatId == that.formatId
                    && this.vertexCount == that.vertexCount
                    && this.drawMode == that.drawMode
                    && this.boundTextureName == that.boundTextureName
                    && this.texture2dEnabled == that.texture2dEnabled
                    && this.skySubStage == that.skySubStage
                    && this.shadowOnly == that.shadowOnly;
        }

        @Override
        public int hashCode() {
            int h = Long.hashCode(this.id);
            h = 31 * h + (this.kind == null ? 0 : this.kind.hashCode());
            h = 31 * h + Boolean.hashCode(this.translucent);
            h = 31 * h + Boolean.hashCode(this.samplesTexture);
            h = 31 * h + this.formatId;
            h = 31 * h + this.vertexCount;
            h = 31 * h + this.drawMode;
            h = 31 * h + this.boundTextureName;
            h = 31 * h + Boolean.hashCode(this.texture2dEnabled);
            h = 31 * h + (this.skySubStage == null ? 0 : this.skySubStage.hashCode());
            h = 31 * h + Boolean.hashCode(this.shadowOnly);
            return h;
        }

        @Override
        public String toString() {
            return "Input[id=" + this.id + ", kind=" + this.kind
                    + ", translucent=" + this.translucent
                    + ", samplesTexture=" + this.samplesTexture
                    + ", formatId=" + this.formatId
                    + ", vertexCount=" + this.vertexCount
                    + ", drawMode=" + this.drawMode
                    + ", boundTextureName=" + this.boundTextureName
                    + ", texture2dEnabled=" + this.texture2dEnabled
                    + ", skySubStage=" + this.skySubStage
                    + ", shadowOnly=" + this.shadowOnly + "]";
        }

        /** The window of the main view this input is consumed by. */
        public Window window() {
            if (shadowOnly) {
                return Window.SHADOW;
            }
            return switch (kind) {
                case SKY -> Window.SKY;
                case ENTITY, BLOCK_ENTITY, TESR, MODEL, DESTROY, BEACON_BEAM,
                        ENTITY_GLOWING, ARMOR_GLINT, SPIDER_EYES, ITEM -> Window.ENTITIES;
                case PARTICLE, HAND, CLOUD, WEATHER, WATER, WORLD_BORDER -> Window.TRANSLUCENT_TAIL;
                case OTHER -> Window.ENTITIES;
            };
        }

        /** Whether this input's kind casts into the shadow window. */
        public boolean castsShadow() {
            return switch (kind) {
                // The overlay kinds (glowing outline pass, armor/item glint,
                // spider eyes) stay out: they replay geometry the entity's own
                // capture already casts, so casting them again would double the
                // silhouette under a state that is not the caster's.
                case ENTITY, BLOCK_ENTITY, TESR, MODEL, WATER, ITEM -> true;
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
                // The beacon beam (issue #429, Neon ruling 2026-12-01): the beam
                // is a TESR draw, but the pack gives it its own program - routing
                // it through gbuffers_block was the gap the ruling names. The
                // beam never casts a shadow (castsShadow stays false for this
                // kind), and the pack's beacon.beam.depth directive is carried
                // by ShaderProperties.beaconBeamDepth on the compiler side.
                case BEACON_BEAM -> "gbuffers_beaconbeam";
                // The entity-pass overlays the program table names but the
                // capture never routed: the glowing-entity outline pass, the
                // armor/item enchantment glint, the spider/enderman eyes layer,
                // and world item renders. Their blend/depth state is fixed by
                // the ProgramId's built-in defaults, so the translucent split
                // that chooses a *_translucent variant does not apply to them;
                // OptiFine declares no translucent form for any of the four.
                case ENTITY_GLOWING -> "gbuffers_entities_glowing";
                case ARMOR_GLINT -> "gbuffers_armor_glint";
                case SPIDER_EYES -> "gbuffers_spidereyes";
                case ITEM -> "gbuffers_item";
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
    // The slot pool behind {@link #inputs} (#1822 next77): slot i is re-armed
    // for the i-th capture of a frame and returned to the pool by
    // {@link #reset()} clearing the live list, so steady state allocates no
    // Input per capture. The pool only grows to a frame's high-water count.
    private final List<Input> inputSlotPool = new ArrayList<>();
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
        if (state != State.OPEN) {
            captureAfterSeal++;
            return -1L;
        }
        long id = nextId++;
        ensureMarkCapacity((int) (id - 1L));
        SkySubStage stage = skySubStage == null ? SkySubStage.NONE : skySubStage;
        int index = inputs.size();
        Input slot;
        if (index < inputSlotPool.size()) {
            slot = inputSlotPool.get(index);
            slot.set(id, kind, translucent, samplesTexture,
                    formatId, vertexCount, drawMode, boundTextureName, texture2dEnabled,
                    stage, shadowOnly);
        } else {
            slot = new Input(id, kind, translucent, samplesTexture,
                    formatId, vertexCount, drawMode, boundTextureName, texture2dEnabled,
                    stage, shadowOnly);
            inputSlotPool.add(slot);
        }
        inputs.add(slot);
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
