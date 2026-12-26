package org.soutalab.facet.shader.shaderpack.texture;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Padded or mixed-case stage names resolve by comparing the
 * ASCII-trimmed bounds in place, with the same rulings the trimmed
 * plus lower-cased copies gave: ASCII pads land, control and
 * em-space pads miss, and lookalike letters miss.
 */
class TextureStageInPlaceScanContractTest {

    @Test
    void paddedAndMixedCaseSpellingsLand() {
        assertEquals(Optional.of(TextureStage.SETUP),
                TextureStage.parse(" SeTuP "));
        assertEquals(Optional.of(TextureStage.BEGIN),
                TextureStage.parse("\tBeGiN\n"));
        assertEquals(Optional.of(TextureStage.SHADOWCOMP),
                TextureStage.parse(" ShadowComp "));
        assertEquals(Optional.of(TextureStage.PREPARE),
                TextureStage.parse("\u000bPrEpArE\f"));
        assertEquals(Optional.of(TextureStage.GBUFFERS_AND_SHADOW),
                TextureStage.parse(" Gbuffers "));
        assertEquals(Optional.of(TextureStage.DEFERRED),
                TextureStage.parse("\rDeFeRrEd "));
        assertEquals(Optional.of(TextureStage.COMPOSITE_AND_FINAL),
                TextureStage.parse(" Composite "));
    }

    @Test
    void lookalikesAndNonAsciiPadsStillMiss() {
        assertEquals(Optional.empty(), TextureStage.parse("\u001ccomposite"));
        assertEquals(Optional.empty(), TextureStage.parse("\u2003composite"));
        assertEquals(Optional.empty(), TextureStage.parse("compos\u0131te"));
        assertEquals(Optional.empty(), TextureStage.parse("\u017fetup"));
        assertEquals(Optional.empty(), TextureStage.parse("\uff33etup"));
        assertEquals(Optional.empty(), TextureStage.parse("setup\u212a"));
        assertEquals(Optional.empty(), TextureStage.parse("   "));
        assertEquals(Optional.empty(), TextureStage.parse(""));
        assertEquals(Optional.empty(), TextureStage.parse(null));
    }

    @Test
    void matchesCopyingOracleOnRandomizedSpellings() {
        String[] names = {"setup", "begin", "shadowcomp", "prepare",
                "gbuffers", "deferred", "composite", "final", "shadow", ""};
        char[] pads = {' ', '\t', '\n', '\r', '\u000b', '\f',
                '\u001c', '\u2003', '\u00a0'};
        char[] noise = {'a', 'K', '\u212a', '\u017f', '\u0130',
                '\uff33', '-', '_', '1'};
        Random random = new Random(350L);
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
            assertEquals(oracle(spelling), TextureStage.parse(spelling),
                    () -> "spelling [" + spelling + "]");
        }
    }

    /** The pre-change form: trimmed copy, lower-cased copy, switch. */
    private static Optional<TextureStage> oracle(String name) {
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
            case "setup" -> Optional.of(TextureStage.SETUP);
            case "begin" -> Optional.of(TextureStage.BEGIN);
            case "shadowcomp" -> Optional.of(TextureStage.SHADOWCOMP);
            case "prepare" -> Optional.of(TextureStage.PREPARE);
            case "gbuffers" -> Optional.of(TextureStage.GBUFFERS_AND_SHADOW);
            case "deferred" -> Optional.of(TextureStage.DEFERRED);
            case "composite" -> Optional.of(TextureStage.COMPOSITE_AND_FINAL);
            default -> Optional.empty();
        };
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == 0x0b || c == '\f';
    }
}
