package org.soutalab.facet.vulkan;

/**
 * The general device limits the DirectGL converter's state queries answer, supplied from
 * the Vulkan device's own {@code VkPhysicalDeviceLimits} - the {@link GlComputeLimits}
 * publication pattern extended to the non-compute family.
 * <p>
 * The seat this closes: the converter's state tracker answered GL_MAX_TEXTURE_SIZE,
 * GL_MAX_TEXTURE_IMAGE_UNITS and GL_MAX_VERTEX_ATTRIBS with fixed claims (16384 / 32 /
 * 16) and answered the scalar form of GL_MAX_VIEWPORT_DIMS with the current viewport's
 * width, none of which was the device's value. The limits are published once at device
 * creation from the same {@code VkPhysicalDeviceProperties} read as the compute limits;
 * nothing is invented per query. The point-size family (R-239 A-6) rides the same
 * publication: the effective range and granularity the point-size queries answer, derived
 * at creation from pointSizeRange and the largePoints enable - the capture router reads
 * the same values through the context, so the two query stacks cannot disagree.
 * <p>
 * When no device has published yet (a query racing device creation or arriving after
 * teardown), the answers fall back to the Vulkan 1.0 core required minimum limits - the
 * floor every conformant device meets or exceeds, so a fallback can keep a probing caller
 * functional but can never promise more than any real device delivers.
 */
public final class GlDeviceLimits {

    // Vulkan 1.0 core required minimum limits: every conformant device reports at least these.
    private static final int FALLBACK_MAX_IMAGE_DIMENSION_2D = 4096;
    private static final int FALLBACK_MAX_VIEWPORT_DIMENSION = 4096;
    private static final int FALLBACK_MAX_VERTEX_INPUT_ATTRIBUTES = 16;
    private static final int FALLBACK_MAX_TEXTURE_IMAGE_UNITS = 16;

    private record Snapshot(int maxImageDimension2D, int maxViewportWidth, int maxViewportHeight,
                            int maxVertexInputAttributes, int maxTextureImageUnits,
                            float pointSizeRangeMin, float pointSizeRangeMax, float pointSizeGranularity,
                            float lineWidthMin, float lineWidthMax, boolean wideLinesEnabled) {
    }

    private static volatile Snapshot snapshot;

    private GlDeviceLimits() {
    }

    /**
     * Publishes the created device's general limits. Called once from device creation with
     * values read out of that device's {@code VkPhysicalDeviceLimits}: maxImageDimension2D,
     * the maxViewportDimensions pair, maxVertexInputAttributes,
     * maxPerStageDescriptorSampledImages (the per-stage sampled-image count
     * GL_MAX_TEXTURE_IMAGE_UNITS maps to). The point-size triple is the effective range and
     * granularity derived at creation (see {@link VulkanContext}): the device range with its
     * minimum lifted to 1.0 when largePoints is enabled, the collapsed [1.0, 1.0] when not.
     * The lineWidthRange pair and the wideLines flag are the same read's line half: the
     * device's range as reported, and whether the device was created with the wideLines
     * feature enabled.
     */
    public static void publish(int maxImageDimension2D, int maxViewportWidth, int maxViewportHeight,
                               int maxVertexInputAttributes, int maxTextureImageUnits,
                               float pointSizeRangeMin, float pointSizeRangeMax, float pointSizeGranularity,
                               float lineWidthMin, float lineWidthMax, boolean wideLinesEnabled) {
        requireRange("pointSizeRange", pointSizeRangeMin, pointSizeRangeMax);
        if (!Float.isFinite(pointSizeGranularity) || pointSizeGranularity < 0.0f) {
            throw new IllegalArgumentException(
                    "pointSizeGranularity must be finite and non-negative: " + pointSizeGranularity);
        }
        requireRange("lineWidthRange", lineWidthMin, lineWidthMax);
        snapshot = new Snapshot(clampUint(maxImageDimension2D), clampUint(maxViewportWidth),
                clampUint(maxViewportHeight), clampUint(maxVertexInputAttributes),
                clampUint(maxTextureImageUnits),
                pointSizeRangeMin, pointSizeRangeMax, pointSizeGranularity,
                lineWidthMin, lineWidthMax, wideLinesEnabled);
    }

    /** Drops the published snapshot (device teardown symmetry, and tests). */
    static void unpublish() {
        snapshot = null;
    }

    /** {@return the device's maxImageDimension2D, or the Vulkan floor when unpublished}. */
    public static int maxImageDimension2D() {
        Snapshot current = snapshot;
        return current != null ? current.maxImageDimension2D() : FALLBACK_MAX_IMAGE_DIMENSION_2D;
    }

    /** {@return the device's maxViewportDimensions[0], or the Vulkan floor when unpublished}. */
    public static int maxViewportWidth() {
        Snapshot current = snapshot;
        return current != null ? current.maxViewportWidth() : FALLBACK_MAX_VIEWPORT_DIMENSION;
    }

