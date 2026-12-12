package org.soutalab.facet.impl.font;

import java.awt.Font;
import java.awt.FontFormatException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The player's custom font file (issue #1319): resolution, discovery and loading for
 * the {@code font.fontFile} setting.
 *
 * <p>The setting is a path. An absolute path is used as written; a relative path
 * resolves against the game directory, and when that misses, a bare file name (or
 * any path's file name) is also looked up in the {@value #DIRECTORY_NAME} folder
 * inside the game directory - the folder the settings screen offers its choices
 * from. Every failure mode (blank setting, missing file, unreadable file, bytes
 * that are not a font, an absurdly large file) resolves or loads to null, and the
 * atlas then keeps the built-in raster: a bad font setting can never fail a load
 * or a settings change.
 *
 * <p>Minecraft-free and headless, so the whole contract is unit-testable.
 */
public final class CustomFont {

    /** The folder inside the game directory the settings screen lists font files from. */
    public static final String DIRECTORY_NAME = "fonts";

    /**
     * Largest font file the loader will read. Real text fonts, CJK collections
     * included, sit far below this; the cap exists so a pathological path (a stray
     * archive renamed .ttf) cannot make a resource reload allocate without bound.
     */
    static final long MAX_FONT_BYTES = 64L << 20;

    private static final List<String> EXTENSIONS = List.of(".ttf", ".otf", ".ttc");

    private CustomFont() {
    }

    /** {@return whether {@code name} carries a font file extension the loader accepts}. */
    public static boolean isFontFileName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        for (String extension : EXTENSIONS) {
            if (lower.endsWith(extension)) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@return the font file {@code configured} names, or null when the setting is
     * blank or no candidate exists as a regular file}. Candidates, in order: the
     * path as written (absolute, or relative to {@code gameDir}), then the file
     * name alone inside {@code gameDir}/{@value #DIRECTORY_NAME}.
     */
    public static Path resolve(String configured, Path gameDir) {
        if (configured == null || configured.isBlank()) {
            return null;
        }
        Path path = Path.of(configured.strip());
        if (!path.isAbsolute()) {
            if (gameDir == null) {
                return null;
            }
            path = gameDir.resolve(path);
        }
        if (Files.isRegularFile(path)) {
            return path;
        }
        if (gameDir != null && path.getFileName() != null) {
            Path inFontsDir = gameDir.resolve(DIRECTORY_NAME).resolve(path.getFileName().toString());
            if (Files.isRegularFile(inFontsDir)) {
                return inFontsDir;
            }
        }
        return null;
    }

    /**
     * {@return the setting value that names {@code file} for a font picked in a
     * file dialog}: {@code fonts/<name>} when the file sits directly in the
     * fonts folder (the same value the settings cycle stores), a
     * game-directory-relative path when it sits anywhere else inside the game
     * directory, and the absolute path otherwise. {@link #resolve} reads every
     * one of these forms back, so a picked file survives a restart unchanged.
     */
    public static String toSettingValue(Path file, Path gameDir) {
        if (file == null) {
            return "";
        }
        Path absolute = file.toAbsolutePath().normalize();
        if (gameDir != null) {
            Path gameAbsolute = gameDir.toAbsolutePath().normalize();
            if (gameAbsolute.resolve(DIRECTORY_NAME).equals(absolute.getParent())) {
                return DIRECTORY_NAME + "/" + absolute.getFileName();
            }
            if (absolute.startsWith(gameAbsolute)) {
                return gameAbsolute.relativize(absolute).toString();
            }
        }
        return absolute.toString();
    }

    /**
     * {@return the font files directly inside {@code gameDir}/{@value #DIRECTORY_NAME},
     * sorted by file name} - the settings screen's choices. A missing or unreadable
     * folder discovers nothing rather than failing.
     */
    public static List<Path> discover(Path gameDir) {
        if (gameDir == null) {
            return List.of();
        }
        Path directory = gameDir.resolve(DIRECTORY_NAME);
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        List<Path> found = new ArrayList<>();
        try (Stream<Path> entries = Files.list(directory)) {
            entries.filter(Files::isRegularFile)
                    .filter(entry -> isFontFileName(entry.getFileName().toString()))
                    .forEach(found::add);
        } catch (IOException | RuntimeException unreadable) {
            return List.of();
        }
        found.sort(Comparator.comparing(entry -> entry.getFileName().toString()));
        return List.copyOf(found);
    }

    /**
     * {@return the AWT font {@code file} holds (its first face, for a collection),
     * or null when the file is missing, not a regular file, over the size cap, or
     * not a font AWT can read}. TTF and OTF both load through the TrueType reader.
     */
    public static Font load(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return null;
        }
        try {
            if (Files.size(file) > MAX_FONT_BYTES) {
                return null;
            }
            try (InputStream stream = Files.newInputStream(file)) {
                return Font.createFont(Font.TRUETYPE_FONT, stream);
            }
        } catch (IOException | FontFormatException | RuntimeException invalid) {
            return null;
        }
    }
}
