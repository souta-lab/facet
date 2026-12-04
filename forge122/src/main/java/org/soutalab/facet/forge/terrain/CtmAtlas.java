package org.soutalab.facet.forge.terrain;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.imageio.ImageIO;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.PngSizeInfo;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.AbstractResourcePack;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.util.ResourceLocation;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.core.mcpatcher.CtmNeighbourhood;
import org.soutalab.facet.core.mcpatcher.CtmResolver;
import org.soutalab.facet.core.mcpatcher.CtmRule;
import org.soutalab.facet.core.mcpatcher.McPatcherPackIndex;
import org.soutalab.facet.core.mcpatcher.McPatcherPackScanner;
import org.soutalab.facet.core.mcpatcher.PackResourceSource;
import org.soutalab.facet.core.mcpatcher.ScannedCtmRule;
import org.soutalab.facet.core.mcpatcher.TileRef;

/** Registers the CTM sprites in the block atlas before the stitch takes its input snapshot. */
public final class CtmAtlas {
    private static final Logger LOGGER = LogManager.getLogger("FacetCTM");
    // Written during block-atlas reload and bound to a new face table on the client thread.
    private static List<ScannedCtmRule> stitchedRules = List.of();

    private CtmAtlas() {}

    public static void register(TextureMap atlas, IResourceManager resources, int mipLevels) {
        stitchedRules = List.of();
        org.soutalab.facet.forge.mcpatcher.McPatcherRuntime.clear();
        var repository = Minecraft.getMinecraft().getResourcePackRepository();
        var packs = new ArrayList<>(repository.getRepositoryEntries().stream()
                .map(net.minecraft.client.resources.ResourcePackRepository.Entry::getResourcePack).toList());
        if (repository.getServerResourcePack() != null) {
            packs.add(repository.getServerResourcePack());
        }
        var paths = new LinkedHashSet<String>();
        for (var pack : packs) {
            if (pack instanceof AbstractResourcePack filePack) {
                Path file = filePack.resourcePackFile.toPath();
                try {
                    var source = Files.isDirectory(file)
                            ? PackResourceSource.ofDirectory(file) : PackResourceSource.ofZip(file);
                    paths.addAll(source.paths());
                } catch (UncheckedIOException e) {
                    LOGGER.warn("Unable to enumerate CTM in {}", file, e);
                }
            }
        }
        if (paths.isEmpty()) {
            return;
        }

        // The game's resource manager supplies the winning file bytes for each discovered path.
        var source = new PackResourceSource() {
            @Override public List<String> paths() { return List.copyOf(paths); }

            @Override public byte[] read(String path) throws IOException {
                try (var resource = resources.getResource(location(path))) {
                    return resource.getInputStream().readAllBytes();
                } catch (java.io.FileNotFoundException e) {
                    return null;
                }
            }
        };
        try {
            var scanned = McPatcherPackScanner.scan(source);
            // CIT rules and Custom Colors ride the same scan (q-facet-v041-0055).
            org.soutalab.facet.forge.mcpatcher.McPatcherRuntime.install(scanned.index(), source);
            var rules = new ArrayList<ScannedCtmRule>();
            var names = new HashSet<TileRef>();
            var compact = new HashMap<List<TileRef>, List<TileRef>>();
            for (var rule : scanned.index().ctmRules()) {
                if (rule.rule().method() == CtmRule.Method.OVERLAY
                        || rule.rule().method() == CtmRule.Method.UNKNOWN
                        || (rule.rule().method() == CtmRule.Method.OVERLAY_CTM && !rule.cutoutOverlay())) {
                    continue;
                }
                if (rule.rule().method() == CtmRule.Method.CTM_COMPACT) {
                    if (rule.tiles().size() != 5) {
                        continue;
                    }
                    var tiles = compact.computeIfAbsent(rule.tiles(),
                            refs -> composeCompact(atlas, resources, refs, compact.size()));
                    rule = rule.withTiles(tiles);
                }
                for (TileRef tile : rule.tiles()) {
                    if (tile.kind() == TileRef.Kind.SPRITE && names.add(tile)) {
                        atlas.setTextureEntry(new PackSprite(location(tile.path()), mipLevels));
                    }
                }
                rules.add(rule);
            }
            stitchedRules = List.copyOf(rules);
            if (!scanned.skipped().isEmpty()) {
                LOGGER.debug("Skipped CTM/CIT properties: {}", scanned.skipped());
            }
        } catch (IOException e) {
            LOGGER.warn("Unable to read CTM properties during atlas reload", e);
        }
    }

    private static ResourceLocation location(String path) {
        int slash = path.indexOf('/', "assets/".length());
        return new ResourceLocation(path.substring("assets/".length(), slash), path.substring(slash + 1));
    }

    private static String spriteName(ResourceLocation png) {
        return "facet:ctm/" + png.getNamespace() + "/" + png.getPath();
    }

