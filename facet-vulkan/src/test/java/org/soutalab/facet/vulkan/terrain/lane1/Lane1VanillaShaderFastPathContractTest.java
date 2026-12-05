package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

/**
 * Contract tests for the generic-path vanilla Lane 1 shader fast paths:
 * <ul>
 *   <li>Dedicated Early-Z opaque fragment stages ({@link Lane1Shaders#TERRAIN_FRAGMENT_OPAQUE},
 *       {@link Lane1Shaders#GENERAL_FRAGMENT_OPAQUE}) with no dead {@code discard} for SOLID.</li>
 *   <li>Uniform {@code pc.lightCount <= 0} early-out in {@code evaluateLights} so vanilla frames
 *       skip per-vertex host-visible light-mask SSBO fetches.</li>
 *   <li>32-bit slab quad-index arithmetic ({@code uint(d.generalOffset) / 84u},
 *       {@code uint(d.axisOffset) >> 4u}) avoiding 64-bit software integer division.</li>
 *   <li>Vertex-stage lightmap texel-center UV precomputation.</li>
 * </ul>
 */
class Lane1VanillaShaderFastPathContractTest {

    @Test
    void opaqueFragmentVariantsEnableEarlyZWithoutDiscardAndCompile() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        for (String source : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT_OPAQUE,
                Lane1Shaders.GENERAL_FRAGMENT_OPAQUE
        }) {
            assertTrue(source.contains("layout(early_fragment_tests) in;"),
                    "opaque fragment stage must declare early_fragment_tests");
            assertFalse(source.contains("discard"),
                    "opaque fragment stage must not contain discard");
            assertTrue(source.contains("texture(lightMap, fragLightMap)"),
                    "fragment stage must sample precomputed lightmap UV directly");
            assertValidSpirv(ModShaderCompiler.compile(source, false));
        }
        // Cutout/translucent variants retain discard and do not force early_fragment_tests.
        for (String source : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT,
                Lane1Shaders.GENERAL_FRAGMENT
        }) {
            assertTrue(source.contains("if (texel.a < fog.alphaCutoff) discard;"),
                    "cutout/translucent fragment stage must keep alpha-test discard");
            assertFalse(source.contains("early_fragment_tests"),
                    "discarding fragment stage must not declare early_fragment_tests");
            assertValidSpirv(ModShaderCompiler.compile(source, false));
        }
    }

    @Test
    void vertexAndCullShadersUseLightCountEarlyOutAnd32BitSlabOffsets() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        for (String vertex : new String[]{Lane1Shaders.AXIS_VERTEX, Lane1Shaders.GENERAL_VERTEX}) {
            assertTrue(vertex.contains("if (pc.lightCount <= 0) return vec3(0.0);"),
                    "evaluateLights must early-out on uniform pc.lightCount <= 0");
            assertFalse(vertex.contains("d.generalOffset / 84u"),
                    "must not perform 64-bit integer division by 84");
            assertFalse(vertex.contains("d.axisOffset / 16u"),
                    "must not perform 64-bit integer division by 16");
            assertValidSpirv(ModShaderCompiler.compile(vertex, true));
        }
        assertTrue(Lane1Shaders.GENERAL_VERTEX.contains("uint(d.generalOffset) / 84u"));
        assertTrue(Lane1Shaders.AXIS_VERTEX.contains("uint(d.axisOffset) >> 4u"));

        for (String compute : new String[]{Lane1Shaders.CULL_COMPUTE, Lane1Shaders.SHADOW_CULL_COMPUTE}) {
            assertFalse(compute.contains("d.generalOffset / 84u"),
                    "cull compute must not perform 64-bit integer division by 84");
            assertFalse(compute.contains("d.axisOffset / 16u"),
                    "cull compute must not perform 64-bit integer division by 16");
            assertTrue(compute.contains("uint(d.generalOffset) / 84u"));
            assertTrue(compute.contains("uint(d.axisOffset) >> 4u"));
        }
    }

    private static void assertValidSpirv(byte[] bytes) {
        assertTrue(bytes != null && bytes.length > 4, "compiled SPIR-V must be non-empty");
        int magic = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getInt(0);
        assertEquals(0x07230203, magic, "compiled module must carry the SPIR-V magic word");
    }
}
