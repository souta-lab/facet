/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3: uses NamespacedId + TerrainPassKind with zero
 * Minecraft / Celeritas / GLSM dependencies.
 */
package org.soutalab.facet.shader.block_rendering;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap;
import org.jetbrains.annotations.Nullable;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.shader.shaderpack.IdMap;
import org.soutalab.facet.shader.shaderpack.materialmap.BlockEntry;
import org.soutalab.facet.shader.shaderpack.materialmap.BlockRenderType;
import org.soutalab.facet.shader.shaderpack.materialmap.FlatteningMap;
import org.soutalab.facet.shader.shaderpack.materialmap.NamespacedId;
import org.soutalab.facet.shader.shaderpack.materialmap.PropertiesTokenizer;
import org.soutalab.facet.shader.shaderpack.materialmap.TagEntry;
import org.soutalab.facet.shader.shaderpack.materialmap.VanillaBlockTags;
import org.soutalab.facet.shader.ShaderLogger;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Resolved block-id and render-layer mapping built from a shader pack's {@link IdMap}, keyed purely
 * by {@link NamespacedId} and metadata (or block-state properties).
 */
public final class BlockRenderingSettings {

    public static final int UNMAPPED_ID = -1;

    /**
     * Highest block id the 16-bit {@code mc_Entity} packing represents without loss:
     * {@code ((id + 1) << 1) | fluid} must fit in 16 unsigned bits, so the lossless
     * id range is [{@link #UNMAPPED_ID}, {@code MAX_PACKABLE_ID}]. Ids outside it are
     * clamped to {@link #UNMAPPED_ID} at packing time instead of wrapping silently
     * (design ruling: NEON-MCENTITY-RULING-2026-12-02, form B).
     */
    public static final int MAX_PACKABLE_ID = 32766;

    private final Map<NamespacedId, Int2IntMap> blockMetaIds;
    private final Object2IntMap<NamespacedId> defaultBlockIds;
    private final Map<NamespacedId, TerrainPassKind> blockPassOverrides;
    private final Object2IntMap<NamespacedId> entityIds;
    private final Object2IntMap<NamespacedId> itemIds;
    /**
     * The same {@link #itemIds} content indexed by the key's two strings, built once at
     * construction so the per-frame held-item lookup can run without allocating a
     * {@link NamespacedId} key object per call (#1822). The {@link NamespacedId} form only
     * ever reads through {@code getInt} and never retains the key, so the two forms are
     * interchangeable; inner maps carry the source map's default return value.
     */
    private final Map<String, Object2IntMap<String>> itemIdsByName;
    /**
     * The same indexing for the block maps: {@link #defaultBlockIds} by the key's two
     * strings, and {@link #blockMetaIds} grouped by namespace then name (the inner
     * {@link Int2IntMap} instances are shared with the source map, not copied, so the
     * two-string {@link #resolveBlockId(String, String, int)} reads exactly the values
     * the {@link NamespacedId} form reads). Built once at construction so the
     * per-frame selected-block lookup can run without allocating a key (#1822).
     */
    private final Map<String, Object2IntMap<String>> blockIdsByName;
    private final Map<String, Map<String, Int2IntMap>> blockMetaIdsByName;
    private final Int2ObjectMap<List<BlockEntry>> itemNbtEntries;
    private final Int2ObjectMap<List<BlockEntry>> entityNbtEntries;
    /**
     * The NBT tables' shader ids in ascending order, built once at
     * construction: both tables are frozen there and never mutated
     * after, so the order a resolution walks them in cannot change
     * between calls. Resolution used to materialise and sort this
     * array on every NBT item/entity lookup on the render path.
     */
    private final int[] itemNbtShaderIds;
    private final int[] entityNbtShaderIds;
    private final float ambientOcclusionLevel;
    private final boolean disableDirectionalShading;
    private final boolean useSeparateAo;
    private final boolean writeStainedGlassDepth;

    /**
     * Reads the value at a dotted NBT path ({@code "ench.0.id"}) on the object being
     * classified - the Minecraft side walks {@code NBTTagCompound}/{@code NBTTagList}
     * into a comparable string, and unit tests hand a map lookup. Returns null when the
     * path is absent.
     */
    @FunctionalInterface
    public interface NbtAccess {
        @Nullable
        String get(String path);
    }

