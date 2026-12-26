package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the emissive pairing answers after the pack-listing scan stopped
 * revalidating the suffix and cutting a stem substring per path: sheet
 * recognition, base derivation and pairing must rule exactly as before,
 * including the no-stem, directory-only stem, uppercase extension and
 * invalid-suffix cases.
 */
class EmissivePathCheckedContractTest {

    @Test
    void sheetRecognitionKeepsItsRulings() {
        assertTrue(EmissiveTextures.isEmissivePath("a/b/glowstone_e.png"));
        assertTrue(EmissiveTextures.isEmissivePath("a/b/glowstone_e.PNG"));
        assertTrue(EmissiveTextures.isEmissivePath("x_e.png"));
        assertFalse(EmissiveTextures.isEmissivePath("_e.png"));
        assertFalse(EmissiveTextures.isEmissivePath("a/_e.png"));
        assertFalse(EmissiveTextures.isEmissivePath("e.png"));
        assertFalse(EmissiveTextures.isEmissivePath(".png"));
        assertFalse(EmissiveTextures.isEmissivePath("a/b/glowstone.png"));
        assertFalse(EmissiveTextures.isEmissivePath("a/b/glowstone_E.png"));
        assertFalse(EmissiveTextures.isEmissivePath(null));
        assertFalse(EmissiveTextures.isEmissivePath("a_e.png", null));
        assertFalse(EmissiveTextures.isEmissivePath("a_e.png", ""));
        assertTrue(EmissiveTextures.isEmissivePath("a/b/glow-glow.png", "-glow"));
        assertFalse(EmissiveTextures.isEmissivePath("a/b/glow-glow.png", "-gloW"));
    }

    @Test
    void baseAndEmissiveDerivationKeepTheirRulings() {
        assertEquals("a/b/glowstone.png",
                EmissiveTextures.basePathFor("a/b/glowstone_e.png"));
        assertEquals("a/b/glowstone.PNG",
                EmissiveTextures.basePathFor("a/b/glowstone_e.PNG"));
        assertNull(EmissiveTextures.basePathFor("_e.png"));
        assertNull(EmissiveTextures.basePathFor(null));
        assertNull(EmissiveTextures.basePathFor("a_e.png", "bad suffix!"));
        assertEquals("a/b/glowstone_e.PNG",
                EmissiveTextures.emissivePathFor("a/b/glowstone.PNG"));
        assertNull(EmissiveTextures.emissivePathFor("a/b/glowstone_e.png"));
        assertNull(EmissiveTextures.emissivePathFor(null));
    }

    @Test
    void pairsScanKeepsItsRulings() {
        Map<String, String> pairs = EmissiveTextures.pairs(List.of(
                "a/glowstone.png", "a/glowstone_e.png",
                "a/orphan_e.png", "_e.png", "a/_e.png",
                "a/UP.PNG", "a/UP_e.PNG", "pack.mcmeta"));
        assertEquals(Map.of(
                "a/UP.PNG", "a/UP_e.PNG",
                "a/glowstone.png", "a/glowstone_e.png"), pairs);
        assertEquals(List.of("a/UP.PNG", "a/glowstone.png"),
                List.copyOf(pairs.keySet()));
        assertTrue(EmissiveTextures.pairs(List.of("a/x.png", "a/x_e.png"), "bad!").isEmpty());
    }
}
