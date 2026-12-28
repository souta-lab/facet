package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Live CIT matching (q-facet-v041-0045): decides whether a
 * {@link CitRule} applies to a live stack and which rule wins.
 *
 * <p>Semantics follow the OptiFine form where the two originals
 * differ, per the #429-7b decomp record (D6): {@code weight} is a
 * priority, not a random choice; damage percentages convert as
 * {@code (100 * damage) / maxDamage} truncated; {@code nbt.*}
 * conditions support the {@code !} negation, the
 * {@code regex:}/{@code pattern:} value forms with their
 * case-insensitive {@code iregex:}/{@code ipattern:} counterparts, the
 * numeric {@code range:} form, the {@code exists:} presence form, the
 * {@code raw:} exact-SNBT scalar/compound/list form, and the
 * {@code count} list-size
 * path segment. The MCPatcher
 * {@code damageMask} key is carried by {@link CitRule} and ANDed with
 * the stack damage before comparison (before the percent conversion
 * when {@code damagePercentage} is set); an explicit
 * {@code damageMask=0} ANDs every damage value to 0, while an absent
 * mask (null) leaves the damage untouched.</p>
 */
public final class CitMatcher {

    private CitMatcher() {}

    /** Priority: weight descending, then source name ascending (stable, deterministic). */
    public static final Comparator<CitRule> PRIORITY =
            Comparator.comparingInt(CitRule::weight).reversed()
                    .thenComparing(r -> r.sourceName() == null ? "" : r.sourceName());

    /**
     * An unmodifiable rule list, its {@link #PRIORITY} order and each
     * rule's item ids already {@link #normalizeId normalized}, published
     * as one triple. The normalized ids are the identical transform
     * {@code itemMatches} used to redo per rule per call, done once for
     * the memoised list; rule order and matching are unchanged.
     */
    private record SortedRules(List<CitRule> source, CitRule[] order, String[][] normalizedItems) {
    }

    /**
     * Compiled {@code regex:}/{@code iregex:} (and glob-derived) patterns
     * by exact pattern text and flags. A rule's regex was recompiled on
     * every evaluation that reached it — once per armor layer per entity
     * per frame for a matching rule. {@link Pattern} is immutable and
     * the key is the exact compile input, so a cached pattern matches
     * identically; a pattern that fails to compile is not cached, so
     * the invalid-regex refusal (and its description) is produced by
     * the same compile attempt as before, at the same seat. The cap
     * only bounds accumulation across pack switches: clearing costs a
     * recompile, never a different result.
     */
    private static final ConcurrentHashMap<String, Pattern> COMPILED_PATTERNS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Pattern> COMPILED_PATTERNS_CASE_INSENSITIVE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Pattern> COMPILED_PATTERNS_DOTALL =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Pattern> COMPILED_PATTERNS_DOTALL_CASE_INSENSITIVE =
            new ConcurrentHashMap<>();

    /**
     * The last regex body compiled per flag combination, keyed by the
     * whole condition string's identity plus the offset its body starts
     * at. Every {@code regex:}/{@code iregex:} evaluation copied that
     * body out with {@code substring} just to build the compile-cache
     * key — twice per evaluation, once in the refusal check and once in
     * the matcher, once per armor layer per entity per frame for a
     * matching rule — even though the rule hands over the same
     * condition string instance every time. Identity plus offset pins
     * the exact body text, so a hit returns the pattern that text
     * compiled to; a different instance, offset, or flag form misses to
     * the substring-and-cache path below and replaces the entry. Only a
     * successful compile is stored, so an invalid regex still refuses
     * from the same compile attempt as before. Four entries bound what
     * is retained to four rule condition strings.
     */
    private record LastPattern(String source, int start, Pattern pattern) {
    }

    private static final AtomicReferenceArray<LastPattern> LAST_PATTERNS =
            new AtomicReferenceArray<>(4);

    /** The memo slot for one of the four flag combinations, or -1. */
    private static int patternSlot(int flags) {
        return switch (flags) {
            case 0 -> 0;
            case Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE -> 1;
            case Pattern.DOTALL -> 2;
            case Pattern.DOTALL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE -> 3;
            default -> -1;
        };
    }

    /**
     * The compiled pattern for the regex body {@code whole[start..]},
     * without copying the body out when this same condition string was
     * the last one compiled under these flags.
     */
    private static Pattern compileCachedFrom(String whole, int start, int flags) {
        int slot = patternSlot(flags);
        if (slot >= 0) {
            LastPattern last = LAST_PATTERNS.get(slot);
            if (last != null && last.source() == whole && last.start() == start) {
                return last.pattern();
            }
        }
        Pattern compiled = compileCached(whole.substring(start), flags);
        if (slot >= 0) {
            LAST_PATTERNS.set(slot, new LastPattern(whole, start, compiled));
        }
        return compiled;
    }

    private static Pattern compileCached(String regex, int flags) {
        // Only four flag combinations reach here (plain, case-insensitive,
        // and each with the glob forms' DOTALL), so one map per combination
        // keys by the pattern text itself. Keying a single map by
        // flags + "\0" + regex built a fresh key string on every
        // evaluation that reached a regex, hit or miss. No caller passes
        // any other flags (the regex forms use plain/case-insensitive,
        // the glob forms add DOTALL), so there is no fallback map for
        // forms nothing can ask for; the 512 cap bounds each map.
        ConcurrentHashMap<String, Pattern> cache = switch (flags) {
            case 0 -> COMPILED_PATTERNS;
            case Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE ->
                    COMPILED_PATTERNS_CASE_INSENSITIVE;
            case Pattern.DOTALL -> COMPILED_PATTERNS_DOTALL;
            case Pattern.DOTALL | Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE ->
                    COMPILED_PATTERNS_DOTALL_CASE_INSENSITIVE;
            default -> null;
        };
        if (cache == null) {
            return Pattern.compile(regex, flags);
        }
        Pattern cached = cache.get(regex);
        if (cached != null) {
            return cached;
        }
        Pattern compiled = Pattern.compile(regex, flags);
        if (cache.size() >= 512) {
            cache.clear();
        }
        cache.putIfAbsent(regex, compiled);
        return compiled;
    }

    /**
     * The last unmodifiable list {@link #resolve} sorted. The live caller
     * ({@code McPatcherRuntime.citArmorTexture}, once per armor layer per entity per frame)
     * passes the same {@code List.copyOf} instance until the next pack install, so copying
     * and re-sorting every rule of the pack on each call repeated identical work. Only a
     * list {@code List.copyOf} returns unchanged is memoised: its contents cannot change,
     * and {@link CitRule} is a record, so its sorted order cannot either.
     */
    private static volatile SortedRules lastSorted;

    /**
     * Drops the memoised rule list (its sorted order and normalized item ids).
     * Called when the active pack is cleared or replaced: an empty rule list
     * never reaches {@link #resolve}, so the previous pack's list would
     * otherwise remain strongly reachable until another pack resolved. The
     * next {@link #resolve} on an unmodifiable list rebuilds the memo; rule
     * order and matching are unchanged.
     */
    public static void clearMemo() {
        lastSorted = null;
    }

