package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code rotate=}/{@code fade=} used to read through
 * {@code McPatcherProperties.getBoolean(key, true)}, which returns the
 * fallback for every unrecognised spelling with no diagnostic:
 * {@code rotate=banana} applied as {@code true} unnamed, and
 * {@code rotate=0}/{@code fade=0} also applied as {@code true} because
 * the numeric spellings were not in the grammar at all. Both keys now
 * parse {@code true}/{@code 1}/{@code on}/{@code yes} and
 * {@code false}/{@code 0}/{@code off}/{@code no}; a garbled value
 * warns once per layer naming key and value and uses the default
 * {@code true}, mirroring {@code axis=}/{@code transition=}.
 */
class SkyBooleanWarnContractTest {

    private static final String MC_PATH = "assets/minecraft/mcpatcher/sky/world0/sky1.properties";
    private static final String G5_PATH = "assets/minecraft/optifine/sky/world0/sky1.properties";
    private static final String G5_BASE = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";
    private static final String MC_TIMES = "startFadeIn=18:00\nendFadeIn=19:00\nendFadeOut=5:00\n";

    private static SkyLayer.ParseResult mc(String text) {
        return SkyLayer.parse(McPatcherProperties.parse(text), MC_PATH, SkyLayer.Profile.MCPATCHER);
    }

    private static SkyLayer.ParseResult g5(String extra) {
        return SkyLayer.parse(McPatcherProperties.parse(G5_BASE + extra),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
    }

    @Test
    void garbledRotateWarnsAndDefaultsTrueInBothProfiles() {
        SkyLayer.ParseResult mc = mc("fade=false\nrotate=banana\n");
        assertTrue(mc.isValid(), String.valueOf(mc.rejectionReason()));
        assertTrue(mc.layer().rotate());
        assertEquals(1, mc.warnings().size(), mc.warnings().toString());
        assertTrue(mc.warnings().get(0).contains("rotate")
                && mc.warnings().get(0).contains("banana"), mc.warnings().toString());

        SkyLayer.ParseResult g5 = g5("rotate=banana\n");
        assertTrue(g5.isValid(), String.valueOf(g5.rejectionReason()));
        assertTrue(g5.layer().rotate());
        assertEquals(1, g5.warnings().size(), g5.warnings().toString());
        assertTrue(g5.warnings().get(0).contains("rotate")
                && g5.warnings().get(0).contains("banana"), g5.warnings().toString());
    }

    @Test
    void garbledFadeWarnsAndDefaultsTrue() {
        SkyLayer.ParseResult result = mc(MC_TIMES + "fade=banana\n");
        assertTrue(result.isValid(), String.valueOf(result.rejectionReason()));
        assertTrue(result.layer().fade());
        assertEquals(1, result.warnings().size(), result.warnings().toString());
        assertTrue(result.warnings().get(0).contains("fade")
                && result.warnings().get(0).contains("banana"), result.warnings().toString());
    }

    @Test
    void garbledFadeWithoutTimesNamesFadeNotJustMissingTimes() {
        SkyLayer.ParseResult result = mc("fade=banana\n");
        assertFalse(result.isValid());
        assertEquals(1, result.warnings().size(), result.warnings().toString());
        assertTrue(result.warnings().get(0).contains("fade")
                && result.warnings().get(0).contains("banana"), result.warnings().toString());
    }

    @Test
    void numericSpellingsMeanWhatTheySay() {
        SkyLayer.ParseResult rotateOff = mc("fade=false\nrotate=0\n");
        assertTrue(rotateOff.isValid(), String.valueOf(rotateOff.rejectionReason()));
        assertFalse(rotateOff.layer().rotate());
        assertTrue(rotateOff.warnings().isEmpty(), rotateOff.warnings().toString());

        SkyLayer.ParseResult rotateOn = g5("rotate=1\n");
        assertTrue(rotateOn.isValid(), String.valueOf(rotateOn.rejectionReason()));
        assertTrue(rotateOn.layer().rotate());
        assertTrue(rotateOn.warnings().isEmpty(), rotateOn.warnings().toString());

        // fade=0 needs no fade times: the layer is always on.
        SkyLayer.ParseResult fadeOff = mc("fade=0\n");
        assertTrue(fadeOff.isValid(), String.valueOf(fadeOff.rejectionReason()));
        assertFalse(fadeOff.layer().fade());
        assertTrue(fadeOff.warnings().isEmpty(), fadeOff.warnings().toString());

        SkyLayer.ParseResult fadeOn = mc(MC_TIMES + "fade=1\n");
        assertTrue(fadeOn.isValid(), String.valueOf(fadeOn.rejectionReason()));
        assertTrue(fadeOn.layer().fade());
        assertTrue(fadeOn.warnings().isEmpty(), fadeOn.warnings().toString());
    }

    @Test
    void wordSpellingsStayAcceptedWarningFree() {
        for (String on : new String[] {"true", "TRUE", "on", "yes", " On "}) {
            SkyLayer.ParseResult result = mc("fade=false\nrotate=" + on + "\n");
            assertTrue(result.isValid(), on);
            assertTrue(result.layer().rotate(), on);
            assertTrue(result.warnings().isEmpty(), on + " -> " + result.warnings());
        }
        for (String off : new String[] {"false", "FALSE", "off", "no", " Off "}) {
            SkyLayer.ParseResult result = mc("fade=" + off + "\nrotate=" + off + "\n");
            assertTrue(result.isValid(), off + " " + result.rejectionReason());
            assertFalse(result.layer().fade(), off);
            assertFalse(result.layer().rotate(), off);
            assertTrue(result.warnings().isEmpty(), off + " -> " + result.warnings());
        }
    }

    @Test
    void absentAndBlankStaySilentDefault() {
        SkyLayer.ParseResult absent = mc(MC_TIMES);
        assertTrue(absent.isValid(), String.valueOf(absent.rejectionReason()));
        assertTrue(absent.layer().rotate());
        assertTrue(absent.layer().fade());
        assertTrue(absent.warnings().isEmpty(), absent.warnings().toString());

        SkyLayer.ParseResult blank = mc(MC_TIMES + "rotate=\nfade=\n");
        assertTrue(blank.isValid(), String.valueOf(blank.rejectionReason()));
        assertTrue(blank.layer().rotate());
        assertTrue(blank.layer().fade());
        assertTrue(blank.warnings().isEmpty(), blank.warnings().toString());
    }

    @Test
    void g5FadeKeepsOnlyInapplicableWarning() {
        SkyLayer.ParseResult result = g5("fade=banana\n");
        assertTrue(result.isValid(), String.valueOf(result.rejectionReason()));
        assertTrue(result.layer().fade(), "G5 fade stays hardcoded true");
        assertEquals(1, result.warnings().size(), result.warnings().toString());
        assertTrue(result.warnings().get(0).contains("inapplicable"),
                result.warnings().toString());
    }
}
