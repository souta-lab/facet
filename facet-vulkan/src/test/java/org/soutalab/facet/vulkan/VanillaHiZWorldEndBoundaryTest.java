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

    private static FrameCoordinator coordinatorReachingWorldEndSpan(
            org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend lane1) throws Exception {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        Lane2ImmediateRecorder funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        funnel.frameTarget = TestInstances.allocate(GllessFrameTarget.class);
        java.lang.reflect.Field frameField = Lane2ImmediateRecorder.class.getDeclaredField("frame");
        frameField.setAccessible(true);
        frameField.set(funnel, coordinator);
        VulkanBackendAdapter owner = TestInstances.allocate(VulkanBackendAdapter.class);
        owner.lane1 = lane1;
        coordinator.funnel = funnel;
        coordinator.owner = owner;
        coordinator.commandBuffer = TestInstances.allocate(org.lwjgl.vulkan.VkCommandBuffer.class);
        coordinator.commandState = new VulkanCommandBufferState(1L);
        coordinator.commandState.begin();
        return coordinator;
    }

    @Test
    void hiZSpanClassificationSeparatesInlineBuildsFromNullBuilds() {
        // q-facet-v040-1611: the production classification used by the
        // world-end seat. A recorded span is neither; an unrecorded span
        // whose Lane1 inline-build counter advanced is an inline build; an
        // unrecorded span with no advance is a genuine null build.
        assertFalse(FrameCoordinator.facet$hiZSpanWasInlineBuild(true, 7L, 8L),
                "a recorded span is not an inline build");
        assertTrue(FrameCoordinator.facet$hiZSpanWasInlineBuild(false, 7L, 8L),
                "an unrecorded span with an advanced inline counter is an inline build");
        assertFalse(FrameCoordinator.facet$hiZSpanWasInlineBuild(false, 7L, 7L),
                "an unrecorded span with no inline advance is a genuine null build");
    }

    @Test
    void worldEndGenuineNoBuildIsCountedAsNullBuild() throws Exception {
        // Real Lane1 with Hi-Z off (allocated instance, hiZ flag clear):
        // recordHiZBuild returns null without recording anything.
        org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend lane1 =
                TestInstances.allocate(
                        org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend.class);
        FrameCoordinator coordinator = coordinatorReachingWorldEndSpan(lane1);

        coordinator.facet$recordWorldPassHiZBuild();

        assertEquals(1L, coordinator.worldEndHiZNullBuilds,
                "a span that recorded no build must be filed as a null build");
        assertEquals(0L, coordinator.worldEndHiZInlineBuilds,
                "a genuine no-build must not be filed as an inline build");
        assertTrue(coordinator.vanillaHiZBuiltThisFrame,
                "gate-backoff shape (pyramid invalid) keeps the frame-end suppression");
    }

    @Test
    void worldEndInlineBuildMarksVanillaHiZBuiltSoFrameEndSkipsGuiOverwrite() throws Exception {
        // #1542 / #1121: on the non-split inline Hi-Z path, recordHiZBuild returns null while
        // advancing hiZInlineBuildCount and leaving hiZValid() == true. The world-end seat must
        // still set vanillaHiZBuiltThisFrame = true so frame-end facet$recordHiZBuild() does not
        // overwrite the pyramid after GUI / pause-menu quads (z=0.50) have drawn.
        String src = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java");
        int idx = src.indexOf("this.worldEndHiZInlineBuilds++;");
        assertTrue(idx >= 0, "worldEndHiZInlineBuilds counter must exist");
        String window = src.substring(idx, Math.min(src.length(), idx + 450));
        assertTrue(window.contains("this.vanillaHiZBuiltThisFrame = true;"),
                "inline Hi-Z build must set vanillaHiZBuiltThisFrame = true");
    }

    @Test
    void preHandWorldHiZInjectsBeforeRenderHandDepthClear() throws IOException {
        // #1542: EntityRenderer.renderWorldPass (func_175068_a) calls GlStateManager.clear(256)
        // and renderHand() before RETURN. Vanilla Hi-Z must snapshot world depth before
        // field_175074_C (renderHand) is entered.
        String mixin = read("forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityRendererMixin.java");
        assertTrue(mixin.contains("Lnet/minecraft/client/renderer/EntityRenderer;field_175074_C:Z"),
                "EntityRendererMixin must inject before renderHand guard field_175074_C");
        assertTrue(mixin.contains("backend.recordPreHandWorldHiZ();"),
                "pre-hand hook must invoke backend.recordPreHandWorldHiZ()");

        String recorder = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        int start = recorder.indexOf("public void recordPreHandWorldHiZ()");
        assertTrue(start >= 0, "Lane2ImmediateRecorder.recordPreHandWorldHiZ() must exist");
        String window = recorder.substring(start, Math.min(recorder.length(), start + 1400));
        int flushIdx = window.indexOf("this.flushPendingBeforeGlDraw();");
        int closeL3Idx = window.indexOf("DirectGlFrameBridge.closeConverterRendering(");
        int hiZIdx = window.indexOf("this.frame.facet$recordWorldPassHiZBuild();");
        assertTrue(flushIdx >= 0 && closeL3Idx > flushIdx && hiZIdx > closeL3Idx,
                "recordPreHandWorldHiZ() must flush Lane 2, close held Lane 3 rendering, then build Hi-Z");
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
