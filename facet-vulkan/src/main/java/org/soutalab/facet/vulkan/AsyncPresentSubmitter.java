package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.hal.PresentEngine;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
import static org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR;
import static org.lwjgl.vulkan.KHRSurface.VK_ERROR_SURFACE_LOST_KHR;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;

/**
 * Single-threaded FIFO worker that executes direct-present {@code vkQueueSubmit} and
 * {@code vkQueuePresentKHR} off the render thread, decoupling the render thread from
 * driver-specific kernel CS ioctl and WSI present IPC latency.
 * <p>
 * Ordering and thread-safety invariants:
 * <ul>
 *   <li>Jobs are executed strictly in FIFO submission order on a single daemon thread, so
 *       timeline semaphore signals, command buffer queue order, and presentation order are
 *       identical to synchronous submission.</li>
 *   <li>Every synchronous {@code VkQueue} / {@code VkDevice} / swapchain-lifecycle caller
 *       drains {@link #awaitIdle()} first, guaranteeing exclusive {@code VkQueue} ownership
 *       (zero {@code VUID-vkQueueSubmit-queue-00063} / {@code VUID-vkQueuePresentKHR-queue-00063}).</li>
 *   <li>Every non-success present verdict carries the {@code swapchainHandle} it was issued
 *       against; verdicts from an already-retired swapchain generation are discarded cleanly.</li>
 *   <li>A job whose borrowed image's generation was retired while the job sat in the queue
 *       (a swapchain / frame-target recreation landed between enqueue and execution) is never
 *       submitted: submitting it would hand the GPU command buffers recorded against images
 *       the recreation already destroyed - the resize-crossing submit behind the 2026-12-07
 *       device loss (item 23). The job is dropped with a {@code VK_ERROR_OUT_OF_DATE_KHR}
 *       verdict against its own swapchain handle, which the consumer discards when the
 *       generation has already moved on, and the borrow is abandoned through the caller's
 *       abandon hook. The recreation side of the same fence is {@code settleGpu}, which
 *       drains this queue before it lets a teardown destroy the old generation.</li>
 *   <li>Client-side waits are bounded ({@link #WAIT_BOUND_MILLIS}): a worker that stops
 *       draining releases {@link #enqueue} with an exception and {@link #awaitIdle} with a
 *       logged {@code FACET_PRESENT_STALL} instead of freezing the caller silently. Waits
 *       carry a token and are named while they run ({@code FACET_PRESENT_WAIT_SLOW}), and
 *       once a {@code VK_ERROR_DEVICE_LOST} verdict is recorded the waits fail fast - the
 *       0.3 presenter join's discipline ({@code celtium$awaitPresenter}: first device loss
 *       is fatal, recoverable presents are SUCCESS / SUBOPTIMAL / OUT_OF_DATE only),
 *       converted to this submitter's shape (harvest S3-004).</li>
 * </ul>
 */
final class AsyncPresentSubmitter<B, E> {

    /**
     * Opt-out switch ({@code -Dfacet.vulkan.asyncPresent=false}); enabled by default, except on a
     * hardware profile {@link HardwareProfileGates} records against this feature - there the default
     * is the single-threaded present until the driver is validated, and only a deliberate property
     * opt-in (either way) overrides the gate.
     */
    static final boolean ENABLED = asyncPresentEnabled();

    private static boolean asyncPresentEnabled() {
        String property = System.getProperty("facet.vulkan.asyncPresent");
        if (property != null) {
            return !"false".equalsIgnoreCase(property);
        }
        return asyncPresentDefaultForOs(System.getProperty("os.name", ""));
    }

    /**
     * {@return the async presenter's default on an OS with no property set}: off where a recorded
     * hardware profile gates it (Windows - see {@link HardwareProfileGates}), on elsewhere. String-in
     * so the gate's contract stays testable, in the shape of {@code VulkanContext.isMacintosh}.
     */
    static boolean asyncPresentDefaultForOs(String osName) {
        return !HardwareProfileGates.gated(HardwareProfileGates.GatedFeature.ASYNC_PRESENT, osName, null);
    }

    /**
     * Maximum number of jobs allowed in flight (queued + currently executing on the worker)
     * before the render thread applies bounded backpressure.
     */
    private static final int MAX_IN_FLIGHT = 3;

