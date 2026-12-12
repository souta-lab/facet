package org.soutalab.facet.vulkan;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HandClearCensusTest {
    @Test
    void countersContinueAfterTheDiagnosticSampleLimit() {
        HandClearCensus census = new HandClearCensus();
        AtomicInteger queried = new AtomicInteger();
        for (int n = 0; n < 40; n++) {
            census.record(0x100, "carried-dup", "none", () -> queried.incrementAndGet() > 0);
        }
        census.record(0x100, "deferred", "foreign", () -> fail("sample budget exhausted"));
        assertEquals(32, queried.get());
        assertTrue(census.summary().contains("seen=41 carried=40 carriedDup=40"));
        assertTrue(census.summary().contains("refusedForeign=1"));
        assertTrue(new HandClearCensus().summary().startsWith("seen=0 "));
    }
}
