package org.soutalab.facet.vulkan.terrain.lane1;

import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.SectionDesc;

import java.util.Arrays;

/**
 * Unified 6-face section visibility graph (main-view camera BFS + shadow-view sky-reachable BFS)
 * consuming the per-section connectivity and sky-exposure flags baked into
 * {@link SectionDesc#flags()} by {@code SectionMesher}.
 * <p>
 * Shared by BOTH the CPU emission path (iGPU / translucent) and the GPU compute-cull path
 * (dGPU {@code CULL_COMPUTE} and {@code SHADOW_CULL_COMPUTE}), so underground caves and occluded
 * sections behind solid walls are eliminated across all terrain passes without GPU-specific
 * workarounds.
 */
public final class SectionVisibilityGraph {

    /** Kill switch ({@code -Dfacet.debug.probes=facet.lane1.noVisGraph=true}) for A/B measurements. */
    private static final boolean ENABLED =
            !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.lane1.noVisGraph");
    /** Kill switch ({@code -Dfacet.debug.probes=facet.lane1.noApertureClamp=true}) for SWAR angular aperture clamping. */
    private static final boolean APERTURE_CLAMP_ENABLED =
            !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.lane1.noApertureClamp");
    /** Kill switch ({@code -Dfacet.debug.probes=facet.lane1.noAngleRefine=true}) for non-dominant straight-through pruning. */
    private static final boolean ANGLE_REFINE_ENABLED =
            !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.lane1.noAngleRefine");
    /** Kill switch ({@code -Dfacet.debug.probes=facet.lane1.noReceiverShadowVis=true}) for receiver-driven shadow BFS. */
    private static final boolean RECEIVER_SHADOW_ENABLED =
            !org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.lane1.noReceiverShadowVis");
    private static final float LIGHT_AXIS_EPSILON = 1e-4f;
    private static final int NORTH = 2;
    private static final int SOUTH = 3;
    private static final int WEST = 4;
    private static final int EAST = 5;

    private static final int DOWN = 0;
    private static final int UP = 1;
    private static final int ROOT_ENTRY = 6;
    private static final int ALL_DIRS = 0x3F;
    /** Shadow light propagation directions: DOWN, NORTH, SOUTH, WEST, EAST (never UP). */
    private static final int SHADOW_DIRS = ALL_DIRS & ~(1 << UP);

    private static final int[] DX = {0, 0, 0, 0, -1, 1};
    private static final int[] DY = {-1, 1, 0, 0, 0, 0};
    private static final int[] DZ = {0, 0, -1, 1, 0, 0};
    /** Upper two bits of {@link #visitedOutDirs}: per-cell frustum test memoization within one BFS epoch. */
    private static final int FRUSTUM_TESTED = 0x40;
    private static final int FRUSTUM_INSIDE = 0x80;
    /** Maps a 6-bit {@code dirsVisited} mask to the mask of their opposite directions ({@code d ^ 1}). */
    private static final int[] OPPOSITE_MASK_64 = new int[64];
    static {
        for (int mask = 0; mask < 64; mask++) {
            int opp = 0;
            for (int d = 0; d < 6; d++) {
                if ((mask & (1 << d)) != 0) {
                    opp |= 1 << (d ^ 1);
                }
            }
            OPPOSITE_MASK_64[mask] = opp;
        }
    }
    /** Per-direction cell index deltas for the active grid: {-strideY, +strideY, -sizeX, +sizeX, -1, +1}. */
    private final int[] dCell = new int[6];

    private static final int MAX_GRID_XZ = 96;
    private static final int MAX_GRID_Y = 48;

    private long gridGeneration = -1L;
    private boolean gridFromSlotView;
    private int gridMinX, gridMinY, gridMinZ;
    private int gridSizeX, gridSizeY, gridSizeZ;
    private int gridVolume;
    private boolean gridValid;
    private boolean hasAnyBakedFlags;

    /** {@code slot + 1} for drawable sections, {@code 0} for empty/air cells. */
    private int[] slotAtCell = new int[0];
    /** Baked {@link SectionDesc#flags()} per cell ({@code 0} = unbaked / open air). */
    private int[] flagsAtCell = new int[0];
    /**
     * Cell indices written by the last {@code ensureGrid} population (shared by both variants,
     * which share the arrays). Rebuilds clear only these cells instead of filling the whole
     * grid volume: the population loops are the only writers of {@code slotAtCell} /
     * {@code flagsAtCell}, every write is recorded here, and clearing is by raw index, so it
     * stays correct across grid shape changes and SlotView/snapshot switches. Reset whenever
     * the arrays are reallocated (fresh arrays are zero-initialised).
     */
    private int[] gridWrittenCells = new int[0];
    private int gridWrittenCount;
    /** Per-cell 6-bit mask of outgoing directions already expanded in the active BFS. */
    private byte[] visitedOutDirs = new byte[0];
    /**
     * Epoch stamp per cell for {@link #visitedOutDirs}: a cell's mask counts only when its
     * stamp equals {@link #bfsEpoch}. Each BFS run bumps the epoch instead of clearing the
     * whole gridVolume mask array (RD12 ~11.7k cells, and the main BFS reruns on most flight
     * frames because the pose key changes every frame).
     */
    private int[] visitedEpoch = new int[0];
    private long[] cellAperture = new long[0];
    private int[] apertureEpoch = new int[0];
    private int bfsEpoch;
    /** Flat per-8x4x8-region 3-state frustum cache (OUTSIDE/INTERSECT/INSIDE) for main-view BFS. */
    private byte[] regionFrustumVerdict = new byte[0];
    private int[] regionFrustumEpoch = new int[0];
    private int regionFrustumStamp;
    private int regionMinX, regionMinY, regionMinZ;
    private int regionSizeX, regionSizeZ;
    /** Precomputed per-cell coordinates (D-3): replaces the BFS pop-time integer divisions. */
    private byte[] cellCoordX = new byte[0];
    private byte[] cellCoordY = new byte[0];
    private byte[] cellCoordZ = new byte[0];
    /** Packed BFS queue: bits 0..22 = cellIdx, bits 23..25 = entryFace, bits 26..31 = dirsVisited. */
    private int[] queue = new int[4096];

