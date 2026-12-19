package org.soutalab.facet.shader.shaderpack;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A const directive inside a block comment must not apply: the preprocessor
 * keeps comments ({@code Feature.KEEPCOMMENTS}), so the commented text reaches
 * {@link ConstDirectiveParser#findDirectives} and, without comment state in the
 * scan, a directive on its own line inside {@code /* ... *}{@code /} was
 * dispatched like a live one. The tests drive the production parser and judge
 * by the directives it returns.
 */
class ConstDirectiveParserBlockCommentContractTest {

    private static List<String> keys(String source) {
        return ConstDirectiveParser.findDirectives(source).stream()
                .map(directive -> directive.getKey() + "=" + directive.getValue())
                .toList();
    }

    @Test
    void directiveInsideMultiLineBlockCommentIsIgnored() {
        assertEquals(List.of("shadowMapResolution=2048"), keys("""
                /*
                const int shadowMapResolution = 8192;
                */
                const int shadowMapResolution = 2048;
                """));
    }

    @Test
    void directiveInsideSingleLineBlockCommentIsIgnored() {
        assertEquals(List.of(), keys("/* const int shadowMapResolution = 8192; */"));
    }

    @Test
    void unterminatedBlockCommentIgnoresTheRest() {
        assertEquals(List.of("shadowMapResolution=2048"), keys("""
                const int shadowMapResolution = 2048;
                /*
                const int shadowMapResolution = 8192;
                """));
    }

    @Test
    void liveDirectiveAfterBlockCommentOnSameLineApplies() {
        assertEquals(List.of("shadowMapResolution=2048"),
                keys("/* old: 8192 */ const int shadowMapResolution = 2048;"));
    }

    @Test
    void liveDirectiveWithInlineBlockCommentApplies() {
        assertEquals(List.of("shadowMapResolution=2048"),
                keys("const int shadowMapResolution /* default */ = 2048;"));
    }

    @Test
    void blockCommentOpenerInsideLineCommentDoesNotStartABlock() {
        assertEquals(List.of("shadowMapResolution=2048"), keys("""
                // /*
                const int shadowMapResolution = 2048;
                """));
    }

    @Test
    void blockCommentsDoNotNest() {
        assertEquals(List.of("shadowMapResolution=2048"),
                keys("/* /* */ const int shadowMapResolution = 2048;"));
    }
}
