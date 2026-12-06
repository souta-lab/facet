/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * AMD RADV (RDNA2) SPIR-V FP16 optimization pass for fullscreen shader pack passes
 * ({@code DeferredPass}, {@code CompositePass}, {@code FinalPass}).
 *
 * <p>On Mesa RADV ACO (verified on RX 6400 / Navi24, Mesa 26.2.8-2), {@code RelaxedPrecision}
 * decorations alone are not lowered to FP16 ALU instructions; explicit {@code OpCapability Float16}
 * with {@code OpTypeFloat 16} operations and {@code OpFConvert} boundaries is required to emit
 * packed RDNA2 FP16 instructions ({@code v_pk_*_f16} / {@code v_*_f16}). This pass performs a
 * conservative forward+backward dataflow analysis to protect all precision-critical paths
 * ({@code gl_FragDepth}, {@code gl_FragCoord}, matrix loads/transforms, {@code depthtex*} /
 * {@code shadowtex*} samples and their forward slices, loop-carried {@code OpPhi} cycles,
 * texture UV/coordinate operands, {@code NoContraction} ops, and constants outside safe binary16
 * normal range), then lowers the remaining safe FP32 color/lighting/fog/bloom/tonemap arithmetic
 * to explicit FP16 while also annotating converted SSA results with {@code RelaxedPrecision}.
 *
 * <p>Gated strictly to AMD RADV with {@code VkPhysicalDeviceVulkan12Features.shaderFloat16}
 * enabled (never applied on Intel ANV or other drivers) and controllable via the
 * {@code facet.pack.radvFp16} probe kill switch ({@code -Dfacet.debug.probes=facet.pack.radvFp16=0}).
 */
public final class SpirvRadvFp16Pass {

    /** Consolidated probe kill switch (default enabled; set {@code =0} or {@code =false} to disable). */
    public static final String PROBE_KEY = "facet.pack.radvFp16";

    private static final int SPIRV_MAGIC = 0x07230203;
    private static final int HEADER_WORDS = 5;

    // Core SPIR-V opcodes
    private static final int OP_UNDEF = 1;
    private static final int OP_NAME = 5;
    private static final int OP_LINE = 8;
    private static final int OP_EXT_INST_IMPORT = 11;
    private static final int OP_EXT_INST = 12;
    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_TYPE_VECTOR = 23;
    private static final int OP_TYPE_MATRIX = 24;
    private static final int OP_TYPE_POINTER = 32;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_COMPOSITE = 44;
    private static final int OP_FUNCTION = 54;
    private static final int OP_FUNCTION_PARAMETER = 55;
    private static final int OP_FUNCTION_END = 56;
    private static final int OP_FUNCTION_CALL = 57;
    private static final int OP_VARIABLE = 59;
    private static final int OP_LOAD = 61;
    private static final int OP_STORE = 62;
    private static final int OP_COPY_MEMORY = 63;
    private static final int OP_COPY_MEMORY_SIZED = 64;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_IN_BOUNDS_ACCESS_CHAIN = 66;
    private static final int OP_PTR_ACCESS_CHAIN = 67;
    private static final int OP_IN_BOUNDS_PTR_ACCESS_CHAIN = 70;
    private static final int OP_DECORATE = 71;
    private static final int OP_MEMBER_DECORATE = 72;
    private static final int OP_DECORATION_GROUP = 73;
    private static final int OP_GROUP_DECORATE = 74;
    private static final int OP_GROUP_MEMBER_DECORATE = 75;
    private static final int OP_VECTOR_SHUFFLE = 79;
    private static final int OP_COMPOSITE_CONSTRUCT = 80;
    private static final int OP_COMPOSITE_EXTRACT = 81;
    private static final int OP_COMPOSITE_INSERT = 82;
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
    private static final int OP_IMAGE_QUERY_LOD = 109;
    private static final int OP_FCONVERT = 115;
    private static final int OP_FNEGATE = 127;
    private static final int OP_FADD = 129;
    private static final int OP_FSUB = 131;
    private static final int OP_FMUL = 133;
    private static final int OP_FDIV = 136;
    private static final int OP_VECTOR_TIMES_SCALAR = 142;
    private static final int OP_MATRIX_TIMES_SCALAR = 143;
    private static final int OP_VECTOR_TIMES_MATRIX = 144;
    private static final int OP_MATRIX_TIMES_VECTOR = 145;
    private static final int OP_MATRIX_TIMES_MATRIX = 146;
    private static final int OP_OUTER_PRODUCT = 147;
    private static final int OP_DOT = 148;
    private static final int OP_SELECT = 169;
    private static final int OP_DEMOTE_TO_HELPER_INVOCATION = 238;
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
    private static final int OP_NO_LINE = 317;
    private static final int OP_DECORATE_ID = 332;

    private static final int CAPABILITY_FLOAT16 = 9;
    private static final int DECORATION_RELAXED_PRECISION = 0;
    private static final int DECORATION_BUILT_IN = 11;
    private static final int DECORATION_BINDING = 33;
    private static final int DECORATION_DESCRIPTOR_SET = 34;
    private static final int DECORATION_NO_CONTRACTION = 42;
    private static final int BUILT_IN_FRAG_COORD = 15;
    private static final int BUILT_IN_FRAG_DEPTH = 22;
    private static final int STORAGE_CLASS_FUNCTION = 7;

    // GLSL.std.450 opcodes safe for FP16 color/lighting/tonemap arithmetic
    private static final int GLSL_FABS = 4;
    private static final int GLSL_FSIGN = 6;
    private static final int GLSL_FLOOR = 8;
    private static final int GLSL_CEIL = 9;
    private static final int GLSL_FRACT = 10;
    private static final int GLSL_POW = 26;
    private static final int GLSL_EXP = 27;
    private static final int GLSL_LOG = 28;
    private static final int GLSL_EXP2 = 29;
    private static final int GLSL_LOG2 = 30;
    private static final int GLSL_SQRT = 31;
    private static final int GLSL_INVERSE_SQRT = 32;
    private static final int GLSL_DETERMINANT = 33;
    private static final int GLSL_MATRIX_INVERSE = 34;
    private static final int GLSL_FMIN = 37;
    private static final int GLSL_FMAX = 40;
    private static final int GLSL_FCLAMP = 43;
    private static final int GLSL_FMIX = 46;
    private static final int GLSL_STEP = 48;
    private static final int GLSL_SMOOTH_STEP = 49;
    private static final int GLSL_FMA = 50;
    private static final int GLSL_LENGTH = 66;
    private static final int GLSL_DISTANCE = 67;
    private static final int GLSL_CROSS = 68;
    private static final int GLSL_NORMALIZE = 69;
    private static final int GLSL_REFLECT = 71;

