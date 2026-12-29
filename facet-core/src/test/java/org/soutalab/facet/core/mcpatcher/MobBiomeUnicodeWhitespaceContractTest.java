package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Biome-id whitespace is ASCII: a Unicode-whitespace/FS-GS-RS-US-only
 * biome id is a literal differing name, not a blank one. Only an
 * ASCII-blank id is blank; {@code String.isBlank} also reads the
 * Unicode/control forms as blank, so such an id refused even an
 * exclusion-only entry instead of matching like any other differing
 * biome (which an NBSP-only id already did).
 */
class MobBiomeUnicodeWhitespaceContractTest {

    private static MobRuleList.Entry exclusionOnly() {
        return new MobRuleList.Entry(
                1, false, List.of(1), List.of(1),
                Set.of(), Set.of("desert"), List.of(), null, Set.of(), null, false);
    }

    private static MobRuleList.Entry inclusionOnly() {
        return new MobRuleList.Entry(
                1, false, List.of(1), List.of(1),
                Set.of("plains"), Set.of(), List.of(), null, Set.of(), null, false);
    }

    @Test
    void unicodeWhitespaceOnlyBiomeIsLiteralNotBlank() {
        MobRuleList.Entry entry = exclusionOnly();
        assertTrue(entry.matchesBiome("\u2003"));
        assertTrue(entry.matchesBiome("\u001c"));
        assertTrue(entry.matchesBiome("\u001f"));
        assertTrue(entry.matchesBiome("\u00a0"));
        // A literal differing name still misses an inclusion list.
        assertFalse(inclusionOnly().matchesBiome("\u2003"));
    }

    @Test
    void asciiBlankAndCanonicalBiomesAreUnchanged() {
        MobRuleList.Entry entry = exclusionOnly();
        assertTrue(entry.matchesBiome("plains"));
        assertTrue(entry.matchesBiome("minecraft:plains"));
        assertFalse(entry.matchesBiome("desert"));
        assertFalse(entry.matchesBiome(""));
        assertFalse(entry.matchesBiome("  \t\u000b\f"));
        assertFalse(entry.matchesBiome(null));
        assertTrue(inclusionOnly().matchesBiome("plains"));
        assertFalse(inclusionOnly().matchesBiome("desert"));
    }
}
