package org.soutalab.facet.shader.compiler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Type-level SPIR-V FP16 lowering pass for pack fragment shaders.
 *
 * <p>Unlike {@code RelaxedPrecision} decorations (which Mesa ANV and RADV ignore
 * during register allocation, keeping all SSA values in 32-bit registers), this pass
 * emits real {@code OpCapability Float16} + {@code OpTypeFloat 16} arithmetic,
 * vectors, constants, {@code OpPhi}s, {@code OpSelect}s, and safe {@code GLSL.std.450}
 * extended instructions, inserting {@code OpFConvert} at FP32/FP16 boundaries.
 *
 * <p>Module interfaces ({@code Input}, {@code Output}, {@code Uniform},
 * {@code PushConstant}, {@code StorageBuffer}, {@code UniformConstant}) remain FP32
 * so pipeline layouts, vertex interfaces, UBO layouts, and framebuffer formats are
 * completely unchanged.
 *
 * <p>Precision-critical data flows remain FP32 via combined backward + forward taint
 * analysis:
 * <ul>
 *   <li>Backward from hard FP32 sinks: texture sampling coordinates/dref/lod/grad/bias,
 *       {@code FragDepth} stores, matrix ops, derivatives ({@code OpDPdx/y/Fwidth}),
 *       bitcasts, float-to-int conversions, and {@code OpQuantizeToF16}.</li>
 *   <li>Forward from hard FP32 sources: {@code FragCoord}, {@code depthtex*} /
 *       {@code shadowtex*} samples, matrix loads/results, out-of-range constants
 *       ({@code |c| > 65000} or {@code 0 < |c| < 1e-4}), and loop-carried header
 *       {@code OpPhi} accumulators. Forward taint stops cleanly at bounded-range
 *       barriers ({@code FClamp}, {@code SmoothStep}, {@code Step}, {@code Fract},
 *       {@code Normalize}) and boolean comparisons so downstream lighting/fog/color
 *       chains still execute in FP16.</li>
 * </ul>
 */
public final class SpirvFloat16Pass {

    private SpirvFloat16Pass() {
    }

    // SPIR-V 1.5 opcodes (decimal).
    private static final int OP_UNDEF = 1;
    private static final int OP_EXT_INST_IMPORT = 11;
    private static final int OP_EXT_INST = 12;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_COMPOSITE = 44;
    private static final int OP_CONSTANT_NULL = 46;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_PARAMETER = 55;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_FUNCTION_CALL = 57;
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
    private static final int OP_COPY_OBJECT = 83;
    private static final int OP_TRANSPOSE = 84;
    private static final int OP_SAMPLED_IMAGE = 86;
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
    private static final int OP_IMAGE = 100;
    private static final int OP_IMAGE_QUERY_LOD = 109;
    private static final int OP_CONVERT_F_TO_U = 109; // Note: QueryLod=109? Wait: ConvertFToU=109, QueryLod=105!
    private static final int OP_CONVERT_F_TO_S = 110;
    private static final int OP_CONVERT_S_TO_F = 111;
    private static final int OP_CONVERT_U_TO_F = 112;
    private static final int OP_F_CONVERT = 115;
    private static final int OP_QUANTIZE_TO_F16 = 116;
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
    private static final int OP_IS_NAN = 156;
    private static final int OP_IS_INF = 157;
    private static final int OP_SELECT = 169;
    private static final int OP_F_ORD_EQUAL = 180;
    private static final int OP_F_UNORD_GREATER_THAN_EQUAL = 191;
    private static final int OP_DPDX = 207;
    private static final int OP_FWIDTH_COARSE = 215;
    private static final int OP_PHI = 245;
    private static final int OP_LOOP_MERGE = 246;
    private static final int OP_SELECTION_MERGE = 247;
    private static final int OP_LABEL = 248;
    private static final int OP_BRANCH = 249;
    private static final int OP_BRANCH_CONDITIONAL = 250;
    private static final int OP_SWITCH = 251;
    private static final int OP_KILL = 252;
    private static final int OP_RETURN = 253;
    private static final int OP_RETURN_VALUE = 254;
    private static final int OP_UNREACHABLE = 255;

    private static final int CAPABILITY_FLOAT16 = 9;
    private static final int DECORATION_RELAXED_PRECISION = 0;
    private static final int DECORATION_BUILT_IN = 11;
    private static final int DECORATION_BINDING = 33;
    private static final int BUILT_IN_POSITION = 0;
    private static final int BUILT_IN_FRAG_COORD = 15;
    private static final int BUILT_IN_FRAG_DEPTH = 22;

    // GLSL.std.450 instruction numbers.
    private static final int GLSL_ROUND = 1;
    private static final int GLSL_ROUND_EVEN = 2;
    private static final int GLSL_TRUNC = 3;
    private static final int GLSL_FABS = 4;
    private static final int GLSL_FSIGN = 6;
    private static final int GLSL_FLOOR = 8;
    private static final int GLSL_CEIL = 9;
    private static final int GLSL_FRACT = 10;
    private static final int GLSL_RADIANS = 11;
    private static final int GLSL_DEGREES = 12;
    private static final int GLSL_SQRT = 31;
    private static final int GLSL_INVERSE_SQRT = 32;
    private static final int GLSL_FMIN = 37;
    private static final int GLSL_FMAX = 40;
    private static final int GLSL_FCLAMP = 43;
    private static final int GLSL_FMIX = 46;
    private static final int GLSL_STEP = 48;
    private static final int GLSL_SMOOTHSTEP = 49;
    private static final int GLSL_FMA = 50;
    private static final int GLSL_CROSS = 68;
    private static final int GLSL_NORMALIZE = 69;
    private static final int GLSL_FACE_FORWARD = 70;
    private static final int GLSL_REFLECT = 71;
    private static final int GLSL_REFRACT = 72;
    private static final int GLSL_NMIN = 79;
    private static final int GLSL_NMAX = 80;
    private static final int GLSL_NCLAMP = 81;

    private static final float HALF_MIN_SAFE = 1.0e-4f;
    private static final float HALF_MAX_SAFE = 65000.0f;

    /** Result of lowering one fragment SPIR-V module. */
    public record Result(int[] words, int loweredIds, int fconvertsEmitted, int protectedIds) {
    }