    public BlockRenderingSettings(
            Map<NamespacedId, Int2IntMap> blockMetaIds,
            Object2IntMap<NamespacedId> defaultBlockIds,
            Map<NamespacedId, TerrainPassKind> blockPassOverrides,
            Object2IntMap<NamespacedId> entityIds,
            Object2IntMap<NamespacedId> itemIds,
            float ambientOcclusionLevel,
            boolean disableDirectionalShading,
            boolean useSeparateAo,
            boolean writeStainedGlassDepth) {
        this(blockMetaIds, defaultBlockIds, blockPassOverrides, entityIds, itemIds,
                new Int2ObjectOpenHashMap<>(), new Int2ObjectOpenHashMap<>(),
                ambientOcclusionLevel, disableDirectionalShading, useSeparateAo,
                writeStainedGlassDepth);
    }

    public BlockRenderingSettings(
            Map<NamespacedId, Int2IntMap> blockMetaIds,
            Object2IntMap<NamespacedId> defaultBlockIds,
            Map<NamespacedId, TerrainPassKind> blockPassOverrides,
            Object2IntMap<NamespacedId> entityIds,
            Object2IntMap<NamespacedId> itemIds,
            Int2ObjectMap<List<BlockEntry>> itemNbtEntries,
            Int2ObjectMap<List<BlockEntry>> entityNbtEntries,
            float ambientOcclusionLevel,
            boolean disableDirectionalShading,
            boolean useSeparateAo,
            boolean writeStainedGlassDepth) {
        // Freeze every table at construction. The by-name indexes below are
        // snapshots, so retaining the caller's maps (or a view over them)
        // would let a later producer mutation change the NamespacedId
        // lookups while the two-string lookups kept answering from the
        // snapshot - the two forms of the same question disagreeing.
        this.blockMetaIds = freezeBlockMetaIds(blockMetaIds);
        this.defaultBlockIds = freezeIds(defaultBlockIds);
        this.blockPassOverrides = freezePassOverrides(blockPassOverrides);
        this.entityIds = freezeIds(entityIds);
        this.itemIds = freezeIds(itemIds);
        this.itemIdsByName = indexItemIdsByName(this.itemIds);
        this.blockIdsByName = indexItemIdsByName(this.defaultBlockIds);
        this.blockMetaIdsByName = indexBlockMetaIdsByName(this.blockMetaIds);
        this.itemNbtEntries = freezeNbtEntries(itemNbtEntries);
        this.entityNbtEntries = freezeNbtEntries(entityNbtEntries);
        this.itemNbtShaderIds = sortedNbtShaderIds(this.itemNbtEntries);
        this.entityNbtShaderIds = sortedNbtShaderIds(this.entityNbtEntries);
        this.ambientOcclusionLevel = ambientOcclusionLevel;
        this.disableDirectionalShading = disableDirectionalShading;
        this.useSeparateAo = useSeparateAo;
        this.writeStainedGlassDepth = writeStainedGlassDepth;
    }

    /**
     * Construction-time freezes for the tables above. A null table freezes to
     * an empty one (the index builders already tolerated null; the lookups
     * then answer {@link #UNMAPPED_ID} instead of dereferencing null), and a
     * fastutil table's default return value is carried onto its copy, since
     * the lookups fall through to it for unmapped names. The copies are
     * private and never handed out, so no unmodifiable wrapper is needed on
     * the fastutil tables; the two {@link Map} tables keep theirs.
     */
    static Map<NamespacedId, Int2IntMap> freezeBlockMetaIds(
            Map<NamespacedId, Int2IntMap> blockMetaIds) {
        if (blockMetaIds == null || blockMetaIds.isEmpty()) {
            return Collections.emptyMap();
        }
        Map<NamespacedId, Int2IntMap> frozen = new Object2ObjectOpenHashMap<>();
        for (Map.Entry<NamespacedId, Int2IntMap> entry : blockMetaIds.entrySet()) {
            Int2IntMap metas = entry.getValue();
            if (metas == null) {
                // A null inner table is how "no meta mapping" was stored;
                // both resolve forms already skip it.
                frozen.put(entry.getKey(), null);
                continue;
            }
            Int2IntOpenHashMap copy = new Int2IntOpenHashMap();
            copy.defaultReturnValue(metas.defaultReturnValue());
            copy.putAll(metas);
            frozen.put(entry.getKey(), copy);
        }
        return Collections.unmodifiableMap(frozen);
    }

