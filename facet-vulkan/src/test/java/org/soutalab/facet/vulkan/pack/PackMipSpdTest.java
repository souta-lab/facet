package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK13;
import org.soutalab.facet.vulkan.shader.ModShaderCompiler;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Contract tests for {@link PackMipSpd} (C-1b Compute SPD mipmap generation):
 * verifies dispatch pass counts, GLSL storage-image format mapping, and real
 * shaderc SPIR-V compilation for every supported colour attachment format.
 */
class PackMipSpdTest {

    @Test
    void passCountCompressesTenSerialBlitsIntoThreeDispatches() {
        assertEquals(0, PackMipSpd.passCountFor(1));
        assertEquals(1, PackMipSpd.passCountFor(2));
        assertEquals(1, PackMipSpd.passCountFor(5));
        assertEquals(2, PackMipSpd.passCountFor(6));
        assertEquals(2, PackMipSpd.passCountFor(9));
        // 1280x720 has 11 mip levels (0..10 -> 10 generated levels): 3 SPD dispatches vs 10 BLORP blits.
        assertEquals(3, PackMipSpd.passCountFor(PackAttachments.mipLevelsFor(1280, 720)));
        // 1920x1080 has 11 mip levels -> 3 dispatches.
        assertEquals(3, PackMipSpd.passCountFor(PackAttachments.mipLevelsFor(1920, 1080)));
        // 3840x2160 has 12 mip levels -> 3 dispatches.
        assertEquals(3, PackMipSpd.passCountFor(PackAttachments.mipLevelsFor(3840, 2160)));
    }

    @Test
    void everySupportedColorFormatCompilesToValidComputeSpirv() {
        int[] formats = {
                VK13.VK_FORMAT_R8G8B8A8_UNORM,
                VK13.VK_FORMAT_B10G11R11_UFLOAT_PACK32,
                VK13.VK_FORMAT_R16G16B16A16_UNORM,
                VK13.VK_FORMAT_R16G16B16A16_SFLOAT,
                VK13.VK_FORMAT_R32G32B32A32_SFLOAT,
                VK13.VK_FORMAT_R16G16_UNORM,
                VK13.VK_FORMAT_R16G16_SFLOAT,
                VK13.VK_FORMAT_R32G32_SFLOAT,
                VK13.VK_FORMAT_R8_UNORM,
                VK13.VK_FORMAT_R16_SFLOAT,
                VK13.VK_FORMAT_R32_SFLOAT
        };
        for (int format : formats) {
            String qualifier = PackMipSpd.glslFormatQualifier(format);
            assertNotNull(qualifier, "expected GLSL format qualifier for VkFormat " + format);
            String glsl = PackMipSpd.shaderSource(qualifier);
            byte[] spirv = ModShaderCompiler.compileCompute(glsl);
            assertNotNull(spirv, "compute shader must compile for " + qualifier);
            assertTrue(spirv.length >= 20 && (spirv.length & 3) == 0,
                    "SPIR-V must be a valid word-aligned binary for " + qualifier);
        }
    }

    @Test
    void unsupportedOrDepthFormatsReturnNullForBlitFallback() {
        assertNull(PackMipSpd.glslFormatQualifier(VK13.VK_FORMAT_D32_SFLOAT));
        assertNull(PackMipSpd.glslFormatQualifier(VK13.VK_FORMAT_D24_UNORM_S8_UINT));
        assertNull(PackMipSpd.glslFormatQualifier(VK13.VK_FORMAT_UNDEFINED));
    }

    @Test
    void integratedGpuDisablesComputeSpdToPreserveCcsCompression() {
        // The driver id is pinned explicitly through the seam (issue #6435):
        // the one-arg form reads the live VulkanContext.driverId() static,
        // which any device-creating test earlier in the JVM fork can set.
        assertFalse(PackAttachments.shouldUseComputeSpdMip(VK13.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU, -1),
                "iGPU must not attach VK_IMAGE_USAGE_STORAGE_BIT for Compute SPD (disables Intel Gen9.5 CCS_E)");
        assertFalse(PackAttachments.shouldUseComputeSpdMip(VK13.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU,
                org.lwjgl.vulkan.KHRDriverProperties.VK_DRIVER_ID_MESA_RADV_KHR),
                "iGPU stays off Compute SPD regardless of the driver");
        assertTrue(PackAttachments.shouldUseComputeSpdMip(VK13.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU, -1),
                "dGPU with an unqueried driver id keeps Compute SPD mipmap generation enabled");
        assertTrue(PackAttachments.shouldUseComputeSpdMip(VK13.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU,
                org.lwjgl.vulkan.KHRDriverProperties.VK_DRIVER_ID_NVIDIA_PROPRIETARY_KHR),
                "dGPU on a non-RADV driver keeps Compute SPD mipmap generation enabled");
    }

    @Test
    void radvDiscreteGpuTakesBlitPathForComputeSpd() {
        assertFalse(PackAttachments.shouldUseComputeSpdMip(VK13.VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU,
                org.lwjgl.vulkan.KHRDriverProperties.VK_DRIVER_ID_MESA_RADV_KHR),
                "dGPU on Mesa RADV takes the blit path: the STORAGE bit taxes mipmapped colour targets (DCC loss)");
    }
}
