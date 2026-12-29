package org.soutalab.facet.core.mcpatcher;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/**
 * One texture that the CTM mod ({@code team.chisel.ctm}) draws through its
 * {@code "ctm"} section of a {@code .png.mcmeta} file, in the subset Facet
 * draws itself on the static terrain route instead of capturing the block's
 * quads cell by cell on the main thread.
 *
 * <p>The supported subset is the part of the CTM mod whose output is a pure
 * function of the block position and the block states around it:</p>
 * <ul>
 *   <li>{@code ctm} - joined textures from the base sprite plus one sheet
 *       twice its size; drawn as a {@link CtmRule.Method#CTM_COMPACT} rule
 *       that joins equal block states and does not join through a covered
 *       face (the mod's default obscured-face check);</li>
 *   <li>{@code pattern} (or {@code v}) - a fixed grid tiled across the world;</li>
 *   <li>{@code random} (or {@code r}) - a grid cell chosen per block face;</li>
 *   <li>{@code ar} - Chisel's alternating random: one quarter of a 2x2
 *       texture chosen per block;</li>
 *   <li>{@code ctmh} (or {@code ctm_horizontal}) and Chisel's {@code sctm} -
 *       one quarter of a 2x2 texture chosen from the face's neighbours, drawn
 *       as a 47-slot {@link CtmRule.Method#CTM_COMPACT} rule whose slots name
 *       the quarters; {@code sctm} always joins through a covered face;</li>
 *   <li>{@code ctmv} (or {@code pillar}) - a cap sprite plus one quarter of a
 *       2x2 sheet, chosen from the same-state neighbours (and theirs) by
 *       {@link #pillarFace}, with the quad rotation the mod applies;</li>
 *   <li>{@code edges} - a special case of {@code ctm} for a block that changes
 *       based on its surroundings: two extra textures, a sheet of 16 submap
 *       cells and one texture for a fully obscured face. Drawn as a
 *       {@link CtmRule.Method#CTM_COMPACT} rule over tiles composed from the
 *       base sprite and the sheet by {@link #edgesQuadrants}, with the
 *       obscured tile drawn whole when the facing neighbour joins the face;</li>
 *   <li>{@code edges_full} - the {@code edges} use case with one extra
 *       texture: a 4x4 sheet whose single cell, chosen per face by
 *       {@link #edgesFullCell}, is stretched over the whole face instead of
 *       being composed quadrant by quadrant. Drawn as a
 *       {@link CtmRule.Method#CTM_COMPACT} rule over the stretched cells,
 *       with the centre cell drawn whole on a fully obscured face;</li>
 *   <li>{@code eldritch} - Chisel's temple-block type: the base sprite,
 *       whose face the mod splits into quadrants and warps by shifting the
 *       centre vertex's UV by {@link #eldritchCentreOffset}. Facet takes
 *       the texture onto the static route and draws the base sprite; the
 *       warp itself needs a mesher subdivision seat and is not applied
 *       yet (issue #2114), so an eldritch face currently draws unwarped -
 *       the same picture the block shows without the CTM mod;</li>
 *   <li>{@code normal} (or no type) - the plain sprite;</li>
 *   <li>a {@code proxy} key instead of a type - the face draws another
 *       texture entirely, with that texture's own {@code "ctm"} section
 *       (Mekanism's multiblock sides). Facet draws it when the target is a
 *       texture it already draws, or a plain sprite it can swap in; see
 *       {@link #resolveProxy}.</li>
 * </ul>
 * A joined texture also takes the mod's join options ({@link Joins}):
 * {@code ignore_states}, {@code connect_inside} and {@code connect_to}. A
 * render {@code layer} and a {@code light} level are properties of the block's
 * quads, not of the tile, and are judged where the block is. Anything else
 * ({@code use_actual_state}, offsets, other types) is
 * unsupported and keeps the block on the dynamic route, which asks the CTM mod
 * for its quads.
 *
 * <p>The tile pickers reproduce CTM 1.0.2.31's {@code TextureContextGrid}
 * classes exactly, so Facet draws the same tile the mod would.</p>
 *
 * @param type   the supported texture type
 * @param sprite the original sprite name ({@code namespace:path}), as the block model names it
 * @param width  grid columns ({@code pattern}/{@code random}), else 1
 * @param height grid rows ({@code pattern}/{@code random}), else 1
 * @param tiles  grid tiles in row-major order ({@code pattern}/{@code random}); for {@code ctm},
 *               the five compact sources: base, joined, vertical, horizontal, inner corner;
 *               for {@code ctmv}, the cap then the sheet quarters in row-major order
 * @param joins  how a {@code ctm} texture joins its neighbours; {@link Joins#DEFAULT} otherwise
 */
public record ModCtmTexture(Type type, String sprite, int width, int height, List<TileRef> tiles, Joins joins) {