    /**
     * Lowers precision-safe FP32 SSA values in a fragment SPIR-V module to {@code OpTypeFloat 16}.
     *
     * @param words         input SPIR-V module words (not mutated)
     * @param depthBindings descriptor binding indices for {@code depthtex*} / {@code shadowtex*}
     * @return transformed module and statistics; returns {@code words} unchanged if nothing is lowered
     */
    public static Result lowerFragment(int[] words, Set<Integer> depthBindings) {
        if (words == null || words.length < 5 || words[0] != 0x07230203) {
            return new Result(words, 0, 0, 0);
        }
        int bound = words[3];
        if (bound <= 0 || bound > 10_000_000) {
            return new Result(words, 0, 0, 0);
        }

        // Slice instructions.
        List<int[]> insns = new ArrayList<>(words.length / 4);
        for (int i = 5; i < words.length; ) {
            int wc = words[i] >>> 16;
            if (wc == 0 || i + wc > words.length) {
                return new Result(words, 0, 0, 0);
            }
            insns.add(Arrays.copyOfRange(words, i, i + wc));
            i += wc;
        }
        int nInsns = insns.size();

        // Pass 1: Index types, constants, decorations, extinst import, CFG, def-use.
        int[] defInsn = new int[bound];
        Arrays.fill(defInsn, -1);
        int[] resultType = new int[bound];
        int[] typeOp = new int[bound];
        int[] floatWidth = new int[bound];
        int[] vecElemType = new int[bound];
        int[] vecCount = new int[bound];
        int[] ptrPointee = new int[bound];
        int[] ptrStorageClass = new int[bound];
        Arrays.fill(ptrStorageClass, -1);

        boolean hasFloat16Cap = false;
        int glslExtId = -1;
        int existingF16Scalar = -1;
        int[] existingF16Vec = new int[5];
        Arrays.fill(existingF16Vec, -1);
        int f32ScalarType = -1;
        int[] f32VecType = new int[5];
        Arrays.fill(f32VecType, -1);

        Map<Integer, Integer> bindingOf = new HashMap<>();
        Map<Integer, Integer> builtInOf = new HashMap<>();
        boolean[] isConstant = new boolean[bound];
        boolean[] isHalfSafeConst = new boolean[bound];
        float[] scalarConstVal = new float[bound];

        int lastCapIdx = -1;
        int lastTypeIdx = -1;
        int firstFuncIdx = -1;

        for (int i = 0; i < nInsns; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            int wc = ins.length;
            if (op == OP_CAPABILITY) {
                lastCapIdx = i;
                if (wc >= 2 && ins[1] == CAPABILITY_FLOAT16) {
                    hasFloat16Cap = true;
                }
            } else if (op == OP_EXT_INST_IMPORT && wc >= 3) {
                if ("GLSL.std.450".equals(decodeLiteralString(ins, 2))) {
                    glslExtId = ins[1];
                }
            } else if (op >= 19 && op <= 39) {
                lastTypeIdx = i;
                int tid = ins[1];
                if (tid < bound) {
                    typeOp[tid] = op;
                    defInsn[tid] = i;
                    if (op == OP_TYPE_FLOAT && wc >= 3) {
                        floatWidth[tid] = ins[2];
                        if (ins[2] == 16) existingF16Scalar = tid;
                        if (ins[2] == 32) f32ScalarType = tid;
                    } else if (op == OP_TYPE_VECTOR && wc >= 4) {
                        vecElemType[tid] = ins[2];
                        vecCount[tid] = ins[3];
                    } else if (op == OP_TYPE_POINTER && wc >= 4) {
                        ptrStorageClass[tid] = ins[2];
                        ptrPointee[tid] = ins[3];
                    }
                }
            } else if (op == OP_DECORATE && wc >= 3) {
                int target = ins[1];
                int dec = ins[2];
                if (dec == DECORATION_BINDING && wc >= 4) {
                    bindingOf.put(target, ins[3]);
                } else if (dec == DECORATION_BUILT_IN && wc >= 4) {
                    builtInOf.put(target, ins[3]);
                }
            } else if (op == OP_FUNCTION && firstFuncIdx < 0) {
                firstFuncIdx = i;
            }

            int resIdx = resultIdWordIndex(op);
            if (resIdx >= 0 && resIdx < wc) {
                int rid = ins[resIdx];
                if (rid > 0 && rid < bound) {
                    defInsn[rid] = i;
                    if (resIdx == 2) {
                        resultType[rid] = ins[1];
                    }
                }
            }
        }

        if (f32ScalarType < 0 || firstFuncIdx < 0) {
            return new Result(words, 0, 0, 0);
        }

        // Resolve f32 and existing f16 vector types.
        for (int tid = 1; tid < bound; tid++) {
            if (typeOp[tid] == OP_TYPE_VECTOR) {
                int elem = vecElemType[tid];
                int cnt = vecCount[tid];
                if (cnt >= 2 && cnt <= 4) {
                    if (elem == f32ScalarType) f32VecType[cnt] = tid;
                    if (existingF16Scalar > 0 && elem == existingF16Scalar) existingF16Vec[cnt] = tid;
                }
            }
        }

        // Classify constants for half-safety.
        for (int i = 0; i < firstFuncIdx; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            if (op == OP_CONSTANT && ins.length == 4) {
                int tid = ins[1];
                int id = ins[2];
                isConstant[id] = true;
                if (tid == f32ScalarType) {
                    float f = Float.intBitsToFloat(ins[3]);
                    scalarConstVal[id] = f;
                    isHalfSafeConst[id] = isHalfSafe(f);
                }
            } else if (op == OP_CONSTANT_COMPOSITE && ins.length >= 4) {
                int tid = ins[1];
                int id = ins[2];
                isConstant[id] = true;
                if (isF32Vec(tid, f32VecType)) {
                    boolean allSafe = true;
                    for (int w = 3; w < ins.length; w++) {
                        if (!isHalfSafeConst[ins[w]]) {
                            allSafe = false;
                            break;
                        }
                    }
                    isHalfSafeConst[id] = allSafe;
                }
            } else if (op == OP_CONSTANT_NULL || op == OP_UNDEF) {
                int tid = ins[1];
                int id = ins[2];
                isConstant[id] = true;
                if (f32Width(tid, f32ScalarType, f32VecType) > 0) {
                    isHalfSafeConst[id] = true;
                }
            }
        }

        // Build CFG block mapping, loop header set, and def-use lists for function bodies.
        int[] blockOfInsn = new int[nInsns];
        Map<Integer, Integer> blockStartIdx = new HashMap<>();
        Map<Integer, Integer> blockInsertBeforeTermIdx = new HashMap<>();
        Set<Integer> loopHeaders = new HashSet<>();
        @SuppressWarnings("unchecked")
        List<Integer>[] uses = new List[bound];

        int curBlock = -1;
        for (int i = firstFuncIdx; i < nInsns; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            if (op == OP_LABEL) {
                curBlock = ins[1];
                blockStartIdx.put(curBlock, i);
            } else if (op == OP_FUNCTION_END) {
                curBlock = -1;
            }
            blockOfInsn[i] = curBlock;
            if (op == OP_LOOP_MERGE && curBlock > 0) {
                loopHeaders.add(curBlock);
                blockInsertBeforeTermIdx.putIfAbsent(curBlock, i);
            } else if (op == OP_SELECTION_MERGE && curBlock > 0) {
                blockInsertBeforeTermIdx.putIfAbsent(curBlock, i);
            } else if (isTerminator(op) && curBlock > 0) {
                blockInsertBeforeTermIdx.putIfAbsent(curBlock, i);
            }
            // Record ID operand uses.
            final int instIdx = i;
            forEachIdOperand(ins, op, (opId) -> {
                if (opId > 0 && opId < bound) {
                    List<Integer> list = uses[opId];
                    if (list == null) {
                        list = new ArrayList<>(4);
                        uses[opId] = list;
                    }
                    list.add(instIdx);
                }
            });
        }

        // Identify depth/shadow sampler vars and built-in vars.
        Set<Integer> depthVars = new HashSet<>();
        Set<Integer> fragCoordVars = new HashSet<>();
        Set<Integer> fragDepthVars = new HashSet<>();
        Set<Integer> posVars = new HashSet<>();
        for (Map.Entry<Integer, Integer> e : bindingOf.entrySet()) {
            if (depthBindings != null && depthBindings.contains(e.getValue())) {
                depthVars.add(e.getKey());
            }
        }
        for (Map.Entry<Integer, Integer> e : builtInOf.entrySet()) {
            int b = e.getValue();
            if (b == BUILT_IN_FRAG_COORD) fragCoordVars.add(e.getKey());
            else if (b == BUILT_IN_FRAG_DEPTH) fragDepthVars.add(e.getKey());
            else if (b == BUILT_IN_POSITION) posVars.add(e.getKey());
        }

        // Pass 2: Precision classification.
        boolean[] fp32Protected = new boolean[bound];
        ArrayDeque<Integer> bwdQueue = new ArrayDeque<>();
        ArrayDeque<Integer> fwdQueue = new ArrayDeque<>();

        // Seed protected sources & sinks.
        for (int i = firstFuncIdx; i < nInsns; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            switch (op) {
                case OP_LOAD -> {
                    int ptr = ins[3];
                    int rid = ins[2];
                    int rty = ins[1];
                    if (depthVars.contains(ptr) || fragCoordVars.contains(ptr) || posVars.contains(ptr)
                            || typeOp[rty] == OP_TYPE_MATRIX) {
                        markQueue(rid, fp32Protected, fwdQueue);
                    }
                }
                case OP_STORE -> {
                    int ptr = ins[1];
                    int val = ins[2];
                    if (fragDepthVars.contains(ptr) || posVars.contains(ptr)) {
                        markQueue(val, fp32Protected, bwdQueue);
                    }
                }
                case OP_IMAGE_SAMPLE_IMPLICIT_LOD, OP_IMAGE_SAMPLE_EXPLICIT_LOD,
                        OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD,
                        OP_IMAGE_SAMPLE_PROJ_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_EXPLICIT_LOD,
                        OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD,
                        OP_IMAGE_FETCH, OP_IMAGE_GATHER, OP_IMAGE_DREF_GATHER, OP_IMAGE_READ -> {
                    // Coordinate & Dref & optional image operands must stay FP32 (backward).
                    for (int w = 4; w < ins.length; w++) {
                        // Skip ImageOperands bitmask word for explicit/implicit sample ops
                        if (isImageOperandsMaskWord(op, w)) continue;
                        int oid = ins[w];
                        if (oid > 0 && oid < bound && !isConstant[oid]) {
                            markQueue(oid, fp32Protected, bwdQueue);
                        }
                    }
                    // If sampled image traces to a depth/shadow sampler, result is FP32 (forward).
                    if (tracesToDepthVar(ins[3], defInsn, insns, depthVars, 0)) {
                        markQueue(ins[2], fp32Protected, fwdQueue);
                    }
                }
                case OP_IMAGE_WRITE -> {
                    for (int w = 2; w < ins.length; w++) {
                        int oid = ins[w];
                        if (oid > 0 && oid < bound && !isConstant[oid]) {
                            markQueue(oid, fp32Protected, bwdQueue);
                        }
                    }
                }
                case OP_MATRIX_TIMES_SCALAR, OP_VECTOR_TIMES_MATRIX, OP_MATRIX_TIMES_VECTOR,
                        OP_MATRIX_TIMES_MATRIX, OP_OUTER_PRODUCT, OP_TRANSPOSE -> {
                    markQueue(ins[2], fp32Protected, fwdQueue);
                    for (int w = 3; w < ins.length; w++) {
                        markQueue(ins[w], fp32Protected, bwdQueue);
                    }
                }
                case OP_DPDX, 208, 209, 210, 211, 212, 213, 214, OP_FWIDTH_COARSE,
                        OP_BITCAST, OP_QUANTIZE_TO_F16, OP_CONVERT_F_TO_U, OP_CONVERT_F_TO_S -> {
                    markQueue(ins[2], fp32Protected, fwdQueue);
                    if (ins.length >= 4) {
                        markQueue(ins[3], fp32Protected, bwdQueue);
                    }
                }
                case OP_CONVERT_S_TO_F, OP_CONVERT_U_TO_F -> {
                    markQueue(ins[2], fp32Protected, fwdQueue);
                }
                case OP_PHI -> {
                    // Protect loop-header OpPhi (raymarch positions & loop accumulators).
                    int blk = blockOfInsn[i];
                    if (loopHeaders.contains(blk)) {
                        markQueue(ins[2], fp32Protected, fwdQueue);
                        markQueue(ins[2], fp32Protected, bwdQueue);
                    }
                }
                case OP_EXT_INST -> {
                    if (ins[3] == glslExtId) {
                        int extOp = ins[4];
                        if (!isTier1GlslFp16(extOp)) {
                            // Keep Tier-2/Tier-3 GLSL.std.450 ops (Pow, Exp, Log, Sin, Cos,
                            // Length, Distance, Normalize, etc.) themselves in FP32 to prevent
                            // overflow/underflow/banding, without forward-tainting downstream
                            // color/lighting chains back to FP32.
                            fp32Protected[ins[2]] = true;
                        }
                    }
                }
                default -> {
                }
            }
            // Out-of-range constants protect their direct consumers.
            int resIdx = resultIdWordIndex(op);
            if (resIdx == 2 && f32Width(ins[1], f32ScalarType, f32VecType) > 0) {
                boolean hasUnsafeConst = false;
                for (int w = 3; w < ins.length; w++) {
                    int oid = ins[w];
                    if (oid > 0 && oid < bound && isConstant[oid] && !isHalfSafeConst[oid]
                            && f32Width(resultType[oid], f32ScalarType, f32VecType) > 0) {
                        hasUnsafeConst = true;
                        break;
                    }
                }
                if (hasUnsafeConst) {
                    markQueue(ins[2], fp32Protected, fwdQueue);
                }
            }
        }

        // Backward propagation from hard FP32 sinks (coordinates, FragDepth, matrices, derivatives).
        final int finalF32Scalar = f32ScalarType;
        while (!bwdQueue.isEmpty()) {
            int id = bwdQueue.poll();
            int di = defInsn[id];
            if (di < firstFuncIdx) continue;
            int[] ins = insns.get(di);
            int op = ins[0] & 0xFFFF;
            // Stop backward propagation at loads from inputs/textures/uniforms (they are already FP32).
            if (op == OP_LOAD || isImageSampleOp(op)) continue;
            forEachIdOperand(ins, op, (oid) -> {
                if (oid > 0 && oid < bound && !isConstant[oid]
                        && f32Width(resultType[oid], finalF32Scalar, f32VecType) > 0) {
                    markQueue(oid, fp32Protected, bwdQueue);
                }
            });
        }

        // Forward propagation from hard FP32 sources (depth, FragCoord, matrices, loop phis).
        // Stops at range-clamping barriers (FClamp, SmoothStep, Step, Fract, Normalize) and bool comparisons.
        while (!fwdQueue.isEmpty()) {
            int id = fwdQueue.poll();
            List<Integer> useList = uses[id];
            if (useList == null) continue;
            for (int ui : useList) {
                int[] ins = insns.get(ui);
                int op = ins[0] & 0xFFFF;
                int resIdx = resultIdWordIndex(op);
                if (resIdx != 2) continue;
                int rid = ins[2];
                if (rid <= 0 || rid >= bound) continue;
                if (f32Width(ins[1], f32ScalarType, f32VecType) == 0) continue; // bool/int breaks taint!
                if (op == OP_EXT_INST && ins[3] == glslExtId && isRangeBarrierGlsl(ins[4])) {
                    continue; // Clamped/normalized output is bounded -> safe for FP16 downstream!
                }
                markQueue(rid, fp32Protected, fwdQueue);
            }
        }

        // Classify eligible SSA IDs to lower to FP16.
        boolean[] isFp16 = new boolean[bound];
        int loweredCount = 0;
        for (int i = firstFuncIdx; i < nInsns; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            if (resultIdWordIndex(op) != 2) continue;
            int rid = ins[2];
            int rty = ins[1];
            if (rid <= 0 || rid >= bound || fp32Protected[rid]) continue;
            if (f32Width(rty, f32ScalarType, f32VecType) == 0) continue;
            if (isEligibleForFp16(ins, op, glslExtId, resultType, f32ScalarType, f32VecType)) {
                isFp16[rid] = true;
                loweredCount++;
            }
        }

        // Fixed-point refinement for CompositeExtract / CompositeInsert:
        // Only lower OpCompositeExtract if its source composite is FP16 (otherwise extracting
        // from FP32 struct/array/vec4 is invalid or wasteful).
        // Only lower OpCompositeInsert if its base composite is FP16.
        boolean refined = true;
        while (refined) {
            refined = false;
            for (int i = firstFuncIdx; i < nInsns; i++) {
                int[] ins = insns.get(i);
                int op = ins[0] & 0xFFFF;
                if (op == OP_COMPOSITE_EXTRACT) {
                    int rid = ins[2];
                    if (isFp16[rid]) {
                        int src = ins[3];
                        if (!isFp16[src] && !(isConstant[src] && isHalfSafeConst[src])) {
                            isFp16[rid] = false;
                            loweredCount--;
                            refined = true;
                        }
                    }
                } else if (op == OP_COMPOSITE_INSERT) {
                    int rid = ins[2];
                    if (isFp16[rid]) {
                        int comp = ins[4];
                        if (!isFp16[comp] && !(isConstant[comp] && isHalfSafeConst[comp])) {
                            isFp16[rid] = false;
                            loweredCount--;
                            refined = true;
                        }
                    }
                }
            }
        }

        if (loweredCount == 0) {
            int protCount = 0;
            for (boolean b : fp32Protected) if (b) protCount++;
            return new Result(words, 0, 0, protCount);
        }

        // Pass 3: Emit rewritten SPIR-V.
        int[] nextIdBox = { bound };
        List<int[]> newTypes = new ArrayList<>();
        List<int[]> newConstants = new ArrayList<>();

        int f16Scalar = existingF16Scalar;
        if (f16Scalar < 0) {
            f16Scalar = nextIdBox[0]++;
            newTypes.add(new int[]{ (3 << 16) | OP_TYPE_FLOAT, f16Scalar, 16 });
        }
        int[] f16Vec = Arrays.copyOf(existingF16Vec, 5);
        int finalF16Scalar = f16Scalar;

        // Constant synthesis caches.
        Map<Integer, Integer> f16ScalarConstCache = new HashMap<>(); // halfBits -> id
        Map<String, Integer> f16CompConstCache = new HashMap<>();    // key -> id
        Map<Integer, Integer> f16NullConstCache = new HashMap<>();   // f16TypeId -> id
        Map<Integer, Integer> f16UndefCache = new HashMap<>();       // f16TypeId -> id

        // Pre-plan predecessor-block OpFConvert insertions for OpPhi instructions.
        // predBlockId -> list of int[] (OpFConvert instructions to insert before terminator)
        Map<Integer, List<int[]>> predInsertions = new HashMap<>();
        // predBlockId -> (srcId + (toF16 ? bound : 0)) -> convertedId
        Map<Integer, Map<Long, Integer>> predConvCache = new HashMap<>();
        // Rewritten OpPhi instructions keyed by instruction index.
        Map<Integer, int[]> rewrittenPhis = new HashMap<>();
        int[] fconvertCounter = { 0 };

        for (int i = firstFuncIdx; i < nInsns; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            if (op != OP_PHI) continue;
            int rid = ins[2];
            int w = f32Width(ins[1], f32ScalarType, f32VecType);
            if (w == 0) continue;
            boolean phiIsFp16 = isFp16[rid];
            int[] outPhi = Arrays.copyOf(ins, ins.length);
            if (phiIsFp16) {
                outPhi[1] = getOrCreateF16Type(w, finalF16Scalar, f16Vec, nextIdBox, newTypes);
            }
            for (int k = 3; k + 1 < ins.length; k += 2) {
                int valId = ins[k];
                int predBlock = ins[k + 1];
                boolean valIsFp16 = isFp16[valId];
                if (phiIsFp16 && !valIsFp16) {
                    if (isConstant[valId] && isHalfSafeConst[valId]) {
                        outPhi[k] = getOrCreateF16Constant(valId, defInsn, insns, f32ScalarType, f32VecType,
                                finalF16Scalar, f16Vec, nextIdBox, newTypes, newConstants,
                                f16ScalarConstCache, f16CompConstCache, f16NullConstCache, f16UndefCache);
                    } else {
                        int dstType = getOrCreateF16Type(w, finalF16Scalar, f16Vec, nextIdBox, newTypes);
                        outPhi[k] = getOrEmitPredConvert(predBlock, valId, dstType, true,
                                predInsertions, predConvCache, nextIdBox, fconvertCounter);
                    }
                } else if (!phiIsFp16 && valIsFp16) {
                    int dstType = ins[1];
                    outPhi[k] = getOrEmitPredConvert(predBlock, valId, dstType, false,
                            predInsertions, predConvCache, nextIdBox, fconvertCounter);
                }
            }
            rewrittenPhis.put(i, outPhi);
        }

        // Emit body instructions block-by-block with per-block OpFConvert cache.
        List<int[]> bodyOut = new ArrayList<>(nInsns - firstFuncIdx + 1024);
        Map<Integer, Integer> blockToF16 = new HashMap<>();
        Map<Integer, Integer> blockToF32 = new HashMap<>();
        int emitBlock = -1;

        for (int i = firstFuncIdx; i < nInsns; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            if (op == OP_LABEL) {
                emitBlock = ins[1];
                blockToF16.clear();
                blockToF32.clear();
                bodyOut.add(ins);
                continue;
            }
            // Insert any predecessor OpFConverts right before merge/terminator of this block.
            if (emitBlock > 0) {
                Integer insertIdx = blockInsertBeforeTermIdx.get(emitBlock);
                if (insertIdx != null && insertIdx == i) {
                    List<int[]> pending = predInsertions.get(emitBlock);
                    if (pending != null) {
                        bodyOut.addAll(pending);
                    }
                }
            }

            if (op == OP_PHI) {
                int[] rew = rewrittenPhis.get(i);
                bodyOut.add(rew != null ? rew : ins);
                continue;
            }

            int resIdx = resultIdWordIndex(op);
            int rid = (resIdx == 2) ? ins[2] : -1;
            boolean instIsFp16 = (rid > 0 && rid < bound && isFp16[rid]);

            // Special case: floating-point comparisons can execute in FP16 if both operands are FP16
            // (or one is FP16 and the other is a half-safe constant).
            if (isFloatCompareOp(op) && ins.length == 5) {
                int a = ins[3], b = ins[4];
                boolean a16 = isFp16[a], b16 = isFp16[b];
                boolean canCmp16 = (a16 && b16)
                        || (a16 && isConstant[b] && isHalfSafeConst[b])
                        || (b16 && isConstant[a] && isHalfSafeConst[a]);
                int[] out = Arrays.copyOf(ins, ins.length);
                if (canCmp16) {
                    out[3] = a16 ? a : getOrCreateF16Constant(a, defInsn, insns, f32ScalarType, f32VecType,
                            finalF16Scalar, f16Vec, nextIdBox, newTypes, newConstants,
                            f16ScalarConstCache, f16CompConstCache, f16NullConstCache, f16UndefCache);
                    out[4] = b16 ? b : getOrCreateF16Constant(b, defInsn, insns, f32ScalarType, f32VecType,
                            finalF16Scalar, f16Vec, nextIdBox, newTypes, newConstants,
                            f16ScalarConstCache, f16CompConstCache, f16NullConstCache, f16UndefCache);
                } else {
                    if (a16) {
                        out[3] = getOrEmitBlockConvert(a, resultType[a], false, blockToF16, blockToF32,
                                bodyOut, nextIdBox, fconvertCounter);
                    }
                    if (b16) {
                        out[4] = getOrEmitBlockConvert(b, resultType[b], false, blockToF16, blockToF32,
                                bodyOut, nextIdBox, fconvertCounter);
                    }
                }
                bodyOut.add(out);
                continue;
            }

            if (instIsFp16) {
                int[] out = Arrays.copyOf(ins, ins.length);
                int w = f32Width(ins[1], f32ScalarType, f32VecType);
                out[1] = getOrCreateF16Type(w, finalF16Scalar, f16Vec, nextIdBox, newTypes);

                // Convert any FP32 float operands of this FP16 instruction to FP16.
                int startW = (op == OP_EXT_INST) ? 5 : 3;
                int endW = operandIdEndWord(ins, op);
                for (int k = startW; k < endW; k++) {
                    if (op == OP_SELECT && k == 3) continue; // condition is bool/bvec
                    int oid = ins[k];
                    if (oid <= 0 || oid >= bound) continue;
                    int ow = f32Width(resultType[oid], f32ScalarType, f32VecType);
                    if (ow == 0) continue; // non-float operand
                    if (!isFp16[oid]) {
                        if (isConstant[oid] && isHalfSafeConst[oid]) {
                            out[k] = getOrCreateF16Constant(oid, defInsn, insns, f32ScalarType, f32VecType,
                                    finalF16Scalar, f16Vec, nextIdBox, newTypes, newConstants,
                                    f16ScalarConstCache, f16CompConstCache, f16NullConstCache, f16UndefCache);
                        } else {
                            int dstTy = getOrCreateF16Type(ow, finalF16Scalar, f16Vec, nextIdBox, newTypes);
                            out[k] = getOrEmitBlockConvert(oid, dstTy, true, blockToF16, blockToF32,
                                    bodyOut, nextIdBox, fconvertCounter);
                        }
                    }
                }
                bodyOut.add(out);
            } else {
                // FP32 instruction: promote any FP16 operand back to FP32 via OpFConvert.
                int[] out = null;
                int startW = operandIdStartWord(op);
                int endW = operandIdEndWord(ins, op);
                for (int k = startW; k < endW; k++) {
                    if (isImageOperandsMaskWord(op, k)) continue;
                    int oid = ins[k];
                    if (oid > 0 && oid < bound && isFp16[oid]) {
                        if (out == null) out = Arrays.copyOf(ins, ins.length);
                        out[k] = getOrEmitBlockConvert(oid, resultType[oid], false, blockToF16, blockToF32,
                                bodyOut, nextIdBox, fconvertCounter);
                    }
                }
                bodyOut.add(out != null ? out : ins);
            }
        }

        // Assemble final SPIR-V word array.
        List<int[]> finalInsns = new ArrayList<>(firstFuncIdx + newTypes.size() + newConstants.size() + bodyOut.size() + 2);
        for (int i = 0; i < firstFuncIdx; i++) {
            int[] ins = insns.get(i);
            int op = ins[0] & 0xFFFF;
            // Strip RelaxedPrecision decoration from lowered FP16 IDs.
            if (op == OP_DECORATE && ins.length == 3 && ins[2] == DECORATION_RELAXED_PRECISION
                    && ins[1] > 0 && ins[1] < bound && isFp16[ins[1]]) {
                continue;
            }
            finalInsns.add(ins);
            if (!hasFloat16Cap && i == lastCapIdx) {
                finalInsns.add(new int[]{ (2 << 16) | OP_CAPABILITY, CAPABILITY_FLOAT16 });
            }
            if (i == lastTypeIdx) {
                finalInsns.addAll(newTypes);
            }
        }
        finalInsns.addAll(newConstants);
        finalInsns.addAll(bodyOut);

        int totalWords = 5;
        for (int[] ins : finalInsns) totalWords += ins.length;
        int[] outWords = new int[totalWords];
        System.arraycopy(words, 0, outWords, 0, 5);
        outWords[3] = nextIdBox[0]; // Updated Bound
        int pos = 5;
        for (int[] ins : finalInsns) {
            System.arraycopy(ins, 0, outWords, pos, ins.length);
            pos += ins.length;
        }

        int protCount = 0;
        for (boolean b : fp32Protected) if (b) protCount++;
        return new Result(outWords, loweredCount, fconvertCounter[0], protCount);
    }

