package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The scan only builds a RejectedEntry or WarningEntry from a sky file
 * or world directory it found and a diagnostic naming why that entry
 * was not loaded, or which fallback was applied. The public records
 * froze a directly built null or blank path, reason or warning
 * unchecked instead, so the rejected-entries and parse-warnings lines
 * named no file, or no reason, and the pack author could not find the
 * broken sky entry.
 */
class SkyPackScannerRejectedWarningEntryFrozenEntryContractTest {

    @Test
    void refusesNullOrBlankRejectedPathByName() {
        IllegalArgumentException nullPath = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.RejectedEntry(null, "unreadable properties file"));
        assertTrue(nullPath.getMessage().contains("path"), nullPath.getMessage());
        IllegalArgumentException blankPath = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.RejectedEntry("  ", "unreadable properties file"));
        assertTrue(blankPath.getMessage().contains("path"), blankPath.getMessage());
    }

    @Test
    void refusesNullOrBlankRejectedReasonByName() {
        IllegalArgumentException nullReason = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.RejectedEntry(
                        "assets/minecraft/optifine/sky/world0/sky1.properties", null));
        assertTrue(nullReason.getMessage().contains("reason"), nullReason.getMessage());
        IllegalArgumentException blankReason = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.RejectedEntry(
                        "assets/minecraft/optifine/sky/world0/sky1.properties", ""));
        assertTrue(blankReason.getMessage().contains("reason"), blankReason.getMessage());
    }

    @Test
    void refusesNullOrBlankWarningPathByName() {
        IllegalArgumentException nullPath = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.WarningEntry(null, "unknown key 'x' ignored"));
        assertTrue(nullPath.getMessage().contains("path"), nullPath.getMessage());
        IllegalArgumentException blankPath = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.WarningEntry("  ", "unknown key 'x' ignored"));
        assertTrue(blankPath.getMessage().contains("path"), blankPath.getMessage());
    }

    @Test
    void refusesNullOrBlankWarningByName() {
        IllegalArgumentException nullWarning = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.WarningEntry(
                        "assets/minecraft/optifine/sky/world0/sky1.properties", null));
        assertTrue(nullWarning.getMessage().contains("warning"), nullWarning.getMessage());
        IllegalArgumentException blankWarning = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.WarningEntry(
                        "assets/minecraft/optifine/sky/world0/sky1.properties", ""));
        assertTrue(blankWarning.getMessage().contains("warning"), blankWarning.getMessage());
    }

    @Test
    void validEntriesStillFreeze() {
        SkyPackScanner.RejectedEntry rejected = new SkyPackScanner.RejectedEntry(
                "assets/minecraft/optifine/sky/world0/sky1.properties",
                "source texture not found: assets/minecraft/optifine/sky/world0/sky1.png");
        assertEquals("assets/minecraft/optifine/sky/world0/sky1.properties", rejected.path());
        assertEquals("source texture not found: assets/minecraft/optifine/sky/world0/sky1.png",
                rejected.reason());
        SkyPackScanner.WarningEntry warning = new SkyPackScanner.WarningEntry(
                "assets/minecraft/optifine/sky/world0/sky1.properties",
                "unknown key 'x' ignored");
        assertEquals("assets/minecraft/optifine/sky/world0/sky1.properties", warning.path());
        assertEquals("unknown key 'x' ignored", warning.warning());
    }
}
