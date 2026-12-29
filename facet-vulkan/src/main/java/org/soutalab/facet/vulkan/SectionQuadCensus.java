package org.soutalab.facet.vulkan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * R-125 instruments 2, 4 and 5: the per-section readings for the watched sections, printed
 * in the verification summary next to {@link FaceTableCensus}.
 * <p>
 * Three readings share the watch list (the {@code facet.debug.quadCensusSections}
 * property: {@code ;}-separated {@code x,y,z} section coordinates, default empty
 * (opt-in) - no section is watched until the property names it; arming
 * {@code 14,3,12;13,2,13} watches the XA exhibit's defective section and its
 * neighbour):
 * <ul>
 *   <li><b>Slab quad census (instrument 2).</b> The section store reads back the axis quads
 *   it just wrote for a watched section and aggregates them by (cellU, cellV, texture).
 *   This is candidate B's discriminator: the face table says which cell a (state, dir)
 *   must carry, so a slab whose aggregation names a different cell - above all the missing
 *   sprite's cell - proves the stored geometry disagrees with the table, while agreement
 *   clears the whole baking side on data, not on argument. The same read-back also
 *   aggregates the quads' position shape - (texture, axis, negativeFacing, minY,
 *   extentV) - because the stone-wall defect (a placed block drawn displaced and
 *   stretched while its cell aggregation stayed correct) is invisible to the cell
 *   aggregation alone: the position fields are exactly what it never recorded.</li>
 *   <li><b>Build generation stamp (instrument 4).</b> The driver notes the face-table
 *   generation and the world tick at each accepted upload of a watched section, so a
 *   claim that one resident section mixes geometry from two face-table generations
 *   (R-124) is checkable against the stamp instead of being inferred from symptoms.</li>
 *   <li><b>Path census (instrument 5).</b> The mesher counts, per watched state, how many
 *   quads a build of a watched section emitted on the axis path versus the general path.
 *   The diagnosis showed the watched block is canonical on all six directions, so any
 *   general-path emission for it is itself a finding.</li>
 * </ul>
 * All three readings are replaced wholesale by the next build/upload of the section and
 * cleared when the store removes it, so what prints is always the resident section's own
 * latest state - never an accumulation across builds.
 * <p>
 * The R-125 sampling diagnosis (R125-SAMPLING-DIAGNOSIS-2026-11-29 section 4) added three
 * presentation-time readings on the same watch list, because every static link of the
 * sampling chain proved consistent and the seat can only live in a quantity no existing
 * instrument observed at presentation time:
 * <ul>
 *   <li><b>Presented slab re-read.</b> At the census' print seat the store re-reads the
 *   range the section's <em>current</em> descriptor points at and aggregates it with the
 *   same key as the upload reading. A bucket the upload reading does not have proves an
 *   overwrite after upload (the slab itself changed under the descriptor); agreement
 *   clears the slab at presentation time, not just at upload time.</li>
 *   <li><b>Issued commands.</b> The commands actually issued for the watched section's
 *   slot - (firstQuad, quadCount, stream) per layer - captured on the CPU path at the
 *   draw stage's emit loop and on the GPU cull path by reading the previous dispatch's
 *   command buffer back. A firstQuad/count that disagrees with the descriptor and its
 *   layer ranges names the command generation as the seat.</li>
 *   <li><b>Atlas bind record.</b> Every image-descriptor write the terrain frontend
 *   performs, as (slot, atlas view handle, atlas key, sampler maxLod), beside the latest
 *   (view, key) pair the passes observed. The key carries the texture's generation, so a
 *   generation change with no following rewrite for a slot is the raw-handle-only
 *   rewrite key of Lane1TerrainFrontend firing as a live defect.</li>
 * </ul>
 * <p>
 * The R-125 sampling instrument (R125-SAMPLING-SEAT-HUNT-2026-11-30 section 4, Part C)
 * adds, behind {@code facet.debug.sampledTexelCapture}:
 * <ul>
 *   <li><b>Presented general re-read.</b> The general stream's counterpart of the
 *   presented slab re-read - the axis readings never observed the general range at
 *   all. Cells are resolved through the sprite-rectangle table (a general quad names
 *   a texture index, not a cell), in the same aggregation shape as the axis side, so
 *   the path census' build counts and the presented residency can be compared
 *   directly.</li>
 *   <li><b>Generation correspondence.</b> The store generation each watched residency
 *   was established under, printed against the generation the presented re-reads
 *   observe: a mesh/upload divergence (a build that never reached residency, or a
 *   residency replaced after the build) separates the two numbers.</li>
 *   <li><b>Store state.</b> The store's refusal counters and current generation,
 *   attached to this summary's tail by the frontend at the print seat.</li>
 * </ul>
 * The R-143 attribution reading adds, beside the path counts, the mesher's per-build
 * general emissions keyed by (state, textureIndex) with emitted/culled counts
 * ({@code emittedGeneral}): the path census alone could not say which texture index
 * a watched state's emitted quads carried, so a state whose pool quads are correct
 * yet whose residency samples the missing sprite stayed unattributable.
 */
