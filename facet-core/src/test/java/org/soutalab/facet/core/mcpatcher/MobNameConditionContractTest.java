package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Contract tests for the Random Entities {@code name.N} condition
 * (#5862 slice 1a): the CIT name grammar (exact, {@code !},
 * {@code pattern:}/{@code ipattern:}, {@code regex:}/{@code iregex:})
 * evaluated against the entity's custom name. On the original code
 * every {@code name.N} entry was retained never-matching with an
 * unsupported-key diagnostic, so the applied-condition assertions
 * below fail there.
 */
class MobNameConditionContractTest {

    private static MobRuleList parse(String props) {
        return MobRuleList.parse(McPatcherProperties.parse(props));
    }

    private static String resolve(MobRuleList rules, String name) {
        return RandomEntityResolver.resolveWithSeed(
                0, "base.png", List.of("base.png", "v2.png", "v3.png"), rules,
                0, 64, 0, "minecraft:plains", false, null, name);
    }

    @Test
    void exactNameGatesTheEntry() {
        MobRuleList rules = parse("skins.1=2\nname.1=Bob\nskins.2=3\n");
        assertFalse(rules.entries().get(0).neverMatches());
        assertTrue(rules.diagnostics().isEmpty(), () -> "diagnostics: " + rules.diagnostics());
        assertEquals("v2.png", resolve(rules, "Bob"));
        assertEquals("v3.png", resolve(rules, "Alice"), "a different name falls through");
        assertEquals("v3.png", resolve(rules, null), "an unnamed mob never matches a positive name");
        assertEquals("v3.png", resolve(rules, "bob"), "exact matching is case-sensitive");
        assertEquals("v3.png", resolve(rules, "Bob "), "no trimming of the live name");
    }

    @Test
    void nameWithSpacesIsOneValue() {
        MobRuleList rules = parse("skins.1=2\nname.1=Bob the Builder\nskins.2=3\n");
        assertEquals("v2.png", resolve(rules, "Bob the Builder"));
        assertEquals("v3.png", resolve(rules, "Bob"));
    }

    @Test
    void negatedNameMatchesUnnamedAndOthers() {
        MobRuleList rules = parse("skins.1=2\nname.1=!Bob\nskins.2=3\n");
        assertEquals("v3.png", resolve(rules, "Bob"));
        assertEquals("v2.png", resolve(rules, "Alice"));
        assertEquals("v2.png", resolve(rules, null),
                "negated-absent matches, mirroring CIT semantics");
    }

    @Test
    void patternAndRegexForms() {
        assertEquals("v2.png", resolve(parse("skins.1=2\nname.1=pattern:Bob*\nskins.2=3\n"), "Bobby"));
        assertEquals("v3.png", resolve(parse("skins.1=2\nname.1=pattern:Bob*\nskins.2=3\n"), "bobby"));
        assertEquals("v2.png", resolve(parse("skins.1=2\nname.1=ipattern:Bob*\nskins.2=3\n"), "bobby"));
        assertEquals("v2.png", resolve(parse("skins.1=2\nname.1=pattern:B?b\nskins.2=3\n"), "Bob"));
        assertEquals("v2.png", resolve(parse("skins.1=2\nname.1=regex:Pin(k)+y\nskins.2=3\n"), "Pinkky"));
        assertEquals("v3.png", resolve(parse("skins.1=2\nname.1=regex:Pin(k)+y\nskins.2=3\n"), "xPinkky"),
                "regex is a full match");
        assertEquals("v2.png", resolve(parse("skins.1=2\nname.1=iregex:bob\nskins.2=3\n"), "BOB"));
        assertEquals("v2.png", resolve(parse("skins.1=2\nname.1=!pattern:Bob*\nskins.2=3\n"), "Alice"));
        assertEquals("v3.png", resolve(parse("skins.1=2\nname.1=!pattern:Bob*\nskins.2=3\n"), "Bobby"));
    }

    @Test
    void formattingCodesCompareRaw() {
        MobRuleList rules = parse("skins.1=2\nname.1=§4§oPinky\nskins.2=3\n");
        assertEquals("v2.png", resolve(rules, "§4§oPinky"));
        assertEquals("v3.png", resolve(rules, "Pinky"), "codes are not stripped");
    }