    // Cached main-view result
    private long mainCacheGen = -1L;
    private boolean mainCacheSlotView;
    private CameraPose mainCachePose;
    private FrustumPlanes mainCacheFrustum;
    private double mainCacheX;
    private double mainCacheY;
    private double mainCacheZ;
    private int mainCacheCamSX;
    private int mainCacheCamSY;
    private int mainCacheCamSZ;
    private boolean mainCacheHysteresisEligible;
    private long mainCacheEpoch;
    private int[] mainVisibleBits = new int[0];
    private int[] mainVisibleSlots = new int[0];
    private boolean mainVisibleSlotsValid;
    private int mainVisibleCount;
    private int mainSectionCount;

    public long mainCacheEpoch() {
        return mainCacheEpoch;
    }

    // Cached shadow-view result
    private long shadowCacheGen = -1L;
    private boolean shadowCacheSlotView;
    private boolean shadowCacheReceiverDriven;
    private long shadowCacheMainEpoch = -1L;
    private int shadowCacheTowardLight = -1;
    private int shadowCacheNonDomMask = -1;
    private long shadowCacheEpoch;
    private int[] shadowVisibleBits = new int[0];
    private int shadowVisibleCount;
    private int shadowSectionCount;

    public long shadowCacheEpoch() {
        return shadowCacheEpoch;
    }

    public static boolean isEnabled() {
        return ENABLED;
    }

    public int lastMainVisibleCount() {
        return mainVisibleCount;
    }

    /** Whether {@link #mainVisibleSlots()} holds the exact BFS-selected visible slot list for the last main query. */
    boolean hasMainVisibleSlots() {
        return mainVisibleSlotsValid;
    }

    /** Dense list of visible slot indices (valid entries {@code 0..lastMainVisibleCount()-1}) when {@link #hasMainVisibleSlots()} is true. */
    int[] mainVisibleSlots() {
        return mainVisibleSlots;
    }

    public int lastMainSectionCount() {
        return mainSectionCount;
    }

    public int lastShadowVisibleCount() {
        return shadowVisibleCount;
    }

    public int lastShadowSectionCount() {
        return shadowSectionCount;
    }

    /**
     * Whether the cached main-view result exists and its bits are indexed by stable
     * store slot (the SlotView form production uses), so {@link #isMainVisible(int)}
     * may be queried by slot. False before the first main query and after a
     * snapshot-form query, whose bits are snapshot-indexed instead (q-facet-v040-1105).
     */
    public boolean mainResultSlotIndexed() {
        return mainCacheGen != -1L && mainCacheSlotView;
    }

    public boolean isMainVisible(int slot) {
        int word = slot >>> 5;
        return word < mainVisibleBits.length && (mainVisibleBits[word] & (1 << (slot & 31))) != 0;
    }

    public boolean isShadowVisible(int slot) {
        int word = slot >>> 5;
        return word < shadowVisibleBits.length && (shadowVisibleBits[word] & (1 << (slot & 31))) != 0;
    }

    /**
     * Computes (or returns cached) main-view visibility bitset for a zero-allocation
     * {@link TerrainSectionStore.SlotView} under {@code (pose, frustum)}. Bit {@code slot} is 1
     * iff stable slot {@code slot} is reachable from the camera and intersects {@code frustum}.
     */
    public int[] computeMainVisibility(TerrainSectionStore.SlotView view,
                                       CameraPose pose, FrustumPlanes frustum) {
        int slotCount = view.slotHighWater;
        int words = (slotCount + 31) >>> 5;
        if (mainVisibleBits.length < words) {
            mainVisibleBits = new int[Math.max(words, 16)];
        }
        long gen = view.generation;
        if (mainCacheGen == gen && mainCacheSlotView) {
            if (java.util.Objects.equals(mainCachePose, pose)
                    && java.util.Objects.equals(mainCacheFrustum, frustum)) {
                return mainVisibleBits;
            }
            if (mainCacheHysteresisEligible && pose != null && frustum != null && mainCacheFrustum != null) {
                int camSX = Math.floorDiv((int) Math.floor(pose.x()), 16);
                int camSY = Math.floorDiv((int) Math.floor(pose.y()), 16);
                int camSZ = Math.floorDiv((int) Math.floor(pose.z()), 16);
                if (camSX == mainCacheCamSX && camSY == mainCacheCamSY && camSZ == mainCacheCamSZ) {
                    double dx = pose.x() - mainCacheX;
                    double dy = pose.y() - mainCacheY;
                    double dz = pose.z() - mainCacheZ;
                    if (dx * dx + dy * dy + dz * dz < 0.5625
                            && frustum.planesWithinTolerance(mainCacheFrustum, 0.002f, 0.75f)) {
                        return mainVisibleBits;
                    }
                }
            }
        }
        mainCacheGen = gen;
        mainCacheSlotView = true;
        mainCachePose = pose;
        mainCacheFrustum = frustum;
        mainCacheHysteresisEligible = false;
        mainCacheEpoch++;
        mainSectionCount = view.activeCount;

        if (!ENABLED || view.activeCount == 0 || pose == null || frustum == null) {
            fillAllVisible(mainVisibleBits, slotCount);
            mainVisibleSlotsValid = false;
            mainVisibleCount = view.activeCount;
            return mainVisibleBits;
        }

        ensureGrid(view);
        if (!gridValid || !hasAnyBakedFlags) {
            fillAllVisible(mainVisibleBits, slotCount);
            mainVisibleSlotsValid = false;
            mainVisibleCount = view.activeCount;
            return mainVisibleBits;
        }

        return runMainBfs(pose, frustum, slotCount, view.activeCount, words);
    }

    /**
     * Computes (or returns cached) main-view visibility bitset for {@code snapshot} under
     * {@code (pose, frustum)}. Bit {@code slot} is 1 iff section {@code slot} is reachable from
     * the camera via monotone 6-face visibility traversal and intersects {@code frustum}.
     */
    public int[] computeMainVisibility(TerrainSectionStore.ResidentSnapshot snapshot,
                                       CameraPose pose, FrustumPlanes frustum) {
        int sectionCount = snapshot.descs().length;
        int words = (sectionCount + 31) >>> 5;
        if (mainVisibleBits.length < words) {
            mainVisibleBits = new int[Math.max(words, 16)];
        }
        long gen = snapshot.generation();
        if (mainCacheGen == gen && !mainCacheSlotView
                && java.util.Objects.equals(mainCachePose, pose)
                && java.util.Objects.equals(mainCacheFrustum, frustum)) {
            return mainVisibleBits;
        }
        mainCacheGen = gen;
        mainCacheSlotView = false;
        mainCachePose = pose;
        mainCacheFrustum = frustum;
        mainCacheHysteresisEligible = false;
        mainCacheEpoch++;
        mainSectionCount = sectionCount;

        if (!ENABLED || sectionCount == 0 || pose == null || frustum == null) {
            fillAllVisible(mainVisibleBits, sectionCount);
            mainVisibleSlotsValid = false;
            mainVisibleCount = sectionCount;
            return mainVisibleBits;
        }

        ensureGrid(snapshot);
        if (!gridValid || !hasAnyBakedFlags) {
            fillAllVisible(mainVisibleBits, sectionCount);
            mainVisibleSlotsValid = false;
            mainVisibleCount = sectionCount;
            return mainVisibleBits;
        }

        return runMainBfs(pose, frustum, sectionCount, sectionCount, words);
    }

