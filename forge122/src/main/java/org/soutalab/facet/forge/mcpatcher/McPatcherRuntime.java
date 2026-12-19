package org.soutalab.facet.forge.mcpatcher;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import javax.imageio.ImageIO;

import net.minecraft.block.Block;
import net.minecraft.block.BlockGrass;
import net.minecraft.block.BlockLeaves;
import net.minecraft.block.BlockLiquid;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.ItemStack;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.biome.Biome;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.soutalab.facet.core.mcpatcher.CitArmorTextures;
import org.soutalab.facet.core.mcpatcher.CitMatcher;
import org.soutalab.facet.core.mcpatcher.CitRule;
import org.soutalab.facet.core.mcpatcher.Colormap;
import org.soutalab.facet.core.mcpatcher.CustomColors;
import org.soutalab.facet.core.mcpatcher.McPatcherPackIndex;
import org.soutalab.facet.core.mcpatcher.MobPackScanner;
import org.soutalab.facet.core.mcpatcher.PackResourceSource;

/**
 * Live MCPatcher consumer state (q-facet-v041-0055): the CIT rules and
 * Custom Colors of the winning pack scan, installed by
 * {@code CtmAtlas} on every block-atlas reload and consumed by the
 * armor-texture and block-colour seats. Empty until a pack with
 * MCPatcher content is active; every lookup then degrades to vanilla.
 */
public final class McPatcherRuntime {

    private static final Logger LOGGER = LogManager.getLogger("FacetMcPatcher");

    private static volatile List<CitRule> citRules = List.of();
    private static volatile CustomColors customColors;

    private McPatcherRuntime() {}

    public static void clear() {
        citRules = List.of();
        customColors = null;
        RandomEntitiesRuntime.clear();
    }

    /** Installs one pack scan, decoding any declared colormap palettes through {@code source}. */
    public static void install(McPatcherPackIndex index, PackResourceSource source) {
        citRules = index.citRules() == null ? List.of() : List.copyOf(index.citRules());
        CustomColors colors = index.customColors();
        customColors = colors;
        List<String> ignoredColorKeys = ignoredCustomColorKeys(colors);
        if (!ignoredColorKeys.isEmpty()) {
            LOGGER.warn("Custom Colors: unsupported color.properties keys ignored: {}", ignoredColorKeys);
        }
        if (source != null) {
            try {
                MobPackScanner.Result mobScanned = MobPackScanner.scan(source);
                mobScanned.warnings().forEach(warning ->
                        LOGGER.warn("Random Entities rule {}: {}", warning.path(), warning.warning()));
                RandomEntitiesRuntime.install(mobScanned.index());
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Cannot scan Random Entities mob pack", e);
                RandomEntitiesRuntime.clear();
            }
        } else {
            RandomEntitiesRuntime.clear();
        }
        if (colors == null || source == null) {
            return;
        }
        String colorDir = null;
        for (String path : index.scannedProperties()) {
            if (path.endsWith("/color.properties")) {
                colorDir = path.substring(0, path.length() - "color.properties".length());
                break;
            }
        }
        if (colorDir == null) {
            return;
        }
        for (CustomColors.Channel channel : CustomColors.Channel.values()) {
            String palette = colors.palettePath(channel);
            if (palette == null) {
                continue;
            }
            try {
                byte[] bytes = source.read(colorDir + palette);
                if (bytes == null) {
                    continue;
                }
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
                if (image == null) {
                    continue;
                }
                int w = image.getWidth();
                int h = image.getHeight();
                int[] argb = image.getRGB(0, 0, w, h, null, 0, w);
                colors.installPalette(channel, new Colormap(argb, w, h));
            } catch (IOException | RuntimeException e) {
                LOGGER.debug("Cannot decode {} colormap {}", channel, palette, e);
            }
        }
    }

    /**
     * The {@code color.properties} keys the installed pack ships that
     * Facet does not honour, so {@link #install} can warn about them
     * once per reload. Fires even when the file's honoured content is
     * empty — that is exactly the real-OptiFine-grammar case; empty
     * when there is no file or every key is honoured.
     */
    static List<String> ignoredCustomColorKeys(CustomColors colors) {
        return colors == null ? List.of() : colors.unsupportedKeys();
    }

    public static boolean hasCitRules() {
        return !citRules.isEmpty();
    }

    public static boolean hasCustomColors() {
        CustomColors colors = customColors;
        return colors != null && !colors.isEmpty();
    }

    public static boolean hasRandomEntities() {
        return RandomEntitiesRuntime.hasEntries();
    }

    /** Resolves the Random Entities texture variant for {@code entity}, or returns {@code base} untouched. */
    public static ResourceLocation randomEntityTexture(EntityLivingBase entity, ResourceLocation base) {
        return RandomEntitiesRuntime.resolve(entity, base);
    }

    /**
     * The CIT armor sheet replacing the vanilla one for this stack, or
     * null to keep vanilla. {@code type} is vanilla's second-pass marker:
     * {@code "overlay"} selects the leather overlay sheet.
     */
    public static String citArmorTexture(ItemStack stack, Entity entity, EntityEquipmentSlot slot, String type) {
        if (citRules.isEmpty() || stack == null || stack.isEmpty()) {
            return null;
        }
        CitRule rule = CitMatcher.resolve(citRules, CitRule.Type.ARMOR, ForgeCitItemView.of(stack));
        if (rule == null) {
            return null;
        }
        int layer = slot == EntityEquipmentSlot.LEGS
                ? CitArmorTextures.LAYER_LEGGINGS : CitArmorTextures.LAYER_MAIN;
        return CitArmorTextures.textureFor(rule, layer, "overlay".equals(type));
    }

    /**
     * Custom Colors override for the IBlockColor path: returns the
     * pack colour for grass / foliage / water blocks, or
     * {@code vanilla} untouched for anything the pack does not govern.
     */
    public static int customColor(IBlockState state, IBlockAccess world, BlockPos pos, int vanilla) {
        CustomColors colors = customColors;
        if (colors == null || colors.isEmpty() || world == null || pos == null) {
            return vanilla;
        }
        CustomColors.Channel channel = channelFor(state.getBlock());
        if (channel == null) {
            return vanilla;
        }
        Biome biome = world.getBiome(pos);
        String biomeName = biome.getRegistryName() == null ? null : biome.getRegistryName().toString();
        return colors.resolve(channel, biomeName,
                biome.getTemperature(pos), biome.getRainfall(), vanilla);
    }

    /** The channel a block's vanilla tint belongs to, or null when Custom Colors never governs it. */
    static CustomColors.Channel channelFor(Block block) {
        if (block instanceof BlockGrass) {
            return CustomColors.Channel.GRASS;
        }
        if (block instanceof BlockLeaves) {
            return CustomColors.Channel.FOLIAGE;
        }
        if (block instanceof BlockLiquid && block.getDefaultState().getMaterial() == Material.WATER) {
            return CustomColors.Channel.WATER;
        }
        return null;
    }
}
