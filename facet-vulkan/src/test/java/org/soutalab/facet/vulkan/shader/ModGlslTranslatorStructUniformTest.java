package org.soutalab.facet.vulkan.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.lwjgl.util.shaderc.Shaderc;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator.Result;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator.UniformMember;

/**
 * Struct-typed loose uniforms on the direct route (q-facet-v041-0050): Albedo's
 * fastlight/entitylight programs declare {@code uniform Light lights[100]} and the guest
 * supplies the value leaf by leaf ({@code lights[i].color} and friends), so the lowering
 * hoists the struct definition into the common header, lays the type out by the std140
 * struct rules, keeps ONE struct member in the emitted block, and reports the interface
 * as the leaf expansion. The pack route keeps refusing the shape: its plan carries no
 * leaf-expanded supply.
 */
final class ModGlslTranslatorStructUniformTest {

    private static final String VERTEX = """
            #version 120
            void main() {
                gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
            }
            """;

    private static final String ALBEDO_FRAGMENT = """
            #version 120
            struct Light {
                vec4 color;
                vec3 position;
                vec3 heading;
                float angle;
            };
            uniform Light lights[100];
            uniform int lightCount;
            void main() {
                vec4 c = vec4(0.0);
                for (int i = 0; i < lightCount; i++) {
                    c += lights[i].color * lights[i].angle;
                    c.xyz += lights[i].position + lights[i].heading;
                }
                gl_FragColor = c;
            }
            """;