    /** The winning rule for a stack, or null when no rule of the wanted type matches. */
    public static CitRule resolve(List<CitRule> rules, CitRule.Type type, CitItemView stack) {
        SortedRules memo = lastSorted;
        CitRule[] sorted;
        String[][] normalizedItems = null;
        if (memo != null && memo.source() == rules) {
            sorted = memo.order();
            normalizedItems = memo.normalizedItems();
        } else {
            List<CitRule> frozen = List.copyOf(rules);
            sorted = frozen.toArray(new CitRule[0]);
            // Arrays.sort on objects is the same stable sort List.sort uses: equal-priority
            // rules keep their list order.
            Arrays.sort(sorted, PRIORITY);
            if (frozen == rules) {
                normalizedItems = new String[sorted.length][];
                for (int i = 0; i < sorted.length; i++) {
                    List<String> items = sorted[i].items();
                    String[] normalized = new String[items.size()];
                    for (int j = 0; j < items.size(); j++) {
                        normalized[j] = normalizeId(items.get(j));
                    }
                    normalizedItems[i] = normalized;
                }
                lastSorted = new SortedRules(rules, sorted, normalizedItems);
            }
        }
        String stackId = normalizedItems == null ? null : normalizeId(stack.itemId());
        for (int i = 0; i < sorted.length; i++) {
            CitRule rule = sorted[i];
            if (rule.type() == type && matches(rule, stack,
                    normalizedItems == null ? null : normalizedItems[i], stackId)) {
                return rule;
            }
        }
        return null;
    }

    public static boolean matches(CitRule rule, CitItemView stack) {
        return matches(rule, stack, null, null);
    }

    private static boolean matches(CitRule rule, CitItemView stack,
            String[] normalizedItems, String normalizedStackId) {
        return itemMatches(rule, stack, normalizedItems, normalizedStackId)
                && damageMatches(rule, stack)
                && rule.stackMatches(stack.stackSize())
                && enchantmentsMatch(rule, stack)
                && nbtMatches(rule, stack);
    }

    private static boolean itemMatches(CitRule rule, CitItemView stack,
            String[] normalizedItems, String normalizedStackId) {
        if (rule.items().isEmpty()) {
            return true;
        }
        String id = normalizedStackId == null ? normalizeId(stack.itemId()) : normalizedStackId;
        if (normalizedItems != null) {
            for (String want : normalizedItems) {
                if (want.equals(id)) {
                    return true;
                }
            }
            return false;
        }
        for (String want : rule.items()) {
            if (normalizeId(want).equals(id)) {
                return true;
            }
        }
        return false;
    }

    /** Bare names mean the minecraft namespace; a trailing {@code :props} suffix is dropped. */
    static String normalizeId(String id) {
        if (id == null) {
            return "";
        }
        // One in-place scan instead of a trim copy, a lower-cased copy,
        // a :props substring copy and a prefix concatenation: this runs
        // on the stack id (and, unmemoised, every rule item) per match
        // evaluation. The rulings are the old chain's exactly: ASCII
        // raw-space trim bounds, ASCII-only lower-casing (the Kelvin
        // sign and other Unicode lookalikes stay differing names), the
        // first ":props" stripped only when a colon precedes it and no
        // colon follows it, and the minecraft: prefix only when the
        // surviving form has no colon. An already-normalized id (the
        // common registry form) returns as-is with no copy at all;
        // anything else is built once.
        int start = 0;
        int end = id.length();
        while (start < end && isRawSpace(id.charAt(start))) {
            start++;
        }
        while (end > start && isRawSpace(id.charAt(end - 1))) {
            end--;
        }
        int firstColon = -1;
        int lastColon = -1;
        int props = -1;
        int firstUpper = -1;
        for (int i = start; i < end; i++) {
            char c = id.charAt(i);
            if (c >= 'A' && c <= 'Z' && firstUpper < 0) {
                firstUpper = i;
            }
            if (c == ':') {
                if (firstColon < 0) {
                    firstColon = i;
                }
                lastColon = i;
                if (props < 0 && i + 6 <= end
                        && asciiLower(id.charAt(i + 1)) == 'p'
                        && asciiLower(id.charAt(i + 2)) == 'r'
                        && asciiLower(id.charAt(i + 3)) == 'o'
                        && asciiLower(id.charAt(i + 4)) == 'p'
                        && asciiLower(id.charAt(i + 5)) == 's') {
                    props = i;
                }
            }
        }
        // only strip when it is the CIT file-name suffix form name:props
        boolean stripProps = props > start && firstColon >= 0 && firstColon < props
                && lastColon == props;
        int limit = stripProps ? props : end;
        boolean hasColon = stripProps || firstColon >= 0;
        if (start == 0 && limit == id.length() && hasColon
                && (firstUpper < 0 || firstUpper >= limit)) {
            return id;
        }
        StringBuilder out = new StringBuilder(
                (hasColon ? 0 : "minecraft:".length()) + limit - start);
        if (!hasColon) {
            out.append("minecraft:");
        }
        for (int i = start; i < limit; i++) {
            out.append(asciiLower(id.charAt(i)));
        }
        return out.toString();
    }

    private static boolean damageMatches(CitRule rule, CitItemView stack) {
        int damage = rule.damageMask() != null ? stack.damage() & rule.damageMask() : stack.damage();
        int value;
        if (rule.damagePercent()) {
            // Same truncated form as CitItemView.damagePercent(), on the masked damage.
            value = stack.maxDamage() <= 0 ? 0 : (int) (100L * damage / stack.maxDamage());
        } else {
            value = damage;
        }
        return rule.damageMatches(value);
    }

    private static boolean enchantmentsMatch(CitRule rule, CitItemView stack) {
        List<Integer> ids = rule.enchantmentIds();
        for (int i = 0; i < ids.size(); i++) {
            Integer level = stack.enchantments().get(ids.get(i));
            if (level == null) {
                return false;
            }
            List<Integer> levels = rule.enchantmentLevels();
            if (i < levels.size() && level < levels.get(i)) {
                return false;
            }
            for (CitRule.IntRange range : rule.enchantmentLevelRanges()) {
                if (!range.contains(level)) {
                    return false;
                }
            }
        }
        // Modded-name conditions match by registry name: the consumer
        // resolves the stack's enchantments through the live registry,
        // so a name with no era-fixed id still matches exactly.
        for (Map.Entry<String, Integer> condition : rule.enchantmentNameLevels().entrySet()) {
            Integer level = stack.enchantmentNames().get(condition.getKey());
            if (level == null || level < condition.getValue()) {
                return false;
            }
            for (CitRule.IntRange range : rule.enchantmentLevelRanges()) {
                if (!range.contains(level)) {
                    return false;
                }
            }
        }
        // Overspan id ranges are intervals, not expanded lists: each one
        // needs at least one stack enchantment inside it (and, when level
        // intervals are present, that enchantment's level inside them).
        for (CitRule.IntRange range : rule.enchantmentIdRanges()) {
            boolean found = false;
            for (Map.Entry<Integer, Integer> e : stack.enchantments().entrySet()) {
                if (!range.contains(e.getKey())) {
                    continue;
                }
                boolean levelOk = true;
                for (CitRule.IntRange levelRange : rule.enchantmentLevelRanges()) {
                    if (!levelRange.contains(e.getValue())) {
                        levelOk = false;
                        break;
                    }
                }
                if (levelOk) {
                    found = true;
                    break;
                }
            }
            if (!found) {
                return false;
            }
        }
        return true;
    }

    private static boolean nbtMatches(CitRule rule, CitItemView stack) {
        for (Map.Entry<String, String> condition : rule.nbt().entrySet()) {
            if (!nbtConditionMatches(stack.nbt(), condition.getKey(), condition.getValue())) {
                return false;
            }
        }
        return true;
    }

