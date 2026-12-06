package org.soutalab.facet.core.mcpatcher;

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
        boolean linked) {

    public enum Method {
        CTM, CTM_COMPACT, OVERLAY, OVERLAY_CTM, RANDOM, REPEAT, FIXED,
        HORIZONTAL, VERTICAL, HORIZONTAL_VERTICAL, TOP, ALL, SIDES, UNKNOWN;

        static Method parse(String s) {
            if (s == null) {
                return CTM;
            }
            return switch (s.trim().toLowerCase(Locale.ROOT)) {
                case "ctm" -> CTM;
                case "ctm_compact", "compact" -> CTM_COMPACT;
                case "overlay" -> OVERLAY;
                case "overlay_ctm" -> OVERLAY_CTM;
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
        BLOCK, MATERIAL, STATE, TILE, BLOCK_OR_MATERIAL, NONE;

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
                default -> BLOCK;
            };
        }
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
                props.getBoolean("linked", false));
    }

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

    /** Slot for {@code method=random}: stable per position via {@link WeightedRandomPicker}. */
    public int randomSlot(int x, int y, int z, int face, long seed) {
        int groupedFace = face < 0 ? 0 : face / symmetry;
        int slot = WeightedRandomPicker.pickForPosition(weights, x, y, z, groupedFace, seed);
        return slot < 0 || slot >= tiles.size() ? TileRange.SKIP : tiles.get(slot);
    }

    public boolean heightMatches(int y) {
        return y >= minHeight && y <= maxHeight;
    }
}
