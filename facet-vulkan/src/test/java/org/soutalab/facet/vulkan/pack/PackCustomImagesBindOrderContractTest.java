package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.PackExecutionPlan;

import java.util.List;
import java.util.Map;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bind-order contract of the Run 4-2 device-lost chain (seat 1,
 * PACK42-SEATS-2026-12-03): a non-sparse image must be completely bound
 * to device memory before any view of it is created
 * (VUID-VkImageViewCreateInfo-image-01020). {@code PackCustomImages}
 * created every view in its first pass and bound the memory in its
 * second, so each declared {@code image.*} fired 01020 exactly once -
 * four hits in Complementary VERYHIGH, whose colored-lighting set
 * declares four images, and zero in BSL, whose image set is empty under
 * its default profile. The class now mirrors the {@code PackAttachments}
 * two-pass shape: creation and memory requirements in the first pass,
 * the view created inside the bind step, after
 * {@code vkBindImageMemory}. The same fix carries the seat's companion
 * finding: the two barriers that order accesses to these images (the
 * UNDEFINED -&gt; GENERAL transition and the per-frame clear) name the
 * vertex stage among their destination stages, because the pack's
 * shadow vertex shader stores into the voxel and puddle images.
 *
 * <p>Execution half: the name-claim index resize refuses on and the
 * integer-format classification the clear path branches on are driven
 * directly. The bind/view order and barrier stage pins stay source-shape:
 * the class drives a real device, so the order it issues native calls in
 * cannot run headless - a code-shape contract per AGENTS.md.
 */
class PackCustomImagesBindOrderContractTest {

    private static String source() throws IOException {
        String relative = "org/soutalab/facet/vulkan/pack/PackCustomImages.java";
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    /** The text of one method: from its signature marker to the next marker. */
    private static String methodBody(String source, String from, String to) {
        int start = source.indexOf(from);
        assertTrue(start >= 0, "method present: " + from);
        int end = source.indexOf(to, start);
        assertTrue(end > start, "method body ends at: " + to);
        return source.substring(start, end);
    }

    @Test
    void createImageCreatesNoView() throws IOException {
        // The body ends at its own return: the bind step's javadoc sits
        // between the two signatures and names the view call it explains.
        String createImage = methodBody(source(),
                "private Owned createImage(",
                "return owned;");
        assertFalse(createImage.contains("vkCreateImageView"),
                "the first pass creates the image and reads its requirements only;"
                        + " the view belongs to the bind step, after the memory bind");
        assertTrue(createImage.contains("vkCreateImage"),
                "the first pass still creates the image");
        assertTrue(createImage.contains("vkGetImageMemoryRequirements"),
                "the first pass still reads the memory requirements the slab sizing sums");
    }

    @Test
    void bindImageCreatesTheViewAfterTheMemoryBind() throws IOException {
        String bindImage = methodBody(source(),
                "private void bindImage(",
                "private void transitionToGeneral(");
        int bind = bindImage.indexOf("vkBindImageMemory");
        int view = bindImage.indexOf("vkCreateImageView");
        assertTrue(bind >= 0, "the bind step binds the image memory");
        assertTrue(view > bind,
                "the view is created after vkBindImageMemory, never before it");
    }

    @Test
    void theTransitionBarrierNamesTheVertexStage() throws IOException {
        String transition = methodBody(source(),
                "private void transitionToGeneral(",
                "private void clear(");
        assertTrue(transition.contains("VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT"),
                "the UNDEFINED -> GENERAL transition orders the vertex stage's"
                        + " image stores (the shadow voxelization writes)");
    }

    @Test
    void theFrameClearBarrierNamesTheVertexStage() throws IOException {
        String clearFrame = methodBody(source(),
                "void clearFrameImages(",
                "static void requireSamplerNamesUnique");
        assertTrue(clearFrame.contains("VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT"),
                "the per-frame clear barrier orders the vertex stage's image"
                        + " stores behind the clear, like the fragment and compute stages");
    }

    private static PackExecutionPlan.CustomImageSpec spec(String name, String samplerName) {
        return new PackExecutionPlan.CustomImageSpec(name, samplerName,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM, 64, 64, 1, true, 0.0f, 0.0f);
    }

    @Test
    void nameIndexClaimsBothSpellingsOfEverySpec() {
        Map<String, Integer> index = PackCustomImages.nameIndex(List.of(
                spec("voxelImg", "voxelSampler"),
                spec("puddleImg", null),
                spec("sameImg", "sameImg")));
        assertEquals(Map.of("voxelImg", 0, "voxelSampler", 0,
                        "puddleImg", 1, "sameImg", 2), index,
                "image and sampler names both claim their spec; an unaddressable "
                        + "(null sampler) spec claims only its image name, and a spec "
                        + "whose two spellings match claims the name once");
        assertTrue(PackCustomImages.nameIndex(List.of()).isEmpty(),
                "no specs claim no names (the BSL empty image set)");
    }

    @Test
    void nameIndexRefusesANameClaimedByTwoSpecs() {
        IllegalStateException imageVsSampler = assertThrows(IllegalStateException.class,
                () -> PackCustomImages.nameIndex(List.of(
                        spec("sharedImg", "aSampler"), spec("otherImg", "sharedImg"))),
                "a sampler name colliding with another spec's image name is refused "
                        + "before anything is created");
        assertTrue(imageVsSampler.getMessage().contains("sharedImg")
                        && imageVsSampler.getMessage().contains("otherImg"),
                "the refusal names both images and the shared name: "
                        + imageVsSampler.getMessage());
        assertThrows(IllegalStateException.class,
                () -> PackCustomImages.nameIndex(List.of(
                        spec("dupImg", "oneSampler"), spec("dupImg", "twoSampler"))),
                "two specs with the same image name are refused");
    }

    @Test
    void integerFormatClassificationMatchesTheClearBranch() {
        int[] integer = {
                org.lwjgl.vulkan.VK10.VK_FORMAT_R8_UINT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R8_SINT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SINT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R64_UINT,
                org.lwjgl.vulkan.VK13.VK_FORMAT_A2B10G10R10_UINT_PACK32,
                org.lwjgl.vulkan.VK10.VK_FORMAT_S8_UINT};
        for (int format : integer) {
            assertTrue(PackCustomImages.isIntegerFormat(format),
                    "integer format " + format + " takes the integer clear");
        }
        int[] notInteger = {
                org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R16G16B16A16_SFLOAT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT,
                org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED};
        for (int format : notInteger) {
            assertFalse(PackCustomImages.isIntegerFormat(format),
                    "non-integer format " + format + " takes the float clear");
        }
    }
}
