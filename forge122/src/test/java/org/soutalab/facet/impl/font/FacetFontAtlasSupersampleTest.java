package org.soutalab.facet.impl.font;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The supersampled glyph atlas (q-facet-v040-1317, the SmoothFont replacement): the factor budget and the UV
 * geometry at a supersampled cell size. The rasteriser itself needs a resource manager, so what is pinned here
 * is the pure factor choice and the UV helpers' contract - scaled cell geometry, half-texel inset for the
 * linear filter, and advances untouched by the factor. The upload filter that follows the factor
 * ({@code atlasLinearFilter}, issue #1179) is pinned here too: it is the same kind of pure choice.
 */
class FacetFontAtlasSupersampleTest {

    private final Map<String, Object> saved = new HashMap<>();

    @BeforeEach
    void saveStatics() throws Exception {
        for (String name : new String[] {"unicodeDim", "asciiDim", "atlasW", "atlasH", "packing", "supersample"}) {
            Field field = FacetFontAtlas.class.getDeclaredField(name);
            field.setAccessible(true);
            saved.put(name, field.get(null));
        }
    }

    @AfterEach
    void restoreStatics() throws Exception {
        for (Map.Entry<String, Object> entry : saved.entrySet()) {
            Field field = FacetFontAtlas.class.getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(null, entry.getValue());
        }
    }

    private static void set(String name, Object value) throws Exception {
        Field field = FacetFontAtlas.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(null, value);
    }

    @Test
    void autoSupersampleIsOneAtEveryPackedSize() {
        // AUTO (issue #1179, RTX 4080 menu measurement): the bilinear-upscaled bitmap raster adds
        // no glyph detail, only bloat/gray (button p99 183-195 vs vanilla 224); factor 1 matched
        // vanilla essentially exactly. So AUTO is 1 for the vanilla page set, a Japanese-capable
        // pack, the full 222-page set, and HD packs alike - and the upload therefore samples
        // nearest, like vanilla's own sheets.
        assertEquals(1, FacetFontAtlas.chooseSupersample(1280, 1152));
        assertEquals(1, FacetFontAtlas.chooseSupersample(2048, 2176));
        assertEquals(1, FacetFontAtlas.chooseSupersample(3840, 3968));
        assertEquals(1, FacetFontAtlas.chooseSupersample(4096, 4224));
        assertEquals(1, FacetFontAtlas.chooseSupersample(5120, 4608));
        assertEquals(1, FacetFontAtlas.chooseSupersample(2048, 2048));
        assertFalse(FacetFontAtlas.atlasLinearFilter(FacetFontAtlas.chooseSupersample(3840, 3968), false));
    }

    @Test
    void explicitSupersampleRequestsStillPriceAgainstTheBudget() {
        // The smooth look stays an explicit opt-in: X2/X4 requests still supersample as far as
        // the edge cap and texel budget allow, and step down where the texels are already there.
        assertEquals(4, FacetFontAtlas.chooseSupersample(1280, 1152, 4));
        assertEquals(2, FacetFontAtlas.chooseSupersample(2048, 2176, 4));
        assertEquals(2, FacetFontAtlas.chooseSupersample(3840, 3968, 2));
        assertEquals(2, FacetFontAtlas.chooseSupersample(3840, 3968, 4));
        assertEquals(1, FacetFontAtlas.chooseSupersample(4096, 4224, 2));
        assertEquals(1, FacetFontAtlas.chooseSupersample(3840, 3968, 1));
        assertTrue(FacetFontAtlas.atlasLinearFilter(FacetFontAtlas.chooseSupersample(3840, 3968, 2), false));
    }

    @Test
    void uploadFilterIsLinearOnlyWhileSupersampledOrWhenThePackAsks() {
        // Factor 1: nothing was interpolated into the raster, so the upload samples unfiltered
        // (nearest) like vanilla's font sheets - linear here is the #1179 blur.
        assertFalse(FacetFontAtlas.atlasLinearFilter(1, false));
        // A pack whose metrics ask for linear keeps it at any factor.
        assertTrue(FacetFontAtlas.atlasLinearFilter(1, true));
        // Supersampled rasters are built to be interpolated, pack request or not.
        assertTrue(FacetFontAtlas.atlasLinearFilter(2, false));
        assertTrue(FacetFontAtlas.atlasLinearFilter(2, true));
        assertTrue(FacetFontAtlas.atlasLinearFilter(4, false));
        assertTrue(FacetFontAtlas.atlasLinearFilter(4, true));
        // A pack whose sheets are already larger per glyph packs past the edge cap at 2x
        // (4096x4224 -> 8192x8448), stays at factor 1, and the upload is therefore unfiltered.
        assertEquals(1, FacetFontAtlas.chooseSupersample(4096, 4224));
        assertFalse(FacetFontAtlas.atlasLinearFilter(FacetFontAtlas.chooseSupersample(4096, 4224), false));
    }

    @Test
    void unicodeUvScalesWithTheCellAndSamplesTheBoundary() throws Exception {
        // Supersample 4: unicode cell 1024, atlas 5120x4608, no packing (fixed-grid origins).
        set("unicodeDim", 1024);
        set("asciiDim", 512);
        set("atlasW", 5120);
        set("atlasH", 4608);
        set("packing", null);
        set("supersample", 4);
        byte[] glyphWidth = new byte[65536];
        glyphWidth['A'] = 0x07; // ink from x=0 to x=8 inside its 16px cell
        float[] uv = new float[4];
        FacetFontAtlas.unicodeUV('A', glyphWidth, uv);
        // 'A' is cell (1, 4) of page 0: source x = 16, y = 64; scaled by 4, sampled on the texel
        // boundary with no half-texel inset (issue #1179).
        assertEquals((16 * 4) / 5120.0F, uv[0], 1e-7);
        assertEquals((64 * 4) / 4608.0F, uv[1], 1e-7);
        assertEquals((16 * 4 + 7.98F * 4) / 5120, uv[2], 1e-7);
        assertEquals((64 * 4 + 15.98F * 4) / 4608, uv[3], 1e-7);
        assertTrue(uv[2] > uv[0] && uv[3] > uv[1]);
        // The advance is a layout metric, not a texel count: the factor must not touch it.
        assertEquals(5.0F, FacetFontAtlas.unicodeAdvance(glyphWidth, 'A'), 1e-7);
    }

    @Test
    void asciiUvScalesWithTheStripAndSamplesTheBoundary() throws Exception {
        set("unicodeDim", 1024);
        set("asciiDim", 512);
        set("atlasW", 5120);
        set("atlasH", 4608);
        set("packing", null);
        set("supersample", 4);
        float[] uv = new float[4];
        // Index 33 ('A' in the sheet layout the caller passes): cell (1, 2), width 6.
        FacetFontAtlas.asciiUV(33, 6, uv);
        float stripY = 16 * 1024;
        assertEquals((8 * 4) / 5120.0F, uv[0], 1e-7);
        assertEquals((stripY + 16 * 4) / 4608.0F, uv[1], 1e-7);
        assertEquals((8 * 4 + 4.99F * 4) / 5120, uv[2], 1e-7);
        assertEquals((stripY + 16 * 4 + 7.99F * 4) / 4608, uv[3], 1e-7);
    }

    @Test
    void unevenSheetsKeepTheFinalTexelAndBothRasterisersAgree() throws Exception {
        set("supersample", 2);
        BufferedImage sheet = new BufferedImage(49, 51, BufferedImage.TYPE_INT_ARGB);
        sheet.setRGB(48, 50, 0xffeeeeee);
        sheet.setRGB(2, 0, 0xffffffff);
        var gray = org.soutalab.facet.vulkan.GrayAlphaImage.create(98, 102);
        var color = new BufferedImage(98, 102, BufferedImage.TYPE_INT_ARGB);
        assertTrue(FacetFontAtlas.blitSupersampledGray(gray, sheet, 0, 0));
        FacetFontAtlas.blitSupersampledArgb(color, sheet, 0, 0);
        assertEquals(0xffeeeeee, color.getRGB(97, 101));
        assertEquals(0xffffffff, color.getRGB(5, 0));
        assertEquals(0, color.getRGB(6, 0));
        for (int y = 0; y < 102; y++) {
            for (int x = 0; x < 98; x++) assertEquals(gray.getRGB(x, y), color.getRGB(x, y));
        }
    }

    @Test
    void nativeSizePreservesAlphaAndRejectsColouredInkOnGrayPath() throws Exception {
        set("supersample", 1);
        var src = new BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB);
        src.setRGB(0, 0, 0x00ff0055);
        src.setRGB(1, 0, 0x80434343);
        var gray = org.soutalab.facet.vulkan.GrayAlphaImage.create(4, 3);
        var color = new BufferedImage(4, 3, BufferedImage.TYPE_INT_ARGB);
        assertTrue(FacetFontAtlas.blitSupersampledGray(gray, src, 1, 1));
        FacetFontAtlas.blitSupersampledArgb(color, src, 1, 1);
        for (var atlas : new BufferedImage[] {gray, color}) {
            assertEquals(0, atlas.getRGB(1, 1));
            assertEquals(0x80434343, atlas.getRGB(2, 1));
        }
        src.setRGB(0, 0, 0xff770044);
        assertFalse(FacetFontAtlas.blitSupersampledGray(gray, src, 1, 1));
        FacetFontAtlas.blitSupersampledArgb(color, src, 1, 1);
        assertEquals(0xff770044, color.getRGB(1, 1));
    }

    @Test
    void settingsReuseOnlyEquivalentEffectiveRasterAndFilter() {
        var auto = FacetFontAtlas.FontFilterRequest.AUTO;
        var sharp = FacetFontAtlas.FontFilterRequest.SHARP;
        assertTrue(FacetFontAtlas.sameFontRendering(7680, 7936, 2, false, auto, 4, auto));
        assertFalse(FacetFontAtlas.sameFontRendering(7680, 7936, 2, false, auto, 4, sharp));
        assertTrue(FacetFontAtlas.sameFontRendering(3840, 3968, 1, false, auto, 1, sharp));
        assertFalse(FacetFontAtlas.sameFontRendering(3840, 3968, 1, true, auto, 1, sharp));
        assertFalse(FacetFontAtlas.sameFontRendering(3840, 3968, 1, false, auto, 2, auto));
    }
}
