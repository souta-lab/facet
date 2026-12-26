package org.soutalab.facet.vulkan.terrain.lane1;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;

/**
 * Everything Culling CPU-side coordinator for shared Hi-Z occlusion results across Lane 1 sections
 * and Lane 2 entities / block entities (ledger R-19 / R-173).
 *
 * <p>Zero-stall design: GPU compute writes 1-bit-per-item visibility masks into per-frame-slot
 * host-visible buffers during {@code recordCullDispatch}. Results are drained only when the same
 * frame slot returns after {@code FrameSubmissionScheduler} has already waited on its fence, so
 * CPU readback never stalls the GPU.
 *
 * <p>Conservatism guarantees:
 * <ul>
 *   <li>Hysteresis: an item is reported occluded only after {@link #OCCLUDE_HYSTERESIS} consecutive
 *       occluded GPU verdicts; any single visible verdict or camera guard ({@code hiZGuarded})
 *       immediately resets occlusion state to visible.
 *   <li>Velocity padding: queued AABBs are expanded by {@code 0.5 + max(|v|) * 3.0} blocks so fast
 *       entities emerging from behind walls over the 2-frame async pipeline are not popped.
 *   <li>Hard exemptions: boxes within {@link #NEAR_CAMERA_EXEMPT_BLOCKS} blocks of the camera,
 *       sections within 1 section of the camera, infinite/non-finite boxes, and boxes larger than
 *       {@link #MAX_BOX_EXTENT} blocks on any axis are always visible.
 * </ul>
 *
 * <p>Retest cadence (issue #429 section 1, time dispersion): subjects are not re-tested every
 * frame. A static block entity retests every {@link #BLOCK_ENTITY_RETEST_FRAMES} frames, a
 * normal entity every {@link #ENTITY_RETEST_FRAMES} frames, and an occluded subject at twice
 * its class interval; the first test of a subject spreads its phase by the subject key's hash
 * so bulk appearances do not synchronize. Subjects in the fast band
 * ({@link #FAST_SPEED_BLOCKS_PER_FRAME}) retest every frame. Between tests the previous
 * verdict stands, and when the per-frame budget ({@link #MAX_OCCLUSION_BOXES}) is exhausted a
 * due subject simply keeps its previous verdict and retries on the next frame - the cadence
 * never turns an untested subject invisible. A block change in a section pulls the occluded
 * block entities in that section and its neighbouring sections due immediately
 * ({@link #noteNeighborhoodChanged}), because the change may have removed their occluder.
 */
public final class OcclusionCullManager {

    /** Maximum number of individual Lane 2 AABBs tested per frame in one GPU compute dispatch. */
    public static final int MAX_OCCLUSION_BOXES = 4096;
    /** Byte size of one box query (vec4 minPos + vec4 maxPos). */
    public static final int BOX_RECORD_BYTES = 32;
    /** Total byte size of the per-slot box query SSBO. */
    public static final long BOX_BUFFER_BYTES = (long) MAX_OCCLUSION_BOXES * BOX_RECORD_BYTES;
    /** Total byte size of the per-slot box visibility bitset SSBO (1 bit per box, 4B aligned). */
    public static final long BOX_BITS_BYTES = ((long) MAX_OCCLUSION_BOXES / 32L) * Integer.BYTES;
    /** Consecutive occluded GPU verdicts required before CPU skips rendering an item. */
    public static final int OCCLUDE_HYSTERESIS = 2;
    /** Retest interval in frames for normal entities (issue #429 section 1). */
    public static final int ENTITY_RETEST_FRAMES = 4;
    /** Retest interval in frames for static block entities (issue #429 section 1). */
    public static final int BLOCK_ENTITY_RETEST_FRAMES = 16;
    /**
     * Speed (max per-axis velocity, in the units the callers pass) at or above which a subject
     * is in the fast band and retests every frame instead of on its class cadence.
     */
    public static final double FAST_SPEED_BLOCKS_PER_FRAME = 0.5;
    /**
     * The key bit that marks a block-entity subject: the forge driver keys block entities as
     * {@code (1L << 37) | BlockPos.toLong()} (bit 37 sits in the unused upper bits of the
     * 12-bit Y field), while entity keys are unsigned entity IDs with the high bits clear.
     */
    public static final long BLOCK_ENTITY_KEY_BIT = 1L << 37;
    /** Camera-proximity exemption radius in blocks for individual boxes. */
    public static final double NEAR_CAMERA_EXEMPT_BLOCKS = 6.0;
    private static final double NEAR_CAMERA_EXEMPT_SQ =
            NEAR_CAMERA_EXEMPT_BLOCKS * NEAR_CAMERA_EXEMPT_BLOCKS;
    /** Any box larger than this on any axis is exempt (bosses, beacons, large multiblocks). */
    public static final double MAX_BOX_EXTENT = 32.0;
    private static final double BASE_AABB_MARGIN = 0.5;
    private static final double VELOCITY_LEAD_FRAMES = 3.0;
    private static final byte MAX_STREAK = 8;
    private static final long BOX_TTL_FRAMES = 128L;
    private static final long PRUNE_INTERVAL_FRAMES = 64L;

