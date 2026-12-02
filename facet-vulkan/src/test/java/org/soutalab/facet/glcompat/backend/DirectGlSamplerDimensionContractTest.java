package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;

/**
 * The link-time half of the 1D/3D sampler contract (R-355, design slice S1): a
 * program's sampler dimensions are computed once at link from the compiled sampler
 * table - never re-derived from GLSL type strings on the draw path - registered
 * with the sink in binding order, and used by the draw path to resolve each
 * sampler's texture under its own GL target, so a sampler1D reads the
 * GL_TEXTURE_1D binding instead of falling into the unit's 2D slot.
 */
final class DirectGlSamplerDimensionContractTest {

    private static final int GL_VERTEX_SHADER = 0x8B31;
    private static final int GL_FRAGMENT_SHADER = 0x8B30;
    private static final int GL_LINK_STATUS = 0x8B82;
    private static final int GL_TEXTURE_1D = 0x0DE0;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_3D = 0x806F;
    private static final int GL_TEXTURE0 = 0x84C0;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_RGBA = 0x1908;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_ARRAY_BUFFER = 0x8892;
    private static final int GL_STATIC_DRAW = 0x88E4;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_TRIANGLES = 0x0004;

    @Test
    void samplerTypesMapToTheirTargetsDimensionsAndGlTypes() {
        assertEquals(GL_TEXTURE_1D, DirectGlProgramStore.samplerTargetFor("sampler1D"));
        assertEquals(GL_TEXTURE_1D, DirectGlProgramStore.samplerTargetFor("sampler1DShadow"));
        assertEquals(GL_TEXTURE_1D, DirectGlProgramStore.samplerTargetFor("usampler1D"));
        assertEquals(GL_TEXTURE_2D, DirectGlProgramStore.samplerTargetFor("sampler2D"));
        assertEquals(GL_TEXTURE_2D, DirectGlProgramStore.samplerTargetFor("sampler2DShadow"));
        assertEquals(GL_TEXTURE_2D, DirectGlProgramStore.samplerTargetFor("isampler2D"));
        assertEquals(GL_TEXTURE_3D, DirectGlProgramStore.samplerTargetFor("sampler3D"));
        assertEquals(GL_TEXTURE_3D, DirectGlProgramStore.samplerTargetFor("isampler3D"));
        assertEquals(0, DirectGlProgramStore.samplerTargetFor("samplerCube"));
        assertEquals(0, DirectGlProgramStore.samplerTargetFor("float"));

        assertEquals(TextureDim.TEX_1D, DirectGlProgramStore.samplerDimFor("sampler1D"));
        assertEquals(TextureDim.TEX_2D, DirectGlProgramStore.samplerDimFor("sampler2DShadow"));
        assertEquals(TextureDim.TEX_3D, DirectGlProgramStore.samplerDimFor("usampler3D"));
        assertNull(DirectGlProgramStore.samplerDimFor("samplerCube"));

        // The GL enum answers for the sampler family (glGetActiveUniform's type table).
        assertEquals(0x8B5D, DirectGlProgramStore.glTypeFor("sampler1D"));
        assertEquals(0x8B5F, DirectGlProgramStore.glTypeFor("sampler3D"));
        assertEquals(0x8B61, DirectGlProgramStore.glTypeFor("sampler1DShadow"));
        assertEquals(0x8B62, DirectGlProgramStore.glTypeFor("sampler2DShadow"));
        assertEquals(0x8DC9, DirectGlProgramStore.glTypeFor("isampler1D"));
        assertEquals(0x8DCA, DirectGlProgramStore.glTypeFor("isampler2D"));
        assertEquals(0x8DCB, DirectGlProgramStore.glTypeFor("isampler3D"));
        assertEquals(0x8DD1, DirectGlProgramStore.glTypeFor("usampler1D"));
        assertEquals(0x8DD2, DirectGlProgramStore.glTypeFor("usampler2D"));
        assertEquals(0x8DD3, DirectGlProgramStore.glTypeFor("usampler3D"));
        // The pre-existing answers do not move.
        assertEquals(0x8B5E, DirectGlProgramStore.glTypeFor("sampler2D"));
        assertEquals(0x8B60, DirectGlProgramStore.glTypeFor("samplerCube"));
        assertEquals(0x1406, DirectGlProgramStore.glTypeFor("float"));
    }

