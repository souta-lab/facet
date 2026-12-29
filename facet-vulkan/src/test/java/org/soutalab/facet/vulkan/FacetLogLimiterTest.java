package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class FacetLogLimiterTest {
    @Test
    void tagsAreTheFirstWordOfTheRenderersLines() {
        assertEquals("FACET_TEX_COPY_SERVED", FacetLogLimiter.tagOf("[Facet] FACET_TEX_COPY_SERVED dest=936"));
        assertEquals("uploads", FacetLogLimiter.tagOf("facet uploads: offers=500"));
        assertEquals("FACET_FOG", FacetLogLimiter.tagOf("[Facet] FACET_FOG=1"));
        assertNull(FacetLogLimiter.tagOf("[Server thread/INFO] Saving chunks"));
        assertNull(FacetLogLimiter.tagOf(null));
    }

    @Test
    void unlistedTagsPassFarPastTheLimit() {
        // The inversion: the default is pass-through. The stream-era limiter cut every
        // tag at LIMIT until it earned an exemption, and the cut removed diagnostic
        // evidence three recorded times (item 414's crumb dump, the 2026-12-03 terrain
        // census, the 2026-12-07 menu census). A tag with no measured flood history
        // now prints in full however far past the limit it goes.
        String line = "[Facet] FACET_LIMITER_TEST_TAG n";
        for (int i = 0; i < FacetLogLimiter.LIMIT * 20; i++) {
            assertTrue(FacetLogLimiter.admit(line));
        }
        assertFalse(FacetLogLimiter.isBounded("FACET_LIMITER_TEST_TAG"));
        assertFalse(FacetLogLimiter.isBounded(null));
        assertTrue(FacetLogLimiter.admit("not the renderer's line"));
    }

    @Test
    void formerlyExemptTagsPassByDefault() {
        // The old exemption set is absorbed into the default: the crumb dump (item 414:
        // only 16 of 128 crumbs reached the log), the pipeline-creation identity line,
        // the present heartbeat (cut at the same call in every run once its thinning
        // exhausted the 16) and the terrain census (cut fifteen seconds into the
        // 2026-12-03 Android run) are not bounded tags, so no list has to name them
        // for their lines to survive a session.
        for (int i = 0; i < FacetLogLimiter.LIMIT + 128; i++) {
            assertTrue(FacetLogLimiter.admit("[Facet] FACET_CRUMB #" + i + " window target=0x1 groups=2"));
            assertTrue(FacetLogLimiter.admit("[Facet] FACET_CRASH_BREADCRUMBS trigger=x count=128"));
            assertTrue(FacetLogLimiter.admit(
                    "[Facet] FACET_PIPELINE_CREATE generation=" + i + " site=terrain pipeline=0x1"));
            assertTrue(FacetLogLimiter.admit(
                    "[Facet] FACET_PRESENT hookCalls=" + (300 * i) + " attempts=0 presented=0"));
            assertTrue(FacetLogLimiter.admit(
                    "[Facet] FACET_TERRAIN_CENSUS driver resident=245 terrainSetupCalls=" + i));
        }
        assertFalse(FacetLogLimiter.isBounded("FACET_CRUMB"));
        assertFalse(FacetLogLimiter.isBounded("FACET_PIPELINE_CREATE"));
        assertFalse(FacetLogLimiter.isBounded("FACET_PRESENT"));
        assertFalse(FacetLogLimiter.isBounded("FACET_TERRAIN_CENSUS"));
    }

    @Test
    void emissionSideCensusTagsPassByDefault() {
        // The raised-limit pair is absorbed the same way: the menu group census and the
        // mirror-draw census carry their bounds at the recorder (512 distinct pairs,
        // 64 distinct textures), so the limiter leaves both tags alone.
        for (int i = 0; i < FacetLogLimiter.LIMIT * 20; i++) {
            assertTrue(FacetLogLimiter.admit("[Facet] FACET_MENU_GROUP frame=0 texture=" + i));
            assertTrue(FacetLogLimiter.admit("[Facet] FACET_MIRROR_DRAW frame=0 groupTexture=" + i));
        }
        assertFalse(FacetLogLimiter.isBounded("FACET_MENU_GROUP"));
        assertFalse(FacetLogLimiter.isBounded("FACET_MIRROR_DRAW"));
    }

    @Test
    void negativeLimitResolvesToZero() {
        // The settings routes clamp a negative limit to 0 (FacetConfig 0..1024, the
        // override below); the launch property stored it verbatim, so limit() returned
        // a negative count and suppressionSummary() overstated each counted tag's
        // overrun by its magnitude (one suppressed line at -5 reported over=6). The
        // property value now resolves through the same clamp: -5 is exactly the
        // 0 seat (bounded tags admit none, counts exact), positives unchanged. The
        // static LIMIT cannot be re-seated inside this JVM, so the resolution itself
        // is pinned here and the override path exercises the 0 seat end to end.
        assertEquals(0, FacetLogLimiter.resolveLimit(-5));
        assertEquals(0, FacetLogLimiter.resolveLimit(Integer.MIN_VALUE));
        assertEquals(0, FacetLogLimiter.resolveLimit(0));
        assertEquals(16, FacetLogLimiter.resolveLimit(16));
        assertTrue(FacetLogLimiter.LIMIT >= 0);
        assertTrue(FacetLogLimiter.limit() >= 0);
        if (System.getProperty("facet.debug.logLinesPerTag") == null) {
            try {
                FacetLogLimiter.setLimitOverride(-5);
                assertEquals(0, FacetLogLimiter.limit());
                assertFalse(FacetLogLimiter.admit("[Facet] FACET_BOUNDARY_SPLIT probe"));
                assertTrue(FacetLogLimiter.suppressionSummary().contains("FACET_BOUNDARY_SPLIT=1"),
                        "one suppressed line counts as one: " + FacetLogLimiter.suppressionSummary());
            } finally {
                FacetLogLimiter.setLimitOverride(null);
            }
        }
    }

    @Test
    void propertyPresenceIsLatchedOnceNotReReadPerCall() throws Exception {
        // #1822 seat 38: admit() consults limit() on every bounded-tag line
        // (the per-frame/per-draw tags), so whether the launch line named
        // logLinesPerTag must latch once into a static-final field - the
        // PeriodicLog.PROPERTY_SET shape - instead of a synchronized
        // System.getProperty lookup per line. Structural pin: the latch
        // exists, is static final, and holds the launch-time presence fact;
        // limit() itself stays covered by the override tests above.
        java.lang.reflect.Field latch = FacetLogLimiter.class.getDeclaredField("PROPERTY_SET");
        int modifiers = latch.getModifiers();
        assertTrue(java.lang.reflect.Modifier.isStatic(modifiers), "PROPERTY_SET must be static");
        assertTrue(java.lang.reflect.Modifier.isFinal(modifiers), "PROPERTY_SET must be final");
        latch.setAccessible(true);
        assertEquals(System.getProperty("facet.debug.logLinesPerTag") != null, latch.getBoolean(null),
                "the latch must hold the launch-time property presence");
    }

    @Test
    void boundedTagPassesItsLimitAndNoMore() {
        // FACET_DRAWS is in the measured bounded set (137 suppressed lines in the
        // recorded session): its lines pass up to the limit in force and no further.
        assertTrue(FacetLogLimiter.isBounded("FACET_DRAWS"));
        int admitted = 0;
        for (int i = 0; i < FacetLogLimiter.LIMIT + 50; i++) {
            if (FacetLogLimiter.admit("[Facet] FACET_DRAWS draws=" + i)) {
                admitted++;
            }
        }
        assertEquals(FacetLogLimiter.limit(), admitted);
    }

    @Test
    void suppressionSummaryCountsOnlyBoundedOverruns() {
        // FACET_SWAPPOINT is bounded; LIMIT + 7 admissions leave exactly 7 over.
        // Unlisted tags admitted in the other tests never enter the counts, so the
        // summary names bounded tags only.
        for (int i = 0; i < FacetLogLimiter.LIMIT + 7; i++) {
            FacetLogLimiter.admit("[Facet] FACET_SWAPPOINT point=" + i);
        }
        String summary = FacetLogLimiter.suppressionSummary();
        assertTrue(summary.startsWith("logLimitSuppressed="));
        assertTrue(summary.contains("FACET_SWAPPOINT=7"),
                "summary counts the bounded tag's overrun: " + summary);
        assertFalse(summary.contains("FACET_LIMITER_TEST_TAG"),
                "unlisted tags are never counted: " + summary);
    }

    @Test
    void measuredSlowAndTraceTagsAreBounded() {
        // 2026-12-21 operator log: FACET_PIPELINE_SLOW printed for nearly every
        // pipeline creation (236..282 in one screenshot) because its emission
        // point bypassed this limiter despite the javadoc claiming the bound.
        // The neighbouring slow-free line had the same shape, and the hand
        // trace's per-executor cap restarts when a pack executor is rebuilt.
        // All three now earn bounded tags by measurement: the first limit()
        // lines keep the evidence, the rest are counted as suppressed, and
        // diagnostics/periodic-log opt-ins still admit them in full.
        for (String tag : new String[]{"FACET_PIPELINE_SLOW", "FACET_FREE_MEMORY_SLOW",
                "FACET_HAND_TRACE_DRAW"}) {
            assertTrue(FacetLogLimiter.isBounded(tag), tag + " is a bounded tag");
            int admitted = 0;
            for (int i = 0; i < FacetLogLimiter.LIMIT + 50; i++) {
                if (FacetLogLimiter.admit("[Facet] " + tag + " probe=" + i)) {
                    admitted++;
                }
            }
            assertEquals(FacetLogLimiter.limit(), admitted,
                    tag + " passes its limit and no more");
            assertTrue(FacetLogLimiter.suppressionSummary().contains(tag + "="),
                    tag + " overrun is named in the summary: "
                            + FacetLogLimiter.suppressionSummary());
        }
    }

    @Test
    void pairClearAuditTagIsBounded() {
        // 2026-12-21 operator log: FACET_PAIR_CLEAR_AUDIT printed two lines per
        // frame (frames 2279..2289 in one screenshot) because the #1880 probe
        // was left armed in the instance and its only bound was a 20000-line
        // cap at the emission point, printed straight to System.out. The tag
        // now earns a bounded place by measurement: the first limit() lines
        // keep the evidence, the rest are counted as suppressed, and a
        // correlation leg raises logLinesPerTag (as the #1880 legs do) or
        // enables diagnostics/periodic logs for the full stream.
        String tag = "FACET_PAIR_CLEAR_AUDIT";
        assertTrue(FacetLogLimiter.isBounded(tag), tag + " is a bounded tag");
        int admitted = 0;
        for (int i = 0; i < FacetLogLimiter.LIMIT + 50; i++) {
            if (FacetLogLimiter.admit("[Facet] " + tag + " frame=" + i)) {
                admitted++;
            }
        }
        assertEquals(FacetLogLimiter.limit(), admitted,
                tag + " passes its limit and no more");
        assertTrue(FacetLogLimiter.suppressionSummary().contains(tag + "="),
                tag + " overrun is named in the summary: "
                        + FacetLogLimiter.suppressionSummary());
    }

    @Test
    void measuredSubmitAndPeriodicCensusTagsAreBounded() {
        // 2026-12-21 operator log, probe args removed: FACET_ACQ_SUBMIT still
        // printed once per async-compute submission straight to System.err,
        // with its FACET_ACQ_AWAIT neighbour once per await, and the two
        // 200-frame censuses FACET_TERRAIN_STATS / FACET_CUTOUT_STREAM_CENSUS
        // repeated for the whole session - none of the four tags was bounded
        // and no emission point routed through this limiter. All four now
        // earn bounded tags by measurement: the first limit() lines keep the
        // evidence, the rest are counted as suppressed, and
        // diagnostics/periodic-log opt-ins still admit them in full.
        for (String tag : new String[]{"FACET_ACQ_SUBMIT", "FACET_ACQ_AWAIT",
                "FACET_TERRAIN_STATS", "FACET_CUTOUT_STREAM_CENSUS"}) {
            assertTrue(FacetLogLimiter.isBounded(tag), tag + " is a bounded tag");
            int admitted = 0;
            for (int i = 0; i < FacetLogLimiter.LIMIT + 50; i++) {
                if (FacetLogLimiter.admit("[Facet] " + tag + " probe=" + i)) {
                    admitted++;
                }
            }
            assertEquals(FacetLogLimiter.limit(), admitted,
                    tag + " passes its limit and no more");
            assertTrue(FacetLogLimiter.suppressionSummary().contains(tag + "="),
                    tag + " overrun is named in the summary: "
                            + FacetLogLimiter.suppressionSummary());
        }
    }

    @Test
    void emitWritesAdmittedLinesToThePlainSystemOut() {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            FacetLogLimiter.emit("[Facet] FACET_EMIT_TEST_TAG hello");
            // FACET_RECORD is bounded: the first LIMIT lines reach the stream, the
            // rest of this burst does not.
            for (int i = 0; i < FacetLogLimiter.LIMIT + 5; i++) {
                FacetLogLimiter.emit("[Facet] FACET_RECORD probe-" + i);
            }
        } finally {
            System.setOut(original);
        }
        String out = captured.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("FACET_EMIT_TEST_TAG hello"),
                "an unlisted tag's line is printed as given");
        assertTrue(out.contains("probe-0"), "a bounded tag's early lines are printed");
        assertFalse(out.contains("probe-" + (FacetLogLimiter.LIMIT + 4)),
                "a bounded tag's lines past the limit are not printed");
    }

    @Test
    void aReasonThatRepeatsEveryFrameIsPrintedOnceAndHidesNoOtherReason() {
        // 2026-12-25 operator log: a mod's blur behind the inventory wrote the same FACET_CHAIN_SKIP line 2,792 times.
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            for (int frame = 0; frame < 1000; frame++) {
                FacetLogLimiter.emitDistinct("[Facet] FACET_DISTINCT_TEST reason=first");
            }
            FacetLogLimiter.emitDistinct("[Facet] FACET_DISTINCT_TEST reason=second");
            for (int i = 0; i < FacetLogLimiter.DISTINCT_LIMIT + 50; i++) {
                FacetLogLimiter.emitDistinct("[Facet] FACET_DISTINCT_TEST changing=" + i);
            }
        } finally {
            System.setOut(original);
        }
        String out = captured.toString(StandardCharsets.UTF_8);
        assertEquals(1, out.lines().filter(line -> line.endsWith("reason=first")).count());
        assertEquals(1, out.lines().filter(line -> line.endsWith("reason=second")).count());
        assertTrue(out.lines().count() <= FacetLogLimiter.DISTINCT_LIMIT, "lines that never repeat are bounded too");
    }

    @Test
    void emitErrWritesAdmittedLinesToThePlainSystemErr() {
        // The async-compute census seat is System.err; bounding it must not
        // move the line to stdout. FACET_GROUP_VIEWPORT stands in as a bounded
        // tag no other test admits: the first LIMIT lines reach the stream,
        // the rest of this burst does not.
        PrintStream original = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setErr(new PrintStream(captured, true, StandardCharsets.UTF_8));
            for (int i = 0; i < FacetLogLimiter.LIMIT + 5; i++) {
                FacetLogLimiter.emitErr("[Facet] FACET_GROUP_VIEWPORT probe-" + i);
            }
        } finally {
            System.setErr(original);
        }
        String err = captured.toString(StandardCharsets.UTF_8);
        assertTrue(err.contains("probe-0"), "a bounded tag's early lines are printed");
        assertFalse(err.contains("probe-" + (FacetLogLimiter.LIMIT + 4)),
                "a bounded tag's lines past the limit are not printed");
    }

    @Test
    void suppressedBoundedLinesFindTheirCounterWithoutComputeIfAbsent() throws IOException {
        // #1822 seat 52: a bounded tag's lines keep arriving for the whole
        // session after the limit cuts them (FACET_ACQ_SUBMIT once per async
        // submission, FACET_ACCEPTED once per accepted draw), and admit()
        // found the tag's counter through ConcurrentHashMap.computeIfAbsent,
        // which synchronizes on the bin head even when the key is already
        // present - a monitor enter/exit per suppressed line. The counter is
        // now read with the lock-free get() and computeIfAbsent runs only on
        // a tag's first sight. Behaviour first: FACET_ACCEPTED is a bounded
        // tag no other test admits, so a thousand lines past the limit admit
        // exactly limit() and the summary's overrun stays exact. The source
        // pin is labelled structural: lock-freedom is not observable from
        // admit()'s answers, so the get-before-computeIfAbsent order is the
        // contract a refactor must not quietly undo.
        String tag = "FACET_ACCEPTED";
        assertTrue(FacetLogLimiter.isBounded(tag), tag + " is a bounded tag");
        int total = FacetLogLimiter.LIMIT + 1000;
        int admitted = 0;
        for (int i = 0; i < total; i++) {
            if (FacetLogLimiter.admit("[Facet] " + tag + " draw=" + i)) {
                admitted++;
            }
        }
        assertEquals(Math.min(FacetLogLimiter.limit(), total), admitted,
                tag + " passes its limit and no more");
        if (FacetLogLimiter.limit() < total) {
            assertTrue(FacetLogLimiter.suppressionSummary()
                            .contains(tag + "=" + (total - FacetLogLimiter.limit())),
                    tag + " overrun stays exact: " + FacetLogLimiter.suppressionSummary());
        }
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java"))
                .replace("\r\n", "\n");
        int method = source.indexOf("static boolean admit(String line)");
        assertTrue(method > 0, "admit must exist");
        String body = source.substring(method);
        int get = body.indexOf("COUNTS.get(tag)");
        int compute = body.indexOf("COUNTS.computeIfAbsent(tag");
        assertTrue(get >= 0, "admit must read the counter with get()");
        assertTrue(compute > get,
                "computeIfAbsent must sit behind the get() fast path, for first sight only");
    }

    @Test
    void admitTagCountsExactlyLikeAdmitOnTheBuiltLine() throws IOException {
        // #1822 seat 54: AsyncComputeQueue's submit/await census tags are bounded,
        // but the line was built - string, nanoTime reads and a native
        // vkGetSemaphoreCounterValue for the completed counter - before emitErr
        // decided admission, so every submission past the limit paid all of it for
        // a dropped line. admitTag takes the same decision from the tag alone:
        // FACET_CANCEL_STATE is a bounded tag no other test admits, so LIMIT + 50
        // tag admissions pass exactly limit() and the summary overrun is exact,
        // matching admit() on the built line. Null and unlisted tags pass
        // uncounted, as in admit(). The AsyncComputeQueue source pin is structural:
        // that the format/counter reads sit behind the admission check is not
        // observable from admitTag's answers.
        String tag = "FACET_CANCEL_STATE";
        assertTrue(FacetLogLimiter.isBounded(tag), tag + " is a bounded tag");
        int admitted = 0;
        for (int i = 0; i < FacetLogLimiter.LIMIT + 50; i++) {
            if (FacetLogLimiter.admitTag(tag)) {
                admitted++;
            }
        }
        assertEquals(FacetLogLimiter.limit(), admitted,
                tag + " passes its limit and no more by tag");
        int over = FacetLogLimiter.LIMIT + 50 - FacetLogLimiter.limit();
        if (over > 0) {
            assertTrue(FacetLogLimiter.suppressionSummary().contains(tag + "=" + over),
                    tag + " overrun stays exact: " + FacetLogLimiter.suppressionSummary());
        }
        assertTrue(FacetLogLimiter.admitTag(null), "a null tag passes, as a non-renderer line does");
        for (int i = 0; i < FacetLogLimiter.LIMIT * 20; i++) {
            assertTrue(FacetLogLimiter.admitTag("FACET_ADMIT_TAG_TEST_TAG"));
        }
        assertFalse(FacetLogLimiter.suppressionSummary().contains("FACET_ADMIT_TAG_TEST_TAG"),
                "unlisted tags are never counted: " + FacetLogLimiter.suppressionSummary());
        String queue = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/AsyncComputeQueue.java"))
                .replace("\r\n", "\n");
        for (String censusTag : new String[]{"FACET_ACQ_SUBMIT", "FACET_ACQ_AWAIT"}) {
            int admit = queue.indexOf("admitTag(\"" + censusTag + "\")");
            assertTrue(admit > 0, censusTag + " must admit by tag");
            String after = queue.substring(admit);
            int format = after.indexOf("format");
            int counter = after.indexOf("guardedCompletedValue()");
            assertTrue(format > 0 && counter > format,
                    censusTag + " formats and reads the counter only after admission");
        }
        assertFalse(queue.contains("emitErr("),
                "the census lines print behind admitTag, not through emitErr");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    /** Counted in one short session: 133 hand light lines while walking, and two refusal lines per screen opened. */
    @Test
    void linesThatRepeatWhilePlayingAreBounded() throws IOException {
        assertTrue(FacetLogLimiter.isBounded("FACET_HAND_LIGHT"));
        assertTrue(FacetLogLimiter.isBounded("FACET_SHADER_PROGRAM_REFUSED"));
        String recorder = Files.readString(source("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/"
                + "Lane2ImmediateRecorder.java"));
        assertTrue(recorder.contains("admitTag(\"FACET_SHADER_PROGRAM_REFUSED\")"));
        String hand = Files.readString(source("forge122/src/main/java/org/soutalab/facet/forge/mixin/core/"
                + "EntityRendererMixin.java"));
        assertTrue(hand.contains("FacetLogLimiter.emit(\"[Facet] FACET_HAND_LIGHT"));
    }

    /** The model mesh tag was on the list, yet 96 of its lines reached the log: they were printed past the limiter. */
    @Test
    void aBoundedTagIsNeverPrintedPastTheLimiter() throws IOException {
        java.util.regex.Pattern print =
                java.util.regex.Pattern.compile("System\\.out\\.println\\(\\s*\"\\[Facet\\] ([A-Za-z_0-9]+)");
        java.util.List<String> past = new java.util.ArrayList<>();
        for (String root : new String[] {"facet-vulkan/src/main/java", "forge122/src/main/java"}) {
            try (java.util.stream.Stream<Path> files = Files.walk(source(root))) {
                for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    String text = Files.readString(file);
                    java.util.regex.Matcher m = print.matcher(text);
                    while (m.find()) {
                        String before = text.substring(Math.max(0, m.start() - 700), m.start());
                        if (FacetLogLimiter.isBounded(m.group(1))
                                && !before.contains("admitTag(\"" + m.group(1) + "\")")) {
                            past.add(file.getFileName() + " " + m.group(1));
                        }
                    }
                }
            }
        }
        assertEquals(java.util.List.of(), past);
    }

    private static Path source(String repoRelative) {
        Path direct = Path.of(repoRelative);
        return Files.exists(direct) ? direct : Path.of("..").resolve(repoRelative);
    }
}
