package org.soutalab.facet.impl.render.producer;

import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiUtilRenderComponents;
import net.minecraft.util.text.ITextComponent;

import java.util.List;
import java.util.Map;
import java.util.IdentityHashMap;

/**
 * The sign renderer's per-line text work, kept between frames.
 * <p>
 * Measured need (warm JFR, AMD, Xaero instance): {@code TileEntitySignRenderer.render} re-split every line to the sign's
 * width ({@code GuiUtilRenderComponents.splitText}, which measures each character) and rebuilt its formatted string
 * ({@code getFormattedText}, an iterator walk over the component tree) on every frame - about a quarter of the signs'
 * cost, for text that only changes when the sign's components are replaced.
 * <p>
 * The formatted string depends only on the component, so it is cached by component alone. A split depends on more:
 * the component, the width it was split to, the font (whose character widths do the measuring), and the two flags
 * {@code splitText} forwards to its line breaking - so the split cache is keyed by all five (ledger R-244: keyed by
 * the component alone, a split computed for one width was answered for every other width). The cache is still dropped
 * when the font reloads, because a reload changes one font instance's widths in place, which no key can see.
 * <p>
 * Components and fonts enter keys by identity: a sign's components are replaced, not mutated, when its text changes,
 * so the same object always gives the same answer. Value keys are not usable - vanilla's {@code Style.hashCode} throws
 * for a style without a colour (measured: a sign leg crashed in {@code WeakHashMap.get}). The maps are bounded instead of
 * weak: past {@link #LIMIT} entries the eldest quarter is evicted (DS-13 / q-facet-v040-0178 - the old
 * clear-on-overflow dropped every cached answer at once and thrashed a sign-dense world into recomputing
 * all of them), which also lets go of components no sign holds any more.
 * Render thread only.
 */
public final class SignTextCache {
    private static final int LIMIT = 4096;
    private static final Map<SplitKey, List<ITextComponent>> SPLIT = new java.util.LinkedHashMap<>();
    private static final Map<ITextComponent, String> FORMATTED = new IdentityHashMap<>();
    /**
     * {@link #FORMATTED}'s insertion order, eldest first. An {@link IdentityHashMap} iterates in
     * identity-hash order, so evicting from its key set dropped an arbitrary quarter - hot entries
     * included - while stale ones stayed; the split cache's {@link java.util.LinkedHashMap} never had
     * that problem. Entries leave {@link #FORMATTED} only through this queue or {@link #invalidate},
     * which clears both, so the queue always mirrors the map's live entries in insertion order. The
     * queue is touched only on a miss, never on the per-frame hit path.
     */
    private static final java.util.ArrayDeque<ITextComponent> FORMATTED_ORDER = new java.util.ArrayDeque<>();
    /**
     * Reusable lookup probe for {@link #split}: re-set to the call's inputs before the map lookup, so a hit
     * allocates no key at all (the sign renderer asks once per line of every visible sign, every frame). It is
     * never stored in {@link #SPLIT} - an insertion stores its own fresh {@link SplitKey}. Render thread only,
     * like the rest of this class; the same pattern as {@code RenderItemMixin}'s item-mesh probe.
     */
    private static final SplitKey PROBE = new SplitKey(null, 0, null, false, false);
    private static long hits;
    private static long misses;
    private static boolean reported;

    private SignTextCache() {
    }