    private static boolean isHalfSafe(float f) {
        if (!Float.isFinite(f)) return false;
        if (f == 0.0f) return true;
        float a = Math.abs(f);
        return a >= HALF_MIN_SAFE && a <= HALF_MAX_SAFE;
    }

    static int floatToHalfBits(float f) {
        int bits = Float.floatToRawIntBits(f);
        int sign = (bits >>> 16) & 0x8000;
        int exp = ((bits >>> 23) & 0xFF) - 127;
        int mant = bits & 0x7FFFFF;
        if (exp == 128) return sign | 0x7C00 | (mant != 0 ? 0x0200 : 0);
        if (exp > 15) return sign | 0x7C00;
        if (exp < -14) {
            int shift = -14 - exp;
            if (shift > 24) return sign;
            int m = 0x800000 | mant;
            int half = m >>> (shift + 13);
            int rem = m & ((1 << (shift + 13)) - 1);
            int mid = 1 << (shift + 12);
            if (rem > mid || (rem == mid && (half & 1) != 0)) half++;
            return sign | half;
        }
        int halfExp = (exp + 15) << 10;
        int halfMant = mant >>> 13;
        int rem = mant & 0x1FFF;
        if (rem > 0x1000 || (rem == 0x1000 && (halfMant & 1) != 0)) {
            halfMant++;
            if (halfMant == 0x400) {
                halfMant = 0;
                halfExp += 0x0400;
            }
        }
        return (sign | halfExp | halfMant) & 0xFFFF;
    }

