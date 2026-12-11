package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT;

/**
 * Compliance guard for V040-FINAL-PLAN §2.2 P3/P4 and §2.4 (Vulkan 1.3 synchronization2):
 * the shader-pack execution package must record all barriers via {@code vkCmdPipelineBarrier2}
 * and carry zero legacy VK10 {@code vkCmdPipelineBarrier(} invocations.
 *
 * <p>Execution half: the synchronization2 stage table and the pending-barrier
 * folding that feeds the single {@code vkCmdPipelineBarrier2} flush are driven
 * directly. The package scan below is the structural remainder per AGENTS.md:
 * a banned identifier is a code-shape contract.
 */
final class PackSync2ComplianceTest {

    @Test
    void packPackageUsesOnlySynchronization2Barriers() throws IOException {
        Path packDir = Path.of("src/main/java/org/soutalab/facet/vulkan/pack");
        assertTrue(Files.isDirectory(packDir), "pack source dir missing: " + packDir.toAbsolutePath());

        List<String> violations = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(packDir)) {
            for (Path file : paths.filter(p -> p.toString().endsWith(".java")).toList()) {
                List<String> lines = Files.readAllLines(file);
                for (int i = 0; i < lines.size(); i++) {
                    String trimmed = lines.get(i).trim();
                    if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")
                            || trimmed.startsWith("import ")) {
                        continue;
                    }
                    if (trimmed.contains("vkCmdPipelineBarrier(")) {
                        violations.add(file.getFileName() + ":" + (i + 1) + ": " + trimmed);
                    }
                }
            }
        }
        assertTrue(violations.isEmpty(),
                "Legacy VK10 vkCmdPipelineBarrier( found in vulkan/pack (use vkCmdPipelineBarrier2): "
                        + violations);
    }

    @Test
    void stageMasksArePreciseSync2ScopesNeverAllCommands() {
        assertEquals(VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT
                        | VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                        | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                        | VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_GENERAL));
        assertEquals(VK_PIPELINE_STAGE_2_TRANSFER_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL));
        assertEquals(VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT,
                PackAttachments.stageMaskForLayout(VK_IMAGE_LAYOUT_UNDEFINED));
        for (int layout = 0; layout <= 8; layout++) {
            assertTrue((PackAttachments.stageMaskForLayout(layout)
                            & VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT) == 0L,
                    "no layout scope drains the whole pipeline: " + layout);
        }
    }

    @Test
    void chainedTransitionsFoldIntoOneSync2Barrier() {
        List<PackAttachments.PendingBarrier> pending = new ArrayList<>();
        PackAttachments.appendFolded(pending, new PackAttachments.PendingBarrier(
                7L, 1, 0, 1, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, 11L, 12, 13L, 14));
        PackAttachments.appendFolded(pending, new PackAttachments.PendingBarrier(
                7L, 1, 0, 1, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, 21L, 22, 23L, 24));
        assertEquals(1, pending.size(), "the round trip is one barrier at the flush");
        PackAttachments.PendingBarrier folded = pending.get(0);
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, folded.oldLayout());
        assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, folded.newLayout());
        assertEquals(11L, folded.srcStageMask(), "first entry's source scope survives");
        assertEquals(23L, folded.dstStageMask(), "second entry's destination scope survives");
        // A non-chaining transition for the same image does not fold.
        PackAttachments.appendFolded(pending, new PackAttachments.PendingBarrier(
                7L, 1, 0, 1, VK_IMAGE_LAYOUT_GENERAL,
                VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, 31L, 32, 33L, 34));
        assertEquals(2, pending.size());
    }
}
