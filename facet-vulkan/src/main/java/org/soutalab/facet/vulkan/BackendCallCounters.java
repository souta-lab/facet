package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

/**
 * The common counters the RenderBackend adoption gate (REV2 §4.2 item 3, gate G2) reads in one
 * shape: how many calls enter through the stub's dispatch and how much CPU time they take, how
 * many explicit barriers the frame records and how many times the render target switches. The
 * current form is wired here; a form with a single backend seam (a {@code RenderBackend}
 * implementation) records into the same line shape from its own boundary, so a breakdown run
 * prints the same line for either form and the numbers sit side by side without translation.
 *
 * <p>The counting contract, which an Arm B wiring must match event for event:
 * <ul>
 *   <li>{@code stubDispatchCalls} / {@code stubDispatchNanos}: one per call entering through the
 *   GLSM stub's uniform dispatch (the stub's dispatch / legacyDispatch), timed
 *   entry to return - the calls that arrive as native function pointers (FFM upcalls and libffi
 *   trampolines). Measured limit, stated plainly so nobody reads this key as the GL call volume:
 *   on the BSL pack scene (2026-11-27, agera) it counted 8 calls in the first 200 frames and none
 *   after, because that scene's mod GL arrives through the stub's Java method surface, which has
 *   no single entry point to count at. The Java-surface volume on the current form is carried by
 *   the existing GLSM census counters ({@code windowRecords}, the flush site counts, the draw
 *   counters). Where a real single seam exists - a {@code RenderBackend} interface's method
 *   invocations - the same shape of key at that seam is the exact call count, and that is where a
 *   future arm records it; this class's dispatch keys stay what they measure.</li>
 *   <li>{@code explicitBarriers}: one per {@code vkCmdPipelineBarrier} recorded into a frame
 *   command buffer, counted at the call site. Every call site in this module is wired (the G0 sweep
 *   is grep-verifiable: one {@code noteBarrier} per {@code vkCmdPipelineBarrier} invocation outside
 *   imports and comments), so the key covers the whole module on Arm A; Arm B counts at its own
 *   call sites the same way.</li>
 *   <li>{@code fboSwitches}: one per {@code vkCmdBeginRendering} - the point where the bound
 *   framebuffer actually changes - wired at every render-pass begin in the module the same way.</li>
 * </ul>
 *
 * <p>The counters are a measurement instrument, live exactly when the measurement family is: the
 * pass-timing report or the frame budget is enabled, or {@code -Dfacet.backendCounters=true} asks
 * for them alone. While disabled every hook is one static-final branch the JIT folds away, so an
 * instrument-OFF run - the runs the G2 verdict is taken from - pays nothing. Plain longs, as in
 * {@link DrawCounters}: the stub's dispatch gate serialises callers and the recording path is the
 * render thread, so the writers are effectively single-threaded.
 */
public final class BackendCallCounters {

    private static final boolean ENABLED = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.backendCounters")
            || GpuPassTimingReport.enabled() || FrameBudgetTimings.enabled();

    private static long calls;
    private static long callNanos;
    private static long barriers;
    private static long fboSwitches;

    /**
     * Lane 3 (direct-GL converter) sink calls, counted UNCONDITIONALLY - unlike the family above,
     * these carry the v0.4.0 plan's mechanical boundary proof (Gate G2: in a scene with no
     * direct-GL mod, the {@code DirectGlVulkanSink} call count is exactly 0), so they must be
     * live in every run, instrument family or not. One increment per sink entry point; the sink
     * is the only writer.
     */
    private static long lane3SinkCalls;
    private static long lane3Draws;

    /**
     * U-2 descriptor-resolution stamp outcomes in {@code PackFrameExecutor.bindSet},
     * counted UNCONDITIONALLY like the Lane 3 family: a hit is a cacheable
     * (slot, slice) whose live resolution stamp still equals the snapshot's stamp,
     * so the resolution was skipped; a miss is a cacheable bind whose stamp moved
     * (or was never written), so the full resolution ran. Separating the two is
     * what makes the U-2 stamp's completeness and hit rate measurable at all
     * (q-facet-v040-0371; the pre-existing instruments could not split them).
     */
    private static long u2StampHits;
    private static long u2StampMisses;
    private static long lane3Dispatches;
    private static long lane3DroppedDraws;

    /**
     * Lane 3 excursions: one per {@code DirectGlDispatcher.enterLane3} depth 0&rarr;1 transition,
     * counted unconditionally like the sink counters above (PERF-SCOUT4 V-2). The transition is
     * in exact 1:1 correspondence with the register sync pair the converter pays per outermost
     * dispatch, so this is the per-frame unit the converter tax is charged in. Excursions inside
     * the boot window are filed under {@link #lane3BootExcursions} as well, mirroring
     * {@link #lane3BootOps}.
     */
    private static long lane3Excursions;
    private static long lane3BootExcursions;

