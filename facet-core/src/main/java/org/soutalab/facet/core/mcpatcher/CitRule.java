package org.soutalab.facet.core.mcpatcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
        String model,
        int damageMin,
        int damageMax,
        boolean damagePercent,
        int damageMask,
        int stackMin,
        int stackMax,
        List<Integer> enchantmentIds,
        List<Integer> enchantmentLevels,
        Map<String, String> nbt,
        int weight,
        String sourceName) {

    public enum Type {
        ITEM, ARMOR, ENCHANTMENT, ELYTRA, UNKNOWN;

        static Type parse(String s) {
            if (s == null) {
                return ITEM;
            }
            return switch (s.trim().toLowerCase(Locale.ROOT)) {
                case "item" -> ITEM;
                case "armor" -> ARMOR;
                case "enchantment" -> ENCHANTMENT;
                case "elytra" -> ELYTRA;
                default -> UNKNOWN;
            };
        }
    }

    public static CitRule parse(McPatcherProperties props, String sourceName) {
        Map<String, String> nbt = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (e.getKey().startsWith("nbt.") && !e.getValue().isEmpty()) {
                nbt.put(e.getKey().substring("nbt.".length()), e.getValue().get(e.getValue().size() - 1));
            }
        }
        int[] damage = range(props.get("damage"), 0, Integer.MAX_VALUE);
        int[] stack = range(props.get("stackSize"), 0, Integer.MAX_VALUE);
        return new CitRule(
                Type.parse(props.get("type")),
                props.tokens("items"),
                props.get("texture"),
                props.get("model"),
                damage[0], damage[1],
                props.getBoolean("damagePercentage", false),
                parseMask(props.get("damageMask")),
                stack[0], stack[1],
                ints(props.tokens("enchantmentIDs")),
                ints(props.tokens("enchantmentLevels")),
                Map.copyOf(nbt),
                props.getInt("weight", 0),
                sourceName);
    }

    /** {@code damageMask}: decimal or {@code 0x}-hex bit mask; 0 (absent/garbled) means no masking. */
    static int parseMask(String s) {
        if (s == null || s.isBlank()) {
            return 0;
        }
        String t = s.trim();
        try {
            return t.startsWith("0x") || t.startsWith("0X")
                    ? Integer.parseInt(t.substring(2), 16)
                    : Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** {@code a}, {@code a-b} or {@code a-} range grammar; null/garbled keeps the fallback span. */
    static int[] range(String s, int fallbackMin, int fallbackMax) {
        if (s == null || s.isBlank()) {
            return new int[]{fallbackMin, fallbackMax};
        }
        String t = s.trim();
        try {
            if (t.endsWith("-")) {
                return new int[]{Integer.parseInt(t.substring(0, t.length() - 1).trim()), fallbackMax};
            }
            int dash = t.indexOf('-', 1);
            if (dash > 0) {
                return new int[]{Integer.parseInt(t.substring(0, dash).trim()),
                        Integer.parseInt(t.substring(dash + 1).trim())};
            }
            int v = Integer.parseInt(t);
            return new int[]{v, v};
        } catch (NumberFormatException e) {
            return new int[]{fallbackMin, fallbackMax};
        }
    }

    private static List<Integer> ints(List<String> tokens) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        for (String t : tokens) {
            for (int v : TileRange.expand(List.of(t))) {
                if (v != TileRange.SKIP) {
                    out.add(v);
                }
            }
        }
        return List.copyOf(out);
    }

    public boolean damageMatches(int damage) {
        return damage >= damageMin && damage <= damageMax;
    }

    public boolean stackMatches(int stackSize) {
        return stackSize >= stackMin && stackSize <= stackMax;
    }
}
