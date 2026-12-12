package org.soutalab.facet.impl.font;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import java.lang.reflect.Field;

/**
 * The vector overlay's pure decision/placement contract (issue #1179): eligibility and tofu
 * gating keep the bitmap fallback authoritative, placement re-uses the scanned bitmap ink box,
 * and a cell render is neutral white ink with no colour fringe. The render smoke test injects
 * no particular family: it renders through the logical {@code SANS_SERIF} font and assumes
 * only that the machine's fontconfig can display 'A', so CI font variance cannot fail it.
 */
class VectorGlyphRasterTest {

    @Test
    void eligibilityRequiresCanDisplayAndANonEmptyInkBox() {
        assertFalse(VectorGlyphRaster.eligible(false, 3, 11, 2, 14),
                "font cannot display the glyph -> bitmap fallback");
        assertFalse(VectorGlyphRaster.eligible(true, 5, 5, 2, 14), "empty ink width");
        assertFalse(VectorGlyphRaster.eligible(true, 3, 11, 7, 7), "empty ink height");
        assertFalse(VectorGlyphRaster.eligible(true, 11, 3, 2, 14), "inverted ink box");
        assertTrue(VectorGlyphRaster.eligible(true, 3, 11, 2, 14));
    }

    @Test
    void tofuIsExactlyTheNotdefBoundsInANonDegenerateBox() {
        assertTrue(VectorGlyphRaster.looksLikeTofu(10, 12, 10, 12));
        assertFalse(VectorGlyphRaster.looksLikeTofu(9, 12, 10, 12), "width differs");
        assertFalse(VectorGlyphRaster.looksLikeTofu(10, 11, 10, 12), "height differs");
        assertFalse(VectorGlyphRaster.looksLikeTofu(0, 0, 0, 0), "degenerate bounds are not tofu evidence");
        assertFalse(VectorGlyphRaster.looksLikeTofu(10, 12, 0, 0), "no tofu reference bounds");
    }

    @Test
    void placementAlignsVisualBoundsToTheScannedInkBox() {
        // boundsX=1, boundsY=-10 (ascent above the baseline): translate = ink - bounds origin,
        // so visual left lands on inkLeft=3 and visual top on inkTop=2.
        int[] t = VectorGlyphRaster.placement(3, 2, 16, 1.0, -10.0, 8.0, 12.0);

        assertArrayEquals(new int[] {2, 12}, t);
        assertEquals(3.0, t[0] + 1.0, 0.0, "visual left == inkLeft");
        assertEquals(2.0, t[1] - 10.0, 0.0, "visual top == inkTop");
    }

    @Test
    void placementClampsIntoTheCellAndPinsOversizeBoundsToZero() {
        // inkLeft=14 with an 8px-wide glyph in a 16px cell would overflow on the right.
        int[] clamped = VectorGlyphRaster.placement(14, 2, 16, 0.0, -10.0, 8.0, 12.0);
        assertArrayEquals(new int[] {8, 12}, clamped);
        assertEquals(16.0, clamped[0] + 0.0 + 8.0, 0.0, "visual right == cellPx");

        // Bounds larger than the cell cannot fit on either axis: visual left/top pinned to 0.
        int[] oversize = VectorGlyphRaster.placement(3, 2, 16, 4.0, 3.0, 20.0, 20.0);
        assertArrayEquals(new int[] {-4, -3}, oversize);
        assertEquals(0.0, oversize[0] + 4.0, 0.0, "visual left pinned to 0");
        assertEquals(0.0, oversize[1] + 3.0, 0.0, "visual top pinned to 0");
    }

    @Test
    void reloadNeededIsExactlyAToggleChange() {
        assertTrue(VectorGlyphRaster.reloadNeeded(true, false));
        assertTrue(VectorGlyphRaster.reloadNeeded(false, true));
        assertFalse(VectorGlyphRaster.reloadNeeded(true, true));
        assertFalse(VectorGlyphRaster.reloadNeeded(false, false));
    }

