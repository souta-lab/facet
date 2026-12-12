package org.soutalab.facet.core.frame;

import java.util.Arrays;

/**
 * Six frustum planes as (a, b, c, d) coefficient quadruples, in the order left, right, bottom, top,
 * near, far, in camera-origin-relative space. Subtract the view's world origin in double
 * precision before evaluating a world-space point. The same origin must be used for the
 * view-projection transform and for plane evaluation. A point is inside when every plane's
 * {@code a*x + b*y + c*z + d} is non-negative. The GPU consumes the same 24 coefficients.
 * The three-state region classification added for PR #1574 follows the design of VulkanMod
 * (xCollateral/VulkanMod, LGPL-3.0); see {@code facet-vulkan/THIRD_PARTY_NOTICES.md}.
 */
public final class FrustumPlanes {

    public static final int PLANE_COUNT = 6;
    public static final int FLOAT_COUNT = PLANE_COUNT * 4;

    public static final int LEFT = 0;
    public static final int RIGHT = 1;
    public static final int BOTTOM = 2;
    public static final int TOP = 3;
    public static final int NEAR = 4;
    public static final int FAR = 5;

    /** Three-state AABB classification returned by {@link #classifyAabb}. */
    public static final int OUTSIDE = 0;
    public static final int INTERSECT = 1;
    public static final int INSIDE = 2;

    private static final FrustumPlanes PERMISSIVE = new FrustumPlanes(new float[FLOAT_COUNT]);

    private final float[] coefficients;

    private FrustumPlanes(float[] coefficients) {
        this.coefficients = coefficients;
    }

    /**
     * Copies six camera-origin-relative (a, b, c, d) quadruples.
     *
     * @throws IllegalArgumentException if the array is null or has a length other than 24
     * @return the permissive frustum if any coefficient is non-finite
     */
    public static FrustumPlanes of(float[] coefficients) {
        if (coefficients == null || coefficients.length != FLOAT_COUNT) {
            throw new IllegalArgumentException(
                    "a frustum is exactly " + FLOAT_COUNT + " coefficients (6 planes x abcd)");
        }
        float[] copy = coefficients.clone();
        for (float coefficient : copy) {
            if (!Float.isFinite(coefficient)) {
                return permissive();
            }
        }
        return new FrustumPlanes(copy);
    }

    /** An immutable frustum whose six plane evaluations are zero for every finite point. */
    public static FrustumPlanes permissive() {
        return PERMISSIVE;
    }

    public float coefficient(int plane, int component) {
        if (plane < 0 || plane >= PLANE_COUNT || component < 0 || component >= 4) {
            throw new IndexOutOfBoundsException("plane " + plane + ", component " + component);
        }
        return coefficients[plane * 4 + component];
    }

    /** Evaluates a camera-origin-relative point. A non-negative result is inside the half-space. */
    public float signedDistance(int plane, double x, double y, double z) {
        int base = plane * 4;
        return (float) (coefficients[base] * x + coefficients[base + 1] * y
                + coefficients[base + 2] * z + coefficients[base + 3]);
    }

    /**
     * Conservative AABB/frustum intersection test for a 16x16x16 section whose camera-relative
     * minimum corner is {@code (minX, minY, minZ)}. Evaluates all six planes directly against
     * {@link #coefficients} without per-plane bounds checks or redundant array reads.
     */
    public boolean intersectsSectionAabb(double minX, double minY, double minZ) {
        return intersectsAabb(minX, minY, minZ, minX + 16.0, minY + 16.0, minZ + 16.0);
    }

    public boolean intersectsSectionAabbPadded(double minX, double minY, double minZ, double pad) {
        return intersectsAabb(minX - pad, minY - pad, minZ - pad,
                minX + 16.0 + pad, minY + 16.0 + pad, minZ + 16.0 + pad);
    }

