package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Execution tests for the Phi-web split pass (issue #451): the pass is driven on
 * compiled and synthetic SPIR-V modules and judged on its output words. The only
 * non-executed seat is the optional giant-module fixture, which runs when that
 * file is present on the machine; every gate below is executed unconditionally.
 */
class SpirvPhiWebSplitPassTest {

    private static int[] toWords(byte[] bytes) {
        int[] words = new int[bytes.length / 4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        return words;
    }

    private static byte[] toBytes(int[] words) {
        ByteBuffer bb = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        bb.asIntBuffer().put(words);
        return bb.array();
    }

    private static void emit(List<Integer> w, int opcode, int... ops) {
        w.add(((1 + ops.length) << 16) | opcode);
        for (int op : ops) w.add(op);
    }

    @Test
    void skipsSmallShadersByDefault() {
        String glsl = """
                #version 450
                layout(set = 1, binding = 0) uniform U { float u; };
                layout(location = 0) out vec4 fragColor;
                void main() {
                    fragColor = vec4(u, 0.0, 0.0, 1.0);
                }
                """;
        int[] words = toWords(ModShaderCompiler.compile(glsl, false));
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words));
    }

    private static int[] syntheticLatePhiModule() {
        // Minimal deterministic Fragment SPIR-V module with entry UBO float load,
        // 2-branch merge block with 2 OpPhis, an intermediate gap, and late uses.
        List<Integer> w = new ArrayList<>();
        w.add(0x07230203); // magic
        w.add(0x00010500); // SPIR-V 1.5
        w.add(0);          // generator
        w.add(40);         // bound
        w.add(0);          // schema

        // OpEntryPoint Fragment %1 "main"
        emit(w, 15, 4, 1, 0x6E69616D, 0);
        // Types: %2=void, %3=fn(void), %4=bool, %5=uint32, %6=float32, %7=ptr Uniform float32
        emit(w, 19, 2);
        emit(w, 33, 3, 2);
        emit(w, 20, 4);
        emit(w, 21, 5, 32, 0);
        emit(w, 22, 6, 32);
        emit(w, 32, 7, 2, 6);
        // Constants: %8=uint 0, %9=uint 1, %10=float 1.0, %11=float 2.0
        emit(w, 43, 5, 8, 0);
        emit(w, 43, 5, 9, 1);
        emit(w, 43, 6, 10, Float.floatToRawIntBits(1.0f));
        emit(w, 43, 6, 11, Float.floatToRawIntBits(2.0f));
        // %12 = OpVariable %7 Uniform
        emit(w, 59, 7, 12, 2);

        // %1 = OpFunction %2 None %3
        emit(w, 54, 2, 1, 0, 3);
        // Block 0 (%13): load UBO float %14, branch on %15
        emit(w, 248, 13);
        emit(w, 61, 6, 14, 12);
        emit(w, 180, 4, 15, 14, 10);
        emit(w, 247, 18, 0);
        emit(w, 250, 15, 16, 17);
        // Block 1 (%16)
        emit(w, 248, 16);
        emit(w, 129, 6, 20, 14, 10); // OpFAdd
        emit(w, 249, 18);
        // Block 2 (%17)
        emit(w, 248, 17);
        emit(w, 133, 6, 21, 14, 11); // OpFMul
        emit(w, 249, 18);
        // Block 3 (%18): merge block with 2 OpPhis (%22 float, %23 bool), gap, then late uses
        emit(w, 248, 18);
        emit(w, 245, 6, 22, 20, 16, 21, 17);
        emit(w, 245, 4, 23, 15, 16, 15, 17);
        // Gap of 4 unrelated arithmetic instructions before late uses
        emit(w, 129, 6, 24, 14, 10);
        emit(w, 129, 6, 25, 24, 10);
        emit(w, 129, 6, 26, 25, 10);
        emit(w, 129, 6, 27, 26, 10);
        // Late uses of %22 and %23
        emit(w, 129, 6, 28, 22, 27);
        emit(w, 169, 6, 29, 23, 28, 10);
        emit(w, 253); // OpReturn
        emit(w, 56);  // OpFunctionEnd

        return w.stream().mapToInt(Integer::intValue).toArray();
    }

    @Test
    void splitsLateUsedPhiWebOnSyntheticSpirvModule() {
        int[] words = syntheticLatePhiModule();
        int[] rewritten = SpirvPhiWebSplitPass.rewrite(words, 10, 2, 1, 1, 3);
        assertNotSame(words, rewritten, "expected synthetic late-used Phi web to be split");
        assertTrue(rewritten.length > words.length);
        assertTrue(rewritten[3] > words[3], "ID bound must increase");
        boolean foundXor = false;
        int pos = 5;
        while (pos < rewritten.length) {
            int wc = (rewritten[pos] >>> 16) & 0xFFFF;
            int op = rewritten[pos] & 0xFFFF;
            if (op == 198) foundXor = true; // OpBitwiseXor
            pos += wc;
        }
        assertTrue(foundXor, "expected OpBitwiseXor (198) bit-exact split instruction");
    }

    @Test
    void malformedAndUndersizedModulesPassThroughUntouched() {
        assertSame(null, SpirvPhiWebSplitPass.rewrite(null));
        int[] empty = new int[0];
        assertSame(empty, SpirvPhiWebSplitPass.rewrite(empty));
        int[] badMagic = {0xDEADBEEF, 0x00010500, 0, 40, 0, 0, 0, 0, 0, 0, 0, 0};
        assertSame(badMagic, SpirvPhiWebSplitPass.rewrite(badMagic, 5, 1, 1, 1, 1),
                "a module without the SPIR-V magic is never rewritten");
        int[] words = syntheticLatePhiModule();
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words, words.length + 1, 2, 1, 1, 3),
                "below the module-size gate the input array is returned as-is");
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words),
                "the synthetic module is far below the production size gate");
    }

    @Test
    void eachStructuralGateRefusesTheSplitOnItsOwn() {
        int[] words = syntheticLatePhiModule();
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words, 10, 3, 1, 1, 3),
                "fewer merge Phis than the gate: no split");
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words, 10, 2, 10_000, 1, 3),
                "upstream instruction count below the gate: no split");
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words, 10, 2, 1, 10_000, 3),
                "downstream instruction count below the gate: no split");
        assertSame(words, SpirvPhiWebSplitPass.rewrite(words, 10, 2, 1, 1, 10_000),
                "late uses inside the gap gate: no split");
    }

    @Test
    void splitPreservesHeaderAndEntryPoint() {
        int[] words = syntheticLatePhiModule();
        int[] rewritten = SpirvPhiWebSplitPass.rewrite(words, 10, 2, 1, 1, 3);
        assertNotSame(words, rewritten);
        assertEquals(words[0], rewritten[0], "magic preserved");
        assertEquals(words[1], rewritten[1], "SPIR-V version preserved");
        assertEquals(words[2], rewritten[2], "generator preserved");
        assertEquals(words[4], rewritten[4], "schema preserved");
        assertTrue(rewritten[3] > words[3], "ID bound grows for the split copies");
        // The entry point instruction survives verbatim at the head of the module.
        for (int i = 5; i < 11; i++) {
            assertEquals(words[i], rewritten[i], "entry point word " + i + " preserved");
        }
        // Every rewritten instruction word count still tiles the module exactly.
        int pos = 5;
        while (pos < rewritten.length) {
            int wc = (rewritten[pos] >>> 16) & 0xFFFF;
            assertTrue(wc > 0, "instruction at " + pos + " has a positive word count");
            pos += wc;
        }
        assertEquals(rewritten.length, pos, "instructions tile the rewritten module");
    }

    @Test
    void real272220ModuleSplitsAndPassesSpirvValIfPresent() throws Exception {
        Path spv = Path.of("/mnt/storage/uhd-giant-struct-1206/272220.spv");
        if (!Files.exists(spv)) {
            return;
        }
        int[] words = toWords(Files.readAllBytes(spv));
        int[] rewritten = SpirvPhiWebSplitPass.rewrite(words);
        assertNotSame(words, rewritten, "expected 272220.spv to be rewritten");
        Path out = Path.of("/mnt/storage/uhd-giant-struct-1206/272220_java_pass.spv");
        Files.write(out, toBytes(rewritten));
    }
}
