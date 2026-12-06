package org.soutalab.facet.core.mcpatcher;

/**
 * Chooses the tile slot of one face for a scanned CTM rule, per method.
 *
 * <p>The mask follows sprite-local directions. Compact rules may supply a
 * 47-slot table of precomposed sprites from the atlas loader.</p>
 */
public final class CtmTileSelector {

    public static final int NO_TILE = -1;

    private CtmTileSelector() {
    }

    /**
     * @param scanned  the rule being applied
     * @param mask     face-plane neighbour mask ({@link CtmNeighbourhood})
     * @param x        block position (random / repeat determinism)
     * @param y        block position
     * @param z        block position
     * @param face     face ordinal, feeds the random pick
     * @param seed     per-rule seed for {@code method=random}
     * @param patternU face-plane pattern coordinate for {@code repeat}
     * @param patternV face-plane pattern coordinate for {@code repeat}
     * @param linkedX  representative coordinate for {@code linked=true}
     *                 (the caller replaces the block position per the
     *                 grammar's linked rules; ignored otherwise)
     * @param linkedY  representative coordinate, see {@code linkedX}
     * @param linkedZ  representative coordinate, see {@code linkedX}
     * @param patternUOpposite pattern coordinate of the opposite-paired
     *                 face ({@code face & ~1}); {@code repeat} rules with
     *                 {@code symmetry=opposite} read the pattern through
     *                 the paired face, as the originals mask the face
     *                 before computing it
     * @param patternVOpposite pattern coordinate, see {@code patternUOpposite}
     * @return slot into {@code scanned.tiles()}, or {@link #NO_TILE}
     */
    /** Selection without linked / opposite-pattern data: both default to the face's own values. */
    public static int select(ScannedCtmRule scanned, int mask, int x, int y, int z,
                             int face, long seed, int patternU, int patternV) {
        return select(scanned, mask, x, y, z, face, seed, patternU, patternV,
                x, y, z, patternU, patternV);
    }

    public static int select(ScannedCtmRule scanned, int mask, int x, int y, int z,
                             int face, long seed, int patternU, int patternV,
                             int linkedX, int linkedY, int linkedZ,
                             int patternUOpposite, int patternVOpposite) {
        CtmRule rule = scanned.rule();
        return switch (rule.method()) {
            case CTM -> CtmNeighbourhood.tileIndex47(mask);
            case HORIZONTAL -> horizontalSlot(mask);
            case VERTICAL -> verticalSlot(mask);
            case HORIZONTAL_VERTICAL -> hvSlot(mask, scanned.verticalFirst());
            case TOP -> face >= 2 && (mask & CtmNeighbourhood.N) != 0 ? 0 : NO_TILE;
            case ALL, FIXED -> 0;
            case SIDES -> face >= 2 ? 0 : NO_TILE;
            case RANDOM -> {
                int slot = rule.linked()
                        ? rule.randomSlot(linkedX, linkedY, linkedZ, face, seed)
                        : rule.randomSlot(x, y, z, face, seed);
                yield slot == TileRange.SKIP ? NO_TILE : indexOfTile(rule, slot);
            }
            case REPEAT -> {
                int w = scanned.repeatWidth();
                int h = scanned.repeatHeight();
                int pu = rule.symmetry() == 2 ? patternUOpposite : patternU;
                int pv = rule.symmetry() == 2 ? patternVOpposite : patternV;
                yield Math.floorMod(pu, w) + w * Math.floorMod(pv, h);
            }
            case CTM_COMPACT -> compactSlot(scanned, mask);
            case OVERLAY_CTM -> scanned.cutoutOverlay() ? CtmNeighbourhood.tileIndex47(mask) : NO_TILE;
            case OVERLAY, UNKNOWN -> NO_TILE;
        };
    }

    static int horizontalSlot(int mask) {
        return lineSlot(mask, CtmNeighbourhood.W, CtmNeighbourhood.E);
    }

    static int verticalSlot(int mask) {
        return lineSlot(mask, CtmNeighbourhood.S, CtmNeighbourhood.N);
    }

    private static int lineSlot(int mask, int first, int second) {
        if ((mask & first) != 0) {
            return (mask & second) != 0 ? 1 : 2;
        }
        return (mask & second) != 0 ? 0 : 3;
    }

    private static int hvSlot(int mask, boolean verticalFirst) {
        int horizontal = horizontalSlot(mask);
        int vertical = verticalSlot(mask);
        int primary = verticalFirst ? vertical : horizontal;
        int secondary = verticalFirst ? horizontal : vertical;
        return primary != 3 ? primary : secondary == 3 ? 3 : secondary + 4;
    }

    private static int compactSlot(ScannedCtmRule scanned, int mask) {
        int slot = CtmNeighbourhood.tileIndex47(mask);
        if (scanned.tiles().size() == 47) {
            return slot;
        }
        int first = CtmNeighbourhood.compactTile(slot, 0);
        for (int quadrant = 1; quadrant < 4; quadrant++) {
            if (CtmNeighbourhood.compactTile(slot, quadrant) != first) {
                return NO_TILE;
            }
        }
        return first;
    }

    /** randomSlot returns a tile value; the slot is its position in the expanded list. */
    private static int indexOfTile(CtmRule rule, int tileValue) {
        for (int i = 0; i < rule.tiles().size(); i++) {
            if (rule.tiles().get(i) == tileValue) {
                return i;
            }
        }
        return NO_TILE;
    }
}
