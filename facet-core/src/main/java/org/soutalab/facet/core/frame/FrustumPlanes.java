package org.soutalab.facet.core.frame;

import java.util.Arrays;

/**
 * Six frustum planes as (a, b, c, d) coefficient quadruples, in the order left, right, bottom, top,
 * near, far, in camera-origin-relative space. Subtract the view's world origin in double
 * precision before evaluating a world-space point. The same origin must be used for the
 * view-projection transform and for plane evaluation. A point is inside when every plane's
 * {@code a*x + b*y + c*z + d} is non-negative. The GPU consumes the same 24 coefficients.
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
        float[] c = this.coefficients;
        double maxX = minX + 16.0;
        double maxY = minY + 16.0;
        double maxZ = minZ + 16.0;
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
