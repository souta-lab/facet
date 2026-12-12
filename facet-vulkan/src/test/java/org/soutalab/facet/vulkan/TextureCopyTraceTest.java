package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TextureCopyTraceTest {
    @Test
    void cachedCallsPreserveOrdinalAndNumericSampleBudget() {
        var trace = new TextureCopyService.CopyTrace();
        assertFalse(trace.claim(49, false));
        for (int frame = 50; frame < 90; frame++) {
            trace.beginPresent();
            assertEquals(1, trace.nextCall());
            assertTrue(trace.claim(frame, false));
            for (int call = 2; call <= 7; call++) {
                assertEquals(call, trace.nextCall());
                assertEquals((frame - 50) * 6 + call - 2 < 40, trace.claim(frame, true));
            }
        }
        assertFalse(trace.claim(90, false));
        assertFalse(trace.claim(90, true));
    }
}
