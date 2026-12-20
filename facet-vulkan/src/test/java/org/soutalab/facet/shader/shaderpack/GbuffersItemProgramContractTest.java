package org.soutalab.facet.shader.shaderpack;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.shader.shaderpack.loading.ProgramId;

/**
 * {@code gbuffers_item} is one of the gbuffers programs OptiFine names, and
 * {@link ProgramId#Item} declared it all along - but {@link ProgramSet} never
 * read a {@code gbuffers_item} source and the {@code get(ProgramId)} switch
 * had no arm for it, so a pack that ships the program had it compiled nowhere:
 * the catalog list in {@code FacetPackCompiler} omits ids whose source lookup
 * returns empty, and the item-kind capture input's
 * {@code gbuffers_item} name resolved to NO_PIPELINE. The read, the switch
 * arm and the catalog entry are what this contract pins at the seat that
 * feeds them all: a pack declaring {@code gbuffers_item.vsh/.fsh} must find
 * its source through {@link ProgramSet#getGbuffersItem()} and through the
 * {@link ProgramId#Item} arm of {@link ProgramSet#get(ProgramId)}.
 */
class GbuffersItemProgramContractTest {

    @Test
    void aPackDeclaringGbuffersItemFindsItsSource(@TempDir Path tempDir) throws IOException {
        Path shaders = Files.createDirectories(tempDir.resolve("shaders"));
        Files.writeString(shaders.resolve("gbuffers_item.vsh"),
                "#version 120\nvoid main() { gl_Position = vec4(0.0); }\n");
        Files.writeString(shaders.resolve("gbuffers_item.fsh"),
                "#version 120\nvoid main() { gl_FragColor = vec4(1.0); }\n");
        ShaderPack pack = new ShaderPack(shaders, Map.of(), List.of());
        ProgramSet programs = pack.getProgramSet("minecraft:overworld");
        assertTrue(programs.getGbuffersItem().isPresent(),
                "a pack's gbuffers_item source must reach the program set");
        assertTrue(programs.get(ProgramId.Item).isPresent(),
                "the ProgramId.Item arm must resolve the same source");
    }
}
