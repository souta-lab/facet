package org.soutalab.facet.vulkan;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Locale;

/**
 * Per-frame correlation row for the warm tail: {@code FACET_FRAME_TAIL}.
 * <p>
 * Why this exists (facet-comptail-1213, release gate conditions (2)/(3)): the HD Comp P99
 * residual at tip {@code c4ded6f79} was separated statically into a primary seat - the
 * frames-in-flight fence wait, which is GPU-throughput time showing up as a wait - and an
 * amplifier, the shadow cadence: frames that rebuild the shadow map carry roughly +10 ms of
 * extra record and the shadow pass's GPU time, and the fence coupling pushes that cost into
 * the following frames' wall time. Neither seat could be confirmed per frame, because the
 * instruments each held only one side of the correlation: {@link FrameBudgetTimings} files
 * the fence wait per frame but knows nothing about the shadow decision, the pass split
 * ({@link FramePassTimings}) files the pack executor's CPU brackets per frame but prints
 * only window aggregates, the shadow controller's decision was visible only as run totals
 * in {@code FACET_SHADOW_CACHE}, and {@link FrameSlowTimings} - the one per-frame line -
 * prints at most {@code MAX_LINES} slow frames, which the tail leg of 2026-12-13
 * (issue #1654) showed can be spent before the warm window even starts.
 * <p>
 * The tailseat separation (facet-tailseat-1213) then moved the question: the only two warm
 * frames at or above 100 ms on the Wave 6 tip were not driven by their own rendering work
 * at all - each followed a single-tick spike of ~87-89 ms in the preceding tick, and
 * 71 / 54 ms of each frame's wall sat outside every named span. The tickspike audit
 * (facet-tickspike-1213) cleared the harness seat (the fixture's tick timer closes before
 * the harness's own tick work runs, and no periodic or fixed-tick harness work exists in
 * the warm window) and narrowed the game side to three candidates: a GC safepoint, CPU/IO
 * contention with the integrated server thread, and a genuine single-tick burst of world
 * work. Separating those three needs the tick's own GC and CPU deltas, which no instrument
 * took at tick level - the frame-level GC read cannot attribute a pause to the tick.
 * <p>
 * This instrument joins the sides on one line. For every frame whose wall time crosses the
 * threshold it prints the frame index, the tick index, the shadow decision the pack executor
 * took for that frame ({@code rebuilt} / {@code reused} / {@code partial} / {@code none}),
 * the frame's fence wait and the previous frame's fence wait, the loop span's outside and
 * tail for the frame's boundary pair and the wall-minus-loop residual they leave, the
 * previous tick's wall time with its own thread-CPU time and GC delta and the fixture's
 * measurement of the same tick, the frame's own GC delta and thread-CPU time, the frame's
 * pack executor CPU time and its shadow / gbuffers / fullscreen parts (the
 * {@code packExec*} brackets of {@link FramePassTimings}), and the most recently harvested
 * pack GPU stage times (shadow / gbuffers / fullscreen) from the executor's own stage
 * timestamp pool.
 * <p>
 * The tick columns carry the tickspike audit's decision table (its RESULT section 4), read
 * on the row whose {@code prevTick} is the spike:
 * <ul>
 * <li>{@code prevTick.wall} near {@code prevTick.cpu} with {@code prevTick.gcMs} near zero:
 *     the thread was on-CPU in tick work - a genuine burst of game-side tick work;</li>
 * <li>{@code prevTick.gcMs} near {@code prevTick.wall} with {@code prevTick.cpu} far below
 *     it: a stop-the-world collection paid for the tick - a JVM event, separable from any
 *     rendering defect in the gate's reading;</li>
 * <li>{@code prevTick.wall} far above {@code prevTick.cpu} with {@code prevTick.gcMs} near
 *     zero: the thread was descheduled or contended - on the fixture machine the integrated
 *     server thread is the named candidate.</li>
 * </ul>
 * Provenance and phase, stated plainly because the columns are not all the same frame's
 * measurement in the same sense:
 * <ul>
 * <li>{@code fenceMs} and {@code wallMs} are this frame's own, from
 *     {@link FrameBudgetTimings}' filing - the same values its window line aggregates;</li>
 * <li>{@code fencePrevMs} is the previous filed frame's fence wait, carried on this row for
 *     the window question the tailseat separation left open (its H2): the budget's window
 *     is boundary to boundary and the fence wait is filed at the frame's head, inside the
 *     window that the filing at the next boundary closes, while the validation report's
 *     frame interval is present to present - so the same wait sits in the budget frame
 *     that this row names and in the validation frame whose interval ends at this frame's
 *     present. With {@code fenceMs}, {@code fencePrevMs} and the loop span's
 *     {@code outside} / {@code tail} on one row, both windows' readings of the wait are
 *     recoverable arithmetically instead of by a second instrument;</li>
 * <li>{@code loopMs[outside]} is the loop span's outside sample this boundary filed
 *     (present to boundary) and {@code loopMs[tail]} the most recent tail sample (boundary
 *     to present); {@code residualMs} is what neither they nor the budget's named spans
 *     account for: {@code wall - outside - tail - (record + batch + submit + fence + slot
 *     + present + acquire + packRecord)}. It is not floored - the {@code batch} span can
 *     wrap a flush also counted in {@code submit}, so a small negative residual is that
 *     double count showing itself, the same bias {@link FrameBudgetTimings} documents for
 *     its {@code other}. Either loop part unmeasured files the residual as -1.0;</li>
 * <li>{@code prevTick} is the last tick that completed before this frame's filing, measured
 *     by this instrument's own snapshots at the {@code runTick} head/return hooks (the same
 *     hooks {@link TickTimings} brackets from, but taken whenever this instrument is armed,
 *     independent of that instrument's switch and window): {@code wall} is the tick's
 *     head-to-return time, {@code cpu} the client thread's CPU time inside it,
 *     {@code gc} the GC beans' collection count/time delta inside it. The fixture's tick
 *     interval (the validation client's ClientTickEvent START to END span) sits inside the
 *     {@code runTick} interval, so a pause inside the fixture's span is inside this one;
 *     {@code fixture} is the fixture's own measurement of its span for the tick it names in
 *     {@code fixtureTick}, published by the validation client, so the two tick clocks can
 *     be compared on the row rather than reconciled by hand from separate reports - the
 *     manual cross-reference the tailseat separation had to do. A run without the
 *     validation client files {@code fixture} as -1.0;</li>
 * <li>{@code dGc} and {@code cpuMs} / {@code offCpuMs} are this frame's own, taken with the
 *     same snapshot discipline as {@link FrameSlowTimings}: the snapshots advance on every
 *     armed frame, printed or not, so a printed row's deltas are that frame's own;</li>
 * <li>{@code shadow} is the decision {@code PackFrameExecutor} published for the pack frame
 *     it executed inside this budget frame (see {@link #noteShadowDecision}); a run with no
 *     shadow pass files {@code none}, and a frame the executor never visited keeps the last
 *     published decision, which the summary's decision counts expose;</li>
 * <li>{@code packExecMs} and its parts are the most recent pass frame
 *     {@link FramePassTimings} filed when this budget frame closed. The pass frame and the
 *     budget frame are offset by half a frame (the same offset {@code otherSplit} documents),
 *     so these are the pack CPU spans of the frame whose world pass this budget frame's
 *     boundary closed, not a window mean;</li>
 * <li>{@code outsidePartsMs} is the same outside sample's own split, filed by
 *     {@link FrameBudgetTimings#lastOutsideParts} beside the total: {@code pacing} (the
 *     frame-pacing call after {@code updateDisplay}), {@code events} (the SDL/GLFW event
 *     pump), {@code display} (the post-present tail of {@code updateDisplay}) and
 *     {@code loopRest} (what none of them covers - the game's own side of the interval:
 *     tick batch, scheduled tasks, FML hooks, loop glue). The 1654 tail separation
 *     (facet-1654tail-1213) showed the type-A tail frames carry their whole excess in the
 *     outside total with the client thread off-CPU, and the total alone cannot say which
 *     part of the interval the thread was descheduled inside; the parts can. The parts
 *     carry the phase offset the budget documents for them (a sample's event pump is the
 *     pump of the present that opened the interval);</li>
 * <li>{@code tailPartsMs} is this frame's own budget split for the spans that sit inside
 *     the loop tail's boundary-to-present interval and its fence wait's neighbourhood:
 *     {@code record}, {@code batch}, {@code submit}, {@code slot}, {@code present} and
 *     {@code acquire}, in {@link FrameBudgetTimings#split} order (indices 1, 2, 3, 5, 6,
 *     7; {@code fence} is index 4 and already prints as {@code fenceMs}, and
 *     {@code packRecord} is named by {@code packExecMs}' side of the row). The type-B tail
 *     frame of the 1654 separation carried ~178 ms of its 291.5 ms tail in no named span
 *     at all; with the parts and {@code residualMs} on the row, the tail's unnamed
 *     remainder is {@code tail - (record + batch + submit + fence + slot + present +
 *     acquire + packRecord)} read arithmetically, and a stall inside one named span names
 *     itself instead of hiding in the total;</li>
 * <li>{@code srvCpuMs} is the integrated server thread's CPU time consumed inside this
 *     frame's interval, and {@code prevTick[srvCpu]} the same thread's CPU time inside
 *     the previous tick's interval: the contention snapshot the 1654 separation asked
 *     for. The server thread is resolved by its vanilla name ({@code Server thread})
 *     through {@link ThreadMXBean}; a run with no such thread (a client connected to a
 *     remote server) files both as -1.0, never as zero - no local contender is a
 *     different fact from a contender that burned no CPU. Read together with the
 *     decision table above: a type-A row whose {@code prevTick.wall} far exceeds
 *     {@code prevTick.cpu} while {@code prevTick[srvCpu]} approaches {@code prevTick.wall}
 *     names the integrated server as the contender; a {@code srvCpu} near zero on the
 *     same shape leaves the deschedule to the OS or another process;</li>
 * <li>{@code loopRestCpuMs} is the per-thread CPU split of the same outside sample, from
 *     the all-thread CPU snapshots {@link FrameBudgetTimings} takes at the present mark
 *     that opens the outside interval and at the boundary that closes it (the
 *     looprest-threadcpu instrument, q-facet-v040-1727, for issue #1654's residual (i)):
 *     {@code client} is the client thread's own CPU inside the interval, {@code server}
 *     the integrated server thread's, {@code others} the sum over every other thread,
 *     {@code topOther} the largest single other thread with its name in
 *     {@code topThread} (spaces replaced by underscores), and {@code wait} the part of
 *     the interval the client thread itself was not on CPU
 *     ({@code outside - client}, floored at zero). The 1724 leg showed the type-A tail's
 *     unallocated 49.9-93.6 ms is time neither the client nor the server thread burned
 *     CPU in; this split names the rest of the cast: a {@code wait} near the whole
 *     {@code loopRest} with {@code others} near zero is a deschedule / OS-level stall
 *     inside the rest, a large {@code topOther} names the thread that was burning the
 *     machine's cores while the client waited, and a {@code client} near the interval
 *     total refutes the wait reading for that row. Threads born inside the interval
 *     count their whole CPU time (they burned it inside the interval by construction);
 *     threads that died inside it are lost to the diff and understate {@code others}.
 *     All five file -1.0 when either snapshot was unmeasured (thread CPU clock
 *     unsupported, or the instrument unarmed at the present mark);</li>
 * <li>{@code loopTailCpuMs} is the same per-thread CPU split taken over the tail
 *     interval instead (boundary to present), plus {@code wait} (the part of the
 *     tail the client thread was not on CPU) and {@code unnamed} (the tail minus
 *     the fence wait, the named tail spans and the pack executor bracket - the
 *     remainder the 1728 type-B leg computed by hand at up to 249.9 ms). The
 *     fence column it subtracts is the frames-in-flight fence wait at the frame
 *     head: the renderer blocked until the GPU signalled the slot's previous
 *     frame complete, so a type-B row whose {@code unnamed} is large while
 *     {@code wait} approaches it and every CPU part stays small is a wait on
 *     something no thread burned CPU for - the next seat to name - while a large
 *     {@code topOther} names the thread that was running instead. All parts file
 *     -1.0 when either snapshot was unmeasured;</li>
 * <li>{@code loopTailStageCpuMs} subdivides that same client CPU by the tail's
 *     three processing stages, checkpointed on the client thread itself
 *     (q-facet-v040-1735, the follow-up the 1732 leg's identity forced):
 *     {@code render} is the boundary-to-swap-point stage (the frame's own
 *     rendering: the world and GUI passes and the named record/batch spans
 *     inside them), {@code flushSubmit} is the swap-point boundary flush up to
 *     the frame-boundary submit's completion (the pending-window flush, the
 *     native passes and {@code finishFrameBuffer}), and {@code present} is the
 *     submit's completion to the present mark (the batched-submit flush, the
 *     retired cleanups and the present body itself). {@code rest} is the client
 *     CPU the three checkpoints do not cover, floored at zero. The 1732 leg
 *     proved the type-B {@code unnamed} remainder is client CPU burned outside
 *     the named tail spans and outside {@code packExec} (88-98% of it); this
 *     split says which stage burned it, so the next leg reads the seat off the
 *     row instead of re-deriving it. All parts file -1.0 when any checkpoint
 *     was not taken (a present that never passed the swap-point flush, or an
 *     unsupported thread CPU clock);</li>
 * <li>{@code loopTailRenderStageCpuMs} subdivides the {@code render} stage
 *     itself (q-facet-v040-1751, the follow-up the 1749 leg's verdict forced:
 *     five of five strong type-B rows sat in {@code render} at 112.5-172.0 ms
 *     with the fence's 94.5-110.9 ms wall inside the same stage). Its
 *     checkpoints and brackets are {@link #renderStageSegments}': the
 *     {@code renderWorld} return splits the capture remainder and world pass
 *     ({@code worldPassEnd}, with the {@code hand} bracket accumulated inside
 *     it) from the post-world remainder ({@code postWorld}), and the HUD
 *     overlay ({@code gui}) and open-screen ({@code screen}) brackets file
 *     their own accumulated CPU inside that remainder, so the next leg reads
 *     which of the named seats - fence-side world work, hand, GUI, screen, or
 *     the glue between them - the render stage's CPU actually went to;</li>
 * <li>{@code loopTailPostWorldCpuMs} subdivides the {@code postWorld} part of
 *     {@code loopTailRenderStageCpuMs} (q-facet-v040-1757, the follow-up the
 *     1753 leg's verdict forced: two of two strong type-B rows sat in
 *     {@code postWorld} at 95.5-98.6% of the render stage, while the row's
 *     {@code packExecMs} on the strongest frame was 11.5 ms against a 438.0 ms
 *     {@code postWorld} - so the seat is inside the post-world span but
 *     outside the pack executor's bracket). Its parts are
 *     {@link #postWorldSegments}': {@code packEnd} is the accumulated CPU of
 *     the pack pass-end bracket ({@code ShaderPackAccess.onWorldPassEnd}:
 *     the frame environment build, the seated capture's finish outside the
 *     {@code packExec} bracket - its seal, settle and promote - and the pack
 *     window close), and {@code rest} is the post-world remainder (the
 *     {@code updateCameraAndRender} return glue, the run loop's render-tick
 *     end and the swap point's head), so the next leg reads which of the two
 *     the post-world CPU actually went to;</li>
 * <li>{@code packGpuMs} is the executor's stage-timestamp harvest: GPU durations read back
 *     from the query pool when a frame slot's fence completed, so they belong to a frame
 *     some frames earlier - the same readback lag the budget's {@code terrainGpu} column
 *     carries, and the reason the column is a comparison (is the GPU stage time large on
 *     the harvested frames at all) rather than a per-frame identity. The fullscreen part
 *     sums the deferred, composite and final stages, which are the pack's fullscreen chain;
 *     the executor has no stage literally named fullscreen.</li>
 * </ul>
 * A value of {@code -1.0} is unmeasured, never zero: no harvest yet, a stage absent from the
 * harvested frame, the pass split off, no tick measured yet, an unsupported CPU clock, or
 * no fixture publishing. A harvested shadow time of {@code 0.0} is a real measurement - the
 * executor files 0 for a reuse frame, whose shadow stage never ran.
 * <p>
 * Off unless asked for twice over, the rule {@link FrameSlowTimings} states for its own
 * arming: {@code -Dfacet.debug.probes=facet.vulkan.frameTail} arms it, and it only measures
 * on a run that already pays for the frame budget ({@code frameBudget=true}), because the
 * fence column is the budget's own accumulator. The threshold is
 * {@code facet.vulkan.frameTailMs} in the probe tokens (default 25 ms: the steady HD Comp
 * frame is ~45 ms of which the tail frames are the ones above the pack's own cadence swing,
 * and 25 ms keeps the line count at the cadence's rebuilt frames plus the true tail rather
 * than every frame). While unarmed the frame path reads two static booleans per frame and
 * the tick hooks read one and, on a world tick, advance the instrument's own tick counter;
 * while armed the per-frame price is the budget filing's own reads
 * plus one thread CPU read and one GC bean walk - the price the window-head instrument
 * already pays per window head - and the per-tick price is the same pair of reads at the
 * tick's head and return. The executor's two publish calls are one volatile store each,
 * taken only when the caller already computed the values for its own instruments. Printing
 * is bounded by {@link #MAX_LINES} for ticked frames with a separate small pre-tick budget,
 * the split {@link FrameSlowTimings} adopted for issue #1654, and slow frames past the
 * budget are counted for the summary. Frames inside the warm window (tick at or past
 * {@link #WARM_TICK}) draw on their own larger {@link #MAX_WARM_LINES} budget, so the
 * pre-window frames - nearly all of them over the 25 ms threshold on HD Comp - cannot spend
 * the lines the warm tail is read from (the 1718 leg's exhaustion defect, issue #1654).
 * <p>
 * The line is evidence for release gate (2)/(3), not a verdict: it names which frames paid
 * for the shadow rebuild, what the fence did around them, and what the preceding tick was
 * doing while the frame waited - and the leg's reading of those columns, not the line
 * itself, is what confirms or refutes a seat.
 */
