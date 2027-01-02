package org.soutalab.facet.forge.terrain;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.terrain.lane1.ClusterBoundsPacker;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainSectionStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the UMA raw upload path's worker-side cluster bounds
 * precomputation in {@link MeshBuffers}.
 */
class UmaClusterBoundsRawPathContractTest {

    @Test
    void meshBuffersPrecomputesAndInvalidatesClusterBounds() {
        MeshBuffers buffers = new MeshBuffers();
        buffers.reset(false, false, false);
        int[] noMidBlock = new int[4];

        // Add a SOLID axis quad (axis=1, y=5, x in [2..4], z in [3..6])
        int w0a = (2 & 63) | ((5 & 63) << 6) | ((3 & 63) << 12) | (1 << 18);
        int w1a = ((2 - 1) & 15) | (((3 - 1) & 15) << 6);
        buffers.addAxisQuadWords(TerrainSectionStore.LAYER_SOLID, w0a, w1a, 0, 0,
                0, (short) 0, 0, 0, 0f, 0f, noMidBlock);

        // Disabled -> null
        buffers.prepareClusterBounds(false);
        assertNull(buffers.precomputedClusterBounds());

        // Enabled -> packed bounds covering x=[2..4], y=[5..5], z=[3..6]
        buffers.prepareFaceBuckets();
        buffers.prepareClusterBounds(true);
        int[] packed = buffers.precomputedClusterBounds();
        assertNotNull(packed);
        assertEquals(1, buffers.precomputedClusterBoundsCount());
        assertTrue(ClusterBoundsPacker.isValid(packed[0]));
        assertEquals(2, ClusterBoundsPacker.minX(packed[0]));
        assertEquals(4, ClusterBoundsPacker.maxX(packed[0]));
        assertEquals(5, ClusterBoundsPacker.minY(packed[0]));
        assertEquals(5, ClusterBoundsPacker.maxY(packed[0]));
        assertEquals(3, ClusterBoundsPacker.minZ(packed[0]));
        assertEquals(6, ClusterBoundsPacker.maxZ(packed[0]));

        // Post-build append (e.g. LittleTiles) invalidates precomputed bounds
        int w0b = (10 & 63) | ((8 & 63) << 6) | ((12 & 63) << 12) | (1 << 18);
        int w1b = 0; // 1x1
        buffers.addAxisQuadWords(TerrainSectionStore.LAYER_CUTOUT, w0b, w1b, 0, 0,
                0, (short) 0, 0, 0, 0f, 0f, noMidBlock);
        assertNull(buffers.precomputedClusterBounds());

        // Recomputing includes the appended quad
        buffers.prepareFaceBuckets();
        buffers.prepareClusterBounds(true);
        packed = buffers.precomputedClusterBounds();
        assertNotNull(packed);
        assertEquals(1, buffers.precomputedClusterBoundsCount());
        assertEquals(11, ClusterBoundsPacker.maxX(packed[0]));
        assertEquals(8, ClusterBoundsPacker.maxY(packed[0]));
        assertEquals(13, ClusterBoundsPacker.maxZ(packed[0]));

        // Pool release clear and reset both drop the valid bounds but keep the
        // grown scratch: the next build on these pooled buffers reuses the same
        // array instead of allocating a fresh one per section.
        int[] scratchArray = buffers.precomputedClusterBounds();
        buffers.clearPrecomputedClusterBounds();
        assertNull(buffers.precomputedClusterBounds());
        assertEquals(0, buffers.precomputedClusterBoundsCount());
        buffers.prepareClusterBounds(true);
        assertSame(scratchArray, buffers.precomputedClusterBounds(),
                "warm pooled buffers must reuse the cluster-bounds scratch");
        buffers.reset(false, false, false);
        assertNull(buffers.precomputedClusterBounds());
        buffers.prepareFaceBuckets();
        buffers.prepareClusterBounds(true);
        assertNull(buffers.precomputedClusterBounds(),
                "a reset build with no axis quads has no bounds to publish");
    }
}
