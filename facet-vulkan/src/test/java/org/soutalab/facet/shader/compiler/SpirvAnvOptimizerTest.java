package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.SpirvModuleBundle;

import static org.junit.jupiter.api.Assertions.*;

class SpirvAnvOptimizerTest {

    private static int op(int opcode, int wordCount) {
        return (wordCount << 16) | opcode;
    }

    @Test
    void dontUnrollSkipsBelowThresholdAndRewritesAtOrAbove() {
        // Module with 2 OpLoopMerge instructions: one None (0), one Unroll (1).
        int[] words = new int[]{
                SpirvModuleBundle.SPIRV_MAGIC, 0x00010500, 0, 10, 0,
                op(246, 4), 2, 3, 0,
                op(246, 4), 4, 5, 1
        };
        assertSame(words, SpirvAnvOptimizer.applyDontUnrollForHeavyLoops(words, 3));

        int[] rewritten = SpirvAnvOptimizer.applyDontUnrollForHeavyLoops(words, 2);
        assertNotSame(words, rewritten);
        assertEquals(2, rewritten[8]);
        assertEquals(2, rewritten[12]);
        // Original untouched and rewrite is idempotent.
        assertEquals(0, words[8]);
        assertEquals(1, words[12]);
        assertSame(rewritten, SpirvAnvOptimizer.applyDontUnrollForHeavyLoops(rewritten, 2));
    }

    @Test
    void injectEarlyFragmentTestsInsertsOnceAndIsIdempotent() {
        // Minimal fragment module: OpEntryPoint Fragment %4 "main", OpExecutionMode %4 OriginUpperLeft (7)
        int[] words = new int[]{
                SpirvModuleBundle.SPIRV_MAGIC, 0x00010500, 0, 10, 0,
                op(15, 5), 4, 4, 0x6E69616D, 0,
                op(16, 3), 4, 7
        };
        int[] injected = SpirvAnvOptimizer.injectEarlyFragmentTests(words);
        assertEquals(words.length + 3, injected.length);
        assertEquals(op(16, 3), injected[13]);
        assertEquals(4, injected[14]);
        assertEquals(9, injected[15]);
        assertSame(injected, SpirvAnvOptimizer.injectEarlyFragmentTests(injected));
    }

    @Test
    void injectEarlyFragmentTestsIgnoresVertexModule() {
        int[] vert = new int[]{
                SpirvModuleBundle.SPIRV_MAGIC, 0x00010500, 0, 10, 0,
                op(15, 5), 0, 4, 0x6E69616D, 0
        };
        assertSame(vert, SpirvAnvOptimizer.injectEarlyFragmentTests(vert));
    }

    @Test
    void shouldRequestSimd16RespectsBounds() {
        assertFalse(SpirvAnvOptimizer.shouldRequestSimd16(null));
        assertFalse(SpirvAnvOptimizer.shouldRequestSimd16(new int[1000]));
        assertTrue(SpirvAnvOptimizer.shouldRequestSimd16(new int[9201]));
        assertTrue(SpirvAnvOptimizer.shouldRequestSimd16(new int[19255]));
        assertFalse(SpirvAnvOptimizer.shouldRequestSimd16(new int[35432]));
        assertFalse(SpirvAnvOptimizer.shouldRequestSimd16(new int[62154]));
    }
}
