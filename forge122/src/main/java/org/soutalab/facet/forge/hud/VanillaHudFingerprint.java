package org.soutalab.facet.forge.hud;

/**
 * Layer-2 invalidation of the HUD cache ruling (§2.2.2): the vanilla discrete state whose change
 * must reach the presented HUD with zero frames of delay.
 * <p>
 * The class is a primitive comparator, not a hasher: the forge filler writes the current frame's
 * values into {@link Fields} (plain primitives and int ids only, so this class never touches a
 * Minecraft type and is unit-testable head-less), and {@link #changed(Fields)} answers by exact
 * comparison against the previously accepted values. A hash-only decision would let a collision
 * present a stale hotbar; exact comparison of ~40 primitives costs the ruling's ~1 µs budget and
 * cannot collide. After warmup the comparison allocates nothing: the arrays are fixed-size and
 * reused, and {@code changed} copies the accepted values into the held arrays in place.
 * <p>
 * Two ruling inputs are intentionally not fields here. The boss-overlay map signature and the
 * chat line counter have no public, allocation-free accessor on the 1.12.2 client (both live
 * behind private fields of {@code GuiBossOverlay} / {@code GuiNewChat}), and this layer does not
 * use reflection or access transformers to reach them. They are covered instead by layer 3, the
 * tick-synced bounded refresh (default 20 Hz = at most one tick of delay), which the controller
 * drives alongside this fingerprint; the zero-delay guarantee of this layer covers every field
 * that is publicly readable, which is the whole player-state surface (health, food, armour, air,
 * XP, hotbar, potions, scoreboard, mount, game mode).
 */
public final class VanillaHudFingerprint {

    /** Hotbar slots compared per frame: 9 main + 1 offhand. */
    public static final int SLOT_COUNT = 10;
    /** Potion signature slots: the active-effect set is folded into this many (id, amplifier) pairs. */
    public static final int POTION_SLOTS = 16;

    /** The current frame's vanilla discrete state, filled by the forge control point. */
    public static final class Fields {
        public float health;
        public float maxHealth;
        public float absorption;
        public int hurtTime;
        public int foodLevel;
        public float saturation;
        public int armor;
        public int air;
        public float experience;
        public int experienceLevel;
        public int currentItem;
        /** Per slot: item id (0 = empty). */
        public final int[] slotItem = new int[SLOT_COUNT];
        public final int[] slotCount = new int[SLOT_COUNT];
        public final int[] slotDamage = new int[SLOT_COUNT];
        /** Per slot: 1 while the item's cooldown tracker reports the item on cooldown. */
        public final int[] slotCooldown = new int[SLOT_COUNT];
        /** Per slot: 1 while the stack reports an enchantment glint ({@code hasEffect}), 0 otherwise (#2844 gap 3). */
        public final int[] slotGlint = new int[SLOT_COUNT];
        /** Order-independent potion signature: sorted-by-id (id, amplifier) pairs, unused slots 0. */
        public final int[] potionId = new int[POTION_SLOTS];
        public final int[] potionAmplifier = new int[POTION_SLOTS];
        /** Sidebar scoreboard signature (objective identity + folded score values). */
        public int scoreboardSignature;
        /** Riding entity health in half-hearts x100, or -1 when not riding a living mount. */
        public int mountHealthTimes100 = -1;
        /** Entity ID of the ridden entity (living or non-living vehicle), or 0 when not riding (#1130). */
        public int ridingEntityId;
        /** Spectator / creative / adventure bits and the F1 hideGUI bit. */
        public int modeBits;

