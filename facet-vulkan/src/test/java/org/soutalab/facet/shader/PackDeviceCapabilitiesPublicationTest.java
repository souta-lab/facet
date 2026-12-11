package org.soutalab.facet.shader;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The device-capabilities publication of hunt H4-03: the pack runtime's
 * activation compiled every pack against {@code DEFAULT_VULKAN_13} - the
 * specification floor - instead of the created device's measured facts, so
 * the clip/cull trim and the geometry-source gate ran on defaults that need
 * not be the device's. The device now publishes its capabilities once at
 * creation (the {@code GlComputeLimits} pattern) and the activation reads
 * them through {@link PackCompilerCapabilities#deviceOrDefault()}. The
 * publication is process-wide static state, so every test here clears it.
 *
 * <p>Structural seat: the production-seat wiring pin reads source text
 * because device creation/activation need a live device; that shape is the
 * contract there, per AGENTS.md. Publication semantics are executed.
 */
class PackDeviceCapabilitiesPublicationTest {

    @AfterEach
    void clearPublication() {
        PackCompilerCapabilities.publishDevice(null);
    }

    @Test
    void beforeAnyDevicePublishesTheFloorApplies() {
        PackCompilerCapabilities.publishDevice(null);
        assertSame(PackCompilerCapabilities.DEFAULT_VULKAN_13,
                PackCompilerCapabilities.deviceOrDefault());
    }

    @Test
    void aPublishedDeviceSuppliesItsMeasuredFacts() {
        PackCompilerCapabilities device = PackCompilerCapabilities.forDevice(false, 4, 2, 6);
        PackCompilerCapabilities.publishDevice(device);

        PackCompilerCapabilities read = PackCompilerCapabilities.deviceOrDefault();
        assertSame(device, read);
        assertFalse(read.supportsGeometryShader(),
                "a device without geometry shaders must not be compiled for as if it had them");
        assertEquals(4, read.maxClipDistances());
        assertEquals(2, read.maxCullDistances());
        assertEquals(6, read.maxCombinedClipAndCullDistances());
    }

    @Test
    void theDeviceFactoryKeepsTheVulkan13Baseline() {
        PackCompilerCapabilities device = PackCompilerCapabilities.forDevice(true, 8, 8, 8);
        assertTrue(device.supportsCompute());
        assertTrue(device.supportsSSBO());
        assertTrue(device.supportsImageLoadStore());
        assertTrue(device.supportsBufferBlending());
        assertFalse(device.supportsTesselation());
        assertEquals(450, device.maxGlslVersion());
        assertTrue(device.supportsGeometryShader());
    }

    @Test
    void republicationReplacesAndClearingRestoresTheFloor() {
        PackCompilerCapabilities first = PackCompilerCapabilities.forDevice(true, 8, 8, 8);
        PackCompilerCapabilities second = PackCompilerCapabilities.forDevice(false, 2, 2, 4);
        PackCompilerCapabilities.publishDevice(first);
        assertSame(first, PackCompilerCapabilities.deviceOrDefault());
        PackCompilerCapabilities.publishDevice(second);
        assertSame(second, PackCompilerCapabilities.deviceOrDefault(),
                "a recreated device republishes over the previous publication");
        PackCompilerCapabilities.publishDevice(null);
        assertSame(PackCompilerCapabilities.DEFAULT_VULKAN_13,
                PackCompilerCapabilities.deviceOrDefault());
    }

    @Test
    void theProductionSeatsAreWiredToThePublication() throws Exception {
        String runtime = source(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java");
        assertTrue(runtime.contains("PackCompilerCapabilities.deviceOrDefault()"),
                "the pack activation no longer reads the published device capabilities");
        assertFalse(runtime.contains("PackCompilerCapabilities.DEFAULT_VULKAN_13"),
                "the pack activation names the specification floor again (hunt H4-03)");

        String context = source(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java");
        assertTrue(context.contains("PackCompilerCapabilities.publishDevice("),
                "device creation no longer publishes its capabilities");
        assertTrue(context.contains("supportedFeatures.geometryShader()"),
                "the publication no longer carries the device's geometry-shader bit");
        assertTrue(context.contains("enabledFeatures.geometryShader(this.geometryShaderSupported)"),
                "the device no longer enables the geometry feature it publishes: a pack"
                        + " geometry module would be compiled for and then refused by the driver");
    }

    private static String source(String repoRelative) throws Exception {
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
}
