package org.soutalab.facet.shader.shaderpack.materialmap;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Padded or mixed-case layer names resolve by comparing the
 * ASCII-trimmed bounds in place, with the same rulings the trimmed
 * substring copy gave: ASCII pads land, control and em-space pads
 * miss, and lookalike letters miss.
 */
class BlockRenderTypeInPlaceScanContractTest {

    @Test
    void paddedAndMixedCaseSpellingsLand() {
        assertEquals(Optional.of(BlockRenderType.SOLID),
                BlockRenderType.fromString(" SoLiD "));
        assertEquals(Optional.of(BlockRenderType.CUTOUT),
                BlockRenderType.fromString("\tCuToUt\n"));
        assertEquals(Optional.of(BlockRenderType.CUTOUT_MIPPED),
                BlockRenderType.fromString(" Cutout_Mipped "));
        assertEquals(Optional.of(BlockRenderType.TRANSLUCENT),
                BlockRenderType.fromString("\u000bTrAnSlUcEnT\f"));
        assertEquals(Optional.of(BlockRenderType.SOLID),
                BlockRenderType.fromString("\rSOLID "));
        assertEquals(Optional.of(BlockRenderType.CUTOUT),
                BlockRenderType.fromString(" cutout"));
    }

    @Test
    void lookalikesAndNonAsciiPadsStillMiss() {
        assertEquals(Optional.empty(), BlockRenderType.fromString("\u001csolid"));
        assertEquals(Optional.empty(), BlockRenderType.fromString("\u2003solid"));
        assertEquals(Optional.empty(), BlockRenderType.fromString("sol\u0131d"));
        assertEquals(Optional.empty(), BlockRenderType.fromString("\u017f" + "olid"));
        assertEquals(Optional.empty(), BlockRenderType.fromString("\uff33olid"));
        assertEquals(Optional.empty(), BlockRenderType.fromString("cutou\u212a"));
        assertEquals(Optional.empty(), BlockRenderType.fromString("   "));
        assertEquals(Optional.empty(), BlockRenderType.fromString(""));
        assertEquals(Optional.empty(), BlockRenderType.fromString(null));
    }

    @Test
    void matchesCopyingOracleOnRandomizedSpellings() {
        String[] names = {"solid", "cutout", "cutout_mipped",
                "translucent", "cutoutmipped", "water", ""};
        char[] pads = {' ', '\t', '\n', '\r', '\u000b', '\f',
                '\u001c', '\u2003', '\u00a0'};
        char[] noise = {'a', 'K', '\u212a', '\u017f', '\u0130',
                '\uff33', '-', '_', '1'};
        Random random = new Random(351L);
        for (int run = 0; run < 800; run++) {
            StringBuilder token = new StringBuilder();
            int lead = random.nextInt(3);
            for (int i = 0; i < lead; i++) {
                token.append(pads[random.nextInt(pads.length)]);
            }
            String name = names[random.nextInt(names.length)];
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (random.nextBoolean()) {
                    c = Character.toUpperCase(c);
                }
                if (random.nextInt(12) == 0) {
                    c = noise[random.nextInt(noise.length)];
                }
                token.append(c);
            }
            if (random.nextInt(8) == 0) {
                token.append(noise[random.nextInt(noise.length)]);
            }
            int trail = random.nextInt(3);
            for (int i = 0; i < trail; i++) {
                token.append(pads[random.nextInt(pads.length)]);
            }
            String spelling = token.toString();
            assertEquals(oracle(spelling), BlockRenderType.fromString(spelling),
                    () -> "spelling [" + spelling + "]");
        }
    }

    /** The pre-change form: trimmed copy, lower-cased copy, switch. */
    private static Optional<BlockRenderType> oracle(String name) {
        if (name == null) {
            return Optional.empty();
        }
        int start = 0;
        int end = name.length();
        while (start < end && isAsciiWhitespace(name.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(name.charAt(end - 1))) {
            end--;
        }
        return switch (name.substring(start, end).toLowerCase(Locale.ROOT)) {
            case "solid" -> Optional.of(BlockRenderType.SOLID);
            case "cutout" -> Optional.of(BlockRenderType.CUTOUT);
            case "cutout_mipped" -> Optional.of(BlockRenderType.CUTOUT_MIPPED);
            case "translucent" -> Optional.of(BlockRenderType.TRANSLUCENT);
            default -> Optional.empty();
        };
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == 0x0b || c == '\f';
    }
}
