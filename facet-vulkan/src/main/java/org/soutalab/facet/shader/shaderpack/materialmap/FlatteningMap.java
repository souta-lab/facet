package org.soutalab.facet.shader.shaderpack.materialmap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Translates modern (post-flattening) block names back to the legacy
 * name-plus-metadata form that 1.12.2 and old shader packs speak.
 *
 * <p>Two tables are built once at class load. {@code BY_MODERN_NAME}
 * covers blocks whose identity changed in the flattening: renames
 * ({@code grass_block} was {@code grass}), splits that became metadata
 * variants ({@code granite} was {@code stone} meta 1), and blocks that
 * only exist as NBT on a carrier block (skulls, flower pots).
 * {@code BY_STATE} covers individual block-state properties whose value
 * selects the metadata ({@code snow[layers=3]} is {@code snow_layer}
 * meta 2); several properties of one block are combined by intersecting
 * their candidate entries.
 *
 * <p>Registration is grouped by family: wood, colour, slab, stair and
 * similar families are generated from their prefix/offset tables, and
 * state families whose metadata is a bit field (vine sides, tripwire
 * flags, brewing-stand bottles) are generated from the bit pattern
 * instead of listing every metadata value by hand.
 */
public final class FlatteningMap {
    // Frozen once registration finishes (static block below): the
    // rows are built once at class load and only read after, but as
    // plain HashMaps nothing stopped a stray write from rebinding a
    // modern name (say grass_block) onto another legacy block for
    // every later pack load in the process. The builders are cleared
    // after the copy so no writable alias to the rows remains, and
    // put/state refuse once their table is frozen instead of
    // silently writing a builder nobody reads. Package-private so
    // the contract test can read the tables, matching the earlier
    // frozen-table seats. Same shape as ItemFlatteningMap's and
    // EntityFlatteningMap's tables.
    static final Map<String, List<BlockEntry>> BY_MODERN_NAME;
    static final Map<String, List<BlockEntry>> BY_STATE;
    private static final Map<String, List<BlockEntry>> BY_MODERN_NAME_BUILDER = new HashMap<>();
    private static final Map<String, List<BlockEntry>> BY_STATE_BUILDER = new HashMap<>();

    // Frozen prefix tables: the index is the legacy metadata value
    // (dye colour for COLORS, species for WOOD_TYPES), so the order
    // is the contract and a bare array would leave it writable by
    // any holder of the reference. Same shape as VanillaBlockTags'
    // and LegacyIdMap's prefix tables.
    private static final List<String> COLORS = List.of(
            "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
            "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black");
    private static final List<String> WOOD_TYPES = List.of(
            "oak", "spruce", "birch", "jungle", "acacia", "dark_oak");

    static {
        // Both registrations run before either table freezes:
        // registerStateMappings also registers name rows (metas).
        registerBlockMappings();
        registerStateMappings();
        BY_MODERN_NAME = Map.copyOf(BY_MODERN_NAME_BUILDER);
        BY_MODERN_NAME_BUILDER.clear();
        BY_STATE = Map.copyOf(BY_STATE_BUILDER);
        BY_STATE_BUILDER.clear();
    }

