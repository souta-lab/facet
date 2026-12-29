package org.soutalab.facet.core.mcpatcher;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One parsed CIT rule ({@code mcpatcher/cit/**.properties}).
 *
 * <p>Grammar seat only, like {@link CtmRule}: type, target items, damage /
 * stack-size ranges, enchantment ids and levels, the free-form
 * {@code nbt.*} conditions (kept as raw key/value pairs — matching them
 * against a live stack is the consumer's job), texture/model targets and
 * weight. Nothing here touches a live {@code ItemStack}.</p>
 */
public record CitRule(
        Type type,
        List<String> items,
        String texture,
        Map<String, String> layerTextures,
        String model,
        int damageMin,
        int damageMax,
        boolean damagePercent,
        Integer damageMask,
        int stackMin,
        int stackMax,
        List<IntRange> damageRanges,
        List<IntRange> stackRanges,
        List<Integer> enchantmentIds,
        List<Integer> enchantmentLevels,
        List<IntRange> enchantmentIdRanges,
        List<IntRange> enchantmentLevelRanges,
        Map<String, String> nbt,
        int weight,
        String sourceName,
        Map<String, Integer> enchantmentNameLevels) {

    /**
     * File frozen snapshots of every table, so a producer keeping a
     * list or map it passed in - or a holder writing through an
     * accessor - cannot move an installed rule's items, ranges,
     * enchantment conditions, layer sheets or nbt conditions after
     * the fact. The parse path already builds frozen tables; this
     * makes the canonical constructor keep the same contract for
     * every producer. Contents and order are unchanged (maps keep
     * the source iteration order, as {@link #orderedCopy} does for
     * the parse path), and a {@code null} table stays {@code null}.
     */
    public CitRule {
        items = items == null ? null : List.copyOf(items);
        layerTextures = layerTextures == null ? null : orderedCopy(layerTextures);
        damageRanges = damageRanges == null ? null : List.copyOf(damageRanges);
        stackRanges = stackRanges == null ? null : List.copyOf(stackRanges);
        enchantmentIds = enchantmentIds == null ? null : List.copyOf(enchantmentIds);
        enchantmentLevels =
                enchantmentLevels == null ? null : List.copyOf(enchantmentLevels);
        enchantmentIdRanges =
                enchantmentIdRanges == null ? null : List.copyOf(enchantmentIdRanges);
        enchantmentLevelRanges =
                enchantmentLevelRanges == null ? null : List.copyOf(enchantmentLevelRanges);
        nbt = nbt == null ? null : orderedCopy(nbt);
        enchantmentNameLevels =
                enchantmentNameLevels == null ? null : orderedCopy(enchantmentNameLevels);
    }

    /** A rule with no modded-name enchantment conditions. */
    public CitRule(Type type, List<String> items, String texture,
            Map<String, String> layerTextures, String model, int damageMin, int damageMax,
            boolean damagePercent, Integer damageMask, int stackMin, int stackMax,
            List<IntRange> damageRanges, List<IntRange> stackRanges,
            List<Integer> enchantmentIds, List<Integer> enchantmentLevels,
            List<IntRange> enchantmentIdRanges, List<IntRange> enchantmentLevelRanges,
            Map<String, String> nbt, int weight, String sourceName) {
        this(type, items, texture, layerTextures, model, damageMin, damageMax,
                damagePercent, damageMask, stackMin, stackMax, damageRanges, stackRanges,
                enchantmentIds, enchantmentLevels, enchantmentIdRanges,
                enchantmentLevelRanges, nbt, weight, sourceName, Map.of());
    }

    /** This rule with its items rewritten (legacy numeric ids resolved at scan time). */
    public CitRule withItems(List<String> replacement) {
        return new CitRule(type, List.copyOf(replacement), texture, layerTextures, model,
                damageMin, damageMax, damagePercent, damageMask, stackMin, stackMax,
                damageRanges, stackRanges, enchantmentIds, enchantmentLevels,
                enchantmentIdRanges, enchantmentLevelRanges, nbt, weight, sourceName,
                enchantmentNameLevels);
    }

    /** A closed id/level interval too wide to expand into {@link #enchantmentIds}. */
    public record IntRange(int min, int max) {
        public boolean contains(int value) {
            return value >= min && value <= max;
        }
    }

    public enum Type {
        ITEM, ARMOR, ENCHANTMENT, ELYTRA, UNKNOWN;

        static Type parse(String s) {
            if (s == null) {
                return ITEM;
            }
            // Bounds once, then dispatch on the trimmed length: the
            // four spellings have distinct lengths, so only the one
            // candidate of that length is compared, in place.
            int start = 0;
            int end = s.length();
            while (start < end && isAsciiWhitespace(s.charAt(start))) {
                start++;
            }
            while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
                end--;
            }
            return switch (end - start) {
                case 4 -> regionMatchesAsciiIgnoreCase(s, start, "item") ? ITEM : UNKNOWN;
                case 5 -> regionMatchesAsciiIgnoreCase(s, start, "armor") ? ARMOR : UNKNOWN;
                case 11 -> regionMatchesAsciiIgnoreCase(s, start, "enchantment")
                        ? ENCHANTMENT : UNKNOWN;
                case 6 -> regionMatchesAsciiIgnoreCase(s, start, "elytra") ? ELYTRA : UNKNOWN;
                default -> UNKNOWN;
            };
        }
    }

    public static CitRule parse(McPatcherProperties props, String sourceName) {
        Map<String, String> nbt = new LinkedHashMap<>();
        Map<String, String> layerTextures = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (hasPrefix(e.getKey(), "nbt.") && !e.getValue().isEmpty()) {
                nbt.put(e.getKey().substring("nbt.".length()), e.getValue().get(e.getValue().size() - 1));
            }
            if (hasPrefix(e.getKey(), "texture.") && !e.getValue().isEmpty()
                    && layerKey(e.getKey(), "texture.".length()) != null) {
                String value = asciiTrim(e.getValue().get(e.getValue().size() - 1));
                if (!isAsciiBlank(value)) {
                    layerTextures.put(
                            asciiLower(e.getKey().substring("texture.".length())), value);
                }
            }
        }
        String damageText = value(props, "damage");
        // Trim once (#1822): the percent check trimmed a copy, then
        // stripPercent trimmed that copy's source again, cut the '%'
        // out and trimmed the cut a third time, for every percent
        // damage= on every CIT rule parse. The one trimmed text
        // answers the suffix and feeds the body cut directly.
        String trimmedDamage = damageText == null ? null : asciiTrim(damageText);
        boolean damagePercent = trimmedDamage != null && trimmedDamage.endsWith("%");
        // damage=/stackSize= are lists in the era grammar (OptiFine template:
        // "List of damage values" / "List of stack sizes"), each token a value,
        // a closed range or an open a- form. Store the union as intervals;
        // damageMin/damageMax keep the hull for existing readers.
        List<IntRange> damageRanges = rangesOf(
                damagePercent ? stripPercentTrimmed(trimmedDamage) : damageText, 0);
        List<IntRange> stackRanges = rangesOf(value(props, "stackSize"), 0);
        int[] damage = hull(damageRanges);
        int[] stack = hull(stackRanges);
        // Tokenize each enchantment list once (#1822): parse split
        // enchantmentLevels= three times (levels, level ranges and the
        // modded-name thresholds) and the enchantments=/enchantmentIDs=
        // list twice (ids and name thresholds), and every split also
        // re-scanned the property map to find its value. The lists are
        // pure reads of the same properties, so one tokenization feeds
        // every consumer identically, alias choice included.
        List<String> levelTokens = tokens(props, "enchantmentLevels");
        List<String> idTokens = tokens(props, "enchantmentIDs");
        List<String> enchantmentTokens = contains(props, "enchantments")
                ? tokens(props, "enchantments") : idTokens;
        return new CitRule(
                Type.parse(value(props, "type")),
                tokens(props, "items"),
                value(props, "texture"),
                orderedCopy(layerTextures),
                value(props, "model"),
                damage[0], damage[1],
                damagePercent || booleanValue(props, "damagePercentage", false),
                parseMask(value(props, "damageMask")),
                stack[0], stack[1],
                damageRanges,
                stackRanges,
                enchantmentIds(enchantmentTokens),
                levels(levelTokens),
                ranges(idTokens),
                ranges(levelTokens),
                orderedCopy(nbt),
                intValue(props, "weight", 0),
                sourceName,
                enchantmentNameLevels(enchantmentTokens, levelTokens));
    }

    /**
     * An unmodifiable copy keeping the source map's iteration order.
     * {@code McPatcherProperties.asMap()} and the builders here keep
     * file order in {@code LinkedHashMap}s, but {@code Map.copyOf}
     * makes no iteration-order guarantee, so the rule's layer sheets,
     * nbt conditions and modded-enchantment thresholds iterated in
     * per-run order instead of the order the pack wrote them. Same
     * contents and no-mutation contract; only the order is kept.
     */
    private static <K, V> Map<K, V> orderedCopy(Map<K, V> map) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(map));
    }



    /**
     * Known CIT keys are recognised in any ASCII case: a pack writing
     * {@code TYPE=armor}, {@code ITEMS=} or {@code TEXTURE=} names the
     * same keys the canonical spellings do (the {@code type} and
     * {@code hand} values and the layer-sheet names already fold
     * case), instead of refusing as {@code type=item} or an unknown
     * key. The exact canonical spelling wins when both ship, so
     * adding the variant never changes a pack that already worked.
     * Only the key folds: an {@code nbt.} path keeps its case, since
     * tag names are case-sensitive. The {@code author}/{@code comment}
     * metadata exemption stays exact-case (#2755 pin).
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

    private static boolean contains(McPatcherProperties props, String key) {
        for (String k : props.asMap().keySet()) {
            if (equalsAsciiIgnoreCase(k, key)) {
                return true;
            }
        }
        return false;
    }

    /**
     * ASCII whitespace only (space/tab/CR/LF/VT/FF, the {@code \s} set
     * tokens split on). {@code String.trim} also removes every control
     * at or below space, so a control pad that survives the properties
     * layer as a unicode escape ({@code type=\\u001carmor},
     * {@code weight=\\u00015}) landed as the canonical value even
     * though properties whitespace is ASCII; an em-space pad already
     * missed. A control-padded value now keeps its control and does
     * not land as canonical.
     */
    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r'
                || c == 0x0B || c == '\f';
    }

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

    private static boolean isAsciiBlank(String s) {
        return isAsciiBlank(s, 0);
    }

    // Package-private so the contract test can pin the offset form.
    // The refusal scan asks these of every nbt.<path> key; cutting the
    // path out with substring first copied it twice per condition
    // only to test its edges. Scan the key from the prefix end in
    // place instead: ASCII padding trims, a control pad stays an edge.
    static boolean isAsciiBlank(String s, int start) {
        for (int i = start; i < s.length(); i++) {
            if (!isAsciiWhitespace(s.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /** A control (not ASCII whitespace) at either edge, after ASCII padding. */
    private static boolean hasControlEdge(String s) {
        return hasControlEdge(s, 0);
    }

    static boolean hasControlEdge(String s, int start) {
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return start < end
                && (s.charAt(start) <= ' ' || s.charAt(end - 1) <= ' ');
    }

    // Package-private so the contract test can pin the split rulings.
    // Both token-list sites split on ASCII whitespace runs; the
    // compiled pattern's split still ran a Matcher and its segment
    // list for every items=/damage=/stackSize= list on every CIT
    // rule parse. Scan the runs in place instead, in two passes
    // (count, then fill an exact array), with the pattern split's
    // limit-0 rulings kept: a leading run yields a leading empty
    // token, trailing empty tokens are dropped, empty text yields
    // one empty token, and all-whitespace text yields none.
    // Callers ASCII-trim and blank-check first, so neither edge
    // reaches a rule.
    /** Whitespace-split an already ASCII-trimmed token list. */
    static List<String> splitWhitespace(String asciiTrimmed) {
        int length = asciiTrimmed.length();
        int runs = 0;
        boolean anyToken = false;
        for (int i = 0; i < length; i++) {
            if (isAsciiWhitespace(asciiTrimmed.charAt(i))) {
                if (i == 0 || !isAsciiWhitespace(asciiTrimmed.charAt(i - 1))) {
                    runs++;
                }
            } else {
                anyToken = true;
            }
        }
        if (length == 0) {
            return List.of("");
        }
        if (!anyToken) {
            return List.of();
        }
        boolean endsWithRun = isAsciiWhitespace(asciiTrimmed.charAt(length - 1));
        String[] tokens = new String[1 + runs - (endsWithRun ? 1 : 0)];
        int token = 0;
        int start = 0;
        int i = 0;
        while (i < length) {
            if (isAsciiWhitespace(asciiTrimmed.charAt(i))) {
                tokens[token++] = asciiTrimmed.substring(start, i);
                while (i < length && isAsciiWhitespace(asciiTrimmed.charAt(i))) {
                    i++;
                }
                start = i;
            } else {
                i++;
            }
        }
        if (start < length) {
            tokens[token] = asciiTrimmed.substring(start, length);
        }
        return List.of(tokens);
    }

    private static List<String> tokens(McPatcherProperties props, String key) {
        String v = value(props, key);
        if (v == null || isAsciiBlank(v)) {
            return List.of();
        }
        return splitWhitespace(asciiTrim(v));
    }

    /** The {@code items=} tokens, for the scanner's numeric-id resolution. */
    public static List<String> itemsTokens(McPatcherProperties props) {
        return tokens(props, "items");
    }

    private static int intValue(McPatcherProperties props, String key, int fallback) {
        String v = value(props, key);
        if (v == null) {
            return fallback;
        }
        try {
            return parsePlainInt(v);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * Plain whole-number spelling only: digits with a leading {@code -}
     * only before a non-zero value (so {@code -5} stays).
     * {@link Integer#parseInt} would otherwise accept a leading
     * {@code +} ({@code weight=+5}) and signed zero
     * ({@code weight=-0}) as the plain form, even though the grammar
     * writes neither and a garbled weight already refuses the rule
     * whole.
     */
    // Package-private so the contract test can pin the scan. Scan the
    // trimmed bounds in place (#1822): validInt (refusal check) and
    // intValue (rule parse) each run per weight= on every CIT rule
    // parse, and the old shape copied the trimmed token with
    // asciiTrim, scanned the copy for the plain spelling, then let
    // Integer.parseInt walk the digits again. One bounds scan
    // accumulating the value rules identically: ASCII whitespace is
    // the only padding, accumulation is negative exactly as
    // Integer.parseInt does so -2147483648 lands and one past either
    // end refuses, and a control or non-ASCII pad stays an edge.
    static int parsePlainInt(String s) {
        int lo = 0;
        int hi = s.length();
        while (lo < hi && isAsciiWhitespace(s.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isAsciiWhitespace(s.charAt(hi - 1))) {
            hi--;
        }
        boolean negative = lo < hi && s.charAt(lo) == '-';
        int start = negative ? lo + 1 : lo;
        if (start == hi) {
            throw new NumberFormatException(s);
        }
        boolean nonZero = false;
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int multmin = limit / 10;
        int value = 0;
        for (int i = start; i < hi; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(s);
            }
            nonZero |= c != '0';
            int digit = c - '0';
            if (value < multmin) {
                throw new NumberFormatException(s);
            }
            value *= 10;
            if (value < limit + digit) {
                throw new NumberFormatException(s);
            }
            value -= digit;
        }
        if (negative && !nonZero) {
            throw new NumberFormatException(s);
        }
        return negative ? value : -value;
    }

    private static boolean booleanValue(McPatcherProperties props, String key, boolean fallback) {
        String v = value(props, key);
        if (v == null) {
            return fallback;
        }
        int spelling = booleanSpelling(v);
        return spelling > 0 ? true : spelling < 0 ? false : fallback;
    }

    private static boolean hasPrefix(String key, String prefix) {
        return key.length() >= prefix.length()
                && regionMatchesAsciiIgnoreCase(key, 0, prefix);
    }

    private static boolean knownKey(Set<String> keys, String key) {
        for (String k : keys) {
            if (equalsAsciiIgnoreCase(k, key)) {
                return true;
            }
        }
        return false;
    }

    // Known keys and prefixes are fixed ASCII spellings recognised in
    // any ASCII case. equalsIgnoreCase/regionMatches(ignoreCase) also
    // fold Unicode case, so a long-s or dotless-i spelling (\u0131tems=,
    // \u017ftackSize=, we\u0131ght=) installed as the known key instead
    // of refusing as unknown like any other mistyped key. Match
    // ASCII-only; the nbt./texture./components. prefixes and hand=any
    // have no Unicode fold and move to the same match for parity.
    // CtmRule key folds are a separate seat.
    private static boolean equalsAsciiIgnoreCase(String a, String b) {
        return a.length() == b.length()
                && regionMatchesAsciiIgnoreCase(a, 0, b);
    }

    // The type and boolean values are fixed ASCII spellings recognised
    // in any ASCII case after ASCII padding. Matching them in place on
    // the trimmed bounds replaces the trimmed copy and its Locale.ROOT
    // lower-cased copy each switch built per rule just to recognise
    // the value. Bounds are scanned once and the trimmed length
    // dispatches to the only spellings of that length, instead of
    // re-trimming the value for every candidate word. ASCII-only
    // matching keeps the same rulings: the only non-ASCII character
    // whose ROOT lower-case is a plain ASCII letter is the Kelvin
    // sign (to k), and no type or boolean spelling contains k, so a
    // long-s, dotless-i or dotted-capital-I spelling (ye\u017f,
    // \u0131tem, \u0130TEM) still misses like any other mistyped
    // value, and control padding still misses because only ASCII
    // whitespace trims.
    /** 1 for a true spelling, -1 for a false spelling, 0 otherwise. */
    private static int booleanSpelling(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isAsciiWhitespace(s.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(s.charAt(end - 1))) {
            end--;
        }
        return switch (end - start) {
            case 2 -> regionMatchesAsciiIgnoreCase(s, start, "on") ? 1
                    : regionMatchesAsciiIgnoreCase(s, start, "no") ? -1 : 0;
            case 3 -> regionMatchesAsciiIgnoreCase(s, start, "yes") ? 1
                    : regionMatchesAsciiIgnoreCase(s, start, "off") ? -1 : 0;
            case 4 -> regionMatchesAsciiIgnoreCase(s, start, "true") ? 1 : 0;
            case 5 -> regionMatchesAsciiIgnoreCase(s, start, "false") ? -1 : 0;
            default -> 0;
        };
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

    // Package-private so the contract test can pin the no-allocation
    // ruling. Every caller lowers a name that is already lowercase in
    // the common case (texture.<name> keys, enchantment and item
    // tokens), but the old body built a StringBuilder and a fresh
    // String for every call regardless. Scan first and hand the input
    // back unchanged when no ASCII uppercase is present; strings are
    // immutable, so sharing the instance cannot move a key or token
    // after the fact, and the folded result is character-identical
    // when uppercase is present (non-ASCII, Kelvin sign included,
    // still never folds).
    static String asciiLower(String s) {
        int firstUpper = -1;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                firstUpper = i;
                break;
            }
        }
        if (firstUpper < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        out.append(s, 0, firstUpper);
        for (int i = firstUpper; i < s.length(); i++) {
            out.append(asciiLower(s.charAt(i)));
        }
        return out.toString();
    }

    /**
     * The layer seat a {@code texture.<name>} key names — {@code layer_1},
     * {@code layer_2}, {@code layer_1_overlay} or {@code layer_2_overlay} — or
     * null when the name is not a {@code <material>_layer_N[_overlay]} armor
     * sheet. The armor consumer asks by layer and overlay only, never by
     * material, so the seat is what a named sheet is keyed by downstream.
     */
    static String layerKey(String name) {
        return layerKey(name, 0);
    }

    // Package-private so the contract test can pin the offset form.
    // The parse and refusal scans ask this of every texture.<name>
    // key; cutting the name out with substring first copied it once
    // per scan (parse, layerTextures, layerTextureRefusal and the
    // supported-key sweep each cut their own) only for this fixed
    // four-seat suffix test. Scan the key from the prefix end in
    // place; the name is only materialised where it is kept as a
    // map key or named in a refusal.
    static String layerKey(String name, int start) {
        // ASCII-only: String.toLowerCase also folds the Kelvin sign
        // (U+212A) to k, so a kelvin-spelled material
        // (texture.dar\u212a_layer_1=) installed as the plain dark
        // sheet instead of refusing as a non-layer name.
        // Scanned in place, allocating nothing: CitArmorTextures asks
        // this for every named sheet on every armor layer ask, so the
        // lowered copy, seat list, "_" + seat strings, material
        // substring and regex compile this used to build per entry
        // were per-frame garbage for a fixed four-seat suffix test.
        String seat = layerSeat(name, start, "layer_1_overlay");
        if (seat == null) {
            seat = layerSeat(name, start, "layer_2_overlay");
        }
        if (seat == null) {
            seat = layerSeat(name, start, "layer_1");
        }
        if (seat == null) {
            seat = layerSeat(name, start, "layer_2");
        }
        return seat;
    }

    /** {@code seat} when {@code name} from {@code start} is {@code <material>_<seat>}. */
    private static String layerSeat(String name, int start, String seat) {
        int material = name.length() - seat.length() - 1;
        if (material - start < 1 || name.charAt(material) != '_') {
            return null;
        }
        for (int i = 0; i < seat.length(); i++) {
            if (asciiLower(name.charAt(material + 1 + i)) != seat.charAt(i)) {
                return null;
            }
        }
        for (int i = start; i < material; i++) {
            char c = asciiLower(name.charAt(i));
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '.' || c == '-')) {
                return null;
            }
        }
        return seat;
    }

    /** Valid named layer sheets by full {@code <material>_layer_N[_overlay]} name. */
    private static Map<String, String> layerTextures(McPatcherProperties props) {
        Map<String, String> sheets = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (hasPrefix(e.getKey(), "texture.") && !e.getValue().isEmpty()
                    && layerKey(e.getKey(), "texture.".length()) != null) {
                String value = asciiTrim(e.getValue().get(e.getValue().size() - 1));
                if (!isAsciiBlank(value)) {
                    sheets.put(asciiLower(e.getKey().substring("texture.".length())), value);
                }
            }
        }
        return sheets;
    }

    /**
     * Why a {@code texture.<name>} entry cannot be honored, or null. A name
     * that is not an armor layer sheet, a blank sheet value, and two materials
     * naming the same layer seat (the consumer cannot tell them apart) all
     * refuse the whole rule instead of guessing.
     */
    private static String layerTextureRefusal(McPatcherProperties props) {
        Map<String, String> seatOwner = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            String key = e.getKey();
            if (!hasPrefix(key, "texture.")) {
                continue;
            }
            String seat = layerKey(key, "texture.".length());
            if (seat == null) {
                return key + "= is not supported (only texture.<material>_layer_1/2"
                        + "[_overlay] armor sheets are)";
            }
            if (e.getValue().isEmpty()
                    || isAsciiBlank(e.getValue().get(e.getValue().size() - 1))) {
                return key + "= has no sheet value";
            }
            if (hasControlEdge(e.getValue().get(e.getValue().size() - 1))) {
                return key + "= has a control-padded sheet value";
            }
            String lowered = asciiLower(key.substring("texture.".length()));
            String owner = seatOwner.putIfAbsent(seat, lowered);
            if (owner != null && !owner.equals(lowered)) {
                return key + "= and texture." + owner + "= both name the " + seat
                        + " sheet, and the armor consumer cannot tell materials apart";
            }
        }
        return null;
    }

    // Package-private so the contract test can pin the trimmed form.
    // Callers hand over the already ASCII-trimmed damage text ending
    // in '%': the body is that text up to the '%', less any ASCII
    // padding before it, cut once in place. The old shape trimmed
    // the raw text, cut the '%' out, then trimmed the cut again.
    // A control or non-ASCII pad before the '%' stays an edge, so
    // the body keeps it and the range grammar rules as before.
    static String stripPercentTrimmed(String trimmed) {
        int end = trimmed.length() - 1;
        while (end > 0 && isAsciiWhitespace(trimmed.charAt(end - 1))) {
            end--;
        }
        return trimmed.substring(0, end);
    }

    /**
     * Every key {@link #parse} honors, besides the free-form {@code nbt.*} conditions.
     * Anything else refuses the rule: enumerating known-bad keys one by one cannot keep
     * the refuse-whole promise for a typo or a condition key nobody has enumerated yet
     * (the same fail-closed shape as Random Entities' {@code SUPPORTED_PREFIXES}).
     */
    private static final Set<String> SUPPORTED_KEYS = Set.of(
            "type", "items", "texture",
            "damage", "damagePercentage", "damageMask", "stackSize",
            "enchantments", "enchantmentIDs", "enchantmentLevels", "weight", "hand");

    /**
     * Pack-author metadata keys exempt from the unknown-key refusal (#2755
     * ruling): parsed and ignored, carrying no matching condition. Exactly
     * these two — a wider metadata set needs its own exemption decision,
     * not growth by analogy here.
     */
    private static final Set<String> METADATA_KEYS = Set.of("author", "comment");

    /**
     * Whether any token is not a value/range, scanned in list order with
     * the same short-circuit the stream anyMatch had: refusal() runs for
     * every CIT rule at pack load, and the stream pipeline plus its
     * lambda were allocated twice per rule (damage= and stackSize=)
     * only to walk a short token list strictRange already parses.
     */
    private static boolean hasInvalidRangeToken(List<String> tokens) {
        for (String token : tokens) {
            if (strictRange(token) == null) {
                return true;
            }
        }
        return false;
    }

    /**
     * Why this rule must not be used, or null when every property it carries is honored
     * exactly. Anything Facet cannot match exactly refuses the whole rule: a garbled
     * value must never widen the match to every item, and an unimplemented condition must
     * never be dropped. The scanner skips a refused rule and reports the reason.
     */
    public static String refusal(McPatcherProperties props) {
        Type type = Type.parse(value(props, "type"));
        if (type != Type.ARMOR) {
            String declared = value(props, "type") == null ? "item" : asciiTrim(value(props, "type"));
            return "type=" + declared + " is not supported (only type=armor is)";
        }
        if (tokens(props, "items").isEmpty()) {
            return "items= is missing, so the rule would match every item";
        }
        for (String token : tokens(props, "items")) {
            if (!validItemToken(token)) {
                // A garbled token used to install and then never match any
                // registry name, so the rule was dead with no diagnostic.
                return "items token " + token + " is not an item name,"
                        + " a namespace:path registry name or a legacy numeric id";
            }
        }
        String layerRefusal = layerTextureRefusal(props);
        if (layerRefusal != null) {
            return layerRefusal;
        }
        if (value(props, "texture") != null && hasControlEdge(value(props, "texture"))) {
            return "texture= has a control-padded value";
        }
        if ((value(props, "texture") == null || isAsciiBlank(value(props, "texture")))
                && layerTextures(props).isEmpty()) {
            return "texture= is missing (and no texture.<material>_layer_1/2 sheet is named)";
        }
        String damage = value(props, "damage");
        if (damage != null) {
            String d = asciiTrim(damage);
            boolean percentSuffix = d.endsWith("%");
            String body = percentSuffix ? stripPercentTrimmed(d) : d;
            List<String> tokens = listTokens(body);
            // The percent form is a single value or range (damage=0-50%); a list
            // token carrying its own % has no era reading, so refuse it whole.
            if (tokens.isEmpty() || (percentSuffix && tokens.size() > 1)
                    || hasInvalidRangeToken(tokens)) {
                return "damage=" + d + " is not a value, range or list of them";
            }
            // No item has negative damage, and a percentage past 100 is never reached: such a
            // rule parses but can never match, so refuse it with the reason instead.
            for (String token : tokens) {
                if (outside(token, 0, Integer.MAX_VALUE)) {
                    return "damage=" + d + " is below 0, which no item has";
                }
                if ((percentSuffix || booleanValue(props, "damagePercentage", false))
                        && outside(token, 0, 100)) {
                    return "damage=" + d + " is a percentage outside 0-100";
                }
            }
        }
        String stack = value(props, "stackSize");
        if (stack != null) {
            List<String> tokens = listTokens(stack);
            if (tokens.isEmpty()
                    || hasInvalidRangeToken(tokens)) {
                return "stackSize=" + asciiTrim(stack) + " is not a value, range or list of them";
            }
            for (String token : tokens) {
                if (outside(token, 1, Integer.MAX_VALUE)) {
                    return "stackSize=" + asciiTrim(stack) + " is below 1, and no stack is empty";
                }
            }
        }
        String mask = value(props, "damageMask");
        if (mask != null && isAsciiBlank(mask)) {
            // Present but empty parsed to a null mask (no masking), widening
            // the rule to every damage value instead of refusing whole.
            return "damageMask= has no value, so the rule would match unmasked damage";
        }
        if (mask != null && !validMask(mask)) {
            return "damageMask=" + asciiTrim(mask) + " is not a decimal or 0x hex number";
        }
        String weight = value(props, "weight");
        if (weight != null && !validInt(weight)) {
            return "weight=" + asciiTrim(weight) + " is not a whole number";
        }
        String percentage = value(props, "damagePercentage");
        if (percentage != null && !validBoolean(percentage)) {
            return "damagePercentage=" + asciiTrim(percentage) + " is not true or false";
        }
        if (contains(props, "enchantments") && contains(props, "enchantmentIDs")) {
            // enchantmentIDs is the legacy alias of enchantments=, not a second
            // condition; which list would win is undefined, so refuse whole.
            return "enchantments= and enchantmentIDs= are aliases; name the list once";
        }
        if (contains(props, "enchantments")) {
            List<String> names = tokens(props, "enchantments");
            if (names.isEmpty()) {
                return "enchantments= has no names, so the rule would match unenchanted items";
            }
            for (String token : names) {
                if (vanillaEnchantmentId(token) == null
                        && moddedEnchantmentName(token) == null) {
                    return "enchantments token " + token + " is not a vanilla enchantment name"
                            + " or a namespaced modded name (namespace:path)";
                }
            }
        }
        if (contains(props, "hand")) {
            // #2756 ruling, option 2: hand=any is the no-restriction it
            // grammatically is, accepted at the armor seat. main/off have no
            // honest reading for worn armor and keep refusing whole, naming
            // the value, until the item seat gives them meaning.
            String hand = value(props, "hand") == null ? "" : asciiTrim(value(props, "hand"));
            if (!equalsAsciiIgnoreCase(hand, "any")) {
                return "hand=" + hand + " is not supported (only hand=any is, "
                        + "until the item seat exists)";
            }
        }
        if (contains(props, "model")) {
            // #2770 ruling, option 1: model= refuses by name until the item
            // seat exists. Installing the texture with the model silently
            // dropped half-parses the rule; support lands with type=item
            // (#2765) phase 2 and this refusal is lifted in that change.
            return "model= is not supported (custom item models land with the "
                    + "type=item seat)";
        }
        if (contains(props, "enchantmentIDs") && tokens(props, "enchantmentIDs").isEmpty()) {
            // Present but empty left no id condition, so the rule matched
            // unenchanted items; the enchantments= alias already refused this.
            return "enchantmentIDs= has no ids, so the rule would match unenchanted items";
        }
        if (contains(props, "enchantmentLevels") && tokens(props, "enchantmentLevels").isEmpty()) {
            return "enchantmentLevels= has no levels, so the rule would match any level";
        }
        for (String token : tokens(props, "enchantmentIDs")) {
            if (vanillaEnchantmentId(token) != null
                    || moddedEnchantmentName(token) != null) {
                // The era template allows names here too:
                // enchantmentIDs=flame minecraft:fire_aspect.
                continue;
            }
            if (strictRange(token) == null || asciiTrim(token).endsWith("-")) {
                return "enchantmentIDs token " + token + " is not a number, range or"
                        + " vanilla enchantment name";
            }
            if (outside(token, 0, Integer.MAX_VALUE)) {
                return "enchantmentIDs token " + token + " is below 0, and no enchantment has a negative id";
            }
        }
        for (String token : tokens(props, "enchantmentLevels")) {
            if (strictRange(token) == null) {
                return "enchantmentLevels token " + token + " is not a number or range";
            }
            if (outside(token, 1, Integer.MAX_VALUE)) {
                return "enchantmentLevels token " + token + " is below 1, and no enchantment has a level under 1";
            }
        }
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            String key = e.getKey();
            if (hasPrefix(key, "components.")) {
                return key + " is not supported";
            }
            if (hasPrefix(key, "nbt.")) {
                // A blank path or value used to be dropped or stored as "", which
                // installs the rule for every item (or negates to match everything).
                // Matching a true empty string is a separate feature, so refuse it.
                if (isAsciiBlank(key, "nbt.".length())) {
                    return key + ": nbt condition has no path";
                }
                if (hasControlEdge(key, "nbt.".length())) {
                    return key + ": nbt condition has a control-padded path";
                }
                if (e.getValue().isEmpty() || isAsciiBlank(e.getValue().get(e.getValue().size() - 1))) {
                    return key + ": nbt condition has no value";
                }
                if (hasControlEdge(e.getValue().get(e.getValue().size() - 1))) {
                    return key + ": nbt condition has a control-padded value";
                }
                String reason = CitMatcher.nbtValueRefusal(e.getValue().get(e.getValue().size() - 1));
                if (reason != null) {
                    return key + ": " + reason;
                }
            } else if (hasPrefix(key, "texture.")
                    && layerKey(key, "texture.".length()) != null) {
                // Named armor layer sheet, validated by layerTextureRefusal above.
            } else if (METADATA_KEYS.contains(key)) {
                // Pack-author metadata (#2755): no matching condition, ignored.
            } else if (!knownKey(SUPPORTED_KEYS, key)) {
                // An unknown key (a typo like enchantmentID=, or a condition Facet has
                // not implemented) used to be dropped, widening the rule to every item
                // the remaining keys match. Refuse whole and name the key instead.
                return key + "= is not supported (unknown CIT key)";
            }
        }
        return null;
    }

    /**
     * Whether a closed {@code a-b} token is wider than {@link TileRange#expand} will expand. Such
     * a token is stored as an {@link IntRange} interval instead of expanding (an empty expanded
     * list would read as "no restriction" and match unenchanted stacks); the open-ended
     * {@code a-} form is exempt (it keeps its start as a threshold).
     */
    private static boolean overspan(String token) {
        int[] range = strictRange(token);
        return range != null && range[1] != Integer.MIN_VALUE
                && Math.abs((long) range[1] - (long) range[0]) > TileRange.MAX_RANGE_SPAN;
    }

    /**
     * Plain mask spelling only: decimal digits with a leading {@code -}
     * only before a non-zero value (so {@code -1} stays), or plain hex
     * digits after {@code 0x}. {@link Integer#parseInt} and
     * {@link Integer#parseUnsignedInt} would otherwise accept a leading
     * {@code +} ({@code damageMask=+5}, {@code damageMask=0x+5}) and
     * signed zero ({@code damageMask=-0}) as the plain form, even though
     * the grammar writes neither and a garbled mask already refuses the
     * rule whole.
     */
    // Scan the trimmed bounds in place (#1822): validMask (refusal
    // check) and parseMask (rule parse) each run per damageMask= on
    // every CIT rule parse, and the old shape copied the trimmed
    // token (parseMask twice: blank check, then trim), scanned the
    // copy for the plain spelling, copied the hex digits out with
    // substring, then let parseInt/parseUnsignedInt walk the digits
    // again. One bounds scan accumulating the value rules
    // identically: ASCII whitespace is the only padding, hex is
    // unsigned 32-bit (0xFFFFFFFF keeps every bit, leading zeros
    // land, one past refuses), decimal accumulates negatively so
    // -2147483648 lands and one past either end refuses. Null is
    // the garbled/blank ruling both callers already used.
    private static Integer scanMask(String s) {
        int lo = 0;
        int hi = s.length();
        while (lo < hi && isAsciiWhitespace(s.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isAsciiWhitespace(s.charAt(hi - 1))) {
            hi--;
        }
        if (hi - lo >= 2 && s.charAt(lo) == '0'
                && (s.charAt(lo + 1) == 'x' || s.charAt(lo + 1) == 'X')) {
            if (hi - lo == 2) {
                return null;
            }
            long value = 0;
            for (int i = lo + 2; i < hi; i++) {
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
                if (value > 0xFFFF_FFFFL) {
                    return null;
                }
            }
            return (int) value;
        }
        boolean negative = lo < hi && s.charAt(lo) == '-';
        int start = negative ? lo + 1 : lo;
        if (start == hi) {
            return null;
        }
        boolean nonZero = false;
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int multmin = limit / 10;
        int value = 0;
        for (int i = start; i < hi; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
            nonZero |= c != '0';
            int digit = c - '0';
            if (value < multmin) {
                return null;
            }
            value *= 10;
            if (value < limit + digit) {
                return null;
            }
            value -= digit;
        }
        if (negative && !nonZero) {
            return null;
        }
        return negative ? value : -value;
    }

    private static boolean validMask(String s) {
        return scanMask(s) != null;
    }

    private static boolean validInt(String s) {
        try {
            parsePlainInt(s);
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean validBoolean(String s) {
        return booleanSpelling(s) != 0;
    }

    /**
     * {@code damageMask}: decimal or {@code 0x}-hex bit mask. Null (absent/garbled)
     * means no masking; an explicit {@code damageMask=0} is a real mask that ANDs
     * every damage value to 0, so presence is carried separately from the value.
     */
    static Integer parseMask(String s) {
        return s == null ? null : scanMask(s);
    }

    /** {@code a}, {@code a-b} or {@code a-} range grammar; null/garbled keeps the fallback span. */
    static int[] range(String s, int fallbackMin, int fallbackMax) {
        if (s == null || isAsciiBlank(s)) {
            return new int[]{fallbackMin, fallbackMax};
        }
        int[] parsed = strictRange(s);
        if (parsed == null) {
            return new int[]{fallbackMin, fallbackMax};
        }
        if (parsed[1] == Integer.MIN_VALUE) {
            parsed[1] = fallbackMax;
        }
        return parsed;
    }

    /**
     * {@code a}, {@code a-b} or {@code a-}; null when the text is anything else. An
     * open end is reported as {@link Integer#MIN_VALUE} in slot 1 for the caller to replace.
     */
    /**
     * True when a well-formed value or range has an end outside {@code [min, max]}: the open end of
     * {@code a-} is no bound, and malformed text is left to the grammar checks.
     */
    private static boolean outside(String text, int min, int max) {
        int[] r = strictRange(text);
        if (r == null) {
            return false;
        }
        if (r[0] < min || r[0] > max) {
            return true;
        }
        return r[1] != Integer.MIN_VALUE && (r[1] < min || r[1] > max);
    }

    private static int[] strictRange(String s) {
        // Scan the trimmed bounds in place (#1822): this runs for every
        // damage=/stackSize=/enchantment token on every CIT rule parse
        // (and again in overspan/outside/levels), and the old shape
        // copied the trimmed token, copied each end out with substring,
        // re-trimmed each copy, then let Integer.parseInt walk the
        // digits a second time. Bounds into the original token rule
        // identically: the open-ended form is a trailing '-' inside the
        // trimmed bounds, the separator is the first '-' after the
        // first trimmed character, and each end keeps parseStrictEnd's
        // rulings below.
        int lo = 0;
        int hi = s.length();
        while (lo < hi && isAsciiWhitespace(s.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isAsciiWhitespace(s.charAt(hi - 1))) {
            hi--;
        }
        try {
            if (hi > lo && s.charAt(hi - 1) == '-') {
                return new int[]{parseStrictEnd(s, lo, hi - 1), Integer.MIN_VALUE};
            }
            int dash = -1;
            for (int i = lo + 1; i < hi; i++) {
                if (s.charAt(i) == '-') {
                    dash = i;
                    break;
                }
            }
            if (dash > lo) {
                return new int[]{parseStrictEnd(s, lo, dash),
                        parseStrictEnd(s, dash + 1, hi)};
            }
            int v = parseStrictEnd(s, lo, hi);
            return new int[]{v, v};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * One {@code a}/{@code a-b}/{@code a-} end: plain digits, with a
     * leading {@code -} only before a non-zero value. Digits only, like
     * {@code CustomColors.parseHex}: {@link Integer#parseInt} would
     * otherwise accept a leading {@code +} ({@code damage=+5},
     * {@code stackSize=+1-+3}) and signed zero ({@code damage=-0}) as
     * the plain form, even though the grammar writes neither and other
     * garbled tokens already refuse the rule whole.
     */
    private static int parseStrictEnd(String s, int from, int to) {
        int lo = from;
        int hi = to;
        while (lo < hi && isAsciiWhitespace(s.charAt(lo))) {
            lo++;
        }
        while (hi > lo && isAsciiWhitespace(s.charAt(hi - 1))) {
            hi--;
        }
        boolean negative = lo < hi && s.charAt(lo) == '-';
        int start = negative ? lo + 1 : lo;
        if (start == hi) {
            throw new NumberFormatException(s);
        }
        boolean nonZero = false;
        // Accumulate negatively, exactly as Integer.parseInt does, so
        // -2147483648 lands and one past either end refuses instead
        // of wrapping.
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int multmin = limit / 10;
        int value = 0;
        for (int i = start; i < hi; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(s);
            }
            nonZero |= c != '0';
            int digit = c - '0';
            if (value < multmin) {
                throw new NumberFormatException(s);
            }
            value *= 10;
            if (value < limit + digit) {
                throw new NumberFormatException(s);
            }
            value -= digit;
        }
        if (negative && !nonZero) {
            throw new NumberFormatException(s);
        }
        return negative ? value : -value;
    }

    /**
     * Level tokens expand (a closed {@code a-b} range is the
     * levels it spans), except the documented open-ended {@code a-} form: it
     * cannot expand, and the matcher treats a level as a minimum, so it
     * contributes its start as the threshold for "level a or higher" instead of
     * being dropped as an unparseable token.
     */
    /** Overspan closed tokens as normalized intervals; narrow tokens expand as before. */
    private static List<IntRange> ranges(List<String> tokens) {
        java.util.ArrayList<IntRange> out = new java.util.ArrayList<>();
        for (String t : tokens) {
            if (overspan(t)) {
                int[] range = strictRange(t);
                out.add(new IntRange(Math.min(range[0], range[1]), Math.max(range[0], range[1])));
            }
        }
        return List.copyOf(out);
    }

    private static List<Integer> levels(List<String> tokens) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        for (String t : tokens) {
            if (overspan(t)) {
                continue;
            }
            int[] range = strictRange(t);
            if (range != null && range[1] == Integer.MIN_VALUE) {
                out.add(range[0]);
            } else {
                for (int v : TileRange.expand(List.of(t))) {
                    if (v != TileRange.SKIP) {
                        out.add(v);
                    }
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Vanilla 1.12.2 enchantment ids by registry name. These numeric ids are
     * fixed in the era grammar itself ({@code enchantmentIDs=33} is silk_touch),
     * so mapping a name onto its id is exact, not an approximation. A modded
     * name has no fixed id, so it is carried by registry name instead
     * ({@link #enchantmentNameLevels}) and matched against the names the
     * consumer resolves through the live registry.
     *
     * <p>Three enchantments were renamed in 1.13 (sweeping to
     * sweeping_edge, binding_curse to curse_of_binding, vanishing_curse
     * to curse_of_vanishing), so a modern pack naming the current
     * spelling refused the whole rule as not a vanilla name while the
     * 1.12.2 spelling resolved. Both spellings map onto the same fixed
     * id, the way the entity/item flattening maps carry both names.</p>
     */
    private static final Map<String, Integer> VANILLA_ENCHANTMENT_IDS = Map.ofEntries(
            Map.entry("protection", 0), Map.entry("fire_protection", 1),
            Map.entry("feather_falling", 2), Map.entry("blast_protection", 3),
            Map.entry("projectile_protection", 4), Map.entry("respiration", 5),
            Map.entry("aqua_affinity", 6), Map.entry("thorns", 7),
            Map.entry("depth_strider", 8), Map.entry("frost_walker", 9),
            Map.entry("binding_curse", 10), Map.entry("sharpness", 16),
            Map.entry("smite", 17), Map.entry("bane_of_arthropods", 18),
            Map.entry("knockback", 19), Map.entry("fire_aspect", 20),
            Map.entry("looting", 21), Map.entry("sweeping", 22),
            Map.entry("efficiency", 32), Map.entry("silk_touch", 33),
            Map.entry("unbreaking", 34), Map.entry("fortune", 35),
            Map.entry("power", 48), Map.entry("punch", 49),
            Map.entry("flame", 50), Map.entry("infinity", 51),
            Map.entry("luck_of_the_sea", 61), Map.entry("lure", 62),
            Map.entry("mending", 70), Map.entry("vanishing_curse", 71),
            Map.entry("sweeping_edge", 22), Map.entry("curse_of_binding", 10),
            Map.entry("curse_of_vanishing", 71));

    /** The fixed vanilla id a name token names (short or {@code minecraft:}-full), or null. */
    private static Integer vanillaEnchantmentId(String token) {
        // ASCII-only: String.toLowerCase also folds the Kelvin sign
        // (U+212A) to k, so a kelvin-spelled knockback installed as
        // the vanilla id instead of refusing as a garbled name.
        String name = asciiLower(asciiTrim(token));
        if (name.startsWith("minecraft:")) {
            name = name.substring("minecraft:".length());
        }
        return VANILLA_ENCHANTMENT_IDS.get(name);
    }

    /**
     * The normalised registry name a modded-name token names
     * ({@code namespace:path}, lower-cased), or null. A bare unknown name
     * and an unknown {@code minecraft:} name stay refused: both read as
     * typos of a vanilla name, and honouring them would install a rule
     * that can never match instead of naming the mistake.
     */
    private static String moddedEnchantmentName(String token) {
        // ASCII-only: String.toLowerCase also folds the Kelvin sign
        // (U+212A) to k, so a kelvin-spelled namespace or path installed
        // as the plain registry name instead of refusing as a garbled
        // name, like the vanilla-name seat above.
        String name = asciiLower(asciiTrim(token));
        int colon = name.indexOf(':');
        if (colon <= 0 || colon != name.lastIndexOf(':')) {
            return null;
        }
        if ((colon == "minecraft".length() && name.startsWith("minecraft"))
                || !registryNameShape(name, 0, colon, false, false)
                || !registryNameShape(name, colon + 1, name.length(), true, false)) {
            return null;
        }
        return name;
    }

    /**
     * Whether an {@code items=} token can name an item: a bare name (the
     * matcher reads it in the minecraft namespace), a {@code namespace:path}
     * registry name — including the matcher's trailing {@code :props} form —
     * or a legacy numeric id, bare or {@code minecraft:}-prefixed, which the
     * scanner resolves against the live registry. A numeric form the
     * resolver cannot read exactly ({@code 311:5}, {@code -311}, past int
     * range) refuses here by name instead of at scan time. Case is free:
     * the matcher lower-cases both sides.
     */
    private static boolean validItemToken(String token) {
        if (LegacyNumericIdResolver.isNumericForm(token)) {
            return false;
        }
        // ASCII-only: String.toLowerCase also folds the Kelvin sign
        // (U+212A) to k, so a kelvin-spelled item name passed these
        // checks and installed, but the matcher ASCII-lowers, so it
        // could never match any item and the rule was dead with no
        // diagnostic instead of refusing as a garbled token.
        String name = asciiLower(asciiTrim(token));
        if (name.endsWith(":props")) {
            String head = name.substring(0, name.length() - ":props".length());
            if (head.indexOf(':') >= 0) {
                name = head;
            }
        }
        int colon = name.indexOf(':');
        if (colon < 0) {
            return registryNameShape(name, 0, name.length(), true, true);
        }
        return colon == name.lastIndexOf(':')
                && registryNameShape(name, 0, colon, false, true)
                && registryNameShape(name, colon + 1, name.length(), true, true);
    }

    /**
     * Whether {@code name[start..end)} is a registry-name part: non-empty,
     * every character {@code [a-z0-9_.-]} (plus {@code /} when
     * {@code slash} allows a path), and — when {@code requireAlnum} — at
     * least one letter or digit. Scanned in place: the
     * {@code String.matches} pairs this replaces compiled up to four
     * regexes (and allocated namespace/path substrings) for every
     * {@code items=} / enchantment token at pack scan, for shapes that
     * never change. The {@code .*[a-z0-9].*} half only ever ran on text
     * the character-class half had already restricted to
     * {@code [a-z0-9_./-]}, so no line terminator could reach its
     * {@code .}; "some character is alphanumeric" is that half exactly.
     * The enchantment seat deliberately keeps {@code requireAlnum} off:
     * {@code ___:---} installed before and still does — this seat removes
     * the regex compiles, it does not narrow the grammar.
     */
    private static boolean registryNameShape(
            String name, int start, int end, boolean slash, boolean requireAlnum) {
        if (start >= end) {
            return false;
        }
        boolean alnum = false;
        for (int i = start; i < end; i++) {
            char c = name.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                alnum = true;
            } else if (c != '_' && c != '.' && c != '-' && !(slash && c == '/')) {
                return false;
            }
        }
        return alnum || !requireAlnum;
    }

    /**
     * The modded-name enchantment conditions as registry name to minimum
     * level, from {@code enchantments=} or its legacy alias. The level
     * token at the same list position is the threshold (a range token
     * thresholds at its low end; the level intervals still apply on top
     * in the matcher); no paired token means any level. A repeated name
     * keeps the highest threshold.
     */
    private static Map<String, Integer> enchantmentNameLevels(
            List<String> tokens, List<String> levelTokens) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (int i = 0; i < tokens.size(); i++) {
            String name = moddedEnchantmentName(tokens.get(i));
            if (name == null || vanillaEnchantmentId(tokens.get(i)) != null) {
                continue;
            }
            int threshold = 0;
            if (i < levelTokens.size()) {
                int[] range = strictRange(levelTokens.get(i));
                if (range != null) {
                    threshold = range[0];
                }
            }
            out.merge(name, threshold, Math::max);
        }
        return orderedCopy(out);
    }

    /**
     * The enchantment condition as ids, in list order (levels pair by
     * position): {@code enchantments=} names, or its legacy alias
     * {@code enchantmentIDs=} with numeric, range and name tokens mixed.
     */
    private static List<Integer> enchantmentIds(List<String> tokens) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        for (String token : tokens) {
            Integer named = vanillaEnchantmentId(token);
            if (named != null) {
                out.add(named);
            } else if (!overspan(token)) {
                for (int v : TileRange.expand(List.of(token))) {
                    if (v != TileRange.SKIP) {
                        out.add(v);
                    }
                }
            }
        }
        return List.copyOf(out);
    }


    /** Whitespace-split list tokens; empty when the text is absent or blank. */
    private static List<String> listTokens(String s) {
        if (s == null || isAsciiBlank(s)) {
            return List.of();
        }
        return splitWhitespace(asciiTrim(s));
    }

    /**
     * A damage/stackSize list as intervals. Absent or garbled text keeps the
     * unrestricted span (refusal() is what keeps garbled rules uninstalled);
     * an open {@code a-} token runs to {@link Integer#MAX_VALUE}.
     */
    private static List<IntRange> rangesOf(String s, int fallbackMin) {
        List<String> tokens = listTokens(s);
        if (tokens.isEmpty()) {
            return List.of(new IntRange(fallbackMin, Integer.MAX_VALUE));
        }
        java.util.ArrayList<IntRange> out = new java.util.ArrayList<>();
        for (String token : tokens) {
            int[] parsed = strictRange(token);
            if (parsed == null) {
                return List.of(new IntRange(fallbackMin, Integer.MAX_VALUE));
            }
            // A reversed closed range (20-10) names the same interval as
            // 10-20, as overspan enchantment ranges and Mob heights
            // already read it; storing the ends as written made the
            // interval empty and the rule silently never matched.
            out.add(parsed[1] == Integer.MIN_VALUE
                    ? new IntRange(parsed[0], Integer.MAX_VALUE)
                    : new IntRange(Math.min(parsed[0], parsed[1]),
                            Math.max(parsed[0], parsed[1])));
        }
        return List.copyOf(out);
    }

    private static int[] hull(List<IntRange> ranges) {
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (IntRange range : ranges) {
            min = Math.min(min, range.min());
            max = Math.max(max, range.max());
        }
        return new int[]{min, max};
    }

    public boolean damageMatches(int damage) {
        if (damageRanges == null || damageRanges.isEmpty()) {
            return damage >= damageMin && damage <= damageMax;
        }
        for (IntRange range : damageRanges) {
            if (range.contains(damage)) {
                return true;
            }
        }
        return false;
    }

    public boolean stackMatches(int stackSize) {
        if (stackRanges == null || stackRanges.isEmpty()) {
            return stackSize >= stackMin && stackSize <= stackMax;
        }
        for (IntRange range : stackRanges) {
            if (range.contains(stackSize)) {
                return true;
            }
        }
        return false;
    }
}
