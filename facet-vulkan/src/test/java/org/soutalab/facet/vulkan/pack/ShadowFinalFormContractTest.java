package org.soutalab.facet.vulkan.pack;

import com.google.common.collect.ImmutableList;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.parsing.IrisFunctions;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.include.IncludeProcessor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end verification tests for the Facet v0.4.0 shadow final form and v0.4.1 residuals:
 * R-358, P1-1, P1-3, P1-4, R-353, S4, P1-5, R-333, S6, R-314, R-323, R-330.
 *
 * <p>Issue #451: the descriptor-write diffing, IrisFunctions resolution and
 * include-budget seats are executed directly below. The remaining source
 * pins are structural: they name device-bound wiring (model replay capture,
 * terrain indirect dispatch, fullscreen draw count, ping-pong/depth-echo
 * seats) that needs a live recorder/device frame to execute, and banned
 * legacy identifiers whose absence is itself the contract (AGENTS.md).
 */
class ShadowFinalFormContractTest {

    private static Path repoRoot() {
        Path cwd = Path.of("").toAbsolutePath();
        return Files.isDirectory(cwd.resolve("facet-vulkan")) ? cwd : cwd.getParent();
    }

    private static String read(String repoRelative) throws IOException {
        return Files.readString(repoRoot().resolve(repoRelative)).replace("\r\n", "\n");
    }

    @Test
    void r358ModelReplayPassesRawProjectionAndRenderedItemId() throws IOException {
        String replay = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java");
        assertTrue(replay.contains("b.facet$currentRenderedItemId()"),
                "R-358 proactive catch: ModelReplay forwards renderedItemId instead of hardcoded -1");
        assertTrue(replay.contains("facet$captureModelInput(mesh, texture, projectionNow, modelViewNow,"),
                "R-358 F1: capture path passes raw OpenGL projectionNow to avoid double remapClipDepth");
    }

    @Test
    void s1P21SinglePassPatchingAndUnifiedUniformCollection() throws IOException {
        String compiler = read("facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java");
        assertFalse(compiler.contains("harvestUniformMembers("),
                "S1 / P2-1 (R-374): legacy 2-pass harvestUniformMembers must be removed");
        assertFalse(compiler.contains("ModGlslTranslator.translatePack("),
                "S1 / P2-1 (R-374): FacetPackCompiler must not run a duplicate ModGlslTranslator.translatePack pass");
        assertTrue(compiler.contains("collectUniformsFromPatched(")
                        && compiler.contains("activeFullscreenPatches")
                        && compiler.contains("activeComputePatches"),
                "S1 / P2-1 (R-374): single-pass patch cache + unified loose uniform scan");
    }

