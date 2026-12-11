package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for R-243 / DS LIFETIME L-3: live replacement or removal of named
 * render targets must defer Vulkan handle destruction through {@link VulkanRetireQueue}
 * keyed to the owning device, never calling immediate {@code vkDestroy*} mid-frame.
 *
 * <p>Converted from grep-only to execution (issue #451): the retire queue's
 * device-scoped deferral is now driven directly. The allocator seat itself
 * needs a live VkDevice, so which call sites hand entries to the queue is a
 * code-shape contract and stays pinned structurally below, per AGENTS.md.
 */
class NamedRenderTargetRetireContractTest {

    @Test
    void retiredDestructionIsDeferredUntilItsDeviceDrains() {
        long device = 0x5EED_0001L;
        AtomicInteger destroyed = new AtomicInteger();
        VulkanRetireQueue.retire(device, destroyed::incrementAndGet);
        assertEquals(0, destroyed.get(), "retire must defer, not destroy immediately");
        assertEquals(1, VulkanRetireQueue.flushFor(device));
        assertEquals(1, destroyed.get(), "the owning device's drain performs the destruction");
        assertEquals(0, VulkanRetireQueue.flushFor(device), "a drained queue stays drained");
    }

    @Test
    void anotherDevicesDrainLeavesEntriesQueued() {
        long owner = 0x5EED_0002L;
        long other = 0x5EED_0003L;
        AtomicInteger destroyed = new AtomicInteger();
        VulkanRetireQueue.retire(owner, destroyed::incrementAndGet);
        assertEquals(0, VulkanRetireQueue.flushFor(other),
                "a foreign device's drain must not run this device's destructions");
        assertEquals(0, destroyed.get());
        assertEquals(1, VulkanRetireQueue.flushFor(owner));
        assertEquals(1, destroyed.get());
    }

    @Test
    void dropForDiscardsWithoutDestroying() {
        long device = 0x5EED_0004L;
        AtomicInteger destroyed = new AtomicInteger();
        VulkanRetireQueue.retire(device, destroyed::incrementAndGet);
        VulkanRetireQueue.retire(device, destroyed::incrementAndGet);
        assertEquals(2, VulkanRetireQueue.dropFor(device));
        assertEquals(0, destroyed.get(), "dropped entries are counted, never executed");
        assertEquals(0, VulkanRetireQueue.flushFor(device));
    }

    @Test
    void liveReplacementAndRemovalUseDeviceBoundRetireQueue() throws Exception {
        String source = Files.readString(
                Path.of("src/main/java/org/soutalab/facet/vulkan/NamedRenderTargetAllocator.java"),
                StandardCharsets.UTF_8);
        assertTrue(source.contains("retireAllocation(entry.getValue());"),
                "removed named targets in ensureAllocated must retire via retireAllocation");
        assertTrue(source.contains("retireAllocation(current);"),
                "resized/replaced named targets in ensureAllocated must retire via retireAllocation");
        assertTrue(source.contains("VulkanRetireQueue.retire(device.address(),"),
                "retireAllocation must key the retire entry to the owning VkDevice address");
    }
}