        public void copyFrom(Fields other) {
            this.health = other.health;
            this.maxHealth = other.maxHealth;
            this.absorption = other.absorption;
            this.hurtTime = other.hurtTime;
            this.foodLevel = other.foodLevel;
            this.saturation = other.saturation;
            this.armor = other.armor;
            this.air = other.air;
            this.experience = other.experience;
            this.experienceLevel = other.experienceLevel;
            this.currentItem = other.currentItem;
            System.arraycopy(other.slotItem, 0, this.slotItem, 0, SLOT_COUNT);
            System.arraycopy(other.slotCount, 0, this.slotCount, 0, SLOT_COUNT);
            System.arraycopy(other.slotDamage, 0, this.slotDamage, 0, SLOT_COUNT);
            System.arraycopy(other.slotCooldown, 0, this.slotCooldown, 0, SLOT_COUNT);
            System.arraycopy(other.slotGlint, 0, this.slotGlint, 0, SLOT_COUNT);
            System.arraycopy(other.potionId, 0, this.potionId, 0, POTION_SLOTS);
            System.arraycopy(other.potionAmplifier, 0, this.potionAmplifier, 0, POTION_SLOTS);
            this.scoreboardSignature = other.scoreboardSignature;
            this.mountHealthTimes100 = other.mountHealthTimes100;
            this.ridingEntityId = other.ridingEntityId;
            this.modeBits = other.modeBits;
        }
    }

    private final Fields accepted = new Fields();
    private boolean primed;

    /**
     * Compares {@code current} against the accepted values. On any difference the accepted values
     * are replaced and {@code true} is returned; the first call after construction always reports
     * a change (the cache has nothing valid yet).
     */
    public boolean changed(Fields current) {
        if (!this.primed) {
            this.accepted.copyFrom(current);
            this.primed = true;
            return true;
        }
        if (same(this.accepted, current)) {
            return false;
        }
        this.accepted.copyFrom(current);
        return true;
    }

    private static boolean same(Fields a, Fields b) {
        if (Float.floatToIntBits(a.health) != Float.floatToIntBits(b.health)
                || Float.floatToIntBits(a.maxHealth) != Float.floatToIntBits(b.maxHealth)
                || Float.floatToIntBits(a.absorption) != Float.floatToIntBits(b.absorption)
                || a.hurtTime != b.hurtTime
                || a.foodLevel != b.foodLevel
                || Float.floatToIntBits(a.saturation) != Float.floatToIntBits(b.saturation)
                || a.armor != b.armor
                || a.air != b.air
                || Float.floatToIntBits(a.experience) != Float.floatToIntBits(b.experience)
                || a.experienceLevel != b.experienceLevel
                || a.currentItem != b.currentItem
                || a.scoreboardSignature != b.scoreboardSignature
                || a.mountHealthTimes100 != b.mountHealthTimes100
                || a.ridingEntityId != b.ridingEntityId
                || a.modeBits != b.modeBits) {
            return false;
        }
        for (int i = 0; i < SLOT_COUNT; i++) {
            if (a.slotItem[i] != b.slotItem[i] || a.slotCount[i] != b.slotCount[i]
                    || a.slotDamage[i] != b.slotDamage[i] || a.slotCooldown[i] != b.slotCooldown[i]
                    || a.slotGlint[i] != b.slotGlint[i]) {
                return false;
            }
        }
        for (int i = 0; i < POTION_SLOTS; i++) {
            if (a.potionId[i] != b.potionId[i] || a.potionAmplifier[i] != b.potionAmplifier[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Starts a sidebar scoreboard signature for an objective and its score count.
     * {@link #foldScoreboardEntry} folds each score into the result; together the
     * two perform exactly the arithmetic of {@link #foldScoreboard} without the
     * per-frame value/entry arrays, so callers that already iterate the sorted
     * scores can fold in place.
     */
    public static int foldScoreboardStart(int objectiveIdentity, int count) {
        return objectiveIdentity * 31 + count;
    }

    /** Folds one sidebar score into a signature started by {@link #foldScoreboardStart}. */
    public static int foldScoreboardEntry(int folded, int scoreValue, int entryId) {
        return folded + ((scoreValue * 1_000_003) ^ (entryId * 97));
    }

    /** Folds a scoreboard's sidebar scores into one signature int (order-independent). */
    public static int foldScoreboard(int objectiveIdentity, int[] scoreValues, int[] entryIds) {
        int folded = foldScoreboardStart(objectiveIdentity, scoreValues.length);
        for (int i = 0; i < scoreValues.length; i++) {
            int entry = entryIds != null && i < entryIds.length ? entryIds[i] : 0;
            folded = foldScoreboardEntry(folded, scoreValues[i], entry);
        }
        return folded;
    }
}