    private int[] runMainBfs(CameraPose pose, FrustumPlanes frustum,
                             int bitCount, int fallbackVisibleCount, int words) {
        int camSX = Math.floorDiv((int) Math.floor(pose.x()), 16);
        int camSY = Math.floorDiv((int) Math.floor(pose.y()), 16);
        int camSZ = Math.floorDiv((int) Math.floor(pose.z()), 16);

        int relX = camSX - gridMinX;
        int relY = camSY - gridMinY;
        int relZ = camSZ - gridMinZ;
        if (relX < 0 || relX >= gridSizeX || relZ < 0 || relZ >= gridSizeZ) {
            // Camera outside loaded horizontal bounds: stay conservative.
            fillAllVisible(mainVisibleBits, bitCount);
            mainVisibleSlotsValid = false;
            mainVisibleCount = fallbackVisibleCount;
            return mainVisibleBits;
        }

        if (mainVisibleSlots.length < fallbackVisibleCount) {
            mainVisibleSlots = new int[Math.max(fallbackVisibleCount, Math.max(64, mainVisibleSlots.length * 2))];
        }
        int[] visibleSlotsOut = mainVisibleSlots;
        Arrays.fill(mainVisibleBits, 0, words, 0);
        beginBfs();
        beginRegionFrustumCache();
        int head = 0;
        int tail = 0;
        int visible = 0;

        double camX = pose.x();
        double camY = pose.y();
        double camZ = pose.z();
        int strideY = gridSizeX * gridSizeZ;
        int[] step = dCell;
        step[0] = -strideY;
        step[1] = strideY;
        step[2] = -gridSizeX;
        step[3] = gridSizeX;
        step[4] = -1;
        step[5] = 1;

        final boolean clampActive = APERTURE_CLAMP_ENABLED && (relY >= 0 && relY < gridSizeY);
        final int camAngleX = (int) Math.round(camX) - 8;
        final int camAngleY = (int) Math.round(camY) - 8;
        final int camAngleZ = (int) Math.round(camZ) - 8;

        if (relY >= 0 && relY < gridSizeY) {
            int startCell = relX + gridSizeX * (relZ + gridSizeZ * relY);
            if (clampActive) {
                apertureEpoch[startCell] = bfsEpoch;
                cellAperture[startCell] = FastFrustumClamping.FULL;
            }
            int slotPlus1 = slotAtCell[startCell];
            if (slotPlus1 > 0) {
                int slot = slotPlus1 - 1;
                if (setBit(mainVisibleBits, slot)) {
                    visibleSlotsOut[visible++] = slot;
                }
            }
            tail = enqueue(tail, startCell, ROOT_ENTRY, 0);
        } else if (relY >= gridSizeY) {
            // Camera above loaded sections: seed top layer entering from UP.
            int topY = gridSizeY - 1;
            int worldY = gridMinY + topY;
            int yBase = topY * strideY;
            for (int z = 0; z < gridSizeZ; z++) {
                int worldZ = gridMinZ + z;
                int yzBase = yBase + z * gridSizeX;
                for (int x = 0; x < gridSizeX; x++) {
                    int worldX = gridMinX + x;
                    byte rVerdict = classifySectionRegion(frustum, pose, worldX, worldY, worldZ);
                    if (rVerdict == FrustumPlanes.OUTSIDE) {
                        continue;
                    }
                    if (rVerdict == FrustumPlanes.INTERSECT
                            && !frustum.intersectsSectionAabb(
                                    worldX * 16.0 - camX, worldY * 16.0 - camY, worldZ * 16.0 - camZ)) {
                        continue;
                    }
                    int cell = yzBase + x;
                    int slotPlus1 = slotAtCell[cell];
                    if (slotPlus1 > 0) {
                        int slot = slotPlus1 - 1;
                        if (setBit(mainVisibleBits, slot)) {
                            visibleSlotsOut[visible++] = slot;
                        }
                    }
                    tail = enqueue(tail, cell, UP, 1 << DOWN);
                }
            }
        } else {
            // Camera below loaded sections: seed bottom layer entering from DOWN.
            int worldY = gridMinY;
            for (int z = 0; z < gridSizeZ; z++) {
                int worldZ = gridMinZ + z;
                int yzBase = z * gridSizeX;
                for (int x = 0; x < gridSizeX; x++) {
                    int worldX = gridMinX + x;
                    byte rVerdict = classifySectionRegion(frustum, pose, worldX, worldY, worldZ);
                    if (rVerdict == FrustumPlanes.OUTSIDE) {
                        continue;
                    }
                    if (rVerdict == FrustumPlanes.INTERSECT
                            && !frustum.intersectsSectionAabb(
                                    worldX * 16.0 - camX, worldY * 16.0 - camY, worldZ * 16.0 - camZ)) {
                        continue;
                    }
                    int cell = yzBase + x;
                    int slotPlus1 = slotAtCell[cell];
                    if (slotPlus1 > 0) {
                        int slot = slotPlus1 - 1;
                        if (setBit(mainVisibleBits, slot)) {
                            visibleSlotsOut[visible++] = slot;
                        }
                    }
                    tail = enqueue(tail, cell, DOWN, 1 << UP);
                }
            }
        }

        while (head < tail) {
            int packed = queue[head++];
            int cell = packed & 0x7FFFFF;
            int entryFace = (packed >>> 23) & 7;
            int dirsVisited = (packed >>> 26) & 0x3F;

            int y = cellCoordY[cell];
            int z = cellCoordZ[cell];
            int x = cellCoordX[cell];
            int curWorldX = gridMinX + x;
            int curWorldY = gridMinY + y;
            int curWorldZ = gridMinZ + z;

            long aperture = FastFrustumClamping.FULL;
            if (clampActive) {
                aperture = (apertureEpoch[cell] == bfsEpoch) ? cellAperture[cell] : FastFrustumClamping.FULL;
                if (entryFace != ROOT_ENTRY) {
                    int rx = Math.abs(curWorldX - camSX);
                    int ry = Math.abs(curWorldY - camSY);
                    int rz = Math.abs(curWorldZ - camSZ);
                    int shift = FastFrustumClamping.normalizationShift(Math.max(rx, Math.max(ry, rz)));
                    aperture = FastFrustumClamping.clip(aperture, rx >>> shift, ry >>> shift, rz >>> shift);
                    if (aperture == FastFrustumClamping.EMPTY) {
                        continue;
                    }
                    int curSlotPlus1 = slotAtCell[cell];
                    if (curSlotPlus1 > 0) {
                        int slot = curSlotPlus1 - 1;
                        if (setBit(mainVisibleBits, slot)) {
                            visibleSlotsOut[visible++] = slot;
                        }
                    }
                }
            }

            int flags = flagsAtCell[cell];
            int allowedOut;
            if (entryFace == ROOT_ENTRY) {
                allowedOut = ALL_DIRS;
            } else {
                int blocked = (1 << entryFace) | OPPOSITE_MASK_64[dirsVisited];
                if (ANGLE_REFINE_ENABLED) {
                    int adx = Math.abs((curWorldX << 4) - camAngleX);
                    int ady = Math.abs((curWorldY << 4) - camAngleY);
                    int adz = Math.abs((curWorldZ << 4) - camAngleZ);
                    int axis = entryFace >>> 1;
                    boolean dropStraight = (axis == 0 && ady < Math.max(adx, adz))
                            || (axis == 1 && adz < Math.max(adx, ady))
                            || (axis == 2 && adx < Math.max(ady, adz));
                    if (dropStraight) {
                        blocked |= (1 << (entryFace ^ 1));
                    }
                }
                if ((flags & SectionDesc.FLAG_VISIBILITY_BAKED) == 0) {
                    allowedOut = ALL_DIRS & ~blocked;
                } else {
                    allowedOut = 0;
                    for (int candidates = ALL_DIRS & ~blocked; candidates != 0; candidates &= candidates - 1) {
                        int d = Integer.numberOfTrailingZeros(candidates);
                        if (SectionDesc.canSeeThrough(flags, entryFace, d)) {
                            allowedOut |= (1 << d);
                        }
                    }
                }
            }

            int already = visitedMask(cell);
            int newOut = allowedOut & ~already;
            if (newOut == 0) {
                continue;
            }
            storeVisitedMask(cell, already | newOut);

            for (int bits = newOut; bits != 0; bits &= bits - 1) {
                int d = Integer.numberOfTrailingZeros(bits);
                int nx = x + DX[d];
                int ny = y + DY[d];
                int nz = z + DZ[d];
                if (nx < 0 || nx >= gridSizeX || ny < 0 || ny >= gridSizeY || nz < 0 || nz >= gridSizeZ) {
                    continue;
                }
                int nCell = cell + step[d];
                int worldX = gridMinX + nx;
                int worldY = gridMinY + ny;
                int worldZ = gridMinZ + nz;
                if (Math.abs(worldX - camSX) > 1 || Math.abs(worldY - camSY) > 1 || Math.abs(worldZ - camSZ) > 1) {
                    int nState = visitedEpoch[nCell] == bfsEpoch ? (visitedOutDirs[nCell] & 0xFF) : 0;
                    if ((nState & FRUSTUM_TESTED) != 0) {
                        if ((nState & FRUSTUM_INSIDE) == 0) {
                            continue;
                        }
                    } else {
                        byte rVerdict = classifySectionRegion(frustum, pose, worldX, worldY, worldZ);
                        boolean inside;
                        if (rVerdict == FrustumPlanes.OUTSIDE) {
                            inside = false;
                        } else if (rVerdict == FrustumPlanes.INSIDE) {
                            inside = true;
                        } else {
                            inside = frustum.intersectsSectionAabbPadded(
                                    worldX * 16.0 - camX, worldY * 16.0 - camY, worldZ * 16.0 - camZ, 1.0);
                        }
                        visitedEpoch[nCell] = bfsEpoch;
                        visitedOutDirs[nCell] = (byte) (nState | FRUSTUM_TESTED | (inside ? FRUSTUM_INSIDE : 0));
                        if (!inside) {
                            continue;
                        }
                    }
                }
                if (clampActive) {
                    if (apertureEpoch[nCell] != bfsEpoch) {
                        apertureEpoch[nCell] = bfsEpoch;
                        cellAperture[nCell] = aperture;
                    } else {
                        cellAperture[nCell] = FastFrustumClamping.hull(cellAperture[nCell], aperture);
                    }
                } else {
                    int slotPlus1 = slotAtCell[nCell];
                    if (slotPlus1 > 0) {
                        int slot = slotPlus1 - 1;
                        if (setBit(mainVisibleBits, slot)) {
                            visibleSlotsOut[visible++] = slot;
                        }
                    }
                }
                if ((visitedMask(nCell) & ALL_DIRS) != ALL_DIRS) {
                    tail = enqueue(tail, nCell, d ^ 1, dirsVisited | (1 << d));
                }
            }
        }

        mainCacheX = camX;
        mainCacheY = camY;
        mainCacheZ = camZ;
        mainCacheCamSX = camSX;
        mainCacheCamSY = camSY;
        mainCacheCamSZ = camSZ;
        mainCacheHysteresisEligible = mainCacheSlotView;
        mainVisibleCount = visible;
        mainVisibleSlotsValid = true;
        return mainVisibleBits;
    }

