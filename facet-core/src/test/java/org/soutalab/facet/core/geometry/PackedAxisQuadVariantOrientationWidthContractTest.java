package org.soutalab.facet.core.geometry;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A {@link FaceVariants} class and an orientation are each three bits split
 * across the packed words. A value outside 0..7 has no seat in the record,
 * but the {@code with*} adders shifted it in unguarded: class 8 set the
 * orientation swap bit, orientation 8 set a V-extent bit, and a negative
 * value set bits across the extent and texture fields, freezing a different
 * face than the mesher described. They now refuse by name, as
 * {@link PackedAxisQuad#of} already does for every other field.
 */
class PackedAxisQuadVariantOrientationWidthContractTest {

    @Test
    void aClassOutsideItsThreeBitsIsRefusedByName() {
        int word1 = PackedAxisQuad.packWord1(1, 1, 5);
        for (int variantClass : new int[] {8, 16, -1, Integer.MIN_VALUE}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> PackedAxisQuad.withVariantClass(word1, variantClass),
                    "class " + variantClass);
            assertTrue(e.getMessage().contains("variantClass"), e.getMessage());
        }
    }

    @Test
    void anOrientationOutsideItsThreeBitsIsRefusedByName() {
        int word0 = PackedAxisQuad.packWord0(1, 2, 3, 1, false, 0, 0, 255);
        int word1 = PackedAxisQuad.packWord1(1, 1, 5);
        for (int orientation : new int[] {8, 64, -1, Integer.MIN_VALUE}) {
            IllegalArgumentException flips = assertThrows(IllegalArgumentException.class,
                    () -> PackedAxisQuad.withOrientationFlips(word0, orientation),
                    "flips " + orientation);
            assertTrue(flips.getMessage().contains("orientation"), flips.getMessage());
            IllegalArgumentException swap = assertThrows(IllegalArgumentException.class,
                    () -> PackedAxisQuad.withOrientationSwap(word1, orientation),
                    "swap " + orientation);
            assertTrue(swap.getMessage().contains("orientation"), swap.getMessage());
        }
    }

    @Test
    void everyInWidthClassAndOrientationStillPacksExactly() {
        for (int variantClass = 0; variantClass <= 7; variantClass++) {
            PackedAxisQuad quad = new PackedAxisQuad(
                    PackedAxisQuad.packWord0(16, 15, 14, 2, true, 4095, 4095, 255),
                    PackedAxisQuad.withVariantClass(PackedAxisQuad.packWord1(16, 16, 5), variantClass),
                    0xFFFF, 0xFF000000);
            assertEquals(variantClass, quad.variantClass());
            assertEquals(16, quad.extentU());
            assertEquals(16, quad.extentV());
            assertEquals(5, quad.textureIndex());
            assertEquals(0, quad.orientation(), "class bits never read as orientation");
        }
        for (int orientation = 0; orientation <= 7; orientation++) {
            PackedAxisQuad quad = new PackedAxisQuad(
                    PackedAxisQuad.withOrientationFlips(
                            PackedAxisQuad.packWord0(16, 15, 14, 2, true, 4095, 4095, 255), orientation),
                    PackedAxisQuad.withOrientationSwap(PackedAxisQuad.packWord1(16, 16, 5), orientation),
                    0xFFFF, 0xFF000000);
            assertEquals(orientation, quad.orientation());
            assertEquals(16, quad.extentU());
            assertEquals(16, quad.extentV());
            assertEquals(5, quad.textureIndex());
            assertEquals(0, quad.variantClass(), "orientation bits never read as class");
        }
    }
}
