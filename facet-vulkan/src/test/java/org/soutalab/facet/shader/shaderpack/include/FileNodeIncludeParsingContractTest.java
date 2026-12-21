package org.soutalab.facet.shader.shaderpack.include;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableList;

/**
 * Contract for issue #433: {@link FileNode}'s #include parsing must accept the spaced,
 * no-space, and tab-separated quoted forms, must ignore lookalike directives such as
 * {@code #included}, and must turn malformed lines (a lone directive, an empty target,
 * a one-sided quote) into counted parse errors — never a
 * {@link StringIndexOutOfBoundsException} and never a corrupt resolved path.
 */
class FileNodeIncludeParsingContractTest {

    private static final AbsolutePackPath FILE =
            AbsolutePackPath.fromAbsolutePath("/shaders/main.glsl");
    private static final AbsolutePackPath LIB =
            AbsolutePackPath.fromAbsolutePath("/shaders/lib.glsl");

    private static FileNode node(String... lines) {
        return new FileNode(FILE, ImmutableList.copyOf(lines));
    }

    @Test
    void spacedQuotedFormParsesAsBefore() {
        FileNode node = node("#include \"lib.glsl\"");
        assertEquals(LIB, node.getIncludes().get(0));
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void noSpaceQuotedFormParses() {
        FileNode node = node("#include\"lib.glsl\"");
        assertEquals(LIB, node.getIncludes().get(0));
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void tabSeparatedQuotedFormParses() {
        FileNode node = node("#include\t\"lib.glsl\"");
        assertEquals(LIB, node.getIncludes().get(0));
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void bareUnquotedFormStillParses() {
        FileNode node = node("#include lib.glsl");
        assertEquals(LIB, node.getIncludes().get(0));
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void loneDirectiveIsCountedErrorNotException() {
        long before = FileNode.malformedIncludeLineCount();
        FileNode node = node("#include");
        assertTrue(node.getIncludes().isEmpty());
        assertEquals(1, node.getMalformedIncludeLines());
        assertEquals(before + 1, FileNode.malformedIncludeLineCount());
    }

    @Test
    void directiveWithOnlyWhitespaceIsCountedError() {
        FileNode node = node("#include   ");
        assertTrue(node.getIncludes().isEmpty());
        assertEquals(1, node.getMalformedIncludeLines());
    }

    @Test
    void lookalikeDirectiveIsNotAnInclude() {
        FileNode node = node("#included \"lib.glsl\"");
        assertTrue(node.getIncludes().isEmpty());
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void openingQuoteOnlyIsCountedError() {
        FileNode node = node("#include \"lib.glsl");
        assertTrue(node.getIncludes().isEmpty());
        assertEquals(1, node.getMalformedIncludeLines());
    }

    @Test
    void closingQuoteOnlyIsCountedError() {
        FileNode node = node("#include lib.glsl\"");
        assertTrue(node.getIncludes().isEmpty());
        assertEquals(1, node.getMalformedIncludeLines());
    }

    @Test
    void emptyQuotedTargetIsCountedError() {
        FileNode node = node("#include \"\"");
        assertTrue(node.getIncludes().isEmpty());
        assertEquals(1, node.getMalformedIncludeLines());
    }

    @Test
    void backslashRelativeIncludeResolvesLikeSlashForm() {
        FileNode node = node("#include \"lib\\common.glsl\"");
        assertEquals(AbsolutePackPath.fromAbsolutePath("/shaders/lib/common.glsl"),
                node.getIncludes().get(0));
        assertEquals(0, node.getMalformedIncludeLines());
    }

    @Test
    void backslashParentIncludeNormalisesDotDot() {
        FileNode node = node("#include \"..\\common.glsl\"");
        assertEquals(AbsolutePackPath.fromAbsolutePath("/common.glsl"),
                node.getIncludes().get(0));
    }

    @Test
    void backslashAbsoluteIncludeResolvesFromPackRoot() {
        FileNode node = node("#include \"\\shaders\\lib.glsl\"");
        assertEquals(LIB, node.getIncludes().get(0));
    }

    @Test
    void backslashDotDotClampsAtPackRootLikeSlashForm() {
        FileNode node = node("#include \"..\\..\\outside.glsl\"");
        assertEquals(AbsolutePackPath.fromAbsolutePath("/outside.glsl"),
                node.getIncludes().get(0));
        assertEquals(node("#include \"../../outside.glsl\"").getIncludes().get(0),
                node.getIncludes().get(0));
    }

    @Test
    void malformedLineDoesNotDisturbNeighbouringIncludes() {
        FileNode node = node(
                "#include \"lib.glsl\"",
                "#include",
                "#include \"lib.glsl\"");
        assertEquals(2, node.getIncludes().size());
        assertEquals(LIB, node.getIncludes().get(0));
        assertEquals(LIB, node.getIncludes().get(2));
        assertEquals(1, node.getMalformedIncludeLines());
    }
}
