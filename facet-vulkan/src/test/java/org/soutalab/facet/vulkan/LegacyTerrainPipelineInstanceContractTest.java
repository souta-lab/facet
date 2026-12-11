package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The old terrain factory only supplies the attachment layout contract.
 * <p>
 * Execution half: the layout constants are read from the class itself and the
 * class shape (final, no accessible constructor, no instance API) is checked by
 * reflection. The remaining pins are banned-identifier source checks - the
 * contract is that the removed instance pipeline's names stay out of these two
 * files - which is a code-shape contract per AGENTS.md, so they stay as grep.
 */
class LegacyTerrainPipelineInstanceContractTest {

    private static final String PIPELINE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTerrainPipeline.java";
    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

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
    void theInstancePipelineStaysRemoved() throws IOException {
        String pipeline = read(PIPELINE);
        assertFalse(pipeline.contains("new VulkanTerrainPipeline"),
                "no instance of the terrain pipeline may be constructed");
        assertFalse(pipeline.contains("VulkanTerrainPipeline create("),
                "the dead create(...) factory must not return");
        assertFalse(pipeline.contains("PassSpec"),
                "the per-pass description belonged to the removed instance pipeline");
        assertFalse(pipeline.contains("VertexLayout"),
                "the vertex-layout description belonged to the removed instance pipeline");
        assertFalse(pipeline.contains("void createRenderPass("),
                "the instance render-pass builder must not return");
        assertFalse(pipeline.contains("vkCreateGraphicsPipelines"),
                "graphics pipelines live with their live owners");
        assertFalse(pipeline.contains("bindTextures"),
                "the instance descriptor binding API must not return");
    }

    @Test
    void theAttachmentLayoutsFollowTheFrameTargetBarriers() throws IOException {
        String pipeline = read(PIPELINE);
        assertTrue(pipeline.contains("COLOR_ATTACHMENT_LAYOUT = GllessFrameTarget.COLOR_RENDER_LAYOUT"));
        assertTrue(pipeline.contains("DEPTH_ATTACHMENT_LAYOUT = GllessFrameTarget.DEPTH_RENDER_LAYOUT"));
        assertFalse(pipeline.contains("VkRenderPass"));
        assertFalse(pipeline.contains("vkCreateRenderPass"));
    }

    @Test
    void theLayoutConstantsAreTheFrameTargetRenderLayouts() {
        assertEquals(GllessFrameTarget.COLOR_RENDER_LAYOUT,
                VulkanTerrainPipeline.COLOR_ATTACHMENT_LAYOUT,
                "colour attachment layout follows the frame target barrier layout");
        assertEquals(GllessFrameTarget.DEPTH_RENDER_LAYOUT,
                VulkanTerrainPipeline.DEPTH_ATTACHMENT_LAYOUT,
                "depth attachment layout follows the frame target barrier layout");
        assertEquals(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                VulkanTerrainPipeline.COLOR_ATTACHMENT_LAYOUT);
        assertEquals(org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL,
                VulkanTerrainPipeline.DEPTH_ATTACHMENT_LAYOUT);
    }

    @Test
    void theClassIsAConstantsOnlyHolder() {
        assertTrue(Modifier.isFinal(VulkanTerrainPipeline.class.getModifiers()),
                "the constants holder cannot be subclassed back into an instance pipeline");
        assertEquals(1, VulkanTerrainPipeline.class.getDeclaredConstructors().length);
        assertTrue(Modifier.isPrivate(
                        VulkanTerrainPipeline.class.getDeclaredConstructors()[0].getModifiers()),
                "no instance of the terrain pipeline can be constructed");
        assertEquals(0, VulkanTerrainPipeline.class.getDeclaredMethods().length,
                "the holder declares no methods - no factory, no render-pass builder, no binding API");
        for (java.lang.reflect.Field field : VulkanTerrainPipeline.class.getDeclaredFields()) {
            assertTrue(Modifier.isStatic(field.getModifiers())
                            && Modifier.isFinal(field.getModifiers()),
                    "every field is a constant: " + field.getName());
        }
    }

    @Test
    void theRecorderKeepsNoDeadTerrainBranches() throws IOException {
        String recorder = read(RECORDER);
        assertFalse(recorder.contains("terrainPipelineForFrame"),
                "the write-only frame terrain field must not return");
        assertFalse(recorder.contains("terrain.renderPass()"),
                "no recorder seat may select a pass from a terrain pipeline again");
        assertFalse(recorder.contains("VulkanTerrainPipeline terrain"),
                "the always-null terrain locals/parameters must not return");
        assertFalse(recorder.contains("VulkanTerrainPipeline ui"),
                "the always-null ui local must not return");
        assertFalse(recorder.contains("drawImmediateIsolationQuad"),
                "the isolation-quad draw was unreachable behind an always-null guard and must not return");
        assertTrue(recorder.contains("recordImmediateOnlyPass(MemoryStack stack)"),
                "the immediate window records with dynamic rendering");
    }
}
