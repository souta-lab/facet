/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.shader.features;

/**
 * Honest Vulkan 1.3 hardware capabilities reported to shader pack preprocessing and feature-flag
 * evaluation (design V040-FINAL-PLAN section 2.3, interface 2).
 *
 * <p>Facet Vulkan 1.3 always supports compute shaders, SSBOs, image load/store and per-buffer
 * blending; tessellation defaults to false; geometry shaders reflect the physical device's actual
 * {@code VkPhysicalDeviceFeatures.geometryShader} bit.
 *
 * <p>The three clip/cull limits are the compiler seat's copy of the device facts the pipeline
 * factory's generation gate reads off {@code VulkanContext}: a compiled module whose declared
 * ClipDistance / CullDistance sizes exceed them is refused at generation time (the VUID 00710
 * shape), so the compiler trims a declaration to its proven-used size when reflection can prove
 * that is safe (see {@code SpirvClipCullTrim}). The defaults are the Vulkan specification's
 * required minimum limits - every conformant device reports at least 8 / 8 / 8 - so a module
 * trimmed against the defaults is valid on any device; {@link #withClipCullLimits} carries a
 * concrete device's larger limits when a caller has them.
 *
 * <p>The two clip/cull feature bits are the same copy for the gate's other half: a device
 * created without {@code shaderClipDistance} / {@code shaderCullDistance} cannot serve a module
 * that declares the matching capability at all, whatever the declared size (the VUID 08740
 * shape). The limits alone cannot state that fact - a device may report a limit of 0, and the
 * specification floor below carries 8s - so the bits travel beside the limits, and the compiler
 * seat drops a provably-unused declaration (member and capability together) for a disabled
 * feature instead of handing the gate a module it must refuse (measured on the Xiaomi 11T's
 * Mali-G77, which reports no native clip distances: BSL's shadow program declares
 * ClipDistance[1] it never accesses, and every pack frame failed at the gate -
 * FIX-ANDROID-TERRAIN7-2026-12-03). The defaults carry both bits set, matching the
 * pre-existing floor behaviour of a compile that races device creation.
 */
