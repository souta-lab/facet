package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The descWriteCensus wiring contract (q-facet-v040-0418): every graphics or compute
 * descriptor writer that can declare a layout for an image it did not transition must
 * pass its write through {@link VulkanDescriptorWrites#note} first, so the leg that
 * reports VUID-vkCmdDraw-None-09600 also names the writer.
 * <p>
 * PR #661 wired the immediate pipelines and the DirectGl sink and its acceptance leg
 * still reported the same 09600 with no frame-image write in the census: the writer
 * was in the unwired remainder. The seats pinned here are that remainder - the shared
 * fullscreen-pass descriptor writer (whose vanilla-post caller declares GENERAL
 * outright), the opaque copy's scratch write (GENERAL outright, on the dispatch bind
 * point) and the instance store's lightmap write (a caller-supplied layout).
 * Source-shape pins in the neighbouring contract tests' style: they prove the wiring,
 * not a frame; the validation leg is the measurement.
 */
class DescWriteCensusWiringContractTest {

    @Test
    void theFullscreenPassDescriptorWriterIsCensusWired() throws IOException {
        String source = source("FullscreenPassPipeline.java");
        int method = source.indexOf("long descriptorSet(MemoryStack stack, Image[] images,");
        assertTrue(method >= 0, "the fullscreen pass descriptor writer is present");
        int methodEnd = source.indexOf("\n    void draw(", method);
        assertTrue(methodEnd > method, "the descriptor writer body is delimited");
        String body = source.substring(method, methodEnd);
        int note = body.indexOf("VulkanDescriptorWrites.note(writes, \"FullscreenPassPipeline\")");
        int update = body.indexOf("vkUpdateDescriptorSets(device, writes, null)");
        assertTrue(note >= 0, "the fullscreen pass writer passes its writes through the census");
        assertTrue(update > note, "the census note precedes the descriptor update it describes");
    }

    @Test
    void theOpaqueCopyScratchWriteIsCensusWired() throws IOException {
        String source = source("VulkanOpaqueCopy.java");
        int note = source.indexOf("VulkanDescriptorWrites.note(write, \"VulkanOpaqueCopy\", sourceImage)");
        int update = source.indexOf("vkUpdateDescriptorSets(device, write, null)");
        assertTrue(note >= 0, "the opaque copy passes its scratch write through the census");
        assertTrue(update > note, "the census note precedes the descriptor update it describes");
    }

    @Test
    void theInstanceStoreLightmapWriteIsCensusWired() throws IOException {
        String source = source("InstanceDataStore.java");
        int method = source.indexOf("private void writeLightmap(int slot,");
        assertTrue(method >= 0, "the instance store lightmap writer is present");
        int methodEnd = source.indexOf("\n    }", method);
        assertTrue(methodEnd > method, "the lightmap writer body is delimited");
        String body = source.substring(method, methodEnd);
        int note = body.indexOf("VulkanDescriptorWrites.note(write, \"InstanceDataStore\")");
        int update = body.indexOf("vkUpdateDescriptorSets(this.context.device(), write, null)");
        assertTrue(note >= 0, "the lightmap writer passes its write through the census");
        assertTrue(update > note, "the census note precedes the descriptor update it describes");
    }

    private static String source(String fileName) throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/" + fileName));
    }

    private static Path findRepoFile(String relative) {
        Path dir = Paths.get("").toAbsolutePath();
        for (int i = 0; i < 8 && dir != null; i++) {
            Path candidate = dir.resolve(relative);
            if (Files.exists(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IllegalStateException("repo file not found from the test working directory: " + relative);
    }
}
