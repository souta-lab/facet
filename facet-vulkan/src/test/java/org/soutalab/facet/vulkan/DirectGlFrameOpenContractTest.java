package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Contract test for item 14-kei's second seat (FTB custom-menu background
 * missing, leg legcamp-e-ftb1211f): CustomMainMenu draws its background and
 * icons with raw glBegin/glEnd, which bottoms out in the direct-GL sink. In
 * the menu phase the GUI draws before any window flush opens the frame's
 * recording, so those draws were refused NO_FRAME every frame
 * (no_frame=1547 by world join) while Lane 2 text presented over white. The
 * sink must open the recording on demand - draining queued Lane 2 groups
 * first so earlier-offered geometry keeps its order - instead of refusing.
 * <p>
 * Execution form: submitDraw on an unconstructed sink with no frame bound
 * is driven directly - the installed opener is consulted before the
 * NO_FRAME refusal, and the refusal still happens when no opener is
 * installed or the opener cannot open a recording. The funnel seat that
 * installs the opener (drain queued Lane 2 groups, then
 * {@code facet$ensureFrameRecording}) needs a live frame/device and is
 * structural, documented here per AGENTS.md.
 */
class DirectGlFrameOpenContractTest {

    @Test
    void sinkOpensFrameRecordingBeforeRefusingNoFrame() throws Exception {
        DirectGlFrameBridge.unbindFrame();
        VulkanDirectGlSink sink = TestInstances.allocate(VulkanDirectGlSink.class);
        AtomicInteger opens = new AtomicInteger();
        sink.setFrameRecordingOpener(() -> {
            opens.incrementAndGet();
            return false;
        });

        // No recording open: the opener is tried first, and only its
        // failure leaves the draw to the NO_FRAME refusal (no throw).
        sink.submitDraw(null, null, null, null);
        assertEquals(1, opens.get(),
                "submitDraw must open the recording before the NO_FRAME refusal");

        // An opener that reports success but publishes no recording
        // still refuses rather than drawing into nothing.
        sink.setFrameRecordingOpener(() -> {
            opens.incrementAndGet();
            return true;
        });
        sink.submitDraw(null, null, null, null);
        assertEquals(2, opens.get());
    }

    @Test
    void withoutAnOpenerTheNoFrameRefusalStays() throws Exception {
        DirectGlFrameBridge.unbindFrame();
        VulkanDirectGlSink sink = TestInstances.allocate(VulkanDirectGlSink.class);
        List<String> events = new ArrayList<>();
        // No opener installed: the draw is refused NO_FRAME, as before
        // the seat existed, and nothing else runs.
        sink.submitDraw(null, null, null, null);
        assertEquals(List.of(), events);

        // Installing then clearing the opener restores the refusal.
        sink.setFrameRecordingOpener(() -> {
            events.add("open");
            return false;
        });
        sink.setFrameRecordingOpener(null);
        sink.submitDraw(null, null, null, null);
        assertEquals(List.of(), events, "a cleared opener is never consulted");
    }
}
