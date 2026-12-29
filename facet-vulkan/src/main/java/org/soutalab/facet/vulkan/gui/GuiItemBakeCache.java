package org.soutalab.facet.vulkan.gui;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-item GUI bake cache with animation-phase freshness tracking (issue #429, Polydium Candidate 1).
 * <p>
 * Unlike {@code RenderItemMixin}'s context-agnostic {@code (model, color)} vertex-byte cache — which
 * still replays {@code Tessellator.addVertexData} + {@code draw()} into Lane 2 on every frame —
 * this cache tracks 2D baked atlas cells for GUI item icons so static-phase items can be presented
 * with a single textured quad blit and re-baked only on ticks where their animation phase actually
 * advances.
 * <p>
 * Slot identity vs. animation phase:
 * <ul>
 * <li>The LRU slot key is {@code (model identity, tintColor, guiScale, resourceGeneration,
 * lightGeneration)}.</li>
 * <li>Each allocated {@link Cell} stores its {@code bakedAnimationPhase}. When the same item is
 * drawn at a new animation phase, the cache reports {@link LookupOutcome#MISS_PHASE_REBAKE} and
 * reuses the same atlas slot in place instead of allocating a new cell per animation tick.</li>
 * <li>Invalidation on resource reload, shader-pack switch, or GUI scale change bumps the generation
 * and clears all slots.</li>
 * </ul>
 * <p>
 * Threading: render thread only (same confinement as {@code RenderItemMixin} and
 * {@code HudCacheRuntime}). Lookups reuse a caller-supplied {@link LookupResult} and an internal
 * {@link SlotKey} probe so HIT frames allocate zero objects.
 */
public final class GuiItemBakeCache {

    public static final int DEFAULT_COLS = 16;
    public static final int DEFAULT_ROWS = 32;
    public static final int DEFAULT_CAPACITY = DEFAULT_COLS * DEFAULT_ROWS; // 512 cells

    /** Result of probing the bake cache for one GUI item draw. */
    public enum LookupOutcome {
        /** Valid baked cell exists at the current animation phase; blit directly. */
        HIT,
        /** No slot existed; a fresh (or LRU-evicted) slot was allocated and must be baked. */
        MISS_NEW_CELL,
        /** Slot existed for this item, but animationPhase advanced; re-bake into the same slot. */
        MISS_PHASE_REBAKE,
        /** Item is ineligible or cache cannot allocate; caller must draw live. */
        BYPASS
    }

    /** Reusable, allocation-free lookup output populated by {@link #lookup}. */
    public static final class LookupResult {
        public LookupOutcome outcome = LookupOutcome.BYPASS;
        public int slotIndex = -1;
        public float u0;
        public float v0;
        public float u1;
        public float v1;
        public int previousAnimationPhase;
        public int currentAnimationPhase;
        public boolean atlasCleared;

        public void reset() {
            this.outcome = LookupOutcome.BYPASS;
            this.slotIndex = -1;
            this.u0 = 0.0f;
            this.v0 = 0.0f;
            this.u1 = 0.0f;
            this.v1 = 0.0f;
            this.previousAnimationPhase = 0;
            this.currentAnimationPhase = 0;
            this.atlasCleared = false;
        }
    }

    /** Immutable diagnostic snapshot of cache counters and geometry. */
    public record Snapshot(int capacity, int cols, int rows, int activeEntries, int resourceGeneration,
                           int activeGuiScale, long hits, long misses, long phaseRebakes,
                           long evictions, long invalidations, long bypasses) {
    }

    private final int cols;
    private final int rows;
    private final int capacity;
    private final float invCols;
    private final float invRows;

    private final Map<SlotKey, Cell> entries;
    private final int[] freeSlots;
    private int freeTop;
    private final Cell[] cellBySlot;
    private final SlotKey[] keyBySlot;

    /** Reusable lookup probe to keep HIT frames allocation-free. */
    private final SlotKey probe = new SlotKey(null, 0, 0, 0, 0);

    private int resourceGeneration;
    private int activeGuiScale;
    private long hits;
    private long misses;
    private long phaseRebakes;
    private long evictions;
    private long invalidations;
    private long bypasses;

    public GuiItemBakeCache() {
        this(DEFAULT_COLS, DEFAULT_ROWS);
    }

    public GuiItemBakeCache(int cols, int rows) {
        if (cols <= 0 || rows <= 0) {
            throw new IllegalArgumentException("cols and rows must be positive: " + cols + "x" + rows);
        }
        // The slot arrays are sized by the product, so a geometry whose
        // product overflows int must be refused here: 65536x65536 wrapped
        // to capacity 0 (a cache whose first lookup crashed allocating a
        // slot from an empty table), others wrapped negative (failing as
        // NegativeArraySizeException) or to a smaller positive capacity
        // than the geometry names, instead of the
        // IllegalArgumentException every other bad geometry gets.
        if (cols > Integer.MAX_VALUE / rows) {
            throw new IllegalArgumentException(
                    "cols x rows overflows capacity: " + cols + "x" + rows);
        }
        this.cols = cols;
        this.rows = rows;
        this.capacity = cols * rows;
        this.invCols = 1.0f / cols;
        this.invRows = 1.0f / rows;
        this.entries = new LinkedHashMap<>(Math.min(this.capacity, 64), 0.75f, true);
        this.freeSlots = new int[this.capacity];
        this.cellBySlot = new Cell[this.capacity];
        this.keyBySlot = new SlotKey[this.capacity];
        resetFreeSlots();
    }

    private void resetFreeSlots() {
        for (int i = 0; i < this.capacity; i++) {
            this.freeSlots[i] = this.capacity - 1 - i;
            this.cellBySlot[i] = null;
            this.keyBySlot[i] = null;
        }
        this.freeTop = this.capacity;
    }

    public int capacity() {
        return this.capacity;
    }

    public int cols() {
        return this.cols;
    }

    public int rows() {
        return this.rows;
    }

    public int resourceGeneration() {
        return this.resourceGeneration;
    }

    public int activeGuiScale() {
        return this.activeGuiScale;
    }

    /** Records a caller-side bypass (TEISR, enchanted glint, stack-tinted, or nested draw). */
    public void recordBypass() {
        this.bypasses++;
    }

    /**
     * Invalidates every baked cell and advances the resource generation (called on resource reload
     * or shader-pack switch).
     */
    public void invalidateAll() {
        this.resourceGeneration++;
        if (!this.entries.isEmpty() || this.activeGuiScale != 0) {
            this.entries.clear();
            resetFreeSlots();
        }
        this.invalidations++;
    }

    /**
     * Looks up or reserves an atlas cell for one GUI item draw.
     *
     * @param model          resolved {@code IBakedModel} instance (compared by identity)
     * @param tintColor      resolved tint color ({@code -1} for untinted)
     * @param animationPhase combined animation phase of the model's animated sprites
     * @param guiScale       current GUI scale factor (must be {@code > 0})
     * @param lightGeneration quantized GUI lightmap + 3D shading state
     * @param frameId        monotonic frame counter for diagnostics/LRU tracking
     * @param out            reusable output struct populated with outcome, slot index, and UVs
     */
    public void lookup(Object model, int tintColor, int animationPhase, int guiScale,
                       int lightGeneration, long frameId, LookupResult out) {
        out.reset();
        if (model == null || guiScale <= 0) {
            this.bypasses++;
            out.outcome = LookupOutcome.BYPASS;
            return;
        }
        if (this.activeGuiScale != guiScale) {
            if (this.activeGuiScale != 0 && !this.entries.isEmpty()) {
                this.entries.clear();
                resetFreeSlots();
                this.invalidations++;
                out.atlasCleared = true;
            }
            this.activeGuiScale = guiScale;
        }

        SlotKey key = this.probe.set(model, tintColor, guiScale, this.resourceGeneration, lightGeneration);
        Cell existing = this.entries.get(key);
        if (existing != null) {
            existing.lastUsedFrame = frameId;
            if (existing.baked && existing.animationPhase == animationPhase) {
                this.hits++;
                populateResult(out, LookupOutcome.HIT, existing, existing.animationPhase, animationPhase);
                return;
            }
            int prevPhase = existing.animationPhase;
            existing.animationPhase = animationPhase;
            existing.baked = false;
            this.phaseRebakes++;
            populateResult(out, LookupOutcome.MISS_PHASE_REBAKE, existing, prevPhase, animationPhase);
            return;
        }

        int slot = allocateSlot();
        SlotKey storedKey = new SlotKey(model, tintColor, guiScale, this.resourceGeneration, lightGeneration);
        Cell cell = new Cell(slot, animationPhase, frameId);
        this.entries.put(storedKey, cell);
        this.cellBySlot[slot] = cell;
        this.keyBySlot[slot] = storedKey;
        this.misses++;
        populateResult(out, LookupOutcome.MISS_NEW_CELL, cell, animationPhase, animationPhase);
    }

    /** Marks a reserved slot as validly baked so subsequent lookups at the same phase HIT. */
    public void commitBaked(int slotIndex) {
        if (slotIndex < 0 || slotIndex >= this.capacity) {
            return;
        }
        Cell cell = this.cellBySlot[slotIndex];
        if (cell != null) {
            cell.baked = true;
        }
    }

    /**
     * Aborts an in-flight bake (for example, if the GPU redirect failed or an exception occurred)
     * and releases the slot so a half-drawn cell can never be presented.
     */
    public void abortBake(int slotIndex) {
        if (slotIndex < 0 || slotIndex >= this.capacity) {
            return;
        }
        SlotKey key = this.keyBySlot[slotIndex];
        if (key != null) {
            this.entries.remove(key);
            this.keyBySlot[slotIndex] = null;
            this.cellBySlot[slotIndex] = null;
            this.freeSlots[this.freeTop++] = slotIndex;
        }
    }

    public Snapshot snapshot() {
        return new Snapshot(this.capacity, this.cols, this.rows, this.entries.size(),
                this.resourceGeneration, this.activeGuiScale, this.hits, this.misses,
                this.phaseRebakes, this.evictions, this.invalidations, this.bypasses);
    }

    private int allocateSlot() {
        if (this.freeTop > 0) {
            return this.freeSlots[--this.freeTop];
        }
        // Evict the least-recently-used entry (head of access-ordered LinkedHashMap).
        Map.Entry<SlotKey, Cell> eldest = this.entries.entrySet().iterator().next();
        int recycledSlot = eldest.getValue().slotIndex;
        this.entries.remove(eldest.getKey());
        this.cellBySlot[recycledSlot] = null;
        this.keyBySlot[recycledSlot] = null;
        this.evictions++;
        return recycledSlot;
    }

    private void populateResult(LookupResult out, LookupOutcome outcome, Cell cell,
                                int previousPhase, int currentPhase) {
        int col = cell.slotIndex % this.cols;
        int row = cell.slotIndex / this.cols;
        out.outcome = outcome;
        out.slotIndex = cell.slotIndex;
        out.u0 = col * this.invCols;
        out.v0 = row * this.invRows;
        out.u1 = (col + 1) * this.invCols;
        out.v1 = (row + 1) * this.invRows;
        out.previousAnimationPhase = previousPhase;
        out.currentAnimationPhase = currentPhase;
    }

    private static final class Cell {
        final int slotIndex;
        int animationPhase;
        long lastUsedFrame;
        boolean baked;

        Cell(int slotIndex, int animationPhase, long lastUsedFrame) {
            this.slotIndex = slotIndex;
            this.animationPhase = animationPhase;
            this.lastUsedFrame = lastUsedFrame;
        }
    }

    private static final class SlotKey {
        private Object model;
        private int tintColor;
        private int guiScale;
        private int resourceGeneration;
        private int lightGeneration;

        SlotKey(Object model, int tintColor, int guiScale, int resourceGeneration, int lightGeneration) {
            this.model = model;
            this.tintColor = tintColor;
            this.guiScale = guiScale;
            this.resourceGeneration = resourceGeneration;
            this.lightGeneration = lightGeneration;
        }

        SlotKey set(Object model, int tintColor, int guiScale, int resourceGeneration, int lightGeneration) {
            this.model = model;
            this.tintColor = tintColor;
            this.guiScale = guiScale;
            this.resourceGeneration = resourceGeneration;
            this.lightGeneration = lightGeneration;
            return this;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof SlotKey that)) {
                return false;
            }
            return this.model == that.model
                    && this.tintColor == that.tintColor
                    && this.guiScale == that.guiScale
                    && this.resourceGeneration == that.resourceGeneration
                    && this.lightGeneration == that.lightGeneration;
        }

        @Override
        public int hashCode() {
            int h = System.identityHashCode(this.model);
            h = 31 * h + this.tintColor;
            h = 31 * h + this.guiScale;
            h = 31 * h + this.resourceGeneration;
            h = 31 * h + this.lightGeneration;
            return h;
        }
    }
}
