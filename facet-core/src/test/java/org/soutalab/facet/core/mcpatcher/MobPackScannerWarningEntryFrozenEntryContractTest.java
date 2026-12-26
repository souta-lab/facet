package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scan only builds a WarningEntry from a rule file it found and a
 * MobRuleList diagnostic naming why that entry failed closed. The
 * public record froze a directly built null or blank path or warning
 * unchecked instead, so the one-warning-per-entry WARN line named no
 * file, or no reason, and the pack author could not find the broken
 * rule.
 */
class MobPackScannerWarningEntryFrozenEntryContractTest {

    @Test
    void refusesNullOrBlankPathByName() {
        IllegalArgumentException nullPath = assertThrows(IllegalArgumentException.class,
                () -> new MobPackScanner.WarningEntry(null, "bad skins"));
        assertTrue(nullPath.getMessage().contains("path"), nullPath.getMessage());
        IllegalArgumentException blankPath = assertThrows(IllegalArgumentException.class,
                () -> new MobPackScanner.WarningEntry("  ", "bad skins"));
        assertTrue(blankPath.getMessage().contains("path"), blankPath.getMessage());
    }

    @Test
    void refusesNullOrBlankWarningByName() {
        IllegalArgumentException nullWarning = assertThrows(IllegalArgumentException.class,
                () -> new MobPackScanner.WarningEntry(
                        "assets/minecraft/optifine/mob/aaa.properties", null));
        assertTrue(nullWarning.getMessage().contains("warning"), nullWarning.getMessage());
        IllegalArgumentException blankWarning = assertThrows(IllegalArgumentException.class,
                () -> new MobPackScanner.WarningEntry(
                        "assets/minecraft/optifine/mob/aaa.properties", ""));
        assertTrue(blankWarning.getMessage().contains("warning"), blankWarning.getMessage());
    }

    @Test
    void validWarningStillFreezes() {
        MobPackScanner.WarningEntry entry = new MobPackScanner.WarningEntry(
                "assets/minecraft/optifine/mob/aaa.properties",
                "entry .1 never matches: bad skins");
        assertEquals("assets/minecraft/optifine/mob/aaa.properties", entry.path());
        assertEquals("entry .1 never matches: bad skins", entry.warning());
    }
}
