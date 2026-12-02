/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.core.shader;

/**
 * The Iris storage-image spellings of the frame's render targets and their
 * canonical target names. A pack program that writes a target through an
 * image unit declares it under the image spelling - {@code colorimg<N>} for
 * {@code colortex<N>} (N in 0..15) and {@code shadowcolorimg<N>} for
 * {@code shadowcolor<N>} (N in 0..7) - while the frame owns the target only
 * under the canonical spelling. Every name consumer (the compiler's pass
 * graph edges, the executor's binding tables) must resolve through
 * {@link #canonical(String)}: an unmapped {@code colorimg0} matches no
 * target, no custom image and no texture, and the binding silently falls to
 * a 1x1 placeholder whose stores go nowhere (shadow hunt H2-04).
 * <p>
 * Spellings outside the defined ranges are not image spellings at all and
 * pass through unchanged, so a pack texture that happens to share the prefix
 * keeps its own name.
 * <p>
 * The hardware-sampler spellings are a separate family, kept out of
 * {@link #canonical(String)} on purpose: {@code shadowtex0HW} and
 * {@code shadowtex1HW} are <em>sampled</em> spellings of the shadow depth
 * targets {@code shadowtex0} / {@code shadowtex1} (the same depth image read
 * through a hardware comparison sampler, where {@code shadowtex0} /
 * {@code shadowtex1} are the raw reads), never storage images, so
 * {@link #isStorageImageSpelling(String)} must stay false for them. A name
 * consumer resolving a sampled binding must still apply
 * {@link #hardwareSamplerTarget(String)}: under the raw spelling the name
 * matches no target, and the binding falls to the 1x1 white fallback - with
 * a comparison sampler every sample of that fallback reads "fully lit", so
 * the pack's whole shadow presentation silently vanishes (ledger R-208,
 * Complementary audit C4-03).
 */
public final class PackImageNames {

    /** Highest index of the {@code colorimg} family (Iris: colorimg0..15). */
    public static final int MAX_COLOR_IMAGE_INDEX = 15;
    /** Highest index of the {@code shadowcolorimg} family (Iris: shadowcolorimg0..7). */
    public static final int MAX_SHADOW_COLOR_IMAGE_INDEX = 7;

    private PackImageNames() {
    }

    /**
     * The canonical render-target name for {@code name}: the target spelling
     * for an in-range storage-image spelling, {@code name} itself otherwise
     * (including {@code null}).
     */
    public static String canonical(String name) {
        if (name == null) {
            return null;
        }
        String mapped = mapPrefixed(name, "shadowcolorimg", "shadowcolor",
                MAX_SHADOW_COLOR_IMAGE_INDEX);
        if (mapped != null) {
            return mapped;
        }
        mapped = mapPrefixed(name, "colorimg", "colortex", MAX_COLOR_IMAGE_INDEX);
        return mapped != null ? mapped : name;
    }

    /** Whether {@code name} is an in-range storage-image spelling. */
    public static boolean isStorageImageSpelling(String name) {
        return name != null && !name.equals(canonical(name));
    }

    /**
     * The render target a hardware-sampler spelling samples: {@code shadowtex0}
     * for {@code shadowtex0HW}, {@code shadowtex1} for {@code shadowtex1HW},
     * {@code name} itself otherwise (including {@code null}). Only the two
     * defined spellings map - a lookalike name (another index, a colour target)
     * is a different name and keeps it. The comparison itself is not part of
     * the mapping: it follows the binding's GLSL declaration type
     * ({@code sampler*Shadow}), which the executor already reads per binding.
     */
    public static String hardwareSamplerTarget(String name) {
        if (name == null) {
            return null;
        }
        return switch (name) {
            case "shadowtex0HW" -> "shadowtex0";
            case "shadowtex1HW" -> "shadowtex1";
            default -> name;
        };
    }

    /** Whether {@code name} is one of the two hardware-sampler spellings. */
    public static boolean isHardwareSamplerSpelling(String name) {
        return name != null && !name.equals(hardwareSamplerTarget(name));
    }

    /**
     * Whether {@code name} spells the block atlas (diagnosis T0-5a/5b): packs
     * declare it {@code texture}, {@code gtexture} or {@code tex}; the
     * pre-parse rename produces {@code iris_texture_var}; the alias
     * deduplicator folds every spelling to {@code tex} in the final program,
     * but every consumer answers all of them so no pipeline stage's spelling
     * falls to the fallback. This is the one seat of the spelling set: the
     * frame environment's resolution, the lowering's set split and the
     * executor's material split all read it here (pack conversion audit
     * P0-4: the atlas binding is the one descriptor whose value is per draw,
     * so it alone moves to a window program's material set).
     */
    public static boolean isAtlasName(String name) {
        return "tex".equals(name) || "texture".equals(name)
                || "gtexture".equals(name) || "iris_texture_var".equals(name);
    }

    private static String mapPrefixed(String name, String prefix, String targetPrefix,
                                      int maxIndex) {
        if (!name.startsWith(prefix)) {
            return null;
        }
        String digits = name.substring(prefix.length());
        if (digits.isEmpty() || digits.length() > 2) {
            return null;
        }
        for (int i = 0; i < digits.length(); i++) {
            if (!Character.isDigit(digits.charAt(i))) {
                return null;
            }
        }
        int index = Integer.parseInt(digits);
        return index <= maxIndex ? targetPrefix + index : null;
    }
}
