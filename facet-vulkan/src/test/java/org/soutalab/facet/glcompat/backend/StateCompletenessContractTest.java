package org.soutalab.facet.glcompat.backend;

import java.lang.reflect.Proxy;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.vulkan.GlDeviceLimits;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The state-completeness bundle contracts (DS audit STATE family): the fixed-function
 * state the converter recorded but never applied, announced without its device feature,
 * never seeded, hardcoded, or answered with a literal. Each test pins one seat at the
 * surface the seat's consumer reads.
 */
class StateCompletenessContractTest {

    // GL constants, as the values the game-facing routes carry.
    private static final int GL_FRONT = 0x0404;
    private static final int GL_BACK = 0x0405;
    private static final int GL_FRONT_AND_BACK = 0x0408;
    private static final int GL_CW = 0x0900;
    private static final int GL_CCW = 0x0901;
    private static final int GL_FILL = 0x1B02;
    private static final int GL_LINE_MODE = 0x1B01;
    private static final int GL_ALWAYS = 0x0207;
    private static final int GL_EQUAL = 0x0202;
    private static final int GL_GREATER = 0x0204;
    private static final int GL_KEEP = 0x1E00;
    private static final int GL_REPLACE = 0x1E01;
    private static final int GL_MAX_TEXTURE_SIZE = 0x0D33;
    private static final int GL_MAX_VIEWPORT_DIMS = 0x0D3A;
    private static final int GL_MAX_TEXTURE_IMAGE_UNITS = 0x8872;
    private static final int GL_MAX_VERTEX_ATTRIBS = 0x8869;
    private static final int GL_MAX_ELEMENTS_VERTICES = 0x80E8;
    private static final int GL_MAX_ELEMENTS_INDICES = 0x80E9;
    private static final int GL_LINE_WIDTH = 0x0B21;
    private static final int GL_POINT_SIZE = 0x0B11;
    private static final int GL_POINT_SIZE_RANGE = 0x0B12;
    private static final int GL_POINT_SIZE_GRANULARITY = 0x0B13;
    private static final int GL_ALIASED_POINT_SIZE_RANGE = 0x846D;
    private static final int GL_DEPTH_WRITEMASK = 0x0B72;
    private static final int GL_DEPTH_RANGE = 0x0B70;
    private static final int GL_BLEND_COLOR = 0x8005;
    private static final int GL_STENCIL_TEST = 0x0B90;
    private static final int GL_COLOR_LOGIC_OP = 0x0BF2;

    // Vulkan compare ops, for the pushed-state assertions.
    private static final int VK_COMPARE_OP_EQUAL = 2;
    private static final int VK_COMPARE_OP_ALWAYS = 7;

    private Lane2StateMirror mirror;
    private int savedFrontFace;
    private float[] savedPolygonOffset;

    @BeforeEach
    void snapshotHousehold() {
        NativeRasterState raster = NativeRasterState.current();
        // Clear any flush hook a neighbouring test left on the shared ledger.
        raster.beforeChange(null);
        this.mirror = Lane2StateMirror.current();
        this.mirror.reset();
        this.savedFrontFace = raster.frontFace();
        this.savedPolygonOffset = new float[] {raster.polygonOffsetFactor(), raster.polygonOffsetUnits()};
    }

    @AfterEach
    void restoreHousehold() {
        NativeRasterState raster = NativeRasterState.current();
        raster.frontFace(this.savedFrontFace);
        raster.polygonOffset(this.savedPolygonOffset[0], this.savedPolygonOffset[1]);
        raster.polygonOffsetLineEnabled(false);
        raster.polygonOffsetPointEnabled(false);
        DirectGlCaptureEntry.setCapability(GL_STENCIL_TEST, false);
        DirectGlCaptureEntry.setCapability(GL_COLOR_LOGIC_OP, false);
        this.mirror.reset();
    }

    // -- A-3: the stencil Separate setters route by face ---------------------------

