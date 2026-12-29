package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.ToIntFunction;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * The MP-2 consumer seat: for one block face, walk the scanned CTM
 * rules in grammar order and resolve the replacement tile.
 *
 * <p>Precedence (per the grammar): tile-matched rules before
 * block-matched ones; within each of those, the highest {@code weight=}
 * first and alphabetical file order on a tie (the CIT rule ordering), and
 * the first match wins —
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

    private static final ScannedCtmRule[] NONE = new ScannedCtmRule[0];

    private final List<ScannedCtmRule> rules;

    // Which rules name a tile or a block never changes for one resolver, and a pack has hundreds of
    // rules while a face is named by few. Filled per name on first use, from any mesh worker; bounded
    // by the names the game registers.
    private final ConcurrentHashMap<String, ScannedCtmRule[]> rulesByTile = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ScannedCtmRule[]> rulesByBlock = new ConcurrentHashMap<>();

    public CtmResolver(McPatcherPackIndex index) {
        // weight= is a rule priority, not the random method's weights=: a
        // higher weight is checked first, alphabetical file order breaks ties.
        this.rules = precedenceOrder(index.ctmRules());
    }

    /**
     * A read-only view of the face fields the rule walk consults.
     * {@link FaceQuery} implements it, and a per-thread caller can reuse a mutable
     * implementation instead of allocating a {@code FaceQuery} per face.
     */
    public interface FaceQueryView {
        String tileName();

        String blockName();

        String faceName();

        String biome();

        int blockY();

        int neighbourMask();

        int x();

        int y();

        int z();

        int faceOrdinal();

        long seed();

        int patternU();

        int patternV();

        int linkedX();

        int linkedY();

        int linkedZ();

        int patternUOpposite();

        int patternVOpposite();
    }

    /**
     * The caller's face-dependent rule checks: the neighbourhood mask, the
     * eligibility filter and the tile availability filter. Implementations are called
     * inside one {@link #resolve(FaceQueryView, RuleProbe, Resolution)} call and must
     * not retain the probe.
     */
    public interface RuleProbe {
        int neighbourhood(ScannedCtmRule rule);

        boolean eligible(ScannedCtmRule rule);

        boolean available(TileRef tile);
    }

    /**
     * Reusable output of {@link #resolve(FaceQueryView, RuleProbe, Resolution)}:
     * the winning rule, slot and tile, or {@code found() == false}. The
     * {@link #resolve(FaceQueryView, RuleProbe, Resolution)} call clears it first.
     * Not thread-safe: one per calling thread.
     */
    public static final class Resolution {
        private ScannedCtmRule scanned;
        private int slot = -1;
        private TileRef tile;

        /** One reusable, initially empty result holder. */
        public Resolution() {
        }

        public ScannedCtmRule scanned() {
            return scanned;
        }

        public int slot() {
            return slot;
        }

        public TileRef tile() {
            return tile;
        }

        public boolean found() {
            return tile != null;
        }

        public boolean useDefaultTexture() {
            return tile != null && tile.kind() == TileRef.Kind.DEFAULT;
        }

        public void clear() {
            scanned = null;
            slot = -1;
            tile = null;
        }

        /** The immutable result for a found resolution; validates the same invariants as {@link Resolved}. */
        public Resolved toResolved() {
            return new Resolved(scanned, slot, tile);
        }

        private void set(ScannedCtmRule scanned, int slot, TileRef tile) {
            this.scanned = scanned;
            this.slot = slot;
            this.tile = tile;
        }
    }

    /** One resolved face: the winning rule, the slot chosen, and the tile it names. */
    public record Resolved(ScannedCtmRule scanned, int slot, TileRef tile) {

        public Resolved {
            // The three fields are one fact, not three: resolve() only
            // ever wins with a real rule, a slot inside that rule's tile
            // table, and the exact tile sitting in that slot, and a
            // <skip> slot never wins at all (the walk continues). A
            // desynced entry froze anyway: a null tile died unnamed in
            // useDefaultTexture, an out-of-range slot died in a
            // consumer's tiles().get(slot), a tile from another slot
            // silently rendered while slot readers indexed a different
            // one, and a SKIP tile reached tileFor() as if it named a
            // texture. Refuse it where it is built.
            if (scanned == null) {
                throw new IllegalArgumentException("CtmResolver.Resolved scanned must not be null");
            }
            if (tile == null) {
                throw new IllegalArgumentException("CtmResolver.Resolved tile must not be null");
            }
            if (scanned.tiles() == null || slot < 0 || slot >= scanned.tiles().size()) {
                throw new IllegalArgumentException(
                        "CtmResolver.Resolved slot " + slot + " is outside the winning rule's "
                                + (scanned.tiles() == null ? 0 : scanned.tiles().size()) + " tiles");
            }
            if (!tile.equals(scanned.tiles().get(slot))) {
                throw new IllegalArgumentException(
                        "CtmResolver.Resolved tile " + tile + " is not the tile at slot " + slot
                                + " (" + scanned.tiles().get(slot) + ")");
            }
            if (tile.kind() == TileRef.Kind.SKIP) {
                throw new IllegalArgumentException(
                        "CtmResolver.Resolved tile must not be <skip>: a skip slot never wins");
            }
        }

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
            int patternVOpposite) implements FaceQueryView {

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
        Resolution out = new Resolution();
        boolean found = resolve(q, new RuleProbe() {
            @Override
            public int neighbourhood(ScannedCtmRule rule) {
                return neighbourhood.applyAsInt(rule);
            }

            @Override
            public boolean eligible(ScannedCtmRule rule) {
                return eligible.test(rule);
            }

            @Override
            public boolean available(TileRef tile) {
                return available.test(tile);
            }
        }, out);
        return found ? Optional.of(out.toResolved()) : Optional.empty();
    }

    /**
     * Resolves one face without allocating an {@code Optional}, a {@code Resolved},
     * a {@code FaceQuery} or per-call callbacks: {@code out} is cleared and filled on a
     * win, and the return value says whether a win was stored. The rule walk and all
     * precedence/filter rules are identical to the {@code Optional}-returning overloads.
     */
    public boolean resolve(FaceQueryView q, RuleProbe probe, Resolution out) {
        out.clear();
        ScannedCtmRule[] byTile = matching(rulesByTile, q.tileName(), true);
        if (walk(q, probe, out, byTile, NONE)) {
            return true;
        }
        return walk(q, probe, out, matching(rulesByBlock, q.blockName(), false), byTile);
    }

    /** The scanned rules in precedence order; the scanned list itself is left as it was. */
    static List<ScannedCtmRule> precedenceOrder(List<ScannedCtmRule> scanned) {
        var ordered = new ArrayList<>(scanned);
        ordered.sort(Comparator
                .comparingInt((ScannedCtmRule rule) -> rule.rule().weight()).reversed()
                .thenComparing(rule -> rule.rule().sourceName()));
        return Collections.unmodifiableList(ordered);
    }

    /** The rules naming {@code name}, in the order {@code rules} already carries. */
    static ScannedCtmRule[] matchingRules(List<ScannedCtmRule> rules, String name,
                                          BiPredicate<ScannedCtmRule, String> names) {
        var matched = new ArrayList<ScannedCtmRule>();
        for (ScannedCtmRule rule : rules) {
            if (names.test(rule, name)) {
                matched.add(rule);
            }
        }
        return matched.toArray(new ScannedCtmRule[0]);
    }

    private static ScannedCtmRule[] matchingRules(List<ScannedCtmRule> rules, String name,
                                                  boolean tileName) {
        var matched = new ArrayList<ScannedCtmRule>();
        for (ScannedCtmRule rule : rules) {
            if (tileName ? rule.matchesTile(name) : rule.matchesBlock(name)) {
                matched.add(rule);
            }
        }
        return matched.toArray(new ScannedCtmRule[0]);
    }

    /** The rules naming {@code name}, in precedence order; a null name is named by none. */
    private ScannedCtmRule[] matching(ConcurrentHashMap<String, ScannedCtmRule[]> known, String name,
                                      boolean tileName) {
        if (name == null) {
            return NONE;
        }
        ScannedCtmRule[] found = known.get(name);
        if (found == null) {
            found = matchingRules(rules, name, tileName);
            known.put(name, found);
        }
        return found;
    }

    private static boolean contains(ScannedCtmRule[] rules, ScannedCtmRule wanted) {
        for (ScannedCtmRule rule : rules) {
            if (rule == wanted) {
                return true;
            }
        }
        return false;
    }

    private static boolean walk(FaceQueryView q, RuleProbe probe, Resolution out,
                                ScannedCtmRule[] candidates, ScannedCtmRule[] alreadyWalked) {
        for (ScannedCtmRule s : candidates) {
            if (contains(alreadyWalked, s)) {
                continue;
            }
            if (!faceMatches(s.rule(), q.faceName())
                    || !biomeMatches(s.rule(), q.biome())
                    || !s.rule().heightMatches(q.blockY()) || !probe.eligible(s)) {
                continue;
            }
            // A linked rule shares its seed across the files of one linked set
            // (double_plant_top / double_plant_bottom), so the halves pick the
            // same slot; an unlinked rule keeps a per-file seed so two random
            // rules on one block do not pick in lockstep.
            long ruleSeed = s.rule().linked() ? q.seed()
                    : q.seed() ^ (s.rule().sourceName().hashCode() & 0xFFFFFFFFL);
            int slot = CtmTileSelector.select(s, probe.neighbourhood(s),
                    q.x(), q.y(), q.z(), q.faceOrdinal(), ruleSeed, q.patternU(), q.patternV(),
                    q.linkedX(), q.linkedY(), q.linkedZ(),
                    q.patternUOpposite(), q.patternVOpposite());
            if (slot < 0 || slot >= s.tiles().size()) {
                continue;
            }
            TileRef ref = s.tiles().get(slot);
            if (ref.kind() == TileRef.Kind.SKIP || !probe.available(ref)) {
                continue;
            }
            out.set(s, slot, ref);
            return true;
        }
        return false;
    }

    public static boolean faceMatches(CtmRule rule, String faceName) {
        List<String> faces = rule.faces();
        if (faces.isEmpty() || faceName == null) {
            return true;
        }
        for (String f : faces) {
            // Compared in place: each faces= token paid a lower-cased
            // copy on every rule evaluation just to test these names.
            // No name contains k, so the Kelvin sign
            // String.toLowerCase folds to k never landed as one
            // either, and dotted-I/fullwidth/long-s spellings stay
            // unrecognised exactly as the lower-cased form ruled
            // them; the generic name equality below keeps the
            // original lower-casing for a non-ASCII token.
            // Dispatch on the token length first: only the group
            // names of that length (all/top, sides, bottom) are
            // compared, instead of trying every group name on every
            // token. The generic name equality then folds only when
            // the token carries an upper-case or non-ASCII character
            // that could fold into the face name; a token that cannot
            // fold compares exactly. The exact comparison must not
            // run first for a foldable token: the token folds while
            // the queried face name does not, so "NORTH" against
            // "NORTH" (and the Kelvin/dotted-I spellings against
            // themselves) ruled false under the lower-cased token
            // and must stay false.
            boolean matches = switch (f.length()) {
                case 3 -> CtmRule.asciiEqualsIgnoreCase("all", f)
                        || (CtmRule.asciiEqualsIgnoreCase("top", f) && faceName.equals("up"));
                case 5 -> CtmRule.asciiEqualsIgnoreCase("sides", f) && (faceName.equals("north")
                        || faceName.equals("south")
                        || faceName.equals("east") || faceName.equals("west"));
                case 6 -> CtmRule.asciiEqualsIgnoreCase("bottom", f) && faceName.equals("down");
                default -> false;
            };
            if (!matches) {
                matches = needsFold(f) ? lowerEquals(f, faceName) : f.equals(faceName);
            }
            if (matches) {
                return true;
            }
        }
        return false;
    }

    /** Whether a fold could change this token: upper-case or non-ASCII present. */
    private static boolean needsFold(String token) {
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c > 0x7F) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code token} lower-cased equals {@code faceName}, the
     * generic arm of {@link #faceMatches}: an ASCII token (every real
     * face name) folds in place, char by char, with no copy; a token
     * carrying a non-ASCII character keeps the original
     * {@code toLowerCase(Locale.ROOT)} ruling whole (the Kelvin sign
     * still folds to {@code k}, dotted capital I to {@code i} plus a
     * combining dot), so no spelling changes sides.
     */
    private static boolean lowerEquals(String token, String faceName) {
        boolean equal = token.length() == faceName.length();
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c > 0x7F) {
                return token.toLowerCase(java.util.Locale.ROOT).equals(faceName);
            }
            if (c >= 'A' && c <= 'Z') {
                c += 'a' - 'A';
            }
            if (equal && c != faceName.charAt(i)) {
                equal = false;
            }
        }
        return equal;
    }

    static boolean biomeMatches(CtmRule rule, String biome) {
        List<String> biomes = rule.biomes();
        if (biomes.isEmpty()) {
            return true;
        }
        if (biome == null || canonicalBiomeIsEmpty(biome)) {
            return false;
        }
        String first = biomes.get(0);
        if (first.startsWith("!")) {
            // Whole-list inversion: matches when the biome is in none of them. The legacy
            // spelling "!jungle !deep_ocean" marks every token, so the leading "!" is
            // skipped on each one; only token 0 used to be, and "!deep_ocean" never
            // equalled the wanted biome, so the rule still matched there.
            for (int i = 0; i < biomes.size(); i++) {
                String b = biomes.get(i);
                if (canonicalBiomeEquals(b, b.startsWith("!") ? 1 : 0, biome)) {
                    return false;
                }
            }
            return true;
        }
        for (String b : biomes) {
            if (canonicalBiomeEquals(b, 0, biome)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code token} (read from {@code tokenOffset}, past an
     * inversion {@code !}) and {@code biome} have the same canonical
     * biome name, compared in place. Canonical is namespace stripped
     * ({@link ScannedCtmRule#bareName}: after the first {@code :}, up
     * to any second one), then the Random Entities canonicalization
     * ({@link MobRuleList#normalizeBiome}: ASCII lowercase, ASCII
     * whitespace/{@code _}/{@code -} dropped), so the legacy pack
     * spelling {@code ExtremeHills} matches the registry id
     * {@code minecraft:extreme_hills} the scanner captures. This runs
     * for every candidate rule on every face, and building both
     * canonical strings allocated a substring plus a normalized copy
     * per token per face even when nothing matched; walking both
     * windows allocates nothing. Non-ASCII characters are kept as-is
     * on both sides, exactly as {@code normalizeBiome} keeps them, so
     * a Kelvin-sign or NBSP spelling stays a differing name.
     */
    static boolean canonicalBiomeEquals(String token, int tokenOffset, String biome) {
        int tokenPos = canonicalStart(token, tokenOffset);
        int tokenEnd = canonicalEnd(token, tokenOffset, tokenPos);
        int biomePos = canonicalStart(biome, 0);
        int biomeEnd = canonicalEnd(biome, 0, biomePos);
        while (true) {
            tokenPos = nextCanonical(token, tokenPos, tokenEnd);
            biomePos = nextCanonical(biome, biomePos, biomeEnd);
            if (tokenPos >= tokenEnd || biomePos >= biomeEnd) {
                return tokenPos >= tokenEnd && biomePos >= biomeEnd;
            }
            if (foldAscii(token.charAt(tokenPos)) != foldAscii(biome.charAt(biomePos))) {
                return false;
            }
            tokenPos++;
            biomePos++;
        }
    }

    /** Whether {@code biome}'s canonical name (see above) is empty. */
    private static boolean canonicalBiomeIsEmpty(String biome) {
        int start = canonicalStart(biome, 0);
        int end = canonicalEnd(biome, 0, start);
        return nextCanonical(biome, start, end) >= end;
    }

    /** Start of the {@code bareName} window of {@code s} read from {@code offset}. */
    private static int canonicalStart(String s, int offset) {
        int colon = s.indexOf(':', offset);
        return colon >= 0 ? colon + 1 : offset;
    }

    /** End of the {@code bareName} window: a second {@code :} starts a props suffix. */
    private static int canonicalEnd(String s, int offset, int start) {
        if (start == offset) {
            return s.length();
        }
        int props = s.indexOf(':', start);
        return props >= 0 ? props : s.length();
    }

    /** First index at or after {@code pos} whose character survives canonicalization. */
    private static int nextCanonical(String s, int pos, int end) {
        while (pos < end) {
            char c = s.charAt(pos);
            if (c != '_' && c != '-' && c != ' ' && c != '\t' && c != '\n'
                    && c != '\r' && c != 0x0B && c != '\f') {
                break;
            }
            pos++;
        }
        return pos;
    }

    private static char foldAscii(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }
}
