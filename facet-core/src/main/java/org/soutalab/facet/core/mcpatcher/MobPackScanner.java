package org.soutalab.facet.core.mcpatcher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pack scanner for MCPatcher / OptiFine Random Entities
 * ({@code assets/<ns>/optifine/random/entity/...},
 * {@code assets/<ns>/optifine/mob/...} and
 * {@code assets/<ns>/mcpatcher/mob/...}).
 *
 * <p>The {@code assets}, root and kind folders are recognised
 * case-insensitively (a Windows-authored pack may ship
 * {@code ASSETS/<ns>/OPTIFINE/RANDOM/ENTITY/...} or
 * {@code MCPATCHER/MOB/...}); the canonical lowercase folders win when
 * both spellings ship, and lookup reports the pack's actual spelling.
 * The namespace and the entity path below the kind folder stay exact.</p>
 *
 * <p>Kept independent of {@link McPatcherPackScanner} and
 * {@link McPatcherPackIndex}. Maps entity texture paths of the form
 * {@code assets/<ns>/textures/entity/<rest>.png} to their variants and
 * {@link MobRuleList} under, in precedence order,
 * {@code optifine/random/entity/<rest>} (the current OptiFine root,
 * parallel to {@code textures/}), {@code optifine/mob/<rest>} and
 * {@code mcpatcher/mob/<rest>}.</p>
 */
public final class MobPackScanner {

    private static final String ASSETS_PREFIX = "assets/";
    private static final String TEXTURES_ENTITY_SEGMENT = "/textures/entity/";
    /** Variant root prefixes under {@code assets/<ns>/}, highest precedence first. */
    private static final List<String> ROOT_PREFIXES = List.of(
            "optifine/random/entity", "optifine/mob", "mcpatcher/mob");

    private MobPackScanner() {
    }

    /** Resolved pack assets (variants and optional rule list) for one entity texture. */
    public record MobAsset(
            String baseTexturePath,
            List<String> variants,
            MobRuleList rules,
            String propertiesPath) {

        public MobAsset {
            // The lookup hands out a frozen variant list, but the record
            // is public and the asset is cached per texture: retaining
            // the caller's list would let producer or accessor mutation
            // move a cached asset's variants after construction.
            variants = List.copyOf(variants);
        }
    }

    /** A fail-closed Random Entities entry (path of its rule file plus the reason), for WARN logging. */
    public record WarningEntry(String path, String warning) {

