/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 * Adapted natively for Facet Vulkan 1.3: uses NamespacedId + TerrainPassKind with zero
 * Minecraft / Celeritas / GLSM dependencies.
 */
package org.soutalab.facet.shader.block_rendering;

import it.unimi.dsi.fastutil.ints.Int2IntMap;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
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

import java.util.Collections;
import java.util.List;
import java.util.Map;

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
    private final float ambientOcclusionLevel;
    private final boolean disableDirectionalShading;
    private final boolean useSeparateAo;
    private final boolean writeStainedGlassDepth;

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
        this.blockMetaIds = Collections.unmodifiableMap(blockMetaIds);
        this.defaultBlockIds = defaultBlockIds;
        this.blockPassOverrides = Collections.unmodifiableMap(blockPassOverrides);
        this.entityIds = entityIds;
        this.itemIds = itemIds;
        this.ambientOcclusionLevel = ambientOcclusionLevel;
        this.disableDirectionalShading = disableDirectionalShading;
        this.useSeparateAo = useSeparateAo;
        this.writeStainedGlassDepth = writeStainedGlassDepth;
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
                    passOverrides.putIfAbsent(legacy.getId(), kind);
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

    public int resolveItemId(NamespacedId itemId) {
        return itemIds.getInt(itemId);
    }

    public float ambientOcclusionLevel() { return ambientOcclusionLevel; }
    public boolean disableDirectionalShading() { return disableDirectionalShading; }
    public boolean useSeparateAo() { return useSeparateAo; }
    public boolean writeStainedGlassDepth() { return writeStainedGlassDepth; }
}
