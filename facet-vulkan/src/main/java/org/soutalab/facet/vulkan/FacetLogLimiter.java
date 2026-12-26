package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bounds a named set of the renderer's own diagnostic tags, at the emission point.
 * <p>
 * Measured need: the user's sessions logged 46 MB of one tag ({@code FACET_UNIT_BIND}), and a later session's
 * shutdown summary counted 35,812 lines suppressed across 40 tags - the per-frame and per-draw tags
 * ({@code FACET_GROUP_VIEWPORT}, {@code FACET_CANCEL_STATE}, {@code FACET_ACCEPTED}, {@code FACET_RECORD},
 * {@code FACET_ARRIVALS} and their neighbours) repeat for the whole session once a world is loaded.
 * <p>
 * This class used to bound <em>every</em> renderer line by wrapping {@code System.out} in a filtering
 * {@code PrintStream} (the first {@link #LIMIT} lines of each tag passed, the rest were dropped and summarised
 * at shutdown). That shape cut diagnostic evidence three recorded times: the crash-breadcrumb dump reached the
 * log with only 16 of its 128 crumbs (item 414), the terrain census went silent fifteen seconds into the
 * 2026-12-03 Android run and the silence was misread as the terrain setup path stopping, and the menu-phase
 * group census was cut inside the loading phase of the 2026-12-07 FTB session, before the phase it exists for.
 * Each incident added an exemption or a raised limit, and the next new tag re-created the cut.
 * <p>
 * The bound is therefore inverted. {@code System.out} is never touched, lines pass in full by default, and the
 * bound applies only to the tags named in {@link #BOUNDED_TAGS} - the tags with a measured flood history.
 * Emission points route through {@link #emit(String)} to take the bound; a line printed straight to
 * {@code System.out} is not bounded, so a tag joins the bounded set only when its emission point migrates.
 * A tag that needs a bound of its own (a cap per distinct state, per second, per group) keeps it at its
 * emission point, as {@code FACET_UNIT_BIND} and the menu census already do. {@code -Dfacet.debug.periodicLogs=true}
 * disables the bound entirely.
 */
public final class FacetLogLimiter {
    static final int LIMIT = resolveLimit(DebugProps.integer("facet.debug.logLinesPerTag", 16));

    /**
     * Whether the launch line named the limit property, latched once like
     * {@code PeriodicLog.PROPERTY_SET}: {@link #admit(String)} consults
     * {@link #limit()} on every bounded-tag line (the per-frame/per-draw
     * tags), so re-checking presence with a synchronized
     * {@code System.getProperty} lookup per line paid for a launch-time
     * fact. A property appearing after class init never changed
     * {@link #LIMIT} anyway; it only froze the settings override out, and
     * that decision is now taken once here.
     */
    private static final boolean PROPERTY_SET = System.getProperty("facet.debug.logLinesPerTag") != null;

    /**
     * The per-tag limit a configured value resolves to: negative values clamp to 0, the
     * seat that admits no bounded lines. The settings routes already clamp this way
     * ({@code FacetConfig} to {@code 0..1024}, {@link #setLimitOverride(Integer)} to
     * {@code >= 0}); the launch property was the odd path out, storing a negative limit
     * verbatim. Admission then matched the 0 seat by accident (a count of 1 is not
     * {@code <= -5}), but {@link #suppressionSummary()} overstated every counted tag's
     * overrun by the magnitude of the negative value ({@code 1 - (-5) = 6} for one
     * suppressed line). A negative limit is not an "unlimited" spelling: the unlimited
     * routes are the periodic-logs and diagnostics switches, or raising the limit.
     */
    static int resolveLimit(int limit) {
        return Math.max(0, limit);
    }

    /**
     * The video settings screen's per-tag limit override, or null when unset: the
     * property-derived {@link #LIMIT} stays the launch-time seat, and the setting wins
     * while it is pushed. Changing the override restarts the per-tag counts, so a limit
     * raised mid-session (the support case: a tag's lines were cut before the engineer
     * went looking for them) admits that tag's next lines instead of staying cut by
     * counts taken under the old limit. The limit governs {@link #BOUNDED_TAGS} only;
     * every other tag prints in full at any setting.
     */
    private static volatile Integer limitOverride;

    public static void setLimitOverride(Integer limit) {
        Integer next = limit == null ? null : Integer.valueOf(resolveLimit(limit.intValue()));
        if (!java.util.Objects.equals(limitOverride, next)) {
            limitOverride = next;
            if (!PROPERTY_SET) {
                COUNTS.clear();
            }
        }
    }

    /** {@return the per-tag line limit in force for bounded tags}. */
    static int limit() {
        // The property keeps the last word while it is named, over the settings
        // value the bridge pushes at startup.
        if (PROPERTY_SET) {
            return LIMIT;
        }
        Integer override = limitOverride;
        return override != null ? override.intValue() : LIMIT;
    }

    /**
     * The tags the bound applies to: the ones with a measured flood history, taken from a real
     * session's suppression summary (35,812 lines over 40 tags) plus {@code FACET_UNIT_BIND},
     * the 46 MB tag. Every other tag - including the crash breadcrumbs, pipeline creations, the
     * present heartbeat and the terrain census, which the stream-era limiter had to exempt one
     * incident at a time - prints in full by default and needs no entry anywhere. A tag earns a
     * place here by measurement, not by anticipation: an unlisted tag that starts flooding is
     * visible in the log (the failure the old shape hid), and listing it is a one-line change
     * once its emission point routes through {@link #emit(String)}.
     */
    private static final Set<String> BOUNDED_TAGS = Set.of(
            "FACET_GROUP_VIEWPORT", "FACET_CANCEL_STATE", "FACET_ACCEPTED", "FACET_RECORD",
            "immediate", "FACET_ARRIVALS", "offer", "FACET_REFUSALS_BY_FORMAT", "uploads",
            "FACET_GAME_CLEAR", "FACET_GLESS_INVALIDATE", "FACET_GAME_CLEAR_ROUTE",
            "FACET_MODEL_MATRIX", "FACET_DRAWS", "FACET_PASS_VERTICES", "FACET_SWAPPOINT",
            "FACET_PRESENT_TIMING", "FACET_MODEL_MESH", "FACET_UNIT_BIND", "FACET_HUD_CACHE",
            "FACET_SAMPLER_FILTER", "FACET_ANIM_TICK", "FACET_LIFECYCLE", "FACET_DESC_WRITE",
            "FACET_OCCLUSION_CENSUS", "FACET_BOUNDARY_SPLIT",
            "FACET_PIPELINE_SLOW", "FACET_FREE_MEMORY_SLOW", "FACET_HAND_TRACE_DRAW",
            "FACET_PAIR_CLEAR_AUDIT",
            "FACET_ACQ_SUBMIT", "FACET_ACQ_AWAIT", "FACET_TERRAIN_STATS",
            "FACET_CUTOUT_STREAM_CENSUS",
            // One line per light level walked through; two per screen opened by a mod that rebuilds its shader.
            "FACET_HAND_LIGHT", "FACET_SHADER_PROGRAM_REFUSED");

    private static final Map<String, AtomicLong> COUNTS = new ConcurrentHashMap<String, AtomicLong>();

    private FacetLogLimiter() {
    }

    /**
     * Prints one renderer diagnostic line to the plain {@code System.out}, applying the
     * bounded-tag bound: a line whose tag is named in {@link #BOUNDED_TAGS} is dropped once
     * that tag has passed {@link #limit()} lines; every other line is printed as given.
     */
    public static void emit(String line) {
        if (admit(line)) {
            System.out.println(line);
        }
    }

    /**
     * The {@link #emit(String)} bound for a line whose seat is {@code System.err}:
     * same admission, same counts, the stream the line already had. An emission
     * point whose line is expensive to build admits by tag first instead
     * ({@link #admitTag(String)}) and prints to err itself.
     */
    public static void emitErr(String line) {
        if (admit(line)) {
            System.err.println(line);
        }
    }

    /** How many distinct lines {@link #emitDistinct(String)} prints in a session. */
    static final int DISTINCT_LIMIT = 256;

    private static final Set<String> DISTINCT_LINES = ConcurrentHashMap.newKeySet();

    /**
     * Prints a line the first time that exact text is seen. For a per-frame line whose text names a reason: a per-tag
     * count would let one reason that repeats every frame use up the bound and hide the next one.
     */
    public static void emitDistinct(String line) {
        if (PeriodicLog.enabled() || VulkanDiagnostics.enabled()
                || DISTINCT_LINES.size() < DISTINCT_LIMIT && DISTINCT_LINES.add(line)) {
            System.out.println(line);
        }
    }

    /** {@return the tag a line is counted under}, or null for a line that is not the renderer's. */
    static String tagOf(String line) {
        if (line == null) {
            return null;
        }
        int start;
        if (line.startsWith("[Facet] ")) {
            start = 8;
        } else if (line.startsWith("facet ")) {
            start = 6;
        } else {
            return null;
        }
        int end = start;
        while (end < line.length() && line.charAt(end) != ' ' && line.charAt(end) != '=' && line.charAt(end) != ':') {
            end++;
        }
        return end > start ? line.substring(start, end) : "untagged";
    }

    /** {@return whether the tag is one of the named {@link #BOUNDED_TAGS}}. */
    static boolean isBounded(String tag) {
        return tag != null && BOUNDED_TAGS.contains(tag);
    }

    /**
     * {@return whether a line may be printed}. Only bounded tags are counted at all; an
     * unlisted tag, a line that is not the renderer's, and any line while periodic logs or
     * diagnostics are explicitly enabled pass without touching the counts - both are opt-in
     * switches, so a run that asked for the censuses gets them in full.
     */
    static boolean admit(String line) {
        return admitTag(tagOf(line));
    }

    /**
     * {@link #admit(String)} for an emission point that knows its tag before it builds
     * the line, so a suppressed line costs the admission check alone instead of the
     * formatting (and any counter reads feeding it) that {@link #emit(String)} /
     * {@link #emitErr(String)} would discard. The caller prints the line itself when
     * this returns true and must not route it through emit/emitErr as well - admission
     * is counted exactly once, here, so counts and the suppression summary are the
     * same as the emit path's. A null or unlisted tag passes uncounted, as in admit.
     */
    public static boolean admitTag(String tag) {
        if (tag == null || !isBounded(tag) || PeriodicLog.enabled() || VulkanDiagnostics.enabled()) {
            return true;
        }
        // Get first, computeIfAbsent only on a tag's first sight: a bounded tag's
        // lines keep arriving for the whole session (FACET_ACQ_SUBMIT once per
        // async submission, the per-draw tags once per draw) long after the limit
        // cut them, and ConcurrentHashMap.computeIfAbsent synchronizes on the
        // bin head even when the key is already present, so every suppressed
        // line paid a monitor enter/exit to find the counter it already had.
        // get() is the lock-free read; racing first sights still meet in
        // computeIfAbsent, so one counter per tag and the counts, admission
        // boundary and suppression summary are exactly as before.
        AtomicLong count = COUNTS.get(tag);
        if (count == null) {
            count = COUNTS.computeIfAbsent(tag, ignored -> new AtomicLong());
        }
        return count.incrementAndGet() <= limit();
    }

    /**
     * The suppression counts for the bounded tags, readable mid-run on the verification line
     * (drawpath audit X-1): a leg reading the log while the game runs can tell whether the
     * bounded lines it gates on were themselves cut. The form is {@code logLimitSuppressed=N}
     * plus, when N &gt; 0, the per-tag overruns in brackets. Tags outside {@link #BOUNDED_TAGS}
     * are never counted, so they never appear here.
     */
    public static String suppressionSummary() {
        long suppressed = 0;
        StringBuilder byTag = new StringBuilder();
        for (Map.Entry<String, AtomicLong> entry : COUNTS.entrySet()) {
            long over = entry.getValue().get() - limit();
            if (over > 0) {
                suppressed += over;
                if (byTag.length() > 0) {
                    byTag.append(",");
                }
                byTag.append(entry.getKey()).append("=").append(over);
            }
        }
        String summary = "logLimitSuppressed=" + suppressed;
        if (suppressed > 0) {
            summary += " logLimitSuppressedByTag=[" + byTag + "]";
        }
        return summary;
    }
}
