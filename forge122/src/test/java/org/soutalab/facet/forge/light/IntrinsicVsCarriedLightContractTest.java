package org.soutalab.facet.forge.light;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.entity.monster.EntityMagmaCube;
import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.item.ItemStack;
import net.minecraft.util.EnumHand;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Dynamic-light level contract: an entity's intrinsic level and the level of
 * what it carries are both sources at the same position, so the brighter
 * wins. Returning the intrinsic level first shed only a small magma cube's
 * 3 (or a swelling creeper's flash) even while it held a torch.
 */
final class IntrinsicVsCarriedLightContractTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    @Test
    void brighterCarriedStackBeatsIntrinsicLevel() {
        EntityMagmaCube cube = new EntityMagmaCube(null);
        assertEquals(3, MinecraftDynamicLightService.lightLevel(cube),
                "a size-1 magma cube is a level-3 source empty-handed");
        cube.setHeldItem(EnumHand.MAIN_HAND, new ItemStack(Blocks.TORCH));
        assertEquals(14, MinecraftDynamicLightService.lightLevel(cube),
                "the held torch (14) is brighter than the intrinsic 3 and must win");
    }

    @Test
    void intrinsicLevelStillWinsOverDimmerCarriedStack() {
        EntityMagmaCube cube = new EntityMagmaCube(null);
        cube.setHeldItem(EnumHand.MAIN_HAND, new ItemStack(Blocks.STONE));
        assertEquals(3, MinecraftDynamicLightService.lightLevel(cube),
                "a non-glowing carried stack does not dim the intrinsic level");
    }
}