    private static final int INITIAL_BOX_CAPACITY = 64;

    private final Long2ByteOpenHashMap sectionOccludedStreak = new Long2ByteOpenHashMap();
    /** Single hash table mapping objectKey -> dense slot index in the parallel box state arrays. */
    private final Long2IntOpenHashMap boxIndex = new Long2IntOpenHashMap();
    private long[] boxKeys = new long[INITIAL_BOX_CAPACITY];
    private byte[] boxStreak = new byte[INITIAL_BOX_CAPACITY];
    private long[] boxLastSeen = new long[INITIAL_BOX_CAPACITY];
    /** Frame at which a subject's next GPU retest falls due (the cadence schedule). */
    private long[] boxNextTest = new long[INITIAL_BOX_CAPACITY];
    /** Frame of a subject's most recent actual GPU test; Long.MIN_VALUE while never tested. */
    private long[] boxLastTest = new long[INITIAL_BOX_CAPACITY];
    private int boxCount;
    /** Number of slots with {@code boxStreak[i] > 0} (matches {@code trackedBoxes} in census). */
    private int occludedTrackedBoxes;

    // Pending individual AABB queries gathered on the render thread for the next cull dispatch.
    private final long[] pendingKeys = new long[MAX_OCCLUSION_BOXES];
    private final double[] pendingBounds = new double[MAX_OCCLUSION_BOXES * 6];
    private int pendingCount;

    private long currentFrameId;
    private double camX;
    private double camY;
    private double camZ;
    private int camSectionX;
    private int camSectionY;
    private int camSectionZ;
    private boolean occlusionActive;

    // FACET_OCCLUSION_CENSUS counters (q-facet-v041-0059): cumulative since construction or
    // the last clearWorld. Until this census existed, no reading anywhere said how many
    // subjects the manager actually culled, so the entity-culling acceptance leg had to
    // judge "culling is happening" from presentation evidence plus code seats instead of a
    // number (LEG-ENTITY-CULLING-ACCEPT-2026-12-04 handover). The counters are deliberately
    // NOT reset when occlusion toggles inactive (a teleport guard clearing the streaks must
    // not erase the run's evidence); only a world change starts a new census.
    private long censusBoxVerdicts;
    private long censusBoxOccluded;
    private long censusBoxExempt;
    private long censusSectionVerdicts;
    private long censusSectionOccluded;
    private long censusBoxTests;
    private long censusBoxGpuOccluded;
    private long censusSectionTests;
    private long censusSectionGpuOccluded;
    // W-2 coverage completion (q-facet-shadow-0014, SHADOW-WORKGEN-1206): tested and
    // culled already had counters (boxTests / boxGpuOccluded and the section pair), but
    // nothing counted a GPU test that came back visible (passed), and nothing counted
    // a due subject turned away by the per-frame test budget, so a leg could not tell
    // "tested, everything passed" from "never tested", nor see the budget silently
    // standing in for a verdict. passed is counted at the same drain seats as the
    // occluded side, so tested = culled + passed holds by construction.
    private long censusBoxPassed;
    private long censusSectionPassed;
    private long censusBoxBudgetDeferred;
    // Total onFrameBegin frames since construction / the last clearWorld. This - not the
    // occlusion-active frame count - drives the census print (q-facet-v040-0338, K-9):
    // driving the print from the active window made exactly the runs the Hi-Z counters
    // below exist to discriminate (Hi-Z never active / always guarded) print nothing.
    private long censusFrames;
    // Hi-Z discrimination counters (q-facet-v040-0321): these two count the raw
    // onFrameBegin inputs independently of the occlusionActive verdict, so a leg can tell
    // "Hi-Z never active" / "always guarded" apart from "active but nothing occluded".
    private long censusHiZActiveFrames;
    private long censusHiZGuardedFrames;
    /**
     * The vanilla Hi-Z adaptive gate whose counters ride along in the census line
     * (q-facet-v040-1695). Bound once by the owning frontend; {@code null} in
     * standalone use (tests), in which case the census omits the gate fragment.
     */
    private VanillaHiZAdaptiveGate hiZGate;

