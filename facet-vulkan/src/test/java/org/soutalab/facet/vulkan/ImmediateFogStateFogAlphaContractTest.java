package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Fog colour alpha coherence: the owner started with alpha 0 while its
 * cached colour tuple, the table store and FogState all start opaque
 * (GL's initial fog colour), and {@code colorInternal} never wrote the
 * cached tuple's alpha, so {@code getFogColor()[3]} stayed 1.0 whatever
 * alpha was stored while {@code colorAlpha()} reported the stored one.
 */
class ImmediateFogStateFogAlphaContractTest {

    private static ImmediateFogState fresh() {
        return new ImmediateFogState(NativeRasterState.current());
    }

    @Test
    void freshOwnerReadsOpaqueFog() {
        ImmediateFogState state = fresh();
        assertEquals(1.0f, state.colorAlpha(), 1e-6f);
        assertEquals(1.0f, state.getFogColor()[3], 1e-6f);
    }

    @Test
    void storedAlphaReachesBothReaders() {
        ImmediateFogState state = fresh();
        state.color(0.25f, 0.5f, 0.75f, 0.25f);
        assertEquals(0.25f, state.colorAlpha(), 1e-6f);
        assertEquals(0.25f, state.getFogColor()[3], 1e-6f);
        // Neighbour: the RGB tuple still lands as given.
        assertEquals(0.25f, state.getFogColor()[0], 1e-6f);
        assertEquals(0.5f, state.getFogColor()[1], 1e-6f);
        assertEquals(0.75f, state.getFogColor()[2], 1e-6f);
        state.colorMirrored(0.1f, 0.2f, 0.3f, 0.5f);
        assertEquals(0.5f, state.colorAlpha(), 1e-6f);
        assertEquals(0.5f, state.getFogColor()[3], 1e-6f);
    }
}
