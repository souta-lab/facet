package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackMatrixMath;

import java.lang.reflect.Field;

import org.soutalab.facet.vulkan.TestInstances;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for shadow-pass performance residuals:
 * <ol>
 *   <li>Frame-level caching of {@code shadowProjection} and {@code shadowProjectionInverse}
 *       in {@link PackLane2Windows} (O(1) per frame instead of per-draw 4x4 inversion).</li>
 *   <li>Single shadow rendering scope in {@link PackFrameExecutor#runShadowStage} when
 *       {@code shadowtex1} is absent.</li>
 *   <li>Per-window Set 0 / Set 1 descriptor bind diffing in
 *       {@link PackFrameExecutor#bindWindowDrawSets}.</li>
 * </ol>
 * The shadow-scope merge (2) and the descriptor binds inside (3) need a live
 * device/frame and are structural seats, documented here per AGENTS.md; the
 * bind-diff reset state and the projection cache are executed below.
 */
class ShadowPerfResidualsContractTest {

    private static final float[] ORTHO_PROJ_1 = {
            0.0125f, 0, 0, 0,
            0, 0.0125f, 0, 0,
            0, 0, -0.0078125f, 0,
            0, 0, 0.5f, 1.0f
    };

    private static final float[] ORTHO_PROJ_2 = {
            0.00625f, 0, 0, 0,
            0, 0.00625f, 0, 0,
            0, 0, -0.00390625f, 0,
            0, 0, 0.25f, 1.0f
    };

    @Test
    void shadowProjectionAndInverseAreCachedOncePerFrameAndMatchDirectInvert() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(1L));
        float[] expectedInv = new float[16];
        assertTrue(PackMatrixMath.invert(ORTHO_PROJ_1, expectedInv));

        assertTrue(windows.composeShadowProjection(ORTHO_PROJ_1));
        assertArrayEquals(ORTHO_PROJ_1, windows.cachedShadowProjection(), 0.0f);
        assertArrayEquals(expectedInv, windows.cachedShadowProjectionInverse(), 0.0f);
        assertEquals(1, windows.shadowProjectionComputations());

        // Subsequent draws in the same frame reuse the settled projection & inverse.
        assertTrue(windows.composeShadowProjection(ORTHO_PROJ_2));
        assertArrayEquals(ORTHO_PROJ_1, windows.cachedShadowProjection(), 0.0f);
        assertArrayEquals(expectedInv, windows.cachedShadowProjectionInverse(), 0.0f);
        assertEquals(1, windows.shadowProjectionComputations());

        // New frame boundary resets cache.
        windows.bind(null, 0, null, true, true, -1.0f);
        float[] expectedInv2 = new float[16];
        assertTrue(PackMatrixMath.invert(ORTHO_PROJ_2, expectedInv2));
        assertTrue(windows.composeShadowProjectionFromInverse(ORTHO_PROJ_2, expectedInv2));
        assertArrayEquals(ORTHO_PROJ_2, windows.cachedShadowProjection(), 0.0f);
        assertArrayEquals(expectedInv2, windows.cachedShadowProjectionInverse(), 0.0f);
        assertEquals(2, windows.shadowProjectionComputations());
    }

    @Test
    void unavailableOrSingularShadowProjectionSettlesForFrameAndResetsOnUnbind() {
        PackLane2Windows windows = new PackLane2Windows(new Lane2CaptureSession(1L));
        assertFalse(windows.composeShadowProjection(null));
        assertNull(windows.cachedShadowProjection());
        assertNull(windows.cachedShadowProjectionInverse());
        assertFalse(windows.composeShadowProjection(ORTHO_PROJ_1));
        assertEquals(1, windows.shadowProjectionComputations());

        windows.unbind();
        assertTrue(windows.composeShadowProjection(new float[16]));
        assertNull(windows.cachedShadowProjectionInverse(), "singular matrix has no inverse");
        assertEquals(2, windows.shadowProjectionComputations());
    }

    @Test
    void bindWindowDrawSetsDiffStateResetsOnWindowEntry() throws Exception {
        PackFrameExecutor executor = TestInstances.allocate(PackFrameExecutor.class);
        // Seed a settled diff state as a previous window's draws would leave it.
        setField(executor, "diffWindowProgram", "composite");
        setField(executor, "diffWindowSlot", 3);
        setField(executor, "diffWindowRingHandle", 99L);
        setField(executor, "diffWindowLayout", 77L);
        setField(executor, "diffWindowSet1", 55L);
        setField(executor, "diffWindowTexView", 44L);
        setField(executor, "diffWindowTexSampler", 33L);
        setField(executor, "diffWindowTexValid", true);

        executor.resetWindowBindDiff();

        assertNull(getField(executor, "diffWindowProgram"),
                "window entry must forget the previous program so Set 0 rebinds");
        assertEquals(-1, getField(executor, "diffWindowSlot"));
        assertEquals(0L, getField(executor, "diffWindowRingHandle"));
        assertEquals(0L, getField(executor, "diffWindowLayout"));
        assertEquals(0L, getField(executor, "diffWindowSet1"),
                "Set 1 diff is invalidated with Set 0 on window entry");
        assertEquals(0L, getField(executor, "diffWindowTexView"));
        assertEquals(0L, getField(executor, "diffWindowTexSampler"));
        assertEquals(false, getField(executor, "diffWindowTexValid"));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = PackFrameExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = PackFrameExecutor.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }
}
