/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.vulkan.VulkanContext;

import java.lang.foreign.ValueLayout;

/**
 * The centre-depth value computation (ledger R-171): the seat that turns
 * {@code depthtex0}'s centre texel into the frame state's
 * {@code centerDepthSmooth}.
 *
 * <p>Iris computes this value with a dedicated fullscreen pass that blends
 * the centre texel against the previous frame's smoothed texture. Facet has
 * no use for a pass, a pipeline or a ping-pong texture for one float: the
 * executor already runs an asynchronous per-slot readback discipline for its
 * stage timings, so the value rides it. Once per frame, at the head of the
 * composite phase - the point where {@code depthtex0}'s content is final for
 * the frame and equal to what the composite programs are about to read - a
 * single-texel {@code vkCmdCopyImageToBuffer} lands the centre depth in the
 * current slot's 4-byte readback cell. When that slot comes around again
 * (the frame owner has waited on it, the same guarantee
 * {@code readBackTimings} relies on), the value is folded into the smoothing
 * series on the CPU and written into the frame state <em>before</em> the
 * frame's uniform packing reads it, so the std140 block member - the
 * value's only supply (pack conversion audit P1-3) - carries the freshest
 * value in the same frame. No per-frame full-image readback, no pipeline
 * stall: the only cost is one extra layout transition pair on the depth
 * image and a 4-byte transfer per frame.
 *
 * <p>The smoothing half-life is the one design constant of this seat. Its
 * value is {@link #HALF_LIFE_SECONDS}; the decay form
 * ({@code 1 - exp(-ln2 * dt / halfLife)}) is the Iris meaning, verified from
 * the Iris-side documentation of {@code CenterDepthSampler}.
 */
final class PackCenterDepthSampler implements AutoCloseable {

    /**
     * The smoothing half-life in seconds. Ruling requested in lanechat
     * (pack-wave3-depthsmooth, 2026-11-30): the Iris original's numeric decay
     * could not be verified from this environment, so this seat carries the
     * value in exactly one place for the ruling to set.
     */
    static final float HALF_LIFE_SECONDS = 0.1f;

    private static final long SLOT_BYTES = 4L;
    private static final String DEPTH_TARGET = "depthtex0";

    /**
     * The verify summary's reading of this seat (Wave 4 smoke pack section
     * 4): the frame state's current smoothed centre depth, mirrored at the
     * publication seat - its standing default, 0.5, until the first sample
     * is published. Exposure only: the reading never feeds the supply.
     */
    private static volatile float lastPublishedValue = 0.5f;

    /** The frame state's current smoothed centre depth, as last published. */
    static float lastPublishedValue() {
        return lastPublishedValue;
    }

    private final PackGpuBuffer readback;
    private final boolean[] pending;
    private final CenterDepthSmoothing smoothing = new CenterDepthSmoothing();

    PackCenterDepthSampler(VulkanContext context, int framesInFlight) {
        this.readback = new PackGpuBuffer(context.physicalDevice(), context.device(),
                SLOT_BYTES * framesInFlight, PackGpuBuffer.USAGE_TRANSFER_DST);
        this.pending = new boolean[Math.max(1, framesInFlight)];
    }

    /**
     * Records this frame's centre-depth sample into {@code slot}'s readback
     * cell. Called once per frame, when {@code depthtex0}'s content is final.
     */
    void recordSample(VkCommandBuffer cmd, PackAttachments attachments, int slot) {
        if (attachments.copyReadCenterTexelToBuffer(cmd, DEPTH_TARGET,
                readback.bufferHandle(), slot * SLOT_BYTES)) {
            pending[slot] = true;
        }
    }

    /**
     * Folds the sample {@code slot} recorded on its previous frame into the
     * frame state. Called at the head of {@code executeFrame} for the current
     * slot, before the frame's uniform packing reads the state.
     */
    void pollSample(int slot, ShaderFrameState state) {
        if (!pending[slot]) {
            return;
        }
        pending[slot] = false;
        float sample = readback.mapped().get(ValueLayout.JAVA_FLOAT, slot * SLOT_BYTES);
        applySample(smoothing, sample, state);
    }

    /**
     * The value path of {@link #pollSample}, separated from the buffer read
     * so the frame-state connection is testable without a device: fold
     * {@code sample} into the series and publish the smoothed value.
     */
    static void applySample(CenterDepthSmoothing smoothing, float sample, ShaderFrameState state) {
        smoothing.update(sample, state.frameTime, HALF_LIFE_SECONDS);
        if (smoothing.initialized()) {
            state.centerDepthSmooth = smoothing.value();
        }
        lastPublishedValue = state.centerDepthSmooth;
    }

    @Override
    public void close() {
        readback.close();
    }
}
