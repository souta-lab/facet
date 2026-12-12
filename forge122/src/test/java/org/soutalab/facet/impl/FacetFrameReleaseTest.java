package org.soutalab.facet.impl;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FacetFrameReleaseTest {
    @Test
    void incompleteAnimationIsExcludedInsteadOfReleasingAPartialCount() {
        assertEquals(-1L, FacetFrameRelease.frameBytes(20, index -> {
            if (index == 19) throw new IllegalArgumentException("invalid frameindex 19");
            return new int[][] {new int[8]};
        }));
    }

    @Test
    void sparseSpritesCountAllPresentMipLevels() {
        assertEquals(20L, FacetFrameRelease.frameBytes(2, index ->
                index == 0 ? null : new int[][] {new int[4], null, new int[1]}));
        assertThrows(AssertionError.class, () -> FacetFrameRelease.frameBytes(1, i -> {
            throw new AssertionError("unexpected failure");
        }));
    }
}
