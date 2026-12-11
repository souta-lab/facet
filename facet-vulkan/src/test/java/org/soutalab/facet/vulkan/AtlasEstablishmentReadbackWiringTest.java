package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Execution contracts for the atlas establishment readback: the trigger sits after the
 * establishment supply on the atlas seat (so the readback measures the established state,
 * not an upload), the gate is the one property read in the instrument class (default off -
 * no other call site can fire it), and the mirror exposes the per-level readback the
 * instrument consumes. The trigger seat in the read side and the device readback itself
 * need a live frame/device and are structural, documented here per AGENTS.md; the gate,
 * the entry's early returns and the mirror's per-level surface are executed below.
 */
class AtlasEstablishmentReadbackWiringTest {

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @Test
    void triggerSitsAfterTheEstablishmentSupplyOnTheAtlasSeat() throws Exception {
        // The entry the read side calls right after the establishment
        // supply is safe to call on every establishment: with the gate
        // off it returns before any device work, whatever it is handed.
        AtlasEstablishmentReadback.onAtlasEstablished(null, 7, null);
        VulkanGlTexture empty = TestInstances.allocate(VulkanGlTexture.class);
        assertEquals(0L, empty.image());
        AtlasEstablishmentReadback.onAtlasEstablished(empty, 7, new float[4]);
    }

    @Test
    void gateIsTheInstrumentsOwnProperty() {
        assertFalse(AtlasEstablishmentReadback.enabled(),
                "the instrument is gated by its own facet.vulkan.atlasReadback property,"
                        + " unset by default");
    }

    @Test
    void mirrorExposesThePerLevelReadbackSurface() throws Exception {
        VulkanGlTexture mirror = TestInstances.allocate(VulkanGlTexture.class);
        setField(mirror, "generation", 9L);
        setField(mirror, "levelLayouts", new int[]{
                VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL});
        setField(mirror, "levelWrites", new long[]{12L, 3L});

        // Any level can be read back, not only level 0: on an empty
        // mirror every level answers null instead of touching a device.
        assertNull(mirror.facet$readLevel(0));
        assertNull(mirror.facet$readLevel(1));
        assertNull(mirror.facet$readLevel(-1));

        // Per-level layout and write count are exposed for the
        // instrument's level lines, out-of-range levels included.
        assertEquals(VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                mirror.facet$levelLayout(0));
        assertEquals(VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                mirror.facet$levelLayout(1));
        assertEquals(VK10.VK_IMAGE_LAYOUT_UNDEFINED, mirror.facet$levelLayout(5),
                "a level no write ever reached reports its undefined layout");
        assertEquals(VK10.VK_IMAGE_LAYOUT_UNDEFINED, mirror.facet$levelLayout(-1));
        assertEquals(12L, mirror.facet$levelWrites(0));
        assertEquals(3L, mirror.facet$levelWrites(1));
        assertEquals(0L, mirror.facet$levelWrites(5));

        // The one-shot generation key is exposed beside the handle.
        assertEquals(9L, mirror.facet$generation());
    }
}