    /** Name-level mappings: renames, metadata splits, NBT carriers. */
    private static void registerBlockMappings() {
        rename("grass_block", "grass");
        rename("dirt_path", "grass_path");
        rename("note_block", "noteblock");
        rename("powered_rail", "golden_rail");
        rename("cobweb", "web");
        rename("dead_bush", "deadbush");
        rename("moving_piston", "piston_extension");
        rename("dandelion", "yellow_flower");
        rename("bricks", "brick_block");
        rename("spawner", "mob_spawner");
        rename("oak_door", "wooden_door");
        rename("cobblestone_stairs", "stone_stairs");
        // 1.12.2 has a single wooden_pressure_plate; the species pressure
        // plates arrived with the flattening, so every species name
        // collapses onto it, the same way the species buttons collapse.
        for (String wood : WOOD_TYPES) {
            rename(wood + "_pressure_plate", "wooden_pressure_plate");
        }
        rename("snow_block", "snow");
        rename("sugar_cane", "reeds");
        rename("oak_fence", "fence");
        rename("carved_pumpkin", "pumpkin");
        rename("nether_portal", "portal");
        rename("jack_o_lantern", "lit_pumpkin");
        // 1.12.2 has a single wooden trapdoor; the species trapdoors
        // arrived with the flattening (unlike the species doors and
        // fence gates, which already existed), so every species name
        // collapses onto it, the same way the species buttons collapse.
        for (String wood : WOOD_TYPES) {
            rename(wood + "_trapdoor", "trapdoor");
        }
        rename("melon", "melon_block");
        rename("attached_pumpkin_stem", "pumpkin_stem");
        rename("attached_melon_stem", "melon_stem");
        rename("oak_fence_gate", "fence_gate");
        rename("lily_pad", "waterlily");
        rename("nether_bricks", "nether_brick");
        // The nether brick wall was the nether_brick_fence in
        // 1.12.2; 1.14 renamed the fence to a wall when the other
        // wall variants arrived, so the modern name registered by
        // identity and matched no runtime block. The other 1.14
        // walls (brick_wall, stone_brick_wall, ...) have no 1.12.2
        // block at all and stay unmapped.
        rename("nether_brick_wall", "nether_brick_fence");
        // Same singular/plural and suffix shape: 1.12.2 registered
        // these as red_nether_brick, magma, slime and end_bricks, so
        // the modern names registered by identity and matched nothing.
        rename("red_nether_bricks", "red_nether_brick");
        rename("magma_block", "magma");
        rename("slime_block", "slime");
        rename("end_stone_bricks", "end_bricks");
        // 1.12.2 has a single wooden_button; the species buttons arrived
        // with the flattening, so every species name collapses onto it,
        // the same way the species signs collapse.
        for (String wood : WOOD_TYPES) {
            rename(wood + "_button", "wooden_button");
        }
        rename("nether_quartz_ore", "quartz_ore");
        rename("terracotta", "hardened_clay");
        metas("wall_torch", "torch", 1, 2, 3, 4);
        rename("snow", "snow_layer");
        metas("redstone_wall_torch", "redstone_torch", 1, 2, 3, 4);
        for (String wood : WOOD_TYPES) {
            rename(wood + "_sign", "standing_sign");
            rename(wood + "_wall_sign", "wall_sign");
        }
        head("skeleton_skull", 0);
        head("skeleton_wall_skull", 0);
        head("wither_skeleton_skull", 1);
        head("wither_skeleton_wall_skull", 1);
        head("zombie_head", 2);
        head("zombie_wall_head", 2);
        head("player_head", 3);
        head("player_wall_head", 3);
        head("creeper_head", 4);
        head("creeper_wall_head", 4);
        head("dragon_head", 5);
        head("dragon_wall_head", 5);

        meta("granite", "stone", 1);
        meta("polished_granite", "stone", 2);
        meta("diorite", "stone", 3);
        meta("polished_diorite", "stone", 4);
        meta("andesite", "stone", 5);
        meta("polished_andesite", "stone", 6);
        meta("smooth_stone", "double_stone_slab", 8);

        meta("coarse_dirt", "dirt", 1);
        meta("podzol", "dirt", 2);

        for (int i = 0; i < WOOD_TYPES.size(); i++) {
            meta(WOOD_TYPES.get(i) + "_planks", "planks", i);
            metas(WOOD_TYPES.get(i) + "_sapling", "sapling", i, i + 8);
        }

        meta("red_sand", "sand", 1);

        for (String prefix : new String[]{"", "stripped_"}) {
            for (int i = 0; i < WOOD_TYPES.size(); i++) {
                String wood = WOOD_TYPES.get(i);
                if (i < 4) {
                    logVariants(prefix + wood + "_log", prefix + wood + "_wood", i);
                } else {
                    log2Variants(prefix + wood + "_log", prefix + wood + "_wood", i - 4);
                }
            }
        }

        for (int i = 0; i < WOOD_TYPES.size(); i++) {
            leafVariants(WOOD_TYPES.get(i) + "_leaves", i < 4 ? "leaves" : "leaves2", i % 4);
        }

        meta("wet_sponge", "sponge", 1);

        // Prismarine and quartz variants are metadata splits in
        // 1.12.2. The base names are pinned to meta 0 (like cauldron)
        // so naming prismarine/quartz_block does not also claim the
        // brick/dark/chiseled/pillar metas; the pillar metas belong
        // to quartz_pillar below.
        meta("prismarine", "prismarine", 0);
        meta("prismarine_bricks", "prismarine", 1);
        meta("dark_prismarine", "prismarine", 2);
        meta("quartz_block", "quartz_block", 0);
        meta("chiseled_quartz_block", "quartz_block", 1);
        // quartz_pillar is the axis split of the same block (metas
        // 2-4). Its axis state rows narrow a predicate entry, but a
        // plain entry needs this name row: without it the modern name
        // registers by identity, and 1.12.2 has no quartz_pillar block
        // for the runtime lookup to match.
        metas("quartz_pillar", "quartz_block", 2, 3, 4);

        meta("chiseled_sandstone", "sandstone", 1);
        metas("cut_sandstone", "sandstone", 2);
        metas("smooth_sandstone", "sandstone", 2);
        meta("chiseled_red_sandstone", "red_sandstone", 1);
        metas("cut_red_sandstone", "red_sandstone", 2);
        metas("smooth_red_sandstone", "red_sandstone", 2);

        meta("grass", "tallgrass", 1);
        meta("short_grass", "tallgrass", 1);
        meta("fern", "tallgrass", 2);
        metas("tall_grass", "double_plant", 2, 10);
        metas("large_fern", "double_plant", 3, 11);
        metas("sunflower", "double_plant", 0, 8);
        metas("lilac", "double_plant", 1, 9);
        metas("rose_bush", "double_plant", 4, 12);
        metas("peony", "double_plant", 5, 13);
        doublePlant("sunflower", 0);
        doublePlant("lilac", 1);
        doublePlant("tall_grass", 2);
        doublePlant("large_fern", 3);
        doublePlant("rose_bush", 4);
        doublePlant("peony", 5);
        state("double_plant", "half", "lower", entryMetas("double_plant", 0, 1, 2, 3, 4, 5));
        state("double_plant", "half", "upper", entryMetas("double_plant", 8, 9, 10, 11, 12, 13));

        meta("poppy", "red_flower", 0);
        meta("blue_orchid", "red_flower", 1);
        meta("allium", "red_flower", 2);
        meta("azure_bluet", "red_flower", 3);
        meta("red_tulip", "red_flower", 4);
        meta("orange_tulip", "red_flower", 5);
        meta("white_tulip", "red_flower", 6);
        meta("pink_tulip", "red_flower", 7);
        meta("oxeye_daisy", "red_flower", 8);
        metas("water_cauldron", "cauldron", 1, 2, 3);
        meta("cauldron", "cauldron", 0);
        meta("mossy_cobblestone_wall", "cobblestone_wall", 1);
        pot("potted_oak_sapling", "sapling", 0);
        pot("potted_spruce_sapling", "sapling", 1);
        pot("potted_birch_sapling", "sapling", 2);
        pot("potted_jungle_sapling", "sapling", 3);
        pot("potted_acacia_sapling", "sapling", 4);
        pot("potted_dark_oak_sapling", "sapling", 5);
        pot("potted_fern", "tallgrass", 2);
        pot("potted_dandelion", "yellow_flower", 0);
        pot("potted_poppy", "red_flower", 0);
        pot("potted_blue_orchid", "red_flower", 1);
        pot("potted_allium", "red_flower", 2);
        pot("potted_azure_bluet", "red_flower", 3);
        pot("potted_red_tulip", "red_flower", 4);
        pot("potted_orange_tulip", "red_flower", 5);
        pot("potted_white_tulip", "red_flower", 6);
        pot("potted_pink_tulip", "red_flower", 7);
        pot("potted_oxeye_daisy", "red_flower", 8);
        pot("potted_red_mushroom", "red_mushroom", 0);
        pot("potted_brown_mushroom", "brown_mushroom", 0);
        pot("potted_dead_bush", "deadbush", 0);
        pot("potted_cactus", "cactus", 0);

        for (int i = 0; i < COLORS.size(); i++) {
            String color = COLORS.get(i);
            meta(color + "_wool", "wool", i);
            meta(color + "_stained_glass", "stained_glass", i);
            meta(color + "_stained_glass_pane", "stained_glass_pane", i);
            meta(color + "_carpet", "carpet", i);
            meta(color + "_terracotta", "stained_hardened_clay", i);
            meta(color + "_concrete", "concrete", i);
            meta(color + "_concrete_powder", "concrete_powder", i);
            meta(color + "_stained_hardened_clay", "stained_hardened_clay", i);
            rename(color + "_bed", "bed");
            rename(color + "_banner", "standing_banner");
            rename(color + "_wall_banner", "wall_banner");
        }

        // Blocks that are two runtime blocks in 1.12.2, split by their
        // lit/powered/inverted state: a plain modern entry covers both
        // halves, while a state predicate still narrows through BY_STATE.
        // Without the name-level entry only the half whose runtime name
        // matches the modern name was registered, so the lit/powered
        // block reported no material id.
        multi("repeater", entry("unpowered_repeater"), entry("powered_repeater"));
        multi("comparator", entry("unpowered_comparator"), entry("powered_comparator"));
        multi("furnace", entry("furnace"), entry("lit_furnace"));
        multi("redstone_torch", entry("redstone_torch"), entry("unlit_redstone_torch"));
        multi("redstone_wall_torch",
                entryMetas("redstone_torch", 1, 2, 3, 4),
                entryMetas("unlit_redstone_torch", 1, 2, 3, 4));
        multi("redstone_ore", entry("redstone_ore"), entry("lit_redstone_ore"));
        multi("redstone_lamp", entry("redstone_lamp"), entry("lit_redstone_lamp"));
        multi("daylight_detector",
                entry("daylight_detector"), entry("daylight_detector_inverted"));
    }

