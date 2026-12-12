package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Hardening item 2 at the capture store: pending content is stamped with the lease it was
 * captured under and dropped on mismatch at replay.
 * <p>
 * The exposure is a delete that reaches the registry ({@code forgetTexture}, which ends the
 * capture lease) but not the stub's capture-delete seat: the previous owner's filed record and
 * patch backlog stay under the integer, and the recycled name's mirror would replay them as its
 * own pixels. These cases execute the filing and replay doors directly: same-lease replay still
 * works, lease-ended content is refused and counted at every door, a patch filed by the new
 * owner does not paste into the old owner's surface, and the delete-and-reallocate shape
 * (lease ends, the same id is uploaded again) replays the new upload.
 */
final class CaptureLeaseStampTest {

    private static final int NAME = 4242;

    private static TextureCaptureStore newStore() {
        TextureCaptureStore store = new TextureCaptureStore();
        store.clear();
        return store;
    }

    private static void fileWholeImage(TextureCaptureStore store, TextureUploadContext stub, int fill) {
        ByteBuffer pixels = MemoryUtil.memAlloc(8 * 8 * 4);
        try {
            MemoryUtil.memSet(MemoryUtil.memAddress(pixels), fill, 8 * 8 * 4L);
            store.texImagePixels(stub, "glTexImage2D", 0x0DE1, 0, 0x8058, 8, 8, 0, 0x1908, 0x1401,
                    MemoryUtil.memAddress(pixels));
        } finally {
            MemoryUtil.memFree(pixels);
        }
    }

    @Test
    void sameLeaseRecordReplaysAndLeaseEndedRecordIsDropped() {
        TextureCaptureStore store = newStore();
        TextureUploadContext stub = new MinimalContext();
        fileWholeImage(store, stub, 0x41);

        ByteBuffer replayed = store.textureUploadRgba8(NAME, 0, new int[2]);
        assertNotNull(replayed, "content captured under the current lease replays");
        assertEquals(0x41, replayed.get(0) & 0xFF, "the replayed bytes are the filed image");
        assertTrue(store.textureLevelHasGamePixels(NAME, 0), "the level claims its game pixels");
        assertEquals(0L, store.leaseStaleCapturesDropped(), "nothing stale was dropped");

        // The delete reaches the registry but not the capture seat: the lease ends, the record
        // stays filed, and the name is recycled for a different texture.
        store.endCaptureLease(NAME);

        assertNull(store.textureUploadRgba8(NAME, 0, new int[2]),
                "the previous owner's record must not fill the recycled name's mirror");
        assertNull(store.capture(NAME, 0), "the copy-image door refuses it too");
        assertTrue(!store.textureLevelHasGamePixels(NAME, 0),
                "stale content does not claim game pixels for the new lease");
        assertEquals(Long.MIN_VALUE, store.textureUploadSerial(NAME, 0),
                "no serial stands for content the new lease never wrote");
        assertTrue(store.facet$levelHasNothingToRead(NAME, 0),
                "the supply decision sees nothing to read, not the old owner's level");
        assertEquals(1L, store.leaseStaleCapturesDropped(),
                "the stale record was dropped once, at the first door that met it");
    }

    @Test
    void deleteAndReallocateReplaysTheNewUpload() {
        TextureCaptureStore store = newStore();
        TextureUploadContext stub = new MinimalContext();
        fileWholeImage(store, stub, 0x41);

        // TextureUtil's shape: the id is deleted inside the allocating call and the same id is
        // uploaded again for the same logical texture. The lease ends at the delete; the
        // re-upload files under the new lease and must replay.
        store.endCaptureLease(NAME);
        fileWholeImage(store, stub, 0x42);

        ByteBuffer replayed = store.textureUploadRgba8(NAME, 0, new int[2]);
        assertNotNull(replayed, "the re-upload under the new lease replays");
        assertEquals(0x42, replayed.get(0) & 0xFF, "the new owner's bytes, not the old owner's");
    }

    @Test
    void leaseEndedBacklogPatchesAreDroppedAtReplay() {
        TextureCaptureStore store = newStore();
        // A level past the capture budget, so its patches take the backlog the mirror replays
        // as region writes over several budgeted drains.
        store.texLevels().put(TextureCaptureStore.texLevelKey(NAME, 0),
                new int[] { 8192, 4096, 0x1908 });
        TextureUploadContext stub = new MinimalContext();
        store.fileTexturePatch(stub, NAME, 0, 0, 0, 16, 16, patch(16, 16, 0x11));
        store.fileTexturePatch(stub, NAME, 0, 16, 0, 16, 16, patch(16, 16, 0x22));
        assertEquals(2, store.texturePendingPatches(NAME, 0).size(),
                "same-lease backlog patches are pending replay");
        assertTrue(store.textureHasPendingPatches(NAME, 0), "the supply path sees the backlog");

        store.endCaptureLease(NAME);

        assertEquals(0, store.texturePendingPatches(NAME, 0).size(),
                "backlog captured before the delete does not replay onto the new lease");
        assertTrue(!store.textureHasPendingPatches(NAME, 0), "no backlog stands for the new lease");
        assertEquals(Long.MIN_VALUE, store.textureFiledContentHash(NAME, 0),
                "the filed hash refuses to name the previous owner's write sequence");
        assertEquals(2L, store.leaseStaleCapturesDropped(), "both stale patches were counted");
    }

    @Test
    void newOwnerPatchDoesNotPasteIntoTheOldSurface() {
        TextureCaptureStore store = newStore();
        TextureUploadContext stub = new MinimalContext();
        fileWholeImage(store, stub, 0x41);
        store.texLevels().put(TextureCaptureStore.texLevelKey(NAME, 0), new int[] { 8, 8, 0x1908 });

        store.endCaptureLease(NAME);
        // The recycled name's owner patches one quadrant. The old surface is stale: the patch
        // must land on a fresh undefined surface, not paste into the previous owner's pixels.
        store.fileTexturePatch(stub, NAME, 0, 4, 4, 4, 4, patch(4, 4, 0x42));

        ByteBuffer replayed = store.textureUploadRgba8(NAME, 0, new int[2]);
        assertNotNull(replayed, "the new owner's patch replays");
        assertEquals(0, replayed.get(0) & 0xFF,
                "outside the patch the level is undefined zeros, not the old owner's fill");
        int patched = (4 * 8 + 4) * 4;
        assertEquals(0x42, replayed.get(patched) & 0xFF, "inside the patch the new bytes stand");
    }

    /** A patch buffer the store takes ownership of, filled with one byte value. Not freed: the capture holds it. */
    private static ByteBuffer patch(int width, int height, int fill) {
        ByteBuffer buffer = MemoryUtil.memAlloc(width * height * 4);
        MemoryUtil.memSet(MemoryUtil.memAddress(buffer), fill, (long) width * height * 4L);
        return buffer;
    }

    private static final class MinimalContext implements TextureUploadContext {
        @Override public void recordExtent(int target, int level, int internal, int width, int height) {}
        @Override public int uploadTargetName(int target) { return NAME; }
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