    /**
     * Computes (or returns cached) shadow-view sky-reachable visibility bitset for a
     * zero-allocation {@link TerrainSectionStore.SlotView}. Bit {@code slot} corresponds to
     * stable slot {@code slot}.
     */
    /**
     * Receiver-driven, light-monotone shadow visibility search (inspired by Celeritas's
     * {@code ShadowOcclusionCuller}): a section can only cast a visible shadow if it lies on
     * a light ray reaching a main-pass visible section. Seeds from {@code mainVisibleBits}
     * (plus the camera's own section cell) and expands only toward the light through
     * {@link SectionDesc#canSeeThrough}, stopping at blockers (which are kept as casters).
     * Falls back to sky-reachable BFS when main/shadow camera inputs are absent or when
     * {@code facet.lane1.noReceiverShadowVis=true} is set.
     */
    public int[] computeShadowVisibility(TerrainSectionStore.SlotView view,
                                         CameraPose mainPose,
                                         FrustumPlanes mainFrustum,
                                         CameraPose shadowPose) {
        if (!RECEIVER_SHADOW_ENABLED || mainPose == null || mainFrustum == null || shadowPose == null) {
            return computeShadowVisibility(view);
        }
        int slotCount = view.slotHighWater;
        int words = (slotCount + 31) >>> 5;
        if (shadowVisibleBits.length < words) {
            shadowVisibleBits = new int[Math.max(words, 16)];
        }
        if (!ENABLED || view.activeCount == 0) {
            fillAllVisible(shadowVisibleBits, slotCount);
            shadowVisibleCount = view.activeCount;
            shadowSectionCount = view.activeCount;
            shadowCacheGen = view.generation;
            shadowCacheSlotView = true;
            shadowCacheReceiverDriven = true;
            shadowCacheEpoch++;
            return shadowVisibleBits;
        }
        // Ensure main visibility is fresh (O(1) cache hit on steady frames).
        computeMainVisibility(view, mainPose, mainFrustum);
        if (!gridValid || !hasAnyBakedFlags) {
            fillAllVisible(shadowVisibleBits, slotCount);
            shadowVisibleCount = view.activeCount;
            shadowSectionCount = view.activeCount;
            shadowCacheGen = view.generation;
            shadowCacheSlotView = true;
            shadowCacheReceiverDriven = true;
            shadowCacheEpoch++;
            return shadowVisibleBits;
        }
        // Shadow camera forward points FROM light TO scene; negate to get unit vector TOWARD light.
        double yaw = Math.toRadians(shadowPose.yawDegrees());
        double pitch = Math.toRadians(shadowPose.pitchDegrees());
        double cosPitch = Math.cos(pitch);
        float towardLightX = (float) (Math.sin(yaw) * cosPitch);
        float towardLightY = (float) Math.sin(pitch);
        float towardLightZ = (float) (-Math.cos(yaw) * cosPitch);

        int towardLight = towardLightDirections(towardLightX, towardLightY, towardLightZ);
        int nonDomAxes = nonDominantAxesMask(towardLightX, towardLightY, towardLightZ);
        long gen = view.generation;
        if (shadowCacheReceiverDriven && shadowCacheSlotView
                && shadowCacheGen == gen
                && shadowCacheMainEpoch == mainCacheEpoch
                && shadowCacheTowardLight == towardLight
                && shadowCacheNonDomMask == nonDomAxes) {
            return shadowVisibleBits;
        }
        shadowCacheGen = gen;
        shadowCacheSlotView = true;
        shadowCacheReceiverDriven = true;
        shadowCacheMainEpoch = mainCacheEpoch;
        shadowCacheTowardLight = towardLight;
        shadowCacheNonDomMask = nonDomAxes;
        shadowCacheEpoch++;
        shadowSectionCount = view.activeCount;
        return runReceiverShadowBfs(words, mainPose, towardLight, nonDomAxes);
    }

