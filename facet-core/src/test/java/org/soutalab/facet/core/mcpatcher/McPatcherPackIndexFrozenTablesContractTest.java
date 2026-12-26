package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * McPatcherPackIndex is the installed result of one pack scan, but the
 * record retained the producer's tables live: mutating the rule lists
 * or the emissive map after construction moved the held index, and
 * the accessors handed those same mutable tables back out. The
 * scanner already hands over frozen tables; the record now freezes
 * every table itself, like the sibling scanner results, keeping the
 * producer's order (alphabetical properties-path rule order, sorted
 * emissive pairs).
 */
class McPatcherPackIndexFrozenTablesContractTest {

    private static ScannedCtmRule ctm(String path) {
        // A null grammar rule is refused by name now; the index contract
        // only needs a real entry carrying the path.
        CtmRule grammar = new CtmRule(CtmRule.Method.FIXED, List.of(0),
                CtmRule.Connect.NONE, List.of(), List.of(), List.of(), List.of(),
                List.of(), Integer.MIN_VALUE, Integer.MAX_VALUE, new int[] {1},
                path, true, 1, false, 0, List.of(), 0);
        return new ScannedCtmRule(grammar, List.of(), 1, 1, List.of(), path);
    }

    private static CitRule cit(String source) {
        return new CitRule(null, List.of(), null, Map.of(), null, 0, 0, false, null,
                0, 0, List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
                Map.of(), 0, source);
    }

    @Test
    void producerMutationAfterInstallDoesNotMoveTheIndex() {
        List<ScannedCtmRule> ctm = new ArrayList<>(List.of(ctm("a.properties"), ctm("b.properties")));
        List<CitRule> cit = new ArrayList<>(List.of(cit("sword.properties")));
        List<String> scanned = new ArrayList<>(List.of("a.properties", "b.properties"));
        Map<String, String> emissive = new LinkedHashMap<>();
        emissive.put("assets/minecraft/textures/blocks/glass.png",
                "assets/minecraft/textures/blocks/glass_e.png");
        McPatcherPackIndex index = new McPatcherPackIndex(ctm, cit, scanned, null, emissive);

        ctm.clear();
        cit.add(cit("late.properties"));
        scanned.remove(0);
        emissive.put("assets/minecraft/textures/blocks/stone.png",
                "assets/minecraft/textures/blocks/stone_e.png");

        assertEquals(List.of("a.properties", "b.properties"),
                index.ctmRules().stream().map(ScannedCtmRule::propertiesPath).toList());
        assertEquals(1, index.citRules().size());
        assertEquals(List.of("a.properties", "b.properties"), index.scannedProperties());
        assertEquals(List.of("assets/minecraft/textures/blocks/glass.png"),
                List.copyOf(index.emissiveTextures().keySet()));
        assertFalse(index.isEmpty());
    }

    @Test
    void accessorsHandOutFrozenTablesInProducerOrder() {
        Map<String, String> emissive = new LinkedHashMap<>();
        emissive.put("z.png", "z_e.png");
        emissive.put("a.png", "a_e.png");
        emissive.put("m.png", "m_e.png");
        McPatcherPackIndex index = new McPatcherPackIndex(
                new ArrayList<>(List.of(ctm("b.properties"), ctm("a.properties"))),
                new ArrayList<>(), new ArrayList<>(List.of("b.properties", "a.properties")),
                null, emissive);

        assertThrows(UnsupportedOperationException.class,
                () -> index.ctmRules().add(ctm("late.properties")));
        assertThrows(UnsupportedOperationException.class,
                () -> index.citRules().add(cit("late.properties")));
        assertThrows(UnsupportedOperationException.class,
                () -> index.scannedProperties().add("late.properties"));
        assertThrows(UnsupportedOperationException.class,
                () -> index.emissiveTextures().put("late.png", "late_e.png"));
        // Producer order survives whole: rule order is the grammar's
        // processing order, emissive order is the pairs' sorted order.
        assertEquals(List.of("b.properties", "a.properties"),
                index.ctmRules().stream().map(ScannedCtmRule::propertiesPath).toList());
        assertEquals(List.of("z.png", "a.png", "m.png"),
                List.copyOf(index.emissiveTextures().keySet()));
    }

    @Test
    void convenienceConstructorsAndEmptyIndexStayExact() {
        McPatcherPackIndex empty = new McPatcherPackIndex(
                new ArrayList<>(), new ArrayList<>(), new ArrayList<>());
        assertTrue(empty.isEmpty());
        assertEquals(Map.of(), empty.emissiveTextures());
        assertThrows(UnsupportedOperationException.class,
                () -> empty.scannedProperties().add("late.properties"));

        List<String> scanned = new ArrayList<>(List.of("only.properties"));
        McPatcherPackIndex withColors = new McPatcherPackIndex(
                List.of(), List.of(), scanned, null);
        scanned.clear();
        assertEquals(List.of("only.properties"), withColors.scannedProperties());
        assertTrue(withColors.isEmpty());
    }
}
