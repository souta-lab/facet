package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Deferred destroys are handed over by the client thread and by the full-frame worker, and one of them runs them. */
@Timeout(60)
class RetiredCleanupTwoThreadsTest {
    private VulkanContext context;
    private volatile long submitted = 5L;
    private volatile long completed = 5L;

    @BeforeEach
    void connect() throws Exception {
        this.context = TestInstances.allocate(VulkanContext.class);
        set("retiredCleanups", new ArrayList<>());
        set("submitSequenceSource", (LongSupplier) () -> this.submitted);
        set("completedSequenceSource", (LongSupplier) () -> this.completed);
        set("retiredCleanupLogs", 8);
    }

    @Test
    void aDestroyWaitsForTheQueuedFrameThatMayNameTheResource() {
        AtomicInteger destroyed = new AtomicInteger();
        long frame = QueuedFrameHolds.open();
        try {
            this.context.facet$retireCleanup("test", destroyed::incrementAndGet);
            this.submitted = 7L;
            this.completed = 7L;
            this.context.facet$runRetiredCleanups();
            assertEquals(0, destroyed.get(), "the queued frame is not even recorded");
        } finally {
            QueuedFrameHolds.close(frame);
        }
        this.context.facet$runRetiredCleanups();
        assertEquals(0, destroyed.get(), "it is submitted as number 8");
        this.completed = 8L;
        this.context.facet$runRetiredCleanups();
        assertEquals(1, destroyed.get());
    }

    @Test
    void everyDestroyRunsOnceWhenTwoThreadsHandThemOver() throws Exception {
        this.completed = 6L;
        int each = 100_000;
        AtomicInteger[] runs = new AtomicInteger[2 * each];
        for (int i = 0; i < runs.length; i++) {
            runs[i] = new AtomicInteger();
        }
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CyclicBarrier start = new CyclicBarrier(2);
        Thread worker = new Thread(() -> handOver(runs, 0, each, start, failure));
        worker.start();
        handOver(runs, each, 2 * each, start, failure);
        worker.join();
        this.context.facet$runRetiredCleanups();

        assertNull(failure.get());
        int wrong = 0;
        for (AtomicInteger run : runs) {
            wrong += run.get() == 1 ? 0 : 1;
        }
        assertEquals(0, wrong, "a destroy lost leaks, a destroy run twice crashes the driver");
    }

    private void handOver(AtomicInteger[] runs, int from, int to, CyclicBarrier start,
            AtomicReference<Throwable> failure) {
        try {
            start.await();
            for (int i = from; i < to; i++) {
                this.context.facet$retireCleanup("test", runs[i]::incrementAndGet);
                if (from != 0 && i % 16 == 0) {
                    this.context.facet$runRetiredCleanups();
                }
            }
        } catch (Throwable error) {
            failure.compareAndSet(null, error);
        }
    }

    private void set(String name, Object value) throws Exception {
        Field field = VulkanContext.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(this.context, value);
    }
}