    static Object2IntMap<NamespacedId> freezeIds(Object2IntMap<NamespacedId> ids) {
        Object2IntOpenHashMap<NamespacedId> frozen = new Object2IntOpenHashMap<>();
        if (ids == null) {
            frozen.defaultReturnValue(UNMAPPED_ID);
            return frozen;
        }
        frozen.defaultReturnValue(ids.defaultReturnValue());
        frozen.putAll(ids);
        return frozen;
    }

    static Map<NamespacedId, TerrainPassKind> freezePassOverrides(
            Map<NamespacedId, TerrainPassKind> blockPassOverrides) {
        if (blockPassOverrides == null || blockPassOverrides.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new Object2ObjectOpenHashMap<>(blockPassOverrides));
    }

    static Int2ObjectMap<List<BlockEntry>> freezeNbtEntries(
            Int2ObjectMap<List<BlockEntry>> nbtEntries) {
        Int2ObjectOpenHashMap<List<BlockEntry>> frozen = new Int2ObjectOpenHashMap<>();
        if (nbtEntries != null) {
            // List.copyOf also refuses a null list or element here, at
            // construction, instead of mid-resolution on the render path.
            nbtEntries.forEach((shaderId, entries) ->
                    frozen.put(shaderId.intValue(), List.copyOf(entries)));
        }
        return frozen;
    }

    public static BlockRenderingSettings fromIdMap(
            IdMap idMap,
            float ambientOcclusionLevel,
            boolean disableDirectionalShading,
            boolean useSeparateAo,
            boolean writeStainedGlassDepth) {
        Map<NamespacedId, Int2IntMap> metaMap = new Object2ObjectOpenHashMap<>();
        Object2IntOpenHashMap<NamespacedId> defaultIds = new Object2IntOpenHashMap<>();
        defaultIds.defaultReturnValue(UNMAPPED_ID);

        boolean flattenModernIds = !idMap.hasLegacySection();
        for (var entry : idMap.getBlockProperties().int2ObjectEntrySet()) {
            int shaderId = entry.getIntKey();
            List<BlockEntry> entries = entry.getValue();
            if (entries == null) {
                continue;
            }
            for (BlockEntry be : entries) {
                List<BlockEntry> legacyEntries = (flattenModernIds
                        && be.getMetas().isEmpty()
                        && "minecraft".equals(be.getId().getNamespace()))
                        ? FlatteningMap.toLegacy(be.getId().getName(), be.getStateProperties())
                        : null;
                if (legacyEntries != null && !legacyEntries.isEmpty()) {
                    for (BlockEntry legacy : legacyEntries) {
                        registerBlockEntry(legacy, shaderId, defaultIds, metaMap);
                    }
                } else {
                    registerBlockEntry(be, shaderId, defaultIds, metaMap);
                }
            }
        }

        // Tag entries resolve after the named entries, so an explicit id still wins
        // over a tag that would also cover it (registerBlockEntry is putIfAbsent).
        for (var tagGroup : idMap.getTagEntries().int2ObjectEntrySet()) {
            int shaderId = tagGroup.getIntKey();
            for (TagEntry tag : tagGroup.getValue()) {
                List<BlockEntry> members = VanillaBlockTags.expand(tag, flattenModernIds);
                if (members == null) {
                    ShaderLogger.LOGGER.warn("Ignoring unknown material tag in block.properties [block."
                            + shaderId + "]: %" + tag.id().getNamespace() + ":" + tag.id().getName());
                    continue;
                }
                for (BlockEntry member : members) {
                    registerBlockEntry(member, shaderId, defaultIds, metaMap);
                }
            }
        }

        Map<NamespacedId, TerrainPassKind> passOverrides = new Object2ObjectOpenHashMap<>();
        for (var entry : idMap.getBlockRenderTypeMap().entrySet()) {
            TerrainPassKind kind = mapRenderType(entry.getValue());
            if (kind == null) {
                continue;
            }
            NamespacedId id = entry.getKey();
            List<BlockEntry> legacyEntries = (flattenModernIds && "minecraft".equals(id.getNamespace()))
                    ? FlatteningMap.toLegacy(id.getName())
                    : null;
            if (legacyEntries != null && !legacyEntries.isEmpty()) {
                for (BlockEntry legacy : legacyEntries) {
                    // Later declaration wins, matching the duplicate
                    // warning in IdMap and the non-flattened path below.
                    passOverrides.put(legacy.getId(), kind);
                }
            } else {
                passOverrides.put(id, kind);
            }
        }

        Object2IntOpenHashMap<NamespacedId> entityMap = new Object2IntOpenHashMap<>();
        entityMap.defaultReturnValue(UNMAPPED_ID);
        idMap.getEntityIdMap().object2IntEntrySet().forEach(e -> entityMap.put(e.getKey(), e.getIntValue()));

        Object2IntOpenHashMap<NamespacedId> itemMap = new Object2IntOpenHashMap<>();
        itemMap.defaultReturnValue(UNMAPPED_ID);
        idMap.getItemIdMap().object2IntEntrySet().forEach(e -> itemMap.put(e.getKey(), e.getIntValue()));

        return new BlockRenderingSettings(
                metaMap, defaultIds, passOverrides, entityMap, itemMap,
                idMap.getItemNbtEntries(), idMap.getEntityNbtEntries(),
                ambientOcclusionLevel, disableDirectionalShading, useSeparateAo, writeStainedGlassDepth);
    }

