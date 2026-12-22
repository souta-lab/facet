package org.soutalab.facet.forge.light;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.item.EntityFireworkRocket;
import net.minecraft.entity.item.EntityItemFrame;
import net.minecraft.entity.item.EntityTNTPrimed;
import net.minecraft.entity.item.EntityXPOrb;
import net.minecraft.entity.monster.EntityBlaze;
import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.entity.monster.EntityZombie;
import net.minecraft.entity.projectile.EntitySpectralArrow;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.inventory.EntityEquipmentSlot;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import net.minecraftforge.common.capabilities.Capability;
import net.minecraftforge.common.capabilities.ICapabilityProvider;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidUtil;
import net.minecraftforge.fluids.capability.CapabilityFluidHandler;
import net.minecraftforge.fluids.capability.FluidTankProperties;
import net.minecraftforge.fluids.capability.IFluidHandlerItem;
import net.minecraftforge.fluids.capability.IFluidTankProperties;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import javax.annotation.Nullable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Issue #1752 group 2 contract: the widened dynamic-light source list. These tests execute
 * the production {@link MinecraftDynamicLightService#stackLight} and
 * {@link MinecraftDynamicLightService#lightLevel} against real vanilla stacks and entities
 * (constructed world-less; the level rules only read data-manager state and stack contents),
 * and judge by the returned levels.
 */
class DynamicLightGroup2ContractTest {

    /**
     * A non-bucket fluid container carrying a fixed fluid, standing in for a modded tank.
     * Forge 1.12.2 exposes item fluid storage through the fluid-handler capability
     * (the old {@code IFluidContainerItem} interface no longer exists in this Forge), so
     * the container answers {@link FluidUtil#getFluidContained} through an
     * {@link IFluidHandlerItem} capability provider attached in
     * {@link Item#initCapabilities}. The fluid lives on the item itself, so the provider
     * rebuilt for a copied stack (FluidUtil queries a copy) reports the same contents.
     * {@code FluidUtil.getFluidContained} itself never reads the tank properties: it
     * asks the handler to {@code drain(Integer.MAX_VALUE, false)}, so the handler's
     * drain methods below are the part of the contract that carries the contents.
     */
    private static final class TestFluidContainer extends Item {
        private final FluidStack contained;

        TestFluidContainer(FluidStack contained) {
            this.contained = contained;
        }

        @Override
        public ICapabilityProvider initCapabilities(ItemStack stack, NBTTagCompound nbt) {
            IFluidHandlerItem handler = new IFluidHandlerItem() {
                @Override
                public ItemStack getContainer() {
                    return stack;
                }

                @Override
                public IFluidTankProperties[] getTankProperties() {
                    return new IFluidTankProperties[]{
                            new FluidTankProperties(contained == null ? null : contained.copy(), 1000)};
                }

                @Override
                public int fill(FluidStack resource, boolean doFill) {
                    return 0;
                }

                @Override
                public FluidStack drain(FluidStack resource, boolean doDrain) {
                    if (contained == null || resource == null || !resource.isFluidEqual(contained)) {
                        return null;
                    }
                    return drain(resource.amount, doDrain);
                }

                @Override
                public FluidStack drain(int maxDrain, boolean doDrain) {
                    if (contained == null || maxDrain <= 0) {
                        return null;
                    }
                    FluidStack drained = contained.copy();
                    drained.amount = Math.min(maxDrain, contained.amount);
                    return drained;
                }
            };
            return new ICapabilityProvider() {
                @Override
                public boolean hasCapability(Capability<?> capability, @Nullable EnumFacing facing) {
                    return capability == CapabilityFluidHandler.FLUID_HANDLER_ITEM_CAPABILITY;
                }

                @Nullable
                @Override
                @SuppressWarnings("unchecked")
                public <T> T getCapability(Capability<T> capability, @Nullable EnumFacing facing) {
                    // No Capability.cast here: the capability field is only injected while
                    // FML is running, and this provider must answer the same comparison
                    // FluidUtil makes whether or not injection has happened.
                    return hasCapability(capability, facing) ? (T) handler : null;
                }
            };
        }
    }

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /**
     * Writes {@code stack} into the frame's displayed-item data entry, identified by the
     * entry whose current value is an {@link ItemStack} (the frame's other entry is its
     * rotation, an Integer), without going through the world-touching notification path.
     */
    @SuppressWarnings("unchecked")
    private static void setDisplayedItem(EntityItemFrame frame, ItemStack stack) {
        for (Field field : EntityItemFrame.class.getDeclaredFields()) {
            if (!net.minecraft.network.datasync.DataParameter.class.isAssignableFrom(field.getType())) {
                continue;
            }
            field.setAccessible(true);
            net.minecraft.network.datasync.DataParameter<?> parameter;
            try {
                parameter = (net.minecraft.network.datasync.DataParameter<?>) field.get(null);
            } catch (IllegalAccessException e) {
                throw new AssertionError("cannot read EntityItemFrame data parameters", e);
            }
            if (frame.getDataManager().get(parameter) instanceof ItemStack) {
                frame.getDataManager().set(
                        (net.minecraft.network.datasync.DataParameter<ItemStack>) parameter,
                        stack.copy());
                return;
            }
        }
        throw new AssertionError("EntityItemFrame has no ItemStack data parameter");
    }

    @Test
    void namedGlowingItemsShine() {
        assertEquals(15, MinecraftDynamicLightService.stackLight(new ItemStack(Items.LAVA_BUCKET)));
        assertEquals(10, MinecraftDynamicLightService.stackLight(new ItemStack(Items.BLAZE_ROD)));
        assertEquals(15, MinecraftDynamicLightService.stackLight(new ItemStack(Items.NETHER_STAR)));
        assertEquals(8, MinecraftDynamicLightService.stackLight(new ItemStack(Items.GLOWSTONE_DUST)));
        assertEquals(8, MinecraftDynamicLightService.stackLight(new ItemStack(Items.BLAZE_POWDER)));
        assertEquals(8, MinecraftDynamicLightService.stackLight(new ItemStack(Items.MAGMA_CREAM)));
        assertEquals(0, MinecraftDynamicLightService.stackLight(new ItemStack(Items.STICK)));
        assertEquals(0, MinecraftDynamicLightService.stackLight(ItemStack.EMPTY));
    }

    @Test
    void blockItemsUseTheirMetadataState() {
        // Wool's metadata tells colours apart but every colour shares the block's (zero)
        // light; the point of the contract is that the state is resolved through the
        // stack's metadata rather than the default state, which the sea lantern / lamp
        // pair below pins from the other side: a glowing block keeps its light at any meta.
        ItemStack lantern = new ItemStack(Blocks.SEA_LANTERN, 1, 3);
        assertEquals(15, MinecraftDynamicLightService.stackLight(lantern),
                "a block item resolves its light through its metadata state");
        assertEquals(Blocks.SEA_LANTERN.getStateFromMeta(3),
                MinecraftDynamicLightService.blockStateFor(lantern, Blocks.SEA_LANTERN));
        ItemStack wool = new ItemStack(Blocks.WOOL, 1, 14);
        assertEquals(Blocks.WOOL.getStateFromMeta(14),
                MinecraftDynamicLightService.blockStateFor(wool, Blocks.WOOL),
                "metadata variants resolve to their own state, not the default state");
        assertTrue(MinecraftDynamicLightService.blockStateFor(wool, Blocks.WOOL)
                        != Blocks.WOOL.getDefaultState(),
                "the metadata state of a coloured variant differs from the default state");
    }

    @Test
    void fluidContainersShineAtTheFluidsLuminosity() {
        Fluid hot = new Fluid("facet_test_hot", new net.minecraft.util.ResourceLocation("minecraft", "water"),
                new net.minecraft.util.ResourceLocation("minecraft", "water")).setLuminosity(13);
        // FluidStack refuses unregistered fluids, so the test fluid enters the registry first.
        if (!FluidRegistry.isFluidRegistered(hot)) {
            FluidRegistry.registerFluid(hot);
        }
        ItemStack tank = new ItemStack(new TestFluidContainer(new FluidStack(hot, 1000)));
        assertEquals(13, MinecraftDynamicLightService.stackLight(tank),
                "a stack holding a luminous fluid shines at the fluid's luminosity");
        assertEquals(0, MinecraftDynamicLightService.stackLight(new ItemStack(Items.WATER_BUCKET)),
                "a bucket of a non-luminous fluid gives no light");
        assertEquals(0, MinecraftDynamicLightService.stackLight(new ItemStack(Items.MILK_BUCKET)),
                "a milk bucket contains no Forge fluid and gives no light");
    }

    /** A modded block whose state reports the given emission, on or off vanilla's scale. */
    private static ItemStack blockStackWithEmission(int emission) {
        Block block = new Block(Material.ROCK) {
            @Override
            public int getLightValue(IBlockState state) {
                return emission;
            }
        };
        return new ItemStack(new ItemBlock(block));
    }

    @Test
    void stackLightClampsBlockEmissionToVanillasScale() {
        // Issue #3071: a modded block reporting emission past 15 (or below 0) must
        // offer the clamped level, the scale the gather radius and the held-light
        // uniform contract on - the same clamp policy overrides already apply.
        assertEquals(15, MinecraftDynamicLightService.stackLight(blockStackWithEmission(16)),
                "emission 16 clamps to 15");
        assertEquals(15, MinecraftDynamicLightService.stackLight(blockStackWithEmission(255)),
                "emission 255 clamps to 15");
        assertEquals(0, MinecraftDynamicLightService.stackLight(blockStackWithEmission(-3)),
                "negative emission clamps to 0");
        assertEquals(14, MinecraftDynamicLightService.stackLight(blockStackWithEmission(14)),
                "an in-range emission is unchanged");
        assertEquals(0, MinecraftDynamicLightService.stackLight(blockStackWithEmission(0)),
                "a dark block stays dark");
    }

    @Test
    void stackLightClampsFluidLuminosityToVanillasScale() {
        Fluid overbright = new Fluid("facet_test_overbright",
                new net.minecraft.util.ResourceLocation("minecraft", "water"),
                new net.minecraft.util.ResourceLocation("minecraft", "water")).setLuminosity(20);
        if (!FluidRegistry.isFluidRegistered(overbright)) {
            FluidRegistry.registerFluid(overbright);
        }
        ItemStack tank = new ItemStack(new TestFluidContainer(new FluidStack(overbright, 1000)));
        assertEquals(15, MinecraftDynamicLightService.stackLight(tank),
                "a fluid luminosity past 15 clamps to 15");

        Fluid negative = new Fluid("facet_test_negative_luminosity",
                new net.minecraft.util.ResourceLocation("minecraft", "water"),
                new net.minecraft.util.ResourceLocation("minecraft", "water")).setLuminosity(-5);
        if (!FluidRegistry.isFluidRegistered(negative)) {
            FluidRegistry.registerFluid(negative);
        }
        ItemStack darkTank = new ItemStack(new TestFluidContainer(new FluidStack(negative, 1000)));
        assertEquals(0, MinecraftDynamicLightService.stackLight(darkTank),
                "a negative fluid luminosity gives no light");
    }

    @Test
    void pureLevelRulesAreBounded() {
        assertEquals(0, MinecraftDynamicLightService.swellingCreeperLight(0.0F));
        assertEquals(15, MinecraftDynamicLightService.swellingCreeperLight(1.0F));
        assertEquals(15, MinecraftDynamicLightService.swellingCreeperLight(2.0F),
                "flash intensity is clamped to the 0..15 light range");
        assertTrue(MinecraftDynamicLightService.swellingCreeperLight(0.5F) >= 1,
                "a swelling creeper mid-flash gives some light");

        assertEquals(0, MinecraftDynamicLightService.primedTntLight(-1));
        assertEquals(8, MinecraftDynamicLightService.primedTntLight(80),
                "a freshly primed TNT glows from its burning fuse");
        boolean flashes = MinecraftDynamicLightService.primedTntLight(8) == 15
                || MinecraftDynamicLightService.primedTntLight(6) == 15;
        assertTrue(flashes, "primed TNT flashes up to 15 in its last ticks");

        assertEquals(3, MinecraftDynamicLightService.magmaCubeLight(1));
        assertEquals(6, MinecraftDynamicLightService.magmaCubeLight(2));
        assertEquals(12, MinecraftDynamicLightService.magmaCubeLight(4));
        assertEquals(15, MinecraftDynamicLightService.magmaCubeLight(100),
                "magma cube light is capped at 15");
    }

    @Test
    void intrinsicEntitySourcesShine() {
        assertEquals(15, MinecraftDynamicLightService.lightLevel(new EntityBlaze(null)),
                "a blaze is a level-15 source");
        assertEquals(8, MinecraftDynamicLightService.lightLevel(new EntityTNTPrimed(null)),
                "freshly primed TNT (fuse 80) glows at its fuse level");
        assertEquals(6, MinecraftDynamicLightService.lightLevel(new EntityXPOrb(null, 0, 0, 0, 5)),
                "an XP orb is a level-6 source");
        assertEquals(12, MinecraftDynamicLightService.lightLevel(new EntityFireworkRocket(null)),
                "a firework rocket in flight is a level-12 source");
        assertEquals(10, MinecraftDynamicLightService.lightLevel(new EntitySpectralArrow(null)),
                "a spectral arrow is a level-10 source");
        assertEquals(3, MinecraftDynamicLightService.lightLevel(new EntityMagmaCube(null)),
                "a size-1 magma cube is a level-3 source");
    }

    @Test
    void intrinsicLightDoesNotMaskABrighterCarriedStack() {
        EntityMagmaCube cube = new EntityMagmaCube(null);
        assertEquals(3, MinecraftDynamicLightService.lightLevel(cube),
                "a size-1 magma cube is a level-3 source on its own");
        cube.setItemStackToSlot(EntityEquipmentSlot.HEAD, new ItemStack(Blocks.LIT_PUMPKIN));
        assertEquals(15, MinecraftDynamicLightService.lightLevel(cube),
                "a brighter worn stack wins over the intrinsic level, not under it");
    }

    @Test
    void itemFrameShinesAtItsDisplayedStack() {
        EntityItemFrame frame = new EntityItemFrame(null, new BlockPos(0, 0, 0), EnumFacing.NORTH);
        assertEquals(0, MinecraftDynamicLightService.lightLevel(frame),
                "an empty item frame gives no light");
        // setDisplayedItem's change notification touches the frame's world, which this
        // world-less frame does not have, so the displayed stack is arranged directly in
        // the data manager entry getDisplayedItem() reads.
        setDisplayedItem(frame, new ItemStack(Blocks.GLOWSTONE));
        assertEquals(15, MinecraftDynamicLightService.lightLevel(frame),
                "an item frame displaying a glowing block shines at that block's light");
    }

    @Test
    void headWornGlowingBlockShines() {
        EntityZombie zombie = new EntityZombie(null);
        assertEquals(0, MinecraftDynamicLightService.lightLevel(zombie),
                "an empty-handed, bare-headed living entity gives no light");
        zombie.setItemStackToSlot(EntityEquipmentSlot.HEAD, new ItemStack(Blocks.LIT_PUMPKIN));
        assertEquals(15, MinecraftDynamicLightService.lightLevel(zombie),
                "a glowing block worn on the head counts like a held stack");
    }

    @Test
    void entityOverrideZeroSuppressesEvenABurningEntity() {
        EntityZombie zombie = new EntityZombie(null);
        zombie.setFire(10);
        assertEquals(15, MinecraftDynamicLightService.lightLevel(zombie),
                "a burning entity is a level-15 source with no override");
        DynamicLightPolicy suppressed = DynamicLightPolicy.of(
                true, true, true, true, true,
                java.util.List.of(), java.util.List.of("minecraft:zombie=0"));
        assertEquals(0, MinecraftDynamicLightService.lightLevel(zombie, suppressed, null),
                "a level-0 entity override suppresses the source, burning included");
        DynamicLightPolicy mobsOff = DynamicLightPolicy.of(
                true, true, true, false, true,
                java.util.List.of(), java.util.List.of());
        assertEquals(15, MinecraftDynamicLightService.lightLevel(zombie, mobsOff, null),
                "the burning category stays independent of the mobs toggle");
    }

    @Test
    void baublesAbsentMeansNoBaublesLight() {
        EntityZombie zombie = new EntityZombie(null);
        assertEquals(0, BaublesDynamicLightCompat.baublesLight(zombie, DynamicLightPolicy.allEnabled()),
                "without the Baubles mod installed the reflective lookup answers 0");
    }

    /**
     * Stand-in for a Baubles item handler: the compat resolves {@code getSlots} and
     * {@code getStackInSlot(int)} on the returned object's own class, so any object with
     * those public methods is a handler to it.
     */
    public static final class FakeBaublesHandler {
        private final ItemStack[] slots;

        FakeBaublesHandler(ItemStack... slots) {
            this.slots = slots;
        }

        public int getSlots() {
            return this.slots.length;
        }

        public ItemStack getStackInSlot(int slot) {
            return this.slots[slot];
        }
    }

    /** The handler {@link #fakeBaublesHandler} answers; set per test, cleared after. */
    private static FakeBaublesHandler installedHandler;

    /** Stand-in for {@code baubles.api.BaublesApi.getBaublesHandler(EntityLivingBase)}. */
    public static Object fakeBaublesHandler(net.minecraft.entity.EntityLivingBase living) {
        return installedHandler;
    }

    /** The Bubbles fork's API shape: the entry point widened to any living entity. */
    public static final class FakeBubblesApi {
        public static Object getBaublesHandler(net.minecraft.entity.EntityLivingBase living) {
            return installedHandler;
        }
    }

    /** Azanor Baubles' API shape: the entry point takes a player and nothing else. */
    public static final class FakeBaublesApi {
        static int calls;

        public static Object getBaublesHandler(net.minecraft.entity.player.EntityPlayer player) {
            calls++;
            return installedHandler;
        }
    }

    /** An API carrying both shapes; the widened one must win. */
    public static final class FakeBothShapesApi {
        public static Object getBaublesHandler(net.minecraft.entity.EntityLivingBase living) {
            return installedHandler;
        }

        public static Object getBaublesHandler(net.minecraft.entity.player.EntityPlayer player) {
            return installedHandler;
        }
    }

    /** An API with no Baubles entry point at all. */
    public static final class FakeNoBaublesApi {
    }

    /**
     * A player shell for the player-only entry point: {@code EntityPlayer}'s real
     * constructor needs a live world, and the compat only type-checks the player and
     * hands it to the API, so an uninitialised instance (see
     * {@link org.soutalab.facet.vulkan.TestInstances}) is the whole fixture.
     */
    public static final class TestPlayer extends net.minecraft.entity.player.EntityPlayer {
        private TestPlayer() {
            super(null, null);
        }

        @Override
        public boolean isSpectator() {
            return false;
        }

        @Override
        public boolean isCreative() {
            return false;
        }
    }

    private static Field compatField(String name) throws ReflectiveOperationException {
        Field field = BaublesDynamicLightCompat.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    /**
     * Runs {@code body} with the compat's resolved Baubles handles pointing at the stand-in
     * above (Baubles itself is not on the test classpath), then restores the unresolved state
     * so {@link #baublesAbsentMeansNoBaublesLight} still exercises the absent path.
     */
    private static void withFakeBaubles(FakeBaublesHandler handler, Runnable body) throws Exception {
        withFakeBaubles(handler, DynamicLightGroup2ContractTest.class.getMethod(
                "fakeBaublesHandler", net.minecraft.entity.EntityLivingBase.class), body);
    }

    /** As above, with {@code entryPoint} as the resolved {@code getBaublesHandler}. */
    private static void withFakeBaubles(FakeBaublesHandler handler, Method entryPoint,
                                        Runnable body) throws Exception {
        Field resolution = compatField("resolution");
        Field getBaublesHandler = compatField("getBaublesHandler");
        Field getSlots = compatField("getSlots");
        Field getStackInSlot = compatField("getStackInSlot");
        Object savedResolution = resolution.get(null);
        Object savedHandler = getBaublesHandler.get(null);
        Object savedSlots = getSlots.get(null);
        Object savedStack = getStackInSlot.get(null);
        try {
            installedHandler = handler;
            resolution.set(null, 1);
            getBaublesHandler.set(null, entryPoint);
            getSlots.set(null, null);
            getStackInSlot.set(null, null);
            body.run();
        } finally {
            installedHandler = null;
            resolution.set(null, savedResolution);
            getBaublesHandler.set(null, savedHandler);
            getSlots.set(null, savedSlots);
            getStackInSlot.set(null, savedStack);
        }
    }

    /**
     * Issue #1752 group 3 contract on the Baubles path: an item override "wins over the
     * built-in rules for that stack" (FacetConfig.LightingSettings.dynamicLightItemOverrides)
     * and the carried rules run "inside the same gates, so a category or override decision
     * covers them too" (MinecraftDynamicLightService.lightLevel). Executes the production
     * lightLevel -> BaublesDynamicLightCompat.baublesLight -> stackLight path with a worn
     * stack and judges by the returned level: a level-0 override suppresses a worn torch and
     * a positive override lights a worn non-glowing item, exactly as for a held stack.
     */
    @Test
    void baublesWornStacksHonourItemOverrides() throws Exception {
        DynamicLightPolicy torchOff = DynamicLightPolicy.of(true, true, true, true, true,
                java.util.List.of("minecraft:torch=0"), java.util.List.of());
        DynamicLightPolicy stickGlows = DynamicLightPolicy.of(true, true, true, true, true,
                java.util.List.of("minecraft:stick=9"), java.util.List.of());

        EntityZombie holding = new EntityZombie(null);
        holding.setHeldItem(net.minecraft.util.EnumHand.MAIN_HAND, new ItemStack(Blocks.TORCH));
        assertEquals(0, MinecraftDynamicLightService.lightLevel(holding, torchOff, null),
                "reference: the override already suppresses a held torch");

        withFakeBaubles(new FakeBaublesHandler(new ItemStack(Blocks.TORCH)), () -> {
            EntityZombie wearing = new EntityZombie(null);
            assertEquals(14, MinecraftDynamicLightService.lightLevel(wearing),
                    "a torch worn in a Baubles slot shines at its block light with no override");
            assertEquals(0, MinecraftDynamicLightService.lightLevel(wearing, torchOff, null),
                    "a level-0 item override suppresses a Baubles-worn torch like a held one");
        });

        withFakeBaubles(new FakeBaublesHandler(ItemStack.EMPTY, new ItemStack(Items.STICK)), () -> {
            EntityZombie wearing = new EntityZombie(null);
            assertEquals(0, MinecraftDynamicLightService.lightLevel(wearing),
                    "a worn stick gives no light with no override");
            assertEquals(9, MinecraftDynamicLightService.lightLevel(wearing, stickGlows, null),
                    "a positive item override lights a Baubles-worn stack like a held one");
        });
    }

    /**
     * The reflective entry-point lookup must accept both API shapes Baubles ships in.
     * Azanor's Baubles 1.5.2 declares only {@code getBaublesHandler(EntityPlayer)}; the
     * Bubbles fork widens it to {@code EntityLivingBase}. Resolving only the widened
     * shape made resolution fail with the original mod installed, so Baubles-worn light
     * was always 0 - and a fake-handler test that never exercises the lookup cannot
     * see that, which is how it shipped.
     */
    @Test
    void baublesHandlerLookupAcceptsBothApiShapes() throws Exception {
        assertEquals(net.minecraft.entity.EntityLivingBase.class,
                BaublesDynamicLightCompat.lookupGetBaublesHandler(FakeBubblesApi.class)
                        .getParameterTypes()[0],
                "the Bubbles fork's widened entry point resolves");
        assertEquals(net.minecraft.entity.player.EntityPlayer.class,
                BaublesDynamicLightCompat.lookupGetBaublesHandler(FakeBaublesApi.class)
                        .getParameterTypes()[0],
                "Azanor Baubles' player-only entry point resolves as the fallback");
        assertEquals(net.minecraft.entity.EntityLivingBase.class,
                BaublesDynamicLightCompat.lookupGetBaublesHandler(FakeBothShapesApi.class)
                        .getParameterTypes()[0],
                "with both shapes present the widened one wins");
        assertThrows(NoSuchMethodException.class,
                () -> BaublesDynamicLightCompat.lookupGetBaublesHandler(FakeNoBaublesApi.class),
                "an API with neither shape stays unresolvable, so the answer is 0");
    }

    /**
     * With the player-only entry point resolved, a player wearing a glowing stack
     * lights up, and a non-player is answered 0 without the entry point ever being
     * invoked with an argument it cannot accept.
     */
    @Test
    void baublesPlayerOnlyApiLightsPlayersAndSkipsOtherLiving() throws Exception {
        Method entryPoint = BaublesDynamicLightCompat.lookupGetBaublesHandler(FakeBaublesApi.class);
        TestPlayer player = org.soutalab.facet.vulkan.TestInstances.allocate(TestPlayer.class);
        FakeBaublesApi.calls = 0;
        withFakeBaubles(new FakeBaublesHandler(new ItemStack(Blocks.TORCH)), entryPoint, () -> {
            assertEquals(0, BaublesDynamicLightCompat.baublesLight(
                            new EntityZombie(null), DynamicLightPolicy.allEnabled()),
                    "a non-player has no Baubles slots the player-only API can see");
            assertEquals(0, FakeBaublesApi.calls,
                    "the player-only entry point is never invoked for a non-player");
            assertEquals(14, BaublesDynamicLightCompat.baublesLight(
                            player, DynamicLightPolicy.allEnabled()),
                    "a torch worn in a Baubles slot lights its player through the "
                            + "player-only entry point");
            assertEquals(1, FakeBaublesApi.calls,
                    "the player-only entry point is invoked once for the player");
        });
    }
}
