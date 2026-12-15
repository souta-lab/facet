package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.FacetDebugFlags;

import java.util.Arrays;
import java.util.Locale;

/**
 * Stage-overlap timestamp instrument for the Pipelined Render Thread prototype.
 *
 * <p>Records per-frame wall-clock intervals ({@code System.nanoTime()}) for the main thread stage
 * and the Render Worker Thread recording stage, then derives:
 * <ul>
 *   <li>{@code serialSum = mainDur + workerDur} (hypothetical purely serial total)</li>
 *   <li>{@code wallSpan = max(mainEnd, workerEnd) - min(mainStart, workerStart)} (actual wall span)</li>
 *   <li>{@code overlap = max(0, min(mainEnd, workerEnd) - max(mainStart, workerStart))} (true concurrent overlap)</li>
 *   <li>{@code joinWait} (main thread stall awaiting worker completion)</li>
 * </ul>
 *
 * <p>Opt-in via {@code -Dfacet.debug.probes=facet.vulkan.pipelineOverlapTimings} or automatically
 * armed when {@code -Dfacet.debug.probes=facet.vulkan.terrainWorkerProto} is explicitly set in
 * the probe list. Off by default with zero overhead on the production path: the terrain worker
 * itself defaults on (issue #1773), but this instrument arms only on an explicit probe token,
 * never from the worker's default alone.
 */
public final class PipelineOverlapTimings {

    public static final boolean ENABLED =
            FacetDebugFlags.probeBool("facet.vulkan.pipelineOverlapTimings")
                    || FacetDebugFlags.probeBool("facet.vulkan.terrainWorkerProto")
                    || FacetDebugFlags.probeBool("facet.vulkan.packWorkerStage1");

    private static final int WINDOW_FRAMES = 60;
    private static final int RING_CAPACITY = 512;

    /** Immutable per-frame stage overlap sample, derived purely from wall-clock timestamps. */
    public record Sample(
            long frameId,
            long mainStartNanos,
            long mainEndNanos,
            long workerStartNanos,
            long workerEndNanos,
            long joinWaitNanos,
            long mainDurNanos,
            long workerDurNanos,
            long serialSumNanos,
            long wallSpanNanos,
            long overlapNanos) {

        public static Sample fromTimestamps(long frameId,
                                            long mainStartNanos, long mainEndNanos,
                                            long workerStartNanos, long workerEndNanos,
                                            long joinWaitNanos) {
            long mainDur = Math.max(0L, mainEndNanos - mainStartNanos);
            long workerDur = Math.max(0L, workerEndNanos - workerStartNanos);
            long serialSum = mainDur + workerDur;
            long spanStart = Math.min(mainStartNanos, workerStartNanos);
            long spanEnd = Math.max(mainEndNanos, workerEndNanos);
            long wallSpan = Math.max(0L, spanEnd - spanStart);
            long overlapStart = Math.max(mainStartNanos, workerStartNanos);
            long overlapEnd = Math.min(mainEndNanos, workerEndNanos);
            long overlap = Math.max(0L, overlapEnd - overlapStart);
            long safeJoinWait = Math.max(0L, joinWaitNanos);
            return new Sample(frameId, mainStartNanos, mainEndNanos,
                    workerStartNanos, workerEndNanos, safeJoinWait,
                    mainDur, workerDur, serialSum, wallSpan, overlap);
        }

        /** Fraction of the shorter stage that overlapped concurrently, in [0.0, 1.0]. */
        public double overlapRatio() {
            long shorter = Math.min(mainDurNanos, workerDurNanos);
            if (shorter <= 0L) {
                return 0.0;
            }
            return Math.min(1.0, (double) overlapNanos / (double) shorter);
        }
    }