    public boolean planesWithinTolerance(FrustumPlanes other, float normalEps, float distEps) {
        if (other == this) return true;
        if (other == null) return false;
        float[] a = this.coefficients;
        float[] b = other.coefficients;
        for (int base = 0; base < FLOAT_COUNT; base += 4) {
            if (Math.abs(a[base] - b[base]) > normalEps
                    || Math.abs(a[base + 1] - b[base + 1]) > normalEps
                    || Math.abs(a[base + 2] - b[base + 2]) > normalEps
                    || Math.abs(a[base + 3] - b[base + 3]) > distEps) {
                return false;
            }
        }
        return true;
    }

    /**
     * Conservative AABB/frustum intersection test for an arbitrary camera-relative box: the
     * p-vertex of the box against each plane. The box is culled only when its p-vertex - the
     * corner farthest along the plane normal - is outside some plane, which proves every point
     * of the box outside that plane. The test is monotone in the box: enlarging the box can
     * only turn a cull into a keep, so a coarse box that contains finer boxes never culls when
     * a contained box would have kept (the property the two-tier region cull relies on).
     */
    public boolean intersectsAabb(double minX, double minY, double minZ,
                                  double maxX, double maxY, double maxZ) {
        float[] c = this.coefficients;
        for (int base = 0; base < FLOAT_COUNT; base += 4) {
            float a = c[base];
            float b = c[base + 1];
            float z = c[base + 2];
            if ((float) (a * (a >= 0.0f ? maxX : minX)
                    + b * (b >= 0.0f ? maxY : minY)
                    + z * (z >= 0.0f ? maxZ : minZ)
                    + c[base + 3]) < 0.0f) {
                return false;
            }
        }
        return true;
    }

    /**
     * Three-state AABB/frustum classification for an arbitrary camera-relative box:
     * <ul>
     *   <li>{@link #OUTSIDE}: the box's p-vertex lies strictly outside at least one plane,
     *       proving every point of the box is outside the frustum.</li>
     *   <li>{@link #INSIDE}: the box's n-vertex lies on or inside every plane, proving every
     *       point of the box (and every sub-box contained within it) is inside the frustum.</li>
     *   <li>{@link #INTERSECT}: neither holds; the box straddles at least one frustum plane.</li>
     * </ul>
     * Uses the exact same {@code (float)} cast arithmetic as {@link #intersectsAabb}, so
     * {@code classifyAabb(...) != OUTSIDE} is bit-for-bit identical to {@link #intersectsAabb},
     * and {@code classifyAabb(...) == INSIDE} guarantees {@code intersectsAabb(...)} is
     * {@code true} for every contained sub-box.
     */
    public int classifyAabb(double minX, double minY, double minZ,
                            double maxX, double maxY, double maxZ) {
        float[] c = this.coefficients;
        boolean allInside = true;
        for (int base = 0; base < FLOAT_COUNT; base += 4) {
            float a = c[base];
            float b = c[base + 1];
            float z = c[base + 2];
            float d = c[base + 3];
            double px = a >= 0.0f ? maxX : minX;
            double py = b >= 0.0f ? maxY : minY;
            double pz = z >= 0.0f ? maxZ : minZ;
            if ((float) (a * px + b * py + z * pz + d) < 0.0f) {
                return OUTSIDE;
            }
            if (allInside) {
                double nx = a >= 0.0f ? minX : maxX;
                double ny = b >= 0.0f ? minY : maxY;
                double nz = z >= 0.0f ? minZ : maxZ;
                if ((float) (a * nx + b * ny + z * nz + d) < 0.0f) {
                    allInside = false;
                }
            }
        }
        return allInside ? INSIDE : INTERSECT;
    }

    /** The flat coefficient array (a copy; the frustum stays immutable). */
    public float[] coefficients() {
        return coefficients.clone();
    }

    /** Writes the 24 coefficients into {@code out} at {@code offset}; returns the next free offset. */
    public int copyInto(float[] out, int offset) {
        System.arraycopy(coefficients, 0, out, offset, FLOAT_COUNT);
        return offset + FLOAT_COUNT;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof FrustumPlanes planes
                && Arrays.equals(coefficients, planes.coefficients);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(coefficients);
    }
}
