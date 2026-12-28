package org.soutalab.facet.forge.mcpatcher;

import java.lang.ref.WeakReference;
import java.util.concurrent.ConcurrentHashMap;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.monster.EntityZombieVillager;
import net.minecraft.entity.passive.EntityVillager;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.biome.Biome;
import org.soutalab.facet.core.mcpatcher.MobPackScanner;
import org.soutalab.facet.core.mcpatcher.RandomEntityCache;
import org.soutalab.facet.core.mcpatcher.RandomEntityResolver;
import org.soutalab.facet.core.mcpatcher.RandomEntitySeed;

/**
 * Live Random Entities runtime state (issue #429 §7 / D3(d)).
 *
 * <p>Implements MCPatcher primary-profile semantics: per-entity first-seen
 * position and biome ({@code ExtraInfo}), persistent NBT seed and origin
 * coordinates ({@code randomMobsSkin}, {@code origX}, {@code origY},
 * {@code origZ}) stored in Forge's {@link net.minecraft.entity.Entity#getEntityData()},
 * and an insertion-ordered {@link LinkedHashMap} result cache keyed by
 * {@code (texture, entityId)} that trims from &gt;250 entries down to 200
 * oldest-first. Cleared completely on every resource pack reload.</p>
 */
public final class RandomEntitiesRuntime {

    private static final int EXTRA_INFO_PRUNE_THRESHOLD = 512;

    static final String NBT_SKIN = "randomMobsSkin";
    static final String NBT_ORIG_X = "origX";
    static final String NBT_ORIG_Y = "origY";
    static final String NBT_ORIG_Z = "origZ";

    private static final Object LOCK = new Object();

    private static volatile MobPackScanner.Index mobIndex = MobPackScanner.Index.EMPTY;
    private static final RandomEntityCache<ResourceLocation, ResourceLocation> TEXTURE_CACHE =
            new RandomEntityCache<>();
    // Primitive entity-id keys (#1822 seat 83): resolve() probes this table
    // per living entity per frame whenever the pack varies its texture, and
    // entity ids run well past the Integer cache, so the boxed map allocated
    // the key on every probe. Answers, pruning and clearing are unchanged.
    private static final Int2ObjectOpenHashMap<ExtraInfo> EXTRA_INFO =
            new Int2ObjectOpenHashMap<>();
    // Concurrent so the cached-miss answer (the common unvaried texture)
    // can be read without entering LOCK at all: resolve() runs per living
    // entity per frame, and the lock plus HashMap probe was the whole cost
    // of that answer. Writes and clearing still happen under LOCK, and a
    // varied asset is only ever used inside LOCK after re-checking that
    // the installed index is still the one the probe raced with.
    private static final ConcurrentHashMap<ResourceLocation, MobPackScanner.MobAsset> ASSET_CACHE =
            new ConcurrentHashMap<>();

    /**
     * Cached-miss marker for {@link #ASSET_CACHE}: a texture the pack does not
     * vary. Stored instead of a null value so one {@code get} distinguishes
     * absent (null) from cached-miss (this sentinel) from cached asset, so
     * {@link #resolve} can return the unvaried answer from one lock-free
     * probe instead of entering {@link #LOCK} for a {@code containsKey}
     * plus {@code get}. Identity is
     * checked before any use, so its fields are never read.
     */
    private static final MobPackScanner.MobAsset NO_ASSET = new MobPackScanner.MobAsset(
            "", java.util.Collections.emptyList(), null, null);

    private static final class ExtraInfo {
        final WeakReference<EntityLivingBase> entityRef;
        final int seed;
        final int origX;
        final int origY;
        final int origZ;
        final String origBiome;
        // Live child state at last resolution, unlike the first-seen
        // origin above: baby.N must re-evaluate when a baby grows up.
        boolean baby;
        // Live profession at last resolution: professions.N must
        // re-evaluate if it changes.
        Integer profession;
        // Live custom name at last resolution: name.N must
        // re-evaluate on a rename.
        String name;

        ExtraInfo(EntityLivingBase entity, int seed, int origX, int origY, int origZ, String origBiome) {
            this.entityRef = new WeakReference<>(entity);
            this.seed = seed;
            this.origX = origX;
            this.origY = origY;
            this.origZ = origZ;
            this.origBiome = origBiome;
            this.baby = isBaby(entity);
            this.profession = professionOf(entity);
            this.name = nameOf(entity);
        }
    }

