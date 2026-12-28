package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * The {@code MobRuleList.parse} key scan reads each entry key's head,
 * prefix and index text in place instead of cutting substrings out of
 * every key (the index text up to three times) at pack load. The scan
 * keeps the substring form's verdicts exactly: case variants and
 * leading-zero spellings land as before, the canonical spelling still
 * wins a same-index-text duplicate, other duplicates, garbled and
 * overflowing indices and Unicode lookalike prefixes still fail
 * closed naming the key as written.
 */
class MobKeyScanInPlaceContractTest {

    private static MobRuleList parse(String props) {
        return MobRuleList.parse(McPatcherProperties.parse(props));
    }

    @Test
    void caseVariantAndLongLeadingZeroKeysLand() {
        MobRuleList rules = parse(
                "SKINS.00000000000000000001=2 3\nMINHEIGHT.1=10\nMaxHeight.01=20\n"
                        + "biomes.1=plains\n");
        assertEquals(1, rules.entries().size());
        MobRuleList.Entry entry = rules.entries().get(0);
        assertEquals(1, entry.index());
        assertFalse(entry.neverMatches(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals(List.of(2, 3), entry.skins());
        assertTrue(entry.matches("plains", 15));
        assertFalse(entry.matches("plains", 21));
        assertTrue(rules.diagnostics().isEmpty(), () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void canonicalSpellingWinsSameIndexTextEitherOrder() {
        MobRuleList variantFirst = parse("SKINS.1=9\nskins.1=2\n");
        assertFalse(variantFirst.entries().get(0).neverMatches(),
                () -> "diagnostics: " + variantFirst.diagnostics());
        assertEquals(List.of(2), variantFirst.entries().get(0).skins());

        MobRuleList canonicalFirst = parse("skins.1=2\nSKINS.1=9\n");
        assertFalse(canonicalFirst.entries().get(0).neverMatches(),
                () -> "diagnostics: " + canonicalFirst.diagnostics());
        assertEquals(List.of(2), canonicalFirst.entries().get(0).skins());
    }

    @Test
    void differentIndexTextDuplicatesStillFailClosed() {
        MobRuleList rules = parse("skins.01=2\nSKINS.1=3\n");
        assertEquals(1, rules.entries().size());
        assertTrue(rules.entries().get(0).neverMatches());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("duplicate 'skins.01'/'SKINS.1'")),
                () -> "diagnostics: " + rules.diagnostics());
    }

    @Test
    void overflowIndicesStillRefuseNamingTheIndexAsWritten() {
        MobRuleList plain = parse("skins.2147483648=2\n");
        assertTrue(plain.entries().get(0).neverMatches());
        assertTrue(plain.diagnostics().stream().anyMatch(d ->
                        d.contains("entry .2147483648 never matches")),
                () -> "diagnostics: " + plain.diagnostics());

        MobRuleList padded = parse("skins.0002147483648=2\n");
        assertTrue(padded.entries().get(0).neverMatches());
        assertTrue(padded.diagnostics().stream().anyMatch(d ->
                        d.contains("entry .0002147483648 never matches")),
                () -> "diagnostics: " + padded.diagnostics());

        MobRuleList multiDot = parse("skins.1=2\nnbt.2147483648.tag=x\n");
        assertTrue(multiDot.diagnostics().stream().anyMatch(d ->
                        d.contains("entry .2147483648 never matches")),
                () -> "diagnostics: " + multiDot.diagnostics());
    }

    @Test
    void garbledAndLookalikeKeysStillFailClosed() {
        MobRuleList garbled = parse("skins.1a=2\n");
        assertEquals(1, garbled.entries().get(0).index());
        assertTrue(garbled.entries().get(0).neverMatches());

        MobRuleList signed = parse("skins.+2=2\nskins.-3=3\n");
        assertEquals(List.of(2, 3),
                signed.entries().stream().map(MobRuleList.Entry::index).toList());
        assertTrue(signed.entries().stream().allMatch(MobRuleList.Entry::neverMatches));

        MobRuleList unnumbered = parse("skins.abc=2\n");
        assertTrue(unnumbered.entries().get(0).neverMatches());
        assertTrue(unnumbered.diagnostics().stream().anyMatch(d ->
                        d.contains("garbled key 'skins.abc'")),
                () -> "diagnostics: " + unnumbered.diagnostics());

        MobRuleList lookalike = parse("skins.1=2\n\u017fkins.1=3\n");
        assertTrue(lookalike.entries().get(0).neverMatches());
        assertTrue(lookalike.diagnostics().stream().anyMatch(d ->
                        d.contains("unsupported condition key '\u017fkins.1'")),
                () -> "diagnostics: " + lookalike.diagnostics());

        MobRuleList unicodeDigit = parse("skins.\u0661=2\n");
        assertTrue(unicodeDigit.entries().get(0).neverMatches());
    }

    @Test
    void multiDotAndUnknownKeysUnchanged() {
        MobRuleList rules = parse("skins.1=2\nnbt.1.tag=x\nname.1=Bob\n");
        assertEquals(1, rules.entries().size());
        assertTrue(rules.entries().get(0).neverMatches());
        assertTrue(rules.diagnostics().stream().anyMatch(d ->
                        d.contains("unsupported condition key 'nbt.1.tag'")),
                () -> "diagnostics: " + rules.diagnostics());
        // name.1 is a supported condition since #5862 slice 1a: it
        // parses onto the entry and carries no diagnostic.
        assertEquals("Bob", rules.entries().get(0).name());
        assertTrue(rules.diagnostics().stream().noneMatch(d -> d.contains("'name.1'")),
                () -> "diagnostics: " + rules.diagnostics());
    }
}
