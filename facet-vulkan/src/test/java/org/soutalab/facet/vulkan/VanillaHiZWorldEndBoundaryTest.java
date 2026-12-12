package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression contract for #1121 (terrain behind the pause screen intermittently disappears
 * with shader packs OFF).
 *
 * <p>Vanilla Hi-Z must be built at the world-to-GUI boundary ({@code endWorldPass()}) from
 * the world depth buffer—before {@code setupOverlayRendering()} clears depth and before HUD
 * or {@code GuiIngameMenu} draw ortho quads ({@code z=0.50, depthWrite=true})—and the
 * frame-end {@code facet$recordHiZBuild()} seat must skip overwriting the pyramid when it
 * was already built at world end.
 */
class VanillaHiZWorldEndBoundaryTest {

    @Test
    void endWorldPassTriggersVanillaHiZBuildAfterWorldFlush() throws IOException {
        String src = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        int start = src.indexOf("public void endWorldPass()");
        assertTrue(start >= 0, "endWorldPass() must exist");
        String window = src.substring(start, Math.min(src.length(), start + 5000));
        int flushIdx = window.indexOf("this.flushPendingBeforeGlDraw();");
        int hiZIdx = window.indexOf("this.frame.facet$recordWorldPassHiZBuild();");
        assertTrue(flushIdx >= 0 && hiZIdx > flushIdx,
                "endWorldPass() must build vanilla Hi-Z after flushing pending world groups");
    }

    @Test
    void finishFrameBufferHiZSkipsWhenAlreadyBuiltAtWorldEnd() throws IOException {
        String src = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java");
        int start = src.indexOf("void facet$recordHiZBuild()");
        assertTrue(start >= 0, "facet$recordHiZBuild() must exist");
        String window = src.substring(start, Math.min(src.length(), start + 2400));
        assertTrue(window.contains("if (this.vanillaHiZBuiltThisFrame)"),
                "facet$recordHiZBuild() must skip post-GUI rebuild when vanilla Hi-Z was built at endWorldPass()");
    }

    @Test
    void pickFrameTemplateResetsWorldEndHiZFlag() {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.vanillaHiZBuiltThisFrame = true;
        coordinator.pickFrameTemplate(false);
        assertFalse(coordinator.vanillaHiZBuiltThisFrame,
                "pickFrameTemplate() must reset vanillaHiZBuiltThisFrame at the start of each frame");
    }

    @Test
    void worldPassHiZBuildSkipsPackExecutorFrames() {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.frameId = 10L;
        coordinator.commandState = new VulkanCommandBufferState(1L);
        coordinator.commandState.begin();
        assertTrue(coordinator.promoteToPackTemplate(10L));
        coordinator.facet$recordWorldPassHiZBuild();
        assertFalse(coordinator.vanillaHiZBuiltThisFrame,
                "pack-promoted frames build Hi-Z from depthtex0 and must not set vanillaHiZBuiltThisFrame");
    }

    @Test
    void openFrameCommandBufferReturnsNullInsideActiveRenderPass() {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.commandState = new VulkanCommandBufferState(1L);
        coordinator.commandState.begin();
        coordinator.commandState.beginPass(1L);
        assertNull(coordinator.facet$openFrameCommandBuffer(),
                "transfer preludes and texture batches must never record into an active render pass");
    }

    @Test
    void worldEndSkipInRenderPassIsCountedAndSuppressesFrameEndRebuild() throws Exception {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        Lane2ImmediateRecorder funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        funnel.frameTarget = TestInstances.allocate(GllessFrameTarget.class);
        VulkanBackendAdapter owner = TestInstances.allocate(VulkanBackendAdapter.class);
        org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend lane1 =
                TestInstances.allocate(org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend.class);
        java.lang.reflect.Field valid = lane1.getClass().getDeclaredField("hiZValid");
        valid.setAccessible(true);
        valid.setBoolean(lane1, true);
        owner.lane1 = lane1;
        coordinator.funnel = funnel;
        coordinator.owner = owner;
        coordinator.commandBuffer = TestInstances.allocate(org.lwjgl.vulkan.VkCommandBuffer.class);
        coordinator.commandState = new VulkanCommandBufferState(1L);
        coordinator.commandState.begin();
        coordinator.commandState.beginPass(1L);

        coordinator.facet$recordWorldPassHiZBuild();

        assertEquals(1L, coordinator.worldEndHiZSkips, "world-end skip must be counted");
        assertEquals(1L, coordinator.worldEndHiZSkipInRenderPass,
                "skip reason must be filed as inRenderPass");
        assertTrue(coordinator.worldEndHiZSkippedThisFrame);
        assertFalse(coordinator.vanillaHiZBuiltThisFrame);

        coordinator.facet$recordHiZBuild();

        assertEquals(1L, coordinator.worldEndHiZFrameEndSuppressions,
                "frame-end must suppress the post-GUI rebuild on a world-end-skipped frame");
        assertFalse(lane1.hiZValid(),
                "frame-end suppression must invalidate the pyramid (frustum-only next frame)");
    }

    @Test
    void worldEndSkipNullCommandBufferIsCountedAndResetPerFrame() {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.facet$recordWorldPassHiZBuild();
        assertEquals(1L, coordinator.worldEndHiZSkips);
        assertEquals(1L, coordinator.worldEndHiZSkipNullCommandBuffer);
        assertTrue(coordinator.worldEndHiZSkippedThisFrame);
        coordinator.pickFrameTemplate(false);
        assertFalse(coordinator.worldEndHiZSkippedThisFrame,
                "pickFrameTemplate() must reset worldEndHiZSkippedThisFrame each frame");
    }

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
    }
}