public final class FrameTailTimings {

    /** The {@code facet.vulkan.frameTail} probe token: arm the instrument (subject to {@link #armed()}). */
    static final boolean FLAG = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.frameTail");

    /** The threshold in nanoseconds: a frame slower than this prints its correlation row. */
    static final long THRESHOLD_NANOS = org.soutalab.facet.core.FacetDebugFlags
            .probeLong("facet.vulkan.frameTailMs", 25L).longValue() * 1_000_000L;

    /** Lines printed per run for ticked (warm) frames; slow frames past the budget are counted, not printed. */
    static final int MAX_LINES = 256;

    /** Lines printed per run for frames filed before the first tick completes ({@code tick=0}). */
    static final int MAX_PRE_TICK_LINES = 8;

    /**
     * The first tick of the warm window ({@code facet.vulkan.frameTailWarmTick} in the probe
     * tokens, default 320: the quickbench warm window the tail legs read starts at tick 320).
     * Ticked frames at or past it draw on the dedicated {@link #MAX_WARM_LINES} budget instead
     * of {@link #MAX_LINES}.
     */
    static final long WARM_TICK = org.soutalab.facet.core.FacetDebugFlags
            .probeLong("facet.vulkan.frameTailWarmTick", 320L).longValue();

    /**
     * Lines printed per run for frames inside the warm window (tick at or past
     * {@link #WARM_TICK}); slow frames past the budget are counted, not printed. This budget is
     * separate from {@link #MAX_LINES} on purpose: the 1718 leg (issue #1654) showed the 25 ms
     * threshold sits below the steady ~45 ms HD Comp frame, so nearly every frame before the
     * warm window consumes a ticked line and the old shared 256-line budget ran dry at tick
     * ~309-321, before or just as the warm window opened - the warm tail rows the leg exists
     * to read were the ones suppressed, and the surviving warm sample skewed per run. Early
     * ticked frames can no longer spend this budget, and at 1024 lines it covers the whole
     * warm window of a standard leg (ticks 320-410 at ~45 ms is about 90 frames) many times
     * over, rebuilt cadence frames included.
     */
    static final int MAX_WARM_LINES = 1024;

    /** Shadow decision codes published by the pack executor; see {@link #noteShadowDecision(int)}. */
    public static final int SHADOW_UNKNOWN = -1;
    /** The frame's pack has no shadow stage decision (no shadow pass, or none published yet). */
    public static final int SHADOW_NONE = 0;
    /** The shadow map was fully re-rendered this frame. */
    public static final int SHADOW_REBUILT = 1;
    /** The cached shadow map was fully reused; the shadow stage did not run. */
    public static final int SHADOW_REUSED = 2;
    /** A partial update ran (dynamic overlay over the cached static shadow). */
    public static final int SHADOW_PARTIAL = 3;

