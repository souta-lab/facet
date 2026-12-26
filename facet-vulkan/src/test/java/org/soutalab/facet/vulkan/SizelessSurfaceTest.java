package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** A minimised window answers "no size" for as long as it stays minimised; its one surface must outlast that. */
class SizelessSurfaceTest {

    private static final class FakeDriver implements SizelessSurface.Driver {
        boolean noSize = true;
        final List<Long> destroyed = new ArrayList<>();

        @Override
        public boolean hasNoSize(long surface) {
            return this.noSize;
        }

        @Override
        public void destroy(long surface) {
            this.destroyed.add(surface);
        }
    }

    private final FakeDriver driver = new FakeDriver();
    private final SizelessSurface held = new SizelessSurface();

    @Test
    void theSameSurfaceIsKeptUntilTheWindowHasASize() {
        this.held.keep(7L, 1L);
        for (int present = 0; present < 1_000; present++) {
            assertTrue(this.held.stillWaiting(1L, this.driver));
        }
        this.driver.noSize = false;
        assertFalse(this.held.stillWaiting(1L, this.driver), "the window came back: create now");
        assertEquals(7L, this.held.take(), "on the surface it already had");
        assertEquals(0L, this.held.take(), "handed over once");
        assertTrue(this.driver.destroyed.isEmpty());
    }

    @Test
    void nothingKeptNeverWaits() {
        assertFalse(this.held.stillWaiting(1L, this.driver));
        assertEquals(0L, this.held.take());
    }

    @Test
    void anotherWindowDropsTheSurfaceOfTheOldOne() {
        this.held.keep(7L, 1L);
        assertFalse(this.held.stillWaiting(2L, this.driver));
        assertEquals(List.of(7L), this.driver.destroyed);
        assertEquals(0L, this.held.take());
    }

    @Test
    void closingWhileMinimisedDestroysItOnce() {
        this.held.keep(7L, 1L);
        this.held.release(this.driver);
        this.held.release(this.driver);
        assertEquals(List.of(7L), this.driver.destroyed);
    }
}
