package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The pure verdict of the q-facet-v040-0906 draw-sample audit: a descriptor
 * tuple that was written for the handed tuple matches; a generation (key)
 * moving behind a standing view handle with no rewrite is the stale form the
 * view-keyed rewrite check cannot see; a view moving with no rewrite is the
 * coarser stale form.
 */
class DrawSampleAuditTest {

    private static final long[] WRITTEN = {0xA1, 0xA2, 0xB1, 0xB2};

    @Test
    void aRewriteAlwaysCountsAsWrite() {
        assertEquals("WRITE", DrawSampleAudit.classify(true, WRITTEN, 1, 2, 3, 4, true));
        assertEquals("WRITE", DrawSampleAudit.classify(false, WRITTEN, 0xA1, 0xA2, 0xB1, 0xB2, true));
    }

    @Test
    void theStandingTupleMatches() {
        assertEquals("MATCH", DrawSampleAudit.classify(true, WRITTEN, 0xA1, 0xA2, 0xB1, 0xB2, false));
    }

    @Test
    void aGenerationMovingBehindAStandingViewIsStaleKeyOnly() {
        // Light map view stands, its generation (key) moved, no rewrite ran.
        assertEquals("STALE_KEY_ONLY",
                DrawSampleAudit.classify(true, WRITTEN, 0xA1, 0xA2, 0xB1, 0xB3, false));
        // Same for the atlas key.
        assertEquals("STALE_KEY_ONLY",
                DrawSampleAudit.classify(true, WRITTEN, 0xA1, 0xA3, 0xB1, 0xB2, false));
    }

    @Test
    void aViewMovingWithNoRewriteIsStaleView() {
        assertEquals("STALE_VIEW",
                DrawSampleAudit.classify(true, WRITTEN, 0xA1, 0xA2, 0xB9, 0xB2, false));
        assertEquals("STALE_VIEW",
                DrawSampleAudit.classify(false, WRITTEN, 0xA1, 0xA2, 0xB1, 0xB2, false));
    }
}
