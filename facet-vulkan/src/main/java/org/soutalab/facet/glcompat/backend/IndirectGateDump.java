package org.soutalab.facet.glcompat.backend;

import java.nio.ByteBuffer;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.BufferStorageRecord;
import org.soutalab.facet.vulkan.GlsmBufferState;

/**
 * The indirect decoder gate's readout, built for the R-287 drop census
 * (DIAG-R287-C6 section 5, item 2): the CPU-culled FP2 configuration presented
 * no terrain at all, and the only pre-existing evidence split the absence no
 * further than "the family's draws never reached the assembler's print seat".
 * The preserved Leg-B verify summary then showed the truth the print seat
 * could not: the guest issued every draw and the assembler dropped all
 * 147,072 of them at the indirect resolution gate with reason
 * {@code indirect_buffer_unready} (Leg-A, the GPU-culled configuration,
 * dropped zero). That reason is three different defects wearing one name -
 * no buffer bound to {@code GL_DRAW_INDIRECT_BUFFER}, a bound name with no
 * record in this store, or a record whose shadow is null (its bytes living
 * only in the capture mirror or a native residence, never adopted) - and the
 * drop census's context ring records none of the three. This dump is the
 * readout that splits them: at the gate, for each failing call, the bound
 * name, whether a record exists, the shadow capacity through the store's
 * read-only probes (so the reading states the gate's own finding and never
 * materializes anything), and the capture mirror's side of the same name
 * (presence and logical size), beside the current program and vertex array.
 *
 * <p>Emission is bounded: the first {@value #DETAIL_FAILURES} failures print
 * in full, later failures print one in every {@value #FAILURE_EVERY} with the
 * suppressed count carried on the line, and the first
 * {@value #DETAIL_SUCCESSES} gate passes print as the positive-control form.
 * All lines share the {@link #MAX_LINES} process bound, and the first
 * suppression prints one {@code FACET_INDIRECT_GATE_CAP} marker.
 *
 * <p>Armed by {@code -Dfacet.debug.indirectGateDump=true}, default off; the
 * bound is {@code -Dfacet.debug.indirectGateDumpLimit} when set (values below
 * 1 fall back to {@value #DEFAULT_MAX_LINES}). The lines pass through the log
 * limiter's per-tag bound like every {@code [Facet]} line, so an armed leg
 * raises {@code -Dfacet.debug.logLinesPerTag} for the full budget to reach
 * the log. Disarmed, the only cost at the decoder seat is the
 * {@link #enabled()} read.
 */
public final class IndirectGateDump {

    /** The line bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_LINES = 512;

    static final int MAX_LINES = boundedLimit(
            Integer.getInteger("facet.debug.indirectGateDumpLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    /** Failures printed in full before sampling thins out. */
    static final int DETAIL_FAILURES = 96;

    /** After the detailed budget, one failure in this many prints. */
    static final int FAILURE_EVERY = 8192;

    /** Gate passes printed as the positive-control form. */
    static final int DETAIL_SUCCESSES = 8;

    private static volatile boolean enabled = DebugProps.bool("facet.debug.indirectGateDump");
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;
    private static long calls;
    private static long failures;
    private static long successes;

    private IndirectGateDump() {}

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    public static boolean enabled() {
        return enabled;
    }

    /**
     * One decoder call reaching the gate. {@code boundId} is the name bound to
     * {@code GL_DRAW_INDIRECT_BUFFER} (null when nothing is bound),
     * {@code buffer} the record the gate resolved (null when the name has no
     * record). The gate's own verdict is {@code buffer == null ||
     * buffer.shadow == null}; this readout states which of the three shapes
     * produced it, read-only: the probes below never adopt or refresh, so the
     * line reports the state the gate found, not a state the reading repaired.
     */
    public static synchronized void noteGate(DirectGlResourceStore store, String kind,
                                             Integer boundId, DirectGlRecords.Buffer buffer,
                                             int currentProgram, int vertexArray) {
        if (!enabled) {
            return;
        }
        calls++;
        boolean ready = buffer != null && buffer.shadow != null;
        if (ready) {
            successes++;
            if (successes <= DETAIL_SUCCESSES) {
                emit(successLine(kind, calls, boundId, buffer.shadow.capacity()));
            }
            return;
        }
        failures++;
        if (failures > DETAIL_FAILURES && (failures - DETAIL_FAILURES) % FAILURE_EVERY != 0) {
            suppressed++;
            return;
        }
        int id = boundId != null ? boundId : -1;
        boolean hasRecord = boundId != null && store.hasBufferRecord(boundId);
        int shadowCap = boundId != null ? store.bufferShadowCapacity(boundId) : -1;
        int mirrorCap = -1;
        int mirrorLogical = -1;
        if (boundId != null) {
            ByteBuffer mirror = GlsmBufferState.current().storage(boundId);
            if (mirror != null) {
                mirrorCap = mirror.capacity();
                mirrorLogical = BufferStorageRecord.current().logicalSizeOf(boundId, mirrorCap);
            }
        }
        emit(failureLine(kind, calls, failures, suppressed, id, hasRecord, shadowCap,
                mirrorCap, mirrorLogical, currentProgram, vertexArray));
    }

    /** The failure line's field string, built from primitives so tests pin the form. */
    static String failureLine(String kind, long call, long fail, long suppressed, int boundId,
                              boolean hasRecord, int shadowCap, int mirrorCap, int mirrorLogical,
                              int currentProgram, int vertexArray) {
        return "kind=" + kind + " call=" + call + " fail=" + fail + " suppressed=" + suppressed
                + " bound=" + boundId + " record=" + (hasRecord ? 1 : 0)
                + " shadowCap=" + shadowCap + " mirrorCap=" + mirrorCap
                + " mirrorLogical=" + mirrorLogical
                + " prog=" + currentProgram + " vao=" + vertexArray;
    }

    /** The positive-control line's field string. */
    static String successLine(String kind, long call, Integer boundId, int shadowCap) {
        return "kind=" + kind + " call=" + call + " bound=" + (boundId != null ? boundId : -1)
                + " shadowCap=" + shadowCap;
    }

    private static void emit(String fields) {
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_INDIRECT_GATE_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] FACET_INDIRECT_GATE " + fields);
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void setEnabledForTest(boolean value) {
        enabled = value;
    }

    static synchronized void resetForTest() {
        lines = 0;
        suppressed = 0;
        capMarked = false;
        calls = 0;
        failures = 0;
        successes = 0;
    }

    static synchronized long callsForTest() {
        return calls;
    }

    static synchronized long failuresForTest() {
        return failures;
    }
}
