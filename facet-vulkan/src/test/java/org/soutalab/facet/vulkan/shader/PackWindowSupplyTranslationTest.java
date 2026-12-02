package org.soutalab.facet.vulkan.shader;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.PackDrawData;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.shader.compiler.PackSpirvCompiler;
import org.soutalab.facet.vulkan.pack.SpirvReflection;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The window lowering's behaviour (pack conversion audit P0-4): a Lane 2
 * catalog program lowered through {@code translatePackWindow} carries its
 * per-draw supply in the native form - the eight draw fields leave the
 * frame block (which keeps the plan's size and its frame members), their
 * references are redirected at the draw record by the header's defines, the
 * record array sits at set 0 binding 47, and the atlas sampler - the one
 * descriptor whose value is the draw's own texture - is declared in set 1.
 * The plain lowering of the same sources keeps the pre-P0-4 shape, which is
 * what every non-window program still gets.
 */
class PackWindowSupplyTranslationTest {

    private static final String WINDOW_VSH = """
            #version 120
            attribute vec2 position;
            uniform mat4 iris_ModelViewMatrix;
            uniform mat4 iris_ProjectionMatrix;
            varying vec2 uv;
            void main(void) {
                gl_Position = iris_ProjectionMatrix * iris_ModelViewMatrix
                        * vec4(position, 0.0, 1.0);
                uv = position * 0.5 + 0.5;
            }
            """;

    private static final String WINDOW_FSH = """
            #version 120
            varying vec2 uv;
            uniform sampler2D tex;
            uniform vec4 iris_ColorModulator;
            uniform int renderStage;
            uniform int frameCounter;
            void main() {
                vec4 c = texture2D(tex, uv) * iris_ColorModulator;
                gl_FragColor = c + vec4(float(renderStage + frameCounter) * 0.0);
            }
            """;

    /** The plan layout: the draw fields and one frame field, std140 order. */
    private static PackUniformLayout layout() {
        return new PackUniformLayout(List.of(
                new PackUniformLayout.UniformField("iris_ModelViewMatrix",
                        PackUniformLayout.UniformType.MAT4, 0, 64),
                new PackUniformLayout.UniformField("iris_ProjectionMatrix",
                        PackUniformLayout.UniformType.MAT4, 64, 64),
                new PackUniformLayout.UniformField("iris_ColorModulator",
                        PackUniformLayout.UniformType.VEC4, 128, 16),
                new PackUniformLayout.UniformField("renderStage",
                        PackUniformLayout.UniformType.INT, 144, 4),
                new PackUniformLayout.UniformField("frameCounter",
                        PackUniformLayout.UniformType.INT, 148, 4)),
                160);
    }

    private static String blockBody(String lowered) {
        int start = lowered.indexOf("uniform FacetModUniforms {");
        assertTrue(start >= 0, "no FacetModUniforms block in:\n" + lowered);
        int end = lowered.indexOf("};", start);
        assertTrue(end > start, "unterminated FacetModUniforms block in:\n" + lowered);
        return lowered.substring(start, end);
    }

    @Test
    void windowLoweringMovesTheDrawFieldsOutOfTheFrameBlock() {
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result result = ModGlslTranslator.translatePackWindow(
                    WINDOW_VSH, WINDOW_FSH, null, layout());
            assertNull(result.failure(), () -> "unexpected failure: " + result.failure());

            // The header lands in both stages: the record, the pushed index,
            // and one define per draw field the program declares.
            for (String stage : new String[]{result.vertex(), result.fragment()}) {
                assertTrue(stage.contains(
                                "layout(set = 0, binding = 47, std430) readonly buffer"
                                        + " FacetDrawDataBuffer {"),
                        "the draw record array is not declared:\n" + stage);
                assertTrue(stage.contains("layout(offset = 8) int facetDrawIndex;"),
                        "the draw index is not pushed at offset 8:\n" + stage);
            }
            assertTrue(result.vertex().contains(
                            "#define iris_ModelViewMatrix facetDrawData[facetDrawIndex].mv"),
                    result.vertex());
            assertTrue(result.fragment().contains(
                            "#define iris_ColorModulator"
                                    + " facetDrawData[facetDrawIndex].colorModulator"),
                    result.fragment());
            assertTrue(result.fragment().contains(
                            "#define renderStage facetDrawData[facetDrawIndex].renderStage"),
                    result.fragment());

            // The frame block keeps the plan's size and its frame member; the
            // draw fields are no longer members of it, in either stage.
            assertEquals(160, result.uniformBlockSize(),
                    "the frame block no longer carries the plan's size");
            for (String stage : new String[]{result.vertex(), result.fragment()}) {
                String block = blockBody(stage);
                assertTrue(block.contains("frameCounter"),
                        "the frame member left the block:\n" + block);
                assertFalse(block.contains("iris_ModelViewMatrix"),
                        "the draw field is still a block member:\n" + block);
                assertFalse(block.contains("iris_ColorModulator"),
                        "the draw field is still a block member:\n" + block);
                assertFalse(block.contains("renderStage"),
                        "the draw field is still a block member:\n" + block);
            }
            assertTrue(result.uniforms().stream()
                            .noneMatch(member -> PackDrawData.isDrawField(member.name())),
                    "a draw field survived in the lowered member list");
            assertTrue(result.uniforms().stream()
                            .anyMatch(member -> member.name().equals("frameCounter")),
                    "the frame member left the lowered member list");

            // The atlas sampler rides the material set; nothing else moves.
            assertTrue(result.fragment().contains("layout(set = 1"),
                    "the atlas sampler is not declared in set 1:\n" + result.fragment());
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    @Test
    void plainLoweringOfTheSameSourcesKeepsTheBlockShape() {
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result result = ModGlslTranslator.translatePack(
                    WINDOW_VSH, WINDOW_FSH, layout());
            assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
            assertFalse(result.fragment().contains("FacetDrawDataBuffer"),
                    "the plain lowering grew the draw supply");
            String block = blockBody(result.fragment());
            assertTrue(block.contains("iris_ColorModulator"),
                    "the plain lowering lost the per-draw member:\n" + block);
            assertFalse(result.fragment().contains("layout(set = 1"),
                    "the plain lowering moved the atlas sampler:\n" + result.fragment());
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    @Test
    void windowSupplyCompileDeclaresTheDrawBufferInPlanAndSpirv() {
        ModPushConstantLimit.noteDevice(128);
        try {
            PackSpirvCompiler.CompiledProgram compiled =
                    PackSpirvCompiler.SHADERC.compileGraphicsWindowSupply(
                            "gbuffers_entities", WINDOW_VSH, WINDOW_FSH, null, layout());
            assertNotNull(compiled, "the window-supply compile produced no program");
            assertTrue(compiled.bindings().find(PackDrawData.BINDING)
                            .map(binding -> binding.kind()
                                    == DescriptorBindingPlan.Kind.STORAGE_BUFFER)
                            .orElse(false),
                    "the binding plan declares no storage buffer at the draw binding");
            boolean spirvDrawBuffer = false;
            boolean spirvMaterialSampler = false;
            for (int[] words : new int[][]{
                    compiled.spirv().vertexWords(), compiled.spirv().fragmentWords()}) {
                for (SpirvReflection.DescriptorVariable variable
                        : SpirvReflection.reflect(words).descriptors()) {
                    spirvDrawBuffer |= variable.set() == 0
                            && variable.binding() == PackDrawData.BINDING;
                    spirvMaterialSampler |= variable.set() == 1 && variable.binding() == 0;
                }
            }
            assertTrue(spirvDrawBuffer,
                    "the compiled SPIR-V declares no descriptor at set 0 binding 47");
            assertTrue(spirvMaterialSampler,
                    "the compiled SPIR-V declares no sampler at set 1 binding 0");
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }
}
