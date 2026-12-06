package org.soutalab.facet.forge.terrain;

import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

import org.soutalab.facet.core.mcpatcher.CtmResolver;
import org.soutalab.facet.core.mcpatcher.CtmRule;
import org.soutalab.facet.core.mcpatcher.McPatcherPackIndex;
import org.soutalab.facet.core.mcpatcher.ScannedCtmRule;
import org.soutalab.facet.core.mcpatcher.TileRef;

/** Resolves faces against the original section snapshot and one block-atlas numbering. */
final class TerrainCtm {
    record Tile(int texture, int cell) {}

    private static final String[] FACES = {"down", "up", "north", "south", "west", "east"};
    static String faceName(int dir) {
        return FACES[dir];
    }

    private static final int[] RIGHT = {
            TerrainDirs.EAST, TerrainDirs.EAST, TerrainDirs.WEST,
            TerrainDirs.EAST, TerrainDirs.SOUTH, TerrainDirs.NORTH
    };
    private static final int[] UP = {
            TerrainDirs.SOUTH, TerrainDirs.NORTH, TerrainDirs.UP,
            TerrainDirs.UP, TerrainDirs.UP, TerrainDirs.UP
    };
    private static final int[] HORIZONTAL = {0, 1, 1, 1, 0, -1, -1, -1};
    private static final int[] VERTICAL = {1, 1, 0, -1, -1, -1, 0, 1};

    private final CtmResolver resolver;
    private final CtmResolver overlays;
    private final IntFunction<String> spriteNames;
    private final IntFunction<String> blockNames;
    private final IntUnaryOperator blockMetadata;
    private final IntFunction<?> materials;
    private final Map<TileRef, Tile> tiles;
    final boolean usesBiomes;

    TerrainCtm(McPatcherPackIndex rules, IntFunction<String> spriteNames,
               IntFunction<String> blockNames, IntUnaryOperator blockMetadata,
               IntFunction<?> materials, Map<TileRef, Tile> tiles) {
        var overlayRules = rules.ctmRules().stream()
                .filter(rule -> rule.rule().method() == CtmRule.Method.OVERLAY_CTM && rule.cutoutOverlay()).toList();
        overlays = overlayRules.isEmpty() ? null
                : new CtmResolver(new McPatcherPackIndex(overlayRules, List.of(), List.of()));
        this.resolver = new CtmResolver(new McPatcherPackIndex(rules.ctmRules().stream()
                .filter(rule -> rule.rule().method() != CtmRule.Method.OVERLAY_CTM).toList(),
                List.of(), List.of()));
        this.spriteNames = spriteNames;
        this.blockNames = blockNames;
        this.blockMetadata = blockMetadata;
        this.materials = materials;
        this.tiles = Map.copyOf(tiles);
        usesBiomes = rules.ctmRules().stream().anyMatch(rule -> !rule.rule().biomes().isEmpty());
    }

    Tile replacement(WorldSectionSnapshot snapshot, BlockFaceData data, int i, int dir, int original) {
        return resolve(resolver, snapshot, data, i, dir, original);
    }

    Tile overlay(WorldSectionSnapshot snapshot, BlockFaceData data, int i, int dir, int original) {
        return overlays == null ? null : resolve(overlays, snapshot, data, i, dir, original);
    }

    private Tile resolve(CtmResolver rules, WorldSectionSnapshot snapshot, BlockFaceData data,
                         int i, int dir, int original) {
        if (dir < 0 || dir >= TerrainDirs.COUNT) {
            return null;
        }
        int state = snapshot.stateAt(i);
        int size = WorldSectionSnapshot.SIZE;
        int x = snapshot.sectionX() * 16 + i % size - 1;
        int y = snapshot.sectionY() * 16 + i / (size * size) - 1;
        int z = snapshot.sectionZ() * 16 + i / size % size - 1;
        int[] pattern = patternCoords(dir, x, y, z);
        int[] patternOpposite = patternCoords(dir & ~1, x, y, z);
        int[] linked = linkedCoords(state, x, y, z);
        var query = new CtmResolver.FaceQuery(spriteNames.apply(original), blockNames.apply(state),
                faceName(dir), snapshot.ctmBiome(i), y, 0, x, y, z, dir, 0,
                pattern[0], pattern[1], linked[0], linked[1], linked[2],
                patternOpposite[0], patternOpposite[1]);
        return rules.resolve(query, rule -> neighbours(snapshot, data, rule, i, dir, state, original),
                        rule -> rule.metadata().isEmpty() || rule.metadata().contains(blockMetadata.applyAsInt(state)),
                        ref -> ref.kind() == TileRef.Kind.DEFAULT || tiles.containsKey(ref))
                .map(result -> tiles.get(result.tile())).orElse(null);
    }