    @Test
    void stencilSeparateSettersRouteByFace() {
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;

        tracker.stencilFuncSeparate(GL_BACK, GL_GREATER, 3, 0x0F);
        assertEquals(GL_ALWAYS, tracker.stencilFunc);
        assertEquals(GL_GREATER, tracker.stencilBackFunc);
        assertEquals(3, tracker.stencilBackRef);
        assertEquals(0x0F, tracker.stencilBackFuncMask);

        tracker.stencilOpSeparate(GL_FRONT, GL_REPLACE, GL_KEEP, GL_KEEP);
        assertEquals(GL_REPLACE, tracker.stencilFail);
        assertEquals(GL_KEEP, tracker.stencilBackFail);

        tracker.stencilMaskSeparate(GL_BACK, 0x3);
        assertEquals(0xFFFFFFFF, tracker.stencilWriteMask);
        assertEquals(0x3, tracker.stencilBackWriteMask);

        // The common form addresses both faces.
        tracker.stencilFunc(GL_EQUAL, 1, 0xFF);
        assertEquals(GL_EQUAL, tracker.stencilFunc);
        assertEquals(GL_EQUAL, tracker.stencilBackFunc);
        tracker.stencilMaskSeparate(GL_FRONT_AND_BACK, 0x7);
        assertEquals(0x7, tracker.stencilWriteMask);
        assertEquals(0x7, tracker.stencilBackWriteMask);
    }

    // -- A-1 + A-3: the pushed state carries the depth range and the back face -----

