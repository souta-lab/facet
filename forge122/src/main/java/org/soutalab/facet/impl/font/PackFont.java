package org.soutalab.facet.impl.font;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;
import java.util.Properties;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Resource-pack bitmap font data in normalized units of an eight-pixel glyph cell. */
public final class PackFont {
    private static final int GRID = 16;
    private static final int MAX_SHEET_EDGE = 2048;
    private static final int MAX_PROPERTIES_BYTES = 16 * 1024;

    @FunctionalInterface
    public interface Resources {
        InputStream open(String path) throws IOException;
    }

    public record Page(String path, BufferedImage image, Metrics metrics) {
        public Page {
            // A loaded page always names where it came from and carries its
            // sheet; consumers dereference both unnamed (path().equals,
            // image().getWidth). Metrics stays nullable: a vanilla page
            // carries none, and consumers already branch on that.
            Objects.requireNonNull(path, "path");
            Objects.requireNonNull(image, "image");
        }
    }

    public static final class Metrics {
        private final float[] ink;
        private final int[] advances;
        private final boolean linear;

        private Metrics(float[] ink, int[] advances, boolean linear) {
            this.ink = ink;
            this.advances = advances;
            this.linear = linear;
        }

        public float inkWidth(int index) {
            return ink[index];
        }

        public int space() {
            return advances[32];
        }

        public boolean linear() {
            return linear;
        }

        public void install(int[] vanillaWidths) {
            System.arraycopy(advances, 0, vanillaWidths, 0, advances.length);
        }
    }

    private PackFont() {}

    /** The first readable alternate wins. Its own sidecar supplies the advances and optional filter. */
    public static Page load(String vanillaPath, Resources resources) {
        if (!vanillaPath.startsWith("textures/font/") || !vanillaPath.endsWith(".png")) return null;
        String relative = vanillaPath.substring("textures/".length());
        // A Windows-authored pack may ship MCPATCHER/FONT/ascii.png in a zip
        // or on a case-sensitive filesystem: probe the root and folder
        // segments in any case within each root, exact spelling first, so
        // root precedence (mcpatcher, then optifine, then vanilla) and the
        // exact stem are unchanged. The vanilla root's first segment is
        // "textures" where the alternate roots drop it.
        // Each spelling is built only when its probe is reached: building
        // all twelve candidates (and each .PNG fallback) up front paid for
        // spellings after the first hit on every font-page load.
        for (int root = 0; root < 3; root++) {
            String rootName = root == 0 ? "mcpatcher" : root == 1 ? "optifine" : "textures";
            for (int variant = 0; variant < 4; variant++) {
                String candidate = folderVariant(rootName, relative, variant);
                // A Windows-authored pack may ship ascii.PNG: probe the uppercase
                // extension as a fallback within each folder spelling, so the
                // canonical lowercase spelling wins when both ship.
                for (int extension = 0; extension < 2; extension++) {
                    String path = extension == 0 ? candidate
                            : candidate.substring(0, candidate.length() - 4) + ".PNG";
                    BufferedImage image = image(resources, path);
                    if (image == null) continue;
                    boolean alternate = root < 2;
                    String stem = path.substring(0, path.length() - 4);
                    Properties properties = properties(resources, stem + ".properties");
                    if (properties == null) properties = properties(resources, stem + ".PROPERTIES");
                    Metrics metrics = metrics(image, properties == null ? new Properties() : properties, alternate);
                    return new Page(path, image, metrics);
                }
            }
        }
        return null;
    }

    /**
     * One folder-spelling variant for a root, in probe order: the root
     * segment and the {@code font} folder each in lowercase or uppercase,
     * exact first. The file stem in {@code relative} stays exact. Only the
     * requested spelling is built.
     */
    private static String folderVariant(String root, String relative, int variant) {
        String rootSegment = (variant & 1) == 0 ? root : root.toUpperCase(java.util.Locale.ROOT);
        String folder = (variant & 2) == 0 ? relative : "FONT" + relative.substring("font".length());
        return rootSegment + "/" + folder;
    }

