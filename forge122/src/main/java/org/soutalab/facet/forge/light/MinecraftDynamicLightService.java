package org.soutalab.facet.forge.light;

import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.WorldClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.entity.item.EntityEnderCrystal;
import net.minecraft.entity.item.EntityFireworkRocket;
import net.minecraft.entity.item.EntityItem;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.entity.item.EntityTNTPrimed;
import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.monster.EntityCreeper;
import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.projectile.EntitySpectralArrow;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.world.World;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidUtil;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.DynamicLightService;
import org.soutalab.facet.impl.FacetLightCache;

/**
 * The Minecraft-backed {@link DynamicLightService}: every frame it walks the loaded entities and
 * collects the ones that carry or emit light, with the level rules of VulkanMod-Next's gather
 * (LGPL-3.0-or-later; the mechanism and its constants, reimplemented here):
 * <ul>
 *   <li>a burning entity is a level-15 source;</li>
 *   <li>an ignited creeper is level 10;</li>
 *   <li>a dropped item is a source at its stack's light;</li>
 *   <li>a living entity is a source at the brighter of its two held stacks.</li>
 * </ul>
 * Issue #1752 group 2 widens the source list: a swelling (not yet ignited) creeper glows in
 * proportion to its flash intensity, primed TNT glows from its burning fuse and flashes in the
 * last ticks, and blazes (15), magma cubes (3 per size step, capped at 15), end crystals (12),
 * spectral arrows (10), firework rockets (12) and XP orbs (6) are intrinsic sources. An item
 * frame is a source at its displayed stack's light, and a living entity also counts the stack
 * worn on its head and any stacks in Baubles slots (read reflectively; Baubles is optional).
 * <p>
 * A stack's light is its block's own light value, so a modded glowing block works unlisted; for
 * a block item the state comes from the stack's metadata ({@link Block#getStateFromMeta}), so
 * metadata variants that glow differently (a lamp that is on, say) are told apart instead of
 * collapsing onto the default state. The non-block items that glow in vanilla are named (lava
 * bucket 15, blaze rod 10, nether star 15, glowstone dust / blaze powder / magma cream 8), and a
 * stack holding a fluid - a bucket of a hot modded fluid, typically - shines at the fluid's own
 * luminosity. Positions are
 * interpolated with the frame's render partial ticks and lifted to roughly the carrier's hands
 * (eye height &times; 0.75; a dropped item 0.2).
 * <p>
 * {@code -Dfacet.dynamicLights=false} turns the gather off entirely - the terrain then shades
 * exactly as vanilla does, which is also the A/B control the fixture proof leg uses. The same
 * switch governs the CPU mirror (item 430): the gather's surviving sources are kept as a
 * world-space snapshot that {@link FacetLightCache} raises entity, particle and held-item
 * brightness from, so an empty gather - disabled, or no world - mirrors nothing.
 */
public final class MinecraftDynamicLightService implements DynamicLightService {

    public static final MinecraftDynamicLightService INSTANCE = new MinecraftDynamicLightService();

    /**
     * Optional system-property override for A/B fixture legs ({@code -Dfacet.dynamicLights=true|false}).
     * When unset, defers to {@code FacetMod.options().lighting.enableDynamicLights} (default ON).
     */
    private static final String SYSTEM_OVERRIDE = System.getProperty("facet.dynamicLights");

    private static boolean isEnabled() {
        if (SYSTEM_OVERRIDE != null) {
            return DebugProps.parse(SYSTEM_OVERRIDE, false);
        }
        return org.soutalab.facet.FacetMod.options().lighting.enableDynamicLights;
    }

    private final DynamicLightAccumulator accumulator = new DynamicLightAccumulator();

    /**
     * The last gather's surviving sources in world space (xyz + level per source), with the world
     * they were gathered in. Written by {@link #gatherLights} on the client main thread and read
     * by {@link FacetLightCache} on the same thread; the world identity is part of the snapshot
     * so one world's sources can never raise another world's answers after a world switch.
     */
    private final float[] snapshot = new float[DynamicLightService.MAX_LIGHTS * 4];
    private int snapshotCount;
    private WorldClient snapshotWorld;

