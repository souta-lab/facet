package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Method;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The raw-scalar grammar is scanned in place instead of through a
 * Matcher and its two group substrings per scalar element. The
 * pre-change regex form is the oracle: every pinned and randomized
 * body must canonicalise (or refuse, or fall through to the
 * unquoted-token form) exactly as it did, including exponent
 * markers with no exponent digits, a bare dot, signs with no
 * digits, suffix lookalikes, and Unicode digits, which \d without
 * UNICODE_CHARACTER_CLASS never claimed.
 */
class CitMatcherRawScalarScanContractTest {

    private static final Pattern ORACLE = Pattern.compile(
            "([+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?)([bBsSlLfFdD])?");

    private static String production(String body) throws Exception {
        Method m = CitMatcher.class.getDeclaredMethod("parseRawScalar", String.class);
        m.setAccessible(true);
        return (String) m.invoke(null, body);
    }

    private static String oracle(String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        if (body.equals("true")) {
            return "1b";
        }
        if (body.equals("false")) {
            return "0b";
        }
        if (body.startsWith("\"") || body.startsWith("'")) {
            // Quoted bodies never reach the grammar; the pinned
            // cases below cover them against production directly.
            throw new IllegalArgumentException(body);
        }
        Matcher m = ORACLE.matcher(body);
        if (m.matches()) {
            String digits = m.group(1);
            char suffix = m.group(2) == null ? 0
                    : Character.toLowerCase(m.group(2).charAt(0));
            boolean decimal = digits.contains(".") || digits.contains("e")
                    || digits.contains("E");
            try {
                return switch (suffix) {
                    case 'b' -> decimal ? null : Byte.parseByte(digits) + "b";
                    case 's' -> decimal ? null : Short.parseShort(digits) + "s";
                    case 'l' -> decimal ? null : Long.parseLong(digits) + "L";
                    case 'f' -> {
                        float v = Float.parseFloat(digits);
                        yield Float.isFinite(v) ? Float.toString(v) + "f" : null;
                    }
                    case 'd' -> {
                        double v = Double.parseDouble(digits);
                        yield Double.isFinite(v) ? Double.toString(v) + "d" : null;
                    }
                    default -> {
                        if (decimal) {
                            double v = Double.parseDouble(digits);
                            yield Double.isFinite(v) ? Double.toString(v) + "d" : null;
                        }
                        yield Integer.parseInt(digits) + "";
                    }
                };
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return body.matches("[A-Za-z0-9._+\\-]+") ? "\"" + body + "\"" : null;
    }

    @Test
    void pinnedBodiesMatchTheRegexOracle() throws Exception {
        String[] bodies = {
            "64", "64b", "64B", "64s", "64S", "64l", "64L", "64f", "64F",
            "64d", "64D", "+1B", "-2S", "1.5f", "1.5", "1e2", "1E2F",
            ".5d", "5.", "5.f", "-.5", "+.5f", "1.e3", "1e+2", "1e-2d",
            "0", "-0", "+0", "007", "128b", "32768s", "2147483648",
            "2147483648L", "1e999f", "1e999", "1.5b", "1e2L",
            // Outside the grammar: unquoted tokens or refusals.
            "64x", "1e", "1e+", "1e-", "1eb", "1e5e", ".", "+.", "-.",
            "+", "-", "++1", "+-1", "--1", "e5", ".e5", "1..5",
            "1.5.5", "1bb", "b", "true", "false", "True", "1_000",
            "١٢٣", "1٢", "64ß", " 64", "64 ", "6 4", "", "abc",
            "a-b_c.d", "1a2", ".5.5f", "5e5.5",
        };
        for (String body : bodies) {
            assertEquals(oracle(body), production(body), body);
        }
        assertEquals("\"hi\"", production("\"hi\""));
        assertEquals("\"hi\"", production("'hi'"));
        assertEquals(null, production(null));
    }

    @Test
    void randomizedBodiesMatchTheRegexOracle() throws Exception {
        String alphabet = "+-.eE0123456789bBsSlLfFdDx_";
        Random random = new Random(20261226L);
        for (int n = 0; n < 600; n++) {
            int length = 1 + random.nextInt(8);
            StringBuilder body = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                body.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String text = body.toString();
            assertEquals(oracle(text), production(text), text);
        }
    }
}