    public OcclusionCullManager() {
        sectionOccludedStreak.defaultReturnValue((byte) 0);
        boxIndex.defaultReturnValue(-1);
    }

    private int getOrCreateBox(long key) {
        int idx = boxIndex.get(key);
        if (idx >= 0) {
            return idx;
        }
        idx = boxCount++;
        if (idx >= boxKeys.length) {
            int next = boxKeys.length << 1;
            boxKeys = Arrays.copyOf(boxKeys, next);
            boxStreak = Arrays.copyOf(boxStreak, next);
            boxLastSeen = Arrays.copyOf(boxLastSeen, next);
            boxNextTest = Arrays.copyOf(boxNextTest, next);
            boxLastTest = Arrays.copyOf(boxLastTest, next);
        }
        boxKeys[idx] = key;
        boxStreak[idx] = 0;
        boxLastSeen[idx] = Long.MIN_VALUE;
        boxNextTest[idx] = Long.MIN_VALUE;
        boxLastTest[idx] = Long.MIN_VALUE;
        boxIndex.put(key, idx);
        return idx;
    }

    private void removeBoxAt(int idx) {
        if (boxStreak[idx] > 0) {
            occludedTrackedBoxes--;
        }
        long removedKey = boxKeys[idx];
        int last = --boxCount;
        if (idx != last) {
            long movedKey = boxKeys[last];
            boxKeys[idx] = movedKey;
            boxStreak[idx] = boxStreak[last];
            boxLastSeen[idx] = boxLastSeen[last];
            boxNextTest[idx] = boxNextTest[last];
            boxLastTest[idx] = boxLastTest[last];
            boxIndex.put(movedKey, idx);
        }
        boxIndex.remove(removedKey);
    }

    /** Packs section coordinates into a 64-bit key (21 bits each signed). */
    public static long sectionKey(int sx, int sy, int sz) {
        return ((long) (sx & 0x1FFFFF) << 42)
                | ((long) (sy & 0x1FFFFF) << 21)
                | (sz & 0x1FFFFFL);
    }

    /**
     * Advances frame state. When {@code hiZActive} is false or {@code hiZGuarded} fired (teleport,
     * FOV jump, resize), all occlusion streaks are cleared so nothing can stay spuriously culled.
     */
    public void onFrameBegin(long frameId, boolean hiZActive, boolean hiZGuarded,
                             double camX, double camY, double camZ) {
        this.currentFrameId = frameId;
        this.camX = camX;
        this.camY = camY;
        this.camZ = camZ;
        this.camSectionX = Math.floorDiv((int) Math.floor(camX), 16);
        this.camSectionY = Math.floorDiv((int) Math.floor(camY), 16);
        this.camSectionZ = Math.floorDiv((int) Math.floor(camZ), 16);
        this.occlusionActive = hiZActive && !hiZGuarded;
        if (hiZActive) {
            censusHiZActiveFrames++;
        }
        if (hiZGuarded) {
            censusHiZGuardedFrames++;
        }
        long frame = ++this.censusFrames;
        if (censusDue(frame) && (frame == 1L || org.soutalab.facet.vulkan.PeriodicLog.enabled())) {
            org.soutalab.facet.vulkan.FacetLogLimiter.emit("[Facet] FACET_OCCLUSION_CENSUS " + censusSummary());
        }
        if (!this.occlusionActive) {
            sectionOccludedStreak.clear();
            boxIndex.clear();
            boxCount = 0;
            occludedTrackedBoxes = 0;
            pendingCount = 0;
        } else if ((frameId % PRUNE_INTERVAL_FRAMES) == 0L && boxCount > 0) {
            int i = 0;
            while (i < boxCount) {
                long lastSeen = boxLastSeen[i];
                if (lastSeen != Long.MIN_VALUE && frameId - lastSeen > BOX_TTL_FRAMES) {
                    removeBoxAt(i);
                } else {
                    i++;
                }
            }
        }
    }

