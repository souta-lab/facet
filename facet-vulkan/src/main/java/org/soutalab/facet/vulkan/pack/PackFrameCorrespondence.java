/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.soutalab.facet.core.DebugProps;

/**
 * The frame correspondence read Q9-6 requires for proving a pack frame reached the
 * screen: the executor notes each pack frame's stage outcomes under its frame ID,
 * and the present path completes the record for the frame it presents - the same
 * frame ID, the swapchain generation and image index it presented on, and whether
 * the presented input was the pack frame's final output or the normal path (no pack
 * frame recorded for that ID, or its final stage never ran). The branch counters
 * (per-stage executions, final-stage skips, pack vs normal presents) accumulate
 * whether or not the per-frame line is printed, and ride the executor's diagnostics
 * summary, so a leg reads the totals even with the line off.
 * <p>
 * The per-frame {@code FACET_PACK_FRAME} line is behind
 * {@code -Dfacet.vulkan.packFrameCorrespondence=true} (default off): one line per
 * presented frame is a flood outside a leg, and the counters are the always-on part.
 * Pending stage records are bounded (the eldest are dropped past the cap): a frame
 * whose present never arrives cannot grow the map without limit.
 */
public final class PackFrameCorrespondence {

    static final boolean PRINT =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.packFrameCorrespondence");

    private static final int PENDING_CAP = 256;
    private static final Map<Long, String> PENDING = new LinkedHashMap<>();
    private static final AtomicLong EXEC_STARTED = new AtomicLong();
    private static final AtomicLong PACK_FRAMES = new AtomicLong();
    private static final AtomicLong STAGE_BEGIN = new AtomicLong();
    private static final AtomicLong STAGE_SHADOW = new AtomicLong();
    private static final AtomicLong STAGE_GBUFFERS = new AtomicLong();
    private static final AtomicLong STAGE_DEFERRED = new AtomicLong();
    private static final AtomicLong STAGE_COMPOSITE = new AtomicLong();
    private static final AtomicLong STAGE_FINAL = new AtomicLong();
    private static final AtomicLong FINAL_SKIPPED = new AtomicLong();
    private static final AtomicLong PRESENT_PACK = new AtomicLong();
    private static final AtomicLong PRESENT_NORMAL = new AtomicLong();
    private static final AtomicLong PRESENT_TOTAL = new AtomicLong();

    private PackFrameCorrespondence() {
    }

    /**
     * Notes one executed pack frame: the stage names that ran, in order, and whether
     * this frame's final stage was skipped (its output never written).
     */
    public static void notePackFrame(long frameId, List<String> stagesRan, boolean finalSkipped) {
        PACK_FRAMES.incrementAndGet();
        for (String stage : stagesRan) {
            switch (stage) {
                case "begin" -> STAGE_BEGIN.incrementAndGet();
                case "shadow" -> STAGE_SHADOW.incrementAndGet();
                case "gbuffers" -> STAGE_GBUFFERS.incrementAndGet();
                case "deferred" -> STAGE_DEFERRED.incrementAndGet();
                case "composite" -> STAGE_COMPOSITE.incrementAndGet();
                case "final" -> STAGE_FINAL.incrementAndGet();
                default -> {
                }
            }
        }
        if (finalSkipped) {
            FINAL_SKIPPED.incrementAndGet();
        }
        synchronized (PENDING) {
            PENDING.put(frameId, String.join(",", stagesRan) + (finalSkipped ? ",finalSkipped" : ""));
            while (PENDING.size() > PENDING_CAP) {
                Long eldest = PENDING.keySet().iterator().next();
                PENDING.remove(eldest);
            }
        }
    }

    /**
     * Completes the correspondence for one present: {@code frameId} is the frame
     * whose work was last queued (the frame this present shows), and the presented
     * input counts as the pack's when a pack frame with a completed final stage is
     * on record for it.
     */
    public static void notePresent(long frameId, long swapGeneration, int imageIndex, boolean presented) {
        PRESENT_TOTAL.incrementAndGet();
        String stages = null;
        synchronized (PENDING) {
            stages = PENDING.remove(frameId);
            PENDING.keySet().removeIf(id -> id < frameId);
        }
        boolean packInput = stages != null && stages.contains("final") && !stages.contains("finalSkipped");
        if (presented) {
            if (packInput) {
                PRESENT_PACK.incrementAndGet();
            } else {
                PRESENT_NORMAL.incrementAndGet();
            }
        }
        if (PRINT) {
            System.out.println("[Facet] FACET_PACK_FRAME frame=" + frameId
                    + " swapGen=" + swapGeneration + " image=" + imageIndex
                    + " presented=" + presented
                    + " presentInput=" + (packInput ? "pack" : "normal")
                    + " stages=[" + (stages == null ? "none" : stages) + "]"
                    + " counters=[" + summary() + "]");
        }
    }

    /**
     * Notes one executor entry that passed the extent gate and reached the head of
     * its recording: the started half of the started/completed pair whose completed
     * half is {@link #packFrames()} (diagnosis PACK-ON-ABORT-DIAGNOSIS-2026-11-29
     * section 7.3). The difference opens only for an execution that began recording
     * and never completed it - the native-death shape the pair exists to separate
     * from an executor that was never entered at all.
     */
    public static void noteExecStarted() {
        EXEC_STARTED.incrementAndGet();
    }

    /** Executor entries that began recording (the VERIFY line's {@code packExecStarted}). */
    public static long execStarted() {
        return EXEC_STARTED.get();
    }

    /** Pack frames executed (the VERIFY line's {@code packFrames}). */
    public static long packFrames() {
        return PACK_FRAMES.get();
    }

    /** Pack frames whose final stage was skipped (the VERIFY line's {@code finalSkipped}). */
    public static long finalSkipped() {
        return FINAL_SKIPPED.get();
    }

    /** Presents whose input was a pack frame's final output (the VERIFY line's {@code presentPack}). */
    public static long presentPack() {
        return PRESENT_PACK.get();
    }

    /** Presents whose input was the normal path (the VERIFY line's {@code presentNormal}). */
    public static long presentNormal() {
        return PRESENT_NORMAL.get();
    }

    /** {@return the branch counters, for diagnostics summaries}. */
    public static String summary() {
        return "packExecStarted=" + EXEC_STARTED.get()
                + " packFrames=" + PACK_FRAMES.get()
                + " begin=" + STAGE_BEGIN.get()
                + " shadow=" + STAGE_SHADOW.get()
                + " gbuffers=" + STAGE_GBUFFERS.get()
                + " deferred=" + STAGE_DEFERRED.get()
                + " composite=" + STAGE_COMPOSITE.get()
                + " final=" + STAGE_FINAL.get()
                + " finalSkipped=" + FINAL_SKIPPED.get()
                + " presentPack=" + PRESENT_PACK.get()
                + " presentNormal=" + PRESENT_NORMAL.get()
                + " presents=" + PRESENT_TOTAL.get();
    }
}
