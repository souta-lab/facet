package org.soutalab.facet.forge.lod;

import org.soutalab.facet.core.lod.LodQuad;

import java.util.Arrays;

/**
 * 32×32 LOD tile mesher (DESIGN-LANE4 §2.2, §2.3, §2.4, §3.3): converts a 32×32
 * {@link ColumnarSpan.ColumnGrid} into packed 12-byte {@link LodQuad} streams (opaque + translucent)
 * using 32-bit SWAR face-exposure bitmasks and 2D greedy merging.
 * <p>
 * Features baked at mesh time so the fragment shader needs zero texture fetches:
 * <ul>
 *   <li>Block average color &times; biome tint &times; directional face shade (+Y 1.0, -Y 0.5, &plusmn;Z 0.8, &plusmn;X 0.6).</li>
 *   <li>Water depth absorption color baking ({@code yWater - yFloor}) on water top faces (§3.3, L4-3).</li>
 *   <li>Coarse 4-corner AO packed into 8 bits ({@code ao4corners}).</li>
 *   <li>{@code subChunkMaskBit} (0..15) encoding which 8×8 sub-quadrant of the 32×32 tile a quad belongs to,
 *       so the shader can discard quads overlapping resident Lane 1 chunks via {@code nearOverlapMask16}.</li>
 * </ul>
 */
public final class LodTileMesher {

    public static final int TILE_WIDTH = 32;
    public static final int MAX_Y = 256;

    // Directional face shade factors (exact Minecraft vanilla shading)
    private static final float SHADE_POS_Y = 1.00f;
    private static final float SHADE_NEG_Y = 0.50f;
    private static final float SHADE_Z = 0.80f;
    private static final float SHADE_X = 0.60f;

    /**
     * Raw packed output of meshing one 32×32 LOD tile: three {@code int}s (12 bytes) per
     * {@link LodQuad} for opaque and translucent streams, plus tight vertical AABB bounds.
     */
    public record MeshedTile(
            int[] opaqueWords,
            int opaqueQuadCount,
            int[] translucentWords,
            int translucentQuadCount,
            int minY,
            int maxY) {

        public long opaqueByteSize() {
            return (long) opaqueQuadCount * LodQuad.BYTE_SIZE;
        }

        public long translucentByteSize() {
            return (long) translucentQuadCount * LodQuad.BYTE_SIZE;
        }

        public boolean isEmpty() {
            return opaqueQuadCount == 0 && translucentQuadCount == 0;
        }
    }

    /**
     * Reusable per-worker scratch workspace to avoid GC churn during background tile meshing.
     */
    public static final class Scratch {
        // Dense occupancy bitmasks: [y][z] has 32 bits for x=0..31 (32-bit SWAR!)
        final int[] opaqueBits = new int[MAX_Y * TILE_WIDTH];
        final int[] waterBits = new int[MAX_Y * TILE_WIDTH];
        // Water depth below each (x, z) water surface (0..31)
        final byte[] waterFloorY = new byte[TILE_WIDTH * TILE_WIDTH];
        // Highest opaque span top per column (-1 when the column has no opaque span);
        // decides whether a vertical face's neighbouring cell is open to the sky.
        final int[] colTopOpaqueY = new int[TILE_WIDTH * TILE_WIDTH];
        // Per-slice greedy merge keys for horizontal (Y) faces: 32x32
        final long[] sliceKey = new long[TILE_WIDTH * TILE_WIDTH];
        // Per-slice greedy merge keys for vertical (X/Z) faces: 32 cols x 256 Y (processed in 64-Y bands)
        final long[] vertKey = new long[TILE_WIDTH * 64];
        // Output growable int arrays (3 ints per LodQuad)
        int[] opaqueBuf = new int[3072 * 3];
        int[] transBuf = new int[1024 * 3];
        int opaqueCount;
        int transCount;

        void reset() {
            Arrays.fill(opaqueBits, 0);
            Arrays.fill(waterBits, 0);
            Arrays.fill(waterFloorY, (byte) 0);
            opaqueCount = 0;
            transCount = 0;
        }

        void emitOpaque(int w0, int w1, int w2) {
            int off = opaqueCount * 3;
            if (off + 3 > opaqueBuf.length) {
                opaqueBuf = Arrays.copyOf(opaqueBuf, opaqueBuf.length * 2);
            }
            opaqueBuf[off] = w0;
            opaqueBuf[off + 1] = w1;
            opaqueBuf[off + 2] = w2;
            opaqueCount++;
        }

