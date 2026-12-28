package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Parsed MCPatcher Random Mobs {@code .properties} rule list.
 *
 * <p>Entries are indexed by numeric {@code .N} suffixes in ascending index
 * order. A leading-zero index ({@code skins.01}) names the same entry as
 * {@code skins.1} and is read through the spelling the pack wrote, mixed
 * spellings across prefixes included; two spellings of one prefix for one
 * index are ambiguous and fail closed. Each entry accepts both
 * {@code skins.N} (MCPatcher primary spelling,
 * preferred when both are present) and {@code textures.N} (OptiFine
 * compatibility spelling), optional {@code weights.N} (defaulting to 1 per
 * skin), optional {@code biomes.N} (canonicalized by {@link #normalizeBiome};
 * a leading {@code !} on the first token inverts the whole list into an
 * exclusion set), optional {@code heights.N}
 * (inclusive single-value or {@code min-max} ranges), optional legacy
 * {@code minHeight.N}/{@code maxHeight.N} bounds intersected with
 * {@code heights.N}, optional {@code baby.N} ({@code true} or
 * {@code false}: whether the entity is a baby, evaluated against its
 * live child state rather than first-seen origin, since a baby grows
 * up), and optional {@code professions.N} (a list of
 * 1.12.2 villager professions, numeric ids 0-5 or the names farmer,
 * librarian, priest, blacksmith, butcher, nitwit; evaluated against
 * the entity's live profession, and only entities that have one can
 * match), and optional {@code name.N} (the entity's custom name in
 * the CIT name form: exact, {@code !}-negated, {@code pattern:}/
 * {@code ipattern:} wildcards, {@code regex:}/{@code iregex:};
 * evaluated against the live custom name, so a rename re-evaluates,
 * and an unnamed entity matches only a negated condition). A skin range spanning more than 65536 collapses
 * to one {@link TileRange#SKIP} slot, mirroring {@link TileRange}, instead
 * of expanding unboundedly during pack scan; repeated legal ranges are
 * counted before expanding and refused whole past
 * {@link TileRange#MAX_EXPANDED_SLOTS} slots per entry (#2773 budget).</p>
 *
 * <p>Parsing fails closed: an entry carrying a condition Facet cannot
 * evaluate (any {@code *.N} key outside the allowlist above, e.g.
 * {@code colors.N}), a present-but-unparseable
 * condition, conditions with no {@code skins.N}/{@code textures.N}
 * at all, or a supported key with a garbled entry index
 * ({@code skins.1a}, {@code biomes.-1}, bare {@code skins=}: the leading
 * number, when there is one, names the entry it refuses, and a key with
 * no number at all retains one never-matching entry like an index past
 * {@link Integer#MAX_VALUE}), is retained as a never-matching entry.
 * Retaining it matters:
 * keeping it without the flag would broaden it to every mob and shadow
 * later entries, while dropping a sole entry would fall back to uniform
 * selection across all variants. When a rule list has zero entries,
 * {@link RandomEntityResolver} falls back to plain uniform selection
 * across all enumerated variants.</p>
 *
 * <p>Every entry retained as never-matching is named in
 * {@link #diagnostics()} with the reason it failed closed, so the pack
 * scanner can surface it and the runtime can log it at WARN; without
 * that, a pack author whose condition is misspelled or unsupported has
 * no way to tell why the entry never applies.</p>
 */
public final class MobRuleList {

    public static final MobRuleList EMPTY = new MobRuleList(List.of());

    /** Inclusive vertical height interval {@code [min, max]}. */
    public record HeightRange(int min, int max) {
        public boolean contains(int y) {
            return y >= min && y <= max;
        }
    }

    /**
     * One {@code .N} rule entry in ascending numeric order.
     * {@code neverMatches} marks an entry retained only so it cannot
     * broaden or shadow: it carried an unsupported or unparseable
     * condition, so it matches nothing and later entries still apply.
     */
    public record Entry(
            int index,
            boolean allSkins,
            List<Integer> skins,
            List<Integer> weights,
            Set<String> biomes,
            Set<String> excludedBiomes,
            List<HeightRange> heights,
            Boolean baby,
            Set<Integer> professions,
            String name,
            boolean neverMatches) {

        public Entry {
            skins = List.copyOf(skins);
            weights = List.copyOf(weights);
            biomes = Collections.unmodifiableSet(new LinkedHashSet<>(biomes));
            excludedBiomes = Collections.unmodifiableSet(new LinkedHashSet<>(excludedBiomes));
            heights = List.copyOf(heights);
            professions = Collections.unmodifiableSet(new LinkedHashSet<>(professions));
        }

        public boolean matchesBiome(String biomeId) {
            if (biomes.isEmpty() && excludedBiomes.isEmpty()) {
                return true;
            }
            // ASCII blank only: String.isBlank also reads Unicode
            // whitespace and FS-GS-RS-US as blank, so a biome id made
            // only of those refused even an exclusion-only entry
            // instead of matching like any other differing biome name
            // (an NBSP-only id already did). normalizeBiome below
            // already treats whitespace as ASCII.
            if (biomeId == null || asciiTrimStart(biomeId, 0, biomeId.length()) >= biomeId.length()) {
                return false;
            }
            String biome = normalizedBiomeKey(biomeId);
            if (biome.isEmpty() || excludedBiomes.contains(biome)) {
                return false;
            }
            return biomes.isEmpty() || biomes.contains(biome);
        }

        public boolean matchesHeight(int y) {
            if (heights.isEmpty()) {
                return true;
            }
            for (HeightRange range : heights) {
                if (range.contains(y)) {
                    return true;
                }
            }
            return false;
        }

        /** {@code baby} is {@code null} when the entry has no {@code baby.N} condition. */
        public boolean matchesBaby(boolean entityIsBaby) {
            return baby == null || baby == entityIsBaby;
        }

        /** {@code profession} is {@code null} for entities with no profession. */
        public boolean matchesProfession(Integer profession) {
            return professions.isEmpty()
                    || (profession != null && professions.contains(profession));
        }

        /** {@code name} is {@code null} when the entry has no {@code name.N} condition. */
        public boolean matchesName(String entityName) {
            return name == null || CitMatcher.nameMatches(name, entityName);
        }

        public boolean matches(String biomeId, int y, boolean entityIsBaby, Integer profession,
                String entityName) {
            return !neverMatches && matchesBiome(biomeId) && matchesHeight(y)
                    && matchesBaby(entityIsBaby) && matchesProfession(profession)
                    && matchesName(entityName);
        }

        /** No-name shorthand; {@code name.N} entries never match through it. */
        public boolean matches(String biomeId, int y, boolean entityIsBaby, Integer profession) {
            return name == null && matches(biomeId, y, entityIsBaby, profession, null);
        }

        /** No-profession shorthand; {@code professions.N} entries never match through it. */
        public boolean matches(String biomeId, int y, boolean entityIsBaby) {
            return matches(biomeId, y, entityIsBaby, null);
        }

        /** Adult-state shorthand; {@code baby.N=true} entries never match through it. */
        public boolean matches(String biomeId, int y, Integer profession) {
            return matches(biomeId, y, false, profession);
        }

        /** Adult, no-profession shorthand. */
        public boolean matches(String biomeId, int y) {
            return matches(biomeId, y, false, null);
        }
    }

    private final List<Entry> entries;
    private final List<String> diagnostics;

    private MobRuleList(List<Entry> entries) {
        this(entries, List.of());
    }

    private MobRuleList(List<Entry> entries, List<String> diagnostics) {
        this.entries = List.copyOf(entries);
        this.diagnostics = List.copyOf(diagnostics);
    }

    public List<Entry> entries() {
        return entries;
    }

    /**
     * One diagnostic per reason an entry was retained as never-matching,
     * in entry order, e.g. {@code "entry .2 never matches: unsupported
     * condition key 'professions.2'"}. Empty when every entry can match.
     */
    public List<String> diagnostics() {
        return diagnostics;
    }

    public boolean isEmpty() {
        return entries.isEmpty();
    }

    /**
     * Canonicalizes a biome identifier: ASCII lowercase with
     * whitespace, {@code _}, and {@code -} removed, so the legacy pack
     * spelling {@code ExtremeHills} and the registry id
     * {@code minecraft:extreme_hills} compare equal once the namespace is
     * stripped (see {@link #normalizedBiomeKey}). ASCII-only:
     * {@link Character#toLowerCase} also folds the Kelvin sign
     * (U+212A) to {@code k}, so a Kelvin-sign {@code darkforest} token landed
     * as {@code darkforest} instead of staying a differing name like
     * other Unicode spellings.
     */
    public static String normalizeBiome(String biome) {
        if (biome == null) {
            return "";
        }
        // Already canonical (no ASCII whitespace, separator or
        // uppercase left to drop or fold): the immutable input is its
        // own normalized form, so hand it back instead of building a
        // copy of the same characters. This runs in matchesBiome on
        // every mob check and per biomes= token at pack load; the
        // namespace colon is normalizedBiomeKey's, so it stays.
        boolean canonical = true;
        for (int i = 0; i < biome.length(); i++) {
            char c = biome.charAt(i);
            if (isAsciiWhitespace(c) || c == '_' || c == '-'
                    || (c >= 'A' && c <= 'Z')) {
                canonical = false;
                break;
            }
        }
        if (canonical) {
            return biome;
        }
        StringBuilder out = new StringBuilder(biome.length());
        for (int i = 0; i < biome.length(); i++) {
            char c = biome.charAt(i);
            if (!isAsciiWhitespace(c) && c != '_' && c != '-') {
                out.append(c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c);
            }
        }
        return out.toString();
    }

    // Package-private so the contract test can pin the tail-only
    // ruling. matchesBiome runs this on every mob check (and the
    // biomes= parse on every token at pack load): the old form
    // normalized the whole id first, so a namespaced id whose tail
    // needed work (minecraft:extreme_hills) paid a StringBuilder
    // copy of namespace and tail together, then a second substring
    // copy cutting the namespace back off - and a namespace needing
    // work forced the builder even when the tail was already
    // canonical. Normalization drops whitespace/_/- and folds A-Z;
    // it never creates or removes a colon, so the first colon of
    // the raw id is the first colon of the normalized id and the
    // normalized tail is exactly normalizeBiome of the raw tail.
    // Cut at that colon first and normalize only the tail; a
    // canonical tail is the substring itself, with no builder.
    static String normalizedBiomeKey(String biomeId) {
        if (biomeId == null) {
            return "";
        }
        int colon = biomeId.indexOf(':');
        return normalizeBiome(colon >= 0 ? biomeId.substring(colon + 1) : biomeId);
    }

    /**
     * The {@code *.N} keys Facet can evaluate. Any other {@code *.N} key on
     * an entry (an unknown condition, a misspelling, a
     * future condition) makes that entry never match instead of being
     * silently dropped and broadening the rule.
     */
    private static final Set<String> SUPPORTED_PREFIXES = Set.of(
            "skins", "textures", "weights", "biomes", "heights", "minHeight", "maxHeight", "baby",
            "professions", "name");

    /**
     * The canonical spelling of a supported prefix written in any ASCII
     * case ({@code SKINS.1}, {@code MinHeight.1}), or {@code null} when
     * the prefix is not a supported key at all. The values beside these
     * keys already fold case (baby, profession and biome names), so an
     * uppercase prefix is the same key, not an unsupported condition.
     * Matching is ASCII-only: {@code equalsIgnoreCase} also folds
     * Unicode case, so a long-s {@code \u017fkins.1} or dotless-i
     * {@code sk\u0131ns.1}/{@code b\u0131omes.1} prefix applied as the
     * known key instead of refusing the entry as an unsupported
     * condition like any other mistyped key. Prefixes with no Unicode
     * fold ({@code textures}/{@code weights}/{@code maxHeight}/
     * {@code baby}) move to the same match for parity.
     */
    private static String canonicalPrefix(String key, int start, int end) {
        for (String supported : SUPPORTED_PREFIXES) {
            if (asciiEqualsIgnoreCase(key, start, end, supported)) {
                return supported;
            }
        }
        return null;
    }

    /** ASCII-only case-insensitive match; see {@link #canonicalPrefix}. */
    private static boolean asciiEqualsIgnoreCase(String a, String b) {
        if (a.length() != b.length()) {
            return false;
        }
        for (int i = 0; i < a.length(); i++) {
            char x = a.charAt(i);
            char y = b.charAt(i);
            if (x >= 'A' && x <= 'Z') {
                x = (char) (x + ('a' - 'A'));
            }
            if (y >= 'A' && y <= 'Z') {
                y = (char) (y + ('a' - 'A'));
            }
            if (x != y) {
                return false;
            }
        }
        return true;
    }

    public static MobRuleList parse(McPatcherProperties props) {
        if (props == null || props.asMap().isEmpty()) {
            return EMPTY;
        }
        TreeSet<Integer> indices = new TreeSet<>();
        // Index texts that are all digits but do not fit an int (skins.2147483648).
        java.util.Set<String> overflowIndices = new java.util.LinkedHashSet<>();
        Map<Integer, List<String>> unsupported = new LinkedHashMap<>();
        // Actual key spelling per entry index and prefix (skins.01 vs skins.1), so the
        // reads below go through the key the pack wrote instead of orphaning it.
        Map<Integer, Map<String, String>> actualKeys = new LinkedHashMap<>();
        Map<Integer, List<String>> duplicateSpellings = new LinkedHashMap<>();
        // Supported keys with a garbled entry index (skins.1a, biomes.-1, bare
        // skins=). Dropping one read a sole entry as EMPTY (uniform selection)
        // and widened a numbered entry whose condition it was. A leading
        // number names the entry it refuses; a key with no number at all is
        // retained beside the overflow-index entry below. Multi-dot keys keep
        // the existing handling further down (nbt.N.TAG and friends).
        Map<Integer, List<String>> garbledKeys = new LinkedHashMap<>();
        List<String> unnumberedGarbledKeys = new ArrayList<>();
        for (String key : props.asMap().keySet()) {
            // Read the head, prefix and index text in place: cutting
            // them out allocated a head substring for every key and
            // the index text up to three times per key at pack load.
            int headDot = key.indexOf('.');
            int headEnd = headDot < 0 ? key.length() : headDot;
            if (canonicalPrefix(key, 0, headEnd) != null
                    && (headDot < 0 || key.indexOf('.', headDot + 1) < 0)) {
                int suffixStart = headDot < 0 ? key.length() : headDot + 1;
                if (parseNonNegativeInt(key, suffixStart, key.length()) == null
                        && !isOverflowIndex(key, suffixStart, key.length())) {
                    Integer named = leadingIndex(key, suffixStart, key.length());
                    if (named == null) {
                        unnumberedGarbledKeys.add(key);
                    } else {
                        indices.add(named);
                        garbledKeys.computeIfAbsent(named, k -> new ArrayList<>()).add(key);
                    }
                    continue;
                }
            }
            int dot = key.lastIndexOf('.');
            if (dot <= 0 || dot + 1 >= key.length()) {
                continue;
            }
            Integer n = parseNonNegativeInt(key, dot + 1, key.length());
            int prefixEnd = dot;
            if (n == null && isOverflowIndex(key, dot + 1, key.length())) {
                // Not a skipped key: the entry exists, it just cannot be numbered. Dropping it
                // let a sole entry widen to uniform selection everywhere.
                overflowIndices.add(asciiTrimmed(key, dot + 1, key.length()));
                continue;
            }
            if (n == null) {
                // Documented nbt.N.TAG conditions end in the tag name,
                // not the entry index. A numeric second segment still
                // names an entry; no supported key has that shape, so
                // it records as unsupported below instead of being
                // silently dropped and broadening the entry.
                int firstDot = key.indexOf('.');
                int secondDot = firstDot < 0 ? -1 : key.indexOf('.', firstDot + 1);
                if (firstDot <= 0 || secondDot < 0 || secondDot + 1 >= key.length()) {
                    continue;
                }
                n = parseNonNegativeInt(key, firstDot + 1, secondDot);
                if (n == null && isOverflowIndex(key, firstDot + 1, secondDot)) {
                    overflowIndices.add(asciiTrimmed(key, firstDot + 1, secondDot));
                    continue;
                }
                if (n == null) {
                    continue;
                }
                prefixEnd = key.length();
            }
            // Any *.N key creates its entry, not only skins.N/textures.N:
            // a condition-only entry (biomes.N, colors.N, ...) dropped here
            // would broaden a sole entry to uniform selection.
            indices.add(n);
            String canonical = canonicalPrefix(key, 0, prefixEnd);
            if (canonical == null) {
                unsupported.computeIfAbsent(n, k -> new ArrayList<>()).add(key);
            } else {
                Map<String, String> keysForEntry =
                        actualKeys.computeIfAbsent(n, k -> new LinkedHashMap<>());
                String previous = keysForEntry.putIfAbsent(canonical, key);
                if (previous != null && !previous.equals(key)) {
                    // The exact canonical spelling wins over a case variant
                    // carrying the same index text (skins.1 over SKINS.1),
                    // as for the sibling CIT/CTM/Sky keys. Any other second
                    // spelling (skins.01 beside skins.1, SKINS.01 beside
                    // skins.1) stays ambiguous and fails closed.
                    int previousDot = previous.lastIndexOf('.');
                    int keyDot = key.lastIndexOf('.');
                    boolean sameIndexText = previous.length() - previousDot
                                    == key.length() - keyDot
                            && previous.regionMatches(previousDot + 1, key, keyDot + 1,
                                    key.length() - keyDot - 1);
                    boolean keyIsCanonical = canonical.length() == prefixEnd
                            && key.regionMatches(0, canonical, 0, prefixEnd);
                    boolean previousIsCanonical = canonical.length() == previousDot
                            && previous.regionMatches(0, canonical, 0, previousDot);
                    if (sameIndexText && keyIsCanonical && !previousIsCanonical) {
                        keysForEntry.put(canonical, key);
                    } else if (!(sameIndexText && previousIsCanonical && !keyIsCanonical)) {
                        duplicateSpellings.computeIfAbsent(n, k -> new ArrayList<>())
                                .add("duplicate '" + previous + "'/'" + key
                                        + "' spellings for one entry");
                    }
                }
            }
        }
        if (indices.isEmpty() && overflowIndices.isEmpty() && unnumberedGarbledKeys.isEmpty()) {
            return EMPTY;
        }

        List<Entry> parsed = new ArrayList<>(indices.size());
        List<String> diagnostics = new ArrayList<>();
        for (int n : indices) {
            String suffix = "." + n;
            Map<String, String> keys = actualKeys.getOrDefault(n, Map.of());
            java.util.function.Function<String, String> actualKey =
                    prefix -> keys.getOrDefault(prefix, prefix + suffix);
            List<String> reasons = new ArrayList<>(
                    duplicateSpellings.getOrDefault(n, List.of()));
            for (String key : unsupported.getOrDefault(n, List.of())) {
                reasons.add("unsupported condition key '" + key + "'");
            }
            for (String key : garbledKeys.getOrDefault(n, List.of())) {
                reasons.add("garbled key '" + key + "' has no parseable entry index");
            }
            boolean neverMatches = !reasons.isEmpty();
            // skins.N takes precedence over textures.N when both are present.
            String skinKey = actualKey.apply("skins");
            List<String> skinTokens = props.tokens(skinKey);
            if (skinTokens.isEmpty()) {
                skinKey = actualKey.apply("textures");
                skinTokens = props.tokens(skinKey);
            }
            // Count before expanding (#2773 budget, Random seat): the
            // per-token span cap does not bound repeated legal tokens.
            String skinBudgetRefusal = skinBudgetRefusal(skinKey, skinTokens);
            boolean allSkins = false;
            boolean skinsUnparseable = false;
            List<Integer> skins = new ArrayList<>();
            for (String token : skinBudgetRefusal == null ? skinTokens : List.<String>of()) {
                // Match the wildcard spellings in place: the old form
                // lower-cased a copy of every skins token just to compare
                // against three fixed words. Matching stays ASCII-only,
                // so a fullwidth or Greek-alpha spelling still refuses
                // the entry instead of folding onto the wildcard (no
                // non-ASCII character lower-cases to a, l, n or y, so
                // the old Locale.ROOT copy ruled the same way).
                if (token.equals("*") || asciiEqualsIgnoreCase(token, "all")
                        || asciiEqualsIgnoreCase(token, "any")) {
                    // The wildcard is only valid as the sole token: beside
                    // anything else it would swallow a garbage token (or a
                    // real index whose weights slot then shifts), so the
                    // entry fails closed like every sibling key.
                    if (skinTokens.size() > 1) {
                        skinsUnparseable = true;
                    } else {
                        allSkins = true;
                    }
                    continue;
                }
                if (!parseSkinToken(token, skins)) {
                    // A dropped token would shift every later weights.N slot onto
                    // the wrong skin, so the whole entry is refused instead.
                    skinsUnparseable = true;
                }
            }
            if (!allSkins && skinsUnparseable) {
                neverMatches = true;
                if (!skins.isEmpty()) {
                    reasons.add("'" + actualKey.apply("skins")
                            + "' has an unparseable skin token or a wildcard beside other tokens");
                }
            }
            if (skinBudgetRefusal != null) {
                neverMatches = true;
                reasons.add(skinBudgetRefusal);
            } else if (!allSkins && skins.isEmpty()) {
                // No skins at all (condition-only entry) or present but
                // unparseable skins: retain as never-matching rather than
                // dropping the entry (a dropped sole entry would fall
                // back to uniform selection).
                neverMatches = true;
                if (props.contains(actualKey.apply("skins")) || props.contains(actualKey.apply("textures"))) {
                    reasons.add("'" + actualKey.apply("skins") + "' has no parseable skin index");
                } else if (!garbledKeys.containsKey(n)) {
                    // An entry that exists only through a garbled key is
                    // already named by that key's reason above.
                    reasons.add("no '" + actualKey.apply("skins") + "'/'"
                            + actualKey.apply("textures") + "' for its conditions");
                }
            }

            List<Integer> weights = parseWeights(props.tokens(actualKey.apply("weights")));
            if (weights != null && weights.isEmpty() && props.contains(actualKey.apply("weights"))) {
                // Present but tokenless ("weights.1="): the pack tried to set weights and none
                // can be read, so the entry must not fall back to uniform picking silently. Like
                // the sibling skins/biomes/heights keys it fails closed, and says why.
                neverMatches = true;
                reasons.add("'" + actualKey.apply("weights") + "' has no weight");
            }
            if (weights == null) {
                // A non-numeric weight token cannot be skipped without moving the
                // later weights onto the wrong skins, and a negative one has no meaning:
                // refuse the entry and say why.
                weights = List.of();
                neverMatches = true;
                reasons.add("'" + actualKey.apply("weights") + "' has a weight that is not a non-negative whole number");
            }

            Set<String> biomes = new LinkedHashSet<>();
            Set<String> excludedBiomes = new LinkedHashSet<>();
            if (props.contains(actualKey.apply("biomes"))) {
                String biomeError = parseBiomes(props.tokens(actualKey.apply("biomes")), biomes, excludedBiomes);
                if (biomeError != null) {
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("biomes") + "' " + biomeError);
                } else if (biomes.isEmpty() && excludedBiomes.isEmpty()) {
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("biomes") + "' has no parseable biome name");
                }
            }

            List<HeightRange> heights = List.of();
            boolean heightsPresent = props.contains(actualKey.apply("heights"));
            if (heightsPresent) {
                heights = parseHeights(props.tokens(actualKey.apply("heights")));
                if (heights == null) {
                    // A garbage token beside valid ones must not silently
                    // narrow the entry to the valid remainder (the sibling
                    // skins/weights/biomes keys all refuse on any bad token).
                    heights = List.of();
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("heights") + "' has an unparseable height");
                } else if (heights.isEmpty()) {
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("heights") + "' has no parseable height");
                }
            }
            HeightRange bounds = parseHeightBounds(
                    props, actualKey.apply("minHeight"), actualKey.apply("maxHeight"));
            if (bounds == INVALID_BOUNDS) {
                neverMatches = true;
                reasons.add("'" + actualKey.apply("minHeight") + "'/'"
                        + actualKey.apply("maxHeight")
                        + "' is unparseable or min exceeds max");
            } else if (bounds != null && !heightsPresent) {
                heights = List.of(bounds);
            } else if (bounds != null && !heights.isEmpty()) {
                heights = intersect(heights, bounds);
                if (heights.isEmpty()) {
                    // heights.N and the bounds are disjoint: no y matches.
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("heights") + "' does not intersect '"
                            + actualKey.apply("minHeight") + "'/'"
                            + actualKey.apply("maxHeight") + "'");
                }
            }

            Boolean baby = null;
            if (props.contains(actualKey.apply("baby"))) {
                String babyText = props.get(actualKey.apply("baby"));
                // Match on the ASCII-trimmed bounds in place: the old
                // form materialised the trimmed copy and its lower-cased
                // copy of every baby value just to compare against two
                // fixed words. Matching stays ASCII-only, so a long-s
                // fal\u017fe or a fullwidth spelling still refuses the
                // entry instead of folding onto the known value (no
                // non-ASCII character lower-cases to t, r, u, e, f, a,
                // l or s), and a control or em-space pad stays in the
                // value and refuses whole, as before.
                if (babyText != null && asciiTrimmedEqualsIgnoreCase(babyText, "true")) {
                    baby = Boolean.TRUE;
                } else if (babyText != null && asciiTrimmedEqualsIgnoreCase(babyText, "false")) {
                    baby = Boolean.FALSE;
                } else {
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("baby") + "' is not true or false");
                }
            }

            Set<Integer> professions = new LinkedHashSet<>();
            if (props.contains(actualKey.apply("professions"))) {
                List<String> tokens = props.tokens(actualKey.apply("professions"));
                if (tokens.isEmpty()) {
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("professions") + "' has no profession");
                }
                for (String token : tokens) {
                    Integer profession = parseProfession(token);
                    if (profession == null) {
                        neverMatches = true;
                        reasons.add("'" + actualKey.apply("professions") + "' has an unparseable profession");
                        break;
                    }
                    professions.add(profession);
                }
            }

            String name = null;
            if (props.contains(actualKey.apply("name"))) {
                String nameText = props.get(actualKey.apply("name"));
                String refusal = CitMatcher.nameValueRefusal(nameText);
                if (refusal != null) {
                    // An empty or uncompilable name condition must not
                    // silently widen to every mob or narrow to none
                    // without a reason: refuse the entry and say why.
                    neverMatches = true;
                    reasons.add("'" + actualKey.apply("name") + "' " + refusal);
                } else {
                    name = nameText;
                }
            }

            parsed.add(new Entry(n, allSkins, allSkins ? List.of() : skins, weights,
                    biomes, excludedBiomes, heights, baby, professions, name, neverMatches));
            for (String reason : reasons) {
                diagnostics.add("entry " + suffix + " never matches: " + reason);
            }
        }
        if (!overflowIndices.isEmpty() || !unnumberedGarbledKeys.isEmpty()) {
            // One never-matching entry stands for every entry whose index overflows an int and
            // every garbled supported key with no number to name an entry, after the numbered
            // ones; it matches nothing but keeps the pack from reading as uniform.
            parsed.add(new Entry(Integer.MAX_VALUE, false, List.of(), List.of(), Set.of(), Set.of(),
                    List.of(), null, Set.of(), null, true));
            for (String index : overflowIndices) {
                diagnostics.add("entry ." + index + " never matches: the index is larger than "
                        + Integer.MAX_VALUE);
            }
            for (String key : unnumberedGarbledKeys) {
                diagnostics.add("garbled key '" + key
                        + "' never matches: it has no parseable entry index");
            }
        }
        return new MobRuleList(parsed, diagnostics);
    }

    /** True for non-empty ASCII digits that {@link Integer#parseInt} cannot hold. */
    private static boolean isOverflowIndex(String s, int start, int end) {
        int first = start;
        int last = end;
        while (first < last && isAsciiWhitespace(s.charAt(first))) {
            first++;
        }
        while (last > first && isAsciiWhitespace(s.charAt(last - 1))) {
            last--;
        }
        if (first >= last) {
            return false;
        }
        for (int i = first; i < last; i++) {
            if (s.charAt(i) < '0' || s.charAt(i) > '9') {
                return false;
            }
        }
        return parseNonNegativeInt(s, first, last) == null;
    }

    /**
     * The entry a garbled index suffix names by its leading number
     * ({@code 1a}, {@code -1}, {@code +1a} all name entry 1), or
     * {@code null} when it carries no number that fits an int
     * ({@code abc}, the empty suffix of {@code skins.}, a digit run past
     * {@link Integer#MAX_VALUE}).
     */
    private static Integer leadingIndex(String s, int start, int end) {
        int first = start;
        int last = end;
        while (first < last && isAsciiWhitespace(s.charAt(first))) {
            first++;
        }
        while (last > first && isAsciiWhitespace(s.charAt(last - 1))) {
            last--;
        }
        int i = first < last && (s.charAt(first) == '-' || s.charAt(first) == '+')
                ? first + 1 : first;
        int digitsStart = i;
        while (i < last && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
            i++;
        }
        if (i == digitsStart) {
            return null;
        }
        // Strip leading zeroes in place (keeping one for an all-zero
        // run, as the old replaceFirst("^0+(?!$)") did) instead of
        // compiling that regex and allocating both substrings per
        // garbled key at pack load.
        int firstDigit = digitsStart;
        while (firstDigit < i - 1 && s.charAt(firstDigit) == '0') {
            firstDigit++;
        }
        return i - firstDigit > 10 ? null : parseNonNegativeInt(s, firstDigit, i);
    }

    /** Sentinel for a present-but-unparseable minHeight/maxHeight pair. */
    private static final HeightRange INVALID_BOUNDS = new HeightRange(1, 0);

    /**
     * The legacy {@code minHeight.N}/{@code maxHeight.N} bound as one range,
     * {@code null} when neither key is present, or {@link #INVALID_BOUNDS}
     * when a present value is unparseable or min exceeds max.
     */
    private static HeightRange parseHeightBounds(
            McPatcherProperties props, String minKey, String maxKey) {
        String minText = props.get(minKey);
        String maxText = props.get(maxKey);
        if (minText == null && maxText == null) {
            return null;
        }
        Integer min = minText == null ? Integer.valueOf(Integer.MIN_VALUE) : parseHeightInt(minText, 0, minText.length());
        Integer max = maxText == null ? Integer.valueOf(Integer.MAX_VALUE) : parseHeightInt(maxText, 0, maxText.length());
        if (min == null || max == null || min > max) {
            return INVALID_BOUNDS;
        }
        return new HeightRange(min, max);
    }

    private static List<HeightRange> intersect(List<HeightRange> ranges, HeightRange bounds) {
        List<HeightRange> out = new ArrayList<>(ranges.size());
        for (HeightRange range : ranges) {
            int min = Math.max(range.min(), bounds.min());
            int max = Math.min(range.max(), bounds.max());
            if (min <= max) {
                out.add(new HeightRange(min, max));
            }
        }
        return out;
    }

    /**
     * The named total-expansion refusal for {@code key}'s tokens, or
     * {@code null} when they fit {@link TileRange#MAX_EXPANDED_SLOTS}.
     * Counted in the skins grammar without expanding: a range inside the
     * per-token cap contributes its span plus one, every other token
     * (single, wildcard, unparseable, or a range wider than the cap
     * collapsing to one SKIP) contributes one.
     */
    private static String skinBudgetRefusal(String key, List<String> tokens) {
        long total = 0;
        for (String token : tokens) {
            long contribution = 1;
            int dash = token.indexOf('-');
            if (dash > 0 && dash + 1 < token.length()) {
                Integer start = parsePositiveInt(token, 0, dash);
                Integer end = parsePositiveInt(token, dash + 1, token.length());
                if (start != null && end != null) {
                    long span = Math.abs((long) end - (long) start);
                    contribution = span > TileRange.MAX_RANGE_SPAN ? 1 : span + 1;
                }
            }
            total += contribution;
        }
        if (total <= TileRange.MAX_EXPANDED_SLOTS) {
            return null;
        }
        return key + "= expands to " + total + " slots, exceeding the per-rule budget of "
                + TileRange.MAX_EXPANDED_SLOTS + " slots";
    }

    private static boolean parseSkinToken(String token, List<Integer> out) {
        int dash = token.indexOf('-');
        if (dash > 0 && dash + 1 < token.length()) {
            Integer start = parsePositiveInt(token, 0, dash);
            Integer end = parsePositiveInt(token, dash + 1, token.length());
            if (start != null && end != null) {
                long span = Math.abs((long) end - (long) start);
                if (span > 65_536L) {
                    // Mirror TileRange: one sentinel slot keeps weights.N
                    // alignment for later tokens; the resolver treats it as
                    // an out-of-range skin and falls back to the base texture.
                    out.add(TileRange.SKIP);
                    return true;
                }
                int step = start <= end ? 1 : -1;
                for (int v = start; ; v += step) {
                    out.add(v);
                    if (v == end) {
                        break;
                    }
                }
                return true;
            }
            return false;
        }
        Integer single = parsePositiveInt(token, 0, token.length());
        if (single != null) {
            out.add(single);
            return true;
        }
        return false;
    }

    private static List<Integer> parseWeights(List<String> tokens) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        List<Integer> out = new ArrayList<>(tokens.size());
        for (String token : tokens) {
            // Plain digits only, scanned in place on the ASCII-trimmed
            // bounds: parseInt would also accept a leading '+' (+5)
            // and signed zero (-0), landing them as the plain form,
            // mirroring heights.N= values. A negative weight used to
            // clamp to 0, so "-5 -1" became [0, 0] and the entry
            // matched while picking nothing it was told to; like an
            // unparseable token it refuses the entry (an explicit 0
            // stays valid: that skin is never picked).
            Integer w = parseNonNegativeInt(token, 0, token.length());
            if (w == null) {
                return null;
            }
            out.add(w);
        }
        return out;
    }

    /**
     * Splits {@code biomes.N} tokens into positive or excluded canonical
     * names. A {@code !} on the first token inverts the whole list (the
     * documented form, as in CTM's {@code biomeMatches}): every token is
     * an exclusion, with a leading {@code !} stripped per token so the
     * legacy {@code !a !b} spelling keeps working. A {@code !} token in a
     * non-inverted list is not that grammar, so it is refused rather
     * than guessed at. Returns the refusal reason, or {@code null}.
     */
    private static String parseBiomes(List<String> tokens, Set<String> biomes, Set<String> excludedBiomes) {
        boolean inverted = !tokens.isEmpty() && tokens.get(0).startsWith("!");
        for (String token : tokens) {
            boolean negated = token.startsWith("!");
            if (negated && !inverted) {
                return "has a misplaced '!' (only the first token may start with '!')";
            }
            String name = negated ? token.substring(1) : token;
            if (name.startsWith("!")) {
                return "has a misplaced '!' (only the first token may start with '!')";
            }
            String norm = normalizedBiomeKey(name);
            if (norm.isEmpty()) {
                return "has an unparseable biome name";
            }
            (inverted ? excludedBiomes : biomes).add(norm);
        }
        return null;
    }

    /**
     * The {@code heights.N=} list: single heights and inclusive ranges, with a
     * negative end in parentheses as the grammar writes it ({@code (-3)-64}),
     * mirroring CTM. Returns {@code null} when any token does not parse, so
     * the caller refuses the entry instead of installing it narrowed to the
     * valid remainder; an empty token list stays an empty list.
     */
    private static List<HeightRange> parseHeights(List<String> tokens) {
        if (tokens.isEmpty()) {
            return List.of();
        }
        List<HeightRange> out = new ArrayList<>(tokens.size());
        for (String token : tokens) {
            HeightRange range = parseHeightRange(token);
            if (range == null) {
                return null;
            }
            out.add(range);
        }
        return out;
    }

    private static HeightRange parseHeightRange(String token) {
        // Scan the ASCII-trimmed bounds in place: the old form cut a
        // trimmed copy of every token and a substring of each end
        // only to parse them, keeping none of the copies.
        int start = asciiTrimStart(token, 0, token.length());
        int end = asciiTrimEnd(token, start, token.length());
        // A parenthesised end is one number, sign included: (-3)-64, (-3)-(-1).
        int dash;
        if (start < end && token.charAt(start) == '(') {
            int close = token.indexOf(')', start);
            if (close < 0 || close >= end) {
                return null;
            }
            if (close == end - 1) {
                Integer single = parseHeightEnd(token, start, end);
                return single == null ? null : new HeightRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            // Find the separator after the first character so "-10-20"
            // keeps its sign.
            dash = start < end ? token.indexOf('-', start + 1) : -1;
            if (dash < 0 || dash >= end) {
                Integer single = parseHeightEnd(token, start, end);
                return single == null ? null : new HeightRange(single, single);
            }
        }
        Integer min = parseHeightEnd(token, start, dash);
        Integer max = parseHeightEnd(token, dash + 1, end);
        return min == null || max == null ? null
                : new HeightRange(Math.min(min, max), Math.max(min, max));
    }

    private static Integer parseHeightEnd(String text, int from, int to) {
        int start = asciiTrimStart(text, from, to);
        int end = asciiTrimEnd(text, start, to);
        boolean parenthesised = end - start > 2
                && text.charAt(start) == '(' && text.charAt(end - 1) == ')';
        Integer value = parenthesised
                ? parseHeightInt(text, start + 1, end - 1)
                : parseHeightInt(text, start, end);
        // Parentheses are only the negative-end spelling ((-3)-64);
        // a parenthesised non-negative end such as (64) is garbled,
        // not the plain 64 form, mirroring CTM heights=.
        if (parenthesised && value != null && value >= 0) {
            return null;
        }
        return value;
    }

    /**
     * One {@code professions.N} token: a 1.12.2 villager profession id
     * (0 farmer, 1 librarian, 2 priest, 3 blacksmith, 4 butcher,
     * 5 nitwit) or that profession's name, case-insensitive. Anything
     * else returns {@code null} so the caller refuses the entry.
     */
    private static Integer parseProfession(String token) {
        // Compare in place on the ASCII-trimmed bounds: the old form
        // materialised a trimmed copy and an ASCII-lowered copy of every
        // token just to switch on it. Matching stays ASCII-only, so a
        // Kelvin-spelled blac\u212asmith, a long-s prie\u017ft or a
        // dotless-i n\u0131tw\u0131t still refuses the entry instead of
        // folding onto the known name like String.toLowerCase /
        // equalsIgnoreCase would.
        int start = 0;
        int end = token.length();
        while (start < end && isAsciiWhitespace(token.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(token.charAt(end - 1))) {
            end--;
        }
        if (start < end) {
            boolean allDigits = true;
            int value = 0;
            for (int i = start; i < end; i++) {
                char c = token.charAt(i);
                if (c < '0' || c > '9') {
                    allDigits = false;
                    break;
                }
                // Cap past the last valid id: a larger plain-digit value
                // refused as an out-of-range id, and one too long for an
                // int refused as unparseable; both end at null, and the
                // cap keeps a long zero-padded form ("000...05") exact.
                if (value <= 5) {
                    value = value * 10 + (c - '0');
                }
            }
            if (allDigits) {
                return value <= 5 ? value : null;
            }
        }
        // The 1.14 rename of the priest profession: a modern pack
        // naming "cleric" refused the whole entry as an unparseable
        // profession, though it is the same fixed id 2. The career
        // splits (toolsmith, fisherman, cartographer, ...) stay out:
        // they name one career of a 1.12.2 profession, so mapping
        // them onto the profession id would widen the entry.
        if (asciiEqualsIgnoreCase(token, start, end, "farmer")) {
            return 0;
        }
        if (asciiEqualsIgnoreCase(token, start, end, "librarian")) {
            return 1;
        }
        if (asciiEqualsIgnoreCase(token, start, end, "priest")
                || asciiEqualsIgnoreCase(token, start, end, "cleric")) {
            return 2;
        }
        if (asciiEqualsIgnoreCase(token, start, end, "blacksmith")) {
            return 3;
        }
        if (asciiEqualsIgnoreCase(token, start, end, "butcher")) {
            return 4;
        }
        if (asciiEqualsIgnoreCase(token, start, end, "nitwit")) {
            return 5;
        }
        return null;
    }

    /** ASCII-only case-insensitive match of the ASCII-trimmed bounds of {@code s} against a lowercase word. */
    private static boolean asciiTrimmedEqualsIgnoreCase(String s, String word) {
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return asciiEqualsIgnoreCase(s, start, end, word);
    }

    /** ASCII-only case-insensitive match of {@code s[start, end)} against a word. */
    private static boolean asciiEqualsIgnoreCase(String s, int start, int end, String word) {
        if (end - start != word.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            char c = s.charAt(start + i);
            char w = word.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                c = (char) (c + ('a' - 'A'));
            }
            if (w >= 'A' && w <= 'Z') {
                w = (char) (w + ('a' - 'A'));
            }
            if (c != w) {
                return false;
            }
        }
        return true;
    }

    /**
     * Plain ASCII digits in {@code s[start, end)} (ASCII-whitespace
     * padded, as the substring form trimmed), parsed in place: a
     * leading {@code +}, a sign, a Unicode digit or a value past
     * {@link Integer#MAX_VALUE} refuses exactly as
     * the copying form did on the cut-out text, and a long
     * leading-zero run still lands on its value.
     */
    private static Integer parseNonNegativeInt(String s, int start, int end) {
        int first = start;
        int last = end;
        while (first < last && isAsciiWhitespace(s.charAt(first))) {
            first++;
        }
        while (last > first && isAsciiWhitespace(s.charAt(last - 1))) {
            last--;
        }
        if (first >= last) {
            return null;
        }
        int value = 0;
        for (int i = first; i < last; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            int digit = c - '0';
            if (value > (Integer.MAX_VALUE - digit) / 10) {
                return null;
            }
            value = value * 10 + digit;
        }
        return value;
    }

    /** One {@code skins.N} token/range end in {@code s[start, end)}: plain digits, at least 1. */
    private static Integer parsePositiveInt(String s, int start, int end) {
        Integer v = parseNonNegativeInt(s, start, end);
        return v != null && v >= 1 ? v : null;
    }

    /**
     * One {@code heights.N}/{@code minHeight.N}/{@code maxHeight.N}
     * value: plain digits, a negative value only as {@code -N} (or
     * {@code (-N)} in {@code heights.N}). {@code parseInt} would also
     * accept a leading {@code +} ({@code +64}) and signed zero
     * ({@code -0}), landing them as the plain form, mirroring Sky
     * {@code heights=} / CTM {@code heights=} ends.
     */
    private static Integer parseHeightInt(String s, int from, int to) {
        int first = asciiTrimStart(s, from, to);
        int last = asciiTrimEnd(s, first, to);
        boolean negative = first < last && s.charAt(first) == '-';
        int i = negative ? first + 1 : first;
        if (i >= last) {
            return null;
        }
        // Accumulate the magnitude in place, capped at the int limit
        // for the sign, so a value past it refuses exactly as
        // Integer.parseInt did and a long leading-zero run still
        // lands on its value.
        long limit = negative ? -(long) Integer.MIN_VALUE : Integer.MAX_VALUE;
        long value = 0;
        boolean nonZero = false;
        for (; i < last; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            nonZero |= c != '0';
            value = value * 10 + (c - '0');
            if (value > limit) {
                return null;
            }
        }
        if (negative && !nonZero) {
            return null;
        }
        return (int) (negative ? -value : value);
    }

    // Properties whitespace is ASCII: String.trim also strips the
    // control characters at or below space, and Character.isWhitespace
    // also drops Unicode whitespace and FS-GS-RS-US, so a control or
    // Unicode pad that survives the properties layer as a unicode
    // escape (baby.1=<FS>true, biomes.1=extreme<em-space>hills) landed
    // as the canonical value. Trim/drop ASCII whitespace only, like
    // the sibling CTM/CIT values; the pad stays in the value and the
    // entry refuses whole through the existing never-matching path.
    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r'
                || c == 0x0B || c == '\f';
    }

    /** The ASCII-trimmed {@code s[start, end)} as a string, cut only when retained. */
    private static String asciiTrimmed(String s, int start, int end) {
        int first = start;
        int last = end;
        while (first < last && isAsciiWhitespace(s.charAt(first))) {
            first++;
        }
        while (last > first && isAsciiWhitespace(s.charAt(last - 1))) {
            last--;
        }
        return s.substring(first, last);
    }

    /** First index in {@code s[start, end)} past ASCII-whitespace pads. */
    private static int asciiTrimStart(String s, int start, int end) {
        int first = start;
        while (first < end && isAsciiWhitespace(s.charAt(first))) {
            first++;
        }
        return first;
    }

    /** End index of {@code s[start, end)} before ASCII-whitespace pads. */
    private static int asciiTrimEnd(String s, int start, int end) {
        int last = end;
        while (last > start && isAsciiWhitespace(s.charAt(last - 1))) {
            last--;
        }
        return last;
    }
}
