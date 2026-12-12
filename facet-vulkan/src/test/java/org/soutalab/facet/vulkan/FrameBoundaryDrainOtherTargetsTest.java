package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frame boundary drains every queued target, not only the bound one (BH-15, the drain half of
 * BH-14/15/16, in the corrected form).
 * <p>
 * The defect: a group accepted for a target that is never bound again - the menu panorama's one-shot
 * identity, the loading screen's - sat in the queue until the frame boundary dropped it, counted per
 * identity, and the image it was meant for stayed empty. The first drain (e87aa0ec1) drew them by
 * swapping the current-target fields and re-running the single-target window body under the swapped
 * values; the body recorded barriers and a pass for an identity the frame's command buffer did not
 * belong to, and the device was lost (reverted in e30a23cd6). The form pinned here is the one the
 * incident record prescribed - a pass of the target's own, opened through the bind seat: the drain
 * moves the registry through {@code RenderTargetRegistry.noteBind}, runs the same guarded flush the
 * bound target's serve uses, and restores the frame's bind.
 * <p>
 * What this proves and what it does not: it proves, at the recorder level, that the serve visits a
 * queued non-bound target (its groups are consumed by a flush while that target is the registry's
 * current one, and the kept {@code drainedOtherTargetPasses} counter moves), that the registry is
 * restored to the frame's bind afterwards - the half of the lifetime invariant this harness can see:
 * no recorded state is left pointing at a target the frame did not bind - and that the boundary drop
 * still takes, with its per-target counting unchanged, whatever the drain cannot run for. This
 * harness has no device, so a served group is consumed by the flush's own failure accounting rather
 * than recorded into the target's image; that the draws land in the right image is a leg's
 * acceptance, not this test's.
 */
class FrameBoundaryDrainOtherTargetsTest {

    /** The main framebuffer's identity in the measured XA runs. */
    private static final long MAIN_IDENTITY = 0x45144fdfL;

    /** The menu panorama's one-shot identity, as the recorder's own comments record it. */
    private static final long OTHER_IDENTITY = 572879803L;

    private static Lane2ImmediateRecorder newBackendForDrainTest() throws Exception {
        Lane2ImmediateRecorder backend = TestInstances.allocate(Lane2ImmediateRecorder.class);

        setField(backend, "targetRegistry", new RenderTargetRegistry());
        setField(backend, "immediateStatistics", new ImmediateStatistics());
        setField(backend, "targetStatistics", new TargetStatistics());
        setField(backend, "fontBatch", new FontBatch());
        setField(backend, "immediateGroups", new ArrayList<ImmediateGroup>());
        setField(backend, "reports", new BackendDiagnostics());
        // Unconstructed allocation skips the field initializers, so the collections the boundary, the drain
        // and the drop touch are installed by hand, as in FrameBoundaryServeBeforeDropTest.
        setField(backend, "postAcceptDroppedByFormat", new int[VulkanImmediateFormats.COUNT]);
        setField(backend, "unflushedTargetDroppedByTarget",
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        setField(backend, "unflushedTargetDroppedBatchesByTarget",
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap());
        setField(backend, "framebufferIdentityIsMain",
                new it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap());
        setField(backend, "batchReuseThisFrame", new HashSet<Long>());
        setField(backend, "batchReuseLastFrame", new HashSet<Long>());
        // The frame state lives on the FrameCoordinator; a bare instance is the menu-frame shape the
        // boundary exists for (no snapshot since the boundary, no arena, not stalled, no command
        // state - which is also why a served window cannot open in this harness).
        setField(backend, "frame",
                TestInstances.allocate(FrameCoordinator.class));
        return backend;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = Lane2ImmediateRecorder.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    /**
     * Queues one already-closed group for the identity, as a pass that never came back leaves it.
     * The group-count seat reads the mesh ({@code countGroupsForTarget} counts only groups whose
     * mesh holds something), so the group carries a bare mesh shell with one vertex; the stamp
     * marks that mesh borrowed, so the discard paths never try to delete a mesh this harness
     * invented.
     */
    private static void queueGroup(Lane2ImmediateRecorder backend, long identity, int batches)
            throws Exception {
        VulkanDynamicMesh mesh = TestInstances.allocate(VulkanDynamicMesh.class);
        Field vertexCount = VulkanDynamicMesh.class.getDeclaredField("vertexCount");
        vertexCount.setAccessible(true);
        vertexCount.setInt(mesh, 1);
        ImmediateGroup queued = ImmediateGroup.obtain(
                mesh, new float[16], new float[16], VulkanImmediateFormats.ITEM, 7, 11L, null,
                identity);
        queued.batches = batches;
        queued.postClears = null;
        queued.stamp = GroupStamp.obtain(0L, 0, true, 0);
        backend.immediateGroups.add(queued);
    }

    @Test
    void serveVisitsTheQueuedTargetAndRestoresTheBind() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        queueGroup(backend, OTHER_IDENTITY, 5);

        boolean served = backend.facet$serveQueuedTarget(
                OTHER_IDENTITY, false, MAIN_IDENTITY, true);

        assertTrue(served, "the serve must consume the queued target's groups through a flush");
        assertEquals(5L, backend.immediateStatistics.orderingFlushDroppedBatches(),
                "with no device the window cannot open, so the flush's failure accounting is what "
                        + "consumes the group in this harness - the seat is the flush, not the drop");
        assertEquals(1, backend.targetStatistics.drainedOtherTargetPasses(),
                "one drained pass is counted for the target the serve consumed");
        assertEquals(0, backend.targetStatistics.unflushedTargetGroupsDropped(),
                "nothing reaches the boundary drop for a target the serve visited");
        assertTrue(backend.immediateGroups.isEmpty(),
                "the served group leaves the queue through the flush, not the drop");
        assertEquals(MAIN_IDENTITY, backend.targetRegistry.currentIdentity(),
                "the registry is restored to the bind the frame was left with");
        assertTrue(backend.targetRegistry.currentIsMain(),
                "the restored bind keeps its main flag");
    }

    @Test
    void serveWithoutQueuedGroupsVisitsNothing() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");

        boolean served = backend.facet$serveQueuedTarget(
                OTHER_IDENTITY, false, MAIN_IDENTITY, true);

        assertFalse(served, "a target with no queued groups is not visited");
        assertEquals(0, backend.targetStatistics.drainedOtherTargetPasses());
        assertEquals(MAIN_IDENTITY, backend.targetRegistry.currentIdentity(),
                "the registry never moved for an empty target");
    }

