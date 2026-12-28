package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The {@code tiles=} list grammar shared by CTM and CIT: single indices,
 * {@code a-b} ranges, and the two non-tile tokens {@code <skip>} and
 * {@code <null>}, which keep their slot (so neighbour-position arithmetic
 * stays aligned) but resolve to {@link #SKIP}.
 */
public final class TileRange {

    public static final int SKIP = -1;

    /** The widest closed {@code a-b} range {@link #expand} will expand; a wider one is SKIP. */
    public static final long MAX_RANGE_SPAN = 65_536L;

    /**
     * Total expanded-slot budget per rule (issue #2773 ruling): 16x the
     * per-token cap. Individually legal tokens repeated without bound
     * ({@code tiles=0-65536} x2000 is ~131M slots) are a hostile-or-
     * accidental pack OOM in the parser; exceeding the budget refuses
     * the rule whole, fail-closed and named. A single named constant so
     * the interval-representation design can retire it cleanly.
     */
    public static final long MAX_EXPANDED_SLOTS = 1_048_576L;

    /**
     * How many slots {@code tokens} would expand to, counted without
     * expanding: a range inside the per-token cap contributes its span
     * plus one, every other token (single, skip/null, unparseable, or a
     * range wider than the cap collapsing to one SKIP) contributes one.
     */
    public static long expandedSlotCount(List<String> tokens) {
        Objects.requireNonNull(tokens, "tokens");
        long total = 0;
        for (String token : tokens) {
            Objects.requireNonNull(token, "token");
            int start = trimStart(token, 0, token.length());
            int end = trimEnd(token, start, token.length());
            int dash = dashIndex(token, start, end);
            long contribution = 1;
            if (dash > start) {
                long a = parseTileIndexPacked(token,
                        trimStart(token, start, dash), trimEnd(token, start, dash));
                long b = parseTileIndexPacked(token,
                        trimStart(token, dash + 1, end), trimEnd(token, dash + 1, end));
                if ((a >>> 32) != 0 && (b >>> 32) != 0) {
                    long span = Math.abs((long) (int) b - (long) (int) a);
                    contribution = span > MAX_RANGE_SPAN ? 1 : span + 1;
                }
            }
            total += contribution;
        }
        return total;
    }

    /**
     * The named budget refusal for {@code key}'s tokens, or {@code null}
     * when the expansion fits {@link #MAX_EXPANDED_SLOTS}.
     */
    public static String budgetRefusal(String key, List<String> tokens) {
        long count = expandedSlotCount(tokens);
        if (count <= MAX_EXPANDED_SLOTS) {
            return null;
        }
        return key + "= expands to " + count + " slots, exceeding the per-rule budget of "
                + MAX_EXPANDED_SLOTS + " slots";
    }

    private TileRange() {
    }

    /**
     * Expands a token list into slot values; unparseable tokens become SKIP.
     * Fails closed with the named budget diagnostic when the total
     * expansion exceeds {@link #MAX_EXPANDED_SLOTS}, before allocating it.
     */
    public static List<Integer> expand(List<String> tokens) {
        // Perf seat 380 (under #1822): expand used to parse every
        // range token twice -- once in budgetRefusal's slot count and
        // again to emit it -- and let the output list grow by
        // doubling, copying its backing array on the way to as many
        // as MAX_EXPANDED_SLOTS slots. Each token is parsed once
        // while the same total is counted, the budget refusal fires
        // with the same wording before anything is emitted, and the
        // output is presized to that total.
        // Second-round seat 347: the parsed tokens were kept in three
        // parallel arrays (kind byte[], first int[], second int[])
        // and every unparseable token paid a NumberFormatException
        // with its substring message, thrown and caught here. One
        // int[2 * count] now holds each token as a pair: a range
        // keeps its two ends, a single index repeats itself, and
        // skip/null/unparseable/too-wide all keep the SKIP pair, so
        // emitting needs no kind at all (a pair with equal ends is
        // one slot either way). The index parse reports refusal in
        // its packed return instead of throwing on this path.
        // expandedSlotCount/budgetRefusal keep their own counting
        // pass for callers that only need the count.
        Objects.requireNonNull(tokens, "tokens");
        int count = tokens.size();
        int[] pair = new int[count * 2];
        long total = 0;
        for (int t = 0; t < count; t++) {
            String token = tokens.get(t);
            Objects.requireNonNull(token, "token");
            pair[2 * t] = SKIP;
            pair[2 * t + 1] = SKIP;
            int start = trimStart(token, 0, token.length());
            int end = trimEnd(token, start, token.length());
            // Any case, matching TileRef: <SKIP> is the slot marker, not
            // an unparseable token that merely happens to degrade to SKIP.
            if (isSpecialToken(token, start, end)) {
                total++;
                continue;
            }
            int dash = dashIndex(token, start, end);
            if (dash > start) {
                long a = parseTileIndexPacked(token,
                        trimStart(token, start, dash), trimEnd(token, start, dash));
                long b = parseTileIndexPacked(token,
                        trimStart(token, dash + 1, end), trimEnd(token, dash + 1, end));
                if ((a >>> 32) != 0 && (b >>> 32) != 0) {
                    long span = Math.abs((long) (int) b - (long) (int) a);
                    if (span <= MAX_RANGE_SPAN) {
                        pair[2 * t] = (int) a;
                        pair[2 * t + 1] = (int) b;
                        total += span + 1;
                        continue;
                    }
                }
                total++;
                continue;
            }
            long value = parseTileIndexPacked(token, start, end);
            if ((value >>> 32) != 0) {
                pair[2 * t] = (int) value;
                pair[2 * t + 1] = (int) value;
            }
            total++;
        }
        if (total > MAX_EXPANDED_SLOTS) {
            throw new IllegalArgumentException("tiles= expands to " + total
                    + " slots, exceeding the per-rule budget of "
                    + MAX_EXPANDED_SLOTS + " slots");
        }
        List<Integer> out = new ArrayList<>((int) total);
        for (int t = 0; t < count; t++) {
            int a = pair[2 * t];
            int b = pair[2 * t + 1];
            if (b >= a) {
                for (long i = a; i <= b; i++) {
                    out.add((int) i);
                }
            } else {
                for (long i = a; i >= b; i--) {
                    out.add((int) i);
                }
            }
        }
        return out;
    }

    /**
     * One tile index: plain digits, with a leading {@code -} only
     * before a non-zero value. {@link Integer#parseInt} alone would
     * also accept a leading {@code +} (and signed zero), landing
     * {@code tiles=+5} / {@code -0} as the plain form even though
     * the grammar writes plain digits; those spellings are garbled
     * and degrade like any other unparseable token. Shared with
     * {@link TileRef}'s numeric-range seat so both expansion sites
     * agree on which tokens are numeric.
     */
    static int parseTileIndex(String s) {
        return parseTileIndex(s, 0, s.length());
    }

    /**
     * {@link #parseTileIndex(String)} over {@code s[start, end)} in
     * place: the trimmed token and each range end used to be copied
     * with {@code substring}, re-trimmed into another copy, walked
     * for the digit check, then walked again by
     * {@link Integer#parseInt}. The bounds scan once, accumulating
     * negatively so {@code -2147483648} lands and overflow refuses
     * exactly as {@code parseInt} ruled. Refusal is reported in the
     * packed return -- {@code (1L << 32) | (value & 0xffffffffL)}
     * when the token lands, {@code 0} when it refuses -- so the
     * expand/count paths pay no exception for an unparseable token;
     * the throwing entry below keeps the refusal message naming the
     * trimmed token for {@link TileRef}'s seat.
     */
    private static long parseTileIndexPacked(String s, int start, int end) {
        boolean negative = start < end && s.charAt(start) == '-';
        int i = negative ? start + 1 : start;
        if (i == end) {
            return 0;
        }
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int multmin = limit / 10;
        int result = 0;
        boolean nonZero = false;
        for (; i < end; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return 0;
            }
            int digit = c - '0';
            nonZero |= digit != 0;
            if (result < multmin) {
                return 0;
            }
            result *= 10;
            if (result < limit + digit) {
                return 0;
            }
            result -= digit;
        }
        if (negative && !nonZero) {
            return 0;
        }
        int value = negative ? result : -result;
        return (1L << 32) | (value & 0xffffffffL);
    }

    private static int parseTileIndex(String s, int start, int end) {
        long packed = parseTileIndexPacked(s, start, end);
        if ((packed >>> 32) == 0) {
            throw new NumberFormatException(s.substring(start, end));
        }
        return (int) packed;
    }

    /** First {@code '-'} after the token's first character, or -1. */
    private static int dashIndex(String s, int start, int end) {
        for (int i = start + 1; i < end; i++) {
            if (s.charAt(i) == '-') {
                return i;
            }
        }
        return -1;
    }

    private static boolean isSpecialToken(String s, int start, int end) {
        int length = end - start;
        if (length == 6) {
            return s.regionMatches(true, start, "<skip>", 0, 6)
                    || s.regionMatches(true, start, "<null>", 0, 6);
        }
        if (length == 4) {
            return s.regionMatches(true, start, "skip", 0, 4)
                    || s.regionMatches(true, start, "null", 0, 4);
        }
        return false;
    }

    /**
     * Parses a {@code weights=} list. An absent list is all 1s; a short
     * list pads with the average of the defined weights (the grammar's
     * expansion, integer division), so trailing tiles keep the pack's
     * intended share instead of dropping to 1. Extra weights are ignored.
     */
    public static int[] weights(List<String> tokens, int slots) {
        Objects.requireNonNull(tokens, "tokens");
        int[] w = new int[Math.max(slots, 0)];
        java.util.Arrays.fill(w, 1);
        int defined = Math.min(tokens.size(), w.length);
        long sum = 0;
        for (int i = 0; i < defined; i++) {
            String token = tokens.get(i);
            Objects.requireNonNull(token, "token");
            int start = trimStart(token, 0, token.length());
            long packed = parseWeightPacked(token, start,
                    trimEnd(token, start, token.length()));
            w[i] = (packed >>> 32) == 0 ? 1 : Math.max(0, (int) packed);
            sum += w[i];
        }
        if (defined > 0 && defined < w.length) {
            java.util.Arrays.fill(w, defined, w.length, (int) (sum / defined));
        }
        return w;
    }

    /**
     * Trims ASCII whitespace only (space/tab/CR/LF/VT/FF), the
     * properties grammar's whitespace. {@link String#trim} also
     * strips every control at or below space, so a control-padded
     * token ({@code tiles=<FS>5}, {@code 0-<GS>3},
     * {@code weights=<FS>5}) landed as the canonical form even
     * though the padding is garbled; it now degrades like any
     * other unparseable token. Shared with {@link TileRef} so both
     * expansion sites agree.
     */
    static String asciiTrim(String s) {
        Objects.requireNonNull(s, "token");
        int start = trimStart(s, 0, s.length());
        return s.substring(start, trimEnd(s, start, s.length()));
    }

    private static int trimStart(String s, int start, int end) {
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        return start;
    }

    private static int trimEnd(String s, int start, int end) {
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    /**
     * {@link Integer#parseInt} over {@code s[start, end)} in place,
     * ruling for ruling: a leading {@code +} or {@code -} and Unicode
     * decimal digits land exactly as {@code parseInt} accepted them
     * (unlike tile indices, weights never refused those spellings),
     * overflow and anything else refuse. ASCII digits -- the
     * ordinary spelling -- are read directly instead of through
     * {@link Character#digit} per digit; a non-ASCII character still
     * goes through {@code Character.digit}, so its ruling is
     * unchanged. Refusal is reported in the packed return, as in
     * {@link #parseTileIndexPacked}, so an unparseable weight pays
     * no exception.
     */
    private static long parseWeightPacked(String s, int start, int end) {
        boolean negative = false;
        int i = start;
        if (i < end) {
            char first = s.charAt(i);
            if (first == '-') {
                negative = true;
                i++;
            } else if (first == '+') {
                i++;
            }
        }
        if (i == end) {
            return 0;
        }
        long magnitude = 0;
        for (; i < end; i++) {
            char c = s.charAt(i);
            int digit = c >= '0' && c <= '9' ? c - '0' : Character.digit(c, 10);
            if (digit < 0) {
                return 0;
            }
            magnitude = magnitude * 10 + digit;
            if (magnitude > 2147483648L) {
                return 0;
            }
        }
        if (!negative && magnitude > Integer.MAX_VALUE) {
            return 0;
        }
        int value = negative ? (int) -magnitude : (int) magnitude;
        return (1L << 32) | (value & 0xffffffffL);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
    }
}
