package org.soutalab.facet.glcompat.states;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * A rejected {@code glPixelStorei} value warns once per pname, not once per
 * call: a caller repeating the rejected call per upload must not spam the
 * log, while every rejection still leaves the tracked state unchanged.
 */
class PixelStoreStateWarnOnceContractTest {

    @BeforeEach
    void clearWarned() {
        PixelStoreState.resetWarnedRejectionsForTest();
    }

    @AfterEach
    void clearWarnedAfter() {
        PixelStoreState.resetWarnedRejectionsForTest();
    }

    @Test
    void repeatedRejectionsWarnOncePerPnameAndChangeNothing() {
        PixelStoreState state = PixelStoreState.DEFAULT;
        for (int i = 0; i < 5; i++) {
            assertSame(state, state.with(GL11.GL_UNPACK_ALIGNMENT, 3));
        }
        assertEquals(1, PixelStoreState.warnedRejectionPnameCount());
        // A different pname still gets its own first warning.
        assertSame(state, state.with(GL11.GL_UNPACK_ROW_LENGTH, -1));
        assertSame(state, state.with(GL11.GL_UNPACK_ROW_LENGTH, -2));
        assertEquals(2, PixelStoreState.warnedRejectionPnameCount());
        // Neighbours: valid values still apply and do not warn.
        PixelStoreState aligned = state.with(GL11.GL_UNPACK_ALIGNMENT, 1);
        assertEquals(1, aligned.alignment());
        assertEquals(2, PixelStoreState.warnedRejectionPnameCount());
    }
}
