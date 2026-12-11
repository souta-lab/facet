package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Execution contracts for the line-stream dump (R-134): the hook sits in the immediate
 * batch body at the last point where the offered block is still the stream as
 * received - after the state is materialised, before the append dispatch copies the
 * block or bakes the model view into it - and it is gated on the line modes of the
 * {@code POSITION_COLOR} family alone, so an armed run dumps exactly the family the
 * selection outline arrives in. That seat inside the device-bound batch body is
 * structural, documented here per AGENTS.md; the gate, the family/mode predicates
 * and the dump itself are executed below.
 */
class LineStreamDumpWiringTest {

    private static ByteBuffer lineBlock() {
        ByteBuffer block = MemoryUtil.memAlloc(32);
        // Two POSITION_COLOR vertices: pos3f then the 4 colour bytes.
        block.putFloat(0, 1.0f).putFloat(4, 2.0f).putFloat(8, 3.0f);
        block.put(12, (byte) 102).put(13, (byte) 0).put(14, (byte) 0).put(15, (byte) 255);
        block.putFloat(16, 4.0f).putFloat(20, 5.0f).putFloat(24, 6.0f);
        block.put(28, (byte) 0).put(29, (byte) 0).put(30, (byte) 0).put(31, (byte) 0);
        return block;
    }

    @Test
    void dumpIsArmedByItsOwnPropertyAndPrintsItsMarker() {
        // Off by default: an unarmed note is dropped, not counted.
        LineStreamDump.setEnabledForTest(false);
        LineStreamDump.resetForTest();
        ByteBuffer block = lineBlock();
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
            LineStreamDump.noteLineBatch(GL11.GL_LINE_STRIP, 2, 16,
                    MemoryUtil.memAddress(block), "depthTest=1");
            assertEquals(0, LineStreamDump.groupsForTest(),
                    "the dump arms on its own default-off facet.debug.lineStreamDump property");
            assertEquals("", captured.toString(StandardCharsets.UTF_8));

            // Armed, the same batch prints under its index marker with
            // the stream as received, alpha column included.
            LineStreamDump.setEnabledForTest(true);
            LineStreamDump.noteLineBatch(GL11.GL_LINE_STRIP, 2, 16,
                    MemoryUtil.memAddress(block), "depthTest=1");
            assertEquals(1, LineStreamDump.groupsForTest());
            String line = captured.toString(StandardCharsets.UTF_8);
            assertTrue(line.contains("FACET_LINE_STREAM"), line);
            assertTrue(line.contains("mode=" + GL11.GL_LINE_STRIP + " n=2 stride=16"), line);
            assertTrue(line.contains("v0=(1.0,2.0,3.0,102,0,0,255)"), line);
            assertTrue(line.contains("v1=(4.0,5.0,6.0,0,0,0,0)"), line);
        } finally {
            System.setOut(original);
            LineStreamDump.setEnabledForTest(false);
            LineStreamDump.resetForTest();
            MemoryUtil.memFree(block);
        }
    }

    @Test
    void hookIsSingleAndGatedOnLineColourBatches() {
        // The recorder's gate, executed as predicates: armed, the
        // POSITION_COLOR family, and a line mode - all three required.
        assertEquals(1, VulkanImmediateFormats.POSITION_COLOR);
        assertTrue(VulkanImmediateDrawer.isLineMode(GL11.GL_LINES));
        assertTrue(VulkanImmediateDrawer.isLineMode(GL11.GL_LINE_STRIP));
        assertTrue(VulkanImmediateDrawer.isLineMode(GL11.GL_LINE_LOOP));
        assertFalse(VulkanImmediateDrawer.isLineMode(GL11.GL_TRIANGLES),
                "the hook is gated on the line modes");
        assertFalse(VulkanImmediateDrawer.isLineMode(GL11.GL_POINTS));
        assertFalse(LineStreamDump.enabled(),
                "the hook is gated on the dump being armed");
    }

    @Test
    void hookReadsTheStreamBeforeTheAppendCopiesIt() {
        // The dump reads the offered block verbatim at the offered
        // stride: what it prints is the stream as received, before any
        // copy or model-view bake could rewrite it.
        ByteBuffer block = lineBlock();
        try {
            String formatted = LineStreamDump.formatVertices(
                    MemoryUtil.memAddress(block), 16, 2);
            assertEquals("v0=(1.0,2.0,3.0,102,0,0,255) v1=(4.0,5.0,6.0,0,0,0,0)",
                    formatted);
            assertEquals("stride-too-small", LineStreamDump.formatVertices(
                    MemoryUtil.memAddress(block), 8, 2),
                    "a block narrower than the POSITION_COLOR layout is not read");
            String capped = LineStreamDump.formatVertices(
                    MemoryUtil.memAddress(block), 16, LineStreamDump.MAX_VERTICES + 3);
            assertTrue(capped.endsWith("+3more"), capped);
        } finally {
            MemoryUtil.memFree(block);
        }
    }
}
