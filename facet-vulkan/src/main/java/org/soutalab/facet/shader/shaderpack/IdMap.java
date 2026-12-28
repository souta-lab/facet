package org.soutalab.facet.shader.shaderpack;

import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntFunction;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntMaps;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import org.soutalab.facet.shader.ShaderLogger;
import org.soutalab.facet.shader.shaderpack.materialmap.BlockEntry;
import org.soutalab.facet.shader.shaderpack.materialmap.BlockRenderType;
import org.soutalab.facet.shader.shaderpack.materialmap.EntityFlatteningMap;
import org.soutalab.facet.shader.shaderpack.materialmap.ItemFlatteningMap;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.shaderpack.materialmap.TagEntry;
import org.soutalab.facet.shader.shaderpack.materialmap.VanillaBlockTags;
import org.soutalab.facet.shader.shaderpack.option.ShaderPackOptions;
import org.soutalab.facet.shader.shaderpack.preprocessor.PropertiesPreprocessor;
import java.util.Collection;
import java.util.Locale;
import java.util.function.Supplier;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.regex.Pattern;

/**
 * Parses OptiFine-style item/entity/block ID maps with modern shader-pack fallback.
 */
public class IdMap {
    private static volatile Supplier<Collection<NamespacedId>> extraLeavesSupplier = Collections::emptyList;

    public static void setExtraLeavesSupplier(Supplier<Collection<NamespacedId>> supplier) {
        extraLeavesSupplier = supplier == null ? Collections::emptyList : supplier;
    }

    /** The modded blocks the {@code minecraft:leaves} widening covers (empty until injected). */
    public static Collection<NamespacedId> extraLeaves() {
        return extraLeavesSupplier.get();
    }

    private final Object2IntMap<NamespacedId> itemIdMap;
    private final Int2ObjectMap<List<BlockEntry>> itemNbtEntries;

    private final Object2IntMap<NamespacedId> entityIdMap;
    private final Int2ObjectMap<List<BlockEntry>> entityNbtEntries;

    private Int2ObjectMap<List<BlockEntry>> blockPropertiesMap;
    private Int2ObjectMap<List<TagEntry>> blockTagMap;
    private Map<NamespacedId, BlockRenderType> blockRenderTypeMap;

    private final boolean hasLegacySection;

    // Whether each id properties file was present at load, retained for the
    // unmapped-id sentinel split (#2775): Iris-form packs distinguish
    // "file present, id unmapped" (65535) from "no file" (0), era packs
    // read -1 either way. Presence used to be discarded with the
    // loadProperties Optional, so the two cases were indistinguishable
    // after construction. A present but unreadable or malformed file
    // still counts as present; only absence in every case spelling is
    // "not present".
    private final boolean hasBlockPropertiesFile;
    private final boolean hasItemPropertiesFile;
    private final boolean hasEntityPropertiesFile;

    private static final Pattern LEGACY_DIRECTIVE_PATTERN = Pattern.compile(
            "(?m)^\\s*#\\s*(?:if|elif|ifdef|ifndef)\\b[^\\n]*\\bMC_VERSION\\b[^\\n]*\\b1(?:0[89]|1[0-2])\\d{2}\\b");

    record ParsedIdMap(Object2IntMap<NamespacedId> simpleMap, Int2ObjectMap<List<BlockEntry>> nbtEntries) {}

    /** A map with no entries at all: nothing resolves, nothing is overridden. */
    public static final IdMap EMPTY = new IdMap();

    private IdMap() {
        this.itemIdMap = Object2IntMaps.emptyMap();
        this.itemNbtEntries = Int2ObjectMaps.emptyMap();
        this.entityIdMap = Object2IntMaps.emptyMap();
        this.entityNbtEntries = Int2ObjectMaps.emptyMap();
        this.blockPropertiesMap = Int2ObjectMaps.emptyMap();
        this.blockTagMap = Int2ObjectMaps.emptyMap();
        this.blockRenderTypeMap = Collections.emptyMap();
        this.hasLegacySection = false;
        this.hasBlockPropertiesFile = false;
        this.hasItemPropertiesFile = false;
        this.hasEntityPropertiesFile = false;
    }

    IdMap(Path shaderPath, ShaderPackOptions shaderPackOptions, Iterable<StringPair> environmentDefines) {
        this(shaderPath, detectLegacySection(shaderPath), shaderPackOptions, environmentDefines);
    }

    /**
     * Detects whether a pack's block.properties has a dedicated legacy section.
     */
    static boolean detectLegacySection(Path shaderPath) {
        return hasLegacySection(readProperties(shaderPath, "block.properties"));
    }

