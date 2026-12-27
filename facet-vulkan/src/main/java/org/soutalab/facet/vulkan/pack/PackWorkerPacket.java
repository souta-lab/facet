/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.vulkan.terrain.lane1.PackTerrainSnapshot;

import java.util.Objects;

/**
 * Immutable per-frame packet handed from the main thread to {@link PackRenderWorker} for
 * Stage 1 {@code packRecord} pipelining (default OFF behind
 * {@code -Dfacet.debug.probes=facet.vulkan.packWorkerStage1}).
 *
 * <p>Carries zero live {@code TerrainWorld}, {@code TerrainSectionStore}, {@code PackFrameSink},
 * or {@code DirectGlFrameBridge} references: all mutable main-thread inputs are frozen into
 * {@link PackFrameEnvironmentSnapshot}, {@link PackTerrainSnapshot}, and
 * {@link PackDepthSeedSnapshot} before enqueue.
 */
public final class PackWorkerPacket {

    public final long frameId;
    public final int frameSlot;
    public final FrameContext frameContext;
    public final PackFrameEnvironmentSnapshot environment;
    public final PackTerrainSnapshot terrainSnapshot;
    public final PackDepthSeedSnapshot depthSeedSnapshot;
    public final boolean requiresSynchronousDrain;
    /**
     * Frame-boundary frozen deep copy of the pack's {@code ShaderFrameState}
     * ({@link org.soutalab.facet.shader.uniforms.ShaderFrameState#deepCopy()}), or null when
     * the producer had no compiled pack state to freeze. The worker-side executor reads only
     * this copy, never the live single mutable instance the next frame's feeder refills.
     */
    public final org.soutalab.facet.shader.uniforms.ShaderFrameState frameState;

    public PackWorkerPacket(
            long frameId,
            int frameSlot,
            FrameContext frameContext,
            PackFrameEnvironmentSnapshot environment,
            PackTerrainSnapshot terrainSnapshot,
            PackDepthSeedSnapshot depthSeedSnapshot) {
        this(frameId, frameSlot, frameContext, environment, terrainSnapshot,
                depthSeedSnapshot, null);
    }

    public PackWorkerPacket(
            long frameId,
            int frameSlot,
            FrameContext frameContext,
            PackFrameEnvironmentSnapshot environment,
            PackTerrainSnapshot terrainSnapshot,
            PackDepthSeedSnapshot depthSeedSnapshot,
            org.soutalab.facet.shader.uniforms.ShaderFrameState frameState) {
        this.frameId = frameId;
        this.frameSlot = frameSlot;
        this.frameContext = Objects.requireNonNull(frameContext, "frameContext");
        this.environment = Objects.requireNonNull(environment, "environment");
        // The packet carries the frame's identity three times: its own
        // frameId/frameSlot (the outcome, batch and timings are filed
        // under them), the frameContext the worker records from, and
        // the terrain snapshot's own frameId/frameSlot (captured for
        // that frame's slot). Nothing checked they agree, so a packet
        // frozen from mismatched pieces recorded one frame's context
        // and terrain and settled it as another frame. Refuse the
        // desync where the packet freezes; the sole producer passes
        // the seat's one frameId/frameSlot to all three.
        if (frameContext.frameId() != frameId) {
            throw new IllegalArgumentException(
                    "pack worker packet frameContext names frame " + frameContext.frameId()
                            + " but the packet names frame " + frameId);
        }
        if (terrainSnapshot != null
                && (terrainSnapshot.frameId() != frameId
                        || terrainSnapshot.frameSlot() != frameSlot)) {
            throw new IllegalArgumentException(
                    "pack worker packet terrain snapshot names frame "
                            + terrainSnapshot.frameId() + " slot " + terrainSnapshot.frameSlot()
                            + " but the packet names frame " + frameId + " slot " + frameSlot);
        }
        this.terrainSnapshot = terrainSnapshot;
        this.depthSeedSnapshot = depthSeedSnapshot != null
                ? depthSeedSnapshot : PackDepthSeedSnapshot.NONE;
        this.requiresSynchronousDrain = this.depthSeedSnapshot.requiresSynchronousDrain();
        this.frameState = frameState;
    }
}
