package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.FacetDebugFlags;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.ShaderStage;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for {@link SpirvRadvFp16Pass}: real {@code shaderc} compilation,
 * {@code /usr/bin/spirv-val} validation, strict FP32 protection boundaries,
 * idempotency, AMD RADV gating, and {@code facet.pack.radvFp16} kill switch.
 */
class SpirvRadvFp16PassTest {

    private static final int OP_CAPABILITY = 17;
    private static final int OP_TYPE_FLOAT = 22;
    private static final int OP_DECORATE = 71;
    private static final int OP_FADD = 129;
    private static final int OP_FMUL = 133;
    private static final int OP_PHI = 245;
    private static final int CAPABILITY_FLOAT16 = 9;
    private static final int DECORATION_RELAXED_PRECISION = 0;

    private static int[] compileFragment(String glsl) {
        byte[] bytes = ModShaderCompiler.compile(glsl, false);
        assertEquals(0, bytes.length % 4, "SPIR-V byte length must be a multiple of 4");
        int[] words = new int[bytes.length / 4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        return words;
    }

    private static void validateWithSpirvVal(int[] words) throws IOException, InterruptedException {
        Path spirvVal = Path.of("/usr/bin/spirv-val");
        if (!Files.isExecutable(spirvVal)) {
            return;
        }
        Path tmp = Files.createTempFile("facet-radv-fp16-", ".spv");
        try {
            ByteBuffer buf = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            for (int w : words) {
                buf.putInt(w);
            }
            Files.write(tmp, buf.array());
            Process proc = new ProcessBuilder(spirvVal.toString(), tmp.toString())
                    .redirectErrorStream(true)
                    .start();
            String output = new String(proc.getInputStream().readAllBytes());
            int code = proc.waitFor();
            assertEquals(0, code, "spirv-val failed (exit " + code + "):\n" + output);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static boolean hasCapability(int[] words, int cap) {
        int idx = 5;
        while (idx < words.length) {
            int wc = words[idx] >>> 16;
            int op = words[idx] & 0xFFFF;
            if (op == OP_CAPABILITY && wc >= 2 && words[idx + 1] == cap) {
                return true;
            }
            idx += wc;
        }
        return false;
    }

    private static boolean hasFloat16Type(int[] words) {
        int idx = 5;
        while (idx < words.length) {
            int wc = words[idx] >>> 16;
            int op = words[idx] & 0xFFFF;
            if (op == OP_TYPE_FLOAT && wc >= 3 && words[idx + 2] == 16) {
                return true;
            }
            idx += wc;
        }
        return false;
    }

    private static Set<Integer> relaxedPrecisionIds(int[] words) {
        Set<Integer> ids = new HashSet<>();
        int idx = 5;
        while (idx < words.length) {
            int wc = words[idx] >>> 16;
            int op = words[idx] & 0xFFFF;
            if (op == OP_DECORATE && wc >= 3 && words[idx + 2] == DECORATION_RELAXED_PRECISION) {
                ids.add(words[idx + 1]);
            }
            idx += wc;
        }
        return ids;
    }

    private static int countFloat16ArithOps(int[] words) {
        int f16Type = -1;
        Set<Integer> f16Types = new HashSet<>();
        int idx = 5;
        while (idx < words.length) {
            int wc = words[idx] >>> 16;
            int op = words[idx] & 0xFFFF;
            if (op == OP_TYPE_FLOAT && wc >= 3 && words[idx + 2] == 16) {
                f16Type = words[idx + 1];
                f16Types.add(f16Type);
            } else if (op == 23 && wc >= 4 && words[idx + 2] == f16Type && f16Type != -1) {
                f16Types.add(words[idx + 1]);
            }
            idx += wc;
        }
        int count = 0;
        idx = 5;
        while (idx < words.length) {
            int wc = words[idx] >>> 16;
            int op = words[idx] & 0xFFFF;
            if (wc >= 3 && (op == OP_FADD || op == OP_FMUL || op == 131 || op == 136 || op == 142 || op == 148 || op == 12)) {
                if (f16Types.contains(words[idx + 1])) {
                    count++;
                }
            }
            idx += wc;
        }
        return count;
    }

    private static List<NamedDescriptorBinding> samplerBinding(String name, int set, int binding) {
        return List.of(new NamedDescriptorBinding(
                name, binding,
                DescriptorBindingPlan.Kind.COMBINED_IMAGE_SAMPLER,
                false));
    }

    @Test
    void lowersColorAndTonemapArithmeticAndPassesSpirvVal() throws Exception {
        String glsl = """
                #version 450
                layout(location = 0) in vec2 uv;
                layout(location = 0) out vec4 outColor;
                layout(set = 0, binding = 0) uniform sampler2D colortex0;
                layout(set = 0, binding = 1) uniform sampler2D colortex1;
                void main() {
                    vec3 c0 = texture(colortex0, uv).rgb;
                    vec3 c1 = texture(colortex1, uv).rgb;
                    vec3 lit = c0 * vec3(1.15, 1.05, 0.92) + c1 * 0.35;
                    float luma = dot(lit, vec3(0.2126, 0.7152, 0.0722));
                    vec3 fog = mix(lit, vec3(0.55, 0.68, 0.85), clamp(luma, 0.0, 1.0));
                    vec3 mapped = (fog * (2.51 * fog + 0.03)) / (fog * (2.43 * fog + 0.59) + 0.14);
                    mapped = pow(clamp(mapped, 0.0, 1.0), vec3(0.4545));
                    outColor = vec4(mapped, 1.0);
                }
                """;
        int[] raw = compileFragment(glsl);
        SpirvRadvFp16Pass.Result res = SpirvRadvFp16Pass.transformWithStats(raw, List.of());
        assertTrue(res.convertedInstructionCount() > 10,
                "Expected >10 converted color/tonemap ops, got " + res.convertedInstructionCount());
        assertTrue(hasCapability(res.words(), CAPABILITY_FLOAT16), "Must declare OpCapability Float16");
        assertTrue(hasFloat16Type(res.words()), "Must declare OpTypeFloat 16");
        assertFalse(relaxedPrecisionIds(res.words()).isEmpty(), "Converted ops must carry RelaxedPrecision");
        assertTrue(countFloat16ArithOps(res.words()) > 5, "Must emit FP16 arithmetic instructions");
        validateWithSpirvVal(res.words());

        // Idempotency: second transform must be a no-op returning the same array
        SpirvRadvFp16Pass.Result second = SpirvRadvFp16Pass.transformWithStats(res.words(), List.of());
        assertEquals(0, second.convertedInstructionCount(), "Second pass must be idempotent");
        assertSame(res.words(), second.words(), "Second pass must return input array unchanged");
    }

    @Test
    void protectsDepthMatrixFragCoordFragDepthUvAndLoopPhi() throws Exception {
        // Every single expression in this shader is on a protected boundary:
        // depth sample -> matrix inverse -> view pos -> loop raymarch -> FragDepth + perturbed UV.
        String glsl = """
                #version 450
                layout(location = 0) in vec2 uv;
                layout(location = 0) out vec4 outColor;
                layout(set = 0, binding = 0) uniform sampler2D depthtex0;
                layout(set = 0, binding = 1) uniform sampler2D colortex0;
                layout(set = 0, binding = 2) uniform FrameUbo {
                    mat4 gbufferProjectionInverse;
                    vec2 screenSize;
                } ubo;
                void main() {
                    float d = texture(depthtex0, uv).r;
                    vec4 clip = vec4(gl_FragCoord.xy / ubo.screenSize * 2.0 - 1.0, d * 2.0 - 1.0, 1.0);
                    vec4 view = ubo.gbufferProjectionInverse * clip;
                    vec3 pos = view.xyz / view.w;
                    float accum = 0.0;
                    for (int i = 0; i < 4; i++) {
                        accum = accum + pos.z * 0.25 + float(i) * 0.1;
                    }
                    vec2 sampleUv = uv * 0.5 + vec2(0.25, 0.25);
                    vec3 sampleCol = texture(colortex0, sampleUv).rgb;
                    gl_FragDepth = clamp(d + accum * 0.001, 0.0, 1.0);
                    outColor = vec4(sampleCol + vec3(accum), 1.0);
                }
                """;
        int[] raw = compileFragment(glsl);
        List<NamedDescriptorBinding> bindings = new ArrayList<>();
        bindings.addAll(samplerBinding("depthtex0", 0, 0));
        bindings.addAll(samplerBinding("colortex0", 0, 1));

        SpirvRadvFp16Pass.Result res = SpirvRadvFp16Pass.transformWithStats(raw, bindings);
        // Every computation here depends on depthtex0 / FragCoord / mat4 / loop Phi / UV / FragDepth
        assertEquals(0, res.convertedInstructionCount(),
                "Protected depth/matrix/FragCoord/FragDepth/UV/loop-Phi paths must stay FP32");
        assertSame(raw, res.words());
        validateWithSpirvVal(res.words());
    }

    @Test
    void mixedShaderConvertsColorPathWhileKeepingDepthAndUvFp32() throws Exception {
        String glsl = """
                #version 450
                layout(location = 0) in vec2 uv;
                layout(location = 0) out vec4 outColor;
                layout(set = 0, binding = 0) uniform sampler2D colortex0;
                layout(set = 0, binding = 1) uniform sampler2D depthtex0;
                void main() {
                    vec2 shiftedUv = uv * 0.98 + vec2(0.01, 0.01);
                    vec3 color = texture(colortex0, shiftedUv).rgb;
                    float depth = texture(depthtex0, shiftedUv).r;
                    // Pure color grading branch (safe for FP16)
                    vec3 graded = (color * 1.2 + vec3(0.05)) * vec3(0.95, 1.0, 1.05);
                    graded = clamp(graded, 0.0, 1.0);
                    // Protected depth output
                    gl_FragDepth = depth * 0.5 + 0.25;
                    outColor = vec4(graded, 1.0);
                }
                """;
        int[] raw = compileFragment(glsl);
        List<NamedDescriptorBinding> bindings = new ArrayList<>();
        bindings.addAll(samplerBinding("colortex0", 0, 0));
        bindings.addAll(samplerBinding("depthtex0", 0, 1));

        SpirvRadvFp16Pass.Result res = SpirvRadvFp16Pass.transformWithStats(raw, bindings);
        assertTrue(res.convertedInstructionCount() >= 3,
                "Pure color grading ops must convert to FP16, got " + res.convertedInstructionCount());
        assertTrue(res.protectedIdCount() > 0, "Depth and UV paths must be recorded as protected");
        validateWithSpirvVal(res.words());

        // Verify idempotency on mixed shader too
        SpirvRadvFp16Pass.Result second = SpirvRadvFp16Pass.transformWithStats(res.words(), bindings);
        assertEquals(0, second.convertedInstructionCount());
        assertSame(res.words(), second.words());
    }

    @Test
    void respectsRadvGatingAndKillSwitch() {
        String prev = System.getProperty(FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            assertTrue(SpirvRadvFp16Pass.isKillSwitchEnabled());
            assertTrue(SpirvRadvFp16Pass.shouldApply(true, true));
            assertFalse(SpirvRadvFp16Pass.shouldApply(false, true), "Must not apply on non-RADV (e.g. ANV)");
            assertFalse(SpirvRadvFp16Pass.shouldApply(true, false), "Must not apply without shaderFloat16");
            assertFalse(SpirvRadvFp16Pass.shouldApply(PackCompilerCapabilities.DEFAULT_VULKAN_13));
            assertTrue(SpirvRadvFp16Pass.shouldApply(PackCompilerCapabilities.DEFAULT_VULKAN_13.withRadvFp16(true)));

            String glsl = """
                    #version 450
                    layout(location = 0) in vec2 uv;
                    layout(location = 0) out vec4 outColor;
                    layout(set = 0, binding = 0) uniform sampler2D colortex0;
                    void main() {
                        vec3 c = texture(colortex0, uv).rgb * 1.5 + vec3(0.1);
                        outColor = vec4(c, 1.0);
                    }
                    """;
            int[] frag = compileFragment(glsl);
            int[] vert = new int[]{0x07230203, 0x00010000, 0, 1, 0};
            SpirvModuleBundle bundle = new SpirvModuleBundle(vert, frag, null);

            // Non-RADV caps -> untouched
            assertSame(bundle, SpirvRadvFp16Pass.applyToFullscreenPass(
                    bundle, List.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13));

            // RADV caps -> transformed
            SpirvModuleBundle optimized = SpirvRadvFp16Pass.applyToFullscreenPass(
                    bundle, List.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13.withRadvFp16(true));
            assertNotSame(bundle, optimized);
            assertArrayEquals(bundle.vertexWords(), optimized.vertexWords());

            // Kill switch =0 -> disabled
            System.setProperty(FacetDebugFlags.PROBES_PROPERTY, "facet.pack.radvFp16=0");
            assertFalse(SpirvRadvFp16Pass.isKillSwitchEnabled());
            assertFalse(SpirvRadvFp16Pass.shouldApply(true, true));
            assertSame(bundle, SpirvRadvFp16Pass.applyToFullscreenPass(
                    bundle, List.of(), PackCompilerCapabilities.DEFAULT_VULKAN_13.withRadvFp16(true)));

            // Kill switch =false -> disabled
            System.setProperty(FacetDebugFlags.PROBES_PROPERTY, "facet.pack.radvFp16=false");
            assertFalse(SpirvRadvFp16Pass.isKillSwitchEnabled());
        } finally {
            if (prev == null) {
                System.clearProperty(FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(FacetDebugFlags.PROBES_PROPERTY, prev);
            }
        }
    }
}