    /**
     * Builds the map with a legacy-section verdict the caller already computed.
     *
     * <p>Detecting the section reads and scans block.properties, which {@link ShaderPack} does once on the client
     * thread before handing the map over to a worker; passing the result in keeps the file from being read and
     * scanned twice.
     */
    IdMap(Path shaderPath, boolean hasLegacySection, ShaderPackOptions shaderPackOptions, Iterable<StringPair> environmentDefines) {
        this.hasLegacySection = hasLegacySection;

        Iterable<StringPair> resolvedDefines = environmentDefines;
        if (!this.hasLegacySection) {
            resolvedDefines = McVersionDefines.withMcVersion(environmentDefines, 260101);
        }

        blockTagMap = new Int2ObjectLinkedOpenHashMap<>();
        PropertiesFile blockFile = loadPropertiesFile(shaderPath, "block.properties", shaderPackOptions, resolvedDefines);
        hasBlockPropertiesFile = blockFile.present();
        blockFile.properties().ifPresent(blockProperties -> {
            blockPropertiesMap = parseBlockMap(blockProperties, "block.", "block.properties", blockTagMap);
            blockRenderTypeMap = parseRenderTypeMap(blockProperties, "layer.", "block.properties");
        });

        PropertiesFile itemFile = loadPropertiesFile(shaderPath, "item.properties", shaderPackOptions, resolvedDefines);
        hasItemPropertiesFile = itemFile.present();
        ParsedIdMap parsedItems = itemFile.properties()
                .map(properties -> parseIdMap(properties, "item.", "item.properties"))
                .orElse(new ParsedIdMap(Object2IntMaps.emptyMap(), new Int2ObjectOpenHashMap<>()));
        itemIdMap = augmentItemIdMap(parsedItems.simpleMap());
        itemNbtEntries = freezeEntries(parsedItems.nbtEntries());

        PropertiesFile entityFile = loadPropertiesFile(shaderPath, "entity.properties", shaderPackOptions, resolvedDefines);
        hasEntityPropertiesFile = entityFile.present();
        ParsedIdMap parsedEntities = entityFile.properties()
                .map(properties -> parseIdMap(properties, "entity.", "entity.properties"))
                .orElse(new ParsedIdMap(Object2IntMaps.emptyMap(), new Int2ObjectOpenHashMap<>()));
        entityIdMap = augmentEntityIdMap(parsedEntities.simpleMap(), parsedEntities.nbtEntries());
        entityNbtEntries = freezeEntries(parsedEntities.nbtEntries());

        if (blockPropertiesMap == null) {
            blockPropertiesMap = new Int2ObjectLinkedOpenHashMap<>();
            LegacyIdMap.addLegacyValues(blockPropertiesMap);
            blockPropertiesMap = Int2ObjectMaps.unmodifiable(blockPropertiesMap);
        }
        // parseBlockMap fills the tag map as a side table; freeze it once
        // parsing is done, like the block map it returns already frozen.
        blockTagMap = Int2ObjectMaps.unmodifiable(blockTagMap);

        if (blockRenderTypeMap == null) {
            blockRenderTypeMap = Collections.emptyMap();
        }

        String diagnostic = unmappedSentinelDiagnostic(
                hasBlockPropertiesFile, hasItemPropertiesFile, hasEntityPropertiesFile);
        if (diagnostic != null) {
            ShaderLogger.LOGGER.warn(diagnostic);
        }
    }

    /**
     * The staged-state diagnostic for the unmapped-id sentinel (#2775), or
     * {@code null} when the pack ships none of the id files. The pack-form
     * signal that would switch unmapped ids to the Iris sentinels
     * (65535 file-present / 0 no file) is not pinned against real packs
     * yet, so every present file is ambiguous form: the era sentinel -1
     * stands, and that is stated once per pack load instead of silently
     * dropping the Iris reading. Package-private for the contract test.
     */
    static String unmappedSentinelDiagnostic(boolean blockPresent, boolean itemPresent, boolean entityPresent) {
        if (!blockPresent && !itemPresent && !entityPresent) {
            return null;
        }
        StringBuilder present = new StringBuilder();
        if (blockPresent) {
            present.append("block.properties");
        }
        if (itemPresent) {
            if (present.length() > 0) {
                present.append(", ");
            }
            present.append("item.properties");
        }
        if (entityPresent) {
            if (present.length() > 0) {
                present.append(", ");
            }
            present.append("entity.properties");
        }
        return "Unmapped-id sentinel: " + present + " present, but the pack form is not pinned, "
                + "so unmapped block/item/entity ids keep reading -1 "
                + "(Iris 65535/0 not emitted yet, #2775)";
    }

    /** Whether the pack shipped a {@code block.properties} (any case spelling), readable or not. */
    public boolean hasBlockPropertiesFile() {
        return hasBlockPropertiesFile;
    }

    /** Whether the pack shipped an {@code item.properties} (any case spelling), readable or not. */
    public boolean hasItemPropertiesFile() {
        return hasItemPropertiesFile;
    }

    /** Whether the pack shipped an {@code entity.properties} (any case spelling), readable or not. */
    public boolean hasEntityPropertiesFile() {
        return hasEntityPropertiesFile;
    }

    /**
     * The id an unmapped block reads as. Still the era sentinel -1 for
     * every pack: switching Iris-form packs to 65535/0 is gated on
     * pinning the pack-form signal against named real packs (#2775), and
     * no render seat changes value until then.
     */
    public int unmappedBlockId() {
        return -1;
    }

    /** The id an unmapped item reads as; see {@link #unmappedBlockId()}. */
    public int unmappedItemId() {
        return -1;
    }

    /** The id an unmapped entity reads as; see {@link #unmappedBlockId()}. */
    public int unmappedEntityId() {
        return -1;
    }

    static boolean hasLegacySection(String rawBlockProperties) {
        // The pattern cannot match without the literal MC_VERSION, so a
        // block.properties that never mentions it (the common modern pack)
        // skips the multiline regex scan of the whole file; when the literal
        // is present the pattern still rules exactly as before.
        return rawBlockProperties != null
                && rawBlockProperties.contains("MC_VERSION")
                && LEGACY_DIRECTIVE_PATTERN.matcher(rawBlockProperties).find();
    }

    public boolean hasLegacySection() {
        return hasLegacySection;
    }

