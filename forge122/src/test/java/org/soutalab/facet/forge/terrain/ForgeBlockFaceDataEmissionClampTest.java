package org.soutalab.facet.forge.terrain;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.init.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Issue #3071: the emission {@link ForgeBlockFaceData} captures per state stays on
 * vanilla's 0..15 scale, the {@link BlockFaceData#lightValue(int)} contract. A modded
 * block reporting more (or a negative value, which the byte store wraps to a large
 * positive) used to floor every corner-light sample at that raw value, so a corner's
 * block sum could reach 64+ and carry into the AO bits of the packed corner-light
 * field ({@code skySum | blockSum << 6 | ao << 12}, 6-bit sums max 60) - a
 * brighter-than-vanilla lamp rendering unlit with wrong AO.
 *
 * <p>The capture runs through the production {@code fillRow} itself (reflectively,
 * as it is private): an air-material state returns from {@code fillRow} immediately
 * after the smooth-lighting inputs - emission among them - are recorded, so the row
 * under test is exactly the capture seat and nothing downstream of it.
 */
class ForgeBlockFaceDataEmissionClampTest {

    @BeforeAll
    static void bootstrapRegistries() {
        Bootstrap.register();
    }

    /** The emission {@code fillRow} records for a state reporting {@code emission}. */
    private static int capturedEmission(int emission) throws ReflectiveOperationException {
        IBlockState state = new Block(Material.AIR) {
            @Override
            public int getLightValue(IBlockState state) {
                return emission;
            }
        }.getDefaultState();
        ForgeBlockFaceData.Tables tables = new ForgeBlockFaceData.Tables();
        tables.size = 1;
        tables.allocate();
        Method fillRow = ForgeBlockFaceData.class.getDeclaredMethod("fillRow",
                ForgeBlockFaceData.Tables.class, AtlasSpriteIndex.class, int.class,
                IBlockState.class,
                it.unimi.dsi.fastutil.floats.FloatList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.floats.FloatList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.bytes.ByteList.class,
                it.unimi.dsi.fastutil.bytes.ByteList.class,
                org.soutalab.facet.shader.block_rendering.BlockRenderingSettings.class);
        fillRow.setAccessible(true);
        // The sprite index and the row lists are only read past the air return, so
        // the capture seat under test never touches these nulls.
        fillRow.invoke(null, new Object[]{tables, null, 0, state,
                null, null, null, null, null, null, null, null});
        return tables.lightEmission[0] & 0xFF;
    }

    @Test
    void emissionAboveFifteenClampsToFifteen() throws ReflectiveOperationException {
        assertEquals(15, capturedEmission(16), "emission 16 clamps to 15");
        assertEquals(15, capturedEmission(255), "emission 255 clamps to 15");
        assertEquals(15, capturedEmission(256),
                "emission 256 clamps to 15 instead of wrapping the byte store to 0");
    }

    @Test
    void negativeEmissionClampsToZero() throws ReflectiveOperationException {
        assertEquals(0, capturedEmission(-1),
                "emission -1 clamps to 0 instead of wrapping the byte store to 255");
        assertEquals(0, capturedEmission(-16), "emission -16 clamps to 0");
    }

    @Test
    /** The AO light value {@code fillRow} records for a state reporting {@code ao}. */
    private static float capturedAo(float ao) throws ReflectiveOperationException {
        IBlockState state = new Block(Material.AIR) {
            @Override
            public float getAmbientOcclusionLightValue(IBlockState state) {
                return ao;
            }
        }.getDefaultState();
        ForgeBlockFaceData.Tables tables = new ForgeBlockFaceData.Tables();
        tables.size = 1;
        tables.allocate();
        Method fillRow = ForgeBlockFaceData.class.getDeclaredMethod("fillRow",
                ForgeBlockFaceData.Tables.class, AtlasSpriteIndex.class, int.class,
                IBlockState.class,
                it.unimi.dsi.fastutil.floats.FloatList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.floats.FloatList.class,
                it.unimi.dsi.fastutil.ints.IntList.class,
                it.unimi.dsi.fastutil.bytes.ByteList.class,
                it.unimi.dsi.fastutil.bytes.ByteList.class,
                org.soutalab.facet.shader.block_rendering.BlockRenderingSettings.class);
        fillRow.setAccessible(true);
        fillRow.invoke(null, new Object[]{tables, null, 0, state,
                null, null, null, null, null, null, null, null});
        return tables.aoValue[0];
    }

    @Test
    void aoLightValueIsSanitisedAtCapture() throws ReflectiveOperationException {
        assertEquals(1.0f, capturedAo(Float.NaN), 0.0f,
                "a NaN AO value falls back to unoccluded instead of blacking the corner");
        assertEquals(1.0f, capturedAo(2.0f), 0.0f, "an AO value above 1 clamps to 1");
        assertEquals(1.0f, capturedAo(Float.POSITIVE_INFINITY), 0.0f);
        assertEquals(0.0f, capturedAo(-0.5f), 0.0f, "a negative AO value clamps to 0");
        assertEquals(0.2f, capturedAo(0.2f), 0.0f, "vanilla's opaque value is unchanged");
        assertEquals(1.0f, capturedAo(1.0f), 0.0f);
    }

    @Test
    void inRangeEmissionIsCapturedUnchanged() throws ReflectiveOperationException {
        assertEquals(0, capturedEmission(0));
        assertEquals(7, capturedEmission(7));
        assertEquals(15, capturedEmission(15));
    }
}
