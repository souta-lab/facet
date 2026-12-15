package org.soutalab.facet.vulkan.terrain.lane1;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandBufferInheritanceInfo;
import org.lwjgl.vulkan.VkCommandBufferInheritanceRenderingInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkRect2D;
import org.lwjgl.vulkan.VkViewport;
import org.soutalab.facet.vulkan.VulkanContext;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.locks.LockSupport;

/**
 * Minimal terrain-only Render Worker Thread (default ON since issue #1773 via
 * {@code -Dfacet.debug.probes=facet.vulkan.terrainWorkerProto}; {@code =false} disables it).
 *
 * <p>Uses a lock-free single-producer/single-consumer (SPSC) ring buffer to hand immutable
 * {@link TerrainWorkerPacket} instances from the main thread to a dedicated daemon worker thread.
 * The worker records terrain draw commands into its own per-slot secondary
 * {@code VkCommandBuffer} (allocated from a worker-owned {@code VkCommandPool}) and publishes
 * completion back via a lock-free {@link Ticket}.
 *
 * <p>The recording backend is abstracted behind {@link RecorderBackend} so device-free CPU
 * contract tests can exercise the exact production lock-free queue, thread handoff, packet
 * immutability, completion fence, and {@link PipelineOverlapTimings} math without a physical GPU.
 */
public final class TerrainRenderWorker implements AutoCloseable {

    private static final int QUEUE_CAPACITY = 16; // power of two
    private static final int QUEUE_MASK = QUEUE_CAPACITY - 1;

    /** Recording backend executed exclusively on the worker thread. */
    public interface RecorderBackend extends AutoCloseable {
        /**
         * Records the packet's terrain commands and returns the native secondary command buffer
         * handle (or {@code 0L} when no draws were emitted / stub backend).
         */
        long recordSecondary(TerrainWorkerPacket packet);

        @Override
        default void close() {
        }
    }

    /** Immutable worker completion record published via {@link Ticket}. */
    public record Completion(
            long frameId,
            int frameSlot,
            long secondaryCommandBufferHandle,
            int drawsRecorded,
            long workerStartNanos,
            long workerEndNanos,
            Throwable error) {

        public boolean succeeded() {
            return error == null;
        }
    }

    /** Lock-free completion ticket returned to the main thread on {@link #submit}. */
    public static final class Ticket {
        private final TerrainWorkerPacket packet;
        private final AtomicReference<Completion> result = new AtomicReference<>();
        private final AtomicReference<Thread> waiter = new AtomicReference<>();

        Ticket(TerrainWorkerPacket packet) {
            this.packet = packet;
        }

        public TerrainWorkerPacket packet() {
            return packet;
        }

        public boolean isDone() {
            return result.get() != null;
        }

        void complete(Completion completion) {
            result.set(completion);
            Thread t = waiter.getAndSet(null);
            if (t != null) {
                LockSupport.unpark(t);
            }
        }

        /** Awaits completion with spin-then-park to minimize wakeup latency on the frame path. */
        public Completion await() {
            Completion c = result.get();
            if (c != null) {
                return c;
            }
            for (int spin = 0; spin < 256; spin++) {
                Thread.onSpinWait();
                c = result.get();
                if (c != null) {
                    return c;
                }
            }
            Thread current = Thread.currentThread();
            waiter.set(current);
            try {
                while ((c = result.get()) == null) {
                    LockSupport.parkNanos(50_000L);
                    if (Thread.interrupted()) {
                        Thread.currentThread().interrupt();
                        return new Completion(packet.frameId, packet.frameSlot, 0L, 0,
                                0L, System.nanoTime(), new InterruptedException("Interrupted awaiting TerrainRenderWorker"));
                    }
                }
                return c;
            } finally {
                waiter.compareAndSet(current, null);
            }
        }
    }

    private final RecorderBackend backend;
    private final AtomicReferenceArray<Ticket> ring = new AtomicReferenceArray<>(QUEUE_CAPACITY);
    private final AtomicLong producerSeq = new AtomicLong(0L);
    private final AtomicLong consumerSeq = new AtomicLong(0L);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final Thread workerThread;

    public TerrainRenderWorker(RecorderBackend backend, String threadName) {
        this.backend = backend;
        this.workerThread = new Thread(this::workerLoop, threadName);
        this.workerThread.setDaemon(true);
        this.workerThread.start();
    }

    /**
     * Lock-free enqueue from the main thread. Returns a {@link Ticket} immediately while the
     * worker thread wakes and records asynchronously.
     */
    public Ticket submit(TerrainWorkerPacket packet) {
        if (!running.get()) {
            throw new IllegalStateException("TerrainRenderWorker is closed");
        }
        Ticket ticket = new Ticket(packet);
        long prod = producerSeq.get();
        while (prod - consumerSeq.get() >= QUEUE_CAPACITY) {
            Thread.onSpinWait();
            if (!running.get()) {
                throw new IllegalStateException("TerrainRenderWorker closed while enqueuing");
            }
        }
        int idx = (int) (prod & QUEUE_MASK);
        ring.set(idx, ticket);
        producerSeq.lazySet(prod + 1L);
        LockSupport.unpark(workerThread);
        return ticket;
    }