    /**
     * Collapses a line continuation that runs into a blank run: to a single
     * newline when the run reaches the next {@code key=} line (the
     * continuation ends there), otherwise to one space so the branch text
     * after the blank run stays in the same value. Package-private for the
     * contract test. The two passes run in the same order the two regex
     * {@code replaceAll} calls ran before (before-key first, then the
     * rest), so a blank continuation formed by the first pass is still
     * collapsed by the second exactly as before.
     */
    static String collapseBlankContinuations(String processed) {
        if (!hasBlankContinuation(processed)) {
            return processed;
        }
        return collapseBlankContinuationRuns(
                collapseBlankContinuationRuns(processed, true, '\n'), false, ' ');
    }

    /**
     * One collapse pass scanned in place: a backslash directly before a
     * line feed, followed by one or more blank lines (only non-line-feed
     * whitespace, then a line feed), is replaced by {@code replacement}.
     * When {@code beforeKeyOnly} is set, only a run reaching a
     * {@code key=} line (indent, then word/dot/dash characters, then
     * optional whitespace and {@code =}) collapses; the key line itself
     * is not consumed. A candidate that does not collapse is left in
     * place and scanning resumes after its backslash line feed, matching
     * the regex engine advancing to the next candidate.
     */
    private static String collapseBlankContinuationRuns(
            String text, boolean beforeKeyOnly, char replacement) {
        StringBuilder out = null;
        int copied = 0;
        int from = 0;
        while (true) {
            int at = text.indexOf("\\\n", from);
            if (at < 0) {
                break;
            }
            int end = blankRunEnd(text, at + 2);
            if (end < 0 || (beforeKeyOnly && !isKeyLineAt(text, end))) {
                from = at + 2;
                continue;
            }
            if (out == null) {
                out = new StringBuilder(text.length());
            }
            out.append(text, copied, at).append(replacement);
            copied = end;
            from = end;
        }
        if (out == null) {
            return text;
        }
        return out.append(text, copied, text.length()).toString();
    }

    /** End of the blank-line run starting at {@code start}, or -1 if there is none. */
    private static int blankRunEnd(String text, int start) {
        int i = start;
        boolean any = false;
        while (i < text.length()) {
            int j = i;
            while (j < text.length() && isBlankWhitespace(text.charAt(j))) {
                j++;
            }
            if (j >= text.length() || text.charAt(j) != '\n') {
                break;
            }
            any = true;
            i = j + 1;
        }
        return any ? i : -1;
    }

    /** Whether a {@code key=} line starts at {@code start}, indent included. */
    private static boolean isKeyLineAt(String text, int start) {
        int i = start;
        while (i < text.length() && isBlankWhitespace(text.charAt(i))) {
            i++;
        }
        int keyStart = i;
        while (i < text.length() && isKeyChar(text.charAt(i))) {
            i++;
        }
        if (i == keyStart) {
            return false;
        }
        while (i < text.length() && isBlankWhitespace(text.charAt(i))) {
            i++;
        }
        return i < text.length() && text.charAt(i) == '=';
    }

