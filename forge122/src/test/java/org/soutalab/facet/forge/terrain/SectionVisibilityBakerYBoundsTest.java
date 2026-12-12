package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.SectionDesc;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SectionVisibilityBakerYBoundsTest {

    private static WorldSectionSnapshot emptySnapshot() {
        WorldSectionSnapshot snap = new WorldSectionSnapshot();
        snap.fill(0, 0, 0);
        Arrays.fill(snap.skyLight(), (byte) 15);
        Arrays.fill(snap.blockLight(), (byte) 0);
        return snap;
    }

    @Test
    void flatSurfaceSectionBakesTightPaddedYBounds() {
        WorldSectionSnapshot snap = emptySnapshot();
        // Ground blocks only at y=0 and y=1
        snap.states()[WorldSectionSnapshot.index(8, 1, 8)] = 1; // y=0
        snap.states()[WorldSectionSnapshot.index(8, 2, 8)] = 1; // y=1
        long[][] occl = new long[6][(WorldSectionSnapshot.VOLUME + 63) / 64];

        int flags = new SectionVisibilityBaker().bake(snap, occl);
        assertTrue((flags & SectionDesc.FLAG_Y_BOUNDS_BAKED) != 0);
        assertEquals(0, SectionDesc.tightMinY(flags));
        assertEquals(3, SectionDesc.tightMaxY(flags), "y=1 + 1-block pad -> exclusive upper bound 3");
    }

    @Test
    void midAirBlockBakesOneBlockPaddedYBand() {
        WorldSectionSnapshot snap = emptySnapshot();
        snap.states()[WorldSectionSnapshot.index(5, 11, 5)] = 1; // local y=10
        long[][] occl = new long[6][(WorldSectionSnapshot.VOLUME + 63) / 64];

        int flags = new SectionVisibilityBaker().bake(snap, occl);
        assertTrue((flags & SectionDesc.FLAG_Y_BOUNDS_BAKED) != 0);
        assertEquals(9, SectionDesc.tightMinY(flags));
        assertEquals(12, SectionDesc.tightMaxY(flags));
    }

    @Test
    void killSwitchLeavesYBoundsUnbaked() {
        WorldSectionSnapshot snap = emptySnapshot();
        snap.states()[WorldSectionSnapshot.index(8, 1, 8)] = 1; // y=0
        long[][] occl = new long[6][(WorldSectionSnapshot.VOLUME + 63) / 64];

        System.setProperty("facet.debug.probes", "facet.lane1.noTightYBounds=true");
        try {
            int flags = new SectionVisibilityBaker().bake(snap, occl);
            assertFalse((flags & SectionDesc.FLAG_Y_BOUNDS_BAKED) != 0);
            assertEquals(0, SectionDesc.tightMinY(flags));
            assertEquals(16, SectionDesc.tightMaxY(flags));
        } finally {
            System.clearProperty("facet.debug.probes");
        }
    }

    @Test
    void emptyAirSectionFallsBackConservativelyToFullHeight() {
        WorldSectionSnapshot snap = emptySnapshot();
        long[][] occl = new long[6][(WorldSectionSnapshot.VOLUME + 63) / 64];

        int flags = new SectionVisibilityBaker().bake(snap, occl);
        assertFalse((flags & SectionDesc.FLAG_Y_BOUNDS_BAKED) != 0);
        assertEquals(0, SectionDesc.tightMinY(flags));
        assertEquals(16, SectionDesc.tightMaxY(flags));
    }
}
