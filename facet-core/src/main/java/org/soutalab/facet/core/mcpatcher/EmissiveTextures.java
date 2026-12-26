package org.soutalab.facet.core.mcpatcher;

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * OptiFine emissive textures (#2158): beside a base texture
 * {@code <name>.png} a pack may ship {@code <name>_e.png}, the sheet drawn
 * fullbright over the base wherever the base is drawn. This class owns the
 * pure pairing rule shared by the pack scanner and the atlas binding: an
 * emissive sheet counts only when its base texture sits in the same pack
 * listing, so an unrelated texture whose name merely ends in {@code _e}
 * (or an orphan {@code *_e.png} whose base the pack does not ship) is
 * never paired. A missing or unreadable emissive sheet therefore degrades
 * to the plain base rendering, never to a fabricated glow.
 *
 * <p>A pack may declare a different suffix in {@code emissive.properties}
 * ({@code suffix.emissive}, #2605); the scanner validates it with
 * {@link #validSuffix(String)} and threads it through the suffix-taking
 * overloads here. A valid custom suffix replaces the default {@code _e}
 * for that pack. An invalid one is refused by the scanner, which keeps
 * the default pairing and reports the config as unsupported, so a broken
 * declaration degrades to the pre-#2605 behaviour instead of pairing
 * arbitrary names.</p>
 */
public final class EmissiveTextures {

    /** The default OptiFine emissive suffix, without the {@code .png} extension. */
    public static final String SUFFIX = "_e";

    /** Longest accepted custom suffix; real packs use a handful of characters. */
    static final int MAX_SUFFIX_LENGTH = 16;

    private EmissiveTextures() {
    }

    /**
     * Whether {@code suffix} may be honoured as a custom emissive suffix:
     * 1-16 characters of {@code [A-Za-z0-9_-]}. The charset keeps the
     * suffix a plain file-name fragment — no path separators, dots, or
     * whitespace that could point pairing at another directory or
     * extension — and the length cap refuses declarations no pack means.
     */
    public static boolean validSuffix(String suffix) {
        if (suffix == null || suffix.isEmpty() || suffix.length() > MAX_SUFFIX_LENGTH) {
            return false;
        }
        for (int i = 0; i < suffix.length(); i++) {
            char c = suffix.charAt(i);
            boolean ok = c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                    || c >= '0' && c <= '9' || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** Whether {@code path} names an emissive sheet ({@code *_e.png}). */
    public static boolean isEmissivePath(String path) {
        return isEmissivePath(path, SUFFIX);
    }

    /** Whether {@code path} names an emissive sheet under {@code suffix}. */
    public static boolean isEmissivePath(String path, String suffix) {
        return validSuffix(suffix) && isEmissivePathChecked(path, suffix);
    }

    /**
     * {@link #isEmissivePath} for a suffix the caller already validated:
     * {@code pairs} scans every path in a pack listing, so revalidating
     * the same suffix (a walk of up to 16 characters) and cutting the
     * stem substring just to test it for null, per path, was pure waste
     * on pack load. The stem question is answered in place instead.
     */
    private static boolean isEmissivePathChecked(String path, String suffix) {
        // The extension spelling is the pack author's: a Windows-authored
        // pack may ship glowstone.PNG beside glowstone_e.PNG, and both
        // paths reach pairs() in the scanner listing. Recognise .png
        // case-insensitively (as TileRef and RandomEntityVariants do);
        // the suffix itself stays exact.
        if (path == null || !endsWithPng(path)) {
            return false;
        }
        int stemLength = path.length() - suffix.length() - ".png".length();
        return stemLength > 0 && path.charAt(stemLength - 1) != '/'
                && path.regionMatches(false, stemLength, suffix, 0, suffix.length());
    }

    private static boolean endsWithPng(String path) {
        return path.length() >= ".png".length()
                && path.regionMatches(true, path.length() - ".png".length(),
                        ".png", 0, ".png".length());
    }

    /** The emissive sheet path belonging to {@code basePath}, or null when it is not a {@code .png}. */
    public static String emissivePathFor(String basePath) {
        return emissivePathFor(basePath, SUFFIX);
    }

    /** The emissive sheet path belonging to {@code basePath} under {@code suffix}, or null. */
    public static String emissivePathFor(String basePath, String suffix) {
        if (basePath == null || !validSuffix(suffix) || !endsWithPng(basePath)
                || isEmissivePathChecked(basePath, suffix)) {
            return null;
        }
        // Keep the author's extension spelling so the derived sheet path
        // names the file the pack actually ships. Built in one sized
        // builder from the path's own ranges: cutting the stem and the
        // extension substrings first copied both halves just to
        // concatenate them back around the suffix.
        int stemEnd = basePath.length() - ".png".length();
        return new StringBuilder(basePath.length() + suffix.length())
                .append(basePath, 0, stemEnd)
                .append(suffix)
                .append(basePath, stemEnd, basePath.length())
                .toString();
    }

    /** The base texture path an emissive sheet belongs to, or null when it is not an emissive sheet. */
    public static String basePathFor(String emissivePath) {
        return basePathFor(emissivePath, SUFFIX);
    }

    /** The base texture path a sheet under {@code suffix} belongs to, or null. */
    public static String basePathFor(String emissivePath, String suffix) {
        return validSuffix(suffix) ? basePathForChecked(emissivePath, suffix) : null;
    }

    /** {@link #basePathFor} for a suffix the caller already validated. */
    private static String basePathForChecked(String emissivePath, String suffix) {
        if (!isEmissivePathChecked(emissivePath, suffix)) {
            return null;
        }
        // The check above already ruled a stem exists and does not end
        // at a directory slash, so the base path is the stem range
        // plus the extension range, built in one sized builder:
        // cutting both substrings first copied each half just to
        // concatenate them back together. This runs per emissive
        // sheet in every pack listing scan ({@link #pairs}).
        int stemLength = emissivePath.length() - suffix.length() - ".png".length();
        int extensionStart = emissivePath.length() - ".png".length();
        return new StringBuilder(stemLength + ".png".length())
                .append(emissivePath, 0, stemLength)
                .append(emissivePath, extensionStart, emissivePath.length())
                .toString();
    }

    /**
     * Every emissive pair in one pack listing, as a sorted map from base
     * texture path to emissive sheet path. A sheet is paired only when its
     * base is also in {@code paths}; the pairing is purely lexical, so a
     * corrupt sheet still pairs here and is refused later at decode/atlas
     * load time, where the base rendering remains the fallback.
     */
    public static Map<String, String> pairs(Collection<String> paths) {
        return pairs(paths, SUFFIX);
    }

    /** {@link #pairs(Collection)} under a custom {@code suffix}; invalid suffixes pair nothing. */
    public static Map<String, String> pairs(Collection<String> paths, String suffix) {
        if (!validSuffix(suffix)) {
            return Map.of();
        }
        // The scanner hands over a List, so membership against `paths`
        // directly is a linear scan per emissive sheet — quadratic in
        // pack size. Index once; a Set input needs no copy.
        Set<String> present = paths instanceof Set<String> set ? set : new HashSet<>(paths);
        TreeMap<String, String> out = new TreeMap<>();
        for (String path : paths) {
            String base = basePathForChecked(path, suffix);
            if (base != null && present.contains(base)) {
                out.put(base, path);
            }
        }
        // Not Map.copyOf: its iteration order is unspecified, so the
        // sorted order built above (and promised in the javadoc) was
        // discarded and consumers iterating the index's pairs saw a
        // per-run order. The unmodifiable sorted wrapper keeps the
        // TreeMap order and the same no-mutation contract.
        return Collections.unmodifiableSortedMap(out);
    }
}