    private RandomEntitiesRuntime() {
    }

    public static void clear() {
        synchronized (LOCK) {
            // Clear before publishing the new index: a lock-free probe in
            // resolve() that reads the new mobIndex must never pair it with
            // the previous pack's cached asset (or cached miss). A probe
            // that read the old index is re-checked against mobIndex inside
            // LOCK before any varied asset is used.
            TEXTURE_CACHE.clear();
            EXTRA_INFO.clear();
            ASSET_CACHE.clear();
            mobIndex = MobPackScanner.Index.EMPTY;
        }
    }

    public static void install(MobPackScanner.Index index) {
        synchronized (LOCK) {
            // Same publication order as clear(): caches first, index last,
            // so the new index is only ever visible with empty caches.
            TEXTURE_CACHE.clear();
            EXTRA_INFO.clear();
            ASSET_CACHE.clear();
            mobIndex = index == null ? MobPackScanner.Index.EMPTY : index;
        }
    }

    public static boolean hasEntries() {
        return !mobIndex.isEmpty();
    }

    /**
     * Resolves the Random Entities texture for {@code entity} and {@code baseTexture},
     * returning {@code baseTexture} unchanged when no pack variants or rules apply.
     */
    public static ResourceLocation resolve(EntityLivingBase entity, ResourceLocation baseTexture) {
        MobPackScanner.Index index = mobIndex;
        if (entity == null || baseTexture == null || index.isEmpty()) {
            return baseTexture;
        }
        String path = baseTexture.getPath();
        if (!path.endsWith(".png")) {
            return baseTexture;
        }

        // The asset answer depends only on the texture, so it is looked up
        // first and keyed by the ResourceLocation itself: a texture the pack
        // does not vary (the common case) returns from this one lock-free
        // probe, without entering LOCK or building any key or path string.
        // Nothing for such a texture is ever put into TEXTURE_CACHE, so
        // skipping that cache here returns the same value. clear/install
        // clear the caches before publishing the new index, so a probe
        // that read the new index can only see answers cached for it; a
        // probe that read the old index either returns the answer that
        // was current when it probed (cached miss) or, for a varied
        // asset, is re-checked against the installed index inside LOCK
        // below before any use.
        MobPackScanner.MobAsset asset = ASSET_CACHE.get(baseTexture);
        if (asset == NO_ASSET) {
            return baseTexture;
        }
        int entityId = entity.getEntityId();
        synchronized (LOCK) {
            if (index != mobIndex) {
                index = mobIndex;
                if (index.isEmpty()) {
                    return baseTexture;
                }
                asset = ASSET_CACHE.get(baseTexture);
            }
            if (asset == null) {
                // Another thread may have populated the answer while this
                // one waited for LOCK; re-probe before paying a lookup.
                asset = ASSET_CACHE.get(baseTexture);
            }
            if (asset == null) {
                asset = index.lookup("assets/" + baseTexture.getNamespace() + "/" + path);
                ASSET_CACHE.put(baseTexture, asset == null ? NO_ASSET : asset);
            }
            if (asset == null || asset == NO_ASSET) {
                return baseTexture;
            }

            ExtraInfo existing = EXTRA_INFO.get(entityId);
            if (existing != null && existing.entityRef.get() == entity) {
                Integer profession = professionOf(entity);
                boolean professionChanged = profession == null ? existing.profession != null
                        : !profession.equals(existing.profession);
                String name = nameOf(entity);
                boolean nameChanged = name == null ? existing.name != null
                        : !name.equals(existing.name);
                if (existing.baby != isBaby(entity) || professionChanged || nameChanged) {
                    // Grew up / was made a baby, profession changed, or
                    // renamed: baby.N / professions.N / name.N answers
                    // are stale for every texture of this entity.
                    existing.baby = isBaby(entity);
                    existing.profession = profession;
                    existing.name = name;
                    TEXTURE_CACHE.evictEntity(entityId);
                } else {
                    ResourceLocation cached = TEXTURE_CACHE.get(baseTexture, entityId);
                    if (cached != null) {
                        return cached;
                    }
                }
            } else if (existing != null) {
                // Entity ID was recycled for a new entity instance (e.g. world reload or respawn).
                TEXTURE_CACHE.evictEntity(entityId);
            }

            // The asset was looked up with exactly "assets/<ns>/<path>" of an equal texture.
            String baseAssetPath = asset.baseTexturePath();
            ExtraInfo info = getOrCreateExtraInfo(entity, entityId);
            String chosenPath = RandomEntityResolver.resolveWithSeed(
                    info.seed,
                    baseAssetPath,
                    asset.variants(),
                    asset.rules(),
                    info.origX,
                    info.origY,
                    info.origZ,
                    info.origBiome,
                    isBaby(entity),
                    professionOf(entity),
                    nameOf(entity));
            ResourceLocation resolved = chosenPath.equals(baseAssetPath)
                    ? baseTexture
                    : toResourceLocation(chosenPath, baseTexture);
            TEXTURE_CACHE.put(baseTexture, entityId, resolved);
            return resolved;
        }
    }

