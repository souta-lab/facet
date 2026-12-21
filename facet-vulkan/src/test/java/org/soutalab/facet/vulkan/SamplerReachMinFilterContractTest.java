package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The title-screen panorama's sampler reach (2026-12-11): the cube faces record GL_NEAREST and the
 * 256x256 viewport texture records GL_LINEAR as their minification filters, which in GL sample the
 * base level only. The mirrors kept the default reach of 1, so the generated mip 1 was blended into
 * the menu background and it presented darker, desaturated and blurrier than vanilla. The reach the
 * recorded parameters justify is a pure function, driven here without a device.
 */
class SamplerReachMinFilterContractTest {

    @Test
    void aNonMipmapMinFilterForcesBaseLevelOnly() {
        assertEquals(0, VulkanGlTexture.desiredSamplerReach(1, true, false, -1, 9, -1, 0),
                "GL_NEAREST/GL_LINEAR minification reads level 0 only, whatever chain the mirror generated");
        assertEquals(0, VulkanGlTexture.desiredSamplerReach(4, true, true, 4, 11, -1, 0),
                "the non-mipmap filter wins over a recorded GL_TEXTURE_MAX_LEVEL");
    }

    @Test
    void aNonMipmapMinFilterSamplesTheRecordedBaseLevelOnly() {
        assertEquals(2, VulkanGlTexture.desiredSamplerReach(4, true, false, -1, 9, -1, 2),
                "GL_NEAREST with GL_TEXTURE_BASE_LEVEL 2 reads level 2 only, not level 0");
        assertEquals(1, VulkanGlTexture.desiredSamplerReach(4, true, true, 1, 9, -1, 2),
                "a recorded MAX_LEVEL below the base level caps the forced reach");
        assertEquals(2, VulkanGlTexture.desiredSamplerReach(4, true, false, -1, 3, -1, 5),
                "the forced reach never exceeds the levels the mirror image actually has");
        assertEquals(4, VulkanGlTexture.desiredSamplerReach(4, false, false, -1, 9, -1, 2),
                "a mipmap filter keeps the content reach; the base level floors the range instead");
    }

    @Test
    void aRecordedMaxLevelCapsTheReachAtTheGamesChain() {
        assertEquals(4, VulkanGlTexture.desiredSamplerReach(1, false, true, 4, 11, -1, 0),
                "the block atlas records MAX_LEVEL 4 and keeps exactly that reach");
        assertEquals(0, VulkanGlTexture.desiredSamplerReach(1, false, true, 0, 9, -1, 0),
                "a level-0-only allocation records MAX_LEVEL 0");
        assertEquals(2, VulkanGlTexture.desiredSamplerReach(1, false, true, 4, 3, -1, 0),
                "the reach never exceeds the levels the mirror image actually has");
    }

    @Test
    void aLaterMipmapFilterRestoresTheHeldReach() {
        assertEquals(1, VulkanGlTexture.desiredSamplerReach(0, false, false, -1, 9, 1, 0),
                "when the filter that forced 0 becomes a mipmap filter, the reach it held returns");
        assertEquals(4, VulkanGlTexture.desiredSamplerReach(0, false, true, 4, 11, 1, 0),
                "a recorded MAX_LEVEL is the restored reach when the game stated one");
        assertEquals(4, VulkanGlTexture.desiredSamplerReach(0, false, false, -1, 13, 4, 0),
                "the block atlas, whose MAX_LEVEL is not recorded, gets its own four levels back and not the default");
    }

    @Test
    void contentThatArrivesWhileTheFilterHoldsTheReachCountsLater() throws Exception {
        VulkanGlTexture texture = VulkanGlTexture.uncreatedForTest();
        set(texture, "mipLevels", 13);
        set(texture, "samplerMaxLod", 0);
        set(texture, "reachHeldByMinFilter", 1);
        // With no device a rebuild would throw: an animation upload must not raise the live sampler here.
        texture.forceSamplerReach(4);
        assertEquals(0, texture.samplerMaxLod(), "the game still asks for the base level only");
        texture.forceSamplerReach(2);
        Field held = VulkanGlTexture.class.getDeclaredField("reachHeldByMinFilter");
        held.setAccessible(true);
        assertEquals(4, held.getInt(texture), "the deepest content is what the next mipmap filter restores");
    }

    /**
     * The block atlas in a world: items and particles switch it to GL_NEAREST, terrain switches it back, several
     * times a frame. Driven through the production record and confirmation; with no device, any vkCreateSampler
     * or retire after the first pair exists would throw.
     */
    @Test
    void flippingBetweenTwoFiltersReusesBothSamplersAndKeepsTheReach() throws Exception {
        int name = 987_001;
        TextureParameterRecord record = VulkanTextureRegistry.captureStore().parameters();
        record.set(name, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST, "test");
        VulkanGlTexture texture = VulkanGlTexture.uncreatedForTest();
        set(texture, "mipLevels", 13);
        set(texture, "samplerMaxLod", 4);
        setBoolean(texture, "nearestFilter");
        setBoolean(texture, "nearestMinFilter");
        set(texture, "addressModeU", SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        set(texture, "addressModeV", SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        setLong(texture, "sampler", 40L);
        // The first switch builds the second sampler; stand in for that one build.
        setLong(texture, "spareSampler", 10L);
        Object current = config(texture);
        set(texture, "samplerMaxLod", 0);
        setObject(texture, "spareSamplerConfig", config(texture));
        set(texture, "samplerMaxLod", 4);
        assertEquals(current, config(texture));

        for (int frame = 0; frame < 3; frame++) {
            long keyBefore = texture.key();
            record.set(name, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST, "test");
            texture.confirmSamplerStateFromRecord(name);
            assertEquals(10L, texture.sampler());
            assertEquals(0, texture.samplerMaxLod());
            assertNotEquals(keyBefore, texture.key(), "a descriptor keyed on the other sampler is rewritten");

            record.set(name, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST_MIPMAP_LINEAR, "test");
            texture.confirmSamplerStateFromRecord(name);
            assertEquals(40L, texture.sampler());
            assertEquals(4, texture.samplerMaxLod(), "the game's own levels are readable again at once");
        }
    }

    private static Object config(VulkanGlTexture texture) throws Exception {
        var method = VulkanGlTexture.class.getDeclaredMethod("samplerConfig");
        method.setAccessible(true);
        return method.invoke(texture);
    }

    private static void setBoolean(VulkanGlTexture texture, String name) throws Exception {
        setObject(texture, name, true);
    }

    private static void setLong(VulkanGlTexture texture, String name, long value) throws Exception {
        setObject(texture, name, value);
    }

    private static void setObject(VulkanGlTexture texture, String name, Object value) throws Exception {
        Field field = VulkanGlTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(texture, value);
    }

    private static void set(VulkanGlTexture texture, String name, int value) throws Exception {
        Field field = VulkanGlTexture.class.getDeclaredField(name);
        field.setAccessible(true);
        field.setInt(texture, value);
    }

    @Test
    void nothingRecordedKeepsTheCurrentReach() {
        assertEquals(1, VulkanGlTexture.desiredSamplerReach(1, false, false, -1, 9, -1, 0),
                "a texture whose parameters were never recorded keeps its historical sampler");
        assertEquals(3, VulkanGlTexture.desiredSamplerReach(3, false, false, -1, 9, -1, 0),
                "a reach raised by game-written content is not lowered by silence");
    }
}
