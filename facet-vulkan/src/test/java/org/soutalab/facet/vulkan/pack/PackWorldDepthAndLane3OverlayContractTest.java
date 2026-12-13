package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.FrameCoordinator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;

/**
 * Regression contracts for #1542 Pack ON depth seats:
 * <ol>
 *   <li>Pack Hi-Z and main-target depth seed select hand-free opaque world depth
 *       ({@code depthtex2} &gt; hand-free {@code depthtex1} &gt; {@code depthtex0}).</li>
 *   <li>After {@code FinalPass}, when held Lane 3 draws exist, {@code PackFrameExecutor}
 *       seeds the main depth attachment so Lane 3 vehicles depth-test against world leaves/terrain.</li>
 *   <li>Held Lane 3 draws captured inside the hand section still clear depth on hand-overlay entry.</li>
 * </ol>
 */
class PackWorldDepthAndLane3OverlayContractTest {

    @Test
    void selectsDepthtex2FirstWhenValid() {
        String selected = PackMainDepthSeed.selectWorldDepthTarget(
                true,
                102L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                101L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                100L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        assertEquals("depthtex2", selected);
    }

    @Test
    void skipsHandEchoedDepthtex1WhenDistinctDepthtex2Unavailable() {
        String selected = PackMainDepthSeed.selectWorldDepthTarget(
                true,
                VK_NULL_HANDLE, VK_IMAGE_LAYOUT_UNDEFINED,
                101L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                100L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        assertEquals("depthtex0", selected);
    }

    @Test
    void selectsDepthtex1WhenNotDistinctAndValid() {
        String selected = PackMainDepthSeed.selectWorldDepthTarget(
                false,
                VK_NULL_HANDLE, VK_IMAGE_LAYOUT_UNDEFINED,
                101L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                100L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        assertEquals("depthtex1", selected);
    }

    @Test
    void fallsBackToDepthtex0WhenOpaqueSnapshotsAreUndefined() {
        String selected = PackMainDepthSeed.selectWorldDepthTarget(
                false,
                102L, VK_IMAGE_LAYOUT_UNDEFINED,
                101L, VK_IMAGE_LAYOUT_UNDEFINED,
                100L, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        assertEquals("depthtex0", selected);
    }

    @Test
    void returnsNullWhenNoDepthTargetIsValid() {
        assertNull(PackMainDepthSeed.selectWorldDepthTarget(
                false,
                VK_NULL_HANDLE, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_NULL_HANDLE, VK_IMAGE_LAYOUT_UNDEFINED,
                VK_NULL_HANDLE, VK_IMAGE_LAYOUT_UNDEFINED));
    }

    @Test
    void packExecutorWiresHandFreeHiZAndLane3MainDepthSeed() throws IOException {
        String exec = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(exec.contains("String depthTarget = selectPackWorldDepthTarget();"),
                "PackFrameExecutor must resolve hand-free world depth via selectPackWorldDepthTarget()");
        assertTrue(exec.contains("if (FrameCoordinator.hasHeldLane3EntriesAny()) {"),
                "PackFrameExecutor must gate main depth seeding on held Lane 3 entries");
        assertTrue(exec.contains("recordPackDepthSeedToMainTarget(cmd, slot);"),
                "PackFrameExecutor must seed main depth after FinalPass for held Lane 3 overlays");
        assertTrue(exec.contains("mainDepthSeed.close();"),
                "PackFrameExecutor.close() must release PackMainDepthSeed Vulkan resources");

        String sink = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java");
        assertTrue(sink.contains("boolean inHandSection = FramePassTimings.handSectionActive();"),
                "HeldMainDrawEntry must record whether it was captured in the hand section");
        assertTrue(sink.contains("clearDepthForHandOverlay"),
                "emitHeldMainDraw must clear depth once for pack-settled hand-section overlays");
    }

    @Test
    void depthSeedShadersCompileToValidSpirv() {
        byte[] vert = org.soutalab.facet.vulkan.shader.ModShaderCompiler.compile(
                PackMainDepthSeed.VERT_GLSL, true);
        byte[] frag = org.soutalab.facet.vulkan.shader.ModShaderCompiler.compile(
                PackMainDepthSeed.FRAG_GLSL, false);
        assertTrue(vert != null && vert.length >= 20, "depth-seed vertex shader must compile to SPIR-V");
        assertTrue(frag != null && frag.length >= 20, "depth-seed fragment shader must compile to SPIR-V");
    }

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
        }
        return new String(Files.readAllBytes(Paths.get("..").resolve(repoRelative)), StandardCharsets.UTF_8);
    }
}
