/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.soutalab.facet.core.FacetDebugFlags;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Precision-safe SPIR-V {@code RelaxedPrecision} decoration pass for high-register-pressure
 * shaderpack fragment shaders.
 *
 * <p>On narrow-register integrated GPUs (e.g. Intel UHD 630 Gen9.5 ANV, 128 GRF), large
 * shaderpack fragment shaders spill heavily in SIMD8. Decorating safe shading ALU chains
 * (albedo/lighting/fog/blend math feeding color outputs) with {@code OpDecorate %id RelaxedPrecision}
 * lets Mesa NIR ({@code brw_fs} / RADV ACO) lower those intermediates to 16-bit half-float
 * registers when {@code shaderFloat16} is supported, cutting register footprint without
 * introducing new SPIR-V capabilities or extensions.
 *
 * <p>Safety invariant: a backward taint cone from every texture/image coordinate, shadow
 * comparison ({@code Dref}), depth/storage store, matrix multiply, bitcast, derivative,
 * floating-point comparison (branch/discard predicates), and trig/fract noise op keeps all
 * coordinate, depth, projection, hash, and control-flow math strictly FP32.
 *
 * <p>Kill switch: {@code -Dfacet.debug.probes=relaxedPrecision=false}.
 */
public final class SpirvRelaxedPrecisionPass {

    private static final int SPIRV_MAGIC = 0x07230203;
    private static final int EXEC_MODEL_FRAGMENT = 4;

    /** Default minimum SPIR-V word count so small vanilla/UI shaders stay untouched. */
    static final int DEFAULT_MIN_MODULE_WORDS = 8_000;

    // SPIR-V decorations
    private static final int DEC_RELAXED_PRECISION = 0;
    private static final int DEC_BUILT_IN = 11;
    private static final int DEC_INVARIANT = 15;
    private static final int DEC_NO_CONTRACTION = 42;

    // SPIR-V storage classes
    private static final int SC_PUSH_CONSTANT = 9;
    private static final int SC_STORAGE_BUFFER = 12;

    // SPIR-V opcodes
    private static final int OP_EXT_INST_IMPORT = 11;
    private static final int OP_EXT_INST = 12;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_VARIABLE = 59;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_IN_BOUNDS_ACCESS_CHAIN = 66;
    private static final int OP_DECORATE = 71;
    private static final int OP_VECTOR_SHUFFLE = 79;
    private static final int OP_COMPOSITE_CONSTRUCT = 80;
    private static final int OP_COMPOSITE_EXTRACT = 81;
    private static final int OP_COMPOSITE_INSERT = 82;
    private static final int OP_IMAGE_SAMPLE_IMPLICIT_LOD = 87;
    private static final int OP_IMAGE_SAMPLE_EXPLICIT_LOD = 88;
    private static final int OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD = 89;
    private static final int OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD = 90;
    private static final int OP_IMAGE_SAMPLE_PROJ_IMPLICIT_LOD = 91;
    private static final int OP_IMAGE_SAMPLE_PROJ_EXPLICIT_LOD = 92;
    private static final int OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD = 93;
    private static final int OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD = 94;
    private static final int OP_IMAGE_FETCH = 95;
    private static final int OP_IMAGE_GATHER = 96;
    private static final int OP_IMAGE_DREF_GATHER = 97;
    private static final int OP_IMAGE_READ = 98;
    private static final int OP_IMAGE_WRITE = 99;
    private static final int OP_CONVERT_F_TO_U = 109;
    private static final int OP_CONVERT_F_TO_S = 110;
    private static final int OP_CONVERT_S_TO_F = 111;
    private static final int OP_CONVERT_U_TO_F = 112;
    private static final int OP_BITCAST = 124;
    private static final int OP_F_NEGATE = 127;
    private static final int OP_F_ADD = 129;
    private static final int OP_F_SUB = 131;
    private static final int OP_F_MUL = 133;
    private static final int OP_F_DIV = 136;
    private static final int OP_F_REM = 139;
    private static final int OP_F_MOD = 141;
    private static final int OP_VECTOR_TIMES_SCALAR = 142;
    private static final int OP_MATRIX_TIMES_SCALAR = 143;
    private static final int OP_VECTOR_TIMES_MATRIX = 144;
    private static final int OP_MATRIX_TIMES_VECTOR = 145;
    private static final int OP_MATRIX_TIMES_MATRIX = 146;
    private static final int OP_OUTER_PRODUCT = 147;
    private static final int OP_DOT = 148;
    private static final int OP_SELECT = 169;
    private static final int OP_F_ORD_EQUAL = 180;
    private static final int OP_F_UNORD_GREATER_THAN_EQUAL = 191;
    private static final int OP_DPDX = 207;
    private static final int OP_DPDY = 208;
    private static final int OP_FWIDTH = 209;
    private static final int OP_DPDX_FINE = 210;
    private static final int OP_DPDY_FINE = 211;
    private static final int OP_FWIDTH_FINE = 212;
    private static final int OP_DPDX_COARSE = 213;
    private static final int OP_DPDY_COARSE = 214;
    private static final int OP_FWIDTH_COARSE = 215;

