package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code parseMaterialId} runs for every {@code block.}/{@code item.}/
 * {@code entity.} key at pack load. The signed-zero refusal used to run
 * ahead of the ASCII-digit scan as a substring copy plus a
 * {@code chars()} stream, so every key paid two scans (and the negative
 * keys a copy). The refusal now rides the digit scan itself; the
 * rulings are unchanged: signed zero and any non-ASCII-digit spelling
 * drop as garbled, plain zero, {@code +100} and leading zeros parse,
 * overflow drops.
 */
class IdMapMaterialIdScanContractTest {

    private static Integer parse(String text) throws Exception {
        Method method = IdMap.class.getDeclaredMethod("parseMaterialId", String.class);
        method.setAccessible(true);
        return (Integer) method.invoke(null, text);
    }

    /** The pre-change implementation, kept as the oracle. */
    private static Integer oracle(String text) {
        if (text.startsWith("-") && text.length() > 1
                && text.substring(1).chars().allMatch(c -> c == '0')) {
            return null;
        }
        int start = text.startsWith("+") || text.startsWith("-") ? 1 : 0;
        if (start == text.length()) {
            return null;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Test
    void fixedSpellingsKeepTheirRulings() throws Exception {
        String[] cases = {
                "", "+", "-", "0", "00", "+0", "-0", "-00", "-000", "1", "0100",
                "+100", "-1", "-01", "-10", "2147483647", "2147483648",
                "-2147483648", "-2147483649", "99999999999999999999",
                "-00000000000000000000", "1a", "a1", " 1", "1 ", "++1", "--1",
                "+-1", "١٠٠", "-٠", "１００", "१००", "1_000", "0x10",
        };
        for (String text : cases) {
            assertEquals(oracle(text), parse(text), "id spelling: '" + text + "'");
        }
    }

    @Test
    void randomizedSpellingsMatchTheOracle() throws Exception {
        String alphabet = "+-0123456789aZ ._\u0660\u0661\uff10";
        Random random = new Random(0x339L);
        for (int trial = 0; trial < 400; trial++) {
            int length = random.nextInt(14);
            StringBuilder text = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                text.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            String spelling = text.toString();
            assertEquals(oracle(spelling), parse(spelling),
                    "id spelling: '" + spelling + "'");
        }
    }
}
