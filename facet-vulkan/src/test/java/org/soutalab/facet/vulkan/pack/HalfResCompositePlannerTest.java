/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.BlendFactor;
import org.soutalab.facet.core.shader.BlendOp;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.HalfResPassPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.PassViewport;
import org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.UpsampleMode;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.shader.compiler.HalfResCompositePlanner;
import org.soutalab.facet.shader.compiler.NamedDescriptorBinding;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HalfResCompositePlannerTest {

    private static final SpirvModuleBundle DUMMY_SPIRV = new SpirvModuleBundle(
            new int[]{0x07230203},
            new int[]{0x07230203},
            null,
            null);

    private static RenderTargetSpec colorTarget(String name, boolean clear, float scale) {
        return new RenderTargetSpec(name, RenderTargetSpec.Kind.COLOR_TEXTURE,
                VK10.VK_FORMAT_R16G16B16A16_SFLOAT, scale, true,
                new float[]{0f, 0f, 0f, 1f}, clear, false, scale, 0, 0, false, false, true);
    }

    private static RenderTargetSpec depthTarget(String name) {
        return new RenderTargetSpec(name, RenderTargetSpec.Kind.DEPTH_TEXTURE,
                VK10.VK_FORMAT_D32_SFLOAT, 1.0f, false,
                new float[]{1f, 0f, 0f, 0f});
    }

    private static NamedDescriptorBinding sampler(int binding, String name) {
        return new NamedDescriptorBinding(name, binding, DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                false, "sampler2D");
    }

    @Test
    void bslLikeRenderGraphSelectsSsaoBloomAndVolumetricOnly() {
        List<RenderTargetSpec> targets = List.of(
                colorTarget("colortex0", true, 1.0f),
                colorTarget("colortex1", true, 1.0f),
                colorTarget("colortex2", false, 1.0f), // TAA/exposure history
                colorTarget("colortex4", true, 1.0f),  // SSAO
                depthTarget("depthtex0"),
                depthTarget("depthtex1")
        );

        List<OrderedPass> passes = List.of(
                // deferred (SSAO): reads depthtex0, writes colortex4
                new OrderedPass.DeferredPass("deferred", DUMMY_SPIRV,
                        List.of("depthtex0"), List.of("colortex4"), BarrierSpec.NONE,
                        List.of("colortex4"), PassViewport.FULL),
                // deferred1: writes colortex0 (main lighting) -> excluded
                new OrderedPass.DeferredPass("deferred1", DUMMY_SPIRV,
                        List.of("colortex0", "colortex4", "depthtex0"), List.of("colortex0"),
                        BarrierSpec.NONE, List.of("colortex0"), PassViewport.FULL),
                // composite (VL): reads colortex0 + depth + shadow, writes colortex0 + colortex1 -> Tier 2
                new OrderedPass.CompositePass("composite", DUMMY_SPIRV,
                        List.of("colortex0", "depthtex0", "depthtex1", "shadowtex0"),
                        List.of("colortex0", "colortex1"), BarrierSpec.NONE,
                        List.of("colortex0", "colortex1"), PassViewport.FULL),
                // composite1 (VL apply): reads colortex0 + colortex1, writes colortex0 -> excluded (no shadow)
                new OrderedPass.CompositePass("composite1", DUMMY_SPIRV,
                        List.of("colortex0", "colortex1"), List.of("colortex0"),
                        BarrierSpec.NONE, List.of("colortex0"), PassViewport.FULL),
                // composite4 (Bloom): reads colortex0, writes colortex1 (overwritten by composite5) -> Tier 1 BILINEAR
                new OrderedPass.CompositePass("composite4", DUMMY_SPIRV,
                        List.of("colortex0"), List.of("colortex1"),
                        BarrierSpec.NONE, List.of("colortex1"), PassViewport.FULL),
                // composite5 (Tonemap): writes colortex1 + colortex2 (clear=false) -> excluded
                new OrderedPass.CompositePass("composite5", DUMMY_SPIRV,
                        List.of("colortex0", "colortex1", "colortex2"), List.of("colortex1", "colortex2"),
                        BarrierSpec.NONE, List.of("colortex1", "colortex2"), PassViewport.FULL),
                // composite6 (FXAA): self-reads colortex1 -> excluded
                new OrderedPass.CompositePass("composite6", DUMMY_SPIRV,
                        List.of("colortex1"), List.of("colortex1"),
                        BarrierSpec.NONE, List.of("colortex1"), PassViewport.FULL),
                // composite7 (TAA): writes colortex1 (reaches final) + colortex2 (history) -> excluded
                new OrderedPass.CompositePass("composite7", DUMMY_SPIRV,
                        List.of("colortex1", "colortex2", "depthtex1"), List.of("colortex1", "colortex2"),
                        BarrierSpec.NONE, List.of("colortex1", "colortex2"), PassViewport.FULL),
                // final: reads colortex1
                new OrderedPass.FinalPass("final", DUMMY_SPIRV,
                        List.of("colortex1"), BarrierSpec.NONE)
        );

        Map<String, List<NamedDescriptorBinding>> bindings = new LinkedHashMap<>();
        bindings.put("deferred", List.of(sampler(0, "depthtex0")));
        bindings.put("deferred1", List.of(sampler(0, "colortex0"), sampler(1, "colortex4"), sampler(2, "depthtex0")));
        bindings.put("composite", List.of(sampler(0, "colortex0"), sampler(1, "depthtex0"),
                sampler(2, "depthtex1"), sampler(3, "shadowtex0")));
        bindings.put("composite1", List.of(sampler(0, "colortex0"), sampler(1, "colortex1")));
        bindings.put("composite4", List.of(sampler(0, "colortex0")));
        bindings.put("composite5", List.of(sampler(0, "colortex0"), sampler(1, "colortex1"), sampler(2, "colortex2")));
        bindings.put("composite6", List.of(sampler(0, "colortex1")));
        bindings.put("composite7", List.of(sampler(0, "colortex1"), sampler(1, "colortex2"), sampler(2, "depthtex1")));
        bindings.put("final", List.of(sampler(0, "colortex1")));

        Map<String, HalfResPassPlan> plans = HalfResCompositePlanner.analyze(targets, passes, bindings, Set.of());

        assertEquals(Set.of("deferred", "composite", "composite4"), plans.keySet());
        assertEquals(UpsampleMode.DEPTH_BILATERAL, plans.get("deferred").outputUpsamples().get("colortex4"));
        assertEquals(1, plans.get("deferred").tier());

        assertEquals(UpsampleMode.DEPTH_COLOR_GUIDED, plans.get("composite").outputUpsamples().get("colortex0"));
        assertEquals(UpsampleMode.DEPTH_BILATERAL, plans.get("composite").outputUpsamples().get("colortex1"));
        assertEquals(2, plans.get("composite").tier());

        assertEquals(UpsampleMode.BILINEAR, plans.get("composite4").outputUpsamples().get("colortex1"));
        assertEquals(1, plans.get("composite4").tier());
    }

    @Test
    void excludesAlreadyScaledBlendedStorageAndFinalReachingPasses() {
        List<RenderTargetSpec> targets = List.of(
                colorTarget("colortex0", true, 1.0f),
                colorTarget("colortex1", true, 1.0f),
                colorTarget("colortex3", true, 1.0f),
                colorTarget("colortex7", true, 0.5f), // already half-res by pack
                depthTarget("depthtex0")
        );

        BlendStateSpec alphaBlend = new BlendStateSpec(List.of(
                new AttachmentBlendSpec(true, BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA,
                        BlendOp.ADD, BlendFactor.ONE, BlendFactor.ZERO, BlendOp.ADD, 0xF)));

        List<OrderedPass> passes = List.of(
                // Already half-res target -> excluded
                new OrderedPass.CompositePass("composite_half", DUMMY_SPIRV,
                        List.of("colortex0"), List.of("colortex7"), BarrierSpec.NONE,
                        List.of("colortex7"), PassViewport.FULL),
                // Blended pass -> excluded
                new OrderedPass.CompositePass("composite_blend", DUMMY_SPIRV,
                        List.of("colortex0"), List.of("colortex1"), BarrierSpec.NONE,
                        List.of("colortex1"), PassViewport.FULL, alphaBlend),
                // Storage target -> excluded
                new OrderedPass.CompositePass("composite_storage", DUMMY_SPIRV,
                        List.of("colortex0"), List.of("colortex3"), BarrierSpec.NONE,
                        List.of("colortex3"), PassViewport.FULL),
                // Directly reaches final -> excluded
                new OrderedPass.CompositePass("composite_to_final", DUMMY_SPIRV,
                        List.of("colortex0"), List.of("colortex1"), BarrierSpec.NONE,
                        List.of("colortex1"), PassViewport.FULL),
                new OrderedPass.FinalPass("final", DUMMY_SPIRV,
                        List.of("colortex1"), BarrierSpec.NONE)
        );

        Map<String, List<NamedDescriptorBinding>> bindings = Map.of(
                "composite_half", List.of(sampler(0, "colortex0")),
                "composite_blend", List.of(sampler(0, "colortex0")),
                "composite_storage", List.of(sampler(0, "colortex0")),
                "composite_to_final", List.of(sampler(0, "colortex0")),
                "final", List.of(sampler(0, "colortex1"))
        );

        Map<String, HalfResPassPlan> plans = HalfResCompositePlanner.analyze(
                targets, passes, bindings, Set.of("colortex3"));
        assertTrue(plans.isEmpty(), "Expected all disqualified passes to be excluded, got: " + plans);
    }

    @Test
    void upsamplerShadersCompileToValidSpirv() {
        byte[] vert = ModShaderCompiler.compile(PackBilateralUpsampler.vertexShaderSource(), true);
        assertNotNull(vert);
        assertTrue(vert.length > 16);

        for (UpsampleMode mode : UpsampleMode.values()) {
            byte[] frag = ModShaderCompiler.compile(PackBilateralUpsampler.fragmentShaderSource(mode), false);
            assertNotNull(frag, "Fragment SPIR-V null for mode " + mode);
            assertTrue(frag.length > 16, "Fragment SPIR-V too small for mode " + mode);
        }
    }

    @Test
    void halfResFragCoordInjectionRewritesGlFragCoordWithPushConstant() {
        String vs = """
                #version 120
                varying vec2 texCoord;
                void main() {
                    texCoord = gl_MultiTexCoord0.xy;
                    gl_Position = ftransform();
                }
                """;
        String fs = """
                #version 120
                uniform sampler2D colortex0;
                varying vec2 texCoord;
                void main() {
                    ivec2 tc = ivec2(gl_FragCoord.xy);
                    gl_FragData[0] = texelFetch(colortex0, tc, 0);
                }
                """;
        ModGlslTranslator.Result lowered = ModGlslTranslator.translatePackHalfResPass(vs, fs, null, null);
        assertTrue(lowered.ok(), "Lowering failed: " + lowered.failure());
        assertTrue(lowered.fragment().contains("facet_fragCoordScaleBias"),
                "Expected facet_fragCoordScaleBias push constant in lowered fragment");
        assertTrue(lowered.fragment().contains("facet_fragCoord()"),
                "Expected gl_FragCoord rewritten to facet_fragCoord()");
        byte[] fragSpirv = ModShaderCompiler.compile(lowered.fragment(), false);
        assertNotNull(fragSpirv);
        assertTrue(fragSpirv.length > 16);
    }

    @Test
    void spirvUsedBindingsIgnoresUnusedHeaderSamplersAndNormalizesShadowHW() {
        String fragGlsl = """
                #version 450
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 oColor;
                layout(set = 0, binding = 0) uniform sampler2D colortex0;
                layout(set = 0, binding = 1) uniform sampler2D colortex3;
                layout(set = 0, binding = 2) uniform sampler2D depthtex0;
                void main() {
                    oColor = texture(colortex0, vUv);
                }
                """;
        byte[] bytes = ModShaderCompiler.compile(fragGlsl, false);
        int[] words = new int[bytes.length / 4];
        java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        Set<Integer> used = SpirvReflection.usedUniformConstantBindings(words);
        assertNotNull(used);
        assertEquals(Set.of(0), used, "Only binding 0 (colortex0) is actually sampled");

        List<RenderTargetSpec> targets = List.of(
                colorTarget("colortex0", true, 1.0f),
                colorTarget("colortex3", true, 1.0f),
                depthTarget("depthtex0")
        );
        SpirvModuleBundle bloomSpirv = new SpirvModuleBundle(new int[]{0x07230203}, words, null, null);
        List<OrderedPass> passes = List.of(
                // Declares colortex0, colortex3, depthtex0 in header, but SPIR-V only samples colortex0
                new OrderedPass.CompositePass("composite4", bloomSpirv,
                        List.of("colortex0", "colortex3", "depthtex0"), List.of("colortex3"),
                        BarrierSpec.NONE, List.of("colortex3"), PassViewport.FULL),
                new OrderedPass.CompositePass("composite5", DUMMY_SPIRV,
                        List.of("colortex0", "colortex3"), List.of("colortex3"),
                        BarrierSpec.NONE, List.of("colortex3"), PassViewport.FULL),
                new OrderedPass.FinalPass("final", DUMMY_SPIRV, List.of("colortex3"), BarrierSpec.NONE)
        );
        Map<String, List<NamedDescriptorBinding>> bindings = Map.of(
                "composite4", List.of(sampler(0, "colortex0"), sampler(1, "colortex3"), sampler(2, "depthtex0")),
                "composite5", List.of(sampler(0, "colortex0"), sampler(1, "colortex3")),
                "final", List.of(sampler(0, "colortex3"))
        );
        Map<String, HalfResPassPlan> plans = HalfResCompositePlanner.analyze(targets, passes, bindings, Set.of());
        assertEquals(Set.of("composite4"), plans.keySet());
        assertEquals(UpsampleMode.BILINEAR, plans.get("composite4").outputUpsamples().get("colortex3"));
    }

    @Test
    void tier2RequiresOpImageFetchOnColortex0ToPreserveTextureSharpness() {
        String fetchFrag = """
                #version 450
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 oColor;
                layout(set = 0, binding = 0) uniform sampler2D colortex0;
                void main() {
                    oColor = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0);
                }
                """;
        String sampleFrag = """
                #version 450
                layout(location = 0) in vec2 vUv;
                layout(location = 0) out vec4 oColor;
                layout(set = 0, binding = 0) uniform sampler2D colortex0;
                void main() {
                    oColor = texture(colortex0, vUv);
                }
                """;
        byte[] fetchBytes = ModShaderCompiler.compile(fetchFrag, false);
        int[] fetchWords = new int[fetchBytes.length / 4];
        java.nio.ByteBuffer.wrap(fetchBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(fetchWords);

        byte[] sampleBytes = ModShaderCompiler.compile(sampleFrag, false);
        int[] sampleWords = new int[sampleBytes.length / 4];
        java.nio.ByteBuffer.wrap(sampleBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(sampleWords);

        assertTrue(SpirvReflection.usesImageFetchOnBinding(fetchWords, 0),
                "texelFetch on binding 0 must be detected as OpImageFetch");
        assertFalse(SpirvReflection.usesImageFetchOnBinding(sampleWords, 0),
                "bilinear texture() on binding 0 must NOT be detected as OpImageFetch");
    }
}
