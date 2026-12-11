package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.nio.IntBuffer;
import java.util.List;

import org.soutalab.facet.vulkan.DrawSampleAudit;
import org.soutalab.facet.vulkan.TestInstances;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** q-0909 vertex light capture: pure aggregation and wiring contracts.
 * The frontend seats (arming in the constructor, the bind census at the
 * descriptor bind, the drain at presentation) need a live frame and are
 * structural, documented here per AGENTS.md; the gate, the census entry,
 * the drain's empty state and the aggregation are executed below. */
class VertexLightCaptureTest {

    @Test
    void aggregateCountsZeroTexelsSeparately() {
        int[] raw = new int[VertexLightCapture.CAPACITY * 4];
        // entry 0: live lightUv, black sample; entry 1: same uv, live sample.
        raw[0] = VertexLightCapture.packLightUv(0.5f, 0.25f);
        raw[1] = SampledTexelCapture.packTexel(0f, 0f, 0f, 1f);
        raw[2] = 7;
        raw[3] = VertexLightCapture.STREAM_AXIS;
        raw[4] = VertexLightCapture.packLightUv(0.5f, 0.25f);
        raw[5] = SampledTexelCapture.packTexel(1f, 1f, 1f, 1f);
        raw[6] = 11;
        raw[7] = VertexLightCapture.STREAM_GENERAL;
        List<String> lines = VertexLightCapture.aggregate(IntBuffer.wrap(raw));
        assertTrue(lines.get(0).contains("captured=2"), lines.get(0));
        assertTrue(lines.get(0).contains("zeroTexel=1"), lines.get(0));
        assertEquals(3, lines.size(), lines.toString());
    }

    @Test
    void productionVertexStagesCarryNoCaptureMachinery() {
        assertFalse(Lane1Shaders.AXIS_VERTEX.contains("vertexLightEntries"));
        assertFalse(Lane1Shaders.GENERAL_VERTEX.contains("vertexLightEntries"));
    }

    @Test
    void captureVariantsSampleOnceAndRecord() {
        for (String variant : new String[]{
                Lane1Shaders.AXIS_VERTEX_CAPTURE, Lane1Shaders.GENERAL_VERTEX_CAPTURE}) {
            assertTrue(variant.contains("binding = " + VertexLightCapture.CAPTURE_BINDING), "capture binding");
            assertTrue(variant.contains("sampleLightMap(lightSums)"), "the real sample");
            assertTrue(variant.contains("vertexLightEntries[uint(gl_VertexIndex)"), "vertex-index key");
            assertTrue(variant.contains("packUnorm4x8(vec4(sampledLight, 1.0))"), "sampled rgb recorded");
            assertTrue(variant.contains("fragColor.rgb *= (sampledLight + evaluateLights"),
                    "the captured value is the value folded into fragColor");
        }
    }

    @Test
    void frontendWiresTheCaptureFamilyAndBindCensus() throws Exception {
        // The capture family is off unless its probe arms it: production
        // runs carry no capture machinery.
        assertFalse(VertexLightCapture.armed(),
                "the vertex capture is gated off by default");
        assertEquals("facet.debug.vertexLightCapture", VertexLightCapture.PROBE);

        // The bind census entry the frontend calls at every terrain bind
        // is a no-op while its own audit is disabled.
        assertFalse(DrawSampleAudit.enabled());
        DrawSampleAudit.noteBind(0, 0, false, 0L, 0L);
        DrawSampleAudit.noteBind(1, 2, true, 123L, 456L);

        // The drain the frontend calls at presentation returns quietly
        // when no capture buffer was built (the unarmed state).
        Lane1TerrainFrontend frontend = TestInstances.allocate(Lane1TerrainFrontend.class);
        Method dump = Lane1TerrainFrontend.class.getDeclaredMethod("dumpVertexLightCapture");
        dump.setAccessible(true);
        dump.invoke(frontend);

        // Packing round-trips and clamps, so the drain names the sampled uv.
        int packed = VertexLightCapture.packLightUv(0.5f, 0.25f);
        assertEquals(0.5f, VertexLightCapture.lightU(packed), 0.001f);
        assertEquals(0.25f, VertexLightCapture.lightV(packed), 0.001f);
        assertEquals(0.0f, VertexLightCapture.lightU(VertexLightCapture.packLightUv(-1f, 2f)));
        assertEquals(1.0f, VertexLightCapture.lightV(VertexLightCapture.packLightUv(-1f, 2f)));

        // An unwritten capture buffer aggregates to the empty census line.
        List<String> lines = VertexLightCapture.aggregate(IntBuffer.wrap(new int[16]));
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("captured=0"), lines.get(0));
        assertTrue(lines.get(0).contains("zeroTexel=0"), lines.get(0));
    }
}
