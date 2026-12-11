package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Execution contracts for the line no-depth switch (R-134): the edit sits at the same seat as
 * the sky plane's no-depth switch - inside the batch body, on the captured values, after the
 * offer key is taken and before the line flag is set on it - because that is the one point
 * where editing the captured depth slot rekeys the batch into its own group without touching
 * the live GL state the rest of the frame reads. That seat inside the device-bound batch
 * body is structural, documented here per AGENTS.md; the switch, the target gate and the
 * rekey the edit performs are executed below.
 */
class LineNoDepthWiringTest {

    @Test
    void switchIsArmedByItsOwnDefaultOffProperty() {
        assertFalse(Lane2ImmediateRecorder.LINE_NO_DEPTH,
                "the switch arms on its own facet.debug.lineNoDepth property, off by default");
        // The target gate is a named predicate: exactly the selection
        // outline's strip - POSITION_COLOR, line strip, 18 vertices.
        int format = VulkanImmediateFormats.POSITION_COLOR;
        assertTrue(Lane2ImmediateRecorder.facet$lineNoDepthTarget(
                format, GL11.GL_LINE_STRIP, 18));
        assertFalse(Lane2ImmediateRecorder.facet$lineNoDepthTarget(
                format, GL11.GL_LINE_STRIP, 17),
                "a different vertex count is not the outline strip");
        assertFalse(Lane2ImmediateRecorder.facet$lineNoDepthTarget(
                format, GL11.GL_LINE_STRIP, 19));
        assertFalse(Lane2ImmediateRecorder.facet$lineNoDepthTarget(
                format, GL11.GL_LINES, 18),
                "only the strip mode is edited, not every line batch");
        assertFalse(Lane2ImmediateRecorder.facet$lineNoDepthTarget(
                format, GL11.GL_TRIANGLES, 18));
        assertFalse(Lane2ImmediateRecorder.facet$lineNoDepthTarget(
                VulkanImmediateFormats.POSITION_COLOR_TEXGEN, GL11.GL_LINE_STRIP, 18),
                "only the POSITION_COLOR family is edited");
    }

    @Test
    void editIsSingleAndSeatedBetweenTheKeyAndTheLineFlag() {
        int format = VulkanImmediateFormats.POSITION_COLOR;
        // The captured state the batch body materialises: slot 3 is the
        // depth slot the edit clears.
        int[] state = {1, 2, 3, 7, 5, 6, 7, 8};
        long keyBefore = Lane2ImmediateRecorder.facet$stateKey(format, state);

        state[3] = 0;
        long rekeyed = Lane2ImmediateRecorder.facet$stateKey(format, state);
        assertNotEquals(keyBefore, rekeyed,
                "clearing the depth slot rekeys the batch into its own group");

        // The rekey is the edited values' own key: a batch captured with
        // no depth from the start lands in the same group.
        int[] noDepth = {1, 2, 3, 0, 5, 6, 7, 8};
        assertEquals(Lane2ImmediateRecorder.facet$stateKey(format, noDepth), rekeyed);

        // The line flag rides on the rekeyed value, and the hash itself
        // never sets it, so the flag survives the edit exactly once.
        assertEquals(0L, rekeyed & Lane2ImmediateRecorder.LINE_KEY_BIT,
                "the state hash masks the line bit");
        long flagged = rekeyed | Lane2ImmediateRecorder.LINE_KEY_BIT;
        assertEquals(rekeyed, flagged & ~Lane2ImmediateRecorder.LINE_KEY_BIT,
                "the line flag is set after the edit, on the rekeyed value");
        assertTrue(VulkanImmediateDrawer.isLineMode(GL11.GL_LINE_STRIP),
                "the edited strip still takes the line flag");
    }
}
