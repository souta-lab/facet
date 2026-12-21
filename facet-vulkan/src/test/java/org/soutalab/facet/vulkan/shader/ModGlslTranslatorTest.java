package org.soutalab.facet.vulkan.shader;

import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.Std140UniformPacker;
import org.soutalab.facet.vulkan.shader.ModPushConstantLimit;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator;

import org.junit.jupiter.api.Test;
import org.lwjgl.util.shaderc.Shaderc;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lowering of a mod's legacy GLSL program is checked by compiling its output with shaderc for Vulkan 1.2, and by
 * pinning the interface (locations, std140 offsets, sampler bindings) the native pass will fill.
 * <p>
 * The programs here are written for the test in the shape GTCEu's bloom passes have (a {@code #version 120}
 * full-screen quad whose vertex stage takes one {@code attribute vec2}, a fragment stage of {@code texture2D} reads and
 * {@code gl_FragColor}, float and vec2 uniforms, several samplers), not copied from the mod.
 */
class ModGlslTranslatorTest {

    private static final String QUAD_VERTEX = """
            #version 120
            attribute vec2 position;
            varying vec2 uv; // the full-screen quad's texture coordinate
            void main(void) {
                gl_Position = vec4(position, 0.0, 1.0);
                uv = position * 0.5 + 0.5;
            }
            """;

    private static final String COMBINE_FRAGMENT = """
            #version 120
            varying vec2 uv;
            uniform sampler2D first;
            uniform sampler2D second;
            uniform float strength;
            uniform vec2 texel, direction;
            /* weights for a five-tap kernel */
            uniform float weights[5];
            float shaped(const in float f) { return mix(f, 1.2 - f, strength); }
            void main() {
                vec4 sum = texture2D(first, uv) * weights[0];
                for (int i = 1; i < 5; i++) {
                    sum += texture2D(second, uv + direction * texel * float(i)) * weights[i];
                }
                gl_FragColor = sum * shaped(0.8);
            }
            """;

