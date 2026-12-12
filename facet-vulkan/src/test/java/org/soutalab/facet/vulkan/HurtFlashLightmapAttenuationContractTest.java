package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Pins the light-level attenuation of the texture-env combine constant on the plain (no pack) path.
 * <p>
 * Vanilla's hurt tint is three units: unit 0 MODULATEs texture by the primary colour, unit 1
 * INTERPOLATEs toward the constant (1,0,0) by 0.3, and unit 2 MODULATEs the whole result with the
 * light-map sample - so the final colour is {@code (0.7 * tex * primary + 0.3 * (1,0,0)) * lightmap}
 * and the red term dims with the light level. Facet folds the light map into the vertex colour and
 * mixes afterwards, which left the constant unattenuated: in darkness the red term stayed at 0.3 while
 * the body fell to near black, and the flash glowed. The fix attenuates the constant by the same
 * light-map sample in the vertex stage, on every plain-path supply form that carries a combine; the
 * fragment mix expressions and the 0.3 factor are unchanged.
 * <p>
 * This is a source contract, not rendering evidence: the visual acceptance is a plain-path hurt leg in
 * darkness, registered separately. The attenuation expressions are GLSL with no device-free Java seat, so
 * those pins are structural (code shape is the contract, per AGENTS.md); the execution half compiles every
 * named shader through the production compiler and reads the location-5 decoration back from the SPIR-V.
 */
class HurtFlashLightmapAttenuationContractTest {

    @Test
    void theModelInstanceVertexAttenuatesTheCombineOnlyOnTheLitBranch() throws IOException {
        String vertex = Files.readString(findShader("model_instance.vert"));
        assertTrue(vertex.contains("v_Combine = r.combine;"),
                "the unlit branch keeps passing the combine constant through untouched");
        assertTrue(vertex.contains("v_Combine = vec4(r.combine.rgb * lightmap, r.combine.w);"),
                "the lit branch attenuates the combine constant by the light-map sample, keeping w");
        String fragment = Files.readString(findShader("model_instance.frag"));
        assertTrue(fragment.contains("colour.rgb = mix(colour.rgb, v_Combine.rgb, v_Combine.w);"),
                "the model fragment mix itself is unchanged - only the constant it receives moved");
    }

    @Test
    void theLitPushAndRecordsVerticesEmitTheAttenuatedCombineVarying() throws IOException {
        String push = Files.readString(findShader("immediate_tex_color_lit.vert"));
        assertTrue(push.contains("layout(location = 5) flat out vec3 v_CombineColour;"),
                "the push vertex emits the attenuated combine constant at location 5");
        assertTrue(push.contains("v_CombineColour = vec3(facet.u_ColorR, facet.u_ColorG, facet.u_ColorB)")
                        && push.contains("* (facet.u_AlphaRef < 0.0 ? lightmap : vec3(1.0));"),
                "the push vertex attenuates the colour slots by the light map only under a combine");
        String records = Files.readString(findShader("immediate_tex_color_lit_records.vert"));
        assertTrue(records.contains("layout(location = 5) flat out vec3 v_CombineColour;"),
                "the records vertex emits the same varying at the same location and type");
        assertTrue(records.contains("v_CombineColour = record.u_AlphaColour.yzw")
                        && records.contains("* (record.u_AlphaColour.x < 0.0 ? lightmap : vec3(1.0));"),
                "the records vertex attenuates the record's combine constant only under a combine");
    }

    @Test
    void theLitFragmentMixesWithTheAttenuatedVaryingNotTheRawSlots() throws IOException {
        String fragment = Files.readString(findShader("immediate_tex_color_lit.frag"));
        assertTrue(fragment.contains("layout(location = 5) flat in vec3 v_CombineColour;"),
                "the lit fragment consumes the attenuated combine constant at location 5");
        assertTrue(fragment.contains("colour.rgb = mix(colour.rgb, v_CombineColour, -facet.u_AlphaRef);"),
                "the mix factor is still the negated alpha reference - only the constant's value moved");
        assertFalse(fragment.contains("mix(colour.rgb, vec3(facet.u_ColorR"),
                "the fragment no longer mixes toward the raw, unattenuated push slots");
    }