    /** Removes occlusion streak for an unloaded/removed section. */
    public void removeSection(int sx, int sy, int sz) {
        sectionOccludedStreak.remove(sectionKey(sx, sy, sz));
    }

    /** Clears all cached occlusion state on world change. */
    public void clearWorld() {
        sectionOccludedStreak.clear();
        boxIndex.clear();
        boxCount = 0;
        occludedTrackedBoxes = 0;
        pendingCount = 0;
        occlusionActive = false;
        censusBoxVerdicts = 0L;
        censusBoxOccluded = 0L;
        censusBoxExempt = 0L;
        censusSectionVerdicts = 0L;
        censusSectionOccluded = 0L;
        censusBoxTests = 0L;
        censusBoxGpuOccluded = 0L;
        censusSectionTests = 0L;
        censusSectionGpuOccluded = 0L;
        censusBoxPassed = 0L;
        censusSectionPassed = 0L;
        censusBoxBudgetDeferred = 0L;
        censusFrames = 0L;
        censusHiZActiveFrames = 0L;
        censusHiZGuardedFrames = 0L;
    }

    /** Frames between FACET_OCCLUSION_CENSUS prints after the first one. */
    static final long CENSUS_INTERVAL_FRAMES = 600L;

    /**
     * Whether the {@code frameIndex}-th (1-based) frame of any kind prints the census
     * line: the first frame (the startup reading) and every
     * {@link #CENSUS_INTERVAL_FRAMES} frames after that (the periodic summary). The index
     * counts every onFrameBegin frame, active or not, so a run where Hi-Z never activates
     * still prints its hiZActiveFrames=0 reading (q-facet-v040-0338, K-9).
     * Package-private and static so the cadence is pinned by a contract test.
     */
    static boolean censusDue(long frameIndex) {
        return frameIndex == 1L || frameIndex % CENSUS_INTERVAL_FRAMES == 0L;
    }

    /**
     * The FACET_OCCLUSION_CENSUS body: cumulative verdict and GPU-test counts plus the
     * instantaneous tracked/occluded subject counts, in the key=value shape a leg reads
     * from the log. {@code boxOccluded} / {@code sectionOccluded} are the readings that
     * answer the acceptance question "is anything actually being culled" directly;
     * {@code boxPassed} / {@code sectionPassed} are the coverage complement of the
     * GPU-occluded counts (tested = culled + passed), and {@code boxBudgetDeferred}
     * counts the due subjects the per-frame test budget turned away untested (W-2);
     * {@code occludedBoxes} / {@code occludedSections} are the same fact as a snapshot of
     * the subjects currently over the hysteresis threshold. When the owning frontend
     * has bound its vanilla Hi-Z adaptive gate ({@link #bindVanillaHiZGate}), the line
     * ends with the gate's fragment ({@code hiZGateState} / {@code hiZGateBuildsAllowed}
     * / {@code hiZGateBuildsSkipped} / {@code hiZGateLowYieldStreak}), which is what
     * makes the vanilla Hi-Z build cost per run readable at all (q-facet-v040-1695).
     */

