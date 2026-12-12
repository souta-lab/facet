package org.soutalab.facet.forge.mixin;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The R-176 Slice 3 seats the unit tests cannot drive
 * (NEON-R176-RULING-2026-12-01 (f)): the entity sweep's seat at the end of
 * the world pass' entity drive, the driven-set bookkeeping around the main
 * loop, the sweep's lifted first-person exclusion and its abstention from
 * the outline/multipass lists, and the entity gate in the pack access
 * facade are source shapes - the mixin only runs inside the game. These
 * pins hold the ordering and the differences the ruling prescribes, so a
 * later refactor cannot quietly move the sweep somewhere its captures would
 * land in the wrong window, re-introduce the view-entity exclusion, or let
 * the sweep feed the main pass' outline bookkeeping.
 * <p>
 * Structural pin per AGENTS.md: the mixin seat ordering and the sweep
 * verdict's differences above are game-bound shape and stay source-form,
 * explicitly labelled as such; the driver's driven-set/sweep discipline and
 * the entity gate's unfed refusal execute below against the production
 * seats directly.
 */
class R176Slice3SeatContractTest {

    private static String source(String relative) throws IOException {
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relative),
                Paths.get("src/main/java").resolve(relative),
                Paths.get("../forge122/src/main/java").resolve(relative),
        };
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate)) {
                return Files.readString(candidate).replace("\r\n", "\n");
            }
        }
        return Files.readString(candidates[0]);
    }

    private static final String MIXIN =
            "org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java";

    @Test
    void drivenSetIsClearedBeforeTheLoopAndEachDriveIsRecorded() throws IOException {
        String mixin = source(MIXIN);
        int seat = mixin.indexOf("private void renderEntities(Entity renderViewEntity");
        assertTrue(seat >= 0, "the entity drive seat was not found");
        int clear = mixin.indexOf("clearMainDrivenEntities()", seat);
        int render = mixin.indexOf("renderEntityStatic(entity, partialTicks, false)", seat);
        int note = mixin.indexOf("noteMainPassEntityDriven(entity)", seat);
        assertTrue(clear > seat && render > clear && note > render,
                "the driven set is cleared at the pass head, before the loop's first"
                        + " drive, and each drive is recorded into it");
    }

    @Test
    void sweepRunsAtTheEndOfTheEntityDriveInsideTheSweepBracket() throws IOException {
        String mixin = source(MIXIN);
        int seat = mixin.indexOf("private void renderEntities(Entity renderViewEntity");
        assertTrue(seat >= 0, "the entity drive seat was not found");
        int endCull = mixin.indexOf("FramePassTimings.end(\"entCull\")", seat);
        int call = mixin.indexOf("facet$shadowSupplyEntitySweep(partialTicks, pass", seat);
        assertTrue(endCull > seat && call > endCull,
                "the sweep runs after the main entity drive completes");
        int sweepSeat = mixin.indexOf("private void facet$shadowSupplyEntitySweep(");
        assertTrue(sweepSeat >= 0, "the entity sweep seat was not found");
        int session = mixin.indexOf("seatCaptureSession()", sweepSeat);
        int capture = mixin.indexOf("captureActiveAny()", sweepSeat);
        int gate = mixin.indexOf("shadowEntitySupplyCameraOrNull()", sweepSeat);
        int begin = mixin.indexOf("beginShadowSupplySweep()", sweepSeat);
        int drive = mixin.indexOf("renderShadowSupplyEntities(", sweepSeat);
        int end = mixin.indexOf("endShadowSupplySweep()", sweepSeat);
        assertTrue(session > sweepSeat && capture > sweepSeat && gate > sweepSeat
                        && begin > gate && drive > begin && end > drive,
                "the seat reads the session and the gate before opening the sweep bracket,"
                        + " and closes the bracket after the drive");
    }

    @Test
    void sweepVerdictSwapsTheCameraLiftsFirstPersonAndSkipsTheLists() throws IOException {
        String mixin = source(MIXIN);
        int sweepSeat = mixin.indexOf("private void facet$shadowSupplyEntitySweep(");
        assertTrue(sweepSeat >= 0, "the entity sweep seat was not found");
        int spanEnd = mixin.indexOf("alwaysHaveBuilders", sweepSeat);
        assertTrue(spanEnd > sweepSeat, "the sweep seat's span was not bounded");
        String sweep = mixin.substring(sweepSeat, spanEnd);
        int distance = sweep.indexOf("shadowCamera.isEntityWithinSupplyDistance(entity, partialTicks)");
        assertTrue(distance >= 0 && distance < sweep.indexOf("renderEntityStatic(entity, partialTicks, false)"),
                "the supply verdict checks distance before invoking the entity renderer");
        assertTrue(sweep.contains("shouldRender(entity, shadowCamera"),
                "the main-frustum visibility walk is replaced by shouldRender"
                        + " against the shadow camera (ruling (f) difference 1)");
        assertTrue(sweep.contains("isRidingOrBeingRiddenBy(player)")
                        && sweep.contains("isBlockLoaded(entityBlockPos.setPos(entity))"),
                "the main drive's riding bypass and world-bounds sanity are kept");
        assertTrue(sweep.contains("renderEntityStatic(entity, partialTicks, false)"),
                "the drive form is the main pass' own");
        assertFalse(sweep.contains("thirdPersonView") || sweep.contains("renderViewEntity"),
                "the first-person exclusion is lifted inside the sweep"
                        + " (ruling (f) difference 2)");
        assertFalse(sweep.contains("outlineEntityList") || sweep.contains("multipassEntityList")
                        || sweep.contains("isOutlineActive") || sweep.contains("isRenderMultipass"),
                "the sweep appends nothing to the outline or multipass lists"
                        + " (ruling (f) difference 3)");
    }

    @Test
    void driverKeepsTheEntityDrivenSetAndTheSweepCore() throws IOException {
        String driver = source("org/soutalab/facet/forge/terrain/FacetTerrainDriver.java");
        assertTrue(driver.contains("Set<net.minecraft.entity.Entity> mainDrivenEntities"),
                "the entity driven set is present");
        int identitySets = driver.split(java.util.regex.Pattern.quote(
                "Collections.newSetFromMap(new IdentityHashMap<>"), -1).length - 1;
        assertTrue(identitySets >= 2,
                "both driven sets are identity-based (ruling (d))");
        assertTrue(driver.contains("renderShadowSupplyEntities(")
                        && driver.contains("class EntityShadowSweep"),
                "the sweep and its injectable core are present");
    }

    @Test
    void entityGateReadsThePendingFeedAndRequiresTheEntityDirective() throws IOException {
        String access = source("org/soutalab/facet/forge/ui/ShaderPackAccess.java");
        int seat = access.indexOf("shadowEntitySupplyCameraOrNull()");
        assertTrue(seat >= 0, "the entity sweep gate was not found");
        int pending = access.indexOf("if (passFeedPending)", seat);
        int directive = access.indexOf("entitiesOnly ? shadow.renderEntities()", seat);
        int camera = access.indexOf("ShadowFrustumCamera.of(", seat);
        assertTrue(pending > seat && directive > pending && camera > directive,
                "the gate refuses an unfed state, then requires a shadow pass asking"
                        + " for entity casters, then builds the camera over the fed state");
    }

    /** Allocated without a constructor: the sweep touches identity only. */
    private static final class StubEntity extends net.minecraft.entity.Entity {
        boolean accepted;

        private StubEntity() {
            super(null);
        }

        @Override
        protected void entityInit() {
        }

        @Override
        protected void readEntityFromNBT(net.minecraft.nbt.NBTTagCompound compound) {
        }

        @Override
        protected void writeEntityToNBT(net.minecraft.nbt.NBTTagCompound compound) {
        }
    }

    private static StubEntity stub(boolean accepted) throws Exception {
        StubEntity entity = org.soutalab.facet.vulkan.TestInstances.allocate(StubEntity.class);
        entity.accepted = accepted;
        return entity;
    }

    @Test
    void driverSweepDrivesOnlyWhatTheMainPassMissedExactlyOnce() throws Exception {
        // Execution through the driver's public seats: the main pass records
        // its drive, the sweep drives the missed caster once even when
        // supplied twice, a rejected candidate is neither hit nor driven,
        // and clearing at the next pass head re-arms the set.
        org.soutalab.facet.forge.terrain.FacetTerrainDriver driver =
                new org.soutalab.facet.forge.terrain.FacetTerrainDriver();
        StubEntity mainDriven = stub(true);
        StubEntity missed = stub(true);
        StubEntity rejected = stub(false);
        driver.clearMainDrivenEntities();
        driver.noteMainPassEntityDriven(mainDriven);
        java.util.List<net.minecraft.entity.Entity> drives = new java.util.ArrayList<>();
        var outcome = driver.renderShadowSupplyEntities(
                java.util.List.of(mainDriven, missed, missed, rejected), null,
                entity -> ((StubEntity) entity).accepted, drives::add);
        assertEquals(3L, outcome.frustumHits());
        assertEquals(2L, outcome.mainDriven(),
                "the main pass' drive and the duplicate supply both count as already driven");
        assertEquals(1L, outcome.driven());
        assertEquals(0L, outcome.failures());
        assertEquals(java.util.List.of(missed), drives,
                "only the missed caster is driven, exactly once");
        driver.clearMainDrivenEntities();
        var nextPass = driver.renderShadowSupplyEntities(
                java.util.List.of(mainDriven), null,
                entity -> ((StubEntity) entity).accepted, drives::add);
        assertEquals(1L, nextPass.driven(),
                "the pass-head clear re-arms the set: last pass' drive does not suppress this one");
        assertEquals(java.util.List.of(missed, mainDriven), drives);
    }

    @Test
    void entityGateRefusesAnUnfedPassBeforeTouchingThePack() throws Exception {
        java.lang.reflect.Field pending = org.soutalab.facet.forge.ui.ShaderPackAccess.class
                .getDeclaredField("passFeedPending");
        pending.setAccessible(true);
        boolean original = pending.getBoolean(null);
        try {
            pending.setBoolean(null, true);
            assertNull(org.soutalab.facet.forge.ui.ShaderPackAccess
                            .shadowEntitySupplyCameraOrNull(),
                    "an unfed pass earns no entity sweep camera");
        } finally {
            pending.setBoolean(null, original);
        }
    }
}
