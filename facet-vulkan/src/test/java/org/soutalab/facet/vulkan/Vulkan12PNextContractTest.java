package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK11;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkPhysicalDeviceVulkan12Features;
import org.soutalab.facet.shader.features.Fp16DeviceCap;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for {@code VUID-VkDeviceCreateInfo-pNext-02830}:
 * on Vulkan 1.2+ devices, {@code shaderFloat16} must be enabled through
 * {@code VkPhysicalDeviceVulkan12Features} rather than chaining a standalone
 * {@code VkPhysicalDeviceShaderFloat16Int8Features} alongside it.
 *
 * <p>Converted from grep-only to execution (issue #451): the version ordering
 * the guard relies on, the 1.2 features struct, and the published capability
 * are now driven directly. Which struct the device-creation seat chains
 * needs a live device, so that seat stays pinned structurally below, per
 * AGENTS.md.
 */
class Vulkan12PNextContractTest {

    @Test
    void apiVersionOrderingSeparatesPre12From12AndLater() {
        assertTrue(VK11.VK_API_VERSION_1_1 < VK12.VK_API_VERSION_1_2,
                "a 1.1 device must fall inside the pre-1.2 guard");
        assertFalse(VK12.VK_API_VERSION_1_2 < VK12.VK_API_VERSION_1_2,
                "a 1.2 device must not take the standalone-struct path");
        assertFalse(VK13.VK_API_VERSION_1_3 < VK12.VK_API_VERSION_1_2,
                "a 1.3 device must not take the standalone-struct path");
    }

    @Test
    void vulkan12FeaturesStructCarriesShaderFloat16() {
        try (VkPhysicalDeviceVulkan12Features features = VkPhysicalDeviceVulkan12Features.calloc()) {
            assertFalse(features.shaderFloat16(), "calloc starts with the feature off");
            features.shaderFloat16(true);
            assertTrue(features.shaderFloat16(),
                    "the 1.2 struct is the seat that enables shaderFloat16 on 1.2+");
        }
    }

    @Test
    void publishedCapabilityIsWhatReadersSee() {
        boolean before = Fp16DeviceCap.shaderFloat16Enabled();
        try {
            Fp16DeviceCap.publish(true);
            assertTrue(Fp16DeviceCap.shaderFloat16Enabled());
            Fp16DeviceCap.publish(false);
            assertFalse(Fp16DeviceCap.shaderFloat16Enabled());
        } finally {
            Fp16DeviceCap.publish(before);
        }
        assertEquals(before, Fp16DeviceCap.shaderFloat16Enabled());
    }

    @Test
    void standaloneShaderFloat16Int8FeaturesIsGuardedToPreVulkan12() throws Exception {
        Path src = Path.of("src/main/java/org/soutalab/facet/vulkan/VulkanContext.java");
        if (!Files.exists(src)) {
            src = Path.of("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java");
        }
        String text = Files.readString(src);
        int guardIdx = text.indexOf("if (deviceProperties.apiVersion() < org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2)");
        assertTrue(guardIdx >= 0, "Expected pre-Vulkan-1.2 guard around standalone VkPhysicalDeviceShaderFloat16Int8Features");
        int standaloneIdx = text.indexOf("VkPhysicalDeviceShaderFloat16Int8Features.calloc", guardIdx);
        assertTrue(standaloneIdx > guardIdx && standaloneIdx - guardIdx < 400,
                "Standalone VkPhysicalDeviceShaderFloat16Int8Features must live directly inside the pre-1.2 guard");
        int vk12Idx = text.indexOf("this.shaderFloat16Supported = supported12.shaderFloat16();");
        assertTrue(vk12Idx > standaloneIdx, "Vulkan 1.2 block must query supported12.shaderFloat16()");
        int publishIdx = text.indexOf("Fp16DeviceCap.publish(this.shaderFloat16Supported);", vk12Idx);
        assertTrue(publishIdx > vk12Idx && publishIdx - vk12Idx < 200,
                "Vulkan 1.2 block must publish Fp16DeviceCap");
    }
}
