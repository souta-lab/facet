package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slab housing of the pack's resident images, pinned without a device
 * (the {@code FrameTargetSlabHousingTest} shape).
 * <p>
 * The pack's render targets were already housed in {@link PackAttachments}'
 * {@code TransientAttachmentSlab}, but the executor's own textures
 * ({@link PackTextures}: uploaded pack textures, the storage placeholder, the
 * centre-depth image) and the pack's custom images ({@link PackCustomImages})
 * each carried a dedicated device-memory allocation - the conformance audit's
 * deviation 3 against the plan's "no per-image allocation while running" rule.
 * They are now sub-allocations of a per-class slab, held for the owner's
 * lifetime (activation-scoped for textures, resize-scoped for custom images),
 * so a live image's range is never aliased. The owner seats are device-bound, so the
 * no-dedicated-allocation pins read the source so a dedicated route cannot reappear
 * silently (structural per AGENTS.md); the slab the owners bind through executes below
 * over a recording fake backing.
 */
class PackSlabHousingContractTest {

    @Test
    void packTexturesCarryNoDedicatedAllocationOrFree() throws IOException {
        String source = packTexturesSource();
        assertFalse(source.contains("vkAllocateMemory"),
                "no path in PackTextures allocates dedicated device memory");
        assertFalse(source.contains("vkFreeMemory"),
                "no path in PackTextures frees dedicated device memory - the slab is the owner's to close");
    }

    @Test
    void packTexturesBindThroughTheirOwnSlab() throws IOException {
        String source = packTexturesSource();
        assertTrue(source.contains("new TransientAttachmentSlab(context.device(), memoryType)"),
                "PackTextures owns a transient attachment slab on the context's device");
        assertTrue(source.contains("memoryTypeIndex(0xFFFFFFFF,"),
                "the slab's memory type is the device-local selection PackAttachments makes");
        String bind = methodSlice(source, "private void bindToSlab", 700);
        assertTrue(bind.contains("slab.acquire(requirements.size(), requirements.alignment())"),
                "the image's own requirements size the sub-allocation");
        assertTrue(bind.contains("owned.allocation.memory(), owned.allocation.offset()"),
                "the bind targets the memory of the slab segment the allocation was claimed from, at the claimed offset");
        String close = methodSlice(source, "public void close()", 1200);
        assertTrue(close.contains("slab.release(owned.allocation)"),
                "close hands every range back to the slab");
        assertTrue(close.contains("slab.close()"),
                "close closes the slab itself, freeing its backing segments");
    }

    @Test
    void customImagesCarryNoDedicatedAllocationOrFree() throws IOException {
        String source = packCustomImagesSource();
        assertFalse(source.contains("vkAllocateMemory"),
                "no path in PackCustomImages allocates dedicated device memory");
        assertFalse(source.contains("vkFreeMemory"),
                "no path in PackCustomImages frees dedicated device memory - the slab is the owner's to close");
    }

    @Test
    void customImagesClaimTheWholeSetBeforeBinding() throws IOException {
        String source = packCustomImagesSource();
        assertTrue(source.contains("new TransientAttachmentSlab(context.device(), memoryType)"),
                "PackCustomImages owns a transient attachment slab on the context's device");
        String resize = methodSlice(source, "void resize(VkCommandBuffer cmd", 2600);
        int sizing = resize.indexOf("slab.acquire(footprint, 1L)");
        assertTrue(sizing >= 0,
                "resize claims the whole set's footprint once up front so the slab grows before anything is live");
        int firstBind = resize.indexOf("bindImage(spec, owned)");
        assertTrue(firstBind > sizing,
                "the sizing claim lands before the first per-image bind, so no bind needs growth");
        String bind = methodSlice(source, "private void bindImage", 700);
        assertTrue(bind.contains("slab.acquire(owned.requirementSize, owned.requirementAlignment)"),
                "each image's own requirements size its sub-allocation");
        assertTrue(bind.contains("owned.allocation.memory(),"),
                "the bind targets the memory of the slab segment the allocation was claimed from");
        String close = methodSlice(source, "public void close()", 300);
        assertTrue(close.contains("slab.close()"),
                "close closes the slab itself, freeing its backing segments");
    }

    private static String packTexturesSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackTextures.java"));
    }

    private static String packCustomImagesSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackCustomImages.java"));
    }

    /** A slice of one method, from its signature, long enough to cover the lines this pin reads. */
    private static String methodSlice(String source, String signature, int length) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "cannot find " + signature);
        return source.substring(start, Math.min(source.length(), start + length));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static final class RecordingBacking
            implements org.soutalab.facet.vulkan.hal.TransientAttachmentSlab.Backing {
        final java.util.List<Long> allocations = new java.util.ArrayList<>();
        final java.util.List<Long> frees = new java.util.ArrayList<>();
        private long nextHandle = 1000L;

        @Override
        public long allocate(long bytes) {
            this.allocations.add(bytes);
            return this.nextHandle++;
        }

        @Override
        public void free(long handle) {
            this.frees.add(handle);
        }
    }

    @Test
    void theSlabSubAllocatesWithoutAliasingLiveRanges() {
        RecordingBacking backing = new RecordingBacking();
        org.soutalab.facet.vulkan.hal.TransientAttachmentSlab slab =
                new org.soutalab.facet.vulkan.hal.TransientAttachmentSlab(backing);
        var first = slab.acquire(4096, 256);
        var second = slab.acquire(8192, 256);
        assertEquals(1, backing.allocations.size(),
                "two resident images share one backing allocation - no per-image allocation");
        assertEquals(first.memory(), second.memory(),
                "both ranges live in the same slab segment");
        assertTrue(first.offset() + first.sizeBytes() <= second.offset()
                        || second.offset() + second.sizeBytes() <= first.offset(),
                "live ranges never alias");
        assertEquals(0, first.offset() % 256, "the first range honours its alignment");
        assertEquals(0, second.offset() % 256, "the second range honours its alignment");
        assertEquals(2, slab.liveAllocations(), "both acquisitions are live");
        slab.release(first);
        assertEquals(1, slab.liveAllocations(), "release hands one range back");
        slab.close();
        assertEquals(1, backing.frees.size(), "close frees the one backing segment");
        assertEquals(0, slab.liveAllocations(), "close leaves nothing live");
    }

    @Test
    void aReleasedRangeIsReusableAndBadRequestsRefuse() {
        RecordingBacking backing = new RecordingBacking();
        org.soutalab.facet.vulkan.hal.TransientAttachmentSlab slab =
                new org.soutalab.facet.vulkan.hal.TransientAttachmentSlab(backing);
        var first = slab.acquire(4096, 1);
        slab.release(first);
        var again = slab.acquire(4096, 1);
        assertEquals(first.offset(), again.offset(),
                "a released range serves the next acquisition");
        assertEquals(1, backing.allocations.size(),
                "reuse needs no new backing allocation");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> slab.acquire(0, 1), "a zero-size acquisition refuses");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> slab.acquire(16, 3), "a non-power-of-two alignment refuses");
        slab.close();
    }
}
