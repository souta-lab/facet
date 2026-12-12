package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for two architectural compliance fixes that eliminate dGPU Write-Combined (WC)
 * CPU read stalls on Lane 2:
 * <ol>
 *   <li>Retained geometry ({@link RetainedGeometryCache}: "No per-frame vertex copy") must bypass
 *       {@code facet$tryCaptureBatchGroup} so it is never read back from its GPU-resident buffer
 *       into the per-frame staging ring.</li>
 *   <li>{@link VulkanContext#facet$hostVisibleSlabs(int)} must prefer
 *       {@code VK_MEMORY_PROPERTY_HOST_CACHED_BIT} when selecting a {@code HOST_VISIBLE | HOST_COHERENT}
 *       memory type, avoiding uncached ReBAR/GTT WC slabs on dGPU (e.g. RADV RX 6400).</li>
 * </ol>
 * The memory-type selection is a pure function and is executed below; the two
 * wiring seats inside device-bound methods remain structural pins, documented
 * here per AGENTS.md.
 */
class RetainedZeroCopyAndCachedSlabTest {

    private static final int DEVICE_LOCAL = VK10.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT;
    private static final int HOST_VISIBLE = VK10.VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
    private static final int HOST_COHERENT = VK10.VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    private static final int HOST_CACHED = VK10.VK_MEMORY_PROPERTY_HOST_CACHED_BIT;

    @Test
    void prefersHostCachedOverWriteCombinedOnDgpuRebar() {
        // Typical RADV Navi24 ReBAR memory type table:
        // 0: DEVICE_LOCAL (VRAM)
        // 1: HOST_VISIBLE | HOST_COHERENT (GTT WC)
        // 2: DEVICE_LOCAL | HOST_VISIBLE | HOST_COHERENT (VRAM BAR WC)
        // 3: HOST_VISIBLE | HOST_COHERENT | HOST_CACHED (GTT cached)
        int[] types = {
                DEVICE_LOCAL,
                HOST_VISIBLE | HOST_COHERENT,
                DEVICE_LOCAL | HOST_VISIBLE | HOST_COHERENT,
                HOST_VISIBLE | HOST_COHERENT | HOST_CACHED
        };
        int selected = VulkanContext.selectMemoryTypeIndex(
                0b1111, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED);
        assertEquals(3, selected, "must pick HOST_CACHED type 3 instead of WC type 1 or 2");
    }

    @Test
    void fallsBackToUncachedHostCoherentWhenCachedUnavailable() {
        int[] types = {
                DEVICE_LOCAL,
                HOST_VISIBLE | HOST_COHERENT
        };
        int selected = VulkanContext.selectMemoryTypeIndex(
                0b11, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED);
        assertEquals(1, selected, "must fall back to bare HOST_VISIBLE | HOST_COHERENT when no cached type exists");
    }

    @Test
    void respectsAllowedTypeBitsMask() {
        int[] types = {
                HOST_VISIBLE | HOST_COHERENT,
                HOST_VISIBLE | HOST_COHERENT | HOST_CACHED
        };
        // Only bit 0 is allowed by VkMemoryRequirements.memoryTypeBits
        int selected = VulkanContext.selectMemoryTypeIndex(
                0b01, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED);
        assertEquals(0, selected, "must ignore disallowed memory type bits even if cached");
    }

    @Test
    void returnsNegativeOneWhenRequiredPropertiesAbsent() {
        int[] types = { DEVICE_LOCAL };
        int selected = VulkanContext.selectMemoryTypeIndex(
                0b1, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED);
        assertEquals(-1, selected);
    }

    @Test
    void batchEligibleRejectsRetainedGeometryGroups() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java"));
        int start = source.indexOf("boolean facet$batchEligible(ImmediateGroup group");
        int end = source.indexOf("static boolean facet$batchOrderFree(", start);
        assertTrue(start >= 0 && end > start, "facet$batchEligible method must exist");
        String body = source.substring(start, end);
        assertTrue(body.contains("group.geometryLease != null"),
                "facet$batchEligible must reject retained geometry groups so they draw directly without per-frame CPU readback/copy");
    }

    @Test
    void hostVisibleSlabsPrefersHostCachedMemoryType() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"));
        int start = source.indexOf("public SlabAllocator facet$hostVisibleSlabs(int memoryTypeBits)");
        int end = source.indexOf("return allocator;", start);
        assertTrue(start >= 0 && end > start, "facet$hostVisibleSlabs method must exist");
        String body = source.substring(start, end);
        assertTrue(body.contains("memoryTypeIndexPreferring(") && body.contains("VK_MEMORY_PROPERTY_HOST_CACHED_BIT"),
                "facet$hostVisibleSlabs must prefer VK_MEMORY_PROPERTY_HOST_CACHED_BIT");
    }

    @Test
    void recordsRingPrefersHostCachedMemoryType() throws IOException {
        // The records ring is written by the CPU in 256-byte pieces, one per group, and read by
        // the GPU once: on a ReBAR device the first host-visible coherent type is device-local,
        // so each record copy crossed PCIe into VRAM (InstanceDataStore.record ~12% of the title
        // screen's client thread, #1561). It makes the host-visible slabs' cached preference.
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/RecordsRing.java"));
        assertTrue(source.contains("memoryTypeIndexPreferring(")
                        && source.contains("VK_MEMORY_PROPERTY_HOST_CACHED_BIT"),
                "RecordsRing must prefer VK_MEMORY_PROPERTY_HOST_CACHED_BIT");
    }

    @Test
    void preferredTypeMustStillCarryEveryRequiredProperty() {
        int[] types = {
                HOST_CACHED,                                   // preferred but not required-complete
                HOST_VISIBLE,                                  // half the requirement
                HOST_VISIBLE | HOST_COHERENT,                  // fallback
                HOST_VISIBLE | HOST_COHERENT | HOST_CACHED     // desired
        };
        assertEquals(3, VulkanContext.selectMemoryTypeIndex(
                0b1111, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED));
        // Without the desired type, the earliest required-complete type is the fallback,
        // even though a later type carries the preferred bit alone.
        int[] noDesired = {HOST_VISIBLE | HOST_COHERENT, HOST_CACHED, HOST_VISIBLE | HOST_COHERENT};
        assertEquals(0, VulkanContext.selectMemoryTypeIndex(
                0b111, noDesired, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED));
    }

    @Test
    void firstDesiredTypeWinsAndExtraPropertiesDoNotDisqualify() {
        int[] types = {
                DEVICE_LOCAL | HOST_VISIBLE | HOST_COHERENT | HOST_CACHED,
                HOST_VISIBLE | HOST_COHERENT | HOST_CACHED
        };
        assertEquals(0, VulkanContext.selectMemoryTypeIndex(
                0b11, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED),
                "extra properties (device-local ReBAR) do not disqualify the first desired type");
        // No preference asked: the first required-complete type wins outright.
        assertEquals(0, VulkanContext.selectMemoryTypeIndex(
                0b11, types, HOST_VISIBLE | HOST_COHERENT, 0));
        // Empty table and empty mask both answer -1 rather than throwing.
        assertEquals(-1, VulkanContext.selectMemoryTypeIndex(
                0b11, new int[0], HOST_VISIBLE, HOST_CACHED));
        assertEquals(-1, VulkanContext.selectMemoryTypeIndex(
                0, types, HOST_VISIBLE | HOST_COHERENT, HOST_CACHED));
    }

    private static Path findRepoFile(String relative) {
        Path dir = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 6 && dir != null; i++) {
            Path candidate = dir.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("Could not locate " + relative);
    }
}
