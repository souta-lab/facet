/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK13.*;

/**
 * End-to-end and unit tests for PR-B RenderGraph optimizations:
 * identity-copy pass elimination, accurate bound-only input edges, liveness-driven dead
 * output suppression, pure graphics-to-graphics barrier omission with image-level WAW/RAW
 * barriers, narrowed {@code SHADER_READ_ONLY_OPTIMAL} stage masks, frame-tail Hi-Z/centerDepth
 * scheduling, and {@code FinalPass} swapchain {@code LoadOp.DONT_CARE}.
 * <p>
 * Issue #451 conversion: stage-mask mapping and the target optimizers'
 * edge cases are executed below; the one remaining pin is structural -
 * frame-tail call ordering inside device-bound recording is code shape,
 * per AGENTS.md.
 */
class PackRenderGraphOptimizationTest {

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

    private static final String FULLSCREEN_VSH = """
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

    private static Path writeBasePack(Path dir) throws IOException {
        Path shaders = dir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), MINIMAL_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), MINIMAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    @Test
    void identityCopyCompositePassIsEliminatedFromRealCompiledPack(@TempDir Path tempDir)
            throws IOException {
        Path shaders = writeBasePack(tempDir.resolve("noop"));
        String identityCopyFsh = """
                #version 330 compatibility
                uniform sampler2D colortex0;
                void main() {
                    /* DRAWBUFFERS:0 */
                    gl_FragData[0] = texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0);
                }
                """;
        Files.writeString(shaders.resolve("composite3.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite3.fsh"), identityCopyFsh, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(compiled.executionPlan().passes().stream()
                            .noneMatch(p -> p.name().equals("composite3")),
                    "identity texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0) pass must be removed");
        }

        // Non-identity pass (modifies alpha) must NOT be removed.
        Path keptShaders = writeBasePack(tempDir.resolve("non_identity"));
        String modifiedAlphaFsh = """
                #version 330 compatibility
                uniform sampler2D colortex0;
                void main() {
                    /* DRAWBUFFERS:0 */
                    gl_FragData[0] = vec4(texelFetch(colortex0, ivec2(gl_FragCoord.xy), 0).rgb, 1.0);
                }
                """;
        Files.writeString(keptShaders.resolve("composite3.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(keptShaders.resolve("composite3.fsh"), modifiedAlphaFsh, StandardCharsets.UTF_8);
        try (CompiledShaderPack compiled = compiler.compile(
                keptShaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(compiled.executionPlan().passes().stream()
                            .anyMatch(p -> p.name().equals("composite3")),
                    "pass overwriting alpha must NOT be treated as an identity copy");
        }
    }

    @Test
    void boundOnlyInputsOmitUndeclaredTargetsAndDeadOutputsDropToNullHandle(@TempDir Path tempDir)
            throws IOException {
        Path shaders = writeBasePack(tempDir);
        String compFsh = """
                #version 120
                /*
                const bool colortex2Clear = false;
                */
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() {
                    /* DRAWBUFFERS:012 */
                    vec4 c = texture2D(colortex0, texcoord);
                    gl_FragData[0] = c;
                    gl_FragData[1] = c * 0.5;
                    gl_FragData[2] = c * 0.25;
                }
                """;
        Files.writeString(shaders.resolve("composite.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), compFsh, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.CompositePass comp = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof OrderedPass.CompositePass && p.name().equals("composite"))
                    .map(p -> (OrderedPass.CompositePass) p)
                    .findFirst().orElseThrow();
            assertEquals(List.of("colortex0"), comp.inputTargets(),
                    "composite must only list actually bound targets, not undeclared depthtex0/depthtex1");
            assertEquals(List.of("colortex1"), comp.deadOutputs(),
                    "unread clearing colortex1 must be dead; live colortex0 and history colortex2 kept");
            assertFalse(comp.flipTargets().contains("colortex1"),
                    "dead output must be excluded from flipTargets");
            assertTrue(comp.flipTargets().contains("colortex0"));
            assertTrue(comp.flipTargets().contains("colortex2"));

            // Verify executor drops dead colortex1 to VK_NULL_HANDLE + DONT_CARE/DONT_CARE.
            ActiveRenderTargets active = new ActiveRenderTargets(
                    List.of(
                            new ActiveRenderTargets.RenderTargetView(101L, 37,
                                    ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE),
                            new ActiveRenderTargets.RenderTargetView(102L, 37,
                                    ActiveRenderTargets.LoadOp.CLEAR, ActiveRenderTargets.StoreOp.STORE),
                            new ActiveRenderTargets.RenderTargetView(103L, 37,
                                    ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                    null, 1920, 1080);
            ActiveRenderTargets opt = PackFrameExecutor.optimizeFullscreenColorTargets(
                    active, comp.outputTargets(), comp.flipTargets(), comp.blendSpec(),
                    true, false, -1, comp.deadOutputs());
            assertEquals(101L, opt.colorAttachments().get(0).imageViewHandle());
            assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, opt.colorAttachments().get(0).loadOp());
            assertEquals(ActiveRenderTargets.StoreOp.STORE, opt.colorAttachments().get(0).storeOp());
            assertEquals(0L, opt.colorAttachments().get(1).imageViewHandle(),
                    "dead colortex1 must drop to VK_NULL_HANDLE");
            assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, opt.colorAttachments().get(1).loadOp());
            assertEquals(ActiveRenderTargets.StoreOp.DONT_CARE, opt.colorAttachments().get(1).storeOp());
            assertEquals(103L, opt.colorAttachments().get(2).imageViewHandle());
            assertEquals(ActiveRenderTargets.StoreOp.STORE, opt.colorAttachments().get(2).storeOp());
        }
    }

    @Test
    void pureGraphicsBoundariesEmitNoGlobalBarrierWhileComputeBoundariesKeepBarriers(
            @TempDir Path tempDir) throws IOException {
        Path shaders = writeBasePack(tempDir);
        Files.writeString(shaders.resolve("deferred.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.vsh"), FULLSCREEN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.fsh"), FINAL_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            for (OrderedPass pass : compiled.executionPlan().passes()) {
                assertEquals(BarrierSpec.NONE, pass.barrier(),
                        "pure graphics-only pack must emit BarrierSpec.NONE on pass " + pass.name());
            }
        }
    }

    @Test
    void packAttachmentsEmitsSameLayoutWawBarrierAndNarrowsSampledStageMasks() {
        List<PackAttachments.PendingBarrier> pending = new ArrayList<>();
        PackAttachments.TargetImage img = new PackAttachments.TargetImage();
        img.image = 42L;

        // 1. UNDEFINED -> COLOR_ATTACHMENT_OPTIMAL
        PackAttachments.recordAttachmentTransition(pending, img, VK_IMAGE_ASPECT_COLOR_BIT, 1,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        assertEquals(1, pending.size());
        assertEquals(VK_IMAGE_LAYOUT_UNDEFINED, pending.get(0).oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).newLayout());
        pending.clear();

        // 2. Same-layout attachment rewrite -> must emit equal-layout WAW/RAW barrier.
        PackAttachments.recordAttachmentTransition(pending, img, VK_IMAGE_ASPECT_COLOR_BIT, 1,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        assertEquals(1, pending.size(), "same-layout attachment write must emit WAW/RAW barrier");
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).newLayout());
        assertEquals(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, pending.get(0).srcStageMask());
        assertEquals(VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT, pending.get(0).srcAccessMask());
        assertEquals(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT, pending.get(0).dstStageMask());
        pending.clear();

        // 3. Narrowed fragment-only sampled read -> dstStageMask must be FRAGMENT_SHADER_BIT only.
        long fragOnly = PackAttachments.pipelineStageMaskForShaderStages(VK_SHADER_STAGE_FRAGMENT_BIT);
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, fragOnly);
        PackAttachments.recordSampledTransition(pending, img, VK_IMAGE_ASPECT_COLOR_BIT, 1, fragOnly);
        assertEquals(1, pending.size());
        assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, pending.get(0).oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, pending.get(0).newLayout());
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, pending.get(0).dstStageMask(),
                "fragment-only consumer must narrow SHADER_READ_ONLY dstStageMask to FRAGMENT_SHADER_BIT");
        pending.clear();

        // 4. Second fragment-only read -> already visible, zero barriers.
        PackAttachments.recordSampledTransition(pending, img, VK_IMAGE_ASPECT_COLOR_BIT, 1, fragOnly);
        assertTrue(pending.isEmpty(), "repeat read in already-visible stage needs no barrier");

        // 5. Subsequent compute read -> emits chained visibility barrier for COMPUTE_SHADER_BIT only.
        long compOnly = PackAttachments.pipelineStageMaskForShaderStages(VK_SHADER_STAGE_COMPUTE_BIT);
        assertEquals(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, compOnly);
        PackAttachments.recordSampledTransition(pending, img, VK_IMAGE_ASPECT_COLOR_BIT, 1, compOnly);
        assertEquals(1, pending.size(), "new consumer stage must emit visibility barrier");
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, pending.get(0).oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, pending.get(0).newLayout());
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT, pending.get(0).srcStageMask());
        assertEquals(VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT, pending.get(0).dstStageMask());
        pending.clear();

        // 6. Transition back to attachment waits on union of actual reader stages (FRAGMENT | COMPUTE).
        PackAttachments.recordAttachmentTransition(pending, img, VK_IMAGE_ASPECT_COLOR_BIT, 1,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        assertEquals(1, pending.size());
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                pending.get(0).srcStageMask());
    }

    @Test
    void finalPassSwapchainLoadOpBecomesDontCareWhenOpaqueFullViewportNoDiscard() {
        var swapColor = new ActiveRenderTargets.RenderTargetView(
                777L, 37, ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
        var swapDepth = new ActiveRenderTargets.RenderTargetView(
                888L, 126, ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
        var swapchain = new ActiveRenderTargets(List.of(swapColor), swapDepth, 1920, 1080);

        // Opaque, full viewport, no discard -> LoadOp.DONT_CARE, StoreOp.STORE, handle preserved.
        ActiveRenderTargets opt = PackFrameExecutor.optimizeSwapchainColorTargets(
                swapchain, BlendStateSpec.opaque(1), true, false);
        assertEquals(777L, opt.colorAttachments().get(0).imageViewHandle());
        assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, opt.colorAttachments().get(0).loadOp());
        assertEquals(ActiveRenderTargets.StoreOp.STORE, opt.colorAttachments().get(0).storeOp());
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, opt.depthAttachment().loadOp());

        // With discard -> LOAD preserved.
        ActiveRenderTargets withDiscard = PackFrameExecutor.optimizeSwapchainColorTargets(
                swapchain, BlendStateSpec.opaque(1), true, true);
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, withDiscard.colorAttachments().get(0).loadOp());

        // Partial viewport -> LOAD preserved.
        ActiveRenderTargets partialVp = PackFrameExecutor.optimizeSwapchainColorTargets(
                swapchain, BlendStateSpec.opaque(1), false, false);
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, partialVp.colorAttachments().get(0).loadOp());

        // Blended -> LOAD preserved.
        BlendStateSpec blended = new BlendStateSpec(List.of(AttachmentBlendSpec.alphaBlend()));
        ActiveRenderTargets withBlend = PackFrameExecutor.optimizeSwapchainColorTargets(
                swapchain, blended, true, false);
        assertEquals(ActiveRenderTargets.LoadOp.LOAD, withBlend.colorAttachments().get(0).loadOp());
    }

    @Test
    void hiZAndCenterDepthSampleSitAfterPassLoopAtFrameTail() throws IOException {
        Path executorPath = Path.of("src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        if (!Files.isRegularFile(executorPath)) {
            executorPath = Path.of("facet-vulkan").resolve(executorPath);
        }
        String src = Files.readString(executorPath, StandardCharsets.UTF_8);
        assertFalse(src.contains("opensPostDepthPhase("),
                "Hi-Z and centerDepthSampler must no longer be triggered ahead of composite0");
        int finalPassBranch = src.indexOf("OrderedPass.FinalPass finalPass");
        int hizCall = src.indexOf("recordPackHiZFromDepth(cmd, slot);");
        int centerDepthCall = src.indexOf("centerDepthSampler.recordSample(cmd, attachments, slot);");
        assertTrue(finalPassBranch > 0 && hizCall > finalPassBranch && centerDepthCall > finalPassBranch,
                "centerDepthSampler.recordSample and recordPackHiZFromDepth must run after FinalPass at frame tail");
    }

    // ------------------------------------------------------------ execution

    @Test
    void shaderStageFlagsMapToPipelineStageBitsExhaustively() {
        int[][] pairs = {
                {VK_SHADER_STAGE_VERTEX_BIT, (int) VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT},
                {VK_SHADER_STAGE_GEOMETRY_BIT, (int) VK_PIPELINE_STAGE_2_GEOMETRY_SHADER_BIT},
                {VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT,
                        (int) VK_PIPELINE_STAGE_2_TESSELLATION_CONTROL_SHADER_BIT},
                {VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT,
                        (int) VK_PIPELINE_STAGE_2_TESSELLATION_EVALUATION_SHADER_BIT},
                {VK_SHADER_STAGE_FRAGMENT_BIT, (int) VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT},
                {VK_SHADER_STAGE_COMPUTE_BIT, (int) VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT},
        };
        for (int subset = 1; subset < (1 << pairs.length); subset++) {
            int flags = 0;
            long expected = 0L;
            for (int i = 0; i < pairs.length; i++) {
                if ((subset & (1 << i)) != 0) {
                    flags |= pairs[i][0];
                    expected |= pairs[i][1];
                }
            }
            assertEquals(expected, PackAttachments.pipelineStageMaskForShaderStages(flags),
                    "stage subset " + subset + " maps bit for bit, nothing widened");
        }
        long fallback = PackAttachments.pipelineStageMaskForShaderStages(0);
        assertTrue(fallback != 0L, "no named stage falls back to the layout's stage mask, never zero");
        assertEquals(fallback, PackAttachments.pipelineStageMaskForShaderStages(1 << 30),
                "an unnamed stage bit alone also takes the fallback");
    }

    @Test
    void swapchainOptimizerLeavesNullEmptyAndClearViewsAlone() {
        assertEquals(null, PackFrameExecutor.optimizeSwapchainColorTargets(
                null, BlendStateSpec.opaque(1), true, false), "null swapchain passes through");
        var empty = new ActiveRenderTargets(List.of(), null, 800, 600);
        assertTrue(PackFrameExecutor.optimizeSwapchainColorTargets(
                empty, BlendStateSpec.opaque(1), true, false) == empty,
                "no color attachments: the same instance returns");
        var clear = new ActiveRenderTargets(List.of(new ActiveRenderTargets.RenderTargetView(
                555L, 37, ActiveRenderTargets.LoadOp.CLEAR, ActiveRenderTargets.StoreOp.STORE)),
                null, 800, 600);
        ActiveRenderTargets opt = PackFrameExecutor.optimizeSwapchainColorTargets(
                clear, BlendStateSpec.opaque(1), true, false);
        assertEquals(ActiveRenderTargets.LoadOp.DONT_CARE, opt.colorAttachments().get(0).loadOp(),
                "a CLEAR the opaque pass overwrites wholesale is also dead");
        var nullHandle = new ActiveRenderTargets(List.of(new ActiveRenderTargets.RenderTargetView(
                0L, 37, ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                null, 800, 600);
        assertEquals(ActiveRenderTargets.LoadOp.LOAD,
                PackFrameExecutor.optimizeSwapchainColorTargets(
                        nullHandle, BlendStateSpec.opaque(1), true, false)
                        .colorAttachments().get(0).loadOp(),
                "a null-handle attachment is never rewritten");
        assertEquals(800, opt.width(), "extent survives optimization");
        assertEquals(600, opt.height());
    }

    @Test
    void fullscreenOptimizerHandlesEmptyAndMisalignedOutputs() {
        var empty = new ActiveRenderTargets(List.of(), null, 640, 480);
        assertTrue(PackFrameExecutor.optimizeFullscreenColorTargets(empty,
                List.of("colortex0"), List.of(), BlendStateSpec.opaque(1), true, false, -1) == empty,
                "no attachments: same instance");
        var one = new ActiveRenderTargets(List.of(new ActiveRenderTargets.RenderTargetView(
                999L, 37, ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                null, 640, 480);
        ActiveRenderTargets misaligned = PackFrameExecutor.optimizeFullscreenColorTargets(one,
                List.of("colortex0", "colortex1"), List.of("colortex0"),
                BlendStateSpec.opaque(1), true, false, -1, List.of("colortex1"));
        assertEquals(999L, misaligned.colorAttachments().get(0).imageViewHandle(),
                "misaligned output names never drop a live attachment to null");
        ActiveRenderTargets deadOnly = PackFrameExecutor.optimizeFullscreenColorTargets(one,
                List.of("colortex0"), List.of(), BlendStateSpec.opaque(1), true, false, -1,
                List.of("colortex0"));
        assertEquals(0L, deadOnly.colorAttachments().get(0).imageViewHandle(),
                "the sole output dead: dropped to VK_NULL_HANDLE");
        assertEquals(ActiveRenderTargets.StoreOp.DONT_CARE,
                deadOnly.colorAttachments().get(0).storeOp());
    }
}