    private static void registerBlockEntry(
            BlockEntry be,
            int shaderId,
            Object2IntOpenHashMap<NamespacedId> defaultIds,
            Map<NamespacedId, Int2IntMap> metaMap) {
        NamespacedId id = be.getId();
        if (be.getMetas().isEmpty()) {
            defaultIds.putIfAbsent(id, shaderId);
        } else {
            Int2IntMap m = metaMap.computeIfAbsent(id, k -> {
                Int2IntOpenHashMap map = new Int2IntOpenHashMap();
                map.defaultReturnValue(UNMAPPED_ID);
                return map;
            });
            for (int meta : be.getMetas()) {
                m.putIfAbsent(meta, shaderId);
            }
        }
    }

    @Nullable
    private static TerrainPassKind mapRenderType(@Nullable BlockRenderType renderType) {
        if (renderType == null) {
            return null;
        }
        return switch (renderType) {
            case SOLID -> TerrainPassKind.MAIN_SOLID;
            case CUTOUT, CUTOUT_MIPPED -> TerrainPassKind.MAIN_CUTOUT;
            case TRANSLUCENT -> TerrainPassKind.MAIN_TRANSLUCENT;
        };
    }

    public int resolveBlockId(NamespacedId blockId, int metadata) {
        Int2IntMap meta = blockMetaIds.get(blockId);
        if (meta != null) {
            int found = meta.get(metadata);
            if (found != UNMAPPED_ID) {
                return found;
            }
        }
        return defaultBlockIds.getInt(blockId);
    }

    /**
     * The two-string form of {@link #resolveBlockId(NamespacedId, int)}: same result
     * for every (namespace, name, metadata) triple, including the meta map's and the
     * default map's fallthrough behaviour, but no key object is allocated, so the
     * frame feeder can call it per frame for the crosshair block (#1822).
     */
    public int resolveBlockId(String namespace, String name, int metadata) {
        Map<String, Int2IntMap> byName = blockMetaIdsByName.get(namespace);
        if (byName != null) {
            Int2IntMap meta = byName.get(name);
            if (meta != null) {
                int found = meta.get(metadata);
                if (found != UNMAPPED_ID) {
                    return found;
                }
            }
        }
        Object2IntMap<String> byNamespace = blockIdsByName.get(namespace);
        return byNamespace == null ? defaultBlockIds.defaultReturnValue() : byNamespace.getInt(name);
    }

