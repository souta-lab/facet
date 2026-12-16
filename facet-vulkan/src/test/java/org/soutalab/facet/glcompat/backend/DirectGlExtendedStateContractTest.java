package org.soutalab.facet.glcompat.backend;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.vulkan.VK10;

import static org.junit.jupiter.api.Assertions.*;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.GL_POLYGON_OFFSET_FILL;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.GL_POLYGON_OFFSET_LINE;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.GL_POLYGON_OFFSET_POINT;
import static org.soutalab.facet.glcompat.backend.DirectGlRuntime.GL_SCISSOR_TEST;

class DirectGlExtendedStateContractTest {

    @Test
    void isolatedDynamicChangesReachTheSink() {
        var runtime = new DirectGlRuntime();
        var sink = new DirectGlExecutorTest.FakeSink();
        runtime.setSink(sink);
        var tracker = runtime.stateTracker;
        tracker.viewport(1, 2, 80, 60);
        tracker.scissor(3, 4, 50, 40);
        tracker.pushExtendedState();

        tracker.viewport(8, 2, 80, 60);
        tracker.pushExtendedState();
        tracker.viewport(8, 9, 80, 60);
        tracker.pushExtendedState();
        tracker.scissor(10, 4, 50, 40);
        tracker.pushExtendedState();
        tracker.scissor(10, 11, 50, 40);
        tracker.pushExtendedState();
        tracker.scissor(10, 11, 50, 12);
        tracker.pushExtendedState();
        tracker.lineWidth(3.0f);
        tracker.pushExtendedState();
        tracker.enable(GL_SCISSOR_TEST);
        tracker.pushExtendedState();
        tracker.disable(GL_SCISSOR_TEST);
        tracker.pushExtendedState();
        tracker.pushExtendedState();

        var states = sink.extendedStates;
        assertEquals(9, states.size());
        assertEquals(8, states.get(1).viewportX());
        assertEquals(9, states.get(2).viewportY());
        assertEquals(10, states.get(3).scissorX());
        assertEquals(11, states.get(4).scissorY());
        assertEquals(12, states.get(5).scissorHeight());
        assertEquals(3.0f, states.get(6).lineWidth());
        assertTrue(states.get(7).scissorTestEnabled());
        assertFalse(states.get(8).scissorTestEnabled());
        assertEquals(12, states.get(8).scissorHeight());
        for (var state : states) {
            assertEquals(states.getFirst().hash(), state.hash());
        }

        var replacement = new DirectGlExecutorTest.FakeSink();
        runtime.setSink(replacement);
        tracker.pushExtendedState();
        assertEquals(states.getLast(), replacement.extendedStates.getFirst());
    }

    @Test
    void polygonOffsetDisablesAndReenablesWithTheOriginalParameters() {
        var runtime = new DirectGlRuntime();
        var sink = new DirectGlExecutorTest.FakeSink();
        runtime.setSink(sink);
        var tracker = runtime.stateTracker;
        tracker.polygonOffset(-2.0f, 3.0f);
        tracker.enable(GL_POLYGON_OFFSET_FILL);
        tracker.pushExtendedState();
        tracker.disable(GL_POLYGON_OFFSET_FILL);
        tracker.pushExtendedState();
        tracker.enable(GL_POLYGON_OFFSET_FILL);
        tracker.pushExtendedState();

        var enabled = sink.extendedStates.get(0);
        var disabled = sink.extendedStates.get(1);
        assertTrue(enabled.polygonOffsetFillEnabled());
        assertEquals(-2.0f, enabled.polygonOffsetFactor());
        assertEquals(3.0f, enabled.polygonOffsetUnits());
        assertFalse(disabled.polygonOffsetFillEnabled());
        assertEquals(0.0f, disabled.polygonOffsetFactor());
        assertEquals(0.0f, disabled.polygonOffsetUnits());
        assertNotEquals(enabled.hash(), disabled.hash());
        assertEquals(enabled, sink.extendedStates.get(2));
    }

