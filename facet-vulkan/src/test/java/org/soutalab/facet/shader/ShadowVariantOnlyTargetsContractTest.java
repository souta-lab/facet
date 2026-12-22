package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A pack shipping only a shadow variant program ({@code shadow_solid} or
 * {@code shadow_cutout}, no {@code shadow} / {@code shadowwater}) still
 * compiles its shadow terrain kinds and plans a shadow pass, but the
 * render-target creation gate recognised only {@code shadow} and
 * {@code shadowWater}, so no {@code shadowtex} / {@code shadowcolor}
 * targets were built for the pass to write or for gbuffers programs to
 * sample.
 */
class ShadowVariantOnlyTargetsContractTest {

    private static final String TERRAIN_VSH = """
            #version 120
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                tint = gl_Color;
                gl_Position = ftransform();
            }
            """;

    private static final String SHADOW_FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord) * tint;
            }
            """;

    private static final String GBUFFERS_FSH = """
            #version 120
            uniform sampler2D gtexture;
            uniform sampler2D shadowtex1;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord) * tint
                        + texture2D(shadowtex1, texcoord) * 0.0;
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

    private static Path writePack(Path tempDir, String shadowProgram) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shaders.properties"), "", StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve(shadowProgram + ".vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve(shadowProgram + ".fsh"), SHADOW_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), GBUFFERS_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    private static void assertShadowTargetsExist(Path tempDir, String shadowProgram) throws IOException {
        Path shaders = writePack(tempDir, shadowProgram);
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(compiled.executionPlan().targetNamed("shadowtex0").isPresent(),
                    shadowProgram + "-only pack must build the shadowtex0 target");
            assertTrue(compiled.executionPlan().targetNamed("shadowtex1").isPresent(),
                    shadowProgram + "-only pack must build the shadowtex1 target");
            assertTrue(compiled.executionPlan().targetNamed("shadowcolor0").isPresent(),
                    shadowProgram + "-only pack must build the shadowcolor0 target");
        }
    }

    @Test
    void shadowSolidOnlyPackBuildsShadowTargets(@TempDir Path tempDir) throws IOException {
        assertShadowTargetsExist(tempDir, "shadow_solid");
    }

    @Test
    void shadowCutoutOnlyPackBuildsShadowTargets(@TempDir Path tempDir) throws IOException {
        assertShadowTargetsExist(tempDir, "shadow_cutout");
    }
}
