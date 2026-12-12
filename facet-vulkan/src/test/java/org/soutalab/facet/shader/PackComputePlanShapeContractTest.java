package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The compute plan-shape contract (Complementary audit INT-07 / INT-08 /
 * INT-09): the pack's work-group directives reach the plan as a resolved
 * dispatch shape instead of being parsed and dropped; the setup programs
 * enter the plan at its head as SETUP-stage passes (the executor runs them
 * at load time - first frame and extent changes - under the gate pinned by
 * {@link #executorGatesSetupAndDispatchesByShape}); and the
 * {@code prepareBeforeShadow} directive moves the whole prepare block ahead
 * of the shadow stage instead of being parsed and ignored.
 * <p>
 * The executor gate pin at the end is structural (the code shape itself is
 * the contract for that device-bound seat, per AGENTS.md); the plan-shape
 * seats themselves are executed through real pack compiles below.
 */
class PackComputePlanShapeContractTest {

    private static final String COMMON_GLSL = """
            // Shared helper included via #include
            vec4 boostColor(vec4 c) {
                return c * vec4(1.0);
            }
            """;

    private static final String TERRAIN_VSH = """
            #version 120
            attribute vec2 mc_Entity;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                tint = gl_Color;
                float entityFlag = mc_Entity.x;
                gl_Position = ftransform() + vec4(entityFlag * 0.0, 0.0, 0.0, 0.0);
            }
            """;

    private static final String TERRAIN_FSH = """
            #version 120
            #include "/common.glsl"
            uniform sampler2D gtexture;
            uniform float myDayFactor;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                gl_FragData[0] = boostColor(texture2D(gtexture, texcoord) * tint) * myDayFactor;
            }
            """;

    private static final String POST_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    private static final String POST_FSH = """
            #version 120
            uniform sampler2D colortex0;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord);
            }
            """;

    /** One compute program body, optionally carrying const directives after the version line. */
    private static String computeSource(String directives) {
        StringBuilder body = new StringBuilder("#version 120\n");
        if (directives != null) {
            body.append(directives).append('\n');
        }
        body.append("""
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform sampler2D colortex0;
                layout(rgba8) uniform image2D colortex1;
                void main() {
                    imageStore(colortex1, ivec2(0, 0), texture2D(colortex0, vec2(0.5)));
                }
                """);
        return body.toString();
    }

    /** A minimal pack with a shadow pass and a terrain program; extra files are the test's own. */
    private static Path basePack(Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        write(shaders, "common.glsl", COMMON_GLSL);
        write(shaders, "shadow.vsh", TERRAIN_VSH);
        write(shaders, "shadow.fsh", TERRAIN_FSH);
        write(shaders, "gbuffers_terrain.vsh", TERRAIN_VSH);
        write(shaders, "gbuffers_terrain.fsh", TERRAIN_FSH);
        write(shaders, "final.vsh", POST_VSH);
        write(shaders, "final.fsh", POST_FSH);
        return shaders;
    }

    private static void write(Path shaders, String name, String content) throws IOException {
        Files.writeString(shaders.resolve(name), content, StandardCharsets.UTF_8);
    }

    private static CompiledShaderPack compile(Path shaders) throws IOException {
        return new FacetPackCompiler().compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13);
    }

    private static List<OrderedPass.ComputePass> computePasses(CompiledShaderPack compiled) {
        return compiled.executionPlan().passes().stream()
                .filter(p -> p instanceof OrderedPass.ComputePass)
                .map(p -> (OrderedPass.ComputePass) p)
                .toList();
    }

    private static int indexOfFirst(List<OrderedPass> passes,
                                    java.util.function.Predicate<OrderedPass> predicate) {
        for (int i = 0; i < passes.size(); i++) {
            if (predicate.test(passes.get(i))) {
                return i;
            }
        }
        return -1;
    }

    @Test
    void workGroupsDirectiveReachesThePlanAsAnAbsoluteDispatch(@TempDir Path tempDir)
            throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "composite.vsh", POST_VSH);
        write(shaders, "composite.fsh", POST_FSH);
        write(shaders, "composite.csh",
                computeSource("const ivec3 workGroups = ivec3(8, 4, 2);"));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(1, compute.size());
            assertEquals(new OrderedPass.ComputeDispatch.Absolute(8, 4, 2),
                    compute.get(0).dispatch(),
                    "the workGroups counts ride into the plan verbatim, Z included");
        }
    }

    @Test
    void workGroupsRenderDirectiveReachesThePlanAsARelativeDispatch(@TempDir Path tempDir)
            throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "composite.vsh", POST_VSH);
        write(shaders, "composite.fsh", POST_FSH);
        write(shaders, "composite.csh",
                computeSource("const vec2 workGroupsRender = vec2(0.5, 0.25);"));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(1, compute.size());
            assertEquals(new OrderedPass.ComputeDispatch.Relative(0.5f, 0.25f),
                    compute.get(0).dispatch(),
                    "the workGroupsRender fractions ride into the plan");
        }
    }

    @Test
    void absoluteWorkGroupsWinOverWorkGroupsRender(@TempDir Path tempDir) throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "composite.vsh", POST_VSH);
        write(shaders, "composite.fsh", POST_FSH);
        write(shaders, "composite.csh", computeSource(
                "const ivec3 workGroups = ivec3(3, 2, 1);\n"
                        + "const vec2 workGroupsRender = vec2(0.5, 0.5);"));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(1, compute.size());
            assertEquals(new OrderedPass.ComputeDispatch.Absolute(3, 2, 1),
                    compute.get(0).dispatch(),
                    "a program declaring both takes the absolute counts");
        }
    }

    @Test
    void computeWithoutWorkGroupDirectivesKeepsTheCoverDispatch(@TempDir Path tempDir)
            throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "composite.vsh", POST_VSH);
        write(shaders, "composite.fsh", POST_FSH);
        write(shaders, "composite.csh", computeSource(null));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(1, compute.size());
            assertEquals(new OrderedPass.ComputeDispatch.Cover(), compute.get(0).dispatch(),
                    "no directive keeps the extent-covering default");
        }
    }

    /**
     * The compute flip rule (issue #429 §8-1(b)): a compute pass carries no
     * flip state at all - flip parity is the fullscreen passes' seat alone
     * ({@code FacetPackCompiler.fullscreenFlips}). The record's shape is
     * the pin: no component an executor could read a flip set from.
     */
    @Test
    void computePassCarriesNoFlipTargets() {
        assertTrue(Arrays.stream(OrderedPass.ComputePass.class.getRecordComponents())
                        .noneMatch(component -> component.getName().toLowerCase().contains("flip")),
                "ComputePass must not grow a flip field; compute passes never flip");
    }

    /**
     * A {@code flip.*} directive addressed to a compute pass is unsupported
     * and ignored (with a compile-time warning), never a reason to refuse
     * the pack: the pass still enters the plan (issue #429 §8-1(b)).
     */
    @Test
    void flipDirectiveAddressedToAComputePassIsIgnoredAndThePassStillPlanned(
            @TempDir Path tempDir) throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "setup.csh", computeSource(null));
        write(shaders, "shaders.properties", "flip.setup.colortex1 = false\n");

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(List.of("setup"),
                    compute.stream().map(OrderedPass.ComputePass::name).toList(),
                    "the compute pass is planned even though a flip directive names it");
            assertFalse(compiled.executionPlan().passes().isEmpty());
        }
    }

    /**
     * A compute pass that samples and stores the same target (colortex0
     * read, colorimg0 written - the same canonical target) is the Iris
     * in-place shape, not a ping-pong: the pass is planned with the target
     * on both edges and the pack is not rejected (issue #429 §8-1(b)).
     */
    @Test
    void sampleAndStoreOnTheSameTargetPlansWithoutRejection(@TempDir Path tempDir)
            throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "composite.vsh", POST_VSH);
        write(shaders, "composite.fsh", POST_FSH);
        write(shaders, "composite.csh", """
                #version 120
                layout(local_size_x = 1, local_size_y = 1) in;
                uniform sampler2D colortex0;
                layout(rgba8) uniform image2D colorimg0;
                void main() {
                    imageStore(colorimg0, ivec2(0, 0), texture2D(colortex0, vec2(0.5)));
                }
                """);

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(1, compute.size(), "the sample+store pass is planned, not refused");
            assertTrue(compute.get(0).inputTargets().contains("colortex0"),
                    "the sampled spelling is an input edge on the canonical target");
            assertTrue(compute.get(0).outputTargets().contains("colortex0"),
                    "the storage spelling is an output edge on the same canonical target");
        }
    }

    @Test
    void setupProgramsHeadThePlanAsSetupStagePasses(@TempDir Path tempDir) throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "setup.csh", computeSource(null));
        write(shaders, "setup1.csh", computeSource(null));
        write(shaders, "begin.vsh", POST_VSH);
        write(shaders, "begin.fsh", POST_FSH);
        write(shaders, "begin.csh", computeSource(null));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(List.of("setup", "setup1", "begin"),
                    compute.stream().map(OrderedPass.ComputePass::name).toList(),
                    "the setup programs enter the plan, ahead of begin");
            assertEquals(OrderedPass.ComputeStage.SETUP, compute.get(0).stage());
            assertEquals(OrderedPass.ComputeStage.SETUP, compute.get(1).stage());
            assertEquals(OrderedPass.ComputeStage.BEGIN, compute.get(2).stage());
            assertEquals(0, passes.indexOf(compute.get(0)), "setup heads the plan");
            assertEquals(1, passes.indexOf(compute.get(1)));
            assertTrue(compiled.computeModules().keySet().containsAll(List.of("setup", "setup1")),
                    "the executor's compute module table carries the setup programs");
        }
    }

    @Test
    void prepareBeforeShadowMovesThePrepareBlockAheadOfTheShadowPass(@TempDir Path tempDir)
            throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "prepare.vsh", POST_VSH);
        write(shaders, "prepare.fsh", POST_FSH);
        write(shaders, "prepare.csh", computeSource(null));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            int shadow = indexOfFirst(passes, p -> p instanceof OrderedPass.ShadowPass);
            int prepare = indexOfFirst(passes, p -> p instanceof OrderedPass.PreparePass);
            assertTrue(shadow >= 0 && prepare > shadow,
                    "by default the prepare block follows the shadow stage");
        }

        write(shaders, "shaders.properties", "prepareBeforeShadow = true\n");
        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            int shadow = indexOfFirst(passes, p -> p instanceof OrderedPass.ShadowPass);
            int prepare = indexOfFirst(passes, p -> p instanceof OrderedPass.PreparePass);
            int prepareCompute = indexOfFirst(passes, p -> p instanceof OrderedPass.ComputePass
                    && ((OrderedPass.ComputePass) p).stage() == OrderedPass.ComputeStage.PREPARE);
            assertTrue(prepare >= 0 && prepare < shadow,
                    "prepareBeforeShadow moves the prepare pass ahead of the shadow stage");
            assertTrue(prepareCompute > prepare && prepareCompute < shadow,
                    "the prepare compute companions move with their pass, ahead of the shadow stage");
        }
    }

    /**
     * The executor half of INT-07 / INT-08, pinned without a device (the
     * {@code PackSlabHousingContractTest} shape): SETUP passes are skipped
     * unless setup is due (first frame / extent change), and the dispatch
     * honours the plan's resolved shape - absolute counts verbatim, relative
     * fractions over the pass extent.
     */
    @Test
    void executorGatesSetupAndDispatchesByShape() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java"));
        assertTrue(source.contains("compute.stage() == PackExecutionPlan.OrderedPass.ComputeStage.SETUP"),
                "the frame loop recognises SETUP passes");
        assertTrue(source.contains("&& !setupDue)"),
                "SETUP passes are skipped on frames where setup is not due");
        assertTrue(source.contains("setupDispatched = true"),
                "a recorded setup marks itself dispatched at its extent");
        assertTrue(source.contains("lastViewWidth != setupExtentWidth"),
                "an extent change makes setup due again");
        assertTrue(source.contains(
                        "dispatch instanceof PackExecutionPlan.OrderedPass.ComputeDispatch.Absolute"),
                "the dispatch reads the plan's resolved shape");
        assertTrue(source.contains("Math.max(1, absolute.groupsX())"),
                "absolute counts are dispatched verbatim, Z included via groupsZ");
        assertTrue(source.contains(
                        "dispatch instanceof PackExecutionPlan.OrderedPass.ComputeDispatch.Relative"),
                "the relative shape scales the pass extent");
        assertTrue(source.contains("relative.scaleX()"),
                "the relative fractions come from the plan, not a re-parse");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    void dispatchShapesAreDistinctValues() {
        OrderedPass.ComputeDispatch cover = new OrderedPass.ComputeDispatch.Cover();
        assertEquals(cover, new OrderedPass.ComputeDispatch.Cover());
        assertFalse(cover.equals(new OrderedPass.ComputeDispatch.Absolute(1, 1, 1)),
                "cover is not an absolute 1x1x1 dispatch");
        assertFalse(new OrderedPass.ComputeDispatch.Absolute(8, 4, 2)
                        .equals(new OrderedPass.ComputeDispatch.Absolute(8, 4, 1)),
                "the Z count is part of the absolute shape");
        assertFalse(new OrderedPass.ComputeDispatch.Relative(0.5f, 0.25f)
                        .equals(new OrderedPass.ComputeDispatch.Relative(0.25f, 0.5f)),
                "the relative fractions are ordered, not a set");
        OrderedPass.ComputeDispatch.Absolute absolute =
                new OrderedPass.ComputeDispatch.Absolute(8, 4, 2);
        assertEquals(8, absolute.groupsX());
        assertEquals(4, absolute.groupsY());
        assertEquals(2, absolute.groupsZ());
        OrderedPass.ComputeDispatch.Relative relative =
                new OrderedPass.ComputeDispatch.Relative(0.5f, 0.25f);
        assertEquals(0.5f, relative.scaleX());
        assertEquals(0.25f, relative.scaleY());
    }

    @Test
    void unitWorkGroupsAndFullRenderFractionsReachThePlanVerbatim(@TempDir Path tempDir)
            throws IOException {
        Path shaders = basePack(tempDir);
        write(shaders, "composite.vsh", POST_VSH);
        write(shaders, "composite.fsh", POST_FSH);
        write(shaders, "composite.csh",
                computeSource("const ivec3 workGroups = ivec3(1, 1, 1);"));
        write(shaders, "composite1.vsh", POST_VSH);
        write(shaders, "composite1.fsh", POST_FSH);
        write(shaders, "composite1.csh",
                computeSource("const vec2 workGroupsRender = vec2(1.0, 1.0);"));

        try (CompiledShaderPack compiled = compile(shaders)) {
            List<OrderedPass.ComputePass> compute = computePasses(compiled);
            assertEquals(2, compute.size());
            assertEquals(new OrderedPass.ComputeDispatch.Absolute(1, 1, 1),
                    compute.get(0).dispatch(),
                    "a unit absolute dispatch is not collapsed into cover");
            assertEquals(new OrderedPass.ComputeDispatch.Relative(1.0f, 1.0f),
                    compute.get(1).dispatch(),
                    "full-extent fractions are not collapsed into cover");
        }
    }
}
