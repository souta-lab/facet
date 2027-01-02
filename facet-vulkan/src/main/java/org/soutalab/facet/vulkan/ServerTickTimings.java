package org.soutalab.facet.vulkan;

import org.soutalab.facet.harness.HarnessConfig;

import java.util.Arrays;

/**
 * Splits the <em>integrated server thread's</em> per-tick work, the seat q-facet-0028 left unmeasured.
 * <p>
 * Why this exists: gate0025e's {@code frameTailWarm} read {@code serverCpu} p95 <b>10.689 ms</b> per frame
 * interval (the integrated server thread's CPU delta between frame filings, {@link FrameTailTimings}), while
 * the client tick that {@link TickTimings} brackets totals only p95 2.774 ms CPU. No client-tick bracket
 * accounts for the server tail, and no instrument bracketed the server thread's own phases at all - the
 * breakdown was stated as unmeasured rather than inferred. This class is that missing instrument: it runs
 * on the server thread itself, so its clock is that thread's CPU time
 * ({@code ThreadMXBean.getCurrentThreadCpuTime}, the same clock {@code serverCpu} is ultimately built
 * from), and it files one row per server tick in the same warm-window percentile form as the tick split.
 * <p>
 * The total is {@code MinecraftServer.updateTimeLightAndEntities} head to return - the per-tick work the
 * server thread does (the run loop's sleep / next-tick scheduling around it is deliberately outside, the
 * same way {@code TickTimings}' total is {@code runTick} head to return). The one top-level bracket is
 * {@code srvWorldTick} ({@code WorldServer.tick}, summed over every world the server ticks), and the
 * per-tick residual ({@code total - srvWorldTick}, a per-tick difference filed beside the total, never a
 * difference of percentiles) is everything else in the total: the future-task drain, the network and
 * player-list ticks, and the tickables. Inside {@code srvWorldTick}, two children are reported but never
 * subtracted: {@code srvEnt} ({@code World.updateEntities} on a server world) and {@code srvBlocks}
 * ({@code WorldServer.updateBlocks}); {@code srvWorldRest} in the report is {@code srvWorldTick}'s p50
 * minus those two children's p50s, printed as a memo only - the authoritative residual is the per-tick one.
 * Chunk work has no method seam of its own at this level and rides inside {@code srvWorldRest}; the report
 * says so rather than naming a bucket it did not measure.
 * <p>
 * Off unless the harness asks for it ({@code serverTickTimings=true} in the harness file). The window is
 * counted in server ticks with a world loaded and defaults to {@code [400, 650)}, the gate0025e warm
 * window q-facet-0028 read; {@code serverTickTimingsFrom} / {@code serverTickTimingsTo} move it.
 * {@code serverTickTimingsCpu=false} falls back to the wall clock on the server thread.
 * <p>
 * The bracket storage is this class's own small table, not {@link FramePassTimings}': the server hooks
 * never run inside a frame or a client tick, and a separate table keeps the frame name table (and its
 * index-pinning tests) untouched. All state is confined to the server thread - the hooks fire only there -
 * so no synchronisation is taken on the bracket path.
 */
public final class ServerTickTimings {

    /** Bracket indices in this class's own table. */
    public static final int SRV_WORLD_TICK = 0;
    public static final int SRV_ENT = 1;
    public static final int SRV_BLOCKS = 2;
    private static final String[] NAMES = {"srvWorldTick", "srvEnt", "srvBlocks"};
    private static final int COLUMNS = NAMES.length;

    private static volatile boolean ENABLED;
    private static volatile boolean CPU_CLOCK;
    private static volatile int FROM;
    private static volatile int TO;
    private static volatile int CAPACITY;

    private static final java.lang.management.ThreadMXBean THREAD_BEAN =
            java.lang.management.ManagementFactory.getThreadMXBean();
    private static final boolean THREAD_CPU_SUPPORTED = THREAD_BEAN.isCurrentThreadCpuTimeSupported();

    private static void resolveSwitches() {
        ENABLED = HarnessConfig.bool("serverTickTimings", false);
        // The CPU clock is this instrument's default, not an opt-in: serverTickTimingsCpu is an
        // opt-out, so "nothing configured" must read as on. HarnessConfig.bool cannot say that by
        // itself - its harness default only applies while the harness switch is on, so a plain JVM
        // (the state ServerTickTimingsTest runs in, and any run that never armed the harness)
        // reads every boolean as off and the default never lands. string() returns the configured
        // value itself when one exists (the file layer is consulted with or without the switch),
        // which separates "configured" from "not configured"; when a value does exist, bool()
        // still parses it, so the one switch grammar stays the only spelling of on and off.
        CPU_CLOCK = HarnessConfig.string("serverTickTimingsCpu", null, null) == null
                || HarnessConfig.bool("serverTickTimingsCpu", true);
        FROM = HarnessConfig.integer("serverTickTimingsFrom", 400);
        TO = HarnessConfig.integer("serverTickTimingsTo", 650);
        CAPACITY = Math.max(64, TO - FROM + 8);
    }

    static {
        resolveSwitches();
    }

    /** {@return whether the server tick split is switched on}. */
    public static boolean enabled() {
        return ENABLED;
    }

    /** {@return whether this instrument's clock reads the server thread's CPU time}. */
    public static boolean cpuClock() {
        return CPU_CLOCK && THREAD_CPU_SUPPORTED;
    }

    private static long now() {
        return CPU_CLOCK && THREAD_CPU_SUPPORTED ? THREAD_BEAN.getCurrentThreadCpuTime() : System.nanoTime();
    }