    /**
     * Upper bound on the two client-side waits - the {@link #enqueue} backpressure wait and
     * {@link #awaitIdle} - in milliseconds ({@code -Dfacet.vulkan.asyncPresentWaitBoundMillis},
     * default 10 s; 0 restores the unbounded waits). Both waits are released only by the
     * worker draining, so a worker wedged inside {@code vkQueueSubmit} /
     * {@code vkQueuePresentKHR} - or a worker thread that died - never releases them: the
     * unbounded form froze the main loop with no evidence in the log (2026-12-07 FTB session:
     * the client thread printed nothing after its last FACET_SWAPPOINT while background
     * threads kept running). On expiry the stall is reported once per episode
     * ({@link #reportStall}) and the wait gives up: {@code enqueue} throws, which the present
     * call site already latches as a failed submission (device-lost teardown), and
     * {@code awaitIdle} returns, leaving its callers to verify idleness themselves - the
     * cleanup drain already re-checks with {@code vkQueueWaitIdle} and preserves the handles
     * when the drain is unconfirmed.
     */
    static final long WAIT_BOUND_MILLIS = Math.max(0L,
            Long.getLong("facet.vulkan.asyncPresentWaitBoundMillis", 10_000L));

    /**
     * A client-side wait longer than this is named in the log while it is still running
     * ({@code FACET_PRESENT_WAIT_SLOW}, one line per wait, under the wait's token). The
     * threshold is the settle watchdog's: the 0.3 {@code celtium$watchDeviceWait} recorded
     * waits over 200 ms, on the grounds that a wait nobody can name is a freeze nobody can
     * diagnose. A healthy present drains in a frame or two, so 200 ms is already a symptom.
     */
    static final long SLOW_WAIT_MILLIS = 200L;

    /** Non-success verdict from an async submit or present, tagged with its swapchain handle. */
    static final class Verdict {
        final long swapchainHandle;
        final int presentResult;
        final long renderFinishedSemaphore;
        final Throwable submitFailure;

        Verdict(long swapchainHandle, int presentResult, long renderFinishedSemaphore, Throwable submitFailure) {
            this.swapchainHandle = swapchainHandle;
            this.presentResult = presentResult;
            this.renderFinishedSemaphore = renderFinishedSemaphore;
            this.submitFailure = submitFailure;
        }
    }

    static final class Job<B, E> {
        B batch;
        ArrayList<E> entries;
        long swapchainHandle;
        PresentEngine.BorrowedImage borrowed;
        long renderFinished;
        Runnable postSubmitHook;
        long composedCommandBuffer;
        int composedImageIndex = -1;
        long composedAcquireSemaphore;
        long composedAcquireWaitFence;

        void reset() {
            this.batch = null;
            this.entries = null;
            this.swapchainHandle = VK_NULL_HANDLE;
            this.borrowed = null;
            this.renderFinished = VK_NULL_HANDLE;
            this.postSubmitHook = null;
            this.composedCommandBuffer = VK_NULL_HANDLE;
            this.composedImageIndex = -1;
            this.composedAcquireSemaphore = VK_NULL_HANDLE;
            this.composedAcquireWaitFence = VK_NULL_HANDLE;
        }
    }

    @FunctionalInterface
    interface SubmitFn<B, E> {
        Throwable submit(B batch, ArrayList<E> entries);
    }

    @FunctionalInterface
    interface PresentFn {
        int present(PresentEngine.BorrowedImage borrowed, long renderFinished);
    }

    /** Worker-side submit + present hooks for composed (pre-recorded blit) presents. */
    interface ComposedPresentOps {
        Throwable submit(long recordedCommandBuffer, long acquireSemaphore,
                long renderFinishedSemaphore, long acquireWaitFence);

        int present(long swapchainHandle, int imageIndex, long renderFinishedSemaphore);
    }

    /** Work for the time between frames. It never runs while a frame is queued, and drains do not wait for it. */
    @FunctionalInterface
    interface IdleTask {
        /** {@return the nanoseconds until the next run, or a negative value to stop}. */
        long run();
    }

    private final SubmitFn<B, E> submitFn;
    private final PresentFn presentFn;
    private final BiConsumer<B, ArrayList<E>> onSubmitFailure;
    private final Function<PresentEngine.BorrowedImage, Void> onAbandonBorrow;
    private final ComposedPresentOps composedOps;

