package org.soutalab.facet.glcompat.backend;

import org.soutalab.facet.core.DebugProps;

/**
 * Per-draw UV evidence for Lane 3 (the direct-GL assembler), built as the
 * checker-discrim leg's carry-over: that leg fixed the checker residue to seat
 * (A) - the sink FFP path's texcoord (location 2) not flowing, so the sampled
 * UV is the constant (0,0) - by elimination only, because no instrument read a
 * Lane 3 draw's texture bind or its UV data directly, and the mirror dump has
 * structural blind spots. This log is that missing readout: one line per
 * submitted draw carrying the draw's vertex array, its program, the GL texture
 * name bound to unit 0, and the range of the location-2 attribute's UV values
 * read from the very bytes the draw is about to consume (or {@code uv=absent}
 * when the span supplies no location 2, the constant-path form). With it, an
 * acceptance leg confirms UV flow as positive evidence instead of elimination.
 *
 * <p>Armed by {@code -Dfacet.debug.glprobeDrawUv=true}, default off, and
 * bounded to {@link #MAX_LINES} lines per process so a leg can leave it on for
 * a whole run. The bound is {@code -Dfacet.debug.glprobeDrawUvLimit} when set
 * (values below 1 fall back to the default of {@value #DEFAULT_MAX_LINES}, the
 * bound every run before the property existed was capped by), and the first
 * line the bound suppresses prints one {@code FACET_GLPROBE_DRAW_UV_CAP}
 * marker, so a readout whose total equals the bound can be told apart as
 * "capped" from "exactly that many draws" (glprobe evolution stage 1, design
 * section 4.2 - the stage-0 proof run produced exactly 512 lines and the two
 * readings were indistinguishable). The lines pass through {@code
 * FacetLogLimiter}'s per-tag bound (16 by default), so an armed leg must also
 * raise {@code -Dfacet.debug.logLinesPerTag} for the full budget to reach the
 * log.
 */
public final class GlProbeDrawUvLog {

    /** The line bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_LINES = 512;

    static final int MAX_LINES = boundedLimit(
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.glprobeDrawUvLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    private static volatile boolean enabled = DebugProps.bool("facet.debug.glprobeDrawUv");
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;

    private GlProbeDrawUvLog() {}

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    public static boolean enabled() {
        return enabled;
    }

    /** Emits one assembled draw line; the caller builds the field string. */
    public static synchronized void drawLine(String fields) {
        if (!enabled) {
            return;
        }
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_GLPROBE_DRAW_UV_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] FACET_GLPROBE_DRAW_UV " + fields);
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void setEnabledForTest(boolean value) {
        enabled = value;
    }

    static synchronized void resetForTest() {
        lines = 0;
        suppressed = 0;
        capMarked = false;
    }

    static synchronized int linesForTest() {
        return lines;
    }

    static synchronized int suppressedForTest() {
        return suppressed;
    }

    static synchronized boolean capMarkedForTest() {
        return capMarked;
    }
}
