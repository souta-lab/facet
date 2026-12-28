package org.soutalab.facet.shader.shaderpack.include;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableList;

/**
 * The block-comment state scan now skips token-free lines by an
 * indexOf guard and starts at the first token where that is exact.
 * These pins hold the rulings the guard must not change: a quoted
 * {@code /*} opens nothing even when the quote precedes the first
 * slash by a wide margin, division slashes open nothing, the first
 * {@code *}{@code /} inside a block is the close and a later
 * {@code /*} on the same line reopens, and a line with no slash at
 * all never changes the state.
 */
class FileNodeCommentStateGuardContractTest {

    private static FileNode node(String... lines) {
        return new FileNode(AbsolutePackPath.fromAbsolutePath("/shaders/composite.fsh"),
                ImmutableList.copyOf(lines));
    }

    @Test
    void tokenFreeLinesNeverChangeState() {
        FileNode node = node(
                "uniform mat4 gbufferModelView;",
                "#include \"a.glsl\"",
                "vec3 color = texture(colortex0, uv).rgb;",
                "#include \"b.glsl\"");
        assertEquals(2, node.getIncludes().size());
        assertEquals("/shaders/a.glsl", node.getIncludes().get(1).getPathString());
        assertEquals("/shaders/b.glsl", node.getIncludes().get(3).getPathString());
    }

    @Test
    void quotedOpenerAfterFarQuoteOpensNothing() {
        FileNode node = node(
                "#include \"lib/*x.glsl\"",
                "#include \"a.glsl\"");
        assertEquals(2, node.getIncludes().size());
        assertEquals("/shaders/lib/*x.glsl", node.getIncludes().get(0).getPathString());
        assertEquals("/shaders/a.glsl", node.getIncludes().get(1).getPathString());
    }

    @Test
    void divisionSlashesOpenNothing() {
        FileNode node = node(
                "float x = a / b + c / d;",
                "#include \"a.glsl\"");
        assertEquals(1, node.getIncludes().size());
        assertEquals("/shaders/a.glsl", node.getIncludes().get(1).getPathString());
    }

    @Test
    void firstCloseEndsBlockAndLaterOpenerReopens() {
        FileNode node = node(
                "/* prose",
                "more prose */ float x; /* again",
                "#include \"old.glsl\"",
                "*/",
                "#include \"a.glsl\"");
        assertEquals(1, node.getIncludes().size());
        assertEquals("/shaders/a.glsl", node.getIncludes().get(4).getPathString());
    }

    @Test
    void blockLineWithoutCloseStaysInBlock() {
        FileNode node = node(
                "/* prose * not a close / either",
                "#include \"old.glsl\"",
                "*/",
                "#include \"a.glsl\"");
        assertEquals(1, node.getIncludes().size());
        assertEquals("/shaders/a.glsl", node.getIncludes().get(3).getPathString());
    }

    @Test
    void farLineCommentOpenerInsideItOpensNothing() {
        FileNode node = node(
                "float x = 1.0; // trailing /* note",
                "#include \"a.glsl\"");
        assertEquals(1, node.getIncludes().size());
        assertEquals("/shaders/a.glsl", node.getIncludes().get(1).getPathString());
    }
}
