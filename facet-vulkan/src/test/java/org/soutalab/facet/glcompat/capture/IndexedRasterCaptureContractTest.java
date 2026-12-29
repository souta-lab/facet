package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLSMDepthStencilAlpha;
import org.soutalab.facet.glcompat.GLSMRasterizer;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.vulkan.FramebufferViewportState;
import org.soutalab.facet.vulkan.GlsmIndexedRasterState;
import org.soutalab.facet.vulkan.NativeRasterState;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * q-1182: glViewportIndexedf / glScissorIndexed / glDepthRangeIndexed /
 * glSampleMaski / glMinSampleShading had no seat on any route (census
 * Q1179-INDEXED-VIEWPORT-CENSUS-E83), so the calls vanished. Index 0 takes the
 * scalar seat; a higher index must not move it.
 */
class IndexedRasterCaptureContractTest {

    private static final int GL_SAMPLE_MASK_VALUE = 0x8E52;

    @Test
    void indexedRasterStateKeepsIndexAndSparesScalarSeat() {
        FramebufferViewportState viewport = FramebufferViewportState.current();
        int[] before = {viewport.x(), viewport.y(), viewport.width(), viewport.height()};
        GlsmIndexedRasterState state = GlsmIndexedRasterState.current();
        try {
            DirectGlCaptureEntry.viewportIndexed(0, 0f, 0f, 800f, 600f);
            assertEquals(800, viewport.width(), "index 0 takes the scalar viewport seat");
            DirectGlCaptureEntry.viewportIndexed(1, 10f, 20f, 100f, 50f);
            assertEquals(800, viewport.width(), "index 1 must not move the scalar seat");
            assertArrayEquals(new float[]{10f, 20f, 100f, 50f}, state.viewport(1));

            DirectGlCaptureEntry.scissorIndexed(2, 1, 2, 3, 4);
            assertArrayEquals(new int[]{1, 2, 3, 4}, state.scissor(2));

            DirectGlCaptureEntry.depthRangeIndexed(1, 0.25D, 0.75D);
            assertArrayEquals(new double[]{0.25D, 0.75D}, state.depthRange(1));
            assertArrayEquals(new double[]{0.0D, 1.0D}, state.depthRange(7),
                    "unset index answers the GL default");

            state.sampleMaski(0, 0x5);
            assertEquals(0x5, DirectGlCaptureEntry.getIntegerIndexed(GL_SAMPLE_MASK_VALUE, 0));
            assertEquals(~0, DirectGlCaptureEntry.getIntegerIndexed(GL_SAMPLE_MASK_VALUE, 3),
                    "unset index answers all-ones");

            state.minSampleShading(0.5f);
            assertEquals(0.5f, state.minSampleShading());
        } finally {
            viewport.set(before[0], before[1], before[2], before[3]);
            state.sampleMaski(0, ~0);
            state.minSampleShading(0f);
        }
    }

    /**
     * A refused index-0 write must move no scalar seat either: the capture
     * entry mirrors index 0 into the drawn viewport, the Lane 2 scissor box
     * and the scalar depth range, and glMinSampleShading's GLSM seat holds
     * the query answer. Mirroring unconditionally let a NaN viewport, a
     * negative-size scissor box, a NaN depth range and a NaN shading rate
     * land in those seats while the indexed record refused them.
     */
    @Test
    void refusedIndexZeroWritesLeaveTheScalarSeatsUntouched() {
        FramebufferViewportState viewport = FramebufferViewportState.current();
        int[] viewportBefore = {viewport.x(), viewport.y(), viewport.width(), viewport.height()};
        NativeRasterState raster = NativeRasterState.current();
        int[] scissorBefore = raster.scissorBox() == null ? null : raster.scissorBox().clone();
        float depthNearBefore = raster.depthRangeNear();
        float depthFarBefore = raster.depthRangeFar();
        GlsmIndexedRasterState state = GlsmIndexedRasterState.current();
        float shadingBefore = state.minSampleShading();
        GLContextState ctx = GLStateManager.ctx();
        float ctxShadingBefore = ctx.minSampleShadingValue;
        try {
            DirectGlCaptureEntry.viewportIndexed(0, 10f, 20f, 800f, 600f);
            DirectGlCaptureEntry.scissorIndexed(0, 1, 2, 300, 400);
            DirectGlCaptureEntry.depthRangeIndexed(0, 0.25D, 0.75D);
            state.minSampleShading(0.5f);
            GLSMRasterizer.glMinSampleShading(0.5f);
            long scissorCalls = raster.scissorCallCount();

            DirectGlCaptureEntry.viewportIndexed(0, Float.NaN, 777f, 640f, 480f);
            DirectGlCaptureEntry.viewportIndexed(0, 0f, 0f, Float.POSITIVE_INFINITY, 480f);
            DirectGlCaptureEntry.viewportIndexed(0, 0f, 0f, -640f, 480f);
            DirectGlCaptureEntry.scissorIndexed(0, 9, 9, -1, 400);
            DirectGlCaptureEntry.scissorIndexed(0, 9, 9, 300, -1);
            DirectGlCaptureEntry.depthRangeIndexed(0, Double.NaN, 0.5D);
            DirectGlCaptureEntry.depthRangeIndexed(0, 0.5D, Double.POSITIVE_INFINITY);
            state.minSampleShading(Float.NaN);
            GLSMRasterizer.glMinSampleShading(Float.NaN);
            GLSMRasterizer.glMinSampleShading(Float.POSITIVE_INFINITY);

            assertArrayEquals(new int[]{10, 20, 800, 600},
                    new int[]{viewport.x(), viewport.y(), viewport.width(), viewport.height()},
                    "a refused viewport write keeps the drawn viewport");
            assertArrayEquals(new int[]{1, 2, 300, 400}, raster.scissorBox(),
                    "a refused scissor write keeps the scalar scissor box");
            assertEquals(scissorCalls, raster.scissorCallCount(),
                    "a refused scissor write is not counted as a scissor call");
            assertEquals(0.25f, raster.depthRangeNear(),
                    "a refused depth-range write keeps the scalar near end");
            assertEquals(0.75f, raster.depthRangeFar(),
                    "a refused depth-range write keeps the scalar far end");
            assertEquals(0.5f, state.minSampleShading(),
                    "a refused shading write keeps the indexed record");
            assertEquals(0.5f, ctx.minSampleShadingValue,
                    "a refused shading write keeps the GLSM query seat");
        } finally {
            viewport.set(viewportBefore[0], viewportBefore[1], viewportBefore[2], viewportBefore[3]);
            // The scissor called flag cannot be un-set; restoring the initial
            // placeholder rectangle is the closest return when none was set.
            int[] box = scissorBefore != null ? scissorBefore : new int[]{0, 0, 1280, 720};
            raster.scissor(box[0], box[1], box[2], box[3]);
            GLSMDepthStencilAlpha.glDepthRange(depthNearBefore, depthFarBefore);
            raster.depthRange(depthNearBefore, depthFarBefore);
            state.minSampleShading(shadingBefore);
            ctx.minSampleShadingValue = ctxShadingBefore;
            DirectGlExecutor.EXECUTOR.getError();
        }
    }
}
