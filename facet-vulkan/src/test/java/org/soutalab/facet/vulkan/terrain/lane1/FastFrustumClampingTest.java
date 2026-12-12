package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FastFrustumClampingTest {

    private static final FrustumPlanes ALL_OPEN_FRUSTUM = FrustumPlanes.of(new float[]{
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1
    });

    private static SectionGeometryRaw emptyWithFlags(int flags) {
        return new SectionGeometryRaw(
                new int[3][0], new int[3], new short[3][0], false,
                new float[3][0], new int[3][0], new int[3],
                new int[3][0], new int[3][0],
                new float[3][0], new float[3][0], false,
                new short[3][0], new int[3][0], new int[3][0], false,
                null, null, flags);
    }

    @Test
    void straightRayKeepsOpenApertureWhileBentCornerClosesToEmpty() {
        long ap = FastFrustumClamping.FULL;
        for (int x = 1; x <= 6; x++) {
            ap = FastFrustumClamping.clip(ap, x, 0, 0);
            assertNotEquals(FastFrustumClamping.EMPTY, ap,
                    "straight +X ray must remain open at x=" + x);
        }
        // Now bend sharply from (6, 0, 0) to (6, 0, 5): no straight line from origin passes through both.
        long bent = FastFrustumClamping.clip(ap, 6, 0, 5);
        assertEquals(FastFrustumClamping.EMPTY, bent,
                "sharp L-bend far from origin must close angular aperture to EMPTY");
    }

    @Test
    void hullUnionsTwoIndependentPortalPaths() {
        long pathA = FastFrustumClamping.clip(FastFrustumClamping.FULL, 6, 0, 0);
        long pathB = FastFrustumClamping.clip(FastFrustumClamping.FULL, 0, 0, 6);
        long merged = FastFrustumClamping.hull(pathA, pathB);
        assertNotEquals(FastFrustumClamping.EMPTY, FastFrustumClamping.clip(merged, 6, 0, 0));
        assertNotEquals(FastFrustumClamping.EMPTY, FastFrustumClamping.clip(merged, 0, 0, 6));
    }

    @Test
    void mainBfsCullsDeepLShapedCorridorBehindOpaqueWall() {
        TerrainSectionStore store = new TerrainSectionStore(
                new HostSlabSpace(1 << 16),
                new HostSlabSpace(1 << 16),
                new HostSlabSpace(1 << 16));
        int opaque = SectionDesc.FLAG_VISIBILITY_BAKED;
        int open = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED;

        // Fill a 7x3x7 solid block around y=0, then carve an L-shaped corridor at y=0:
        // (0,0,0) -> (1,0,0) -> (2,0,0) -> (3,0,0) -> (4,0,0) -> (5,0,0)
        // then turn +Z: (5,0,1) -> (5,0,2) -> (5,0,3) -> (5,0,4) -> (5,0,5)
        for (int x = 0; x <= 6; x++) {
            for (int y = -1; y <= 1; y++) {
                for (int z = 0; z <= 6; z++) {
                    boolean inCorridor = (y == 0) && ((z == 0 && x <= 5) || (x == 5 && z <= 5));
                    store.uploadRaw(x, y, z, emptyWithFlags(inCorridor ? open : opaque), 1L);
                }
            }
        }

        TerrainSectionStore.SlotView view = store.slotView();
        int straightEndSlot = -1;
        int bentEndSlot = -1;
        for (int i = 0; i < view.activeCount; i++) {
            int slot = view.activeSlots[i];
            int cx = view.sectionCoords[slot * 3];
            int cy = view.sectionCoords[slot * 3 + 1];
            int cz = view.sectionCoords[slot * 3 + 2];
            if (cx == 5 && cy == 0 && cz == 0) straightEndSlot = slot;
            if (cx == 5 && cy == 0 && cz == 5) bentEndSlot = slot;
        }
        assertTrue(straightEndSlot >= 0 && bentEndSlot >= 0);

        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        CameraPose cam = new CameraPose(8.0, 8.0, 8.0, -90f, 0f);
        graph.computeMainVisibility(view, cam, ALL_OPEN_FRUSTUM);

        assertTrue(graph.isMainVisible(straightEndSlot),
                "straight corridor end (5,0,0) must stay visible");
        assertFalse(graph.isMainVisible(bentEndSlot),
                "deep L-bent corridor end (5,0,5) behind opaque wall must be culled by aperture clamping");
    }
}
