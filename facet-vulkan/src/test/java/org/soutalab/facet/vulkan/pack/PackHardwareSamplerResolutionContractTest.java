package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.core.shader.PackImageNames;
import org.soutalab.facet.shader.compiler.CompiledShaderPack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.compiler.NamedDescriptorBinding;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

/**
 * The R-208 contract (Complementary audit C4-03): a pack program that samples
 * the shadow depth through a hardware-sampler spelling ({@code shadowtex0HW} /
 * {@code shadowtex1HW}, declared {@code sampler2DShadow}) must resolve to the
 * real shadow depth target. Before this fix no name consumer mapped the
 * spellings: the compiler's pass input lists omitted the target (so no
 * read-side layout transition was driven for it) and the executor's binding
 * table kept the raw spelling, which matched no attachment and fell to the
 * 1x1 white fallback - under a comparison sampler every sample of that
 * fallback reads "fully lit", so the pack's whole shadow presentation
 * silently vanished with no error and no validation complaint.
 * <p>
 * The resolution lives in the binding-name seats, not in the GLSL fold: each
 * spelling keeps its own binding and its own per-binding sampler (the
 * comparison follows the {@code sampler*Shadow} declaration, recorded on the
 * named binding), over the one depth target - the Iris arrangement the
 * spellings name. {@code SEPARATE_HARDWARE_SAMPLERS} stays unadvertised:
 * resolution is not publication.
 */
class PackHardwareSamplerResolutionContractTest {

    private static final String TERRAIN_VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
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

    /** A composite program sampling both shadow depth targets through their HW spellings. */
    private static final String COMPOSITE_FSH = """
            #version 120
            uniform sampler2D colortex0;
            uniform sampler2DShadow shadowtex0HW;
            uniform sampler2DShadow shadowtex1HW;
            varying vec2 texcoord;
            void main() {
                vec4 c = texture2D(colortex0, texcoord);
                c += shadow2D(shadowtex0HW, vec3(texcoord, 1.0));
                c += shadow2D(shadowtex1HW, vec3(texcoord, 0.5));
                gl_FragData[0] = c;
            }
            """;

    private static final String FINAL_FSH = """
            #version 120
            uniform sampler2D colortex0;
            varying vec2 texcoord;
            void main() {
                gl_FragData[0] = texture2D(colortex0, texcoord);
            }
            """;

