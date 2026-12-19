package org.soutalab.facet.vulkan.hal;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkTimelineSemaphoreSubmitInfo;

import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_LEVEL_PRIMARY;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
import static org.lwjgl.vulkan.VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK10.VK_SUCCESS;
import static org.lwjgl.vulkan.VK10.VK_TIMEOUT;
import static org.lwjgl.vulkan.VK10.vkAllocateCommandBuffers;
import static org.lwjgl.vulkan.VK10.vkBeginCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkCreateCommandPool;
import static org.lwjgl.vulkan.VK10.vkDestroyCommandPool;
import static org.lwjgl.vulkan.VK10.vkEndCommandBuffer;
import static org.lwjgl.vulkan.VK10.vkFreeCommandBuffers;
import static org.lwjgl.vulkan.VK10.vkQueueSubmit;
import static org.lwjgl.vulkan.VK10.vkResetCommandBuffer;
import static org.lwjgl.vulkan.VK12.VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO;

/**
 * Dedicated async compute queue owner (v0.4.1 #10b).
 * <p>
 * Created only when the physical device exposes a dedicated compute-only queue family
 * ({@code VK_QUEUE_COMPUTE_BIT} without {@code VK_QUEUE_GRAPHICS_BIT}, e.g. AMD RADV Navi 24 ACE)
 * and {@code timelineSemaphore} is enabled on the logical device. On single-queue GPUs (Intel UHD 630,
 * Intel HD 620, ARM Mali r49p1) this class is never instantiated and the renderer runs on the single
 * graphics queue with zero extra overhead.
 * <p>
 * Synchronization contract (one queue = one timeline):
 * <ul>
 *   <li>This queue owns its own {@link FrameTimeline} ({@code computeTimeline}), signalled exclusively
 *       by submissions on this compute queue so timeline values stay strictly monotonic.</li>
 *   <li>Cross-queue dependencies from graphics to compute wait on the graphics {@code frameTimeline}
 *       supplied at {@link #submit}.</li>
 *   <li>Cross-queue dependencies from compute to graphics wait on {@link #timelineSemaphore()} at the
 *       value returned by {@link #submit}.</li>
 * </ul>
 * <p>
 * <b>Threading:</b> render thread only (same threading contract as {@code VulkanContext}).
 */
public final class AsyncComputeQueue {
    private static final int FREE_CB_POOL_CAP = 32;

    private static final class InFlightSubmit {
        final VkCommandBuffer commandBuffer;
        final long timelineValue;

        InFlightSubmit(VkCommandBuffer commandBuffer, long timelineValue) {
            this.commandBuffer = commandBuffer;
            this.timelineValue = timelineValue;
        }
    }

    private final VkDevice device;
    private final VkQueue queue;
    private final int queueFamilyIndex;
    private long commandPool;
    private final FrameTimeline timeline;
    private final ArrayDeque<VkCommandBuffer> freeCommandBuffers = new ArrayDeque<>();
    private final ArrayDeque<InFlightSubmit> inFlight = new ArrayDeque<>();
    private final Set<VkCommandBuffer> quarantinedCommandBuffers = ConcurrentHashMap.newKeySet();

    private volatile boolean usable = true;
    private volatile boolean deviceLost;
    private boolean deleted;
    private long totalSubmissions;
    private long completedSubmissions;

