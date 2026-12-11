package org.soutalab.facet.vulkan.shader;

import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins that {@link ModShaderCompiler} encodes GLSL sources on the native heap ({@code MemoryUtil.memUTF8})
 * rather than LWJGL's 64 KiB {@code MemoryStack}, so shader-pack stages larger than 64 KiB
 * (such as ComplementaryReimagined's {@code gbuffers_terrain.fsh}) compile without {@code Out of stack space}.
 * The large-source compile is executed below, repeatedly, so a leaked or
 * double-freed native buffer would surface; the encoding pin is a shape
 * contract - which allocator the source bytes use is not observable from
 * the compiled output, so the code's shape itself is the contract (AGENTS.md).
 */
final class ModShaderCompilerLargeSourceTest {

    @Test
    void compilerEncodesSourceOffMemoryStackAndFreesIt() throws Exception {
        Path source = Path.of("src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java");
        if (!Files.exists(source)) {
            source = Path.of("facet-vulkan").resolve(source);
        }
        String text = Files.readString(source);
        assertTrue(text.contains("MemoryUtil.memUTF8(source, false)"),
                "ModShaderCompiler must encode shader source via MemoryUtil.memUTF8(source, false)");
        assertTrue(text.contains("MemoryUtil.memFree(sourceBytes)"),
                "ModShaderCompiler must free sourceBytes in finally");
    }

    @Test
    void compilesShaderLargerThan64KiBWhenShadercIsAvailable() {
        Assumptions.assumeTrue(ModShaderCompiler.available(), "shaderc native not available in this JVM");
        StringBuilder bigFragment = new StringBuilder(80 * 1024);
        bigFragment.append("#version 450\nlayout(location = 0) out vec4 fragColor;\n");
        // Pad past LWJGL's default 64 KiB MemoryStack with valid comments.
        for (int i = 0; i < 1200; i++) {
            bigFragment.append("// padding line to exceed 64 KiB LWJGL MemoryStack limit: ").append(i).append('\n');
        }
        bigFragment.append("void main() { fragColor = vec4(1.0); }\n");
        assertTrue(bigFragment.length() > 70_000);
        byte[] spirv = ModShaderCompiler.compile(bigFragment.toString(), false);
        assertNotNull(spirv);
        assertTrue(spirv.length > 0);
    }

    @Test
    void repeatedLargeCompilesStayStable() {
        Assumptions.assumeTrue(ModShaderCompiler.available(), "shaderc native not available in this JVM");
        StringBuilder big = new StringBuilder(80 * 1024);
        big.append("#version 450\nlayout(location = 0) out vec4 fragColor;\n");
        for (int i = 0; i < 1200; i++) {
            big.append("// padding line to exceed 64 KiB LWJGL MemoryStack limit: ").append(i).append('\n');
        }
        big.append("void main() { fragColor = vec4(0.5); }\n");
        String source = big.toString();
        int expectedLength = -1;
        for (int round = 0; round < 8; round++) {
            byte[] spirv = ModShaderCompiler.compile(source, false);
            assertNotNull(spirv);
            assertTrue(spirv.length > 0);
            if (expectedLength < 0) {
                expectedLength = spirv.length;
            }
            assertTrue(spirv.length == expectedLength,
                    "same source compiles to the same size every round");
        }
    }
}
