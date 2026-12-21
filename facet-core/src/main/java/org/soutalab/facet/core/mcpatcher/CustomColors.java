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
            Integer colour = parseHex(props.get(channel.key));
            if (colour != null) {
                out.fixed.put(channel, colour);
            }
            String palette = props.get(channel.key + ".palette");
            if (palette != null && !palette.isBlank()) {
                String declared = palette.trim();
                if (!hasTraversalSegment(declared)) {
                    out.palettePaths.put(channel, declared);
                }
            }
            Map<String, Integer> perBiome = new HashMap<>();
            for (Map.Entry<String, java.util.List<String>> e : props.asMap().entrySet()) {
                String prefix = channel.key + ".";
                if (!e.getKey().startsWith(prefix) || e.getKey().equals(channel.key + ".palette")) {
                    continue;
                }
                if (e.getValue().isEmpty()) {
                    continue;
                }
                Integer biomeColour = parseHex(e.getValue().get(e.getValue().size() - 1));
                if (biomeColour != null) {
                    perBiome.put(e.getKey().substring(prefix.length()).toLowerCase(Locale.ROOT), biomeColour);
                }
            }
            if (!perBiome.isEmpty()) {
                out.biomeFixed.put(channel, perBiome);
            }
        }
        out.sky = parseHex(props.get("sky"));
        out.fog = parseHex(props.get("fog"));
        out.lilypad = parseHex(props.get("lilypad"));
        out.paletteFormat = parsePaletteFormat(props.get("palette.format"));
        out.collectUnsupportedKeys(props);
        return out;
    }

    /** Era {@code palette.format} values; null when absent or garbled. */
    static String parsePaletteFormat(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim().toLowerCase(Locale.ROOT);
        return t.equals("vanilla") || t.equals("grid") ? t : null;
    }

    /** Hex colour: {@code RRGGBB} or {@code #RRGGBB}; null when absent or garbled. */
    static Integer parseHex(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        if (t.startsWith("#")) {
            t = t.substring(1);
        }
        if (t.length() != 6) {
            return null;
        }
        // Digits only: parseInt would otherwise accept a leading
        // sign ("-12345") as a signed colour instead of garbled.
        for (int i = 0; i < t.length(); i++) {
            if (Character.digit(t.charAt(i), 16) < 0) {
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
            if (path != null && !path.isBlank()) {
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
            if (key.equals(channel.key)) {
                return parseHex(value) != null;
            }
            if (key.equals(channel.key + ".palette")) {
                return value != null && !value.isBlank() && !hasTraversalSegment(value.trim());
            }
            if (key.startsWith(channel.key + ".")) {
                return parseHex(value) != null;
            }
        }
        if (key.equals("lilypad")) {
            return parseHex(value) != null;
        }
        if (key.equals("palette.format")) {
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
