package org.soutalab.facet.forge.terrain;

import java.io.IOException;
import java.util.function.Function;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.PngSizeInfo;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** The block atlas expects square frames, but double chests and several skulls use 2:1 entity skins. */
final class EntityBakeSprite extends TextureAtlasSprite {
    private static final Logger LOGGER = LogManager.getLogger("FacetTerrain");
    private boolean doubleRows;

    EntityBakeSprite(String name) {
        super(name);
    }

    @Override
    public boolean hasCustomLoader(IResourceManager manager, ResourceLocation location) {
        return true;
    }

    @Override
    public boolean load(IResourceManager manager, ResourceLocation location,
                        Function<ResourceLocation, TextureAtlasSprite> lookup) {
        try {
            PngSizeInfo size = PngSizeInfo.makeFromResource(manager.getResource(location));
            try (IResource resource = manager.getResource(location)) {
                loadSprite(size, resource.getMetadata("animation") != null);
                loadSpriteFrames(resource,
                        Minecraft.getMinecraft().getTextureMapBlocks().getMipmapLevels() + 1);
            }
            return false;
        } catch (IOException | RuntimeException e) {
            LOGGER.debug("Unable to load entity bake sprite {}", location, e);
            return true;
        }
    }

    @Override
    public void loadSprite(PngSizeInfo size, boolean animated) throws IOException {
        doubleRows = !animated && size.pngWidth == 2L * size.pngHeight;
        // Ask vanilla to reset the sprite and reserve a square. Frame metadata still comes
        // from the resource, so animated packs retain their normal animation handling.
        super.loadSprite(size, animated || doubleRows);
    }

    @Override
    public void loadSpriteFrames(IResource resource, int mipLevels) throws IOException {
        super.loadSpriteFrames(resource, mipLevels);
        if (doubleRows) {
            int[][] frame = getFrameTextureData(0);
            frame[0] = squareSkin(frame[0], getIconWidth());
        }
    }

    // Preserve normalized model UVs and every texel, including transparent edge colors.
    static int[] squareSkin(int[] pixels, int width) throws IOException {
        if (width <= 0 || width % 2 != 0 || (long) width * width != 2L * pixels.length) {
            throw new IOException("Expected a 2:1 entity skin of width " + width);
        }
        int[] result = new int[Math.multiplyExact(width, width)];
        for (int y = 0; y < width; y++) {
            System.arraycopy(pixels, (y / 2) * width, result, y * width, width);
        }
        return result;
    }
}