public record PackCompilerCapabilities(
        boolean supportsCompute,
        boolean supportsSSBO,
        boolean supportsImageLoadStore,
        boolean supportsBufferBlending,
        boolean supportsTesselation,
        boolean supportsGeometryShader,
        int maxGlslVersion,
        int maxClipDistances,
        int maxCullDistances,
        int maxCombinedClipAndCullDistances,
        boolean clipDistanceSupported,
        boolean cullDistanceSupported,
        boolean shaderFloat16Supported,
        int vendorId,
        boolean radvFp16Supported) {

    public PackCompilerCapabilities {
        // These are a concrete device's measured facts, frozen for the
        // compiler seats that trim clip/cull declarations and gate GLSL
        // versions against them. A device may honestly report a clip/cull
        // limit of 0 (the feature bits beside the limits state that case),
        // but no device reports a negative limit or a non-positive GLSL
        // version, so those shapes are a desynced publication and are
        // refused by name instead of reaching the trim/gate logic verbatim.
        if (maxGlslVersion <= 0) {
            throw new IllegalArgumentException(
                    "maxGlslVersion must be positive: " + maxGlslVersion);
        }
        if (maxClipDistances < 0) {
            throw new IllegalArgumentException(
                    "maxClipDistances must not be negative: " + maxClipDistances);
        }
        if (maxCullDistances < 0) {
            throw new IllegalArgumentException(
                    "maxCullDistances must not be negative: " + maxCullDistances);
        }
        if (maxCombinedClipAndCullDistances < 0) {
            throw new IllegalArgumentException(
                    "maxCombinedClipAndCullDistances must not be negative: "
                            + maxCombinedClipAndCullDistances);
        }
    }

    public static final int VENDOR_INTEL = 0x8086;
    public boolean isIntelGpu() { return vendorId == VENDOR_INTEL; }

    /** Backwards-compatible constructor for callers that do not specify {@code shaderFloat16Supported}. */
    public PackCompilerCapabilities(
            boolean supportsCompute,
            boolean supportsSSBO,
            boolean supportsImageLoadStore,
            boolean supportsBufferBlending,
            boolean supportsTesselation,
            boolean supportsGeometryShader,
            int maxGlslVersion,
            int maxClipDistances,
            int maxCullDistances,
            int maxCombinedClipAndCullDistances,
            boolean clipDistanceSupported,
            boolean cullDistanceSupported) {
        this(supportsCompute, supportsSSBO, supportsImageLoadStore, supportsBufferBlending,
                supportsTesselation, supportsGeometryShader, maxGlslVersion,
                maxClipDistances, maxCullDistances, maxCombinedClipAndCullDistances,
                clipDistanceSupported, cullDistanceSupported, false, 0, false);
    }

    /** Default Vulkan 1.3 capabilities (with geometry shaders enabled, optional FP16 off until device publishes). */
    public static final PackCompilerCapabilities DEFAULT_VULKAN_13 = new PackCompilerCapabilities(
            true, true, true, true, false, true, 450, 8, 8, 8, true, true, false, 0, false);

    /** Returns a copy with the physical device's measured geometry-shader support. */
    public static PackCompilerCapabilities forDevice(boolean geometryShaderSupported) {
        return new PackCompilerCapabilities(
                true, true, true, true, false, geometryShaderSupported, 450, 8, 8, 8, true, true, false, 0, false);
    }

    /**
     * Returns the capabilities of one concrete device: its measured geometry-shader
     * bit and its measured clip/cull limits, in one call (hunt H4-03).
     */
    public static PackCompilerCapabilities forDevice(boolean geometryShaderSupported,
            int maxClipDistances, int maxCullDistances, int maxCombinedClipAndCullDistances) {
        return forDevice(geometryShaderSupported)
                .withClipCullLimits(maxClipDistances, maxCullDistances, maxCombinedClipAndCullDistances);
    }

    /**
     * Returns the capabilities of one concrete device: its measured geometry-shader
     * bit, its measured clip/cull limits and its measured clip/cull feature bits,
     * in one call (the {@link #forDevice(boolean, int, int, int)} form plus the two
     * feature answers the disabled-feature declaration drop reads).
     */
    public static PackCompilerCapabilities forDevice(boolean geometryShaderSupported,
            int maxClipDistances, int maxCullDistances, int maxCombinedClipAndCullDistances,
            boolean clipDistanceSupported, boolean cullDistanceSupported) {
        return forDevice(geometryShaderSupported, maxClipDistances, maxCullDistances,
                maxCombinedClipAndCullDistances)
                .withClipCullFeatures(clipDistanceSupported, cullDistanceSupported);
    }

    /**
     * The created device's capabilities, published once at device creation (the
     * {@code GlComputeLimits.publish} pattern): compile seats with no device handle
     * of their own - the pack runtime's activation above all - read the real
     * device's answers here instead of silently compiling against the
     * specification floor (hunt H4-03: {@code ShaderPackRuntime.activate} passed
     * {@link #DEFAULT_VULKAN_13} unconditionally, so a device whose clip/cull
     * limits or geometry support differ from the defaults was compiled for a
     * machine it is not).
     */
    private static volatile PackCompilerCapabilities device;

    /** Publishes the created device's capabilities; {@code null} clears the publication. */
    public static void publishDevice(PackCompilerCapabilities capabilities) {
        device = capabilities;
    }

    /**
     * {@return the published device's capabilities}, or {@link #DEFAULT_VULKAN_13}
     * when no device has published yet (a compile racing device creation keeps the
     * floor every conformant device meets, so the fallback can never promise more
     * than any real device delivers).
     */
    public static PackCompilerCapabilities deviceOrDefault() {
        PackCompilerCapabilities current = device;
        return current == null ? DEFAULT_VULKAN_13 : current;
    }

    /** Returns a copy carrying one device's measured clip/cull limits. */
    public PackCompilerCapabilities withClipCullLimits(
            int maxClipDistances, int maxCullDistances, int maxCombinedClipAndCullDistances) {
        return new PackCompilerCapabilities(
                supportsCompute, supportsSSBO, supportsImageLoadStore, supportsBufferBlending,
                supportsTesselation, supportsGeometryShader, maxGlslVersion,
                maxClipDistances, maxCullDistances, maxCombinedClipAndCullDistances,
                clipDistanceSupported, cullDistanceSupported, shaderFloat16Supported, vendorId,
                radvFp16Supported);
    }

    /** Returns a copy carrying one device's measured clip/cull feature bits. */
    public PackCompilerCapabilities withClipCullFeatures(
            boolean clipDistanceSupported, boolean cullDistanceSupported) {
        return new PackCompilerCapabilities(
                supportsCompute, supportsSSBO, supportsImageLoadStore, supportsBufferBlending,
                supportsTesselation, supportsGeometryShader, maxGlslVersion,
                maxClipDistances, maxCullDistances, maxCombinedClipAndCullDistances,
                clipDistanceSupported, cullDistanceSupported, shaderFloat16Supported, vendorId,
                radvFp16Supported);
    }

    /** Returns a copy carrying one device's measured {@code shaderFloat16} feature bit and PCI vendor ID. */
    public PackCompilerCapabilities withShaderFloat16(boolean shaderFloat16Supported, int vendorId) {
        return new PackCompilerCapabilities(
                supportsCompute, supportsSSBO, supportsImageLoadStore, supportsBufferBlending,
                supportsTesselation, supportsGeometryShader, maxGlslVersion,
                maxClipDistances, maxCullDistances, maxCombinedClipAndCullDistances,
                clipDistanceSupported, cullDistanceSupported, shaderFloat16Supported, vendorId,
                radvFp16Supported);
    }

    /** Returns a copy carrying one device's measured {@code shaderFloat16} feature bit. */
    public PackCompilerCapabilities withShaderFloat16(boolean shaderFloat16Supported) {
        return withShaderFloat16(shaderFloat16Supported, vendorId);
    }

    /** Returns a copy carrying whether AMD RADV FP16 fullscreen lowering is enabled. */
    public PackCompilerCapabilities withRadvFp16(boolean radvFp16Supported) {
        return new PackCompilerCapabilities(
                supportsCompute, supportsSSBO, supportsImageLoadStore, supportsBufferBlending,
                supportsTesselation, supportsGeometryShader, maxGlslVersion,
                maxClipDistances, maxCullDistances, maxCombinedClipAndCullDistances,
                clipDistanceSupported, cullDistanceSupported, shaderFloat16Supported, vendorId,
                radvFp16Supported);
    }

    /** Active capabilities consulted by static {@link FeatureFlags} checks. */
    private static volatile PackCompilerCapabilities active = DEFAULT_VULKAN_13;

    public static PackCompilerCapabilities active() {
        return active;
    }

    public static void setActive(PackCompilerCapabilities capabilities) {
        active = capabilities == null ? DEFAULT_VULKAN_13 : capabilities;
    }
}
