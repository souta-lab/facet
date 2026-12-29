package org.soutalab.facet.core.mcpatcher;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Pure insertion-ordered cache for Random Entities texture resolution
 * (MCPatcher primary profile).
 *
 * <p>Entries are keyed by the {@code (texture, entityId)} pair itself,
 * probed through one reusable probe key, so a cache hit on the per-entity
 * per-frame resolve path builds no key string (and the caller needs no
 * {@code texture.toString()} to ask). A stored key is allocated once, when
 * its entry is first inserted; the probe is never stored. When the cache
 * exceeds {@link #DEFAULT_HIGH_WATER} (250) entries, oldest-inserted entries
 * are evicted in FIFO order down to {@link #DEFAULT_LOW_WATER} (200).
 * Callers synchronize externally if shared across threads (the probe makes
 * that requirement load-bearing, as it already was for the map).</p>
 */
public final class RandomEntityCache<K, V> {

    public static final int DEFAULT_HIGH_WATER = 250;
    public static final int DEFAULT_LOW_WATER = 200;

    /** Stored keys are never mutated; only the probe instance is rewritten. */
    private static final class Key<K> {
        private K texture;
        private int entityId;

        Key(K texture, int entityId) {
            this.texture = texture;
            this.entityId = entityId;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Key<?> that)) {
                return false;
            }
            return entityId == that.entityId && Objects.equals(texture, that.texture);
        }

        @Override
        public int hashCode() {
            return 31 * Objects.hashCode(texture) + entityId;
        }
    }

    private final int highWater;
    private final int lowWater;
    private final LinkedHashMap<Key<K>, V> entries;
    private final Key<K> probe = new Key<>(null, 0);

    public RandomEntityCache() {
        this(DEFAULT_HIGH_WATER, DEFAULT_LOW_WATER);
    }

    public RandomEntityCache(int highWater, int lowWater) {
        if (highWater < 1 || lowWater < 0 || lowWater > highWater) {
            throw new IllegalArgumentException(
                    "Invalid cache bounds: highWater=" + highWater + ", lowWater=" + lowWater);
        }
        this.highWater = highWater;
        this.lowWater = lowWater;
        this.entries = new LinkedHashMap<>(highWater + 16, 0.75f, false);
    }

    public V get(K texture, int entityId) {
        probe.texture = texture;
        probe.entityId = entityId;
        try {
            return entries.get(probe);
        } finally {
            // Do not retain the last-asked texture through the probe.
            probe.texture = null;
        }
    }

    public void put(K texture, int entityId, V value) {
        probe.texture = texture;
        probe.entityId = entityId;
        try {
            if (entries.containsKey(probe)) {
                // Replacing keeps the stored key (and its insertion order);
                // the probe itself is never put into the map.
                entries.put(probe, value);
            } else {
                entries.put(new Key<>(texture, entityId), value);
            }
        } finally {
            probe.texture = null;
        }
        if (entries.size() > highWater) {
            Iterator<Map.Entry<Key<K>, V>> it = entries.entrySet().iterator();
            while (entries.size() > lowWater && it.hasNext()) {
                it.next();
                it.remove();
            }
        }
    }

    /** Evicts all cached entries belonging to {@code entityId} (e.g. when an entity ID is recycled). */
    public void evictEntity(int entityId) {
        entries.keySet().removeIf(k -> k.entityId == entityId);
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }
}