    /**
     * {@code HORIZONTAL} is the mod's {@code ctmh} ({@code ctm_horizontal}) and {@code SIMPLE} is
     * Chisel's {@code sctm}: both draw one quarter of a 2x2 sheet, chosen from the face's
     * neighbours.
     */
    public enum Type { PLAIN, CTM, PATTERN, RANDOM, ALTERNATE, HORIZONTAL, SIMPLE, PILLAR, PROXY, EDGES, EDGES_FULL, ELDRITCH }

    /** The {@code extra} keys the CTM mod reads for every texture type, which Facet carries too. */
    private static final Set<String> ANY_TYPE_KEYS = Set.of("light");

    /** The {@code extra} keys of a {@code ctm} texture: its light and its join options. */
    private static final Set<String> JOINED_KEYS = Set.of("light", "ignore_states", "connect_inside", "connect_to",
            "use_actual_state");

    /** The {@code extra} keys of a {@code pattern} or {@code random} texture: its light and grid size. */
    private static final Set<String> GRID_KEYS = Set.of("light", "size", "width", "height");

    /**
     * Reusable per-thread random for the tile pickers. Every call seeds it with
     * the mod's exact seed and then draws its sequence, matching a freshly
     * seeded Random without allocating one per face. Thread-local keeps mesh
     * workers isolated; {@link Random#setSeed(long)} resets the cached gaussian
     * state as well.
     */
    private static final ThreadLocal<Random> SCRATCH_RANDOM =
            ThreadLocal.withInitial(Random::new);

    public ModCtmTexture {
        // type picks the tile picker and sprite is the name the atlas
        // registers and looks the texture up by: a null type died unnamed
        // in the first switch on it and a null or blank sprite froze a
        // texture no lookup could ever name. No producer makes either --
        // the atlas reader returns early when supportedType finds no
        // supported type and passes the sprite name it read the section
        // from -- so refuse them by name, like the grid extents below.
        Objects.requireNonNull(type, "ModCtmTexture type");
        if (sprite == null || sprite.isBlank()) {
            throw new IllegalArgumentException(
                    "ModCtmTexture sprite must not be null or blank: " + sprite);
        }
        // width/height are the grid extents (1 for a non-grid texture), and
        // the pattern/random tile pickers divide by them: a zero extent died
        // unnamed in that arithmetic (or in Random.nextInt) and a negative
        // one picked a wrong or negative slot. No producer makes either --
        // the atlas reader passes 1, 2 for a quartered sheet, or a grid size
        // its cell check already proved positive -- so refuse them by name.
        if (width < 1) {
            throw new IllegalArgumentException(
                    "ModCtmTexture width must be at least 1: " + width);
        }
        if (height < 1) {
            throw new IllegalArgumentException(
                    "ModCtmTexture height must be at least 1: " + height);
        }
        tiles = List.copyOf(tiles);
        joins = joins == null ? Joins.DEFAULT : joins;
    }

    public ModCtmTexture(Type type, String sprite, int width, int height, List<TileRef> tiles) {
        this(type, sprite, width, height, tiles, Joins.DEFAULT);
    }

    /**
     * How a {@code ctm} texture joins, as CTM 1.0.2.31's {@code TextureCTM} reads its
     * {@code extra} object and {@code CTMLogic} applies it.
     *
     * @param ignoreStates  {@code ignore_states}: join any state of the same block, not only an
     *                      equal state ({@code StateComparisonCallback.DEFAULT})
     * @param connectInside {@code connect_inside}: whether the texture joins across a covered
     *                      face; {@code null} follows the mod's {@code connectInsideCTM} setting
     * @param connectTo     {@code connect_to}: when not empty, the blocks it joins to instead of
     *                      the state comparison (the mod tests only the neighbour against them)
     */
    public record Joins(boolean ignoreStates, Boolean connectInside, List<ConnectTo> connectTo) {
        public static final Joins DEFAULT = new Joins(false, null, List.of());

        public Joins {
            connectTo = List.copyOf(connectTo);
        }

        /** Whether the texture joins across a covered face under the mod's {@code connectInsideCTM}. */
        public boolean connectsInside(boolean setting) {
            return connectInside == null ? setting : connectInside;
        }
    }

    /**
     * One {@code connect_to} entry: a block, and optionally the values each named property may
     * take ({@code "predicate": {"variation": ["0", "1"]}}); a neighbour matches when it is that
     * block and every listed property has one of the listed values.
     */
    public record ConnectTo(String block, Map<String, Set<String>> properties) {
        public ConnectTo {
            properties = copyProperties(properties);
        }

