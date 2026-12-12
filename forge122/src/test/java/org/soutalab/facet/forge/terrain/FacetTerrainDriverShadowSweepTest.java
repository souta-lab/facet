package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.culling.ICamera;
import net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraftforge.fml.client.registry.ClientRegistry;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.pack.Lane2CaptureSession;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The shadow supply sweep's per-candidate discipline (R-176 Slice 2, ruling
 * (c)/(d)): a block entity inside the shadow frustum that the main pass
 * already drove is counted and never driven again; one the main pass missed
 * is driven exactly once even when two candidate sources supply it; a
 * throwing drive or a throwing render box costs that one block entity its
 * shadow and nothing else; and with the shadow camera rejecting everything
 * (the gate-off shape) the sweep is pure no-op. The drive is a recording
 * seam here - the production drive is the vanilla dispatcher's own render,
 * whose batch bracket the seat test pins in the driver source.
 *
 * <p>The walked path additionally runs over a snapshot taken at walk start:
 * the production sources are live foreign collections (the world's loaded
 * list, RenderGlobal's {@code setTileEntities}) and the walk calls arbitrary
 * mod code, which may load or unload tile entities mid-walk - the R-122
 * defect, observed on this sweep with a pack active (leg-r121-calib,
 * 2026-12-02). The walked tests pin that discipline by execution - no
 * structural source pins remain in this class.
 */
class FacetTerrainDriverShadowSweepTest {

    /** A culling camera that accepts exactly the boxes intersecting one region. */
    private static final class RegionCamera implements ICamera {
        private final AxisAlignedBB region;

        RegionCamera(AxisAlignedBB region) {
            this.region = region;
        }

        @Override
        public void setPosition(double x, double y, double z) {
        }

        @Override
        public boolean isBoundingBoxInFrustum(AxisAlignedBB box) {
            return box.maxX >= region.minX && box.minX <= region.maxX
                    && box.maxY >= region.minY && box.minY <= region.maxY
                    && box.maxZ >= region.minZ && box.minZ <= region.maxZ;
        }
    }

    private static class StubTileEntity extends TileEntity {
        private final AxisAlignedBB box;
        private final boolean passVisible;

        StubTileEntity(AxisAlignedBB box, boolean passVisible) {
            this.box = box;
            this.passVisible = passVisible;
        }

        @Override
        public AxisAlignedBB getRenderBoundingBox() {
            return box;
        }

        @Override
        public boolean shouldRenderInPass(int pass) {
            return passVisible;
        }
    }

    private static final class ThrowingBoxTileEntity extends TileEntity {
        @Override
        public AxisAlignedBB getRenderBoundingBox() {
            throw new IllegalStateException("box unreadable");
        }
    }

    private static final AxisAlignedBB SHADOW_REGION = new AxisAlignedBB(0, 0, 0, 32, 32, 32);
    private static final AxisAlignedBB INSIDE = new AxisAlignedBB(4, 4, 4, 5, 5, 5);
    private static final AxisAlignedBB OUTSIDE = new AxisAlignedBB(100, 100, 100, 101, 101, 101);

    private static Set<TileEntity> drivenSet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    @Test
    void mainDrivenHitIsCountedAndNeverDrivenAgain() {
        StubTileEntity te = new StubTileEntity(INSIDE, true);
        Set<TileEntity> driven = drivenSet();
        driven.add(te);
        List<TileEntity> drives = new ArrayList<>();
        Lane2CaptureSession session = new Lane2CaptureSession(1L);
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, driven, session, box -> true, drives::add);

        sweep.considerIndexed(List.of(te));

        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(1L, outcome.frustumHits());
        assertEquals(1L, outcome.mainDriven());
        assertEquals(0L, outcome.driven());
        assertEquals(0L, outcome.failures());
        assertTrue(drives.isEmpty(), "the main pass' drive is the only drive this pass");
        assertEquals(1L, session.shadowSweepFrustumHits());
        assertEquals(1L, session.shadowSweepMainDriven());
        assertEquals(0L, session.shadowSweepDriven());
    }

    @Test
    void distanceRejectedCasterIsNeverMarkedOrDriven() {
        StubTileEntity te = new StubTileEntity(INSIDE, true);
        Set<TileEntity> driven = drivenSet();
        List<TileEntity> drives = new ArrayList<>();
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, driven, null, box -> false, drives::add);

        sweep.considerIndexed(List.of(te));

        assertTrue(driven.isEmpty());
        assertTrue(drives.isEmpty());
        assertEquals(0L, sweep.outcome().frustumHits());
    }

    @Test
    void undrivenHitOutsideTheMainFrustumIsDrivenExactlyOnceAcrossSources() {
        // The sweep's whole reason to exist: this block entity sits outside
        // the main camera's frustum (the main pass never drove it - the
        // driven set is empty) but inside the shadow camera's region.
        StubTileEntity te = new StubTileEntity(INSIDE, true);
        Set<TileEntity> driven = drivenSet();
        List<TileEntity> drives = new ArrayList<>();
        Lane2CaptureSession session = new Lane2CaptureSession(2L);
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, driven, session, box -> true, drives::add);

        sweep.considerIndexed(List.of(te));
        sweep.considerIndexed(List.of(te));

        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(1, drives.size(), "two sources, one drive");
        assertSame(te, drives.get(0));
        assertEquals(1L, outcome.driven());
        assertEquals(2L, session.shadowSweepFrustumHits(),
                "both supplies are hits; the second is attributed to the driven side");
        assertEquals(1L, session.shadowSweepDriven());
        assertTrue(driven.contains(te), "the sweep marks its own drives in the driven set");
    }

    @Test
    void throwingDriveIsIsolatedAndTheSweepContinues() {
        StubTileEntity bad = new StubTileEntity(INSIDE, true);
        StubTileEntity good = new StubTileEntity(new AxisAlignedBB(8, 8, 8, 9, 9, 9), true);
        List<TileEntity> drives = new ArrayList<>();
        Lane2CaptureSession session = new Lane2CaptureSession(3L);
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), session, box -> true, te -> {
                    if (te == bad) {
                        throw new IllegalStateException("renderer blew up");
                    }
                    drives.add(te);
                });

        sweep.considerIndexed(List.of(bad, good));

        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(2L, outcome.frustumHits());
        assertEquals(1L, outcome.driven());
        assertEquals(1L, outcome.failures());
        assertEquals(List.of(good), drives, "the failure cost the bad caster its shadow, not the sweep");
        assertEquals(1L, session.shadowSweepFailures());
        assertEquals(1L, session.shadowSweepDriven());
    }

    @Test
    void throwingRenderBoxIsIsolatedAndNeverAHit() {
        ThrowingBoxTileEntity bad = new ThrowingBoxTileEntity();
        StubTileEntity good = new StubTileEntity(INSIDE, true);
        List<TileEntity> drives = new ArrayList<>();
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), null, box -> true, drives::add);

        sweep.considerIndexed(List.of(bad, good));

        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(1L, outcome.frustumHits(), "a box that throws cannot be frustum-tested");
        assertEquals(1L, outcome.driven());
        assertEquals(1L, outcome.failures());
        assertEquals(List.of(good), drives);
    }

    @Test
    void gateOffShapeIsZeroActivity() {
        StubTileEntity outside = new StubTileEntity(OUTSIDE, true);
        StubTileEntity wrongPass = new StubTileEntity(INSIDE, false);
        List<TileEntity> drives = new ArrayList<>();
        Lane2CaptureSession session = new Lane2CaptureSession(4L);
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), session, box -> true, drives::add);

        sweep.considerIndexed(List.of(outside, wrongPass));
        sweep.considerIndexed(List.of());

        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(FacetTerrainDriver.ShadowSweepOutcome.ZERO, outcome);
        assertTrue(drives.isEmpty());
        assertEquals(0L, session.shadowSweepFrustumHits());
        assertEquals(0L, session.shadowSweepDriven());
        assertEquals(0L, session.shadowSweepFailures());
    }

    /** A walked candidate that records every pass-predicate call and can run a hook inside the first one. */
    private static final class PassHookTileEntity extends TileEntity {
        private final List<TileEntity> considered;
        private Runnable hook = () -> {
        };

        PassHookTileEntity(List<TileEntity> considered) {
            this.considered = considered;
        }

        void onFirstPass(Runnable hook) {
            this.hook = hook;
        }

        @Override
        public AxisAlignedBB getRenderBoundingBox() {
            return INSIDE;
        }

        @Override
        public boolean shouldRenderInPass(int pass) {
            considered.add(this);
            Runnable run = hook;
            hook = () -> {
            };
            run.run();
            return true;
        }
    }

    @Test
    void walkedWalkSurvivesGuestCodeMutatingTheSourceMidWalk() {
        // The pass predicate is the first guest code the walked path calls on
        // each candidate. A mod that loads/unloads tile entities there (the
        // same re-entrancy the drive's renderers have) mutates the live
        // source during the walk: on the pre-fix live iteration the next
        // iterator step throws ConcurrentModificationException.
        List<TileEntity> considered = new ArrayList<>();
        PassHookTileEntity first = new PassHookTileEntity(considered);
        PassHookTileEntity second = new PassHookTileEntity(considered);
        PassHookTileEntity third = new PassHookTileEntity(considered);
        PassHookTileEntity addedMidWalk = new PassHookTileEntity(considered);
        List<TileEntity> source = new ArrayList<>(List.of(first, second, third));
        first.onFirstPass(() -> {
            source.remove(third);
            source.add(addedMidWalk);
        });
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), null, box -> true, te -> {
                });

        assertDoesNotThrow(() -> sweep.considerWalked(source));

        assertEquals(List.of(first, second, third), considered,
                "the visited population is the walk-start one, in order - "
                        + "the removed candidate is still visited, the added one waits");
        assertEquals(List.of(first, second, addedMidWalk), source,
                "the mutation really happened during the walk");
    }

    /** A walked candidate with a registered renderer, so the walked path's renderer check passes. */
    private static final class RegisteredStubTileEntity extends StubTileEntity {
        RegisteredStubTileEntity() {
            super(INSIDE, true);
        }
    }

    @Test
    void walkedDriveThatLoadsAndUnloadsMidWalkCannotBreakTheSweep() {
        // The production shape of the observed crash: the drive renders a
        // block entity and the renderer loads one tile entity and unloads
        // another, mutating the live source (in production the world's
        // loaded list) under the walk.
        ClientRegistry.bindTileEntitySpecialRenderer(RegisteredStubTileEntity.class,
                new TileEntitySpecialRenderer<TileEntity>() {
                    @Override
                    public void render(TileEntity te, double x, double y, double z,
                                       float partialTicks, int destroyStage, float alpha) {
                    }
                });
        RegisteredStubTileEntity first = new RegisteredStubTileEntity();
        RegisteredStubTileEntity second = new RegisteredStubTileEntity();
        RegisteredStubTileEntity third = new RegisteredStubTileEntity();
        RegisteredStubTileEntity addedMidWalk = new RegisteredStubTileEntity();
        List<TileEntity> source = new ArrayList<>(List.of(first, second, third));
        List<TileEntity> drives = new ArrayList<>();
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), null, box -> true, te -> {
                    drives.add(te);
                    if (drives.size() == 1) {
                        source.remove(third);
                        source.add(addedMidWalk);
                    }
                });

        assertDoesNotThrow(() -> sweep.considerWalked(source));

        assertEquals(List.of(first, second, third), drives,
                "every walk-start candidate is driven exactly once, in order");
        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(3L, outcome.frustumHits());
        assertEquals(3L, outcome.driven());
        assertEquals(0L, outcome.failures());
        assertEquals(List.of(first, second, addedMidWalk), source,
                "the mutation really happened during the walk");
    }

    /**
     * The walked path's renderer discipline, executed against the indexed
     * path's: a walked candidate with no registered renderer is not a hit at
     * all (the walk supplies foreign collections, so renderer-less entries
     * must be filtered here), while the same candidate supplied through the
     * indexed path - whose buckets only ever hold renderer-bearing entries -
     * is driven. This is the requireRenderer seat the snapshot tests ride on.
     */
    @Test
    void walkedPathRequiresARendererWhereTheIndexedPathDoesNot() {
        StubTileEntity unregistered = new StubTileEntity(INSIDE, true);
        List<TileEntity> drives = new ArrayList<>();
        FacetTerrainDriver.ShadowSweep walked = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), null, box -> true,
                drives::add);
        walked.considerWalked(List.of(unregistered));
        assertEquals(FacetTerrainDriver.ShadowSweepOutcome.ZERO, walked.outcome(),
                "a walked candidate without a renderer is never considered");
        assertTrue(drives.isEmpty());

        FacetTerrainDriver.ShadowSweep indexed = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), null, box -> true,
                drives::add);
        indexed.considerIndexed(List.of(unregistered));
        assertEquals(1L, indexed.outcome().driven(),
                "the indexed path trusts its buckets and drives the same candidate");
        assertEquals(List.of(unregistered), drives);
    }

    /** Walked duplicates and the empty walk: one drive, then pure no-op. */
    @Test
    void walkedDuplicatesDriveOnceAndTheEmptyWalkIsANoop() {
        ClientRegistry.bindTileEntitySpecialRenderer(RegisteredStubTileEntity.class,
                new TileEntitySpecialRenderer<TileEntity>() {
                    @Override
                    public void render(TileEntity te, double x, double y, double z,
                                       float partialTicks, int destroyStage, float alpha) {
                    }
                });
        RegisteredStubTileEntity te = new RegisteredStubTileEntity();
        List<TileEntity> drives = new ArrayList<>();
        FacetTerrainDriver.ShadowSweep sweep = new FacetTerrainDriver.ShadowSweep(
                new RegionCamera(SHADOW_REGION), 0, drivenSet(), null, box -> true,
                drives::add);

        sweep.considerWalked(List.of());
        assertEquals(FacetTerrainDriver.ShadowSweepOutcome.ZERO, sweep.outcome(),
                "the empty walk is pure no-op");

        sweep.considerWalked(List.of(te, te));
        assertEquals(List.of(te), drives,
                "the same candidate twice in one walk is driven exactly once");
        FacetTerrainDriver.ShadowSweepOutcome outcome = sweep.outcome();
        assertEquals(2L, outcome.frustumHits());
        assertEquals(1L, outcome.driven());
        assertEquals(1L, outcome.mainDriven(),
                "the second supply is attributed to the driven side");
    }
}
