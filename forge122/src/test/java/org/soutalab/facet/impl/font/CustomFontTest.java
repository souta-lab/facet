package org.soutalab.facet.impl.font;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The custom font file contract (issue #1319): resolution against the game
 * directory and its fonts folder, discovery for the settings screen, and loading
 * with a built-in fallback for every failure mode. The positive load uses the
 * bundled fixture font (a subset of DejaVu Sans, U+0020-U+007E, under the DejaVu
 * Fonts License) so the test exercises {@code Font.createFont} on a real font
 * file on every machine, not only where a system font happens to exist.
 */
class CustomFontTest {

    private Path copyFixtureFont(Path directory) throws Exception {
        Path target = directory.resolve("Fixture.ttf");
        try (InputStream in = CustomFontTest.class.getResourceAsStream("TestFont.ttf")) {
            assertNotNull(in, "the bundled fixture font is on the test classpath");
            Files.copy(in, target);
        }
        return target;
    }

    @Test
    void loadReadsARealFontFile(@TempDir Path tempDir) throws Exception {
        Font font = CustomFont.load(copyFixtureFont(tempDir));
        assertNotNull(font, "a valid TTF loads");
        assertTrue(font.getFamily().startsWith("DejaVu"),
                "the loaded font is the file's font, not a logical substitute: " + font.getFamily());
        assertTrue(font.canDisplay('A'));
    }

    @Test
    void loadFallsBackOnEveryFailureMode(@TempDir Path tempDir) throws Exception {
        assertNull(CustomFont.load(null));
        assertNull(CustomFont.load(tempDir.resolve("missing.ttf")), "a missing file falls back");
        assertNull(CustomFont.load(tempDir), "a directory is not a font file");

        Path garbage = tempDir.resolve("garbage.ttf");
        Files.writeString(garbage, "this is not a font", StandardCharsets.UTF_8);
        assertNull(CustomFont.load(garbage), "undecodable bytes fall back");

        Path oversized = tempDir.resolve("oversized.ttf");
        try (FileChannel channel = FileChannel.open(oversized,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            channel.position(CustomFont.MAX_FONT_BYTES);
            channel.write(java.nio.ByteBuffer.wrap(new byte[] {1}));
        }
        assertNull(CustomFont.load(oversized), "a file over the size cap falls back unread");
    }

    @Test
    void resolveTreatsBlankAndMissingAsNoCustomFont(@TempDir Path tempDir) {
        assertNull(CustomFont.resolve(null, tempDir));
        assertNull(CustomFont.resolve("", tempDir));
        assertNull(CustomFont.resolve("   ", tempDir));
        assertNull(CustomFont.resolve("no-such-font.ttf", tempDir));
        assertNull(CustomFont.resolve("no-such-font.ttf", null),
                "a relative path cannot resolve without a game directory");
    }

    @Test
    void resolveFindsAbsoluteGameDirAndFontsFolderPaths(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path fontsDir = Files.createDirectories(gameDir.resolve(CustomFont.DIRECTORY_NAME));
        Path atRoot = Files.write(gameDir.resolve("root.ttf"), new byte[] {0});
        Path inFonts = Files.write(fontsDir.resolve("Nested.ttf"), new byte[] {0});

        assertEquals(atRoot, CustomFont.resolve(atRoot.toString(), gameDir),
                "an absolute path is used as written");
        assertEquals(atRoot, CustomFont.resolve("root.ttf", gameDir),
                "a relative path resolves against the game directory");
        assertEquals(inFonts, CustomFont.resolve("fonts/Nested.ttf", gameDir),
                "the settings screen's spelling resolves against the game directory");
        assertEquals(inFonts, CustomFont.resolve("Nested.ttf", gameDir),
                "a bare file name falls back to the fonts folder");
    }

    @Test
    void discoverListsOnlyFontFilesSortedByName(@TempDir Path tempDir) throws Exception {
        assertEquals(List.of(), CustomFont.discover(null));
        assertEquals(List.of(), CustomFont.discover(tempDir), "no fonts folder discovers nothing");

        Path fontsDir = Files.createDirectories(tempDir.resolve(CustomFont.DIRECTORY_NAME));
        Files.write(fontsDir.resolve("b.otf"), new byte[] {0});
        Files.write(fontsDir.resolve("a.ttf"), new byte[] {0});
        Files.write(fontsDir.resolve("UPPER.TTC"), new byte[] {0});
        Files.write(fontsDir.resolve("notes.txt"), new byte[] {0});
        Files.createDirectory(fontsDir.resolve("folder.ttf"));

        List<String> names = CustomFont.discover(tempDir).stream()
                .map(path -> path.getFileName().toString())
                .toList();
        assertEquals(List.of("UPPER.TTC", "a.ttf", "b.otf"), names,
                "font files only (no other extensions, no directories), sorted by name");
    }

    @Test
    void settingValueSpellsPickedFilesSoResolveReadsThemBack(@TempDir Path tempDir) throws Exception {
        Path gameDir = tempDir.resolve("game");
        Path fontsDir = Files.createDirectories(gameDir.resolve(CustomFont.DIRECTORY_NAME));
        Path inFonts = Files.write(fontsDir.resolve("Picked.ttf"), new byte[] {0});
        Path elsewhereInGame = Files.write(
                Files.createDirectories(gameDir.resolve("packs")).resolve("Other.otf"), new byte[] {0});
        Path outside = Files.write(tempDir.resolve("Outside.ttc"), new byte[] {0});

        assertEquals("fonts/Picked.ttf", CustomFont.toSettingValue(inFonts, gameDir),
                "a pick from the fonts folder stores the cycle's own spelling");
        assertEquals(Path.of("packs", "Other.otf").toString(),
                CustomFont.toSettingValue(elsewhereInGame, gameDir),
                "a pick elsewhere in the game directory stores a relative path");
        assertEquals(outside.toAbsolutePath().normalize().toString(),
                CustomFont.toSettingValue(outside, gameDir),
                "a pick outside the game directory stores the absolute path");
        assertEquals("", CustomFont.toSettingValue(null, gameDir));

        // Every stored spelling resolves back to the file it was stored from.
        assertEquals(inFonts, CustomFont.resolve(CustomFont.toSettingValue(inFonts, gameDir), gameDir));
        assertEquals(elsewhereInGame,
                CustomFont.resolve(CustomFont.toSettingValue(elsewhereInGame, gameDir), gameDir));
        assertEquals(outside, CustomFont.resolve(CustomFont.toSettingValue(outside, gameDir), gameDir));
    }

    @Test
    void fontFileNameRecognitionIsByExtension() {
        assertTrue(CustomFont.isFontFileName("My Font.ttf"));
        assertTrue(CustomFont.isFontFileName("My Font.OTF"));
        assertTrue(CustomFont.isFontFileName("collection.ttc"));
        assertFalse(CustomFont.isFontFileName("sheet.png"));
        assertFalse(CustomFont.isFontFileName("ttf"));
        assertFalse(CustomFont.isFontFileName(null));
    }

    @Test
    void overlayRasterisesFromTheCustomFontPrototype(@TempDir Path tempDir) throws Exception {
        // The atlas half of the feature (issue #1319): with the loaded font handed to
        // the overlay as the prototype, a vanilla-path cell is re-rasterised from that
        // font and fitted to the bitmap ink box, exactly as the probe path fits the
        // logical font (the harness mirrors VectorGlyphRasterTest's overlay test).
        Font custom = CustomFont.load(copyFixtureFont(tempDir));
        assertNotNull(custom);
        Field supersample = FacetFontAtlas.class.getDeclaredField("supersample");
        supersample.setAccessible(true);
        Object saved = supersample.get(null);
        supersample.set(null, 2);
        try {
            BufferedImage sheet = new BufferedImage(128, 128, BufferedImage.TYPE_INT_ARGB);
            int cx = ('A' % 16) * 8, cy = ('A' / 16) * 8;
            for (int y = 1; y < 8; y++) {
                for (int x = 1; x < 7; x++) {
                    sheet.setRGB(cx + x, cy + y, 0xFFFFFFFF);
                }
            }
            BufferedImage atlas = new BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB);
            FacetFontAtlas.overlayVectorGlyphs(atlas, sheet, 0, 0, 0, custom);
            int ink = 0, left = 16, top = 16, right = 0, bottom = 0;
            int ax = ('A' % 16) * 16, ay = ('A' / 16) * 16;
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    if ((atlas.getRGB(ax + x, ay + y) >>> 24) != 0) {
                        ink++;
                        left = Math.min(left, x);
                        right = Math.max(right, x + 1);
                        top = Math.min(top, y);
                        bottom = Math.max(bottom, y + 1);
                    }
                }
            }
            assertTrue(ink > 40, "the custom font paints a real 'A', ink pixels=" + ink);
            assertTrue(left >= 1 && right <= 15, "fitted to the ink box in x: " + left + ".." + right);
            assertTrue(top >= 1 && bottom - top >= 8,
                    "fitted to the ink box in y: " + top + ".." + bottom);
        } finally {
            supersample.set(null, saved);
        }
    }
}
