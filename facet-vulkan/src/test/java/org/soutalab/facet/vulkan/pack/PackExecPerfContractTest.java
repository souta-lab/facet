/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests pinning performance optimizations across {@link FacetPackCompiler},
 * {@link PackFrameExecutor}, and {@link PackAttachments} (PERF-BUG-HUNT-2026-12-04).
 */
class PackExecPerfContractTest {

    private static final String MINIMAL_VSH = """
            #version 120
            void main() {
                gl_Position = ftransform();
            }
            """;

    private static final String MINIMAL_FSH = """
            #version 120
            void main() {
                /* DRAWBUFFERS:0 */
                gl_FragData[0] = vec4(1.0);
            }
            """;

    private static final String FINAL_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                gl_Position = ftransform();
                texcoord = gl_MultiTexCoord0.st;
            }
            """;

    private static final String FINAL_FSH = """
            #version 120
            uniform sampler2D colortex0;
            varying vec2 texcoord;
            void main() {
                gl_FragColor = texture2D(colortex0, texcoord);
            }
            """;

    private static Path writeMinimalPack(Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    @Test
    void b7ShadowDisabledSkipsShadowCompilationAndExecutorShadowDispatch(@TempDir Path tempDir) throws IOException {
        Path shaders = writeMinimalPack(tempDir);
        Files.writeString(shaders.resolve("shadow.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow_entities.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow_entities.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), "shadow.enabled = false\n", StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(compiled.terrainPrograms().hasShadowPass(),
                    "shadow.enabled=false must not produce shadow terrain programs");
            assertTrue(compiled.namedBindings().keySet().stream()
                            .noneMatch(k -> k.startsWith("terrain:SHADOW_") || k.startsWith("shadow")),
                    "shadow.enabled=false must skip shadow shader compilation entirely, got keys: "
                            + compiled.namedBindings().keySet());
            assertTrue(compiled.nonTerrainPrograms().program("shadow_entities").isEmpty(),
                    "shadow.enabled=false must not compile shadow catalog programs");

            PackExecutionPlan plan = compiled.executionPlan();
            assertFalse(PackFrameExecutor.hasPlannedShadowPass(plan),
                    "executor must see no planned ShadowPass when shadow.enabled=false");
            assertFalse(PackFrameExecutor.needsShadowUniformSlice(plan),
                    "executor must skip SHADOW UBO slice when no shadow pass or shadow compute is planned");
        }
    }

    private static final String SIMPLE_COMPUTE = """
            #version 430 core
            layout(local_size_x = 8, local_size_y = 8, local_size_z = 1) in;
            uniform sampler2D colortex0;
            layout(rgba8) uniform writeonly image2D colorimg1;
            void main() {
                ivec2 p = ivec2(gl_GlobalInvocationID.xy);
                imageStore(colorimg1, p, texelFetch(colortex0, p, 0));
            }
            """;

    @Test
    void b5GraphicsOnlyPassesOmitComputeBarrierAndConcurrentComputeSkipsIntraGroupBarrier(
            @TempDir Path tempDir) throws IOException {
        Path shaders = writeMinimalPack(tempDir);
        Files.writeString(shaders.resolve("composite.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.csh"), SIMPLE_COMPUTE, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1_a.csh"), SIMPLE_COMPUTE, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"),
                "allowConcurrentCompute = true\n", StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            var passes = compiled.executionPlan().passes();
            PackExecutionPlan.OrderedPass composite1 = passes.stream()
                    .filter(p -> p instanceof PackExecutionPlan.OrderedPass.CompositePass
                            && p.name().equals("composite1"))
                    .findFirst().orElseThrow();
            long computeBit = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
            long depthBit = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
            long shaderWriteBit = org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT;
            assertTrue((composite1.barrier().srcStageMask() & computeBit) == 0,
                    "composite1 after graphics-only composite must not carry COMPUTE_SHADER_BIT");
            assertTrue((composite1.barrier().srcStageMask() & depthBit) == 0,
                    "composite1 after fullscreen composite must not carry LATE_FRAGMENT_TESTS_BIT");
            assertTrue((composite1.barrier().srcAccessMask() & shaderWriteBit) == 0,
                    "composite1 after graphics-only composite must not carry SHADER_WRITE_BIT");

            var computePasses = passes.stream()
                    .filter(PackExecutionPlan.OrderedPass.ComputePass.class::isInstance)
                    .toList();
            assertTrue(computePasses.size() == 2,
                    "expected 2 compute passes in composite1 group, got " + computePasses.size());
            assertTrue(!computePasses.get(0).barrier().equals(PackExecutionPlan.BarrierSpec.NONE),
                    "first compute pass in group must keep entry barrier");
            assertTrue(computePasses.get(1).barrier().equals(PackExecutionPlan.BarrierSpec.NONE),
                    "second compute pass in group with allowConcurrentCompute=true must skip COMPUTE->COMPUTE barrier");
        }
    }

    @Test
    void b2MipRequestedSkipsNonRequestingPassesAndKeepsShadowTargets(@TempDir Path tempDir)
            throws IOException {
        Path shaders = writeMinimalPack(tempDir);
        String mipCompositeFsh = """
                #version 120
                /*
                const bool colortex0MipmapEnabled = true;
                */
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord);
                }
                """;
        Files.writeString(shaders.resolve("composite.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), mipCompositeFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.csh"), SIMPLE_COMPUTE, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            var map = PackFrameExecutor.buildMipmappedInputsMap(compiled.executionPlan());
            assertTrue(PackFrameExecutor.isMipRequested(map, "pass:composite", "colortex0"),
                    "pass declaring colortex0MipmapEnabled must request colortex0 mip");
            assertFalse(PackFrameExecutor.isMipRequested(map, "pass:composite", "colortex1"),
                    "pass declaring only colortex0MipmapEnabled must not request colortex1 mip");
            assertFalse(PackFrameExecutor.isMipRequested(map, "pass:composite1", "colortex0"),
                    "B-2: pass with empty mipmappedInputs must be registered and return false");
            assertFalse(PackFrameExecutor.isMipRequested(map, "pass:final", "colortex0"),
                    "B-2: final pass with empty mipmappedInputs must return false");
            assertFalse(PackFrameExecutor.isMipRequested(map, "compute:composite1", "colortex0"),
                    "B-2: compute pass must be registered under compute: key and return false");
            assertTrue(PackFrameExecutor.isMipRequested(map, "pass:composite1", "shadowtex0"),
                    "shadow targets must continue following pack-wide shadow mip directives");
            assertTrue(PackFrameExecutor.isMipRequested(map, "pass:composite1", "shadowcolor0"),
                    "shadowcolor targets must continue following pack-wide shadow mip directives");
        }
    }

    @Test
    void b9DiscardColorLoadsRewritesLoadOpLoadWhenNoDiscardAndDetectsOpKill(@TempDir Path tempDir)
            throws IOException {
        var colorLoad = new ActiveRenderTargets.RenderTargetView(
                1L, 37,
                ActiveRenderTargets.LoadOp.LOAD,
                ActiveRenderTargets.StoreOp.STORE);
        var depthLoad = new ActiveRenderTargets.RenderTargetView(
                2L, 126,
                ActiveRenderTargets.LoadOp.LOAD,
                ActiveRenderTargets.StoreOp.STORE);
        var active = new ActiveRenderTargets(
                java.util.List.of(colorLoad), depthLoad, 1920, 1080);

        var discarded = PackAttachments.discardColorLoads(active, true);
        assertTrue(discarded.colorAttachments().get(0).loadOp()
                        == ActiveRenderTargets.LoadOp.DONT_CARE,
                "B-9: opaque fullscreen pass without discard must rewrite LOAD to DONT_CARE");
        assertTrue(discarded.depthAttachment().loadOp()
                        == ActiveRenderTargets.LoadOp.LOAD,
                "depth attachment loadOp must never be rewritten");

        var preserved = PackAttachments.discardColorLoads(active, false);
        assertTrue(preserved.colorAttachments().get(0).loadOp()
                        == ActiveRenderTargets.LoadOp.LOAD,
                "when includeLoad=false (fragment has discard), LOAD must be preserved");

        Path shaders = writeMinimalPack(tempDir);
        String discardFsh = """
                #version 120
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() {
                    if (texcoord.x < 0.0) discard;
                    gl_FragData[0] = texture2D(colortex0, texcoord);
                }
                """;
        Files.writeString(shaders.resolve("composite.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.fsh"), discardFsh, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            var comp0 = compiled.executionPlan().passes().stream()
                    .filter(p -> p.name().equals("composite")).findFirst().orElseThrow();
            var comp1 = compiled.executionPlan().passes().stream()
                    .filter(p -> p.name().equals("composite1")).findFirst().orElseThrow();
            assertFalse(PackFrameExecutor.fragmentHasDiscard(comp0.program().orElseThrow().fragmentWords()),
                    "opaque composite without discard must report fragmentHasDiscard=false");
            assertTrue(PackFrameExecutor.fragmentHasDiscard(comp1.program().orElseThrow().fragmentWords()),
                    "composite with discard must report fragmentHasDiscard=true");
        }
    }

    @Test
    void b3CenterDepthSmoothUsageDetectedAndHalfLifeWired(@TempDir Path tempDir) throws IOException {
        Path unusedShaders = writeMinimalPack(tempDir.resolve("unused"));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                unusedShaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(compiled.usesCenterDepthSmooth(),
                    "B-3: pack not referencing centerDepthSmooth must skip center-depth sampling");
        }

        Path usedShaders = writeMinimalPack(tempDir.resolve("used"));
        String cdsFinal = """
                #version 120
                /*
                const float centerDepthHalflife = 2.5;
                */
                uniform sampler2D colortex0;
                uniform float centerDepthSmooth;
                varying vec2 texcoord;
                void main() {
                    gl_FragColor = texture2D(colortex0, texcoord) * centerDepthSmooth;
                }
                """;
        Files.writeString(usedShaders.resolve("final.fsh"), cdsFinal, StandardCharsets.UTF_8);
        try (CompiledShaderPack compiled = compiler.compile(
                usedShaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(compiled.usesCenterDepthSmooth(),
                    "B-3: pack referencing centerDepthSmooth must enable center-depth sampling");
            assertTrue(Math.abs(compiled.centerDepthHalfLife() - 2.5f) < 1e-4f,
                    "B-3: PackDirectives centerDepthHalflife must reach CompiledShaderPack");
        }
    }

    @Test
    void b4UnreferencedShadowcolorAndColortexTargetsSkipVramAllocation(@TempDir Path tempDir)
            throws IOException {
        Path shaders = writeMinimalPack(tempDir);
        Files.writeString(shaders.resolve("shadow.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            var referenced = PackAttachments.referencedTargetsForAllocation(
                    plan, java.util.Set.of(), java.util.Set.of());
            var colortex0 = plan.targetNamed("colortex0").orElseThrow();
            var colortex5 = plan.targetNamed("colortex5").orElseThrow();
            var shadowcolor0 = plan.targetNamed("shadowcolor0").orElseThrow();
            var shadowcolor2 = plan.targetNamed("shadowcolor2").orElseThrow();
            var shadowcolor7 = plan.targetNamed("shadowcolor7").orElseThrow();

            assertTrue(PackAttachments.shouldAllocateTarget(colortex0, referenced),
                    "floor colortex0 must always be allocated");
            assertTrue(PackAttachments.shouldAllocateTarget(shadowcolor0, referenced),
                    "floor shadowcolor0 must always be allocated");
            assertFalse(PackAttachments.shouldAllocateTarget(colortex5, referenced),
                    "B-4: unreferenced colortex5 must not be allocated");
            assertFalse(PackAttachments.shouldAllocateTarget(shadowcolor2, referenced),
                    "B-4: unreferenced shadowcolor2 must not be allocated");
            assertFalse(PackAttachments.shouldAllocateTarget(shadowcolor7, referenced),
                    "B-4: unreferenced shadowcolor7 must not be allocated");
        }
    }

    @Test
    void b6ShadowBeGatherSkipsNormalFramesAndComputeLocalSizeCachedInRegisterPrograms()
            throws IOException {
        assertFalse(PackFrameExecutor.shouldGatherShadowBlockEntities(false, true, false),
                "B-6b: normal frames (telemetry off) must skip full-world shadow BE gather");
        assertFalse(PackFrameExecutor.shouldGatherShadowBlockEntities(true, true, true),
                "translucent phase must never gather shadow BEs");
        assertFalse(PackFrameExecutor.shouldGatherShadowBlockEntities(false, false, true),
                "shadowBlockEntities=false must never gather shadow BEs");
        assertTrue(PackFrameExecutor.shouldGatherShadowBlockEntities(false, true, true),
                "telemetry-enabled opaque phase with shadowBlockEntities=true gathers BEs");

        Path executorPath = Path.of("src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        if (!Files.isRegularFile(executorPath)) {
            executorPath = Path.of("facet-vulkan").resolve(executorPath);
        }
        String src = Files.readString(executorPath, StandardCharsets.UTF_8);
        assertTrue(src.contains("info.computeLocalSize = reflected.computeLocalSize();"),
                "B-6a: registerPrograms must cache computeLocalSize at load time");
        assertTrue(src.contains("info != null && info.computeLocalSize != null"),
                "B-6a: runComputePass must use cached computeLocalSize before falling back");
    }

    @Test
    void igpuComputeMipSpdAvoidsStorageBitOnNonStorageColorAttachments() {
        assertFalse(PackAttachments.shouldUseComputeMipSpd(
                        org.lwjgl.vulkan.VK13.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, false),
                "iGPU non-storage colour targets must skip Compute SPD to preserve Intel Gen9/9.5 CCS_E");
        assertTrue(PackAttachments.shouldUseComputeMipSpd(
                        org.lwjgl.vulkan.VK13.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, true),
                "iGPU targets already bound as storage images remain eligible for Compute SPD");
        assertTrue(PackAttachments.shouldUseComputeMipSpd(
                        org.lwjgl.vulkan.VK13.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, false),
                "dGPU colour targets keep Compute SPD enabled");
        assertTrue(PackAttachments.shouldUseComputeMipSpd(-1, false),
                "unknown device types default to Compute SPD enabled");
    }

    @Test
    void gbufferHandShadowStagesRespectPerStageMipmapDirectives(@TempDir Path tempDir)
            throws IOException {
        Path shaders = writeMinimalPack(tempDir);
        String mipCompositeFsh = """
                #version 120
                /*
                const bool colortex0MipmapEnabled = true;
                */
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord);
                }
                """;
        Files.writeString(shaders.resolve("shadow.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_hand.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_hand.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), mipCompositeFsh, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            var map = PackFrameExecutor.buildMipmappedInputsMap(plan);
            for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
                if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass
                        || pass instanceof PackExecutionPlan.OrderedPass.GBufferPass
                        || pass instanceof PackExecutionPlan.OrderedPass.HandPass) {
                    assertTrue(pass.mipmappedInputs().isEmpty(),
                            pass.name() + " must carry empty mipmappedInputs when undeclared");
                    assertFalse(PackFrameExecutor.isMipRequestedForStage(
                                    pass.mipmappedInputs(), "colortex0"),
                            pass.name() + " must not request colortex0 mipmaps");
                    assertTrue(PackFrameExecutor.isMipRequestedForStage(
                                    pass.mipmappedInputs(), "shadowtex0"),
                            pass.name() + " must still honour pack-wide shadow mip directives");
                }
            }
            assertFalse(PackFrameExecutor.isMipRequested(map, "terrain:MAIN_SOLID", "colortex0"),
                    "terrain:MAIN_SOLID must be registered and skip colortex0 mip generation");
            assertFalse(PackFrameExecutor.isMipRequested(map, "terrain:MAIN_TRANSLUCENT", "colortex0"),
                    "terrain:MAIN_TRANSLUCENT must be registered and skip colortex0 mip generation");
            assertFalse(PackFrameExecutor.isMipRequested(map, "terrain:SHADOW_SOLID", "colortex0"),
                    "terrain:SHADOW_SOLID must be registered and skip colortex0 mip generation");
            assertTrue(PackFrameExecutor.isMipRequested(map, "pass:composite", "colortex0"),
                    "composite declaring colortex0MipmapEnabled must still request colortex0 mipmaps");
        }

        // Positive control: a translucent gbuffer program that explicitly declares colortex0MipmapEnabled
        Path explicitDir = tempDir.resolve("explicit-water-mip");
        Path explicitShaders = writeMinimalPack(explicitDir);
        Files.writeString(explicitShaders.resolve("gbuffers_water.vsh"), FINAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(explicitShaders.resolve("gbuffers_water.fsh"), mipCompositeFsh, StandardCharsets.UTF_8);
        try (CompiledShaderPack compiled = compiler.compile(
                explicitShaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            var translucent = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof PackExecutionPlan.OrderedPass.GBufferPass g && g.translucent())
                    .findFirst().orElseThrow();
            assertTrue(translucent.mipmappedInputs().contains("colortex0"),
                    "translucent gbuffer pass declaring colortex0MipmapEnabled must carry colortex0");
            assertTrue(PackFrameExecutor.isMipRequestedForStage(
                            translucent.mipmappedInputs(), "colortex0"),
                    "stage helper must return true when colortex0 is declared by the stage");
        }
    }
}