    private static Map<String, Map<String, Int2IntMap>> indexBlockMetaIdsByName(
            Map<NamespacedId, Int2IntMap> blockMetaIds) {
        if (blockMetaIds == null) {
            return Collections.emptyMap();
        }
        Map<String, Map<String, Int2IntMap>> byNamespace = new Object2ObjectOpenHashMap<>();
        for (Map.Entry<NamespacedId, Int2IntMap> entry : blockMetaIds.entrySet()) {
            byNamespace.computeIfAbsent(entry.getKey().getNamespace(),
                    namespace -> new Object2ObjectOpenHashMap<>())
                    .put(entry.getKey().getName(), entry.getValue());
        }
        return byNamespace;
    }

    /**
     * Packs a resolved block ID into the 16-bit {@code mc_Entity} auxiliary column value.
     *
     * <p>Specification (form B): a block the pack does not map resolves to
     * {@link #UNMAPPED_ID}, so its packed value carries only the fluid bit. A resolved
     * id outside the lossless range [{@link #UNMAPPED_ID}, {@link #MAX_PACKABLE_ID}]
     * (a pack declaring an extreme id, or a legacy-map quirk value below -1) is clamped
     * to {@link #UNMAPPED_ID} here - the single packing funnel - rather than wrapping
     * modulo 32768 into an unrelated low id.
     */
    public short packMcEntityShort(NamespacedId blockId, int metadata, boolean isFluid) {
        int id = clampPackableId(resolveBlockId(blockId, metadata));
        int packed = ((id + 1) << 1) | (isFluid ? 1 : 0);
        return (short) (packed & 0xFFFF);
    }

    static int clampPackableId(int id) {
        return (id < UNMAPPED_ID || id > MAX_PACKABLE_ID) ? UNMAPPED_ID : id;
    }

    @Nullable
    public TerrainPassKind resolvePassOverride(NamespacedId blockId) {
        return blockPassOverrides.get(blockId);
    }

    public int resolveEntityId(NamespacedId entityId) {
        return entityIds.getInt(entityId);
    }

    /** Entity id honoring the pack's {@code entity.<id>=<name>[nbt.*=...]} entries. */
    public int resolveEntityId(NamespacedId entityId, @Nullable NbtAccess nbt) {
        int nbtId = resolveNbtEntry(entityNbtEntries, entityNbtShaderIds, entityId, nbt);
        return nbtId != UNMAPPED_ID ? nbtId : entityIds.getInt(entityId);
    }

    public int resolveItemId(NamespacedId itemId) {
        return itemIds.getInt(itemId);
    }

    private static Map<String, Object2IntMap<String>> indexItemIdsByName(
            Object2IntMap<NamespacedId> itemIds) {
        if (itemIds == null) {
            return Collections.emptyMap();
        }
        Map<String, Object2IntMap<String>> byNamespace = new Object2ObjectOpenHashMap<>();
        int defaultValue = itemIds.defaultReturnValue();
        for (Object2IntMap.Entry<NamespacedId> entry : itemIds.object2IntEntrySet()) {
            Object2IntMap<String> byName = byNamespace.computeIfAbsent(
                    entry.getKey().getNamespace(), namespace -> {
                        Object2IntOpenHashMap<String> inner = new Object2IntOpenHashMap<>();
                        inner.defaultReturnValue(defaultValue);
                        return inner;
                    });
            byName.put(entry.getKey().getName(), entry.getIntValue());
        }
        return byNamespace;
    }

    /**
     * The two-string form of {@link #resolveItemId(NamespacedId)}: same result for every
     * (namespace, name) pair, including the map's default return value for unmapped items,
     * but no key object is allocated, so the frame feeder can call it per frame (#1822).
     */
    public int resolveItemId(String namespace, String name) {
        Object2IntMap<String> byName = itemIdsByName.get(namespace);
        return byName == null ? itemIds.defaultReturnValue() : byName.getInt(name);
    }

    /** Item id honoring the pack's {@code item.<id>=<name>[nbt.*=...]} entries. */
    public int resolveItemId(NamespacedId itemId, @Nullable NbtAccess nbt) {
        int nbtId = resolveNbtEntry(itemNbtEntries, itemNbtShaderIds, itemId, nbt);
        return nbtId != UNMAPPED_ID ? nbtId : itemIds.getInt(itemId);
    }

