package org.soutalab.facet.core.cem;

/**
 * Immutable 4x4 float affine matrix (column-major, OpenGL convention) for CEM part transform
 * composition:
 * {@code M_local = T(offset) * T(rotationPoint * renderScale) * Rz(rz) * Ry(ry) * Rx(rx) * S(sx, sy, sz)},
 * with children post-multiplied on the right ({@code M_world_child = M_world_parent * M_local_child}).
 */
public final class CemMat4 {

    public static final CemMat4 IDENTITY = new CemMat4(
            1, 0, 0, 0,
            0, 1, 0, 0,
            0, 0, 1, 0,
            0, 0, 0, 1);

    // Column-major elements: m[col * 4 + row]
    private final float m00, m10, m20, m30;
    private final float m01, m11, m21, m31;
    private final float m02, m12, m22, m32;
    private final float m03, m13, m23, m33;

    public CemMat4(
            float m00, float m01, float m02, float m03,
            float m10, float m11, float m12, float m13,
            float m20, float m21, float m22, float m23,
            float m30, float m31, float m32, float m33) {
        // Affine is the contract every reader trusts: transformPoint drops
        // the bottom row (w is 1 by construction) and toColumnMajor exports
        // it verbatim, so a projective bottom row froze a matrix whose two
        // readers disagreed about the same transform. Refuse it by name
        // instead of silently transforming as if w were 1. The producers
        // (IDENTITY, localTransform, multiply) always pass 0, 0, 0, 1.
        if (m30 != 0.0f || m31 != 0.0f || m32 != 0.0f || m33 != 1.0f) {
            throw new IllegalArgumentException(
                    "CemMat4 is affine: bottom row must be 0, 0, 0, 1, got "
                            + m30 + ", " + m31 + ", " + m32 + ", " + m33);
        }
        this.m00 = m00; this.m01 = m01; this.m02 = m02; this.m03 = m03;
        this.m10 = m10; this.m11 = m11; this.m12 = m12; this.m13 = m13;
        this.m20 = m20; this.m21 = m21; this.m22 = m22; this.m23 = m23;
        this.m30 = m30; this.m31 = m31; this.m32 = m32; this.m33 = m33;
    }

    /**
     * Composes a single part's local transform:
     * {@code T(ox, oy, oz) * T(tx * renderScale, ty * renderScale, tz * renderScale) * Rz(rz) * Ry(ry) * Rx(rx) * S(sx, sy, sz)}.
     * Angles {@code rx, ry, rz} are in radians.
     */
    public static CemMat4 localTransform(
            float ox, float oy, float oz,
            float tx, float ty, float tz,
            float rx, float ry, float rz,
            float sx, float sy, float sz,
            float renderScale) {
        float px = ox + tx * renderScale;
        float py = oy + ty * renderScale;
        float pz = oz + tz * renderScale;

        float cx = (float) Math.cos(rx);
        float sxR = (float) Math.sin(rx);
        float cy = (float) Math.cos(ry);
        float syR = (float) Math.sin(ry);
        float cz = (float) Math.cos(rz);
        float szR = (float) Math.sin(rz);

        // R = Rz * Ry * Rx
        float r00 = cz * cy;
        float r01 = cz * syR * sxR - szR * cx;
        float r02 = cz * syR * cx + szR * sxR;

        float r10 = szR * cy;
        float r11 = szR * syR * sxR + cz * cx;
        float r12 = szR * syR * cx - cz * sxR;

        float r20 = -syR;
        float r21 = cy * sxR;
        float r22 = cy * cx;

        // Post-multiply by S(sx, sy, sz) and attach translation (px, py, pz)
        return new CemMat4(
                r00 * sx, r01 * sy, r02 * sz, px,
                r10 * sx, r11 * sy, r12 * sz, py,
                r20 * sx, r21 * sy, r22 * sz, pz,
                0.0f,     0.0f,     0.0f,     1.0f);
    }

    /** Returns {@code this * right}, placing child transform {@code right} in {@code this} frame. */
    public CemMat4 multiply(CemMat4 r) {
        return new CemMat4(
                m00 * r.m00 + m01 * r.m10 + m02 * r.m20 + m03 * r.m30,
                m00 * r.m01 + m01 * r.m11 + m02 * r.m21 + m03 * r.m31,
                m00 * r.m02 + m01 * r.m12 + m02 * r.m22 + m03 * r.m32,
                m00 * r.m03 + m01 * r.m13 + m02 * r.m23 + m03 * r.m33,

                m10 * r.m00 + m11 * r.m10 + m12 * r.m20 + m13 * r.m30,
                m10 * r.m01 + m11 * r.m11 + m12 * r.m21 + m13 * r.m31,
                m10 * r.m02 + m11 * r.m12 + m12 * r.m22 + m13 * r.m32,
                m10 * r.m03 + m11 * r.m13 + m12 * r.m23 + m13 * r.m33,

                m20 * r.m00 + m21 * r.m10 + m22 * r.m20 + m23 * r.m30,
                m20 * r.m01 + m21 * r.m11 + m22 * r.m21 + m23 * r.m31,
                m20 * r.m02 + m21 * r.m12 + m22 * r.m22 + m23 * r.m32,
                m20 * r.m03 + m21 * r.m13 + m22 * r.m23 + m23 * r.m33,

                // The product of two affine matrices is affine, so the
                // bottom row is 0, 0, 0, 1 by construction. Recomputing it
                // let 0 * NaN / 0 * Infinity from a bad part value pollute
                // the row the constructor now guards, turning a NaN part
                // transform into a throw instead of NaN geometry.
                0.0f, 0.0f, 0.0f, 1.0f);
    }

    /** Transforms point {@code (x, y, z, 1)} and returns {@code float[3]}. */
    public float[] transformPoint(float x, float y, float z) {
        return new float[] {
                m00 * x + m01 * y + m02 * z + m03,
                m10 * x + m11 * y + m12 * z + m13,
                m20 * x + m21 * y + m22 * z + m23
        };
    }

    /** Exports column-major 16-float array. */
    public float[] toColumnMajor() {
        return new float[] {
                m00, m10, m20, m30,
                m01, m11, m21, m31,
                m02, m12, m22, m32,
                m03, m13, m23, m33
        };
    }
}
