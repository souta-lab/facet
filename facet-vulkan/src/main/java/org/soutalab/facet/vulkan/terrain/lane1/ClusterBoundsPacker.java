package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.geometry.PackedAxisQuad;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

/**
 * Step 4 (Cluster GPU Culling): packs tight integer section-local AABBs for 64-quad
 * clusters of {@link PackedAxisQuad} records into a single {@code uint32} per cluster.
 *
 * <p>Bit layout (exact integer block coordinates {@code 0..31}, zero quantization loss,
 * including coordinate {@code 16} for +X/+Y/+Z faces on block 15):
 * <ul>
 *   <li>bits {@code  0.. 4}: {@code minX}</li>
 *   <li>bits {@code  5.. 9}: {@code minY}</li>
 *   <li>bits {@code 10..14}: {@code minZ}</li>
 *   <li>bits {@code 15..19}: {@code maxX}</li>
 *   <li>bits {@code 20..24}: {@code maxY}</li>
 *   <li>bits {@code 25..29}: {@code maxZ}</li>
 *   <li>bit  {@code 30} ({@code 0x40000000}): {@code VALID} flag ({@code 0} = conservative
 *       fallback to full section bounds in the cull compute shader)</li>
 * </ul>
 */
public final class ClusterBoundsPacker {

    public static final int CLUSTER_QUADS = 64;
    public static final int CLUSTER_SHIFT = 6;
    public static final long CLUSTER_ALIGNMENT_BYTES = (long) CLUSTER_QUADS * PackedAxisQuad.BYTE_SIZE;
    public static final int VALID_BIT = 0x40000000;
    public static final int COORD_MASK = 31;

    private ClusterBoundsPacker() {
    }

    /**
     * Packs an integer section-local AABB into a uint32 cluster word.
     * Returns {@code 0} (invalid / conservative fallback) if any coordinate falls outside
     * {@code [0, 31]} or {@code min > max}.
     */
    public static int pack(int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
        if (minX < 0 || minY < 0 || minZ < 0
                || maxX > COORD_MASK || maxY > COORD_MASK || maxZ > COORD_MASK
                || minX > maxX || minY > maxY || minZ > maxZ) {
            return 0;
        }
        return VALID_BIT
                | (minX & COORD_MASK)
                | ((minY & COORD_MASK) << 5)
                | ((minZ & COORD_MASK) << 10)
                | ((maxX & COORD_MASK) << 15)
                | ((maxY & COORD_MASK) << 20)
                | ((maxZ & COORD_MASK) << 25);
    }

    public static boolean isValid(int packed) {
        return (packed & VALID_BIT) != 0;
    }

    public static int minX(int packed) {
        return packed & COORD_MASK;
    }

    public static int minY(int packed) {
        return (packed >>> 5) & COORD_MASK;
    }

    public static int minZ(int packed) {
        return (packed >>> 10) & COORD_MASK;
    }

    public static int maxX(int packed) {
        return (packed >>> 15) & COORD_MASK;
    }

    public static int maxY(int packed) {
        return (packed >>> 20) & COORD_MASK;
    }

    public static int maxZ(int packed) {
        return (packed >>> 25) & COORD_MASK;
    }

    /**
     * Computes the packed AABB for {@code quadCount} quads starting at {@code firstQuad}
     * inside {@code axisSegment}. Returns {@code 0} when {@code quadCount <= 0} or any
     * decoded coordinate exceeds {@code 31}.
     */
    public static int packCluster(MemorySegment axisSegment, int firstQuad, int quadCount) {
        if (axisSegment == null || quadCount <= 0) {
            return 0;
        }
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        int endQuad = firstQuad + quadCount;
        for (int q = firstQuad; q < endQuad; q++) {
            long off = (long) q * PackedAxisQuad.BYTE_SIZE;
            int w0 = axisSegment.get(ValueLayout.JAVA_INT_UNALIGNED, off);
            int w1 = axisSegment.get(ValueLayout.JAVA_INT_UNALIGNED, off + 4L);
            int x0 = w0 & 63;
            int y0 = (w0 >>> 6) & 63;
            int z0 = (w0 >>> 12) & 63;
            int axis = (w0 >>> 18) & 3;
            int extU = (w1 & 15) + 1;
            int extV = ((w1 >>> 6) & 15) + 1;
            int x1 = x0;
            int y1 = y0;
            int z1 = z0;
            if (axis == 0) {
                z1 += extU;
                y1 += extV;
            } else if (axis == 1) {
                x1 += extU;
                z1 += extV;
            } else {
                x1 += extU;
                y1 += extV;
            }
            if (x0 < minX) minX = x0;
            if (y0 < minY) minY = y0;
            if (z0 < minZ) minZ = z0;
            if (x1 > maxX) maxX = x1;
            if (y1 > maxY) maxY = y1;
            if (z1 > maxZ) maxZ = z1;
        }
        return pack(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /**
     * Packs every 64-quad cluster of a section's axis quad stream directly into the
     * mapped cluster bounds buffer at {@code [baseCluster, baseCluster + clusterCount)}.
     *
     * @return number of clusters written
     */
    public static int packSection(MemorySegment axisSegment, int totalQuads,
                                  MemorySegment destBounds, int baseCluster, int maxClusters) {
        if (axisSegment == null || destBounds == null || totalQuads <= 0) {
            return 0;
        }
        int clusterCount = (totalQuads + CLUSTER_QUADS - 1) >>> CLUSTER_SHIFT;
        int written = 0;
        for (int c = 0; c < clusterCount; c++) {
            int clusterIdx = baseCluster + c;
            if (clusterIdx < 0 || clusterIdx >= maxClusters) {
                break;
            }
            int qStart = c << CLUSTER_SHIFT;
            int qCount = Math.min(CLUSTER_QUADS, totalQuads - qStart);
            int packed = packCluster(axisSegment, qStart, qCount);
            destBounds.set(ValueLayout.JAVA_INT_UNALIGNED, (long) clusterIdx * Integer.BYTES, packed);
            written++;
        }
        return written;
    }
}