    /** {@code GuiUtilRenderComponents.splitText}, answered from the cache when these exact inputs were split before. */
    public static List<ITextComponent> split(ITextComponent component, int width, FontRenderer font,
            boolean trimSpace, boolean forceTextColor) {
        if (component == null) {
            return GuiUtilRenderComponents.splitText(component, width, font, trimSpace, forceTextColor);
        }
        List<ITextComponent> lines = SPLIT.get(PROBE.set(component, width, font, trimSpace, forceTextColor));
        if (lines == null) {
            misses++;
            lines = GuiUtilRenderComponents.splitText(component, width, font, trimSpace, forceTextColor);
            if (SPLIT.size() >= LIMIT) {
                evictEldestQuarter(SPLIT);
            }
            SPLIT.put(new SplitKey(component, width, font, trimSpace, forceTextColor), lines);
        } else {
            hits++;
        }
        if (!reported && hits + misses >= 50_000L) {
            // Once, so a leg can tell the redirect applied (the mixin is optional) and how often it answered.
            reported = true;
            System.out.println("[Facet] FACET_SIGN_TEXT_CACHE hits=" + hits + " misses=" + misses
                    + " entries=" + SPLIT.size());
        }
        return lines;
    }

    /** {@code component.getFormattedText()}, answered from the cache when it was built before. */
    public static String formatted(ITextComponent component) {
        String text = FORMATTED.get(component);
        if (text == null) {
            text = component.getFormattedText();
            if (FORMATTED.size() >= LIMIT) {
                evictEldestFormattedQuarter();
            }
            FORMATTED.put(component, text);
            FORMATTED_ORDER.offer(component);
        }
        return text;
    }

    /** Removes roughly the eldest quarter of a bounded map, keeping the rest of the cache warm. */
    private static void evictEldestQuarter(Map<?, ?> map) {
        int evictions = LIMIT / 4;
        java.util.Iterator<?> it = map.keySet().iterator();
        while (it.hasNext() && evictions-- > 0) {
            it.next();
            it.remove();
        }
    }

    /** Removes the eldest quarter of {@link #FORMATTED}, in insertion order via {@link #FORMATTED_ORDER}. */
    private static void evictEldestFormattedQuarter() {
        int evictions = LIMIT / 4;
        while (evictions-- > 0) {
            ITextComponent eldest = FORMATTED_ORDER.poll();
            if (eldest == null) {
                return;
            }
            FORMATTED.remove(eldest);
        }
    }

    /** Drops every cached answer: the font's widths (and so the line splits) may have changed. */
    public static void invalidate() {
        SPLIT.clear();
        FORMATTED.clear();
        FORMATTED_ORDER.clear();
    }

    /**
     * Everything one cached split depends on. The component and the font compare by identity (see the class
     * comment); the width and the flags compare by value, as {@code splitText} consumes them.
     * Package-private so the contract test can pin the key's coverage directly.
     */
    static final class SplitKey {
        // Non-final only so the single reusable PROBE can be re-set per lookup; keys actually stored in
        // SPLIT are never mutated after insertion.
        private ITextComponent component;
        private int width;
        private FontRenderer font;
        private boolean trimSpace;
        private boolean forceTextColor;

        SplitKey(ITextComponent component, int width, FontRenderer font, boolean trimSpace, boolean forceTextColor) {
            this.component = component;
            this.width = width;
            this.font = font;
            this.trimSpace = trimSpace;
            this.forceTextColor = forceTextColor;
        }

        /** Re-sets the reusable probe to one lookup's inputs; never called on a stored key. */
        SplitKey set(ITextComponent component, int width, FontRenderer font, boolean trimSpace,
                boolean forceTextColor) {
            this.component = component;
            this.width = width;
            this.font = font;
            this.trimSpace = trimSpace;
            this.forceTextColor = forceTextColor;
            return this;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof SplitKey)) {
                return false;
            }
            SplitKey that = (SplitKey) other;
            return this.component == that.component
                    && this.width == that.width
                    && this.font == that.font
                    && this.trimSpace == that.trimSpace
                    && this.forceTextColor == that.forceTextColor;
        }

        @Override
        public int hashCode() {
            int hash = System.identityHashCode(component);
            hash = 31 * hash + width;
            hash = 31 * hash + System.identityHashCode(font);
            hash = 31 * hash + (trimSpace ? 1 : 0);
            hash = 31 * hash + (forceTextColor ? 1 : 0);
            return hash;
        }
    }
}