        void emitTranslucent(int w0, int w1, int w2) {
            int off = transCount * 3;
            if (off + 3 > transBuf.length) {
                transBuf = Arrays.copyOf(transBuf, transBuf.length * 2);
            }
            transBuf[off] = w0;
            transBuf[off + 1] = w1;
            transBuf[off + 2] = w2;
            transCount++;
        }
    }

    private LodTileMesher() {
    }

    /**
     * Meshes a 32×32 {@link ColumnarSpan.ColumnGrid} into packed 12-byte {@link LodQuad} arrays.
     */
    public static MeshedTile mesh(ColumnarSpan.ColumnGrid grid, LodPalette palette, Scratch scratch) {
        if (grid.width != TILE_WIDTH) {
            throw new IllegalArgumentException("Expected 32x32 tile grid, got " + grid.width);
        }
        scratch.reset();

        int globalMinY = MAX_Y;
        int globalMaxY = 0;

        // Pass 1: Populate 32-bit SWAR occupancy bitboards and track water floor Y per column
        for (int z = 0; z < TILE_WIDTH; z++) {
            for (int x = 0; x < TILE_WIDTH; x++) {
                int colIdx = z * TILE_WIDTH + x;
                int off = grid.offsets[colIdx];
                int len = grid.lengths[colIdx];
                int xBit = 1 << x;
                int lastOpaqueTop = 0;
                int topOpaqueY = -1;
                int floorBelowWater = 0;

                for (int i = 0; i < len; i++) {
                    long span = grid.spans[off + i];
                    int y0 = ColumnarSpan.yMin(span);
                    int y1 = ColumnarSpan.yMax(span);
                    if (y0 < globalMinY) globalMinY = y0;
                    if (y1 > globalMaxY) globalMaxY = y1;

                    boolean trans = ColumnarSpan.isTranslucent(span) || ColumnarSpan.isWater(span);
                    if (trans) {
                        for (int y = y0; y <= y1; y++) {
                            scratch.waterBits[y * TILE_WIDTH + z] |= xBit;
                        }
                        // Record the highest opaque surface strictly below this water span so
                        // bridges, overhangs, or tree canopies above the water never overwrite it.
                        floorBelowWater = lastOpaqueTop;
                    } else {
                        for (int y = y0; y <= y1; y++) {
                            scratch.opaqueBits[y * TILE_WIDTH + z] |= xBit;
                        }
                        lastOpaqueTop = y1;
                        if (y1 > topOpaqueY) topOpaqueY = y1;
                    }
                }
                scratch.waterFloorY[colIdx] = (byte) floorBelowWater;
                scratch.colTopOpaqueY[colIdx] = topOpaqueY;
            }
        }

        if (globalMinY > globalMaxY) {
            return new MeshedTile(new int[0], 0, new int[0], 0, 0, 0);
        }

        // Pass 2: Horizontal faces (+Y top faces, -Y bottom faces) using 32-bit SWAR exposure + 2D Greedy
        emitHorizontalFaces(grid, palette, scratch, globalMinY, globalMaxY, false); // +Y
        emitHorizontalFaces(grid, palette, scratch, globalMinY, globalMaxY, true);  // -Y

        // Pass 3: Vertical faces (+X, -X, +Z, -Z) using 32-bit SWAR exposure + 2D Greedy
        emitVerticalX(grid, palette, scratch, globalMinY, globalMaxY, false); // +X
        emitVerticalX(grid, palette, scratch, globalMinY, globalMaxY, true);  // -X
        emitVerticalZ(grid, palette, scratch, globalMinY, globalMaxY, false); // +Z
        emitVerticalZ(grid, palette, scratch, globalMinY, globalMaxY, true);  // -Z

        return new MeshedTile(
                Arrays.copyOf(scratch.opaqueBuf, scratch.opaqueCount * 3),
                scratch.opaqueCount,
                Arrays.copyOf(scratch.transBuf, scratch.transCount * 3),
                scratch.transCount,
                globalMinY,
                globalMaxY);
    }

