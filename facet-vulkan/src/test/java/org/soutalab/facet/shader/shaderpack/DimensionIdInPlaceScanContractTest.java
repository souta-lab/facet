package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link DimensionId} lookup is asked at every world-pass head while a
 * pack is active, and a custom dimension's name used to pay a
 * lower-cased copy on every frame just to miss the spelling table
 * again. A plain lower-case ASCII name now proves its own miss in
 * place; anything carrying an upper-case or non-ASCII character keeps
 * the original locale lower-case ruling whole. The pre-change
 * exact-then-copy lookup below is the oracle every spelling is
 * checked against.
 */
class DimensionIdInPlaceScanContractTest {

    private static final Map<String, DimensionId> SPELLINGS = Map.ofEntries(
            Map.entry("minecraft:overworld", DimensionId.OVERWORLD),
            Map.entry("overworld", DimensionId.OVERWORLD),
            Map.entry("minecraft:the_nether", DimensionId.NETHER),
            Map.entry("nether", DimensionId.NETHER),
            Map.entry("the_nether", DimensionId.NETHER),
            Map.entry("minecraft:nether", DimensionId.NETHER),
            Map.entry("minecraft:the_end", DimensionId.END),
            Map.entry("the end", DimensionId.END),
            Map.entry("the_end", DimensionId.END),
            Map.entry("end", DimensionId.END),
            Map.entry("minecraft:end", DimensionId.END));

    /** The pre-change lookup: exact hit, else a lower-cased copy. */
    private static DimensionId oracleLookup(String name) {
        DimensionId exact = SPELLINGS.get(name);
        return exact != null ? exact : SPELLINGS.get(name.toLowerCase(Locale.ROOT));
    }

    private static void assertSameAsOracle(String name) {
        DimensionId expected = oracleLookup(name);
        assertEquals(Optional.ofNullable(expected), DimensionId.fromName(name), name);
        assertEquals(expected == null ? name : expected.getCanonicalId(),
                DimensionId.canonicalize(name), name);
    }

    @Test
    void pinnedSpellingsMatchOracle() {
        for (String name : new String[] {
                "overworld", "OVERWORLD", "Overworld", "minecraft:the_nether",
                "MINECRAFT:THE_NETHER", "The End", "the end", "END", "end",
                "twilight_forest", "Twilight_Forest", "TWILIGHT_FOREST",
                "legend", "the_nether_realm", "minecraft:overworld2",
                " overworld", "overworld ", "", "0", "-1", "a", "Z",
                "minecraf\u212A:overworld", "overworl\u212A",
                "\u0130", "end\u0130", "\u017f", "the_\u017fky",
                "\uff45\uff4e\uff44", "caf\u00e9", "CAF\u00c9"}) {
            assertSameAsOracle(name);
        }
        assertEquals("twilight_forest", DimensionId.canonicalize("twilight_forest", 7));
        assertEquals("legacy:dimension_7", DimensionId.canonicalize(null, 7));
        assertEquals("minecraft:the_nether", DimensionId.canonicalize(null, -1));
        assertThrows(NullPointerException.class, () -> DimensionId.fromName(null));
    }

    @Test
    void generatedSpellingsMatchOracle() {
        // Every accepted spelling under case flips and padding, plus
        // seeded random names over a mixed alphabet, must resolve
        // exactly as the copying lookup ruled them.
        int checked = 0;
        for (String spelling : SPELLINGS.keySet()) {
            for (String variant : new String[] {
                    spelling,
                    spelling.toUpperCase(Locale.ROOT),
                    Character.toUpperCase(spelling.charAt(0)) + spelling.substring(1),
                    " " + spelling,
                    spelling + " ",
                    spelling + "2",
                    spelling.replace('e', '\u212A'),
                    spelling.replace('i', '\u0130')}) {
                assertSameAsOracle(variant);
                checked++;
            }
        }
        Random random = new Random(1822L);
        String alphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ_: 0123456789"
                + "\u212A\u0130\u017f\u00e9\uff45";
        for (int i = 0; i < 4000; i++) {
            int length = random.nextInt(24);
            StringBuilder name = new StringBuilder(length);
            for (int j = 0; j < length; j++) {
                name.append(alphabet.charAt(random.nextInt(alphabet.length())));
            }
            assertSameAsOracle(name.toString());
            checked++;
        }
        assertEquals(88 + 4000, checked);
    }
}
