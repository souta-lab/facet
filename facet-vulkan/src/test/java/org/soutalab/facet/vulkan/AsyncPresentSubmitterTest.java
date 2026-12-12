package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.hal.PresentEngine;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncPresentSubmitterTest {

    private static PresentEngine.BorrowedImage dummyBorrow() {
        try {
            return TestInstances.allocate(PresentEngine.BorrowedImage.class);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void executesJobsInStrictFifoOrderAndAwaitIdleDrains() {
        List<String> events = new CopyOnWriteArrayList<>();
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    events.add("submit:" + batch + ":" + entries.size());
                    return null;
                },
                (borrowed, renderFinished) -> {
                    events.add("present:" + renderFinished);
                    return VK_SUCCESS;
                },
                (batch, entries) -> events.add("fail:" + batch),
                borrowed -> null);
        try {
            for (int i = 1; i <= 5; i++) {
                ArrayList<String> entries = submitter.borrowEntriesList();
                entries.add("cmd" + i);
                submitter.enqueue("b" + i, entries, 100L, dummyBorrow(), i);
            }
            submitter.awaitIdle();
            assertEquals(10, events.size());
            for (int i = 1; i <= 5; i++) {
                assertEquals("submit:b" + i + ":1", events.get((i - 1) * 2));
                assertEquals("present:" + i, events.get((i - 1) * 2 + 1));
            }
            assertEquals(5L, submitter.asyncEnqueues());
            assertEquals(5L, submitter.workerCompleted());
            assertTrue(submitter.drainVerdicts().isEmpty());
        } finally {
            submitter.close();
        }
    }

    @Test
    void recordsNonSuccessPresentVerdictsWithSwapchainGenerationTag() {
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> null,
                (borrowed, renderFinished) -> renderFinished == 1L ? VK_SUBOPTIMAL_KHR : VK_ERROR_OUT_OF_DATE_KHR,
                (batch, entries) -> {},
                borrowed -> null);
        try {
            ArrayList<String> e1 = submitter.borrowEntriesList();
            submitter.enqueue("b1", e1, 0xAAAAL, dummyBorrow(), 1L);
            ArrayList<String> e2 = submitter.borrowEntriesList();
            submitter.enqueue("b2", e2, 0xBBBBL, dummyBorrow(), 2L);
            submitter.awaitIdle();

            List<AsyncPresentSubmitter.Verdict> verdicts = submitter.drainVerdicts();
            assertEquals(2, verdicts.size());
            assertEquals(0xAAAAL, verdicts.get(0).swapchainHandle);
            assertEquals(VK_SUBOPTIMAL_KHR, verdicts.get(0).presentResult);
            assertEquals(1L, verdicts.get(0).renderFinishedSemaphore);
            assertEquals(0xBBBBL, verdicts.get(1).swapchainHandle);
            assertEquals(VK_ERROR_OUT_OF_DATE_KHR, verdicts.get(1).presentResult);
            assertEquals(2L, verdicts.get(1).renderFinishedSemaphore);
            assertTrue(submitter.drainVerdicts().isEmpty());
        } finally {
            submitter.close();
        }
    }

    @Test
    void submitFailureAbandonsBorrowSkipsPresentAndReportsVerdict() {
        AtomicInteger presentCalls = new AtomicInteger();
        AtomicInteger failCallbacks = new AtomicInteger();
        AtomicInteger abandonCallbacks = new AtomicInteger();
        RuntimeException boom = new RuntimeException("simulated submit error");
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> boom,
                (borrowed, renderFinished) -> {
                    presentCalls.incrementAndGet();
                    return VK_SUCCESS;
                },
                (batch, entries) -> failCallbacks.incrementAndGet(),
                borrowed -> {
                    abandonCallbacks.incrementAndGet();
                    return null;
                });
        try {
            ArrayList<String> entries = submitter.borrowEntriesList();
            submitter.enqueue("b1", entries, 0x1234L, dummyBorrow(), 99L);
            submitter.awaitIdle();

            assertEquals(0, presentCalls.get());
            assertEquals(1, failCallbacks.get());
            assertEquals(1, abandonCallbacks.get());
            List<AsyncPresentSubmitter.Verdict> verdicts = submitter.drainVerdicts();
            assertEquals(1, verdicts.size());
            assertNotNull(verdicts.get(0).submitFailure);
            assertEquals(boom, verdicts.get(0).submitFailure);
        } finally {
            submitter.close();
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void dropsJobWhoseBorrowGenerationRetiredWhileQueued() throws Exception {
        // Item 23: a job enqueued against one swapchain generation must not be submitted
        // after a recreation retired that generation while the job sat in the queue -
        // that cross-generation submit is the resize freeze's device-lost shape.
        PresentEngine engine = new PresentEngine(null, null);
        engine.adoptSwapchain(0x7777L, new long[] { 11L }, new long[] { 12L }, 37);
        PresentEngine.BorrowedImage borrow = TestInstances.allocate(PresentEngine.BorrowedImage.class);
        setField(borrow, "owner", engine);
        setField(borrow, "image", 11L);
        setField(borrow, "view", 12L);
        setField(borrow, "generation", engine.generation());
        setField(borrow, "valid", true);
        assertTrue(borrow.isValid());

        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        List<String> submitted = new CopyOnWriteArrayList<>();
        AtomicInteger presentCalls = new AtomicInteger();
        AtomicInteger abandonCallbacks = new AtomicInteger();
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    submitted.add(batch);
                    if ("wedge".equals(batch)) {
                        entered.countDown();
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return null;
                },
                (borrowed, renderFinished) -> {
                    presentCalls.incrementAndGet();
                    return VK_SUCCESS;
                },
                (batch, entries) -> {},
                borrowed -> {
                    abandonCallbacks.incrementAndGet();
                    return null;
                });
        try {
            submitter.enqueue("wedge", submitter.borrowEntriesList(), 0x7777L, null, 1L);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            submitter.enqueue("stale", submitter.borrowEntriesList(), 0x7777L, borrow, 2L);
            // The recreation lands while "stale" is still queued behind the wedge.
            engine.retireSwapchain();
            assertTrue(borrow.isGenerationRetired());
            release.countDown();
            submitter.awaitIdle();

            assertEquals(List.of("wedge"), submitted);
            assertEquals(0, presentCalls.get());
            assertEquals(1, abandonCallbacks.get());
            assertEquals(1L, submitter.staleDropped());
            List<AsyncPresentSubmitter.Verdict> verdicts = submitter.drainVerdicts();
            assertEquals(1, verdicts.size());
            assertEquals(0x7777L, verdicts.get(0).swapchainHandle);
            assertEquals(VK_ERROR_OUT_OF_DATE_KHR, verdicts.get(0).presentResult);
            assertEquals(2L, verdicts.get(0).renderFinishedSemaphore);
            assertEquals(null, verdicts.get(0).submitFailure);
        } finally {
            release.countDown();
            submitter.close();
        }
    }

    @Test
    void awaitIdleBlocksUntilInFlightWorkerFinishes() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger finished = new AtomicInteger();
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    entered.countDown();
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    finished.incrementAndGet();
                    return null;
                },
                (borrowed, renderFinished) -> VK_SUCCESS,
                (batch, entries) -> {},
                borrowed -> null);
        try {
            submitter.enqueue("b1", submitter.borrowEntriesList(), 1L, dummyBorrow(), 1L);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            assertEquals(0, finished.get());
            Thread releaser = new Thread(() -> {
                try {
                    Thread.sleep(30);
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                }
                release.countDown();
            });
            releaser.start();
            submitter.awaitIdle();
            assertEquals(1, finished.get());
            releaser.join(2000);
        } finally {
            submitter.close();
        }
    }

    @Test
    void awaitIdleReleasesWithStallReportWhenWorkerWedges() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    entered.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                },
                (borrowed, renderFinished) -> VK_SUCCESS,
                (batch, entries) -> {},
                borrowed -> null);
        try {
            submitter.setWaitBoundMillis(200L);
            submitter.enqueue("b1", submitter.borrowEntriesList(), 1L, dummyBorrow(), 1L);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            long started = System.nanoTime();
            submitter.awaitIdle();
            long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(waitedMillis < 5_000L,
                    "awaitIdle must release at the stall bound, waited " + waitedMillis + " ms");
            assertEquals(1L, submitter.stalls());
            release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (submitter.workerCompleted() < 1L && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1L, submitter.workerCompleted());
        } finally {
            release.countDown();
            submitter.close();
        }
    }

    @Test
    void enqueueThrowsWithStallReportWhenBackpressureWedges() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    entered.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                },
                (borrowed, renderFinished) -> VK_SUCCESS,
                (batch, entries) -> {},
                borrowed -> null);
        try {
            submitter.setWaitBoundMillis(200L);
            // Fill every in-flight slot (MAX_IN_FLIGHT = 3); the worker wedges inside the
            // first job's submit, so no slot ever frees for the fourth enqueue.
            for (int i = 1; i <= 3; i++) {
                submitter.enqueue("b" + i, submitter.borrowEntriesList(), 1L, dummyBorrow(), i);
            }
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> submitter.enqueue("b4", submitter.borrowEntriesList(), 1L, dummyBorrow(), 4L));
            assertTrue(thrown.getMessage().contains("stall"), thrown.getMessage());
            assertEquals(3L, submitter.asyncEnqueues());
            assertTrue(submitter.stalls() >= 1L);
            release.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (submitter.workerCompleted() < 3L && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(3L, submitter.workerCompleted());
        } finally {
            release.countDown();
            submitter.close();
        }
    }

    @Test
    void slowWaitIsNamedWhileStillWaiting() {
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    try {
                        Thread.sleep(600);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                },
                (borrowed, renderFinished) -> VK_SUCCESS,
                (batch, entries) -> {},
                borrowed -> null);
        try {
            submitter.setWaitBoundMillis(10_000L);
            submitter.enqueue("b1", submitter.borrowEntriesList(), 1L, dummyBorrow(), 1L);
            submitter.awaitIdle();
            assertEquals(1L, submitter.workerCompleted());
            assertTrue(submitter.slowWaits() >= 1L,
                    "a 600 ms wait must be named once past the 200 ms slow threshold");
            assertEquals(0L, submitter.stalls());
        } finally {
            submitter.close();
        }
    }

    @Test
    void waitsFailFastAfterDeviceLostVerdict() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        // Gate b1's present so its device-lost verdict cannot latch until b2 has
        // been enqueued. Without this gate the worker can latch the verdict before
        // the main thread enqueues b2, and b2's enqueue then correctly fails fast
        // (the very behaviour asserted below for b3) — a test-side race.
        CountDownLatch b2Enqueued = new CountDownLatch(1);
        AtomicInteger b2Finished = new AtomicInteger();
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    if ("b2".equals(batch)) {
                        try {
                            release.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        b2Finished.incrementAndGet();
                    }
                    return null;
                },
                (borrowed, renderFinished) -> {
                    if (renderFinished == 1L) {
                        try {
                            b2Enqueued.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    return VK_ERROR_DEVICE_LOST;
                },
                (batch, entries) -> {},
                borrowed -> null);
        try {
            submitter.setWaitBoundMillis(10_000L);
            submitter.enqueue("b1", submitter.borrowEntriesList(), 1L, dummyBorrow(), 1L);
            submitter.enqueue("b2", submitter.borrowEntriesList(), 1L, null, 2L);
            b2Enqueued.countDown();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (submitter.workerCompleted() < 1L && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1L, submitter.workerCompleted());
            // b1's verdict latched the device loss. awaitIdle must fail fast even though
            // b2 is still in flight, and a fresh enqueue must refuse immediately.
            long started = System.nanoTime();
            submitter.awaitIdle();
            long awaitMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            assertTrue(awaitMillis < 2_000L,
                    "awaitIdle must fail fast after device loss, waited " + awaitMillis + " ms");
            assertEquals(0, b2Finished.get());
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                    () -> submitter.enqueue("b3", submitter.borrowEntriesList(), 1L, dummyBorrow(), 3L));
            assertTrue(thrown.getMessage().contains("device-lost"), thrown.getMessage());
        } finally {
            b2Enqueued.countDown();
            release.countDown();
            submitter.close();
        }
    }

    @Test
    void composedPresentRunsBatchThenBlitSubmitThenPresentInOrder() {
        List<String> events = new ArrayList<>();
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> {
                    events.add("batch:" + batch);
                    return null;
                },
                (borrowed, renderFinished) -> {
                    events.add("direct-present");
                    return VK_SUCCESS;
                },
                (batch, entries) -> events.add("batch-fail"),
                borrowed -> null,
                new AsyncPresentSubmitter.ComposedPresentOps() {
                    @Override
                    public Throwable submit(long cmd, long acquire, long rf, long fence) {
                        events.add("composed-submit:" + cmd + ":" + acquire + ":" + rf + ":" + fence);
                        return null;
                    }

                    @Override
                    public int present(long swapchain, int imageIndex, long rf) {
                        events.add("composed-present:" + swapchain + ":" + imageIndex + ":" + rf);
                        return VK_SUCCESS;
                    }
                });
        try {
            ArrayList<String> entries = submitter.borrowEntriesList();
            entries.add("e1");
            submitter.enqueueComposed("frame1", entries, 100L, 200L, 2, 300L, 400L, 500L,
                    () -> events.add("post-hook"));
            // Second composed present with no pending deferred batch skips submitFn cleanly.
            submitter.enqueueComposed(null, null, 100L, 201L, 3, 301L, 401L, 501L, null);
            submitter.awaitIdle();
            assertEquals(List.of(
                    "batch:frame1",
                    "post-hook",
                    "composed-submit:200:300:400:500",
                    "composed-present:100:2:400",
                    "composed-submit:201:301:401:501",
                    "composed-present:100:3:401"), events);
            assertTrue(submitter.drainVerdicts().isEmpty());
        } finally {
            submitter.close();
        }
    }

    @Test
    void composedPresentSubmitFailureRecordsVerdictAndSkipsPresent() {
        AtomicInteger presents = new AtomicInteger();
        RuntimeException boom = new RuntimeException("blit submit failed");
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> null,
                (borrowed, renderFinished) -> VK_SUCCESS,
                (batch, entries) -> {},
                borrowed -> null,
                new AsyncPresentSubmitter.ComposedPresentOps() {
                    @Override
                    public Throwable submit(long cmd, long acquire, long rf, long fence) {
                        return boom;
                    }

                    @Override
                    public int present(long swapchain, int imageIndex, long rf) {
                        presents.incrementAndGet();
                        return VK_SUCCESS;
                    }
                });
        try {
            submitter.enqueueComposed(null, null, 77L, 88L, 1, 99L, 111L, 222L, null);
            submitter.awaitIdle();
            assertEquals(0, presents.get());
            List<AsyncPresentSubmitter.Verdict> verdicts = submitter.drainVerdicts();
            assertEquals(1, verdicts.size());
            assertEquals(77L, verdicts.get(0).swapchainHandle);
            assertEquals(111L, verdicts.get(0).renderFinishedSemaphore);
            assertEquals(boom, verdicts.get(0).submitFailure);
        } finally {
            submitter.close();
        }
    }

    @Test
    void composedPresentOutOfDateRecordsVerdict() {
        AsyncPresentSubmitter<String, String> submitter = new AsyncPresentSubmitter<>(
                (batch, entries) -> null,
                (borrowed, renderFinished) -> VK_SUCCESS,
                (batch, entries) -> {},
                borrowed -> null,
                new AsyncPresentSubmitter.ComposedPresentOps() {
                    @Override
                    public Throwable submit(long cmd, long acquire, long rf, long fence) {
                        return null;
                    }

                    @Override
                    public int present(long swapchain, int imageIndex, long rf) {
                        return VK_ERROR_OUT_OF_DATE_KHR;
                    }
                });
        try {
            submitter.enqueueComposed(null, null, 55L, 66L, 0, 77L, 88L, 99L, null);
            submitter.awaitIdle();
            List<AsyncPresentSubmitter.Verdict> verdicts = submitter.drainVerdicts();
            assertEquals(1, verdicts.size());
            assertEquals(55L, verdicts.get(0).swapchainHandle);
            assertEquals(88L, verdicts.get(0).renderFinishedSemaphore);
            assertEquals(VK_ERROR_OUT_OF_DATE_KHR, verdicts.get(0).presentResult);
            assertEquals(null, verdicts.get(0).submitFailure);
        } finally {
            submitter.close();
        }
    }
}
