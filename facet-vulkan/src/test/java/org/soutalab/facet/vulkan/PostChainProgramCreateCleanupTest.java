package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Execution contract for the shared Vulkan factory's partial-create and success
 * paths: a failed create propagates instead of handing back a half-built
 * pipeline, {@code destroyIdle} (the cleanup the constructor's catch runs)
 * zeroes every handle it owns and is idempotent, and the result check the
 * create path gates on throws with the operation named.
 * <p>
 * The device-bound seats themselves - destroying the two shader modules in
 * the constructor's {@code finally}, and the {@code vkDestroy*} calls
 * {@code destroyIdle} issues for non-zero handles - need a live device and
 * are structural, documented here per AGENTS.md; everything reachable
 * without one (failure propagation, handle zeroing, retirement, the result
 * gate) is executed below.
 */
class PostChainProgramCreateCleanupTest {

    private static Object field(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    void failedCreatePropagatesInsteadOfReturningAHalfBuiltPipeline() throws Exception {
        // A context with no device: pipeline-layout creation fails inside the
        // constructor's try, so the catch's destroyIdle runs and the failure
        // must reach the caller rather than a pipeline with zero handles.
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        assertThrows(RuntimeException.class, () -> new FullscreenPassPipeline(
                        context, new byte[4], new byte[4], 0, 0, false, false,
                        0, 0, null, false, false, 0, 0),
                "a failed graphics create must not be swallowed");
    }

    @Test
    void destroyIdleZeroesEveryHandleAndMarksRetired() throws Exception {
        FullscreenPassPipeline pipeline = TestInstances.allocate(FullscreenPassPipeline.class);
        pipeline.destroyIdle();
        assertEquals(0L, field(pipeline, "pool"));
        assertEquals(0L, field(pipeline, "pipeline"));
        assertEquals(0L, field(pipeline, "layout"));
        assertEquals(0L, field(pipeline, "setLayout"));
        assertEquals(Boolean.TRUE, field(pipeline, "retired"),
                "destroyIdle retires the pipeline so delete() cannot re-queue it");
        // The constructor catch and the retire queue can both reach
        // destroyIdle for the same partial create; the second run is a no-op.
        pipeline.destroyIdle();
        assertEquals(0L, field(pipeline, "pipeline"));
        assertEquals(Boolean.TRUE, field(pipeline, "retired"));
    }

    @Test
    void resultCheckPassesSuccessAndThrowsNamingTheOperation() throws Exception {
        Method check = FullscreenPassPipeline.class.getDeclaredMethod(
                "check", int.class, String.class);
        check.setAccessible(true);
        check.invoke(null, 0, "graphics pipeline");
        InvocationTargetException failure = assertThrows(InvocationTargetException.class,
                () -> check.invoke(null, -3, "graphics pipeline"));
        assertTrue(failure.getCause() instanceof IllegalStateException);
        assertTrue(failure.getCause().getMessage().contains("graphics pipeline"),
                "the failure names the operation that failed");
        assertTrue(failure.getCause().getMessage().contains("-3"),
                "the failure carries the VkResult");
    }

    @Test
    void descriptorSetWithoutALayoutIsZeroNotACrash() throws Exception {
        // The sampler-less post-chain form has no set layout; asking it for a
        // descriptor set is the documented zero, not an allocation attempt.
        FullscreenPassPipeline pipeline = TestInstances.allocate(FullscreenPassPipeline.class);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            assertEquals(0L, pipeline.descriptorSet(stack, new FullscreenPassPipeline.Image[0],
                    0L, 0L, 0));
        }
    }

    @Test
    void deleteAfterRetirementIsANoOp() throws Exception {
        FullscreenPassPipeline pipeline = TestInstances.allocate(FullscreenPassPipeline.class);
        pipeline.destroyIdle();
        // Already retired: delete must not queue a second cleanup (it would
        // dereference the context/device this instance never had).
        pipeline.delete();
        assertEquals(Boolean.TRUE, field(pipeline, "retired"));
    }
}