    private record Insn(int wordOffset, int wordCount, int opcode) { }

    private SpirvRelaxedPrecisionPass() {
    }

    /** Applies the pass with the default production size gate and probe kill switch. */
    public static int[] rewrite(int[] words) {
        if (!FacetDebugFlags.probeBool("relaxedPrecision", true)) {
            return words;
        }
        return rewrite(words, DEFAULT_MIN_MODULE_WORDS);
    }

    /** Applies the pass with an explicit minimum module word count (for testing). */
    static int[] rewrite(int[] words, int minModuleWords) {
        if (words == null || words.length < Math.max(5, minModuleWords)
                || words[0] != SPIRV_MAGIC) {
            return words;
        }
        int idBound = words[3];
        if (idBound <= 1 || idBound > 1_000_000) {
            return words;
        }

        List<Insn> insns = parseInstructions(words);
        if (insns == null) {
            return words;
        }

        boolean isFragment = false;
        int glslExtId = -1;
        int annotationInsertOffset = -1;
        BitSet float32ScalarTypes = new BitSet(idBound);
        BitSet float32Types = new BitSet(idBound);
        BitSet alreadyBlockedDec = new BitSet(idBound);
        BitSet builtInOrStorageVars = new BitSet(idBound);

        for (Insn insn : insns) {
            int off = insn.wordOffset;
            int op = insn.opcode;
            if (annotationInsertOffset < 0 && isPostAnnotationOpcode(op)) {
                annotationInsertOffset = off;
            }
            switch (op) {
                case OP_ENTRY_POINT -> {
                    if (insn.wordCount >= 3 && words[off + 1] == EXEC_MODEL_FRAGMENT) {
                        isFragment = true;
                    }
                }
                case OP_EXT_INST_IMPORT -> {
                    if (insn.wordCount >= 3 && "GLSL.std.450".equals(decodeString(words, off + 2, insn.wordCount - 2))) {
                        glslExtId = words[off + 1];
                    }
                }
                case OP_DECORATE -> {
                    if (insn.wordCount >= 3) {
                        int target = words[off + 1];
                        int dec = words[off + 2];
                        if (target > 0 && target < idBound) {
                            if (dec == DEC_RELAXED_PRECISION || dec == DEC_NO_CONTRACTION || dec == DEC_INVARIANT) {
                                alreadyBlockedDec.set(target);
                            } else if (dec == DEC_BUILT_IN) {
                                builtInOrStorageVars.set(target);
                            }
                        }
                    }
                }
                case OP_TYPE_FLOAT -> {
                    if (insn.wordCount >= 3 && words[off + 2] == 32) {
                        int typeId = words[off + 1];
                        if (typeId > 0 && typeId < idBound) {
                            float32ScalarTypes.set(typeId);
                            float32Types.set(typeId);
                        }
                    }
                }
                case OP_TYPE_VECTOR -> {
                    if (insn.wordCount >= 4) {
                        int typeId = words[off + 1];
                        int compType = words[off + 2];
                        int count = words[off + 3];
                        if (typeId > 0 && typeId < idBound
                                && compType > 0 && compType < idBound
                                && float32ScalarTypes.get(compType)
                                && count >= 2 && count <= 4) {
                            float32Types.set(typeId);
                        }
                    }
                }
                case OP_VARIABLE -> {
                    if (insn.wordCount >= 4) {
                        int varId = words[off + 2];
                        int sc = words[off + 3];
                        if (varId > 0 && varId < idBound
                                && (sc == SC_STORAGE_BUFFER || sc == SC_PUSH_CONSTANT)) {
                            builtInOrStorageVars.set(varId);
                        }
                    }
                }
                default -> { }
            }
        }

        if (!isFragment || annotationInsertOffset < 0 || float32Types.isEmpty()) {
            return words;
        }

        // Propagate BuiltIn/StorageBuffer pointer aliases through OpAccessChain.
        BitSet sensitivePtrs = (BitSet) builtInOrStorageVars.clone();
        BitSet highpOnly = new BitSet(idBound);
        Map<Integer, int[]> defOperands = new HashMap<>();

        boolean inFunction = false;
        for (Insn insn : insns) {
            int off = insn.wordOffset;
            int op = insn.opcode;
            if (op == OP_FUNCTION) {
                inFunction = true;
                continue;
            }
            if (op == OP_FUNCTION_END) {
                inFunction = false;
                continue;
            }
            if (!inFunction) {
                continue;
            }

            if (op == OP_ACCESS_CHAIN || op == OP_IN_BOUNDS_ACCESS_CHAIN) {
                if (insn.wordCount >= 4) {
                    int resId = words[off + 2];
                    int baseId = words[off + 3];
                    if (resId > 0 && resId < idBound && baseId > 0 && baseId < idBound
                            && sensitivePtrs.get(baseId)) {
                        sensitivePtrs.set(resId);
                    }
                }
                continue;
            }

            if (op == OP_LOAD && insn.wordCount >= 4) {
                int resId = words[off + 2];
                int ptrId = words[off + 3];
                if (resId > 0 && resId < idBound && ptrId > 0 && ptrId < idBound
                        && sensitivePtrs.get(ptrId)) {
                    highpOnly.set(resId);
                }
                continue;
            }

            if (op == OP_STORE && insn.wordCount >= 3) {
                int ptrId = words[off + 1];
                int objId = words[off + 2];
                if (ptrId > 0 && ptrId < idBound && sensitivePtrs.get(ptrId)
                        && objId > 0 && objId < idBound) {
                    highpOnly.set(objId);
                }
                continue;
            }

            // Seed highpOnly from precision-sensitive operations and their operands.
            if (isImageCoordOp(op)) {
                // Result of Dref ops stays highp; all coord/dref/lod/grad operands stay highp.
                int firstCoordArg = (op == OP_IMAGE_WRITE) ? 2 : 4;
                if (op == OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD
                        || op == OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD
                        || op == OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD
                        || op == OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD
                        || op == OP_IMAGE_DREF_GATHER) {
                    markId(highpOnly, words[off + 2], idBound);
                }
                for (int k = firstCoordArg; k < insn.wordCount; k++) {
                    markId(highpOnly, words[off + k], idBound);
                }
                continue;
            }

            if (op >= OP_F_ORD_EQUAL && op <= OP_F_UNORD_GREATER_THAN_EQUAL && insn.wordCount >= 5) {
                markId(highpOnly, words[off + 3], idBound);
                markId(highpOnly, words[off + 4], idBound);
                continue;
            }

            if (isAlwaysHighpOp(op)) {
                if (insn.wordCount >= 3) {
                    markId(highpOnly, words[off + 2], idBound);
                }
                for (int k = 3; k < insn.wordCount; k++) {
                    markId(highpOnly, words[off + k], idBound);
                }
                continue;
            }

            if (op == OP_EXT_INST && insn.wordCount >= 5 && words[off + 3] == glslExtId) {
                int extOp = words[off + 4];
                if (isHighpGlslExtOp(extOp)) {
                    markId(highpOnly, words[off + 2], idBound);
                    for (int k = 5; k < insn.wordCount; k++) {
                        markId(highpOnly, words[off + k], idBound);
                    }
                    continue;
                }
            }

            // Record SSA operands for shading-eligible instructions so backward taint can flow.
            if (isCandidateShadingOp(op, words, off, insn.wordCount, glslExtId)) {
                int resType = words[off + 1];
                int resId = words[off + 2];
                if (resType > 0 && resType < idBound && float32Types.get(resType)
                        && resId > 0 && resId < idBound) {
                    int[] ops = extractSsaOperands(op, words, off, insn.wordCount);
                    if (ops.length > 0) {
                        defOperands.put(resId, ops);
                    }
                }
            }
        }

        // Backward-propagate highpOnly to fixed point across candidate SSA defs.
        boolean changed = true;
        int iterations = 0;
        while (changed && iterations < 32) {
            changed = false;
            iterations++;
            for (int idx = insns.size() - 1; idx >= 0; idx--) {
                Insn insn = insns.get(idx);
                if (insn.wordCount < 3) {
                    continue;
                }
                int resId = words[insn.wordOffset + 2];
                if (resId <= 0 || resId >= idBound || !highpOnly.get(resId)) {
                    continue;
                }
                int[] ops = defOperands.get(resId);
                if (ops == null) {
                    continue;
                }
                for (int arg : ops) {
                    if (arg > 0 && arg < idBound && !highpOnly.get(arg)) {
                        highpOnly.set(arg);
                        changed = true;
                    }
                }
            }
        }

        // Collect all safe candidate IDs to decorate with RelaxedPrecision.
        List<Integer> decorateIds = new ArrayList<>();
        inFunction = false;
        for (Insn insn : insns) {
            int off = insn.wordOffset;
            int op = insn.opcode;
            if (op == OP_FUNCTION) {
                inFunction = true;
                continue;
            }
            if (op == OP_FUNCTION_END) {
                inFunction = false;
                continue;
            }
            if (!inFunction) {
                continue;
            }
            if (!isCandidateShadingOp(op, words, off, insn.wordCount, glslExtId)) {
                continue;
            }
            int resType = words[off + 1];
            int resId = words[off + 2];
            if (resType <= 0 || resType >= idBound || !float32Types.get(resType)) {
                continue;
            }
            if (resId <= 0 || resId >= idBound || highpOnly.get(resId) || alreadyBlockedDec.get(resId)) {
                continue;
            }
            alreadyBlockedDec.set(resId); // avoid duplicate decorations
            decorateIds.add(resId);
        }

        if (decorateIds.isEmpty()) {
            return words;
        }

        // Splice OpDecorate %id RelaxedPrecision into the annotation section.
        int addedWords = decorateIds.size() * 3;
        int[] out = new int[words.length + addedWords];
        System.arraycopy(words, 0, out, 0, annotationInsertOffset);
        int cursor = annotationInsertOffset;
        int decorateHeader = (3 << 16) | OP_DECORATE;
        for (int targetId : decorateIds) {
            out[cursor++] = decorateHeader;
            out[cursor++] = targetId;
            out[cursor++] = DEC_RELAXED_PRECISION;
        }
        System.arraycopy(words, annotationInsertOffset, out, cursor, words.length - annotationInsertOffset);
        return out;
    }