    @Test
    void renderCellPaintsNeutralWhiteInkInsideTheCell() {
        Font font = new Font(Font.SANS_SERIF, Font.PLAIN, 16);
        Assumptions.assumeTrue(font.canDisplay('A'), "logical font must display 'A'");

        BufferedImage cell = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = cell.createGraphics();
        try {
            VectorGlyphRaster.renderCell(g, font, 'A', 16, 2, 13);
        } finally {
            g.dispose();
        }

        boolean interiorInk = false;
        for (int y = 0; y < cell.getHeight(); y++) {
            for (int x = 0; x < cell.getWidth(); x++) {
                int argb = cell.getRGB(x, y);
                int alpha = argb >>> 24;
                int r = (argb >>> 16) & 0xFF;
                int green = (argb >>> 8) & 0xFF;
                int b = argb & 0xFF;
                if (alpha > 0) {
                    assertEquals(r, green, "no colour fringe at " + x + "," + y);
                    assertEquals(green, b, "no colour fringe at " + x + "," + y);
                    if (x > 0 && x < 15 && y > 0 && y < 15) {
                        interiorInk = true;
                    }
                }
            }
        }
        assertTrue(interiorInk, "'A' must paint interior pixels, not just clip-edge spill");
    }

    @Test
    void overlayReplacesCellWithUnclippedGlyphAtBitmapInkBox() throws Exception {
        // End-to-end overlay (issue #1179): the two shipped bugs - baseline outside a cell-sized
        // temp, and bounds subtracted twice in placement - each clipped glyphs to slivers while
        // every helper test passed. Drive the real overlay over a synthetic sheet and judge the
        // resulting cell pixels.
        Font probe = new Font(Font.SANS_SERIF, Font.PLAIN, 16);
        Assumptions.assumeTrue(probe.canDisplay('A') && probe.canDisplay('g'),
                "logical font must display 'A' and 'g'");
        Field supersample = FacetFontAtlas.class.getDeclaredField("supersample");
        supersample.setAccessible(true);
        Object saved = supersample.get(null);
        supersample.set(null, 2);
        try {
            // Sheet: 16x16 cells of 8px. Bitmap ink for 'A' (cell 65) and 'g' (cell 103):
            // a solid block at ink box x 1..7, y 1..8 inside each cell.
            BufferedImage sheet = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
            for (int cell : new int[] {'A', 'g'}) {
                int cx = (cell % 16) * 8, cy = (cell / 16) * 8;
                for (int y = 1; y < 8; y++) {
                    for (int x = 1; x < 7; x++) {
                        sheet.setRGB(cx + x, cy + y, 0xFFFFFFFF);
                    }
                }
            }
            BufferedImage atlas = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
            FacetFontAtlas.overlayVectorGlyphs(atlas, sheet, 0, 0, 0);
            for (int cell : new int[] {'A', 'g'}) {
                int cx = (cell % 16) * 16, cy = (cell / 16) * 16;
                int ink = 0, left = 16, top = 16, right = 0, bottom = 0;
                for (int y = 0; y < 16; y++) {
                    for (int x = 0; x < 16; x++) {
                        if ((atlas.getRGB(cx + x, cy + y) >>> 24) != 0) {
                            ink++;
                            left = Math.min(left, x); right = Math.max(right, x + 1);
                            top = Math.min(top, y); bottom = Math.max(bottom, y + 1);
                        }
                    }
                }
                // Not a sliver: a real glyph fills a substantial part of the 12x14 ink box.
                assertTrue(ink > 40, (char) cell + " ink pixels=" + ink);
                // Fitted to the bitmap ink box (x 2..14, y 2..16 at supersample 2), not shifted
                // up/left out of it and not clipped at the cell top.
                assertTrue(left >= 1 && right <= 15, (char) cell + " x " + left + ".." + right);
                assertTrue(top >= 1, (char) cell + " top=" + top);
                assertTrue(bottom - top >= 8, (char) cell + " height=" + (bottom - top));
            }
        } finally {
            supersample.set(null, saved);
        }
    }
}
