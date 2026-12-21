package org.soutalab.facet.glcompat.states;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

/**
 * Executes {@link PixelStoreState#with} on rejected values: an invalid
 * {@code glPixelStorei} warns once per pname (first example logged) instead of
 * on every call, so a mod repeating it per upload cannot spam the log. Every
 * rejected call still leaves the tracked state untouched, a different pname
 * still gets its own first warning, and valid neighbours apply as before.
 */
class PixelStoreStateWarnOnceContractTest {

    @BeforeEach
    void resetWarnings() {
        PixelStoreState.resetRejectionWarningsForTest();
    }

    @AfterEach
    void clearWarnings() {
        PixelStoreState.resetRejectionWarningsForTest();
    }

    @Test
    void repeatedRejectionWarnsOncePerPnameAndChangesNothing() {
        PixelStoreState state = PixelStoreState.DEFAULT;
        for (int i = 0; i < 5; i++) {
            assertSame(state, state.with(GL11.GL_UNPACK_ALIGNMENT, 3),
                    "rejected alignment leaves the tracked state untouched");
        }
        assertFalse(PixelStoreState.rejectionWarnOnce(GL11.GL_UNPACK_ALIGNMENT),
                "the repeated rejection already spent its one warning");
        assertEquals(4, state.alignment());

        // A different pname still gets its own first warning.
        assertSame(state, state.with(GL11.GL_PACK_ALIGNMENT, 3));
        assertFalse(PixelStoreState.rejectionWarnOnce(GL11.GL_PACK_ALIGNMENT));
        assertSame(state, state.with(GL11.GL_UNPACK_ROW_LENGTH, -1));
        assertFalse(PixelStoreState.rejectionWarnOnce(GL11.GL_UNPACK_ROW_LENGTH));
        assertSame(state, state.with(GL12.GL_PACK_SKIP_IMAGES, -2));
        assertFalse(PixelStoreState.rejectionWarnOnce(GL12.GL_PACK_SKIP_IMAGES));
    }

    @Test
    void validNeighboursStillApplyAndUnknownPnamesStayIgnored() {
        PixelStoreState state = PixelStoreState.DEFAULT
                .with(GL11.GL_UNPACK_ALIGNMENT, 1)
                .with(GL11.GL_UNPACK_ROW_LENGTH, 64)
                .with(GL11.GL_PACK_SWAP_BYTES, 1);
        assertEquals(1, state.alignment());
        assertEquals(64, state.rowLength());
        assertTrue(state.swapBytes());
        assertSame(state, state.with(0x1234, -1), "unknown pnames are ignored, not warned");
        assertTrue(PixelStoreState.rejectionWarnOnce(GL11.GL_UNPACK_ALIGNMENT),
                "valid calls do not spend the rejection warning");
    }
}
