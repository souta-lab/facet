package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.SamplerParams;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureSpec;

/**
 * The store half of the 1D/3D contract (R-355, design slice S2): 1D and 3D uploads
 * land in sink-held sampled images with their bytes converted to RGBA8 volumes,
 * immutable storage creates the image at its declared dimension and level count
 * (the 3D form used to build a 2D table texture), sampler parameters travel to the
 * sink, the DSA unit bind files a texture under its own target, and the one call
 * family with no seat - framebuffer copies into 3D - refuses counted instead of
 * the silence it used to keep.
 */
final class DirectGlTex1D3DContractTest {

    private static final int GL_TEXTURE_1D = 0x0DE0;
    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_3D = 0x806F;
    private static final int GL_TEXTURE0 = 0x84C0;
    private static final int GL_RGBA8 = 0x8058;
    private static final int GL_RGBA = 0x1908;
    private static final int GL_RGB = 0x1907;
    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_TEXTURE_MIN_FILTER = 0x2801;
    private static final int GL_TEXTURE_MAG_FILTER = 0x2800;
    private static final int GL_TEXTURE_WRAP_R = 0x8072;
    private static final int GL_NEAREST = 0x2600;
    private static final int GL_CLAMP_TO_EDGE = 0x812F;
    private static final int VK_FORMAT_R8G8B8A8_UNORM = 100;

