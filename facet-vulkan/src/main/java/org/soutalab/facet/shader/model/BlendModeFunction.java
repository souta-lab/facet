/*
 * Derived from Iris / Angelica shader pack interpreter (LGPL-3.0).
 */
package org.soutalab.facet.shader.model;

import org.lwjgl.opengl.GL11;
import org.soutalab.facet.core.shader.BlendFactor;
import org.soutalab.facet.shader.ShaderLogger;

import java.util.Optional;

public enum BlendModeFunction {
    ZERO(GL11.GL_ZERO, BlendFactor.ZERO),
    ONE(GL11.GL_ONE, BlendFactor.ONE),
    SRC_COLOR(GL11.GL_SRC_COLOR, BlendFactor.SRC_COLOR),
    ONE_MINUS_SRC_COLOR(GL11.GL_ONE_MINUS_SRC_COLOR, BlendFactor.ONE_MINUS_SRC_COLOR),
    DST_COLOR(GL11.GL_DST_COLOR, BlendFactor.DST_COLOR),
    ONE_MINUS_DST_COLOR(GL11.GL_ONE_MINUS_DST_COLOR, BlendFactor.ONE_MINUS_DST_COLOR),
    SRC_ALPHA(GL11.GL_SRC_ALPHA, BlendFactor.SRC_ALPHA),
    ONE_MINUS_SRC_ALPHA(GL11.GL_ONE_MINUS_SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA),
    DST_ALPHA(GL11.GL_DST_ALPHA, BlendFactor.DST_ALPHA),
    ONE_MINUS_DST_ALPHA(GL11.GL_ONE_MINUS_DST_ALPHA, BlendFactor.ONE_MINUS_DST_ALPHA),
    SRC_ALPHA_SATURATE(GL11.GL_SRC_ALPHA_SATURATE, BlendFactor.SRC_ALPHA_SATURATE);

    private final int glId;
    private final BlendFactor blendFactor;

    BlendModeFunction(int glId, BlendFactor blendFactor) {
        this.glId = glId;
        this.blendFactor = blendFactor;
    }

    public static Optional<BlendModeFunction> fromString(String name) {
        return fromString(name, 0, name.length());
    }

    /**
     * The factor named by {@code name[start, end)}, matched where it
     * sits instead of being cut out first: the per-buffer blend
     * directive scanned its four factor runs in place, then copied
     * each one out with substring solely for this lookup. The exact
     * and canonical spellings compare against the bounds, the
     * normalisations build a string only when a character actually
     * changes (and an unchanged normalisation is the canonical check
     * already done, so it is skipped), and the name is substringed
     * only for the invalid-factor warning. Every spelling resolves
     * or refuses exactly as the whole-string form ruled.
     */
    public static Optional<BlendModeFunction> fromString(String name, int start, int end) {
        // The exact pack spellings are disjoint from the enum names, so
        // checking them first resolves the same factors without the
        // throw (and its stack trace) every camelCase and lower-case
        // spelling used to pay before reaching the switch.
        final BlendModeFunction exact = exactPackSpelling(name, start, end);
        if (exact != null) {
            return Optional.of(exact);
        }
        // Exact switch instead of valueOf in a try/catch: a mixed-case
        // or mistyped pack spelling is refused (or normalised below)
        // without throwing and catching an IllegalArgumentException.
        final BlendModeFunction canonical = canonicalName(name, start, end);
        if (canonical != null) {
            return Optional.of(canonical);
        }
        // Not an enum name. Some packs spell blend factors in the camelCase form used by the
        // GLSL / OptiFine documentation (srcAlpha, oneMinusSrcAlpha, ...); accept those too by
        // normalizing to the enum spelling before giving up. The underscore spelling folds
        // case the same way (src_alpha already resolved): camel-normalizing it inserted a
        // second underscore before a capital after one, so Src_Alpha became SRC__ALPHA and
        // the whole blend directive dropped, while SRC_ALPHA, src_alpha and srcAlpha all
        // named the same factor.
        // Try the camel normalisation first and build the plain
        // upper-case one only when it does not resolve: the array
        // form built both strings (two builders, two fresh strings
        // and the array) up front, so a spelling the first
        // normalisation already resolved still paid for the second.
        // Order and ruling are unchanged.
        final String camelSpelling = toEnumSpelling(name, start, end);
        if (camelSpelling != null) {
            final BlendModeFunction camel = canonicalName(camelSpelling);
            if (camel != null) {
                return Optional.of(camel);
            }
        }
        final String upperSpelling = asciiUpper(name, start, end);
        if (upperSpelling != null) {
            final BlendModeFunction upper = canonicalName(upperSpelling);
            if (upper != null) {
                return Optional.of(upper);
            }
        }

        ShaderLogger.LOGGER.warn("Invalid blend mode! " + name.substring(start, end));
        return Optional.empty();
    }

