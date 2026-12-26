package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The first terrain layer of a queued frame refreshes the block atlas and the lightmap. When that
 * re-uploads a whole mirror it hands the open packet in and waits for the worker, so the packet the
 * layer was about to be queued into is gone. The capture must then step aside for the caller's direct
 * path; it used to read the missing packet and crash the game.
 */
class DeferredTerrainRefreshBailoutTest {

    /** Stands in for a refresh whose upload hands the packet in, as flushDeferredFrameAndAwaitIdle does. */
    static final class HandsThePacketIn extends CopyReadSide {
        FrameCoordinator coordinator;

        HandsThePacketIn() {
            super(null, null, null);
        }

        @Override
        void refreshTextures() {
            this.coordinator.activeDeferredPacket = null;
            this.coordinator.deferredFrameActive = false;
        }
    }

    @Test
    void aRefreshThatEndsTheQueuedFrameSendsTheLayerToTheDirectPath() throws Exception {
        FrameCoordinator coordinator = TestInstances.allocate(FrameCoordinator.class);
        coordinator.frameId = 7L;
        coordinator.deferredFrameActive = true;
        coordinator.activeDeferredPacket = new FullFrameRenderThread.DeferredFramePacket(7L, 1, packet -> { });
        HandsThePacketIn refresh = new HandsThePacketIn();
        refresh.coordinator = coordinator;
        VulkanGlTexture mirror = TestInstances.allocate(VulkanGlTexture.class);
        set(mirror, "view", 1L);
        Lane2ImmediateRecorder funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        funnel.lightmapTexture = mirror;
        VulkanBackendAdapter adapter = TestInstances.allocate(VulkanBackendAdapter.class);
        set(adapter, "frameCoordinator", coordinator);
        set(adapter, "funnel", funnel);
        set(adapter, "copyReadSide", refresh);
        adapter.atlasTexture = mirror;

        Method capture = VulkanBackendAdapter.class.getDeclaredMethod("facet$captureDeferredLane1",
                int.class, float[].class, float[].class, double.class, double.class, double.class);
        capture.setAccessible(true);
        Object captured;
        try {
            captured = capture.invoke(adapter, 0, new float[16], new float[16], 0.0, 0.0, 0.0);
        } catch (InvocationTargetException failure) {
            throw new AssertionError("the layer read the packet its own refresh handed in", failure.getCause());
        }
        assertEquals(false, captured, "the caller draws the layer itself");
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }
}