    private static int getOrCreateF16Type(int width, int f16Scalar, int[] f16Vec,
                                          int[] nextIdBox, List<int[]> newTypes) {
        if (width == 1) return f16Scalar;
        if (f16Vec[width] < 0) {
            int id = nextIdBox[0]++;
            f16Vec[width] = id;
            newTypes.add(new int[]{ (4 << 16) | OP_TYPE_VECTOR, id, f16Scalar, width });
        }
        return f16Vec[width];
    }

    private static int getOrCreateF16Constant(
            int origId, int[] defInsn, List<int[]> insns,
            int f32ScalarType, int[] f32VecType,
            int f16Scalar, int[] f16Vec,
            int[] nextIdBox, List<int[]> newTypes, List<int[]> newConstants,
            Map<Integer, Integer> scalarCache, Map<String, Integer> compCache,
            Map<Integer, Integer> nullCache, Map<Integer, Integer> undefCache) {
        int[] ins = insns.get(defInsn[origId]);
        int op = ins[0] & 0xFFFF;
        int w = f32Width(ins[1], f32ScalarType, f32VecType);
        int f16Ty = getOrCreateF16Type(w, f16Scalar, f16Vec, nextIdBox, newTypes);
        if (op == OP_CONSTANT) {
            int halfBits = floatToHalfBits(Float.intBitsToFloat(ins[3]));
            return scalarCache.computeIfAbsent(halfBits, hb -> {
                int id = nextIdBox[0]++;
                newConstants.add(new int[]{ (4 << 16) | OP_CONSTANT, f16Ty, id, hb });
                return id;
            });
        } else if (op == OP_CONSTANT_COMPOSITE) {
            int[] elemIds = new int[ins.length - 3];
            StringBuilder key = new StringBuilder();
            key.append(f16Ty);
            for (int k = 0; k < elemIds.length; k++) {
                elemIds[k] = getOrCreateF16Constant(ins[3 + k], defInsn, insns, f32ScalarType, f32VecType,
                        f16Scalar, f16Vec, nextIdBox, newTypes, newConstants,
                        scalarCache, compCache, nullCache, undefCache);
                key.append(':').append(elemIds[k]);
            }
            return compCache.computeIfAbsent(key.toString(), k -> {
                int id = nextIdBox[0]++;
                int[] c = new int[3 + elemIds.length];
                c[0] = (c.length << 16) | OP_CONSTANT_COMPOSITE;
                c[1] = f16Ty;
                c[2] = id;
                System.arraycopy(elemIds, 0, c, 3, elemIds.length);
                newConstants.add(c);
                return id;
            });
        } else if (op == OP_CONSTANT_NULL) {
            return nullCache.computeIfAbsent(f16Ty, ty -> {
                int id = nextIdBox[0]++;
                newConstants.add(new int[]{ (3 << 16) | OP_CONSTANT_NULL, ty, id });
                return id;
            });
        } else { // OP_UNDEF
            return undefCache.computeIfAbsent(f16Ty, ty -> {
                int id = nextIdBox[0]++;
                newConstants.add(new int[]{ (3 << 16) | OP_UNDEF, ty, id });
                return id;
            });
        }
    }

