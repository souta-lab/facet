package org.soutalab.facet.core.cem;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * CemMat4 is documented affine and {@code transformPoint} trusts it (it
 * drops the bottom row, w = 1), while {@code toColumnMajor} exports that
 * row verbatim. A projective bottom row therefore froze a matrix whose
 * two readers disagreed about the same transform.
 */
class CemMat4AffineContractTest {

    @Test
    void projectiveBottomRowIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new CemMat4(
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0.5f, 1));
        assertTrue(e.getMessage().contains("0.0, 0.0, 0.5, 1.0"), e.getMessage());
        assertThrows(IllegalArgumentException.class, () -> new CemMat4(
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                0, 0, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> new CemMat4(
                1, 0, 0, 0,
                0, 1, 0, 0,
                0, 0, 1, 0,
                Float.NaN, 0, 0, 1));
    }

    @Test
    void affineProducersAreUnchanged() {
        assertArrayEquals(new float[] {1, 2, 3},
                CemMat4.IDENTITY.transformPoint(1, 2, 3), 0.0f);
        CemMat4 local = CemMat4.localTransform(
                1, 2, 3, 4, 5, 6, 0, 0, 0, 2, 2, 2, 0.5f);
        assertArrayEquals(new float[] {3, 4.5f, 6}, local.transformPoint(0, 0, 0), 0.0f);
        float[] columnMajor = local.multiply(CemMat4.IDENTITY).toColumnMajor();
        assertEquals(0.0f, columnMajor[3], 0.0f);
        assertEquals(0.0f, columnMajor[7], 0.0f);
        assertEquals(0.0f, columnMajor[11], 0.0f);
        assertEquals(1.0f, columnMajor[15], 0.0f);
    }

    @Test
    void multiplyKeepsAffineBottomRowWhenPartValuesAreNotFinite() {
        // A NaN/Infinity part value must stay NaN geometry, not become a
        // constructor throw: 0 * NaN used to pollute the recomputed
        // bottom row of the product.
        CemMat4 nan = CemMat4.localTransform(
                Float.NaN, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1.0f);
        float[] columnMajor = CemMat4.IDENTITY.multiply(nan).toColumnMajor();
        assertEquals(0.0f, columnMajor[3], 0.0f);
        assertEquals(0.0f, columnMajor[7], 0.0f);
        assertEquals(0.0f, columnMajor[11], 0.0f);
        assertEquals(1.0f, columnMajor[15], 0.0f);
        CemMat4 inf = CemMat4.localTransform(
                0, 0, 0, 0, 0, 0, 0, 0, 0, Float.POSITIVE_INFINITY, 1, 1, 1.0f);
        assertEquals(1.0f, CemMat4.IDENTITY.multiply(inf).toColumnMajor()[15], 0.0f);
    }
}