    private static void emitHorizontalFaces(
            ColumnarSpan.ColumnGrid grid, LodPalette palette, Scratch scratch,
            int minY, int maxY, boolean negFace) {

        float shade = negFace ? SHADE_NEG_Y : SHADE_POS_Y;

        for (int y = minY; y <= maxY; y++) {
            // The -Y face at y == 0 is the bedrock floor's underside: it can never be seen
            // from above ground, so skip emitting it (DIAG-LANE4 seat #1 optional item).
            if (negFace && y == 0) {
                continue;
            }
            int rowBase = y * TILE_WIDTH;
            int adjY = negFace ? y - 1 : y + 1;
            boolean anyOpaque = false;
            boolean anyTrans = false;

            // Quick SWAR scan across the 32 rows of this Y-slice
            for (int z = 0; z < TILE_WIDTH; z++) {
                int op = scratch.opaqueBits[rowBase + z];
                int wt = scratch.waterBits[rowBase + z];
                int adjOp = (adjY >= 0 && adjY < MAX_Y) ? scratch.opaqueBits[adjY * TILE_WIDTH + z] : 0;
                int adjWt = (adjY >= 0 && adjY < MAX_Y) ? scratch.waterBits[adjY * TILE_WIDTH + z] : 0;
                if ((op & ~adjOp) != 0) anyOpaque = true;
                if ((wt & ~(adjOp | adjWt)) != 0) anyTrans = true;
            }

            if (anyOpaque) {
                Arrays.fill(scratch.sliceKey, 0L);
                for (int z = 0; z < TILE_WIDTH; z++) {
                    int op = scratch.opaqueBits[rowBase + z];
                    int adjOp = (adjY >= 0 && adjY < MAX_Y) ? scratch.opaqueBits[adjY * TILE_WIDTH + z] : 0;
                    int exposed = op & ~adjOp;
                    while (exposed != 0) {
                        int x = Integer.numberOfTrailingZeros(exposed);
                        exposed &= exposed - 1;
                        long span = findSpanAt(grid, x, z, y, false);
                        if (span != 0L) {
                            int ao = computeHorizontalAo(scratch.opaqueBits, x, adjY, z);
                            scratch.sliceKey[z * TILE_WIDTH + x] = buildMergeKey(span, palette, shade, ao, 0, x, z,
                                    ColumnarSpan.skyLight(span), ColumnarSpan.blockLight(span));
                        }
                    }
                }
                greedyMergeHorizontalSlice(scratch, y, negFace, false);
            }

            if (anyTrans && !negFace) {
                // Only emit +Y water/translucent top faces (avoids underwater clutter and halves translucent quads)
                Arrays.fill(scratch.sliceKey, 0L);
                for (int z = 0; z < TILE_WIDTH; z++) {
                    int wt = scratch.waterBits[rowBase + z];
                    int adjOp = (adjY >= 0 && adjY < MAX_Y) ? scratch.opaqueBits[adjY * TILE_WIDTH + z] : 0;
                    int adjWt = (adjY >= 0 && adjY < MAX_Y) ? scratch.waterBits[adjY * TILE_WIDTH + z] : 0;
                    int exposed = wt & ~(adjOp | adjWt);
                    while (exposed != 0) {
                        int x = Integer.numberOfTrailingZeros(exposed);
                        exposed &= exposed - 1;
                        long span = findSpanAt(grid, x, z, y, true);
                        if (span != 0L) {
                            int floorY = scratch.waterFloorY[z * TILE_WIDTH + x] & 0xFF;
                            int waterDepth = Math.max(1, y - floorY);
                            scratch.sliceKey[z * TILE_WIDTH + x] =
                                    buildMergeKey(span, palette, shade, 0xFF, waterDepth, x, z,
                                            ColumnarSpan.skyLight(span), ColumnarSpan.blockLight(span));
                        }
                    }
                }
                greedyMergeHorizontalSlice(scratch, y, false, true);
            }
        }
    }

    private static void greedyMergeHorizontalSlice(Scratch scratch, int y, boolean negFace, boolean translucent) {
        long[] keys = scratch.sliceKey;
        for (int z = 0; z < TILE_WIDTH; z++) {
            // Do not merge across 8x8 sub-chunk boundaries so subChunkMaskBit stays exact for nearOverlapMask16!
            int subZEnd = ((z >>> 3) + 1) << 3;
            for (int x = 0; x < TILE_WIDTH; x++) {
                long key = keys[z * TILE_WIDTH + x];
                if (key == 0L) continue;

                int subXEnd = ((x >>> 3) + 1) << 3;
                int w = 1;
                while (x + w < subXEnd && keys[z * TILE_WIDTH + x + w] == key) {
                    w++;
                }

                int h = 1;
                outer:
                while (z + h < subZEnd) {
                    int row = (z + h) * TILE_WIDTH + x;
                    for (int dx = 0; dx < w; dx++) {
                        if (keys[row + dx] != key) {
                            break outer;
                        }
                    }
                    h++;
                }

                for (int dz = 0; dz < h; dz++) {
                    int row = (z + dz) * TILE_WIDTH + x;
                    for (int dx = 0; dx < w; dx++) {
                        keys[row + dx] = 0L;
                    }
                }

                int w0 = LodQuad.packWord0(x, z, y, LodQuad.AXIS_Y, negFace, w, h);
                int w1 = (int) key;
                int w2 = (int) (key >>> 32);
                if (translucent) {
                    scratch.emitTranslucent(w0, w1, w2);
                } else {
                    scratch.emitOpaque(w0, w1, w2);
                }
            }
        }
    }

