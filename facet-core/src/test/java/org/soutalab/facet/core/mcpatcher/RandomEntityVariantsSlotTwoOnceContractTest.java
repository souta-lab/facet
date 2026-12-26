package org.soutalab.facet.core.mcpatcher;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Perf seat 385 (under #1822): {@code enumerate} probed skin 2 twice,
 * once to choose the naming scheme and again as the enumeration
 * loop's first slot, rebuilding each candidate string and rerunning
 * the caller's existence lookup per spelling. The probed skin-2 path
 * is now kept, so no candidate is probed twice and the enumerated
 * variants are unchanged.
 */
class RandomEntityVariantsSlotTwoOnceContractTest {

    private static Predicate<String> recording(Set<String> present, List<String> probed) {
        return candidate -> {
            probed.add(candidate);
            return present.contains(candidate);
        };
    }

    private static void assertNoCandidateProbedTwice(List<String> probed) {
        assertEquals(probed.size(), new HashSet<>(probed).size(),
                "no candidate probed twice: " + probed);
    }

    @Test
    void specSchemeSkinTwoIsProbedOnce() {
        List<String> probed = new ArrayList<>();
        List<String> variants = RandomEntityVariants.enumerate("mob/zombie.png",
                recording(Set.of("mob/zombie.png", "mob/zombie2.png", "mob/zombie3.png"), probed));
        assertEquals(List.of("mob/zombie.png", "mob/zombie2.png", "mob/zombie3.png"), variants);
        assertNoCandidateProbedTwice(probed);
    }

    @Test
    void legacySchemeSkinTwoIsProbedOnce() {
        List<String> probed = new ArrayList<>();
        List<String> variants = RandomEntityVariants.enumerate("mob/zombie.png",
                recording(Set.of("mob/zombie.png", "mob/zombie_2.png", "mob/zombie_3.png"), probed));
        assertEquals(List.of("mob/zombie.png", "mob/zombie_2.png", "mob/zombie_3.png"), variants);
        assertNoCandidateProbedTwice(probed);
    }

    @Test
    void mixedCaseSkinTwoSpellingIsProbedOnceAndKept() {
        List<String> probed = new ArrayList<>();
        List<String> variants = RandomEntityVariants.enumerate("mob/zombie.png",
                recording(Set.of("mob/zombie.png", "mob/zombie2.Png", "mob/zombie3.png"), probed));
        assertEquals(List.of("mob/zombie.png", "mob/zombie2.Png", "mob/zombie3.png"), variants);
        assertNoCandidateProbedTwice(probed);
    }

    @Test
    void digitStemAndGapOutcomesAreUnchanged() {
        List<String> probed = new ArrayList<>();
        assertEquals(List.of("mob/zombie2.png", "mob/zombie2.2.png"),
                RandomEntityVariants.enumerate("mob/zombie2.png",
                        recording(Set.of("mob/zombie2.png", "mob/zombie2.2.png"), probed)));
        assertNoCandidateProbedTwice(probed);

        List<String> gapProbed = new ArrayList<>();
        assertEquals(List.of("mob/zombie.png"),
                RandomEntityVariants.enumerate("mob/zombie.png",
                        recording(Set.of("mob/zombie.png", "mob/zombie4.png"), gapProbed)));
        assertNoCandidateProbedTwice(gapProbed);
    }
}