    /** Binds the vanilla Hi-Z adaptive gate whose state the census line reports. */
    public void bindVanillaHiZGate(VanillaHiZAdaptiveGate gate) {
        this.hiZGate = gate;
    }
    public String censusSummary() {
        int occludedBoxes = 0;
        for (int i = 0; i < boxCount; i++) {
            if (boxStreak[i] >= OCCLUDE_HYSTERESIS) {
                occludedBoxes++;
            }
        }
        int occludedSections = 0;
        for (byte streak : sectionOccludedStreak.values()) {
            if (streak >= OCCLUDE_HYSTERESIS) {
                occludedSections++;
            }
        }
        String summary = String.format(java.util.Locale.ROOT,
                "frame=%d boxVerdicts=%d boxOccluded=%d boxExempt=%d"
                        + " sectionVerdicts=%d sectionOccluded=%d"
                        + " boxTests=%d boxGpuOccluded=%d boxPassed=%d"
                        + " sectionTests=%d sectionGpuOccluded=%d sectionPassed=%d"
                        + " boxBudgetDeferred=%d"
                        + " hiZActiveFrames=%d hiZGuardedFrames=%d"
                        + " trackedBoxes=%d occludedBoxes=%d"
                        + " trackedSections=%d occludedSections=%d",
                currentFrameId,
                censusBoxVerdicts, censusBoxOccluded, censusBoxExempt,
                censusSectionVerdicts, censusSectionOccluded,
                censusBoxTests, censusBoxGpuOccluded,
                censusBoxPassed,
                censusSectionTests, censusSectionGpuOccluded,
                censusSectionPassed, censusBoxBudgetDeferred,
                censusHiZActiveFrames, censusHiZGuardedFrames,
                occludedTrackedBoxes, occludedBoxes,
                sectionOccludedStreak.size(), occludedSections);
        return hiZGate == null ? summary : summary + " " + hiZGate.censusFragment();
    }

    /** Counts one streak-based box verdict and returns the visibility answer for it. */
    private boolean boxVerdict(boolean occluded) {
        censusBoxVerdicts++;
        if (occluded) {
            censusBoxOccluded++;
        }
        return !occluded;
    }

    /**
     * A block change inside section {@code (sx, sy, sz)} may have removed the occluder of a
     * block entity currently reported occluded in that section or a neighbouring one - an
     * occluder at a section border hides subjects just across it - so those subjects are
     * pulled due for a retest on the current frame instead of waiting out the doubled
     * occluded cadence (issue #429 section 1: block entities retest on nearby block changes
     * as well as on their interval). Only occluded block-entity records are scanned - a
     * visible subject's verdict cannot be revealed stale by a removed occluder - and no
     * verdict itself is changed here; the retest decides.
     */
    public void noteNeighborhoodChanged(int sx, int sy, int sz) {
        if (!occlusionActive || occludedTrackedBoxes == 0) {
            return;
        }
        for (int i = 0; i < boxCount; i++) {
            long key = boxKeys[i];
            if ((key & BLOCK_ENTITY_KEY_BIT) == 0L
                    || boxStreak[i] < OCCLUDE_HYSTERESIS) {
                continue;
            }
            long pos = key & ~BLOCK_ENTITY_KEY_BIT;
            int bx = signExtend26(pos >> 38);
            int by = (int) ((pos >> 26) & 0xFFFL);
            int bz = signExtend26(pos);
            if (Math.abs((bx >> 4) - sx) <= 1
                    && Math.abs((by >> 4) - sy) <= 1
                    && Math.abs((bz >> 4) - sz) <= 1) {
                boxNextTest[i] = currentFrameId;
            }
        }
    }

    /** Sign-extends the low 26 bits of {@code bits} (a BlockPos coordinate field). */
    private static int signExtend26(long bits) {
        int value = (int) (bits & 0x3FFFFFFL);
        return value >= (1 << 25) ? value - (1 << 26) : value;
    }

