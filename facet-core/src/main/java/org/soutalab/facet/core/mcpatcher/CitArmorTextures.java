package org.soutalab.facet.core.mcpatcher;

import java.util.Map;

/**
 * Armor texture replacement seat for CIT (q-facet-v041-0045).
 *
 * <p>An armor rule's {@code texture} names the replacement sheet set;
 * the live renderer asks for one layer of one material at a time.
 * Following the OptiFine layout, a base name expands to
 * {@code <base>_layer_1.png} / {@code <base>_layer_2.png}, and
 * leather additionally has the {@code _overlay} variants worn over the
 * dyed base. When the rule's texture already ends in a layer suffix
 * it is used verbatim for that layer and the sibling layer is derived
 * by swapping the suffix.</p>
 *
 * <p>The base name is resolved against the rule's properties path
 * like every other McPatcher texture reference (bare names beside the
 * {@code .properties}, {@code ./} relative, {@code ~/} under the
 * mcpatcher/optifine root, {@code /} and slash paths under the
 * namespace, full {@code namespace:path} verbatim) and returned as a
 * {@code namespace:path} resource location, which is what the armor
 * renderer asks the item for. Returning the raw pack spelling made
 * every normal form miss: {@code texture=diamond} became
 * {@code minecraft:diamond_layer_1.png} instead of the sheet beside
 * the rule. A traversal outside the pack resolves to null, keeping
 * the vanilla sheet.</p>
 */
public final class CitArmorTextures {

    private CitArmorTextures() {}

    /** Sheet 1: helmet, chestplate and boots. */
    public static final int LAYER_MAIN = 1;
    /** Sheet 2: leggings. */
    public static final int LAYER_LEGGINGS = 2;

    /**
     * The texture path for one armor layer, or null when the rule has
     * no texture. {@code layer} is {@link #LAYER_MAIN} or
     * {@link #LAYER_LEGGINGS}; {@code overlay} selects the leather
     * overlay variant.
     */
    public static String textureFor(CitRule rule, int layer, boolean overlay) {
        if (rule == null) {
            return null;
        }
        // A named texture.<material>_layer_N[_overlay] sheet wins for its
        // seat; its value already names the sheet file, so no layer suffix
        // is derived. Refusal guarantees at most one material per seat.
        String seat = "layer_" + layer + (overlay ? "_overlay" : "");
        if (rule.layerTextures() != null) {
            for (Map.Entry<String, String> e : rule.layerTextures().entrySet()) {
                if (seat.equals(CitRule.layerKey(e.getKey()))) {
                    return resolveSheet(e.getValue(), rule.sourceName());
                }
            }
        }
        if (rule.texture() == null) {
            return null;
        }
        // The trimmed bounds and the .png extension are scanned in
        // place: textureFor runs per armor layer ask, and the blank
        // scan plus asciiTrim copy plus extension substring plus
        // strip substring copied the name three times before
        // resolveSource ever saw it. One substring of the final
        // bounds is all resolveSource needs. Exact: ASCII-whitespace
        // pads still land, control/em-space pads stay in the name
        // and miss, an all-ASCII-whitespace value is still absent,
        // and the author's extension spelling is still kept.
        int start = asciiTrimStart(rule.texture());
        int end = asciiTrimEnd(rule.texture(), start);
        if (start == end) {
            return null;
        }
        String extension = ".png";
        int baseEnd = end;
        if (end - start >= ".png".length()
                && regionMatchesAsciiIgnoreCase(rule.texture(), end - ".png".length(), ".png")) {
            extension = rule.texture().substring(end - ".png".length(), end);
            baseEnd = end - ".png".length();
        }
        String base = rule.texture().substring(start, baseEnd);
        String resolved = SkyLayer.resolveSource(base,
                rule.sourceName() == null ? "" : rule.sourceName());
        if (resolved == null) {
            return null;
        }
        base = toResourceLocation(resolved);
        // An authored overlay sheet (leather_layer_1_overlay) names
        // the overlay seat the way a plain _layer_N name names its
        // layer: strip the overlay segment (keeping its spelling)
        // so the layer digit can swap below, instead of deriving a
        // dead leather_layer_1_overlay_layer_1_overlay. Only after a
        // layer suffix - a bare _overlay name is the author's stem.
        String authoredOverlay = null;
        int overlayStart = base.length() - "_overlay".length();
        if (overlayStart > 0
                && regionMatchesAsciiIgnoreCase(base, overlayStart, "_overlay")
                && layerSuffixStart(base.substring(0, overlayStart)) >= 0) {
            authoredOverlay = base.substring(overlayStart);
            base = base.substring(0, overlayStart);
        }
        String suffix = "_layer_" + layer;
        // A Windows-authored pack may name diamond_LAYER_1: the named-sheet
        // keys and the .PNG extension are already recognised in any case,
        // so recognise the layer suffix the same way and keep the author's
        // spelling, swapping only the layer digit for the sibling sheet
        // (diamond_LAYER_2, with _OVERLAY to match) instead of deriving a
        // dead diamond_LAYER_1_layer_2.
        int layerSuffix = layerSuffixStart(base);
        boolean uppercaseSuffix = layerSuffix >= 0
                && base.regionMatches(layerSuffix, "_LAYER_", 0, "_LAYER_".length());
        if (layerSuffix >= 0) {
            base = base.substring(0, base.length() - 1) + layer;
        } else {
            base = base + suffix;
        }
        if (overlay) {
            base = base + (authoredOverlay != null ? authoredOverlay
                    : uppercaseSuffix ? "_OVERLAY" : "_overlay");
        }
        return base + extension;
    }