    // Gather/snapshot telemetry (item 430): the funnel's own counters can only see the combined-light
    // cache, so a leg that reads them cannot tell a gather that never ran from a snapshot the funnel
    // never matched. These counters split the ways snapshotSources can answer 0 - no gather yet, a
    // different world, a matching world with an empty snapshot - and whether gatherLights runs at all.
    // Written and read on the client main thread (the gather and the funnel both live there).
    private static long gatherCalls;
    private static long gatherDisabledReturns;
    private static long gatherNoWorldReturns;
    private static long gatherLastSources;
    private static long gatherMaxSources;
    private static long snapshotQueries;
    private static long snapshotNoSnapshot;
    private static long snapshotWorldMismatches;
    private static long snapshotEmpty;
    private static boolean gatherFirstPrinted;

    private MinecraftDynamicLightService() {
    }

    /**
     * Copies the last gather's world-space sources into {@code out} and returns how many there
     * are - or 0 when the snapshot belongs to a different world than {@code world} (or to no
     * gather at all), so a stale snapshot raises nothing.
     */
    public static int snapshotSources(World world, float[] out) {
        MinecraftDynamicLightService service = INSTANCE;
        snapshotQueries++;
        if (service.snapshotWorld == null) {
            snapshotNoSnapshot++;
            return 0;
        }
        if (service.snapshotWorld != world) {
            snapshotWorldMismatches++;
            return 0;
        }
        if (service.snapshotCount == 0) {
            snapshotEmpty++;
            return 0;
        }
        System.arraycopy(service.snapshot, 0, out, 0, service.snapshotCount * 4);
        return service.snapshotCount;
    }

    /** {@return a compact summary of gather and snapshot traffic for diagnostics (item 430)}. */
    public static String diagnosticSummary() {
        return "gatherCalls=" + gatherCalls + " gatherDisabled=" + gatherDisabledReturns
                + " gatherNoWorld=" + gatherNoWorldReturns + " gatherLast=" + gatherLastSources
                + " gatherMax=" + gatherMaxSources + " snapshotQueries=" + snapshotQueries
                + " snapshotNoSnapshot=" + snapshotNoSnapshot
                + " snapshotMismatch=" + snapshotWorldMismatches + " snapshotEmpty=" + snapshotEmpty;
    }

    /**
     * Drops the snapshot at a world boundary. The snapshot's world identity already keeps stale
     * sources from raising another world's lighting, but the identity itself is a strong reference;
     * clearing it here keeps an unloaded client world from being pinned until the next gather.
     */
    public static void clearWorldSnapshot() {
        INSTANCE.clearSnapshot();
    }

    private void clearSnapshot() {
        this.snapshotCount = 0;
        this.snapshotWorld = null;
    }

    @Override
    public int gatherLights(float[] out, double cameraX, double cameraY, double cameraZ) {
        gatherCalls++;
        if (!isEnabled()) {
            gatherDisabledReturns++;
            clearSnapshot();
            return 0;
        }
        Minecraft minecraft = Minecraft.getMinecraft();
        WorldClient world = minecraft.world;
        if (world == null) {
            gatherNoWorldReturns++;
            clearSnapshot();
            return 0;
        }
        float partialTicks = minecraft.getRenderPartialTicks();
        DynamicLightPolicy policy = currentPolicy();
        // Issue #1752, group 1: the reach follows the render distance, capped at what the
        // light grid covers; the accumulator applies the same volume test and fades levels
        // out at its edge.
        double radius = DynamicLightService.gatherRadiusForRenderDistance(
                minecraft.gameSettings.renderDistanceChunks);
        this.accumulator.begin(cameraX, cameraY, cameraZ, radius);
        for (Entity entity : world.loadedEntityList) {
            double x = entity.prevPosX + (entity.posX - entity.prevPosX) * partialTicks;
            double y = entity.prevPosY + (entity.posY - entity.prevPosY) * partialTicks;
            double z = entity.prevPosZ + (entity.posZ - entity.prevPosZ) * partialTicks;
            double lift = entity instanceof EntityItem ? 0.2D : entity.getEyeHeight() * 0.75D;
            // The accumulator drops out-of-radius sources on the same interpolated,
            // lifted position, so the radius test runs first and the light-level
            // descent (held stacks, block lookups) only runs for entities that can
            // actually contribute. lightLevel is a pure read, so reordering the two
            // tests changes nothing the accumulator sees.
            double dx = x - cameraX;
            double dy = y + lift - cameraY;
            double dz = z - cameraZ;
            if (!DynamicLightService.withinGatherRange(dx, dy, dz, radius)) {
                continue;
            }
            int level = lightLevel(entity, policy, minecraft.player, partialTicks);
            if (level <= 0) {
                continue;
            }
            this.accumulator.offer(x, y + lift, z, (float) level);
        }
        int count = this.accumulator.finish(out);
        this.snapshotCount = this.accumulator.copyWorldSources(this.snapshot);
        this.snapshotWorld = world;
        gatherLastSources = count;
        if (count > gatherMaxSources) {
            gatherMaxSources = count;
        }
        if (count > 0 && !gatherFirstPrinted) {
            gatherFirstPrinted = true;
            // In-run, once: a leg reads this without depending on shutdown-time log capture.
            System.out.println("[Facet] FACET_GATHER_FIRST count=" + count
                    + " snapshot=" + this.snapshotCount);
        }
        return count;
    }

