package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The terrain depth compare is LESS_OR_EQUAL, the vanilla semantics
 * (NEON-R363-DUAL-SPRITE-2026-12-02 ruling, closing the question R-136 left open).
 * <p>
 * Vanilla 1.12.2 terrain runs under {@code GL_LEQUAL} (515): {@code Minecraft} sets
 * {@code depthFunc(515)} at startup and the terrain pass never switches it
 * ({@code SOL-XA-COLOR-2026-11-30} line 19, from the 1.12.2 decompile;
 * {@code RenderGlobal} line 703 also restores 515 explicitly). The LESS this seat
 * baked before rested on ZFIGHT-STATIC-HUNT-2026-11-30 section 1, whose source set
 * missed {@code Minecraft.java} and so read the GlStateManager field default (513)
 * as the persisting state. Under LESS every exactly coplanar later quad is
 * discarded - the grass side overlay ({@code grass_side_overlay} over
 * {@code grass_side}, R-363) never reaches the frame - where vanilla's LEQUAL lets
 * the later draw win, deterministically: both quads of a coplanar pair share one
 * section, one cell and bit-identical clip positions, so no flicker is possible.
 * This pin keeps the terrain seat at LESS_OR_EQUAL and keeps the LESS call out.
 * <p>
 * The second seat this test used to pin - the pass-through pipeline inside
 * {@code VulkanTerrainPipeline} - was production-dead (its factory had no callers) and
 * was removed in the legacy-zero refactor, so its pin retired with it; Lane 1 is the
 * only built-in terrain pipeline seat left.
 * <p>
 * The pack terrain seat is pinned separately by
 * {@code PackTerrainDepthCompareContractTest}: pack terrain programs carry
 * {@code DepthCompareOp.LESS_OR_EQUAL} explicitly while
 * {@code DepthCompareOp.DEFAULT} stays LESS for the non-terrain programs sharing
 * it. The translucent depth-write behaviour is pinned as-is alongside: Lane 1 keeps
 * {@code program.depthWrite()} (vanilla draws its translucent layer with depth
 * writes off). No depth bias is added anywhere in these files - vanilla terrain has
 * none, and adding one would be a divergence of its own (hunt section 2).
 */
class TerrainDepthFuncContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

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
    void lane1FrontendBakesLessOrEqual() throws IOException {
        String frontend = read(FRONTEND);
        assertTrue(frontend.contains(".depthCompareOp(VK10.VK_COMPARE_OP_LESS_OR_EQUAL)"),
                "the Lane 1 terrain pipeline bakes LESS_OR_EQUAL, the vanilla terrain compare");
        assertFalse(frontend.contains(".depthCompareOp(VK10.VK_COMPARE_OP_LESS)"),
                "the LESS call must not return to the Lane 1 terrain seat");
    }

    @Test
    void depthWriteBehaviourIsUntouched() throws IOException {
        assertTrue(read(FRONTEND).contains(".depthWriteEnable(program.depthWrite())"),
                "Lane 1 depth writes stay program-driven (translucent off, the vanilla form)");
    }
}