    @Test
    void lowersTheQuadPassAndShadercCompilesBothStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, COMBINE_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.Attribute("position", "vec2", 0)), result.attributes());
        assertEquals(List.of("uv"), result.varyings());
        assertEquals(List.of(new ModGlslTranslator.SamplerBinding("first", "sampler2D", 0),
                new ModGlslTranslator.SamplerBinding("second", "sampler2D", 1)), result.samplers());
        // std140: float at 0, vec2s at 8 and 16, the float[5] array at 32 with a 16-byte stride.
        assertEquals(List.of(new ModGlslTranslator.UniformMember("strength", "float", 0, 0, 4),
                new ModGlslTranslator.UniformMember("texel", "vec2", 0, 8, 8),
                new ModGlslTranslator.UniformMember("direction", "vec2", 0, 16, 8),
                new ModGlslTranslator.UniformMember("weights", "float", 5, 32, 80)), result.uniforms());
        assertEquals(112, result.uniformBlockSize());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * Three {@code mat4} and nothing else: 192 bytes of std140 block. This is the shape GLSM's fixed-function vertex
     * generator emits before any optional uniform ({@code u_ModelViewMatrix}, {@code u_ProjectionMatrix},
     * {@code u_MVPMatrix}), and the block every Demonica leg had refused under the old 128-byte ceiling.
     */
    private static final String THREE_MATRIX_FRAGMENT = """
            #version 120
            uniform mat4 modelView;
            uniform mat4 projection;
            uniform mat4 mvp;
            void main() { gl_FragColor = vec4(1.0); }
            """;

    @Test
    void acceptsABlockUpToTheSelectedDevicesPushConstantLimit() {
        ModPushConstantLimit.noteDevice(256);
        try {
            assertEquals(256, ModPushConstantLimit.limit());
            ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, THREE_MATRIX_FRAGMENT);
            assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
            assertEquals(192, result.uniformBlockSize());
            assertFalse(result.uniformsViaBuffer());
            assertTrue(result.fragment().contains("layout(push_constant, std140) uniform FacetModUniforms"));
            // Accepted is not the same as compilable: the point of raising the ceiling is that shaderc now gets to see
            // the block, so the stage is compiled here rather than only counted.
            assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    /**
     * The shape GLSM's fixed-function generator emits (written for the test in that shape, not copied from the
     * mod): GLSL 330 core - attributes carrying their own {@code layout(location = N)}, plain {@code in}/{@code out}
     * varyings, the fragment stage's own {@code out vec4}, a {@code texture()} call, and the three matrices of the
     * FFP vertex stage (192 bytes of push block). The old declaration recognition saw none of the {@code in}/{@code out}
     * globals, so they reached shaderc with no location and SPIR-V refused the program (leg 16, program=16).
     */
    private static final String FFP_VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 a_Position;
            layout(location = 1) in vec4 a_Color;
            layout(location = 2) in vec4 a_TexCoord0;
            uniform mat4 u_ModelViewMatrix;
            uniform mat4 u_ProjectionMatrix;
            uniform mat4 u_MVPMatrix;
            out vec4 v_Color;
            out vec4 v_TexCoord0;
            void main() {
                gl_Position = u_MVPMatrix * vec4(a_Position, 1.0);
                v_Color = a_Color;
                v_TexCoord0 = a_TexCoord0;
            }
            """;

    private static final String FFP_FRAGMENT = """
            #version 330 core
            in vec4 v_Color;
            in vec4 v_TexCoord0;
            uniform sampler2D u_Sampler0;
            out vec4 fragColor;
            void main() {
                fragColor = texture(u_Sampler0, v_TexCoord0.st) * v_Color;
            }
            """;

    @Test
    void lowersModernInOutGlobalsAndShadercCompilesBothStages() {
        ModPushConstantLimit.noteDevice(256);
        try {
            ModGlslTranslator.Result result = ModGlslTranslator.translate(FFP_VERTEX, FFP_FRAGMENT);
            assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
            // The attributes keep the locations the source declared: the mod's own vertex setup binds by them.
            assertEquals(List.of(new ModGlslTranslator.Attribute("a_Position", "vec3", 0),
                    new ModGlslTranslator.Attribute("a_Color", "vec4", 1),
                    new ModGlslTranslator.Attribute("a_TexCoord0", "vec4", 2)), result.attributes());
            assertEquals(List.of("v_Color", "v_TexCoord0"), result.varyings());
            assertEquals(192, result.uniformBlockSize());
            assertEquals(1, result.fragOutputCount());
            assertTrue(result.vertex().contains("layout(location = 0) out vec4 v_Color;"), result.vertex());
            assertTrue(result.vertex().contains("layout(location = 1) out vec4 v_TexCoord0;"), result.vertex());
            assertTrue(result.fragment().contains("layout(location = 0) in vec4 v_Color;"), result.fragment());
            assertTrue(result.fragment().contains("layout(location = 0) out vec4 fragColor;"), result.fragment());
            // The stage declared its own output, so the lowered gl_FragColor output is not emitted beside it.
            assertFalse(result.fragment().contains("facet_FragColor"), result.fragment());
            assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    @Test
    void honoursAnExplicitVaryingLocationFromEitherStageAndKeepsInterpolation() {
        String vertex = """
                #version 330 core
                layout(location = 0) in vec3 a_Position;
                flat out vec2 v_LineStart;
                out vec4 v_Color;
                void main() {
                    gl_Position = vec4(a_Position, 1.0);
                    v_LineStart = vec2(0.0);
                    v_Color = vec4(1.0);
                }
                """;
        String fragment = """
                #version 330 core
                layout(location = 3) flat in vec2 v_LineStart;
                in vec4 v_Color;
                out vec4 fragColor;
                void main() { fragColor = v_Color + vec4(v_LineStart, 0.0, 1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        // The fragment stage's number binds the pair; the unnumbered varying takes the first free location.
        assertTrue(result.vertex().contains("layout(location = 3) flat out vec2 v_LineStart;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 3) flat in vec2 v_LineStart;"), result.fragment());
        assertTrue(result.vertex().contains("layout(location = 0) out vec4 v_Color;"), result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesConflictingVaryingLocationsAcrossStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(
                "#version 330 core\nlayout(location = 1) out vec4 v_Data;\n"
                        + "void main() { gl_Position = vec4(0.0); v_Data = vec4(1.0); }",
                "#version 330 core\nlayout(location = 2) in vec4 v_Data;\nout vec4 fragColor;\n"
                        + "void main() { fragColor = v_Data; }");
        assertFalse(result.ok());
        assertTrue(result.failure().contains("v_Data"), result.failure());
        assertTrue(result.failure().contains("location 1"), result.failure());
        assertTrue(result.failure().contains("2 in the fragment stage"), result.failure());
    }

    @Test
    void lowersABlockAboveTheSelectedDevicesLimitThroughTheUniformBuffer() {
        ModPushConstantLimit.noteDevice(256);
        try {
            // Five mat4: 320 bytes, above this device's 256. The limit is a property of the push route, not of
            // the block, so the program lowers with the block as a uniform buffer at the set's first free
            // binding (no samplers or images here, so binding 0) instead of being refused - the shape
            // Demonica's 480/496-byte deferred programs and 1568-byte gbuffers programs need.
            String vertex = """
                    #version 120
                    uniform mat4 a, b, c, d, e;
                    void main() { gl_Position = a * vec4(0.0); }
                    """;
            ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex,
                    "void main() { gl_FragColor = vec4(1.0); }");
            assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
            assertEquals(320, result.uniformBlockSize());
            assertTrue(result.uniformsViaBuffer());
            assertTrue(result.vertex().contains(
                    "layout(set = 0, binding = 0, std140) uniform FacetModUniforms"), result.vertex());
            assertFalse(result.vertex().contains("push_constant"), result.vertex());
            assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    @Test
    void namesTheUniformBufferBindingAfterTheSamplersAndImages() {
        ModPushConstantLimit.noteDevice(256);
        try {
            // One sampler: the block's binding is 1, the index the pipeline's descriptor layout declares after
            // the sampler bindings. The two sides must agree or the set binds the block where the shader reads
            // a texture.
            String fragment = """
                    #version 120
                    uniform sampler2D tex;
                    uniform mat4 a, b, c, d, e;
                    void main() { gl_FragColor = texture2D(tex, vec2(0.0)) + a[0] + b[0] + c[0] + d[0] + e[0]; }
                    """;
            ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
            assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
            assertEquals(320, result.uniformBlockSize());
            assertTrue(result.uniformsViaBuffer());
            assertEquals(1, result.samplers().size());
            assertTrue(result.fragment().contains(
                    "layout(set = 0, binding = 1, std140) uniform FacetModUniforms"), result.fragment());
            assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    @Test
    void routesByTheGuaranteedMinimumWhileNoDeviceIsSelected() {
        ModPushConstantLimit.forgetDeviceForTest();
        assertEquals(128, ModPushConstantLimit.limit());
        assertTrue(ModPushConstantLimit.source().contains("no device selected"), ModPushConstantLimit.source());
        // The threshold still selects the route before a device is selected - a 192-byte block takes the
        // buffer route, which any device can carry, rather than being refused until selection happens.
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, THREE_MATRIX_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(192, result.uniformBlockSize());
        assertTrue(result.uniformsViaBuffer());
        assertTrue(result.fragment().contains(
                "layout(set = 0, binding = 0, std140) uniform FacetModUniforms"), result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersTheFixedFunctionInputsAModStillReads() {
        String vertex = """
                #version 110
                void main() {
                    gl_TexCoord[0] = gl_MultiTexCoord0;
                    gl_FrontColor = gl_Color;
                    gl_Position = ftransform();
                }
                """;
        String fragment = """
                #version 110
                uniform sampler2D tex;
                void main() {
                    gl_FragData[0] = texture2D(tex, gl_TexCoord[0].st) * gl_Color;
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.attributes().stream().anyMatch(a -> a.name().equals("facet_Vertex")));
        assertTrue(result.attributes().stream().anyMatch(a -> a.name().equals("facet_Color")));
        assertTrue(result.uniforms().stream().anyMatch(u -> u.name().equals("facet_ModelViewProjectionMatrix")
                && u.size() == 64));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersNormalScaleWithTheNoRescaleDefault() {
        // Twilight Forest 3.15.1's standard_texcoord2.vert, verbatim: the vertex stage of the firefly /
        // aurora / spiral / pulsing / starburst / shield programs. It reads gl_NormalScale into a varying,
        // and until this lowering the leftover check refused the link ("built-in gl_NormalScale is not
        // lowered", measured in the Nostalgic Hardcore pack's session A log, item 643).
        String vertex = """
                #version 120

                varying vec3 position;
                varying vec3 worldPos;
                varying vec2 texCoord0;
                varying float scale;
                varying vec4 colorIn;

                void main() {
                    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                    position = (gl_ModelViewMatrix * gl_Vertex).xyz;

                    worldPos = gl_Vertex.xyz;
                    scale = gl_NormalScale;

                    texCoord0 = vec2(gl_MultiTexCoord0);

                    colorIn = gl_Color;
                }
                """;
        // The fragment half in the shape of firefly.frag: the varyings it declares and reads.
        String fragment = """
                #version 120
                uniform sampler2D zero;
                uniform float time;
                varying vec3 position;
                varying vec3 worldPos;
                varying vec2 texCoord0;
                void main() {
                    vec4 color = texture2D(zero, texCoord0);
                    gl_FragColor = vec4(color.xyz, color.a * sin(time + worldPos.x + position.y));
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.uniforms().stream().anyMatch(u -> u.name().equals("facet_NormalScale")
                && u.type().equals("float") && u.size() == 4));
        assertArrayEquals(new float[] {1.0f}, result.uniformDefaults().get("facet_NormalScale"));
        assertTrue(result.vertex().contains("facet_NormalScale"));
        assertFalse(result.vertex().contains("gl_NormalScale"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void reportsWhatItDoesNotLowerInsteadOfGuessing() {
        String fragment = """
                #version 120
                uniform sampler2D tex;
                void main() { gl_FragColor = texture2D(tex, gl_TexCoord[1].st); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertFalse(result.ok());
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("gl_TexCoord[0]"), result.failure());

        ModGlslTranslator.Result clash = ModGlslTranslator.translate(
                "uniform float k;\nvoid main() { gl_Position = vec4(k); }",
                "uniform vec2 k;\nvoid main() { gl_FragColor = vec4(k, 0.0, 1.0); }");
        assertFalse(clash.ok());
        assertTrue(clash.failure().contains("uniform k"), clash.failure());
    }

    @Test
    void lowersFormatlessFragmentStorageImagesWithoutRenamingImageBuiltins() {
        String fragment = "uniform image2D colorimg0;\nvoid main() { vec4 v = imageLoad(colorimg0, ivec2(0)); "
                + "imageStore(colorimg0, ivec2(0), v); gl_FragColor = v; }";
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertEquals(List.of(new ModGlslTranslator.ImageBinding("colorimg0", "image2D", 0)), result.images());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 0) uniform image2D colorimg0;"));
        assertTrue(result.fragment().contains("imageLoad(colorimg0"));
        assertTrue(result.fragment().contains("imageStore(colorimg0"));
    }

    @Test
    void lowersMultipleDrawBuffersToTheirOwnOutputs() {
        String fragment = """
                #version 120
                void main() {
                    gl_FragData[0] = vec4(1.0, 0.0, 0.0, 1.0);
                    gl_FragData[1] = vec4(0.0, 1.0, 0.0, 1.0);
                    gl_FragData[2] = vec4(0.0, 0.0, 1.0, 1.0);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertEquals(3, result.fragOutputCount());
        assertTrue(result.fragment().contains("layout(location = 0) out vec4 facet_FragColor;"));
        assertTrue(result.fragment().contains("layout(location = 1) out vec4 facet_FragData1;"));
        assertTrue(result.fragment().contains("layout(location = 2) out vec4 facet_FragData2;"));
        assertTrue(result.fragment().contains("facet_FragData1 = vec4(0.0, 1.0, 0.0, 1.0);"));
        assertFalse(result.fragment().contains("gl_FragData"), result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesDrawBuffersPastTheLoweredCeilingAndDynamicIndices() {
        ModGlslTranslator.Result past = ModGlslTranslator.translate(QUAD_VERTEX,
                "void main() { gl_FragData[8] = vec4(1.0); }");
        assertFalse(past.ok());
        assertTrue(past.failure().contains("gl_FragData[8]"), past.failure());

        ModGlslTranslator.Result dynamic = ModGlslTranslator.translate(QUAD_VERTEX,
                "uniform int i;\nvoid main() { gl_FragData[i] = vec4(1.0); }");
        assertFalse(dynamic.ok());
        assertTrue(dynamic.failure().contains("non-constant"), dynamic.failure());
    }

    @Test
    void lowersImagesOfEveryStageAndDimensionButRefusesArraysAndRectangles() {
        // An image in the vertex stage lowers like any other (INT-04: the
        // vertex-stage refusal broke guest programs reading a volume in the
        // vertex stage, ACL's uimage3D among them).
        ModGlslTranslator.Result vertexImage = ModGlslTranslator.translate(
                "uniform image2D vertexImage; void main(){gl_Position=vec4(0.0);}",
                "void main(){gl_FragColor=vec4(1.0);}");
        assertTrue(vertexImage.ok(), vertexImage.failure());
        assertEquals(List.of(new ModGlslTranslator.ImageBinding("vertexImage", "image2D", 0)),
                vertexImage.images());

        // The whole image type family lowers, not only the 2D trio.
        ModGlslTranslator.Result volume = ModGlslTranslator.translate(QUAD_VERTEX,
                "uniform uimage3D volume; void main(){gl_FragColor=vec4(1.0);}");
        assertTrue(volume.ok(), volume.failure());
        assertEquals(List.of(new ModGlslTranslator.ImageBinding("volume", "uimage3D", 0)), volume.images());

        // Arrays keep the refusal: a binding count is not derivable from one declaration.
        assertTrue(ModGlslTranslator.translate(QUAD_VERTEX,
                "uniform image2D images[2]; void main(){gl_FragColor=vec4(1.0);}").failure().contains("images"));

        // Rectangle images keep a refusal too, with their own reason: Vulkan
        // has no rectangle image for the descriptor to name.
        ModGlslTranslator.Result rect = ModGlslTranslator.translate(QUAD_VERTEX,
                "uniform image2DRect rect; void main(){gl_FragColor=vec4(1.0);}");
        assertFalse(rect.ok());
        assertTrue(rect.failure().contains("rect") && rect.failure().contains("no Vulkan counterpart"),
                rect.failure());
    }

    /** U+0000, the terminator Iris's {@code GlShader} appends ({@code glShaderSource(handle, src + '\0')}). */
    private static final String NUL = "\0";

    /**
     * The shape Iris's centerDepthSmooth program hands over (written for the test, not copied): one
     * {@code layout(location = 0) in vec3}, two samplers, two floats, its own {@code out float} - the four fields the
     * Demonica legs logged for the program that failed ({@code samplers=2 uniformBytes=16 vertex=own}).
     */
    private static final String DEPTH_QUAD_VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 a_Position;
            void main() { gl_Position = vec4(a_Position.xyz * 2.0 - 1.0, 1.0); }
            """;

    private static final String DEPTH_QUAD_FRAGMENT = """
            #version 330 core
            uniform sampler2D depth;
            uniform sampler2D altDepth;
            uniform float lastFrameTime;
            uniform float decay;
            out float fragDepth;
            void main() {
                fragDepth = mix(texture(depth, vec2(0.5)).r, texture(altDepth, vec2(0.5)).r,
                        1.0 - exp(-decay * lastFrameTime));
            }
            """;

    /**
     * Every source Iris hands over ends in U+0000 (item 371). The lowering appends its own entry point after the mod's
     * body, so a kept terminator sits mid-file and glslang stops with {@code '' : unexpected token} - the message this
     * program's stage produced in every leg since 5a (leg 18: {@code facet-mod-program:16}).
     */
    @Test
    void lowersAndCompilesStagesThatKeepIrisNulTerminator() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(DEPTH_QUAD_VERTEX + NUL,
                DEPTH_QUAD_FRAGMENT + NUL);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.Attribute("a_Position", "vec3", 0)), result.attributes());
        assertEquals(List.of(new ModGlslTranslator.SamplerBinding("depth", "sampler2D", 0),
                new ModGlslTranslator.SamplerBinding("altDepth", "sampler2D", 1)), result.samplers());
        // std140: two floats are the whole block, aligned up to 16 - the size the fixture logged for the program.
        assertEquals(16, result.uniformBlockSize());
        assertEquals(1, result.fragOutputCount());
        assertFalse(result.vertex().contains(NUL), "the vertex stage still carries its terminator");
        assertFalse(result.fragment().contains(NUL), "the fragment stage still carries its terminator");
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * A terminator is a terminator: one that would end up <em>inside</em> the text is not text, and it is refused with
     * the stage and the offset rather than spliced into the output for glslang to choke on.
     */
    @Test
    void refusesAnInteriorNulNamingTheStageAndTheOffset() {
        String fragment = "#version 120\nvoid facet_user_main() {}" + NUL + "void main() {}";
        int offset = fragment.indexOf('\0');
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("fragment stage"), result.failure());
        assertTrue(result.failure().contains("offset " + offset), result.failure());
        // Nothing was handed to shaderc, so no lowered stage comes back beside the failure.
        assertNull(result.vertex());
        assertNull(result.fragment());
    }

    @Test
    void lowersStandardGlsl450BuiltinsAndLegacyTextureProjCalls() {
        String vertex = """
                #version 120
                attribute vec3 position;
                varying vec4 v_proj;
                varying float v_id;
                void main() {
                    v_id = float(gl_VertexID + gl_InstanceID);
                    v_proj = vec4(position, 1.0);
                    gl_Position = vec4(position, 1.0);
                }
                """;
        String fragment = """
                #version 120
                uniform sampler2D u_tex;
                varying vec4 v_proj;
                varying float v_id;
                void main() {
                    vec4 sampleCol = texture2DProj(u_tex, v_proj);
                    gl_FragColor = gl_FrontFacing ? sampleCol : sampleCol * 0.5;
                    gl_FragDepth = clamp(v_id * 0.001, 0.0, 1.0);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertTrue(result.ok(), () -> "expected lowering to succeed, got: " + result.failure());
        assertTrue(result.vertex().contains("gl_VertexIndex"));
        assertTrue(result.vertex().contains("gl_InstanceIndex"));
        assertTrue(result.fragment().contains("textureProj("));
        assertTrue(result.fragment().contains("gl_FrontFacing"));
        assertTrue(result.fragment().contains("gl_FragDepth"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersLayoutQualifiedUniformsIntegerSamplersQualifiedVaryingsAndPointCoord() {
        String vertex = """
                #version 120
                attribute vec3 position;
                flat varying int v_kind;
                varying vec2 v_uv;
                void main() {
                    v_kind = gl_VertexID;
                    v_uv = position.xy;
                    gl_Position = vec4(position, 1.0);
                }
                """;
        String fragment = """
                #version 120
                layout(binding = 0) uniform sampler2D u_color;
                uniform isampler2D u_ids;
                uniform sampler1D u_lut;
                flat varying int v_kind;
                varying vec2 v_uv;
                void main() {
                    int id = texture2D(u_ids, v_uv).r + v_kind;
                    vec4 lut = texture1D(u_lut, gl_PointCoord.x);
                    vec4 col = texture2DGradARB(u_color, v_uv, vec2(0.01, 0.0), vec2(0.0, 0.01));
                    gl_FragColor = (id > 0 ? col : lut);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertTrue(result.ok(), () -> "expected lowering to succeed, got: " + result.failure());
        assertEquals(3, result.samplers().size());
        assertEquals("isampler2D", result.samplers().get(1).type());
        assertTrue(result.vertex().contains("flat out int v_kind;"), result.vertex());
        assertTrue(result.fragment().contains("flat in int v_kind;"), result.fragment());
        assertTrue(result.fragment().contains("gl_PointCoord"), result.fragment());
        assertTrue(result.fragment().contains("textureGrad("), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesAVaryingWhoseTypeDiffersAcrossStages() {
        // GL fails this link; the lowering compiles the stages separately, so without the check the fragment
        // stage would read a vec3 from a location the vertex stage wrote a vec2 into.
        String vertex = """
                #version 120
                attribute vec2 position;
                varying vec2 varyingData;
                void main() { varyingData = position; gl_Position = vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                varying vec3 varyingData;
                void main() { gl_FragColor = vec4(varyingData, 1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("varying varyingData"), result.failure());
    }

    @Test
    void refusesAVaryingWhoseArrayLengthDiffersAcrossStages() {
        String vertex = """
                #version 120
                attribute vec2 position;
                varying float weights[2];
                void main() { weights[0] = 1.0; weights[1] = 0.0; gl_Position = vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                varying float weights[3];
                void main() { gl_FragColor = vec4(weights[0]); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("varying weights"), result.failure());
    }

    @Test
    void refusesAVaryingWhoseInterpolationDiffersAcrossStages() {
        // An unqualified varying is smooth: flat against unqualified is a mismatch, not a match.
        String vertex = """
                #version 120
                attribute vec2 position;
                flat varying float shade;
                void main() { shade = position.x; gl_Position = vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                varying float shade;
                void main() { gl_FragColor = vec4(shade); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("varying shade"), result.failure());
        assertTrue(result.failure().contains("flat"), result.failure());
    }

    @Test
    void lowersAMatchingFlatVaryingPair() {
        String vertex = """
                #version 120
                attribute vec2 position;
                flat varying float shade;
                void main() { shade = position.x; gl_Position = vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                flat varying float shade;
                void main() { gl_FragColor = vec4(shade); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void carriesAUniformConstructorInitializerAsItsDefault() {
        // Before, the parentheses in the initializer made the declaration unparseable: the uniform never
        // reached the interface and every write to it was dropped without a word.
        String vertex = """
                #version 120
                uniform vec4 tint = vec4(0.25, 0.5, 0.75, 1.0);
                attribute vec2 position;
                void main() { gl_Position = tint * vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("tint", "vec4", 0, 0, 16)), result.uniforms());
        assertArrayEquals(new float[] {0.25f, 0.5f, 0.75f, 1.0f}, result.uniformDefaults().get("tint"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void carriesDoubleAndNonSquareInitializersAsDefaults() {
        // R-261: double-precision and non-square members price in std140
        // and evaluate their constant initializers like any other member -
        // a dmat3's single-scalar constructor is its diagonal, a mat2x3's
        // arguments fill column by column over its six components.
        String vertex = """
                #version 120
                uniform double gain = 0.5;
                uniform dvec3 anchor = dvec3(1.5, 2.5, 3.5);
                uniform mat2x3 basis = mat2x3(1.0, 2.0, 3.0, 4.0, 5.0, 6.0);
                uniform dmat3 frame = dmat3(2.0);
                attribute vec2 position;
                void main() {
                    dvec3 p = frame * anchor + dvec3(basis * vec2(1.0, 1.0));
                    gl_Position = vec4(position, 0.0, 1.0)
                            + vec4(vec3(p) * float(gain) * 0.0000001, 0.0);
                }
                """;
        String fragment = """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(
                new ModGlslTranslator.UniformMember("gain", "double", 0, 0, 8),
                new ModGlslTranslator.UniformMember("anchor", "dvec3", 0, 32, 24),
                new ModGlslTranslator.UniformMember("basis", "mat2x3", 0, 64, 32),
                new ModGlslTranslator.UniformMember("frame", "dmat3", 0, 96, 96)),
                result.uniforms());
        assertArrayEquals(new float[] {0.5f}, result.uniformDefaults().get("gain"));
        assertArrayEquals(new float[] {1.5f, 2.5f, 3.5f}, result.uniformDefaults().get("anchor"));
        assertArrayEquals(new float[] {1.0f, 2.0f, 3.0f, 4.0f, 5.0f, 6.0f},
                result.uniformDefaults().get("basis"));
        assertArrayEquals(new float[] {2.0f, 0.0f, 0.0f, 0.0f, 2.0f, 0.0f, 0.0f, 0.0f, 2.0f},
                result.uniformDefaults().get("frame"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void carriesScalarAndSiblingInitializers() {
        String vertex = """
                #version 120
                uniform float gain = 2.0;
                uniform vec4 a = vec4(1.0, 2.0, 3.0, 4.0), b;
                attribute vec2 position;
                void main() { gl_Position = (a + b) * gain * vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("gain", "float", 0, 0, 4),
                new ModGlslTranslator.UniformMember("a", "vec4", 0, 16, 16),
                new ModGlslTranslator.UniformMember("b", "vec4", 0, 32, 16)), result.uniforms());
        assertArrayEquals(new float[] {2.0f}, result.uniformDefaults().get("gain"));
        assertArrayEquals(new float[] {1.0f, 2.0f, 3.0f, 4.0f}, result.uniformDefaults().get("a"));
        assertNull(result.uniformDefaults().get("b"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
    }

    /**
     * Item 726 (Twilight Forest's aurora): an array constructor may omit its size -
     * {@code uniform float offset[5] = float[](...)} - and take the length from the declaration. The
     * lowering used to refuse it twice over (the constructor pattern had no empty brackets, and the array
     * branch demanded an explicit size), so the whole program failed to translate.
     */
    @Test
    void carriesAnUnsizedArrayConstructorInitializerAsItsDefault() {
        String vertex = """
                #version 120
                attribute vec2 position;
                varying vec2 uv;
                void main() { gl_Position = vec4(position, 0.0, 1.0); uv = position; }
                """;
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform float offset[5] = float[](0.0, 1.0, 2.0, 3.0, 4.0);
                uniform float weight[5] = float[](0.2270270270, 0.1945945946, 0.1216216216, 0.0540540541, 0.0162162162);
                void main() { gl_FragColor = vec4(weight[0] + offset[1]); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertArrayEquals(new float[] {0.0f, 1.0f, 2.0f, 3.0f, 4.0f}, result.uniformDefaults().get("offset"));
        assertArrayEquals(new float[] {0.2270270270f, 0.1945945946f, 0.1216216216f, 0.0540540541f, 0.0162162162f},
                result.uniformDefaults().get("weight"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesAnUnsizedArrayConstructorWhoseCountMissesTheDeclaredLength() {
        String fragment = """
                #version 120
                uniform float offset[5] = float[](0.0, 1.0, 2.0);
                void main() { gl_FragColor = vec4(offset[0]); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(
                "void main() { gl_Position = vec4(0.0); }", fragment);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("initializer this lowering does not evaluate"), result.failure());
    }

    /**
     * Item 726 (Twilight Forest's pulsing_yellow): GLSL 120 has no built-in {@code round}, so a 120 shader
     * may define its own. At {@code #version 450} that definition collides with glslang's built-in overload
     * (parameter precision mismatch) and shaderc refuses it; the lowering renames the definition and its
     * calls instead.
     */
    @Test
    void renamesAUserFunctionThatCollidesWithA450Builtin() {
        String vertex = """
                #version 120
                attribute vec2 position;
                void main() { gl_Position = vec4(position, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                float round(float n) {
                    float y = n + 0.5;
                    return y - mod(y, 1.0);
                }
                void main() { gl_FragColor = vec4(round(0.4)); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("float facet_r_round(float n)"), result.fragment());
        assertTrue(result.fragment().contains("facet_r_round(0.4)"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The 130+ form of item 726, measured on Albedo (q-facet-v041-0067): the direct route's
     * modern-dialect inputs are legacy programs the GLSM transformer upgraded to
     * {@code #version 330 core}, definitions included, and a colliding definition alone
     * already fails glslang at 450 - so the rename now applies at every version, but only to
     * the definition and to calls that can only mean it (after it, at its arity). A call
     * spelled before the definition keeps the built-in's name, as does a call at an arity
     * the source does not define.
     */
    @Test
    void renamesACollidingDefinitionAt130AndAboveButKeepsBuiltinCalls() {
        String fragment = """
                #version 330
                out vec4 color;
                float early(float x) { return round(x); }
                float round(float n) { return n + 1.0; }
                void main() { color = vec4(round(0.4) + early(0.4)); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(
                "#version 330\nvoid main() { gl_Position = vec4(0.0); }", fragment);
        assertTrue(result.ok(), () -> "unexpected failure: " + result.failure());
        String lowered = result.fragment();
        assertTrue(lowered.contains("float facet_r_round(float n)"), lowered);
        assertTrue(lowered.contains("vec4(facet_r_round(0.4) + early(0.4))"), lowered);
        assertTrue(lowered.contains("float early(float x) { return round(x); }"), lowered);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * Item 726 (Twilight Forest's starburst / shield): the fragment stage's {@code uniform vec3 position}
     * enters the instance-less common block, which is emitted into the vertex stage too, where
     * {@code position} is a varying - a redefinition glslang refuses. The member is renamed inside the
     * block (and in the declaring stage's references); the reported interface keeps the GL name.
     */
    @Test
    void renamesAUniformMemberThatCollidesWithAVaryingName() {
        String vertex = """
                #version 120
                varying vec3 position;
                void main() {
                    position = (gl_ModelViewMatrix * gl_Vertex).xyz;
                    gl_Position = gl_ModelViewProjectionMatrix * gl_Vertex;
                }
                """;
        String fragment = """
                #version 120
                uniform vec3 position;
                void main() { gl_FragColor = vec4(position * 0.5 + 0.5, 1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.uniforms().stream().anyMatch(m -> m.name().equals("position")),
                result.uniforms().toString());
        assertTrue(result.vertex().contains("vec3 facet_u_position;"), result.vertex());
        assertTrue(result.vertex().contains("out vec3 position;"), result.vertex());
        assertTrue(result.fragment().contains("facet_u_position * 0.5"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesAUniformVaryingCollisionShadowedInTheDeclaringStage() {
        String vertex = """
                #version 120
                varying vec3 position;
                void main() { position = gl_Vertex.xyz; gl_Position = gl_Vertex; }
                """;
        String fragment = """
                #version 120
                uniform vec3 position;
                float shade(float position) { return position; }
                void main() { gl_FragColor = vec4(shade(1.0)); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("shadowed"), result.failure());
    }

    @Test
    void refusesAUniformInitializerThatIsNotAConstant() {
        String vertex = """
                #version 120
                uniform float t = computeT();
                attribute vec2 position;
                void main() { gl_Position = vec4(position * t, 0.0, 1.0); }
                """;
        String fragment = """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("initializer this lowering does not evaluate"), result.failure());
    }

    /**
     * A mod's real shaders, when a directory of them is named by {@code FACET_MOD_SHADER_DIR}: every {@code *.frag}
     * paired with the directory's single {@code *.vert} (the shape GTCEu's {@code Shaders} uses) must lower and
     * compile, or name what it does not lower. Skipped without the variable - the sources are the mod's, not ours.
     */
    @Test
    void lowersAModsOwnShadersWhenTheyAreProvided() throws java.io.IOException {
        String dir = System.getenv("FACET_MOD_SHADER_DIR");
        org.junit.jupiter.api.Assumptions.assumeTrue(dir != null && !dir.isBlank(), "FACET_MOD_SHADER_DIR not set");
        java.nio.file.Path root = java.nio.file.Path.of(dir);
        java.util.List<java.nio.file.Path> vertices;
        java.util.List<java.nio.file.Path> fragments;
        try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(root)) {
            java.util.List<java.nio.file.Path> all = files.sorted().toList();
            vertices = all.stream().filter(f -> f.toString().endsWith(".vert")).toList();
            fragments = all.stream().filter(f -> f.toString().endsWith(".frag")).toList();
        }
        assertEquals(1, vertices.size(), "one vertex stage expected in " + root);
        String vertex = java.nio.file.Files.readString(vertices.get(0));
        StringBuilder report = new StringBuilder();
        int lowered = 0;
        for (java.nio.file.Path fragmentPath : fragments) {
            String fragmentSource = java.nio.file.Files.readString(fragmentPath);
            ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragmentSource);
            if (!result.ok() && result.failure().contains("has no vertex output")) {
                // A fragment-only program: it reads fixed-function varyings the directory's vertex stage never writes.
                result = ModGlslTranslator.translate(null, fragmentSource);
            }
            if (!result.ok()) {
                report.append(fragmentPath.getFileName()).append(": not lowered: ").append(result.failure())
                        .append('\n');
                continue;
            }
            assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
            lowered++;
            report.append(fragmentPath.getFileName()).append(": lowered, samplers=").append(result.samplers().size())
                    .append(" uniformBytes=").append(result.uniformBlockSize()).append('\n');
        }
        System.out.println("[ModGlslTranslatorTest] " + lowered + "/" + fragments.size() + " lowered\n" + report);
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

    @Test
    void anOldStyleLayoutLocationIsHonouredNotRenumbered() {
        // The modern in/out spelling has always captured layout(location = N); the attribute/varying spelling
        // read the layout and dropped it, so an explicitly laid out attribute was renumbered by declaration
        // order and the vertex data landed in the wrong input.
        String vertex = """
                #version 120
                layout(location = 2) attribute vec3 a_first;
                attribute vec2 a_second;
                void main(void) {
                    gl_Position = vec4(a_first, 1.0) + vec4(a_second, 0.0, 1.0);
                }
                """;
        String fragment = """
                #version 120
                void main() {
                    gl_FragColor = vec4(1.0);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(
                new ModGlslTranslator.Attribute("a_first", "vec3", 2),
                new ModGlslTranslator.Attribute("a_second", "vec2", 0)), result.attributes());
    }

    @Test
    void aBlockMarkerInsideALineCommentEatsNothing() {
        // The comment stripper used to run its block pattern over the whole text first, so a /* mentioned
        // in a line comment paired with the next real */ below and ate the live code in between; the line
        // pattern then ate what the block pass had joined onto the comment's own line. Both uniforms here
        // were lost, and the body's uses of them failed compilation as undeclared identifiers.
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2D first;
                // note: the /* marker below opens the kernel table
                uniform float eaten;
                /* kernel */ uniform float kept;
                void main() {
                    gl_FragColor = texture2D(first, uv) * (eaten + kept);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.uniforms().stream().anyMatch(u -> u.name().equals("eaten")), result.uniforms().toString());
        assertTrue(result.uniforms().stream().anyMatch(u -> u.name().equals("kept")), result.uniforms().toString());
    }

    @Test
    void aDeclarationInsideADefineBodyIsNotAnInterfaceMember() {
        // A #define body is macro text: extracting its declaration shape filed the stamped-out name - and,
        // for a parameterised macro, the parameter itself - as real uniform block members, and left the
        // define gutted. Preprocessor lines are not code and are left exactly as they are.
        String fragment = """
                #version 120
                #define SHARED uniform vec4 phantom;
                #define MKU(n) uniform vec4 n;
                varying vec2 uv;
                uniform sampler2D first;
                void main() {
                    gl_FragColor = texture2D(first, uv);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.uniforms().stream().noneMatch(u -> u.name().equals("phantom")), result.uniforms().toString());
        assertTrue(result.uniforms().stream().noneMatch(u -> u.name().equals("n")), result.uniforms().toString());
        assertTrue(result.fragment().contains("#define SHARED uniform vec4 phantom;"), result.fragment());
        assertTrue(result.fragment().contains("#define MKU(n) uniform vec4 n;"), result.fragment());
    }

    @Test
    void lowersProjectiveFetchesFor1DAnd3D() {
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform sampler1D lut;
                uniform sampler3D vol;
                void main() {
                    gl_FragColor = texture1DProj(lut, vec4(uv, 0.0, 1.0)) + texture3DProj(vol, vec4(uv, 0.0, 1.0));
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.fragment().contains("textureProj("), result.fragment());
        assertFalse(result.fragment().contains("texture1DProj"), result.fragment());
        assertFalse(result.fragment().contains("texture3DProj"), result.fragment());
    }

    @Test
    void aShadowSamplerDeclarationIsCarriedNotRefused() {
        // A shadow sampler type is a sampler like any other to this lowering: it is extracted, given a
        // binding and emitted with its type intact (the measured packs declare sampler2DShadow for
        // shadowtex0/shadowtex1). Whether the texture a binding resolves to has a comparing sampler is a
        // property of that texture, checked by the prepare path - not a translation refusal.
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2DShadow smap;
                uniform sampler2D first;
                void main() {
                    gl_FragColor = texture2D(first, uv);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.samplers().stream().anyMatch(
                s -> s.name().equals("smap") && s.type().equals("sampler2DShadow")), result.samplers().toString());
        assertTrue(result.fragment().contains("uniform sampler2DShadow smap;"), result.fragment());
    }

    @Test
    void lowersLegacyShadowCallsToWrappedComparisonFetches() {
        // The measured packs' consumption shapes: Complementary reads the comparison through .x and .z
        // (shadowSampling.glsl, volumetricLight), BSL's texture2DShadow helper returns shadow2D(...).x,
        // and Complementary's gbuffers_basic assigns the whole vec4 as a colour. The wrap restores the
        // legacy (d, d, d, 1) answer around the modern fetch, so all three survive; a name-only rewrite
        // would leave a scalar where the .z swizzle and the vec4 assignment need four components.
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2DShadow smap;
                void main() {
                    float d = shadow2D(smap, vec3(uv, 0.5)).x;
                    vec4 whole = shadow2D(smap, vec3(0.5));
                    gl_FragColor = whole * d + vec4(shadow2DProj(smap, vec4(uv, 0.5, 1.0)).z);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.fragment().contains("vec4(vec3(texture(smap, vec3(uv, 0.5))), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains("vec4(vec3(texture(smap, vec3(0.5))), 1.0);"),
                result.fragment());
        assertTrue(result.fragment().contains("vec4(vec3(textureProj(smap, vec4(uv, 0.5, 1.0))), 1.0).z"),
                result.fragment());
        assertFalse(result.fragment().contains("shadow2D"), result.fragment());
    }

    @Test
    void lowersThe1DShadowCallWithItsCoordinateCarriedOver() {
        // GLSL 1.20's shadow1D takes a vec3 (the coordinate in .x, the reference value in .z, the middle
        // component ignored), and the modern fetch on a sampler1DShadow takes the same vec3 with the
        // same ignored middle component, so the coordinate carries over at its old width.
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform sampler1DShadow smap;
                void main() {
                    gl_FragColor = shadow1D(smap, vec3(uv.x, 0.0, 0.5));
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.fragment().contains(
                "vec4(vec3(texture(smap, vec3(uv.x, 0.0, 0.5))), 1.0)"),
                result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void aShadowCallThisLoweringCannotParseIsNamedNotPassedThrough() {
        // The wrap has to span the whole call, so a call whose arguments do not split into the sampler,
        // coordinate and optional bias it takes is refused by name - not left in the text to die at
        // shader compilation as an unknown function, which was the pre-hunt-8 behaviour for the family.
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2DShadow smap;
                void main() {
                    gl_FragColor = shadow2D(smap);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertFalse(result.ok());
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("shadow2D"), result.failure());
    }

    @Test
    void lowersTheRemainingLegacyTextureForms() {
        // The rest of the legacy table: GLSL 1.20's projective-Lod fetches for 1D and 3D (the 2D
        // form was already lowered) and ARB_shader_texture_lod's explicit-gradient fetches beyond
        // the 2D and cube forms. Each is a name-only rewrite - the modern call takes the same
        // sampler, coordinate and lod/derivative arguments at the same widths - so a pack using
        // one must not reach shaderc still spelling the legacy name.
        String fragment = """
                #version 120
                #extension GL_ARB_shader_texture_lod : enable
                varying vec2 uv;
                uniform sampler1D lut;
                uniform sampler2D first;
                uniform sampler3D vol;
                uniform sampler2DRect rect;
                void main() {
                    vec4 c = texture1DProjLod(lut, vec4(uv, 0.0, 1.0), 1.0);
                    c += texture3DProjLod(vol, vec4(uv, 0.0, 1.0), 1.0);
                    c += texture1DGradARB(lut, uv.x, 0.01, 0.02);
                    c += texture1DProjGradARB(lut, vec4(uv, 0.0, 1.0), 0.01, 0.02);
                    c += texture2DProjGradARB(first, vec4(uv, 0.0, 1.0), vec2(0.01), vec2(0.02));
                    c += texture3DGradARB(vol, vec3(uv, 0.5), vec3(0.01), vec3(0.02));
                    c += texture3DProjGradARB(vol, vec4(uv, 0.0, 1.0), vec3(0.01), vec3(0.02));
                    c += texture2DRectGradARB(rect, uv * 64.0, vec2(0.01), vec2(0.02));
                    c += texture2DRectProjGradARB(rect, vec4(uv * 64.0, 0.0, 1.0), vec2(0.01), vec2(0.02));
                    gl_FragColor = c;
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.fragment().contains("textureProjLod(lut, vec4(uv, 0.0, 1.0), 1.0)"),
                result.fragment());
        assertTrue(result.fragment().contains("textureProjLod(vol, vec4(uv, 0.0, 1.0), 1.0)"),
                result.fragment());
        assertTrue(result.fragment().contains("textureGrad(lut, uv.x, 0.01, 0.02)"), result.fragment());
        assertTrue(result.fragment().contains("textureProjGrad(lut, vec4(uv, 0.0, 1.0), 0.01, 0.02)"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "textureProjGrad(first, vec4(uv, 0.0, 1.0), vec2(0.01), vec2(0.02))"), result.fragment());
        assertTrue(result.fragment().contains("textureGrad(vol, vec3(uv, 0.5), vec3(0.01), vec3(0.02))"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "textureProjGrad(vol, vec4(uv, 0.0, 1.0), vec3(0.01), vec3(0.02))"), result.fragment());
        assertTrue(result.fragment().contains("textureGrad(rect, uv * 64.0, vec2(0.01), vec2(0.02))"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "textureProjGrad(rect, vec4(uv * 64.0, 0.0, 1.0), vec2(0.01), vec2(0.02))"),
                result.fragment());
        assertFalse(result.fragment().contains("GradARB"), result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersTheRemainingLegacyShadowForms() {
        // The shadow half of the same table: GLSL 1.20's Lod and ProjLod shadow fetches, the
        // rectangle shadow fetches, and ARB_shader_texture_lod's explicit-gradient shadow
        // fetches. Like shadow2D they answer with the legacy vec4, so each wraps the modern
        // comparison fetch; the coordinate and the lod/derivative arguments carry over at the
        // widths the modern signatures take (a vec3 for the 1D forms, whose middle component
        // the modern fetch likewise ignores).
        String fragment = """
                #version 120
                #extension GL_ARB_shader_texture_lod : enable
                varying vec2 uv;
                uniform sampler1DShadow smap1;
                uniform sampler2DShadow smap2;
                uniform sampler2DRectShadow smapRect;
                void main() {
                    float d = shadow1DLod(smap1, vec3(uv.x, 0.0, 0.5), 1.0).x;
                    d += shadow2DLod(smap2, vec3(uv, 0.5), 1.0).x;
                    d += shadow1DProjLod(smap1, vec4(uv, 0.5, 1.0), 1.0).x;
                    d += shadow2DProjLod(smap2, vec4(uv, 0.5, 1.0), 1.0).x;
                    d += shadow2DRect(smapRect, vec3(uv * 64.0, 0.5)).x;
                    d += shadow2DRectProj(smapRect, vec4(uv * 64.0, 0.5, 1.0)).x;
                    d += shadow1DGradARB(smap1, vec3(uv.x, 0.0, 0.5), 0.01, 0.02).x;
                    d += shadow1DProjGradARB(smap1, vec4(uv, 0.5, 1.0), 0.01, 0.02).x;
                    d += shadow2DGradARB(smap2, vec3(uv, 0.5), vec2(0.01), vec2(0.02)).x;
                    d += shadow2DProjGradARB(smap2, vec4(uv, 0.5, 1.0), vec2(0.01), vec2(0.02)).x;
                    d += shadow2DRectGradARB(smapRect, vec3(uv * 64.0, 0.5), vec2(0.01), vec2(0.02)).x;
                    d += shadow2DRectProjGradARB(smapRect, vec4(uv * 64.0, 0.5, 1.0), vec2(0.01), vec2(0.02)).x;
                    gl_FragColor = vec4(d);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertTrue(result.ok(), result.failure());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureLod(smap1, vec3(uv.x, 0.0, 0.5), 1.0)), 1.0).x"), result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureLod(smap2, vec3(uv, 0.5), 1.0)), 1.0).x"), result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProjLod(smap1, vec4(uv, 0.5, 1.0), 1.0)), 1.0).x"), result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProjLod(smap2, vec4(uv, 0.5, 1.0), 1.0)), 1.0).x"), result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(texture(smapRect, vec3(uv * 64.0, 0.5))), 1.0).x"), result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProj(smapRect, vec4(uv * 64.0, 0.5, 1.0))), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureGrad(smap1, vec3(uv.x, 0.0, 0.5), 0.01, 0.02)), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProjGrad(smap1, vec4(uv, 0.5, 1.0), 0.01, 0.02)), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureGrad(smap2, vec3(uv, 0.5), vec2(0.01), vec2(0.02))), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProjGrad(smap2, vec4(uv, 0.5, 1.0), vec2(0.01), vec2(0.02))), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureGrad(smapRect, vec3(uv * 64.0, 0.5), vec2(0.01), vec2(0.02))), 1.0).x"),
                result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProjGrad(smapRect, vec4(uv * 64.0, 0.5, 1.0), vec2(0.01), vec2(0.02))), 1.0).x"),
                result.fragment());
        assertFalse(result.fragment().contains("shadow1D"), result.fragment());
        assertFalse(result.fragment().contains("shadow2D"), result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void aShadowFormWithTheWrongArgumentCountIsNamedNotPassedThrough() {
        // Each legacy shadow form takes a fixed argument count - a Lod form its lod, a GradARB
        // form its two derivatives, a rectangle form no bias at all (rectangle textures have no
        // mipmaps for a bias to bias). A call at the wrong count is not a shape this lowering
        // can carry over, so it is refused by name like the plain forms already were.
        String lodFragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2DShadow smap;
                void main() {
                    gl_FragColor = shadow2DLod(smap, vec3(uv, 0.5));
                }
                """;
        ModGlslTranslator.Result lod = ModGlslTranslator.translate(QUAD_VERTEX, lodFragment);
        assertFalse(lod.ok());
        assertNotNull(lod.failure());
        assertTrue(lod.failure().contains("shadow2DLod"), lod.failure());

        String rectFragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2DRectShadow smap;
                void main() {
                    gl_FragColor = shadow2DRect(smap, vec3(uv, 0.5), 0.25);
                }
                """;
        ModGlslTranslator.Result rect = ModGlslTranslator.translate(QUAD_VERTEX, rectFragment);
        assertFalse(rect.ok());
        assertNotNull(rect.failure());
        assertTrue(rect.failure().contains("shadow2DRect"), rect.failure());

        String gradFragment = """
                #version 120
                varying vec2 uv;
                uniform sampler2DShadow smap;
                void main() {
                    gl_FragColor = shadow2DGradARB(smap, vec3(uv, 0.5), vec2(0.01));
                }
                """;
        ModGlslTranslator.Result grad = ModGlslTranslator.translate(QUAD_VERTEX, gradFragment);
        assertFalse(grad.ok());
        assertNotNull(grad.failure());
        assertTrue(grad.failure().contains("shadow2DGradARB"), grad.failure());
    }

    @Test
    void aDuplicateAttributeOfTheSameTypeFoldsIntoOne() {
        // Part B of the a_PosId disposition, pinned without its preprocessor mask: two declarations of
        // one attribute name in plain body text - no conditionals anywhere - both reached the attribute
        // list, so the lowered header carried the name twice, at two locations, and shaderc refused the
        // stage with a redefinition error. The same-type duplicate now folds into the first declaration:
        // one attribute, and the folded copy consumes no location, so the next attribute moves up.
        String vertex = """
                #version 120
                attribute vec3 a_dup;
                attribute vec3 a_dup;
                attribute vec2 a_next;
                void main(void) {
                    gl_Position = vec4(a_dup, 1.0) + vec4(a_next, 0.0, 1.0);
                }
                """;
        String fragment = """
                #version 120
                void main() {
                    gl_FragColor = vec4(1.0);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(
                new ModGlslTranslator.Attribute("a_dup", "vec3", 0),
                new ModGlslTranslator.Attribute("a_next", "vec2", 1)), result.attributes());
    }

    @Test
    void aDuplicateAttributeOfAnotherTypeIsRefusedByName() {
        // The other half of the same disposition: a same-name duplicate whose type differs is not a fold
        // candidate - which of the two declarations the vertex data means is undecidable here - so
        // translation refuses it by name, in the uniform collision's phrasing, instead of emitting both
        // declarations for shaderc to reject as a redefinition.
        String vertex = """
                #version 330 core
                in uvec4 a_dup;
                in vec3 a_dup;
                void main() {
                    gl_Position = vec4(0.0);
                }
                """;
        String fragment = """
                #version 330 core
                out vec4 outColor;
                void main() {
                    outColor = vec4(1.0);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertFalse(result.ok());
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("attribute a_dup is declared as uvec4 and vec3"), result.failure());
    }

    /**
     * The shape Complementary's shared uniforms take (written for the test in that shape, not copied from the
     * pack): one name spelled as two sampler types in exclusive branches. The pack's own defines select the
     * branch - the composite stage defines COMPOSITE1 - so extraction follows the selection instead of merging
     * both spellings into a collision. The rejected spelling's text stays in the body inside its conditional:
     * the body is emitted unrewritten, and shaderc's preprocessor drops it there.
     */
    private static final String SHADOWTEX_COMPOSITE = """
            #version 120
            #define SHADOW_QUALITY 2
            #define COMPOSITE1
            uniform sampler2D colortex0;
            #if SHADOW_QUALITY > -1 || defined LIGHTSHAFTS_ACTIVE || defined FF_BLOCKLIGHT
            #ifdef COMPOSITE1
            uniform sampler2D shadowtex0;
            #else
            uniform sampler2DShadow shadowtex0;
            #endif
            #endif
            void main() { gl_FragColor = vec4(1.0); }
            """;

    private static final String SHADOWTEX_NO_COMPOSITE = """
            #version 120
            #define SHADOW_QUALITY 2
            uniform sampler2D colortex0;
            #if SHADOW_QUALITY > -1 || defined LIGHTSHAFTS_ACTIVE || defined FF_BLOCKLIGHT
            #ifdef COMPOSITE1
            uniform sampler2D shadowtex0;
            #else
            uniform sampler2DShadow shadowtex0;
            #endif
            #endif
            void main() { gl_FragColor = vec4(1.0); }
            """;

    @Test
    void exclusiveBranchesSelectTheDefinedSpelling() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, SHADOWTEX_COMPOSITE);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.SamplerBinding("colortex0", "sampler2D", 0),
                new ModGlslTranslator.SamplerBinding("shadowtex0", "sampler2D", 1)), result.samplers());
        // The rejected spelling was not extracted, so its text is still in the body under its conditional.
        assertTrue(result.fragment().contains("uniform sampler2DShadow shadowtex0;"));
        assertTrue(result.fragment().contains("#ifdef COMPOSITE1"));
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void exclusiveBranchesSelectTheShadowSpellingWhenTheStageDefineIsAbsent() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, SHADOWTEX_NO_COMPOSITE);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.SamplerBinding("colortex0", "sampler2D", 0),
                new ModGlslTranslator.SamplerBinding("shadowtex0", "sampler2DShadow", 1)), result.samplers());
        assertTrue(result.fragment().contains("uniform sampler2D shadowtex0;"));
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * A condition the source's own defines cannot decide - GL_ES may be predefined by the compiler itself -
     * keeps the extract-everything behaviour: both spellings reach the interface and the collision refuses,
     * exactly as before extraction learned to follow conditionals.
     */
    @Test
    void anUndecidableConditionKeepsTheCollisionRefusal() {
        String fragment = """
                #version 120
                #ifdef GL_ES
                uniform float mode;
                #else
                uniform int mode;
                #endif
                void main() { gl_FragColor = vec4(1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertFalse(result.ok());
        assertEquals("uniform mode is declared as float and int", result.failure());
    }

    @Test
    void anUndecidableConditionStillMergesMatchingSpellings() {
        String fragment = """
                #version 120
                #ifdef GL_ES
                uniform float mode;
                #else
                uniform float mode;
                #endif
                void main() { gl_FragColor = vec4(mode); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("mode", "float", 0, 0, 4)), result.uniforms());
    }

    @Test
    void decidableIfExpressionsSelectByValue() {
        String fragment = """
                #version 120
                #define QUALITY 2
                #if QUALITY > 1
                uniform float gain;
                #else
                uniform int gain;
                #endif
                #if QUALITY < 1
                uniform int bias;
                #else
                uniform float bias;
                #endif
                void main() { gl_FragColor = vec4(gain + bias); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("gain", "float", 0, 0, 4),
                new ModGlslTranslator.UniformMember("bias", "float", 0, 4, 4)), result.uniforms());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void anElifChainSelectsTheMatchingArm() {
        String fragment = """
                #version 120
                #define TIER 2
                #if TIER == 1
                uniform int level;
                #elif TIER == 2
                uniform float level;
                #else
                uniform vec2 level;
                #endif
                void main() { gl_FragColor = vec4(level); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("level", "float", 0, 0, 4)), result.uniforms());
    }

    @Test
    void anUndefBetweenDefineAndBranchAppliesInSourceOrder() {
        String fragment = """
                #version 120
                #define FLAG
                #undef FLAG
                #ifdef FLAG
                uniform int value;
                #else
                uniform float value;
                #endif
                void main() { gl_FragColor = vec4(value); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("value", "float", 0, 0, 4)), result.uniforms());
    }

    @Test
    void aRejectedOuterBranchSilencesAnUndecidableInnerOne() {
        String fragment = """
                #version 120
                #if 0
                #ifdef GL_ES
                uniform int deep;
                #else
                uniform float deep;
                #endif
                #endif
                uniform float deep;
                void main() { gl_FragColor = vec4(deep); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("deep", "float", 0, 0, 4)), result.uniforms());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void anAttributeInTheRejectedBranchIsNotInTheInterface() {
        String vertex = """
                #version 120
                #ifdef USE_VEC3_POS
                attribute vec3 position;
                #else
                attribute vec2 position;
                #endif
                varying vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    uv = position;
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, COMBINE_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.Attribute("position", "vec2", 0)), result.attributes());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
    }

    @Test
    void aModernInputInTheRejectedBranchIsNotInTheInterface() {
        String vertex = """
                #version 330 core
                layout(location = 0) in vec2 a_Pos;
                #ifdef WIDE
                in vec3 a_Extra;
                #else
                in vec2 a_Extra;
                #endif
                out vec2 v_Uv;
                void main() {
                    v_Uv = a_Pos + a_Extra;
                    gl_Position = vec4(a_Pos, 0.0, 1.0);
                }
                """;
        String fragment = """
                #version 330 core
                in vec2 v_Uv;
                out vec4 o_Color;
                void main() { o_Color = vec4(v_Uv, 0.0, 1.0); }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.Attribute("a_Pos", "vec2", 0),
                new ModGlslTranslator.Attribute("a_Extra", "vec2", 1)), result.attributes());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);    }

    /**
     * BSL's composite tail in miniature: the light-shafts value divided down and raised to a fractional
     * power through a vector exponent - the call wedge-16 measured coming out as NaN on RADV, at a base
     * of exactly 0 that the shader's own falloff clamp produced.
     */
    private static final String SHAFTS_FRAGMENT = """
            #version 120
            varying vec2 uv;
            uniform sampler2D tex;
            uniform float falloff;
            void main() {
                vec3 vl = texture2D(tex, uv).rgb * falloff;
                vl = pow(vl / 32.0, vec3(0.25));
                gl_FragColor = vec4(vl, 1.0);
            }
            """;

    private static ModGlslTranslator.Result translateWithPowGuard(boolean on, String vertex, String fragment) {
        System.setProperty("facet.vulkan.fractionalPowGuard", Boolean.toString(on));
        try {
            return ModGlslTranslator.translate(vertex, fragment);
        } finally {
            System.clearProperty("facet.vulkan.fractionalPowGuard");
        }
    }

    private static ModGlslTranslator.Result translateWithPowGuardUnset(String vertex, String fragment) {
        System.clearProperty("facet.vulkan.fractionalPowGuard");
        try {
            return ModGlslTranslator.translate(vertex, fragment);
        } finally {
            System.clearProperty("facet.vulkan.fractionalPowGuard");
        }
    }

    @Test
    void fractionalPowGuardIsOnByDefault() {
        // The default flipped after the item-684 verification leg measured the cone NaN gone with
        // the guard on (and reproduced with it off) on the shipped jar: with the property unset the
        // shafts call is guarded.
        ModGlslTranslator.Result result = translateWithPowGuardUnset(QUAD_VERTEX, SHAFTS_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("facet_pow_guard_quarter(vl / 32.0, vec3(0.25))"),
                () -> "the default lowering must route the 0.25 call through the quarter fastSqrt guard:\n"
                        + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardExplicitOffKeepsThePreGuardLowering() {
        // The byte-equivalence pin that survives the default flip: an explicit off returns the
        // lowering byte-for-byte what it was before the guard existed.
        ModGlslTranslator.Result result = translateWithPowGuard(false, QUAD_VERTEX, SHAFTS_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("pow(vl / 32.0, vec3(0.25))"),
                () -> "the unguarded lowering must keep the call as written:\n" + result.fragment());
        assertFalse(result.fragment().contains("facet_pow_guard"));
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardRewritesTheShaftsCall() {
        ModGlslTranslator.Result off = translateWithPowGuard(false, QUAD_VERTEX, SHAFTS_FRAGMENT);
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, SHAFTS_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("facet_pow_guard_quarter(vl / 32.0, vec3(0.25))"),
                () -> "the shafts call must be routed through the quarter fastSqrt guard:\n" + result.fragment());
        assertTrue(result.fragment().contains("float facet_pow_guard(float facet_base, float facet_exp)"),
                () -> "the overload set must be injected into the stage that gained a rewrite:\n"
                        + result.fragment());
        // The vertex stage has no pow call: it stays byte-for-byte the unguarded lowering.
        assertEquals(off.vertex(), result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
        // The switch is read per translation, not latched: off again is the unguarded text again.
        ModGlslTranslator.Result offAgain = translateWithPowGuard(false, QUAD_VERTEX, SHAFTS_FRAGMENT);
        assertEquals(off.fragment(), offAgain.fragment());
    }

    @Test
    void fractionalPowGuardRewritesScalarAndComponentExponents() {
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform vec3 tint;
                void main() {
                    float a = pow(uv.x, 0.25);
                    vec3 b = pow(tint, vec3(0.25, 0.5, 2.2));
                    vec2 c = pow(uv, 0.5);
                    gl_FragColor = vec4(b + vec3(a) + vec3(c, 1.0), 1.0);
                }
                """;
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("facet_pow_guard_quarter(uv.x, 0.25)"),
                () -> "scalar base and 0.25 exponent:\n" + result.fragment());
        assertTrue(result.fragment().contains("facet_pow_guard(tint, vec3(0.25, 0.5, 2.2))"),
                () -> "vector exponent with non-uniform fractional components:\n" + result.fragment());
        assertTrue(result.fragment().contains("facet_pow_guard_half(uv, 0.5)"),
                () -> "vector base with a 0.5 scalar exponent:\n" + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardLeavesOtherExponentsAlone() {
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform float gain;
                uniform vec3 tint;
                void main() {
                    float a = pow(uv.x, 2.0);
                    float b = pow(uv.x, gain);
                    float c = pow(uv.x, -0.5);
                    float d = pow(uv.x, 1.0 / 2.2);
                    vec3 e = pow(tint, vec3(2.0));
                    gl_FragColor = vec4(e + vec3(a + b + c + d), 1.0);
                }
                """;
        ModGlslTranslator.Result off = translateWithPowGuard(false, QUAD_VERTEX, fragment);
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertFalse(result.fragment().contains("facet_pow_guard"),
                () -> "no exponent here is a positive fractional constant:\n" + result.fragment());
        assertEquals(off.fragment(), result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardRewritesNestedCallsAndMacroBodies() {
        String fragment = """
                #version 120
                varying vec2 uv;
                #define SHAFT(x) pow(x, 0.25)
                void main() {
                    float a = pow(pow(uv.x, 0.5), 0.25);
                    float b = SHAFT(uv.y);
                    gl_FragColor = vec4(vec3(a + b), 1.0);
                }
                """;
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("facet_pow_guard_quarter(facet_pow_guard_half(uv.x, 0.5), 0.25)"),
                () -> "the inner call is guarded inside the outer one:\n" + result.fragment());
        assertTrue(result.fragment().contains("#define SHAFT(x) facet_pow_guard_quarter(x, 0.25)"),
                () -> "a call in a macro body is guarded in place, so expansions inherit it:\n"
                        + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardIgnoresCommentText() {
        String fragment = """
                #version 120
                varying vec2 uv;
                /* pow(broken, 0.25 - the parenthesis never closes in here */
                // pow(also, 0.25) is a comment too
                void main() {
                    float a = pow(uv.x, 2.0);
                    gl_FragColor = vec4(vec3(a), 1.0);
                }
                """;
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertFalse(result.fragment().contains("facet_pow_guard"),
                () -> "comment text is not a call, and must not corrupt the parse of the real one:\n"
                        + result.fragment());
        assertTrue(result.fragment().contains("pow(uv.x, 2.0)"),
                () -> "the real call after the comments is carried through untouched:\n"
                        + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardRewritesTheVertexStageToo() {
        String vertex = """
                #version 120
                attribute vec2 position;
                varying vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    uv = vec2(pow(position.x * 0.5 + 0.5, 0.5), position.y);
                }
                """;
        String fragment = """
                #version 120
                varying vec2 uv;
                void main() { gl_FragColor = vec4(uv, 0.0, 1.0); }
                """;
        ModGlslTranslator.Result result = translateWithPowGuard(true, vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("facet_pow_guard_half(position.x * 0.5 + 0.5, 0.5)"),
                () -> "the vertex stage is guarded by the same rule:\n" + result.vertex());
        assertFalse(result.fragment().contains("facet_pow_guard"));
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void fractionalPowGuardPassesThroughACallItCannotParse() {
        String fragment = """
                #version 120
                varying vec2 uv;
                void main() { gl_FragColor = vec4(pow(uv.x)); }
                """;
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, fragment);
        // Not compiled here: shaderc refuses the source's own one-argument pow, as it did before the
        // guard existed. The pass's contract is only that it does not refuse or rewrite what it
        // cannot prove.
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("pow(uv.x)"),
                () -> "a one-argument call is passed through verbatim:\n" + result.fragment());
        assertFalse(result.fragment().contains("facet_pow_guard"));
    }

    @Test
    void fractionalPowGuardUsesFastSqrtForHalfAndQuarterExponents() {
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform vec3 tint;
                void main() {
                    float a = pow(uv.x, 0.5);
                    vec3 b = pow(tint, vec3(0.25));
                    float c = pow(uv.y, 0.33);
                    gl_FragColor = vec4(b + vec3(a + c), 1.0);
                }
                """;
        ModGlslTranslator.Result result = translateWithPowGuard(true, QUAD_VERTEX, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("facet_pow_guard_half(uv.x, 0.5)"),
                () -> "0.5 exponent must route to fastSqrt half helper:\n" + result.fragment());
        assertTrue(result.fragment().contains("facet_pow_guard_quarter(tint, vec3(0.25))"),
                () -> "0.25 exponent must route to fastSqrt quarter helper:\n" + result.fragment());
        assertTrue(result.fragment().contains("facet_pow_guard(uv.y, 0.33)"),
                () -> "non-0.5/0.25 fractional exponent must keep general guard:\n" + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * BSL's composite SampleShadow: a GLSL 1.20 heritage pack declares {@code sampler2DShadow} and
     * reads {@code texture(shadowtex0, pos.xyz).z} - the 1.20 fetch answered vec4(c, c, c, 1), the
     * modern fetch returns the scalar c, so the swizzle is out of range unless the lowering wraps
     * the fetch the way it wraps shadow2D. A bare fetch (no swizzle) must keep the scalar form.
     */
    @Test
    void wrapsASwizzledModernFetchOnAShadowSampler() {
        // The modern dialect, as the pack transform emits it: in a legacy (#version 120)
        // source the word texture is a name the source chose (it is renamed away), not the
        // built-in call, so the wrap is a modern-dialect behavior.
        String vertex = """
                #version 330 core
                layout(location = 0) in vec2 position;
                out vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    uv = position * 0.5 + 0.5;
                }
                """;
        String fragment = """
                #version 330 core
                uniform sampler2DShadow shadowtex0;
                uniform sampler2D colortex0;
                in vec2 uv;
                out vec4 fragColor;
                void main() {
                    float z = texture(shadowtex0, vec3(uv, 0.5)).z;
                    float bare = texture(shadowtex0, vec3(uv, 0.25));
                    vec3 rgb = texture(shadowtex0, vec3(uv, 0.75)).rgb;
                    float grad = textureGrad(shadowtex0, vec3(uv, 0.5), vec2(0.01), vec2(0.02)).z;
                    float projLod = textureProjLod(shadowtex0, vec4(uv, 0.5, 1.0), 1.0).z;
                    fragColor = texture(colortex0, uv) * (z + bare + grad + projLod) + vec4(rgb, 1.0);
                }
                """;
        ModGlslTranslator.Result result = ModGlslTranslator.translate(vertex, fragment);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("vec4(vec3(texture(shadowtex0, vec3(uv, 0.5))), 1.0).z"),
                () -> "swizzled fetch wrapped:\n" + result.fragment());
        assertTrue(result.fragment().contains("float bare = texture(shadowtex0, vec3(uv, 0.25));"),
                () -> "bare fetch keeps the scalar form:\n" + result.fragment());
        assertTrue(result.fragment().contains("vec4(vec3(texture(shadowtex0, vec3(uv, 0.75))), 1.0).rgb"),
                () -> "rgb fetch wrapped:\n" + result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureGrad(shadowtex0, vec3(uv, 0.5), vec2(0.01), vec2(0.02))), 1.0).z"),
                () -> "swizzled gradient fetch wrapped:\n" + result.fragment());
        assertTrue(result.fragment().contains(
                "vec4(vec3(textureProjLod(shadowtex0, vec4(uv, 0.5, 1.0), 1.0)), 1.0).z"),
                () -> "swizzled projective-lod fetch wrapped:\n" + result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The pack-route contract (PACK-DEVLOST-DIAGNOSIS-2026-11-30, F1): a program whose
     * block carries the GLSM stage-1 shapes - a region member in the vertex stage and
     * the per-frame standard members in the fragment stage, well over the push limit -
     * is extracted by the general entry (the region SSBO and the shared per-frame block
     * appear as extra set-0 bindings after the program's own block), and is NOT
     * extracted by the pack entry: the pack descriptor plan declares exactly the
     * samplers, the images and the one uniform block, and the pack executor writes
     * exactly those, so an extracted pack program would reference bindings that exist
     * in no layout and no descriptor set.
     */
    @Test
    void packTranslationKeepsEveryUniformInTheProgramsOwnBlock() {
        String vertex = """
                #version 120
                attribute vec2 position;
                uniform vec3 chunkOffset;
                varying vec2 uv;
                void main(void) {
                    gl_Position = vec4(position + chunkOffset.xy * 0.0, 0.0, 1.0);
                    uv = position * 0.5 + 0.5;
                }
                """;
        String fragment = """
                #version 120
                varying vec2 uv;
                uniform mat4 modelViewMatrix;
                uniform mat4 modelViewMatrixInverse;
                uniform mat4 projectionMatrix;
                uniform mat4 projectionMatrixInverse;
                uniform mat4 textureMatrix;
                uniform vec3 cameraPosition;
                uniform float customGain;
                void main() {
                    vec4 v = textureMatrix * vec4(uv, 0.0, 1.0);
                    v = modelViewMatrix * v + vec4(cameraPosition * customGain, 0.0);
                    v = modelViewMatrixInverse * v;
                    gl_FragColor = projectionMatrix * v + projectionMatrixInverse * vec4(customGain);
                }
                """;
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result extracted = ModGlslTranslator.translate(vertex, fragment);
            assertNull(extracted.failure(), () -> "unexpected failure: " + extracted.failure());
            assertTrue(extracted.uniformsViaBuffer());
            assertEquals("chunkOffset", extracted.regionOffsetMember(),
                    "the general entry still extracts the region member");
            assertTrue(extracted.sharedPerFrameMembers().contains("modelViewMatrix"),
                    "the general entry still extracts the per-frame members");
            assertTrue(extracted.vertex().contains("FacetRegionOffsets"));
            assertTrue(extracted.fragment().contains("FacetPerFrame"));

            ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(vertex, fragment);
            assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
            assertTrue(pack.uniformsViaBuffer(),
                    "the pack block still travels as the one uniform buffer the plan declares");
            assertNull(pack.regionOffsetMember(), "no region extraction on the pack route");
            assertTrue(pack.sharedPerFrameMembers().isEmpty(), "no per-frame extraction on the pack route");
            assertTrue(pack.extractedUniforms().isEmpty(), "nothing leaves the pack program's block");
            assertFalse(pack.vertex().contains("FacetRegionOffsets"));
            assertFalse(pack.vertex().contains("FacetPerFrame"));
            assertFalse(pack.fragment().contains("FacetPerFrame"));
            assertTrue(pack.fragment().contains("gbufferModelView"),
                    "the per-frame members stay in the program's own block, under the"
                            + " canonical spelling a declared bare alias converges to (T1-2)");
            assertCompiles(pack.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(pack.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    /**
     * The Complementary shape (PACK-CONFIRM7-LEG-VERDICTS-2026-11-30): the pack's line
     * branch of gbuffers_basic reads {@code projectionMatrix} and {@code modelViewMatrix}
     * and declares neither anywhere in the pack - Iris declares the standard per-frame set
     * for the program, and the pack is written against that premise. The pack entry must
     * supply the declarations itself, as members of the program's own block: while GLSM
     * stage 1 ran on this route its shared per-frame header declared the full set as a
     * side effect, and removing the extraction without replacing the supply made the
     * whole pack fail shaderc with 'undeclared identifier'. The supply lands under the
     * canonical gbuffer* spellings (R139-VALUE-SUPPLY-HUNT-2026-11-30 §3.2): the frame
     * packer writes only the canonical names, so a member declared under the bare name
     * would hold whatever bytes the shared slot already carried.
     */
    private static final String LINE_BRANCH_VERTEX = """
            #version 120
            attribute vec3 vaPosition;
            uniform float frameTimeCounter;
            void main() {
                gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0)
                        + vec4(frameTimeCounter * 0.0);
            }
            """;

    private static final String LINE_BRANCH_FRAGMENT = """
            #version 120
            uniform float frameTimeCounter;
            void main() { gl_FragColor = vec4(frameTimeCounter * 0.0 + 1.0); }
            """;

    @Test
    void packTranslationAliasesReferencedButUndeclaredStandardMatrices() {
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(
                    LINE_BRANCH_VERTEX, LINE_BRANCH_FRAGMENT);
            assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
            List<String> memberNames = pack.uniforms().stream()
                    .map(ModGlslTranslator.UniformMember::name).toList();
            assertFalse(memberNames.contains("modelViewMatrix"),
                    "no member is declared under the unsupplied bare name: " + memberNames);
            assertFalse(memberNames.contains("projectionMatrix"),
                    "no member is declared under the unsupplied bare name: " + memberNames);
            assertTrue(pack.uniforms().stream().anyMatch(m -> m.name().equals("gbufferModelView")
                    && m.type().equals("mat4")));
            assertTrue(pack.uniforms().stream().anyMatch(m -> m.name().equals("gbufferProjection")
                    && m.type().equals("mat4")));
            assertTrue(pack.vertex().contains("gbufferProjection * gbufferModelView"),
                    "the references are rewritten to the canonical spellings:\n" + pack.vertex());
            assertFalse(pack.vertex().contains("modelViewMatrix"),
                    "no bare reference survives the alias rewrite:\n" + pack.vertex());
            assertTrue(pack.uniformsViaBuffer(),
                    "the declared matrices travel in the program's own uniform block");
            assertCompiles(pack.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(pack.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    /**
     * The full Complementary shape (R139-VALUE-SUPPLY-HUNT-2026-11-30 §3.2): the program
     * declares the canonical gbuffer* matrices itself - the spelling every other branch of
     * the pack uses - and the line branch still reads the bare names. The bare references
     * are rewritten onto the declared canonical members: no second member is injected, no
     * member carries the bare name, and the value the packer writes for the canonical
     * member is the value the line branch reads.
     */
    @Test
    void packTranslationAliasesBareReferencesOntoDeclaredCanonicalMatrices() {
        String vertex = """
                #version 120
                attribute vec3 vaPosition;
                uniform mat4 gbufferModelView;
                uniform mat4 gbufferProjection;
                uniform float frameTimeCounter;
                void main() {
                    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0)
                            + gbufferProjection * gbufferModelView * vec4(0.0)
                            + vec4(frameTimeCounter * 0.0);
                }
                """;
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(
                    vertex, LINE_BRANCH_FRAGMENT);
            assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
            List<String> memberNames = pack.uniforms().stream()
                    .map(ModGlslTranslator.UniformMember::name).toList();
            assertEquals(List.of("gbufferModelView", "gbufferProjection", "frameTimeCounter"),
                    memberNames, "the declared members only - nothing is injected");
            assertTrue(pack.vertex().contains("gbufferProjection * gbufferModelView"),
                    "the bare references are rewritten to the canonical spellings:\n" + pack.vertex());
            assertFalse(pack.vertex().contains("modelViewMatrix"),
                    "no bare reference survives the alias rewrite:\n" + pack.vertex());
            assertCompiles(pack.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(pack.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    /**
     * The declared-alias shape (diagnosis T1-2): a program that DECLARES the bare
     * standard matrices itself - older packs and hand-written ones do - used to
     * keep the bare member, which no writer supplies (the packer's writers key
     * on the canonical gbuffer* spellings), so the harvest zero-wrote it while
     * an undeclared reference in the next program got the real matrix. A
     * declared alias converges onto the canonical member exactly like a
     * referenced one: references rewritten, member renamed, nothing left under
     * the bare name.
     */
    @Test
    void packTranslationConvergesDeclaredBareMatrixAliases() {
        String vertex = """
                #version 120
                attribute vec3 vaPosition;
                uniform mat4 modelViewMatrix;
                uniform mat4 projectionMatrix;
                void main() {
                    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0);
                }
                """;
        String fragment = """
                #version 120
                uniform mat4 modelViewMatrixInverse;
                void main() {
                    gl_FragColor = vec4(modelViewMatrixInverse[0][0] * 0.0 + 1.0);
                }
                """;
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(vertex, fragment);
            assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
            List<String> memberNames = pack.uniforms().stream()
                    .map(ModGlslTranslator.UniformMember::name).toList();
            assertTrue(memberNames.contains("gbufferModelView"), memberNames.toString());
            assertTrue(memberNames.contains("gbufferProjection"), memberNames.toString());
            assertTrue(memberNames.contains("gbufferModelViewInverse"), memberNames.toString());
            assertFalse(memberNames.contains("modelViewMatrix"), memberNames.toString());
            assertFalse(memberNames.contains("projectionMatrix"), memberNames.toString());
            assertFalse(memberNames.contains("modelViewMatrixInverse"), memberNames.toString());
            assertTrue(pack.vertex().contains("gbufferProjection * gbufferModelView"),
                    "the references are rewritten to the canonical spellings:\n" + pack.vertex());
            assertFalse(pack.vertex().contains("modelViewMatrix"),
                    "no bare reference survives the alias rewrite:\n" + pack.vertex());
            assertCompiles(pack.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(pack.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    /**
     * Both spellings of one matrix declared in a single program (diagnosis
     * T1-2): the alias convergence must not mint a second member - the first
     * declaration's canonical member is the one member, and both spellings'
     * references read it.
     */
    @Test
    void packTranslationMergesBothSpellingsOfOneMatrix() {
        String vertex = """
                #version 120
                attribute vec3 vaPosition;
                uniform mat4 modelViewMatrix;
                uniform mat4 gbufferModelView;
                void main() {
                    gl_Position = modelViewMatrix * vec4(vaPosition, 1.0)
                            + gbufferModelView * vec4(0.0);
                }
                """;
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(
                    vertex, LINE_BRANCH_FRAGMENT);
            assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
            List<String> memberNames = pack.uniforms().stream()
                    .map(ModGlslTranslator.UniformMember::name).toList();
            assertEquals(1, memberNames.stream().filter("gbufferModelView"::equals).count(),
                    "one canonical member, not two: " + memberNames);
            assertFalse(memberNames.contains("modelViewMatrix"), memberNames.toString());
            assertFalse(pack.vertex().contains("modelViewMatrix"),
                    "no bare reference survives the alias rewrite:\n" + pack.vertex());
            assertCompiles(pack.vertex(), Shaderc.shaderc_vertex_shader);
            assertCompiles(pack.fragment(), Shaderc.shaderc_fragment_shader);
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    /**
     * The plan-agreement type-category check (diagnosis T1-2): the layout
     * agreement used to compare byte sizes only, so a member whose GLSL type
     * is a different category of the same size (float vs the plan's INT
     * frameCounter - the eyeBrightnessSmooth shape) was seated silently and
     * read the writer's foreign bit pattern. It now refuses the translation;
     * the same member at the plan's own category still translates.
     */
    @Test
    void packTranslationRefusesSameSizeDifferentCategoryMember() {
        PackUniformLayout layout = Std140UniformPacker
                .buildStandard(null, new ShaderFrameState()).layout();
        String vertex = """
                #version 120
                attribute vec3 vaPosition;
                void main() { gl_Position = vec4(vaPosition, 1.0); }
                """;
        String wrongCategory = """
                #version 120
                uniform float frameCounter;
                void main() { gl_FragColor = vec4(frameCounter * 0.0 + 1.0); }
                """;
        String rightCategory = """
                #version 120
                uniform int frameCounter;
                void main() { gl_FragColor = vec4(float(frameCounter) * 0.0 + 1.0); }
                """;
        ModPushConstantLimit.noteDevice(128);
        try {
            ModGlslTranslator.Result bad = ModGlslTranslator.translatePack(
                    vertex, wrongCategory, layout);
            assertNotNull(bad.failure(), "a float member over the INT plan field must refuse");
            assertTrue(bad.failure().contains("frameCounter"), bad.failure());
            assertTrue(bad.failure().contains("different type category"), bad.failure());
            ModGlslTranslator.Result good = ModGlslTranslator.translatePack(
                    vertex, rightCategory, layout);
            assertNull(good.failure(), () -> "unexpected failure: " + good.failure());
        } finally {
            ModPushConstantLimit.forgetDeviceForTest();
        }
    }

    @Test
    void packTranslationDoesNotInventUnreferencedStandardUniforms() {
        ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(QUAD_VERTEX, COMBINE_FRAGMENT);
        assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
        List<String> memberNames = pack.uniforms().stream()
                .map(ModGlslTranslator.UniformMember::name).toList();
        assertFalse(memberNames.contains("modelViewMatrix"), "no reference, no declaration");
        assertFalse(memberNames.contains("projectionMatrix"), "no reference, no declaration");
        assertEquals(List.of("strength", "texel", "direction", "weights"), memberNames);
    }

    @Test
    void directTranslationDoesNotDeclareUndeclaredStandardMatrices() {
        ModGlslTranslator.Result direct = ModGlslTranslator.translateDirect(
                LINE_BRANCH_VERTEX, LINE_BRANCH_FRAGMENT);
        assertNull(direct.failure(), () -> "unexpected failure: " + direct.failure());
        List<String> memberNames = direct.uniforms().stream()
                .map(ModGlslTranslator.UniformMember::name).toList();
        assertFalse(memberNames.contains("modelViewMatrix"),
                "the direct route keeps the mod's own declaration contract");
        assertFalse(memberNames.contains("projectionMatrix"),
                "the direct route keeps the mod's own declaration contract");
    }

    /**
     * Colored Lux's terrain pair in the shape the GLSM transformer hands over: its per-stage
     * TexCoord injection follows each stage's own usage indices, so the lightmap coordinate
     * (index 1) is declared only by the fragment stage, while the vertex stage declares the
     * matching multi-texcoord attribute it computes that coordinate from. Desktop GL links
     * this pair; the lowering used to refuse it as stricter than the driver.
     */
    private static final String LUX_TERRAIN_VERTEX = """
            #version 330
            layout(location = 0) in vec3 position;
            layout(location = 2) in vec4 glsm_MultiTexCoord0;
            layout(location = 3) in vec4 glsm_MultiTexCoord1;
            out vec4 glsm_TexCoord0;
            void main() {
                glsm_TexCoord0 = glsm_MultiTexCoord0;
                gl_Position = vec4(position, 1.0);
            }
            """;

    private static final String LUX_TERRAIN_FRAGMENT = """
            #version 330
            in vec4 glsm_TexCoord0;
            in vec4 glsm_TexCoord1;
            layout(location = 0) out vec4 fragColor;
            void main() {
                fragColor = vec4(glsm_TexCoord0.st, glsm_TexCoord1.st);
            }
            """;

    @Test
    void synthesizesAFragmentOnlyTexCoordFromTheMatchingAttribute() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect(
                LUX_TERRAIN_VERTEX, LUX_TERRAIN_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of("glsm_TexCoord0", "glsm_TexCoord1"), result.varyings());
        assertTrue(result.vertex().contains("glsm_TexCoord1 = glsm_MultiTexCoord1;"),
                "the synthesized output is fed from the attribute the source computes it from:\n"
                        + result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void zeroFillsAFragmentOnlyVaryingWithNoAttributeCounterpart() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 120
                attribute vec4 pos;
                void main() { gl_Position = pos; }
                """, """
                #version 120
                varying vec3 tint;
                void main() { gl_FragColor = vec4(tint, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of("tint"), result.varyings());
        assertTrue(result.vertex().contains("tint = vec3(0.0);"),
                "the synthesized output is zero-filled:\n" + result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesAFragmentOnlyVaryingOfStructType() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 120
                attribute vec4 pos;
                void main() { gl_Position = pos; }
                """, """
                #version 120
                struct Light { vec4 color; float intensity; };
                varying Light light;
                void main() { gl_FragColor = light.color * light.intensity; }
                """);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("light") && result.failure().contains("cannot be synthesized"),
                () -> "the refusal names the varying and why: " + result.failure());
    }

    /**
     * Lux's light buffer in the shape HammerLib generates it: a named std140 block with no
     * layout binding anywhere, its member an array of the source's own struct, read through an
     * accessor. Desktop GL binds such a block at point 0 until the program rebinds it;
     * shaderc refuses it unassigned, which is where this pair used to die.
     */
    private static final String LUX_LIGHT_FRAGMENT = """
            #version 120
            struct Light {
                vec4 color;
                vec3 position;
                float intensity;
            };
            layout(std140) uniform lightBuffer0
            {
             Light lights0[2];
            };
            uniform sampler2D tex;
            vec4 lightSum() { return lights0[0].color + lights0[1].color; }
            void main() { gl_FragColor = texture2D(tex, vec2(0.0)) + lightSum(); }
            """;

    @Test
    void assignsABindingToABlockThatDeclaresNone() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 120
                attribute vec4 pos;
                void main() { gl_Position = pos; }
                """, LUX_LIGHT_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.BlockBinding("lightBuffer0", "uniform", 0, 1, -1)),
                result.blocks());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 1, std140) uniform lightBuffer0"),
                "the block keeps its place in the body and gains the assigned pair:\n" + result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The reassignment contract that replaced the collision refusal: a spelled
     * {@code binding = 0} asks for GL binding point 0, a piece of GL state - it is not a
     * claim on the descriptor seat (0, 0), which the lowering owns for the packed block.
     * The block is seated at the first free descriptor binding like any other, and the
     * spelled point survives in the table as the declared point supply resolves against.
     */
    @Test
    void aSpelledBindingThatCollidesWithThePackedBlockIsReassignedAndKeptAsTheDeclaredPoint() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 120
                attribute vec4 pos;
                void main() { gl_Position = pos; }
                """, """
                #version 120
                layout(binding = 0) uniform Other { vec4 tint; };
                void main() { gl_FragColor = tint; }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.BlockBinding("Other", "uniform", 0, 1, 0)),
                result.blocks());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 1, std140) uniform Other"),
                "the descriptor seat is the lowering's own assignment, not the spelled point:\n"
                        + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void aSpelledBindingIsTheDeclaredPointNotTheDescriptorSeat() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 120
                attribute vec4 pos;
                void main() { gl_Position = pos; }
                """, """
                #version 120
                layout(std140, binding = 3) uniform Other { vec4 tint; };
                void main() { gl_FragColor = tint; }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.BlockBinding("Other", "uniform", 0, 1, 3)),
                result.blocks());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 1, std140) uniform Other"),
                "the seat is assigned in appearance order; the spelled 3 lives on as the declared point:\n"
                        + result.fragment());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * fp2's shape, the general form the collision refusal killed: a uniform block and a
     * buffer block spelling the same binding point. Desktop GL keeps the two in separate
     * index spaces, so the spelling is legal; the lowering seats the three blocks at
     * distinct descriptor bindings and keeps each spelled point as its declared point.
     */
    @Test
    void aUniformBlockAndABufferBlockMaySpellTheSameBindingPoint() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 120
                attribute vec4 pos;
                void main() { gl_Position = pos; }
                """, """
                #version 120
                layout(std140, binding = 0) uniform GLSTATE { vec4 camera; } glState;
                layout(std430, binding = 0) readonly buffer QUAD_LISTS { uint quads[4]; } quadLists;
                layout(std430, binding = 1) readonly buffer QUAD_DATA { vec4 data[4]; } quadData;
                void main() { gl_FragColor = glState.camera + quadData.data[0]
                        + vec4(float(quadLists.quads[0])); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(
                new ModGlslTranslator.BlockBinding("GLSTATE", "uniform", 0, 1, 0),
                new ModGlslTranslator.BlockBinding("QUAD_LISTS", "buffer", 0, 2, 0),
                new ModGlslTranslator.BlockBinding("QUAD_DATA", "buffer", 0, 3, 1)),
                result.blocks());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 1, std140) uniform GLSTATE"),
                "the uniform block takes the first free seat:\n" + result.fragment());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 2, std430) readonly buffer QUAD_LISTS"),
                "the buffer block takes the next seat despite spelling the same point:\n" + result.fragment());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 3, std430) readonly buffer QUAD_DATA"),
                "the second buffer block follows in appearance order:\n" + result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The other side of the namespace split: on the pack route a spelled pair is a
     * descriptor claim, not GL state. The terrain fetch header spells bindings 48-51
     * and the pack compiler's plan declares exactly those numbers, so the lowering
     * must keep them - renumbering them to the first free seats (the guest rule)
     * leaves the SPIR-V reading descriptors the pipeline layout never declares
     * (the VUID-07988 regression of the GLSTATE landing, tip c3d218f9f on UHD).
     */
    @Test
    void packRouteKeepsSpelledBlockBindingsAsDescriptorClaims() {
        ModGlslTranslator.Result result = ModGlslTranslator.translatePack("""
                #version 120
                layout(std430, set = 0, binding = 48) readonly buffer FacetTerrainDescs { uint facet_descs[4]; };
                layout(std430, set = 0, binding = 49) readonly buffer FacetTerrainQuads { uvec4 facet_quads[4]; };
                layout(std430, set = 0, binding = 50) readonly buffer FacetTerrainAux { uint facet_aux[4]; };
                void main() {
                    gl_Position = vec4(float(facet_descs[0] + facet_quads[0].x + facet_aux[0]));
                }
                """, """
                #version 120
                uniform sampler2D gtexture;
                void main() { gl_FragColor = texture2D(gtexture, vec2(0.0)); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(
                new ModGlslTranslator.BlockBinding("FacetTerrainDescs", "buffer", 0, 48, 48),
                new ModGlslTranslator.BlockBinding("FacetTerrainQuads", "buffer", 0, 49, 49),
                new ModGlslTranslator.BlockBinding("FacetTerrainAux", "buffer", 0, 50, 50)),
                result.blocks());
        assertTrue(result.vertex().contains(
                        "layout(set = 0, binding = 48, std430) readonly buffer FacetTerrainDescs"),
                "the spelled claim survives as the descriptor seat:\n" + result.vertex());
        assertTrue(result.vertex().contains(
                        "layout(set = 0, binding = 50, std430) readonly buffer FacetTerrainAux"),
                "every spelled claim survives:\n" + result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * A pack-route block that spells nothing still takes the lowering's own
     * assignment - the first free seat, with the kept claims already seated so an
     * assigned block can never land on one.
     */
    @Test
    void packRouteAssignsUnspelledBlocksAroundKeptClaims() {
        ModGlslTranslator.Result result = ModGlslTranslator.translatePack("""
                #version 120
                layout(std430, set = 0, binding = 48) readonly buffer FacetTerrainDescs { uint facet_descs[4]; };
                layout(std430) readonly buffer ExtraData { uint extra[4]; };
                void main() {
                    gl_Position = vec4(float(facet_descs[0] + extra[0]));
                }
                """, """
                #version 120
                uniform sampler2D gtexture;
                void main() { gl_FragColor = texture2D(gtexture, vec2(0.0)); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(
                new ModGlslTranslator.BlockBinding("FacetTerrainDescs", "buffer", 0, 48, 48),
                new ModGlslTranslator.BlockBinding("ExtraData", "buffer", 0, 1, -1)),
                result.blocks());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * A pack-route claim on a seat the lowering itself owns (here the sampler's
     * binding 0) refuses the translation: silently renumbering the block - or the
     * sampler - would re-point one side at the other's descriptor, the exact
     * failure the plan side refuses in FacetPackCompiler.withFetchBindings.
     */
    @Test
    void packRouteRefusesASpelledBindingOwnedByTheLowering() {
        ModGlslTranslator.Result result = ModGlslTranslator.translatePack("""
                #version 120
                void main() { gl_Position = vec4(0.0); }
                """, """
                #version 120
                uniform sampler2D gtexture;
                layout(std140, binding = 0) uniform Other { vec4 tint; };
                void main() { gl_FragColor = texture2D(gtexture, vec2(0.0)) + tint; }
                """);
        assertNotNull(result.failure(), "a claim on the sampler's seat must refuse");
        assertTrue(result.failure().contains("Other"), result.failure());
    }

    @Test
    void givesABlockDeclaredInBothStagesOneBinding() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec4 pos;
                layout(std140) uniform Shared { vec4 tint; };
                varying vec4 v;
                void main() { v = tint; gl_Position = pos; }
                """, """
                #version 120
                uniform Shared { vec4 tint; };
                varying vec4 v;
                void main() { gl_FragColor = v + tint; }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.BlockBinding("Shared", "uniform", 0, 0, -1)),
                result.blocks());
        assertTrue(result.vertex().contains("layout(set = 0, binding = 0, std140) uniform Shared"),
                "the vertex declaration carries the pair:\n" + result.vertex());
        assertTrue(result.fragment().contains("layout(set = 0, binding = 0, std140) uniform Shared"),
                "the fragment declaration gains the same pair and the default standard:\n"
                        + result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesABlockWhoseMembersDisagreeAcrossStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec4 pos;
                uniform Shared { vec4 tint; };
                void main() { gl_Position = pos + tint; }
                """, """
                #version 120
                uniform Shared { vec4 tint; float extra; };
                void main() { gl_FragColor = tint + vec4(extra); }
                """);
        assertNotNull(result.failure());
        assertTrue(result.failure().contains("Shared") && result.failure().contains("different members"),
                () -> "the refusal names the block and the disagreement: " + result.failure());
    }

    /**
     * The shape fp2's heightmap program declares (written for the test in that shape, not copied from the
     * mod): a named interface block carrying the stage interface, with a different instance name in each
     * stage ({@code vs_out} / {@code fs_in}), flat members, and the fragment stage's own {@code out vec4}
     * beside a block member of the same name. Neither declaration pattern saw the block, so it reached
     * shaderc with no location on any member and SPIR-V refused the program (re-run #7). The members
     * flatten onto varyings named for the BLOCK - the name the two stages share - because the varying
     * match is by name and the instance names are stage-local.
     */
    private static final String BLOCK_VERTEX = """
            #version 330 core
            layout(location = 0) in vec3 a_Position;
            layout(location = 1) in vec2 a_Light;
            out VS_OUT {
                vec3 pos;
                vec2 light;
                flat vec3 color;
                flat vec3 base_pos;
                flat int state;
            } vs_out;
            void main() {
                gl_Position = vec4(a_Position, 1.0);
                vs_out.pos = a_Position;
                vs_out.light = a_Light;
                vs_out.color = vec3(1.0);
                vs_out.base_pos = a_Position;
                vs_out.state = 3;
            }
            """;

    private static final String BLOCK_FRAGMENT = """
            #version 330 core
            in VS_OUT {
                vec3 pos;
                vec2 light;
                flat vec3 color;
                flat vec3 base_pos;
                flat int state;
            } fs_in;
            out vec4 color;
            void main() {
                color = vec4(fs_in.color, 1.0) + vec4(fs_in.pos * 0.0, 0.0)
                        + vec4(fs_in.light, float(fs_in.state), 1.0) + vec4(fs_in.base_pos, 0.0);
            }
            """;

    @Test
    void lowersANamedInterfaceBlockProgramAndShadercCompilesBothStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(BLOCK_VERTEX, BLOCK_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of("VS_OUT_pos", "VS_OUT_light", "VS_OUT_color", "VS_OUT_base_pos", "VS_OUT_state"),
                result.varyings());
        assertEquals(1, result.fragOutputCount());
        // Members take locations in declaration order, interpolation carried per member.
        assertTrue(result.vertex().contains("layout(location = 0) out vec3 VS_OUT_pos;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 1) out vec2 VS_OUT_light;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 2) flat out vec3 VS_OUT_color;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 3) flat out vec3 VS_OUT_base_pos;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 4) flat out int VS_OUT_state;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 0) in vec3 VS_OUT_pos;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 2) flat in vec3 VS_OUT_color;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 4) flat in int VS_OUT_state;"), result.fragment());
        // Member accesses are rewritten onto the flattened names; no instance access survives.
        assertTrue(result.vertex().contains("VS_OUT_pos = a_Position;"), result.vertex());
        assertTrue(result.vertex().contains("VS_OUT_state = 3;"), result.vertex());
        assertFalse(result.vertex().contains("vs_out."), result.vertex());
        assertFalse(result.fragment().contains("fs_in."), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesAnInterfaceBlockWhoseMemberTypeDiffersAcrossStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                out VS_OUT { vec3 pos; } vs_out;
                void main() { gl_Position = vec4(0.0); vs_out.pos = vec3(1.0); }
                """, """
                #version 330 core
                in VS_OUT { vec2 pos; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.pos, 0.0, 1.0); }
                """);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("VS_OUT_pos"), result.failure());
        assertTrue(result.failure().contains("vec3"), result.failure());
        assertTrue(result.failure().contains("vec2"), result.failure());
    }

    @Test
    void refusesAnInterfaceBlockWhoseMemberInterpolationDiffersAcrossStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                out VS_OUT { flat vec3 color; } vs_out;
                void main() { gl_Position = vec4(0.0); vs_out.color = vec3(1.0); }
                """, """
                #version 330 core
                in VS_OUT { vec3 color; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.color, 1.0); }
                """);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("VS_OUT_color"), result.failure());
        assertTrue(result.failure().contains("flat"), result.failure());
    }

    @Test
    void honoursABlockLevelLocationAsTheMembersBaseLocation() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                layout(location = 2) out VS_OUT { vec3 pos; vec3 base_pos; } vs_out;
                void main() { gl_Position = vec4(0.0); vs_out.pos = vec3(1.0); vs_out.base_pos = vec3(2.0); }
                """, """
                #version 330 core
                layout(location = 2) in VS_OUT { vec3 pos; vec3 base_pos; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.pos + fs_in.base_pos, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("layout(location = 2) out vec3 VS_OUT_pos;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 3) out vec3 VS_OUT_base_pos;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 2) in vec3 VS_OUT_pos;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 3) in vec3 VS_OUT_base_pos;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void honoursAMemberLevelLocationInsideAnInterfaceBlock() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                out VS_OUT { layout(location = 5) vec3 pos; vec2 light; } vs_out;
                void main() { gl_Position = vec4(0.0); vs_out.pos = vec3(1.0); vs_out.light = vec2(0.5); }
                """, """
                #version 330 core
                in VS_OUT { layout(location = 5) vec3 pos; vec2 light; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.pos, 1.0) + vec4(fs_in.light, 0.0, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        // The numbered member keeps its number in both stages; the unnumbered one takes the first free slot.
        assertTrue(result.vertex().contains("layout(location = 5) out vec3 VS_OUT_pos;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 0) out vec2 VS_OUT_light;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 5) in vec3 VS_OUT_pos;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 0) in vec2 VS_OUT_light;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersAFragmentOnlyInterfaceBlockBySynthesizingItsVertexOutputs() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                layout(location = 0) in vec3 a_Position;
                void main() { gl_Position = vec4(a_Position, 1.0); }
                """, """
                #version 330 core
                in VS_OUT { vec3 pos; vec2 light; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.pos, 1.0) + vec4(fs_in.light, 0.0, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        // The same synthesis a fragment-only scalar varying gets: a zero-filled vertex output.
        assertTrue(result.vertex().contains("layout(location = 0) out vec3 VS_OUT_pos;"), result.vertex());
        assertTrue(result.vertex().contains("VS_OUT_pos = vec3(0.0);"), result.vertex());
        assertTrue(result.vertex().contains("VS_OUT_light = vec2(0.0);"), result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void refusesAnInterfaceBlockInstanceUsedAsAWholeValue() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                out VS_OUT { vec3 pos; } vs_out;
                void main() { gl_Position = vec4(0.0); vs_out.pos = vec3(1.0); VS_OUT copy = vs_out; }
                """, """
                #version 330 core
                in VS_OUT { vec3 pos; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.pos, 1.0); }
                """);
        assertFalse(result.ok());
        assertTrue(result.failure().contains("vs_out"), result.failure());
        assertTrue(result.failure().contains("whole"), result.failure());
    }

    @Test
    void lowersAnAnonymousInterfaceBlock() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                out VS_OUT { vec3 pos; flat int state; };
                void main() { gl_Position = vec4(0.0); pos = vec3(1.0); state = 2; }
                """, """
                #version 330 core
                in VS_OUT { vec3 pos; flat int state; };
                out vec4 fragColor;
                void main() { fragColor = vec4(pos, 1.0) + vec4(float(state)); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        // No instance name: the members are global names in their own right and match across stages as-is.
        assertEquals(List.of("pos", "state"), result.varyings());
        assertTrue(result.vertex().contains("layout(location = 0) out vec3 pos;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 1) flat out int state;"), result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    @Test
    void lowersAnArrayedInterfaceBlockInstance() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                out VS_OUT { vec3 pos; } vs_out[2];
                void main() { gl_Position = vec4(0.0); vs_out[0].pos = vec3(1.0); vs_out[1].pos = vec3(2.0); }
                """, """
                #version 330 core
                in VS_OUT { vec3 pos; } fs_in[2];
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in[0].pos + fs_in[1].pos, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        // The member flattens onto an array varying of the instance's length; the index rides along.
        assertTrue(result.vertex().contains("layout(location = 0) out vec3 VS_OUT_pos[2];"), result.vertex());
        assertTrue(result.vertex().contains("VS_OUT_pos[0] = vec3(1.0);"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 0) in vec3 VS_OUT_pos[2];"), result.fragment());
        assertTrue(result.fragment().contains("VS_OUT_pos[1]"), result.fragment());
        assertFalse(result.fragment().contains("fs_in"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    private static final String POINT_FREE_VERTEX = """
            #version 120
            attribute vec2 position;
            void main(void) {
                gl_Position = vec4(position, 0.0, 1.0);
            }
            """;

    private static final String POINT_WRITING_VERTEX = """
            #version 120
            attribute vec2 position;
            void main(void) {
                gl_PointSize = 3.0;
                gl_Position = vec4(position, 0.0, 1.0);
            }
            """;

    private static final String PLAIN_FRAGMENT = """
            #version 120
            void main() {
                gl_FragColor = vec4(1.0);
            }
            """;

    /**
     * The direct route's point-size default (rendering hunt R1-4): the converter's pipelines
     * include a point-list form, and Vulkan leaves the point size undefined when the vertex
     * shader never writes {@code gl_PointSize}. A guest that never mentions it gets the
     * default written into the wrapper main; since the R-239 A-6 supply the default reads the
     * 4-byte vertex push constant the sink pushes the tracked glPointSize value through, and
     * the block declaring it is vertex-only. The block sits at offset 8, behind the fragment
     * flip pair's 8 bytes, matching the sink's declared ranges and push offset (pinned in
     * DirectGlDynamicStateContractTest) so no push overlaps the other stage's range
     * (VUID-vkCmdPushConstants-offset-01796). A guest that writes its own keeps it, and no
     * block is declared for it.
     */
    @Test
    void directRouteWritesTheDefaultPointSize() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect(POINT_FREE_VERTEX, PLAIN_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("layout(push_constant) uniform FacetDirectPointSize"),
                result.vertex());
        assertTrue(result.vertex().contains("layout(offset = 8) float facet_pointSize;"),
                "the block's only member carries offset 8, behind the fragment flip pair");
        assertTrue(result.vertex().contains("gl_PointSize = facet_pointSize;"), result.vertex());
        assertFalse(result.fragment().contains("FacetDirectPointSize"),
                "the push block is vertex-only: the fragment stage never declares it");
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
    }

    @Test
    void directRouteKeepsAGuestWrittenPointSize() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect(POINT_WRITING_VERTEX, PLAIN_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("gl_PointSize = 3.0;"), result.vertex());
        assertFalse(result.vertex().contains("gl_PointSize = facet_pointSize;"),
                "a guest that sizes its own points is not overridden by the default");
        assertFalse(result.vertex().contains("FacetDirectPointSize"),
                "a guest that sizes its own points gets no push block either");
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
    }

    @Test
    void packRouteDoesNotWriteTheDefaultPointSize() {
        ModGlslTranslator.Result result = ModGlslTranslator.translatePack(POINT_FREE_VERTEX, PLAIN_FRAGMENT);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertFalse(result.vertex().contains("gl_PointSize"),
                "the default is scoped to the direct route, whose legacy guest programs rely "
                        + "on the GL fallback; the pack route's output is unchanged by it");
    }

    @Test
    void packTranslationWithoutBlocksReportsNoBlocks() {
        ModGlslTranslator.Result pack = ModGlslTranslator.translatePack(QUAD_VERTEX, COMBINE_FRAGMENT);
        assertNull(pack.failure(), () -> "unexpected failure: " + pack.failure());
        assertEquals(List.of(), pack.blocks(),
                "a program with no blocks gains none: the pack route's output is unchanged");
        assertCompiles(pack.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(pack.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * BH5-2: a constant initializer is the uniform's default whichever stage's
     * declaration carries it. The merge kept only the vertex stage's declaration, so
     * an initializer written only in the fragment declaration silently vanished and
     * the uniform started at zero instead of its declared default.
     */
    @Test
    void fragmentSideInitializerOfASharedUniformSurvivesTheMerge() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec2 position;
                uniform float gain;
                varying vec2 uv;
                void main() {
                    gl_Position = vec4(position, 0.0, 1.0);
                    uv = position * 0.5 + 0.5;
                }
                """, """
                #version 120
                varying vec2 uv;
                uniform float gain = 2.5;
                void main() { gl_FragColor = vec4(gain * uv.x); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertArrayEquals(new float[]{2.5f}, result.uniformDefaults().get("gain"),
                "the fragment declaration's initializer is the uniform's default");
    }

    /** BH5-2: the pre-existing direction - an initializer only on the vertex side - keeps working. */
    @Test
    void vertexSideInitializerOfASharedUniformSurvivesTheMerge() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec2 position;
                uniform float gain = 1.5;
                void main() { gl_Position = vec4(position * gain, 0.0, 1.0); }
                """, """
                #version 120
                uniform float gain;
                void main() { gl_FragColor = vec4(gain); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertArrayEquals(new float[]{1.5f}, result.uniformDefaults().get("gain"));
    }

    /** BH5-2: the same initializer in both stages is one default, not a disagreement. */
    @Test
    void sameInitializerInBothStagesIsAccepted() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec2 position;
                uniform vec2 scale = vec2(2.0, 4.0);
                void main() { gl_Position = vec4(position * scale, 0.0, 1.0); }
                """, """
                #version 120
                uniform vec2 scale = vec2(2.0, 4.0);
                void main() { gl_FragColor = vec4(scale, 0.0, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertArrayEquals(new float[]{2.0f, 4.0f}, result.uniformDefaults().get("scale"));
    }

    /**
     * BH5-2: two different constant initializers for one uniform are a link error in
     * desktop GL. The merge silently kept the vertex stage's value; now the pair is
     * refused, naming the uniform, like a type disagreement.
     */
    @Test
    void differentInitializersInTheTwoStagesAreRefused() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec2 position;
                uniform float gain = 1.0;
                void main() { gl_Position = vec4(position * gain, 0.0, 1.0); }
                """, """
                #version 120
                uniform float gain = 2.0;
                void main() { gl_FragColor = vec4(gain); }
                """);
        assertNotNull(result.failure(), "different initializers must refuse the lowering");
        assertTrue(result.failure().contains("gain"),
                () -> "the refusal names the uniform: " + result.failure());
    }

    /**
     * BH5-4: location accounting follows GLSL consumption - a matrix takes one
     * location per column. The old count treated a mat3x2 as one location, seating
     * the next attribute on a slot the matrix already occupies.
     */
    @Test
    void nonSquareMatrixAttributesConsumeOneLocationPerColumn() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute mat3x2 warp;
                attribute float after;
                void main() { gl_Position = vec4((warp * vec2(1.0)).xy, after, 1.0); }
                """, """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.Attribute("warp", "mat3x2", 0),
                new ModGlslTranslator.Attribute("after", "float", 3)), result.attributes());
    }

    /** BH5-4: a dvec3/dvec4 consumes two locations, like its columns in a double matrix. */
    @Test
    void doubleVectorAttributesConsumeTwoLocations() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute dvec3 big;
                attribute float after;
                void main() { gl_Position = vec4(float(big.x) + after, 0.0, 0.0, 1.0); }
                """, """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.Attribute("big", "dvec3", 0),
                new ModGlslTranslator.Attribute("after", "float", 2)), result.attributes());
    }

    /**
     * The qualifier run ahead of the storage word is captured whole: {@code invariant}, {@code precise} and
     * {@code sample} used to match no declaration pattern, so the parse started at the {@code in}/{@code out}
     * inside the declaration, extracted its tail, and left the qualifier behind as a bare token in the body -
     * a successful lowering whose output shaderc then refused. Each qualifier is re-emitted on the declaration
     * it qualified, in both stages - except {@code invariant}, which Vulkan GLSL allows on an output only,
     * so the fragment input drops that one token and the vertex output carries it.
     */
    @Test
    void invariantPreciseAndSampleQualifiersAreCarriedThrough() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                invariant out vec3 vInvariant;
                precise out vec3 vPrecise;
                sample out vec3 vSample;
                void main() {
                    gl_Position = vec4(position, 1.0);
                    vInvariant = position;
                    vPrecise = position;
                    vSample = position;
                }
                """, """
                #version 450
                invariant in vec3 vInvariant;
                precise in vec3 vPrecise;
                sample in vec3 vSample;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(vInvariant + vPrecise + vSample, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("layout(location = 0) invariant out vec3 vInvariant;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 1) precise out vec3 vPrecise;"), result.vertex());
        assertTrue(result.vertex().contains("layout(location = 2) sample out vec3 vSample;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 0) in vec3 vInvariant;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 1) precise in vec3 vPrecise;"), result.fragment());
        assertTrue(result.fragment().contains("layout(location = 2) sample in vec3 vSample;"), result.fragment());
        assertFalse(result.vertex().contains("facet_r_precise"), result.vertex());
        assertFalse(result.fragment().contains("facet_r_sample"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** The legacy spelling of the same seat: an {@code invariant varying} pair. */
    @Test
    void invariantLegacyVaryingIsCarriedThrough() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec3 position;
                invariant varying vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 120
                invariant varying vec3 vColour;
                void main() { gl_FragColor = vec4(vColour, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("layout(location = 0) invariant out vec3 vColour;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 0) in vec3 vColour;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * Qualifiers combine in one run - {@code invariant flat}, {@code noperspective sample}, a layout ahead of
     * the run - and the same set written in a different order in the other stage is the same interface, not a
     * mismatch. An explicit {@code smooth} is the default an unqualified declaration already carries.
     */
    @Test
    void qualifierRunsCombineAndMatchAcrossStages() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                flat invariant out vec3 vFlat;
                noperspective sample out vec3 vSample;
                layout(location = 5) invariant out vec3 vLaidOut;
                invariant smooth out vec3 vSmooth;
                void main() {
                    gl_Position = vec4(position, 1.0);
                    vFlat = position;
                    vSample = position;
                    vLaidOut = position;
                    vSmooth = position;
                }
                """, """
                #version 450
                invariant flat in vec3 vFlat;
                sample noperspective in vec3 vSample;
                layout(location = 5) invariant in vec3 vLaidOut;
                invariant in vec3 vSmooth;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(vFlat + vSample + vLaidOut + vSmooth, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("invariant flat out vec3 vFlat;"), result.vertex());
        assertTrue(result.fragment().contains("flat in vec3 vFlat;"), result.fragment());
        assertTrue(result.vertex().contains("noperspective sample out vec3 vSample;"), result.vertex());
        assertTrue(result.fragment().contains("noperspective sample in vec3 vSample;"), result.fragment());
        assertTrue(result.vertex().contains("layout(location = 5) invariant out vec3 vLaidOut;"), result.vertex());
        assertTrue(result.fragment().contains("layout(location = 5) in vec3 vLaidOut;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * The interface-block seats of the same run: a qualifier on the block head applies to every flattened
     * member, and a member's own qualifier merges with it instead of replacing it.
     */
    @Test
    void interfaceBlockQualifierRunsAreCarriedThrough() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                invariant out VS_OUT { precise vec3 colour; flat int state; } vs_out;
                void main() {
                    gl_Position = vec4(position, 1.0);
                    vs_out.colour = position;
                    vs_out.state = 1;
                }
                """, """
                #version 450
                invariant in VS_OUT { precise vec3 colour; flat int state; } fs_in;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(fs_in.colour + float(fs_in.state), 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("invariant precise out vec3 VS_OUT_colour;"), result.vertex());
        assertTrue(result.fragment().contains("precise in vec3 VS_OUT_colour;"), result.fragment());
        assertTrue(result.vertex().contains("invariant flat out int VS_OUT_state;"), result.vertex());
        assertTrue(result.fragment().contains("flat in int VS_OUT_state;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** A {@code precise} fragment output keeps its qualifier on the re-emitted declaration. */
    @Test
    void preciseFragmentOutputIsCarriedThrough() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                out vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 450
                in vec3 vColour;
                precise out vec4 colour;
                void main() { colour = vec4(vColour, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("layout(location = 0) precise out vec4 colour;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * A qualifier only one stage declares is the same cross-stage disagreement an interpolation mismatch
     * already is: refused by name, not lowered into a pair of stages that disagree at the shared location.
     */
    @Test
    void aQualifierOnlyOneStageDeclaresIsRefused() {
        ModGlslTranslator.Result sample = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                out vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 450
                sample in vec3 vColour;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(vColour, 1.0); }
                """);
        assertNotNull(sample.failure(), "a sample input no vertex output matches must refuse the lowering");
        assertTrue(sample.failure().contains("vColour"), () -> "the refusal names the varying: " + sample.failure());

        ModGlslTranslator.Result invariant = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                invariant out vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 450
                in vec3 vColour;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(vColour, 1.0); }
                """);
        assertNotNull(invariant.failure(), "an invariant output no fragment input matches must refuse the lowering");
        assertTrue(invariant.failure().contains("vColour"),
                () -> "the refusal names the varying: " + invariant.failure());
    }

    /**
     * A qualifier with no seat on the re-emitted declaration - on an attribute or a uniform - is refused by
     * name rather than dropped silently or left behind as a stray token.
     */
    @Test
    void aQualifierWithNoSeatOnTheDeclarationIsRefused() {
        ModGlslTranslator.Result attribute = ModGlslTranslator.translate("""
                #version 450
                invariant in vec3 position;
                void main() { gl_Position = vec4(position, 1.0); }
                """, """
                #version 450
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(1.0); }
                """);
        assertNotNull(attribute.failure(), "an invariant attribute must refuse the lowering");
        assertTrue(attribute.failure().contains("invariant"),
                () -> "the refusal names the qualifier: " + attribute.failure());

        ModGlslTranslator.Result uniform = ModGlslTranslator.translate("""
                #version 120
                attribute vec3 position;
                precise uniform float gain;
                void main() { gl_Position = vec4(position * gain, 1.0); }
                """, """
                #version 120
                void main() { gl_FragColor = vec4(1.0); }
                """);
        assertNotNull(uniform.failure(), "a precise uniform must refuse the lowering");
        assertTrue(uniform.failure().contains("precise"),
                () -> "the refusal names the qualifier: " + uniform.failure());
    }

    /** A run GLSL does not allow is refused by name, not re-emitted for shaderc to reject after success. */
    @Test
    void anInvalidQualifierCombinationIsRefused() {
        ModGlslTranslator.Result flatSample = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                flat sample out vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 450
                flat sample in vec3 vColour;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(vColour, 1.0); }
                """);
        assertNotNull(flatSample.failure(), "flat with sample must refuse the lowering");

        ModGlslTranslator.Result repeated = ModGlslTranslator.translate("""
                #version 450
                layout(location = 0) in vec3 position;
                invariant invariant out vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 450
                invariant in vec3 vColour;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(vColour, 1.0); }
                """);
        assertNotNull(repeated.failure(), "a repeated qualifier must refuse the lowering");
    }

    /**
     * The geometry stage's seats of the same run: {@code invariant} is re-emitted on the geometry output and
     * dropped on its input, like the vertex/fragment pair.
     */
    @Test
    void invariantGeometryInterfaceIsCarriedThrough() {
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect("""
                #version 450
                layout(location = 0) in vec3 position;
                invariant out vec3 vColour;
                void main() { gl_Position = vec4(position, 1.0); vColour = position; }
                """, """
                #version 450
                invariant in vec3 fColour;
                layout(location = 0) out vec4 colour;
                void main() { colour = vec4(fColour, 1.0); }
                """, """
                #version 450
                layout(triangles) in;
                layout(triangle_strip, max_vertices = 3) out;
                invariant in vec3 vColour[];
                invariant out vec3 fColour;
                void main() {
                    for (int i = 0; i < 3; i++) {
                        gl_Position = gl_in[i].gl_Position;
                        fColour = vColour[i];
                        EmitVertex();
                    }
                    EndPrimitive();
                }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertNotNull(result.geometry(), "the geometry stage is lowered");
        assertTrue(result.geometry().contains("layout(location = 0) in vec3 vColour[];"), result.geometry());
        assertTrue(result.geometry().contains("layout(location = 1) invariant out vec3 fColour;"), result.geometry());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.geometry(), Shaderc.shaderc_geometry_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * Neighbour: {@code sample} and {@code precise} as names a legacy source chose are still renamed, not
     * mistaken for qualifiers - the run capture only takes them ahead of a storage word.
     */
    @Test
    void sampleAndPreciseAsNamesAreStillRenamed() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec3 position;
                varying vec3 sample;
                void main() { gl_Position = vec4(position, 1.0); sample = position; }
                """, """
                #version 120
                varying vec3 sample;
                void main() { float precise = 0.5; gl_FragColor = vec4(sample * precise, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("out vec3 facet_r_sample;"), result.vertex());
        assertTrue(result.fragment().contains("float facet_r_precise = 0.5;"), result.fragment());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * An array size spelled with a {@code #define} is ordinary GLSL; the digits-only declarator
     * pattern refused the whole declaration as unparsed. The length the interface reports is the
     * macro's value at the declaration, and a macro body that is itself an expression over an
     * earlier macro evaluates the same way.
     */
    @Test
    void lowersAnArraySizedByADefine() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, """
                #version 120
                #define KERNEL 5
                #define TAPS (KERNEL * 2)
                uniform float weights[KERNEL];
                uniform float taps[TAPS];
                void main() { gl_FragColor = vec4(weights[4] + taps[9]); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        // std140: each float array element strides 16 bytes.
        assertEquals(List.of(new ModGlslTranslator.UniformMember("weights", "float", 5, 0, 80),
                new ModGlslTranslator.UniformMember("taps", "float", 10, 80, 160)), result.uniforms());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** A global {@code const int} sizes an array the same way, including one defined from another. */
    @Test
    void lowersAnArraySizedByAConstInt() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX, """
                #version 120
                const int COUNT = 3;
                const int DOUBLED = COUNT * 2;
                uniform vec2 points[DOUBLED];
                void main() { gl_FragColor = vec4(points[5], 0.0, 1.0); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("points", "vec2", 6, 0, 96)),
                result.uniforms());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** A size that is plain arithmetic - parentheses, division and remainder included - evaluates. */
    @Test
    void lowersAnArraySizedByAnExpression() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 120
                attribute vec2 position;
                varying float shade[2 + 2];
                void main() {
                    shade[3] = position.x;
                    gl_Position = vec4(position, 0.0, 1.0);
                }
                """, """
                #version 120
                varying float shade[4];
                uniform float weights[(2 + 3) * 2 - 4 / 2 + 7 % 4];
                void main() { gl_FragColor = vec4(shade[3] * weights[10]); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertEquals(List.of(new ModGlslTranslator.UniformMember("weights", "float", 11, 0, 176)),
                result.uniforms());
        assertTrue(result.vertex().contains("out float shade[4];"), result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** The modern {@code in}/{@code out} spelling admits a parenthesized size expression too. */
    @Test
    void lowersAModernIoArraySizedByAnExpression() {
        ModGlslTranslator.Result result = ModGlslTranslator.translate("""
                #version 330 core
                layout(location = 0) in vec3 position;
                out float shade[(1 + 1) * 2];
                void main() { shade[3] = position.x; gl_Position = vec4(position, 1.0); }
                """, """
                #version 330 core
                in float shade[4];
                out vec4 fragColor;
                void main() { fragColor = vec4(shade[3]); }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.vertex().contains("out float shade[4];"), result.vertex());
        assertCompiles(result.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** An interface block member - and an arrayed instance - may spell the size symbolically. */
    @Test
    void lowersInterfaceBlockArraysSizedSymbolically() {
        ModGlslTranslator.Result member = ModGlslTranslator.translate("""
                #version 330 core
                #define LANES 2
                out VS_OUT { float shade[LANES + 1]; } vs_out;
                void main() { gl_Position = vec4(0.0); vs_out.shade[2] = 1.0; }
                """, """
                #version 330 core
                in VS_OUT { float shade[3]; } fs_in;
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in.shade[2]); }
                """);
        assertNull(member.failure(), () -> "unexpected failure: " + member.failure());
        assertTrue(member.vertex().contains("out float VS_OUT_shade[3];"), member.vertex());
        assertCompiles(member.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(member.fragment(), Shaderc.shaderc_fragment_shader);

        ModGlslTranslator.Result instance = ModGlslTranslator.translate("""
                #version 330 core
                const int LANES = 2;
                out VS_OUT { vec3 pos; } vs_out[LANES];
                void main() { gl_Position = vec4(0.0); vs_out[1].pos = vec3(1.0); }
                """, """
                #version 330 core
                in VS_OUT { vec3 pos; } fs_in[2];
                out vec4 fragColor;
                void main() { fragColor = vec4(fs_in[1].pos, 1.0); }
                """);
        assertNull(instance.failure(), () -> "unexpected failure: " + instance.failure());
        assertTrue(instance.vertex().contains("out vec3 VS_OUT_pos[2];"), instance.vertex());
        assertCompiles(instance.vertex(), Shaderc.shaderc_vertex_shader);
        assertCompiles(instance.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /** A struct member's array size evaluates through the same machinery. */
    @Test
    void lowersAStructMemberArraySizedByAnExpression() {
        // The direct route is the one that extracts struct definitions into the common header.
        ModGlslTranslator.Result result = ModGlslTranslator.translateDirect(QUAD_VERTEX, """
                #version 120
                struct Light { float weights[2 + 1]; vec4 color; };
                uniform Light light;
                void main() { gl_FragColor = light.color * light.weights[2]; }
                """);
        assertNull(result.failure(), () -> "unexpected failure: " + result.failure());
        assertTrue(result.fragment().contains("float weights[3];"), result.fragment());
        assertTrue(result.uniforms().contains(
                new ModGlslTranslator.UniformMember("light.weights", "float", 3, 0, 48)),
                () -> "the leaf reports the evaluated length: " + result.uniforms());
        assertCompiles(result.fragment(), Shaderc.shaderc_fragment_shader);
    }

    /**
     * A size this lowering cannot settle refuses naming the declaration - it never reads an unknown
     * name as 0 the way a {@code #if} condition does. That covers a name defined only after the
     * declaration, one defined inside a conditional the source cannot decide, {@code defined()}, a
     * non-positive result and an overflowing one; the unsized form keeps its existing refusal.
     */
    @Test
    void refusesAnArraySizeItCannotEvaluate() {
        String[] fragments = {
                "uniform float weights[MISSING];",
                "uniform float weights[LATE];\n#define LATE 4",
                "#ifdef GL_FACET_UNDECIDABLE\n#define POISONED 4\n#endif\nuniform float weights[POISONED];",
                "uniform float weights[defined(FOO)];",
                "uniform float weights[2 - 2];",
                "uniform float weights[0];",
                "uniform float weights[2147483647 + 1];",
                "uniform float weights[1000000000 * 1000000000 * 10];",
                "uniform float weights[];",
        };
        for (String declaration : fragments) {
            ModGlslTranslator.Result result = ModGlslTranslator.translate(QUAD_VERTEX,
                    "#version 120\n" + declaration + "\nvoid main() { gl_FragColor = vec4(weights[0]); }\n");
            assertNotNull(result.failure(), () -> "expected a refusal for: " + declaration);
            assertTrue(result.failure().contains("weights"),
                    () -> "the refusal names the declaration for " + declaration + ": " + result.failure());
        }
        ModGlslTranslator.Result unknown = ModGlslTranslator.translate(QUAD_VERTEX, """
                #version 120
                uniform float weights[MISSING];
                void main() { gl_FragColor = vec4(weights[0]); }
                """);
        assertTrue(unknown.failure().contains("MISSING"),
                () -> "the refusal names the unknown symbol: " + unknown.failure());
    }
}
