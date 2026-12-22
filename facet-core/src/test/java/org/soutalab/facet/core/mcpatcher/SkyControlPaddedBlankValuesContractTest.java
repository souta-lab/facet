package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * SkyLayer value trims already strip ASCII whitespace only, but its
 * blank gates used {@code String.isBlank} (Unicode whitespace plus
 * FS-GS-RS-US) and {@code normalizeBiomeName} dropped
 * {@code Character.isWhitespace} anywhere, so a value that is only
 * an escaped control/em-space pad read as absent and took the
 * default/no-condition path, and {@code extreme<em-space>hills}
 * canonicalised to {@code extremehills}. Only ASCII whitespace is
 * blank/dropped now; a control-only value is present garbage and
 * warns/rejects through the existing handling.
 */
class SkyControlPaddedBlankValuesContractTest {

    private static final String G5_PATH = "assets/minecraft/optifine/sky/world0/sky1.properties";
    private static final String BASE = "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";

    private static SkyLayer.ParseResult parse(String extra) {
        return SkyLayer.parse(McPatcherProperties.parse(BASE + extra),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
    }

    @Test
    void controlOnlyValuesDoNotReadAsAbsent() {
        SkyLayer.ParseResult source = parse("source=\\u001c\n");
        assertTrue(source.isValid());
        assertFalse(source.layer().source().endsWith("sky1.png"),
                "FS-only source does not resolve to the sibling .png");

        SkyLayer.ParseResult blend = parse("blend=\\u001c\n");
        assertTrue(blend.isValid());
        assertEquals(SkyLayer.BlendMode.ADD, blend.layer().blend().mode());
        assertFalse(blend.warnings().isEmpty(),
                "FS-only blend warns as unknown instead of silently defaulting");

        assertFalse(parse("startFadeOut=\\u001c\n").isValid(),
                "FS-only startFadeOut rejects instead of reading as absent");
        assertFalse(parse("daysLoop=\\u001c\n").isValid(),
                "FS-only daysLoop rejects instead of reading as absent");

        SkyLayer.ParseResult weather = parse("weather=\\u001c\n");
        assertFalse(weather.isValid());
        assertFalse(weather.warnings().isEmpty(),
                "FS-only weather names the invalid token");
    }

    @Test
    void unicodePaddedBiomeDoesNotCanonicalise() {
        assertFalse(parse("biomes=extreme\\u2003hills\n").isValid(),
                "em-space inside a biome name is an invalid token, not extremehills");
        assertFalse(parse("biomes=\\u001cextreme_hills\n").isValid(),
                "FS-padded biome name is an invalid token");

        SkyLayer.ParseResult rotate = parse("rotate=\u2003\n");
        assertTrue(rotate.isValid());
        assertTrue(rotate.layer().rotate());
        assertFalse(rotate.warnings().isEmpty(),
                "em-space-only rotate warns instead of silently defaulting");
    }

    @Test
    void canonicalAndAsciiBlankUnchanged() {
        SkyLayer.ParseResult plain = parse(
                "source=sky1.png\nweather=rain\nbiomes=extreme_hills\n"
                        + "heights=0-64\nblend=alpha\nrotate=false\nspeed=2.0\n");
        assertTrue(plain.isValid(), String.valueOf(plain.rejectionReason()));
        assertEquals(java.util.Set.of(SkyLayer.Weather.RAIN), plain.layer().weather());
        assertEquals(java.util.Set.of("extremehills"), plain.layer().biomes());
        assertEquals(SkyLayer.BlendMode.ALPHA, plain.layer().blend().mode());
        assertFalse(plain.layer().rotate());

        SkyLayer.ParseResult blank = parse("source= \nblend=\u000b\nrotate=\t\n");
        assertTrue(blank.isValid(), String.valueOf(blank.rejectionReason()));
        assertTrue(blank.layer().source().endsWith("sky1.png"),
                "ASCII-blank source still resolves to the sibling .png");
        assertTrue(blank.warnings().isEmpty(),
                "ASCII-blank values still default silently");
    }
}
