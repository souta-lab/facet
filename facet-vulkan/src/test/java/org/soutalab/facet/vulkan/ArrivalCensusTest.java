package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit contracts for R-360's arrival census: the signature band, the issuer
 * classification, and the frame ledger's accounting - both seats' totals, the
 * arrivals' format histogram, and the two independent print budgets (general
 * and band) whose suppression is counted rather than silent.
 */
class ArrivalCensusTest {

    @Test void gateIsOffByDefault() {
        assertFalse(ArrivalCensus.ENABLED, "the census must be off unless -Dfacet.debug.arrivalCensus is set");
    }

    @Test void bandIsTwoToThreeCubesOfVertices() {
        assertFalse(ArrivalCensus.inBand(0));
        assertFalse(ArrivalCensus.inBand(47));
        assertTrue(ArrivalCensus.inBand(48));
        assertTrue(ArrivalCensus.inBand(72));
        assertFalse(ArrivalCensus.inBand(73));
    }

    @Test void issuerNamesClassifyTheQueueFunnelCallers() {
        assertEquals("model", ArrivalCensus.issuerName("org.soutalab.facet.vulkan.ModelReplay"));
        assertEquals("compositor",
                ArrivalCensus.issuerName("org.soutalab.facet.vulkan.NativeFramebufferCompositor"));
        assertEquals("other", ArrivalCensus.issuerName("org.soutalab.facet.vulkan.Lane2ImmediateRecorder"));
        assertEquals("other", ArrivalCensus.issuerName("com.example.AnythingElse"));
    }

    @Test void modeNamesMirrorTheOtherTraces() {
        assertEquals("QUADS", ArrivalCensus.modeName(org.lwjgl.opengl.GL11.GL_QUADS));
        assertEquals("TRIANGLES", ArrivalCensus.modeName(org.lwjgl.opengl.GL11.GL_TRIANGLES));
        assertEquals("MODE_999", ArrivalCensus.modeName(999));
    }

    @Test void ledgerCountsBothSeatsAndTheFormatHistogram() {
        ArrivalCensus.FrameLedger ledger = new ArrivalCensus.FrameLedger();
        assertNull(ledger.roll(7L), "the first frame has no predecessor to summarise");
        ledger.noteArrival(3, true);
        ledger.noteArrival(3, false);
        ledger.noteArrival(2, false);
        ledger.noteQueue(true);
        ledger.noteQueue(false);
        assertEquals(3, ledger.arrivals());
        assertEquals(1, ledger.bandArrivals());
        assertEquals(2, ledger.queues());
        assertEquals(1, ledger.bandQueues());
        assertEquals("2:1,3:2", ledger.formatHistogram());
        String summary = ledger.roll(8L);
        assertTrue(summary.contains("FACET_ARRIVAL_CENSUS_FRAME frame=7"), summary);
        assertTrue(summary.contains("arrivals=3"), summary);
        assertTrue(summary.contains("bandArrivals=1"), summary);
        assertTrue(summary.contains("queues=2"), summary);
        assertTrue(summary.contains("bandQueues=1"), summary);
        assertTrue(summary.contains("fmtArrivals=2:1,3:2"), summary);
    }

    @Test void ledgerQuietFrameProducesNoSummary() {
        ArrivalCensus.FrameLedger ledger = new ArrivalCensus.FrameLedger();
        assertNull(ledger.roll(1L));
        assertNull(ledger.roll(2L), "a frame with no traffic must not summarise");
    }

    @Test void ledgerIgnoresOutOfRangeFormatsInTheHistogram() {
        ArrivalCensus.FrameLedger ledger = new ArrivalCensus.FrameLedger();
        ledger.roll(1L);
        ledger.noteArrival(-1, false);
        ledger.noteArrival(999, false);
        assertEquals(2, ledger.arrivals());
        assertEquals("none", ledger.formatHistogram());
    }

    @Test void generalBudgetCapsAndCountsSuppression() {
        ArrivalCensus.FrameLedger ledger = new ArrivalCensus.FrameLedger();
        ledger.roll(1L);
        int admitted = 0;
        for (int i = 0; i < ArrivalCensus.MAX_PER_FRAME + 5; i++) {
            ledger.noteArrival(2, false);
            if (ledger.admit(false)) {
                admitted++;
            }
        }
        assertEquals(ArrivalCensus.MAX_PER_FRAME, admitted);
        String summary = ledger.roll(2L);
        assertTrue(summary.contains("suppressed=5"), summary);
        assertTrue(summary.contains("bandSuppressed=0"), summary);
    }

    @Test void bandBudgetIsIndependentOfTheGeneralBudget() {
        ArrivalCensus.FrameLedger ledger = new ArrivalCensus.FrameLedger();
        ledger.roll(1L);
        for (int i = 0; i < ArrivalCensus.MAX_PER_FRAME; i++) {
            ledger.noteArrival(2, false);
            assertTrue(ledger.admit(false), "general line " + i + " must print");
        }
        assertFalse(ledger.admit(false), "the general budget is spent");
        for (int i = 0; i < ArrivalCensus.MAX_PER_FRAME; i++) {
            ledger.noteQueue(true);
            assertTrue(ledger.admit(true), "band line " + i + " must still print on its own budget");
        }
        assertFalse(ledger.admit(true), "the band budget is spent too");
        String summary = ledger.roll(2L);
        assertTrue(summary.contains("bandPrinted=" + ArrivalCensus.MAX_PER_FRAME), summary);
        assertTrue(summary.contains("bandSuppressed=1"), summary);
    }
}
