package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The clip control ledger's contract (GL45 advertising disposition, 2026-11-30): GL's defaults
 * until a caller sets them; the values the converter can honour are recorded and read back;
 * a value it cannot honour (GL_UPPER_LEFT, against the house row order) and undefined enum
 * values are counted refusals that leave the state in force untouched - never silent no-ops.
 */
class ClipControlStateTest {

    @AfterEach
    void reset() {
        ClipControlState.current().resetForTest();
    }

    @Test
    void defaultsAreGlsDefaults() {
        ClipControlState state = ClipControlState.current();
        assertEquals(ClipControlState.LOWER_LEFT, state.origin());
        assertEquals(ClipControlState.NEGATIVE_ONE_TO_ONE, state.depthMode());
        assertEquals(0, state.acceptedCount());
        assertEquals(0, state.refusedCount());
    }

    @Test
    void lowerLeftAndZeroToOneAreAcceptedAndReadBack() {
        // fp2's reversed-Z request shape, measured from its ReversedZ class.
        ClipControlState state = ClipControlState.current();
        assertTrue(state.clipControl(ClipControlState.LOWER_LEFT, ClipControlState.ZERO_TO_ONE));
        assertEquals(ClipControlState.LOWER_LEFT, state.origin());
        assertEquals(ClipControlState.ZERO_TO_ONE, state.depthMode());
        assertEquals(1, state.acceptedCount());

        // And its restore shape on disable.
        assertTrue(state.clipControl(ClipControlState.LOWER_LEFT, ClipControlState.NEGATIVE_ONE_TO_ONE));
        assertEquals(ClipControlState.NEGATIVE_ONE_TO_ONE, state.depthMode());
        assertEquals(2, state.acceptedCount());
        assertEquals(0, state.refusedCount());
    }

    @Test
    void upperLeftIsARefusedCountedCallThatChangesNothing() {
        ClipControlState state = ClipControlState.current();
        assertTrue(state.clipControl(ClipControlState.LOWER_LEFT, ClipControlState.ZERO_TO_ONE));
        assertFalse(state.clipControl(ClipControlState.UPPER_LEFT, ClipControlState.NEGATIVE_ONE_TO_ONE));
        assertEquals(ClipControlState.LOWER_LEFT, state.origin());
        assertEquals(ClipControlState.ZERO_TO_ONE, state.depthMode());
        assertEquals(1, state.refusedCount());
    }

    @Test
    void undefinedEnumValuesAreRefused() {
        ClipControlState state = ClipControlState.current();
        assertFalse(state.clipControl(0x1234, ClipControlState.ZERO_TO_ONE));
        assertFalse(state.clipControl(ClipControlState.LOWER_LEFT, 0x1234));
        assertEquals(2, state.refusedCount());
        assertEquals(ClipControlState.LOWER_LEFT, state.origin());
        assertEquals(ClipControlState.NEGATIVE_ONE_TO_ONE, state.depthMode());
    }

    @Test
    void repeatedRefusalsWarnOncePerKindButCountEveryCall() {
        ClipControlState state = ClipControlState.current();
        for (int i = 0; i < 5; i++) {
            assertFalse(state.clipControl(ClipControlState.UPPER_LEFT, ClipControlState.ZERO_TO_ONE));
        }
        assertEquals(5, state.refusedCount(), "every refused call is still counted");
        assertTrue(state.clipControlSummary().contains("clipControlRefusalWarnings=1"),
                state.clipControlSummary());
        assertEquals(ClipControlState.LOWER_LEFT, state.origin());
        assertEquals(ClipControlState.NEGATIVE_ONE_TO_ONE, state.depthMode());

        // A different refusal kind still gets its own first warning, even with a
        // different unknown value each time (the kind is bounded, the value is not).
        assertFalse(state.clipControl(0x1234, ClipControlState.ZERO_TO_ONE));
        assertFalse(state.clipControl(0x5678, ClipControlState.ZERO_TO_ONE));
        assertFalse(state.clipControl(ClipControlState.LOWER_LEFT, 0x1234));
        assertFalse(state.clipControl(ClipControlState.LOWER_LEFT, 0x5678));
        assertEquals(9, state.refusedCount());
        assertTrue(state.clipControlSummary().contains("clipControlRefusalWarnings=3"),
                state.clipControlSummary());

        // Accepted neighbours are unaffected by the warned kinds.
        assertTrue(state.clipControl(ClipControlState.LOWER_LEFT, ClipControlState.ZERO_TO_ONE));
        assertEquals(1, state.acceptedCount());
        assertEquals(ClipControlState.ZERO_TO_ONE, state.depthMode());
    }

    @Test
    void summaryCarriesTheStateAndTheCounts() {
        ClipControlState state = ClipControlState.current();
        state.clipControl(ClipControlState.LOWER_LEFT, ClipControlState.ZERO_TO_ONE);
        String summary = state.clipControlSummary();
        assertTrue(summary.contains("clipDepthMode=0x935f"), summary);
        assertTrue(summary.contains("clipControlAccepted=1"), summary);
        assertTrue(summary.contains("clipControlRefused=0"), summary);
    }
}
