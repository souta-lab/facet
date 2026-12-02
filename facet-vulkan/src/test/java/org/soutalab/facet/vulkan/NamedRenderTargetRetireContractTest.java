package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for R-243 / DS LIFETIME L-3: live replacement or removal of named
 * render targets must defer Vulkan handle destruction through {@link VulkanRetireQueue}
 * keyed to the owning device, never calling immediate {@code vkDestroy*} mid-frame.
 */
class NamedRenderTargetRetireContractTest {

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
