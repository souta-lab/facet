package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * McPatcherPackIndex freezes every table at construction and refuses
 * a null element or emissive half by name, but a null table itself
 * died unnamed inside List.copyOf / entrySet. Name each table where
 * the index is built; a null customColors stays legal (the
 * three-argument constructor passes it for a pack with no Custom
 * Colors).
 */
class McPatcherPackIndexFrozenEntryContractTest {

    @Test
    void nullRuleAndScannedTablesAreRefusedByName() {
        NullPointerException ctm = assertThrows(NullPointerException.class,
                () -> new McPatcherPackIndex(null, List.of(), List.of(), null, Map.of()));
        assertTrue(ctm.getMessage().contains("ctmRules"), ctm.getMessage());
        NullPointerException cit = assertThrows(NullPointerException.class,
                () -> new McPatcherPackIndex(List.of(), null, List.of(), null, Map.of()));
        assertTrue(cit.getMessage().contains("citRules"), cit.getMessage());
        NullPointerException scanned = assertThrows(NullPointerException.class,
                () -> new McPatcherPackIndex(List.of(), List.of(), null, null, Map.of()));
        assertTrue(scanned.getMessage().contains("scannedProperties"), scanned.getMessage());
    }

    @Test
    void nullEmissiveTableIsRefusedByName() {
        NullPointerException refused = assertThrows(NullPointerException.class,
                () -> new McPatcherPackIndex(List.of(), List.of(), List.of(), null, null));
        assertTrue(refused.getMessage().contains("emissiveTextures"), refused.getMessage());
    }

    @Test
    void nullCustomColorsStaysLegalAndEmptyIndexExact() {
        McPatcherPackIndex index = new McPatcherPackIndex(
                List.of(), List.of(), List.of("a.properties"), null, Map.of());
        assertEquals(List.of("a.properties"), index.scannedProperties());
        assertEquals(Map.of(), index.emissiveTextures());
        assertTrue(new McPatcherPackIndex(List.of(), List.of(), List.of()).isEmpty());
    }
}
