/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.features;

/**
 * The device seat's answer to "may a pack fragment module carry real
 * {@code OpTypeFloat 16} values here" (q-facet-v040-0388).
 *
 * <p>{@code SpirvFp16Convert} rewrites eligible FP32 arithmetic to FP16
 * types. A module declaring the {@code Float16} capability is only legal
 * on a device created with the {@code shaderFloat16} feature enabled
 * (VkPhysicalDeviceShaderFloat16Int8Features), the same VUID-08740 family
 * as the Int64 / clip-distance seats in {@code VulkanContext}. The context
 * queries and enables the feature at device creation and publishes the
 * answer here; the pack compiler seat reads it and falls back to the
 * decoration pass (or to no pass) when the answer is no. The default is
 * no, matching a compile that races device creation.
 */
public final class Fp16DeviceCap {

    private static volatile boolean shaderFloat16Enabled;

    private Fp16DeviceCap() {
    }

    /** Publishes the device-creation answer (called once per device). */
    public static void publish(boolean enabled) {
        shaderFloat16Enabled = enabled;
    }

    /** Whether the live device was created with shaderFloat16 enabled. */
    public static boolean shaderFloat16Enabled() {
        return shaderFloat16Enabled;
    }
}
