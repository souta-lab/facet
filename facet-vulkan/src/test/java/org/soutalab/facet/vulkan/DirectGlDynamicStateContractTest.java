package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkRect2D;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.ExtendedFixedState;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.state.RenderStateKey;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The direct-GL dynamic-state seats, executed directly where they are pure
 * (scissor conversion, blit flip, clamps, the recording ledger).
 * Structural seat (per AGENTS.md): the writer/layout wiring pins stay
 * source-shape assertions because those seats record into a device command
 * buffer and cannot execute headless.
 */
class DirectGlDynamicStateContractTest {

    @Test
    void scissorRespectsEnableAndExplicitEmptyBoxes() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRect2D rect = VkRect2D.calloc(stack);
            assertScissor(rect, state(true, false, -2, 7, 40, 30), 0, 7, 38, 30);
            assertScissor(rect, state(false, false, -2, 7, 40, 30), 0, 0, 80, 60);
            assertScissor(rect, state(true, false, 0, 0, -1, -1), 0, 0, 80, 60);
            assertScissor(rect, state(true, false, 2, 7, 40, 0), 2, 7, 40, 0);
            assertScissor(rect, state(true, false, 2, 7, Integer.MAX_VALUE, 90), 2, 7, 78, 53);
        }
    }

    @Test
    void polygonOffsetFillAppliesOnlyToFilledPolygons() {
        var enabled = state(false, true, 0, 0, -1, -1);
        var disabled = state(false, false, 0, 0, -1, -1);
        var fill = RenderStateKey.builder().polygonMode(RenderStateKey.POLYGON_FILL).build();
        var line = RenderStateKey.builder().polygonMode(RenderStateKey.POLYGON_LINE).build();
        assertNotEquals(enabled.hash(), disabled.hash(), "even zero bias values need distinct enable states");
        assertTrue(VulkanDirectGlSink.useFillDepthBias(enabled, fill, PrimitiveTopology.TRIANGLES));
        assertFalse(VulkanDirectGlSink.useFillDepthBias(disabled, fill, PrimitiveTopology.TRIANGLES));
        assertFalse(VulkanDirectGlSink.useFillDepthBias(enabled, line, PrimitiveTopology.TRIANGLES));
        assertFalse(VulkanDirectGlSink.useFillDepthBias(enabled, fill, PrimitiveTopology.LINES));
    }

    @Test
    void bothSettleOutcomesPassTheDrawSnapshotToTheSharedDynamicStateWriter() throws IOException {
        String source = sinkSource();
        String heldEntry = source.substring(source.indexOf("private static final class HeldMainDrawEntry"),
                source.indexOf("private void emitHeldMainDraw("));
        assertTrue(source.contains("ExtendedFixedState drawState = this.extendedState;"));
        assertTrue(source.contains("pipelineFor(state, drawState,"));
        assertTrue(source.contains("acquireHeldMainDrawEntry(pipeline, uniforms, programSet,"));
        assertEquals(2, heldEntry.lines().filter(line -> line.trim().equals("settle(true);")
                || line.trim().equals("settle(false);")).count());
        assertTrue(heldEntry.contains("this.vertices, this.indices, this.draw, this.drawState);"));
        assertTrue(source.contains("applyDynamicState(cmd, stack, main, drawState, layout, true);"));
        assertTrue(source.contains("applyDynamicState(cmd, stack, targets, drawState, drawLayout, mainTarget);"));
        String dynamic = source.substring(source.indexOf("private void applyDynamicState("),
                source.indexOf("// -- pipeline cache"));
        assertFalse(dynamic.contains("extendedState"));
    }

    /**
     * The borrowed-target scissor (P21, contract test 4): the guest's GL-order box
     * converts to display rows - offset mirrored, extent unchanged - while the
     * unflipped form and the disabled full-frame box stay exactly as before.
     */
    @Test
    void scissorFlipsOnlyOnTheBorrowedTarget() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRect2D rect = VkRect2D.calloc(stack);
            // GL box (2, 7) 40x30 in an 80x60 frame: display rows start at 60 - (7 + 30) = 23.
            VulkanDirectGlSink.writeDrawScissor(rect, state(true, false, 2, 7, 40, 30), 80, 60, true);
            assertEquals(2, rect.offset().x());
            assertEquals(23, rect.offset().y());
            assertEquals(40, rect.extent().width());
            assertEquals(30, rect.extent().height());
            // The full-frame box is its own flip.
            VulkanDirectGlSink.writeDrawScissor(rect, state(false, false, 0, 0, -1, -1), 80, 60, true);
            assertEquals(0, rect.offset().y());
            assertEquals(60, rect.extent().height());
        }
    }

    /**
     * The one-sided-borrow blit conversion (P21, contract test 4): only the borrowed
     * side's Y endpoints mirror; the owned side's rows already agree with its image,
     * and X, aspect and filter pass through untouched.
     */
    @Test
    void blitRegionFlipsOnlyTheBorrowedSide() {
        var region = new org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlitRegion(
                10, 100, 50, 300, 20, 200, 60, 400, 1, false);
        var srcBorrowed = VulkanDirectGlSink.facet$flipBlitRegionY(region, true, false, 1080, 720);
        assertEquals(780, srcBorrowed.srcY0());
        assertEquals(980, srcBorrowed.srcY1());
        assertEquals(200, srcBorrowed.dstY0());
        assertEquals(400, srcBorrowed.dstY1());
        assertEquals(10, srcBorrowed.srcX0());
        assertEquals(1, srcBorrowed.aspectMask());
        var dstBorrowed = VulkanDirectGlSink.facet$flipBlitRegionY(region, false, true, 1080, 720);
        assertEquals(100, dstBorrowed.srcY0());
        assertEquals(320, dstBorrowed.dstY0());
        assertEquals(520, dstBorrowed.dstY1());
        var neither = VulkanDirectGlSink.facet$flipBlitRegionY(region, false, false, 1080, 720);
        assertEquals(region, neither);
    }

    @Test
    void directGlUsesDynamicClampedLineWidth() throws IOException {
        String source = sinkSource();
        assertFalse(source.contains(".lineWidth(1.0f)"),
                "the static unit line width pin is gone - the width is dynamic state now");
        assertTrue(source.contains("VK_DYNAMIC_STATE_LINE_WIDTH"));
        assertTrue(source.contains("vkCmdSetLineWidth("));
        assertTrue(source.contains("GlDeviceLimits.clampLineWidth(state.lineWidth())"),
                "the dynamic writer issues the snapshot's width through the device clamp");
    }

    @Test
    void lineWidthClampAlwaysYieldsUnitWidthWhileWideLinesAreDisabled() {
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(4.0f, 1.0f, 8.0f, false));
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(0.5f, 1.0f, 8.0f, false));
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(Float.NaN, 1.0f, 8.0f, false));
    }

    @Test
    void lineWidthClampKeepsRequestsInsideTheEffectiveRange() {
        assertEquals(4.0f, GlDeviceLimits.clampLineWidth(4.0f, 1.0f, 8.0f, true),
                "an in-range request passes through unchanged");
        assertEquals(2.0f, GlDeviceLimits.clampLineWidth(1.5f, 2.0f, 8.0f, true),
                "below the device minimum clamps up to it");
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(0.7f, 0.5f, 8.0f, true),
                "the effective floor is max(1.0, deviceMin): a sub-unit request clamps to 1.0");
        assertEquals(8.0f, GlDeviceLimits.clampLineWidth(16.0f, 1.0f, 8.0f, true),
                "above the device maximum clamps down to it");
    }

    @Test
    void lineWidthClampFallsBackToUnitWidthForUnissuableRequests() {
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(0.0f, 1.0f, 8.0f, true));
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(-3.0f, 1.0f, 8.0f, true));
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(Float.NaN, 1.0f, 8.0f, true));
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(Float.POSITIVE_INFINITY, 1.0f, 8.0f, true));
        assertEquals(1.0f, GlDeviceLimits.clampLineWidth(Float.NEGATIVE_INFINITY, 1.0f, 8.0f, true));
    }

    @Test
    void lineWidthClampReadsThePublishedSnapshot() {
        try {
            GlDeviceLimits.publish(8192, 1000, 2000, 24, 48, 1.0f, 1.0f, 1.0f, 2.0f, 8.0f, true);
            assertTrue(GlDeviceLimits.wideLinesEnabled());
            assertEquals(2.0f, GlDeviceLimits.lineWidthMin());
            assertEquals(8.0f, GlDeviceLimits.lineWidthMax());
            assertEquals(8.0f, GlDeviceLimits.clampLineWidth(16.0f));
            assertEquals(4.0f, GlDeviceLimits.clampLineWidth(4.0f));
            GlDeviceLimits.publish(8192, 1000, 2000, 24, 48, 1.0f, 1.0f, 1.0f, 2.0f, 8.0f, false);
            assertFalse(GlDeviceLimits.wideLinesEnabled());
            assertEquals(1.0f, GlDeviceLimits.lineWidthMin());
            assertEquals(1.0f, GlDeviceLimits.lineWidthMax());
            assertEquals(1.0f, GlDeviceLimits.clampLineWidth(16.0f));
        } finally {
            GlDeviceLimits.unpublish();
        }
    }


    /**
     * V-1: the dynamic-state ledger suppresses only exact repeats. A first recording,
     * any changed component, an explicit invalidation (rendering-bracket reopen) and a
     * new command buffer each force a fresh recording, group by group.
     */
    @Test
    void dynamicStateLedgerSuppressesOnlyExactRepeats() {
        var ledger = new VulkanDirectGlSink.DynamicStateLedger();
        ledger.bindCommandBuffer(0x1000L);
        assertTrue(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 1f));
        assertFalse(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 1f));
        assertTrue(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 0.5f), "a depth-range change re-records");
        assertTrue(ledger.markScissor(0, 0, 80, 60));
        assertFalse(ledger.markScissor(0, 0, 80, 60));
        assertTrue(ledger.markScissor(0, 0, 40, 60));
        assertTrue(ledger.markBlendConstants(0f, 0f, 0f, 0f));
        assertFalse(ledger.markBlendConstants(0f, 0f, 0f, 0f));
        assertTrue(ledger.markBlendConstants(1f, 0f, 0f, 0f));
        assertTrue(ledger.markLineWidth(1f));
        assertFalse(ledger.markLineWidth(1f));
        assertTrue(ledger.markLineWidth(2f));
        assertTrue(ledger.markFrontFace(1));
        assertFalse(ledger.markFrontFace(1));
        assertTrue(ledger.markFrontFace(2));
        assertTrue(ledger.markFragCoordPush(7L, 1f, 0f));
        assertFalse(ledger.markFragCoordPush(7L, 1f, 0f));
        assertTrue(ledger.markFragCoordPush(9L, 1f, 0f), "a push lands per layout, not per value alone");
        ledger.invalidate();
        assertTrue(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 0.5f), "a bracket reopen re-records");
        ledger.bindCommandBuffer(0x1000L);
        assertFalse(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 0.5f), "the same buffer keeps its ledger");
        ledger.bindCommandBuffer(0x2000L);
        assertTrue(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 0.5f), "a new recording starts undefined");
    }

    @Test
    void dynamicStateLedgerComparesFloatsByBits() {
        var ledger = new VulkanDirectGlSink.DynamicStateLedger();
        assertTrue(ledger.markLineWidth(0.0f));
        assertTrue(ledger.markLineWidth(-0.0f), "signed zero is a different recorded bit pattern");
        assertTrue(ledger.markBlendConstants(Float.NaN, 0f, 0f, 0f));
        assertFalse(ledger.markBlendConstants(Float.NaN, 0f, 0f, 0f),
                "floatToIntBits canonicalises NaN, so a repeated NaN dedups");
    }

    @Test
    void dynamicStateWriterConsultsTheLedgerForAllSixGroups() throws IOException {
        String source = sinkSource();
        String dynamic = source.substring(source.indexOf("private void applyDynamicState("),
                source.indexOf("// -- pipeline cache"));
        for (String mark : new String[]{"markViewport", "markScissor", "markBlendConstants",
                "markLineWidth", "markFrontFace", "markFragCoordPush"}) {
            assertTrue(dynamic.contains("ledger." + mark + "("), mark);
        }
        assertTrue(source.contains("this.dynamicStateLedger.invalidate();"),
                "bracket reopens invalidate the ledger");
    }

    private static ExtendedFixedState state(boolean scissor, boolean bias, int x, int y, int width, int height) {
        return ExtendedFixedState.of(1, 0, 1, 0, 0, 0, 0, 0, 0, 0,
                1, 3, 7, 0, -1, -1, 0, 0, 0, 7, 0, -1, -1, 0, 0, 0, true, bias, 0, 0,
                0, 0, 80, 60, scissor, x, y, width, height, 3.0f, 0.0f, 1.0f, 1.0f);
    }

    /**
     * The point-size clamp (R-239 A-6): the value pushed is the tracked value inside the
     * device's effective range; an unusable tracked value falls back to 1.0 before the clamp,
     * because the tracker deliberately keeps the raw GL value for the queries.
     */
    @Test
    void pointSizePushClampsToTheEffectiveRange() {
        assertEquals(3.0f, VulkanDirectGlSink.clampPointSize(3.0f, 1.0f, 255.875f));
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(0.5f, 1.0f, 255.875f));
        assertEquals(255.875f, VulkanDirectGlSink.clampPointSize(300.0f, 1.0f, 255.875f));
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(0.0f, 1.0f, 255.875f));
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(-2.0f, 1.0f, 255.875f));
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(Float.NaN, 1.0f, 255.875f));
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(Float.POSITIVE_INFINITY, 1.0f, 255.875f));
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(7.0f, 1.0f, 1.0f),
                "a device without largePoints collapses the range to the one size it rasterizes");
    }

    /**
     * Both direct layouts declare the point-size push range and both draw seats push it:
     * the immediate draw and the held draw the capture settle replays, which must reproduce
     * the draw-time size from the held state.
     */
    @Test
    void bothLayoutsDeclareThePointSizeRangeAndBothDrawSeatsPushIt() throws IOException {
        String source = sinkSource();
        assertEquals(2, source.lines().filter(line -> line.contains(".pPushConstantRanges(pointSizePushRange(stack))")).count(),
                "the shared layout and the per-program block layout declare the same range");
        assertEquals(2, source.lines().filter(line -> line.contains("pushPointSize(cmd, stack,")).count(),
                "the immediate draw and the held draw both push the size");
        assertTrue(source.contains("pushPointSize(cmd, stack, drawLayout, drawState);"));
        assertTrue(source.contains("pushPointSize(cmd, stack, layout, drawState);"));
    }

    /**
     * The two push ranges the direct layouts declare are adjacent, never overlapping
     * (VUID-vkCmdPushConstants-offset-01796): a push's stageFlags must include every
     * stage of every range its bytes overlap, so a vertex range at offset 0 would sit
     * inside the fragment flip pair's [0, 8) and every point-size push would violate it -
     * and the fragment push would violate the vertex range in return. The point size
     * owns [8, 12): the layout ranges, the push seat's offset and the translator's block
     * declaration (pinned in ModGlslTranslatorTest) all agree on the 8.
     */
    @Test
    void thePointSizeRangeSitsBehindTheFlipPairAndThePushUsesItsOwnOffset() throws IOException {
        String source = sinkSource();
        assertTrue(source.contains(
                        "ranges.get(0).stageFlags(VK10.VK_SHADER_STAGE_FRAGMENT_BIT).offset(0).size(8);"),
                "the fragment flip pair keeps offset 0 and its 8 bytes");
        assertTrue(source.contains(
                        "ranges.get(1).stageFlags(VK10.VK_SHADER_STAGE_VERTEX_BIT).offset(8).size(4);"),
                "the vertex point-size range sits directly behind the flip pair at offset 8");
        assertFalse(source.contains("VK_SHADER_STAGE_VERTEX_BIT).offset(0)"),
                "no vertex push range may overlap the fragment range at offset 0");
        assertTrue(source.contains(
                        "VK10.vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 8, push);"),
                "the point-size push writes at its own range's offset, 8");
        assertTrue(source.contains(
                        "VK10.vkCmdPushConstants(cmd, pipelineLayout, VK10.VK_SHADER_STAGE_FRAGMENT_BIT, 0,"),
                "the fragment flip push stays at offset 0, inside its own range alone");
    }

    /**
     * K-7: the ledger's safety at a same-address re-recording must not rest on the
     * bracket-reopen discipline alone. The frame owner's recording-begin seat - the
     * one place the unified buffer is reset and re-begun every frame - invalidates
     * the ledger explicitly, beside the push-cache invalidation that guards the
     * same address-keyed hazard, and the bridge forwards that call to the sink.
     */
    @Test
    void recordingBeginSeatInvalidatesTheLedgerExplicitly() throws IOException {
        String coordinator = mainSource("FrameCoordinator.java");
        int begin = coordinator.indexOf("vkBeginCommandBuffer(this.commandBuffer, begin)");
        int pushInvalidate = coordinator.indexOf("VulkanPushCache.SHARED.invalidate();", begin);
        int ledgerInvalidate = coordinator.indexOf(
                "DirectGlFrameBridge.invalidateConverterDynamicState();", begin);
        assertTrue(begin >= 0 && pushInvalidate > begin, "the frame begin seat is located");
        assertTrue(ledgerInvalidate > begin,
                "the recording-begin seat invalidates the converter ledger explicitly (K-7)");
        String bridge = mainSource("DirectGlFrameBridge.java");
        assertTrue(bridge.contains("public static void invalidateConverterDynamicState()"));
        assertTrue(bridge.contains("sink.invalidateDynamicStateLedger();"),
                "the bridge forwards the recording-begin invalidation to the sink's ledger");
        assertTrue(sinkSource().contains("void invalidateDynamicStateLedger() {"));
    }

    private static void assertScissor(VkRect2D rect, ExtendedFixedState state,
                                      int x, int y, int width, int height) {
        VulkanDirectGlSink.writeDrawScissor(rect, state, 80, 60);
        assertEquals(x, rect.offset().x());
        assertEquals(y, rect.offset().y());
        assertEquals(width, rect.extent().width());
        assertEquals(height, rect.extent().height());
    }

    private static String sinkSource() throws IOException {
        return mainSource("VulkanDirectGlSink.java");
    }

    private static String mainSource(String fileName) throws IOException {
        Path path = Path.of("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/" + fileName);
        return Files.readString(Files.exists(path) ? path : Path.of("..").resolve(path));
    }

    // ---- Execution strengthening (#451): flip composition and ledger group independence.

    @Test
    void blitRegionFlipsBothSidesWhenBothAreBorrowed() {
        var region = new org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlitRegion(
                10, 100, 50, 300, 20, 200, 60, 400, 1, true);
        var both = VulkanDirectGlSink.facet$flipBlitRegionY(region, true, true, 1080, 720);
        assertEquals(780, both.srcY0());
        assertEquals(980, both.srcY1());
        assertEquals(320, both.dstY0());
        assertEquals(520, both.dstY1());
        assertEquals(10, both.srcX0(), "X endpoints never mirror");
        assertEquals(50, both.srcX1());
        assertEquals(20, both.dstX0());
        assertEquals(60, both.dstX1());
        assertTrue(both.linearFilter(), "the filter choice passes through untouched");
        // Flipping twice restores the original region exactly.
        assertEquals(region, VulkanDirectGlSink.facet$flipBlitRegionY(both, true, true, 1080, 720));
    }

    @Test
    void flippedScissorClampsBeforeMirroring() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkRect2D rect = VkRect2D.calloc(stack);
            // GL box overhanging the top: clamped to rows 50..60, mirrored to 0..10.
            VulkanDirectGlSink.writeDrawScissor(rect, state(true, false, 0, 50, 80, 40), 80, 60, true);
            assertEquals(0, rect.offset().y());
            assertEquals(10, rect.extent().height());
            // An explicit empty box stays empty under the flip, at its mirrored row.
            VulkanDirectGlSink.writeDrawScissor(rect, state(true, false, 2, 7, 40, 0), 80, 60, true);
            assertEquals(53, rect.offset().y());
            assertEquals(0, rect.extent().height());
            assertEquals(40, rect.extent().width());
        }
    }

    @Test
    void ledgerGroupsInvalidateAndDedupIndependently() {
        var ledger = new VulkanDirectGlSink.DynamicStateLedger();
        ledger.bindCommandBuffer(0x1000L);
        assertTrue(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 1f));
        assertTrue(ledger.markScissor(0, 0, 80, 60));
        assertTrue(ledger.markBlendConstants(0f, 0f, 0f, 0f));
        assertTrue(ledger.markLineWidth(1f));
        assertTrue(ledger.markFrontFace(1));
        assertTrue(ledger.markFragCoordPush(7L, 1f, 0f));
        // Changing one group never forces another group to re-record.
        assertTrue(ledger.markLineWidth(2f));
        assertFalse(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 1f));
        assertFalse(ledger.markScissor(0, 0, 80, 60));
        assertFalse(ledger.markBlendConstants(0f, 0f, 0f, 0f));
        assertFalse(ledger.markFrontFace(1));
        assertFalse(ledger.markFragCoordPush(7L, 1f, 0f));
        // Invalidation re-arms every group, not just the last one recorded.
        ledger.invalidate();
        assertTrue(ledger.markViewport(0f, 0f, 80f, 60f, 0f, 1f));
        assertTrue(ledger.markScissor(0, 0, 80, 60));
        assertTrue(ledger.markBlendConstants(0f, 0f, 0f, 0f));
        assertTrue(ledger.markLineWidth(2f));
        assertTrue(ledger.markFrontFace(1));
        assertTrue(ledger.markFragCoordPush(7L, 1f, 0f));
    }

    @Test
    void ledgerFragCoordPushDistinguishesScaleAndBias() {
        var ledger = new VulkanDirectGlSink.DynamicStateLedger();
        assertTrue(ledger.markFragCoordPush(7L, 1f, 0f));
        assertTrue(ledger.markFragCoordPush(7L, -1f, 0f), "a scale change re-records");
        assertTrue(ledger.markFragCoordPush(7L, -1f, 60f), "a bias change re-records");
        assertFalse(ledger.markFragCoordPush(7L, -1f, 60f));
    }

    @Test
    void fillDepthBiasCoversEveryTriangleTopologyOnly() {
        var enabled = state(false, true, 0, 0, -1, -1);
        var fill = RenderStateKey.builder().polygonMode(RenderStateKey.POLYGON_FILL).build();
        for (PrimitiveTopology topology : PrimitiveTopology.values()) {
            boolean triangleFamily = switch (topology) {
                case TRIANGLES, TRIANGLE_STRIP, TRIANGLE_FAN,
                        TRIANGLES_ADJACENCY, TRIANGLE_STRIP_ADJACENCY -> true;
                default -> false;
            };
            assertEquals(triangleFamily,
                    VulkanDirectGlSink.useFillDepthBias(enabled, fill, topology),
                    "topology=" + topology);
        }
    }
}
