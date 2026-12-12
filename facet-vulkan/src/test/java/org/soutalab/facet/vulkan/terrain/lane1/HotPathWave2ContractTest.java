package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HotPathWave2ContractTest {

    private static FrustumPlanes forwardFrustum() {
        return FrustumPlanes.of(new float[] {
                0.70710677f, 0.0f, -0.70710677f, 0.0f,
                -0.70710677f, 0.0f, -0.70710677f, 0.0f,
                0.0f, 0.70710677f, -0.70710677f, 0.0f,
                0.0f, -0.70710677f, -0.70710677f, 0.0f,
                0.0f, 0.0f, -1.0f, -0.5f,
                0.0f, 0.0f, 1.0f, 1024.0f
        });
    }

    @Test
    void openAddressedRegionVerdictTableHandlesGrowthAndMatchesClassifyRegion() throws Exception {
        TerrainDrawStage stage = new TerrainDrawStage(null, null, null);
        Method begin = TerrainDrawStage.class.getDeclaredMethod("beginRegionVerdictBuild");
        begin.setAccessible(true);
        Method lookup = TerrainDrawStage.class.getDeclaredMethod(
                "regionVerdict", long.class, FrustumPlanes.class, CameraPose.class,
                int.class, int.class, int.class);
        lookup.setAccessible(true);

        FrustumPlanes frustum = forwardFrustum();
        CameraPose pose = new CameraPose(8.0, 64.0, 8.0, 0f, 0f);
        begin.invoke(stage);

        int count = 0;
        for (int rx = -4; rx <= 4; rx++) {
            for (int ry = 0; ry <= 1; ry++) {
                for (int rz = -5; rz <= 2; rz++) {
                    int sx = rx * 8 + 3;
                    int sy = ry * 4 + 1;
                    int sz = rz * 8 + 2;
                    long key = RegionSlotAllocator.regionKey(sx, sy, sz);
                    byte expected = (byte) TerrainCullStage.classifyRegion(
                            frustum, pose, rx * 8, ry * 4, rz * 8);
                    byte actual = (byte) lookup.invoke(stage, key, frustum, pose, sx, sy, sz);
                    assertEquals(expected, actual, "first insert mismatch for region " + rx + "," + ry + "," + rz);
                    count++;
                }
            }
        }
        assertTrue(count > 100, "should exercise table growth past initial 64 capacity");

        for (int rx = 4; rx >= -4; rx--) {
            for (int ry = 1; ry >= 0; ry--) {
                for (int rz = 2; rz >= -5; rz--) {
                    int sx = rx * 8 + 3;
                    int sy = ry * 4 + 1;
                    int sz = rz * 8 + 2;
                    long key = RegionSlotAllocator.regionKey(sx, sy, sz);
                    byte expected = (byte) TerrainCullStage.classifyRegion(
                            frustum, pose, rx * 8, ry * 4, rz * 8);
                    byte actual = (byte) lookup.invoke(stage, key, frustum, pose, sx, sy, sz);
                    assertEquals(expected, actual, "repeat lookup mismatch for region " + rx + "," + ry + "," + rz);
                }
            }
        }
    }

    @Test
    void sectionVisibilityGraphRegionFrustumPretestHandlesAllThreeStates() {
        SectionVisibilityGraph graph = new SectionVisibilityGraph();
        FrustumPlanes frustum = forwardFrustum();

        int total = 0;
        for (int sx = -2; sx <= 2; sx++) {
            for (int sy = 2; sy <= 5; sy++) {
                for (int sz = -20; sz <= 10; sz += 2) {
                    total++;
                }
            }
        }
        TerrainSectionStore.SlotView view = new TerrainSectionStore.SlotView();
        view.generation = 1L;
        view.slotHighWater = total;
        view.activeCount = total;
        view.descs = new SectionDesc[total];
        view.sectionCoords = new int[total * 3];
        view.activeSlots = new int[total];
        int openFlags = SectionDesc.VIS_PAIR_MASK | SectionDesc.FLAG_VISIBILITY_BAKED | SectionDesc.FLAG_SKY_EXPOSED;
        int idx = 0;
        for (int sx = -2; sx <= 2; sx++) {
            for (int sy = 2; sy <= 5; sy++) {
                for (int sz = -20; sz <= 10; sz += 2) {
                    view.descs[idx] = new SectionDesc(sx, sy, sz, openFlags, 0L, 0L, 0, 0, 0, 0, -1);
                    view.sectionCoords[idx * 3] = sx;
                    view.sectionCoords[idx * 3 + 1] = sy;
                    view.sectionCoords[idx * 3 + 2] = sz;
                    view.activeSlots[idx] = idx;
                    idx++;
                }
            }
        }

        CameraPose insidePose = new CameraPose(8.0, 56.0, 8.0, 0f, 0f);
        int[] bits = graph.computeMainVisibility(view, insidePose, frustum);
        int aheadSlot = -1;
        int behindSlot = -1;
        for (int i = 0; i < total; i++) {
            if (view.sectionCoords[i * 3] == 0 && view.sectionCoords[i * 3 + 1] == 3) {
                if (view.sectionCoords[i * 3 + 2] == -18) aheadSlot = i;
                if (view.sectionCoords[i * 3 + 2] == 10) behindSlot = i;
            }
        }
        assertTrue(aheadSlot >= 0 && behindSlot >= 0);
        assertTrue((bits[aheadSlot >>> 5] & (1 << (aheadSlot & 31))) != 0, "ahead INSIDE-region section must be visible");
        assertEquals(0, bits[behindSlot >>> 5] & (1 << (behindSlot & 31)), "behind OUTSIDE-region section must be culled");

        CameraPose abovePose = new CameraPose(8.0, 140.0, 8.0, 0f, 0f);
        int[] aboveBits = graph.computeMainVisibility(view, abovePose, frustum);
        assertEquals(0, aboveBits[behindSlot >>> 5] & (1 << (behindSlot & 31)),
                "top-layer seed must still cull OUTSIDE regions behind camera");
    }
}