    /**
     * One {@code nbt.<path>} condition. The path walks maps by key and
     * lists by numeric index, {@code *} (any element), or {@code count}
     * (the list size, per the OptiFine CIT template: "The list size is
     * named count"). A {@code count} key on a compound stays a literal
     * key lookup; only a list reads it as its size. The value form
     * is an exact string match, {@code regex:<re>} (full match),
     * {@code pattern:<glob>} ({@code *}/{@code ?} wildcards), the
     * case-insensitive {@code iregex:}/{@code ipattern:} counterparts,
     * {@code range:<ints and X-Y ranges>} (integral values only),
     * {@code exists:true}/{@code exists:false} (whether the path is
     * defined at all), or {@code raw:<SNBT value>} (exact typed form,
     * combinable as {@code raw:pattern:}/{@code raw:regex:} and the
     * case-insensitive counterparts), each optionally negated by a
     * leading {@code !} (OptiFine form, D6).
     */
    static boolean nbtConditionMatches(Map<String, Object> nbt, String path, String expected) {
        boolean negate = expected != null && expected.startsWith("!");
        int wantStart = negate ? 1 : 0;
        // A plain raw: body was SNBT-parsed twice per evaluation: once
        // by the refusal check below, then again for every collected
        // value the matcher compared (once per armor layer per entity
        // per frame for a matching rule, more behind a * segment).
        // The refusal check now hands its one canonical parse to the
        // matcher; a combinable raw:pattern:/raw:regex: body parses
        // no SNBT in either seat and leaves the holder empty.
        String[] parsedRaw = expected != null && hasPrefix(expected, wantStart, "raw:")
                ? new String[1] : null;
        if (nbtValueRefusal(expected, parsedRaw) != null) {
            return false;
        }
        // The value form is scanned on its bounds in the original
        // string instead of copied out from behind the '!' (and then
        // again from behind its exists:/pattern:/range: prefix) on
        // every evaluation - once per armor layer per entity per
        // frame for a matching rule. Only a regex: body (the compile
        // cache key) and a plain raw: body (the SNBT parser's input)
        // are still copied, because those consumers keep the string.
        List<Object> values = new ArrayList<>();
        // Walk the path in place instead of splitting it into a segment
        // array (plus split's own list) on every condition evaluation -
        // once per armor layer per entity per frame for a matching rule.
        // The segments are exactly the split's, trailing empty segment
        // included ("display.Name." reads as the same literal empty-key
        // lookup an interior or leading empty segment already is,
        // instead of vanishing and landing as the genuine path).
        collect(nbt, path, 0, values);
        if (expected != null && hasExistsPrefix(expected, wantStart)) {
            // Presence, not value: exists:true matches when the path is
            // defined (for a * segment, when any element defines it),
            // exists:false when it is not. The refusal check above has
            // already limited the body to true/false (any case, like
            // the prefix: EXISTS:TRUE means exists:true, as CIT
            // type/hand/boolean values already accept any case).
            boolean present = !values.isEmpty();
            boolean wanted = asciiEqualsIgnoreCase("true", expected,
                    wantStart + "exists:".length(), expected.length());
            return negate != (present == wanted);
        }
        boolean any = false;
        for (Object value : values) {
            if (valueMatches(value, expected, wantStart,
                    parsedRaw == null ? null : parsedRaw[0])) {
                any = true;
                break;
            }
        }
        return negate != any;
    }

    /**
     * Collect the values at {@code path} from {@code pos} on. {@code pos}
     * is the start of the next segment, or {@code path.length() + 1} when
     * no segment remains; a segment runs to the next dot or the end of
     * the path, so a trailing dot yields one last empty segment and an
     * empty path is one empty segment, exactly as the split this
     * replaced segmented them.
     */
    private static void collect(Object node, String path, int pos, List<Object> out) {
        if (pos > path.length()) {
            if (node != null) {
                out.add(node);
            }
            return;
        }
        if (node == null) {
            return;
        }
        int dot = path.indexOf('.', pos);
        int end = dot < 0 ? path.length() : dot;
        int next = dot < 0 ? path.length() + 1 : dot + 1;
        if (node instanceof Map<?, ?> map) {
            // A compound lookup needs the segment as a key string, so
            // only this branch copies it out of the path.
            collect(map.get(path.substring(pos, end)), path, next, out);
        } else if (node instanceof List<?> list) {
            // List segments are scanned in place on their bounds
            // instead of copied out first: this walk runs once per
            // armor layer per entity per frame for a matching rule,
            // and count/*/index recognition needs no string.
            // The reserved list-size segment is recognised in any
            // case (COUNT means count), as the exists: form beside
            // it and CIT type/hand/boolean values already are. Only
            // a list reads it this way: a COUNT key on a compound
            // stays a literal key lookup above, and every other
            // path segment keeps its exact case.
            if (asciiEqualsIgnoreCase("count", path, pos, end)) {
                collect(list.size(), path, next, out);
            } else if (end - pos == 1 && path.charAt(pos) == '*') {
                for (Object element : list) {
                    collect(element, path, next, out);
                }
            } else {
                // Plain digits only: parseInt would also accept a
                // leading '+' (+0) and signed zero (-0) as the plain
                // index, even though the path grammar writes neither
                // and a non-numeric segment already matches nothing.
                int index = plainListIndex(path, pos, end);
                if (index >= 0 && index < list.size()) {
                    collect(list.get(index), path, next, out);
                }
            }
        }
    }

    /**
     * The plain-digit list index {@code path[start..end)} spells, or
     * -1 for an empty, non-digit or overflowing segment — exactly
     * where the copied segment's digit check plus
     * {@link Integer#parseInt} matched nothing. Leading zeros land
     * as the plain index, as parseInt ruled them.
     */
    private static int plainListIndex(String path, int start, int end) {
        if (start == end) {
            return -1;
        }
        int index = 0;
        for (int i = start; i < end; i++) {
            char c = path.charAt(i);
            if (c < '0' || c > '9' || index > (Integer.MAX_VALUE - (c - '0')) / 10) {
                return -1;
            }
            index = index * 10 + (c - '0');
        }
        return index;
    }

    /**
     * Why an {@code nbt.*} value cannot be matched exactly, or null when it can. The value
     * forms Facet implements are plain text, {@code pattern:}/{@code ipattern:},
     * {@code regex:}/{@code iregex:}, {@code range:}, {@code exists:} and
     * scalar/compound/list/typed-array {@code raw:}, each optionally negated with a
     * leading {@code !}; a {@code regex:}/{@code iregex:} must compile, a
     * {@code range:} must parse, an {@code exists:} body must be exactly
     * {@code true} or {@code false}, and a {@code raw:} body must be a
     * scalar, compound, list or typed-array SNBT value.
     */
    static String nbtValueRefusal(String expected) {
        return nbtValueRefusal(expected, null);
    }

    /**
     * Why a Random Entities {@code name.N} value cannot be matched, or
     * null when it can (#5862 slice 1a). The era grammar is the CIT
     * name form: exact text, {@code pattern:}/{@code ipattern:}
     * wildcards, {@code regex:}/{@code iregex:} (full match), each
     * optionally negated by a leading {@code !}. The numeric
     * {@code range:}, presence {@code exists:} and SNBT {@code raw:}
     * forms are not name forms, so a value carrying one of those
     * prefixes is plain exact text here, not a refusal. An empty
     * value (or a bare {@code !}) names nothing and refuses, and a
     * regex must compile.
     */
    static String nameValueRefusal(String expected) {
        if (expected == null || expected.isEmpty() || expected.equals("!")) {
            return "has no name to match";
        }
        int start = expected.startsWith("!") ? 1 : 0;
        if (hasPrefix(expected, start, "regex:")) {
            try {
                compileCachedFrom(expected, start + "regex:".length(), 0);
            } catch (PatternSyntaxException e) {
                return "has an invalid regex (" + e.getDescription() + ")";
            }
        }
        if (hasPrefix(expected, start, "iregex:")) {
            try {
                compileCachedFrom(expected, start + "iregex:".length(), 0);
            } catch (PatternSyntaxException e) {
                return "has an invalid regex (" + e.getDescription() + ")";
            }
        }
        return null;
    }

