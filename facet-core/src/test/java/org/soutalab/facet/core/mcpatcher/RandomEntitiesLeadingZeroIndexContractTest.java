package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for leading-zero Random Entities entry indices
 * (issue #2647): {@code skins.01} names entry 1 and is read through the
 * spelling the pack wrote, mixed spellings across prefixes form one
 * entry, and two spellings of one prefix fail closed.
 */
class RandomEntitiesLeadingZeroIndexContractTest {

    @Test
    void leadingZeroEntryAppliesWithAllItsConditions() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.01=2 3\nweights.01=1 4\nbiomes.01=plains\n"
                        + "heights.01=60-70\nbaby.01=true\nprofessions.01=farmer\n"));
        assertEquals(1, rules.entries().size());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertEquals(1, entry.index());
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals(List.of(2, 3), entry.skins());
        assertEquals(List.of(1, 4), entry.weights());
        assertEquals(Set.of("plains"), entry.biomes());
        assertEquals(List.of(new MobRuleList.HeightRange(60, 70)), entry.heights());
        assertEquals(Boolean.TRUE, entry.baby());
        assertEquals(Set.of(0), entry.professions());
        assertTrue(entry.matches("plains", 64, true, 0));
        assertFalse(entry.matches("desert", 64, true, 0));
        assertTrue(rules.diagnostics().isEmpty(), () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void mixedSpellingsAcrossPrefixesFormOneEntry() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.001=2\nbiomes.1=desert\nminHeight.01=10\nmaxHeight.1=20\n"
                        + "skins.2=3\n"));
        assertEquals(List.of(1, 2),
                rules.entries().stream().map(MobRuleList.Entry::index).toList());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals(List.of(2), entry.skins());
        assertEquals(Set.of("desert"), entry.biomes());
        assertEquals(List.of(new MobRuleList.HeightRange(10, 20)), entry.heights());
        assertTrue(entry.matches("desert", 15));
        assertFalse(entry.matches("desert", 21));
    }

    @Test
    void texturesLeadingZeroAndCanonicalNeighbourUnchanged() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "textures.01=4\nskins.2=3\nbiomes.2=plains\n"));
        assertEquals(2, rules.entries().size());
        assertEquals(List.of(4), rules.entries().get(0).skins());
        assertFalse(rules.entries().get(0).neverMatches());
        assertEquals(List.of(3), rules.entries().get(1).skins());
        assertTrue(rules.entries().get(1).matches("plains", 64));
        assertTrue(rules.diagnostics().isEmpty(), () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void duplicateSpellingsOfOnePrefixFailClosedNamingBothKeys() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.1=2\nskins.01=3\nskins.2=4\n"));
        assertEquals(2, rules.entries().size());
        assertTrue(rules.entries().get(0).neverMatches());
        assertFalse(rules.entries().get(0).matches("plains", 64));
        assertFalse(rules.entries().get(1).neverMatches());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("duplicate 'skins.1'/'skins.01'")),
                () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void duplicateConditionSpellingsFailClosedToo() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.01=2\nbiomes.1=plains\nbiomes.01=desert\n"));
        assertEquals(1, rules.entries().size());
        assertTrue(rules.entries().get(0).neverMatches());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("duplicate 'biomes.1'/'biomes.01'")),
                () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void diagnosticsNameTheKeyAsWritten() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.01=x\nweights.01=\n"));
        assertEquals(1, rules.entries().size());
        assertTrue(rules.entries().get(0).neverMatches());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("'skins.01' has no parseable skin index")),
                () -> "diagnostics: " + rules.diagnostics());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("'weights.01' has no weight")),
                () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void unsupportedConditionOnLeadingZeroEntryStillRefuses() {
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.01=2\ncolors.01=white\n"));
        assertEquals(1, rules.entries().size());
        assertTrue(rules.entries().get(0).neverMatches());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("unsupported condition key 'colors.01'")),
                () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void nameConditionOnLeadingZeroEntryApplies() {
        // name.N is supported since #5862 slice 1a, leading-zero
        // spelling included, like every other condition prefix.
        MobRuleList rules = MobRuleList.parse(McPatcherProperties.parse(
                "skins.01=2\nname.01=Bob\n"));
        assertEquals(1, rules.entries().size());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertTrue(entry.matches("plains", 64, false, null, "Bob"));
        assertFalse(entry.matches("plains", 64, false, null, "Alice"));
        assertFalse(entry.matches("plains", 64, false, null, null));
        assertTrue(rules.diagnostics().isEmpty(), () -> "diagnostics: " + rules.diagnostics());
    }
}