    // IEEE 754 binary16 normal range bounds (avoid overflow to Inf and epsilon underflow to 0)
    private static final float FP16_MAX_SAFE = 65000.0f;
    private static final float FP16_MIN_NORMAL = 6.103515625e-5f;

    private SpirvRadvFp16Pass() {
    }

    /** Result of running the pass on a single fragment SPIR-V module. */
    public record Result(int[] words, int convertedInstructionCount, int protectedIdCount) {
    }

    /** {@return whether the {@code facet.pack.radvFp16} kill switch is enabled (default true)}. */
    public static boolean isKillSwitchEnabled() {
        return FacetDebugFlags.probeBool(PROBE_KEY, true);
    }

    /** {@return whether the pass should run for the given driver/feature flags and kill switch}. */
    public static boolean shouldApply(boolean isRadvDriver, boolean shaderFloat16Enabled) {
        return isRadvDriver && shaderFloat16Enabled && isKillSwitchEnabled();
    }

    /** {@return whether the pass should run under the given compiler capabilities and kill switch}. */
    public static boolean shouldApply(PackCompilerCapabilities caps) {
        return caps != null && caps.radvFp16Supported() && isKillSwitchEnabled();
    }

    /**
     * Applies the FP16 pass to the fragment stage of a fullscreen pack program when gated on.
     * Returns {@code bundle} unchanged when disabled or when no instructions qualify.
     */
    public static SpirvModuleBundle applyToFullscreenPass(
            SpirvModuleBundle bundle,
            List<NamedDescriptorBinding> namedBindings,
            PackCompilerCapabilities caps) {
        if (bundle == null || bundle.fragmentWords() == null || !shouldApply(caps)) {
            return bundle;
        }
        Result result = transformWithStats(bundle.fragmentWords(), namedBindings);
        if (result.convertedInstructionCount() == 0 || result.words() == bundle.fragmentWords()) {
            return bundle;
        }
        return new SpirvModuleBundle(bundle.vertexWords(), result.words(), bundle.geometryWords());
    }

    /** Transforms one fragment SPIR-V module, returning the input array unchanged if nothing qualifies. */
    public static int[] transform(int[] words, List<NamedDescriptorBinding> namedBindings) {
        return transformWithStats(words, namedBindings).words();
    }