    public AsyncComputeQueue(VkDevice device, VkQueue queue, int queueFamilyIndex) {
        if (device == null || queue == null || queueFamilyIndex < 0) {
            throw new IllegalArgumentException(
                    "AsyncComputeQueue requires a live device, queue, and non-negative family index");
        }
        this.device = device;
        this.queue = queue;
        this.queueFamilyIndex = queueFamilyIndex;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                    .sType$Default()
                    .queueFamilyIndex(queueFamilyIndex)
                    .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
            LongBuffer poolHandle = stack.mallocLong(1);
            check(vkCreateCommandPool(device, poolInfo, null, poolHandle),
                    "vkCreateCommandPool(AsyncComputeQueue)");
            this.commandPool = poolHandle.get(0);
        }
        try {
            this.timeline = new FrameTimeline(device);
        } catch (RuntimeException | Error failure) {
            vkDestroyCommandPool(device, this.commandPool, null);
            this.commandPool = VK_NULL_HANDLE;
            throw failure;
        }
    }

    public int queueFamilyIndex() {
        return this.queueFamilyIndex;
    }

    public VkQueue queue() {
        return this.queue;
    }

    public FrameTimeline timeline() {
        return this.timeline;
    }

    public long timelineSemaphore() {
        return this.timeline.semaphore();
    }

    public long lastSubmittedValue() {
        return this.timeline.lastAllocatedValue();
    }

    public long completedValue() {
        return this.timeline.completedValue();
    }

    public boolean isUsable() {
        return this.usable && !this.deviceLost && !this.deleted;
    }

    public boolean isDeviceLost() {
        return this.deviceLost;
    }

    public boolean isIdle() {
        if (this.deleted || this.deviceLost) {
            return true;
        }
        pollCompletions();
        return this.inFlight.isEmpty()
                && this.timeline.completedValue() == this.timeline.lastAllocatedValue();
    }

    public long totalSubmissions() {
        return this.totalSubmissions;
    }

    public long completedSubmissions() {
        return this.completedSubmissions;
    }

    public int inFlightCount() {
        return this.inFlight.size();
    }

    public int quarantinedCount() {
        return this.quarantinedCommandBuffers.size();
    }

    /**
     * Allocates (or recycles) a primary command buffer from this queue's pool and begins
     * one-time recording on it.
     */
    public VkCommandBuffer beginCommands() {
        requireUsable();
        pollCompletions();
        VkCommandBuffer cmd = this.freeCommandBuffers.pollFirst();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (cmd == null) {
                VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                        .sType$Default()
                        .commandPool(this.commandPool)
                        .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                        .commandBufferCount(1);
                PointerBuffer handle = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(this.device, allocInfo, handle),
                        "vkAllocateCommandBuffers(AsyncComputeQueue)");
                cmd = new VkCommandBuffer(handle.get(0), this.device);
            } else {
                check(vkResetCommandBuffer(cmd, 0), "vkResetCommandBuffer(AsyncComputeQueue)");
            }
            VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                    .sType$Default()
                    .flags(VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT);
            check(vkBeginCommandBuffer(cmd, beginInfo), "vkBeginCommandBuffer(AsyncComputeQueue)");
        }
        return cmd;
    }

    /**
     * Ends and submits {@code commandBuffer} to the dedicated compute queue, optionally waiting on a
     * graphics timeline semaphore value, and signals this queue's {@code computeTimeline} with a new
     * monotonic value.
     *
     * @param commandBuffer         command buffer begun via {@link #beginCommands()}
     * @param waitTimelineSemaphore graphics timeline semaphore handle, or {@code VK_NULL_HANDLE}
     * @param waitTimelineValue     timeline value to wait for (ignored when semaphore is null or value <= 0)
     * @param waitDstStageMask      pipeline stage mask for the wait (e.g. {@code VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT})
     * @return the newly allocated {@code computeTimeline} value signalled by this submission
     */
    public long submit(VkCommandBuffer commandBuffer, long waitTimelineSemaphore,
            long waitTimelineValue, int waitDstStageMask) {
        if (commandBuffer == null) {
            throw new IllegalArgumentException("commandBuffer must not be null");
        }
        requireUsable();
        check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer(AsyncComputeQueue)");
        long signalValue = this.timeline.nextValue();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                    .sType$Default()
                    .pCommandBuffers(stack.pointers(commandBuffer))
                    .pSignalSemaphores(stack.longs(this.timeline.semaphore()));

            VkTimelineSemaphoreSubmitInfo timelineInfo = VkTimelineSemaphoreSubmitInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO)
                    .pSignalSemaphoreValues(stack.longs(signalValue));

            if (waitTimelineSemaphore != VK_NULL_HANDLE && waitTimelineValue > 0L) {
                submitInfo.waitSemaphoreCount(1);
                submitInfo.pWaitSemaphores(stack.longs(waitTimelineSemaphore));
                submitInfo.pWaitDstStageMask(stack.ints(waitDstStageMask));
                timelineInfo.pWaitSemaphoreValues(stack.longs(waitTimelineValue));
            }
            submitInfo.pNext(timelineInfo.address());

            org.soutalab.facet.vulkan.VulkanContext.rawAsyncComputeSubmits++;
            int result = vkQueueSubmit(this.queue, submitInfo, VK_NULL_HANDLE);
            if (result != VK_SUCCESS) {
                this.usable = false;
                if (result == VK_ERROR_DEVICE_LOST) {
                    markDeviceLost();
                }
                this.quarantinedCommandBuffers.add(commandBuffer);
                throw new IllegalStateException("vkQueueSubmit(AsyncComputeQueue) returned VkResult " + result);
            }
        }
        this.inFlight.addLast(new InFlightSubmit(commandBuffer, signalValue));
        this.totalSubmissions++;
        return signalValue;
    }

    /**
     * Non-blocking completion poll: recycles every command buffer whose compute timeline value has
     * been reached by the GPU.
     *
     * @return number of submissions reclaimed during this poll
     */
    public int pollCompletions() {
        if (this.deleted || this.deviceLost || this.inFlight.isEmpty()) {
            return 0;
        }
        long completed = this.timeline.completedValue();
        int reclaimed = 0;
        while (!this.inFlight.isEmpty() && shouldReclaim(this.inFlight.peekFirst().timelineValue, completed)) {
            InFlightSubmit done = this.inFlight.pollFirst();
            if (this.freeCommandBuffers.size() < FREE_CB_POOL_CAP) {
                this.freeCommandBuffers.addLast(done.commandBuffer);
            } else {
                vkFreeCommandBuffers(this.device, this.commandPool, done.commandBuffer);
            }
            this.completedSubmissions++;
            reclaimed++;
        }
        return reclaimed;
    }

    /**
     * Bounded host wait for a specific compute timeline value. Follows the B04/R-56 quarantine rule:
     * on timeout or unconfirmed failure, in-flight command buffers are quarantined and the queue is
     * marked unusable rather than freeing buffers the GPU may still read.
     */
    public boolean awaitValue(long value, long timeoutNanos) {
        if (value <= 0L) {
            return true;
        }
        if (this.deleted || this.deviceLost) {
            return false;
        }
        int result = this.timeline.awaitValueResult(value, timeoutNanos);
        if (result == VK_SUCCESS) {
            pollCompletions();
            return true;
        }
        if (result == VK_TIMEOUT) {
            this.usable = false;
            quarantineInFlight();
            return false;
        }
        if (result == VK_ERROR_DEVICE_LOST) {
            markDeviceLost();
            this.usable = false;
            quarantineInFlight();
            throw new IllegalStateException(
                    "vkWaitSemaphores(AsyncComputeQueue) reported VK_ERROR_DEVICE_LOST");
        }
        this.usable = false;
        quarantineInFlight();
        throw new IllegalStateException(
                "vkWaitSemaphores(AsyncComputeQueue) did not confirm completion: VkResult " + result);
    }

    /**
     * Destroys the compute command pool and timeline semaphore. Must be called before
     * {@code vkDestroyDevice}. When {@code deviceAlreadyIdle} is false, in-flight / quarantined
     * buffers are not freed (left to process teardown) to avoid VUID-00047.
     */
    public void delete(boolean deviceAlreadyIdle) {
        if (this.deleted) {
            return;
        }
        this.deleted = true;
        this.usable = false;
        if (this.deviceLost) {
            return;
        }
        if (deviceAlreadyIdle) {
            this.inFlight.clear();
            this.freeCommandBuffers.clear();
            this.quarantinedCommandBuffers.clear();
            if (this.commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(this.device, this.commandPool, null);
                this.commandPool = VK_NULL_HANDLE;
            }
            this.timeline.delete();
        }
    }

    private void quarantineInFlight() {
        while (!this.inFlight.isEmpty()) {
            this.quarantinedCommandBuffers.add(this.inFlight.pollFirst().commandBuffer);
        }
    }

    private void requireUsable() {
        if (!isUsable()) {
            throw new IllegalStateException("AsyncComputeQueue is not usable (deleted=" + this.deleted
                    + " deviceLost=" + this.deviceLost + " usable=" + this.usable + ")");
        }
    }

    /** Pure completion comparison predicate (unit-testable without native Vulkan). */
    static boolean shouldReclaim(long entryValue, long completedValue) {
        return entryValue <= completedValue;
    }

    /**
     * Issue #1878 SUBMITSEAT instrument: every path that flips {@code deviceLost} to true goes
     * through here, and the first flip only prints one line - when the compute queue's loss was
     * first observed, against the last value it submitted and the last value the GPU confirmed.
     * The flip's nanoTime is compared against the graphics side's FACET_PRESENT_SUBMIT_FAILURE
     * timestamp to separate a compute-side fault from a graphics-side one. Recording only: the
     * flag's meaning and every caller's control flow are unchanged. Counter reads are guarded -
     * on a lost device they can themselves fail, and the instrument must never mask the failure.
     */
    private void markDeviceLost() {
        if (this.deviceLost) {
            return;
        }
        this.deviceLost = true;
        long lastSubmitted;
        long completed;
        try {
            lastSubmitted = this.timeline.lastAllocatedValue();
        } catch (Throwable ignored) {
            lastSubmitted = -1L;
        }
        try {
            completed = this.timeline.completedValue();
        } catch (Throwable ignored) {
            completed = -1L;
        }
        System.err.println("[Facet] FACET_ACQ_DEVICE_LOST_FLIP nanos=" + System.nanoTime()
                + " lastSubmitted=" + lastSubmitted + " completed=" + completed);
    }

    private void check(int result, String operation) {
        if (result == VK_ERROR_DEVICE_LOST) {
            markDeviceLost();
            this.usable = false;
        }
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned VkResult " + result);
        }
    }
}
