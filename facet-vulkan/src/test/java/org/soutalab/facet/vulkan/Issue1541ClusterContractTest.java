package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression contracts for the #1541 / #1542 / #1545 cluster.
 */
class Issue1541ClusterContractTest {

    @Test
    void frameCoordinatorClosesConverterRenderingBeforeHiZAndCommandBufferEnd() throws IOException {
        String src = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java");

        int finishStart = src.indexOf("void facet$finishFrameBuffer(");
        assertTrue(finishStart >= 0, "facet$finishFrameBuffer must exist");
        String finishWindow = src.substring(finishStart, Math.min(src.length(), finishStart + 3500));
        int closeInFinish = finishWindow.indexOf("DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);");
        int hizInFinish = finishWindow.indexOf("this.facet$recordHiZBuild();");
        assertTrue(closeInFinish >= 0 && hizInFinish > closeInFinish,
                "#1541: facet$finishFrameBuffer must close Lane 3 dynamic rendering before Hi-Z and present fold");

        int worldHiZStart = src.indexOf("void facet$recordWorldPassHiZBuild()");
        assertTrue(worldHiZStart >= 0, "facet$recordWorldPassHiZBuild must exist");
        String worldHiZWindow = src.substring(worldHiZStart, Math.min(src.length(), worldHiZStart + 2500));
        int closeInWorldHiZ = worldHiZWindow.indexOf("DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);");
        int dischargeInWorldHiZ = worldHiZWindow.indexOf("gllessTarget.dischargeDeferredRelease(this.commandBuffer);");
        assertTrue(closeInWorldHiZ >= 0 && dischargeInWorldHiZ > closeInWorldHiZ,
                "#1541: facet$recordWorldPassHiZBuild must close Lane 3 dynamic rendering before Hi-Z barriers");
    }

    @Test
    void frameCoordinatorTracksHeldLane3Entries() {
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        assertFalse(coordinator.hasHeldLane3Entries(), "empty queue has no held Lane 3 entries");

        coordinator.holdEntry(new FrameCoordinator.HeldEntry() {
            @Override
            public FrameCoordinator.HeldKind kind() {
                return FrameCoordinator.HeldKind.LANE2;
            }

            @Override
            public void onPackSuccess() {
            }

            @Override
            public void onPackFailure() {
            }
        });
        assertFalse(coordinator.hasHeldLane3Entries(), "LANE2 entry must not trigger Lane 3 depth copy");

        coordinator.holdEntry(new FrameCoordinator.HeldEntry() {
            @Override
            public FrameCoordinator.HeldKind kind() {
                return FrameCoordinator.HeldKind.LANE3;
            }

            @Override
            public void onPackSuccess() {
            }

            @Override
            public void onPackFailure() {
            }
        });
        assertTrue(coordinator.hasHeldLane3Entries(), "#1542: held LANE3 entry must be detected");
    }

    @Test
    void directGlFrameBridgeMainImagesIsPublicForPackDepthCopy() throws Exception {
        var method = DirectGlFrameBridge.class.getDeclaredMethod("mainImages");
        assertTrue(Modifier.isPublic(method.getModifiers()),
                "#1542: DirectGlFrameBridge.mainImages() must be public for PackFrameExecutor");
    }

    @Test
    void snapshotWorldDepthForHiZSkipsPackExecutorFrames() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        FrameCoordinator coordinator = new FrameCoordinator(null, null);
        coordinator.frameId = 42L;
        coordinator.commandState = new VulkanCommandBufferState(1L);
        coordinator.commandState.begin();
        assertTrue(coordinator.promoteToPackTemplate(42L));
        setField(recorder, "frame", coordinator);

        recorder.snapshotWorldDepthForHiZ();
        assertFalse(coordinator.vanillaHiZBuiltThisFrame,
                "#1542: snapshotWorldDepthForHiZ must be a no-op on PACK_EXECUTOR frames");
    }

    @Test
    void lightmapCoordsMovedDetectsPerItemLightmapChanges() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        ImmediateStatistics stats = new ImmediateStatistics();
        setField(recorder, "immediateStatistics", stats);

        // Unit disabled -> full-bright (240, 240)
        recorder.lightmapUnitEnabled = false;
        recorder.currentGroupLightmapCoords = new float[] {240.0F, 240.0F};
        assertFalse(recorder.facet$lightmapCoordsMoved(), "disabled unit matches full-bright capture");
        recorder.currentGroupLightmapCoords = new float[] {120.0F, 240.0F};
        assertTrue(recorder.facet$lightmapCoordsMoved(), "disabled unit must split from non-full-bright capture");

        // Unit enabled, no coord calls yet -> null expected
        recorder.lightmapUnitEnabled = true;
        recorder.currentGroupLightmapCoords = null;
        assertFalse(recorder.facet$lightmapCoordsMoved(), "unknown coords match null capture");
        recorder.currentGroupLightmapCoords = new float[] {120.0F, 240.0F};
        assertTrue(recorder.facet$lightmapCoordsMoved(), "unknown coords must split from non-null capture");

        // Unit enabled, coord calls recorded
        stats.noteLightmapCoordCalls();
        recorder.lightmapCoordX = 64.0F;
        recorder.lightmapCoordY = 192.0F;
        recorder.currentGroupLightmapCoords = new float[] {64.0F, 192.0F};
        assertFalse(recorder.facet$lightmapCoordsMoved(), "matching block/sky lightmap coords must merge");

        recorder.lightmapCoordX = 240.0F;
        assertTrue(recorder.facet$lightmapCoordsMoved(), "#1545: changed block light must split ITEM group");

        recorder.lightmapCoordX = 64.0F;
        recorder.lightmapCoordY = 240.0F;
        assertTrue(recorder.facet$lightmapCoordsMoved(), "#1545: changed sky light must split ITEM group");
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        var field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static String read(String relative) throws IOException {
        Path direct = Paths.get(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct, StandardCharsets.UTF_8);
        }
        Path parent = Paths.get("..").resolve(relative);
        return Files.readString(parent, StandardCharsets.UTF_8);
    }
}
