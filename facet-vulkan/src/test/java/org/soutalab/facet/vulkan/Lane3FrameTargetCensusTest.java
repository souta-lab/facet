package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The C-03 target census (q-facet-v040-1613), driven through its production
 * counters: draws are tallied by the target they record into, a mid-frame main
 * colour-image change counts as a switch, capture-held main draws are counted
 * apart, and a present serving a frame target other than the one the main draws
 * recorded into counts as a composition mismatch - the exact separation the
 * decisive C-03 leg needs from the FACET_VERIFY line.
 */
class Lane3FrameTargetCensusTest {

    @BeforeEach
    void reset() {
        Lane3FrameTargetCensus.resetForTest();
    }

    @Test
    void drawsAreTalliedByTargetKind() {
        Lane3FrameTargetCensus.noteDraw(true, 0x1000L);
        Lane3FrameTargetCensus.noteDraw(true, 0x1000L);
        Lane3FrameTargetCensus.noteDraw(false, 0L);

        assertEquals(2, Lane3FrameTargetCensus.mainDraws());
        assertEquals(1, Lane3FrameTargetCensus.sideDraws());
        assertTrue(Lane3FrameTargetCensus.summary().contains("lastMainColor=0x1000"));
        assertTrue(Lane3FrameTargetCensus.summary().contains("mainColorSwitches=0"));
    }

    @Test
    void mainColourImageChangeBetweenDrawsCountsAsSwitch() {
        Lane3FrameTargetCensus.noteDraw(true, 0x1000L);
        Lane3FrameTargetCensus.noteDraw(true, 0x2000L);

        assertTrue(Lane3FrameTargetCensus.summary().contains("mainColorSwitches=1"));
        assertTrue(Lane3FrameTargetCensus.summary().contains("lastMainColor=0x2000"));
    }

    @Test
    void unreadableMainImageIsCountedNotInvented() {
        Lane3FrameTargetCensus.noteDraw(true, 0L);

        assertEquals(1, Lane3FrameTargetCensus.mainDraws());
        assertTrue(Lane3FrameTargetCensus.summary().contains("mainUnknown=1"));
        assertTrue(Lane3FrameTargetCensus.summary().contains("lastMainColor=0x0"));
    }

    @Test
    void heldMainDrawsAreCountedApart() {
        Lane3FrameTargetCensus.noteHeldMainDraw();

        assertEquals(1, Lane3FrameTargetCensus.heldMainDraws());
        assertTrue(Lane3FrameTargetCensus.summary().contains("heldMain=1"));
    }

    @Test
    void presentServingTheDrawTargetIsNotAMismatch() {
        Lane3FrameTargetCensus.noteDraw(true, 0x1000L);
        Lane3FrameTargetCensus.notePresent(0x1000L, false, 0x1000L);

        assertEquals(1, Lane3FrameTargetCensus.presents());
        assertEquals(0, Lane3FrameTargetCensus.presentVsDrawTargetMismatch());
        assertTrue(Lane3FrameTargetCensus.summary().contains("composed=1"));
    }

    @Test
    void presentServingAnotherTargetCountsAsMismatch() {
        Lane3FrameTargetCensus.noteDraw(true, 0x1000L);
        Lane3FrameTargetCensus.notePresent(0x2000L, false, 0x2000L);

        assertEquals(1, Lane3FrameTargetCensus.presentVsDrawTargetMismatch());
    }

    @Test
    void borrowedPresentIsCountedOnItsOwnPath() {
        Lane3FrameTargetCensus.noteDraw(true, 0x1000L);
        Lane3FrameTargetCensus.notePresent(0x9000L, true, 0x1000L);

        assertTrue(Lane3FrameTargetCensus.summary().contains("borrowed=1"));
        assertEquals(0, Lane3FrameTargetCensus.presentVsDrawTargetMismatch());
    }

    @Test
    void guiFrameRecordingOpensAnyIsZeroWithoutACoordinator() {
        // No coordinator exists in the test JVM: the readout PR #1593 was missing
        // must answer zero rather than throw, so the FACET_VERIFY line always prints.
        assertEquals(0L, FrameCoordinator.guiFrameRecordingOpensAny());
    }
}
