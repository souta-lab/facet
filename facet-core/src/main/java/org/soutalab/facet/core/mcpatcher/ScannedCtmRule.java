package org.soutalab.facet.core.mcpatcher;

import java.util.List;
import java.util.Objects;

/**
 * A {@link CtmRule} plus the consumer-side data the grammar record does
 * not carry: the expanded tile refs (names, not just indices), the
 * {@code repeat} pattern size, and the match target inferred from the
 * file name when the rule itself names none.
 *
 * <p>Match precedence follows the grammar: tile-based entries are
 * checked before block-based ones, and within each the highest
 * {@code weight=} wins, alphabetical file order on a tie (the scanner
 * emits rules in that order; {@link CtmResolver} applies the weight).</p>
 */
public final class ScannedCtmRule {
    private static final ParsedBlockEntry[] EMPTY_ENTRIES = new ParsedBlockEntry[0];
    private static final ParsedProperty[] NO_PROPERTIES = new ParsedProperty[0];

    private final CtmRule rule;
    private final List<TileRef> tiles;
    private final int repeatWidth;
    private final int repeatHeight;
    private final List<String> inferredMatchBlocks;
    private final String propertiesPath;
    private final List<Integer> metadata;
    private final boolean cutoutOverlay;
    private final boolean verticalFirst;
    // Parsed once at construction: blockPropertiesMatch then walks flat arrays
    // and never builds maps, sets or per-call property-name substrings.
    private final ParsedBlockEntry[] explicitMatchBlocks;
    private final ParsedBlockEntry[] connectBlockEntries;
    private final ParsedBlockEntry[] inferredMatchBlockEntries;
    private final int[] metadataValues;

    public ScannedCtmRule(CtmRule rule, List<TileRef> tiles, int repeatWidth, int repeatHeight,
                          List<String> inferredMatchBlocks, String propertiesPath,
                          List<Integer> metadata, boolean cutoutOverlay, boolean verticalFirst) {
        // The grammar rule and its properties path are the entry itself:
        // effectiveMatchBlocks/matchesTile dereference both, so a null
        // either froze here and died unnamed at first match check.
        // Refuse by name; a null table below stays null, as pinned.
        Objects.requireNonNull(rule, "ScannedCtmRule rule");
        Objects.requireNonNull(propertiesPath, "ScannedCtmRule propertiesPath");
        // Repeat dimensions are pattern extents: the scanner clamps its
        // width/height to at least 1 and ModCtmTexture passes 0 for the
        // joined/pillar forms whose method never reads them, so zero stays
        // legal. A negative extent has no producer and no meaning: the
        // selector's floorMod(pu, w) + w * floorMod(pv, h) would silently
        // compute a wrong or negative slot instead of refusing the entry.
        if (repeatWidth < 0) {
            throw new IllegalArgumentException(
                    "ScannedCtmRule repeatWidth must not be negative: " + repeatWidth);
        }
        if (repeatHeight < 0) {
            throw new IllegalArgumentException(
                    "ScannedCtmRule repeatHeight must not be negative: " + repeatHeight);
        }
        // The pair is one pattern extent or none: the scanner clamps both
        // dimensions to at least 1 and ModCtmTexture passes 0 for both on
        // the joined/pillar forms. Exactly one zero froze a half-pattern
        // no producer builds, and a repeat selector reading it divides by
        // the zero dimension in floorMod instead of refusing the entry.
        if ((repeatWidth == 0) != (repeatHeight == 0)) {
            throw new IllegalArgumentException(
                    "ScannedCtmRule repeat dimensions must both be zero or both positive: "
                            + repeatWidth + "x" + repeatHeight);
        }
        // File frozen snapshots, not the caller's tables: the scanner
        // hands in the mutable lists TileRef.expand/TileRange.expand
        // built, and ModCtmTexture.rule hands in a subList view of the
        // caller's stitched tiles, so retaining either by reference
        // let a producer write (or a holder writing through an
        // accessor) move an installed rule's tiles, inferred match
        // blocks or metadata after the fact. Contents and order are
        // unchanged; a null table stays null.
        List<TileRef> frozenTiles = tiles == null ? null : List.copyOf(tiles);
        List<String> frozenInferred =
                inferredMatchBlocks == null ? null : List.copyOf(inferredMatchBlocks);
        List<Integer> frozenMetadata = metadata == null ? null : List.copyOf(metadata);
        this.rule = rule;
        this.tiles = frozenTiles;
        this.repeatWidth = repeatWidth;
        this.repeatHeight = repeatHeight;
        this.inferredMatchBlocks = frozenInferred;
        this.propertiesPath = propertiesPath;
        this.metadata = frozenMetadata;
        this.cutoutOverlay = cutoutOverlay;
        this.verticalFirst = verticalFirst;
        this.explicitMatchBlocks = rule.matchBlocks() == null ? null
                : parseMatchBlocks(rule.matchBlocks());
        this.connectBlockEntries = parseMatchBlocks(rule.connectBlocks());
        this.inferredMatchBlockEntries =
                parseMatchBlocks(frozenInferred == null ? List.of() : frozenInferred);
        this.metadataValues = toIntArray(frozenMetadata);
    }

