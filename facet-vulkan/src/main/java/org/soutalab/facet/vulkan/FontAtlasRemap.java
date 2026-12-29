package org.soutalab.facet.vulkan;

/**
 * One font page's rectangle inside the facet font atlas, as an affine UV transform.
 * <p>
 * A glyph segment appended while a per-page texture is bound carries UVs in that page's own space (0..1 across the
 * page). The same glyph lives in the atlas at {@code u' = u * uScale + uOffset}, {@code v' = v * vScale + vOffset},
 * so a run keyed by the atlas texture can hold the segment once its UVs are rewritten - which is what lets
 * {@link FontBatch} fold a page-bound segment into an atlas run instead of closing the run at the texture witness.
 * <p>
 * Immutable and allocation-free to read: the registry hands out the same instance for every glyph of a page.
 */
public final class FontAtlasRemap {

    /** The GL name of the atlas texture the page was rasterised into. */
    public final int atlasTexture;
    public final float uScale;
    public final float uOffset;
    public final float vScale;
    public final float vOffset;

    public FontAtlasRemap(int atlasTexture, float uScale, float uOffset, float vScale, float vOffset) {
        // The transform is a page rectangle inside the atlas: each scale is
        // the page's share of the atlas dimension and each offset the
        // rectangle's origin in atlas UV space. The one producer divides
        // positive page/atlas dimensions and non-negative origins, so a
        // non-finite, zero or negative scale (or a non-finite offset) can
        // only arrive by direct construction, and it froze unchecked: the
        // registry keys runs by it and FontBatch rewrites every glyph UV
        // through it, so a NaN offset or a collapsed/flipped scale
        // silently poisoned or mirrored every glyph of the page instead of
        // failing where the bad rectangle was built. The same producer
        // bounds each field on its own: a page is no wider than the atlas
        // holding it, so a scale above 1 names a page bigger than its
        // atlas, and an origin lies inside the atlas, so an offset below
        // 0 or at/above 1 starts the rectangle outside it - both froze
        // unchecked too, rewriting glyph UVs out of the atlas instead of
        // failing where the bad rectangle was built. The atlas name stays
        // unguarded here: register() already refuses a non-positive or
        // self-naming atlas by storing nothing, and its tests construct
        // those shapes to pin that refusal.
        if (!Float.isFinite(uScale) || uScale <= 0.0F || uScale > 1.0F) {
            throw new IllegalArgumentException(
                    "FontAtlasRemap uScale must be positive, finite and at most 1: " + uScale);
        }
        if (!Float.isFinite(vScale) || vScale <= 0.0F || vScale > 1.0F) {
            throw new IllegalArgumentException(
                    "FontAtlasRemap vScale must be positive, finite and at most 1: " + vScale);
        }
        if (!Float.isFinite(uOffset) || uOffset < 0.0F || uOffset >= 1.0F) {
            throw new IllegalArgumentException(
                    "FontAtlasRemap uOffset must be finite and in [0, 1): " + uOffset);
        }
        if (!Float.isFinite(vOffset) || vOffset < 0.0F || vOffset >= 1.0F) {
            throw new IllegalArgumentException(
                    "FontAtlasRemap vOffset must be finite and in [0, 1): " + vOffset);
        }
        this.atlasTexture = atlasTexture;
        this.uScale = uScale;
        this.uOffset = uOffset;
        this.vScale = vScale;
        this.vOffset = vOffset;
    }

    /** {@return the atlas-space U for a page-space {@code u}}. */
    public float remapU(float u) {
        return u * this.uScale + this.uOffset;
    }

    /** {@return the atlas-space V for a page-space {@code v}}. */
    public float remapV(float v) {
        return v * this.vScale + this.vOffset;
    }
}