    private final Object lock = new Object();
    private final ArrayDeque<Job<B, E>> queue = new ArrayDeque<>(4);
    private final ArrayDeque<Job<B, E>> jobPool = new ArrayDeque<>(4);
    private final ArrayDeque<ArrayList<E>> entriesPool = new ArrayDeque<>(4);
    private final ArrayDeque<Verdict> verdicts = new ArrayDeque<>(4);

    private int inFlight;
    private IdleTask idleTask;
    private long idleDueNanos;
    private boolean idleRunning;
    private boolean shutdown;
    private final Thread worker;
    private final AtomicBoolean alive = new AtomicBoolean(true);

    private final AtomicLong workerSubmitNanos = new AtomicLong();
    private final AtomicLong workerQueueNanos = new AtomicLong();
    private final AtomicLong asyncEnqueues = new AtomicLong();
    private final AtomicLong workerCompleted = new AtomicLong();
    private volatile Runnable postDirectPresentHook;

    void setPostDirectPresentHook(Runnable hook) {
        this.postDirectPresentHook = hook;
    }
    private final AtomicLong stalls = new AtomicLong();
    private final AtomicLong staleDropped = new AtomicLong();
    private final AtomicLong slowWaits = new AtomicLong();
    private final AtomicLong waitTokens = new AtomicLong();

    /**
     * Latched when a recorded verdict carries {@code VK_ERROR_DEVICE_LOST}. The context
     * already gates the async path on its own device-lost latch; this is the submitter-side
     * half of the same rule, so a wait entered after the loss fails fast instead of running
     * out its bound behind a device that cannot drain.
     */
    private final AtomicBoolean deviceLostSeen = new AtomicBoolean();

    /** The stall bound in force for this submitter; {@link #WAIT_BOUND_MILLIS} unless a test shrinks it. */
    private volatile long waitBoundMillis = WAIT_BOUND_MILLIS;

    AsyncPresentSubmitter(SubmitFn<B, E> submitFn, PresentFn presentFn,
            BiConsumer<B, ArrayList<E>> onSubmitFailure,
            Function<PresentEngine.BorrowedImage, Void> onAbandonBorrow) {
        this(submitFn, presentFn, onSubmitFailure, onAbandonBorrow, null);
    }

    AsyncPresentSubmitter(SubmitFn<B, E> submitFn, PresentFn presentFn,
            BiConsumer<B, ArrayList<E>> onSubmitFailure,
            Function<PresentEngine.BorrowedImage, Void> onAbandonBorrow,
            ComposedPresentOps composedOps) {
        this.submitFn = submitFn;
        this.presentFn = presentFn;
        this.onSubmitFailure = onSubmitFailure;
        this.onAbandonBorrow = onAbandonBorrow;
        this.composedOps = composedOps;
        this.worker = new Thread(this::runLoop, "Facet-PresentSubmit");
        this.worker.setDaemon(true);
        this.worker.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
        this.worker.start();
    }

    /** Borrows a reusable entries list for detaching pending submissions without per-frame allocation. */
    ArrayList<E> borrowEntriesList() {
        synchronized (this.lock) {
            ArrayList<E> list = this.entriesPool.pollFirst();
            return list != null ? list : new ArrayList<>(4);
        }
    }

    /**
     * Enqueues a detached batch and its direct present onto the worker's FIFO queue.
     * Applies bounded backpressure only if {@link #MAX_IN_FLIGHT} jobs are already queued/running.
     */
    void enqueue(B batch, ArrayList<E> entries, long swapchainHandle,
            PresentEngine.BorrowedImage borrowed, long renderFinished) {
        enqueue(batch, entries, swapchainHandle, borrowed, renderFinished, null);
    }

    void enqueue(B batch, ArrayList<E> entries, long swapchainHandle,
            PresentEngine.BorrowedImage borrowed, long renderFinished, Runnable postSubmitHook) {
        enqueueInternal(batch, entries, swapchainHandle, borrowed, renderFinished, postSubmitHook,
                VK_NULL_HANDLE, -1, VK_NULL_HANDLE, VK_NULL_HANDLE);
    }

    /**
     * Enqueues a composed (pre-recorded blit) present — with an optional preceding deferred batch —
     * onto the worker's FIFO queue so both {@code vkQueueSubmit} and {@code vkQueuePresentKHR} run
     * off the render thread in strict submission order.
     */
    void enqueueComposed(B batch, ArrayList<E> entries, long swapchainHandle,
            long recordedCommandBuffer, int imageIndex, long acquireSemaphore,
            long renderFinished, long acquireWaitFence, Runnable postSubmitHook) {
        enqueueInternal(batch, entries, swapchainHandle, null, renderFinished, postSubmitHook,
                recordedCommandBuffer, imageIndex, acquireSemaphore, acquireWaitFence);
    }