    @Test
    void boundaryDropTakesNothingForTargetsTheDrainReached() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        queueGroup(backend, MAIN_IDENTITY, 3);
        queueGroup(backend, OTHER_IDENTITY, 5);

        backend.facet$frameBoundary();

        assertEquals(0, backend.targetStatistics.unflushedTargetGroupsDropped(),
                "the boundary drop takes nothing: the bound serve and the drain reached both targets");
        assertTrue(backend.unflushedTargetDroppedByTarget.isEmpty(),
                "no per-target boundary drop is recorded for either target");
        assertTrue(backend.immediateGroups.isEmpty(),
                "both groups leave the queue through flushes, not the drop");
        assertEquals(MAIN_IDENTITY, backend.targetRegistry.currentIdentity(),
                "the boundary leaves the registry on the frame's own bind");
    }

    @Test
    void boundaryDropStillTakesWhatTheDrainCannotRunFor() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        queueGroup(backend, OTHER_IDENTITY, 5);
        // A window already mid-flush: the drain's own guard returns without touching the queue,
        // which is the device-less stand-in for every "the drain could not draw this" case.
        backend.immediateWindowBusy = true;

        backend.facet$frameBoundary();

        assertEquals(0, backend.targetStatistics.drainedOtherTargetPasses(),
                "no drained pass is claimed for a target the drain could not run for");
        assertEquals(5, backend.targetStatistics.unflushedTargetGroupsDropped(),
                "what the drain cannot draw is still dropped at the boundary, counted in batches");
        assertEquals(1, backend.unflushedTargetDroppedByTarget.get(OTHER_IDENTITY),
                "the drop still records the frame against the target that never got its pass");
        assertEquals(5, backend.unflushedTargetDroppedBatchesByTarget.get(OTHER_IDENTITY),
                "the drop still records the batches against that target");
        assertTrue(backend.immediateGroups.isEmpty(),
                "the dropped group leaves the queue at the boundary, as before");
    }

    @Test
    void drainServesEveryOtherTargetAndLeavesTheBoundGroup() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        queueGroup(backend, OTHER_IDENTITY, 2);
        queueGroup(backend, OTHER_IDENTITY + 1L, 3);
        queueGroup(backend, MAIN_IDENTITY, 4);

        backend.facet$drainUnflushedTargetGroups();

        assertEquals(1, backend.targetStatistics.drainedOtherTargetPasses(),
                "the first other target's serve flush consumes the whole queue in this harness, "
                        + "so the second target has nothing left to drain");
        assertTrue(backend.immediateGroups.isEmpty(),
                "every queued group leaves through the drain flush, none through the drop");
        assertEquals(MAIN_IDENTITY, backend.targetRegistry.currentIdentity(),
                "the registry ends back on the frame's bind after every serve");
        assertTrue(backend.targetRegistry.currentIsMain());
    }

    @Test
    void repeatedBoundaryAfterDrainCountsNothingTwice() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        queueGroup(backend, OTHER_IDENTITY, 5);

        backend.facet$frameBoundary();
        int drainedAfterFirst = backend.targetStatistics.drainedOtherTargetPasses();
        long droppedAfterFirst = backend.immediateStatistics.orderingFlushDroppedBatches();
        backend.facet$frameBoundary();

        assertEquals(drainedAfterFirst, backend.targetStatistics.drainedOtherTargetPasses(),
                "the second boundary finds nothing queued and claims no further pass");
        assertEquals(0, backend.targetStatistics.unflushedTargetGroupsDropped());
        assertEquals(droppedAfterFirst, backend.immediateStatistics.orderingFlushDroppedBatches(),
                "no group is consumed twice");
        assertTrue(backend.immediateGroups.isEmpty());
    }

    @Test
    void busyWindowServeRefusesWithoutMovingTheRegistry() throws Exception {
        Lane2ImmediateRecorder backend = newBackendForDrainTest();
        backend.targetRegistry.noteBind(MAIN_IDENTITY, true, "frame-image");
        queueGroup(backend, OTHER_IDENTITY, 5);
        backend.immediateWindowBusy = true;

        boolean served = backend.facet$serveQueuedTarget(
                OTHER_IDENTITY, false, MAIN_IDENTITY, true);

        assertFalse(served, "a mid-flush window cannot be re-entered for the drain");
        assertEquals(1, backend.immediateGroups.size(), "the group stays queued for the drop");
        assertEquals(0, backend.targetStatistics.drainedOtherTargetPasses());
        assertEquals(MAIN_IDENTITY, backend.targetRegistry.currentIdentity());
    }

    /**
     * The wiring the harness cannot reach: the world boundary lives on captureWorldSnapshot, whose
     * full state no device-less harness installs, so its drain-before-drop order is pinned on the
     * source, in the suite's source-pin form. The same pin holds the lifetime invariant's static
     * half: the serve moves the registry through noteBind and restores the frame's bind in a
     * finally - never by assigning the registry's current identity, which is the field-swap shape
     * that lost the device.
     */
    @Test
    void bothBoundariesDrainBeforeTheyDropAndTheServeRestoresInAFinally() throws IOException {
        String recorder = readRecorder();

        int snapshot = recorder.indexOf("public void captureWorldSnapshot()");
        assertTrue(snapshot >= 0, "the world boundary seat is present");
        int worldDrain = recorder.indexOf("facet$drainUnflushedTargetGroups();", snapshot);
        int worldDrop = recorder.indexOf(
                "facet$dropUnflushedTargetGroups(\"world frame boundary\")", snapshot);
        assertTrue(worldDrain > snapshot && worldDrop > worldDrain,
                "the world boundary drains before it drops");

        int boundary = recorder.indexOf("public void facet$frameBoundary()");
        assertTrue(boundary >= 0, "the menu boundary seat is present");
        int menuDrain = recorder.indexOf("facet$drainUnflushedTargetGroups();", boundary);
        int menuDrop = recorder.indexOf(
                "facet$dropUnflushedTargetGroups(\"menu frame boundary\")", boundary);
        assertTrue(menuDrain > boundary && menuDrop > menuDrain,
                "the menu boundary drains before it drops");

        int serve = recorder.indexOf("boolean facet$serveQueuedTarget(");
        assertTrue(serve >= 0, "the per-target serve seat is present");
        String serveBody = recorder.substring(serve, Math.min(recorder.length(), serve + 2400));
        int bindIn = serveBody.indexOf("noteBind(identity, isMain");
        int flush = serveBody.indexOf("flushPendingBeforeGlDraw()");
        int finallyAt = serveBody.indexOf("finally");
        int bindBack = serveBody.indexOf("noteBind(boundIdentity, boundIsMain");
        assertTrue(bindIn >= 0 && flush > bindIn && finallyAt > flush && bindBack > finallyAt,
                "the serve binds through noteBind, flushes, and restores the frame's bind in a finally");
    }

    /**
     * The swap point's own drain (white loading screen, seat B): inside
     * launchIntegratedServer's polling loop no frame boundary runs, so the frame-boundary
     * flush the swap point performs is the only seat that can serve the loading screen's
     * identity before its blit draws. The pin is the order inside that body: the drain of
     * the other targets must precede the bound target's flush, because the blit the bound
     * flush draws samples the mirror the drain's serve publishes.
     */
    @Test
    void swapPointBoundaryDrainsOtherTargetsBeforeTheBoundFlush() throws IOException {
        String coordinator = readCoordinator();
        int body = coordinator.indexOf("void facet$flushPendingAtFrameBoundaryBody(");
        assertTrue(body >= 0, "the swap-point boundary body seat is present");
        int drain = coordinator.indexOf("facet$drainUnflushedTargetGroups()", body);
        int boundFlush = coordinator.indexOf("this.funnel.flushPendingBeforeGlDraw();", body);
        assertTrue(drain > body && boundFlush > drain,
                "the swap-point boundary drains the other targets before the bound flush draws the blit");
    }

    private static String readCoordinator() throws IOException {
        String repoRelative =
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        throw new IllegalStateException(
                "cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    private static String readRecorder() throws IOException {
        String repoRelative =
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule);
        }
        throw new IllegalStateException(
                "cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
