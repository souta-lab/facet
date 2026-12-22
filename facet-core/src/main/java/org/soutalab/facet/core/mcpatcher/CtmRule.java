package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
        int randomLoops) {

    /**
     * Largest accepted {@code randomLoops=}. Each loop is one more hash round per
     * random pick, which the documentation warns costs chunk-load time; Facet
     * refuses a larger value instead of silently capping it.
     */
    public static final int MAX_RANDOM_LOOPS = 16;

    /**
     * Known CTM keys are recognised in any case: a pack writing
     * {@code METHOD=fixed}, {@code TILES=} or {@code MATCHBLOCKS=}
     * names the same keys the canonical spellings do (the
     * {@code method}/{@code connect}/{@code faces} values already
     * fold case), instead of reading as no method and no tiles and
     * warning as unknown keys. The exact canonical spelling wins
     * when both ship, so adding the variant never changes a pack
     * that already worked. Only the key folds; values keep their
     * case. The scanner's CTM reads go through these accessors too.
     */
    public static String value(McPatcherProperties props, String key) {
        if (props.contains(key)) {
            return props.get(key);
        }
        String found = null;
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && !e.getValue().isEmpty()) {
                found = e.getValue().get(e.getValue().size() - 1);
            }
        }
        return found;
    }

    public static boolean contains(McPatcherProperties props, String key) {
        for (String k : props.asMap().keySet()) {
            if (k.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    public static List<String> tokens(McPatcherProperties props, String key) {
        String v = value(props, key);
        if (v == null || asciiTrim(v).isEmpty()) {
            return List.of();
        }
        return List.of(asciiTrim(v).split("\\s+"));
    }

    public static int intValue(McPatcherProperties props, String key, int fallback) {
        String v = value(props, key);
        if (v == null) {
            return fallback;
        }
        try {
            return parsePlainInt(asciiTrim(v));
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
    private static int parsePlainInt(String t) {
        int start = t.startsWith("-") ? 1 : 0;
        if (start == t.length()) {
            throw new NumberFormatException(t);
        }
        boolean nonZero = false;
        for (int i = start; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(t);
            }
            nonZero |= c != '0';
        }
        if (start == 1 && !nonZero) {
            throw new NumberFormatException(t);
        }
        return Integer.parseInt(t);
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
        int start = 0;
        while (start < s.length() && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        int end = s.length();
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    public static boolean booleanValue(McPatcherProperties props, String key, boolean fallback) {
        String v = value(props, key);
        if (v == null) {
            return fallback;
        }
        return switch (asciiTrim(v).toLowerCase(Locale.ROOT)) {
            case "true", "on", "yes" -> true;
            case "false", "off", "no" -> false;
            default -> fallback;
        };
    }

    /** This rule with its matchBlocks rewritten (legacy numeric ids resolved at scan time). */
    public CtmRule withMatchBlocks(List<String> replacement) {
        return new CtmRule(method, tiles, connect, connectValues, matchTiles,
                List.copyOf(replacement), faces, biomes, minHeight, maxHeight, weights,
                sourceName, innerSeams, symmetry, linked, weight, heights, randomLoops);
    }

    public enum Method {
        CTM, CTM_COMPACT, OVERLAY, OVERLAY_CTM, OVERLAY_RANDOM, OVERLAY_REPEAT, OVERLAY_FIXED,
        RANDOM, REPEAT, FIXED,
        HORIZONTAL, VERTICAL, HORIZONTAL_VERTICAL, TOP, ALL, SIDES, UNKNOWN;

        /**
         * Whether this method draws its tile as a second quad over the base face
         * instead of replacing the base tile: the {@code overlay_*} variants.
         * Every partition point (atlas registration, resolver split, general-pool
         * forcing) keys off this, so a new variant cannot leak into the
         * replacement route and swap the base texture for the overlay tile.
         */
        public boolean isOverlayVariant() {
            return this == OVERLAY_CTM || this == OVERLAY_RANDOM || this == OVERLAY_REPEAT
                    || this == OVERLAY_FIXED;
        }

        static Method parse(String s) {
            // method= is required: a missing or blank value is a parse
            // failure the scanner refuses, not a 47-tile ctm rule.
            if (s == null || asciiTrim(s).isEmpty()) {
                return UNKNOWN;
            }
            return switch (asciiTrim(s).toLowerCase(Locale.ROOT)) {
                case "ctm" -> CTM;
                case "ctm_compact", "compact" -> CTM_COMPACT;
                case "overlay" -> OVERLAY;
                case "overlay_ctm" -> OVERLAY_CTM;
                case "overlay_random" -> OVERLAY_RANDOM;
                case "overlay_repeat" -> OVERLAY_REPEAT;
                case "overlay_fixed" -> OVERLAY_FIXED;
                case "random" -> RANDOM;
                case "repeat" -> REPEAT;
                case "fixed" -> FIXED;
                case "horizontal" -> HORIZONTAL;
                case "vertical" -> VERTICAL;
                case "horizontal+vertical", "horizontal_vertical", "vertical+horizontal" -> HORIZONTAL_VERTICAL;
                case "top" -> TOP;
                case "all" -> ALL;
                case "sides" -> SIDES;
                default -> UNKNOWN;
            };
        }
    }

    public enum Connect {
        BLOCK, MATERIAL, STATE, TILE, BLOCK_OR_MATERIAL, NONE, UNKNOWN;

        static Connect parse(String s) {
            if (s == null) {
                return BLOCK;
            }
            return switch (asciiTrim(s).toLowerCase(Locale.ROOT)) {
                case "block" -> BLOCK;
                case "material" -> MATERIAL;
                case "state" -> STATE;
                case "tile" -> TILE;
                case "blockormaterial" -> BLOCK_OR_MATERIAL;
                case "none" -> NONE;
                // An unrecognised connect= is a parse failure the scanner
                // refuses; only an absent connect= defaults (above).
                default -> UNKNOWN;
            };
        }
    }

    /** One inclusive {@code heights=} range; {@code min <= max}. */
    public record HeightRange(int min, int max) {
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
                parsePlainInt(asciiTrim(value));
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
                intValue(props, "randomLoops", 0));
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
            int loops = parsePlainInt(asciiTrim(value));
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
                switch (face.toLowerCase(Locale.ROOT)) {
                    case "all", "sides", "top", "bottom", "up", "down",
                            "north", "south", "east", "west" -> { }
                    default -> {
                        return "faces= has an unrecognised face '" + face + "'";
                    }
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
            String t = asciiTrim(token);
            // Plain digits only: parseInt would also accept a leading
            // '+' (+5) and signed zero (-0), landing them as the plain
            // form, mirroring tiles=/heights= ends.
            if (!t.isEmpty() && t.chars().allMatch(c -> c >= '0' && c <= '9')) {
                try {
                    Integer.parseInt(t);
                    continue;
                } catch (NumberFormatException e) {
                    return "weights= has a weight '" + token
                            + "' that is not a non-negative whole number";
                }
            }
            try {
                if (Integer.parseInt(t) < 0) {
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
            if (Character.isLetterOrDigit(c)) {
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
                parsePlainInt(asciiTrim(value));
            } catch (NumberFormatException e) {
                return key + "=" + value;
            }
        }
        for (String key : new String[] {"innerSeams", "linked"}) {
            String value = value(props, key);
            if (value == null) {
                continue;
            }
            switch (asciiTrim(value).toLowerCase(Locale.ROOT)) {
                case "true", "on", "yes", "false", "off", "no" -> {
                }
                default -> {
                    return key + "=" + value;
                }
            }
        }
        String symmetry = value(props, "symmetry");
        if (symmetry != null) {
            switch (asciiTrim(symmetry).toLowerCase(Locale.ROOT)) {
                case "none", "opposite", "all" -> {
                }
                default -> {
                    return "symmetry=" + symmetry;
                }
            }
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
        return switch (asciiTrim(symmetry).toLowerCase(Locale.ROOT)) {
            case "all" -> 6;
            case "opposite" -> 2;
            default -> 1;
        };
    }

    /**
     * Slot index for {@code method=random}: stable per position via
     * {@link WeightedRandomPicker}, or {@link TileRange#SKIP} when no slot
     * can be picked. The index itself, not the tile value at it: a named
     * tile ({@code tiles=grass_top1 grass_top2}) has no numeric value, and
     * returning one made every named random rule resolve to no tile.
     */
    public int randomSlot(int x, int y, int z, int face, long seed) {
        int groupedFace = face < 0 ? 0 : face / symmetry;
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
            HeightRange range = parseHeightRange(asciiTrim(token));
            if (range == null) {
                return null;
            }
            out.add(range);
        }
        return List.copyOf(out);
    }

    private static HeightRange parseHeightRange(String token) {
        // A parenthesised end is one number, sign included: (-64)-(-1).
        int dash;
        if (token.startsWith("(")) {
            int close = token.indexOf(')');
            if (close < 0) {
                return null;
            }
            if (close == token.length() - 1) {
                Integer single = parseHeight(token);
                return single == null ? null : new HeightRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            // Find the separator after index 0 so "-64-0" keeps its sign.
            dash = token.indexOf('-', 1);
            if (dash < 0) {
                Integer single = parseHeight(token);
                return single == null ? null : new HeightRange(single, single);
            }
        }
        Integer min = parseHeight(token.substring(0, dash));
        Integer max = parseHeight(token.substring(dash + 1));
        return min == null || max == null ? null
                : new HeightRange(Math.min(min, max), Math.max(min, max));
    }

    private static Integer parseHeight(String text) {
        String t = asciiTrim(text);
        boolean parenthesised = t.startsWith("(") && t.endsWith(")") && t.length() > 2;
        if (parenthesised) {
            t = t.substring(1, t.length() - 1);
        }
        // Ends are plain digits, a negative end only as -N (or (-N)):
        // parseInt would also accept a leading '+' (+64) and signed
        // zero (-0), landing them as the plain form, mirroring CIT
        // range ends.
        String digits = t.startsWith("-") ? t.substring(1) : t;
        if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')
                || (t.startsWith("-") && digits.chars().allMatch(c -> c == '0'))) {
            return null;
        }
        try {
            int value = Integer.parseInt(t);
            // Parentheses are only the negative-end spelling
            // ((-64)-(-1)); a parenthesised non-negative end such as
            // (64) or (-0) is garbled, not the plain 64/0 form.
            return parenthesised && value >= 0 ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
