package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The q-facet-v040-0920 feed guard: {@link ImmediateFogState#parametersFed()} separates a fog the
 * game actually parameterised from the owner's own initial tuple riding an enabled latch (the
 * tuple the q-0919 capture measured saturating the terrain fog factor to black). The enable
 * toggle alone must not count as a parameter feed; any parameter or colour write must.
 */
class ImmediateFogStateParametersFedTest {

    private static ImmediateFogState fresh() {
        return new ImmediateFogState(NativeRasterState.current());
    }

    @Test
    void freshStateHasNoParameterFeed() {
        assertFalse(fresh().parametersFed());
    }

    @Test
    void enableToggleAloneIsNotAParameterFeed() {
        ImmediateFogState state = fresh();
        state.enabled(true);
        state.enabled(false);
        assertFalse(state.parametersFed());
    }

    @Test
    void parameterWriteIsAParameterFeed() {
        ImmediateFogState state = fresh();
        state.parameter(0x0B63, 12.0f);
        assertTrue(state.parametersFed());
    }

    @Test
    void colourWriteIsAParameterFeed() {
        ImmediateFogState state = fresh();
        state.color(0.5f, 0.7f, 1.0f, 1.0f);
        assertTrue(state.parametersFed());
    }
}
