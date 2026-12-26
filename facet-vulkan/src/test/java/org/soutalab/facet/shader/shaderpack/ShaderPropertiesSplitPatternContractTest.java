package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

// Perf seat 167 (#1822): the seven split sites asciiSplit does not
// cover (weather and texture. values, the variable./uniform. pass
// names, the whitespaced lists and texture definitions) split on
// two constant texts through inline String.split, recompiling those
// patterns for every directive value on pack load. Both patterns
// now compile once as static finals shared through splitWhitespace,
// splitDot and splitDotKeepTrailing. These rows pin the exact
// String.split ruling each helper must keep: limit 0 drops trailing
// empties, limit -1 keeps them (so variable.float.foo. still refuses
// by arity instead of aliasing foo), and Unicode whitespace stays
// content on these sites, unlike asciiSplit's refusal.
// Perf seat 396 (#1822): the texture. sampler name kept only the
// first dot segment but split the whole name to read element 0;
// firstDotSegment scans in place and must keep that ruling exactly,
// including the all-dots name whose split is empty and threw.
class ShaderPropertiesSplitPatternContractTest {

    @Test
    void patternsKeepTheInlineTexts() {
        assertEquals("\\s+", ShaderProperties.WHITESPACE_SPLIT_PATTERN.pattern());
        assertEquals("\\.", ShaderProperties.DOT_SPLIT_PATTERN.pattern());
    }

    @Test
    void whitespaceSplitKeepsLimitZeroRuling() {
        assertArrayEquals(new String[] {"true", "false"},
                ShaderProperties.splitWhitespace("true false"));
        // Every ASCII whitespace character separates, in any run.
        assertArrayEquals(new String[] {"a", "b", "c", "d", "e", "f", "g"},
                ShaderProperties.splitWhitespace("a\tb\rc\nd\u000be\ff \t g"));
        // Leading whitespace yields a leading empty token, trailing
        // whitespace drops: the sites strip first, and the
        // whitespaced-list site drops empties itself.
        assertArrayEquals(new String[] {"", "a"},
                ShaderProperties.splitWhitespace(" a"));
        assertArrayEquals(new String[] {"a"},
                ShaderProperties.splitWhitespace("a "));
        assertArrayEquals(new String[] {""},
                ShaderProperties.splitWhitespace(""));
        assertArrayEquals(new String[0],
                ShaderProperties.splitWhitespace(" \t\r\n\u000b\f "));
        // Unicode whitespace is content here, not a separator and
        // not a refusal: em space and no-break space stay in token.
        assertArrayEquals(new String[] {"a\u2003b", "c\u00a0d"},
                ShaderProperties.splitWhitespace("a\u2003b c\u00a0d"));
    }

    @Test
    void firstDotSegmentKeepsSplitElementZeroRuling() {
        // The texture. sampler name takes the first segment only:
        // exactly splitDot(name)[0] under the old limit-0 split.
        String dotless = "colortex0";
        assertSame(dotless, ShaderProperties.firstDotSegment(dotless));
        assertEquals("foo", ShaderProperties.firstDotSegment("foo.bar"));
        assertEquals("foo", ShaderProperties.firstDotSegment("foo."));
        assertEquals("foo", ShaderProperties.firstDotSegment("foo.bar.baz"));
        assertEquals("", ShaderProperties.firstDotSegment(".foo"));
        assertEquals("", ShaderProperties.firstDotSegment("..foo"));
        assertEquals("", ShaderProperties.firstDotSegment(""));
        assertEquals("a", ShaderProperties.firstDotSegment("a..b"));
        // An all-dots name split to the empty array, so element 0
        // threw; the scan preserves that instead of inventing an
        // empty sampler name the slash/whitespace refusal below
        // would then have to judge.
        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> ShaderProperties.firstDotSegment("."));
        assertThrows(ArrayIndexOutOfBoundsException.class,
                () -> ShaderProperties.firstDotSegment("..."));
    }

    @Test
    void dotSplitKeepTrailingKeepsEmptySegments() {
        // The variable./uniform. arity check relies on the kept
        // trailing empty: float.foo. is three segments, not two.
        assertArrayEquals(new String[] {"float", "foo"},
                ShaderProperties.splitDotKeepTrailing("float.foo"));
        assertArrayEquals(new String[] {"float", "foo", ""},
                ShaderProperties.splitDotKeepTrailing("float.foo."));
        assertArrayEquals(new String[] {"float", ""},
                ShaderProperties.splitDotKeepTrailing("float."));
        assertArrayEquals(new String[] {"", "foo"},
                ShaderProperties.splitDotKeepTrailing(".foo"));
        assertArrayEquals(new String[] {""},
                ShaderProperties.splitDotKeepTrailing(""));
        assertArrayEquals(new String[] {"", ""},
                ShaderProperties.splitDotKeepTrailing("."));
        assertArrayEquals(new String[] {"a", "", "b"},
                ShaderProperties.splitDotKeepTrailing("a..b"));
    }
}