    /** State-property mappings: one property value selects the metadata. */
    private static void registerStateMappings() {

        metas("brown_mushroom_block", "brown_mushroom_block", 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 11, 12, 13, 14);
        metas("red_mushroom_block", "red_mushroom_block", 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 11, 12, 13, 14);
        multi("mushroom_stem",
                entryMetas("brown_mushroom_block", 10, 15),
                entryMetas("red_mushroom_block", 10, 15));

        meta("infested_stone", "monster_egg", 0);
        meta("infested_cobblestone", "monster_egg", 1);
        meta("infested_stone_bricks", "monster_egg", 2);
        meta("infested_mossy_stone_bricks", "monster_egg", 3);
        meta("infested_cracked_stone_bricks", "monster_egg", 4);
        meta("infested_chiseled_stone_bricks", "monster_egg", 5);

        meta("stone_bricks", "stonebrick", 0);
        meta("mossy_stone_bricks", "stonebrick", 1);
        meta("cracked_stone_bricks", "stonebrick", 2);
        meta("chiseled_stone_bricks", "stonebrick", 3);

        // One row per slab family: modern name, legacy slab block, type
        // offset within it, legacy double-slab block and its metadata.
        record Slab(String modern, String legacy, int typeOffset,
                    String doubleBlock, int doubleMeta) {
        }
        Slab[] slabs = {
                new Slab("stone_slab", "stone_slab", 0, "double_stone_slab", 0),
                new Slab("sandstone_slab", "stone_slab", 1, "double_stone_slab", 1),
                new Slab("petrified_oak_slab", "stone_slab", 2, "double_stone_slab", 2),
                new Slab("cobblestone_slab", "stone_slab", 3, "double_stone_slab", 3),
                new Slab("brick_slab", "stone_slab", 4, "double_stone_slab", 4),
                new Slab("stone_brick_slab", "stone_slab", 5, "double_stone_slab", 5),
                new Slab("nether_brick_slab", "stone_slab", 6, "double_stone_slab", 6),
                new Slab("quartz_slab", "stone_slab", 7, "double_stone_slab", 7),
                new Slab("red_sandstone_slab", "stone_slab2", 0, "double_stone_slab2", 0),
                new Slab("purpur_slab", "stone_slab2", 1, "double_stone_slab2", 1),
                new Slab("oak_slab", "wooden_slab", 0, "double_wooden_slab", 0),
                new Slab("spruce_slab", "wooden_slab", 1, "double_wooden_slab", 1),
                new Slab("birch_slab", "wooden_slab", 2, "double_wooden_slab", 2),
                new Slab("jungle_slab", "wooden_slab", 3, "double_wooden_slab", 3),
                new Slab("acacia_slab", "wooden_slab", 4, "double_wooden_slab", 4),
                new Slab("dark_oak_slab", "wooden_slab", 5, "double_wooden_slab", 5),
        };
        for (Slab slab : slabs) {
            slabVariants(slab.modern(), slab.legacy(), slab.typeOffset());
            slabStates(slab.modern(), slab.legacy(), slab.typeOffset(),
                    slab.doubleBlock(), slab.doubleMeta());
        }

        multi("water", entry("water"), entry("flowing_water"));
        multi("lava", entry("lava"), entry("flowing_lava"));
        liquidLevels("water", "water", "flowing_water");
        liquidLevels("lava", "lava", "flowing_lava");

        state("furnace", "lit", "false", entry("furnace"));
        state("furnace", "lit", "true", entry("lit_furnace"));
        state("redstone_torch", "lit", "false", entry("unlit_redstone_torch"));
        state("redstone_torch", "lit", "true", entry("redstone_torch"));
        state("redstone_wall_torch", "lit", "false", entryMetas("unlit_redstone_torch", 1, 2, 3, 4));
        state("redstone_wall_torch", "lit", "true", entryMetas("redstone_torch", 1, 2, 3, 4));
        state("redstone_ore", "lit", "false", entry("redstone_ore"));
        state("redstone_ore", "lit", "true", entry("lit_redstone_ore"));
        state("redstone_lamp", "lit", "false", entry("redstone_lamp"));
        state("redstone_lamp", "lit", "true", entry("lit_redstone_lamp"));
        state("daylight_detector", "inverted", "false", entry("daylight_detector"));
        state("daylight_detector", "inverted", "true", entry("daylight_detector_inverted"));
        state("repeater", "powered", "false", entry("unpowered_repeater"));
        state("repeater", "powered", "true", entry("powered_repeater"));
        state("comparator", "powered", "false", entry("unpowered_comparator"));
        state("comparator", "powered", "true", entry("powered_comparator"));

        for (int power = 0; power <= 15; power++) {
            state("redstone_wire", "power", String.valueOf(power), entryMetas("redstone_wire", power));
        }

        for (int layers = 1; layers <= 8; layers++) {
            state("snow", "layers", String.valueOf(layers), entryMetas("snow_layer", layers - 1));
        }

        for (int moisture = 0; moisture <= 7; moisture++) {
            state("farmland", "moisture", String.valueOf(moisture), moisture < 7
                    ? entryMetas("farmland", 0)
                    : entryMetas("farmland", 1, 2, 3, 4, 5, 6, 7));
        }

        for (int age = 0; age <= 7; age++) {
            state("wheat", "age", String.valueOf(age), entryMetas("wheat", age));
            state("carrots", "age", String.valueOf(age), entryMetas("carrots", age));
            state("potatoes", "age", String.valueOf(age), entryMetas("potatoes", age));
            state("pumpkin_stem", "age", String.valueOf(age), entryMetas("pumpkin_stem", age));
            state("melon_stem", "age", String.valueOf(age), entryMetas("melon_stem", age));
        }

        // Beetroots is the fourth field crop but only grows through
        // age 0-3, in both the modern state and the 1.12.2 metadata.
        for (int age = 0; age <= 3; age++) {
            state("beetroots", "age", String.valueOf(age), entryMetas("beetroots", age));
        }

        state("cocoa", "facing", "south", entryMetas("cocoa", metasMatching(0b0011, 0b0000, 12)));
        state("cocoa", "facing", "west", entryMetas("cocoa", metasMatching(0b0011, 0b0001, 12)));
        state("cocoa", "facing", "north", entryMetas("cocoa", metasMatching(0b0011, 0b0010, 12)));
        state("cocoa", "facing", "east", entryMetas("cocoa", metasMatching(0b0011, 0b0011, 12)));
        for (int age = 0; age <= 2; age++) {
            state("cocoa", "age", String.valueOf(age),
                    entryMetas("cocoa", metasMatching(0b1100, age << 2)));
        }

        state("hopper", "facing", "down", entryMetas("hopper", metasMatching(0b0111, 0b0000)));
        state("hopper", "facing", "north", entryMetas("hopper", metasMatching(0b0111, 0b0010)));
        state("hopper", "facing", "south", entryMetas("hopper", metasMatching(0b0111, 0b0011)));
        state("hopper", "facing", "west", entryMetas("hopper", metasMatching(0b0111, 0b0100)));
        state("hopper", "facing", "east", entryMetas("hopper", metasMatching(0b0111, 0b0101)));
        state("hopper", "enabled", "true", entryMetas("hopper", 0, 2, 3, 4, 5));
        state("hopper", "enabled", "false", entryMetas("hopper", 8, 10, 11, 12, 13));

        state("furnace", "facing", "north", entryMetas("furnace", 2), entryMetas("lit_furnace", 2));
        state("furnace", "facing", "south", entryMetas("furnace", 3), entryMetas("lit_furnace", 3));
        state("furnace", "facing", "west", entryMetas("furnace", 4), entryMetas("lit_furnace", 4));
        state("furnace", "facing", "east", entryMetas("furnace", 5), entryMetas("lit_furnace", 5));

        for (int bottle = 0; bottle <= 2; bottle++) {
            int bit = 1 << bottle;
            state("brewing_stand", "has_bottle_" + bottle, "true",
                    entryMetas("brewing_stand", metasMatching(bit, bit, 8)));
            state("brewing_stand", "has_bottle_" + bottle, "false",
                    entryMetas("brewing_stand", metasMatching(bit, 0, 8)));
        }

        state("jukebox", "has_record", "false", entryMetas("jukebox", 0));
        state("jukebox", "has_record", "true", entryMetas("jukebox", 1));
        state("water_cauldron", "level", "1", entryMetas("cauldron", 1));
        state("water_cauldron", "level", "2", entryMetas("cauldron", 2));
        state("water_cauldron", "level", "3", entryMetas("cauldron", 3));

        state("piston", "extended", "false", entryMetas("piston", 0, 1, 2, 3, 4, 5));
        state("piston", "extended", "true", entryMetas("piston", 8, 9, 10, 11, 12, 13));
        state("sticky_piston", "extended", "false", entryMetas("sticky_piston", 0, 1, 2, 3, 4, 5));
        state("sticky_piston", "extended", "true", entryMetas("sticky_piston", 8, 9, 10, 11, 12, 13));
        String[] repeaterFacings = {"south", "west", "north", "east"};
        for (int i = 0; i < repeaterFacings.length; i++) {
            repeaterFacing("repeater", repeaterFacings[i], i, i + 4, i + 8, i + 12);
        }
        for (int delay = 1; delay <= 4; delay++) {
            int base = (delay - 1) * 4;
            repeaterDelay("repeater", String.valueOf(delay),
                    base, base + 1, base + 2, base + 3);
        }

        String[] comparatorFacings = {"south", "west", "north", "east"};
        for (int i = 0; i < comparatorFacings.length; i++) {
            comparatorFacing("comparator", comparatorFacings[i], i, i + 4, i + 8, i + 12);
        }
        comparatorMode("compare", 0, 1, 2, 3, 8, 9, 10, 11);
        comparatorMode("subtract", 4, 5, 6, 7, 12, 13, 14, 15);

        String[] railShapes = {
                "north_south", "east_west", "ascending_east", "ascending_west",
                "ascending_north", "ascending_south", "north_east", "south_east",
                "south_west", "north_west"
        };
        for (int i = 0; i < railShapes.length; i++) {
            railShape(railShapes[i], i);
        }
        poweredRailStates("powered_rail", "golden_rail");
        poweredRailStates("detector_rail", "detector_rail");
        poweredRailStates("activator_rail", "activator_rail");

        state("end_portal_frame", "eye", "true", entryMetas("end_portal_frame", 4, 5, 6, 7));
        state("end_portal_frame", "eye", "false", entryMetas("end_portal_frame", 0, 1, 2, 3));
        state("end_portal_frame", "facing", "south", entryMetas("end_portal_frame", 0, 4));
        state("end_portal_frame", "facing", "west", entryMetas("end_portal_frame", 1, 5));
        state("end_portal_frame", "facing", "north", entryMetas("end_portal_frame", 2, 6));
        state("end_portal_frame", "facing", "east", entryMetas("end_portal_frame", 3, 7));

        for (int rotation = 0; rotation <= 15; rotation++) {
            for (String wood : WOOD_TYPES) {
                signRotation(wood + "_sign", rotation);
            }
        }

        for (String wood : WOOD_TYPES) {
            wallFacing(wood + "_wall_sign", "wall_sign");
        }
        for (String skull : new String[]{"skeleton_wall_skull", "wither_skeleton_wall_skull",
                "zombie_wall_head", "player_wall_head", "creeper_wall_head",
                "dragon_wall_head"}) {
            wallFacing(skull, "skull");
        }

        metas("chipped_anvil", "anvil", 4, 5, 6, 7);
        metas("damaged_anvil", "anvil", 8, 9, 10, 11);
        wallFacing("chest", "chest");
        wallFacing("trapped_chest", "trapped_chest");
        wallFacing("ender_chest", "ender_chest");
        wallFacing("ladder", "ladder");

        state("lever", "face", "floor", entryMetas("lever", 5, 6, 13, 14));
        state("lever", "face", "wall", entryMetas("lever", 1, 2, 3, 4, 9, 10, 11, 12));
        state("lever", "face", "ceiling", entryMetas("lever", 0, 7, 8, 15));
        state("lever", "powered", "false", entryMetas("lever", 0, 1, 2, 3, 4, 5, 6, 7));
        state("lever", "powered", "true", entryMetas("lever", 8, 9, 10, 11, 12, 13, 14, 15));
        state("lever", "facing", "east", entryMetas("lever", 1, 6, 0, 9, 14, 8));
        state("lever", "facing", "west", entryMetas("lever", 2, 6, 0, 10, 14, 8));
        state("lever", "facing", "south", entryMetas("lever", 3, 5, 7, 11, 13, 15));
        state("lever", "facing", "north", entryMetas("lever", 4, 5, 7, 12, 13, 15));

        buttonStates("stone_button", "stone_button");
        for (String wood : WOOD_TYPES) {
            buttonStates(wood + "_button", "wooden_button");
        }
        for (String wood : WOOD_TYPES) {
            pressurePlateStates(wood + "_pressure_plate", "wooden_pressure_plate");
        }
        // stone_pressure_plate kept its name in 1.12.2, so a plain entry
        // already resolves by identity; without a state row a predicate
        // entry (stone_pressure_plate:powered=true) fell back to that
        // identity entry and silently widened to both metadata values.
        pressurePlateStates("stone_pressure_plate", "stone_pressure_plate");
        // Weighted plates kept their names in 1.12.2 and their metadata
        // is the power level itself, so a plain entry already resolves
        // by identity; without state rows a predicate entry
        // (light_weighted_pressure_plate:power=5) fell back to that
        // identity entry and silently widened to all 16 metadata values.
        for (int power = 0; power <= 15; power++) {
            state("light_weighted_pressure_plate", "power", String.valueOf(power),
                    entryMetas("light_weighted_pressure_plate", power));
            state("heavy_weighted_pressure_plate", "power", String.valueOf(power),
                    entryMetas("heavy_weighted_pressure_plate", power));
        }
        pumpkinFacingStates("carved_pumpkin", "pumpkin");
        pumpkinFacingStates("jack_o_lantern", "lit_pumpkin");
        anvilFacingStates("anvil", 0);
        anvilFacingStates("chipped_anvil", 4);
        anvilFacingStates("damaged_anvil", 8);

        for (String prefix : new String[]{"", "stripped_"}) {
            for (int i = 0; i < WOOD_TYPES.size(); i++) {
                String wood = WOOD_TYPES.get(i);
                if (i < 4) {
                    logAxisStates(prefix + wood + "_log", i);
                    woodAxisStates(prefix + wood + "_wood", 12 + i);
                } else {
                    log2AxisStates(prefix + wood + "_log", i - 4);
                    wood2AxisStates(prefix + wood + "_wood", 12 + (i - 4), 14 + (i - 4));
                }
            }
        }
        state("hay_block", "axis", "y", entryMetas("hay_block", 0));
        state("hay_block", "axis", "x", entryMetas("hay_block", 4));
        state("hay_block", "axis", "z", entryMetas("hay_block", 8));
        state("quartz_pillar", "axis", "y", entryMetas("quartz_block", 2));
        state("quartz_pillar", "axis", "x", entryMetas("quartz_block", 3));
        state("quartz_pillar", "axis", "z", entryMetas("quartz_block", 4));

        for (int i = 0; i < 6; i++) {
            state(WOOD_TYPES.get(i) + "_sapling", "stage", "0", entryMetas("sapling", i));
            state(WOOD_TYPES.get(i) + "_sapling", "stage", "1", entryMetas("sapling", i + 8));
        }

        for (int i = 0; i < WOOD_TYPES.size(); i++) {
            String legacyLeaves = i < 4 ? "leaves" : "leaves2";
            int offset = i % 4;
            state(WOOD_TYPES.get(i) + "_leaves", "persistent", "true",
                    entryMetas(legacyLeaves, offset + 4, offset + 12));
            state(WOOD_TYPES.get(i) + "_leaves", "persistent", "false",
                    entryMetas(legacyLeaves, offset, offset + 8));
        }

        state("wall_torch", "facing", "east", entryMetas("torch", 1));
        state("wall_torch", "facing", "west", entryMetas("torch", 2));
        state("wall_torch", "facing", "south", entryMetas("torch", 3));
        state("wall_torch", "facing", "north", entryMetas("torch", 4));
        state("redstone_wall_torch", "facing", "east",
                entryMetas("redstone_torch", 1), entryMetas("unlit_redstone_torch", 1));
        state("redstone_wall_torch", "facing", "west",
                entryMetas("redstone_torch", 2), entryMetas("unlit_redstone_torch", 2));
        state("redstone_wall_torch", "facing", "south",
                entryMetas("redstone_torch", 3), entryMetas("unlit_redstone_torch", 3));
        state("redstone_wall_torch", "facing", "north",
                entryMetas("redstone_torch", 4), entryMetas("unlit_redstone_torch", 4));

        state("tripwire_hook", "facing", "south", entryMetas("tripwire_hook", metasMatching(0b0011, 0b0000)));
        state("tripwire_hook", "facing", "west", entryMetas("tripwire_hook", metasMatching(0b0011, 0b0001)));
        state("tripwire_hook", "facing", "north", entryMetas("tripwire_hook", metasMatching(0b0011, 0b0010)));
        state("tripwire_hook", "facing", "east", entryMetas("tripwire_hook", metasMatching(0b0011, 0b0011)));
        state("tripwire_hook", "attached", "false", entryMetas("tripwire_hook", metasMatching(0b0100, 0b0000)));
        state("tripwire_hook", "attached", "true", entryMetas("tripwire_hook", metasMatching(0b0100, 0b0100)));
        state("tripwire_hook", "powered", "false", entryMetas("tripwire_hook", metasMatching(0b1000, 0b0000)));
        state("tripwire_hook", "powered", "true", entryMetas("tripwire_hook", metasMatching(0b1000, 0b1000)));

        state("tripwire", "powered", "true", entryMetas("tripwire", metasMatching(0b0011, 0b0001)));
        state("tripwire", "powered", "false", entryMetas("tripwire", metasMatching(0b0011, 0b0000)));
        state("tripwire", "attached", "true", entryMetas("tripwire", metasMatching(0b0110, 0b0100)));
        state("tripwire", "attached", "false", entryMetas("tripwire", metasMatching(0b0110, 0b0000)));
        state("tripwire", "disarmed", "true", entryMetas("tripwire", metasMatching(0b1010, 0b1000)));
        state("tripwire", "disarmed", "false", entryMetas("tripwire", metasMatching(0b1010, 0b0000)));

        String[] vineSides = {"south", "west", "north", "east"};
        for (boolean present : new boolean[]{true, false}) {
            for (int side = 0; side < vineSides.length; side++) {
                int bit = 1 << side;
                state("vine", vineSides[side], String.valueOf(present),
                        entryMetas("vine", metasMatching(bit, present ? bit : 0)));
            }
        }

        String[][] stairs = {
                {"oak_stairs", "oak_stairs"},
                {"cobblestone_stairs", "stone_stairs"},
                {"brick_stairs", "brick_stairs"},
                {"stone_brick_stairs", "stone_brick_stairs"},
                {"nether_brick_stairs", "nether_brick_stairs"},
                {"sandstone_stairs", "sandstone_stairs"},
                {"spruce_stairs", "spruce_stairs"},
                {"birch_stairs", "birch_stairs"},
                {"jungle_stairs", "jungle_stairs"},
                {"quartz_stairs", "quartz_stairs"},
                {"acacia_stairs", "acacia_stairs"},
                {"dark_oak_stairs", "dark_oak_stairs"},
                {"red_sandstone_stairs", "red_sandstone_stairs"},
                {"purpur_stairs", "purpur_stairs"},
        };
        for (String[] stair : stairs) {
            stairStates(stair[0], stair[1]);
        }
        doorStates("oak_door", "wooden_door");
        // The other wooden doors kept their species name in 1.12.2, so a
        // plain entry already resolves by identity; without a state row a
        // predicate entry (spruce_door:facing=north) fell back to that
        // identity entry and silently widened to every metadata value.
        doorStates("spruce_door", "spruce_door");
        doorStates("birch_door", "birch_door");
        doorStates("jungle_door", "jungle_door");
        doorStates("acacia_door", "acacia_door");
        doorStates("dark_oak_door", "dark_oak_door");
        doorStates("iron_door", "iron_door");
        sixDirectionalStates("piston", "piston", "extended", "false", "true");
        sixDirectionalStates("sticky_piston", "sticky_piston", "extended", "false", "true");
        sixDirectionalStates("piston_head", "piston_head", "type", "normal", "sticky");
        sixDirectionalStates("dispenser", "dispenser", "triggered", "false", "true");
        sixDirectionalStates("dropper", "dropper", "triggered", "false", "true");

        for (String color : COLORS) {
            bedStates(color + "_bed");
        }

        // The species trapdoor state rows pointed at species legacy
        // names that never existed in 1.12.2, so a predicate entry
        // (spruce_trapdoor:facing=east) registered under a name the
        // runtime lookup never asks for and mapped nothing; they
        // collapse onto the one trapdoor like the plain renames.
        // Iron kept its name, so its row is unchanged.
        String[][] trapdoors = {
                {"oak_trapdoor", "trapdoor"},
                {"spruce_trapdoor", "trapdoor"},
                {"birch_trapdoor", "trapdoor"},
                {"jungle_trapdoor", "trapdoor"},
                {"acacia_trapdoor", "trapdoor"},
                {"dark_oak_trapdoor", "trapdoor"},
                {"iron_trapdoor", "iron_trapdoor"},
        };
        for (String[] trapdoor : trapdoors) {
            trapdoorStates(trapdoor[0], trapdoor[1]);
        }
        fenceGateStates("oak_fence_gate", "fence_gate");
        // The other wooden fence gates kept their species name in 1.12.2,
        // so a plain entry already resolves by identity; without a state
        // row a predicate entry (spruce_fence_gate:facing=north) fell back
        // to that identity entry and silently widened to every metadata.
        fenceGateStates("spruce_fence_gate", "spruce_fence_gate");
        fenceGateStates("birch_fence_gate", "birch_fence_gate");
        fenceGateStates("jungle_fence_gate", "jungle_fence_gate");
        fenceGateStates("acacia_fence_gate", "acacia_fence_gate");
        fenceGateStates("dark_oak_fence_gate", "dark_oak_fence_gate");
    }

