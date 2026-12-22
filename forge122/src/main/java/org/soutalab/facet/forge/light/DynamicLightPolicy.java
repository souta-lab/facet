package org.soutalab.facet.forge.light;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The pure decision half of issue #1752 group 3: which dynamic-light source
 * categories are switched on, and the modpack light-level overrides parsed
 * from the config lists. Kept free of game types so the parsing and the
 * category rules are unit-testable; {@code MinecraftDynamicLightService}
 * supplies the game-side facts (entity kind, registry names, stack identity)
 * and asks this class what they are worth.
 * <p>
 * Override entry forms (one string per entry, whitespace around the parts is
 * ignored, names are case-insensitive):
 * <ul>
 *   <li>item: {@code modid:item=level} or {@code modid:item@meta=level}</li>
 *   <li>entity: {@code modid:entity=level}</li>
 * </ul>
 * Levels clamp to vanilla's 0..15 scale; 0 is a real value (it suppresses a
 * source that would otherwise glow), not an absence. Malformed entries are
 * ignored rather than failing the gather: a modpack typo must never be the
 * reason a frame dies. A later entry for the same key wins over an earlier
 * one, matching how a pack author reads a list top to bottom.
 */
public final class DynamicLightPolicy {

    /** The source categories group 3 gives separate toggles (underwater torches were declined). */
    public enum Category {
        OWN_HAND,
        OTHER_PLAYERS,
        DROPPED_ITEMS,
        MOBS,
        BURNING
    }

    /** Vanilla's light scale; every override level clamps into it. */
    public static final int MAX_LEVEL = 15;

    private final boolean[] categoryEnabled = new boolean[Category.values().length];
    /** Item-wide overrides by item key; the meta-specific entries live in {@link #itemMetaOverrides}. */
    private final Map<String, Integer> itemOverrides;
    /** Meta-specific overrides by item key, then metadata value. */
    private final Map<String, Map<Integer, Integer>> itemMetaOverrides;
    private final Map<String, Integer> entityOverrides;