    /** {@return the per-tick residual: total minus the covered top bracket, clamped at zero}. */
    static long residualFromCovered(long total, long covered) {
        return Math.max(0L, total - covered);
    }

    private static boolean open;
    private static int tickIndex;
    private static long tickStart;
    private static int recorded;
    private static boolean reported;

    private static long[] totals;
    private static long[][] sums;
    private static long[] residuals;
    private static long[] current;
    private static long[] starts;
    private static int[] depth;
    private static long[] calls;
    /** The srvWorldTick union, tracked live from its outermost opens and closes. */
    private static PassTimingCoverage coverage;

    private ServerTickTimings() {
    }

    private static void ensure() {
        if (totals != null) {
            return;
        }
        totals = new long[CAPACITY];
        sums = new long[COLUMNS][CAPACITY];
        residuals = new long[CAPACITY];
        current = new long[COLUMNS];
        starts = new long[COLUMNS];
        depth = new int[COLUMNS];
        calls = new long[COLUMNS];
        coverage = new PassTimingCoverage(1);
    }

    /**
     * Opens one server tick's bracket, at the head of {@code updateTimeLightAndEntities}.
     *
     * @param hasWorld whether the server has any world loaded; a tick without one is not counted, so the
     *                 window's tick numbers mean the same thing the fixture's {@code worldTicks} mean
     */
    public static void beginServerTick(boolean hasWorld) {
        // The tick's configuration is taken here, once per tick: the TickTimings rule (item 689).
        resolveSwitches();
        if (!ENABLED || !hasWorld) {
            open = false;
            return;
        }
        tickIndex++;
        if (tickIndex < FROM || tickIndex >= TO) {
            open = false;
            return;
        }
        ensure();
        open = true;
        tickStart = now();
        Arrays.fill(current, 0L);
        Arrays.fill(starts, 0L);
        Arrays.fill(depth, 0);
        coverage.reset();
    }

    /** Closes the server tick's bracket and files the row; prints the report when the window ends. */
    public static void endServerTick() {
        if (!ENABLED || !open) {
            return;
        }
        open = false;
        long tickEnd = now();
        long total = tickEnd - tickStart;
        if (recorded < totals.length) {
            totals[recorded] = total;
            for (int i = 0; i < COLUMNS; i++) {
                sums[i][recorded] = current[i];
            }
            residuals[recorded] = residualFromCovered(total, coverage.coveredNanos(tickEnd));
            recorded++;
        }
        if (tickIndex + 1 >= TO && !reported) {
            reported = true;
            report();
        }
    }

    /** Opens one named bracket inside the server tick. Nested brackets are allowed; the outer one keeps the time. */
    public static void begin(int index) {
        if (!open || index < 0 || index >= COLUMNS) {
            return;
        }
        calls[index]++;
        if (depth[index]++ == 0) {
            starts[index] = now();
            if (index == SRV_WORLD_TICK) {
                coverage.begin(0, starts[index]);
            }
        }
    }

    /** Closes one named bracket inside the server tick. */
    public static void end(int index) {
        if (!open || index < 0 || index >= COLUMNS || depth[index] == 0) {
            return;
        }
        if (--depth[index] == 0) {
            long ended = now();
            current[index] += ended - starts[index];
            starts[index] = 0L;
            if (index == SRV_WORLD_TICK) {
                coverage.end(0, ended);
            }
        }
    }

    private static long percentile(long[] sorted, int pct) {
        return sorted[Math.min(sorted.length - 1, sorted.length * pct / 100)] / 1000L;
    }

    private static void report() {
        if (recorded == 0) {
            System.out.println("[Facet] FACET_SERVER_TICK_SPLIT ticks=0 window=[" + FROM + "," + TO
                    + ") (the instrument did not record; enabled=" + ENABLED + ")");
            return;
        }
        long[] total = Arrays.copyOf(totals, recorded);
        Arrays.sort(total);
        long totalP50 = percentile(total, 50);
        long totalP95 = percentile(total, 95);
        long[] residual = Arrays.copyOf(residuals, recorded);
        Arrays.sort(residual);
        StringBuilder line = new StringBuilder("[Facet] FACET_SERVER_TICK_SPLIT ticks=").append(recorded)
                .append(" window=[").append(FROM).append(',').append(TO).append(") clock=")
                .append(cpuClock() ? "cpu" : "wall")
                .append(" serverTick[p50=").append(totalP50).append(" p95=").append(totalP95)
                .append("] (us; p50/p95/calls-per-tick; chunk work rides inside srvWorldRest, not separated)");
        long worldP50 = 0L;
        long childP50 = 0L;
        for (int i = 0; i < COLUMNS; i++) {
            long[] values = Arrays.copyOf(sums[i], recorded);
            Arrays.sort(values);
            long p50 = percentile(values, 50);
            long p95 = percentile(values, 95);
            if (i == SRV_WORLD_TICK) {
                worldP50 = p50;
            } else {
                childP50 += p50;
            }
            line.append(' ').append(NAMES[i]).append('=').append(p50).append('/').append(p95)
                    .append('/').append(calls[i] / Math.max(1, recorded));
        }
        line.append(" srvWorldRest=").append(Math.max(0L, worldP50 - childP50))
                .append(" srvOther[p50=").append(percentile(residual, 50))
                .append(" p95=").append(percentile(residual, 95)).append(']');
        System.out.println(line);
    }
}
