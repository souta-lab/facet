package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The BH16-1 contracts: the refresh interval the pacing paths pace to is no longer latched
 * for the process lifetime. The re-query decision is pinned behaviourally on the pure
 * boundary; the wiring - the window's display, the primary fallback, the latch field's
 * removal - is pinned by source, because the query itself needs an SDL window a CPU-only
 * test does not have.
 * <p>
 * Issue #451 conversion: the recheck decision executes over its full boundary
 * table; the SDL display wiring remains a documented structural pin (AGENTS.md:
 * the query seat needs a live SDL window).
 */
class PacingRefreshRecheckTest {

    private static final String PACING =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    @Test
    void theFirstQueryIsAlwaysDue() {
        assertTrue(FacetFramePacing.facet$refreshRecheckDue(0L, 0L),
                "never queried: the first query is due at once");
        assertTrue(FacetFramePacing.facet$refreshRecheckDue(0L, 987_654_321L),
                "never queried: due whatever the clock says");
    }

    @Test
    void aQueryInsideTheCadenceStandsDown() {
        long last = 1_000_000_000L;
        assertFalse(FacetFramePacing.facet$refreshRecheckDue(last, last),
                "the instant of the last query is not due again");
        assertFalse(FacetFramePacing.facet$refreshRecheckDue(last,
                        last + FacetFramePacing.REFRESH_RECHECK_NANOS - 1L),
                "one nanosecond short of the cadence is not due");
    }

    @Test
    void aQueryAtTheCadenceIsDue() {
        long last = 1_000_000_000L;
        assertTrue(FacetFramePacing.facet$refreshRecheckDue(last,
                        last + FacetFramePacing.REFRESH_RECHECK_NANOS),
                "at the cadence the interval is re-queried");
        assertTrue(FacetFramePacing.facet$refreshRecheckDue(last,
                        last + 60L * FacetFramePacing.REFRESH_RECHECK_NANOS),
                "long past the cadence the interval is re-queried");
    }

    @Test
    void theCadenceIsCoarse() {
        assertEquals(1_000_000_000L, FacetFramePacing.REFRESH_RECHECK_NANOS,
                "the re-check cadence is one second: far off the per-frame path, close enough"
                        + " to follow a window move or a display mode change");
    }

    @Test
    void aRegressingClockDoesNotForceARequery() {
        long last = 5_000_000_000L;
        assertFalse(FacetFramePacing.facet$refreshRecheckDue(last, last - 1L),
                "a clock reading before the last query is inside the cadence, not past it");
        assertFalse(FacetFramePacing.facet$refreshRecheckDue(last, 1L),
                "a near-zero clock after a real query stands down rather than spinning the query");
        assertTrue(FacetFramePacing.facet$refreshRecheckDue(last,
                        last + FacetFramePacing.REFRESH_RECHECK_NANOS + 1L),
                "one nanosecond past the cadence is due, not only the exact boundary");
    }

    @Test
    void theRecheckConsultsTheWindowsDisplayWithAPrimaryFallback() throws IOException {
        String source = read(PACING);
        assertTrue(source.contains("facet$refreshRecheckDue(lastRefreshQueryNanos, now)"),
                "the interval query is gated on the recheck decision");
        assertTrue(source.contains("SDL_GetDisplayForWindow"),
                "the window's own display is asked, so a move to another panel re-paces");
        assertTrue(source.contains("SDL_GetPrimaryDisplay()"),
                "the primary display remains the fallback when no window names one");
        assertFalse(source.contains("refreshQueried"),
                "the query-once latch field is gone");
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
