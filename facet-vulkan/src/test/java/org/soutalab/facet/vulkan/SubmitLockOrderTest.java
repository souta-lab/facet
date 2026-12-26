package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * The terrain frontend takes the context's lock while holding its own. A flush that ran the frontend's Hi-Z reduction
 * under the context's lock took them the other way round, and the game froze while joining a world. Runs the real
 * context against a real device, and skips where there is none.
 */
class SubmitLockOrderTest {

    private VulkanContext context;

    @BeforeEach
    void open() {
        try {
            this.context = VulkanContext.create("facet-submit-lock-order");
        } catch (RuntimeException | LinkageError unavailable) {
            Assumptions.abort("no Vulkan device: " + unavailable);
        }
    }

    @AfterEach
    void close() throws Exception {
        if (this.context != null) {
            VulkanRetireQueue.flushFor(this.context.device().address());
            this.context.delete();
            java.nio.file.Files.deleteIfExists(java.nio.file.Path.of("facet", "pipeline-cache.bin"));
        }
    }

    private void queueOne() {
        VkCommandBuffer commands = this.context.beginCommands();
        this.context.facet$submitDeferred(commands, 0L);
    }

    @Test
    void aReductionMayWaitForAThreadThatWantsTheContext() throws Exception {
        Object frontend = new Object();
        CountDownLatch frontendHeld = new CountDownLatch(1);
        CountDownLatch reducing = new CountDownLatch(1);
        AtomicBoolean reduced = new AtomicBoolean();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        queueOne();
        this.context.facet$afterHiZSeedSubmit(value -> {
            reducing.countDown();
            synchronized (frontend) {
                reduced.set(value > 0L);
            }
        });
        Thread client = daemon("client", failure, () -> {
            synchronized (frontend) {
                frontendHeld.countDown();
                reducing.await();
                synchronized (this.context) {
                    assertFalse(reduced.get(), "the reduction waits for the frontend");
                }
            }
        });
        assertTrue(frontendHeld.await(5, TimeUnit.SECONDS));
        Thread worker = daemon("worker", failure, () -> this.context.facet$flushBatchedSubmits());
        client.join(10_000L);
        worker.join(10_000L);
        if (client.isAlive() || worker.isAlive()) {
            // Both hold a lock for good, so closing the context would hang as well.
            this.context = null;
            fail("the two threads wait for each other");
        }
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
        assertTrue(reduced.get(), "the reduction ran with its batch's timeline value");
    }

    @Test
    void aFlushUnderTheLockLeavesTheReductionForTheNextReader() {
        AtomicBoolean ran = new AtomicBoolean();
        queueOne();
        this.context.facet$afterHiZSeedSubmit(value -> ran.set(!Thread.holdsLock(this.context)));
        synchronized (this.context) {
            this.context.facet$flushBatchedSubmits();
            assertFalse(ran.get(), "not while the caller holds the lock");
        }
        this.context.facet$flushPendingHiZSeed();
        assertTrue(ran.get(), "a reader of the pyramid runs it first, without the lock");
    }

    @Test
    void anotherThreadsRecordingIsAwaitedOnceAndWithoutTheLock() throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicInteger asked = new java.util.concurrent.atomic.AtomicInteger();
        CountDownLatch finished = new CountDownLatch(1);
        CountDownLatch wanted = new CountDownLatch(1);
        daemon("recorder", failure, () -> {
            wanted.await();
            synchronized (this.context) {
                finished.countDown();
            }
        });
        queueOne();
        this.context.facet$submitDeferredExternalBatch(() -> {
            asked.incrementAndGet();
            wanted.countDown();
            try {
                assertTrue(finished.await(10, TimeUnit.SECONDS), "the recording thread needs the lock to finish");
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
            return List.of();
        });
        this.context.facet$flushBatchedSubmits();
        assertTrue(asked.get() == 1, "asked " + asked.get() + " times");
        if (failure.get() != null) {
            throw new AssertionError(failure.get());
        }
    }

    private interface Work {
        void run() throws Exception;
    }

    private static Thread daemon(String name, AtomicReference<Throwable> failure, Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Throwable error) {
                failure.compareAndSet(null, error);
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
        return thread;
    }
}
