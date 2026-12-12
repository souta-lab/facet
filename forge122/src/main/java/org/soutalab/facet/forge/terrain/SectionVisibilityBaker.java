package org.soutalab.facet.forge.terrain;

import org.soutalab.facet.core.geometry.SectionDesc;

/**
 * Worker-local 6-face section visibility graph & sky-exposure baker.
 * <p>
 * Runs inside {@link SectionMesher#mesh} immediately after the per-direction occlusion
 * bitboards ({@code occl[0..5]}) have been populated. Uses only reusable primitive scratch
 * arrays (zero per-section allocations) and packs the result into {@link SectionDesc#flags()}:
 * <ul>
 *   <li>Bits 0..14: symmetric 6-face connectivity matrix (15 unordered pairs).</li>
 *   <li>Bit 15: {@link SectionDesc#FLAG_VISIBILITY_BAKED}.</li>
 *   <li>Bit 16: {@link SectionDesc#FLAG_SKY_EXPOSED} (any cell in the 18&sup3; snapshot has
 *       {@code skyLight > 0}, or the dimension has no skylight).</li>
 * </ul>
 */
final class SectionVisibilityBaker {

    private static final int INNER = 16;
    private static final int CELL_COUNT = INNER * INNER * INNER; // 4096
    private static final int MIN_OPAQUE_CUT = 256; // 16x16 minimum face-separating wall
    private static final int WORDS = (WorldSectionSnapshot.VOLUME + 63) / 64;
    private static final long[] INNER_MASK = new long[WORDS];
    static {
        for (int y = 1; y <= INNER; y++) {
            int snapY = y * WorldSectionSnapshot.SIZE;
            for (int z = 1; z <= INNER; z++) {
                int snapYZ = (snapY + z) * WorldSectionSnapshot.SIZE;
                for (int x = 1; x <= INNER; x++) {
                    int idx = snapYZ + x;
                    INNER_MASK[idx >>> 6] |= 1L << (idx & 63);
                }
            }
        }
    }

    private final long[] allOpaqueWords = new long[WORDS];
    private final boolean[] opaque = new boolean[CELL_COUNT];
    private final int[] visited = new int[CELL_COUNT];
    private final short[] queue = new short[CELL_COUNT];
    private int visitToken = 0;

