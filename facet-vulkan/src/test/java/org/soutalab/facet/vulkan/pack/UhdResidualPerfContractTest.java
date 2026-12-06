package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DepthCompareOp;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract tests for the UHD 630 residual gbuffers/composite optimizations:
 * <ol>
 *   <li>In-scope {@code MAIN_SOLID} depth-only prepass gating on integrated GPUs
 *       (discard, {@code gl_FragDepth}, blending, geometry stage, vertex storage safety).</li>
 *   <li>SPIR-V fragment {@code DepthReplacing} and {@code Output} location mask scanning.</li>
 *   <li>Per-attachment fullscreen {@code LOAD_OP_DONT_CARE} and dead-MRT {@code VK_NULL_HANDLE}
 *       skipping in mixed-blend and partially-written composite/deferred passes.</li>
 *   <li>Compile-time foldable {@code sqrt}/{@code sqrt(sqrt)} fast paths in
 *       {@code facet_pow_guard} for exact {@code 0.5} and {@code 0.25} exponents.</li>
 * </ol>
 */
class UhdResidualPerfContractTest {

    private static final int SPIRV_MAGIC = 0x07230203;

    private static int[] minimalSpirv(int... body) {
        int[] words = new int[5 + body.length];
        words[0] = SPIRV_MAGIC;
        words[1] = 0x00010500;
        System.arraycopy(body, 0, words, 5, body.length);
        return words;
    }

    private static TerrainStageProgram solidProgram(int[] vertWords, int[] fragWords,
                                                    int[] geomWords, BlendStateSpec blendSpec,
                                                    boolean depthWrite) {
        AttachmentFormatKey formats = AttachmentFormatKey.of(new int[]{37}, 126, 0);
        SpirvModuleBundle bundle = new SpirvModuleBundle(vertWords, fragWords, geomWords);
        return new TerrainStageProgram(
                TerrainPassKind.MAIN_SOLID, bundle, formats, blendSpec,
                0.0f, depthWrite, true, DescriptorBindingPlan.empty(),
                false, null, DepthCompareOp.LESS_OR_EQUAL);
    }

    @Test
    void depthPrepassEnabledOnBothIntegratedAndDiscreteGpusWithSafeOpaqueProgram() {
        int[] cleanVert = minimalSpirv();
        int[] cleanFrag = minimalSpirv();
        TerrainStageProgram safe = solidProgram(cleanVert, cleanFrag, null, BlendStateSpec.opaque(1), true);

        assertTrue(PackFrameExecutor.shouldUseMainSolidDepthPrepass(
                VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, safe));
        assertTrue(PackFrameExecutor.shouldUseMainSolidDepthPrepass(
                VK10.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, safe));
        assertTrue(PackFrameExecutor.shouldUseOpaqueTerrainDepthPrepass(safe));
    }

    @Test
    void depthPrepassAllowsDiscardProgramWhenSmallerDcePrepassFragmentExists() {
        int[] cleanVert = minimalSpirv();
        // Full fragment with OpKill (opcode 252) and enough padding words to be > 2x prepass.
        int[] fullDiscardFrag = minimalSpirv(
                (1 << 16) | 252,
                (1 << 16) | 0, (1 << 16) | 0, (1 << 16) | 0,
                (1 << 16) | 0, (1 << 16) | 0, (1 << 16) | 0,
                (1 << 16) | 0, (1 << 16) | 0, (1 << 16) | 0);
        int[] smallPrepassFrag = minimalSpirv((1 << 16) | 252);

        AttachmentFormatKey fmt = AttachmentFormatKey.of(new int[]{37}, 126, 0);
        TerrainStageProgram cutoutWithPrepass = new TerrainStageProgram(
                TerrainPassKind.MAIN_CUTOUT,
                SpirvModuleBundle.of(cleanVert, fullDiscardFrag),
                fmt, BlendStateSpec.opaque(1), 0.1f, true, true,
                DescriptorBindingPlan.empty(), false, null,
                DepthCompareOp.LESS_OR_EQUAL, smallPrepassFrag);
        TerrainStageProgram cutoutWithoutPrepass = new TerrainStageProgram(
                TerrainPassKind.MAIN_CUTOUT,
                SpirvModuleBundle.of(cleanVert, fullDiscardFrag),
                fmt, BlendStateSpec.opaque(1), 0.1f, true, true,
                DescriptorBindingPlan.empty(), false, null,
                DepthCompareOp.LESS_OR_EQUAL, null);
        TerrainStageProgram translucent = new TerrainStageProgram(
                TerrainPassKind.MAIN_TRANSLUCENT,
                SpirvModuleBundle.of(cleanVert, fullDiscardFrag),
                fmt, BlendStateSpec.opaque(1), 0.0001f, true, true,
                DescriptorBindingPlan.empty(), false, null,
                DepthCompareOp.LESS_OR_EQUAL, smallPrepassFrag);

        assertTrue(PackFrameExecutor.shouldUseOpaqueTerrainDepthPrepass(cutoutWithPrepass));
        assertFalse(PackFrameExecutor.shouldUseOpaqueTerrainDepthPrepass(cutoutWithoutPrepass));
        assertFalse(PackFrameExecutor.shouldUseOpaqueTerrainDepthPrepass(translucent));
    }

