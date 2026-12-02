package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for R-360's replay trace - the reachability pins. Both seats
 * sit on the one funnel of their path, behind an {@code if (ReplayTrace.ENABLED)}
 * guard, so a run without the switch pays one static-final boolean read per seat
 * and nothing else; and both noting helpers are pure observations, so arming the
 * trace cannot move the behaviour it exists to observe. The window seat is
 * inside {@code PackLane2Windows.emit}, through which every window draw of a
 * captured input passes; the flush seat is inside the group loop of
 * {@code drawPendingImmediate}, through which every queued group the window
 * records passes - a seat the measured traffic cannot bypass.
 */
class ReplayTraceWiringTest {

    private static final String TRACE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ReplayTrace.java";
    private static final String WINDOWS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackLane2Windows.java";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }

    /** The source between two markers, so a pin can speak about one method's body. */
    private static String slice(String text, String startMarker, String endMarker) {
        int start = text.indexOf(startMarker);
        assertTrue(start >= 0, "start marker missing: " + startMarker);
        int end = text.indexOf(endMarker, start + startMarker.length());
        assertTrue(end > start, "end marker missing after start: " + endMarker);
        return text.substring(start, end);
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }

    @Test void gateIsTheSharedBooleanParse() throws IOException {
        String trace = read(TRACE);
        assertTrue(trace.contains(
                "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.replayTrace\");"),
                "the gate must resolve through DebugProps under facet.debug.replayTrace");
    }

    @Test void windowSeatIsGuardedInsideEmit() throws IOException {
        String windows = read(WINDOWS);
        String emit = slice(windows, "private void emit(", "private Lane2CaptureLedger.SkipReason tryDraw(");
        assertTrue(emit.contains("if (ReplayTrace.ENABLED) {"),
                "the window seat must guard the trace on the gate");
        assertTrue(emit.contains("ReplayTrace.noteWindowDraw(session.frameId(), input"),
                "the window seat must note the emitted input with its session frame");
        assertTrue(emit.indexOf("tryDraw(input, programName, shadow, cmd, target)")
                < emit.indexOf("ReplayTrace.noteWindowDraw("),
                "the note follows the draw, so it can name the outcome");
    }

    @Test void windowsTouchTheTraceOnlyAtTheGuardedSeat() throws IOException {
        String windows = read(WINDOWS);
        assertEquals(2, occurrences(windows, "ReplayTrace."),
                "the gate read and the note call in emit are the only touches");
    }

    @Test void flushSeatIsGuardedInsideTheGroupLoop() throws IOException {
        String recorder = read(RECORDER);
        int guard = recorder.indexOf("if (org.soutalab.facet.vulkan.pack.ReplayTrace.ENABLED) {");
        int call = recorder.indexOf("facet$traceReplayFlush(group, mesh, groupDrew);", Math.max(guard, 0));
        assertTrue(guard >= 0 && call > guard,
                "the flush seat must guard the trace on the gate at the group loop");
        String loop = slice(recorder, "void drawPendingImmediate(",
                "facet$traceReplayFlush(group, mesh, groupDrew);");
        assertTrue(loop.contains("this.frame.recordedImmediateGroups.add(group);"),
                "the seat sits inside drawPendingImmediate, the one window recording"
                        + " every queued group passes through, after the recorded move"
                        + " - so the note speaks about a finished group");
    }

    @Test void flushHelperReadsTheStampWithoutRefreshingIt() throws IOException {
        String recorder = read(RECORDER);
        String helper = slice(recorder, "private void facet$traceReplayFlush(",
                "static boolean facet$countsTowardPendingIndices(");
        assertTrue(helper.contains("group.stamp == null ? -1L : group.stamp.frameId"),
                "the group's queue frame is its stamp's frame, or -1 when unstamped");
        assertTrue(helper.contains(
                "org.soutalab.facet.vulkan.pack.ReplayTrace.noteFlushGroup(this.frame.frameId, groupFrame,"),
                "the helper must hand the finished group to the trace");
        assertFalse(helper.contains("GroupStamp.obtain"),
                "the trace must not refresh the stamp it ages the group by");
        assertFalse(helper.contains("immediateGroups.remove"),
                "the trace must not mutate the queue it observes");
        assertFalse(helper.contains("recordedImmediateGroups.add"),
                "the trace must not mutate the recorded list it observes");
    }

    @Test void recorderTouchesTheTraceOnlyAtTheGuardedSeatAndTheHelper() throws IOException {
        String recorder = read(RECORDER);
        // The gate read at the group loop, the note call in the helper, and the
        // helper javadoc's {@code ReplayTrace.ENABLED} mention.
        assertEquals(3, occurrences(recorder, "ReplayTrace."),
                "the gate read, the helper's note call and one javadoc mention are the only touches");
    }
}
