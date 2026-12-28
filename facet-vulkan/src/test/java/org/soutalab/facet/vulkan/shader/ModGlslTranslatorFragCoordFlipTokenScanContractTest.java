package org.soutalab.facet.vulkan.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;

import org.junit.jupiter.api.Test;

/**
 * Perf seat 422 (#1822): the borrowed-present flip ran a regex {@code find} scan per
 * window-coordinate token to decide which wrappers to inject, then a {@code replaceAll}
 * scan per present token to rename it - up to ten whole-fragment scans - and the
 * referenced check ahead of it ran up to five more. One in-place whole-word scan now
 * renames every token and records which were present, and the referenced check is the
 * same scan stopping at the first token. Second-round audit of seat 422: both scans now
 * jump between indexOf candidate starts (gl_FragCoord / dFdy / gl_PointCoord), with a
 * scalar restart for a candidate-dense head, so a token-free fragment costs intrinsic
 * passes instead of a character walk. The ruling is exactly the old
 * {@code \b token \b} patterns.
 */
class ModGlslTranslatorFragCoordFlipTokenScanContractTest {

    private static String inject(StringBuilder fs, String fragment) throws Exception {
        Method method = ModGlslTranslator.class.getDeclaredMethod(
                "facet$injectFragCoordFlip", StringBuilder.class, String.class);
        method.setAccessible(true);
        return (String) method.invoke(null, fs, fragment);
    }

    @Test
    void everyTokenRenamesAndWrappersKeepTheirOrder() throws Exception {
        StringBuilder fs = new StringBuilder();
        String renamed = inject(fs,
                "a = gl_FragCoord.xy + dFdy(v) + dFdyFine(v) + dFdyCoarse(v) + gl_PointCoord;");
        assertEquals("a = facet_fragCoord().xy + facet_dFdy(v) + facet_dFdyFine(v)"
                + " + facet_dFdyCoarse(v) + facet_pointCoord();", renamed);
        String wrappers = fs.toString();
        int push = wrappers.indexOf("uniform FacetFragCoordFlip");
        int fragCoord = wrappers.indexOf("vec4 facet_fragCoord()");
        int dFdy = wrappers.indexOf("facet_dFdy(float");
        int dFdyFine = wrappers.indexOf("facet_dFdyFine(float");
        int dFdyCoarse = wrappers.indexOf("facet_dFdyCoarse(float");
        int pointCoord = wrappers.indexOf("vec2 facet_pointCoord()");
        assertTrue(0 <= push && push < fragCoord && fragCoord < dFdy && dFdy < dFdyFine
                && dFdyFine < dFdyCoarse && dFdyCoarse < pointCoord, wrappers);
    }

    @Test
    void onlyPresentTokensGetWrappers() throws Exception {
        StringBuilder fs = new StringBuilder();
        assertEquals("x = facet_dFdyFine(v);", inject(fs, "x = dFdyFine(v);"));
        assertTrue(fs.toString().contains("facet_dFdyFine(float"), fs.toString());
        assertFalse(fs.toString().contains("facet_dFdy(float"), fs.toString());
        assertFalse(fs.toString().contains("facet_fragCoord()"), fs.toString());
        assertFalse(fs.toString().contains("facet_pointCoord()"), fs.toString());
    }

    @Test
    void absentTokensReturnTheSameFragmentAndInjectNothing() throws Exception {
        String fragment = "void main() { color = texture(tex, uv); }";
        StringBuilder fs = new StringBuilder();
        assertSame(fragment, inject(fs, fragment));
        assertEquals("", fs.toString());
        assertFalse(ModGlslTranslator.facet$fragCoordFlipReferenced(fragment));
        assertFalse(ModGlslTranslator.facet$fragCoordFlipReferenced(""));
    }

    @Test
    void wordNeighboursRefuseAndOtherNeighboursAllow() throws Exception {
        String nearMiss = "xdFdy dFdy2 _gl_FragCoord gl_FragCoordX gl_PointCoord_ dFdyFine2";
        StringBuilder fs = new StringBuilder();
        assertSame(nearMiss, inject(fs, nearMiss));
        assertEquals("", fs.toString());
        assertFalse(ModGlslTranslator.facet$fragCoordFlipReferenced(nearMiss));

        // A non-ASCII letter is not a regex word character, so the token beside it renames.
        assertEquals("éfacet_fragCoord() facet_dFdy", inject(new StringBuilder(),
                "égl_FragCoord dFdy"));
        assertTrue(ModGlslTranslator.facet$fragCoordFlipReferenced("égl_FragCoord"));
        assertTrue(ModGlslTranslator.facet$fragCoordFlipReferenced("(gl_PointCoord)"));
    }

    @Test
    void repeatsAndEdgesRenameEveryOccurrence() throws Exception {
        assertEquals("facet_dFdy facet_dFdy,facet_fragCoord()",
                inject(new StringBuilder(), "dFdy dFdy,gl_FragCoord"));
        assertThrows(NullPointerException.class,
                () -> ModGlslTranslator.facet$fragCoordFlipReferenced(null));
    }

    @Test
    void candidateDenseHeadAndLateTokenKeepTheSameRulings() throws Exception {
        // Eight-plus candidate starts inside the first 512 characters take the scalar
        // restart; near misses among them still refuse and real tokens still rename.
        String dense = "gl_FragCoord dFdy gl_PointCoord dFdyFine dFdyCoarse "
                + "xgl_FragCoord dFdy2 gl_FragCoord gl_PointCoord dFdy "
                + "void main() { color = texture(tex, uv); }";
        StringBuilder fs = new StringBuilder();
        assertEquals("facet_fragCoord() facet_dFdy facet_pointCoord() facet_dFdyFine "
                + "facet_dFdyCoarse xgl_FragCoord dFdy2 facet_fragCoord() "
                + "facet_pointCoord() facet_dFdy void main() { color = texture(tex, uv); }",
                inject(fs, dense));
        assertTrue(ModGlslTranslator.facet$fragCoordFlipReferenced(dense));

        // A long token-free head with one late token takes the indexOf jumps.
        String late = "void main() { color = texture(tex, uv); }\n".repeat(30)
                + "a = gl_FragCoord.xy;";
        assertEquals("void main() { color = texture(tex, uv); }\n".repeat(30)
                        + "a = facet_fragCoord().xy;",
                inject(new StringBuilder(), late));
        assertTrue(ModGlslTranslator.facet$fragCoordFlipReferenced(late));

        // Overlapping and glued candidates are refused, the next whole word renames.
        String glued = "// a long enough head to take the jump scan\n"
                + "ggl_FragCoord gl_FragCoord dFdFdy dFdyFine2 dFdyFine";
        assertEquals("// a long enough head to take the jump scan\n"
                        + "ggl_FragCoord facet_fragCoord() dFdFdy dFdyFine2 facet_dFdyFine",
                inject(new StringBuilder(), glued));
    }
}
