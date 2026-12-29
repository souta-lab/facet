package org.soutalab.facet.core.cem;

import java.util.Objects;

/**
 * Per-entity mutable evaluation state for a {@link CemProgram}. Holds live values for the 12
 * transform variables of every part in the program plus a CEM-isolated {@link CemSmoother}.
 * Separating state per entity prevents cross-entity contamination during batched rendering.
 */
public final class CemState {

    private static final int STRIDE = 12;

    private final int partCount;
    private final float[] values;
    private final CemSmoother smoother;

    public CemState(int partCount, float[] initialValues, CemSmoother smoother) {
        // The length check must not overflow: partCount * STRIDE in int
        // wraps for a huge partCount (357913942 * 12 wraps to 8), so an
        // 8-float array froze a state claiming hundreds of millions of
        // parts whose get/set/localMatrix then read past the array.
        // Compare in long, like Colormap's width * height cover check.
        // A null smoother likewise froze a state whose smooth()
        // evaluations fail later, far from the construction that
        // dropped it; the sole producer (CemProgram.createState)
        // always passes a fresh smoother.
        if (partCount < 0 || initialValues == null
                || initialValues.length != (long) partCount * STRIDE) {
            throw new IllegalArgumentException("initialValues length must equal partCount * 12");
        }
        this.partCount = partCount;
        this.values = initialValues.clone();
        this.smoother = Objects.requireNonNull(smoother, "smoother");
    }

    public int partCount() {
        return partCount;
    }

    public float get(int partIndex, CemVariableType var) {
        return values[partIndex * STRIDE + var.ordinal()];
    }

    public void set(int partIndex, CemVariableType var, float value) {
        values[partIndex * STRIDE + var.ordinal()] = value;
    }

    public CemSmoother smoother() {
        return smoother;
    }

    /** Computes the local affine matrix for {@code partIndex} using the current live state. */
    public CemMat4 localMatrix(int partIndex, float renderScale) {
        int base = partIndex * STRIDE;
        return CemMat4.localTransform(
                values[base + CemVariableType.OX.ordinal()],
                values[base + CemVariableType.OY.ordinal()],
                values[base + CemVariableType.OZ.ordinal()],
                values[base + CemVariableType.TX.ordinal()],
                values[base + CemVariableType.TY.ordinal()],
                values[base + CemVariableType.TZ.ordinal()],
                values[base + CemVariableType.RX.ordinal()],
                values[base + CemVariableType.RY.ordinal()],
                values[base + CemVariableType.RZ.ordinal()],
                values[base + CemVariableType.SX.ordinal()],
                values[base + CemVariableType.SY.ordinal()],
                values[base + CemVariableType.SZ.ordinal()],
                renderScale);
    }
}
