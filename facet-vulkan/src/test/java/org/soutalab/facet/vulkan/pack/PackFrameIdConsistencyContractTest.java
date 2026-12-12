package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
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
 * {@link PackSeatInstrumentContractTest}. Per AGENTS.md those source pins
 * are kept only because the coordinator/recorder wiring shape itself is
 * the contract there (the single advance seat and the current-frame
 * guards); every seat reachable without a device is executed directly.
 */
class PackFrameIdConsistencyContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String COORDINATOR = ROOT + "FrameCoordinator.java";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";

    /** A sink that only records what the seat asked of it. */
    private static final class StubSink implements PackFrameSink {
        private long promotedFrame = Long.MIN_VALUE;
        private int windowCloses;

        @Override
        public boolean promote(long frameId) {
            promotedFrame = frameId;
            return true;
        }

        @Override
        public void closePackWindow() {
            windowCloses++;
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
    void seatSnapshotReadsTheWholeTupleAsOneConsistentGroup() {
        StubSink sink = new StubSink();
        long head = 700_201L;
        try {
            ShaderPackRuntime.beginNativeFrame(null, null, null, null, head, 2, sink);
            ShaderPackRuntime.SeatSnapshot atOpen = ShaderPackRuntime.seatSnapshot();
            assertEquals(head, atOpen.frameId());
            assertEquals(2, atOpen.frameSlot());
            assertEquals(ShaderPackRuntime.seatSwapchainTargets(), atOpen.swapchainTargets());

            // The restamp renames the snapshot's id in the same step as the
            // individual accessor's: the snapshot is the same seat, read once.
            ShaderPackRuntime.restampSeatFrameId(sink, head, head + 1L);
            ShaderPackRuntime.SeatSnapshot after = ShaderPackRuntime.seatSnapshot();
            assertEquals(head + 1L, after.frameId());
            assertEquals(ShaderPackRuntime.seatFrameId(), after.frameId());
            assertEquals(2, after.frameSlot());
        } finally {
            ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        }
        ShaderPackRuntime.SeatSnapshot closed = ShaderPackRuntime.seatSnapshot();
        assertEquals(-1, closed.frameSlot(), "a closed seat snapshots the -1 slot");
    }

    @Test
    void captureSessionRestampsToThePostSnapshotId() {
        Lane2CaptureSession session = new Lane2CaptureSession(700_101L);
        assertEquals(700_101L, session.frameId());
        session.restampFrameId(700_102L);
        assertEquals(700_102L, session.frameId());
    }

    @Test
    void nullSinkAndClosedSeatRestampsAreNoOps() {
        StubSink sink = new StubSink();
        long head = 701_001L;
        try {
            ShaderPackRuntime.beginNativeFrame(null, null, null, null, head, 1, sink);
            ShaderPackRuntime.restampSeatFrameId(null, head, head + 1L);
            assertEquals(head, ShaderPackRuntime.seatFrameId(),
                    "a null sink never renames the seat");
            ShaderPackRuntime.restampSeatFrameId(sink, head, head + 1L);
            assertEquals(head + 1L, ShaderPackRuntime.seatFrameId());
        } finally {
            ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        }
        assertEquals(1, sink.windowCloses, "closing the seat closes its pack window once");
        ShaderPackRuntime.SeatSnapshot closed = ShaderPackRuntime.seatSnapshot();
        assertEquals(head + 1L, closed.frameId(), "a closed seat still reports its last frame id");
        assertEquals(-1, closed.frameSlot());
        assertNull(closed.swapchainTargets());
        // The sink is cleared on close, so even a restamp naming the stale
        // id exactly cannot resurrect or rename the closed seat.
        ShaderPackRuntime.restampSeatFrameId(sink, head + 1L, head + 2L);
        assertEquals(head + 1L, ShaderPackRuntime.seatFrameId());
        assertEquals(-1, ShaderPackRuntime.seatFrameSlot());
    }

    @Test
    void successiveAdvancesChainOnlyThroughTheCurrentId() {
        StubSink sink = new StubSink();
        long head = 701_101L;
        try {
            ShaderPackRuntime.beginNativeFrame(null, null, null, null, head, 0, sink);
            // A same-id restamp is a harmless no-op, not a rename.
            ShaderPackRuntime.restampSeatFrameId(sink, head, head);
            assertEquals(head, ShaderPackRuntime.seatFrameId());
            ShaderPackRuntime.restampSeatFrameId(sink, head, head + 1L);
            // Replaying the first advance (stale ended id) must not move the
            // seat again; only the advance ending the current id chains.
            ShaderPackRuntime.restampSeatFrameId(sink, head, head + 1L);
            assertEquals(head + 1L, ShaderPackRuntime.seatFrameId());
            ShaderPackRuntime.restampSeatFrameId(sink, head + 1L, head + 2L);
            assertEquals(head + 2L, ShaderPackRuntime.seatFrameId());
            assertEquals(head + 2L, ShaderPackRuntime.seatSnapshot().frameId());
            assertEquals(0, ShaderPackRuntime.seatFrameSlot(),
                    "restamps rename the id only, never the slot");
        } finally {
            ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        }
    }

    @Test
    void seatReplacementTransfersRestampOwnershipToTheNewSink() {
        StubSink first = new StubSink();
        StubSink second = new StubSink();
        long head = 701_201L;
        try {
            ShaderPackRuntime.beginNativeFrame(null, null, null, null, head, 1, first);
            ShaderPackRuntime.beginNativeFrame(null, null, null, null, head + 10L, 0, second);
            assertEquals(head + 10L, ShaderPackRuntime.seatFrameId());
            assertEquals(0, ShaderPackRuntime.seatFrameSlot());
            ShaderPackRuntime.restampSeatFrameId(first, head + 10L, head + 11L);
            assertEquals(head + 10L, ShaderPackRuntime.seatFrameId(),
                    "the replaced seat's sink no longer owns the restamp");
            ShaderPackRuntime.restampSeatFrameId(second, head + 10L, head + 11L);
            assertEquals(head + 11L, ShaderPackRuntime.seatFrameId());
        } finally {
            ShaderPackRuntime.endNativeFrame(ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        }
        assertEquals(1, second.windowCloses);
    }

    @Test
    void presentUnderADifferentIdThanThePackFrameCountsNormal() {
        // The T0-1 split itself: pack work noted under the pre-advance id,
        // the present naming the post-advance id, is not a pack present.
        long head = 701_301L;
        String before = PackFrameCorrespondence.summary();
        PackFrameCorrespondence.notePackFrame(head,
                List.of("begin", "gbuffers", "composite", "final"), false);
        PackFrameCorrespondence.notePresent(head + 1L, 3L, 0, true);
        String after = PackFrameCorrespondence.summary();
        assertEquals(0, counter(after, "presentPack") - counter(before, "presentPack"));
        assertEquals(1, counter(after, "presentNormal") - counter(before, "presentNormal"));
        assertEquals(1, counter(after, "presents") - counter(before, "presents"));
        // The stale pre-advance record was purged by that present, so a
        // late present under the old id cannot claim it either.
        PackFrameCorrespondence.notePresent(head, 3L, 1, true);
        String late = PackFrameCorrespondence.summary();
        assertEquals(0, counter(late, "presentPack") - counter(after, "presentPack"));
        assertEquals(1, counter(late, "presentNormal") - counter(after, "presentNormal"));
    }

    @Test
    void finalSkippedMissingFinalAndEmptyStagesCountNormal() {
        long base = 701_401L;
        String before = PackFrameCorrespondence.summary();
        PackFrameCorrespondence.notePackFrame(base,
                List.of("begin", "gbuffers", "composite", "final"), true);
        PackFrameCorrespondence.notePresent(base, 3L, 0, true);
        PackFrameCorrespondence.notePackFrame(base + 1L,
                List.of("begin", "gbuffers", "composite"), false);
        PackFrameCorrespondence.notePresent(base + 1L, 3L, 1, true);
        PackFrameCorrespondence.notePackFrame(base + 2L, List.of(), false);
        PackFrameCorrespondence.notePresent(base + 2L, 3L, 2, true);
        String after = PackFrameCorrespondence.summary();
        assertEquals(0, counter(after, "presentPack") - counter(before, "presentPack"),
                "only a completed, unskipped final stage makes a pack present");
        assertEquals(3, counter(after, "presentNormal") - counter(before, "presentNormal"));
        assertEquals(1, counter(after, "finalSkipped") - counter(before, "finalSkipped"));
        assertEquals(3, counter(after, "packFrames") - counter(before, "packFrames"));
    }

    @Test
    void unpresentedPresentConsumesTheRecordWithoutCountingEitherWay() {
        long frame = 701_501L;
        String before = PackFrameCorrespondence.summary();
        PackFrameCorrespondence.notePackFrame(frame,
                List.of("begin", "composite", "final"), false);
        PackFrameCorrespondence.notePresent(frame, 3L, 0, false);
        String after = PackFrameCorrespondence.summary();
        assertEquals(1, counter(after, "presents") - counter(before, "presents"));
        assertEquals(0, counter(after, "presentPack") - counter(before, "presentPack"));
        assertEquals(0, counter(after, "presentNormal") - counter(before, "presentNormal"));
        // The record is consumed even when nothing was presented: a second
        // present for the same id is a normal present, not a pack one.
        PackFrameCorrespondence.notePresent(frame, 3L, 1, true);
        String second = PackFrameCorrespondence.summary();
        assertEquals(0, counter(second, "presentPack") - counter(after, "presentPack"));
        assertEquals(1, counter(second, "presentNormal") - counter(after, "presentNormal"));
    }

    @Test
    void captureSessionRestampAndResetKeepTheSameSession() {
        Lane2CaptureSession session = new Lane2CaptureSession(701_601L);
        Object ledger = session.ledger();
        session.restampFrameId(701_601L);
        assertEquals(701_601L, session.frameId(), "a same-id restamp is a no-op rename");
        session.restampFrameId(701_602L);
        assertEquals(701_602L, session.frameId());
        assertSame(ledger, session.ledger(), "a restamp touches the id only");
        session.reset(701_700L);
        assertEquals(701_700L, session.frameId(), "reset reopens the session on the new frame");
        assertSame(ledger, session.ledger());
        session.restampFrameId(701_701L);
        assertEquals(701_701L, session.frameId(),
                "a reset session restamps across its own snapshot boundary");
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
        assertEquals(1, occurrences(recorder, "this.frame.advanceFrameIdAtSnapshot();"),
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
