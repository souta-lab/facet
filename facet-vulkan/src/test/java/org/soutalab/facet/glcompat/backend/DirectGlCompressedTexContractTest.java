package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureDim;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureRegion;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.TextureSpec;

/**
 * The BC contract (R-356, design slices S4/S5 at the store boundary): a compressed
 * upload creates a BC sampled image in the format's own Vulkan shape and its blocks
 * pass through byte-for-byte - never converted, never expanded. A format outside
 * the BC table refuses counted, a short upload drops counted, the addressed form
 * reads through the pixel unpack buffer's shadow, and the sub-image form the
 * converter never had lands as a region of the same image.
 */
final class DirectGlCompressedTexContractTest {

    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_PIXEL_UNPACK_BUFFER = 0x88EC;
    private static final int GL_STREAM_DRAW = 0x88E0;
    private static final int GL_COMPRESSED_RGBA_S3TC_DXT1 = 0x83F1; // BC1_RGBA, 8-byte blocks
    private static final int GL_COMPRESSED_RGBA_S3TC_DXT5 = 0x83F3; // BC3, 16-byte blocks
    private static final int GL_COMPRESSED_RGBA_BPTC_UNORM = 0x8E8C; // BC7, 16-byte blocks
    private static final int GL_ETC2_RGBA = 0x9278; // not a BC format: refused
    private static final int VK_BC1_RGBA_UNORM = 133;
    private static final int VK_BC3_UNORM = 137;
    private static final int VK_BC7_UNORM = 145;

    private static ByteBuffer filled(int size, int seed) {
        ByteBuffer buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
        for (int i = 0; i < size; i++) {
            buffer.put((byte) (seed + i));
        }
        buffer.flip();
        return buffer;
    }

    @Test
    void theBcTableMapsEveryFamily() {
        assertEquals(VK_BC1_RGBA_UNORM,
                DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_S3TC_DXT1).vkFormat());
        assertEquals(8, DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_S3TC_DXT1).blockBytes());
        assertEquals(VK_BC3_UNORM,
                DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_S3TC_DXT5).vkFormat());
        assertEquals(16, DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_S3TC_DXT5).blockBytes());
        assertEquals(VK_BC7_UNORM,
                DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_BPTC_UNORM).vkFormat());
        assertEquals(null, DirectGlCompressedFormats.lookup(GL_ETC2_RGBA));
        // Block arithmetic: a 5x3 image in BC1 is 2x1 blocks of 8 bytes.
        assertEquals(16L, DirectGlCompressedFormats.expectedBytes(
                DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_S3TC_DXT1), 5, 3));
        assertEquals(8L, DirectGlCompressedFormats.expectedBytes(
                DirectGlCompressedFormats.lookup(GL_COMPRESSED_RGBA_S3TC_DXT1), 4, 4));
    }

    @Test
    void compressedTexImage2DCreatesABcImageAndPassesTheBlocksThrough() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        // 8x8 BC1: 2x2 blocks * 8 bytes = 32 bytes of block data.
        executor.compressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT1, 8, 8, 0,
                filled(32, 3));

        assertEquals(1, sink.createdSpecs.size());
        assertEquals(new TextureSpec(TextureDim.TEX_2D, 8, 8, 1, VK_BC1_RGBA_UNORM, 0, true),
                sink.createdSpecs.get(0));
        assertTrue(sink.textureWrites.isEmpty(), "compressed bytes never take the RGBA write seat");
        assertEquals(1, sink.regionUploads.size());
        DirectGlTexTestSink.RegionUpload upload = sink.regionUploads.get(0);
        assertEquals(new TextureRegion(0, 0, 0, 0, 8, 8, 1), upload.region());
        byte[] expected = new byte[32];
        for (int i = 0; i < expected.length; i++) {
            expected[i] = (byte) (3 + i);
        }
        assertArrayEquals(expected, upload.bytes(), "the blocks arrive byte-for-byte");
    }

    @Test
    void aNonBcFormatRefusesCountedAndCreatesNothing() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        long before = DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);
        executor.compressedTexImage2D(GL_TEXTURE_2D, 0, GL_ETC2_RGBA, 8, 8, 0, filled(32, 0));
        assertEquals(before + 1,
                DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE));
        assertTrue(sink.createdSpecs.isEmpty());
        assertTrue(sink.regionUploads.isEmpty());
    }

    @Test
    void aShortUploadDropsCounted() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        long before = DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);
        // 8x8 BC3 needs 64 bytes; 16 arrive.
        executor.compressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT5, 8, 8, 0,
                filled(16, 0));
        assertEquals(before + 1,
                DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "the image is created at its shape but the short content drops counted");
        assertEquals(1, sink.createdSpecs.size());
        assertTrue(sink.regionUploads.isEmpty());
    }

    @Test
    void compressedTexSubImage2DLandsAsARegion() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        executor.compressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT5, 8, 8, 0,
                filled(64, 0));
        // A 4x4 BC3 patch at block offset (4, 0): one block, 16 bytes.
        executor.compressedTexSubImage2D(GL_TEXTURE_2D, 0, 4, 0, 4, 4,
                GL_COMPRESSED_RGBA_S3TC_DXT5, filled(16, 40));

        assertEquals(2, sink.regionUploads.size());
        DirectGlTexTestSink.RegionUpload patch = sink.regionUploads.get(1);
        assertEquals(new TextureRegion(0, 4, 0, 0, 4, 4, 1), patch.region());
        assertEquals(16, patch.bytes().length);
        assertEquals((byte) 40, patch.bytes()[0]);
    }

    @Test
    void theAddressedFormReadsThroughThePixelUnpackBuffer() {
        DirectGlTexTestSink sink = new DirectGlTexTestSink();
        DirectGlExecutor executor = new DirectGlExecutor();
        executor.setSink(sink);
        int pbo = executor.genBuffers();
        executor.bindBuffer(GL_PIXEL_UNPACK_BUFFER, pbo);
        executor.bufferData(GL_PIXEL_UNPACK_BUFFER, filled(64, 7), GL_STREAM_DRAW);

        int texture = executor.genTextures();
        executor.bindTexture(GL_TEXTURE_2D, texture);
        // 8x8 BC1 = 32 bytes at PBO offset 16.
        executor.compressedTexImage2D(GL_TEXTURE_2D, 0, GL_COMPRESSED_RGBA_S3TC_DXT1, 8, 8, 0,
                32, 16L);

        assertEquals(1, sink.regionUploads.size());
        byte[] bytes = sink.regionUploads.get(0).bytes();
        assertEquals(32, bytes.length);
        assertEquals((byte) (7 + 16), bytes[0], "the upload starts at the PBO offset");
        assertEquals((byte) (7 + 16 + 31), bytes[31]);
    }
}