    /** Whether the pack declared any NBT-conditional item entries. */
    public boolean hasItemNbtEntries() {
        return !itemNbtEntries.isEmpty();
    }

    /** Whether the pack declared any NBT-conditional entity entries. */
    public boolean hasEntityNbtEntries() {
        return !entityNbtEntries.isEmpty();
    }

    /** The frozen table's shader ids ascending: the resolution walk order. */
    static int[] sortedNbtShaderIds(Int2ObjectMap<List<BlockEntry>> table) {
        int[] ids = table.keySet().toIntArray();
        Arrays.sort(ids);
        return ids;
    }

    /**
     * The NBT-conditional half of a properties map: an entry wins when its base id
     * matches and every {@code nbt.*} predicate passes. Conditional entries are checked
     * before the plain map, so a pack can give a named-enchanted stick its own id while
     * other sticks keep the plain mapping (OptiFine's specific-over-plain rule). Entries
     * carrying meta filters are skipped here - the item/entity resolution path has no
     * meta to check against, so treating them as matched would widen the mapping.
     */
    private static int resolveNbtEntry(Int2ObjectMap<List<BlockEntry>> table,
                                       int[] sortedShaderIds,
                                       NamespacedId id, @Nullable NbtAccess nbt) {
        if (nbt == null || table == null || table.isEmpty()) {
            return UNMAPPED_ID;
        }
        // The precomputed ascending order is exactly the array this
        // used to build and sort per call, so the lowest matching
        // shader id still wins and NBT paths are still read in the
        // same order; only the per-call allocation and sort are gone.
        for (int shaderId : sortedShaderIds) {
            for (BlockEntry be : table.get(shaderId)) {
                if (!be.getId().equals(id) || !be.getMetas().isEmpty()) {
                    continue;
                }
                if (nbtMatches(be.getNbtProperties(), nbt)) {
                    return shaderId;
                }
            }
        }
        return UNMAPPED_ID;
    }

