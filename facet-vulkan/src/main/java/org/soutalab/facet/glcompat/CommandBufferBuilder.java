package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.recording.AccumulatedDraw;
import org.soutalab.facet.glcompat.recording.CommandBuffer;
import org.soutalab.facet.glcompat.recording.CommandBufferProcessor;

import java.util.List;

/**
 * Builds final command buffers from raw command buffers and compiled VBO data.
 * Bridges the gap between VBO compilation (glsm types) and buffer processing (recording types).
 */
public final class CommandBufferBuilder {

    private CommandBufferBuilder() {}

    /**
     * Copies every raw command to the final buffer, emitting each accumulated draw range
     * immediately after the raw command it was recorded against. Draws recorded past the
     * last raw command are emitted at the end, in list order.
     */
    public static void buildFromRawBuffer(
            CommandBuffer rawBuffer,
            List<AccumulatedDraw> accumulatedDraws,
            CommandBuffer finalBuffer) {

        rawBuffer.resetRead();
        int rangeIndex = 0;
        for (int cmdIndex = 0; rawBuffer.hasRemaining(); cmdIndex++) {
            CommandBufferProcessor.copyCommand(rawBuffer, finalBuffer);
            rangeIndex = emitDrawsRecordedAt(accumulatedDraws, finalBuffer, rangeIndex, cmdIndex);
        }
        while (rangeIndex < accumulatedDraws.size()) {
            appendDrawRange(accumulatedDraws.get(rangeIndex), finalBuffer, rangeIndex);
            rangeIndex++;
        }
    }

    /** Emits the draws recorded against {@code cmdIndex}; returns the next unemitted index. */
    private static int emitDrawsRecordedAt(
            List<AccumulatedDraw> accumulatedDraws, CommandBuffer out, int rangeIndex, int cmdIndex) {
        while (rangeIndex < accumulatedDraws.size()
                && accumulatedDraws.get(rangeIndex).commandIndex == cmdIndex) {
            appendDrawRange(accumulatedDraws.get(rangeIndex), out, rangeIndex);
            rangeIndex++;
        }
        return rangeIndex;
    }

    /** Appends one draw range; draws carrying restore data go through the restore variant. */
    private static void appendDrawRange(AccumulatedDraw draw, CommandBuffer out, int vboIdx) {
        final AccumulatedDraw.RestoreData restore = draw.restoreData;
        if (restore == null) {
            out.writeDrawRange(vboIdx);
            return;
        }
        out.writeDrawRangeRestore(vboIdx, restore);
    }
}