    private FlatteningMap() {
    }

    public static List<BlockEntry> toLegacy(String modernName) {
        return BY_MODERN_NAME.get(modernName);
    }

    /**
     * The state properties this table does not consume, in input order.
     * Returns the input map itself when nothing is consumed, and an
     * empty map when every property was consumed.
     */
    public static Map<String, String> getUnmappedStateProperties(String modernName, Map<String, String> stateProperties) {
        if (stateProperties == null || stateProperties.isEmpty()) {
            return stateProperties;
        }
        // Walk the entries in input order instead of stream-collecting
        // them: this runs per block entry at pack load, and the stream
        // pipeline plus its collector were allocated even when every
        // property turned out unmapped and the input map itself is
        // returned below. The loop keeps the same ruling -- a property
        // is consumed exactly when it has state candidates, the
        // remaining map is a LinkedHashMap in input order.
        Map<String, String> remaining = null;
        for (Map.Entry<String, String> property : stateProperties.entrySet()) {
            if (stateCandidates(modernName, property.getKey(), property.getValue()) == null) {
                if (remaining == null) {
                    remaining = new LinkedHashMap<>();
                }
                remaining.put(property.getKey(), property.getValue());
            }
        }
        if (remaining == null) {
            return Collections.emptyMap();
        }
        return remaining.size() == stateProperties.size() ? stateProperties : remaining;
    }

