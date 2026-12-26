package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code PackCompilerCapabilities} is the frozen copy of a concrete device's
 * measured facts that the compiler seats trim clip/cull declarations and
 * gate GLSL versions against. A device may honestly report a clip/cull
 * limit of 0 (the feature bits beside the limits state that case), but no
 * device reports a negative limit or a non-positive GLSL version; those
 * shapes used to freeze and reach the trim/gate logic verbatim.
 */
class PackCompilerCapabilitiesFrozenEntryContractTest {

    private static PackCompilerCapabilities caps(int maxGlslVersion,
            int maxClipDistances, int maxCullDistances,
            int maxCombinedClipAndCullDistances) {
        return new PackCompilerCapabilities(
                true, true, true, true, false, true, maxGlslVersion,
                maxClipDistances, maxCullDistances,
                maxCombinedClipAndCullDistances, true, true);
    }

    @Test
    void negativeClipCullLimitsAreRefusedByName() {
        IllegalArgumentException clip = assertThrows(IllegalArgumentException.class,
                () -> caps(450, -1, 8, 8));
        assertTrue(clip.getMessage().contains("maxClipDistances"), clip.getMessage());
        IllegalArgumentException cull = assertThrows(IllegalArgumentException.class,
                () -> caps(450, 8, -1, 8));
        assertTrue(cull.getMessage().contains("maxCullDistances"), cull.getMessage());
        IllegalArgumentException combined = assertThrows(IllegalArgumentException.class,
                () -> caps(450, 8, 8, -1));
        assertTrue(combined.getMessage().contains("maxCombinedClipAndCullDistances"),
                combined.getMessage());
    }

    @Test
    void nonPositiveGlslVersionIsRefusedByName() {
        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
                () -> caps(0, 8, 8, 8));
        assertTrue(zero.getMessage().contains("maxGlslVersion"), zero.getMessage());
        assertThrows(IllegalArgumentException.class, () -> caps(-450, 8, 8, 8));
    }

    @Test
    void theCopyPathsRefuseTheSameShapes() {
        assertThrows(IllegalArgumentException.class,
                () -> PackCompilerCapabilities.DEFAULT_VULKAN_13.withClipCullLimits(-1, 8, 8));
        assertThrows(IllegalArgumentException.class,
                () -> PackCompilerCapabilities.forDevice(true, 8, 8, -1));
    }

    @Test
    void zeroLimitsAndTheFloorStillFreezeVerbatim() {
        PackCompilerCapabilities noClipCull = caps(450, 0, 0, 0);
        assertEquals(0, noClipCull.maxClipDistances());
        assertEquals(0, noClipCull.maxCullDistances());
        assertEquals(0, noClipCull.maxCombinedClipAndCullDistances());
        PackCompilerCapabilities floor = PackCompilerCapabilities.DEFAULT_VULKAN_13;
        assertEquals(450, floor.maxGlslVersion());
        assertEquals(8, floor.maxClipDistances());
        assertEquals(8, floor.maxCullDistances());
        assertEquals(8, floor.maxCombinedClipAndCullDistances());
        PackCompilerCapabilities device = PackCompilerCapabilities.forDevice(false, 4, 2, 6);
        assertEquals(4, device.maxClipDistances());
        assertEquals(2, device.maxCullDistances());
        assertEquals(6, device.maxCombinedClipAndCullDistances());
    }
}