    private void workerLoop() {
        try {
            while (running.get() || consumerSeq.get() < producerSeq.get()) {
                long cons = consumerSeq.get();
                if (cons >= producerSeq.get()) {
                    LockSupport.parkNanos(250_000L);
                    continue;
                }
                int idx = (int) (cons & QUEUE_MASK);
                Ticket ticket = ring.getAndSet(idx, null);
                if (ticket == null) {
                    Thread.onSpinWait();
                    continue;
                }
                consumerSeq.lazySet(cons + 1L);
                TerrainWorkerPacket pkt = ticket.packet();
                long startNanos = System.nanoTime();
                long cbHandle = 0L;
                Throwable err = null;
                try {
                    cbHandle = backend.recordSecondary(pkt);
                } catch (Throwable t) {
                    err = t;
                }
                long endNanos = System.nanoTime();
                ticket.complete(new Completion(
                        pkt.frameId, pkt.frameSlot, cbHandle, pkt.commandCount,
                        startNanos, endNanos, err));
            }
        } finally {
            try {
                backend.close();
            } catch (Throwable ignored) {
                // Best-effort cleanup on worker exit.
            }
        }
    }

    @Override
    public void close() {
        if (running.compareAndSet(true, false)) {
            LockSupport.unpark(workerThread);
            try {
                workerThread.join(2000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Live Vulkan 1.3 dynamic-rendering secondary command buffer recorder owned exclusively by
     * the worker thread. Allocates its own {@code VkCommandPool} and per-(slot, kind) secondary
     * {@code VkCommandBuffer} array so it never touches the main thread's command pool.
     */
    public static final class VulkanSecondaryRecorderBackend implements RecorderBackend {

        private static final int KIND_COUNT = 3; // MAIN_SOLID, MAIN_CUTOUT, MAIN_TRANSLUCENT

        private final VkDevice device;
        private final long commandPool;
        private final VkCommandBuffer[][] secondaryBuffers;
        private final int frameSlots;

        public VulkanSecondaryRecorderBackend(VulkanContext context, int frameSlots) {
            this.device = context.device();
            this.frameSlots = Math.max(1, frameSlots);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandPoolCreateInfo poolInfo = VkCommandPoolCreateInfo.calloc(stack)
                        .sType$Default()
                        .flags(VK10.VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT)
                        .queueFamilyIndex(context.queueFamilyIndex());
                LongBuffer pPool = stack.mallocLong(1);
                int poolRc = VK10.vkCreateCommandPool(device, poolInfo, null, pPool);
                if (poolRc != VK10.VK_SUCCESS) {
                    throw new IllegalStateException("TerrainRenderWorker vkCreateCommandPool failed: " + poolRc);
                }
                this.commandPool = pPool.get(0);

                int total = this.frameSlots * KIND_COUNT;
                VkCommandBufferAllocateInfo allocInfo = VkCommandBufferAllocateInfo.calloc(stack)
                        .sType$Default()
                        .commandPool(this.commandPool)
                        .level(VK10.VK_COMMAND_BUFFER_LEVEL_SECONDARY)
                        .commandBufferCount(total);
                PointerBuffer handles = stack.mallocPointer(total);
                int allocRc = VK10.vkAllocateCommandBuffers(device, allocInfo, handles);
                if (allocRc != VK10.VK_SUCCESS) {
                    VK10.vkDestroyCommandPool(device, this.commandPool, null);
                    throw new IllegalStateException("TerrainRenderWorker vkAllocateCommandBuffers failed: " + allocRc);
                }
                this.secondaryBuffers = new VkCommandBuffer[this.frameSlots][KIND_COUNT];
                int cursor = 0;
                for (int s = 0; s < this.frameSlots; s++) {
                    for (int k = 0; k < KIND_COUNT; k++) {
                        this.secondaryBuffers[s][k] = new VkCommandBuffer(handles.get(cursor++), device);
                    }
                }
            }
        }

        @Override
        public long recordSecondary(TerrainWorkerPacket pkt) {
            int slot = Math.floorMod(pkt.frameSlot, frameSlots);
            int kindIdx = Math.max(0, Math.min(KIND_COUNT - 1, pkt.kindOrdinal));
            VkCommandBuffer cb = secondaryBuffers[slot][kindIdx];
            VK10.vkResetCommandBuffer(cb, 0);

            try (MemoryStack stack = MemoryStack.stackPush()) {
                IntBuffer colorFormats = stack.ints(pkt.colorFormat);
                VkCommandBufferInheritanceRenderingInfo inheritRendering =
                        VkCommandBufferInheritanceRenderingInfo.calloc(stack)
                                .sType$Default()
                                .pColorAttachmentFormats(colorFormats)
                                .depthAttachmentFormat(pkt.depthFormat)
                                .stencilAttachmentFormat(pkt.hasStencil ? pkt.depthFormat : VK10.VK_FORMAT_UNDEFINED)
                                .rasterizationSamples(VK10.VK_SAMPLE_COUNT_1_BIT);

                VkCommandBufferInheritanceInfo inheritance = VkCommandBufferInheritanceInfo.calloc(stack)
                        .sType$Default()
                        .pNext(inheritRendering.address());

                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType$Default()
                        .flags(VK10.VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT
                                | VK10.VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT)
                        .pInheritanceInfo(inheritance);

                int beginRc = VK10.vkBeginCommandBuffer(cb, beginInfo);
                if (beginRc != VK10.VK_SUCCESS) {
                    throw new IllegalStateException("TerrainRenderWorker vkBeginCommandBuffer failed: " + beginRc);
                }

                if (pkt.commandCount > 0) {
                    // Secondary CBs do not inherit dynamic viewport/scissor from primary.
                    VkViewport.Buffer viewport = VkViewport.calloc(1, stack);
                    if (pkt.flipFrontFace) {
                        viewport.x(pkt.viewportX)
                                .y(pkt.viewportY + pkt.viewportHeight)
                                .width(pkt.viewportWidth)
                                .height(-pkt.viewportHeight)
                                .minDepth(0.0f)
                                .maxDepth(1.0f);
                    } else {
                        viewport.x(pkt.viewportX)
                                .y(pkt.viewportY)
                                .width(pkt.viewportWidth)
                                .height(pkt.viewportHeight)
                                .minDepth(0.0f)
                                .maxDepth(1.0f);
                    }
                    VK10.vkCmdSetViewport(cb, 0, viewport);

                    VkRect2D.Buffer scissor = VkRect2D.calloc(1, stack);
                    scissor.offset().set(pkt.viewportX, pkt.viewportY);
                    scissor.extent().set(pkt.viewportWidth, pkt.viewportHeight);
                    VK10.vkCmdSetScissor(cb, 0, scissor);

                    ByteBuffer pushBuf = stack.malloc(pkt.pushConstantsLength());
                    for (int i = 0; i < pkt.pushConstantsLength(); i++) {
                        pushBuf.put(i, pkt.pushConstantByte(i));
                    }
                    pushBuf.position(0);

                    int boundStream = -1; // 0 = axis, 1 = general
                    LongBuffer setBuf = stack.mallocLong(1);
                    for (int i = 0; i < pkt.commandCount; i++) {
                        int base = i * 4;
                        int indexCount = pkt.packedInt(base);
                        int firstQuad = pkt.packedInt(base + 1);
                        int sectionSlot = pkt.packedInt(base + 2);
                        int generalFlag = pkt.packedInt(base + 3);
                        int streamKind = generalFlag != 0 ? 1 : 0;
                        if (streamKind != boundStream) {
                            long pipeline = streamKind == 1 ? pkt.generalPipeline : pkt.axisPipeline;
                            long descSet = streamKind == 1 ? pkt.generalDescriptorSet : pkt.axisDescriptorSet;
                            long idxBuf = streamKind == 1 ? pkt.generalIndexBuffer : pkt.axisIndexBuffer;
                            int idxType = streamKind == 1 ? pkt.generalIndexType : pkt.axisIndexType;
                            VK10.vkCmdBindPipeline(cb, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
                            VK13.vkCmdSetFrontFace(cb, pkt.frontFaceCwOrCcw);
                            if (pkt.shadingRateSupported) {
                                VulkanContext.setFragmentShadingRate(cb, 1, 1);
                            }
                            setBuf.put(0, descSet);
                            VK10.vkCmdBindDescriptorSets(cb, VK10.VK_PIPELINE_BIND_POINT_GRAPHICS,
                                    pkt.pipelineLayout, 0, setBuf, null);
                            VK10.vkCmdPushConstants(cb, pkt.pipelineLayout,
                                    VK10.VK_SHADER_STAGE_VERTEX_BIT, 0, pushBuf);
                            VK10.vkCmdBindIndexBuffer(cb, idxBuf, 0L, idxType);
                            boundStream = streamKind;
                        }
                        VK10.vkCmdDrawIndexed(cb, indexCount, 1, 0, firstQuad * 4, sectionSlot);
                    }
                }

                int endRc = VK10.vkEndCommandBuffer(cb);
                if (endRc != VK10.VK_SUCCESS) {
                    throw new IllegalStateException("TerrainRenderWorker vkEndCommandBuffer failed: " + endRc);
                }
                return cb.address();
            }
        }

        @Override
        public void close() {
            if (commandPool != VK10.VK_NULL_HANDLE) {
                VK10.vkDestroyCommandPool(device, commandPool, null);
            }
        }
    }
}
