package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A percent {@code damage=} was trimmed three times per CIT rule
 * parse: once to ask whether it ends in {@code %}, again inside
 * {@code stripPercent}, and a third time on the cut body (the
 * refusal scan repeated the same shape). The one trimmed text now
 * answers the suffix and the body is cut from it in place, with
 * the pre-change triple-trim implementation as oracle: ASCII
 * padding before the {@code %} drops, a control or non-ASCII pad
 * stays an edge, and the percent rulings are unchanged.
 */
class CitRulePercentBodySingleTrimContractTest {

    private static final String ARMOR =
            "type=armor\nitems=minecraft:diamond_chestplate\ntexture=diamond\n";

    /** The pre-change shape: trim, cut the '%', trim the cut. */
    private static String oracle(String raw) {
        String t = asciiTrim(raw);
        return asciiTrim(t.substring(0, t.length() - 1));
    }

    private static String asciiTrim(String s) {
        int lo = 0;
        int hi = s.length();
        while (lo < hi && isAsciiWhitespace(s.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isAsciiWhitespace(s.charAt(hi - 1))) {
            hi--;
        }
        return s.substring(lo, hi);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r'
                || c == 0x0B || c == '\f';
    }

    @Test
    void pinnedPercentBodiesKeepTheirRulings() {
        assertEquals("50", CitRule.stripPercentTrimmed("50%"));
        assertEquals("0-50", CitRule.stripPercentTrimmed("0-50%"));
        assertEquals("50", CitRule.stripPercentTrimmed("50 %"));
        assertEquals("50", CitRule.stripPercentTrimmed("50\t\n%"));
        assertEquals("", CitRule.stripPercentTrimmed("%"));
        assertEquals("50\u0001", CitRule.stripPercentTrimmed("50\u0001%"));
        assertEquals("50\u00A0", CitRule.stripPercentTrimmed("50\u00A0%"));
        assertEquals("10-20 50", CitRule.stripPercentTrimmed("10-20 50%"));
    }

    @Test
    void generatedPercentSpellingsMatchTheTripleTrimOracle() {
        String[] pads = {"", " ", "  ", "\t", "\n", "\r\n", "\u000B", "\f",
                "\u0001", "\u00A0", "\u3000", " \t "};
        String[] bodies = {"0", "50", "0-50", "50-", "10-20 50", "",
                "abc", "-5", "50\u0001", "50\u00A0", "5 5"};
        int checked = 0;
        for (String left : pads) {
            for (String body : bodies) {
                for (String before : pads) {
                    for (String right : pads) {
                        String raw = left + body + before + "%" + right;
                        if (!asciiTrim(raw).endsWith("%")) {
                            continue;
                        }
                        assertEquals(oracle(raw),
                                CitRule.stripPercentTrimmed(asciiTrim(raw)), raw);
                        checked++;
                    }
                }
            }
        }
        assertTrue(checked > 1000, "checked " + checked);
    }

    @Test
    void percentDamageParsesAndRefusesAsBefore() {
        String ok = ARMOR + "damage= 0-50 % \n";
        assertNull(CitRule.refusal(McPatcherProperties.parse(ok)));
        CitRule rule = CitRule.parse(McPatcherProperties.parse(ok), "r");
        assertTrue(rule.damagePercent());
        assertEquals(0, rule.damageMin());
        assertEquals(50, rule.damageMax());
        assertNotNull(CitRule.refusal(
                McPatcherProperties.parse(ARMOR + "damage=0-150%\n")));
        assertNotNull(CitRule.refusal(
                McPatcherProperties.parse(ARMOR + "damage=%\n")));
        assertNotNull(CitRule.refusal(
                McPatcherProperties.parse(ARMOR + "damage=10-20 50%\n")));
    }
}
