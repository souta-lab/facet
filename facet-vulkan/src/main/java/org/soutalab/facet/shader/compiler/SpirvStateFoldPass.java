/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * SPIR-V specialization pass for low-frequency pack frame state (seat 1 of
 * SPEC-CONST-SCOPE-2026-12-06): loads of named members of the pack uniform
 * block whose value the active state profile pins to zero
 * ({@code rainStrength}, {@code wetness}, {@code thunderStrength},
 * {@code isEyeInWater}, {@code nightVision}, {@code blindness},
 * {@code darknessFactor}, {@code darknessLightFactor} in the clear /
 * above-water / no-effect profile) are rewritten from
 * {@code OpLoad(OpAccessChain(block, member))} to
 * {@code OpCopyObject(zeroConstant)}, so the driver's own constant folding
 * and dead-code elimination can drop the guarded branches, selects and
 * texture fetches behind those uniforms without any GLSL recompile.
 *
 * <p>The rewrite is value-exact: in a frame whose live state equals the
 * profile, the uniform block carries exactly the pinned zeros, so the folded
 * module computes bit-identical output to the unfolded one. A module folded
 * for a profile must only be bound while the frame state matches that
 * profile; selecting and caching variants per state bucket is the caller's
 * contract (the compiler hook is probe-gated until that selection exists).
 *
 * <p>Pure function over SPIR-V word arrays; idempotent; preserves section
 * ordering and the ID bound. A load is folded only when every link is
 * resolved statically: the block variable is identified by its
 * DescriptorSet/Binding decorations, the access chain carries exactly one
 * constant index in the folded member set, the load has no memory operands,
 * and a zero constant ({@code OpConstantNull} or an all-zero
 * {@code OpConstant}) of the load's result type already exists in the
 * module. Anything unresolved is left untouched.
 */
public final class SpirvStateFoldPass {

    private static final int SPIRV_MAGIC = 0x07230203;

    // SPIR-V opcodes
    private static final int OP_CONSTANT = 43;
    private static final int OP_CONSTANT_NULL = 46;
    private static final int OP_VARIABLE = 59;
    private static final int OP_LOAD = 61;
    private static final int OP_ACCESS_CHAIN = 65;
    private static final int OP_IN_BOUNDS_ACCESS_CHAIN = 66;
    private static final int OP_DECORATE = 71;
    private static final int OP_COPY_OBJECT = 83;

    // SPIR-V decorations
    private static final int DECORATION_DESCRIPTOR_SET = 34;
    private static final int DECORATION_BINDING = 33;

    // Storage classes
    private static final int STORAGE_UNIFORM = 2;

    /** The outcome of a fold: the (possibly rewritten) words and the counts the caller logs. */
    public record Result(int[] words, int stateLoads, int foldedLoads) {
    }

    private SpirvStateFoldPass() {
    }

    /**
     * Folds loads of {@code memberIndices} of the set-0 uniform block bound
     * at {@code uboBinding} to the zero constant of each load's result type.
     *
     * @param words         SPIR-V module words of one stage
     * @param uboBinding    descriptor binding of the pack uniform block in set 0
     * @param memberIndices block member indices the active profile pins to zero
     * @return the rewritten words (the input array itself when nothing folded)
     */
    public static Result fold(int[] words, int uboBinding, Set<Integer> memberIndices) {
        if (words == null || words.length < 5 || words[0] != SPIRV_MAGIC
                || memberIndices == null || memberIndices.isEmpty()) {
            return new Result(words, 0, 0);
        }

        Map<Integer, Integer> bindingOf = new HashMap<>();
        Map<Integer, Integer> setOf = new HashMap<>();
        Map<Integer, Integer> variableStorage = new HashMap<>();
        Map<Integer, Long> constantIntValue = new HashMap<>();
        Map<Integer, Integer> zeroConstantOfType = new HashMap<>();
        // chain result id -> {base variable id, first index value} for single-index chains
        Map<Integer, long[]> singleIndexChain = new HashMap<>();

        int i = 5;
        while (i < words.length) {
            int wc = (words[i] >>> 16) & 0xFFFF;
            int op = words[i] & 0xFFFF;
            if (wc <= 0) {
                break;
            }
            switch (op) {
                case OP_DECORATE -> {
                    if (wc >= 4) {
                        int target = words[i + 1];
                        int decoration = words[i + 2];
                        if (decoration == DECORATION_BINDING) {
                            bindingOf.put(target, words[i + 3]);
                        } else if (decoration == DECORATION_DESCRIPTOR_SET) {
                            setOf.put(target, words[i + 3]);
                        }
                    }
                }
                case OP_VARIABLE -> {
                    if (wc >= 4) {
                        variableStorage.put(words[i + 2], words[i + 3]);
                    }
                }
                case OP_CONSTANT -> {
                    if (wc >= 4) {
                        int typeId = words[i + 1];
                        int resultId = words[i + 2];
                        boolean allZero = true;
                        long value = 0;
                        for (int k = 3; k < wc; k++) {
                            if (words[i + k] != 0) {
                                allZero = false;
                            }
                            if (k == 3) {
                                value = words[i + k] & 0xFFFFFFFFL;
                            }
                        }
                        constantIntValue.put(resultId, value);
                        if (allZero) {
                            zeroConstantOfType.putIfAbsent(typeId, resultId);
                        }
                    }
                }
                case OP_CONSTANT_NULL -> {
                    if (wc >= 3) {
                        zeroConstantOfType.putIfAbsent(words[i + 1], words[i + 2]);
                        constantIntValue.put(words[i + 2], 0L);
                    }
                }
                case OP_ACCESS_CHAIN, OP_IN_BOUNDS_ACCESS_CHAIN -> {
                    if (wc == 5) {
                        Long index = constantIntValue.get(words[i + 4]);
                        if (index != null) {
                            singleIndexChain.put(words[i + 2],
                                    new long[]{words[i + 3], index});
                        }
                    }
                }
                default -> {
                }
            }
            i += wc;
        }

        int uboVariable = -1;
        for (Map.Entry<Integer, Integer> entry : variableStorage.entrySet()) {
            if (entry.getValue() != STORAGE_UNIFORM) {
                continue;
            }
            Integer binding = bindingOf.get(entry.getKey());
            Integer set = setOf.get(entry.getKey());
            if (binding != null && binding == uboBinding && (set == null || set == 0)) {
                uboVariable = entry.getKey();
                break;
            }
        }
        if (uboVariable < 0) {
            return new Result(words, 0, 0);
        }

        int[] out = null;
        int stateLoads = 0;
        int foldedLoads = 0;
        i = 5;
        while (i < words.length) {
            int wc = (words[i] >>> 16) & 0xFFFF;
            int op = words[i] & 0xFFFF;
            if (wc <= 0) {
                break;
            }
            if (op == OP_LOAD && wc == 4) {
                long[] chain = singleIndexChain.get(words[i + 3]);
                if (chain != null && chain[0] == uboVariable
                        && chain[1] >= 0 && chain[1] <= Integer.MAX_VALUE
                        && memberIndices.contains((int) chain[1])) {
                    stateLoads++;
                    Integer zero = zeroConstantOfType.get(words[i + 1]);
                    if (zero != null) {
                        if (out == null) {
                            out = words.clone();
                        }
                        out[i] = (4 << 16) | OP_COPY_OBJECT;
                        out[i + 3] = zero;
                        foldedLoads++;
                    }
                }
            }
            i += wc;
        }
        return new Result(out == null ? words : out, stateLoads, foldedLoads);
    }
}
