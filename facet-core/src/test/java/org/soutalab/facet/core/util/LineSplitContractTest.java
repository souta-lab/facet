package org.soutalab.facet.core.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import org.junit.jupiter.api.Test;

/**
 * The shared universal line split. One break set (the regex
 * {@code \R} set: CRLF as one break, or LF, VT, FF, CR, NEL, LS, PS)
 * with the two trailing rulings callers actually use, named instead
 * of re-derived per caller: drop trailing empty lines exactly as
 * {@code String.split} with limit 0 did, or keep them exactly as a
 * {@code -1} limit split did. Inner empty lines stay under both, and
 * the LF-only fast path must rule identically to the universal scan
 * it bypasses, including past the small-source threshold.
 */
class LineSplitContractTest {

    private static final String PAD =
        "padding shader source line to cross the small threshold;\n"
            + "padding shader source line to cross the small threshold;\n"
            + "padding shader source line to cross the small threshold;\n";

    @Test
    void everyUniversalBreakSplitsAndCrlfIsOneBreak() {
        for (String br : new String[] {"\n", "\r\n", "\r", "\u000b", "\f", "\u0085", "\u2028", "\u2029"}) {
            assertArrayEquals(new String[] {"a", "b"}, LineSplit.splitUniversalDropTrailing("a" + br + "b"));
            assertArrayEquals(new String[] {"a", "b"}, LineSplit.splitUniversalKeepTrailing("a" + br + "b"));
        }
        // A tab or a Unicode space is not a line break.
        assertArrayEquals(new String[] {"a\tb\u2003c"}, LineSplit.splitUniversalDropTrailing("a\tb\u2003c"));
        assertArrayEquals(new String[] {"a\tb\u2003c"}, LineSplit.splitUniversalKeepTrailing("a\tb\u2003c"));
    }

    @Test
    void trailingRulingsDifferOnlyAtTheTail() {
        assertArrayEquals(new String[] {""}, LineSplit.splitUniversalDropTrailing(""));
        assertArrayEquals(new String[] {""}, LineSplit.splitUniversalKeepTrailing(""));
        assertArrayEquals(new String[] {"a"}, LineSplit.splitUniversalDropTrailing("a\n\n"));
        assertArrayEquals(new String[] {"a", "", ""}, LineSplit.splitUniversalKeepTrailing("a\n\n"));
        assertArrayEquals(new String[0], LineSplit.splitUniversalDropTrailing("\n\n"));
        assertArrayEquals(new String[] {"", "", ""}, LineSplit.splitUniversalKeepTrailing("\n\n"));
        assertArrayEquals(new String[0], LineSplit.splitUniversalDropTrailing("\r\n\u2028"));
        assertArrayEquals(new String[] {"", "", ""}, LineSplit.splitUniversalKeepTrailing("\r\n\u2028"));
        // Inner empties stay under both rulings.
        assertArrayEquals(new String[] {"a", "", "b"}, LineSplit.splitUniversalDropTrailing("a\n\nb"));
        assertArrayEquals(new String[] {"a", "", "b"}, LineSplit.splitUniversalKeepTrailing("a\n\nb"));
        assertArrayEquals(new String[] {"", "a"}, LineSplit.splitUniversalDropTrailing("\na"));
        assertArrayEquals(new String[] {"", "a"}, LineSplit.splitUniversalKeepTrailing("\na"));
    }

    @Test
    void lfFastPathRulesLikeTheUniversalScan() {
        // Past the small-source threshold, so the indexOf walk runs:
        // blank runs, trailing blanks and a missing final newline.
        String[] padLines = PAD.split("\n", -1);
        assertArrayEquals(
            new String[] {padLines[0], padLines[1], padLines[2], "", "", "tail"},
            LineSplit.splitUniversalDropTrailing(PAD + "\n\ntail"));
        assertArrayEquals(
            new String[] {padLines[0], padLines[1], padLines[2], "", "", "tail", "", ""},
            LineSplit.splitUniversalKeepTrailing(PAD + "\n\ntail\n\n"));
        assertArrayEquals(
            new String[] {padLines[0], padLines[1], padLines[2]},
            LineSplit.splitUniversalDropTrailing(PAD + "\n\n\n"));
        // An exotic break late in a long source still splits there.
        assertArrayEquals(
            new String[] {padLines[0], padLines[1], padLines[2], "a", "b"},
            LineSplit.splitUniversalDropTrailing(PAD + "a\u2028b"));
        assertArrayEquals(
            new String[] {padLines[0], padLines[1], padLines[2], "a", "b", ""},
            LineSplit.splitUniversalKeepTrailing(PAD + "a\r\nb\r\n"));
    }
}
