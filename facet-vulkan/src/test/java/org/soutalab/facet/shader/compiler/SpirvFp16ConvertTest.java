package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Word-level tests for {@link SpirvFp16Convert}: a synthetic fragment
 * module whose colour chain must be rewritten to real FP16 types with
 * re-encoded constants and the Float16 capability, and whose FragDepth
 * chain must stay FP32 (the protection discipline shared with
 * {@link SpirvRelaxedPrecision}).
 */
class SpirvFp16ConvertTest {

    private static final int OP_CAPABILITY = 17;
    private static final int OP_MEMORY_MODEL = 14;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_TYPE_VOID = 19;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_FUNCTION = 33;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_VARIABLE = 59;
    private static final int OP_STORE = 62;
    private static final int OP_DECORATE = 71;
    private static final int OP_MEMBER_DECORATE = 72;
    private static final int OP_F_ADD = 128;
    private static final int OP_F_MUL = 130;
    private static final int OP_LABEL = 248;
    private static final int OP_RETURN_VALUE = 254;
    private static final int OP_RETURN = 253;

    private static void insn(List<Integer> out, int opcode, int... operands) {
        out.add(((operands.length + 1) << 16) | opcode);
        for (int operand : operands) {
            out.add(operand);
        }
    }

    /**
     * %1 void, %3 float32, %11 function type (float32), %12 ptr Output->float32
     * %20 = 1.5f, %21 = 2.0f
     * main (returns float): %40 = %20 + %21; %41 = %40 * %20; return %41
     * When {@code fragDepthStore} is set, an extra variable %22 decorated
     * BuiltIn FragDepth is stored from %40, which must protect %40 (and,
     * through it, nothing else: %41 consumes %40, so protection propagates
     * to %41 as a consumer of a protected value... the store protects the
     * stored value id itself, and forward propagation protects %41 too).
     */
    private static int[] module(boolean fragDepthStore) {
        List<Integer> w = new ArrayList<>();
        w.add(0x07230203); w.add(0x00010000); w.add(0); w.add(200); w.add(0);
        insn(w, OP_CAPABILITY, 1);                       // Shader
        insn(w, OP_MEMORY_MODEL, 0, 1);                  // Logical GLSL450
        insn(w, OP_ENTRY_POINT, 5, 30, 0);               // Fragment %main "main" (name word folded)
        if (fragDepthStore) {
            insn(w, OP_DECORATE, 22, 11, 22);            // %22 BuiltIn FragDepth
        }
        insn(w, OP_TYPE_VOID, 1);
        insn(w, OP_TYPE_FLOAT, 3, 32);
        insn(w, OP_TYPE_POINTER, 12, 5, 3);              // Output float32
        insn(w, OP_TYPE_FUNCTION, 11, 3);
        insn(w, OP_CONSTANT, 3, 20, Float.floatToRawIntBits(1.5f));
        insn(w, OP_CONSTANT, 3, 21, Float.floatToRawIntBits(2.0f));
        if (fragDepthStore) {
            insn(w, OP_VARIABLE, 12, 22, 5);             // Output
        }
        insn(w, OP_FUNCTION, 3, 30, 0, 11);
        insn(w, OP_LABEL, 31);
        insn(w, OP_F_ADD, 3, 40, 20, 21);
        insn(w, OP_F_MUL, 3, 41, 40, 20);
        if (fragDepthStore) {
            insn(w, OP_STORE, 22, 40);
        }
        insn(w, OP_RETURN_VALUE, 41);
        insn(w, OP_FUNCTION_END);
        int[] words = new int[w.size()];
        for (int i = 0; i < w.size(); i++) {
            words[i] = w.get(i);
        }
        return words;
    }

    private static List<int[]> instructions(int[] words) {
        List<int[]> out = new ArrayList<>();
        for (int i = 5; i < words.length;) {
            int wc = words[i] >>> 16;
            int[] insn = new int[wc];
            System.arraycopy(words, i, insn, 0, wc);
            out.add(insn);
            i += wc;
        }
        return out;
    }

    @Test
    void colourChainBecomesRealFp16() {
        SpirvFp16Convert.Result result = SpirvFp16Convert.convertFragment(module(false), Set.of());
        assertEquals(2, result.converted(), "FAdd and FMul must both convert");
        boolean hasFp16Type = false;
        boolean hasFp16Capability = false;
        int fp16TypeId = -1;
        for (int[] insn : instructions(result.words())) {
            int opcode = insn[0] & 0xFFFF;
            if (opcode == OP_TYPE_FLOAT && insn[2] == 16) {
                hasFp16Type = true;
                fp16TypeId = insn[1];
            }
            if (opcode == OP_CAPABILITY && insn[1] == 9) {
                hasFp16Capability = true;
            }
        }
        assertTrue(hasFp16Type, "an OpTypeFloat 16 must be created");
        assertTrue(hasFp16Capability, "the Float16 capability must be declared");
        for (int[] insn : instructions(result.words())) {
            int opcode = insn[0] & 0xFFFF;
            if (opcode == OP_F_ADD || opcode == OP_F_MUL) {
                assertEquals(fp16TypeId, insn[1], "converted arithmetic must carry the FP16 type");
            }
            if (opcode == OP_CONSTANT) {
                assertEquals(fp16TypeId, insn[1], "consumed constants must be re-typed to FP16");
            }
        }
        // Constant payloads re-encoded as half bits: 1.5 -> 0x3E00, 2.0 -> 0x4000.
        for (int[] insn : instructions(result.words())) {
            if ((insn[0] & 0xFFFF) == OP_CONSTANT && insn[2] == 20) {
                assertEquals(0x3E00, insn[3]);
            }
            if ((insn[0] & 0xFFFF) == OP_CONSTANT && insn[2] == 21) {
                assertEquals(0x4000, insn[3]);
            }
        }
        assertTrue(result.words()[3] > 200, "the id bound must cover the new ids");
    }

    @Test
    void fragDepthChainStaysFp32() {
        SpirvFp16Convert.Result result = SpirvFp16Convert.convertFragment(module(true), Set.of());
        assertEquals(0, result.converted(),
                "the FragDepth-stored value and its forward slice must stay FP32");
    }

    @Test
    void halfEncoding() {
        assertEquals(0x3C00, SpirvFp16Convert.floatToHalfBits(1.0f));
        assertEquals(0x0000, SpirvFp16Convert.floatToHalfBits(0.0f));
        assertEquals(0x7C00, SpirvFp16Convert.floatToHalfBits(Float.POSITIVE_INFINITY));
        assertEquals(0x3555, SpirvFp16Convert.floatToHalfBits(1.0f / 3.0f));
    }
}
