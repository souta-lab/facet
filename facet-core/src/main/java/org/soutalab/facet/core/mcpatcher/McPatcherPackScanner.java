package org.soutalab.facet.core.mcpatcher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * MP-11 pack scanner: enumerates the MCPatcher rule files of one pack
 * and parses them into the grammar core's rule records.
 *
 * <p>Layout: {@code assets/<namespace>/<root>/<kind>/...} where
 * {@code root} is {@code mcpatcher} (Facet's primary spelling) or
 * {@code optifine} (the compatibility spelling), and {@code kind} is
 * {@code ctm} or {@code cit}. When the same relative rule file exists
 * under both roots of one namespace, the {@code mcpatcher} copy wins
 * and the {@code optifine} copy is not scanned twice. Files are
 * processed in alphabetical path order, which is the order the grammar
 * gives competing rules.</p>
 *
 * <p>Unparseable or unreadable files are skipped and stay visible in
 * {@link Result#skipped()}; nothing is silently half-parsed. Known
 * OptiFine/MCPatcher features Facet does not implement yet (natural
 * textures, custom GUI/animations/lightmap) are
 * recorded in {@link Result#unsupported()} so the caller can warn once
 * per reload instead of the pack silently half-applying. Emissive
 * {@code *_e.png} sheets are implemented (#2158) and ride the index as
 * {@link McPatcherPackIndex#emissiveTextures()} pairs instead, as is a
 * valid custom suffix declared in {@code emissive.properties} (#2605);
 * an invalid declaration keeps the default pairing and stays reported.</p>
 */
public final class McPatcherPackScanner {

    private McPatcherPackScanner() {
    }

    /**
     * Every CTM rule key a Facet consumer reads. A key outside this set
     * (a typo like {@code matchBlock=}, or a condition Facet has not
     * implemented) used to be silently ignored, so the rule applied
     * wider than the pack wrote it with no visible reason. Such keys
     * are recorded in {@link Result#unsupported()} so the caller warns
     * once per reload naming them; the rule still applies, because
     * harmless extra keys in real packs must not break them (CIT, where
     * an unknown key is a matching condition, refuses whole instead).
     * {@code name=}/{@code ctm.*} are refused earlier and never reach
     * this check.
     */
    private static final Set<String> KNOWN_CTM_KEYS = Set.of(
            "method", "tiles", "connect", "matchTiles", "matchBlocks",
            "faces", "biomes", "minHeight", "maxHeight", "heights",
            "weights", "innerSeams", "symmetry", "linked", "weight",
            "randomLoops", "width", "height", "metadata",
            "tintIndex", "tintBlock", "layer");

    /**
     * {@code refusals} maps the path of each rule that was refused to the reason, so a
     * caller can log it; every refused path is also in {@code skipped}. {@code unsupported}
     * lists the known-but-unimplemented pack features found in the pack, aggregated per
     * feature and root, so a caller can warn about them once per reload.
     */
    public record Result(McPatcherPackIndex index, List<String> skipped, Map<String, String> refusals,
                         List<String> unsupported) {
        public Result(McPatcherPackIndex index, List<String> skipped) {
            this(index, skipped, Map.of(), List.of());
        }
    }

    public static Result scan(PackResourceSource source) throws IOException {
        return scan(source, LegacyNumericIdResolver.NONE);
    }

    /**
     * Scan with the live registry behind legacy numeric ids (#2768): bare
     * numeric {@code matchBlocks=} / {@code items=} tokens and the
     * {@code block<N>.properties} filename form resolve to registry names
     * here, at scan time, through the one shared resolver. A numeric token
     * that does not resolve refuses its rule by name instead of installing
     * as a never-matching {@code minecraft:<id>}.
     */
    public static Result scan(PackResourceSource source, LegacyNumericIdResolver numericIds)
            throws IOException {
        List<String> allPaths = source.paths();
        List<String> candidates = new ArrayList<>();
        for (String path : allPaths) {
            if (parseLayout(path) != null) {
                candidates.add(path);
            }
        }
        candidates.sort(Comparator.naturalOrder());

        List<ScannedCtmRule> ctm = new ArrayList<>();
        List<CitRule> cit = new ArrayList<>();
        CustomColors colors = null;
        List<String> scanned = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        Map<String, String> refusals = new LinkedHashMap<>();
        List<String> undrawnOverlays = new ArrayList<>();
        List<String> citGlobal = new ArrayList<>();
        List<String> unknownCtmKeys = new ArrayList<>();
        for (String path : candidates) {
            Layout l = parseLayout(path);
            // mcpatcher/ shadows optifine/ for the same namespace + subpath.
            if (l.root().equals("optifine") && hasMcpatcherTwin(candidates, l)) {
                continue;
            }
            McPatcherProperties props;
            try {
                byte[] bytes = source.read(path);
                if (bytes == null) {
                    skipped.add(path);
                    continue;
                }
                props = McPatcherProperties.parse(new InputStreamReader(
                        new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
            } catch (IOException | RuntimeException e) {
                // Unreadable (e.g. corrupt zip entry) or unparseable: skip
                // this file only, per the class contract, instead of
                // abandoning every remaining candidate.
                skipped.add(path);
                continue;
            }
            scanned.add(path);
            if (l.kind().equals("citglobal")
                    || (l.kind().equals("cit") && l.subpath().equals("cit/cit.properties"))) {
                // The global CIT config (method/cap/fade/useGlint) governs
                // type=enchantment blending and the default glint, neither
                // of which Facet implements (only type=armor rules run).
                // It is not a rule: parsing cit/cit.properties as one
                // refused it as a bogus type=item rule, and the root form
                // was invisible. Record the keys present so the caller
                // warns once naming them; an empty file asks for nothing
                // and stays silent. Support follows type=enchantment.
                List<String> keys = props.asMap().keySet().stream().sorted().toList();
                if (!keys.isEmpty()) {
                    citGlobal.add("CIT global properties (" + path + ": "
                            + String.join(", ", keys)
                            + " — enchantment blending/glint config is not implemented)");
                }
            } else if (l.kind().equals("color")) {
                // One color.properties per root wins by the twin rule above; a second
                // namespace's file does not exist in practice (the file is global),
                // so the first in path order is kept and later ones stay scanned-only.
                if (colors == null) {
                    colors = CustomColors.parse(props);
                }
            } else if (l.kind().equals("ctm")) {
                // name=/ctm.* keys are a rule form Facet does not implement;
                // refusing whole is right, but skipped() alone reaches the
                // caller at debug only, so the pack half-applied silently.
                // Record the reason like a CIT refusal so it warns once.
                List<String> unimplemented = props.asMap().keySet().stream()
                        .filter(key -> key.equals("name") || key.startsWith("ctm."))
                        .sorted()
                        .toList();
                if (!unimplemented.isEmpty()) {
                    skipped.add(path);
                    refusals.put(path, "unimplemented CTM key(s) " + unimplemented);
                    continue;
                }
                // Range-expansion total budget (#2773 ruling): repeated
                // individually-legal wide tokens expand unbounded in sum,
                // paid here in sprite paths and again in CtmRule tiles/
                // weights. Refuse the rule whole, named, before expanding
                // tiles= or the metadata= seat that shares the shape.
                String budgetRefusal = TileRef.budgetRefusal("tiles", props.tokens("tiles"));
                if (budgetRefusal == null) {
                    budgetRefusal = TileRange.budgetRefusal("metadata", props.tokens("metadata"));
                }
                if (budgetRefusal != null) {
                    skipped.add(path);
                    refusals.put(path, budgetRefusal);
                    continue;
                }
                // A garbled or negative weights= token silently became 1
                // or 0 in TileRange.weights, and a present-but-empty value
                // read as all 1s, so random picks applied different shares
                // than the pack asked for; refuse the rule whole, named,
                // mirroring the Random Entities weights.N seat.
                String weightsRefusal = CtmRule.weightsRefusal(props);
                if (weightsRefusal != null) {
                    skipped.add(path);
                    refusals.put(path, weightsRefusal);
                    continue;
                }
                String dir = path.substring(0, path.lastIndexOf('/'));
                String assetsRoot = "assets/" + l.namespace();
                List<TileRef> tiles = TileRef.expand(props.tokens("tiles"), dir, assetsRoot);
                CtmRule parsed = CtmRule.parse(props, path);
                // A blank heights= read as absent and widened the rule to
                // the legacy pair / unbounded; refuse it whole, named,
                // like a blank faces=/biomes=.
                String heightsRefusal = CtmRule.heightsRefusal(props);
                if (heightsRefusal != null) {
                    skipped.add(path);
                    refusals.put(path, heightsRefusal);
                    continue;
                }
                // An unparseable heights= drops the rule: matching at every
                // height would render a broken pack wrong instead of falling
                // back to the face's normal texture.
                if (parsed.heights() == null) {
                    skipped.add(path);
                    continue;
                }
                // The legacy minHeight/maxHeight pair is replaced by a heights= list;
                // without one, a bound that is not a number would read as "no bound".
                if (parsed.heights().isEmpty() && CtmRule.legacyHeightBoundUnparseable(props)) {
                    skipped.add(path);
                    continue;
                }
                // An unknown connect= joins by block name under the old
                // default, rendering a broken pack wrong; refuse it like
                // an unknown method= (tileCountMatches below).
                if (parsed.connect() == CtmRule.Connect.UNKNOWN) {
                    skipped.add(path);
                    continue;
                }
                // randomLoops= decorrelates random picks; a garbled, negative or
                // oversized value would silently pick differently than the pack
                // asked for, so the rule is refused instead.
                if (CtmRule.randomLoopsInvalid(props)) {
                    skipped.add(path);
                    continue;
                }
                // An invalid faces=/biomes= token silently never matched,
                // read as unrestricted when empty, or widened an inverted
                // biome list to every biome; refuse the rule whole, named.
                String facesBiomesRefusal = CtmRule.facesBiomesRefusal(props);
                if (facesBiomesRefusal != null) {
                    skipped.add(path);
                    refusals.put(path, facesBiomesRefusal);
                    continue;
                }
                // A present-but-garbled width/height/tintIndex/weight/
                // innerSeams/linked/symmetry reads as its default, so the
                // rule would apply with different matching than the pack
                // asked for; refuse it whole, named, like randomLoops.
                // Absent keys keep their defaults.
                String garbled = CtmRule.garbledKnownKey(props);
                if (garbled != null) {
                    skipped.add(path);
                    refusals.put(path, "garbled CTM key " + garbled
                            + " does not parse; the rule is refused instead of "
                            + "applying with the default value");
                    continue;
                }
                int repeatWidth = props.getInt("width", 1);
                int repeatHeight = props.getInt("height", 1);
                // method=repeat/overlay_repeat are the grammar forms whose dimensions are
                // load-bearing: the originals reject the rule outright when
                // width/height are missing or non-positive, or when the tile
                // count differs from width*height. Silently clamping to 1x1
                // (the old behaviour here) renders a broken pack wrong
                // instead of not at all, so the rule is skipped instead.
                // Compare in long: width=1073741825, height=4 wraps to 4 in
                // int, so a 4-tile rule passed this check and the selector
                // later computed a negative slot and crashed meshing.
                if ((parsed.method() == CtmRule.Method.REPEAT
                        || parsed.method() == CtmRule.Method.OVERLAY_REPEAT)
                        && (repeatWidth <= 0 || repeatHeight <= 0
                            || tiles.size() != (long) repeatWidth * repeatHeight)) {
                    skipped.add(path);
                    continue;
                }
                // A fixed-count method with the wrong tile count renders
                // partially (slots past the list fall back, missing slots
                // never draw) instead of refusing; skip it like repeat.
                if (!tileCountMatches(parsed.method(), tiles.size())) {
                    skipped.add(path);
                    continue;
                }
                boolean cutoutOverlay = props.getInt("tintIndex", -1) == -1
                        && props.get("tintBlock") == null
                        && (props.get("layer") == null || "cutout_mipped".equals(props.get("layer"))
                            || "cutout".equals(props.get("layer")));
                // An overlay rule the cutout second-quad route cannot draw
                // (tinted, or on a non-cutout layer) yields NO_TILE for every
                // face; record it so the caller warns once per reload naming
                // the rule and reason instead of the pack silently
                // half-applying. Support stays queued behind the mesher seat.
                if (parsed.method().isOverlayVariant() && !cutoutOverlay) {
                    List<String> reasons = new ArrayList<>();
                    if (props.getInt("tintIndex", -1) != -1) {
                        reasons.add("tintIndex=" + props.get("tintIndex"));
                    }
                    if (props.get("tintBlock") != null) {
                        reasons.add("tintBlock=" + props.get("tintBlock"));
                    }
                    String layer = props.get("layer");
                    if (layer != null && !"cutout_mipped".equals(layer) && !"cutout".equals(layer)) {
                        reasons.add("layer=" + layer);
                    }
                    undrawnOverlays.add("CTM overlay not drawn (" + path + ": "
                            + String.join(", ", reasons)
                            + " — tinted/non-cutout overlays are not implemented)");
                }
                var matchBlocks = LegacyNumericIdResolver.resolve(
                        parsed.matchBlocks(), false, numericIds);
                if (matchBlocks.refusedToken() != null) {
                    skipped.add(path);
                    refusals.put(path, "matchBlocks=" + matchBlocks.refusedToken()
                            + " is a legacy numeric id that does not resolve");
                    continue;
                }
                parsed = parsed.withMatchBlocks(matchBlocks.tokens());
                List<String> inferred = inferMatchBlocks(path);
                Integer filenameId = filenameNumericId(path);
                if (parsed.matchBlocks().isEmpty() && filenameId != null) {
                    String resolved = numericIds == null ? null : numericIds.blockName(filenameId);
                    if (resolved == null || resolved.isBlank()) {
                        skipped.add(path);
                        refusals.put(path, "block" + filenameId
                                + ".properties is a legacy numeric id that does not resolve");
                        continue;
                    }
                    inferred = List.of(resolved);
                }
                ctm.add(new ScannedCtmRule(
                        parsed,
                        tiles,
                        Math.max(1, repeatWidth),
                        Math.max(1, repeatHeight),
                        inferred,
                        path, TileRange.expand(props.tokens("metadata")),
                        cutoutOverlay,
                        "vertical+horizontal".equalsIgnoreCase(props.get("method"))));
                // Only for a rule that actually applies: an unknown key on
                // a refused/skipped rule is moot, and warning about it
                // would bury the refusal reason.
                List<String> unknown = props.asMap().keySet().stream()
                        .filter(key -> !KNOWN_CTM_KEYS.contains(key))
                        .sorted()
                        .toList();
                if (!unknown.isEmpty()) {
                    unknownCtmKeys.add("unknown CTM key(s) " + unknown + " in " + path
                            + " (ignored; the rule applies without them)");
                }
            } else {
                // A CIT rule Facet cannot honor exactly is refused whole: the old fallbacks
                // widened it to every item, or parsed it and then did nothing.
                String refusal = CitRule.refusal(props);
                if (refusal != null) {
                    skipped.add(path);
                    refusals.put(path, refusal);
                    continue;
                }
                var items = LegacyNumericIdResolver.resolve(
                        props.tokens("items"), true, numericIds);
                if (items.refusedToken() != null) {
                    skipped.add(path);
                    refusals.put(path, "items=" + items.refusedToken()
                            + " is a legacy numeric id that does not resolve");
                    continue;
                }
                cit.add(CitRule.parse(props, path).withItems(items.tokens()));
            }
        }
        Map<CustomColors.Channel, String> fixedName = fixedNameColormaps(allPaths);
        if (!fixedName.isEmpty()) {
            if (colors == null) {
                // A pack shipping only colormap/<channel>.png has no
                // color.properties; the fixed names alone are the
                // Custom Colors content.
                colors = CustomColors.parse(McPatcherProperties.parse(""));
            }
            colors.installFixedNamePalettes(fixedName);
        }
        EmissiveConfig emissive = emissiveConfig(source, allPaths);
        List<String> unsupported = new ArrayList<>(
                unsupportedFeatures(allPaths, colors, scanned, emissive.honoured()));
        unsupported.addAll(undrawnOverlays);
        unsupported.addAll(citGlobal);
        unsupported.addAll(unknownCtmKeys);
        return new Result(new McPatcherPackIndex(
                List.copyOf(ctm), List.copyOf(cit), List.copyOf(scanned), colors,
                EmissiveTextures.pairs(allPaths, emissive.suffix())),
                List.copyOf(skipped), Map.copyOf(refusals),
                List.copyOf(unsupported));
    }

    /**
     * The fixed-name channel colormaps of one pack:
     * {@code assets/<namespace>/(mcpatcher|optifine)/colormap/<channel>.png}
     * for grass/foliage/water. The {@code mcpatcher} root wins over
     * {@code optifine}, as for rule files; within one root the first
     * namespace in path order wins.
     */
    static Map<CustomColors.Channel, String> fixedNameColormaps(List<String> paths) {
        List<String> sorted = new ArrayList<>(paths);
        sorted.sort(Comparator.naturalOrder());
        Map<CustomColors.Channel, String> out = new HashMap<>();
        for (String root : List.of("mcpatcher", "optifine")) {
            for (String path : sorted) {
                String[] seg = path.split("/");
                if (seg.length != 5 || !seg[0].equals("assets") || !seg[2].equals(root)
                        || !seg[3].equals("colormap")) {
                    continue;
                }
                for (CustomColors.Channel channel : CustomColors.Channel.values()) {
                    if (seg[4].equals(channel.key + ".png")) {
                        out.putIfAbsent(channel, path);
                    }
                }
            }
        }
        return out;
    }

    /**
     * Known OptiFine/MCPatcher pack features with no Facet consumer yet,
     * aggregated per feature and root so one pack yields a handful of
     * entries, sorted. Supported kinds
     * (ctm/cit/cem/sky/mob/random/font and emissive
     * {@code *_e.png} sheets, #2158) are never reported; an
     * {@code emissive.properties} counts unless its declared suffix was
     * honoured (#2605), because an invalid or shadowed declaration is
     * config the pack asked for that Facet did not apply. Fixed-name channel
     * colormaps are consumed as default palettes and never reported;
     * any other {@code colormap/*.png} the pack did not declare via
     * {@code <channel>.palette=} counts, so it is warned about once
     * per reload instead of silently ignored.
     */
    static List<String> unsupportedFeatures(List<String> paths) {
        return unsupportedFeatures(paths, null, List.of(), Set.of());
    }

    static List<String> unsupportedFeatures(List<String> paths, Set<String> honouredEmissive) {
        return unsupportedFeatures(paths, null, List.of(), honouredEmissive);
    }

    static List<String> unsupportedFeatures(List<String> paths, CustomColors colors,
                                            List<String> scanned) {
        return unsupportedFeatures(paths, colors, scanned, Set.of());
    }

    static List<String> unsupportedFeatures(List<String> paths, CustomColors colors,
                                            List<String> scanned, Set<String> honouredEmissive) {
        Map<String, Integer> counts = new TreeMap<>();
        Set<String> consumed = consumedColormaps(paths, colors, scanned);
        for (String path : paths) {
            String[] seg = path.split("/");
            if (seg.length < 4 || !seg[0].equals("assets")) {
                continue;
            }
            if (!seg[2].equals("mcpatcher") && !seg[2].equals("optifine")) {
                continue;
            }
            String root = "assets/" + seg[1] + "/" + seg[2];
            if (seg.length >= 5 && seg[3].equals("colormap")
                    && seg[seg.length - 1].endsWith(".png")) {
                if (!consumed.contains(path)) {
                    counts.merge("unreferenced colormap PNGs (" + root + "/colormap/)",
                            1, Integer::sum);
                }
            } else if (seg.length == 4 && seg[3].equals("natural.properties")) {
                counts.merge("natural textures (" + root + "/natural.properties)", 1, Integer::sum);
            } else if (seg.length == 4 && seg[3].equals("emissive.properties")
                    && !honouredEmissive.contains(path)) {
                counts.merge("emissive texture config (" + root + "/emissive.properties)",
                        1, Integer::sum);
            } else if (seg.length >= 5) {
                String label = switch (seg[3]) {
                    case "gui" -> "custom GUI";
                    case "anim" -> "custom animations";
                    case "lightmap" -> "custom lightmap";
                    default -> null;
                };
                if (label != null) {
                    counts.merge(label + " (" + root + "/" + seg[3] + "/)", 1, Integer::sum);
                }
            }
        }
        List<String> out = new ArrayList<>();
        counts.forEach((entry, count) -> out.add(
                entry.contains("natural.properties") || entry.contains("emissive.properties")
                        ? entry : entry + " x" + count));
        return List.copyOf(out);
    }

    /** Colormap PNG paths the palette loader will actually read. */
    private static Set<String> consumedColormaps(List<String> paths, CustomColors colors,
                                                  List<String> scanned) {
        Set<String> out = new HashSet<>();
        // Every fixed-name channel PNG is either consumed or shadowed
        // by its mcpatcher twin; neither is a warnable orphan.
        for (String path : paths) {
            String[] seg = path.split("/");
            if (seg.length == 5 && seg[0].equals("assets") && seg[3].equals("colormap")
                    && (seg[2].equals("mcpatcher") || seg[2].equals("optifine"))) {
                for (CustomColors.Channel channel : CustomColors.Channel.values()) {
                    if (seg[4].equals(channel.key + ".png")) {
                        out.add(path);
                    }
                }
            }
        }
        if (colors != null) {
            String colorDir = null;
            for (String path : scanned) {
                if (path.endsWith("/color.properties")) {
                    colorDir = path.substring(0, path.length() - "color.properties".length());
                    break;
                }
            }
            if (colorDir != null) {
                for (CustomColors.Channel channel : CustomColors.Channel.values()) {
                    String declared = colors.palettePath(channel);
                    if (declared != null) {
                        out.add(colorDir + declared);
                    }
                }
            }
        }
        return out;
    }

    /**
     * Whether a rule's tile count is the count its method selects from:
     * 47 for ctm/overlay_ctm, 17 for overlay, 4 for horizontal/vertical,
     * 8 for horizontal+vertical, 1 for top/all/sides/fixed/overlay_fixed, 5 for
     * ctm_compact, any positive count for random/overlay_random. The 47-slot
     * compact table is the atlas loader's composed form of those 5 tiles, not a
     * pack form: a pack-supplied 47-tile ctm_compact is refused here instead of
     * being accepted and then dropped at atlas registration.
     * Repeat/overlay_repeat are checked against their dimensions by the caller; an unknown
     * method never selects a tile and is refused here.
     */
    static boolean tileCountMatches(CtmRule.Method method, int tiles) {
        return switch (method) {
            case CTM, OVERLAY_CTM -> tiles == 47;
            case OVERLAY -> tiles == 17;
            case HORIZONTAL, VERTICAL -> tiles == 4;
            case HORIZONTAL_VERTICAL -> tiles == 8;
            case TOP, ALL, SIDES, FIXED, OVERLAY_FIXED -> tiles == 1;
            case CTM_COMPACT -> tiles == 5;
            case RANDOM, OVERLAY_RANDOM -> tiles >= 1;
            case REPEAT, OVERLAY_REPEAT -> tiles >= 1;
            case UNKNOWN -> false;
        };
    }

    /** The applied emissive suffix and the config paths honoured to get it. */
    private record EmissiveConfig(String suffix, Set<String> honoured) {
    }

    /** One parsed {@code emissive.properties}: declared suffix (null when absent/invalid). */
    private record DeclaredSuffix(String suffix, boolean cleanKeys) {
    }

    /**
     * Resolves the pack's emissive suffix (#2605). The first
     * {@code emissive.properties} in path order decides, with the
     * mcpatcher root shadowing its optifine twin as for rule files; a
     * shadowed copy is neither applied nor reported. A valid declared
     * suffix replaces the default {@code _e}; an absent, unreadable, or
     * invalid declaration keeps the default. A config counts as honoured
     * (and leaves the unsupported list) only when the suffix it declares
     * is the one applied and it carries no keys beyond
     * {@code suffix.emissive} — unknown keys are config Facet does not
     * implement and stay reported even when the suffix applies.
     */
    private static EmissiveConfig emissiveConfig(PackResourceSource source, List<String> allPaths) {
        List<String> configs = new ArrayList<>();
        for (String path : allPaths) {
            String[] seg = path.split("/");
            if (seg.length == 4 && seg[0].equals("assets") && seg[3].equals("emissive.properties")
                    && (seg[2].equals("mcpatcher") || seg[2].equals("optifine"))) {
                configs.add(path);
            }
        }
        if (configs.isEmpty()) {
            return new EmissiveConfig(EmissiveTextures.SUFFIX, Set.of());
        }
        configs.sort(Comparator.naturalOrder());
        Set<String> honoured = new HashSet<>();
        List<String> active = new ArrayList<>();
        for (String path : configs) {
            String[] seg = path.split("/");
            String twin = "assets/" + seg[1] + "/mcpatcher/emissive.properties";
            if (seg[2].equals("optifine") && configs.contains(twin)) {
                honoured.add(path);
            } else {
                active.add(path);
            }
        }
        Map<String, DeclaredSuffix> declared = new LinkedHashMap<>();
        for (String path : active) {
            declared.put(path, declaredSuffix(source, path));
        }
        String applied = EmissiveTextures.SUFFIX;
        DeclaredSuffix first = declared.get(active.get(0));
        if (first.suffix() != null) {
            applied = first.suffix();
        }
        for (Map.Entry<String, DeclaredSuffix> e : declared.entrySet()) {
            if (applied.equals(e.getValue().suffix()) && e.getValue().cleanKeys()) {
                honoured.add(e.getKey());
            }
        }
        return new EmissiveConfig(applied, Set.copyOf(honoured));
    }

    private static DeclaredSuffix declaredSuffix(PackResourceSource source, String path) {
        try {
            byte[] bytes = source.read(path);
            if (bytes == null) {
                return new DeclaredSuffix(null, false);
            }
            McPatcherProperties props = McPatcherProperties.parse(new InputStreamReader(
                    new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
            String value = props.get("suffix.emissive");
            String suffix = value != null && EmissiveTextures.validSuffix(value.trim())
                    ? value.trim() : null;
            boolean clean = props.asMap().keySet().stream()
                    .allMatch(key -> key.equals("suffix.emissive"));
            return new DeclaredSuffix(suffix, clean);
        } catch (IOException | RuntimeException e) {
            // Unreadable config: default pairing, still reported unsupported.
            return new DeclaredSuffix(null, false);
        }
    }

    private static boolean hasMcpatcherTwin(List<String> candidates, Layout optifineLayout) {
        String twin = "assets/" + optifineLayout.namespace() + "/mcpatcher/" + optifineLayout.subpath();
        return candidates.contains(twin);
    }

    /** {@code block_<name>.properties} ⇒ matchBlocks {@code <name>}; anything else infers nothing. */
    static List<String> inferMatchBlocks(String propertiesPath) {
        String file = propertiesPath.substring(propertiesPath.lastIndexOf('/') + 1);
        if (file.startsWith("block_") && file.endsWith(".properties")) {
            String name = file.substring("block_".length(),
                    file.length() - ".properties".length());
            if (!name.isEmpty()) {
                return List.of(name);
            }
        }
        return List.of();
    }

    /** The numeric id a {@code block<N>.properties} filename names, else null. */
    static Integer filenameNumericId(String propertiesPath) {
        String file = propertiesPath.substring(propertiesPath.lastIndexOf('/') + 1);
        if (file.startsWith("block") && file.endsWith(".properties")) {
            String digits = file.substring("block".length(),
                    file.length() - ".properties".length());
            if (!digits.isEmpty() && digits.chars().allMatch(Character::isDigit)) {
                try {
                    return Integer.parseInt(digits);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
        }
        return null;
    }

    private record Layout(String namespace, String root, String kind, String subpath) {
    }

    /** Parses {@code assets/<ns>/<root>/<kind>/<rest>.properties}; null when not a rule file. */
    private static Layout parseLayout(String path) {
        if (!path.endsWith(".properties")) {
            return null;
        }
        String[] seg = path.split("/");
        if (seg.length < 4 || !seg[0].equals("assets")) {
            return null;
        }
        if (!seg[2].equals("mcpatcher") && !seg[2].equals("optifine")) {
            return null;
        }
        // MP-5: color.properties sits directly under the root, not in a kind directory.
        if (seg.length == 4 && seg[3].equals("color.properties")) {
            return new Layout(seg[1], seg[2], "color", "color.properties");
        }
        // The global CIT config also sits directly under the root in the
        // OptiDocs spelling; the cit/cit.properties form is a cit-kind
        // path the scan loop recognises by subpath.
        if (seg.length == 4 && seg[3].equals("cit.properties")) {
            return new Layout(seg[1], seg[2], "citglobal", "cit.properties");
        }
        if (seg.length < 5) {
            return null;
        }
        if (!seg[3].equals("ctm") && !seg[3].equals("cit")) {
            return null;
        }
        StringBuilder sub = new StringBuilder();
        for (int i = 3; i < seg.length; i++) {
            if (i > 3) {
                sub.append('/');
            }
            sub.append(seg[i]);
        }
        return new Layout(seg[1], seg[2], seg[3], sub.toString());
    }
}
