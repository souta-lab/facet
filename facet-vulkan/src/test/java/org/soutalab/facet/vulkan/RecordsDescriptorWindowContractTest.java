package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.soutalab.facet.vulkan.hal.LinearRingAllocator;
import org.soutalab.facet.vulkan.hal.RecordsRing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The records store's binding 0 descriptor shape, pinned by source reading in the house
 * style (see {@link BatchSinkPushReadWiringTest}): the descriptor write itself needs a
 * device, so what can run headless is the arithmetic in {@code InstanceDataStoreTest}
 * (window base + dynamic offset naming the slice) and this pin on the write's form.
 *
 * <p>The seat this guards: binding 0 was written at offset 0 with range VK_WHOLE_SIZE
 * while binds supply the slice's offset as the dynamic offset. That pairing is exactly
 * what VUID-vkCmdBindDescriptorSets-pDescriptorSets-06715 forbids - a WHOLE_SIZE range
 * resolves against the descriptor offset alone, so every bind past a slot's first slice
 * (dynamic offset 4194304 in the measured run, one full region) drew a validation ERROR.
 * The descriptor now names the slot's own window of the source's buffer - the source's
 * per-slot base and capacity - and the dynamic offset is the slice's offset within that
 * window, so base + dynamic offset names the same slice as before the change.
 *
 * <p>Execution half: the region-size clamp/override and the per-slot window allocator are
 * driven directly below (slices never leave the window the descriptor names). The source
 * pins are the structural remainder per AGENTS.md: the descriptor write itself is
 * device-bound code shape.
 */
class RecordsDescriptorWindowContractTest {

    private static final String STORE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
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
        return direct;
    }

    /** The records descriptor is never written with a WHOLE_SIZE range again. */
    @Test
    void recordsDescriptorNeverUsesWholeSize() throws IOException {
        String store = read(STORE);
        assertFalse(store.contains(".range(VK_WHOLE_SIZE)"),
                "a VK_WHOLE_SIZE range on the dynamic records binding reopens VUID-06715");
    }

    /** The write names the slot's window: the source's per-slot base and capacity. */
    @Test
    void recordsDescriptorNamesTheSlotWindow() throws IOException {
        String store = read(STORE);
        int write = store.indexOf("private void writeRecordsDescriptor");
        assertTrue(write >= 0, "writeRecordsDescriptor must exist");
        String body = store.substring(write, store.indexOf("\n    }", write));
        assertTrue(body.contains(".offset(this.ring.descriptorBase(slot))"),
                "the descriptor offset is the slot window's base");
        assertTrue(body.contains(".range(this.ring.slotCapacity(slot))"),
                "the descriptor range is the slot window's capacity");
    }

    /** The dynamic offset a bind supplies is the slice offset relative to that window. */
    @Test
    void dynamicOffsetIsRelativeToTheWindow() throws IOException {
        String store = read(STORE);
        assertTrue(store.contains("offset - this.ring.descriptorBase(this.currentSlot)"),
                "descriptorDynamicOffset must subtract the window base");
        assertTrue(store.contains("return slot * this.pool.slotCapacity(slot);"),
                "the dedicated source bases each slot's window at its region");
    }

    /**
     * The companion rule, VUID-vkCmdBindDescriptorSets-pDescriptorSets-01979: descriptor
     * offset + dynamic offset + range must stay within the buffer's size. On the dedicated
     * pool's last slot the window base and the full-region range alone reach the carved
     * end, so the pool's buffer must carry one uncarved tail region for the sum to fit
     * (the arithmetic itself is exercised in {@code InstanceDataStoreTest}).
     */
    @Test
    void dedicatedPoolBufferCarriesTheTailRegion() throws IOException {
        String ring = read(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/RecordsRing.java");
        assertTrue(ring.contains("regionBytes * (slots + 1L)"),
                "the records pool buffer must carry one tail region past the carved slots"
                        + " (VUID-01979)");
    }

    @Test
    void regionSizeClampAndOverrideStayInsideOneToEightMiB() throws Exception {
        java.lang.reflect.Method clamp = RecordsRing.class.getDeclaredMethod("clampRegionMiB", int.class);
        clamp.setAccessible(true);
        assertEquals(1, clamp.invoke(null, 0));
        assertEquals(1, clamp.invoke(null, -3));
        assertEquals(4, clamp.invoke(null, 4));
        assertEquals(8, clamp.invoke(null, 99));
        assertThrows(IllegalArgumentException.class, () -> new RecordsRing(null, 1024L));
        try {
            RecordsRing.setRegionBytesOverride(1L);
            if (org.soutalab.facet.core.FacetDebugFlags.probeString("facet.vulkan.recordsRingSlotMiB") == null) {
                assertEquals(1L << 20, RecordsRing.defaultRegionBytes());
                RecordsRing.setRegionBytesOverride(64L << 20);
                assertEquals(8L << 20, RecordsRing.defaultRegionBytes());
            }
        } finally {
            RecordsRing.setRegionBytesOverride(null);
        }
    }

    @Test
    void windowAllocatorSlicesNeverLeaveTheDescriptorWindow() {
        LinearRingAllocator window = new LinearRingAllocator(4096L);
        assertEquals(4096L, window.capacity());
        assertEquals(0L, window.alloc(1024L, 256L));
        assertEquals(1024L, window.alloc(100L, 256L));
        assertEquals(1280L, window.alloc(2816L, 256L), "exact fit to the window end is served");
        assertEquals(-1L, window.alloc(1L, 1L), "past the window is refused, never wrapped");
        assertEquals(4096L, window.used());
        assertEquals(4096L, window.highWater());
        window.reset();
        assertEquals(0L, window.used());
        assertEquals(0L, window.alloc(4096L, 1L), "after reset the whole window is reusable");
        assertThrows(IllegalArgumentException.class, () -> new LinearRingAllocator(0L));
        assertThrows(IllegalArgumentException.class, () -> window.alloc(0L, 1L));
        assertThrows(IllegalArgumentException.class, () -> window.alloc(1L, 0L));
    }
}
