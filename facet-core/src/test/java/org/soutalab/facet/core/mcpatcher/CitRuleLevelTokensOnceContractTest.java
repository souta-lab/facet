package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code CitRule.parse} tokenized {@code enchantmentLevels=} three
 * times (the expanded levels, the overspan level ranges and the
 * modded-name thresholds) and the {@code enchantments=} /
 * {@code enchantmentIDs=} list twice (ids and name thresholds), and
 * every tokenization also re-scanned the property map to find its
 * value. Each list is now split once in {@code parse} and the same
 * tokens feed every consumer; the rulings are unchanged, including
 * the alias choice ({@code enchantments=} wins for ids/thresholds
 * while {@code enchantmentIDs=} still feeds the id ranges) and the
 * positional pairing of level tokens to enchantment tokens.
 */
class CitRuleLevelTokensOnceContractTest {

    @Test
    void namedEnchantmentsPairLevelsByPosition() {
        CitRule rule = CitRule.parse(McPatcherProperties.parse(
                "items=minecraft:diamond_sword\n"
                        + "enchantments=sharpness examplemod:powerful\n"
                        + "enchantmentLevels=2-3 5-\n"),
                "levels.properties");
        assertEquals(List.of(16), rule.enchantmentIds());
        assertEquals(List.of(2, 3, 5), rule.enchantmentLevels());
        assertEquals(List.of(), rule.enchantmentIdRanges());
        assertEquals(List.of(), rule.enchantmentLevelRanges());
        assertEquals(Map.of("examplemod:powerful", 5), rule.enchantmentNameLevels());
    }

    @Test
    void legacyIdAliasFeedsIdsRangesAndThresholds() {
        CitRule rule = CitRule.parse(McPatcherProperties.parse(
                "items=minecraft:diamond_sword\n"
                        + "enchantmentIDs=16 examplemod:powerful 1-100000\n"
                        + "enchantmentLevels=4 7 1-100000\n"),
                "alias.properties");
        assertEquals(List.of(16), rule.enchantmentIds());
        assertEquals(List.of(4, 7), rule.enchantmentLevels());
        assertEquals(List.of(new CitRule.IntRange(1, 100000)),
                rule.enchantmentIdRanges());
        assertEquals(List.of(new CitRule.IntRange(1, 100000)),
                rule.enchantmentLevelRanges());
        assertEquals(Map.of("examplemod:powerful", 7), rule.enchantmentNameLevels());
    }

    @Test
    void enchantmentsWinForIdsWhileIdRangesStillRead() {
        CitRule rule = CitRule.parse(McPatcherProperties.parse(
                "items=minecraft:diamond_sword\n"
                        + "enchantments=protection\n"
                        + "enchantmentIDs=1-100000\n"
                        + "enchantmentLevels=3\n"),
                "both.properties");
        assertEquals(List.of(0), rule.enchantmentIds());
        assertEquals(List.of(3), rule.enchantmentLevels());
        assertEquals(List.of(new CitRule.IntRange(1, 100000)),
                rule.enchantmentIdRanges());
        assertEquals(List.of(), rule.enchantmentLevelRanges());
        assertEquals(Map.of(), rule.enchantmentNameLevels());
    }

    @Test
    void absentEnchantmentListsStayEmpty() {
        CitRule rule = CitRule.parse(McPatcherProperties.parse(
                "items=minecraft:stone\n"), "plain.properties");
        assertEquals(List.of(), rule.enchantmentIds());
        assertEquals(List.of(), rule.enchantmentLevels());
        assertEquals(List.of(), rule.enchantmentIdRanges());
        assertEquals(List.of(), rule.enchantmentLevelRanges());
        assertEquals(Map.of(), rule.enchantmentNameLevels());
    }
}
