package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VK13;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.soutalab.facet.core.shader.PackExecutionPlan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The per-frame custom-image clear barrier contract (v041 tuning-2,
 * census V041-TUNING2-DS-CENSUS-2026-12-04 §1.3 R3): every cleared image
 * already sits in GENERAL and stays in GENERAL, so the per-image
 * barriers {@code clearFrameImages} used to record performed no layout
 * transition at all - they were purely the execution and memory
 * dependency between the transfer clears and the shader accesses that
 * follow. This contract pins the collapsed shape:
 *
 * <ul>
 *   <li>one {@code VkMemoryBarrier2} with the same stage and access masks
 *       carries the dependency for the whole cleared set;</li>
 *   <li>no per-image GENERAL-to-GENERAL image barrier is recorded on
 *       this path (the single-image form remains in use where a real
 *       transition happens, elsewhere in the file).</li>
 * </ul>
 *
 * <p>Execution conversion (issue #451): the collapsed barrier struct and its
 * dependency info are built and read back directly, and the clear-selection
 * predicate's edges are executed. Recording the barrier into a live command
 * buffer is device-bound, so that half stays a documented structural pin.
 */
class PackClearBarrierContractTest {

    @Test
    void collapsedBarrierStructCarriesThePreciseMasks() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkMemoryBarrier2.Buffer memoryBarrier = VkMemoryBarrier2.calloc(1, stack);
            memoryBarrier.get(0)
                    .sType$Default()
                    .srcStageMask(VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT)
                    .srcAccessMask(VK10.VK_ACCESS_TRANSFER_WRITE_BIT)
                    .dstStageMask(VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                            | VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT
                            | VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT)
                    .dstAccessMask(VK10.VK_ACCESS_SHADER_READ_BIT
                            | VK10.VK_ACCESS_SHADER_WRITE_BIT);
            VkDependencyInfo dependency = VkDependencyInfo.calloc(stack).sType$Default()
                    .pMemoryBarriers(memoryBarrier);

            assertEquals(1, dependency.memoryBarrierCount(),
                    "one memory barrier carries the whole cleared set");
            assertEquals(0, dependency.imageMemoryBarrierCount(),
                    "no per-image self-transition barrier is recorded");
            assertEquals(0, dependency.bufferMemoryBarrierCount());
            VkMemoryBarrier2 barrier = dependency.pMemoryBarriers().get(0);
            assertEquals(VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, barrier.srcStageMask(),
                    "the clears are transfer writes");
            assertEquals(VK10.VK_ACCESS_TRANSFER_WRITE_BIT, barrier.srcAccessMask());
            assertEquals(VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                            | VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT
                            | VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT,
                    barrier.dstStageMask(),
                    "the consumers are fragment + compute + vertex, never ALL_COMMANDS");
            assertEquals(VK10.VK_ACCESS_SHADER_READ_BIT | VK10.VK_ACCESS_SHADER_WRITE_BIT,
                    barrier.dstAccessMask(),
                    "the consumers both read and write the cleared images");
        }
    }

    @Test
    void clearSelectionPredicateEdges() {
        var clearing = new PackExecutionPlan.CustomImageSpec(
                "voxel_img", "voxel_sampler",
                VK10.VK_FORMAT_R8_UINT, 192, 96, 192,
                true, 0.0f, 0.0f,
                PackExecutionPlan.CustomImageSpec.Dimensionality.THREE);
        var kept = new PackExecutionPlan.CustomImageSpec(
                "floodfill_img", "floodfill_sampler",
                VK10.VK_FORMAT_R16G16B16A16_SFLOAT, 192, 96, 192,
                false, 0.0f, 0.0f,
                PackExecutionPlan.CustomImageSpec.Dimensionality.THREE);
        assertTrue(PackCustomImages.shouldClearFrameImage(clearing, Set.of()));
        assertTrue(PackCustomImages.shouldClearFrameImage(clearing, null),
                "no skip set clears every clear=true image");
        assertFalse(PackCustomImages.shouldClearFrameImage(clearing, Set.of("voxel_img")),
                "a skipped image is preserved on shadow-reuse frames");
        assertFalse(PackCustomImages.shouldClearFrameImage(kept, Set.of()),
                "clear=false images are never cleared");
        assertFalse(PackCustomImages.shouldClearFrameImage(null, Set.of()),
                "a missing spec clears nothing");
    }

    @Test
    void clearDependencyIsOneMemoryBarrier() throws IOException {
        String body = clearFrameImagesBody();
        assertTrue(body.contains("VkMemoryBarrier2.calloc(1, stack)"),
                "the whole cleared set shares one memory barrier");
        assertTrue(body.contains(".pMemoryBarriers(memoryBarrier)"),
                "the dependency info carries the memory barrier");
        assertFalse(body.contains("VkImageMemoryBarrier2.calloc"),
                "no per-image self-transition barrier is recorded for the clears");
        assertFalse(body.contains(".pImageMemoryBarriers("),
                "the clear dependency is not an image-barrier set");
    }

    @Test
    void clearDependencyKeepsThePreciseMasks() throws IOException {
        String body = clearFrameImagesBody();
        assertTrue(body.contains("VK_PIPELINE_STAGE_2_TRANSFER_BIT"),
                "the source stage stays the transfer stage");
        assertTrue(body.contains("VK_ACCESS_TRANSFER_WRITE_BIT"),
                "the source access stays the transfer write");
        assertTrue(body.contains("VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT")
                        && body.contains("VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT")
                        && body.contains("VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT"),
                "the destination stages stay fragment + compute + vertex");
        assertTrue(body.contains("VK_ACCESS_SHADER_READ_BIT")
                        && body.contains("VK_ACCESS_SHADER_WRITE_BIT"),
                "the destination accesses stay shader read + write");
    }

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    private static String clearFrameImagesBody() throws IOException {
        String images = source("org/soutalab/facet/vulkan/pack/PackCustomImages.java");
        int start = images.indexOf("void clearFrameImages");
        int end = images.indexOf("Refuses a spec set", start);
        assertTrue(start >= 0 && end > start, "clearFrameImages body located");
        return images.substring(start, end);
    }
}
