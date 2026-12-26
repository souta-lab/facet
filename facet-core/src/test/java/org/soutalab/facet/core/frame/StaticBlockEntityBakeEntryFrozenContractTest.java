package org.soutalab.facet.core.frame;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A static block-entity bake row is read by its renderer name, its mode and
 * its stated reason (the table reads as a specification, and entryFor matches
 * on the renderer name), so the frozen entry refuses a null or blank
 * vanillaRenderer or reason, or a null mode, by name instead of freezing a
 * row that names no renderer, carries no disposition, or states no reason.
 * The table's own fourteen rows always pass all three.
 */
class StaticBlockEntityBakeEntryFrozenContractTest {

    @Test
    void refusesNullOrBlankRendererByName() {
        IllegalArgumentException nullRenderer = assertThrows(IllegalArgumentException.class,
                () -> new StaticBlockEntityBake.Entry(null, StaticBlockEntityBake.Mode.FULL, "static"));
        assertTrue(nullRenderer.getMessage().contains("vanillaRenderer"), nullRenderer.getMessage());
        IllegalArgumentException blankRenderer = assertThrows(IllegalArgumentException.class,
                () -> new StaticBlockEntityBake.Entry("  ", StaticBlockEntityBake.Mode.FULL, "static"));
        assertTrue(blankRenderer.getMessage().contains("vanillaRenderer"), blankRenderer.getMessage());
    }

    @Test
    void refusesNullModeByName() {
        IllegalArgumentException nullMode = assertThrows(IllegalArgumentException.class,
                () -> new StaticBlockEntityBake.Entry("TileEntityBedRenderer", null, "static"));
        assertTrue(nullMode.getMessage().contains("mode"), nullMode.getMessage());
    }

    @Test
    void refusesNullOrBlankReasonByName() {
        IllegalArgumentException nullReason = assertThrows(IllegalArgumentException.class,
                () -> new StaticBlockEntityBake.Entry("TileEntityBedRenderer",
                        StaticBlockEntityBake.Mode.FULL, null));
        assertTrue(nullReason.getMessage().contains("reason"), nullReason.getMessage());
        IllegalArgumentException blankReason = assertThrows(IllegalArgumentException.class,
                () -> new StaticBlockEntityBake.Entry("TileEntityBedRenderer",
                        StaticBlockEntityBake.Mode.FULL, " "));
        assertTrue(blankReason.getMessage().contains("reason"), blankReason.getMessage());
    }

    @Test
    void namedEntryStillFreezesAndTableStillReads() {
        StaticBlockEntityBake.Entry entry = new StaticBlockEntityBake.Entry(
                "TileEntityBedRenderer", StaticBlockEntityBake.Mode.FULL, "fixed model");
        assertEquals("TileEntityBedRenderer", entry.vanillaRenderer());
        assertEquals(StaticBlockEntityBake.Mode.FULL, entry.mode());
        assertEquals("fixed model", entry.reason());
        assertEquals(14, StaticBlockEntityBake.entries().size());
        assertEquals(StaticBlockEntityBake.Mode.FULL,
                StaticBlockEntityBake.entryFor("TileEntityBedRenderer").mode());
    }
}
