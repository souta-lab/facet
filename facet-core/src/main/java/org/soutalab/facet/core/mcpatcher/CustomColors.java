package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * MCPatcher Custom Colors (MP-5, q-facet-v041-0044): the parsed
 * {@code color.properties} plus the pack colormaps, and the biome
 * colour resolution the terrain/item colour paths consult instead of
 * the vanilla tables.
 *
 * <p>Grammar currently honoured by Facet. Note this is not the
 * OptiFine {@code color.properties} grammar real packs ship
 * ({@code particle.*}, {@code potion.*}, ...); those keys are
 * recorded by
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
 *       colormap for that biome (biome name lower case, with or
 *       without a namespace: the namespace is dropped, as
 *       {@link #resolve} drops it from the name it looks up).</li>
 *   <li>{@code map.<name>} / {@code dye.<name>} — the era fixed
 *       colours for the vanilla map/dye tables (#2730), parsed here
 *       into table-index entries; the forge side swaps them into
 *       {@code MapColor}/{@code EnumDyeColor} at reload and restores
 *       the captured vanilla values on removal or failed reload.</li>
 *   <li>{@code sheep.<name>} — the era sheep-wool colours (#2743),
 *       parsed into dye-metadata entries beside {@code dye.*}; the
 *       forge side swaps them into vanilla's separate fleece table
 *       under the same reload contract. Sheep do not follow
 *       {@code dye.*}: the era keys and defaults are separate.
 *       {@code collar.*}/{@code text.*} stay unsupported.</li>
 *   <li>{@code lilypad} — the real OptiFine fixed hex colour for lily
 *       pads (round 23 F39, follow-up named in #2151), consumed at the
 *       existing block-colour seat, which the held/inventory item form
 *       also delegates through with no world/pos (round 23 F47); no
 *       palette/biome forms are invented for it.</li>
 *   <li>{@code palette.format} — {@code vanilla} (the default
 *       climate sampling) or {@code grid} (palette sampled by biome
 *       id and world height, {@link #resolveGrid}, #2742).</li>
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
        // The two dotted forms every key scan compares against,
        // built once per channel: parse() rescans every property
        // key once per channel and isHonoured() asks once per key,
        // and both used to rebuild key + "." (and key + ".palette"
        // on every prefix hit) as a fresh string per key checked,
        // only to compare it and throw it away. Strings are
        // immutable, so sharing the one instance cannot move a
        // ruling; the spellings are exactly the concatenations
        // they replace.
        final String prefix;
        final String paletteKey;

        Channel(String key) {
            this.key = key;
            this.prefix = key + ".";
            this.paletteKey = key + ".palette";
        }
    }

    // Enum.values() clones its array on every call, and this class
    // asked seven times over: five table lengths per instance, the
    // parse() loop, and isHonoured() once per property key in the
    // unsupported-key scan. Cache the one array instead. It is
    // private, never returned and never written, so sharing it
    // cannot move a channel or let a caller reorder the enum; the
    // tables below stay ordinal-indexed exactly as before.
    private static final Channel[] CHANNELS = Channel.values();

    // Channel is a 3-value enum, so its tables are ordinal-indexed
    // arrays: resolve() runs per grass/foliage/water block on the
    // IBlockColor path and should not hash-probe HashMaps keyed by
    // an enum it already holds. A fixed colour is -1 when absent:
    // parseHex only yields 0..0xFFFFFF, so -1 cannot collide with a
    // declared colour, including a declared 000000.
    private final int[] fixed = new int[CHANNELS.length];
    private final String[] palettePaths = new String[CHANNELS.length];
    private final String[] fixedNamePalettePaths = new String[CHANNELS.length];
    @SuppressWarnings("unchecked")
    private final Map<String, Integer>[] biomeFixed =
            new Map[CHANNELS.length];
    private final Colormap[] palettes = new Colormap[CHANNELS.length];
    // Slots filled across fixed/palettePaths/fixedNamePalettePaths/
    // biomeFixed, counted on each empty-to-filled transition so
    // isEmpty() stays O(1) on the per-block path. Installed palettes
    // do not count, exactly as the map sizes it replaces ruled.
    private int channelEntries;
    private final List<String> unsupportedKeys = new ArrayList<>();
    // map.*/dye.* entries by vanilla table index (MapColor
    // colorIndex / EnumDyeColor metadata), frozen at parse: the
    // reload-time swap reads them once per install, never per frame.
    private Map<Integer, Integer> mapColors = Map.of();
    private Map<Integer, Integer> dyeColors = Map.of();
    private Map<Integer, Integer> sheepColors = Map.of();
    private Integer sky;
    private Integer fog;
    private Integer lilypad;
    private String paletteFormat;

    private CustomColors() {
        java.util.Arrays.fill(fixed, -1);
    }

    public static CustomColors parse(McPatcherProperties props) {
        CustomColors out = new CustomColors();
        for (Channel channel : CHANNELS) {
            Integer colour = parseHex(value(props, channel.key));
            if (colour != null) {
                out.fixed[channel.ordinal()] = colour;
                out.channelEntries++;
            }
            String palette = value(props, channel.paletteKey);
            if (palette != null && !isAsciiBlank(palette)) {
                String declared = asciiTrim(palette);
                if (!hasTraversalSegment(declared)) {
                    out.palettePaths[channel.ordinal()] = declared;
                    out.channelEntries++;
                }
            }
            Map<String, Integer> perBiome = new HashMap<>();
            java.util.Set<String> canonicalBiomes = new java.util.HashSet<>();
            for (Map.Entry<String, java.util.List<String>> e : props.asMap().entrySet()) {
                // The channel segment is a known key, recognised in any
                // case like the bare channel key; the biome segment
                // after it is lowercased below either way.
                if (!startsWithAsciiIgnoreCase(e.getKey(), channel.prefix)
                        || equalsAsciiIgnoreCase(e.getKey(), channel.paletteKey)) {
                    continue;
                }
                if (e.getValue().isEmpty()) {
                    continue;
                }
                Integer biomeColour = parseHex(e.getValue().get(e.getValue().size() - 1));
                String biome = perBiomeName(e.getKey(), channel.prefix.length());
                // An empty biome segment (grass.=RRGGBB, or a namespace
                // with nothing after it) can never match the name
                // resolve() looks up; storing it under "" would count
                // the key honoured while the colour stays dead.
                if (biomeColour != null && !biome.isEmpty()) {
                    // The exact lowercase spelling wins when both ship,
                    // as value() already rules for the bare keys: a
                    // later WATER.PLAINS (or namespaced/trimmed segment)
                    // must not override water.plains just by coming
                    // after it in the file. Non-canonical spellings
                    // among themselves keep last-in-file order.
                    boolean canonical = e.getKey().equals(channel.prefix + biome);
                    if (canonical || !canonicalBiomes.contains(biome)) {
                        perBiome.put(biome, biomeColour);
                        if (canonical) {
                            canonicalBiomes.add(biome);
                        }
                    }
                }
            }
            if (!perBiome.isEmpty()) {
                out.biomeFixed[channel.ordinal()] = perBiome;
                out.channelEntries++;
            }
        }
        out.mapColors = parseTableColors(props, "map", MAP_NAMES, MAP_ALIASES);
        out.dyeColors = parseTableColors(props, "dye", DYE_NAMES, DYE_ALIASES);
        out.sheepColors = parseTableColors(props, "sheep", DYE_NAMES, DYE_ALIASES);
        out.sky = parseHex(value(props, "sky"));
        out.fog = parseHex(value(props, "fog"));
        out.lilypad = parseHex(value(props, "lilypad"));
        out.paletteFormat = parsePaletteFormat(value(props, "palette.format"));
        out.collectUnsupportedKeys(props);
        return out;
    }

    // Vanilla 1.12.2 MapColor entries in colorIndex order, under
    // the names color.properties writes for them: index 8 is SNOW
    // (map.white), 15 ADOBE (map.orange), 22 SILVER
    // (map.light_gray), and 36..51 the stained-hardened-clay
    // (terracotta) entries in dye order. Names with no 1.12.2 entry
    // (map.podzol, the crimson/warped family) stay unsupported.
    private static final String[] MAP_NAMES = {
            "air", "grass", "sand", "cloth", "tnt", "ice", "iron",
            "foliage", "white", "clay", "dirt", "stone", "water",
            "wood", "quartz", "orange", "magenta", "light_blue",
            "yellow", "lime", "pink", "gray", "light_gray", "cyan",
            "purple", "blue", "brown", "green", "red", "black",
            "gold", "diamond", "lapis", "emerald", "obsidian",
            "netherrack", "white_terracotta", "orange_terracotta",
            "magenta_terracotta", "light_blue_terracotta",
            "yellow_terracotta", "lime_terracotta", "pink_terracotta",
            "gray_terracotta", "light_gray_terracotta",
            "cyan_terracotta", "purple_terracotta", "blue_terracotta",
            "brown_terracotta", "green_terracotta", "red_terracotta",
            "black_terracotta",
    };

    // EnumDyeColor entries in metadata order; index 8 is SILVER.
    private static final String[] DYE_NAMES = {
            "white", "orange", "magenta", "light_blue", "yellow",
            "lime", "pink", "gray", "light_gray", "cyan", "purple",
            "blue", "brown", "green", "red", "black",
    };

    // Era alias spellings packs ship for the same entries, as the
    // OptiFine sample file lists them, plus the 1.12.2
    // stained-hardened-clay spelling of the terracotta entries.
    private static final Map<String, String> MAP_ALIASES = Map.ofEntries(
            Map.entry("snow", "white"),
            Map.entry("adobe", "orange"),
            Map.entry("silver", "light_gray"),
            Map.entry("lightblue", "light_blue"),
            Map.entry("white_stained_hardened_clay", "white_terracotta"),
            Map.entry("orange_stained_hardened_clay", "orange_terracotta"),
            Map.entry("magenta_stained_hardened_clay", "magenta_terracotta"),
            Map.entry("light_blue_stained_hardened_clay", "light_blue_terracotta"),
            Map.entry("yellow_stained_hardened_clay", "yellow_terracotta"),
            Map.entry("lime_stained_hardened_clay", "lime_terracotta"),
            Map.entry("pink_stained_hardened_clay", "pink_terracotta"),
            Map.entry("gray_stained_hardened_clay", "gray_terracotta"),
            Map.entry("silver_stained_hardened_clay", "light_gray_terracotta"),
            Map.entry("light_gray_stained_hardened_clay", "light_gray_terracotta"),
            Map.entry("cyan_stained_hardened_clay", "cyan_terracotta"),
            Map.entry("purple_stained_hardened_clay", "purple_terracotta"),
            Map.entry("blue_stained_hardened_clay", "blue_terracotta"),
            Map.entry("brown_stained_hardened_clay", "brown_terracotta"),
            Map.entry("green_stained_hardened_clay", "green_terracotta"),
            Map.entry("red_stained_hardened_clay", "red_terracotta"),
            Map.entry("black_stained_hardened_clay", "black_terracotta"));

    private static final Map<String, String> DYE_ALIASES = Map.of(
            "silver", "light_gray",
            "lightblue", "light_blue");

    /**
     * The table index the {@code map.}/{@code dye.} name segment at
     * {@code key[start, key.length())} names, or -1. Scanned in
     * place: every caller used to copy the segment out of the key
     * with {@code substring}, then pay an {@code asciiTrim} copy
     * when it was padded and an {@code asciiLowerCase} copy when it
     * carried a capital, only to compare the result against the
     * fixed name/alias tables and throw it away (twice per key:
     * once parsing the table, once in the unsupported-key scan).
     * The ASCII-whitespace bounds are found in the key itself and
     * the region is compared ASCII-case-insensitively, so the
     * rulings are unchanged: ASCII pads land, control/em-space
     * pads stay inside the bounds and miss, and a Kelvin-sign or
     * other Unicode-fold spelling never folds to a table name.
     * An alias spelling names its target entry exactly as the
     * old alias-map lookup ruled.
     */
    private static int tableIndex(String key, int start, String[] names,
                                  Map<String, String> aliases) {
        int end = key.length();
        while (start < end && isAsciiWhitespace(key.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(key.charAt(end - 1))) {
            end--;
        }
        for (Map.Entry<String, String> alias : aliases.entrySet()) {
            if (regionEqualsAsciiIgnoreCase(key, start, end, alias.getKey())) {
                for (int i = 0; i < names.length; i++) {
                    if (names[i].equals(alias.getValue())) {
                        return i;
                    }
                }
                return -1;
            }
        }
        for (int i = 0; i < names.length; i++) {
            if (regionEqualsAsciiIgnoreCase(key, start, end, names[i])) {
                return i;
            }
        }
        return -1;
    }

    private static Map<Integer, Integer> parseTableColors(
            McPatcherProperties props, String prefix, String[] names,
            Map<String, String> aliases) {
        Map<Integer, Integer> out = new HashMap<>();
        java.util.Set<Integer> canonical = new java.util.HashSet<>();
        // Hoisted: the dotted form was rebuilt per property key.
        String dotted = prefix + ".";
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (!startsWithAsciiIgnoreCase(e.getKey(), dotted)
                    || e.getValue().isEmpty()) {
                continue;
            }
            int index = tableIndex(e.getKey(), prefix.length() + 1,
                    names, aliases);
            Integer colour = parseHex(e.getValue().get(e.getValue().size() - 1));
            if (index < 0 || colour == null) {
                continue;
            }
            // The exact canonical spelling wins when both ship, as
            // value() already rules for the bare keys; alias and
            // case-variant spellings among themselves keep
            // last-in-file order and never override the canonical.
            boolean exact = e.getKey().equals(dotted + names[index]);
            if (exact || !canonical.contains(index)) {
                out.put(index, colour);
                if (exact) {
                    canonical.add(index);
                }
            }
        }
        return Map.copyOf(out);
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
            if (equalsAsciiIgnoreCase(e.getKey(), key) && !e.getValue().isEmpty()) {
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
        // Compare the trimmed region in place and hand back the
        // canonical literal: the old body paid an asciiTrim substring
        // copy plus a toLowerCase copy per call (parse() and the
        // unsupported-key scan both ask) only to compare against two
        // fixed words and return the copy. ASCII-only folding is the
        // same ruling here, not a narrower one: no non-ASCII character
        // lower-cases to a letter of "vanilla"/"grid" (the Kelvin sign
        // folds to k, which neither word contains; dotted capital I
        // folds to i plus a combining dot, never plain i), so a
        // lookalike spelling stays garbled exactly as before. The
        // trim bounds keep the ASCII-whitespace ruling asciiTrim
        // documents below.
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        // The two spellings have distinct lengths: dispatch on the
        // trimmed length so only the candidate of that length is
        // compared, instead of trying both in sequence.
        return switch (end - start) {
            case 7 -> regionEqualsAsciiIgnoreCase(s, start, end, "vanilla") ? "vanilla" : null;
            case 4 -> regionEqualsAsciiIgnoreCase(s, start, end, "grid") ? "grid" : null;
            default -> null;
        };
    }

    private static boolean regionEqualsAsciiIgnoreCase(
            String text, int start, int end, String word) {
        if (end - start != word.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (asciiLower(text.charAt(start + i)) != word.charAt(i)) {
                return false;
            }
        }
        return true;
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
        // Scan the trimmed region in place and accumulate the value:
        // parse() asks once per declared colour (each channel, every
        // per-biome entry, every map.*/dye.* entry) and the
        // unsupported-key scan asks again for each of those keys, so
        // the old body paid an asciiTrim substring copy per call, a
        // second substring for the '#' spelling, and then let
        // parseInt walk the copy. The trim bounds keep the
        // ASCII-whitespace ruling asciiTrim documents above, so
        // control padding stays in the token and garbles it.
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        if (start < end && s.charAt(start) == '#') {
            start++;
        }
        if (end - start != 6) {
            return null;
        }
        // ASCII hex digits only: parseInt would otherwise accept a
        // leading sign ("-12345") as a signed colour, and
        // Character.digit also accepts Unicode digits and fullwidth
        // A-F, decoding a garbled colour the grammar never wrote.
        int value = 0;
        for (int i = start; i < end; i++) {
            char c = s.charAt(i);
            int digit;
            if (c >= '0' && c <= '9') {
                digit = c - '0';
            } else if (c >= 'a' && c <= 'f') {
                digit = c - 'a' + 10;
            } else if (c >= 'A' && c <= 'F') {
                digit = c - 'A' + 10;
            } else {
                return null;
            }
            value = (value << 4) | digit;
        }
        return value;
    }

    /** The colormap path a pack declared for a channel, or null. */
    public String palettePath(Channel channel) {
        return palettePaths[channel.ordinal()];
    }

    // Known keys are fixed ASCII words recognised in any ASCII case.
    // equalsIgnoreCase/regionMatches(ignoreCase) also fold Unicode
    // case, so a long-s or dotless-i spelling of grass/lilypad landed as
    // the known key instead of staying unsupported like any other
    // mistyped key. Match ASCII-only. The biome segment after a
    // channel prefix and the lookup name are lowercased ASCII-only
    // too: String.toLowerCase also folds the Kelvin sign (U+212A)
    // to k, so a kelvin-spelled biome key matched the real biome
    // instead of staying a differing name.
    private static boolean equalsAsciiIgnoreCase(String a, String b) {
        return a.length() == b.length() && startsWithAsciiIgnoreCase(a, b);
    }

    private static boolean startsWithAsciiIgnoreCase(String text, String prefix) {
        if (text.length() < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (asciiLower(text.charAt(i)) != asciiLower(prefix.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    // Package-private so the contract test can pin the no-allocation
    // ruling. resolve() runs per grass/foliage/water block on the
    // IBlockColor path and lowers the biome name it looks up, and
    // registry biome names are already lowercase in the common case,
    // but the old body built a StringBuilder and a fresh String for
    // every lookup regardless. Scan first and hand the input back
    // unchanged when no ASCII uppercase is present; strings are
    // immutable, so sharing the instance cannot move the lookup key
    // or the per-biome map key perBiomeName stores. Only an uppercase
    // spelling pays for the folded copy, seeded with the prefix
    // already scanned.
    static String asciiLowerCase(String text) {
        return asciiLowerCase(text, 0, text.length());
    }

    // Bounds form: the region text[start, end) lowered in one copy.
    // Callers used to substring the region out first and lower that
    // copy, so an uppercase region paid for both copies; a lowercase
    // region is the substring itself, and the whole string keeps the
    // no-allocation path above.
    static String asciiLowerCase(String text, int start, int end) {
        int firstUpper = -1;
        for (int i = start; i < end; i++) {
            char c = text.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                firstUpper = i;
                break;
            }
        }
        if (firstUpper < 0) {
            return start == 0 && end == text.length()
                    ? text : text.substring(start, end);
        }
        StringBuilder out = new StringBuilder(end - start);
        out.append(text, start, firstUpper);
        for (int i = firstUpper; i < end; i++) {
            out.append(asciiLower(text.charAt(i)));
        }
        return out.toString();
    }

    // Package-private so the contract test can pin the ruling. The
    // lookup key drops any namespace: prefix, but both callers used
    // to lower the whole name first and cut the namespace off after,
    // so an uppercase namespace (MINECRAFT:plains) paid a
    // StringBuilder copy of namespace and tail together plus a
    // substring copy of the tail, and an uppercase tail paid for a
    // builder seeded with the namespace too. ASCII lowering never
    // creates or removes a colon, so the first colon of the raw
    // name is the first colon of the lowered name: cut there first
    // and lower only the tail, from its bounds in the name itself:
    // cutting the tail out with substring first copied it, and an
    // uppercase tail then paid a second copy to lower it. A lowercase
    // tail is the substring itself, and a bare name keeps the
    // no-allocation path above.
    static String biomeLookupName(String biomeName) {
        int colon = biomeName.indexOf(':');
        return asciiLowerCase(biomeName, colon >= 0 ? colon + 1 : 0,
                biomeName.length());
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
            if (path != null && !isAsciiBlank(path)
                    && fixedNamePalettePaths[channel.ordinal()] == null) {
                fixedNamePalettePaths[channel.ordinal()] = path;
                channelEntries++;
            }
        });
    }

    /** The fixed-name colormap pack path for a channel, or null. */
    public String fixedNamePalettePath(Channel channel) {
        return fixedNamePalettePaths[channel.ordinal()];
    }

    /** Supplies the decoded colormap for a channel (loader side). */
    public void installPalette(Channel channel, Colormap colormap) {
        if (colormap != null) {
            palettes[channel.ordinal()] = colormap;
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
        int slot = channel.ordinal();
        Map<String, Integer> perBiome = biomeFixed[slot];
        if (perBiome != null && biomeName != null) {
            Integer colour = perBiome.get(biomeLookupName(biomeName));
            if (colour != null) {
                return colour;
            }
        }
        Colormap palette = palettes[slot];
        if (palette != null) {
            return palette.colorAt(temperature, rainfall);
        }
        int colour = fixed[slot];
        return colour >= 0 ? colour : vanillaFallback;
    }

    /**
     * The grid-format counterpart of {@link #resolve} (#2742),
     * consulted only when the pack declared
     * {@code palette.format=grid}: the palette is sampled by biome
     * id and world height instead of climate, beside the climate
     * path so vanilla-format packs pay nothing and keep the exact
     * {@code resolve} behaviour. Resolution order otherwise matches
     * {@code resolve}: per-biome fixed colour, then the grid
     * palette, then the channel's fixed colour, then the caller's
     * vanilla fallback. A negative {@code biomeId} means the biome
     * has no era id to index a column with: the palette step is
     * skipped rather than climate-sampled (a different colour logic
     * than the pack declared), so the answer is the fixed colour
     * when one ships and the vanilla fallback otherwise; the caller
     * warns once per pack for that fallback.
     */
    public int resolveGrid(Channel channel, String biomeName, int biomeId,
                           int worldY, int vanillaFallback) {
        int slot = channel.ordinal();
        Map<String, Integer> perBiome = biomeFixed[slot];
        if (perBiome != null && biomeName != null) {
            Integer colour = perBiome.get(biomeLookupName(biomeName));
            if (colour != null) {
                return colour;
            }
        }
        Colormap palette = palettes[slot];
        if (palette != null && biomeId >= 0) {
            return palette.colorAtGrid(biomeId, worldY);
        }
        int colour = fixed[slot];
        return colour >= 0 ? colour : vanillaFallback;
    }

    /** Whether the pack declared the era grid palette format. */
    public boolean isGridFormat() {
        return "grid".equals(paletteFormat);
    }

    /**
     * Whether a channel carries grid content a null-world/position
     * caller actually loses (#2742): an installed palette or a fixed
     * colour. A grid pack governing only other channels (a sky-only
     * pack, say) has nothing to fall back from on this channel, so
     * the caller must not warn about it.
     */
    public boolean hasGridContent(Channel channel) {
        int slot = channel.ordinal();
        return palettes[slot] != null || fixed[slot] >= 0;
    }

    /**
     * Whether a grid resolve with no era biome id truly reaches the
     * caller's vanilla fallback for this biome (#2742): a palette is
     * installed but cannot be indexed, and neither a per-biome fixed
     * colour nor the channel fixed colour answers instead. When this
     * is false the caller must not claim a vanilla fallback.
     */
    public boolean gridFallbackReachesVanilla(Channel channel, String biomeName) {
        int slot = channel.ordinal();
        if (palettes[slot] == null || fixed[slot] >= 0) {
            return false;
        }
        Map<String, Integer> perBiome = biomeFixed[slot];
        return perBiome == null || biomeName == null
                || !perBiome.containsKey(biomeLookupName(biomeName));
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

    /**
     * The biome name a per-biome key segment names: trimmed, ASCII
     * lower-cased, and any {@code namespace:} prefix dropped, exactly
     * as {@link #resolve} normalises the name it looks up. A segment
     * carrying a namespace (written with an escaped colon,
     * {@code grass.minecraft\:plains}, since a bare colon separates
     * key from value) was stored whole, so it never matched the
     * namespace-free lookup and the colour stayed dead while the key
     * counted as honoured; a namespace with nothing after it names
     * no biome at all.
     */
    // Package-private so the contract test can pin the ruling. The
    // segment is key[start, key.length()): both callers used to copy
    // it out of the key with substring, asciiTrim copied it again
    // when padded, and biomeLookupName copied the tail after any
    // namespace colon (twice when the tail carried a capital), all
    // to store or emptiness-test one normalised name. The trim bounds
    // and the first colon are found in the key itself and the tail
    // is lowered from those bounds in one copy, so the rulings are
    // unchanged: ASCII pads trim, control/em-space pads stay inside
    // the bounds, and a Kelvin-sign spelling never folds.
    static String perBiomeName(String key, int start) {
        int end = key.length();
        while (start < end && isAsciiWhitespace(key.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(key.charAt(end - 1))) {
            end--;
        }
        int colon = -1;
        for (int i = start; i < end; i++) {
            if (key.charAt(i) == ':') {
                colon = i;
                break;
            }
        }
        return asciiLowerCase(key, colon >= 0 ? colon + 1 : start, end);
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
     * {@code \} as a separator. Scanned in place: the old
     * {@code replace('\\', '/').split("/")} allocated a folded copy, a
     * segment array and one string per segment on every declared path
     * checked at pack load, to answer a two-character segment question.
     * A segment is exactly the run between separators (or the ends), so
     * {@code ...}, {@code ..a} and {@code a..} stay ordinary names and
     * empty segments from doubled or trailing separators match nothing,
     * exactly as the split ruled.
     */
    private static boolean hasTraversalSegment(String path) {
        int start = 0;
        for (int i = 0; i <= path.length(); i++) {
            if (i == path.length() || path.charAt(i) == '/' || path.charAt(i) == '\\') {
                if (i - start == 2 && path.charAt(start) == '.'
                        && path.charAt(start + 1) == '.') {
                    return true;
                }
                start = i + 1;
            }
        }
        return false;
    }

    private boolean isHonoured(String key, String value) {
        for (Channel channel : CHANNELS) {
            if (equalsAsciiIgnoreCase(key, channel.key)) {
                return parseHex(value) != null;
            }
            if (equalsAsciiIgnoreCase(key, channel.paletteKey)) {
                return value != null && !isAsciiBlank(value) && !hasTraversalSegment(asciiTrim(value));
            }
            if (startsWithAsciiIgnoreCase(key, channel.prefix)) {
                return !perBiomeName(key, channel.key.length() + 1).isEmpty()
                        && parseHex(value) != null;
            }
        }
        if (startsWithAsciiIgnoreCase(key, "map.")) {
            return tableIndex(key, 4, MAP_NAMES, MAP_ALIASES) >= 0
                    && parseHex(value) != null;
        }
        if (startsWithAsciiIgnoreCase(key, "dye.")) {
            return tableIndex(key, 4, DYE_NAMES, DYE_ALIASES) >= 0
                    && parseHex(value) != null;
        }
        if (startsWithAsciiIgnoreCase(key, "sheep.")) {
            return tableIndex(key, 6, DYE_NAMES, DYE_ALIASES) >= 0
                    && parseHex(value) != null;
        }
        if (equalsAsciiIgnoreCase(key, "lilypad")) {
            return parseHex(value) != null;
        }
        if (equalsAsciiIgnoreCase(key, "palette.format")) {
            // vanilla is the climate sampling resolve() performs;
            // grid is the biome-id/height sampling resolveGrid()
            // performs (#2742). Garbled values stay unsupported.
            return parsePaletteFormat(value) != null;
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
     * {@code "grid"}), or null when undeclared/garbled. Vanilla is
     * the climate sampling {@link #resolve} performs; grid is the
     * biome-id/height sampling {@link #resolveGrid} performs.
     */
    public String paletteFormat() {
        return paletteFormat;
    }

    /** The pack's fixed lily-pad colour, or null when undeclared/garbled. */
    public Integer lilypad() {
        return lilypad;
    }

    /** Pack {@code map.*} colours by MapColor index; empty when none ship. */
    public Map<Integer, Integer> mapColors() {
        return mapColors;
    }

    /** Pack {@code dye.*} colours by EnumDyeColor metadata; empty when none ship. */
    public Map<Integer, Integer> dyeColors() {
        return dyeColors;
    }

    /** Pack {@code sheep.*} colours by dye metadata; empty when none ship. */
    public Map<Integer, Integer> sheepColors() {
        return sheepColors;
    }

    public boolean isEmpty() {
        return channelEntries == 0 && mapColors.isEmpty() && dyeColors.isEmpty()
                && sheepColors.isEmpty()
                && sky == null && fog == null && lilypad == null;
    }
}
