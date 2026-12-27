package org.soutalab.facet.shader.texture.mipmap;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A {@link PixelImage} is a flat pixel table sized by its declared
 * dimensions. A dimension pair whose product overflows {@code int} froze a
 * table smaller than the dimensions claim (65536x65536 wrapped to a
 * zero-length table), and the flat {@code y * width + x} index wrapped an
 * out-of-range coordinate into a neighbouring row: {@code (width, 0)} read
 * or wrote the first pixel of the next row instead of failing. Both now
 * refuse by name where the table is built and where it is indexed.
 */
class PixelImageBoundsContractTest {

    @Test
    void dimensionsWhosePixelCountOverflowsAreRefusedByName() {
        for (int[] dims : new int[][] {{65536, 65536}, {100000, 100000}, {Integer.MAX_VALUE, 2}}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> new PixelImage(dims[0], dims[1], false),
                    dims[0] + "x" + dims[1]);
            assertTrue(e.getMessage().contains(dims[0] + "x" + dims[1]), e.getMessage());
        }
    }

    @Test
    void aCoordinateOutsideTheImageIsRefusedInsteadOfWrappingRows() {
        PixelImage image = new PixelImage(2, 2, false);
        image.setPixelRGBA(0, 0, 11);
        image.setPixelRGBA(1, 0, 12);
        image.setPixelRGBA(0, 1, 21);
        image.setPixelRGBA(1, 1, 22);
        for (int[] coord : new int[][] {{2, 0}, {-1, 1}, {0, 2}, {1, -1}, {2, 2}}) {
            IllegalArgumentException read = assertThrows(IllegalArgumentException.class,
                    () -> image.getPixelRGBA(coord[0], coord[1]),
                    "read (" + coord[0] + ", " + coord[1] + ")");
            assertTrue(read.getMessage().contains("2x2"), read.getMessage());
            assertThrows(IllegalArgumentException.class,
                    () -> image.setPixelRGBA(coord[0], coord[1], 99),
                    "write (" + coord[0] + ", " + coord[1] + ")");
        }
        // The refused writes landed nowhere: every declared pixel is intact.
        assertEquals(11, image.getPixelRGBA(0, 0));
        assertEquals(12, image.getPixelRGBA(1, 0));
        assertEquals(21, image.getPixelRGBA(0, 1));
        assertEquals(22, image.getPixelRGBA(1, 1));
    }

    @Test
    void inBoundsPixelsAndMipGenerationStillWorkExactly() {
        PixelImage image = new PixelImage(4, 2, true);
        for (int y = 0; y < 2; y++) {
            for (int x = 0; x < 4; x++) {
                image.setPixelRGBA(x, y, PixelImage.combine(255, x, y, x + y));
            }
        }
        assertEquals(4, image.getWidth());
        assertEquals(2, image.getHeight());
        assertEquals(PixelImage.combine(255, 3, 1, 4), image.getPixelRGBA(3, 1));
        assertEquals(255, PixelImage.getA(image.getPixelRGBA(0, 0)));
        assertEquals(3, PixelImage.getB(image.getPixelRGBA(3, 0)));
        assertEquals(1, PixelImage.getG(image.getPixelRGBA(0, 1)));
        assertEquals(4, PixelImage.getR(image.getPixelRGBA(3, 1)));

        // The neighbouring production path: one mip level halves both
        // dimensions and blends each 2x2 block through the same accessors.
        PixelImage[] levels = new ChannelMipmapGenerator(LinearBlendFunction.INSTANCE,
                LinearBlendFunction.INSTANCE, LinearBlendFunction.INSTANCE,
                LinearBlendFunction.INSTANCE).generateMipLevels(image, 1);
        assertEquals(2, levels.length);
        assertEquals(2, levels[1].getWidth());
        assertEquals(1, levels[1].getHeight());
    }
}
