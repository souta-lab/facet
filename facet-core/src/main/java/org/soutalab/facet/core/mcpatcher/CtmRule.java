package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One parsed CTM rule ({@code mcpatcher/ctm/**.properties}).
 *
 * <p>Scope of this seat: the grammar itself — method, tile slots, connect
 * target, faces, biomes, heights, weights and the source texture name —
 * parsed into an immutable record the mesher-side seat can consume.
 * Resolving a rule against the live atlas and rewriting face UVs is the
 * consumer's job and is deliberately not faked here.</p>
 */
public record CtmRule(
        Method method,
        List<Integer> tiles,
        Connect connect,
        List<String> connectValues,
        List<String> matchTiles,
        List<String> matchBlocks,
        List<String> faces,
        List<String> biomes,
        int minHeight,
        int maxHeight,
        int[] weights,
        String sourceName,
        boolean innerSeams,
        int symmetry,
        boolean linked,
        int weight,
        List<HeightRange> heights,
        int randomLoops,
        List<String> connectTiles,
        List<String> connectBlocks) {

    /**
     * The record is documented immutable, so its tables are filed as
     * frozen snapshots: a producer keeping (and later writing) a list
     * or the weights array it handed in cannot move an installed
     * rule's tiles, match targets or random-pick weights, and a holder
     * cannot rewrite them through an accessor either. Contents and
     * order are unchanged; a {@code null} table stays {@code null}
     * (an unparseable {@code heights=} is filed that way and
     * {@link #heightMatches} reads it as matching nothing).
     */
    public CtmRule {
        tiles = frozen(tiles);
        connectValues = frozen(connectValues);
        matchTiles = frozen(matchTiles);
        matchBlocks = frozen(matchBlocks);
        faces = frozen(faces);
        biomes = frozen(biomes);
        heights = frozen(heights);
        connectTiles = frozen(connectTiles);
        connectBlocks = frozen(connectBlocks);
        weights = weights == null ? null : weights.clone();
    }

    /** A rule naming no {@code connectTiles}/{@code connectBlocks} neighbour list. */
    public CtmRule(Method method, List<Integer> tiles, Connect connect,
                   List<String> connectValues, List<String> matchTiles, List<String> matchBlocks,
                   List<String> faces, List<String> biomes, int minHeight, int maxHeight,
                   int[] weights, String sourceName, boolean innerSeams, int symmetry,
                   boolean linked, int weight, List<HeightRange> heights, int randomLoops) {
        this(method, tiles, connect, connectValues, matchTiles, matchBlocks, faces, biomes,
                minHeight, maxHeight, weights, sourceName, innerSeams, symmetry, linked, weight,
                heights, randomLoops, List.of(), List.of());
    }

    private static <T> List<T> frozen(List<T> table) {
        return table == null ? null : List.copyOf(table);
    }

    /** A copy, so writing the handed-out array cannot reweight this rule. */
    @Override
    public int[] weights() {
        return weights == null ? null : weights.clone();
    }

    /**
     * Largest accepted {@code randomLoops=}. Each loop is one more hash round per
     * random pick, which the documentation warns costs chunk-load time; Facet
     * refuses a larger value instead of silently capping it.
     */
    public static final int MAX_RANDOM_LOOPS = 16;

    /**
     * Known CTM keys are recognised in any ASCII case: a pack writing
     * {@code METHOD=fixed}, {@code TILES=} or {@code MATCHBLOCKS=}
     * names the same keys the canonical spellings do (the
     * {@code method}/{@code connect}/{@code faces} values already
     * fold case), instead of reading as no method and no tiles and
     * warning as unknown keys. The exact canonical spelling wins
     * when both ship, so adding the variant never changes a pack
     * that already worked. Only the key folds; values keep their
     * case. The scanner's CTM reads go through these accessors too.
     * ASCII-only: {@code equalsIgnoreCase} also folds Unicode case,
     * so a long-s or dotless-i spelling of a known key installed as
     * that key instead of warning as unknown like other mistyped
     * keys.
     */
    public static String value(McPatcherProperties props, String key) {
        if (props.contains(key)) {
            return props.get(key);
        }
        String found = null;
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (asciiEqualsIgnoreCase(key, e.getKey()) && !e.getValue().isEmpty()) {
                found = e.getValue().get(e.getValue().size() - 1);
            }
        }
        return found;
    }

    public static boolean contains(McPatcherProperties props, String key) {
        for (String k : props.asMap().keySet()) {
            if (asciiEqualsIgnoreCase(key, k)) {
                return true;
            }
        }
        return false;
    }

    /**
     * ASCII case-insensitive comparison only: {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s or dotless-i spelling of a
     * known CTM key canonicalised to that key instead of warning as
     * unknown like other mistyped keys.
     */
    // Package-private so CtmResolver's face match shares this one scan
    // instead of lower-casing each faces= token per rule evaluation.
    static boolean asciiEqualsIgnoreCase(String expected, String value) {
        return asciiEqualsIgnoreCase(expected, value, 0, value.length());
    }

    /** As above, against {@code value[start..end)} in place, so a caller
     * that already holds trim bounds need not copy the trimmed token
     * out before comparing it. */
    private static boolean asciiEqualsIgnoreCase(String expected, String value, int start, int end) {
        if (expected.length() != end - start) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(start + i);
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

    /**
     * Whether a {@code faces=} token is one of the ten honoured face
     * names, ASCII case-insensitively. Dispatch on the token length
     * so only the names of that length are compared, instead of
     * trying all ten on every token. No name contains k, so the
     * Kelvin fold cannot reach one and lookalikes still miss.
     */
    private static boolean knownFace(String face) {
        return switch (face.length()) {
            case 2 -> asciiEqualsIgnoreCase("up", face);
            case 3 -> asciiEqualsIgnoreCase("all", face) || asciiEqualsIgnoreCase("top", face);
            case 4 -> asciiEqualsIgnoreCase("down", face) || asciiEqualsIgnoreCase("east", face)
                    || asciiEqualsIgnoreCase("west", face);
            case 5 -> asciiEqualsIgnoreCase("sides", face) || asciiEqualsIgnoreCase("north", face)
                    || asciiEqualsIgnoreCase("south", face);
            case 6 -> asciiEqualsIgnoreCase("bottom", face);
            default -> false;
        };
    }

    // Package-private so the contract test can pin the split rulings.
    // tokens() splits on ASCII whitespace runs for every token-list
    // key (tiles/weights/connect/matchTiles/matchBlocks/faces/biomes/
    // heights, plus the scanner's tiles/metadata reads); the compiled
    // pattern's split still ran a Matcher and its segment list for
    // every list on every CTM rule parse. Scan the runs in place
    // instead, in two passes (count, then fill an exact array), with
    // the pattern split's limit-0 rulings kept: a leading run yields
    // a leading empty token, trailing empty tokens are dropped, empty
    // text yields one empty token, and all-whitespace text yields
    // none. tokens() ASCII-trims and blank-checks first, so neither
    // edge reaches a rule.
    /** Whitespace-split an already ASCII-trimmed token list. */
    static List<String> splitWhitespace(String asciiTrimmed) {
        int length = asciiTrimmed.length();
        int runs = 0;
        boolean anyToken = false;
        for (int i = 0; i < length; i++) {
            if (isAsciiWhitespace(asciiTrimmed.charAt(i))) {
                if (i == 0 || !isAsciiWhitespace(asciiTrimmed.charAt(i - 1))) {
                    runs++;
                }
            } else {
                anyToken = true;
            }
        }
        if (length == 0) {
            return List.of("");
        }
        if (!anyToken) {
            return List.of();
        }
        boolean endsWithRun = isAsciiWhitespace(asciiTrimmed.charAt(length - 1));
        String[] tokens = new String[1 + runs - (endsWithRun ? 1 : 0)];
        int token = 0;
        int start = 0;
        int i = 0;
        while (i < length) {
            if (isAsciiWhitespace(asciiTrimmed.charAt(i))) {
                tokens[token++] = asciiTrimmed.substring(start, i);
                while (i < length && isAsciiWhitespace(asciiTrimmed.charAt(i))) {
                    i++;
                }
                start = i;
            } else {
                i++;
            }
        }
        if (start < length) {
            tokens[token] = asciiTrimmed.substring(start, length);
        }
        return List.of(tokens);
    }

    public static List<String> tokens(McPatcherProperties props, String key) {
        String v = value(props, key);
        if (v == null) {
            return List.of();
        }
        String trimmed = asciiTrim(v);
        if (trimmed.isEmpty()) {
            return List.of();
        }
        return splitWhitespace(trimmed);
    }

    public static int intValue(McPatcherProperties props, String key, int fallback) {
        String v = value(props, key);
        if (v == null) {
            return fallback;
        }
        try {
            return parsePlainInt(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * One integer-key value: plain digits, with a leading {@code -}
     * only before a non-zero value. {@link Integer#parseInt} would
     * otherwise accept a leading {@code +} ({@code weight=+5},
     * {@code randomLoops=+3}) and signed zero ({@code minHeight=-0})
     * as the plain form, even though the grammar writes neither and
     * other garbled values already refuse the rule whole, mirroring
     * CIT {@code weight=} ends.
     */
    // Scanned in place on the ASCII trim bounds: every integer key
    // (minHeight/maxHeight/weight/randomLoops, plus the legacy-bound,
    // randomLoops and garbled-key checks re-reading them) cut a
    // trimmed copy out of the value only to parse it, and the copy
    // was never kept. Rulings are the copying form's: ASCII pads
    // stripped, a control or Unicode pad stays in the value and
    // refuses, plain digits with '-' only before a non-zero value.
    // The value accumulates in the validation scan itself instead
    // of being rescanned by Integer.parseInt: the magnitude stops
    // growing once past the bound (so a long digit run cannot wrap
    // the long), a non-digit anywhere still refuses with the whole
    // value even after overflowing digits, signed zero is the
    // accumulated zero under '-', and only an all-digit overflow
    // refuses with parseInt's own error message, its index found
    // on that throw path only.
    private static int parsePlainInt(String v) {
        int start = asciiTrimStart(v, 0, v.length());
        int end = asciiTrimEnd(v, start, v.length());
        boolean negative = start < end && v.charAt(start) == '-';
        int digitsFrom = negative ? start + 1 : start;
        if (digitsFrom == end) {
            throw new NumberFormatException(v);
        }
        long limit = negative ? 2147483648L : Integer.MAX_VALUE;
        long magnitude = 0;
        for (int i = digitsFrom; i < end; i++) {
            char c = v.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(v);
            }
            if (magnitude <= limit) {
                magnitude = magnitude * 10 + (c - '0');
            }
        }
        if (negative && magnitude == 0) {
            throw new NumberFormatException(v);
        }
        if (magnitude > limit) {
            long partial = 0;
            int at = end - 1;
            for (int i = digitsFrom; i < end; i++) {
                partial = partial * 10 + (v.charAt(i) - '0');
                if (partial > limit) {
                    at = i;
                    break;
                }
            }
            throw new NumberFormatException("Error at index " + (at - start)
                    + " in: \"" + v.substring(start, end) + "\"");
        }
        return negative ? (int) -magnitude : (int) magnitude;
    }

    /**
     * Trims ASCII whitespace only (space/tab/CR/LF/VT/FF, the
     * {@code \s} set {@link #tokens} splits on). {@link String#trim}
     * also removes every control at or below space, so a control pad
     * that survives the properties layer as an escape
     * ({@code method=<FS>ctm} via a unicode escape) landed as the canonical value,
     * while an em-space pad already missed; properties whitespace
     * is ASCII, so the control stays in the value and does not land.
     */
    private static String asciiTrim(String s) {
        int start = asciiTrimStart(s, 0, s.length());
        return s.substring(start, asciiTrimEnd(s, start, s.length()));
    }

    /** First index in {@code s[start..end)} that is not ASCII whitespace. */
    private static int asciiTrimStart(String s, int start, int end) {
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        return start;
    }

    /** One past the last index in {@code s[start..end)} that is not ASCII whitespace. */
    private static int asciiTrimEnd(String s, int start, int end) {
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    public static boolean booleanValue(McPatcherProperties props, String key, boolean fallback) {
        String v = value(props, key);
        if (v == null) {
            return fallback;
        }
        int keyword = booleanKeyword(v);
        return keyword < 0 ? fallback : keyword == 1;
    }

    /**
     * The boolean keyword a value spells: 1 for {@code true}/{@code on}/
     * {@code yes}, 0 for {@code false}/{@code off}/{@code no}, -1 for
     * anything else. Compared in place on the ASCII trim bounds, as
     * {@link Method#parse} and {@link Connect#parse} already are: every
     * CTM rule parse reads {@code innerSeams=} and {@code linked=}
     * through here (and the garbled-key check reads them again), and
     * each read paid a trimmed copy when padded plus a lower-cased
     * copy when upper-case just to switch on six keywords. No keyword
     * contains k, so the Kelvin sign {@code String.toLowerCase} folds
     * to k never landed as a keyword either; long-s and dotless-i
     * spellings likewise stay unrecognised, exactly as the
     * lower-cased switch ruled them. One shared scan, so the value
     * reader and the garbled-key check cannot drift apart.
     */
    private static int booleanKeyword(String v) {
        int start = 0;
        while (start < v.length() && isAsciiWhitespace(v.charAt(start))) {
            start++;
        }
        int end = v.length();
        while (end > start && isAsciiWhitespace(v.charAt(end - 1))) {
            end--;
        }
        if (asciiEqualsIgnoreCase("true", v, start, end)
                || asciiEqualsIgnoreCase("on", v, start, end)
                || asciiEqualsIgnoreCase("yes", v, start, end)) {
            return 1;
        }
        if (asciiEqualsIgnoreCase("false", v, start, end)
                || asciiEqualsIgnoreCase("off", v, start, end)
                || asciiEqualsIgnoreCase("no", v, start, end)) {
            return 0;
        }
        return -1;
    }

    /**
     * The {@code symmetry=} keyword a value spells, as its divisor:
     * 6 for {@code all}, 2 for {@code opposite}, 1 for {@code none},
     * 0 for anything else (the garbled-key check refuses that, while
     * {@link #symmetryDivisor} alone reads it as distinct faces).
     * Compared in place on the ASCII trim bounds for the same reason
     * as {@link #booleanKeyword}; no keyword contains k, so no
     * Unicode fold ever landed on one either.
     */
    private static int symmetryKeyword(String v) {
        int start = 0;
        while (start < v.length() && isAsciiWhitespace(v.charAt(start))) {
            start++;
        }
        int end = v.length();
        while (end > start && isAsciiWhitespace(v.charAt(end - 1))) {
            end--;
        }
        if (asciiEqualsIgnoreCase("all", v, start, end)) {
            return 6;
        }
        if (asciiEqualsIgnoreCase("opposite", v, start, end)) {
            return 2;
        }
        if (asciiEqualsIgnoreCase("none", v, start, end)) {
            return 1;
        }
        return 0;
    }

    /** This rule with its matchBlocks rewritten (legacy numeric ids resolved at scan time). */
    public CtmRule withMatchBlocks(List<String> replacement) {
        return new CtmRule(method, tiles, connect, connectValues, matchTiles,
                List.copyOf(replacement), faces, biomes, minHeight, maxHeight, weights,
                sourceName, innerSeams, symmetry, linked, weight, heights, randomLoops,
                connectTiles, connectBlocks);
    }

    /** This rule with its connectBlocks rewritten (legacy numeric ids resolved at scan time). */
    public CtmRule withConnectBlocks(List<String> replacement) {
        return new CtmRule(method, tiles, connect, connectValues, matchTiles, matchBlocks,
                faces, biomes, minHeight, maxHeight, weights,
                sourceName, innerSeams, symmetry, linked, weight, heights, randomLoops,
                connectTiles, List.copyOf(replacement));
    }

    /** Whether a {@code connectTiles}/{@code connectBlocks} neighbour list is present. */
    public boolean hasConnectLists() {
        return !connectTiles.isEmpty() || !connectBlocks.isEmpty();
    }

    public enum Method {
        CTM, CTM_COMPACT, OVERLAY, OVERLAY_CTM, OVERLAY_RANDOM, OVERLAY_REPEAT, OVERLAY_FIXED,
        RANDOM, REPEAT, FIXED,
        HORIZONTAL, VERTICAL, HORIZONTAL_VERTICAL, TOP, ALL, SIDES, UNKNOWN;

        /**
         * Whether this method draws its tile as a second quad over the base face
         * instead of replacing the base tile: the plain {@code overlay} method
         * and the {@code overlay_*} variants.
         * Every partition point (atlas registration, resolver split, general-pool
         * forcing) keys off this, so a new variant cannot leak into the
         * replacement route and swap the base texture for the overlay tile.
         */
        public boolean isOverlayVariant() {
            return this == OVERLAY || this == OVERLAY_CTM || this == OVERLAY_RANDOM
                    || this == OVERLAY_REPEAT || this == OVERLAY_FIXED;
        }

        static Method parse(String s) {
            // method= is required: a missing or blank value is a parse
            // failure the scanner refuses, not a 47-tile ctm rule.
            if (s == null) {
                return UNKNOWN;
            }
            // Compared in place on the ASCII trim bounds, as
            // Connect.parse already is: every CTM rule parse paid two
            // trimmed copies of the method= value (the blank check and
            // the switch) plus a lower-cased copy just to switch on
            // these keywords. No keyword contains k, so the Kelvin
            // sign String.toLowerCase folds to k never landed as a
            // keyword either; long-s and dotless-i spellings likewise
            // stay unrecognised, exactly as the lower-cased switch
            // ruled them.
            int start = 0;
            while (start < s.length() && isAsciiWhitespace(s.charAt(start))) {
                start++;
            }
            int end = s.length();
            while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
                end--;
            }
            if (asciiEqualsIgnoreCase("ctm", s, start, end)) {
                return CTM;
            }
            if (asciiEqualsIgnoreCase("ctm_compact", s, start, end)
                    || asciiEqualsIgnoreCase("compact", s, start, end)) {
                return CTM_COMPACT;
            }
            if (asciiEqualsIgnoreCase("overlay", s, start, end)) {
                return OVERLAY;
            }
            if (asciiEqualsIgnoreCase("overlay_ctm", s, start, end)) {
                return OVERLAY_CTM;
            }
            if (asciiEqualsIgnoreCase("overlay_random", s, start, end)) {
                return OVERLAY_RANDOM;
            }
            if (asciiEqualsIgnoreCase("overlay_repeat", s, start, end)) {
                return OVERLAY_REPEAT;
            }
            if (asciiEqualsIgnoreCase("overlay_fixed", s, start, end)) {
                return OVERLAY_FIXED;
            }
            if (asciiEqualsIgnoreCase("random", s, start, end)) {
                return RANDOM;
            }
            if (asciiEqualsIgnoreCase("repeat", s, start, end)) {
                return REPEAT;
            }
            if (asciiEqualsIgnoreCase("fixed", s, start, end)) {
                return FIXED;
            }
            if (asciiEqualsIgnoreCase("horizontal", s, start, end)) {
                return HORIZONTAL;
            }
            if (asciiEqualsIgnoreCase("vertical", s, start, end)) {
                return VERTICAL;
            }
            if (asciiEqualsIgnoreCase("horizontal+vertical", s, start, end)
                    || asciiEqualsIgnoreCase("horizontal_vertical", s, start, end)
                    || asciiEqualsIgnoreCase("vertical+horizontal", s, start, end)) {
                return HORIZONTAL_VERTICAL;
            }
            if (asciiEqualsIgnoreCase("top", s, start, end)) {
                return TOP;
            }
            if (asciiEqualsIgnoreCase("all", s, start, end)) {
                return ALL;
            }
            if (asciiEqualsIgnoreCase("sides", s, start, end)) {
                return SIDES;
            }
            return UNKNOWN;
        }
    }

    public enum Connect {
        BLOCK, MATERIAL, STATE, TILE, BLOCK_OR_MATERIAL, NONE, UNKNOWN;

        static Connect parse(String s) {
            if (s == null) {
                return BLOCK;
            }
            // ASCII-only: String.toLowerCase also folds the Kelvin sign
            // (U+212A) to k, so a kelvin-spelled blocK installed as BLOCK
            // instead of refusing as an unrecognised connect=. Compared
            // in place on the trim bounds: every CTM rule parse paid a
            // lower-cased copy of the connect= value (and a trimmed
            // copy when padded) just to switch on six keywords.
            int start = 0;
            while (start < s.length() && isAsciiWhitespace(s.charAt(start))) {
                start++;
            }
            int end = s.length();
            while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
                end--;
            }
            if (asciiEqualsIgnoreCase("block", s, start, end)) {
                return BLOCK;
            }
            if (asciiEqualsIgnoreCase("material", s, start, end)) {
                return MATERIAL;
            }
            if (asciiEqualsIgnoreCase("state", s, start, end)) {
                return STATE;
            }
            if (asciiEqualsIgnoreCase("tile", s, start, end)) {
                return TILE;
            }
            if (asciiEqualsIgnoreCase("blockormaterial", s, start, end)) {
                return BLOCK_OR_MATERIAL;
            }
            if (asciiEqualsIgnoreCase("none", s, start, end)) {
                return NONE;
            }
            // An unrecognised connect= is a parse failure the scanner
            // refuses; only an absent connect= defaults (above).
            return UNKNOWN;
        }
    }

    /**
     * One inclusive {@code heights=} range; {@code min <= max}. The
     * parser files a reversed token ({@code heights=16-0}) as the
     * range it names, so the compact constructor canonicalises the
     * ends the same way: a directly built {@code HeightRange(16, 0)}
     * previously kept the inverted pair, broke the documented
     * invariant and matched no height at all, while the same range
     * from a pack matched 0..16.
     */
    public record HeightRange(int min, int max) {
        public HeightRange {
            int lo = Math.min(min, max);
            int hi = Math.max(min, max);
            min = lo;
            max = hi;
        }

        boolean contains(int y) {
            return y >= min && y <= max;
        }
    }

    /**
     * Whether a legacy {@code minHeight}/{@code maxHeight} is present but not a whole number.
     * {@link McPatcherProperties#getInt} reads such a value as "no bound", which would apply a
     * rule written for one height band at every height.
     */
    public static boolean legacyHeightBoundUnparseable(McPatcherProperties props) {
        for (String key : new String[] {"minHeight", "maxHeight"}) {
            String value = value(props, key);
            if (value == null) {
                continue;
            }
            try {
                parsePlainInt(value);
            } catch (NumberFormatException e) {
                return true;
            }
        }
        return false;
    }

    public static CtmRule parse(McPatcherProperties props, String sourceName) {
        List<Integer> tiles = TileRange.expand(tokens(props, "tiles"));
        int[] weights = TileRange.weights(tokens(props, "weights"), tiles.size());
        return new CtmRule(
                Method.parse(value(props, "method")),
                List.copyOf(tiles),
                Connect.parse(value(props, "connect") == null && tokens(props, "matchBlocks").isEmpty()
                        && !tokens(props, "matchTiles").isEmpty() ? "tile" : value(props, "connect")),
                tokens(props, "connect"),
                tokens(props, "matchTiles"),
                tokens(props, "matchBlocks"),
                tokens(props, "faces"),
                tokens(props, "biomes"),
                intValue(props, "minHeight", Integer.MIN_VALUE),
                intValue(props, "maxHeight", Integer.MAX_VALUE),
                weights,
                sourceName,
                booleanValue(props, "innerSeams", false),
                symmetryDivisor(value(props, "symmetry")),
                booleanValue(props, "linked", false),
                intValue(props, "weight", 0),
                parseHeights(tokens(props, "heights")),
                intValue(props, "randomLoops", 0),
                tokens(props, "connectTiles"),
                tokens(props, "connectBlocks"));
    }

    /**
     * Whether {@code randomLoops=} is present but not a whole number in
     * {@code [0, MAX_RANDOM_LOOPS]}. {@link McPatcherProperties#getInt} reads a garbled value
     * as the default, which would apply a different decorrelation than the pack asked for.
     */
    public static boolean randomLoopsInvalid(McPatcherProperties props) {
        String value = value(props, "randomLoops");
        if (value == null) {
            return false;
        }
        try {
            int loops = parsePlainInt(value);
            return loops < 0 || loops > MAX_RANDOM_LOOPS;
        } catch (NumberFormatException e) {
            return true;
        }
    }

    /**
     * Why a present {@code heights=} value refuses the rule, or {@code null}
     * when it is absent or carries a token. A blank value tokenises to the
     * empty list that means "absent", so the rule installed widened to the
     * legacy {@code minHeight}/{@code maxHeight} pair (or unbounded) that
     * {@code heights=} replaces; a garbled token already drops the rule via
     * the {@code null} list from {@link #parseHeights}.
     */
    public static String heightsRefusal(McPatcherProperties props) {
        if (contains(props, "heights") && tokens(props, "heights").isEmpty()) {
            return "heights= has no height range";
        }
        return null;
    }

    /**
     * Why a present {@code connectTiles=} / {@code connectBlocks=} value
     * refuses the rule, or {@code null} when both are absent or carry a
     * token. A blank value tokenises to the empty list that means
     * "absent", so the overlay would connect by the default
     * {@code connect=} test instead of to the named neighbours the pack
     * wrote; refuse it whole, named, like a blank {@code faces=}.
     */
    public static String connectListsRefusal(McPatcherProperties props) {
        for (String key : new String[] {"connectTiles", "connectBlocks"}) {
            if (contains(props, key) && tokens(props, key).isEmpty()) {
                return key + "= has no neighbour name";
            }
        }
        return null;
    }

    /**
     * Why a present {@code faces=} / {@code biomes=} value refuses the rule, or
     * {@code null} when both are absent or valid. An unrecognised face token
     * silently never matched, an empty value read as unrestricted, and an
     * inverted {@code biomes=!garbage} list matched every biome, so the rule
     * rendered narrowed or widened instead of as written. Valid faces are the
     * names {@link CtmResolver#faceMatches} honours; valid biomes mirror the
     * Random Entities grammar ({@code !} only as the whole-list inversion on
     * the first token, then a registry-style name).
     */
    public static String facesBiomesRefusal(McPatcherProperties props) {
        if (contains(props, "faces")) {
            List<String> faces = tokens(props, "faces");
            if (faces.isEmpty()) {
                return "faces= has no face name";
            }
            for (String face : faces) {
                // Compared in place, as Method.parse/Connect.parse
                // already are: every faces= token paid a lower-cased
                // copy just to switch on these ten names. No name
                // contains k, so the Kelvin sign String.toLowerCase
                // folds to k never landed as one either; dotted
                // capital I folds to i plus a combining dot, never
                // the plain i in sides, and fullwidth/long-s
                // spellings likewise stay unrecognised, exactly as
                // the lower-cased switch ruled them.
                if (!knownFace(face)) {
                    return "faces= has an unrecognised face '" + face + "'";
                }
            }
        }
        if (contains(props, "biomes")) {
            List<String> biomes = tokens(props, "biomes");
            if (biomes.isEmpty()) {
                return "biomes= has no biome name";
            }
            boolean inverted = biomes.get(0).startsWith("!");
            for (String token : biomes) {
                boolean negated = token.startsWith("!");
                if (negated && !inverted) {
                    return "biomes= has a misplaced '!' (only the first token may start with '!')";
                }
                String name = negated ? token.substring(1) : token;
                if (name.startsWith("!") || !isBiomeName(name)) {
                    return "biomes= has an unparseable biome name '" + token + "'";
                }
            }
        }
        return null;
    }

    /**
     * Why a present {@code weights=} value refuses the rule, or {@code null}
     * when it is absent or every token is a non-negative whole number.
     * {@link TileRange#weights} reads a garbled token as 1 and clamps a
     * negative one to 0, so {@code weights=banana 1} picked uniformly and
     * {@code weights=-5 1} made the first tile unpickable, both silently;
     * a present-but-empty value read as all 1s. The Random Entities
     * {@code weights.N} seat already refuses its entry for exactly these
     * spellings (an explicit 0 stays valid: that tile is never picked),
     * so the CTM seat mirrors it instead of applying different shares
     * than the pack asked for.
     */
    public static String weightsRefusal(McPatcherProperties props) {
        if (!contains(props, "weights")) {
            return null;
        }
        List<String> weights = tokens(props, "weights");
        if (weights.isEmpty()) {
            return "weights= has no weight";
        }
        for (String token : weights) {
            // Scanned on the trim bounds in place: the trimmed copy
            // was only parsed/compared, never kept.
            int start = asciiTrimStart(token, 0, token.length());
            int end = asciiTrimEnd(token, start, token.length());
            // Plain digits only: parseInt would also accept a leading
            // '+' (+5) and signed zero (-0), landing them as the plain
            // form, mirroring tiles=/heights= ends.
            if (start < end && allAsciiDigits(token, start, end)) {
                try {
                    Integer.parseInt(token, start, end, 10);
                    continue;
                } catch (NumberFormatException e) {
                    return "weights= has a weight '" + token
                            + "' that is not a non-negative whole number";
                }
            }
            try {
                if (Integer.parseInt(token, start, end, 10) < 0) {
                    return "weights= has a negative weight '" + token + "'";
                }
                return "weights= has a weight '" + token
                        + "' that is not a non-negative whole number";
            } catch (NumberFormatException e) {
                return "weights= has a weight '" + token
                        + "' that is not a non-negative whole number";
            }
        }
        return null;
    }

    /** A registry-style biome name: optional {@code namespace:} plus {@code [A-Za-z0-9_.-]}. */
    private static boolean isBiomeName(String name) {
        int colon = name.indexOf(':');
        if (colon == 0 || colon == name.length() - 1 || name.indexOf(':', colon + 1) >= 0) {
            return false;
        }
        boolean anyAlnum = false;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            // ASCII letters/digits only, as the grammar above states:
            // Character.isLetterOrDigit also reads Unicode letters and
            // digits, so an accented, CJK or Arabic-Indic
            // token passed as a parseable biome instead of refusing the
            // rule whole like other garbled names (an inverted list then
            // matched every biome).
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')) {
                anyAlnum = true;
            } else if (c != '_' && c != '-' && c != '.' && c != ':') {
                return false;
            }
        }
        return anyAlnum;
    }

    /**
     * The first known key whose value is present but garbled, as
     * {@code key=value}, or {@code null} when every present key parses.
     * {@link McPatcherProperties#getInt}/{@code getBoolean} read a garbled
     * value as the default — a garbled {@code tintIndex=} reads as untinted,
     * {@code width=}/{@code height=} as 1, {@code weight=} as 0,
     * {@code innerSeams=}/{@code linked=} as false, and an unknown
     * {@code symmetry=} keeps faces distinct — so the rule would apply with
     * different matching than the pack asked for. The scanner refuses such
     * a rule whole, like {@link #randomLoopsInvalid}; absent keys keep
     * their defaults. {@code height=} is the identical dimension pair to
     * {@code width=} and is checked with it.
     */
    public static String garbledKnownKey(McPatcherProperties props) {
        for (String key : new String[] {"width", "height", "tintIndex", "weight"}) {
            String value = value(props, key);
            if (value == null) {
                continue;
            }
            try {
                parsePlainInt(value);
            } catch (NumberFormatException e) {
                return key + "=" + value;
            }
        }
        for (String key : new String[] {"innerSeams", "linked"}) {
            String value = value(props, key);
            if (value != null && booleanKeyword(value) < 0) {
                return key + "=" + value;
            }
        }
        String symmetry = value(props, "symmetry");
        if (symmetry != null && symmetryKeyword(symmetry) == 0) {
            return "symmetry=" + symmetry;
        }
        return null;
    }

    /**

    /**
     * The {@code symmetry=} divisor of the grammar: {@code opposite} groups
     * the six faces into the three opposite pairs (divisor 2), {@code all}
     * collapses every face into one group (divisor 6), anything else keeps
     * faces distinct (divisor 1). The original implementations feed
     * {@code face / symmetry} — not the raw face — into the per-position
     * choice, so paired faces share one random pick.
     */
    static int symmetryDivisor(String symmetry) {
        if (symmetry == null) {
            return 1;
        }
        int keyword = symmetryKeyword(symmetry);
        return keyword == 0 ? 1 : keyword;
    }

    /**
     * Slot index for {@code method=random}: stable per position via
     * {@link WeightedRandomPicker}, or {@link TileRange#SKIP} when no slot
     * can be picked. The index itself, not the tile value at it: a named
     * tile ({@code tiles=grass_top1 grass_top2}) has no numeric value, and
     * returning one made every named random rule resolve to no tile.
     */
    public int randomSlot(int x, int y, int z, int face, long seed) {
        // A scanner-installed rule always carries its tiles/weights tables, a
        // symmetry divisor of 1, 2 or 6 (symmetryDivisor) and a randomLoops in
        // [0, MAX_RANDOM_LOOPS] (the scanner refuses the rule whole outside
        // it). A directly built rule can desync every one of those - the test
        // dummies already build symmetry 0 with null weights - and this seat
        // then divided by that zero, dereferenced the null table, silently
        // read a negative loop count as 0, or paid an unbounded hash loop per
        // pick. Mirror the scanner instead: no table or an out-of-range loop
        // count picks nothing, and a divisor the grammar never produces reads
        // as 1 (faces distinct), exactly as an unknown symmetry= keyword does.
        if (weights == null || tiles == null
                || randomLoops < 0 || randomLoops > MAX_RANDOM_LOOPS) {
            return TileRange.SKIP;
        }
        int divisor = symmetry == 2 || symmetry == 6 ? symmetry : 1;
        int groupedFace = face < 0 ? 0 : face / divisor;
        int slot = WeightedRandomPicker.pickForPosition(weights, x, y, z, groupedFace, seed, randomLoops);
        return slot < 0 || slot >= tiles.size() ? TileRange.SKIP : slot;
    }

    /**
     * Whether {@code y} is inside the rule's height restriction: the modern
     * {@code heights=} list when present (it replaces the legacy
     * {@code minHeight}/{@code maxHeight} pair), else that pair. A
     * {@code heights=} value that does not parse is {@code null} here and
     * matches nothing; the scanner skips such a rule outright, so the face
     * falls back to its normal texture instead of matching at every height.
     */
    public boolean heightMatches(int y) {
        if (heights == null) {
            return false;
        }
        if (!heights.isEmpty()) {
            for (HeightRange range : heights) {
                if (range.contains(y)) {
                    return true;
                }
            }
            return false;
        }
        return y >= minHeight && y <= maxHeight;
    }

    /**
     * The {@code heights=} list: space-separated single heights and inclusive
     * ranges ({@code 64}, {@code 0-16 32-48}), with a negative end in
     * parentheses as the grammar writes it ({@code (-64)-0}). Empty when the
     * property is absent; {@code null} when any token does not parse.
     */
    static List<HeightRange> parseHeights(List<String> tokens) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        var out = new ArrayList<HeightRange>(tokens.size());
        for (String token : tokens) {
            HeightRange range = parseHeightRange(token);
            if (range == null) {
                return null;
            }
            out.add(range);
        }
        return List.copyOf(out);
    }

    private static HeightRange parseHeightRange(String token) {
        // Scanned on the trim bounds in place: the trimmed token and
        // the two end substrings were only parsed, never kept.
        int start = asciiTrimStart(token, 0, token.length());
        int end = asciiTrimEnd(token, start, token.length());
        // A parenthesised end is one number, sign included: (-64)-(-1).
        int dash;
        if (start < end && token.charAt(start) == '(') {
            int close = token.indexOf(')', start);
            if (close < 0 || close >= end) {
                return null;
            }
            if (close == end - 1) {
                Integer single = parseHeight(token, start, end);
                return single == null ? null : new HeightRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            // Find the separator after the first index so "-64-0" keeps its sign.
            dash = token.indexOf('-', start + 1);
            if (dash < 0 || dash >= end) {
                Integer single = parseHeight(token, start, end);
                return single == null ? null : new HeightRange(single, single);
            }
        }
        Integer min = parseHeight(token, start, dash);
        Integer max = parseHeight(token, dash + 1, end);
        // HeightRange canonicalises a reversed token (16-0) itself.
        return min == null || max == null ? null : new HeightRange(min, max);
    }

    private static Integer parseHeight(String text, int from, int to) {
        int start = asciiTrimStart(text, from, to);
        int end = asciiTrimEnd(text, start, to);
        boolean parenthesised = end - start > 2
                && text.charAt(start) == '(' && text.charAt(end - 1) == ')';
        if (parenthesised) {
            start++;
            end--;
        }
        // Ends are plain digits, a negative end only as -N (or (-N)):
        // parseInt would also accept a leading '+' (+64) and signed
        // zero (-0), landing them as the plain form, mirroring CIT
        // range ends. The magnitude accumulates in the digit scan
        // itself instead of the scan, a zero scan and parseInt each
        // re-reading the digits: at most ten digits accumulate
        // unchecked into a long, a longer run stops growing once
        // past the bound (so it cannot wrap) but the scan finishes,
        // so a garbled tail and an all-digit overflow both refuse,
        // and signed zero is the accumulated zero under '-'.
        int digitsFrom = start < end && text.charAt(start) == '-' ? start + 1 : start;
        if (digitsFrom == end) {
            return null;
        }
        long magnitude = 0;
        if (end - digitsFrom <= 10) {
            for (int i = digitsFrom; i < end; i++) {
                char c = text.charAt(i);
                if (c < '0' || c > '9') {
                    return null;
                }
                magnitude = magnitude * 10 + (c - '0');
            }
        } else {
            for (int i = digitsFrom; i < end; i++) {
                char c = text.charAt(i);
                if (c < '0' || c > '9') {
                    return null;
                }
                if (magnitude <= 2147483648L) {
                    magnitude = magnitude * 10 + (c - '0');
                }
            }
        }
        boolean negative = digitsFrom > start;
        if (magnitude > (negative ? 2147483648L : Integer.MAX_VALUE)
                || (negative && magnitude == 0)) {
            return null;
        }
        int value = negative ? (int) -magnitude : (int) magnitude;
        // Parentheses are only the negative-end spelling
        // ((-64)-(-1)); a parenthesised non-negative end such as
        // (64) or (-0) is garbled, not the plain 64/0 form.
        return parenthesised && value >= 0 ? null : value;
    }

    // In-place digit scan over a bounds range: the chars() stream
    // this replaces built a stream pipeline per weights= token at
    // pack scan. An empty range reads true, exactly as allMatch
    // ruled it; callers keep their own emptiness checks. ASCII
    // only, so a Unicode digit still refuses like the stream
    // predicate ruled it.
    private static boolean allAsciiDigits(String text, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }
}
