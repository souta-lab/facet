package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * The plain-number guards ({@code parsePlainInt},
 * {@code isPlainDecimal}, {@code isPlainAlphaTestDecimal}) scan past
 * an optional minus in place instead of copying the token with
 * {@code substring(1)} only to walk it. Rulings are unchanged: a
 * leading {@code +}, Java float spellings ({@code 0.5f},
 * {@code 0x1.0p-1}), non-ASCII digits and a bare minus refuse, plain
 * forms (including {@code -0}, {@code .5}, {@code 5e-1}) parse, and
 * {@code NaN}/{@code Infinity} (signed or not) still pass the decimal
 * guards so the callers' finite/range checks refuse them exactly as
 * before. The helpers are private, so they are invoked reflectively -
 * the same test then also runs against the pre-change bodies.
 */
class ShaderPropertiesPlainNumberScanContractTest {

    private static Object invoke(String name, String text) throws Exception {
        Method method = ShaderProperties.class.getDeclaredMethod(name, String.class);
        method.setAccessible(true);
        try {
            return method.invoke(null, text);
        } catch (InvocationTargetException e) {
            if (e.getCause() instanceof NumberFormatException nfe) {
                throw nfe;
            }
            throw e;
        }
    }

    private static int plainInt(String text) throws Exception {
        return (Integer) invoke("parsePlainInt", text);
    }

    private static boolean plainDecimal(String name, String text) throws Exception {
        return (Boolean) invoke(name, text);
    }

    // Pre-change bodies, verbatim in shape, as the oracle.
    private static int oracleInt(String text) {
        String body = text.startsWith("-") ? text.substring(1) : text;
        if (body.isEmpty()) {
            throw new NumberFormatException("not a plain integer: " + text);
        }
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException("not a plain integer: " + text);
            }
        }
        return Integer.parseInt(text);
    }

    private static boolean oracleDecimal(String text) {
        String body = text.startsWith("-") ? text.substring(1) : text;
        if (body.equals("NaN") || body.equals("Infinity")) {
            return true;
        }
        int i = 0;
        int digits = 0;
        while (i < body.length() && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
            i++;
            digits++;
        }
        if (i < body.length() && body.charAt(i) == '.') {
            i++;
            while (i < body.length() && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
                i++;
                digits++;
            }
        }
        if (digits == 0) {
            return false;
        }
        if (i < body.length() && (body.charAt(i) == 'e' || body.charAt(i) == 'E')) {
            i++;
            if (i < body.length() && (body.charAt(i) == '+' || body.charAt(i) == '-')) {
                i++;
            }
            int exponentDigits = 0;
            while (i < body.length() && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
                i++;
                exponentDigits++;
            }
            if (exponentDigits == 0) {
                return false;
            }
        }
        return i == body.length();
    }

    @Test
    void knownShapesKeepTheirRulings() throws Exception {
        assertEquals(3, plainInt("3"));
        assertEquals(3, plainInt("03"));
        assertEquals(-1, plainInt("-1"));
        assertEquals(0, plainInt("-0"));
        assertEquals(Integer.MIN_VALUE, plainInt("-2147483648"));
        assertThrows(NumberFormatException.class, () -> plainInt(""));
        assertThrows(NumberFormatException.class, () -> plainInt("-"));
        assertThrows(NumberFormatException.class, () -> plainInt("+3"));
        assertThrows(NumberFormatException.class, () -> plainInt("--3"));
        assertThrows(NumberFormatException.class, () -> plainInt("2147483648"));
        assertThrows(NumberFormatException.class, () -> plainInt("٣"));
        assertThrows(NumberFormatException.class, () -> plainInt("3.0"));

        for (String name : new String[] {"isPlainDecimal", "isPlainAlphaTestDecimal"}) {
            assertEquals(true, plainDecimal(name, "1"));
            assertEquals(true, plainDecimal(name, ".5"));
            assertEquals(true, plainDecimal(name, "-0.5"));
            assertEquals(true, plainDecimal(name, "5e-1"));
            assertEquals(true, plainDecimal(name, "1.5E+2"));
            assertEquals(true, plainDecimal(name, "NaN"));
            assertEquals(true, plainDecimal(name, "-NaN"));
            assertEquals(true, plainDecimal(name, "Infinity"));
            assertEquals(true, plainDecimal(name, "-Infinity"));
            assertEquals(false, plainDecimal(name, ""));
            assertEquals(false, plainDecimal(name, "-"));
            assertEquals(false, plainDecimal(name, "+0.5"));
            assertEquals(false, plainDecimal(name, "0.5f"));
            assertEquals(false, plainDecimal(name, "0x1.0p-1"));
            assertEquals(false, plainDecimal(name, "NaNx"));
            assertEquals(false, plainDecimal(name, "-Infinityy"));
            assertEquals(false, plainDecimal(name, "1e"));
            assertEquals(false, plainDecimal(name, "."));
            assertEquals(false, plainDecimal(name, "-."));
        }
    }

    @Test
    void randomizedTokensMatchThePreChangeOracle() throws Exception {
        char[] alphabet = {'0', '1', '9', '-', '+', '.', 'e', 'E', 'f', 'x',
                'N', 'a', 'I', 'n', 'i', 't', 'y', '٣', ' '};
        String[] seeds = {"NaN", "Infinity", "-NaN", "-Infinity", "1e5", "-.5"};
        Random random = new Random(344);
        for (int trial = 0; trial < 400; trial++) {
            String text;
            if (trial < seeds.length * 10) {
                String seed = seeds[trial % seeds.length];
                int cut = random.nextInt(seed.length() + 1);
                text = seed.substring(0, cut)
                        + alphabet[random.nextInt(alphabet.length)]
                        + seed.substring(cut);
            } else {
                StringBuilder value = new StringBuilder();
                int length = random.nextInt(12);
                for (int i = 0; i < length; i++) {
                    value.append(alphabet[random.nextInt(alphabet.length)]);
                }
                text = value.toString();
            }
            assertEquals(oracleDecimal(text), plainDecimal("isPlainDecimal", text),
                    () -> "decimal: " + text);
            assertEquals(oracleDecimal(text), plainDecimal("isPlainAlphaTestDecimal", text),
                    () -> "alphaTest decimal: " + text);
            Integer expected;
            try {
                expected = oracleInt(text);
            } catch (NumberFormatException e) {
                expected = null;
            }
            if (expected == null) {
                assertThrows(NumberFormatException.class, () -> plainInt(text),
                        () -> "int should refuse: " + text);
            } else {
                assertEquals(expected, plainInt(text), () -> "int: " + text);
            }
        }
    }
}
