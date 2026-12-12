package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code glReadPixels} with {@code GL_PIXEL_PACK_BUFFER} bound (converter-gaps lead 1a).
 * The capture layer used to refuse every such call by design (audit #360's blanket refusal),
 * so a mod reading frames into a PBO - ReplayMod's video-export capture is the measured one -
 * got an untouched buffer and black frames. The served form resolves the offset against the
 * bound buffer's recorded storage, the way {@code serveGetTexImage}'s pack form already did,
 * and the backend's capacity form carries the bound to the write seat.
 * <p>
 * The pixel write itself needs a live Vulkan host, so it is pinned in the source shape this
 * codebase uses for host-bound seats; the resolution arithmetic and the map-observes property
 * are driven directly here.
 */
class ReadPixelsPackBufferContractTest {

    // ---- the offset resolution (TextureCaptureStore.packReadbackCapacity) -------------------

    @Test
    void anOffsetAtTheStartLeavesTheWholeBuffer() {
        assertEquals(64L, TextureCaptureStore.packReadbackCapacity(64, 0L));
    }

    @Test
    void anOffsetLeavesExactlyWhatRemains() {
        assertEquals(48L, TextureCaptureStore.packReadbackCapacity(64, 16L));
        assertEquals(1L, TextureCaptureStore.packReadbackCapacity(64, 63L));
    }

    @Test
    void anOffsetAtOrPastTheRecordedEndCannotStartAWrite() {
        assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(64, 64L));
        assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(64, 65L));
        assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(64, Long.MAX_VALUE));
    }

    @Test
    void aNegativeOffsetOrAnEmptyBufferCannotStartAWrite() {
        assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(64, -1L));
        assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(0, 0L));
        assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(-8, 0L));
    }

    // ---- the write seat's bound (TextureCopyService.readPixelsFitsCapacity) -----------------

    @Test
    void aRectangleThatExactlyFitsTheCapacityIsServed() {
        assertTrue(TextureCopyService.readPixelsFitsCapacity(4, 4, 64L));
        assertTrue(TextureCopyService.readPixelsFitsCapacity(4, 4, Long.MAX_VALUE));
    }

    @Test
    void aRectangleOneByteOverTheCapacityIsRefused() {
        assertFalse(TextureCopyService.readPixelsFitsCapacity(4, 4, 63L));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(1, 1, 3L));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(1, 1, 0L));
    }

    @Test
    void aHugeRectangleCannotOverflowIntoAcceptance() {
        assertFalse(TextureCopyService.readPixelsFitsCapacity(
                Integer.MAX_VALUE, Integer.MAX_VALUE, Long.MAX_VALUE));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(0, 4, Long.MAX_VALUE));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(4, -1, Long.MAX_VALUE));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(4, 4, -1L));
    }

    // ---- bytes written at the resolved address are what a following map observes ------------

    @Test
    void aMapOfThePackBufferObservesBytesWrittenAtTheResolvedOffset() {
        int name = 0x5EED1;
        BufferStorageRecord record = BufferStorageRecord.current();
        try {
            record.bufferDataFor(name, 64L, 0L);
            ByteBuffer storage = GlsmBufferState.current().storage(name);
            // The serve's destination arithmetic: the storage's base plus the call's offset,
            // with the capacity the resolution hands the backend.
            long offset = 8L;
            assertEquals(56L, TextureCaptureStore.packReadbackCapacity(
                    record.logicalSizeOf(name, storage.capacity()), offset));
            long destination = MemoryUtil.memAddress(storage) + offset;
            for (int i = 0; i < 16; i++) {
                MemoryUtil.memPutByte(destination + i, (byte) (0xA0 + i));
            }
            GlsmBufferState.current().noteStorageWrite(name);
            long mapped = record.mapBufferFor(name, false, 0L, 0L, 0L);
            assertEquals(MemoryUtil.memAddress(storage), mapped, "the map returns the same storage");
            for (int i = 0; i < 16; i++) {
                assertEquals((byte) (0xA0 + i), MemoryUtil.memGetByte(mapped + offset + i),
                        "byte " + i + " written at the offset is read back through the map");
            }
            long rangeMapped = record.mapBufferFor(name, true, offset, 16L, 0L);
            assertEquals(mapped + offset, rangeMapped, "a range map starts at the same offset");
        } finally {
            record.forget(name);
            GlsmBufferState.current().removeStorage(name);
        }
    }


    @Test
    void capacityShrinksByExactlyTheOffsetForEveryBufferSize() {
        for (int size : new int[] {1, 2, 64, 1024, Integer.MAX_VALUE}) {
            assertEquals(size, TextureCaptureStore.packReadbackCapacity(size, 0L));
            if (size > 1) {
                assertEquals(size - 1L, TextureCaptureStore.packReadbackCapacity(size, 1L));
                assertEquals(1L, TextureCaptureStore.packReadbackCapacity(size, size - 1L));
            }
            assertEquals(-1L, TextureCaptureStore.packReadbackCapacity(size, size),
                    "an offset at the recorded end leaves no writable byte");
        }
    }

    @Test
    void fitsCapacityIsExactlyFourBytesPerPixel() {
        // The bound is floor(capacity / 4) pixels: a remainder of 1-3 bytes buys nothing.
        assertTrue(TextureCopyService.readPixelsFitsCapacity(1, 1, 7L));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(2, 1, 7L));
        assertTrue(TextureCopyService.readPixelsFitsCapacity(2, 1, 8L));
        assertTrue(TextureCopyService.readPixelsFitsCapacity(1920, 1080, 1920L * 1080L * 4L));
        assertFalse(TextureCopyService.readPixelsFitsCapacity(1920, 1080, 1920L * 1080L * 4L - 1L));
        assertTrue(TextureCopyService.readPixelsFitsCapacity(65536, 65536, Long.MAX_VALUE),
                "a large but representable rectangle still fits an unbounded capacity");
    }

    @Test
    void rectangleFitsRejectsOverflowAndOutOfImageRectangles() {
        assertTrue(TextureCopyService.rectangleFits(0, 0, 64, 64, 64, 64));
        assertTrue(TextureCopyService.rectangleFits(63, 63, 1, 1, 64, 64));
        assertFalse(TextureCopyService.rectangleFits(64, 0, 1, 1, 64, 64));
        assertFalse(TextureCopyService.rectangleFits(0, 0, 65, 1, 64, 64));
        assertFalse(TextureCopyService.rectangleFits(-1, 0, 1, 1, 64, 64));
        assertFalse(TextureCopyService.rectangleFits(0, 0, 0, 1, 64, 64));
        assertFalse(TextureCopyService.rectangleFits(
                Integer.MAX_VALUE, 0, Integer.MAX_VALUE, 1, Integer.MAX_VALUE, 1),
                "x + width must not overflow into acceptance");
        assertFalse(TextureCopyService.rectangleFits(0, 0, 1, 1, 0, 64));
    }

    // ---- the wiring, pinned in source shape (the write seat is host-bound) ------------------

    @Test
    void theCaptureServeResolvesThePackFormInsteadOfRefusingIt() throws IOException {
        String entry = source("facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java");
        assertTrue(entry.contains("serveReadPixelsIntoPackBuffer("),
                "the pack form has its own serve");
        assertFalse(entry.contains("pixelBufferRefusal(this.pixelPackBuffer"),
                "the blanket pack refusal is gone from the readPixels serve");
        assertTrue(entry.contains("TextureCaptureStore.packReadbackCapacity(logicalSize, offset)"),
                "the offset is resolved against the recorded size");
        assertTrue(entry.contains("MemoryUtil.memAddress(storage) + offset, capacity"),
                "the backend is called at the resolved address with the remaining capacity");
        assertTrue(entry.contains("GlsmBufferState.current().noteStorageWrite(this.pixelPackBuffer)"),
                "a served readback records the storage write, so adopted copies read as stale");
    }

    @Test
    void theBackendCarriesTheCapacityBoundToTheWriteSeat() throws IOException {
        String service = source("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java");
        assertTrue(service.contains("int format, int type, long address, long capacity)"),
                "the readback has a capacity form, like getTexImage's");
        assertTrue(service.contains("if (!readPixelsFitsCapacity(width, height, capacity))"),
                "an oversized rectangle is refused before any byte moves");
    }

    @Test
    void theExecutorFaceDelegatesAndServesThePackForm() throws IOException {
        String executor = source("facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlExecutor.java");
        assertFalse(executor.contains("pixel-pack-buffer readback unsupported"),
                "the hand-off overload no longer throws");
        assertTrue(executor.contains(
                        "this.runtime.framebufferController.readPixels(x, y, width, height, format, type, pixelBufferOffset)"),
                "the hand-off overload delegates to the framebuffer controller like its siblings");
        String controller = source("facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlFramebufferController.java");
        assertTrue(controller.contains("boundBuffers.get(GL_PIXEL_PACK_BUFFER)"),
                "the controller resolves the bound pack buffer");
        assertTrue(controller.contains("DirectGlRefusalCensus.note(TARGET_INCOMPATIBLE,"),
                "an unservable pack readback is a counted refusal, not a silent no-op");
    }

    private static String source(String repoRelative) throws IOException {
        return Files.readString(sourcePath(repoRelative));
    }

    private static Path sourcePath(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new AssertionError("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