        /**
         * Deep copy of one entry's predicate table. {@link Map#copyOf} copied
         * only the outer map, so each property's value set stayed a mutable
         * alias: a caller keeping the source sets (or any holder reaching a
         * set through the record accessor) could add or remove a matching
         * value after construction, while the outer map refused the same
         * write. That also moved this record's equality and hash under the
         * terrain route, which keys its per-{@link Joins} match cache on
         * them. The copy keeps the order the table was built in and keeps
         * {@link Map#copyOf}'s refusal of a null property name or a null
         * value set; the values inside a set are copied as built.
         */
        private static Map<String, Set<String>> copyProperties(
                Map<String, Set<String>> source) {
            Map<String, Set<String>> copy = new LinkedHashMap<>(source.size());
            for (Map.Entry<String, Set<String>> entry : source.entrySet()) {
                copy.put(Objects.requireNonNull(entry.getKey()),
                        Collections.unmodifiableSet(new LinkedHashSet<>(
                                Objects.requireNonNull(entry.getValue()))));
            }
            return Collections.unmodifiableMap(copy);
        }
    }

    /**
     * The supported type of one {@code "ctm"} metadata section, or {@code null}
     * when the section uses anything Facet does not draw itself. An animated
     * picture is no bar for any type: its tiles are composed per frame and
     * registered as animated sprites where the atlas is built, and a picture
     * that cannot be composed that way (sources on different timelines, frame
     * data past the budget) is refused there instead.
     *
     * @param type      the section's {@code type}, or {@code null} when absent
     * @param textures  how many extra textures the section lists
     * @param extraKeys the keys of the section's {@code extra} object
     */
    public static Type supportedType(String type, int textures, Set<String> extraKeys) {
        // Compared in place, as CtmRule's keyword scans already are:
        // every section paid a lower-cased copy of its type just to
        // switch on these names. No name contains k, so the Kelvin
        // sign String.toLowerCase folds to k never landed as one
        // either; dotted capital I folds to i plus a combining dot,
        // never the plain i in pillar/eldritch, and fullwidth/long-s
        // spellings likewise stay unrecognised, exactly as the
        // lower-cased switch ruled them. No trim either way: a padded
        // type stayed unrecognised before and still does.
        if (type == null || asciiEqualsIgnoreCase("normal", type)) {
            return ANY_TYPE_KEYS.containsAll(extraKeys) && textures == 0 ? Type.PLAIN : null;
        }
        if (asciiEqualsIgnoreCase("ctm", type)) {
            return JOINED_KEYS.containsAll(extraKeys) && textures == 1 ? Type.CTM : null;
        }
        if (asciiEqualsIgnoreCase("edges", type)) {
            return JOINED_KEYS.containsAll(extraKeys) && textures == 2 ? Type.EDGES : null;
        }
        if (asciiEqualsIgnoreCase("edges_full", type)) {
            return JOINED_KEYS.containsAll(extraKeys) && textures == 1 ? Type.EDGES_FULL : null;
        }
        if (asciiEqualsIgnoreCase("ctmh", type)
                || asciiEqualsIgnoreCase("ctm_horizontal", type)) {
            return JOINED_KEYS.containsAll(extraKeys) && textures == 0 ? Type.HORIZONTAL : null;
        }
        if (asciiEqualsIgnoreCase("sctm", type)) {
            return JOINED_KEYS.containsAll(extraKeys) && textures == 0 ? Type.SIMPLE : null;
        }
        if (asciiEqualsIgnoreCase("ctmv", type) || asciiEqualsIgnoreCase("pillar", type)) {
            return ANY_TYPE_KEYS.containsAll(extraKeys) && textures == 1 ? Type.PILLAR : null;
        }
        if (asciiEqualsIgnoreCase("pattern", type) || asciiEqualsIgnoreCase("v", type)) {
            return textures == 0 && GRID_KEYS.containsAll(extraKeys) ? Type.PATTERN : null;
        }
        if (asciiEqualsIgnoreCase("random", type) || asciiEqualsIgnoreCase("r", type)) {
            return textures == 0 && GRID_KEYS.containsAll(extraKeys) ? Type.RANDOM : null;
        }
        if (asciiEqualsIgnoreCase("ar", type)) {
            return textures == 0 && ANY_TYPE_KEYS.containsAll(extraKeys) ? Type.ALTERNATE : null;
        }
        if (asciiEqualsIgnoreCase("eldritch", type)) {
            return textures == 0 && ANY_TYPE_KEYS.containsAll(extraKeys) ? Type.ELDRITCH : null;
        }
        return null;
    }

