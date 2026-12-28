package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for uppercase Random Mobs keys: the known
 * {@code skins.N}/{@code textures.N}/{@code weights.N}/{@code biomes.N}/
 * {@code heights.N}/{@code minHeight.N}/{@code maxHeight.N}/
 * {@code baby.N}/{@code professions.N}/{@code name.N} prefixes are recognised in any
 * case, like the baby/profession/biome values beside them and the
 * sibling CIT/CTM/Sky keys, instead of refusing the entry as an
 * unsupported condition. The exact canonical spelling wins over a case
 * variant with the same index text; unknown and garbled keys keep
 * failing closed.
 */
class MobUppercaseKeysContractTest {

    @Test
    void uppercaseEntryAppliesWithAllItsConditions() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "SKINS.1=2 3\nWEIGHTS.1=1 4\nBIOMES.1=plains\n"
                        + "HEIGHTS.1=60-70\nBABY.1=true\nPROFESSIONS.1=farmer\nNAME.1=Bob\n"));
        assertEquals(1, rules.entries().size());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals(List.of(2, 3), entry.skins());
        assertEquals(List.of(1, 4), entry.weights());
        assertEquals(Set.of("plains"), entry.biomes());
        assertEquals(List.of(new MobRuleList.HeightRange(60, 70)), entry.heights());
        assertEquals(Boolean.TRUE, entry.baby());
        assertEquals(Set.of(0), entry.professions());
        assertEquals("Bob", entry.name());
        assertTrue(entry.matches("plains", 64, true, 0, "Bob"));
        assertFalse(entry.matches("plains", 64, true, 0, "Alice"));
        assertFalse(entry.matches("desert", 64, true, 0, "Bob"));
        assertTrue(rules.diagnostics().isEmpty(), () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void mixedCaseTexturesAndHeightBoundsApply() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "Textures.1=4\nMINHEIGHT.1=10\nMaxHeight.1=20\n"));
        assertEquals(1, rules.entries().size());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals(List.of(4), entry.skins());
        assertEquals(List.of(new MobRuleList.HeightRange(10, 20)), entry.heights());
        assertTrue(entry.matches("plains", 15));
        assertFalse(entry.matches("plains", 21));
    }

    @Test
    void canonicalSpellingWinsOverCaseVariantWithSameIndexText() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "SKINS.1=9\nskins.1=2\nBIOMES.1=desert\nbiomes.1=plains\n"));
        assertEquals(1, rules.entries().size());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals(List.of(2), entry.skins());
        assertEquals(Set.of("plains"), entry.biomes());
    }

    @Test
    void unknownAndGarbledUppercaseKeysStillFailClosed() {
        MobRuleList unknown = MobRuleList.parse(McPatcherProperties.parse(
                "SKINS.1=2\nCOLORS.1=white\n"));
        assertEquals(1, unknown.entries().size());
        assertTrue(unknown.entries().get(0).neverMatches());
        assertTrue(unknown.diagnostics().stream().anyMatch(d ->
                        d.contains("unsupported condition key 'COLORS.1'")),
                () -> "diagnostics: " + unknown.diagnostics());

        MobRuleList garbled = MobRuleList.parse(McPatcherProperties.parse("SKINS=2\n"));
        assertEquals(1, garbled.entries().size());
        assertTrue(garbled.entries().get(0).neverMatches());
    }
}