    private static List<Insn> parseInstructions(int[] words) {
        List<Insn> list = new ArrayList<>(words.length / 4);
        int i = 5;
        while (i < words.length) {
            int header = words[i];
            int wc = header >>> 16;
            int op = header & 0xFFFF;
            if (wc <= 0 || i + wc > words.length) {
                return null;
            }
            list.add(new Insn(i, wc, op));
            i += wc;
        }
        return list;
    }

    private static boolean isPostAnnotationOpcode(int op) {
        // Types (19..39), Constants (41..52), Global Variables (59), Functions (54).
        return (op >= 19 && op <= 39) || (op >= 41 && op <= 52) || op == OP_VARIABLE || op == OP_FUNCTION;
    }

    private static boolean isImageCoordOp(int op) {
        return (op >= OP_IMAGE_SAMPLE_IMPLICIT_LOD && op <= OP_IMAGE_WRITE);
    }

    private static boolean isAlwaysHighpOp(int op) {
        return op == OP_BITCAST
                || op == OP_CONVERT_F_TO_U || op == OP_CONVERT_F_TO_S
                || op == OP_CONVERT_S_TO_F || op == OP_CONVERT_U_TO_F
                || op == OP_MATRIX_TIMES_SCALAR || op == OP_VECTOR_TIMES_MATRIX
                || op == OP_MATRIX_TIMES_VECTOR || op == OP_MATRIX_TIMES_MATRIX
                || op == OP_OUTER_PRODUCT
                || op == OP_F_REM || op == OP_F_MOD
                || (op >= OP_DPDX && op <= OP_FWIDTH_COARSE);
    }