    private static int getOrEmitPredConvert(
            int predBlock, int srcId, int dstType, boolean toF16,
            Map<Integer, List<int[]>> predInsertions,
            Map<Integer, Map<Long, Integer>> predConvCache,
            int[] nextIdBox, int[] fconvertCounter) {
        Map<Long, Integer> cache = predConvCache.computeIfAbsent(predBlock, k -> new HashMap<>());
        long key = (((long) srcId) << 1) | (toF16 ? 1L : 0L);
        Integer existing = cache.get(key);
        if (existing != null) return existing;
        int id = nextIdBox[0]++;
        cache.put(key, id);
        predInsertions.computeIfAbsent(predBlock, k -> new ArrayList<>())
                .add(new int[]{ (4 << 16) | OP_F_CONVERT, dstType, id, srcId });
        fconvertCounter[0]++;
        return id;
    }

    private static int getOrEmitBlockConvert(
            int srcId, int dstType, boolean toF16,
            Map<Integer, Integer> blockToF16, Map<Integer, Integer> blockToF32,
            List<int[]> bodyOut, int[] nextIdBox, int[] fconvertCounter) {
        Map<Integer, Integer> cache = toF16 ? blockToF16 : blockToF32;
        Integer existing = cache.get(srcId);
        if (existing != null) return existing;
        int id = nextIdBox[0]++;
        cache.put(srcId, id);
        bodyOut.add(new int[]{ (4 << 16) | OP_F_CONVERT, dstType, id, srcId });
        fconvertCounter[0]++;
        return id;
    }

