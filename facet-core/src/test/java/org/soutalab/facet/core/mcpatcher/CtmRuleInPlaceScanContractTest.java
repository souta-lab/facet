package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * CTM integer keys, {@code weights=} tokens and {@code heights=} ends
 * are scanned in place on their ASCII trim bounds instead of through
 * trimmed/substring copies that were only parsed and never kept.
 * Rulings are the copying form's, checked against a pre-change oracle
 * below: ASCII pads stripped, control/Unicode pads refuse, plain
 * digits with {@code -} only before a non-zero value, {@code +5} /
 * {@code -0} / overflow / Unicode digits refuse, parenthesised
 * negative height ends only, reversed ranges canonicalised.
 */
class CtmRuleInPlaceScanContractTest {

    // ---- pre-change copying oracle ----

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    private static String asciiTrim(String s) {
        int start = 0;
        while (start < s.length() && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        int end = s.length();
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static Integer plainIntOrNull(String v) {
        String t = asciiTrim(v);
        int start = t.startsWith("-") ? 1 : 0;
        if (start == t.length()) {
            return null;
        }
        boolean nonZero = false;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            nonZero |= c != '0';
        }
        if (start == 1 && !nonZero) {
            return null;
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String weightsOracle(List<String> tokens) {
        if (tokens.isEmpty()) {
            return "weights= has no weight";
        }
        for (String token : tokens) {
            String t = asciiTrim(token);
            boolean digits = !t.isEmpty() && t.chars().allMatch(c -> c >= '0' && c <= '9');
            if (digits) {
                try {
                    Integer.parseInt(t);
                    continue;
                } catch (NumberFormatException e) {
                    return "weights= has a weight '" + token
                            + "' that is not a non-negative whole number";
                }
            }
            try {
                if (Integer.parseInt(t) < 0) {
                    return "weights= has a negative weight '" + token + "'";
                }
                return "weights= has a weight '" + token
                        + "' that is not a non-negative whole number";
            } catch (NumberFormatException e) {
                return "weights= has a weight '" + token
                        + "' that is not a non-negative whole number";
            }
        }
        return null;
    }

    private static Integer heightEndOracle(String text) {
        String t = asciiTrim(text);
        boolean parenthesised = t.startsWith("(") && t.endsWith(")") && t.length() > 2;
        if (parenthesised) {
            t = t.substring(1, t.length() - 1);
        }
        int digitsFrom = t.startsWith("-") ? 1 : 0;
        boolean digits = digitsFrom < t.length()
                && t.substring(digitsFrom).chars().allMatch(c -> c >= '0' && c <= '9');
        boolean zeros = digitsFrom < t.length()
                && t.substring(digitsFrom).chars().allMatch(c -> c == '0');
        if (!digits || (digitsFrom == 1 && zeros)) {
            return null;
        }
        try {
            int value = Integer.parseInt(t);
            return parenthesised && value >= 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static CtmRule.HeightRange heightRangeOracle(String rawToken) {
        String token = asciiTrim(rawToken);
        int dash;
        if (token.startsWith("(")) {
            int close = token.indexOf(')');
            if (close < 0) {
                return null;
            }
            if (close == token.length() - 1) {
                Integer single = heightEndOracle(token);
                return single == null ? null : new CtmRule.HeightRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            dash = token.indexOf('-', 1);
            if (dash < 0) {
                Integer single = heightEndOracle(token);
                return single == null ? null : new CtmRule.HeightRange(single, single);
            }
        }
        Integer min = heightEndOracle(token.substring(0, dash));
        Integer max = heightEndOracle(token.substring(dash + 1));
        return min == null || max == null ? null : new CtmRule.HeightRange(min, max);
    }

    // ---- pinned rulings ----

    @Test
    void pinnedIntegerSpellings() {
        assertEquals(5, CtmRule.intValue(McPatcherProperties.parse("weight=5\n"), "weight", -9));
        assertEquals(-5, CtmRule.intValue(McPatcherProperties.parse("weight=-5\n"), "weight", -9));
        assertEquals(0, CtmRule.intValue(McPatcherProperties.parse("weight=000\n"), "weight", -9));
        for (String bad : new String[] {"+5", "-0", "-00", "2147483648", "-2147483649",
                "5a", "", "-", "٥", "\\u001c5", "\\u20035"}) {
            var props = McPatcherProperties.parse("weight=" + bad + "\n");
            assertEquals(-9, CtmRule.intValue(props, "weight", -9), bad);
            assertEquals("weight=" + props.get("weight"), CtmRule.garbledKnownKey(props), bad);
        }
        assertNull(CtmRule.garbledKnownKey(McPatcherProperties.parse("weight=5\n")));
        assertTrue(CtmRule.legacyHeightBoundUnparseable(
                McPatcherProperties.parse("minHeight=+3\n")));
        assertTrue(CtmRule.randomLoopsInvalid(
                McPatcherProperties.parse("randomLoops=-0\n")));
    }

    @Test
    void pinnedHeightAndWeightSpellings() {
        assertEquals(List.of(new CtmRule.HeightRange(-64, -1), new CtmRule.HeightRange(0, 16),
                        new CtmRule.HeightRange(0, 16)),
                CtmRule.parseHeights(List.of(" (-64)-(-1) ", "16-0", "\t0-16\f")));
        for (String bad : new String[] {"(64)", "(-0)", "()", "(", "(-64", "(-64)x",
                "64-", "-64-", "--1", "+64", "-0", "٦٤", "\u001c0-16", "0-\u200316"}) {
            assertNull(CtmRule.parseHeights(List.of(bad)), bad);
        }
        assertNull(CtmRule.weightsRefusal(McPatcherProperties.parse("weights=0 1 007\n")));
        assertEquals("weights= has a negative weight '-5'",
                CtmRule.weightsRefusal(McPatcherProperties.parse("weights=1 -5\n")));
    }

    // ---- generated spellings vs oracle ----

    private static String escapeForProperties(String v) {
        StringBuilder out = new StringBuilder();
        for (char c : v.toCharArray()) {
            if (c < 0x20 || c > 0x7E) {
                out.append(String.format("\\u%04x", (int) c));
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    @Test
    void generatedIntegerSpellingsMatchOracle() {
        String[] pads = {"", " ", "\t", "\u000B", "\f", " \t ", "\u001c", "\u2003", "\u00A0"};
        String[] cores = {"0", "5", "007", "-5", "-007", "+5", "-0", "-00", "2147483647",
                "-2147483648", "2147483648", "-2147483649", "99999999999999999999",
                "5a", "a5", "-", "", "٥", "1.5", "0x10"};
        int checked = 0;
        for (String left : pads) {
            for (String core : cores) {
                for (String right : pads) {
                    String raw = left + core + right;
                    var props = McPatcherProperties.parse(
                            "weight=" + escapeForProperties(raw) + "\n");
                    String stored = props.get("weight");
                    Integer expected = stored == null ? null : plainIntOrNull(stored);
                    assertEquals(expected == null ? -9 : expected,
                            CtmRule.intValue(props, "weight", -9), raw);
                    assertEquals(expected == null && stored != null
                                    ? "weight=" + stored : null,
                            CtmRule.garbledKnownKey(props), raw);
                    checked++;
                }
            }
        }
        assertTrue(checked > 1000, "checked " + checked);
    }

    @Test
    void generatedHeightTokensMatchOracle() {
        String[] pads = {"", " ", "\t", "\f", "\u001c", "\u2003"};
        String[] cores = {"0", "64", "-64", "0-16", "16-0", "-64-0", "(-64)-(-1)", "(-64)",
                "(64)", "(-0)", "()", "(", ")", "(-64", "64)", "64-", "-64-", "--1",
                "+64", "-0", "٦٤", "2147483647", "2147483648", "0-2147483648",
                "64 -16", "64- 16", "(-64) - (-1)", "a", "1-2-3", "(-1)-2", "1-(-2)"};
        int checked = 0;
        for (String left : pads) {
            for (String core : cores) {
                for (String right : pads) {
                    String token = left + core + right;
                    var actual = CtmRule.parseHeights(List.of(token));
                    CtmRule.HeightRange expected = heightRangeOracle(token);
                    assertEquals(expected == null ? null : List.of(expected), actual, token);
                    checked++;
                }
            }
        }
        assertTrue(checked > 1000, "checked " + checked);
    }

    @Test
    void generatedWeightTokensMatchOracle() {
        String[] cores = {"0", "1", "007", "2147483647", "2147483648", "+5", "-0", "-5",
                "٥", "1a", "-", "99999999999999999999", "\u001c5", "5\u2003"};
        int checked = 0;
        for (String core : cores) {
            for (String second : cores) {
                var props = McPatcherProperties.parse(
                        "weights=" + escapeForProperties(core + " " + second) + "\n");
                assertEquals(weightsOracle(CtmRule.tokens(props, "weights")),
                        CtmRule.weightsRefusal(props), core + " " + second);
                checked++;
            }
        }
        assertTrue(checked > 100, "checked " + checked);
    }
}
