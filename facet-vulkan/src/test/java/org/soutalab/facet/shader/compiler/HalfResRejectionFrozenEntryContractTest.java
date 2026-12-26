/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link HalfResCompositePlanner.Rejection} is the readout behind the
 * {@code FACET_HALFRES_REJECT} log line: it must name the pass that was
 * not selected for half-res execution and why. The planner only builds
 * one from a candidate pass's own name and a named reason, so a null or
 * blank half is a bad entry and must fail where it freezes instead of
 * logging a rejection that names no pass or no reason.
 */
class HalfResRejectionFrozenEntryContractTest {

    @Test
    void nullOrBlankPassNameIsRefusedByName() {
        IllegalArgumentException nullName = assertThrows(IllegalArgumentException.class,
                () -> new HalfResCompositePlanner.Rejection(null, "no-program"));
        assertTrue(nullName.getMessage().contains("passName"), nullName.getMessage());
        IllegalArgumentException blankName = assertThrows(IllegalArgumentException.class,
                () -> new HalfResCompositePlanner.Rejection("  ", "no-program"));
        assertTrue(blankName.getMessage().contains("passName"), blankName.getMessage());
    }

    @Test
    void nullOrBlankReasonIsRefusedByName() {
        IllegalArgumentException nullReason = assertThrows(IllegalArgumentException.class,
                () -> new HalfResCompositePlanner.Rejection("composite1", null));
        assertTrue(nullReason.getMessage().contains("reason"), nullReason.getMessage());
        IllegalArgumentException blankReason = assertThrows(IllegalArgumentException.class,
                () -> new HalfResCompositePlanner.Rejection("composite1", " "));
        assertTrue(blankReason.getMessage().contains("reason"), blankReason.getMessage());
    }

    @Test
    void namedRejectionStillFreezes() {
        HalfResCompositePlanner.Rejection rejection =
                new HalfResCompositePlanner.Rejection("composite1", "writes-colortex0,tier2-no-depth-read");
        assertEquals("composite1", rejection.passName());
        assertEquals("writes-colortex0,tier2-no-depth-read", rejection.reason());
    }
}
