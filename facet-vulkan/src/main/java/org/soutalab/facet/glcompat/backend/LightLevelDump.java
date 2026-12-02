package org.soutalab.facet.glcompat.backend;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.soutalab.facet.core.DebugProps;

/**
 * The FP2 terrain family's {@code in_light} census by LOD level and indirect
 * pass, built for the R-287 Leg-C discrimination (NEON-R287-DIRECTION section
 * 4): the near-black terrain is albedo times the lightmap's darkest texel,
 * and the two surviving seats differ in WHERE the all-zero {@code in_light}
 * vertices live. Under H-SB the values are honest per-tile data and the dark
 * vertices concentrate on the tiles the guest's selection never chose -
 * culled, underground, or unselected tiles drawn anyway because the indirect
 * decoder reads the CPU shadow while GPU culling wrote the selection into
 * the GPU command buffer. Under H-L the dark vertices sit on properly
 * selected surface tiles, which makes {@code in_light=(0,0)} itself the
 * defect. The earlier light census (LEG-LIGHTCHAIN-DISCRIM-2) measured the
 * family's dark share in aggregate - 15.1% to 27.5% of vertices - but never
 * split it by the two coordinates that separate the seats: the tile's LOD
 * level (the third int component of the location-0 attribute, which the
 * vertex shader surfaces as {@code tile_position.w}) and the multipass pass
 * (the indirect command offset divided by the 20-byte command stride). This
 * dump aggregates exactly that split: per (program, pass, level), the draws,
 * the scanned vertices, and how many read both light components zero, either
 * component zero, beside detail lines for dark-heavy draws carrying the
 * tile's position, so the dark tiles can be told surface from buried.
 *
 * <p>The seat is {@code DirectGlDrawAssembler.assembleDraw}, beside the
 * glprobe UV readout, and the reading form matches the light census it
 * extends: the light column's bytes over the draw's vertex span, scanned
 * linearly from the same base the assembler resolves. A draw whose light
 * column the census cannot read in that form (a non-ubyte column, a generic
 * constant, a missing shadow, an out-of-range span) is counted in the
 * {@code unreadable} bucket of its (program, pass) row instead of being
 * skipped silently - a seat that cannot see the values says so.
 *
 * <p>Emission is bounded: a full table snapshot prints every
 * {@value #TABLE_EVERY} family draws (the last snapshot in the log is the
 * run's verdict table; each carries the family-draw total it covers), and
 * dark-heavy detail lines are bounded separately. All lines share the
 * {@link #MAX_LINES} process bound, and the first suppression prints one
 * {@code FACET_LIGHTLEVEL_CAP} marker.
 *
 * <p>The seat also reports each program's shape once (a
 * {@code FACET_LIGHTLEVEL_SHAPE} line: whether the compiled attribute list
 * was there to read, the declared names and locations it carried, the
 * resolved columns of the draw, and which identification the census used),
 * so a family the name check cannot see is a stated fact in the log, never
 * a silent zero. When the names are absent but the resolved columns carry
 * the family's established encoding (an integer divisor-fed column at
 * location 0 and a normalized ubyte pair at location 2), the census falls
 * back to that signature and the shape line says so.
 *
 * <p>Armed by {@code -Dfacet.debug.lightLevelDump=true}, default off; the
 * bound is {@code -Dfacet.debug.lightLevelDumpLimit} when set (values below
 * 1 fall back to {@value #DEFAULT_MAX_LINES}). The lines pass through the
 * log limiter's per-tag bound like every {@code [Facet]} line, so an armed
 * leg raises {@code -Dfacet.debug.logLinesPerTag} for the full budget to
 * reach the log. Disarmed, the only cost at the draw seat is the
 * {@link #enabled()} read and the family check on the program's attribute
 * names.
 */
public final class LightLevelDump {

    /** The line bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_LINES = 8192;

    static final int MAX_LINES = boundedLimit(
            Integer.getInteger("facet.debug.lightLevelDumpLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    /** A full table snapshot prints every this many family draws. */
    static final int TABLE_EVERY = 32768;

    /** Detail lines for dark-heavy draws, process-wide. */
    static final int DETAIL_DRAWS = 96;

    /** Vertices of one draw's light span the census scans at most. */
    static final int SCAN_CAP = 8192;

    // Aggregate slots per (program, pass, level) bucket.
    private static final int A_DRAWS = 0;
    private static final int A_VERTS = 1;
    private static final int A_DARK = 2;
    private static final int A_C0Z = 3;
    private static final int A_C1Z = 4;
    private static final int A_UNREADABLE = 5;
    private static final int A_SLOTS = 6;