    // The group-3 policy cache: the gather runs every frame, and re-parsing the
    // modpack override lists per frame would tax the frame for a config file's
    // sake. The cache key is the toggle set plus the two lists themselves
    // (List.equals is content equality), so a settings edit rebuilds the policy
    // on the next read and nothing else does. Static because the policy is a
    // pure function of the config, and two readers share it: this gather and
    // the shader frame feeder's held-light values (issue #1752) - one cache,
    // so the two can never value a stack under different policies. Render
    // thread only, like the rest of this service's state.
    private static DynamicLightPolicy cachedPolicy;
    private static int cachedPolicyKey;

    /**
     * {@return the dynamic-light policy the current config describes: the
     * category toggles and the modpack item / entity override lists, parsed
     * once and cached until the config values change}.
     */
    public static DynamicLightPolicy currentPolicy() {
        org.soutalab.facet.forge.ui.FacetConfig.LightingSettings lighting =
                org.soutalab.facet.FacetMod.options().lighting;
        int key = java.util.Objects.hash(lighting.dynamicLightOwnHand, lighting.dynamicLightOtherPlayers,
                lighting.dynamicLightDroppedItems, lighting.dynamicLightMobs, lighting.dynamicLightBurning,
                lighting.dynamicLightItemOverrides, lighting.dynamicLightEntityOverrides);
        if (cachedPolicy == null || key != cachedPolicyKey) {
            cachedPolicy = DynamicLightPolicy.of(lighting.dynamicLightOwnHand,
                    lighting.dynamicLightOtherPlayers, lighting.dynamicLightDroppedItems,
                    lighting.dynamicLightMobs, lighting.dynamicLightBurning,
                    lighting.dynamicLightItemOverrides, lighting.dynamicLightEntityOverrides);
            cachedPolicyKey = key;
        }
        return cachedPolicy;
    }

    /** The group-3 category an entity's sources belong to. */
    static DynamicLightPolicy.Category categoryOf(Entity entity, Entity localPlayer) {
        if (entity instanceof EntityItem) {
            return DynamicLightPolicy.Category.DROPPED_ITEMS;
        }
        if (localPlayer != null && entity == localPlayer) {
            return DynamicLightPolicy.Category.OWN_HAND;
        }
        if (entity instanceof EntityPlayer) {
            return DynamicLightPolicy.Category.OTHER_PLAYERS;
        }
        return DynamicLightPolicy.Category.MOBS;
    }

    /** {@return the light level a single entity contributes as a source, or 0 when it is not one}. */
    static int lightLevel(Entity entity) {
        return lightLevel(entity, DynamicLightPolicy.allEnabled(), null, 0.0F);
    }

    /** The group-3 form of {@link #lightLevel(Entity)}, without render partial ticks. */
    static int lightLevel(Entity entity, DynamicLightPolicy policy, Entity localPlayer) {
        return lightLevel(entity, policy, localPlayer, 0.0F);
    }

