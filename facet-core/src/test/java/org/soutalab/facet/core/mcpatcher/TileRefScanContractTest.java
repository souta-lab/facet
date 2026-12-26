package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * {@link TileRef}'s numeric-token scan runs on bounds in place instead
 * of substring copies per range end, a re-trim of each copy, and a
 * second digit walk in {@code Integer.parseInt}. The rulings are the
 * pre-change ones exactly - the copying form below is the oracle -
 * including plus-signed and signed-zero refusal, overflow refusal,
 * {@code -2147483648} landing, ASCII-only pads and digits, and the
 * span cap. Load-time rule parsing, below per-PR percentile
 * resolution; no frame-time claim.
 */
class TileRefScanContractTest {

    private static final String DIR = "assets/minecraft/optifine/ctm/glass";
    private static final String ROOT = "assets/minecraft";

    @Test
    void pinnedFormsKeepTheirRulings() {
        assertEquals(DIR + "/5.png", onlyPath("5"));
        assertEquals(DIR + "/0.png", onlyPath("0"));
        assertEquals(DIR + "/-5.png", onlyPath("-5"));
        assertEquals(DIR + "/5.png", onlyPath("00000000000000000005"));
        assertEquals(DIR + "/-5.png", onlyPath("-0005"));
        assertEquals(DIR + "/2147483647.png", onlyPath("2147483647"));
        assertEquals(DIR + "/-2147483648.png", onlyPath("-2147483648"));
        // Refused indices degrade to the named tile, as before.
        assertEquals(DIR + "/+5.png", onlyPath("+5"));
        assertEquals(DIR + "/-0.png", onlyPath("-0"));
        assertEquals(DIR + "/-00.png", onlyPath("-00"));
        assertEquals(DIR + "/2147483648.png", onlyPath("2147483648"));
        assertEquals(DIR + "/-2147483649.png", onlyPath("-2147483649"));
        assertEquals(DIR + "/99999999999999999999.png",
                onlyPath("99999999999999999999"));
        assertEquals(DIR + "/-.png", onlyPath("-"));
        assertEquals(DIR + "/3-.png", onlyPath("3-"));
        assertEquals(DIR + "/1-2-3.png", onlyPath("1-2-3"));
        assertEquals(DIR + "/+1-+3.png", onlyPath("+1-+3"));
        assertEquals(DIR + "/0-+3.png", onlyPath("0-+3"));
        assertEquals(DIR + "/-00-5.png", onlyPath("-00-5"));
        // ASCII pads around and inside the token trim; a non-breaking
        // space and a Unicode digit do not.
        assertEquals(3L, TileRef.expandedSlotCount(List.of(" 1 - 3 ")));
        assertEquals(3L, TileRef.expandedSlotCount(List.of("\t1\t-\t3\t")));
        assertEquals(3L, TileRef.expandedSlotCount(List.of("\u000B1\f-\u000B3\f")));
        assertEquals(1L, TileRef.expandedSlotCount(List.of("\u00A05")));
        assertEquals(1L, TileRef.expandedSlotCount(List.of("\u0665")));
        assertEquals(0L, TileRef.expandedSlotCount(List.of("", "  ", "\t")));
        assertEquals(List.of(), TileRef.expand(List.of("", "  "), DIR, ROOT));
        // Ranges: ascending, descending, negative ends, span cap.
        assertEquals(4L, TileRef.expandedSlotCount(List.of("0-3")));
        assertEquals(4L, TileRef.expandedSlotCount(List.of("3-0")));
        assertEquals(5L, TileRef.expandedSlotCount(List.of("-5--1")));
        assertEquals(4L, TileRef.expandedSlotCount(List.of("1--2")));
        assertEquals(DIR + "/1.png",
                TileRef.expand(List.of("1--2"), DIR, ROOT).get(0).path());
        assertEquals(DIR + "/-2.png",
                TileRef.expand(List.of("1--2"), DIR, ROOT).get(3).path());
        assertEquals(65_537L, TileRef.expandedSlotCount(List.of("0-65536")));
        assertEquals(1L, TileRef.expandedSlotCount(List.of("0-65537")));
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("0-65537"), DIR, ROOT));
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("<SKIP>"), DIR, ROOT));
        assertEquals(DIR + "/glass.png", onlyPath("glass"));
    }

    @Test
    void randomizedTokensMatchCopyingOracle() {
        String[] pieces = {"0", "1", "5", "9", "00", "2147483647",
                "2147483648", "-2147483648", "-", "+", " ", "\t", "\u000B",
                "\u00A0", "a", "glass", "<skip>", ".", "/", "\\", "\u0665",
                "\u017Fkip", "65536", "65537", "0007"};
        Random random = new Random(0x71E5L);
        for (int run = 0; run < 800; run++) {
            List<String> tokens = new ArrayList<>();
            int count = 1 + random.nextInt(4);
            for (int i = 0; i < count; i++) {
                StringBuilder token = new StringBuilder();
                int parts = 1 + random.nextInt(4);
                for (int j = 0; j < parts; j++) {
                    token.append(pieces[random.nextInt(pieces.length)]);
                }
                tokens.add(token.toString());
            }
            assertEquals(oracleCount(tokens),
                    TileRef.expandedSlotCount(tokens), tokens.toString());
            if (oracleCount(tokens) <= 200) {
                assertEquals(oracleExpand(tokens),
                        TileRef.expand(tokens, DIR, ROOT), tokens.toString());
            }
        }
    }

    private static String onlyPath(String token) {
        return TileRef.expand(List.of(token), DIR, ROOT).get(0).path();
    }

    // ---- Pre-change copying form, as oracle. ----

    private static int[] oracleNumericRange(String t) {
        int dash = t.indexOf('-', 1);
        try {
            if (dash > 0) {
                return new int[]{
                        TileRange.parseTileIndex(
                                TileRange.asciiTrim(t.substring(0, dash))),
                        TileRange.parseTileIndex(
                                TileRange.asciiTrim(t.substring(dash + 1)))};
            }
            int single = TileRange.parseTileIndex(t);
            return new int[]{single, single};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static long oracleCount(List<String> tokens) {
        long total = 0;
        for (String raw : tokens) {
            String s = TileRange.asciiTrim(raw);
            if (s.isEmpty()) {
                continue;
            }
            int[] range = oracleNumericRange(s);
            if (range != null
                    && Math.abs((long) range[1] - (long) range[0]) <= 65_536L) {
                total += Math.abs((long) range[1] - (long) range[0]) + 1;
            } else {
                total += 1;
            }
        }
        return total;
    }

    private static List<TileRef> oracleExpand(List<String> tokens) {
        // Only the numeric/special/empty classification is re-derived;
        // named-tile path resolution is unchanged production code, so
        // a named token's expected ref is taken from a one-token
        // expand of a token the oracle also rules named.
        List<TileRef> out = new ArrayList<>();
        for (String raw : tokens) {
            String t = TileRange.asciiTrim(raw).replace('\\', '/');
            if (t.isEmpty()) {
                continue;
            }
            if (asciiEqualsIgnoreCase("<skip>", t)
                    || asciiEqualsIgnoreCase("skip", t)
                    || asciiEqualsIgnoreCase("<null>", t)
                    || asciiEqualsIgnoreCase("null", t)) {
                out.add(TileRef.SKIP_REF);
                continue;
            }
            if (asciiEqualsIgnoreCase("<default>", t)
                    || asciiEqualsIgnoreCase("default", t)) {
                out.add(TileRef.DEFAULT_REF);
                continue;
            }
            int[] range = oracleNumericRange(t);
            if (range != null
                    && Math.abs((long) range[1] - (long) range[0]) > 65_536L) {
                out.add(TileRef.SKIP_REF);
                continue;
            }
            if (range != null) {
                int step = range[1] >= range[0] ? 1 : -1;
                for (int n = range[0]; ; n += step) {
                    out.add(TileRef.sprite(DIR + "/" + n + ".png"));
                    if (n == range[1]) {
                        break;
                    }
                }
                continue;
            }
            out.addAll(TileRef.expand(List.of(raw), DIR, ROOT));
        }
        return out;
    }

    private static boolean asciiEqualsIgnoreCase(String expected, String value) {
        if (expected.length() != value.length()) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a += 'a' - 'A';
            }
            if (b >= 'A' && b <= 'Z') {
                b += 'a' - 'A';
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }
}
