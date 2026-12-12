package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.soutalab.facet.core.geometry.PackedAxisQuad;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Assigns each atlas sprite its bindless texture-table index and its atlas cell origin (the
 * {@code PackedAxisQuad} cell fields, in 16-pixel cells). Indices are handed out sequentially
 * in first-seen order and are stable for the lifetime of the instance; the terrain HAL builds
 * its texture table in this same order. When no atlas size has been set, cells resolve to
 * (0, 0) - the index still identifies the sprite, and cell addressing is the atlas path's
 * refinement.
 */
public final class AtlasSpriteIndex {
    private final Map<TextureAtlasSprite, Integer> indices = new IdentityHashMap<>();
    private final Map<TextureAtlasSprite, Integer> cells = new IdentityHashMap<>();
    private final java.util.List<TextureAtlasSprite> byIndex = new java.util.ArrayList<>();
    private volatile boolean[] opaqueByIndex = new boolean[0];
    private int atlasWidthPx;
    private int atlasHeightPx;
    private int nextIndex;

    /** Records the block atlas' pixel size, from which sprite cells are computed. */
    public synchronized void setAtlasSize(int widthPx, int heightPx) {
        this.atlasWidthPx = widthPx;
        this.atlasHeightPx = heightPx;
        cells.clear();
    }

    public synchronized int indexFor(TextureAtlasSprite sprite) {
        if (sprite == null) {
            return 0;
        }
        Integer existing = indices.get(sprite);
        if (existing != null) {
            return existing;
        }
        int index = ++nextIndex;
        indices.put(sprite, index);
        while (byIndex.size() <= index) {
            byIndex.add(null);
        }
        byIndex.set(index, sprite);
        boolean opaque = computeSpriteOpaque(sprite);
        boolean[] table = opaqueByIndex;
        if (index >= table.length) {
            boolean[] grown = java.util.Arrays.copyOf(table, Math.max(index + 1, Math.max(64, table.length * 2)));
            grown[index] = opaque;
            opaqueByIndex = grown;
        } else {
            table[index] = opaque;
        }
        return index;
    }

    public boolean isOpaque(int textureIndex) {
        boolean[] table = opaqueByIndex;
        return textureIndex > 0 && textureIndex < table.length && table[textureIndex];
    }