    static int towardLightDirections(float lightX, float lightY, float lightZ) {
        int dirs = 0;
        if (lightX <= LIGHT_AXIS_EPSILON) dirs |= (1 << WEST);
        if (lightX >= -LIGHT_AXIS_EPSILON) dirs |= (1 << EAST);
        if (lightY <= LIGHT_AXIS_EPSILON) dirs |= (1 << DOWN);
        if (lightY >= -LIGHT_AXIS_EPSILON) dirs |= (1 << UP);
        if (lightZ <= LIGHT_AXIS_EPSILON) dirs |= (1 << NORTH);
        if (lightZ >= -LIGHT_AXIS_EPSILON) dirs |= (1 << SOUTH);
        return dirs;
    }

    /**
     * Bit 0 = Y axis (DOWN/UP), bit 1 = Z axis (NORTH/SOUTH), bit 2 = X axis (WEST/EAST).
     * An axis bit is set when its light component is strictly shorter than the dominant axis,
     * so straight-through face pairs along that axis cannot be crossed by a light ray.
     */
    static int nonDominantAxesMask(float lightX, float lightY, float lightZ) {
        float ax = Math.abs(lightX), ay = Math.abs(lightY), az = Math.abs(lightZ);
        float max = Math.max(ax, Math.max(ay, az));
        int mask = 0;
        if (ay < max - LIGHT_AXIS_EPSILON) mask |= 1; // Y = dirs 0,1 (d >>> 1 == 0)
        if (az < max - LIGHT_AXIS_EPSILON) mask |= 2; // Z = dirs 2,3 (d >>> 1 == 1)
        if (ax < max - LIGHT_AXIS_EPSILON) mask |= 4; // X = dirs 4,5 (d >>> 1 == 2)
        return mask;
    }

    private int[] runReceiverShadowBfs(int words, CameraPose mainPose, int towardLight, int nonDomAxes) {
        Arrays.fill(shadowVisibleBits, 0, words, 0);
        beginBfs();
        int head = 0;
        int tail = 0;
        int visible = 0;

        // Seed every main-pass visible resident cell as a shadow receiver root.
        int[] written = gridWrittenCells;
        int writtenCount = gridWrittenCount;
        int[] mainBits = mainVisibleBits;
        for (int i = 0; i < writtenCount; i++) {
            int cell = written[i];
            int slotPlus1 = slotAtCell[cell];
            if (slotPlus1 <= 0) {
                continue;
            }
            int slot = slotPlus1 - 1;
            int w = slot >>> 5;
            if (w < mainBits.length && (mainBits[w] & (1 << (slot & 31))) != 0) {
                if (setBit(shadowVisibleBits, slot)) {
                    visible++;
                }
                tail = enqueue(tail, cell, ROOT_ENTRY, 0);
            }
        }
        // Conservatively seed the camera's own section cell (handles entities/air in the camera cell).
        int camX = ((int) Math.floor(mainPose.x()) >> 4) - gridMinX;
        int camY = ((int) Math.floor(mainPose.y()) >> 4) - gridMinY;
        int camZ = ((int) Math.floor(mainPose.z()) >> 4) - gridMinZ;
        if (camX >= 0 && camX < gridSizeX && camY >= 0 && camY < gridSizeY && camZ >= 0 && camZ < gridSizeZ) {
            int camCell = camX + gridSizeX * (camZ + gridSizeZ * camY);
            int camSlotPlus1 = slotAtCell[camCell];
            if (camSlotPlus1 > 0 && setBit(shadowVisibleBits, camSlotPlus1 - 1)) {
                visible++;
            }
            tail = enqueue(tail, camCell, ROOT_ENTRY, 0);
        }

        while (head < tail) {
            int packed = queue[head++];
            int cell = packed & 0x7FFFFF;
            int entryFace = (packed >>> 23) & 7;

            int allowedOut;
            if (entryFace == ROOT_ENTRY) {
                allowedOut = towardLight;
            } else {
                int flags = flagsAtCell[cell];
                int straightOut = entryFace ^ 1;
                boolean dropStraight = (nonDomAxes & (1 << (entryFace >>> 1))) != 0;
                allowedOut = 0;
                int rem = towardLight & ~(1 << entryFace);
                if (dropStraight) {
                    rem &= ~(1 << straightOut);
                }
                while (rem != 0) {
                    int d = Integer.numberOfTrailingZeros(rem);
                    rem &= rem - 1;
                    if (SectionDesc.canSeeThrough(flags, entryFace, d)) {
                        allowedOut |= (1 << d);
                    }
                }
            }

            int already = visitedMask(cell);
            int newOut = allowedOut & ~already;
            if (newOut == 0) {
                continue;
            }
            storeVisitedMask(cell, already | newOut);

            int x = cellCoordX[cell];
            int y = cellCoordY[cell];
            int z = cellCoordZ[cell];
            int rem = newOut;
            while (rem != 0) {
                int d = Integer.numberOfTrailingZeros(rem);
                rem &= rem - 1;
                int nx = x + DX[d];
                int ny = y + DY[d];
                int nz = z + DZ[d];
                if (nx < 0 || nx >= gridSizeX || ny < 0 || ny >= gridSizeY || nz < 0 || nz >= gridSizeZ) {
                    continue;
                }
                int nCell = cell + dCell[d];
                int slotPlus1 = slotAtCell[nCell];
                if (slotPlus1 > 0 && setBit(shadowVisibleBits, slotPlus1 - 1)) {
                    visible++;
                }
                if ((visitedMask(nCell) & towardLight) != towardLight) {
                    tail = enqueue(tail, nCell, d ^ 1, 0);
                }
            }
        }

        shadowVisibleCount = visible;
        return shadowVisibleBits;
    }