    private static boolean isHighpGlslExtOp(int extOp) {
        // Trig / rounding / fractional / modf ops commonly used for noise, hashing, and tiling.
        return extOp == 1 || extOp == 2 || extOp == 3 // Round, RoundEven, Trunc
                || extOp == 8 || extOp == 9 || extOp == 10 // Floor, Ceil, Fract
                || (extOp >= 13 && extOp <= 25) // Sin..Atan2
                || extOp == 35 || extOp == 36 // Modf, ModfStruct
                || extOp == 51 || extOp == 53; // Frexp, Ldexp
    }

    private static boolean isSafeGlslExtOp(int extOp) {
        return extOp == 4 // FAbs
                || extOp == 26 || extOp == 27 || extOp == 28 || extOp == 29 || extOp == 30 // Pow, Exp, Log, Exp2, Log2
                || extOp == 31 || extOp == 32 // Sqrt, InverseSqrt
                || extOp == 37 || extOp == 40 || extOp == 43 // FMin, FMax, FClamp
                || extOp == 46 || extOp == 49 || extOp == 50 // FMix, SmoothStep, Fma
                || extOp == 66 || extOp == 67 || extOp == 68 || extOp == 69 || extOp == 71; // Length, Distance, Cross, Normalize, Reflect
    }

    private static boolean isCandidateShadingOp(int op, int[] words, int off, int wc, int glslExtId) {
        if (op == OP_EXT_INST) {
            return wc >= 6 && words[off + 3] == glslExtId && isSafeGlslExtOp(words[off + 4]);
        }
        return op == OP_F_NEGATE
                || op == OP_F_ADD || op == OP_F_SUB || op == OP_F_MUL || op == OP_F_DIV
                || op == OP_VECTOR_TIMES_SCALAR || op == OP_DOT
                || op == OP_VECTOR_SHUFFLE
                || op == OP_COMPOSITE_CONSTRUCT
                || op == OP_COMPOSITE_EXTRACT
                || op == OP_COMPOSITE_INSERT
                || op == OP_SELECT;
    }