    private CompiledShaderPack compileSyntheticPack(Path tempDir) throws IOException {
        Path shaders = tempDir.resolve("shaders");
        Files.createDirectories(shaders);
        Files.writeString(shaders.resolve("shaders.properties"), "", StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("shadow.fsh"), PLAIN_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.vsh"), TERRAIN_VSH,
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("gbuffers_terrain.fsh"), PLAIN_FSH,
                StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("composite.fsh"), COMPOSITE_FSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.vsh"), TERRAIN_VSH, StandardCharsets.UTF_8);
        Files.writeString(shaders.resolve("final.fsh"), FINAL_FSH, StandardCharsets.UTF_8);
        return new FacetPackCompiler().compile(
                shaders, Map.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13);
    }

    private static Optional<NamedDescriptorBinding> byName(
            List<NamedDescriptorBinding> bindings, String name) {
        return bindings.stream().filter(b -> b.name().equals(name)).findFirst();
    }

    @Test
    void hardwareSpellingsKeepTheirDeclarationFacts(@TempDir Path tempDir) throws IOException {
        try (CompiledShaderPack pack = compileSyntheticPack(tempDir)) {
            List<NamedDescriptorBinding> composite = pack.namedBindings().get("composite");
            assertNotNull(composite, "named bindings for composite");
            // The compiler records the declaration under its own spelling,
            // with the comparison fact from the sampler2DShadow declaration:
            // resolution is a consumer-side mapping, not a rename, so the two
            // spellings keep separate bindings (and separate samplers).
            assertTrue(byName(composite, "shadowtex0HW").orElseThrow().shadowSampler(),
                    "shadowtex0HW declared sampler2DShadow is a shadow sampler: " + composite);
            assertTrue(byName(composite, "shadowtex1HW").orElseThrow().shadowSampler(),
                    "shadowtex1HW declared sampler2DShadow is a shadow sampler: " + composite);
        }
    }

    @Test
    void hardwareSpellingsEnterThePassInputsAsTheirDepthTargets(@TempDir Path tempDir)
            throws IOException {
        try (CompiledShaderPack pack = compileSyntheticPack(tempDir)) {
            PackExecutionPlan.OrderedPass.CompositePass composite = null;
            for (PackExecutionPlan.OrderedPass pass : pack.executionPlan().passes()) {
                if (pass instanceof PackExecutionPlan.OrderedPass.CompositePass c
                        && c.name().equals("composite")) {
                    composite = c;
                }
            }
            assertNotNull(composite, "the composite pass is planned");
            // The pass input lists are the executor's only source of read-side
            // layout transitions: the depth targets the HW spellings sample
            // must appear under their target names, and the raw spellings
            // must never enter the plan.
            assertTrue(composite.inputTargets().contains("shadowtex0"),
                    "shadowtex0HW makes shadowtex0 an input of the pass: "
                            + composite.inputTargets());
            assertTrue(composite.inputTargets().contains("shadowtex1"),
                    "shadowtex1HW makes shadowtex1 an input of the pass: "
                            + composite.inputTargets());
            assertFalse(composite.inputTargets().contains("shadowtex0HW"),
                    "the raw HW spelling never enters the plan: " + composite.inputTargets());
            assertFalse(composite.inputTargets().contains("shadowtex1HW"),
                    "the raw HW spelling never enters the plan: " + composite.inputTargets());
        }
    }

    /**
     * Source-shape pin (house style for executor seats): the executor needs a
     * device, so the registration seat's shape is pinned here while the plan
     * side above is pinned behaviourally. Every executor name consumer reads
     * {@code nameByBinding}, and the one seat that fills it must apply the HW
     * mapping to sampled bindings - otherwise the registered raw spelling
     * matches no attachment in {@code imageWrite} and the binding falls to
     * the 1x1 white fallback under a comparison sampler.
     */
    @Test
    void executorRegistrationResolvesHardwareSpellingsForSampledBindings() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("nameByBinding.put(binding, resolved)"),
                "the registration seat stores the resolved name");
        assertTrue(executor.contains(".hardwareSamplerTarget(resolved)"),
                "the registration seat applies the hardware-sampler mapping");
        assertTrue(executor.contains("kind == DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER"),
                "the mapping is gated on the sampled binding kinds, so a storage"
                        + " binding can never be resolved onto a depth target");
    }

    /**
     * Source-shape pin: the compiler has two sampled-name seats - the pass
     * input lists ({@code addSampledTargets}) and the compute graph edges -
     * and both must apply the mapping, or a compute program sampling an HW
     * spelling loses its input edge on the depth target.
     */
    @Test
    void compilerAppliesTheMappingAtBothSampledNameSeats() throws IOException {
        String compiler = source("org/soutalab/facet/shader/compiler/FacetPackCompiler.java");
        int first = compiler.indexOf(".hardwareSamplerTarget(targetName)");
        assertTrue(first >= 0, "a compiler seat applies the hardware-sampler mapping");
        assertTrue(compiler.indexOf(".hardwareSamplerTarget(targetName)", first + 1) > first,
                "both compiler seats (pass inputs and compute edges) apply the mapping");
    }

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    @Test
    void hardwareSamplerMappingIsExactAndLookalikesPassThrough() {
        assertEquals("shadowtex0", PackImageNames.hardwareSamplerTarget("shadowtex0HW"));
        assertEquals("shadowtex1", PackImageNames.hardwareSamplerTarget("shadowtex1HW"));
        assertTrue(PackImageNames.isHardwareSamplerSpelling("shadowtex0HW"));
        assertTrue(PackImageNames.isHardwareSamplerSpelling("shadowtex1HW"));
        // Only the two defined spellings map: other indices, colour targets,
        // case variants and suffixed lookalikes are different names.
        for (String name : new String[]{"shadowtex2HW", "shadowtexHW", "colortex0HW",
                "Shadowtex0HW", "shadowtex0hw", "shadowtex0HW2", "shadowtex0", "shadowtex1",
                "gtexture", ""}) {
            assertEquals(name, PackImageNames.hardwareSamplerTarget(name), name);
            assertFalse(PackImageNames.isHardwareSamplerSpelling(name), name);
        }
        assertNull(PackImageNames.hardwareSamplerTarget(null));
        assertFalse(PackImageNames.isHardwareSamplerSpelling(null));
        // HW spellings are sampled, never storage: canonical() must not fold
        // them and the storage predicate must stay false (issue #451 seat).
        assertEquals("shadowtex0HW", PackImageNames.canonical("shadowtex0HW"));
        assertFalse(PackImageNames.isStorageImageSpelling("shadowtex0HW"));
        assertFalse(PackImageNames.isStorageImageSpelling("shadowtex1HW"));
    }

    @Test
    void canonicalStorageSpellingsRespectTheirRanges() {
        assertEquals("colortex0", PackImageNames.canonical("colorimg0"));
        assertEquals("colortex15", PackImageNames.canonical("colorimg15"));
        assertEquals("colorimg16", PackImageNames.canonical("colorimg16"),
                "out-of-range spellings are not image spellings and pass through");
        assertEquals("shadowcolor0", PackImageNames.canonical("shadowcolorimg0"));
        assertEquals("shadowcolor7", PackImageNames.canonical("shadowcolorimg7"));
        assertEquals("shadowcolorimg8", PackImageNames.canonical("shadowcolorimg8"));
        assertTrue(PackImageNames.isStorageImageSpelling("colorimg3"));
        assertFalse(PackImageNames.isStorageImageSpelling("colortex3"));
        assertFalse(PackImageNames.isStorageImageSpelling(null));
        assertNull(PackImageNames.canonical(null));
        // Atlas spellings: exactly the defined set.
        for (String name : new String[]{"tex", "texture", "gtexture", "iris_texture_var"}) {
            assertTrue(PackImageNames.isAtlasName(name), name);
        }
        for (String name : new String[]{"tex2", "Texture", "gtextures", ""}) {
            assertFalse(PackImageNames.isAtlasName(name), name);
        }
        assertFalse(PackImageNames.isAtlasName(null));
    }
}
