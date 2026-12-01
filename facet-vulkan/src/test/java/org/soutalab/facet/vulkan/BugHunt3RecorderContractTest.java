package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Bug-hunt 3's two recorder findings, pinned at the level the queue and the matrix
 * mirror live (the same level {@link GroupQueueMutationStampTest} pins its sites at;
 * a GPU-side acceptance belongs to a leg, not to this file).
 * <p>
 * BH3-3: {@link Lane2ImmediateRecorder#facet$flushCapturedUpTo(int)} stashes the
 * watermark-overflow main groups out of {@code immediateGroups}, runs the nested flush,
 * and restores them - two queue membership changes that, alone among the whole-queue
 * operations, did not advance {@code groupQueueMutation}. A count the nested flush
 * cached against the unadvanced stamp (0 for the main target, taken at the window
 * gate) stayed valid after the restore, so the restored groups were invisible to
 * every later flush gate and the frame boundary dropped them undrawn.
 * <p>
 * BH3-4: {@code perspective()} and {@code frustum()} were the only matrix entries that
 * did not set {@code matricesDirty}, so a projection installed through them reached
 * the snapshot readers in its previous form whenever no other matrix call intervened
 * before the next captured batch.
 */
class BugHunt3RecorderContractTest {

    // ------------------------------------------------------------------ BH3-3

    /**
     * Watermark 0 stashes every main group, so the nested flush sees an empty queue
     * and changes nothing itself: the only membership changes in the whole call are
     * the stash and the restore, and the stamp must advance once for each.
     */
    @Test
    void theStashAndTheRestoreEachAdvanceTheMutationStamp() throws Exception {
        Lane2ImmediateRecorder backend = newBackend();
        backend.immediateGroups.add(group(0L));
        backend.immediateGroups.add(group(0L));
        backend.immediateGroups.add(group(0L));
        assertEquals(3, backend.countGroupsForTarget(0L), "all three groups are queued");
        long stampBefore = backend.groupQueueMutation;

        backend.facet$flushCapturedUpTo(0);

        assertEquals(stampBefore + 2, backend.groupQueueMutation,
                "the stash and the restore are two membership changes and owe two advances;"
                        + " an unadvanced stamp keeps a count cached mid-flush valid");
        assertEquals(3, backend.immediateGroups.size(), "the stashed groups are restored");
        assertEquals(3, backend.countGroupsForTarget(0L),
                "the restored groups are counted, not hidden behind a mid-flush zero");
    }

    /**
     * The end-to-end shape with a held group: the nested flush drops the one group the
     * watermark held (the replacement-announced drop, the bare harness's deterministic
     * funnel form), the two stashed groups come back, and the count describes the
     * restored queue.
     */
    @Test
    void theRestoredGroupsSurviveTheNestedFlush() throws Exception {
        Lane2ImmediateRecorder backend = newBackend();
        backend.targetRegistry.noteReplacementAnnounced();
        backend.immediateGroups.add(group(0L));
        backend.immediateGroups.add(group(0L));
        backend.immediateGroups.add(group(0L));
        assertEquals(3, backend.countGroupsForTarget(0L));
        long stampBefore = backend.groupQueueMutation;

        backend.facet$flushCapturedUpTo(1);

        assertEquals(2, backend.immediateGroups.size(),
                "the held group was flushed away; the two stashed groups are back");
        assertEquals(2, backend.countGroupsForTarget(0L),
                "the count follows the restored queue");
        assertTrue(backend.groupQueueMutation > stampBefore,
                "the call advanced the mutation stamp");
    }

    // ------------------------------------------------------------------ BH3-4

    @Test
    void perspectiveMarksTheMatricesDirty() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.matricesDirty = false;
        recorder.perspective(70.0f, 16.0f / 9.0f, 0.05f, 1000.0f);
        assertTrue(recorder.matricesDirty,
                "a projection installed by perspective() must reach the snapshot refresh");
    }

    @Test
    void frustumMarksTheMatricesDirty() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.matricesDirty = false;
        recorder.frustum(-1.0, 1.0, -1.0, 1.0, 0.05, 1000.0);
        assertTrue(recorder.matricesDirty,
                "a projection installed by frustum() must reach the snapshot refresh");
    }

    @Test
    void degenerateProjectionCallsChangeNoStateAndOweNoDirty() {
        Lane2ImmediateRecorder recorder = new Lane2ImmediateRecorder(null, null, null);
        recorder.matricesDirty = false;
        recorder.perspective(70.0f, 0.0f, 0.05f, 1000.0f);
        assertFalse(recorder.matricesDirty, "aspect 0 installs nothing");
        recorder.frustum(1.0, 1.0, -1.0, 1.0, 0.05, 1000.0);
        assertFalse(recorder.matricesDirty, "a zero-width frustum installs nothing");
    }

    // ------------------------------------------------------------------ harness

    private static Lane2ImmediateRecorder newBackend() throws Exception {
        Unsafe unsafe = unsafe();
        Lane2ImmediateRecorder backend =
                (Lane2ImmediateRecorder) unsafe.allocateInstance(Lane2ImmediateRecorder.class);
        setField(backend, "packCaptureBridge", new Lane2PackCaptureBridge(backend));
        setField(backend, "targetRegistry", new RenderTargetRegistry());
        setField(backend, "immediateStatistics", new ImmediateStatistics());
        setField(backend, "fontBatch", new FontBatch());
        setField(backend, "immediateGroups", new ArrayList<ImmediateGroup>());
        setField(backend, "keptImmediateGroups", new ArrayList<ImmediateGroup>());
        setField(backend, "postAcceptDroppedByFormat", new int[VulkanImmediateFormats.COUNT]);
        // E7: the frame state lives on the FrameCoordinator the funnel points at; the
        // flush path reads the current frame id through it.
        setField(backend, "frame",
                (FrameCoordinator) unsafe.allocateInstance(FrameCoordinator.class));
        // allocateInstance skips the field initialisers, so the count cache starts at
        // 0/0/0 here - a state the real backend never has (its initialisers set
        // MIN_VALUE / -1). Installed by hand, as in GroupQueueMutationStampTest.
        setField(backend, "cachedCountTarget", Long.valueOf(Long.MIN_VALUE));
        setField(backend, "cachedCountMutation", Long.valueOf(-1L));
        return backend;
    }

    /** A group for {@code target} whose mesh is non-empty, which is what {@code countGroupsForTarget} requires. */
    private static ImmediateGroup group(long target) throws Exception {
        VulkanDynamicMesh mesh = (VulkanDynamicMesh) unsafe().allocateInstance(VulkanDynamicMesh.class);
        setField(mesh, "indexCount", Integer.valueOf(6));
        setField(mesh, "vertexCount", Integer.valueOf(4));
        ImmediateGroup group = ImmediateGroup.obtain(mesh, new float[16], new float[16],
                VulkanImmediateFormats.ITEM, 7, 11L, null, target);
        group.batches = 1;
        return group;
    }

    private static Unsafe unsafe() throws Exception {
        Field theUnsafe = Unsafe.class.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        return (Unsafe) theUnsafe.get(null);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
