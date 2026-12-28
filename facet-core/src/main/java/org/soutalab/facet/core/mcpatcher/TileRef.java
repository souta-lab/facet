package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * One expanded {@code tiles=} slot of a CTM rule, resolved to a
 * pack-relative texture path.
 *
 * <p>The grammar core ({@link TileRange}) expands {@code tiles=} into
 * plain integers, which loses named tiles. The consumer seat needs the
 * names: in this grammar each tile is a separate image, and the order of
 * the {@code tiles=} list after expansion <em>is</em> the tile index.
 * Expansion rules (per the grammar's public documentation):</p>
 *
 * <ul>
 *   <li>{@code name} → {@code <properties dir>/name.png}</li>
 *   <li>{@code name.png} → {@code <properties dir>/name.png}</li>
 *   <li>{@code 8-11} → {@code 8.png, 9.png, 10.png, 11.png} in the
 *       properties directory</li>
 *   <li>a token containing {@code /} is a path relative to the
 *       namespace's {@code assets/<namespace>/} root; the
 *       Windows-authored backslash spelling of the same path
 *       resolves identically</li>
 *   <li>{@code ./} is relative to the properties directory,
 *       {@code ~/} to the {@code optifine}/{@code mcpatcher} root
 *       under the namespace, and a leading {@code /} to the
 *       namespace root, like every other McPatcher texture
 *       reference ({@link SkyLayer#resolveSource})</li>
 *   <li>{@code <skip>} / {@code <null>} keep their slot but select nothing
 *       (the resolver falls through to the next matching rule), matching
 *       {@link TileRange}'s treatment of the same tokens</li>
 *   <li>a numeric range spanning more than 65536 (the {@link TileRange}
 *       cap) collapses to one skip slot instead of expanding without
 *       bound during pack scan</li>
 *   <li>{@code <default>} keeps its slot and selects the face's original
 *       texture</li>
 * </ul>
 */
public record TileRef(Kind kind, String path) {

    public enum Kind { SPRITE, SKIP, DEFAULT }

    public TileRef {
        // Kind and path are one fact, not two: a SPRITE slot is only its
        // path (every consumer dereferences path() once kind is SPRITE,
        // e.g. CtmAtlas stitching and composeModSources), while SKIP and
        // DEFAULT select nothing / the original texture and carry no
        // path at all. A desynced pair froze into rule tables as a
        // SPRITE that NPEs at stitch time, or a SKIP/DEFAULT whose dead
        // path still keyed dedupe maps differently from SKIP_REF /
        // DEFAULT_REF. Refuse it where it is built.
        if (kind == null) {
            throw new IllegalArgumentException("TileRef kind must not be null");
        }
        if (kind == Kind.SPRITE) {
            if (path == null || path.isBlank()) {
                throw new IllegalArgumentException(
                        "TileRef SPRITE must carry a non-blank path, got: " + path);
            }
        } else if (path != null) {
            throw new IllegalArgumentException(
                    "TileRef " + kind + " must not carry a path, got: " + path);
        }
    }

    /**
     * Total expanded-slot budget per rule at this expansion site (issue
     * #2773 ruling), mirroring {@link TileRange#MAX_EXPANDED_SLOTS}: the
     * scanner pays one sprite path string per slot here, so the sum
     * across tokens is bounded before any of it is allocated.
     */
    public static final long MAX_EXPANDED_SLOTS = TileRange.MAX_EXPANDED_SLOTS;

    public static final TileRef SKIP_REF = new TileRef(Kind.SKIP, null);
    public static final TileRef DEFAULT_REF = new TileRef(Kind.DEFAULT, null);

    public static TileRef sprite(String path) {
        return new TileRef(Kind.SPRITE, path);
    }

    /**
     * Expands the raw {@code tiles=} tokens into slot-ordered refs.
     *
     * @param tokens       whitespace-split tokens of the {@code tiles=} value
     * @param propertiesDir pack-relative directory holding the .properties
     *                      file (for example
     *                      {@code assets/minecraft/optifine/ctm/glass})
     * @param assetsRoot   pack-relative namespace root the full-path form
     *                     is relative to (for example
     *                     {@code assets/minecraft})
     */
    public static List<TileRef> expand(List<String> tokens, String propertiesDir, String assetsRoot) {
        // A null directory did not refuse: it froze into every slot as
        // the literal path segment "null/..." (string concatenation),
        // a tile no pack file has, so the rule silently never matched.
        // Name it where the table is built; blank directories keep
        // their existing meaning.
        Objects.requireNonNull(propertiesDir, "propertiesDir");
        Objects.requireNonNull(assetsRoot, "assetsRoot");
        Objects.requireNonNull(tokens, "tokens");
        // Parse each token once, counting the budget total as we go:
        // the old form ran expandedSlotCount first (trim bounds and a
        // numericRange parse per token) and then re-trimmed, re-checked
        // the special tokens and re-parsed every range to emit it,
        // while the output list grew by doubling toward as many as
        // MAX_EXPANDED_SLOTS slots. The classification below is the
        // same one both passes applied - empty tokens contribute no
        // slot, a numeric range inside the per-token cap contributes
        // its span plus one, every other token (special, named, or a
        // range over the cap) contributes one - and the budget refusal
        // keeps budgetRefusal's exact wording, thrown before any slot
        // is built. expandedSlotCount/budgetRefusal are unchanged for
        // their other callers.
        int count = tokens.size();
        // Per-token parse: kind 0 empty, 1 skip, 2 default, 3 range,
        // 4 named. One packed pair per token holds the named form's
        // trim bounds or the range form's ends - a token is only ever
        // one of the two, so the pair is never read as both. The old
        // form kept five parallel arrays (kinds plus bounds and ends
        // side by side) and copied the finished list once more.
        byte[] kinds = new byte[count];
        int[] packed = new int[count * 2];
        long total = 0;
        for (int i = 0; i < count; i++) {
            String raw = tokens.get(i);
            Objects.requireNonNull(raw, "tokens element");
            // Trim bounds on the raw token, backslash read as a
            // separator where it sits (see resolveName): a
            // Windows-authored pack writes the path form with
            // backslashes, and both spellings are one path.
            int lo = trimLo(raw, 0, raw.length());
            int hi = trimHi(raw, lo, raw.length());
            if (lo == hi) {
                continue;
            }
            // The special tokens are recognised in any ASCII case, like
            // the .PNG extension in resolveName: tiles=<SKIP> is the
            // same slot marker a Windows-authored pack writes, not a
            // tile named <SKIP>.png. ASCII-only: equalsIgnoreCase also
            // folds Unicode case, so a long-s or dotless-i spelling of
            // skip became a SKIP slot instead of the named tile it is.
            // Length dispatch first: the six special spellings have
            // four distinct lengths, so most tokens rule every one
            // out with the length alone instead of up to six folded
            // compares. The compare itself is unchanged, ASCII-only
            // as ruled above.
            int special = 0;
            int length = hi - lo;
            if (length == 6) {
                if (asciiEqualsIgnoreCase("<skip>", raw, lo, hi)
                        || asciiEqualsIgnoreCase("<null>", raw, lo, hi)) {
                    special = 1;
                }
            } else if (length == 4) {
                if (asciiEqualsIgnoreCase("skip", raw, lo, hi)
                        || asciiEqualsIgnoreCase("null", raw, lo, hi)) {
                    special = 1;
                }
            } else if (length == 9) {
                if (asciiEqualsIgnoreCase("<default>", raw, lo, hi)) {
                    special = 2;
                }
            } else if (length == 7) {
                if (asciiEqualsIgnoreCase("default", raw, lo, hi)) {
                    special = 2;
                }
            }
            if (special != 0) {
                kinds[i] = (byte) special;
                total += 1;
                continue;
            }
            if (numericRange(raw, lo, hi, packed, 2 * i)) {
                long span = Math.abs((long) packed[2 * i + 1] - (long) packed[2 * i]);
                if (span > 65_536L) {
                    kinds[i] = 1;
                } else {
                    kinds[i] = 3;
                    total += span;
                }
                total += 1;
                continue;
            }
            kinds[i] = 4;
            packed[2 * i] = lo;
            packed[2 * i + 1] = hi;
            total += 1;
        }
        if (total > MAX_EXPANDED_SLOTS) {
            throw new IllegalArgumentException("tiles= expands to " + total
                    + " slots, exceeding the per-rule budget of "
                    + MAX_EXPANDED_SLOTS + " slots");
        }
        List<TileRef> out = new ArrayList<>((int) total);
        for (int i = 0; i < count; i++) {
            switch (kinds[i]) {
                case 1 -> out.add(SKIP_REF);
                case 2 -> out.add(DEFAULT_REF);
                case 3 -> {
                    int start = packed[2 * i];
                    int end = packed[2 * i + 1];
                    int step = end >= start ? 1 : -1;
                    for (int n = start; ; n += step) {
                        out.add(sprite(propertiesDir + "/" + n + ".png"));
                        if (n == end) {
                            break;
                        }
                    }
                }
                case 4 -> {
                    String resolved = resolveName(tokens.get(i),
                            packed[2 * i], packed[2 * i + 1],
                            propertiesDir, assetsRoot);
                    // A resolved path with a .. segment escapes the
                    // directory the tile was declared against (or names
                    // a file the pack did not declare); refuse it like
                    // the sky/CIT seats do in SkyLayer.resolveSource,
                    // degrading to a never-matching slot like <skip>.
                    out.add(hasTraversalSegment(resolved) ? SKIP_REF : sprite(resolved));
                }
                default -> {
                    // Empty token: no slot.
                }
            }
        }
        // The list is built here at its exact size and never escapes
        // before this return, so the unmodifiable view is the frozen
        // table copyOf made, without the second array copy.
        return Collections.unmodifiableList(out);
    }

    /**
     * How many slots {@code tokens} would expand to, counted without
     * expanding: empty tokens contribute none, a numeric range inside
     * the per-token cap contributes its span plus one, every other
     * token contributes one.
     */
    public static long expandedSlotCount(List<String> tokens) {
        // A null token table or element died unnamed in the trim
        // below; name both where the count is taken (expand and
        // budgetRefusal both pass through here).
        Objects.requireNonNull(tokens, "tokens");
        long total = 0;
        int[] scratch = new int[2];
        for (String raw : tokens) {
            Objects.requireNonNull(raw, "tokens element");
            // Trim bounds, not a trimmed copy: the count runs on every
            // expand (via budgetRefusal) as well as on its own, and
            // only the bounds are ever read.
            int lo = trimLo(raw, 0, raw.length());
            int hi = trimHi(raw, lo, raw.length());
            if (lo == hi) {
                continue;
            }
            if (numericRange(raw, lo, hi, scratch, 0)
                    && Math.abs((long) scratch[1] - (long) scratch[0]) <= 65_536L) {
                total += Math.abs((long) scratch[1] - (long) scratch[0]) + 1;
            } else {
                total += 1;
            }
        }
        return total;
    }

    /**
     * The named budget refusal for {@code key}'s tokens, or {@code null}
     * when the expansion fits {@link #MAX_EXPANDED_SLOTS}.
     */
    public static String budgetRefusal(String key, List<String> tokens) {
        Objects.requireNonNull(key, "key");
        long count = expandedSlotCount(tokens);
        if (count <= MAX_EXPANDED_SLOTS) {
            return null;
        }
        return key + "= expands to " + count + " slots, exceeding the per-rule budget of "
                + MAX_EXPANDED_SLOTS + " slots";
    }

    private static String resolveName(String token, int lo, int hi,
            String propertiesDir, String assetsRoot) {
        // The prefixed spellings every other McPatcher texture
        // reference honours (SkyLayer.resolveSource, CitArmorTextures):
        // ./ beside the .properties file, ~/ under the
        // optifine/mcpatcher root, a leading / under the namespace
        // root. Only the plain slash form was handled here, so
        // tiles=./glass.png resolved to assets/<namespace>/./glass.png,
        // ~/ctm/glass.png kept a literal ~ segment and
        // /textures/blocks/glass.png doubled the slash - all paths no
        // pack file has, so the slot never matched. A backslash is a
        // separator wherever a slash is, exactly as the folded copy
        // ruled. The rest of the token keeps its spelling verbatim,
        // as the path form always has, and a .. segment in the
        // result still skips the slot.
        if (hi - lo >= 2 && token.charAt(lo) == '.' && isSeparator(token.charAt(lo + 1))) {
            int start = lo;
            while (hi - start >= 2 && token.charAt(start) == '.'
                    && isSeparator(token.charAt(start + 1))) {
                start += 2;
            }
            return joinFolded(propertiesDir, token, start, hi);
        }
        if (hi - lo >= 2 && token.charAt(lo) == '~' && isSeparator(token.charAt(lo + 1))) {
            StringBuilder out = new StringBuilder();
            appendOptifineRoot(out, propertiesDir, assetsRoot);
            out.append('/');
            appendFolded(out, token, lo + 2, hi);
            return out.toString();
        }
        if (isSeparator(token.charAt(lo))) {
            int start = lo;
            while (start < hi && isSeparator(token.charAt(start))) {
                start += 1;
            }
            return joinFolded(assetsRoot, token, start, hi);
        }
        for (int i = lo; i < hi; i++) {
            if (isSeparator(token.charAt(i))) {
                return joinFolded(assetsRoot, token, lo, hi);
            }
        }
        // The extension check is case-insensitive: a pack file named
        // glass.PNG referenced as tiles=glass.PNG keeps its spelling
        // instead of resolving to the dead glass.PNG.png (the path form
        // above already keeps it verbatim).
        boolean hasPngExtension = hi - lo >= 4
                && token.regionMatches(true, hi - 4, ".png", 0, 4);
        StringBuilder out = new StringBuilder(propertiesDir.length() + (hi - lo) + 5);
        out.append(propertiesDir).append('/');
        out.append(token, lo, hi);
        if (!hasPngExtension) {
            out.append(".png");
        }
        return out.toString();
    }

    /** {@code dir + "/" + token[start, hi)} with backslashes folded. */
    private static String joinFolded(String dir, String token, int start, int hi) {
        StringBuilder out = new StringBuilder(dir.length() + (hi - start) + 1);
        out.append(dir).append('/');
        appendFolded(out, token, start, hi);
        return out.toString();
    }

    /** Append {@code token[start, hi)}, folding backslash onto '/'. */
    private static void appendFolded(StringBuilder out, String token, int start, int hi) {
        for (int i = start; i < hi; i++) {
            char c = token.charAt(i);
            out.append(c == '\\' ? '/' : c);
        }
    }

    private static boolean isSeparator(char c) {
        return c == '/' || c == '\\';
    }

    /**
     * Append the {@code optifine}/{@code mcpatcher} root a {@code ~/}
     * tile is relative to: the segment of {@code propertiesDir}
     * directly under {@code assetsRoot}, keeping the pack's spelling,
     * when it names that root. Otherwise the namespace root itself,
     * so the tile at least names a pack path instead of a literal
     * {@code ~} segment. Bounds on {@code propertiesDir}: the old
     * form copied the prefix, the rest and the segment out with
     * substring only to concatenate prefix and segment back.
     */
    private static void appendOptifineRoot(StringBuilder out,
            String propertiesDir, String assetsRoot) {
        int segStart = assetsRoot.length() + 1;
        if (propertiesDir.length() >= segStart
                && propertiesDir.startsWith(assetsRoot)
                && propertiesDir.charAt(assetsRoot.length()) == '/') {
            int slash = propertiesDir.indexOf('/', segStart);
            int segEnd = slash >= 0 ? slash : propertiesDir.length();
            if (asciiEqualsIgnoreCase("optifine", propertiesDir, segStart, segEnd)
                    || asciiEqualsIgnoreCase("mcpatcher", propertiesDir, segStart, segEnd)) {
                out.append(propertiesDir, 0, segEnd);
                return;
            }
        }
        out.append(assetsRoot);
    }

    /**
     * True when any {@code /}- or {@code \}-separated segment of
     * {@code path} is {@code ..}. Scanned in place: the old
     * {@code replace('\\', '/').split("/")} allocated a folded copy,
     * a segment array and one string per segment on every declared
     * path checked at pack load, to answer a two-character segment
     * question. A segment is exactly the run between separators (or
     * the ends), so {@code ...}, {@code ..a} and {@code a..} stay
     * ordinary names and empty segments from doubled or trailing
     * separators match nothing, exactly as the split ruled.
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

    /**
     * {@code a} or {@code a-b} with both sides numeric, within
     * {@code [lo, hi)}, ends written to {@code out[at, at + 2)};
     * false otherwise. Scanned in place: the old form
     * copied each range end with {@code substring}, copied it again in
     * {@code asciiTrim}, walked the copy checking digits, and walked
     * it a second time in {@code Integer.parseInt} - per token on
     * every count and expand. The dash is the first {@code -} after
     * the first character, each end is ASCII-trimmed by bounds, and
     * the index ruling mirrors {@link TileRange#parseTileIndex}
     * exactly: plain ASCII digits with an optional leading {@code -},
     * plus-signed and signed-zero refused, overflow refused,
     * {@code -2147483648} lands. TileRange keeps its String forms;
     * this seat touches TileRef only, so the two merge in any order.
     */
    private static boolean numericRange(String t, int lo, int hi,
            int[] out, int at) {
        int dash = -1;
        for (int i = lo + 1; i < hi; i++) {
            if (t.charAt(i) == '-') {
                dash = i;
                break;
            }
        }
        // Refusal is a packed return, not a thrown-and-caught
        // NumberFormatException and a fresh int[2] per token: most
        // named tiles are not numeric, so the old form paid an
        // exception (with its stack capture) for nearly every named
        // token on every count and expand. The ends land in the
        // caller's pair only when both sides parse.
        if (dash > lo) {
            long first = parseTileIndex(t, trimLo(t, lo, dash), trimHi(t, lo, dash));
            if (first == REFUSED) {
                return false;
            }
            long second = parseTileIndex(t, trimLo(t, dash + 1, hi), trimHi(t, dash + 1, hi));
            if (second == REFUSED) {
                return false;
            }
            out[at] = (int) first;
            out[at + 1] = (int) second;
            return true;
        }
        long single = parseTileIndex(t, lo, hi);
        if (single == REFUSED) {
            return false;
        }
        out[at] = (int) single;
        out[at + 1] = (int) single;
        return true;
    }

    /** Packed refusal: outside every int value {@link #parseTileIndex} returns. */
    private static final long REFUSED = 1L << 32;

    /**
     * Bounds form of {@link TileRange#parseTileIndex}; the index as a
     * long, or {@link #REFUSED} where the throwing form refused.
     */
    private static long parseTileIndex(String t, int lo, int hi) {
        int i = lo;
        boolean negative = i < hi && t.charAt(i) == '-';
        if (negative) {
            i++;
        }
        if (i >= hi) {
            return REFUSED;
        }
        long magnitude = 0;
        boolean nonZero = false;
        for (; i < hi; i++) {
            char c = t.charAt(i);
            if (c < '0' || c > '9') {
                return REFUSED;
            }
            nonZero |= c != '0';
            // Capped every step, so the multiply cannot overflow the
            // long however many digits follow; long leading zeros
            // still land, exactly as parseInt ruled.
            magnitude = magnitude * 10 + (c - '0');
            if (magnitude > 2_147_483_648L) {
                return REFUSED;
            }
        }
        if (negative && !nonZero) {
            return REFUSED;
        }
        if (!negative && magnitude > Integer.MAX_VALUE) {
            return REFUSED;
        }
        return negative ? -magnitude : magnitude;
    }

    /** First index in {@code [lo, hi)} not ASCII whitespace. */
    private static int trimLo(String t, int lo, int hi) {
        while (lo < hi && isAsciiWhitespace(t.charAt(lo))) {
            lo++;
        }
        return lo;
    }

    /** One past the last index in {@code [lo, hi)} not ASCII whitespace. */
    private static int trimHi(String t, int lo, int hi) {
        while (hi > lo && isAsciiWhitespace(t.charAt(hi - 1))) {
            hi--;
        }
        return hi;
    }

    /** The pad set {@link TileRange#asciiTrim} applies. */
    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0B || c == '\f';
    }

    /**
     * ASCII case-insensitive comparison only: {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s, dotless-i or Kelvin-sign
     * spelling of {@code skip} canonicalised to the SKIP slot marker
     * instead of resolving as the named tile it is, the same literal-name
     * rule {@link TileRange#asciiTrim} applies to pads.
     */
    private static boolean asciiEqualsIgnoreCase(String expected, String value,
            int lo, int hi) {
        if (expected.length() != hi - lo) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            char a = expected.charAt(i);
            char b = value.charAt(lo + i);
            if (a >= 'A' && a <= 'Z') {
                a += 'a' - 'A';
            }
            if (b >= 'A' && b <= 'Z') {
                b += 'a' - 'A';
            }
            if (a != b) {
                return false;
            }
        }
        return true;
    }
}
