package org.soutalab.facet.shader;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.FrameContext;
import org.soutalab.facet.core.shader.PackExecutionPlan.PackUniformLayout;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;
import org.soutalab.facet.shader.uniforms.Std140UniformPacker;
import org.soutalab.facet.shader.uniforms.custom.CustomUniforms;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * The Euphoria S2 smooth time supplies (2026-12-16): the pure easing steps
 * behind the packs' {@code worldTimeSmooth} / {@code worldAgeSmooth}
 * uniforms. The day time eases along the shortest circular path (through
 * the midnight wrap, never backwards across the day), the total age eases
 * without a wrap and snaps across discontinuities larger than a day, and a
 * never-filled (NaN) value snaps to the target on the first step.
 */
class ShaderFrameStateSmoothTimeTest {

    private static final float DT = 1.0f / 60.0f;

    @Test
    void unfilledValuesSnapToTheTarget() {
        assertEquals(6000.0f, ShaderFrameState.smoothDayTimeTicks(Float.NaN, 6000.0, DT));
        assertEquals(45678.0f, ShaderFrameState.smoothAgeTicks(Float.NaN, 45678.0, DT));
    }

    @Test
    void dayTimeEasesTowardTheTargetWithoutSnapping() {
        float next = ShaderFrameState.smoothDayTimeTicks(6000.0f, 7000.0, DT);
        assertTrue(next > 6000.0f && next < 7000.0f, "one frame closes only part of the gap: " + next);
        float value = 6000.0f;
        for (int i = 0; i < 600; i++) {
            value = ShaderFrameState.smoothDayTimeTicks(value, 7000.0, DT);
        }
        assertEquals(7000.0f, value, 0.01f, "the eased value converges on the target");
    }

    @Test
    void dayTimeCrossesMidnightAlongTheShortestPath() {
        // From 23990 toward 10 the shortest path advances 20 ticks through
        // the wrap; a naive lerp would sweep backwards by 23980 instead.
        float next = ShaderFrameState.smoothDayTimeTicks(23990.0f, 10.0, DT);
        assertTrue(next > 23990.0f && next < 24000.0f, "advances toward the wrap: " + next);
        float value = 23990.0f;
        for (int i = 0; i < 600; i++) {
            value = ShaderFrameState.smoothDayTimeTicks(value, 10.0, DT);
        }
        assertEquals(10.0f, value, 0.01f, "converges across the wrap");
    }

    @Test
    void dayTimeStaysInRange() {
        float value = ShaderFrameState.smoothDayTimeTicks(100.0f, 23900.0, DT);
        assertTrue(value >= 0.0f && value < 24000.0f, "wrapped into [0, 24000): " + value);
        assertTrue(value < 100.0f, "toward 23900 the shortest path runs backwards through 0: " + value);
    }

    @Test
    void ageEasesWithoutWrapAndSnapsAcrossDiscontinuities() {
        float next = ShaderFrameState.smoothAgeTicks(45678.0f, 46000.0, DT);
        assertTrue(next > 45678.0f && next < 46000.0f, "one frame closes only part of the gap: " + next);
        // A jump larger than a full day is a world switch or a large
        // /time add, not a passage of time: it snaps instead of easing.
        assertEquals(200000.0f, ShaderFrameState.smoothAgeTicks(45678.0f, 200000.0, DT));
        assertEquals(100.0f, ShaderFrameState.smoothAgeTicks(45678.0f, 100.0, DT));
    }

    @Test
    void rawFallbacksServeAnUnfilledState() {
        ShaderFrameState state = new ShaderFrameState();
        state.worldTime = 45678L;
        assertEquals(21678.0f, state.worldTimeSmoothOrRaw());
        assertEquals(45678.0f, state.worldAgeSmoothOrRaw());
        state.worldTimeSmooth = 42.0f;
        state.worldAgeSmooth = 43.0f;
        assertEquals(42.0f, state.worldTimeSmoothOrRaw());
        assertEquals(43.0f, state.worldAgeSmoothOrRaw());
        ShaderFrameState copy = state.deepCopy();
        assertEquals(42.0f, copy.worldTimeSmooth);
        assertEquals(43.0f, copy.worldAgeSmooth);
    }

    @Test
    void negativeWorldTimeDecomposesIntoThePreviousDay() {
        // A negative total world time (a /time set before day zero) must
        // decompose the floor way the rest of the codebase reads day time
        // (floorMod in the custom-sky and CEM seats): worldTime -1 is
        // day -1 at tick 23999, not day 0 at tick -1. The smoothed path
        // already wraps its target into the day, so the raw fallback and
        // the worldTime writer disagreed with it by a full day.
        ShaderFrameState state = new ShaderFrameState();
        state.worldTime = -1L;
        assertEquals(23999.0f, state.worldTimeSmoothOrRaw());
        state.worldTime = -24001L;
        assertEquals(23999.0f, state.worldTimeSmoothOrRaw());
        state.worldTime = -24000L;
        assertEquals(0.0f, state.worldTimeSmoothOrRaw());

        state.worldTime = -1L;
        CustomUniforms.Builder builder = new CustomUniforms.Builder();
        builder.addVariable("int", "dayTimeCopy", "worldTime", true);
        Std140UniformPacker packer = Std140UniformPacker.buildStandard(builder, state);
        PackUniformLayout layout = packer.layout();
        assertFalse(packer.customUniforms().getDroppedVariableNames().contains("dayTimeCopy"));
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment ubo = arena.allocate(layout.blockSizeBytes());
            packer.writeFrame(ubo, new FrameContext(1L, 1, 0.5f), state);
            assertEquals(23999, ubo.get(ValueLayout.JAVA_INT_UNALIGNED,
                    layout.fieldNamed("worldTime").orElseThrow().offsetBytes()));
            assertEquals(23999, ubo.get(ValueLayout.JAVA_INT_UNALIGNED,
                    layout.fieldNamed("dayTimeCopy").orElseThrow().offsetBytes()));
        }
    }

}
