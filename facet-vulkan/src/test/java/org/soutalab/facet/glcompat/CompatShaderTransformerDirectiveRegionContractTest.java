package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Perf seat 444 (#1822): the directive-name, macro-name and macro-operand
 * matchers each copied the rest of the line with
 * {@code line.substring(directiveOffset + 1)} before an anchored
 * {@code lookingAt} match, so every directive line at pack load paid a copy
 * of everything after the {@code '#'} (a long {@code #define} body included).
 * The matchers now run on a region of the original line anchored just after
 * the {@code '#'}; the patterns carry no boundary or lookbehind that could
 * read before that anchor, so every ruling below is exactly as before.
 */
class CompatShaderTransformerDirectiveRegionContractTest {

    @Test
    void directiveNamesRuleAsBefore() {
        assertEquals("define", CompatShaderTransformer.directiveName("#define FOO 1", 0));
        assertEquals("define", CompatShaderTransformer.directiveName("  # define FOO 1", 2));
        assertEquals("define", CompatShaderTransformer.directiveName("\t#\tDEFINE\tFOO 1", 1));
        assertEquals("ifdef", CompatShaderTransformer.directiveName("#IFDEF FOO", 0));
        assertEquals("version", CompatShaderTransformer.directiveName("#version 330 core", 0));
        // Digits and underscores end the name, as the [A-Za-z]+ pattern ruled.
        assertEquals("define", CompatShaderTransformer.directiveName("#define2 FOO", 0));
        assertEquals("define", CompatShaderTransformer.directiveName("#define_x FOO", 0));
    }

    @Test
    void namelessDirectivesStayEmpty() {
        assertEquals("", CompatShaderTransformer.directiveName("#", 0));
        assertEquals("", CompatShaderTransformer.directiveName("# ", 0));
        assertEquals("", CompatShaderTransformer.directiveName("#123", 0));
        assertEquals("", CompatShaderTransformer.directiveName("#_define FOO", 0));
        // Only space/tab pad the name: a form-feed pad is not skipped.
        assertEquals("", CompatShaderTransformer.directiveName("#\fdefine FOO", 0));
        assertEquals("", CompatShaderTransformer.directiveName("  #", 2));
    }

    @Test
    void offsetIsRespectedNotRescanned() {
        // The '#' need not sit at the line start, and text before it (here a
        // longer word ending in the directive name) must not leak into the
        // match: the region anchor is just after the '#'.
        assertEquals("undef", CompatShaderTransformer.directiveName("xxdefine #undef FOO", 9));
        assertEquals("else", CompatShaderTransformer.directiveName("    #else", 4));
    }
}
