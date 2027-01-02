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

    /** Step 4 (Cluster GPU Culling): opt-in 64-quad cluster AABB frustum/Hi-Z culling (default off to avoid RADV DEVICE_LOST). */
    public static final boolean CLUSTER_CULL_ENABLED = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.enableClusterCull");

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

    /**
     * Worker-owned reusable destination for pre-packed cluster bounds: the backing
     * array grows geometrically to the largest section seen and never shrinks, so a
     * warm worker allocates nothing per build. {@link #count()} is the authority for
     * how many leading words are valid; words past it are stale tail from an earlier,
     * larger section and must never be published. One scratch serves one build at a
     * time: the owner (the pooled mesh buffers) is checked out exclusively per build
     * and the bounds are consumed synchronously by the upload before the buffers
     * return to the pool, so no second build can overwrite a queued upload's words.
     * The staged path does not use a scratch at all - its descriptor outlives the
     * pooled buffers, so its bounds travel inside the staging chunk instead (see
     * {@link #packSectionInto(int[][], int[], MemorySegment, long)}).
     */
    public static final class Scratch {
        private int[] words = new int[0];
        private int count;

        /** The backing array; only the first {@link #count()} words are valid. */
        public int[] words() {
            return words;
        }

        /** How many leading words {@link #words()} holds for the current build. */
        public int count() {
            return count;
        }

        /** Drops the current build's bounds, keeping the grown capacity. */
        public void clear() {
            count = 0;
        }

        private void ensureCapacity(int needed) {
            if (words.length >= needed) {
                return;
            }
            int capacity = Math.max(16, words.length);
            while (capacity < needed) {
                int grown = capacity + (capacity >> 1);
                if (grown <= capacity) {
                    capacity = needed;
                    break;
                }
                capacity = grown;
            }
            words = new int[capacity];
        }
    }

    /** Clusters needed for {@code totalQuads} axis quads; 0 when there are none. */
    public static int clusterCount(int totalQuads) {
        return totalQuads <= 0 ? 0 : (totalQuads + CLUSTER_QUADS - 1) >>> CLUSTER_SHIFT;
    }

    /**
     * Wave 16: pre-packs every 64-quad cluster of a section's per-layer axis quad
     * arrays (concatenated in layer order, matching the axis slab layout) into the
     * worker's reusable {@code scratch} on the mesh worker thread, so UMA / raw
     * uploads in {@code TerrainSectionStore.doUpload} never read back from
     * {@code VulkanSlabSpace} on the client thread and a warm worker allocates
     * nothing here.
     *
     * @return number of cluster words written, also {@code scratch.count()};
     *         0 when there are no axis quads or the counts cannot describe a section
     */
    public static int packSectionInto(int[][] axisWords, int[] axisCounts, Scratch scratch) {
        int totalQuads = totalQuads(axisWords, axisCounts);
        if (totalQuads <= 0 || scratch == null) {
            if (scratch != null) {
                scratch.count = 0;
            }
            return 0;
        }
        int clusters = clusterCount(totalQuads);
        scratch.ensureCapacity(clusters);
        fill(axisWords, axisCounts, totalQuads, scratch.words, null, 0L);
        scratch.count = clusters;
        return clusters;
    }

    /**
     * Pre-packs every 64-quad cluster of a section's per-layer axis quad arrays
     * directly into {@code dest} at {@code destByteOffset} - the staged path's
     * staging-chunk run, so the bounds travel with the descriptor that outlives the
     * pooled mesh buffers and no heap array is allocated per build. The caller
     * reserves {@code clusterCount(totalQuads) * 4} bytes; a destination that cannot
     * hold them is refused whole (no partial write) and the upload falls back to
     * packing from the axis segment at publish time.
     *
     * @return number of cluster words written; 0 when there are no axis quads, the
     *         counts cannot describe a section, or the destination is too small
     */
    public static int packSectionInto(int[][] axisWords, int[] axisCounts,
                                      MemorySegment dest, long destByteOffset) {
        int totalQuads = totalQuads(axisWords, axisCounts);
        if (totalQuads <= 0 || dest == null || destByteOffset < 0L) {
            return 0;
        }
        int clusters = clusterCount(totalQuads);
        if (destByteOffset > dest.byteSize() - (long) clusters * Integer.BYTES) {
            return 0;
        }
        fill(axisWords, axisCounts, totalQuads, null, dest, destByteOffset);
        return clusters;
    }

    /**
     * Total axis quads across layers, or 0 when the inputs are absent, empty, or
     * their counts overflow an int section size (a shape no real section has; the
     * caller then falls back to the publish-time scan instead of wrapping).
     */
    private static int totalQuads(int[][] axisWords, int[] axisCounts) {
        if (axisWords == null || axisCounts == null) {
            return 0;
        }
        int layers = Math.min(axisWords.length, axisCounts.length);
        long total = 0L;
        for (int layer = 0; layer < layers; layer++) {
            int count = axisCounts[layer];
            if (count > 0) {
                total += count;
            }
        }
        return total <= 0L || total > Integer.MAX_VALUE ? 0 : (int) total;
    }

    /** The one cluster scan: writes each packed word to the array or the segment. */
    private static void fill(int[][] axisWords, int[] axisCounts, int totalQuads,
                             int[] destArray, MemorySegment destSegment, long destByteOffset) {
        int layers = Math.min(axisWords.length, axisCounts.length);
        int globalQuad = 0;
        int minX = Integer.MAX_VALUE;
        int minY = Integer.MAX_VALUE;
        int minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE;
        int maxY = Integer.MIN_VALUE;
        int maxZ = Integer.MIN_VALUE;
        for (int layer = 0; layer < layers; layer++) {
            int count = axisCounts[layer];
            if (count <= 0) {
                continue;
            }
            int[] words = axisWords[layer];
            for (int q = 0; q < count; q++) {
                if ((globalQuad & (CLUSTER_QUADS - 1)) == 0) {
                    minX = Integer.MAX_VALUE;
                    minY = Integer.MAX_VALUE;
                    minZ = Integer.MAX_VALUE;
                    maxX = Integer.MIN_VALUE;
                    maxY = Integer.MIN_VALUE;
                    maxZ = Integer.MIN_VALUE;
                }
                int base = q << 2;
                int w0 = words[base];
                int w1 = words[base + 1];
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
                globalQuad++;
                if ((globalQuad & (CLUSTER_QUADS - 1)) == 0 || globalQuad == totalQuads) {
                    int cluster = (globalQuad - 1) >>> CLUSTER_SHIFT;
                    int packed = pack(minX, minY, minZ, maxX, maxY, maxZ);
                    if (destArray != null) {
                        destArray[cluster] = packed;
                    } else {
                        destSegment.set(ValueLayout.JAVA_INT_UNALIGNED,
                                destByteOffset + (long) cluster * Integer.BYTES, packed);
                    }
                }
            }
        }
    }
}
