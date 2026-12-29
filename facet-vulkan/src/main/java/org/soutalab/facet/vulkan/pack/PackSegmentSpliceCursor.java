package org.soutalab.facet.vulkan.pack;

import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Worker-owned splice state for one recorded pack frame (#1822).
 *
 * <p>{@code PackRenderWorker.VulkanPrimaryBatchBackend.recordFrame} used to allocate
 * three throwaway holders per recorded pack frame — an {@code int[]{1}} segment index,
 * a {@code VkCommandBuffer[]{...}} active-buffer cell, and a capturing splice lambda —
 * purely so the splice callback could mutate state owned by the enclosing frame. This
 * cursor holds exactly that state instead: the backend owns one instance for its whole
 * lifetime and rebinds it to each frame via {@link #beginFrame}. The backend is used
 * exclusively by the single pack worker thread and records frames sequentially, so no
 * frame's state can leak into the next: {@code beginFrame} resets the segment index and
 * the active buffer, and the batch builder is replaced per frame.
 *
 * <p>The Vulkan begin/end operations are injected once by the backend as a
 * {@link SegmentOps}; the cursor itself never calls Vulkan, which keeps it testable
 * without a device.
 */
final class PackSegmentSpliceCursor implements PackCommandBatch.SpliceTarget {

    /** Begin/end operations on worker-owned primary command buffers. */
    interface SegmentOps {
        void endPrimary(VkCommandBuffer cmd);

        void beginPrimary(VkCommandBuffer cmd);
    }

    private final SegmentOps ops;
    private VkCommandBuffer[] segments;
    private PackCommandBatch.Builder batchBuilder;
    private int nextSegment;
    private VkCommandBuffer active;

    PackSegmentSpliceCursor(SegmentOps ops) {
        this.ops = ops;
    }

    /** Rebinds the cursor to a new frame: segment index and active buffer reset. */
    void beginFrame(VkCommandBuffer[] segments, PackCommandBatch.Builder batchBuilder) {
        this.segments = segments;
        this.batchBuilder = batchBuilder;
        this.nextSegment = 1;
        this.active = segments[0];
    }

    /** The segment currently being recorded into (segments[0] until the first splice). */
    VkCommandBuffer active() {
        return active;
    }

    @Override
    public VkCommandBuffer spliceExternalPrimary(VkCommandBuffer currentCmd, VkCommandBuffer cachedPrimary) {
        if (cachedPrimary == null || nextSegment >= segments.length) {
            return null;
        }
        ops.endPrimary(currentCmd);
        batchBuilder.appendSplicedPair(currentCmd, cachedPrimary);
        VkCommandBuffer next = segments[nextSegment++];
        ops.beginPrimary(next);
        active = next;
        return next;
    }
}
