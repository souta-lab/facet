package org.soutalab.facet.vulkan.terrain.lane1;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.List;

/**
 * Builds the V2-5 dynamic-light grid the terrain shaders sample (design V040-FINAL-PLAN section
 * 2.1): up to 64 point lights in a 2 KiB uniform block, plus a 16 x 8 x 16 cluster mask volume of
 * 16 KiB (one uint64 bitmask per cluster naming the lights that reach it). The vertex stage walks
 * a fragment's cluster mask with {@code findLSB} and evaluates only the lights that reach the
 * cluster, so the per-vertex cost tracks local light density, not the global light count.
 * <p>
 * Cluster cells are one section wide (16 blocks) horizontally and vertically: the grid covers
 * 256 x 128 x 256 blocks around a grid origin the caller snaps to section boundaries near the
 * camera. A light that reaches no cluster is dropped from the UBO entirely, because a mask bit
 * for it could never be set; the builder keeps the strongest 64 lights by intensity-over-distance
 * to the grid centre when over-subscribed.
 * <p>
 * UBO light record (32 B): camera-relative position xyz + radius, colour rgb + intensity
 * (the position is stored relative to the build centre; see {@link #build}). Pure CPU code
 * over caller-owned segments; unit-testable without a device. The ranking workspace is a
 * per-thread scratch, so concurrent builds on different threads never share it.
 */
public final class LightGridBuilder {

    public static final int MAX_LIGHTS = 64;
    public static final int LIGHT_RECORD_BYTES = 32;
    public static final int UBO_BYTES = MAX_LIGHTS * LIGHT_RECORD_BYTES; // 2048

    public static final int CLUSTER_X = 16;
    public static final int CLUSTER_Y = 8;
    public static final int CLUSTER_Z = 16;
    public static final int CLUSTER_COUNT = CLUSTER_X * CLUSTER_Y * CLUSTER_Z; // 2048
    public static final int CLUSTER_MASK_BYTES = CLUSTER_COUNT * 8; // 16384
    public static final int CELL_BLOCKS = 16;

    /** One dynamic point light in world space. */
    public record PointLight(double x, double y, double z, float radius,
                             float red, float green, float blue, float intensity) {
    }

    /** The build result: how many lights were placed, and the grid origin (block coordinates). */
    public record Result(int lightCount, int originX, int originY, int originZ) {
    }

    private LightGridBuilder() {
    }

    /**
     * Returns the empty-light grid origin for {@code centerX/Y/Z} without touching the GPU buffers,
     * used when {@code lights} is empty and the UBO/mask buffers are already zeroed.
     */
    public static Result emptyResult(double centerX, double centerY, double centerZ) {
        int originX = sectionFloor(centerX) - (CLUSTER_X / 2) * CELL_BLOCKS;
        int originY = sectionFloor(centerY) - (CLUSTER_Y / 2) * CELL_BLOCKS;
        int originZ = sectionFloor(centerZ) - (CLUSTER_Z / 2) * CELL_BLOCKS;
        return new Result(0, originX, originY, originZ);
    }

