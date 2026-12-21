package org.soutalab.facet.vulkan.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.util.shaderc.Shaderc;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator.BlockBinding;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator.Result;

/**
 * The single-stage compute lowering (bundle I): a guest compute shader is lowered under
 * the same layout conventions as a graphics pair - loose uniforms packed into the std140
 * block at set 0 binding 0, guest blocks seated after it in set 0 with their spelled GL
 * binding point carried as the supply key, samplers and images in set 1 - and the
 * workgroup-size declaration, which is not a declaration the pair pipeline extracts,
 * reaches the output untouched. The lowered source is checked by compiling it with
 * shaderc as a compute stage.
 */
final class ModGlslTranslatorComputeTest {

    private static final String COMPUTE_SOURCE = """
            #version 450
            layout(local_size_x = 8, local_size_y = 2) in;
            uniform float scale;
            uniform sampler2D tex;
            layout(std430, binding = 4) buffer Values {
                float data[];
            } values;
            void main() {
                vec4 t = texelFetch(tex, ivec2(0), 0);
                values.data[gl_GlobalInvocationID.x] *= scale + t.x;
            }
            """;

    @Test
    void lowersAComputeShaderUnderThePairLayoutConventions() {
        Result result = ModGlslTranslator.translateComputeDirect(COMPUTE_SOURCE);
        assertTrue(result.ok(), () -> "compute lowering refused: " + result.failure());
        String lowered = result.vertex();

        // The workgroup declaration is the stage's own: not extracted, not rewritten.
        assertTrue(lowered.contains("layout(local_size_x = 8, local_size_y = 2) in;"),
                () -> "local_size declaration lost:\n" + lowered);

        // The loose uniform is packed into the std140 block, first member at offset 0.
        assertEquals(1, result.uniforms().size());
        assertEquals("scale", result.uniforms().get(0).name());
        assertEquals(0, result.uniforms().get(0).offset());
        assertTrue(lowered.contains("layout(set = 0, binding = 0, std140) uniform FacetModUniforms"),
                () -> "packed uniform block missing:\n" + lowered);

        // The SSBO: set 0, seated after the packed block, spelled point kept for supply.
        assertEquals(1, result.blocks().size());
        BlockBinding block = result.blocks().get(0);
        assertEquals("Values", block.name());
        assertEquals("buffer", block.storage());
        assertEquals(0, block.set());
        assertEquals(1, block.binding());
        assertEquals(4, block.declaredPoint());
        assertTrue(lowered.contains("layout(set = 0, binding = 1"),
                () -> "block not seated at set 0 binding 1:\n" + lowered);

        // The sampler rides set 1, first seat.
        assertEquals(1, result.samplers().size());
        assertEquals(0, result.samplers().get(0).binding());
        assertTrue(lowered.contains("layout(set = 1, binding = 0) uniform sampler2D tex;"),
                () -> "sampler not seated at set 1 binding 0:\n" + lowered);

        assertCompiles(lowered, Shaderc.shaderc_compute_shader);
    }

    @Test
    void aStorageImageUniformIsListedAsAnImage() {
        Result result = ModGlslTranslator.translateComputeDirect("""
                #version 450
                layout(local_size_x = 1) in;
                uniform image2D img;
                void main() {
                    imageStore(img, ivec2(gl_GlobalInvocationID.xy), vec4(1.0));
                }
                """);
        assertTrue(result.ok(), () -> "compute lowering refused: " + result.failure());
        assertEquals(1, result.images().size());
        assertEquals("img", result.images().get(0).name());
        assertEquals("image2D", result.images().get(0).type());
        assertEquals(0, result.images().get(0).binding());
    }

