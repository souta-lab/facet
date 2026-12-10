package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** q-0909 vertex light capture: pure aggregation and source wiring contracts. */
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
            assertTrue(variant.contains("textureLod(lightMap, lightUv, 0.0)"), "the real sample");
            assertTrue(variant.contains("vertexLightEntries[uint(gl_VertexIndex)"), "vertex-index key");
            assertTrue(variant.contains("packUnorm4x8(vec4(sampledLight, 1.0))"), "sampled rgb recorded");
            assertTrue(variant.contains("fragColor.rgb *= (sampledLight + evaluateLights"),
                    "the captured value is the value folded into fragColor");
        }
    }

    @Test
    void frontendWiresTheCaptureFamilyAndBindCensus() throws IOException {
        Path direct = Paths.get("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        Path path = Files.exists(direct) ? direct : Paths.get("..").resolve(direct);
        String frontend = Files.readString(path);
        assertTrue(frontend.contains("VertexLightCapture.armed()"));
        assertTrue(frontend.contains("DrawSampleAudit.noteBind(slot, kindOrdinal, general, boundSet, layout)"));
        assertTrue(frontend.contains("dumpVertexLightCapture()"));
    }
}
