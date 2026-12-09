package org.soutalab.facet.vulkan.lane2;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-facet-v040-0924: the table's fog fed flag separates a genuine parameter supply (the mixin
 * route) from the fog owner's mirror sync, which republishes the owner's record - initial tuple
 * included - and must not count. An enable toggle alone never counts either way.
 */
class RenderStateTableFogFedTest {

    @Test
    void enableToggleAloneIsNotAParameterFeed() {
        RenderStateTable table = new RenderStateTable();
        table.setFogEnabled(true);
        assertFalse(table.fogParametersFed());
    }

    @Test
    void genuineParameterWriteIsAParameterFeed() {
        RenderStateTable table = new RenderStateTable();
        table.setFogParameter(0x0B63, 12.0f);
        assertTrue(table.fogParametersFed());
    }

    @Test
    void mirrorSyncWritesAreNotAParameterFeed() {
        RenderStateTable table = new RenderStateTable();
        table.beginFogMirrorSync();
        try {
            table.setFogParameter(0x0B63, 12.0f);
            table.setFogColor(0.5f, 0.7f, 1.0f, 1.0f);
        } finally {
            table.endFogMirrorSync();
        }
        assertFalse(table.fogParametersFed());
    }
}
