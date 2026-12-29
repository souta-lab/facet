package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for the {@code skipAllRendering} honouring slice (#2744):
 * when the pack's directive suppresses the draw windows, the executor
 * settles each suppressed window's captured inputs as skipped under
 * {@link Lane2CaptureLedger.SkipReason#DISABLED_BY_DIRECTIVE} instead of
 * drawing them, so the frame's ledger conservation law still closes.
 *
 * <p>The consumption assertions execute the production path
 * ({@link PackLane2Windows} over a sealed {@link Lane2CaptureSession})
 * and judge by the ledger's counters. The one exception is the
 * enumeration assertion at the end: {@code SKIP_ALL_RENDERING_WINDOWS}
 * is itself the contract seat - the judgement's single enumeration of
 * the suppressed windows - so its content and order are pinned as a
 * shape, per the repository rule for shape contracts.
 */
class PackSkipAllRenderingConsumptionContractTest {

    /** One frame's main inputs: a sky, an opaque entity, a tail particle, a hand. */
    private static final class Frame {
        final Lane2CaptureSession session = new Lane2CaptureSession(1L);
        final long skyId;
        final long entityId;
        final long tailId;
        final long handId;

        Frame() {
            byte[] verts = new byte[]{1, 2, 3, 4};
            float[] modelView = new float[16];
            Lane2CaptureSession.Payload payload = new Lane2CaptureSession.Payload(
                    verts, 1, 7, modelView, null, 0L, 0L, 42,
                    PackVertexRepack.DrawConstants.NONE);
            skyId = session.capture(Lane2CaptureLedger.InputKind.SKY, false, true, 1, true,
                    Lane2CaptureLedger.SkySubStage.NONE, payload);
            entityId = session.capture(Lane2CaptureLedger.InputKind.ENTITY, false, true, 1, true,
                    Lane2CaptureLedger.SkySubStage.NONE, payload);
            tailId = session.capture(Lane2CaptureLedger.InputKind.PARTICLE, true, true, 1, true,
                    Lane2CaptureLedger.SkySubStage.NONE, payload);
            handId = session.capture(Lane2CaptureLedger.InputKind.HAND, false, true, 1, true,
                    Lane2CaptureLedger.SkySubStage.NONE, payload);
            session.ledger().seal();
        }

        Lane2CaptureLedger.Counters counters() {
            return session.ledger().counters();
        }

        long skippedByDirective() {
            return counters().skippedMain().getOrDefault(
                    Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE, 0L);
        }
    }

    @Test
    void opaqueHalfSettlesSkyAndEntitiesOnly() {
        Frame frame = new Frame();
        PackLane2Windows windows = new PackLane2Windows(frame.session);

        windows.consumeSkippedMainDraws(false);

        assertTrue(frame.session.ledger().consumedMain(frame.skyId), "sky settled");
        assertTrue(frame.session.ledger().consumedMain(frame.entityId), "entities settled");
        assertFalse(frame.session.ledger().consumedMain(frame.tailId), "tail is the other half's");
        assertFalse(frame.session.ledger().consumedMain(frame.handId), "hand is its own stage's");
        assertEquals(2L, frame.skippedByDirective());
        assertEquals(0L, frame.counters().drawnMain(), "nothing was drawn");
        assertEquals(2L, frame.counters().unconsumedMain(), "tail and hand remain");
        assertEquals(0L, frame.counters().duplicateConsume());
    }

    @Test
    void translucentHalfSettlesTailOnly() {
        Frame frame = new Frame();
        PackLane2Windows windows = new PackLane2Windows(frame.session);

        windows.consumeSkippedMainDraws(true);

        assertTrue(frame.session.ledger().consumedMain(frame.tailId), "tail settled");
        assertFalse(frame.session.ledger().consumedMain(frame.skyId));
        assertFalse(frame.session.ledger().consumedMain(frame.entityId));
        assertFalse(frame.session.ledger().consumedMain(frame.handId));
        assertEquals(1L, frame.skippedByDirective());
        assertEquals(3L, frame.counters().unconsumedMain());
        assertEquals(0L, frame.counters().duplicateConsume());
    }

    @Test
    void handConsumptionSettlesHandOnly() {
        Frame frame = new Frame();
        PackLane2Windows windows = new PackLane2Windows(frame.session);

        windows.consumeSkippedHandDraws();

        assertTrue(frame.session.ledger().consumedMain(frame.handId), "hand settled");
        assertFalse(frame.session.ledger().consumedMain(frame.skyId));
        assertFalse(frame.session.ledger().consumedMain(frame.entityId));
        assertFalse(frame.session.ledger().consumedMain(frame.tailId));
        assertEquals(1L, frame.skippedByDirective());
        assertEquals(0L, frame.counters().duplicateConsume());
    }

    @Test
    void fullSuppressionClosesTheFrameAccounting() {
        Frame frame = new Frame();
        PackLane2Windows windows = new PackLane2Windows(frame.session);

        windows.consumeSkippedMainDraws(false);
        windows.consumeSkippedMainDraws(true);
        windows.consumeSkippedHandDraws();

        assertEquals(4L, frame.skippedByDirective());
        assertEquals(0L, frame.counters().unconsumedMain(),
                "every main input is settled: the conservation law closes");
        assertEquals(0L, frame.counters().duplicateConsume());
        assertEquals(0L, frame.counters().unmatchedConsume());
    }

    @Test
    void repeatedConsumptionNeverDoubleCounts() {
        Frame frame = new Frame();
        PackLane2Windows windows = new PackLane2Windows(frame.session);

        windows.consumeSkippedMainDraws(false);
        windows.consumeSkippedMainDraws(false);
        windows.consumeSkippedHandDraws();
        windows.consumeSkippedHandDraws();

        assertEquals(3L, frame.skippedByDirective(),
                "the second call over a settled bucket adds nothing");
        assertEquals(0L, frame.counters().duplicateConsume(),
                "no input is consumed twice, so the duplicate counter stays at zero");
    }

    @Test
    void suppressedWindowsAreTheJudgedSetInFrameOrder() {
        assertEquals(
                List.of("sky", "terrain", "entities", "translucentTail", "hand"),
                PackFrameExecutor.SKIP_ALL_RENDERING_WINDOWS,
                "the executor's one enumeration seat names exactly the suppressed"
                        + " windows, in frame execution order");
    }
}