public final class SectionQuadCensus {

    /** How many aggregation entries the summary prints per section (the rest is counted). */
    private static final int TOP_ENTRIES = 16;

    /** The watched section keys, sorted for binary search: the gate runs per section event, so it stays allocation-free. */
    private static volatile long[] WATCHED = parseWatchSpec(watchSpecProperty());

    /**
     * The watch-list property's own value (empty unless set). Read as a direct
     * property, not through the consolidated probes list: the spec itself is
     * comma-bearing ({@code x,y,z} triples), and the probes tokenizer splits on
     * commas, so the R-352 consolidation silently disarmed this instrument -
     * the knob was set in leg after leg and no section was ever watched
     * (LEG-R143-CENSUS-2026-12-02 section 3). The key is registered in
     * {@code FacetDebugFlags.REGISTERED_PROPERTIES} and read directly, the
     * pre-consolidation arming form.
     */
    private static String watchSpecProperty() {
        return System.getProperty("facet.debug.quadCensusSections", "");
    }

    /** Parses a watch spec into the sorted key array the gate binary-searches. */
    private static long[] parseWatchSpec(String spec) {
        return parseWatched(spec).stream().mapToLong(Long::longValue).sorted().toArray();
    }

    /** Test seam: replaces the watch list with the parsed spec (the property's own shape). */
    public static void setWatchedForTest(String spec) {
        WATCHED = parseWatchSpec(spec);
    }

    /** Test seam: restores the watch list to the property value (empty unless set). */
    public static void resetWatchedForTest() {
        WATCHED = parseWatchSpec(watchSpecProperty());
    }

    /** Slab aggregation per section key: aggKey -> quad count. */
    private static final Map<Long, Map<Long, Integer>> SLABS = new HashMap<>();
    /** Slab position-shape aggregation per section key: shapeKey -> quad count. */
    private static final Map<Long, Map<Long, Integer>> SLAB_SHAPES = new HashMap<>();
    /** Total axis quads in the slab reading, per section key. */
    private static final Map<Long, Integer> SLAB_TOTALS = new HashMap<>();
    /** {faceDataGen, worldTick} per section key. */
    private static final Map<Long, long[]> STAMPS = new HashMap<>();
    /** Path counts per section key: stateId -> {axis, general}. */
    private static final Map<Long, Map<Integer, long[]>> PATHS = new HashMap<>();
    /** R-143 attribution: per watched section, the mesher's general emissions keyed by
     * (state &lt;&lt; 32 | textureIndex) with {emitted, culled} counts. */
    private static final Map<Long, Map<Long, int[]>> EMITTED_GENERAL = new HashMap<>();
    /** Presented re-read aggregation per section key: aggKey -> quad count. */
    private static final Map<Long, Map<Long, Integer>> PRESENTED = new HashMap<>();
    /** Total axis quads in the presented re-read, per section key. */
    private static final Map<Long, Integer> PRESENTED_TOTALS = new HashMap<>();
    /** Issued commands per section key: (layer * 2 + stream) -> {firstQuad, quadCount, slot}. */
    private static final Map<Long, Map<Integer, long[]>> COMMANDS = new HashMap<>();
    /** Whether a section's issued commands came from the GPU cull path (else the CPU path). */
    private static final Map<Long, Boolean> COMMAND_GPU = new HashMap<>();
    /** Presented general re-read aggregation per section key: aggKey -> quad count (Part C). */
    private static final Map<Long, Map<Long, Integer>> PRESENTED_GENERAL = new HashMap<>();
    /** Total general quads in the presented general re-read, per section key (Part C). */
    private static final Map<Long, Integer> PRESENTED_GENERAL_TOTALS = new HashMap<>();
    /** The store generation each watched residency was established under (Part C). */
    private static final Map<Long, Long> SLAB_GENERATIONS = new HashMap<>();
    /** The store generation the presented re-reads last observed, per section key (Part C). */
    private static final Map<Long, Long> PRESENTED_GENERATIONS = new HashMap<>();
    /** The store's refusal counters and generation at the last print seat (Part C). */
    private static long storeRefusedAxis;
    private static long storeRefusedGeneral;
    private static long storeRefusedAux;
    private static long storeGeneration;
    private static boolean storeReadingsSet;

