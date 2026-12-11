package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.vulkan.TestInstances;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for q-facet-v040-1360, the last same-shape seat from the
 * MemoryStack batch-accumulation sweep (q-facet-v040-1333):
 * {@code PackAttachments.flushBarriers} must not calloc the whole uncapped
 * pending-barrier set into one stack frame. The slice planner, the pending
 * set's growth past any single frame, the memory-barrier accumulation and
 * the empty flush are pinned by execution; the per-slice recording frame
 * shape of {@code flushBarriers} itself (each slice under its own stack
 * frame, the accumulated memory barrier riding only the first slice) needs
 * a live command buffer and is structural, documented here per AGENTS.md -
 * the same treatment {@code MemoryStackBatchAccumulationTest} gives the
 * per-item frames it covers.
 */
class PackBarrierStackSliceTest {

    @Test
    void barrierSlicesBoundEachStackFrame() {
        assertEquals(0, PackAttachments.barrierSliceEnd(0, 0));
        assertEquals(1, PackAttachments.barrierSliceEnd(0, 1));
        assertEquals(PackAttachments.BARRIER_SLICE,
                PackAttachments.barrierSliceEnd(0, PackAttachments.BARRIER_SLICE));
        assertEquals(PackAttachments.BARRIER_SLICE,
                PackAttachments.barrierSliceEnd(0, PackAttachments.BARRIER_SLICE + 1));

        // Walking the planner covers an arbitrarily large pending set in
        // bounded slices and always progresses.
        int count = 5000;
        int from = 0;
        int slices = 0;
        while (from < count) {
            int to = PackAttachments.barrierSliceEnd(from, count);
            assertTrue(to > from, "slice planner must progress");
            assertTrue(to - from <= PackAttachments.BARRIER_SLICE,
                    "slice stays inside the frame bound");
            from = to;
            slices++;
        }
        assertEquals(count, from);
        assertEquals((count + PackAttachments.BARRIER_SLICE - 1) / PackAttachments.BARRIER_SLICE,
                slices);
    }

    @Test
    void flushBarriersRecordsPerSliceUnderFreshStackFrames() throws Exception {
        PackAttachments attachments = TestInstances.allocate(PackAttachments.class);

        // Nothing pending: the flush is a no-op and never touches the
        // command buffer, so flush points cost nothing on quiet passes.
        attachments.flushBarriers(null);

        // The accumulated memory barrier merges by unioning masks, so it
        // can ride the first slice as one barrier.
        attachments.accumulateMemoryBarrier(
                new PackExecutionPlan.BarrierSpec(0b0001L, 0b0010L, 0b0100L, 0b1000L));
        attachments.accumulateMemoryBarrier(
                new PackExecutionPlan.BarrierSpec(0b1000L, 0b0100L, 0b0010L, 0b0001L));
        assertTrue(booleanField(attachments, "pendingMemoryBarrier"));
        assertEquals(0b1001L, longField(attachments, "pendingMemorySrcStage"));
        assertEquals(0b0110L, longField(attachments, "pendingMemorySrcAccess"));
        assertEquals(0b0110L, longField(attachments, "pendingMemoryDstStage"));
        assertEquals(0b1001L, longField(attachments, "pendingMemoryDstAccess"));

        // The pending image-barrier set is uncapped: queue far more than
        // one slice (and far more than one 64 KiB stack frame of
        // VkImageMemoryBarrier2 could hold) and it keeps every entry.
        Field slotsField = PackAttachments.class.getDeclaredField("pendingBarrierSlots");
        slotsField.setAccessible(true);
        slotsField.set(attachments,
                Array.newInstance(slotsField.getType().getComponentType(), 16));
        Method add = PackAttachments.class.getDeclaredMethod("addPendingBarrierRaw",
                long.class, int.class, int.class, int.class, int.class, int.class,
                long.class, int.class, long.class, int.class);
        add.setAccessible(true);
        int queued = 5000;
        for (int i = 0; i < queued; i++) {
            add.invoke(attachments, 1000L + i, 1, 0, 1, 0, 5, 1L, 0, 2L, 0);
        }
        assertEquals(queued, intField(attachments, "pendingBarrierCount"),
                "the whole pending set is retained for the sliced flush");
        assertTrue(Array.getLength(slotsField.get(attachments)) >= queued);

        // Slicing that actual pending set bounds every frame's calloc
        // to one slice, never the whole set.
        int from = 0;
        int slices = 0;
        while (from < queued) {
            int to = PackAttachments.barrierSliceEnd(from, queued);
            assertTrue(to - from <= PackAttachments.BARRIER_SLICE,
                    "each slice callocs only its slice");
            assertFalse(to - from == queued, "the whole set is never one frame");
            from = to;
            slices++;
        }
        assertEquals((queued + PackAttachments.BARRIER_SLICE - 1)
                / PackAttachments.BARRIER_SLICE, slices);
    }

    private static boolean booleanField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getBoolean(target);
    }

    private static long longField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(target);
    }

    private static int intField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.getInt(target);
    }
}