    public ScannedCtmRule(CtmRule rule, List<TileRef> tiles, int repeatWidth, int repeatHeight,
                          List<String> inferredMatchBlocks, String propertiesPath) {
        this(rule, tiles, repeatWidth, repeatHeight, inferredMatchBlocks, propertiesPath, List.of(), false, false);
    }

    public CtmRule rule() {
        return rule;
    }

    public List<TileRef> tiles() {
        return tiles;
    }

    public int repeatWidth() {
        return repeatWidth;
    }

    public int repeatHeight() {
        return repeatHeight;
    }

    public List<String> inferredMatchBlocks() {
        return inferredMatchBlocks;
    }

    public String propertiesPath() {
        return propertiesPath;
    }

    public List<Integer> metadata() {
        return metadata;
    }

    public boolean cutoutOverlay() {
        return cutoutOverlay;
    }

    public boolean verticalFirst() {
        return verticalFirst;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ScannedCtmRule that)) {
            return false;
        }
        return repeatWidth == that.repeatWidth
                && repeatHeight == that.repeatHeight
                && cutoutOverlay == that.cutoutOverlay
                && verticalFirst == that.verticalFirst
                && Objects.equals(rule, that.rule)
                && Objects.equals(tiles, that.tiles)
                && Objects.equals(inferredMatchBlocks, that.inferredMatchBlocks)
                && Objects.equals(propertiesPath, that.propertiesPath)
                && Objects.equals(metadata, that.metadata);
    }

    @Override
    public int hashCode() {
        int result = Objects.hashCode(rule);
        result = 31 * result + Objects.hashCode(tiles);
        result = 31 * result + repeatWidth;
        result = 31 * result + repeatHeight;
        result = 31 * result + Objects.hashCode(inferredMatchBlocks);
        result = 31 * result + Objects.hashCode(propertiesPath);
        result = 31 * result + Objects.hashCode(metadata);
        result = 31 * result + Boolean.hashCode(cutoutOverlay);
        result = 31 * result + Boolean.hashCode(verticalFirst);
        return result;
    }

    @Override
    public String toString() {
        return "ScannedCtmRule[rule=" + rule
                + ", tiles=" + tiles
                + ", repeatWidth=" + repeatWidth
                + ", repeatHeight=" + repeatHeight
                + ", inferredMatchBlocks=" + inferredMatchBlocks
                + ", propertiesPath=" + propertiesPath
                + ", metadata=" + metadata
                + ", cutoutOverlay=" + cutoutOverlay
                + ", verticalFirst=" + verticalFirst + "]";
    }

    public ScannedCtmRule withTiles(List<TileRef> replacement) {
        return new ScannedCtmRule(rule, replacement, repeatWidth, repeatHeight,
                inferredMatchBlocks, propertiesPath, metadata, cutoutOverlay, verticalFirst);
    }

    /**
     * Whether the rule's {@code metadata=} table permits this block metadata.
     * Empty or null metadata permits every value; the primitive table avoids
     * boxing the state's metadata on every candidate rule.
     */
    public boolean metadataMatches(int metadataValue) {
        if (metadata == null || metadata.isEmpty()) {
            return true;
        }
        for (int allowed : metadataValues) {
            if (allowed == metadataValue) {
                return true;
            }
        }
        return false;
    }

    /** Block names this rule can match: explicit first, inferred only when the rule names none. */
    public List<String> effectiveMatchBlocks() {
        if (!rule.matchBlocks().isEmpty()) {
            return rule.matchBlocks();
        }
        // A null inferred table stays null through its accessor, as
        // pinned, but it names no blocks: returning it raw here made
        // every match check below (matchesTile's isEmpty, the
        // matchesBlock/blockPropertiesMatch iterations) die unnamed
        // on an entry the constructor accepts. Read it as empty.
        return inferredMatchBlocks == null ? List.of() : inferredMatchBlocks;
    }

    public boolean matchesTile(String tileName) {
        if (tileName == null) {
            return false;
        }
        List<String> entries = rule.matchTiles();
        if (entries.isEmpty() && effectiveMatchBlocks().isEmpty()
                && propertiesPath.length() >= ".properties".length()
                && propertiesPath.regionMatches(true,
                        propertiesPath.length() - ".properties".length(), ".properties", 0,
                        ".properties".length())) {
            entries = List.of(propertiesPath.substring(propertiesPath.lastIndexOf('/') + 1,
                    propertiesPath.length() - ".properties".length()));
        }
        // The sprite and each entry canonicalise to a virtual prefix
        // plus the ASCII-folded name (see namespacedEquals), so the
        // comparison runs in place: the old check materialised the
        // sprite's lower-cased/prefixed copy and, per entry, the
        // .png-stripped substring, its canonical copy, the namespace
        // and path substrings, any textures/-stripped substring and
        // both namespace+path concatenations on every match check.
        String spritePrefix = canonicalPrefix(tileName, tileName.length());
        int spriteLength = spritePrefix.length() + tileName.length();
        for (String entry : entries) {
            int entryEnd = entry.length() >= 4
                    && entry.regionMatches(true, entry.length() - 4, ".png", 0, 4)
                    ? entry.length() - 4 : entry.length();
            if (tileEntryMatches(entry, entryEnd, tileName, spritePrefix, spriteLength)) {
                return true;
            }
        }
        return false;
    }

    public boolean matchesBlock(String blockName) {
        if (blockName == null) {
            return false;
        }
        for (ParsedBlockEntry entry : matchingEntries()) {
            if (namespacedEquals(entry.entry, entry.nameEnd, blockName)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the {@code matchBlocks} property restrictions for this block
     * hold: an entry may carry state properties
     * ({@code minecraft:wool:color=white,red:half=bottom}), and at least
     * one entry naming the block must have every property satisfied (a
     * plain entry always satisfies). True when no entry names the block
     * with properties, so tile-matched rules are unaffected. The lookup
     * gives a property's value by name, or null when the state has none.
     */
    public boolean blockPropertiesMatch(String blockName,
                                        java.util.function.Function<String, String> propertyValue) {
        if (blockName == null) {
            return true;
        }
        boolean restricted = false;
        for (ParsedBlockEntry entry : matchingEntries()) {
            if (!namespacedEquals(entry.entry, entry.nameEnd, blockName)) {
                continue;
            }
            if (entry.plain) {
                return true;
            }
            restricted = true;
            if (entry.malformed) {
                // An unreadable property: this entry matches no state, instead of
                // reading as the plain block name and widening the rule.
                continue;
            }
            boolean all = true;
            for (ParsedProperty property : entry.properties) {
                String value = propertyValue.apply(property.name);
                if (value == null || !contains(property.values, value)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return true;
            }
        }
        return !restricted;
    }

    /**
     * Whether the neighbour block is named by {@code connectBlocks}:
     * the same entry grammar as {@code matchBlocks} (namespaced name
     * plus optional state-property restrictions, a malformed entry
     * matching nothing), tested against the neighbour instead of the
     * face's own block.
     */
    public boolean connectBlockMatches(String blockName,
                                       java.util.function.Function<String, String> propertyValue) {
        if (blockName == null) {
            return false;
        }
        for (ParsedBlockEntry entry : connectBlockEntries) {
            if (entry.malformed || !namespacedEquals(entry.entry, entry.nameEnd, blockName)) {
                continue;
            }
            boolean all = true;
            for (ParsedProperty property : entry.properties) {
                String value = propertyValue.apply(property.name);
                if (value == null || !contains(property.values, value)) {
                    all = false;
                    break;
                }
            }
            if (all) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the neighbour face's sprite is named by
     * {@code connectTiles}, canonicalised exactly as a
     * {@code matchTiles} entry is (bare name, namespace, optional
     * {@code textures/}/{@code blocks/} segment and {@code .png}).
     */
    public boolean connectTileMatches(String tileName) {
        if (tileName == null) {
            return false;
        }
        String spritePrefix = canonicalPrefix(tileName, tileName.length());
        int spriteLength = spritePrefix.length() + tileName.length();
        for (String entry : rule.connectTiles()) {
            int entryEnd = entry.length() >= 4
                    && entry.regionMatches(true, entry.length() - 4, ".png", 0, 4)
                    ? entry.length() - 4 : entry.length();
            if (tileEntryMatches(entry, entryEnd, tileName, spritePrefix, spriteLength)) {
                return true;
            }
        }
        return false;
    }

    private ParsedBlockEntry[] matchingEntries() {
        if (!rule.matchBlocks().isEmpty()) {
            return explicitMatchBlocks;
        }
        return inferredMatchBlockEntries;
    }

    private static boolean contains(String[] values, String wanted) {
        for (String value : values) {
            if (value.equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    private static int[] toIntArray(List<Integer> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        int[] out = new int[values.size()];
        int count = 0;
        for (Integer value : values) {
            if (value != null) {
                out[count++] = value;
            }
        }
        if (count == 0) {
            return new int[0];
        }
        return count == out.length ? out : java.util.Arrays.copyOf(out, count);
    }

    private static ParsedBlockEntry[] parseMatchBlocks(List<String> entries) {
        if (entries == null || entries.isEmpty()) {
            return EMPTY_ENTRIES;
        }
        ParsedBlockEntry[] parsed = new ParsedBlockEntry[entries.size()];
        for (int i = 0; i < parsed.length; i++) {
            parsed[i] = parseMatchBlockEntry(entries.get(i));
        }
        return parsed;
    }

    private static ParsedBlockEntry parseMatchBlockEntry(String entry) {
        int nameEnd = blockEntryNameEnd(entry);
        var properties = blockEntryProperties(entry);
        if (properties == null) {
            return new ParsedBlockEntry(entry, nameEnd, false, true, NO_PROPERTIES);
        }
        if (properties.isEmpty()) {
            return new ParsedBlockEntry(entry, nameEnd, true, false, NO_PROPERTIES);
        }
        ParsedProperty[] parsed = new ParsedProperty[properties.size()];
        int index = 0;
        for (var property : properties.entrySet()) {
            parsed[index++] = new ParsedProperty(property.getKey(),
                    property.getValue().toArray(new String[0]));
        }
        return new ParsedBlockEntry(entry, nameEnd, false, false, parsed);
    }

    private static final class ParsedBlockEntry {
        final String entry;
        final int nameEnd;
        final boolean plain;
        final boolean malformed;
        final ParsedProperty[] properties;

        ParsedBlockEntry(String entry, int nameEnd, boolean plain, boolean malformed,
                         ParsedProperty[] properties) {
            this.entry = entry;
            this.nameEnd = nameEnd;
            this.plain = plain;
            this.malformed = malformed;
            this.properties = properties;
        }
    }

    private static final class ParsedProperty {
        final String name;
        final String[] values;

        ParsedProperty(String name, String[] values) {
            this.name = name;
            this.values = values;
        }
    }

    /** The block name of a {@code matchBlocks} entry, without its property restrictions. */
    static String blockEntryName(String entry) {
        return entry.substring(0, blockEntryNameEnd(entry));
    }

    /** End index of the block name of a {@code matchBlocks} entry, scanned in place. */
    private static int blockEntryNameEnd(String entry) {
        // Segment bounds are scanned in place instead of split(":", -1)
        // allocating the segment array plus a string per segment on every
        // match check. A trailing empty segment ("minecraft:wool:") still
        // counts as the second segment, so it reaches the property check
        // instead of vanishing and reading as the plain block name.
        int first = entry.indexOf(':');
        if (first < 0) {
            return entry.length();
        }
        int second = entry.indexOf(':', first + 1);
        int segEnd = second < 0 ? entry.length() : second;
        int eq = entry.indexOf('=', first + 1);
        if (segEnd > first + 1 && (eq < 0 || eq >= segEnd)) {
            return segEnd;
        }
        return first;
    }

    /**
     * The property restrictions of a {@code matchBlocks} entry: property to allowed values, or
     * null when one of them cannot be read (no {@code =}, or an empty value in the list). A property
     * written more than once keeps only the values every spelling allows.
     */
    static java.util.Map<String, java.util.Set<String>> blockEntryProperties(String entry) {
        // Segment and value bounds are scanned in place instead of
        // split(":", -1) allocating the segment array plus a string per
        // segment, then a substring copy and split(",", -1) per property,
        // on every match check. Only the retained property names and
        // values are materialised, exactly as before.
        int first = entry.indexOf(':');
        if (first < 0) {
            return new java.util.LinkedHashMap<>();
        }
        int second = entry.indexOf(':', first + 1);
        int segEnd = second < 0 ? entry.length() : second;
        int eq = entry.indexOf('=', first + 1);
        // A namespaced name (second segment present, non-empty, no '=')
        // starts its properties after the second colon; with no second
        // colon there are none. Otherwise properties start after the
        // first colon. A trailing colon still yields a final empty
        // segment below, which is unreadable rather than vanishing.
        int start;
        if (segEnd > first + 1 && (eq < 0 || eq >= segEnd)) {
            if (second < 0) {
                return new java.util.LinkedHashMap<>();
            }
            start = second + 1;
        } else {
            start = first + 1;
        }
        var properties = new java.util.LinkedHashMap<String, java.util.Set<String>>();
        while (true) {
            int colon = entry.indexOf(':', start);
            int end = colon < 0 ? entry.length() : colon;
            int eqAt = entry.indexOf('=', start);
            if (eqAt <= start || eqAt >= end) {
                return null;
            }
            var values = new java.util.LinkedHashSet<String>();
            // A trailing empty value ("color=white,") is kept as a final
            // empty segment, and an empty value anywhere in the list is
            // unreadable like "color=" alone, instead of being skipped so
            // the rest lands as genuine.
            int valueStart = eqAt + 1;
            while (true) {
                int comma = entry.indexOf(',', valueStart);
                int valueEnd = comma < 0 || comma >= end ? end : comma;
                if (valueEnd == valueStart) {
                    return null;
                }
                values.add(entry.substring(valueStart, valueEnd));
                if (valueEnd == end) {
                    break;
                }
                valueStart = comma + 1;
            }
            properties.merge(entry.substring(start, eqAt), java.util.Set.copyOf(values), (a, c) -> {
                var both = new java.util.LinkedHashSet<>(a);
                both.retainAll(c);
                return java.util.Set.copyOf(both);
            });
            if (colon < 0) {
                break;
            }
            start = colon + 1;
        }
        return properties;
    }

    /**
     * Whether the entry name {@code entry[0, entryEnd)} and {@code candidate}
     * canonicalise to the same namespaced name, compared in place:
     * the old check materialised the entry-name substring, its lower-cased
     * copy and any {@code minecraft:} prefix (plus the candidate's copy) on
     * every match check just to compare them. The canonical form is a
     * virtual prefix ({@code minecraft} before a leading colon,
     * {@code minecraft:} before a bare name, none for a namespaced name)
     * followed by the ASCII-folded name, so Kelvin-sign/long-s/dotless-i
     * spellings still differ exactly as the materialised form did.
     */
    private static boolean namespacedEquals(String entry, int entryEnd, String candidate) {
        String entryPrefix = canonicalPrefix(entry, entryEnd);
        String candidatePrefix = canonicalPrefix(candidate, candidate.length());
        int entryLength = entryPrefix.length() + entryEnd;
        if (entryLength != candidatePrefix.length() + candidate.length()) {
            return false;
        }
        for (int i = 0; i < entryLength; i++) {
            if (canonicalChar(entry, entryPrefix, i)
                    != canonicalChar(candidate, candidatePrefix, i)) {
                return false;
            }
        }
        return true;
    }

    private static String canonicalPrefix(String name, int end) {
        if (end > 0 && name.charAt(0) == ':') {
            return "minecraft";
        }
        for (int i = 0; i < end; i++) {
            if (name.charAt(i) == ':') {
                return "";
            }
        }
        return "minecraft:";
    }

    private static char canonicalChar(String name, String prefix, int index) {
        if (index < prefix.length()) {
            return prefix.charAt(index);
        }
        char c = name.charAt(index - prefix.length());
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    /**
     * Whether a {@code matchTiles} entry names the sprite: the entry's
     * canonical namespace plus its path (a leading {@code textures/}
     * stripped, as the materialised form stripped it), with or without
     * the {@code blocks/} segment the old check also tried, compared
     * in place against the sprite's canonical form. Registry and
     * sprite names are lower-case and every sibling grammar
     * canonicalises, so a mixed-case entry names the same tile; the
     * fold is ASCII-only, so Kelvin-sign/long-s/dotless-i spellings
     * stay differing names, and an empty namespace ({@code :stone})
     * defaults to {@code minecraft} like a bare name.
     */
    private static boolean tileEntryMatches(String entry, int entryEnd,
                                            String tileName, String spritePrefix, int spriteLength) {
        String entryPrefix = canonicalPrefix(entry, entryEnd);
        int entryLength = entryPrefix.length() + entryEnd;
        // The canonical form always carries a colon: the virtual prefix
        // supplies it for bare and empty-namespace names, and a
        // namespaced entry keeps its own.
        int namespaceLength = 0;
        while (canonicalChar(entry, entryPrefix, namespaceLength) != ':') {
            namespaceLength++;
        }
        namespaceLength++;
        int pathStart = namespaceLength;
        if (entryLength - pathStart >= "textures/".length()
                && canonicalRegionEquals(entry, entryPrefix, pathStart, "textures/")) {
            pathStart += "textures/".length();
        }
        int pathLength = entryLength - pathStart;
        return tileCandidateEquals(entry, entryPrefix, namespaceLength, pathStart, pathLength,
                        false, tileName, spritePrefix, spriteLength)
                || tileCandidateEquals(entry, entryPrefix, namespaceLength, pathStart, pathLength,
                        true, tileName, spritePrefix, spriteLength);
    }

    private static boolean canonicalRegionEquals(String name, String prefix, int start, String expected) {
        for (int i = 0; i < expected.length(); i++) {
            if (canonicalChar(name, prefix, start + i) != expected.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** Namespace + (optional {@code blocks/}) + path against the sprite, all virtual. */
    private static boolean tileCandidateEquals(String entry, String entryPrefix, int namespaceLength,
                                               int pathStart, int pathLength, boolean insertBlocks,
                                               String tileName, String spritePrefix, int spriteLength) {
        int blocksLength = insertBlocks ? "blocks/".length() : 0;
        if (namespaceLength + blocksLength + pathLength != spriteLength) {
            return false;
        }
        for (int i = 0; i < spriteLength; i++) {
            char c;
            if (i < namespaceLength) {
                c = canonicalChar(entry, entryPrefix, i);
            } else if (i < namespaceLength + blocksLength) {
                c = "blocks/".charAt(i - namespaceLength);
            } else {
                c = canonicalChar(entry, entryPrefix,
                        pathStart + i - namespaceLength - blocksLength);
            }
            if (c != canonicalChar(tileName, spritePrefix, i)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Name comparison tolerant of the grammar's spellings: an entry
     * matches when it equals the candidate, or when both reduce to the
     * same bare name after stripping a {@code namespace:} prefix and a
     * {@code :property=value...} suffix.
     */
    static boolean containsName(List<String> entries, String candidate) {
        String wanted = bareName(candidate);
        for (String e : entries) {
            if (e.equals(candidate) || bareName(e).equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    static String bareName(String s) {
        String t = s;
        int colon = t.indexOf(':');
        if (colon >= 0) {
            // namespace:name[:props] — drop the namespace, then any props suffix.
            t = t.substring(colon + 1);
            int props = t.indexOf(':');
            if (props >= 0) {
                t = t.substring(0, props);
            }
        }
        return t;
    }
}
