package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus.Reason;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;

/**
 * Geometry stages on the direct-GL converter route (the verify record's item 3,
 * closed here): a guest program that attaches a geometry shader links through
 * the converter like any other graphics program - the store accepts the stage,
 * the translator lowers it against the same vertex/fragment interface the pair
 * lowering fixed, the compiler bundles it as the program's third module, and
 * the sink carries it into the pipeline as the geometry stage of the same
 * program. Three pins:
 * <ul>
 *   <li>(a) a vertex+geometry+fragment program compiles and links through the
 *   converter path, its bundle carrying the geometry module;</li>
 *   <li>(b) a program without a geometry stage keeps the exact pair shape -
 *   same lowered sources, a bundle with no geometry words;</li>
 *   <li>(c) on a device without the geometryShader feature the program is a
 *   counted, named refusal - the stage is never silently dropped to link a
 *   pair.</li>
 * </ul>
 * The sources are the pack geometry contract's passthrough triple: a legacy
 * vertex/fragment pair around a 330 geometry stage that re-emits its inputs.
 */
class DirectGlGeometryContractTest {

    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_GEOMETRY_SHADER = 0x8DD9;
    private static final int GL_COMPUTE_SHADER = 0x8B35;
    private static final int GL_LINK_STATUS = 0x8B82;

    private static final String PASSTHROUGH_VSH = """
            #version 120
            varying vec2 vTexcoord;
            varying vec3 vTint;
            void main() {
                vTexcoord = gl_MultiTexCoord0.xy;
                vTint = gl_Color.rgb;
                gl_Position = ftransform();
            }
            """;

    private static final String PASSTHROUGH_GSH = """
            #version 330
            layout(triangles) in;
            layout(triangle_strip, max_vertices = 3) out;
            in vec2 vTexcoord[];
            in vec3 vTint[];
            out vec2 texcoord;
            out vec3 tint;
            uniform float gain;
            void main() {
                for (int i = 0; i < 3; i++) {
                    texcoord = vTexcoord[i];
                    tint = vTint[i] * gain;
                    gl_Position = gl_in[i].gl_Position;
                    EmitVertex();
                }
                EndPrimitive();
            }
            """;

    private static final String PASSTHROUGH_FSH = """
            #version 120
            varying vec2 texcoord;
            varying vec3 tint;
            uniform sampler2D tex;
            void main() {
                gl_FragData[0] = vec4(tint, 1.0) * texture2D(tex, texcoord);
            }
            """;

    private static final String COMPUTE = """
            #version 450
            layout(local_size_x = 1) in;
            layout(std430, binding = 0) buffer Block { float values[]; };
            void main() { values[0] = 1.0; }
            """;

    // (a) translation: the direct route lowers the geometry stage against the
    // interface the pair lowering fixed - the same pins the pack route carries.
    @Test
    void directRouteLowersTheGeometryStageAgainstTheSharedInterface() {
        ModGlslTranslator.Result result =
                ModGlslTranslator.translateDirect(PASSTHROUGH_VSH, PASSTHROUGH_FSH, PASSTHROUGH_GSH);
        assertTrue(result.ok(), () -> "lowering refused: " + result.failure());
        assertNotNull(result.geometry(), "the direct route must produce the geometry module text");
        String geometry = result.geometry();
        assertTrue(geometry.contains("layout(triangles) in;"), geometry);
        assertTrue(geometry.contains("layout(triangle_strip, max_vertices = 3) out;"), geometry);
        assertTrue(geometry.contains("layout(location = 0) in vec2 vTexcoord[];"), geometry);
        assertTrue(geometry.contains("layout(location = 1) in vec3 vTint[];"), geometry);
        assertTrue(geometry.contains("layout(location = 2) out vec2 texcoord;"), geometry);
        assertTrue(geometry.contains("layout(location = 3) out vec3 tint;"), geometry);
        assertTrue(geometry.contains("facet_emitVertex();"), geometry);
        // The depth remap belongs to the last vertex-processing stage: with a
        // geometry stage present it moves into the emit wrapper, in the form
        // "gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;" before the
        // wrapper's own EmitVertex(), and the vertex stage must not remap too.
        assertTrue(geometry.contains(
                "void facet_emitVertex() {\n    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;\n"
                        + "    EmitVertex();\n}"),
                geometry);
        assertFalse(result.vertex().contains("gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;"),
                "the vertex stage leaves the remap to the geometry stage's emit wrapper");
        // The call sites read facet_emitVertex(); - the one capital-E
        // EmitVertex() left in the text is the wrapper's own call.
        assertEquals(1, geometry.split("EmitVertex\\(\\)", -1).length - 1,
                "only the depth-remap wrapper's own emit stays bare");
        // The fragment stage consumes the geometry stage's outputs at the same
        // locations the pair assignment fixed for it.
        assertTrue(result.fragment().contains("layout(location = 2) in vec2 texcoord;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 3) in vec3 tint;"), result.fragment());
    }

