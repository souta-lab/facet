package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.NamedDescriptorBinding;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.model.TextureType;
import org.soutalab.facet.shader.model.Tri;
import org.soutalab.facet.shader.shaderpack.ShaderProperties;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.texture.TextureStage;

import com.google.common.collect.ImmutableList;

/**
 * The T0-5 contract (diagnosis section T0-5, plan section 8.2 item 7): every texture
 * spelling a pack uses must resolve to a real supply at bind time - the atlas under
 * its canonical name, legacy target aliases folded to colortexN, stage custom
 * textures patched to their generated names, shadow comparison chosen by GLSL
 * declaration type, the noise field generated deterministically, and the
 * environment's outside-plan resolution answering atlas and lightmap by name.
 * <p>
 * Issue #451 conversion: noise-field shape at other sizes and name-resolution
 * refusals are executed below; the remaining pins are structural - supply
 * chain wiring inside device-bound seats is code shape, per AGENTS.md.
 */
class PackTextureResolutionContractTest {

    private static final String TERRAIN_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    /** The atlas declared under its raw spelling, as BSL's gbuffers programs do. */
    private static final String TERRAIN_FSH_TEXTURE_SPELLING = """
            #version 120
            uniform sampler2D texture;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(texture, texcoord);
            }
            """;

    private static final String PLAIN_FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(gtexture, texcoord);
            }
            """;

    private static final String COMPOSITE_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform sampler2D colortex7;
            uniform sampler2D gaux1;
            uniform sampler2DShadow shadowtex0;
            uniform sampler2D shadowcolor0;
            uniform sampler2D shadowtex1;
            uniform float centerDepthSmooth;
            varying vec2 texcoord;
            void main() {
                vec4 c = texture2D(colortex0, texcoord);
                c += texture2D(colortex7, texcoord);
                c += texture2D(gaux1, texcoord);
                c += texture2D(shadowcolor0, texcoord);
                c += texture2D(shadowtex1, texcoord);
                c += shadow2D(shadowtex0, vec3(texcoord, 1.0));
                gl_FragData[0] = c + vec4(centerDepthSmooth);
            }
            """;

    private static final String DEFERRED_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform sampler2D colortex3;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord)
                        + texture2D(colortex3, texcoord);
            }
            """;

    private CompiledShaderPack compileSyntheticPack(Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders.resolve("tex"));
        BufferedImage dirt = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        ImageIO.write(dirt, "png", shaders.resolve("tex/dirt.png").toFile());
        Files.writeString(shaders.resolve("shaders.properties"), """
                texture.composite.colortex7=tex/dirt.png
                texture.deferred.colortex3=tex/dirt.png
                """, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), PLAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH,
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"),
                TERRAIN_FSH_TEXTURE_SPELLING, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.vsh"), TERRAIN_VSH,
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_water.fsh"), PLAIN_FSH,
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("prepare.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("prepare.fsh"), PLAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("deferred.fsh"), DEFERRED_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), COMPOSITE_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), PLAIN_FSH, StandardCharsets.UTF_8);
        return new FacetPackCompiler().compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13);
    }

    private static List<NamedDescriptorBinding> bindingsOf(
            CompiledShaderPack pack, String program) {
        List<NamedDescriptorBinding> bindings = pack.namedBindings().get(program);
        assertNotNull(bindings, "named bindings for " + program);
        return bindings;
    }

    private static Optional<NamedDescriptorBinding> byName(
            List<NamedDescriptorBinding> bindings, String name) {
        return bindings.stream().filter(b -> b.name().equals(name)).findFirst();
    }

    @Test
    void atlasSpellingFoldsToCanonicalTex(@TempDir Path tempDir) throws IOException {
        try (CompiledShaderPack pack = compileSyntheticPack(tempDir)) {
            List<NamedDescriptorBinding> terrain = bindingsOf(pack, "terrain:MAIN_SOLID");
            assertTrue(byName(terrain, "tex").isPresent(),
                    "the atlas declared as 'texture' folds to the canonical 'tex': " + terrain);
            for (List<NamedDescriptorBinding> bindings : pack.namedBindings().values()) {
                for (NamedDescriptorBinding binding : bindings) {
                    assertFalse(binding.name().equals("texture")
                                    || binding.name().equals("gtexture")
                                    || binding.name().equals("iris_texture_var"),
                            "no program keeps a dead atlas spelling: " + binding);
                }
            }
        }
    }

    @Test
    void legacyAliasesFoldAndShadowFollowsDeclarationType(@TempDir Path tempDir)
            throws IOException {
        try (CompiledShaderPack pack = compileSyntheticPack(tempDir)) {
            List<NamedDescriptorBinding> composite = bindingsOf(pack, "composite");
            assertTrue(byName(composite, "colortex4").isPresent(),
                    "gaux1 folds to colortex4: " + composite);
            assertTrue(byName(composite, "gaux1").isEmpty(),
                    "the legacy spelling itself is gone: " + composite);
            assertTrue(byName(composite, "iris_centerDepthSmooth").isEmpty(),
                    "P1-3 reads centerDepthSmooth directly from the std140 UBO, not a sampler: "
                            + composite);

            assertTrue(byName(composite, "shadowtex0").orElseThrow().shadowSampler(),
                    "sampler2DShadow is a shadow sampler");
            assertFalse(byName(composite, "shadowcolor0").orElseThrow().shadowSampler(),
                    "shadowcolor0 is a colour image despite the shadow prefix");
            assertFalse(byName(composite, "shadowtex1").orElseThrow().shadowSampler(),
                    "shadowtex1 declared sampler2D is not a shadow sampler despite the name");
        }
    }

    @Test
    void stageCustomTexturesArePatchedToGeneratedNames(@TempDir Path tempDir)
            throws IOException {
        try (CompiledShaderPack pack = compileSyntheticPack(tempDir)) {
            List<NamedDescriptorBinding> composite = bindingsOf(pack, "composite");
            assertTrue(composite.stream().anyMatch(b -> b.name().startsWith("customtex")),
                    "texture.composite.colortex7 renames the sampler to its custom texture: "
                            + composite);
            assertTrue(byName(composite, "colortex7").isEmpty(),
                    "the attachment name no longer shadows the custom texture: " + composite);

            List<NamedDescriptorBinding> deferred = bindingsOf(pack, "deferred");
            assertTrue(deferred.stream().anyMatch(b -> b.name().startsWith("customtex")),
                    "texture.deferred.colortex3 reaches the deferred programs: " + deferred);
            assertTrue(byName(deferred, "colortex3").isEmpty(),
                    "the deferred sampler is renamed too: " + deferred);
        }
    }

    @Test
    void pngDirectivesRegisterPatchingUnderGeneratedNames(@TempDir Path tempDir)
            throws IOException {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        ShaderProperties properties = new ShaderProperties("""
                texture.composite.colortex7=tex/dirt.png
                texture.gbuffers.gaux4=tex/dirt.png
                """, new ShaderPackOptions(graph, Map.of()), List.of(), () -> false);

        String compositeName = properties.getCustomTexturePatching().get(
                new Tri<>("colortex7", TextureType.TEXTURE_2D, TextureStage.COMPOSITE_AND_FINAL));
        assertNotNull(compositeName, "the composite PNG directive registers a patching entry");
        assertTrue(compositeName.startsWith("customtex"));
        assertTrue(properties.getCustomTextures()
                        .get(TextureStage.COMPOSITE_AND_FINAL).containsKey(compositeName),
                "the definition is stored under the generated name");
        assertFalse(properties.getCustomTextures()
                        .get(TextureStage.COMPOSITE_AND_FINAL).containsKey("colortex7"),
                "never under the sampler's own (attachment-shadowing) name");

        String gbuffersName = properties.getCustomTexturePatching().get(
                new Tri<>("gaux4", TextureType.TEXTURE_2D, TextureStage.GBUFFERS_AND_SHADOW));
        assertNotNull(gbuffersName, "the gbuffers PNG directive registers a patching entry");
        assertTrue(properties.getCustomTextures()
                        .get(TextureStage.GBUFFERS_AND_SHADOW).containsKey(gbuffersName));
    }

    @Test
    void proceduralNoiseIsDeterministicAndNotConstant() {
        byte[] first = PackTextures.proceduralNoiseRgba(PackTextures.NOISE_SIZE);
        byte[] second = PackTextures.proceduralNoiseRgba(PackTextures.NOISE_SIZE);
        assertEquals(PackTextures.NOISE_SIZE * PackTextures.NOISE_SIZE * 4, first.length);
        assertTrue(java.util.Arrays.equals(first, second),
                "the generated field is identical on every call");
        boolean[] seen = new boolean[256];
        for (byte b : first) {
            seen[b & 0xFF] = true;
        }
        int distinct = 0;
        for (boolean s : seen) {
            distinct += s ? 1 : 0;
        }
        assertTrue(distinct > 200,
                "the field is real noise, not a constant: " + distinct + " distinct values");
    }

    @Test
    void environmentResolvesAtlasAndLightmapByName() {
        PackFrameEnvironment.ResolvedTexture atlas =
                new PackFrameEnvironment.ResolvedTexture(11L, 12L);
        PackFrameEnvironment.ResolvedTexture lightmap =
                new PackFrameEnvironment.ResolvedTexture(21L, 22L);
        for (String spelling : List.of("tex", "texture", "gtexture", "iris_texture_var")) {
            assertEquals(Optional.of(atlas),
                    PackFrameEnvironment.resolveOutsidePlan(spelling, atlas, lightmap),
                    spelling + " resolves to the atlas");
        }
        assertEquals(Optional.of(lightmap),
                PackFrameEnvironment.resolveOutsidePlan("lightmap", atlas, lightmap));
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("colortex0", atlas, lightmap),
                "plan targets are not the environment's business");
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("noisetex", atlas, lightmap),
                "noise is the executor's own registration, not the environment's");
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("tex", null, lightmap),
                "a missing mirror stays unresolved instead of inventing a texture");
    }

    @Test
    void environmentResolvesPbrCompanionsByName() {
        PackFrameEnvironment.ResolvedTexture atlas =
                new PackFrameEnvironment.ResolvedTexture(11L, 12L);
        PackFrameEnvironment.ResolvedTexture lightmap =
                new PackFrameEnvironment.ResolvedTexture(21L, 22L);
        PackFrameEnvironment.ResolvedTexture normals =
                new PackFrameEnvironment.ResolvedTexture(31L, 32L);
        PackFrameEnvironment.ResolvedTexture specular =
                new PackFrameEnvironment.ResolvedTexture(41L, 42L);
        // With the supply, the two PBR names resolve to the atlas's companions.
        assertEquals(Optional.of(normals),
                PackFrameEnvironment.resolveOutsidePlan("normals", atlas, lightmap, normals, specular));
        assertEquals(Optional.of(specular),
                PackFrameEnvironment.resolveOutsidePlan("specular", atlas, lightmap, normals, specular));
        // The atlas and lightmap answers are untouched by the companions' presence.
        assertEquals(Optional.of(atlas),
                PackFrameEnvironment.resolveOutsidePlan("tex", atlas, lightmap, normals, specular));
        assertEquals(Optional.of(lightmap),
                PackFrameEnvironment.resolveOutsidePlan("lightmap", atlas, lightmap, normals, specular));
        // Without the supply the seats stay empty - the executor's constant defaults
        // answer the names, exactly as they did before the supply existed.
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("normals", atlas, lightmap, null, null));
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("normals", atlas, lightmap, null, specular),
                "one kind's supply does not invent the other's");
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("specular", atlas, lightmap, normals, null),
                "one kind's supply does not invent the other's");
        assertEquals(Optional.empty(),
                PackFrameEnvironment.resolveOutsidePlan("normals", atlas, lightmap),
                "the three-argument form never answers the PBR names");
    }

    @Test
    void pbrCompanionSupplyChainSeatsStayWired() throws IOException {
        // The stitch composes and offers; the backend uploads at the atlas mirror's
        // establishment seat; the feeder hands the companions to the environment.
        String mixin = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java");
        assertTrue(mixin.contains("facet$composePbrCompanions"),
                "the stitch-return composition hook exists");
        assertTrue(mixin.contains("getTextureMapBlocks()"),
                "composition is confined to the block atlas");
        String readSide = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java");
        assertTrue(readSide.contains("refreshAtlasPbrCompanions(atlasId, image)"),
                "the companions upload at the atlas establishment seat");
        assertTrue(readSide.contains("offer.atlasTextureId() == atlasId"),
                "the offer is paired to the atlas it was composed for");
        String feeder = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java");
        assertTrue(feeder.contains("facet$packAtlasNormalsTexture()")
                        && feeder.contains("facet$packAtlasSpecularTexture()"),
                "the feeder captures both companions from the backend");
    }

    /** The repo-root-relative read the other source-pinning contract tests use. */
    private static String readRepoFile(String relative) throws IOException {
        Path path = Path.of(relative);
        for (int i = 0; i < 6 && !Files.exists(path); i++) {
            path = Path.of("..").resolve(path);
        }
        if (!Files.exists(path)) {
            throw new IOException("repo file not found from the working directory: " + relative);
        }
        return Files.readString(path);
    }

    @Test
    void executorAndTransformerSeatsStayWired() throws IOException {
        String executor = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertFalse(executor.contains("name.startsWith(\"shadow\")"),
                "comparison selection must not come from the name prefix (T0-5f)");
        assertTrue(executor.contains("shadowByBinding"),
                "the executor carries the declaration-type shadow flags");
        assertFalse(executor.contains("iris_centerDepthSmooth"),
                "P1-3 reads centerDepthSmooth from the std140 UBO without a 1x1 sampler");
        assertTrue(executor.contains("loadNoise"),
                "the executor registers the noise texture (T0-5c)");
        assertTrue(executor.contains("setCenterDepthSmooth"),
                "the executor feeds the centre-depth value per frame");

        String transformer = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/shader/transform/ShaderTransformer.java");
        assertTrue(transformer.contains("SamplerAliasDeduplicator.transformGrouped"),
                "the alias deduplicator is wired into the transform pipeline (T0-5b)");

        String feeder = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java");
        assertTrue(feeder.contains("facet$packAtlasTexture"),
                "the feeder captures the backend's atlas mirror (T0-5a)");
        assertTrue(feeder.contains("facet$packLightmapTexture"),
                "the feeder captures the backend's lightmap mirror (T0-5a)");
    }

    // ------------------------------------------------------------ execution

    @Test
    void proceduralNoiseScalesAndPrefixesDeterministically() {
        for (int size : new int[] {1, 2, 16, 64}) {
            byte[] field = PackTextures.proceduralNoiseRgba(size);
            assertEquals(size * size * 4, field.length, "RGBA bytes for side " + size);
            assertTrue(java.util.Arrays.equals(field, PackTextures.proceduralNoiseRgba(size)),
                    "side " + size + " is deterministic");
        }
        byte[] small = PackTextures.proceduralNoiseRgba(16);
        byte[] large = PackTextures.proceduralNoiseRgba(64);
        assertTrue(java.util.Arrays.equals(small,
                        java.util.Arrays.copyOf(large, small.length)),
                "the field is one stream: a smaller field prefixes a larger one");
        byte[] mutated = PackTextures.proceduralNoiseRgba(16);
        mutated[0] ^= 0xFF;
        assertFalse(java.util.Arrays.equals(mutated, PackTextures.proceduralNoiseRgba(16)),
                "callers own their copy; mutation never poisons the next field");
    }

    @Test
    void outsidePlanResolutionRefusesUnknownAndCaseVariantNames() {
        var atlas = new PackFrameEnvironment.ResolvedTexture(11L, 12L);
        var lightmap = new PackFrameEnvironment.ResolvedTexture(21L, 22L);
        var normals = new PackFrameEnvironment.ResolvedTexture(31L, 32L);
        var specular = new PackFrameEnvironment.ResolvedTexture(41L, 42L);
        for (String name : List.of("", "Tex", "TEXTURE", "Lightmap", "Normals", "SPECULAR",
                "tex ", " tex", "colortex1", "shadowtex0", "depthtex0", "gdepthtex")) {
            assertEquals(Optional.empty(), PackFrameEnvironment.resolveOutsidePlan(
                    name, atlas, lightmap, normals, specular),
                    "'" + name + "' is not an outside-plan spelling");
        }
        assertEquals(Optional.empty(), PackFrameEnvironment.resolveOutsidePlan(
                null, atlas, lightmap, normals, specular), "a null name resolves to nothing");
        assertEquals(Optional.empty(), PackFrameEnvironment.resolveOutsidePlan(
                "lightmap", atlas, null, normals, specular),
                "a missing lightmap stays unresolved");
        assertTrue(PackFrameEnvironment.isLightmapTextureName("lightmap"));
        assertFalse(PackFrameEnvironment.isLightmapTextureName("lightMap"));
        assertFalse(PackFrameEnvironment.isNormalsTextureName("normal"));
        assertFalse(PackFrameEnvironment.isSpecularTextureName("speculars"));
    }

    @Test
    void resolvedTextureCarriesItsHandles() {
        var resolved = new PackFrameEnvironment.ResolvedTexture(123L, 456L);
        assertEquals(123L, resolved.imageView());
        assertEquals(456L, resolved.sampler());
        assertEquals(resolved, new PackFrameEnvironment.ResolvedTexture(123L, 456L));
        assertFalse(resolved.equals(new PackFrameEnvironment.ResolvedTexture(123L, 457L)),
                "sampler identity is part of the answer");
    }
}
