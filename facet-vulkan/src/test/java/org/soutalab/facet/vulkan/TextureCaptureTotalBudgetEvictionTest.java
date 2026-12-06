package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the structural total-byte budget on {@link TextureCaptureStore}:
 * inserting many textures whose aggregate off-heap footprint exceeds
 * {@link TextureCaptureStore#MAX_TOTAL_CAPTURE_BYTES} must evict oldest entries so
 * resident bytes remain bounded instead of growing until OOM.
 */
final class TextureCaptureTotalBudgetEvictionTest {

    @Test
    void evictsOldestCapturesWhenTotalExceedsBudget() {
        TextureCaptureStore store = new TextureCaptureStore();
        store.clear();
        TextureUploadContext stub = new MinimalContext();

        // Each 1024x1024 RGBA8 capture is 4 MiB; 40 textures = 160 MiB > 128 MiB cap.
        for (int texId = 1; texId <= 40; texId++) {
            store.undefinedLevel(stub, texId, 0, 1024, 1024, 1);
        }

        long resident = store.textureCaptureBytes();
        assertTrue(resident <= TextureCaptureStore.MAX_TOTAL_CAPTURE_BYTES,
                "resident capture bytes (" + resident + ") must stay within budget ("
                        + TextureCaptureStore.MAX_TOTAL_CAPTURE_BYTES + ")");
        assertTrue(store.evictedCaptures() >= 8L,
                "at least 8 oldest 4 MiB captures must have been evicted, got " + store.evictedCaptures());
        assertTrue(store.evictedCaptureBytes() >= 32L * 1024L * 1024L,
                "evicted bytes should be >= 32 MiB, got " + store.evictedCaptureBytes());
    }

    private static final class MinimalContext implements TextureUploadContext {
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
