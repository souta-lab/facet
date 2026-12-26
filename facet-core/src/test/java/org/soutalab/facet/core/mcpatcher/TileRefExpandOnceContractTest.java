package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * {@link TileRef#expand} parses each token once while counting the
 * budget total, instead of counting through {@code expandedSlotCount}
 * (trim bounds and a range parse per token) and then re-trimming,
 * re-checking the special tokens and re-parsing every range to emit
 * it, with the output list growing by doubling. The rulings are the
 * two-pass ones exactly: empty tokens contribute no slot, ranges emit
 * in both directions, a range over the per-token cap collapses to one
 * skip slot, special tokens keep their slot in any ASCII case, named
 * and path forms resolve as before, traversal degrades to skip, the
 * budget refusal keeps its exact wording and fires before any slot is
 * built, and nulls are named in the same order. Pack-load parsing,
 * below per-PR percentile resolution; no frame-time claim.
 */
class TileRefExpandOnceContractTest {

    private static final String DIR = "assets/minecraft/optifine/ctm/glass";
    private static final String ROOT = "assets/minecraft";

    private static TileRef sprite(String path) {
        return TileRef.sprite(path);
    }

    @Test
    void pinnedFormsKeepTheirRulings() {
        assertEquals(List.of(), TileRef.expand(List.of(), DIR, ROOT));
        assertEquals(List.of(), TileRef.expand(List.of("", "  ", "\t"), DIR, ROOT));
        assertEquals(List.of(
                sprite(DIR + "/8.png"), sprite(DIR + "/9.png"),
                sprite(DIR + "/10.png"), sprite(DIR + "/11.png")),
                TileRef.expand(List.of("8-11"), DIR, ROOT));
        assertEquals(List.of(
                sprite(DIR + "/3.png"), sprite(DIR + "/2.png"),
                sprite(DIR + "/1.png"), sprite(DIR + "/0.png"),
                sprite(DIR + "/-1.png")),
                TileRef.expand(List.of(" 3 - -1 "), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/5.png")),
                TileRef.expand(List.of("5"), DIR, ROOT));
        // Special tokens keep their slot, in any ASCII case.
        assertEquals(List.of(
                TileRef.SKIP_REF, TileRef.SKIP_REF, TileRef.SKIP_REF,
                TileRef.SKIP_REF, TileRef.DEFAULT_REF, TileRef.DEFAULT_REF),
                TileRef.expand(List.of("<skip>", "SKIP", "<null>", "Null",
                        "<default>", "DEFAULT"), DIR, ROOT));
        // A range over the per-token cap collapses to one skip slot;
        // exactly at the cap it still expands (counted, not emitted
        // here beyond its first slots via a bounded twin below).
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("0-65537"), DIR, ROOT));
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("65537-0"), DIR, ROOT));
        assertEquals(65_537L, TileRef.expandedSlotCount(List.of("0-65536")));
        // Named, path and prefixed forms resolve as before.
        assertEquals(List.of(sprite(DIR + "/glass.png")),
                TileRef.expand(List.of("glass"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/glass.PNG")),
                TileRef.expand(List.of("glass.PNG"), DIR, ROOT));
        assertEquals(List.of(sprite(ROOT + "/textures/blocks/glass.png")),
                TileRef.expand(List.of("textures/blocks/glass.png"), DIR, ROOT));
        assertEquals(List.of(sprite(ROOT + "/textures/blocks/glass.png")),
                TileRef.expand(List.of("textures\\blocks\\glass.png"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/glass.png")),
                TileRef.expand(List.of("./glass.png"), DIR, ROOT));
        assertEquals(List.of(sprite(ROOT + "/optifine/ctm/glass.png")),
                TileRef.expand(List.of("~/ctm/glass.png"), DIR, ROOT));
        assertEquals(List.of(sprite(ROOT + "/textures/glass.png")),
                TileRef.expand(List.of("/textures/glass.png"), DIR, ROOT));
        // Traversal degrades to a skip slot; unparseable indices are
        // named tiles.
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("../glass.png"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/+5.png"), sprite(DIR + "/-0.png"),
                sprite(DIR + "/1-2-3.png")),
                TileRef.expand(List.of("+5", "-0", "1-2-3"), DIR, ROOT));
        // Mixed list keeps slot order across every kind.
        assertEquals(List.of(
                sprite(DIR + "/glass.png"), TileRef.SKIP_REF,
                sprite(DIR + "/1.png"), sprite(DIR + "/2.png"),
                TileRef.DEFAULT_REF, sprite(DIR + "/pane.png")),
                TileRef.expand(List.of("glass", "<skip>", "1-2", "",
                        "default", "pane"), DIR, ROOT));
    }

    @Test
    void budgetRefusalWordingAndNullsUnchanged() {
        // 17 ranges at the per-token cap: 17 * 65537 = 1,114,129 slots.
        List<String> over = new ArrayList<>();
        for (int i = 0; i < 17; i++) {
            over.add("0-65536");
        }
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> TileRef.expand(over, DIR, ROOT));
        assertEquals("tiles= expands to 1114129 slots, exceeding the "
                + "per-rule budget of 1048576 slots", e.getMessage());
        assertEquals(e.getMessage(), TileRef.budgetRefusal("tiles", over));
        // Nulls are named in the same order as the two-pass form:
        // directories first, then the token table, then its elements.
        assertEquals("propertiesDir", assertThrows(NullPointerException.class,
                () -> TileRef.expand(List.of("5"), null, ROOT)).getMessage());
        assertEquals("assetsRoot", assertThrows(NullPointerException.class,
                () -> TileRef.expand(List.of("5"), DIR, null)).getMessage());
        assertEquals("tokens", assertThrows(NullPointerException.class,
                () -> TileRef.expand(null, DIR, ROOT)).getMessage());
        List<String> withNull = new ArrayList<>(List.of("0-65536", "5"));
        withNull.add(null);
        assertEquals("tokens element", assertThrows(NullPointerException.class,
                () -> TileRef.expand(withNull, DIR, ROOT)).getMessage());
    }

    @Test
    void randomizedTokensMatchTwoPassOracle() {
        String[] pool = {
                "", "  ", "5", "0", "-3", "1-4", "4-1", "-2-2", "2--2",
                " 7 - 9 ", "<skip>", "skip", "SKIP", "<null>", "null",
                "<default>", "default", "glass", "pane.png", "glass.PNG",
                "+5", "-0", "1-2-3", "textures/blocks/glass.png",
                "./glass.png", "~/ctm/glass.png", "/textures/glass.png",
                "../glass.png", "0-70000", "70000-0", "0005", "3-",
                "textures\\blocks\\glass.png",
        };
        Random random = new Random(0x71E5L);
        for (int trial = 0; trial < 800; trial++) {
            int n = random.nextInt(9);
            List<String> tokens = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                tokens.add(pool[random.nextInt(pool.length)]);
            }
            List<TileRef> expected = oracle(tokens);
            List<TileRef> actual = TileRef.expand(tokens, DIR, ROOT);
            assertEquals(expected, actual, () -> "tokens=" + tokens);
            assertEquals(TileRef.expandedSlotCount(tokens), actual.size(),
                    () -> "count tokens=" + tokens);
            assertTrue(actual.size() <= TileRef.MAX_EXPANDED_SLOTS);
        }
    }

    /**
     * The two-pass ruling re-derived for the pool above: count first
     * (empty none, in-cap range its span, anything else one), then
     * emit in slot order. Only the pool's forms are re-derived.
     */
    private static List<TileRef> oracle(List<String> tokens) {
        List<TileRef> out = new ArrayList<>();
        for (String raw : tokens) {
            String t = raw.trim();
            if (t.isEmpty()) {
                continue;
            }
            String lower = t.toLowerCase(java.util.Locale.ROOT);
            if (lower.equals("<skip>") || lower.equals("skip")
                    || lower.equals("<null>") || lower.equals("null")) {
                out.add(TileRef.SKIP_REF);
                continue;
            }
            if (lower.equals("<default>") || lower.equals("default")) {
                out.add(TileRef.DEFAULT_REF);
                continue;
            }
            int[] range = oracleRange(t);
            if (range != null && Math.abs((long) range[1] - range[0]) > 65_536L) {
                out.add(TileRef.SKIP_REF);
                continue;
            }
            if (range != null) {
                int step = range[1] >= range[0] ? 1 : -1;
                for (int v = range[0]; ; v += step) {
                    out.add(sprite(DIR + "/" + v + ".png"));
                    if (v == range[1]) {
                        break;
                    }
                }
                continue;
            }
            out.add(oracleNamed(t));
        }
        return out;
    }

    private static int[] oracleRange(String t) {
        int dash = t.indexOf('-', 1);
        try {
            if (dash > 0) {
                return new int[]{oracleIndex(t.substring(0, dash).trim()),
                        oracleIndex(t.substring(dash + 1).trim())};
            }
            int single = oracleIndex(t);
            return new int[]{single, single};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int oracleIndex(String s) {
        if (s.startsWith("+") || s.equals("-0") || s.matches("-0+")) {
            throw new NumberFormatException(s);
        }
        return Integer.parseInt(s);
    }

    private static TileRef oracleNamed(String t) {
        String folded = t.replace('\\', '/');
        String resolved;
        if (folded.startsWith("./")) {
            String rest = folded;
            while (rest.startsWith("./")) {
                rest = rest.substring(2);
            }
            resolved = DIR + "/" + rest;
        } else if (folded.startsWith("~/")) {
            resolved = ROOT + "/optifine/" + folded.substring(2);
        } else if (folded.startsWith("/")) {
            resolved = ROOT + "/" + folded.replaceFirst("^/+", "");
        } else if (folded.contains("/")) {
            resolved = ROOT + "/" + folded;
        } else {
            resolved = DIR + "/" + folded
                    + (folded.toLowerCase(java.util.Locale.ROOT).endsWith(".png")
                            ? "" : ".png");
        }
        for (String segment : resolved.split("/")) {
            if (segment.equals("..")) {
                return TileRef.SKIP_REF;
            }
        }
        return sprite(resolved);
    }
}