    public int[] computeShadowVisibility(TerrainSectionStore.SlotView view) {
        int slotCount = view.slotHighWater;
        int words = (slotCount + 31) >>> 5;
        if (shadowVisibleBits.length < words) {
            shadowVisibleBits = new int[Math.max(words, 16)];
        }
        long gen = view.generation;
        if (!shadowCacheReceiverDriven && shadowCacheGen == gen && shadowCacheSlotView) {
            return shadowVisibleBits;
        }
        shadowCacheGen = gen;
        shadowCacheSlotView = true;
        shadowCacheReceiverDriven = false;
        shadowCacheEpoch++;
        shadowSectionCount = view.activeCount;

        if (!ENABLED || view.activeCount == 0) {
            fillAllVisible(shadowVisibleBits, slotCount);
            shadowVisibleCount = view.activeCount;
            return shadowVisibleBits;
        }

        ensureGrid(view);
        if (!gridValid || !hasAnyBakedFlags) {
            fillAllVisible(shadowVisibleBits, slotCount);
            shadowVisibleCount = view.activeCount;
            return shadowVisibleBits;
        }

        return runShadowBfs(words);
    }

    /**
     * Computes (or returns cached) shadow-view sky-reachable visibility bitset for {@code snapshot}.
     * Cached strictly by {@code snapshot.generation()} (zero steady-frame CPU cost): every
     * sky-exposed section and every section reachable from sky-exposed sections or open sky via
     * downward/horizontal 6-face visibility traversal is kept; completely sealed underground caves
     * are culled.
     */
    public int[] computeShadowVisibility(TerrainSectionStore.ResidentSnapshot snapshot) {
        int sectionCount = snapshot.descs().length;
        int words = (sectionCount + 31) >>> 5;
        if (shadowVisibleBits.length < words) {
            shadowVisibleBits = new int[Math.max(words, 16)];
        }
        long gen = snapshot.generation();
        if (!shadowCacheReceiverDriven && shadowCacheGen == gen && !shadowCacheSlotView) {
            return shadowVisibleBits;
        }
        shadowCacheGen = gen;
        shadowCacheSlotView = false;
        shadowCacheReceiverDriven = false;
        shadowCacheEpoch++;
        shadowSectionCount = sectionCount;

        if (!ENABLED || sectionCount == 0) {
            fillAllVisible(shadowVisibleBits, sectionCount);
            shadowVisibleCount = sectionCount;
            return shadowVisibleBits;
        }

        ensureGrid(snapshot);
        if (!gridValid || !hasAnyBakedFlags) {
            fillAllVisible(shadowVisibleBits, sectionCount);
            shadowVisibleCount = sectionCount;
            return shadowVisibleBits;
        }

        return runShadowBfs(words);
    }

    private int[] runShadowBfs(int words) {

        Arrays.fill(shadowVisibleBits, 0, words, 0);
        beginBfs();
        int head = 0;
        int tail = 0;
        int visible = 0;
        int strideY = gridSizeX * gridSizeZ;
        int topYBase = (gridSizeY - 1) * strideY;

        // Seed all sky-exposed resident sections (entered from UP so opaque roofs block
        // downward propagation into caves while still casting shadows themselves) and open top sky.
        for (int cell = 0; cell < gridVolume; cell++) {
            int slotPlus1 = slotAtCell[cell];
            if (slotPlus1 > 0) {
                if (SectionDesc.isSkyExposed(flagsAtCell[cell])) {
                    if (setBit(shadowVisibleBits, slotPlus1 - 1)) {
                        visible++;
                    }
                    tail = enqueue(tail, cell, UP, 1 << DOWN);
                }
            } else if (cell >= topYBase) {
                tail = enqueue(tail, cell, UP, 1 << DOWN);
            }
        }

        while (head < tail) {
            int packed = queue[head++];
            int cell = packed & 0x7FFFFF;
            int entryFace = (packed >>> 23) & 7;
            int dirsVisited = (packed >>> 26) & 0x3F;

            int flags = flagsAtCell[cell];
            int allowedOut;
            if (entryFace == ROOT_ENTRY) {
                allowedOut = SHADOW_DIRS;
            } else {
                allowedOut = 0;
                for (int d = 0; d < 6; d++) {
                    if (d == UP || d == entryFace) {
                        continue;
                    }
                    if ((dirsVisited & (1 << (d ^ 1))) != 0) {
                        continue;
                    }
                    if (SectionDesc.canSeeThrough(flags, entryFace, d)) {
                        allowedOut |= (1 << d);
                    }
                }
            }

            int already = visitedMask(cell);
            int newOut = allowedOut & ~already;
            if (newOut == 0) {
                continue;
            }
            storeVisitedMask(cell, already | newOut);

            int y = cellCoordY[cell];
            int z = cellCoordZ[cell];
            int x = cellCoordX[cell];

            for (int d = 0; d < 6; d++) {
                if ((newOut & (1 << d)) == 0) {
                    continue;
                }
                int nx = x + DX[d];
                int ny = y + DY[d];
                int nz = z + DZ[d];
                if (nx < 0 || nx >= gridSizeX || ny < 0 || ny >= gridSizeY || nz < 0 || nz >= gridSizeZ) {
                    continue;
                }
                int nCell = nx + gridSizeX * (nz + gridSizeZ * ny);
                int slotPlus1 = slotAtCell[nCell];
                if (slotPlus1 > 0 && setBit(shadowVisibleBits, slotPlus1 - 1)) {
                    visible++;
                }
                if ((visitedMask(nCell) & SHADOW_DIRS) != SHADOW_DIRS) {
                    tail = enqueue(tail, nCell, d ^ 1, dirsVisited | (1 << d));
                }
            }
        }

        shadowVisibleCount = visible;
        return shadowVisibleBits;
    }

