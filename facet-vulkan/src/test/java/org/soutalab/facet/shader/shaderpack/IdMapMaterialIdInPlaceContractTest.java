package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code parseMaterialId} runs for every {@code block.}/{@code item.}/
 * {@code entity.} key at pack load. Both callers used to substring the
 * id out of the key before the scan, so every such key paid that copy.
 * The scan now runs in place from the key-prefix offset; the rulings
 * are unchanged: signed zero and any non-ASCII-digit spelling drop as
 * garbled, plain zero, {@code +100} and leading zeros parse, overflow
 * drops.
 */
class IdMapMaterialIdInPlaceContractTest {

    private static Integer parse(String key, int offset) throws Exception {
        Method method = IdMap.class.getDeclaredMethod(
                "parseMaterialId", String.class, int.class);
        method.setAccessible(true);
        return (Integer) method.invoke(null, key, offset);
    }

    /** The pre-change implementation on the substringed id, as oracle. */
    private static Integer oracle(String text) {
        int start = text.startsWith("+") || text.startsWith("-") ? 1 : 0;
        if (start == text.length()) {
            return null;
        }
        boolean allZero = true;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            if (c != '0') {
                allZero = false;
            }
        }
        if (allZero && text.charAt(0) == '-') {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Test
    void fixedSpellingsBehindEveryPrefixKeepTheirRulings() throws Exception {
        String[] prefixes = {"block.", "item.", "entity.", "BLOCK.", ""};
        String[] cases = {
                "", "+", "-", "0", "00", "+0", "-0", "-00", "1", "0100",
                "+100", "-1", "-01", "2147483647", "2147483648",
                "-2147483648", "-2147483649", "99999999999999999999",
                "1a", "a1", " 1", "1 ", "++1", "--1", "+-1",
                "١٠٠", "-٠", "１００", "1_000", "0x10",
        };
        for (String prefix : prefixes) {
            for (String text : cases) {
                assertEquals(oracle(text), parse(prefix + text, prefix.length()),
                        "key: '" + prefix + text + "'");
            }
        }
    }

    @Test
    void randomizedSpellingsBehindAPrefixMatchTheOracle() throws Exception {
        String alphabet = "+-0123456789aZ ._\u0660\u0661\uff10";
        Random random = new Random(0x390L);
        for (int trial = 0; trial < 400; trial++) {
            int length = random.nextInt(14);
            StringBuilder text = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                text.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String spelling = text.toString();
            assertEquals(oracle(spelling), parse("block." + spelling, "block.".length()),
                    "key: 'block." + spelling + "'");
        }
    }

    @Test
    void signAndDigitsAreReadFromTheOffsetNotTheKeyStart() throws Exception {
        // A '-' inside the prefix span must not turn a plain zero into
        // signed zero, and digits before the offset are not the id.
        assertEquals(0, parse("-block.0", "-block.".length()));
        assertEquals(100, parse("99block.100", "99block.".length()));
        assertEquals(null, parse("block.-0", "block.".length()));
        assertEquals(null, parse("block.", "block.".length()));
    }
}
