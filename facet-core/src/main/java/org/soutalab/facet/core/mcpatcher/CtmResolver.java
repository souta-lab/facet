package org.soutalab.facet.core.mcpatcher;

import java.util.List;
import java.util.Optional;
import java.util.function.ToIntFunction;
import java.util.function.Predicate;

/**
 * The MP-2 consumer seat: for one block face, walk the scanned CTM
 * rules in grammar order and resolve the replacement tile.
 *
 * <p>Precedence (per the grammar): tile-matched rules before
 * block-matched ones, first match in alphabetical file order wins —
 * except that a rule whose chosen slot is {@code <skip>} (or whose
 * method yields no tile for this neighbourhood) does not win; the walk
 * continues to the next matching rule. A {@code <default>} slot wins
 * and means "keep the face's own texture". Face, biome and height
 * restrictions filter rules before any tile is chosen.</p>
 *
 * <p>The result is a {@link TileRef}; turning it into a texture index
 * and applying {@link CtmFaceUvRewriter} is the mesher's half of the
 * seat, which needs the live atlas and is not faked here.</p>
 */
public final class CtmResolver {

    private final McPatcherPackIndex index;

    public CtmResolver(McPatcherPackIndex index) {
        this.index = index;
    }

    /** One resolved face: the winning rule, the slot chosen, and the tile it names. */
    public record Resolved(ScannedCtmRule scanned, int slot, TileRef tile) {
        public boolean useDefaultTexture() {
            return tile.kind() == TileRef.Kind.DEFAULT;
        }
    }

    /** Everything the resolver needs to know about one face. */
    public record FaceQuery(
            String tileName,
            String blockName,
            String faceName,
            String biome,
            int blockY,
            int neighbourMask,
            int x, int y, int z,
            int faceOrdinal,
            long seed,
            int patternU,
            int patternV,
            int linkedX, int linkedY, int linkedZ,
            int patternUOpposite,
            int patternVOpposite) {

        /** Query without linked / opposite-pattern data: both default to the face's own values. */
        public FaceQuery(String tileName, String blockName, String faceName, String biome,
                         int blockY, int neighbourMask, int x, int y, int z, int faceOrdinal,
                         long seed, int patternU, int patternV) {
            this(tileName, blockName, faceName, biome, blockY, neighbourMask, x, y, z,
                    faceOrdinal, seed, patternU, patternV, x, y, z, patternU, patternV);
        }
    }

    public Optional<Resolved> resolve(FaceQuery q) {
        return resolve(q, ignored -> q.neighbourMask());
    }

    public Optional<Resolved> resolve(FaceQuery q, ToIntFunction<ScannedCtmRule> neighbourhood) {
        return resolve(q, neighbourhood, ignored -> true, ignored -> true);
    }

    public Optional<Resolved> resolve(FaceQuery q, ToIntFunction<ScannedCtmRule> neighbourhood,
                                       Predicate<ScannedCtmRule> eligible, Predicate<TileRef> available) {
        Optional<Resolved> tileMatch = resolve(q, neighbourhood, eligible, available, true);
        return tileMatch.isPresent() ? tileMatch : resolve(q, neighbourhood, eligible, available, false);
    }

    private Optional<Resolved> resolve(FaceQuery q, ToIntFunction<ScannedCtmRule> neighbourhood,
                                       Predicate<ScannedCtmRule> eligible, Predicate<TileRef> available,
                                       boolean matchTile) {
        for (ScannedCtmRule s : index.ctmRules()) {
            boolean matchesTile = s.matchesTile(q.tileName());
            if (matchTile ? !matchesTile : matchesTile || !s.matchesBlock(q.blockName())) {
                continue;
            }
            if (!faceMatches(s.rule(), q.faceName())
                    || !biomeMatches(s.rule(), q.biome())
                    || !s.rule().heightMatches(q.blockY()) || !eligible.test(s)) {
                continue;
            }
            long ruleSeed = q.seed() ^ (s.rule().sourceName().hashCode() & 0xFFFFFFFFL);
            int slot = CtmTileSelector.select(s, neighbourhood.applyAsInt(s),
                    q.x(), q.y(), q.z(), q.faceOrdinal(), ruleSeed, q.patternU(), q.patternV(),
                    q.linkedX(), q.linkedY(), q.linkedZ(),
                    q.patternUOpposite(), q.patternVOpposite());
            if (slot == CtmTileSelector.NO_TILE || slot >= s.tiles().size()) {
                continue;
            }
            TileRef ref = s.tiles().get(slot);
            if (ref.kind() == TileRef.Kind.SKIP || !available.test(ref)) {
                continue;
            }
            return Optional.of(new Resolved(s, slot, ref));
        }
        return Optional.empty();
    }

    public static boolean faceMatches(CtmRule rule, String faceName) {
        List<String> faces = rule.faces();
        if (faces.isEmpty() || faceName == null) {
            return true;
        }
        for (String f : faces) {
            String t = f.toLowerCase(java.util.Locale.ROOT);
            if (t.equals("all") || t.equals(faceName)
                    || (t.equals("top") && faceName.equals("up"))
                    || (t.equals("bottom") && faceName.equals("down"))) {
                return true;
            }
            if (t.equals("sides") && (faceName.equals("north") || faceName.equals("south")
                    || faceName.equals("east") || faceName.equals("west"))) {
                return true;
            }
        }
        return false;
    }

    static boolean biomeMatches(CtmRule rule, String biome) {
        List<String> biomes = rule.biomes();
        if (biomes.isEmpty()) {
            return true;
        }
        if (biome == null) {
            return false;
        }
        String first = biomes.get(0);
        if (first.startsWith("!")) {
            // Whole-list inversion: matches when the biome is in none of them.
            for (int i = 0; i < biomes.size(); i++) {
                String b = i == 0 ? first.substring(1) : biomes.get(i);
                if (ScannedCtmRule.bareName(b).equals(ScannedCtmRule.bareName(biome))) {
                    return false;
                }
            }
            return true;
        }
        return ScannedCtmRule.containsName(biomes, biome);
    }
}
