package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A const directive inside a block comment is commented out, not live:
 * it must not be counted, and a commented value must not override the
 * live directive a pack actually declares.
 */
class ConstDirectiveBlockCommentContractTest {

    private static List<String> values(String source) {
        return ConstDirectiveParser.findDirectives(source).stream()
                .map(d -> d.getKey() + "=" + d.getValue())
                .toList();
    }

    @Test
    void blockCommentedDirectivesAreNotCounted() {
        assertEquals(List.of("shadowMapResolution=2048"), values("""
                const int shadowMapResolution = 2048;
                /*
                const int shadowMapResolution = 1024;
                */
                """), "the commented-out value must not override the live one");
        assertTrue(values("/* const int shadowMapResolution = 1024; */\n").isEmpty(),
                "a lone block-commented directive is not a directive");
        assertTrue(values("/*\nconst int shadowMapResolution = 1024;\n").isEmpty(),
                "an unterminated block comment comments out the rest");
        assertEquals(List.of("shadowMapResolution=2048"), values(
                "/* old: const int shadowMapResolution = 1024; */ "
                        + "const int shadowMapResolution = 2048;\n"),
                "a live directive after a closed block on the same line stays live");
    }

    @Test
    void liveDirectivesAndCommentNeighboursStillWork() {
        assertEquals(List.of("shadowMapResolution=2048", "shadowDistance=128.0"), values("""
                const int shadowMapResolution = 2048;
                const float shadowDistance = 128.0;
                """));
        assertEquals(List.of("shadowMapResolution=2048"), values("""
                // /* this line comment starts no block
                const int shadowMapResolution = 2048;
                """), "a /* inside a // comment must not blank the next line");
        assertEquals(List.of("shadowMapResolution=2048"), values("""
                /* // still inside the block
                const int shadowMapResolution = 1024;
                */
                const int shadowMapResolution = 2048;
                """), "a // inside a block comment ends nothing");
    }
}
