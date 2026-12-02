/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.Std140UniformPacker;
import org.soutalab.facet.vulkan.pack.SpirvReflection;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compute lowering contract (Complementary audit INT-01 / INT-02 /
 * INT-10 + bug-hunt BH5-3): a compute source's loose uniforms fold into
 * the pack layout's block - array members included - its descriptors of
 * every spelling take bindings, the name table is read from the lowered
 * source the reflection describes, and each compute group patches
 * against its own stage's texture table. Before this contract, an array
 * field made the layout "not reproducible" (its length was dropped on
 * the way into the layout, and the check priced every field as a
 * one-element array), so the fold never happened and every compute
 * program with loose uniforms was refused whole.
 */
class PackComputeLoweringContractTest {

    private static Map<String, NamedDescriptorBinding> byName(
            PackSpirvCompiler.CompiledProgram compiled) {
        return compiled.namedBindings().stream()
                .collect(Collectors.toMap(NamedDescriptorBinding::name, Function.identity()));
    }

    private static PackUniformLayout layoutWith(Std140UniformPacker.ExtraUniform... extras) {
        return Std140UniformPacker.buildStandard(null, new ShaderFrameState(), List.of(extras))
                .layout();
    }

    @Test
    void arrayUniformFoldsIntoTheLayoutBlock() {
        PackUniformLayout layout = layoutWith(new Std140UniformPacker.ExtraUniform(
                "actinium_ClipPlane", PackUniformLayout.UniformType.VEC4, 16, 128, 8, null));
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform vec4 actinium_ClipPlane[8];
                uniform float frameTimeCounter;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                void main() {
                    vec4 c = texture(texIn, vec2(0.0)) + actinium_ClipPlane[3]
                            + vec4(frameTimeCounter * 0.0000001);
                    imageStore(imgOut, ivec2(0), c);
                }
                """;
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("array-fold", glsl, layout);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(3, named.size(), "block + sampler + image are all named: " + named.keySet());
        assertEquals(0, named.get("FacetPackUniforms").binding());
        assertEquals(DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                named.get("FacetPackUniforms").kind());
        assertEquals(1, named.get("texIn").binding());
        assertEquals(2, named.get("imgOut").binding());
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_IMAGE, named.get("imgOut").kind());

        // The folded block's array member sits at the layout's own offset:
        // the executor writes the block through the layout, so any other
        // offset reads padding as clip planes.
        int clipIndex = -1;
        for (int i = 0; i < layout.fields().size(); i++) {
            if (layout.fields().get(i).name().equals("actinium_ClipPlane")) {
                clipIndex = i;
            }
        }
        assertTrue(clipIndex >= 0, "layout carries the array field");
        SpirvReflection.ModuleInfo info =
                SpirvReflection.reflect(PackSpirvCompiler.computeWords(compiled));
        SpirvReflection.DescriptorVariable ubo = info.descriptors().stream()
                .filter(d -> d.kind() == SpirvReflection.DescriptorKind.UNIFORM_BUFFER)
                .findFirst()
                .orElseThrow(() -> new AssertionError("compute module declares no uniform buffer"));
        assertEquals(layout.fields().get(clipIndex).offsetBytes(),
                info.memberOffset(ubo.pointeeTypeId(), clipIndex),
                "actinium_ClipPlane sits at the layout offset in the folded block");
    }

    @Test
    void unsignedDescriptorSpellingsTakeBindings() {
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                layout(rgba32ui) uniform writeonly uimage2D imgU;
                uniform usampler2D texU;
                void main() {
                    uvec4 v = texture(texU, vec2(0.0));
                    imageStore(imgU, ivec2(0), v);
                }
                """;
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("unsigned", glsl, null);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(2, named.size(), "both unsigned descriptors are named: " + named.keySet());
        assertEquals(0, named.get("imgU").binding());
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_IMAGE, named.get("imgU").kind());
        assertEquals(1, named.get("texU").binding());
        assertEquals(DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER, named.get("texU").kind());
    }

    @Test
    void unnamedBufferBlockTakesABindingAndItsBlockName() {
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                buffer Data { float v; };
                uniform sampler2D texIn;
                void main() {
                    v = texture(texIn, vec2(0.0)).r;
                }
                """;
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("unnamed-buffer", glsl, null);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(2, named.size(), "buffer block + sampler are named: " + named.keySet());
        assertEquals(0, named.get("Data").binding());
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_BUFFER, named.get("Data").kind());
        assertEquals(1, named.get("texIn").binding());
    }

    @Test
    void multiDeclaratorUniformsFoldTogether() {
        PackUniformLayout layout = layoutWith(
                new Std140UniformPacker.ExtraUniform(
                        "a", PackUniformLayout.UniformType.FLOAT, 4, 4, 0, null),
                new Std140UniformPacker.ExtraUniform(
                        "b", PackUniformLayout.UniformType.FLOAT, 4, 4, 0, null));
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform float a, b;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                void main() {
                    vec4 c = texture(texIn, vec2(0.0)) + vec4(a + b);
                    imageStore(imgOut, ivec2(0), c);
                }
                """;
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("multi-declarator", glsl, layout);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                named.get("FacetPackUniforms").kind(),
                "both declarators folded into the block: " + named.keySet());
    }

    @Test
    void mixedDeclarationKeepsTheUnfoldedDeclaratorLooseAndIsRefused() {
        PackUniformLayout layout = layoutWith(
                new Std140UniformPacker.ExtraUniform(
                        "a", PackUniformLayout.UniformType.FLOAT, 4, 4, 0, null));
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform float a, notInTheLayout;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                void main() {
                    vec4 c = texture(texIn, vec2(0.0)) + vec4(a + notInTheLayout);
                    imageStore(imgOut, ivec2(0), c);
                }
                """;
        // The folded declarator must not drag its sibling into the block:
        // the sibling stays loose, GLSL for Vulkan refuses the program,
        // and the caller skips it - never a silent misread.
        assertThrows(RuntimeException.class,
                () -> PackSpirvCompiler.SHADERC.compileCompute("mixed", glsl, layout));
    }

    @Test
    void looseScanReadsEveryDeclaratorAndResolvesSymbolicSizes() {
        List<PackSpirvCompiler.LooseUniform> multi =
                PackSpirvCompiler.scanLooseUniforms("uniform float a, b;");
        assertEquals(List.of("a", "b"),
                multi.stream().map(PackSpirvCompiler.LooseUniform::name).toList());
        assertTrue(multi.stream().allMatch(u -> u.arrayLength() == 0),
                "undecorated declarators are scalars in the layout convention");

        List<PackSpirvCompiler.LooseUniform> mixed =
                PackSpirvCompiler.scanLooseUniforms("uniform float xs[2], y;");
        assertEquals(2, mixed.size());
        assertEquals(2, mixed.get(0).arrayLength());
        assertEquals(0, mixed.get(1).arrayLength());

        List<PackSpirvCompiler.LooseUniform> defined = PackSpirvCompiler.scanLooseUniforms(
                "#define N 4\nuniform vec4 pts[N];");
        assertEquals(1, defined.size());
        assertEquals(4, defined.get(0).arrayLength());

        List<PackSpirvCompiler.LooseUniform> consted = PackSpirvCompiler.scanLooseUniforms(
                "const int M = 2;\nuniform float w[M];");
        assertEquals(1, consted.size());
        assertEquals(2, consted.get(0).arrayLength());

        assertTrue(PackSpirvCompiler.scanLooseUniforms(
                "uniform float z[UNDEFINED_SIZE];").isEmpty(),
                "an unresolvable size is not harvested with a guessed geometry");
    }

    @Test
    void qualifiedBufferWithSpelledBindingKeepsIt() {
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                layout(std430, binding = 5) writeonly buffer Data { float v; };
                void main() {
                    vec4 c = texture(texIn, vec2(0.0));
                    v = c.r;
                    imageStore(imgOut, ivec2(0), c);
                }
                """;
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("qualified-buffer-bound", glsl, null);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(3, named.size(), "sampler + image + buffer are all named: " + named.keySet());
        assertEquals(0, named.get("texIn").binding());
        assertEquals(1, named.get("imgOut").binding());
        // The spelled binding survives: before the fix the buffer's span
        // started at the buffer keyword, so the qualifier run hid the
        // layout from the scan - binding 5 was never registered (the
        // assignment could hand it to another descriptor) and the
        // inserted layout landed between the qualifier and the keyword,
        // which is not GLSL, so the program failed to compile whole.
        assertEquals(5, named.get("Data").binding());
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_BUFFER, named.get("Data").kind());
        SpirvReflection.DescriptorVariable buffer = SpirvReflection
                .reflect(PackSpirvCompiler.computeWords(compiled)).descriptors().stream()
                .filter(d -> d.kind() == SpirvReflection.DescriptorKind.STORAGE_BUFFER)
                .findFirst()
                .orElseThrow(() -> new AssertionError("compute module declares no storage buffer"));
        assertEquals(5, buffer.binding(), "the compiled module carries the spelled binding");
    }

    @Test
    void qualifiedBufferWithoutLayoutTakesABinding() {
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                writeonly buffer Data { float v; };
                void main() {
                    vec4 c = texture(texIn, vec2(0.0));
                    v = c.r;
                    imageStore(imgOut, ivec2(0), c);
                }
                """;
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("qualified-buffer", glsl, null);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(3, named.size(), "sampler + image + buffer are all named: " + named.keySet());
        assertEquals(0, named.get("texIn").binding());
        assertEquals(1, named.get("imgOut").binding());
        // The inserted layout must land ahead of the qualifier run:
        // `writeonly layout(...) buffer` does not compile.
        assertEquals(2, named.get("Data").binding());
        assertEquals(DescriptorBindingPlan.Kind.STORAGE_BUFFER, named.get("Data").kind());
    }

    @Test
    void boolUniformFoldsWithItsOwnSpelling() {
        PackUniformLayout layout = layoutWith(new Std140UniformPacker.ExtraUniform(
                "flag", PackUniformLayout.UniformType.INT, 4, 4, 0, null));
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform bool flag;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                void main() {
                    vec4 c = texture(texIn, vec2(0.0));
                    imageStore(imgOut, ivec2(0), flag ? c : vec4(0.0));
                }
                """;
        // bool rides an INT plan field, but the folded block must declare
        // it bool: declared int, the source's boolean-context use is a
        // type error and the program is skipped whole (C4-02).
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("bool-fold", glsl, layout);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                named.get("FacetPackUniforms").kind(),
                "the bool uniform folded into the block: " + named.keySet());
    }

    @Test
    void unsignedVectorUniformFoldsWithItsOwnSpelling() {
        PackUniformLayout layout = layoutWith(new Std140UniformPacker.ExtraUniform(
                "tint", PackUniformLayout.UniformType.IVEC4, 16, 16, 0, null));
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform uvec4 tint;
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                void main() {
                    uvec4 wrapped = tint % uvec4(3u);
                    imageStore(imgOut, ivec2(0), vec4(wrapped) + texture(texIn, vec2(0.0)) * 0.0);
                }
                """;
        // uvec4 rides an IVEC4 plan field; declared ivec4 in the folded
        // block, the unsigned remainder is a signedness error. The block
        // keeps the source's spelling (C4-02).
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("uvec-fold", glsl, layout);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                named.get("FacetPackUniforms").kind(),
                "the uvec4 uniform folded into the block: " + named.keySet());
    }

    @Test
    void looseScanReadsDoubleAndNonSquareTypes() {
        List<PackSpirvCompiler.LooseUniform> found = PackSpirvCompiler.scanLooseUniforms(
                "uniform double a; uniform dvec3 b, c; uniform mat2x3 d[2];"
                        + " uniform dmat4x3 e; uniform dvec2 f[3];");
        assertEquals(List.of("a", "b", "c", "d", "e", "f"),
                found.stream().map(PackSpirvCompiler.LooseUniform::name).toList());
        assertEquals(List.of("double", "dvec3", "dvec3", "mat2x3", "dmat4x3", "dvec2"),
                found.stream().map(PackSpirvCompiler.LooseUniform::glslType).toList());
        assertEquals(2, found.get(3).arrayLength());
        assertEquals(3, found.get(5).arrayLength());
    }

    @Test
    void doubleAndNonSquareUniformsFoldIntoTheLayoutBlock() {
        PackUniformLayout layout = layoutWith(
                new Std140UniformPacker.ExtraUniform(
                        "scale", PackUniformLayout.UniformType.DOUBLE, 8, 8, 0, null),
                new Std140UniformPacker.ExtraUniform(
                        "anchor", PackUniformLayout.UniformType.DVEC3, 32, 24, 0, null),
                new Std140UniformPacker.ExtraUniform(
                        "basis", PackUniformLayout.UniformType.MAT2X3, 16, 32, 0, null),
                new Std140UniformPacker.ExtraUniform(
                        "frame", PackUniformLayout.UniformType.DMAT3, 32, 96, 0, null),
                new Std140UniformPacker.ExtraUniform(
                        "corners", PackUniformLayout.UniformType.DVEC2, 16, 32, 2, null));
        String glsl = """
                #version 450
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform double scale;
                uniform dvec3 anchor;
                uniform mat2x3 basis;
                uniform dmat3 frame;
                uniform dvec2 corners[2];
                uniform sampler2D texIn;
                layout(rgba8) uniform writeonly image2D imgOut;
                void main() {
                    dvec3 p = frame * anchor + dvec3(basis[1])
                            + dvec3(corners[1], corners[0].x);
                    vec4 c = texture(texIn, vec2(0.0)) * float(scale)
                            + vec4(vec3(p) * 0.0000001, 1.0);
                    imageStore(imgOut, ivec2(0), c);
                }
                """;
        // R-261 (the BH5-3 remainder): double-precision and non-square
        // loose uniforms fold like any other member. Before the plan type
        // system carried them, the scan never matched these declarations,
        // the members stayed loose, and the program was refused whole.
        PackSpirvCompiler.CompiledProgram compiled =
                PackSpirvCompiler.SHADERC.compileCompute("double-fold", glsl, layout);
        assertNotNull(compiled);
        Map<String, NamedDescriptorBinding> named = byName(compiled);
        assertEquals(3, named.size(), "block + sampler + image are all named: " + named.keySet());
        assertEquals(DescriptorBindingPlan.Kind.UNIFORM_BUFFER,
                named.get("FacetPackUniforms").kind());

        // The folded block's double and non-square members sit at the
        // layout's own offsets: glslang's std140 geometry and the layout's
        // must agree member for member, or the executor writes bytes the
        // shader reads as other members.
        SpirvReflection.ModuleInfo info =
                SpirvReflection.reflect(PackSpirvCompiler.computeWords(compiled));
        SpirvReflection.DescriptorVariable ubo = info.descriptors().stream()
                .filter(d -> d.kind() == SpirvReflection.DescriptorKind.UNIFORM_BUFFER)
                .findFirst()
                .orElseThrow(() -> new AssertionError("compute module declares no uniform buffer"));
        for (String name : List.of("scale", "anchor", "basis", "frame", "corners")) {
            int index = -1;
            for (int i = 0; i < layout.fields().size(); i++) {
                if (layout.fields().get(i).name().equals(name)) {
                    index = i;
                }
            }
            assertTrue(index >= 0, "layout carries " + name);
            assertEquals(layout.fields().get(index).offsetBytes(),
                    info.memberOffset(ubo.pointeeTypeId(), index),
                    name + " sits at the layout offset in the folded block");
        }
    }

    @Test
    void computeGroupsPatchAgainstTheirOwnTextureStage() {
        assertEquals(TextureStage.SETUP, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.SETUP));
        assertEquals(TextureStage.BEGIN, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.BEGIN));
        assertEquals(TextureStage.SHADOWCOMP, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.SHADOW));
        assertEquals(TextureStage.PREPARE, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.PREPARE));
        assertEquals(TextureStage.DEFERRED, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.DEFERRED));
        assertEquals(TextureStage.COMPOSITE_AND_FINAL, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.COMPOSITE));
        assertEquals(TextureStage.COMPOSITE_AND_FINAL, FacetPackCompiler.textureStageOf(
                PackExecutionPlan.OrderedPass.ComputeStage.FINAL));
    }
}
