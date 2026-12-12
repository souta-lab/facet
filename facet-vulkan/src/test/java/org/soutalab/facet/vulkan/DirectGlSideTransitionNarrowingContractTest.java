package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK13;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The side-FBO transition narrowing contract of {@link VulkanDirectGlSink} (bundle K, R-229,
 * sub-sheet K-2): the four layout transitions of the side bracket - into the attachment
 * layouts in {@code beginSideRendering}, back to the sampling layout in
 * {@code finishSideRendering} - name the stages and accesses a side image is actually used
 * with, instead of the whole-pipeline {@code ALL_COMMANDS} + {@code MEMORY_READ|WRITE} the
 * shared helper used to give every caller. The attachment side is
 * {@code COLOR_ATTACHMENT_OUTPUT} with {@code COLOR_ATTACHMENT_READ|WRITE} for colour and
 * {@code EARLY_FRAGMENT_TESTS|LATE_FRAGMENT_TESTS} with
 * {@code DEPTH_STENCIL_ATTACHMENT_READ|WRITE} for depth; the sampling side is
 * {@code FRAGMENT_SHADER} with {@code SHADER_SAMPLED_READ}.
 *
 * <p>The census behind the narrowing (the bundle's fix record carries it in full): a side
 * image's consumers are its own rendering, later sampling through the registry texture
 * machinery - whose resting layout is the {@code SHADER_READ_ONLY_OPTIMAL} these transitions
 * restore - and transfers, which reach the image only through the blit path's own
 * transitions. No transfer use flows through the side transitions themselves, so no
 * {@code TRANSFER} stage or access is owed here.
 *
 * <p>The blit path is explicitly not narrowed: {@code recordBlitTransfer} keeps calling the
 * helper's whole-pipeline form, bit for bit the dependency it recorded before. Narrowing it
 * is a separate seat's question (bundle L), and this contract pins that it did not move.
 *
 * <p>Source contract only, in the idiom of {@link DirectGlMainTargetBracketContractTest}:
 * the barrier arguments are built inside LWJGL stack structs, so the recorded masks are not
 * observable from a CPU test; what a device makes of the narrower dependency is the
 * acceptance leg's evidence.
 */
class DirectGlSideTransitionNarrowingContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

    @Test
    void theNarrowedSetsNameAttachmentAndSamplingOnly() throws IOException {
        String sets = methodBody(sinkSource(), "// The side bracket's dependency shape",
                "private static void beginSideRendering(");
        assertTrue(sets.contains("VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT"),
                "the sampling stage is the fragment stage");
        assertTrue(sets.contains("VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT"),
                "the sampling access is the sampled read");
        assertTrue(sets.contains("VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT"),
                "the colour attachment stage is named");
        assertTrue(sets.contains("VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT")
                        && sets.contains("VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT"),
                "the colour attachment accesses are named");
        assertTrue(sets.contains("VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT")
                        && sets.contains("VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT"),
                "the depth attachment stages are named");
        assertTrue(sets.contains("VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT")
                        && sets.contains("VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT"),
                "the depth attachment accesses are named");
        assertTrue(!sets.contains("ALL_COMMANDS") && !sets.contains("MEMORY_READ")
                        && !sets.contains("MEMORY_WRITE") && !sets.contains("TRANSFER"),
                "nothing whole-pipeline, memory-wide or transfer-shaped remains in the sets");
    }

    @Test
    void beginSideRenderingTransitionsSamplingToAttachment() throws IOException {
        String body = methodBody(sinkSource(), "private static void beginSideRendering(",
                "private void finishSideRendering(");
        assertTrue(body.contains("for (FramebufferImage color : fbo.colorImages)"),
                "every colour point of the framebuffer transitions, not only point 0");
        int colorCall = body.indexOf("transition(cmd, stack, color,");
        int colorArgs = body.indexOf("SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS,", colorCall);
        int colorDst = body.indexOf("SIDE_COLOR_ATTACHMENT_STAGE, SIDE_COLOR_ATTACHMENT_ACCESS", colorCall);
        int depthCall = body.indexOf("transition(cmd, stack, fbo.depth");
        int depthArgs = body.indexOf("SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS,", depthCall);
        int depthDst = body.indexOf("SIDE_DEPTH_ATTACHMENT_STAGE, SIDE_DEPTH_ATTACHMENT_ACCESS", depthCall);
        assertTrue(colorCall >= 0 && colorCall < colorArgs && colorArgs < colorDst && colorDst < depthCall,
                "the colour transition runs sampling side to colour-attachment side");
        assertTrue(depthCall < depthArgs && depthArgs < depthDst,
                "the depth transition runs sampling side to depth-attachment side");
        assertTrue(!body.contains("ALL_COMMANDS"),
                "no whole-pipeline stage remains in the begin transitions");
    }

    @Test
    void finishSideRenderingTransitionsAttachmentToSampling() throws IOException {
        String body = methodBody(sinkSource(), "private void finishSideRendering(",
                "private static void transition(");
        assertTrue(body.contains("for (FramebufferImage color : fbo.colorImages)"),
                "every colour point of the framebuffer transitions back, not only point 0");
        int colorCall = body.indexOf("transition(cmd, stack, color,");
        int colorArgs = body.indexOf("SIDE_COLOR_ATTACHMENT_STAGE, SIDE_COLOR_ATTACHMENT_ACCESS,", colorCall);
        int colorDst = body.indexOf("SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS", colorCall);
        int depthCall = body.indexOf("transition(cmd, stack, fbo.depth");
        int depthArgs = body.indexOf("SIDE_DEPTH_ATTACHMENT_STAGE, SIDE_DEPTH_ATTACHMENT_ACCESS,", depthCall);
        int depthDst = body.indexOf("SIDE_SAMPLING_STAGE, SIDE_SAMPLING_ACCESS", depthCall);
        assertTrue(colorCall >= 0 && colorCall < colorArgs && colorArgs < colorDst && colorDst < depthCall,
                "the colour transition runs colour-attachment side to sampling side");
        assertTrue(depthCall < depthArgs && depthArgs < depthDst,
                "the depth transition runs depth-attachment side to sampling side");
        assertTrue(!body.contains("ALL_COMMANDS"),
                "no whole-pipeline stage remains in the finish transitions");
    }

    @Test
    void theBlitPathKeepsTheWholePipelineForm() throws IOException {
        String source = sinkSource();
        String blit = methodBody(source, "private static void recordBlitTransfer(",
                "private static ActiveRenderTargets.RenderTargetView targetView");
        assertTrue(blit.contains("transition(cmd, stack, source, transfer.sourceLayout(), srcLayout)")
                        && blit.contains("transition(cmd, stack, destination, transfer.destinationLayout(), dstLayout)")
                        && blit.contains("transition(cmd, stack, source, srcLayout, transfer.sourceLayout())")
                        && blit.contains("transition(cmd, stack, destination, dstLayout,"),
                "all four blit transitions keep the helper's short form");
        assertTrue(!blit.contains("SIDE_"),
                "no narrowed set leaks into the blit path");
        String helper = methodBody(source, "The whole-pipeline form of",
                "private void applyDynamicState");
        int wholePipeline = helper.split("VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT", -1).length - 1;
        assertEquals(2, wholePipeline,
                "the whole-pipeline stage survives only as the short form's source and"
                        + " destination - the blit's dependency is unchanged");
        assertTrue(helper.contains("oldLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : srcStageMask")
                        && helper.contains("oldLayout == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : srcAccessMask"),
                "the parameterized form keeps the UNDEFINED-old-layout empty source side");
    }

    @Test
    void theMaskConstantsCarryExactlyTheNarrowedBits() throws Exception {
        assertEquals(VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                constant("SIDE_SAMPLING_STAGE"), "sampling stage is fragment only");
        assertEquals(VK13.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT,
                constant("SIDE_SAMPLING_ACCESS"), "sampling access is sampled-read only");
        assertEquals(VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                constant("SIDE_COLOR_ATTACHMENT_STAGE"), "colour stage is attachment-output only");
        assertEquals(VK13.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT
                        | VK13.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT,
                constant("SIDE_COLOR_ATTACHMENT_ACCESS"), "colour accesses are read|write");
        assertEquals(VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                        | VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT,
                constant("SIDE_DEPTH_ATTACHMENT_STAGE"), "depth stages are early|late fragment tests");
        assertEquals(VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_READ_BIT
                        | VK13.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT,
                constant("SIDE_DEPTH_ATTACHMENT_ACCESS"), "depth accesses are read|write");
    }

    @Test
    void noNarrowedMaskLeaksWholePipelineMemoryOrTransferBits() throws Exception {
        long stageLeak = VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT
                | VK13.VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT
                | VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT
                | VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
        long accessLeak = VK13.VK_ACCESS_2_MEMORY_READ_BIT
                | VK13.VK_ACCESS_2_MEMORY_WRITE_BIT
                | VK13.VK_ACCESS_2_TRANSFER_READ_BIT
                | VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT;
        for (String stage : new String[]{"SIDE_SAMPLING_STAGE", "SIDE_COLOR_ATTACHMENT_STAGE",
                "SIDE_DEPTH_ATTACHMENT_STAGE"}) {
            assertEquals(0L, constant(stage) & stageLeak,
                    stage + " carries no whole-pipeline or transfer stage bit");
            assertTrue(constant(stage) != 0L, stage + " is a real dependency, not empty");
        }
        for (String access : new String[]{"SIDE_SAMPLING_ACCESS", "SIDE_COLOR_ATTACHMENT_ACCESS",
                "SIDE_DEPTH_ATTACHMENT_ACCESS"}) {
            assertEquals(0L, constant(access) & accessLeak,
                    access + " carries no memory-wide or transfer access bit");
            assertTrue(constant(access) != 0L, access + " is a real dependency, not empty");
        }
        // The three seats are distinct dependencies: sampling never aliases an
        // attachment seat, so a swapped argument cannot pass by coincidence.
        assertTrue(constant("SIDE_SAMPLING_STAGE") != constant("SIDE_COLOR_ATTACHMENT_STAGE"));
        assertTrue(constant("SIDE_SAMPLING_STAGE") != constant("SIDE_DEPTH_ATTACHMENT_STAGE"));
        assertTrue(constant("SIDE_COLOR_ATTACHMENT_ACCESS") != constant("SIDE_DEPTH_ATTACHMENT_ACCESS"));
    }

    private static long constant(String name) throws Exception {
        java.lang.reflect.Field field = VulkanDirectGlSink.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.getLong(null);
    }

    // -- helpers ----------------------------------------------------------------

    private static String sinkSource() throws IOException {
        return Files.readString(findRepoFile(SINK_SOURCE));
    }

    /** The slice of {@code source} from the method's declaration to the next member's. */
    private static String methodBody(String source, String declaration, String nextMember) {
        int start = source.indexOf(declaration);
        assertTrue(start >= 0, "declaration present: " + declaration);
        int end = source.indexOf(nextMember, start);
        assertTrue(end > start, "next member present after " + declaration + ": " + nextMember);
        return source.substring(start, end);
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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
