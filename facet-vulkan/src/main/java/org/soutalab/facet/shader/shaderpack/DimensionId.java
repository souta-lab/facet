package org.soutalab.facet.shader.shaderpack;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * The three vanilla dimensions, keyed the way modern shader packs name them.
 *
 * <p>Pack folders and dimension conditions use namespaced keys such as
 * {@code minecraft:the_nether}, while older content and other mods use a
 * mix of short names and the legacy numeric ids (0, -1, 1). This enum is
 * the single place that folds every accepted spelling onto the canonical
 * key; names that belong to custom dimensions pass through untouched.
 */
public enum DimensionId {
    OVERWORLD(0, "minecraft:overworld", "overworld"),
    NETHER(-1, "minecraft:the_nether", "nether", "the_nether", "minecraft:nether"),
    END(1, "minecraft:the_end", "the end", "the_end", "end", "minecraft:end");

    /** Fallback key shape for a numeric id with no vanilla dimension. */
    private static final String LEGACY_DIMENSION_PREFIX = "legacy:dimension_";

    /**
     * Every accepted spelling (canonical key and aliases), lower-cased.
     * Frozen at class load: the table is built once from the constants
     * above and only ever read after, so a stray write must not be able
     * to rebind a spelling (say {@code nether}) onto another dimension
     * for every later pack folder lookup.
     */
    private static final Map<String, DimensionId> BY_NAME = buildByName();
    private static final Map<Integer, DimensionId> BY_NUMERIC_ID = buildByNumericId();

    private static Map<String, DimensionId> buildByName() {
        Map<String, DimensionId> byName = new HashMap<>();
        for (DimensionId dimension : values()) {
            byName.put(dimension.canonicalId, dimension);
            for (String alias : dimension.aliases) {
                byName.put(alias.toLowerCase(Locale.ROOT), dimension);
            }
        }
        return Map.copyOf(byName);
    }

    private static Map<Integer, DimensionId> buildByNumericId() {
        Map<Integer, DimensionId> byNumericId = new HashMap<>();
        for (DimensionId dimension : values()) {
            byNumericId.put(dimension.numericId, dimension);
        }
        return Map.copyOf(byNumericId);
    }

    private final int numericId;
    private final String canonicalId;
    private final String[] aliases;

    DimensionId(int numericId, String canonicalId, String... aliases) {
        this.numericId = numericId;
        this.canonicalId = canonicalId;
        this.aliases = aliases;
    }

    /**
     * Folds a known vanilla spelling onto its canonical key. Matching is
     * whole-name and case-insensitive, so a custom dimension that merely
     * contains a vanilla word ("legend", "the_nether_realm") is returned
     * exactly as given.
     */
    public static String canonicalize(String dimensionName) {
        DimensionId match = lookup(dimensionName);
        return match == null ? dimensionName : match.canonicalId;
    }

    /**
     * As {@link #canonicalize(String)}, but a missing or blank name falls
     * back to the legacy numeric id: vanilla ids resolve to their
     * canonical key, anything else to a stable {@code legacy:dimension_N}
     * key so distinct custom dimensions never collapse onto each other.
     */
    public static String canonicalize(String dimensionName, int numericId) {
        // ASCII blank only: String.isBlank also reads Unicode
        // whitespace and the FS-GS-RS-US controls as blank, so a
        // control-only or em-space-only custom dimension name
        // collapsed onto the numeric fallback key (distinct such
        // names onto each other) instead of passing through
        // untouched like every other custom name.
        if (dimensionName != null && !isAsciiBlank(dimensionName)) {
            return canonicalize(dimensionName);
        }
        DimensionId match = BY_NUMERIC_ID.get(numericId);
        return match == null ? LEGACY_DIMENSION_PREFIX + numericId : match.canonicalId;
    }

    private static boolean isAsciiBlank(String name) {
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c != ' ' && c != '\t' && c != '\r' && c != '\n' && c != 0x0b && c != '\f') {
                return false;
            }
        }
        return true;
    }

    /** The vanilla dimension a name refers to, or empty for a custom one. */
    public static Optional<DimensionId> fromName(String dimensionName) {
        return Optional.ofNullable(lookup(dimensionName));
    }

    private static DimensionId lookup(String dimensionName) {
        Objects.requireNonNull(dimensionName, "dimensionName");
        // Every key in BY_NAME is already lower-case, so an exact hit is
        // the same entry the lower-cased lookup would return: vanilla
        // provider names ("overworld", "the_nether", "the_end") resolve
        // without the locale lower-case scan on every call.
        DimensionId exact = BY_NAME.get(dimensionName);
        if (exact != null) {
            return exact;
        }
        // This lookup runs at every world-pass head while a pack is
        // active, and a custom dimension's name misses the exact table
        // every time: it used to pay a lower-cased copy of the name on
        // every frame just to miss again. A name that is already plain
        // lower-case ASCII folds to itself, so the exact miss above
        // already proves no key matches and nothing is materialised.
        // Only a name carrying an upper-case or non-ASCII character
        // can fold onto a key, and it keeps the original
        // toLowerCase(Locale.ROOT) ruling whole (the Kelvin sign
        // still folds to k, dotted capital I to i plus a combining
        // dot), so mixed-case and Unicode spellings resolve exactly
        // as before.
        for (int i = 0; i < dimensionName.length(); i++) {
            char c = dimensionName.charAt(i);
            if (c > 0x7F || (c >= 'A' && c <= 'Z')) {
                return BY_NAME.get(dimensionName.toLowerCase(Locale.ROOT));
            }
        }
        return null;
    }

    /** This dimension's canonical shader-pack key. */
    public String getCanonicalId() {
        return canonicalId;
    }

    /** This dimension's legacy numeric id. */
    public int getNumericId() {
        return numericId;
    }
}