    /** How many atlas bind writes the summary keeps verbatim (the head, like the write journal). */
    private static final int BIND_HEAD_CAPACITY = 32;
    /** Atlas bind writes in order: {slot, view, key, samplerMaxLod}; only the head is kept. */
    private static final List<long[]> BINDS = new ArrayList<>();
    /** Total atlas bind writes, including the ones past the kept head. */
    private static long bindCount;
    /** The most recent atlas bind write, kept even after the head fills. */
    private static long[] lastBind;
    /** The latest (view, key) a terrain pass observed, beside the bind record. */
    private static long observedView;
    private static long observedKey;
    private static boolean observedSet;

    /** The watched state ids the mesher counts (instrument 5), replaced at each face build. */
    private static volatile int[] watchedStates = new int[0];

    private SectionQuadCensus() {
    }

    /** This census' own section key packing (the store's sectionKey shape). */
    public static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFF) << 42) | ((long) (y & 0xFFFFF) << 22) | (z & 0x3FFFFF);
    }

    /** Parses an {@code x,y,z;x,y,z} watch spec; malformed entries are skipped. */
    public static List<Long> parseWatched(String spec) {
        List<Long> out = new ArrayList<>();
        if (spec == null) {
            return out;
        }
        int entryStart = 0;
        while (entryStart <= spec.length()) {
            int entryEnd = spec.indexOf(';', entryStart);
            if (entryEnd < 0) {
                entryEnd = spec.length();
            }
            parseWatchedEntry(spec, entryStart, entryEnd, out);
            if (entryEnd == spec.length()) {
                break;
            }
            entryStart = entryEnd + 1;
        }
        return out;
    }

    /**
     * One {@code x,y,z} entry between its bounds in the raw spec, read in
     * place: no regex split, no segment copies, no trim copies. Split's
     * trailing empty coordinate segments drop exactly as before, so a
     * trailing comma still watches its section while a fourth coordinate
     * or a missing one still skips the entry.
     */
    private static void parseWatchedEntry(String spec, int start, int end, List<Long> out) {
        while (start < end && isAsciiWhitespace(spec.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(spec.charAt(end - 1))) {
            end--;
        }
        if (start == end) {
            return;
        }
        int[] bounds = new int[6];
        int count = 0;
        int lastNonEmpty = 0;
        int segmentStart = start;
        for (int i = start; i <= end; i++) {
            if (i == end || spec.charAt(i) == ',') {
                if (count < 3) {
                    bounds[count * 2] = segmentStart;
                    bounds[count * 2 + 1] = i;
                }
                count++;
                if (i > segmentStart) {
                    lastNonEmpty = count;
                }
                segmentStart = i + 1;
            }
        }
        if (lastNonEmpty != 3) {
            return;
        }
        try {
            out.add(key(parseAsciiInt(spec, bounds[0], bounds[1]),
                    parseAsciiInt(spec, bounds[2], bounds[3]),
                    parseAsciiInt(spec, bounds[4], bounds[5])));
        } catch (NumberFormatException ignored) {
            // A malformed entry watches nothing; the rest of the list still applies.
        }
    }

    /**
     * Parses an ASCII decimal coordinate. {@code Integer.parseInt} alone
     * also accepts Unicode digits ({@code Character.digit}: fullwidth,
     * Arabic-Indic, Devanagari), so a garbled watch entry armed the
     * census on the canonical section instead of being skipped like a
     * control-padded entry; coordinate digits are ASCII, like the token
     * whitespace below. The optional ASCII sign and leading zeros parse
     * as before, and overflow still throws into the malformed catch.
     * Padding trims ASCII whitespace only (space, tab, CR, LF, VT, FF):
     * property whitespace is ASCII, so a control-padded entry or
     * coordinate is malformed and skipped like an em-space pad, instead
     * of {@code String.trim} removing every control at or below space
     * and landing it as the canonical section.
     */
    private static int parseAsciiInt(String value, int start, int end) {
        while (start < end && isAsciiWhitespace(value.charAt(start))) {
            start++;
        }
        while (end > start && isAsciiWhitespace(value.charAt(end - 1))) {
            end--;
        }
        boolean negative = start < end && value.charAt(start) == '-';
        if (start < end && (value.charAt(start) == '+' || negative)) {
            start++;
        }
        if (start == end) {
            throw new NumberFormatException();
        }
        int result = 0;
        for (int i = start; i < end; i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException();
            }
            int digit = c - '0';
            if (result < (Integer.MIN_VALUE + digit) / 10) {
                throw new NumberFormatException();
            }
            result = result * 10 - digit;
        }
        if (!negative) {
            if (result == Integer.MIN_VALUE) {
                throw new NumberFormatException();
            }
            result = -result;
        }
        return result;
    }

    private static boolean isAsciiWhitespace(char c) {
        return c == ' ' || c == '\t' || c == '\r' || c == '\n' || c == 0x0b || c == '\f';
    }

    public static boolean hasWatchedSections() {
        return WATCHED.length != 0;
    }

    public static boolean isWatched(int x, int y, int z) {
        if (WATCHED.length == 0) return false;
        return Arrays.binarySearch(WATCHED, key(x, y, z)) >= 0;
    }

    /** The aggregation key for one quad: texture in the high bits, then the packed cell. */
    public static long aggKey(int texture, int cellU, int cellV) {
        return ((long) texture << 32) | ((long) (cellV & 0xFFFF) << 16) | (cellU & 0xFFFFL);
    }

    /** Records the slab aggregation the store read back from one upload of a watched section. */
    public static synchronized void noteSlab(int x, int y, int z, Map<Long, Integer> aggregation,
                                             int totalQuads) {
        long k = key(x, y, z);
        SLABS.put(k, new HashMap<>(aggregation));
        SLAB_TOTALS.put(k, totalQuads);
        // A new residency invalidates the issued commands of the previous one: they named
        // the old descriptor's ranges, so the reading returns to absent until a pass
        // issues commands against the new descriptor.
        COMMANDS.remove(k);
        COMMAND_GPU.remove(k);
    }

    /**
     * Records the presented re-read: the aggregation of the range the section's current
     * descriptor points at, taken at the census' print seat (the store's
     * {@code capturePresentedSlab}).
     */
    public static synchronized void notePresentedSlab(int x, int y, int z,
                                                      Map<Long, Integer> aggregation, int totalQuads) {
        long k = key(x, y, z);
        PRESENTED.put(k, new HashMap<>(aggregation));
        PRESENTED_TOTALS.put(k, totalQuads);
    }

    /**
     * Records the presented general re-read (sampling instrument Part C): the general
     * range's aggregation with cells resolved through the sprite-rectangle table, in
     * the same key and shape as the axis readings.
     */
    public static synchronized void notePresentedGeneralSlab(int x, int y, int z,
                                                             Map<Long, Integer> aggregation,
                                                             int totalQuads) {
        long k = key(x, y, z);
        PRESENTED_GENERAL.put(k, new HashMap<>(aggregation));
        PRESENTED_GENERAL_TOTALS.put(k, totalQuads);
    }

    /** Records the store generation one upload established a watched residency under (Part C). */
    public static synchronized void noteSlabGeneration(int x, int y, int z, long generation) {
        SLAB_GENERATIONS.put(key(x, y, z), generation);
    }

    /** Records the store generation the presented re-reads observe for a section (Part C). */
    public static synchronized void notePresentedGeneration(int x, int y, int z, long generation) {
        PRESENTED_GENERATIONS.put(key(x, y, z), generation);
    }

    /**
     * Records the store's refusal counters and current generation for the summary's
     * tail (sampling instrument Part C), noted by the frontend at the print seat.
     */
    public static synchronized void noteStoreReadings(long refusedAxis, long refusedGeneral,
                                                      long refusedAux, long generation) {
        storeRefusedAxis = refusedAxis;
        storeRefusedGeneral = refusedGeneral;
        storeRefusedAux = refusedAux;
        storeGeneration = generation;
        storeReadingsSet = true;
    }

    /**
     * Records one issued command for a watched section's slot. {@code stream} is 0 for the
     * axis stream and 1 for the general stream; {@code gpu} marks the GPU cull path (the
     * command was read back from the cull dispatch's buffer) against the CPU path (the
     * draw stage's emit loop). Entries replace per (layer, stream), so the reading is the
     * latest frame's issuance.
     */
    public static synchronized void noteIssuedCommand(int x, int y, int z, int layer, int stream,
                                                      int firstQuad, int quadCount, int slot,
                                                      boolean gpu) {
        long k = key(x, y, z);
        COMMANDS.computeIfAbsent(k, ignored -> new HashMap<>())
                .put(layer * 2 + stream, new long[]{firstQuad, quadCount, slot});
        COMMAND_GPU.put(k, gpu);
    }

    /**
     * Records one atlas image-descriptor write (the terrain frontend's
     * {@code writeImageDescriptors}): the frame slot, the atlas view handle, the atlas
     * texture's key at that moment (the key carries the texture's generation) and the
     * maxLod of the sampler the write bound.
     */
    public static synchronized void noteAtlasBind(int slot, long view, long key, int samplerMaxLod) {
        long[] entry = {slot, view, key, samplerMaxLod};
        bindCount++;
        lastBind = entry;
        if (BINDS.size() < BIND_HEAD_CAPACITY) {
            BINDS.add(entry);
        }
    }

    /** Records the (view, key) pair the latest terrain pass was handed, beside the bind record. */
    public static synchronized void noteAtlasObserved(long view, long key) {
        observedView = view;
        observedKey = key;
        observedSet = true;
    }

    /** The watched sections as {x, y, z} triples (sign-extended back to section coordinates). */
    public static synchronized List<int[]> watchedSections() {
        List<int[]> out = new ArrayList<>();
        for (long k : WATCHED) {
            out.add(decode(k));
        }
        return out;
    }

    /** One watched key decoded back to section coordinates. */
    private static int[] decode(long k) {
        int x = (int) (k >> 42);
        int y = (int) ((k >> 22) & 0xFFFFF);
        int z = (int) (k & 0x3FFFFF);
        if (x >= (1 << 21)) {
            x -= (1 << 22);
        }
        if (z >= (1 << 21)) {
            z -= (1 << 22);
        }
        return new int[]{x, y, z};
    }

    /** The position-shape key for one quad: texture, axis, facing, minY and V extent. */
    public static long shapeKey(int texture, int axis, boolean negativeFacing, int minY,
                                int extentV) {
        return ((long) texture << 24) | ((long) (axis & 3) << 22)
                | ((long) (negativeFacing ? 1 : 0) << 21) | ((long) (minY & 63) << 15)
                | ((long) ((extentV - 1) & 63) << 9);
    }

    /** Records the position-shape aggregation of the same read-back as {@link #noteSlab}. */
    public static synchronized void noteSlabShape(int x, int y, int z,
                                                  Map<Long, Integer> shapeAggregation) {
        SLAB_SHAPES.put(key(x, y, z), new HashMap<>(shapeAggregation));
    }

    /** Records the build stamp of one accepted upload of a watched section. */
    public static synchronized void noteBuildStamp(int x, int y, int z, int faceDataGen, long worldTick) {
        STAMPS.put(key(x, y, z), new long[]{faceDataGen, worldTick});
    }

    /** Records one build's path counts for a watched section (stateId -> {axis, general}). */
    public static synchronized void notePathCounts(int x, int y, int z, Map<Integer, long[]> counts) {
        Map<Integer, long[]> copy = new HashMap<>();
        for (Map.Entry<Integer, long[]> entry : counts.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        PATHS.put(key(x, y, z), copy);
    }

    /**
     * Records one build's general-emission attribution for a watched section:
     * (state, textureIndex) -&gt; {emitted, culled} (R-143: the path census counts a
     * watched state's emissions but cannot say which texture index the emitted quads
     * carried, so a state whose pool quads are correct yet whose residency samples
     * the missing sprite could not be attributed to a chain link).
     */
    public static synchronized void noteEmittedGeneral(int x, int y, int z,
                                                       Map<Long, int[]> counts) {
        Map<Long, int[]> copy = new HashMap<>();
        for (Map.Entry<Long, int[]> entry : counts.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        EMITTED_GENERAL.put(key(x, y, z), copy);
    }

    /** Drops every reading of a section (the store removed it). */
    public static synchronized void clearSection(int x, int y, int z) {
        long k = key(x, y, z);
        SLABS.remove(k);
        SLAB_SHAPES.remove(k);
        SLAB_TOTALS.remove(k);
        STAMPS.remove(k);
        PATHS.remove(k);
        EMITTED_GENERAL.remove(k);
        PRESENTED.remove(k);
        PRESENTED_TOTALS.remove(k);
        COMMANDS.remove(k);
        COMMAND_GPU.remove(k);
        PRESENTED_GENERAL.remove(k);
        PRESENTED_GENERAL_TOTALS.remove(k);
        SLAB_GENERATIONS.remove(k);
        PRESENTED_GENERATIONS.remove(k);
    }

    /** Drops the atlas bind record (test seam: the record is process-global). */
    public static synchronized void clearAtlasBinds() {
        BINDS.clear();
        bindCount = 0L;
        lastBind = null;
        observedSet = false;
        observedView = 0L;
        observedKey = 0L;
    }

    /** Replaces the watched state ids (instrument 5), noted by the driver at each face build. */
    public static void noteWatchedStates(int[] stateIds) {
        watchedStates = stateIds == null ? new int[0] : stateIds.clone();
    }

    /**
     * The current watched state ids. The returned array is the census' own snapshot:
     * replaced (never mutated) by {@link #noteWatchedStates}, so readers may hold it
     * across one build.
     */
    public static int[] watchedStates() {
        return watchedStates;
    }

    /** The one-line reading spliced into the verification summary, one entry per watched section. */
    public static synchronized String summary() {
        if (WATCHED.length == 0) {
            return "sectionCensus=[off]";
        }
        StringBuilder out = new StringBuilder();
        for (long k : WATCHED) {
            if (out.length() > 0) {
                out.append(' ');
            }
            int[] coords = decode(k);
            int x = coords[0];
            int y = coords[1];
            int z = coords[2];
            out.append("sectionCensus[").append(x).append(',').append(y).append(',').append(z).append("]=[");
            appendAggregation(out, "slab", SLABS.get(k), SLAB_TOTALS.getOrDefault(k, 0), null);
            Map<Long, Integer> shapes = SLAB_SHAPES.get(k);
            if (shapes == null) {
                out.append(" shape=[absent]");
            } else {
                out.append(" shape=[");
                List<Map.Entry<Long, Integer>> shapeEntries = new ArrayList<>(shapes.entrySet());
                shapeEntries.sort((a, b) -> {
                    int byCount = Integer.compare(b.getValue(), a.getValue());
                    return byCount != 0 ? byCount : Long.compare(a.getKey(), b.getKey());
                });
                int shownShapes = Math.min(shapeEntries.size(), TOP_ENTRIES);
                for (int i = 0; i < shownShapes; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    long shape = shapeEntries.get(i).getKey();
                    out.append("tex=").append((int) (shape >>> 24))
                            .append("/axis=").append((int) ((shape >>> 22) & 3))
                            .append("/neg=").append((int) ((shape >>> 21) & 1))
                            .append("/minY=").append((int) ((shape >>> 15) & 63))
                            .append("/extV=").append((int) ((shape >>> 9) & 63) + 1)
                            .append(':').append(shapeEntries.get(i).getValue());
                }
                out.append(']');
            }
            long[] stamp = STAMPS.get(k);
            if (stamp == null) {
                out.append(" stamp=[absent]");
            } else {
                out.append(" stamp=[gen=").append(stamp[0]).append(" tick=").append(stamp[1]).append(']');
            }
            Map<Integer, long[]> path = PATHS.get(k);
            if (path == null) {
                out.append(" path=[absent]");
            } else {
                out.append(" path=[");
                List<Integer> states = new ArrayList<>(path.keySet());
                states.sort(Integer::compareTo);
                for (int i = 0; i < states.size(); i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    long[] counts = path.get(states.get(i));
                    out.append("state=").append(states.get(i))
                            .append(" axis=").append(counts[0])
                            .append(" general=").append(counts[1]);
                }
                out.append(']');
            }
            Map<Long, int[]> emitted = EMITTED_GENERAL.get(k);
            if (emitted == null) {
                out.append(" emittedGeneral=[absent]");
            } else {
                out.append(" emittedGeneral=[");
                List<Map.Entry<Long, int[]>> entries = new ArrayList<>(emitted.entrySet());
                entries.sort((a, b) -> {
                    int byTotal = Integer.compare(b.getValue()[0] + b.getValue()[1],
                            a.getValue()[0] + a.getValue()[1]);
                    return byTotal != 0 ? byTotal : Long.compare(a.getKey(), b.getKey());
                });
                int shown = Math.min(entries.size(), TOP_ENTRIES);
                for (int i = 0; i < shown; i++) {
                    if (i > 0) {
                        out.append(' ');
                    }
                    long packed = entries.get(i).getKey();
                    int[] counts = entries.get(i).getValue();
                    out.append("state=").append((int) (packed >> 32))
                            .append(" tex=").append((int) packed)
                            .append(" out=").append(counts[0])
                            .append(" culled=").append(counts[1]);
                }
                out.append(']');
            }
            out.append(' ');
            Map<Long, Integer> presented = PRESENTED.get(k);
            Boolean match = presented == null || SLABS.get(k) == null
                    ? null : presented.equals(SLABS.get(k));
            appendAggregation(out, "presented", presented,
                    PRESENTED_TOTALS.getOrDefault(k, 0), match);
            Map<Integer, long[]> commands = COMMANDS.get(k);
            if (commands == null || commands.isEmpty()) {
                out.append(" cmds=[absent]");
            } else {
                out.append(" cmds=[path=").append(Boolean.TRUE.equals(COMMAND_GPU.get(k)) ? "gpu" : "cpu");
                List<Integer> keys = new ArrayList<>(commands.keySet());
                keys.sort(Integer::compareTo);
                for (int keyPart : keys) {
                    long[] command = commands.get(keyPart);
                    out.append(" l").append(keyPart / 2)
                            .append(keyPart % 2 == 0 ? "/axis" : "/general")
                            .append(" fq=").append(command[0])
                            .append(" n=").append(command[1])
                            .append(" slot=").append(command[2]);
                }
                out.append(']');
            }
            out.append(' ');
            appendAggregation(out, "presentedGeneral", PRESENTED_GENERAL.get(k),
                    PRESENTED_GENERAL_TOTALS.getOrDefault(k, 0), null);
            Long slabGeneration = SLAB_GENERATIONS.get(k);
            Long presentedGeneration = PRESENTED_GENERATIONS.get(k);
            if (slabGeneration == null && presentedGeneration == null) {
                out.append(" gens=[absent]");
            } else {
                out.append(" gens=[slab=")
                        .append(slabGeneration == null ? "absent" : String.valueOf(slabGeneration))
                        .append(" presented=")
                        .append(presentedGeneration == null ? "absent" : String.valueOf(presentedGeneration));
                if (slabGeneration != null && presentedGeneration != null) {
                    out.append(" match=").append(slabGeneration.equals(presentedGeneration));
                }
                out.append(']');
            }
            out.append(']');
        }
        out.append(' ').append(bindSummary());
        out.append(' ').append(storeSummary());
        return out.toString();
    }

    /** The store state tail (sampling instrument Part C): refusals and generation. */
    private static String storeSummary() {
        if (!storeReadingsSet) {
            return "store=[absent]";
        }
        return "store=[refusedAxis=" + storeRefusedAxis
                + " refusedGeneral=" + storeRefusedGeneral
                + " refusedAux=" + storeRefusedAux
                + " gen=" + storeGeneration + ']';
    }

    /** Renders one (cellU, cellV, texture) aggregation in the slab reading's shape. */
    private static void appendAggregation(StringBuilder out, String name,
                                          Map<Long, Integer> aggregation, int total, Boolean match) {
        if (aggregation == null) {
            out.append(name).append("=[absent]");
            return;
        }
        out.append(name).append("=[quads=").append(total)
                .append(" distinct=").append(aggregation.size());
        if (match != null) {
            out.append(" match=").append(match);
        }
        out.append(" top=[");
        List<Map.Entry<Long, Integer>> entries = new ArrayList<>(aggregation.entrySet());
        entries.sort((a, b) -> {
            int byCount = Integer.compare(b.getValue(), a.getValue());
            return byCount != 0 ? byCount : Long.compare(a.getKey(), b.getKey());
        });
        int shown = Math.min(entries.size(), TOP_ENTRIES);
        for (int i = 0; i < shown; i++) {
            if (i > 0) {
                out.append(' ');
            }
            long agg = entries.get(i).getKey();
            int texture = (int) (agg >> 32);
            int cell = (int) agg;
            out.append("tex=").append(texture)
                    .append("/cell=(").append(cell & 0xFFFF).append(',')
                    .append(cell >>> 16).append("):")
                    .append(entries.get(i).getValue());
        }
        out.append("]]");
    }

    /** The atlas bind record: the latest observed (view, key) and the writes that were made. */
    private static String bindSummary() {
        if (!observedSet && bindCount == 0L) {
            return "atlasBind=[none]";
        }
        StringBuilder out = new StringBuilder("atlasBind=[");
        if (observedSet) {
            out.append("observed view=").append(Long.toHexString(observedView))
                    .append(" key=").append(Long.toHexString(observedKey)).append(' ');
        }
        out.append("writes=").append(bindCount).append(" head=[");
        for (int i = 0; i < BINDS.size(); i++) {
            if (i > 0) {
                out.append(' ');
            }
            appendBind(out, BINDS.get(i));
        }
        out.append(']');
        if (lastBind != null && (BINDS.isEmpty() || BINDS.get(BINDS.size() - 1) != lastBind)) {
            out.append(" last=[");
            appendBind(out, lastBind);
            out.append(']');
        }
        return out.append(']').toString();
    }

    private static void appendBind(StringBuilder out, long[] bind) {
        out.append("slot=").append(bind[0])
                .append("/view=").append(Long.toHexString(bind[1]))
                .append("/key=").append(Long.toHexString(bind[2]))
                .append("/lod=").append(bind[3]);
    }
}
