package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
            if (s == null || s.isBlank()) {
                return UNKNOWN;
            }
            return switch (s.trim().toLowerCase(Locale.ROOT)) {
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
            return switch (s.trim().toLowerCase(Locale.ROOT)) {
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
            String value = props.get(key);
            if (value == null) {
                continue;
            }
            try {
                Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                return true;
            }
        }
        return false;
    }

    public static CtmRule parse(McPatcherProperties props, String sourceName) {
        List<Integer> tiles = TileRange.expand(props.tokens("tiles"));
        int[] weights = TileRange.weights(props.tokens("weights"), tiles.size());
        return new CtmRule(
                Method.parse(props.get("method")),
                List.copyOf(tiles),
                Connect.parse(props.get("connect") == null && props.tokens("matchBlocks").isEmpty()
                        && !props.tokens("matchTiles").isEmpty() ? "tile" : props.get("connect")),
                props.tokens("connect"),
                props.tokens("matchTiles"),
                props.tokens("matchBlocks"),
                props.tokens("faces"),
                props.tokens("biomes"),
                props.getInt("minHeight", Integer.MIN_VALUE),
                props.getInt("maxHeight", Integer.MAX_VALUE),
                weights,
                sourceName,
                props.getBoolean("innerSeams", false),
                symmetryDivisor(props.get("symmetry")),
                props.getBoolean("linked", false),
                props.getInt("weight", 0),
                parseHeights(props.tokens("heights")),
                props.getInt("randomLoops", 0));
    }

    /**
     * Whether {@code randomLoops=} is present but not a whole number in
     * {@code [0, MAX_RANDOM_LOOPS]}. {@link McPatcherProperties#getInt} reads a garbled value
     * as the default, which would apply a different decorrelation than the pack asked for.
     */
    public static boolean randomLoopsInvalid(McPatcherProperties props) {
        String value = props.get("randomLoops");
        if (value == null) {
            return false;
        }
        try {
            int loops = Integer.parseInt(value.trim());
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
        if (props.contains("heights") && props.tokens("heights").isEmpty()) {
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
        if (props.contains("faces")) {
            List<String> faces = props.tokens("faces");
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
        if (props.contains("biomes")) {
            List<String> biomes = props.tokens("biomes");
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
        if (!props.contains("weights")) {
            return null;
        }
        List<String> weights = props.tokens("weights");
        if (weights.isEmpty()) {
            return "weights= has no weight";
        }
        for (String token : weights) {
            try {
                if (Integer.parseInt(token.trim()) < 0) {
                    return "weights= has a negative weight '" + token + "'";
                }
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
            String value = props.get(key);
            if (value == null) {
                continue;
            }
            try {
                Integer.parseInt(value.trim());
            } catch (NumberFormatException e) {
                return key + "=" + value;
            }
        }
        for (String key : new String[] {"innerSeams", "linked"}) {
            String value = props.get(key);
            if (value == null) {
                continue;
            }
            switch (value.trim().toLowerCase(Locale.ROOT)) {
                case "true", "on", "yes", "false", "off", "no" -> {
                }
                default -> {
                    return key + "=" + value;
                }
            }
        }
        String symmetry = props.get("symmetry");
        if (symmetry != null) {
            switch (symmetry.trim().toLowerCase(Locale.ROOT)) {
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
        return switch (symmetry.trim().toLowerCase(Locale.ROOT)) {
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
            HeightRange range = parseHeightRange(token.trim());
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
        String t = text.trim();
        if (t.startsWith("(") && t.endsWith(")") && t.length() > 2) {
            t = t.substring(1, t.length() - 1);
        }
        try {
            return Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