    @Test
    void p11TerrainDrawStageEnablesGpuIndirectInPackScopeForMainAndShadow() throws IOException {
        String stage = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java");
        int inScope = stage.indexOf("public void recordTerrainDrawsInScope(");
        assertTrue(inScope >= 0);
        String body = stage.substring(inScope, inScope + 1400);
        assertTrue(body.contains("!isTranslucent(kind)")
                        && body.contains("shadowIndirectArmed(activeFrameId)")
                        && body.contains("indirectArmed(activeFrameId)"),
                "P1-1 / R-369 (§1 S5-A): both main and shadow non-translucent passes use GPU indirect draw");
        assertTrue(body.contains("indirectSink.drawPass(cmd, kind, layerOf(kind), program)"),
                "P1-1: indirect sink dispatches with the caller's TerrainStageProgram");
        String executor = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("terrainDriver.recordDualCullDispatch(")
                        && executor.contains("terrainDriver.recordMainCullDispatch("),
                "P1-1 / R-369 + §2.2 P1 DualCull: PackFrameExecutor dispatches the main and"
                        + " shadow GPU compute culls as one DualCull batch when shadow is"
                        + " active, and the main cull alone otherwise");
        String frontend = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        assertTrue(frontend.contains("shadowCullCommands")
                        && frontend.contains("shadowCullCounters")
                        && frontend.contains("recordShadowCullDispatch("),
                "P1-1 / R-369: Lane1TerrainFrontend owns shadow dual-cull indirect buffers");
    }

    @Test
    void p14AndR353MutableDescriptorWriteSupportsZeroAllocDiffing() {
        PackDescriptorManager.Write a = PackDescriptorManager.Write.uniformBuffer(0, 100L, 64L, 256L);
        PackDescriptorManager.Write b = PackDescriptorManager.Write.uniformBuffer(0, 100L, 64L, 256L);
        assertTrue(a.matches(b), "identical UBO writes match");
        b.setUniformBuffer(0, 100L, 128L, 256L);
        assertFalse(a.matches(b), "different dynamic offset invalidates match");
        a.copyFrom(b);
        assertTrue(a.matches(b), "copyFrom synchronizes reusable Write slots");
    }

    @Test
    void s4FullscreenPassesUseVboLessThreeVertexTriangle() throws IOException {
        String helper = read("facet-vulkan/src/main/java/org/soutalab/facet/shader/transform/CoreTransformHelper.java");
        assertTrue(helper.contains("gl_VertexIndex"),
                "S4: fullscreen vertex position & UV synthesized from gl_VertexIndex");
        String factory = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java");
        assertFalse(factory.contains("quadBuffer"),
                "S4: fullscreen quad VBO removed from PackPipelineFactory");
        String executor = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("vkCmdDraw(cmd, 3, 1, 0, 0)"),
                "S4: fullscreen passes draw 3 vertices without VBO");
        assertFalse(executor.contains("vkCmdDraw(cmd, 4, 1, 0, 0)"),
                "S4: 4-vertex quad strip draw removed");
    }

    @Test
    void p15AndR333PingPongRefinementSlabAliasingAndHandDepthEchoAreWired() throws IOException {
        String compiler = read("facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java");
        assertTrue(compiler.contains("refineColorPingPong("),
                "P1-5: compiler refines colortex pingPong on demand");
        String plan = read("facet-core/src/main/java/org/soutalab/facet/core/shader/PackExecutionPlan.java");
        assertTrue(plan.contains("depthEchoToDepthtex1"),
                "R-333: HandPass carries Plan D depthEchoToDepthtex1 flag");
        String attachments = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachments.java");
        assertTrue(attachments.contains("computeAliasableLifetimes("),
                "P1-5: PackAttachments computes disjoint-lifetime alias intervals");
        assertTrue(attachments.contains("hasDistinctDepthtex2()"),
                "R-333: PackAttachments allocates distinct depthtex2 when hand depth echo is active");
        String executor = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("drawMainHandDepthOnly("),
                "R-333: PackFrameExecutor echoes hand depth into depthtex1");
    }

    @Test
    void s6InternalShadowRenderingStateIsRemovedAndSeatStateIsEncapsulated() throws IOException {
        assertFalse(Files.exists(repoRoot().resolve(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/shadow/InternalShadowRenderingState.java")),
                "S6: unused InternalShadowRenderingState must be deleted");
        String runtime = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java");
        assertTrue(runtime.contains("static final class PackSeatState"),
                "S6: ShaderPackRuntime encapsulates seat & census state in PackSeatState");
    }

    @Test
    void r314IrisFunctionsProvidesGlslMathBuiltins() {
        var floatType = org.soutalab.facet.shader.stareval.function.Type.Float;
        for (String name : new String[]{"sinh", "cosh", "tanh", "asinh", "acosh", "atanh",
                "inversesqrt", "fract", "round", "trunc", "mod", "smoothstep"}) {
            assertFalse(IrisFunctions.functions.resolve(name, floatType).isEmpty(),
                    "R-314: IrisFunctions must provide float overload for " + name);
        }
    }

    @Test
    void r330IncludeProcessorEnforcesExpandedLineBudget() throws IOException {
        Path tmp = Files.createTempDirectory("r330-include-budget");
        try {
            StringBuilder leaf = new StringBuilder();
            for (int i = 0; i < 20; i++) {
                leaf.append("// line ").append(i).append('\n');
            }
            Files.writeString(tmp.resolve("leaf.glsl"), leaf.toString());
            Files.writeString(tmp.resolve("root.fsh"),
                    "#include \"/leaf.glsl\"\n#include \"/leaf.glsl\"\n#include \"/leaf.glsl\"\n");
            IncludeGraph graph = new IncludeGraph(tmp,
                    ImmutableList.of(AbsolutePackPath.fromAbsolutePath("/root.fsh")));
            IncludeProcessor processor = new IncludeProcessor(graph);
            processor.setMaxExpandedLines(30);
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> processor.getIncludedFile(AbsolutePackPath.fromAbsolutePath("/root.fsh")));
            assertTrue(ex.getMessage().contains("expansion budget exceeded"),
                    "R-330: overflow error names the expansion limit: " + ex.getMessage());
        } finally {
            Files.deleteIfExists(tmp.resolve("leaf.glsl"));
            Files.deleteIfExists(tmp.resolve("root.fsh"));
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void writeMatchesIsFieldByFieldAndFactoriesClearStaleFields() {
        PackDescriptorManager.Write base =
                PackDescriptorManager.Write.uniformBuffer(2, 100L, 64L, 256L);
        assertFalse(base.matches(null), "a write never matches null");
        assertTrue(base.matches(PackDescriptorManager.Write.uniformBuffer(2, 100L, 64L, 256L)));
        // Every field participates in the diff.
        assertFalse(base.matches(PackDescriptorManager.Write.uniformBuffer(3, 100L, 64L, 256L)), "binding");
        assertFalse(base.matches(PackDescriptorManager.Write.storageBuffer(2, 100L, 64L, 256L)), "kind");
        assertFalse(base.matches(PackDescriptorManager.Write.uniformBuffer(2, 101L, 64L, 256L)), "buffer");
        assertFalse(base.matches(PackDescriptorManager.Write.uniformBuffer(2, 100L, 65L, 256L)), "offset");
        assertFalse(base.matches(PackDescriptorManager.Write.uniformBuffer(2, 100L, 64L, 257L)), "range");
        assertFalse(base.matches(PackDescriptorManager.Write.sampledImage(2, 100L)), "image seat");
        // Reusing a slot for a different kind clears the previous seat's fields,
        // so a stale buffer/image handle can never diff-match by accident.
        PackDescriptorManager.Write reused = PackDescriptorManager.Write.combinedImage(1, 55L, 66L);
        reused.setUniformBuffer(1, 100L, 0L, 128L);
        assertEquals(0L, reused.imageView());
        assertEquals(0L, reused.sampler());
        assertTrue(reused.matches(PackDescriptorManager.Write.uniformBuffer(1, 100L, 0L, 128L)));
        reused.setSampledImageGeneral(1, 77L);
        assertEquals(0L, reused.buffer());
        assertFalse(reused.matches(PackDescriptorManager.Write.sampledImage(1, 77L)),
                "GENERAL layout differs from shader-read layout");
        assertTrue(reused.matches(PackDescriptorManager.Write.sampledImageGeneral(1, 77L)));
        // copyFrom is a snapshot, not an alias: later mutation of the source
        // does not move the copy.
        PackDescriptorManager.Write copy = new PackDescriptorManager.Write();
        copy.copyFrom(reused);
        reused.setStorageImage(1, 88L);
        assertTrue(copy.matches(PackDescriptorManager.Write.sampledImageGeneral(1, 77L)));
        assertFalse(copy.matches(reused));
    }

    @Test
    void irisFunctionsRejectsUnknownNames() {
        var floatType = org.soutalab.facet.shader.stareval.function.Type.Float;
        assertThrows(RuntimeException.class,
                () -> IrisFunctions.functions.resolve("facetNoSuchBuiltin", floatType),
                "unknown names are refused, not resolved to a fallback overload");
        assertThrows(RuntimeException.class,
                () -> IrisFunctions.functions.resolve("", floatType));
    }

    @Test
    void includeBudgetAllowsExpansionUnderTheLimit() throws IOException {
        Path tmp = Files.createTempDirectory("r330-include-under");
        try {
            Files.writeString(tmp.resolve("leaf.glsl"), "// a\n// b\n");
            Files.writeString(tmp.resolve("root.fsh"), "#include \"/leaf.glsl\"\n");
            IncludeGraph graph = new IncludeGraph(tmp,
                    ImmutableList.of(AbsolutePackPath.fromAbsolutePath("/root.fsh")));
            IncludeProcessor processor = new IncludeProcessor(graph);
            processor.setMaxExpandedLines(1000);
            ImmutableList<String> expanded = processor.getIncludedFile(AbsolutePackPath.fromAbsolutePath("/root.fsh"));
            assertTrue(expanded.contains("// a") && expanded.contains("// b"),
                    "under-budget expansion returns the included lines: " + expanded);
        } finally {
            Files.deleteIfExists(tmp.resolve("leaf.glsl"));
            Files.deleteIfExists(tmp.resolve("root.fsh"));
            Files.deleteIfExists(tmp);
        }
    }
}