    private static void emitVerticalX(
            ColumnarSpan.ColumnGrid grid, LodPalette palette, Scratch scratch,
            int minY, int maxY, boolean negFace) {
        int dx = negFace ? -1 : 1;
        for (int x = 0; x < TILE_WIDTH; x++) {
            int adjX = x + dx;
            int xBit = 1 << x;
            int adjBit = (adjX >= 0 && adjX < TILE_WIDTH) ? (1 << adjX) : 0;

            for (int bandStart = (minY & ~63); bandStart <= maxY; bandStart += 64) {
                int bandEnd = Math.min(maxY, bandStart + 63);
                int bandH = bandEnd - bandStart + 1;
                boolean hasExposed = false;
                for (int y = bandStart; y <= bandEnd && !hasExposed; y++) {
                    int rowBase = y * TILE_WIDTH;
                    for (int z = 0; z < TILE_WIDTH; z++) {
                        int op = scratch.opaqueBits[rowBase + z];
                        if ((op & xBit) != 0 && (adjBit == 0 || (op & adjBit) == 0)) {
                            hasExposed = true;
                            break;
                        }
                    }
                }
                if (!hasExposed) {
                    continue;
                }
                boolean any = false;
                Arrays.fill(scratch.vertKey, 0, bandH * TILE_WIDTH, 0L);

                for (int y = bandStart; y <= bandEnd; y++) {
                    int yLocal = y - bandStart;
                    int rowBase = y * TILE_WIDTH;
                    for (int z = 0; z < TILE_WIDTH; z++) {
                        int op = scratch.opaqueBits[rowBase + z];
                        if ((op & xBit) != 0 && (adjBit == 0 || (op & adjBit) == 0)) {
                            long span = findSpanAt(grid, x, z, y, false);
                            if (span != 0L) {
                                int ao = 0xFF; // full brightness baseline for distant vertical walls
                                int faceLight = sideFaceLight(grid, scratch, adjX, z, y, span);
                                scratch.vertKey[yLocal * TILE_WIDTH + z] =
                                        buildMergeKey(span, palette, SHADE_X, ao, 0, x, z,
                                                faceLight & 0xF, (faceLight >>> 4) & 0xF);
                                any = true;
                            }
                        }
                    }
                }
                if (any) {
                    greedyMergeVerticalSlice(scratch, x, bandStart, bandH, LodQuad.AXIS_X, negFace);
                }
            }
        }
    }

    private static void emitVerticalZ(
            ColumnarSpan.ColumnGrid grid, LodPalette palette, Scratch scratch,
            int minY, int maxY, boolean negFace) {
        int dz = negFace ? -1 : 1;
        for (int z = 0; z < TILE_WIDTH; z++) {
            int adjZ = z + dz;

            for (int bandStart = (minY & ~63); bandStart <= maxY; bandStart += 64) {
                int bandEnd = Math.min(maxY, bandStart + 63);
                int bandH = bandEnd - bandStart + 1;
                int bandExposed = 0;
                for (int y = bandStart; y <= bandEnd; y++) {
                    int op = scratch.opaqueBits[y * TILE_WIDTH + z];
                    int adjOp = (adjZ >= 0 && adjZ < TILE_WIDTH) ? scratch.opaqueBits[y * TILE_WIDTH + adjZ] : 0;
                    bandExposed |= op & ~adjOp;
                }
                if (bandExposed == 0) {
                    continue;
                }
                boolean any = false;
                Arrays.fill(scratch.vertKey, 0, bandH * TILE_WIDTH, 0L);

                for (int y = bandStart; y <= bandEnd; y++) {
                    int yLocal = y - bandStart;
                    int op = scratch.opaqueBits[y * TILE_WIDTH + z];
                    int adjOp = (adjZ >= 0 && adjZ < TILE_WIDTH) ? scratch.opaqueBits[y * TILE_WIDTH + adjZ] : 0;
                    int exposed = op & ~adjOp;
                    while (exposed != 0) {
                        int x = Integer.numberOfTrailingZeros(exposed);
                        exposed &= exposed - 1;
                        long span = findSpanAt(grid, x, z, y, false);
                        if (span != 0L) {
                            int faceLight = sideFaceLight(grid, scratch, x, adjZ, y, span);
                            scratch.vertKey[yLocal * TILE_WIDTH + x] =
                                    buildMergeKey(span, palette, SHADE_Z, 0xFF, 0, x, z,
                                            faceLight & 0xF, (faceLight >>> 4) & 0xF);
                            any = true;
                        }
                    }
                }
                if (any) {
                    greedyMergeVerticalSlice(scratch, z, bandStart, bandH, LodQuad.AXIS_Z, negFace);
                }
            }
        }
    }

