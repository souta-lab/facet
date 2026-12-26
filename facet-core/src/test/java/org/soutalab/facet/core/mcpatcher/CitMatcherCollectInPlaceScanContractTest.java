package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * The {@code nbt.<path>} walk copied every segment out of the path
 * before recognising it, including list segments ({@code count},
 * {@code *}, a plain index) that only need scanning — once per
 * armor layer per entity per frame for a matching rule. List
 * segments are now scanned in place on their bounds; a compound
 * segment still copies, because the lookup needs it as a key.
 * Rulings are unchanged: {@code count} in any ASCII case, plain
 * digits only (no {@code +0}/{@code -0}), leading zeros land,
 * an overflowing index matches nothing, and a {@code COUNT} key
 * on a compound stays a literal lookup.
 */
class CitMatcherCollectInPlaceScanContractTest {

    private static final Map<String, Object> NBT = Map.of(
            "display", Map.of("Name", "Sword"),
            "COUNT", "literal",
            "ench", List.of(
                    Map.of("id", "sharpness", "lvl", 5),
                    Map.of("id", "unbreaking", "lvl", 3)),
            "tags", List.of("a", "b", "c"));

    @Test
    void listSegmentsKeepTheirRulings() {
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "tags.count", "3"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "tags.COUNT", "3"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "tags.CoUnT", "3"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "COUNT", "literal"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "tags.*", "b"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "ench.*.id", "unbreaking"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "tags.0", "a"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "tags.02", "c"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "ench.1.lvl", "3"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.3", "c"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.+1", "b"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.-0", "a"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.2147483648", "a"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.99999999999999999999", "a"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.1x", "b"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.", "a"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.coun", "3"));
        assertFalse(CitMatcher.nbtConditionMatches(NBT, "tags.countx", "3"));
        assertTrue(CitMatcher.nbtConditionMatches(NBT, "display.Name", "Sword"));
    }

    /** The pre-change copying walk, as the oracle. */
    private static void oracleCollect(Object node, String path, int pos, List<Object> out) {
        if (pos > path.length()) {
            if (node != null) {
                out.add(node);
            }
            return;
        }
        if (node == null) {
            return;
        }
        int dot = path.indexOf('.', pos);
        String part = dot < 0 ? path.substring(pos) : path.substring(pos, dot);
        int next = dot < 0 ? path.length() + 1 : dot + 1;
        if (node instanceof Map<?, ?> map) {
            oracleCollect(map.get(part), path, next, out);
        } else if (node instanceof List<?> list) {
            if (part.equalsIgnoreCase("count")
                    && part.chars().allMatch(c -> c < 128)) {
                oracleCollect(list.size(), path, next, out);
            } else if (part.equals("*")) {
                for (Object element : list) {
                    oracleCollect(element, path, next, out);
                }
            } else if (!part.isEmpty()
                    && part.chars().allMatch(c -> c >= '0' && c <= '9')) {
                try {
                    int index = Integer.parseInt(part);
                    if (index >= 0 && index < list.size()) {
                        oracleCollect(list.get(index), path, next, out);
                    }
                } catch (NumberFormatException ignored) {
                    // matches nothing
                }
            }
        }
    }

    @Test
    void randomizedPathsMatchTheCopyingOracle() {
        String[] segments = {"display", "Name", "COUNT", "count", "CoUnT", "ench", "tags",
                "*", "0", "1", "2", "02", "3", "+1", "-0", "", "id", "lvl", "x",
                "2147483647", "2147483648", "00000000000000000002"};
        String[] wants = {"a", "b", "c", "3", "2", "5", "Sword", "literal", "sharpness"};
        Random random = new Random(353);
        for (int i = 0; i < 800; i++) {
            int depth = 1 + random.nextInt(3);
            StringBuilder path = new StringBuilder(segments[random.nextInt(segments.length)]);
            for (int d = 1; d < depth; d++) {
                path.append('.').append(segments[random.nextInt(segments.length)]);
            }
            String want = wants[random.nextInt(wants.length)];
            List<Object> values = new ArrayList<>();
            oracleCollect(NBT, path.toString(), 0, values);
            boolean expected = values.stream().anyMatch(v -> String.valueOf(v).equals(want));
            assertEquals(expected,
                    CitMatcher.nbtConditionMatches(NBT, path.toString(), want),
                    path + " = " + want);
        }
    }
}
