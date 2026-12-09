package org.soutalab.facet.vulkan.lane2;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.ImmediateFogState;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-facet-v040-0923: a genuine fog supply lands only in the table (single-table mode), and the
 * table's write-through mirrors it into the fog owner the terrain feed reads. Before the fix,
 * each mirrored entry fired the owner's {@code syncTable} echo, which republished the owner's
 * pre-write record - the initial tuple - back into the table, rolling the genuine values back
 * on every call: the q-0926 leg counted 16,218 genuine table arrivals while both stores' tuples
 * never moved, so the terrain FogBlock kept drawing the initial black EXP tuple.
 */
class FogWriteThroughEchoTest {

    @Test
    void genuineTableParametersReachTheOwnerAndStayInTheTable() {
        RenderStateTable table = RenderStateTable.current();
        ImmediateFogState owner = ImmediateFogState.current();

        table.setFogParameter(0x0B63, 123.0f);
        table.setFogParameter(0x0B64, 234.0f);
        table.setFogColor(0.25f, 0.5f, 0.75f, 1.0f);

        assertEquals(123.0f, table.fogStart());
        assertEquals(234.0f, table.fogEnd());
        assertEquals(123.0f, owner.getFogStart());
        assertEquals(234.0f, owner.getFogEnd());
        assertEquals(0.5f, owner.getFogColor()[1]);
        assertTrue(table.fogParametersFed());
    }
}
