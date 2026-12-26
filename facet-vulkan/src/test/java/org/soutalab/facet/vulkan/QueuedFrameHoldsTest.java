package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The game deletes textures while an earlier frame still waits for the full-frame worker. That frame has no submission
 * yet, so counting submissions alone let the texture be destroyed before the frame that samples it was even recorded.
 */
@Timeout(20)
class QueuedFrameHoldsTest {
    private static final long DEVICE = 0x51DEL;

    private final FullFrameRenderThread worker = new FullFrameRenderThread();
    private final CountDownLatch recordFrame = new CountDownLatch(1);

    @BeforeEach
    void nothingIsQueued() {
        assertFalse(QueuedFrameHolds.anyOpen(), "an earlier test left a frame open");
    }

    @AfterEach
    void stopWorker() {
        this.recordFrame.countDown();
        this.worker.close();
        VulkanRetireQueue.dropFor(DEVICE);
    }

    @Test
    void aTextureOutlivesTheQueuedFrameThatMaySampleIt() throws Exception {
        AtomicBoolean destroyed = new AtomicBoolean();
        queueFrame();

        VulkanRetireQueue.retire(DEVICE, () -> destroyed.set(true));
        assertEquals(0, VulkanRetireQueue.flushFor(DEVICE), "the queued frame may still sample it");
        assertFalse(destroyed.get());

        this.recordFrame.countDown();
        this.worker.awaitIdle();
        assertEquals(1, VulkanRetireQueue.flushFor(DEVICE));
        assertTrue(destroyed.get());
    }

    @Test
    void laterFramesDoNotKeepAnOlderRetirementWaiting() {
        long first = QueuedFrameHolds.open();
        VulkanRetireQueue.retire(DEVICE, () -> { });
        long second = QueuedFrameHolds.open();

        QueuedFrameHolds.close(first);
        int drained = VulkanRetireQueue.flushFor(DEVICE);
        QueuedFrameHolds.close(second);

        assertEquals(1, drained, "the second frame was opened after the texture was gone");
    }

    @Test
    void aFrameFinishedOutOfOrderDoesNotReleaseWhatTheOlderOneNames() {
        long frame = QueuedFrameHolds.open();
        long patches = QueuedFrameHolds.open();
        VulkanRetireQueue.retire(DEVICE, () -> { });

        QueuedFrameHolds.close(patches);
        int early = VulkanRetireQueue.flushFor(DEVICE);
        QueuedFrameHolds.close(frame);

        assertEquals(0, early);
        assertEquals(1, VulkanRetireQueue.flushFor(DEVICE));
    }

    @Test
    void aFrameDroppedWithoutWorkReleasesWhatWaitedForIt() throws Exception {
        FrameCoordinator coordinator = TestInstances.allocate(FrameCoordinator.class);
        Field thread = FrameCoordinator.class.getDeclaredField("fullFrameRenderThread");
        thread.setAccessible(true);
        thread.set(coordinator, this.worker);
        coordinator.activeDeferredPacket = new FullFrameRenderThread.DeferredFramePacket(1L, 0, ignored -> { });
        coordinator.activeDeferredPacket.hold = QueuedFrameHolds.open();
        coordinator.deferredFrameActive = true;

        coordinator.flushDeferredFrameAndAwaitIdle("test");

        assertFalse(QueuedFrameHolds.anyOpen());
    }

    @Test
    void aFailedFrameStillReleasesWhatWaitedForIt() {
        FullFrameRenderThread.DeferredFramePacket packet = new FullFrameRenderThread.DeferredFramePacket(1L, 0,
                ignored -> {
                    throw new IllegalStateException("expected by the test");
                });
        packet.hold = QueuedFrameHolds.open();
        this.worker.submit(packet);
        try {
            this.worker.awaitIdle();
        } catch (IllegalStateException expected) {
            // The worker hands its failure to whoever waits next.
        }

        assertFalse(QueuedFrameHolds.anyOpen());
    }

    private void queueFrame() throws InterruptedException {
        CountDownLatch started = new CountDownLatch(1);
        FullFrameRenderThread.DeferredFramePacket packet = new FullFrameRenderThread.DeferredFramePacket(1L, 0,
                ignored -> {
                    started.countDown();
                    try {
                        this.recordFrame.await();
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
        packet.hold = QueuedFrameHolds.open();
        this.worker.submit(packet);
        assertTrue(started.await(5, TimeUnit.SECONDS));
    }
}