    private void enqueueInternal(B batch, ArrayList<E> entries, long swapchainHandle,
            PresentEngine.BorrowedImage borrowed, long renderFinished, Runnable postSubmitHook,
            long composedCommandBuffer, int composedImageIndex,
            long composedAcquireSemaphore, long composedAcquireWaitFence) {
        synchronized (this.lock) {
            long bound = this.waitBoundMillis;
            long startNanos = System.nanoTime();
            long deadlineNanos = bound > 0L ? startNanos + TimeUnit.MILLISECONDS.toNanos(bound) : 0L;
            long slowAtNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(SLOW_WAIT_MILLIS);
            long token = 0L;
            boolean slowReported = false;
            while (!this.shutdown && this.inFlight >= MAX_IN_FLIGHT) {
                if (!this.alive.get()) {
                    // The worker is gone without a shutdown: nothing will ever drain, so the
                    // backpressure wait has no releaser left. Fail with the stall evidence
                    // instead of waiting for a notification that cannot come.
                    throw new IllegalStateException(this.reportStall("enqueue-worker-dead", bound, token));
                }
                if (token == 0L) {
                    token = this.waitTokens.incrementAndGet();
                }
                long now = System.nanoTime();
                if (!slowReported && now >= slowAtNanos) {
                    this.reportSlowWait("enqueue", token, now - startNanos);
                    slowReported = true;
                }
                long waitNanos = Long.MAX_VALUE;
                if (bound > 0L) {
                    waitNanos = deadlineNanos - now;
                }
                if (!slowReported) {
                    waitNanos = Math.min(waitNanos, slowAtNanos - now);
                }
                if (waitNanos <= 0L) {
                    throw new IllegalStateException(this.reportStall("enqueue", bound, token));
                }
                try {
                    if (waitNanos == Long.MAX_VALUE) {
                        this.lock.wait();
                    } else {
                        this.lock.wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(waitNanos)));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (this.shutdown) {
                throw new IllegalStateException("AsyncPresentSubmitter is shut down");
            }
            if (this.deviceLostSeen.get()) {
                // Fail fast behind a recorded device loss (the 0.3 presenter join's rule):
                // the job could only present to a dead device, and the call site latches
                // the throw as the device-lost state the context is already in.
                throw new IllegalStateException(this.reportStall("enqueue-device-lost", bound, token));
            }
            Job<B, E> job = this.jobPool.pollFirst();
            if (job == null) {
                job = new Job<>();
            }
            job.batch = batch;
            job.entries = entries;
            job.swapchainHandle = swapchainHandle;
            job.borrowed = borrowed;
            job.renderFinished = renderFinished;
            job.postSubmitHook = postSubmitHook;
            job.composedCommandBuffer = composedCommandBuffer;
            job.composedImageIndex = composedImageIndex;
            job.composedAcquireSemaphore = composedAcquireSemaphore;
            job.composedAcquireWaitFence = composedAcquireWaitFence;
            this.queue.addLast(job);
            this.inFlight++;
            this.asyncEnqueues.incrementAndGet();
            this.lock.notifyAll();
        }
    }

    /**
     * Waits until all previously enqueued async jobs have finished both {@code vkQueueSubmit}
     * and {@code vkQueuePresentKHR}. Fast-path returns immediately when nothing is in flight.
     * The wait is bounded by {@link #WAIT_BOUND_MILLIS}: on expiry the stall is reported and
     * the method returns with jobs still in flight, so a caller that needs certainty must
     * re-check (the swapchain cleanup drain does, with {@code vkQueueWaitIdle}).
     */
    void awaitIdle() {
        synchronized (this.lock) {
            if (this.deviceLostSeen.get()) {
                // Fail fast: the device is gone, so the in-flight residue cannot drain into
                // anything usable, and teardown callers re-check idleness themselves. No
                // stall line - the loss itself is already recorded by the verdict path.
                return;
            }
            long bound = this.waitBoundMillis;
            long startNanos = System.nanoTime();
            long deadlineNanos = bound > 0L ? startNanos + TimeUnit.MILLISECONDS.toNanos(bound) : 0L;
            long slowAtNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(SLOW_WAIT_MILLIS);
            long token = 0L;
            boolean slowReported = false;
            while (this.inFlight > 0 && this.alive.get()) {
                if (token == 0L) {
                    token = this.waitTokens.incrementAndGet();
                }
                long now = System.nanoTime();
                if (!slowReported && now >= slowAtNanos) {
                    this.reportSlowWait("awaitIdle", token, now - startNanos);
                    slowReported = true;
                }
                long waitNanos = Long.MAX_VALUE;
                if (bound > 0L) {
                    waitNanos = deadlineNanos - now;
                }
                if (!slowReported) {
                    waitNanos = Math.min(waitNanos, slowAtNanos - now);
                }
                if (waitNanos <= 0L) {
                    this.reportStall("awaitIdle", bound, token);
                    return;
                }
                try {
                    if (waitNanos == Long.MAX_VALUE) {
                        this.lock.wait();
                    } else {
                        this.lock.wait(Math.max(1L, TimeUnit.NANOSECONDS.toMillis(waitNanos)));
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /**
     * Records and prints one stall episode: which wait gave up, the drain residue
     * ({@code enqueued} against {@code completed} - the difference is what the freeze left
     * in flight), and the worker thread's stack, the one artifact that separates "worker
     * wedged inside a native submit/present" from "worker idle while the counts disagree"
     * (a lost notification). Called with {@code lock} held. The stack lines carry no
     * {@code [Facet] } prefix, so the log limiter passes them uncounted, like an exception
     * trace; the header line is the counted {@code FACET_PRESENT_STALL} tag.
     *
     * @return a one-line summary of the stall, for the caller's exception message
     */
    private String reportStall(String waitKind, long boundMillis, long token) {
        long stallNumber = this.stalls.incrementAndGet();
        String summary = "present worker stall #" + stallNumber + ": wait=" + waitKind
                + (token > 0L ? " token=" + token : "")
                + " boundMs=" + boundMillis + " inFlight=" + this.inFlight
                + " enqueued=" + this.asyncEnqueues.get() + " completed=" + this.workerCompleted.get()
                + " workerAlive=" + this.alive.get() + " workerState=" + this.worker.getState();
        System.out.println("[Facet] FACET_PRESENT_STALL " + summary);
        for (StackTraceElement frame : this.worker.getStackTrace()) {
            System.out.println("    at " + frame);
        }
        return "AsyncPresentSubmitter: " + summary;
    }

    /**
     * Names a wait that is still running past {@link #SLOW_WAIT_MILLIS}: the wait's kind and
     * token, how long it has waited so far, and the drain residue at that moment. One line
     * per wait, printed from inside the wait; the wait itself continues. This is the
     * early-warning half of the stall discipline - the bound expiry in {@link #reportStall}
     * is the terminal half.
     */
    private void reportSlowWait(String waitKind, long token, long waitedNanos) {
        this.slowWaits.incrementAndGet();
        System.out.println("[Facet] FACET_PRESENT_WAIT_SLOW wait=" + waitKind + " token=" + token
                + " waitedMs=" + TimeUnit.NANOSECONDS.toMillis(waitedNanos)
                + " inFlight=" + this.inFlight
                + " enqueued=" + this.asyncEnqueues.get() + " completed=" + this.workerCompleted.get());
    }

    /** Drains all recorded non-success verdicts since the last call. */
    List<Verdict> drainVerdicts() {
        synchronized (this.lock) {
            if (this.verdicts.isEmpty()) {
                return java.util.Collections.emptyList();
            }
            ArrayList<Verdict> out = new ArrayList<>(this.verdicts.size());
            while (!this.verdicts.isEmpty()) {
                out.add(this.verdicts.pollFirst());
            }
            return out;
        }
    }

    boolean hasPendingVerdicts() {
        synchronized (this.lock) {
            return !this.verdicts.isEmpty();
        }
    }

    /** Stops the worker cleanly after draining any in-flight jobs. */
    void close() {
        synchronized (this.lock) {
            this.shutdown = true;
            this.lock.notifyAll();
        }
        try {
            this.worker.join(5_000L);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    long workerSubmitNanos() {
        return this.workerSubmitNanos.get();
    }

    long workerQueueNanos() {
        return this.workerQueueNanos.get();
    }

    long asyncEnqueues() {
        return this.asyncEnqueues.get();
    }

    long workerCompleted() {
        return this.workerCompleted.get();
    }

    /** Number of client-side waits that hit the stall bound on this submitter. */
    long stalls() {
        return this.stalls.get();
    }

    /** Number of queued jobs dropped unsent because their borrow's generation retired first. */
    long staleDropped() {
        return this.staleDropped.get();
    }

    /** Number of client-side waits that ran past {@link #SLOW_WAIT_MILLIS} and were named. */
    long slowWaits() {
        return this.slowWaits.get();
    }

    /** Test seam: shrinks the stall bound so the release paths run in milliseconds. */
    void setWaitBoundMillis(long millis) {
        this.waitBoundMillis = Math.max(0L, millis);
    }

    void startIdleTask(IdleTask task) {
        synchronized (this.lock) {
            this.idleTask = task;
            this.idleDueNanos = System.nanoTime();
            this.lock.notifyAll();
        }
    }

    /**
     * Stops the idle task and waits for the run in progress. {@code whileWaiting} runs on the caller between waits:
     * the run may be waiting for the caller's window to answer it.
     *
     * @return false when the run did not end within the wait bound
     */
    boolean stopIdleTask(Runnable whileWaiting) {
        long startNanos = System.nanoTime();
        boolean interrupted = false;
        try {
            while (true) {
                synchronized (this.lock) {
                    this.idleTask = null;
                    if (!this.idleRunning || !this.alive.get()) {
                        return true;
                    }
                    if (this.waitBoundMillis > 0L && System.nanoTime() - startNanos
                            > TimeUnit.MILLISECONDS.toNanos(this.waitBoundMillis)) {
                        this.reportStall("idle-task", this.waitBoundMillis, 0L);
                        return false;
                    }
                    try {
                        this.lock.wait(1L);
                    } catch (InterruptedException caught) {
                        interrupted = true;
                    }
                }
                whileWaiting.run();
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void runIdleTask(IdleTask task) {
        long delayNanos = -1L;
        try {
            delayNanos = task.run();
        } catch (Throwable error) {
            System.out.println("[Facet] FACET_PRESENT_IDLE_TASK stopped: " + error);
        } finally {
            synchronized (this.lock) {
                this.idleRunning = false;
                if (this.idleTask == task) {
                    if (delayNanos < 0L) {
                        this.idleTask = null;
                    } else {
                        this.idleDueNanos = System.nanoTime() + delayNanos;
                    }
                }
                this.lock.notifyAll();
            }
        }
    }

    private void runLoop() {
        try {
            while (true) {
                Job<B, E> job;
                IdleTask idle = null;
                synchronized (this.lock) {
                    while (this.queue.isEmpty() && !this.shutdown) {
                        long idleWaitNanos = this.idleTask == null ? 0L : this.idleDueNanos - System.nanoTime();
                        if (this.idleTask != null && idleWaitNanos <= 0L) {
                            idle = this.idleTask;
                            this.idleRunning = true;
                            break;
                        }
                        try {
                            // Zero waits for a notification, which is what a worker without an idle task wants.
                            this.lock.wait(idleWaitNanos == 0L ? 0L
                                    : Math.max(1L, TimeUnit.NANOSECONDS.toMillis(idleWaitNanos)));
                        } catch (InterruptedException interrupted) {
                            if (this.shutdown) {
                                break;
                            }
                        }
                    }
                    if (this.queue.isEmpty() && this.shutdown) {
                        return;
                    }
                    job = this.queue.pollFirst();
                }
                if (idle != null) {
                    runIdleTask(idle);
                } else if (job != null) {
                    executeJob(job);
                }
            }
        } finally {
            this.alive.set(false);
            synchronized (this.lock) {
                this.lock.notifyAll();
            }
        }
    }

    private void executeJob(Job<B, E> job) {
        Throwable submitFailure = null;
        int presentResult = VK_SUCCESS;
        boolean recordVerdict = false;
        boolean directPresentSucceeded = false;
        try {
            if (job.borrowed != null && job.borrowed.isGenerationRetired()) {
                // Generation fence (item 23): a recreation retired this borrow's swapchain
                // generation while the job waited in the queue. The batch was recorded against
                // that generation's images, which the recreation may already have destroyed,
                // so submitting it is the resize-crossing submit that hung the GPU into
                // VK_ERROR_DEVICE_LOST on 2026-12-07. Drop the job unsent instead: abandon
                // the borrow and report OUT_OF_DATE against the job's own swapchain handle -
                // not a submit failure (the device is healthy; the verdict consumer discards
                // it when the generation has already moved on, and a still-current handle
                // gets the rebuild the verdict asks for).
                if (this.onAbandonBorrow != null) {
                    this.onAbandonBorrow.apply(job.borrowed);
                }
                this.staleDropped.incrementAndGet();
                System.out.println("[Facet] FACET_PRESENT_STALE_DROPPED swapchain=" + job.swapchainHandle
                        + " generation=" + job.borrowed.generation()
                        + " (the borrow's generation retired while the job was queued; the job was not submitted)");
                presentResult = VK_ERROR_OUT_OF_DATE_KHR;
                recordVerdict = true;
            } else {
            if (job.batch != null || (job.entries != null && !job.entries.isEmpty())) {
                long t0 = System.nanoTime();
                submitFailure = this.submitFn.submit(job.batch, job.entries);
                this.workerSubmitNanos.addAndGet(System.nanoTime() - t0);
            }
            if (submitFailure != null) {
                if (this.onSubmitFailure != null) {
                    this.onSubmitFailure.accept(job.batch, job.entries);
                }
                if (this.onAbandonBorrow != null && job.borrowed != null) {
                    this.onAbandonBorrow.apply(job.borrowed);
                }
                recordVerdict = true;
            } else {
                if (job.postSubmitHook != null) {
                    job.postSubmitHook.run();
                }
                if (job.borrowed != null) {
                    long t1 = System.nanoTime();
                    try {
                        presentResult = this.presentFn.present(job.borrowed, job.renderFinished);
                    } catch (IllegalStateException stale) {
                        presentResult = VK_ERROR_OUT_OF_DATE_KHR;
                    }
                    this.workerQueueNanos.addAndGet(System.nanoTime() - t1);
                    if (presentResult != VK_SUCCESS) {
                        recordVerdict = true;
                    }
                    if (presentResult == VK_SUCCESS || presentResult == VK_SUBOPTIMAL_KHR) {
                        directPresentSucceeded = true;
                    }
                } else if (job.composedCommandBuffer != VK_NULL_HANDLE && this.composedOps != null) {
                    long t0 = System.nanoTime();
                    submitFailure = this.composedOps.submit(job.composedCommandBuffer,
                            job.composedAcquireSemaphore, job.renderFinished,
                            job.composedAcquireWaitFence);
                    this.workerSubmitNanos.addAndGet(System.nanoTime() - t0);
                    if (submitFailure != null) {
                        recordVerdict = true;
                    } else {
                        long t1 = System.nanoTime();
                        presentResult = this.composedOps.present(job.swapchainHandle,
                                job.composedImageIndex, job.renderFinished);
                        this.workerQueueNanos.addAndGet(System.nanoTime() - t1);
                        if (presentResult != VK_SUCCESS) {
                            recordVerdict = true;
                        }
                    }
                }
            }
            }
        } catch (Throwable unexpected) {
            submitFailure = unexpected;
            recordVerdict = true;
        } finally {
            if (directPresentSucceeded && submitFailure == null) {
                Runnable hook = null;
                synchronized (this.lock) {
                    if (!this.shutdown && !this.deviceLostSeen.get() && this.queue.isEmpty()) {
                        hook = this.postDirectPresentHook;
                    }
                }
                if (hook != null) {
                    try {
                        hook.run();
                    } catch (Throwable ignored) {
                    }
                }
            }
            ArrayList<E> entries = job.entries;
            long swHandle = job.swapchainHandle;
            long rf = job.renderFinished;
            job.reset();
            synchronized (this.lock) {
                if (recordVerdict) {
                    this.verdicts.addLast(new Verdict(swHandle, presentResult, rf, submitFailure));
                    if (presentResult == VK_ERROR_DEVICE_LOST) {
                        this.deviceLostSeen.set(true);
                    }
                }
                if (entries != null) {
                    entries.clear();
                    if (this.entriesPool.size() < 8) {
                        this.entriesPool.addLast(entries);
                    }
                }
                if (this.jobPool.size() < 8) {
                    this.jobPool.addLast(job);
                }
                this.inFlight--;
                this.workerCompleted.incrementAndGet();
                this.lock.notifyAll();
            }
        }
    }
}
