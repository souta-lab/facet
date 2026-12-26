package org.soutalab.facet.vulkan;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.vulkan.batch.BatchPlanExecutor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A recording's merged draws are written to its slot's indirect buffer and named by position, so the positions one
 * segment used must stay untouched until the slot opens again. The game thread advances the frame id at the world
 * snapshot while the frame worker still records the frame before, which used to restart the positions there: the
 * next segment then overwrote the first merged draws of the frame, the sky's.
 */
class BatchIndirectRestartContractTest {

    private static final int COMMANDS = 16;

    private ByteBuffer commands;
    private Lane2ImmediateRecorder recorder;
    private FrameCoordinator frame;
    private BatchPlanExecutor.DrawSink sink;

    @BeforeEach
    void wireRecorder() throws ReflectiveOperationException {
        this.commands = MemoryUtil.memCalloc(COMMANDS * Lane2ImmediateRecorder.BATCH_MDI_CMD_BYTES);
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        set(context, "multiDrawIndirectSupported", true);
        set(context, "drawIndirectFirstInstanceSupported", true);
        VulkanHostBuffer buffer = TestInstances.allocate(VulkanHostBuffer.class);
        set(buffer, "handle", 1L);
        set(buffer, "mapped", MemoryUtil.memAddress(this.commands));
        set(buffer, "size", (long) this.commands.capacity());
        this.frame = TestInstances.allocate(FrameCoordinator.class);
        this.recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        set(this.recorder, "context", context);
        set(this.recorder, "frame", this.frame);
        set(this.recorder, "batchIndirectBuffers", new VulkanHostBuffer[] {buffer, buffer, buffer});
        set(this.recorder, "batchIndirectCursors", new int[3]);
        Class<?> sinkType = nested("BatchDrawSink");
        Constructor<?> constructor = sinkType.getDeclaredConstructor(Lane2ImmediateRecorder.class);
        constructor.setAccessible(true);
        this.sink = (BatchPlanExecutor.DrawSink) constructor.newInstance(this.recorder);
    }

    @AfterEach
    void freeCommands() {
        MemoryUtil.memFree(this.commands);
    }

    @Test
    void theNextFrameStartingDoesNotOverwriteThisRecordingsMergedDraws() throws ReflectiveOperationException {
        this.recorder.facet$beginBatchIndirectSlot(0);
        segment(101, 102);
        this.frame.advanceFrameIdAtSnapshot();
        segment(103, 104);

        assertEquals(101, firstIndexAt(0));
        assertEquals(102, firstIndexAt(1));
        assertEquals(103, firstIndexAt(2));
        assertEquals(104, firstIndexAt(3));
    }

    @Test
    void aSlotOpenedAgainStartsOver() throws ReflectiveOperationException {
        this.recorder.facet$beginBatchIndirectSlot(0);
        segment(101, 102);
        this.recorder.facet$beginBatchIndirectSlot(0);
        segment(201, 202);

        assertEquals(201, firstIndexAt(0));
        assertEquals(202, firstIndexAt(1));
        assertEquals(0, firstIndexAt(2));
    }

    @Test
    void theCoordinatorStartsTheSlotOverWhereItOpensTheRecording() throws Exception {
        String source = Files.readString(Path.of("src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java"));
        int restart = source.indexOf("this.funnel.facet$beginBatchIndirectSlot(this.frameSlot);");
        int slotWait = source.indexOf("if (!waitForSlot(this.frameSlot))");
        assertTrue(slotWait >= 0 && restart > slotWait);
        assertTrue(source.indexOf("vkResetCommandBuffer(this.commandBuffer, 0)", restart) > restart);
    }

    /** One segment of merged draws through the production sink, up to the command that would name them. */
    private void segment(int... firstIndices) throws ReflectiveOperationException {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            method("reset", MemoryStack.class).invoke(this.sink, stack);
            set(this.sink, "twin", TestInstances.allocate(nested("BatchTwinBinding")));
            for (int firstIndex : firstIndices) {
                assertTrue(this.sink.drawIndexed(6, 1, firstIndex, 0, 0));
            }
            // The run's own command needs a device; its arguments are already in the buffer.
            set(this.sink, "runCount", 0);
            method("finish").invoke(this.sink);
        }
    }

    private int firstIndexAt(int command) {
        return this.commands.getInt(command * Lane2ImmediateRecorder.BATCH_MDI_CMD_BYTES + 8);
    }

    private java.lang.reflect.Method method(String name, Class<?>... parameters) throws ReflectiveOperationException {
        java.lang.reflect.Method method = this.sink.getClass().getDeclaredMethod(name, parameters);
        method.setAccessible(true);
        return method;
    }

    private static Class<?> nested(String name) throws ClassNotFoundException {
        return Class.forName(Lane2ImmediateRecorder.class.getName() + "$" + name);
    }

    private static void set(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
