package org.soutalab.facet.vulkan;

import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;

/**
 * Indexed raster state record (q-1182): glViewportIndexedf / glScissorIndexed /
 * glDepthRangeIndexed / glSampleMaski / glMinSampleShading had no seat at all, so
 * the calls vanished as no-ops or unknown symbols (census
 * Q1179-INDEXED-VIEWPORT-CENSUS-E83-2026-12-11.md). Index 0 is the single target
 * this renderer draws and also takes the scalar seats at the capture/hint routes;
 * this record keeps every index so queries answer per index and a higher index
 * never moves the scalar seat. Defaults follow GL: sample mask all ones,
 * min sample shading 0, depth range [0,1].
 */
public final class GlsmIndexedRasterState {
    private static final GlsmIndexedRasterState CURRENT = new GlsmIndexedRasterState();

    public static GlsmIndexedRasterState current() { return CURRENT; }

    private final Int2ObjectOpenHashMap<float[]> viewports = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<int[]> scissors = new Int2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<double[]> depthRanges = new Int2ObjectOpenHashMap<>();
    private final Int2IntOpenHashMap sampleMasks = new Int2IntOpenHashMap();
    private float minSampleShading;
    private long version;

    private GlsmIndexedRasterState() {
        // An index with no recorded mask answers the GL default, all ones.
        this.sampleMasks.defaultReturnValue(~0);
    }

    /**
     * Records one indexed viewport, or refuses it whole.
     *
     * @return whether the write was accepted; callers mirroring index 0 into a
     *         scalar seat must mirror only an accepted write, so a refused
     *         call moves no state anywhere
     */
    public boolean viewportIndexed(int index, float x, float y, float width, float height) {
        // GL refuses a negative width/height (GL_INVALID_VALUE) and leaves the
        // record untouched; a non-finite component is not a viewport either.
        // Recording one would poison every later per-index query answer.
        if (index < 0 || !Float.isFinite(x) || !Float.isFinite(y)
                || !Float.isFinite(width) || !Float.isFinite(height)
                || width < 0.0F || height < 0.0F) return false;
        this.viewports.put(index, new float[]{x, y, width, height});
        this.version++;
        return true;
    }

    /** Recorded viewport for {@code index}, or null if never set. */
    public float[] viewport(int index) {
        float[] v = this.viewports.get(index);
        return v == null ? null : v.clone();
    }

    /** @return whether the write was accepted (see {@link #viewportIndexed}) */
    public boolean scissorIndexed(int index, int x, int y, int width, int height) {
        // GL refuses a negative width/height (GL_INVALID_VALUE), record untouched.
        if (index < 0 || width < 0 || height < 0) return false;
        this.scissors.put(index, new int[]{x, y, width, height});
        this.version++;
        return true;
    }

    /** Recorded scissor box for {@code index}, or null if never set. */
    public int[] scissor(int index) {
        int[] s = this.scissors.get(index);
        return s == null ? null : s.clone();
    }

    /** @return whether the write was accepted (see {@link #viewportIndexed}) */
    public boolean depthRangeIndexed(int index, double near, double far) {
        // The [0,1] clamp below passes NaN straight through (Math.min/max with
        // NaN answer NaN), so a non-finite end would be recorded as-is.
        if (index < 0 || !Double.isFinite(near) || !Double.isFinite(far)) return false;
        this.depthRanges.put(index, new double[]{
                Math.max(0.0D, Math.min(1.0D, near)), Math.max(0.0D, Math.min(1.0D, far))});
        this.version++;
        return true;
    }

    /** Recorded depth range for {@code index}; GL default [0,1] if never set. */
    public double[] depthRange(int index) {
        double[] d = this.depthRanges.get(index);
        return d == null ? new double[]{0.0D, 1.0D} : d.clone();
    }

    public void sampleMaski(int index, int mask) {
        if (index < 0) return;
        this.sampleMasks.put(index, mask);
        this.version++;
    }

    /** Sample mask word for {@code index}; GL default is all ones. */
    public int sampleMask(int index) {
        return this.sampleMasks.get(index);
    }

    /** @return whether the write was accepted (see {@link #viewportIndexed}) */
    public boolean minSampleShading(float value) {
        // Same NaN-through-the-clamp shape as the depth range above.
        if (!Float.isFinite(value)) return false;
        this.minSampleShading = Math.max(0.0F, Math.min(1.0F, value));
        this.version++;
        return true;
    }

    public float minSampleShading() { return this.minSampleShading; }

    /** Bumped on every recorded write; the replay key folds this in. */
    public long version() { return this.version; }
}