    /**
     * Candidate entries for one property, or null when no value maps. A
     * comma lists alternate values (Iris {@code facing=north,south}), so
     * the candidates are the union over the values; intersection across
     * properties happens in {@link #toLegacy(String, Map)}.
     */
    // Package-private so the contract test can pin the alternate walk
    // directly, matching the frozen-table seats above.
    static List<BlockEntry> stateCandidates(String modernName, String property, String value) {
        List<BlockEntry> union = null;
        // Walk the comma alternates in place instead of split(",", -1):
        // the common single-value property (facing=north) allocated a
        // one-element array on every lookup, and a multi-value one an
        // array plus a substring per alternate before any lookup ran.
        // The walk keeps split's exact ruling -- alternates in order,
        // empty alternates (leading, inner, trailing, and the empty
        // value itself) still looked up, duplicates still unioned
        // twice, no trimming -- and the single-value case reuses the
        // value string itself as its one alternate.
        int start = 0;
        while (true) {
            int comma = value.indexOf(',', start);
            String alternate = comma < 0
                    ? (start == 0 ? value : value.substring(start))
                    : value.substring(start, comma);
            List<BlockEntry> candidates = BY_STATE.get(stateKey(modernName, property, alternate));
            if (candidates != null) {
                if (union == null) {
                    union = new ArrayList<>(candidates);
                } else {
                    union.addAll(candidates);
                }
            }
            if (comma < 0) {
                return union;
            }
            start = comma + 1;
        }
    }

