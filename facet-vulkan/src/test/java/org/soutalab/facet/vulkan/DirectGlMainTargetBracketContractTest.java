package org.soutalab.facet.vulkan;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDevice;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.PrimitiveTopology;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;
import org.soutalab.facet.core.state.RenderStateKey;
import org.soutalab.facet.glcompat.backend.DirectGlRefusalCensus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The main-target bracket contract of the production sink {@link VulkanDirectGlSink}, in its
 * coalesced shape (bundle K, R-229): consecutive main entrances - a draw in {@code submitDraw},
 * a clear in {@code recordFramebufferClear}, a held emit at the Lane 2 capture's settle - join
 * the one main rendering instance the sink holds open for the frame's published recording,
 * instead of paying a begin/end pair per entrance. Every other-kind entrance (a side draw, a
 * side clear, a blit, a compute dispatch) closes the held instance before it records, and the
 * side bracket stays paired exactly as it was.
 *
 * <p>Why the bracket exists at all: the frame bridge publishes a recording buffer, not an open
 * instance - the stage machinery opens and closes its own instances around its own recording
 * and never re-enters the converter while one is open (the converter's only entrance is the
 * runtime's interception of game GL calls, which arrive in game phases). The main path once
 * recorded {@code vkCmdDrawIndexed} with no begin/end pair at all, on a doc-only premise that
 * the owner's main rendering was active; the acceptance leg measured the result as
 * VUID-vkCmdDrawIndexed-renderpass with every probe family at zero. The frame-gate contract
 * test could not see it, because it only ever asserts the gate.
 *
 * <p>The close guarantee of the coalesced shape, as pinned here: the held state is keyed by
 * the recording's identity - the bridge's command buffer and the published targets object,
 * which the coordinator builds fresh at every frame-head publication - so state from an
 * earlier frame can never be joined; it is forgotten without recording, or closed first when
 * the same buffer is named with a different target. What this contract does not prove: the
 * frame-end tail (a frame whose last converter entrance is a main one ends with the instance
 * still open - no frame-end signal reaches the sink, and the pre-coalescing resume tails left
 * it open in side-final and blit-final frames the same way) and that a real device rasterises
 * inside the bracket. Both are the acceptance leg's evidence, not a unit test's; the fix
 * record (BUNDLE-K-RECORDING-SHAPE-FIX-2026-12-01) carries the analysis.
 *
 * <p>What this proves, in two halves. The wiring half is a source contract (the idiom of
 * {@link BoundTargetRoutedClearTest}): the join sits past every refusal and ahead of the
 * recorded commands, no per-entrance end remains on the main paths, the other-kind entrances
 * close first, and the one opener stands on the resume construction. The behavioural half
 * drives the real sink against the address-only dummy buffer of
 * {@link DirectGlFrameGateContractTest}: a refused main draw and a dead-buffer held emit must
 * produce their refusal/drop without any native call - if the bracket ever moved ahead of
 * those exits, the begin's barrier would be the first native call and this test would fault
 * instead of passing. Issue #451 conversion: refusal censuses for the
 * unbound, side-target and repeated entrances are executed below; the
 * remaining pins are structural - bracket join/close ordering inside
 * device-bound recording is code shape, per AGENTS.md. Counting begins and ends behaviourally is not possible on that dummy
 * (any native call faults), so the coalesced counts are pinned by the source half alone.
 */
class DirectGlMainTargetBracketContractTest {

    private static final String SINK_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDirectGlSink.java";

    private static final String COORDINATOR_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";

    @BeforeEach
    void unbindBefore() {
        DirectGlFrameBridge.unbindFrame();
    }

    @AfterEach
    void unbindAfter() {
        DirectGlFrameBridge.unbindFrame();
    }

    // -- source contract ------------------------------------------------------

    @Test
    void submitDrawJoinsTheCoalescedBracketAndClosesItForTheSidePath() throws IOException {
        String body = methodBody(sinkSource(), "void submitDraw(", "private ResolvedSampler[] resolveSamplers");
        int join = body.indexOf("ensureMainRendering(cmd, stack, main)");
        assertTrue(join >= 0, "the main branch joins the coalesced bracket");
        // Every refusal inside the method precedes the join: the bracket wraps only a
        // recording that has already passed the gate, the target check and the pipeline.
        assertTrue(body.lastIndexOf("refuseDraw(") < join,
                "no refusal may sit inside or after the bracket");
        int bindPipeline = body.indexOf("VK10.vkCmdBindPipeline");
        int drawIndexed = body.indexOf("VK10.vkCmdDrawIndexed(cmd");
        int draw = body.indexOf("VK10.vkCmdDraw(cmd");
        assertTrue(join < bindPipeline && bindPipeline < drawIndexed && bindPipeline < draw,
                "the join precedes the recorded draw");
        // No per-entrance end remains anywhere in the draw seats (this body or the held
        // emit's): the held instance is closed by the next other-kind entrance, not here.
        assertTrue(!body.contains("VulkanDynamicRendering.endRendering(cmd)"),
                "neither the draw nor the held emit ends the coalesced instance per entrance");
        // The side path closes the held instance first, then runs its own paired bracket.
        int close = body.indexOf("closeOpenMainRendering(cmd)");
        int sideBegin = body.indexOf("beginSideRendering(cmd, stack, fbo, targets)");
        assertTrue(close >= 0 && close < sideBegin,
                "a side draw closes the held main instance before its own bracket opens");
        assertTrue(body.contains("finishSideRendering(cmd, stack, fbo)"),
                "the side bracket stays paired, in its no-resume form");
    }

    @Test
    void framebufferClearJoinsTheCoalescedBracketAndClosesItForTheSidePath() throws IOException {
        String body = methodBody(sinkSource(), "private void recordFramebufferClear(",
                "private static int vkAspects");
        int join = body.indexOf("ensureMainRendering(cmd, stack, main)");
        int clear = body.indexOf("VK10.vkCmdClearAttachments");
        assertTrue(join >= 0 && join < clear,
                "a main-target clear is recorded inside the coalesced bracket it joins");
        assertTrue(!body.contains("VulkanDynamicRendering.endRendering(cmd)"),
                "a main clear does not end the instance it joined");
        int close = body.indexOf("closeOpenMainRendering(cmd)");
        int sideBegin = body.indexOf("beginSideRendering(cmd, stack, fbo, targets)");
        assertTrue(close >= 0 && close < sideBegin,
                "a side clear closes the held main instance before its own bracket opens");
        assertTrue(body.contains("finishSideRendering(cmd, stack, fbo)"),
                "the side bracket stays paired, in its no-resume form");
    }

    @Test
    void theEnsureIsTheOnlyOpenerAndStandsOnTheResumeConstruction() throws IOException {
        String source = sinkSource();
        String ensure = methodBody(source, "private void ensureMainRendering(", "\n    }");
        assertTrue(ensure.contains("this.openMainCmd == cmd && this.openMainTarget == main"),
                "the join is keyed by the recording's buffer and published targets");
        assertTrue(ensure.contains("beginMainRendering(cmd, stack, main)"),
                "a miss opens through the one opener");
        String opener = methodBody(source, "private void beginMainRendering(", "\n    }");
        assertTrue(opener.contains("resumeMain(cmd, stack, main)"),
                "the opener reuses the resume's barrier-plus-LOAD construction");
        int opens = source.split("beginMainRendering\\(cmd, stack, main\\)", -1).length - 1;
        assertEquals(1, opens,
                "the opener is called from the ensure alone - no entrance opens directly");
        int resumes = source.split("resumeMain\\(cmd, stack, main\\)", -1).length - 1;
        assertEquals(1, resumes,
                "the resume construction runs from the opener alone - no eager resume remains"
                        + " at the side bracket's end or after a blit");
        int joins = source.split("ensureMainRendering\\(cmd, stack, main\\)", -1).length - 1;
        // The three seats are the Lane 2 capture's held-draw emit (Sol ruling,
        // SOL-LANE2WINDOWS-RULING-2026-11-29), the draw and the clear: a main-target
        // recording held during the capture is emitted at the settle through the same
        // bracket, so the count names the draw, the clear and the held emit - nothing else.
        assertEquals(3, joins,
                "exactly the draw, the clear and the capture's held emit join the main bracket");
    }

    @Test
    void otherKindEntrancesCloseTheHeldInstanceBeforeRecording() throws IOException {
        String source = sinkSource();
        String dispatch = methodBody(source, "public void dispatchCompute(", "private void ensureMainRendering(");
        int dispatchClose = dispatch.indexOf("closeOpenMainRendering(cmd)");
        int dispatchRecord = dispatch.indexOf("VK10.vkCmdDispatch");
        assertTrue(dispatchClose >= 0 && dispatchClose < dispatchRecord,
                "a compute dispatch closes the held instance before it records");
        String blit = methodBody(source, "private void recordFramebufferBlit(", "private static FboRec mainFramebuffer");
        int blitClose = blit.indexOf("closeOpenMainRendering(cmd)");
        int blitRecord = blit.indexOf("recordBlitTransfer(cmd, stack,");
        assertTrue(blitClose >= 0 && blitClose < blitRecord,
                "a blit closes the held instance before its transfers record");
        assertTrue(!blit.contains("resumeMain("),
                "a blit does not resume the main instance afterwards");
        String finish = methodBody(source, "private void finishSideRendering(", "private static void transition(");
        assertTrue(!finish.contains("resumeMain("),
                "finishing a side recording does not resume the main instance");
        assertTrue(!source.contains("suspendMain"),
                "the unconditional suspend of the per-entrance shape is gone");
    }

    @Test
    void theHeldBracketIsForgottenOrClosedOnAKeyMismatchNeverJoined() throws IOException {
        String source = sinkSource();
        String close = methodBody(source, "private void closeOpenMainRendering(", "\n    }");
        assertTrue(close.contains("if (this.openMainCmd == cmd && this.openMainTarget != null)"),
                "an end is recorded only into the buffer the instance was opened on");
        assertTrue(close.contains("VulkanDynamicRendering.endRendering(cmd)"),
                "the matching close records the end");
        assertTrue(close.contains("this.openMainCmd = null") && close.contains("this.openMainTarget = null"),
                "the held state is forgotten either way, so a later frame never joins it");
        String ensure = methodBody(source, "private void ensureMainRendering(", "\n    }");
        assertTrue(ensure.indexOf("closeOpenMainRendering(cmd)") < ensure.indexOf("beginMainRendering(cmd, stack, main)"),
                "a key mismatch is settled before the new instance opens");
    }

    @Test
    void thePublishedMainImagesCarryTheRenderLayoutsUnconditionally() throws IOException {
        String source = Files.readString(findRepoFile(COORDINATOR_SOURCE));
        int start = source.indexOf("// Lane 3 frame publication");
        assertTrue(start >= 0, "the frame publication seat is present");
        int end = source.indexOf("VulkanGlTexture.beginLayoutRecording", start);
        assertTrue(end > start, "the publication block ends before layout recording begins");
        String seat = source.substring(start, end);
        assertTrue(seat.contains("mainFramePublicationCache.getOrCreate("),
                "the publication seat delegates pair construction to MainFramePublicationCache");
        assertTrue(seat.contains("frameTarget.colorImage()") && seat.contains("frameTarget.depthImage()"),
                "the publication seat passes the owner's colour and depth images");
        int cacheStart = source.indexOf("static final class MainFramePublicationCache");
        assertTrue(cacheStart > end, "MainFramePublicationCache is defined in FrameCoordinator");
        String cache = source.substring(cacheStart);
        assertTrue(cache.contains("colorImage, GllessFrameTarget.COLOR_RENDER_LAYOUT"),
                "the published colour layout is the owner's main render layout");
        assertTrue(cache.contains("depthImage, GllessFrameTarget.DEPTH_RENDER_LAYOUT"),
                "the published depth layout is the owner's render layout");
        // The defect this pins: the seat once read the frame-head tracked snapshot and
        // substituted VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL whenever it differed,
        // declaring at every resume a layout the main colour image never has - the owner
        // holds it in COLOR_RENDER_LAYOUT at all times (GENERAL when this was written;
        // the attachment-optimal layout since the colour-layout conversion - either way
        // the constant, never a value synthesised at this seat). The confirmation leg measured that as
        // VUID-vkCmdBeginRendering-pRenderingInfo-09592, and the probe families recorded
        // under the invalid begin never landed in the image. The published pair therefore
        // derives from the owner's render layouts, never from the tracked snapshot.
        assertTrue(!seat.contains("colorImageLayout()") && !seat.contains(".depthLayout()")
                        && !cache.contains("colorImageLayout()") && !cache.contains(".depthLayout()"),
                "the published pair does not derive from the tracked snapshot");
        assertTrue(!seat.contains("VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL")
                        && !cache.contains("VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL"),
                "no substitution toward an attachment-optimal layout at the publication seat");
    }

    // -- behavioural half -------------------------------------------------------

    @Test
    void aRefusedMainTargetDrawNeverReachesTheBracket() throws Exception {
        VulkanContext context = newContext();
        var sink = new VulkanDirectGlSink(context, null, null);
        context.setDirectGlFrameSlot(0);
        DirectGlFrameBridge.bindFrame(dummyCommandBuffer(), mainTargets());

        long incompatibleBefore = DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);
        sink.submitDraw(mainTargetDraw(), new VertexBindingSpan(3, 0, 16, 3), null, DrawCommand.draw(3, 0));

        // The refusal returned before the bracket: had the join been recorded first, its
        // barrier would have been a native call on the address-only buffer and this test
        // would have faulted instead of reaching the assertion.
        assertEquals(incompatibleBefore + 1,
                DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE));
    }

    @Test
    void aDeadHeldBufferDropsBeforeTheBracket() throws Exception {
        VulkanContext context = newContext();
        var sink = new VulkanDirectGlSink(context, null, null);
        context.setDirectGlFrameSlot(0);
        DirectGlFrameBridge.bindFrame(dummyCommandBuffer(), mainTargets());

        long dropsBefore = DirectGlRefusalCensus.heldDeadBufferDrops();
        emitHeldMainDraw(sink, deadBufferRec());
        // The drop returned before the bracket: a live emit would have joined it, and the
        // join's barrier is a native call on the address-only buffer.
        assertEquals(dropsBefore + 1, DirectGlRefusalCensus.heldDeadBufferDrops());
    }

    @Test
    void clearEntrancesReturnBeforeTheBracketWhenNothingIsBound() throws Exception {
        VulkanContext context = newContext();
        var sink = new VulkanDirectGlSink(context, null, null);
        var spec = new DirectGlVulkanSink.ClearSpec(DirectGlVulkanSink.COLOR_ASPECT,
                0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0, false, 0, 0, 0, 0);

        // Unpublished: the clear drops at the head, before any target resolution or join.
        sink.framebufferOps().clearFramebuffer(0L, spec);
        // Published, but the named framebuffer does not exist: its targets resolve to null
        // and the clear returns the same way.
        DirectGlFrameBridge.bindFrame(dummyCommandBuffer(), mainTargets());
        sink.framebufferOps().clearFramebuffer(999L, spec);
    }


    @Test
    void anUnboundDrawRefusesAsNoFrameBeforeTheBracket() throws Exception {
        VulkanContext context = newContext();
        var sink = new VulkanDirectGlSink(context, null, null);
        long before = DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.NO_FRAME);
        sink.submitDraw(mainTargetDraw(), new VertexBindingSpan(3, 0, 16, 3), null, DrawCommand.draw(3, 0));
        assertEquals(before + 1, DirectGlRefusalCensus.count(DirectGlRefusalCensus.Reason.NO_FRAME),
                "no published frame: the draw refuses as NO_FRAME, bracket untouched");
    }

    @Test
    void aSideTargetDrawWithNoFramebufferRefusesBeforeClosingAnything() throws Exception {
        VulkanContext context = newContext();
        var sink = new VulkanDirectGlSink(context, null, null);
        context.setDirectGlFrameSlot(0);
        DirectGlFrameBridge.bindFrame(dummyCommandBuffer(), mainTargets());
        long before = DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);
        var sideDraw = new DirectGlDrawState(RenderStateKey.DEFAULT, 5,
                PrimitiveTopology.TRIANGLES, 4242);
        sink.submitDraw(sideDraw, new VertexBindingSpan(3, 0, 16, 3), null, DrawCommand.draw(3, 0));
        assertEquals(before + 1, DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "an unknown side framebuffer refuses ahead of any bracket close");
    }

    @Test
    void repeatedRefusedEntrancesEachCountAndNeverJoin() throws Exception {
        VulkanContext context = newContext();
        var sink = new VulkanDirectGlSink(context, null, null);
        context.setDirectGlFrameSlot(0);
        DirectGlFrameBridge.bindFrame(dummyCommandBuffer(), mainTargets());
        long before = DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE);
        for (int i = 0; i < 3; i++) {
            sink.submitDraw(mainTargetDraw(), new VertexBindingSpan(3, 0, 16, 3), null,
                    DrawCommand.draw(3, 0));
        }
        assertEquals(before + 3, DirectGlRefusalCensus.count(
                DirectGlRefusalCensus.Reason.TARGET_INCOMPATIBLE),
                "every refused entrance counts once; none reaches the join");
        long dropsBefore = DirectGlRefusalCensus.heldDeadBufferDrops();
        emitHeldMainDraw(sink, deadBufferRec());
        emitHeldMainDraw(sink, deadBufferRec());
        assertEquals(dropsBefore + 2, DirectGlRefusalCensus.heldDeadBufferDrops(),
                "repeated dead held emits drop independently");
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

    private static VulkanContext newContext() throws Exception {
        var constructor = VulkanContext.class.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    private static VkCommandBuffer dummyCommandBuffer() throws Exception {
        // The idiom of DirectGlFrameGateContractTest: a device allocated without its
        // constructor, so the buffer's constructor only stores the reference and nothing on
        // the paths asserted here ever calls natively on it.
        VkDevice device = TestInstances.allocate(VkDevice.class);
        return new VkCommandBuffer(1L, device);
    }

    /** A held draw's vertex buffer whose host buffer was never created: handle zero, dead. */
    private static Object deadBufferRec() throws Exception {
        Object hostBuffer = TestInstances.allocate(
                Class.forName("org.soutalab.facet.vulkan.VulkanHostBuffer"));
        Object rec = TestInstances.allocate(
                Class.forName("org.soutalab.facet.vulkan.VulkanDirectGlSink$BufferRec"));
        Field buffer = rec.getClass().getDeclaredField("buffer");
        buffer.setAccessible(true);
        buffer.set(rec, hostBuffer);
        return rec;
    }

    /** Invokes the sink's held-emit seat with a dead vertex buffer and a non-indexed draw. */
    private static void emitHeldMainDraw(VulkanDirectGlSink sink, Object vertexBuffer) throws Exception {
        Field state = VulkanDirectGlSink.class.getDeclaredField("extendedState");
        state.setAccessible(true);
        Object drawState = state.get(sink);
        Method emit = null;
        for (Method candidate : VulkanDirectGlSink.class.getDeclaredMethods()) {
            if (candidate.getName().equals("emitHeldMainDraw")) {
                emit = candidate;
                break;
            }
        }
        assertTrue(emit != null, "the held-emit seat is present");
        emit.setAccessible(true);
        emit.invoke(sink, 0L, null, null, 0L, 0L, vertexBuffer, null,
                new VertexBindingSpan(3, 0, 16, 3), null, DrawCommand.draw(3, 0), drawState);
    }

    private static ActiveRenderTargets mainTargets() {
        return new ActiveRenderTargets(
                List.of(new ActiveRenderTargets.RenderTargetView(11L, 44,
                        ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                null, 4, 4);
    }

    private static DirectGlDrawState mainTargetDraw() {
        // Program handle 5 is registered nowhere: the draw refuses at the program check,
        // ahead of the bracket - the proof of placement.
        return new DirectGlDrawState(RenderStateKey.DEFAULT, 5, PrimitiveTopology.TRIANGLES, 0);
    }
}
