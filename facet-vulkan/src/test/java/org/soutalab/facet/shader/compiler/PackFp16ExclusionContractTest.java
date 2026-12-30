package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The FP16 program exclusion contract (FP16-SKY-FIX-2026-12-06): programs named in
 * {@link PackSpirvCompiler#FP16_EXCLUDED_PROGRAMS} keep their FP32 fragment module even
 * when the device publishes shaderFloat16 support, while any other program with
 * precision-safe color arithmetic is still lowered to OpTypeFloat 16. The exclusion
 * exists because the FP16 lowering of BSL's {@code gbuffers_skybasic} destroys the
 * presented sky on RADV (FP16-646-AB-2026-12-06); disabling the pass wholesale would
 * abandon PR #646, so the protection is per-program and minimal.
 */
class PackFp16ExclusionContractTest {

    private static final String VSH = """
            #version 120
            varying vec2 texcoord;
            void main() {
                texcoord = gl_MultiTexCoord0.xy;
                gl_Position = ftransform();
            }
            """;

    private static final String FSH = """
            #version 120
            uniform sampler2D gtexture;
            varying vec2 texcoord;
            void main() {
                vec4 c = texture2D(gtexture, texcoord);
                c = c * vec4(0.9, 0.8, 0.7, 1.0) + vec4(0.01, 0.02, 0.03, 0.0);
                gl_FragData[0] = c;
            }
            """;

    private static boolean hasFloat16Type(int[] words) {
        for (int i = 5; i < words.length; ) {
            int wc = words[i] >>> 16;
            int op = words[i] & 0xFFFF;
            if (wc == 0) break;
            if (op == 22 && wc >= 3 && words[i + 2] == 16) return true; // OpTypeFloat 16
            i += wc;
        }
        return false;
    }

    @Test
    void excludedProgramKeepsFp32WhileControlProgramIsLowered() {
        PackCompilerCapabilities caps = PackCompilerCapabilities.DEFAULT_VULKAN_13
                .withShaderFloat16(true, 0x1002); // RADV-like: FP16 on, no Intel size gate
        PackCompilerCapabilities.setActive(caps);
        try {
            PackSpirvCompiler.CompiledProgram control = PackSpirvCompiler.SHADERC.compileGraphics(
                    "gbuffers_textured", VSH, FSH, null);
            assertNotNull(control);
            assertTrue(hasFloat16Type(control.spirv().fragmentWords()),
                    "control program's safe color arithmetic must be FP16-lowered");

            PackSpirvCompiler.CompiledProgram sky = PackSpirvCompiler.SHADERC.compileGraphics(
                    "gbuffers_skybasic", VSH, FSH, null);
            assertNotNull(sky);
            assertFalse(hasFloat16Type(sky.spirv().fragmentWords()),
                    "gbuffers_skybasic is FP16-excluded: its fragment module must stay FP32");

            PackSpirvCompiler.CompiledProgram deferred1 = PackSpirvCompiler.SHADERC.compileGraphics(
                    "deferred1", VSH, FSH, null);
            assertNotNull(deferred1);
            assertFalse(hasFloat16Type(deferred1.spirv().fragmentWords()),
                    "deferred1 is FP16-excluded (FP16-BISECT2-2026-12-06: single-program "
                            + "exclusion restored the sky, band_dark 0.0785 -> 0.0000): "
                            + "its fragment module must stay FP32");
        } finally {
            PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        }
    }

    private static int countRelaxedPrecisionDecorations(int[] words) {
        int count = 0;
        int i = 5;
        while (i < words.length) {
            int wc = words[i] >>> 16;
            int op = words[i] & 0xFFFF;
            if (wc == 0) break;
            if (op == 71 && wc >= 3 && words[i + 2] == 0) count++; // OpDecorate RelaxedPrecision
            i += wc;
        }
        return count;
    }

    /**
     * A fragment shader whose compiled module clears the RelaxedPrecision
     * decoration pass's 8,000-word production size gate: a long dependent
     * colour chain off one texture sample (bounded values throughout, so the
     * pass decorates the chain when it runs).
     */
    private static String largeFragmentShader() {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                #version 120
                uniform sampler2D gtexture;
                varying vec2 texcoord;
                void main() {
                    vec4 c = texture2D(gtexture, texcoord);
                """);
        for (int i = 0; i < 1500; i++) {
            double mul = 0.99 - (i % 89) * 0.0007;
            double add = 0.0005 + (i % 37) * 0.00011;
            sb.append("    c = c * ").append(mul).append(" + vec4(").append(add).append(");\n");
        }
        sb.append("""
                    gl_FragData[0] = c;
                }
                """);
        return sb.toString();
    }

    @Test
    void fp16LoweringSuppressedDecisionTable() {
        assertTrue(PackSpirvCompiler.fp16LoweringSuppressed("gbuffers_skybasic"),
                "the static exclusion set suppresses every FP16 form");
        assertTrue(PackSpirvCompiler.fp16LoweringSuppressed("deferred1"),
                "the static exclusion set suppresses every FP16 form");
        assertFalse(PackSpirvCompiler.fp16LoweringSuppressed("gbuffers_textured"),
                "an unlisted program with no kill switch is not suppressed");
        System.setProperty("facet.pack.noFp16", "true");
        try {
            assertTrue(PackSpirvCompiler.fp16LoweringSuppressed("gbuffers_textured"),
                    "the facet.pack.noFp16 kill switch suppresses every FP16 form");
        } finally {
            System.clearProperty("facet.pack.noFp16");
        }
        System.setProperty("facet.debug.probes", "facet.pack.fp16Exclude=composite7");
        try {
            assertTrue(PackSpirvCompiler.fp16LoweringSuppressed("composite7"),
                    "a program named by the facet.pack.fp16Exclude probe is suppressed");
            assertFalse(PackSpirvCompiler.fp16LoweringSuppressed("composite6"),
                    "a program the probe does not name is not suppressed");
        } finally {
            System.clearProperty("facet.debug.probes");
        }
    }

    /**
     * #3515: the RelaxedPrecision decoration rewrite ran ahead of the FP16
     * gate in compileLowered, so an excluded program still received the
     * decoration form of FP16 even though its type/value lowerings were
     * gated. On a device without shaderFloat16 (the default capabilities),
     * the in-gate fallback form also decorates, so a control program carries
     * decorations while an excluded one must carry none at all.
     */
    @Test
    void excludedProgramGetsNoRelaxedPrecisionDecorations() {
        PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        try {
            String large = largeFragmentShader();
            PackSpirvCompiler.CompiledProgram control = PackSpirvCompiler.SHADERC.compileGraphics(
                    "gbuffers_textured", VSH, large, null);
            assertNotNull(control);
            assertTrue(control.spirv().fragmentWords().length >= 8_000,
                    "the control module must clear the decoration pass's size gate, got "
                            + control.spirv().fragmentWords().length);
            assertTrue(countRelaxedPrecisionDecorations(control.spirv().fragmentWords()) > 0,
                    "the control program's colour chain must be RelaxedPrecision-decorated");

            PackSpirvCompiler.CompiledProgram sky = PackSpirvCompiler.SHADERC.compileGraphics(
                    "gbuffers_skybasic", VSH, large, null);
            assertNotNull(sky);
            assertEquals(0, countRelaxedPrecisionDecorations(sky.spirv().fragmentWords()),
                    "gbuffers_skybasic is FP16-excluded: no FP16 form, the RelaxedPrecision "
                            + "decoration form included, may reach its fragment module");
        } finally {
            PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        }
    }

    @Test
    void probeExcludeKeepsNamedProgramFp32() {
        PackCompilerCapabilities caps = PackCompilerCapabilities.DEFAULT_VULKAN_13
                .withShaderFloat16(true, 0x1002); // RADV-like: FP16 on, no Intel size gate
        PackCompilerCapabilities.setActive(caps);
        System.setProperty("facet.debug.probes", "facet.pack.fp16Exclude=gbuffers_textured+composite");
        try {
            PackSpirvCompiler.CompiledProgram probed = PackSpirvCompiler.SHADERC.compileGraphics(
                    "gbuffers_textured", VSH, FSH, null);
            assertNotNull(probed);
            assertFalse(hasFloat16Type(probed.spirv().fragmentWords()),
                    "a program named by the facet.pack.fp16Exclude probe must stay FP32");

            PackSpirvCompiler.CompiledProgram unnamed = PackSpirvCompiler.SHADERC.compileGraphics(
                    "gbuffers_entities", VSH, FSH, null);
            assertNotNull(unnamed);
            assertTrue(hasFloat16Type(unnamed.spirv().fragmentWords()),
                    "a program the probe does not name must still be FP16-lowered");
        } finally {
            System.clearProperty("facet.debug.probes");
            PackCompilerCapabilities.setActive(PackCompilerCapabilities.DEFAULT_VULKAN_13);
        }
    }
}