    private static final LineBudget BUDGET = new LineBudget();

    /** The last shadow decision the pack executor published; {@link #SHADOW_NONE} until it does. */
    private static volatile int lastShadowDecision = SHADOW_NONE;
    /** How many decisions of each code have been published, indexed by code + 1. */
    private static final long[] decisionCounts = new long[5];

    // Drain instrument (q-facet-v040-2066/2067, PREREG facet-tailseat-1217 section 2):
    // per-frame accumulator fed by FrameCoordinator.flushDeferredFrameAndAwaitIdle and
    // per-reason totals, filed on this instrument's rows and summary. Accumulation only
    // happens while armed, so an unarmed run pays two static reads per flush.
    private static long frameDrainNanos;
    private static final String[] DRAIN_REASONS = {
            "sync-closeMainPass", "hud-cache-redirect", "sync-beginFrame",
            "frame-boundary-unfinished", "settleGpu", "other"};
    private static final long[] drainCounts = new long[DRAIN_REASONS.length];
    private static final long[] drainTotalNanos = new long[DRAIN_REASONS.length];
    private static final long[] drainMaxNanos = new long[DRAIN_REASONS.length];
    private static long drainFramesOver005;

    /**
     * Publishes one {@code flushDeferredFrameAndAwaitIdle} wait: its reason and the
     * measured {@code awaitIdle} duration. Called on the client thread only while this
     * instrument is armed (the caller checks {@link #armed()}); the per-frame part is
     * consumed by the next {@link #noteFrame} filing, the per-reason part by
     * {@link #summaryLine()}.
     */
    public static void noteDrain(String reason, long nanos) {
        if (nanos <= 0L) {
            return;
        }
        frameDrainNanos += nanos;
        int idx = DRAIN_REASONS.length - 1;
        for (int i = 0; i < DRAIN_REASONS.length - 1; i++) {
            if (reason != null && reason.startsWith(DRAIN_REASONS[i])) {
                idx = i;
                break;
            }
        }
        drainCounts[idx]++;
        drainTotalNanos[idx] += nanos;
        if (nanos > drainMaxNanos[idx]) {
            drainMaxNanos[idx] = nanos;
        }
    }

    /** {@return the drain total filed for one reason slot, for tests}. */
    static long drainCount(int idx) {
        return drainCounts[idx];
    }

    /** The most recent harvested pack GPU stage times; -1 until the first harvest lands. */
    private static volatile long gpuShadowNanos = -1L;
    private static volatile long gpuGbuffersNanos = -1L;
    private static volatile long gpuFullscreenNanos = -1L;

    /** The previous filed frame's fence wait, for the next row's {@code fencePrevMs}. */
    private static long prevFenceNanos;
    private static boolean prevFenceValid;

    // Frame-level CPU/GC snapshots, advancing on every armed frame (see FrameSlowTimings).
    private static boolean frameSnapshotValid;
    private static long prevFrameCpuNanos;
    private static long prevFrameGcCount;
    private static long prevFrameGcTimeMs;

    // Tick-level snapshots and the last completed tick's measured parts.
    private static boolean tickOpen;
    private static long tickStartWallNanos;
    private static long tickStartCpuNanos;
    private static long tickStartGcCount;
    private static long tickStartGcTimeMs;
    /** Ticks with a world loaded, counted by this instrument's own hook (the fixture's unit). */
    private static long tickCounter;
    private static long lastTickIndex = -1L;
    private static long lastTickWallNanos = -1L;
    private static long lastTickCpuNanos = -1L;
    private static long lastTickGcCount = -1L;
    private static long lastTickGcMs = -1L;

    /** The fixture's own last tick span, published by the validation client; -1 until it does. */
    private static volatile long fixtureTickNanos = -1L;
    private static volatile long fixtureTickIndex = -1L;

    // Integrated-server thread CPU snapshots. The server thread is resolved by its vanilla
    // name through the thread bean; the id is cached and re-resolved when the thread dies
    // (a world unload) or has never been seen (a client on a remote server: the snapshot
    // stays -1 for the whole run, which is the unmeasured fact, not a zero).
    private static final ThreadMXBean THREAD_BEAN = ManagementFactory.getThreadMXBean();
    /** The vanilla integrated server thread's name, as {@code MinecraftServer} names it. */
    static final String SERVER_THREAD_NAME = "Server thread";
    private static volatile long serverThreadId = -1L;
    /** Frame-level server CPU snapshot, advancing on every armed frame like the frame CPU's. */
    private static boolean frameServerSnapshotValid;
    private static long prevFrameServerCpuNanos;
    /** Server CPU snapshot at the open tick's head, and the last completed tick's server CPU. */
    private static long tickStartServerCpuNanos;
    private static long lastTickServerCpuNanos = -1L;

    private FrameTailTimings() {
    }

    /**
     * {@return whether this instrument measures}: the operator armed it <em>and</em> the run already
     * pays for the frame budget. Resolved per call, for the same lazy-switch reason
     * {@link FrameSlowTimings#armed()} states.
     */
    public static boolean armed() {
        return FLAG && FrameBudgetTimings.enabled();
    }

    /** {@return whether a frame of {@code nanos} is over the printing threshold}. */
    static boolean overThreshold(long nanos) {
        return nanos > THRESHOLD_NANOS;
    }

    /**
     * Publishes one pack frame's shadow decision. Called by {@code PackFrameExecutor} on the
     * client thread, once per pack frame that has a shadow pass, with the
     * {@code ShadowMapReuseController.Action} it decided for that frame translated to one of
     * the {@code SHADOW_*} codes. Frames without a shadow pass publish nothing and keep the
     * previous decision; a run that never executes a pack frame files {@code none}.
     */
    public static void noteShadowDecision(int decision) {
        lastShadowDecision = decision;
        if (decision >= SHADOW_UNKNOWN && decision <= SHADOW_PARTIAL) {
            decisionCounts[decision + 1]++;
        }
    }

    /**
     * Publishes the pack GPU stage times of one harvested frame, from the executor's stage
     * timestamp readback. Each value is that harvested frame's own GPU duration for the
     * stage, or -1 when the stage was absent from the harvest (the executor files a real 0
     * for a reuse frame's shadow stage, so -1 stays reserved for "not measured"). The
     * fullscreen value is the sum of the deferred, composite and final stage times.
     */
    public static void notePackGpuTimings(long shadowNanos, long gbuffersNanos, long fullscreenNanos) {
        gpuShadowNanos = shadowNanos;
        gpuGbuffersNanos = gbuffersNanos;
        gpuFullscreenNanos = fullscreenNanos;
    }

    /**
     * Publishes the validation client's own measurement of one tick: its ClientTickEvent
     * START-to-END span and the tick number the fixture counts it under ({@code worldTicks},
     * the same number its {@code warmTickSlowest} series is keyed by). Called reflectively by
     * the validation client, which cannot name this class at compile time; a run without the
     * fixture never calls it and the rows file the fixture columns as unmeasured.
     */
    public static void noteFixtureTick(long tickIndex, long nanos) {
        fixtureTickIndex = tickIndex;
        fixtureTickNanos = nanos;
    }

    /**
     * {@return this instrument's own tick counter}: the number of world ticks whose head
     * hook this instrument has seen, counted whether or not it is armed, so the count is
     * continuous across a mid-run arming change. This is the counter a correlation row
     * prints as its {@code tick=}: the filing path in {@link FrameBudgetTimings} passes
     * this value to {@link #noteFrame}. It must never be sourced from
     * {@link TickTimings#currentTickIndex()} instead: that counter advances only inside
     * {@code TickTimings.beginTick}, which returns early while {@code TickTimings}' own
     * switches are off, so a frameTail-only run printed {@code tick=0} on every row (all
     * 1671 rows of the g4comp4 leg at tip {@code e4e3471d7}, issue #1654) and the warm
     * window could not be read off the printed field at all.
     */
    public static long currentTickIndex() {
        return tickCounter;
    }

    /**
     * Opens this instrument's tick bracket at the {@code runTick} head hook. Snapshots the
     * wall clock, the client thread's CPU clock and the GC beans' totals; {@link #tickEnded()}
     * turns them into the tick's own parts. A tick without a world is not counted, so the tick
     * numbers mean what the fixture's {@code worldTicks} mean. The counting itself is not
     * gated on arming (see {@link #currentTickIndex()}); the snapshots are.
     *
     * @param hasWorld whether a client world exists at the tick's head
     */
    public static void tickStarted(boolean hasWorld) {
        if (!hasWorld) {
            tickOpen = false;
            return;
        }
        tickCounter++;
        if (!armed()) {
            tickOpen = false;
            return;
        }
        tickOpen = true;
        tickStartWallNanos = System.nanoTime();
        tickStartCpuNanos = WinHeadSlowTimings.currentThreadCpuNanos();
        tickStartServerCpuNanos = serverThreadCpuNanos();
        long[] gc = WinHeadSlowTimings.gcTotals();
        tickStartGcCount = gc[0];
        tickStartGcTimeMs = gc[1];
    }

    /**
     * Closes the tick bracket at the {@code runTick} return hook and files the tick's parts as
     * the {@code prevTick} the next printed frame row carries. Does nothing while unarmed or
     * when no tick is open (a return whose head the instrument did not see).
     */
    public static void tickEnded() {
        if (!armed() || !tickOpen) {
            return;
        }
        tickOpen = false;
        long cpuNow = WinHeadSlowTimings.currentThreadCpuNanos();
        long serverCpuNow = serverThreadCpuNanos();
        long[] gcNow = WinHeadSlowTimings.gcTotals();
        lastTickIndex = tickCounter;
        lastTickServerCpuNanos = tickStartServerCpuNanos >= 0L && serverCpuNow >= 0L
                ? Math.max(0L, serverCpuNow - tickStartServerCpuNanos) : -1L;
        lastTickWallNanos = Math.max(0L, System.nanoTime() - tickStartWallNanos);
        lastTickCpuNanos = tickStartCpuNanos >= 0L && cpuNow >= 0L
                ? Math.max(0L, cpuNow - tickStartCpuNanos) : -1L;
        lastTickGcCount = Math.max(0L, gcNow[0] - tickStartGcCount);
        lastTickGcMs = Math.max(0L, gcNow[1] - tickStartGcTimeMs);
    }

