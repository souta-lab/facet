package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The baked-shade contract (GRASS-SHADE-ORIGIN-CHECK-2026-11-29 section 6, closing the
 * L-1b line of ledger R-116): the general vertex shader multiplies the record's shade
 * word into fragColor beside the tint and the corner AO factor. The pre-2026-11-29
 * form derived the shade in the shader from the packed normal's dominant axis (the
 * L-1b transcription this test used to pin): axis normals agreed with vanilla's
 * table, but a cross quad's 45-degree normal tied to the X shade 0.6 where vanilla
 * applies no shade at all ({@code shade: false}), so every cross plant rendered a
 * uniform 0.6 darker. The shader-side derivation is deleted, not adjusted: these
 * pins hold the shader to the record word and forbid the derivation's return. The
 * word's supply at table build was itself corrected by R-363: the vertex-colour
 * capture it originally read measured white on every quad of the real runtime
 * (LEG-GRASS-SHADE-CENSUS-2026-12-02), so the table now computes the game's own
 * lighter diffuse from the quad's shade flag and corner normal - pinned beside its
 * definition (forge122's shade-supply test).
 */
class GeneralShaderShadeContractTest {

    @Test
    void generalVertexCompilesToSpirV() {
        assertTrue(ModShaderCompiler.available(),
                "shaderc must be available in test runtime: " + ModShaderCompiler.unavailableReason());
        byte[] words = ModShaderCompiler.compile(Lane1Shaders.GENERAL_VERTEX, true);
        assertTrue(words != null && words.length > 4, "the general vertex shader compiles");
        int magic = java.nio.ByteBuffer.wrap(words)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt(0);
        assertEquals(0x07230203, magic, "the compiled module carries the SPIR-V magic word");
    }

    @Test
    void shadeComesFromTheRecordWord() {
        String shader = Lane1Shaders.GENERAL_VERTEX;
        assertTrue(shader.contains(
                        "int shadeWord = floatBitsToInt(generalWords[wordBase + 20u]);"),
                "the shade is read from record word 20, the baked shade word");
        assertTrue(shader.contains("float shade = float(shadeWord & 255) / 255.0;"),
                "the shade word's low byte decodes over 255");
        assertTrue(shader.contains("fragColor = vec4(tint * aoFactor * shade, alpha);"),
                "the shade multiplies the tint into fragColor, beside the corner AO factor");
    }

    @Test
    void normalDerivedShadeIsGone() {
        String shader = Lane1Shaders.GENERAL_VERTEX;
        assertFalse(shader.contains("generalShade"),
                "no shade may be derived from the geometric normal anymore");
        assertFalse(shader.contains("153.0 / 255.0"),
                "the derived table's west/east value must not survive in the shader");
    }

    @Test
    void shadeRidesAtRecordWord20() {
        // GeneralQuad.writeTo places the shade byte at byte offset 80 of the 84 B
        // record; the shader's wordBase + 20 must be that same word.
        GeneralQuad quad = new GeneralQuad(new float[12], 0, 0, 0, 0,
                GeneralQuad.FULL_SPRITE_UV_PACKED, 153);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment segment = arena.allocate(GeneralQuad.BYTE_SIZE);
            quad.writeTo(segment, 0L);
            // Since WATER-02 the word packs the baked alpha in its second byte; this
            // quad predates the alpha field, so its alpha is the opaque default.
            assertEquals(153 | (GeneralQuad.NO_ALPHA << 8),
                    segment.get(ValueLayout.JAVA_INT, 20L * Integer.BYTES),
                    "the shade byte sits at word 20 of the record");
            assertEquals(21L, GeneralQuad.BYTE_SIZE / Integer.BYTES,
                    "the record is 21 words, so wordBase + 20 stays inside it");
        }
    }
}