    private static void greedyMergeVerticalSlice(
            Scratch scratch, int fixedCoord, int bandStart, int bandH, int axis, boolean negFace) {
        long[] keys = scratch.vertKey;
        for (int yLocal = 0; yLocal < bandH; yLocal++) {
            for (int u = 0; u < TILE_WIDTH; u++) {
                long key = keys[yLocal * TILE_WIDTH + u];
                if (key == 0L) continue;

                // Stay inside 8-voxel sub-chunk boundary along horizontal U
                int subUEnd = ((u >>> 3) + 1) << 3;
                int w = 1;
                while (u + w < subUEnd && keys[yLocal * TILE_WIDTH + u + w] == key) {
                    w++;
                }

                int h = 1;
                outer:
                while (yLocal + h < bandH) {
                    int row = (yLocal + h) * TILE_WIDTH + u;
                    for (int du = 0; du < w; du++) {
                        if (keys[row + du] != key) {
                            break outer;
                        }
                    }
                    h++;
                }

                for (int dy = 0; dy < h; dy++) {
                    int row = (yLocal + dy) * TILE_WIDTH + u;
                    for (int du = 0; du < w; du++) {
                        keys[row + du] = 0L;
                    }
                }

                int x = axis == LodQuad.AXIS_X ? fixedCoord : u;
                int z = axis == LodQuad.AXIS_Z ? fixedCoord : u;
                int y = bandStart + yLocal;
                int w0 = LodQuad.packWord0(x, z, y, axis, negFace, w, h);
                int w1 = (int) key;
                int w2 = (int) (key >>> 32);
                scratch.emitOpaque(w0, w1, w2);
            }
        }
    }

    private static long findSpanAt(ColumnarSpan.ColumnGrid grid, int x, int z, int y, boolean wantTranslucent) {
        int colIdx = z * TILE_WIDTH + x;
        int off = grid.offsets[colIdx];
        int len = grid.lengths[colIdx];
        for (int i = 0; i < len; i++) {
            long s = grid.spans[off + i];
            int y0 = ColumnarSpan.yMin(s);
            if (y0 > y) break;
            if (ColumnarSpan.yMax(s) >= y) {
                boolean trans = ColumnarSpan.isTranslucent(s) || ColumnarSpan.isWater(s);
                if (trans == wantTranslucent) {
                    return s;
                }
            }
        }
        return 0L;
    }

    private static int computeHorizontalAo(int[] opaqueBits, int x, int adjY, int z) {
        if (adjY < 0 || adjY >= MAX_Y) {
            return 0xFF;
        }
        int c0 = cornerAo(opaqueBits, adjY, x, z, -1, -1);
        int c1 = cornerAo(opaqueBits, adjY, x, z, +1, -1);
        int c2 = cornerAo(opaqueBits, adjY, x, z, +1, +1);
        int c3 = cornerAo(opaqueBits, adjY, x, z, -1, +1);
        return LodQuad.packAo4(c0, c1, c2, c3);
    }

    private static int cornerAo(int[] opaqueBits, int y, int x, int z, int dx, int dz) {
        boolean s1 = isOpaqueAt(opaqueBits, y, x + dx, z);
        boolean s2 = isOpaqueAt(opaqueBits, y, x, z + dz);
        boolean c = isOpaqueAt(opaqueBits, y, x + dx, z + dz);
        if (s1 && s2) return 0;
        return 3 - ((s1 ? 1 : 0) + (s2 ? 1 : 0) + (c ? 1 : 0));
    }

