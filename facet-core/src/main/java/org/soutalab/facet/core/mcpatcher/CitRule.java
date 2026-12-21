package org.soutalab.facet.core.mcpatcher;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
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
        Map<String, String> layerTextures = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (e.getKey().startsWith("nbt.") && !e.getValue().isEmpty()) {
                nbt.put(e.getKey().substring("nbt.".length()), e.getValue().get(e.getValue().size() - 1));
            }
            if (e.getKey().startsWith("texture.") && !e.getValue().isEmpty()
                    && layerKey(e.getKey().substring("texture.".length())) != null) {
                String value = e.getValue().get(e.getValue().size() - 1).trim();
                if (!value.isBlank()) {
                    layerTextures.put(e.getKey().substring("texture.".length())
                            .toLowerCase(Locale.ROOT), value);
                }
            }
        }
        String damageText = props.get("damage");
        boolean damagePercent = damageText != null && damageText.trim().endsWith("%");
        // damage=/stackSize= are lists in the era grammar (OptiFine template:
        // "List of damage values" / "List of stack sizes"), each token a value,
        // a closed range or an open a- form. Store the union as intervals;
        // damageMin/damageMax keep the hull for existing readers.
        List<IntRange> damageRanges = rangesOf(
                damagePercent ? stripPercent(damageText) : damageText, 0);
        List<IntRange> stackRanges = rangesOf(props.get("stackSize"), 0);
        int[] damage = hull(damageRanges);
        int[] stack = hull(stackRanges);
        return new CitRule(
                Type.parse(props.get("type")),
                props.tokens("items"),
                props.get("texture"),
                Map.copyOf(layerTextures),
                props.get("model"),
                damage[0], damage[1],
                damagePercent || props.getBoolean("damagePercentage", false),
                parseMask(props.get("damageMask")),
                stack[0], stack[1],
                damageRanges,
                stackRanges,
                enchantmentIds(props),
                levels(props.tokens("enchantmentLevels")),
                ranges(props.tokens("enchantmentIDs")),
                ranges(props.tokens("enchantmentLevels")),
                Map.copyOf(nbt),
                props.getInt("weight", 0),
                sourceName,
                enchantmentNameLevels(props));
    }


    /**
     * The layer seat a {@code texture.<name>} key names — {@code layer_1},
     * {@code layer_2}, {@code layer_1_overlay} or {@code layer_2_overlay} — or
     * null when the name is not a {@code <material>_layer_N[_overlay]} armor
     * sheet. The armor consumer asks by layer and overlay only, never by
     * material, so the seat is what a named sheet is keyed by downstream.
     */
    static String layerKey(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        for (String seat : List.of("layer_1_overlay", "layer_2_overlay", "layer_1", "layer_2")) {
            if (n.endsWith("_" + seat) && n.length() > seat.length() + 1
                    && n.substring(0, n.length() - seat.length() - 1)
                            .matches("[a-z0-9_.-]+")) {
                return seat;
            }
        }
        return null;
    }

    /** Valid named layer sheets by full {@code <material>_layer_N[_overlay]} name. */
    private static Map<String, String> layerTextures(McPatcherProperties props) {
        Map<String, String> sheets = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            if (e.getKey().startsWith("texture.") && !e.getValue().isEmpty()
                    && layerKey(e.getKey().substring("texture.".length())) != null) {
                String value = e.getValue().get(e.getValue().size() - 1).trim();
                if (!value.isBlank()) {
                    sheets.put(e.getKey().substring("texture.".length())
                            .toLowerCase(Locale.ROOT), value);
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
            if (!key.startsWith("texture.")) {
                continue;
            }
            String name = key.substring("texture.".length());
            String seat = layerKey(name);
            if (seat == null) {
                return key + "= is not supported (only texture.<material>_layer_1/2"
                        + "[_overlay] armor sheets are)";
            }
            if (e.getValue().isEmpty()
                    || e.getValue().get(e.getValue().size() - 1).isBlank()) {
                return key + "= has no sheet value";
            }
            String owner = seatOwner.putIfAbsent(seat, name.toLowerCase(Locale.ROOT));
            if (owner != null && !owner.equals(name.toLowerCase(Locale.ROOT))) {
                return key + "= and texture." + owner + "= both name the " + seat
                        + " sheet, and the armor consumer cannot tell materials apart";
            }
        }
        return null;
    }

    private static String stripPercent(String s) {
        String t = s.trim();
        return t.substring(0, t.length() - 1).trim();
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
     * Why this rule must not be used, or null when every property it carries is honored
     * exactly. Anything Facet cannot match exactly refuses the whole rule: a garbled
     * value must never widen the match to every item, and an unimplemented condition must
     * never be dropped. The scanner skips a refused rule and reports the reason.
     */
    public static String refusal(McPatcherProperties props) {
        Type type = Type.parse(props.get("type"));
        if (type != Type.ARMOR) {
            String declared = props.get("type") == null ? "item" : props.get("type").trim();
            return "type=" + declared + " is not supported (only type=armor is)";
        }
        if (props.tokens("items").isEmpty()) {
            return "items= is missing, so the rule would match every item";
        }
        String layerRefusal = layerTextureRefusal(props);
        if (layerRefusal != null) {
            return layerRefusal;
        }
        if ((props.get("texture") == null || props.get("texture").isBlank())
                && layerTextures(props).isEmpty()) {
            return "texture= is missing (and no texture.<material>_layer_1/2 sheet is named)";
        }
        String damage = props.get("damage");
        if (damage != null) {
            String d = damage.trim();
            boolean percentSuffix = d.endsWith("%");
            String body = percentSuffix ? stripPercent(d) : d;
            List<String> tokens = listTokens(body);
            // The percent form is a single value or range (damage=0-50%); a list
            // token carrying its own % has no era reading, so refuse it whole.
            if (tokens.isEmpty() || (percentSuffix && tokens.size() > 1)
                    || tokens.stream().anyMatch(token -> strictRange(token) == null)) {
                return "damage=" + d + " is not a value, range or list of them";
            }
            // No item has negative damage, and a percentage past 100 is never reached: such a
            // rule parses but can never match, so refuse it with the reason instead.
            for (String token : tokens) {
                if (outside(token, 0, Integer.MAX_VALUE)) {
                    return "damage=" + d + " is below 0, which no item has";
                }
                if ((percentSuffix || props.getBoolean("damagePercentage", false))
                        && outside(token, 0, 100)) {
                    return "damage=" + d + " is a percentage outside 0-100";
                }
            }
        }
        String stack = props.get("stackSize");
        if (stack != null) {
            List<String> tokens = listTokens(stack);
            if (tokens.isEmpty()
                    || tokens.stream().anyMatch(token -> strictRange(token) == null)) {
                return "stackSize=" + stack.trim() + " is not a value, range or list of them";
            }
            for (String token : tokens) {
                if (outside(token, 1, Integer.MAX_VALUE)) {
                    return "stackSize=" + stack.trim() + " is below 1, and no stack is empty";
                }
            }
        }
        String mask = props.get("damageMask");
        if (mask != null && mask.isBlank()) {
            // Present but empty parsed to a null mask (no masking), widening
            // the rule to every damage value instead of refusing whole.
            return "damageMask= has no value, so the rule would match unmasked damage";
        }
        if (mask != null && !validMask(mask)) {
            return "damageMask=" + mask.trim() + " is not a decimal or 0x hex number";
        }
        String weight = props.get("weight");
        if (weight != null && !validInt(weight)) {
            return "weight=" + weight.trim() + " is not a whole number";
        }
        String percentage = props.get("damagePercentage");
        if (percentage != null && !validBoolean(percentage)) {
            return "damagePercentage=" + percentage.trim() + " is not true or false";
        }
        if (props.contains("enchantments") && props.contains("enchantmentIDs")) {
            // enchantmentIDs is the legacy alias of enchantments=, not a second
            // condition; which list would win is undefined, so refuse whole.
            return "enchantments= and enchantmentIDs= are aliases; name the list once";
        }
        if (props.contains("enchantments")) {
            List<String> names = props.tokens("enchantments");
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
        if (props.contains("hand")) {
            // #2756 ruling, option 2: hand=any is the no-restriction it
            // grammatically is, accepted at the armor seat. main/off have no
            // honest reading for worn armor and keep refusing whole, naming
            // the value, until the item seat gives them meaning.
            String hand = props.get("hand") == null ? "" : props.get("hand").trim();
            if (!hand.equalsIgnoreCase("any")) {
                return "hand=" + hand + " is not supported (only hand=any is, "
                        + "until the item seat exists)";
            }
        }
        if (props.contains("model")) {
            // #2770 ruling, option 1: model= refuses by name until the item
            // seat exists. Installing the texture with the model silently
            // dropped half-parses the rule; support lands with type=item
            // (#2765) phase 2 and this refusal is lifted in that change.
            return "model= is not supported (custom item models land with the "
                    + "type=item seat)";
        }
        if (props.contains("enchantmentIDs") && props.tokens("enchantmentIDs").isEmpty()) {
            // Present but empty left no id condition, so the rule matched
            // unenchanted items; the enchantments= alias already refused this.
            return "enchantmentIDs= has no ids, so the rule would match unenchanted items";
        }
        if (props.contains("enchantmentLevels") && props.tokens("enchantmentLevels").isEmpty()) {
            return "enchantmentLevels= has no levels, so the rule would match any level";
        }
        for (String token : props.tokens("enchantmentIDs")) {
            if (vanillaEnchantmentId(token) != null
                    || moddedEnchantmentName(token) != null) {
                // The era template allows names here too:
                // enchantmentIDs=flame minecraft:fire_aspect.
                continue;
            }
            if (strictRange(token) == null || token.trim().endsWith("-")) {
                return "enchantmentIDs token " + token + " is not a number, range or"
                        + " vanilla enchantment name";
            }
            if (outside(token, 0, Integer.MAX_VALUE)) {
                return "enchantmentIDs token " + token + " is below 0, and no enchantment has a negative id";
            }
        }
        for (String token : props.tokens("enchantmentLevels")) {
            if (strictRange(token) == null) {
                return "enchantmentLevels token " + token + " is not a number or range";
            }
            if (outside(token, 1, Integer.MAX_VALUE)) {
                return "enchantmentLevels token " + token + " is below 1, and no enchantment has a level under 1";
            }
        }
        for (Map.Entry<String, List<String>> e : props.asMap().entrySet()) {
            String key = e.getKey();
            if (key.startsWith("components.")) {
                return key + " is not supported";
            }
            if (key.startsWith("nbt.")) {
                // A blank path or value used to be dropped or stored as "", which
                // installs the rule for every item (or negates to match everything).
                // Matching a true empty string is a separate feature, so refuse it.
                if (key.substring("nbt.".length()).isBlank()) {
                    return key + ": nbt condition has no path";
                }
                if (e.getValue().isEmpty() || e.getValue().get(e.getValue().size() - 1).isBlank()) {
                    return key + ": nbt condition has no value";
                }
                String reason = CitMatcher.nbtValueRefusal(e.getValue().get(e.getValue().size() - 1));
                if (reason != null) {
                    return key + ": " + reason;
                }
            } else if (key.startsWith("texture.")
                    && layerKey(key.substring("texture.".length())) != null) {
                // Named armor layer sheet, validated by layerTextureRefusal above.
            } else if (METADATA_KEYS.contains(key)) {
                // Pack-author metadata (#2755): no matching condition, ignored.
            } else if (!SUPPORTED_KEYS.contains(key)) {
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

    private static boolean validMask(String s) {
        String t = s.trim();
        try {
            if (t.startsWith("0x") || t.startsWith("0X")) {
                // A 32-bit mask: 0xFFFFFFFF keeps every bit, so parse it unsigned.
                Integer.parseUnsignedInt(t.substring(2), 16);
            } else {
                Integer.parseInt(t);
            }
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean validInt(String s) {
        try {
            Integer.parseInt(s.trim());
            return true;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean validBoolean(String s) {
        return switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "true", "on", "yes", "false", "off", "no" -> true;
            default -> false;
        };
    }

    /**
     * {@code damageMask}: decimal or {@code 0x}-hex bit mask. Null (absent/garbled)
     * means no masking; an explicit {@code damageMask=0} is a real mask that ANDs
     * every damage value to 0, so presence is carried separately from the value.
     */
    static Integer parseMask(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        try {
            return t.startsWith("0x") || t.startsWith("0X")
                    ? Integer.parseUnsignedInt(t.substring(2), 16)
                    : Integer.parseInt(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** {@code a}, {@code a-b} or {@code a-} range grammar; null/garbled keeps the fallback span. */
    static int[] range(String s, int fallbackMin, int fallbackMax) {
        if (s == null || s.isBlank()) {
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
        String t = s.trim();
        try {
            if (t.endsWith("-")) {
                return new int[]{Integer.parseInt(t.substring(0, t.length() - 1).trim()), Integer.MIN_VALUE};
            }
            int dash = t.indexOf('-', 1);
            if (dash > 0) {
                return new int[]{Integer.parseInt(t.substring(0, dash).trim()),
                        Integer.parseInt(t.substring(dash + 1).trim())};
            }
            int v = Integer.parseInt(t);
            return new int[]{v, v};
        } catch (NumberFormatException e) {
            return null;
        }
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
            Map.entry("mending", 70), Map.entry("vanishing_curse", 71));

    /** The fixed vanilla id a name token names (short or {@code minecraft:}-full), or null. */
    private static Integer vanillaEnchantmentId(String token) {
        String name = token.trim().toLowerCase(Locale.ROOT);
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
        String name = token.trim().toLowerCase(Locale.ROOT);
        int colon = name.indexOf(':');
        if (colon <= 0 || colon != name.lastIndexOf(':')) {
            return null;
        }
        String namespace = name.substring(0, colon);
        String path = name.substring(colon + 1);
        if (namespace.equals("minecraft")
                || !namespace.matches("[a-z0-9_.-]+")
                || !path.matches("[a-z0-9_./-]+")) {
            return null;
        }
        return name;
    }

    /**
     * The modded-name enchantment conditions as registry name to minimum
     * level, from {@code enchantments=} or its legacy alias. The level
     * token at the same list position is the threshold (a range token
     * thresholds at its low end; the level intervals still apply on top
     * in the matcher); no paired token means any level. A repeated name
     * keeps the highest threshold.
     */
    private static Map<String, Integer> enchantmentNameLevels(McPatcherProperties props) {
        List<String> tokens = props.contains("enchantments")
                ? props.tokens("enchantments") : props.tokens("enchantmentIDs");
        List<String> levelTokens = props.tokens("enchantmentLevels");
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
        return Map.copyOf(out);
    }

    /**
     * The enchantment condition as ids, in list order (levels pair by
     * position): {@code enchantments=} names, or its legacy alias
     * {@code enchantmentIDs=} with numeric, range and name tokens mixed.
     */
    private static List<Integer> enchantmentIds(McPatcherProperties props) {
        java.util.ArrayList<Integer> out = new java.util.ArrayList<>();
        List<String> tokens = props.contains("enchantments")
                ? props.tokens("enchantments") : props.tokens("enchantmentIDs");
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
        if (s == null || s.isBlank()) {
            return List.of();
        }
        return List.of(s.trim().split("\\s+"));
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
            out.add(new IntRange(parsed[0],
                    parsed[1] == Integer.MIN_VALUE ? Integer.MAX_VALUE : parsed[1]));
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