    static Metrics metrics(BufferedImage image, Properties properties, boolean alternate) {
        int[] overrides = new int[GRID * GRID];
        java.util.Arrays.fill(overrides, -1);
        boolean hasOverrides = false;
        // The width./blur keys are recognised in any case (WIDTH.65=,
        // BLUR=true), like the folder/extension spellings and the blur
        // value; the exact canonical spelling wins when both ship.
        java.util.List<String> keys = new java.util.ArrayList<>(properties.stringPropertyNames());
        java.util.Collections.sort(keys);
        boolean[] canonicalWidth = new boolean[overrides.length];
        for (int pass = 0; pass < 2; pass++) {
            for (String key : keys) {
                if (!asciiStartsWithIgnoreCase(key, "width.")) continue;
                boolean canonical = key.startsWith("width.");
                if ((pass == 0) != canonical) continue;
                try {
                    int index = parseWidthIndex(key, "width.".length());
                    if (index < 0 || index >= overrides.length) continue;
                    if (canonical) {
                        canonicalWidth[index] = true;
                    } else if (canonicalWidth[index] || overrides[index] >= 0) {
                        continue;
                    }
                    // Scan the ASCII-trimmed bounds in place: the value
                    // is only compared and parsed, never kept, so cutting
                    // a trimmed copy out of every width entry (and a
                    // suffix copy out of every width key above) paid for
                    // strings nothing retained.
                    String widthValue = properties.getProperty(key);
                    int valueStart = asciiTrimStart(widthValue);
                    int valueEnd = asciiTrimEnd(widthValue, valueStart);
                    // Float.parseFloat trims with String.trim itself, so a
                    // control pad would still land; refuse a value whose
                    // edges carry a non-ASCII-whitespace pad.
                    if (valueStart < valueEnd
                            && (isPad(widthValue.charAt(valueStart))
                                    || isPad(widthValue.charAt(valueEnd - 1)))) {
                        throw new NumberFormatException("padded width");
                    }
                    float width = parseWidthValue(widthValue, valueStart, valueEnd);
                    if (Float.isFinite(width) && width >= 0 && width <= 64) {
                        overrides[index] = Math.round(width);
                        hasOverrides = true;
                    }
                } catch (NumberFormatException ignored) {
                    // One bad entry does not discard the rest of the font.
                }
            }
        }
        boolean hd = image.getWidth() > 128;
        String blur = properties.getProperty("blur");
        if (blur == null) {
            for (String key : keys) {
                if (asciiEqualsIgnoreCase(key, "blur")) {
                    blur = properties.getProperty(key);
                    break;
                }
            }
        }
        // The blur value is only compared against the four spellings,
        // never kept, so compare its ASCII-trimmed bounds in place
        // instead of cutting a trimmed copy out of it.
        boolean blurOn = blur != null
                && (asciiTrimmedEqualsIgnoreCase(blur, "true")
                        || asciiTrimmedEqualsIgnoreCase(blur, "on"));
        boolean blurOff = blur != null
                && (asciiTrimmedEqualsIgnoreCase(blur, "false")
                        || asciiTrimmedEqualsIgnoreCase(blur, "off"));
        if (!alternate && !hd && !hasOverrides && !blurOn) return null;
        boolean linear = !blurOff && (hd || blurOn);
        int cell = image.getWidth() / GRID;
        float[] ink = new float[GRID * GRID];
        int[] advances = new int[ink.length];
        for (int index = 0; index < ink.length; index++) {
            int x = index % GRID * cell;
            int y = index / GRID * cell;
            int right = 0;
            for (int row = 0; row < cell; row++) {
                for (int col = right; col < cell; col++) {
                    if ((image.getRGB(x + col, y + row) >>> 24) != 0) right = col + 1;
                }
            }
            float measured = right * 8.0F / cell;
            ink[index] = Math.min(measured, 7.99F);
            advances[index] = overrides[index] >= 0 ? overrides[index] : index == 32 ? 4 : Math.round(measured) + 1;
        }
        return new Metrics(ink, advances, linear);
    }

