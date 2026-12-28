package org.soutalab.facet.core.mcpatcher;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Second-round perf seat 358 (under #1822): expand keeps each parsed
 * token as one pair in a single int[2 * count] -- the named form's
 * trim bounds or the range form's ends, never both -- the special
 * tokens dispatch on length before the one folded compare that can
 * match, the range parse reports refusal in a packed return instead
 * of throwing, and the finished list is handed out as an
 * unmodifiable view of the exact-size list built here rather than a
 * second copy. The pair encoding's edge is that a named token after
 * a range (and the reverse) must still read its own bounds/ends,
 * and a range whose second end refuses must leave the token named
 * with its bounds intact.
 */
class TileRefPackedPairContractTest {

    private static final String DIR = "assets/minecraft/optifine/ctm/glass";
    private static final String ROOT = "assets/minecraft";

    private static TileRef sprite(String path) {
        return TileRef.sprite(path);
    }

    @Test
    void packedPairReadsNamedAndRangeTokensInAnyOrder() {
        assertEquals(List.of(
                sprite(DIR + "/1.png"), sprite(DIR + "/2.png"),
                sprite(DIR + "/glass.png"),
                sprite(DIR + "/5.png"), sprite(DIR + "/4.png"),
                sprite(DIR + "/stone.png")),
                TileRef.expand(List.of("1-2", " glass ", "5-4", "stone"),
                        DIR, ROOT));
        // A refused second end leaves the token named, bounds intact;
        // a refused first end likewise.
        assertEquals(List.of(sprite(DIR + "/1-glass.png"),
                sprite(DIR + "/glass-2.png")),
                TileRef.expand(List.of("1-glass", "glass-2"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/2147483647.png")),
                TileRef.expand(List.of("2147483647"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/-2147483648.png")),
                TileRef.expand(List.of("-2147483648"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/2147483648.png")),
                TileRef.expand(List.of("2147483648"), DIR, ROOT));
        assertEquals(List.of(sprite(DIR + "/+5.png"), sprite(DIR + "/-0.png")),
                TileRef.expand(List.of("+5", "-0"), DIR, ROOT));
        assertEquals(List.of(TileRef.SKIP_REF),
                TileRef.expand(List.of("0-65537"), DIR, ROOT));
        assertEquals(List.of(), TileRef.expand(List.of(), DIR, ROOT));
        assertEquals(List.of(), TileRef.expand(List.of("", "  "), DIR, ROOT));
    }

    @Test
    void specialTokensDispatchByLengthAndKeepAsciiRuling() {
        assertEquals(List.of(
                TileRef.SKIP_REF, TileRef.SKIP_REF, TileRef.SKIP_REF,
                TileRef.SKIP_REF, TileRef.DEFAULT_REF, TileRef.DEFAULT_REF),
                TileRef.expand(List.of("<skip>", "SKIP", "<null>", "Null",
                        "<default>", "DEFAULT"), DIR, ROOT));
        // Near-miss lengths and spellings stay named tiles.
        assertEquals(List.of(
                sprite(DIR + "/skipx.png"), sprite(DIR + "/<skip.png"),
                sprite(DIR + "/defaultx.png"), sprite(DIR + "/<default.png"),
                sprite(DIR + "/nul.png"), sprite(DIR + "/defaults.png")),
                TileRef.expand(List.of("skipx", "<skip", "defaultx",
                        "<default", "nul", "defaults"), DIR, ROOT));
        // Unicode lookalikes are named tiles, not special slots:
        // long-s and dotless-i do not fold under the ASCII ruling.
        assertEquals(List.of(sprite(DIR + "/ſkip.png"),
                sprite(DIR + "/skıp.png")),
                TileRef.expand(List.of("ſkip", "skıp"), DIR, ROOT));
    }

    @Test
    void expandedListStaysUnmodifiableAndCountsAgree() {
        List<TileRef> refs = TileRef.expand(
                List.of("glass", "<skip>", "1-2"), DIR, ROOT);
        assertThrows(UnsupportedOperationException.class,
                () -> refs.add(TileRef.SKIP_REF));
        assertThrows(UnsupportedOperationException.class,
                () -> refs.remove(0));
        assertEquals(4, TileRef.expandedSlotCount(
                List.of("glass", "<skip>", "1-2")));
        assertEquals(1, TileRef.expandedSlotCount(List.of("0-65537")));
        assertEquals(1, TileRef.expandedSlotCount(List.of("bogus-3")));
        assertEquals(0, TileRef.expandedSlotCount(List.of("", "  ")));
    }

    @Test
    void budgetAndNullRefusalsUnchanged() {
        List<String> over = List.of("0-65536", "0-65536", "0-65536",
                "0-65536", "0-65536", "0-65536", "0-65536", "0-65536",
                "0-65536", "0-65536", "0-65536", "0-65536", "0-65536",
                "0-65536", "0-65536", "0-65536", "0");
        IllegalArgumentException refusal = assertThrows(
                IllegalArgumentException.class,
                () -> TileRef.expand(over, DIR, ROOT));
        assertEquals(TileRef.budgetRefusal("tiles", over),
                refusal.getMessage());
        assertThrows(NullPointerException.class,
                () -> TileRef.expand(null, DIR, ROOT));
        assertThrows(NullPointerException.class,
                () -> TileRef.expand(Arrays.asList("glass", null), DIR, ROOT));
        assertThrows(NullPointerException.class,
                () -> TileRef.expand(List.of("glass"), null, ROOT));
        assertThrows(NullPointerException.class,
                () -> TileRef.expandedSlotCount(null));
    }
}