    @Test
    void theLitFragmentInputsAreEmittedByBothVertexTwins() throws IOException {
        TreeMap<Integer, String> fragmentIns = varyings(
                Files.readString(findShader("immediate_tex_color_lit.frag")), "in");
        for (String twin : new String[] {"immediate_tex_color_lit.vert",
                "immediate_tex_color_lit_records.vert"}) {
            TreeMap<Integer, String> outs = varyings(Files.readString(findShader(twin)), "out");
            for (var entry : fragmentIns.entrySet()) {
                assertTrue(entry.getValue().equals(outs.get(entry.getKey())),
                        twin + " must emit location " + entry.getKey() + " as " + entry.getValue());
            }
        }
    }

    @Test
    void theLitArrayVertexAttenuatesTheCombineAtTheAlphaColourHandoff() throws IOException {
        String vertex = Files.readString(findShader("immediate_tex_color_lit_array.vert"));
        assertTrue(vertex.contains("record.u_AlphaColour.yzw * lightmap"),
                "the array vertex attenuates the combine constant by the light-map sample");
        assertTrue(vertex.contains("record.u_AlphaColour.x < 0.0"),
                "the attenuation is gated on the combine form (negative alpha reference)");
        String fragment = Files.readString(findShader("immediate_tex_color_lit_array.frag"));
        assertTrue(fragment.contains("colour.rgb = mix(colour.rgb, v_AlphaColour.yzw, -v_AlphaColour.x);"),
                "the array fragment mix itself is unchanged - only the constant it receives moved");
    }

    @Test
    void everyAttenuationShaderCompilesAndCarriesLocationFiveWhereDeclared() throws IOException {
        String[][] shaders = {
                {"model_instance.vert", "v"}, {"model_instance.frag", "f"},
                {"immediate_tex_color_lit.vert", "v"}, {"immediate_tex_color_lit_records.vert", "v"},
                {"immediate_tex_color_lit.frag", "f"},
                {"immediate_tex_color_lit_array.vert", "v"}, {"immediate_tex_color_lit_array.frag", "f"}};
        for (String[] shader : shaders) {
            int[] words = compile(shader[0], shader[1].equals("v"));
            if (shader[0].startsWith("immediate_tex_color_lit.")
                    || shader[0].startsWith("immediate_tex_color_lit_records")) {
                assertTrue(hasLocation(words, 5),
                        shader[0] + " SPIR-V decorates an interface variable at location 5");
            }
        }
    }

    /** Compiles one shipped shader through the production compiler and checks the module shape. */
    private static int[] compile(String name, boolean vertex) throws IOException {
        String source = Files.readString(findShader(name));
        byte[] spirv = org.soutalab.facet.vulkan.shader.ModShaderCompiler.compile(source, vertex);
        assertTrue(spirv.length >= 20 && spirv.length % 4 == 0,
                name + " compiles to a whole-word SPIR-V module");
        int[] words = new int[spirv.length / 4];
        java.nio.ByteBuffer.wrap(spirv).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .asIntBuffer().get(words);
        assertEquals(0x07230203, words[0], name + " SPIR-V magic");
        assertTrue(words[3] > 0, name + " SPIR-V id bound is positive");
        return words;
    }

    /** {@return whether the module carries an OpDecorate Location decoration of {@code location}}. */
    private static boolean hasLocation(int[] words, int location) {
        int pos = 5;
        while (pos < words.length) {
            int count = (words[pos] >>> 16) & 0xFFFF;
            int opcode = words[pos] & 0xFFFF;
            if (count == 0) {
                return false;
            }
            // OpDecorate (71): target, decoration (30 = Location), value.
            if (opcode == 71 && count >= 4 && words[pos + 2] == 30 && words[pos + 3] == location) {
                return true;
            }
            pos += count;
        }
        return false;
    }

    /** The declared interface variables of one direction, as location -> "flat type name". */
    private static TreeMap<Integer, String> varyings(String source, String direction) {
        TreeMap<Integer, String> result = new TreeMap<>();
        Matcher matcher = Pattern.compile(
                "layout\\(location = (\\d+)\\)\\s+(flat\\s+)?" + direction + "\\s+(\\w+)\\s+(\\w+);")
                .matcher(source);
        while (matcher.find()) {
            result.put(Integer.valueOf(matcher.group(1)),
                    (matcher.group(2) == null ? "" : "flat ") + matcher.group(3) + " " + matcher.group(4));
        }
        return result;
    }

    private static Path findShader(String name) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 4 && dir != null; depth++) {
            Path candidate = dir.resolve("src/main/shaders").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            candidate = dir.resolve("facet-vulkan/src/main/shaders").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IOException("shader not found from " + System.getProperty("user.dir") + ": " + name);
    }
}
