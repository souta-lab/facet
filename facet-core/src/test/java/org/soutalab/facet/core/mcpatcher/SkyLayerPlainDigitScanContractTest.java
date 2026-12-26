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
 * The plain-digit guards run for every time field, range end and plain
 * integer a sky layer declares on pack load. Each used to allocate a
 * {@code chars()} stream just to scan a short token; the in-place scans
 * accept exactly the same spellings, judged here through the public
 * parsers against the old stream form as oracle.
 */
class SkyLayerPlainDigitScanContractTest {

    private static final String G5_PATH = "assets/minecraft/optifine/sky/world0/sky1.properties";
    private static final String BASE =
            "startFadeIn=6:00\nendFadeIn=7:00\nendFadeOut=18:00\n";

    private static boolean oraclePlainDigits(String text) {
        return !text.isEmpty() && text.chars().allMatch(c -> c >= '0' && c <= '9');
    }

    @Test
    void timeFieldsMatchTheOldStreamForm() {
        assertEquals(12 * 3600 + 30 * 60, SkyLayer.parseMcpatcherTimeSeconds("12:30"));
        assertEquals(12 * 3600 + 30 * 60 + 45, SkyLayer.parseMcpatcherTimeSeconds(" 12:30:45 "));
        assertEquals(0, SkyLayer.parseMcpatcherTimeSeconds("00:00:00"));
        for (String raw : List.of("+12:30", "12:+30", "-0:30", "12:-0", "１２:30",
                "12:３０", "12:", ":30", "12:30:", "24:00", "12:60")) {
            assertEquals(-1, SkyLayer.parseMcpatcherTimeSeconds(raw), raw);
        }
        assertEquals(6 * 1000 + 500, SkyLayer.parseG5TimeTicks("12:30"));
        assertEquals(-1, SkyLayer.parseG5TimeTicks("+12:30"));
        assertEquals(-1, SkyLayer.parseG5TimeTicks("12:-0"));

        Random random = new Random(383);
        String alphabet = "0123456789+-１a";
        for (int i = 0; i < 500; i++) {
            StringBuilder field = new StringBuilder();
            int length = random.nextInt(4);
            for (int j = 0; j < length; j++) {
                field.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String hh = field.toString();
            int expected = oraclePlainDigits(hh) && Integer.parseInt(hh) <= 23
                    ? Integer.parseInt(hh) * 3600 : -1;
            assertEquals(expected, SkyLayer.parseMcpatcherTimeSeconds(hh + ":00"), hh);
        }
    }

    @Test
    void rangeEndsAndPlainIntegersKeepTheirRulings() throws IOException {
        assertEquals(List.of(new SkyLayer.IntRange(-64, -1)),
                parse("heights=(-64)-(-1)\n").layer().heights());
        assertEquals(List.of(new SkyLayer.IntRange(0, 64)),
                parse("heights=0-64\n").layer().heights());
        for (String extra : List.of("heights=+64\n", "heights=-0\n", "heights=-00\n",
                "heights=６４\n", "days=-0\n", "daysLoop=+8\n", "daysLoop=-0\n",
                "daysLoop=８\n")) {
            assertFalse(parse(extra).isValid(), extra);
        }
        SkyLayer.ParseResult daysLoop = parse("daysLoop=8\n");
        assertTrue(daysLoop.isValid());
        assertEquals(8, daysLoop.layer().daysLoop());

        List<String> warnings = new ArrayList<>();
        SkyLayer.Blend custom = SkyLayer.Blend.parse(
                "770 771", SkyLayer.Profile.MCPATCHER, warnings);
        assertEquals(SkyLayer.BlendMode.CUSTOM, custom.mode());
        assertEquals(770, custom.srcFactor());
        assertEquals(771, custom.dstFactor());
        for (String raw : List.of("+770 771", "770 +771", "-0 771", "７７０ 771")) {
            assertNull(SkyLayer.Blend.parse(raw, SkyLayer.Profile.MCPATCHER, warnings), raw);
        }
    }

    private static SkyLayer.ParseResult parse(String extra) throws IOException {
        return SkyLayer.parse(McPatcherProperties.parse(BASE + extra),
                G5_PATH, SkyLayer.Profile.OPTIFINE_G5);
    }
}
