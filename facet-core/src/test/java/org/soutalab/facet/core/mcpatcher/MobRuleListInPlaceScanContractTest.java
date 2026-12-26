package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Random-mob {@code skins.N} range ends, {@code weights.N} tokens and
 * {@code heights.N}/{@code minHeight.N} values are scanned in place on
 * their ASCII trim bounds instead of through substring/trimmed copies
 * that were only parsed and never kept. Rulings are the copying form's,
 * checked against a pre-change oracle below: plain digits for skins
 * (at least 1) and weights (0 allowed), heights plain digits with
 * {@code -} only before a non-zero value, {@code +5}/{@code -0}/
 * overflow/Unicode digits refuse, parenthesised negative height ends
 * only, reversed ranges canonicalised.
 */
class MobRuleListInPlaceScanContractTest {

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

    private static Integer plainDigitsOrNull(String s) {
        String t = asciiTrim(s);
        if (t.isEmpty()) {
            return null;
        }
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) < '0' || t.charAt(i) > '9') {
                return null;
            }
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer positiveOrNull(String s) {
        Integer v = plainDigitsOrNull(s);
        return v != null && v >= 1 ? v : null;
    }

    private static List<Integer> skinOracle(String token) {
        int dash = token.indexOf('-');
        if (dash > 0 && dash + 1 < token.length()) {
            Integer start = positiveOrNull(token.substring(0, dash));
            Integer end = positiveOrNull(token.substring(dash + 1));
            if (start == null || end == null) {
                return null;
            }
            List<Integer> out = new ArrayList<>();
            int step = start <= end ? 1 : -1;
            for (int v = start; ; v += step) {
                out.add(v);
                if (v == end) {
                    break;
                }
            }
            return out;
        }
        Integer single = positiveOrNull(token);
        return single == null ? null : List.of(single);
    }

    private static Integer heightIntOrNull(String s) {
        String t = asciiTrim(s);
        boolean negative = t.startsWith("-");
        int start = negative ? 1 : 0;
        if (start >= t.length()) {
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
        if (negative && !nonZero) {
            return null;
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Integer heightEndOrNull(String text) {
        String t = asciiTrim(text);
        boolean parenthesised = t.startsWith("(") && t.endsWith(")") && t.length() > 2;
        if (parenthesised) {
            t = t.substring(1, t.length() - 1);
        }
        Integer value = heightIntOrNull(t);
        return parenthesised && value != null && value >= 0 ? null : value;
    }

    private static MobRuleList.HeightRange heightOracle(String rawToken) {
        String token = asciiTrim(rawToken);
        int dash;
        if (token.startsWith("(")) {
            int close = token.indexOf(')');
            if (close < 0) {
                return null;
            }
            if (close == token.length() - 1) {
                Integer single = heightEndOrNull(token);
                return single == null ? null : new MobRuleList.HeightRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            dash = token.indexOf('-', 1);
            if (dash < 0) {
                Integer single = heightEndOrNull(token);
                return single == null ? null : new MobRuleList.HeightRange(single, single);
            }
        }
        Integer min = heightEndOrNull(token.substring(0, dash));
        Integer max = heightEndOrNull(token.substring(dash + 1));
        return min == null || max == null ? null
                : new MobRuleList.HeightRange(Math.min(min, max), Math.max(min, max));
    }

    // ---- production through the public parse ----

    private static MobRuleList.Entry entry(String text) {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(text));
        assertEquals(1, rules.entries().size(), text);
        return rules.entries().get(0);
    }

    private static final String[] NUMBERS = {
        "0", "1", "5", "007", "64", "2147483647", "2147483648",
        "00000000000000000005", "+5", "-0", "-5", "5a", "a5", "",
        "\u0665", "\uFF15", "5\u2003", "\u001c5", "5\u001d",
    };

    @Test
    void skinTokensMatchCopyingOracle() {
        int checked = 0;
        List<String> tokens = new ArrayList<>(List.of(NUMBERS));
        for (String a : new String[] {"1", "0", "+1", "007", "2147483648", "\u0661"}) {
            for (String b : new String[] {"3", "1", "0", "-3", "+3", "0003"}) {
                tokens.add(a + "-" + b);
            }
        }
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            List<Integer> expected = skinOracle(token);
            MobRuleList.Entry e = entry("skins.1=" + token + "\n");
            assertEquals(expected == null, e.neverMatches(), "skins token " + token);
            if (expected != null) {
                assertEquals(expected, e.skins(), "skins token " + token);
            }
            checked++;
        }
        assertTrue(checked > 50, "checked " + checked);
    }

    @Test
    void weightTokensMatchCopyingOracle() {
        for (String token : NUMBERS) {
            if (token.isEmpty()) {
                continue;
            }
            Integer expected = plainDigitsOrNull(token);
            MobRuleList.Entry e = entry("skins.1=1\nweights.1=" + token + "\n");
            assertEquals(expected == null, e.neverMatches(), "weight " + token);
            if (expected != null) {
                assertEquals(List.of(expected), e.weights(), "weight " + token);
            }
        }
    }

    @Test
    void heightTokensMatchCopyingOracle() {
        int checked = 0;
        List<String> tokens = new ArrayList<>(List.of(NUMBERS));
        String[] ends = {"0", "64", "-3", "(-3)", "(64)", "(-0)", "+64",
                "2147483647", "-2147483648", "-2147483649", "00064"};
        for (String a : ends) {
            for (String b : ends) {
                tokens.add(a + "-" + b);
            }
        }
        tokens.addAll(List.of("(-3)", "()", "(-3", "-10-20", "64-64", "128-0"));
        for (String token : tokens) {
            if (token.isEmpty()) {
                continue;
            }
            MobRuleList.HeightRange expected = heightOracle(token);
            MobRuleList.Entry e = entry("skins.1=1\nheights.1=" + token + "\n");
            assertEquals(expected == null, e.neverMatches(), "height " + token);
            if (expected != null) {
                assertEquals(List.of(expected), e.heights(), "height " + token);
            }
            checked++;
        }
        assertTrue(checked > 140, "checked " + checked);
    }

    @Test
    void legacyHeightBoundsMatchCopyingOracle() {
        for (String token : NUMBERS) {
            if (token.isEmpty()) {
                continue;
            }
            Integer expected = heightIntOrNull(token);
            MobRuleList.Entry e = entry(
                    "skins.1=1\nminHeight.1=" + token + "\nmaxHeight.1=2147483647\n");
            boolean refused = expected == null;
            assertEquals(refused, e.neverMatches(), "minHeight " + token);
            if (!refused) {
                assertEquals(List.of(new MobRuleList.HeightRange(expected, Integer.MAX_VALUE)),
                        e.heights(), "minHeight " + token);
            }
        }
    }

    @Test
    void canonicalFormsUnchanged() {
        MobRuleList.Entry e = entry(
                "skins.1=1-3\nweights.1=0 5 007\nheights.1=(-3)-64 128\n");
        assertFalse(e.neverMatches());
        assertEquals(List.of(1, 2, 3), e.skins());
        assertEquals(List.of(0, 5, 7), e.weights());
        assertEquals(List.of(new MobRuleList.HeightRange(-3, 64),
                new MobRuleList.HeightRange(128, 128)), e.heights());
        // ASCII-blank biome id still refuses; a differing name still matches an exclusion.
        MobRuleList.Entry excluded = entry("skins.1=1\nbiomes.1=!plains\n");
        assertFalse(excluded.matchesBiome(" \t"));
        assertTrue(excluded.matchesBiome("desert"));
        assertFalse(excluded.matchesBiome("minecraft:plains"));
    }
}