    /**
     * Bakes the visibility & sky-exposure flags for the current snapshot using the mesher's
     * already-built {@code occl[0..5]} bitboards.
     */
    int bake(WorldSectionSnapshot snapshot, long[][] occl) {
        boolean skyExposed = !snapshot.hasSkyLight();
        if (!skyExposed) {
            byte[] sky = snapshot.skyLightArray();
            for (int i = 0; i < sky.length; i++) {
                if (sky[i] != 0) {
                    skyExposed = true;
                    break;
                }
            }
        }

        long[] o0 = occl[0];
        long[] o1 = occl[1];
        long[] o2 = occl[2];
        long[] o3 = occl[3];
        long[] o4 = occl[4];
        long[] o5 = occl[5];
        long[] allWords = allOpaqueWords;
        int opaqueCount = 0;
        for (int w = 0; w < WORDS; w++) {
            long all = o0[w] & o1[w] & o2[w] & o3[w] & o4[w] & o5[w] & INNER_MASK[w];
            allWords[w] = all;
            opaqueCount += Long.bitCount(all);
        }

        int[] states = snapshot.states();
        int minNonAirY;
        int maxNonAirY;
        int visMask;
        if (opaqueCount == CELL_COUNT) {
            // Every inner cell is opaque (hence non-air): visibility is 0 and Y bounds span [0, 15].
            visMask = 0;
            minNonAirY = 0;
            maxNonAirY = INNER - 1;
        } else if (opaqueCount < MIN_OPAQUE_CUT) {
            // Too few opaque cells to separate any pair of faces: skip opaque[4096] fill & flood fill,
            // and find tight Y bounds with early-out per slice from bottom and top.
            visMask = SectionDesc.VIS_PAIR_MASK;
            minNonAirY = findMinNonAirY(states);
            maxNonAirY = minNonAirY < INNER ? findMaxNonAirY(states, minNonAirY) : -1;
        } else {
            minNonAirY = INNER;
            maxNonAirY = -1;
            for (int y = 0; y < INNER; y++) {
                int yBase = y << 8;
                int snapY = (y + 1) * WorldSectionSnapshot.SIZE;
                boolean rowHasNonAir = false;
                for (int z = 0; z < INNER; z++) {
                    int yzBase = yBase | (z << 4);
                    int snapYZ = (snapY + z + 1) * WorldSectionSnapshot.SIZE;
                    for (int x = 0; x < INNER; x++) {
                        int snapIdx = snapYZ + (x + 1);
                        if (!rowHasNonAir && states[snapIdx] != 0) {
                            rowHasNonAir = true;
                        }
                        opaque[yzBase | x] = (allWords[snapIdx >>> 6] & (1L << (snapIdx & 63))) != 0L;
                    }
                }
                if (rowHasNonAir) {
                    if (y < minNonAirY) minNonAirY = y;
                    maxNonAirY = y;
                }
            }
            visMask = floodFillBoundary();
        }

        // Pad tight Y bounds by 1 block above/below to conservatively cover overhanging models.
        // Kill switch (-Dfacet.debug.probes=facet.lane1.noTightYBounds=true): leave the bounds
        // unbaked so every consumer (GPU cull/draw shaders and the CPU frustum path, all of which
        // read the bounds through SectionDesc) falls back to the full [0, 16] section height.
        int yBoundsBits = (maxNonAirY >= 0
                && !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.lane1.noTightYBounds"))
                ? SectionDesc.packYBounds(Math.max(0, minNonAirY - 1), Math.min(15, maxNonAirY + 1))
                : 0;
        return visMask
                | SectionDesc.FLAG_VISIBILITY_BAKED
                | (skyExposed ? SectionDesc.FLAG_SKY_EXPOSED : 0)
                | yBoundsBits;
    }

    private static int findMinNonAirY(int[] states) {
        for (int y = 0; y < INNER; y++) {
            int snapY = (y + 1) * WorldSectionSnapshot.SIZE;
            for (int z = 0; z < INNER; z++) {
                int snapYZ = (snapY + z + 1) * WorldSectionSnapshot.SIZE + 1;
                for (int x = 0; x < INNER; x++) {
                    if (states[snapYZ + x] != 0) {
                        return y;
                    }
                }
            }
        }
        return INNER;
    }

    private static int findMaxNonAirY(int[] states, int minNonAirY) {
        for (int y = INNER - 1; y >= minNonAirY; y--) {
            int snapY = (y + 1) * WorldSectionSnapshot.SIZE;
            for (int z = 0; z < INNER; z++) {
                int snapYZ = (snapY + z + 1) * WorldSectionSnapshot.SIZE + 1;
                for (int x = 0; x < INNER; x++) {
                    if (states[snapYZ + x] != 0) {
                        return y;
                    }
                }
            }
        }
        return minNonAirY;
    }

    private int floodFillBoundary() {
        int token = ++visitToken;
        if (token == 0) {
            java.util.Arrays.fill(visited, 0);
            token = ++visitToken;
        }
        int visMask = 0;

        for (int y = 0; y < INNER; y++) {
            boolean yEdge = (y == 0 || y == 15);
            int yBase = y << 8;
            for (int z = 0; z < INNER; z++) {
                boolean yzEdge = yEdge || (z == 0 || z == 15);
                int yzBase = yBase | (z << 4);
                for (int x = 0; x < INNER; x++) {
                    if (!yzEdge && x != 0 && x != 15) {
                        continue;
                    }
                    int start = yzBase | x;
                    if (opaque[start] || visited[start] == token) {
                        continue;
                    }
                    int touchedFaces = floodComponent(start, token);
                    if (Integer.bitCount(touchedFaces) >= 2) {
                        visMask |= pairsFromFaceMask(touchedFaces);
                        if (visMask == SectionDesc.VIS_PAIR_MASK) {
                            return visMask;
                        }
                    }
                }
            }
        }
        return visMask;
    }

    private int floodComponent(int start, int token) {
        int head = 0;
        int tail = 0;
        visited[start] = token;
        queue[tail++] = (short) start;
        int touchedFaces = 0;

        while (head < tail) {
            int cell = queue[head++] & 0xFFF;
            int x = cell & 15;
            int z = (cell >>> 4) & 15;
            int y = cell >>> 8;

            if (y == 0) {
                touchedFaces |= (1 << TerrainDirs.DOWN);
            } else {
                int n = cell - 256;
                if (!opaque[n] && visited[n] != token) {
                    visited[n] = token;
                    queue[tail++] = (short) n;
                }
            }
            if (y == 15) {
                touchedFaces |= (1 << TerrainDirs.UP);
            } else {
                int n = cell + 256;
                if (!opaque[n] && visited[n] != token) {
                    visited[n] = token;
                    queue[tail++] = (short) n;
                }
            }
            if (z == 0) {
                touchedFaces |= (1 << TerrainDirs.NORTH);
            } else {
                int n = cell - 16;
                if (!opaque[n] && visited[n] != token) {
                    visited[n] = token;
                    queue[tail++] = (short) n;
                }
            }
            if (z == 15) {
                touchedFaces |= (1 << TerrainDirs.SOUTH);
            } else {
                int n = cell + 16;
                if (!opaque[n] && visited[n] != token) {
                    visited[n] = token;
                    queue[tail++] = (short) n;
                }
            }
            if (x == 0) {
                touchedFaces |= (1 << TerrainDirs.WEST);
            } else {
                int n = cell - 1;
                if (!opaque[n] && visited[n] != token) {
                    visited[n] = token;
                    queue[tail++] = (short) n;
                }
            }
            if (x == 15) {
                touchedFaces |= (1 << TerrainDirs.EAST);
            } else {
                int n = cell + 1;
                if (!opaque[n] && visited[n] != token) {
                    visited[n] = token;
                    queue[tail++] = (short) n;
                }
            }
        }
        return touchedFaces;
    }

    private static int pairsFromFaceMask(int faceMask) {
        int pairs = 0;
        for (int a = 0; a < 5; a++) {
            if ((faceMask & (1 << a)) == 0) {
                continue;
            }
            for (int b = a + 1; b < 6; b++) {
                if ((faceMask & (1 << b)) != 0) {
                    pairs |= (1 << SectionDesc.visibilityPairBit(a, b));
                }
            }
        }
        return pairs;
    }
}
