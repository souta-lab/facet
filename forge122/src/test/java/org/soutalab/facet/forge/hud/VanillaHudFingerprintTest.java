package org.soutalab.facet.forge.hud;

import org.junit.jupiter.api.Test;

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
}