    private static ByteBuffer bytes(int... values) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(values.length).order(ByteOrder.nativeOrder());
        for (int value : values) {
            buffer.put((byte) value);
        }
        buffer.flip();
        return buffer;
    }

    @Test
    void texImage3DCreatesASampledImageAndUploadsTheConvertedVolume() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, texture);
        // 2x2x2 RGB: eight texels, each converted to RGBA with an opaque alpha.
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGB, GL_UNSIGNED_BYTE,
                bytes(10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120,
                        13, 23, 33, 43, 53, 63, 73, 83, 93, 103, 113, 123));

        assertEquals(1, sink.createdSpecs.size());
        assertEquals(new TextureSpec(TextureDim.TEX_3D, 2, 2, 2, VK_FORMAT_R8G8B8A8_UNORM, 0, false),
                sink.createdSpecs.get(0));
        assertTrue(sink.textureWrites.isEmpty(), "a 3D upload never touches the 2D table write seat");
        assertEquals(1, sink.regionUploads.size());
        DirectGlTexTestSink.RegionUpload upload = sink.regionUploads.get(0);
        assertEquals(new TextureRegion(0, 0, 0, 0, 2, 2, 2), upload.region());
        assertEquals(32, upload.bytes().length);
        assertArrayEquals(new byte[] {10, 20, 30, (byte) 0xFF, 40, 50, 60, (byte) 0xFF},
                java.util.Arrays.copyOf(upload.bytes(), 8));
    }

    @Test
    void texImage1DCreatesASampledImageAndUploadsTheRow() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_1D, texture);
        executor.texImage1D(GL_TEXTURE_1D, 0, GL_RGBA8, 4, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                bytes(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16));

        assertEquals(1, sink.createdSpecs.size());
        assertEquals(new TextureSpec(TextureDim.TEX_1D, 4, 1, 1, VK_FORMAT_R8G8B8A8_UNORM, 0, false),
                sink.createdSpecs.get(0));
        assertEquals(1, sink.regionUploads.size());
        DirectGlTexTestSink.RegionUpload upload = sink.regionUploads.get(0);
        assertEquals(new TextureRegion(0, 0, 0, 0, 4, 1, 1), upload.region());
        assertArrayEquals(new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16},
                upload.bytes());
    }

    @Test
    void texSubImage3DLandsAsARegionOfTheSameImage() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, texture);
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()));
        executor.texSubImage3D(GL_TEXTURE_3D, 0, 1, 0, 0, 1, 2, 2, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder()));

        assertEquals(1, sink.createdSpecs.size(), "the sub-image reuses the one image");
        assertEquals(2, sink.regionUploads.size());
        assertEquals(new TextureRegion(0, 1, 0, 0, 1, 2, 2), sink.regionUploads.get(1).region());
        assertEquals(16, sink.regionUploads.get(1).bytes().length);
    }

    @Test
    void texStorageCreatesTheImageAtItsDeclaredDimensionAndLevels() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int volume = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, volume);
        executor.texStorage3D(GL_TEXTURE_3D, 3, GL_RGBA8, 4, 4, 4);
        int row = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_1D, row);
        executor.texStorage1D(GL_TEXTURE_1D, 2, GL_RGBA8, 8);

        assertEquals(2, sink.createdSpecs.size());
        assertEquals(new TextureSpec(TextureDim.TEX_3D, 4, 4, 4, VK_FORMAT_R8G8B8A8_UNORM, 3, false),
                sink.createdSpecs.get(0));
        assertEquals(new TextureSpec(TextureDim.TEX_1D, 8, 1, 1, VK_FORMAT_R8G8B8A8_UNORM, 2, false),
                sink.createdSpecs.get(1));
        assertTrue(sink.textureSizes.isEmpty(),
                "storage for a 3D shape never creates a 2D table texture");
    }

    @Test
    void samplerParametersTravelToTheSink() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, texture);
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()));
        long sampledId = sink.createdSpecs.isEmpty() ? -1
                : sink.specsById.keySet().iterator().next();
        // GL's defaults were pushed at creation; the guest's changes follow.
        assertEquals(SamplerParams.DEFAULT, sink.samplerParamsById.get(sampledId));
        executor.texParameteri(GL_TEXTURE_3D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        executor.texParameteri(GL_TEXTURE_3D, GL_TEXTURE_WRAP_R, GL_CLAMP_TO_EDGE);
        SamplerParams pushed = sink.samplerParamsById.get(sampledId);
        assertEquals(new SamplerParams(true, false, false, false, 0x2901, 0x2901, GL_CLAMP_TO_EDGE),
                pushed);
        // The DSA form lands on the same record.
        executor.textureParameteri(texture, GL_TEXTURE_3D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        assertEquals(new SamplerParams(false, false, false, false, 0x2901, 0x2901, GL_CLAMP_TO_EDGE),
                sink.samplerParamsById.get(sampledId));
    }

    @Test
    void bindTextureUnitFilesATextureUnderItsOwnTarget() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int program = executor.createProgram();
        int vs = executor.createShader(0x8B31);
        executor.shaderSource(vs, """
                #version 120
                attribute vec2 position;
                void main() { gl_Position = vec4(position, 0.0, 1.0); }
                """);
        executor.attachShader(program, vs);
        int fs = executor.createShader(0x8B30);
        executor.shaderSource(fs, """
                #version 120
                uniform sampler3D volume;
                void main() { gl_FragColor = texture3D(volume, vec3(0.5)); }
                """);
        executor.attachShader(program, fs);
        executor.linkProgram(program);
        Assumptions.assumeTrue(executor.getProgrami(program, 0x8B82) == 1,
                "shader compiler unavailable or translator refused in this JVM");

        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_3D, texture);
        executor.texImage3D(GL_TEXTURE_3D, 0, GL_RGBA8, 2, 2, 2, 0, GL_RGBA, GL_UNSIGNED_BYTE,
                ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()));
        // The DSA bind at unit 1: filed under GL_TEXTURE_3D, the texture's own target -
        // filed under GL_TEXTURE_2D (the old seat) the draw below would resolve nothing.
        executor.bindTextureUnit(1, texture);
        executor.useProgram(program);
        executor.uniform1i(executor.getUniformLocation(program, "volume"), 1);

        int vao = executor.genVertexArrays();
        executor.bindVertexArray(vao);
        int buffer = executor.genBuffers();
        executor.bindBuffer(0x8892, buffer);
        ByteBuffer vertices = ByteBuffer.allocateDirect(3 * 2 * 4).order(ByteOrder.nativeOrder());
        vertices.asFloatBuffer().put(new float[] {-1f, -1f, 1f, -1f, 0f, 1f});
        executor.bufferData(0x8892, vertices, 0x88E4);
        executor.vertexAttribPointer(0, 2, 0x1406, false, 8, 0);
        executor.enableVertexAttribArray(0);
        executor.drawArrays(0x0004, 0, 3);

        assertEquals(1, sink.draws.size());
        long[] push = sink.samplerTexturePushes.get(sink.samplerTexturePushes.size() - 1);
        assertArrayEquals(new long[] {900L}, push);
    }

    @Test
    void copyTextureSubImage3DRefusesCounted() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        long before = DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);
        executor.copyTextureSubImage3D(texture, 0, 0, 0, 0, 0, 0, 4, 4);
        assertEquals(before + 1,
                DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "the 3D framebuffer copy is a counted refusal, not a silent no-op");
    }
}