    /**
     * Whether a {@code name.N} value matches an entity's custom name
     * (#5862 slice 1a). {@code actual} is null for an unnamed entity:
     * a positive condition never matches it (so {@code name.1=Zombie}
     * does not match every zombie), while a negated condition does,
     * mirroring CIT negated-absent semantics. Formatting codes compare
     * raw and exact matching is case-sensitive; only the i-forms fold
     * case. Callers refuse {@link #nameValueRefusal} values at parse
     * time, so an uncompilable regex never reaches here.
     */
    static boolean nameMatches(String expected, String actual) {
        boolean negate = expected.startsWith("!");
        int start = negate ? 1 : 0;
        if (actual == null) {
            return negate;
        }
        boolean any;
        if (hasPrefix(expected, start, "regex:")) {
            any = compileCachedFrom(expected, start + "regex:".length(), 0)
                    .matcher(actual).matches();
        } else if (hasPrefix(expected, start, "iregex:")) {
            any = compileCachedFrom(expected, start + "iregex:".length(),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(actual).matches();
        } else if (hasPrefix(expected, start, "pattern:")) {
            any = globMatches(expected, start + "pattern:".length(), actual, false);
        } else if (hasPrefix(expected, start, "ipattern:")) {
            any = globMatches(expected, start + "ipattern:".length(), actual, true);
        } else {
            any = actual.length() == expected.length() - start
                    && expected.regionMatches(start, actual, 0, actual.length());
        }
        return negate != any;
    }

    /**
     * As above, additionally handing a plain {@code raw:} body's one
     * canonical SNBT parse back in {@code parsedRaw[0]} (when the
     * holder is non-null and the body is valid) so the matcher need
     * not parse the same body again per collected value.
     */
    private static String nbtValueRefusal(String expected, String[] parsedRaw) {
        if (expected == null) {
            return null;
        }
        int start = expected.startsWith("!") ? 1 : 0;
        if (hasPrefix(expected, start, "raw:")) {
            return rawRefusal(expected, start + "raw:".length(), parsedRaw);
        }
        // Unrolled instead of a fresh two-element form array per
        // evaluation; the forms cannot both prefix one value, so the
        // checks land exactly where the loop's did.
        if (hasPrefix(expected, start, "regex:")) {
            try {
                compileCachedFrom(expected, start + "regex:".length(), 0);
            } catch (PatternSyntaxException e) {
                return "invalid regex (" + e.getDescription() + ")";
            }
        }
        if (hasPrefix(expected, start, "iregex:")) {
            try {
                compileCachedFrom(expected, start + "iregex:".length(), 0);
            } catch (PatternSyntaxException e) {
                return "invalid regex (" + e.getDescription() + ")";
            }
        }
        if (hasPrefix(expected, start, "range:")
                && parseRange(expected, start + "range:".length(), expected.length()) == null) {
            return "invalid range (" + expected.substring(start + "range:".length()) + ")";
        }
        if (hasExistsPrefix(expected, start)) {
            int bodyStart = start + "exists:".length();
            if (!asciiEqualsIgnoreCase("true", expected, bodyStart, expected.length())
                    && !asciiEqualsIgnoreCase("false", expected, bodyStart, expected.length())) {
                return "invalid exists (" + expected.substring(bodyStart) + ")";
            }
        }
        return null;
    }

    /** Whether {@code s[start..]} carries the {@code exists:} prefix in any case. */
    private static boolean hasExistsPrefix(String s, int start) {
        return hasPrefix(s, start, "exists:");
    }

    /**
     * Whether {@code s} carries a value-form prefix in any ASCII case.
     * The prefixes are reserved spellings like {@code exists:}
     * (REGEX: means regex:, as CIT type/hand/boolean values
     * already accept any case); the body after the prefix and
     * plain values keep their exact case. ASCII-only:
     * {@code regionMatches(ignoreCase)} also folds Unicode case,
     * so a dotless-i or long-s spelling of a prefix installed as
     * that value form instead of staying a plain mistyped value.
     */
    private static boolean hasPrefix(String s, int start, String prefix) {
        if (s.length() - start < prefix.length()) {
            return false;
        }
        for (int i = 0; i < prefix.length(); i++) {
            if (asciiLower(prefix.charAt(i)) != asciiLower(s.charAt(start + i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * ASCII case-insensitive comparison only: {@code String.equalsIgnoreCase}
     * also folds Unicode case, so a long-s spelling of {@code false}
     * (or a dotless-i spelling of a value-form prefix, via
     * {@link #hasPrefix}) canonicalised to the known spelling instead
     * of refusing / staying plain like other mistyped values.
     */
    private static boolean asciiEqualsIgnoreCase(String expected, String value) {
        return asciiEqualsIgnoreCase(expected, value, 0, value.length());
    }

    /** As above, against {@code value[start..end)} in place, so a
     * caller holding segment bounds need not copy the segment out. */
    private static boolean asciiEqualsIgnoreCase(String expected, String value, int start, int end) {
        if (expected.length() != end - start) {
            return false;
        }
        for (int i = 0; i < expected.length(); i++) {
            if (asciiLower(expected.charAt(i)) != asciiLower(value.charAt(start + i))) {
                return false;
            }
        }
        return true;
    }

    private static char asciiLower(char c) {
        return c >= 'A' && c <= 'Z' ? (char) (c + ('a' - 'A')) : c;
    }

    /** ASCII-only lower-casing: {@code String.toLowerCase} also folds the Kelvin sign to {@code k}. */
    private static String asciiLower(String s) {
        StringBuilder out = null;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char lower = asciiLower(c);
            if (lower != c) {
                if (out == null) {
                    out = new StringBuilder(s.length()).append(s, 0, i);
                }
                out.append(lower);
            } else if (out != null) {
                out.append(c);
            }
        }
        return out == null ? s : out.toString();
    }

    private static boolean valueMatches(Object value, String want, int start,
            String parsedRaw) {
        if (value == null || want == null) {
            return false;
        }
        String actual = stringForm(value);
        if (hasPrefix(want, start, "regex:")) {
            return compileCachedFrom(want, start + "regex:".length(), 0)
                    .matcher(actual).matches();
        }
        if (hasPrefix(want, start, "iregex:")) {
            return compileCachedFrom(want, start + "iregex:".length(),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(actual).matches();
        }
        if (hasPrefix(want, start, "pattern:")) {
            return globMatches(want, start + "pattern:".length(), actual, false);
        }
        if (hasPrefix(want, start, "ipattern:")) {
            return globMatches(want, start + "ipattern:".length(), actual, true);
        }
        if (hasPrefix(want, start, "range:")) {
            return rangeMatches(value, want, start + "range:".length());
        }
        if (hasPrefix(want, start, "raw:")) {
            return rawMatches(value, want, start + "raw:".length(), parsedRaw);
        }
        return actual.length() == want.length() - start
                && want.regionMatches(start, actual, 0, actual.length());
    }

    /**
     * Why a {@code raw:} body cannot be matched exactly, or null when it
     * can. Scalar, compound and list SNBT: typed numbers ({@code 64s},
     * {@code 10.0f}), plain integers, {@code true}/{@code false}, quoted
     * or unquoted strings, and compounds/lists nesting them, optionally
     * behind a combinable {@code pattern:}/{@code regex:}/
     * {@code ipattern:}/{@code iregex:} prefix (OptiDocs: {@code raw:}
     * combines with the other prefixes). Typed-array bodies
     * ({@code [B;...]}, {@code [I;...]}, {@code [L;...]}) match the
     * flattened {@code byte[]}/{@code int[]}/{@code long[]} value
     * exactly, element type included: a byte array is not a list of
     * bytes, and an int array is not a byte array.
     */
    private static String rawRefusal(String body, int start, String[] parsedRaw) {
        // Unrolled instead of a fresh four-element prefix array per
        // evaluation; no two forms prefix one body, so each check
        // lands exactly where the loop's did. Only a regex inner form
        // is copied out, as the compile cache key.
        String regexForm = hasPrefix(body, start, "regex:") ? "regex:"
                : hasPrefix(body, start, "iregex:") ? "iregex:" : null;
        if (regexForm != null) {
            int innerStart = start + regexForm.length();
            try {
                compileCachedFrom(body, innerStart, 0);
            } catch (PatternSyntaxException e) {
                return "invalid regex (" + e.getDescription() + ")";
            }
            return innerStart == body.length()
                    ? "invalid raw (" + body.substring(start) + ")" : null;
        }
        if (hasPrefix(body, start, "pattern:")) {
            return start + "pattern:".length() == body.length()
                    ? "invalid raw (" + body.substring(start) + ")" : null;
        }
        if (hasPrefix(body, start, "ipattern:")) {
            return start + "ipattern:".length() == body.length()
                    ? "invalid raw (" + body.substring(start) + ")" : null;
        }
        if (hasPrefix(body, start, "range:") || hasExistsPrefix(body, start)) {
            return "raw:" + body.substring(start, body.indexOf(':', start) + 1)
                    + " values are not supported";
        }
        String rawBody = body.substring(start);
        String parsed = parseRawValue(rawBody);
        if (parsed != null && parsedRaw != null) {
            parsedRaw[0] = parsed;
        }
        return parsed == null ? "invalid raw (" + rawBody + ")" : null;
    }

    private static boolean rawMatches(Object value, String body, int start,
            String parsedRaw) {
        String raw = rawForm(value);
        if (raw == null) {
            return false;
        }
        if (hasPrefix(body, start, "pattern:")) {
            return globMatches(body, start + "pattern:".length(), raw, false);
        }
        if (hasPrefix(body, start, "ipattern:")) {
            return globMatches(body, start + "ipattern:".length(), raw, true);
        }
        if (hasPrefix(body, start, "regex:")) {
            return compileCachedFrom(body, start + "regex:".length(), 0)
                    .matcher(raw).matches();
        }
        if (hasPrefix(body, start, "iregex:")) {
            return compileCachedFrom(body, start + "iregex:".length(),
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE).matcher(raw).matches();
        }
        // The refusal check's parse of this same plain body, when the
        // caller handed it over; only a caller without one reparses.
        String want = parsedRaw != null ? parsedRaw
                : parseRawValue(body.substring(start));
        return want != null && want.equals(raw);
    }

    /**
     * Canonical SNBT form of a flattened tag value, or null for a value
     * with no exact form here. The type suffix is the point of
     * {@code raw:}: a short {@code 64s} is not the int {@code 64}, and a
     * float {@code 10.0f} is not the double {@code 10.0d}, even though
     * plain matching stringifies both alike. Compounds canonicalise
     * with keys sorted (SNBT compound equality is key-order
     * insensitive); lists keep their order.
     */
    private static String rawForm(Object value) {
        if (value instanceof Byte b) {
            return b + "b";
        }
        if (value instanceof Short s) {
            return s + "s";
        }
        if (value instanceof Integer i) {
            return i.toString();
        }
        if (value instanceof Long l) {
            return l + "L";
        }
        if (value instanceof Float f) {
            return Float.toString(f) + "f";
        }
        if (value instanceof Double d) {
            return Double.toString(d) + "d";
        }
        if (value instanceof String s) {
            return quoteRawString(s);
        }
        if (value instanceof byte[] bytes) {
            StringBuilder out = new StringBuilder("[B;");
            for (int i = 0; i < bytes.length; i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(bytes[i]).append('b');
            }
            return out.append(']').toString();
        }
        if (value instanceof int[] ints) {
            StringBuilder out = new StringBuilder("[I;");
            for (int i = 0; i < ints.length; i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(ints[i]);
            }
            return out.append(']').toString();
        }
        if (value instanceof long[] longs) {
            StringBuilder out = new StringBuilder("[L;");
            for (int i = 0; i < longs.length; i++) {
                if (i > 0) {
                    out.append(',');
                }
                out.append(longs[i]).append('L');
            }
            return out.append(']').toString();
        }
        if (value instanceof Map<?, ?> map) {
            List<String> keys = new ArrayList<>();
            for (Object key : map.keySet()) {
                if (!(key instanceof String name)) {
                    return null;
                }
                keys.add(name);
            }
            keys.sort(null);
            StringBuilder out = new StringBuilder("{");
            for (String key : keys) {
                String element = rawForm(map.get(key));
                if (element == null) {
                    return null;
                }
                if (out.length() > 1) {
                    out.append(',');
                }
                out.append(quoteRawString(key)).append(':').append(element);
            }
            return out.append('}').toString();
        }
        if (value instanceof List<?> list) {
            StringBuilder out = new StringBuilder("[");
            for (Object elementValue : list) {
                String element = rawForm(elementValue);
                if (element == null) {
                    return null;
                }
                if (out.length() > 1) {
                    out.append(',');
                }
                out.append(element);
            }
            return out.append(']').toString();
        }
        return null;
    }

    /**
     * Canonical form of a pack-written {@code raw:} body: a scalar, or
     * a compound/list/typed-array nesting scalars, compounds, lists
     * and typed arrays. Null when the body is not one exact SNBT
     * value (trailing text, unbalanced brackets, a garbled element,
     * or a typed-array element of the wrong type/range all refuse).
     */
    private static String parseRawValue(String body) {
        if (body == null || isAsciiBlank(body)) {
            return null;
        }
        int[] pos = {0};
        String value = parseRawElement(body, pos);
        skipRawSpace(body, pos);
        return value != null && pos[0] == body.length() ? value : null;
    }

    // ASCII whitespace only: Character.isWhitespace also skips
    // Unicode spaces and FS-GS-RS-US controls, which are not SNBT
    // whitespace, and String.trim also strips those controls.
    private static boolean isRawSpace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n'
                || c == '\u000B' || c == '\f';
    }

    private static void skipRawSpace(String body, int[] pos) {
        while (pos[0] < body.length() && isRawSpace(body.charAt(pos[0]))) {
            pos[0]++;
        }
    }

    // ASCII blank only: String.isBlank also reads Unicode spaces
    // and FS-GS-RS-US controls as absent, which are not properties
    // or SNBT whitespace.
    private static boolean isAsciiBlank(String text) {
        return isAsciiBlank(text, 0, text.length());
    }

    private static boolean isAsciiBlank(String text, int start, int end) {
        for (int i = start; i < end; i++) {
            if (!isRawSpace(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    private static String trimRawSpace(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isRawSpace(text.charAt(start))) {
            start++;
        }
        while (end > start && isRawSpace(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(start, end);
    }

    private static String parseRawElement(String body, int[] pos) {
        skipRawSpace(body, pos);
        if (pos[0] >= body.length()) {
            return null;
        }
        char c = body.charAt(pos[0]);
        if (c == '{') {
            return parseRawCompound(body, pos);
        }
        if (c == '[') {
            return parseRawList(body, pos);
        }
        if (c == '"' || c == '\'') {
            int start = pos[0];
            pos[0]++;
            while (pos[0] < body.length()) {
                char ch = body.charAt(pos[0]++);
                if (ch == '\\') {
                    pos[0]++;
                } else if (ch == c) {
                    return parseRawScalar(body.substring(start, pos[0]));
                }
            }
            return null;
        }
        int start = pos[0];
        while (pos[0] < body.length() && ",}]".indexOf(body.charAt(pos[0])) < 0) {
            pos[0]++;
        }
        return parseRawScalar(trimRawSpace(body.substring(start, pos[0])));
    }

    private static String parseRawCompound(String body, int[] pos) {
        pos[0]++; // {
        Map<String, String> entries = new java.util.TreeMap<>();
        skipRawSpace(body, pos);
        if (pos[0] < body.length() && body.charAt(pos[0]) == '}') {
            pos[0]++;
            return "{}";
        }
        while (true) {
            skipRawSpace(body, pos);
            String key = parseRawKey(body, pos);
            skipRawSpace(body, pos);
            if (key == null || pos[0] >= body.length() || body.charAt(pos[0]) != ':') {
                return null;
            }
            pos[0]++;
            String value = parseRawElement(body, pos);
            if (value == null) {
                return null;
            }
            entries.put(key, value);
            skipRawSpace(body, pos);
            if (pos[0] >= body.length()) {
                return null;
            }
            char next = body.charAt(pos[0]++);
            if (next == '}') {
                break;
            }
            if (next != ',') {
                return null;
            }
        }
        StringBuilder out = new StringBuilder("{");
        entries.forEach((key, value) -> {
            if (out.length() > 1) {
                out.append(',');
            }
            out.append(quoteRawString(key)).append(':').append(value);
        });
        return out.append('}').toString();
    }

    private static String parseRawKey(String body, int[] pos) {
        if (pos[0] >= body.length()) {
            return null;
        }
        char c = body.charAt(pos[0]);
        if (c == '"' || c == '\'') {
            String quoted = parseRawElement(body, pos);
            // parseRawElement canonicalised the quoted string; recover
            // the key text by unquoting that canonical form.
            return quoted == null ? null : parseRawString(quoted);
        }
        int start = pos[0];
        while (pos[0] < body.length() && body.charAt(pos[0]) != ':'
                && !isRawSpace(body.charAt(pos[0]))
                && ",}]".indexOf(body.charAt(pos[0])) < 0) {
            pos[0]++;
        }
        return isRawTokenShape(body, start, pos[0])
                ? body.substring(start, pos[0]) : null;
    }

    private static String parseRawList(String body, int[] pos) {
        pos[0]++; // [
        skipRawSpace(body, pos);
        if (pos[0] < body.length() && body.charAt(pos[0]) == ']') {
            pos[0]++;
            return "[]";
        }
        // Typed arrays ([B;/[I;/[L;) are their own SNBT type, not
        // lists: elements must be that type (the matching suffix or a
        // plain integer in range), anything else refuses.
        if (pos[0] + 1 < body.length()
                && "BILbil".indexOf(body.charAt(pos[0])) >= 0
                && body.charAt(pos[0] + 1) == ';') {
            char kind = Character.toUpperCase(body.charAt(pos[0]));
            pos[0] += 2;
            StringBuilder typed = new StringBuilder("[").append(kind).append(';');
            skipRawSpace(body, pos);
            if (pos[0] < body.length() && body.charAt(pos[0]) == ']') {
                pos[0]++;
                return typed.append(']').toString();
            }
            while (true) {
                skipRawSpace(body, pos);
                int start = pos[0];
                while (pos[0] < body.length() && ",}]".indexOf(body.charAt(pos[0])) < 0) {
                    pos[0]++;
                }
                String element = parseRawTypedElement(
                        trimRawSpace(body.substring(start, pos[0])), kind);
                if (element == null) {
                    return null;
                }
                if (typed.length() > 3) {
                    typed.append(',');
                }
                typed.append(element);
                skipRawSpace(body, pos);
                if (pos[0] >= body.length()) {
                    return null;
                }
                char next = body.charAt(pos[0]++);
                if (next == ']') {
                    break;
                }
                if (next != ',') {
                    return null;
                }
            }
            return typed.append(']').toString();
        }
        StringBuilder out = new StringBuilder("[");
        while (true) {
            String value = parseRawElement(body, pos);
            if (value == null) {
                return null;
            }
            if (out.length() > 1) {
                out.append(',');
            }
            out.append(value);
            skipRawSpace(body, pos);
            if (pos[0] >= body.length()) {
                return null;
            }
            char next = body.charAt(pos[0]++);
            if (next == ']') {
                break;
            }
            if (next != ',') {
                return null;
            }
        }
        return out.append(']').toString();
    }

    /**
     * Canonical form of one typed-array element, or null when it is not
     * that array's type: the matching suffix ({@code 1b} in
     * {@code [B;...]}, {@code 1L} in {@code [L;...]}) or a plain
     * integer in range; a wrong suffix, a decimal, or an out-of-range
     * value refuses instead of silently widening.
     */
    private static String parseRawTypedElement(String token, char kind) {
        // In-place scan of the fixed grammar ([+-]?\d+)([bBlL])?:
        // rawMatches reparses the pack-written body on every
        // evaluation, once per typed-array element. \d without
        // UNICODE_CHARACTER_CLASS is exactly [0-9], so non-ASCII
        // digits refuse here exactly as they refused the pattern;
        // the suffix set stays b/B/l/L only (an i/I suffix is not an
        // int suffix), folded by char against the kind. The magnitude
        // accumulates in the validation scan (#1822) instead of
        // copying the digits out and letting a parse call rescan them
        // (throwing on overflow): leading zeros contribute no
        // significant digit, so a long zero run still lands, and past
        // 19 significant digits the value is out of every kind's
        // range. An already-canonical element returns itself; only a
        // sign, leading zeros, signed zero, suffix case or a missing
        // suffix rebuilds. Nothing is cached, so nothing can drift or
        // need sync.
        int length = token.length();
        int i = 0;
        boolean negative = false;
        boolean plus = false;
        if (i < length && (token.charAt(i) == '+' || token.charAt(i) == '-')) {
            negative = token.charAt(i) == '-';
            plus = !negative;
            i++;
        }
        int digitStart = i;
        long magnitude = 0;
        int significant = 0;
        boolean overflow = false;
        while (i < length && token.charAt(i) >= '0' && token.charAt(i) <= '9') {
            int digit = token.charAt(i) - '0';
            if (significant > 0 || digit != 0) {
                significant++;
                if (significant <= 19) {
                    magnitude = magnitude * 10 + digit;
                } else {
                    overflow = true;
                }
            }
            i++;
        }
        if (i == digitStart) {
            return null;
        }
        int digitEnd = i;
        char suffix = 0;
        if (i < length) {
            suffix = token.charAt(i);
            if (i + 1 != length
                    || (suffix != 'b' && suffix != 'B'
                            && suffix != 'l' && suffix != 'L')) {
                return null;
            }
            char upper = suffix == 'b' ? 'B' : suffix == 'l' ? 'L' : suffix;
            if (upper != kind) {
                return null;
            }
        }
        if (overflow) {
            return null;
        }
        // Unsigned magnitude limit; Long.MIN_VALUE as unsigned is
        // 9223372036854775808, the negative long bound.
        long limit = switch (kind) {
            case 'B' -> negative ? 128L : 127L;
            case 'I' -> negative ? 2147483648L : 2147483647L;
            default -> negative ? Long.MIN_VALUE : Long.MAX_VALUE;
        };
        if (Long.compareUnsigned(magnitude, limit) > 0) {
            return null;
        }
        boolean canonical = !plus
                && (digitEnd - digitStart == 1
                        || token.charAt(digitStart) != '0')
                && !(negative && magnitude == 0)
                && (kind == 'B' ? suffix == 'b'
                        : kind == 'I' ? suffix == 0 : suffix == 'L');
        if (canonical) {
            return token;
        }
        long value = negative ? -magnitude : magnitude;
        return switch (kind) {
            case 'B' -> value + "b";
            case 'I' -> value + "";
            default -> value + "L";
        };
    }

    // The raw-scalar grammar
    // ([+-]?(?:\d+\.?\d*|\.\d+)(?:[eE][+-]?\d+)?)([bBsSlLfFdD])?
    // scanned in place on the body: rawMatches reparses the
    // pack-written body on every evaluation, once per scalar
    // element of a compound/list body, and the shared Pattern's
    // Matcher plus its two group substrings were allocated per
    // element. \d without UNICODE_CHARACTER_CLASS is ASCII digits
    // only, so a Unicode digit still falls through to the unquoted
    // token form, exactly as before. The alternatives cannot
    // backtrack into a different full match: an exponent marker
    // with no exponent digits, or a trailing character that is not
    // a type suffix, refuses the grammar whole. Returns the end of
    // the digits group (the body length, or one less when a suffix
    // follows), or -1 when the body is not this grammar.
    private static int rawScalarDigitsEnd(String body) {
        int length = body.length();
        int i = 0;
        if (i < length && (body.charAt(i) == '+' || body.charAt(i) == '-')) {
            i++;
        }
        int intStart = i;
        while (i < length && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
            i++;
        }
        boolean intDigits = i > intStart;
        boolean fracDigits = false;
        if (i < length && body.charAt(i) == '.') {
            i++;
            int fracStart = i;
            while (i < length && body.charAt(i) >= '0' && body.charAt(i) <= '9') {
                i++;
            }
            fracDigits = i > fracStart;
        }
        if (!intDigits && !fracDigits) {
            return -1;
        }
        if (i < length && (body.charAt(i) == 'e' || body.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < length && (body.charAt(j) == '+' || body.charAt(j) == '-')) {
                j++;
            }
            int expStart = j;
            while (j < length && body.charAt(j) >= '0' && body.charAt(j) <= '9') {
                j++;
            }
            if (j == expStart) {
                return -1;
            }
            i = j;
        }
        if (i == length) {
            return i;
        }
        if (i == length - 1) {
            char suffix = asciiLower(body.charAt(i));
            if (suffix == 'b' || suffix == 's' || suffix == 'l'
                    || suffix == 'f' || suffix == 'd') {
                return i;
            }
        }
        return -1;
    }

    /**
     * Canonical form of a pack-written {@code raw:} scalar body, or null
     * when it is not a scalar SNBT value this matcher can honour
     * exactly. Suffix case and a leading {@code +} normalise away;
     * {@code true}/{@code false} are the byte forms {@code 1b}/{@code 0b}.
     */
    private static String parseRawScalar(String body) {
        if (body == null || body.isEmpty()) {
            return null;
        }
        if (body.equals("true")) {
            return "1b";
        }
        if (body.equals("false")) {
            return "0b";
        }
        if (body.startsWith("\"") || body.startsWith("'")) {
            String s = parseRawString(body);
            return s == null ? null : quoteRawString(s);
        }
        int digitsEnd = rawScalarDigitsEnd(body);
        if (digitsEnd >= 0) {
            // No suffix: the body itself is the digits group, so no
            // copy at all. With a suffix, one substring for the
            // parse calls, which take whole strings.
            String digits = digitsEnd == body.length()
                    ? body : body.substring(0, digitsEnd);
            char suffix = digitsEnd == body.length()
                    ? 0 : asciiLower(body.charAt(digitsEnd));
            boolean decimal = digits.contains(".") || digits.contains("e") || digits.contains("E");
            try {
                return switch (suffix) {
                    case 'b' -> decimal ? null : Byte.parseByte(digits) + "b";
                    case 's' -> decimal ? null : Short.parseShort(digits) + "s";
                    case 'l' -> decimal ? null : Long.parseLong(digits) + "L";
                    case 'f' -> rawFloat(digits);
                    case 'd' -> rawDouble(digits);
                    default -> decimal
                            ? rawDouble(digits)
                            : Integer.parseInt(digits) + "";
                };
            } catch (NumberFormatException e) {
                return null;
            }
        }
        // Unquoted SNBT string token.
        return isRawTokenShape(body, 0, body.length()) ? quoteRawString(body) : null;
    }

    // An overflowing decimal (1e999f, 1e999, 1e999d) saturates to
    // Infinity in parseFloat/parseDouble, so distinct literals all
    // canonicalised to Infinityf/Infinityd and matched an infinite
    // tag. Integral overflow already refuses the rule whole
    // (raw:99999999999999999999), and non-finite values refuse in
    // the neighbouring CemJson/ProgramEnablement/Sky grammars, so a
    // non-finite raw scalar is not one exact SNBT value either.
    // Finite values, however large, canonicalise as before.
    private static String rawFloat(String digits) {
        float value = Float.parseFloat(digits);
        return Float.isFinite(value) ? Float.toString(value) + "f" : null;
    }

    private static String rawDouble(String digits) {
        double value = Double.parseDouble(digits);
        return Double.isFinite(value) ? Double.toString(value) + "d" : null;
    }

    private static String parseRawString(String body) {
        char quote = body.charAt(0);
        if (body.length() < 2 || body.charAt(body.length() - 1) != quote) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < body.length() - 1; i++) {
            char c = body.charAt(i);
            if (c == '\\') {
                if (++i >= body.length() - 1) {
                    return null;
                }
                c = body.charAt(i);
                if (c != quote && c != '\\') {
                    return null;
                }
            } else if (c == quote) {
                return null;
            }
            out.append(c);
        }
        return out.toString();
    }

    private static String quoteRawString(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    // The unquoted SNBT token shape [A-Za-z0-9._+-]+, scanned in
    // place on the caller's bounds: String.matches compiled that
    // regex on every raw key and unquoted raw token, and the key
    // scan also substringed before refusing. ASCII only, exactly
    // as the character class read: a Unicode letter or digit in
    // the token still refuses.
    private static boolean isRawTokenShape(String body, int start, int end) {
        if (start >= end) {
            return false;
        }
        for (int i = start; i < end; i++) {
            char c = body.charAt(i);
            if (!((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '+' || c == '-')) {
                return false;
            }
        }
        return true;
    }

    // The plain-integer range token shape -?\d+ on the caller's
    // bounds, scanned in place. \d without UNICODE_CHARACTER_CLASS
    // is ASCII digits only, so a Unicode digit token still falls
    // through to the range shape and refuses, exactly as before; a
    // leading + still refuses too.
    private static boolean isPlainIntegerToken(String spec, int start, int end) {
        int i = start < end && spec.charAt(start) == '-' ? start + 1 : start;
        if (i >= end) {
            return false;
        }
        for (; i < end; i++) {
            char c = spec.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /**
     * Parses a {@code range:} body: a space-delimited list of plain
     * integers and {@code X-Y} ranges, in any order (OptiDocs form).
     * A missing upper bound means 65535, negative bounds are
     * parenthesised ({@code (-9)-(-5)}), and a leading {@code -} alone
     * is a plain negative integer, not a range. Returns the
     * {@code [lo, hi]} pairs, or null when any token is malformed,
     * reversed, or out of {@code long} range, so the rule refuses at
     * parse instead of matching nothing silently.
     */
    static List<long[]> parseRange(String spec) {
        return spec == null ? null : parseRange(spec, 0, spec.length());
    }

    private static List<long[]> parseRange(String spec, int from, int to) {
        if (isAsciiBlank(spec, from, to)) {
            return null;
        }
        // Tokens and bounds scanned in place on the spec instead of
        // a trim copy, a regex split into a token array, and a
        // Matcher plus group substrings per range token:
        // rangeMatches reparses the body on every evaluation. The
        // token separator is exactly the old \s set (isRawSpace),
        // so maximal non-space runs are the split's tokens, and
        // the bound scan below is the old
        // (\(-\d+\)|\d+)-(\(-\d+\)|\d+)? shape read left to right;
        // the alternatives start with different characters, so no
        // backtracking case exists. Rulings are unchanged.
        List<long[]> ranges = new ArrayList<>();
        int length = to;
        int pos = from;
        while (pos < length) {
            while (pos < length && isRawSpace(spec.charAt(pos))) {
                pos++;
            }
            if (pos >= length) {
                break;
            }
            int start = pos;
            while (pos < length && !isRawSpace(spec.charAt(pos))) {
                pos++;
            }
            int end = pos;
            try {
                if (isPlainIntegerToken(spec, start, end)) {
                    if (isSignedZero(spec, start, end)) {
                        return null;
                    }
                    long value = parseLongSpan(spec, start, end);
                    ranges.add(new long[]{value, value});
                    continue;
                }
                int firstEnd = rangeBoundEnd(spec, start, end);
                if (firstEnd < 0 || firstEnd >= end
                        || spec.charAt(firstEnd) != '-') {
                    return null;
                }
                int secondStart = firstEnd + 1;
                long lo;
                long hi;
                if (secondStart == end) {
                    if (isSignedZero(spec, start, firstEnd)) {
                        return null;
                    }
                    lo = parseLongSpan(spec, start, firstEnd);
                    hi = 65535L;
                } else {
                    int secondEnd = rangeBoundEnd(spec, secondStart, end);
                    if (secondEnd != end
                            || isSignedZero(spec, start, firstEnd)
                            || isSignedZero(spec, secondStart, secondEnd)) {
                        return null;
                    }
                    lo = parseLongSpan(spec, start, firstEnd);
                    hi = parseLongSpan(spec, secondStart, secondEnd);
                }
                if (lo > hi) {
                    return null;
                }
                ranges.add(new long[]{lo, hi});
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return ranges.isEmpty() ? null : ranges;
    }

    /**
     * End index of one range bound at {@code start} — the old
     * {@code \(-\d+\)} or {@code \d+} alternative — or -1 when the
     * text there is neither. ASCII digits only, as {@code \d} read.
     */
    private static int rangeBoundEnd(String spec, int start, int end) {
        int i = start;
        if (i < end && spec.charAt(i) == '(') {
            i++;
            if (i >= end || spec.charAt(i) != '-') {
                return -1;
            }
            i++;
            int digits = i;
            while (i < end && spec.charAt(i) >= '0' && spec.charAt(i) <= '9') {
                i++;
            }
            if (i == digits || i >= end || spec.charAt(i) != ')') {
                return -1;
            }
            return i + 1;
        }
        while (i < end && spec.charAt(i) >= '0' && spec.charAt(i) <= '9') {
            i++;
        }
        return i == start ? -1 : i;
    }

    /**
     * A signed-zero bound ({@code -0} plain, {@code (-0)} parenthesised)
     * on the caller's bounds: {@code Long.parseLong} would land it as
     * plain {@code 0}, even though the grammar writes neither and
     * other garbled bounds already refuse the rule whole, mirroring
     * the signed-zero damage/weight/height spellings.
     */
    private static boolean isSignedZero(String spec, int start, int end) {
        int i = start < end && spec.charAt(start) == '(' ? start + 1 : start;
        int boundEnd = i > start ? end - 1 : end;
        if (boundEnd - i <= 1 || spec.charAt(i) != '-') {
            return false;
        }
        for (int j = i + 1; j < boundEnd; j++) {
            if (spec.charAt(j) != '0') {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code Long.parseLong} on a span the scans above already
     * proved is an optional parenthesised wrapper around an
     * optional {@code -} and ASCII digits, with the same overflow
     * refusal: accumulate negatively so {@code Long.MIN_VALUE}
     * parses and one past either end throws.
     */
    private static long parseLongSpan(String spec, int start, int end) {
        int i = start;
        int boundEnd = end;
        if (spec.charAt(i) == '(') {
            i++;
            boundEnd--;
        }
        boolean negative = spec.charAt(i) == '-';
        if (negative) {
            i++;
        }
        long limit = negative ? Long.MIN_VALUE : -Long.MAX_VALUE;
        long multmin = limit / 10;
        long result = 0;
        for (; i < boundEnd; i++) {
            int digit = spec.charAt(i) - '0';
            if (result < multmin) {
                throw new NumberFormatException("range bound overflow");
            }
            result *= 10;
            if (result < limit + digit) {
                throw new NumberFormatException("range bound overflow");
            }
            result -= digit;
        }
        return negative ? result : -result;
    }

    /**
     * An integral tag inside any {@code range:} pair. Float/double and
     * string tags never match: the form checks an integer value, and
     * truncating 5.9 to 5 would match more than the file says.
     */
    private static boolean rangeMatches(Object value, String spec, int start) {
        if (!(value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long)) {
            return false;
        }
        List<long[]> ranges = parseRange(spec, start, spec.length());
        if (ranges == null) {
            return false;
        }
        long actual = ((Number) value).longValue();
        for (long[] range : ranges) {
            if (actual >= range[0] && actual <= range[1]) {
                return true;
            }
        }
        return false;
    }

    private static String stringForm(Object value) {
        // Keep each numeric tag's own type: widening a float to double
        // stringifies 0.1f as 0.10000000149011612, and routing a long
        // through double loses digits above 2^53, so exact nbt.* values
        // written by a pack could never match. Integral tags compare
        // without a decimal point; float/double tags keep theirs.
        if (value instanceof Float f) {
            return Float.toString(f);
        }
        if (value instanceof Double d) {
            return Double.toString(d);
        }
        if (value instanceof Number number) {
            return Long.toString(number.longValue());
        }
        if (value instanceof byte[] || value instanceof int[]
                || value instanceof long[]) {
            // SNBT form, not the array identity string.
            return rawForm(value);
        }
        return String.valueOf(value);
    }

    static boolean globMatches(String glob, String value) {
        return globMatches(glob, 0, value, false);
    }

    /**
     * The last glob patterns built, in eight identity slots (four per
     * case form). A {@code pattern:}/{@code ipattern:} evaluation rebuilt
     * the glob's regex text character by character — a builder, a
     * {@code Pattern.quote} per literal character and a fresh key string
     * for the compile cache — on every call, even though the rule hands
     * over the same condition string instance every time and the compiled
     * pattern was already cached behind that rebuilt text. Identity plus
     * body offset plus case form pins the exact glob text and flags, so
     * a hit returns the pattern that text built; a different instance,
     * offset or form rebuilds exactly as before and replaces its slot.
     * Eight entries bound what is retained to eight rule condition
     * strings, and alternating rules land in their own slots instead of
     * evicting each other every call.
     */
    private record LastGlob(String source, int start, Pattern pattern) {
    }

    private static final AtomicReferenceArray<LastGlob> LAST_GLOBS =
            new AtomicReferenceArray<>(8);

    private static boolean globMatches(String glob, int start, String value,
                                       boolean caseInsensitive) {
        int slot = ((System.identityHashCode(glob) >>> 3) & 3)
                | (caseInsensitive ? 4 : 0);
        LastGlob last = LAST_GLOBS.get(slot);
        if (last != null && last.source() == glob && last.start() == start) {
            return last.pattern().matcher(value).matches();
        }
        // Scan the glob in place instead of copying it with toCharArray
        // on every pattern:/ipattern: evaluation: the regex built below
        // is character-for-character the one the copy produced.
        StringBuilder regex = new StringBuilder();
        for (int i = start; i < glob.length(); i++) {
            char c = glob.charAt(i);
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        // DOTALL: * and ? stand for any characters, including the
        // newline a lore/name string can carry; regex . alone stops
        // at line terminators and left multi-line values unmatchable.
        int flags = Pattern.DOTALL
                | (caseInsensitive ? Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE : 0);
        Pattern pattern = compileCached(regex.toString(), flags);
        LAST_GLOBS.set(slot, new LastGlob(glob, start, pattern));
        return pattern.matcher(value).matches();
    }
}
