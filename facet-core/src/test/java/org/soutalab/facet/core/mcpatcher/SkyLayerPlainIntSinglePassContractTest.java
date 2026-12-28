package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@code SkyLayer.parsePlainInt} reads the numeric blend factors and
 * {@code daysLoop=} on pack load. It used to validate the spelling with
 * a digit scan, then let {@code Integer.parseInt} walk the same digits
 * a second time, throwing on overflow. The value now accumulates in
 * the scan itself; the rulings are judged here through the public
 * parsers against the old two-pass form as oracle: plain ASCII digits
 * land (long leading zeros included, up to {@code Integer.MAX_VALUE}),
 * and a leading {@code +}, signed zero, non-ASCII digits, garble and
 * all-digit overflow keep their existing invalid/rejected handling.
 */
class SkyLayerPlainIntSinglePassContractTest {

    private static final String G5_PATH = "assets/minecraft/optifine/sky/world0/sky1.properties";
    private static final String BASE =
            "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";

    // The pre-change form: digit-scan validation, then parseInt rescan.
    private static Integer oracle(String text) {
        if (text.isEmpty() || !text.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static SkyLayer.ParseResult parse(String extra) throws IOException {
        return SkyLayer.parse(McPatcherProperties.parse(BASE + extra),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
    }

    @Test
    void daysLoopSpellingsMatchTheOldTwoPassForm() throws IOException {
        for (String raw : List.of("1", "8", "05", "00000008", "2147483647",
                "0002147483647", "00000000000000000000000008")) {
            SkyLayer.ParseResult result = parse("daysLoop=" + raw + "\n");
            assertTrue(result.isValid(), raw);
            assertEquals(oracle(raw).intValue(), result.layer().daysLoop(), raw);
        }
        for (String raw : List.of("0", "00", "+8", "-0", "-1", "12x45", "x",
                "2147483648", "0002147483648", "99999999999999999999",
                "2147483648x", "８", "١٢٣")) {
            assertFalse(parse("daysLoop=" + raw + "\n").isValid(), raw);
        }

        Random random = new Random(536);
        String alphabet = "0123456789+-a８";
        for (int i = 0; i < 600; i++) {
            StringBuilder token = new StringBuilder();
            int length = 1 + random.nextInt(14);
            for (int j = 0; j < length; j++) {
                token.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String raw = token.toString();
            Integer expected = oracle(raw);
            SkyLayer.ParseResult result = parse("daysLoop=" + raw + "\n");
            if (expected == null || expected == 0) {
                assertFalse(result.isValid(), raw);
            } else {
                assertTrue(result.isValid(), raw);
                assertEquals(expected.intValue(), result.layer().daysLoop(), raw);
            }
        }
    }

    @Test
    void blendFactorsKeepTheirRulings() {
        List<String> warnings = new ArrayList<>();
        SkyLayer.Blend custom = SkyLayer.Blend.parse(
                "770 771", SkyLayer.Profile.MCPATCHER, warnings);
        assertEquals(SkyLayer.BlendMode.CUSTOM, custom.mode());
        assertEquals(770, custom.srcFactor());
        assertEquals(771, custom.dstFactor());
        SkyLayer.Blend leadingZeros = SkyLayer.Blend.parse(
                "0770 0771", SkyLayer.Profile.MCPATCHER, warnings);
        assertEquals(770, leadingZeros.srcFactor());
        assertEquals(771, leadingZeros.dstFactor());
        for (String raw : List.of("+770 771", "770 +771", "-0 771", "７７０ 771",
                "2147483648 771", "770 99999999999999999999")) {
            assertNull(SkyLayer.Blend.parse(raw, SkyLayer.Profile.MCPATCHER, warnings), raw);
        }
    }
}
