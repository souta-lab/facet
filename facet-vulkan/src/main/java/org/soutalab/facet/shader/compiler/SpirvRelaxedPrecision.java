package org.soutalab.facet.shader.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SPIR-V relaxed-precision pass for pack fragment modules (ISA-LEVER-INVENTORY
 * candidate #2, route B).
 *
 * <p>On Intel ANV the Complementary fragment shaders fall back to SIMD8 with
 * heavy register spilling (measured 478:1198 and 827:357 spills:fills on UHD
 * 630) because every value is carried as FP32. Both target GPUs expose
 * {@code shaderFloat16}, so this pass marks the fragment arithmetic that is
 * safe at half precision with the SPIR-V {@code RelaxedPrecision} decoration,
 * which is the standard mechanism by which a driver may execute the decorated
 * operations at FP16 and keep their intermediates in packed registers. No
 * storage, interface or constant type changes: values keep their FP32 types
 * at every module boundary, so the transform cannot change what a program
 * reads or writes, only the precision a driver must honour while computing.
 *
 * <p>The design boundary (from the inventory, kept mechanically):
 * <ul>
 *   <li>decorated: fragment-stage floating-point arithmetic whose data flow
 *       is colour / lighting / normal math;</li>
 *   <li>never decorated (protected seeds, and everything derived from them):
 *       the value stored to {@code FragDepth}; loop-carried {@code OpPhi}
 *       results and their update cycles (accumulations such as ray-marching
 *       integrals); matrix loads and values derived from them (positions,
 *       transforms); values derived from {@code FragCoord}; and values
 *       sampled from the depth textures ({@code depthtex*} /
 *       {@code shadowtex*} bindings, whose forward slice reconstructs
 *       positions from depth).</li>
 * </ul>
 *
 * <p>Protection propagates forward through every result-producing
 * instruction, including through function-local variables (a store of a
 * protected value taints the variable, and loads from a tainted variable are
 * protected), and across function boundaries: a protected actual argument
 * at any {@code OpFunctionCall} seeds the callee's corresponding
 * {@code OpFunctionParameter} result, and a protected {@code OpReturnValue}
 * operand protects the result of every call to that function. The walk is
 * iterated to a fixed point, so protection flows through call chains of
 * any depth. Anything the walk cannot classify
 * stays undecorated only when it is not floating-point arithmetic at all;
 * the arithmetic set itself is a fixed opcode list pinned to the SPIR-V
 * grammar numbering, the same doctrine as {@link SpirvClipCullTrim}.
 */
public final class SpirvRelaxedPrecision {

    private SpirvRelaxedPrecision() {
    }

    // Opcodes (SPIR-V grammar numbering).
    private static final int OP_EXT_INST = 12;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_PARAMETER = 55;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_VARIABLE = 59;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_DECORATE = 71;
    private static final int OP_F_CONVERT = 109;
    private static final int OP_F_NEGATE = 127;
    private static final int OP_F_ADD = 128;
    private static final int OP_F_SUB = 129;
    private static final int OP_F_MUL = 130;
    private static final int OP_F_DIV = 131;
    private static final int OP_F_REM = 132;
    private static final int OP_F_MOD = 133;
    private static final int OP_VECTOR_TIMES_SCALAR = 142;
    private static final int OP_MATRIX_TIMES_SCALAR = 143;
    private static final int OP_VECTOR_TIMES_MATRIX = 144;
    private static final int OP_MATRIX_TIMES_VECTOR = 145;
    private static final int OP_MATRIX_TIMES_MATRIX = 146;
    private static final int OP_OUTER_PRODUCT = 147;
    private static final int OP_DOT = 148;
    private static final int OP_SELECT = 169;
    private static final int OP_LABEL = 248;
    private static final int OP_PHI = 245;
    private static final int OP_RETURN_VALUE = 254;

    private static final int DECORATION_RELAXED_PRECISION = 31;
    private static final int DECORATION_BUILT_IN = 11;
    private static final int DECORATION_BINDING = 33;
    private static final int BUILT_IN_FRAG_COORD = 16;
    private static final int BUILT_IN_FRAG_DEPTH = 22;

    /** Floating-point arithmetic whose FP32 result may be relaxed. */
    private static final Set<Integer> ARITHMETIC_OPS = Set.of(
            OP_EXT_INST, OP_F_CONVERT, OP_F_NEGATE, OP_F_ADD, OP_F_SUB, OP_F_MUL,
            OP_F_DIV, OP_F_REM, OP_F_MOD, OP_VECTOR_TIMES_SCALAR,
            OP_MATRIX_TIMES_SCALAR, OP_VECTOR_TIMES_MATRIX, OP_MATRIX_TIMES_VECTOR,
            OP_MATRIX_TIMES_MATRIX, OP_OUTER_PRODUCT, OP_DOT, OP_SELECT, OP_PHI);

    /** Opcodes that open the types/constants/globals section (annotations end before them). */
    private static boolean opensTypesSection(int opcode) {
        return (opcode >= 19 && opcode <= 39)          // OpType*
                || opcode == 41                          // OpConstantTrue/False area start
                || (opcode >= 43 && opcode <= 52)        // constants / spec constants
                || opcode == OP_VARIABLE                 // first global variable
                || opcode == 54;                         // OpFunction (defensive)
    }

    /** The transform outcome: the (possibly rewritten) module and the walk's counts. */
    public record Result(int[] words, int decorated, int protectedIds) {
    }

    /**
     * Decorates the eligible FP32 arithmetic of one fragment module.
     *
     * @param words         the module words (not modified; a copy is returned when changed)
     * @param depthBindings descriptor binding numbers of the depth textures
     *                      ({@code depthtex*} / {@code shadowtex*}) for this program
     * @return the transformed module and counts; the input array is returned
     *         unchanged when nothing is eligible
     */
    public static Result relaxFragment(int[] words, Set<Integer> depthBindings) {
        // Instruction index: offset -> (opcode, wordCount).
        int[] offsets = new int[words.length];
        int insnCount = 0;
        for (int i = 5; i < words.length;) {
            int wc = words[i] >>> 16;
            if (wc == 0) {
                return new Result(words, 0, 0);
            }
            offsets[insnCount++] = i;
            i += wc;
        }

        Map<Integer, Integer> typeOpcode = new HashMap<>();       // type id -> opcode
        Map<Integer, Integer> typeWord2 = new HashMap<>();        // type id -> operand word 2 (width / component type)
        Map<Integer, Integer> bindingOf = new HashMap<>();        // variable id -> binding
        Map<Integer, Integer> builtInOf = new HashMap<>();        // variable id -> built-in
        Set<Integer> alreadyRelaxed = new HashSet<>();
        // Per-instruction scratch, indexed by instruction ordinal.
        int[] opcodes = new int[insnCount];
        for (int n = 0; n < insnCount; n++) {
            int off = offsets[n];
            int opcode = words[off] & 0xFFFF;
            opcodes[n] = opcode;
            int wc = words[off] >>> 16;
            switch (opcode) {
                case 19, 20, 21, OP_TYPE_FLOAT, OP_TYPE_VECTOR, OP_TYPE_MATRIX, 25, 26, 27, 28, 29,
                        30, 31, 32, 33, 34, 35, 36, 37, 38, 39 -> {
                    // OpType*: word 1 is the result (type) id, word 2 its first operand.
                    typeOpcode.put(words[off + 1], opcode);
                    if (wc >= 3) {
                        typeWord2.put(words[off + 1], words[off + 2]);
                    }
                }
                case OP_DECORATE -> {
                    int target = words[off + 1];
                    int decoration = words[off + 2];
                    if (decoration == DECORATION_BINDING && wc >= 4) {
                        bindingOf.put(target, words[off + 3]);
                    } else if (decoration == DECORATION_BUILT_IN && wc >= 4) {
                        builtInOf.put(target, words[off + 3]);
                    } else if (decoration == DECORATION_RELAXED_PRECISION) {
                        alreadyRelaxed.add(target);
                    }
                }
                default -> {
                }
            }
        }

        Set<Integer> depthVars = new HashSet<>();
        Set<Integer> fragCoordVars = new HashSet<>();
        Set<Integer> fragDepthVars = new HashSet<>();
        for (Map.Entry<Integer, Integer> e : bindingOf.entrySet()) {
            if (depthBindings.contains(e.getValue())) {
                depthVars.add(e.getKey());
            }
        }
        for (Map.Entry<Integer, Integer> e : builtInOf.entrySet()) {
            if (e.getValue() == BUILT_IN_FRAG_COORD) {
                fragCoordVars.add(e.getKey());
            } else if (e.getValue() == BUILT_IN_FRAG_DEPTH) {
                fragDepthVars.add(e.getKey());
            }
        }

        // Block label positions (instruction ordinal per label id), for loop-phi detection.
        Map<Integer, Integer> labelOrdinal = new HashMap<>();
        for (int n = 0; n < insnCount; n++) {
            if (opcodes[n] == OP_LABEL) {
                labelOrdinal.put(words[offsets[n] + 1], n);
            }
        }

        // Function structure for the interprocedural edges: ordered parameter
        // ids and OpReturnValue operands per function, plus every call site.
        Map<Integer, List<Integer>> functionParams = new HashMap<>();
        Map<Integer, List<Integer>> functionReturns = new HashMap<>();
        List<int[]> callSites = new ArrayList<>();   // {callee, result, args...}
        int currentFunction = -1;
        for (int n = 0; n < insnCount; n++) {
            int off = offsets[n];
            int wc = words[off] >>> 16;
            switch (opcodes[n]) {
                case OP_FUNCTION -> {
                    currentFunction = words[off + 2];
                    functionParams.put(currentFunction, new ArrayList<>());
                    functionReturns.put(currentFunction, new ArrayList<>());
                }
                case OP_FUNCTION_PARAMETER -> {
                    if (currentFunction >= 0) {
                        functionParams.get(currentFunction).add(words[off + 2]);
                    }
                }
                case OP_RETURN_VALUE -> {
                    if (currentFunction >= 0 && wc >= 2) {
                        functionReturns.get(currentFunction).add(words[off + 1]);
                    }
                }
                case OP_FUNCTION_CALL -> {
                    int[] call = new int[wc - 1];
                    call[0] = words[off + 3];
                    call[1] = words[off + 2];
                    for (int w = off + 4; w < off + wc; w++) {
                        call[w - off - 2] = words[w];
                    }
                    callSites.add(call);
                }
                case OP_FUNCTION_END -> currentFunction = -1;
                default -> {
                }
            }
        }

        Set<Integer> protectedIds = new HashSet<>();
        Set<Integer> taintedVars = new HashSet<>();
        // Seeds.
        int currentLabelOrdinal = -1;
        for (int n = 0; n < insnCount; n++) {
            int off = offsets[n];
            int opcode = opcodes[n];
            if (opcode == OP_LABEL) {
                currentLabelOrdinal = n;
            }
            switch (opcode) {
                case OP_LOAD -> {
                    int resultType = words[off + 1];
                    int pointer = words[off + 3];
                    if (depthVars.contains(pointer) || fragCoordVars.contains(pointer)
                            || typeOpcode.getOrDefault(resultType, -1) == OP_TYPE_MATRIX) {
                        protectedIds.add(words[off + 2]);
                    }
                }
                case OP_STORE -> {
                    if (fragDepthVars.contains(words[off + 1])) {
                        protectedIds.add(words[off + 2]);
                    }
                }
                case OP_PHI -> {
                    // A phi with an incoming parent block that appears after the
                    // phi's own block is a loop header phi: its value is the
                    // loop-carried accumulator, kept at FP32.
                    int wc = words[off] >>> 16;
                    for (int w = off + 4; w < off + wc; w += 2) {
                        Integer parentOrdinal = labelOrdinal.get(words[w]);
                        if (parentOrdinal != null && parentOrdinal > currentLabelOrdinal) {
                            protectedIds.add(words[off + 2]);
                            break;
                        }
                    }
                }
                default -> {
                }
            }
        }

        // Forward propagation to a fixed point, including through local memory.
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int n = 0; n < insnCount; n++) {
                int off = offsets[n];
                int opcode = opcodes[n];
                int wc = words[off] >>> 16;
                if (opcode == OP_STORE) {
                    if (protectedIds.contains(words[off + 2]) && taintedVars.add(words[off + 1])) {
                        changed = true;
                    }
                    continue;
                }
                if (opcode == OP_LOAD && taintedVars.contains(words[off + 3])) {
                    if (protectedIds.add(words[off + 2])) {
                        changed = true;
                    }
                    continue;
                }
                if (!hasResultId(opcode)) {
                    continue;
                }
                int result = words[off + 2];
                if (protectedIds.contains(result)) {
                    continue;
                }
                for (int w = off + 1; w < off + wc; w++) {
                    if (protectedIds.contains(words[w])) {
                        protectedIds.add(result);
                        changed = true;
                        break;
                    }
                }
            }
            // Interprocedural edges: protected actual arguments seed the
            // callee's parameters, and a protected return value protects the
            // result of every call to that function (may-analysis: protection
            // from any one call site or return taints all of them).
            for (int[] call : callSites) {
                List<Integer> params = functionParams.get(call[0]);
                if (params != null) {
                    int argc = Math.min(params.size(), call.length - 2);
                    for (int k = 0; k < argc; k++) {
                        if (protectedIds.contains(call[2 + k]) && protectedIds.add(params.get(k))) {
                            changed = true;
                        }
                    }
                }
                List<Integer> returns = functionReturns.get(call[0]);
                if (returns != null) {
                    for (int returned : returns) {
                        if (protectedIds.contains(returned) && protectedIds.add(call[1])) {
                            changed = true;
                            break;
                        }
                    }
                }
            }
        }

        // Decoration targets.
        Set<Integer> targets = new HashSet<>();
        for (int n = 0; n < insnCount; n++) {
            int off = offsets[n];
            if (!ARITHMETIC_OPS.contains(opcodes[n])) {
                continue;
            }
            int result = words[off + 2];
            if (protectedIds.contains(result) || alreadyRelaxed.contains(result)) {
                continue;
            }
            if (isFloat32ScalarOrVector(words[off + 1], typeOpcode, typeWord2)) {
                targets.add(result);
            }
        }
        if (targets.isEmpty()) {
            return new Result(words, 0, protectedIds.size());
        }

        // Insertion point: end of the annotations section.
        int insertAt = -1;
        for (int n = 0; n < insnCount; n++) {
            if (opensTypesSection(opcodes[n])) {
                insertAt = offsets[n];
                break;
            }
        }
        if (insertAt < 0) {
            return new Result(words, 0, protectedIds.size());
        }
        int[] out = new int[words.length + targets.size() * 3];
        System.arraycopy(words, 0, out, 0, insertAt);
        int p = insertAt;
        for (int target : targets) {
            out[p++] = (3 << 16) | OP_DECORATE;
            out[p++] = target;
            out[p++] = DECORATION_RELAXED_PRECISION;
        }
        System.arraycopy(words, insertAt, out, p, words.length - insertAt);
        return new Result(out, targets.size(), protectedIds.size());
    }

    /** Whether the opcode carries its result id in operand word 2 (type in word 1). */
    private static boolean hasResultId(int opcode) {
        return opcode == OP_LOAD || opcode == OP_VARIABLE || opcode == OP_PHI || opcode == OP_SELECT
                || ARITHMETIC_OPS.contains(opcode)
                || (opcode >= 65 && opcode <= 67)        // access chains
                || opcode == 57                          // OpFunctionCall
                || opcode == 80 || opcode == 81 || opcode == 82 || opcode == 83  // composite ops / copy
                || opcode == 86                          // OpSampledImage
                || (opcode >= 87 && opcode <= 108)       // image sample / fetch / query family
                || opcode == 170;                        // OpVectorShuffle
    }

    private static boolean isFloat32ScalarOrVector(int typeId,
                                                   Map<Integer, Integer> typeOpcode,
                                                   Map<Integer, Integer> typeWord2) {
        Integer opcode = typeOpcode.get(typeId);
        if (opcode == null) {
            return false;
        }
        if (opcode == OP_TYPE_FLOAT) {
            return typeWord2.getOrDefault(typeId, 0) == 32;
        }
        if (opcode == OP_TYPE_VECTOR) {
            Integer component = typeWord2.get(typeId);
            return component != null
                    && typeOpcode.getOrDefault(component, -1) == OP_TYPE_FLOAT
                    && typeWord2.getOrDefault(component, 0) == 32;
        }
        return false;
    }
}