    /** Transforms one fragment SPIR-V module and returns both the new words and diagnostic counts. */
    public static Result transformWithStats(int[] words, List<NamedDescriptorBinding> namedBindings) {
        if (words == null || words.length < HEADER_WORDS || words[0] != SPIRV_MAGIC) {
            return new Result(words, 0, 0);
        }

        List<Inst> insts = parseInstructions(words);
        if (insts == null) {
            return new Result(words, 0, 0);
        }

        int bound = words[3];
        int glslExtId = -1;
        boolean hasFloat16Cap = false;
        int f32TypeId = -1;
        int f16TypeId = -1;
        int[] vecF32Types = new int[5]; // index 2..4
        int[] vecF16Types = new int[5]; // index 2..4
        Arrays.fill(vecF32Types, -1);
        Arrays.fill(vecF16Types, -1);

        Set<Integer> matrixTypeIds = new HashSet<>();
        Map<Integer, Integer> ptrPointeeType = new HashMap<>();
        Map<Integer, Integer> varStorageClass = new HashMap<>();
        Map<Integer, Integer> varBinding = new HashMap<>();
        Map<Integer, Integer> varSet = new HashMap<>();
        Map<Integer, String> idNames = new HashMap<>();
        Set<Integer> existingRelaxedIds = new HashSet<>();
        Set<Integer> noContractionIds = new HashSet<>();
        Set<Integer> fragCoordIds = new HashSet<>();
        Set<Integer> fragDepthIds = new HashSet<>();
        Map<Integer, Set<Integer>> structProtectedMembers = new HashMap<>();
        Set<Integer> undefIds = new HashSet<>();
        Map<Integer, Boolean> unsafeFp16Constant = new HashMap<>();

        Map<Integer, Integer> resultTypeById = new HashMap<>();
        Map<Integer, Inst> defById = new HashMap<>();

        // First scan: metadata, types, constants, decorations, global variables
        for (Inst inst : insts) {
            int op = inst.opcode;
            int[] w = inst.words;
            switch (op) {
                case OP_CAPABILITY -> {
                    if (w.length >= 2 && w[1] == CAPABILITY_FLOAT16) {
                        hasFloat16Cap = true;
                    }
                }
                case OP_EXT_INST_IMPORT -> {
                    if (w.length >= 3 && "GLSL.std.450".equals(decodeLiteralString(w, 2))) {
                        glslExtId = w[1];
                    }
                }
                case OP_NAME -> {
                    if (w.length >= 3) {
                        idNames.put(w[1], decodeLiteralString(w, 2));
                    }
                }
                case OP_DECORATE -> {
                    if (w.length >= 3) {
                        int target = w[1];
                        int dec = w[2];
                        if (dec == DECORATION_RELAXED_PRECISION) {
                            existingRelaxedIds.add(target);
                        } else if (dec == DECORATION_NO_CONTRACTION) {
                            noContractionIds.add(target);
                        } else if (dec == DECORATION_BUILT_IN && w.length >= 4) {
                            if (w[3] == BUILT_IN_FRAG_COORD) {
                                fragCoordIds.add(target);
                            } else if (w[3] == BUILT_IN_FRAG_DEPTH) {
                                fragDepthIds.add(target);
                            }
                        } else if (dec == DECORATION_BINDING && w.length >= 4) {
                            varBinding.put(target, w[3]);
                        } else if (dec == DECORATION_DESCRIPTOR_SET && w.length >= 4) {
                            varSet.put(target, w[3]);
                        }
                    }
                }
                case OP_MEMBER_DECORATE -> {
                    if (w.length >= 5 && w[3] == DECORATION_BUILT_IN) {
                        if (w[4] == BUILT_IN_FRAG_COORD || w[4] == BUILT_IN_FRAG_DEPTH) {
                            structProtectedMembers
                                    .computeIfAbsent(w[1], k -> new HashSet<>())
                                    .add(w[2]);
                        }
                    }
                }
                case OP_TYPE_FLOAT -> {
                    if (w.length >= 3) {
                        if (w[2] == 32) {
                            f32TypeId = w[1];
                        } else if (w[2] == 16) {
                            f16TypeId = w[1];
                        }
                    }
                }
                case OP_TYPE_VECTOR -> {
                    if (w.length >= 4) {
                        int compType = w[2];
                        int count = w[3];
                        if (count >= 2 && count <= 4) {
                            if (compType == f32TypeId && f32TypeId != -1) {
                                vecF32Types[count] = w[1];
                            } else if (compType == f16TypeId && f16TypeId != -1) {
                                vecF16Types[count] = w[1];
                            }
                        }
                    }
                }
                case OP_TYPE_MATRIX -> {
                    if (w.length >= 2) {
                        matrixTypeIds.add(w[1]);
                    }
                }
                case OP_TYPE_POINTER -> {
                    if (w.length >= 4) {
                        ptrPointeeType.put(w[1], w[3]);
                    }
                }
                case OP_VARIABLE -> {
                    if (w.length >= 4) {
                        resultTypeById.put(w[2], w[1]);
                        defById.put(w[2], inst);
                        varStorageClass.put(w[2], w[3]);
                    }
                }
                case OP_UNDEF -> {
                    if (w.length >= 3) {
                        resultTypeById.put(w[2], w[1]);
                        defById.put(w[2], inst);
                        undefIds.add(w[2]);
                    }
                }
                case OP_CONSTANT -> {
                    if (w.length >= 4) {
                        resultTypeById.put(w[2], w[1]);
                        defById.put(w[2], inst);
                        if (w[1] == f32TypeId && f32TypeId != -1) {
                            float val = Float.intBitsToFloat(w[3]);
                            unsafeFp16Constant.put(w[2], !isSafeFp16Constant(val));
                        }
                    }
                }
                case OP_CONSTANT_COMPOSITE -> {
                    if (w.length >= 3) {
                        resultTypeById.put(w[2], w[1]);
                        defById.put(w[2], inst);
                        boolean anyUnsafe = false;
                        for (int i = 3; i < w.length; i++) {
                            if (Boolean.TRUE.equals(unsafeFp16Constant.get(w[i]))) {
                                anyUnsafe = true;
                                break;
                            }
                        }
                        if (anyUnsafe) {
                            unsafeFp16Constant.put(w[2], true);
                        }
                    }
                }
                default -> {
                    if (inst.hasResultTypeAndId()) {
                        resultTypeById.put(w[2], w[1]);
                        defById.put(w[2], inst);
                    }
                }
            }
        }

        if (f32TypeId == -1) {
            return new Result(words, 0, 0);
        }

        // Identify depth/shadow sampler bindings from namedBindings and OpName
        Set<Integer> protectedBindings = new HashSet<>();
        if (namedBindings != null) {
            for (NamedDescriptorBinding b : namedBindings) {
                if (b != null && (b.shadowSampler() || isProtectedDepthOrShadowName(b.name()))) {
                    protectedBindings.add(b.binding());
                }
            }
        }

        Set<Integer> depthShadowSamplerVars = new HashSet<>();
        for (Map.Entry<Integer, Integer> entry : varBinding.entrySet()) {
            int varId = entry.getKey();
            int binding = entry.getValue();
            if (protectedBindings.contains(binding)) {
                depthShadowSamplerVars.add(varId);
            }
        }
        for (Map.Entry<Integer, String> entry : idNames.entrySet()) {
            if (isProtectedDepthOrShadowName(entry.getValue())) {
                depthShadowSamplerVars.add(entry.getKey());
            }
        }

        // Build function-body def-use graph and detect loop-carried OpPhi instructions
        Map<Integer, List<Inst>> usersById = new HashMap<>();
        Set<Integer> loopPhiIds = new HashSet<>();
        boolean inFunction = false;
        List<Inst> currentBlockPhis = new ArrayList<>();
        Set<Integer> seenLabelsInFunction = new HashSet<>();

        for (Inst inst : insts) {
            int op = inst.opcode;
            if (op == OP_FUNCTION) {
                inFunction = true;
                seenLabelsInFunction.clear();
                currentBlockPhis.clear();
                continue;
            }
            if (op == OP_FUNCTION_END) {
                inFunction = false;
                currentBlockPhis.clear();
                continue;
            }
            if (!inFunction) {
                continue;
            }
            if (op == OP_LABEL) {
                currentBlockPhis.clear();
                seenLabelsInFunction.add(inst.words[1]);
                continue;
            }
            if (op == OP_PHI) {
                currentBlockPhis.add(inst);
                // Any incoming block not yet seen in RPO is a backedge -> loop-carried OpPhi
                for (int i = 4; i < inst.words.length; i += 2) {
                    if (!seenLabelsInFunction.contains(inst.words[i])) {
                        loopPhiIds.add(inst.words[2]);
                        break;
                    }
                }
            } else if (op == OP_LOOP_MERGE) {
                for (Inst phi : currentBlockPhis) {
                    loopPhiIds.add(phi.words[2]);
                }
            }

            for (int operandId : valueOperandIds(inst)) {
                usersById.computeIfAbsent(operandId, k -> new ArrayList<>()).add(inst);
            }
        }

        // Compute protected ID sets: forward seeds + backward seeds
        Set<Integer> forwardProtected = new HashSet<>();
        Set<Integer> backwardSeeds = new HashSet<>();

        // Seed 1: FragCoord, FragDepth, depth/shadow samplers, loop-carried OpPhi, NoContraction
        forwardProtected.addAll(fragCoordIds);
        forwardProtected.addAll(fragDepthIds);
        forwardProtected.addAll(depthShadowSamplerVars);
        forwardProtected.addAll(loopPhiIds);
        forwardProtected.addAll(noContractionIds);
        backwardSeeds.addAll(loopPhiIds);

        // Seed 2: Matrix variables, matrix loads/ops, FragDepth stores, UV/coordinate operands
        inFunction = false;
        for (Inst inst : insts) {
            int op = inst.opcode;
            int[] w = inst.words;
            if (op == OP_FUNCTION) {
                inFunction = true;
                continue;
            }
            if (op == OP_FUNCTION_END) {
                inFunction = false;
                continue;
            }
            if (inst.hasResultTypeAndId()) {
                int resType = w[1];
                int resId = w[2];
                Integer pointee = ptrPointeeType.get(resType);
                if (matrixTypeIds.contains(resType)
                        || (pointee != null && matrixTypeIds.contains(pointee))) {
                    forwardProtected.add(resId);
                }
            }
            if (!inFunction) {
                continue;
            }
            if (isMatrixOp(op, glslExtId, w)) {
                if (inst.hasResultTypeAndId()) {
                    forwardProtected.add(w[2]);
                }
                for (int operandId : valueOperandIds(inst)) {
                    backwardSeeds.add(operandId);
                }
            } else if (isImageCoordinateOp(op)) {
                if (op == OP_IMAGE_WRITE) {
                    if (w.length >= 3) {
                        backwardSeeds.add(w[2]); // coordinate
                    }
                } else {
                    // Coordinate + optional Dref + optional ImageOperands ID args
                    int[] coordIds = imageCoordinateOperandIds(inst);
                    for (int cid : coordIds) {
                        backwardSeeds.add(cid);
                    }
                }
            } else if (op == OP_ACCESS_CHAIN || op == OP_IN_BOUNDS_ACCESS_CHAIN) {
                // Check struct member built-in (FragCoord / FragDepth)
                if (w.length >= 5) {
                    int basePtrType = resultTypeById.getOrDefault(w[3], -1);
                    Integer structId = ptrPointeeType.get(basePtrType);
                    if (structId != null && structProtectedMembers.containsKey(structId)) {
                        forwardProtected.add(w[2]);
                    }
                }
            }
        }

        // Propagate forward through pointers/values from FragDepth/FragCoord/matrix/depthtex/loopPhi
        Deque<Integer> forwardQueue = new ArrayDeque<>(forwardProtected);
        while (!forwardQueue.isEmpty()) {
            int id = forwardQueue.poll();
            List<Inst> users = usersById.get(id);
            if (users == null) {
                continue;
            }
            for (Inst user : users) {
                int uop = user.opcode;
                int[] uw = user.words;
                if (uop == OP_STORE && uw.length >= 3) {
                    int ptr = uw[1];
                    int val = uw[2];
                    if (ptr == id && fragDepthIds.contains(ptr)) {
                        backwardSeeds.add(val);
                    }
                    // If storing a protected value into a Function-scope variable, taint the variable
                    if (val == id && isFunctionScopePointer(ptr, defById, varStorageClass)) {
                        int rootVar = rootVariable(ptr, defById);
                        if (rootVar != -1 && forwardProtected.add(rootVar)) {
                            forwardQueue.add(rootVar);
                        }
                        if (forwardProtected.add(ptr)) {
                            forwardQueue.add(ptr);
                        }
                    }
                    // If storing into a pointer derived from FragDepth, protect the stored value backward
                    if (ptr == id && isDerivedFromAny(ptr, fragDepthIds, defById)) {
                        backwardSeeds.add(val);
                    }
                    continue;
                }
                if (user.hasResultTypeAndId()) {
                    int resId = uw[2];
                    if (forwardProtected.add(resId)) {
                        forwardQueue.add(resId);
                    }
                }
            }
        }

        // Propagate backward from sinks (FragDepth stores, UV coords, loop Phi inputs, matrix ops)
        Set<Integer> protectedIds = new HashSet<>(forwardProtected);
        Deque<Integer> backwardQueue = new ArrayDeque<>();
        for (int seed : backwardSeeds) {
            if (protectedIds.add(seed)) {
                backwardQueue.add(seed);
            }
        }
        while (!backwardQueue.isEmpty()) {
            int id = backwardQueue.poll();
            Inst def = defById.get(id);
            if (def == null) {
                continue;
            }
            int dop = def.opcode;
            if (dop == OP_VARIABLE || dop == OP_CONSTANT || dop == OP_CONSTANT_COMPOSITE
                    || dop == OP_FUNCTION_PARAMETER || dop == OP_UNDEF) {
                continue;
            }
            // Stop backward walk at color texture sample results (only its UV was seeded separately)
            if (isImageSampleOrFetchResultOp(dop)) {
                continue;
            }
            if (dop == OP_LOAD && def.words.length >= 4) {
                int ptr = def.words[3];
                if (isFunctionScopePointer(ptr, defById, varStorageClass)) {
                    int rootVar = rootVariable(ptr, defById);
                    // Protect values stored into this function-scope variable
                    if (rootVar != -1) {
                        List<Inst> varUsers = usersById.get(rootVar);
                        if (varUsers != null) {
                            for (Inst vu : varUsers) {
                                if (vu.opcode == OP_STORE && vu.words.length >= 3 && vu.words[1] == rootVar) {
                                    if (protectedIds.add(vu.words[2])) {
                                        backwardQueue.add(vu.words[2]);
                                    }
                                }
                            }
                        }
                    }
                }
                continue;
            }
            for (int operandId : valueOperandIds(def)) {
                if (protectedIds.add(operandId)) {
                    backwardQueue.add(operandId);
                }
            }
        }

        // Select safe FP32 instructions in function bodies to convert to FP16
        Set<Integer> convertedIds = new LinkedHashSet<>();
        boolean[] neededVecF16 = new boolean[5];
        inFunction = false;
        for (Inst inst : insts) {
            int op = inst.opcode;
            if (op == OP_FUNCTION) {
                inFunction = true;
                continue;
            }
            if (op == OP_FUNCTION_END) {
                inFunction = false;
                continue;
            }
            if (!inFunction || !inst.hasResultTypeAndId()) {
                continue;
            }
            int resType = inst.words[1];
            int resId = inst.words[2];
            if (protectedIds.contains(resId)) {
                continue;
            }
            int resWidth = float32Width(resType, f32TypeId, vecF32Types);
            if (resWidth == 0) {
                continue;
            }
            if (!isConvertibleOp(inst, glslExtId, f32TypeId, vecF32Types,
                    resultTypeById, protectedIds, undefIds, unsafeFp16Constant)) {
                continue;
            }
            convertedIds.add(resId);
            if (resWidth >= 2) {
                neededVecF16[resWidth] = true;
            }
            for (int operandId : floatOperandIdsForConversion(inst)) {
                int opType = resultTypeById.getOrDefault(operandId, -1);
                int opWidth = float32Width(opType, f32TypeId, vecF32Types);
                if (opWidth >= 2) {
                    neededVecF16[opWidth] = true;
                }
            }
        }

        // Prune isolated pure data-movement ops (shuffle/extract/construct/select) that neither
        // consume nor feed any real FP16 arithmetic/ExtInst op (avoids FConvert->shuffle->FConvert).
        boolean pruned;
        do {
            pruned = false;
            var it = convertedIds.iterator();
            while (it.hasNext()) {
                int cid = it.next();
                Inst inst = defById.get(cid);
                if (inst == null || !isPureDataMovementOp(inst.opcode)) {
                    continue;
                }
                boolean hasConvertedNeighbor = false;
                for (int opId : floatOperandIdsForConversion(inst)) {
                    if (convertedIds.contains(opId)) {
                        hasConvertedNeighbor = true;
                        break;
                    }
                }
                if (!hasConvertedNeighbor) {
                    List<Inst> users = usersById.get(cid);
                    if (users != null) {
                        for (Inst u : users) {
                            if (u.hasResultTypeAndId() && convertedIds.contains(u.words[2])) {
                                hasConvertedNeighbor = true;
                                break;
                            }
                        }
                    }
                }
                if (!hasConvertedNeighbor) {
                    it.remove();
                    pruned = true;
                }
            }
        } while (pruned);

        if (convertedIds.isEmpty()) {
            return new Result(words, 0, protectedIds.size());
        }

        // Determine which converted IDs have at least one non-converted user (need FP16->FP32 back-convert)
        Set<Integer> needsBackConvert = new HashSet<>();
        for (int cid : convertedIds) {
            List<Inst> users = usersById.get(cid);
            if (users == null) {
                continue;
            }
            for (Inst user : users) {
                int userResId = user.hasResultTypeAndId() ? user.words[2] : -1;
                if (!convertedIds.contains(userResId)) {
                    needsBackConvert.add(cid);
                    break;
                }
            }
        }

        // Allocate fresh SPIR-V IDs
        int nextId = bound;
        boolean emitF16Type = (f16TypeId == -1);
        if (emitF16Type) {
            f16TypeId = nextId++;
        }
        boolean[] emitVecF16 = new boolean[5];
        for (int n = 2; n <= 4; n++) {
            if (neededVecF16[n] && vecF16Types[n] == -1) {
                vecF16Types[n] = nextId++;
                emitVecF16[n] = true;
            }
        }

        Map<Integer, Integer> backConvertId = new HashMap<>();
        for (int cid : needsBackConvert) {
            backConvertId.put(cid, nextId++);
        }

        // Find section insertion points in the original instruction list
        int lastCapabilityIdx = -1;
        int lastAnnotationIdx = -1;
        int firstTypeOrGlobalIdx = -1;
        int lastTypeIdx = -1;
        for (int i = 0; i < insts.size(); i++) {
            int op = insts.get(i).opcode;
            if (op == OP_CAPABILITY) {
                lastCapabilityIdx = i;
            } else if (isAnnotationOp(op)) {
                lastAnnotationIdx = i;
            } else if (isTypeOp(op)) {
                if (firstTypeOrGlobalIdx == -1) {
                    firstTypeOrGlobalIdx = i;
                }
                lastTypeIdx = i;
            } else if ((op == OP_CONSTANT || op == OP_CONSTANT_COMPOSITE || op == OP_VARIABLE
                    || op == OP_FUNCTION) && firstTypeOrGlobalIdx == -1) {
                firstTypeOrGlobalIdx = i;
            }
        }

        int annotationInsertAfter = lastAnnotationIdx >= 0 ? lastAnnotationIdx : (firstTypeOrGlobalIdx - 1);

        // Rebuild instruction stream
        List<int[]> outInsts = new ArrayList<>(insts.size() + convertedIds.size() * 3 + 16);
        inFunction = false;
        for (int i = 0; i < insts.size(); i++) {
            Inst inst = insts.get(i);
            int op = inst.opcode;

            if (op == OP_FUNCTION) {
                inFunction = true;
            } else if (op == OP_FUNCTION_END) {
                inFunction = false;
            }

            if (inFunction && inst.hasResultTypeAndId() && convertedIds.contains(inst.words[2])) {
                int resId = inst.words[2];
                int origType = inst.words[1];
                int f16ResType = fp16TypeFor(origType, f32TypeId, vecF32Types, f16TypeId, vecF16Types);

                // Emit input OpFConvert instructions for non-converted float operands
                int[] rewritten = inst.words.clone();
                rewritten[1] = f16ResType;
                Map<Integer, Integer> localInConvert = new HashMap<>();
                for (int operandIndex : floatOperandPositionsForConversion(inst)) {
                    int opId = rewritten[operandIndex];
                    if (convertedIds.contains(opId)) {
                        continue;
                    }
                    Integer convId = localInConvert.get(opId);
                    if (convId == null) {
                        int opOrigType = resultTypeById.getOrDefault(opId, -1);
                        int opF16Type = fp16TypeFor(opOrigType, f32TypeId, vecF32Types, f16TypeId, vecF16Types);
                        convId = nextId++;
                        localInConvert.put(opId, convId);
                        outInsts.add(makeInst(OP_FCONVERT, opF16Type, convId, opId));
                    }
                    rewritten[operandIndex] = convId;
                }
                outInsts.add(rewritten);

                // Emit output OpFConvert back to FP32 if any non-converted user consumes resId
                Integer backId = backConvertId.get(resId);
                if (backId != null) {
                    outInsts.add(makeInst(OP_FCONVERT, origType, backId, resId));
                }
            } else if (inFunction && !backConvertId.isEmpty()) {
                outInsts.add(rewriteNonConvertedUsers(inst, backConvertId));
            } else {
                outInsts.add(inst.words);
            }

            if (!hasFloat16Cap && i == lastCapabilityIdx) {
                outInsts.add(makeInst(OP_CAPABILITY, CAPABILITY_FLOAT16));
            }
            if (i == annotationInsertAfter) {
                for (int cid : convertedIds) {
                    if (!existingRelaxedIds.contains(cid)) {
                        outInsts.add(makeInst(OP_DECORATE, cid, DECORATION_RELAXED_PRECISION));
                    }
                }
            }
            if (i == lastTypeIdx) {
                if (emitF16Type) {
                    outInsts.add(makeInst(OP_TYPE_FLOAT, f16TypeId, 16));
                }
                for (int n = 2; n <= 4; n++) {
                    if (emitVecF16[n]) {
                        outInsts.add(makeInst(OP_TYPE_VECTOR, vecF16Types[n], f16TypeId, n));
                    }
                }
            }
        }

        // Flatten to word array
        int totalWords = HEADER_WORDS;
        for (int[] w : outInsts) {
            totalWords += w.length;
        }
        int[] out = new int[totalWords];
        System.arraycopy(words, 0, out, 0, HEADER_WORDS);
        out[3] = nextId; // updated ID bound
        int pos = HEADER_WORDS;
        for (int[] w : outInsts) {
            System.arraycopy(w, 0, out, pos, w.length);
            pos += w.length;
        }
        return new Result(out, convertedIds.size(), protectedIds.size());
    }