    /**
     * Every {@code key=value} predicate inside the bracket must pass. Keys accept the
     * {@code nbt.} prefix packs copy out of OptiFine docs; a bare key is an existence
     * check. Values strip quotes, support {@code !} negation, {@code *} globs, and the
     * {@code pattern:}/{@code ipattern:}/{@code regex:}/{@code iregex:} forms.
     */
    static boolean nbtMatches(Map<String, PropertiesTokenizer.NbtValue> predicates,
                              NbtAccess access) {
        for (var p : predicates.entrySet()) {
            String path = p.getKey();
            if (path.startsWith("nbt.")) {
                path = path.substring(4);
            }
            String actual = access.get(path);
            PropertiesTokenizer.NbtValue expect = p.getValue();
            if (expect == null) {
                if (actual == null) {
                    return false;
                }
                continue;
            }
            String wanted = PropertiesTokenizer.stripQuotes(expect.value());
            boolean negate = wanted.startsWith("!");
            if (negate) {
                wanted = wanted.substring(1);
            }
            // A missing path fails the predicate outright - negation negates a
            // comparison between present values, it cannot conjure the tag.
            boolean ok = actual != null;
            if (ok) {
                ok = matchesNbtValue(wanted, actual);
                if (negate) {
                    ok = !ok;
                }
            }
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    static boolean matchesNbtValue(String wanted, String actual) {
        if (wanted.startsWith("pattern:")) {
            return globMatch(wanted.substring("pattern:".length()), actual, false);
        }
        if (wanted.startsWith("ipattern:")) {
            return globMatch(wanted.substring("ipattern:".length()), actual, true);
        }
        if (wanted.startsWith("regex:") || wanted.startsWith("iregex:")) {
            boolean ignoreCase = wanted.startsWith("iregex:");
            String regex = wanted.substring(ignoreCase ? "iregex:".length() : "regex:".length());
            try {
                return compileCachedNbtRegex(regex, ignoreCase).matcher(actual).matches();
            } catch (java.util.regex.PatternSyntaxException e) {
                // A pack typo in the predicate must fail closed, not
                // crash entity/item resolution on the render path; no
                // log here, this runs per resolution.
                return false;
            }
        }
        if (wanted.indexOf('*') >= 0) {
            return globMatch(wanted, actual, false);
        }
        return actual.equals(wanted);
    }

    /**
     * Compiled {@code regex:}/{@code iregex:} NBT predicates, keyed by the
     * pattern text itself (one map per case mode, so a hit builds no key
     * string). This runs per NBT resolution on the render path, and the
     * pack's pattern text never changes between resolutions, so compiling
     * it per call repeated identical work. The cached pattern is compiled
     * from exactly the text {@code String.matches} compiled before
     * ({@code (?i)} prefixed for {@code iregex:}), so rulings cannot
     * drift, inline flag groups included. An invalid pattern throws
     * before anything is cached and fails closed at the caller, exactly
     * as before. The cap only bounds accumulation across pack switches:
     * clearing costs a recompile, never a different result, so there is
     * nothing here to keep in sync with another system. Same shape as
     * {@code CitMatcher}'s compiled-pattern cache.
     */
    private static final ConcurrentHashMap<String, Pattern> NBT_REGEX_PATTERNS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Pattern> NBT_REGEX_PATTERNS_IGNORE_CASE =
            new ConcurrentHashMap<>();

    private static Pattern compileCachedNbtRegex(String regex, boolean ignoreCase) {
        ConcurrentHashMap<String, Pattern> cache =
                ignoreCase ? NBT_REGEX_PATTERNS_IGNORE_CASE : NBT_REGEX_PATTERNS;
        Pattern cached = cache.get(regex);
        if (cached != null) {
            return cached;
        }
        Pattern compiled = Pattern.compile(ignoreCase ? "(?i)" + regex : regex);
        if (cache.size() >= 512) {
            cache.clear();
        }
        cache.putIfAbsent(regex, compiled);
        return compiled;
    }

    /**
     * {@code *}-glob match, scanned in place (#1822): this runs per NBT
     * resolution on the render path, so it must not build and compile a
     * regex per call. Semantics are exactly the regex translation this
     * replaced ({@code *} to {@code .*}, every other character literal,
     * {@code (?i)} for ignore-case): a star stands for any run of
     * characters except a line terminator, which {@code .} never
     * matched, and ignore-case folds ASCII letters only, which is all
     * {@code (?i)} without UNICODE_CASE ever folded. A line terminator
     * written literally in the glob still matches itself.
     */
    private static boolean globMatch(String glob, String actual, boolean ignoreCase) {
        int g = 0;
        int v = 0;
        int starG = -1;
        int starV = 0;
        while (v < actual.length()) {
            if (g < glob.length() && glob.charAt(g) != '*'
                    && globCharEquals(glob.charAt(g), actual.charAt(v), ignoreCase)) {
                g++;
                v++;
            } else if (g < glob.length() && glob.charAt(g) == '*') {
                starG = g++;
                starV = v;
            } else if (starG >= 0 && !isLineTerminator(actual.charAt(starV))) {
                // Let the last star swallow one more character and retry
                // the literal tail after it; a star never swallows a
                // line terminator, exactly like the .* it replaces.
                g = starG + 1;
                v = ++starV;
            } else {
                return false;
            }
        }
        while (g < glob.length() && glob.charAt(g) == '*') {
            g++;
        }
        return g == glob.length();
    }

    private static boolean globCharEquals(char globChar, char actualChar, boolean ignoreCase) {
        if (globChar == actualChar) {
            return true;
        }
        if (!ignoreCase) {
            return false;
        }
        // (?i) without UNICODE_CASE folds US-ASCII letters only.
        return isAsciiLetter(globChar) && isAsciiLetter(actualChar)
                && (globChar | 0x20) == (actualChar | 0x20);
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /** The characters regex {@code .} refuses: Java's line terminators. */
    private static boolean isLineTerminator(char c) {
        return c == '\n' || c == '\r' || c == '\u0085' || c == '\u2028' || c == '\u2029';
    }

    public float ambientOcclusionLevel() { return ambientOcclusionLevel; }
    public boolean disableDirectionalShading() { return disableDirectionalShading; }
    public boolean useSeparateAo() { return useSeparateAo; }
    public boolean writeStainedGlassDepth() { return writeStainedGlassDepth; }
}
