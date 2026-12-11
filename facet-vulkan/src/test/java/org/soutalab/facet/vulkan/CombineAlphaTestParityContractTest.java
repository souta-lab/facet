package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * C-04 (0.3 574a5f0f2): the alpha test survives the hurt-flash combine in every immediate family.
 * <p>
 * A combine draw encodes its constant as a negative alpha reference at offset 112, which displaces the
 * group's real alpha reference; the writer ({@code Lane2ImmediateRecorder}) parks the displaced reference
 * at offset 104 - in the push block, and in the record that is a verbatim copy of that block - so a shader
 * that mixes without testing first draws the transparent parts of the batch as solid tinted boxes (the
 * wither skeleton's headwear). The tex_color family already tested on the displaced reference; the
 * position_tex and combine4 families, in their push, records and bindless-array forms, mixed untested.
 * <p>
 * This is a structural contract, of the same kind as {@link PushConstantFallbackContractTest}: the shader
 * sources are the artifact the GPU consumes and no CPU path executes them, so the shape - the displaced
 * reference is declared, carried and tested before the mix, in that order - is what can be pinned here.
 * Whether a real batch ever combines and alpha-tests at once on these two formats is a leg question,
 * registered separately; this test is not evidence about rendering.
 * <p>
 * The shader-shape pins above are structural (the GPU consumes the source,
 * so its shape is the contract per AGENTS.md); every pair is additionally
 * compiled through the production shader compiler here, and the push
 * forms' offset-104 decoration and the fragments' discard are read back
 * out of the compiled SPIR-V.
 */
class CombineAlphaTestParityContractTest {

    private static final String[] PUSH_PAIRS = {
            "immediate_position_tex", "immediate_combine4"};

    private static final String[] RECORD_PAIRS = {
            "immediate_position_tex_records", "immediate_position_tex_array",
            "immediate_combine4_records", "immediate_combine4_array"};

    @Test
    void theWriterParksTheDisplacedReferenceAt104NextToTheCombineMarker() throws IOException {
        String recorder = Files.readString(findMain("Lane2ImmediateRecorder.java"));
        int marker = recorder.indexOf("push.putFloat(112, -group.combineColor[3]);");
        assertTrue(marker >= 0, "the combine marker is written at offset 112");
        int parked = recorder.indexOf("push.putFloat(104, Float.intBitsToFloat(state[6]));", marker);
        assertTrue(parked > marker,
                "the displaced alpha reference is written at offset 104 in the combine branch");
    }

    @Test
    void thePushFormsDeclareTheDisplacedReferenceAndTestBeforeTheMix() throws IOException {
        for (String pair : PUSH_PAIRS) {
            String vertex = Files.readString(findShader(pair + ".vert"));
            String fragment = Files.readString(findShader(pair + ".frag"));
            assertTrue(vertex.contains("layout(offset = 104) float u_CombineAlphaRef;"),
                    pair + ".vert declares the displaced reference so both stages describe the same block");
            assertTrue(fragment.contains("layout(offset = 104) float u_CombineAlphaRef;"),
                    pair + ".frag declares the displaced reference at offset 104");
            int guard = fragment.indexOf(
                    "if (facet.u_CombineAlphaRef > 0.0 && colour.a <= facet.u_CombineAlphaRef)");
            int mix = fragment.indexOf("colour.rgb = mix(colour.rgb, vec3(facet.u_ColorR");
            assertTrue(guard >= 0, pair + ".frag tests the displaced reference under the combine");
            assertTrue(mix > guard, pair + ".frag tests before it mixes");
        }
    }

    @Test
    void theRecordFormsCarryTheDisplacedReferenceAndTestBeforeTheMix() throws IOException {
        for (String pair : RECORD_PAIRS) {
            String vertex = Files.readString(findShader(pair + ".vert"));
            String fragment = Files.readString(findShader(pair + ".frag"));
            assertTrue(vertex.contains("v_CombineAlphaRef = record.u_TexPad.z;"),
                    pair + ".vert forwards the record's offset-104 slot (u_TexPad.z)");
            assertEquals(varyings(vertex, "out"), varyings(fragment, "in"),
                    pair + ": every varying the fragment consumes is emitted by its vertex twin");
            String marker = pair.startsWith("immediate_position_tex") ? "v_Matte.x" : "v_AlphaColour.x";
            assertTrue(fragment.contains(marker),
                    pair + ".frag still keys the combine branch on its marker varying");
            int guard = fragment.indexOf(
                    "if (v_CombineAlphaRef > 0.0 && colour.a <= v_CombineAlphaRef)");
            int mix = fragment.indexOf("colour.rgb = mix(colour.rgb,", guard);
            assertTrue(guard >= 0, pair + ".frag tests the displaced reference under the combine");
            assertTrue(mix > guard, pair + ".frag tests before it mixes");
        }
    }

    @Test
    void everyCombinePairCompilesAndThePushFormsCarryOffset104InSpirv() throws IOException {
        for (String pair : PUSH_PAIRS) {
            int[] vertex = compile(pair + ".vert", true);
            int[] fragment = compile(pair + ".frag", false);
            assertTrue(hasMemberOffset(vertex, 104),
                    pair + ".vert SPIR-V decorates a push member at offset 104");
            assertTrue(hasMemberOffset(fragment, 104),
                    pair + ".frag SPIR-V decorates a push member at offset 104");
            assertTrue(hasOpcode(fragment, 252),
                    pair + ".frag SPIR-V contains OpKill - the alpha-test discard survives");
        }
        for (String pair : RECORD_PAIRS) {
            compile(pair + ".vert", true);
            int[] fragment = compile(pair + ".frag", false);
            assertTrue(hasOpcode(fragment, 252),
                    pair + ".frag SPIR-V contains OpKill - the alpha-test discard survives");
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

    /** {@return whether the module carries an OpMemberDecorate Offset decoration of {@code offset}}. */
    private static boolean hasMemberOffset(int[] words, int offset) {
        int pos = 5;
        while (pos < words.length) {
            int count = (words[pos] >>> 16) & 0xFFFF;
            int opcode = words[pos] & 0xFFFF;
            if (count == 0) {
                return false;
            }
            // OpMemberDecorate (72): structure, member, decoration (35 = Offset), value.
            if (opcode == 72 && count >= 5 && words[pos + 3] == 35 && words[pos + 4] == offset) {
                return true;
            }
            pos += count;
        }
        return false;
    }

    private static boolean hasOpcode(int[] words, int wanted) {
        int pos = 5;
        while (pos < words.length) {
            int count = (words[pos] >>> 16) & 0xFFFF;
            if (count == 0) {
                return false;
            }
            if ((words[pos] & 0xFFFF) == wanted) {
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
                "layout\\(location = (\\d+)\\)\\s+(flat\\s+)?" + direction + "\\s+(\\w+)\\s+(\\w+);").matcher(source);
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

    private static Path findMain(String name) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 4 && dir != null; depth++) {
            Path candidate = dir.resolve("src/main/java/org/soutalab/facet/vulkan").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            candidate = dir.resolve("facet-vulkan/src/main/java/org/soutalab/facet/vulkan").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IOException("source not found from " + System.getProperty("user.dir") + ": " + name);
    }
}
