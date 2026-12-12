package org.soutalab.facet.vulkan.shader;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;


import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Pins the timeout-harvest contract of {@link ModShaderCompiler}: a compile that outlives the
 * {@code facet.shaderc.timeoutMs} deadline is refused for that attempt with a
 * {@link ModShaderCompiler.ShadercTimeoutException}, but its late result is still stored in the
 * {@link SpirvDiskCache}, so the same stage is a cache hit afterwards instead of a permanently
 * uncompilable stage (the ComplementaryReimagined startup seat, G4REMEASURE-2026-12-07: three
 * ~104k-char fragment compiles burned the full 30 s deadline and left nothing cached).
 */
final class ModShaderCompilerTimeoutHarvestTest extends IsolatedSpirvCache {

    /** A fragment whose honest compile takes far longer than the 1 ms deadline used below. */
    private static String slowFragment() {
        StringBuilder source = new StringBuilder();
        source.append("#version 450\n");
        source.append("layout(location = 0) out vec4 fragColor;\n");
        source.append("layout(set = 0, binding = 0) uniform Params { float seed; } params;\n");
        source.append("void main() {\n");
        source.append("    float acc = params.seed;\n");
        for (int i = 0; i < 400; i++) {
            source.append("    acc = sin(acc * 1.013 + ").append(i).append(".0) * cos(acc + ")
                    .append(i).append(".0) + acc * 0.999;\n");
        }
        source.append("    fragColor = vec4(acc, acc * 0.5, acc * 0.25, 1.0);\n");
        source.append("}\n");
        return source.toString();
    }

    @Test
    void timedOutCompileIsRefusedButItsLateResultIsHarvested() throws Exception {
        Assumptions.assumeTrue(ModShaderCompiler.available(), "shaderc native not available in this JVM");
        String source = slowFragment();
        // A 1 ms deadline refuses any real compile, deterministically.
        System.setProperty("facet.shaderc.timeoutMs", "1");
        assertThrows(ModShaderCompiler.ShadercTimeoutException.class,
                () -> ModShaderCompiler.compile(source, false),
                "a compile past the deadline must be refused as a timeout, not a generic failure");
        // The abandoned worker still finishes; its result must land in the disk cache.
        byte[] harvested = null;
        long deadline = System.nanoTime() + 30_000_000_000L;
        while (System.nanoTime() < deadline) {
            harvested = SpirvDiskCache.load(source, false);
            if (harvested != null) {
                break;
            }
            Thread.sleep(50L);
        }
        if (harvested == null) {
            fail("the timed-out compile's late result was never harvested into the disk cache");
        }
        assertTrue(harvested.length > 0);
        // With the deadline restored, the same stage is now served without shaderc.
        System.clearProperty("facet.shaderc.timeoutMs");
        assertNotNull(ModShaderCompiler.compile(source, false));
    }
}
