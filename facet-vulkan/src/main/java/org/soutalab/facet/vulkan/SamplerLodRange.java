package org.soutalab.facet.vulkan;

/**
 * The one mapping from a recorded LOD range and bias to the {@code VkSamplerCreateInfo}
 * {@code minLod} / {@code maxLod} / {@code mipLodBias} triple that honours them.
 * <p>
 * The request is the values the game recorded in {@code GL_TEXTURE_MIN_LOD},
 * {@code GL_TEXTURE_MAX_LOD} and {@code GL_TEXTURE_LOD_BIAS} for a texture (see
 * {@code TextureParameterRecord}: the float side-record carries the exact fractional value).
 * GL's initial values are -1000, 1000 and 0. Every mirror sampler was built
 * with {@code minLod 0}, {@code maxLod} = the mirror's reach and bias 0 while the parameters
 * went unread, and the initial values - or unrecorded parameters, which the readers fold to
 * them - resolve to exactly that historical configuration.
 * <p>
 * The reach is the mirror's justified sampler reach ({@code samplerMaxLod}): the highest
 * level the mirror holds defined content for. The recorded range may only narrow it, never
 * widen it: a recorded {@code GL_TEXTURE_MAX_LOD} above the reach would read levels the
 * mirror does not hold, so it clamps to the reach; a recorded {@code GL_TEXTURE_MIN_LOD}
 * past the effective maximum clamps to that maximum, because Vulkan requires
 * {@code minLod <= maxLod} and a minimum beyond the reach would otherwise name an undefined
 * level. Negative LODs clamp to 0, the base level.
 * <p>
 * {@code GL_TEXTURE_BASE_LEVEL} names the first level sampling may read, and GL's LOD
 * (the recorded range included) is relative to it, while Vulkan's LOD is absolute
 * against the image view's level 0. The range therefore shifts by the base level -
 * {@code minLod} floors at the base level itself, so magnification and a shallow
 * minification read the base level and never a level below it - and the bias does
 * not shift, because the absolute LOD it is added to already counts from level 0.
 * A base level past the reach (a texture GL would call incomplete) clamps both ends
 * to the reach, the deepest level the mirror actually holds.
 * <p>
 * The bias is clamped to the device's {@code maxSamplerLodBias} (see
 * {@link VulkanContext#maxSamplerLodBias()}), as Vulkan requires; a limit that was never
 * read (0, or not a number) serves no bias at all, which is the historical value.
 */
public final class SamplerLodRange {

    /** {@code GL_TEXTURE_MIN_LOD}: the pname the minimum LOD is recorded under. */
    public static final int GL_TEXTURE_MIN_LOD = 0x813A;
    /** {@code GL_TEXTURE_MAX_LOD}: the pname the maximum LOD is recorded under. */
    public static final int GL_TEXTURE_MAX_LOD = 0x813B;
    /** {@code GL_TEXTURE_LOD_BIAS}: the pname the LOD bias is recorded under. */
    public static final int GL_TEXTURE_LOD_BIAS = 0x8501;
    /** {@code GL_TEXTURE_BASE_LEVEL}: the pname the base level is recorded under. */
    public static final int GL_TEXTURE_BASE_LEVEL = 0x813C;

    /** GL's initial {@code GL_TEXTURE_MIN_LOD}; resolves to minLod 0. */
    public static final float MIN_LOD_DEFAULT = -1000.0f;
    /** GL's initial {@code GL_TEXTURE_MAX_LOD}; resolves to maxLod = the reach. */
    public static final float MAX_LOD_DEFAULT = 1000.0f;
    /** GL's initial {@code GL_TEXTURE_LOD_BIAS}, and this engine's historical sampler bias. */
    public static final float LOD_BIAS_DEFAULT = 0.0f;
    /** GL's initial {@code GL_TEXTURE_BASE_LEVEL}; resolves to the historical range. */
    public static final int BASE_LEVEL_DEFAULT = 0;

    /**
     * The resolved sampler triple.
     *
     * @param minLod     the {@code minLod} the sampler is created with; never above {@code maxLod}
     * @param maxLod     the {@code maxLod} the sampler is created with; never above the reach
     * @param mipLodBias the {@code mipLodBias}, within the device's limit
     */
    public record Resolved(float minLod, float maxLod, float mipLodBias) {
    }

    private SamplerLodRange() {
    }

    /**
     * Resolves one request against the mirror's reach and the device's bias limit.
     *
     * @param reach            the mirror's justified sampler reach; negative is treated as 0
     * @param minLodRequest    the recorded {@code GL_TEXTURE_MIN_LOD}; NaN resolves to 0
     * @param maxLodRequest    the recorded {@code GL_TEXTURE_MAX_LOD}; NaN resolves to the reach
     * @param lodBiasRequest   the recorded {@code GL_TEXTURE_LOD_BIAS}; NaN resolves to 0
     * @param deviceMaxLodBias the device's {@code maxSamplerLodBias}; at or below 0 (or NaN)
     *                         serves no bias
     */
    public static Resolved resolve(int reach, float minLodRequest, float maxLodRequest, float lodBiasRequest,
            float deviceMaxLodBias) {
        return resolve(reach, minLodRequest, maxLodRequest, lodBiasRequest, deviceMaxLodBias,
                BASE_LEVEL_DEFAULT);
    }

    /**
     * Resolves one request with a recorded {@code GL_TEXTURE_BASE_LEVEL}: the range
     * shifts by the base level as the class doc states, everything else as above.
     *
     * @param baseLevel the recorded {@code GL_TEXTURE_BASE_LEVEL}; negative is treated as 0
     */
    public static Resolved resolve(int reach, float minLodRequest, float maxLodRequest, float lodBiasRequest,
            float deviceMaxLodBias, int baseLevel) {
        float reachLod = Math.max(reach, 0);
        float base = Math.max(baseLevel, 0);
        float maxLod = Float.isNaN(maxLodRequest) ? reachLod
                : Math.min(reachLod, base + Math.max(0.0f, maxLodRequest));
        float minLod = Float.isNaN(minLodRequest) ? Math.min(base, maxLod)
                : Math.min(base + Math.max(0.0f, minLodRequest), maxLod);
        float bias;
        if (Float.isNaN(lodBiasRequest) || !(deviceMaxLodBias > 0.0f)) {
            bias = LOD_BIAS_DEFAULT;
        } else {
            bias = Math.max(-deviceMaxLodBias, Math.min(deviceMaxLodBias, lodBiasRequest));
        }
        return new Resolved(minLod, maxLod, bias);
    }
}
