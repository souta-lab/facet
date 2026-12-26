package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.shader.TerrainPassKind;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable frame packet handed from the main thread to {@link TerrainRenderWorker}.
 *
 * <p>Holds ONLY copied value data and pre-resolved Vulkan handles (no live Minecraft, GL,
 * {@code TerrainWorld}, {@code TerrainSectionStore}, {@code SlotView}, or mutable frontend
 * references). Arrays are defensively cloned at construction so the main thread can
 * immediately reuse its scratch arrays for subsequent layers or Frame N+1 without racing
 * the worker thread. The single exception is {@link #adoptingPushConstants}, where the
 * caller transfers ownership of a freshly created push-constants array it never reuses.
 */
public final class TerrainWorkerPacket {

    public final long frameId;
    public final int frameSlot;
    public final int kindOrdinal;
    public final TerrainPassKind kind;

    // Dynamic rendering secondary-buffer inheritance state
    public final int colorFormat;
    public final int depthFormat;
    public final boolean hasStencil;

    // Viewport / dynamic state snapshot
    public final int viewportX;
    public final int viewportY;
    public final int viewportWidth;
    public final int viewportHeight;
    public final boolean flipFrontFace;
    public final int frontFaceCwOrCcw;
    public final boolean shadingRateSupported;

    // Pre-resolved Vulkan handles (read-only on worker; lifetime gated by slot fence)
    public final long pipelineLayout;
    public final long axisPipeline;
    public final long generalPipeline;
    public final long axisDescriptorSet;
    public final long generalDescriptorSet;
    public final long axisIndexBuffer;
    public final int axisIndexType;
    public final long generalIndexBuffer;
    public final int generalIndexType;

    // Immutable push-constant bytes (snapshot copy of writePushConstants)
    private final byte[] pushConstants;

    // Immutable CPU-emitted terrain draw payload: 4 ints per command
    // [indexCount, firstQuad, slot, generalFlag]
    private final int[] packedCommands;
    public final int commandCount;

    // Main-thread handoff timestamp for overlap telemetry
    public final long enqueueNanos;

    public TerrainWorkerPacket(
            long frameId,
            int frameSlot,
            int kindOrdinal,
            TerrainPassKind kind,
            int colorFormat,
            int depthFormat,
            boolean hasStencil,
            int viewportX,
            int viewportY,
            int viewportWidth,
            int viewportHeight,
            boolean flipFrontFace,
            int frontFaceCwOrCcw,
            boolean shadingRateSupported,
            long pipelineLayout,
            long axisPipeline,
            long generalPipeline,
            long axisDescriptorSet,
            long generalDescriptorSet,
            long axisIndexBuffer,
            int axisIndexType,
            long generalIndexBuffer,
            int generalIndexType,
            byte[] pushConstants,
            int[] packedCommands,
            int commandCount,
            long enqueueNanos) {
        this(pushConstants, packedCommands, commandCount, enqueueNanos, false,
                frameId, frameSlot, kindOrdinal, kind, colorFormat, depthFormat, hasStencil,
                viewportX, viewportY, viewportWidth, viewportHeight, flipFrontFace,
                frontFaceCwOrCcw, shadingRateSupported, pipelineLayout, axisPipeline,
                generalPipeline, axisDescriptorSet, generalDescriptorSet, axisIndexBuffer,
                axisIndexType, generalIndexBuffer, generalIndexType);
    }

    /**
     * Ownership-transferring variant of the public constructor: the caller hands over a
     * push-constants array it created for this packet alone and never touches again, so
     * the packet adopts it instead of cloning it (saves one 128-byte array copy per
     * packet on the terrain worker path). The packed-commands array is still copied,
     * because its callers pass a reusable scratch buffer. Callers that keep or reuse
     * their push-constants array must use the public constructor, which keeps the
     * defensive clone.
     */
    public static TerrainWorkerPacket adoptingPushConstants(
            long frameId,
            int frameSlot,
            int kindOrdinal,
            TerrainPassKind kind,
            int colorFormat,
            int depthFormat,
            boolean hasStencil,
            int viewportX,
            int viewportY,
            int viewportWidth,
            int viewportHeight,
            boolean flipFrontFace,
            int frontFaceCwOrCcw,
            boolean shadingRateSupported,
            long pipelineLayout,
            long axisPipeline,
            long generalPipeline,
            long axisDescriptorSet,
            long generalDescriptorSet,
            long axisIndexBuffer,
            int axisIndexType,
            long generalIndexBuffer,
            int generalIndexType,
            byte[] pushConstants,
            int[] packedCommands,
            int commandCount,
            long enqueueNanos) {
        return new TerrainWorkerPacket(pushConstants, packedCommands, commandCount,
                enqueueNanos, true,
                frameId, frameSlot, kindOrdinal, kind, colorFormat, depthFormat, hasStencil,
                viewportX, viewportY, viewportWidth, viewportHeight, flipFrontFace,
                frontFaceCwOrCcw, shadingRateSupported, pipelineLayout, axisPipeline,
                generalPipeline, axisDescriptorSet, generalDescriptorSet, axisIndexBuffer,
                axisIndexType, generalIndexBuffer, generalIndexType);
    }

    private TerrainWorkerPacket(
            byte[] pushConstants,
            int[] packedCommands,
            int commandCount,
            long enqueueNanos,
            boolean adoptPushConstants,
            long frameId,
            int frameSlot,
            int kindOrdinal,
            TerrainPassKind kind,
            int colorFormat,
            int depthFormat,
            boolean hasStencil,
            int viewportX,
            int viewportY,
            int viewportWidth,
            int viewportHeight,
            boolean flipFrontFace,
            int frontFaceCwOrCcw,
            boolean shadingRateSupported,
            long pipelineLayout,
            long axisPipeline,
            long generalPipeline,
            long axisDescriptorSet,
            long generalDescriptorSet,
            long axisIndexBuffer,
            int axisIndexType,
            long generalIndexBuffer,
            int generalIndexType) {
        this.frameId = frameId;
        this.frameSlot = frameSlot;
        // The packet carries the pass kind twice, as the enum and as its
        // ordinal, and the worker indexes its per-kind secondary buffers
        // by the ordinal (clamped) alone. A packet whose two copies
        // disagree -- or whose kind is missing -- froze that disagreement
        // in unnamed and recorded into another pass's buffer. Refuse it
        // where the packet freezes instead.
        Objects.requireNonNull(kind, "A terrain worker packet needs its pass kind");
        if (kindOrdinal != kind.ordinal()) {
            throw new IllegalArgumentException(
                    "A terrain worker packet's kindOrdinal must name its kind: kind="
                            + kind + " (ordinal " + kind.ordinal() + ") but kindOrdinal="
                            + kindOrdinal);
        }
        this.kindOrdinal = kindOrdinal;
        this.kind = kind;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        this.hasStencil = hasStencil;
        this.viewportX = viewportX;
        this.viewportY = viewportY;
        this.viewportWidth = viewportWidth;
        this.viewportHeight = viewportHeight;
        this.flipFrontFace = flipFrontFace;
        this.frontFaceCwOrCcw = frontFaceCwOrCcw;
        this.shadingRateSupported = shadingRateSupported;
        this.pipelineLayout = pipelineLayout;
        this.axisPipeline = axisPipeline;
        this.generalPipeline = generalPipeline;
        this.axisDescriptorSet = axisDescriptorSet;
        this.generalDescriptorSet = generalDescriptorSet;
        this.axisIndexBuffer = axisIndexBuffer;
        this.axisIndexType = axisIndexType;
        this.generalIndexBuffer = generalIndexBuffer;
        this.generalIndexType = generalIndexType;
        this.pushConstants = pushConstants == null ? new byte[0]
                : adoptPushConstants ? pushConstants : pushConstants.clone();
        int len = Math.max(0, commandCount) * 4;
        if (packedCommands == null || len == 0) {
            this.packedCommands = new int[0];
            this.commandCount = 0;
        } else {
            int clamped = Math.min(len, packedCommands.length);
            this.packedCommands = Arrays.copyOf(packedCommands, clamped);
            this.commandCount = clamped / 4;
        }
        this.enqueueNanos = enqueueNanos;
    }

    public int pushConstantsLength() {
        return pushConstants.length;
    }

    public byte pushConstantByte(int index) {
        return pushConstants[index];
    }

    public void copyPushConstantsTo(byte[] dest) {
        System.arraycopy(pushConstants, 0, dest, 0, pushConstants.length);
    }

    public int packedInt(int index) {
        return packedCommands[index];
    }

    public int packedLength() {
        return packedCommands.length;
    }
}