    private static boolean isEligibleForFp16(int[] ins, int op, int glslExtId,
                                             int[] resultType, int f32Scalar, int[] f32Vec) {
        return switch (op) {
            case OP_F_NEGATE, OP_F_ADD, OP_F_SUB, OP_F_MUL, OP_F_DIV, OP_F_REM, OP_F_MOD,
                    OP_VECTOR_TIMES_SCALAR, OP_DOT,
                    OP_VECTOR_SHUFFLE, OP_COMPOSITE_CONSTRUCT, OP_COMPOSITE_EXTRACT,
                    OP_COMPOSITE_INSERT, OP_COPY_OBJECT, OP_SELECT, OP_PHI -> true;
            case OP_EXT_INST -> ins.length >= 5 && ins[3] == glslExtId && isTier1GlslFp16(ins[4]);
            default -> false;
        };
    }

    private static boolean isTier1GlslFp16(int extOp) {
        return switch (extOp) {
            case GLSL_ROUND, GLSL_ROUND_EVEN, GLSL_TRUNC, GLSL_FABS, GLSL_FSIGN,
                    GLSL_FLOOR, GLSL_CEIL, GLSL_FRACT, GLSL_RADIANS, GLSL_DEGREES,
                    GLSL_SQRT, GLSL_INVERSE_SQRT,
                    GLSL_FMIN, GLSL_FMAX, GLSL_FCLAMP, GLSL_FMIX,
                    GLSL_STEP, GLSL_SMOOTHSTEP, GLSL_FMA,
                    GLSL_CROSS, GLSL_FACE_FORWARD, GLSL_REFLECT, GLSL_REFRACT,
                    GLSL_NMIN, GLSL_NMAX, GLSL_NCLAMP -> true;
            default -> false;
        };
    }