    /** Face-plane pattern coordinates of one face direction (the repeat method's grid axes). */
    private static int[] patternCoords(int dir, int x, int y, int z) {
        int u = switch (dir) {
            case TerrainDirs.NORTH -> -x - 1;
            case TerrainDirs.WEST -> z;
            case TerrainDirs.EAST -> -z - 1;
            default -> x;
        };
        int v = switch (dir) {
            case TerrainDirs.DOWN -> -z - 1;
            case TerrainDirs.UP -> z;
            default -> -y;
        };
        return new int[]{u, v};
    }

    /**
     * The representative coordinate a {@code linked=true} rule reads instead
     * of the block's own position (the grammar's BlockOrientation rules).
     * Only the cases decidable from the block name + legacy meta this seat
     * already carries are applied: a double plant's upper half reads its
     * lower half, and a bed's foot reads its head. The remaining original
     * case — tracing a crossed-squares column (render type 1) down to its
     * base — needs the block's render shape, which this seat does not have;
     * those blocks keep their own position (recorded as a residual in
     * issue #429, not silently approximated).
     */
    private int[] linkedCoords(int state, int x, int y, int z) {
        String name = blockNames.apply(state);
        int meta = blockMetadata.applyAsInt(state);
        if ("minecraft:double_plant".equals(name) && (meta & 8) != 0) {
            return new int[]{x, y - 1, z};
        }
        if ("minecraft:bed".equals(name)) {
            if ((meta & 8) != 0) {
                return new int[]{x, y, z};
            }
            // Foot block: the head lies one step along the bed's facing
            // (horizontal index 0=south, 1=west, 2=north, 3=east).
            return switch (meta & 3) {
                case 0 -> new int[]{x, y, z + 1};
                case 1 -> new int[]{x - 1, y, z};
                case 2 -> new int[]{x, y, z - 1};
                default -> new int[]{x + 1, y, z};
            };
        }
        return new int[]{x, y, z};
    }

    private int neighbours(WorldSectionSnapshot snapshot, BlockFaceData data, ScannedCtmRule scanned,
                           int i, int dir, int state, int original) {
        switch (scanned.rule().method()) {
            case FIXED, REPEAT, RANDOM, ALL, SIDES -> { return 0; }
            default -> { }
        }
        int right = WorldSectionSnapshot.offset(RIGHT[dir]);
        int up = WorldSectionSnapshot.offset(UP[dir]);
        int front = WorldSectionSnapshot.offset(dir);
        int mask = 0;
        for (int bit = 0; bit < HORIZONTAL.length; bit++) {
            int nearby = i + HORIZONTAL[bit] * right + VERTICAL[bit] * up;
            if (connects(snapshot, data, scanned, nearby, dir, state, original)
                    && (!scanned.rule().innerSeams()
                        || !connects(snapshot, data, scanned, nearby + front, dir, state, original))) {
                mask |= 1 << bit;
            }
        }
        return mask;
    }

    private boolean connects(WorldSectionSnapshot snapshot, BlockFaceData data, ScannedCtmRule scanned,
                             int i, int dir, int state, int original) {
        int other = snapshot.stateAt(i);
        if (data.isAir(other)) {
            return false;
        }
        return switch (scanned.rule().connect()) {
            case NONE -> false;
            case STATE -> state == other;
            case BLOCK -> sameBlock(state, other);
            case MATERIAL -> materials.apply(state) == materials.apply(other);
            case BLOCK_OR_MATERIAL -> sameBlock(state, other) || materials.apply(state) == materials.apply(other);
            case TILE -> faceHasTexture(snapshot, data, i, other, dir, original);
        };
    }

    private boolean sameBlock(int state, int other) {
        return state == other || (blockNames.apply(state).equals(blockNames.apply(other))
                && blockMetadata.applyAsInt(state) == blockMetadata.applyAsInt(other));
    }

    private static boolean faceHasTexture(WorldSectionSnapshot snapshot, BlockFaceData data,
                                          int i, int state, int dir, int original) {
        if (data.isFullCube(state) && !data.faceEscapesToGeneral(state, dir)) {
            return data.faceTexture(state, dir) == original;
        }
        // Dynamic apron cells have no captured quads. Do not guess their sprite.
        boolean dynamic = data.isDynamicModel(state);
        int count = dynamic ? snapshot.dynamicQuadCount(i) : data.generalQuadCount(state);
        if (count == 0) {
            return false;
        }
        var quad = new BlockFaceData.ModelQuadView();
        for (int q = 0; q < count; q++) {
            if (dynamic) {
                snapshot.readDynamicQuad(i, q, quad);
            } else {
                data.readGeneralQuad(state, q, quad);
            }
            if ((quad.cullFace == dir || (quad.cullFace < 0 && quad.layerFace == dir))
                    && quad.textureIndex == original) {
                return true;
            }
        }
        return false;
    }
}
