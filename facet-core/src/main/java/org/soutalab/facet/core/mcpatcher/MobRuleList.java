package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 * match). A skin range spanning more than 65536 collapses
 * to one {@link TileRange#SKIP} slot, mirroring {@link TileRange}, instead
 * of expanding unboundedly during pack scan; repeated legal ranges are
 * counted before expanding and refused whole past
 * {@link TileRange#MAX_EXPANDED_SLOTS} slots per entry (#2773 budget).</p>
 *
 * <p>Parsing fails closed: an entry carrying a condition Facet cannot
 * evaluate (any {@code *.N} key outside the allowlist above, e.g.
 * {@code name.N}), a present-but-unparseable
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
            if (biomeId == null || biomeId.isBlank()) {
                return false;
            }
            String biome = stripNamespace(normalizeBiome(biomeId));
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

        public boolean matches(String biomeId, int y, boolean entityIsBaby, Integer profession) {
            return !neverMatches && matchesBiome(biomeId) && matchesHeight(y)
                    && matchesBaby(entityIsBaby) && matchesProfession(profession);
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
     * Canonicalizes a biome identifier: lowercase (root locale) with
     * whitespace, {@code _}, and {@code -} removed, so the legacy pack
     * spelling {@code ExtremeHills} and the registry id
     * {@code minecraft:extreme_hills} compare equal once the namespace is
     * stripped (see {@link #stripNamespace}).
     */
    public static String normalizeBiome(String biome) {
        if (biome == null) {
            return "";
        }
        StringBuilder out = new StringBuilder(biome.length());
        for (int i = 0; i < biome.length(); i++) {
            char c = biome.charAt(i);
            if (!isAsciiWhitespace(c) && c != '_' && c != '-') {
                out.append(Character.toLowerCase(c));
            }
        }
        return out.toString();
    }

    /** Drops a {@code namespace:} prefix from a normalized biome id. */
    private static String stripNamespace(String normalized) {
        int colon = normalized.indexOf(':');
        return colon >= 0 ? normalized.substring(colon + 1) : normalized;
    }

    /**
     * The {@code *.N} keys Facet can evaluate. Any other {@code *.N} key on
     * an entry (an unknown condition, a misspelling, a
     * future condition) makes that entry never match instead of being
     * silently dropped and broadening the rule.
     */
    private static final Set<String> SUPPORTED_PREFIXES = Set.of(
            "skins", "textures", "weights", "biomes", "heights", "minHeight", "maxHeight", "baby",
            "professions");

    /**
     * The canonical spelling of a supported prefix written in any case
     * ({@code SKINS.1}, {@code MinHeight.1}), or {@code null} when the
     * prefix is not a supported key at all. The values beside these keys
     * already fold case (baby, profession and biome names), so an
     * uppercase prefix is the same key, not an unsupported condition.
     */
    private static String canonicalPrefix(String prefix) {
        for (String supported : SUPPORTED_PREFIXES) {
            if (supported.equalsIgnoreCase(prefix)) {
                return supported;
            }
        }
        return null;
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
            int headDot = key.indexOf('.');
            String head = headDot < 0 ? key : key.substring(0, headDot);
            if (canonicalPrefix(head) != null
                    && (headDot < 0 || key.indexOf('.', headDot + 1) < 0)) {
                String suffix = headDot < 0 ? "" : key.substring(headDot + 1);
                if (parseNonNegativeInt(suffix) == null && !isOverflowIndex(suffix)) {
                    Integer named = leadingIndex(suffix);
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
            Integer n = parseNonNegativeInt(key.substring(dot + 1));
            String prefix = key.substring(0, dot);
            if (n == null && isOverflowIndex(key.substring(dot + 1))) {
                // Not a skipped key: the entry exists, it just cannot be numbered. Dropping it
                // let a sole entry widen to uniform selection everywhere.
                overflowIndices.add(asciiTrim(key.substring(dot + 1)));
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
                n = parseNonNegativeInt(key.substring(firstDot + 1, secondDot));
                if (n == null && isOverflowIndex(key.substring(firstDot + 1, secondDot))) {
                    overflowIndices.add(asciiTrim(key.substring(firstDot + 1, secondDot)));
                    continue;
                }
                if (n == null) {
                    continue;
                }
                prefix = key;
            }
            // Any *.N key creates its entry, not only skins.N/textures.N:
            // a condition-only entry (biomes.N, name.N, ...) dropped here
            // would broaden a sole entry to uniform selection.
            indices.add(n);
            String canonical = canonicalPrefix(prefix);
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
                    String previousPrefix = previous.substring(0, previous.lastIndexOf('.'));
                    String previousIndex = previous.substring(previous.lastIndexOf('.') + 1);
                    String keyIndex = key.substring(key.lastIndexOf('.') + 1);
                    boolean sameIndexText = previousIndex.equals(keyIndex);
                    if (sameIndexText && canonical.equals(prefix)
                            && !canonical.equals(previousPrefix)) {
                        keysForEntry.put(canonical, key);
                    } else if (!(sameIndexText && canonical.equals(previousPrefix)
                            && !canonical.equals(prefix))) {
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
                String lower = token.toLowerCase(Locale.ROOT);
                if (lower.equals("*") || lower.equals("all") || lower.equals("any")) {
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
                String babyValue = babyText == null ? "" : asciiTrim(babyText).toLowerCase(Locale.ROOT);
                if (babyValue.equals("true")) {
                    baby = Boolean.TRUE;
                } else if (babyValue.equals("false")) {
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

            parsed.add(new Entry(n, allSkins, allSkins ? List.of() : skins, weights,
                    biomes, excludedBiomes, heights, baby, professions, neverMatches));
            for (String reason : reasons) {
                diagnostics.add("entry " + suffix + " never matches: " + reason);
            }
        }
        if (!overflowIndices.isEmpty() || !unnumberedGarbledKeys.isEmpty()) {
            // One never-matching entry stands for every entry whose index overflows an int and
            // every garbled supported key with no number to name an entry, after the numbered
            // ones; it matches nothing but keeps the pack from reading as uniform.
            parsed.add(new Entry(Integer.MAX_VALUE, false, List.of(), List.of(), Set.of(), Set.of(),
                    List.of(), null, Set.of(), true));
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
    private static boolean isOverflowIndex(String text) {
        String t = asciiTrim(text);
        if (t.isEmpty()) {
            return false;
        }
        for (int i = 0; i < t.length(); i++) {
            if (t.charAt(i) < '0' || t.charAt(i) > '9') {
                return false;
            }
        }
        return parseSignedInt(t) == null;
    }

    /**
     * The entry a garbled index suffix names by its leading number
     * ({@code 1a}, {@code -1}, {@code +1a} all name entry 1), or
     * {@code null} when it carries no number that fits an int
     * ({@code abc}, the empty suffix of {@code skins.}, a digit run past
     * {@link Integer#MAX_VALUE}).
     */
    private static Integer leadingIndex(String suffix) {
        String t = asciiTrim(suffix);
        int i = t.startsWith("-") || t.startsWith("+") ? 1 : 0;
        int start = i;
        while (i < t.length() && t.charAt(i) >= '0' && t.charAt(i) <= '9') {
            i++;
        }
        if (i == start) {
            return null;
        }
        String digits = t.substring(start, i).replaceFirst("^0+(?!$)", "");
        return digits.length() > 10 ? null : parseNonNegativeInt(digits);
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
        Integer min = minText == null ? Integer.valueOf(Integer.MIN_VALUE) : parseHeightInt(minText);
        Integer max = maxText == null ? Integer.valueOf(Integer.MAX_VALUE) : parseHeightInt(maxText);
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
                Integer start = parsePositiveInt(token.substring(0, dash));
                Integer end = parsePositiveInt(token.substring(dash + 1));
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
            Integer start = parsePositiveInt(token.substring(0, dash));
            Integer end = parsePositiveInt(token.substring(dash + 1));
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
        Integer single = parsePositiveInt(token);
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
            String t = asciiTrim(token);
            // Plain digits only: parseInt would also accept a leading
            // '+' (+5) and signed zero (-0), landing them as the plain
            // form, mirroring heights.N= values.
            if (t.isEmpty() || !t.chars().allMatch(c -> c >= '0' && c <= '9')) {
                return null;
            }
            try {
                int w = Integer.parseInt(t);
                if (w < 0) {
                    // A negative weight used to clamp to 0, so "-5 -1" became [0, 0] and the
                    // entry matched while picking nothing it was told to, and "-5 1" made the
                    // first skin unpickable with no word. Like an unparseable token it refuses
                    // the entry (an explicit 0 stays valid: that skin is never picked).
                    return null;
                }
                out.add(w);
            } catch (NumberFormatException ignored) {
                return null;
            }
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
            String norm = stripNamespace(normalizeBiome(name));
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
            HeightRange range = parseHeightRange(asciiTrim(token));
            if (range == null) {
                return null;
            }
            out.add(range);
        }
        return out;
    }

    private static HeightRange parseHeightRange(String token) {
        // A parenthesised end is one number, sign included: (-3)-64, (-3)-(-1).
        int dash;
        if (token.startsWith("(")) {
            int close = token.indexOf(')');
            if (close < 0) {
                return null;
            }
            if (close == token.length() - 1) {
                Integer single = parseHeightEnd(token);
                return single == null ? null : new HeightRange(single, single);
            }
            if (token.charAt(close + 1) != '-') {
                return null;
            }
            dash = close + 1;
        } else {
            // Find the separator after index 0 so "-10-20" keeps its sign.
            dash = token.indexOf('-', 1);
            if (dash < 0) {
                Integer single = parseHeightEnd(token);
                return single == null ? null : new HeightRange(single, single);
            }
        }
        Integer min = parseHeightEnd(token.substring(0, dash));
        Integer max = parseHeightEnd(token.substring(dash + 1));
        return min == null || max == null ? null
                : new HeightRange(Math.min(min, max), Math.max(min, max));
    }

    private static Integer parseHeightEnd(String text) {
        String t = asciiTrim(text);
        boolean parenthesised = t.startsWith("(") && t.endsWith(")") && t.length() > 2;
        if (parenthesised) {
            t = t.substring(1, t.length() - 1);
        }
        Integer value = parseHeightInt(t);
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
        String t = asciiTrim(token).toLowerCase(Locale.ROOT);
        Integer id = parseNonNegativeInt(t);
        if (id != null) {
            return id <= 5 ? id : null;
        }
        return switch (t) {
            case "farmer" -> 0;
            case "librarian" -> 1;
            case "priest" -> 2;
            case "blacksmith" -> 3;
            case "butcher" -> 4;
            case "nitwit" -> 5;
            default -> null;
        };
    }

    /**
     * One {@code skins.N} token/range end, {@code professions.N} id or
     * {@code .N} entry index: plain digits only. {@code parseInt} would
     * also accept a leading {@code +} ({@code skins.1=+5},
     * {@code professions.1=+1}, {@code skins.+1=5}) and signed zero
     * ({@code professions.1=-0}), landing them as the plain form,
     * mirroring {@code weights.N=} / {@code heights.N=} values in this
     * file; garbled tokens and indices already refuse the entry.
     */
    private static Integer parsePlainDigits(String s) {
        String t = asciiTrim(s);
        if (t.isEmpty() || !t.chars().allMatch(c -> c >= '0' && c <= '9')) {
            return null;
        }
        return parseSignedInt(t);
    }

    private static Integer parseNonNegativeInt(String s) {
        return parsePlainDigits(s);
    }

    private static Integer parsePositiveInt(String s) {
        Integer v = parsePlainDigits(s);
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
    private static Integer parseHeightInt(String s) {
        String t = asciiTrim(s);
        String digits = t.startsWith("-") ? t.substring(1) : t;
        if (digits.isEmpty() || !digits.chars().allMatch(c -> c >= '0' && c <= '9')
                || (t.startsWith("-") && digits.chars().allMatch(c -> c == '0'))) {
            return null;
        }
        return parseSignedInt(t);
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

    private static String asciiTrim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static Integer parseSignedInt(String s) {
        try {
            return Integer.parseInt(asciiTrim(s));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
