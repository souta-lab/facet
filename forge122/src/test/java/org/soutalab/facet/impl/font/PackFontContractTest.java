package org.soutalab.facet.impl.font;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** Contract for the resource-pack bitmap font reader (q-facet-v041-0026). */
class PackFontContractTest {

    private static byte[] png(BufferedImage image) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /** A 128px sheet whose glyph 65 ('A') inks columns 0..4 of its 8px cell. */
    private static BufferedImage sheet(int edge, int inkCols) {
        BufferedImage image = new BufferedImage(edge, edge, BufferedImage.TYPE_INT_ARGB);
        int cell = edge / 16;
        int gx = 65 % 16 * cell;
        int gy = 65 / 16 * cell;
        int inkPx = inkCols * cell / 8;
        for (int y = gy; y < gy + cell; y++) {
            for (int x = gx; x < gx + inkPx; x++) {
                image.setRGB(x, y, 0xFFFFFFFF);
            }
        }
        return image;
    }

    private static PackFont.Resources resources(Map<String, byte[]> files) {
        return path -> {
            byte[] bytes = files.get(path);
            return bytes == null ? null : new ByteArrayInputStream(bytes);
        };
    }

    @Test
    void mcpatcherAlternateWinsOverVanillaAndCarriesMeasuredMetrics() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        files.put("textures/font/ascii.png", png(sheet(128, 8)));
        files.put("font/ascii.png", png(sheet(128, 8)));
        files.put("mcpatcher/font/ascii.png", png(sheet(128, 5)));
        PackFont.Page page = PackFont.load("textures/font/ascii.png", resources(files));
        assertNotNull(page);
        assertEquals("mcpatcher/font/ascii.png", page.path());
        assertNotNull(page.metrics());
        // Ink of 5 of 8 columns measures 5.0 in cell units; advance rounds and adds the gap.
        assertEquals(5.0F, page.metrics().inkWidth(65), 0.001F);
        int[] widths = new int[256];
        page.metrics().install(widths);
        assertEquals(6, widths[65]);
        assertEquals(4, widths[32]);
    }

    @Test
    void widthOverridesAndBlurComeFromTheSidecar() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        files.put("optifine/font/ascii.png", png(sheet(128, 5)));
        files.put("optifine/font/ascii.properties",
                "width.65=3\nblur=true\n".getBytes(StandardCharsets.UTF_8));
        PackFont.Page page = PackFont.load("textures/font/ascii.png", resources(files));
        assertNotNull(page);
        assertEquals("optifine/font/ascii.png", page.path());
        assertNotNull(page.metrics());
        int[] widths = new int[256];
        page.metrics().install(widths);
        assertEquals(3, widths[65]);
        assertTrue(page.metrics().linear());
    }

    @Test
    void plainVanillaSheetHasNoCustomMetrics() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        files.put("textures/font/ascii.png", png(sheet(128, 5)));
        PackFont.Page page = PackFont.load("textures/font/ascii.png", resources(files));
        assertNotNull(page);
        assertEquals("textures/font/ascii.png", page.path());
        assertNull(page.metrics());
    }

    @Test
    void hdVanillaSheetIsCustomAndLinear() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        files.put("textures/font/ascii.png", png(sheet(256, 5)));
        PackFont.Page page = PackFont.load("textures/font/ascii.png", resources(files));
        assertNotNull(page);
        assertNotNull(page.metrics());
        assertTrue(page.metrics().linear());
        assertEquals(5.0F, page.metrics().inkWidth(65), 0.001F);
    }

    @Test
    void unicodePageAlternateWinsOverVanilla() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        files.put("textures/font/unicode_page_2a.png", png(sheet(128, 8)));
        files.put("mcpatcher/font/unicode_page_2a.png", png(sheet(128, 5)));
        PackFont.Page page = PackFont.load("textures/font/unicode_page_2a.png", resources(files));
        assertNotNull(page);
        assertEquals("mcpatcher/font/unicode_page_2a.png", page.path());
        assertNotNull(page.metrics());
        assertEquals(5.0F, page.metrics().inkWidth(65), 0.001F);
    }

    @Test
    void unicodePageServedOnlyUnderOptifineRootIsFound() throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        files.put("optifine/font/unicode_page_00.png", png(sheet(256, 5)));
        PackFont.Page page = PackFont.load("textures/font/unicode_page_00.png", resources(files));
        assertNotNull(page);
        assertEquals("optifine/font/unicode_page_00.png", page.path());
        assertNotNull(page.metrics());
        assertTrue(page.metrics().linear());
    }

    @Test
    void missingOrMalformedSheetsYieldNoPage() throws IOException {
        assertNull(PackFont.load("textures/font/ascii.png", resources(Map.of())));
        Map<String, byte[]> files = new HashMap<>();
        files.put("textures/font/ascii.png", "not a png".getBytes(StandardCharsets.UTF_8));
        assertNull(PackFont.load("textures/font/ascii.png", resources(files)));
        assertNull(PackFont.load("textures/font/not-a-sheet.txt", resources(files)));
    }
}