    /** The old patterns' {@code [^\S\n]}: whitespace other than a line feed. */
    private static boolean isBlankWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\u000B' || c == '\f' || c == '\r';
    }

    /** The old pattern's {@code [\w.-]}: ASCII word characters, dot and dash. */
    private static boolean isKeyChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                || (c >= '0' && c <= '9') || c == '_' || c == '.' || c == '-';
    }

    /**
     * Whether either blank-continuation pass can match at all: both
     * start with a backslash directly before a line feed, followed by a
     * blank line (only non-line-feed whitespace, then a line feed). That
     * is an exact necessary condition, so a properties text with no blank
     * continuation — including one whose continuations run straight into
     * text — skips both whole-text scans unchanged.
     */
    private static boolean hasBlankContinuation(String processed) {
        int from = 0;
        while (true) {
            int at = processed.indexOf("\\\n", from);
            if (at < 0) {
                return false;
            }
            int i = at + 2;
            while (i < processed.length()) {
                char c = processed.charAt(i);
                if (c == '\n') {
                    return true;
                }
                if (!isBlankWhitespace(c)) {
                    break;
                }
                i++;
            }
            from = at + 2;
        }
    }

    /** One id properties file: whether it was present, and its parsed entries when readable. */
    private record PropertiesFile(boolean present, Optional<Properties> properties) {}

    static Optional<Properties> loadProperties(
            Path shaderPath,
            String name,
            ShaderPackOptions shaderPackOptions,
            Iterable<StringPair> environmentDefines
    ) {
        return loadPropertiesFile(shaderPath, name, shaderPackOptions, environmentDefines).properties();
    }

    private static PropertiesFile loadPropertiesFile(
            Path shaderPath,
            String name,
            ShaderPackOptions shaderPackOptions,
            Iterable<StringPair> environmentDefines
    ) {
        PropertiesContents read = readPropertiesFile(shaderPath, name);
        String fileContents = read.contents();
        if (fileContents == null) {
            return new PropertiesFile(read.present(), Optional.empty());
        }

        // A line continuation that runs straight into a conditional block leaves the selected branch on a
        // line of its own: Derivative writes "block.10001 = fern \" followed by #if MC_VERSION < 12003, and
        // after preprocessing the backslash continues onto a blank line, so Properties drops the branch
        // (short_grass for modern versions). Collapsing the blank run keeps the branch in the same value.
        // When the run reaches the next "key=" line, the continuation has to end there instead, otherwise
        // the following rule is appended to the current value and its own key disappears.
        String processed = collapseBlankContinuations(
                PropertiesPreprocessor.preprocessSource(fileContents, shaderPackOptions, environmentDefines));
        StringReader propertiesReader = new StringReader(processed);

        Properties properties = new OrderBackedProperties();
        try {
            properties.load(propertiesReader);
        } catch (IOException e) {
            ShaderLogger.LOGGER.error("Error loading " + name + " at " + shaderPath, e);
            return new PropertiesFile(true, Optional.empty());
        } catch (IllegalArgumentException e) {
            // A malformed escape (Properties.load throws IllegalArgumentException for one) must
            // not abort the pack load: keep the entries read before the bad line.
            ShaderLogger.LOGGER.error("Malformed escape in " + name + " at " + shaderPath
                    + ", using the entries before it", e);
        }

        return new PropertiesFile(true, Optional.of(properties));
    }

    /**
     * The fallback case spellings of a fixed {@code <stem>.properties}
     * name in precedence order after the exact name: uppercase
     * extension, uppercase stem, both uppercase. A name without the
     * extension has no fallback. Built only once the exact name has
     * missed, so the usual exact hit cuts no stem copy, upper-cases
     * nothing, and builds no spelling list it never reads.
     */
    // Package-private pure seat so the contract test judges the
    // fallback order without a pack.
    static List<String> propertiesFallbackSpellings(String name) {
        if (!name.endsWith(".properties")) {
            return List.of();
        }
        String stem = name.substring(0, name.length() - ".properties".length());
        String upperStem = stem.toUpperCase(Locale.ROOT);
        return List.of(stem + ".PROPERTIES", upperStem + ".properties",
                upperStem + ".PROPERTIES");
    }

    /** Raw id-file contents, with presence kept apart from readability. */
    private record PropertiesContents(boolean present, String contents) {}

    private static String readProperties(Path shaderPath, String name) {
        return readPropertiesFile(shaderPath, name).contents();
    }

    private static PropertiesContents readPropertiesFile(Path shaderPath, String name) {
        try {
            // Windows-authored packs ship BLOCK.properties or
            // block.PROPERTIES; inside a zip or on a case-sensitive file
            // system the exact lowercase name misses and the id map is
            // silently dead. Fall back through the other case spellings,
            // an exact stem outranking an exact extension (so
            // block.PROPERTIES beats BLOCK.properties), so the
            // canonical lowercase spelling wins when several ship. Only
            // absence falls through - a present but unreadable file
            // still errors below.
            NoSuchFileException missing = null;
            String candidate = name;
            List<String> fallbacks = null;
            int fallbackIndex = 0;
            while (true) {
                try {
                    byte[] bytes = Files.readAllBytes(shaderPath.resolve(candidate));
                    // An editor that saves UTF-8 with a signature puts EF BB BF
                    // first; read as ISO_8859_1 those are three stray characters
                    // glued to the first key, so BOM+block.100 set a dead key
                    // and BOM+#ifdef was no longer a directive. Strip it like
                    // ShaderPack.readProperties does for the sibling files.
                    int skip = bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                            && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF ? 3 : 0;
                    return new PropertiesContents(true, new String(bytes, skip, bytes.length - skip,
                            StandardCharsets.ISO_8859_1));
                } catch (NoSuchFileException e) {
                    missing = e;
                    if (fallbacks == null) {
                        fallbacks = propertiesFallbackSpellings(name);
                    }
                    if (fallbackIndex >= fallbacks.size()) {
                        break;
                    }
                    candidate = fallbacks.get(fallbackIndex++);
                }
            }
            throw missing;
        } catch (NoSuchFileException e) {
            ShaderLogger.LOGGER.debug("An " + name + " file was not found in the current shaderpack");
            return new PropertiesContents(false, null);
        } catch (IOException e) {
            // Present but unreadable: presence is still retained (#2775),
            // the entries fall back exactly as before.
            ShaderLogger.LOGGER.error("An IOException occurred reading " + name + " from the current shaderpack", e);
            return new PropertiesContents(true, null);
        }
    }

    private static Object2IntMap<NamespacedId> augmentItemIdMap(
            Object2IntMap<NamespacedId> idMap
    ) {
        Object2IntMap<NamespacedId> augmented = new Object2IntOpenHashMap<>(idMap);
        augmented.defaultReturnValue(-1);

        for (Object2IntMap.Entry<NamespacedId> entry : idMap.object2IntEntrySet()) {
            NamespacedId id = entry.getKey();
            if (!"minecraft".equals(id.getNamespace())) {
                continue;
            }

            String legacyName = ItemFlatteningMap.toLegacy(id.getName());
            if (legacyName != null) {
                augmented.putIfAbsent(new NamespacedId(legacyName), entry.getIntValue());
            }
        }

        return Object2IntMaps.unmodifiable(augmented);
    }

    private static Object2IntMap<NamespacedId> augmentEntityIdMap(
            Object2IntMap<NamespacedId> idMap,
            Int2ObjectMap<List<BlockEntry>> nbtEntries
    ) {
        Object2IntMap<NamespacedId> augmented = new Object2IntOpenHashMap<>(idMap);
        augmented.defaultReturnValue(-1);

        for (Object2IntMap.Entry<NamespacedId> entry : idMap.object2IntEntrySet()) {
            NamespacedId id = entry.getKey();
            if (!"minecraft".equals(id.getNamespace())) {
                continue;
            }

            int intId = entry.getIntValue();
            BlockEntry nbtMapping = EntityFlatteningMap.toLegacyWithNbt(id.getName());
            if (nbtMapping != null) {
                nbtEntries.computeIfAbsent(intId, ignored -> new ArrayList<>()).add(nbtMapping);
                continue;
            }

            String legacyName = EntityFlatteningMap.toLegacy(id.getName());
            if (legacyName != null) {
                augmented.putIfAbsent(new NamespacedId(legacyName), intId);
            }
        }

        return Object2IntMaps.unmodifiable(augmented);
    }

    /** The ASCII whitespace set the unquoted {@code \s+} split already uses. */
    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\f' || c == '\r';
    }

    static List<String> parseIdentifierList(String value, String fileName, String key) {
        boolean hasQuote = value.indexOf('"') != -1;
        if (!hasQuote && value.indexOf('[') == -1) {
            // The old reading split on \s+ and dropped the empty parts,
            // which is exactly the maximal non-whitespace runs; scan for
            // those in place instead of compiling the regex and allocating
            // the segment array on every identifier list at pack load.
            List<String> result = new ArrayList<>();
            int start = -1;
            for (int i = 0; i < value.length(); i++) {
                if (isAsciiWhitespace(value.charAt(i))) {
                    if (start >= 0) {
                        result.add(value.substring(start, i));
                        start = -1;
                    }
                } else if (start < 0) {
                    start = i;
                }
            }
            if (start >= 0) {
                result.add(value.substring(start));
            }
            return result;
        }

        // Whitespace separates identifiers, not the inside of an NBT
        // bracket: [nbt.display.Name='My Stick'] and [nbt.a=1, nbt.b=2]
        // are one identifier each. Bracket depth and single-quoted
        // literals inside brackets therefore hold the token together;
        // the bracket text itself is kept verbatim for BlockEntry.
        if (!hasQuote && value.indexOf('\\') == -1) {
            // No double quote to strip and no escape to resolve, so
            // every token is a verbatim run of the value: scan the
            // bracket/single-quote state and cut each token out once
            // instead of appending it character by character into a
            // builder and copying it back out. Values carrying a
            // double quote or a backslash keep the builder reading
            // below whole, warnings included.
            List<String> result = new ArrayList<>();
            boolean inSingleQuotes = false;
            int bracketDepth = 0;
            char previousNonSpace = 0;
            int tokenStart = -1;
            for (int i = 0; i < value.length(); i++) {
                char c = value.charAt(i);
                if (inSingleQuotes) {
                    if (c == '\'') {
                        inSingleQuotes = false;
                    }
                } else if (bracketDepth > 0 && c == '\'' && previousNonSpace == '=') {
                    inSingleQuotes = true;
                } else if (c == '[') {
                    bracketDepth++;
                } else if (c == ']' && bracketDepth > 0) {
                    bracketDepth--;
                } else if (isAsciiWhitespace(c) && bracketDepth == 0) {
                    if (tokenStart >= 0) {
                        result.add(value.substring(tokenStart, i));
                        tokenStart = -1;
                    }
                    continue;
                }
                if (tokenStart < 0) {
                    tokenStart = i;
                }
                if (!isAsciiWhitespace(c)) {
                    previousNonSpace = c;
                }
            }
            if (tokenStart >= 0) {
                result.add(value.substring(tokenStart));
            }
            return result;
        }

        List<String> result = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean inQuotes = false;
        boolean inSingleQuotes = false;
        boolean escaped = false;
        int bracketDepth = 0;
        char previousNonSpace = 0;

        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);

            if (escaped) {
                if (bracketDepth > 0) {
                    current.append('\\');
                }
                current.append(c);
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (inSingleQuotes) {
                current.append(c);
                if (c == '\'') {
                    inSingleQuotes = false;
                }
            } else if (bracketDepth > 0 && c == '\'' && previousNonSpace == '=') {
                current.append(c);
                inSingleQuotes = true;
            } else if (c == '"' && bracketDepth == 0) {
                inQuotes = !inQuotes;
            } else if (c == '[' && !inQuotes) {
                current.append(c);
                bracketDepth++;
            } else if (c == ']' && bracketDepth > 0) {
                current.append(c);
                bracketDepth--;
            } else if (isAsciiWhitespace(c) && !inQuotes && bracketDepth == 0) {
                if (current.length() > 0) {
                    result.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(c);
            }
            if (!isAsciiWhitespace(c)) {
                previousNonSpace = c;
            }
        }

        if (inQuotes) {
            ShaderLogger.LOGGER.warn(fileName + " [" + key + "]: Unclosed quote");
        }

        if (escaped) {
            ShaderLogger.LOGGER.warn(fileName + " [" + key + "]: Trailing backslash");
        }

        if (current.length() > 0) {
            result.add(current.toString());
        }

        return result;
    }

    private static void putId(Object2IntMap<NamespacedId> idMap, NamespacedId id, int intId,
                              String fileName, String key) {
        if (idMap.containsKey(id) && idMap.getInt(id) != intId) {
            ShaderLogger.LOGGER.warn("Duplicate identifier in " + fileName + " [" + key + "]: "
                    + id.getNamespace() + ":" + id.getName() + " is already mapped to id "
                    + idMap.getInt(id) + "; the later mapping to id " + intId + " wins");
        }
        idMap.put(id, intId);
    }

    /**
     * Whether {@code key} carries the known {@code block.}/{@code item.}/
     * {@code entity.}/{@code layer.} prefix in any case: a pack writing
     * {@code BLOCK.100=} means the same mapping as {@code block.100=}, like
     * the alternate id spellings ({@code block.0100}) already accepted for
     * the same id. The id/type after the prefix keeps its own parsing.
     */
    /**
     * One material id from a {@code block.}/{@code item.}/{@code entity.}
     * key, or null when garbled. A signed-zero id ({@code block.-0}) is
     * garbled like the signed-zero CIT/CTM/Mob values: parseInt lands it
     * as id 0, so the negative-id refusal below, which reads the parsed
     * value, never sees it. Plain {@code 0} and the deliberate
     * {@code +100} alternate spelling keep parsing. Digits are ASCII
     * only, like the key prefixes: a Unicode-digit spelling drops as
     * garbled instead of installing as the canonical id.
     */
    private static Integer parseMaterialId(String text) {
        return parseMaterialId(text, 0);
    }

    private static Integer parseMaterialId(String text, int offset) {
        // ASCII digits only: Integer.parseInt alone also accepts Unicode
        // decimal digits (Character.digit: Arabic-Indic, fullwidth,
        // Devanagari), so a Properties-escaped Unicode-digit id
        // installed as the canonical id and a signed Unicode zero
        // slipped past the signed-zero refusal as id 0, instead of
        // dropping as garbled like any other mistyped id. The scan runs
        // in place from the key-prefix offset and accumulates the value
        // as it validates, so every block./item./entity. key at pack
        // load no longer pays a second parseInt pass over the same
        // digits (or its overflow exception). A magnitude past
        // Integer.MIN_VALUE's drops at once: more digits only grow it
        // and a non-digit is garbled either way, so the ruling is the
        // same null the overflow catch returned. The optional ASCII
        // sign and leading zeros parse as before, and a '-' sign over
        // an accumulated zero is still the signed-zero refusal.
        boolean negative = offset < text.length() && text.charAt(offset) == '-';
        int start = offset < text.length()
                && (negative || text.charAt(offset) == '+')
                ? offset + 1 : offset;
        if (start == text.length()) {
            return null;
        }
        if (Integer.compareUnsigned(text.charAt(text.length() - 1) - '0', 9) > 0) {
            return null;
        }
        long value = 0;
        for (int i = start; i < text.length(); i++) {
            int digit = text.charAt(i) - '0';
            if (Integer.compareUnsigned(digit, 9) > 0) {
                return null;
            }
            value = value * 10 + digit;
            if (value > 2147483648L) {
                return null;
            }
        }
        if (negative) {
            if (value == 0) {
                return null;
            }
            return (int) -value;
        }
        if (value > Integer.MAX_VALUE) {
            return null;
        }
        return (int) value;
    }

    private static boolean hasKeyPrefix(String key, String keyPrefix) {
        // ASCII case only: regionMatches(ignoreCase) also folds Unicode
        // case, so a dotless-i spelling (ıtem.5, entıty.7) installed as
        // the known item/entity mapping instead of being dropped like
        // any other mistyped prefix.
        if (key.length() < keyPrefix.length()) {
            return false;
        }
        for (int i = 0; i < keyPrefix.length(); i++) {
            if (asciiLower(key.charAt(i)) != keyPrefix.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    /**
     * The NBT entry tables as handed out: an unmodifiable map of unmodifiable
     * lists, like the id maps beside them. The parse/augment stage mutates
     * the working map (entity flattening appends its NBT rows), so this runs
     * at assignment, after augmenting; the settings built from an IdMap alias
     * these tables, so a live handout would let one caller rewrite another's
     * conditional ids.
     */
    private static Int2ObjectMap<List<BlockEntry>> freezeEntries(
            Int2ObjectMap<List<BlockEntry>> entries) {
        Int2ObjectMap<List<BlockEntry>> frozen = new Int2ObjectOpenHashMap<>();
        for (Int2ObjectMap.Entry<List<BlockEntry>> entry : entries.int2ObjectEntrySet()) {
            frozen.put(entry.getIntKey(), List.copyOf(entry.getValue()));
        }
        return Int2ObjectMaps.unmodifiable(frozen);
    }

    private static ParsedIdMap parseIdMap(Properties properties, String keyPrefix, String fileName) {
        Object2IntMap<NamespacedId> idMap = new Object2IntOpenHashMap<>();
        idMap.defaultReturnValue(-1);
        Int2ObjectMap<List<BlockEntry>> nbtEntries = new Int2ObjectOpenHashMap<>();

        properties.forEach((keyObject, valueObject) -> {
            String key = (String) keyObject;
            String value = (String) valueObject;

            if (!hasKeyPrefix(key, keyPrefix)) {
                return;
            }

            Integer parsedId = parseMaterialId(key, keyPrefix.length());
            if (parsedId == null) {
                ShaderLogger.LOGGER.warn("Failed to parse line in " + fileName + ": invalid key " + key);
                return;
            }
            int intId = parsedId;

            if (intId < 0) {
                // -1 is the unmapped sentinel on these maps, so a negative id can never be
                // read back as a mapping; refuse the line instead of storing a dead entry.
                ShaderLogger.LOGGER.warn("Ignoring line in " + fileName + ": negative id in key " + key);
                return;
            }

            for (String part : parseIdentifierList(value, fileName, key)) {
                if (part.contains("[")) {
                    try {
                        BlockEntry entry = BlockEntry.parse(part);
                        if (entry.hasNbtProperties()) {
                            nbtEntries.computeIfAbsent(intId, ignored -> new ArrayList<>()).add(entry);
                        } else {
                            putId(idMap, entry.getId(), intId, fileName, key);
                        }
                    } catch (Exception e) {
                        ShaderLogger.LOGGER.warn("Failed to parse NBT entry in " + fileName + " for key " + key + ": " + part, e);
                    }
                    continue;
                }

                if (part.contains("=")) {
                    ShaderLogger.LOGGER.warn("Failed to parse an ResourceLocation in " + fileName + " for the key " + key
                            + ": state properties are currently not supported: " + part);
                    continue;
                }

                putId(idMap, new NamespacedId(part), intId, fileName, key);
            }
        });

        return new ParsedIdMap(Object2IntMaps.unmodifiable(idMap), nbtEntries);
    }

    private static Int2ObjectMap<List<BlockEntry>> parseBlockMap(Properties properties, String keyPrefix, String fileName,
                                                                 Int2ObjectMap<List<TagEntry>> tagsById) {
        Int2ObjectMap<List<BlockEntry>> entriesById = new Int2ObjectLinkedOpenHashMap<>();

        properties.forEach((keyObject, valueObject) -> {
            String key = (String) keyObject;

            if (!hasKeyPrefix(key, keyPrefix)) {
                return;
            }

            Integer parsedId = parseMaterialId(key, keyPrefix.length());
            if (parsedId == null) {
                ShaderLogger.LOGGER.warn("Failed to parse line in " + fileName + ": invalid key " + key);
                return;
            }
            int intId = parsedId;

            if (intId < 0) {
                ShaderLogger.LOGGER.warn("Ignoring line in " + fileName + ": negative id in key " + key);
                return;
            }

            List<BlockEntry> entries = new ArrayList<>();
            List<TagEntry> tags = new ArrayList<>();

            // The value is only read: copying it into a StringBuilder
            // and back out with toString() paid two whole-value copies
            // for every property in the file (the copy ran before the
            // prefix check, so layer./unknown keys paid it too) at
            // pack load, and nothing ever mutated the builder.
            List<String> parts = parseIdentifierList((String) valueObject, fileName, key);
            if (mentionsVanillaLeaves(parts)) {
                for (NamespacedId leafName : extraLeavesSupplier.get()) {
                    parts.add(leafName.getNamespace() + ":" + leafName.getName());
                }
            }

            for (String part : parts) {
                if (part.isEmpty()) {
                    continue;
                }

                try {
                    if (part.startsWith("%")) {
                        tags.add(TagEntry.parse(part));
                    } else {
                        entries.add(BlockEntry.parse(part));
                    }
                } catch (Exception e) {
                    ShaderLogger.LOGGER.warn("Unexpected error while parsing an entry from " + fileName + " for the key " + key + ":", e);
                }
            }

            if (entriesById.containsKey(intId)) {
                // Alternate spellings (block.100, block.0100, block.+100) are distinct
                // Properties keys for the same id; warn like the item/entity/layer
                // duplicate paths instead of silently overwriting.
                ShaderLogger.LOGGER.warn("Duplicate block id in " + fileName + " [" + key + "]: id "
                        + intId + " is already mapped; the later mapping wins");
            }
            entriesById.put(intId, Collections.unmodifiableList(entries));
            if (tags.isEmpty()) {
                // The winning line has no tags, so tags from an overwritten line
                // must not survive alongside its entries.
                tagsById.remove(intId);
            } else {
                tagsById.put(intId, Collections.unmodifiableList(tags));
            }
        });

        return Int2ObjectMaps.unmodifiable(entriesById);
    }

    /**
     * Whether a token of a block.properties value names the {@code minecraft:leaves} block - on its
     * own or carrying a meta/state/NBT suffix. The extra-leaves expansion only applies to that one
     * block: a bare substring check would also fire on {@code minecraft:leaves2} or any other block
     * whose name merely begins with it, grafting the extra leaves onto an unrelated entry.
     */
    // Package-private for the contract test.
    static boolean mentionsVanillaLeaves(List<String> parts) {
        for (String part : parts) {
            // NamespacedId normalises Minecraft:Leaves, bare leaves and
            // :leaves to the same block, so the expansion must recognise
            // those spellings too; the suffix check still keeps
            // leaves2/leaves_fence out. ASCII-only: String.toLowerCase
            // also folds the Kelvin sign to k, so a minecraf\u212a:leaves
            // token triggered the widening as if it named
            // minecraft:leaves instead of missing like any other
            // non-ASCII spelling. Compared in place: this runs over
            // every token of every block.properties value at pack load,
            // and each token paid a lower-cased copy (StringBuilder
            // plus String) just to test these three spellings.
            if (isLeavesToken(part, 0)
                    || (part.startsWith(":") && isLeavesToken(part, 1))
                    || (asciiRegionMatches(part, 0, "minecraft:")
                            && isLeavesToken(part, "minecraft:".length()))) {
                return true;
            }
        }
        return false;
    }

    /** Whether {@code part} from {@code offset} is {@code leaves} alone or
     * carrying a meta/state suffix ({@code leaves:0}, {@code leaves[...]}),
     * ASCII case-insensitively. */
    private static boolean isLeavesToken(String part, int offset) {
        if (!asciiRegionMatches(part, offset, "leaves")) {
            return false;
        }
        int after = offset + "leaves".length();
        return after == part.length()
                || part.charAt(after) == ':' || part.charAt(after) == '[';
    }

    private static boolean asciiRegionMatches(String text, int offset, String lowerCaseAscii) {
        if (offset + lowerCaseAscii.length() > text.length()) {
            return false;
        }
        for (int i = 0; i < lowerCaseAscii.length(); i++) {
            if (asciiLower(text.charAt(offset + i)) != lowerCaseAscii.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    private static Map<NamespacedId, BlockRenderType> parseRenderTypeMap(Properties properties, String keyPrefix, String fileName) {
        // Declaration order is the duplicate rule (later layer wins), so
        // keep it: two modern names flattening to one legacy block must
        // resolve by the order the pack wrote, not hash iteration order.
        Map<NamespacedId, BlockRenderType> overrides = new LinkedHashMap<>();

        properties.forEach((keyObject, valueObject) -> {
            String key = (String) keyObject;
            String value = (String) valueObject;

            if (!hasKeyPrefix(key, keyPrefix)) {
                return;
            }

            // Recognise the type name in place in the key: cutting it
            // out with substring and lower-casing that copy paid two
            // copies per layer entry for a name BlockRenderType
            // already recognises stripped any-case by bounds.
            BlockRenderType renderType = BlockRenderType
                    .fromString(key, keyPrefix.length(), key.length()).orElse(null);
            if (renderType == null) {
                ShaderLogger.LOGGER.warn("Failed to parse line in " + fileName + ": invalid block render type: " + key);
                return;
            }

            for (String part : parseIdentifierList(value, fileName, key)) {
                if (part.isEmpty()) {
                    continue;
                }

                // Layer lists are defined like block ids, so state/meta
                // suffixes and %tag entries are legal pack syntax. Register
                // the base id only: the pass-override seat is keyed by block
                // id, so narrowing widens to the whole block, the same
                // widening the flattening seat already applies. A verbatim
                // NamespacedId would be a dead key no registry name matches.
                List<NamespacedId> ids;
                try {
                    if (part.startsWith("%")) {
                        List<BlockEntry> members = VanillaBlockTags.expand(TagEntry.parse(part), false);
                        if (members == null) {
                            ShaderLogger.LOGGER.warn("Ignoring unknown material tag in " + fileName
                                    + " [" + key + "]: " + part);
                            continue;
                        }
                        // Plain loop instead of a stream pipeline per
                        // %tag layer entry at pack load: the linked set
                        // keeps first-encounter order and the same
                        // equals-based dedupe distinct() applied (an
                        // extra-leaves entry can repeat a vanilla leaf),
                        // and List.copyOf keeps the frozen result (and
                        // its null rejection) Stream.toList gave.
                        LinkedHashSet<NamespacedId> distinct =
                                new LinkedHashSet<>(members.size());
                        for (BlockEntry member : members) {
                            distinct.add(member.getId());
                        }
                        ids = List.copyOf(distinct);
                    } else {
                        ids = List.of(BlockEntry.parse(part).getId());
                    }
                } catch (Exception e) {
                    ShaderLogger.LOGGER.warn("Failed to parse layer entry in " + fileName
                            + " for key " + key + ": " + part, e);
                    continue;
                }

                for (NamespacedId id : ids) {
                    BlockRenderType previous = overrides.get(id);
                    if (previous != null && previous != renderType) {
                        ShaderLogger.LOGGER.warn("Duplicate identifier in " + fileName + " [" + key + "]: "
                                + id.getNamespace() + ":" + id.getName() + " is already in layer "
                                + previous + "; the later layer " + renderType + " wins");
                    }
                    overrides.put(id, renderType);
                }
            }
        });

        return Collections.unmodifiableMap(overrides);
    }

    public Int2ObjectMap<List<BlockEntry>> getBlockProperties() {
        return blockPropertiesMap;
    }

    public Int2ObjectMap<List<TagEntry>> getTagEntries() {
        return blockTagMap;
    }

    public Object2IntMap<NamespacedId> getItemIdMap() {
        return itemIdMap;
    }

    public Int2ObjectMap<List<BlockEntry>> getItemNbtEntries() {
        return itemNbtEntries;
    }

    public Object2IntMap<NamespacedId> getEntityIdMap() {
        return entityIdMap;
    }

    public Int2ObjectMap<List<BlockEntry>> getEntityNbtEntries() {
        return entityNbtEntries;
    }

    public Map<NamespacedId, BlockRenderType> getBlockRenderTypeMap() {
        return blockRenderTypeMap;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }

        if (o == null || getClass() != o.getClass()) {
            return false;
        }

        IdMap idMap = (IdMap) o;
        // File presence is part of identity (#2775): two maps differing
        // only in presence resolve unmapped ids differently once the
        // Iris sentinel switch lands, so they are not interchangeable.
        return hasBlockPropertiesFile == idMap.hasBlockPropertiesFile
                && hasItemPropertiesFile == idMap.hasItemPropertiesFile
                && hasEntityPropertiesFile == idMap.hasEntityPropertiesFile
                && Objects.equals(itemIdMap, idMap.itemIdMap)
                && Objects.equals(entityIdMap, idMap.entityIdMap)
                && Objects.equals(blockPropertiesMap, idMap.blockPropertiesMap)
                && Objects.equals(blockTagMap, idMap.blockTagMap)
                && Objects.equals(blockRenderTypeMap, idMap.blockRenderTypeMap);
    }

    @Override
    public int hashCode() {
        return Objects.hash(hasBlockPropertiesFile, hasItemPropertiesFile, hasEntityPropertiesFile,
                itemIdMap, entityIdMap, blockPropertiesMap, blockTagMap, blockRenderTypeMap);
    }
}
