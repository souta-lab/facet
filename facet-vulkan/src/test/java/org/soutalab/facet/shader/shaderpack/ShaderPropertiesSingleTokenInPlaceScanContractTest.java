package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Locale;

import org.junit.jupiter.api.Test;

/**
 * {@code singleToken} runs for every single-token directive at pack
 * load (clouds, dhClouds, shadow.culling, the boolean toggles and
 * their neighbours) and built a stripped copy feeding a lower-cased
 * copy, throwing the first away. The strip bounds are now found in
 * place and an all-ASCII token is lower-cased straight out of them;
 * a token carrying a non-ASCII character keeps the copying path
 * whole, so Unicode folds resolve exactly as before. The
 * pre-change copying implementation is the oracle.
 */
class ShaderPropertiesSingleTokenInPlaceScanContractTest {

    private static String oracle(String value) {
        int start = 0;
        int end = value.length();
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return value.substring(start, end).toLowerCase(Locale.ROOT);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    @Test
    void pinnedSpellingsResolveAsBefore() {
        String[] pinned = {
            "off", "OFF", "Fast ", " fancy\t", "TRUE", "False", "1", "0",
            "", " ", "\t\r\n\u000b\f", "safe_zone", "Safe_Zone ",
            "on", "ON", "clouds=OFF", "a b", " A B ",
            // Unicode padding stays in the token, then folds.
            "\u2003OFF", "OFF\u2003", "\u00a0off", "off\u3000",
            // Unicode folds keep the old path whole.
            "\u212a", " \u212a ", "\u0130", "A\u0130Z", "\u1e9e",
            "\u03a3\u03a3", "\u03a3\u03a3A", "\ufb00",
            // Controls are not ASCII whitespace and stay.
            "\u0001OFF", "OFF\u001f", "\u007fTRUE",
        };
        for (String value : pinned) {
            assertEquals(oracle(value), ShaderProperties.singleToken(value),
                    () -> "value=[" + value + "]");
        }
    }

    @Test
    void generatedSpellingsMatchTheCopyingOracle() {
        String[] pads = {"", " ", "\t", " \t ", "\r\n", "\u000b\f", "\u2003", "\u0001"};
        String[] cores = {
            "", "off", "OFF", "Off", "true", "TRUE", "safe_zone",
            "SAFE_ZONE", "a", "Z", "aZ9_.-", "A B", "1", "0",
            "\u212a", "k\u212a", "\u0130", "x\u0130", "\u00c9",
            "caf\u00c9", "\u03a3", "\u1e9eA",
        };
        int checked = 0;
        for (String left : pads) {
            for (String core : cores) {
                for (String right : pads) {
                    String value = left + core + right;
                    assertEquals(oracle(value), ShaderProperties.singleToken(value),
                            () -> "value=[" + value + "]");
                    checked++;
                }
            }
        }
        assertEquals(pads.length * cores.length * pads.length, checked);
    }
}
