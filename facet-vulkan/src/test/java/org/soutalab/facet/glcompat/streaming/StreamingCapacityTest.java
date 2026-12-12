package org.soutalab.facet.glcompat.streaming;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StreamingCapacityTest {
    @Test
    void growthHandlesTheLastRepresentablePowerOfTwoAndBeyond() {
        assertEquals(131072, TessellatorStreamingDrawer.nextRepackCapacity(65536, 65537));
        assertEquals(1 << 30, TessellatorStreamingDrawer.nextRepackCapacity(65536, 1 << 30));
        assertEquals(Integer.MAX_VALUE, TessellatorStreamingDrawer.nextRepackCapacity(1 << 30, Integer.MAX_VALUE));
        assertThrows(IllegalArgumentException.class, () -> TessellatorStreamingDrawer.nextRepackCapacity(32, -1));
    }

    @Test
    void lineScratchCanBeReleasedTwiceAndReallocated() throws ReflectiveOperationException {
        var address = TessellatorStreamingDrawer.class.getDeclaredField("lineQuadAddress");
        address.setAccessible(true);
        for (int i = 0; i < 2; i++) {
            try {
                TessellatorStreamingDrawer.ensureLineQuadCapacity(256);
                assertNotEquals(0L, address.getLong(null));
            } finally {
                TessellatorStreamingDrawer.releaseLineQuads();
                TessellatorStreamingDrawer.releaseLineQuads();
            }
            assertEquals(0L, address.getLong(null));
        }
    }
}