    @Test
    void stripFragOutputsForDepthPrepassStripsLayoutOutOnly() {
        String glsl = """
                #version 450
                layout(location = 0) in vec2 texCoord;
                layout(location = 0) out vec4 iris_FragData0;
                layout (location = 1) out vec4 iris_FragData1;
                void helper(out vec3 normal) { normal = vec3(0.0); }
                void main() { iris_FragData0 = vec4(1.0); }
                """;
        String stripped = org.soutalab.facet.shader.compiler.PackSpirvCompiler
                .stripFragOutputsForDepthPrepass(glsl);
        assertNotNull(stripped);
        assertTrue(stripped.contains("vec4 iris_FragData0;"));
        assertTrue(stripped.contains("vec4 iris_FragData1;"));
        assertFalse(stripped.contains("out vec4 iris_FragData0;"));
        assertTrue(stripped.contains("void helper(out vec3 normal)"));
    }

    @Test
    void stripVertOutputsForDepthPrepassStripsUnusedVaryingsAndPreservesRequired() {
        String vertGlsl = """
                #version 450
                layout(location = 0) out vec2 texcoord;
                layout(location = 1) flat out vec3 normal;
                layout(location = 2) smooth out vec4 glcolor;
                flat layout(location = 3) out int blockId;
                layout(location = 4) out mat3 tbn;
                void helper(out vec3 dst) { dst = vec3(1.0); }
                void main() {
                    texcoord = vec2(0.5);
                    normal = vec3(0.0, 1.0, 0.0);
                    glcolor = vec4(1.0);
                    blockId = 7;
                    tbn = mat3(1.0);
                    gl_Position = vec4(0.0, 0.0, 0.0, 1.0);
                }
                """;

        // MAIN_SOLID (null FS): empty required set strips all location-qualified varyings.
        String solidStripped = org.soutalab.facet.shader.compiler.PackSpirvCompiler
                .stripVertOutputsForDepthPrepass(vertGlsl, java.util.Set.of());
        assertNotNull(solidStripped);
        assertFalse(solidStripped.contains("out vec2 texcoord;"));
        assertFalse(solidStripped.contains("flat out vec3 normal;"));
        assertFalse(solidStripped.contains("smooth out vec4 glcolor;"));
        assertFalse(solidStripped.contains("out int blockId;"));
        assertFalse(solidStripped.contains("out mat3 tbn;"));
        assertTrue(solidStripped.contains("vec2 texcoord;"));
        assertTrue(solidStripped.contains("vec3 normal;"));
        assertTrue(solidStripped.contains("void helper(out vec3 dst)"));

        // MAIN_CUTOUT: keep only texcoord (loc 0) and tbn overlapping loc 5; strip normal, glcolor, blockId.
        String cutoutStripped = org.soutalab.facet.shader.compiler.PackSpirvCompiler
                .stripVertOutputsForDepthPrepass(vertGlsl, java.util.Set.of(0, 5));
        assertNotNull(cutoutStripped);
        assertTrue(cutoutStripped.contains("layout(location = 0) out vec2 texcoord;"));
        assertTrue(cutoutStripped.contains("layout(location = 4) out mat3 tbn;"));
        assertFalse(cutoutStripped.contains("flat out vec3 normal;"));
        assertFalse(cutoutStripped.contains("smooth out vec4 glcolor;"));
        assertFalse(cutoutStripped.contains("out int blockId;"));

        // Interface block bails out defensively.
        String withBlock = "#version 450\nlayout(location = 0) out VertOut { vec2 uv; } vout;\nvoid main() {}\n";
        assertNull(org.soutalab.facet.shader.compiler.PackSpirvCompiler
                .stripVertOutputsForDepthPrepass(withBlock, java.util.Set.of()));
    }

    @Test
    void depthPrepassRejectedWhenFragmentDiscardsOrWritesDepthOrBlends() {
        int[] cleanVert = minimalSpirv();
        // OpKill (opcode 252, wordCount 1)
        int[] discardFrag = minimalSpirv((1 << 16) | 252);
        // OpExecutionMode <entry=1> DepthReplacing(12) (opcode 16, wordCount 3)
        int[] depthWriteFrag = minimalSpirv((3 << 16) | 16, 1, 12);

        assertTrue(PackFrameExecutor.fragmentWritesDepth(depthWriteFrag));
        assertFalse(PackFrameExecutor.fragmentWritesDepth(minimalSpirv()));

        TerrainStageProgram withDiscard = solidProgram(cleanVert, discardFrag, null, BlendStateSpec.opaque(1), true);
        TerrainStageProgram withFragDepth = solidProgram(cleanVert, depthWriteFrag, null, BlendStateSpec.opaque(1), true);
        TerrainStageProgram withBlend = solidProgram(
                cleanVert, minimalSpirv(), null, new BlendStateSpec(List.of(AttachmentBlendSpec.alphaBlend())), true);
        TerrainStageProgram withGeom = solidProgram(cleanVert, minimalSpirv(), minimalSpirv(), BlendStateSpec.opaque(1), true);

        int igpu = VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
        assertFalse(PackFrameExecutor.shouldUseMainSolidDepthPrepass(igpu, withDiscard));
        assertFalse(PackFrameExecutor.shouldUseMainSolidDepthPrepass(igpu, withFragDepth));
        assertFalse(PackFrameExecutor.shouldUseMainSolidDepthPrepass(igpu, withBlend));
        assertFalse(PackFrameExecutor.shouldUseMainSolidDepthPrepass(igpu, withGeom));
    }