    /** The Lane 3 sink entry groups, for the per-op breakdown of {@link #lane3SinkCalls}. */
    public enum Lane3Op {
        TEXTURE, BUFFER, FRAMEBUFFER, SHADER, DRAW, DISPATCH, BARRIER
    }

    private static final long[] lane3Ops = new long[Lane3Op.values().length];
    private static final long[] lane3BootOps = new long[Lane3Op.values().length];

    /**
     * The boot window (frames 0-200: the title / load phase, before the first window report)
     * stays open until the first {@link #reportIfDue(long)} at or past frame 200. Sink calls
     * inside it are filed under {@link #lane3BootOps} as well, so a run separates the fixed
     * boot-phase creations from any steady-state call mechanically instead of by argument.
     */
    private static volatile boolean lane3BootOpen = true;

    private static long lastReportedCalls;
    private static long lastReportedCallNanos;
    private static long lastReportedBarriers;
    private static long lastReportedFboSwitches;
    private static long lastReportedLane3SinkCalls;
    private static long lastReportedLane3Draws;
    private static long lastReportedLane3Dispatches;
    private static long lastReportedLane3DroppedDraws;
    private static long lastReportedLane3Excursions;
    private static long lastReportedU2StampHits;
    private static long lastReportedU2StampMisses;
    private static final long[] lastReportedLane3Ops = new long[Lane3Op.values().length];
    private static long lastReportedFrame = -1L;

    private BackendCallCounters() {
    }

    /** Whether the measurement family is collecting these counters on this run. */
    public static boolean enabled() {
        return ENABLED;
    }

    /**
     * Opens one timed backend call; pair the return value with {@link #noteCallEnd(long)}. Returns
     * {@code 0} while disabled, which the end hook reads as "not collecting" and skips.
     */
    public static long noteCallBegin() {
        return ENABLED ? System.nanoTime() : 0L;
    }

    /** Closes a call opened by {@link #noteCallBegin()} and files its count and elapsed time. */
    public static void noteCallEnd(long beginNanos) {
        if (beginNanos == 0L) {
            return;
        }
        calls++;
        callNanos += System.nanoTime() - beginNanos;
    }

    /** One explicit {@code vkCmdPipelineBarrier} was recorded. */
    public static void noteBarrier() {
        if (ENABLED) {
            barriers++;
        }
    }

    /** One render pass was begun, switching the bound framebuffer. */
    public static void noteFboSwitch() {
        if (ENABLED) {
            fboSwitches++;
        }
    }

    /** One call entered the Lane 3 sink ({@code DirectGlVulkanSink} or one of its op groups). */
    public static void noteLane3SinkCall(Lane3Op op) {
        lane3SinkCalls++;
        lane3Ops[op.ordinal()]++;
        if (lane3BootOpen) {
            lane3BootOps[op.ordinal()]++;
        }
    }

    /** One draw was submitted through the Lane 3 sink. */
    public static void noteLane3Draw() {
        lane3Draws++;
    }

    /** One compute dispatch was submitted through the Lane 3 sink. */
    public static void noteLane3Dispatch() {
        lane3Dispatches++;
    }

    /** One Lane 3 draw arrived while no frame was bound and was dropped (counted, never silent). */
    public static void noteLane3DroppedDraw() {
        lane3DroppedDraws++;
    }

    /**
     * One Lane 3 excursion opened (dispatcher depth 0&rarr;1). Counted whether or not a register
     * is attached: the excursion - and its sync cost on the converter side - exists either way.
     */
    public static void noteLane3Excursion() {
        lane3Excursions++;
        if (lane3BootOpen) {
            lane3BootExcursions++;
        }
    }

    /** The Lane 3 excursion total since boot. */
    public static long lane3Excursions() {
        return lane3Excursions;
    }

    /** The Lane 3 excursions filed under the boot window (frames 0-200). */
    public static long lane3BootExcursions() {
        return lane3BootExcursions;
    }

    /** The Lane 3 excursions after the boot window closed. */
    public static long lane3SteadyExcursions() {
        return lane3Excursions - lane3BootExcursions;
    }

    /** The Lane 3 sink call total since boot - the Gate G2 boundary proof reads this. */
    public static long lane3SinkCalls() {
        return lane3SinkCalls;
    }

    /** The Lane 3 sink call total for one entry group, since boot. */
    public static long lane3SinkCalls(Lane3Op op) {
        return lane3Ops[op.ordinal()];
    }

    /** The Lane 3 sink calls filed under the boot window (frames 0-200) for one entry group. */
    public static long lane3BootSinkCalls(Lane3Op op) {
        return lane3BootOps[op.ordinal()];
    }

    /** The Lane 3 sink calls after the boot window closed, for one entry group. */
    public static long lane3SteadySinkCalls(Lane3Op op) {
        return lane3Ops[op.ordinal()] - lane3BootOps[op.ordinal()];
    }

    /** The Lane 3 submitted-draw total since boot. */
    public static long lane3Draws() {
        return lane3Draws;
    }

