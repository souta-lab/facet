package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.vulkan.PeriodicLog;

/**
 * Permanent per-pass terrain vertex-invocation census (S-2 instrument gap,
 * SHADOW-CENSUS-1205 section 1): the index4 landing (terrain quads at 4 vertices
 * instead of the non-indexed 6) is in main by lineage, but no permanent
 * instrument could read out the vertex invocations of one pass, so the x4 / x6
 * question stayed unmeasurable in the formal G4 legs. This census counts, in
 * the {@code DrawCounters} shape (plain longs, unconditional notes, a periodic
 * {@code FACET_*} line), exactly what the host submits:
 *
 * <ul>
 *   <li><b>sink vertices / commands</b> - at {@code Lane1TerrainFrontend.sinkDraw},
 *       the one seat every CPU-staged terrain command passes through (indirect
 *       staging and the direct fallback alike, main and shadow kinds alike):
 *       the sum of the packed commands' {@code indexCount}s. For an indexed
 *       draw the index count IS the vertex-shader invocation count, so this is
 *       the shadow pass's vertex invocations as submitted, split from the main
 *       pass's at the same seat.</li>
 *   <li><b>stage quads</b> - at {@code TerrainDrawStage}'s CPU-path emission
 *       (the {@code Lane1SinkTrace.noteCpuPass} seat): the quads behind those
 *       commands. {@code shadowVertices / shadowQuads} is the measured
 *       vertices-per-quad of the shadow pass: 4 under index4, 6 without it.
 *       That ratio is the S-2 verdict.</li>
 *   <li><b>GPU-cull draws</b> - at {@code drawPass}'s
 *       {@code vkCmdDrawIndexedIndirectCount} issuances: the commands there are
 *       generated on the GPU, so their vertex counts are NOT host-visible and
 *       are deliberately not estimated. The line carries the issuance count so
 *       a leg reading a window knows whether the CPU-path numbers cover the
 *       whole shadow pass (delta 0) or only part of it.</li>
 * </ul>
 *
 * The notes are unconditional like {@code BackendCallCounters}' Lane 3 sink
 * counters: a handful of long adds per draw group on the render thread, no
 * branch a leg has to arm. Only the printing is gated, by {@link PeriodicLog},
 * in the {@code FACET_DRAWS} cadence and shape (every 200th frame, cumulative
 * totals plus the per-frame delta of the headline number).
 */
public final class ShadowVertexCensus {

    private static long sinkShadowVertices;
    private static long sinkShadowCommands;
    private static long sinkMainVertices;
    private static long sinkMainCommands;
    private static long stageShadowQuads;
    private static long stageShadowCommands;
    private static long stageMainQuads;
    private static long gpuCullShadowDraws;
    private static long gpuCullMainDraws;

    private static long lastReportedShadowVertices;
    private static long lastReportedFrame = -1L;

    private ShadowVertexCensus() {
    }

    /**
     * Sink seat: one {@code sinkDraw} call submitted {@code commands} terrain
     * commands whose index counts sum to {@code vertices} vertex invocations,
     * for the shadow pass when {@code shadow} holds, the main pass otherwise.
     */
    public static void noteSinkDraw(boolean shadow, int commands, long vertices) {
        if (shadow) {
            sinkShadowCommands += commands;
            sinkShadowVertices += vertices;
        } else {
            sinkMainCommands += commands;
            sinkMainVertices += vertices;
        }
    }

    /**
     * Draw stage seat: one CPU-path pass emission of {@code commands} commands
     * covering {@code quads} quads (the {@code noteCpuPass} seat's numbers).
     */
    public static void noteStagePass(boolean shadow, int commands, long quads) {
        if (shadow) {
            stageShadowCommands += commands;
            stageShadowQuads += quads;
        } else {
            stageMainQuads += quads;
        }
    }

    /**
     * GPU-cull seat: one {@code vkCmdDrawIndexedIndirectCount} issuance. The
     * vertex volume behind it is GPU-generated and not host-visible; only the
     * issuance is counted, so the report can state its own coverage.
     */
    public static void noteGpuCullDraw(boolean shadow) {
        if (shadow) {
            gpuCullShadowDraws++;
        } else {
            gpuCullMainDraws++;
        }
    }

    public static long shadowVertices() {
        return sinkShadowVertices;
    }

    public static long shadowCommands() {
        return sinkShadowCommands;
    }

    public static long shadowQuads() {
        return stageShadowQuads;
    }

    public static long mainVertices() {
        return sinkMainVertices;
    }

    public static long gpuCullShadowDraws() {
        return gpuCullShadowDraws;
    }

    /**
     * Prints the census when due, in the {@code FACET_DRAWS} cadence and shape.
     *
     * @param frameId the frame the count belongs to
     */
    public static void reportIfDue(long frameId) {
        if (!PeriodicLog.enabled() || frameId <= 0L || frameId % 200L != 0L || frameId == lastReportedFrame) {
            return;
        }
        long frames = lastReportedFrame <= 0L ? frameId : frameId - lastReportedFrame;
        long delta = sinkShadowVertices - lastReportedShadowVertices;
        String line = formatLine(frameId, frames, delta);
        lastReportedShadowVertices = sinkShadowVertices;
        lastReportedFrame = frameId;
        System.out.println(line);
    }

    /** The report line. Pure in its arguments and the current counters. */
    static String formatLine(long frameId, long frames, long shadowVertexDelta) {
        return "[Facet] FACET_PASS_VERTICES frame=" + frameId
                + " shadowVertices=" + sinkShadowVertices
                + " shadowCommands=" + sinkShadowCommands
                + " shadowQuads=" + stageShadowQuads
                + " shadowStageCommands=" + stageShadowCommands
                + " mainVertices=" + sinkMainVertices
                + " mainCommands=" + sinkMainCommands
                + " mainQuads=" + stageMainQuads
                + " gpuCullShadowDraws=" + gpuCullShadowDraws
                + " gpuCullMainDraws=" + gpuCullMainDraws
                + " shadowPerFrame=" + (frames > 0 ? (shadowVertexDelta / frames) : 0);
    }

    /** Test seam only: production code never calls this. */
    static void resetForTest() {
        sinkShadowVertices = 0L;
        sinkShadowCommands = 0L;
        sinkMainVertices = 0L;
        sinkMainCommands = 0L;
        stageShadowQuads = 0L;
        stageShadowCommands = 0L;
        stageMainQuads = 0L;
        gpuCullShadowDraws = 0L;
        gpuCullMainDraws = 0L;
        lastReportedShadowVertices = 0L;
        lastReportedFrame = -1L;
    }
}