    private void ensureGrid(TerrainSectionStore.SlotView view) {
        long gen = view.generation;
        if (gridGeneration == gen && gridFromSlotView) {
            return;
        }
        gridGeneration = gen;
        gridFromSlotView = true;
        int activeCount = view.activeCount;
        if (activeCount == 0) {
            gridValid = false;
            hasAnyBakedFlags = false;
            return;
        }
        int[] activeSlots = view.activeSlots;
        SectionDesc[] descs = view.descs;
        int[] coords = view.sectionCoords;
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        boolean baked = false;
        for (int idx = 0; idx < activeCount; idx++) {
            int slot = activeSlots[idx];
            int cBase = slot * 3;
            int sx = coords[cBase];
            int sy = coords[cBase + 1];
            int sz = coords[cBase + 2];
            if (sx < minX) minX = sx;
            if (sx > maxX) maxX = sx;
            if (sy < minY) minY = sy;
            if (sy > maxY) maxY = sy;
            if (sz < minZ) minZ = sz;
            if (sz > maxZ) maxZ = sz;
            if ((descs[slot].flags() & SectionDesc.FLAG_VISIBILITY_BAKED) != 0) {
                baked = true;
            }
        }
        hasAnyBakedFlags = baked;
        if (!baked) {
            gridValid = false;
            return;
        }
        minY = Math.min(minY, 0);
        maxY = Math.max(maxY, 15);
        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0
                || sizeX > MAX_GRID_XZ || sizeY > MAX_GRID_Y || sizeZ > MAX_GRID_XZ) {
            gridValid = false;
            return;
        }
        int volume = sizeX * sizeY * sizeZ;
        prepareCellArrays(volume, activeCount);
        gridMinX = minX;
        gridMinY = minY;
        gridMinZ = minZ;
        gridSizeX = sizeX;
        gridSizeY = sizeY;
        gridSizeZ = sizeZ;
        gridVolume = volume;
        gridValid = true;
        buildCellCoordTables();

