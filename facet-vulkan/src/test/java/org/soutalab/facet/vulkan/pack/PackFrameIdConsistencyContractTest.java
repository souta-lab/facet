package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The frame-id consistency contract of diagnosis T0-1 (NEON-PACK-DIAGNOSIS
 * Wave 0-1): one frame, one identity, on both sides of its world snapshot.
 * The native seat and the Lane 2 capture open at the world pass' head under
 * the coordinator's pre-advance frame id; the camera boundary then advances
 * the counter inside the same frame, and the recording gate, the promotion
 * and the present correspondence all read the post-advance id. Before this
 * contract the advance split the frame in two - the gate refused the seated
 * frame on every attempt, silently, until the activation machine's budget
 * ran out - so the advance is owned by the coordinator and re-stamps the
 * seat family in the same step. The seat and the session are plain statics
 * and objects, so their half is behavioral here; the coordinator is
 * device-bound, so its wiring is pinned in source, in the form of
 * {@link PackSeatInstrumentContractTest}.
 */
class PackFrameIdConsistencyContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String COORDINATOR = ROOT + "FrameCoordinator.java";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";
    private static final String BRIDGE = ROOT + "Lane2PackCaptureBridge.java";

    /** A sink that only records what the seat asked of it. */
    private static final class StubSink implements PackFrameSink {
        private long promotedFrame = Long.MIN_VALUE;

        @Override
        public boolean promote(long frameId) {
            promotedFrame = frameId;
            return true;
        }

        @Override
        public void closePackWindow() {
        }
    }

    private static long counter(String summary, String key) {
        int at = summary.indexOf(key + "=");
        if (at < 0) {
            throw new AssertionError("counter " + key + " missing from: " + summary);
        }
        int start = at + key.length() + 1;
        int end = start;
        while (end < summary.length() && Character.isDigit(summary.charAt(end))) {
            end++;
        }
        return Long.parseLong(summary.substring(start, end));
    }

    @Test
    void seatRestampsAcrossTheSnapshotBoundaryAndThePresentAgrees() {
        StubSink sink = new StubSink();
        long head = 700_001L;
        long afterSnapshot = head + 1L;
        try {
            // The pass' head: the seat opens under the pre-advance id.
            ShaderPackRuntime.beginNativeFrame(null, null, null, null, head, 2, sink);
            assertEquals(head, ShaderPackRuntime.seatFrameId());

            // Another sink's advance, and an advance naming another frame,
            // must not rename this seat.
            ShaderPackRuntime.restampSeatFrameId(new StubSink(), head, afterSnapshot);
            ShaderPackRuntime.restampSeatFrameId(sink, head + 41L, afterSnapshot);
            assertEquals(head, ShaderPackRuntime.seatFrameId());

            // The camera boundary: the coordinator's advance re-stamps the seat.
            ShaderPackRuntime.restampSeatFrameId(sink, head, afterSnapshot);
            assertEquals(afterSnapshot, ShaderPackRuntime.seatFrameId());

            // The pass' return and the present then name the frame by the one
            // id: a pack frame noted under it is the frame its present shows.
            String before = PackFrameCorrespondence.summary();
            PackFrameCorrespondence.notePackFrame(afterSnapshot,
                    List.of("begin", "gbuffers", "composite", "final"), false);
            PackFrameCorrespondence.notePresent(afterSnapshot, 3L, 2, true);
            String after = PackFrameCorrespondence.summary();
            assertEquals(1, counter(after, "presentPack") - counter(before, "presentPack"));
        } finally {
            ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        }
    }

    @Test
    void captureSessionRestampsToThePostSnapshotId() {
        Lane2CaptureSession session = new Lane2CaptureSession(700_101L);
        assertEquals(700_101L, session.frameId());
        session.restampFrameId(700_102L);
        assertEquals(700_102L, session.frameId());
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    /** The body of one method: from its signature to the method-closing brace line after it. */
    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "the method exists: " + signature);
        int end = source.indexOf("\n    }\n", start);
        assertTrue(end > start, "the method body closes: " + signature);
        return source.substring(start, end);
    }

    private static int occurrences(String source, String needle) {
        int count = 0;
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) {
            count++;
        }
        return count;
    }

    @Test
    void theCounterAdvancesOnlyThroughTheCoordinatorsSnapshotAdvance() throws IOException {
        String recorder = read(RECORDER);
        assertEquals(0, occurrences(recorder, "frame.frameId++"),
                "no direct counter advance survives in the recorder");
        assertEquals(1, occurrences(read(BRIDGE), "this.host.frame.advanceFrameIdAtSnapshot();"),
                "the snapshot boundary advances through the coordinator's one seat");

        String coordinator = read(COORDINATOR);
        String advance = methodBody(coordinator, "long advanceFrameIdAtSnapshot()");
        assertTrue(advance.contains("this.frameId = endedFrameId + 1L;"),
                "the advance moves the counter exactly one frame");
        assertTrue(advance.contains("this.captureSession.frameId() == endedFrameId")
                        && advance.contains("this.captureSession.restampFrameId(this.frameId);"),
                "the advance re-stamps the open capture session of the frame that ended");
        assertTrue(advance.contains("ShaderPackRuntime.restampSeatFrameId(")
                        && advance.contains("this, endedFrameId, this.frameId);"),
                "the advance re-stamps this coordinator's open native seat in the same step");
    }

    @Test
    void theRecordingGateAndThePromotionKeepTheirCurrentFrameGuards() throws IOException {
        String coordinator = read(COORDINATOR);
        String gate = methodBody(coordinator, "public boolean beginPackRecording(long packFrameId)");
        assertTrue(gate.contains("packFrameId != this.frameId"),
                "the recording gate still refuses a frame that is not the current one");
        String promote = methodBody(coordinator, "public boolean promoteToPackTemplate(long promotedFrameId)");
        assertTrue(promote.contains("promotedFrameId != this.frameId"),
                "the promotion still refuses a frame that is not the current one");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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
}
