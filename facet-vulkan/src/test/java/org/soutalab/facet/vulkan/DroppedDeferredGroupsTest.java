package org.soutalab.facet.vulkan;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.hal.FrameLinearRing;
import org.soutalab.facet.vulkan.hal.LinearRingAllocator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A queued frame that ends early used to drop the groups of its remaining operations. Their holds on the frame slot's
 * linear ring were never given back, so the slot was never emptied again: it filled up, and every fourth frame lost
 * each draw that needs the ring (a blurred menu background flashed black).
 */
class DroppedDeferredGroupsTest {
    private static final int SLOT = 1;

    private final LinearRingAllocator slot = new LinearRingAllocator(1L << 20);
    private FrameCoordinator frame;
    private FrameLinearRing ring;

    @BeforeEach
    void frame() throws Exception {
        this.ring = TestInstances.allocate(FrameLinearRing.class);
        set(FrameLinearRing.class, this.ring, "buffers", new long[2]);
        set(FrameLinearRing.class, this.ring, "allocators",
                new LinearRingAllocator[] {new LinearRingAllocator(1L << 20), this.slot});
        this.frame = TestInstances.allocate(FrameCoordinator.class);
        set(FrameCoordinator.class, this.frame, "scheduler", new FrameSubmissionScheduler());
        set(FrameCoordinator.class, this.frame, "recordedImmediateGroups", new ArrayList<ImmediateGroup>());
        set(FrameCoordinator.class, this.frame, "retiredImmediateGroups", new ArrayList<ImmediateGroup>());
    }

    @Test
    void aFrameThatFailsGivesBackTheGroupsItNeverReached() throws Exception {
        FullFrameRenderThread.DeferredFramePacket packet = packet();
        // No recorder is installed, so the first operation fails before any group is drawn.
        packet.addOp(draw(group(), group()));
        packet.addOp(draw(group()));

        assertThrows(NullPointerException.class, () -> this.frame.executeDeferredPacket(packet));

        assertEquals(3, this.frame.retiredImmediateGroups.size());
        assertSlotIsEmptiedByTheNextSubmission();
    }

    @Test
    void anOperationTheReplayRefusesGivesItsGroupsBack() throws Exception {
        this.frame.funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        set(Lane2ImmediateRecorder.class, this.frame.funnel, "frame", this.frame);
        this.frame.frameBufferOpen = true;
        this.frame.gpuStalled = true;
        FullFrameRenderThread.DeferredFramePacket packet = packet();
        packet.addOp(draw(group(), group()));

        this.frame.executeDeferredPacket(packet);

        assertEquals(2, this.frame.retiredImmediateGroups.size());
        assertSlotIsEmptiedByTheNextSubmission();
    }

    @Test
    void groupsThatAlreadyHaveAnOwnerAreLeftToIt() throws Exception {
        ImmediateGroup recorded = group();
        ImmediateGroup retired = group();
        ImmediateGroup submitted = group();
        submitted.retireSequence = 5L;
        this.frame.recordedImmediateGroups.add(recorded);
        this.frame.retiredImmediateGroups.add(retired);
        FullFrameRenderThread.Op op = draw(recorded, retired, submitted);

        this.frame.retireUndrawnGroups(op);
        this.frame.retireUndrawnGroups(op);

        assertEquals(List.of(recorded), this.frame.recordedImmediateGroups);
        assertEquals(List.of(retired), this.frame.retiredImmediateGroups);
        assertEquals(5L, submitted.retireSequence);
    }

    private void assertSlotIsEmptiedByTheNextSubmission() {
        assertFalse(this.slot.reset(), "the groups still hold the slot");
        long next = this.frame.scheduler.submitSequence() + 1L;
        for (ImmediateGroup group : this.frame.retiredImmediateGroups) {
            assertEquals(next, group.retireSequence, "the open recording may name the mesh, so it waits for its submission");
            group.mesh.delete();
        }
        assertEquals(0, this.slot.holds());
        assertFalse(this.slot.resetDeferred());
        assertEquals(0L, this.slot.used(), "the slot starts the next frame empty");
    }

    private FullFrameRenderThread.DeferredFramePacket packet() {
        return new FullFrameRenderThread.DeferredFramePacket(1L, SLOT, this.frame::executeDeferredPacket);
    }

    private static FullFrameRenderThread.Op draw(ImmediateGroup... groups) {
        FullFrameRenderThread.Op op = new FullFrameRenderThread.Op(FullFrameRenderThread.OP_CLEAR_AND_DRAW_GROUPS);
        op.groups = new ArrayList<>(List.of(groups));
        return op;
    }

    /** A group whose mesh holds a slice of the ring slot, as one closed on the game thread does. */
    private ImmediateGroup group() throws Exception {
        assertTrue(this.slot.alloc(1024L, 16L) >= 0L);
        Constructor<VulkanFrameArena.RingRegion> make =
                VulkanFrameArena.RingRegion.class.getDeclaredConstructor(FrameLinearRing.class, int.class);
        make.setAccessible(true);
        VulkanFrameArena.RingRegion region = make.newInstance(this.ring, SLOT);
        region.seal();
        VulkanDynamicMesh mesh = TestInstances.allocate(VulkanDynamicMesh.class);
        set(VulkanDynamicMesh.class, mesh, "frameRegion", region);
        ImmediateGroup group = TestInstances.allocate(ImmediateGroup.class);
        group.mesh = mesh;
        return group;
    }

    private static void set(Class<?> type, Object owner, String name, Object value) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }
}