    @Test
    void aProgramWithMixedSamplersRegistersDimsAndResolvesEachUnderItsOwnTarget() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int program = executor.createProgram();
        int vs = executor.createShader(GL_VERTEX_SHADER);
        executor.shaderSource(vs, """
                #version 120
                attribute vec2 position;
                void main() { gl_Position = vec4(position, 0.0, 1.0); }
                """);
        executor.attachShader(program, vs);
        int fs = executor.createShader(GL_FRAGMENT_SHADER);
        executor.shaderSource(fs, """
                #version 120
                uniform sampler1D lut;
                uniform sampler3D volume;
                uniform sampler2DShadow shadowMap;
                uniform sampler2D tex;
                void main() {
                    vec4 a = texture1D(lut, 0.5);
                    vec4 b = texture3D(volume, vec3(0.5));
                    float c = shadow2D(shadowMap, vec3(0.5, 0.5, 0.5));
                    vec4 d = texture2D(tex, vec2(0.5));
                    gl_FragColor = a + b + vec4(c) + d;
                }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, GL_LINK_STATUS) == 1,
                "shader compiler unavailable or translator refused in this JVM");

        // Link registered the dimensions with the sink, in binding (declaration) order.
        assertEquals(1, sink.graphicsProgramsCreated);
        long handle = sink.programSamplerDims.keySet().iterator().next();
        assertArrayEquals(
                new TextureDim[] {TextureDim.TEX_1D, TextureDim.TEX_3D, TextureDim.TEX_2D,
                        TextureDim.TEX_2D},
                sink.programSamplerDims.get(handle));

        // Supply: one texture per sampler, each bound under its own target.
        executor.activeTexture(GL_TEXTURE0);
        int lutTex = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_1D, lutTex);
        executor.texImage1D(GL_TEXTURE_1D, 0, GL_RGBA8, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(4 * 4).order(ByteOrder.nativeOrder()));

        executor.activeTexture(GL_TEXTURE0 + 1);
        int volumeTex = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, volumeTex);
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(2 * 2 * 2 * 4).order(ByteOrder.nativeOrder()));

        executor.activeTexture(GL_TEXTURE0 + 2);
        int shadowTex = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, shadowTex);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()));

        executor.activeTexture(GL_TEXTURE0 + 3);
        int tex = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, tex);
        executor.texImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 4, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()));

        executor.useProgram(program);
        executor.uniform1i(executor.getUniformLocation(program, "lut"), 0);
        executor.uniform1i(executor.getUniformLocation(program, "volume"), 1);
        executor.uniform1i(executor.getUniformLocation(program, "shadowMap"), 2);
        executor.uniform1i(executor.getUniformLocation(program, "tex"), 3);

        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(GL_ARRAY_BUFFER, buffer);
        ByteBuffer vertices = ByteBuffer.allocateDirect(3 * 2 * 4).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {-1f, -1f, 1f, -1f, 0f, 1f});
        executor.bufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
        executor.vertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0);
        executor.enableVertexAttribArray(0);

        executor.drawArrays(GL_TRIANGLES, 0, 3);
        assertEquals(1, sink.draws.size(), "the draw reached the sink");
        // The push resolved each sampler under its own target: the 1D and 3D textures
        // are the sampled images (ids from 900), the two 2D bindings are table ids.
        long[] push = sink.samplerTexturePushes.get(sink.samplerTexturePushes.size() - 1);
        assertArrayEquals(new long[] {900L, 901L, 100L, 101L}, push);
    }
}
