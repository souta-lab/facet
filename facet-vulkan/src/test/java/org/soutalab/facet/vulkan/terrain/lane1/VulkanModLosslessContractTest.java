package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;

import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VulkanModLosslessContractTest {

    @Test
    void classifyRegionInsideGuaranteesEveryMemberSectionOpaqueAndTranslucentIntersects() {
        // Wide perspective frustum looking down -Z with far plane at 1024 blocks.
        FrustumPlanes frustum = FrustumPlanes.of(new float[] {
                0.70710677f, 0.0f, -0.70710677f, 0.0f,
                -0.70710677f, 0.0f, -0.70710677f, 0.0f,
                0.0f, 0.70710677f, -0.70710677f, 0.0f,
                0.0f, -0.70710677f, -0.70710677f, 0.0f,
                0.0f, 0.0f, -1.0f, -0.5f,
                0.0f, 0.0f, 1.0f, 1024.0f
        });
        CameraPose pose = new CameraPose(8.3, 64.5, 12.7, 0f, 0f);

        // Region at (-4, 2, -24) covers X=[-64..64], Y=[32..96], Z=[-384..-256]: deep inside frustum.
        int cls = TerrainCullStage.classifyRegion(frustum, pose, -4, 2, -24);
        assertEquals(FrustumPlanes.INSIDE, cls);
        assertTrue(TerrainCullStage.regionVisible(frustum, pose, -4, 2, -24));

        // Every member section (opaque tight-Y and translucent +/-1 padded) must intersect.
        for (int dx = 0; dx < 8; dx++) {
            for (int dy = 0; dy < 4; dy++) {
                for (int dz = 0; dz < 8; dz++) {
                    double ox = (-4 + dx) * 16.0 - pose.x();
                    double oy = (2 + dy) * 16.0 - pose.y();
                    double oz = (-24 + dz) * 16.0 - pose.z();
                    assertTrue(frustum.intersectsAabb(ox, oy, oz, ox + 16.0, oy + 16.0, oz + 16.0));
                    assertTrue(frustum.intersectsAabb(ox - 1.0, oy - 1.0, oz - 1.0,
                            ox + 17.0, oy + 17.0, oz + 17.0));
                }
            }
        }

        // Region behind the camera (Z > 0) must be OUTSIDE.
        assertEquals(FrustumPlanes.OUTSIDE, TerrainCullStage.classifyRegion(frustum, pose, 0, 0, 8));
        // Region straddling the camera must be INTERSECT.
        assertEquals(FrustumPlanes.INTERSECT, TerrainCullStage.classifyRegion(frustum, pose, -4, 2, -4));
    }

    @Test
    void mergeSortDescendingStablePreservesOrderAndTiesAcrossCutoffsAndSortedRuns() {
        int[] sizes = { 0, 1, 2, 7, 15, 16, 17, 31, 32, 64, 257 };
        Random rng = new Random(0xFAC37L);
        for (int n : sizes) {
            // 1. Random with frequent ties
            int[] order = new int[n];
            double[] dists = new double[n];
            Integer[] refIdx = new Integer[n];
            for (int i = 0; i < n; i++) {
                order[i] = i;
                dists[i] = rng.nextInt(12) * 1.5;
                refIdx[i] = i;
            }
            double[] refDists = dists.clone();
            Arrays.sort(refIdx, (a, b) -> Double.compare(refDists[b], refDists[a]));
            int[] expectedOrder = new int[n];
            double[] expectedDists = new double[n];
            for (int i = 0; i < n; i++) {
                expectedOrder[i] = refIdx[i];
                expectedDists[i] = refDists[refIdx[i]];
            }
            TerrainDrawStage.mergeSortDescendingStable(order, dists, new int[n], new double[n], 0, n);
            assertArrayEquals(expectedOrder, order, "stable order mismatch for n=" + n);
            assertArrayEquals(expectedDists, dists, "sorted distances mismatch for n=" + n);

            // 2. Already sorted descending (exercises short-circuit) with ties
            int[] sortedOrder = new int[n];
            double[] sortedDists = new double[n];
            for (int i = 0; i < n; i++) {
                sortedOrder[i] = i;
                sortedDists[i] = (n - i) / 3;
            }
            int[] expectedSortedOrder = sortedOrder.clone();
            double[] expectedSortedDists = sortedDists.clone();
            TerrainDrawStage.mergeSortDescendingStable(sortedOrder, sortedDists, new int[n], new double[n], 0, n);
            assertArrayEquals(expectedSortedOrder, sortedOrder, "already-sorted stability mismatch for n=" + n);
            assertArrayEquals(expectedSortedDists, sortedDists, "already-sorted dists mismatch for n=" + n);

            // 3. All equal (strict tie stability)
            int[] equalOrder = new int[n];
            double[] equalDists = new double[n];
            for (int i = 0; i < n; i++) {
                equalOrder[i] = i;
                equalDists[i] = 42.0;
            }
            int[] expectedEqual = equalOrder.clone();
            TerrainDrawStage.mergeSortDescendingStable(equalOrder, equalDists, new int[n], new double[n], 0, n);
            assertArrayEquals(expectedEqual, equalOrder, "all-equal stability mismatch for n=" + n);
        }
    }
}
