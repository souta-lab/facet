package org.soutalab.facet.forge.terrain;

import java.io.IOException;
import net.minecraft.client.renderer.texture.PngSizeInfo;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.IResource;

/** The block atlas expects square frames, but double chests and several skulls use 2:1 entity skins. */
final class EntityBakeSprite extends TextureAtlasSprite {
    private boolean doubleRows;

    EntityBakeSprite(String name) {
        super(name);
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