    /**
     * Counts how many of the first {@code count} bits in {@code visibleBits} are clear (0 = GPU-occluded)
     * using one 32-bit word load and hardware popcount per 32 entries.
     */
    public static int countGpuOccludedBits(MemorySegment visibleBits, int count) {
        if (visibleBits == null || count <= 0) {
            return 0;
        }
        int occluded = 0;
        int fullWords = count >>> 5;
        for (int w = 0; w < fullWords; w++) {
            int word = visibleBits.get(ValueLayout.JAVA_INT, (long) w * Integer.BYTES);
            if (word != -1) {
                occluded += Integer.bitCount(~word);
            }
        }
        int rem = count & 31;
        if (rem > 0) {
            int mask = (1 << rem) - 1;
            int word = visibleBits.get(ValueLayout.JAVA_INT, (long) fullWords * Integer.BYTES);
            occluded += Integer.bitCount((~word) & mask);
        }
        return occluded;
    }

    /**
     * Drains section visibility bits written by a previously completed {@code CULL_COMPUTE}
     * dispatch on the now-reused frame slot.
     */
    public void drainSectionVisibility(MemorySegment visibleBits, long[] slotSectionKeys, int count) {
        if (!occlusionActive || visibleBits == null || slotSectionKeys == null || count <= 0) {
            return;
        }
        int limit = Math.min(count, slotSectionKeys.length);
        boolean emptyStreak = sectionOccludedStreak.isEmpty();
        for (int base = 0; base < limit; base += 32) {
            int word = visibleBits.get(ValueLayout.JAVA_INT, (long) (base >>> 5) * Integer.BYTES);
            int end = Math.min(base + 32, limit);
            int bits = end - base;
            int fullMask = bits == 32 ? -1 : ((1 << bits) - 1);
            if ((word & fullMask) == fullMask && emptyStreak) {
                for (int i = base; i < end; i++) {
                    if (slotSectionKeys[i] != Long.MIN_VALUE) {
                        censusSectionTests++;
                        censusSectionPassed++;
                    }
                }
                continue;
            }
            for (int i = base; i < end; i++) {
                long key = slotSectionKeys[i];
                if (key == Long.MIN_VALUE) {
                    continue;
                }
                boolean visible = (word & (1 << (i - base))) != 0;
                censusSectionTests++;
                if (visible) {
                    censusSectionPassed++;
                    if (!emptyStreak) {
                        sectionOccludedStreak.remove(key);
                    }
                } else {
                    censusSectionGpuOccluded++;
                    byte prev = sectionOccludedStreak.get(key);
                    if (prev < MAX_STREAK) {
                        sectionOccludedStreak.put(key, (byte) (prev + 1));
                        emptyStreak = false;
                    }
                }
            }
        }
    }

    /**
     * Drains individual box visibility bits written by a previously completed
     * {@code OCCLUSION_BOX_COMPUTE} dispatch on the now-reused frame slot.
     */
    public void drainBoxVisibility(MemorySegment boxVisibleBits, long[] slotBoxKeys, int count) {
        if (!occlusionActive || boxVisibleBits == null || slotBoxKeys == null || count <= 0) {
            return;
        }
        int limit = Math.min(count, slotBoxKeys.length);
        for (int base = 0; base < limit; base += 32) {
            int word = boxVisibleBits.get(ValueLayout.JAVA_INT, (long) (base >>> 5) * Integer.BYTES);
            int end = Math.min(base + 32, limit);
            int bits = end - base;
            int fullMask = bits == 32 ? -1 : ((1 << bits) - 1);
            if ((word & fullMask) == fullMask && occludedTrackedBoxes == 0) {
                censusBoxTests += bits;
                censusBoxPassed += bits;
                continue;
            }
            for (int i = base; i < end; i++) {
                boolean visible = (word & (1 << (i - base))) != 0;
                censusBoxTests++;
                if (visible) {
                    censusBoxPassed++;
                    if (occludedTrackedBoxes > 0) {
                        int idx = boxIndex.get(slotBoxKeys[i]);
                        if (idx >= 0 && boxStreak[idx] > 0) {
                            boxStreak[idx] = 0;
                            occludedTrackedBoxes--;
                        }
                    }
                } else {
                    censusBoxGpuOccluded++;
                    // Existing subjects only, like the visible arm: a subject removed
                    // while its test was in flight (near-camera exemption, TTL prune,
                    // guard/world clear) must not be resurrected by the verdict - a
                    // recreated entry carries lastSeen=Long.MIN_VALUE, which prune
                    // skips, so it would stay tracked forever and a later same-key
                    // subject would inherit its streak. queryBoxVisible creates the
                    // subject before staging, so a live subject is always present.
                    int idx = boxIndex.get(slotBoxKeys[i]);
                    if (idx < 0) {
                        continue;
                    }
                    byte prev = boxStreak[idx];
                    if (prev == 0) {
                        occludedTrackedBoxes++;
                    }
                    if (prev < MAX_STREAK) {
                        boxStreak[idx] = (byte) (prev + 1);
                    }
                }
            }
        }
    }