    private static boolean isRangeBarrierGlsl(int extOp) {
        return extOp == GLSL_FCLAMP || extOp == GLSL_NCLAMP
                || extOp == GLSL_SMOOTHSTEP || extOp == GLSL_STEP
                || extOp == GLSL_FRACT || extOp == GLSL_NORMALIZE;
    }

    private static boolean isFloatCompareOp(int op) {
        return (op >= OP_F_ORD_EQUAL && op <= OP_F_UNORD_GREATER_THAN_EQUAL)
                || op == OP_IS_NAN || op == OP_IS_INF;
    }

    private static boolean isImageSampleOp(int op) {
        return op >= OP_IMAGE_SAMPLE_IMPLICIT_LOD && op <= OP_IMAGE_READ;
    }

    private static boolean isImageOperandsMaskWord(int op, int wordIdx) {
        return switch (op) {
            case OP_IMAGE_SAMPLE_IMPLICIT_LOD, OP_IMAGE_SAMPLE_EXPLICIT_LOD,
                    OP_IMAGE_SAMPLE_PROJ_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_EXPLICIT_LOD,
                    OP_IMAGE_FETCH, OP_IMAGE_READ -> wordIdx == 5;
            case OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD,
                    OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD,
                    OP_IMAGE_GATHER, OP_IMAGE_DREF_GATHER -> wordIdx == 6;
            case OP_IMAGE_WRITE -> wordIdx == 4;
            default -> false;
        };
    }

