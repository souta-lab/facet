package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/**
 * The indexed raster record ({@link GlsmIndexedRasterState}) is what per-index
 * queries answer from, so a write GL would refuse must not land in it: a
 * negative viewport/scissor width or height is GL_INVALID_VALUE with the
 * state untouched, and a non-finite component is not a viewport, depth range
 * or sample-shading value at all. The depth-range and min-sample-shading
 * clamps pass NaN straight through ({@code Math.min}/{@code Math.max} with
 * NaN answer NaN), so without a guard the record itself stored NaN and every
 * later query answered it. A refused write also must not bump the version
 * the replay key folds in.
 * <p>
 * The owner is a process-wide singleton with no removal seat, so the tests
 * only use synthetic indices far past any a production caller files, and
 * restore the min-sample-shading value they touch.
 */
class GlsmIndexedRasterFiniteContractTest {

    private static final int INDEX = 0x7B25_0011;
    private static final int UNSET = 0x7B25_0012;

    @Test
    void refusedWritesLeaveTheRecordAndVersionUntouched() {
        GlsmIndexedRasterState owner = GlsmIndexedRasterState.current();
        float shadingBefore = owner.minSampleShading();
        try {
            owner.viewportIndexed(INDEX, 10f, 20f, 100f, 50f);
            owner.scissorIndexed(INDEX, 1, 2, 3, 4);
            owner.depthRangeIndexed(INDEX, 0.25D, 0.75D);
            owner.minSampleShading(0.5f);
            long version = owner.version();

            owner.viewportIndexed(INDEX, Float.NaN, 0f, 100f, 50f);
            owner.viewportIndexed(INDEX, 0f, 0f, Float.POSITIVE_INFINITY, 50f);
            owner.viewportIndexed(INDEX, 0f, 0f, -1f, 50f);
            owner.viewportIndexed(INDEX, 0f, 0f, 100f, -1f);
            owner.scissorIndexed(INDEX, 0, 0, -1, 4);
            owner.scissorIndexed(INDEX, 0, 0, 3, -1);
            owner.depthRangeIndexed(INDEX, Double.NaN, 1.0D);
            owner.depthRangeIndexed(INDEX, 0.0D, Double.POSITIVE_INFINITY);
            owner.minSampleShading(Float.NaN);
            owner.minSampleShading(Float.NEGATIVE_INFINITY);

            assertArrayEquals(new float[] {10f, 20f, 100f, 50f}, owner.viewport(INDEX),
                    "a refused viewport write keeps the recorded viewport");
            assertArrayEquals(new int[] {1, 2, 3, 4}, owner.scissor(INDEX),
                    "a refused scissor write keeps the recorded box");
            assertArrayEquals(new double[] {0.25D, 0.75D}, owner.depthRange(INDEX),
                    "a refused depth-range write keeps the recorded range");
            assertEquals(0.5f, owner.minSampleShading(),
                    "a refused min-sample-shading write keeps the recorded value");
            assertEquals(version, owner.version(),
                    "a refused write does not bump the replay-key version");
        } finally {
            owner.minSampleShading(shadingBefore);
        }
    }

    @Test
    void refusedWritesOnAnUnsetIndexRecordNothing() {
        GlsmIndexedRasterState owner = GlsmIndexedRasterState.current();
        owner.viewportIndexed(UNSET, 0f, 0f, Float.NaN, 50f);
        owner.scissorIndexed(UNSET, 0, 0, -3, 4);
        owner.depthRangeIndexed(UNSET, Double.NaN, Double.NaN);
        assertNull(owner.viewport(UNSET), "no viewport is recorded for a refused write");
        assertNull(owner.scissor(UNSET), "no scissor box is recorded for a refused write");
        assertArrayEquals(new double[] {0.0D, 1.0D}, owner.depthRange(UNSET),
                "an unset index still answers the GL depth-range default");
    }

    @Test
    void finiteWritesStillRecordExactly() {
        GlsmIndexedRasterState owner = GlsmIndexedRasterState.current();
        owner.viewportIndexed(INDEX, -5f, -6f, 0f, 0f);
        owner.scissorIndexed(INDEX, -1, -2, 0, 0);
        owner.depthRangeIndexed(INDEX, -0.5D, 1.5D);
        assertArrayEquals(new float[] {-5f, -6f, 0f, 0f}, owner.viewport(INDEX),
                "a negative origin and zero size are a legal viewport");
        assertArrayEquals(new int[] {-1, -2, 0, 0}, owner.scissor(INDEX),
                "a negative origin and zero size are a legal scissor box");
        assertArrayEquals(new double[] {0.0D, 1.0D}, owner.depthRange(INDEX),
                "finite depth-range ends still clamp into [0, 1]");
    }
}
