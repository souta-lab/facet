package org.soutalab.facet.impl.font;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded memo of the two text measurements the game repeats every frame (issue #429 section 11).
 * <p>
 * Vanilla answers two questions over and over for the same strings: how wide a string is
 * ({@code FontRenderer.getStringWidth}) and how a string wraps into a list of lines
 * ({@code FontRenderer.listFormattedStringToWidth}). Both walk the string character by character, both are
 * called by HUD, chat, tooltips, signs and every mod that draws text, and both are pure functions of the
 * string plus the font's current state. This cache stores the <em>vanilla answer</em> for a bounded number
 * of distinct inputs and serves it again for the same input.
 * <p>
 * <b>No formula is reimplemented here.</b> The mixin in {@code FontRendererMixin} stores the value the
 * vanilla body returned on a miss and, for a later identical call, cancels the vanilla body and returns the
 * stored value. A miss therefore costs exactly what the call cost before this cache existed; a hit skips the
 * walk. That shape is what keeps the cached answer correct by construction - there is no second width
 * formula to drift, no reimplementation to disagree with a resource pack's sheet.
 * <p>
 * <b>Invalidation is explicit, never time-based.</b> The answer depends on the font's {@code charWidth}/
 * {@code glyphWidth} tables (rebuilt on a resource reload) and on {@code unicodeFlag}; the mixin bumps
 * {@link #invalidate(String)} from both seats. One cache instance belongs to one {@code FontRenderer}, so
 * two renderers with different unicode settings can never serve each other's widths.
 * <p>
 * <b>Threads.</b> The cache is owned by the thread that created it (the client main thread for the game's
 * renderer) and bypasses itself entirely on any other thread: a caller that measures text from a worker
 * thread gets the vanilla body and no write, because a plain {@link LinkedHashMap} must not be shared with
 * one. The mixin's own call sites are render-thread only; the gate is insurance for mod callers.
 * <p>
 * Kill switch {@code -Dfacet.debug.probes=facet.textLayoutCache=false} (the probes switch, not a new direct
 * property: the direct {@code -Dfacet.*} surface is full).
 */
public final class FacetTextLayoutCache {

    /** Distinct {@code getStringWidth} inputs remembered. The working set of one scene is a few thousand. */
    public static final int DEFAULT_WIDTH_CAPACITY = 8192;

    /** Distinct wrap layouts remembered. A layout costs a list, so the cap is smaller than the width table's. */
    public static final int DEFAULT_WRAP_CAPACITY = 512;

    /**
     * Strings longer than this are measured but never stored: a long string is rarely repeated verbatim, and its
     * key would dominate the cache's footprint.
     */
    public static final int MAX_KEY_LENGTH = 512;

    /**
     * One wrap request: the string and the wrap width, the two inputs of {@code listFormattedStringToWidth}.
     * A class rather than a record so the single reusable {@link #wrapProbe} can be re-set per lookup; keys
     * actually stored in {@link #wraps} are never mutated after insertion. Equality and hashing are the
     * record's: text by value, width by value.
     */
    private static final class WrapKey {
        // Non-final only so the reusable probe can be re-set per lookup.
        private String text;
        private int width;

        WrapKey(String text, int width) {
            this.text = text;
            this.width = width;
        }

        /** Re-sets the reusable probe to one lookup's inputs; never called on a stored key. */
        WrapKey set(String text, int width) {
            this.text = text;
            this.width = width;
            return this;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof WrapKey)) {
                return false;
            }
            WrapKey that = (WrapKey) other;
            return this.width == that.width
                    && (this.text == null ? that.text == null : this.text.equals(that.text));
        }

        @Override
        public int hashCode() {
            return 31 * (31 + (this.text == null ? 0 : this.text.hashCode())) + this.width;
        }
    }

    private final Thread owner;
    private final int widthCapacity;
    private final int wrapCapacity;
    private final LinkedHashMap<String, Integer> widths;
    private final LinkedHashMap<WrapKey, List<String>> wraps;

    /**
     * Reusable lookup probe for {@link #wrap}: re-set to the call's inputs before the map lookup, so a hit
     * allocates no key at all (the wrap question is asked every frame by HUD, chat and tooltips). It is never
     * stored in {@link #wraps} - an insertion stores its own fresh {@link WrapKey}. Owner thread only, like
     * the rest of this cache; the same pattern as {@code SignTextCache}'s split probe.
     */
    private final WrapKey wrapProbe = new WrapKey(null, 0);

    private long widthHits;
    private long widthMisses;
    private long widthStores;
    private long wrapHits;
    private long wrapMisses;
    private long wrapStores;
    private long evictions;
    private long bypassed;
    private int generation = 1;
    private String lastInvalidation = "none";

    public FacetTextLayoutCache() {
        this(Thread.currentThread(), DEFAULT_WIDTH_CAPACITY, DEFAULT_WRAP_CAPACITY);
    }

    public FacetTextLayoutCache(Thread owner, int widthCapacity, int wrapCapacity) {
        this.owner = owner;
        this.widthCapacity = Math.max(1, widthCapacity);
        this.wrapCapacity = Math.max(1, wrapCapacity);
        // Access order: the eldest entry is the least recently used one, so eviction is one iterator step.
        this.widths = new LinkedHashMap<>(Math.min(this.widthCapacity * 2, 1 << 15) + 1, 0.75f, true);
        this.wraps = new LinkedHashMap<>(Math.min(this.wrapCapacity * 2, 4096) + 1, 0.75f, true);
    }

    /** {@return whether a lookup can be attempted at all: enabled, owned by this thread, usable input}. */
    private boolean servable(String text) {
        return text != null && text.length() <= MAX_KEY_LENGTH && Thread.currentThread() == owner;
    }

    /**
     * {@return the width vanilla returned for {@code text} the last time it was measured, or {@code null} when
     * this call must run the vanilla body}. A {@code null} result is a miss or a bypass, never a width.
     */
    public Integer width(String text) {
        if (!servable(text)) {
            bypassed++;
            return null;
        }
        Integer cached = widths.get(text);
        if (cached != null) {
            widthHits++;
            return cached;
        }
        widthMisses++;
        return null;
    }

    /** Stores the vanilla answer for {@code text}; the mixin calls this from the method's {@code RETURN}. */
    public void storeWidth(String text, int value) {
        if (!servable(text)) {
            return;
        }
        widths.put(text, value);
        widthStores++;
        if (widths.size() > widthCapacity) {
            var iterator = widths.keySet().iterator();
            iterator.next();
            iterator.remove();
            evictions++;
        }
    }

    /** {@return a copy of the wrapped lines for {@code text} at {@code width}, or {@code null} on a miss}. */
    public List<String> wrap(String text, int wrapWidth) {
        if (!servable(text)) {
            bypassed++;
            return null;
        }
        List<String> cached = wraps.get(wrapProbe.set(text, wrapWidth));
        if (cached != null) {
            wrapHits++;
            // The caller receives its own list: vanilla returns a fresh ArrayList and a mod that mutates the
            // returned list must not be able to corrupt the cache.
            return new ArrayList<>(cached);
        }
        wrapMisses++;
        return null;
    }

    /** Stores the vanilla answer for a wrap request; the mixin calls this from the method's {@code RETURN}. */
    @SuppressWarnings("unchecked")
    public void storeWrap(String text, int wrapWidth, List<?> lines) {
        if (!servable(text) || lines == null) {
            return;
        }
        wraps.put(new WrapKey(text, wrapWidth), List.copyOf((List<String>) lines));
        wrapStores++;
        if (wraps.size() > wrapCapacity) {
            var iterator = wraps.keySet().iterator();
            iterator.next();
            iterator.remove();
            evictions++;
        }
    }

    /**
     * Drops every entry because the answer's inputs changed (a resource reload rebuilt the width tables, or the
     * unicode flag was toggled). The generation lets a summary say which epoch a counter belongs to.
     */
    public void invalidate(String reason) {
        widths.clear();
        wraps.clear();
        generation++;
        lastInvalidation = reason == null ? "unknown" : reason;
    }

    public int generation() {
        return generation;
    }

    public int size() {
        return widths.size() + wraps.size();
    }

    public int widthEntries() {
        return widths.size();
    }

    public int wrapEntries() {
        return wraps.size();
    }

    public String lastInvalidation() {
        return lastInvalidation;
    }

    /** {@return map of cumulative counters, in a stable order, for the F3 line and for tests}. */
    public Map<String, Long> counters() {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("widthHits", widthHits);
        out.put("widthMisses", widthMisses);
        out.put("widthStores", widthStores);
        out.put("wrapHits", wrapHits);
        out.put("wrapMisses", wrapMisses);
        out.put("wrapStores", wrapStores);
        out.put("evictions", evictions);
        out.put("bypassed", bypassed);
        return Collections.unmodifiableMap(out);
    }

    /** {@return one line for diagnostics: hit rates and sizes, the shape the F3 overlay prints}. */
    public String summary() {
        long widthLookups = widthHits + widthMisses;
        long wrapLookups = wrapHits + wrapMisses;
        return "textLayoutCache gen=" + generation + " width=" + widths.size() + "/" + widthCapacity
                + " wrap=" + wraps.size() + "/" + wrapCapacity
                + " widthHit=" + percent(widthHits, widthLookups) + " wrapHit=" + percent(wrapHits, wrapLookups)
                + " evictions=" + evictions + " bypassed=" + bypassed
                + " invalidated=" + lastInvalidation;
    }

    private static String percent(long hits, long lookups) {
        return lookups == 0 ? "n/a" : (100L * hits / lookups) + "%";
    }
}
