package org.soutalab.facet.shader.compiler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Type-level FP16 conversion for pack fragment modules (q-facet-v040-0388,
 * the successor of the route-B decoration pass {@link SpirvRelaxedPrecision}).
 *
 * <p>FIX599-2026-12-06 proved the decoration route end to end: the
 * {@code RelaxedPrecision} annotations reach both target drivers (the
 * on/off module hash changes on 43/45 programs) and the frame time does
 * not move at all (RX 1.001x, UHD 0.997x at P50). The recorded interference
 * seat is that a decoration alone never narrows a value: the FP32 register
 * allocation and ALU width stay exactly as they were, and the UHD seat is
 * register pressure (SIMD8 + spills), which a decoration cannot touch.
 *
 * <p>This pass therefore rewrites the eligible subgraph at the type level:
 * eligible FP32 arithmetic results become real {@code OpTypeFloat 16}
 * values, and every crossing between the converted subgraph and the FP32
 * world around it gets an explicit {@code OpFConvert} at the boundary.
 * Register width and ALU width are then forced to half by construction,
 * not requested by annotation.
 *
 * <p>Eligibility is deliberately the same protection discipline as the
 * decoration pass (the analysis below is a self-contained copy of its
 * seeds and fixed-point propagation, kept in step by the shared test
 * fixtures): FragDepth stores, loop-carried phis, matrix loads and their
 * forward slices, FragCoord derivatives and depth-texture
 * ({@code depthtex*} / {@code shadowtex*}) forward slices stay FP32.
 * Beyond protection, a result is converted only when:
 * <ul>
 *   <li>its opcode is in the fixed convertible set (binary/unary FP
 *       arithmetic, {@code OpVectorTimesScalar}, {@code OpDot},
 *       {@code OpSelect}, {@code OpCompositeConstruct},
 *       {@code OpCompositeExtract}); {@code OpExtInst} and matrix ops are
 *       out of the v1 set, as is {@code OpPhi} (a converted value may not
 *       feed a phi at all in v1: a boundary convert cannot be placed on a
 *       phi edge without splitting blocks);</li>
 *   <li>its result type is an FP32 scalar or vector type.</li>
 * </ul>
 *
 * <p>Constants follow their uses: an {@code OpConstant} /
 * {@code OpConstantComposite} is rewritten to the FP16 type only when a
 * converted instruction (or a converted composite) consumes it, with the
 * scalar payload re-encoded as IEEE 754 half bits (round-to-nearest-even).
 * A constant consumed only by FP32 code keeps its FP32 form.
 *
 * <p>The module gains the {@code Float16} capability when anything was
 * converted. The caller must only run this pass on a device created with
 * the {@code shaderFloat16} feature enabled (see
 * {@code Fp16DeviceCap}); the compiler seat gates on exactly that.
 */
public final class SpirvFp16Convert {

    private SpirvFp16Convert() {
    }

    // Opcodes (SPIR-V grammar numbering).
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_COMPOSITE = 44;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_PARAMETER = 55;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_VARIABLE = 59;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_DECORATE = 71;
    private static final int OP_COMPOSITE_CONSTRUCT = 80;
    private static final int OP_COMPOSITE_EXTRACT = 81;
    private static final int OP_F_CONVERT = 109;
    private static final int OP_F_NEGATE = 127;
    private static final int OP_F_ADD = 128;
    private static final int OP_F_SUB = 129;
    private static final int OP_F_MUL = 130;
    private static final int OP_F_DIV = 131;
    private static final int OP_F_REM = 132;
    private static final int OP_F_MOD = 133;
    private static final int OP_VECTOR_TIMES_SCALAR = 142;
    private static final int OP_DOT = 148;
    private static final int OP_SELECT = 169;
    private static final int OP_LABEL = 248;
    private static final int OP_PHI = 245;
    private static final int OP_RETURN_VALUE = 254;

    private static final int CAPABILITY_FLOAT16 = 9;
    private static final int DECORATION_RELAXED_PRECISION = 31;
    private static final int DECORATION_BUILT_IN = 11;
    private static final int DECORATION_BINDING = 33;
    private static final int BUILT_IN_FRAG_COORD = 16;
    private static final int BUILT_IN_FRAG_DEPTH = 22;

