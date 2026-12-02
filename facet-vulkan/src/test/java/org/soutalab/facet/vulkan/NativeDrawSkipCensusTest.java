package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DP-02/DP-03's census: native-draw skips are counted at the draw entry, split by cause.
 * <p>
 * The split is the point: a stalled skip is the device-loss degraded state (the renderer is being
 * rebuilt), a refused skip is a live backend declining retained geometry - the case that used to throw
 * out of {@code FacetNativeDraw} into uncaught callers. Neither population is
 * {@code stalledGeometryDrops}, which counts accepted batches dropped at flush time.
 */
class NativeDrawSkipCensusTest {

    @Test
    void stalledAndRefusedAreCountedApart() {
        long stalled = NativeDrawSkipCensus.stalledSkips();
        long refused = NativeDrawSkipCensus.refusedSkips();
        NativeDrawSkipCensus.noteStalledSkip();
        NativeDrawSkipCensus.noteRefusedSkip();
        NativeDrawSkipCensus.noteRefusedSkip();
        assertEquals(stalled + 1, NativeDrawSkipCensus.stalledSkips(), "stalled");
        assertEquals(refused + 2, NativeDrawSkipCensus.refusedSkips(), "refused");
    }

    @Test
    void summaryNamesBothCauses() {
        String summary = NativeDrawSkipCensus.summary();
        assertTrue(summary.contains("stalled=" + NativeDrawSkipCensus.stalledSkips()), summary);
        assertTrue(summary.contains("refused=" + NativeDrawSkipCensus.refusedSkips()), summary);
    }

    /** DP-02's exit is not a skip: an excursion is a refused draw the Lane 3 converter drew instead. */
    @Test
    void excursionsAreCountedApartFromTheSkips() {
        long excursions = NativeDrawSkipCensus.excursions();
        long refused = NativeDrawSkipCensus.refusedSkips();
        NativeDrawSkipCensus.noteExcursion();
        assertEquals(excursions + 1, NativeDrawSkipCensus.excursions(), "excursions");
        assertEquals(refused, NativeDrawSkipCensus.refusedSkips(),
                "an excursion must not inflate the refused-and-dropped tally");
    }

    @Test
    void summaryNamesTheExcursions() {
        String summary = NativeDrawSkipCensus.summary();
        assertTrue(summary.contains("excursions=" + NativeDrawSkipCensus.excursions()), summary);
    }

    /**
     * No backend installed at all is its own population: it is neither a live backend declining
     * (refused) nor a device loss (stalled), and a leg reading the summary has to be able to tell
     * "no renderer existed" apart from both.
     */
    @Test
    void noBackendIsCountedApart() {
        long noBackend = NativeDrawSkipCensus.noBackendSkips();
        long stalled = NativeDrawSkipCensus.stalledSkips();
        long refused = NativeDrawSkipCensus.refusedSkips();
        NativeDrawSkipCensus.noteNoBackendSkip();
        assertEquals(noBackend + 1, NativeDrawSkipCensus.noBackendSkips(), "noBackend");
        assertEquals(stalled, NativeDrawSkipCensus.stalledSkips(),
                "a no-backend skip must not inflate the stalled tally");
        assertEquals(refused, NativeDrawSkipCensus.refusedSkips(),
                "a no-backend skip must not inflate the refused tally");
    }

    @Test
    void summaryNamesTheNoBackendSkips() {
        String summary = NativeDrawSkipCensus.summary();
        assertTrue(summary.contains("noBackend=" + NativeDrawSkipCensus.noBackendSkips()), summary);
    }
}
