package org.soutalab.facet.vulkan.terrain.lane4;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the FACET_LANE4_CENSUS promotion (q-facet-v041-0070): the Lane 4 diagnostics that
 * used to exist only on the F3 overlay must reach the log as one key=value line carrying
 * every field an acceptance leg reads (LEG-LANE4-HOLEFIX-ACCEPT-2026-12-04 section 5
 * reservation), on a startup + periodic cadence.
 */
class Lane4CensusContractTest {

    @Test
    void censusLineCarriesEveryDiagnosticsField() {
        String line = Lane4LodFrontend.censusLine(true, 1234L, 567,
                300, 200, 67,
                89L, 40L, 30L, 19L, 1000L, 25L, 120L, 31L, true);
        assertEquals("[Facet] FACET_LANE4_CENSUS enabled=true frames=1234 tiles=567"
                + " tilesL1=300 tilesL2=200 tilesL3=67"
                + " visibleTiles=89 visibleTilesL1=40 visibleTilesL2=30 visibleTilesL3=19"
                + " opaqueQuads=1000 translucentQuads=25 testedTiles=120"
                + " culledByFarPlane=31 boundLightmapIsReal=true", line);
    }

    @Test
    void censusLineReadsZeroStateAsZeroNotAbsent() {
        String line = Lane4LodFrontend.censusLine(false, 0L, 0,
                0, 0, 0,
                0L, 0L, 0L, 0L, 0L, 0L, 0L, 0L, false);
        assertTrue(line.contains("enabled=false"), line);
        assertTrue(line.contains("tilesL2=0"), line);
        assertTrue(line.contains("visibleTilesL1=0"), line);
        assertTrue(line.contains("opaqueQuads=0"), line);
        assertTrue(line.contains("boundLightmapIsReal=false"), line);
    }

    @Test
    void censusCadenceIsStartupPlusPeriodic() {
        assertTrue(Lane4LodFrontend.censusDue(1L), "first call prints the startup reading");
        assertFalse(Lane4LodFrontend.censusDue(2L));
        assertFalse(Lane4LodFrontend.censusDue(Lane4LodFrontend.CENSUS_INTERVAL_CALLS - 1L));
        assertTrue(Lane4LodFrontend.censusDue(Lane4LodFrontend.CENSUS_INTERVAL_CALLS));
        assertTrue(Lane4LodFrontend.censusDue(Lane4LodFrontend.CENSUS_INTERVAL_CALLS * 2L));
        assertFalse(Lane4LodFrontend.censusDue(Lane4LodFrontend.CENSUS_INTERVAL_CALLS * 2L + 1L));
    }
}
