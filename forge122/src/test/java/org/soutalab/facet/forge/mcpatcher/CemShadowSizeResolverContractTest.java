package org.soutalab.facet.forge.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.cem.CemModelParser;
import org.soutalab.facet.core.cem.CemProgram;

/**
 * Executes the pure {@link CemRenderRuntime#resolveShadowSize} core (issue
 * #2774) with fake candidate lists and program lookups: REPLACE semantics,
 * first-with-program precedence, and vanilla on every miss.
 */
class CemShadowSizeResolverContractTest {

    private static CemProgram program(float shadowSize) {
        return CemModelParser.parse("wolf",
                "{ \"shadowSize\": " + shadowSize + ", \"models\": [] }");
    }

    private static float resolve(List<String> candidates, Map<String, CemProgram> programs,
            Set<String> adapters, float vanilla) {
        return CemRenderRuntime.resolveShadowSize(candidates,
                programs::containsKey, programs::get, adapters::contains, vanilla);
    }

    @Test
    void emptyCandidatesReturnVanilla() {
        assertEquals(0.9f, resolve(List.of(), Map.of("wolf", program(0.5f)),
                Set.of("wolf"), 0.9f));
    }

    @Test
    void firstWithProgramWinsAndParentIsTheFallback() {
        Map<String, CemProgram> programs = Map.of(
                "child", program(0.3f), "parent", program(0.6f));
        assertEquals(0.3f, resolve(List.of("child", "parent"), programs,
                Set.of("child", "parent"), 0.9f));
        assertEquals(0.6f, resolve(List.of("child", "parent"),
                Map.of("parent", program(0.6f)), Set.of("child", "parent"), 0.9f));
    }

    @Test
    void missingAdapterReturnsVanilla() {
        assertEquals(0.9f, resolve(List.of("wolf"), Map.of("wolf", program(0.5f)),
                Set.of(), 0.9f));
    }

    @Test
    void unitSizeReturnsVanilla() {
        assertEquals(0.9f, resolve(List.of("wolf"), Map.of("wolf", program(1.0f)),
                Set.of("wolf"), 0.9f));
    }

    @Test
    void inRangeSizeReplacesRegardlessOfVanillaValue() {
        Map<String, CemProgram> programs = Map.of("wolf", program(0.5f));
        assertEquals(0.5f, resolve(List.of("wolf"), programs, Set.of("wolf"), 0.9f));
        assertEquals(0.5f, resolve(List.of("wolf"), programs, Set.of("wolf"), 0.2f));
    }

    @Test
    void zeroSizeResolvesToZero() {
        assertEquals(0.0f, resolve(List.of("wolf"), Map.of("wolf", program(0.0f)),
                Set.of("wolf"), 0.9f));
    }

    @Test
    void outOfRangeSizeReturnsVanilla() {
        assertEquals(0.9f, resolve(List.of("wolf"), Map.of("wolf", program(2.5f)),
                Set.of("wolf"), 0.9f));
    }
}
