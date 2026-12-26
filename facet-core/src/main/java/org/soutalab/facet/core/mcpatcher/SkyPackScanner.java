package org.soutalab.facet.core.mcpatcher;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Custom Sky resource-pack scanner (issue #429 §7 / D5).
 *
 * <p>Scans {@code assets/<ns>/mcpatcher/sky/world<dim>/} under
 * {@link SkyLayer.Profile#MCPATCHER} and
 * {@code assets/<ns>/optifine/sky/world<dim>/} under
 * {@link SkyLayer.Profile#OPTIFINE_G5}. Leaves {@link McPatcherPackScanner}
 * and {@link McPatcherPackIndex} untouched.</p>
 *
 * <ul>
 *   <li><b>MCPatcher profile</b>: enumerates {@code sky.properties} (optional),
 *       {@code sky0.properties} (optional), then {@code sky1.properties},
 *       {@code sky2.properties}, ... stopping at the first missing index
 *       {@code i >= 1}. Also collects {@code sun.properties} and
 *       {@code moon_phases.properties} as celestial texture overrides.
 *       Supports any integer dimension ID.</li>
 *   <li><b>OptiFine G5 profile</b>: enumerates {@code sky1.properties} through
 *       {@code sky999.properties}, stopping at the first missing index.
 *       Dimensions outside {@code -1..9} are recorded in
 *       {@link Result#rejected()} and not loaded.</li>
 * </ul>
 */
public final class SkyPackScanner {

    public static final int MAX_SKY_INDEX = 999;
    public static final int G5_MIN_DIMENSION = -1;
    public static final int G5_MAX_DIMENSION = 9;

    private SkyPackScanner() {
    }

    /** A rejected or out-of-range sky entry recorded during scanning. */
    public record RejectedEntry(String path, String reason) {

        public RejectedEntry {
            // The scan only builds this from a sky file or world
            // directory it found and a diagnostic naming why that
            // entry was not loaded. A directly built entry froze a
            // null or blank path or reason unchecked instead, so the
            // rejected-entries line named no file, or no reason, and
            // the pack author could not find the broken sky entry.
            // Refuse where the entry freezes, by name, like the
            // sibling CelestialOverride and MobPackScanner entries.
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException(
                        "sky rejected path must not be null or blank");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException(
                        "sky rejected reason must not be null or blank");
            }
        }
    }

    /** A non-fatal parse warning (fallback applied) recorded during scanning. */
    public record WarningEntry(String path, String warning) {

        public WarningEntry {
            // The scan only builds this from a sky file it found and
            // a SkyLayer diagnostic naming the fallback it applied.
            // A directly built entry froze a null or blank path or
            // warning unchecked instead, so the parse-warnings line
            // named no file, or no reason, and the pack author could
            // not find the entry that fell back. Refuse where the
            // entry freezes, by name.
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException(
                        "sky warning path must not be null or blank");
            }
            if (warning == null || warning.isBlank()) {
                throw new IllegalArgumentException(
                        "sky warning warning must not be null or blank");
            }
        }
    }

    /** MCPatcher-only celestial texture override ({@code sun.properties} / {@code moon_phases.properties}). */
    public record CelestialOverride(int dimension, String propertiesPath, String sourceTexture) {
        public CelestialOverride {
            // tryLoadCelestial only builds this from a properties file it
            // found and a source texture it resolved and verified exists,
            // rejecting a blank source by name in the scan's rejected
            // table. A directly built override froze a null or blank path
            // unchecked instead: the install-time conversion then had no
            // texture to convert, so the override silently never replaced
            // the vanilla sun/moon bind. Refuse where the entry freezes,
            // with the same blank rule the scanner applies to the source.
            if (propertiesPath == null || propertiesPath.isBlank()) {
                throw new IllegalArgumentException(
                        "celestial override propertiesPath must not be null or blank");
            }
            if (sourceTexture == null || sourceTexture.isBlank()) {
                throw new IllegalArgumentException(
                        "celestial override sourceTexture must not be null or blank");
            }
        }
    }

    /** Aggregated result of scanning one {@link PackResourceSource} for Custom Sky definitions. */
    public record Result(
            Map<Integer, List<SkyLayer>> layersByDimension,
            Map<Integer, CelestialOverride> sunByDimension,
            Map<Integer, CelestialOverride> moonByDimension,
            List<RejectedEntry> rejected,
            List<WarningEntry> warnings) {

        public static final Result EMPTY = new Result(Map.of(), Map.of(), Map.of(), List.of(), List.of());

        public Result {
            // Freeze every table at construction, like the sibling
            // CemPackScanner.Result: scan() already hands over frozen
            // tables, but the record retained whatever a direct caller
            // passed, so mutating the producer's maps or layer lists
            // after install moved the held result (and its accessors
            // handed those same mutable tables back out). Copies keep
            // the producer's iteration order - scan()'s dimension
            // order included - and each dimension's layer list is
            // copied too, not just the outer map.
            Map<Integer, List<SkyLayer>> frozenLayers = new LinkedHashMap<>();
            layersByDimension.forEach((dimension, layers) ->
                    frozenLayers.put(dimension, List.copyOf(layers)));
            layersByDimension = Collections.unmodifiableMap(frozenLayers);
            sunByDimension = Collections.unmodifiableMap(new LinkedHashMap<>(sunByDimension));
            moonByDimension = Collections.unmodifiableMap(new LinkedHashMap<>(moonByDimension));
            rejected = List.copyOf(rejected);
            warnings = List.copyOf(warnings);
        }

        public Result(
                Map<Integer, List<SkyLayer>> layersByDimension,
                Map<Integer, CelestialOverride> sunByDimension,
                Map<Integer, CelestialOverride> moonByDimension,
                List<RejectedEntry> rejected) {
            this(layersByDimension, sunByDimension, moonByDimension, rejected, List.of());
        }

        public List<SkyLayer> layersFor(int dimension) {
            return layersByDimension.getOrDefault(dimension, List.of());
        }

        public boolean hasSkyLayers(int dimension) {
            return !layersFor(dimension).isEmpty();
        }

        public boolean isEmpty() {
            return layersByDimension.isEmpty() && sunByDimension.isEmpty() && moonByDimension.isEmpty();
        }
    }

    private record WorldDir(String namespace, String root, int dimension, String dirPath,
            int spellingRank, int leadingZeros)
            implements Comparable<WorldDir> {
        @Override
        public int compareTo(WorldDir o) {
            int c = this.namespace.compareTo(o.namespace);
            if (c != 0) {
                return c;
            }
            c = this.root.compareTo(o.root);
            if (c != 0) {
                return c;
            }
            return Integer.compare(this.dimension, o.dimension);
        }
    }

    public static Result scan(PackResourceSource source) throws IOException {
        Objects.requireNonNull(source, "source");

        Set<String> allPaths = new TreeSet<>();
        // One directory per (namespace, canonical root, dimension): when a
        // pack ships both the canonical lowercase folders and an uppercase
        // twin, the lowercase spelling wins deterministically instead of
        // whichever path the source enumerates first. A leading-zero
        // dimension twin (world01 beside world1) likewise loses to the
        // canonical dimension spelling: it still loads on its own, but
        // plain dirPath order seated it ahead of world1 ('0' < '1'), so
        // the canonical folder was silently ignored when both shipped.
        Map<String, WorldDir> bestDirs = new LinkedHashMap<>();
        for (String raw : source.paths()) {
            String path = raw.replace('\\', '/');
            allPaths.add(path);
            WorldDir wd = parseWorldDir(path);
            if (wd != null) {
                String key = wd.namespace() + "/" + wd.root() + "/" + wd.dimension();
                WorldDir kept = bestDirs.get(key);
                if (kept == null || wd.leadingZeros() < kept.leadingZeros()
                        || (wd.leadingZeros() == kept.leadingZeros()
                                && (wd.spellingRank() < kept.spellingRank()
                                        || (wd.spellingRank() == kept.spellingRank()
                                                && wd.dirPath().compareTo(kept.dirPath()) < 0)))) {
                    bestDirs.put(key, wd);
                }
            }
        }
        List<WorldDir> worldDirs = new ArrayList<>(bestDirs.values());
        Collections.sort(worldDirs);

        if (worldDirs.isEmpty()) {
            return Result.EMPTY;
        }

        Map<Integer, List<SkyLayer>> byDim = new TreeMap<>();
        Map<Integer, CelestialOverride> suns = new TreeMap<>();
        Map<Integer, CelestialOverride> moons = new TreeMap<>();
        List<RejectedEntry> rejected = new ArrayList<>();
        List<WarningEntry> warnings = new ArrayList<>();

        for (WorldDir wd : worldDirs) {
            SkyLayer.Profile profile = "mcpatcher".equals(wd.root())
                    ? SkyLayer.Profile.MCPATCHER
                    : SkyLayer.Profile.OPTIFINE_G5;

            if (profile == SkyLayer.Profile.OPTIFINE_G5
                    && (wd.dimension() < G5_MIN_DIMENSION || wd.dimension() > G5_MAX_DIMENSION)) {
                rejected.add(new RejectedEntry(
                        wd.dirPath(),
                        "OPTIFINE_G5 dimension out of supported range -1..9: " + wd.dimension()));
                continue;
            }

            List<SkyLayer> dimLayers = byDim.computeIfAbsent(wd.dimension(), k -> new ArrayList<>());
            if (profile == SkyLayer.Profile.MCPATCHER) {
                scanMcpatcherDir(source, allPaths, wd, dimLayers, suns, moons, rejected, warnings);
            } else {
                scanG5Dir(source, allPaths, wd, dimLayers, rejected, warnings);
            }
        }

        Map<Integer, List<SkyLayer>> frozen = new LinkedHashMap<>();
        for (Map.Entry<Integer, List<SkyLayer>> e : byDim.entrySet()) {
            if (!e.getValue().isEmpty()) {
                frozen.put(e.getKey(), List.copyOf(e.getValue()));
            }
        }
        return new Result(
                Collections.unmodifiableMap(frozen),
                Collections.unmodifiableMap(suns),
                Collections.unmodifiableMap(moons),
                List.copyOf(rejected),
                List.copyOf(warnings));
    }

    private static void scanMcpatcherDir(
            PackResourceSource source,
            Set<String> allPaths,
            WorldDir wd,
            List<SkyLayer> outLayers,
            Map<Integer, CelestialOverride> suns,
            Map<Integer, CelestialOverride> moons,
            List<RejectedEntry> rejected,
            List<WarningEntry> warnings) throws IOException {
        // Optional sky.properties (i = -1) and sky0.properties (i = 0): missing does NOT terminate.
        tryLoadLayer(source, allPaths, resolvePropertiesPath(allPaths, wd.dirPath() + "/sky.properties"),
                SkyLayer.Profile.MCPATCHER, outLayers, rejected, warnings);
        tryLoadLayer(source, allPaths, resolvePropertiesPath(allPaths, wd.dirPath() + "/sky0.properties"),
                SkyLayer.Profile.MCPATCHER, outLayers, rejected, warnings);

        // sky1.properties .. sky999.properties: terminate at the first missing index.
        for (int i = 1; i <= MAX_SKY_INDEX; i++) {
            String path = resolvePropertiesPath(allPaths, wd.dirPath() + "/sky" + i + ".properties");
            if (path == null) {
                break;
            }
            tryLoadLayer(source, allPaths, path, SkyLayer.Profile.MCPATCHER, outLayers, rejected, warnings);
        }

        // MCPatcher-only sun.properties and moon_phases.properties overrides.
        CelestialOverride sun = tryLoadCelestial(source, allPaths, wd.dimension(),
                resolvePropertiesPath(allPaths, wd.dirPath() + "/sun.properties"), rejected);
        if (sun != null) {
            suns.put(wd.dimension(), sun);
        }
        CelestialOverride moon = tryLoadCelestial(source, allPaths, wd.dimension(),
                resolvePropertiesPath(allPaths, wd.dirPath() + "/moon_phases.properties"), rejected);
        if (moon != null) {
            moons.put(wd.dimension(), moon);
        }
    }

    private static void scanG5Dir(
            PackResourceSource source,
            Set<String> allPaths,
            WorldDir wd,
            List<SkyLayer> outLayers,
            List<RejectedEntry> rejected,
            List<WarningEntry> warnings) throws IOException {
        // OptiFine G5 enumerates sky1..sky999 only and terminates at the first missing index.
        for (int k = 1; k <= MAX_SKY_INDEX; k++) {
            String path = resolvePropertiesPath(allPaths, wd.dirPath() + "/sky" + k + ".properties");
            if (path == null) {
                break;
            }
            tryLoadLayer(source, allPaths, path, SkyLayer.Profile.OPTIFINE_G5, outLayers, rejected, warnings);
        }
    }

    private static void tryLoadLayer(
            PackResourceSource source,
            Set<String> allPaths,
            String path,
            SkyLayer.Profile profile,
            List<SkyLayer> outLayers,
            List<RejectedEntry> rejected,
            List<WarningEntry> warnings) throws IOException {
        if (path == null || !allPaths.contains(path)) {
            return;
        }
        McPatcherProperties props;
        try {
            byte[] bytes = source.read(path);
            if (bytes == null) {
                rejected.add(new RejectedEntry(path, "unreadable properties file"));
                return;
            }
            props = McPatcherProperties.parse(new InputStreamReader(
                    new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            rejected.add(new RejectedEntry(path, "unreadable or unparseable properties file: " + e.getMessage()));
            return;
        }
        SkyLayer.ParseResult parsed = SkyLayer.parse(props, path, profile);
        for (String warning : parsed.warnings()) {
            warnings.add(new WarningEntry(path, warning));
        }
        if (!parsed.isValid()) {
            rejected.add(new RejectedEntry(path, parsed.rejectionReason()));
            return;
        }
        String texture = parsed.layer().source();
        String resolvedTexture = resolveTexturePath(source, allPaths, texture);
        if (resolvedTexture == null) {
            rejected.add(new RejectedEntry(path, "source texture not found: " + texture));
            return;
        }
        outLayers.add(resolvedTexture.equals(texture)
                ? parsed.layer() : parsed.layer().withSource(resolvedTexture));
    }

    /**
     * Whether the resolved texture path exists in the merged resource set. {@code allPaths} covers
     * the enumerated packs; a hit there is authoritative. A miss still tries {@code read}, because
     * the merged source also reaches vanilla assets that no pack enumerates. A read failure counts
     * as missing: the layer would bind a nonexistent texture and draw the magenta fallback skybox
     * with no diagnostic either way.
     */
    private static boolean textureExists(PackResourceSource source, Set<String> allPaths, String path)
            throws IOException {
        if (allPaths.contains(path)) {
            return true;
        }
        try {
            return source.read(path) != null;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private static CelestialOverride tryLoadCelestial(
            PackResourceSource source,
            Set<String> allPaths,
            int dimension,
            String path,
            List<RejectedEntry> rejected) throws IOException {
        if (path == null || !allPaths.contains(path)) {
            return null;
        }
        McPatcherProperties props;
        try {
            byte[] bytes = source.read(path);
            if (bytes == null) {
                rejected.add(new RejectedEntry(path, "unreadable celestial properties file"));
                return null;
            }
            props = McPatcherProperties.parse(new InputStreamReader(
                    new ByteArrayInputStream(bytes), StandardCharsets.UTF_8));
        } catch (IOException | RuntimeException e) {
            rejected.add(new RejectedEntry(path,
                    "unreadable or unparseable celestial properties file: " + e.getMessage()));
            return null;
        }
        String resolved = SkyLayer.resolveSource(SkyLayer.value(props, "source"), path);
        if (resolved == null || resolved.isBlank()) {
            rejected.add(new RejectedEntry(path, "missing or unsafe celestial source path"));
            return null;
        }
        String resolvedTexture = resolveTexturePath(source, allPaths, resolved);
        if (resolvedTexture == null) {
            rejected.add(new RejectedEntry(path, "celestial source texture not found: " + resolved));
            return null;
        }
        return new CelestialOverride(dimension, path, resolvedTexture);
    }

    /**
     * The actual pack path for a sky source texture: the resolved spelling
     * when it exists, else the same stem with the {@code .png} extension in
     * another case (a Windows-authored pack may ship {@code sky1.PNG} beside
     * {@code sky1.properties}, whose default texture is constructed as
     * {@code sky1.png}), else null. The stem stays exact, and the exact
     * spelling wins when both ship.
     */
    private static String resolveTexturePath(
            PackResourceSource source, Set<String> allPaths, String texture) throws IOException {
        if (textureExists(source, allPaths, texture)) {
            return texture;
        }
        if (texture.length() < ".png".length()
                || !regionMatchesAsciiIgnoreCase(texture, texture.length() - ".png".length(), ".png")) {
            return null;
        }
        String stem = texture.substring(0, texture.length() - ".png".length());
        for (String path : allPaths) {
            if (path.length() == texture.length() && path.startsWith(stem)
                    && regionMatchesAsciiIgnoreCase(path, stem.length(), ".png")) {
                return path;
            }
        }
        return null;
    }

    /**
     * The actual pack path for a constructed {@code .properties} name: the
     * canonical lowercase spelling when it ships, else the same stem with
     * the extension in another case (Windows-authored packs), else null.
     * The stem stays exact, so {@code SKY1.properties} is not a sky layer.
     */
    private static String resolvePropertiesPath(Set<String> allPaths, String constructed) {
        if (allPaths.contains(constructed)) {
            return constructed;
        }
        String stem = constructed.substring(0, constructed.length() - ".properties".length());
        for (String path : allPaths) {
            if (path.length() == constructed.length() && path.startsWith(stem)
                    && regionMatchesAsciiIgnoreCase(path, stem.length(), ".properties")) {
                return path;
            }
        }
        return null;
    }

    /**
     * Parses {@code assets/<ns>/<mcpatcher|optifine>/sky/world<dim>/<file>.properties}.
     * The folder segments are recognised in any case (a Windows-authored
     * pack may ship {@code OPTIFINE/SKY/WORLD0/} in a zip or on a
     * case-sensitive filesystem); the namespace stays exact, the profile
     * comes from the canonical root, and the directory path keeps the
     * pack's actual spelling so constructed file names resolve inside it.
     * {@code spellingRank} counts non-canonical folder segments, so the
     * exact lowercase directory wins when both spellings ship.
     */
    private static WorldDir parseWorldDir(String path) {
        if (path.length() < ".properties".length()
                || !regionMatchesAsciiIgnoreCase(path, path.length() - ".properties".length(), ".properties")) {
            return null;
        }
        // scan() runs this for every .properties path in the pack, and
        // split("/") allocated a segment array plus one string per
        // segment just to read six bounds. The suffix check above means
        // the last segment is non-empty, so split drops no trailing
        // empties here and exactly five slashes is exactly six
        // segments, empty interior segments included; scan the bounds
        // in place and substring only the segments actually kept.
        int slash1 = path.indexOf('/');
        int slash2 = slash1 < 0 ? -1 : path.indexOf('/', slash1 + 1);
        int slash3 = slash2 < 0 ? -1 : path.indexOf('/', slash2 + 1);
        int slash4 = slash3 < 0 ? -1 : path.indexOf('/', slash3 + 1);
        int slash5 = slash4 < 0 ? -1 : path.indexOf('/', slash4 + 1);
        if (slash5 < 0 || path.indexOf('/', slash5 + 1) >= 0
                || !segmentEqualsAsciiIgnoreCase(path, 0, slash1, "assets")
                || !segmentEqualsAsciiIgnoreCase(path, slash3 + 1, slash4, "sky")) {
            return null;
        }
        String root;
        if (segmentEqualsAsciiIgnoreCase(path, slash2 + 1, slash3, "mcpatcher")) {
            root = "mcpatcher";
        } else if (segmentEqualsAsciiIgnoreCase(path, slash2 + 1, slash3, "optifine")) {
            root = "optifine";
        } else {
            return null;
        }
        String worldSeg = path.substring(slash4 + 1, slash5);
        if (worldSeg.length() <= "world".length()
                || !regionMatchesAsciiIgnoreCase(worldSeg, 0, "world")) {
            return null;
        }
        // Plain digits only, with '-' only before a non-zero value:
        // parseInt would also accept a leading '+' (world+1) and signed
        // zero (world-0), landing both as the plain dimension folder.
        String dimText = worldSeg.substring("world".length());
        int start = dimText.startsWith("-") ? 1 : 0;
        boolean nonZero = false;
        for (int i = start; i < dimText.length(); i++) {
            char c = dimText.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            nonZero |= c != '0';
        }
        if (start == dimText.length() || (start == 1 && !nonZero)) {
            return null;
        }
        int dim;
        try {
            dim = Integer.parseInt(dimText);
        } catch (NumberFormatException e) {
            return null;
        }
        int rank = 0;
        if (!segmentEquals(path, 0, slash1, "assets")) {
            rank++;
        }
        if (!segmentEquals(path, slash2 + 1, slash3, root)) {
            rank++;
        }
        if (!segmentEquals(path, slash3 + 1, slash4, "sky")) {
            rank++;
        }
        if (!worldSeg.startsWith("world")) {
            rank++;
        }
        // Leading zeros in the dimension spelling (world01, world-01):
        // a lone such folder still loads as that dimension, but it is a
        // non-canonical twin when the plain spelling also ships, so the
        // count ranks it behind the canonical folder in scan().
        int leadingZeros = 0;
        while (start + leadingZeros < dimText.length() - 1
                && dimText.charAt(start + leadingZeros) == '0') {
            leadingZeros++;
        }
        // The directory path is the path up to the file segment, pack
        // spelling kept, exactly the five segments joined before.
        String dirPath = path.substring(0, slash5);
        return new WorldDir(path.substring(slash1 + 1, slash2), root, dim, dirPath,
                rank, leadingZeros);
    }

    // Folder segments and file extensions are fixed ASCII words
    // recognised in any ASCII case (Windows-authored packs).
    // equalsIgnoreCase/regionMatches(ignoreCase) also fold Unicode
    // case, so a long-s or dotless-i spelling landed as the known
    // folder/extension instead of staying dead like any other
    // mistyped segment. Match ASCII-only; source-path segment
    // folds in SkyLayer are a separate seat.
    /** Whether {@code path[start..end)} is {@code word}, ASCII case-insensitive, without materialising the segment. */
    private static boolean segmentEqualsAsciiIgnoreCase(String path, int start, int end,
            String word) {
        return end - start == word.length()
                && regionMatchesAsciiIgnoreCase(path, start, word);
    }

    /** Whether {@code path[start..end)} is exactly {@code word}, without materialising the segment. */
    private static boolean segmentEquals(String path, int start, int end, String word) {
        return end - start == word.length()
                && path.regionMatches(false, start, word, 0, word.length());
    }

    private static boolean regionMatchesAsciiIgnoreCase(String s, int offset, String word) {
        if (offset < 0 || offset + word.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (asciiLower(s.charAt(offset + i)) != asciiLower(word.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }
}
