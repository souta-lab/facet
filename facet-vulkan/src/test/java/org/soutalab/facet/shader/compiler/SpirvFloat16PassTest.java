package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SpirvFloat16PassTest {

    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_F_CONVERT = 115;
    private static final int CAPABILITY_FLOAT16 = 9;

    @Test
    void floatToHalfBitsEncodesExactValuesAndRounding() {
        assertEquals(0x0000, SpirvFloat16Pass.floatToHalfBits(0.0f));
        assertEquals(0x8000, SpirvFloat16Pass.floatToHalfBits(-0.0f));
        assertEquals(0x3C00, SpirvFloat16Pass.floatToHalfBits(1.0f));
        assertEquals(0xBC00, SpirvFloat16Pass.floatToHalfBits(-1.0f));
        assertEquals(0x3800, SpirvFloat16Pass.floatToHalfBits(0.5f));
        assertEquals(0x4000, SpirvFloat16Pass.floatToHalfBits(2.0f));
        assertEquals(0x7BFF, SpirvFloat16Pass.floatToHalfBits(65504.0f));
        // Upper 16 bits must always be 0 (spirv-val requirement).
        assertEquals(0, SpirvFloat16Pass.floatToHalfBits(-123.456f) >>> 16);
    }

    @Test
    void lowersColorArithmeticToOpTypeFloat16WithBoundaryFConvert() {
        // Minimal synthetic SPIR-V 1.5 fragment module:
        // %1 = void, %2 = fn(), %3 = f32, %4 = vec4<f32>, %5 = ptr Input vec4, %6 = ptr Output vec4
        // %7 = inColor, %8 = outColor, %9 = const 0.5f, %10 = main
        // %11 = label, %12 = load %7, %13 = VectorTimesScalar %12 %9, %14 = FAdd %13 %13, store %8 %14, return
        List<int[]> insns = new ArrayList<>();
        insns.add(new int[]{ (2 << 16) | 17, 1 }); // OpCapability Shader
        insns.add(new int[]{ (3 << 16) | 14, 0, 1 }); // OpMemoryModel Logical GLSL450
        insns.add(new int[]{ (6 << 16) | 15, 4, 10, 0x6E69616D, 0, 7 }); // OpEntryPoint Fragment %10 "main" %7
        insns.add(new int[]{ (2 << 16) | 19, 1 }); // OpTypeVoid %1
        insns.add(new int[]{ (3 << 16) | 33, 2, 1 }); // OpTypeFunction %2 %1
        insns.add(new int[]{ (3 << 16) | 22, 3, 32 }); // OpTypeFloat %3 32
        insns.add(new int[]{ (4 << 16) | 23, 4, 3, 4 }); // OpTypeVector %4 %3 4
        insns.add(new int[]{ (4 << 16) | 32, 5, 1, 4 }); // OpTypePointer %5 Input %4
        insns.add(new int[]{ (4 << 16) | 32, 6, 3, 4 }); // OpTypePointer %6 Output %4
        insns.add(new int[]{ (4 << 16) | 59, 5, 7, 1 }); // OpVariable %5 %7 Input
        insns.add(new int[]{ (4 << 16) | 59, 6, 8, 3 }); // OpVariable %6 %8 Output
        insns.add(new int[]{ (4 << 16) | 43, 3, 9, Float.floatToRawIntBits(0.5f) }); // OpConstant %3 %9 0.5
        insns.add(new int[]{ (5 << 16) | 54, 1, 10, 0, 2 }); // OpFunction %1 %10 None %2
        insns.add(new int[]{ (2 << 16) | 248, 11 }); // OpLabel %11
        insns.add(new int[]{ (4 << 16) | 61, 4, 12, 7 }); // OpLoad %4 %12 %7
        insns.add(new int[]{ (5 << 16) | 142, 4, 13, 12, 9 }); // OpVectorTimesScalar %4 %13 %12 %9
        insns.add(new int[]{ (5 << 16) | 129, 4, 14, 13, 13 }); // OpFAdd %4 %14 %13 %13
        insns.add(new int[]{ (3 << 16) | 62, 8, 14 }); // OpStore %8 %14
        insns.add(new int[]{ (1 << 16) | 253 }); // OpReturn
        insns.add(new int[]{ (1 << 16) | 56 }); // OpFunctionEnd

        int[] words = pack(15, insns);
        SpirvFloat16Pass.Result res = SpirvFloat16Pass.lowerFragment(words, Set.of());

        assertEquals(2, res.loweredIds(), "VectorTimesScalar and FAdd should lower to FP16");
        assertTrue(res.fconvertsEmitted() >= 2, "Boundary OpFConvert needed at Input load and Output store");
        assertTrue(hasCapability(res.words(), CAPABILITY_FLOAT16), "Must emit OpCapability Float16");
        assertTrue(hasTypeFloat16(res.words()), "Must emit OpTypeFloat 16");
        assertTrue(countOpcode(res.words(), OP_F_CONVERT) >= 2, "Must emit OpFConvert instructions");
        assertTrue(res.words()[3] > words[3], "Header Bound must be updated");
    }

    @Test
    void protectsFragDepthAndOutOfRangeConstants() {
        // Store to BuiltIn FragDepth (22) must protect the whole backward chain.
        List<int[]> insns = new ArrayList<>();
        insns.add(new int[]{ (2 << 16) | 17, 1 });
        insns.add(new int[]{ (3 << 16) | 14, 0, 1 });
        insns.add(new int[]{ (4 << 16) | 71, 6, 11, 22 }); // OpDecorate %6 BuiltIn FragDepth
        insns.add(new int[]{ (2 << 16) | 19, 1 });
        insns.add(new int[]{ (3 << 16) | 33, 2, 1 });
        insns.add(new int[]{ (3 << 16) | 22, 3, 32 });
        insns.add(new int[]{ (4 << 16) | 32, 4, 1, 3 }); // Input ptr float
        insns.add(new int[]{ (4 << 16) | 32, 5, 3, 3 }); // Output ptr float
        insns.add(new int[]{ (4 << 16) | 59, 5, 6, 3 }); // FragDepth var
        insns.add(new int[]{ (4 << 16) | 59, 4, 7, 1 }); // Input var
        insns.add(new int[]{ (4 << 16) | 43, 3, 8, Float.floatToRawIntBits(1.0e-6f) }); // tiny epsilon
        insns.add(new int[]{ (5 << 16) | 54, 1, 9, 0, 2 });
        insns.add(new int[]{ (2 << 16) | 248, 10 });
        insns.add(new int[]{ (4 << 16) | 61, 3, 11, 7 });
        insns.add(new int[]{ (5 << 16) | 129, 3, 12, 11, 8 }); // FAdd with tiny epsilon -> feeds FragDepth
        insns.add(new int[]{ (3 << 16) | 62, 6, 12 }); // Store to FragDepth
        insns.add(new int[]{ (1 << 16) | 253 });
        insns.add(new int[]{ (1 << 16) | 56 });

        int[] words = pack(13, insns);
        SpirvFloat16Pass.Result res = SpirvFloat16Pass.lowerFragment(words, Set.of());
        assertEquals(0, res.loweredIds(), "FragDepth chain must stay FP32");
        assertSame(words, res.words(), "Unchanged module should return original array");
    }

    private static int[] pack(int bound, List<int[]> insns) {
        int total = 5;
        for (int[] ins : insns) total += ins.length;
        int[] out = new int[total];
        out[0] = 0x07230203;
        out[1] = 0x00010500;
        out[2] = 0;
        out[3] = bound;
        out[4] = 0;
        int p = 5;
        for (int[] ins : insns) {
            System.arraycopy(ins, 0, out, p, ins.length);
            p += ins.length;
        }
        return out;
    }

    private static boolean hasCapability(int[] words, int cap) {
        for (int i = 5; i < words.length; ) {
            int op = words[i] & 0xFFFF;
            int wc = words[i] >>> 16;
            if (op == OP_CAPABILITY && wc >= 2 && words[i + 1] == cap) return true;
            i += wc;
        }
        return false;
    }

    private static boolean hasTypeFloat16(int[] words) {
        for (int i = 5; i < words.length; ) {
            int op = words[i] & 0xFFFF;
            int wc = words[i] >>> 16;
            if (op == OP_TYPE_FLOAT && wc >= 3 && words[i + 2] == 16) return true;
            i += wc;
        }
        return false;
    }

    private static int countOpcode(int[] words, int targetOp) {
        int n = 0;
        for (int i = 5; i < words.length; ) {
            int op = words[i] & 0xFFFF;
            int wc = words[i] >>> 16;
            if (op == targetOp) n++;
            i += wc;
        }
        return n;
    }
}
