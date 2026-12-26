package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * {@code CustomColors.resolve} runs per grass/foliage/water block and
 * drops any {@code namespace:} prefix from the biome name it looks
 * up; the per-biome key segment at pack load is normalised the same
 * way. Both used to ASCII-lower the whole name first and cut the
 * namespace off after, so an uppercase namespace paid a
 * {@code StringBuilder} copy of namespace and tail together plus a
 * substring copy of the tail, and an uppercase tail paid for a
 * builder seeded with the namespace too. ASCII lowering never
 * creates or removes a colon, so the name is now cut at the first
 * colon first and only the tail is lowered. The lookup key is
 * character-identical for every spelling, and a bare lowercase name
 * still comes back unchanged with no allocation.
 */
class CustomColorsBiomeTailContractTest {

    /** The old composition: lower the whole name, then cut. */
    private static String oldLookupName(String biomeName) {
        String name = CustomColors.asciiLowerCase(biomeName);
        int colon = name.indexOf(':');
        return colon >= 0 ? name.substring(colon + 1) : name;
    }

    @Test
    void lookupNameMatchesTheOldComposition() {
        String[] names = {
            "plains", "PLAINS", "Dark_Forest", "minecraft:plains",
            "MINECRAFT:plains", "minecraft:PLAINS", "MineCraft:Dark_Forest",
            "a:b:c", "A:B:C", ":plains", "minecraft:", ":", "",
            "minecraft:dark_forest", "mod-id:biome.name",
            "dar\u212a_forest", "MINECRAFT:dar\u212a_forest",
            "\u00c4rmor:PLAINS", "minecraft:\u00c4rmor",
            " plains ", "minecraft: plains", "minecraft :plains",
        };
        for (String name : names) {
            assertEquals(oldLookupName(name), CustomColors.biomeLookupName(name),
                    "lookup key for <" + name + ">");
        }
        assertEquals("plains", CustomColors.biomeLookupName("MINECRAFT:plains"));
        assertEquals("b:c", CustomColors.biomeLookupName("A:B:C"));
        assertEquals("", CustomColors.biomeLookupName("minecraft:"));
    }

    @Test
    void bareLowercaseNameStillAllocatesNothing() {
        String bare = new String("dark_forest");
        assertSame(bare, CustomColors.biomeLookupName(bare));
        String kelvin = new String("dar\u212a_forest");
        assertSame(kelvin, CustomColors.biomeLookupName(kelvin));
    }

    @Test
    void perBiomeColoursResolveAsBefore() {
        CustomColors colors = CustomColors.parse(McPatcherProperties.parse(
                "grass.MINECRAFT\\:PLAINS=112233\n"
                        + "foliage.dark_forest=445566\n"
                        + "water=778899\n"));
        assertTrue(colors.unsupportedKeys().isEmpty(),
                "uppercase namespaced key is honoured: " + colors.unsupportedKeys());
        assertEquals(0x112233,
                colors.resolve(CustomColors.Channel.GRASS, "minecraft:plains", 0.5, 0.5, 0x999999));
        assertEquals(0x112233,
                colors.resolve(CustomColors.Channel.GRASS, "MINECRAFT:PLAINS", 0.5, 0.5, 0x999999));
        assertEquals(0x112233,
                colors.resolve(CustomColors.Channel.GRASS, "plains", 0.5, 0.5, 0x999999));
        assertEquals(0x445566,
                colors.resolve(CustomColors.Channel.FOLIAGE, "MINECRAFT:Dark_Forest", 0.5, 0.5, 0x999999));
        assertEquals(0x778899,
                colors.resolve(CustomColors.Channel.WATER, "minecraft:plains", 0.5, 0.5, 0x999999));
        assertEquals(0x999999,
                colors.resolve(CustomColors.Channel.GRASS, "minecraft:desert", 0.5, 0.5, 0x999999));
        assertEquals(0x999999,
                colors.resolve(CustomColors.Channel.GRASS, null, 0.5, 0.5, 0x999999));
    }
}
