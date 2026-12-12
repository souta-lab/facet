package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass.RGBA8_UNORM;

class RawFramebufferRegistrationTest {
    @Test
    void recycledNameAndChangedColorCountCannotInheritAnOldAllocation() {
        var registry = new RawFramebufferRegistration();
        int[] extent = {64, 64};
        long empty = RenderTargetRegistry.rawTargetIdentity(7, 0, 0);
        long attached = RenderTargetRegistry.rawTargetIdentity(7, 42, 0);
        assertEquals(empty, registry.previousIdentity(7));
        registry.remember(7, attached, extent, null, RGBA8_UNORM, 1, 42, 0);
        assertEquals(attached, registry.previousIdentity(7));
        assertFalse(registry.needsAllocation(7, attached, extent, null, RGBA8_UNORM, 1, 42, 0));
        assertTrue(registry.needsAllocation(7, attached, extent, null, RGBA8_UNORM, 2, 42, 0));
        extent[0] = 128;
        assertTrue(registry.needsAllocation(7, attached, extent, null, RGBA8_UNORM, 1, 42, 0));
        registry.noteIdentity(7, empty);
        assertEquals(empty, registry.previousIdentity(7));
        registry.noteIdentity(7, attached);
        assertTrue(registry.needsAllocation(7, attached, new int[] {64, 64}, null, RGBA8_UNORM, 1, 42, 0));
        registry.forget(7);
        assertEquals(empty, registry.previousIdentity(7));
        assertTrue(registry.needsAllocation(7, attached, new int[] {64, 64}, null, RGBA8_UNORM, 1, 42, 0));
    }
}
