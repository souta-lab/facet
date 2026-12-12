package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for issue #1129: {@link VulkanImmediateFormats#POSITION_NORMAL} (and
 * {@link VulkanImmediateFormats#POSITION_TEX_NORMAL_FLOAT}) carry no per-vertex colour attribute and must
 * capture and track {@code glColor4f} as group state, rather than falling back to opaque white (1, 1, 1, 1).
 * Also verifies the lit {@code POSITION_NORMAL} vertex shaders forward {@code record.u_AlphaColour} (which
 * carries {@code alphaRef} in {@code .x}) to {@code v_Matte} instead of {@code record.u_TexPad} (which carries
 * {@code base.a} in {@code .x}). The same pin covers the lit {@code POSITION_TEX_NORMAL} /
 * {@code POSITION_TEX_NORMAL_FLOAT} shaders (the 9/11 layouts): their fragment stages consume
 * {@code v_Matte} exactly as the unlit forms' do, so forwarding {@code u_TexPad} there made the
 * alpha-test threshold the current colour's alpha and the combine mix read the pad slots instead
 * of the current colour.
 *
 * <p>Execution conversion (issue #451): the format classification is exercised exhaustively over every
 * allocated id (and the ids just outside the range) against {@link VulkanImmediateFormats#usesCurrentColor}
 * and cross-checked against {@link VulkanImmediateFormats#alphaOffset}. The shader half stays a documented
 * structural pin: which record field a shader forwards is a property of the shipped shader text itself,
 * and no device-free seat compiles these record shaders.
 */
class ImmediateCurrentColorFormatContractTest {

    /** The layouts that must snapshot the current GL colour: colourless ones plus ITEM, which modulates by it. */
    private static final Set<Integer> CURRENT_COLOR_FORMATS = Set.of(
            VulkanImmediateFormats.ITEM,
            VulkanImmediateFormats.POSITION_TEX,
            VulkanImmediateFormats.POSITION,
            VulkanImmediateFormats.POSITION_TEX_NORMAL,
            VulkanImmediateFormats.POSITION_NORMAL,
            VulkanImmediateFormats.POSITION_TEX_NORMAL_FLOAT);

    @Test
    void colorlessAndItemFormatsUseCurrentColor() {
        for (int id : CURRENT_COLOR_FORMATS) {
            assertTrue(VulkanImmediateFormats.usesCurrentColor(id),
                    "format " + id + " must track glColor4f as group state");
        }
    }

    @Test
    void perVertexColoredFormatsDoNotUseCurrentColor() {
        assertFalse(VulkanImmediateFormats.usesCurrentColor(0));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.POSITION_COLOR));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.POSITION_TEX_COLOR));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.BLOCK));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.PARTICLE));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.POSITION_TEX_COLOR_NORMAL));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.POSITION_COLOR_TEXGEN));
        assertFalse(VulkanImmediateFormats.usesCurrentColor(VulkanImmediateFormats.COMBINE4));
    }

    @Test
    void classificationIsExhaustiveOverEveryAllocatedId() {
        for (int id = -2; id <= VulkanImmediateFormats.COUNT + 2; id++) {
            assertEquals(CURRENT_COLOR_FORMATS.contains(id),
                    VulkanImmediateFormats.usesCurrentColor(id),
                    "usesCurrentColor(" + id + ") must match the named set exactly");
        }
    }

    @Test
    void currentColorFormatsCarryNoPerVertexAlphaExceptItem() {
        // The reason these layouts need the current colour: there is no colour element
        // in the vertex to read alpha (or tint) from. ITEM is the one exception - it
        // carries a colour element and additionally modulates by the current colour.
        for (int id : CURRENT_COLOR_FORMATS) {
            if (id == VulkanImmediateFormats.ITEM) {
                assertEquals(15, VulkanImmediateFormats.alphaOffset(id),
                        "ITEM carries its colour element after the position");
            } else {
                assertEquals(-1, VulkanImmediateFormats.alphaOffset(id),
                        "format " + id + " has no per-vertex colour element");
            }
        }
    }

    @Test
    void litPositionNormalShadersForwardAlphaColourToMatte() throws IOException {
        Path base = Paths.get("src/main/shaders");
        if (!Files.isDirectory(base)) {
            base = Paths.get("facet-vulkan/src/main/shaders");
        }
        for (String name : new String[]{
                "immediate_position_normal_lit_records.vert",
                "immediate_position_normal_lit_array.vert"
        }) {
            String src = new String(Files.readAllBytes(base.resolve(name)), StandardCharsets.UTF_8);
            assertTrue(src.contains("v_Matte = record.u_AlphaColour;"),
                    name + " must forward record.u_AlphaColour (alphaRef in .x) to v_Matte");
            assertFalse(src.contains("v_Matte = vec4(record.u_TexPad"),
                    name + " must not put record.u_TexPad (base.a in .x) into v_Matte");
        }
    }

    @Test
    void litPositionTexNormalShadersForwardAlphaColourToMatte() throws IOException {
        Path base = Paths.get("src/main/shaders");
        if (!Files.isDirectory(base)) {
            base = Paths.get("facet-vulkan/src/main/shaders");
        }
        for (String name : new String[]{
                "immediate_position_tex_normal_lit_records.vert",
                "immediate_position_tex_normal_lit_array.vert"
        }) {
            String src = new String(Files.readAllBytes(base.resolve(name)), StandardCharsets.UTF_8);
            assertTrue(src.contains("v_Matte = record.u_AlphaColour;"),
                    name + " must forward record.u_AlphaColour (alphaRef in .x) to v_Matte");
            assertFalse(src.contains("v_Matte = vec4(record.u_TexPad"),
                    name + " must not put record.u_TexPad (base.a in .x) into v_Matte");
        }
        // The array fragment stage reads the displaced combine alpha reference at location 7;
        // the lit array vertex stage must forward it from u_TexPad.z like the unlit array form.
        String arraySrc = new String(Files.readAllBytes(
                base.resolve("immediate_position_tex_normal_lit_array.vert")), StandardCharsets.UTF_8);
        assertTrue(arraySrc.contains("v_CombineAlphaRef = record.u_TexPad.z;"),
                "immediate_position_tex_normal_lit_array.vert must forward record.u_TexPad.z"
                        + " as v_CombineAlphaRef");
    }
}
