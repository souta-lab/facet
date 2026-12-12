package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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
 * The BH22-2 contract: a pack's declared shadow sampling
 * ({@code shadowtex*Nearest} / {@code shadowcolor*Nearest}) is parsed into
 * {@code PackShadowDirectives.SamplingSettings} and must reach the sampler the
 * executor binds for the target. Before this fix the settings' {@code nearest}
 * flag had no consumer at all and {@code PackFrameExecutor} hardcoded linear
 * filtering for every render-target binding, so a pack declaring nearest
 * sampling silently got interpolated depth across shadow-map discontinuities.
 * The wiring follows the mipmap shape: directives -&gt; plan spec
 * ({@code RenderTargetSpec.nearestFilter}) -&gt; executor sampler choice.
 * Structural seat (per AGENTS.md): the executor sampler-choice pin stays a
 * source-shape assertion because the executor needs a device; the directive
 * parsing and plan specs are executed through real pack compiles.
 */
class PackShadowSamplingContractTest {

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

    private static final String TERRAIN_FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            varying vec4 tint;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord) * tint;
            }
            """;

    /**
     * The gbuffers terrain program of these packs: it samples shadowtex1, as
     * every real shadow pack's gbuffers programs do - an unsampled snapshot
     * target leaves the plan entirely (P0-2), and these contracts pin the
     * sampling directives on the specs of targets that exist.
     */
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

    /** A shadow fragment source carrying the given const directives ahead of the body. */
    private static String shadowFsh(String constDirectives) {
        return "#version 120\n" + constDirectives + """
                uniform sampler2D gtexture;
                varying vec2 texcoord;
                varying vec4 tint;
                void main() {
                    gl_FragData[0] = texture2D(gtexture, texcoord) * tint;
                }
                """;
    }

    private static Path writePack(Path tempDir, String shadowFsh) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shaders.properties"), "", StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), shadowFsh, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), GBUFFERS_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), POST_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), POST_FSH, StandardCharsets.UTF_8);
        return shaders;
    }

    private static PackExecutionPlan.RenderTargetSpec target(
            CompiledShaderPack compiled, String name) {
        return compiled.executionPlan().targetNamed(name).orElseThrow(
                () -> new AssertionError("plan has no target " + name));
    }

    @Test
    void declaredNearestSamplingReachesTheShadowTargetSpecs(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowtex0Nearest = true;
                const bool shadowcolor0Nearest = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(target(compiled, "shadowtex0").nearestFilter(),
                    "shadowtex0Nearest=true must mark the shadowtex0 spec nearest");
            assertFalse(target(compiled, "shadowtex1").nearestFilter(),
                    "shadowtex1 has no Nearest directive and stays linear");
            assertTrue(target(compiled, "shadowcolor0").nearestFilter(),
                    "shadowcolor0Nearest=true must mark the shadowcolor0 spec nearest");
            assertFalse(target(compiled, "shadowcolor1").nearestFilter(),
                    "shadowcolor1 has no Nearest directive and stays linear");
        }
    }

    @Test
    void legacyShadowtexNearestAliasMarksTheFirstDepthTarget(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowtexNearest = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(target(compiled, "shadowtex0").nearestFilter(),
                    "the legacy shadowtexNearest alias is an alias for shadowtex0Nearest");
            assertFalse(target(compiled, "shadowtex1").nearestFilter());
        }
    }

    @Test
    void noSamplingDirectiveKeepsLinearFilteringOnEveryTarget(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh(""));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            for (PackExecutionPlan.RenderTargetSpec spec : compiled.executionPlan().renderTargets()) {
                assertFalse(spec.nearestFilter(),
                        "no directive declared: " + spec.name() + " must keep the default linear filtering");
                assertTrue(spec.hardwareFiltering(),
                        "no hardware filtering directive declared: " + spec.name()
                                + " must keep the filtered default form");
            }
        }
    }

    @Test
    void declaredHardwareFilteringFalseReachesBothShadowTargetSpecs(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowHardwareFiltering = false;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(target(compiled, "shadowtex0").hardwareFiltering(),
                    "shadowHardwareFiltering=false must mark the shadowtex0 spec non-filtered");
            assertFalse(target(compiled, "shadowtex1").hardwareFiltering(),
                    "the base directive applies to every depth sampler");
            assertFalse(target(compiled, "shadowtex0").nearestFilter(),
                    "hardware filtering is not the Nearest word: the plan flag stays off");
            assertTrue(target(compiled, "shadowcolor0").hardwareFiltering(),
                    "shadowcolor targets are not depth samplers and never carry the form");
        }
    }

    @Test
    void declaredHardwareFilteringTrueKeepsTheFilteredForm(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowHardwareFiltering = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(target(compiled, "shadowtex0").hardwareFiltering(),
                    "shadowHardwareFiltering=true (both yardstick packs' declaration) keeps the filtered form");
            assertTrue(target(compiled, "shadowtex1").hardwareFiltering());
        }
    }

    @Test
    void perSamplerHardwareFilteringOverrideHitsOnlyItsTarget(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowHardwareFiltering = true;
                const bool shadowHardwareFiltering1 = false;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(target(compiled, "shadowtex0").hardwareFiltering(),
                    "the base directive's true stands for shadowtex0");
            assertFalse(target(compiled, "shadowtex1").hardwareFiltering(),
                    "the per-sampler override disables filtering for shadowtex1 only");
        }
    }

    @Test
    void nearestAndHardwareFilteringAreIndependentSettings(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowtex0Nearest = true;
                const bool shadowHardwareFiltering = false;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan.RenderTargetSpec tex0 = target(compiled, "shadowtex0");
            assertTrue(tex0.nearestFilter(), "the Nearest word still lands on its own flag");
            assertFalse(tex0.hardwareFiltering(), "the hardware filtering word lands beside it");
            PackExecutionPlan.RenderTargetSpec tex1 = target(compiled, "shadowtex1");
            assertFalse(tex1.nearestFilter());
            assertFalse(tex1.hardwareFiltering(),
                    "the base hardware filtering directive reaches shadowtex1 as well");
        }
    }

    @Test
    void mipmapDirectiveIsUnchangedAndIndependentOfNearest(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowtex0Mipmap = true;
                const bool shadowtex1Mipmap = true;
                const bool shadowtex1Nearest = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            PackExecutionPlan.RenderTargetSpec tex0 = target(compiled, "shadowtex0");
            assertTrue(tex0.mipmapEnabled(), "shadowtex0Mipmap still builds the mip chain");
            assertFalse(tex0.nearestFilter(), "a mipmap directive alone does not switch filtering");
            PackExecutionPlan.RenderTargetSpec tex1 = target(compiled, "shadowtex1");
            assertTrue(tex1.mipmapEnabled(), "shadowtex1Mipmap still builds the mip chain");
            assertTrue(tex1.nearestFilter(), "nearest and mipmap are independent settings");
        }
    }

    /**
     * Source-shape pin (house style for executor seats): the attachments seat
     * resolves its sampler through the per-target filtering, not a hardcoded
     * pair. The executor needs a device, so the seat's shape is pinned here
     * while the plan side above is pinned behaviourally.
     */
    @Test
    void executorResolvesAttachmentFilteringFromTheTargetSpec() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("targetNamed(name)"),
                "the attachments seat must resolve the target's spec from the plan");
        assertTrue(executor.contains("RenderTargetSpec::nearestFilter"),
                "the filtering resolution must read the plan spec's nearestFilter");
        assertTrue(executor.contains(
                        "!nearest && !PackCustomImages.isIntegerFormat(attachments.formatOf(name))"),
                "the attachments seat must sample with the target's declared filtering,"
                        + " forced to NEAREST for integer formats (shadow hunt C4-07)");
        assertTrue(executor.contains("!spec.hardwareFiltering()"),
                "the attachments seat must fold a declared shadowHardwareFiltering=false"
                        + " into the comparison sampler's nearest form");
        assertTrue(executor.contains("RenderTargetSpec.Kind.SHADOW_MAP"),
                "the hardware filtering fold applies to shadow map targets only");
        assertTrue(executor.contains("shadowSampler && !nearest"),
                "the fold is gated on the comparison (shadow sampler) binding form,"
                        + " and the Nearest word keeps precedence");
    }

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    // ---- Execution strengthening (#451): alias spellings and per-target isolation.

    @Test
    void minMagNearestAliasesMarkTheirTargets(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadow1MinMagNearest = true;
                const bool shadowColor0MinMagNearest = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(target(compiled, "shadowtex0").nearestFilter());
            assertTrue(target(compiled, "shadowtex1").nearestFilter(),
                    "shadow1MinMagNearest is shadowtex1's nearest alias");
            assertTrue(target(compiled, "shadowcolor0").nearestFilter(),
                    "shadowColor0MinMagNearest is shadowcolor0's nearest alias");
            assertFalse(target(compiled, "shadowcolor1").nearestFilter());
        }
    }

    @Test
    void camelCaseShadowColorNearestMarksItsTarget(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowColor1Nearest = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertTrue(target(compiled, "shadowcolor1").nearestFilter());
            assertFalse(target(compiled, "shadowcolor0").nearestFilter());
            assertFalse(target(compiled, "shadowtex0").nearestFilter());
            assertFalse(target(compiled, "shadowtex1").nearestFilter());
        }
    }

    @Test
    void explicitFalseNearestKeepsLinearAndDoesNotLeak(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowtex0Nearest = false;
                const bool shadowtex1Nearest = true;
                const bool shadowcolor0Nearest = false;
                const bool shadowcolor1Nearest = true;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(target(compiled, "shadowtex0").nearestFilter());
            assertTrue(target(compiled, "shadowtex1").nearestFilter());
            assertFalse(target(compiled, "shadowcolor0").nearestFilter());
            assertTrue(target(compiled, "shadowcolor1").nearestFilter());
        }
    }

    @Test
    void hardwareFilteringOverrideZeroHitsOnlyShadowtex0(@TempDir Path tempDir) throws IOException {
        Path shaders = writePack(tempDir, shadowFsh("""
                const bool shadowHardwareFiltering0 = false;
                """));
        FacetPackCompiler compiler = new FacetPackCompiler();
        try (CompiledShaderPack compiled = compiler.compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13)) {
            assertFalse(target(compiled, "shadowtex0").hardwareFiltering());
            assertTrue(target(compiled, "shadowtex1").hardwareFiltering(),
                    "a per-sampler override without a base directive leaves the other sampler filtered");
        }
    }
}
