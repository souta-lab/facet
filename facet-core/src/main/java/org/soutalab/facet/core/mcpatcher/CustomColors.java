package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * MCPatcher Custom Colors (MP-5, q-facet-v041-0044): the parsed
 * {@code color.properties} plus the pack colormaps, and the biome
 * colour resolution the terrain/item colour paths consult instead of
 * the vanilla tables.
 *
 * <p>Grammar currently honoured by Facet. Note this is not the
 * OptiFine {@code color.properties} grammar real packs ship
 * ({@code particle.*}, {@code potion.*}, {@code palette.format=grid},
 * ...); those keys are recorded by
 * {@link #unsupportedKeys()} instead of being dropped silently,
 * pending real spec support:</p>
 * <ul>
 *   <li>{@code grass}, {@code foliage}, {@code water}, {@code sky},
 *       {@code fog} — one fixed hex colour for the whole game.</li>
 *   <li>{@code grass.palette}, {@code foliage.palette},
 *       {@code water.palette} — path of the colormap PNG that
 *       replaces the vanilla table for that channel. A channel with
 *       no declaration falls back to the fixed-name
 *       {@code colormap/<channel>.png} the scanner found
 *       ({@link #fixedNamePalettePath(Channel)}), so a pack shipping
 *       only that PNG needs no {@code color.properties} at all.</li>
 *   <li>{@code grass.<biome>}, {@code foliage.<biome>},
 *       {@code water.<biome>} — a fixed hex colour that wins over the
 *       colormap for that biome (biome name without namespace,
 *       lower case).</li>
 *   <li>{@code lilypad} — the real OptiFine fixed hex colour for lily
 *       pads (round 23 F39, follow-up named in #2151), consumed at the
 *       existing block-colour seat, which the held/inventory item form
 *       also delegates through with no world/pos (round 23 F47); no
 *       palette/biome forms are invented for it.</li>
 * </ul>
 *
 * <p>Resolution order per channel: per-biome fixed colour, then the
 * pack colormap sampled by climate, then the channel's fixed colour,
 * then the caller's vanilla fallback. Colormap pixel data is supplied
 * by the loader (PNG decode lives outside facet-core).</p>
 */
public final class CustomColors {

    public enum Channel {
        GRASS("grass"), FOLIAGE("foliage"), WATER("water");

        final String key;

        Channel(String key) {
            this.key = key;
        }
    }

    private final Map<Channel, Integer> fixed = new HashMap<>();
    private final Map<Channel, String> palettePaths = new HashMap<>();
    private final Map<Channel, String> fixedNamePalettePaths = new HashMap<>();
    private final Map<Channel, Map<String, Integer>> biomeFixed = new HashMap<>();
    private final Map<Channel, Colormap> palettes = new HashMap<>();
    private final List<String> unsupportedKeys = new ArrayList<>();
    private Integer sky;
    private Integer fog;
    private Integer lilypad;
    private String paletteFormat;

    private CustomColors() {}

    public static CustomColors parse(McPatcherProperties props) {
        CustomColors out = new CustomColors();
        for (Channel channel : Channel.values()) {
            Integer colour = parseHex(value(props, channel.key));
            if (colour != null) {
                out.fixed.put(channel, colour);
            }
            String palette = value(props, channel.key + ".palette");
            if (palette != null && !isAsciiBlank(palette)) {
                String declared = asciiTrim(palette);
                if (!hasTraversalSegment(declared)) {
                    out.palettePaths.put(channel, declared);
                }
            }
            Map<String, Integer> perBiome = new HashMap<>();
            for (Map.Entry<String, java.util.List<String>> e : props.asMap().entrySet()) {
                String prefix = channel.key + ".";
                // The channel segment is a known key, recognised in any
                // case like the bare channel key; the biome segment
                // after it is lowercased below either way.
                if (!e.getKey().regionMatches(true, 0, prefix, 0, prefix.length())
                        || e.getKey().equalsIgnoreCase(channel.key + ".palette")) {
                    continue;
                }
                if (e.getValue().isEmpty()) {
                    continue;
                }
                Integer biomeColour = parseHex(e.getValue().get(e.getValue().size() - 1));
                String biome = asciiTrim(e.getKey().substring(prefix.length())).toLowerCase(Locale.ROOT);
                // An empty biome segment (grass.=RRGGBB) can never match
                // the name resolve() looks up; storing it under "" would
                // count the key honoured while the colour stays dead.
                if (biomeColour != null && !biome.isEmpty()) {
                    perBiome.put(biome, biomeColour);
                }
            }
            if (!perBiome.isEmpty()) {
                out.biomeFixed.put(channel, perBiome);
            }
        }
        out.sky = parseHex(value(props, "sky"));
        out.fog = parseHex(value(props, "fog"));
        out.lilypad = parseHex(value(props, "lilypad"));
        out.paletteFormat = parsePaletteFormat(value(props, "palette.format"));
        out.collectUnsupportedKeys(props);
        return out;
    }

    /**
     * The last value of a known key, recognised in any case: a pack
     * writing {@code GRASS=} or {@code Lilypad=} names the same key the
     * lowercase spelling does (the {@code COLOR.properties} stem and
     * folders around this file already accept any case, and the
     * {@code palette.format} value is case-folded). The exact
     * lowercase spelling wins when both ship, so adding the variant
     * never changes a pack that already worked.
     */
    private static String value(McPatcherProperties props, String key) {
        if (props.contains(key)) {
            return props.get(key);
        }
        String found = null;
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (e.getKey().equalsIgnoreCase(key) && !e.getValue().isEmpty()) {
                found = e.getValue().get(e.getValue().size() - 1);
            }
        }
        return found;
    }

    /** Era {@code palette.format} values; null when absent or garbled. */
    static String parsePaletteFormat(String s) {
        if (s == null) {
            return null;
        }
        String t = asciiTrim(s).toLowerCase(Locale.ROOT);
        return t.equals("vanilla") || t.equals("grid") ? t : null;
    }

    // Properties whitespace is ASCII: String.trim also strips the
    // FS-GS-RS-US controls and every control at or below space, so a
    // colour, palette path or biome segment padded with one (a
    // properties unicode escape decodes to it) landed as the genuine
    // value. Strip space/tab/CR/LF/VT/FF only; control padding stays
    // in the token and the value is garbled like any other.
    private static String asciiTrim(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isAsciiWhitespace(text.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }


    // Blank means ASCII-blank only: String.isBlank also reads Unicode
    // whitespace and the FS-GS-RS-US controls as blank, so a palette
    // path or biome segment that is only an escaped control/em-space
    // pad read as absent (no declared palette stored, the fixed-name
    // fallback silently winning) while the same key was recorded
    // unsupported. A control-only value is garbled like any other
    // non-blank token and takes the ordinary stored/refused path.
    private static boolean isAsciiBlank(String text) {
        for (int i = 0; i < text.length(); i++) {
            if (!isAsciiWhitespace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    /** Hex colour: {@code RRGGBB} or {@code #RRGGBB}; null when absent or garbled. */
    static Integer parseHex(String s) {
        if (s == null) {
            return null;
        }
        String t = asciiTrim(s);
        if (t.startsWith("#")) {
            t = t.substring(1);
        }
        if (t.length() != 6) {
            return null;
        }
        // ASCII hex digits only: parseInt would otherwise accept a
        // leading sign ("-12345") as a signed colour, and
        // Character.digit also accepts Unicode digits and fullwidth
        // A-F, decoding a garbled colour the grammar never wrote.
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            boolean hex = c >= '0' && c <= '9' || c >= 'a' && c <= 'f'
                    || c >= 'A' && c <= 'F';
            if (!hex) {
                return null;
            }
        }
        return Integer.parseInt(t, 16);
    }

    /** The colormap path a pack declared for a channel, or null. */
    public String palettePath(Channel channel) {
        return palettePaths.get(channel);
    }

    /**
     * Records the fixed-name {@code colormap/<channel>.png} pack paths
     * the scanner found. A declared {@code <channel>.palette=} always
     * wins: the fixed name is only the default for a channel the pack
     * did not declare, so it is stored separately and never overwrites
     * a declaration.
     */
    public void installFixedNamePalettes(Map<Channel, String> paths) {
        paths.forEach((channel, path) -> {
            if (path != null && !isAsciiBlank(path)) {
                fixedNamePalettePaths.putIfAbsent(channel, path);
            }
        });
    }

    /** The fixed-name colormap pack path for a channel, or null. */
    public String fixedNamePalettePath(Channel channel) {
        return fixedNamePalettePaths.get(channel);
    }

    /** Supplies the decoded colormap for a channel (loader side). */
    public void installPalette(Channel channel, Colormap colormap) {
        if (colormap != null) {
            palettes.put(channel, colormap);
        }
    }

    /**
     * The effective RGB colour for a channel in a biome.
     * {@code biomeName} may carry a namespace; {@code vanillaFallback}
     * is returned untouched when the pack says nothing about the
     * channel.
     */
    public int resolve(Channel channel, String biomeName, double temperature, double rainfall,
                       int vanillaFallback) {
        Map<String, Integer> perBiome = biomeFixed.get(channel);
        if (perBiome != null && biomeName != null) {
            String name = biomeName.toLowerCase(Locale.ROOT);
            int colon = name.indexOf(':');
            if (colon >= 0) {
                name = name.substring(colon + 1);
            }
            Integer colour = perBiome.get(name);
            if (colour != null) {
                return colour;
            }
        }
        Colormap palette = palettes.get(channel);
        if (palette != null) {
            return palette.colorAt(temperature, rainfall);
        }
        Integer colour = fixed.get(channel);
        return colour != null ? colour : vanillaFallback;
    }

    /**
     * Keys present in the file that Facet does not honour, in file
     * order, de-duplicated: real OptiFine spec keys, {@code sky}/
     * {@code fog} (parsed but no consumer yet), and honoured keys
     * whose value is garbled. Empty when everything was honoured.
     */
    public List<String> unsupportedKeys() {
        return List.copyOf(unsupportedKeys);
    }

    private void collectUnsupportedKeys(McPatcherProperties props) {
        LinkedHashSet<String> unsupported = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            String key = e.getKey();
            String value = e.getValue().isEmpty() ? null : e.getValue().get(e.getValue().size() - 1);
            if (!isHonoured(key, value)) {
                unsupported.add(key);
            }
        }
        unsupportedKeys.addAll(unsupported);
    }

    /**
     * A declared palette path is appended to the {@code color.properties}
     * directory verbatim by the loader; a {@code ..} segment would escape
     * it (or name a file the pack did not declare), so it is refused like
     * the sky/CIT seats refuse it in {@link SkyLayer#resolveSource}. The
     * backslash spelling is covered too: on Windows {@code java.nio} treats
     * {@code \} as a separator.
     */
    private static boolean hasTraversalSegment(String path) {
        for (String seg : path.replace('\\', '/').split("/")) {
            if ("..".equals(seg)) {
                return true;
            }
        }
        return false;
    }

    private boolean isHonoured(String key, String value) {
        for (Channel channel : Channel.values()) {
            if (key.equalsIgnoreCase(channel.key)) {
                return parseHex(value) != null;
            }
            if (key.equalsIgnoreCase(channel.key + ".palette")) {
                return value != null && !isAsciiBlank(value) && !hasTraversalSegment(asciiTrim(value));
            }
            String prefix = channel.key + ".";
            if (key.regionMatches(true, 0, prefix, 0, prefix.length())) {
                return !isAsciiBlank(key.substring(channel.key.length() + 1))
                        && parseHex(value) != null;
            }
        }
        if (key.equalsIgnoreCase("lilypad")) {
            return parseHex(value) != null;
        }
        if (key.equalsIgnoreCase("palette.format")) {
            // vanilla is the sampling resolve() already performs;
            // grid stays unsupported until its consumer seat lands.
            return "vanilla".equals(parsePaletteFormat(value));
        }
        return false;
    }

    public Integer sky() {
        return sky;
    }

    public Integer fog() {
        return fog;
    }

    /**
     * The declared era {@code palette.format} ({@code "vanilla"} or
     * {@code "grid"}), or null when undeclared/garbled. Only vanilla
     * sampling is honoured today; grid is recorded unsupported.
     */
    public String paletteFormat() {
        return paletteFormat;
    }

    /** The pack's fixed lily-pad colour, or null when undeclared/garbled. */
    public Integer lilypad() {
        return lilypad;
    }

    public boolean isEmpty() {
        return fixed.isEmpty() && palettePaths.isEmpty() && fixedNamePalettePaths.isEmpty()
                && biomeFixed.isEmpty()
                && sky == null && fog == null && lilypad == null;
    }
}
