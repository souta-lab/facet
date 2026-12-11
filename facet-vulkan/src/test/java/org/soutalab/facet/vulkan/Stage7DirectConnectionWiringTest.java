package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage 5 stage 7 (S7-c), the direct connection of the frontend's replay streams.
 * <p>
 * E4-c: four of this contract's five tests pinned the monolith frontend's own submit sites
 * and list-replay routes ({@code submitImmediateBatch} call sites, compiled-run and
 * compiled-array replay inside the frontend). That machinery was not ported to the capture
 * entry - under the decoders ruling the entry routes draws and list replay through
 * GLSMDraws/DisplayListManager into the executor - so those four tests retired with the
 * frontend they scanned. What survives of the contract is the backend half below: retained
 * geometry still converges on the shared append machinery.
 *
 * <p>Converted from grep-only to execution (issue #451): the retained
 * geometry the delegation forwards (stride, format, address, vertex count)
 * is now driven directly. The delegation seat needs a live recorder, so it
 * stays pinned structurally below, per AGENTS.md.
 */
class Stage7DirectConnectionWiringTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String BACKEND = ROOT + "Lane2ImmediateRecorder.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    @Test
    @DisplayName("retained geometry carries the layout the append machinery reads")
    void retainedGeometryLayoutExecutes() {
        try (NativeGeometryBuffer geometry = new NativeGeometryBuffer()) {
            assertEquals(0, geometry.vertexCount(), "a fresh buffer submits as empty");
            ByteBuffer vertices = ByteBuffer.allocateDirect(4 * 28);
            geometry.upload(vertices, 28, 7);
            assertEquals(28, geometry.stride());
            assertEquals(7, geometry.formatId());
            assertEquals(4, geometry.vertexCount());
            assertNotEquals(0L, geometry.address(),
                    "the shared append machinery reads retained bytes by address");
            assertEquals(geometry, NativeGeometryBuffer.find(geometry.id()),
                    "retained geometry stays findable by its API identity");
        }
    }

    @Test
    @DisplayName("malformed retained uploads are refused before the append machinery")
    void malformedUploadsRefused() {
        try (NativeGeometryBuffer geometry = new NativeGeometryBuffer()) {
            assertThrows(IllegalArgumentException.class,
                    () -> geometry.upload(ByteBuffer.allocateDirect(30), 28, 7),
                    "a partial vertex is not whole retained geometry");
            assertThrows(IllegalArgumentException.class,
                    () -> geometry.upload(null, 28, 7));
            assertEquals(0, geometry.vertexCount(), "refused uploads leave the buffer empty");
        }
    }

    @Test
    @DisplayName("retained geometry converges on the same append machinery")
    void retainedGeometryConverges() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("return submitGeometryBatch(null, geometry.stride(), geometry.formatId(), geometry.address(),"),
                "submitRetainedGeometry delegates into the shared append machinery, not a second draw path");
    }

    private static Path findRepoFile(String repoRelative) {
        return findRepoRoot().resolve(repoRelative);
    }

    private static Path findRepoRoot() {
        Path direct = Paths.get("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java");
        if (Files.exists(direct)) {
            return Paths.get("");
        }
        return Paths.get("..");
    }
}