    /** {@return whether {@code name} is the integrated server thread's vanilla name}. */
    static boolean isServerThreadName(String name) {
        return SERVER_THREAD_NAME.equals(name);
    }

    /**
     * {@return the integrated server thread's cumulative CPU time in nanoseconds}, or -1
     * when there is no such thread in this JVM or the thread CPU clock is unsupported.
     * The thread is resolved by name on first use and the id cached; a dead cached id (the
     * server stopped with its world) drops the cache and re-resolves once, so a run that
     * loads a second world still measures its server. The scan walks the live thread set
     * and runs at most once per tick head / frame filing while the cache is cold - the
     * same order of price as the GC bean walk the instrument already pays there.
     */
    static long serverThreadCpuNanos() {
        if (!THREAD_BEAN.isThreadCpuTimeSupported()) {
            return -1L;
        }
        long id = serverThreadId;
        if (id >= 0L) {
            long nanos = THREAD_BEAN.getThreadCpuTime(id);
            if (nanos >= 0L) {
                return nanos;
            }
            serverThreadId = -1L;
        }
        for (Thread thread : Thread.getAllStackTraces().keySet()) {
            if (isServerThreadName(thread.getName())) {
                long found = thread.threadId();
                long nanos = THREAD_BEAN.getThreadCpuTime(found);
                if (nanos >= 0L) {
                    serverThreadId = found;
                    return nanos;
                }
                return -1L;
            }
        }
        return -1L;
    }

    /**
     * {@return the server CPU time consumed between two cumulative snapshots}: -1 when
     * either snapshot is unmeasured, floored at zero like the tick's own CPU delta.
     */
    static long serverCpuDelta(long startNanos, long endNanos) {
        if (startNanos < 0L || endNanos < 0L) {
            return -1L;
        }
        return Math.max(0L, endNanos - startNanos);
    }

    /**
     * Files the outside sample's parts into {@code row} from {@code outsideParts}, in
     * {@link FrameBudgetTimings#lastOutsideParts} order (total, pacing, events, display,
     * rest). A short or missing array leaves every part unmeasured rather than guessing.
     */
    static void fillOutsideParts(Row row, long[] outsideParts) {
        if (outsideParts == null || outsideParts.length < 5) {
            row.outsidePacingNanos = -1L;
            row.outsideEventsNanos = -1L;
            row.outsideDisplayNanos = -1L;
            row.outsideRestNanos = -1L;
            return;
        }
        row.outsidePacingNanos = outsideParts[1];
        row.outsideEventsNanos = outsideParts[2];
        row.outsideDisplayNanos = outsideParts[3];
        row.outsideRestNanos = outsideParts[4];
    }

    /** One all-thread CPU snapshot: thread ids, their cumulative CPU nanos and their names. */
    static final class ThreadCpuSnapshot {
        final long[] ids;
        final long[] cpuNanos;
        final String[] names;

        ThreadCpuSnapshot(long[] ids, long[] cpuNanos, String[] names) {
            this.ids = ids;
            this.cpuNanos = cpuNanos;
            this.names = names;
        }
    }

    /**
     * {@return a snapshot of every live thread's cumulative CPU time}, or {@code null} when
     * the thread CPU clock is unsupported. Names ride along so the diff can classify the
     * server thread by its vanilla name without a second walk. Taken by
     * {@link FrameBudgetTimings} at the outside interval's two ends, only while this
     * instrument is armed - the walk is the price the type-A question pays per present,
     * never a shipping cost.
     */
    private static final java.util.concurrent.ConcurrentHashMap<Long, String> THREAD_NAME_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>(64);

    private static String cachedThreadName(long threadId) {
        String name = THREAD_NAME_CACHE.get(threadId);
        if (name != null) {
            return name;
        }
        java.lang.management.ThreadInfo info = THREAD_BEAN.getThreadInfo(threadId);
        if (info == null) {
            return null;
        }
        name = info.getThreadName();
        if (name != null) {
            if (THREAD_NAME_CACHE.size() > 512) {
                THREAD_NAME_CACHE.clear();
            }
            THREAD_NAME_CACHE.putIfAbsent(threadId, name);
        }
        return name;
    }

    static ThreadCpuSnapshot snapshotAllThreadCpu() {
        if (!THREAD_BEAN.isThreadCpuTimeSupported()) {
            return null;
        }
        long[] ids = THREAD_BEAN.getAllThreadIds();
        long[] cpu = new long[ids.length];
        String[] names = new String[ids.length];
        for (int i = 0; i < ids.length; i++) {
            long id = ids[i];
            cpu[i] = THREAD_BEAN.getThreadCpuTime(id);
            names[i] = cachedThreadName(id);
        }
        return new ThreadCpuSnapshot(ids, cpu, names);
    }

    /**
     * {@return the per-thread CPU split of one interval} as
     * {@code [client, server, others, topOther, topOtherIndex]}: the client thread's CPU
     * delta (identified by {@code clientThreadId}), the integrated server thread's (the
     * thread the end snapshot names {@link #SERVER_THREAD_NAME}), the sum over every
     * other thread, the largest single other thread's delta, and that thread's index in
     * the end snapshot (for its name; -1 when no other thread burned CPU). A thread
     * present only in the end snapshot was born inside the interval and counts its whole
     * CPU time; a thread missing from the end snapshot died inside the interval and is
     * lost. Negative CPU reads (a thread dying mid-walk) are skipped, never diffed. A
     * {@code null} snapshot on either side files every value -1 - unmeasured, never zero.
     */
    static long[] diffThreadCpu(ThreadCpuSnapshot start, ThreadCpuSnapshot end, long clientThreadId) {
        long[] unmeasured = {-1L, -1L, -1L, -1L, -1L};
        if (start == null || end == null) {
            return unmeasured;
        }
        long[] startIds = start.ids;
        long[] startNanos = start.cpuNanos;
        int startLen = startIds.length;
        long client = -1L;
        long server = -1L;
        long others = 0L;
        long topOther = -1L;
        long topIndex = -1L;
        boolean anyOther = false;
        for (int i = 0; i < end.ids.length; i++) {
            long endCpu = end.cpuNanos[i];
            if (endCpu < 0L) {
                continue;
            }
            long id = end.ids[i];
            long before = -1L;
            if (i < startLen && startIds[i] == id) {
                before = startNanos[i];
            } else {
                for (int j = 0; j < startLen; j++) {
                    if (startIds[j] == id) {
                        before = startNanos[j];
                        break;
                    }
                }
            }
            long delta = before < 0L ? endCpu : Math.max(0L, endCpu - before);
            if (end.ids[i] == clientThreadId) {
                client = delta;
            } else if (isServerThreadName(end.names[i])) {
                server = delta;
            } else {
                anyOther = true;
                others += delta;
                if (delta > topOther) {
                    topOther = delta;
                    topIndex = i;
                }
            }
        }
        return new long[] {client, server, anyOther ? others : -1L, topOther, topIndex};
    }

    /** {@return the thread name at {@code index} in a snapshot}, or {@code null} when unmeasured. */
    static String snapshotThreadName(ThreadCpuSnapshot snapshot, long index) {
        if (snapshot == null || index < 0L || index >= snapshot.names.length) {
            return null;
        }
        return snapshot.names[(int) index];
    }

    /**
     * {@return the part of an outside interval the client thread was not on CPU}:
     * {@code outside - clientCpu}, floored at zero. -1 when either side is unmeasured -
     * a missing CPU clock must fake neither an on-CPU reading nor a wait.
     */
    static long outsideWaitNanos(long outsideNanos, long clientCpuNanos) {
        if (outsideNanos < 0L || clientCpuNanos < 0L) {
            return -1L;
        }
        return Math.max(0L, outsideNanos - clientCpuNanos);
    }

    /**
     * Files the outside interval's per-thread CPU split into {@code row} from
     * {@code threadCpu}, in {@link FrameBudgetTimings#lastOutsideThreadCpu} order
     * (client, server, others, topOther), with the top other thread's name. A short or
     * missing array leaves every part unmeasured rather than guessing.
     */
    static void fillOutsideThreadCpu(Row row, long[] threadCpu, String topThreadName) {
        if (threadCpu == null || threadCpu.length < 4) {
            row.outsideClientCpuNanos = -1L;
            row.outsideServerCpuNanos = -1L;
            row.outsideOtherCpuNanos = -1L;
            row.outsideTopOtherCpuNanos = -1L;
            row.outsideTopThreadName = null;
            return;
        }
        row.outsideClientCpuNanos = threadCpu[0];
        row.outsideServerCpuNanos = threadCpu[1];
        row.outsideOtherCpuNanos = threadCpu[2];
        row.outsideTopOtherCpuNanos = threadCpu[3];
        row.outsideTopThreadName = topThreadName;
    }

    /**
     * Files the frame's named tail spans into {@code row} from its budget {@code split},
     * in {@link FrameBudgetTimings#split} order: record (1), batch (2), submit (3),
     * slot (5), present (6), acquire (7). Fence (4) is not duplicated - it already prints
     * as the row's {@code fenceMs} - and packRecord (8) rides with the pack columns.
     */
    /**
     * Files the tail interval's per-thread CPU split into {@code row} from
     * {@code threadCpu}, in {@link FrameBudgetTimings#lastTailThreadCpu} order
     * (client, server, others, topOther), with the top other thread's name. The
     * loopTail twin of {@link #fillOutsideThreadCpu}: the snapshots bracket the
     * boundary-to-present interval, so the split answers the type-B question
     * (issue #1654, q-facet-v040-1730) - inside a tail that no named span
     * accounts for, who was on CPU and who was waiting. A short or missing array
     * leaves every part unmeasured rather than guessing.
     */
    static void fillTailThreadCpu(Row row, long[] threadCpu, String topThreadName) {
        if (threadCpu == null || threadCpu.length < 4) {
            row.tailClientCpuNanos = -1L;
            row.tailServerCpuNanos = -1L;
            row.tailOtherCpuNanos = -1L;
            row.tailTopOtherCpuNanos = -1L;
            row.tailTopThreadName = null;
            return;
        }
        row.tailClientCpuNanos = threadCpu[0];
        row.tailServerCpuNanos = threadCpu[1];
        row.tailOtherCpuNanos = threadCpu[2];
        row.tailTopOtherCpuNanos = threadCpu[3];
        row.tailTopThreadName = topThreadName;
    }

