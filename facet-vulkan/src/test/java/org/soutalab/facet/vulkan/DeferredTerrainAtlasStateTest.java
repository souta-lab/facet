package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * A terrain pass handed to the frame worker is drawn while the client thread already draws the hand and
 * the HUD, and items turn the block atlas's mipmaps off. The pass must keep the atlas state it was queued
 * under, or leaves and distant ground lose their mipmaps for a frame.
 */
class DeferredTerrainAtlasStateTest {

    @Test
    void aQueuedPassKeepsTheReachTheAtlasHadThen() throws Exception {
        VulkanGlTexture atlas = TestInstances.allocate(VulkanGlTexture.class);
        set(atlas, "context", TestInstances.allocate(VulkanContext.class));
        set(atlas, "samplerMaxLod", 4);

        FullFrameRenderThread.Op pass = new FullFrameRenderThread.Op(FullFrameRenderThread.OP_LANE1_PASS);
        pass.captureAtlas(atlas, 0);
        set(atlas, "samplerMaxLod", 0);
        assertEquals(4, pass.atlasMaxLod, "an item drawn after the pass was queued must not change it");

        // The cutout layer is queued with the mipmaps off, and stays so when they come back on.
        FullFrameRenderThread.Op cutout = new FullFrameRenderThread.Op(FullFrameRenderThread.OP_LANE1_PASS);
        cutout.captureAtlas(atlas, 0);
        set(atlas, "samplerMaxLod", 4);
        assertEquals(0, cutout.atlasMaxLod, "a layer the game draws without mipmaps keeps none");
        assertEquals(SamplerAnisotropy.DISABLED, cutout.atlasAnisotropy);
    }

    /**
     * The game draws an item without mipmaps and turns them back on, but nothing looks the atlas up again
     * before the next terrain pass: the pass must see what the game set, not what the item left behind.
     */
    @Test
    void aPassAfterAnItemSeesTheMipmapsTheGameTurnedBackOn() throws Exception {
        int name = 987_301;
        TextureParameterRecord record = VulkanTextureRegistry.captureStore().parameters();
        record.set(name, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST, "test");
        VulkanGlTexture atlas = VulkanGlTexture.uncreatedForTest();
        set(atlas, "context", TestInstances.allocate(VulkanContext.class));
        set(atlas, "mipLevels", 13);
        set(atlas, "samplerMaxLod", 4);
        set(atlas, "nearestFilter", true);
        set(atlas, "nearestMinFilter", true);
        set(atlas, "addressModeU", SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        set(atlas, "addressModeV", SamplerWrapMode.VK_SAMPLER_ADDRESS_MODE_REPEAT);
        set(atlas, "sampler", 40L);
        // Both samplers exist, as they do once the first item was drawn.
        set(atlas, "spareSampler", 10L);
        set(atlas, "samplerMaxLod", 0);
        set(atlas, "spareSamplerConfig", config(atlas));
        set(atlas, "samplerMaxLod", 4);

        record.set(name, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST, "test");
        atlas.confirmSamplerStateFromRecord(name);
        assertEquals(0, atlas.samplerMaxLod(), "the item is drawn without mipmaps");
        record.set(name, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST_MIPMAP_LINEAR, "test");

        FullFrameRenderThread.Op pass = new FullFrameRenderThread.Op(FullFrameRenderThread.OP_LANE1_PASS);
        pass.captureAtlas(atlas, name);
        assertEquals(4, pass.atlasMaxLod, "the terrain has its mipmaps again");
    }

    private static Object config(VulkanGlTexture texture) throws Exception {
        java.lang.reflect.Method method = VulkanGlTexture.class.getDeclaredMethod("samplerConfig");
        method.setAccessible(true);
        return method.invoke(texture);
    }

    /** The replay records into a live command buffer, so its wiring is pinned by its source. */
    @Test
    void theReplayReadsOnlyTheCapturedState() throws IOException {
        String path = "src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
        Path file = Files.exists(Path.of(path)) ? Path.of(path) : Path.of("facet-vulkan", path);
        String adapter = Files.readString(file);
        assertFalse(adapter.contains("op.atlasTexture.samplerMaxLod()"), "the reach is the queued one");
        assertFalse(adapter.contains("op.atlasTexture.effectiveAnisotropy()"), "the anisotropy is the queued one");
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }
}