    static boolean computeSpriteOpaque(TextureAtlasSprite sprite) {
        if (sprite == null) return false;
        if (sprite instanceof org.soutalab.facet.forge.util.SpriteTransparencyLevel.Holder holder) {
            org.soutalab.facet.forge.util.SpriteTransparencyLevel level = holder.embeddium$getTransparencyLevel();
            if (level == org.soutalab.facet.forge.util.SpriteTransparencyLevel.OPAQUE) {
                return true;
            }
            if (level != null) {
                return false;
            }
        }
        try {
            if (sprite.getFrameCount() != 1) return false;
            int[][] frame0 = sprite.getFrameTextureData(0);
            if (frame0 == null || frame0.length == 0 || frame0[0] == null || frame0[0].length == 0) return false;
            for (int argb : frame0[0]) {
                if ((argb >>> 24) < 255) return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * A snapshot of the index-to-cell table, packed {@link PackedAxisQuad#packCell} per index, for the
     * backend's texture-cell buffer. Entry 0 (the unknown sprite) is cell 0.
     */
    public synchronized int[] cellTable() {
        int[] table = new int[nextIndex + 1];
        for (int i = 1; i <= nextIndex; i++) {
            TextureAtlasSprite sprite = i < byIndex.size() ? byIndex.get(i) : null;
            table[i] = sprite != null ? cellFor(sprite) : 0;
        }
        return table;
    }

    /**
     * A snapshot of the index-to-rectangle table, four floats {@code (minU, minV, sizeU,
     * sizeV)} per index, for the backend's sprite-rectangle buffer - the general stream's
     * UV restore source (UV ruling 5.4-2: real atlas rectangles, never a fixed cell size).
     * Entry 0 (the unknown sprite) is the first 16-pixel cell's rectangle, mirroring the
     * cell table's fallback; with no atlas size recorded it is the whole atlas.
     */
    public synchronized float[] rectTable() {
        float[] table = new float[(nextIndex + 1) * 4];
        if (atlasWidthPx > 0 && atlasHeightPx > 0) {
            table[2] = 16.0f / atlasWidthPx;
            table[3] = 16.0f / atlasHeightPx;
        } else {
            table[2] = 1.0f;
            table[3] = 1.0f;
        }
        for (int i = 1; i <= nextIndex; i++) {
            TextureAtlasSprite sprite = i < byIndex.size() ? byIndex.get(i) : null;
            if (sprite == null) {
                continue;
            }
            table[i * 4] = sprite.getMinU();
            table[i * 4 + 1] = sprite.getMinV();
            table[i * 4 + 2] = sprite.getMaxU() - sprite.getMinU();
            table[i * 4 + 3] = sprite.getMaxV() - sprite.getMinV();
        }
        return table;
    }

    /**
     * Whether the sprite's cell origin lies outside the cell grid the packed
     * axis form can address (BH14-1). {@link #cellFor} packs each component into
     * {@link PackedAxisQuad}'s {@code CELL_BITS}-bit field, so an origin past
     * {@code CELL_MASK} is unrepresentable there - on the 8-bit form this fix was
     * written against it silently wrapped onto a cell a full grid away and the
     * axis consumers sampled a different sprite with no signal anywhere; the
     * current form rejects it instead. Either way such a sprite must never reach
     * {@code cellFor}, and the bound below is read off the packed form itself so
     * it moves if the form's field ever widens or narrows again.
     * The judgment is on the ORIGIN - the only value the packed field carries: both
     * axis consumers (the built-in Lane1 shaders and the pack fetch header) read the
     * packed cell as the sampling origin and compute everything past it in float from
     * the quad's block extents, so a sprite whose origin is inside the grid samples
     * correctly however many cells it spans, and one whose origin is outside wraps no
     * matter how small it is. The components are computed in exactly the units
     * {@code cellFor} packs - per axis, U from the atlas width and V from the atlas
     * height (the L-I per-axis basis, ruled canonical over BH14-2's width basis) -
     * so this check mirrors {@code cellFor} and must move if its basis ever moves.
     * False when the sprite is unknown or no atlas size has been set (the world
     * where {@code cellFor} returns 0 and nothing wraps).
     */
    public synchronized boolean cellOutOfGrid(TextureAtlasSprite sprite) {
        if (sprite == null || atlasWidthPx <= 0 || atlasHeightPx <= 0) {
            return false;
        }
        int cellU = Math.round(sprite.getMinU() * atlasWidthPx / 16.0f);
        int cellV = Math.round(sprite.getMinV() * atlasHeightPx / 16.0f);
        return cellU > PackedAxisQuad.CELL_MASK || cellV > PackedAxisQuad.CELL_MASK;
    }

    /**
     * Whether {@code sprite} can be sampled losslessly by the packed axis path.
     * Both axis consumers (the built-in {@code TERRAIN_FRAGMENT} and the pack
     * {@code FacetTerrainFetch}) address the atlas in fixed 16-pixel cells
     * ({@code atlasSize / 16}) from an integer {@code (cellU, cellV)} origin, so a
     * sprite fits the axis path only when:
     * <ul>
     *   <li>its origin lies on a 16-pixel cell boundary within the packed
     *   {@code CELL_MASK} grid (a sub-cell origin such as {@code originX % 16 == 8}
     *   would round in {@link #cellFor} and sample half of this sprite plus half of
     *   its neighbour), and</li>
     *   <li>its extent is exactly one 16x16 cell (a 32x32/64x64 sprite would crop to
     *   its top-left 16x16 corner; an 8x8 sprite would bleed into adjacent sprites).</li>
     * </ul>
     * Any sprite failing this check must escape to the general pool, which restores
     * UVs from the sprite's exact float rectangle in {@link #rectTable()}.
     */
    public synchronized boolean fitsAxisCell(TextureAtlasSprite sprite) {
        if (sprite == null) {
            return false;
        }
        int iconW = sprite.getIconWidth();
        int iconH = sprite.getIconHeight();
        if ((iconW > 0 || iconH > 0)
                && (iconW != 16 || iconH != 16
                || (sprite.getOriginX() & 15) != 0 || (sprite.getOriginY() & 15) != 0)) {
            return false;
        }
        if (atlasWidthPx <= 0 || atlasHeightPx <= 0) {
            return true;
        }
        float originPxU = sprite.getMinU() * atlasWidthPx;
        float originPxV = sprite.getMinV() * atlasHeightPx;
        int cellU = Math.round(originPxU / 16.0f);
        int cellV = Math.round(originPxV / 16.0f);
        if (cellU < 0 || cellV < 0
                || cellU > PackedAxisQuad.CELL_MASK || cellV > PackedAxisQuad.CELL_MASK) {
            return false;
        }
        if (Math.abs(originPxU - cellU * 16.0f) > 1e-3f
                || Math.abs(originPxV - cellV * 16.0f) > 1e-3f) {
            return false;
        }
        float extentPxU = (sprite.getMaxU() - sprite.getMinU()) * atlasWidthPx;
        float extentPxV = (sprite.getMaxV() - sprite.getMinV()) * atlasHeightPx;
        return Math.abs(extentPxU - 16.0f) <= 1e-3f && Math.abs(extentPxV - 16.0f) <= 1e-3f;
    }

    /** The sprite's atlas cell, packed {@link PackedAxisQuad#packCell}; 0 when unknown. */
    public synchronized int cellFor(TextureAtlasSprite sprite) {
        if (sprite == null || atlasWidthPx <= 0 || atlasHeightPx <= 0) {
            return 0;
        }
        Integer existing = cells.get(sprite);
        if (existing != null) {
            return existing;
        }
        int cellU = Math.round(sprite.getMinU() * atlasWidthPx / 16.0f);
        int cellV = Math.round(sprite.getMinV() * atlasHeightPx / 16.0f);
        int packed = PackedAxisQuad.packCell(cellU, cellV);
        cells.put(sprite, packed);
        return packed;
    }

    public synchronized int size() {
        return indices.size();
    }

    /** The index assigned to the sprite, or -1 when it was never registered; never registers. */
    public synchronized int indexOf(TextureAtlasSprite sprite) {
        Integer existing = sprite == null ? null : indices.get(sprite);
        return existing == null ? -1 : existing;
    }

    /** The sprite registered at {@code index}, or null when the index is unassigned. */
    public synchronized TextureAtlasSprite spriteAt(int index) {
        return index >= 0 && index < byIndex.size() ? byIndex.get(index) : null;
    }

    /** A snapshot of the registered sprites' icon names by index (entry 0 is null). */
    public synchronized String[] spriteNames() {
        String[] names = new String[nextIndex + 1];
        for (int i = 1; i <= nextIndex; i++) {
            TextureAtlasSprite sprite = spriteAt(i);
            names[i] = sprite == null ? null : sprite.getIconName();
        }
        return names;
    }

    /**
     * The first registered sprite whose atlas cell is {@code packedCell}
     * ({@link PackedAxisQuad#packCell}), or null when none resolves there. Cell (0, 0) is also
     * the fallback every unset entry reads as, so this names the sprite a fallback quad
     * would actually sample.
     */
    public synchronized TextureAtlasSprite spriteAtCell(int packedCell) {
        for (int i = 1; i <= nextIndex; i++) {
            TextureAtlasSprite sprite = spriteAt(i);
            if (sprite != null && cellFor(sprite) == packedCell) {
                return sprite;
            }
        }
        return null;
    }

    /** How many registered sprites resolve to {@code packedCell}. */
    public synchronized int spritesAtCell(int packedCell) {
        int count = 0;
        for (int i = 1; i <= nextIndex; i++) {
            TextureAtlasSprite sprite = spriteAt(i);
            if (sprite != null && cellFor(sprite) == packedCell) {
                count++;
            }
        }
        return count;
    }

    /**
     * The registered sprite whose atlas rectangle contains the point {@code (u, v)}, or null
     * when none does. When several rectangles contain the point the smallest wins (the most
     * specific sprite). Used by the face table's defensive correction for baked quads whose
     * declared sprite does not match the UVs they carry.
     */
    public synchronized TextureAtlasSprite spriteContaining(float u, float v) {
        return spriteContainingRect(u, v, u, v);
    }

    /**
     * The registered sprite whose atlas rectangle contains the whole rectangle
     * {@code (minU, minV) - (maxU, maxV)}, or null when none does; smallest wins, as in
     * {@link #spriteContaining}. The face table's correction asks this first (Neeyo N2,
     * q-facet-v040-1075): a quad re-based on a sprite that contains only its centroid has
     * its outlying corners clamped to that sprite's edge by the Q1.15 local-UV packing,
     * which is the garbled-texture form custom-renderer mods (Chisel/CTM, BoP, AE2) showed.
     * A sprite containing every corner re-bases losslessly.
     */
    public synchronized TextureAtlasSprite spriteContainingRect(float minU, float minV,
                                                                float maxU, float maxV) {
        TextureAtlasSprite best = null;
        float bestArea = Float.POSITIVE_INFINITY;
        for (TextureAtlasSprite sprite : indices.keySet()) {
            float du = sprite.getMaxU() - sprite.getMinU();
            float dv = sprite.getMaxV() - sprite.getMinV();
            if (du <= 0.0f || dv <= 0.0f) {
                continue;
            }
            if (minU < sprite.getMinU() || maxU > sprite.getMaxU()
                    || minV < sprite.getMinV() || maxV > sprite.getMaxV()) {
                continue;
            }
            float area = du * dv;
            if (area < bestArea) {
                bestArea = area;
                best = sprite;
            }
        }
        return best;
    }
}