    /**
     * Start index of a trailing {@code _layer_1}/{@code _layer_2} suffix in
     * any case, or -1 when the base name carries none.
     */
    private static int layerSuffixStart(String base) {
        int start = base.length() - "_layer_1".length();
        return start >= 0
                && regionMatchesAsciiIgnoreCase(base, start, "_layer_")
                && (base.charAt(base.length() - 1) == '1'
                        || base.charAt(base.length() - 1) == '2')
                ? start : -1;
    }

    /** Resolve one named sheet value verbatim (no layer suffix derived). */
    private static String resolveSheet(String value, String sourceName) {
        // Same in-place bounds scan as textureFor: one substring of
        // the trimmed, extension-stripped bounds for resolveSource.
        int start = asciiTrimStart(value);
        int end = asciiTrimEnd(value, start);
        String extension = ".png";
        int baseEnd = end;
        if (end - start >= ".png".length()
                && regionMatchesAsciiIgnoreCase(value, end - ".png".length(), ".png")) {
            extension = value.substring(end - ".png".length(), end);
            baseEnd = end - ".png".length();
        }
        String base = value.substring(start, baseEnd);
        String resolved = SkyLayer.resolveSource(base, sourceName == null ? "" : sourceName);
        return resolved == null ? null : toResourceLocation(resolved) + extension;
    }

    /** {@code assets/<namespace>/<path>} → {@code <namespace>:<path>}. */
    private static String toResourceLocation(String resolved) {
        // resolveSource preserves the pack's ASSETS/ spelling (bare names
        // beside an ASSETS/... properties file, the ~/ form and a raw
        // ASSETS/... reference all carry it), so the segment is recognised
        // in any case: an exact match would fall through to a dead
        // minecraft:ASSETS/minecraft/... location. Namespace and path
        // spelling are the author's and stay untouched.
        //
        // The two segment boundaries are scanned in place instead of
        // split("/", 3): textureFor runs per armor layer ask, and the
        // split built the segment array plus a string per segment for a
        // fixed two-slash test. Exact: conversion happens only when the
        // first segment is the six-letter assets word (any ASCII case,
        // slash at index 6) and a second slash exists - the namespace is
        // whatever sits between the slashes (empty included) and the path
        // is everything after the second slash, further slashes kept,
        // exactly the split's third segment. Anything else (no second
        // slash, a longer first segment, a Unicode-fold spelling) keeps
        // the minecraft: fallback over the whole resolved path.
        if (resolved.length() > 6 && resolved.charAt(6) == '/'
                && regionMatchesAsciiIgnoreCase(resolved, 0, "assets")) {
            int secondSlash = resolved.indexOf('/', 7);
            if (secondSlash >= 0) {
                return resolved.substring(7, secondSlash) + ":"
                        + resolved.substring(secondSlash + 1);
            }
        }
        return "minecraft:" + resolved;
    }

    /**
     * Bounds of the ASCII-whitespace trim (space/tab/CR/LF/VT/FF),
     * the whitespace the properties layer recognises.
     * {@code String.trim} also strips every control at or below
     * space, so an escaped control pad surviving that layer
     * ({@code texture=\\u001cdiamond}) landed as the canonical
     * sheet while an em-space pad stayed in the name and missed.
     * Scanned in place; the caller substrings the bounds once.
     */
    private static int asciiTrimStart(String value) {
        int start = 0;
        while (start < value.length() && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        return start;
    }

    private static int asciiTrimEnd(String value, int start) {
        int end = value.length();
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        return end;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == '\u000B' || c == '\f';
    }

    // The assets segment, layer/overlay suffixes and .png extension
    // are fixed ASCII words recognised in any ASCII case
    // (Windows-authored packs). regionMatches(ignoreCase) also folds
    // Unicode case, so a long-s a\u017fsets segment converted to the
    // live namespace location instead of staying dead like any other
    // mistyped segment. Match ASCII-only; _overlay, _layer_ and .png
    // have no Unicode fold and move for parity.
    private static boolean regionMatchesAsciiIgnoreCase(String value, int offset, String word) {
        if (offset < 0 || offset + word.length() > value.length()) {
            return false;
        }
        for (int i = 0; i < word.length(); i++) {
            if (asciiLower(value.charAt(offset + i)) != asciiLower(word.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }
}
