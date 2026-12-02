/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.transform.PatchShaderType;
import org.soutalab.facet.shader.transform.TransformPatcher;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.Std140UniformPacker;
import org.soutalab.facet.vulkan.pack.SpirvReflection;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The layout contract the G3 fidelity seat escaped through
 * (G3-FIDELITY-SEAT-HUNT-2026-11-30): the executor binds ONE uniform buffer -
 * the plan's {@link PackUniformLayout}, written by the packer - for every
 * program of a pack, so the block a program's compiled SPIR-V declares must be
 * that layout for the members the program carries. Before this contract, no
 * test compared the SPIR-V side's member offsets against the plan: fullscreen
 * programs read the transformer-injected {@code iris_ProjectionMatrix} /
 * {@code iris_ModelViewMatrix} at declaration-order offsets the plan never
 * registered, over unrelated matrices' fragments, and the fullscreen quad
 * covered nothing. This test compiles a mini-pack end to end and pins, for
 * its fullscreen (deferred / final) programs:
 *
 * <ul>
 *   <li>the plan carries the injected matrix names (and the bare spellings)
 *       as fields - a field's presence is what gives the name a writer;</li>
 *   <li>the pair's fields are WRITTEN the frame's gbuffer matrices;</li>
 *   <li>every block member offset in the compiled SPIR-V, both stages, equals
 *       the plan offset of the same member, in the lowering's emission order
 *       (production strips member names, so the order is reproduced through
 *       the same patch + lowering the compiler runs);</li>
 *   <li>the fullscreen vertex transform the lowering emits is the identity -
 *       the executor's quad is already in NDC, the Iris fullscreen supply
 *       form - so coverage no longer depends on any uniform value.</li>
 * </ul>
 */
class PackUniformLayoutContractTest {

