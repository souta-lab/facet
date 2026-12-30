package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #1494: the borrow seat's recording guard. The borrow entry
 * ({@code PresentSwapchain.facet$ensureBorrowedFrameImage}) used to refuse the borrow
 * whenever {@code Lane2ImmediateRecorder.facet$recordingOpen()} answered true. That
 * predicate is the resource-retire guard's, and it keys not only on the frame's open
 * recording but also on the GL-side {@code immediateWindowBusy} batching flag - which the
 * HUD-cache composite, the panorama/sink composite and {@code drawPendingImmediate} all
 * raise before they open the frame's recording head. At the frame head the unified
 * buffer is not open yet, so the borrow verdict hinged on that batching flag alone: a
 * frame whose recording head was opened by one of those paths silently kept its owned
 * image and took the composed present, while the next frame borrowed and took the
 * direct present. The refusal was silent because it precedes every bypass note in the
 * borrow seat.
 *
 * The guard now reads the recording state itself - the only state the borrow's own
 * contract names ("never called while a recording is open: an acquire is a queue
 * operation, not a recording"). The predicate is executed exhaustively below. The seat
 * pins are shape contracts: the borrow seat is device-bound (swapchain acquire), so
 * where the guard stands in that seat cannot be observed headless and the seat's shape
 * itself is the contract (AGENTS.md).
 */
class BorrowRecordingGuardContractTest {

    /** An open recording refuses the borrow, in either of its two forms. */
    @Test
    void anOpenRecordingRefusesTheBorrow() {
        assertTrue(PresentSwapchain.facet$borrowBlockedByOpenRecording(true, false),
                "the frame's unified buffer open refuses");
        assertTrue(PresentSwapchain.facet$borrowBlockedByOpenRecording(false, true),
                "a recording command buffer refuses");
        assertTrue(PresentSwapchain.facet$borrowBlockedByOpenRecording(true, true),
                "both open refuses");
    }

    /** No open recording lets the borrow proceed to its remaining conditions. */
    @Test
    void noOpenRecordingLetsTheBorrowProceed() {
        assertFalse(PresentSwapchain.facet$borrowBlockedByOpenRecording(false, false),
                "a frame head with nothing recording borrows");
    }

    /** Exhaustive table: blocked iff some recording is open. */
    @Test
    void theGuardIsExactlyTheDisjunctionOfTheTwoRecordingStates() {
        boolean[] values = {false, true};
        for (boolean bufferOpen : values) {
            for (boolean recording : values) {
                assertEquals(bufferOpen || recording,
                        PresentSwapchain.facet$borrowBlockedByOpenRecording(bufferOpen, recording),
                        "bufferOpen=" + bufferOpen + " recording=" + recording);
            }
        }
    }

    /** The borrow seat consults the recording-state guard, not the retire predicate. */
    @Test
    void theBorrowSeatConsultsTheRecordingStateGuard() throws IOException {
        String body = ensureBody();
        assertTrue(body.contains("facet$borrowBlockedByOpenRecording(frame.frameBufferOpen,"),
                "the guard reads the frame's unified-buffer state at the call");
        assertTrue(body.contains("frame.commandState != null && frame.commandState.recording()"),
                "the guard reads the command buffer's recording state at the call");
        assertFalse(body.contains("facet$recordingOpen()"),
                "the retire guard's wider predicate (with its immediateWindowBusy term) is"
                        + " no longer the borrow's gate");
        int guard = body.indexOf("facet$borrowBlockedByOpenRecording(");
        int borrow = body.indexOf("target.borrowNextPresentImage(");
        assertTrue(guard >= 0 && borrow > guard, "the guard stands before the borrow is taken");
    }

    private static String ensureBody() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java"));
        int start = source.indexOf("void facet$ensureBorrowedFrameImage()");
        int end = source.indexOf("void runSwapchainProbe()", start);
        assertTrue(start >= 0 && end > start, "the borrow entry is present");
        return source.substring(start, end);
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