    /**
     * Legacy entries for a modern block in a given state. Each mapped
     * property contributes candidate entries; with several mapped
     * properties the candidates are intersected, so only metadata
     * consistent with every property survives. When no property maps
     * (or the intersection is empty) the name-level mapping is used.
     */
    public static List<BlockEntry> toLegacy(String modernName, Map<String, String> stateProperties) {
        if (stateProperties != null && !stateProperties.isEmpty()) {
            // Fold the mapped properties' candidates in entry order
            // with a plain loop instead of a stream pipeline, its
            // collected intermediate list, and a stream reduce: this
            // runs per block entry at pack load. The fold is the same
            // left-to-right intersection, the single mapped property
            // still returns its candidate list itself, and an empty
            // intersection still falls back to the name-level mapping.
            List<BlockEntry> combined = null;
            int mapped = 0;
            for (Map.Entry<String, String> property : stateProperties.entrySet()) {
                List<BlockEntry> candidates =
                        stateCandidates(modernName, property.getKey(), property.getValue());
                if (candidates != null) {
                    combined = mapped == 0 ? candidates
                            : intersectBlockEntries(combined, candidates);
                    mapped++;
                }
            }
            if (mapped == 1 || (mapped > 1 && !combined.isEmpty())) {
                return combined;
            }
        }
        return BY_MODERN_NAME.get(modernName);
    }

    /**
     * Entries present in both lists, with metadata narrowed to the
     * overlap. An entry with no metadata set matches any metadata of
     * the other side and adopts it.
     */
    private static List<BlockEntry> intersectBlockEntries(List<BlockEntry> a, List<BlockEntry> b) {
        // Nested loops in the same a-major, b-minor order the stream
        // flatMap produced, without a stream per entry of a. The
        // result stays unmodifiable, as Stream.toList made it.
        List<BlockEntry> combined = new ArrayList<>();
        for (BlockEntry entryA : a) {
            for (BlockEntry entryB : b) {
                if (entryA.getId().equals(entryB.getId())) {
                    BlockEntry intersected = intersectPair(entryA, entryB);
                    if (intersected != null) {
                        combined.add(intersected);
                    }
                }
            }
        }
        return Collections.unmodifiableList(combined);
    }

    private static BlockEntry intersectPair(BlockEntry entryA, BlockEntry entryB) {
        Set<Integer> metasA = entryA.getMetas();
        Set<Integer> metasB = entryB.getMetas();
        if (metasA.isEmpty() || metasB.isEmpty()) {
            return new BlockEntry(entryA.getId(), metasA.isEmpty() ? metasB : metasA);
        }
        Set<Integer> intersection = new HashSet<>(metasA);
        intersection.retainAll(metasB);
        return intersection.isEmpty()
                ? null
                : new BlockEntry(entryA.getId(), Set.copyOf(intersection));
    }

    private static void put(String modern, BlockEntry... entries) {
        if (BY_MODERN_NAME != null) {
            throw new IllegalStateException("FlatteningMap name table is frozen");
        }
        BY_MODERN_NAME_BUILDER.put(modern, List.of(entries));
    }

    /** The block only changed its name. */
    private static void rename(String modern, String legacy) {
        put(modern, entry(legacy));
    }

    /** The block became one metadata variant of a legacy block. */
    private static void meta(String modern, String legacy, int meta) {
        metas(modern, legacy, meta);
    }

    /** The block covers several metadata variants of a legacy block. */
    private static void metas(String modern, String legacy, int... metaValues) {
        put(modern, entryMetas(legacy, metaValues));
    }

    /** A potted plant is a flower_pot carrying the plant as NBT. */
    private static void pot(String modern, String itemName, int data) {
        put(modern, nbtEntry("flower_pot", Map.of(
                "Item", new PropertiesTokenizer.NbtValue("minecraft:" + itemName, false),
                "Data", new PropertiesTokenizer.NbtValue(String.valueOf(data), false))));
    }

    /** A head is a skull carrying its type as NBT. */
    private static void head(String modern, int skullType) {
        put(modern, nbtEntry("skull", Map.of(
                "SkullType", new PropertiesTokenizer.NbtValue(String.valueOf(skullType), false))));
    }

    /** The block can be any of several legacy blocks. */
    private static void multi(String modern, BlockEntry... entries) {
        put(modern, entries);
    }

    private static void state(String modern, String property, String value, BlockEntry... entries) {
        if (BY_STATE != null) {
            throw new IllegalStateException("FlatteningMap state table is frozen");
        }
        BY_STATE_BUILDER.put(stateKey(modern, property, value), List.of(entries));
    }

