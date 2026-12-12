package org.soutalab.facet.core.frame;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FrustumPlanesClassifyContractTest {

    /** Axis-aligned frustum box [-100, 100] x [-50, 50] x [-200, -1]. */
    private static FrustumPlanes boxFrustum() {
        return FrustumPlanes.of(new float[] {
                1f, 0f, 0f, 100f,   // x >= -100
                -1f, 0f, 0f, 100f,  // x <= 100
                0f, 1f, 0f, 50f,    // y >= -50
                0f, -1f, 0f, 50f,   // y <= 50
                0f, 0f, -1f, -1f,   // z <= -1
                0f, 0f, 1f, 200f    // z >= -200
        });
    }

    @Test
    void classifiesOutsideIntersectAndInsideAccurately() {
        FrustumPlanes frustum = boxFrustum();
        assertEquals(FrustumPlanes.INSIDE, frustum.classifyAabb(-10, -10, -50, 10, 10, -20));
        assertEquals(FrustumPlanes.INTERSECT, frustum.classifyAabb(90, -10, -50, 110, 10, -20));
        assertEquals(FrustumPlanes.OUTSIDE, frustum.classifyAabb(101, -10, -50, 120, 10, -20));
        assertEquals(FrustumPlanes.INSIDE, FrustumPlanes.permissive().classifyAabb(-500, -500, -500, 500, 500, 500));
    }

    @Test
    void matchesIntersectsAabbBitForBitAndGuaranteesSubBoxInclusion() {
        // Slanted perspective-like frustum planes (non-axis-aligned normals).
        FrustumPlanes frustum = FrustumPlanes.of(new float[] {
                0.70710677f, 0.0f, -0.70710677f, 0.0f,
                -0.70710677f, 0.0f, -0.70710677f, 0.0f,
                0.0f, 0.70710677f, -0.70710677f, 0.0f,
                0.0f, -0.70710677f, -0.70710677f, 0.0f,
                0.0f, 0.0f, -1.0f, -0.5f,
                0.0f, 0.0f, 1.0f, 512.0f
        });
        Random rng = new Random(0x5EED1234L);
        int insideCount = 0;
        int intersectCount = 0;
        int outsideCount = 0;
        for (int i = 0; i < 2000; i++) {
            double minX = rng.nextDouble() * 600.0 - 300.0;
            double minY = rng.nextDouble() * 400.0 - 200.0;
            double minZ = rng.nextDouble() * 600.0 - 550.0;
            double maxX = minX + 1.0 + rng.nextDouble() * 130.0;
            double maxY = minY + 1.0 + rng.nextDouble() * 66.0;
            double maxZ = minZ + 1.0 + rng.nextDouble() * 130.0;

            int cls = frustum.classifyAabb(minX, minY, minZ, maxX, maxY, maxZ);
            boolean intersects = frustum.intersectsAabb(minX, minY, minZ, maxX, maxY, maxZ);
            assertEquals(intersects, cls != FrustumPlanes.OUTSIDE,
                    "classifyAabb != OUTSIDE must equal intersectsAabb");
            if (cls == FrustumPlanes.INSIDE) {
                insideCount++;
                // Any sub-box contained inside [min, max] must intersect the frustum.
                double subMinX = minX + rng.nextDouble() * (maxX - minX) * 0.5;
                double subMinY = minY + rng.nextDouble() * (maxY - minY) * 0.5;
                double subMinZ = minZ + rng.nextDouble() * (maxZ - minZ) * 0.5;
                double subMaxX = subMinX + rng.nextDouble() * (maxX - subMinX);
                double subMaxY = subMinY + rng.nextDouble() * (maxY - subMinY);
                double subMaxZ = subMinZ + rng.nextDouble() * (maxZ - subMinZ);
                assertTrue(frustum.intersectsAabb(subMinX, subMinY, subMinZ, subMaxX, subMaxY, subMaxZ),
                        "INSIDE outer box must guarantee every contained sub-box intersects");
            } else if (cls == FrustumPlanes.INTERSECT) {
                intersectCount++;
            } else {
                outsideCount++;
            }
        }
        assertTrue(insideCount > 0 && intersectCount > 0 && outsideCount > 0,
                "random sample should cover all 3 classification states");
    }
}