    /**
     * {@return the tail interval's unnamed remainder}: the part of the tail that
     * neither the fence wait (the frames-in-flight fence at the frame head - the
     * renderer blocking until the GPU signals the slot's previous frame is done),
     * nor the named tail spans, nor the pack executor's CPU bracket accounts for.
     * This is the {@code unallocated} column the 1728 type-B leg computed by hand
     * from the printed row (249.9 ms on its strongest frame); filing it on the row
     * makes the next leg's reading arithmetic-free. -1 when the tail or the pack
     * bracket is unmeasured. Floored at zero: the named spans carry the phase
     * offsets and double counts {@link #residualNanos} documents, so a small
     * negative remainder is that bias, and -1 stays reserved for unmeasured.
     */
    /**
     * {@return the tail interval's client CPU split by processing stage}, as
     * {@code [render, flushSubmit, present, rest]}: the client thread's own CPU
     * clock read at the boundary that opens the tail, at the swap-point flush
     * that ends the rendering stage, at the frame-boundary submit's completion,
     * and at the present that closes the tail. {@code rest} is the interval's
     * total client CPU (the {@code loopTailCpuMs} client part, from the
     * all-thread snapshot diff) minus the three stages, floored at zero - the
     * two clocks read the same thread over the same interval, so a small
     * negative residue is read noise between them, and -1 stays reserved for
     * unmeasured. Any missing checkpoint (a negative read, or a stage mark the
     * frame never took) files every part -1: a stage split with a hole in the
     * middle would silently charge the missing stage to its neighbour.
     */
    static long[] tailStageSegments(long startCpuNanos, long swapCpuNanos, long submitCpuNanos,
            long presentCpuNanos, long clientCpuNanos) {
        long[] unmeasured = {-1L, -1L, -1L, -1L};
        if (startCpuNanos < 0L || swapCpuNanos < 0L || submitCpuNanos < 0L
                || presentCpuNanos < 0L || clientCpuNanos < 0L) {
            return unmeasured;
        }
        long render = Math.max(0L, swapCpuNanos - startCpuNanos);
        long flushSubmit = Math.max(0L, submitCpuNanos - swapCpuNanos);
        long present = Math.max(0L, presentCpuNanos - submitCpuNanos);
        long rest = Math.max(0L, clientCpuNanos - render - flushSubmit - present);
        return new long[] {render, flushSubmit, present, rest};
    }

    /**
     * Files the tail interval's stage CPU split into {@code row} from
     * {@code stageCpu}, in {@link #tailStageSegments} order (render,
     * flushSubmit, present, rest). A short or missing array leaves every part
     * unmeasured rather than guessing.
     */
    static void fillTailStageCpu(Row row, long[] stageCpu) {
        if (stageCpu == null || stageCpu.length < 4) {
            row.tailStageRenderCpuNanos = -1L;
            row.tailStageFlushSubmitCpuNanos = -1L;
            row.tailStagePresentCpuNanos = -1L;
            row.tailStageRestCpuNanos = -1L;
            return;
        }
        row.tailStageRenderCpuNanos = stageCpu[0];
        row.tailStageFlushSubmitCpuNanos = stageCpu[1];
        row.tailStagePresentCpuNanos = stageCpu[2];
        row.tailStageRestCpuNanos = stageCpu[3];
    }

    /**
     * {@return the render stage's own client CPU split}, as
     * {@code [worldPassEnd, hand, postWorld, gui, screen, rest]}: the render
     * stage of {@link #tailStageSegments} (the frame boundary inside
     * {@code captureWorldSnapshot} to the swap point) subdivided at the seats
     * the 1749 leg's verdict named (issue #1654, q-facet-v040-1751).
     * {@code worldPassEnd} is the boundary-to-{@code renderWorld}-return
     * checkpoint diff: the capture remainder after the boundary, the rest of
     * {@code renderWorldPass} and the world pass' end glue - and, inside it,
     * the frames-in-flight fence wait's CPU side, whose wall already files as
     * the row's {@code fenceMs}, so a {@code worldPassEnd} that tracks
     * {@code fenceMs} names the fence seat while one far above it names CPU
     * work. {@code hand} is the accumulated CPU of the hand bracket inside
     * that same span (a subset of {@code worldPassEnd}, filed beside it rather
     * than subtracted from it). {@code postWorld} is the world-return-to-swap
     * checkpoint diff minus the two brackets that run inside it, {@code gui}
     * (the HUD overlay) and {@code screen} (an open screen's draw), which file
     * as their own accumulated parts. {@code rest} is the render total the
     * checkpoints and brackets do not cover, floored at zero. Any missing
     * checkpoint (a frame that never returned from {@code renderWorld}, or an
     * unsupported thread CPU clock) files every part -1, the same rule as
     * {@link #tailStageSegments}: a split with a hole would silently charge
     * the missing part to its neighbour. The bracket accumulators file 0 when
     * the bracket never ran - a real zero, not an unmeasured value.
     */
    static long[] renderStageSegments(long startCpuNanos, long worldEndCpuNanos, long swapCpuNanos,
            long handCpuNanos, long guiCpuNanos, long screenCpuNanos, long renderCpuNanos) {
        long[] unmeasured = {-1L, -1L, -1L, -1L, -1L, -1L};
        if (startCpuNanos < 0L || worldEndCpuNanos < 0L || swapCpuNanos < 0L || renderCpuNanos < 0L) {
            return unmeasured;
        }
        long worldPassEnd = Math.max(0L, worldEndCpuNanos - startCpuNanos);
        long hand = Math.max(0L, handCpuNanos);
        long gui = Math.max(0L, guiCpuNanos);
        long screen = Math.max(0L, screenCpuNanos);
        long postWorld = Math.max(0L, swapCpuNanos - worldEndCpuNanos - gui - screen);
        long rest = Math.max(0L, renderCpuNanos - worldPassEnd - postWorld - gui - screen);
        return new long[] {worldPassEnd, hand, postWorld, gui, screen, rest};
    }

    /**
     * Files the render stage's split into {@code row} from {@code renderCpu},
     * in {@link #renderStageSegments} order (worldPassEnd, hand, postWorld,
     * gui, screen, rest). A short or missing array leaves every part
     * unmeasured rather than guessing.
     */
    static void fillRenderStageCpu(Row row, long[] renderCpu) {
        if (renderCpu == null || renderCpu.length < 6) {
            row.renderStageWorldPassEndCpuNanos = -1L;
            row.renderStageHandCpuNanos = -1L;
            row.renderStagePostWorldCpuNanos = -1L;
            row.renderStageGuiCpuNanos = -1L;
            row.renderStageScreenCpuNanos = -1L;
            row.renderStageRestCpuNanos = -1L;
            return;
        }
        row.renderStageWorldPassEndCpuNanos = renderCpu[0];
        row.renderStageHandCpuNanos = renderCpu[1];
        row.renderStagePostWorldCpuNanos = renderCpu[2];
        row.renderStageGuiCpuNanos = renderCpu[3];
        row.renderStageScreenCpuNanos = renderCpu[4];
        row.renderStageRestCpuNanos = renderCpu[5];
    }

    /**
     * {@return the post-world span's own client CPU split}, as
     * {@code [packEnd, rest]}: {@code packEnd} is the accumulated CPU of the
     * pack pass-end bracket inside the span (filed beside the span rather
     * than subtracted from a checkpoint diff, the same shape as the render
     * stage's {@code hand} part), and {@code rest} is what the span leaves
     * after it, floored at zero. A negative span (the parent render split
     * unmeasured) files both parts -1; a bracket that never ran files a real
     * zero.
     */
    static long[] postWorldSegments(long postWorldCpuNanos, long packEndCpuNanos) {
        if (postWorldCpuNanos < 0L) {
            return new long[] {-1L, -1L};
        }
        long packEnd = Math.max(0L, packEndCpuNanos);
        long rest = Math.max(0L, postWorldCpuNanos - packEnd);
        return new long[] {packEnd, rest};
    }

    /**
     * Files the post-world split into {@code row} from {@code postWorldCpu},
     * in {@link #postWorldSegments} order (packEnd, rest). A short or missing
     * array leaves both parts unmeasured rather than guessing.
     */
    static void fillPostWorldCpu(Row row, long[] postWorldCpu) {
        if (postWorldCpu == null || postWorldCpu.length < 2) {
            row.postWorldPackEndCpuNanos = -1L;
            row.postWorldRestCpuNanos = -1L;
            return;
        }
        row.postWorldPackEndCpuNanos = postWorldCpu[0];
        row.postWorldRestCpuNanos = postWorldCpu[1];
    }

    /**
     * {@return the post-world rest's own client CPU split}, as
     * {@code [blit, fmlEnd, glue]} (q-facet-v040-1764, issue #1654): {@code blit} is the
     * accumulated CPU of the closing framebuffer blit bracket
     * ({@code MinecraftMixin.facet$timedFramebufferRender}'s fall-through call), {@code fmlEnd}
     * is the accumulated CPU of the FML render-tick-end bracket, and {@code glue} is what the
     * rest leaves after both, floored at zero - the vanilla/Forge glue neither bracket names.
     * A negative rest (the parent post-world split unmeasured) files all parts -1; a bracket
     * that never ran files a real zero.
     */
    static long[] restSegments(long restCpuNanos, long blitCpuNanos, long fmlEndCpuNanos) {
        if (restCpuNanos < 0L) {
            return new long[] {-1L, -1L, -1L};
        }
        long blit = Math.max(0L, blitCpuNanos);
        long fmlEnd = Math.max(0L, fmlEndCpuNanos);
        long glue = Math.max(0L, restCpuNanos - blit - fmlEnd);
        return new long[] {blit, fmlEnd, glue};
    }

    /**
     * Files the rest split into {@code row} from {@code restCpu}, in
     * {@link #restSegments} order (blit, fmlEnd, glue). A short or missing
     * array leaves every part unmeasured rather than guessing.
     */
    static void fillRestCpu(Row row, long[] restCpu) {
        if (restCpu == null || restCpu.length < 3) {
            row.restBlitCpuNanos = -1L;
            row.restFmlEndCpuNanos = -1L;
            row.restGlueCpuNanos = -1L;
            return;
        }
        row.restBlitCpuNanos = restCpu[0];
        row.restFmlEndCpuNanos = restCpu[1];
        row.restGlueCpuNanos = restCpu[2];
    }

