package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The grass-moire seat (NEON-SEAT-BUNDLE S6): on the axis path, a greedy-merged
 * face tiles its sprite with fract(fragLocalUv), and the implicit derivatives of
 * that expression spike by a whole atlas cell wherever a 2x2 fragment quad
 * straddles the wrap boundary - those quads alone jump to the deepest mip and
 * alternate with their mip 0-1 neighbours as a regular moire / diagonal hatch.
 * Vanilla GL never sees the spike because each block face carries continuous
 * UVs. The fix keeps the composed uv identical but fetches with explicit
 * gradients taken from the UNWRAPPED local coordinate, which stays finite and
 * continuous across the boundary. These pins hold that shape: the axis stage
 * (and its generated capture variant) must not fall back to an implicit-LOD
 * fetch, and the general stage - which never used fract() - must stay in its
 * original form.
 */
class AxisFragmentGradientContractTest {

    private static final String GRADIENT_FETCH =
            "textureGrad(atlas, uv, dFdx(fragLocalUv) * fog.invAtlasCells, dFdy(fragLocalUv) * fog.invAtlasCells)";

    @Test
    void axisFragmentFetchesWithExplicitGradientsOfTheUnwrappedLocalUv() {
        for (String source : new String[]{
                Lane1Shaders.TERRAIN_FRAGMENT, Lane1Shaders.TERRAIN_FRAGMENT_CAPTURE}) {
            assertTrue(source.contains("layout(location = 0) flat in vec2 fragCellUv;"),
                    "the cell origin UV is pre-multiplied flat from the vertex stage");
            assertTrue(source.contains("vec2 invAtlasCells;"),
                    "the cell reciprocal comes from the FogBlock uniform");
            assertTrue(source.contains("uv = fragCellUv + fract(fragLocalUv) * fog.invAtlasCells;"),
                    "the composed atlas UV is unchanged: cell select plus fract tiling");
            assertTrue(source.contains(GRADIENT_FETCH),
                    "the fetch's gradients come from the unwrapped local coordinate");
            assertTrue(source.contains("if (fragTiled > 0.5)"),
                    "the explicit-gradient fetch is the tiled (merged-face) branch");
            assertTrue(source.contains("texel = texture(atlas, uv);"),
                    "the implicit-LOD fetch is confined to the single-cell branch, whose local UV has no fract() wrap");
            assertFalse(source.contains("dFdx(fract(fragLocalUv))"),
                    "the gradients must not pass through fract() - that is the spike itself");
            assertFalse(source.contains("dFdy(fract(fragLocalUv))"),
                    "the gradients must not pass through fract() - that is the spike itself");
        }
    }

    @Test
    void generalFragmentKeepsItsImplicitFetch() {
        // The general stream composes its atlas UV in the vertex stage and never
        // tiles with fract(), so it has no wrap-boundary spike to fix; changing
        // its fetch form would be scope creep with its own LOD behaviour delta.
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT.contains("texture(atlas, fragAtlasUv)"),
                "the general stage keeps its original implicit-LOD fetch for untiled quads");
        assertTrue(Lane1Shaders.GENERAL_FRAGMENT.contains("if (fragTiled > 0.5)"),
                "explicit-gradient fetch in the general stage is gated strictly to tiled flat-water merges");
    }

    @Test
    void axisFragmentCompilesToSpirV() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        byte[] words = ModShaderCompiler.compile(Lane1Shaders.TERRAIN_FRAGMENT, false);
        assertTrue(words != null && words.length > 4, "the axis fragment compiles");
        int magic = java.nio.ByteBuffer.wrap(words)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0);
        assertTrue(magic == 0x07230203, "the compiled module carries the SPIR-V magic word");
    }
}
