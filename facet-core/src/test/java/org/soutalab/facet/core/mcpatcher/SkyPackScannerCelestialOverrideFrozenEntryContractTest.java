package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * tryLoadCelestial only builds a CelestialOverride from a properties
 * file it found and a source texture it resolved and verified exists,
 * rejecting a blank source in the scan's rejected table. The public
 * record froze a directly built null or blank path unchecked instead,
 * leaving the install-time conversion no texture to convert, so the
 * override silently never replaced the vanilla sun/moon bind.
 */
class SkyPackScannerCelestialOverrideFrozenEntryContractTest {

    @Test
    void refusesNullOrBlankPropertiesPathByName() {
        IllegalArgumentException nullPath = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.CelestialOverride(0, null, "sun.png"));
        assertTrue(nullPath.getMessage().contains("propertiesPath"), nullPath.getMessage());
        IllegalArgumentException blankPath = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.CelestialOverride(0, "  ", "sun.png"));
        assertTrue(blankPath.getMessage().contains("propertiesPath"), blankPath.getMessage());
    }

    @Test
    void refusesNullOrBlankSourceTextureByName() {
        IllegalArgumentException nullTexture = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.CelestialOverride(-1, "sun.properties", null));
        assertTrue(nullTexture.getMessage().contains("sourceTexture"), nullTexture.getMessage());
        IllegalArgumentException blankTexture = assertThrows(IllegalArgumentException.class,
                () -> new SkyPackScanner.CelestialOverride(-1, "sun.properties", ""));
        assertTrue(blankTexture.getMessage().contains("sourceTexture"), blankTexture.getMessage());
    }

    @Test
    void validOverrideStillFreezes() {
        SkyPackScanner.CelestialOverride override = new SkyPackScanner.CelestialOverride(
                -1, "assets/minecraft/optifine/sky/world-1/sun.properties",
                "assets/minecraft/optifine/sky/world-1/sun.png");
        assertEquals(-1, override.dimension());
        assertEquals("assets/minecraft/optifine/sky/world-1/sun.properties",
                override.propertiesPath());
        assertEquals("assets/minecraft/optifine/sky/world-1/sun.png", override.sourceTexture());
    }
}