    /**
     * Live child state. {@code EntityAgeable.isChild()} reads
     * {@code world.isRemote}, so a world-less entity (test fixtures,
     * pre-spawn) counts as an adult instead of throwing.
     */
    private static boolean isBaby(EntityLivingBase entity) {
        try {
            return entity.isChild();
        } catch (NullPointerException worldLessAgeable) {
            return false;
        }
    }

    /** Live villager profession id, or {@code null} for entities without one. */
    private static Integer professionOf(EntityLivingBase entity) {
        if (entity instanceof EntityVillager villager) {
            return villager.getProfession();
        }
        if (entity instanceof EntityZombieVillager zombieVillager) {
            return zombieVillager.getProfession();
        }
        return null;
    }

    /** Live custom (name-tag) name, or {@code null} when the entity has none. */
    private static String nameOf(EntityLivingBase entity) {
        return entity.hasCustomName() ? entity.getCustomNameTag() : null;
    }

    private static ExtraInfo getOrCreateExtraInfo(EntityLivingBase entity, int entityId) {
        ExtraInfo existing = EXTRA_INFO.get(entityId);
        if (existing != null && existing.entityRef.get() == entity) {
            return existing;
        }

        NBTTagCompound data = entity.getEntityData();
        int seed;
        if (data.hasKey(NBT_SKIN)) {
            seed = (int) data.getLong(NBT_SKIN);
        } else {
            seed = RandomEntitySeed.fromEntityId(entityId);
            data.setLong(NBT_SKIN, seed);
        }

        int origX;
        int origY;
        int origZ;
        if (data.hasKey(NBT_ORIG_X) && data.hasKey(NBT_ORIG_Y) && data.hasKey(NBT_ORIG_Z)) {
            origX = data.getInteger(NBT_ORIG_X);
            origY = data.getInteger(NBT_ORIG_Y);
            origZ = data.getInteger(NBT_ORIG_Z);
        } else {
            origX = (int) entity.posX;
            origY = (int) entity.posY;
            origZ = (int) entity.posZ;
            data.setInteger(NBT_ORIG_X, origX);
            data.setInteger(NBT_ORIG_Y, origY);
            data.setInteger(NBT_ORIG_Z, origZ);
        }

        String origBiome = null;
        if (entity.world != null) {
            Biome biome = entity.world.getBiome(new BlockPos(origX, origY, origZ));
            if (biome != null && biome.getRegistryName() != null) {
                origBiome = biome.getRegistryName().toString();
            }
        }

        ExtraInfo created = new ExtraInfo(entity, seed, origX, origY, origZ, origBiome);
        EXTRA_INFO.put(entityId, created);
        if (EXTRA_INFO.size() > EXTRA_INFO_PRUNE_THRESHOLD) {
            EXTRA_INFO.values().removeIf(info -> info.entityRef.get() == null);
        }
        return created;
    }

    private static ResourceLocation toResourceLocation(String assetPath, ResourceLocation fallback) {
        if (assetPath == null || !assetPath.startsWith("assets/")) {
            return fallback;
        }
        int slash = assetPath.indexOf('/', "assets/".length());
        if (slash <= "assets/".length() || slash + 1 >= assetPath.length()) {
            return fallback;
        }
        return new ResourceLocation(
                assetPath.substring("assets/".length(), slash),
                assetPath.substring(slash + 1));
    }
}
