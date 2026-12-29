package org.soutalab.facet.core.mcpatcher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * MP-11 pack scanner: enumerates the MCPatcher rule files of one pack
 * and parses them into the grammar core's rule records.
 *
 * <p>Layout: {@code assets/<namespace>/<root>/<kind>/...} where
 * {@code root} is {@code mcpatcher} (Facet's primary spelling) or
 * {@code optifine} (the compatibility spelling), either in any case,
 * and {@code kind} is
 * {@code ctm} or {@code cit}, also in any case. When the same relative rule file exists
 * under both roots of one namespace, the {@code mcpatcher} copy wins
 * and the {@code optifine} copy is not scanned twice. Files are
 * processed in alphabetical path order, which is the order the grammar
 * gives competing rules.</p>
 *
 * <p>Unparseable or unreadable files are skipped and stay visible in
 * {@link Result#skipped()}; nothing is silently half-parsed. Known
 * OptiFine/MCPatcher features Facet does not implement yet (natural
 * textures, Better Grass, dynamic-lights config, CIT potion
 * shortcut textures, custom GUI/animations/lightmap) are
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
     * Limit-0 slash split, exactly as {@code String.split("/")} ruled:
     * trailing empties dropped, leading and inner empties kept, the
     * empty path is one empty segment, and an all-slash path is the
     * empty array. The segments are scanned in place in two passes
     * (count, then fill an exact array) instead of running a compiled
     * pattern's Matcher, list and regex engine over every pack path
     * in every scan pass; the trailing slashes are never copied out.
     * Package-private so the contract test can pin the rulings.
     */
    static String[] splitSlash(String path) {
        int end = path.length();
        while (end > 0 && path.charAt(end - 1) == '/') {
            end--;
        }
        if (end == 0) {
            return path.isEmpty() ? new String[]{""} : new String[0];
        }
        int segments = 1;
        for (int i = 0; i < end; i++) {
            if (path.charAt(i) == '/') {
                segments++;
            }
        }
        String[] out = new String[segments];
        int start = 0;
        int index = 0;
        for (int i = 0; i < end; i++) {
            if (path.charAt(i) == '/') {
                out[index++] = path.substring(start, i);
                start = i + 1;
            }
        }
        out[index] = path.substring(start, end);
        return out;
    }

    /**
     * Keep-trailing slash split, exactly as
     * {@code String.split("/", -1)} ruled: every empty segment kept,
     * including trailing ones and both empties of a lone slash.
     * Scanned in place in two passes like {@link #splitSlash}.
     */
    static String[] splitSlashKeepTrailing(String path) {
        int segments = 1;
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '/') {
                segments++;
            }
        }
        String[] out = new String[segments];
        int start = 0;
        int index = 0;
        for (int i = 0; i < path.length(); i++) {
            if (path.charAt(i) == '/') {
                out[index++] = path.substring(start, i);
                start = i + 1;
            }
        }
        out[index] = path.substring(start);
        return out;
    }

    /**
     * The property keys in natural sorted order, as the CIT-global
     * report lists them. Plain copy + sort instead of a stream
     * pipeline per global config file at pack load; same members,
     * same order. Package-private so the contract test can pin it.
     */
    static List<String> sortedKeys(Set<String> keys) {
        List<String> sorted = new ArrayList<>(keys);
        Collections.sort(sorted);
        return sorted;
    }

    /**
     * The unimplemented CTM keys ({@code name} / {@code ctm.*}, either
     * in any case) in natural sorted order, as the refusal names
     * them. One plain filter loop + sort instead of a stream
     * pipeline per CTM rule file at pack load; same predicate, same
     * members, same order. Package-private so the contract test can
     * pin it.
     */
    static List<String> unimplementedCtmKeys(Set<String> keys) {
        List<String> unimplemented = new ArrayList<>();
        for (String key : keys) {
            if (key.equalsIgnoreCase("name")
                    || key.regionMatches(true, 0, "ctm.", 0, 4)) {
                unimplemented.add(key);
            }
        }
        Collections.sort(unimplemented);
        return unimplemented;
    }

    /**
     * Whether every key is {@code suffix.emissive} in ASCII case, as
     * the emissive clean-keys check ruled (an empty file is clean).
     * Plain short-circuit loop instead of a stream pipeline per
     * declared-suffix file at pack load. Package-private so the
     * contract test can pin it.
     */
    static boolean onlySuffixEmissiveKeys(Set<String> keys) {
        for (String key : keys) {
            if (!asciiEqualsIgnoreCase(key, "suffix.emissive")) {
                return false;
            }
        }
        return true;
    }

    /**
     * The fixed-name colormap channels in declaration order.
     * {@code Channel.values()} clones its array on every call, and the
     * scanner asked inside its pack-load loops: once per surviving
     * candidate in each of the 32 exactness passes per root in
     * {@link #fixedNameColormaps}, once per colormap path in
     * {@code consumedColormaps}, and once per scan for the declared
     * palettes. Cache the one array
     * instead, as {@link CustomColors} already does for its own loops.
     * It is never returned and never written, so sharing it cannot move
     * a channel or let a caller reorder the enum; iteration order is
     * declaration order, exactly as each fresh clone gave.
     * Package-private so the contract test can pin it.
     */
    static final CustomColors.Channel[] CHANNELS = CustomColors.Channel.values();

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
            "tintIndex", "tintBlock", "layer", "connectTiles", "connectBlocks");

    /**
     * The keys in {@code keys} no CTM consumer reads, in sorted order:
     * exactly the list the old stream pipeline ruled (ASCII-only
     * known-key match, natural sort, unmodifiable result), walked in
     * plain loops instead. Every applied CTM rule paid that pipeline
     * plus a nested {@code KNOWN_CTM_KEYS} stream per key on every
     * pack scan, even though the usual rule names only known keys and
     * the answer is empty; the list is now allocated only when an
     * unknown key is actually found. Package-private so the contract
     * test can drive it.
     */
    static List<String> unknownCtmKeyNames(Set<String> keys) {
        List<String> unknown = null;
        for (String key : keys) {
            boolean known = false;
            for (String knownKey : KNOWN_CTM_KEYS) {
                if (asciiEqualsIgnoreCase(key, knownKey)) {
                    known = true;
                    break;
                }
            }
            if (!known) {
                if (unknown == null) {
                    unknown = new ArrayList<>();
                }
                unknown.add(key);
            }
        }
        if (unknown == null) {
            return List.of();
        }
        Collections.sort(unknown);
        return Collections.unmodifiableList(unknown);
    }

    /**
     * {@code refusals} maps the path of each rule that was refused to the reason, so a
     * caller can log it, iterating in the alphabetical scan order the refusals were found
     * in; every refused path is also in {@code skipped}, in that same order. {@code unsupported}
     * lists the known-but-unimplemented pack features found in the pack, aggregated per
     * feature and root, so a caller can warn about them once per reload.
     */
    public record Result(McPatcherPackIndex index, List<String> skipped, Map<String, String> refusals,
                         List<String> unsupported) {

        /**
         * Freezes {@code skipped}, {@code refusals} and {@code unsupported}. The
         * scanner already built its result that way (the refusals copy keeping
         * alphabetical scan order, so the caller's one-warning-per-refusal log
         * lines stay in that order), but the record itself retained the caller's
         * tables and handed them back out through the accessors: a caller keeping
         * a source table, or any holder reaching one through an accessor, could
         * add, remove or reorder a skipped path, refusal or unsupported feature
         * after construction, and move this record's equality and hash under the
         * reload that logs from it. The refusals copy keeps the order the table
         * was built in; {@link Map#copyOf} would discard it. A null index, table,
         * path or reason is refused here instead of faulting the reload logging.
         */
        public Result {
            Objects.requireNonNull(index, "index");
            skipped = List.copyOf(skipped);
            Map<String, String> refusalsCopy = new LinkedHashMap<>(refusals.size());
            for (Map.Entry<String, String> entry : refusals.entrySet()) {
                refusalsCopy.put(Objects.requireNonNull(entry.getKey()),
                        Objects.requireNonNull(entry.getValue()));
            }
            refusals = Collections.unmodifiableMap(refusalsCopy);
            unsupported = List.copyOf(unsupported);
        }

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
        // The root and kind folders and the .properties extension are
        // recognised case-insensitively (a Windows-authored pack may
        // ship OPTIFINE/CTM/glass.PROPERTIES), but the canonical
        // lowercase spelling wins when both ship, and two
        // non-canonical spellings of one file scan once, in path order.
        Map<String, String> byCanonical = new LinkedHashMap<>();
        for (String path : candidates) {
            String canonical = canonicalPackPath(path);
            String kept = byCanonical.get(canonical);
            if (kept == null || spellingRank(path) > spellingRank(kept)) {
                byCanonical.put(canonical, path);
            }
        }
        candidates = new ArrayList<>(byCanonical.values());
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
                List<String> keys = sortedKeys(props.asMap().keySet());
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
                List<String> unimplemented = unimplementedCtmKeys(props.asMap().keySet());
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
                String budgetRefusal = TileRef.budgetRefusal("tiles", CtmRule.tokens(props, "tiles"));
                if (budgetRefusal == null) {
                    budgetRefusal = TileRange.budgetRefusal("metadata", CtmRule.tokens(props, "metadata"));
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
                List<TileRef> tiles = TileRef.expand(CtmRule.tokens(props, "tiles"), dir, assetsRoot);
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
                // A blank connectTiles=/connectBlocks= read as absent, so
                // the overlay connected by the default connect= test
                // instead of to the named neighbours; refuse it whole.
                // Only overlay/overlay_ctm read the lists: on any other
                // method the keys are warned-and-ignored below, so a
                // blank list must not refuse a rule that applies today.
                boolean connectListsRead = parsed.method() == CtmRule.Method.OVERLAY
                        || parsed.method() == CtmRule.Method.OVERLAY_CTM;
                String connectListsRefusal = connectListsRead
                        ? CtmRule.connectListsRefusal(props) : null;
                if (connectListsRefusal != null) {
                    skipped.add(path);
                    refusals.put(path, connectListsRefusal);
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
                int repeatWidth = CtmRule.intValue(props, "width", 1);
                int repeatHeight = CtmRule.intValue(props, "height", 1);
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
                // The layer names are recognised stripped in any case, like
                // BlockRenderType.fromString and the method/connect/faces
                // values beside them: layer=CUTOUT_MIPPED is the same cutout
                // seat, not an undrawn overlay.
                String layerValue = CtmRule.value(props, "layer");
                boolean cutoutLayer = isCutoutLayer(layerValue);
                boolean cutoutOverlay = CtmRule.intValue(props, "tintIndex", -1) == -1
                        && CtmRule.value(props, "tintBlock") == null
                        && cutoutLayer;
                // An overlay rule the cutout second-quad route cannot draw
                // (tinted, or on a non-cutout layer) yields NO_TILE for every
                // face; record it so the caller warns once per reload naming
                // the rule and reason instead of the pack silently
                // half-applying. Support stays queued behind the mesher seat.
                if (parsed.method().isOverlayVariant() && !cutoutOverlay) {
                    List<String> reasons = new ArrayList<>();
                    if (CtmRule.intValue(props, "tintIndex", -1) != -1) {
                        reasons.add("tintIndex=" + CtmRule.value(props, "tintIndex"));
                    }
                    if (CtmRule.value(props, "tintBlock") != null) {
                        reasons.add("tintBlock=" + CtmRule.value(props, "tintBlock"));
                    }
                    if (layerValue != null && !cutoutLayer) {
                        reasons.add("layer=" + layerValue);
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
                // Same scoping as the blank-list refusal: an unresolved
                // legacy numeric connectBlocks= on a method that never
                // reads the lists stays warned-and-ignored, not a refusal
                // of the whole rule.
                if (connectListsRead) {
                    var connectBlocks = LegacyNumericIdResolver.resolve(
                            parsed.connectBlocks(), false, numericIds);
                    if (connectBlocks.refusedToken() != null) {
                        skipped.add(path);
                        refusals.put(path, "connectBlocks=" + connectBlocks.refusedToken()
                                + " is a legacy numeric id that does not resolve");
                        continue;
                    }
                    parsed = parsed.withConnectBlocks(connectBlocks.tokens());
                }
                List<String> inferred = inferMatchBlocks(path);
                Integer filenameId = filenameNumericId(path);
                if (parsed.matchBlocks().isEmpty() && filenameId != null) {
                    String resolved = numericIds == null ? null : numericIds.blockName(filenameId);
                    // ASCII blank only, matching LegacyNumericIdResolver:
                    // String.isBlank also reads Unicode whitespace and the
                    // FS-GS-RS-US controls as blank, so a registry name made
                    // only of those refused the filename form by name instead
                    // of passing its literal name through (which then misses
                    // like any other differing name), while the matchBlocks
                    // token form already passed it through.
                    if (resolved == null || asciiTrim(resolved).isEmpty()) {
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
                        path, TileRange.expand(CtmRule.tokens(props, "metadata")),
                        cutoutOverlay,
                        verticalFirstMethod(CtmRule.value(props, "method"))));
                // Only for a rule that actually applies: an unknown key on
                // a refused/skipped rule is moot, and warning about it
                // would bury the refusal reason. ASCII case only, like
                // the CtmRule.value reads that consume these keys:
                // equalsIgnoreCase also folds Unicode case, so a
                // kelvin-spelled matchBloc\u212as / lin\u212aed /
                // tintBloc\u212a, a long-s tile\u017f / face\u017f or a
                // dotless-i m\u0131nHeight counted as known and stayed
                // silent, while no consumer ever read it and the rule
                // applied wider than the pack wrote it.
                // The template scopes connectTiles/connectBlocks to the
                // overlay methods; on any other method no consumer reads
                // them, so name that instead of dropping them silently
                // now that they are known keys.
                if (!connectListsRead
                        && (parsed.hasConnectLists()
                            || CtmRule.contains(props, "connectTiles")
                            || CtmRule.contains(props, "connectBlocks"))) {
                    unknownCtmKeys.add("connectTiles/connectBlocks in " + path
                            + " (ignored; only overlay/overlay_ctm connect to named neighbours)");
                }
                List<String> unknown = unknownCtmKeyNames(props.asMap().keySet());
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
                        CitRule.itemsTokens(props), true, numericIds);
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
                // Not Map.copyOf: its iteration order is unspecified and
                // varies per run, so the caller's one-warning-per-refusal
                // log lines came out scrambled against the alphabetical
                // scan order (and against skipped, which keeps it), and
                // two reloads of one pack warned in different orders.
                List.copyOf(skipped),
                Collections.unmodifiableMap(new LinkedHashMap<>(refusals)),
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
        // Split each path once and keep only the candidates the rank
        // loops below can ever claim (five segments, assets and
        // colormap folders and a known root, all ASCII
        // case-insensitive). The loops used to re-split every pack
        // path in every root x rank pass - 2 roots x 32 exactness
        // combinations, 64 splits per path, nearly all of them for
        // paths that are not colormaps at all. Candidate order stays
        // sorted path order, so first-claim wins exactly as before.
        List<String> candidatePaths = new ArrayList<>();
        List<String[]> candidateSegs = new ArrayList<>();
        for (String path : sorted) {
            String[] seg = splitSlash(path);
            if (seg.length == 5 && asciiEqualsIgnoreCase(seg[0], "assets")
                    && asciiEqualsIgnoreCase(seg[3], "colormap")
                    && canonicalRoot(seg[2]) != null) {
                candidatePaths.add(path);
                candidateSegs.add(seg);
            }
        }
        Map<CustomColors.Channel, String> out = new HashMap<>();
        for (String root : List.of("mcpatcher", "optifine")) {
            // The assets, root and colormap folders, channel stem and
            // extension are recognised case-insensitively (a
            // Windows-authored pack may ship
            // ASSETS/minecraft/OPTIFINE/COLORMAP/WATER.PNG), but the
            // canonical lowercase spelling wins when both ship, so
            // exact names are claimed before other cases (assets rank,
            // then root rank, then folder rank, then stem, then
            // extension). ASCII case only for the root and colormap
            // folders, like canonicalRoot for rule files:
            // equalsIgnoreCase also folds Unicode case, so a dotless-i
            // opt\u0131fine/ root installed its fixed-name palettes
            // while every rule file under that root stayed dead. The
            // colormap segment has no Unicode fold and moves to the
            // same match for parity.
            for (boolean exactAssets : List.of(true, false)) {
                for (boolean exactRoot : List.of(true, false)) {
                    for (boolean exactFolder : List.of(true, false)) {
                        for (boolean exactStem : List.of(true, false)) {
                            for (boolean exactPng : List.of(true, false)) {
                                for (int i = 0; i < candidatePaths.size(); i++) {
                                    String path = candidatePaths.get(i);
                                    String[] seg = candidateSegs.get(i);
                                    if (seg[0].equals("assets") != exactAssets
                                            || !asciiEqualsIgnoreCase(seg[2], root)
                                            || seg[2].equals(root) != exactRoot
                                            || seg[3].equals("colormap") != exactFolder
                                            || seg[4].endsWith(".png") != exactPng) {
                                        continue;
                                    }
                                    for (CustomColors.Channel channel : CHANNELS) {
                                        if (isChannelColormap(seg[4], channel)
                                                && seg[4].startsWith(channel.key + ".") == exactStem) {
                                            out.putIfAbsent(channel, path);
                                        }
                                    }
                                }
                            }
                        }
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
     * {@code *_e.png} sheets, #2158) are never reported, except CIT
     * potion shortcut textures (#5777), which have no consumer yet; an
     * {@code emissive.properties} counts unless its declared suffix was
     * honoured (#2605), because an invalid or shadowed declaration is
     * config the pack asked for that Facet did not apply. Fixed-name channel
     * colormaps are consumed as default palettes and never reported;
     * known fixed-name colormaps beyond those channels (#5683) are
     * named individually, any other {@code colormap/*.png} the pack
     * did not declare via {@code <channel>.palette=} counts as
     * unreferenced, and per-block colormap
     * {@code colormap/blocks/*.properties} files (#5816) count too, so
     * they are warned about once per reload instead of silently
     * ignored.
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
            String[] seg = splitSlash(path);
            if (seg.length < 4 || !asciiEqualsIgnoreCase(seg[0], "assets")) {
                continue;
            }
            if (canonicalRoot(seg[2]) == null) {
                continue;
            }
            String root = seg[0] + "/" + seg[1] + "/" + seg[2];
            if (seg.length >= 5 && seg[3].equalsIgnoreCase("colormap")
                    && hasPngExtension(seg[seg.length - 1])) {
                if (!consumed.contains(path)) {
                    // Known fixed-name colormaps beyond the consumed
                    // grass/foliage/water channels (#5683) are named
                    // individually: the pack declared a documented
                    // feature Facet has no consumer for yet, which is
                    // not the same as an orphan PNG nothing references.
                    // The consumer seats (durability bar, redstone
                    // power, stems, pine/birch/swamp palettes,
                    // particles, fog/sky) are later slices. A file a
                    // pack declares via <channel>.palette= is consumed
                    // above and never reaches here; unknown stems and
                    // nested files stay unreferenced orphans.
                    String fixedName = seg.length == 5
                            ? fixedNameColormapWithoutConsumer(seg[4]) : null;
                    if (fixedName != null) {
                        counts.merge("fixed-name colormap " + fixedName + ".png ("
                                + root + "/" + seg[3] + "/)", 1, Integer::sum);
                    } else {
                        counts.merge("unreferenced colormap PNGs (" + root + "/" + seg[3] + "/)",
                                1, Integer::sum);
                    }
                }
            } else if (seg.length == 4 && isStemProperties(seg[3], "natural")) {
                counts.merge("natural textures (" + root + "/natural.properties)", 1, Integer::sum);
            } else if (seg.length == 4 && isStemProperties(seg[3], "bettergrass")) {
                // Better Grass (#5845) has no consumer yet; name the
                // root config once per reload instead of silently
                // ignoring it, as natural.properties already is.
                counts.merge("better grass (" + root + "/bettergrass.properties)", 1, Integer::sum);
            } else if (seg.length == 4 && isStemProperties(seg[3], "dynamic_lights")) {
                // OptiFine dynamic_lights.properties (#5883) has no
                // consumer yet; name the root config once per reload
                // instead of silently ignoring it, as
                // natural.properties already is. Consumption (mod-jar
                // enumeration, precedence against Facet's config
                // overrides) is the later slice.
                counts.merge("dynamic lights config (" + root + "/dynamic_lights.properties)",
                        1, Integer::sum);
            } else if (seg.length == 4 && isStemProperties(seg[3], "emissive")
                    && !honouredEmissive.contains(path)) {
                counts.merge("emissive texture config (" + root + "/emissive.properties)",
                        1, Integer::sum);
            } else if (seg.length == 6
                    && asciiEqualsIgnoreCase(seg[3], "colormap")
                    && asciiEqualsIgnoreCase(seg[4], "blocks")
                    && seg[5].length() > ".properties".length()
                    && hasPropertiesExtension(seg[5])) {
                // Per-block colormaps (#5816) have no consumer yet: a
                // colormap/blocks/*.properties file (format=fixed needs
                // no PNG at all) fell through every branch and was
                // silently ignored, so name it in the warn-once list
                // instead. Honouring it (block-list matching seat,
                // palette.block.* keys, sampling) is the later slice.
                // A lone colormap/blocks/*.png already counts as an
                // unreferenced colormap PNG above and is unchanged.
                // The label keeps the pack's actual segment spelling,
                // as the CIT potion label below does.
                counts.merge("per-block colormaps ("
                        + root + "/" + seg[3] + "/" + seg[4] + "/)", 1, Integer::sum);
            } else if (seg.length == 7
                    && asciiEqualsIgnoreCase(seg[3], "cit")
                    && asciiEqualsIgnoreCase(seg[4], "potion")
                    && (asciiEqualsIgnoreCase(seg[5], "normal")
                            || asciiEqualsIgnoreCase(seg[5], "splash")
                            || asciiEqualsIgnoreCase(seg[5], "linger"))
                    && seg[6].length() > 4 && hasPngExtension(seg[6])) {
                // CIT potion shortcut textures (#5777) have no consumer
                // yet: the filename-only form is never scanned as a rule,
                // so name it in the warn-once list instead of silently
                // ignoring it. Honouring it (filename-to-effect mapping
                // on the type=item seat, #2765) is the later slice. The
                // label keeps the pack's actual segment spelling, as the
                // unsupported-folder labels below do.
                counts.merge("CIT potion shortcut textures ("
                        + root + "/" + seg[3] + "/" + seg[4] + "/)", 1, Integer::sum);
            } else if (seg.length >= 5) {
                // The unsupported folder is recognised in any case (a
                // Windows-authored pack may ship OPTIFINE/GUI/), so the
                // warn-once entry fires instead of the feature being
                // silently ignored; the label keeps the actual spelling.
                // Compared in place instead of lower-casing a copy of
                // every pack path's folder segment: none of the three
                // names contains k, the one letter a Unicode fold can
                // reach (Kelvin sign), so the ASCII match rules exactly
                // as the lower-cased switch did, lookalikes included.
                // The three labels have distinct lengths: dispatch
                // on the segment length so only the candidate of
                // that length is compared, instead of trying all
                // three on every pack path segment.
                String label = switch (seg[3].length()) {
                    case 3 -> asciiEqualsIgnoreCase(seg[3], "gui") ? "custom GUI" : null;
                    case 4 -> asciiEqualsIgnoreCase(seg[3], "anim") ? "custom animations" : null;
                    case 8 -> asciiEqualsIgnoreCase(seg[3], "lightmap") ? "custom lightmap" : null;
                    default -> null;
                };
                if (label != null) {
                    counts.merge(label + " (" + root + "/" + seg[3] + "/)", 1, Integer::sum);
                }
            }
        }
        List<String> out = new ArrayList<>();
        counts.forEach((entry, count) -> out.add(
                entry.contains("natural.properties") || entry.contains("bettergrass.properties")
                        || entry.contains("dynamic_lights.properties")
                        || entry.contains("emissive.properties")
                        ? entry : entry + " x" + count));
        return List.copyOf(out);
    }

    /** Whether {@code fileName} ends in a {@code .png} extension, any case. */
    private static boolean hasPngExtension(String fileName) {
        return fileName.length() >= 4
                && fileName.regionMatches(true, fileName.length() - 4, ".png", 0, 4);
    }

    /**
     * Whether {@code fileName} is the channel's fixed-name colormap:
     * the channel name in any case, with a {@code .png} extension in
     * any case ({@code water.png}, {@code WATER.png} or
     * {@code Water.PNG}).
     */
    // Package-private so the contract test can pin it. The stem is
    // compared on its span: this runs per channel for every colormap
    // candidate path, and the old form copied the stem out with
    // substring only to compare and discard it.
    static boolean isChannelColormap(String fileName, CustomColors.Channel channel) {
        // ASCII-only stem match: regionMatches(ignoreCase) also folds
        // Unicode case, so a long-s gra\u017f\u017f.png or dotless-i
        // fol\u0131age.png installed as the grass/foliage palette (and
        // stayed out of the unsupported list) instead of staying dead
        // like any other mistyped stem.
        return fileName.length() == channel.key.length() + 4
                && asciiEqualsIgnoreCase(fileName, 0, channel.key.length(), channel.key)
                && fileName.charAt(channel.key.length()) == '.'
                && hasPngExtension(fileName);
    }

    /**
     * The documented fixed-name colormaps beyond the consumed
     * grass/foliage/water channels (#5683), in the proposal's
     * prevalence order. None has a consumer yet; each is named in
     * the unsupported list until its seat lands.
     */
    private static final List<String> FIXED_NAME_COLORMAPS_WITHOUT_CONSUMER = List.of(
            "durability", "redstone", "pine", "birch", "swampgrass",
            "swampfoliage", "pumpkinstem", "melonstem", "xporb",
            "lavadrop", "myceliumparticle", "underwater", "underlava",
            "fog0", "sky0");

    /**
     * The canonical stem when {@code fileName} is one of the known
     * fixed-name colormaps without a consumer, in any ASCII case
     * with a {@code .png} extension in any case; otherwise null.
     * ASCII-only, like the channel stems: a Unicode lookalike stem
     * stays an unreferenced orphan instead of naming a feature the
     * pack did not declare in a spelling Facet would ever consume.
     */
    private static String fixedNameColormapWithoutConsumer(String fileName) {
        if (!hasPngExtension(fileName)) {
            return null;
        }
        for (String stem : FIXED_NAME_COLORMAPS_WITHOUT_CONSUMER) {
            if (fileName.length() == stem.length() + 4
                    && asciiEqualsIgnoreCase(fileName, 0, stem.length(), stem)
                    && fileName.charAt(stem.length()) == '.') {
                return stem;
            }
        }
        return null;
    }

    /** Colormap PNG paths the palette loader will actually read. */
    private static Set<String> consumedColormaps(List<String> paths, CustomColors colors,
                                                  List<String> scanned) {
        Set<String> out = new HashSet<>();
        // Every fixed-name channel PNG is either consumed or shadowed
        // by its mcpatcher twin; neither is a warnable orphan.
        for (String path : paths) {
            String[] seg = splitSlash(path);
            if (seg.length == 5 && asciiEqualsIgnoreCase(seg[0], "assets") && seg[3].equalsIgnoreCase("colormap")
                    && canonicalRoot(seg[2]) != null) {
                for (CustomColors.Channel channel : CHANNELS) {
                    if (isChannelColormap(seg[4], channel)) {
                        out.add(path);
                    }
                }
            }
        }
        if (colors != null) {
            String colorDir = ColorPropertiesPaths.colorPropertiesDirectory(scanned);
            if (colorDir != null) {
                for (CustomColors.Channel channel : CHANNELS) {
                    String declared = colors.palettePath(channel);
                    if (declared != null) {
                        String normalized = ColorPropertiesPaths.normalizePalettePath(declared);
                        if (normalized != null) {
                            out.add(colorDir + normalized);
                        }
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

    /**
     * One parsed {@code emissive.properties}: declared suffix (null when
     * absent/invalid), whether it carries no keys beyond
     * {@code suffix.emissive}, and whether that key was present at all —
     * the last distinguishes a file that declares nothing (honoured)
     * from a declared-but-invalid suffix (still reported).
     */
    private record DeclaredSuffix(String suffix, boolean cleanKeys, boolean suffixKeyPresent) {
    }

    /**
     * Resolves the pack's emissive suffix (#2605). The
     * {@code .properties} extension is recognised case-insensitively
     * ({@code emissive.PROPERTIES} declares the suffix; the lowercase
     * spelling wins when both ship in one root, and the mcpatcher root
     * shadows its optifine twin across spellings). The first
     * {@code emissive.properties} in path order decides, with the
     * mcpatcher root shadowing its optifine twin as for rule files; a
     * shadowed copy is neither applied nor reported. A valid declared
     * suffix replaces the default {@code _e}; an absent, unreadable, or
     * invalid declaration keeps the default. A config counts as honoured
     * (and leaves the unsupported list) only when it carries no keys
     * beyond {@code suffix.emissive} and either the suffix it declares
     * is the one applied or it declares no suffix at all — an empty or
     * comment-only file asks for nothing (#3124), while unknown keys are
     * config Facet does not implement and stay reported even when the
     * suffix applies. The {@code suffix.emissive} key itself is
     * recognised in any case, the exact canonical spelling winning
     * when both ship in one file.
     */
    private static EmissiveConfig emissiveConfig(PackResourceSource source, List<String> allPaths) {
        List<String> found = new ArrayList<>();
        for (String path : allPaths) {
            String[] seg = splitSlash(path);
            if (seg.length == 4 && asciiEqualsIgnoreCase(seg[0], "assets") && isStemProperties(seg[3], "emissive")
                    && canonicalRoot(seg[2]) != null) {
                found.add(path);
            }
        }
        if (found.isEmpty()) {
            return new EmissiveConfig(EmissiveTextures.SUFFIX, Set.of());
        }
        found.sort(Comparator.naturalOrder());
        // One config per root: the canonical lowercase spelling wins
        // when both ship, as for rule files; the twin spelling is
        // honoured (shadowed), not reported unsupported.
        Set<String> honoured = new HashSet<>();
        Map<String, String> byCanonical = new LinkedHashMap<>();
        for (String path : found) {
            String canonical = canonicalPackPath(path);
            String kept = byCanonical.get(canonical);
            if (kept == null) {
                byCanonical.put(canonical, path);
            } else if (spellingRank(path) > spellingRank(kept)) {
                honoured.add(kept);
                byCanonical.put(canonical, path);
            } else {
                honoured.add(path);
            }
        }
        List<String> configs = new ArrayList<>(byCanonical.values());
        configs.sort(Comparator.naturalOrder());
        List<String> active = new ArrayList<>();
        for (String path : configs) {
            String[] seg = splitSlash(path);
            String twin = "assets/" + seg[1] + "/mcpatcher/emissive.properties";
            // byCanonical's keys are already each config's canonical
            // path, so the twin check is one map lookup; streaming the
            // configs and re-canonicalising each (split, case folds,
            // join) for every optifine config repeated work in hand.
            boolean shadowed = "optifine".equals(canonicalRoot(seg[2]))
                    && byCanonical.containsKey(twin);
            if (shadowed) {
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
            DeclaredSuffix d = e.getValue();
            if (d.cleanKeys() && (applied.equals(d.suffix()) || !d.suffixKeyPresent())) {
                honoured.add(e.getKey());
            }
        }
        return new EmissiveConfig(applied, Set.copyOf(honoured));
    }

    private static DeclaredSuffix declaredSuffix(PackResourceSource source, String path) {
        try {
            byte[] bytes = source.read(path);
            if (bytes == null) {
                return new DeclaredSuffix(null, false, true);
            }
            McPatcherProperties props = McPatcherProperties.parse(new InputStreamReader(
                    new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
            // The key is recognised in any ASCII case (SUFFIX.EMISSIVE=),
            // like the emissive.PROPERTIES filename and the CIT/CTM/
            // Custom Sky/Random Mobs keys; the exact canonical
            // spelling wins when both ship in one file. ASCII-only:
            // equalsIgnoreCase also folds Unicode case, so a dotless-i
            // suffix.em\u0131ss\u0131ve= or long-s
            // \u017fuffix.emi\u017f\u017five= declared the suffix and
            // counted as clean keys instead of staying unknown config
            // like any other mistyped key.
            String value = props.get("suffix.emissive");
            if (value == null) {
                for (String key : props.asMap().keySet()) {
                    if (asciiEqualsIgnoreCase(key, "suffix.emissive")) {
                        value = props.get(key);
                        break;
                    }
                }
            }
            String suffix = value != null && EmissiveTextures.validSuffix(asciiTrim(value))
                    ? asciiTrim(value) : null;
            boolean clean = onlySuffixEmissiveKeys(props.asMap().keySet());
            return new DeclaredSuffix(suffix, clean, value != null);
        } catch (IOException | RuntimeException e) {
            // Unreadable config: default pairing, still reported unsupported.
            return new DeclaredSuffix(null, false, true);
        }
    }

    private static boolean hasMcpatcherTwin(List<String> candidates, Layout optifineLayout) {
        String twin = "assets/" + optifineLayout.namespace() + "/mcpatcher/" + optifineLayout.subpath();
        for (String candidate : candidates) {
            if (canonicalPackPath(candidate).equals(twin)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether {@code fileName} ends in a {@code .properties} extension, any ASCII case.
     * Package-private so the contract test can pin it. The extension
     * is compared on its span: this runs for every scanned pack path
     * (and again inside every stem check), and the old form copied
     * the extension out with substring only to compare and discard it.
     */
    static boolean hasPropertiesExtension(String fileName) {
        // ASCII-only extension match: regionMatches(ignoreCase) also
        // folds Unicode case, so a dotless-i emissive.propert\u0131es or
        // long-s emissive.propertie\u017f declared the emissive suffix
        // (honoured, silent), a cit.propert\u0131es installed as the CIT
        // global config and a CTM rule file with a Unicode-fold
        // extension scanned as a rule, instead of staying dead like any
        // other mistyped extension.
        return fileName.length() >= ".properties".length()
                && asciiEqualsIgnoreCase(fileName,
                        fileName.length() - ".properties".length(),
                        fileName.length(), ".properties");
    }

    /**
     * Whether {@code fileName} is {@code stem} plus a .properties
     * extension, either in any case: a Windows-authored pack may ship
     * {@code EMISSIVE.properties} or {@code COLOR.properties} at the
     * root, and the exact-lowercase stem match left the fixed-name
     * config silently dead (or, for {@code NATURAL.properties}, never
     * even reported unsupported).
     */
    // Package-private so the contract test can pin it. The stem is
    // compared on its span, as in isChannelColormap above: the fixed
    // stems are probed in turn for root files, so the old substring
    // stem copy (plus the extension copy inside the check below)
    // was paid several times per file only to be discarded.
    static boolean isStemProperties(String fileName, String stem) {
        // ASCII-only stem match: regionMatches(ignoreCase) also folds
        // Unicode case, so a dotless-i em\u0131ss\u0131ve.properties or
        // long-s emi\u017f\u017five.properties declared the emissive
        // suffix (honoured, silent) and a c\u0131t.properties installed
        // as the CIT global config, instead of staying dead like any
        // other mistyped stem.
        return fileName.length() == stem.length() + ".properties".length()
                && asciiEqualsIgnoreCase(fileName, 0, stem.length(), stem)
                && fileName.charAt(stem.length()) == '.'
                && hasPropertiesExtension(fileName);
    }

    /** The canonical fixed-name root stem for {@code fileName}, else null. */
    private static String canonicalFixedStem(String fileName) {
        if (isStemProperties(fileName, "color")) {
            return "color";
        }
        if (isStemProperties(fileName, "cit")) {
            return "cit";
        }
        if (isStemProperties(fileName, "emissive")) {
            return "emissive";
        }
        if (isStemProperties(fileName, "natural")) {
            return "natural";
        }
        return null;
    }

    /**
     * {@code path} with its .properties extension in the canonical
     * lowercase spelling. An already-lowercase extension (the normal
     * pack spelling) and a path with no such extension return the
     * path itself; only a differently-cased extension is rewritten,
     * in place in one copy, since the canonical spelling is the same
     * length as the span it replaces.
     */
    private static String canonicalPropertiesPath(String path) {
        if (path.endsWith(".properties") || !hasPropertiesExtension(path)) {
            return path;
        }
        char[] chars = path.toCharArray();
        ".properties".getChars(0, ".properties".length(), chars,
                path.length() - ".properties".length());
        return new String(chars);
    }

    /**
     * The canonical spelling of a pack root folder, or null when
     * {@code segment} is neither root: a Windows-authored pack may ship
     * {@code OPTIFINE/} or {@code MCPATCHER/} in a zip or on a
     * case-sensitive filesystem, and the exact-lowercase match left
     * every rule under it silently dead.
     */
    private static String canonicalRoot(String segment) {
        if (asciiEqualsIgnoreCase(segment, "mcpatcher")) {
            return "mcpatcher";
        }
        if (asciiEqualsIgnoreCase(segment, "optifine")) {
            return "optifine";
        }
        return null;
    }

    /** The canonical spelling of a kind folder, or null when neither. */
    private static String canonicalKind(String segment) {
        if (asciiEqualsIgnoreCase(segment, "ctm")) {
            return "ctm";
        }
        if (asciiEqualsIgnoreCase(segment, "cit")) {
            return "cit";
        }
        return null;
    }

    /**
     * Whether a CTM {@code method=} value is {@code vertical+horizontal}
     * (the rule's {@code verticalFirst}). ASCII case only, like the
     * folder/key reads below: {@code equalsIgnoreCase} also folds Unicode
     * case, so a dotless-i {@code vert\u0131cal+hor\u0131zontal} folded
     * onto this method instead of reading as some other method. Null
     * (no {@code method=}) is not this method, as before. Package-private
     * so the contract test can drive the seat the scanner reads.
     */
    static boolean verticalFirstMethod(String method) {
        return method != null && asciiEqualsIgnoreCase(method, "vertical+horizontal");
    }

    /**
     * ASCII-only case-insensitive match for the fixed assets/root/kind
     * folder names, the known CTM keys and the CTM method value: {@code equalsIgnoreCase}
     * also folds Unicode case, so a long-s {@code a\u017fsets/} top
     * folder, a dotless-i {@code opt\u0131fine/} root or a
     * {@code c\u0131t/} kind folder loaded as the known folder instead
     * of staying dead like any other mistyped segment, and a
     * kelvin/long-s/dotless-i CTM key counted as known (see the
     * unknown-key check). {@code mcpatcher}/{@code ctm} have no
     * Unicode fold and move to the same match for parity. Both sides
     * lower ASCII-only, so camelCase known keys match any ASCII case.
     */
    private static boolean asciiEqualsIgnoreCase(String segment, String known) {
        if (segment.length() != known.length()) {
            return false;
        }
        for (int i = 0; i < known.length(); i++) {
            char a = segment.charAt(i);
            char b = known.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code path} with its assets folder, root folder, fixed-name
     * root stem, kind folder and .properties extension in the
     * canonical lowercase
     * spelling, so two spellings of one file dedupe and shadow across
     * cases; the scanned path itself keeps the pack's actual spelling.
     *
     * <p>The first four segments are read on their spans instead of
     * splitting the whole path into an array of substrings and
     * joining it back: this runs for every scanned pack path, and the
     * normal already-canonical spelling paid that split, a substring
     * per segment and the join only to rebuild the identical string.
     * Every canonical spelling is the same length as the span it
     * replaces, so a path that does change is one copy with the
     * changed spans overwritten, and a path that does not returns
     * itself. The namespace segment, everything past the kind folder
     * and trailing empty segments are untouched, exactly as the
     * split-and-join ruled. Package-private so the contract test can
     * pin the rulings.
     */
    static String canonicalPackPath(String path) {
        int firstSlash = path.indexOf('/');
        int secondSlash = firstSlash < 0 ? -1 : path.indexOf('/', firstSlash + 1);
        int thirdSlash = secondSlash < 0 ? -1 : path.indexOf('/', secondSlash + 1);
        if (thirdSlash < 0 || !asciiEqualsIgnoreCase(path, 0, firstSlash, "assets")) {
            return canonicalPropertiesPath(path);
        }
        String root = asciiEqualsIgnoreCase(path, secondSlash + 1, thirdSlash, "mcpatcher")
                ? "mcpatcher"
                : asciiEqualsIgnoreCase(path, secondSlash + 1, thirdSlash, "optifine")
                        ? "optifine" : null;
        if (root == null) {
            return canonicalPropertiesPath(path);
        }
        int fourthSlash = path.indexOf('/', thirdSlash + 1);
        int segmentStart = thirdSlash + 1;
        int segmentEnd = fourthSlash < 0 ? path.length() : fourthSlash;
        String segmentReplacement = fourthSlash < 0
                ? canonicalFixedStemFileName(path, segmentStart, segmentEnd)
                : asciiEqualsIgnoreCase(path, segmentStart, segmentEnd, "ctm") ? "ctm"
                        : asciiEqualsIgnoreCase(path, segmentStart, segmentEnd, "cit") ? "cit" : null;
        boolean assetsExact = path.startsWith("assets/");
        boolean rootExact = path.regionMatches(secondSlash + 1, root, 0, root.length());
        boolean segmentExact = segmentReplacement == null
                || path.regionMatches(segmentStart, segmentReplacement, 0, segmentReplacement.length());
        boolean extensionExact = !hasPropertiesExtension(path) || path.endsWith(".properties");
        if (assetsExact && rootExact && segmentExact && extensionExact) {
            return path;
        }
        char[] chars = path.toCharArray();
        if (!assetsExact) {
            "assets".getChars(0, "assets".length(), chars, 0);
        }
        if (!rootExact) {
            root.getChars(0, root.length(), chars, secondSlash + 1);
        }
        if (!segmentExact) {
            segmentReplacement.getChars(0, segmentReplacement.length(), chars, segmentStart);
        }
        if (!extensionExact) {
            ".properties".getChars(0, ".properties".length(), chars,
                    path.length() - ".properties".length());
        }
        return new String(chars);
    }

    /**
     * The canonical fixed-name root file name for the span
     * {@code [start, end)} of {@code path} — a fixed stem plus a
     * .properties extension, either in any ASCII case — else null.
     * The span form of {@link #canonicalFixedStem} plus its
     * extension, read without copying the segment out.
     */
    private static String canonicalFixedStemFileName(String path, int start, int end) {
        if (path.length() < ".properties".length()
                || !asciiEqualsIgnoreCase(path, path.length() - ".properties".length(),
                        path.length(), ".properties")) {
            return null;
        }
        int stemLength = end - start - ".properties".length();
        if (stemLength <= 0 || path.charAt(start + stemLength) != '.') {
            return null;
        }
        if (stemLength == "color".length()
                && asciiEqualsIgnoreCase(path, start, start + stemLength, "color")) {
            return "color.properties";
        }
        if (stemLength == "cit".length()
                && asciiEqualsIgnoreCase(path, start, start + stemLength, "cit")) {
            return "cit.properties";
        }
        if (stemLength == "emissive".length()
                && asciiEqualsIgnoreCase(path, start, start + stemLength, "emissive")) {
            return "emissive.properties";
        }
        if (stemLength == "natural".length()
                && asciiEqualsIgnoreCase(path, start, start + stemLength, "natural")) {
            return "natural.properties";
        }
        return null;
    }

    /**
     * How canonical a spelling is, for both-ship precedence: an exact
     * lowercase assets folder outranks an exact lowercase root, which
     * outranks an exact lowercase fixed-name stem or kind folder,
     * which outranks an exact lowercase extension, so
     * {@code assets/.../OPTIFINE/CTM/glass.PROPERTIES} beats
     * {@code ASSETS/.../optifine/ctm/glass.properties} and the fully
     * lowercase spelling beats both.
     */
    private static int spellingRank(String path) {
        String[] seg = splitSlashKeepTrailing(path);
        int rank = path.endsWith(".properties") ? 1 : 0;
        if (seg.length == 4 && asciiEqualsIgnoreCase(seg[0], "assets")) {
            String stem = canonicalFixedStem(seg[3]);
            if (stem != null && seg[3].startsWith(stem + ".")) {
                rank += 2;
            }
        }
        if (seg.length >= 5 && asciiEqualsIgnoreCase(seg[0], "assets")
                && seg[3].equals(canonicalKind(seg[3]))) {
            rank += 2;
        }
        if (seg.length >= 4 && asciiEqualsIgnoreCase(seg[0], "assets")
                && seg[2].equals(canonicalRoot(seg[2]))) {
            rank += 4;
        }
        if (seg.length >= 4 && seg[0].equals("assets")) {
            rank += 8;
        }
        return rank;
    }

    /**
     * {@code block_<name>.properties} ⇒ matchBlocks {@code <name>};
     * anything else infers nothing. The {@code block_} prefix is
     * recognised in any case (a Windows-authored pack may ship
     * {@code BLOCK_glass.properties}); the extracted name keeps the
     * pack's spelling, and matching lowercases it.
     */
    static List<String> inferMatchBlocks(String propertiesPath) {
        // Scanned on bounds over the path itself, as
        // filenameNumericId below already is: this runs for every
        // CTM rule file, and the old form copied the file name out,
        // then copied its block_ prefix out again, only to compare
        // both and discard them; only the inferred name, when there
        // is one, is copied out now.
        int fileStart = propertiesPath.lastIndexOf('/') + 1;
        int fileLength = propertiesPath.length() - fileStart;
        // ASCII-only prefix: regionMatches(ignoreCase) also folds the
        // Kelvin sign (U+212A) to k, so a kelvin-spelled blocK_ prefix
        // inferred a match block instead of staying an unrecognised
        // filename like any other Unicode spelling.
        if (fileLength >= "block_".length()
                && asciiEqualsIgnoreCase(propertiesPath, fileStart,
                        fileStart + "block_".length(), "block_")
                && hasPropertiesExtension(propertiesPath)) {
            int nameStart = fileStart + "block_".length();
            int nameEnd = propertiesPath.length() - ".properties".length();
            if (nameEnd > nameStart) {
                return List.of(propertiesPath.substring(nameStart, nameEnd));
            }
        }
        return List.of();
    }

    /**
     * The numeric id a {@code block<N>.properties} filename names, else
     * null. The {@code block} prefix is recognised in any case, so
     * {@code BLOCK20.properties} resolves (or refuses by name) like
     * {@code block20.properties} instead of silently matching nothing.
     */
    static Integer filenameNumericId(String propertiesPath) {
        // In-place span scan over the path itself: this runs for every
        // scanned properties path, and the file-name and digit-span
        // substring copies plus the chars() stream were paid even by
        // the overwhelmingly common non-numeric names.
        int fileStart = propertiesPath.lastIndexOf('/') + 1;
        int digitsStart = fileStart + "block".length();
        int digitsEnd = propertiesPath.length() - ".properties".length();
        // ASCII-only prefix, extension and digits, as in
        // inferMatchBlocks: regionMatches(ignoreCase) folds the Kelvin
        // sign to k, and Character.isDigit/Integer.parseInt read
        // non-ASCII digits, so kelvin- and Arabic-Indic-spelled
        // filenames resolved a legacy id instead of staying
        // unrecognised. The span comparisons keep those rulings.
        if (digitsEnd <= digitsStart
                || !asciiEqualsIgnoreCase(propertiesPath, fileStart, digitsStart, "block")
                || !asciiEqualsIgnoreCase(propertiesPath, digitsEnd,
                        propertiesPath.length(), ".properties")) {
            return null;
        }
        int value = 0;
        for (int i = digitsStart; i < digitsEnd; i++) {
            char c = propertiesPath.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            int digit = c - '0';
            // Overflow refuses exactly as Integer.parseInt did; long
            // leading-zero runs still parse, as they did before.
            if (value > (Integer.MAX_VALUE - digit) / 10) {
                return null;
            }
            value = value * 10 + digit;
        }
        return value;
    }

    private record Layout(String namespace, String root, String kind, String subpath) {
    }

    /** Parses {@code assets/<ns>/<root>/<kind>/<rest>.properties}; null when not a rule file. */
    private static Layout parseLayout(String path) {
        if (!hasPropertiesExtension(path)) {
            return null;
        }
        String[] seg = splitSlash(path);
        if (seg.length < 4 || !asciiEqualsIgnoreCase(seg[0], "assets")) {
            return null;
        }
        String root = canonicalRoot(seg[2]);
        if (root == null) {
            return null;
        }
        // MP-5: color.properties sits directly under the root, not in a kind directory.
        if (seg.length == 4 && ColorPropertiesPaths.isRootColorProperties(path)) {
            return new Layout(seg[1], root, "color", "color.properties");
        }
        // The global CIT config also sits directly under the root in the
        // OptiDocs spelling; the cit/cit.properties form is a cit-kind
        // path the scan loop recognises by subpath.
        if (seg.length == 4 && isStemProperties(seg[3], "cit")) {
            return new Layout(seg[1], root, "citglobal", "cit.properties");
        }
        if (seg.length < 5) {
            return null;
        }
        String kind = canonicalKind(seg[3]);
        if (kind == null) {
            return null;
        }
        StringBuilder sub = new StringBuilder(kind);
        for (int i = 4; i < seg.length; i++) {
            sub.append('/').append(seg[i]);
        }
        // Canonical kind and extension spelling, so CIT/cit.PROPERTIES
        // is the global config and root twins shadow across spellings;
        // the scanned path itself keeps the pack's actual spelling.
        return new Layout(seg[1], root, kind, canonicalPropertiesPath(sub.toString()));
    }

    /**
     * Whether a {@code layer=} value names a cutout layer the overlay
     * second-quad route can draw: absent, or {@code cutout} /
     * {@code cutout_mipped} stripped of ASCII whitespace in any ASCII
     * case. Compared in place over the trimmed span; the value used to
     * pay an {@code asciiTrim} substring plus a {@code toLowerCase}
     * copy per CTM rule only to be compared against the two names.
     * Neither name contains {@code k} or {@code s}, the two letters a
     * Unicode fold could reach (Kelvin sign, long s), so the ASCII
     * scan rules exactly as the lower-cased copy did, lookalikes
     * included. Package-private so the contract test can pin it.
     */
    static boolean isCutoutLayer(String layerValue) {
        if (layerValue == null) {
            return true;
        }
        int start = 0;
        int end = layerValue.length();
        while (start < end && isAsciiWhitespace(layerValue.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(layerValue.charAt(end - 1))) {
            end--;
        }
        return asciiEqualsIgnoreCase(layerValue, start, end, "cutout")
                || asciiEqualsIgnoreCase(layerValue, start, end, "cutout_mipped");
    }

    /**
     * Span form of {@link #asciiEqualsIgnoreCase(String, String)}:
     * both sides fold ASCII-only, exactly as that form rules, so a
     * span of a longer string compares as its substring copy did.
     */
    private static boolean asciiEqualsIgnoreCase(String s, int start, int end, String known) {
        if (end - start != known.length()) {
            return false;
        }
        for (int i = 0; i < known.length(); i++) {
            char a = s.charAt(start + i);
            char b = known.charAt(i);
            if (a >= 'A' && a <= 'Z') {
                a = (char) (a + ('a' - 'A'));
            }
            if (b >= 'A' && b <= 'Z') {
                b = (char) (b + ('a' - 'A'));
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }

    /**
     * Trims ASCII whitespace only (space/tab/CR/LF/VT/FF), the
     * properties grammar's whitespace. {@link String#trim} also
     * strips every control at or below space, so a control-padded
     * value ({@code layer=<FS>cutout},
     * {@code suffix.emissive=<FS>_glow}) landed as the canonical
     * form even though {@link McPatcherProperties} keeps that pad
     * in the value and an em-space pad already misses; it now
     * degrades like any other garbled value.
     */
    private static String asciiTrim(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return s.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
    }
}