    private static boolean isConvertibleOp(
            Inst inst,
            int glslExtId,
            int f32TypeId,
            int[] vecF32Types,
            Map<Integer, Integer> resultTypeById,
            Set<Integer> protectedIds,
            Set<Integer> undefIds,
            Map<Integer, Boolean> unsafeFp16Constant) {
        int op = inst.opcode;
        int[] w = inst.words;
        switch (op) {
            case OP_FNEGATE, OP_FADD, OP_FSUB, OP_FMUL, OP_FDIV,
                    OP_VECTOR_TIMES_SCALAR, OP_DOT, OP_COMPOSITE_CONSTRUCT -> {
                // Every operand must be f32/vecN<f32>, non-protected, non-undef, safe constant
            }
            case OP_VECTOR_SHUFFLE -> {
                if (w.length < 5) {
                    return false;
                }
            }
            case OP_COMPOSITE_EXTRACT -> {
                if (w.length < 5) {
                    return false;
                }
                // Only extract from vecN<f32> (never struct/matrix/array)
                int srcType = resultTypeById.getOrDefault(w[3], -1);
                if (float32Width(srcType, f32TypeId, vecF32Types) < 2) {
                    return false;
                }
            }
            case OP_SELECT -> {
                if (w.length != 6) {
                    return false;
                }
            }
            case OP_EXT_INST -> {
                if (glslExtId == -1 || w.length < 6 || w[3] != glslExtId) {
                    return false;
                }
                if (!isSafeGlslExtOp(w[4])) {
                    return false;
                }
            }
            default -> {
                return false;
            }
        }

        int[] floatOps = floatOperandIdsForConversion(inst);
        if (floatOps.length == 0) {
            return false;
        }
        for (int opId : floatOps) {
            if (protectedIds.contains(opId) || undefIds.contains(opId)) {
                return false;
            }
            if (Boolean.TRUE.equals(unsafeFp16Constant.get(opId))) {
                return false;
            }
            int opType = resultTypeById.getOrDefault(opId, -1);
            if (float32Width(opType, f32TypeId, vecF32Types) == 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPureDataMovementOp(int op) {
        return op == OP_VECTOR_SHUFFLE || op == OP_COMPOSITE_CONSTRUCT
                || op == OP_COMPOSITE_EXTRACT || op == OP_SELECT;
    }

    private static boolean isSafeGlslExtOp(int extOp) {
        return switch (extOp) {
            case GLSL_FABS, GLSL_FSIGN, GLSL_FLOOR, GLSL_CEIL, GLSL_FRACT,
                    GLSL_POW, GLSL_EXP, GLSL_LOG, GLSL_EXP2, GLSL_LOG2,
                    GLSL_SQRT, GLSL_INVERSE_SQRT,
                    GLSL_FMIN, GLSL_FMAX, GLSL_FCLAMP, GLSL_FMIX,
                    GLSL_STEP, GLSL_SMOOTH_STEP, GLSL_FMA,
                    GLSL_LENGTH, GLSL_DISTANCE, GLSL_CROSS, GLSL_NORMALIZE, GLSL_REFLECT -> true;
            default -> false;
        };
    }

    private static boolean isSafeFp16Constant(float v) {
        if (!Float.isFinite(v)) {
            return false;
        }
        float abs = Math.abs(v);
        if (abs == 0.0f) {
            return true;
        }
        return abs >= FP16_MIN_NORMAL && abs <= FP16_MAX_SAFE;
    }

    private static boolean isProtectedDepthOrShadowName(String name) {
        if (name == null || name.isEmpty()) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.startsWith("depthtex")
                || lower.startsWith("gdepthtex")
                || lower.startsWith("shadowtex")
                || lower.equals("shadow")
                || lower.equals("watershadow")
                || lower.contains("depthtex")
                || lower.contains("shadowtex");
    }

    private static long packSetBinding(int set, int binding) {
        return (((long) set) << 32) | (binding & 0xFFFFFFFFL);
    }

    private static boolean isMatrixOp(int op, int glslExtId, int[] w) {
        if (op == OP_MATRIX_TIMES_SCALAR || op == OP_VECTOR_TIMES_MATRIX
                || op == OP_MATRIX_TIMES_VECTOR || op == OP_MATRIX_TIMES_MATRIX
                || op == OP_OUTER_PRODUCT || op == OP_TRANSPOSE) {
            return true;
        }
        return op == OP_EXT_INST && glslExtId != -1 && w.length >= 5 && w[3] == glslExtId
                && (w[4] == GLSL_DETERMINANT || w[4] == GLSL_MATRIX_INVERSE);
    }

    private static boolean isImageCoordinateOp(int op) {
        return (op >= OP_IMAGE_SAMPLE_IMPLICIT_LOD && op <= OP_IMAGE_WRITE)
                || op == OP_IMAGE_QUERY_LOD;
    }

    private static boolean isImageSampleOrFetchResultOp(int op) {
        return op >= OP_IMAGE_SAMPLE_IMPLICIT_LOD && op <= OP_IMAGE_READ;
    }

    private static int[] imageCoordinateOperandIds(Inst inst) {
        int op = inst.opcode;
        int[] w = inst.words;
        // All sample/fetch/gather/read/queryLod have: [1]=resType [2]=resId [3]=img [4]=coord
        if (w.length <= 4) {
            return new int[0];
        }
        boolean hasDrefOrComp = op == OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD
                || op == OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD
                || op == OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD
                || op == OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD
                || op == OP_IMAGE_GATHER
                || op == OP_IMAGE_DREF_GATHER;
        int maskIdx = hasDrefOrComp ? 6 : 5;
        List<Integer> ids = new ArrayList<>();
        ids.add(w[4]); // coordinate
        if (hasDrefOrComp && w.length > 5) {
            ids.add(w[5]); // Dref or Component
        }
        // Skip literal ImageOperands mask at maskIdx; any trailing operands are IDs (Bias, Lod, Grad, Offset...)
        for (int i = maskIdx + 1; i < w.length; i++) {
            ids.add(w[i]);
        }
        int[] out = new int[ids.size()];
        for (int i = 0; i < ids.size(); i++) {
            out[i] = ids.get(i);
        }
        return out;
    }

    private static boolean isFunctionScopePointer(
            int ptrId, Map<Integer, Inst> defById, Map<Integer, Integer> varStorageClass) {
        int root = rootVariable(ptrId, defById);
        return root != -1 && Integer.valueOf(STORAGE_CLASS_FUNCTION).equals(varStorageClass.get(root));
    }

    private static int rootVariable(int ptrId, Map<Integer, Inst> defById) {
        int cur = ptrId;
        for (int depth = 0; depth < 16; depth++) {
            Inst def = defById.get(cur);
            if (def == null) {
                return -1;
            }
            if (def.opcode == OP_VARIABLE) {
                return cur;
            }
            if ((def.opcode == OP_ACCESS_CHAIN || def.opcode == OP_IN_BOUNDS_ACCESS_CHAIN
                    || def.opcode == OP_PTR_ACCESS_CHAIN || def.opcode == OP_IN_BOUNDS_PTR_ACCESS_CHAIN)
                    && def.words.length >= 4) {
                cur = def.words[3];
            } else {
                return -1;
            }
        }
        return -1;
    }

    private static boolean isDerivedFromAny(int id, Set<Integer> targets, Map<Integer, Inst> defById) {
        if (targets.contains(id)) {
            return true;
        }
        int root = rootVariable(id, defById);
        return root != -1 && targets.contains(root);
    }

    private static int float32Width(int typeId, int f32TypeId, int[] vecF32Types) {
        if (typeId == f32TypeId) {
            return 1;
        }
        for (int n = 2; n <= 4; n++) {
            if (typeId == vecF32Types[n]) {
                return n;
            }
        }
        return 0;
    }

    private static int fp16TypeFor(
            int origType, int f32TypeId, int[] vecF32Types, int f16TypeId, int[] vecF16Types) {
        int w = float32Width(origType, f32TypeId, vecF32Types);
        return w == 1 ? f16TypeId : vecF16Types[w];
    }

    private static int[] floatOperandPositionsForConversion(Inst inst) {
        int op = inst.opcode;
        int len = inst.words.length;
        return switch (op) {
            case OP_VECTOR_SHUFFLE -> new int[]{3, 4};
            case OP_COMPOSITE_EXTRACT -> new int[]{3};
            case OP_SELECT -> new int[]{4, 5};
            case OP_EXT_INST -> range(5, len);
            default -> range(3, len);
        };
    }

    private static int[] floatOperandIdsForConversion(Inst inst) {
        int[] positions = floatOperandPositionsForConversion(inst);
        int[] ids = new int[positions.length];
        for (int i = 0; i < positions.length; i++) {
            ids[i] = inst.words[positions[i]];
        }
        return ids;
    }

    private static int[] valueOperandPositions(Inst inst) {
        int op = inst.opcode;
        int len = inst.words.length;
        return switch (op) {
            case OP_FUNCTION, OP_FUNCTION_PARAMETER, OP_FUNCTION_END, OP_VARIABLE,
                    OP_LABEL, OP_BRANCH, OP_LOOP_MERGE, OP_SELECTION_MERGE,
                    OP_RETURN, OP_KILL, OP_DEMOTE_TO_HELPER_INVOCATION, OP_UNREACHABLE,
                    OP_LINE, OP_NO_LINE -> new int[0];
            case OP_BRANCH_CONDITIONAL, OP_SWITCH, OP_RETURN_VALUE ->
                    len >= 2 ? new int[]{1} : new int[0];
            case OP_STORE, OP_COPY_MEMORY ->
                    len >= 3 ? new int[]{1, 2} : new int[0];
            case OP_COPY_MEMORY_SIZED ->
                    len >= 4 ? new int[]{1, 2, 3} : new int[0];
            case OP_LOAD ->
                    len >= 4 ? new int[]{3} : new int[0];
            case OP_FUNCTION_CALL -> range(4, len);
            case OP_EXT_INST -> range(5, len);
            case OP_VECTOR_SHUFFLE, OP_COMPOSITE_INSERT ->
                    len >= 5 ? new int[]{3, 4} : new int[0];
            case OP_COMPOSITE_EXTRACT ->
                    len >= 4 ? new int[]{3} : new int[0];
            case OP_PHI -> {
                int count = Math.max(0, (len - 3) / 2);
                int[] pos = new int[count];
                for (int i = 0; i < count; i++) {
                    pos[i] = 3 + i * 2;
                }
                yield pos;
            }
            case OP_IMAGE_SAMPLE_IMPLICIT_LOD, OP_IMAGE_SAMPLE_EXPLICIT_LOD,
                    OP_IMAGE_SAMPLE_PROJ_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_EXPLICIT_LOD,
                    OP_IMAGE_FETCH, OP_IMAGE_READ, OP_IMAGE_QUERY_LOD -> {
                // [3]=img, [4]=coord, [5]=literal mask (skip), [6..]=operand IDs
                if (len <= 5) {
                    yield range(3, len);
                }
                int[] pos = new int[len - 4];
                pos[0] = 3;
                pos[1] = 4;
                for (int i = 6; i < len; i++) {
                    pos[i - 4] = i;
                }
                yield pos;
            }
            case OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD,
                    OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD,
                    OP_IMAGE_GATHER, OP_IMAGE_DREF_GATHER -> {
                // [3]=img, [4]=coord, [5]=dref/comp, [6]=literal mask (skip), [7..]=operand IDs
                if (len <= 6) {
                    yield range(3, len);
                }
                int[] pos = new int[len - 4];
                pos[0] = 3;
                pos[1] = 4;
                pos[2] = 5;
                for (int i = 7; i < len; i++) {
                    pos[i - 4] = i;
                }
                yield pos;
            }
            case OP_IMAGE_WRITE -> {
                // [1]=img, [2]=coord, [3]=texel, [4]=literal mask (skip), [5..]=operand IDs
                if (len <= 4) {
                    yield range(1, len);
                }
                int[] pos = new int[len - 2];
                pos[0] = 1;
                pos[1] = 2;
                pos[2] = 3;
                for (int i = 5; i < len; i++) {
                    pos[i - 2] = i;
                }
                yield pos;
            }
            default -> inst.hasResultTypeAndId() ? range(3, len) : new int[0];
        };
    }

    private static int[] valueOperandIds(Inst inst) {
        int[] positions = valueOperandPositions(inst);
        int[] ids = new int[positions.length];
        for (int i = 0; i < positions.length; i++) {
            ids[i] = inst.words[positions[i]];
        }
        return ids;
    }

    private static int[] rewriteNonConvertedUsers(Inst inst, Map<Integer, Integer> backConvertId) {
        int[] positions = valueOperandPositions(inst);
        int[] copy = null;
        for (int pos : positions) {
            Integer replacement = backConvertId.get(inst.words[pos]);
            if (replacement != null) {
                if (copy == null) {
                    copy = inst.words.clone();
                }
                copy[pos] = replacement;
            }
        }
        return copy != null ? copy : inst.words;
    }

    private static int[] range(int fromInclusive, int toExclusive) {
        if (fromInclusive >= toExclusive) {
            return new int[0];
        }
        int[] out = new int[toExclusive - fromInclusive];
        for (int i = 0; i < out.length; i++) {
            out[i] = fromInclusive + i;
        }
        return out;
    }

    private static boolean isAnnotationOp(int op) {
        return op == OP_DECORATE || op == OP_MEMBER_DECORATE || op == OP_DECORATION_GROUP
                || op == OP_GROUP_DECORATE || op == OP_GROUP_MEMBER_DECORATE || op == OP_DECORATE_ID;
    }

    private static boolean isTypeOp(int op) {
        return op >= 19 && op <= 39; // OpTypeVoid(19) .. OpTypeForwardPointer(39)
    }

    private static int[] makeInst(int opcode, int... operands) {
        int wc = 1 + operands.length;
        int[] w = new int[wc];
        w[0] = (wc << 16) | (opcode & 0xFFFF);
        System.arraycopy(operands, 0, w, 1, operands.length);
        return w;
    }

    private static String decodeLiteralString(int[] words, int startWord) {
        byte[] buf = new byte[(words.length - startWord) * 4];
        int len = 0;
        for (int i = startWord; i < words.length; i++) {
            int w = words[i];
            for (int shift = 0; shift < 32; shift += 8) {
                byte b = (byte) ((w >>> shift) & 0xFF);
                if (b == 0) {
                    return new String(buf, 0, len, StandardCharsets.UTF_8);
                }
                buf[len++] = b;
            }
        }
        return new String(buf, 0, len, StandardCharsets.UTF_8);
    }

    private static List<Inst> parseInstructions(int[] words) {
        List<Inst> list = new ArrayList<>();
        int idx = HEADER_WORDS;
        while (idx < words.length) {
            int head = words[idx];
            int wc = head >>> 16;
            int op = head & 0xFFFF;
            if (wc <= 0 || idx + wc > words.length) {
                return null;
            }
            int[] instWords = Arrays.copyOfRange(words, idx, idx + wc);
            list.add(new Inst(op, instWords));
            idx += wc;
        }
        return list;
    }

    private static final class Inst {
        final int opcode;
        final int[] words;

        Inst(int opcode, int[] words) {
            this.opcode = opcode;
            this.words = words;
        }

        boolean hasResultTypeAndId() {
            if (words.length < 3) {
                return false;
            }
            // Opcodes in function bodies / global constants that have both ResultType ([1]) and ResultId ([2])
            return switch (opcode) {
                case OP_UNDEF, OP_EXT_INST, OP_CONSTANT, OP_CONSTANT_COMPOSITE,
                        OP_FUNCTION, OP_FUNCTION_PARAMETER, OP_FUNCTION_CALL,
                        OP_VARIABLE, OP_LOAD, OP_ACCESS_CHAIN, OP_IN_BOUNDS_ACCESS_CHAIN,
                        OP_PTR_ACCESS_CHAIN, OP_IN_BOUNDS_PTR_ACCESS_CHAIN,
                        OP_VECTOR_SHUFFLE, OP_COMPOSITE_CONSTRUCT, OP_COMPOSITE_EXTRACT,
                        OP_COMPOSITE_INSERT, OP_TRANSPOSE, OP_SAMPLED_IMAGE,
                        OP_IMAGE_SAMPLE_IMPLICIT_LOD, OP_IMAGE_SAMPLE_EXPLICIT_LOD,
                        OP_IMAGE_SAMPLE_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_DREF_EXPLICIT_LOD,
                        OP_IMAGE_SAMPLE_PROJ_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_EXPLICIT_LOD,
                        OP_IMAGE_SAMPLE_PROJ_DREF_IMPLICIT_LOD, OP_IMAGE_SAMPLE_PROJ_DREF_EXPLICIT_LOD,
                        OP_IMAGE_FETCH, OP_IMAGE_GATHER, OP_IMAGE_DREF_GATHER,
                        OP_IMAGE_READ, OP_IMAGE_QUERY_LOD, OP_PHI, OP_SELECT -> true;
                default -> (opcode >= 83 && opcode <= 85)
                        || (opcode >= 100 && opcode <= 207)
                        || (opcode >= 209 && opcode <= 217)
                        || (opcode >= 227 && opcode <= 236);
            };
        }
    }
}
