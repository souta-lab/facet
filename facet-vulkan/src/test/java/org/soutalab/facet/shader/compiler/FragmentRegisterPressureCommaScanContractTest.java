package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The top-level comma scan cuts substrings in place instead of
 * appending every character to a builder and copying each part out.
 * Split points must match the pre-change builder implementation
 * exactly, including unbalanced brackets (depth goes negative, so a
 * comma after a stray closer is not top-level until depth returns
 * to zero) and empty parts.
 */
class FragmentRegisterPressureCommaScanContractTest {

    /** Pre-change implementation, kept as the oracle. */
    private static List<String> oracle(String s) {
        List<String> parts = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '[' || c == '{') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}') {
                depth--;
            } else if (c == ',' && depth == 0) {
                parts.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        parts.add(cur.toString());
        return parts;
    }

    @Test
    void pinnedBodiesSplitAsBefore() {
        for (String body : new String[] {
                "", "float a = 1.0", "float a, b", "float a = f(1.0, 2.0), b",
                "vec2 a = vec2(1.0, 2.0)", "float a[2], b", "float a = {1.0, 2.0}, b",
                ",,", "a,,b", ",a", "a,", "a),b", "a),b,c", "a(,b", "a((,b),c",
                "a],b}c,d", "  float  a  ,  b  ", "float a = (1.0, 2.0"}) {
            assertEquals(oracle(body), FragmentRegisterPressurePass.splitTopLevelCommas(body), body);
        }
    }

    @Test
    void generatedBodiesSplitAsBefore() {
        char[] alphabet = "ab01_ ,()[]{}=;.+-*/".toCharArray();
        Random random = new Random(0xC0FFEE);
        for (int trial = 0; trial < 4000; trial++) {
            int len = random.nextInt(41);
            StringBuilder body = new StringBuilder(len);
            for (int i = 0; i < len; i++) {
                body.append(alphabet[random.nextInt(alphabet.length)]);
            }
            String s = body.toString();
            assertEquals(oracle(s), FragmentRegisterPressurePass.splitTopLevelCommas(s), s);
        }
    }
}