    private static final String TERRAIN_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    private static final String TERRAIN_FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord);
            }
            """;

    // The uniform reads below are scaled by a small NON-ZERO factor on purpose:
    // a * 0.0 factor is constant-folded by the compiler before liveness analysis,
    // which drops the whole block from the stage module and leaves nothing to
    // reflect. The reads must stay live so the compiled block is really there.
    private static final String POST_VSH = """
            #version 120
            uniform float frameTimeCounter;
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform()
                        + vec4(frameTimeCounter * 0.0000001)
                        + vec4((iris_ProjectionMatrix[3][3] + iris_ModelViewMatrix[3][3]) * 0.0000001);
            }
            """;

    private static final String DEFERRED_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform float viewWidth;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord) + vec4(viewWidth * 0.0000001);
            }
            """;

    private static final String FINAL_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform float frameTimeCounter;
            uniform float viewWidth;
            uniform vec3 cameraPositionFract;
            uniform bool is_invisible;
            uniform float packCustomGlow;
            uniform vec3 packCustomPalette[2];
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord)
                        + vec4((frameTimeCounter + viewWidth + packCustomGlow) * 0.0000001)
                        + vec4(packCustomPalette[1] * 0.0000001, 0.0)
                        + vec4(cameraPositionFract * 0.0000001, 0.0)
                        + vec4((is_invisible ? 1.0 : 0.0) * 0.0000001);
            }
            """;

    @Test
    void fullscreenBlockOffsetsInSpirvMatchThePlanLayout(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), DEFERRED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), DEFERRED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), FINAL_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan plan = compiled.executionPlan();
            PackUniformLayout layout = plan.uniformLayout();

            // The transformer-injected names and the bare spellings are plan
            // fields: presence is what gives them writers.
            for (String name : List.of(
                    "iris_ModelViewMatrix", "iris_ModelViewMatrixInverse",
                    "iris_ProjectionMatrix", "iris_ProjectionMatrixInverse",
                    "iris_NormalMatrix", "iris_LightmapTextureMatrix", "iris_TextureMatrix",
                    "textureMatrix", "normalMatrix", "cameraUp")) {
                assertTrue(layout.fieldNamed(name).isPresent(),
                        () -> "plan layout carries no field for " + name);
            }
            // Pack-declared members outside the standard set are harvested into
            // the plan (zero-written), scalar and array alike.
            assertTrue(layout.fieldNamed("packCustomGlow").isPresent(),
                    "pack-declared scalar was not harvested into the plan");
            assertTrue(layout.fieldNamed("packCustomPalette").isPresent(),
                    "pack-declared array was not harvested into the plan");
            assertEquals(32, layout.fieldNamed("packCustomPalette").orElseThrow().sizeBytes());

            // The pair's fields are written the frame's gbuffer matrices.
            ShaderFrameState state = compiled.frameState();
            state.gbufferProjection.set(new Matrix4f().translation(3f, 5f, 7f).scale(2f));
            state.gbufferModelView.set(new Matrix4f().translation(-11f, 13f, -17f));
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
                compiled.terrainPrograms().updateFrameUniforms(ubo, new FrameContext(5L, 120, 0.5f));
                assertFieldBytesEqual(ubo, layout, "iris_ProjectionMatrix", "gbufferProjection");
                assertFieldBytesEqual(ubo, layout, "iris_ModelViewMatrix", "gbufferModelView");
            }

            // The compiled fullscreen programs' blocks agree with the plan.
            OrderedPass.FinalPass finalPass = plan.passes().stream()
                    .filter(p -> p instanceof OrderedPass.FinalPass)
                    .map(p -> (OrderedPass.FinalPass) p)
                    .findFirst()
                    .orElseThrow();
            assertBlockAgreement(plan, finalPass.program().orElseThrow(), POST_VSH, FINAL_FSH);

            OrderedPass.DeferredPass deferredPass = plan.passes().stream()
                    .filter(p -> p instanceof OrderedPass.DeferredPass)
                    .map(p -> (OrderedPass.DeferredPass) p)
                    .findFirst()
                    .orElseThrow();
            assertBlockAgreement(plan, deferredPass.program().orElseThrow(), POST_VSH, DEFERRED_FSH);
        }
    }

    // The reads are scaled by a non-zero factor for the same liveness reason
    // as the fullscreen sources above.
    private static final String INITIALIZED_TERRAIN_FSH = """
            #version 120
            uniform sampler2D gtexture;
            uniform float declaredHeight = 192.0;
            uniform bool nightFlag = true;
            uniform float plainLevel;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord)
                        + vec4((declaredHeight + plainLevel) * 0.0000001)
                        + vec4((nightFlag ? 1.0 : 0.0) * 0.0000001);
            }
            """;

    /**
     * The initializer contract end to end (PACK-UBO-FOLLOWUP-2026-11-30): a
     * member a pack program declares WITH a constant initializer reads that
     * value in the compiled pack's frame block - the harvest carries the
     * lowering's evaluated default into the layout's constant writer - while
     * a member declared without one keeps the GL default zero.
     */
    @Test
    void declaredInitializersReachTheCompiledPack(@TempDir Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), INITIALIZED_TERRAIN_FSH,
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), DEFERRED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), DEFERRED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), FINAL_FSH, StandardCharsets.UTF_8);

        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackUniformLayout layout = compiled.executionPlan().uniformLayout();
            assertEquals(PackUniformLayout.UniformType.FLOAT,
                    layout.fieldNamed("declaredHeight").orElseThrow().type());
            assertEquals(PackUniformLayout.UniformType.INT,
                    layout.fieldNamed("nightFlag").orElseThrow().type(),
                    "a GLSL bool member lowers onto an INT plan field");
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
                compiled.terrainPrograms().updateFrameUniforms(ubo, new FrameContext(5L, 120, 0.5f));
                assertEquals(192.0f, floatAt(ubo, layout, "declaredHeight"),
                        "the declared initializer is the member's value");
                assertEquals(1, intAt(ubo, layout, "nightFlag"),
                        "a bool initializer of true reads as the integer 1");
                assertEquals(0.0f, floatAt(ubo, layout, "plainLevel"),
                        "no initializer: the GL default zero stands");
            }
        }
    }

    private static void assertFieldBytesEqual(MemorySegment ubo, PackUniformLayout layout,
                                              String fieldName, String sourceName) {
        PackUniformLayout.UniformField field = layout.fieldNamed(fieldName).orElseThrow();
        PackUniformLayout.UniformField source = layout.fieldNamed(sourceName).orElseThrow();
        assertEquals(source.sizeBytes(), field.sizeBytes(), fieldName + " size");
        MemorySegment fieldBytes = ubo.asSlice(field.offsetBytes(), field.sizeBytes());
        MemorySegment sourceBytes = ubo.asSlice(source.offsetBytes(), source.sizeBytes());
        assertEquals(-1L, fieldBytes.mismatch(sourceBytes),
                () -> fieldName + " is not written the " + sourceName + " value");
    }

    /**
     * Reproduces the lowering's emission order for one fullscreen program
     * (the same patch + lowering the compiler runs; the production compile
     * strips member names from the SPIR-V, so index i of the reflected block
     * is member i of this list) and asserts every reflected offset, both
     * stages, is the plan offset of that member.
     */
    private static void assertBlockAgreement(PackExecutionPlan plan, SpirvModuleBundle bundle,
                                             String vsh, String fsh) {
        Map<PatchShaderType, String> patched = TransformPatcher.patchComposite(vsh, null, fsh);
        assertNotNull(patched, "composite patch refused the test program");
        ModGlslTranslator.Result lowered = ModGlslTranslator.translatePack(
                patched.get(PatchShaderType.VERTEX), patched.get(PatchShaderType.FRAGMENT),
                plan.uniformLayout());
        assertTrue(lowered.ok(), () -> "layout lowering failed: " + lowered.failure());
        List<ModGlslTranslator.UniformMember> members = lowered.uniforms();
        assertFalse(members.isEmpty(), "fullscreen program carries no uniform block members");
        assertTrue(members.stream().anyMatch(m -> m.name().equals("iris_ProjectionMatrix")),
                "the injected projection matrix is not a block member");
        assertTrue(members.stream().anyMatch(m -> m.name().equals("iris_ModelViewMatrix")),
                "the injected model-view matrix is not a block member");
        // The fullscreen vertex transform is the VBO-less triangle synthesized from gl_VertexIndex.
        assertTrue(lowered.vertex().contains("return iris_fs_vertex();"),
                "fullscreen ftransform is not the VBO-less fullscreen triangle");

        assertStageAgreement(bundle.vertexWords(), members, plan, "vertex");
        assertStageAgreement(bundle.fragmentWords(), members, plan, "fragment");
    }

    private static void assertStageAgreement(int[] words, List<ModGlslTranslator.UniformMember> members,
                                             PackExecutionPlan plan, String stage) {
        SpirvReflection.ModuleInfo info = SpirvReflection.reflect(words);
        SpirvReflection.DescriptorVariable ubo = info.descriptors().stream()
                .filter(d -> d.kind() == SpirvReflection.DescriptorKind.UNIFORM_BUFFER)
                .findFirst()
                .orElseThrow(() -> new AssertionError(stage + " stage declares no uniform buffer"));
        int struct = ubo.pointeeTypeId();
        Map<Integer, Integer> reflected = info.structMemberOffsets().get(struct);
        assertNotNull(reflected, () -> stage + " stage block carries no member offsets");
        assertEquals(members.size(), reflected.size(),
                () -> stage + " stage block member count differs from the lowering's");
        for (int i = 0; i < members.size(); i++) {
            final int index = i;
            ModGlslTranslator.UniformMember member = members.get(index);
            int spirvOffset = info.memberOffset(struct, index);
            assertEquals(member.offset(), spirvOffset,
                    () -> stage + " member " + index + " (" + member.name() + ") sits at a SPIR-V offset "
                            + "other than the lowering's");
            assertEquals(plan.uniformLayout().fieldNamed(member.name()).orElseThrow().offsetBytes(),
                    spirvOffset,
                    () -> stage + " member " + index + " (" + member.name() + ") sits at a SPIR-V offset "
                            + "other than the plan's");
        }
    }

    // ------------------------------------------------------------------
    // Yardstick pack census (SOL2-PACK-UBO-2026-11-30).
    //
    // Provenance: extracted 2026-11-30 by a deterministic declaration scan
    // of every shader source in the yardstick assets BSL_v10.1.8.zip (292
    // files) and ComplementaryReimagined_r5.9.3.zip (426 files), the
    // fixture copies on the user's PC. Sampler and storage-image uniforms
    // are excluded by kind: they bind through the attachment path, not
    // this block (BSL: 31 samplers, 3 images; Complementary: 37 samplers,
    // 7 images). Every VALUE uniform a yardstick pack declares sits in
    // exactly one of four classes:
    //   WRITER_BACKED  - a field of the standard layout with a real writer;
    //   CUSTOM_DEFINED - defined by the pack itself in shaders.properties
    //     and supplied through the stareval/customs channel, so it must
    //     NOT be a builtin field of the standard layout;
    //   NAMED_REFUSALS - no writer exists anywhere in the supply path; the
    //     harvest's zero is the defined value and the reason is recorded
    //     per name. A refusal name must stay OUT of the standard layout
    //     until a real writer lands, at which point it moves classes here.
    //   INITIALIZER_DEFINED - the pack itself declares the member with a
    //     constant initializer (uniform bool heavyFog = false;), and
    //     the harvest carries that value into the layout as the member's
    //     constant writer (PACK-UBO-FOLLOWUP-2026-11-30). Not a standard
    //     layout field: it arrives with the harvest's extras, like the
    //     customs channel but through the declaration itself. The class
    //     pins the declared value the written bytes must carry.
    // ------------------------------------------------------------------

    /** One INITIALIZER_DEFINED census member: its GLSL spelling and declared value. */
    private record InitializerDecl(String glslType, float[] values) {
    }

    @Test
    void yardstickCensusIsFullyClassified() {
        PackUniformLayout layout = Std140UniformPacker.buildStandard(null, new ShaderFrameState()).layout();
        assertCensusClassified(layout, "BSL",
                BSL_CENSUS, BSL_WRITER_BACKED, BSL_CUSTOM_DEFINED, BSL_NAMED_REFUSALS,
                BSL_INITIALIZER_DEFINED);
        assertCensusClassified(layout, "Complementary",
                COMP_CENSUS, COMP_WRITER_BACKED, COMP_CUSTOM_DEFINED, COMP_NAMED_REFUSALS,
                COMP_INITIALIZER_DEFINED);
    }

    private static void assertCensusClassified(PackUniformLayout layout, String pack,
                                               Set<String> census, Map<String, Integer> writerBacked,
                                               Set<String> customDefined,
                                               Map<String, String> namedRefusals,
                                               Map<String, InitializerDecl> initializerDefined) {
        Set<String> classified = new HashSet<>();
        writerBacked.keySet().forEach(n -> assertTrue(classified.add(n),
                () -> pack + ": " + n + " is classified twice"));
        customDefined.forEach(n -> assertTrue(classified.add(n),
                () -> pack + ": " + n + " is classified twice"));
        namedRefusals.keySet().forEach(n -> assertTrue(classified.add(n),
                () -> pack + ": " + n + " is classified twice"));
        initializerDefined.keySet().forEach(n -> assertTrue(classified.add(n),
                () -> pack + ": " + n + " is classified twice"));
        assertEquals(census, classified,
                () -> pack + ": the classification does not cover the declared set exactly");
        writerBacked.forEach((name, size) -> {
            PackUniformLayout.UniformField field = layout.fieldNamed(name).orElseThrow(
                    () -> new AssertionError(
                            pack + ": writer-backed " + name + " is not a standard layout field"));
            assertEquals(size.intValue(), field.sizeBytes(), () -> pack + ": " + name + " size");
        });
        for (String name : customDefined) {
            assertTrue(layout.fieldNamed(name).isEmpty(),
                    () -> pack + ": pack-defined " + name
                            + " must arrive via the customs channel, not the builtins");
        }
        namedRefusals.forEach((name, reason) -> {
            assertFalse(reason.isBlank(), () -> pack + ": refusal " + name + " carries no reason");
            assertTrue(layout.fieldNamed(name).isEmpty(),
                    () -> pack + ": refused " + name + " entered the standard layout ("
                            + reason + ")");
        });
        for (String name : initializerDefined.keySet()) {
            assertTrue(layout.fieldNamed(name).isEmpty(),
                    () -> pack + ": initializer-defined " + name
                            + " must arrive via the harvest's extras, not the builtins");
        }
        assertInitializerValues(pack, initializerDefined);
    }

    /**
     * The harvest's half of the initializer contract: extras built exactly as
     * the harvest builds them (the lowering's std140 geometry, the plan type
     * of the GLSL spelling, the evaluated declared value) must land in the
     * block carrying the declared value, not zeros.
     */
    private static void assertInitializerValues(String pack,
                                                Map<String, InitializerDecl> initializerDefined) {
        if (initializerDefined.isEmpty()) {
            return;
        }
        List<Std140UniformPacker.ExtraUniform> extras = initializerDefined.entrySet().stream()
                .map(e -> {
                    int[] geometry = ModGlslTranslator.std140(e.getValue().glslType(), 0);
                    PackUniformLayout.UniformType type = switch (e.getValue().glslType()) {
                        case "float" -> PackUniformLayout.UniformType.FLOAT;
                        // The harvest's type mapping sends a GLSL bool to INT.
                        case "bool" -> PackUniformLayout.UniformType.INT;
                        default -> throw new IllegalArgumentException(
                                "census initializer spelling not mapped: " + e.getValue().glslType());
                    };
                    return new Std140UniformPacker.ExtraUniform(
                            e.getKey(), type, geometry[0], geometry[1], 0, e.getValue().values());
                })
                .toList();
        ShaderFrameState state = new ShaderFrameState();
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(null, state, extras);
        PackUniformLayout layout = packer.layout();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
            packer.writeFrame(ubo, new FrameContext(1L, 0, 0.0f), state);
            initializerDefined.forEach((name, decl) -> {
                PackUniformLayout.UniformField field = layout.fieldNamed(name).orElseThrow(
                        () -> new AssertionError(
                                pack + ": initializer-defined " + name + " is not a layout field"));
                assertEquals(ModGlslTranslator.std140(decl.glslType(), 0)[1], field.sizeBytes(),
                        () -> pack + ": " + name + " size");
                if (field.type() == PackUniformLayout.UniformType.FLOAT) {
                    assertEquals(decl.values()[0], floatAt(ubo, layout, name),
                            () -> pack + ": " + name + " must read its declared initializer");
                } else {
                    assertEquals((int) decl.values()[0], intAt(ubo, layout, name),
                            () -> pack + ": " + name + " must read its declared initializer");
                }
            });
        }
    }

    @Test
    void eyeBrightnessSmoothIsAnIntegerPair() {
        PackUniformLayout layout = Std140UniformPacker.buildStandard(null, new ShaderFrameState()).layout();
        PackUniformLayout.UniformField field = layout.fieldNamed("eyeBrightnessSmooth").orElseThrow();
        assertEquals(PackUniformLayout.UniformType.IVEC2, field.type(),
                "the packs declare eyeBrightnessSmooth as ivec2 light levels (0..240); "
                        + "a float pair writes bit patterns the shader reads as garbage integers");
    }

    @Test
    void censusPromotionsWriteRealValues() {
        ShaderFrameState state = new ShaderFrameState();
        state.cameraPosition.set(10.25, 64.5, -3.75);
        state.previousCameraPosition.set(-0.5, 63.25, 100.0);
        state.darknessLightFactor = 0.375f;
        state.isInvisible = true;
        state.atlasWidth = 1024;
        state.atlasHeight = 512;
        state.eyeBrightnessSmoothBlock = 37.0f;
        state.eyeBrightnessSmoothSky = 240.0f;
        state.cloudHeight = 176.0f;
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(null, state);
        PackUniformLayout layout = packer.layout();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
            packer.writeFrame(ubo, new FrameContext(1L, 0, 0.0f), state);
            assertEquals(0.375f, floatAt(ubo, layout, "darknessLightFactor"));
            assertEquals(176.0f, floatAt(ubo, layout, "cloudHeight"),
                    "the fed cloud-plane Y reaches the block (not the harvest's zero)");
            assertVec3(ubo, layout, "cameraPositionFract", 0.25f, 0.5f, 0.25f);
            assertIVec3(ubo, layout, "cameraPositionInt", 10, 64, -4);
            assertVec3(ubo, layout, "previousCameraPositionFract", 0.5f, 0.25f, 0.0f);
            assertIVec3(ubo, layout, "previousCameraPositionInt", -1, 63, 100);
            assertEquals(1, intAt(ubo, layout, "is_invisible"));
            assertIVec2(ubo, layout, "atlasSize", 1024, 512);
            // The smooth pair is read back as INTEGERS: as floats, 37.0f's
            // bit pattern would be 1108738048, not 37.
            int smooth = layout.fieldNamed("eyeBrightnessSmooth").orElseThrow().offsetBytes();
            assertEquals(37, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, smooth));
            assertEquals(240, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, smooth + 4));
        }
    }

    private static float floatAt(MemorySegment ubo, PackUniformLayout layout, String name) {
        return ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED,
                layout.fieldNamed(name).orElseThrow().offsetBytes());
    }

    private static int intAt(MemorySegment ubo, PackUniformLayout layout, String name) {
        return ubo.get(ValueLayout.JAVA_INT_UNALIGNED,
                layout.fieldNamed(name).orElseThrow().offsetBytes());
    }

    private static void assertVec3(MemorySegment ubo, PackUniformLayout layout, String name,
                                   float x, float y, float z) {
        int off = layout.fieldNamed(name).orElseThrow().offsetBytes();
        assertEquals(x, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, off), name + ".x");
        assertEquals(y, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 4), name + ".y");
        assertEquals(z, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, off + 8), name + ".z");
    }

    private static void assertIVec3(MemorySegment ubo, PackUniformLayout layout, String name,
                                    int x, int y, int z) {
        int off = layout.fieldNamed(name).orElseThrow().offsetBytes();
        assertEquals(x, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, off), name + ".x");
        assertEquals(y, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, off + 4), name + ".y");
        assertEquals(z, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, off + 8), name + ".z");
    }

    private static void assertIVec2(MemorySegment ubo, PackUniformLayout layout, String name,
                                    int x, int y) {
        int off = layout.fieldNamed(name).orElseThrow().offsetBytes();
        assertEquals(x, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, off), name + ".x");
        assertEquals(y, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, off + 4), name + ".y");
    }

    /**
     * The constant writer's shapes (PACK-UBO-FOLLOWUP-2026-11-30): a declared
     * initializer lands as the member's value for every family the lowering
     * can evaluate - float as-is, integer families by conversion (a bool's
     * true arrives as 1.0 and must read back as the integer 1), vectors
     * contiguous, matrix columns at the 16-byte std140 stride with the
     * padding defined as zero, array elements at the array stride. A member
     * without an initializer keeps the zero writer.
     */
    @Test
    void constantExtrasWriteTheirDeclaredValues() {
        List<Std140UniformPacker.ExtraUniform> extras = List.of(
                new Std140UniformPacker.ExtraUniform("declaredHeight",
                        PackUniformLayout.UniformType.FLOAT, 4, 4, 0, new float[]{192.0f}),
                new Std140UniformPacker.ExtraUniform("nightGain",
                        PackUniformLayout.UniformType.INT, 4, 4, 0, new float[]{7.0f}),
                new Std140UniformPacker.ExtraUniform("nightFlag",
                        PackUniformLayout.UniformType.INT, 4, 4, 0, new float[]{1.0f}),
                new Std140UniformPacker.ExtraUniform("tint",
                        PackUniformLayout.UniformType.VEC3, 16, 12, 0,
                        new float[]{0.25f, 0.5f, 0.75f}),
                new Std140UniformPacker.ExtraUniform("pair",
                        PackUniformLayout.UniformType.FLOAT, 16, 32, 2, new float[]{3.0f, 4.0f}),
                new Std140UniformPacker.ExtraUniform("basis",
                        PackUniformLayout.UniformType.MAT3, 16, 48, 0,
                        new float[]{1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f}),
                new Std140UniformPacker.ExtraUniform("plainLevel",
                        PackUniformLayout.UniformType.FLOAT, 4, 4));
        ShaderFrameState state = new ShaderFrameState();
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(null, state, extras);
        PackUniformLayout layout = packer.layout();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
            // Pre-fill with garbage: a writer that leaves bytes undefined
            // (the matrix column padding above all) must not pass on the
            // arena's zero fill.
            for (long i = 0; i < layout.blockSizeBytes(); i++) {
                ubo.set(ValueLayout.JAVA_BYTE, i, (byte) 0x7F);
            }
            packer.writeFrame(ubo, new FrameContext(1L, 0, 0.0f), state);
            assertEquals(192.0f, floatAt(ubo, layout, "declaredHeight"));
            assertEquals(7, intAt(ubo, layout, "nightGain"));
            assertEquals(1, intAt(ubo, layout, "nightFlag"));
            assertVec3(ubo, layout, "tint", 0.25f, 0.5f, 0.75f);
            int pair = layout.fieldNamed("pair").orElseThrow().offsetBytes();
            assertEquals(3.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, pair), "pair[0]");
            assertEquals(4.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, pair + 16), "pair[1]");
            int basis = layout.fieldNamed("basis").orElseThrow().offsetBytes();
            assertEquals(1.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, basis), "basis[0][0]");
            assertEquals(4.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, basis + 16), "basis[1][0]");
            assertEquals(9.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, basis + 40), "basis[2][2]");
            assertEquals(0, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, basis + 12),
                    "basis column padding must be defined zero");
            assertEquals(0.0f, floatAt(ubo, layout, "plainLevel"),
                    "a member without an initializer keeps the zero writer");
        }
    }

    /**
     * The double-precision writer (R-261): a double-family member's declared
     * value lands as 8-byte components at its std140 seats - a dvec3
     * contiguous, a dmat3's columns at the 32-byte column stride with the
     * column tail defined zero, a non-square float matrix's columns at the
     * 16-byte stride over its own row count, array elements at the array
     * stride. The values arrive as floats (the lowering's evaluation) and
     * widen exactly.
     */
    @Test
    void constantDoubleExtrasWriteEightByteComponents() {
        List<Std140UniformPacker.ExtraUniform> extras = List.of(
                new Std140UniformPacker.ExtraUniform("gain",
                        PackUniformLayout.UniformType.DOUBLE, 8, 8, 0, new float[]{0.5f}),
                new Std140UniformPacker.ExtraUniform("anchor",
                        PackUniformLayout.UniformType.DVEC3, 32, 24, 0,
                        new float[]{1.5f, 2.5f, 3.5f}),
                new Std140UniformPacker.ExtraUniform("frame",
                        PackUniformLayout.UniformType.DMAT3, 32, 96, 0,
                        new float[]{1f, 2f, 3f, 4f, 5f, 6f, 7f, 8f, 9f}),
                new Std140UniformPacker.ExtraUniform("basis",
                        PackUniformLayout.UniformType.MAT2X3, 16, 32, 0,
                        new float[]{1f, 2f, 3f, 4f, 5f, 6f}),
                new Std140UniformPacker.ExtraUniform("pair",
                        PackUniformLayout.UniformType.DVEC2, 16, 32, 2,
                        new float[]{1f, 2f, 3f, 4f}));
        ShaderFrameState state = new ShaderFrameState();
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(null, state, extras);
        PackUniformLayout layout = packer.layout();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
            for (long i = 0; i < layout.blockSizeBytes(); i++) {
                ubo.set(ValueLayout.JAVA_BYTE, i, (byte) 0x7F);
            }
            packer.writeFrame(ubo, new FrameContext(1L, 0, 0.0f), state);
            int gain = layout.fieldNamed("gain").orElseThrow().offsetBytes();
            assertEquals(0.5, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, gain), "gain");
            int anchor = layout.fieldNamed("anchor").orElseThrow().offsetBytes();
            assertEquals(1.5, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, anchor), "anchor.x");
            assertEquals(2.5, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, anchor + 8), "anchor.y");
            assertEquals(3.5, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, anchor + 16), "anchor.z");
            int frame = layout.fieldNamed("frame").orElseThrow().offsetBytes();
            assertEquals(1.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, frame), "frame[0][0]");
            assertEquals(3.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, frame + 16), "frame[0][2]");
            assertEquals(0, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, frame + 24),
                    "frame column padding must be defined zero");
            assertEquals(4.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, frame + 32), "frame[1][0]");
            assertEquals(9.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, frame + 80), "frame[2][2]");
            int basis = layout.fieldNamed("basis").orElseThrow().offsetBytes();
            assertEquals(1.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, basis), "basis[0][0]");
            assertEquals(3.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, basis + 8), "basis[0][2]");
            assertEquals(4.0f, ubo.get(ValueLayout.JAVA_FLOAT_UNALIGNED, basis + 16), "basis[1][0]");
            assertEquals(0, ubo.get(ValueLayout.JAVA_INT_UNALIGNED, basis + 12),
                    "basis column padding must be defined zero");
            int pair = layout.fieldNamed("pair").orElseThrow().offsetBytes();
            assertEquals(1.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, pair), "pair[0].x");
            assertEquals(2.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, pair + 8), "pair[0].y");
            assertEquals(3.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, pair + 16), "pair[1].x");
            assertEquals(4.0, ubo.get(ValueLayout.JAVA_DOUBLE_UNALIGNED, pair + 24), "pair[1].y");
        }
    }

    /**
     * The R-218 promotions: {@code isRightHanded} and {@code playerLookVector}
     * are writer-backed now - the block carries the frame state's values (the
     * feeder's main hand and the player's own look vector), with the ruling's
     * defaults (right hand, north-facing look) before any feed.
     */
    @Test
    void r218PromotionsWriteRealValues() {
        ShaderFrameState state = new ShaderFrameState();
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(null, state);
        PackUniformLayout layout = packer.layout();
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
            packer.writeFrame(ubo, new FrameContext(1L, 0, 0.0f), state);
            assertEquals(1, intAt(ubo, layout, "isRightHanded"),
                    "the default main hand is the right hand");
            assertVec3(ubo, layout, "playerLookVector", 0.0f, 0.0f, -1.0f);
            state.isRightHanded = false;
            state.playerLookVector.set(0.25f, -0.5f, 0.75f);
            packer.writeFrame(ubo, new FrameContext(2L, 0, 0.0f), state);
            assertEquals(0, intAt(ubo, layout, "isRightHanded"));
            assertVec3(ubo, layout, "playerLookVector", 0.25f, -0.5f, 0.75f);
        }
    }

    /**
     * The R-218 unsupplied visibility: a harvested member that is neither a
     * builtin, nor a custom, nor declared with an initializer falls to the
     * zero writer AND is retained by name on the packer, in harvest order,
     * so the compile-time report can name it. A member with an initializer
     * is supplied by its constant writer, and a member whose name a builtin
     * already carries is supplied by the registered writer; neither is
     * reported. The reported members keep their zero-writer fields - the
     * report names them, it does not drop them from the layout.
     */
    @Test
    void unsuppliedExtrasAreCollectedByName() {
        List<Std140UniformPacker.ExtraUniform> extras = List.of(
                new Std140UniformPacker.ExtraUniform("dhProjection",
                        PackUniformLayout.UniformType.MAT4, 16, 64),
                new Std140UniformPacker.ExtraUniform("declaredLevel",
                        PackUniformLayout.UniformType.FLOAT, 4, 4, 0, new float[]{192.0f}),
                new Std140UniformPacker.ExtraUniform("worldTime",
                        PackUniformLayout.UniformType.INT, 4, 4),
                new Std140UniformPacker.ExtraUniform("vxProj",
                        PackUniformLayout.UniformType.MAT4, 16, 64));
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(
                null, new ShaderFrameState(), extras);
        assertEquals(List.of("dhProjection", "vxProj"), packer.unsuppliedUniforms());
        assertEquals(2, packer.unsuppliedUniformCount());
        assertTrue(packer.layout().fieldNamed("dhProjection").isPresent());
        assertTrue(packer.layout().fieldNamed("vxProj").isPresent());
        Std140UniformPacker bare = Std140UniformPacker.buildStandard(null, new ShaderFrameState());
        assertEquals(List.of(), bare.unsuppliedUniforms());
        assertEquals(0, bare.unsuppliedUniformCount());
    }

    // bsl: census=78 writer=46 custom=17 refusal=15 initializer=0
    private static final Set<String> BSL_CENSUS = Set.of(
            "aspectRatio",
            "atlasSize",
            "bedrockLevel",
            "blindFactor",
            "blockEntityId",
            "cameraPosition",
            "cameraPositionFract",
            "centerDepthSmooth",
            "cloudHeight",
            "darknessFactor",
            "darknessLightFactor",
            "dhFarPlane",
            "dhNearPlane",
            "dhPreviousProjection",
            "dhProjection",
            "dhProjectionInverse",
            "dhRenderDistance",
            "endFlashIntensity",
            "endFlashPosition",
            "entityColor",
            "entityId",
            "eyeBrightnessSmooth",
            "far",
            "fogColor",
            "frameCounter",
            "frameTime",
            "frameTimeCounter",
            "framemod2",
            "framemod8",
            "gbufferModelView",
            "gbufferModelViewInverse",
            "gbufferPreviousModelView",
            "gbufferPreviousProjection",
            "gbufferProjection",
            "gbufferProjectionInverse",
            "heightLimit",
            "heldBlockLightValue",
            "heldBlockLightValue2",
            "heldItemId",
            "heldItemId2",
            "isBasalt",
            "isCold",
            "isCrimson",
            "isDesert",
            "isEyeInWater",
            "isJungle",
            "isMesa",
            "isMushroom",
            "isRightHanded",
            "isSavanna",
            "isSwamp",
            "isValley",
            "isWarped",
            "moonPhase",
            "near",
            "nightVision",
            "previousCameraPosition",
            "rainStrength",
            "relativeEyePosition",
            "renderStage",
            "screenBrightness",
            "shadowFade",
            "shadowModelView",
            "shadowModelViewInverse",
            "shadowProjection",
            "shadowProjectionInverse",
            "skyColor",
            "sunPosition",
            "timeAngle",
            "timeBrightness",
            "viewHeight",
            "viewWidth",
            "vxProj",
            "vxProjInv",
            "vxProjPrev",
            "vxRenderDistance",
            "wetness",
            "worldTime"
    );
    private static final Map<String, Integer> BSL_WRITER_BACKED = Map.ofEntries(
            Map.entry("aspectRatio", 4),
            Map.entry("atlasSize", 8),
            Map.entry("blockEntityId", 4),
            Map.entry("cameraPosition", 12),
            Map.entry("cameraPositionFract", 12),
            Map.entry("centerDepthSmooth", 4),
            Map.entry("cloudHeight", 4),
            Map.entry("darknessFactor", 4),
            Map.entry("darknessLightFactor", 4),
            Map.entry("entityColor", 16),
            Map.entry("entityId", 4),
            Map.entry("eyeBrightnessSmooth", 8),
            Map.entry("far", 4),
            Map.entry("fogColor", 12),
            Map.entry("frameCounter", 4),
            Map.entry("frameTime", 4),
            Map.entry("frameTimeCounter", 4),
            Map.entry("gbufferModelView", 64),
            Map.entry("gbufferModelViewInverse", 64),
            Map.entry("gbufferPreviousModelView", 64),
            Map.entry("gbufferPreviousProjection", 64),
            Map.entry("gbufferProjection", 64),
            Map.entry("gbufferProjectionInverse", 64),
            Map.entry("heldBlockLightValue", 4),
            Map.entry("heldBlockLightValue2", 4),
            Map.entry("heldItemId", 4),
            Map.entry("heldItemId2", 4),
            Map.entry("isEyeInWater", 4),
            Map.entry("isRightHanded", 4),
            Map.entry("moonPhase", 4),
            Map.entry("near", 4),
            Map.entry("nightVision", 4),
            Map.entry("previousCameraPosition", 12),
            Map.entry("rainStrength", 4),
            Map.entry("renderStage", 4),
            Map.entry("screenBrightness", 4),
            Map.entry("shadowModelView", 64),
            Map.entry("shadowModelViewInverse", 64),
            Map.entry("shadowProjection", 64),
            Map.entry("shadowProjectionInverse", 64),
            Map.entry("skyColor", 12),
            Map.entry("sunPosition", 12),
            Map.entry("viewHeight", 4),
            Map.entry("viewWidth", 4),
            Map.entry("wetness", 4),
            Map.entry("worldTime", 4)
    );
    private static final Set<String> BSL_CUSTOM_DEFINED = Set.of(
            "blindFactor",
            "framemod2",
            "framemod8",
            "isBasalt",
            "isCold",
            "isCrimson",
            "isDesert",
            "isJungle",
            "isMesa",
            "isMushroom",
            "isSavanna",
            "isSwamp",
            "isValley",
            "isWarped",
            "shadowFade",
            "timeAngle",
            "timeBrightness"
    );
    private static final Map<String, String> BSL_NAMED_REFUSALS = Map.ofEntries(
            Map.entry("bedrockLevel",
                    "no source in the frame state; a member of the pack's Voxy uniform set"),
            Map.entry("dhFarPlane",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhNearPlane",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhPreviousProjection",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhProjection",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhProjectionInverse",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhRenderDistance",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("endFlashIntensity",
                    "the host tracks no End-flash state to supply"),
            Map.entry("endFlashPosition",
                    "the host tracks no End-flash state to supply"),
            Map.entry("heightLimit",
                    "declared only by the DH/Voxy terrain program family, which is not compiled without DH/Voxy"),
            Map.entry("relativeEyePosition",
                    "the eye position relative to Voxy's render origin; Voxy is not integrated"),
            Map.entry("vxProj",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxProjInv",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxProjPrev",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxRenderDistance",
                    "Voxy supply; Voxy is not integrated, so no writer exists")
    );
    // BSL declares no value uniform with an initializer anywhere in the pack
    // (deterministic scan of the extracted pack, PACK-UBO-FOLLOWUP-2026-11-30).
    private static final Map<String, InitializerDecl> BSL_INITIALIZER_DEFINED = Map.of();

    // comp: census=95 writer=56 custom=22 refusal=15 initializer=2
    // (lightningBoltPosition moved refusal -> writer-backed with bundle L-H:
    // the feeder now tracks the live bolt, so the host does supply it.
    // isRightHanded (BSL) and playerLookVector (below) moved refusal ->
    // writer-backed with the R-218 ruling: the feeder now supplies the game
    // settings' main hand and the player entity's own look vector.)
    private static final Set<String> COMP_CENSUS = Set.of(
            "aspectRatio",
            "atlasSize",
            "blindness",
            "blockEntityId",
            "cameraPosition",
            "cameraPositionFract",
            "cameraPositionInt",
            "centerDepthSmooth",
            "cloudHeight",
            "currentRenderedItemId",
            "darknessFactor",
            "darknessLightFactor",
            "dhPreviousProjection",
            "dhProjection",
            "dhProjectionInverse",
            "dhRenderDistance",
            "endFlashIntensityM",
            "endFlashPosition",
            "entityColor",
            "entityId",
            "eyeAltitude",
            "eyeBrightness",
            "eyeBrightnessM",
            "eyeBrightnessM2",
            "eyePosition",
            "far",
            "fogColor",
            "frameCounter",
            "frameTime",
            "frameTimeCounter",
            "frameTimeSmooth",
            "framemod2",
            "framemod4",
            "framemod600",
            "framemod8",
            "gbufferModelView",
            "gbufferModelViewInverse",
            "gbufferPreviousModelView",
            "gbufferPreviousProjection",
            "gbufferProjection",
            "gbufferProjectionInverse",
            "heavyFog",
            "heldBlockLightValue",
            "heldBlockLightValue2",
            "heldItemId",
            "heldItemId2",
            "inBasaltDeltas",
            "inCrimsonForest",
            "inDry",
            "inNetherWastes",
            "inPaleGarden",
            "inRainy",
            "inSnowy",
            "inSoulValley",
            "inSulfurCaves",
            "inWarpedForest",
            "isElytraFlying",
            "isEyeInCave",
            "isEyeInWater",
            "is_invisible",
            "lightningBoltPosition",
            "maxBlindnessDarkness",
            "moonPhase",
            "near",
            "nightVision",
            "playerLookVector",
            "playerMood",
            "previousCameraPosition",
            "previousCameraPositionFract",
            "previousCameraPositionInt",
            "rainFactor",
            "rainStrength",
            "relativeEyePosition",
            "renderStage",
            "screenBrightness",
            "shadowModelView",
            "shadowModelViewInverse",
            "shadowProjection",
            "shadowProjectionInverse",
            "skyColor",
            "starter",
            "sunAngle",
            "velocity",
            "viewHeight",
            "viewWidth",
            "vxModelView",
            "vxModelViewInv",
            "vxModelViewPrev",
            "vxProj",
            "vxProjInv",
            "vxProjPrev",
            "vxRenderDistance",
            "wetness",
            "worldDay",
            "worldTime"
    );
    private static final Map<String, Integer> COMP_WRITER_BACKED = Map.ofEntries(
            Map.entry("aspectRatio", 4),
            Map.entry("atlasSize", 8),
            Map.entry("blindness", 4),
            Map.entry("blockEntityId", 4),
            Map.entry("cameraPosition", 12),
            Map.entry("cameraPositionFract", 12),
            Map.entry("cameraPositionInt", 12),
            Map.entry("centerDepthSmooth", 4),
            Map.entry("cloudHeight", 4),
            Map.entry("currentRenderedItemId", 4),
            Map.entry("darknessFactor", 4),
            Map.entry("darknessLightFactor", 4),
            Map.entry("entityColor", 16),
            Map.entry("entityId", 4),
            Map.entry("eyeAltitude", 4),
            Map.entry("eyeBrightness", 8),
            Map.entry("far", 4),
            Map.entry("fogColor", 12),
            Map.entry("frameCounter", 4),
            Map.entry("frameTime", 4),
            Map.entry("frameTimeCounter", 4),
            Map.entry("gbufferModelView", 64),
            Map.entry("gbufferModelViewInverse", 64),
            Map.entry("gbufferPreviousModelView", 64),
            Map.entry("gbufferPreviousProjection", 64),
            Map.entry("gbufferProjection", 64),
            Map.entry("gbufferProjectionInverse", 64),
            Map.entry("heldBlockLightValue", 4),
            Map.entry("heldBlockLightValue2", 4),
            Map.entry("heldItemId", 4),
            Map.entry("heldItemId2", 4),
            Map.entry("isEyeInWater", 4),
            Map.entry("is_invisible", 4),
            Map.entry("lightningBoltPosition", 16),
            Map.entry("moonPhase", 4),
            Map.entry("near", 4),
            Map.entry("nightVision", 4),
            Map.entry("playerLookVector", 12),
            Map.entry("playerMood", 4),
            Map.entry("previousCameraPosition", 12),
            Map.entry("previousCameraPositionFract", 12),
            Map.entry("previousCameraPositionInt", 12),
            Map.entry("rainStrength", 4),
            Map.entry("renderStage", 4),
            Map.entry("screenBrightness", 4),
            Map.entry("shadowModelView", 64),
            Map.entry("shadowModelViewInverse", 64),
            Map.entry("shadowProjection", 64),
            Map.entry("shadowProjectionInverse", 64),
            Map.entry("skyColor", 12),
            Map.entry("sunAngle", 4),
            Map.entry("viewHeight", 4),
            Map.entry("viewWidth", 4),
            Map.entry("wetness", 4),
            Map.entry("worldDay", 4),
            Map.entry("worldTime", 4)
    );
    private static final Set<String> COMP_CUSTOM_DEFINED = Set.of(
            "endFlashIntensityM",
            "eyeBrightnessM",
            "eyeBrightnessM2",
            "frameTimeSmooth",
            "framemod2",
            "framemod4",
            "framemod600",
            "framemod8",
            "inBasaltDeltas",
            "inCrimsonForest",
            "inDry",
            "inNetherWastes",
            "inPaleGarden",
            "inRainy",
            "inSnowy",
            "inSoulValley",
            "inSulfurCaves",
            "inWarpedForest",
            "isEyeInCave",
            "maxBlindnessDarkness",
            "rainFactor",
            "starter"
    );
    private static final Map<String, String> COMP_NAMED_REFUSALS = Map.ofEntries(
            Map.entry("dhPreviousProjection",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhProjection",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhProjectionInverse",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("dhRenderDistance",
                    "Distant Horizons supply; DH is not integrated, so no writer exists"),
            Map.entry("endFlashPosition",
                    "the host tracks no End-flash state to supply"),
            Map.entry("eyePosition",
                    "declared in the pack's central uniform file but never read by any program; the frame state carries no separate eye position"),
            Map.entry("relativeEyePosition",
                    "the eye position relative to Voxy's render origin; Voxy is not integrated"),
            Map.entry("velocity",
                    "declared in the pack's custom-uniform block but defined nowhere in the pack and never read as a uniform (the TAA reads of the name are locals)"),
            Map.entry("vxModelView",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxModelViewInv",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxModelViewPrev",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxProj",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxProjInv",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxProjPrev",
                    "Voxy supply; Voxy is not integrated, so no writer exists"),
            Map.entry("vxRenderDistance",
                    "Voxy supply; Voxy is not integrated, so no writer exists")
    );
    // Every initializer Complementary declares that still arrives through
    // the harvest, from the same deterministic scan (both live in its
    // central lib/uniforms.glsl; BSL declares none). cloudHeight used to
    // sit here with its declared 192.0; it is writer-backed now - the fed
    // dimension value wins over the declaration's initializer, as a host
    // write does in GL - so it classifies with the writer-backed set.
    // A bool's value is the evaluated 1.0 / 0.0 the lowering reports.
    private static final Map<String, InitializerDecl> COMP_INITIALIZER_DEFINED = Map.of(
            "heavyFog", new InitializerDecl("bool", new float[]{0.0f}),
            "isElytraFlying", new InitializerDecl("bool", new float[]{0.0f}));
}
