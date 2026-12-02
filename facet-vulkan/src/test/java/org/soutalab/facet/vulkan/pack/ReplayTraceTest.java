package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-360's replay trace, driven through its testable cores: the gate (off unless
 * the switch is passed), the shared per-frame ledger (the cap holds, suppression
 * is counted, the summary states both seats' denominators) and the two record
 * lines themselves - the window seat's registration identity and outcome, and
 * the flush seat's cross-frame row (a same-frame group is counted, never
 * printed: it is the ordinary flush, not a replay).
 */
class ReplayTraceTest {

    @Test void gateIsOffByDefault() {
        assertFalse(ReplayTrace.ENABLED);
    }

    @Test void defaultCapIsThirtyTwoPerFrame() {
        assertEquals(32, ReplayTrace.MAX_PER_FRAME);
    }

    @Test void frameLedgerCapHoldsAndSuppressionIsCounted() {
        ReplayTrace.FrameLedger ledger = new ReplayTrace.FrameLedger();
        assertNull(ledger.roll(100L), "no previous frame, no summary");
        int admitted = 0;
        for (int i = 0; i < 5; i++) {
            ledger.noteHit();
            if (ledger.admit(3)) {
                admitted++;
            }
        }
        assertEquals(3, admitted, "the cap admits exactly maxPerFrame lines");
        assertEquals(5, ledger.hits(), "hits keep counting past the cap");
        String summary = ledger.roll(101L);
        assertTrue(summary.contains("FACET_REPLAY_TRACE_FRAME"), summary);
        assertTrue(summary.contains("frame=100"), summary);
        assertTrue(summary.contains("hits=5"), summary);
        assertTrue(summary.contains("printed=3"), summary);
        assertTrue(summary.contains("suppressed=2"), summary);
        assertNull(ledger.roll(101L), "same frame again: nothing to report");
    }

    @Test void frameLedgerSummaryStatesBothSeatsDenominators() {
        ReplayTrace.FrameLedger ledger = new ReplayTrace.FrameLedger();
        assertNull(ledger.roll(200L));
        ledger.noteWindowHit();
        ledger.noteWindowHit();
        ledger.noteFlushDrawn();
        ledger.noteFlushDrawn();
        ledger.noteFlushDrawn();
        ledger.noteFlushCross();
        String summary = ledger.roll(201L);
        assertTrue(summary.contains("windowHits=2"), summary);
        assertTrue(summary.contains("flushDrawn=3"), summary);
        assertTrue(summary.contains("flushCross=1"), summary);
    }

    @Test void frameLedgerQuietFrameProducesNoSummary() {
        ReplayTrace.FrameLedger ledger = new ReplayTrace.FrameLedger();
        assertNull(ledger.roll(7L));
        assertNull(ledger.roll(8L), "a frame with no notes stays silent");
    }

    @Test void noteWindowDrawPrintsTheWindowLineWithItsFields() {
        Lane2CaptureLedger.Input input = new Lane2CaptureLedger.Input(7L,
                Lane2CaptureLedger.InputKind.OTHER, false, true, 3, 48,
                org.lwjgl.opengl.GL11.GL_QUADS, 123, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        float[] modelView = new float[16];
        modelView[12] = 0.5f;
        modelView[13] = -100.0f;
        modelView[14] = 0.25f;
        Lane2CaptureSession.Payload payload = new Lane2CaptureSession.Payload(
                new byte[48 * 28], 3, org.lwjgl.opengl.GL11.GL_QUADS,
                modelView, new float[16], 0x1234L, 0x5678L, -1, null);
        String line = captureStdout(() -> ReplayTrace.noteWindowDraw(
                987_654L, input, payload, false, null));
        assertTrue(line.contains("FACET_REPLAY_TRACE seat=window"), line);
        assertTrue(line.contains("frame=987654"), line);
        assertTrue(line.contains("id=7"), line);
        assertTrue(line.contains("kind=OTHER"), line);
        assertTrue(line.contains("window=ENTITIES"), line);
        assertTrue(line.contains("fmt=3"), line);
        assertTrue(line.contains("vertices=48"), line);
        assertTrue(line.contains("mode=QUADS(7)"), line);
        assertTrue(line.contains("texName=123"), line);
        assertTrue(line.contains("texView=0x1234"), line);
        assertTrue(line.contains("texSampler=0x5678"), line);
        assertTrue(line.contains("entity=-1"), line);
        assertTrue(line.contains("mvT=(0.5,-100.0,0.25)"), line);
        assertTrue(line.contains("shadow=0"), line);
        assertTrue(line.contains("outcome=drawn"), line);
    }

    @Test void noteWindowDrawNamesTheSkipReason() {
        Lane2CaptureLedger.Input input = new Lane2CaptureLedger.Input(9L,
                Lane2CaptureLedger.InputKind.HAND, false, true, 3, 24,
                org.lwjgl.opengl.GL11.GL_QUADS, 0, true,
                Lane2CaptureLedger.SkySubStage.NONE, false);
        String line = captureStdout(() -> ReplayTrace.noteWindowDraw(
                987_655L, input, null, false, Lane2CaptureLedger.SkipReason.NO_PROGRAM));
        assertTrue(line.contains("seat=window"), line);
        assertTrue(line.contains("outcome=skip:NO_PROGRAM"), line);
        assertTrue(line.contains("mvT=(absent)"), line);
    }

    @Test void noteFlushGroupPrintsACrossFrameRow() {
        String line = captureStdout(() -> ReplayTrace.noteFlushGroup(
                500L, 499L, 0xabc, 0xdef, true, 3, 48, 2, 77, true, false, false,
                0.5f, -100.0f, 0.25f));
        assertTrue(line.contains("FACET_REPLAY_TRACE seat=flush"), line);
        assertTrue(line.contains("frame=500"), line);
        assertTrue(line.contains("groupFrame=499"), line);
        assertTrue(line.contains("age=1"), line);
        assertTrue(line.contains("group=@abc"), line);
        assertTrue(line.contains("mesh=@def"), line);
        assertTrue(line.contains("fmt=3"), line);
        assertTrue(line.contains("vertices=48"), line);
        assertTrue(line.contains("batches=2"), line);
        assertTrue(line.contains("texture=77"), line);
        assertTrue(line.contains("onMain=1"), line);
        assertTrue(line.contains("borrowed=0"), line);
        assertTrue(line.contains("mvT=(0.5,-100.0,0.25)"), line);
    }

    @Test void noteFlushGroupStaysSilentForASameFrameGroup() {
        String line = captureStdout(() -> ReplayTrace.noteFlushGroup(
                600L, 600L, 0x123, 0x456, true, 3, 48, 1, 77, true, false, false,
                0.0f, 0.0f, 0.0f));
        assertFalse(line.contains("seat=flush"),
                "a same-frame group is the ordinary flush, not a replay: " + line);
    }

    @Test void noteFlushGroupStaysSilentForAnUndrawnGroup() {
        String line = captureStdout(() -> ReplayTrace.noteFlushGroup(
                700L, 690L, 0x123, 0x456, false, 3, 48, 1, 77, true, false, false,
                0.0f, 0.0f, 0.0f));
        assertFalse(line.contains("seat=flush"),
                "a group the window refused is not a replay: " + line);
    }

    private static String captureStdout(Runnable action) {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            action.run();
        } finally {
            System.setOut(original);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }
}
