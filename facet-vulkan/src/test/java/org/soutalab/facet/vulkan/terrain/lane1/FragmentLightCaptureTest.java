package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import java.nio.IntBuffer;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** q-0919 fragment capture (aggregation) + q-0928 output-capture wiring contracts. */
class FragmentLightCaptureTest {
    @Test void aggregateCountsZeroAndLive() {
        int[] raw = new int[FragmentLightCapture.STRIDE * 4];
        raw[0]=SampledTexelCapture.packTexel(0f,0f,0f,1f); raw[1]=Float.floatToIntBits(0.0f); raw[2]=FragmentLightCapture.STREAM_AXIS; raw[3]=1;
        raw[4]=SampledTexelCapture.packTexel(0.98f,0.98f,0.98f,1f); raw[5]=Float.floatToIntBits(0.0f); raw[6]=FragmentLightCapture.STREAM_GENERAL; raw[7]=1;
        raw[8]=SampledTexelCapture.packTexel(0.98f,0.98f,0.98f,1f); raw[9]=Float.floatToIntBits(0.5f); raw[10]=FragmentLightCapture.STREAM_GENERAL; raw[11]=1;
        List<String> lines = FragmentLightCapture.aggregate(IntBuffer.wrap(raw));
        assertTrue(lines.get(0).contains("captured=3"), lines.get(0));
        assertTrue(lines.get(0).contains("zeroRgb=1"), lines.get(0));
        assertTrue(lines.get(0).contains("nearBlack=1"), lines.get(0));
    }
    @Test void variantsRecordFinalOutputAtBinding12() {
        for (String v : new String[]{Lane1Shaders.TERRAIN_FRAGMENT_FRAGLIGHT, Lane1Shaders.GENERAL_FRAGMENT_FRAGLIGHT}) {
            assertTrue(v.contains("binding = 12"), "binding");
            assertTrue(v.contains("packUnorm4x8(vec4(rgb, 1.0))"), "final rgb recorded");
            assertFalse(v.contains("packUnorm4x8(fragColor)"), "entry varying no longer recorded");
            assertTrue(v.contains("fragmentLightEntries[px.y * 2048 + px.x]"), "fragcoord key");
            assertTrue(v.contains("vec3 rgb = texel.rgb * fragColor.rgb;"), "production multiply kept");
            assertTrue(v.contains("rgb = mix(rgb, fog.fogColor.rgb, clamp(fragFogFactor, 0.0, 1.0));"), "production fog mix kept");
            int write = v.indexOf("packUnorm4x8(vec4(rgb, 1.0))");
            int assign = v.indexOf("outColor = vec4(rgb, texel.a * fragColor.a);");
            assertTrue(write >= 0 && assign > write, "capture write precedes the outColor assignment");
        }
        assertFalse(Lane1Shaders.TERRAIN_FRAGMENT.contains("fragmentLightEntries"));
        assertFalse(Lane1Shaders.GENERAL_FRAGMENT.contains("fragmentLightEntries"));
    }
}