    /**
     * {@return the rest glue's own client CPU split}, as
     * {@code [frameEnd, toast, hudTail, unbindHint, blitHead, swapPrologue, rest]}
     * (q-facet-v040-1770 and q-facet-v040-1774, issue #1654): the
     * 1764 leg's verdict left the glue at over 99% of the post-world rest, and the
     * static census of the span between {@code renderWorld}'s return and the swap
     * point names exactly three unbracketed Facet seats inside it. {@code frameEnd}
     * is the accumulated CPU of the frame-end bracket
     * ({@code EntityRendererMixin.facet$frameEnd}'s {@code FramePassTimings.endFrame}
     * plus {@code ShaderManager.endFrame} calls, which run at
     * {@code updateCameraAndRender}'s return with no bracket of their own),
     * {@code toast} is the accumulated CPU of the toast draw bracket
     * ({@code MinecraftMixin.facet$timedToastDraw}, timed until now only by the
     * loop span's render pieces, which the render-stage split never subtracts), and
     * {@code hudTail} is the accumulated CPU of the HUD tail bracket (the part of
     * {@code GuiIngameMixin.facet$guiTimedEnd} that runs after the GUI bracket
     * closes: the pass-timing close, {@code HudCacheController.frameEnd} and the
     * GUI texture trace's window close). The 1772 leg then measured the glue's
     * remainder {@code rest} at 99.8% of a 193.6 ms glue spike with all three
     * brackets at ~0, and the second census named three more Facet seats inside
     * that rest: {@code unbindHint} is the framebuffer-unbind HEAD hook
     * ({@code FramebufferMixin.facet$beforeUnbind}: a glGetError probe plus the
     * {@code bindFramebuffer(0, false)} hint, which on a target change flushes
     * the old target's pending immediate work in the funnel - real recording
     * CPU, charged here rather than to the HUD that queued it), {@code blitHead}
     * is the closing blit redirect's head
     * ({@code MinecraftMixin.facet$timedFramebufferRender} before the blit
     * bracket opens: the pending-screenshot drain and the present-borrow check;
     * on the borrow-live path the bracket never opens, so the whole redirect
     * head filed as rest), and {@code swapPrologue} is the swap point's own
     * prologue ({@code MinecraftMixin.facet$presentAtSwapPoint} from the
     * {@code updateDisplay} head to the flush call that stamps the swap: the
     * latched window-renderer check, the swapchain-failure poll and the
     * bounded swap-point print). {@code rest} is what the glue leaves after
     * all six, floored at zero - the vanilla run loop's own glue (profiler
     * section churn, matrix stack calls, the stream indicator's overlay
     * setup) and the conditional vanilla seats the census names (the world
     * icon capture, the debug profiler chart). A negative glue (the parent rest split
     * unmeasured) files all parts -1; a bracket that never ran files a real zero.
     */
    static long[] glueSegments(long glueCpuNanos, long frameEndCpuNanos, long toastCpuNanos,
            long hudTailCpuNanos, long unbindHintCpuNanos, long blitHeadCpuNanos,
            long swapPrologueCpuNanos) {
        if (glueCpuNanos < 0L) {
            return new long[] {-1L, -1L, -1L, -1L, -1L, -1L, -1L};
        }
        long frameEnd = Math.max(0L, frameEndCpuNanos);
        long toast = Math.max(0L, toastCpuNanos);
        long hudTail = Math.max(0L, hudTailCpuNanos);
        long unbindHint = Math.max(0L, unbindHintCpuNanos);
        long blitHead = Math.max(0L, blitHeadCpuNanos);
        long swapPrologue = Math.max(0L, swapPrologueCpuNanos);
        long rest = Math.max(0L, glueCpuNanos - frameEnd - toast - hudTail
                - unbindHint - blitHead - swapPrologue);
        return new long[] {frameEnd, toast, hudTail, unbindHint, blitHead, swapPrologue, rest};
    }

    /**
     * Files the glue split into {@code row} from {@code glueCpu}, in
     * {@link #glueSegments} order (frameEnd, toast, hudTail, unbindHint,
     * blitHead, swapPrologue, rest). A short or missing array leaves every
     * part unmeasured rather than guessing.
     */
    static void fillGlueCpu(Row row, long[] glueCpu) {
        if (glueCpu == null || glueCpu.length < 7) {
            row.glueFrameEndCpuNanos = -1L;
            row.glueToastCpuNanos = -1L;
            row.glueHudTailCpuNanos = -1L;
            row.glueUnbindHintCpuNanos = -1L;
            row.glueBlitHeadCpuNanos = -1L;
            row.glueSwapPrologueCpuNanos = -1L;
            row.glueRestCpuNanos = -1L;
            return;
        }
        row.glueFrameEndCpuNanos = glueCpu[0];
        row.glueToastCpuNanos = glueCpu[1];
        row.glueHudTailCpuNanos = glueCpu[2];
        row.glueUnbindHintCpuNanos = glueCpu[3];
        row.glueBlitHeadCpuNanos = glueCpu[4];
        row.glueSwapPrologueCpuNanos = glueCpu[5];
        row.glueRestCpuNanos = glueCpu[6];
    }

    /** {@return the present-borrow state name a correlation row prints for {@code state}}. */
    static String borrowName(int state) {
        return switch (state) {
            case FrameBudgetTimings.BORROW_LIVE -> "live";
            case FrameBudgetTimings.BORROW_MISS -> "miss";
            case FrameBudgetTimings.BORROW_NONE -> "none";
            default -> "-";
        };
    }

    static long tailUnnamedNanos(long tailNanos, long fenceNanos, long[] split, long packExecNanos) {
        if (tailNanos < 0L || packExecNanos < 0L) {
            return -1L;
        }
        long named = fenceNanos + split[1] + split[2] + split[3] + split[5] + split[6] + split[7];
        return Math.max(0L, tailNanos - named - packExecNanos);
    }

    static void fillTailParts(Row row, long[] split) {
        row.tailRecordNanos = split[1];
        row.tailBatchNanos = split[2];
        row.tailSubmitNanos = split[3];
        row.tailSlotNanos = split[5];
        row.tailPresentNanos = split[6];
        row.tailAcquireNanos = split[7];
    }

    /** {@return the shadow decision name a correlation row prints for {@code decision}}. */
    static String shadowName(int decision) {
        return switch (decision) {
            case SHADOW_REBUILT -> "rebuilt";
            case SHADOW_REUSED -> "reused";
            case SHADOW_PARTIAL -> "partial";
            default -> "none";
        };
    }

    /**
     * {@return the wall-minus-loop residual of one frame}: the wall time neither the loop
     * span's outside and tail nor the budget's named spans account for. -1 when either loop
     * part is unmeasured - a residual computed against a missing part would name time the
     * loop span may well hold. Not floored: the {@code batch} span's documented double count
     * (it can wrap a flush also counted in {@code submit}) biases the result low, and a small
     * negative value is that bias showing itself rather than an error to clamp away.
     *
     * @param split the frame's budget split, in {@link FrameBudgetTimings#split} order
     */
    static long residualNanos(long wallNanos, long outsideNanos, long tailNanos, long[] split) {
        if (outsideNanos < 0L || tailNanos < 0L) {
            return -1L;
        }
        long spans = 0L;
        for (int i = 1; i <= 8; i++) {
            spans += split[i];
        }
        return wallNanos - outsideNanos - tailNanos - spans;
    }

    /**
     * Files one frame and returns its {@code FACET_FRAME_TAIL} line, or {@code null} when the
     * frame was not over the threshold, or was over it past the line budget (counted for the
     * summary instead).
     * <p>
     * Called from {@link FrameBudgetTimings}' filing path on the client thread, once per
     * frame, only while {@link #armed()}. The CPU/GC snapshots advance on every armed frame,
     * printed or not: the deltas a printed row reports must be that frame's own, not the sum
     * since the last printed line. The pack CPU parts are read from
     * {@link FramePassTimings}' last filed pass frame at this moment; the shadow decision,
     * the GPU stage times, the previous tick's parts and the fixture's tick are the latest
     * values their owners published (see the class comment for the phase each one carries).
     *
     * @param split        the frame's budget split, in {@link FrameBudgetTimings#split} order
     * @param outsideParts the loop span's outside sample this boundary filed, in
     *                     {@link FrameBudgetTimings#lastOutsideParts} order; negative entries
     *                     are unmeasured
     */
    static String noteFrame(long frameIndex, long tickIndex, long frameNanos, long[] split,
            long[] outsideParts) {
        long cpuNow = WinHeadSlowTimings.currentThreadCpuNanos();
        long[] gcNow = WinHeadSlowTimings.gcTotals();
        Row row = new Row();
        row.frameIndex = frameIndex;
        row.tickIndex = tickIndex;
        row.wallNanos = frameNanos;
        row.cpuNanos = frameSnapshotValid && cpuNow >= 0L && prevFrameCpuNanos >= 0L
                ? Math.max(0L, cpuNow - prevFrameCpuNanos) : -1L;
        row.dGcCount = frameSnapshotValid ? Math.max(0L, gcNow[0] - prevFrameGcCount) : -1L;
        row.dGcMs = frameSnapshotValid ? Math.max(0L, gcNow[1] - prevFrameGcTimeMs) : -1L;
        row.drainNanos = frameDrainNanos;
        frameDrainNanos = 0L;
        if (row.drainNanos > 50_000L) {
            drainFramesOver005++;
        }
        row.shadowDecision = lastShadowDecision;
        row.fenceNanos = split[4];
        row.fencePrevNanos = prevFenceValid ? prevFenceNanos : -1L;
        row.outsideNanos = outsideParts[0];
        fillOutsideParts(row, outsideParts);
        fillOutsideThreadCpu(row, FrameBudgetTimings.lastOutsideThreadCpu(),
                FrameBudgetTimings.lastOutsideTopThreadName());
        fillTailParts(row, split);
        long serverCpuNow = serverThreadCpuNanos();
        row.serverCpuNanos = frameServerSnapshotValid
                ? serverCpuDelta(prevFrameServerCpuNanos, serverCpuNow) : -1L;
        row.prevTickServerCpuNanos = lastTickServerCpuNanos;
        prevFrameServerCpuNanos = serverCpuNow;
        frameServerSnapshotValid = true;
        row.tailNanos = FrameBudgetTimings.lastTailNanos();
        fillTailThreadCpu(row, FrameBudgetTimings.lastTailThreadCpu(),
                FrameBudgetTimings.lastTailTopThreadName());
        fillTailStageCpu(row, FrameBudgetTimings.lastTailStageCpu());
        fillRenderStageCpu(row, FrameBudgetTimings.lastRenderStageCpu());
        fillPostWorldCpu(row, FrameBudgetTimings.lastPostWorldCpu());
        fillRestCpu(row, FrameBudgetTimings.lastRestCpu());
        fillGlueCpu(row, FrameBudgetTimings.lastGlueCpu());
        row.restBorrowState = FrameBudgetTimings.lastRestBorrow();
        row.tailUnnamedNanos = tailUnnamedNanos(row.tailNanos, row.fenceNanos, split,
                FramePassTimings.lastFrameBracketNanos("packExec"));
        row.residualNanos = residualNanos(frameNanos, row.outsideNanos, row.tailNanos, split);
        row.prevTickIndex = lastTickIndex;
        row.prevTickWallNanos = lastTickWallNanos;
        row.prevTickCpuNanos = lastTickCpuNanos;
        row.prevTickGcCount = lastTickGcCount;
        row.prevTickGcMs = lastTickGcMs;
        row.fixtureTickIndex = fixtureTickIndex;
        row.fixtureTickNanos = fixtureTickNanos;
        row.packExecNanos = FramePassTimings.lastFrameBracketNanos("packExec");
        row.packExecShadowNanos = FramePassTimings.lastFrameBracketNanos("packExecShadow");
        row.packExecGbuffersNanos = FramePassTimings.lastFrameBracketNanos("packExecGbuffers");
        row.packExecFullscreenNanos = FramePassTimings.lastFrameBracketNanos("packExecFullscreen");
        row.gpuShadowNanos = gpuShadowNanos;
        row.gpuGbuffersNanos = gpuGbuffersNanos;
        row.gpuFullscreenNanos = gpuFullscreenNanos;
        prevFrameCpuNanos = cpuNow;
        prevFrameGcCount = gcNow[0];
        prevFrameGcTimeMs = gcNow[1];
        frameSnapshotValid = true;
        prevFenceNanos = split[4];
        prevFenceValid = true;
        return evaluate(row, BUDGET);
    }

