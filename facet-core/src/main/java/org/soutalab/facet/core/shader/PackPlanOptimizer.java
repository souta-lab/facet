package org.soutalab.facet.core.shader;

import org.soutalab.facet.core.shader.PackExecutionPlan.BarrierSpec;
import org.soutalab.facet.core.shader.PackExecutionPlan.OrderedPass;
import org.soutalab.facet.core.shader.PackExecutionPlan.PassViewport;
import org.soutalab.facet.core.shader.PackExecutionPlan.RenderTargetSpec;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The load-time RenderGraph optimizer for {@link PackExecutionPlan}: a pure pass over
 * the compiler's assembled plan, run once per pack load before the plan reaches the
 * executor. It derives target lifetimes from the pass list's declared read/write edges
 * and applies four behaviour-preserving transformations:
 *
 * <ol>
 *   <li><b>Identity-copy (no-op) fullscreen pass removal.</b> A fullscreen pass whose
 *   fragment SPIR-V is statically proven to be a side-effect-free identity copy
 *   ({@code texelFetch(colortexK, ivec2(gl_FragCoord.xy), 0)} stored unchanged to
 *   {@code location 0}, single output {@code colortexK}, blend off, full RGBA write
 *   mask, full viewport, no extra target flips, and {@code colortexK} already written
 *   earlier in the frame or non-clearing) is removed from the plan altogether (no draw,
 *   no flip). Any non-empty barrier it carried is propagated to the next surviving
 *   pass so compute-to-graphics ordering is never lost.</li>
 *   <li><b>Target lifetime analysis &amp; dead target pruning.</b> Computes first/last
 *   read and write pass indices for every target and prunes unreferenced targets outside
 *   the executor's fixed vocabulary.</li>
 *   <li><b>Liveness-driven dead output elimination.</b> For any fullscreen pass {@code i}
 *   writing a clearing colour target {@code colortexK} ({@code clear == true}, i.e. not
 *   a cross-frame history buffer) that is either never read by any later pass
 *   ({@code i >= lastRead}) or provably overwritten in full before the next read, marks
 *   {@code colortexK} as dead on pass {@code i} and removes it from {@code flipTargets}.
 *   The executor drops dead outputs to {@code VK_NULL_HANDLE} with
 *   {@code DONT_CARE/DONT_CARE} while keeping pipeline format compatibility.</li>
 *   <li><b>Redundant barrier elimination.</b> Replaces global {@link BarrierSpec} edges
 *   on fullscreen passes that hazard against no earlier pass (and have no pending
 *   compute edge) with {@link BarrierSpec#NONE}.</li>
 * </ol>
 */
public final class PackPlanOptimizer {

    // SPIR-V opcodes for static analysis.
    private static final int SPIRV_MAGIC = 0x07230203;
    private static final int OP_NAME = 5;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_NULL = 46;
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
    private static final int OP_COPY_OBJECT = 83;
    private static final int OP_IMAGE_FETCH = 95;
    private static final int OP_IMAGE_WRITE = 99;
    private static final int OP_IMAGE = 100;
    private static final int OP_CONVERT_F_TO_S = 110;
    private static final int OP_ATOMIC_FIRST = 227;
    private static final int OP_ATOMIC_LAST = 246;
    private static final int OP_DEMOTE_TO_HELPER = 238;
    private static final int OP_BRANCH_CONDITIONAL = 250;
    private static final int OP_SWITCH = 251;
    private static final int OP_KILL = 252;
    private static final int OP_TERMINATE_INVOCATION = 4416;
    private static final int OP_ATOMIC_FMIN_EXT = 5614;
    private static final int OP_ATOMIC_FMAX_EXT = 5615;
    private static final int OP_ATOMIC_FADD_EXT = 6035;

    private static final int STORAGE_UNIFORM_CONSTANT = 0;
    private static final int STORAGE_INPUT = 1;
    private static final int STORAGE_OUTPUT = 3;
    private static final int STORAGE_FUNCTION = 7;

    private static final int DECORATION_BUILT_IN = 11;
    private static final int DECORATION_LOCATION = 30;
    private static final int DECORATION_BINDING = 33;
    private static final int BUILT_IN_FRAG_COORD = 15;
    private static final int IMAGE_OPERAND_LOD_BIT = 0x2;

    private PackPlanOptimizer() {
    }

    /**
     * One target's lifetime over the plan's pass list: pass indices of its first and
     * last write and its first and last read. An index of -1 means the event never
     * happens; a target with all four at -1 is referenced by no pass.
     */
    public record TargetLifetime(int firstWrite, int lastWrite, int firstRead, int lastRead) {

        public static final TargetLifetime UNREFERENCED = new TargetLifetime(-1, -1, -1, -1);

        /** {@return whether any pass reads or writes the target}. */
        public boolean referenced() {
            return this.firstWrite >= 0 || this.firstRead >= 0;
        }

        /** {@return the first pass index that reads or writes the target, or -1}. */
        public int firstUse() {
            int first = Integer.MAX_VALUE;
            if (this.firstWrite >= 0) {
                first = Math.min(first, this.firstWrite);
            }
            if (this.firstRead >= 0) {
                first = Math.min(first, this.firstRead);
            }
            return first == Integer.MAX_VALUE ? -1 : first;
        }

        /** {@return the last pass index that reads or writes the target, or -1}. */
        public int lastUse() {
            return Math.max(this.lastWrite, this.lastRead);
        }
    }

    /**
     * The optimizer's output: the plan's (possibly pruned) target list, the pass list
     * with no-op passes removed, dead outputs marked, and eliminated barriers replaced,
     * the lifetime of every named target the pass list mentions, and the change report
     * for the compiler's load log.
     */
    public record Result(
            List<RenderTargetSpec> renderTargets,
            List<OrderedPass> passes,
            Map<String, TargetLifetime> lifetimes,
            List<String> prunedTargetNames,
            List<String> eliminatedBarrierPassNames,
            List<String> removedNoOpPassNames,
            Map<String, List<String>> deadOutputsByPass) {

        public Result {
            renderTargets = List.copyOf(renderTargets);
            passes = List.copyOf(passes);
            lifetimes = Map.copyOf(lifetimes);
            prunedTargetNames = List.copyOf(prunedTargetNames);
            eliminatedBarrierPassNames = List.copyOf(eliminatedBarrierPassNames);
            removedNoOpPassNames = List.copyOf(removedNoOpPassNames);
            Map<String, List<String>> copiedDead = new LinkedHashMap<>();
            deadOutputsByPass.forEach((k, v) -> copiedDead.put(k, List.copyOf(v)));
            deadOutputsByPass = Map.copyOf(copiedDead);
        }

        public Result(
                List<RenderTargetSpec> renderTargets,
                List<OrderedPass> passes,
                Map<String, TargetLifetime> lifetimes,
                List<String> prunedTargetNames,
                List<String> eliminatedBarrierPassNames) {
            this(renderTargets, passes, lifetimes, prunedTargetNames,
                    eliminatedBarrierPassNames, List.of(), Map.of());
        }
    }

    private static final List<String> EXECUTOR_ADDRESSED_PREFIXES =
            List.of("colortex", "depthtex", "shadowtex", "shadowcolor");

    /**
     * Runs the optimizer over one assembled plan.
     *
     * @param targets the compiler's render target list (not mutated)
     * @param passes  the compiler's ordered pass list (not mutated)
     * @return the optimized lists plus the lifetime analysis and the change report
     */
    public static Result optimize(List<RenderTargetSpec> targets, List<OrderedPass> passes) {
        return optimize(targets, passes, Map.of());
    }

    public static Result optimize(List<RenderTargetSpec> targets, List<OrderedPass> passes,
                                  Map<String, Map<Integer, String>> bindingNamesByPass) {
        Map<String, Map<Integer, String>> bindingMap =
                bindingNamesByPass == null ? Map.of() : bindingNamesByPass;
        Map<String, RenderTargetSpec> specByName = new HashMap<>(targets.size() * 2);
        for (RenderTargetSpec spec : targets) {
            specByName.put(spec.name(), spec);
        }

        // 1. Identity-copy (no-op) fullscreen pass removal.
        List<OrderedPass> afterNoOp = new ArrayList<>(passes.size());
        List<String> removedNoOp = new ArrayList<>();
        Set<String> writtenTargets = new HashSet<>();
        BarrierSpec carriedBarrier = BarrierSpec.NONE;
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            boolean hasFollowingPass = (i + 1) < passes.size();
            boolean canPropagateBarrier = hasFollowingPass
                    || (BarrierSpec.NONE.equals(pass.barrier())
                    && BarrierSpec.NONE.equals(carriedBarrier));
            Map<Integer, String> passBindings = bindingMap.getOrDefault(pass.name(), Map.of());
            if (canPropagateBarrier && isIdentityCopyPass(pass, specByName, writtenTargets, passBindings)) {
                carriedBarrier = mergeBarriers(carriedBarrier, pass.barrier());
                removedNoOp.add(pass.name());
                continue;
            }
            if (!BarrierSpec.NONE.equals(carriedBarrier)) {
                pass = withBarrier(pass, mergeBarriers(carriedBarrier, pass.barrier()));
                carriedBarrier = BarrierSpec.NONE;
            }
            afterNoOp.add(pass);
            writtenTargets.addAll(pass.outputTargets());
            writtenTargets.addAll(flipTargetsOf(pass));
        }

        // 2. Target lifetime analysis & dead target pruning.
        Map<String, TargetLifetime> lifetimes = computeLifetimes(afterNoOp);

        List<RenderTargetSpec> keptTargets = new ArrayList<>(targets.size());
        List<String> pruned = new ArrayList<>();
        for (RenderTargetSpec spec : targets) {
            TargetLifetime lifetime = lifetimes.getOrDefault(spec.name(), TargetLifetime.UNREFERENCED);
            if (!lifetime.referenced() && !isExecutorAddressed(spec.name())) {
                pruned.add(spec.name());
            } else {
                keptTargets.add(spec);
            }
        }

        // 3. Liveness-driven dead output marking on fullscreen passes.
        List<OrderedPass> afterDeadOutputs = new ArrayList<>(afterNoOp.size());
        Map<String, List<String>> deadOutputsByPass = new LinkedHashMap<>();
        for (int i = 0; i < afterNoOp.size(); i++) {
            OrderedPass pass = afterNoOp.get(i);
            if (isDeadOutputEligible(pass) && !pass.outputTargets().isEmpty()) {
                List<String> dead = new ArrayList<>();
                for (String output : pass.outputTargets()) {
                    if (isDeadOutputAt(i, output, afterNoOp, specByName)) {
                        dead.add(output);
                    }
                }
                if (!dead.isEmpty()) {
                    List<String> newFlips = new ArrayList<>(flipTargetsOf(pass));
                    newFlips.removeAll(dead);
                    pass = withDeadOutputsAndFlips(pass, dead, newFlips);
                    deadOutputsByPass.put(pass.name(), List.copyOf(dead));
                }
            }
            afterDeadOutputs.add(pass);
        }

        // 4. Redundant barrier elimination.
        List<OrderedPass> optimizedPasses = new ArrayList<>(afterDeadOutputs.size());
        List<String> eliminated = new ArrayList<>();
        Map<String, Integer> lastWrite = new HashMap<>();
        Map<String, Integer> lastRead = new HashMap<>();
        boolean computeEdgePending = false;
        for (int i = 0; i < afterDeadOutputs.size(); i++) {
            OrderedPass pass = afterDeadOutputs.get(i);
            boolean hazard = hasHazard(pass, lastWrite, lastRead);
            boolean drop = i > 0 && !computeEdgePending && !hazard && isBarrierEliminable(pass)
                    && !BarrierSpec.NONE.equals(pass.barrier());
            if (drop) {
                optimizedPasses.add(withBarrier(pass, BarrierSpec.NONE));
                eliminated.add(pass.name());
            } else {
                optimizedPasses.add(pass);
                if (!(pass instanceof OrderedPass.ComputePass)
                        && !BarrierSpec.NONE.equals(pass.barrier())) {
                    computeEdgePending = false;
                }
            }
            if (pass instanceof OrderedPass.ComputePass) {
                computeEdgePending = true;
            }
            for (String input : pass.inputTargets()) {
                lastRead.put(input, i);
            }
            for (String mipInput : pass.mipmappedInputs()) {
                lastRead.put(mipInput, i);
            }
            for (String output : pass.outputTargets()) {
                lastWrite.put(output, i);
            }
            for (String flip : flipTargetsOf(pass)) {
                lastWrite.put(flip, i);
            }
        }
        return new Result(keptTargets, optimizedPasses, lifetimes, pruned, eliminated,
                removedNoOp, deadOutputsByPass);
    }

    /**
     * {@return whether {@code pass} is a provably side-effect-free identity-copy
     * fullscreen pass that can be omitted from the plan without changing rendered output}.
     */
    private static boolean isIdentityCopyPass(OrderedPass pass,
                                              Map<String, RenderTargetSpec> specByName,
                                              Set<String> writtenTargets,
                                              Map<Integer, String> bindingNames) {
        if (!isDeadOutputEligible(pass)) {
            return false;
        }
        if (pass.outputTargets().size() != 1) {
            return false;
        }
        String target = pass.outputTargets().get(0);
        // Must not flip any target other than its single output (otherwise removing
        // the pass would drop an explicit flip.* directive on another target).
        List<String> flips = flipTargetsOf(pass);
        for (String flip : flips) {
            if (!flip.equals(target)) {
                return false;
            }
        }
        PassViewport viewport = viewportOf(pass);
        if (viewport == null || !viewport.isFull()) {
            return false;
        }
        BlendStateSpec blend = blendSpecOf(pass);
        if (blend != null) {
            AttachmentBlendSpec att = blend.forAttachment(0);
            if (att.blendEnabled() || att.colorWriteMask() != AttachmentBlendSpec.WRITE_RGBA) {
                return false;
            }
        }
        // If target clears on first write of the frame, an earlier pass must already
        // have written (and cleared) it; otherwise omitting this pass would skip the
        // frame-head clear.
        RenderTargetSpec spec = specByName.get(target);
        if (spec == null) {
            return false;
        }
        if (spec.clear() && !writtenTargets.contains(target)) {
            return false;
        }
        SpirvModuleBundle program = pass.program().orElse(null);
        if (program == null) {
            return false;
        }
        return isIdentityCopyFragment(program.fragmentWords(), target,
                pass.inputTargets(), bindingNames);
    }

    /**
     * Statically inspects a fragment SPIR-V module to prove it is a pure identity copy
     * of {@code expectedTargetName} at exact fragment pixel coordinates:
     * {@code outLocation0 = texelFetch(expectedTargetName, ivec2(gl_FragCoord.xy), 0)},
     * with no other outputs, no discard, no branches, no function calls, and no storage
     * or atomic side effects.
     */
    public static boolean isIdentityCopyFragment(int[] words, String expectedTargetName) {
        return isIdentityCopyFragment(words, expectedTargetName, List.of(), Map.of());
    }

    public static boolean isIdentityCopyFragment(int[] words, String expectedTargetName,
                                                 List<String> passInputTargets,
                                                 Map<Integer, String> bindingNames) {
        if (words == null || words.length < 5 || words[0] != SPIRV_MAGIC
                || expectedTargetName == null || expectedTargetName.isEmpty()) {
            return false;
        }
        Map<Integer, String> names = new HashMap<>();
        Map<Integer, Integer> varStorageClass = new HashMap<>();
        Map<Integer, Integer> locations = new HashMap<>();
        Map<Integer, Integer> bindings = new HashMap<>();
        Map<Integer, Integer> builtIns = new HashMap<>();
        Set<Integer> entryInterface = new HashSet<>();
        Map<Integer, Integer> intConstants = new HashMap<>();
        Set<Integer> nullConstants = new HashSet<>();
        // Instruction tracking for SSA + single-store Function local variables.
        Map<Integer, int[]> instByResult = new HashMap<>();
        Map<Integer, Integer> accessChainBase = new HashMap<>();
        Map<Integer, Integer> singleStoreValue = new HashMap<>();
        Set<Integer> multiStoreTargets = new HashSet<>();

        int outputStoreCount = 0;
        int outputStoreVar = -1;
        int outputStoreVal = -1;
        int uniformConstantVarCount = 0;

        int i = 5;
        while (i < words.length) {
            int wordCount = words[i] >>> 16;
            int opcode = words[i] & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                return false;
            }
            // Reject side effects, discard, control-flow branching, and non-inlined calls.
            if (opcode == OP_IMAGE_WRITE
                    || opcode == OP_KILL
                    || opcode == OP_DEMOTE_TO_HELPER
                    || opcode == OP_TERMINATE_INVOCATION
                    || opcode == OP_FUNCTION_CALL
                    || opcode == OP_BRANCH_CONDITIONAL
                    || opcode == OP_SWITCH
                    || (opcode >= OP_ATOMIC_FIRST && opcode <= OP_ATOMIC_LAST)
                    || opcode == OP_ATOMIC_FMIN_EXT
                    || opcode == OP_ATOMIC_FMAX_EXT
                    || opcode == OP_ATOMIC_FADD_EXT) {
                return false;
            }
            switch (opcode) {
                case OP_NAME -> {
                    if (wordCount >= 3) {
                        names.put(words[i + 1], readSpirvString(words, i + 2, i + wordCount));
                    }
                }
                case OP_ENTRY_POINT -> {
                    int nameStart = i + 3;
                    int nameLen = spirvStringWordLength(words, nameStart, i + wordCount);
                    for (int k = nameStart + nameLen; k < i + wordCount; k++) {
                        entryInterface.add(words[k]);
                    }
                }
                case OP_CONSTANT -> {
                    if (wordCount == 4) {
                        intConstants.put(words[i + 2], words[i + 3]);
                    }
                }
                case OP_CONSTANT_NULL -> {
                    if (wordCount >= 3) {
                        nullConstants.add(words[i + 2]);
                    }
                }
                case OP_VARIABLE -> {
                    if (wordCount >= 4) {
                        varStorageClass.put(words[i + 2], words[i + 3]);
                        if (words[i + 3] == STORAGE_UNIFORM_CONSTANT) {
                            uniformConstantVarCount++;
                        }
                    }
                }
                case OP_DECORATE -> {
                    if (wordCount >= 4) {
                        int target = words[i + 1];
                        int deco = words[i + 2];
                        if (deco == DECORATION_LOCATION) {
                            locations.put(target, words[i + 3]);
                        } else if (deco == DECORATION_BINDING) {
                            bindings.put(target, words[i + 3]);
                        } else if (deco == DECORATION_BUILT_IN) {
                            builtIns.put(target, words[i + 3]);
                        }
                    }
                }
                case OP_ACCESS_CHAIN, OP_IN_BOUNDS_ACCESS_CHAIN -> {
                    if (wordCount >= 4) {
                        int res = words[i + 2];
                        accessChainBase.put(res, words[i + 3]);
                        int[] slice = new int[wordCount];
                        System.arraycopy(words, i, slice, 0, wordCount);
                        instByResult.put(res, slice);
                    }
                }
                case OP_LOAD, OP_VECTOR_SHUFFLE, OP_COMPOSITE_CONSTRUCT,
                        OP_COMPOSITE_EXTRACT, OP_COPY_OBJECT,
                        OP_IMAGE_FETCH, OP_IMAGE, OP_CONVERT_F_TO_S -> {
                    if (wordCount >= 3) {
                        int[] slice = new int[wordCount];
                        System.arraycopy(words, i, slice, 0, wordCount);
                        instByResult.put(words[i + 2], slice);
                    }
                }
                case OP_STORE -> {
                    if (wordCount < 3) {
                        return false;
                    }
                    int ptr = words[i + 1];
                    int val = words[i + 2];
                    int rootVar = resolveRootPointer(ptr, accessChainBase);
                    Integer sc = varStorageClass.get(rootVar);
                    if (sc == null) {
                        return false;
                    }
                    if (sc == STORAGE_FUNCTION) {
                        if (ptr != rootVar) {
                            // Partial store into a local aggregate: track conservatively as multi.
                            multiStoreTargets.add(rootVar);
                        } else if (singleStoreValue.containsKey(rootVar)) {
                            multiStoreTargets.add(rootVar);
                        } else {
                            singleStoreValue.put(rootVar, val);
                        }
                    } else if (sc == STORAGE_OUTPUT) {
                        if (ptr != rootVar) {
                            // Partial component store to Output is not a full RGBA passthrough.
                            return false;
                        }
                        outputStoreCount++;
                        outputStoreVar = rootVar;
                        outputStoreVal = val;
                    } else {
                        // Store to StorageBuffer / Workgroup / PhysicalStorageBuffer / etc.
                        return false;
                    }
                }
                default -> {
                }
            }
            i += wordCount;
        }

        // Must have exactly one Output interface variable, at location 0, not a BuiltIn.
        int outputVarCount = 0;
        int soleOutputVar = -1;
        for (Map.Entry<Integer, Integer> entry : varStorageClass.entrySet()) {
            if (entry.getValue() == STORAGE_OUTPUT && entryInterface.contains(entry.getKey())) {
                outputVarCount++;
                soleOutputVar = entry.getKey();
            }
        }
        if (outputVarCount != 1 || outputStoreCount != 1 || outputStoreVar != soleOutputVar) {
            return false;
        }
        if (builtIns.containsKey(soleOutputVar)) {
            return false;
        }
        if (locations.getOrDefault(soleOutputVar, -1) != 0) {
            return false;
        }

        // Trace stored value to an OpImageFetch.
        int fetchId = resolveIdentityValue(outputStoreVal, instByResult, varStorageClass,
                singleStoreValue, multiStoreTargets, 0);
        int[] fetchInst = instByResult.get(fetchId);
        if (fetchInst == null || (fetchInst[0] & 0xFFFF) != OP_IMAGE_FETCH || fetchInst.length < 5) {
            return false;
        }

        // Check ImageOperands: none, or Lod == 0 only.
        if (fetchInst.length > 5) {
            int operandsMask = fetchInst[5];
            if (operandsMask != IMAGE_OPERAND_LOD_BIT || fetchInst.length != 7) {
                return false;
            }
            int lodId = fetchInst[6];
            boolean isZero = nullConstants.contains(lodId)
                    || Integer.valueOf(0).equals(intConstants.get(lodId));
            if (!isZero) {
                return false;
            }
        }

        // Check Image operand traces to UniformConstant variable named expectedTargetName.
        int imageVar = resolveImageVariable(fetchInst[3], instByResult, varStorageClass,
                singleStoreValue, multiStoreTargets, 0);
        if (imageVar < 0) {
            return false;
        }
        String rawName = names.get(imageVar);
        if (rawName == null || rawName.isEmpty()) {
            Integer bindingNum = bindings.get(imageVar);
            if (bindingNum != null && bindingNames != null) {
                rawName = bindingNames.get(bindingNum);
            }
        }
        if (rawName != null && !rawName.isEmpty()) {
            String canonicalName = PackImageNames.canonical(rawName);
            if (!expectedTargetName.equals(canonicalName)) {
                return false;
            }
        } else {
            // Optimized SPIR-V from shaderc strips OpName debug instructions.
            // When no binding-name map was supplied, accept only if there is a
            // single UniformConstant variable in the module and passInputTargets
            // declares solely expectedTargetName.
            boolean soleTargetMatch = uniformConstantVarCount == 1
                    && passInputTargets != null
                    && passInputTargets.size() == 1
                    && expectedTargetName.equals(passInputTargets.get(0));
            if (!soleTargetMatch) {
                return false;
            }
        }

        // Check Coordinate operand traces to ivec2(gl_FragCoord.xy).
        return isFragCoordXYInt(fetchInst[4], instByResult, varStorageClass, builtIns,
                intConstants, nullConstants, singleStoreValue, multiStoreTargets, 0);
    }

    private static int resolveRootPointer(int ptr, Map<Integer, Integer> accessChainBase) {
        int cur = ptr;
        for (int depth = 0; depth < 16; depth++) {
            Integer base = accessChainBase.get(cur);
            if (base == null) {
                return cur;
            }
            cur = base;
        }
        return cur;
    }

    private static int resolveIdentityValue(int id,
                                            Map<Integer, int[]> instByResult,
                                            Map<Integer, Integer> varStorageClass,
                                            Map<Integer, Integer> singleStoreValue,
                                            Set<Integer> multiStoreTargets,
                                            int depth) {
        if (depth > 16) {
            return -1;
        }
        int[] inst = instByResult.get(id);
        if (inst == null) {
            return id;
        }
        int op = inst[0] & 0xFFFF;
        if (op == OP_COPY_OBJECT && inst.length >= 4) {
            return resolveIdentityValue(inst[3], instByResult, varStorageClass,
                    singleStoreValue, multiStoreTargets, depth + 1);
        }
        if (op == OP_LOAD && inst.length >= 4) {
            int ptr = inst[3];
            Integer sc = varStorageClass.get(ptr);
            if (sc != null && sc == STORAGE_FUNCTION && !multiStoreTargets.contains(ptr)) {
                Integer stored = singleStoreValue.get(ptr);
                if (stored != null) {
                    return resolveIdentityValue(stored, instByResult, varStorageClass,
                            singleStoreValue, multiStoreTargets, depth + 1);
                }
            }
            return id;
        }
        if (op == OP_VECTOR_SHUFFLE && inst.length == 9
                && inst[5] == 0 && inst[6] == 1 && inst[7] == 2 && inst[8] == 3) {
            return resolveIdentityValue(inst[3], instByResult, varStorageClass,
                    singleStoreValue, multiStoreTargets, depth + 1);
        }
        if (op == OP_COMPOSITE_CONSTRUCT && inst.length == 7) {
            // vec4(v.x, v.y, v.z, v.w) -> v
            int commonSrc = -1;
            for (int c = 0; c < 4; c++) {
                int[] ext = instByResult.get(inst[3 + c]);
                if (ext == null || (ext[0] & 0xFFFF) != OP_COMPOSITE_EXTRACT
                        || ext.length != 5 || ext[4] != c) {
                    return id;
                }
                int src = resolveIdentityValue(ext[3], instByResult, varStorageClass,
                        singleStoreValue, multiStoreTargets, depth + 1);
                if (c == 0) {
                    commonSrc = src;
                } else if (src != commonSrc) {
                    return id;
                }
            }
            return commonSrc;
        }
        return id;
    }

    private static int resolveImageVariable(int id,
                                            Map<Integer, int[]> instByResult,
                                            Map<Integer, Integer> varStorageClass,
                                            Map<Integer, Integer> singleStoreValue,
                                            Set<Integer> multiStoreTargets,
                                            int depth) {
        if (depth > 8) {
            return -1;
        }
        int[] inst = instByResult.get(id);
        if (inst == null) {
            return -1;
        }
        int op = inst[0] & 0xFFFF;
        if (op == OP_IMAGE && inst.length >= 4) {
            return resolveImageVariable(inst[3], instByResult, varStorageClass,
                    singleStoreValue, multiStoreTargets, depth + 1);
        }
        if (op == OP_COPY_OBJECT && inst.length >= 4) {
            return resolveImageVariable(inst[3], instByResult, varStorageClass,
                    singleStoreValue, multiStoreTargets, depth + 1);
        }
        if (op == OP_LOAD && inst.length >= 4) {
            int ptr = inst[3];
            Integer sc = varStorageClass.get(ptr);
            if (sc != null && sc == STORAGE_UNIFORM_CONSTANT) {
                return ptr;
            }
            if (sc != null && sc == STORAGE_FUNCTION && !multiStoreTargets.contains(ptr)) {
                Integer stored = singleStoreValue.get(ptr);
                if (stored != null) {
                    return resolveImageVariable(stored, instByResult, varStorageClass,
                            singleStoreValue, multiStoreTargets, depth + 1);
                }
            }
        }
        return -1;
    }

    private static boolean isFragCoordXYInt(int id,
                                            Map<Integer, int[]> instByResult,
                                            Map<Integer, Integer> varStorageClass,
                                            Map<Integer, Integer> builtIns,
                                            Map<Integer, Integer> intConstants,
                                            Set<Integer> nullConstants,
                                            Map<Integer, Integer> singleStoreValue,
                                            Set<Integer> multiStoreTargets,
                                            int depth) {
        if (depth > 12) {
            return false;
        }
        int resolved = resolveIdentityValue(id, instByResult, varStorageClass,
                singleStoreValue, multiStoreTargets, 0);
        int[] inst = instByResult.get(resolved);
        if (inst == null) {
            return false;
        }
        int op = inst[0] & 0xFFFF;
        if (op == OP_CONVERT_F_TO_S && inst.length >= 4) {
            return isFragCoordXYFloat(inst[3], instByResult, varStorageClass, builtIns,
                    intConstants, nullConstants, singleStoreValue, multiStoreTargets, depth + 1);
        }
        if (op == OP_COMPOSITE_CONSTRUCT && inst.length == 5) {
            // ivec2(int(gl_FragCoord.x), int(gl_FragCoord.y))
            int[] xInst = instByResult.get(resolveIdentityValue(inst[3], instByResult,
                    varStorageClass, singleStoreValue, multiStoreTargets, 0));
            int[] yInst = instByResult.get(resolveIdentityValue(inst[4], instByResult,
                    varStorageClass, singleStoreValue, multiStoreTargets, 0));
            if (xInst == null || yInst == null
                    || (xInst[0] & 0xFFFF) != OP_CONVERT_F_TO_S || xInst.length < 4
                    || (yInst[0] & 0xFFFF) != OP_CONVERT_F_TO_S || yInst.length < 4) {
                return false;
            }
            return isFragCoordComponent(xInst[3], 0, instByResult, varStorageClass, builtIns,
                    intConstants, nullConstants, singleStoreValue, multiStoreTargets)
                    && isFragCoordComponent(yInst[3], 1, instByResult, varStorageClass, builtIns,
                    intConstants, nullConstants, singleStoreValue, multiStoreTargets);
        }
        return false;
    }

    private static boolean isFragCoordXYFloat(int id,
                                              Map<Integer, int[]> instByResult,
                                              Map<Integer, Integer> varStorageClass,
                                              Map<Integer, Integer> builtIns,
                                              Map<Integer, Integer> intConstants,
                                              Set<Integer> nullConstants,
                                              Map<Integer, Integer> singleStoreValue,
                                              Set<Integer> multiStoreTargets,
                                              int depth) {
        if (depth > 12) {
            return false;
        }
        int resolved = resolveIdentityValue(id, instByResult, varStorageClass,
                singleStoreValue, multiStoreTargets, 0);
        int[] inst = instByResult.get(resolved);
        if (inst == null) {
            return false;
        }
        int op = inst[0] & 0xFFFF;
        if (op == OP_VECTOR_SHUFFLE && inst.length == 7 && inst[5] == 0 && inst[6] == 1) {
            return isFragCoordVec4(inst[3], instByResult, varStorageClass, builtIns,
                    singleStoreValue, multiStoreTargets);
        }
        if (op == OP_COMPOSITE_CONSTRUCT && inst.length == 5) {
            return isFragCoordComponent(inst[3], 0, instByResult, varStorageClass, builtIns,
                    intConstants, nullConstants, singleStoreValue, multiStoreTargets)
                    && isFragCoordComponent(inst[4], 1, instByResult, varStorageClass, builtIns,
                    intConstants, nullConstants, singleStoreValue, multiStoreTargets);
        }
        return false;
    }

    private static boolean isFragCoordComponent(int id, int expectedComponent,
                                                Map<Integer, int[]> instByResult,
                                                Map<Integer, Integer> varStorageClass,
                                                Map<Integer, Integer> builtIns,
                                                Map<Integer, Integer> intConstants,
                                                Set<Integer> nullConstants,
                                                Map<Integer, Integer> singleStoreValue,
                                                Set<Integer> multiStoreTargets) {
        int resolved = resolveIdentityValue(id, instByResult, varStorageClass,
                singleStoreValue, multiStoreTargets, 0);
        int[] inst = instByResult.get(resolved);
        if (inst == null) {
            return false;
        }
        int op = inst[0] & 0xFFFF;
        if (op == OP_COMPOSITE_EXTRACT && inst.length == 5 && inst[4] == expectedComponent) {
            return isFragCoordVec4(inst[3], instByResult, varStorageClass, builtIns,
                    singleStoreValue, multiStoreTargets);
        }
        if (op == OP_LOAD && inst.length >= 4) {
            int[] ac = instByResult.get(inst[3]);
            if (ac != null && ((ac[0] & 0xFFFF) == OP_ACCESS_CHAIN
                    || (ac[0] & 0xFFFF) == OP_IN_BOUNDS_ACCESS_CHAIN) && ac.length == 5) {
                int base = ac[3];
                int idxId = ac[4];
                Integer sc = varStorageClass.get(base);
                if (sc != null && sc == STORAGE_INPUT
                        && Integer.valueOf(BUILT_IN_FRAG_COORD).equals(builtIns.get(base))) {
                    int idx = nullConstants.contains(idxId) ? 0
                            : intConstants.getOrDefault(idxId, -1);
                    return idx == expectedComponent;
                }
            }
        }
        return false;
    }

    private static boolean isFragCoordVec4(int id,
                                           Map<Integer, int[]> instByResult,
                                           Map<Integer, Integer> varStorageClass,
                                           Map<Integer, Integer> builtIns,
                                           Map<Integer, Integer> singleStoreValue,
                                           Set<Integer> multiStoreTargets) {
        int resolved = resolveIdentityValue(id, instByResult, varStorageClass,
                singleStoreValue, multiStoreTargets, 0);
        int[] inst = instByResult.get(resolved);
        if (inst == null || (inst[0] & 0xFFFF) != OP_LOAD || inst.length < 4) {
            return false;
        }
        int ptr = inst[3];
        Integer sc = varStorageClass.get(ptr);
        return sc != null && sc == STORAGE_INPUT
                && Integer.valueOf(BUILT_IN_FRAG_COORD).equals(builtIns.get(ptr));
    }

    private static String readSpirvString(int[] words, int start, int end) {
        StringBuilder sb = new StringBuilder();
        for (int w = start; w < end; w++) {
            int word = words[w];
            for (int b = 0; b < 4; b++) {
                int ch = (word >>> (b * 8)) & 0xFF;
                if (ch == 0) {
                    return sb.toString();
                }
                sb.append((char) ch);
            }
        }
        return sb.toString();
    }

    private static int spirvStringWordLength(int[] words, int start, int end) {
        for (int w = start; w < end; w++) {
            int word = words[w];
            for (int b = 0; b < 4; b++) {
                if (((word >>> (b * 8)) & 0xFF) == 0) {
                    return w - start + 1;
                }
            }
        }
        return Math.max(0, end - start);
    }

    /**
     * {@return whether output {@code target} written by fullscreen pass {@code passIndex}
     * is dead}: {@code target} must be a clearing colour target ({@code clear == true},
     * never a cross-frame history buffer) that is neither read by any later pass nor
     * partially overwritten/blended before a guaranteed full overwrite.
     */
    private static boolean isDeadOutputAt(int passIndex, String target,
                                          List<OrderedPass> passes,
                                          Map<String, RenderTargetSpec> specByName) {
        RenderTargetSpec spec = specByName.get(target);
        if (spec == null || !spec.clear()) {
            return false;
        }
        if (spec.kind() != RenderTargetSpec.Kind.COLOR_TEXTURE
                && spec.kind() != RenderTargetSpec.Kind.SHADOW_COLOR) {
            return false;
        }
        for (int j = passIndex + 1; j < passes.size(); j++) {
            OrderedPass later = passes.get(j);
            if (later.inputTargets().contains(target) || later.mipmappedInputs().contains(target)) {
                return false;
            }
            if (later.outputTargets().contains(target)) {
                if (isGuaranteedFullOverwrite(later, target)) {
                    return true;
                }
                // A later pass writes target without provably covering every pixel
                // (e.g. GBuffer/Hand/Compute/blended/discard/partial-viewport): it may
                // blend over or preserve pixels from passIndex, so keep passIndex live.
                return false;
            }
            if (flipTargetsOf(later).contains(target)) {
                // A later pass flips target without overwriting it; dropping passIndex's
                // write/flip would invert ping-pong parity for subsequent readers.
                return false;
            }
        }
        // Reached end of frame with no subsequent reader and clear == true: dead.
        return true;
    }

    /**
     * {@return whether {@code pass} provably overwrites every RGBA pixel of {@code target}
     * without reading or discarding any pixel}.
     */
    private static boolean isGuaranteedFullOverwrite(OrderedPass pass, String target) {
        if (!isDeadOutputEligible(pass)) {
            return false;
        }
        if (pass.inputTargets().contains(target) || pass.mipmappedInputs().contains(target)) {
            return false;
        }
        PassViewport viewport = viewportOf(pass);
        if (viewport == null || !viewport.isFull()) {
            return false;
        }
        int colorIdx = colorAttachmentIndexOf(pass.outputTargets(), target);
        if (colorIdx < 0) {
            return false;
        }
        BlendStateSpec blend = blendSpecOf(pass);
        if (blend != null) {
            AttachmentBlendSpec state = blend.forAttachment(colorIdx);
            if (state.blendEnabled() || state.colorWriteMask() != AttachmentBlendSpec.WRITE_RGBA) {
                return false;
            }
        }
        SpirvModuleBundle program = pass.program().orElse(null);
        if (program == null) {
            return false;
        }
        int[] frag = program.fragmentWords();
        if (fragmentHasDiscard(frag)) {
            return false;
        }
        int outputMask = fragmentOutputLocationMask(frag);
        return outputMask >= 0 && colorIdx < 31 && (outputMask & (1 << colorIdx)) != 0;
    }

    private static int colorAttachmentIndexOf(List<String> outputs, String target) {
        int colorIdx = 0;
        for (String name : outputs) {
            if (name.startsWith("depthtex") || name.startsWith("shadowtex")) {
                continue;
            }
            if (name.equals(target)) {
                return colorIdx;
            }
            colorIdx++;
        }
        return -1;
    }

    private static boolean fragmentHasDiscard(int[] words) {
        if (words == null || words.length < 5 || words[0] != SPIRV_MAGIC) {
            return true;
        }
        int i = 5;
        while (i < words.length) {
            int wordCount = words[i] >>> 16;
            int opcode = words[i] & 0xFFFF;
            if (wordCount <= 0) {
                return true;
            }
            if (opcode == OP_KILL || opcode == OP_DEMOTE_TO_HELPER
                    || opcode == OP_TERMINATE_INVOCATION) {
                return true;
            }
            i += wordCount;
        }
        return false;
    }

    private static int fragmentOutputLocationMask(int[] words) {
        if (words == null || words.length < 5 || words[0] != SPIRV_MAGIC) {
            return -1;
        }
        Map<Integer, Integer> idToLocation = new HashMap<>();
        int mask = 0;
        int i = 5;
        while (i < words.length) {
            int wordCount = words[i] >>> 16;
            int opcode = words[i] & 0xFFFF;
            if (wordCount <= 0 || i + wordCount > words.length) {
                return -1;
            }
            if (opcode == OP_DECORATE && wordCount >= 4 && words[i + 2] == DECORATION_LOCATION) {
                idToLocation.put(words[i + 1], words[i + 3]);
            } else if (opcode == OP_VARIABLE && wordCount >= 4 && words[i + 3] == STORAGE_OUTPUT) {
                Integer loc = idToLocation.get(words[i + 2]);
                if (loc != null && loc >= 0 && loc < 31) {
                    mask |= (1 << loc);
                }
            }
            i += wordCount;
        }
        return mask == 0 ? -1 : mask;
    }

    private static BarrierSpec mergeBarriers(BarrierSpec a, BarrierSpec b) {
        if (BarrierSpec.NONE.equals(a)) {
            return b;
        }
        if (BarrierSpec.NONE.equals(b)) {
            return a;
        }
        return new BarrierSpec(
                a.srcStageMask() | b.srcStageMask(),
                a.srcAccessMask() | b.srcAccessMask(),
                a.dstStageMask() | b.dstStageMask(),
                a.dstAccessMask() | b.dstAccessMask());
    }

    private static Map<String, TargetLifetime> computeLifetimes(List<OrderedPass> passes) {
        Map<String, int[]> spans = new LinkedHashMap<>();
        for (int i = 0; i < passes.size(); i++) {
            OrderedPass pass = passes.get(i);
            for (String output : pass.outputTargets()) {
                int[] span = spans.computeIfAbsent(output, name -> new int[]{-1, -1, -1, -1});
                if (span[0] < 0) {
                    span[0] = i;
                }
                span[1] = i;
            }
            List<String> reads = new ArrayList<>(pass.inputTargets());
            reads.addAll(pass.mipmappedInputs());
            for (String input : reads) {
                int[] span = spans.computeIfAbsent(input, name -> new int[]{-1, -1, -1, -1});
                if (span[2] < 0) {
                    span[2] = i;
                }
                span[3] = i;
            }
            for (String flip : flipTargetsOf(pass)) {
                int[] span = spans.computeIfAbsent(flip, name -> new int[]{-1, -1, -1, -1});
                if (span[0] < 0) {
                    span[0] = i;
                }
                span[1] = i;
            }
        }
        Map<String, TargetLifetime> lifetimes = new LinkedHashMap<>();
        spans.forEach((name, span) -> lifetimes.put(name,
                new TargetLifetime(span[0], span[1], span[2], span[3])));
        return lifetimes;
    }

    private static List<String> flipTargetsOf(OrderedPass pass) {
        return switch (pass) {
            case OrderedPass.BeginPass begin -> begin.flipTargets();
            case OrderedPass.ShadowCompositePass shadowComposite -> shadowComposite.flipTargets();
            case OrderedPass.PreparePass prepare -> prepare.flipTargets();
            case OrderedPass.DeferredPass deferred -> deferred.flipTargets();
            case OrderedPass.CompositePass composite -> composite.flipTargets();
            default -> List.of();
        };
    }

    private static PassViewport viewportOf(OrderedPass pass) {
        return switch (pass) {
            case OrderedPass.BeginPass begin -> begin.viewport();
            case OrderedPass.ShadowCompositePass shadowComposite -> shadowComposite.viewport();
            case OrderedPass.PreparePass prepare -> prepare.viewport();
            case OrderedPass.DeferredPass deferred -> deferred.viewport();
            case OrderedPass.CompositePass composite -> composite.viewport();
            case OrderedPass.FinalPass fin -> fin.viewport();
            default -> null;
        };
    }

    private static BlendStateSpec blendSpecOf(OrderedPass pass) {
        return switch (pass) {
            case OrderedPass.PreparePass prepare -> prepare.blendSpec();
            case OrderedPass.DeferredPass deferred -> deferred.blendSpec();
            case OrderedPass.CompositePass composite -> composite.blendSpec();
            case OrderedPass.FinalPass fin -> fin.blendSpec();
            default -> null;
        };
    }

    private static boolean isDeadOutputEligible(OrderedPass pass) {
        return pass instanceof OrderedPass.BeginPass
                || pass instanceof OrderedPass.ShadowCompositePass
                || pass instanceof OrderedPass.PreparePass
                || pass instanceof OrderedPass.DeferredPass
                || pass instanceof OrderedPass.CompositePass;
    }

    private static boolean isExecutorAddressed(String name) {
        for (String prefix : EXECUTOR_ADDRESSED_PREFIXES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasHazard(OrderedPass pass, Map<String, Integer> lastWrite,
            Map<String, Integer> lastRead) {
        for (String input : pass.inputTargets()) {
            if (lastWrite.getOrDefault(input, -1) >= 0) {
                return true;
            }
        }
        for (String mipInput : pass.mipmappedInputs()) {
            if (lastWrite.getOrDefault(mipInput, -1) >= 0) {
                return true;
            }
        }
        for (String output : pass.outputTargets()) {
            int written = lastWrite.getOrDefault(output, -1);
            if (written >= 0) {
                return true;
            }
            if (lastRead.getOrDefault(output, -1) > written) {
                return true;
            }
        }
        for (String flip : flipTargetsOf(pass)) {
            int written = lastWrite.getOrDefault(flip, -1);
            if (written >= 0) {
                return true;
            }
            if (lastRead.getOrDefault(flip, -1) > written) {
                return true;
            }
        }
        return false;
    }

    private static boolean isBarrierEliminable(OrderedPass pass) {
        return pass instanceof OrderedPass.BeginPass
                || pass instanceof OrderedPass.PreparePass
                || pass instanceof OrderedPass.ShadowCompositePass
                || pass instanceof OrderedPass.DeferredPass
                || pass instanceof OrderedPass.CompositePass
                || pass instanceof OrderedPass.FinalPass;
    }

    private static OrderedPass withDeadOutputsAndFlips(OrderedPass pass, List<String> deadOutputs,
                                                       List<String> flipTargets) {
        return switch (pass) {
            case OrderedPass.BeginPass begin -> new OrderedPass.BeginPass(begin.name(), begin.spirv(),
                    begin.inputTargets(), begin.outputTargets(), begin.barrier(), flipTargets,
                    begin.viewport(), deadOutputs);
            case OrderedPass.ShadowCompositePass sc -> new OrderedPass.ShadowCompositePass(
                    sc.name(), sc.spirv(), sc.inputTargets(), sc.outputTargets(), sc.barrier(),
                    flipTargets, sc.viewport(), deadOutputs);
            case OrderedPass.PreparePass prepare -> new OrderedPass.PreparePass(prepare.name(),
                    prepare.spirv(), prepare.inputTargets(), prepare.outputTargets(),
                    prepare.barrier(), flipTargets, prepare.viewport(), prepare.blendSpec(),
                    deadOutputs);
            case OrderedPass.DeferredPass deferred -> new OrderedPass.DeferredPass(deferred.name(),
                    deferred.spirv(), deferred.inputTargets(), deferred.outputTargets(),
                    deferred.barrier(), flipTargets, deferred.viewport(), deferred.blendSpec(),
                    deferred.mipmappedInputs(), deferred.halfResPlan(), deadOutputs);
            case OrderedPass.CompositePass composite -> new OrderedPass.CompositePass(composite.name(),
                    composite.spirv(), composite.inputTargets(), composite.outputTargets(),
                    composite.barrier(), flipTargets, composite.viewport(), composite.blendSpec(),
                    composite.mipmappedInputs(), composite.halfResPlan(), deadOutputs);
            default -> pass;
        };
    }

    private static OrderedPass withBarrier(OrderedPass pass, BarrierSpec barrier) {
        return switch (pass) {
            case OrderedPass.BeginPass begin -> new OrderedPass.BeginPass(begin.name(), begin.spirv(),
                    begin.inputTargets(), begin.outputTargets(), barrier, begin.flipTargets(),
                    begin.viewport(), begin.deadOutputs());
            case OrderedPass.PreparePass prepare -> new OrderedPass.PreparePass(prepare.name(),
                    prepare.spirv(), prepare.inputTargets(), prepare.outputTargets(), barrier,
                    prepare.flipTargets(), prepare.viewport(), prepare.blendSpec(),
                    prepare.deadOutputs());
            case OrderedPass.ShadowCompositePass shadowComposite -> new OrderedPass.ShadowCompositePass(
                    shadowComposite.name(), shadowComposite.spirv(), shadowComposite.inputTargets(),
                    shadowComposite.outputTargets(), barrier, shadowComposite.flipTargets(),
                    shadowComposite.viewport(), shadowComposite.deadOutputs());
            case OrderedPass.DeferredPass deferred -> new OrderedPass.DeferredPass(deferred.name(),
                    deferred.spirv(), deferred.inputTargets(), deferred.outputTargets(), barrier,
                    deferred.flipTargets(), deferred.viewport(), deferred.blendSpec(),
                    deferred.mipmappedInputs(), deferred.halfResPlan(), deferred.deadOutputs());
            case OrderedPass.CompositePass composite -> new OrderedPass.CompositePass(composite.name(),
                    composite.spirv(), composite.inputTargets(), composite.outputTargets(), barrier,
                    composite.flipTargets(), composite.viewport(), composite.blendSpec(),
                    composite.mipmappedInputs(), composite.halfResPlan(), composite.deadOutputs());
            case OrderedPass.FinalPass fin -> new OrderedPass.FinalPass(fin.name(), fin.spirv(),
                    fin.inputTargets(), barrier, fin.viewport(), fin.blendSpec(),
                    fin.mipmappedInputs());
            case OrderedPass.ComputePass compute -> new OrderedPass.ComputePass(compute.name(),
                    compute.spirv(), compute.inputTargets(), compute.outputTargets(), barrier,
                    compute.stage(), compute.dispatch());
            case OrderedPass.GBufferPass gbuffer -> new OrderedPass.GBufferPass(gbuffer.name(),
                    gbuffer.terrainKinds(), gbuffer.inputTargets(), gbuffer.outputTargets(),
                    barrier, gbuffer.translucent());
            case OrderedPass.HandPass hand -> new OrderedPass.HandPass(hand.name(),
                    hand.inputTargets(), hand.outputTargets(), barrier,
                    hand.depthEchoToDepthtex1());
            case OrderedPass.ShadowPass shadow -> new OrderedPass.ShadowPass(shadow.name(),
                    shadow.terrainKinds(), shadow.inputTargets(), shadow.outputTargets(), barrier,
                    shadow.renderEntities(), shadow.renderBlockEntities(),
                    shadow.distanceRenderMul(), shadow.distanceRenderMulExplicit(),
                    shadow.entityShadowDistanceMul(), shadow.renderPlayer(), shadow.culling());
            case OrderedPass.DepthCopyPass copy -> new OrderedPass.DepthCopyPass(copy.name(),
                    copy.sourceTarget(), copy.destinationTarget(), barrier);
        };
    }
}
