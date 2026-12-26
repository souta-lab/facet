package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

/**
 * splitWhitespacedList must keep the exact ruling of the regex split
 * it replaced: tokens are the maximal runs of non-\s characters, so
 * an empty or all-whitespace value is an empty list (no phantom ""
 * element) and NBSP / other Unicode spaces stay inside a token
 * instead of separating. The helper is private, so it is invoked
 * reflectively - the same test then also runs against the
 * pre-change body.
 */
class ShaderPropertiesWhitespacedListScanContractTest {

    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    @SuppressWarnings("unchecked")
    private static List<String> split(String value) throws Exception {
        Method method = ShaderProperties.class
                .getDeclaredMethod("splitWhitespacedList", String.class);
        method.setAccessible(true);
        return (List<String>) method.invoke(null, value);
    }

    private static List<String> oracle(String value) {
        List<String> elements = new ArrayList<>();
        for (String element : WHITESPACE.split(value)) {
            if (!element.isEmpty()) {
                elements.add(element);
            }
        }
        return elements;
    }

    @Test
    void knownShapesKeepTheirRulings() throws Exception {
        assertEquals(List.of(), split(""));
        assertEquals(List.of(), split("  \t\n\u000B\f\r "));
        assertEquals(List.of("FOO"), split("FOO"));
        assertEquals(List.of("FOO", "[BAR]", "*"), split("  FOO\t[BAR]  * "));
        assertEquals(List.of("A", "B", "C", "D", "E", "F"),
                split("A\tB\nC\u000BD\fE\rF"));
        // NBSP and em space are not regex \s: they stay in the token.
        assertEquals(List.of("A\u00A0B"), split("A\u00A0B"));
        assertEquals(List.of("A\u2003B", "C"), split("A\u2003B C"));
    }

    @Test
    void randomizedValuesMatchTheRegexOracle() throws Exception {
        char[] alphabet = {'A', 'B', '[', ']', '*', ' ', '\t', '\n',
                '\u000B', '\f', '\r', '\u00A0', '\u2003', '\u200B'};
        Random random = new Random(341);
        for (int trial = 0; trial < 400; trial++) {
            StringBuilder value = new StringBuilder();
            int length = random.nextInt(24);
            for (int i = 0; i < length; i++) {
                value.append(alphabet[random.nextInt(alphabet.length)]);
            }
            String text = value.toString();
            assertEquals(oracle(text), split(text), () -> "value: " + escape(text));
        }
    }

    private static String escape(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            out.append(String.format("\\u%04x", (int) text.charAt(i)));
        }
        return out.toString();
    }
}
