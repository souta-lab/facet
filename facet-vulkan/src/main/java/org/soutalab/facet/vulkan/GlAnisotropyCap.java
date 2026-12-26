package org.soutalab.facet.vulkan;

/**
 * The anisotropy cap GL queries answer, supplied from the Vulkan device's own
 * {@code VkPhysicalDeviceLimits.maxSamplerAnisotropy} and the samplerAnisotropy feature state
 * the logical device was actually created with.
 * <p>
 * The seat this closes: {@code GL_MAX_TEXTURE_MAX_ANISOTROPY} (0x84FF) was answered 1 at every
 * query seat (the capture router's scalar and float spellings, and the GL-less hint's own
 * fallback) from the days when no sampler path filtered anisotropically. The engine side has
 * since grown the real intake - the per-texture {@code GL_TEXTURE_MAX_ANISOTROPY_EXT} parameter
 * is recorded, resolved against the device and applied to samplers (BH-32) - but the cap answer
 * stayed 1, so a well-behaved mod that asks the cap before requesting never issues a request
 * above 1 and the path stays dead from the mod's side. The values answered here are the created
 * device's real facts, published once at device creation; nothing is invented per query.
 * <p>
 * The honesty rules are the value's whole content:
 * <ul>
 *   <li>No device has published yet (a query racing device creation, or the hint's window
 *   before the capture provider is installed): the answer is 1 - nothing can be sampled yet,
 *   so 1 promises nothing that is not already true.</li>
 *   <li>The created device does not carry the samplerAnisotropy feature: the answer is 1
 *   whatever the reported limit says, because no sampler on that device may filter
 *   anisotropically. The publish seat therefore reads the <em>enabled</em> feature bit of the
 *   device as created, not the physical device's supported bit: BH-32's enablement
 *   ({@code enabledFeatures.samplerAnisotropy(...)} in {@link VulkanContext}) runs above the
 *   publish call, so the composed answer states what the device will actually serve.</li>
 *   <li>Feature enabled: the answer is the device limit itself, floored at 1 (a limit at or
 *   below 1, or a NaN or infinite read, is no anisotropy to advertise - no sampler can serve
 *   a non-finite cap, and the integer spelling of infinity would saturate).</li>
 * </ul>
 * The class follows the {@link GlComputeLimits} publication shape: a volatile snapshot written
 * once from device creation, read by query routers that hold no device handle of their own.
 */
public final class GlAnisotropyCap {

    private record Snapshot(boolean featureEnabled, float maxAnisotropy) {
    }

    private static volatile Snapshot snapshot;

    private GlAnisotropyCap() {
    }

    /**
     * Publishes the created device's anisotropy facts. Called once from device creation with
     * the samplerAnisotropy bit of the device as created and that device's
     * {@code maxSamplerAnisotropy} limit.
     */
    public static void publish(boolean featureEnabled, float maxAnisotropy) {
        snapshot = new Snapshot(featureEnabled, maxAnisotropy);
    }

    /** Drops the published snapshot (device teardown symmetry, and tests). */
    static void unpublish() {
        snapshot = null;
    }

    /**
     * {@return the honest GL_MAX_TEXTURE_MAX_ANISOTROPY answer} - the published device limit
     * when the created device carries the feature, and 1 before any device publishes or on a
     * device without it.
     */
    public static float maxTextureMaxAnisotropy() {
        Snapshot current = snapshot;
        if (current == null || !current.featureEnabled()) {
            return 1.0f;
        }
        float limit = current.maxAnisotropy();
        return !Float.isFinite(limit) || limit < 1.0f ? 1.0f : limit;
    }

    /** {@return the integer spelling of the same answer} - one source, so the two spellings agree. */
    public static int maxTextureMaxAnisotropyInt() {
        return Math.round(maxTextureMaxAnisotropy());
    }
}