    private static int[] extractSsaOperands(int op, int[] words, int off, int wc) {
        return switch (op) {
            case OP_EXT_INST -> {
                int n = wc - 5;
                if (n <= 0) yield new int[0];
                int[] arr = new int[n];
                System.arraycopy(words, off + 5, arr, 0, n);
                yield arr;
            }
            case OP_VECTOR_SHUFFLE -> wc >= 5 ? new int[]{words[off + 3], words[off + 4]} : new int[0];
            case OP_COMPOSITE_EXTRACT -> wc >= 4 ? new int[]{words[off + 3]} : new int[0];
            case OP_COMPOSITE_INSERT -> wc >= 5 ? new int[]{words[off + 3], words[off + 4]} : new int[0];
            case OP_SELECT -> wc >= 6 ? new int[]{words[off + 4], words[off + 5]} : new int[0];
            default -> {
                int n = wc - 3;
                if (n <= 0) yield new int[0];
                int[] arr = new int[n];
                System.arraycopy(words, off + 3, arr, 0, n);
                yield arr;
            }
        };
    }

    private static void markId(BitSet set, int id, int idBound) {
        if (id > 0 && id < idBound) {
            set.set(id);
        }
    }

    private static String decodeString(int[] words, int start, int maxWords) {
        byte[] bytes = new byte[maxWords * 4];
        int len = 0;
        for (int i = 0; i < maxWords; i++) {
            int w = words[start + i];
            for (int b = 0; b < 4; b++) {
                byte ch = (byte) ((w >>> (b * 8)) & 0xFF);
                if (ch == 0) {
                    return new String(bytes, 0, len, StandardCharsets.UTF_8);
                }
                bytes[len++] = ch;
            }
        }
        return new String(bytes, 0, len, StandardCharsets.UTF_8);
    }
}
