package org.soutalab.facet.vulkan.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * A layout qualifier list's comma tokens are read from bounds in the list
 * itself instead of {@code split(",")} copying every raw token and the trim
 * copying each padded token again. The ruling is unchanged: non-empty
 * trimmed tokens in written order, with the block rewrite's ASCII-only trim
 * and the image-format scan's Unicode strip kept as separate alphabets.
 */
class ModGlslTranslatorLayoutCommaTokensContractTest {

    @Test
    void blockLayoutTokensKeepWrittenOrderAndPads() {
        assertEquals(List.of("std140", "binding = 1"),
                ModGlslTranslator.layoutCommaTokens("std140, binding = 1", false));
        assertEquals(List.of("set = 0", "std430", "shared"),
                ModGlslTranslator.layoutCommaTokens(" set = 0 ,\tstd430\n, shared ", false));
        // Control and em-space pads are not ASCII token whitespace: they
        // stay on the token, unrecognised, exactly as layoutToken ruled.
        assertEquals(List.of("\u0001std140", "std430\u0002"),
                ModGlslTranslator.layoutCommaTokens("\u0001std140, std430\u0002", false));
        assertEquals(List.of("\u2003std140"),
                ModGlslTranslator.layoutCommaTokens("\u2003std140", false));
    }

    @Test
    void imageLayoutTokensStripUnicodePads() {
        assertEquals(List.of("rgba8", "binding = 2"),
                ModGlslTranslator.layoutCommaTokens("rgba8, binding = 2", true));
        assertEquals(List.of("rgba16f", "std430"),
                ModGlslTranslator.layoutCommaTokens("\u2003rgba16f\u2003, std430", true));
        assertEquals(List.of("r32ui"),
                ModGlslTranslator.layoutCommaTokens("\u001cr32ui\u001d", true));
    }

    @Test
    void emptyTokensAreSkippedInBothAlphabets() {
        for (boolean unicodeStrip : new boolean[] {false, true}) {
            assertEquals(List.of(), ModGlslTranslator.layoutCommaTokens("", unicodeStrip));
            assertEquals(List.of(), ModGlslTranslator.layoutCommaTokens(",", unicodeStrip));
            assertEquals(List.of(), ModGlslTranslator.layoutCommaTokens(" , , ", unicodeStrip));
            assertEquals(List.of("std140"),
                    ModGlslTranslator.layoutCommaTokens(",std140,", unicodeStrip));
            assertEquals(List.of("std140", "packed"),
                    ModGlslTranslator.layoutCommaTokens("std140,,packed,,", unicodeStrip));
        }
    }
}