    /** Arithmetic that may be rewritten to FP16 result types in v1. */
    private static final Set<Integer> CONVERTIBLE_OPS = Set.of(
            OP_F_NEGATE, OP_F_ADD, OP_F_SUB, OP_F_MUL, OP_F_DIV, OP_F_REM, OP_F_MOD,
            OP_VECTOR_TIMES_SCALAR, OP_DOT, OP_SELECT,
            OP_COMPOSITE_CONSTRUCT, OP_COMPOSITE_EXTRACT);

    /** Opcodes whose result the protection walk propagates through. */
    private static final Set<Integer> PROPAGATION_OPS = Set.of(
            12, OP_F_CONVERT, OP_F_NEGATE, OP_F_ADD, OP_F_SUB, OP_F_MUL, OP_F_DIV,
            OP_F_REM, OP_F_MOD, OP_VECTOR_TIMES_SCALAR, 143, 144, 145, 146, 147,
            OP_DOT, OP_SELECT, OP_PHI);

    /** The transform outcome: the (possibly rewritten) module and the counts. */
    public record Result(int[] words, int converted, int boundaryConverts, int protectedIds) {
    }

    /**
     * Rewrites the eligible FP32 arithmetic of one fragment module to FP16.
     *
     * @param words         the module words (not modified; a copy is returned when changed)
     * @param depthBindings descriptor binding numbers of the depth textures
     *                      ({@code depthtex*} / {@code shadowtex*}) for this program
     * @return the transformed module and counts; the input array is returned
     *         unchanged when nothing is eligible
     */
    public static Result convertFragment(int[] words, Set<Integer> depthBindings) {
        // Split into instructions (each a private copy, header kept aside).
        List<int[]> insns = new ArrayList<>();
        for (int i = 5; i < words.length;) {
            int wc = words[i] >>> 16;
            if (wc == 0 || i + wc > words.length) {
                return new Result(words, 0, 0, 0);
            }
            int[] insn = new int[wc];
            System.arraycopy(words, i, insn, 0, wc);
            insns.add(insn);
            i += wc;
        }

        Map<Integer, Integer> typeOpcode = new HashMap<>();   // type id -> opcode
        Map<Integer, Integer> typeWord2 = new HashMap<>();    // type id -> first operand
        Map<Integer, Integer> typeWord3 = new HashMap<>();    // vector type id -> component count
        Map<Integer, Integer> resultTypeOf = new HashMap<>(); // value id -> result type id
        Map<Integer, int[]> insnByResult = new HashMap<>();   // value id -> instruction
        Map<Integer, Integer> bindingOf = new HashMap<>();
        Map<Integer, Integer> builtInOf = new HashMap<>();
        for (int[] insn : insns) {
            int opcode = insn[0] & 0xFFFF;
            switch (opcode) {
                case 19, 20, 21, OP_TYPE_FLOAT, OP_TYPE_VECTOR, OP_TYPE_MATRIX, 25, 26, 27, 28, 29,
                        30, 31, 32, 33, 34, 35, 36, 37, 38, 39 -> {
                    typeOpcode.put(insn[1], opcode);
                    if (insn.length >= 3) {
                        typeWord2.put(insn[1], insn[2]);
                    }
                    if (opcode == OP_TYPE_VECTOR && insn.length >= 4) {
                        typeWord3.put(insn[1], insn[3]);
                    }
                }
                case OP_DECORATE -> {
                    if (insn.length >= 4 && insn[2] == DECORATION_BINDING) {
                        bindingOf.put(insn[1], insn[3]);
                    } else if (insn.length >= 4 && insn[2] == DECORATION_BUILT_IN) {
                        builtInOf.put(insn[1], insn[3]);
                    }
                }
                default -> {
                }
            }
            if (hasResultId(insn)) {
                resultTypeOf.put(insn[2], insn[1]);
                insnByResult.put(insn[2], insn);
            }
        }

        Set<Integer> protectedIds = computeProtectedIds(insns, depthBindings,
                typeOpcode, bindingOf, builtInOf);

        // Ids consumed as phi incoming values: a converted value may not
        // feed a phi in v1 (no legal spot for the boundary convert).
        Set<Integer> phiConsumed = new HashSet<>();
        for (int[] insn : insns) {
            if ((insn[0] & 0xFFFF) == OP_PHI) {
                for (int w = 3; w + 1 < insn.length; w += 2) {
                    phiConsumed.add(insn[w]);
                }
            }
        }

        // Conversion candidates.
        Set<Integer> converted = new HashSet<>();
        for (int[] insn : insns) {
            int opcode = insn[0] & 0xFFFF;
            if (!CONVERTIBLE_OPS.contains(opcode) || !hasResultId(insn)) {
                continue;
            }
            int result = insn[2];
            if (protectedIds.contains(result) || phiConsumed.contains(result)) {
                continue;
            }
            if (isFloat32ScalarOrVector(insn[1], typeOpcode, typeWord2)) {
                converted.add(result);
            }
        }
        if (converted.isEmpty()) {
            return new Result(words, 0, 0, protectedIds.size());
        }

        // FP16 counterpart types, created on demand. nextId is a one-cell
        // array so the Resolver local class below can allocate ids too.
        int[] nextId = {words[3]};
        Map<Integer, Integer> fp16TypeOf = new HashMap<>();   // f32 type id -> f16 type id
        List<int[]> newTypes = new ArrayList<>();
        Integer fp16Scalar = null;
        for (Map.Entry<Integer, Integer> e : typeOpcode.entrySet()) {
            if (e.getValue() == OP_TYPE_FLOAT && typeWord2.getOrDefault(e.getKey(), 0) == 16) {
                fp16Scalar = e.getKey();
            }
        }
        if (fp16Scalar == null) {
            fp16Scalar = nextId[0]++;
            newTypes.add(new int[]{(3 << 16) | OP_TYPE_FLOAT, fp16Scalar, 16});
        }
        for (int result : converted) {
            int typeId = resultTypeOf.get(result);
            if (fp16TypeOf.containsKey(typeId)) {
                continue;
            }
            if (typeOpcode.getOrDefault(typeId, -1) == OP_TYPE_FLOAT) {
                fp16TypeOf.put(typeId, fp16Scalar);
            } else { // vector of f32
                int vecId = nextId[0]++;
                newTypes.add(new int[]{(4 << 16) | OP_TYPE_VECTOR, vecId, fp16Scalar,
                        typeWord3.get(typeId)});
                fp16TypeOf.put(typeId, vecId);
            }
        }

        // Constants converted on demand (driven by converted consumers).
        Set<Integer> convertedConstants = new HashSet<>();
        // Boundary convert cache per instruction identity is unnecessary:
        // every insertion site is unique to its consuming instruction.
        Map<int[], List<int[]>> insertsBefore = new HashMap<>();
        int boundaryConverts = 0;

        // Helper state for operand resolution, as a small local class via arrays.
        class Resolver {
            /** Returns the id that carries {@code id}'s value at FP16, converting on the way. */
            int toFp16(int id, int[] consumer) {
                if (converted.contains(id) || convertedConstants.contains(id)) {
                    return id;
                }
                int[] def = insnByResult.get(id);
                if (def != null) {
                    int defOpcode = def[0] & 0xFFFF;
                    if (defOpcode == OP_CONSTANT
                            && isFloat32ScalarOrVector(def[1], typeOpcode, typeWord2)) {
                        convertConstant(def);
                        return id;
                    }
                    if (defOpcode == OP_CONSTANT_COMPOSITE
                            && isFloat32ScalarOrVector(def[1], typeOpcode, typeWord2)) {
                        // Components first: each must itself become FP16.
                        for (int w = 3; w < def.length; w++) {
                            toFp16(def[w], def);
                        }
                        convertConstant(def);
                        return id;
                    }
                }
                Integer typeId = resultTypeOf.get(id);
                if (typeId == null || !fp16TypeOf.containsKey(typeId)) {
                    return id; // not an FP32 scalar/vector value: leave alone
                }
                int newId = nextId[0]++;
                int[] conv = {(4 << 16) | OP_F_CONVERT, fp16TypeOf.get(typeId), newId, id};
                insertsBefore.computeIfAbsent(consumer, k -> new ArrayList<>()).add(conv);
                resultTypeOf.put(newId, fp16TypeOf.get(typeId));
                return newId;
            }

            /** Returns the id that carries {@code id}'s (FP16) value back at FP32. */
            int toFp32(int id, int[] consumer) {
                int typeId = resultTypeOf.get(id);
                int newId = nextId[0]++;
                int[] conv = {(4 << 16) | OP_F_CONVERT, typeId, newId, id};
                insertsBefore.computeIfAbsent(consumer, k -> new ArrayList<>()).add(conv);
                resultTypeOf.put(newId, typeId);
                return newId;
            }

            void convertConstant(int[] def) {
                int typeId = def[1];
                def[1] = fp16TypeOf.get(typeId);
                if ((def[0] & 0xFFFF) == OP_CONSTANT) {
                    float f = Float.intBitsToFloat(def[3]);
                    def[3] = floatToHalfBits(f);
                }
                convertedConstants.add(def[2]);
            }
        }
        Resolver resolver = new Resolver();

        // Rewrite converted instructions: result type + FP16 operands.
        for (int[] insn : insns) {
            if (!hasResultId(insn) || !converted.contains(insn[2])) {
                continue;
            }
            insn[1] = fp16TypeOf.get(insn[1]);
            int opcode = insn[0] & 0xFFFF;
            // OpCompositeExtract's trailing operands are literal indices,
            // not ids: only word 3 (the composite) may be rewritten there.
            int lastValueWord = opcode == OP_COMPOSITE_EXTRACT ? 4 : insn.length;
            for (int w = 3; w < lastValueWord; w++) {
                Integer operandType = resultTypeOf.get(insn[w]);
                if (operandType != null && fp16TypeOf.containsKey(operandType)) {
                    insn[w] = resolver.toFp16(insn[w], insn);
                }
            }
        }

        // Rewrite non-converted consumers of converted values: boundary
        // converts back to FP32 at every use site.
        for (int[] insn : insns) {
            int opcode = insn[0] & 0xFFFF;
            if (opcode == OP_PHI) {
                continue; // converted values never feed a phi (candidate rule)
            }
            if (hasResultId(insn) && converted.contains(insn[2])) {
                continue; // the converted instruction itself, already rewritten
            }
            if (opcode == OP_DECORATE || opcode == OP_CAPABILITY || opcode < 54) {
                continue; // header / annotation / type sections carry no value uses
            }
            for (int w = 1; w < insn.length; w++) {
                if (converted.contains(insn[w])) {
                    insn[w] = resolver.toFp32(insn[w], insn);
                    boundaryConverts++;
                }
            }
        }
        int insertedConverts = 0;
        for (List<int[]> list : insertsBefore.values()) {
            insertedConverts += list.size();
        }

        // Strip RelaxedPrecision decorations targeting converted ids
        // (a decoration on an FP16-typed value would be redundant at best).
        insns.removeIf(insn -> (insn[0] & 0xFFFF) == OP_DECORATE
                && insn.length >= 3 && insn[2] == DECORATION_RELAXED_PRECISION
                && converted.contains(insn[1]));

        // Capability: add Float16 unless already declared.
        boolean hasFloat16Cap = false;
        int lastCapabilityIdx = -1;
        int firstTypeIdx = -1;
        int fp32TypeIdx = -1;
        for (int idx = 0; idx < insns.size(); idx++) {
            int opcode = insns.get(idx)[0] & 0xFFFF;
            if (opcode == OP_CAPABILITY) {
                lastCapabilityIdx = idx;
                if (insns.get(idx)[1] == CAPABILITY_FLOAT16) {
                    hasFloat16Cap = true;
                }
            }
            if (firstTypeIdx < 0 && opcode >= 19 && opcode <= 39) {
                firstTypeIdx = idx;
            }
            if (opcode == OP_TYPE_FLOAT && insns.get(idx).length >= 3 && insns.get(idx)[2] == 32) {
                fp32TypeIdx = idx;
            }
        }

        // Assemble: header + capability + new types (after the FP32 float
        // type, else right before the types section) + rewritten insns with
        // their boundary-convert insertions.
        List<int[]> out = new ArrayList<>();
        for (int idx = 0; idx < insns.size(); idx++) {
            int[] insn = insns.get(idx);
            if (!hasFloat16Cap && idx == lastCapabilityIdx) {
                out.add(insn);
                out.add(new int[]{(2 << 16) | OP_CAPABILITY, CAPABILITY_FLOAT16});
                continue;
            }
            List<int[]> pre = insertsBefore.get(insn);
            if (pre != null) {
                out.addAll(pre);
            }
            out.add(insn);
            if (idx == fp32TypeIdx || (fp32TypeIdx < 0 && idx + 1 == firstTypeIdx)) {
                out.addAll(newTypes);
            }
        }
        if (fp32TypeIdx < 0 && firstTypeIdx < 0) {
            return new Result(words, 0, 0, protectedIds.size());
        }

        int total = 0;
        for (int[] insn : out) {
            total += insn.length;
        }
        int[] result = new int[5 + total];
        System.arraycopy(words, 0, result, 0, 5);
        result[3] = nextId[0];
        int p = 5;
        for (int[] insn : out) {
            System.arraycopy(insn, 0, result, p, insn.length);
            p += insn.length;
        }
        return new Result(result, converted.size(),
                insertedConverts, protectedIds.size());
    }

