package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.ActiveRenderTargets.RenderTargetView;

/**
 * Contract for the converter's multiple-render-target routing on the sink side
 * (CONVERTER-GAPS-VERIFY-1 item 2). The routing helpers are pure, so they are pinned
 * directly: a routing names, per fragment output location, the attachment point the
 * output lands on; a discarded output is a null view at that location; a routing that
 * names a point the framebuffer does not supply is unsatisfied and the draw path
 * answers it with the counted TARGET_INCOMPATIBLE refusal - never a reroute to point 0.
 * <p>
 * Structural pin note (AGENTS.md): the two source-shape tests at the bottom pin
 * device-bound draw-gate/framebuffer-creation wiring that cannot execute without a
 * Vulkan device; every routing decision itself is executed directly above them.
 */
class DirectGlMrtSinkContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

    private static final int FORMAT_A = 44;  // VK_FORMAT_R8G8B8A8_UNORM
    private static final int FORMAT_B = 97;  // VK_FORMAT_R16G16B16A16_SFLOAT

    private static RenderTargetView view(long handle, int format) {
        return new RenderTargetView(handle, format,
                ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
    }

    private static RenderTargetView noView() {
        return new RenderTargetView(0L, 0,
                ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE);
    }

    @Test
    void identityRoutingLandsEveryOutputOnItsOwnPoint() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        RenderTargetView v1 = view(22L, FORMAT_B);
        RenderTargetView depth = view(33L, 130);
        ActiveRenderTargets points = new ActiveRenderTargets(List.of(v0, v1), depth, 64, 32);

        assertTrue(VulkanDirectGlSink.routingSatisfied(points, new int[] {0, 1}));
        ActiveRenderTargets routed = VulkanDirectGlSink.routedTargets(points, new int[] {0, 1});

        assertEquals(List.of(v0, v1), routed.colorAttachments());
        assertEquals(depth, routed.depthAttachment());
        assertEquals(64, routed.width());
        assertEquals(32, routed.height());
    }

    @Test
    void routingReordersAndDiscardsWithoutTouchingTheOtherOutputs() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        RenderTargetView v1 = view(22L, FORMAT_B);
        ActiveRenderTargets points = new ActiveRenderTargets(List.of(v0, v1), null, 64, 32);

        ActiveRenderTargets swapped = VulkanDirectGlSink.routedTargets(points, new int[] {1, 0});
        assertEquals(List.of(v1, v0), swapped.colorAttachments());

        ActiveRenderTargets discarded = VulkanDirectGlSink.routedTargets(points, new int[] {-1, 0});
        assertEquals(2, discarded.colorAttachments().size());
        assertEquals(0L, discarded.colorAttachments().get(0).imageViewHandle());
        assertEquals(0, discarded.colorAttachments().get(0).format());
        assertEquals(v0, discarded.colorAttachments().get(1));
    }

    @Test
    void routingNamingAnUnsuppliedPointIsUnsatisfied() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        RenderTargetView v1 = view(22L, FORMAT_B);
        ActiveRenderTargets two = new ActiveRenderTargets(List.of(v0, v1), null, 64, 32);
        ActiveRenderTargets sparse = new ActiveRenderTargets(List.of(v0, noView()), null, 64, 32);

        assertFalse(VulkanDirectGlSink.routingSatisfied(two, new int[] {2}),
                "a point past the framebuffer's list cannot be supplied");
        assertFalse(VulkanDirectGlSink.routingSatisfied(sparse, new int[] {1}),
                "a point whose image is missing cannot be supplied");
        assertFalse(VulkanDirectGlSink.routingSatisfied(two, new int[] {-2}),
                "only -1 is a discard; anything below is malformed");
        assertFalse(VulkanDirectGlSink.routingSatisfied(two, new int[9]),
                "more outputs than the eight lowered fragment outputs cannot be supplied");
        assertTrue(VulkanDirectGlSink.routingSatisfied(sparse, new int[] {0}),
                "the supplied point alone still routes");
    }

    @Test
    void singleAttachmentRoutingReproducesTheLegacyTargetsExactly() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        RenderTargetView depth = view(33L, 130);
        ActiveRenderTargets points = new ActiveRenderTargets(List.of(v0), depth, 64, 32);

        ActiveRenderTargets routed = VulkanDirectGlSink.routedTargets(points, new int[] {0});

        assertEquals(points.colorAttachments(), routed.colorAttachments());
        assertEquals(points.depthAttachment(), routed.depthAttachment());
        assertEquals(points.width(), routed.width());
        assertEquals(points.height(), routed.height());
    }

    @Test
    void routingSatisfactionMatchesThePointOracleExhaustively() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        ActiveRenderTargets sparse = new ActiveRenderTargets(List.of(v0, noView()), null, 8, 8);
        int[] points = {-2, -1, 0, 1, 2};
        for (int first : points) {
            for (int second : points) {
                boolean expected = (first == -1 || first == 0) && (second == -1 || second == 0);
                assertEquals(expected,
                        VulkanDirectGlSink.routingSatisfied(sparse, new int[] {first, second}),
                        "routing [" + first + ", " + second + "] over a sparse two-point target");
            }
        }
    }

    @Test
    void emptyDiscardOnlyAndDuplicateRoutingsRouteExactly() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        RenderTargetView depth = view(33L, 130);
        ActiveRenderTargets points = new ActiveRenderTargets(List.of(v0), depth, 64, 32);

        assertTrue(VulkanDirectGlSink.routingSatisfied(points, new int[0]));
        assertTrue(VulkanDirectGlSink.routedTargets(points, new int[0]).colorAttachments().isEmpty());

        ActiveRenderTargets discarded = VulkanDirectGlSink.routedTargets(points, new int[] {-1, -1});
        assertEquals(2, discarded.colorAttachments().size());
        for (RenderTargetView attachment : discarded.colorAttachments()) {
            assertEquals(0L, attachment.imageViewHandle());
            assertEquals(0, attachment.format());
        }
        assertEquals(depth, discarded.depthAttachment(), "discarding colour never drops depth");

        ActiveRenderTargets duplicated = VulkanDirectGlSink.routedTargets(points, new int[] {0, 0, 0});
        assertEquals(List.of(v0, v0, v0), duplicated.colorAttachments(),
                "one point may feed several outputs");
        assertEquals(List.of(v0), points.colorAttachments(), "routing never mutates the source points");
    }

    @Test
    void eightOutputsSatisfyAndTheNinthRefuses() {
        RenderTargetView v0 = view(11L, FORMAT_A);
        ActiveRenderTargets points = new ActiveRenderTargets(List.of(v0), null, 64, 32);
        assertTrue(VulkanDirectGlSink.routingSatisfied(points, new int[8]),
                "eight outputs is the lowered fragment-output ceiling");
        assertFalse(VulkanDirectGlSink.routingSatisfied(points, new int[9]));
    }

    // -- source shape -----------------------------------------------------------

    @Test
    void drawGateNoLongerRefusesMultiAttachmentTargetsWholesale() throws IOException {
        String source = sinkSource();
        assertFalse(source.contains("colorAttachments().size() > 1"),
                "the blanket multi-attachment refusal is gone");
        String submitDraw = methodBody(source, "public void submitDraw(",
                "private ResolvedSampler[] resolveSamplers(");
        assertTrue(submitDraw.contains("draw buffer names an attachment the framebuffer does not supply"),
                "an unsupplied routing is answered with the counted refusal");
        assertTrue(submitDraw.contains("main == null || program.fragmentOutputs > 1"),
                "the main target keeps its single-attachment refusal, byte for byte");
    }

    @Test
    void framebufferCreationConsumesEveryColourPoint() throws IOException {
        String source = sinkSource();
        String create = methodBody(source, "public long createFramebuffer(",
                "public void setDrawBuffers(");
        assertFalse(create.contains("colorTextureIds[0]"),
                "creation no longer collapses the colour list to point 0");
        assertTrue(create.contains("for (int point = 0; point < colorIds.length; point++)"),
                "creation walks the whole point list, one view per point");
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