    private DynamicLightPolicy(Map<String, Integer> itemOverrides, Map<String, Integer> entityOverrides) {
        // Split the parsed item entries once, here, so the per-frame lookup
        // never builds the "key@meta" string the flat parsed form keys on:
        // the gather asks itemOverride for every carried stack of every
        // in-range entity, every frame, overrides configured or not.
        Map<String, Integer> wide = new LinkedHashMap<>();
        Map<String, Map<Integer, Integer>> byMeta = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : itemOverrides.entrySet()) {
            String key = entry.getKey();
            int at = key.lastIndexOf('@');
            if (at > 0) {
                try {
                    int meta = Integer.parseInt(key.substring(at + 1));
                    byMeta.computeIfAbsent(key.substring(0, at), item -> new LinkedHashMap<>())
                            .put(meta, entry.getValue());
                    continue;
                } catch (NumberFormatException notAMeta) {
                    // Not a meta suffix; fall through and keep the key whole.
                }
            }
            wide.put(key, entry.getValue());
        }
        this.itemOverrides = wide;
        this.itemMetaOverrides = byMeta;
        this.entityOverrides = entityOverrides;
    }

    /** A policy with every category on and no overrides: the pre-group-3 gather. */
    public static DynamicLightPolicy allEnabled() {
        DynamicLightPolicy policy = new DynamicLightPolicy(
                Collections.emptyMap(), Collections.emptyMap());
        for (Category category : Category.values()) {
            policy.categoryEnabled[category.ordinal()] = true;
        }
        return policy;
    }

    /**
     * Builds a policy from the lighting settings' raw values: the five category
     * toggles and the two override lists as stored in the config file.
     */
    public static DynamicLightPolicy of(boolean ownHand, boolean otherPlayers, boolean droppedItems,
                                        boolean mobs, boolean burning,
                                        List<String> itemOverrideEntries,
                                        List<String> entityOverrideEntries) {
        DynamicLightPolicy policy = new DynamicLightPolicy(
                parseItemOverrides(itemOverrideEntries), parseEntityOverrides(entityOverrideEntries));
        policy.categoryEnabled[Category.OWN_HAND.ordinal()] = ownHand;
        policy.categoryEnabled[Category.OTHER_PLAYERS.ordinal()] = otherPlayers;
        policy.categoryEnabled[Category.DROPPED_ITEMS.ordinal()] = droppedItems;
        policy.categoryEnabled[Category.MOBS.ordinal()] = mobs;
        policy.categoryEnabled[Category.BURNING.ordinal()] = burning;
        return policy;
    }

    public boolean isEnabled(Category category) {
        return this.categoryEnabled[category.ordinal()];
    }

    /**
     * The override level for an item key ({@code modid:item} or
     * {@code modid:item@meta}), or -1 when no entry names it. A meta-specific
     * entry wins over the item-wide one.
     */
    public int itemOverride(String itemKey, int meta) {
        if (itemKey == null
                || (this.itemOverrides.isEmpty() && this.itemMetaOverrides.isEmpty())) {
            return -1;
        }
        // Names are case-insensitive and parse stored them lowercased, so
        // the lookup lowercases too - but only when the key actually
        // carries an uppercase letter: registry names arrive lowercase
        // and the gather asks this per carried stack per frame, so the
        // common path must stay allocation-free.
        for (int i = 0; i < itemKey.length(); i++) {
            char c = itemKey.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                itemKey = itemKey.toLowerCase(Locale.ROOT);
                break;
            }
        }
        Map<Integer, Integer> byMeta = this.itemMetaOverrides.get(itemKey);
        if (byMeta != null) {
            Integer specific = byMeta.get(meta);
            if (specific != null) {
                return specific;
            }
        }
        Integer general = this.itemOverrides.get(itemKey);
        return general == null ? -1 : general;
    }

    /** The override level for an entity registry name, or -1 when no entry names it. */
    public int entityOverride(String entityKey) {
        if (entityKey == null || this.entityOverrides.isEmpty()) {
            return -1;
        }
        Integer level = this.entityOverrides.get(entityKey.toLowerCase(Locale.ROOT));
        return level == null ? -1 : level;
    }

    /** How many usable item entries a list carries (diagnostics and tests). */
    public static Map<String, Integer> parseItemOverrides(List<String> entries) {
        Map<String, Integer> parsed = new LinkedHashMap<>();
        if (entries == null) {
            return parsed;
        }
        for (String entry : entries) {
            parseEntry(entry, true, parsed);
        }
        return parsed;
    }

    /** How many usable entity entries a list carries (diagnostics and tests). */
    public static Map<String, Integer> parseEntityOverrides(List<String> entries) {
        Map<String, Integer> parsed = new LinkedHashMap<>();
        if (entries == null) {
            return parsed;
        }
        for (String entry : entries) {
            parseEntry(entry, false, parsed);
        }
        return parsed;
    }

    private static void parseEntry(String entry, boolean item, Map<String, Integer> out) {
        if (entry == null) {
            return;
        }
        String trimmed = entry.trim();
        int equals = trimmed.lastIndexOf('=');
        if (equals <= 0 || equals == trimmed.length() - 1) {
            return;
        }
        String key = trimmed.substring(0, equals).trim().toLowerCase(Locale.ROOT);
        String levelText = trimmed.substring(equals + 1).trim();
        Integer parsedLevel = parseCanonicalInt(levelText);
        if (parsedLevel == null) {
            return;
        }
        int level = parsedLevel;
        if (key.isEmpty() || key.indexOf(':') < 0) {
            return;
        }
        if (item) {
            int at = key.lastIndexOf('@');
            if (at >= 0) {
                String metaText = key.substring(at + 1);
                if (parseCanonicalInt(metaText) == null) {
                    return;
                }
                if (at == 0) {
                    return;
                }
            }
        } else if (key.indexOf('@') >= 0) {
            return;
        }
        out.put(key, Math.max(0, Math.min(MAX_LEVEL, level)));
    }

    /**
     * The canonical decimal integer of a level/meta, or null. Only the
     * plain spelling lands: Integer.parseInt also accepts plus-signed,
     * leading-zero and Unicode/fullwidth-digit forms, so
     * {@code minecraft:torch@01=+5} silently aliased the canonical
     * {@code @1} entry and overwrote it by list order - a garbled entry
     * must be ignored like any other malformed one, never land as a
     * different entry. A leading minus stays (levels clamp, metas may be
     * negative), but signed zero is not a canonical spelling either.
     */
    private static Integer parseCanonicalInt(String text) {
        if (text.isEmpty()) {
            return null;
        }
        int start = text.charAt(0) == '-' ? 1 : 0;
        if (start == text.length()) {
            return null;
        }
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        if (text.length() - start > 1 && text.charAt(start) == '0') {
            return null;
        }
        if (start == 1 && text.charAt(1) == '0') {
            return null;
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException overflow) {
            return null;
        }
    }

    /**
     * The tinted coloured-light encoding of issue #1752 group 4, shared by the
     * Lux feed (which encodes) and pinned against the terrain shader (which
     * decodes): a tinted record carries its red channel as
     * {@code -2 - red}, so it can never collide with a Minecraft source
     * (red exactly -1) or an added coloured source (red &gt;= 0), and the
     * shader recovers the channel as {@code -red - 2}. The record's radius
     * becomes its level on the 0..15 scale, so brightness follows the torch
     * rule (level minus distance, brightest wins) and only the colour comes
     * from the source.
     */
    public static float encodeTintedRed(float red) {
        float clamped = Math.max(0.0f, Math.min(1.0f, red));
        return -2.0f - clamped;
    }

    /** Whether a packed record's red channel marks it as a tinted coloured source. */
    public static boolean isTintedRed(float red) {
        return red < -1.5f;
    }

    /** The level a tinted source of the given Lux radius carries: its radius, capped to the scale. */
    public static float tintedLevel(float radius) {
        return Math.max(0.0f, Math.min((float) MAX_LEVEL, radius));
    }
}