    /** Whether {@code value} spells the lower-case ASCII {@code keyword}, in any ASCII case. */
    private static boolean asciiEqualsIgnoreCase(String keyword, String value) {
        if (value.length() != keyword.length()) {
            return false;
        }
        for (int i = 0; i < keyword.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (c != keyword.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** Whether a {@code "ctm"} section is a proxy section: a {@code proxy} key and nothing
     *  else beside {@code ctm_version}, as the CTM mod's metadata format requires. */
    public static boolean proxySection(Set<String> ctmKeys) {
        return ctmKeys.contains("proxy")
                && Set.of("ctm_version", "proxy").containsAll(ctmKeys);
    }

    /** How a proxy texture resolves: draw the target's own texture, swap in its plain
     *  sprite, or leave the face with the CTM mod. */
    public enum ProxyOutcome { DRAWN, PLAIN, REFUSED }

    /** A proxy resolution: the outcome and the final target sprite it names. */
    public record ProxyResolution(ProxyOutcome outcome, String target) {
    }

    /**
     * Resolves one proxy sprite through any chain of proxies to its final
     * target. The target is drawn as itself when Facet already draws it
     * ({@code drawn}: joined, grid, quartered or pillar textures, whose
     * tiles the alias reuses, so a proxy adds no atlas cost of its own), or
     * swapped in as a plain sprite when it has no {@code "ctm"} section or a
     * plain one ({@code known} true without being drawn). A cycle, or a
     * target Facet leaves with the CTM mod ({@code known} false), refuses:
     * drawing the target's base sprite there would lose the joining the mod
     * would have drawn. Whether a plain target's picture exists is the
     * caller's check.
     */
    public static ProxyResolution resolveProxy(String sprite, Map<String, String> proxies,
                                               Set<String> drawn, Map<String, Boolean> known) {
        var seen = new java.util.HashSet<String>();
        String target = sprite;
        while (proxies.containsKey(target)) {
            if (!seen.add(target)) {
                return new ProxyResolution(ProxyOutcome.REFUSED, target);
            }
            target = proxies.get(target);
        }
        if (drawn.contains(target)) {
            return new ProxyResolution(ProxyOutcome.DRAWN, target);
        }
        Boolean targetKnown = known.get(target);
        return new ProxyResolution(
                targetKnown == null || targetKnown ? ProxyOutcome.PLAIN : ProxyOutcome.REFUSED,
                target);
    }

    /** The tile index for one face of the block at {@code (x, y, z)}; {@code -1} for types without a grid. */
    public int gridTile(int face, int x, int y, int z, long positionRandom) {
        return switch (type) {
            case PROXY, ELDRITCH -> 0;
            case PATTERN -> patternTile(face, x, y, z, width, height);
            case RANDOM -> randomTile(positionRandom, face, width, height);
            case ALTERNATE -> alternateTile(positionRandom, x, y, z);
            default -> -1;
        };
    }

    /**
     * CTM's {@code TextureContextGrid.Patterned}: the grid cell of one face,
     * {@code row * width + column}. {@code face} is the {@code EnumFacing}
     * ordinal (down, up, north, south, west, east).
     */
    public static int patternTile(int face, int x, int y, int z, int width, int height) {
        int column;
        int row;
        if (face == 0 || face == 1) {
            column = x % width;
            row = ((face == 1 ? 1 : -1) * z + 1) % height;
        } else if (face == 2 || face == 3) {
            column = x % width;
            row = -y % height;
        } else {
            column = (z + 1) % width;
            row = -y % height;
        }
        if (face == 2 || face == 5) {
            column = (width - column - 1) % width;
        }
        if (column < 0) {
            column += width;
        }
        if (row < 0) {
            row += height;
        }
        return row * width + column;
    }

    /**
     * CTM's {@code TextureContextGrid.Random}: the grid cell of one face,
     * {@code row * width + column}, from Minecraft's position random of the
     * block ({@code MathHelper.getPositionRandom}).
     */
    public static int randomTile(long positionRandom, int face, int width, int height) {
        Random random = SCRATCH_RANDOM.get();
        random.setSeed(positionRandom + face);
        random.nextBoolean();
        int column = random.nextInt(width);
        int row = random.nextInt(height);
        return row * width + column;
    }

    /**
     * Chisel's {@code BlockRenderContextAlterR}: the quarter of a 2x2 texture one
     * block shows on every face, {@code row * 2 + column}. The row is random per
     * block ({@code MathHelper.getPositionRandom}); the column alternates with the
     * parity of x, y and z, so neighbours never repeat a quarter along an axis.
     */
    public static int alternateTile(long positionRandom, int x, int y, int z) {
        Random random = SCRATCH_RANDOM.get();
        random.setSeed(positionRandom);
        random.nextBoolean();
        int row = random.nextInt(2);
        boolean even = true;
        if (x % 2 == 0) {
            even = !even;
        }
        if (y % 2 == 0) {
            even = !even;
        }
        if (z % 2 == 0) {
            even = !even;
        }
        return row * 2 + (even ? 0 : 1);
    }

    /**
     * The centre-vertex UV offset of one face of an {@code eldritch} texture,
     * in sprite-local units, as CTM 1.0.2.31's {@code TextureEldritch}
     * computes it: the face is subdivided into quadrants and the one vertex
     * that is interior on both axes - the face centre - has its UV shifted
     * by two gaussian draws scaled by 0.08. The random is seeded with
     * {@code MathHelper.getPositionRandom} of the position wrapped into an
     * 8-block cube ({@code pos & 7} per axis, {@code TextureTypeEldritch.Context})
     * plus the {@code EnumFacing} ordinal, and the draws are taken in
     * {@code offsetRand} order (u first, then v). {@code positionRandom} is
     * that wrapped position random; the caller wraps the position.
     *
     * @param out receives {@code {offsetU, offsetV}} to add to the centre UV (0.5, 0.5)
     */
    public static void eldritchCentreOffset(long positionRandom, int face, float[] out) {
        Random random = SCRATCH_RANDOM.get();
        random.setSeed(positionRandom + face);
        out[0] = (float) random.nextGaussian() * 0.08f;
        out[1] = (float) random.nextGaussian() * 0.08f;
    }

    /** Whether the texture joins its neighbours: {@code ctm}, {@code ctmh}, {@code sctm},
     *  {@code edges} and {@code edges_full}. */
    public boolean isJoined() {
        return type == Type.CTM || type == Type.HORIZONTAL || type == Type.SIMPLE || type == Type.EDGES
                || type == Type.EDGES_FULL;
    }

    // CTMLogic's submap tables, in its quadrant order (bottom-left, bottom-right,
    // top-right, top-left): the sheet cell a fully connected quadrant uses, and
    // the base-sprite quadrant (16..19 in CTMLogic.uvs) an unconnected one uses.
    private static final int[] EDGES_OFFSETS = {4, 5, 1, 0};
    private static final int[] EDGES_BASE = {18, 19, 17, 16};
    // Per CTMLogic quadrant: the face-plane edge bits (CtmNeighbourhood) of its
    // first edge, second edge and diagonal, in submapMap order.
    private static final int[][] EDGES_DIRS = {
            {CtmNeighbourhood.S, CtmNeighbourhood.W, CtmNeighbourhood.SW},
            {CtmNeighbourhood.S, CtmNeighbourhood.E, CtmNeighbourhood.SE},
            {CtmNeighbourhood.N, CtmNeighbourhood.E, CtmNeighbourhood.NE},
            {CtmNeighbourhood.N, CtmNeighbourhood.W, CtmNeighbourhood.NW}};

    /**
     * The submap index (CTM 1.0.2.31 {@code CTMLogic.uvs}: 0..15 a cell of the
     * edges sheet, 16..19 a quadrant of the base sprite) that an {@code edges}
     * texture draws in one quadrant of one face, from the face's neighbour
     * mask. This is {@code CTMLogic.fillSubmaps} with
     * {@code TextureTypeEdges.CTMLogicEdges.fillSubmaps} on top: a quadrant
     * connected along both edges and its diagonal, or - the edges special
     * case - along its diagonal alone, uses its offset cell; a quadrant
     * connected along one or both edges (but not all three) uses the offset
     * plus 2 for its first edge and 8 for its second; an unconnected quadrant
     * keeps its base-sprite quadrant.
     *
     * @param quadrant CTMLogic's quadrant order: 0 bottom-left, 1 bottom-right,
     *                 2 top-right, 3 top-left
     * @param mask     face-plane neighbour mask ({@link CtmNeighbourhood})
     */
    public static int edgesSubmap(int quadrant, int mask) {
        int[] dirs = EDGES_DIRS[quadrant];
        boolean first = (mask & dirs[0]) != 0;
        boolean second = (mask & dirs[1]) != 0;
        boolean diagonal = (mask & dirs[2]) != 0;
        if (!first && !second) {
            return diagonal ? EDGES_OFFSETS[quadrant] : EDGES_BASE[quadrant];
        }
        if (first && second && diagonal) {
            return EDGES_OFFSETS[quadrant];
        }
        return EDGES_OFFSETS[quadrant] + (first ? 2 : 0) + (second ? 8 : 0);
    }

    /**
     * The four submap indices of one face of an {@code edges} texture, in
     * Facet's quadrant order (top-left, top-right, bottom-left, bottom-right,
     * as {@link CtmNeighbourhood#compactTile} numbers them), for the
     * neighbourhood slot's mask ({@link CtmNeighbourhood#slotMask}). The slot
     * system reduces the mask first, so a diagonal with neither adjacent edge
     * connected is cleared before this is called and its quadrant keeps the
     * base sprite - the same reduction every other joined type in Facet
     * applies; the reference's diagonal-alone cell is the one case that
     * reduction cannot express.
     */
    public static int[] edgesQuadrants(int slot) {
        int mask = CtmNeighbourhood.slotMask(slot);
        return new int[]{
                edgesSubmap(3, mask), edgesSubmap(2, mask),
                edgesSubmap(0, mask), edgesSubmap(1, mask)};
    }

    /** The sheet cell an {@code edges_full} face draws when it is fully obscured: {@code X4[2][1]}. */
    public static final int EDGES_FULL_OBSCURED_CELL = 9;

    /** {@link #edgesFullCell} result for a face that draws its sheet whole (the reference's
     *  {@code Submap.X1} fallback, kept for branch completeness). */
    public static final int EDGES_FULL_WHOLE_SHEET = 16;

    /**
     * The sheet cell of an {@code edges_full} texture for one face, as CTM
     * 1.0.2.31's {@code TextureEdgesFull.transformQuad} picks it: -1 when the
     * face has no connection and is not obscured (the base sprite, whole),
     * else a cell of the 4x4 sheet in row-major order from the sheet's top
     * ({@code Submap.X4[row][col]} is cell {@code row * 4 + col}), or
     * {@link #EDGES_FULL_WHOLE_SHEET} for the reference's whole-sheet
     * fallback. The four edge directions first extend through their diagonal
     * pairs (top also connects when both top diagonals do, and so on), so a
     * face ringed on one axis, or fully obscured, takes the centre cell 9.
     *
     * @param mask     face-plane neighbour mask ({@link CtmNeighbourhood})
     * @param obscured whether the face's facing neighbour joins the face
     *                 ({@code CTMLogicEdges.isObscured})
     */
    public static int edgesFullCell(int mask, boolean obscured) {
        if (!obscured && mask == 0) {
            return -1;
        }
        int n = CtmNeighbourhood.N;
        int ne = CtmNeighbourhood.NE;
        int e = CtmNeighbourhood.E;
        int se = CtmNeighbourhood.SE;
        int s = CtmNeighbourhood.S;
        int sw = CtmNeighbourhood.SW;
        int w = CtmNeighbourhood.W;
        int nw = CtmNeighbourhood.NW;
        boolean top = (mask & n) != 0 || (mask & (nw | ne)) == (nw | ne);
        boolean right = (mask & e) != 0 || (mask & (ne | se)) == (ne | se);
        boolean bottom = (mask & s) != 0 || (mask & (sw | se)) == (sw | se);
        boolean left = (mask & w) != 0 || (mask & (nw | sw)) == (nw | sw);
        if (obscured || (top && bottom) || (right && left)) {
            return EDGES_FULL_OBSCURED_CELL;
        }
        boolean anyEdge = top || right || bottom || left;
        if (!anyEdge && (mask & (nw | se)) == (nw | se)) {
            return 1;
        }
        if (!anyEdge && (mask & (ne | sw)) == (ne | sw)) {
            return 2;
        }
        if (!(bottom || right) && (mask & (w | sw)) != 0 && (mask & (n | ne)) != 0) {
            return 3;
        }
        if (!(bottom || left) && (mask & (n | nw)) != 0 && (mask & (e | se)) != 0) {
            return 7;
        }
        if (!(top || left) && (mask & (e | ne)) != 0 && (mask & (s | sw)) != 0) {
            return 11;
        }
        if (!(top || right) && (mask & (s | se)) != 0 && (mask & (w | nw)) != 0) {
            return 15;
        }
        if (bottom) {
            return 5;
        }
        if (right) {
            return 8;
        }
        if (left) {
            return 10;
        }
        if (top) {
            return 13;
        }
        if ((mask & sw) != 0) {
            return 6;
        }
        if ((mask & se) != 0) {
            return 4;
        }
        if ((mask & ne) != 0) {
            return 12;
        }
        if ((mask & nw) != 0) {
            return 14;
        }
        return EDGES_FULL_WHOLE_SHEET;
    }

    /**
     * The sheet cell of one neighbour slot ({@link CtmNeighbourhood#slotMask})
     * of an {@code edges_full} texture. The slot system reduces the mask
     * first, so a diagonal with neither adjacent edge connected is cleared
     * before this is called: the diagonal-only cells (1, 2 and the single
     * diagonals) are the cases that reduction cannot express, as with
     * {@link #edgesQuadrants}.
     */
    public static int edgesFullSlotCell(int slot) {
        return edgesFullCell(CtmNeighbourhood.slotMask(slot), false);
    }

    /**
     * The tile an {@code edges} texture shows on a fully obscured face (the
     * face's facing neighbour joins it, so the mod draws its third sprite
     * whole): for a texture whose {@link #tiles()} are its 47 composed tiles
     * plus the obscured tile at index 47, that last tile; null otherwise.
     * An {@code edges_full} texture carries its obscured tile the same way:
     * the stretched centre cell {@link #EDGES_FULL_OBSCURED_CELL}.
     */
    public TileRef edgesObscuredTile() {
        return (type == Type.EDGES || type == Type.EDGES_FULL) && tiles.size() == 48
                ? tiles.get(47) : null;
    }

    /**
     * The tile of each of the 47 neighbour slots ({@link CtmNeighbourhood}) for a quartered
     * texture: the quarter of {@link #tiles} (top left, top right, bottom left, bottom right) the
     * mod draws for that slot's neighbours.
     */
    public List<TileRef> slotTiles() {
        if (type != Type.HORIZONTAL && type != Type.SIMPLE) {
            throw new IllegalStateException("Only a ctmh or sctm texture is drawn by quarters.");
        }
        var slots = new java.util.ArrayList<TileRef>(CtmNeighbourhood.distinctTiles());
        for (int slot = 0; slot < CtmNeighbourhood.distinctTiles(); slot++) {
            slots.add(tiles.get(quarter(type, CtmNeighbourhood.slotMask(slot))));
        }
        return List.copyOf(slots);
    }

    /**
     * The quarter (0 top left, 1 top right, 2 bottom left, 3 bottom right) a quartered texture
     * draws for a face's neighbour mask: CTM 1.0.2.31's {@code TextureCTMH.getQuad} reads the left
     * and right neighbours only, and Chisel 1.0.2.45's {@code ChiselTextureSimpleCTM.getQuad} the
     * four sides and, for its last quarter, all eight neighbours.
     */
    static int quarter(Type type, int mask) {
        boolean left = (mask & CtmNeighbourhood.W) != 0;
        boolean right = (mask & CtmNeighbourhood.E) != 0;
        if (type == Type.HORIZONTAL) {
            if (left && right) {
                return 1;
            }
            return left ? 3 : right ? 2 : 0;
        }
        boolean top = (mask & CtmNeighbourhood.N) != 0;
        boolean bottom = (mask & CtmNeighbourhood.S) != 0;
        if (!left && !right && !top && !bottom) {
            return 0;
        }
        if ((mask & 0xFF) == 0xFF) {
            return 3;
        }
        if (left && right && top && bottom) {
            return 0;
        }
        if (left && right) {
            return 1;
        }
        return top && bottom ? 2 : 0;
    }

    /**
     * One face of a {@code ctmv} texture: the tile of {@link #tiles} it draws (0 the cap,
     * 1..4 the sheet quarters in row-major order) and the quarter turns {@code Quad.rotate}
     * applies to the quad's UVs.
     */
    public record PillarFace(int tile, int rotation) {
    }

    /**
     * The five tiles × four rotations a pillar face can name are constant value
     * records, so they are shared instead of allocated on every pillar face.
     */
    private static final PillarFace[] PILLAR_FACES = new PillarFace[20];

    static {
        for (int tile = 0; tile < 5; tile++) {
            for (int rotation = 0; rotation < 4; rotation++) {
                PILLAR_FACES[(tile << 2) | rotation] = new PillarFace(tile, rotation);
            }
        }
    }

    // EnumFacing ordinals, as the masks below use them: down, up, north, south, west, east.
    private static final int DOWN = 1;
    private static final int UP = 1 << 1;
    private static final int NORTH = 1 << 2;
    private static final int SOUTH = 1 << 3;
    private static final int WEST = 1 << 4;
    private static final int EAST = 1 << 5;

    /**
     * CTM 1.0.2.31's {@code TextureCTMV.getQuad} for one face. {@code mask} is the block's
     * 6-bit same-state connection mask ({@code Connections.forPos}: bit {@code 1 << facing}
     * for each neighbour holding the same state), and {@code neighbourMasks} packs each
     * neighbour's own mask at bits {@code facing * 6}, 0 for a neighbour that is not the
     * same state (its {@code Connections} is empty, as {@code ConnectionData} builds it).
     * The mod first
     * settles the pillar's axis: a vertical join drops the horizontal connections, an
     * east-west join drops north-south and any side whose neighbour itself joins vertically
     * ({@code blockConnectionZ}), and otherwise a north-south side whose neighbour joins
     * east-west or vertically is dropped ({@code blockConnectionY}). A side face then takes
     * the sheet quarter for its ends along that axis, rotated to lie along it; a face whose
     * opposite side joins is a cap, and an isolated block shows the cap above and below and
     * the sheet's top-left quarter on its sides.
     *
     * @param face the {@code EnumFacing} ordinal of the face being drawn
     */
    public static PillarFace pillarFace(int face, int mask, long neighbourMasks) {
        int connections = mask & 0x3F;
        if ((connections & (UP | DOWN)) != 0) {
            connections &= ~(NORTH | SOUTH | WEST | EAST);
        } else if ((connections & (EAST | WEST)) != 0) {
            connections &= ~(NORTH | SOUTH);
            if ((connections & EAST) != 0 && blockConnectionZ(5, neighbourMasks)) {
                connections &= ~EAST;
            }
            if ((connections & WEST) != 0 && blockConnectionZ(4, neighbourMasks)) {
                connections &= ~WEST;
            }
        } else {
            if ((connections & NORTH) != 0 && blockConnectionY(2, neighbourMasks)) {
                connections &= ~NORTH;
            }
            if ((connections & SOUTH) != 0 && blockConnectionY(3, neighbourMasks)) {
                connections &= ~SOUTH;
            }
        }
        int rotation = 0;
        int quarter = 0;
        if (face >= 2) {
            if ((connections & (UP | DOWN)) != 0) {
                quarter = pillarQuarter(connections, UP, DOWN);
            } else if ((connections & (EAST | WEST)) != 0) {
                rotation = 1;
                quarter = pillarQuarter(connections, EAST, WEST);
            } else if ((connections & (NORTH | SOUTH)) != 0) {
                quarter = pillarQuarter(connections, NORTH, SOUTH);
            }
        }
        boolean connected = connections != 0;
        if (connected && (connections & (UP | DOWN)) == 0) {
            rotation += face == 5 ? 1 : face == 2 ? 2 : face == 4 ? 3 : 0;
        }
        if ((connections & (1 << (face ^ 1))) != 0) {
            connected = false;
        }
        if (connections == 0 && face >= 2) {
            connected = true;
        }
        int tile = connected ? 1 + quarter : 0;
        return PILLAR_FACES[(tile << 2) | (rotation & 3)];
    }

    /** {@code TextureCTMV.getUVs}: both ends the bottom-left quarter, the first end alone the
     * bottom-right, the second alone the top-right. */
    private static int pillarQuarter(int connections, int first, int second) {
        if ((connections & first) != 0) {
            return (connections & second) != 0 ? 2 : 3;
        }
        return 1;
    }

    /**
     * Whether the neighbour in direction {@code dir} joins along the axis
     * {@code EnumFacing.rotateAround} turns it to around Z, or the opposite:
     * {@code TextureCTMV.blockConnection} with {@code Axis.Z}. Only the axis of the turned
     * facing matters, as both it and its opposite are tested.
     */
    private static boolean blockConnectionZ(int dir, long neighbourMasks) {
        int axis = dir >= 4 ? UP | DOWN : dir >= 2 ? NORTH | SOUTH : EAST | WEST;
        return (neighbourMask(neighbourMasks, dir) & axis) != 0;
    }

    /**
     * {@code TextureCTMV.blockConnectionY}: the neighbour in direction {@code dir} joins
     * along the axis it turns to around Y, or along the axis that facing turns to.
     */
    private static boolean blockConnectionY(int dir, long neighbourMasks) {
        int axis = dir < 2 ? UP | DOWN : (dir >= 4 ? NORTH | SOUTH : EAST | WEST) | UP | DOWN;
        return (neighbourMask(neighbourMasks, dir) & axis) != 0;
    }

    private static int neighbourMask(long neighbourMasks, int dir) {
        return (int) (neighbourMasks >>> (dir * 6)) & 0x3F;
    }

    /**
     * The rule that carries this texture's stitched tiles. For {@code ctm} it is
     * the rule Facet's CTM engine draws the texture with: compact joined tiles
     * that join equal block states and stop at a covered face. For a grid it
     * only names the sprite and its tiles; the cell comes from {@link #gridTile}, and a
     * pillar's from {@link #pillarFace}.
     *
     * @param stitched for {@code ctm}, the 47 composed tiles (see
     *                 {@link CtmNeighbourhood#compactTile}); for a grid, {@link #tiles()}
     */
    public ScannedCtmRule rule(List<TileRef> stitched) {
        return rule(stitched, false);
    }

    /**
     * {@link #rule(List)} under the CTM mod's {@code connectInsideCTM} setting: when it is on,
     * a {@code ctm} texture also joins across a covered face (CTMLogic skips its obscured-face
     * check), so the rule has no inner seams. A grid ignores the setting.
     */
    public ScannedCtmRule rule(List<TileRef> stitched, boolean connectInside) {
        if (type == Type.PLAIN) {
            throw new IllegalStateException("A plain texture has no tiles.");
        }
        boolean joined = isJoined();
        boolean pillar = type == Type.PILLAR;
        // An edges or edges_full texture's stitched list is its 47 composed
        // tiles plus its obscured tile (index 47, see edgesObscuredTile): the
        // rule selects among the 47, the obscured tile is not a slot.
        List<TileRef> ruleTiles = (type == Type.EDGES || type == Type.EDGES_FULL)
                && stitched.size() == 48 ? stitched.subList(0, 47) : stitched;
        var rule = new CtmRule(joined ? CtmRule.Method.CTM_COMPACT
                        : pillar ? CtmRule.Method.FIXED : CtmRule.Method.REPEAT,
                joined || pillar ? List.of(0, 1, 2, 3, 4) : List.of(),
                joined ? CtmRule.Connect.STATE : CtmRule.Connect.NONE,
                List.of(), List.of(sprite), List.of(), List.of(), List.of(),
                Integer.MIN_VALUE, Integer.MAX_VALUE, TileRange.weights(List.of(), ruleTiles.size()),
                "ctm-mod:" + sprite, joined && !connectInside, 1, false, 0, List.of(), 0);
        return new ScannedCtmRule(rule, ruleTiles, joined || pillar ? 0 : width,
                joined || pillar ? 0 : height, List.of(), sprite + ".png.mcmeta");
    }
}
