package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.include.IncludeGraph;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;

import com.google.common.collect.ImmutableList;

/**
 * {@code voxelizeLightBlocks=} parsed and was carried on the pack
 * directives, but {@code shouldVoxelizeLightBlocks()} has no caller, so
 * {@code true} read as applied while no light block was ever voxelized,
 * unlike the neighbouring inert toggles that warn by name. {@code false}
 * requests exactly the fixed state and stays silent. Wiring the
 * consumption is a separate design question; this only stops the
 * silent no-op.
 */
class ShaderPropertiesVoxelizeInertContractTest {

    private static ShaderProperties properties(Path tempDir, String contents) {
        IncludeGraph graph = new IncludeGraph(tempDir, ImmutableList.of());
        return new ShaderProperties(contents, new ShaderPackOptions(graph, Map.of()), List.of(), () -> true);
    }

    @Test
    void voxelizeTrueWarnsInert(@TempDir Path tempDir) {
        assertEquals(List.of("voxelizeLightBlocks=true"),
                properties(tempDir, "voxelizeLightBlocks=true\n").getInertDirectives());
        assertEquals(OptionalBoolean.TRUE,
                properties(tempDir, "voxelizeLightBlocks=true\n").getVoxelizeLightBlocks(),
                "the parsed value still lands; only the warning is new");
        assertTrue(properties(tempDir, "voxelizeLightBlocks=true\n").getUnknownKeys().isEmpty(),
                "the key stays claimed, not unknown");
    }

    @Test
    void satisfiedAndGarbledFormsStaySilent(@TempDir Path tempDir) {
        assertTrue(properties(tempDir, "voxelizeLightBlocks=false\n").getInertDirectives().isEmpty(),
                "false requests the fixed state");
        assertTrue(properties(tempDir, "").getInertDirectives().isEmpty());
        assertTrue(properties(tempDir, "voxelizeLightBlocks=maybe\n").getInertDirectives().isEmpty(),
                "garbled value already warns in the boolean handler");
    }
}
