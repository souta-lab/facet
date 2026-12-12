package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The C-03 arm census (facet-c03seat2-1213 section 3, stacked on q-facet-v040-1613),
 * driven through its production counters: the first main draw's fixed state is kept
 * per frame, the deferred depth clear's consumer and its order against the first
 * main draw are separated, opener-opened frames that never reached a submit are
 * counted once a later frame submits past them, and a present serving an image
 * other than the one the frame's draws recorded into counts as a mismatch - the
 * S1-S4 separation the decisive re-run leg reads from FACET_VERIFY.
 */
class Lane3ArmCensusTest {

    @BeforeEach
    void reset() {
        Lane3ArmCensus.resetForTest();
    }

    private static void draw(long frame, float[] ndc, long image) {
        Lane3ArmCensus.noteMainDraw(frame, true, 1, 0, 2, 0xF, true, 1, 2, 1, 2, ndc, image);
    }

    @Test
    void firstDrawStateAndNdcBoundsAreKeptPerFrame() {
        draw(7L, new float[] {-0.5f, -0.25f, 0.5f, 0.75f}, 0x1000L);
        draw(7L, new float[] {-1.5f, 0.0f, -1.1f, 0.1f}, 0x1000L);

        String summary = Lane3ArmCensus.summary();
        assertTrue(summary.contains("draws=2"), summary);
        assertTrue(summary.contains("depthTestDraws=2"), summary);
        assertTrue(summary.contains("ndcOutside=1"), summary);
        assertTrue(summary.contains("lastFrame{id=7"), summary);
        assertTrue(summary.contains("depthFunc=1"), summary);
        assertTrue(summary.contains("ndcGlsm=[-1.5,-0.25..0.5,0.75]"), summary);
    }

    @Test
    void deferredClearConsumerAndOrderAreSeparated() {
        Lane3ArmCensus.noteDeferredClearDeferred(9L);
        Lane3ArmCensus.noteDeferredClearConsumed(9L, "lane3");
        draw(9L, null, 0x1000L);
        Lane3ArmCensus.noteDeferredClearDeferred(10L);
        draw(10L, null, 0x1000L);
        Lane3ArmCensus.noteDeferredClearConsumed(10L, "lane2");

        String summary = Lane3ArmCensus.summary();
        assertTrue(summary.contains("clearDeferred=2"), summary);
        assertTrue(summary.contains("clearLane3=1"), summary);
        assertTrue(summary.contains("clearLane2=1"), summary);
        // Only frame 9's consumption landed before its first main draw.
        assertTrue(summary.contains("clearBeforeFirstMain=1"), summary);
        assertTrue(summary.contains("clearUnconsumedFrames=0"), summary);
    }

    @Test
    void unconsumedDeferredClearCountsPerFrame() {
        Lane3ArmCensus.noteDeferredClearDeferred(11L);
        draw(11L, null, 0x1000L);

        assertTrue(Lane3ArmCensus.summary().contains("clearUnconsumedFrames=1"));
    }

    @Test
    void openerFrameThatNeverSubmitsCountsOnceLaterFrameSubmits() {
        Lane3ArmCensus.noteOpenerOpened(12L);
        draw(12L, null, 0x1000L);
        Lane3ArmCensus.noteFrameSubmitted(13L);

        String summary = Lane3ArmCensus.summary();
        assertTrue(summary.contains("openerFrames=1"), summary);
        assertTrue(summary.contains("openerSubmitted=0"), summary);
        assertTrue(summary.contains("openerNotSubmitted=1"), summary);
    }

    @Test
    void presentImagePairingCountsMismatch() {
        draw(14L, null, 0x1000L);
        Lane3ArmCensus.noteFrameSubmitted(14L);
        Lane3ArmCensus.notePresent(14L, 0x2000L);
        draw(15L, null, 0x3000L);
        Lane3ArmCensus.notePresent(15L, 0x3000L);

        String summary = Lane3ArmCensus.summary();
        assertTrue(summary.contains("presentImageMismatch=1"), summary);
        assertTrue(summary.contains("framesPresented=2"), summary);
        assertTrue(summary.contains("framesSubmitted=1"), summary);
    }
}