    /**
     * #1822: GL_POLYGON_OFFSET_LINE / _POINT reach the sink beside the fill enable, and the
     * factor/units ride whenever any of the three is on - the fill-only gate zeroed them for a
     * line-mode draw under the line enable alone.
     */
    @Test
    void lineAndPointOffsetEnablesCarryTheParameters() {
        var runtime = new DirectGlRuntime();
        var sink = new DirectGlExecutorTest.FakeSink();
        runtime.setSink(sink);
        var tracker = runtime.stateTracker;
        tracker.polygonOffset(-2.0f, 3.0f);
        tracker.enable(GL_POLYGON_OFFSET_LINE);
        tracker.pushExtendedState();
        tracker.disable(GL_POLYGON_OFFSET_LINE);
        tracker.enable(GL_POLYGON_OFFSET_POINT);
        tracker.pushExtendedState();

        var line = sink.extendedStates.get(0);
        assertFalse(line.polygonOffsetFillEnabled());
        assertTrue(line.polygonOffsetLineEnabled());
        assertFalse(line.polygonOffsetPointEnabled());
        assertEquals(-2.0f, line.polygonOffsetFactor());
        assertEquals(3.0f, line.polygonOffsetUnits());
        var point = sink.extendedStates.get(1);
        assertFalse(point.polygonOffsetLineEnabled());
        assertTrue(point.polygonOffsetPointEnabled());
        assertEquals(-2.0f, point.polygonOffsetFactor());
        assertNotEquals(line, point);
        assertNotEquals(line.hash(), point.hash());
    }

    /**
     * glStencilOp(GL_INVERT, ...) - a mod's stencil parity/outline pass - must reach the
     * sink's pipeline as VK_STENCIL_OP_INVERT on both faces, through the production
     * tracker setter and push. GL_INVERT is GL11.GL_INVERT (0x150A), the token the
     * tracker's own logicOpVk maps to VK_LOGIC_OP_INVERT; before the fix the stencil
     * table keyed INVERT on 0x1E04 (no GL token), so GL_INVERT fell to the default
     * VK_STENCIL_OP_KEEP and the stencil buffer was silently left unchanged.
     */
    @Test
    void stencilInvertReachesTheSinkAsVulkanInvert() {
        var runtime = new DirectGlRuntime();
        var sink = new DirectGlExecutorTest.FakeSink();
        runtime.setSink(sink);
        var tracker = runtime.stateTracker;
        tracker.stencilOp(GL11.GL_KEEP, GL11.GL_INVERT, GL11.GL_INVERT);
        tracker.pushExtendedState();
        tracker.stencilOpSeparate(GL11.GL_BACK, GL11.GL_INVERT, GL11.GL_KEEP, GL11.GL_REPLACE);
        tracker.pushExtendedState();

        var both = sink.extendedStates.get(0);
        assertEquals(VK10.VK_STENCIL_OP_KEEP, both.stencilFail());
        assertEquals(VK10.VK_STENCIL_OP_INVERT, both.stencilDepthFail());
        assertEquals(VK10.VK_STENCIL_OP_INVERT, both.stencilPass());
        assertEquals(VK10.VK_STENCIL_OP_KEEP, both.backStencilFail());
        assertEquals(VK10.VK_STENCIL_OP_INVERT, both.backStencilDepthFail());
        assertEquals(VK10.VK_STENCIL_OP_INVERT, both.backStencilPass());

        var backOnly = sink.extendedStates.get(1);
        assertEquals(VK10.VK_STENCIL_OP_INVERT, backOnly.stencilPass());
        assertEquals(VK10.VK_STENCIL_OP_INVERT, backOnly.backStencilFail());
        assertEquals(VK10.VK_STENCIL_OP_KEEP, backOnly.backStencilDepthFail());
        assertEquals(VK10.VK_STENCIL_OP_REPLACE, backOnly.backStencilPass());
    }
}
