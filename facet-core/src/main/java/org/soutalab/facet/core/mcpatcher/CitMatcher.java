package org.soutalab.facet.core.mcpatcher;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Live CIT matching (q-facet-v041-0045): decides whether a
 * {@link CitRule} applies to a live stack and which rule wins.
 *
 * <p>Semantics follow the OptiFine form where the two originals
 * differ, per the #429-7b decomp record (D6): {@code weight} is a
 * priority, not a random choice; damage percentages convert as
 * {@code (100 * damage) / maxDamage} truncated; {@code nbt.*}
 * conditions support the {@code !} negation and the
 * {@code regex:}/{@code pattern:} value forms. The MCPatcher
 * {@code damageMask} key is carried by {@link CitRule} and ANDed with
 * the stack damage before comparison (before the percent conversion
 * when {@code damagePercentage} is set).</p>
 */
public final class CitMatcher {

    private CitMatcher() {}

    /** Priority: weight descending, then source name ascending (stable, deterministic). */
    public static final Comparator<CitRule> PRIORITY =
            Comparator.comparingInt(CitRule::weight).reversed()
                    .thenComparing(r -> r.sourceName() == null ? "" : r.sourceName());

    /** The winning rule for a stack, or null when no rule of the wanted type matches. */
    public static CitRule resolve(List<CitRule> rules, CitRule.Type type, CitItemView stack) {
        List<CitRule> sorted = new ArrayList<>(rules);
        sorted.sort(PRIORITY);
        for (CitRule rule : sorted) {
            if (rule.type() == type && matches(rule, stack)) {
                return rule;
            }
        }
        return null;
    }

    public static boolean matches(CitRule rule, CitItemView stack) {
        return itemMatches(rule, stack)
                && damageMatches(rule, stack)
                && rule.stackMatches(stack.stackSize())
                && enchantmentsMatch(rule, stack)
                && nbtMatches(rule, stack);
    }

    private static boolean itemMatches(CitRule rule, CitItemView stack) {
        if (rule.items().isEmpty()) {
            return true;
        }
        String id = normalizeId(stack.itemId());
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
        String s = id.trim().toLowerCase(Locale.ROOT);
        int props = s.indexOf(":props");
        if (props > 0 && s.indexOf(':', props + 1) < 0) {
            // only strip when it is the CIT file-name suffix form name:props
            if (s.substring(0, props).indexOf(':') >= 0) {
                s = s.substring(0, props);
            }
        }
        return s.indexOf(':') >= 0 ? s : "minecraft:" + s;
    }

    private static boolean damageMatches(CitRule rule, CitItemView stack) {
        int damage = rule.damageMask() != 0 ? stack.damage() & rule.damageMask() : stack.damage();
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
     * lists by numeric index or {@code *} (any element). The value form
     * is an exact string match, {@code regex:<re>} (full match),
     * {@code pattern:<glob>} ({@code *}/{@code ?} wildcards), each
     * optionally negated by a leading {@code !} (OptiFine form, D6).
     */
    static boolean nbtConditionMatches(Map<String, Object> nbt, String path, String expected) {
        boolean negate = expected != null && expected.startsWith("!");
        String want = negate ? expected.substring(1) : expected;
        List<Object> values = new ArrayList<>();
        collect(nbt, path.split("\\."), 0, values);
        boolean any = false;
        for (Object value : values) {
            if (valueMatches(value, want)) {
                any = true;
                break;
            }
        }
        return negate != any;
    }

    private static void collect(Object node, String[] parts, int depth, List<Object> out) {
        if (node == null) {
            return;
        }
        if (depth == parts.length) {
            out.add(node);
            return;
        }
        String part = parts[depth];
        if (node instanceof Map<?, ?> map) {
            collect(map.get(part), parts, depth + 1, out);
        } else if (node instanceof List<?> list) {
            if (part.equals("*")) {
                for (Object element : list) {
                    collect(element, parts, depth + 1, out);
                }
            } else {
                try {
                    int index = Integer.parseInt(part);
                    if (index >= 0 && index < list.size()) {
                        collect(list.get(index), parts, depth + 1, out);
                    }
                } catch (NumberFormatException ignored) {
                    // a non-numeric segment on a list matches nothing
                }
            }
        }
    }

    private static boolean valueMatches(Object value, String want) {
        if (value == null || want == null) {
            return false;
        }
        String actual = stringForm(value);
        if (want.startsWith("regex:")) {
            return Pattern.compile(want.substring("regex:".length())).matcher(actual).matches();
        }
        if (want.startsWith("pattern:")) {
            return globMatches(want.substring("pattern:".length()), actual);
        }
        return actual.equals(want);
    }

    private static String stringForm(Object value) {
        if (value instanceof Number number) {
            // NBT integral values compare without a decimal point; others keep their plain form.
            double d = number.doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
            return Double.toString(d);
        }
        return String.valueOf(value);
    }

    static boolean globMatches(String glob, String value) {
        StringBuilder regex = new StringBuilder();
        for (char c : glob.toCharArray()) {
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        return Pattern.compile(regex.toString()).matcher(value).matches();
    }
}
