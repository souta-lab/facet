package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

final class FullFrameRenderThreadTest {

    @Test
    void executesPacketsInStrictFifoOrderOnWorkerThread() {
        FullFrameRenderThread thread = new FullFrameRenderThread();
        List<Long> executed = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Thread> workerThreadRef = new AtomicReference<>();
        try {
            for (long frame = 1; frame <= 12; frame++) {
                int slot = (int) (frame % FrameSubmissionScheduler.FRAME_SLOTS);
                FullFrameRenderThread.DeferredFramePacket packet =
                        new FullFrameRenderThread.DeferredFramePacket(frame, slot, p -> {
                            workerThreadRef.set(Thread.currentThread());
                            executed.add(p.frameId);
                        });
                packet.addOp(new FullFrameRenderThread.Op(FullFrameRenderThread.OP_FINISH_AND_PRESENT));
                thread.submit(packet);
            }
            thread.awaitIdle();
            assertEquals(12, executed.size());
            for (int i = 0; i < 12; i++) {
                assertEquals(i + 1L, executed.get(i).longValue());
            }
            assertNotEquals(Thread.currentThread(), workerThreadRef.get());
            assertTrue(thread.isIdle());
            assertEquals(12L, thread.packetsSubmitted);
            assertEquals(12L, thread.packetsExecuted);
        } finally {
            thread.close();
        }
    }

    @Test
    void releasesSlotOwnershipAfterPacketCompletion() throws Exception {
        FullFrameRenderThread thread = new FullFrameRenderThread();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try {
            FullFrameRenderThread.DeferredFramePacket packet =
                    new FullFrameRenderThread.DeferredFramePacket(1L, 0, p -> {
                        entered.countDown();
                        try {
                            release.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    });
            thread.submit(packet);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            assertTrue(thread.isSlotOwnedByWorker(0));
            assertFalse(thread.isSlotOwnedByWorker(1));
            release.countDown();
            thread.awaitSlotAvailable(0);
            assertFalse(thread.isSlotOwnedByWorker(0));
            thread.awaitIdle();
        } finally {
            release.countDown();
            thread.close();
        }
    }

    @Test
    void propagatesWorkerFailureOnAwaitIdle() {
        FullFrameRenderThread thread = new FullFrameRenderThread();
        try {
            FullFrameRenderThread.DeferredFramePacket packet =
                    new FullFrameRenderThread.DeferredFramePacket(1L, 0, p -> {
                        throw new IllegalStateException("synthetic worker failure");
                    });
            thread.submit(packet);
            IllegalStateException ex = assertThrows(IllegalStateException.class, thread::awaitIdle);
            assertTrue(ex.getMessage().contains("synthetic worker failure"));
            assertTrue(thread.isIdle());
        } finally {
            thread.close();
        }
    }

    @Test
    void clearStateSnapshotIsolatesWorkerReplayFromMainThread() {
        FramebufferClearState main = FramebufferClearState.current();
        main.clearColor(0.25f, 0.5f, 0.75f, 1.0f);
        main.clearDepth(0.8);
        main.issue(0x4100, 0, true);
        assertTrue(main.hasPending());

        FramebufferClearState snapshot = main.snapshotAndConsumePending();
        assertFalse(main.hasPending());
        assertTrue(snapshot.hasPending());
        assertEquals(0x4100, snapshot.pendingMask());

        // Main thread mutates clear color for Frame N+1
        main.clearColor(1.0f, 0.0f, 0.0f, 1.0f);
        main.issue(0x4000, 0, true);

        // Worker replay sees Frame N's snapshotted values, never Frame N+1's
        FramebufferClearState.installReplayOverride(snapshot);
        try {
            FramebufferClearState active = FramebufferClearState.current();
            float[] rgba = new float[4];
            double depth = active.mainClearValues(rgba);
            assertEquals(0.25f, rgba[0], 1e-6f);
            assertEquals(0.5f, rgba[1], 1e-6f);
            assertEquals(0.75f, rgba[2], 1e-6f);
            assertEquals(0.8, depth, 1e-6);
            assertEquals(0x4100, active.consumePending());
        } finally {
            FramebufferClearState.clearReplayOverride();
        }

        // Main thread's Frame N+1 pending clear is completely untouched
        assertTrue(main.hasPending());
        assertEquals(0x4000, main.consumePending());
    }

    @Test
    void aFailureIsWrittenDownEvenWhenNobodyRethrowsIt() {
        FullFrameRenderThread thread = new FullFrameRenderThread();
        java.io.PrintStream before = System.err;
        java.io.ByteArrayOutputStream written = new java.io.ByteArrayOutputStream();
        System.setErr(new java.io.PrintStream(written, true));
        try {
            for (long frame = 1; frame <= 5; frame++) {
                thread.submit(new FullFrameRenderThread.DeferredFramePacket(frame, 1, p -> {
                    throw new IllegalStateException("broken frame " + p.frameId);
                }));
            }
            assertThrows(IllegalStateException.class, thread::awaitIdle);
        } finally {
            System.setErr(before);
            thread.close();
        }
        String text = written.toString();
        assertTrue(text.contains("FACET_FRAME_WORKER_FAILED frame=1 slot=1"), text);
        assertTrue(text.contains("broken frame 1"), text);
        assertEquals(3, text.split("FACET_FRAME_WORKER_FAILED", -1).length - 1, "a repeating failure must not flood the log");
    }
}