    /** Percentile summary over a window of samples (in nanoseconds). */
    public record Summary(
            int sampleCount,
            long totalFrames,
            long mainP50, long mainP95, long mainP99,
            long workerP50, long workerP95, long workerP99,
            long serialSumP50, long serialSumP95, long serialSumP99,
            long wallSpanP50, long wallSpanP95, long wallSpanP99,
            long overlapP50, long overlapP95, long overlapP99,
            long joinWaitP50, long joinWaitP95, long joinWaitP99) {

        public String formatLine(String tag) {
            return String.format(Locale.ROOT,
                    "[Facet] %s frames=%d window=%d ms[main=%s worker=%s serialSum=%s wallSpan=%s overlap=%s joinWait=%s]",
                    tag, totalFrames, sampleCount,
                    triple(mainP50, mainP95, mainP99),
                    triple(workerP50, workerP95, workerP99),
                    triple(serialSumP50, serialSumP95, serialSumP99),
                    triple(wallSpanP50, wallSpanP95, wallSpanP99),
                    triple(overlapP50, overlapP95, overlapP99),
                    triple(joinWaitP50, joinWaitP95, joinWaitP99));
        }

        private static String triple(long p50, long p95, long p99) {
            return String.format(Locale.ROOT, "%.3f/%.3f/%.3f",
                    p50 / 1_000_000.0, p95 / 1_000_000.0, p99 / 1_000_000.0);
        }
    }

    private static final PipelineOverlapTimings GLOBAL = new PipelineOverlapTimings();

    private final long[] mainRing = new long[RING_CAPACITY];
    private final long[] workerRing = new long[RING_CAPACITY];
    private final long[] serialSumRing = new long[RING_CAPACITY];
    private final long[] wallSpanRing = new long[RING_CAPACITY];
    private final long[] overlapRing = new long[RING_CAPACITY];
    private final long[] joinWaitRing = new long[RING_CAPACITY];
    private final long[] scratch = new long[RING_CAPACITY];

    private int cursor;
    private int count;
    private long totalFrames;

    public static PipelineOverlapTimings global() {
        return GLOBAL;
    }

    public static boolean enabled() {
        return ENABLED;
    }

    /** Records one completed frame sample and prints a periodic window line when enabled. */
    public synchronized Sample record(long frameId,
                                      long mainStartNanos, long mainEndNanos,
                                      long workerStartNanos, long workerEndNanos,
                                      long joinWaitNanos,
                                      boolean emitStdout) {
        Sample s = Sample.fromTimestamps(frameId, mainStartNanos, mainEndNanos,
                workerStartNanos, workerEndNanos, joinWaitNanos);
        int slot = cursor;
        mainRing[slot] = s.mainDurNanos();
        workerRing[slot] = s.workerDurNanos();
        serialSumRing[slot] = s.serialSumNanos();
        wallSpanRing[slot] = s.wallSpanNanos();
        overlapRing[slot] = s.overlapNanos();
        joinWaitRing[slot] = s.joinWaitNanos();
        cursor = (slot + 1) % RING_CAPACITY;
        if (count < RING_CAPACITY) {
            count++;
        }
        totalFrames++;
        if (emitStdout && (totalFrames % WINDOW_FRAMES == 0L)) {
            Summary win = summarizeLast(Math.min(WINDOW_FRAMES, count));
            System.out.println(win.formatLine("FACET_PIPELINE_OVERLAP"));
        }
        return s;
    }

    public synchronized Summary summarizeAll() {
        return summarizeLast(count);
    }

    public synchronized Summary summarizeLast(int n) {
        int take = Math.max(0, Math.min(n, count));
        if (take == 0) {
            return new Summary(0, totalFrames,
                    0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        long[] mainP = percentiles(mainRing, take);
        long[] workerP = percentiles(workerRing, take);
        long[] serialP = percentiles(serialSumRing, take);
        long[] wallP = percentiles(wallSpanRing, take);
        long[] overlapP = percentiles(overlapRing, take);
        long[] joinP = percentiles(joinWaitRing, take);
        return new Summary(take, totalFrames,
                mainP[0], mainP[1], mainP[2],
                workerP[0], workerP[1], workerP[2],
                serialP[0], serialP[1], serialP[2],
                wallP[0], wallP[1], wallP[2],
                overlapP[0], overlapP[1], overlapP[2],
                joinP[0], joinP[1], joinP[2]);
    }

    public synchronized void reset() {
        cursor = 0;
        count = 0;
        totalFrames = 0L;
    }

    private long[] percentiles(long[] ring, int take) {
        int start = (cursor - take + RING_CAPACITY) % RING_CAPACITY;
        for (int i = 0; i < take; i++) {
            scratch[i] = ring[(start + i) % RING_CAPACITY];
        }
        Arrays.sort(scratch, 0, take);
        return new long[] {
                scratch[(int) ((take - 1L) * 50L / 100L)],
                scratch[(int) ((take - 1L) * 95L / 100L)],
                scratch[(int) ((take - 1L) * 99L / 100L)]
        };
    }
}