        for (int idx = 0; idx < activeCount; idx++) {
            int slot = activeSlots[idx];
            int cBase = slot * 3;
            int rx = coords[cBase] - minX;
            int ry = coords[cBase + 1] - minY;
            int rz = coords[cBase + 2] - minZ;
            int cell = rx + sizeX * (rz + sizeZ * ry);
            gridWrittenCells[gridWrittenCount++] = cell;
            slotAtCell[cell] = slot + 1;
            flagsAtCell[cell] = descs[slot].flags();
        }
    }

    private void ensureGrid(TerrainSectionStore.ResidentSnapshot snapshot) {
        long gen = snapshot.generation();
        if (gridGeneration == gen && !gridFromSlotView) {
            return;
        }
        gridGeneration = gen;
        gridFromSlotView = false;
        SectionDesc[] descs = snapshot.descs();
        int count = descs.length;
        if (count == 0) {
            gridValid = false;
            hasAnyBakedFlags = false;
            return;
        }
        int[] coords = snapshot.sectionCoords();
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE;
        int minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE;
        int minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        boolean baked = false;
        for (int i = 0; i < count; i++) {
            int cBase = i * 3;
            int sx = coords[cBase];
            int sy = coords[cBase + 1];
            int sz = coords[cBase + 2];
            if (sx < minX) minX = sx;
            if (sx > maxX) maxX = sx;
            if (sy < minY) minY = sy;
            if (sy > maxY) maxY = sy;
            if (sz < minZ) minZ = sz;
            if (sz > maxZ) maxZ = sz;
            if ((descs[i].flags() & SectionDesc.FLAG_VISIBILITY_BAKED) != 0) {
                baked = true;
            }
        }
        hasAnyBakedFlags = baked;
        if (!baked) {
            gridValid = false;
            return;
        }
        // Include standard MC 1.12.2 vertical span [0..15] so flying cameras above surface stay in-grid.
        minY = Math.min(minY, 0);
        maxY = Math.max(maxY, 15);
        int sizeX = maxX - minX + 1;
        int sizeY = maxY - minY + 1;
        int sizeZ = maxZ - minZ + 1;
        if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0
                || sizeX > MAX_GRID_XZ || sizeY > MAX_GRID_Y || sizeZ > MAX_GRID_XZ) {
            gridValid = false;
            return;
        }
        int volume = sizeX * sizeY * sizeZ;
        prepareCellArrays(volume, count);
        gridMinX = minX;
        gridMinY = minY;
        gridMinZ = minZ;
        gridSizeX = sizeX;
        gridSizeY = sizeY;
        gridSizeZ = sizeZ;
        gridVolume = volume;
        gridValid = true;
        buildCellCoordTables();

        for (int i = 0; i < count; i++) {
            int cBase = i * 3;
            int rx = coords[cBase] - minX;
            int ry = coords[cBase + 1] - minY;
            int rz = coords[cBase + 2] - minZ;
            int cell = rx + sizeX * (rz + sizeZ * ry);
            gridWrittenCells[gridWrittenCount++] = cell;
            slotAtCell[cell] = i + 1;
            flagsAtCell[cell] = descs[i].flags();
        }
    }

    /**
     * Makes {@code slotAtCell} / {@code flagsAtCell} all-zero over {@code [0, volume)} without a
     * full-volume fill: clears exactly the cells the previous population wrote (see
     * {@link #gridWrittenCells}). {@code writeBound} is an upper bound on the number of cells
     * the upcoming population will write, used to size the record array.
     * <p>
     * Load-bearing details: the {@code ensureGrid} early returns (empty / unbaked / oversized)
     * must NOT reset {@code gridWrittenCount} — the record must keep describing the last
     * populated generation until this method runs — and no early return may sit between this
     * call and the population loop. The clear loop indexes with raw prior-generation indices,
     * which is safe only because the arrays never shrink.
     */
    private void prepareCellArrays(int volume, int writeBound) {
        if (slotAtCell.length < volume) {
            slotAtCell = new int[volume];
            flagsAtCell = new int[volume];
            visitedOutDirs = new byte[volume];
            visitedEpoch = new int[volume];
            cellAperture = new long[volume];
            apertureEpoch = new int[volume];
            bfsEpoch = 0;
            gridWrittenCount = 0;
        } else {
            for (int i = 0; i < gridWrittenCount; i++) {
                int cell = gridWrittenCells[i];
                slotAtCell[cell] = 0;
                flagsAtCell[cell] = 0;
            }
            gridWrittenCount = 0;
        }
        if (gridWrittenCells.length < writeBound) {
            gridWrittenCells = new int[writeBound];
        }
    }

    private int coordTableSizeX = -1;
    private int coordTableSizeY = -1;
    private int coordTableSizeZ = -1;

    /**
     * Rebuilds the per-cell coordinate tables for the current grid shape (D-3).
     * The tables are a pure function of the grid shape (sizeX/Y/Z): cell index
     * decomposes as x + sizeX * (z + sizeZ * y) regardless of which sections are
     * resident. Grid rebuilds run on every store generation change (during flight
     * that is most frames), so skip the rewrite when the shape is unchanged.
     */
    private void buildCellCoordTables() {
        if (coordTableSizeX == gridSizeX && coordTableSizeY == gridSizeY
                && coordTableSizeZ == gridSizeZ && cellCoordX.length >= gridVolume) {
            return;
        }
        coordTableSizeX = gridSizeX;
        coordTableSizeY = gridSizeY;
        coordTableSizeZ = gridSizeZ;
        if (cellCoordX.length < gridVolume) {
            cellCoordX = new byte[gridVolume];
            cellCoordY = new byte[gridVolume];
            cellCoordZ = new byte[gridVolume];
        }
        int cell = 0;
        for (int y = 0; y < gridSizeY; y++) {
            for (int z = 0; z < gridSizeZ; z++) {
                for (int x = 0; x < gridSizeX; x++) {
                    cellCoordX[cell] = (byte) x;
                    cellCoordY[cell] = (byte) y;
                    cellCoordZ[cell] = (byte) z;
                    cell++;
                }
            }
        }
    }

    /** Starts a BFS run: advances the epoch so every cell's stored mask reads as 0. */
    private void beginBfs() {
        if (visitedEpoch.length < gridVolume) {
            visitedEpoch = new int[gridVolume];
            cellAperture = new long[gridVolume];
            apertureEpoch = new int[gridVolume];
            bfsEpoch = 0;
        }
        if (bfsEpoch == Integer.MAX_VALUE) {
            java.util.Arrays.fill(visitedEpoch, 0);
            java.util.Arrays.fill(apertureEpoch, 0);
            bfsEpoch = 0;
        }
        bfsEpoch++;
    }

    private void beginRegionFrustumCache() {
        regionMinX = gridMinX >> 3;
        regionMinY = gridMinY >> 2;
        regionMinZ = gridMinZ >> 3;
        regionSizeX = ((gridMinX + gridSizeX - 1) >> 3) - regionMinX + 1;
        int regionSizeY = ((gridMinY + gridSizeY - 1) >> 2) - regionMinY + 1;
        regionSizeZ = ((gridMinZ + gridSizeZ - 1) >> 3) - regionMinZ + 1;
        int rVol = regionSizeX * regionSizeY * regionSizeZ;
        if (regionFrustumEpoch.length < rVol) {
            regionFrustumVerdict = new byte[rVol];
            regionFrustumEpoch = new int[rVol];
            regionFrustumStamp = 0;
        }
        if (regionFrustumStamp == Integer.MAX_VALUE) {
            java.util.Arrays.fill(regionFrustumEpoch, 0);
            regionFrustumStamp = 0;
        }
        regionFrustumStamp++;
    }

    private byte classifySectionRegion(FrustumPlanes frustum, CameraPose pose,
                                       int worldX, int worldY, int worldZ) {
        int rx = (worldX >> 3) - regionMinX;
        int ry = (worldY >> 2) - regionMinY;
        int rz = (worldZ >> 3) - regionMinZ;
        int rIdx = (ry * regionSizeZ + rz) * regionSizeX + rx;
        if (regionFrustumEpoch[rIdx] == regionFrustumStamp) {
            return regionFrustumVerdict[rIdx];
        }
        byte verdict = (byte) TerrainCullStage.classifyRegion(
                frustum, pose, worldX & ~7, worldY & ~3, worldZ & ~7);
        regionFrustumEpoch[rIdx] = regionFrustumStamp;
        regionFrustumVerdict[rIdx] = verdict;
        return verdict;
    }

    private int visitedMask(int cell) {
        return visitedEpoch[cell] == bfsEpoch ? visitedOutDirs[cell] & 0x3F : 0;
    }

    private void storeVisitedMask(int cell, int mask) {
        int existing = visitedEpoch[cell] == bfsEpoch ? (visitedOutDirs[cell] & 0xC0) : 0;
        visitedEpoch[cell] = bfsEpoch;
        visitedOutDirs[cell] = (byte) (existing | (mask & 0x3F));
    }

    private int enqueue(int tail, int cell, int entryFace, int dirsVisited) {
        if (tail == queue.length) {
            queue = Arrays.copyOf(queue, queue.length * 2);
        }
        queue[tail] = (cell & 0x7FFFFF) | ((entryFace & 7) << 23) | ((dirsVisited & 0x3F) << 26);
        return tail + 1;
    }

    private static boolean setBit(int[] bits, int slot) {
        int w = slot >>> 5;
        int m = 1 << (slot & 31);
        if ((bits[w] & m) != 0) {
            return false;
        }
        bits[w] |= m;
        return true;
    }

    private static void fillAllVisible(int[] bits, int count) {
        int fullWords = count >>> 5;
        Arrays.fill(bits, 0, fullWords, ~0);
        int rem = count & 31;
        if (rem != 0) {
            bits[fullWords] = (1 << rem) - 1;
        }
    }
}
