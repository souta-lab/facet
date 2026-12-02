package org.soutalab.facet.glcompat.backend;

import java.nio.ByteBuffer;
import org.soutalab.facet.core.DebugProps;

/**
 * R287CmdTrace: the G5/G6/G7 discrimination instrument for R-287
 * (DIAG-R287-RESIDUAL-2026-12-03 section 4). The b1e837 compute-shadow sync
 * chain has no statically readable defect; the remaining seats are whether
 * the guest compute dispatch reaches the assembler at all (G5), whether the
 * pending one-shot recording in the sink actually takes effect (G6), and
 * whether instanceCount staleness is the defect at all (G7). All three are
 * runtime facts, separated by six seats in one leg:
 *
 * <ol>
 * <li>dispatch entry / early-return reasons in the assembler;</li>
 * <li>the computeWritten marking loop, per block;</li>
 * <li>the sink split (samplerCount / hasBlocks / destination command);</li>
 * <li>syncComputeShadow: called flag, flag value, readback outcome, and the
 *     shadow hash of the first 64 commands before and after;</li>
 * <li>the indirect decode census: per call, drawcount, count&gt;0 and
 *     instanceCount&gt;0 tallies and the instanceCount distribution hash,
 *     printed paired with the post-sync shadow hash;</li>
 * <li>the draw pair seat (extension of the LightLevelDump seat): per family
 *     draw, firstInstance, the tile_position xyzw, baseVertex, firstIndex
 *     and the in_light scan, so a G7 verdict can be followed downstream.</li>
 * </ol>
 *
 * <p>Armed by {@code -Dfacet.debug.r287CmdTrace=true}, default off. Lines use
 * the shared {@code [Facet]} tag; an armed leg raises
 * {@code -Dfacet.debug.logLinesPerTag}. Emission is bounded by
 * {@link #MAX_LINES} with one cap marker. Candidate for promotion into the
 * permanent instrument set (LEG-PROTOCOL fixed form).
 */
public final class R287CmdTrace {

    static final int DEFAULT_MAX_LINES = 16384;

    static final int MAX_LINES = boundedLimit(
            Integer.getInteger("facet.debug.r287CmdTraceLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    /** Commands hashed at the sync seat: the first 64 commands of the shadow. */
    static final int HASH_COMMANDS = 64;

    /** Command stride of DrawElementsIndirectCommand. */
    static final int COMMAND_STRIDE = 20;

    /** Draw-pair detail lines, process-wide. */
    static final int PAIR_DETAILS = 128;

    private static volatile boolean enabled = DebugProps.bool("facet.debug.r287CmdTrace");
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;
    private static int pairLines;
    private static long decodeCalls;
    private static long decodeCommands;
    private static long decodeCountPos;
    private static long decodeInstPos;

    private R287CmdTrace() {}

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    public static boolean enabled() {
        return enabled;
    }

    /** FNV-1a hash over the first {@link #HASH_COMMANDS} commands (count + instanceCount per command). */
    static long commandHash(ByteBuffer shadow, long base) {
        if (shadow == null) {
            return -1L;
        }
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < HASH_COMMANDS; i++) {
            long at = base + (long) i * COMMAND_STRIDE;
            if (at + 8 > shadow.capacity()) {
                break;
            }
            int count = shadow.getInt((int) at);
            int instances = shadow.getInt((int) at + 4);
            hash = (hash ^ (count & 0xFFFFFFFFL)) * 0x100000001b3L;
            hash = (hash ^ (instances & 0xFFFFFFFFL)) * 0x100000001b3L;
        }
        return hash;
    }

    /** Distribution hash over instanceCount values of {@code n} commands starting at {@code base}. */
    static long instanceDistributionHash(ByteBuffer shadow, long base, int n) {
        if (shadow == null) {
            return -1L;
        }
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < n; i++) {
            long at = base + (long) i * COMMAND_STRIDE;
            if (at + 8 > shadow.capacity()) {
                break;
            }
            hash = (hash ^ (shadow.getInt((int) at + 4) & 0xFFFFFFFFL)) * 0x100000001b3L;
        }
        return hash;
    }

