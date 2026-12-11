package org.soutalab.facet.impl.font;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;

/**
 * Pure helpers for the vector glyph re-rasterisation overlay (issue #1179).
 *
 * <p>Headless-testable and Minecraft-free: eligibility / tofu detection, cell placement
 * arithmetic, reload gating, and single-cell rendering. Callers own the font, the
 * probe gate, and the bitmap fallback per glyph. The overlay changes pixels inside
 * existing atlas cells only; metrics, UVs and advances stay with the bitmap sheets.
 */
final class VectorGlyphRaster {

    private VectorGlyphRaster() {
    }

    /** A glyph may be re-rasterised only if the font can display it and the scanned bitmap ink box is non-empty. */
    static boolean eligible(boolean canDisplay, int inkLeft, int inkRight, int inkTop, int inkBottom) {
        return canDisplay && inkRight > inkLeft && inkBottom > inkTop;
    }

    /** True when the glyph bounds are exactly the {@code .notdef} (tofu) bounds, in a non-degenerate box. */
    static boolean looksLikeTofu(int w, int h, int tofuW, int tofuH) {
        return w > 0 && h > 0 && w == tofuW && h == tofuH;
    }

    /**
     * Translation aligning the glyph visual bounds' left/top to the scanned ink box left/top,
     * clamped so the bounds stay inside {@code [0, cellPx)} on each axis. When the bounds are
     * at least cell-sized on an axis they cannot fit, so that axis is pinned with its visual
     * left/top at 0 (translate = -bounds origin).
     */
    static int[] placement(int inkLeftPx, int inkTopPx, int cellPx,
                           double boundsX, double boundsY, double boundsW, double boundsH) {
        return new int[] {
                clampAxis(inkLeftPx - boundsX, boundsX, boundsW, cellPx),
                clampAxis(inkTopPx - boundsY, boundsY, boundsH, cellPx)
        };
    }

    private static int clampAxis(double desiredTranslate, double boundsOrigin, double boundsSize, int cellPx) {
        if (cellPx <= 0 || boundsSize >= cellPx) {
            return (int) Math.round(-boundsOrigin);
        }
        int min = (int) Math.ceil(-boundsOrigin);
        int max = (int) Math.floor(cellPx - boundsOrigin - boundsSize);
        if (max < min) {
            return (int) Math.round(-boundsOrigin);
        }
        return Math.max(min, Math.min(max, (int) Math.round(desiredTranslate)));
    }

    /** True when the vector-overlay toggle changed since the atlas was built and a re-raster is required. */
    static boolean reloadNeeded(boolean vectorEnabled, boolean lastVectorEnabled) {
        return vectorEnabled != lastVectorEnabled;
    }

    /**
     * Renders one glyph into a cell-sized target: white, antialiased, integer metrics,
     * quality rendering, clipped to {@code (0, 0, cellPx, cellPx)} so no ink bleeds into a
     * neighbouring cell. {@code drawY} is the baseline (as in {@code Graphics.drawString}).
     * White-on-transparent keeps every visible texel neutral, so the gray+alpha atlas
     * format survives the overlay.
     */
    static void renderCell(Graphics2D g, Font font, char ch, int cellPx, int drawX, int drawY) {
        g.setFont(font);
        g.setColor(Color.WHITE);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.setClip(0, 0, cellPx, cellPx);
        g.drawString(String.valueOf(ch), drawX, drawY);
    }
}
