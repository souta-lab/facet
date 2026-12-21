package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import com.google.common.collect.ImmutableList;

/**
 * The {@code indirect.<pass>} pointer is handed to {@code vkCmdDispatchIndirect}
 * with no downstream validation: {@code PackSsboArena.fill} passes the offset
 * through and creates a scratch slot for an undeclared buffer index. A negative
 * or reserved (9+) buffer, a negative or unaligned offset (a
 * {@code VkDispatchIndirectCommand} is three {@code uint32}s, so the offset must
 * be 4-byte aligned), and extra trailing tokens therefore have to be
 * log-and-dropped at parse time, like the neighbouring {@code size.buffer} /
 * {@code blend} handlers, instead of reaching the dispatch as undefined
 * behaviour. The buffer range matches {@code parseBufferObject}: SSBO 0-8.
 */
class ShaderPropertiesIndirectContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void validPointersLand(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                indirect.composite = 0 0
                indirect.composite1 = 8 16
                indirect.prepare = 2\t4096
                """);

        assertEquals(3, properties.getIndirectPointers().size(),
                "boundary buffers 0 and 8 and aligned offsets land: "
                        + properties.getIndirectPointers().keySet());
        IndirectPointer first = properties.getIndirectPointers().get("composite");
        assertNotNull(first);
        assertEquals(0, first.buffer());
        assertEquals(0L, first.offset());
        IndirectPointer last = properties.getIndirectPointers().get("composite1");
        assertNotNull(last);
        assertEquals(8, last.buffer());
        assertEquals(16L, last.offset());
    }

    @Test
    void invalidPointersAreDroppedNotDispatched(@TempDir Path tempDir) {
        ShaderProperties properties = properties(tempDir, """
                indirect.composite = -1 0
                indirect.composite1 = 9 0
                indirect.composite2 = 0 -4
                indirect.composite3 = 0 2
                indirect.composite4 = 0 0 junk
                indirect.composite5 = 0
                indirect.composite6 = x 0
                indirect.composite7 = 0 x
                indirect.prepare = 1 12
                """);

        assertEquals(1, properties.getIndirectPointers().size(),
                "only the well-formed directive survives: "
                        + properties.getIndirectPointers().keySet());
        for (String pass : List.of("composite", "composite1", "composite2", "composite3",
                "composite4", "composite5", "composite6", "composite7")) {
            assertFalse(properties.getIndirectPointers().containsKey(pass),
                    pass + " is refused");
        }
        IndirectPointer valid = properties.getIndirectPointers().get("prepare");
        assertNotNull(valid, "the well-formed directive after the refused ones still lands");
        assertEquals(1, valid.buffer());
        assertEquals(12L, valid.offset());
    }
}