    /**
     * Whether a section should be considered visible for coarse Lane 2 block-entity / entity
     * skipping. Sections adjacent to the camera are unconditionally exempt.
     */
    public boolean isSectionVisible(int sx, int sy, int sz) {
        if (!occlusionActive) {
            return true;
        }
        censusSectionVerdicts++;
        if (Math.abs(sx - camSectionX) <= 1
                && Math.abs(sy - camSectionY) <= 1
                && Math.abs(sz - camSectionZ) <= 1) {
            return true;
        }
        boolean visible = sectionOccludedStreak.get(sectionKey(sx, sy, sz)) < OCCLUDE_HYSTERESIS;
        if (!visible) {
            censusSectionOccluded++;
        }
        return visible;
    }

    /**
     * Queries whether an individual Lane 2 entity or block entity should be rendered this frame
     * and, when the subject's retest falls due on the cadence (see the class documentation),
     * enqueues its velocity-padded AABB for the next GPU Hi-Z batch test.
     */
    public boolean queryBoxVisible(long objectKey,
                                   double minX, double minY, double minZ,
                                   double maxX, double maxY, double maxZ,
                                   double vx, double vy, double vz) {
        if (!occlusionActive) {
            return true;
        }
        if (!Double.isFinite(minX) || !Double.isFinite(minY) || !Double.isFinite(minZ)
                || !Double.isFinite(maxX) || !Double.isFinite(maxY) || !Double.isFinite(maxZ)) {
            censusBoxExempt++;
            return true;
        }
        double sizeX = maxX - minX;
        double sizeY = maxY - minY;
        double sizeZ = maxZ - minZ;
        if (sizeX <= 0.0 || sizeY <= 0.0 || sizeZ <= 0.0
                || sizeX > MAX_BOX_EXTENT || sizeY > MAX_BOX_EXTENT || sizeZ > MAX_BOX_EXTENT) {
            censusBoxExempt++;
            return true;
        }
        // Camera proximity exemption (distance from camera to AABB).
        double dx = Math.max(0.0, Math.max(minX - camX, camX - maxX));
        double dy = Math.max(0.0, Math.max(minY - camY, camY - maxY));
        double dz = Math.max(0.0, Math.max(minZ - camZ, camZ - maxZ));
        if (dx * dx + dy * dy + dz * dz <= NEAR_CAMERA_EXEMPT_SQ) {
            int existing = boxIndex.get(objectKey);
            if (existing >= 0) {
                removeBoxAt(existing);
            }
            censusBoxExempt++;
            return true;
        }
        int slotIdx = getOrCreateBox(objectKey);
        boxLastSeen[slotIdx] = currentFrameId;
        byte streak = boxStreak[slotIdx];
        boolean occluded = streak >= OCCLUDE_HYSTERESIS;
        long lastTest = boxLastTest[slotIdx];
        if (lastTest == currentFrameId
                && currentFrameId != Long.MIN_VALUE) {
            // Already enqueued for a GPU test this frame (e.g. render pass 0 -> pass 1);
            // avoid duplicate tests that would double-increment boxOccludedStreak and
            // break hysteresis. A subject that was merely queried while not due is NOT a
            // duplicate: a neighborhood change later in the same frame can still pull it
            // due and have it tested (see noteNeighborhoodChanged).
            return boxVerdict(occluded);
        }
        double speed = Math.max(Math.abs(vx), Math.max(Math.abs(vy), Math.abs(vz)));
        if (!Double.isFinite(speed)) {
            speed = 0.0;
        }
        // Time-dispersed retest cadence (issue #429 section 1): between due frames the
        // previous verdict stands and no GPU test is spent on the subject.
        if (currentFrameId < boxNextTest[slotIdx]) {
            return boxVerdict(occluded);
        }
        if (pendingCount >= MAX_OCCLUSION_BOXES) {
            // The frame's test budget is exhausted: keep the previous verdict (the safe
            // side) and retry on the next frame instead of dropping the subject's schedule.
            censusBoxBudgetDeferred++;
            boxNextTest[slotIdx] = currentFrameId + 1L;
            return boxVerdict(occluded);
        }
        double pad = BASE_AABB_MARGIN + Math.min(speed * VELOCITY_LEAD_FRAMES, 8.0);
        int idx = pendingCount++;
        pendingKeys[idx] = objectKey;
        int base = idx * 6;
        pendingBounds[base] = minX - pad;
        pendingBounds[base + 1] = minY - pad;
        pendingBounds[base + 2] = minZ - pad;
        pendingBounds[base + 3] = maxX + pad;
        pendingBounds[base + 4] = maxY + pad;
        pendingBounds[base + 5] = maxZ + pad;
        int interval = retestInterval(objectKey, occluded, speed);
        if (lastTest == Long.MIN_VALUE) {
            // First test of this subject: spread the phase by the key's hash so subjects
            // that appeared in bulk do not all fall due on the same frame forever.
            boxNextTest[slotIdx] = currentFrameId + Math.max(1, interval - phaseOf(objectKey, interval));
        } else {
            boxNextTest[slotIdx] = currentFrameId + interval;
        }
        boxLastTest[slotIdx] = currentFrameId;
        return boxVerdict(occluded);
    }

