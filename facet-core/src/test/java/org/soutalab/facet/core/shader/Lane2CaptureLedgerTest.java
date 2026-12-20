package org.soutalab.facet.core.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * The Lane 2 capture ledger's contract (Sol ruling acceptance 1/2): input ids are
 * sequential and preserved, consumption is exactly-once per view, capture and real
 * draws are separate units, and the fault shapes (consume before seal, duplicate
 * consume, capture after seal, unmatched consume) are refused and counted.
 */
class Lane2CaptureLedgerTest {

    @Test
    void idsAreSequentialAndProgramsResolveByKind() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        long sky = ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, false, 7, 676, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        long sun = ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 6, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.SUN);
        long entity = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        long particle = ledger.capture(Lane2CaptureLedger.InputKind.PARTICLE, true, true, 5, 4, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        assertEquals(1L, sky);
        assertEquals(2L, sun);
        assertEquals(3L, entity);
        assertEquals(4L, particle);
        var inputs = ledger.inputs();
        assertEquals("gbuffers_skybasic", inputs.get(0).programName());
        assertEquals("gbuffers_skytextured", inputs.get(1).programName());
        assertEquals("gbuffers_entities", inputs.get(2).programName());
        assertEquals("gbuffers_particles_translucent", inputs.get(3).programName());
        assertEquals(Lane2CaptureLedger.Window.SKY, inputs.get(0).window());
        assertEquals(Lane2CaptureLedger.Window.ENTITIES, inputs.get(2).window());
        assertEquals(Lane2CaptureLedger.Window.TRANSLUCENT_TAIL, inputs.get(3).window());
        assertTrue(inputs.get(2).castsShadow());
        assertFalse(inputs.get(3).castsShadow());
        // The sub-stage rides beside the kind (render-stage subdivision,
        // EXE-08): the dome keeps NONE, the sun quad keeps SUN, and a non-sky
        // input's value stays NONE - the fact classifies sky draws only.
        assertEquals(Lane2CaptureLedger.SkySubStage.NONE, inputs.get(0).skySubStage());
        assertEquals(Lane2CaptureLedger.SkySubStage.SUN, inputs.get(1).skySubStage());
        assertEquals(Lane2CaptureLedger.SkySubStage.NONE, inputs.get(2).skySubStage());
    }

    @Test
    void everySkySubStageIsCarriedAndANullReadsAsNone() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        for (Lane2CaptureLedger.SkySubStage stage : Lane2CaptureLedger.SkySubStage.values()) {
            ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 6, 24, 7, 0, false, stage);
        }
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 6, 24, 7, 0, false, null);
        var inputs = ledger.inputs();
        Lane2CaptureLedger.SkySubStage[] stages = Lane2CaptureLedger.SkySubStage.values();
        for (int i = 0; i < stages.length; i++) {
            assertEquals(stages[i], inputs.get(i).skySubStage());
            // The sub-stage never moves the program or the window: the sky
            // split stays the texture split, the stage split is the uniform's.
            assertEquals("gbuffers_skytextured", inputs.get(i).programName());
            assertEquals(Lane2CaptureLedger.Window.SKY, inputs.get(i).window());
            assertFalse(inputs.get(i).castsShadow());
        }
        assertEquals(Lane2CaptureLedger.SkySubStage.NONE,
                inputs.get(stages.length).skySubStage());
    }

    @Test
    void countersSplitSkyInputsBySubStage() {
        // q-facet-v040-0853: the VERIFY summary's byProgram split cannot tell
        // the dome from the sun quad inside the skytextured population, so the
        // counters carry the sub-stage split of the SKY inputs beside it. A
        // non-sky input never enters the split, whatever stage it carried.
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, false, 7, 676, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 6, 4, 7, 11, true,
                Lane2CaptureLedger.SkySubStage.SUN);
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 6, 4, 7, 12, true,
                Lane2CaptureLedger.SkySubStage.MOON);
        ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 6, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.SUN);
        var bySubStage = ledger.counters().capturedBySkySubStage();
        assertEquals(1L, bySubStage.get(Lane2CaptureLedger.SkySubStage.NONE));
        assertEquals(1L, bySubStage.get(Lane2CaptureLedger.SkySubStage.SUN));
        assertEquals(1L, bySubStage.get(Lane2CaptureLedger.SkySubStage.MOON));
        assertEquals(3, bySubStage.size());
    }

    @Test
    void destroyAndWorldBorderResolveTheirPhasePrograms() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        ledger.capture(Lane2CaptureLedger.InputKind.DESTROY, true, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.WORLD_BORDER, true, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        var inputs = ledger.inputs();
        // BH10-2: the world-pass tails outside the seven sections carry the
        // programs Iris's own render conditions select for those phases, so
        // they classify into programs instead of vanishing as UNCLASSIFIED.
        // The destroy overlay draws with the entities window (its translucency
        // split still routes it to the tail pass), the border with the tail.
        assertEquals("gbuffers_damagedblock", inputs.get(0).programName());
        assertEquals(Lane2CaptureLedger.Window.ENTITIES, inputs.get(0).window());
        assertFalse(inputs.get(0).castsShadow());
        assertEquals("gbuffers_textured_lit", inputs.get(1).programName());
        assertEquals(Lane2CaptureLedger.Window.TRANSLUCENT_TAIL, inputs.get(1).window());
        assertFalse(inputs.get(1).castsShadow());
    }

    @Test
    void beaconBeamResolvesItsOwnProgramAndCastsNoShadow() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        ledger.capture(Lane2CaptureLedger.InputKind.BEACON_BEAM, true, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        var inputs = ledger.inputs();
        // Issue #429 (Neon ruling 2026-12-01): the beam routes to the pack's
        // own gbuffers_beaconbeam instead of TESR's gbuffers_block, and it is
        // excluded from the shadow window.
        assertEquals("gbuffers_beaconbeam", inputs.get(0).programName());
        assertEquals(Lane2CaptureLedger.Window.ENTITIES, inputs.get(0).window());
        assertFalse(inputs.get(0).castsShadow());
        assertEquals(0L, ledger.counters().shadowEligible());
    }

    @Test
    void entityOverlaysAndItemsResolveTheirProgramsAndShadowRules() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(8);
        ledger.capture(Lane2CaptureLedger.InputKind.ENTITY_GLOWING, false, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.ARMOR_GLINT, true, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.SPIDER_EYES, false, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.ITEM, false, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.ITEM, true, true, 3, 24, 7, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE);
        var inputs = ledger.inputs();
        // The entity-pass overlays route to the programs the pack table names
        // for them; none carries a translucent variant, so translucency never
        // changes the program name. They draw with the entities window.
        assertEquals("gbuffers_entities_glowing", inputs.get(0).programName());
        assertEquals("gbuffers_armor_glint", inputs.get(1).programName());
        assertEquals("gbuffers_spidereyes", inputs.get(2).programName());
        assertEquals("gbuffers_item", inputs.get(3).programName());
        assertEquals("gbuffers_item", inputs.get(4).programName());
        for (int i = 0; i < 5; i++) {
            assertEquals(Lane2CaptureLedger.Window.ENTITIES, inputs.get(i).window(),
                    inputs.get(i).kind() + " must draw with the entities window");
        }
        // The overlays replay geometry the entity's own capture already casts,
        // so they stay out of the shadow window; the item is a real caster and
        // casts through the plain shadow program like an entity.
        assertFalse(inputs.get(0).castsShadow());
        assertFalse(inputs.get(1).castsShadow());
        assertFalse(inputs.get(2).castsShadow());
        assertTrue(inputs.get(3).castsShadow());
        assertEquals("shadow", inputs.get(3).shadowProgramName());
        assertEquals(2L, ledger.counters().shadowEligible());
    }

    @Test
    void waterAndTesrResolveTheirProgramsAndWindows() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        ledger.capture(Lane2CaptureLedger.InputKind.WATER, true, true, 3, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.TESR, false, true, 3, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.TESR, true, true, 3, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        var inputs = ledger.inputs();
        // Water (diagnosis T1-1 (1e)): the tail window, the water program in the
        // main view, and the translucent-caster shadow program in the shadow view.
        assertEquals("gbuffers_water", inputs.get(0).programName());
        assertEquals(Lane2CaptureLedger.Window.TRANSLUCENT_TAIL, inputs.get(0).window());
        assertTrue(inputs.get(0).castsShadow());
        assertEquals("shadow_water", inputs.get(0).shadowProgramName());
        // TESR draws route to the block programs, split on translucency like
        // block entities, and cast through the plain shadow program.
        assertEquals("gbuffers_block", inputs.get(1).programName());
        assertEquals("gbuffers_block_translucent", inputs.get(2).programName());
        assertEquals(Lane2CaptureLedger.Window.ENTITIES, inputs.get(1).window());
        assertTrue(inputs.get(1).castsShadow());
        assertEquals("shadow", inputs.get(1).shadowProgramName());
        assertEquals("shadow", inputs.get(3).shadowProgramName());
    }

    @Test
    void consumeBeforeSealIsRefusedAndCounted() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        long id = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        assertFalse(ledger.consumeDrawnMain(id));
        assertEquals(1L, ledger.counters().consumeBeforeSeal());
        assertEquals(0L, ledger.counters().drawnMain());
        ledger.seal();
        assertTrue(ledger.consumeDrawnMain(id));
        assertEquals(1L, ledger.counters().drawnMain());
    }

    @Test
    void duplicateAndUnmatchedConsumeAreRefusedAndCounted() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        long id = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.seal();
        assertTrue(ledger.consumeDrawnMain(id));
        assertFalse(ledger.consumeDrawnMain(id));
        assertFalse(ledger.consumeSkippedMain(id, Lane2CaptureLedger.SkipReason.NO_PROGRAM));
        assertFalse(ledger.consumeDrawnMain(999L));
        var counters = ledger.counters();
        assertEquals(1L, counters.drawnMain());
        assertEquals(2L, counters.duplicateConsume());
        assertEquals(1L, counters.unmatchedConsume());
        assertEquals(0L, counters.unconsumedMain());
    }

    @Test
    void countersMapsAreContentExactAndUnmodifiable() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        var counters = ledger.counters();
        assertEquals(1L, counters.capturedByKind().get(Lane2CaptureLedger.InputKind.ENTITY));
        assertEquals(1L, counters.capturedByProgram().get("gbuffers_entities"));
        assertThrows(UnsupportedOperationException.class,
                () -> counters.capturedByKind().put(Lane2CaptureLedger.InputKind.SKY, 1L));
        assertThrows(UnsupportedOperationException.class,
                () -> counters.capturedByProgram().put("x", 1L));
    }

    @Test
    void captureAfterSealIsRefusedAndCounted() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, false, 7, 676, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.seal();
        assertEquals(-1L, ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, false, 7, 676, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE));
        var counters = ledger.counters();
        assertEquals(1L, counters.captured());
        assertEquals(1L, counters.captureAfterSeal());
    }

    @Test
    void shadowAndMainConsumptionsAreSeparateUnits() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        long id = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.seal();
        assertTrue(ledger.consumeDrawnShadow(id));
        assertTrue(ledger.consumeDrawnMain(id));
        var counters = ledger.counters();
        assertEquals(1L, counters.drawnShadow());
        assertEquals(1L, counters.drawnMain());
        assertEquals(0L, counters.duplicateConsume());
    }

    @Test
    void skipsAreCountedByReasonAndCompleteTheAccounting() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(2);
        long a = ledger.capture(Lane2CaptureLedger.InputKind.OTHER, false, false, 2, 4, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        long b = ledger.capture(Lane2CaptureLedger.InputKind.HAND, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        long c = ledger.capture(Lane2CaptureLedger.InputKind.CLOUD, true, true, 6, 100, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        ledger.seal();
        assertTrue(ledger.consumeSkippedMain(a, Lane2CaptureLedger.SkipReason.UNCLASSIFIED));
        assertTrue(ledger.consumeSkippedMain(b, Lane2CaptureLedger.SkipReason.NO_PROGRAM));
        assertTrue(ledger.consumeDrawnMain(c));
        var counters = ledger.counters();
        assertEquals(3L, counters.captured());
        assertEquals(1L, counters.drawnMain());
        assertEquals(0L, counters.unconsumedMain());
        assertEquals(1L, counters.skippedMain().get(Lane2CaptureLedger.SkipReason.UNCLASSIFIED));
        assertEquals(1L, counters.skippedMain().get(Lane2CaptureLedger.SkipReason.NO_PROGRAM));
    }

    @Test
    void skyInputsCarryTheRawTextureStateBesideTheClassification() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        // The dome form: texturing disabled at the draw, a texture name merely
        // left bound. The capture seat derives samplesTexture=false from the
        // enable state, and the ledger keeps the raw state so a leg can read
        // the classification's inputs beside its result.
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, false, 7, 676, 7, 13, false, Lane2CaptureLedger.SkySubStage.NONE);
        // The sun form: texturing enabled with its texture bound.
        ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 6, 24, 7, 13, true, Lane2CaptureLedger.SkySubStage.NONE);
        var inputs = ledger.inputs();
        assertEquals("gbuffers_skybasic", inputs.get(0).programName());
        assertEquals(13, inputs.get(0).boundTextureName());
        assertFalse(inputs.get(0).texture2dEnabled());
        assertEquals("gbuffers_skytextured", inputs.get(1).programName());
        assertEquals(13, inputs.get(1).boundTextureName());
        assertTrue(inputs.get(1).texture2dEnabled());
        var byProgram = ledger.counters().capturedByProgram();
        assertEquals(1L, byProgram.get("gbuffers_skybasic"));
        assertEquals(1L, byProgram.get("gbuffers_skytextured"));
    }

    @Test
    void shadowOnlyInputsBelongToTheShadowWindowAlone() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        long main = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        long sweepTesr = ledger.capture(Lane2CaptureLedger.InputKind.TESR, false, true, 3, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE, true);
        long sweepHand = ledger.capture(Lane2CaptureLedger.InputKind.HAND, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE, true);
        var inputs = ledger.inputs();
        // The plain form stays a main-pass input, classified by kind as before.
        assertFalse(inputs.get(0).shadowOnly());
        assertEquals(Lane2CaptureLedger.Window.ENTITIES, inputs.get(0).window());
        // The sweep's mark outranks the kind classification: even a HAND input,
        // whose kind belongs to the tail, is the shadow window's alone.
        assertTrue(inputs.get(1).shadowOnly());
        assertEquals(Lane2CaptureLedger.Window.SHADOW, inputs.get(1).window());
        assertTrue(inputs.get(2).shadowOnly());
        assertEquals(Lane2CaptureLedger.Window.SHADOW, inputs.get(2).window());
        ledger.seal();
        // The main view refuses a shadow-only input, drawn or skipped, and the
        // refusal is counted as unmatched - never absorbed into the main law.
        assertFalse(ledger.consumeDrawnMain(sweepTesr));
        assertFalse(ledger.consumeSkippedMain(sweepHand, Lane2CaptureLedger.SkipReason.NO_PROGRAM));
        assertEquals(2L, ledger.counters().unmatchedConsume());
        assertEquals(0L, ledger.counters().drawnMain());
        // The shadow view consumes it normally, independently of the main view.
        assertTrue(ledger.consumeDrawnShadow(sweepTesr));
        assertTrue(ledger.consumeDrawnMain(main));
        var counters = ledger.counters();
        assertEquals(3L, counters.captured());
        assertEquals(1L, counters.capturedMain());
        assertEquals(2L, counters.capturedShadowOnly());
        assertEquals(counters.captured(), counters.capturedMain() + counters.capturedShadowOnly());
    }

    @Test
    void bothConservationLawsHoldOverAMixedCapture() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(4);
        long mainCaster = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        long sky = ledger.capture(Lane2CaptureLedger.InputKind.SKY, false, false, 7, 676, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        // A non-caster kind driven by the sweep is shadow-eligible through the
        // mark alone; a caster kind driven by the sweep is eligible once, not twice.
        long sweepParticle = ledger.capture(Lane2CaptureLedger.InputKind.PARTICLE, true, true, 5, 4, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE, true);
        long sweepCaster = ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE, true);
        var before = ledger.counters();
        assertEquals(4L, before.captured());
        assertEquals(2L, before.capturedMain());
        assertEquals(2L, before.capturedShadowOnly());
        assertEquals(3L, before.shadowEligible());
        // The main law's population excludes the sweep's inputs: only the main
        // caster and the sky are unconsumed in the main view.
        assertEquals(2L, before.unconsumedMain());
        assertEquals(3L, before.unconsumedShadow());
        ledger.seal();
        assertTrue(ledger.consumeDrawnMain(mainCaster));
        assertTrue(ledger.consumeDrawnMain(sky));
        // The shadow window consumes each eligible input exactly once: the main
        // caster through its kind, the sweep's inputs through their mark.
        assertTrue(ledger.consumeDrawnShadow(mainCaster));
        assertTrue(ledger.consumeDrawnShadow(sweepParticle));
        assertTrue(ledger.consumeSkippedShadow(sweepCaster, Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE));
        var counters = ledger.counters();
        assertEquals(0L, counters.unconsumedMain());
        assertEquals(0L, counters.unconsumedShadow());
        assertEquals(2L, counters.drawnMain());
        assertEquals(2L, counters.drawnShadow());
        // A frame with no sweep at all keeps the pre-ruling split exactly.
        Lane2CaptureLedger plain = new Lane2CaptureLedger(4);
        plain.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        var plainCounters = plain.counters();
        assertEquals(1L, plainCounters.capturedMain());
        assertEquals(0L, plainCounters.capturedShadowOnly());
        assertEquals(1L, plainCounters.shadowEligible());
    }

    @Test
    void growthPastTheHintStillAccountsExactly() {
        Lane2CaptureLedger ledger = new Lane2CaptureLedger(2);
        for (int i = 0; i < 300; i++) {
            ledger.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 4, 24, 7, 0, false, Lane2CaptureLedger.SkySubStage.NONE);
        }
        ledger.seal();
        for (long id = 1L; id <= 300L; id++) {
            assertTrue(ledger.consumeDrawnMain(id));
        }
        assertFalse(ledger.consumeDrawnMain(150L));
        assertEquals(300L, ledger.counters().drawnMain());
        assertEquals(1L, ledger.counters().duplicateConsume());
    }
}