    @Test
    void lowersAnAlbedoStructArrayWithLeafOffsets() {
        Result result = ModGlslTranslator.translateDirect(VERTEX, ALBEDO_FRAGMENT);
        assertTrue(result.ok(), () -> "struct lowering refused: " + result.failure());

        // The vertex stage's gl_ModelViewProjectionMatrix use makes the translator inject
        // its standard mat4 first (offset 0, 64 bytes), so the struct array starts at 64.
        // Light by the std140 struct rules: color@0, position@16, heading@32, angle@44,
        // size 48 - so element i starts at 64 + 48*i and the block is 100 elements plus
        // the trailing int, which lands in the padding after the last element's angle.
        Map<String, UniformMember> byName = result.uniforms().stream()
                .collect(Collectors.toMap(UniformMember::name, Function.identity()));
        assertEquals(402, result.uniforms().size());
        assertLeaf(byName, "facet_ModelViewProjectionMatrix", "mat4", 0);
        assertLeaf(byName, "lights[0].color", "vec4", 64);
        assertLeaf(byName, "lights[0].position", "vec3", 64 + 16);
        assertLeaf(byName, "lights[0].heading", "vec3", 64 + 32);
        assertLeaf(byName, "lights[0].angle", "float", 64 + 44);
        assertLeaf(byName, "lights[1].color", "vec4", 64 + 48);
        assertLeaf(byName, "lights[99].angle", "float", 64 + 99 * 48 + 44);
        assertLeaf(byName, "lightCount", "int", 64 + 100 * 48);
        assertEquals(64 + 100 * 48 + 16, result.uniformBlockSize());

        // The emitted block keeps the single struct member, and the definition is hoisted
        // ahead of it (the block is emitted before the body the definition came from).
        String fragment = result.fragment();
        int defAt = fragment.indexOf("struct Light {");
        int blockAt = fragment.indexOf("uniform FacetModUniforms {");
        assertTrue(defAt >= 0 && blockAt > defAt,
                () -> "struct definition not hoisted ahead of the block:\n" + fragment);
        assertTrue(fragment.contains("Light lights[100];"),
                () -> "block does not keep the single struct member:\n" + fragment);
        assertEquals(defAt, fragment.lastIndexOf("struct Light {"),
                () -> "struct definition emitted twice:\n" + fragment);

        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersANonArrayStructUniform() {
        Result result = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Fog {
                    vec3 color;
                    float density;
                };
                uniform Fog fog;
                void main() {
                    gl_FragColor = vec4(fog.color, fog.density);
                }
                """);
        assertTrue(result.ok(), () -> "struct lowering refused: " + result.failure());
        Map<String, UniformMember> byName = result.uniforms().stream()
                .collect(Collectors.toMap(UniformMember::name, Function.identity()));
        // The injected standard mat4 leads the block (see the Albedo test), so fog's
        // leaves sit at 64 and 64+12 and the block is 64 + the struct's padded 16.
        assertEquals(3, result.uniforms().size());
        assertLeaf(byName, "fog.color", "vec3", 64);
        assertLeaf(byName, "fog.density", "float", 64 + 12);
        assertEquals(80, result.uniformBlockSize());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersANestedStructUniform() {
        Result result = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Inner {
                    vec2 a;
                    float b;
                };
                struct Outer {
                    Inner inner;
                    vec4 tail;
                };
                uniform Outer outer;
                void main() {
                    gl_FragColor = vec4(outer.inner.a, outer.inner.b, 1.0) + outer.tail;
                }
                """);
        assertTrue(result.ok(), () -> "nested struct lowering refused: " + result.failure());
        // Inner: a@0 (8 bytes), b@8, size rounded to its alignment 16. Outer: inner@0
        // (16 bytes), tail@16, size 32. The whole struct sits after the injected
        // standard mat4 at offset 64, so the block is 64 + 32.
        Map<String, UniformMember> byName = result.uniforms().stream()
                .collect(Collectors.toMap(UniformMember::name, Function.identity()));
        assertEquals(4, result.uniforms().size());
        assertLeaf(byName, "outer.inner.a", "vec2", 64);
        assertLeaf(byName, "outer.inner.b", "float", 64 + 8);
        assertLeaf(byName, "outer.tail", "vec4", 64 + 16);
        assertEquals(96, result.uniformBlockSize());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The full Albedo shape (q-facet-v041-0067): the struct uniform sits AFTER two sampler
     * declarations in the vertex stage, and one of those samplers is named {@code sampler} -
     * legal in the source's GLSL 120, a reserved word at 450, where the re-emitted declaration
     * {@code uniform sampler2D sampler;} died in shaderc with "syntax error, unexpected
     * SAMPLER, expecting COMMA or SEMICOLON" (the live leg's programs 6 and 9, lowered lines
     * 37 and 35). The lowering renames the name in the header and in body references alike,
     * and keeps reporting it under its GL name.
     */
    @Test
    void lowersTheAlbedoShapeWithASamplerNamedSampler() {
        Result result = ModGlslTranslator.translateDirect("""
                #version 120
                struct Light {
                    vec4 color;
                    vec3 position;
                    vec3 heading;
                    float angle;
                };
                uniform int chunkX;
                uniform sampler2D sampler;
                uniform sampler2D lightmap;
                uniform mat4 modelview;
                uniform Light lights[100];
                uniform int lightCount;
                void main() {
                    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex
                            + lights[0].color * float(lightCount + chunkX)
                            + texture2D(sampler, vec2(0.0)) + texture2D(lightmap, vec2(0.0));
                }
                """, """
                #version 120
                uniform sampler2D sampler;
                uniform sampler2D lightmap;
                void main() {
                    gl_FragColor = texture2D(sampler, vec2(0.0)) + texture2D(lightmap, vec2(0.0));
                }
                """);
        assertTrue(result.ok(), () -> "albedo shape refused: " + result.failure());
        assertEquals(java.util.List.of("sampler", "lightmap"),
                result.samplers().stream().map(ModGlslTranslator.SamplerBinding::name).toList());
        for (String stage : java.util.List.of(result.vertex(), result.fragment())) {
            assertTrue(stage.contains("uniform sampler2D facet_r_sampler;"),
                    () -> "sampler not renamed in the header:\n" + stage);
            assertFalse(stage.contains("uniform sampler2D sampler;"),
                    () -> "reserved name re-emitted verbatim:\n" + stage);
            assertFalse(stage.contains("texture(sampler,"),
                    () -> "body reference not renamed with the declaration:\n" + stage);
        }
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The other seat of the word in a modern source: {@code uniform sampler s;} spells the
     * sampler-object TYPE, a keyword position the reserved-word rename must not touch
     * (q-facet-v041-0067). The declaration survives verbatim and still compiles.
     */
    @Test
    void keepsTheSamplerObjectTypeSpellingInAModernSource() {
        Result result = ModGlslTranslator.translateComputeDirect("""
                #version 450
                layout(local_size_x = 1) in;
                uniform sampler s;
                layout(std430, binding = 4) buffer Values {
                    float data[];
                } values;
                void main() {
                    values.data[0] = 1.0;
                }
                """);
        assertTrue(result.ok(), () -> "sampler-object type refused: " + result.failure());
        assertTrue(result.vertex().contains("uniform sampler s;"),
                () -> "sampler-object type renamed:\n" + result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_compute_shader);
    }

    @Test
    void refusesTheSameStructNameWithDifferentMembersAcrossStages() {
        Result result = ModGlslTranslator.translateDirect("""
                #version 120
                struct Light {
                    vec4 color;
                };
                uniform Light light;
                void main() {
                    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex + light.color;
                }
                """, """
                #version 120
                struct Light {
                    vec4 color;
                    float angle;
                };
                uniform Light light;
                void main() {
                    gl_FragColor = light.color * light.angle;
                }
                """);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("different members"),
                () -> "unexpected failure: " + result.failure());
    }