        public WarningEntry {
            // The scan only builds this from a rule file it found and a
            // MobRuleList diagnostic naming why that entry failed closed.
            // A directly built entry froze a null or blank path or
            // warning unchecked instead, so the one-warning-per-entry
            // WARN line named no file, or no reason, and the pack author
            // could not find the broken rule. Refuse where the entry
            // freezes, by name.
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException(
                        "mob warning path must not be null or blank");
            }
            if (warning == null || warning.isBlank()) {
                throw new IllegalArgumentException(
                        "mob warning warning must not be null or blank");
            }
        }
    }

    /** Scan outcome: indexed mob pack data, any unreadable/malformed properties paths, and fail-closed entry warnings. */
    public record Result(Index index, List<String> skipped, List<WarningEntry> warnings) {

        public Result {
            // The scan builds both tables frozen, in scan order for the
            // caller's one-warning-per-entry log lines; freeze here too
            // so no construction path retains a caller's live table.
            skipped = List.copyOf(skipped);
            warnings = List.copyOf(warnings);
        }
    }

    /** Immutable index of mob variants and rule files discovered in a resource pack. */
    public static final class Index {
        public static final Index EMPTY = new Index(Set.of(), Map.of());

        private final Set<String> mobPaths;
        private final Map<String, MobRuleList> ruleLists;
        /** Canonical lowercase-folder/extension path to the pack's actual spelling. */
        private final Map<String, String> mobPathByCanonical;
        /** Canonical lowercase-folder/extension path to the pack's actual spelling. */
        private final Map<String, String> rulePathByCanonical;

        Index(Set<String> mobPaths, Map<String, MobRuleList> ruleLists) {
            this.mobPaths = Collections.unmodifiableSet(new HashSet<>(mobPaths));
            this.ruleLists = Collections.unmodifiableMap(new HashMap<>(ruleLists));
            this.mobPathByCanonical = Collections.unmodifiableMap(
                    canonicalSpellings(mobPaths));
            this.rulePathByCanonical = Collections.unmodifiableMap(
                    canonicalSpellings(ruleLists.keySet()));
        }

        /**
         * Canonical path to actual spelling, the most canonical spelling
         * winning when both ship (exact lowercase folders outrank an exact
         * lowercase extension); two non-canonical spellings resolve in
         * path order, so the choice is deterministic.
         */
        private static Map<String, String> canonicalSpellings(Set<String> paths) {
            List<String> sorted = new ArrayList<>(paths);
            sorted.sort(Comparator.naturalOrder());
            Map<String, String> byCanonical = new HashMap<>();
            for (String path : sorted) {
                String canonical = canonicalMobPath(path);
                String kept = byCanonical.get(canonical);
                if (kept == null || spellingRank(path) > spellingRank(kept)) {
                    byCanonical.put(canonical, path);
                }
            }
            return byCanonical;
        }

        public boolean isEmpty() {
            return mobPaths.isEmpty() && ruleLists.isEmpty();
        }

        /**
         * Looks up Random Entities variants and rules for
         * {@code assets/<ns>/textures/entity/<rest>.png}. Returns {@code null}
         * when the pack defines neither variant PNGs nor a matching rule list.
         *
         * <p>Variants and rules resolve independently, each from the highest
         * root that provides it: a pack split across roots (rules under
         * {@code optifine/random/entity}, numbered PNGs under
         * {@code mcpatcher/mob}, or the reverse) keeps both halves instead of
         * silently losing the lower root's. Variant lists are not merged
         * across roots, and whole-root precedence is unchanged when one root
         * provides both.</p>
         */
        public MobAsset lookup(String entityTexturePath) {
            if (isEmpty() || !RandomEntityVariants.endsWithPng(entityTexturePath)) {
                return null;
            }
            List<String> variants = null;
            String variantRootProps = null;
            MobRuleList rules = null;
            String rulesProps = null;
            for (String rootPrefix : ROOT_PREFIXES) {
                String variantPng = toVariantPath(entityTexturePath, rootPrefix);
                if (variantPng == null) {
                    return null;
                }
                boolean variantsFoundHere = false;
                if (variants == null) {
                    // Variant sheets may sit under uppercase root/kind
                    // folders; enumeration constructs the lowercase path,
                    // so existence resolves through the canonical map and
                    // each slot is then reported in the pack's spelling.
                    List<String> slots = RandomEntityVariants.enumerate(
                            entityTexturePath, variantPng,
                            candidate -> mobPathByCanonical.containsKey(
                                    canonicalMobPath(candidate)));
                    List<String> enumerated = new ArrayList<>(slots.size());
                    for (String slot : slots) {
                        enumerated.add(mobPathByCanonical.getOrDefault(
                                canonicalMobPath(slot), slot));
                    }
                    boolean hasVariantOverride = enumerated.size() > 1
                            || (!enumerated.isEmpty() && !enumerated.get(0).equals(entityTexturePath));
                    if (hasVariantOverride) {
                        variants = enumerated;
                        variantsFoundHere = true;
                    }
                }
                if (rules == null) {
                    String directProps = variantPng.substring(0, variantPng.length() - 4) + ".properties";
                    // Rule files are indexed under their actual spelling, which
                    // may carry an uppercase or mixed-case extension; resolve
                    // through the canonical path so any spelling is found and
                    // the asset reports the path the pack actually ships.
                    String resolvedCanonical = RandomEntityVariants.resolvePropertiesPath(
                            directProps, rulePathByCanonical::containsKey);
                    String resolvedProps = resolvedCanonical != null
                            ? rulePathByCanonical.get(canonicalMobPath(resolvedCanonical))
                            : null;
                    MobRuleList rootRules = resolvedProps != null
                            ? ruleLists.get(resolvedProps)
                            : MobRuleList.EMPTY;
                    if (!rootRules.isEmpty()) {
                        rules = rootRules;
                        rulesProps = resolvedProps;
                    } else if (variantsFoundHere) {
                        // Keep the variant root's (empty) properties path when
                        // no root provides rules, as whole-root lookup did.
                        variantRootProps = resolvedProps;
                    }
                }
                if (variants != null && rules != null) {
                    break;
                }
            }
            if (variants == null && rules == null) {
                return null;
            }
            return new MobAsset(
                    entityTexturePath,
                    variants != null ? variants : List.of(entityTexturePath),
                    rules != null ? rules : MobRuleList.EMPTY,
                    rulesProps != null ? rulesProps : variantRootProps);
        }
    }

    /**
     * Rewrites {@code assets/<ns>/textures/entity/<rest>} to
     * {@code assets/<ns>/<root>/mob/<rest>}, or returns {@code null} if
     * {@code entityTexturePath} does not match the entity texture layout.
     */
    public static String toMobPath(String entityTexturePath, String root) {
        return root == null ? null : toVariantPath(entityTexturePath, root + "/mob");
    }

    /**
     * Rewrites {@code assets/<ns>/textures/entity/<rest>} to
     * {@code assets/<ns>/<rootPrefix>/<rest>}, or returns {@code null} if
     * {@code entityTexturePath} does not match the entity texture layout.
     */
    private static String toVariantPath(String entityTexturePath, String rootPrefix) {
        if (entityTexturePath == null || rootPrefix == null || !entityTexturePath.startsWith(ASSETS_PREFIX)) {
            return null;
        }
        int segIdx = entityTexturePath.indexOf(TEXTURES_ENTITY_SEGMENT, ASSETS_PREFIX.length());
        if (segIdx <= ASSETS_PREFIX.length()) {
            return null;
        }
        String namespace = entityTexturePath.substring(ASSETS_PREFIX.length(), segIdx);
        if (namespace.indexOf('/') >= 0) {
            return null;
        }
        String rest = entityTexturePath.substring(segIdx + TEXTURES_ENTITY_SEGMENT.length());
        if (rest.isEmpty()) {
            return null;
        }
        return ASSETS_PREFIX + namespace + "/" + rootPrefix + "/" + rest;
    }

    /** Scans {@code source} for all mob variants and {@code .properties} under {@code optifine/random/entity}, {@code optifine/mob} and {@code mcpatcher/mob}. */
    public static Result scan(PackResourceSource source) throws IOException {
        if (source == null) {
            return new Result(Index.EMPTY, List.of(), List.of());
        }
        Set<String> mobPaths = new HashSet<>();
        List<String> propPaths = new ArrayList<>();
        for (String path : source.paths()) {
            if (!isMobAssetPath(path)) {
                continue;
            }
            if (RandomEntityVariants.endsWithPng(path)) {
                mobPaths.add(path);
            } else if (RandomEntityVariants.endsWithProperties(path)) {
                propPaths.add(path);
            }
        }
        propPaths.sort(Comparator.naturalOrder());
        // One rule file per stem: when a pack ships both spellings of the
        // root/kind folders or the extension, the most canonical one wins
        // and the twin is not parsed as a second rule file.
        Map<String, String> chosenByCanonical = new HashMap<>();
        for (String path : propPaths) {
            String canonical = canonicalMobPath(path);
            String chosen = chosenByCanonical.get(canonical);
            if (chosen == null || spellingRank(path) > spellingRank(chosen)) {
                chosenByCanonical.put(canonical, path);
            }
        }
        propPaths.removeIf(path -> !path.equals(
                chosenByCanonical.get(canonicalMobPath(path))));

        Map<String, MobRuleList> ruleLists = new HashMap<>();
        List<String> skipped = new ArrayList<>();
        List<WarningEntry> warnings = new ArrayList<>();
        for (String path : propPaths) {
            try {
                byte[] bytes = source.read(path);
                if (bytes == null) {
                    skipped.add(path);
                    continue;
                }
                McPatcherProperties props = McPatcherProperties.parse(new InputStreamReader(
                        new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
                MobRuleList rules = MobRuleList.parse(props);
                ruleLists.put(path, rules);
                for (String diagnostic : rules.diagnostics()) {
                    warnings.add(new WarningEntry(path, diagnostic));
                }
            } catch (IOException | RuntimeException e) {
                skipped.add(path);
            }
        }
        Index index = (mobPaths.isEmpty() && ruleLists.isEmpty())
                ? Index.EMPTY
                : new Index(mobPaths, ruleLists);
        return new Result(index, List.copyOf(skipped), List.copyOf(warnings));
    }

    private static boolean isMobAssetPath(String path) {
        if (path == null) {
            return false;
        }
        // This gate runs for every path in the pack at scan time, so
        // the first five segment boundaries are scanned in place
        // instead of split("/") building a segment array and one
        // string per segment per path. The ruling is the split's:
        // segment i is the run between the i-th and (i+1)-th '/',
        // and the segment count drops trailing empty segments, so
        // at least five segments means a non-'/' character after
        // the fourth '/' (an empty fifth segment still counts when
        // a sixth follows), and at least six likewise after the
        // fifth '/'.
        int s0 = -1, s1 = -1, s2 = -1, s3 = -1, s4 = -1;
        for (int i = 0; i < path.length() && s4 < 0; i++) {
            if (path.charAt(i) != '/') {
                continue;
            }
            if (s0 < 0) {
                s0 = i;
            } else if (s1 < 0) {
                s1 = i;
            } else if (s2 < 0) {
                s2 = i;
            } else if (s3 < 0) {
                s3 = i;
            } else {
                s4 = i;
            }
        }
        if (s3 < 0 || !hasNonSlashAfter(path, s3)
                || !segmentEqualsAsciiIgnoreCase(path, 0, s0, "assets")
                || s1 == s0 + 1) {
            return false;
        }
        // The assets, root and kind folders are recognised
        // case-insensitively: a Windows-authored pack may ship
        // ASSETS/<ns>/OPTIFINE/RANDOM/ENTITY/... or MCPATCHER/MOB/...
        // in a zip or on a case-sensitive filesystem, and the
        // exact-lowercase match left every variant and rule under it
        // silently dead (SkyPackScanner already accepts ASSETS/).
        // The namespace and the entity path below the kind folder
        // stay exact, as does the constructed vanilla texture path.
        boolean mobRoot = (segmentEqualsAsciiIgnoreCase(path, s1 + 1, s2, "mcpatcher")
                || segmentEqualsAsciiIgnoreCase(path, s1 + 1, s2, "optifine"))
                && segmentEqualsAsciiIgnoreCase(path, s2 + 1, s3, "mob");
        boolean randomRoot = segmentEqualsAsciiIgnoreCase(path, s1 + 1, s2, "optifine")
                && segmentEqualsAsciiIgnoreCase(path, s2 + 1, s3, "random")
                && s4 >= 0 && hasNonSlashAfter(path, s4)
                && segmentEqualsAsciiIgnoreCase(path, s3 + 1, s4, "entity");
        return mobRoot || randomRoot;
    }

    /** Whether any character after {@code slash} is not '/', i.e. a further segment survives the split's trailing-empty drop. */
    private static boolean hasNonSlashAfter(String path, int slash) {
        for (int i = slash + 1; i < path.length(); i++) {
            if (path.charAt(i) != '/') {
                return true;
            }
        }
        return false;
    }

    // Folder segments are fixed ASCII words recognised in any ASCII
    // case (Windows-authored packs). equalsIgnoreCase also folds
    // Unicode case, so a long-s or dotless-i spelling landed as the
    // known folder instead of staying dead like any other mistyped
    // segment. Match ASCII-only over the segment
    // {@code path[start..end)} without materialising it; the
    // .png/.properties extension folds in RandomEntityVariants are a
    // separate seat.
    private static boolean segmentEqualsAsciiIgnoreCase(String path, int start, int end, String word) {
        if (end - start != word.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (asciiLower(path.charAt(start + i)) != asciiLower(word.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code path} with its assets/root/kind folders and extension in the
     * canonical lowercase spelling, so two spellings of one sheet or rule
     * file dedupe and resolve across cases; the indexed path itself keeps
     * the pack's actual spelling. Non-mob paths only get their
     * {@code .properties} extension canonicalised, as before.
     *
     * <p>The mob gate and the canonicalisation share one scan of the
     * first five segment boundaries: this used to run
     * {@link #isMobAssetPath} (its own boundary scan and segment
     * matches), rescan the boundaries, then rebuild the path by
     * concatenation plus an extension rebuild, so the normal
     * already-canonical spelling paid two scans and a rebuild only to
     * produce the identical string. Every canonical spelling is the
     * same length as the span it replaces, so an already-canonical
     * path returns itself and a changed path is one copy with the
     * changed spans overwritten; the namespace and the tail below the
     * kind (or entity) folder, empty segments and trailing slashes
     * included, are untouched exactly as the rebuild ruled.
     * Package-private so the contract test can pin the rulings.
     */
    static String canonicalMobPath(String path) {
        if (path == null) {
            return null;
        }
        int s0 = -1, s1 = -1, s2 = -1, s3 = -1, s4 = -1;
        for (int i = 0; i < path.length() && s4 < 0; i++) {
            if (path.charAt(i) != '/') {
                continue;
            }
            if (s0 < 0) {
                s0 = i;
            } else if (s1 < 0) {
                s1 = i;
            } else if (s2 < 0) {
                s2 = i;
            } else if (s3 < 0) {
                s3 = i;
            } else {
                s4 = i;
            }
        }
        if (s3 < 0 || !hasNonSlashAfter(path, s3)
                || !segmentEqualsAsciiIgnoreCase(path, 0, s0, "assets")
                || s1 == s0 + 1) {
            return RandomEntityVariants.canonicalPropertiesPath(path);
        }
        boolean optifine = segmentEqualsAsciiIgnoreCase(path, s1 + 1, s2, "optifine");
        boolean mob = (optifine
                || segmentEqualsAsciiIgnoreCase(path, s1 + 1, s2, "mcpatcher"))
                && segmentEqualsAsciiIgnoreCase(path, s2 + 1, s3, "mob");
        boolean random = optifine
                && segmentEqualsAsciiIgnoreCase(path, s2 + 1, s3, "random")
                && s4 >= 0 && hasNonSlashAfter(path, s4)
                && segmentEqualsAsciiIgnoreCase(path, s3 + 1, s4, "entity");
        if (!mob && !random) {
            return RandomEntityVariants.canonicalPropertiesPath(path);
        }
        String root = optifine ? "optifine" : "mcpatcher";
        boolean assetsExact = path.startsWith("assets/");
        boolean rootExact = path.regionMatches(s1 + 1, root, 0, root.length());
        boolean kindExact = random
                ? path.regionMatches(s2 + 1, "random", 0, "random".length())
                        && path.regionMatches(s3 + 1, "entity", 0, "entity".length())
                : path.regionMatches(s2 + 1, "mob", 0, "mob".length());
        boolean pngFix = RandomEntityVariants.endsWithPng(path) && !path.endsWith(".png");
        boolean propertiesFix = !RandomEntityVariants.endsWithPng(path)
                && RandomEntityVariants.endsWithProperties(path)
                && !path.endsWith(".properties");
        if (assetsExact && rootExact && kindExact && !pngFix && !propertiesFix) {
            return path;
        }
        char[] chars = path.toCharArray();
        if (!assetsExact) {
            "assets".getChars(0, "assets".length(), chars, 0);
        }
        if (!rootExact) {
            root.getChars(0, root.length(), chars, s1 + 1);
        }
        if (!kindExact) {
            if (random) {
                "random".getChars(0, "random".length(), chars, s2 + 1);
                "entity".getChars(0, "entity".length(), chars, s3 + 1);
            } else {
                "mob".getChars(0, "mob".length(), chars, s2 + 1);
            }
        }
        if (pngFix) {
            ".png".getChars(0, ".png".length(), chars, path.length() - ".png".length());
        }
        if (propertiesFix) {
            ".properties".getChars(0, ".properties".length(), chars,
                    path.length() - ".properties".length());
        }
        return new String(chars);
    }

    /**
     * How canonical a spelling is, for both-ship precedence: exact
     * lowercase folders outrank an exact lowercase extension, so
     * {@code optifine/mob/zombie.PROPERTIES} beats
     * {@code OPTIFINE/MOB/zombie.properties} and the fully lowercase
     * spelling beats both.
     */
    private static int spellingRank(String path) {
        int rank = (path.endsWith(".png") || path.endsWith(".properties")) ? 1 : 0;
        if (!isMobAssetPath(path)) {
            return rank;
        }
        // The gate above has already proved the root and kind segments
        // (and the entity segment under random) are ASCII case-variants
        // of the known folder words, so "segment equals its lowercase"
        // is exactly "segment is the lowercase word". Scan the first
        // five segment boundaries in place instead of split("/")
        // building a segment array and a string per segment, plus up
        // to three lowercase copies, on every both-spellings comparison
        // at scan time.
        int s0 = -1, s1 = -1, s2 = -1, s3 = -1, s4 = -1;
        for (int i = 0; i < path.length() && s4 < 0; i++) {
            if (path.charAt(i) != '/') {
                continue;
            }
            if (s0 < 0) {
                s0 = i;
            } else if (s1 < 0) {
                s1 = i;
            } else if (s2 < 0) {
                s2 = i;
            } else if (s3 < 0) {
                s3 = i;
            } else {
                s4 = i;
            }
        }
        if (segmentEquals(path, 0, s0, "assets")) {
            rank += 2;
        }
        if (segmentEquals(path, s1 + 1, s2, "optifine")
                || segmentEquals(path, s1 + 1, s2, "mcpatcher")) {
            rank += 2;
        }
        if (segmentEquals(path, s2 + 1, s3, "mob")
                || segmentEquals(path, s2 + 1, s3, "random")) {
            rank += 2;
        }
        if (segmentEqualsAsciiIgnoreCase(path, s2 + 1, s3, "random")
                && s4 >= 0 && segmentEquals(path, s3 + 1, s4, "entity")) {
            rank += 2;
        }
        return rank;
    }

    /** Whether the segment {@code path[start..end)} is exactly {@code word}, without materialising it. */
    private static boolean segmentEquals(String path, int start, int end, String word) {
        return end - start == word.length()
                && path.regionMatches(start, word, 0, word.length());
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }
}
