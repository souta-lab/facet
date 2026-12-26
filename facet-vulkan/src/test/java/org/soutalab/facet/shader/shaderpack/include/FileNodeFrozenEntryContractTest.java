package org.soutalab.facet.shader.shaderpack.include;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.google.common.collect.ImmutableList;

/**
 * A {@link FileNode} freezes one pack file's lines with its parsed
 * includes. The include graph only ever hands over a queued pack path
 * with the lines it just read, and mapping only ever gets a real
 * transform, so a null path, lines table, or transform is refused by
 * name instead of dying unnamed - or, for mapping an empty file,
 * silently succeeding.
 */
class FileNodeFrozenEntryContractTest {

    private static final AbsolutePackPath FILE =
            AbsolutePackPath.fromAbsolutePath("/shaders/main.glsl");

    @Test
    void nullPathIsRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new FileNode(null, ImmutableList.of("void main() {}")));
        assertEquals("path", e.getMessage());
    }

    @Test
    void nullLinesAreRefusedByName() {
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> new FileNode(FILE, null));
        assertEquals("lines", e.getMessage());
    }

    @Test
    void nullTransformIsRefusedByNameEvenForAnEmptyFile() {
        FileNode empty = new FileNode(FILE, ImmutableList.of());
        NullPointerException e = assertThrows(NullPointerException.class,
                () -> empty.map(null));
        assertEquals("transform", e.getMessage());
    }

    @Test
    void realPathLinesAndTransformStillWork() {
        FileNode node = new FileNode(FILE, ImmutableList.of("#include \"lib.glsl\"", "void main() {}"));
        assertEquals(FILE, node.getPath());
        assertEquals(2, node.getLines().size());
        assertTrue(node.getIncludes().containsKey(0));
        FileNode mapped = node.map((index, line) -> line);
        assertEquals(node.getLines(), mapped.getLines());
        assertEquals(node.getIncludes(), mapped.getIncludes());
    }
}