    @Test
    void refusesAStructUniformInitializer() {
        Result result = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Fog {
                    vec3 color;
                    float density;
                };
                uniform Fog fog = Fog(vec3(1.0), 0.5);
                void main() {
                    gl_FragColor = vec4(fog.color, fog.density);
                }
                """);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("initializer"),
                () -> "unexpected failure: " + result.failure());
    }

    @Test
    void thePackRouteStillRefusesAStructUniform() {
        Result result = ModGlslTranslator.translatePack(VERTEX, ALBEDO_FRAGMENT);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("is not lowered"),
                () -> "unexpected failure: " + result.failure());
    }

    @Test
    void lowersAStructUniformOnTheComputeRoute() {
        Result result = ModGlslTranslator.translateComputeDirect("""
                #version 450
                layout(local_size_x = 1) in;
                struct Light {
                    vec4 color;
                    vec3 position;
                    vec3 heading;
                    float angle;
                };
                uniform Light lights[2];
                layout(std430, binding = 4) buffer Values {
                    float data[];
                } values;
                void main() {
                    values.data[0] = lights[1].angle + lights[0].color.x;
                }
                """);
        assertTrue(result.ok(), () -> "compute struct lowering refused: " + result.failure());
        Map<String, UniformMember> byName = result.uniforms().stream()
                .collect(Collectors.toMap(UniformMember::name, Function.identity()));
        assertEquals(8, result.uniforms().size());
        assertLeaf(byName, "lights[1].angle", "float", 48 + 44);
        assertCompiles(result.vertex(), Shaderc.shaderc_compute_shader);
    }

    /**
     * A member declaration may carry several declarators of the one type
     * ({@code float a, b;}): each becomes its own member, in order, with its own
     * array size, so the layout and leaf expansion match the one-per-line spelling.
     */
    @Test
    void lowersMultiDeclaratorStructMembers() {
        Result result = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Pair {
                    float a, b;
                    vec3 c, d[2];
                };
                uniform Pair pair;
                void main() {
                    gl_FragColor = vec4(pair.c + pair.d[0] + pair.d[1], pair.a + pair.b);
                }
                """);
        assertTrue(result.ok(), () -> "multi-declarator struct refused: " + result.failure());
        Map<String, UniformMember> byName = result.uniforms().stream()
                .collect(Collectors.toMap(UniformMember::name, Function.identity()));
        // Pair by the std140 struct rules: a@0, b@4, c@16, d@32 (array stride 16),
        // size 64; the struct sits after the injected standard mat4 at offset 64.
        assertEquals(5, result.uniforms().size());
        assertLeaf(byName, "pair.a", "float", 64);
        assertLeaf(byName, "pair.b", "float", 64 + 4);
        assertLeaf(byName, "pair.c", "vec3", 64 + 16);
        assertLeaf(byName, "pair.d", "vec3", 64 + 32);
        assertEquals(2, byName.get("pair.d").arrayLength());
        assertEquals(128, result.uniformBlockSize());
        assertTrue(result.fragment().contains("float a;\n    float b;"),
                () -> "members not normalised one per line:\n" + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesDuplicateAndInitializedStructMembers() {
        Result duplicate = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Pair {
                    float a, a;
                };
                uniform Pair pair;
                void main() {
                    gl_FragColor = vec4(pair.a);
                }
                """);
        assertFalse(duplicate.ok());
        assertTrue(duplicate.failure().contains("declares member a twice"),
                () -> "unexpected failure: " + duplicate.failure());

        Result initialized = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Pair {
                    float a = 1.0, b;
                };
                uniform Pair pair;
                void main() {
                    gl_FragColor = vec4(pair.a + pair.b);
                }
                """);
        assertFalse(initialized.ok());
        assertTrue(initialized.failure().contains("initializer"),
                () -> "unexpected failure: " + initialized.failure());

        Result garbage = ModGlslTranslator.translateDirect(VERTEX, """
                #version 120
                struct Pair {
                    float a, ;
                };
                uniform Pair pair;
                void main() {
                    gl_FragColor = vec4(pair.a);
                }
                """);
        assertFalse(garbage.ok());
        assertTrue(garbage.failure().contains("not lowered"),
                () -> "unexpected failure: " + garbage.failure());
    }

    private static void assertLeaf(Map<String, UniformMember> byName, String name, String type, int offset) {
        UniformMember leaf = byName.get(name);
        assertTrue(leaf != null, () -> "leaf " + name + " missing from " + byName.keySet());
        assertEquals(type, leaf.type(), () -> "leaf " + name + " type");
        assertEquals(offset, leaf.offset(), () -> "leaf " + name + " offset");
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
