package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkDevice;
import org.soutalab.facet.vulkan.hal.SlabAllocator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A mod that draws with its own shader deletes its buffers between two frames. Nothing records then, but the frames
 * already submitted still read them: destroying them at once is VUID-vkDestroyBuffer-buffer-00922.
 * The device here is a shell, so a delete that reaches vkDestroyBuffer fails the test instead of passing quietly.
 */
class BufferDeletedWhileDrawnTest {
    private static final long HANDLE = 0x100DL;

    private final AtomicLong submitted = new AtomicLong(7L);
    private final AtomicLong completed = new AtomicLong(5L);
    private VulkanContext context;

    @BeforeEach
    void betweenTwoFrames() throws Exception {
        this.context = TestInstances.allocate(VulkanContext.class);
        set(this.context, "device", TestInstances.allocate(VkDevice.class));
        set(this.context, "retiredBuffers", new ArrayList<>());
        set(this.context, "retiredSlabBuffers", new ArrayList<>());
        set(this.context, "retiredBufferSites", new ArrayList<>());
        this.context.facet$setRecordingOpenProbe(() -> false);
        this.context.facet$setSequenceSources(this.submitted::get, this.completed::get);
    }

    @Test
    void aSubmittedFrameKeepsWhatItReads() {
        assertTrue(this.context.facet$mayBeInUse());

        this.completed.set(7L);
        assertFalse(this.context.facet$mayBeInUse());

        this.context.facet$setRecordingOpenProbe(() -> true);
        assertTrue(this.context.facet$mayBeInUse());
    }

    @Test
    void aMappedBufferDeletedBetweenFramesWaitsForTheGpu() throws Exception {
        VulkanHostBuffer buffer = TestInstances.allocate(VulkanHostBuffer.class);
        set(buffer, "context", this.context);
        set(buffer, "superseded", new VulkanHostBuffer.SupersededBuffers());
        set(buffer, "handle", HANDLE);
        set(buffer, "allocation", TestInstances.allocate(SlabAllocator.SlabAllocation.class));

        buffer.delete();

        assertWaitsForTheGpu();
        assertEquals(0L, buffer.buffer());
    }

    @Test
    void aUniformBufferDeletedBetweenFramesWaitsForTheGpu() throws Exception {
        VulkanUniformBuffer buffer = TestInstances.allocate(VulkanUniformBuffer.class);
        set(buffer, "context", this.context);
        set(buffer, "buffer", HANDLE);
        set(buffer, "slabAllocation", TestInstances.allocate(SlabAllocator.SlabAllocation.class));

        buffer.delete();

        assertWaitsForTheGpu();
    }

    private void assertWaitsForTheGpu() throws Exception {
        List<?> waiting = (List<?>) field(this.context, "retiredSlabBuffers").get(this.context);
        assertEquals(1, waiting.size());
        VulkanContext.RetiredSlabBuffer entry = (VulkanContext.RetiredSlabBuffer) waiting.get(0);
        assertEquals(HANDLE, entry.handle);
        assertEquals(7L, entry.sequence, "it has to outlive the newest submitted frame");
    }

    private static void set(Object target, String name, Object value) throws Exception {
        field(target, name).set(target, value);
    }

    private static Field field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
