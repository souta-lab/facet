package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

/**
 * The full-frame worker records and queues texture patches while the client thread records and
 * queues uploads of its own. Both used one command pool, which Vulkan allows only one thread at a
 * time, and one unlocked list of queued submissions; the driver then crashed at some later, unrelated
 * call. Runs both threads against a real device, and skips where there is none.
 */
class OneShotCommandsTwoThreadsTest {

    private static final int ROUNDS = 4_000;

    @Test
    void twoThreadsMayRecordAndQueueAtOnce() throws Exception {
        VulkanContext context;
        try {
            context = VulkanContext.create("facet-two-thread-commands");
        } catch (RuntimeException | LinkageError unavailable) {
            Assumptions.abort("no Vulkan device: " + unavailable);
            return;
        }
        AtomicReference<Throwable> failure = new AtomicReference<>();
        try {
            CountDownLatch start = new CountDownLatch(1);
            Thread worker = new Thread(() -> run(context, start, failure), "one-shot-worker");
            worker.start();
            start.countDown();
            run(context, start, failure);
            worker.join();
            assertNull(failure.get(), () -> "a thread failed: " + failure.get());
            context.facet$settleDeferredSubmits();
            assertEquals(0, context.facet$pendingBatchedSubmitCount(), "nothing is left queued");
        } finally {
            VulkanRetireQueue.flushFor(context.device().address());
            context.delete();
            // The context saves its pipeline cache under the working directory.
            java.nio.file.Files.deleteIfExists(java.nio.file.Path.of("facet", "pipeline-cache.bin"));
        }
    }

    private static void run(VulkanContext context, CountDownLatch start, AtomicReference<Throwable> failure) {
        try {
            start.await();
            for (int round = 0; round < ROUNDS && failure.get() == null; round++) {
                VkCommandBuffer commands = context.beginCommands();
                try (MemoryStack stack = MemoryStack.stackPush()) {
                    VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
                    barrier.get(0).sType$Default().srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT)
                            .dstAccessMask(VK10.VK_ACCESS_TRANSFER_READ_BIT);
                    for (int i = 0; i < 16; i++) {
                        VK10.vkCmdPipelineBarrier(commands, VK10.VK_PIPELINE_STAGE_TRANSFER_BIT,
                                VK10.VK_PIPELINE_STAGE_TRANSFER_BIT, 0, barrier, null, null);
                    }
                }
                context.facet$submitDeferred(commands, 0L);
                if ((round & 7) == 7) {
                    context.facet$flushBatchedSubmits();
                    context.facet$pollDeferredSubmits();
                }
            }
        } catch (Throwable error) {
            failure.compareAndSet(null, error);
        }
    }
}