    // (a) the full converter path: compile to a three-module bundle, then link
    // through the executor with the sink receiving that bundle.
    @Test
    void geometryProgramCompilesAndLinksThroughTheConverter() {
        DirectGlShaderCompiler.CompiledProgram compiled =
                DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH, PASSTHROUGH_GSH);
        Assumptions.assumeTrue(compiled.ok(),
                "shader compiler unavailable or the triple refused: " + compiled.failure());
        assertTrue(compiled.bundle().hasGeometry(), "the bundle must carry the geometry module");
        assertNotNull(compiled.bundle().geometryWords());
        assertTrue(compiled.bundle().geometryWords().length > 0);

        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = link(executor,
                stage(executor, GL_VERTEX_SHADER, PASSTHROUGH_VSH),
                stage(executor, GL_GEOMETRY_SHADER, PASSTHROUGH_GSH),
                stage(executor, GL_FRAGMENT_SHADER, PASSTHROUGH_FSH));
        assertEquals(1, executor.getProgrami(program, GL_LINK_STATUS),
                () -> "info log: " + executor.getProgramInfoLog(program, 4096));
        assertEquals(1, sink.graphicsProgramsCreated);
        assertEquals(1, sink.graphicsBundles.size());
        assertTrue(sink.graphicsBundles.get(0).hasGeometry(),
                "the sink must receive the geometry module with the program");
    }

    // (b) no geometry stage: the pair shape is byte-identical - the two-arg
    // entry and the null-geometry form lower and bundle exactly as before.
    @Test
    void pairProgramsKeepTheExactPairShape() {
        ModGlslTranslator.Result pair = ModGlslTranslator.translateDirect(PASSTHROUGH_VSH, PASSTHROUGH_FSH);
        ModGlslTranslator.Result nullGeometry =
                ModGlslTranslator.translateDirect(PASSTHROUGH_VSH, PASSTHROUGH_FSH, null);
        assertTrue(pair.ok(), () -> "pair lowering refused: " + pair.failure());
        assertNull(pair.geometry());
        assertTrue(pair.vertex().contains("gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;"),
                "without a geometry stage the vertex wrapper keeps the depth remap");
        assertEquals(pair.vertex(), nullGeometry.vertex());
        assertEquals(pair.fragment(), nullGeometry.fragment());
        assertNull(nullGeometry.geometry());

        DirectGlShaderCompiler.CompiledProgram compiled =
                DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH);
        Assumptions.assumeTrue(compiled.ok(),
                "shader compiler unavailable or the pair refused: " + compiled.failure());
        assertFalse(compiled.bundle().hasGeometry());
        assertNull(compiled.bundle().geometryWords());

        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = link(executor,
                stage(executor, GL_VERTEX_SHADER, PASSTHROUGH_VSH),
                stage(executor, GL_FRAGMENT_SHADER, PASSTHROUGH_FSH));
        assertEquals(1, executor.getProgrami(program, GL_LINK_STATUS),
                () -> "info log: " + executor.getProgramInfoLog(program, 4096));
        assertEquals(1, sink.graphicsBundles.size());
        assertFalse(sink.graphicsBundles.get(0).hasGeometry());
    }

    // (c) feature absent: the compiler refuses before translating, the store
    // surfaces the refusal at link, the census counts it under its own name,
    // and no program reaches the sink. Pair programs are untouched by the gate.
    @Test
    void deviceWithoutTheGeometryFeatureRefusesTheProgramCounted() {
        PackCompilerCapabilities.publishDevice(PackCompilerCapabilities.forDevice(false));
        try {
            long refusalsBefore = DirectGlRefusalCensus.count(Reason.UNSUPPORTED_STAGE);
            DirectGlShaderCompiler.CompiledProgram compiled =
                    DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH, PASSTHROUGH_GSH);
            assertFalse(compiled.ok(), "a geometry program must not compile without the device feature");
            assertNull(compiled.bundle());
            assertTrue(compiled.failure().contains("geometryShader"),
                    "the refusal names the missing feature: " + compiled.failure());
            assertEquals(refusalsBefore + 1, DirectGlRefusalCensus.count(Reason.UNSUPPORTED_STAGE),
                    "the refusal is counted under UNSUPPORTED_STAGE");

            DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
            DirectGlExecutor executor = executorWith(sink);
            int program = link(executor,
                    stage(executor, GL_VERTEX_SHADER, PASSTHROUGH_VSH),
                    stage(executor, GL_GEOMETRY_SHADER, PASSTHROUGH_GSH),
                    stage(executor, GL_FRAGMENT_SHADER, PASSTHROUGH_FSH));
            assertEquals(0, executor.getProgrami(program, GL_LINK_STATUS));
            assertTrue(executor.getProgramInfoLog(program, 4096).contains("geometryShader"),
                    "the link log names the missing feature");
            assertEquals(0, sink.graphicsProgramsCreated, "no program reaches the sink");
            assertEquals(refusalsBefore + 2, DirectGlRefusalCensus.count(Reason.UNSUPPORTED_STAGE));

            DirectGlShaderCompiler.CompiledProgram pair =
                    DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH);
            Assumptions.assumeTrue(pair.ok(),
                    "shader compiler unavailable or the pair refused: " + pair.failure());
            assertFalse(pair.bundle().hasGeometry(), "the gate never touches pair programs");
        } finally {
            PackCompilerCapabilities.publishDevice(null);
        }
    }

    // A compute stage and a geometry stage never link into one program: the
    // mix keeps the unsupported-stage refusal instead of picking a side.
    @Test
    void computeAndGeometryStagesRefuseToShareAProgram() {
        long refusalsBefore = DirectGlRefusalCensus.count(Reason.UNSUPPORTED_STAGE);
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = link(executor,
                stage(executor, GL_COMPUTE_SHADER, COMPUTE),
                stage(executor, GL_GEOMETRY_SHADER, PASSTHROUGH_GSH));
        assertEquals(0, executor.getProgrami(program, GL_LINK_STATUS));
        assertEquals(0, sink.graphicsProgramsCreated + sink.computeProgramsCreated);
        assertEquals(refusalsBefore + 1, DirectGlRefusalCensus.count(Reason.UNSUPPORTED_STAGE));
    }

    // The sink side of the wire (source pin - building a pipeline needs a
    // device): the program record carries the geometry module through its
    // lifecycle, pipeline creation adds the GEOMETRY stage between vertex and
    // fragment for such programs, and the descriptor layouts the geometry
    // stage reads through are visible to it.
    @Test
    void sinkCarriesTheGeometryStageIntoThePipeline() throws IOException {
        String sink = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java"));
        assertTrue(sink.contains("long geometryModule;"), "the program record carries the geometry module");
        assertTrue(sink.contains("rec.geometryModule = createShaderModule(bundle.geometryWords());"),
                "program creation builds the geometry module from the bundle");
        assertTrue(sink.contains("VK10.VK_SHADER_STAGE_GEOMETRY_BIT"),
                "pipeline creation adds the geometry stage");
        assertTrue(sink.contains("geometryShaderSupported()"),
                "the sink re-checks the device fact before creating a geometry program");
        String context = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"));
        assertTrue(context.contains("public boolean geometryShaderSupported()"),
                "the context publishes the device fact the sink gate reads");
    }

    @Test
    void geometryModuleWordsAreSpirvAndCompileDeterministically() {
        DirectGlShaderCompiler.CompiledProgram first =
                DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH, PASSTHROUGH_GSH);
        Assumptions.assumeTrue(first.ok(), "shader compiler unavailable: " + first.failure());
        int[] words = first.bundle().geometryWords();
        assertNotNull(words);
        assertTrue(words.length > 5, "a geometry module is more than a header");
        assertEquals(0x07230203, words[0], "geometry words carry the SPIR-V magic");
        DirectGlShaderCompiler.CompiledProgram second =
                DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH, PASSTHROUGH_GSH);
        assertTrue(second.ok(), () -> "second compile refused: " + second.failure());
        assertEquals(java.util.Arrays.toString(words),
                java.util.Arrays.toString(second.bundle().geometryWords()),
                "the same triple compiles to the same geometry module");
    }

    @Test
    void emptyGeometrySourceIsRefusedNotDroppedToAPair() {
        ModGlslTranslator.Result result =
                ModGlslTranslator.translateDirect(PASSTHROUGH_VSH, PASSTHROUGH_FSH, "");
        assertFalse(result.ok(), "an empty geometry stage must not silently become a pair program");
        DirectGlShaderCompiler.CompiledProgram compiled =
                DirectGlShaderCompiler.compileProgram(PASSTHROUGH_VSH, PASSTHROUGH_FSH, "");
        assertFalse(compiled.ok());
        assertNull(compiled.bundle());
    }

    @Test
    void relinkingTheSameGeometryProgramKeepsOneBundlePerLink() {
        DirectGlExecutorTest.FakeSink sink = new DirectGlExecutorTest.FakeSink();
        DirectGlExecutor executor = executorWith(sink);
        int program = link(executor,
                stage(executor, GL_VERTEX_SHADER, PASSTHROUGH_VSH),
                stage(executor, GL_GEOMETRY_SHADER, PASSTHROUGH_GSH),
                stage(executor, GL_FRAGMENT_SHADER, PASSTHROUGH_FSH));
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable: " + executor.getProgramInfoLog(program, 4096));
        executor.linkProgram(program);
        assertEquals(1, executor.getProgrami(program, GL_LINK_STATUS),
                () -> "relink info log: " + executor.getProgramInfoLog(program, 4096));
        assertTrue(sink.graphicsBundles.stream().allMatch(bundle -> bundle.hasGeometry()),
                "every link of a geometry program carries the geometry module");
    }

    // -- helpers ----------------------------------------------------------------

    private static DirectGlExecutor executorWith(DirectGlExecutorTest.FakeSink sink) {
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        return executor;
    }

    private static int stage(DirectGlExecutor executor, int type, String source) {
        int shader = executor.createShader(type);
        executor.shaderSource(shader, source);
        executor.compileShader(shader);
        return shader;
    }

    private static int link(DirectGlExecutor executor, int... shaders) {
        int program = executor.createProgram();
        for (int shader : shaders) {
            executor.attachShader(program, shader);
        }
        executor.linkProgram(program);
        return program;
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
