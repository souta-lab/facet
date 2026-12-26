package org.soutalab.facet.core.cem;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.soutalab.facet.core.mcpatcher.PackResourceSource;

/**
 * Scans a {@link PackResourceSource} for G5 CEM {@code .jem} models exclusively under
 * {@code assets/minecraft/optifine/cem/<modelName>.jem} ({@code mcpatcher/cem} is ignored per G5).
 * The {@code assets/optifine/cem} folder segments and the extension are
 * recognised in any ASCII case ({@code ASSETS/minecraft/OPTIFINE/CEM/cow.JEM}
 * loads; the canonical lowercase folder wins when both spellings ship,
 * folder rank outranking extension), while the {@code minecraft}
 * namespace and the model stem stay exact
 * and the pack's actual folder spelling is carried into the model path so
 * external {@code .jpm} references resolve inside it.
 * Any {@code .jem} that fails validation is rejected as a whole and recorded in {@link Result#skipped()}.
 */
public final class CemPackScanner {

    public static final String CEM_PREFIX = "assets/minecraft/optifine/cem/";
    public static final String JEM_SUFFIX = ".jem";

    public record SkippedModel(String path, String reason) {
        public SkippedModel {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException("SkippedModel path must not be null or blank");
            }
            if (reason == null || reason.isBlank()) {
                throw new IllegalArgumentException("SkippedModel reason must not be null or blank");
            }
        }
    }

    public record Result(
            Map<String, CemProgram> programs,
            List<SkippedModel> skipped) {
        public Result {
            programs = Collections.unmodifiableMap(new LinkedHashMap<>(programs));
            skipped = List.copyOf(skipped);
        }
    }

    private CemPackScanner() {}

    public static Result scan(PackResourceSource source) {
        if (source == null) {
            return new Result(Map.of(), List.of());
        }
        TreeSet<String> sortedPaths = new TreeSet<>(source.paths());
        Map<String, CemProgram> programs = new LinkedHashMap<>();
        List<SkippedModel> skipped = new ArrayList<>();
        CemModelParser.ResourceLoader loader = source::read;

        // One candidate per model name: when a pack ships both the
        // canonical lowercase folders and an uppercase twin (or both
        // extension spellings), the canonical spelling wins
        // deterministically instead of whichever path sorts first.
        Map<String, Candidate> best = new LinkedHashMap<>();
        for (String path : sortedPaths) {
            int rank = spellingRank(path);
            if (rank < 0 || !endsWithJem(path)) {
                continue;
            }
            String modelName = path.substring(CEM_PREFIX.length(), path.length() - JEM_SUFFIX.length());
            Candidate kept = best.get(modelName);
            if (kept == null || rank < kept.rank()) {
                best.put(modelName, new Candidate(path, rank));
            }
        }
        List<String> winners = new ArrayList<>();
        for (Candidate candidate : best.values()) {
            winners.add(candidate.path());
        }
        Collections.sort(winners);

        for (String path : winners) {
            String modelName = path.substring(CEM_PREFIX.length(), path.length() - JEM_SUFFIX.length());
            String variantBase = numberedVariantBase(modelName);
            if (variantBase != null) {
                // Era numbered variants (wolf2.jem, wolf3.jem, ...; the
                // unnumbered file is variant 1) are selected per entity,
                // but program lookup is base-name only, so a variant file
                // stored under its own key would silently never be
                // selected. Record it like any other skipped model until
                // a per-entity variant seat exists.
                skipped.add(new SkippedModel(path,
                        "numbered CEM variant '" + modelName + "' of '" + variantBase
                                + "' is never selected (no per-entity variant seat yet)"));
                continue;
            }
            if (modelName.isEmpty() || modelName.indexOf('/') >= 0) {
                // G5 models live directly under optifine/cem/; a subfolder
                // (or nameless) .jem is not loaded, but record it like any
                // other skipped model instead of dropping it silently.
                skipped.add(new SkippedModel(path,
                        "CEM model is not directly under " + CEM_PREFIX));
                continue;
            }
            try {
                byte[] bytes = source.read(path);
                if (bytes == null) {
                    continue;
                }
                String json = new String(bytes, StandardCharsets.UTF_8);
                CemProgram program = CemModelParser.parse(modelName, path, json, loader, null);
                programs.put(modelName, program);
            } catch (CemParseException | IOException e) {
                String message = e.getMessage();
                skipped.add(new SkippedModel(path,
                        message == null || message.isBlank() ? e.toString() : message));
            }
        }
        return new Result(programs, skipped);
    }

    private record Candidate(String path, int rank) {}

    /**
     * Spelling rank of a path under the CEM folders, or {@code -1} when it
     * is not under them. The {@code minecraft} namespace stays exact; the
     * {@code assets/optifine/cem} segments are recognised in any ASCII
     * case only, so Unicode folds ({@code a\u017fsets}, {@code opt\u0131fine})
     * stay dead like other mistyped segments (a
     * Windows-authored pack may ship {@code ASSETS/minecraft/OPTIFINE/CEM/}
     * in a zip or on a case-sensitive filesystem, as Sky/Mob already
     * accept for {@code assets}). Folder rank outranks extension rank, so
     * the canonical lowercase directory wins both-ship even against a
     * lowercase-extension file in an uppercase directory.
     */
    private static int spellingRank(String path) {
        String assets = "assets/minecraft/";
        String folders = "optifine/cem/";
        if (path.length() < CEM_PREFIX.length()
                || !asciiRegionMatchesIgnoreCase(path, 0, "assets")
                || !path.regionMatches(false, "assets".length(), "/minecraft/",
                        0, "/minecraft/".length())
                || !asciiRegionMatchesIgnoreCase(path, assets.length(), folders)) {
            return -1;
        }
        int folderRank = 0;
        if (!path.regionMatches(false, 0, "assets", 0, "assets".length())) {
            folderRank++;
        }
        if (!path.regionMatches(false, assets.length(), "optifine", 0, "optifine".length())) {
            folderRank++;
        }
        int cemStart = assets.length() + "optifine/".length();
        if (!path.regionMatches(false, cemStart, "cem", 0, "cem".length())) {
            folderRank++;
        }
        int extensionRank = path.endsWith(JEM_SUFFIX) ? 0 : 1;
        return folderRank * 2 + extensionRank;
    }

    /**
     * Whether {@code path} carries the {@code .jem} extension in any ASCII case
     * (Windows-authored packs ship {@code cow.JEM}); the model stem itself
     * stays exact, so {@code Cow.jem} is still a distinct model name.
     */
    private static boolean endsWithJem(String path) {
        return path.length() >= JEM_SUFFIX.length()
                && asciiRegionMatchesIgnoreCase(path,
                        path.length() - JEM_SUFFIX.length(), JEM_SUFFIX);
    }

    /**
     * ASCII-only case-insensitive region match: the ignore-case region
     * match also folds Unicode case, so a long-s {@code a\u017fsets} or
     * dotless-i {@code opt\u0131fine} folder would load as the known
     * spelling instead of staying dead like other mistyped segments.
     */
    private static boolean asciiRegionMatchesIgnoreCase(String s, int offset, String target) {
        if (offset < 0 || offset + target.length() > s.length()) {
            return false;
        }
        for (int i = 0; i < target.length(); i++) {
            char a = s.charAt(offset + i);
            char b = target.charAt(i);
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
     * Base model name when {@code modelName} is an era numbered variant
     * ({@code wolf2}, {@code zombie_villager10}: a letter-ending base plus a
     * numeric suffix of 2 or more), otherwise {@code null}. Suffix 0/1 and
     * digit-only names are not variant grammar and keep their old handling.
     */
    private static String numberedVariantBase(String modelName) {
        int i = modelName.length();
        // ASCII digits only: Character.isDigit also accepts Unicode
        // decimal/fullwidth digits, and every such digit passes the
        // single-char >= '2' test below, so wolf<fullwidth 1> would be
        // recorded as a never-selected variant even though suffix 0/1
        // is not variant grammar and the model stem stays exact.
        while (i > 0 && modelName.charAt(i - 1) >= '0' && modelName.charAt(i - 1) <= '9') {
            i--;
        }
        // ASCII letter only, for the same reason: Character.isLetter also
        // accepts Unicode letters, so a stem ending in one (wol\u017f2,
        // wolf\u00e93) was recorded as a numbered variant of a base no
        // entity kind can be named, instead of loading under its exact
        // stem like an underscore-ending stem (wolf_2) already does.
        char baseEnd = i == 0 ? '\0' : modelName.charAt(i - 1);
        if (i == 0 || i == modelName.length()
                || !((baseEnd >= 'a' && baseEnd <= 'z') || (baseEnd >= 'A' && baseEnd <= 'Z'))) {
            return null;
        }
        String suffix = modelName.substring(i);
        // The test is on the suffix value, not its spelling: leading
        // zeros do not make a variant, so wolf01/wolf001 (value 1) load
        // under their exact stem like wolf1, while wolf02/wolf010
        // (values 2 and 10) stay variants. Long suffixes are still
        // variants; only the >= 2 value test matters.
        int firstSignificant = 0;
        while (firstSignificant < suffix.length() && suffix.charAt(firstSignificant) == '0') {
            firstSignificant++;
        }
        int significantLength = suffix.length() - firstSignificant;
        boolean atLeastTwo = significantLength > 1
                || (significantLength == 1 && suffix.charAt(firstSignificant) >= '2');
        return atLeastTwo ? modelName.substring(0, i) : null;
    }
}
