package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The captured-level assembly behind the {@code glGetTexImage} serve for plain sampled
 * textures (q-facet-v040-1378): the base capture blitted at its own offset, then the
 * not-yet-consumed backlog patches over it in write order, clipped to the level extent.
 * This is the read VoxelMap's block-colour table is built from - it binds the terrain
 * atlas and reads it back - so the assembly's pixel values, not its shape, are the
 * contract judged here.
 */
final class GetTexImageCaptureAssemblyTest {

    private static final int TEX = 4242;

    private static TextureCaptureStore newStore() {
        TextureCaptureStore store = new TextureCaptureStore();
        store.clear();
        return store;
    }

    /** Files one RGBA8 whole-level upload of {@code width}x{@code height} from the byte rows given. */
    private static void fileLevel(TextureCaptureStore store, TextureUploadContext stub,
                                  int width, int height, byte[] rgba) {
        ByteBuffer pixels = MemoryUtil.memAlloc(rgba.length);
        try {
            pixels.put(rgba).flip();
            store.texImagePixels(stub, "glTexImage2D", 0x0DE1, 0, 0x8058, width, height, 0,
                    0x1908, 0x1401, MemoryUtil.memAddress(pixels));
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    private static byte[] rgbaQuad(int r, int g, int b, int a) {
        return new byte[] { (byte) r, (byte) g, (byte) b, (byte) a };
    }

    @Test
    void aFiledLevelAssemblesToItsArgbPixels() {
        TextureCaptureStore store = newStore();
        TextureUploadContext stub = new MinimalContext();
        // 2x2, row-major RGBA: red, green / blue, white.
        byte[] rows = new byte[16];
        System.arraycopy(rgbaQuad(255, 0, 0, 255), 0, rows, 0, 4);
        System.arraycopy(rgbaQuad(0, 255, 0, 255), 0, rows, 4, 4);
        System.arraycopy(rgbaQuad(0, 0, 255, 255), 0, rows, 8, 4);
        System.arraycopy(rgbaQuad(255, 255, 255, 255), 0, rows, 12, 4);
        fileLevel(store, stub, 2, 2, rows);

        int[] pixels = TextureCopyService.assembleCapturedLevel(store, TEX, 0, 2, 2);
        assertEquals(0xFFFF0000, pixels[0], "top-left is the red upload pixel as ARGB");
        assertEquals(0xFF00FF00, pixels[1], "top-right is the green upload pixel as ARGB");
        assertEquals(0xFF0000FF, pixels[2], "bottom-left is the blue upload pixel as ARGB");
        assertEquals(0xFFFFFFFF, pixels[3], "bottom-right is the white upload pixel as ARGB");
    }

    @Test
    void anInPlacePatchRewritesItsOwnTexelsOnly() {
        TextureCaptureStore store = newStore();
        TextureUploadContext stub = new MinimalContext();
        byte[] rows = new byte[16];
        for (int i = 0; i < 4; i++) {
            System.arraycopy(rgbaQuad(10, 20, 30, 255), 0, rows, i * 4, 4);
        }
        fileLevel(store, stub, 2, 2, rows);

        ByteBuffer patch = MemoryUtil.memAlloc(4);
        try {
            patch.put(rgbaQuad(200, 100, 50, 255)).flip();
            store.fileTexturePatch(stub, TEX, 0, 1, 1, 1, 1, patch);
        } finally {
            MemoryUtil.memFree(patch);
        }

        int[] pixels = TextureCopyService.assembleCapturedLevel(store, TEX, 0, 2, 2);
        assertEquals(0xFF0A141E, pixels[0], "an unpatched texel keeps the base upload");
        assertEquals(0xFFC86432, pixels[3], "the patched texel carries the patch's colour");
    }

    @Test
    void aLevelNobodyFiledAssemblesToNull() {
        TextureCaptureStore store = newStore();
        assertNull(TextureCopyService.assembleCapturedLevel(store, TEX, 0, 2, 2),
                "no capture on file: the assembly refuses rather than inventing pixels");
    }

    private static final class MinimalContext implements TextureUploadContext {
        @Override public void recordExtent(int target, int level, int internal, int width, int height) {}
        @Override public int uploadTargetName(int target) { return TEX; }
        @Override public long putTexLevelKey(int name, int level) { return TextureCaptureStore.texLevelKey(name, level); }
        @Override public int pixelUnpackBuffer() { return 0; }
        @Override public void pixelUnpackBuffer(int buffer) {}
        @Override public java.nio.ByteBuffer pixelUnpackStorage() { return null; }
        @Override public int unpackAlignment() { return 4; }
        @Override public int unpackRowLength() { return 0; }
        @Override public int unpackSkipPixels() { return 0; }
        @Override public int unpackSkipRows() { return 0; }
        @Override public int logicalSizeOf(int bufferName, int capacity) { return capacity; }
        @Override public boolean countPboUploadLog() { return false; }
        @Override public boolean countPixelBufferRefusal() { return false; }
        @Override public void forgetTextureRecords(int name) {}
        @Override public void deleteTextureRecords(int name) {}
    }
}
