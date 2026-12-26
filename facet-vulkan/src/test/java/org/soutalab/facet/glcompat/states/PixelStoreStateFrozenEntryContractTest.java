package org.soutalab.facet.glcompat.states;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

/**
 * Executes the {@link PixelStoreState} record constructor on values
 * outside the contract {@code with()} already enforces: an alignment
 * other than 1/2/4/8, or a negative row length, skip, image height or
 * skip-images count, is refused by name where the state freezes
 * instead of being issued later by {@code applyDiff} as a
 * {@code glPixelStorei} the tracked state claims is in effect. Valid
 * states, including {@code DEFAULT} and the {@code with()} path, are
 * unchanged.
 */
class PixelStoreStateFrozenEntryContractTest {

    @Test
    void refusesAnAlignmentOutsideTheWrittenContractByName() {
        for (int alignment : new int[] {0, 3, -4, 16}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> new PixelStoreState(alignment, 0, 0, 0, 0, 0, false, false));
            assertTrue(refused.getMessage().contains("alignment must be 1, 2, 4 or 8"),
                    refused.getMessage());
        }
    }

    @Test
    void refusesEachNegativeIntegerParameterByName() {
        assertRefused("rowLength", () -> new PixelStoreState(4, -1, 0, 0, 0, 0, false, false));
        assertRefused("skipRows", () -> new PixelStoreState(4, 0, -1, 0, 0, 0, false, false));
        assertRefused("skipPixels", () -> new PixelStoreState(4, 0, 0, -1, 0, 0, false, false));
        assertRefused("imageHeight", () -> new PixelStoreState(4, 0, 0, 0, -1, 0, false, false));
        assertRefused("skipImages", () -> new PixelStoreState(4, 0, 0, 0, 0, -1, false, false));
    }

    @Test
    void validStatesAndTheWithPathAreUnchanged() {
        assertEquals(4, PixelStoreState.DEFAULT.alignment());
        PixelStoreState built = new PixelStoreState(8, 64, 2, 3, 32, 1, true, true);
        assertEquals(8, built.alignment());
        assertEquals(64, built.rowLength());
        PixelStoreState applied = PixelStoreState.DEFAULT
                .with(GL11.GL_UNPACK_ALIGNMENT, 1)
                .with(GL11.GL_UNPACK_ROW_LENGTH, 64);
        assertEquals(1, applied.alignment());
        assertEquals(64, applied.rowLength());
    }

    private static void assertRefused(String name, Runnable build) {
        IllegalArgumentException refused =
                assertThrows(IllegalArgumentException.class, build::run);
        assertTrue(refused.getMessage().contains(name + " must not be negative"),
                refused.getMessage());
    }
}
