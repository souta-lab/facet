package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SectionVisibilityGraphTest {

    private static final FrustumPlanes ALL_OPEN_FRUSTUM = FrustumPlanes.of(new float[]{
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1,
            0, 0, 0, 1
    });

    private static TerrainSectionStore newStore() {
        return new TerrainSectionStore(
                new HostSlabSpace(1 << 16),
                new HostSlabSpace(1 << 16),
                new HostSlabSpace(1 << 16));
    }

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
    void visibilityPairBitsCoverAllFifteenPairsUniquely() {
        int seen = 0;
        for (int a = 0; a < 5; a++) {
            for (int b = a + 1; b < 6; b++) {
                int bit = SectionDesc.visibilityPairBit(a, b);
                assertTrue(bit >= 0 && bit < 15);
                assertEquals(bit, SectionDesc.visibilityPairBit(b, a));
                assertEquals(0, seen & (1 << bit));
                seen |= (1 << bit);
            }
        }
        assertEquals(SectionDesc.VIS_PAIR_MASK, seen);
    }

    @Test
    void mainAndShadowCullSealedUndergroundCaveBehindOpaqueRoof() {
        TerrainSectionStore store = newStore();
        int opaqueFloor = SectionDesc.FLAG_VISIBILITY_BAKED; // visMask=0, skyExposed=false
        int opaqueRoofSky = SectionDesc.FLAG_VISIBILITY_BAKED | SectionDesc.FLAG_SKY_EXPOSED; // visMask=0, skyExposed=true
        int openCave = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED; // open, skyExposed=false

        // Seal a 3x3 column roof at sy=1 around (0,0,0) so (0,0,0) has no open path to sy=2 or sky
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                store.uploadRaw(x, 1, z, emptyWithFlags(opaqueRoofSky), 1L);
                if (x != 0 || z != 0) {
                    store.uploadRaw(x, 0, z, emptyWithFlags(opaqueFloor), 1L);
                }
            }
        }
        store.uploadRaw(0, 0, 0, emptyWithFlags(openCave), 1L);

        TerrainSectionStore.ResidentSnapshot snap = store.snapshot();
        int caveSlot = -1;
        int roofSlot = -1;
        SectionDesc[] descs = snap.descs();
        for (int i = 0; i < descs.length; i++) {
            if (descs[i].sectionX() == 0 && descs[i].sectionY() == 0 && descs[i].sectionZ() == 0) {
                caveSlot = i;
            }
            if (descs[i].sectionX() == 0 && descs[i].sectionY() == 1 && descs[i].sectionZ() == 0) {
                roofSlot = i;
            }
        }
        assertTrue(caveSlot >= 0 && roofSlot >= 0);

        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        CameraPose camAbove = new CameraPose(8.0, 40.0, 8.0, 0f, 20f); // sy = 2
        graph.computeMainVisibility(snap, camAbove, ALL_OPEN_FRUSTUM);
        assertTrue(graph.isMainVisible(roofSlot), "roof directly below camera must be visible");
        assertFalse(graph.isMainVisible(caveSlot), "sealed underground cave must be main-culled");

        graph.computeShadowVisibility(snap);
        assertTrue(graph.isShadowVisible(roofSlot), "sky-exposed roof must be shadow-visible");
        assertFalse(graph.isShadowVisible(caveSlot), "sealed underground cave must be shadow-culled");
    }

    @Test
    void shadowKeepsOceanFloorUnderTransparentWater() {
        TerrainSectionStore store = newStore();
        int waterSurface = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED | SectionDesc.FLAG_SKY_EXPOSED;
        int deepOceanFloor = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED; // skyLight=0 under deep water

        store.uploadRaw(0, 3, 0, emptyWithFlags(waterSurface), 1L);
        store.uploadRaw(0, 2, 0, emptyWithFlags(deepOceanFloor), 1L);

        TerrainSectionStore.ResidentSnapshot snap = store.snapshot();
        int floorSlot = snap.descs()[0].sectionY() == 2 ? 0 : 1;

        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        graph.computeShadowVisibility(snap);
        assertTrue(graph.isShadowVisible(floorSlot),
                "deep ocean floor reachable through transparent water must remain shadow-visible");
    }

    @Test
    void removedSectionCellIsClearedOnNextGeneration() {
        TerrainSectionStore store = newStore();
        int opaqueFloor = SectionDesc.FLAG_VISIBILITY_BAKED;
        int opaqueRoofSky = SectionDesc.FLAG_VISIBILITY_BAKED | SectionDesc.FLAG_SKY_EXPOSED;
        int openCave = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED;

        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                store.uploadRaw(x, 1, z, emptyWithFlags(opaqueRoofSky), 1L);
                if (x != 0 || z != 0) {
                    store.uploadRaw(x, 0, z, emptyWithFlags(opaqueFloor), 1L);
                }
            }
        }
        store.uploadRaw(0, 0, 0, emptyWithFlags(openCave), 1L);

        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        CameraPose camAbove = new CameraPose(8.0, 40.0, 8.0, 0f, 20f);
        TerrainSectionStore.ResidentSnapshot gen1 = store.snapshot();
        int caveSlotGen1 = slotOf(gen1, 0, 0, 0);
        graph.computeMainVisibility(gen1, camAbove, ALL_OPEN_FRUSTUM);
        assertFalse(graph.isMainVisible(caveSlotGen1), "sealed cave must be culled at gen 1");

        // Removing the roof centre must clear its cell on the next grid rebuild: if the stale
        // opaque flags survived, the cave below would stay culled forever.
        assertTrue(store.remove(0, 1, 0, 1L));
        TerrainSectionStore.ResidentSnapshot gen2 = store.snapshot();
        int caveSlotGen2 = slotOf(gen2, 0, 0, 0);
        graph.computeMainVisibility(gen2, camAbove, ALL_OPEN_FRUSTUM);
        assertTrue(graph.isMainVisible(caveSlotGen2),
                "cave must become visible once the removed roof cell no longer blocks propagation");
        graph.computeShadowVisibility(gen2);
        assertTrue(graph.isShadowVisible(caveSlotGen2),
                "cave must become shadow-visible once the removed roof cell is cleared");
    }

    @Test
    void snapshotThenSlotViewSwitchRebuildsConsistentGrid() {
        TerrainSectionStore store = newStore();
        int opaqueRoofSky = SectionDesc.FLAG_VISIBILITY_BAKED | SectionDesc.FLAG_SKY_EXPOSED;
        int openCave = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED;
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                store.uploadRaw(x, 1, z, emptyWithFlags(opaqueRoofSky), 1L);
                if (x != 0 || z != 0) {
                    store.uploadRaw(x, 0, z, emptyWithFlags(SectionDesc.FLAG_VISIBILITY_BAKED), 1L);
                }
            }
        }
        store.uploadRaw(0, 0, 0, emptyWithFlags(openCave), 1L);

        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        CameraPose camAbove = new CameraPose(8.0, 40.0, 8.0, 0f, 20f);
        TerrainSectionStore.ResidentSnapshot snap = store.snapshot();
        graph.computeMainVisibility(snap, camAbove, ALL_OPEN_FRUSTUM);
        assertFalse(graph.isMainVisible(slotOf(snap, 0, 0, 0)), "sealed cave culled via snapshot");

        // Same generation number, other variant: the grid must rebuild (variant flag differs)
        // and produce the same verdicts against the stable slot indices.
        TerrainSectionStore.SlotView view = store.slotView();
        graph.computeMainVisibility(view, camAbove, ALL_OPEN_FRUSTUM);
        assertTrue(graph.isMainVisible(slotOf(view, 0, 1, 0)), "roof visible via SlotView");
        assertFalse(graph.isMainVisible(slotOf(view, 0, 0, 0)), "sealed cave culled via SlotView");
    }

    @Test
    void mainResultSlotIndexedTracksQueryFormAndStoreSlotOf() {
        // q-facet-v040-1105: the LOD near-overlap mask asks "presented, not resident"
        // by stable slot, so the graph must say when its cached bits are slot-indexed
        // and the store must resolve coordinates to that slot.
        TerrainSectionStore store = newStore();
        int opaqueRoofSky = SectionDesc.FLAG_VISIBILITY_BAKED | SectionDesc.FLAG_SKY_EXPOSED;
        store.uploadRaw(0, 1, 0, emptyWithFlags(opaqueRoofSky), 1L);

        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        assertFalse(graph.mainResultSlotIndexed(), "no main query yet");
        assertEquals(-1, store.slotOf(9, 9, 9), "non-resident section has no slot");
        int slot = store.slotOf(0, 1, 0);
        assertTrue(slot >= 0, "resident section resolves to its stable slot");

        CameraPose camAbove = new CameraPose(8.0, 40.0, 8.0, 0f, 20f);
        graph.computeMainVisibility(store.snapshot(), camAbove, ALL_OPEN_FRUSTUM);
        assertFalse(graph.mainResultSlotIndexed(),
                "snapshot-form bits are snapshot-indexed, not slot-indexed");

        graph.computeMainVisibility(store.slotView(), camAbove, ALL_OPEN_FRUSTUM);
        assertTrue(graph.mainResultSlotIndexed(), "SlotView-form bits are slot-indexed");
        assertTrue(graph.isMainVisible(slot), "roof below camera presented via its slot");
    }

    private static int slotOf(TerrainSectionStore.ResidentSnapshot snap, int sx, int sy, int sz) {
        SectionDesc[] descs = snap.descs();
        for (int i = 0; i < descs.length; i++) {
            if (descs[i].sectionX() == sx && descs[i].sectionY() == sy && descs[i].sectionZ() == sz) {
                return i;
            }
        }
        throw new AssertionError("section not in snapshot: " + sx + "," + sy + "," + sz);
    }

    private static int slotOf(TerrainSectionStore.SlotView view, int sx, int sy, int sz) {
        for (int idx = 0; idx < view.activeCount; idx++) {
            int slot = view.activeSlots[idx];
            int cBase = slot * 3;
            if (view.sectionCoords[cBase] == sx && view.sectionCoords[cBase + 1] == sy
                    && view.sectionCoords[cBase + 2] == sz) {
                return slot;
            }
        }
        throw new AssertionError("section not in SlotView: " + sx + "," + sy + "," + sz);
    }

    @Test
    void unbakedDescriptorsStayConservativelyVisible() {
        TerrainSectionStore store = newStore();
        store.uploadRaw(0, 0, 0, emptyWithFlags(0), 1L);
        store.uploadRaw(0, 1, 0, emptyWithFlags(0), 1L);

        TerrainSectionStore.ResidentSnapshot snap = store.snapshot();
        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        graph.computeMainVisibility(snap, new CameraPose(8.0, 40.0, 8.0, 0f, 0f), ALL_OPEN_FRUSTUM);
        graph.computeShadowVisibility(snap);
        for (int i = 0; i < snap.descs().length; i++) {
            assertTrue(graph.isMainVisible(i));
            assertTrue(graph.isShadowVisible(i));
        }
    }

    @Test
    void towardLightDirectionsAndNonDominantAxesMaskMatchLightVector() {
        // Overhead sun: toward light is +Y (0, 1, 0).
        int overheadDirs = SectionVisibilityGraph.towardLightDirections(0f, 1f, 0f);
        assertTrue((overheadDirs & (1 << 1)) != 0, "UP must be enabled");
        assertEquals(0, overheadDirs & (1 << 0), "DOWN must be disabled");
        // X and Z are non-dominant (bits 2 and 1), Y is dominant (bit 0 clear).
        assertEquals(0b110, SectionVisibilityGraph.nonDominantAxesMask(0f, 1f, 0f));

        // Angled sun (+X, +Y, 0) with Y strictly dominant over X.
        int angledDirs = SectionVisibilityGraph.towardLightDirections(0.5f, 0.866f, 0f);
        assertTrue((angledDirs & (1 << 1)) != 0 && (angledDirs & (1 << 5)) != 0);
        assertEquals(0, angledDirs & (1 << 0));
        assertEquals(0, angledDirs & (1 << 4));
        assertEquals(0b110, SectionVisibilityGraph.nonDominantAxesMask(0.5f, 0.866f, 0f));

        // Diagonal tie (+X == +Y): neither X nor Y is strictly non-dominant, only Z (bit 1) is.
        assertEquals(0b010, SectionVisibilityGraph.nonDominantAxesMask(0.7071f, 0.7071f, 0f));
    }

    @Test
    void receiverShadowReachesFloatingIslandOverGroundAndCullsAboveSealedCave() {
        TerrainSectionStore store = newStore();
        int opaqueBaked = SectionDesc.FLAG_VISIBILITY_BAKED;
        int openBaked = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED;

        // Column x=0: ground at sy=0 (opaque), air at sy=1 (not uploaded), floating island at sy=2 (opaque).
        store.uploadRaw(0, 0, 0, emptyWithFlags(opaqueBaked), 1L);
        store.uploadRaw(0, 2, 0, emptyWithFlags(opaqueBaked), 1L);

        // Column x=4: camera inside open cave at (4,0,0), double opaque overburden at sy=1 and sy=2,
        // surface structure at sy=3.
        store.uploadRaw(4, 0, 0, emptyWithFlags(openBaked), 1L);
        store.uploadRaw(4, 1, 0, emptyWithFlags(opaqueBaked), 1L);
        store.uploadRaw(4, 2, 0, emptyWithFlags(opaqueBaked), 1L);
        store.uploadRaw(4, 3, 0, emptyWithFlags(opaqueBaked), 1L);

        TerrainSectionStore.SlotView view = store.slotView();
        int groundSlot = slotOf(view, 0, 0, 0);
        int islandSlot = slotOf(view, 0, 2, 0);
        int caveOverburden2 = slotOf(view, 4, 2, 0);
        int caveSurface3 = slotOf(view, 4, 3, 0);

        // Sun straight overhead: shadow camera looks straight down (pitch = +90 -> forward = (0,-1,0), towardLight = (0,+1,0)).
        CameraPose overheadShadow = new CameraPose(8.0, 200.0, 8.0, 0f, 90f);

        // Case A: camera outdoors at (0, 1, 0) looking at ground (0, 0, 0).
        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        CameraPose outdoorCam = new CameraPose(8.0, 24.0, 8.0, 0f, 0f);
        graph.computeShadowVisibility(view, outdoorCam, ALL_OPEN_FRUSTUM, overheadShadow);
        assertTrue(graph.isShadowVisible(groundSlot), "visible ground must be shadow-visible");
        assertTrue(graph.isShadowVisible(islandSlot),
                "floating island directly toward light above visible ground must stay a caster");

        long epochAfterFirst = graph.shadowCacheEpoch();
        graph.computeShadowVisibility(view, outdoorCam, ALL_OPEN_FRUSTUM, overheadShadow);
        assertEquals(epochAfterFirst, graph.shadowCacheEpoch(),
                "steady frame must hit receiver shadow visibility cache");

        // Case B: camera sealed inside cave at (4, 0, 0), surrounded horizontally by opaque walls.
        TerrainSectionStore caveStore = newStore();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) {
                    caveStore.uploadRaw(dx, 0, dz, emptyWithFlags(opaqueBaked), 1L);
                }
                caveStore.uploadRaw(dx, 1, dz, emptyWithFlags(opaqueBaked), 1L);
                caveStore.uploadRaw(dx, 2, dz, emptyWithFlags(opaqueBaked), 1L);
            }
        }
        caveStore.uploadRaw(0, 0, 0, emptyWithFlags(openBaked), 1L);
        caveStore.uploadRaw(0, 3, 0, emptyWithFlags(opaqueBaked), 1L);

        TerrainSectionStore.SlotView caveView = caveStore.slotView();
        int overburdenSlot = slotOf(caveView, 0, 2, 0);
        int surfaceSlot = slotOf(caveView, 0, 3, 0);
        SectionVisibilityGraph caveGraph = new SectionVisibilityGraph();
        CameraPose caveCam = new CameraPose(8.0, 8.0, 8.0, 0f, 0f);
        caveGraph.computeShadowVisibility(caveView, caveCam, ALL_OPEN_FRUSTUM, overheadShadow);
        assertTrue(caveGraph.isShadowVisible(overburdenSlot),
                "blocker directly above visible ceiling stays conservatively marked as caster");
        assertFalse(caveGraph.isShadowVisible(surfaceSlot),
                "surface section behind opaque overburden must be culled from shadow pass");
    }
}
