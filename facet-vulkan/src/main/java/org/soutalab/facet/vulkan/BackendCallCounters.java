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
 *   <li>{@code fboSwitches}: one per {@code vkCmdBeginRenderPass} - the point where the bound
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
    private static long lane3Dispatches;
    private static long lane3DroppedDraws;

    private static long lastReportedCalls;
    private static long lastReportedCallNanos;
    private static long lastReportedBarriers;
    private static long lastReportedFboSwitches;
    private static long lastReportedLane3SinkCalls;
    private static long lastReportedLane3Draws;
    private static long lastReportedLane3Dispatches;
    private static long lastReportedLane3DroppedDraws;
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
    public static void noteLane3SinkCall() {
        lane3SinkCalls++;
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

    /** The Lane 3 sink call total since boot - the Gate G2 boundary proof reads this. */
    public static long lane3SinkCalls() {
        return lane3SinkCalls;
    }

    /** The Lane 3 submitted-draw total since boot. */
    public static long lane3Draws() {
        return lane3Draws;
    }

    /** The keys as one space-separated fragment, for a reader that prints its own line. */
    public static String format() {
        return "stubDispatchCalls=" + calls + " stubDispatchNanos=" + callNanos
                + " explicitBarriers=" + barriers + " fboSwitches=" + fboSwitches
                + " lane3SinkCalls=" + lane3SinkCalls + " lane3Draws=" + lane3Draws
                + " lane3Dispatches=" + lane3Dispatches + " lane3DroppedDraws=" + lane3DroppedDraws;
    }

    /**
     * Prints the window's counts every 200 frames, in the same one-line shape as the other periodic
     * instruments: totals recorded since the previous report and the frames they span, so a reader
     * divides by {@code frames} for the per-frame shape the G2 breakdown compares.
     */
    public static void reportIfDue(long frameId) {
        if (!ENABLED || frameId <= 0L || frameId % 200L != 0L || frameId == lastReportedFrame) {
            return;
        }
        long frames = lastReportedFrame < 0L ? frameId : frameId - lastReportedFrame;
        System.out.println("[Facet] FACET_BACKEND_CALLS frame=" + frameId + " frames=" + frames
                + " stubDispatchCalls=" + (calls - lastReportedCalls)
                + " stubDispatchNanos=" + (callNanos - lastReportedCallNanos)
                + " explicitBarriers=" + (barriers - lastReportedBarriers)
                + " fboSwitches=" + (fboSwitches - lastReportedFboSwitches)
                + " lane3SinkCalls=" + (lane3SinkCalls - lastReportedLane3SinkCalls)
                + " lane3Draws=" + (lane3Draws - lastReportedLane3Draws)
                + " lane3Dispatches=" + (lane3Dispatches - lastReportedLane3Dispatches)
                + " lane3DroppedDraws=" + (lane3DroppedDraws - lastReportedLane3DroppedDraws));
        lastReportedCalls = calls;
        lastReportedCallNanos = callNanos;
        lastReportedBarriers = barriers;
        lastReportedFboSwitches = fboSwitches;
        lastReportedLane3SinkCalls = lane3SinkCalls;
        lastReportedLane3Draws = lane3Draws;
        lastReportedLane3Dispatches = lane3Dispatches;
        lastReportedLane3DroppedDraws = lane3DroppedDraws;
        lastReportedFrame = frameId;
    }
}
