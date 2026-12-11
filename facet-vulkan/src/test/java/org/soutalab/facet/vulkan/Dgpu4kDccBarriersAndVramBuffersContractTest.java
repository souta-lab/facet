package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;
import org.soutalab.facet.vulkan.hal.VulkanMemoryProfile;
import org.soutalab.facet.vulkan.terrain.lane1.Lane1TerrainFrontend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the dGPU 4K work of PR #553, as landed after its merge-up onto the
 * PR #551 design: the frame colour image rests in COLOR_ATTACHMENT_OPTIMAL (that half is
 * #551's form, where {@code COLOR_RENDER_LAYOUT} itself is the attachment-optimal layout),
 * the pre-recorded present transition out of that layout is narrowed to the
 * colour-attachment-output stage, the frame funnel's submit wait stage is narrowed the
 * same way, and Lane 1's GPU-only cull/atlas buffers sit in DEVICE_LOCAL VRAM on discrete
 * GPUs (the half that is unique to #553).
 *
 * <p>Structural seats: the barrier stage and funnel wait-stage pins read
 * source text because recording/submitting needs a live device; that shape
 * is the contract there, per AGENTS.md. The slot mapping is executed.
 */
final class Dgpu4kDccBarriersAndVramBuffersContractTest {

    private static final String SWAPCHAIN_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java";
    private static final String COORDINATOR_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";

    @Test
    void mainColorRenderLayoutIsColorAttachmentOptimal() {
        assertEquals(VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                GllessFrameTarget.COLOR_RENDER_LAYOUT,
                "main frame colour image must rest in COLOR_ATTACHMENT_OPTIMAL so hardware DCC/CCS remains active");
    }

    @Test
    void presentTransitionOutOfColorAttachmentOptimalIsNarrowed() throws Exception {
        var slot = VulkanSwapchain.class.getDeclaredMethod("facet$presentTransitionSlot", int.class);
        slot.setAccessible(true);
        assertEquals(0, slot.invoke(null, VK10.VK_IMAGE_LAYOUT_UNDEFINED));
        assertEquals(1, slot.invoke(null, VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL));
        assertEquals(2, slot.invoke(null, org.lwjgl.vulkan.KHRSwapchain.VK_IMAGE_LAYOUT_PRESENT_SRC_KHR));
        assertEquals(-1, slot.invoke(null, 9999),
                "unlisted layouts have no pre-recorded transition slot");
        String source = Files.readString(findRepoFile(SWAPCHAIN_SOURCE));
        int recordStart = source.indexOf("private boolean recordPresentTransition(");
        assertTrue(recordStart >= 0, "the present transition recording seat is present");
        String recordBody = source.substring(recordStart, source.indexOf("\n    }", recordStart));
        assertTrue(recordBody.contains("VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT"),
                "the COLOR_ATTACHMENT_OPTIMAL -> PRESENT_SRC_KHR barrier waits only at attachment output");
    }

    @Test
    void frameCoordinatorFunnelWaitStageIsNarrowed() throws IOException {
        String source = Files.readString(findRepoFile(COORDINATOR_SOURCE));
        String narrowed = "VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT | VK_PIPELINE_STAGE_TRANSFER_BIT";
        int first = source.indexOf(narrowed);
        assertTrue(first >= 0, "the funnel wait stage is narrowed off ALL_COMMANDS");
        assertTrue(source.indexOf(narrowed, first + 1) > first,
                "both funnel submit paths carry the narrowed wait stage");
    }

    @Test
    void lane1GpuOnlyBuffersUseDeviceLocalOnDiscreteGpusOnly() {
        assertTrue(Lane1TerrainFrontend.shouldUseDeviceLocalBuffer(VulkanMemoryProfile.DGPU_STAGED, false));
        assertTrue(Lane1TerrainFrontend.shouldUseDeviceLocalBuffer(VulkanMemoryProfile.DGPU_REBAR, false));
        assertFalse(Lane1TerrainFrontend.shouldUseDeviceLocalBuffer(VulkanMemoryProfile.UMA_ZERO_COPY, false));
        assertFalse(Lane1TerrainFrontend.shouldUseDeviceLocalBuffer(null, false));

        // Debug census readback forces host-mapped placement even on dGPUs.
        assertFalse(Lane1TerrainFrontend.shouldUseDeviceLocalBuffer(VulkanMemoryProfile.DGPU_STAGED, true));
        assertFalse(Lane1TerrainFrontend.shouldUseDeviceLocalBuffer(VulkanMemoryProfile.DGPU_REBAR, true));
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
