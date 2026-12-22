package org.soutalab.facet.forge;

import org.soutalab.facet.core.frame.FrustumPlanes;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * Quantized-key skip for the shadow frustum's per-frame plane extraction
 * (0.3 harvest B1, the E7 mechanism of commit {@code 5cd1d025c} re-expressed
 * for Facet's own shadow frustum).
 * <p>
 * The 0.3 original keyed Demonica's {@code AdvancedShadowCullingFrustum.init}
 * on its exact inputs - both matrices at 1/256, the light direction at 1/32,
 * the box culler by identity - because that init is a pure function of its
 * arguments, so an unchanged key means the rebuilt plane set is the set the
 * frustum already holds. Facet's pack shadow frustum has the same shape with
 * one fewer input: {@link ShaderFrameStateFeeder#frustumFromMatrix} is a pure
 * function (Gribb-Hartmann extraction plus normalisation) of the single
 * combined matrix {@code shadowProjection * shadowRotation}. The rotation is
 * where the light direction enters, and the pose translation is deliberately
 * not folded into the planes (they are pose-relative), so the combined matrix
 * is the extraction's complete input and keying it alone is exact - there is
 * no separate light or culler input left unkeyed.
 * <p>
 * The key quantises every combined-matrix component to 1/256 steps, the 0.3
 * matrix quantum. The stored key is the one from the last extraction that
 * actually ran, so the drift between the held planes and a fresh extraction
 * is bounded by one quantum total and never accumulates frame over frame.
 * What can lag is a culling decision for a section sitting within that
 * quantum of a plane boundary; the shadow camera matrices themselves are
 * rebuilt every frame regardless, so the rendered shadow map keeps tracking
 * the light - only the culling plane set is reused.
 * <p>
 * A non-finite component never caches: {@code frustumFromMatrix} maps such a
 * matrix to the permissive frustum, and distinct non-finite matrices must not
 * be folded onto one key.
 * <p>
 * One instance serves the feeder's two shadow extraction seats
 * ({@code buildEnvironment} and {@code shadowCameraOf}); like the feeder's
 * other static scratch, it is render-thread state and not synchronised.
 */
public final class ShadowFrustumInitCache {

    /** Combined-matrix components are keyed at 1/256 steps, the 0.3 E7 matrix quantum. */
    static final float MATRIX_QUANTUM = 256.0f;

    private int[] storedKey;
    private FrustumPlanes storedFrustum;
    private long extractionsRun;
    private long extractionsSkipped;

    /**
     * {@return the cached planes when {@code flatCombined} (the 16 column-major
     * components of the combined shadow matrix) quantises to the stored key,
     * otherwise the result of {@code builder}, which becomes the cached planes
     * under the new key}
     */
    public FrustumPlanes frustum(float[] flatCombined, Supplier<FrustumPlanes> builder) {
        int[] key = quantizedKey(flatCombined);
        if (key != null && storedKey != null && Arrays.equals(key, storedKey)) {
            extractionsSkipped++;
            return storedFrustum;
        }
        FrustumPlanes built = builder.get();
        if (key != null) {
            // Keep the key of the extraction that actually ran; drift against
            // the held planes is then bounded by one quantum, never cumulative.
            storedKey = key;
            storedFrustum = built;
        } else {
            storedKey = null;
            storedFrustum = null;
        }
        extractionsRun++;
        return built;
    }

    /**
     * {@return the 16-component quantized key of a column-major combined
     * matrix, or {@code null} when any component is non-finite (never cached)}
     */
    static int[] quantizedKey(float[] flatCombined) {
        if (flatCombined == null || flatCombined.length != 16) {
            throw new IllegalArgumentException("a combined matrix has exactly 16 components");
        }
        int[] key = new int[16];
        for (int i = 0; i < 16; i++) {
            float component = flatCombined[i];
            if (!Float.isFinite(component)) {
                return null;
            }
            // Math.round saturates at Integer.MAX_VALUE, so every larger
            // component would share one key and return another matrix's
            // planes; an unkeyable component never caches, like a
            // non-finite one.
            float scaled = component * MATRIX_QUANTUM;
            if (scaled > Integer.MAX_VALUE || scaled < Integer.MIN_VALUE) {
                return null;
            }
            key[i] = Math.round(scaled);
        }
        return key;
    }

    /** Extractions that actually ran (cache misses). */
    public long extractionsRun() {
        return extractionsRun;
    }

    /** Extractions skipped on an unchanged quantized key. */
    public long extractionsSkipped() {
        return extractionsSkipped;
    }
}
