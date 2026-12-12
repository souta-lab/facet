package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Contract for #1396: the {@code -Dfacet.vulkan.vsync} override must actually take effect.
 * It was previously read only through {@code FacetDebugFlags.probeString}, which searches the
 * {@code -Dfacet.debug.probes} token list and never the direct system property, so a standalone
 * {@code -Dfacet.vulkan.vsync=false} was silently ignored. The production parse is exercised
 * here through its pure two-input form: the direct property wins, the probes token is the
 * fallback, and neither set means "whatever the game asked for" (null).
 */
class VulkanSwapchainVsyncOverrideTest {

    @Test
    @ResourceLock(Resources.SYSTEM_PROPERTIES)
    void standalonePropertyReachesProductionReader() {
        // Initialize the cached startup override before temporarily changing the property.
        VulkanSwapchain.vsyncRequested();
        String key = "facet.vulkan.vsync";
        String original = System.getProperty(key);
        try {
            System.setProperty(key, "false");
            assertEquals(Boolean.FALSE, VulkanSwapchain.parseVsyncOverride());
            System.setProperty(key, "true");
            assertEquals(Boolean.TRUE, VulkanSwapchain.parseVsyncOverride());
        } finally {
            if (original == null) {
                System.clearProperty(key);
            } else {
                System.setProperty(key, original);
            }
        }
    }

    @Test
    void directPropertyFalseForcesVsyncOff() {
        assertEquals(Boolean.FALSE, VulkanSwapchain.parseVsyncOverride("false", null));
        assertEquals(Boolean.FALSE, VulkanSwapchain.parseVsyncOverride("FALSE", null));
    }

    @Test
    void directPropertyTrueForcesVsyncOn() {
        assertEquals(Boolean.TRUE, VulkanSwapchain.parseVsyncOverride("true", null));
    }

    @Test
    void directPropertyWinsOverProbesToken() {
        assertEquals(Boolean.FALSE, VulkanSwapchain.parseVsyncOverride("false", "true"));
        assertEquals(Boolean.TRUE, VulkanSwapchain.parseVsyncOverride("true", "false"));
    }

    @Test
    void probesTokenStillWorksAsFallback() {
        // The spelling that worked before #1396 (facet.vulkan.vsync inside
        // -Dfacet.debug.probes) must keep working for existing leg args.
        assertEquals(Boolean.FALSE, VulkanSwapchain.parseVsyncOverride(null, "false"));
        assertEquals(Boolean.TRUE, VulkanSwapchain.parseVsyncOverride(null, "true"));
    }

    @Test
    void unsetMeansNoOverride() {
        assertNull(VulkanSwapchain.parseVsyncOverride(null, null));
    }
}
