package org.soutalab.facet.impl.font;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Issue #1179: pack-path ASCII UVs must sample the full glyph cell at its texel boundaries.
 * The half-texel inset that used to be applied here shifted every captured vertex half a texel
 * inside its cell (probe leg facet-fontsep1380-1212: all 776 vertices at fractional part .5/.49,
 * none on a boundary), so LINEAR filtering blurred every glyph edge in presentation while the
 * atlas raster itself stayed sharp.
 */
class FacetFontAtlasPackAsciiUvTest {

    private final Map<String, Object> saved = new HashMap<>();

    @BeforeEach
    void saveStatics() throws Exception {
        for (String name : new String[] {"unicodeDim", "asciiDim", "atlasW", "atlasH", "packing"}) {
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
    void packAsciiUvSamplesTheCellBoundariesWithoutInset() throws Exception {
        set("unicodeDim", 128);
        set("asciiDim", 128);
        set("atlasW", 2048);
        set("atlasH", 4096);
        set("packing", null);
        float[] uv = new float[4];
        // Index 33: cell (1, 2) of the sheet; scale is 1 at asciiDim 128. Ink width 5.5 sheet units.
        FacetFontAtlas.packAsciiUV(33, 5.5F, uv);
        float left = 8.0F;
        float top = 16 * 128 + 16.0F;
        assertEquals(left / 2048, uv[0], 1e-7);
        assertEquals(top / 4096, uv[1], 1e-7);
        assertEquals((left + 5.5F) / 2048, uv[2], 1e-7);
        assertEquals((top + 7.99F) / 4096, uv[3], 1e-7);
        // Every edge lands exactly on a texel boundary of the atlas.
        assertEquals(0.0F, (uv[0] * 2048) % 1.0F, 1e-4);
        assertEquals(0.0F, (uv[1] * 4096) % 1.0F, 1e-4);
    }
}
