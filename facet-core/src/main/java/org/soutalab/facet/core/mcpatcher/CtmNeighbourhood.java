package org.soutalab.facet.core.mcpatcher;

/**
 * The 8-neighbour connection judgement for {@code method=ctm} (47 tiles),
 * plus the smaller face-plane masks the other connecting methods use.
 *
 * <p>The mask is taken in the plane of the face being drawn, clockwise
 * from the top: {@code N, NE, E, SE, S, SW, W, NW} in bits 0..7, where
 * "top" is the face's local up direction. A diagonal neighbour only
 * changes the picture when both of its adjacent edge neighbours also
 * connect, so the mask is first <em>reduced</em> by clearing such
 * unsupported corners — the 256 raw masks collapse to exactly 47
 * reduced masks. The reduced masks map to the slot order used by
 * MCPatcher and OptiFine CTM sheets.</p>
 */
public final class CtmNeighbourhood {

    public static final int N = 1 << 0;
    public static final int NE = 1 << 1;
    public static final int E = 1 << 2;
    public static final int SE = 1 << 3;
    public static final int S = 1 << 4;
    public static final int SW = 1 << 5;
    public static final int W = 1 << 6;
    public static final int NW = 1 << 7;

    // N, NE, E, SE, S, SW, W, NW bits, indexed by the pack's tiles= slot.
    private static final int[] MASK_BY_SLOT = {
            0, 4, 68, 64, 20, 80, 21, 84, 87, 93, 245, 215,
            16, 28, 124, 112, 5, 65, 69, 81, 213, 117, 125, 95,
            17, 31, 255, 241, 29, 116, 23, 92, 247, 223, 119, 221,
            1, 7, 199, 193, 71, 209, 197, 113, 253, 127, 85
    };
    private static final int[] TILE_INDEX = new int[256];

    static {
        for (int slot = 0; slot < MASK_BY_SLOT.length; slot++) {
            TILE_INDEX[MASK_BY_SLOT[slot]] = slot;
        }
    }

    private CtmNeighbourhood() {
    }

    /** Clears a corner bit unless both edge neighbours adjacent to it are set. */
    public static int reduce(int mask) {
        int m = mask & 0xFF;
        if ((m & NE) != 0 && (m & (N | E)) != (N | E)) {
            m &= ~NE;
        }
        if ((m & SE) != 0 && (m & (S | E)) != (S | E)) {
            m &= ~SE;
        }
        if ((m & SW) != 0 && (m & (S | W)) != (S | W)) {
            m &= ~SW;
        }
        if ((m & NW) != 0 && (m & (N | W)) != (N | W)) {
            m &= ~NW;
        }
        return m;
    }

    /** Tile index 0..46 for {@code method=ctm} from a raw 8-neighbour mask. */
    public static int tileIndex47(int mask) {
        return TILE_INDEX[reduce(mask)];
    }

    // The primary tile of the `overlay` method for each set of connected
    // edge neighbours, indexed by (N=1, E=2, S=4, W=8). The grammar's
    // overlay is a composition, not a single tile: the reference renderer
    // stacks several of the 17 tiles on one face (two single-edge tiles
    // for opposite edges, a corner tile on top of a pair tile when the
    // far diagonal also connects, corner tiles 0/2/14/16 for a diagonal
    // whose edge neighbours do not connect but the base block continues
    // past one of them). This table gives the first tile of that stack —
    // the only one a one-quad-per-face seat can name — in the reference
    // emission order (W, E, S, N). Patterns with no edge neighbour have
    // no primary tile: their only possible paint is a corner tile, which
    // also depends on the base-continuation mask this function does not
    // receive, so they yield -1 instead of guessing.
    private static final int[] TILE_INDEX_17 = {
            -1, 15, 7, 10, 1, 1, 3, 12, 9, 11, 9, 13, 4, 6, 5, 8
    };

    /**
     * The primary tile index 0..16 for {@code method=overlay} from a raw
     * 8-neighbour mask, or -1 when the pattern paints no primary tile.
     * Only the four edge neighbours decide; diagonal bits never change
     * the result (they only add corner tiles to the reference renderer's
     * stack, a composition the multi-tile seat owns).
     */
    public static int tileIndex17(int mask) {
        int edges = ((mask & N) != 0 ? 1 : 0) | ((mask & E) != 0 ? 2 : 0)
                | ((mask & S) != 0 ? 4 : 0) | ((mask & W) != 0 ? 8 : 0);
        return TILE_INDEX_17[edges];
    }

    /** The reduced 8-neighbour mask of one tile slot (0..46): the inverse of {@link #tileIndex47}. */
    public static int slotMask(int slot) {
        return MASK_BY_SLOT[requireSlot(slot)];
    }

    // Every producer hands over a slot tileIndex47 returned or a
    // distinctTiles() loop index, and a quadrant literal or 0..3 loop
    // index. A slot outside the frozen table died as an unnamed
    // array-index error, and a quadrant outside 0..3 silently wrapped
    // through its two bits onto another corner (4 read as TL, -1 as
    // BR), painting the wrong compact source with no diagnostic.
    // Refuse both by name with the value.
    private static int requireSlot(int slot) {
        if (slot < 0 || slot >= MASK_BY_SLOT.length) {
            throw new IllegalArgumentException(
                    "CtmNeighbourhood slot must be in 0.." + (MASK_BY_SLOT.length - 1) + ": " + slot);
        }
        return slot;
    }

    public static int distinctTiles() {
        return MASK_BY_SLOT.length;
    }

    /** Compact source tile at one quarter of the sprite, in TL, TR, BL, BR order. */
    public static int compactTile(int slot, int quadrant) {
        if (quadrant < 0 || quadrant > 3) {
            throw new IllegalArgumentException(
                    "CtmNeighbourhood quadrant must be in 0..3 (TL, TR, BL, BR): " + quadrant);
        }
        int mask = MASK_BY_SLOT[requireSlot(slot)];
        boolean left = (quadrant & 1) == 0;
        boolean top = (quadrant & 2) == 0;
        boolean horizontal = (mask & (left ? W : E)) != 0;
        boolean vertical = (mask & (top ? N : S)) != 0;
        int corner = top ? (left ? NW : NE) : (left ? SW : SE);
        if (horizontal && vertical) {
            return (mask & corner) != 0 ? 1 : 4;
        }
        return horizontal ? 3 : vertical ? 2 : 0;
    }
}