    @Test
    void fragmentOutputLocationMaskCollectsDeclaredOutputLocations() {
        // OpDecorate %10 Location 0; OpDecorate %11 Location 2; OpVariable %t %10 Output(3); OpVariable %t %11 Output(3)
        int[] spirv = minimalSpirv(
                (4 << 16) | 71, 10, 30, 0,
                (4 << 16) | 71, 11, 30, 2,
                (4 << 16) | 59, 1, 10, 3,
                (4 << 16) | 59, 1, 11, 3
        );
        assertEquals((1 << 0) | (1 << 2), PackFrameExecutor.fragmentOutputLocationMask(spirv));
        assertEquals(-1, PackFrameExecutor.fragmentOutputLocationMask(minimalSpirv()),
                "module without located outputs falls back conservatively to -1");
        assertEquals(-1, PackFrameExecutor.fragmentOutputLocationMask(null));
    }

    @Test
    void fullscreenOptimizerDropsLoadsPerAttachmentAndNullsDeadMrts() {
        ActiveRenderTargets targets = new ActiveRenderTargets(
                List.of(
                        new ActiveRenderTargets.RenderTargetView(101L, 97,
                                ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE),
                        new ActiveRenderTargets.RenderTargetView(102L, 97,
                                ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE),
                        new ActiveRenderTargets.RenderTargetView(103L, 97,
                                ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE),
                        new ActiveRenderTargets.RenderTargetView(104L, 97,
                                ActiveRenderTargets.LoadOp.CLEAR, ActiveRenderTargets.StoreOp.STORE)
                ),
                null, 1280, 720);

        // Slot 0: alpha blended (must keep LOAD)
        // Slot 1: opaque + written (must drop LOAD -> DONT_CARE even though slot 0 blends)
        // Slot 2: opaque + UNWRITTEN in SPIR-V + unflipped (must become VK_NULL_HANDLE + DONT_CARE/DONT_CARE)
        // Slot 3: opaque + UNWRITTEN in SPIR-V + awaiting CLEAR (must preserve CLEAR, never drop frame-head clear)
        BlendStateSpec blendSpec = new BlendStateSpec(List.of(
                AttachmentBlendSpec.alphaBlend(),
                AttachmentBlendSpec.opaque(),
                AttachmentBlendSpec.opaque(),
                AttachmentBlendSpec.opaque()
        ));
        int outputMask = (1 << 0) | (1 << 1);
        ActiveRenderTargets optimized = PackFrameExecutor.optimizeFullscreenColorTargets(
                targets,
                List.of("colortex0", "colortex1", "colortex2", "colortex3"),
                List.of("colortex0", "colortex1"),
                blendSpec,
                true,
                false,
                outputMask);

        assertEquals(ActiveRenderTargets.LoadOp.LOAD, optimized.colorAttachments().get(0).loadOp());
        assertEquals(101L, optimized.colorAttachments().get(0).imageViewHandle());

        assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, optimized.colorAttachments().get(1).loadOp());
        assertEquals(102L, optimized.colorAttachments().get(1).imageViewHandle());

        assertEquals(0L, optimized.colorAttachments().get(2).imageViewHandle());
        assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, optimized.colorAttachments().get(2).loadOp());
        assertEquals(ActiveRenderTargets.StoreOp.DONT_CARE, optimized.colorAttachments().get(2).storeOp());

        // Slot 3 is unwritten and awaiting its frame-head CLEAR: must preserve CLEAR
        // so later passes observe the cleared value instead of undefined memory.
        assertEquals(104L, optimized.colorAttachments().get(3).imageViewHandle());
        assertEquals(ActiveRenderTargets.LoadOp.CLEAR, optimized.colorAttachments().get(3).loadOp());
    }

    @Test
    void powGuardHelpersIncludeSqrtFastPathsForHalfAndQuarter() {
        String vert = "#version 120\nvoid main() { gl_Position = vec4(0.0, 0.0, 0.0, 1.0); }\n";
        String frag = "#version 120\nuniform vec3 tint;\nvoid main() { gl_FragColor = vec4(pow(tint, vec3(0.25)), 1.0); }\n";
        ModGlslTranslator.Result result = ModGlslTranslator.translatePack(vert, frag);
        assertTrue(result.ok(), () -> "translation failed: " + result.failure());
        assertTrue(result.fragment().contains("if (facet_exp == vec3(0.5)) return sqrt("));
        assertTrue(result.fragment().contains("if (facet_exp == vec3(0.25)) return sqrt(sqrt("));
    }
}
