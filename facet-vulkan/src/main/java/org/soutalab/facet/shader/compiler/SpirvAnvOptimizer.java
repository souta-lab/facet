/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.compiler;

import org.soutalab.facet.core.shader.SpirvModuleBundle;

/**
 * Pure word-level SPIR-V transformations targeting Intel ANV (UHD 630 / Gen9+) register pressure,
 * SIMD8 fallback, and hardware Early-Z preservation for shader pack fragment stages.
 *
 * <p>All transforms preserve exact shader semantics and leave storage/interface layouts untouched:
 * <ul>
 *   <li>{@link #applyDontUnrollForHeavyLoops(int[], int)}: marks {@code OpLoopMerge} instructions
 *       with {@code DontUnroll} when a fragment module contains many loops (e.g. Complementary's
 *       translucent terrain shader with 27 loops), preventing Mesa NIR loop unrolling from
 *       exploding instruction count and register spills.</li>
 *   <li>{@link #injectEarlyFragmentTests(int[])}: adds {@code OpExecutionMode EarlyFragmentTests}
 *       to fragment modules bound in {@code EQUAL_COLOR} passes after a depth prepass, restoring
 *       hardware Early-Z rejection even when the shader still contains {@code OpKill}.</li>
 *   <li>{@link #shouldRequestSimd16(int[])}: selects medium-complexity fragment modules on Intel
 *       ANV where requesting {@code requiredSubgroupSize = 16} recovers SIMD16 throughput without
 *       triggering catastrophic register spilling.</li>
 * </ul>
 */
public final class SpirvAnvOptimizer {

    /** Minimum {@code OpLoopMerge} count before marking loops {@code DontUnroll} on Intel ANV. */
    public static final int HEAVY_LOOP_THRESHOLD = 16;

    /** Lower SPIR-V word bound for Intel ANV fragment SIMD16 request (smaller shaders already hit SIMD16/32). */
    public static final int SIMD16_MIN_WORDS = 2_500;

    /** Upper SPIR-V word bound for Intel ANV fragment SIMD16 request (larger shaders spill heavily in SIMD16). */
    public static final int SIMD16_MAX_WORDS = 20_000;

    private static final int HEADER_WORDS = 5;
    private static final int OP_ENTRY_POINT = 15;
    private static final int OP_EXECUTION_MODE = 16;
    private static final int OP_LOOP_MERGE = 246;
    private static final int EXECUTION_MODEL_FRAGMENT = 4;
    private static final int EXECUTION_MODE_EARLY_FRAGMENT_TESTS = 9;
    private static final int LOOP_CONTROL_UNROLL = 0x1;
    private static final int LOOP_CONTROL_DONT_UNROLL = 0x2;

    private SpirvAnvOptimizer() {
    }

    /**
     * Returns whether an Intel ANV fragment shader of this size should request
     * {@code requiredSubgroupSize = 16} via {@code VK_EXT_subgroup_size_control} (Vulkan 1.3 core).
     */
    public static boolean shouldRequestSimd16(int[] fragmentWords) {
        return shouldRequestSimd16(fragmentWords, SIMD16_MIN_WORDS, SIMD16_MAX_WORDS);
    }

    static boolean shouldRequestSimd16(int[] fragmentWords, int minWords, int maxWords) {
        if (fragmentWords == null) {
            return false;
        }
        int len = fragmentWords.length;
        return len >= minWords && len <= maxWords;
    }

    /**
     * Marks every {@code OpLoopMerge} instruction in {@code words} with {@code DontUnroll}
     * (clearing {@code Unroll}) when the module contains at least {@code minLoopCount} loops.
     * Returns {@code words} unchanged if the module is invalid or below the loop threshold.
     */
    public static int[] applyDontUnrollForHeavyLoops(int[] words, int minLoopCount) {
        if (!isValidSpirv(words) || minLoopCount <= 0) {
            return words;
        }
        int loopCount = 0;
        boolean anyNeedsUpdate = false;
        int i = HEADER_WORDS;
        while (i < words.length) {
            int hdr = words[i];
            int op = hdr & 0xFFFF;
            int count = hdr >>> 16;
            if (count <= 0 || i + count > words.length) {
                return words;
            }
            if (op == OP_LOOP_MERGE && count >= 4) {
                loopCount++;
                int ctrl = words[i + 3];
                if ((ctrl & LOOP_CONTROL_UNROLL) != 0 || (ctrl & LOOP_CONTROL_DONT_UNROLL) == 0) {
                    anyNeedsUpdate = true;
                }
            }
            i += count;
        }
        if (loopCount < minLoopCount || !anyNeedsUpdate) {
            return words;
        }
        int[] out = words.clone();
        i = HEADER_WORDS;
        while (i < out.length) {
            int hdr = out[i];
            int op = hdr & 0xFFFF;
            int count = hdr >>> 16;
            if (op == OP_LOOP_MERGE && count >= 4) {
                out[i + 3] = (out[i + 3] & ~LOOP_CONTROL_UNROLL) | LOOP_CONTROL_DONT_UNROLL;
            }
            i += count;
        }
        return out;
    }

    /**
     * Ensures the fragment entry point in {@code words} declares
     * {@code OpExecutionMode <entryPoint> EarlyFragmentTests}. Safe and idempotent: returns
     * {@code words} unchanged if the module is not a valid fragment shader or already declares
     * {@code EarlyFragmentTests}.
     */
    public static int[] injectEarlyFragmentTests(int[] words) {
        if (!isValidSpirv(words)) {
            return words;
        }
        int fragmentEntryId = -1;
        int lastEntryPointEnd = -1;
        int firstFragExecModeEnd = -1;
        int i = HEADER_WORDS;
        while (i < words.length) {
            int hdr = words[i];
            int op = hdr & 0xFFFF;
            int count = hdr >>> 16;
            if (count <= 0 || i + count > words.length) {
                return words;
            }
            if (op == OP_ENTRY_POINT && count >= 3) {
                lastEntryPointEnd = i + count;
                if (words[i + 1] == EXECUTION_MODEL_FRAGMENT && fragmentEntryId < 0) {
                    fragmentEntryId = words[i + 2];
                }
            } else if (op == OP_EXECUTION_MODE && count >= 3 && words[i + 1] == fragmentEntryId) {
                if (words[i + 2] == EXECUTION_MODE_EARLY_FRAGMENT_TESTS) {
                    return words;
                }
                if (firstFragExecModeEnd < 0) {
                    firstFragExecModeEnd = i + count;
                }
            }
            i += count;
        }
        if (fragmentEntryId < 0) {
            return words;
        }
        int insertAt = firstFragExecModeEnd >= 0 ? firstFragExecModeEnd : lastEntryPointEnd;
        if (insertAt < HEADER_WORDS || insertAt > words.length) {
            return words;
        }
        int[] out = new int[words.length + 3];
        System.arraycopy(words, 0, out, 0, insertAt);
        out[insertAt] = (3 << 16) | OP_EXECUTION_MODE;
        out[insertAt + 1] = fragmentEntryId;
        out[insertAt + 2] = EXECUTION_MODE_EARLY_FRAGMENT_TESTS;
        System.arraycopy(words, insertAt, out, insertAt + 3, words.length - insertAt);
        return out;
    }

    private static boolean isValidSpirv(int[] words) {
        return words != null && words.length >= HEADER_WORDS && words[0] == SpirvModuleBundle.SPIRV_MAGIC;
    }
}
