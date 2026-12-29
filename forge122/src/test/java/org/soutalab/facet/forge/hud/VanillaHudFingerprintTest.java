package org.soutalab.facet.forge.hud;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Contract for the layer-2 fingerprint: identical state reads unchanged, every ruling field's change is caught. */
class VanillaHudFingerprintTest {

    private static VanillaHudFingerprint.Fields base() {
        VanillaHudFingerprint.Fields fields = new VanillaHudFingerprint.Fields();
        fields.health = 20.0f;
        fields.maxHealth = 20.0f;
        fields.foodLevel = 20;
        fields.saturation = 5.0f;
        fields.armor = 0;
        fields.air = 300;
        fields.slotItem[0] = 276;
        fields.slotCount[0] = 1;
        return fields;
    }

    @Test
    void firstReadIsAChangeAndIdenticalReadsAreNot() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        assertTrue(fingerprint.changed(base()), "the first read primes the fingerprint as a change");
        assertFalse(fingerprint.changed(base()), "identical state must not invalidate");
    }

    @Test
    void healthChangeIsCaught() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        fingerprint.changed(base());
        VanillaHudFingerprint.Fields hurt = base();
        hurt.health = 19.0f;
        hurt.hurtTime = 10;
        assertTrue(fingerprint.changed(hurt));
    }

    @Test
    void hotbarSlotAndCooldownChangesAreCaught() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        fingerprint.changed(base());
        VanillaHudFingerprint.Fields switched = base();
        switched.currentItem = 1;
        assertTrue(fingerprint.changed(switched));

        fingerprint.changed(base());
        VanillaHudFingerprint.Fields cooled = base();
        cooled.slotCooldown[0] = 1;
        assertTrue(fingerprint.changed(cooled), "a cooldown starting on the held item invalidates");
    }

    @Test
    void glintFlagChangeAloneIsCaught() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        fingerprint.changed(base());
        VanillaHudFingerprint.Fields glinting = base();
        glinting.slotGlint[0] = 1;
        assertTrue(fingerprint.changed(glinting),
                "glint appearing on an otherwise unchanged stack must invalidate immediately (#2844 gap 3)");
        assertFalse(fingerprint.changed(glinting), "a steady glint state must not invalidate every frame");
        VanillaHudFingerprint.Fields unglinted = base();
        assertTrue(fingerprint.changed(unglinted), "glint disappearing must also invalidate");
    }

    @Test
    void potionSetChangeIsCaughtRegardlessOfOrder() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        VanillaHudFingerprint.Fields withPotions = base();
        withPotions.potionId[0] = 1;
        withPotions.potionAmplifier[0] = 0;
        withPotions.potionId[1] = 5;
        withPotions.potionAmplifier[1] = 1;
        fingerprint.changed(withPotions);
        VanillaHudFingerprint.Fields reordered = base();
        reordered.potionId[0] = 1;
        reordered.potionAmplifier[0] = 0;
        reordered.potionId[1] = 5;
        reordered.potionAmplifier[1] = 1;
        assertFalse(fingerprint.changed(reordered), "the filler sorts by id, so order cannot fake a change");
        VanillaHudFingerprint.Fields stronger = base();
        stronger.potionId[0] = 1;
        stronger.potionAmplifier[0] = 1;
        stronger.potionId[1] = 5;
        stronger.potionAmplifier[1] = 1;
        assertTrue(fingerprint.changed(stronger), "an amplifier change invalidates");
    }

    @Test
    void scoreboardAndMountChangesAreCaught() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        fingerprint.changed(base());
        VanillaHudFingerprint.Fields scored = base();
        scored.scoreboardSignature = 4242;
        assertTrue(fingerprint.changed(scored));
        fingerprint.changed(base());
        VanillaHudFingerprint.Fields mounted = base();
        mounted.mountHealthTimes100 = 3000;
        assertTrue(fingerprint.changed(mounted));
    }

    @Test
    void nonLivingVehicleRidingChangeIsCaught() {
        VanillaHudFingerprint fingerprint = new VanillaHudFingerprint();
        fingerprint.changed(base());

        VanillaHudFingerprint.Fields ridingVehicle = base();
        ridingVehicle.mountHealthTimes100 = -1;
        ridingVehicle.ridingEntityId = 777;
        assertTrue(fingerprint.changed(ridingVehicle),
                "mounting a non-living vehicle must invalidate even when mountHealthTimes100 stays -1 (#1130)");
        assertFalse(fingerprint.changed(ridingVehicle),
                "staying mounted in the same vehicle must not spuriously invalidate");

        VanillaHudFingerprint.Fields switchedVehicle = base();
        switchedVehicle.mountHealthTimes100 = -1;
        switchedVehicle.ridingEntityId = 888;
        assertTrue(fingerprint.changed(switchedVehicle),
                "switching to another vehicle entity must invalidate");

        VanillaHudFingerprint.Fields dismounted = base();
        dismounted.mountHealthTimes100 = -1;
        dismounted.ridingEntityId = 0;
        assertTrue(fingerprint.changed(dismounted),
                "dismounting a non-living vehicle must invalidate");
    }

    /** The pre-helper implementation, kept verbatim as the parity oracle. */
    private static int legacyFoldScoreboard(int objectiveIdentity, int[] scoreValues, int[] entryIds) {
        int folded = objectiveIdentity * 31 + scoreValues.length;
        for (int i = 0; i < scoreValues.length; i++) {
            int entry = entryIds != null && i < entryIds.length ? entryIds[i] : 0;
            folded += (scoreValues[i] * 1_000_003) ^ (entry * 97);
        }
        return folded;
    }

    private static int foldInPlace(int objectiveIdentity, int[] scoreValues, int[] entryIds) {
        int folded = VanillaHudFingerprint.foldScoreboardStart(objectiveIdentity, scoreValues.length);
        for (int i = 0; i < scoreValues.length; i++) {
            int entry = entryIds != null && i < entryIds.length ? entryIds[i] : 0;
            folded = VanillaHudFingerprint.foldScoreboardEntry(folded, scoreValues[i], entry);
        }
        return folded;
    }

    private static void assertFoldParity(int objectiveIdentity, int[] scoreValues, int[] entryIds) {
        int expected = legacyFoldScoreboard(objectiveIdentity, scoreValues, entryIds);
        assertEquals(expected,
                VanillaHudFingerprint.foldScoreboard(objectiveIdentity, scoreValues, entryIds),
                "legacy array fold delegates to the same arithmetic");
        assertEquals(expected, foldInPlace(objectiveIdentity, scoreValues, entryIds),
                "allocation-free start/entry fold matches the legacy arithmetic");
    }

    @Test
    void foldScoreboardHelpersMatchLegacyOnEdgeCases() {
        assertFoldParity(0, new int[0], new int[0]);
        assertFoldParity(123456789, new int[0], null);
        assertFoldParity(-7, new int[] {0}, new int[] {0});
        assertFoldParity(Integer.MIN_VALUE,
                new int[] {Integer.MIN_VALUE}, new int[] {Integer.MAX_VALUE});
        assertFoldParity(Integer.MAX_VALUE,
                new int[] {Integer.MAX_VALUE, -1, 42},
                new int[] {-1, Integer.MIN_VALUE, 0});
        // null and short entry arrays treat missing entries as 0; extra entries are ignored.
        assertFoldParity(17, new int[] {5, -9, 11}, null);
        assertFoldParity(17, new int[] {5, -9, 11}, new int[0]);
        assertFoldParity(17, new int[] {5, -9, 11}, new int[] {101});
        assertFoldParity(17, new int[] {5, -9, 11}, new int[] {101, 202, 303, 404});
        // Overflow wraps identically because both paths use int arithmetic.
        assertFoldParity(Integer.MAX_VALUE,
                new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE},
                new int[] {Integer.MIN_VALUE, 1});
    }

    @Test
    void foldScoreboardHelpersMatchLegacyOnDeterministicSpread() {
        long state = 0x9E3779B97F4A7C15L;
        for (int round = 0; round < 64; round++) {
            state = state * 6364136223846793005L + 1442695040888963407L;
            int objective = (int) (state >>> 32);
            int size = (round % 9) * 3;
            int[] values = new int[size];
            for (int i = 0; i < size; i++) {
                state = state * 6364136223846793005L + 1442695040888963407L;
                values[i] = (int) (state >>> 32);
            }
            int[] entries;
            if (round % 5 == 2) {
                entries = null;
            } else {
                int entrySize = round % 4 == 0 ? size
                        : round % 4 == 1 ? Math.max(0, size - 3) : size + 2;
                entries = new int[entrySize];
                for (int i = 0; i < entrySize; i++) {
                    state = state * 6364136223846793005L + 1442695040888963407L;
                    entries[i] = (int) (state >>> 32);
                }
            }
            assertFoldParity(objective, values, entries);
        }
    }

    @Test
    void foldScoreboardStepHelpersUseTheExactLegacyArithmetic() {
        assertEquals(7 * 31 + 3, VanillaHudFingerprint.foldScoreboardStart(7, 3));
        int base = VanillaHudFingerprint.foldScoreboardStart(7, 1);
        assertEquals(base + ((12345 * 1_000_003) ^ (6789 * 97)),
                VanillaHudFingerprint.foldScoreboardEntry(base, 12345, 6789));
        assertEquals(legacyFoldScoreboard(7, new int[] {12345}, new int[] {0}),
                VanillaHudFingerprint.foldScoreboardEntry(base, 12345, 0),
                "entry id 0 is the legacy null-name fallback");
    }
}