    /** IEEE 754 binary32 -> binary16 bits, round-to-nearest-even. */
    static int floatToHalfBits(float f) {
        int bits = Float.floatToRawIntBits(f);
        int sign = (bits >>> 16) & 0x8000;
        int exp = ((bits >>> 23) & 0xFF) - 112;
        int frac = bits & 0x7FFFFF;
        if (exp >= 32) {
            return sign | 0x7C00 | (frac != 0 ? 0x200 : 0); // Inf / NaN
        }
        if (exp <= 0) {
            if (exp < -10) {
                return sign; // underflow to zero
            }
            frac |= 0x800000;
            int shift = 14 - exp;
            int half = frac >>> shift;
            int rem = frac & ((1 << shift) - 1);
            int halfway = 1 << (shift - 1);
            if (rem > halfway || (rem == halfway && (half & 1) == 1)) {
                half++;
            }
            return sign | half;
        }
        int half = (exp << 10) | (frac >>> 13);
        int rem = frac & 0x1FFF;
        if (rem > 0x1000 || (rem == 0x1000 && (half & 1) == 1)) {
            half++;
        }
        return sign | half;
    }

    private static boolean hasResultId(int[] insn) {
        int opcode = insn[0] & 0xFFFF;
        // Instructions in the types/constants/globals and function sections
        // whose word 1 is a type id and word 2 the result id.
        return opcode == OP_LOAD || opcode == OP_VARIABLE || opcode == OP_PHI || opcode == OP_SELECT
                || opcode == OP_CONSTANT || opcode == OP_CONSTANT_COMPOSITE
                || PROPAGATION_OPS.contains(opcode)
                || (opcode >= 65 && opcode <= 67)
                || opcode == OP_FUNCTION_CALL
                || opcode == 80 || opcode == 81 || opcode == 82 || opcode == 83
                || opcode == 86
                || (opcode >= 87 && opcode <= 108)
                || opcode == 170;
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

    /**
     * The protection analysis, a self-contained copy of
     * {@link SpirvRelaxedPrecision}'s seeds and fixed-point propagation
     * (same doctrine, same seeds; the two passes must agree on what stays
     * FP32, and the shared fixtures in the tests pin that agreement).
     */
    private static Set<Integer> computeProtectedIds(List<int[]> insns, Set<Integer> depthBindings,
                                                    Map<Integer, Integer> typeOpcode,
                                                    Map<Integer, Integer> bindingOf,
                                                    Map<Integer, Integer> builtInOf) {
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

        Map<Integer, Integer> labelOrdinal = new HashMap<>();
        for (int n = 0; n < insns.size(); n++) {
            if ((insns.get(n)[0] & 0xFFFF) == OP_LABEL) {
                labelOrdinal.put(insns.get(n)[1], n);
            }
        }

        Map<Integer, List<Integer>> functionParams = new HashMap<>();
        Map<Integer, List<Integer>> functionReturns = new HashMap<>();
        List<int[]> callSites = new ArrayList<>();
        int currentFunction = -1;
        for (int[] insn : insns) {
            int opcode = insn[0] & 0xFFFF;
            switch (opcode) {
                case OP_FUNCTION -> {
                    currentFunction = insn[2];
                    functionParams.put(currentFunction, new ArrayList<>());
                    functionReturns.put(currentFunction, new ArrayList<>());
                }
                case OP_FUNCTION_PARAMETER -> {
                    if (currentFunction >= 0) {
                        functionParams.get(currentFunction).add(insn[2]);
                    }
                }
                case OP_RETURN_VALUE -> {
                    if (currentFunction >= 0 && insn.length >= 2) {
                        functionReturns.get(currentFunction).add(insn[1]);
                    }
                }
                case OP_FUNCTION_CALL -> {
                    int[] call = new int[insn.length - 1];
                    call[0] = insn[3];
                    call[1] = insn[2];
                    System.arraycopy(insn, 4, call, 2, insn.length - 4);
                    callSites.add(call);
                }
                case OP_FUNCTION_END -> currentFunction = -1;
                default -> {
                }
            }
        }

        Set<Integer> protectedIds = new HashSet<>();
        Set<Integer> taintedVars = new HashSet<>();
        int currentLabelOrdinal = -1;
        for (int n = 0; n < insns.size(); n++) {
            int[] insn = insns.get(n);
            int opcode = insn[0] & 0xFFFF;
            if (opcode == OP_LABEL) {
                currentLabelOrdinal = n;
            }
            switch (opcode) {
                case OP_LOAD -> {
                    int resultType = insn[1];
                    int pointer = insn[3];
                    if (depthVars.contains(pointer) || fragCoordVars.contains(pointer)
                            || typeOpcode.getOrDefault(resultType, -1) == OP_TYPE_MATRIX) {
                        protectedIds.add(insn[2]);
                    }
                }
                case OP_STORE -> {
                    if (fragDepthVars.contains(insn[1])) {
                        protectedIds.add(insn[2]);
                    }
                }
                case OP_PHI -> {
                    // Slice form: (value, parent) pairs start at word 3,
                    // so parent label ids sit at words 4, 6, 8, ...
                    for (int w = 4; w < insn.length; w += 2) {
                        Integer parentOrdinal = labelOrdinal.get(insn[w]);
                        if (parentOrdinal != null && parentOrdinal > currentLabelOrdinal) {
                            protectedIds.add(insn[2]);
                            break;
                        }
                    }
                }
                default -> {
                }
            }
        }

        boolean changed = true;
        while (changed) {
            changed = false;
            for (int[] insn : insns) {
                int opcode = insn[0] & 0xFFFF;
                if (opcode == OP_STORE) {
                    if (protectedIds.contains(insn[2]) && taintedVars.add(insn[1])) {
                        changed = true;
                    }
                    continue;
                }
                if (opcode == OP_LOAD && insn.length >= 4 && taintedVars.contains(insn[3])) {
                    if (protectedIds.add(insn[2])) {
                        changed = true;
                    }
                    continue;
                }
                if (!hasResultId(insn)) {
                    continue;
                }
                int result = insn[2];
                if (protectedIds.contains(result)) {
                    continue;
                }
                for (int w = 1; w < insn.length; w++) {
                    if (protectedIds.contains(insn[w])) {
                        protectedIds.add(result);
                        changed = true;
                        break;
                    }
                }
            }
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
        return protectedIds;
    }
}