    /**
     * Writes the UBO image into {@code ubo} (at least {@link #UBO_BYTES}) and the cluster masks
     * into {@code masks} (at least {@link #CLUSTER_MASK_BYTES}), both zeroed first. The grid origin
     * is the section boundary at or below {@code centerX/Y/Z} minus half the grid extent, so the
     * camera's section sits at the grid's centre cluster.
     */
    public static Result build(List<PointLight> lights, double centerX, double centerY, double centerZ,
                               MemorySegment ubo, MemorySegment masks) {
        if (ubo.byteSize() < UBO_BYTES || masks.byteSize() < CLUSTER_MASK_BYTES) {
            throw new IllegalArgumentException("light grid targets too small: ubo " + ubo.byteSize()
                    + " (need " + UBO_BYTES + "), masks " + masks.byteSize()
                    + " (need " + CLUSTER_MASK_BYTES + ")");
        }
        ubo.fill((byte) 0);
        masks.fill((byte) 0);
        int originX = sectionFloor(centerX) - (CLUSTER_X / 2) * CELL_BLOCKS;
        int originY = sectionFloor(centerY) - (CLUSTER_Y / 2) * CELL_BLOCKS;
        int originZ = sectionFloor(centerZ) - (CLUSTER_Z / 2) * CELL_BLOCKS;

        // Rank by intensity at the grid centre, strongest first, so truncation drops the lights
        // that matter least; then keep only lights reaching at least one cluster. The ranking
        // runs over the per-thread scratch with the scores computed once per light: the old
        // form paid a Stream pipeline, a fresh list and a score (with its square root) per
        // comparison on every frame's build.
        Scratch scratch = SCRATCH.get();
        int count = lights.size();
        scratch.ensureCapacity(count);
        PointLight[] ranked = scratch.ranked;
        float[] scores = scratch.scores;
        for (int i = 0; i < count; i++) {
            PointLight light = lights.get(i);
            ranked[i] = light;
            scores[i] = score(light, centerX, centerY, centerZ);
        }
        sortByScoreDescending(ranked, scores, count, scratch);
        int placed = 0;
        for (int i = 0; i < count; i++) {
            if (placed >= MAX_LIGHTS) {
                break;
            }
            PointLight light = ranked[i];
            // A light occupies exactly one bit; cluster membership is recorded per cluster below by
            // setting this light's bit in every cluster it reaches. The bit index is the slot.
            int slot = placed;
            // Only clusters the sphere's reach overlaps can intersect it, so the scan clamps
            // to that window instead of walking all 2,048 clusters per light. The window is
            // widened by one cell on each side, which keeps the boundary cells whose face
            // the sphere touches exactly; sphereIntersectsCell below remains the only
            // membership test, so the masks written are identical to the full scan's.
            double radius = light.radius();
            int cx0 = cellLow(light.x() - radius, originX, CLUSTER_X);
            int cx1 = cellHigh(light.x() + radius, originX, CLUSTER_X);
            int cy0 = cellLow(light.y() - radius, originY, CLUSTER_Y);
            int cy1 = cellHigh(light.y() + radius, originY, CLUSTER_Y);
            int cz0 = cellLow(light.z() - radius, originZ, CLUSTER_Z);
            int cz1 = cellHigh(light.z() + radius, originZ, CLUSTER_Z);
            boolean reaches = false;
            for (int cy = cy0; cy <= cy1; cy++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    for (int cx = cx0; cx <= cx1; cx++) {
                        double cellMinX = originX + cx * CELL_BLOCKS;
                        double cellMinY = originY + cy * CELL_BLOCKS;
                        double cellMinZ = originZ + cz * CELL_BLOCKS;
                        if (sphereIntersectsCell(light, cellMinX, cellMinY, cellMinZ)) {
                            int cluster = (cy * CLUSTER_Z + cz) * CLUSTER_X + cx;
                            long existing = masks.get(ValueLayout.JAVA_LONG,
                                    (long) cluster * 8L);
                            masks.set(ValueLayout.JAVA_LONG, (long) cluster * 8L,
                                    existing | (1L << slot));
                            reaches = true;
                        }
                    }
                }
            }
            if (!reaches) {
                continue;
            }
            long base = (long) slot * LIGHT_RECORD_BYTES;
            // The UBO position is camera-relative (CS-4): the subtraction
            // runs in double over the build centre, so the stored float32
            // keeps sub-block precision at any world coordinate - an
            // absolute float32 position quantizes to whole blocks beyond
            // |x| = 2^24 and the light would jump against the geometry the
            // vertex stage positions camera-relatively. The shader's
            // relative position is relative to the same centre (the frame
            // origin the caller's pose carries), so distances stay exact.
            ubo.set(ValueLayout.JAVA_FLOAT, base, (float) (light.x() - centerX));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 4L, (float) (light.y() - centerY));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 8L, (float) (light.z() - centerZ));
            ubo.set(ValueLayout.JAVA_FLOAT, base + 12L, light.radius());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 16L, light.red());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 20L, light.green());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 24L, light.blue());
            ubo.set(ValueLayout.JAVA_FLOAT, base + 28L, light.intensity());
            placed++;
        }
        return new Result(placed, originX, originY, originZ);
    }

    /** Ranking workspace, one per thread, grown to the largest build seen and kept. */
    private static final class Scratch {
        PointLight[] ranked = new PointLight[64];
        PointLight[] auxRanked = new PointLight[64];
        float[] scores = new float[64];
        float[] auxScores = new float[64];

        void ensureCapacity(int count) {
            if (ranked.length < count) {
                int capacity = Math.max(count, ranked.length * 2);
                ranked = new PointLight[capacity];
                auxRanked = new PointLight[capacity];
                scores = new float[capacity];
                auxScores = new float[capacity];
            }
        }
    }

    private static final ThreadLocal<Scratch> SCRATCH = ThreadLocal.withInitial(Scratch::new);

    /**
     * Stable merge sort of {@code ranked[0, count)} by descending score, in place over the
     * scratch's aux arrays. Stability and the {@link Float#compare} ordering match the
     * {@code List.sort} the old form used, so equal-scored lights keep their input order
     * and truncation picks the same lights.
     */
    private static void sortByScoreDescending(PointLight[] ranked, float[] scores, int count,
                                              Scratch scratch) {
        if (count < 2) {
            return;
        }
        mergeSort(ranked, scores, scratch.auxRanked, scratch.auxScores, 0, count);
    }

    private static void mergeSort(PointLight[] ranked, float[] scores,
                                  PointLight[] auxRanked, float[] auxScores, int lo, int hi) {
        if (hi - lo < 2) {
            return;
        }
        int mid = (lo + hi) >>> 1;
        mergeSort(ranked, scores, auxRanked, auxScores, lo, mid);
        mergeSort(ranked, scores, auxRanked, auxScores, mid, hi);
        int i = lo;
        int j = mid;
        int k = lo;
        while (i < mid && j < hi) {
            if (Float.compare(scores[i], scores[j]) >= 0) {
                auxRanked[k] = ranked[i];
                auxScores[k] = scores[i];
                i++;
            } else {
                auxRanked[k] = ranked[j];
                auxScores[k] = scores[j];
                j++;
            }
            k++;
        }
        while (i < mid) {
            auxRanked[k] = ranked[i];
            auxScores[k] = scores[i];
            i++;
            k++;
        }
        while (j < hi) {
            auxRanked[k] = ranked[j];
            auxScores[k] = scores[j];
            j++;
            k++;
        }
        System.arraycopy(auxRanked, lo, ranked, lo, hi - lo);
        System.arraycopy(auxScores, lo, scores, lo, hi - lo);
    }

    /**
     * The lowest cluster index on one axis whose cell the sphere can still touch, given the
     * sphere's low edge on that axis: the cell holding the edge, widened by one so the cell
     * whose high face coincides with the edge stays in. Cells below this have their high
     * face strictly below the edge, so the sphere's nearest point on this axis alone is
     * already out of reach.
     */
    private static int cellLow(double lowEdge, int origin, int cells) {
        int idx = (int) Math.floor((lowEdge - origin) / CELL_BLOCKS) - 1;
        return Math.max(0, Math.min(cells - 1, idx));
    }

    /** The highest cluster index on one axis whose cell the sphere can still touch. */
    private static int cellHigh(double highEdge, int origin, int cells) {
        int idx = (int) Math.floor((highEdge - origin) / CELL_BLOCKS) + 1;
        return Math.max(0, Math.min(cells - 1, idx));
    }

    private static float score(PointLight light, double cx, double cy, double cz) {
        double dx = light.x() - cx;
        double dy = light.y() - cy;
        double dz = light.z() - cz;
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        return (float) (light.intensity() / (1.0 + distance));
    }

    private static boolean sphereIntersectsCell(PointLight light, double minX, double minY, double minZ) {
        double maxX = minX + CELL_BLOCKS;
        double maxY = minY + CELL_BLOCKS;
        double maxZ = minZ + CELL_BLOCKS;
        double nearestX = Math.max(minX, Math.min(light.x(), maxX));
        double nearestY = Math.max(minY, Math.min(light.y(), maxY));
        double nearestZ = Math.max(minZ, Math.min(light.z(), maxZ));
        double dx = light.x() - nearestX;
        double dy = light.y() - nearestY;
        double dz = light.z() - nearestZ;
        return dx * dx + dy * dy + dz * dz <= (double) light.radius() * light.radius();
    }

    private static int sectionFloor(double coordinate) {
        return (int) Math.floor(coordinate / CELL_BLOCKS) * CELL_BLOCKS;
    }
}
