package org.soutalab.facet.shader.shaderpack.option;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * The retained comment is the text outside the allowed-values bracket,
 * ASCII-trimmed. It used to be built by cutting both sides out,
 * concatenating them, then copying the result again to trim it, for
 * every string option at pack load; it is now scanned in place over
 * the two sides. The reading must stay exact: only space/tab/CR/LF/VT/FF
 * trim, control and Unicode pads stay literal, and padding at the
 * bracket seam is interior text when both sides carry text.
 */
class StringOptionCommentTrimInPlaceScanContractTest {

    private static Optional<String> comment(String comment) {
        return StringOption.create(OptionType.DEFINE, "QUALITY", comment, "LOW")
                .getComment();
    }

    /** The pre-change reading: concatenate the sides, then ASCII-trim. */
    private static Optional<String> oracle(String prefix, String suffix) {
        String joined = prefix + suffix;
        int start = 0;
        int end = joined.length();
        while (start < end && isAsciiWhitespace(joined.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(joined.charAt(end - 1))) {
            end--;
        }
        String trimmed = joined.substring(start, end);
        return trimmed.isEmpty() ? Optional.empty() : Optional.of(trimmed);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    @Test
    void pinnedCommentsKeepTheirReading() {
        assertEquals(Optional.of("Quality"), comment("Quality [LOW HIGH]"));
        assertEquals(Optional.of("Quality"), comment("  Quality [LOW HIGH]  "));
        assertEquals(Optional.of("Quality  extra"), comment("Quality [LOW HIGH] extra"),
                "the space on each side of the bracket both stay");
        assertEquals(Optional.of("Quality    extra"),
                comment(" Quality  [LOW HIGH]  extra "),
                "padding at the bracket seam is interior when both sides have text");
        assertEquals(Optional.of("extra"), comment(" [LOW HIGH] extra "));
        assertEquals(Optional.of("Quality"), comment("Quality [LOW HIGH] \t\r\n\u000B\f"));
        assertTrue(comment(" [LOW HIGH] ").isEmpty());
        assertTrue(comment("[LOW HIGH]").isEmpty());
        assertEquals(Optional.of("\u001CQuality"), comment("\u001CQuality [LOW HIGH]"),
                "a control pad is literal text, not whitespace");
        assertEquals(Optional.of("Quality \u001F"), comment("Quality [LOW HIGH]\u001F"));
        assertEquals(Optional.of("\u2003Quality"), comment("\u2003Quality [LOW HIGH]"),
                "an em-space pad stays");
        assertEquals(List.of("LOW", "HIGH"),
                StringOption.create(OptionType.DEFINE, "QUALITY",
                        " Quality [LOW HIGH] extra ", "LOW").getAllowedValues(),
                "the bracket values beside the comment are unchanged");
    }

    @Test
    void generatedCommentsMatchTheConcatenateThenTrimOracle() {
        // Prefixes carry no '[' (the first one opens the bracket);
        // suffixes may carry anything.
        char[] prefixAlphabet = {'a', 'B', ' ', '\t', '\r', '\n', 0x0b, '\f',
                0x1c, 0x01, '\u2003', ']', '0', '-'};
        char[] suffixAlphabet = {'a', 'B', ' ', '\t', '\r', '\n', 0x0b, '\f',
                0x1f, 0x01, '\u2003', '[', ']', '0', '-'};
        Random random = new Random(0x57A1);
        for (int trial = 0; trial < 4000; trial++) {
            String prefix = randomText(random, prefixAlphabet);
            String suffix = randomText(random, suffixAlphabet);
            assertEquals(oracle(prefix, suffix),
                    comment(prefix + "[LOW HIGH]" + suffix),
                    () -> "prefix=<" + escape(prefix) + "> suffix=<" + escape(suffix) + ">");
        }
    }

    private static String randomText(Random random, char[] alphabet) {
        int length = random.nextInt(13);
        StringBuilder text = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            text.append(alphabet[random.nextInt(alphabet.length)]);
        }
        return text.toString();
    }

    private static String escape(String text) {
        StringBuilder escaped = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7e) {
                escaped.append(String.format("\\u%04x", (int) c));
            } else {
                escaped.append(c);
            }
        }
        return escaped.toString();
    }
}
