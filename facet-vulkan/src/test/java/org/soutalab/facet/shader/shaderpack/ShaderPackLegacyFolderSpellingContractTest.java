package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Set;

import org.junit.jupiter.api.Test;

// Perf seat 397 (#1822): legacyFolderSpelling built a stream
// pipeline on every dimension-folder resolve just to walk the
// folder set once and keep the lexicographically first
// case-insensitive spelling. The plain scan must keep that ruling
// exactly: the canonical spelling wins outright, among
// non-canonical spellings the lexicographically first wins
// regardless of set order, and no match is null.
class ShaderPackLegacyFolderSpellingContractTest {

    @Test
    void canonicalSpellingWinsOutright() {
        String canonical = "world0";
        assertSame(canonical, ShaderPack.legacyFolderSpelling(
                Set.of("WORLD0", "World0", "world0"), canonical));
        assertEquals("world-1", ShaderPack.legacyFolderSpelling(
                Set.of("WORLD-1", "world-1"), "world-1"));
    }

    @Test
    void lexicographicallyFirstNonCanonicalSpellingWins() {
        assertEquals("WORLD0", ShaderPack.legacyFolderSpelling(
                Set.of("World0", "WORLD0", "wOrLd0"), "world0"));
        assertEquals("WORLD0", ShaderPack.legacyFolderSpelling(
                Set.of("wOrLd0", "World0", "WORLD0"), "world0"));
        assertEquals("World0", ShaderPack.legacyFolderSpelling(
                Set.of("World0"), "world0"));
        assertEquals("WORLD-1", ShaderPack.legacyFolderSpelling(
                Set.of("World-1", "WORLD-1"), "world-1"));
    }

    @Test
    void noMatchIsNull() {
        assertNull(ShaderPack.legacyFolderSpelling(Set.of(), "world0"));
        assertNull(ShaderPack.legacyFolderSpelling(
                Set.of("world00", "world", "worlds0", "shaders"), "world0"));
    }

    @Test
    void equalsIgnoreCaseRulingIsKept() {
        // The old filter was canonicalFolder::equalsIgnoreCase, so
        // its Unicode case folding still decides a match: the
        // Kelvin sign folds to k.
        assertEquals("\u212aELVIN", ShaderPack.legacyFolderSpelling(
                Set.of("\u212aELVIN"), "kelvin"));
    }
}
