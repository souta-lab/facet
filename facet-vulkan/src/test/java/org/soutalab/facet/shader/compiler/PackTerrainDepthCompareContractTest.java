package org.soutalab.facet.shader.compiler;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pack terrain programs carry {@code DepthCompareOp.LESS_OR_EQUAL} explicitly
 * (NEON-R363-DUAL-SPRITE-2026-12-02 ruling).
 * <p>
 * Vanilla terrain runs under {@code GL_LEQUAL} (515), set by {@code Minecraft} at
 * startup, so an exactly coplanar overlay quad ({@code grass_side_overlay} over
 * {@code grass_side}) must pass over its base in pack terrain exactly as in Lane 1.
 * The compiler resolves both terrain program variants - the axis program and its
 * general-stream variant - to LESS_OR_EQUAL at the construction seat, while
 * {@code DepthCompareOp.DEFAULT} itself stays LESS: the fullscreen and non-terrain
 * programs resolve through it and must not be swept along.
 */
class PackTerrainDepthCompareContractTest {

    private static final String COMPILER =
            "facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java";
    private static final String COMPARE_OP =
            "facet-core/src/main/java/org/soutalab/facet/core/shader/DepthCompareOp.java";

    private static String read(String repoRelative) throws IOException {
        // Windows checkouts hand back CRLF; the pins below are written against LF.
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    @Test
    void packTerrainProgramsCarryLessOrEqual() throws IOException {
        String compiler = read(COMPILER);
        int seat = compiler.indexOf("TerrainStageProgram generalProgram");
        assertTrue(seat >= 0, "the terrain program construction seat exists");
        int end = compiler.indexOf("TerrainVertexRequirements combinedReqs", seat);
        assertTrue(end > seat, "the construction block's closing anchor exists");
        String construction = compiler.substring(seat, end);
        long explicit = construction.lines()
                .filter(line -> line.contains("DepthCompareOp.LESS_OR_EQUAL"))
                .count();
        assertEquals(2, explicit,
                "both terrain variants (general-stream and axis) carry LESS_OR_EQUAL explicitly");
    }

    @Test
    void depthCompareDefaultStaysLess() throws IOException {
        assertTrue(read(COMPARE_OP).contains(
                        "public static final DepthCompareOp DEFAULT = LESS;"),
                "DepthCompareOp.DEFAULT stays LESS for the non-terrain programs sharing it");
    }
}