    private static boolean boundsEqual(String name, int start, int end, String expected) {
        return end - start == expected.length()
                && name.regionMatches(start, expected, 0, expected.length());
    }

    /** The canonical enum names, resolved by exact switch: see {@link #fromString}. */
    private static BlendModeFunction canonicalName(String name) {
        return switch (name) {
            case "ZERO" -> ZERO;
            case "ONE" -> ONE;
            case "SRC_COLOR" -> SRC_COLOR;
            case "ONE_MINUS_SRC_COLOR" -> ONE_MINUS_SRC_COLOR;
            case "DST_COLOR" -> DST_COLOR;
            case "ONE_MINUS_DST_COLOR" -> ONE_MINUS_DST_COLOR;
            case "SRC_ALPHA" -> SRC_ALPHA;
            case "ONE_MINUS_SRC_ALPHA" -> ONE_MINUS_SRC_ALPHA;
            case "DST_ALPHA" -> DST_ALPHA;
            case "ONE_MINUS_DST_ALPHA" -> ONE_MINUS_DST_ALPHA;
            case "SRC_ALPHA_SATURATE" -> SRC_ALPHA_SATURATE;
            default -> null;
        };
    }

    /** The canonical enum names at {@code name[start, end)}: see {@link #fromString}. */
    private static BlendModeFunction canonicalName(String name, int start, int end) {
        if (boundsEqual(name, start, end, "ZERO")) return ZERO;
        if (boundsEqual(name, start, end, "ONE")) return ONE;
        if (boundsEqual(name, start, end, "SRC_COLOR")) return SRC_COLOR;
        if (boundsEqual(name, start, end, "ONE_MINUS_SRC_COLOR")) return ONE_MINUS_SRC_COLOR;
        if (boundsEqual(name, start, end, "DST_COLOR")) return DST_COLOR;
        if (boundsEqual(name, start, end, "ONE_MINUS_DST_COLOR")) return ONE_MINUS_DST_COLOR;
        if (boundsEqual(name, start, end, "SRC_ALPHA")) return SRC_ALPHA;
        if (boundsEqual(name, start, end, "ONE_MINUS_SRC_ALPHA")) return ONE_MINUS_SRC_ALPHA;
        if (boundsEqual(name, start, end, "DST_ALPHA")) return DST_ALPHA;
        if (boundsEqual(name, start, end, "ONE_MINUS_DST_ALPHA")) return ONE_MINUS_DST_ALPHA;
        if (boundsEqual(name, start, end, "SRC_ALPHA_SATURATE")) return SRC_ALPHA_SATURATE;
        return null;
    }

    /**
     * The exact camelCase and lower-case underscore spellings packs write,
     * resolved directly: each one used to build both normalised strings
     * (two builders, two fresh strings and a spelling array) and run a
     * second lookup before landing on the same factor. Any other
     * spelling still takes the general normalising path below unchanged.
     */
    private static BlendModeFunction exactPackSpelling(String name, int start, int end) {
        if (boundsEqual(name, start, end, "zero")) return ZERO;
        if (boundsEqual(name, start, end, "one")) return ONE;
        if (boundsEqual(name, start, end, "srcColor")
                || boundsEqual(name, start, end, "src_color")) return SRC_COLOR;
        if (boundsEqual(name, start, end, "oneMinusSrcColor")
                || boundsEqual(name, start, end, "one_minus_src_color")) return ONE_MINUS_SRC_COLOR;
        if (boundsEqual(name, start, end, "dstColor")
                || boundsEqual(name, start, end, "dst_color")) return DST_COLOR;
        if (boundsEqual(name, start, end, "oneMinusDstColor")
                || boundsEqual(name, start, end, "one_minus_dst_color")) return ONE_MINUS_DST_COLOR;
        if (boundsEqual(name, start, end, "srcAlpha")
                || boundsEqual(name, start, end, "src_alpha")) return SRC_ALPHA;
        if (boundsEqual(name, start, end, "oneMinusSrcAlpha")
                || boundsEqual(name, start, end, "one_minus_src_alpha")) return ONE_MINUS_SRC_ALPHA;
        if (boundsEqual(name, start, end, "dstAlpha")
                || boundsEqual(name, start, end, "dst_alpha")) return DST_ALPHA;
        if (boundsEqual(name, start, end, "oneMinusDstAlpha")
                || boundsEqual(name, start, end, "one_minus_dst_alpha")) return ONE_MINUS_DST_ALPHA;
        if (boundsEqual(name, start, end, "srcAlphaSaturate")
                || boundsEqual(name, start, end, "src_alpha_saturate")) return SRC_ALPHA_SATURATE;
        return null;
    }

