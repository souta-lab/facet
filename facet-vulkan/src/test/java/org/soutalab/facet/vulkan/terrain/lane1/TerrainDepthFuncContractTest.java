package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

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
 * <p>
 * Conversion (#451): the compare-op and reversed-depth decisions are executed
 * exhaustively over every pass kind and clip mode below. The remaining source
 * pins cover the device-bound pipeline bake seat (which compare op and depth-write
 * flag reach {@code VkPipelineDepthStencilStateCreateInfo}), whose shape is the
 * contract a CPU gate can reach, per AGENTS.md.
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
        assertTrue(frontend.contains("VK10.VK_COMPARE_OP_LESS_OR_EQUAL"),
                "the Lane 1 terrain pipeline bakes LESS_OR_EQUAL, the vanilla terrain compare");
        assertFalse(frontend.contains(".depthCompareOp(VK10.VK_COMPARE_OP_LESS)"),
                "the LESS call must not return to the Lane 1 terrain seat");
    }

    @Test
    void lane1FrontendFlipsCompareUnderZeroToOne() {
        // R-287 residual seat 1: under GL_ZERO_TO_ONE (FP2 ReversedZ, depth
        // cleared to 0.0) the terrain compare must be GREATER_OR_EQUAL - the
        // exact dual of LEQUAL, so coplanar later draws still win - and shadow
        // kinds must stay forward.
        org.junit.jupiter.api.Assertions.assertEquals(
                VK10.VK_COMPARE_OP_GREATER_OR_EQUAL, Lane1TerrainFrontend.depthCompareOp(true));
        org.junit.jupiter.api.Assertions.assertEquals(
                VK10.VK_COMPARE_OP_LESS_OR_EQUAL, Lane1TerrainFrontend.depthCompareOp(false));
        assertTrue(Lane1TerrainFrontend.isReversedDepth(
                org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID.ordinal(),
                org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE));
        assertFalse(Lane1TerrainFrontend.isReversedDepth(
                org.soutalab.facet.core.shader.TerrainPassKind.SHADOW_SOLID.ordinal(),
                org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE));
        assertFalse(Lane1TerrainFrontend.isReversedDepth(
                org.soutalab.facet.core.shader.TerrainPassKind.MAIN_SOLID.ordinal(),
                org.soutalab.facet.vulkan.ClipControlState.NEGATIVE_ONE_TO_ONE));
    }

    @Test
    void reversedDepthDecisionIsExhaustiveOverKindsAndClipModes() {
        // Every main kind reverses under ZERO_TO_ONE and only there; every
        // shadow kind stays forward under both conventions; an unknown clip
        // mode never reverses anything.
        for (org.soutalab.facet.core.shader.TerrainPassKind kind
                : org.soutalab.facet.core.shader.TerrainPassKind.values()) {
            boolean main = kind.isMain();
            org.junit.jupiter.api.Assertions.assertEquals(main,
                    Lane1TerrainFrontend.isReversedDepth(kind.ordinal(),
                            org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE),
                    kind + " under ZERO_TO_ONE");
            assertFalse(Lane1TerrainFrontend.isReversedDepth(kind.ordinal(),
                    org.soutalab.facet.vulkan.ClipControlState.NEGATIVE_ONE_TO_ONE),
                    kind + " under NEGATIVE_ONE_TO_ONE");
            assertFalse(Lane1TerrainFrontend.isReversedDepth(kind.ordinal(), 0),
                    kind + " under an unknown clip mode");
            // The compare op follows the decision: reversed kinds get the
            // exact dual, everything else vanilla LEQUAL.
            org.junit.jupiter.api.Assertions.assertEquals(
                    main ? VK10.VK_COMPARE_OP_GREATER_OR_EQUAL : VK10.VK_COMPARE_OP_LESS_OR_EQUAL,
                    Lane1TerrainFrontend.depthCompareOp(Lane1TerrainFrontend.isReversedDepth(
                            kind.ordinal(), org.soutalab.facet.vulkan.ClipControlState.ZERO_TO_ONE)),
                    kind + " compare op under ZERO_TO_ONE");
        }
        // The two ops are distinct Vulkan values, neither is plain LESS/GREATER.
        org.junit.jupiter.api.Assertions.assertNotEquals(
                Lane1TerrainFrontend.depthCompareOp(true), Lane1TerrainFrontend.depthCompareOp(false));
        org.junit.jupiter.api.Assertions.assertNotEquals(
                VK10.VK_COMPARE_OP_LESS, Lane1TerrainFrontend.depthCompareOp(false));
        org.junit.jupiter.api.Assertions.assertNotEquals(
                VK10.VK_COMPARE_OP_GREATER, Lane1TerrainFrontend.depthCompareOp(true));
    }

    @Test
    void depthWriteBehaviourIsUntouched() throws IOException {
        String frontend = read(FRONTEND);
        // q-facet-v040-2459: the cutout depth-prepass bind modes override the
        // depth-write flag for MAIN_CUTOUT only (prepass writes, EQUAL colour
        // pass does not); the NORMAL mode - every other kind, and cutout
        // outside the two phases - stays program-driven, which is what this
        // pin now holds: the program record remains the fallback arm of the
        // bake, and no other depth-write expression may appear.
        assertTrue(frontend.contains(": program.depthWrite())"),
                "Lane 1 depth writes stay program-driven outside the cutout prepass modes"
                        + " (translucent off, the vanilla form)");
        assertTrue(frontend.contains("effectiveBindMode == BIND_MODE_DEPTH_PREPASS ? true"),
                "the prepass arm writes depth");
        assertTrue(frontend.contains("effectiveBindMode == BIND_MODE_EQUAL_COLOR ? false"),
                "the EQUAL colour arm does not write depth");
    }
}