    // The width.<index>=<width> grammar writes plain numbers:
    // Integer.parseInt/Float.parseFloat alone would also accept Java
    // spellings (width.+65, width.66=+3, width.67=3f, width.68=0x1.0p1),
    // installing each as the glyph advance instead of ignoring the
    // garbled entry like other bad entries, unlike the plain-number
    // grammars beside it (tile indices refuse a leading +). Plain
    // digits for the index, a plain decimal for the width; .5, 5. and
    // a decimal exponent stay accepted, a sign does not (widths are
    // non-negative, refused by the range check either way).
    private static int parseWidthIndex(String key, int start) {
        if (start >= key.length()) {
            throw new NumberFormatException("empty width index");
        }
        long index = 0;
        for (int i = start; i < key.length(); i++) {
            char c = key.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException("not a plain width index: " + key);
            }
            index = index * 10 + (c - '0');
            if (index > Integer.MAX_VALUE) {
                // Integer.parseInt refused the same overflow.
                throw new NumberFormatException("not a plain width index: " + key);
            }
        }
        return (int) index;
    }

    private static float parseWidthValue(String value, int start, int end) {
        int i = start;
        boolean digits = false;
        while (i < end && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
            i++;
            digits = true;
        }
        if (i < end && value.charAt(i) == '.') {
            i++;
            while (i < end && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
                i++;
                digits = true;
            }
        }
        if (!digits) {
            throw new NumberFormatException("not a plain width: " + value);
        }
        if (i < end && (value.charAt(i) == 'e' || value.charAt(i) == 'E')) {
            i++;
            if (i < end && (value.charAt(i) == '+' || value.charAt(i) == '-')) {
                i++;
            }
            boolean exponentDigits = false;
            while (i < end && value.charAt(i) >= '0' && value.charAt(i) <= '9') {
                i++;
                exponentDigits = true;
            }
            if (!exponentDigits) {
                throw new NumberFormatException("not a plain width: " + value);
            }
        }
        if (i != end) {
            throw new NumberFormatException("not a plain width: " + value);
        }
        // Only an accepted padded value is cut out, for parseFloat's
        // exact rounding; an unpadded value parses as itself and a
        // refused one never materialises a copy.
        return Float.parseFloat(value.substring(start, end));
    }

    // Sidecar keys/values are ASCII: regionMatches(true)/equalsIgnoreCase
    // also fold Unicode lookalikes (dotless ı -> I, long ſ -> S), so a
    // a dotless-i width key or a long-s false value would land as the
    // canonical spelling. Match ASCII case only.
    private static boolean asciiEqualsIgnoreCase(String value, String canonical) {
        return value.length() == canonical.length()
                && asciiStartsWithIgnoreCase(value, canonical);
    }

    private static boolean asciiStartsWithIgnoreCase(String value, String prefix) {
        if (value.length() < prefix.length()) return false;
        for (int i = 0; i < prefix.length(); i++) {
            char c = value.charAt(i);
            char want = prefix.charAt(i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + ('a' - 'A'));
            if (c != want) return false;
        }
        return true;
    }

    // Properties whitespace is ASCII: String.strip also removes Unicode
    // whitespace and the FS-GS-RS-US controls, so an escaped control or
    // em-space pad surviving the properties layer would land as the
    // canonical width/blur value. Trim ASCII whitespace only, as bounds
    // scanned in place rather than a trimmed copy.
    private static int asciiTrimStart(String value) {
        int start = 0;
        while (start < value.length() && isAsciiWhitespace(value.charAt(start))) start++;
        return start;
    }

    private static int asciiTrimEnd(String value, int start) {
        int end = value.length();
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) end--;
        return end;
    }

    private static boolean asciiTrimmedEqualsIgnoreCase(String value, String canonical) {
        int start = asciiTrimStart(value);
        int end = asciiTrimEnd(value, start);
        if (end - start != canonical.length()) return false;
        for (int i = 0; i < canonical.length(); i++) {
            char c = value.charAt(start + i);
            if (c >= 'A' && c <= 'Z') c = (char) (c + ('a' - 'A'));
            if (c != canonical.charAt(i)) return false;
        }
        return true;
    }

    private static boolean isPad(char c) {
        return c <= ' ' || Character.isWhitespace(c);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == 0x0C;
    }

    private static BufferedImage image(Resources resources, String path) {
        try (InputStream in = resources.open(path)) {
            if (in == null) return null;
            try (var imageInput = new MemoryCacheImageInputStream(in)) {
                var readers = ImageIO.getImageReaders(imageInput);
                if (!readers.hasNext()) return null;
                ImageReader reader = readers.next();
                try {
                    reader.setInput(imageInput, true, true);
                    int width = reader.getWidth(0);
                    if (width != reader.getHeight(0) || width < GRID || width > MAX_SHEET_EDGE || width % GRID != 0) {
                        return null;
                    }
                    return reader.read(0);
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    /** Null when the sidecar is absent, so the caller can probe the other extension spelling. */
    private static Properties properties(Resources resources, String path) {
        Properties properties = new Properties();
        InputStream opened;
        try {
            opened = resources.open(path);
        } catch (IOException | RuntimeException absent) {
            // The game resource stack throws for a missing sidecar rather
            // than returning null; either way it is absent, not malformed.
            return null;
        }
        if (opened == null) return null;
        try (InputStream in = opened) {
            byte[] bytes = in.readNBytes(MAX_PROPERTIES_BYTES + 1);
            if (bytes.length <= MAX_PROPERTIES_BYTES) properties.load(new java.io.ByteArrayInputStream(bytes));
        } catch (IOException | RuntimeException invalid) {
            properties.clear();
        }
        return properties;
    }
}