    /** {@return the device's maxViewportDimensions[1], or the Vulkan floor when unpublished}. */
    public static int maxViewportHeight() {
        Snapshot current = snapshot;
        return current != null ? current.maxViewportHeight() : FALLBACK_MAX_VIEWPORT_DIMENSION;
    }

    /** {@return the device's maxVertexInputAttributes, or the Vulkan floor when unpublished}. */
    public static int maxVertexInputAttributes() {
        Snapshot current = snapshot;
        return current != null ? current.maxVertexInputAttributes() : FALLBACK_MAX_VERTEX_INPUT_ATTRIBUTES;
    }

    /** {@return the device's per-stage sampled-image limit, or the Vulkan floor when unpublished}. */
    public static int maxTextureImageUnits() {
        Snapshot current = snapshot;
        return current != null ? current.maxTextureImageUnits() : FALLBACK_MAX_TEXTURE_IMAGE_UNITS;
    }

    /** {@return the effective point-size range minimum, or 1.0 when unpublished}. */
    public static float pointSizeRangeMin() {
        Snapshot current = snapshot;
        return current != null ? current.pointSizeRangeMin() : 1.0f;
    }

    /** {@return the effective point-size range maximum, or 1.0 when unpublished}. */
    public static float pointSizeRangeMax() {
        Snapshot current = snapshot;
        return current != null ? current.pointSizeRangeMax() : 1.0f;
    }

    /** {@return the device's point-size granularity, or 1.0 when unpublished}. */
    public static float pointSizeGranularity() {
        Snapshot current = snapshot;
        return current != null ? current.pointSizeGranularity() : 1.0f;
    }

    /** {@return whether the published device was created with the wideLines feature enabled}. */
    public static boolean wideLinesEnabled() {
        Snapshot current = snapshot;
        return current != null && current.wideLinesEnabled();
    }

    /**
     * {@return the smallest line width a draw may use}: the device's range minimum raised to
     * 1.0 - and exactly 1.0 while wideLines is disabled (or unpublished), when 1.0 is the
     * only width {@code vkCmdSetLineWidth} may be issued with.
     */
    public static float lineWidthMin() {
        Snapshot current = snapshot;
        return current != null && current.wideLinesEnabled()
                ? Math.max(1.0f, current.lineWidthMin()) : 1.0f;
    }

    /**
     * {@return the largest line width a draw may use}: the device's range maximum - and
     * exactly 1.0 while wideLines is disabled (or unpublished), when 1.0 is the only width
     * {@code vkCmdSetLineWidth} may be issued with.
     */
    public static float lineWidthMax() {
        Snapshot current = snapshot;
        return current != null && current.wideLinesEnabled() ? current.lineWidthMax() : 1.0f;
    }

    /**
     * {@return the width {@code vkCmdSetLineWidth} may be issued for a guest's requested
     * width}: exactly 1.0 while wideLines is disabled (the only width
     * VUID-vkCmdSetLineWidth-lineWidth-00788 allows there) and for non-finite or
     * non-positive requests; otherwise the request clamped into the effective range. The
     * clamp lives only here, at the issue seat's door: the state tracker's stored width
     * stays GL's unclamped value, so {@code glGetFloatv(GL_LINE_WIDTH)} is never rewritten
     * by the device's range.
     */
    public static float clampLineWidth(float requested) {
        Snapshot current = snapshot;
        return current == null ? 1.0f
                : clampLineWidth(requested, current.lineWidthMin(), current.lineWidthMax(),
                        current.wideLinesEnabled());
    }

    static float clampLineWidth(float requested, float deviceMin, float deviceMax,
                                boolean wideLinesEnabled) {
        if (!wideLinesEnabled || !Float.isFinite(requested) || requested <= 0.0f) {
            return 1.0f;
        }
        float lower = Math.max(1.0f, deviceMin);
        // A conformant device's range always contains 1.0; the max() keeps a pathological
        // range (max below the floor) from turning Math.clamp's min > max into a throw on
        // the render path.
        return Math.clamp(requested, lower, Math.max(lower, deviceMax));

    }

    /**
     * A published size range is answered to GL queries exactly as frozen, so it must be a
     * finite, positive, ordered pair; a refused publish leaves the previous snapshot (or
     * the Vulkan floor) answering instead of freezing a range no query can use.
     */
    private static void requireRange(String name, float min, float max) {
        if (!Float.isFinite(min) || !Float.isFinite(max) || min <= 0.0f || max < min) {
            throw new IllegalArgumentException(
                    name + " must be a finite positive ordered range: [" + min + ", " + max + "]");
        }
    }

    /** Vulkan limits are uint32; LWJGL hands them over as int bit patterns, so a value above 2^31-1 reads negative. */
    private static int clampUint(int value) {
        return value < 0 ? Integer.MAX_VALUE : value;
    }
}