    /** The retest interval for a subject: fast band every frame, else the class interval, doubled while occluded. */
    private static int retestInterval(long objectKey, boolean occluded, double speed) {
        if (speed >= FAST_SPEED_BLOCKS_PER_FRAME) {
            return 1;
        }
        int base = (objectKey & BLOCK_ENTITY_KEY_BIT) != 0L
                ? BLOCK_ENTITY_RETEST_FRAMES
                : ENTITY_RETEST_FRAMES;
        return occluded ? base * 2 : base;
    }

    /** The phase offset of a subject's first retest inside its interval, from the key's hash. */
    private static int phaseOf(long objectKey, int interval) {
        if (interval <= 1) {
            return 0;
        }
        long hash = objectKey ^ (objectKey >>> 32);
        return (int) Math.floorMod(hash, (long) interval);
    }

    /**
     * Stages all pending box queries into the slot's host-visible SSBO as previous-camera-relative
     * float4 pairs and clears the pending queue. Returns the number of staged boxes.
     */
    public int stageBoxQueries(MemorySegment dstBoxes, long[] outSlotKeys,
                               double prevCamX, double prevCamY, double prevCamZ) {
        int count = pendingCount;
        pendingCount = 0;
        if (count <= 0 || !occlusionActive) {
            return 0;
        }
        for (int i = 0; i < count; i++) {
            outSlotKeys[i] = pendingKeys[i];
            int b = i * 6;
            long off = (long) i * BOX_RECORD_BYTES;
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off, (float) (pendingBounds[b] - prevCamX));
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 4L, (float) (pendingBounds[b + 1] - prevCamY));
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 8L, (float) (pendingBounds[b + 2] - prevCamZ));
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 12L, 0.0f);
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 16L, (float) (pendingBounds[b + 3] - prevCamX));
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 20L, (float) (pendingBounds[b + 4] - prevCamY));
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 24L, (float) (pendingBounds[b + 5] - prevCamZ));
            dstBoxes.set(ValueLayout.JAVA_FLOAT, off + 28L, 0.0f);
        }
        return count;
    }

    public boolean isOcclusionActive() {
        return occlusionActive;
    }

    public int pendingBoxCount() {
        return pendingCount;
    }
}
