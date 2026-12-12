package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.BlendStateSpec;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_D32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_UNDEFINED;
import static org.lwjgl.vulkan.VK10.VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;

/**
 * The generation-input contract of the pack shadow fix (2026-11-29): the inputs a
 * pack hands the pipeline factory must be internally consistent - blend spec
 * covering every colour attachment, no depth/stencil format in a colour slot, a
 * depth format in the depth slot - and any inconsistency fails in Java, before a
 * single native struct is built. The two deaths this pins against
 * (PACK-CONFIRM-LEG-VERDICTS-2026-11-29): BSL's shadow generation read past the
 * end of a 1-entry blend spec against the shadow scope's 2 colours
 * (IndexOutOfBounds in the factory), and Complementary's handed the driver a
 * colour list headed by VK_FORMAT_D32_SFLOAT - the shadow pass's second depth
 * target, demoted to a colour attachment by the scope builder - and segfaulted
 * inside ANV's vkCreateGraphicsPipelines (VUID 06582 in the same run).
 */
class PackShadowGenerationContractTest {

    private static PackPipelineFactory.GraphicsRequest request(
            String cacheKey, List<Integer> colorFormats, int depthFormat, BlendStateSpec blendSpec) {
        return new PackPipelineFactory.GraphicsRequest(
                cacheKey, new int[0], new int[0], null, 0L,
                colorFormats, depthFormat, blendSpec,
                depthFormat != 0, false, false, VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
    }

    @Test
    void depthStencilClassificationCoversTheVulkanDepthSet() {
        assertTrue(PackPipelineFactory.isDepthStencilFormat(VK_FORMAT_D32_SFLOAT));
        assertTrue(PackPipelineFactory.isDepthStencilFormat(124), "D16_UNORM");
        assertTrue(PackPipelineFactory.isDepthStencilFormat(127), "S8_UINT");
        assertTrue(PackPipelineFactory.isDepthStencilFormat(130), "D32_SFLOAT_S8_UINT");
        assertFalse(PackPipelineFactory.isDepthStencilFormat(VK_FORMAT_R8G8B8A8_UNORM));
        assertFalse(PackPipelineFactory.isDepthStencilFormat(VK_FORMAT_UNDEFINED));
        assertFalse(PackPipelineFactory.isDepthStencilFormat(122),
                "B10G11R11_UFLOAT_PACK32 is a colour format (the terrain shadow lists carry it)");
    }

    @Test
    void rejectsADepthFormatHeadingTheColourList() {
        // Complementary's generation=3 input, verbatim in shape: colors=[126, 37].
        var request = request("shadow@2048x2048/2/126",
                List.of(VK_FORMAT_D32_SFLOAT, 37), VK_FORMAT_D32_SFLOAT, BlendStateSpec.opaque(2));
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(request));
        assertTrue(failure.getMessage().contains("shadow@2048x2048/2/126"),
                "the failure names the request: " + failure.getMessage());
        assertTrue(failure.getMessage().contains("colour attachment 0"),
                "the failure names the offending slot: " + failure.getMessage());
    }

