package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.shader.AttachmentBlendSpec;
import org.soutalab.facet.core.shader.BlendFactor;
import org.soutalab.facet.core.shader.BlendOp;
import org.soutalab.facet.core.shader.DepthCompareOp;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.NonTerrainProgramCatalog;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The canonical-state contract (EST-02, 2026-12-01): a program whose draws the
 * game itself renders under a fixed vanilla GL state carries that state as a
 * built-in default on its {@code ProgramId}, and the compiler resolves it into
 * the program's spec when the pack declares nothing of its own - in the GL
 * engines the state flows through from the game, here nothing flows, so the
 * declared defaults are the only seat it can land in. The pins:
 *
 * <ul>
 *   <li>the armor glint resolves to vanilla {@code LayerArmorBase.renderGlint}'s
 *       state - blendFuncSeparate(SRC_COLOR, ONE, ONE, ZERO), depthFunc EQUAL
 *       (514), depth writes masked off - instead of the opaque / depth-writing /
 *       LESS form every undeclared program used to get, under which the glint
 *       (drawn at the armor's own depth) failed its depth test almost
 *       everywhere and stayed nearly invisible;</li>
 *   <li>the spider eyes' long-declared built-in defaults (additive blend, alpha
 *       floor 0.0001) are live through the same wiring - before it, the
 *       {@code ProgramId} default seats had no consumer at all and the data
 *       was dead;</li>
 *   <li>every other non-terrain program resolves {@link DepthCompareOp#LESS} -
 *       the value the pipeline factory hardcoded before the comparison became
 *       spec-carried, so no pre-existing program changes behaviour. Terrain
 *       programs are the one further exception: axis and general alike carry
 *       {@link DepthCompareOp#LESS_OR_EQUAL} explicitly, the vanilla terrain
 *       state (GL_LEQUAL 515, set by Minecraft at startup;
 *       NEON-R363-DUAL-SPRITE-2026-12-02 ruling, R-363);</li>
 *   <li>a pack declaration still wins over the built-in default.</li>
 * </ul>
 */
class PackCanonicalStateContractTest {

    private static final String COMMON_GLSL = """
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

    private static final String TEXTURED_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    private static final String TEXTURED_FSH = """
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

    /** A minimal pack: terrain (plus its shadow form), textured, the glint as
     * its own program, final. Every other non-terrain id whose fallback chain
     * reaches textured (the spider eyes among them) resolves from it. */
    private static Path writePack(Path tempDir, String properties) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        if (properties != null) {
            Files.writeString(shaders.resolve("shaders.properties"), properties, StandardCharsets.UTF_8);
        }
        Files.writeString(shaders.resolve("common.glsl"), COMMON_GLSL, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), TERRAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_textured.vsh"), TEXTURED_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_textured.fsh"), TEXTURED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_armor_glint.vsh"), TEXTURED_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_armor_glint.fsh"), TEXTURED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    private static CompiledShaderPack compile(Path shaders) throws IOException {
        return new FacetPackCompiler().compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13);
    }

    @Test
    void armorGlintResolvesToItsCanonicalVanillaState(@TempDir Path tempDir) throws IOException {
        try (CompiledShaderPack pack = compile(writePack(tempDir, null))) {
            NonTerrainProgramCatalog.ProgramSpec glint = pack.nonTerrainPrograms()
                    .program("gbuffers_armor_glint").orElseThrow(
                            () -> new AssertionError("the pack's glint program must compile"));

            AttachmentBlendSpec blend = glint.blendSpec().forAttachment(0);
            assertTrue(blend.blendEnabled(), "the glint blends");
            assertEquals(BlendFactor.SRC_COLOR, blend.srcColorFactor());
            assertEquals(BlendFactor.ONE, blend.dstColorFactor());
            assertEquals(BlendOp.ADD, blend.colorOp());
            assertEquals(BlendFactor.ONE, blend.srcAlphaFactor());
            assertEquals(BlendFactor.ZERO, blend.dstAlphaFactor());
            assertEquals(BlendOp.ADD, blend.alphaOp());
            assertEquals(AttachmentBlendSpec.WRITE_RGBA, blend.colorWriteMask());

            assertEquals(DepthCompareOp.EQUAL, glint.depthCompareOp(),
                    "vanilla draws the glint with depthFunc(514) - GL_EQUAL");
            assertFalse(glint.depthWrite(),
                    "vanilla draws the glint with depthMask(false)");
            assertEquals(0.0f, glint.alphaDiscardThreshold(), 1e-6f,
                    "the glint carries no alpha test");
        }
    }

    @Test
    void spiderEyesBuiltInDefaultsAreLive(@TempDir Path tempDir) throws IOException {
        try (CompiledShaderPack pack = compile(writePack(tempDir, null))) {
            NonTerrainProgramCatalog.ProgramSpec eyes = pack.nonTerrainPrograms()
                    .program("gbuffers_spidereyes").orElseThrow(
                            () -> new AssertionError("the spider eyes resolve through the textured fallback"));

            AttachmentBlendSpec blend = eyes.blendSpec().forAttachment(0);
            assertTrue(blend.blendEnabled(), "the spider eyes blend additively");
            assertEquals(BlendFactor.SRC_ALPHA, blend.srcColorFactor());
            assertEquals(BlendFactor.ONE, blend.dstColorFactor());
            assertEquals(BlendFactor.ZERO, blend.srcAlphaFactor());
            assertEquals(BlendFactor.ONE, blend.dstAlphaFactor());
            assertEquals(0.0001f, eyes.alphaDiscardThreshold(), 1e-6f,
                    "the declared alpha floor is the spec's threshold");
            assertEquals(DepthCompareOp.LESS, eyes.depthCompareOp(),
                    "the spider eyes declare no depth comparison of their own");
            assertTrue(eyes.depthWrite(), "the spider eyes keep the opaque depth rule");
        }
    }

    @Test
    void everyOtherProgramDefaultsToLessDepthCompare(@TempDir Path tempDir) throws IOException {
        try (CompiledShaderPack pack = compile(writePack(tempDir, null))) {
            for (Map.Entry<String, NonTerrainProgramCatalog.ProgramSpec> entry
                    : pack.nonTerrainPrograms().allPrograms().entrySet()) {
                DepthCompareOp expected = "gbuffers_armor_glint".equals(entry.getKey())
                        ? DepthCompareOp.EQUAL : DepthCompareOp.LESS;
                assertEquals(expected, entry.getValue().depthCompareOp(),
                        entry.getKey() + " resolves the default depth comparison");
            }
            for (TerrainPassKind kind : TerrainPassKind.values()) {
                TerrainStageProgram axis = pack.terrainPrograms().programFor(kind).orElseThrow();
                TerrainStageProgram general = pack.terrainPrograms().generalProgramFor(kind).orElseThrow();
                assertEquals(DepthCompareOp.LESS_OR_EQUAL, axis.depthCompareOp(),
                        kind + " axis program carries LESS_OR_EQUAL, the vanilla terrain compare");
                assertEquals(DepthCompareOp.LESS_OR_EQUAL, general.depthCompareOp(),
                        kind + " general program carries LESS_OR_EQUAL, the vanilla terrain compare");
            }
        }
    }

    @Test
    void aPackBlendDeclarationOverridesTheGlintBuiltIn(@TempDir Path tempDir) throws IOException {
        try (CompiledShaderPack pack = compile(writePack(tempDir,
                "blend.gbuffers_armor_glint = off\n"))) {
            NonTerrainProgramCatalog.ProgramSpec glint = pack.nonTerrainPrograms()
                    .program("gbuffers_armor_glint").orElseThrow();

            assertFalse(glint.blendSpec().forAttachment(0).blendEnabled(),
                    "the pack's own blend declaration wins over the built-in default");
            assertEquals(DepthCompareOp.EQUAL, glint.depthCompareOp(),
                    "packs have no depth-comparison declaration form; the built-in stands");
            assertFalse(glint.depthWrite(),
                    "the depth-write rule is the renderer's, not the blend declaration's");
        }
    }
}
