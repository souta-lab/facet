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
 * Guards the narrow push form: the device form taken when {@code maxPushConstantsSize} is below the full
 * form's 256 (an RX 580 reports the guaranteed minimum, 128, and was refused at device selection before it).
 * <p>
 * The contract has three sides and this test holds them together. The selection side: the gate's floor is the
 * guaranteed 128 and the predicate's boundary is the full form's 256. The shader side: the narrow colour and
 * bindless-array pairs declare no push block at all, their vertex stages read the same 256-byte record struct
 * as the full form's, and every varying the fragment consumes is emitted by its vertex twin at the same
 * location and type - the fog and alpha inputs travel that way instead of through the push range. The item
 * side: the lit fragment declares no offset past the shared 128-byte head, which is what makes the item
 * pipeline's narrow cap of 128 a cover rather than a truncation.
 * <p>
 * This is a layout test, not evidence about rendering: no real 128-byte device exists in the test environment,
 * so the real-run acceptance is a leg on such hardware, registered separately.
 * <p>
 * Execution half (issue #451): the selection predicate is swept exhaustively and the shipped
 * fallback SPIR-V modules are loaded and read back - entry-point stage and the absence of any
 * PushConstant-storage variable are judged from the compiled words, not the GLSL text. The
 * remaining source pins are structural seats per AGENTS.md: varying/record layout in the shader
 * sources and which pipeline seat swaps to the narrow form are shapes no headless run observes.
 */
class PushConstantFallbackContractTest {

    @Test
    void theGateFloorIsTheGuaranteedMinimumAndThePredicateBoundaryIsTheFullForm() {
        assertEquals(128, VulkanContext.PUSH_CONSTANT_BYTES_MINIMUM,
                "the selection floor is the 128 bytes every Vulkan 1.0-1.3 device guarantees");
        assertTrue(VulkanContext.facet$pushFallbackFor(128),
                "a 128-byte device (the RX 580's number) takes the narrow form");
        assertTrue(VulkanContext.facet$pushFallbackFor(255),
                "any device below the full form's widest range takes the narrow form");
        assertFalse(VulkanContext.facet$pushFallbackFor(256),
                "a 256-byte device runs the full form unchanged");
        assertFalse(VulkanContext.facet$pushFallbackFor(512),
                "a wider device runs the full form unchanged");
    }

    @Test
    void theColourFallbackPairDeclaresNoPushBlockAndSharesTheRecordStruct() throws IOException {
        String vertex = Files.readString(findShader("immediate_color_fallback.vert"));
        String fragment = Files.readString(findShader("immediate_color_fallback.frag"));
        assertFalse(vertex.contains("push_constant"), "the narrow colour vertex declares no push block");
        assertFalse(fragment.contains("push_constant"), "the narrow colour fragment declares no push block");
        assertEquals(256, recordStructBytes(vertex),
                "the narrow colour vertex reads the same 256-byte record struct as the full form");
        assertEquals(varyings(vertex, "out"), varyings(fragment, "in"),
                "every varying the narrow colour fragment consumes is emitted by its vertex twin");
        assertTrue(vertex.contains("v_AlphaColour = record.u_AlphaColour;"),
                "the alpha reference travels from the record, the byte the push form read at offset 112");
        assertTrue(vertex.contains("v_FogColour = record.u_FogColor;")
                        && vertex.contains("v_FogParams = record.u_FogParams;"),
                "the fog block travels from the record, the bytes the push form read at offsets 128/144");
    }

    @Test
    void theArrayFallbackPairDeclaresNoPushBlockAndSharesTheRecordStruct() throws IOException {
        String vertex = Files.readString(findShader("immediate_tex_color_array_fallback.vert"));
        String fragment = Files.readString(findShader("immediate_tex_color_array_fallback.frag"));
        assertFalse(vertex.contains("push_constant"), "the narrow array vertex declares no push block");
        assertFalse(fragment.contains("push_constant"), "the narrow array fragment declares no push block");
        assertEquals(256, recordStructBytes(vertex),
                "the narrow array vertex reads the same 256-byte record struct as the full form");
        assertEquals(varyings(vertex, "out"), varyings(fragment, "in"),
                "every varying the narrow array fragment consumes is emitted by its vertex twin");
        assertTrue(fragment.contains("u_Textures[nonuniformEXT(v_TextureIndex)]"),
                "the narrow array fragment still samples the bindless array by the record's index");
        assertTrue(vertex.contains("v_Matte = vec4(record.u_TexPad.y, record.u_TexPad.z, 0.0, 0.0);"),
                "the alpha-test selector and combine reference travel from the record's TexPad, as the "
                        + "per-texture records pair already carries them");
    }

    @Test
    void theLitFragmentDeclaresNothingPastTheSharedHead() throws IOException {
        String source = Files.readString(findShader("immediate_tex_color_lit.frag"));
        int widest = 0;
        Matcher matcher = Pattern.compile("layout\\(offset = (\\d+)\\)\\s+(vec4|vec2|float)").matcher(source);
        while (matcher.find()) {
            int offset = Integer.parseInt(matcher.group(1));
            int size = "vec4".equals(matcher.group(2)) ? 16 : "vec2".equals(matcher.group(2)) ? 8 : 4;
            widest = Math.max(widest, offset + size);
        }
        assertEquals(128, widest,
                "the lit fragment's push block ends at the shared head's 128 bytes, so the item pipeline's "
                        + "narrow cap covers its whole declaration");
    }

    @Test
    void thePipelinesWireTheNarrowFormOffTheContextPredicate() throws IOException {
        String colour = Files.readString(findMain("VulkanImmediateColourRecordsPipeline.java"));
        assertTrue(colour.contains("facet$pushConstantFallback() ? 0 : PUSH_CONSTANT_BYTES"),
                "the colour family pushes nothing in the narrow form");
        assertTrue(colour.contains("SpirvShaders.IMMEDIATE_COLOR_FALLBACK_FRAGMENT"),
                "the colour family builds its fragment from the narrow shader in the narrow form");
        String texture = Files.readString(findMain("VulkanImmediateTextureRecordsPipeline.java"));
        assertTrue(texture.contains("SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_FRAGMENT"),
                "the bindless array pair swaps to its narrow fragment in the narrow form");
        String item = Files.readString(findMain("VulkanImmediateItemRecordsPipeline.java"));
        assertTrue(item.contains("private static final int PUSH_CONSTANT_FALLBACK_BYTES = 128;"),
                "the item family's narrow cap is the guaranteed 128");
        String context = Files.readString(findMain("VulkanContext.java"));
        assertTrue(context.contains("candidatePushLimit < PUSH_CONSTANT_BYTES_MINIMUM"),
                "device selection refuses only devices below the guaranteed minimum");
    }


    // -- execution: predicate sweep and shipped-module readback -----------------

    @Test
    void thePredicateIsMonotoneWithItsOnlyEdgeAtTheFullForm() {
        for (int limit = 0; limit <= 1024; limit++) {
            assertEquals(limit < 256, VulkanContext.facet$pushFallbackFor(limit),
                    "limit " + limit + " takes the narrow form exactly below 256");
        }
    }

    @Test
    void theShippedColourFallbackModulesCarryNoPushConstantVariable() {
        assertModuleStageAndNoPush(SpirvShaders.IMMEDIATE_COLOR_FALLBACK_VERTEX, 0);
        assertModuleStageAndNoPush(SpirvShaders.IMMEDIATE_COLOR_FALLBACK_FRAGMENT, 4);
    }

    @Test
    void theShippedArrayFallbackModulesCarryNoPushConstantVariable() {
        assertModuleStageAndNoPush(SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_VERTEX, 0);
        assertModuleStageAndNoPush(SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_FRAGMENT, 4);
    }

    /** Reads a shipped module's words: SPIR-V magic, entry-point model, no PushConstant variable. */
    private static void assertModuleStageAndNoPush(String name, int expectedModel) {
        byte[] bytes = SpirvShaders.loadBytes(name);
        assertTrue(bytes.length >= 20 && bytes.length % 4 == 0, name + " is a whole-word module");
        java.nio.ByteBuffer words = java.nio.ByteBuffer.wrap(bytes)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN);
        assertEquals(0x07230203, words.getInt(0), name + " carries the SPIR-V magic");
        int model = -1;
        for (int at = 5; at < bytes.length / 4;) {
            int instruction = words.getInt(at * 4);
            int wordCount = instruction >>> 16;
            int opcode = instruction & 0xFFFF;
            assertTrue(wordCount > 0, name + " instruction stream stays framed at word " + at);
            if (opcode == 15) { // OpEntryPoint
                model = words.getInt((at + 1) * 4);
            }
            if (opcode == 59) { // OpVariable: result type, id, storage class
                assertTrue(words.getInt((at + 3) * 4) != 9,
                        name + " declares no PushConstant-storage variable (class 9)");
            }
            at += wordCount;
        }
        assertEquals(expectedModel, model, name + " entry point is the expected stage");
    }

    /** Sums the DrawRecord struct's member sizes the way {@link ImmediateDrawRecordAbiTest} does. */
    private static long recordStructBytes(String source) {
        int structStart = source.indexOf("struct DrawRecord {");
        assertTrue(structStart >= 0, "the record struct is declared");
        int structEnd = source.indexOf("};", structStart);
        assertTrue(structEnd > structStart, "the record struct is terminated");
        String body = source.substring(structStart, structEnd);
        return 64L * count(body, "mat4 ") + 16L * count(body, "vec4 ") + 16L * count(body, "vec2 ");
    }

    /** The declared interface variables of one direction, as location -> "flat type" (flatness included). */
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

    private static int count(String haystack, String needle) {
        int seen = 0;
        int at = haystack.indexOf(needle);
        while (at >= 0) {
            seen++;
            at = haystack.indexOf(needle, at + needle.length());
        }
        return seen;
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
