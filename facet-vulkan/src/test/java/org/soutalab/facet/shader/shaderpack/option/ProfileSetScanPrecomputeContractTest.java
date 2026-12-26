package org.soutalab.facet.shader.shaderpack.option;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.shaderpack.include.AbsolutePackPath;
import org.soutalab.facet.shader.shaderpack.option.values.MutableOptionValues;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * scan() used to copy the whole declaration-ordered profile table into
 * a fresh list (and linearly search it for the matched profile) on
 * every call, even though the table is frozen at construction. The
 * ordered list and name index are now built once; matching still scans
 * by precedence and next/previous still follow declaration order,
 * including the no-match ends and single-profile wrap.
 */
class ProfileSetScanPrecomputeContractTest {

    private static OptionSet options(int count) {
        OptionSet.Builder builder = OptionSet.builder();
        for (int i = 0; i < count; i++) {
            builder.addBooleanOption(
                    new OptionLocation(AbsolutePackPath.fromAbsolutePath("/profile-scan-test"), i),
                    new BooleanOption(OptionType.DEFINE, "OPT_" + i, null, false));
        }
        return builder.build();
    }

    @Test
    void pinnedDeclarationOrderCycle() {
        OptionSet options = options(3);
        Map<String, List<String>> tree = new LinkedHashMap<>();
        tree.put("LOW", List.of("OPT_0=true", "OPT_1=true", "OPT_2=true"));
        tree.put("MEDIUM", List.of("OPT_0=true"));
        tree.put("HIGH", List.of("OPT_0=true", "OPT_1=true"));
        ProfileSet set = ProfileSet.fromTree(tree, options);

        ProfileSet.ProfileResult matched = set.scan(options,
                new MutableOptionValues(options, Map.of("OPT_0", "true")));
        assertTrue(matched.current.isPresent());
        assertEquals("MEDIUM", matched.current.get().name);
        assertEquals("HIGH", matched.next.name);
        assertEquals("LOW", matched.previous.name);

        ProfileSet.ProfileResult none = set.scan(options,
                new MutableOptionValues(options, Map.of()));
        assertTrue(none.current.isEmpty());
        assertEquals("LOW", none.next.name);
        assertEquals("HIGH", none.previous.name);

        // Repeated scans agree: the precomputed order does not drift.
        ProfileSet.ProfileResult again = set.scan(options,
                new MutableOptionValues(options, Map.of("OPT_0", "true")));
        assertEquals(matched.current.get().name, again.current.get().name);
        assertEquals(matched.next.name, again.next.name);
        assertEquals(matched.previous.name, again.previous.name);
    }

    @Test
    void singleProfileWrapsToItself() {
        OptionSet options = options(1);
        Map<String, List<String>> tree = new LinkedHashMap<>();
        tree.put("ONLY", List.of("OPT_0=true"));
        ProfileSet set = ProfileSet.fromTree(tree, options);

        ProfileSet.ProfileResult matched = set.scan(options,
                new MutableOptionValues(options, Map.of("OPT_0", "true")));
        assertEquals("ONLY", matched.current.get().name);
        assertEquals("ONLY", matched.next.name);
        assertEquals("ONLY", matched.previous.name);
    }

    @Test
    void generatedSetsMatchDeclarationOrderOracle() {
        Random random = new Random(0x5CA1L);
        for (int trial = 0; trial < 300; trial++) {
            int optionCount = 1 + random.nextInt(5);
            OptionSet options = options(optionCount);
            int profileCount = 1 + random.nextInt(8);
            Map<String, List<String>> tree = new LinkedHashMap<>();
            List<String> declared = new ArrayList<>();
            for (int p = 0; p < profileCount; p++) {
                String name = "P" + p;
                declared.add(name);
                List<String> entries = new ArrayList<>();
                for (int o = 0; o < optionCount; o++) {
                    if (random.nextBoolean()) {
                        entries.add("OPT_" + o + "=" + random.nextBoolean());
                    }
                }
                tree.put(name, entries);
            }
            ProfileSet set = ProfileSet.fromTree(tree, options);

            for (int mask = 0; mask < (1 << optionCount); mask++) {
                Map<String, String> values = new LinkedHashMap<>();
                for (int o = 0; o < optionCount; o++) {
                    if ((mask & (1 << o)) != 0) {
                        values.put("OPT_" + o, "true");
                    }
                }
                ProfileSet.ProfileResult result = set.scan(options,
                        new MutableOptionValues(options, values));
                if (result.current.isPresent()) {
                    int i = declared.indexOf(result.current.get().name);
                    assertEquals(declared.get(Math.floorMod(i + 1, declared.size())),
                            result.next.name);
                    assertEquals(declared.get(Math.floorMod(i - 1, declared.size())),
                            result.previous.name);
                } else {
                    assertEquals(declared.get(0), result.next.name);
                    assertEquals(declared.get(declared.size() - 1), result.previous.name);
                }
            }
        }
    }
}