    private static String stateKey(String modern, String property, String value) {
        return modern + "|" + property + "=" + value;
    }

    private static void liquidLevels(String modern, String legacyStatic, String legacyDynamic) {
        for (int level = 0; level <= 15; level++) {
            state(modern, "level", String.valueOf(level), entryMetas(legacyStatic, level), entryMetas(legacyDynamic, level));
        }
    }

    private static BlockEntry entry(String legacyName) {
        return new BlockEntry(new NamespacedId("minecraft", legacyName), Collections.emptySet());
    }

    private static BlockEntry entryMetas(String legacyName, int... metaValues) {
        // Plain loop instead of a stream pipeline plus collector:
        // this runs for every state row at class load (over a
        // thousand rows), and the stream machinery was allocated
        // per row for a handful of metadata values. The set keeps
        // the same ruling -- duplicates collapse, the result is
        // unmodifiable -- and now also keeps declaration order,
        // which BlockEntry's freeze copy preserves.
        Set<Integer> metas = new LinkedHashSet<>();
        for (int meta : metaValues) {
            metas.add(meta);
        }
        return new BlockEntry(new NamespacedId("minecraft", legacyName),
                Collections.unmodifiableSet(metas));
    }

    private static BlockEntry nbtEntry(String legacyName,
                                       Map<String, PropertiesTokenizer.NbtValue> nbt) {
        return new BlockEntry(new NamespacedId("minecraft", legacyName),
                Collections.emptySet(), Collections.emptyMap(), nbt);
    }

    /**
     * Every metadata value below {@code bound} whose bits under
     * {@code mask} equal {@code value}. State families that pack
     * several properties into one metadata nibble (vine sides, tripwire
     * flags, cocoa age/facing) are registered through this instead of
     * listing the values each property value admits.
     */
    private static int[] metasMatching(int mask, int value) {
        return metasMatching(mask, value, 16);
    }

    private static int[] metasMatching(int mask, int value, int bound) {
        // Count-then-fill loop instead of a stream range/filter:
        // same ascending values below bound whose bits under mask
        // equal value, without a stream per state family at class
        // load.
        int count = 0;
        for (int meta = 0; meta < bound; meta++) {
            if ((meta & mask) == value) {
                count++;
            }
        }
        int[] metas = new int[count];
        int index = 0;
        for (int meta = 0; meta < bound; meta++) {
            if ((meta & mask) == value) {
                metas[index++] = meta;
            }
        }
        return metas;
    }

    private static void logVariants(String logName, String woodName, int typeOffset) {
        metas(logName, "log", typeOffset, typeOffset + 4, typeOffset + 8);
        meta(woodName, "log", typeOffset + 12);
    }

    private static void log2Variants(String logName, String woodName, int typeOffset) {
        int phantomTypeOffset = typeOffset + 2;
        metas(logName, "log2",
                typeOffset, typeOffset + 4, typeOffset + 8,
                phantomTypeOffset, phantomTypeOffset + 4, phantomTypeOffset + 8);
        metas(woodName, "log2", typeOffset + 12, phantomTypeOffset + 12);
    }

    private static void leafVariants(String modern, String legacy, int typeOffset) {
        metas(modern, legacy, typeOffset, typeOffset + 4, typeOffset + 8, typeOffset + 12);
    }

    private static void slabVariants(String modern, String legacy, int typeOffset) {
        metas(modern, legacy, typeOffset, typeOffset + 8);
    }

    private static void slabStates(String modern, String slabBlock, int typeOffset, String doubleBlock, int doubleMeta) {
        state(modern, "type", "bottom", entryMetas(slabBlock, typeOffset));
        state(modern, "type", "top", entryMetas(slabBlock, typeOffset + 8));
        state(modern, "type", "double", entryMetas(doubleBlock, doubleMeta));
    }

    private static void doublePlant(String modern, int variant) {
        int upper = 0x8 | variant;
        state(modern, "half", "lower", entryMetas("double_plant", variant));
        state(modern, "half", "upper", entryMetas("double_plant", upper));
    }

    private static void signRotation(String modern, int rotation) {
        state(modern, "rotation", String.valueOf(rotation), entryMetas("standing_sign", rotation));
    }

    private static void wallFacing(String modern, String legacy) {
        state(modern, "facing", "north", entryMetas(legacy, 2));
        state(modern, "facing", "south", entryMetas(legacy, 3));
        state(modern, "facing", "west", entryMetas(legacy, 4));
        state(modern, "facing", "east", entryMetas(legacy, 5));
    }

    private static void railShape(String shape, int meta) {
        state("rail", "shape", shape, entryMetas("rail", meta));
    }

    private static void repeaterFacing(String modern, String facing, int... metas) {
        state(modern, "facing", facing,
                entryMetas("unpowered_repeater", metas),
                entryMetas("powered_repeater", metas));
    }

    private static void repeaterDelay(String modern, String delay, int... metas) {
        state(modern, "delay", delay,
                entryMetas("unpowered_repeater", metas),
                entryMetas("powered_repeater", metas));
    }

    private static void comparatorFacing(String modern, String facing, int... metas) {
        state(modern, "facing", facing,
                entryMetas("unpowered_comparator", metas),
                entryMetas("powered_comparator", metas));
    }

    private static void comparatorMode(String mode, int... metas) {
        state("comparator", "mode", mode,
                entryMetas("unpowered_comparator", metas),
                entryMetas("powered_comparator", metas));
    }

    private static void poweredRailStates(String modern, String legacy) {
        state(modern, "shape", "north_south", entryMetas(legacy, 0, 8));
        state(modern, "shape", "east_west", entryMetas(legacy, 1, 9));
        state(modern, "shape", "ascending_east", entryMetas(legacy, 2, 10));
        state(modern, "shape", "ascending_west", entryMetas(legacy, 3, 11));
        state(modern, "shape", "ascending_north", entryMetas(legacy, 4, 12));
        state(modern, "shape", "ascending_south", entryMetas(legacy, 5, 13));
        state(modern, "powered", "false", entryMetas(legacy, 0, 1, 2, 3, 4, 5));
        state(modern, "powered", "true", entryMetas(legacy, 8, 9, 10, 11, 12, 13));
    }

    private static void buttonStates(String modern, String legacy) {
        state(modern, "face", "floor", entryMetas(legacy, 5, 13));
        state(modern, "face", "wall", entryMetas(legacy, 1, 2, 3, 4, 9, 10, 11, 12));
        state(modern, "face", "ceiling", entryMetas(legacy, 0, 8));
        state(modern, "powered", "false", entryMetas(legacy, 0, 1, 2, 3, 4, 5));
        state(modern, "powered", "true", entryMetas(legacy, 8, 9, 10, 11, 12, 13));
        state(modern, "facing", "east", entryMetas(legacy, 1, 9));
        state(modern, "facing", "west", entryMetas(legacy, 2, 10));
        state(modern, "facing", "south", entryMetas(legacy, 3, 11));
        state(modern, "facing", "north", entryMetas(legacy, 4, 12));
    }

    private static void pressurePlateStates(String modern, String legacy) {
        // Pressure plate metadata is just the powered bit.
        state(modern, "powered", "false", entryMetas(legacy, 0));
        state(modern, "powered", "true", entryMetas(legacy, 1));
    }