    private static boolean isOpaqueAt(int[] opaqueBits, int y, int x, int z) {
        if (x < 0 || x >= TILE_WIDTH || z < 0 || z >= TILE_WIDTH) {
            return false;
        }
        return (opaqueBits[y * TILE_WIDTH + z] & (1 << x)) != 0;
    }

    /**
     * Packs {@code (word1, word2)} into a 64-bit merge key so two adjacent faces merge iff their
     * final baked color, lighting, AO, material class, and sub-chunk index match identically.
     */
    /**
     * Light for a vertical face, packed as {@code sky | block << 4}. A face is lit by the
     * cell it points into, not by its own span: span light is the interior light of an
     * opaque column (sky 0 a few blocks below the surface), so baking it into side faces
     * made every cliff, canyon wall and tile-edge wall below the surface pure black
     * (item 3 black wedge/slab; census darkQuadsVisible 51.1%). When the neighbouring
     * column's opaque top is below the face, the neighbouring cell is open to the sky
     * and takes sky 15 (or the neighbouring water span's baked sky when the face is
     * underwater). Enclosed faces (cave walls under an opaque neighbour top) keep the
     * span's own light, which is the legitimate underground darkness. Faces on the tile
     * boundary have no neighbouring column in this grid and are treated as sky-open:
     * the wall is an artifact of tiling, and when the adjacent tile abuts it the wall is
     * depth-hidden inside that tile's terrain anyway.
     */
    private static int sideFaceLight(ColumnarSpan.ColumnGrid grid, Scratch scratch,
                                     int nx, int nz, int y, long span) {
        int sky = ColumnarSpan.skyLight(span);
        int block = ColumnarSpan.blockLight(span);
        if (nx < 0 || nx >= TILE_WIDTH || nz < 0 || nz >= TILE_WIDTH) {
            return 15 | (block << 4);
        }
        long neighbourTranslucent = findSpanAt(grid, nx, nz, y, true);
        if (neighbourTranslucent != 0L) {
            block = Math.max(block, ColumnarSpan.blockLight(neighbourTranslucent));
            if (ColumnarSpan.isWater(neighbourTranslucent)) {
                sky = Math.max(sky, ColumnarSpan.skyLight(neighbourTranslucent));
                return sky | (block << 4);
            }
        }
        if (scratch.colTopOpaqueY[nz * TILE_WIDTH + nx] < y) {
            sky = 15;
        }
        return sky | (block << 4);
    }

    private static long buildMergeKey(long span, LodPalette palette, float faceShade,
                                      int ao4, int waterDepth, int x, int z,
                                      int skyLight, int blockLight) {
        int matId = ColumnarSpan.materialId(span);
        LodPalette.Entry entry = palette.entry(matId);
        int tint15 = ColumnarSpan.tintRgb15(span);

        int r = entry.r();
        int g = entry.g();
        int b = entry.b();
        if (entry.usesBiomeTint()) {
            r = (r * ColumnarSpan.unpackR8(tint15)) / 255;
            g = (g * ColumnarSpan.unpackG8(tint15)) / 255;
            b = (b * ColumnarSpan.unpackB8(tint15)) / 255;
        }

        boolean isWater = ColumnarSpan.isWater(span);
        boolean isEmissive = ColumnarSpan.isEmissive(span);
        int alpha6 = entry.alpha6();

        // L4-3: bake water depth absorption into distant water color and alpha
        if (isWater && waterDepth > 0) {
            float depthFactor = Math.min(1.0f, waterDepth / 14.0f);
            r = Math.round(r * (1.0f - 0.55f * depthFactor));
            g = Math.round(g * (1.0f - 0.35f * depthFactor));
            b = Math.round(b * (1.0f - 0.15f * depthFactor));
            alpha6 = Math.min(LodQuad.MAX_ALPHA_6, alpha6 + Math.round(depthFactor * 14.0f));
        }

        if (!isEmissive) {
            r = Math.min(255, Math.round(r * faceShade));
            g = Math.min(255, Math.round(g * faceShade));
            b = Math.min(255, Math.round(b * faceShade));
        }

        int subChunkBit = ((z >>> 3) << 2) | (x >>> 3);
        int w1 = LodQuad.packWord1(r, g, b, alpha6, isWater, isEmissive);
        int w2 = LodQuad.packWord2(
                skyLight,
                blockLight,
                ao4,
                entry.materialClass(),
                subChunkBit);
        return (w1 & 0xFFFFFFFFL) | ((long) w2 << 32);
    }
}
