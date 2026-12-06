package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Pins the multi-level announced-patch skip in {@link TextureCaptureStore}:
 * {@code TextureUtil.uploadTextureMipmap} issues one {@code glTexSubImage2D} per mip level
 * (0..appliedLevels-1) after {@code announceAnimatedUpload} has already applied all of them
 * to the Vulkan mirror. Every armed level must skip its duplicate capture, and any
 * mismatched upload must disarm the remaining mask immediately.
 */
final class MultiLevelAnnouncedPatchSkipTest {

    @Test
    void skipsAllArmedMipLevelsInOrder() {
        TextureCaptureStore store = new TextureCaptureStore();
        store.clear();
        long before = TextureCaptureStore.facet$announcedCaptureSkips();

        TextureCaptureStore.facet$noteAnnouncedPatchLevels(5, 64, 128, 32, 32);
        for (int level = 0; level < 5; level++) {
            store.texSubImage(null, 0x0DE1 /* GL_TEXTURE_2D */, level,
                    64 >> level, 128 >> level, 32 >> level, 32 >> level,
                    0x80E1 /* GL_BGRA */, 0x8367 /* GL_UNSIGNED_INT_8_8_8_8_REV */, 0L);
        }

        assertEquals(before + 5L, TextureCaptureStore.facet$announcedCaptureSkips(),
                "all 5 armed mip levels should be skipped without falling through to capture");
    }

    @Test
    void mismatchDisarmsRemainingLevels() {
        TextureCaptureStore store = new TextureCaptureStore();
        store.clear();
        long before = TextureCaptureStore.facet$announcedCaptureSkips();

        TextureCaptureStore.facet$noteAnnouncedPatchLevels(5, 64, 128, 32, 32);
        // Level 0 matches and skips.
        store.texSubImage(null, 0x0DE1, 0, 64, 128, 32, 32, 0x80E1, 0x8367, 0L);
        assertEquals(before + 1L, TextureCaptureStore.facet$announcedCaptureSkips());

        // Mismatched coordinates disarm the remaining mask (null stub safe because target name lookup
        // only runs if pixels != 0 or we pass a proxy target? No, texSubImage checks proxy first, so
        // test with a minimal stub that returns 0 for uploadTargetName).
        TextureUploadContext noOpStub = new NoOpUploadContext();
        store.texSubImage(noOpStub, 0x0DE1, 1, 999, 999, 16, 16, 0x80E1, 0x8367, 0L);
        assertEquals(before + 1L, TextureCaptureStore.facet$announcedCaptureSkips(),
                "mismatched region must not skip");

        // Subsequent call that WOULD have matched level 2 must NOT skip because mask was disarmed.
        store.texSubImage(noOpStub, 0x0DE1, 2, 16, 32, 8, 8, 0x80E1, 0x8367, 0L);
        assertEquals(before + 1L, TextureCaptureStore.facet$announcedCaptureSkips(),
                "disarmed mask must not skip a later call");
    }

    @Test
    void singleLevelApiStillWorks() {
        TextureCaptureStore store = new TextureCaptureStore();
        store.clear();
        long before = TextureCaptureStore.facet$announcedCaptureSkips();

        TextureCaptureStore.facet$noteAnnouncedPatch(0, 16, 32, 16, 16);
        store.texSubImage(null, 0x0DE1, 0, 16, 32, 16, 16, 0x80E1, 0x8367, 0L);
        assertEquals(before + 1L, TextureCaptureStore.facet$announcedCaptureSkips());

        TextureUploadContext noOpStub = new NoOpUploadContext();
        store.texSubImage(noOpStub, 0x0DE1, 1, 8, 16, 8, 8, 0x80E1, 0x8367, 0L);
        assertEquals(before + 1L, TextureCaptureStore.facet$announcedCaptureSkips(),
                "single-level note must not arm level 1");
    }

    private static final class NoOpUploadContext implements TextureUploadContext {
        @Override public void recordExtent(int target, int level, int internal, int width, int height) {}
        @Override public int uploadTargetName(int target) { return 0; }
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