    /** Programs whose shape line may still print. */
    static final int SHAPE_PROGRAMS = 32;

    // Mirror-pair aggregate slots per (program, pass) bucket: the same span
    // scanned in the executor shadow and in the capture mirror, so a zero
    // that exists only on one side names its seat (mirror healthy + shadow
    // zero = the adoption/refresh path; both zero = the guest's own bytes).
    private static final int M_DRAWS = 0;
    private static final int M_VERTS = 1;
    private static final int M_S_DARK = 2;
    private static final int M_M_DARK = 3;
    private static final int M_S_C1Z = 4;
    private static final int M_M_C1Z = 5;
    private static final int M_DIFFVERTS = 6;
    private static final int M_DIFFDRAWS = 7;
    private static final int M_NOMIRROR = 8;
    private static final int M_SLOTS = 9;

    /** Detail lines for shadow-dark / mirror-healthy draws, process-wide. */
    static final int MDIFF_DRAWS = 64;

    private static final Map<Long, long[]> MTABLE = new HashMap<>();
    private static long mirrorDraws;
    private static int mdiffLines;

    private static volatile boolean enabled = DebugProps.bool("facet.debug.lightLevelDump");
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;
    private static long familyDraws;
    private static int detailLines;
    private static final Map<Long, long[]> TABLE = new HashMap<>();
    private static final java.util.Set<Integer> SHAPES = new java.util.HashSet<>();

    private LightLevelDump() {}

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    public static boolean enabled() {
        return enabled;
    }

    /** Bucket key: program, pass (-1 for non-indirect draws), level (-2 when unreadable). */
    static long key(int prog, int pass, int level) {
        return ((long) (prog & 0xFFFFFF) << 24) | ((long) (pass + 2 & 0xFFF) << 12) | (level + 2 & 0xFFF);
    }

    /** Whether the seat still owes this program its one shape line. */
    public static synchronized boolean shapeWanted(int prog) {
        return enabled && !SHAPES.contains(prog) && SHAPES.size() < SHAPE_PROGRAMS;
    }

