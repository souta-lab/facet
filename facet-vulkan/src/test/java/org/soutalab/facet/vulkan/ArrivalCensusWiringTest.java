package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for R-360's arrival census: the gate is the tree's one
 * boolean parse under a registered property, and every seat sits behind an
 * {@code if (ArrivalCensus.ENABLED)} guard, so a run without the switch pays
 * one static-final boolean read per seat and nothing else. The seats
 * themselves are pinned so a refactor cannot quietly move the census off the
 * submission funnel's mouth, the queue funnel, or the accept path's close.
 */
class ArrivalCensusWiringTest {

    private static final String CENSUS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ArrivalCensus.java";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String FLAGS =
            "facet-core/src/main/java/org/soutalab/facet/core/FacetDebugFlags.java";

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

    /** Every occurrence of {@code call} must be preceded, within {@code window} chars, by the gate. */
    private static void assertGuarded(String text, String call, int window) {
        int count = 0;
        for (int at = text.indexOf(call); at >= 0; at = text.indexOf(call, at + call.length())) {
            count++;
            String before = text.substring(Math.max(0, at - window), at);
            assertTrue(before.contains("ArrivalCensus.ENABLED"),
                    "unguarded census call at index " + at + ": ..." + before);
        }
        assertTrue(count > 0, "census call missing entirely: " + call);
    }

    @Test void gateIsTheSharedBooleanParse() throws IOException {
        String census = read(CENSUS);
        assertTrue(census.contains(
                "public static final boolean ENABLED = DebugProps.bool(\"facet.debug.arrivalCensus\");"),
                "the gate must resolve through DebugProps under facet.debug.arrivalCensus");
    }

    @Test void gatePropertyIsRegistered() throws IOException {
        String flags = read(FLAGS);
        assertTrue(flags.contains("\"facet.debug.arrivalCensus\""),
                "the gate property must be listed in FacetDebugFlags.REGISTERED_PROPERTIES");
    }

    @Test void arrivalSeatIsGuardedAtTheFunnelMouth() throws IOException {
        String recorder = read(RECORDER);
        assertGuarded(recorder, "ArrivalCensus.noteArrival(", 400);
        String submit = slice(recorder, "boolean submitGeometryBatch(Object vertexFormat",
                "facet$captureLane2Input(formatId");
        assertTrue(submit.contains("ArrivalCensus.noteArrival("),
                "the arrival seat must sit at the funnel's mouth, ahead of the capture registration");
    }

    @Test void queueSeatIsGuardedInTheQueueFunnel() throws IOException {
        String recorder = read(RECORDER);
        assertGuarded(recorder, "ArrivalCensus.noteQueue(", 400);
        String queue = slice(recorder, "void facet$queueImmediateGroup(ImmediateGroup group)",
                "void facet$retainQueuedImmediateGroups");
        assertTrue(queue.contains("ArrivalCensus.noteQueue(this.frame.frameId, group, null)"),
                "the queue funnel must note off-accept-path groups with a stack-classified issuer");
    }

    @Test void closeSeatIsGuardedWithTheRecorderIssuer() throws IOException {
        String recorder = read(RECORDER);
        String close = slice(recorder, "void closeCurrentImmediateGroupBody()", "void discardImmediateGroups()");
        assertTrue(close.contains("ArrivalCensus.noteQueue(this.frame.frameId, group, \"recorder\")"),
                "the accept path's close must note its groups with the recorder issuer");
    }

    @Test void recorderTouchesTheCensusOnlyAtTheThreeSeats() throws IOException {
        String recorder = read(RECORDER);
        int mentions = 0;
        for (int at = recorder.indexOf("ArrivalCensus."); at >= 0;
             at = recorder.indexOf("ArrivalCensus.", at + 1)) {
            if (at > 0 && Character.isJavaIdentifierPart(recorder.charAt(at - 1))) {
                continue; // a longer class name ending in the same suffix (UpstreamArrivalCensus)
            }
            mentions++;
        }
        assertEquals(6, mentions,
                "three seats, each one guard read plus one note call, and no other contact");
    }
}