    private static List<TileRef> composeCompact(TextureMap atlas, IResourceManager resources,
                                                List<TileRef> sources, int set) {
        if (sources.stream().anyMatch(tile -> tile.kind() != TileRef.Kind.SPRITE)) {
            return sources;
        }
        var images = new ArrayList<BufferedImage>(5);
        int size = 0;
        for (var tile : sources) {
            try (var resource = resources.getResource(location(tile.path()))) {
                BufferedImage image = ImageIO.read(resource.getInputStream());
                if (image == null || resource.getMetadata("animation") != null
                        || image.getWidth() != image.getHeight() || image.getWidth() % 2 != 0
                        || (size != 0 && size != image.getWidth())) {
                    return sources;
                }
                size = image.getWidth();
                images.add(image);
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Cannot compose compact CTM source {}", tile.path(), e);
                return sources;
            }
        }
        var tiles = new ArrayList<TileRef>(47);
        int half = size / 2;
        for (int slot = 0; slot < CtmNeighbourhood.distinctTiles(); slot++) {
            int first = CtmNeighbourhood.compactTile(slot, 0);
            if (first == CtmNeighbourhood.compactTile(slot, 1)
                    && first == CtmNeighbourhood.compactTile(slot, 2)
                    && first == CtmNeighbourhood.compactTile(slot, 3)) {
                tiles.add(sources.get(first));
                continue;
            }
            int[] pixels = new int[size * size];
            for (int q = 0; q < 4; q++) {
                int x = (q & 1) * half;
                int y = (q >> 1) * half;
                images.get(CtmNeighbourhood.compactTile(slot, q))
                        .getRGB(x, y, half, half, pixels, y * size + x, size);
            }
            var tile = TileRef.sprite("assets/facet/ctm_generated/" + set + "/" + slot + ".png");
            atlas.setTextureEntry(new CompactSprite(spriteName(location(tile.path())), size, pixels));
            tiles.add(tile);
        }
        return List.copyOf(tiles);
    }

    /** Axis shaders sample a single 16-pixel, cell-aligned region. */
    private static boolean fitsAxis(TextureAtlasSprite sprite) {
        return sprite.getIconWidth() == 16 && sprite.getIconHeight() == 16
                && (sprite.getOriginX() & 15) == 0 && (sprite.getOriginY() & 15) == 0;
    }

    static List<ScannedCtmRule> rulesRequiringGeneral(AtlasSpriteIndex sprites) {
        if (stitchedRules.isEmpty()) {
            return List.of();
        }
        TextureMap atlas = Minecraft.getMinecraft().getTextureMapBlocks();
        return stitchedRules.stream().filter(rule -> rule.rule().method() != CtmRule.Method.OVERLAY_CTM
                && rule.tiles().stream().anyMatch(tile -> {
                    if (tile.kind() != TileRef.Kind.SPRITE) {
                        return false;
                    }
                    TextureAtlasSprite sprite = atlas.getAtlasSprite(spriteName(location(tile.path())));
                    return sprite != atlas.getMissingSprite() && (!fitsAxis(sprite) || sprites.cellOutOfGrid(sprite));
                })).toList();
    }

    static boolean requiresGeneral(List<ScannedCtmRule> rules, String block, String sprite, int dir) {
        for (var rule : rules) {
            if ((rule.matchesTile(sprite) || rule.matchesBlock(block))
                    && CtmResolver.faceMatches(rule.rule(), TerrainCtm.faceName(dir))) {
                return true;
            }
        }
        return false;
    }

    static TerrainCtm bind(AtlasSpriteIndex sprites, ForgeBlockFaceData data) {
        if (stitchedRules.isEmpty()) {
            return null;
        }
        TextureMap atlas = Minecraft.getMinecraft().getTextureMapBlocks();
        Map<TileRef, TerrainCtm.Tile> tiles = new HashMap<>();
        for (var rule : stitchedRules) {
            for (var tile : rule.tiles()) {
                if (tile.kind() != TileRef.Kind.SPRITE || tiles.containsKey(tile)) {
                    continue;
                }
                TextureAtlasSprite sprite = atlas.getAtlasSprite(spriteName(location(tile.path())));
                if (sprite != atlas.getMissingSprite()) {
                    tiles.put(tile, new TerrainCtm.Tile(sprites.indexFor(sprite),
                            !fitsAxis(sprite) || sprites.cellOutOfGrid(sprite) ? -1 : sprites.cellFor(sprite)));
                }
            }
        }
        if (tiles.isEmpty()) {
            return null;
        }
        return new TerrainCtm(new McPatcherPackIndex(stitchedRules, List.of(), List.of()),
                i -> {
                    TextureAtlasSprite sprite = sprites.spriteAt(i);
                    return sprite == null ? null : sprite.getIconName();
                }, data::ctmBlockName, data::ctmMetadata, data::ctmMaterial, tiles);
    }

    private static final class PackSprite extends TextureAtlasSprite {
        private final ResourceLocation png;
        private final int mipLevels;

        PackSprite(ResourceLocation png, int mipLevels) {
            super(spriteName(png));
            this.png = png;
            this.mipLevels = mipLevels;
        }

        @Override
        public boolean hasCustomLoader(IResourceManager manager, ResourceLocation location) {
            return true;
        }

        @Override
        public boolean load(IResourceManager manager, ResourceLocation location,
                            Function<ResourceLocation, TextureAtlasSprite> lookup) {
            try {
                PngSizeInfo size = PngSizeInfo.makeFromResource(manager.getResource(png));
                try (var resource = manager.getResource(png)) {
                    loadSprite(size, resource.getMetadata("animation") != null);
                    loadSpriteFrames(resource, mipLevels + 1);
                }
                return false;
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Unable to load CTM sprite {}", png, e);
                return true;
            }
        }
    }

    private static final class CompactSprite extends TextureAtlasSprite {
        CompactSprite(String name, int size, int[] pixels) {
            super(name);
            setIconWidth(size);
            setIconHeight(size);
            setFramesTextureData(new ArrayList<>(List.<int[][]>of(new int[][]{pixels})));
        }

        @Override
        public boolean hasCustomLoader(IResourceManager manager, ResourceLocation location) {
            return true;
        }

        @Override
        public boolean load(IResourceManager manager, ResourceLocation location,
                            Function<ResourceLocation, TextureAtlasSprite> lookup) {
            return false;
        }
    }
}
