package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.pack.SpirvReflection;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Execution tests for lossless shader DCE enhancements:
 * <ul>
 *   <li>{@link SpirvReflection#occupiedInputLocations(int[])}</li>
 *   <li>Dead MRT fragment output DCE ({@link PackSpirvCompiler#stripDeadFragOutputs} /
 *       {@link PackSpirvCompiler#compileGraphicsWithDeadOutputs})</li>
 *   <li>Inter-stage vertex output DCE in {@link PackSpirvCompiler#SHADERC}</li>
 * </ul>
 */
class ShaderDceStrengthenTest {

    private static int[] compileStage(String glsl, boolean vertex) {
        byte[] bytes = ModShaderCompiler.compile(glsl, vertex);
        assertNotNull(bytes, "shaderc compile must succeed");
        int[] words = new int[bytes.length / 4];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(words);
        return words;
    }

    private static void validateWithSpirvValIfPresent(int[] words) throws IOException, InterruptedException {
        Path spirvVal = Path.of("/usr/bin/spirv-val");
        if (!Files.isExecutable(spirvVal)) {
            return;
        }
        Path tmp = Files.createTempFile("facet-dce-test-", ".spv");
        try {
            ByteBuffer buf = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
            buf.asIntBuffer().put(words);
            Files.write(tmp, buf.array());
            Process proc = new ProcessBuilder(spirvVal.toString(), tmp.toString())
                    .redirectErrorStream(true)
                    .start();
            String output = new String(proc.getInputStream().readAllBytes());
            int exit = proc.waitFor();
            assertEquals(0, exit, () -> "spirv-val rejected SPIR-V:\n" + output);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    @Test
    void occupiedInputLocationsResolvesVectorsMatricesAndArraysAndIgnoresBuiltIns() {
        String frag = """
                #version 450
                layout(location = 0) in vec2 vUv;
                layout(location = 2) in mat3 vTbn;
                layout(location = 6) in vec4 vArr[2];
                layout(location = 0) out vec4 fragColor;
                void main() {
                    vec3 n = vTbn * vec3(vUv, gl_FragCoord.x);
                    fragColor = vec4(n, 1.0) + vArr[0] + vArr[1];
                }
                """;
        int[] words = compileStage(frag, false);
        Set<Integer> occupied = SpirvReflection.occupiedInputLocations(words);
        assertEquals(Set.of(0, 2, 3, 4, 6, 7), occupied);
    }

    @Test
    void occupiedInputLocationsReturnsNullForStructInterfaceBlock() {
        String frag = """
                #version 450
                in MyBlock {
                    layout(location = 0) vec4 a;
                    layout(location = 1) vec2 b;
                } blk;
                layout(location = 0) out vec4 fragColor;
                void main() {
                    fragColor = blk.a + vec4(blk.b, 0.0, 1.0);
                }
                """;
        int[] words = compileStage(frag, false);
        assertNull(SpirvReflection.occupiedInputLocations(words),
                "Member-decorated input interface blocks must bail conservatively (return null)");
    }

    @Test
    void stripDeadFragOutputsDemotesOnlyDeadLocationsAndPreservesDualSourceAndArrays() {
        String src = """
                #version 450
                layout(location = 0) out vec4 out0;
                layout(location = 1) out vec4 out1;
                layout(location = 2, index = 1) out vec4 outDual;
                layout(location = 3) out vec4 outArr[2];
                void main() {
                    out0 = vec4(1.0);
                    out1 = vec4(2.0);
                    outDual = vec4(3.0);
                    outArr[0] = vec4(4.0);
                }
                """;
        String stripped = PackSpirvCompiler.stripDeadFragOutputs(src, Set.of(1, 2, 3));
        assertNotNull(stripped);
        assertTrue(stripped.contains("layout(location = 0) out vec4 out0;"));
        assertFalse(stripped.contains("layout(location = 1) out vec4 out1;"));
        assertTrue(stripped.contains("vec4 out1;"));
        assertTrue(stripped.contains("layout(location = 2, index = 1) out vec4 outDual;"),
                "Dual-source index output must be preserved");
        assertTrue(stripped.contains("layout(location = 3) out vec4 outArr[2];"),
                "Array fragment output must be preserved");

        assertNull(PackSpirvCompiler.stripDeadFragOutputs(src, Set.of(9)),
                "No matching dead location should return null");
    }

    @Test
    void compileGraphicsWithDeadOutputsEliminatesDeadMrtChainsAndValidates() throws Exception {
        String vert = """
                #version 120
                varying vec2 texcoord;
                void main() {
                    gl_Position = ftransform();
                    texcoord = gl_MultiTexCoord0.xy;
                }
                """;
        String frag = """
                #version 120
                uniform sampler2D colortex0;
                uniform sampler2D colortex1;
                varying vec2 texcoord;
                void main() {
                    vec4 live = texture2D(colortex0, texcoord);
                    vec4 dead = texture2D(colortex1, texcoord);
                    for (int i = 0; i < 6; i++) {
                        dead = vec4(sin(dead.x * 3.1 + float(i)),
                                    cos(dead.y * 2.7 + float(i)),
                                    exp(-abs(dead.z)),
                                    sqrt(abs(dead.w) + 0.01));
                    }
                    /* DRAWBUFFERS:01 */
                    gl_FragData[0] = live;
                    gl_FragData[1] = dead;
                }
                """;
        PackSpirvCompiler compiler = PackSpirvCompiler.SHADERC;
        PackSpirvCompiler.CompiledProgram base = compiler.compileGraphics(
                "composite_test", vert, frag, null, null);
        PackSpirvCompiler.CompiledProgram dce = compiler.compileGraphicsWithDeadOutputs(
                "composite_test", vert, frag, null, null, Set.of(1), false);

        assertNotNull(base.spirv().fragmentWords());
        assertNotNull(dce.spirv().fragmentWords());
        assertTrue(dce.spirv().fragmentWords().length < base.spirv().fragmentWords().length,
                "Dead MRT output DCE must shrink fragment SPIR-V (base="
                        + base.spirv().fragmentWords().length + ", dce="
                        + dce.spirv().fragmentWords().length + ")");
        validateWithSpirvValIfPresent(dce.spirv().fragmentWords());
        validateWithSpirvValIfPresent(dce.spirv().vertexWords());
    }

    @Test
    void interStageVertexOutputDceShrinksVertexSpirvWhenFragDropsVaryings() throws Exception {
        String vert = """
                #version 120
                varying vec2 vUsed;
                varying vec4 vUnused1;
                varying vec4 vUnused2;
                void main() {
                    gl_Position = ftransform();
                    vUsed = gl_MultiTexCoord0.xy;
                    vec4 tmp = gl_Vertex;
                    vUnused1 = vec4(sin(tmp.x), cos(tmp.y), tan(tmp.z), exp(tmp.w));
                    vUnused2 = vec4(sqrt(abs(tmp.x) + 1.0), log(abs(tmp.y) + 1.0),
                                    pow(abs(tmp.z) + 0.5, 2.2), sin(tmp.x + tmp.y));
                }
                """;
        String frag = """
                #version 120
                uniform sampler2D texture;
                varying vec2 vUsed;
                varying vec4 vUnused1;
                varying vec4 vUnused2;
                void main() {
                    gl_FragData[0] = texture2D(texture, vUsed);
                }
                """;
        PackSpirvCompiler compiler = PackSpirvCompiler.SHADERC;
        String prev = System.getProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY);
        try {
            System.setProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY,
                    "facet.pack.noVertOutDce=true");
            PackSpirvCompiler.CompiledProgram withoutDce = compiler.compileGraphics(
                    "gbuffers_test", vert, frag, null, null);

            System.clearProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY);
            PackSpirvCompiler.CompiledProgram withDce = compiler.compileGraphics(
                    "gbuffers_test", vert, frag, null, null);

            assertNotNull(withoutDce.spirv().vertexWords());
            assertNotNull(withDce.spirv().vertexWords());
            assertTrue(withDce.spirv().vertexWords().length < withoutDce.spirv().vertexWords().length,
                    "Inter-stage vertex output DCE must shrink vertex SPIR-V (without="
                            + withoutDce.spirv().vertexWords().length + ", with="
                            + withDce.spirv().vertexWords().length + ")");
            validateWithSpirvValIfPresent(withDce.spirv().vertexWords());
            validateWithSpirvValIfPresent(withDce.spirv().fragmentWords());
        } finally {
            if (prev == null) {
                System.clearProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY);
            } else {
                System.setProperty(org.soutalab.facet.core.FacetDebugFlags.PROBES_PROPERTY, prev);
            }
        }
    }
}
