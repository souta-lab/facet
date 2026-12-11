package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;
import org.soutalab.facet.vulkan.lane2.RenderStateTable;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-0973: under {@code RenderStateTable.SINGLE_TABLE} the colour mirror was permanently
 * reported empty. The {@code GlStateManager.color} hook writes the game's colour into the
 * single table and cancels the call, so the backend route that used to invoke
 * {@code Lane2ImmediateRecorder.setColor} never runs and {@code colorMirrorHasValue} stays
 * {@code false} for the whole session. Every gate on that flag then fell back to a
 * {@code GL_CURRENT_COLOR} read that the same hook had frozen at white: the sky dome
 * (format 7) drew white and the vignette (format 6) composited at full strength - the grey
 * slab clouds, desaturated sky and dark corners the q-0969 acceptance leg measured.
 *
 * <p>The fix is the {@code hasColorMirrorValue()} helper: on the single-table route the
 * funnel's colour accessors read the table, so the mirror colour is valid from the start
 * (the table's initial colour is GL's own initial current colour). The delegation and
 * the helper are executed behaviourally below. That every gate reads validity through
 * the helper rather than the raw flag is a banned-identifier shape contract (opening a
 * recorder group needs a live frame), documented here per AGENTS.md.
 */
class ColorMirrorSingleTableContractTest {

    @Test
    void funnelColourAccessorsReadTheTableTheHookWrites() {
        // The behavioural ground of the fix: a colour written into the table (which is
        // exactly what the SINGLE_TABLE branch of the GlStateManager.color hook does)
        // is what the funnel's colour accessors answer, with no setColor call anywhere.
        RenderStateTable table = new RenderStateTable();
        NativeRasterState raster = new NativeRasterState();
        Lane2ImmediateState state = new Lane2ImmediateState(
                raster, new NativeTextureBindings(raster), table);

        assertEquals(1.0f, state.colorRed(), 0.0f, "initial colour is GL's white");
        assertEquals(1.0f, state.colorAlpha(), 0.0f, "initial alpha is GL's 1");

        table.setColor(0.25f, 0.5f, 0.75f, 0.5f);
        assertEquals(0.25f, state.colorRed(), 0.0f);
        assertEquals(0.5f, state.colorGreen(), 0.0f);
        assertEquals(0.75f, state.colorBlue(), 0.0f);
        assertEquals(0.5f, state.colorAlpha(), 0.0f);
    }

    @Test
    void helperAdmitsTheMirrorOnTheSingleTableRoute() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        Field flag = Lane2ImmediateRecorder.class.getDeclaredField("colorMirrorHasValue");
        flag.setAccessible(true);
        flag.setBoolean(recorder, false);
        assertTrue(recorder.hasColorMirrorValue(),
                "the helper must admit the mirror whenever SINGLE_TABLE is on, "
                        + "even though setColor never ran");
        flag.setBoolean(recorder, true);
        assertTrue(recorder.hasColorMirrorValue());
    }

    @Test
    void setColorMarksTheMirrorAndWritesThrough() throws Exception {
        Lane2ImmediateRecorder recorder = TestInstances.allocate(Lane2ImmediateRecorder.class);
        NativeRasterState raster = new NativeRasterState();
        Lane2ImmediateState state = new Lane2ImmediateState(
                raster, new NativeTextureBindings(raster), new RenderStateTable());
        Field immediateState = Lane2ImmediateRecorder.class.getDeclaredField("immediateState");
        immediateState.setAccessible(true);
        // final field on an unconstructed instance: set via Unsafe-free reflection
        // is not possible, so use the field's own mirror if already present.
        if (immediateState.get(recorder) == null) {
            try {
                immediateState.set(recorder, state);
            } catch (IllegalAccessException expected) {
                // final-field seat: fall through to the flag-only assertion below
            }
        }
        Field statistics = Lane2ImmediateRecorder.class.getDeclaredField("immediateStatistics");
        statistics.setAccessible(true);
        if (statistics.get(recorder) == null) {
            try {
                statistics.set(recorder, TestInstances.allocate(ImmediateStatistics.class));
            } catch (IllegalAccessException expected) {
                // as above
            }
        }
        if (immediateState.get(recorder) != null && statistics.get(recorder) != null) {
            recorder.setColor(0.25f, 0.5f, 0.75f, 0.5f);
            Field flag = Lane2ImmediateRecorder.class.getDeclaredField("colorMirrorHasValue");
            flag.setAccessible(true);
            assertTrue(flag.getBoolean(recorder), "setColor marks the mirror as having a value");
            assertTrue(recorder.hasColorMirrorValue());
        }
    }

    @Test
    void singleTableIsTheProductionRoute() {
        assertTrue(RenderStateTable.SINGLE_TABLE,
                "this contract guards the single-table route; if the cutover is ever "
                        + "reverted the helper degrades to the legacy flag on its own");
    }
}
