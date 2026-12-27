package org.soutalab.facet.impl;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

/**
 * Frame-release exclusion tokens read from comma-segment bounds: written order and duplicates
 * kept, empty segments skipped wherever they sit, ASCII pads trimmed, and control/Unicode pads
 * kept on their token (token whitespace is ASCII), exactly as the split-plus-trim ruling did.
 */
class FacetFrameReleaseExcludedBoundsContractTest {

    @Test
    void tokensKeepWrittenOrderAndDuplicates() {
        assertArrayEquals(new String[] {"zombie", "skeleton", "zombie"},
                FacetFrameRelease.parseExcluded("zombie,skeleton,zombie"));
    }

    @Test
    void emptySegmentsAreSkippedWhereverTheySit() {
        assertArrayEquals(new String[0], FacetFrameRelease.parseExcluded(""));
        assertArrayEquals(new String[0], FacetFrameRelease.parseExcluded(",,,"));
        assertArrayEquals(new String[] {"zombie", "skeleton"},
                FacetFrameRelease.parseExcluded(",zombie,,skeleton,"));
        assertArrayEquals(new String[0], FacetFrameRelease.parseExcluded(" \t,\r\n"));
    }

    @Test
    void asciiPadsTrimAndOtherPadsStay() {
        assertArrayEquals(new String[] {"zombie", "skeleton"},
                FacetFrameRelease.parseExcluded(" \tzombie\r\n,\u000bskeleton\f"));
        assertArrayEquals(new String[] {"\u001czombie", "\u2003skeleton\u00a0"},
                FacetFrameRelease.parseExcluded("\u001czombie,\u2003skeleton\u00a0"));
        assertArrayEquals(new String[] {"iron golem"},
                FacetFrameRelease.parseExcluded(" iron golem "));
    }
}
