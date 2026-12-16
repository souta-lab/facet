package org.soutalab.facet.vulkan;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ExtendedFixedState;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1822: polygon-offset enables were fill-only. The raster ledger held GL_POLYGON_OFFSET_FILL alone,
 * Lane 2's group capture and fast-path snapshot read it regardless of the polygon mode, and Lane 3's
 * sink baked a bias only for fill-mode pipelines - so with glPolygonMode honoured (#1904) a GL_LINE
 * batch under GL_POLYGON_OFFSET_LINE drew unbiased, and one under only GL_POLYGON_OFFSET_FILL drew a
 * bias GL would not apply. These cases pin the seats the fix stands on, through the production code:
 * the per-mode ledger and its effective-enable selector (front mode governs, unknown = fill), the raw
 * capability door, query and attrib stack for 0x2A01/0x2A02, the Lane 2 merge-split rule, and the
 * Lane 3 sink's depth-bias predicate and state record.
 */
class Lane2PolygonOffsetEnablesContractTest {

    private static final int GL_POLYGON_OFFSET_FILL = 0x8037;
    private static final int GL_POLYGON_OFFSET_LINE = 0x2A02;
    private static final int GL_POLYGON_OFFSET_POINT = 0x2A01;
    private static final int[] GL_MODES = {
            VulkanPolygonModeState.GL_FILL, VulkanPolygonModeState.GL_LINE, VulkanPolygonModeState.GL_POINT};

    private final DirectGlCaptureEntry adapter;
    private final Method dispatch;
    private final Map<String, Integer> ids;
    private final Field installedField;
    private DirectGlCaptureEntry previousInstalled;

    Lane2PolygonOffsetEnablesContractTest() throws Exception {
        var constructor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        this.adapter = constructor.newInstance();
        this.dispatch = DirectGlCaptureEntry.class.getDeclaredMethod("dispatchArgs", GlFn.class, long[].class);
        this.dispatch.setAccessible(true);
        this.ids = DirectGlCaptureEntry.ids();
        this.installedField = DirectGlCaptureEntry.class.getDeclaredField("installed");
        this.installedField.setAccessible(true);
    }

    @BeforeEach
    void installStub() throws Exception {
        // A neighbouring test may have left a flush hook on the shared ledger.
        NativeRasterState.current().beforeChange(null);
        this.previousInstalled = (DirectGlCaptureEntry) this.installedField.get(null);
        this.installedField.set(null, this.adapter);
    }

    @AfterEach
    void restoreLedger() throws Exception {
        this.installedField.set(null, this.previousInstalled);
        DirectGlCaptureEntry.setCapability(GL_POLYGON_OFFSET_FILL, false);
        DirectGlCaptureEntry.setCapability(GL_POLYGON_OFFSET_LINE, false);
        DirectGlCaptureEntry.setCapability(GL_POLYGON_OFFSET_POINT, false);
        NativeRasterState raster = NativeRasterState.current();
        raster.polygonOffsetFillEnabled(false);
        raster.polygonOffsetLineEnabled(false);
        raster.polygonOffsetPointEnabled(false);
        raster.polygonMode(VulkanPolygonModeState.GL_FRONT_AND_BACK, VulkanPolygonModeState.GL_FILL);
    }

    private long call(String name, long... args) throws Exception {
        assertTrue(this.ids.containsKey(name), "must use the real adapter entry: " + name);
        long[] slots = new long[16];
        System.arraycopy(args, 0, slots, 0, args.length);
        return ((Long) this.dispatch.invoke(this.adapter, DirectGlCaptureEntry.row(this.ids.get(name)), slots))
                .longValue();
    }

    private long queryBoolean(int pname) throws Exception {
        var out = MemoryUtil.memAlloc(8);
        try {
            call("glGetBooleanv", pname, MemoryUtil.memAddress(out));
            return MemoryUtil.memGetByte(MemoryUtil.memAddress(out)) & 0xFFL;
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    // -- the ledger and its effective-enable selector -----------------------------------------

    @Test
    void effectiveEnableFollowsTheFrontModeAcrossEveryCombination() {
        for (int combo = 0; combo < 8; combo++) {
            boolean fill = (combo & 1) != 0;
            boolean line = (combo & 2) != 0;
            boolean point = (combo & 4) != 0;
            NativeRasterState raster = new NativeRasterState();
            raster.polygonOffsetFillEnabled(fill);
            raster.polygonOffsetLineEnabled(line);
            raster.polygonOffsetPointEnabled(point);
            String label = "fill=" + fill + " line=" + line + " point=" + point;
            assertEquals(fill, raster.polygonOffsetEnabledForMode(VulkanPolygonModeState.GL_FILL), label);
            assertEquals(line, raster.polygonOffsetEnabledForMode(VulkanPolygonModeState.GL_LINE), label);
            assertEquals(point, raster.polygonOffsetEnabledForMode(VulkanPolygonModeState.GL_POINT), label);
            assertEquals(fill, raster.polygonOffsetEnabledForMode(0x9999),
                    "an unknown mode reads the fill enable, as VulkanPolygonModeState.encode maps it: " + label);
            assertEquals(fill, raster.polygonOffsetEnabledForMode(0),
                    "the zeroed signature slot reads as fill too: " + label);
        }
    }

    @Test
    void fillOnlyUnderLineIsUnbiasedAndLineOnlyUnderLineIsBiased() {
        NativeRasterState raster = new NativeRasterState();
        raster.polygonOffset(1.0f, 2.0f);
        raster.polygonOffsetFillEnabled(true);
        raster.polygonMode(VulkanPolygonModeState.GL_FRONT_AND_BACK, VulkanPolygonModeState.GL_LINE);
        assertFalse(raster.polygonOffsetEffective(), "GL does not offset a line-mode polygon under the fill enable");
        raster.polygonOffsetLineEnabled(true);
        assertTrue(raster.polygonOffsetEffective());

        raster.polygonMode(VulkanPolygonModeState.GL_FRONT_AND_BACK, VulkanPolygonModeState.GL_POINT);
        assertFalse(raster.polygonOffsetEffective(), "point mode reads its own enable, off here");
        raster.polygonOffsetPointEnabled(true);
        assertTrue(raster.polygonOffsetEffective());

        // The front governs, Lane 2/Lane 3's rule from #1904: a back-only mode does not move the enable.
        raster.polygonMode(VulkanPolygonModeState.GL_FRONT_AND_BACK, VulkanPolygonModeState.GL_FILL);
        raster.polygonOffsetFillEnabled(false);
        raster.polygonMode(VulkanPolygonModeState.GL_BACK, VulkanPolygonModeState.GL_LINE);
        assertFalse(raster.polygonOffsetEffective(), "a fill front reads the fill enable whatever the back is");
    }

    @Test
    void effectiveEnableNeedsAnOffsetCall() {
        NativeRasterState raster = new NativeRasterState();
        raster.polygonOffsetFillEnabled(true);
        raster.polygonOffsetLineEnabled(true);
        raster.polygonOffsetPointEnabled(true);
        for (int mode : GL_MODES) {
            raster.polygonMode(VulkanPolygonModeState.GL_FRONT_AND_BACK, mode);
            assertFalse(raster.polygonOffsetEffective(), "no glPolygonOffset yet, mode " + mode);
        }
    }

    @Test
    void lineAndPointSettersFireTheBoundaryOnlyOnChange() {
        NativeRasterState raster = new NativeRasterState();
        List<String> boundaries = new ArrayList<>();
        raster.beforeChange(() -> boundaries.add("change"));
        raster.polygonOffsetLineEnabled(false);
        raster.polygonOffsetPointEnabled(false);
        assertEquals(0, boundaries.size(), "a write of the held value is not a state change");
        raster.polygonOffsetLineEnabled(true);
        assertEquals(1, boundaries.size());
        raster.polygonOffsetLineEnabled(true);
        assertEquals(1, boundaries.size());
        raster.polygonOffsetPointEnabled(true);
        assertEquals(2, boundaries.size());
        raster.polygonOffsetPointEnabled(false);
        assertEquals(3, boundaries.size());
        assertTrue(raster.polygonOffsetLineEnabled());
        assertFalse(raster.polygonOffsetPointEnabled());
        assertFalse(raster.polygonOffsetFillEnabled(), "the siblings leave the fill enable alone");
    }

    // -- the raw capability door, query and attrib stack ----------------------------------

    @Test
    void capabilityDoorWritesAndAnswersEachEnableApart() {
        NativeRasterState raster = NativeRasterState.current();
        DirectGlCaptureEntry.setCapability(GL_POLYGON_OFFSET_LINE, true);
        assertTrue(raster.polygonOffsetLineEnabled());
        assertFalse(raster.polygonOffsetPointEnabled());
        assertFalse(raster.polygonOffsetFillEnabled());
        assertTrue(DirectGlCaptureEntry.sharedEnabled(GL_POLYGON_OFFSET_LINE));
        assertFalse(DirectGlCaptureEntry.sharedEnabled(GL_POLYGON_OFFSET_POINT));

        DirectGlCaptureEntry.setCapability(GL_POLYGON_OFFSET_POINT, true);
        assertTrue(raster.polygonOffsetPointEnabled());
        assertTrue(DirectGlCaptureEntry.sharedEnabled(GL_POLYGON_OFFSET_POINT));

        DirectGlCaptureEntry.setCapability(GL_POLYGON_OFFSET_LINE, false);
        assertFalse(raster.polygonOffsetLineEnabled());
        assertFalse(DirectGlCaptureEntry.sharedEnabled(GL_POLYGON_OFFSET_LINE));
        assertTrue(raster.polygonOffsetPointEnabled());
    }

    @Test
    void rawEnableReachesTheLedgerAndTheQueries() throws Exception {
        NativeRasterState raster = NativeRasterState.current();
        call("glEnable", GL_POLYGON_OFFSET_LINE);
        assertTrue(raster.polygonOffsetLineEnabled());
        assertEquals(1, call("glIsEnabled", GL_POLYGON_OFFSET_LINE));
        assertEquals(1, queryBoolean(GL_POLYGON_OFFSET_LINE));
        assertEquals(0, queryBoolean(GL_POLYGON_OFFSET_POINT));
        call("glEnable", GL_POLYGON_OFFSET_POINT);
        assertTrue(raster.polygonOffsetPointEnabled());
        assertEquals(1, queryBoolean(GL_POLYGON_OFFSET_POINT));
        call("glDisable", GL_POLYGON_OFFSET_LINE);
        assertFalse(raster.polygonOffsetLineEnabled());
        assertEquals(0, call("glIsEnabled", GL_POLYGON_OFFSET_LINE));
        assertEquals(0, queryBoolean(GL_POLYGON_OFFSET_LINE));
    }

    @Test
    void theEnableBitSavesAndRestoresLineAndPoint() throws Exception {
        NativeRasterState raster = NativeRasterState.current();
        call("glEnable", GL_POLYGON_OFFSET_LINE);
        call("glDisable", GL_POLYGON_OFFSET_POINT);
        DirectGlCaptureEntry.pushAttrib(LegacyAttribSnapshot.ENABLE_BIT);
        call("glDisable", GL_POLYGON_OFFSET_LINE);
        call("glEnable", GL_POLYGON_OFFSET_POINT);
        assertFalse(raster.polygonOffsetLineEnabled());
        assertTrue(raster.polygonOffsetPointEnabled());
        DirectGlCaptureEntry.popAttrib();
        assertTrue(raster.polygonOffsetLineEnabled(), "an enable that was on at the push comes back on");
        assertFalse(raster.polygonOffsetPointEnabled(), "and one that was off comes back off");
    }

    // -- the Lane 2 merge split ----------------------------------------------------------

    @Test
    void offsetSplitsOnTheEnableAndOnParametersOnlyWhileItApplies() {
        assertFalse(Lane2ImmediateRecorder.facet$polygonOffsetSplits(false, 0f, 0f, false, 0f, 0f));
        assertTrue(Lane2ImmediateRecorder.facet$polygonOffsetSplits(false, 1f, 2f, true, 1f, 2f),
                "an effective enable that turned on splits the open group");
        assertTrue(Lane2ImmediateRecorder.facet$polygonOffsetSplits(true, 1f, 2f, false, 1f, 2f),
                "and one that turned off");
        assertFalse(Lane2ImmediateRecorder.facet$polygonOffsetSplits(true, 1f, 2f, true, 1f, 2f));
        assertTrue(Lane2ImmediateRecorder.facet$polygonOffsetSplits(true, 1f, 2f, true, 3f, 2f),
                "a moved factor splits while the offset applies");
        assertTrue(Lane2ImmediateRecorder.facet$polygonOffsetSplits(true, 1f, 2f, true, 1f, 4f),
                "a moved units value splits while the offset applies");
        assertFalse(Lane2ImmediateRecorder.facet$polygonOffsetSplits(false, 1f, 2f, false, 3f, 4f),
                "a disabled offset issues no bias, so its parameters cannot split");
    }

    // -- the Lane 3 sink -------------------------------------------------------------------

    @Test
    void sinkDepthBiasSelectsTheEnableByModeOnTriangleTopologiesOnly() {
        int[] keyModes = {RenderStateKey.POLYGON_FILL, RenderStateKey.POLYGON_LINE, RenderStateKey.POLYGON_POINT};
        for (int combo = 0; combo < 8; combo++) {
            boolean fill = (combo & 1) != 0;
            boolean line = (combo & 2) != 0;
            boolean point = (combo & 4) != 0;
            ExtendedFixedState state = state(fill, line, point);
            for (int mode : keyModes) {
                RenderStateKey key = RenderStateKey.builder().polygonMode(mode).build();
                boolean modeEnable = mode == RenderStateKey.POLYGON_LINE ? line
                        : mode == RenderStateKey.POLYGON_POINT ? point : fill;
                for (PrimitiveTopology topology : PrimitiveTopology.values()) {
                    boolean triangleFamily = switch (topology) {
                        case TRIANGLES, TRIANGLE_STRIP, TRIANGLE_FAN,
                                TRIANGLES_ADJACENCY, TRIANGLE_STRIP_ADJACENCY -> true;
                        default -> false;
                    };
                    assertEquals(modeEnable && triangleFamily,
                            VulkanDirectGlSink.useDepthBias(state, key, topology),
                            "fill=" + fill + " line=" + line + " point=" + point
                                    + " mode=" + mode + " topology=" + topology);
                }
            }
        }
    }

    @Test
    void extendedStateDiscriminatesLineAndPointEnables() {
        ExtendedFixedState none = state(false, false, false);
        ExtendedFixedState line = state(false, true, false);
        ExtendedFixedState point = state(false, false, true);
        assertNotEquals(none, line);
        assertNotEquals(none, point);
        assertNotEquals(line, point);
        assertNotEquals(none.hash(), line.hash(), "the pipeline cache key must see the line enable");
        assertNotEquals(none.hash(), point.hash(), "and the point enable");
        assertNotEquals(line.hash(), point.hash());
        assertEquals(line, state(false, true, false));
        // The fill-only forms carry line/point off, so existing callers keep their state.
        ExtendedFixedState fillOnly = ExtendedFixedState.of(1, 0, 1, 0, 0, 0, 0, 0, 0, 0,
                1, 3, 7, 0, -1, -1, 0, 0, 0, 7, 0, -1, -1, 0, 0, 0, true, true, 1.0f, 2.0f,
                0, 0, 80, 60, false, 0, 0, -1, -1, 1.0f, 0.0f, 1.0f, 1.0f);
        assertEquals(state(true, false, false), fillOnly);
        assertFalse(fillOnly.polygonOffsetLineEnabled());
        assertFalse(fillOnly.polygonOffsetPointEnabled());
    }

    private static ExtendedFixedState state(boolean fill, boolean line, boolean point) {
        return ExtendedFixedState.of(1, 0, 1, 0, 0, 0, 0, 0, 0, 0,
                1, 3, 7, 0, -1, -1, 0, 0, 0, 7, 0, -1, -1, 0, 0, 0, true, fill, line, point, 1.0f, 2.0f,
                0, 0, 80, 60, false, 0, 0, -1, -1, 1.0f, 0.0f, 1.0f, 1.0f, List.of());
    }
}
