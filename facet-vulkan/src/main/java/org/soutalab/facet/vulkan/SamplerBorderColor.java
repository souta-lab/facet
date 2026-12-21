package org.soutalab.facet.vulkan;

/**
 * The one mapping from a recorded {@code GL_TEXTURE_BORDER_COLOR} to the
 * {@code VkSamplerCreateInfo} border colour that honours it (#2760).
 * <p>
 * GL's initial border colour is transparent black (0, 0, 0, 0), which is also what every
 * sampler in this engine was built with while the parameter went unread, so a recorded
 * transparent black - and an unrecorded parameter, which the readers fold to it - resolves
 * to exactly the historical configuration: {@code VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK}
 * with no pNext chain. A non-black colour (the shadow-map style white border is the usual
 * case) needs {@code VK_EXT_custom_border_color}: the sampler then carries
 * {@code VK_BORDER_COLOR_FLOAT_CUSTOM_EXT} and a
 * {@code VkSamplerCustomBorderColorCreateInfoEXT} chain holding the colour. The extension
 * has no Vulkan 1.2 core form, so the device fact is the extension feature alone (see
 * {@link VulkanContext#customBorderColorEnabled()}).
 * <p>
 * A non-finite component (NaN or an infinity, which a recorded colour can carry even
 * though no GL colour means it) resolves to 0 before any of that is decided, so no
 * NaN or infinity reaches the sampler's custom colour chain and a colour with no
 * finite component is simply transparent black. The mirror seat compares and stores
 * the same sanitised components ({@link #finiteOrZero(float)}), because its raw
 * {@code !=} change detection would otherwise read a recorded NaN as changed on every
 * later parameter version bump and rebuild the sampler each time.
 * <p>
 * A request the device cannot serve is not silently dropped: the resolution says so
 * ({@link Resolved#wantedButUnsupported()}), and the seat that sees it counts the fact
 * through {@link #noteWantedButUnsupported()} so a run's census can show that a texture
 * asked for a border colour the device could not give. The fallback is the disclosed
 * transparent black such a sampler always bordered with.
 * <p>
 * The enum values are spelled as the spec's literals rather than LWJGL constants, so this
 * class (like {@link SamplerWrapMode} and {@link SamplerAnisotropy}) stays dependency-free
 * and its contract test runs without a device or native library.
 */
public final class SamplerBorderColor {

    /** {@code GL_TEXTURE_BORDER_COLOR}: the pname the colour is recorded under. */
    public static final int GL_TEXTURE_BORDER_COLOR = 0x1004;

    /** {@code VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK}: GL's initial colour, and the historical sampler value. */
    public static final int VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK = 0;
    /** {@code VK_BORDER_COLOR_FLOAT_CUSTOM_EXT}: the colour rides the sampler pNext chain. */
    public static final int VK_BORDER_COLOR_FLOAT_CUSTOM_EXT = 1000287003;

    /**
     * The resolved sampler border colour.
     *
     * @param borderColor          the {@code VkBorderColor} the sampler is created with;
     *                             {@link #VK_BORDER_COLOR_FLOAT_CUSTOM_EXT} only when
     *                             {@code custom} is set, transparent black otherwise
     * @param red                  the custom colour's red component; 0 unless custom
     * @param green                the custom colour's green component; 0 unless custom
     * @param blue                 the custom colour's blue component; 0 unless custom
     * @param alpha                the custom colour's alpha component; 0 unless custom
     * @param wantedButUnsupported the recorded colour was not transparent black but the
     *                             device was not created with custom border colour, so
     *                             the sampler borders transparent black instead
     */
    public record Resolved(int borderColor, float red, float green, float blue, float alpha,
            boolean wantedButUnsupported) {

        /** {@return whether the sampler carries a custom colour on its pNext chain}. */
        public boolean custom() {
            return this.borderColor == VK_BORDER_COLOR_FLOAT_CUSTOM_EXT;
        }
    }

    private static final Resolved TRANSPARENT_BLACK =
            new Resolved(VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK, 0.0f, 0.0f, 0.0f, 0.0f, false);
    private static final Resolved UNSUPPORTED =
            new Resolved(VK_BORDER_COLOR_FLOAT_TRANSPARENT_BLACK, 0.0f, 0.0f, 0.0f, 0.0f, true);

    private static final java.util.concurrent.atomic.AtomicLong WANTED_BUT_UNSUPPORTED =
            new java.util.concurrent.atomic.AtomicLong();

    private SamplerBorderColor() {
    }

    /**
     * Resolves one recorded colour against the device fact.
     *
     * @param red            the recorded red component; GL's initial value is 0
     * @param green          the recorded green component; GL's initial value is 0
     * @param blue           the recorded blue component; GL's initial value is 0
     * @param alpha          the recorded alpha component; GL's initial value is 0
     * @param featureEnabled whether the device was created with
     *                       {@code VK_EXT_custom_border_color} (both
     *                       {@code customBorderColors} and
     *                       {@code customBorderColorWithoutFormat}, so a sampler shared
     *                       across image formats needs no format of its own)
     */
    public static Resolved resolve(float red, float green, float blue, float alpha,
            boolean featureEnabled) {
        red = finiteOrZero(red);
        green = finiteOrZero(green);
        blue = finiteOrZero(blue);
        alpha = finiteOrZero(alpha);
        if (red == 0.0f && green == 0.0f && blue == 0.0f && alpha == 0.0f) {
            return TRANSPARENT_BLACK;
        }
        if (!featureEnabled) {
            return UNSUPPORTED;
        }
        return new Resolved(VK_BORDER_COLOR_FLOAT_CUSTOM_EXT, red, green, blue, alpha, false);
    }

    /**
     * {@return one recorded component as the sampler may hold it: itself when finite,
     * 0 when NaN or an infinity}. Shared with the mirror seat's change detection, which
     * must compare the colour {@link #resolve} will build, not the raw recording.
     */
    static float finiteOrZero(float component) {
        return Float.isFinite(component) ? component : 0.0f;
    }

    /** Counts one colour the device could not serve; read back by {@link #wantedButUnsupported()}. */
    public static void noteWantedButUnsupported() {
        WANTED_BUT_UNSUPPORTED.incrementAndGet();
    }

    /** {@return how many border colours the device could not serve in this process}. */
    public static long wantedButUnsupported() {
        return WANTED_BUT_UNSUPPORTED.get();
    }
}