    private static boolean isTerminator(int op) {
        return op == OP_BRANCH || op == OP_BRANCH_CONDITIONAL || op == OP_SWITCH
                || op == OP_KILL || op == OP_RETURN || op == OP_RETURN_VALUE || op == OP_UNREACHABLE;
    }

    private static int f32Width(int typeId, int f32Scalar, int[] f32Vec) {
        if (typeId == f32Scalar) return 1;
        for (int n = 2; n <= 4; n++) {
            if (typeId == f32Vec[n]) return n;
        }
        return 0;
    }

    private static boolean isF32Vec(int typeId, int[] f32Vec) {
        for (int n = 2; n <= 4; n++) {
            if (typeId == f32Vec[n]) return true;
        }
        return false;
    }

    private static void markQueue(int id, boolean[] marked, ArrayDeque<Integer> q) {
        if (id > 0 && id < marked.length && !marked[id]) {
            marked[id] = true;
            q.add(id);
        }
    }

    private static boolean tracesToDepthVar(int id, int[] defInsn, List<int[]> insns,
                                            Set<Integer> depthVars, int depth) {
        if (depth > 6 || id <= 0 || id >= defInsn.length) return false;
        if (depthVars.contains(id)) return true;
        int di = defInsn[id];
        if (di < 0) return false;
        int[] ins = insns.get(di);
        int op = ins[0] & 0xFFFF;
        if (op == OP_LOAD || op == OP_IMAGE || op == OP_ACCESS_CHAIN || op == OP_IN_BOUNDS_ACCESS_CHAIN) {
            return tracesToDepthVar(ins[3], defInsn, insns, depthVars, depth + 1);
        }
        if (op == OP_SAMPLED_IMAGE) {
            return tracesToDepthVar(ins[3], defInsn, insns, depthVars, depth + 1)
                    || tracesToDepthVar(ins[4], defInsn, insns, depthVars, depth + 1);
        }
        return false;
    }

    private static int resultIdWordIndex(int op) {
        if (op == OP_EXT_INST_IMPORT || op == OP_LABEL) return 1;
        if (op >= 19 && op <= 39) return 1; // OpType*
        if (op == OP_UNDEF || op == OP_EXT_INST
                || (op >= 41 && op <= 52) // constants
                || op == OP_FUNCTION || op == OP_FUNCTION_PARAMETER || op == OP_FUNCTION_CALL
                || op == OP_VARIABLE || op == OP_LOAD
                || op == OP_ACCESS_CHAIN || op == OP_IN_BOUNDS_ACCESS_CHAIN
                || (op >= 79 && op <= 199) // composites, images, conversions, arithmetic, logic, compares
                || (op >= 207 && op <= 215) // derivatives
                || op == OP_PHI) {
            return 2;
        }
        return -1;
    }

    private static int operandIdStartWord(int op) {
        if (op == OP_EXT_INST) return 5;
        if (op == OP_STORE) return 1;
        if (op == OP_RETURN_VALUE) return 1;
        if (op == OP_BRANCH_CONDITIONAL || op == OP_SWITCH) return 1;
        if (op == OP_IMAGE_WRITE) return 1;
        if (resultIdWordIndex(op) == 2) return 3;
        return 1;
    }

    private static int operandIdEndWord(int[] ins, int op) {
        if (op == OP_VECTOR_SHUFFLE) return Math.min(5, ins.length); // words 5+ are literal component indices
        if (op == OP_COMPOSITE_EXTRACT) return Math.min(4, ins.length); // words 4+ are literal indices
        if (op == OP_COMPOSITE_INSERT) return Math.min(5, ins.length); // words 5+ are literal indices
        if (op == OP_BRANCH_CONDITIONAL) return Math.min(2, ins.length); // only condition is value ID
        if (op == OP_SWITCH) return Math.min(2, ins.length);
        if (op == OP_BRANCH || op == OP_LOOP_MERGE || op == OP_SELECTION_MERGE
                || op == OP_RETURN || op == OP_KILL || op == OP_UNREACHABLE
                || op == OP_LABEL || op == OP_FUNCTION || op == OP_FUNCTION_PARAMETER
                || op == OP_FUNCTION_END || op == OP_VARIABLE) {
            return 0;
        }
        return ins.length;
    }

    private interface IntConsumer {
        void accept(int id);
    }

    private static void forEachIdOperand(int[] ins, int op, IntConsumer fn) {
        if (op == OP_PHI) {
            for (int k = 3; k + 1 < ins.length; k += 2) {
                fn.accept(ins[k]);
            }
            return;
        }
        int s = operandIdStartWord(op);
        int e = operandIdEndWord(ins, op);
        for (int k = s; k < e; k++) {
            if (isImageOperandsMaskWord(op, k)) continue;
            fn.accept(ins[k]);
        }
    }

    private static String decodeLiteralString(int[] ins, int startWord) {
        StringBuilder sb = new StringBuilder();
        for (int w = startWord; w < ins.length; w++) {
            int v = ins[w];
            for (int b = 0; b < 4; b++) {
                int ch = (v >>> (b * 8)) & 0xFF;
                if (ch == 0) return sb.toString();
                sb.append((char) ch);
            }
        }
        return sb.toString();
    }
}
