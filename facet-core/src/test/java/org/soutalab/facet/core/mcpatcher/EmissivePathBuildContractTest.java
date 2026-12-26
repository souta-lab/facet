package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Pins the emissive/base path derivation answers after both paths
 * stopped cutting stem and extension substrings just to concatenate
 * them back together: the derived path must rule exactly as before,
 * including the author's extension spelling, custom suffixes, and
 * the no-stem / directory-only-stem refusals.
 */
class EmissivePathBuildContractTest {

    @Test
    void emissiveDerivationKeepsItsRulings() {
        assertEquals("a/b/glowstone_e.png",
                EmissiveTextures.emissivePathFor("a/b/glowstone.png"));
        assertEquals("a/b/glowstone_e.PNG",
                EmissiveTextures.emissivePathFor("a/b/glowstone.PNG"));
        assertEquals("a/b/glowstone_e.PnG",
                EmissiveTextures.emissivePathFor("a/b/glowstone.PnG"));
        assertEquals("x_e.png", EmissiveTextures.emissivePathFor("x.png"));
        assertEquals(".png_e.png", EmissiveTextures.emissivePathFor(".png.png"));
        assertEquals("a/b/glow-glow.png",
                EmissiveTextures.emissivePathFor("a/b/glow.png", "-glow"));
        assertNull(EmissiveTextures.emissivePathFor("a/b/glowstone_e.png"));
        assertNull(EmissiveTextures.emissivePathFor("a/b/glowstone.jpg"));
        assertNull(EmissiveTextures.emissivePathFor("a/b/glowstone"));
        assertNull(EmissiveTextures.emissivePathFor(null));
        assertNull(EmissiveTextures.emissivePathFor("a.png", "bad suffix!"));
        assertNull(EmissiveTextures.emissivePathFor("a.png", null));
    }

    @Test
    void baseDerivationKeepsItsRulings() {
        assertEquals("a/b/glowstone.png",
                EmissiveTextures.basePathFor("a/b/glowstone_e.png"));
        assertEquals("a/b/glowstone.PNG",
                EmissiveTextures.basePathFor("a/b/glowstone_e.PNG"));
        assertEquals("x.png", EmissiveTextures.basePathFor("x_e.png"));
        assertEquals("a/b/glow.png",
                EmissiveTextures.basePathFor("a/b/glow-glow.png", "-glow"));
        assertNull(EmissiveTextures.basePathFor("_e.png"));
        assertNull(EmissiveTextures.basePathFor("a/_e.png"));
        assertNull(EmissiveTextures.basePathFor("a/b/glowstone.png"));
        assertNull(EmissiveTextures.basePathFor("a/b/glowstone_E.png"));
        assertNull(EmissiveTextures.basePathFor(null));
        assertNull(EmissiveTextures.basePathFor("a_e.png", "bad suffix!"));
    }

    @Test
    void roundTripAndPairsKeepTheirRulings() {
        String base = "textures/blocks/glowstone.PNG";
        assertEquals(base,
                EmissiveTextures.basePathFor(EmissiveTextures.emissivePathFor(base)));
        Map<String, String> pairs = EmissiveTextures.pairs(List.of(
                "a/glowstone.png", "a/glowstone_e.png",
                "a/orphan_e.png", "_e.png", "a/_e.png",
                "a/UP.PNG", "a/UP_e.PNG", "pack.mcmeta"));
        assertEquals(Map.of(
                "a/UP.PNG", "a/UP_e.PNG",
                "a/glowstone.png", "a/glowstone_e.png"), pairs);
    }
}