    /** The program's one shape line; later calls for the same program print nothing. */
    public static synchronized void noteShape(int prog, String shape) {
        if (!enabled || !SHAPES.add(prog)) {
            return;
        }
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_LIGHTLEVEL_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] FACET_LIGHTLEVEL_SHAPE prog=" + prog + " " + shape);
    }

    /**
     * One family draw's census, computed by the assembler seat. {@code verts}
     * is the scanned vertex count, {@code dark} how many read both components
     * zero; {@code level} is the tile's LOD level (-2 when the tile column
     * could not be read). A draw with {@code verts < 0} is the unreadable
     * form: only its bucket's unreadable count moves.
     */
    public static synchronized void noteDraw(int prog, int pass, int level, int tileX, int tileZ,
                                             long verts, long dark, long c0z, long c1z) {
        if (!enabled) {
            return;
        }
        familyDraws++;
        long[] bucket = TABLE.computeIfAbsent(key(prog, pass, level), k -> new long[A_SLOTS]);
        bucket[A_DRAWS]++;
        if (verts < 0) {
            bucket[A_UNREADABLE]++;
        } else {
            bucket[A_VERTS] += verts;
            bucket[A_DARK] += dark;
            bucket[A_C0Z] += c0z;
            bucket[A_C1Z] += c1z;
            if (detailLines < DETAIL_DRAWS && verts >= 16 && dark * 2 >= verts) {
                detailLines++;
                emit(detailLine(prog, pass, level, tileX, tileZ, verts, dark));
            }
        }
        if (familyDraws % TABLE_EVERY == 0) {
            for (String line : tableLines(familyDraws, TABLE)) {
                emit(line);
            }
        }
    }

    /**
     * The light census of one draw's vertex span, in the family's own form:
     * unsigned-byte pairs (the {@code in_light} column is two normalized
     * ubytes), read linearly from {@code base} at {@code stride} over at most
     * {@link #SCAN_CAP} vertices - the same linear span reading the earlier
     * light census used, whose span the assembler resolved from the draw's
     * index range. Returns {@code {scanned, dark, comp0Zero, comp1Zero}}
     * (dark = both components zero), or null when the span leaves the shadow.
     */
    static long[] scanLight(java.nio.ByteBuffer shadow, long base, int stride, int count) {
        int scanned = Math.min(count, SCAN_CAP);
        if (scanned <= 0 || base < 0 || stride < 2) {
            return null;
        }
        long end = base + (long) (scanned - 1) * stride + 2;
        if (end > shadow.capacity()) {
            return null;
        }
        long dark = 0;
        long c0z = 0;
        long c1z = 0;
        for (int v = 0; v < scanned; v++) {
            long at = base + (long) v * stride;
            int c0 = shadow.get((int) at) & 0xFF;
            int c1 = shadow.get((int) at + 1) & 0xFF;
            if (c0 == 0) {
                c0z++;
            }
            if (c1 == 0) {
                c1z++;
            }
            if (c0 == 0 && c1 == 0) {
                dark++;
            }
        }
        return new long[]{scanned, dark, c0z, c1z};
    }

    /**
     * The paired census of one draw's vertex span: the light column read from
     * the executor shadow and from the capture mirror over the same base and
     * stride. Returns {@code {scanned, shadowDark, shadowC1z, mirrorDark,
     * mirrorC1z, diffVerts, firstDiffVertex}} (diffVerts counts vertices whose
     * byte pair differs between the two sides; firstDiffVertex is the first
     * such vertex index, -1 when none), or null when either span leaves its
     * buffer.
     */
    static long[] scanLightPair(java.nio.ByteBuffer shadow, java.nio.ByteBuffer mirror,
                                long base, int stride, int count) {
        int scanned = Math.min(count, SCAN_CAP);
        if (scanned <= 0 || base < 0 || stride < 2) {
            return null;
        }
        long end = base + (long) (scanned - 1) * stride + 2;
        if (end > shadow.capacity() || end > mirror.capacity()) {
            return null;
        }
        long sDark = 0;
        long sC1z = 0;
        long mDark = 0;
        long mC1z = 0;
        long diffVerts = 0;
        long firstDiff = -1;
        for (int v = 0; v < scanned; v++) {
            long at = base + (long) v * stride;
            int s0 = shadow.get((int) at) & 0xFF;
            int s1 = shadow.get((int) at + 1) & 0xFF;
            int m0 = mirror.get((int) at) & 0xFF;
            int m1 = mirror.get((int) at + 1) & 0xFF;
            if (s1 == 0) {
                sC1z++;
            }
            if (m1 == 0) {
                mC1z++;
            }
            if (s0 == 0 && s1 == 0) {
                sDark++;
            }
            if (m0 == 0 && m1 == 0) {
                mDark++;
            }
            if (s0 != m0 || s1 != m1) {
                diffVerts++;
                if (firstDiff < 0) {
                    firstDiff = v;
                }
            }
        }
        return new long[]{scanned, sDark, sC1z, mDark, mC1z, diffVerts, firstDiff};
    }

    /**
     * One family draw's paired census, noted by the assembler seat beside
     * {@link #noteDraw}. A null {@code pair} is the no-mirror form (the mirror
     * storage was absent or the span left it): only the bucket's no-mirror
     * count moves. Snapshot lines ride the same cadence as the main table.
     */
    public static synchronized void noteMirrorDraw(int prog, int pass, long base, long[] pair) {
        if (!enabled) {
            return;
        }
        mirrorDraws++;
        long[] bucket = MTABLE.computeIfAbsent(key(prog, pass, -2), k -> new long[M_SLOTS]);
        bucket[M_DRAWS]++;
        if (pair == null) {
            bucket[M_NOMIRROR]++;
        } else {
            bucket[M_VERTS] += pair[0];
            bucket[M_S_DARK] += pair[1];
            bucket[M_S_C1Z] += pair[2];
            bucket[M_M_DARK] += pair[3];
            bucket[M_M_C1Z] += pair[4];
            bucket[M_DIFFVERTS] += pair[5];
            if (pair[5] > 0) {
                bucket[M_DIFFDRAWS]++;
            }
            // The seat signature: the shadow reads dark while the mirror over
            // the same span does not - the zero entered between the two.
            if (mdiffLines < MDIFF_DRAWS && pair[0] >= 16 && pair[1] * 2 >= pair[0]
                    && pair[3] * 10 < pair[0]) {
                mdiffLines++;
                emitMirror("MDIFF prog=" + prog + " pass=" + pass + " base=" + base
                        + " verts=" + pair[0] + " sDark=" + pair[1] + " mDark=" + pair[3]
                        + " sC1z=" + pair[2] + " mC1z=" + pair[4]
                        + " diffVerts=" + pair[5] + " firstDiffVert=" + pair[6]);
            }
        }
        if (mirrorDraws % TABLE_EVERY == 0) {
            for (String line : mirrorTableLines(mirrorDraws, MTABLE)) {
                emitMirror(line);
            }
        }
    }

    /** One mirror bucket's table line. */
    static String mirrorTableLine(int prog, int pass, long[] bucket) {
        return "prog=" + prog + " pass=" + pass
                + " draws=" + bucket[M_DRAWS] + " verts=" + bucket[M_VERTS]
                + " sDark=" + bucket[M_S_DARK] + " sDarkPct=" + pct(bucket[M_S_DARK], bucket[M_VERTS])
                + " mDark=" + bucket[M_M_DARK] + " mDarkPct=" + pct(bucket[M_M_DARK], bucket[M_VERTS])
                + " sC1z=" + bucket[M_S_C1Z] + " mC1z=" + bucket[M_M_C1Z]
                + " diffVerts=" + bucket[M_DIFFVERTS] + " diffDraws=" + bucket[M_DIFFDRAWS]
                + " noMirror=" + bucket[M_NOMIRROR];
    }

    /** The mirror snapshot: a header, then one line per (program, pass) bucket, sorted. */
    static List<String> mirrorTableLines(long coveredDraws, Map<Long, long[]> table) {
        List<String> out = new ArrayList<>();
        out.add("MSNAPSHOT draws=" + coveredDraws + " buckets=" + table.size());
        List<Long> keys = new ArrayList<>(table.keySet());
        keys.sort(null);
        for (long k : keys) {
            int prog = (int) (k >> 24 & 0xFFFFFF);
            int pass = (int) (k >> 12 & 0xFFF) - 2;
            out.add(mirrorTableLine(prog, pass, table.get(k)));
        }
        return out;
    }

    private static void emitMirror(String fields) {
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_LIGHTLEVEL_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] FACET_LIGHTLEVEL_MIRROR " + fields);
    }

    /** The dark-heavy detail line's field string. */
    static String detailLine(int prog, int pass, int level, int tileX, int tileZ, long verts, long dark) {
        return "prog=" + prog + " pass=" + pass + " level=" + level
                + " tile=" + tileX + "," + tileZ + " verts=" + verts + " dark=" + dark
                + " darkPct=" + pct(dark, verts);
    }

    /** One bucket's table line. */
    static String tableLine(int prog, int pass, int level, long[] bucket) {
        return "prog=" + prog + " pass=" + pass + " level=" + level
                + " draws=" + bucket[A_DRAWS] + " verts=" + bucket[A_VERTS]
                + " dark=" + bucket[A_DARK] + " darkPct=" + pct(bucket[A_DARK], bucket[A_VERTS])
                + " c0z=" + bucket[A_C0Z] + " c1z=" + bucket[A_C1Z]
                + " unreadable=" + bucket[A_UNREADABLE];
    }

    /** The full snapshot: a header carrying the covered family-draw total, then one line per bucket, sorted. */
    static List<String> tableLines(long coveredDraws, Map<Long, long[]> table) {
        List<String> out = new ArrayList<>();
        out.add("SNAPSHOT draws=" + coveredDraws + " buckets=" + table.size());
        List<Long> keys = new ArrayList<>(table.keySet());
        keys.sort(null);
        for (long k : keys) {
            int prog = (int) (k >> 24 & 0xFFFFFF);
            int pass = (int) (k >> 12 & 0xFFF) - 2;
            int level = (int) (k & 0xFFF) - 2;
            out.add(tableLine(prog, pass, level, table.get(k)));
        }
        return out;
    }

    private static String pct(long part, long whole) {
        if (whole <= 0) {
            return "n/a";
        }
        return String.format(java.util.Locale.ROOT, "%.1f", 100.0 * part / whole);
    }

    private static void emit(String fields) {
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_LIGHTLEVEL_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] FACET_LIGHTLEVEL " + fields);
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void setEnabledForTest(boolean value) {
        enabled = value;
    }

    static synchronized void resetForTest() {
        lines = 0;
        suppressed = 0;
        capMarked = false;
        familyDraws = 0;
        detailLines = 0;
        TABLE.clear();
        SHAPES.clear();
        MTABLE.clear();
        mirrorDraws = 0;
        mdiffLines = 0;
    }

    static synchronized Map<Long, long[]> mirrorTableForTest() {
        Map<Long, long[]> copy = new HashMap<>();
        MTABLE.forEach((k, v) -> copy.put(k, v.clone()));
        return copy;
    }

    static synchronized Map<Long, long[]> tableForTest() {
        Map<Long, long[]> copy = new HashMap<>();
        TABLE.forEach((k, v) -> copy.put(k, v.clone()));
        return copy;
    }

    static synchronized long familyDrawsForTest() {
        return familyDraws;
    }
}