    /**
     * The enum spelling of {@code name[start, end)}, or null when it
     * already is its own enum spelling (the canonical bounds check
     * above already ruled on that form).
     */
    private static String toEnumSpelling(String name, int start, int end) {
        // Blend factor names are ASCII, so the camel boundary and the
        // upper-casing are ASCII-only too: String.toUpperCase also folds
        // Unicode case, so a long-s camelCase spelling of SRC_ALPHA
        // landed as the canonical factor instead of refusing as unknown
        // like any mistyped blend factor.
        // Scan first: a spelling with no ASCII lower-case and no
        // capital past the first character is already its own enum
        // spelling, so build nothing. Only a spelling that actually
        // changes pays for the builder, seeded with the prefix
        // already scanned.
        int firstChange = -1;
        for (int i = start; i < end; i++) {
            final char c = name.charAt(i);
            if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' && i > start) {
                firstChange = i;
                break;
            }
        }
        if (firstChange < 0) {
            return null;
        }
        final StringBuilder builder = new StringBuilder(end - start + 4);
        builder.append(name, start, firstChange);

        for (int i = firstChange; i < end; i++) {
            final char c = name.charAt(i);

            if (c >= 'A' && c <= 'Z' && i > start) {
                builder.append('_');
            }

            builder.append(c >= 'a' && c <= 'z' ? (char) (c - ('a' - 'A')) : c);
        }

        return builder.toString();
    }

    /**
     * ASCII-only upper-casing of {@code name[start, end)}, for the
     * underscore spelling: see {@link #toEnumSpelling}. Null when
     * there is no ASCII lower-case to fold (the canonical bounds
     * check already ruled on that form).
     */
    private static String asciiUpper(String name, int start, int end) {
        // Same scan-first ruling: no ASCII lower-case, no copy.
        int firstLower = -1;
        for (int i = start; i < end; i++) {
            final char c = name.charAt(i);
            if (c >= 'a' && c <= 'z') {
                firstLower = i;
                break;
            }
        }
        if (firstLower < 0) {
            return null;
        }
        final StringBuilder builder = new StringBuilder(end - start);
        builder.append(name, start, firstLower);

        for (int i = firstLower; i < end; i++) {
            final char c = name.charAt(i);
            builder.append(c >= 'a' && c <= 'z' ? (char) (c - ('a' - 'A')) : c);
        }

        return builder.toString();
    }

    public int getGlId() {
        return glId;
    }

    public BlendFactor toBlendFactor() {
        return blendFactor;
    }

    public static BlendFactor toBlendFactor(int glId) {
        // Switch on the GL constants instead of scanning values():
        // values() clones the eleven-element enum array on every call,
        // and GlBlendState.toAttachmentBlendSpec() calls this four
        // times per blend state it converts. The constants are the
        // same glIds the enum entries carry, and an unknown id still
        // falls back to ONE.
        return switch (glId) {
            case GL11.GL_ZERO -> BlendFactor.ZERO;
            case GL11.GL_ONE -> BlendFactor.ONE;
            case GL11.GL_SRC_COLOR -> BlendFactor.SRC_COLOR;
            case GL11.GL_ONE_MINUS_SRC_COLOR -> BlendFactor.ONE_MINUS_SRC_COLOR;
            case GL11.GL_DST_COLOR -> BlendFactor.DST_COLOR;
            case GL11.GL_ONE_MINUS_DST_COLOR -> BlendFactor.ONE_MINUS_DST_COLOR;
            case GL11.GL_SRC_ALPHA -> BlendFactor.SRC_ALPHA;
            case GL11.GL_ONE_MINUS_SRC_ALPHA -> BlendFactor.ONE_MINUS_SRC_ALPHA;
            case GL11.GL_DST_ALPHA -> BlendFactor.DST_ALPHA;
            case GL11.GL_ONE_MINUS_DST_ALPHA -> BlendFactor.ONE_MINUS_DST_ALPHA;
            case GL11.GL_SRC_ALPHA_SATURATE -> BlendFactor.SRC_ALPHA_SATURATE;
            default -> BlendFactor.ONE;
        };
    }
}
