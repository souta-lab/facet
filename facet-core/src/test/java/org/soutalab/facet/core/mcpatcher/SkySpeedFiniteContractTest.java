package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Non-finite custom-sky {@code speed} is garbled in both profiles:
 * {@code Float.parseFloat} accepts {@code NaN}/{@code Infinity} forms, and a
 * NaN MCPatcher speed silently produced a NaN rotation instead of rejecting
 * the layer the way the G5 profile (and axis/transition parsing) already do.
 * Negative MCPatcher speed stays legal (reverse rotation); G5 keeps
 * rejecting it.
 */
class SkySpeedFiniteContractTest {

    private static final String G5_PATH = "assets/minecraft/optifine/sky/world0/sky1.properties";
    private static final String MC_PATH = "assets/minecraft/mcpatcher/sky/world0/sky1.properties";
    private static final String G5_BASE = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";

    private static SkyLayer.ParseResult parseMc(String speed) {
        return SkyLayer.parse(McPatcherProperties.parse("fade=false\nspeed=" + speed + "\n"),
                MC_PATH, SkyLayer.Profile.MCPATCHER);
    }

    @Test
    void mcpatcherNonFiniteSpeedRejectsTheLayer() {
        for (String speed : new String[] {"NaN", "Infinity", "-Infinity"}) {
            SkyLayer.ParseResult result = parseMc(speed);
            assertFalse(result.isValid(), "speed=" + speed + " must reject");
            assertTrue(result.rejectionReason().contains("invalid speed"),
                    result.rejectionReason());
        }
    }

    @Test
    void mcpatcherFiniteSpeedsStayValidIncludingNegative() {
        assertEquals(1.5f, parseMc("1.5").layer().speed());
        assertEquals(-0.5f, parseMc("-0.5").layer().speed());
        assertEquals(0.0f, parseMc("0").layer().speed());
    }

    @Test
    void g5NonFiniteAndNegativeSpeedStillReject() {
        for (String speed : new String[] {"NaN", "Infinity", "-0.5"}) {
            assertFalse(SkyLayer.parse(McPatcherProperties.parse(G5_BASE + "speed=" + speed + "\n"),
                    G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid(), "speed=" + speed);
        }
        assertTrue(SkyLayer.parse(McPatcherProperties.parse(G5_BASE + "speed=1.5\n"),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5).isValid());
    }
}