    /**
     * The group-3 form of {@link #lightLevel(Entity)}: a burning entity is a
     * source only while the burning category is on (it may still glow through
     * another rule when it is off), a modpack entity override wins over the
     * built-in rules for its entity, and every remaining rule is gated by the
     * entity's category toggle. The group-2 intrinsic and carried rules run
     * inside the same gates, so a category or override decision covers them too.
     */
    static int lightLevel(Entity entity, DynamicLightPolicy policy, Entity localPlayer,
                          float partialTicks) {
        DynamicLightPolicy.Category category = categoryOf(entity, localPlayer);
        int override = policy.entityOverride(entityKey(entity));
        if (override == 0) {
            // A level-0 override suppresses the entity as a source entirely,
            // burning included: it is the modpack's explicit "never glow".
            return 0;
        }
        if (override > 0 && policy.isEnabled(category)) {
            return override;
        }
        if (entity.isBurning() && policy.isEnabled(DynamicLightPolicy.Category.BURNING)) {
            return 15;
        }
        if (override > 0) {
            return 0;
        }
        if (!policy.isEnabled(category)) {
            return 0;
        }
        // The intrinsic level joins the carried maximum instead of
        // pre-empting it, so the brighter of the two real sources at
        // the same position wins: a size-1 magma cube (intrinsic 3)
        // wearing a lit pumpkin sheds 15, and a swelling creeper
        // holding a torch sheds the torch's level until its flash
        // passes it.
        int level = intrinsicLight(entity, partialTicks);
        if (entity instanceof EntityItemFrame) {
            level = Math.max(level,
                    stackLight(((EntityItemFrame) entity).getDisplayedItem(), policy));
        } else if (entity instanceof EntityItem) {
            level = Math.max(level, stackLight(((EntityItem) entity).getItem(), policy));
        } else if (entity instanceof EntityLivingBase) {
            EntityLivingBase living = (EntityLivingBase) entity;
            level = Math.max(level, stackLight(living.getHeldItemMainhand(), policy));
            level = Math.max(level, stackLight(living.getHeldItemOffhand(), policy));
            // A glowing block worn on the head (a jack o'lantern, a lit lamp) rides at eye
            // height, and Baubles slots are worn too; both count like a held stack.
            level = Math.max(level, stackLight(living.getItemStackFromSlot(EntityEquipmentSlot.HEAD), policy));
            level = Math.max(level, BaublesDynamicLightCompat.baublesLight(living, policy));
        }
        return level;
    }

    /**
     * {@return the light an entity gives off by its own nature, before anything it carries} -
     * the group 2 additions of issue #1752. Levels follow the vanilla light of the closest
     * related block or item where one exists.
     */
    static int intrinsicLight(Entity entity, float partialTicks) {
        if (entity instanceof EntityCreeper) {
            EntityCreeper creeper = (EntityCreeper) entity;
            if (creeper.hasIgnited()) {
                return 10;
            }
            // A creeper swelling up to explode flashes brighter and brighter; the light
            // follows the same flash intensity the renderer uses for the white overlay.
            if (creeper.getCreeperState() == 1) {
                return swellingCreeperLight(creeper.getCreeperFlashIntensity(partialTicks));
            }
            return 0;
        }
        if (entity instanceof EntityTNTPrimed) {
            return primedTntLight(((EntityTNTPrimed) entity).getFuse());
        }
        if (entity instanceof EntityBlaze) {
            return 15;
        }
        if (entity instanceof EntityMagmaCube) {
            return magmaCubeLight(((EntityMagmaCube) entity).getSlimeSize());
        }
        if (entity instanceof EntityEnderCrystal) {
            return 12;
        }
        if (entity instanceof EntitySpectralArrow) {
            return 10;
        }
        if (entity instanceof EntityFireworkRocket) {
            return 12;
        }
        if (entity instanceof EntityXPOrb) {
            return 6;
        }
        return 0;
    }

    /** {@return the light of a swelling creeper: its flash intensity scaled onto 1..15}. */
    static int swellingCreeperLight(float flashIntensity) {
        float clamped = Math.max(0.0F, Math.min(1.0F, flashIntensity));
        if (clamped <= 0.0F) {
            return 0;
        }
        return Math.max(1, Math.round(clamped * 15.0F));
    }