    @Test
    void nonNamePrefixesStayPlainExactText() {
        // range:/exists:/raw: are CIT nbt forms, not name forms: a mob
        // literally named that way still matches exactly.
        MobRuleList rules = parse("skins.1=2\nname.1=range:1-3\nskins.2=3\n");
        assertEquals("v2.png", resolve(rules, "range:1-3"));
        assertEquals("v3.png", resolve(rules, "2"));
    }

    @Test
    void emptyAndInvalidRegexRefuseByName() {
        for (String props : List.of(
                "skins.1=2\nname.1=\nskins.2=3\n",
                "skins.1=2\nname.1=!\nskins.2=3\n",
                "skins.1=2\nname.1=regex:([a-\nskins.2=3\n",
                "skins.1=2\nname.1=!iregex:([a-\nskins.2=3\n")) {
            MobRuleList rules = parse(props);
            assertTrue(rules.entries().get(0).neverMatches(), props);
            assertEquals(1, rules.diagnostics().size(), props);
            assertTrue(rules.diagnostics().get(0).startsWith("entry .1 never matches: 'name.1' "),
                    () -> props + " -> " + rules.diagnostics());
            assertEquals("v3.png", resolve(rules, "Bob"), props);
        }
    }

    @Test
    void caseVariantAndLeadingZeroSpellings() {
        MobRuleList upper = parse("skins.1=2\nNAME.1=Bob\nskins.2=3\n");
        assertEquals("v2.png", resolve(upper, "Bob"));
        MobRuleList zero = parse("skins.1=2\nname.01=Bob\nskins.2=3\n");
        assertEquals("v2.png", resolve(zero, "Bob"));
        // Duplicate spellings for one entry fail closed in both orders.
        for (String props : List.of(
                "skins.1=2\nname.1=Bob\nname.01=Alice\nskins.2=3\n",
                "skins.1=2\nname.01=Alice\nname.1=Bob\nskins.2=3\n")) {
            MobRuleList dup = parse(props);
            assertTrue(dup.entries().get(0).neverMatches(), props);
            assertEquals("v3.png", resolve(dup, "Bob"), props);
            assertEquals("v3.png", resolve(dup, "Alice"), props);
        }
    }

    @Test
    void shorthandRoutesNeverMatchNameEntries() {
        MobRuleList rules = parse("skins.1=2\nname.1=!Bob\nskins.2=3\n");
        // The no-name shorthand has no name information, which is not
        // the same as an unnamed mob: even the negated entry, which
        // matches an unnamed mob through the full route, stays out.
        assertEquals("v3.png", RandomEntityResolver.resolveWithSeed(
                0, "base.png", List.of("base.png", "v2.png", "v3.png"), rules,
                0, 64, 0, "minecraft:plains", false, null));
        assertFalse(rules.entries().get(0).matches("minecraft:plains", 64, false, null));
        assertTrue(rules.entries().get(0).matches("minecraft:plains", 64, false, null, null));
    }

    @Test
    void nameCombinesWithOtherConditions() {
        MobRuleList rules = parse(
                "skins.1=2\nname.1=Bob\nbiomes.1=desert\nbaby.1=true\nskins.2=3\n");
        assertEquals("v3.png", resolve(rules, "Bob"), "biome and baby still gate");
        assertTrue(rules.entries().get(0).matches("minecraft:desert", 64, true, null, "Bob"));
        assertFalse(rules.entries().get(0).matches("minecraft:desert", 64, true, null, "Alice"));
    }

    @Test
    void neighbouringKeysStillFailClosed() {
        for (String condition : List.of(
                "colors.1=red", "collarColors.1=red", "health.1=50",
                "moonPhase.1=0", "dayTime.1=1000", "weather.1=rain",
                "nbt.1.display.Name=Bob")) {
            MobRuleList rules = parse("skins.1=2\nname.1=Bob\n" + condition + "\nskins.2=3\n");
            assertTrue(rules.entries().get(0).neverMatches(), condition);
            assertEquals("v3.png", resolve(rules, "Bob"), condition);
        }
    }
}