    @Test
    void rejectsADepthFormatInAnyColourSlot() {
        var request = request("gbuffers@1280x720/2/126",
                List.of(VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_D32_SFLOAT),
                VK_FORMAT_D32_SFLOAT, BlendStateSpec.opaque(2));
        assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(request));
    }

    @Test
    void rejectsANonDepthDepthFormat() {
        var request = request("shadow@2048x2048/1/44",
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_R8G8B8A8_UNORM,
                BlendStateSpec.opaque(1));
        assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(request));
    }

    @Test
    void rejectsABlendSpecShorterThanTheColourList() {
        // BSL's generation input, verbatim in shape: a 1-entry spec against 2 colours.
        var request = request("shadow@2048x2048/2/126",
                List.of(VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM),
                VK_FORMAT_D32_SFLOAT, BlendStateSpec.opaque(1));
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(request));
        assertTrue(failure.getMessage().contains("blend spec covers 1"),
                "the failure states both counts: " + failure.getMessage());
    }

    @Test
    void acceptsTheShadowShapesOnceComposed() {
        // BSL's shape after the executor composes the spec to the 1-colour scope.
        assertDoesNotThrow(() -> PackPipelineFactory.validateGraphicsRequest(request(
                "shadow@2048x2048/1/126",
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_D32_SFLOAT,
                BlendStateSpec.opaque(1).covering(1))));
        // Complementary's shape: 2 declared colours, spec covering both.
        assertDoesNotThrow(() -> PackPipelineFactory.validateGraphicsRequest(request(
                "shadow@2048x2048/2/126",
                List.of(VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM),
                VK_FORMAT_D32_SFLOAT,
                BlendStateSpec.opaque(1).covering(2))));
        // A colourless depth-only request with no spec is well-formed.
        assertDoesNotThrow(() -> PackPipelineFactory.validateGraphicsRequest(request(
                "shadow@2048x2048/0/126",
                List.of(), VK_FORMAT_D32_SFLOAT, null)));
        // The fullscreen path's null spec (factory substitutes opaque per attachment).
        assertDoesNotThrow(() -> PackPipelineFactory.validateGraphicsRequest(request(
                "final@1280x720/1/0",
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_UNDEFINED, null)));
    }

    // ------------------------------------------------------------------
    // Source-shape pins: the seats are single and named (house style).

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    @Test
    void theFactoryValidatesBeforeAnyNativeWork() throws IOException {
        String factory = source("org/soutalab/facet/vulkan/pack/PackPipelineFactory.java");
        assertEquals(1, occurrences(factory, "validateGraphicsRequest(request);"),
                "graphicsPipeline runs the gate exactly once, on its request");
        assertTrue(factory.indexOf("validateGraphicsRequest(request);")
                        < factory.indexOf("VulkanContext.createGraphicsPipelines"),
                "the gate sits before the native create call it protects");
    }

    @Test
    void theExecutorComposesTheBlendSpecToTheScope() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertEquals(1, occurrences(executor, "spec.blendSpec().covering(colorFormats.size())"),
                "the non-terrain request build is the one covering seat");
    }

    @Test
    void opaqueShadowDepthIsCopiedBetweenTheWindowPhasesAndBeforeTranslucentTerrain() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int translucent = executor.indexOf("kind == TerrainPassKind.SHADOW_TRANSLUCENT");
        // BH10-3, in the P0-3 segment-scope shape: the opaque window phase
        // draws in the first segment scope, the snapshot - the copy the
        // compiler's contract defines as opaque depth - sits between the
        // scopes, and the translucent phase draws in the second scope ahead
        // of the translucent terrain kind, so translucent casters cannot
        // pollute shadowtex1.
        int opaque = executor.indexOf("drawShadowWindow(cmd, load, slot, env, pass, false);", translucent);
        int snapshot = executor.indexOf("snapshotShadowDepth(cmd);", opaque);
        int translucentPhase = executor.indexOf("drawShadowWindow(cmd, load, slot, env, pass, true);", snapshot);
        int draw = executor.indexOf("terrainDriver.recordTerrainDrawsInScope", translucentPhase);
        assertTrue(translucent >= 0 && translucent < opaque && opaque < snapshot
                && snapshot < translucentPhase && translucentPhase < draw);
        assertTrue(executor.contains("attachments.copyReadToWrite(cmd, \"shadowtex0\", \"shadowtex1\");"));
        assertTrue(executor.contains("attachments.transitionWriteToAttachment(cmd, \"shadowtex0\");"));
    }

    @Test
    void theScopeBuilderFailsOnASecondDepthTargetInsteadOfDemotingIt() throws IOException {
        String attachments = source("org/soutalab/facet/vulkan/pack/PackAttachments.java");
        assertTrue(attachments.contains("name two depth targets"),
                "a second depth-kind output is an explicit failure, never a colour");
        assertFalse(attachments.contains("isDepth(target.spec) && depth == null"),
                "the demotion branch (first depth wins, the rest become colours) is gone");
    }

    @Test
    void depthStencilSetIsExactlyTheSevenVulkanFormats() {
        // Exhaustive over the format space the pack route can name: only
        // D16, X8_D24, D32, S8, D16_S8, D24_S8, D32_S8 (124..130) classify.
        for (int format = 0; format <= 200; format++) {
            assertEquals(format >= 124 && format <= 130,
                    PackPipelineFactory.isDepthStencilFormat(format), "format " + format);
        }
        assertFalse(PackPipelineFactory.isDepthStencilFormat(-1));
    }

    @Test
    void rejectsMissingDepthCompareAndBadDepthBoundsShapes() {
        var noCompare = new PackPipelineFactory.GraphicsRequest(
                "k", new int[0], new int[0], null, 0L,
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_D32_SFLOAT,
                BlendStateSpec.opaque(1), true, false, false,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST, null);
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(noCompare));
        assertTrue(failure.getMessage().contains("depth comparison"), failure.getMessage());
        // depthBoundsTest without a depth format, and with depthWrite, both fail;
        // the read-only shape passes.
        var boundsNoDepth = new PackPipelineFactory.GraphicsRequest(
                "k", new int[0], new int[0], null, 0L,
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_UNDEFINED,
                BlendStateSpec.opaque(1), true, false, false,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                false, true, 0.0f, 1.0f, false);
        assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(boundsNoDepth));
        var boundsWrite = new PackPipelineFactory.GraphicsRequest(
                "k", new int[0], new int[0], null, 0L,
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_D32_SFLOAT,
                BlendStateSpec.opaque(1), true, true, false,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                false, true, 0.0f, 1.0f, false);
        assertThrows(IllegalArgumentException.class,
                () -> PackPipelineFactory.validateGraphicsRequest(boundsWrite));
        var boundsReadOnly = new PackPipelineFactory.GraphicsRequest(
                "k", new int[0], new int[0], null, 0L,
                List.of(VK_FORMAT_R8G8B8A8_UNORM), VK_FORMAT_D32_SFLOAT,
                BlendStateSpec.opaque(1), true, false, false,
                VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST,
                org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT,
                false, true, 0.0f, 1.0f, false);
        assertDoesNotThrow(() -> PackPipelineFactory.validateGraphicsRequest(boundsReadOnly));
    }

    @Test
    void blendSpecCoveringWidensWithNoWriteAndNeverShrinks() {
        BlendStateSpec one = BlendStateSpec.opaque(1);
        BlendStateSpec widened = one.covering(3);
        assertEquals(3, widened.attachmentCount());
        assertEquals(one.forAttachment(0), widened.forAttachment(0),
                "declared entries keep their order and meaning");
        assertEquals(org.soutalab.facet.core.shader.AttachmentBlendSpec.noWrite(),
                widened.forAttachment(1), "slots past the declared entries never write");
        assertEquals(org.soutalab.facet.core.shader.AttachmentBlendSpec.noWrite(),
                widened.forAttachment(2));
        assertTrue(widened.covering(2) == widened, "already covering: returned unchanged");
        assertTrue(widened.covering(3) == widened);
        assertThrows(IllegalArgumentException.class, () -> BlendStateSpec.opaque(0));
        assertThrows(IllegalArgumentException.class,
                () -> new BlendStateSpec(List.of()), "a spec covers at least one attachment");
    }
}
