package org.soutalab.facet.forge.light;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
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
    /*
     * The three override tables are primitive-valued (perf seat 91 under #1822): the
     * gather asks itemOverride for every carried stack of every in-range entity, every
     * frame, and the meta table's boxed get(meta) boxed the metadata on each ask once
     * any override was configured. Levels clamp to 0..15 at parse, so -1 is free to
     * mean absent as each table's default return value and a stored 0 stays the real
     * suppressing level it was. No consumer iterates these tables, so no order is owed.
     */
    /** Item-wide overrides by item key; the meta-specific entries live in {@link #itemMetaOverrides}. */
    private final Object2IntOpenHashMap<String> itemOverrides;
    /** Meta-specific overrides by item key, then metadata value. */
    private final LinkedHashMap<String, Int2IntOpenHashMap> itemMetaOverrides;
    private final Object2IntOpenHashMap<String> entityOverrides;

    private DynamicLightPolicy(Map<String, Integer> itemOverrides, Map<String, Integer> entityOverrides) {
        // Split the parsed item entries once, here, so the per-frame lookup
        // never builds the "key@meta" string the flat parsed form keys on:
        // the gather asks itemOverride for every carried stack of every
        // in-range entity, every frame, overrides configured or not.
        Object2IntOpenHashMap<String> wide = new Object2IntOpenHashMap<>();
        wide.defaultReturnValue(-1);
        LinkedHashMap<String, Int2IntOpenHashMap> byMeta = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : itemOverrides.entrySet()) {
            String key = entry.getKey();
            int at = key.lastIndexOf('@');
            if (at > 0) {
                try {
                    int meta = Integer.parseInt(key.substring(at + 1));
                    byMeta.computeIfAbsent(key.substring(0, at), item -> {
                                Int2IntOpenHashMap metas = new Int2IntOpenHashMap();
                                metas.defaultReturnValue(-1);
                                return metas;
                            })
                            .put(meta, entry.getValue().intValue());
                    continue;
                } catch (NumberFormatException notAMeta) {
                    // Not a meta suffix; fall through and keep the key whole.
                }
            }
            wide.put(key, entry.getValue().intValue());
        }
        this.itemOverrides = wide;
        this.itemMetaOverrides = byMeta;
        Object2IntOpenHashMap<String> entities = new Object2IntOpenHashMap<>();
        entities.defaultReturnValue(-1);
        for (Map.Entry<String, Integer> entry : entityOverrides.entrySet()) {
            entities.put(entry.getKey(), entry.getValue().intValue());
        }
        this.entityOverrides = entities;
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
                itemKey = asciiLower(itemKey);
                break;
            }
        }
        Int2IntOpenHashMap byMeta = this.itemMetaOverrides.get(itemKey);
        if (byMeta != null) {
            int specific = byMeta.get(meta);
            if (specific >= 0) {
                return specific;
            }
        }
        return this.itemOverrides.getInt(itemKey);
    }

    /** The override level for an entity registry name, or -1 when no entry names it. */
    public int entityOverride(String entityKey) {
        if (entityKey == null || this.entityOverrides.isEmpty()) {
            return -1;
        }
        return this.entityOverrides.getInt(asciiLower(entityKey));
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
        // Scan the entry's ASCII-whitespace bounds in place (perf seat 356
        // under #1822) instead of copying it through a trim, a key
        // substring and trim, and a level substring and trim: the stored
        // key is the only string a usable entry needs. The bounds skip
        // ASCII whitespace only (space/tab/CR/LF/VT/FF), the whitespace a
        // config entry can carry. {@code String.trim} also removes every
        // control at or below space, so a control-padded entry, key or
        // level would land as the canonical override; with the pad kept
        // inside the bounds, the entry is ignored like any other
        // malformed one.
        int start = 0;
        int end = entry.length();
        while (start < end && isAsciiWhitespace(entry.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(entry.charAt(end - 1))) {
            end--;
        }
        int equals = start < end ? entry.lastIndexOf('=', end - 1) : -1;
        if (equals <= start || equals == end - 1) {
            return;
        }
        int keyEnd = equals;
        while (keyEnd > start && isAsciiWhitespace(entry.charAt(keyEnd - 1))) {
            keyEnd--;
        }
        int levelStart = equals + 1;
        while (levelStart < end && isAsciiWhitespace(entry.charAt(levelStart))) {
            levelStart++;
        }
        Integer parsedLevel = parseCanonicalInt(entry, levelStart, end);
        if (parsedLevel == null) {
            return;
        }
        int level = parsedLevel;
        if (keyEnd == start || !contains(entry, start, keyEnd, ':')) {
            return;
        }
        if (item) {
            int at = lastIndexOf(entry, start, keyEnd, '@');
            if (at >= 0) {
                if (parseCanonicalInt(entry, at + 1, keyEnd) == null) {
                    return;
                }
                if (at == start) {
                    return;
                }
            }
        } else if (contains(entry, start, keyEnd, '@')) {
            return;
        }
        out.put(asciiLower(entry, start, keyEnd), Math.max(0, Math.min(MAX_LEVEL, level)));
    }

    private static boolean contains(String text, int start, int end, char wanted) {
        for (int i = start; i < end; i++) {
            if (text.charAt(i) == wanted) {
                return true;
            }
        }
        return false;
    }

    private static int lastIndexOf(String text, int start, int end, char wanted) {
        for (int i = end - 1; i >= start; i--) {
            if (text.charAt(i) == wanted) {
                return i;
            }
        }
        return -1;
    }

    /**
     * ASCII-only lowercasing for override names. Names are
     * case-insensitive in ASCII, but Unicode lowercasing also folds
     * the Kelvin sign (U+212A), so a kelvin spelling such as
     * {@code minecraft:dar\u212A_oak} landed as {@code minecraft:dark_oak}
     * and a kelvin entity lookup resolved as the plain name, instead of
     * staying a differing name like other Unicode spellings.
     */
    private static String asciiLower(String value) {
        StringBuilder lowered = null;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                if (lowered == null) {
                    lowered = new StringBuilder(value);
                }
                lowered.setCharAt(i, (char) (c + ('a' - 'A')));
            }
        }
        return lowered == null ? value : lowered.toString();
    }

    /** The stored key for the bounds: one substring, or one lowered copy when a capital is present. */
    private static String asciiLower(String value, int start, int end) {
        for (int i = start; i < end; i++) {
            char c = value.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                StringBuilder lowered = new StringBuilder(end - start);
                for (int j = start; j < end; j++) {
                    char ch = value.charAt(j);
                    lowered.append(ch >= 'A' && ch <= 'Z' ? (char) (ch + ('a' - 'A')) : ch);
                }
                return lowered.toString();
            }
        }
        return value.substring(start, end);
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u000b' || c == '\f';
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
    private static Integer parseCanonicalInt(String text, int start, int end) {
        if (start == end) {
            return null;
        }
        boolean negative = text.charAt(start) == '-';
        int digits = negative ? start + 1 : start;
        if (digits == end) {
            return null;
        }
        for (int i = digits; i < end; i++) {
            char c = text.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        if (end - digits > 1 && text.charAt(digits) == '0') {
            return null;
        }
        if (negative && text.charAt(digits) == '0') {
            return null;
        }
        // Accumulate negatively, as Integer.parseInt does, so the
        // Integer.MIN_VALUE spelling lands and one past either end is
        // the same overflow null the substring form returned.
        int limit = negative ? Integer.MIN_VALUE : -Integer.MAX_VALUE;
        int result = 0;
        for (int i = digits; i < end; i++) {
            int digit = text.charAt(i) - '0';
            if (result < limit / 10) {
                return null;
            }
            result *= 10;
            if (result < limit + digit) {
                return null;
            }
            result -= digit;
        }
        return negative ? result : -result;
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
        // NaN survives both clamps and would encode as NaN - not a tinted
        // marker at all, so the grid drops the whole source for one bad
        // channel. A non-finite red reads as 0, like a negative one.
        float clamped = Float.isNaN(red) ? 0.0f : Math.max(0.0f, Math.min(1.0f, red));
        return -2.0f - clamped;
    }

    /** Whether a packed record's red channel marks it as a tinted coloured source. */
    public static boolean isTintedRed(float red) {
        return red < -1.5f;
    }

    /** The level a tinted source of the given Lux radius carries: its radius, capped to the scale. */
    public static float tintedLevel(float radius) {
        // A NaN radius is no radius: level 0, not a NaN level the grid's
        // non-finite filter has to drop downstream.
        if (Float.isNaN(radius)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min((float) MAX_LEVEL, radius));
    }
}
