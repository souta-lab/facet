package org.soutalab.facet.shader.shaderpack.materialmap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import org.junit.jupiter.api.Test;

/**
 * State and metadata segments of a block entry are scanned in place:
 * the comma fields used to be split into a field array plus a
 * substring per property, and each key/value substring was copied
 * again by {@code asciiLower} whenever it folded, for every state
 * segment of every entry in a pack's block.properties. The retained
 * key, value and alternate are now copied out once from their span,
 * and metadata ids are read off the segment. Rulings unchanged:
 * trailing and empty comma fields still refuse, alternates fold
 * ASCII case like the first value, a Kelvin-sign spelling stays
 * distinct, repeated properties refuse, and metadata overflow
 * refuses exactly as {@code Integer.parseInt} ruled.
 */
class PropertiesTokenizerStateSpanScanContractTest {

    @Test
    void pinnedStateAndMetaSegmentsParseAsBefore() {
        assertEquals(Map.of("facing", "north,south", "hinge", "right"),
                PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:oak_door:FACING=NORTH,South:hinge=right")
                        .stateProperties());
        assertEquals(Map.of("type", "dar\u212aoak"),
                PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:leaves:type=dar\u212aoak").stateProperties());
        assertEquals(Map.of("persistent", "false"),
                PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:leaves:Persistent=False").stateProperties());
        assertEquals(Set.of(0, 1, 12, Integer.MAX_VALUE),
                PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:stone:0,1,00012,2147483647").metas());
        assertEquals(Set.of(-1, Integer.MIN_VALUE),
                PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:stone:-1,-2147483648").metas());
        assertThrows(IllegalArgumentException.class,
                () -> PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:oak_door:facing=north,"));
        assertThrows(IllegalArgumentException.class,
                () -> PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:oak_door:facing=north,,south"));
        assertThrows(IllegalArgumentException.class,
                () -> PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:oak_door:facing=north:facing=south"));
        assertThrows(IllegalArgumentException.class,
                () -> PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:stone:1,"));
        assertThrows(IllegalArgumentException.class,
                () -> PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:stone:2147483648"));
        assertThrows(IllegalArgumentException.class,
                () -> PropertiesTokenizer.parseBlockIdentifier(
                        "minecraft:stone:-0"));
    }

    @Test
    void generatedSegmentsMatchPreChangeSplitReading() {
        String[] tokens = {
                "facing=north", "FACING=NORTH", "south", "SOUTH",
                "hinge=right", "facing=south", "=x", "k=", "k", "",
                "0", "1", "-1", "-0", "+1", "2147483647",
                "2147483648", "-2147483648", "-2147483649", "00012",
                "999999999999", "type=dar\u212aoak",
                "Persistent=False", "a=b=c", "facing=north=west",
                "0000000000000001", "x", "X=Y",
        };
        Random random = new Random(0x5eedL);
        int checked = 0;
        for (int i = 0; i < 4000; i++) {
            List<String> segments = new ArrayList<>();
            int segmentCount = 1 + random.nextInt(2);
            for (int seg = 0; seg < segmentCount; seg++) {
                int fieldCount = 1 + random.nextInt(3);
                StringBuilder segment = new StringBuilder();
                for (int field = 0; field < fieldCount; field++) {
                    if (field > 0) {
                        segment.append(',');
                    }
                    segment.append(tokens[random.nextInt(tokens.length)]);
                }
                if (segment.length() == 0) {
                    segment.append('x');
                }
                segments.add(segment.toString());
            }
            String entry = "minecraft:stone:" + String.join(":", segments);
            assertEquals(oracle(entry, segments), outcome(entry), entry);
            checked++;
        }
        assertEquals(4000, checked);
    }

    private static String outcome(String entry) {
        try {
            PropertiesTokenizer.ParsedBlockIdentifier parsed =
                    PropertiesTokenizer.parseBlockIdentifier(entry);
            return "ok " + new java.util.TreeSet<>(parsed.metas()) + " " + parsed.stateProperties();
        } catch (IllegalArgumentException e) {
            return "refuse " + e.getMessage();
        }
    }

    /** The pre-change reading: splitLiteral fields, substring copies. */
    private static String oracle(String entry, List<String> segments) {
        Set<Integer> metas = new HashSet<>();
        Map<String, String> stateProperties = new LinkedHashMap<>();
        try {
            for (String segment : segments) {
                if (segment.contains("=")) {
                    String lastKey = null;
                    for (String property : segment.split(",", -1)) {
                        int separator = property.indexOf('=');
                        if (separator < 0 && lastKey != null
                                && !property.isEmpty()) {
                            stateProperties.merge(lastKey,
                                    asciiLower(property),
                                    (values, alternate) ->
                                            values + "," + alternate);
                            continue;
                        }
                        if (separator <= 0
                                || separator >= property.length() - 1) {
                            throw new IllegalArgumentException(
                                    "Malformed state property '" + property
                                    + "' in block entry '" + entry
                                    + "'. Expected key=value.");
                        }
                        lastKey = asciiLower(
                                property.substring(0, separator));
                        if (stateProperties.containsKey(lastKey)) {
                            throw new IllegalArgumentException(
                                    "Malformed state property '" + property
                                    + "' in block entry '" + entry
                                    + "'. Property '" + lastKey
                                    + "' is repeated; list alternate values"
                                    + " with commas.");
                        }
                        stateProperties.put(lastKey, asciiLower(
                                property.substring(separator + 1)));
                    }
                } else {
                    for (String metaPart : segment.split(",", -1)) {
                        try {
                            metas.add(parsePlainMeta(metaPart));
                        } catch (NumberFormatException e) {
                            throw new IllegalArgumentException(
                                    "Malformed metadata '" + metaPart
                                    + "' in block entry '" + entry
                                    + "'. Metadata ids must be a comma"
                                    + " separated list of integers.", e);
                        }
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            return "refuse " + e.getMessage();
        }
        return "ok " + new java.util.TreeSet<>(metas) + " " + stateProperties;
    }

    private static String asciiLower(String value) {
        StringBuilder out = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (out == null) {
                    out = new StringBuilder(value);
                }
                out.setCharAt(i, (char) (c + ('a' - 'A')));
            }
        }
        return out == null ? value : out.toString();
    }

    private static int parsePlainMeta(String text) {
        int start = text.startsWith("-") ? 1 : 0;
        if (start == text.length()) {
            throw new NumberFormatException(text);
        }
        boolean nonZero = false;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(text);
            }
            nonZero |= c != '0';
        }
        if (start == 1 && !nonZero) {
            throw new NumberFormatException(text);
        }
        return Integer.parseInt(text);
    }
}