    @Test
    void pushedStateCarriesDepthRangeAndBackStencil() {
        DirectGlRuntime runtime = new DirectGlRuntime();
        AtomicReference<DirectGlVulkanSink.ExtendedFixedState> captured = new AtomicReference<>();
        DirectGlVulkanSink sink = (DirectGlVulkanSink) Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[] {DirectGlVulkanSink.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("setExtendedFixedState")) {
                        captured.set((DirectGlVulkanSink.ExtendedFixedState) args[0]);
                    }
                    Class<?> type = method.getReturnType();
                    if (type == boolean.class) return false;
                    if (type == int.class) return 0;
                    if (type == long.class) return 0L;
                    if (type == float.class) return 0.0f;
                    if (type == double.class) return 0.0d;
                    return null;
                });
        runtime.setSink(sink);
        DirectGlStateTracker tracker = runtime.stateTracker;
        tracker.depthRange(0.25, 0.75);
        tracker.stencilFuncSeparate(GL_BACK, GL_EQUAL, 7, 0xFF);
        tracker.pushExtendedState();

        DirectGlVulkanSink.ExtendedFixedState state = captured.get();
        assertEquals(0.25f, state.depthRangeNear());
        assertEquals(0.75f, state.depthRangeFar());
        assertEquals(VK_COMPARE_OP_EQUAL, state.backStencilFunc());
        assertEquals(7, state.backStencilRef());
        assertEquals(VK_COMPARE_OP_ALWAYS, state.stencilFunc());
    }

    // -- A-4: per-buffer blend factors are recorded, not dropped -------------------

    @Test
    void blendFuncSeparateiRecordsBeyondBufferZero() {
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;
        tracker.blendFuncSeparate(1, 0, 1, 0);
        tracker.blendFuncSeparatei(2, 0x0306, 0x0307, 0x0302, 0x0303);
        assertArrayEquals(new int[] {0x0306, 0x0307, 0x0302, 0x0303}, tracker.blendFuncForBuffer(2));
        assertArrayEquals(new int[] {1, 0, 1, 0}, tracker.blendFuncForBuffer(0));
        // A buffer nobody addressed follows buffer 0's factors, GL's initial form.
        assertArrayEquals(new int[] {1, 0, 1, 0}, tracker.blendFuncForBuffer(5));
    }

    // -- A-5: polygonMode routes by face, the key consumes the front's -------------

    @Test
    void polygonModeRoutesByFace() {
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;
        tracker.polygonMode(GL_BACK, GL_LINE_MODE);
        assertEquals(GL_FILL, tracker.polygonMode);
        assertEquals(GL_LINE_MODE, tracker.polygonModeBack);
        assertEquals(RenderStateKey.POLYGON_FILL, tracker.stateKey().polygonMode());

        tracker.polygonMode(GL_FRONT, GL_LINE_MODE);
        assertEquals(RenderStateKey.POLYGON_LINE, tracker.stateKey().polygonMode());

        tracker.polygonMode(GL_FRONT_AND_BACK, GL_FILL);
        assertEquals(GL_FILL, tracker.polygonMode);
        assertEquals(GL_FILL, tracker.polygonModeBack);
    }

    // -- C-2/C-3: the seed and the write-back cover winding and polygon offset -----

    @Test
    void syncSeedsAndWritesBackFrontFaceAndPolygonOffset() {
        NativeRasterState raster = NativeRasterState.current();
        raster.frontFace(GL_CW);
        raster.polygonOffset(1.5f, 2.5f);

        DirectGlRuntime runtime = new DirectGlRuntime();
        DirectGlStateTracker tracker = runtime.stateTracker;
        tracker.syncFromRegister(this.mirror.register());
        assertEquals(GL_CW, tracker.frontFaceMode);
        assertEquals(1.5f, tracker.polygonOffsetFactor);
        assertEquals(2.5f, tracker.polygonOffsetUnits);

        tracker.frontFace(GL_CCW);
        tracker.polygonOffset(0.5f, 0.25f);
        tracker.syncToRegister(this.mirror.register());
        assertEquals(GL_CCW, raster.frontFace());
        assertEquals(0.5f, raster.polygonOffsetFactor());
        assertEquals(0.25f, raster.polygonOffsetUnits());
    }

    // #1822: the line/point offset enables seed and write back beside fill.
    @Test
    void syncSeedsAndWritesBackLineAndPointOffsetEnables() {
        NativeRasterState raster = NativeRasterState.current();
        raster.polygonOffsetLineEnabled(true);
        raster.polygonOffsetPointEnabled(false);

        DirectGlRuntime runtime = new DirectGlRuntime();
        DirectGlStateTracker tracker = runtime.stateTracker;
        tracker.syncFromRegister(this.mirror.register());
        assertTrue(tracker.enabledCaps.contains(DirectGlRuntime.GL_POLYGON_OFFSET_LINE));
        assertFalse(tracker.enabledCaps.contains(DirectGlRuntime.GL_POLYGON_OFFSET_POINT));

        tracker.disable(DirectGlRuntime.GL_POLYGON_OFFSET_LINE);
        tracker.enable(DirectGlRuntime.GL_POLYGON_OFFSET_POINT);
        tracker.syncToRegister(this.mirror.register());
        assertFalse(raster.polygonOffsetLineEnabled());
        assertTrue(raster.polygonOffsetPointEnabled());
    }

    // -- B-7: raw stencil / logic-op enables reach the register key -----------------

    @Test
    void rawCapabilityWritesThroughToTheRegisterKey() {
        assertFalse(this.mirror.register().key().stencilTestEnabled());
        DirectGlCaptureEntry.setCapability(GL_STENCIL_TEST, true);
        assertTrue(this.mirror.register().key().stencilTestEnabled());
        assertTrue(DirectGlCaptureEntry.sharedEnabled(GL_STENCIL_TEST));
        // A mirror publish (any mirrored setter) passes the bit through, not over it.
        this.mirror.setBlendEnabled(true);
        assertTrue(this.mirror.register().key().stencilTestEnabled());

        DirectGlCaptureEntry.setCapability(GL_COLOR_LOGIC_OP, true);
        assertTrue(this.mirror.register().key().logicOpEnabled());
        assertTrue(DirectGlCaptureEntry.sharedEnabled(GL_COLOR_LOGIC_OP));
        assertTrue(this.mirror.register().key().stencilTestEnabled());
    }

    // -- E-6 remainder (R-239): the draw-range element limits answer the recommended hint --

    @Test
    void elementLimitsAnswerTheRecommendedHint() {
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;

        // GL_MAX_ELEMENTS_VERTICES / GL_MAX_ELEMENTS_INDICES are recommended batch-size
        // hints, not hard bounds: the draw assembler passes count through, so the tracker
        // answers the same named 4096 the hint layer answers instead of collapsing to 0
        // (a 0 answer breaks mods that size their batches by this value).
        assertEquals(4096, tracker.getInteger(GL_MAX_ELEMENTS_VERTICES));
        assertEquals(4096, tracker.getInteger(GL_MAX_ELEMENTS_INDICES));
    }

    // -- D-1/D-2 + E-1/E-2: queries answer from the device limits and the tracker --

    @Test
    void queriesAnswerFromPublishedLimitsAndTrackedState() {
        DirectGlStateTracker tracker = new DirectGlRuntime().stateTracker;

        // Unpublished, the limit answers are the Vulkan core floors.
        assertEquals(4096, tracker.getInteger(GL_MAX_TEXTURE_SIZE));
        IntBuffer dims = IntBuffer.allocate(2);
        tracker.getInteger(GL_MAX_VIEWPORT_DIMS, dims);
        assertEquals(4096, dims.get(0));
        assertEquals(4096, dims.get(1));
        // Unpublished, the point-size range is the collapsed [1.0, 1.0] with granularity 1.0:
        // the only size a device that has not reported largePoints can be promised to serve.
        FloatBuffer sizes = FloatBuffer.allocate(2);
        tracker.getFloat(GL_POINT_SIZE_RANGE, sizes);
        assertEquals(1.0f, sizes.get(0));
        assertEquals(1.0f, sizes.get(1));
        assertEquals(1.0f, tracker.getFloat(GL_POINT_SIZE_GRANULARITY));

        GlDeviceLimits.publish(8192, 1000, 2000, 24, 48, 1.0f, 255.875f, 0.125f, 1.0f, 1.0f, false);
        assertEquals(8192, tracker.getInteger(GL_MAX_TEXTURE_SIZE));
        assertEquals(48, tracker.getInteger(GL_MAX_TEXTURE_IMAGE_UNITS));
        assertEquals(24, tracker.getInteger(GL_MAX_VERTEX_ATTRIBS));
        assertEquals(1000, tracker.getInteger(GL_MAX_VIEWPORT_DIMS));
        dims.clear();
        tracker.getInteger(GL_MAX_VIEWPORT_DIMS, dims);
        assertEquals(1000, dims.get(0));
        assertEquals(2000, dims.get(1));

        // The point-size family answers the published effective range in both spellings,
        // as a two-component answer (the GLStateManager max-size cache reads index 1).
        sizes.clear();
        tracker.getFloat(GL_POINT_SIZE_RANGE, sizes);
        assertEquals(1.0f, sizes.get(0));
        assertEquals(255.875f, sizes.get(1));
        sizes.clear();
        tracker.getFloat(GL_ALIASED_POINT_SIZE_RANGE, sizes);
        assertEquals(1.0f, sizes.get(0));
        assertEquals(255.875f, sizes.get(1));
        assertEquals(0.125f, tracker.getFloat(GL_POINT_SIZE_GRANULARITY));

        tracker.lineWidth(2.5f);
        tracker.pointSize(3.0f);
        assertEquals(2.5f, tracker.getFloat(GL_LINE_WIDTH));
        assertEquals(3.0f, tracker.getFloat(GL_POINT_SIZE));
        tracker.depthMask(false);
        assertFalse(tracker.getBoolean(GL_DEPTH_WRITEMASK));

        tracker.depthRange(0.2, 0.8);
        FloatBuffer range = FloatBuffer.allocate(2);
        tracker.getFloat(GL_DEPTH_RANGE, range);
        assertEquals(0.2f, range.get(0), 1e-6f);
        assertEquals(0.8f, range.get(1), 1e-6f);

        tracker.blendColor(0.1f, 0.2f, 0.3f, 0.4f);
        FloatBuffer color = FloatBuffer.allocate(4);
        tracker.getFloat(GL_BLEND_COLOR, color);
        assertEquals(0.1f, color.get(0), 1e-6f);
        assertEquals(0.4f, color.get(3), 1e-6f);
    }
}
