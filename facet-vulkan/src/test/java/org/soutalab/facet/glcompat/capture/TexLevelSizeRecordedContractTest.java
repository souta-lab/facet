package org.soutalab.facet.glcompat.capture;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.CaptureUploadContext;
import org.soutalab.facet.vulkan.VulkanTextureRegistry;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A mip-level size query answers the recorded level, not a flat fallback.
 * <p>
 * The bound query answered only level 0, so a level-1 width query fell through to the caller's
 * fixed 256 fallback whatever the texture's real level 1 was, and the DSA float spelling wrote
 * zero unconditionally where its int twin answered the record. The uploads record every level
 * they specify; both spellings now read that record, and a level with no record still answers 0
 * so the bound caller's fallback seat is unchanged.
 */
class TexLevelSizeRecordedContractTest {

    private static final int GL_TEXTURE_WIDTH = 0x1000;
    private static final int GL_TEXTURE_HEIGHT = 0x1001;
    private static final int GL_TEXTURE_INTERNAL_FORMAT = 0x1003;
    private static final int TEXTURE = 0x5EED12;

    @Test
    void recordedMipLevelsAnswerTheirOwnSize() {
        var levels = VulkanTextureRegistry.captureStore().texLevels();
        long level0 = CaptureUploadContext.texLevelKey(TEXTURE, 0);
        long level1 = CaptureUploadContext.texLevelKey(TEXTURE, 1);
        long level2 = CaptureUploadContext.texLevelKey(TEXTURE, 2);
        levels.put(level0, new int[] {1024, 512, 0x1908});
        levels.put(level1, new int[] {512, 256, 0x1908});
        levels.put(level2, new int[] {256, 128, 0x1908});
        try {
            assertEquals(1024, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 0, GL_TEXTURE_WIDTH));
            assertEquals(512, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 1, GL_TEXTURE_WIDTH),
                    "level 1 is its own recorded size, not the 256 fallback");
            assertEquals(256, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 1, GL_TEXTURE_HEIGHT));
            assertEquals(256, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 2, GL_TEXTURE_WIDTH));
            assertEquals(128, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 2, GL_TEXTURE_HEIGHT));
            assertEquals(0, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 3, GL_TEXTURE_WIDTH),
                    "a level never specified has no record and invents none");
            assertEquals(0, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, 1, GL_TEXTURE_INTERNAL_FORMAT),
                    "internal format is not a size");
            assertEquals(0, DirectGlCaptureEntry.texLevelSizeNamed(TEXTURE, -1, GL_TEXTURE_WIDTH));
            assertEquals(0, DirectGlCaptureEntry.texLevelSizeNamed(0, 1, GL_TEXTURE_WIDTH));
            assertEquals(0, DirectGlCaptureEntry.texLevelSizeNamed(-TEXTURE, 1, GL_TEXTURE_WIDTH));
        } finally {
            levels.remove(level0);
            levels.remove(level1);
            levels.remove(level2);
        }
    }
}