    /**
     * {@return the light of primed TNT: the burning fuse gives 8, and in the last 10 ticks -
     * where the renderer flashes the block white - it alternates up to 15 every two ticks}.
     */
    static int primedTntLight(int fuse) {
        if (fuse < 0) {
            return 0;
        }
        if (fuse > 10) {
            return 8;
        }
        return (fuse / 2) % 2 == 0 ? 15 : 8;
    }

    /** {@return the light of a magma cube: 3 per size step (1, 2, 4 in vanilla), capped at 15}. */
    static int magmaCubeLight(int size) {
        if (size <= 0) {
            return 0;
        }
        return Math.min(15, 3 * size);
    }

    /** The registry name an entity override names, or its class name when it has none. */
    static String entityKey(Entity entity) {
        net.minecraft.util.ResourceLocation key = EntityList.getKey(entity);
        if (key == null) {
            return entity.getClass().getSimpleName();
        }
        return key.toString();
    }

    /** {@return the light level of a held or dropped stack, from its block where it has one}. */
    public static int stackLight(ItemStack stack) {
        return stackLight(stack, DynamicLightPolicy.allEnabled());
    }

    /**
     * The group-3 form of {@link #stackLight(ItemStack)}: a modpack item
     * override (meta-specific first, then item-wide) wins over the built-in
     * rules, so a pack can both add glowing items and suppress built-in ones.
     * The result clamps to vanilla's 0..15 scale (issue #3071): a modded block
     * or fluid reporting emission past 15 - or below 0 - offers the clamped
     * level to every caller (the gather, the held-light uniform, Baubles, item
     * frames), the same clamp policy overrides already apply.
     */
    public static int stackLight(ItemStack stack, DynamicLightPolicy policy) {
        return Math.max(0, Math.min(DynamicLightPolicy.MAX_LEVEL,
                stackLightUnclamped(stack, policy)));
    }

    /** The stack-light rules before the 0..15 clamp {@link #stackLight} applies. */
    private static int stackLightUnclamped(ItemStack stack, DynamicLightPolicy policy) {
        if (stack == null || stack.isEmpty()) {
            return 0;
        }
        Item item = stack.getItem();
        if (item.getRegistryName() != null) {
            int override = policy.itemOverride(item.getRegistryName().toString(), stack.getMetadata());
            if (override >= 0) {
                return override;
            }
        }
        if (item == Items.LAVA_BUCKET) {
            return 15;
        }
        if (item == Items.BLAZE_ROD) {
            return 10;
        }
        if (item == Items.NETHER_STAR) {
            return 15;
        }
        if (item == Items.GLOWSTONE_DUST || item == Items.BLAZE_POWDER || item == Items.MAGMA_CREAM) {
            return 8;
        }
        int fluid = fluidLight(stack);
        if (fluid > 0) {
            return fluid;
        }
        Block block = Block.getBlockFromItem(item);
        if (block == null || block == Blocks.AIR) {
            return 0;
        }
        return blockStateFor(stack, block).getLightValue();
    }

    /**
     * {@return the block state a stack stands for: the metadata state for a block item, so
     * variants told apart by metadata keep their own light, and the default state otherwise}.
     * A block whose metadata mapping throws falls back to its default state rather than
     * taking the whole gather down with it.
     */
    static IBlockState blockStateFor(ItemStack stack, Block block) {
        if (stack.getItem() instanceof ItemBlock) {
            try {
                return block.getStateFromMeta(stack.getMetadata());
            } catch (RuntimeException ignored) {
                return block.getDefaultState();
            }
        }
        return block.getDefaultState();
    }

    /**
     * {@return the luminosity of the fluid a stack contains, or 0 when it contains none} -
     * a bucket of a hot modded fluid shines even though neither the bucket nor the fluid is a
     * block this service could name.
     */
    static int fluidLight(ItemStack stack) {
        try {
            FluidStack fluid = FluidUtil.getFluidContained(stack);
            if (fluid != null && fluid.getFluid() != null) {
                return fluid.getFluid().getLuminosity(fluid);
            }
        } catch (RuntimeException ignored) {
            // A container that refuses the query is not a light source.
        }
        return 0;
    }
}