    private static void trapdoorStates(String modern, String legacy) {
        state(modern, "facing", "south", entryMetas(legacy, 0, 4, 8, 12));
        state(modern, "facing", "north", entryMetas(legacy, 1, 5, 9, 13));
        state(modern, "facing", "east", entryMetas(legacy, 2, 6, 10, 14));
        state(modern, "facing", "west", entryMetas(legacy, 3, 7, 11, 15));
        state(modern, "open", "false", entryMetas(legacy, 0, 1, 2, 3, 8, 9, 10, 11));
        state(modern, "open", "true", entryMetas(legacy, 4, 5, 6, 7, 12, 13, 14, 15));
        state(modern, "half", "bottom", entryMetas(legacy, 0, 1, 2, 3, 4, 5, 6, 7));
        state(modern, "half", "top", entryMetas(legacy, 8, 9, 10, 11, 12, 13, 14, 15));
    }

    private static void fenceGateStates(String modern, String legacy) {
        // Legacy metadata: facing in bits 0-1, open in bit 2, powered in
        // bit 3. The old rows stopped at meta 7, so a facing/open
        // predicate missed every powered gate (metas 8-15) and a
        // powered predicate had no row at all and widened to all metas.
        // in_wall has no legacy bit, so it stays unmapped on purpose.
        state(modern, "facing", "south", entryMetas(legacy, metasMatching(0b0011, 0b0000)));
        state(modern, "facing", "west", entryMetas(legacy, metasMatching(0b0011, 0b0001)));
        state(modern, "facing", "north", entryMetas(legacy, metasMatching(0b0011, 0b0010)));
        state(modern, "facing", "east", entryMetas(legacy, metasMatching(0b0011, 0b0011)));
        state(modern, "open", "false", entryMetas(legacy, metasMatching(0b0100, 0b0000)));
        state(modern, "open", "true", entryMetas(legacy, metasMatching(0b0100, 0b0100)));
        state(modern, "powered", "false", entryMetas(legacy, metasMatching(0b1000, 0b0000)));
        state(modern, "powered", "true", entryMetas(legacy, metasMatching(0b1000, 0b1000)));
    }

    private static void stairStates(String modern, String legacy) {
        state(modern, "facing", "east", entryMetas(legacy, 0, 4));
        state(modern, "facing", "west", entryMetas(legacy, 1, 5));
        state(modern, "facing", "south", entryMetas(legacy, 2, 6));
        state(modern, "facing", "north", entryMetas(legacy, 3, 7));
        state(modern, "half", "bottom", entryMetas(legacy, 0, 1, 2, 3));
        state(modern, "half", "top", entryMetas(legacy, 4, 5, 6, 7));
    }

    private static void doorStates(String modern, String legacy) {
        state(modern, "half", "lower", entryMetas(legacy, 0, 1, 2, 3, 4, 5, 6, 7));
        state(modern, "half", "upper", entryMetas(legacy, 8, 9, 10, 11));
        state(modern, "facing", "east", entryMetas(legacy, 0, 4));
        state(modern, "facing", "south", entryMetas(legacy, 1, 5));
        state(modern, "facing", "west", entryMetas(legacy, 2, 6));
        state(modern, "facing", "north", entryMetas(legacy, 3, 7));
        state(modern, "open", "false", entryMetas(legacy, 0, 1, 2, 3));
        state(modern, "open", "true", entryMetas(legacy, 4, 5, 6, 7));
        state(modern, "hinge", "left", entryMetas(legacy, 8, 10));
        state(modern, "hinge", "right", entryMetas(legacy, 9, 11));
        state(modern, "powered", "false", entryMetas(legacy, 8, 9));
        state(modern, "powered", "true", entryMetas(legacy, 10, 11));
    }

    private static void sixDirectionalStates(String modern, String legacy,
                                             String flagProp, String flagFalse, String flagTrue) {
        state(modern, "facing", "down", entryMetas(legacy, 0, 8));
        state(modern, "facing", "up", entryMetas(legacy, 1, 9));
        state(modern, "facing", "north", entryMetas(legacy, 2, 10));
        state(modern, "facing", "south", entryMetas(legacy, 3, 11));
        state(modern, "facing", "west", entryMetas(legacy, 4, 12));
        state(modern, "facing", "east", entryMetas(legacy, 5, 13));
        state(modern, flagProp, flagFalse, entryMetas(legacy, 0, 1, 2, 3, 4, 5));
        state(modern, flagProp, flagTrue, entryMetas(legacy, 8, 9, 10, 11, 12, 13));
    }

    private static void logAxisStates(String modern, int typeOffset) {
        state(modern, "axis", "y", entryMetas("log", typeOffset));
        state(modern, "axis", "x", entryMetas("log", typeOffset + 4));
        state(modern, "axis", "z", entryMetas("log", typeOffset + 8));
    }

    private static void woodAxisStates(String modern, int meta) {
        state(modern, "axis", "y", entryMetas("log", meta));
        state(modern, "axis", "x", entryMetas("log", meta));
        state(modern, "axis", "z", entryMetas("log", meta));
    }

    private static void wood2AxisStates(String modern, int meta, int phantomMeta) {
        state(modern, "axis", "y", entryMetas("log2", meta, phantomMeta));
        state(modern, "axis", "x", entryMetas("log2", meta, phantomMeta));
        state(modern, "axis", "z", entryMetas("log2", meta, phantomMeta));
    }

    private static void log2AxisStates(String modern, int typeOffset) {
        int phantom = typeOffset + 2;
        state(modern, "axis", "y", entryMetas("log2", typeOffset, phantom));
        state(modern, "axis", "x", entryMetas("log2", typeOffset + 4, phantom + 4));
        state(modern, "axis", "z", entryMetas("log2", typeOffset + 8, phantom + 8));
    }

    private static void pumpkinFacingStates(String modern, String legacy) {
        state(modern, "facing", "south", entryMetas(legacy, 0));
        state(modern, "facing", "west", entryMetas(legacy, 1));
        state(modern, "facing", "north", entryMetas(legacy, 2));
        state(modern, "facing", "east", entryMetas(legacy, 3));
    }

    private static void anvilFacingStates(String modern, int damageOffset) {
        state(modern, "facing", "south", entryMetas("anvil", damageOffset));
        state(modern, "facing", "west", entryMetas("anvil", damageOffset + 1));
        state(modern, "facing", "north", entryMetas("anvil", damageOffset + 2));
        state(modern, "facing", "east", entryMetas("anvil", damageOffset + 3));
    }

    private static void bedStates(String modern) {
        state(modern, "facing", "south", entryMetas("bed", 0, 4, 8, 12));
        state(modern, "facing", "west", entryMetas("bed", 1, 5, 9, 13));
        state(modern, "facing", "north", entryMetas("bed", 2, 6, 10, 14));
        state(modern, "facing", "east", entryMetas("bed", 3, 7, 11, 15));
        state(modern, "occupied", "false", entryMetas("bed", 0, 1, 2, 3, 8, 9, 10, 11));
        state(modern, "occupied", "true", entryMetas("bed", 4, 5, 6, 7, 12, 13, 14, 15));
        state(modern, "part", "foot", entryMetas("bed", 0, 1, 2, 3, 4, 5, 6, 7));
        state(modern, "part", "head", entryMetas("bed", 8, 9, 10, 11, 12, 13, 14, 15));
    }
}
