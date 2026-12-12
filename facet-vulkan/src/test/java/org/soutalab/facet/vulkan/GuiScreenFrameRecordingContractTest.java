package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract test for HARVEST-03-COMPAT C-03: raw GL11 immediate geometry drawn by a
 * mod inside a GUI screen (glBegin/glEnd, and glCallList replay bottoming out in the
 * same streaming draw) reaches {@code VulkanDirectGlSink.submitDraw} synchronously,
 * with no Lane 2 queue to bridge it, so in a GUI phase where no window flush, terrain
 * entry or native pass had opened the frame's recording yet it was refused NO_FRAME
 * and vanished, while queued Tessellator GUI geometry presented around it.
 * <p>
 * The fix opens the recording at the GUI phase's own entrance: the
 * {@code GuiScreen.drawScreen} bracket (and the outer {@code GuiContainer} bracket,
 * whose background draw precedes the {@code super} call) calls
 * {@link FrameCoordinator#ensureFrameRecordingAny()}, which delegates to the funnel's
 * {@code facet$ensureFrameRecording} - the terrain entry's own beginFrame pair, so
 * the seats compose instead of competing (an already-recording frame is a no-op).
 * <p>
 * Execution form: with no live coordinator the far seat must answer false and do
 * nothing (the pre-backend menu draws nothing through the sink either). The mixin
 * wiring itself is a call-site shape no headless execution can prove - the mixin
 * only exists inside a patched client - so it stays structural, the documented
 * exception in docs/test-contracts.md. The decisive leg is q-facet-v040-1609.
 */
class GuiScreenFrameRecordingContractTest {

    @Test
    void withoutACoordinatorTheGuiSeatRefusesQuietly() {
        assertFalse(FrameCoordinator.ensureFrameRecordingAny(),
                "no live coordinator: the GUI seat opens nothing and must not throw");
    }

    @Test
    void theScreenBracketsOpenTheFrameRecordingAtTheirHead() throws IOException {
        String screen = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GuiScreenDrawMixin.java");
        String container = readRepoFile(
                "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GuiContainerDrawMixin.java");
        String coordinator = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java");

        assertTrue(screen.contains("FrameCoordinator.ensureFrameRecordingAny()"),
                "GuiScreen.drawScreen HEAD must open the frame recording (C-03)");
        assertTrue(container.contains("FrameCoordinator.ensureFrameRecordingAny()"),
                "GuiContainer.drawScreen HEAD must open it before its pre-super background draw");
        int head = screen.indexOf("facet$screenTimedBegin");
        int open = screen.indexOf("ensureFrameRecordingAny()");
        int timing = screen.indexOf("FramePassTimings.begin(\"screen\")", head);
        assertTrue(head >= 0 && open > head && timing > open,
                "the opening sits inside the HEAD bracket, ahead of the draw it protects");

        assertTrue(coordinator.contains("authority.funnel.facet$ensureFrameRecording()"),
                "the far seat delegates to the funnel's ensure - the terrain entry's own pair");
        assertTrue(coordinator.contains("authority == null || authority.funnel == null"),
                "the far seat is null-safe before the backend exists");
    }

    private static String readRepoFile(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return Files.readString(direct, StandardCharsets.UTF_8);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return Files.readString(fromModule, StandardCharsets.UTF_8);
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