    /** One U-2 stamp hit: a cacheable bind skipped its descriptor resolution. */
    public static void noteU2StampHit() {
        u2StampHits++;
    }

    /** One U-2 stamp miss: a cacheable bind re-ran its descriptor resolution. */
    public static void noteU2StampMiss() {
        u2StampMisses++;
    }

    /** The U-2 stamp hit total since boot. */
    public static long u2StampHits() {
        return u2StampHits;
    }

    /** The U-2 stamp miss total since boot. */
    public static long u2StampMisses() {
        return u2StampMisses;
    }

    /** The keys as one space-separated fragment, for a reader that prints its own line. */
    public static String format() {
        return "stubDispatchCalls=" + calls + " stubDispatchNanos=" + callNanos
                + " explicitBarriers=" + barriers + " fboSwitches=" + fboSwitches
                + " lane3SinkCalls=" + lane3SinkCalls + " lane3Draws=" + lane3Draws
                + " lane3Dispatches=" + lane3Dispatches + " lane3DroppedDraws=" + lane3DroppedDraws
                + " u2StampHits=" + u2StampHits + " u2StampMisses=" + u2StampMisses
                + " lane3Excursions=" + lane3Excursions + " lane3BootExcursions=" + lane3BootExcursions
                + " lane3Ops=[" + opBreakdown(lane3Ops) + "]"
                + " lane3BootOps=[" + opBreakdown(lane3BootOps) + "]";
    }

    private static String opBreakdown(long[] counts) {
        StringBuilder out = new StringBuilder();
        Lane3Op[] ops = Lane3Op.values();
        for (int i = 0; i < ops.length; i++) {
            if (i > 0) {
                out.append(' ');
            }
            out.append(ops[i].name().toLowerCase(java.util.Locale.ROOT)).append('=').append(counts[i]);
        }
        return out.toString();
    }

    /**
     * Prints the window's counts every 200 frames, in the same one-line shape as the other periodic
     * instruments: totals recorded since the previous report and the frames they span, so a reader
     * divides by {@code frames} for the per-frame shape the G2 breakdown compares.
     */
    public static void reportIfDue(long frameId) {
        // The boot window closes at the first report boundary at or past frame 200, whether
        // or not the measurement family is collecting: the Lane 3 split must hold in every run.
        if (lane3BootOpen && frameId >= 200L) {
            lane3BootOpen = false;
        }
        if (!ENABLED || frameId <= 0L || frameId % 200L != 0L || frameId == lastReportedFrame) {
            return;
        }
        long frames = lastReportedFrame < 0L ? frameId : frameId - lastReportedFrame;
        StringBuilder line = new StringBuilder("[Facet] FACET_BACKEND_CALLS frame=" + frameId + " frames=" + frames
                + " stubDispatchCalls=" + (calls - lastReportedCalls)
                + " stubDispatchNanos=" + (callNanos - lastReportedCallNanos)
                + " explicitBarriers=" + (barriers - lastReportedBarriers)
                + " fboSwitches=" + (fboSwitches - lastReportedFboSwitches)
                + " lane3SinkCalls=" + (lane3SinkCalls - lastReportedLane3SinkCalls)
                + " lane3Draws=" + (lane3Draws - lastReportedLane3Draws)
                + " lane3Dispatches=" + (lane3Dispatches - lastReportedLane3Dispatches)
                + " lane3DroppedDraws=" + (lane3DroppedDraws - lastReportedLane3DroppedDraws)
                + " u2StampHits=" + (u2StampHits - lastReportedU2StampHits)
                + " u2StampMisses=" + (u2StampMisses - lastReportedU2StampMisses)
                + " lane3Excursions=" + (lane3Excursions - lastReportedLane3Excursions));
        Lane3Op[] ops = Lane3Op.values();
        for (int i = 0; i < ops.length; i++) {
            line.append(" sink").append(ops[i].name().charAt(0))
                    .append(ops[i].name().substring(1).toLowerCase(java.util.Locale.ROOT))
                    .append('=').append(lane3Ops[i] - lastReportedLane3Ops[i]);
        }
        System.out.println(line);
        lastReportedCalls = calls;
        lastReportedCallNanos = callNanos;
        lastReportedBarriers = barriers;
        lastReportedFboSwitches = fboSwitches;
        lastReportedLane3SinkCalls = lane3SinkCalls;
        lastReportedLane3Draws = lane3Draws;
        lastReportedLane3Dispatches = lane3Dispatches;
        lastReportedLane3DroppedDraws = lane3DroppedDraws;
        lastReportedLane3Excursions = lane3Excursions;
        lastReportedU2StampHits = u2StampHits;
        lastReportedU2StampMisses = u2StampMisses;
        System.arraycopy(lane3Ops, 0, lastReportedLane3Ops, 0, lane3Ops.length);
        lastReportedFrame = frameId;
    }
}