    // seat 1
    public static synchronized void noteDispatch(int prog, boolean linked, long sinkHandle,
                                                 int blocks, String outcome) {
        if (!enabled) return;
        emit("R287TRACE seat=1 prog=" + prog + " linked=" + (linked ? 1 : 0)
                + " sinkHandle=" + sinkHandle + " blocks=" + blocks + " outcome=" + outcome);
    }

    // seat 2
    public static synchronized void noteMark(int prog, int declaredPoint, int guestBuffer,
                                             boolean sinkCreated, boolean marked) {
        if (!enabled) return;
        emit("R287TRACE seat=2 prog=" + prog + " point=" + declaredPoint + " guestBuffer=" + guestBuffer
                + " sinkCreated=" + (sinkCreated ? 1 : 0) + " marked=" + (marked ? 1 : 0));
    }

    // seat 3 (called from the Vulkan sink)
    public static synchronized void noteSinkDispatch(long handle, int samplerCount, boolean hasBlocks,
                                                     boolean hostReadableCompute, String target, boolean noFrame) {
        if (!enabled) return;
        emit("R287TRACE seat=3 handle=" + handle + " samplers=" + samplerCount + " hasBlocks=" + (hasBlocks ? 1 : 0)
                + " hostReadable=" + (hostReadableCompute ? 1 : 0) + " target=" + target
                + " noFrame=" + (noFrame ? 1 : 0));
    }

    // seat 4
    public static synchronized void noteSync(int bufferId, boolean computeWritten, boolean sinkCreated,
                                             Boolean readOk, long hashBefore, long hashAfter) {
        if (!enabled) return;
        emit("R287TRACE seat=4 buffer=" + bufferId + " called=1 computeWritten=" + (computeWritten ? 1 : 0)
                + " sinkCreated=" + (sinkCreated ? 1 : 0)
                + " readOk=" + (readOk == null ? "n/a" : readOk ? "1" : "0")
                + " hashBefore=" + Long.toHexString(hashBefore) + " hashAfter=" + Long.toHexString(hashAfter)
                + " changed=" + (hashBefore != hashAfter ? 1 : 0));
    }

    // seat 5
    public static synchronized void noteDecode(int drawcount, int countPos, int instPos,
                                               long distHash, long shadowHash) {
        if (!enabled) return;
        decodeCalls++;
        decodeCommands += drawcount;
        decodeCountPos += countPos;
        decodeInstPos += instPos;
        if (decodeCalls <= 64 || decodeCalls % 256 == 0) {
            emit("R287TRACE seat=5 call=" + decodeCalls + " drawcount=" + drawcount
                    + " countPos=" + countPos + " instPos=" + instPos
                    + " distHash=" + Long.toHexString(distHash) + " shadowHash=" + Long.toHexString(shadowHash)
                    + " totals commands=" + decodeCommands + " countPos=" + decodeCountPos
                    + " instPos=" + decodeInstPos);
        }
    }

    // seat 6
    public static synchronized void noteDrawPair(int prog, int pass, int firstInstance,
                                                 int tileX, int tileZ, int level, int tileW,
                                                 int baseVertex, int firstIndex,
                                                 long verts, long dark) {
        if (!enabled || pairLines >= PAIR_DETAILS) return;
        pairLines++;
        emit("R287TRACE seat=6 prog=" + prog + " pass=" + pass + " firstInstance=" + firstInstance
                + " tile=" + tileX + "," + tileZ + "," + level + "," + tileW
                + " baseVertex=" + baseVertex + " firstIndex=" + firstIndex
                + " verts=" + verts + " dark=" + dark);
    }

    private static void emit(String line) {
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] R287TRACE_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] " + line);
    }

    static synchronized void setEnabledForTest(boolean value) { enabled = value; }

    static synchronized void resetForTest() {
        lines = 0; suppressed = 0; capMarked = false; pairLines = 0;
        decodeCalls = 0; decodeCommands = 0; decodeCountPos = 0; decodeInstPos = 0;
    }

    static synchronized int linesForTest() { return lines; }
}
