package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Integer comment directives ({@code /* SHADOWRES:2048 *}{@code /}) are
 * read on every program source at pack load. The plain-integer seat
 * validated the ASCII digits, then {@link Integer#parseInt} walked the
 * same digits a second time; the magnitude now accumulates in the
 * validation scan. These pins hold the rulings against the pre-change
 * form as oracle: plain decimal lands (including {@code 010} as ten,
 * {@code -0}, long leading zeros and both int bounds), and a leading
 * {@code +}, non-ASCII digits, garbled tails and one past either bound
 * still drop log-and-drop style, never landing a value.
 */
class CommentIntSinglePassContractTest {

    private static Integer feed(String value) {
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        AtomicReference<Integer> seen = new AtomicReference<>();
        holder.acceptCommentIntDirective("SHADOWRES", seen::set);
        holder.processCommentDirectives("/* SHADOWRES:" + value + " */");
        return seen.get();
    }

    /** The pre-change ruling: validate ASCII digits, then parseInt. */
    private static Integer oracle(String value) {
        int start = value.startsWith("-") ? 1 : 0;
        if (value.length() == start) {
            return null;
        }
        for (int i = start; i < value.length(); i++) {
            char character = value.charAt(i);
            if (character < '0' || character > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @Test
    void plainDecimalFormsLand() {
        assertEquals(2048, feed("2048"));
        assertEquals(10, feed("010"), "comment values are decimal, not GLSL octal");
        assertEquals(0, feed("-0"));
        assertEquals(0, feed("0000"));
        assertEquals(2048, feed("00002048"), "long leading zeros land on their value");
        assertEquals(Integer.MAX_VALUE, feed("2147483647"));
        assertEquals(Integer.MIN_VALUE, feed("-2147483648"));
        assertEquals(Integer.MAX_VALUE, feed("0002147483647"));
        assertEquals(Integer.MIN_VALUE, feed("-0002147483648"));
    }

    @Test
    void garbledAndOverflowFormsDrop() {
        assertNull(feed("+2048"), "leading plus is not a plain integer");
        assertNull(feed("٢٠٤٨"), "Arabic-Indic digits are not ASCII digits");
        assertNull(feed("２０４８"), "fullwidth digits are not ASCII digits");
        assertNull(feed("2147483648"), "one past the positive bound refuses");
        assertNull(feed("-2147483649"), "one past the negative bound refuses");
        assertNull(feed("0002147483648"));
        assertNull(feed("-0002147483649"));
        assertNull(feed("99999999999999999999"), "huge overflow refuses, never wraps");
        assertNull(feed("2147483648x"), "a garbled tail refuses even past the bound");
        assertNull(feed("-"));
        assertNull(feed("0x800"));
        assertNull(feed("2048.0"));
    }

    @Test
    void randomizedSpellingsMatchThePreChangeOracle() {
        Random random = new Random(537);
        String alphabet = "0123456789+-x.eE٠２";
        for (int i = 0; i < 4000; i++) {
            StringBuilder value = new StringBuilder();
            int kind = random.nextInt(3);
            if (kind == 0) {
                if (random.nextBoolean()) {
                    value.append('-');
                }
                int digits = 1 + random.nextInt(12);
                for (int j = 0; j < digits; j++) {
                    value.append((char) ('0' + random.nextInt(10)));
                }
            } else if (kind == 1) {
                value.append((long) random.nextInt() + random.nextInt(3) - 1);
            } else {
                int length = random.nextInt(12);
                for (int j = 0; j < length; j++) {
                    value.append(alphabet.charAt(random.nextInt(alphabet.length())));
                }
            }
            String spelling = value.toString();
            if (spelling.isEmpty()) {
                continue;
            }
            assertEquals(oracle(spelling), feed(spelling), spelling);
        }
    }
}