    /**
     * The reserved-word rename must not unmake keyword positions: {@code shared}
     * compute memory at a declaration head and the {@code sampler} object type
     * behind a precision or parameter qualifier are grammar, not chosen names.
     * Renaming either left invalid 450 ({@code facet_r_shared float tile[64];},
     * {@code uniform highp facet_r_sampler s;}) for shaderc to refuse.
     */
    @Test
    void sharedMemoryAndPrecisionQualifiedSamplerSurviveTheRename() {
        Result result = ModGlslTranslator.translateComputeDirect("""
                #version 450
                layout(local_size_x = 64) in;
                shared float tile[64];
                shared highp vec4 acc;
                #ifdef FACET_TILE
                shared float other[4];
                #endif
                uniform highp sampler s;
                uniform sampler2D tex;
                float pick(in sampler smp) { return 1.0; }
                float pickPrecise(in highp sampler smp) { return 2.0; }
                layout(std430, binding = 0) buffer Out {
                    float data[];
                } outBuf;
                void main() {
                    tile[gl_LocalInvocationIndex] = texelFetch(tex, ivec2(0), 0).x;
                    acc = vec4(tile[0]);
                    barrier();
                    outBuf.data[0] = tile[63] + acc.x + pick(s) + pickPrecise(s);
                }
                """);
        assertTrue(result.ok(), () -> "compute lowering refused: " + result.failure());
        String lowered = result.vertex();
        assertTrue(lowered.contains("shared float tile[64];"),
                () -> "shared declaration renamed:\n" + lowered);
        assertTrue(lowered.contains("shared highp vec4 acc;"),
                () -> "precision shared declaration renamed:\n" + lowered);
        assertTrue(lowered.contains("shared float other[4];"),
                () -> "shared declaration after a preprocessor line renamed:\n" + lowered);
        assertTrue(lowered.contains("in sampler smp"),
                () -> "in sampler parameter renamed:\n" + lowered);
        assertTrue(lowered.contains("in highp sampler smp"),
                () -> "precision sampler parameter renamed:\n" + lowered);
        assertFalse(lowered.contains("facet_r_shared"), lowered);
        assertFalse(lowered.contains("facet_r_sampler"), lowered);
        // The precision-qualified sampler object is a sampler binding like any other.
        assertEquals(2, result.samplers().size());
        assertEquals("s", result.samplers().get(0).name());
        assertEquals("sampler", result.samplers().get(0).type());
        assertCompiles(lowered, Shaderc.shaderc_compute_shader);

        // `inout sampler` is grammar-shaped even though shaderc refuses opaque
        // output parameters: the guard keeps the token for the compiler to
        // judge, instead of renaming it into a different error. Text only.
        Result inout = ModGlslTranslator.translateComputeDirect("""
                #version 450
                layout(local_size_x = 1) in;
                void touch(inout sampler smp) { }
                void main() { }
                """);
        assertTrue(inout.ok(), () -> "compute lowering refused: " + inout.failure());
        assertTrue(inout.vertex().contains("inout sampler smp"), inout.vertex());
        assertFalse(inout.vertex().contains("facet_r_sampler"), inout.vertex());
    }

    /** Name-position {@code shared}/{@code sampler} still rename: 450 reserves both. */
    @Test
    void variablesNamedSharedAndSamplerStillRename() {
        Result result = ModGlslTranslator.translateComputeDirect("""
                #version 450
                layout(local_size_x = 1) in;
                uniform sampler2D sampler;
                layout(std430, binding = 0) buffer Out {
                    float data[];
                } outBuf;
                void main() {
                    float shared = texelFetch(sampler, ivec2(0), 0).x;
                    shared += 1.0;
                    outBuf.data[0] = shared;
                }
                """);
        assertTrue(result.ok(), () -> "compute lowering refused: " + result.failure());
        String lowered = result.vertex();
        assertTrue(lowered.contains("float facet_r_shared ="), lowered);
        assertTrue(lowered.contains("facet_r_shared += 1.0;"), lowered);
        assertTrue(lowered.contains("uniform sampler2D facet_r_sampler;"), lowered);
        assertFalse(lowered.contains("float shared"), lowered);
        // The reported interface keeps the GL name the caller asks for.
        assertEquals("sampler", result.samplers().get(0).name());
        assertCompiles(lowered, Shaderc.shaderc_compute_shader);
    }

    private static void assertCompiles(String source, int kind) {
        long compiler = Shaderc.shaderc_compiler_initialize();
        long options = Shaderc.shaderc_compile_options_initialize();
        long result = 0L;
        try {
            Shaderc.shaderc_compile_options_set_target_env(options, Shaderc.shaderc_target_env_vulkan,
                    Shaderc.shaderc_env_version_vulkan_1_2);
            result = Shaderc.shaderc_compile_into_spv(compiler, source, kind, "mod-program", "main", options);
            int status = Shaderc.shaderc_result_get_compilation_status(result);
            String log = Shaderc.shaderc_result_get_error_message(result);
            assertEquals(Shaderc.shaderc_compilation_status_success, status,
                    () -> "shaderc rejected the lowered stage: " + log + "\n" + source);
            assertTrue(Shaderc.shaderc_result_get_length(result) > 20);
        } finally {
            if (result != 0L) {
                Shaderc.shaderc_result_release(result);
            }
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
