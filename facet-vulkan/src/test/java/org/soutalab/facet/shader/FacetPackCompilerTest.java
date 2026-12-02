package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.NonTerrainPackTarget;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.ShadowCulling;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPackProgramSet;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.Std140UniformPacker;
import org.soutalab.facet.shader.shaderpack.StringPair;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.texture.AtlasPbrCompanionSource;
import org.soutalab.facet.vulkan.LightmapIdSource;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FacetPackCompilerTest {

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

    private static final String ENTITY_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    private static final String ENTITY_FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord);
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

    private static final String HAND_FSH = """
            #version 120
            uniform sampler2D gtexture;
            uniform sampler2D depthtex1;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord)
                        + texture2D(depthtex1, texcoord) * 0.0;
            }
            """;

    @Test
    void compilesMiniPackEndToEndIntoNativeContractsWithRealShaderc(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);

        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                flip.prepare.colortex0 = false
                flip.prepare.colortex1 = true
                flip.composite1.colortex0 = true
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("block.properties"), """
                block.10008 = minecraft:water
                block.10018 = minecraft:leaves
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_entities.vsh"), ENTITY_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_entities.fsh"), ENTITY_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("prepare.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("prepare.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite1.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {

            // 1. PackExecutionPlan (Interface 2)
            PackExecutionPlan plan = compiled.executionPlan();
            assertTrue(plan.targetNamed("shadowtex0").isPresent());
            assertTrue(plan.targetNamed("colortex0").isPresent());
            assertTrue(plan.targetNamed("depthtex0").isPresent());
            assertTrue(plan.uniformLayout().fieldNamed("myDayFactor").isPresent());

            List<OrderedPass> passes = plan.passes();
            assertTrue(passes.stream().anyMatch(p -> p instanceof OrderedPass.ShadowPass));
            assertTrue(passes.stream().anyMatch(p -> p instanceof OrderedPass.GBufferPass));
            var prepare = passes.stream().filter(OrderedPass.PreparePass.class::isInstance)
                    .map(OrderedPass.PreparePass.class::cast).findFirst().orElseThrow();
            assertEquals(List.of("colortex0"), prepare.outputTargets());
            assertEquals(List.of("colortex1"), prepare.flipTargets());
            var deferred = passes.stream().filter(OrderedPass.DeferredPass.class::isInstance)
                    .map(OrderedPass.DeferredPass.class::cast).findFirst().orElseThrow();
            assertEquals(deferred.outputTargets(), deferred.flipTargets());
            var composites = passes.stream().filter(OrderedPass.CompositePass.class::isInstance)
                    .map(OrderedPass.CompositePass.class::cast).toList();
            assertEquals(List.of("composite", "composite1"),
                    composites.stream().map(OrderedPass.CompositePass::name).toList());
            assertEquals(List.of("colortex0"), composites.get(0).flipTargets());
            // flip.composite1.colortex0 = true is absolute (Iris semantics): the
            // explicit flip survives on a target the draw buffers already flip.
            // This assertion previously pinned the inverted shape (ledger R-200,
            // hunt O-2), under which the explicit true silently dropped the flip.
            assertEquals(List.of("colortex0"), composites.get(1).flipTargets());
            OrderedPass.FinalPass finalPass = passes.stream()
                    .filter(p -> p instanceof OrderedPass.FinalPass)
                    .map(p -> (OrderedPass.FinalPass) p)
                    .findFirst()
                    .orElseThrow();
            assertEquals(List.of(OrderedPass.FinalPass.SWAPCHAIN), finalPass.outputTargets());
            assertTrue(finalPass.program().isPresent());
            assertEquals(SpirvModuleBundle.SPIRV_MAGIC, finalPass.program().get().vertexWords()[0]);
            assertEquals(SpirvModuleBundle.SPIRV_MAGIC, finalPass.program().get().fragmentWords()[0]);

            // 2. TerrainPackProgramSet (Interface 1)
            TerrainPackProgramSet terrain = compiled.terrainPrograms();
            assertTrue(terrain.hasShadowPass());
            assertTrue(terrain.vertexRequirements().mcEntity());
            assertEquals(2, terrain.vertexRequirements().auxiliaryBytesPerQuad());

            for (TerrainPassKind kind : TerrainPassKind.values()) {
                TerrainStageProgram prog = terrain.programFor(kind).orElseThrow(
                        () -> new AssertionError("Missing compiled terrain stage: " + kind));
                assertEquals(SpirvModuleBundle.SPIRV_MAGIC, prog.spirv().vertexWords()[0]);
                assertEquals(SpirvModuleBundle.SPIRV_MAGIC, prog.spirv().fragmentWords()[0]);
            }
            assertEquals(0.0f, terrain.programFor(TerrainPassKind.MAIN_SOLID).orElseThrow().alphaDiscardThreshold(), 1e-6f);
            assertEquals(0.1f, terrain.programFor(TerrainPassKind.MAIN_CUTOUT).orElseThrow().alphaDiscardThreshold(), 1e-6f);
            assertEquals(0.0001f, terrain.programFor(TerrainPassKind.MAIN_TRANSLUCENT).orElseThrow().alphaDiscardThreshold(), 1e-6f);

            // Method A (diagnosis T0-2, Wave 1 exit conditions): every kind links a
            // general-stream variant; both variants' plans carry the fetch bindings
            // (48 descs, 49 quads, 50 aux, plus 51 rects for the general variant);
            // the real-compiled vertex stages declare no inputs at all - every value
            // is pulled from the fetch buffers; and no u_RegionOffset uniform exists
            // for the harvest to zero-write.
            assertTrue(plan.uniformLayout().fieldNamed("u_RegionOffset").isEmpty(),
                    "u_RegionOffset must not exist as a pack uniform");
            for (TerrainPassKind kind : TerrainPassKind.values()) {
                TerrainStageProgram axisProgram = terrain.programFor(kind).orElseThrow();
                TerrainStageProgram generalProgram = terrain.generalProgramFor(kind).orElseThrow(
                        () -> new AssertionError("Missing general-stream variant: " + kind));
                assertFalse(axisProgram.generalStream());
                assertTrue(generalProgram.generalStream());
                assertFalse(java.util.Arrays.equals(
                                axisProgram.spirv().vertexWords(), generalProgram.spirv().vertexWords()),
                        "the two stream variants must compile to different vertex modules");
                for (TerrainStageProgram program : List.of(axisProgram, generalProgram)) {
                    var bindings = program.bindings().bindings();
                    for (int fetchBinding : new int[]{48, 49, 50}) {
                        assertTrue(bindings.stream().anyMatch(b -> b.binding() == fetchBinding
                                        && b.kind() == org.soutalab.facet.core.shader.DescriptorBindingPlan.Kind.STORAGE_BUFFER),
                                kind + " plan must carry fetch binding " + fetchBinding);
                    }
                    assertEquals(program.generalStream(), bindings.stream()
                                    .anyMatch(b -> b.binding() == 51),
                            kind + " rect binding must exist exactly for the general variant");
                    var vertexInfo = org.soutalab.facet.vulkan.pack.SpirvReflection.reflect(
                            program.spirv().vertexWords());
                    assertTrue(vertexInfo.inputs().isEmpty(),
                            kind + " vertex stage must declare no inputs, got " + vertexInfo.inputs());
                    assertTrue(compiled.namedBindingsFor("terrain:" + kind.name()
                                    + (program.generalStream() ? ":general" : "")).stream()
                                    .anyMatch(n -> n.binding() == 48
                                            && "FacetTerrainDescs".equals(n.name())),
                            kind + " named bindings must name the fetch descriptors");
                    // The VUID-07988 contract: every descriptor binding the compiled
                    // SPIR-V actually uses must be declared by the program's plan -
                    // the executor builds pipeline layouts from the plan, so a used
                    // binding outside it exists in no layout. The GLSTATE landing
                    // (a518a597e) broke exactly this pairing for the fetch blocks:
                    // the lowering renumbered their spelled seats 48-51 to the first
                    // free low seats while the plan kept declaring the spelled ones,
                    // and UHD pack scenes died at pipeline creation (VUID-07988 x3,
                    // then a Mesa Intel SIGFPE) on tip c3d218f9f.
                    java.util.Set<Integer> declaredBindings = new java.util.TreeSet<>();
                    for (var binding : bindings) {
                        declaredBindings.add(binding.binding());
                    }
                    for (int[] words : new int[][]{
                            program.spirv().vertexWords(), program.spirv().fragmentWords()}) {
                        for (var variable : org.soutalab.facet.vulkan.pack.SpirvReflection
                                .reflect(words).descriptors()) {
                            assertTrue(declaredBindings.contains(variable.binding()),
                                    () -> kind + " SPIR-V uses set 0 binding " + variable.binding()
                                            + " (" + variable.name() + ") which the plan does not"
                                            + " declare: " + declaredBindings);
                        }
                    }
                }
            }

            // 3. Single-block std140 UBO update via FFM MemorySegment
            compiled.frameState().sunAngle = 0.35f;
            PackExecutionPlan.PackUniformLayout.UniformField dayField =
                    plan.uniformLayout().fieldNamed("myDayFactor").orElseThrow();
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment ubo = arena.allocate(plan.uniformLayout().blockSizeBytes());
                terrain.updateFrameUniforms(ubo, new FrameContext(5L, 120, 0.5f));
                assertEquals(0.70f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, dayField.offsetBytes()), 1e-5f);

                // 4. NonTerrainPackTarget (Interface 2 -> Lane 2)
                assertTrue(compiled.nonTerrainPrograms().program("gbuffers_entities").isPresent());
                ActiveRenderTargets dummyTargets = new ActiveRenderTargets(List.of(), null, 1280, 720);
                NonTerrainPackTarget target = compiled.nonTerrainPrograms().bindStageTarget(
                        "gbuffers_entities", dummyTargets, ubo, Map.of("gbuffers_entities", 0xCAFE_BABEL));
                assertEquals(0xCAFE_BABEL, target.pipelineHandle("gbuffers_entities"));
                assertEquals(NonTerrainPackTarget.NO_PIPELINE, target.pipelineHandle("gbuffers_nonexistent"));
            }

            // 5. BlockRenderingSettings from block.properties
            assertEquals(10008, compiled.blockSettings().resolveBlockId(new NamespacedId("minecraft", "water"), 0));
            assertEquals(10018, compiled.blockSettings().resolveBlockId(new NamespacedId("minecraft", "leaves"), 0));
        }
    }

    private static final String WATER_VSH = """
            #version 120
            attribute vec4 at_tangent;
            varying vec2 texcoord;
            varying vec3 binormal;
            varying vec3 tangentv;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                binormal = normalize(gl_NormalMatrix * cross(at_tangent.xyz, gl_Normal.xyz) * at_tangent.w);
                tangentv = normalize(gl_NormalMatrix * at_tangent.xyz);
                gl_Position = ftransform();
            }
            """;

    private static final String WATER_FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            varying vec3 binormal;
            varying vec3 tangentv;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord)
                        + vec4(binormal * 0.001 + tangentv * 0.001, 0.0);
            }
            """;

    /**
     * The at_tangent contract (Neon at_tangent ruling, Wave 3): a water program in
     * the BSL/Complementary shape - at_tangent declared and used unguarded, as both
     * yardstick packs do at default settings - must compile through the production
     * compiler to vertex stages with NO inputs at all, on both quad streams. Before
     * the fix the declaration survived as a location-13 vertex input no Lane 1 draw
     * binds (VUID-vkCmdDraw-None-04007 on every water frame, and a zero tangent
     * collapsing the water TBN to NaN in BSL).
     */
    @Test
    void waterProgramWithTangentCompilesToZeroVertexInputs(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), WATER_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), WATER_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        CompiledShaderPack pack;
        try {
            pack = compiler.compile(
                    shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13);
        } catch (Throwable failure) {
            // Same self-diagnosing form as PackAttributeSemanticsContractTest: the
            // CI console prints only the exception class and top frame for the
            // failure itself, so flatten the whole cause chain into the assertion
            // message - and echo it to stdout as well, since test standard output
            // does reach the CI log.
            StringBuilder chain = new StringBuilder("compile threw:");
            for (Throwable t = failure; t != null; t = t.getCause()) {
                chain.append(" [").append(t.getClass().getSimpleName()).append(": ")
                        .append(String.valueOf(t.getMessage()).replace('\n', ' '))
                        .append("]");
            }
            StackTraceElement[] trace = failure.getStackTrace();
            for (int i = 0; i < Math.min(6, trace.length); i++) {
                chain.append(" at ").append(trace[i]);
            }
            System.out.println("WATER-TANGENT DIAGNOSTIC " + chain);
            failure.printStackTrace(System.out);
            throw new AssertionError(chain.toString());
        }
        try (CompiledShaderPack compiled = pack) {
            TerrainPackProgramSet terrain = compiled.terrainPrograms();
            // The contract's subject is the water program (MAIN_TRANSLUCENT) and the
            // terrain program it shares the pack with: both must exist in both stream
            // variants with zero vertex inputs. Kinds this minimal pack does not
            // provide programs for follow the compiler's fallback rules (covered by
            // the full-pack end-to-end test) and are skipped when a variant is absent.
            for (TerrainPassKind kind : TerrainPassKind.values()) {
                boolean required = kind == TerrainPassKind.MAIN_TRANSLUCENT
                        || kind == TerrainPassKind.MAIN_SOLID;
                var axisProgram = terrain.programFor(kind);
                var generalProgram = terrain.generalProgramFor(kind);
                if (required) {
                    assertTrue(axisProgram.isPresent() && generalProgram.isPresent(),
                            "the " + kind + " program must compile in both stream variants");
                }
                for (var program : List.of(axisProgram, generalProgram)) {
                    program.ifPresent(p -> {
                        var vertexInfo = org.soutalab.facet.vulkan.pack.SpirvReflection.reflect(
                                p.spirv().vertexWords());
                        assertTrue(vertexInfo.inputs().isEmpty(),
                                kind + " (general=" + p.generalStream()
                                        + ") vertex stage must declare no inputs - no location 13 - got "
                                        + vertexInfo.inputs());
                    });
                }
            }
        }
    }

    /**
     * Complementary's sky programs compare the pack-declared renderStage uniform
     * against Iris's MC_RENDER_STAGE_* preprocessor macros under #ifdef IS_IRIS.
     * The compiler's default environment defines must carry the macros with the
     * WorldRenderingPhase ordinal values (SUN=4, MOON=5); before they were added
     * the real ComplementaryReimagined r5.9.3 pack failed with
     * 'MC_RENDER_STAGE_SUN' : undeclared identifier.
     */
    @Test
    void compilesRenderStageComparisonsWithTheStandardDefines(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_skytextured.vsh"), """
                #version 120
                varying vec2 texcoord;
                void main() {
                    texcoord = gl_MultiTexCoord0.xy;
                    gl_Position = ftransform();
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_skytextured.fsh"), """
                #version 120
                uniform int renderStage;
                varying vec2 texcoord;
                void main() {
                #ifdef IS_IRIS
                    bool isSun = renderStage == MC_RENDER_STAGE_SUN;
                    bool isMoon = renderStage == MC_RENDER_STAGE_MOON;
                #else
                    bool isSun = false;
                    bool isMoon = false;
                #endif
                    gl_FragColor = vec4(isSun ? 1.0 : 0.0, isMoon ? 1.0 : 0.0, texcoord.x, 1.0);
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(compiled.nonTerrainPrograms().programNames().contains("gbuffers_skytextured"));
        }
        assertTrue(FacetPackCompiler.defaultEnvironmentDefines(PackCompilerCapabilities.DEFAULT_VULKAN_13)
                .stream().anyMatch(p -> p.getKey().equals("MC_RENDER_STAGE_SUN") && p.getValue().equals("4")));
        assertTrue(FacetPackCompiler.defaultEnvironmentDefines(PackCompilerCapabilities.DEFAULT_VULKAN_13)
                .stream().anyMatch(p -> p.getKey().equals("MC_RENDER_STAGE_MOON") && p.getValue().equals("5")));
    }

    @Test
    void pbrDefinesFollowTheAtlasCompanionSupply() {
        // INT-06's other half: MC_NORMAL_MAP / MC_SPECULAR_MAP are defined exactly
        // when the current atlas's stitch offered that companion kind - each macro
        // arrives only together with its supply, per kind, and an offer composed
        // for a different atlas is not this atlas's supply.
        try {
            LightmapIdSource.installAtlasId(() -> 4242);
            AtlasPbrCompanionSource.offer(4242, 64, 64,
                    new byte[][]{new byte[64 * 64 * 4]}, 3, null, 0);
            List<StringPair> defines = FacetPackCompiler.defaultEnvironmentDefines(
                    PackCompilerCapabilities.DEFAULT_VULKAN_13);
            assertTrue(defines.stream().anyMatch(p -> p.getKey().equals("MC_NORMAL_MAP")),
                    "normals supplied -> MC_NORMAL_MAP");
            assertFalse(defines.stream().anyMatch(p -> p.getKey().equals("MC_SPECULAR_MAP")),
                    "specular not supplied -> no MC_SPECULAR_MAP");
            AtlasPbrCompanionSource.offer(9999, 64, 64,
                    new byte[][]{new byte[64 * 64 * 4]}, 3,
                    new byte[][]{new byte[64 * 64 * 4]}, 2);
            defines = FacetPackCompiler.defaultEnvironmentDefines(
                    PackCompilerCapabilities.DEFAULT_VULKAN_13);
            assertFalse(defines.stream().anyMatch(p -> p.getKey().equals("MC_NORMAL_MAP")),
                    "another atlas's offer is not this atlas's supply");
            assertFalse(defines.stream().anyMatch(p -> p.getKey().equals("MC_SPECULAR_MAP")));
        } finally {
            AtlasPbrCompanionSource.clear();
            LightmapIdSource.installAtlasId(() -> -1);
        }
    }

    @Test
    void environmentDefinesNameTheActualOsAndPublishNoUnsuppliedMacros() {
        // Complementary audit INT-18: the OS macro follows the host OS instead
        // of a fixed MC_OS_LINUX, and macros whose supply is absent in this
        // state (no PBR companions offered for the current atlas, and no
        // tag-condition machinery for IRIS_TAG_SUPPORT) stay undefined rather
        // than publishing a capability Facet does not have.
        String original = System.getProperty("os.name");
        try {
            assertOsMacro("Windows 11", "MC_OS_WINDOWS");
            assertOsMacro("Mac OS X", "MC_OS_MAC");
            assertOsMacro("Linux", "MC_OS_LINUX");
        } finally {
            if (original == null) {
                System.clearProperty("os.name");
            } else {
                System.setProperty("os.name", original);
            }
        }
    }

    private static void assertOsMacro(String osName, String expectedMacro) {
        System.setProperty("os.name", osName);
        List<StringPair> defines = FacetPackCompiler.defaultEnvironmentDefines(
                PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertTrue(defines.stream().anyMatch(p -> p.getKey().equals(expectedMacro)),
                osName + " -> " + expectedMacro);
        for (String other : List.of("MC_OS_WINDOWS", "MC_OS_MAC", "MC_OS_LINUX")) {
            if (!other.equals(expectedMacro)) {
                assertFalse(defines.stream().anyMatch(p -> p.getKey().equals(other)), other);
            }
        }
        for (String unsupplied : List.of("MC_NORMAL_MAP", "MC_SPECULAR_MAP", "IRIS_TAG_SUPPORT")) {
            assertFalse(defines.stream().anyMatch(p -> p.getKey().equals(unsupplied)), unsupplied);
        }
    }

    /**
     * Diagnosis T1-2 (Wave 3): the per-program constants and the injected
     * uniform supply. A terrain program's alpha discard threshold and render
     * stage are fixed by its pass kind, so both are baked as compile-time
     * constants and never become block members; a catalog program's render
     * stage varies per captured draw, so it stays a member with a writer. The
     * transformer-injected fog set and colour modulator carry real writers
     * over the frame state, and frameCounter reads the state's single source
     * even when the engine frame id disagrees with it.
     */
    @Test
    void bakesPerProgramConstantsAndSuppliesInjectedUniforms(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), """
                #version 120
                uniform int renderStage;
                varying vec2 texcoord;
                varying float stageBit;
                void main() {
                    texcoord = gl_MultiTexCoord0.xy;
                    stageBit = renderStage == MC_RENDER_STAGE_TERRAIN_SOLID ? 1.0 : 0.0;
                    gl_Position = ftransform();
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), """
                #version 120
                uniform sampler2D gtexture;
                uniform int renderStage;
                varying vec2 texcoord;
                varying float stageBit;
                void main() {
                    vec4 c = texture2D(gtexture, texcoord);
                    gl_FragData[0] = vec4(c.rgb, c.a + stageBit * 0.0 + float(renderStage) * 0.0);
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_entities.vsh"), ENTITY_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_entities.fsh"), """
                #version 120
                uniform sampler2D gtexture;
                uniform int renderStage;
                varying vec2 texcoord;
                void main() {
                    vec4 c = texture2D(gtexture, texcoord);
                    gl_FragData[0] = vec4(c.rgb, c.a + float(renderStage) * 0.0);
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            assertTrue(compiled.terrainPrograms()
                    .programFor(TerrainPassKind.MAIN_SOLID).isPresent());
            assertTrue(compiled.nonTerrainPrograms().program("gbuffers_entities").isPresent());

            // Baked, not carried: neither the injected alpha-test uniform nor
            // the terrain renderStage is a plan field.
            assertTrue(plan.uniformLayout().fieldNamed("iris_currentAlphaTest").isEmpty(),
                    "the alpha discard threshold is baked per program, not carried");
            // The catalog program's renderStage stays a member (per-draw patch).
            var renderStage = plan.uniformLayout().fieldNamed("renderStage");
            assertTrue(renderStage.isPresent(),
                    "the catalog renderStage stays a plan field for the per-draw patch");
            // The injected fog set carries writers. (The colour modulator is
            // asserted on the standard packer below: the catalog patch injects
            // its member only for colour-less instanced programs, which this
            // synthetic pack does not contain.)
            for (String name : List.of("iris_FogDensity", "iris_FogStart", "iris_FogEnd",
                    "iris_FogColor")) {
                assertTrue(plan.uniformLayout().fieldNamed(name).isPresent(),
                        "injected uniform " + name + " must be a plan field with a writer");
            }

            // The writers read the frame state: fog span and colour (with the
            // host alpha), and the frame counter from the state alone - the
            // engine frame id passed here would give a different count under
            // the old dual-source write.
            compiled.frameState().fogDensity = 0.125f;
            compiled.frameState().fogStart = 33.0f;
            compiled.frameState().fogEnd = 99.0f;
            compiled.frameState().fogColor.set(0.25f, 0.5f, 0.75f);
            compiled.frameState().fogColorAlpha = 0.5f;
            compiled.frameState().frameCounter = 424242;
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment ubo = arena.allocate(plan.uniformLayout().blockSizeBytes());
                compiled.terrainPrograms().updateFrameUniforms(
                        ubo, new FrameContext(999_999_999L, 120, 0.5f));
                assertEquals(0.125f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED,
                        plan.uniformLayout().fieldNamed("iris_FogDensity").orElseThrow()
                                .offsetBytes()), 1e-6f);
                assertEquals(33.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED,
                        plan.uniformLayout().fieldNamed("iris_FogStart").orElseThrow()
                                .offsetBytes()), 1e-6f);
                assertEquals(99.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED,
                        plan.uniformLayout().fieldNamed("iris_FogEnd").orElseThrow()
                                .offsetBytes()), 1e-6f);
                long fogColor = plan.uniformLayout().fieldNamed("iris_FogColor")
                        .orElseThrow().offsetBytes();
                assertEquals(0.25f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, fogColor), 1e-6f);
                assertEquals(0.5f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, fogColor + 4), 1e-6f);
                assertEquals(0.75f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, fogColor + 8), 1e-6f);
                assertEquals(0.5f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, fogColor + 12), 1e-6f);
                assertEquals(424242, ubo.get(ValueLayout.JAVA_INT_UNALIGNED,
                        plan.uniformLayout().fieldNamed("frameCounter").orElseThrow()
                                .offsetBytes()));
            }
        }

        // The colour modulator's writer on the standard packer: wherever the
        // member exists (the colour-less instanced programs the transformer
        // injects it into), the value behind it is the frame state's colour -
        // white by default, the GL initial colour - not the harvest's zeros.
        ShaderFrameState stdState = new ShaderFrameState();
        Std140UniformPacker stdPacker = Std140UniformPacker.buildStandard(null, stdState);
        PackExecutionPlan.PackUniformLayout stdLayout = stdPacker.layout();
        var modulatorField = stdLayout.fieldNamed("iris_ColorModulator").orElseThrow();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(stdLayout.blockSizeBytes());
            stdPacker.writeFrame(ubo, new FrameContext(1L, 0, 0.0f), stdState);
            assertEquals(1.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED,
                    modulatorField.offsetBytes()), 1e-6f);
            assertEquals(1.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED,
                    modulatorField.offsetBytes() + 12), 1e-6f);
        }
    }

    @Test
    void compilesShadowlessPackWithoutShadowPassOrShadowTargets(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), ENTITY_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), ENTITY_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(compiled.terrainPrograms().hasShadowPass());
            assertTrue(compiled.executionPlan().targetNamed("shadowtex0").isEmpty());
            assertTrue(compiled.executionPlan().passes().stream().noneMatch(p -> p instanceof OrderedPass.ShadowPass));
            assertFalse(compiled.terrainPrograms().vertexRequirements().mcEntity());
            assertEquals(0, compiled.terrainPrograms().vertexRequirements().auxiliaryBytesPerQuad());
        }
    }

    @Test
    void packDeclaringMidBlockCompilesAndRaisesTheMidBlockRequirement(@TempDir Path tempDir) throws IOException {
        // C4-04 (ledger R-207): both yardstick packs declare at_midBlock only in
        // the shadow program - Complementary and BSL as `attribute vec3`, used as
        // gl_Vertex.xyz + at_midBlock.xyz / 64.0 for shadow voxelization - while
        // other packs declare the vec4 form in terrain and read the block's light
        // emission from .w. The supply is the mesher-baked mid-block column, and
        // the mesher bakes it only when the combined terrain requirements carry
        // midBlock - so this seam (pack source in, requirement out, real shaderc
        // compile of both forms) is what keeps the advertised
        // IRIS_FEATURE_BLOCK_EMISSION_ATTRIBUTE honest. The lowering to the
        // fetch column is pinned in FacetTerrainTransformerTest, the baked
        // values (corner offsets of +/-32 in 1/64-block units around the block
        // centre, emission in w) in SectionMesherTest.
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shadow.vsh"), """
                #version 120
                attribute vec3 at_midBlock;
                varying vec2 texcoord;
                void main() {
                    texcoord = gl_MultiTexCoord0.xy;
                    vec3 blockCenter = gl_Vertex.xyz + at_midBlock.xyz / 64.0;
                    gl_Position = ftransform() + vec4(blockCenter.x * 0.0, 0.0, 0.0, 0.0);
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), ENTITY_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), """
                #version 120
                attribute vec4 at_midBlock;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    texcoord = gl_MultiTexCoord0.xy;
                    tint = gl_Color + vec4(at_midBlock.w * 0.0);
                    gl_Position = ftransform() + vec4(at_midBlock.xyz * 0.0, 0.0);
                }
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), ENTITY_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(compiled.terrainPrograms().hasShadowPass());
            assertTrue(compiled.terrainPrograms().programFor(TerrainPassKind.SHADOW_SOLID).isPresent());
            var requirements = compiled.terrainPrograms().vertexRequirements();
            assertTrue(requirements.midBlock());
            assertTrue(requirements.needsMidBlockColumn());
            assertEquals(16, requirements.midBlockBytesPerQuad());
        }
    }

    @Test
    void packWithoutMidBlockLeavesTheRequirementOff(@TempDir Path tempDir) throws IOException {
        // Negative control for the C4-04 seam: the same pack shape with no
        // at_midBlock declaration anywhere must not raise the requirement - the
        // column is baked per section, so an unconditional requirement would
        // tax every pack for an attribute it never reads.
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), ENTITY_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), ENTITY_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            var requirements = compiled.terrainPrograms().vertexRequirements();
            assertFalse(requirements.midBlock());
            assertFalse(requirements.needsMidBlockColumn());
            assertEquals(0, requirements.midBlockBytesPerQuad());
        }
    }

    /**
     * The render targets' default clear colours follow the Iris rule
     * (ClearPassCreator): with no clear-colour directive of its own,
     * colortex0 clears to the frame's fog colour (the spec carries the fog
     * mark; the executor resolves it per frame), colortex1 to solid white,
     * and every other buffer to black. BSL declares no clear colours, and
     * the sky region no gbuffer draw covers - below the horizon, past the
     * terrain's edge, which the dome plane does not reach - keeps the clear,
     * so a black default there presented as a near-black band (R-188).
     */
    @Test
    void renderTargetClearDefaultsFollowTheIrisRule(@TempDir Path tempDir) throws IOException {
        Path shaders = writeClearColorPack(tempDir, null);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            var colortex0 = plan.targetNamed("colortex0").orElseThrow();
            assertTrue(colortex0.clearColorFromFog(),
                    "colortex0 with no directive must clear to the fog colour");
            assertArrayEquals(new float[]{0.2f, 0.4f, 0.6f, 1.0f},
                    colortex0.resolvedClearColor(0.2f, 0.4f, 0.6f), 1e-6f);
            var colortex1 = plan.targetNamed("colortex1").orElseThrow();
            assertFalse(colortex1.clearColorFromFog());
            assertArrayEquals(new float[]{1f, 1f, 1f, 1f}, colortex1.clearColor(), 1e-6f);
            assertArrayEquals(new float[]{1f, 1f, 1f, 1f},
                    colortex1.resolvedClearColor(0.2f, 0.4f, 0.6f), 1e-6f);
            var colortex2 = plan.targetNamed("colortex2").orElseThrow();
            assertFalse(colortex2.clearColorFromFog());
            assertArrayEquals(new float[]{0f, 0f, 0f, 0f}, colortex2.clearColor(), 1e-6f);
        }
    }

    @Test
    void packDeclaredClearColorOverridesTheFogDefault(@TempDir Path tempDir) throws IOException {
        Path shaders = writeClearColorPack(tempDir,
                "const vec4 colortex0ClearColor = vec4(0.25, 0.5, 0.75, 1.0);");
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            var colortex0 = compiled.executionPlan().targetNamed("colortex0").orElseThrow();
            assertFalse(colortex0.clearColorFromFog(),
                    "a declared clear colour must win over the fog default");
            assertArrayEquals(new float[]{0.25f, 0.5f, 0.75f, 1.0f},
                    colortex0.clearColor(), 1e-6f);
        }
    }

    private static Path writeClearColorPack(Path tempDir, String clearColorConst) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        String terrainFsh = clearColorConst == null ? ENTITY_FSH
                : ENTITY_FSH.replace("void main()", clearColorConst + "\n            void main()");
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), ENTITY_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), terrainFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    @Test
    void shadowEnabledFalseRemovesTheShadowStageEntirely(@TempDir Path tempDir) throws IOException {
        // EXE-07: shadow.enabled = false means the pack has no shadow stage at
        // all - no shadow targets, no shadow pass, no shadow terrain programs -
        // even though it ships shadow programs.
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                shadow.enabled = false
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(compiled.terrainPrograms().hasShadowPass());
            assertTrue(compiled.executionPlan().targetNamed("shadowtex0").isEmpty());
            assertTrue(compiled.executionPlan().targetNamed("shadowcolor0").isEmpty());
            assertTrue(compiled.executionPlan().passes().stream()
                    .noneMatch(p -> p instanceof OrderedPass.ShadowPass));
        }
    }

    @Test
    void shadowContentDirectivesShapeTheShadowPass(@TempDir Path tempDir) throws IOException {
        // EXE-07: the pack's content directives shape the shadow stage - the
        // translucent kind drops out of the terrain kinds, and the entity /
        // block-entity switches ride on the pass for the executor's window.
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                shadowTranslucent = false
                shadowEntities = false
                shadowBlockEntities = false
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertEquals(List.of(TerrainPassKind.SHADOW_SOLID, TerrainPassKind.SHADOW_CUTOUT),
                    shadow.terrainKinds());
            assertFalse(shadow.renderEntities());
            assertFalse(shadow.renderBlockEntities());
        }
    }

    @Test
    void shadowDistanceMultipliersReachTheShadowPass(@TempDir Path tempDir) throws IOException {
        // Issue #442: the two shadow distance multipliers were parsed into the
        // directives and never consumed. They ride on the pass in raw form -
        // the terrain multiplier with its explicit flag (undeclared is the -1
        // sentinel, NOT a declared 1.0) and the entity multiplier beside it -
        // and resolve against the pack's own base shadow distance.
        String shadowFsh = """
                #version 120
                /*
                const float shadowDistance = 200.0;
                const float shadowDistanceRenderMul = 0.5;
                const float entityShadowDistanceMul = 0.25;
                */
                #include "/common.glsl"
                uniform sampler2D gtexture;
                uniform float myDayFactor;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    gl_FragData[0] = boostColor(texture2D(gtexture, texcoord) * tint) * myDayFactor;
                }
                """;
        Path shaders = writeShadowPack(tempDir, shadowFsh);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertEquals(0.5f, shadow.distanceRenderMul());
            assertTrue(shadow.distanceRenderMulExplicit());
            assertEquals(0.25f, shadow.entityShadowDistanceMul());
            assertEquals(100.0f, shadow.terrainCullDistance(200.0f));
            assertEquals(50.0f, shadow.entityCullDistance(200.0f));
        }
    }

    @Test
    void undeclaredShadowDistanceMultipliersGateNothing(@TempDir Path tempDir) throws IOException {
        // Issue #442: a pack declaring neither multiplier keeps the
        // pre-directive behaviour exactly - the sentinel state on the pass and
        // no distance gate at either consumption seat.
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertEquals(-1.0f, shadow.distanceRenderMul());
            assertFalse(shadow.distanceRenderMulExplicit());
            assertEquals(1.0f, shadow.entityShadowDistanceMul());
            assertEquals(-1.0f, shadow.terrainCullDistance(160.0f));
            assertEquals(-1.0f, shadow.entityCullDistance(160.0f));
        }
    }

    @Test
    void shadowPlayerAndCullingDirectivesReachTheShadowPass(@TempDir Path tempDir) throws IOException {
        // PACK-TOGGLES-WIRE-FIX-2026-12-01: shadowPlayer and the culling pair
        // (shadow.culling / frustum.culling) were parsed into the pack's
        // directives and dropped there - the plan's shadow pass is their
        // carrier to the executor's window gate and the terrain culling seat.
        // The declared values here are the yardsticks': Complementary declares
        // shadowPlayer=true, both declare shadow.culling=reversed, BSL
        // declares frustum.culling=false.
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                shadowPlayer = true
                shadow.culling = reversed
                frustum.culling = false
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertTrue(shadow.renderPlayer());
            assertEquals(new ShadowCulling(ShadowCulling.Mode.SAFE_ZONE, false, 0.0f),
                    shadow.culling());
        }
    }

    @Test
    void shadowCullingFalseReachesThePlanAsDistanceMode(@TempDir Path tempDir) throws IOException {
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                shadow.culling = false
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertFalse(shadow.renderPlayer(),
                    "shadowPlayer undeclared keeps the grammar's default: the player does not cast");
            assertEquals(new ShadowCulling(ShadowCulling.Mode.DISTANCE, true, 0.0f),
                    shadow.culling());
        }
    }

    @Test
    void undeclaredShadowTogglesLeaveThePlanAtTheDirectiveDefaults(@TempDir Path tempDir)
            throws IOException {
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertFalse(shadow.renderPlayer());
            assertEquals(ShadowCulling.DEFAULTS, shadow.culling());
        }
    }

    @Test
    void shadowTerrainFalseEmptiesTheShadowKinds(@TempDir Path tempDir) throws IOException {
        // EXE-07: shadowTerrain = false leaves the stage standing (its Lane 2
        // casters still draw) but empties the terrain kind list; the caster
        // switches keep their defaults.
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                shadowTerrain = false
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.ShadowPass shadow = shadowPassOf(compiled);
            assertTrue(shadow.terrainKinds().isEmpty());
            assertTrue(shadow.renderEntities());
            assertTrue(shadow.renderBlockEntities());
        }
    }

    @Test
    void shadowSamplingDirectivesReachTheTargetSpecs(@TempDir Path tempDir) throws IOException {
        // EXE-10: the per-buffer sampling directives (clear flag, clear colour,
        // nearest filter, mip chain) land on the shadow targets' specs whole;
        // an undeclared buffer keeps the pre-directive shape (clear to white).
        String shadowFsh = """
                #version 120
                /*
                const bool shadowcolor0Clear = false;
                const vec4 shadowcolor0ClearColor = vec4(0.25, 0.5, 0.75, 1.0);
                const bool shadowcolor0Nearest = true;
                const bool shadowtex0Nearest = true;
                const bool shadowtex1Mipmap = true;
                */
                #include "/common.glsl"
                uniform sampler2D gtexture;
                uniform float myDayFactor;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    gl_FragData[0] = boostColor(texture2D(gtexture, texcoord) * tint) * myDayFactor;
                }
                """;
        Path shaders = writeShadowPack(tempDir, shadowFsh);
        // The terrain program samples shadowtex1 (as every real shadow pack's
        // gbuffers programs do): an unsampled snapshot target leaves the plan
        // entirely (P0-2), and this contract pins the directives on the spec
        // of a target that exists.
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), """
                #version 120
                #include "/common.glsl"
                uniform sampler2D gtexture;
                uniform sampler2D shadowtex1;
                uniform float myDayFactor;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    gl_FragData[0] = boostColor(texture2D(gtexture, texcoord) * tint) * myDayFactor
                            + texture2D(shadowtex1, texcoord) * 0.0;
                }
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            var shadowcolor0 = plan.targetNamed("shadowcolor0").orElseThrow();
            assertFalse(shadowcolor0.clear(), "shadowcolor0Clear=false reaches the spec");
            assertArrayEquals(new float[]{0.25f, 0.5f, 0.75f, 1.0f}, shadowcolor0.clearColor(), 1e-6f,
                    "shadowcolor0ClearColor reaches the spec");
            assertTrue(shadowcolor0.nearestFilter(), "shadowcolor0Nearest reaches the spec");

            var shadowcolor1 = plan.targetNamed("shadowcolor1").orElseThrow();
            assertTrue(shadowcolor1.clear(), "an undeclared buffer keeps clearing");
            assertArrayEquals(new float[]{1f, 1f, 1f, 1f}, shadowcolor1.clearColor(), 1e-6f);
            assertFalse(shadowcolor1.nearestFilter());

            var shadowtex0 = plan.targetNamed("shadowtex0").orElseThrow();
            assertTrue(shadowtex0.nearestFilter(), "shadowtex0Nearest reaches the spec");
            assertTrue(shadowtex0.clear(), "the depth targets keep the clearing default");
            assertArrayEquals(new float[]{1f, 1f, 1f, 1f}, shadowtex0.clearColor(), 1e-6f);

            var shadowtex1 = plan.targetNamed("shadowtex1").orElseThrow();
            assertTrue(shadowtex1.mipmapEnabled(), "shadowtex1Mipmap reaches the spec");
            assertFalse(shadowtex1.nearestFilter());
        }
    }

    private static final String SHADOW_FSH_TWO_BUFFERS = """
            #version 120
            /* DRAWBUFFERS:01 */
            #include "/common.glsl"
            uniform sampler2D gtexture;
            uniform float myDayFactor;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                gl_FragData[0] = boostColor(texture2D(gtexture, texcoord) * tint) * myDayFactor;
                gl_FragData[1] = vec4(0.25, 0.5, 0.75, 1.0);
            }
            """;

    private static OrderedPass.ShadowPass shadowPassOf(CompiledShaderPack compiled) {
        return compiled.executionPlan().passes().stream()
                .filter(p -> p instanceof OrderedPass.ShadowPass)
                .map(p -> (OrderedPass.ShadowPass) p)
                .findFirst().orElseThrow();
    }

    private static Path writeShadowPack(Path tempDir, String shadowFsh) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), shadowFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    /**
     * The shadow stage's output list is the attachment set the executor renders into:
     * exactly one depth target (shadowtex0) plus the shadow colours the pack's shadow
     * programs declare. shadowtex1 is the second sampling view of the shadow depth -
     * a gbuffer-stage input when a program samples it, but naming it as a second
     * shadow-stage output made the scope builder demote it to a colour attachment and
     * put a depth format at the head of the colour list both real packs died on at
     * shadow generation time (PACK-CONFIRM-LEG-VERDICTS-2026-11-29). This pack
     * samples it nowhere, so the plan omits the target itself (P0-2) while the
     * gbuffer input floor keeps naming it - the executor's transitions no-op on
     * the absent target, and a pack that does sample it keeps the target whole.
     */
    @Test
    void shadowPassOutputsCarryOneDepthAndTheDeclaredShadowColours(@TempDir Path tempDir) throws IOException {
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertEquals(List.of("shadowtex0", "shadowcolor0"),
                    shadowPassOf(compiled).outputTargets(),
                    "one depth output plus the one declared shadow colour");
            assertTrue(compiled.executionPlan().targetNamed("shadowtex1").isEmpty(),
                    "no program samples shadowtex1: the plan omits the snapshot target (P0-2)");
            OrderedPass.GBufferPass gbuffers = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof OrderedPass.GBufferPass)
                    .map(p -> (OrderedPass.GBufferPass) p)
                    .findFirst().orElseThrow();
            assertTrue(gbuffers.inputTargets().contains("shadowtex1"),
                    "the gbuffer stage's input floor still names shadowtex1");
        }
    }

    /** The Complementary shape: the shadow source declares two draw buffers, so the stage attaches both shadow colours. */
    @Test
    void shadowPassOutputsWidenWithTwoDeclaredShadowColours(@TempDir Path tempDir) throws IOException {
        Path shaders = writeShadowPack(tempDir, SHADOW_FSH_TWO_BUFFERS);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertEquals(List.of("shadowtex0", "shadowcolor0", "shadowcolor1"),
                    shadowPassOf(compiled).outputTargets(),
                    "the stage attaches every shadow colour the shadow programs declare");
        }
    }

    /**
     * The plan-list contract (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F2): the executor
     * transitions ONLY the targets a pass declares, but resolves descriptor writes
     * by program name - so the declared lists must cover what the programs actually
     * declare. A terrain program writing draw buffers 0 and 2 widens the gbuffer
     * stage's attachment set to both targets (in index order), and a deferred
     * program sampling colortex2 and shadowtex0 carries both in its input list.
     * The old hardcoded lists ([colortex0, depthtex0] out, [colortex0, depthtex0]
     * in) left colortex2 bound in COLOR_ATTACHMENT_OPTIMAL while sampled - the
     * leg-6 VUID-00344 shape.
     */
    @Test
    void passListsCoverTheTargetsTheProgramsDeclare(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        String terrainFshWide = """
                #version 120
                /* DRAWBUFFERS:02 */
                uniform sampler2D gtexture;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    gl_FragData[0] = texture2D(gtexture, texcoord) * tint;
                    gl_FragData[1] = vec4(0.5);
                }
                """;
        String deferredFsh = """
                #version 120
                uniform sampler2D colortex0;
                uniform sampler2D colortex2;
                uniform sampler2D shadowtex0;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord)
                            + texture2D(colortex2, texcoord)
                            + texture2D(shadowtex0, texcoord);
                }
                """;
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), terrainFshWide, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), deferredFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.GBufferPass gbuffers = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof OrderedPass.GBufferPass)
                    .map(p -> (OrderedPass.GBufferPass) p)
                    .findFirst().orElseThrow();
            assertEquals(List.of("colortex0", "colortex2", "depthtex0"), gbuffers.outputTargets(),
                    "the gbuffer scope attaches every draw target the terrain program declares, in index order");
            OrderedPass.DeferredPass deferred = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof OrderedPass.DeferredPass)
                    .map(p -> (OrderedPass.DeferredPass) p)
                    .findFirst().orElseThrow();
            assertTrue(deferred.inputTargets().contains("colortex2"),
                    "a target the deferred program samples is transitioned before the pass: "
                            + deferred.inputTargets());
            assertTrue(deferred.inputTargets().contains("shadowtex0"),
                    "a shadow target the deferred program samples is transitioned before the pass: "
                            + deferred.inputTargets());
            assertTrue(deferred.inputTargets().contains("colortex0")
                            && deferred.inputTargets().contains("depthtex0"),
                    "the hardcoded floor stays: " + deferred.inputTargets());
        }
    }

    /**
     * The depthtex2 order contract (EXE-04, snapshot placement corrected by
     * H3-07): the OptiFine depth-buffer contract defines {@code depthtex2} as
     * the scene depth with no translucent objects and no handheld objects, so
     * its snapshot sits at the opaque boundary - the one snapshot point
     * {@code depthtex1} is copied at, whose image {@code depthtex2} aliases
     * (P0-2) - ahead of the deferred passes, the translucent G-buffer half
     * and the hand. The hand still rides in its own pass (EXE-04), seated
     * between the snapshot and the post chain - not inside the translucent
     * G-buffer half - so its depth lands in depthtex0 alone and in neither
     * snapshot name. The hand pass carries the G-buffer stage's attachment scope
     * (its pipelines are the stage's) and the hand program's own sampled
     * targets as its input list, so the executor transitions and
     * feedback-isolates exactly what the hand reads.
     */
    @Test
    void handPassSitsBetweenDepthtex2SnapshotAndThePostChain(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_hand.vsh"), ENTITY_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_hand.fsh"), HAND_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            int translucent = indexOfFirst(passes,
                    p -> p instanceof OrderedPass.GBufferPass g && g.translucent());
            int snapshot = indexOfFirst(passes,
                    p -> p instanceof OrderedPass.DepthCopyPass d
                            && d.destinationTarget().equals("depthtex1"));
            int hand = indexOfFirst(passes, p -> p instanceof OrderedPass.HandPass);
            int post = indexOfFirst(passes,
                    p -> p instanceof OrderedPass.CompositePass || p instanceof OrderedPass.FinalPass);
            assertTrue(translucent >= 0, "the translucent G-buffer half exists: " + passes);
            assertTrue(snapshot >= 0 && snapshot < translucent,
                    "the depth snapshot (depthtex2's content, under its depthtex1 copy) "
                            + "precedes the translucent half (no translucent depth in it): " + passes);
            assertTrue(passes.stream().noneMatch(p -> p instanceof OrderedPass.DepthCopyPass d
                            && d.destinationTarget().equals("depthtex2")),
                    "depthtex2 has no copy pass of its own - it aliases depthtex1 (P0-2)");
            assertTrue(compiled.executionPlan().targetNamed("depthtex2").isPresent(),
                    "depthtex2 stays a plan target - the alias's second name");
            assertTrue(hand > snapshot,
                    "the hand pass is seated after the depthtex2 snapshot: " + passes);
            assertTrue(post > hand,
                    "the hand pass is seated ahead of the post chain: " + passes);
            OrderedPass.HandPass handPass = (OrderedPass.HandPass) passes.get(hand);
            OrderedPass.GBufferPass translucentPass = (OrderedPass.GBufferPass) passes.get(translucent);
            assertEquals(translucentPass.outputTargets(), handPass.outputTargets(),
                    "the hand pass carries the G-buffer stage's attachment scope");
            assertTrue(handPass.inputTargets().contains("depthtex1"),
                    "the hand pass transitions the targets the hand program samples: "
                            + handPass.inputTargets());
            assertFalse(handPass.inputTargets().contains("depthtex2"),
                    "the hand does not sample the snapshot it is seated after: "
                            + handPass.inputTargets());
        }
    }

    /**
     * The shadow-format contract (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F3): a shadow
     * program's pipeline formats come from the SHADOW colour settings - the table
     * the shadowcolor render targets are built from - not from the colortex table.
     * With colortex0 declared R11F_G11F_B10F and shadowcolor0 at its default, the
     * shadow pipeline must carry R8G8B8A8_UNORM (the attachment's format) while the
     * main terrain pipeline keeps B10G11R11_UFLOAT_PACK32. Reading the colortex
     * table for shadow programs was the leg-6 VUID-08910 shape exactly: pipeline
     * B10G11R11_UFLOAT_PACK32 against an R8G8B8A8_UNORM attachment.
     */
    @Test
    void shadowProgramsTakeTheirFormatsFromTheShadowTable(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        String formattedFsh = """
                #version 120
                /*
                const int colortex0Format = R11F_G11F_B10F;
                */
                #include "/common.glsl"
                uniform sampler2D gtexture;
                uniform float myDayFactor;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    gl_FragData[0] = boostColor(texture2D(gtexture, texcoord) * tint) * myDayFactor;
                }
                """;
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), formattedFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), formattedFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            TerrainStageProgram shadow = compiled.terrainPrograms()
                    .programFor(TerrainPassKind.SHADOW_SOLID).orElseThrow();
            assertEquals(List.of(org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM),
                    shadow.targetFormats().colorFormats(),
                    "the shadow pipeline carries the shadowcolor attachment's format");
            TerrainStageProgram main = compiled.terrainPrograms()
                    .programFor(TerrainPassKind.MAIN_SOLID).orElseThrow();
            assertEquals(List.of(org.lwjgl.vulkan.VK10.VK_FORMAT_B10G11R11_UFLOAT_PACK32),
                    main.targetFormats().colorFormats(),
                    "the main pipeline still reads the colortex table");
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM,
                    compiled.executionPlan().targetNamed("shadowcolor0").orElseThrow().format(),
                    "pipeline and attachment agree on the shadow colour format");
        }
    }

    /**
     * The stage-order contract (NEON-PACK-DIAGNOSIS-2026-11-30, T0-7; depth
     * snapshots corrected by H3-07): the plan must follow the Iris/OptiFine
     * canonical order - opaque G-buffers, the depth snapshot, the deferred
     * passes, the translucent G-buffers, composite, final. The OptiFine
     * depth-buffer contract defines depthtex1 as the no-translucent snapshot
     * and depthtex2 as no-translucent, no-handheld; both separations are
     * built by snapshot placement, so the one copy sits at the opaque
     * boundary and depthtex2 names its image under the alias (P0-2) - the
     * handheld separation is completed by the hand drawing after the
     * snapshot, in its own pass after the translucent half. The old single
     * GBufferPass ran the translucent kinds (water, and with them the
     * hand/weather/particle tail) BEFORE the deferred passes, so deferred
     * lighting overwrote them wholesale, and both depth copies trailed the
     * whole stage, leaving depthtex1 == depthtex0 == depthtex2 at composite
     * time and the water depth (depthtex1 - depthtex0) permanently zero;
     * the intermediate form moved only depthtex1 up and left depthtex2
     * trailing the translucent half, where it duplicated depthtex0 instead
     * of excluding translucent depth (H3-07).
     */
    @Test
    void planSplitsTheGBufferStageAroundTheDeferredPasses(@TempDir Path tempDir) throws IOException {
        Path shaders = writeStageOrderPack(tempDir, true);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            List<OrderedPass.GBufferPass> halves = passes.stream()
                    .filter(p -> p instanceof OrderedPass.GBufferPass)
                    .map(p -> (OrderedPass.GBufferPass) p)
                    .toList();
            assertEquals(2, halves.size(), "the G-buffer stage is exactly two halves");
            OrderedPass.GBufferPass opaque = halves.get(0);
            OrderedPass.GBufferPass translucent = halves.get(1);
            assertFalse(opaque.translucent(), "the first half is the opaque half");
            assertEquals(
                    List.of(TerrainPassKind.MAIN_SOLID, TerrainPassKind.MAIN_CUTOUT),
                    opaque.terrainKinds(), "the opaque half carries solid/cutout only");
            assertTrue(translucent.translucent(), "the second half is the translucent half");
            assertEquals(List.of(TerrainPassKind.MAIN_TRANSLUCENT), translucent.terrainKinds(),
                    "the translucent half carries the translucent kind only");
            assertEquals(opaque.inputTargets(), translucent.inputTargets(),
                    "both halves declare the one stage scope (inputs)");
            assertEquals(opaque.outputTargets(), translucent.outputTargets(),
                    "both halves declare the one stage scope (outputs)");

            int copy1 = indexOfFirst(passes, p -> p instanceof OrderedPass.DepthCopyPass copy
                    && copy.destinationTarget().equals("depthtex1"));
            int copy2 = indexOfFirst(passes, p -> p instanceof OrderedPass.DepthCopyPass copy
                    && copy.destinationTarget().equals("depthtex2"));
            int deferred = indexOfFirst(passes, p -> p instanceof OrderedPass.DeferredPass);
            int composite = indexOfFirst(passes, p -> p instanceof OrderedPass.CompositePass);
            int last = indexOfFirst(passes, p -> p instanceof OrderedPass.FinalPass);
            assertTrue(passes.indexOf(opaque) < copy1, "opaque G-buffers precede the depthtex1 copy");
            assertEquals(-1, copy2,
                    "depthtex2 has no copy of its own: it aliases depthtex1's image (P0-2)");
            assertTrue(compiled.executionPlan().targetNamed("depthtex2").isPresent(),
                    "depthtex2 stays a plan target - the alias's second name");
            assertTrue(copy1 < deferred, "the depth snapshot precedes the deferred passes");
            assertTrue(deferred < passes.indexOf(translucent),
                    "the deferred passes precede the translucent G-buffers");
            assertTrue(copy1 < passes.indexOf(translucent),
                    "the depth snapshot precedes the translucent G-buffers (no translucent depth in it)");
            assertTrue(copy1 < composite, "the depth snapshot precedes the composite passes");
            assertTrue(composite < last, "the composite passes precede the final pass");

            OrderedPass.DepthCopyPass depthCopy = (OrderedPass.DepthCopyPass) passes.get(copy1);
            assertEquals("depthtex0", depthCopy.sourceTarget());
            assertEquals(List.of("depthtex0"), depthCopy.inputTargets());
            assertEquals(List.of("depthtex1"), depthCopy.outputTargets());
            assertTrue(depthCopy.program().isEmpty(), "a depth copy carries no program");
        }
    }

    /**
     * The copy is structural, not deferred-driven: a pack with no deferred
     * programs still snapshots depthtex1 at the opaque boundary, between the
     * halves, when a program samples the snapshot names (the composite
     * program here samples both depthtex1 and depthtex2 - the second name
     * rides the alias and needs no copy of its own, P0-2). The hand pass is
     * structural too (EXE-04): it sits between the translucent half and the
     * composite passes whether or not the pack declares a hand program, so
     * the snapshot never carries the hand's depth.
     */
    @Test
    void planKeepsTheDepthCopyWithoutDeferredPrograms(@TempDir Path tempDir) throws IOException {
        Path shaders = writeStageOrderPack(tempDir, false);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            assertTrue(passes.stream().noneMatch(p -> p instanceof OrderedPass.DeferredPass));
            List<String> skeleton = passes.stream().map(p -> {
                if (p instanceof OrderedPass.GBufferPass gbuffer) {
                    return gbuffer.translucent() ? "gbuffer-translucent" : "gbuffer-opaque";
                }
                if (p instanceof OrderedPass.DepthCopyPass copy) {
                    return "copy->" + copy.destinationTarget();
                }
                return p.getClass().getSimpleName();
            }).toList();
            assertEquals(List.of(
                    "gbuffer-opaque", "copy->depthtex1",
                    "gbuffer-translucent", "HandPass",
                    "CompositePass", "FinalPass"), skeleton,
                    "the split, the one snapshot copy and the hand seat survive "
                            + "with no deferred programs in the pack");
        }
    }

    /**
     * The P0-2 omission: a pack whose programs sample neither depthtex1 nor
     * depthtex2 gets no snapshot machinery at all - no copy pass and no
     * snapshot targets - because nothing can read them (a sampler absent
     * from a program's named bindings binds a placeholder, never the
     * target). depthtex0, the live depth attachment, always stays. A pack
     * sampling only depthtex2 keeps the machinery whole: the copy lands in
     * depthtex1 and depthtex2 aliases its image.
     */
    @Test
    void planOmitsTheDepthSnapshotWhenNoProgramSamplesIt(@TempDir Path tempDir) throws IOException {
        Path plain = tempDir.resolve("plain");
        Path shaders = writeStageOrderPack(plain, false);
        // The stage-order fixture's composite samples both snapshot names;
        // replace it with the plain post program so nothing samples either.
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            assertTrue(plan.passes().stream().noneMatch(
                            p -> p instanceof OrderedPass.DepthCopyPass),
                    "no depth copy pass: " + plan.passes());
            assertTrue(plan.targetNamed("depthtex1").isEmpty(),
                    "depthtex1 leaves the plan when unsampled");
            assertTrue(plan.targetNamed("depthtex2").isEmpty(),
                    "depthtex2 leaves the plan with its alias source");
            assertTrue(plan.targetNamed("depthtex0").isPresent(),
                    "depthtex0 is the live depth attachment and always stays");
        }

        Path onlyTwo = tempDir.resolve("onlytwo");
        Path shaders2 = writeStageOrderPack(onlyTwo, false);
        Files.writeString(shaders2.resolve("composite.fsh"), """
                #version 120
                uniform sampler2D colortex0;
                uniform sampler2D depthtex2;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord)
                            + texture2D(depthtex2, texcoord) * 0.0;
                }
                """, StandardCharsets.UTF_8);
        try (CompiledShaderPack compiled = compiler.compile(
                shaders2, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            assertTrue(plan.passes().stream().anyMatch(
                            p -> p instanceof OrderedPass.DepthCopyPass copy
                                    && copy.destinationTarget().equals("depthtex1")),
                    "sampling depthtex2 alone keeps the snapshot copy into depthtex1");
            assertTrue(plan.targetNamed("depthtex1").isPresent()
                            && plan.targetNamed("depthtex2").isPresent(),
                    "both snapshot names stay plan targets");
        }
    }

    /**
     * The P0-2 omission on the shadow side: shadowtex1 is the executor's
     * snapshot of shadowtex0, taken between the opaque and translucent
     * shadow casters. A pack sampling it nowhere keeps neither the target
     * nor the snapshot (the executor keys the snapshot off the target's
     * presence); shadowtex0, the shadow depth the stage renders, stays.
     */
    @Test
    void planOmitsShadowtex1WhenNoProgramSamplesIt(@TempDir Path tempDir) throws IOException {
        Path shaders = writeShadowPack(tempDir, TERRAIN_FSH);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            assertTrue(plan.targetNamed("shadowtex1").isEmpty(),
                    "shadowtex1 leaves the plan when unsampled");
            assertTrue(plan.targetNamed("shadowtex0").isPresent(),
                    "shadowtex0 is the shadow stage's depth and always stays");
        }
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

    private static Path writeStageOrderPack(Path tempDir, boolean withDeferred) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        if (withDeferred) {
            Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
            Files.writeString(shaders.resolve("deferred.fsh"), POST_FSH, StandardCharsets.UTF_8);
        }
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), DEPTH_SAMPLING_POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    /** A post program sampling both depth snapshot names (the stage-order packs' composite). */
    private static final String DEPTH_SAMPLING_POST_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform sampler2D depthtex1;
            uniform sampler2D depthtex2;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord)
                        + texture2D(depthtex1, texcoord) * 0.0
                        + texture2D(depthtex2, texcoord) * 0.0;
            }
            """;

    /**
     * The enablement contract (NEON-PACK-DIAGNOSIS T1-3): a
     * {@code program.<dim>/<name>.enabled} gate keeps its program out of the
     * plan when it evaluates false - the literal {@code false} of BSL's
     * default-off passes, and an option expression whose option the pack never
     * turns on (the old evaluation defaulted unknown options to true, so
     * option-gated passes always ran). A gate that evaluates true, and
     * ungated programs, compile as before.
     */
    @Test
    void disabledProgramsStayOutOfThePlan(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Path world0 = shaders.resolve("world0");
        Files.createDirectories(world0);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), """
                program.world0/composite2.enabled = false
                program.world0/composite3.enabled = MOTION_BLUR
                program.world0/composite1.enabled = true
                """, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        for (String name : List.of("composite", "composite1", "composite2", "composite3", "final")) {
            Files.writeString(world0.resolve(name + ".vsh"), POST_VSH, StandardCharsets.UTF_8);
            Files.writeString(world0.resolve(name + ".fsh"), POST_FSH, StandardCharsets.UTF_8);
        }
        // The gated program's option is a declared pack option (a commented
        // #define, the BSL settings shape): declared, default off, and
        // referenced by an #ifdef like every real option - an unreferenced
        // define never enters the pack's option set. The first compile below
        // leaves it off; the second turns it on by override.
        Files.writeString(world0.resolve("composite3.fsh"), """
                //#define MOTION_BLUR
                #version 120
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() {
                #ifdef MOTION_BLUR
                    gl_FragData[0] = texture2D(colortex0, texcoord);
                #else
                    gl_FragData[0] = texture2D(colortex0, texcoord);
                #endif
                }
                """, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertEquals(Set.of("world0/composite2", "world0/composite3"),
                    Set.copyOf(compiled.sourcePack().getDisabledPrograms()),
                    "both the literal gate and the undeclared-option gate resolve disabled");
            List<String> compositeNames = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof OrderedPass.CompositePass)
                    .map(p -> ((OrderedPass.CompositePass) p).name())
                    .toList();
            assertEquals(List.of("composite", "composite1"), compositeNames,
                    "disabled composite passes never enter the plan");
            assertFalse(compiled.computeModules().containsKey("composite2"));
        }

        // The same gate opens when the pack's option is actually on.
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of("MOTION_BLUR", "true"), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<String> compositeNames = compiled.executionPlan().passes().stream()
                    .filter(p -> p instanceof OrderedPass.CompositePass)
                    .map(p -> ((OrderedPass.CompositePass) p).name())
                    .toList();
            assertEquals(List.of("composite", "composite1", "composite3"), compositeNames,
                    "an enabled option gate lets its program into the plan");
        }
    }

    /** A pack final that is observably its own program: it scales the sample by a declared uniform. */
    private static final String BOOST_FINAL_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform float finalBoost;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord) * finalBoost;
            }
            """;

    private static Path writePresentPack(Path tempDir, boolean withFinal) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shaders.properties"), """
                uniform.float.myDayFactor = clamp(sunAngle * 2.0, 0.0, 1.0)
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        if (withFinal) {
            Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
            Files.writeString(shaders.resolve("final.fsh"), BOOST_FINAL_FSH, StandardCharsets.UTF_8);
        }
        return shaders;
    }

    private static OrderedPass.FinalPass onlyFinalPass(CompiledShaderPack compiled) {
        List<OrderedPass.FinalPass> finals = compiled.executionPlan().passes().stream()
                .filter(p -> p instanceof OrderedPass.FinalPass)
                .map(p -> (OrderedPass.FinalPass) p)
                .toList();
        assertEquals(1, finals.size(), "the plan carries exactly one final pass");
        return finals.get(0);
    }

    /**
     * The present fallback (BH19-1): in the Iris/OptiFine model the final
     * program is optional - a pack without one presents the composite output
     * directly. Before this fix such a pack's plan carried no FinalPass, so
     * the executor reported every frame's final as skipped, the runtime
     * settled each attempt as a frame failure, and the activation machine
     * terminally FAILED the pack after three strikes. The compiler now
     * synthesizes the missing final from its built-in passthrough program:
     * the plan always carries a drawable final, so a final-less pack's
     * frames present and never accrue a frame failure for that reason.
     */
    @Test
    void packWithoutFinalGetsTheSynthesizedPresent(@TempDir Path tempDir) throws IOException {
        Path shaders = writePresentPack(tempDir, false);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.FinalPass finalPass = onlyFinalPass(compiled);
            assertEquals("final", finalPass.name());
            assertEquals(List.of(OrderedPass.FinalPass.SWAPCHAIN), finalPass.outputTargets());
            assertTrue(finalPass.program().isPresent(),
                    "the synthesized final carries a real program the executor can draw");
            assertEquals(SpirvModuleBundle.SPIRV_MAGIC, finalPass.program().get().vertexWords()[0]);
            assertEquals(SpirvModuleBundle.SPIRV_MAGIC, finalPass.program().get().fragmentWords()[0]);
            assertTrue(finalPass.inputTargets().contains("colortex0"),
                    "the present reads the composite chain's output");
            assertTrue(compiled.namedBindingsFor("final").stream()
                            .anyMatch(b -> "colortex0".equals(b.name())),
                    "the executor's binding table names colortex0 for the synthesized final");
            List<OrderedPass> passes = compiled.executionPlan().passes();
            int composite = indexOfFirst(passes, p -> p instanceof OrderedPass.CompositePass);
            int last = indexOfFirst(passes, p -> p instanceof OrderedPass.FinalPass);
            assertTrue(composite >= 0 && last > composite,
                    "the synthesized final still closes the frame, after the composite passes");
        }
    }

    /**
     * The second BH19-1 shape: the pack HAS a final, but the user (or the
     * pack's profile) disabled it with {@code program.final.enabled=false}.
     * The disabled program stays out of the plan - its declared uniform
     * never reaches the layout - and the synthesized present takes its
     * place, so the pack still presents instead of dying by frame failures.
     */
    @Test
    void disabledFinalGetsTheSynthesizedPresent(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Path world0 = shaders.resolve("world0");
        Files.createDirectories(world0);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), """
                program.world0/final.enabled = false
                """, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(world0.resolve("final.fsh"), BOOST_FINAL_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(Set.copyOf(compiled.sourcePack().getDisabledPrograms())
                            .contains("world0/final"),
                    "the gate resolves the pack's final as disabled");
            assertTrue(compiled.executionPlan().uniformLayout().fieldNamed("finalBoost").isEmpty(),
                    "the disabled final's own uniform never reaches the layout: its program is out");
            OrderedPass.FinalPass finalPass = onlyFinalPass(compiled);
            assertTrue(finalPass.program().isPresent(),
                    "the synthesized present replaces the disabled final");
            assertEquals(SpirvModuleBundle.SPIRV_MAGIC, finalPass.program().get().fragmentWords()[0]);
            assertTrue(finalPass.inputTargets().contains("colortex0"));
        }
    }

    /**
     * The unchanged shape (BH19-1): a pack whose final compiles keeps ITS
     * final - the synthesis is a fallback for a missing plan entry, never a
     * replacement. The pack final's declared uniform reaches the layout
     * through the harvest, and its compiled fragment differs from the
     * built-in passthrough the final-less pack receives.
     */
    @Test
    void packWithFinalKeepsItsOwnFinal(@TempDir Path tempDir) throws IOException {
        FacetPackCompiler compiler = new FacetPackCompiler();
        Path noFinalDir = tempDir.resolve("nofinal");
        Files.createDirectories(noFinalDir);
        int[] synthesizedFragment;
        try (CompiledShaderPack compiled = compiler.compile(
                writePresentPack(noFinalDir, false), Map.of(),
                PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            synthesizedFragment = onlyFinalPass(compiled).program().get().fragmentWords();
        }
        Path withFinalDir = tempDir.resolve("withfinal");
        Files.createDirectories(withFinalDir);
        try (CompiledShaderPack compiled = compiler.compile(
                writePresentPack(withFinalDir, true), Map.of(),
                PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            OrderedPass.FinalPass finalPass = onlyFinalPass(compiled);
            assertTrue(finalPass.program().isPresent());
            assertTrue(compiled.executionPlan().uniformLayout().fieldNamed("finalBoost").isPresent(),
                    "the pack final's declared uniform is harvested into the layout");
            assertFalse(java.util.Arrays.equals(
                            synthesizedFragment, finalPass.program().get().fragmentWords()),
                    "the planned final is the pack's own program, not the synthesized passthrough");
        }
    }

    /**
     * The render-target directive contract (NEON-PACK-DIAGNOSIS T1-3): the
     * plan's target specs carry the pack's own per-target directives -
     * {@code colortexNClear=false} (the history targets the executor must
     * LOAD, not clear), {@code colortexNMipmapEnabled} (the mip chain),
     * {@code size.buffer.*} per-axis sizing (relative scales and absolute
     * extents) - and a pass' {@code scale.*} directive becomes its plan
     * viewport. Before this wave the compiler hardcoded scale 1.0, clear
     * always, no mipmaps, and no viewport.
     */
    @Test
    void renderTargetSpecsCarryThePacksDirectives(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), """
                size.buffer.colortex1 = 0.5 0.25
                size.buffer.colortex2 = 512 256
                scale.composite = 0.5 0.25 0.125
                """, StandardCharsets.UTF_8);
        String compositeFsh = """
                #version 120
                /*
                const bool colortex1Clear = false;
                const bool colortex1MipmapEnabled = true;
                */
                uniform sampler2D colortex0;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord);
                }
                """;
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), compositeFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            var colortex0 = plan.targetNamed("colortex0").orElseThrow();
            assertTrue(colortex0.clear(), "an undirected target keeps the clearing default");
            assertFalse(colortex0.mipmapEnabled());
            assertEquals(1.0f, colortex0.sizeScale());

            var colortex1 = plan.targetNamed("colortex1").orElseThrow();
            assertFalse(colortex1.clear(), "colortex1Clear=false reaches the spec");
            assertTrue(colortex1.mipmapEnabled(), "colortex1MipmapEnabled reaches the spec");
            assertEquals(0.5f, colortex1.sizeScale(), "relative size.buffer scales X");
            assertEquals(0.25f, colortex1.sizeScaleY(), "relative size.buffer scales Y");

            var colortex2 = plan.targetNamed("colortex2").orElseThrow();
            assertEquals(512, colortex2.fixedWidth(), "absolute size.buffer fixes the width");
            assertEquals(256, colortex2.fixedHeight(), "absolute size.buffer fixes the height");

            OrderedPass.CompositePass composite = plan.passes().stream()
                    .filter(p -> p instanceof OrderedPass.CompositePass)
                    .map(p -> (OrderedPass.CompositePass) p)
                    .findFirst().orElseThrow();
            assertEquals(0.5f, composite.viewport().scale(), "scale.* becomes the pass viewport");
            assertEquals(0.25f, composite.viewport().offsetX());
            assertEquals(0.125f, composite.viewport().offsetY());
        }
    }

    /**
     * The custom-image contract (NEON-PACK-DIAGNOSIS T1-4b): {@code image.*}
     * directives become the plan's custom image specs - name, sampler name,
     * Vulkan format, extent, depth, clear flag and relative sizing - which
     * the executor allocates as GENERAL-layout images. Before this wave the
     * parsed directives had no consumer at all.
     */
    @Test
    void customImagesRideIntoThePlan(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), """
                image.voxel_img = voxel_img RED_INTEGER R16UI UNSIGNED_SHORT false false 128 128 64
                image.puddle_img = puddle_img RED_INTEGER R8UI UNSIGNED_BYTE true false 128 128
                image.rel_img = rel_img RGBA RGBA16F FLOAT false true 0.5 0.25
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<PackExecutionPlan.CustomImageSpec> images = compiled.executionPlan().customImages();
            assertEquals(3, images.size(), "every image.* directive reaches the plan: " + images);
            Map<String, PackExecutionPlan.CustomImageSpec> byName = images.stream()
                    .collect(java.util.stream.Collectors.toMap(
                            PackExecutionPlan.CustomImageSpec::name, java.util.function.Function.identity()));
            var voxel = byName.get("voxel_img");
            assertEquals("voxel_img", voxel.samplerName());
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R16_UINT, voxel.format());
            assertEquals(128, voxel.width());
            assertEquals(128, voxel.height());
            assertEquals(64, voxel.depth(), "a three-extent image is a 3D image");
            assertFalse(voxel.clear());
            var puddle = byName.get("puddle_img");
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R8_UINT, puddle.format());
            assertEquals(1, puddle.depth());
            assertTrue(puddle.clear(), "the clear flag rides into the spec");
            var rel = byName.get("rel_img");
            assertEquals(org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT, rel.format());
            assertEquals(0.5f, rel.relativeWidth());
            assertEquals(0.25f, rel.relativeHeight());
        }
    }

    /**
     * The custom-image dimensionality contract (Complementary audit EXE-05):
     * a one-extent {@code image.*} directive reaches the plan as a 1D image -
     * before this fix the plan dropped the directive's target entirely and
     * the executor created every image as 2D (or 3D by depth) - and a
     * {@code none} sampler spelling reaches the plan as a null sampler name
     * (a declared but unaddressable image) instead of failing the spec's
     * construction.
     */
    @Test
    void customImageDimensionalityAndUnaddressableNamesRideIntoThePlan(
            @TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), """
                image.line_img = none RED_INTEGER R8UI UNSIGNED_BYTE false false 256
                image.plane_img = plane_img RGBA RGBA8 UNSIGNED_BYTE false false 64 32
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<PackExecutionPlan.CustomImageSpec> images = compiled.executionPlan().customImages();
            assertEquals(2, images.size(), "both image.* directives reach the plan: " + images);
            Map<String, PackExecutionPlan.CustomImageSpec> byName = images.stream()
                    .collect(java.util.stream.Collectors.toMap(
                            PackExecutionPlan.CustomImageSpec::name, java.util.function.Function.identity()));
            var line = byName.get("line_img");
            assertNull(line.samplerName(), "the 'none' spelling is an unaddressable image");
            assertEquals(PackExecutionPlan.CustomImageSpec.Dimensionality.ONE, line.dimensionality(),
                    "a one-extent directive is a 1D image");
            assertEquals(256, line.width());
            var plane = byName.get("plane_img");
            assertEquals("plane_img", plane.samplerName());
            assertEquals(PackExecutionPlan.CustomImageSpec.Dimensionality.TWO, plane.dimensionality());
            assertEquals(64, plane.width());
            assertEquals(32, plane.height());
        }
    }

    private static final String COMPUTE_SAMPLE_WRITE = """
            #version 120
            layout(local_size_x = 1, local_size_y = 1) in;
            uniform sampler2D %s;
            layout(rgba8) uniform image2D %s;
            void main() {
                imageStore(%s, ivec2(0, 0), texture2D(%s, vec2(0.5)));
            }
            """;

    /**
     * The compute placement contract (NEON-PACK-DIAGNOSIS T1-4b): the begin
     * graphics pass opens the frame and its compute companions follow it; the
     * shadow companions and shadowcomp run AFTER the shadow pass whose targets
     * they consume (the previous shape never admitted shadowcomp at all, and
     * ran shadow compute ahead of the pass); a pass' compute companions follow
     * their own graphics pass. The pass edges come from the compiled bindings:
     * sampled targets are inputs, storage targets outputs.
     */
    @Test
    void computePassesArePlacedAndEdgedFromTheirBindings(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("shadowcolor0", "colortex0", "colortex0", "shadowcolor0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            List<OrderedPass.ComputePass> compute = passes.stream()
                    .filter(p -> p instanceof OrderedPass.ComputePass)
                    .map(p -> (OrderedPass.ComputePass) p)
                    .toList();
            assertEquals(List.of("begin", "shadowcomp", "composite"),
                    compute.stream().map(OrderedPass.ComputePass::name).toList(),
                    "every compute program of the pack enters the plan exactly once");
            assertEquals(OrderedPass.ComputeStage.BEGIN, compute.get(0).stage());
            int beginPass = indexOfFirst(passes, p -> p instanceof OrderedPass.BeginPass);
            assertEquals(0, beginPass, "the begin graphics pass opens the frame");
            assertEquals(beginPass + 1, passes.indexOf(compute.get(0)),
                    "begin compute follows its graphics pass");
            assertEquals(OrderedPass.ComputeStage.SHADOW, compute.get(1).stage());
            int shadowPass = indexOfFirst(passes, p -> p instanceof OrderedPass.ShadowPass);
            assertTrue(shadowPass >= 0 && shadowPass < passes.indexOf(compute.get(1)),
                    "shadowcomp runs after the shadow pass whose colours it reads");
            int shadowCompPass = indexOfFirst(
                    passes, p -> p instanceof OrderedPass.ShadowCompositePass);
            assertTrue(shadowPass < shadowCompPass
                            && shadowCompPass < passes.indexOf(compute.get(1)),
                    "the shadowcomp graphics pass sits between the shadow pass"
                            + " and its compute companions");
            assertEquals(List.of("shadowcolor0"), compute.get(1).inputTargets(),
                    "a sampled target is a compute input");
            assertEquals(List.of("colortex0"), compute.get(1).outputTargets(),
                    "a storage target is a compute output");
            assertEquals(OrderedPass.ComputeStage.COMPOSITE, compute.get(2).stage());
            int compositePass = indexOfFirst(passes, p -> p instanceof OrderedPass.CompositePass);
            assertTrue(compositePass >= 0 && compositePass < passes.indexOf(compute.get(2)),
                    "a pass' compute companions follow their graphics pass");
            assertEquals(List.of("colortex0"), compute.get(2).inputTargets());
            assertEquals(List.of("colortex1"), compute.get(2).outputTargets());
            assertTrue(compiled.computeModules().keySet()
                            .containsAll(List.of("begin", "shadowcomp", "composite")),
                    "the executor's compute module table carries every compute pass");
        }
    }

    /**
     * The compute side of the mipmapped-buffer union (Complementary audit
     * EXE-11): a {@code colortexNMipmapEnabled} const declared by a compute
     * program counts exactly like a graphics program's declaration - compute
     * sources carry no ProgramDirectives, so the compiler reads the consts
     * off their source with the same key rules (the legacy target names name
     * their buffer too, and a later literal false in the same source takes
     * the declaration back). Before the fix the union scanned graphics
     * sources only, so a buffer a compute pass samples with LOD never got
     * its mip chain.
     */
    @Test
    void computeProgramsContributeMipmappedBuffers(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shaders.properties"), "", StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.csh"), """
                #version 120
                /*
                const bool colortex2MipmapEnabled = true;
                */
                """ + COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("setup.csh"), """
                #version 120
                /*
                const bool colortex5MipmapEnabled = true;
                */
                """ + COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.csh"), """
                #version 120
                /*
                const bool gaux1MipmapEnabled = true;
                const bool colortex3MipmapEnabled = true;
                const bool colortex3MipmapEnabled = false;
                */
                """ + COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            assertTrue(plan.targetNamed("colortex2").orElseThrow().mipmapEnabled(),
                    "a begin compute declaration reaches the spec");
            assertTrue(plan.targetNamed("colortex5").orElseThrow().mipmapEnabled(),
                    "a setup compute declaration reaches the spec");
            assertTrue(plan.targetNamed("colortex4").orElseThrow().mipmapEnabled(),
                    "the legacy gaux1 name names colortex4");
            assertFalse(plan.targetNamed("colortex3").orElseThrow().mipmapEnabled(),
                    "a later false in the same source takes the declaration back");
            assertFalse(plan.targetNamed("colortex0").orElseThrow().mipmapEnabled(),
                    "an undeclared buffer keeps the default");
            assertFalse(plan.targetNamed("colortex1").orElseThrow().mipmapEnabled(),
                    "an undeclared buffer keeps the default");
        }
    }

    /**
     * The shadowcomp confinement contract (hunt C4-05): the shadowcomp program
     * group is planned on its own, not inside the shadow-pass branch - a pack
     * shipping shadowcomp without a shadow graphics program keeps its compute
     * pass (at the SHADOW graph position). The shadowcomp GRAPHICS pass is
     * planned only when its declared shadow colours exist as render targets:
     * target creation stays gated on the shadow program (the buildRenderTargets
     * seat), so without one there is nothing for the pass to render into.
     */
    @Test
    void shadowcompProgramsArePlannedWithoutAShadowProgram(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("shadowcolor0", "colortex0", "colortex0", "shadowcolor0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            assertEquals(-1, indexOfFirst(passes, p -> p instanceof OrderedPass.ShadowPass),
                    "the pack has no shadow pass");
            List<OrderedPass.ComputePass> compute = passes.stream()
                    .filter(p -> p instanceof OrderedPass.ComputePass)
                    .map(p -> (OrderedPass.ComputePass) p)
                    .toList();
            assertEquals(List.of("shadowcomp"), compute.stream().map(OrderedPass.ComputePass::name).toList(),
                    "shadowcomp compute is planned without a shadow pass");
            assertEquals(OrderedPass.ComputeStage.SHADOW, compute.get(0).stage());
            assertTrue(compiled.computeModules().containsKey("shadowcomp"),
                    "the executor's compute module table carries shadowcomp");
            assertEquals(-1, indexOfFirst(
                            passes, p -> p instanceof OrderedPass.ShadowCompositePass),
                    "no shadow colour targets exist without a shadow program,"
                            + " so the graphics pass has nothing to render into");
        }
    }

    /**
     * The compute-to-graphics barrier contract (hunt C4-06): the barrier every
     * fullscreen-family pass carries must name compute shader writes on its
     * source side - a stage's compute companions write render targets through
     * storage images, and the next graphics pass samples them. Without the
     * compute stage/access in the source mask that edge is unbarriered.
     */
    @Test
    void fullscreenPassBarriersCoverComputeWrites(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            int compositePass = indexOfFirst(passes, p -> p instanceof OrderedPass.CompositePass);
            int finalPass = indexOfFirst(passes, p -> p instanceof OrderedPass.FinalPass);
            int translucent = indexOfFirst(passes,
                    p -> p instanceof OrderedPass.GBufferPass && ((OrderedPass.GBufferPass) p).translucent());
            for (int index : List.of(compositePass, finalPass, translucent)) {
                assertTrue(index >= 0, "the pack plans the fullscreen-family passes");
                PackExecutionPlan.BarrierSpec barrier = passes.get(index).barrier();
                assertTrue((barrier.srcStageMask()
                                & org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT) != 0,
                        passes.get(index).name() + " barrier src stage covers compute: " + barrier);
                assertTrue((barrier.srcAccessMask()
                                & org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT) != 0,
                        passes.get(index).name() + " barrier src access covers shader writes: " + barrier);
            }
        }
    }

    /**
     * The begin/shadowcomp uniform harvest contract (hunt H2-05): a uniform
     * only a begin or shadowcomp graphics program declares must reach the
     * pack's shared uniform layout - the executor binds one buffer for every
     * program, so a member the harvest never saw would stay loose and the
     * program would fail to compile against the layout.
     */
    @Test
    void beginAndShadowcompUniformsAreHarvestedIntoTheLayout(@TempDir Path tempDir) throws IOException {
        String beginFsh = """
                #version 120
                uniform sampler2D colortex0;
                uniform float beginOnlyFactor;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord) * beginOnlyFactor;
                }
                """;
        String shadowcompFsh = """
                #version 120
                uniform sampler2D colortex0;
                uniform float shadowcompOnlyFactor;
                varying vec2 texcoord;
                void main() {
                    gl_FragData[0] = texture2D(colortex0, texcoord) * shadowcompOnlyFactor;
                }
                """;
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.fsh"), beginFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.fsh"), shadowcompFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            Set<String> fields = compiled.executionPlan().uniformLayout().fields().stream()
                    .map(PackExecutionPlan.PackUniformLayout.UniformField::name)
                    .collect(java.util.stream.Collectors.toSet());
            assertTrue(fields.contains("beginOnlyFactor"),
                    "the begin program's uniform is harvested: " + fields);
            assertTrue(fields.contains("shadowcompOnlyFactor"),
                    "the shadowcomp program's uniform is harvested: " + fields);
            List<OrderedPass> passes = compiled.executionPlan().passes();
            assertTrue(indexOfFirst(passes, p -> p instanceof OrderedPass.BeginPass) >= 0,
                    "the begin graphics pass is planned");
            int shadowCompPass = indexOfFirst(
                    passes, p -> p instanceof OrderedPass.ShadowCompositePass);
            assertTrue(shadowCompPass >= 0, "the shadowcomp graphics pass is planned");
            assertEquals(List.of("shadowcolor0"),
                    passes.get(shadowCompPass).outputTargets(),
                    "the shadowcomp graphics pass writes the shadow colour namespace");
        }
    }

    /**
     * The compute barrier contract (audit EXE-02): every compute pass -
     * BEGIN included - enters through a barrier whose source stages name
     * BOTH the graphics attachment stages and the compute stage, so a
     * dispatch is ordered after earlier graphics writes and after earlier
     * dispatches' shader writes (compute-to-compute). The gbuffer stage's
     * entry barrier likewise names the compute stage and its shader
     * writes, because the shadow stage it follows produces its targets
     * through shadowcomp dispatches as well as the shadow graphics pass.
     * Before this fix BEGIN carried BarrierSpec.NONE (no barrier recorded
     * at all) and neither spec named the compute stage on its source side.
     */
    @Test
    void computePassesAndTheGBufferStageCarryComputeBarrierEdges(@TempDir Path tempDir)
            throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("begin.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadowcomp.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("shadowcolor0", "colortex0", "colortex0", "shadowcolor0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), POST_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.csh"),
                COMPUTE_SAMPLE_WRITE.formatted("colortex0", "colortex1", "colortex1", "colortex0"),
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);

        long computeStage = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
        long shaderWrite = org.lwjgl.vulkan.VK13.VK_ACCESS_2_SHADER_WRITE_BIT;
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            List<OrderedPass> passes = compiled.executionPlan().passes();
            List<OrderedPass.ComputePass> compute = passes.stream()
                    .filter(p -> p instanceof OrderedPass.ComputePass)
                    .map(p -> (OrderedPass.ComputePass) p)
                    .toList();
            assertEquals(List.of("begin", "shadowcomp", "composite"),
                    compute.stream().map(OrderedPass.ComputePass::name).toList(),
                    "the pack's compute programs all enter the plan");
            for (OrderedPass.ComputePass pass : compute) {
                PackExecutionPlan.BarrierSpec barrier = pass.barrier();
                assertNotEquals(PackExecutionPlan.BarrierSpec.NONE, barrier,
                        pass.name() + ": no compute pass enters without a barrier");
                assertTrue((barrier.srcStageMask() & computeStage) != 0,
                        pass.name() + ": the compute-entry source stages name the compute stage, "
                                + "so a dispatch waits on earlier dispatches (compute-to-compute)");
                assertTrue((barrier.srcStageMask()
                        & org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT) != 0,
                        pass.name() + ": the compute-entry source stages keep the graphics stages");
                assertTrue((barrier.srcAccessMask() & shaderWrite) != 0,
                        pass.name() + ": the compute-entry source accesses name shader writes");
                assertEquals(computeStage, barrier.dstStageMask(),
                        pass.name() + ": the compute-entry edge lands on the compute stage");
            }
            OrderedPass.GBufferPass gbuffers = passes.stream()
                    .filter(p -> p instanceof OrderedPass.GBufferPass)
                    .map(p -> (OrderedPass.GBufferPass) p)
                    .filter(p -> !p.translucent())
                    .findFirst().orElseThrow();
            PackExecutionPlan.BarrierSpec gbufferBarrier = gbuffers.barrier();
            assertTrue((gbufferBarrier.srcStageMask() & computeStage) != 0,
                    "the gbuffer entry source stages name the compute stage, "
                            + "so the stage waits on shadowcomp's writes");
            assertTrue((gbufferBarrier.srcAccessMask() & shaderWrite) != 0,
                    "the gbuffer entry source accesses name the shadow stage's shader writes");
        }
    }
}