    /**
     * {@return whether this frame is ticked (warm)}: at least one tick has completed under
     * this instrument's own counter. The classification reads the row's {@code prevTickIndex}
     * - this instrument's own {@code lastTickIndex}, filed by {@link #noteFrame} - rather
     * than the row's {@code tickIndex}. The {@code tickIndex} the caller originally took
     * from {@link TickTimings#currentTickIndex()} does not advance while
     * {@code TickTimings} itself is disabled, so classifying on it filed every warm frame of
     * a frameTail-only run as pre-tick and spent the whole output on the first
     * {@link #MAX_PRE_TICK_LINES} cold frames (issue #1654, facet-1711leg2-1213); the caller
     * now passes this instrument's own {@link #currentTickIndex()} for the printed field,
     * but classification stays on the last <em>completed</em> tick, the phase the window
     * question is asked in.
     */
    static boolean ticked(Row row) {
        return row.prevTickIndex > 0L;
    }

    /**
     * {@return whether this frame sits inside the warm window}: ticked, and the last
     * completed tick - the same instrument counter {@link #ticked(Row)} reads, never the
     * caller-supplied {@code tickIndex} - has reached {@link #WARM_TICK}. Warm frames draw
     * on the dedicated {@link #MAX_WARM_LINES} budget.
     */
    static boolean warm(Row row) {
        return ticked(row) && row.prevTickIndex >= WARM_TICK;
    }

    /** Applies the threshold and the line budget to one frame and formats its line. */
    static String evaluate(Row row, LineBudget budget) {
        if (!overThreshold(row.wallNanos)) {
            return null;
        }
        if (!budget.claim(ticked(row), warm(row))) {
            return null;
        }
        installSummaryHook();
        return formatLine(row);
    }

    /** Builds the printed line from one frame's measured parts. Pure, so the format is testable. */
    static String formatLine(Row r) {
        return "[Facet] FACET_FRAME_TAIL frame=" + r.frameIndex
                + " tick=" + r.tickIndex
                + " wallMs=" + ms(r.wallNanos)
                + " cpuMs=" + msOrUnmeasured(r.cpuNanos)
                + " offCpuMs=" + msOrUnmeasured(offCpuNanos(r.wallNanos, r.cpuNanos))
                + " dGc=" + (r.dGcCount < 0L ? "-1/-1" : r.dGcCount + "/" + r.dGcMs)
                + " shadow=" + shadowName(r.shadowDecision)
                + " fenceMs=" + ms(r.fenceNanos)
                + " fencePrevMs=" + msOrUnmeasured(r.fencePrevNanos)
                + " drainMs=" + ms(r.drainNanos)
                + " loopMs[outside=" + msOrUnmeasured(r.outsideNanos)
                + " tail=" + msOrUnmeasured(r.tailNanos) + "]"
                + " outsidePartsMs[pacing=" + msOrUnmeasured(r.outsidePacingNanos)
                + " events=" + msOrUnmeasured(r.outsideEventsNanos)
                + " display=" + msOrUnmeasured(r.outsideDisplayNanos)
                + " loopRest=" + msOrUnmeasured(r.outsideRestNanos) + "]"
                + " loopRestCpuMs[client=" + msOrUnmeasured(r.outsideClientCpuNanos)
                + " server=" + msOrUnmeasured(r.outsideServerCpuNanos)
                + " others=" + msOrUnmeasured(r.outsideOtherCpuNanos)
                + " topOther=" + msOrUnmeasured(r.outsideTopOtherCpuNanos)
                + " topThread=" + (r.outsideTopThreadName == null ? "-"
                        : r.outsideTopThreadName.replace(' ', '_'))
                + " wait=" + msOrUnmeasured(outsideWaitNanos(r.outsideNanos, r.outsideClientCpuNanos)) + "]"
                + " residualMs=" + msOrUnmeasured(r.residualNanos)
                + " loopTailCpuMs[client=" + msOrUnmeasured(r.tailClientCpuNanos)
                + " server=" + msOrUnmeasured(r.tailServerCpuNanos)
                + " others=" + msOrUnmeasured(r.tailOtherCpuNanos)
                + " topOther=" + msOrUnmeasured(r.tailTopOtherCpuNanos)
                + " topThread=" + (r.tailTopThreadName == null ? "-"
                        : r.tailTopThreadName.replace(' ', '_'))
                + " wait=" + msOrUnmeasured(outsideWaitNanos(r.tailNanos, r.tailClientCpuNanos))
                + " unnamed=" + msOrUnmeasured(r.tailUnnamedNanos) + "]"
                + " loopTailStageCpuMs[render=" + msOrUnmeasured(r.tailStageRenderCpuNanos)
                + " flushSubmit=" + msOrUnmeasured(r.tailStageFlushSubmitCpuNanos)
                + " present=" + msOrUnmeasured(r.tailStagePresentCpuNanos)
                + " rest=" + msOrUnmeasured(r.tailStageRestCpuNanos) + "]"
                + " loopTailRenderStageCpuMs[worldPassEnd=" + msOrUnmeasured(r.renderStageWorldPassEndCpuNanos)
                + " hand=" + msOrUnmeasured(r.renderStageHandCpuNanos)
                + " postWorld=" + msOrUnmeasured(r.renderStagePostWorldCpuNanos)
                + " gui=" + msOrUnmeasured(r.renderStageGuiCpuNanos)
                + " screen=" + msOrUnmeasured(r.renderStageScreenCpuNanos)
                + " rest=" + msOrUnmeasured(r.renderStageRestCpuNanos) + "]"
                + " loopTailPostWorldCpuMs[packEnd=" + msOrUnmeasured(r.postWorldPackEndCpuNanos)
                + " rest=" + msOrUnmeasured(r.postWorldRestCpuNanos) + "]"
                + " loopTailRestCpuMs[blit=" + msOrUnmeasured(r.restBlitCpuNanos)
                + " fmlEnd=" + msOrUnmeasured(r.restFmlEndCpuNanos)
                + " glue=" + msOrUnmeasured(r.restGlueCpuNanos) + "]"
                + " loopTailGlueCpuMs[frameEnd=" + msOrUnmeasured(r.glueFrameEndCpuNanos)
                + " toast=" + msOrUnmeasured(r.glueToastCpuNanos)
                + " hudTail=" + msOrUnmeasured(r.glueHudTailCpuNanos)
                + " unbindHint=" + msOrUnmeasured(r.glueUnbindHintCpuNanos)
                + " blitHead=" + msOrUnmeasured(r.glueBlitHeadCpuNanos)
                + " swapPrologue=" + msOrUnmeasured(r.glueSwapPrologueCpuNanos)
                + " rest=" + msOrUnmeasured(r.glueRestCpuNanos) + "]"
                + " borrow=" + borrowName(r.restBorrowState)
                + " tailPartsMs[record=" + msOrUnmeasured(r.tailRecordNanos)
                + " batch=" + msOrUnmeasured(r.tailBatchNanos)
                + " submit=" + msOrUnmeasured(r.tailSubmitNanos)
                + " slot=" + msOrUnmeasured(r.tailSlotNanos)
                + " present=" + msOrUnmeasured(r.tailPresentNanos)
                + " acquire=" + msOrUnmeasured(r.tailAcquireNanos) + "]"
                + " prevTick[tick=" + r.prevTickIndex
                + " wall=" + msOrUnmeasured(r.prevTickWallNanos)
                + " cpu=" + msOrUnmeasured(r.prevTickCpuNanos)
                + " gc=" + (r.prevTickGcCount < 0L ? "-1/-1" : r.prevTickGcCount + "/" + r.prevTickGcMs)
                + " srvCpu=" + msOrUnmeasured(r.prevTickServerCpuNanos)
                + " fixture=" + msOrUnmeasured(r.fixtureTickNanos)
                + " fixtureTick=" + r.fixtureTickIndex + "]"
                + " srvCpuMs=" + msOrUnmeasured(r.serverCpuNanos)
                + " packExecMs=" + msOrUnmeasured(r.packExecNanos)
                + " packExecPartsMs[shadow=" + msOrUnmeasured(r.packExecShadowNanos)
                + " gbuffers=" + msOrUnmeasured(r.packExecGbuffersNanos)
                + " fullscreen=" + msOrUnmeasured(r.packExecFullscreenNanos) + "]"
                + " packGpuMs[shadow=" + msOrUnmeasured(r.gpuShadowNanos)
                + " gbuffers=" + msOrUnmeasured(r.gpuGbuffersNanos)
                + " fullscreen=" + msOrUnmeasured(r.gpuFullscreenNanos) + "]";
    }

