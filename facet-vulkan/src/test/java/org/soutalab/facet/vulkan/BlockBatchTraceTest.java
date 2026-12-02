package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-360's BLOCK batch trace, driven through its testable cores: the gate (off unless
 * the switch is passed), the per-frame ledger (the cap holds, suppression is counted,
 * the frame summary states the totals) and the record line itself (the discriminating
 * tuple the diagnosis pre-registered - vertex count, the modelView translation the
 * batch is placed with, the mirror's dirty flag at arrival, the shortened caller
 * stack - plus the retained flag and the world-pass state that divide the two
 * seats' arrivals, printed in its pinned form).
 */
class BlockBatchTraceTest {

    @Test void gateIsOffByDefault() {
        assertFalse(BlockBatchTrace.ENABLED);
    }

    @Test void defaultCapIsSixteenPerFrame() {
        assertEquals(16, BlockBatchTrace.MAX_PER_FRAME);
    }

    @Test void frameLedgerCapHoldsAndSuppressionIsCounted() {
        BlockBatchTrace.FrameLedger ledger = new BlockBatchTrace.FrameLedger();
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
        assertTrue(summary.contains("FACET_BLOCK_BATCH_TRACE_FRAME"), summary);
        assertTrue(summary.contains("frame=100"), summary);
        assertTrue(summary.contains("hits=5"), summary);
        assertTrue(summary.contains("printed=3"), summary);
        assertTrue(summary.contains("suppressed=2"), summary);
        assertNull(ledger.roll(101L), "same frame again: nothing to report");
    }

    @Test void frameLedgerQuietFrameProducesNoSummary() {
        BlockBatchTrace.FrameLedger ledger = new BlockBatchTrace.FrameLedger();
        assertNull(ledger.roll(7L));
        assertNull(ledger.roll(8L), "a frame with no arrivals stays silent");
    }

    @Test void notePrintsTheTraceLineWithItsFields() {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            BlockBatchTrace.noteBlockBatch(987_654L, 48, org.lwjgl.opengl.GL11.GL_QUADS,
                    false, 0.5f, -100.0f, 0.25f, true, true);
        } finally {
            System.setOut(original);
        }
        String line = captured.toString(StandardCharsets.UTF_8);
        assertTrue(line.contains("FACET_BLOCK_BATCH_TRACE"), line);
        assertTrue(line.contains("frame=987654"), line);
        assertTrue(line.contains("seq="), line);
        assertTrue(line.contains("vertices=48"), line);
        assertTrue(line.contains("mode=QUADS(7)"), line);
        assertTrue(line.contains("retained=0"), line);
        assertTrue(line.contains("worldPass=1"), line);
        assertTrue(line.contains("mvT=(0.5,-100.0,0.25)"), line);
        assertTrue(line.contains("matricesDirty=1"), line);
        assertTrue(line.contains(
                "stack=org.soutalab.facet.vulkan.BlockBatchTraceTest#"), line);
    }

    @Test void notePrintsAnOutOfPassRetainedArrivalInTheSameLineForm() {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            BlockBatchTrace.noteBlockBatch(987_655L, 72, org.lwjgl.opengl.GL11.GL_QUADS,
                    true, 0.0f, 0.0f, 0.0f, false, false);
        } finally {
            System.setOut(original);
        }
        String line = captured.toString(StandardCharsets.UTF_8);
        assertTrue(line.contains("FACET_BLOCK_BATCH_TRACE"), line);
        assertTrue(line.contains("frame=987655"), line);
        assertTrue(line.contains("vertices=72"), line);
        assertTrue(line.contains("mode=QUADS(7)"), line);
        assertTrue(line.contains("retained=1"), line);
        assertTrue(line.contains("worldPass=0"), line);
        assertTrue(line.contains("mvT=(0.0,0.0,0.0)"), line);
        assertTrue(line.contains("matricesDirty=0"), line);
        assertTrue(line.contains(
                "stack=org.soutalab.facet.vulkan.BlockBatchTraceTest#"), line);
    }

    @Test void callerStackTrimsTheInstrumentPlumbing() {
        String stack = BlockBatchTrace.callerStack();
        assertTrue(stack.startsWith(
                "org.soutalab.facet.vulkan.BlockBatchTraceTest#callerStackTrimsTheInstrumentPlumbing"),
                stack);
        assertFalse(stack.contains("BlockBatchTrace#callerStack"), stack);
    }
}
