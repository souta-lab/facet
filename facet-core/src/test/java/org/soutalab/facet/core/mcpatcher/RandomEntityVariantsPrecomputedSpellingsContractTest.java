package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * The probe order for a preferred {@code .png} spelling is one of
 * eight fixed rows (preferred first, then the remaining spellings in
 * uniform-then-mixed order), so the rows are tabled once instead of
 * being rebuilt with an {@code ArrayList} plus {@code List.copyOf}
 * for every mob texture enumerated on pack load. Probe order and
 * enumeration outcomes are unchanged for every preferred spelling.
 */
class RandomEntityVariantsPrecomputedSpellingsContractTest {

    private static final String DIR = "assets/minecraft/optifine/random/entity/zombie/";
    private static final String VANILLA = "assets/minecraft/textures/entity/zombie/zombie.png";
    private static final List<String> SPELLINGS = List.of(
            ".png", ".PNG", ".Png", ".pNg", ".PNg", ".pnG", ".PnG", ".pNG");

    private static List<String> expectedOrder(String preferred) {
        List<String> expected = new ArrayList<>();
        expected.add(preferred);
        for (String spelling : SPELLINGS) {
            if (!spelling.equals(preferred)) {
                expected.add(spelling);
            }
        }
        return expected;
    }

    @Test
    void fullProbeSequenceIsUnchangedForEveryPreferredSpelling() {
        for (String preferred : SPELLINGS) {
            List<String> probed = new ArrayList<>();
            List<String> result = RandomEntityVariants.enumerate(
                    VANILLA, DIR + "zombie" + preferred, path -> {
                        probed.add(path);
                        return false;
                    });
            assertEquals(List.of(VANILLA), result, preferred);
            // Skin 1, then spec skin 2, then legacy skin 2: the same
            // eight-spelling order at every slot, no repeats.
            List<String> expected = new ArrayList<>();
            for (String stem : List.of("zombie", "zombie2", "zombie_2")) {
                for (String spelling : expectedOrder(preferred)) {
                    expected.add(DIR + stem + spelling);
                }
            }
            assertEquals(expected, probed, preferred);
        }
    }

    @Test
    void bothShipWinnersAndGapAreUnchanged() {
        for (String preferred : SPELLINGS) {
            // The preferred spelling wins skin 1 and slot 2 even when
            // a uniform twin also ships; slot 3 falls to the next
            // spelling in the row that exists.
            String runnerUp = expectedOrder(preferred).get(1);
            assertEquals(
                    List.of(DIR + "zombie" + preferred,
                            DIR + "zombie2" + preferred,
                            DIR + "zombie3" + runnerUp),
                    RandomEntityVariants.enumerate(VANILLA, DIR + "zombie" + preferred,
                            Set.of(DIR + "zombie" + preferred,
                                    DIR + "zombie" + runnerUp,
                                    DIR + "zombie2" + preferred,
                                    DIR + "zombie2" + runnerUp,
                                    DIR + "zombie3" + runnerUp)::contains),
                    preferred);
            // A true gap at slot 2 still stops enumeration.
            assertEquals(List.of(DIR + "zombie" + preferred),
                    RandomEntityVariants.enumerate(VANILLA, DIR + "zombie" + preferred,
                            Set.of(DIR + "zombie" + preferred,
                                    DIR + "zombie3" + preferred)::contains),
                    preferred);
        }
    }

    @Test
    void repeatedEnumerationReusesTheRowWithoutDrift() {
        Set<String> pack = Set.of(DIR + "zombie.Png", DIR + "zombie2.png",
                DIR + "zombie2.Png", DIR + "zombie3.pNG");
        List<String> expected = List.of(
                DIR + "zombie.Png", DIR + "zombie2.Png", DIR + "zombie3.pNG");
        for (int i = 0; i < 3; i++) {
            assertEquals(expected,
                    RandomEntityVariants.enumerate(VANILLA, DIR + "zombie.Png", pack::contains));
        }
        // Digit-ending stems keep the dotted separator.
        assertEquals(List.of(DIR + "zombie2.png", DIR + "zombie2.2.Png"),
                RandomEntityVariants.enumerate(DIR + "zombie2.png",
                        Set.of(DIR + "zombie2.2.Png")::contains));
    }
}