    /**
     * {@return the off-CPU remainder of one frame}: the wall time the client thread was not
     * on CPU. -1 when the CPU clock was unmeasured - a missing clock must fake neither an
     * on-CPU reading nor a blocked one (the same rule {@link FrameSlowTimings} states).
     */
    static long offCpuNanos(long wallNanos, long cpuNanos) {
        if (cpuNanos < 0L) {
            return -1L;
        }
        return Math.max(0L, wallNanos - cpuNanos);
    }

    /**
     * {@return the run's summary line}, or {@code null} when no frame ever crossed the threshold.
     * The decision counts are the cross-check on the rows: they count decisions the executor
     * published, so a run whose rows claim {@code reused} throughout while the counts show
     * rebuilds is a phase problem in this instrument, not a cadence finding.
     */
    static String summaryLine() {
        if (BUDGET.printed() == 0 && BUDGET.suppressed() == 0) {
            return null;
        }
        return "[Facet] FACET_FRAME_TAIL_SUMMARY printed=" + BUDGET.printed()
                + " suppressed=" + BUDGET.suppressed()
                + " thresholdMs=" + (THRESHOLD_NANOS / 1_000_000L)
                + " shadowDecisions[rebuilt=" + decisionCounts[SHADOW_REBUILT + 1]
                + " reused=" + decisionCounts[SHADOW_REUSED + 1]
                + " partial=" + decisionCounts[SHADOW_PARTIAL + 1] + "]"
                + drainSummary();
    }

    private static String drainSummary() {
        StringBuilder sb = new StringBuilder(" drain[");
        for (int i = 0; i < DRAIN_REASONS.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(DRAIN_REASONS[i]).append('=').append(drainCounts[i])
                    .append('/').append(ms(drainTotalNanos[i]))
                    .append('/').append(ms(drainMaxNanos[i]));
        }
        return sb.append("] drainFramesOver0.05ms=").append(drainFramesOver005).toString();
    }

    private static boolean summaryHookInstalled;

    /** Prints {@link #summaryLine()} at process exit; the mechanism is {@link FrameSlowTimings}'. */
    static void installSummaryHook() {
        if (summaryHookInstalled) {
            return;
        }
        summaryHookInstalled = true;
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                String line = summaryLine();
                if (line == null) {
                    return;
                }
                try {
                    java.io.PrintStream stream = new java.io.PrintStream(
                            new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                            java.nio.charset.StandardCharsets.UTF_8);
                    stream.println(line);
                    stream.flush();
                } catch (RuntimeException | LinkageError error) {
                    System.out.println(line);
                }
            }, "facet-frame-tail"));
        } catch (RuntimeException | LinkageError ignored) {
            // Shutting down already: the hook is a reporting nicety, not frame work.
        }
    }

    private static String ms(long nanos) {
        return String.format(Locale.ROOT, "%.1f", nanos / 1_000_000.0D);
    }

    /** {@return the millisecond form of a possibly-unmeasured value}: negative is -1.0, never -0.0. */
    private static String msOrUnmeasured(long nanos) {
        return nanos < 0L ? "-1.0" : ms(nanos);
    }

    /** One frame's correlation parts, filled by {@link #noteFrame} at the frame's filing. */
    static final class Row {
        long frameIndex;
        long tickIndex;
        long wallNanos;
        /** The client thread's CPU time inside the frame interval; -1 when unmeasured. */
        long cpuNanos;
        /** GC collections inside the frame interval; -1 when unmeasured (the first armed frame). */
        long dGcCount;
        long dGcMs;
        int shadowDecision;
        /** This frame's flushDeferredFrameAndAwaitIdle wait total; 0 when it paid none. */
        long drainNanos;
        long fenceNanos;
        /** The previous filed frame's fence wait; -1 on the first armed frame. */
        long fencePrevNanos;
        /** The loop span's outside sample for this boundary; -1 when none has been filed. */
        long outsideNanos;
        /** The loop span's most recent tail sample; -1 when none has been filed. */
        long tailNanos;
        /** The wall-minus-loop residual; -1 when either loop part is unmeasured. */
        long residualNanos;
        /** The outside sample's own parts; -1 each when no outside sample has been filed. */
        long outsidePacingNanos = -1L;
        long outsideEventsNanos = -1L;
        long outsideDisplayNanos = -1L;
        long outsideRestNanos = -1L;
        /** The outside interval's per-thread CPU split; -1 each when unmeasured. */
        long outsideClientCpuNanos = -1L;
        long outsideServerCpuNanos = -1L;
        long outsideOtherCpuNanos = -1L;
        long outsideTopOtherCpuNanos = -1L;
        /** The name of the thread behind {@code outsideTopOtherCpuNanos}; null when unmeasured. */
        String outsideTopThreadName;
        /** The tail interval's per-thread CPU split; -1 each when unmeasured. */
        long tailClientCpuNanos = -1L;
        long tailServerCpuNanos = -1L;
        long tailOtherCpuNanos = -1L;
        long tailTopOtherCpuNanos = -1L;
        /** The name of the thread behind {@code tailTopOtherCpuNanos}; null when unmeasured. */
        String tailTopThreadName;
        /** The tail's unnamed remainder (see {@link #tailUnnamedNanos}); -1 when unmeasured. */
        long tailUnnamedNanos = -1L;
        /** The tail's client CPU by processing stage (see {@link #tailStageSegments}); -1 each when unmeasured. */
        long tailStageRenderCpuNanos = -1L;
        long tailStageFlushSubmitCpuNanos = -1L;
        long tailStagePresentCpuNanos = -1L;
        long tailStageRestCpuNanos = -1L;
        /** The render stage's own split (see {@link #renderStageSegments}); -1 each when unmeasured. */
        long renderStageWorldPassEndCpuNanos = -1L;
        long renderStageHandCpuNanos = -1L;
        long renderStagePostWorldCpuNanos = -1L;
        long renderStageGuiCpuNanos = -1L;
        long renderStageScreenCpuNanos = -1L;
        long renderStageRestCpuNanos = -1L;
        /** The post-world span's own split (see {@link #postWorldSegments}); -1 each when unmeasured. */
        long postWorldPackEndCpuNanos = -1L;
        long postWorldRestCpuNanos = -1L;
        /** The post-world rest's own split (see {@link #restSegments}); -1 each when unmeasured. */
        long restBlitCpuNanos = -1L;
        long restFmlEndCpuNanos = -1L;
        long restGlueCpuNanos = -1L;
        long glueFrameEndCpuNanos = -1L;
        long glueToastCpuNanos = -1L;
        long glueHudTailCpuNanos = -1L;
        long glueUnbindHintCpuNanos = -1L;
        long glueBlitHeadCpuNanos = -1L;
        long glueSwapPrologueCpuNanos = -1L;
        long glueRestCpuNanos = -1L;
        /** Present-borrow state of the frame's closing blit; see {@link FrameBudgetTimings}' BORROW_*. */
        int restBorrowState = -1;
        /** The frame's named tail spans (budget split indices 1, 2, 3, 5, 6, 7). */
        long tailRecordNanos = -1L;
        long tailBatchNanos = -1L;
        long tailSubmitNanos = -1L;
        long tailSlotNanos = -1L;
        long tailPresentNanos = -1L;
        long tailAcquireNanos = -1L;
        /** The integrated server thread's CPU time inside this frame's interval; -1 when none. */
        long serverCpuNanos = -1L;
        /** The integrated server thread's CPU time inside the previous tick's interval. */
        long prevTickServerCpuNanos = -1L;
        /** The last completed tick's parts; wall/cpu -1 and gc -1/-1 until a tick is measured. */
        long prevTickIndex;
        long prevTickWallNanos;
        long prevTickCpuNanos;
        long prevTickGcCount;
        long prevTickGcMs;
        /** The fixture's last published tick span and the tick number it counts it under. */
        long fixtureTickIndex;
        long fixtureTickNanos;
        long packExecNanos;
        long packExecShadowNanos;
        long packExecGbuffersNanos;
        long packExecFullscreenNanos;
        long gpuShadowNanos;
        long gpuGbuffersNanos;
        long gpuFullscreenNanos;
    }

    /**
     * The line budget, split by tick state in the shape {@link FrameSlowTimings.LineBudget}
     * established for issue #1654: ticked frames draw on {@link #MAX_LINES}, pre-tick frames
     * on {@link #MAX_PRE_TICK_LINES}, and refusals are counted either way. Warm-window
     * frames (tick at or past {@link #WARM_TICK}) draw on the dedicated
     * {@link #MAX_WARM_LINES} budget, which neither pre-tick nor early ticked frames can
     * spend. {@link #printed()} reports the sum across all three budgets, so the summary
     * line's fields keep their meaning for existing readers.
     */
    static final class LineBudget {
        private int printedTicked;
        private int printedPreTick;
        private int printedWarm;
        private int suppressed;

        /** Claims a line for a frame outside the warm window; see {@link #claim(boolean, boolean)}. */
        boolean claim(boolean ticked) {
            return claim(ticked, false);
        }

        /**
         * {@return whether this slow frame may print}; a refusal is itself counted.
         *
         * @param ticked whether at least one tick had completed when the frame was filed
         * @param warm   whether the frame sits inside the warm window (implies {@code ticked});
         *               warm frames draw on {@link #MAX_WARM_LINES} alone
         */
        boolean claim(boolean ticked, boolean warm) {
            if (warm) {
                if (this.printedWarm < MAX_WARM_LINES) {
                    this.printedWarm++;
                    return true;
                }
            } else if (ticked) {
                if (this.printedTicked < MAX_LINES) {
                    this.printedTicked++;
                    return true;
                }
            } else if (this.printedPreTick < MAX_PRE_TICK_LINES) {
                this.printedPreTick++;
                return true;
            }
            this.suppressed++;
            return false;
        }

        int printed() {
            return this.printedTicked + this.printedPreTick + this.printedWarm;
        }

        int suppressed() {
            return this.suppressed;
        }
    }
}
