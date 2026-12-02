package org.soutalab.facet.glcompat.backend;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.Map;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockBufferDesc;
import org.soutalab.facet.vulkan.BufferStorageRecord;
import org.soutalab.facet.vulkan.GlsmBufferState;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator.BlockBinding;

/**
 * The FP2 LOD terrain family's supply readout at the Lane 3 draw seat, built
 * for the R-287 C6 discrimination leg (DIAG-R287-PRESENTATION section 4, row
 * 4's designated next step): the family's fragment colour is the atlas sample
 * times {@code max(fs_in.color, tintFactor)}, where {@code fs_in.color} is
 * the location-3 vertex attribute and {@code tintFactor} rides the
 * {@code QUAD_DATA} storage block indexed through {@code QUAD_LISTS} by the
 * location-1 state attribute - so a draw's colour stands or falls on three
 * supplies no earlier instrument read together: the resolved attribute table
 * with the shadow bytes each attribute will actually read, and the two
 * storage blocks' shadow-versus-mirror freshness.
 *
 * <p>Two seats print under one tag. The attribute seat (in
 * {@code DirectGlDrawAssembler.assembleDraw}, after the draw's range is
 * resolved) prints, for every program whose compiled blocks carry a storage
 * block named {@code QUAD_LISTS} or {@code QUAD_DATA}: the draw's range and,
 * per attribute, its resolved declaration (buffer, offset, stride, size,
 * type, normalized, integer, divisor, generic), the shadow and mirror state
 * of its buffer (capacities, the adopted generation against the mirror's
 * current generation), the first vertex's raw bytes with the family's
 * per-location decodes (tile position, state, light, colour), and the first
 * offset at which the shadow disagrees with the capture mirror over the span
 * the draw reads - the freshness verdict for mirror-adopted buffers, whose
 * adopted copies are only as current as the mirror's write records. The
 * block seat (in {@code submit}, beside the GLSTATE readout, on the same
 * resolve result the sink is handed) prints each of the two storage blocks'
 * supply state change-only per (program, block): the resolved descriptor,
 * the shadow capacity, both generations, a hash of the compared extent on
 * each side, and the first differing offset.
 *
 * <p>Emission is bounded: the attribute seat prints the first
 * {@value #DETAIL_DRAWS} draws of each program in full, further draws only
 * when the location-3 colour of the first vertex reads all-zero (the defect's
 * own signature, bounded separately), and a census line every
 * {@value #CENSUS_EVERY} draws of a program; the block seat prints on change
 * only. All lines share the {@link #MAX_LINES} process bound, and the first
 * suppression prints one {@code FACET_QUAD_SUPPLY_CAP} marker.
 *
 * <p>Armed by {@code -Dfacet.debug.quadSupplyDump=true}, default off; the
 * bound is {@code -Dfacet.debug.quadSupplyDumpLimit} when set (values below
 * 1 fall back to {@value #DEFAULT_MAX_LINES}). The lines pass through the
 * log limiter's per-tag bound like every {@code [Facet]} line, so an armed
 * leg raises {@code -Dfacet.debug.logLinesPerTag} for the full budget to
 * reach the log. Disarmed, the only cost at the draw seat is the
 * {@link #enabled()} read and the family check on the program's block names.
 */
public final class QuadSupplyDump {

    /** The line bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_LINES = 512;

    static final int MAX_LINES = boundedLimit(
            Integer.getInteger("facet.debug.quadSupplyDumpLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    /** Full attribute lines printed per program before sampling thins out. */
    static final int DETAIL_DRAWS = 40;

    /** Extra full lines a program may spend on all-zero-colour draws. */
    static final int ANOMALY_DRAWS = 160;

    /** A census line prints every this many draws of one program. */
    static final int CENSUS_EVERY = 2048;

    /** Bytes of one attribute span compared against the mirror per draw. */
    static final int SPAN_COMPARE_BYTES = 8192;

    /** Bytes of one storage block compared for the first-difference offset. */
    static final int BLOCK_COMPARE_BYTES = 1 << 20;

    private static final int GL_SHADER_STORAGE_BUFFER = 0x90D2;

    private static final int FORM_BYTES = 0;
    private static final int FORM_STANDIN = 1;
    private static final int FORM_NO_SHADOW = 2;

    private static volatile boolean enabled = DebugProps.bool("facet.debug.quadSupplyDump");
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;
    private static final Map<Integer, ProgCensus> CENSUS = new HashMap<>();
    private static final Map<Long, BlockState> LAST_BLOCK = new HashMap<>();

    private QuadSupplyDump() {}

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    public static boolean enabled() {
        return enabled;
    }

    /** Whether the program is one of the family's: a storage block named QUAD_LISTS or QUAD_DATA. */
    public static boolean isQuadFamily(DirectGlRecords.Program program) {
        if (program == null || program.compiled == null) {
            return false;
        }
        for (BlockBinding block : program.compiled.blocks()) {
            if ("buffer".equals(block.storage())
                    && ("QUAD_LISTS".equals(block.name()) || "QUAD_DATA".equals(block.name()))) {
                return true;
            }
        }
        return false;
    }

    // -- the attribute seat ----------------------------------------------------

    /**
     * One attribute of one draw, as the assembler resolved it: the declaration
     * the repack will read by, the supply state of its buffer on both the
     * store side and the capture-mirror side, the first vertex's raw bytes at
     * the exact source the repack copies from (the broadcast element for a
     * divisor attribute), and the first offset within the read span at which
     * the shadow and the mirror disagree ({@code -1} identical over the
     * compared span, {@code -2} not comparable - no mirror storage or no
     * shadow). Built by the assembler, which alone can read its resolved
     * attribute records; this class only judges and prints.
     */
    public record AttribView(int index, int buffer, int size, int type, boolean normalized,
                             boolean integer, int stride, long offset, int divisor, boolean generic,
                             int shadowCapacity, long sinkCapacity, int adoptedGeneration,
                             int mirrorCapacity, int mirrorGeneration, int mirrorLogical,
                             byte[] firstVertex, long spanDiff) {

        /** The location-3 colour signature the census counts: an array-fed colour whose RGB all read zero. */
        boolean colorAllZero() {
            return this.index == 3 && !this.generic && this.firstVertex.length >= 3
                    && this.firstVertex[0] == 0 && this.firstVertex[1] == 0 && this.firstVertex[2] == 0;
        }
    }

    /** Per-program running census behind the attribute seat's sampling rule. */
    private static final class ProgCensus {
        long draws;
        long colorZero;
        long diffDraws;
        int detailLeft = DETAIL_DRAWS;
        int anomalyLeft = ANOMALY_DRAWS;
    }

    /**
     * The attribute seat's entry: counts the draw into the program's census,
     * then prints the full line when the sampling rule admits it (the early
     * detail window, an all-zero colour inside the anomaly budget), and the
     * census line on its period. Called by the assembler for family programs
     * only, after the draw's range and span are resolved.
     */
    public static synchronized void noteDraw(int guestProgram, java.util.List<AttribView> attribs,
                                             int rangeStart, int rangeCount,
                                             int firstInstance, int instanceCount) {
        if (!enabled) {
            return;
        }
        ProgCensus census = CENSUS.computeIfAbsent(guestProgram, key -> new ProgCensus());
        census.draws++;
        boolean colorZero = false;
        boolean anyDiff = false;
        for (AttribView attrib : attribs) {
            colorZero |= attrib.colorAllZero();
            anyDiff |= attrib.spanDiff() >= 0;
        }
        if (colorZero) {
            census.colorZero++;
        }
        if (anyDiff) {
            census.diffDraws++;
        }
        boolean detail = census.detailLeft > 0 || (colorZero && census.anomalyLeft > 0);
        if (detail) {
            if (census.detailLeft > 0) {
                census.detailLeft--;
            } else {
                census.anomalyLeft--;
            }
            emit("FACET_QUAD_SUPPLY " + describeDraw(guestProgram, attribs, rangeStart, rangeCount,
                    firstInstance, instanceCount, census));
        }
        if (census.draws % CENSUS_EVERY == 0) {
            emit("FACET_QUAD_SUPPLY_CENSUS " + describeCensus(guestProgram, census));
        }
    }

    private static String describeCensus(int guestProgram, ProgCensus census) {
        return "prog=" + guestProgram
                + " draws=" + census.draws
                + " colorZero=" + census.colorZero
                + " diffDraws=" + census.diffDraws;
    }

    /** The full per-draw line: the range, then one bracketed group per attribute. */
    static String describeDraw(int guestProgram, java.util.List<AttribView> attribs,
                               int rangeStart, int rangeCount,
                               int firstInstance, int instanceCount, ProgCensus census) {
        StringBuilder sb = new StringBuilder();
        sb.append("prog=").append(guestProgram);
        sb.append(" draw=").append(census.draws);
        sb.append(" range=[").append(rangeStart).append(',').append(rangeStart + rangeCount).append(')');
        sb.append(" instances=").append(instanceCount);
        sb.append(" firstInstance=").append(firstInstance);
        for (AttribView attrib : attribs) {
            sb.append(' ').append(describeAttrib(attrib));
        }
        return sb.toString();
    }

    /** One attribute's group: declaration, supply state, first-vertex bytes and their decode. */
    static String describeAttrib(AttribView attrib) {
        StringBuilder sb = new StringBuilder();
        sb.append("[loc=").append(attrib.index());
        if (attrib.generic()) {
            sb.append(" generic");
        } else {
            sb.append(" buf=").append(attrib.buffer());
            sb.append(" off=").append(attrib.offset());
            sb.append(" stride=").append(attrib.stride());
        }
        sb.append(" size=").append(attrib.size());
        sb.append(" type=0x").append(Integer.toHexString(attrib.type()));
        if (attrib.normalized()) {
            sb.append(" norm");
        }
        if (attrib.integer()) {
            sb.append(" int");
        }
        if (attrib.divisor() > 0) {
            sb.append(" div=").append(attrib.divisor());
        }
        sb.append(" shadowCap=").append(attrib.shadowCapacity());
        sb.append(" sinkCap=").append(attrib.sinkCapacity());
        sb.append(" gen=").append(attrib.adoptedGeneration()).append('/').append(attrib.mirrorGeneration());
        sb.append(" mirrorCap=").append(attrib.mirrorCapacity());
        sb.append(" mirrorLogical=").append(attrib.mirrorLogical());
        sb.append(" spanDiff=").append(attrib.spanDiff());
        sb.append(" first=").append(hex(attrib.firstVertex()));
        String decode = decodeFirstVertex(attrib);
        if (!decode.isEmpty()) {
            sb.append(' ').append(decode);
        }
        sb.append(']');
        return sb.toString();
    }

    /**
     * The family's per-location reading of the first vertex's bytes, in the
     * shadow's own (native) order - the order the guest's writes landed in:
     * location 0 is the packed tile position (tile x, tile z, LOD level),
     * 1 the state index, 2 the light pair, 3 the colour quad, 4 the in-tile
     * horizontal position, 5 the height integer, 6 the height fraction byte.
     * Locations the family does not define, and byte counts too short for the
     * reading, decode to nothing - the raw hex beside it still carries them.
     */
    static String decodeFirstVertex(AttribView attrib) {
        byte[] bytes = attrib.firstVertex();
        if (bytes.length == 0) {
            return "";
        }
        ByteBuffer view = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
        return switch (attrib.index()) {
            case 0 -> bytes.length >= 12
                    ? "tile=(" + view.getInt(0) + ',' + view.getInt(4) + ',' + view.getInt(8) + ')'
                    : "";
            case 1 -> bytes.length >= 4 ? "state=" + (view.getInt(0) & 0xFFFFFFFFL) : "";
            case 2 -> bytes.length >= 2
                    ? "light=(" + (bytes[0] & 0xFF) + ',' + (bytes[1] & 0xFF) + ')' : "";
            case 3 -> bytes.length >= 3
                    ? "color=(" + (bytes[0] & 0xFF) + ',' + (bytes[1] & 0xFF) + ','
                            + (bytes[2] & 0xFF) + (bytes.length >= 4 ? ',' + (bytes[3] & 0xFF) : "") + ')'
                    : "";
            case 4 -> bytes.length >= 2
                    ? "posHoriz=(" + (bytes[0] & 0xFF) + ',' + (bytes[1] & 0xFF) + ')' : "";
            case 5 -> bytes.length >= 4 ? "heightInt=" + view.getInt(0) : "";
            case 6 -> "heightFrac=" + (bytes[0] & 0xFF);
            default -> "";
        };
    }

    // -- the block seat --------------------------------------------------------

    /**
     * The block seat's entry: for each of the family's two storage blocks,
     * resolves the guest buffer at the block's declared point against the
     * store (the same binding the resolve just consumed) and notes its supply
     * state. Called by the assembler with the resolve result it hands the
     * sink, so the line states the supply as the draw will consume it.
     */
    public static void noteBlocks(int guestProgram, DirectGlRecords.Program program,
                                  DirectGlResourceStore store, BlockBufferDesc[] resolved) {
        if (!enabled || program == null || program.compiled == null) {
            return;
        }
        var blocks = program.compiled.blocks();
        for (int i = 0; i < blocks.size() && i < resolved.length; i++) {
            BlockBinding block = blocks.get(i);
            if (!"buffer".equals(block.storage())
                    || !("QUAD_LISTS".equals(block.name()) || "QUAD_DATA".equals(block.name()))) {
                continue;
            }
            int point = DirectGlBlockBuffers.guestBindingPoint(block, null);
            int guestBuffer = store.getIndexedBufferBinding(GL_SHADER_STORAGE_BUFFER, point);
            DirectGlRecords.Buffer record = guestBuffer != 0 ? store.buffers.get(guestBuffer) : null;
            ByteBuffer shadow = record != null ? record.shadow : null;
            ByteBuffer mirror = guestBuffer != 0
                    ? GlsmBufferState.current().storage(guestBuffer) : null;
            int mirrorLogical = mirror != null
                    ? BufferStorageRecord.current().logicalSizeOf(guestBuffer, mirror.capacity()) : -1;
            int mirrorGeneration = mirror != null
                    ? GlsmBufferState.current().generation(guestBuffer) : -1;
            int mirrorRespecGeneration = mirror != null
                    ? GlsmBufferState.current().respecGeneration(guestBuffer) : -1;
            noteBlockState(guestProgram, i, block.name(), point, guestBuffer, resolved[i],
                    shadow, record != null ? record.sinkCapacity : -1L,
                    record != null ? record.mirrorGeneration : -2,
                    record != null ? record.mirrorRespecGeneration : -2,
                    mirror, mirrorLogical, mirrorGeneration, mirrorRespecGeneration);
        }
    }

    /**
     * Notes one storage block's supply state for one draw and prints one line
     * when - and only when - the state differs from the last state printed
     * for this (program, block). Package-private and driven directly by the
     * contract tests with crafted shadow and mirror buffers.
     */
    static synchronized void noteBlockState(int guestProgram, int blockIndex, String blockName,
                                            int point, int guestBuffer, BlockBufferDesc desc,
                                            ByteBuffer shadow, long sinkCapacity, int adoptedGeneration,
                                            int adoptedRespecGeneration,
                                            ByteBuffer mirror, int mirrorLogical, int mirrorGeneration,
                                            int mirrorRespecGeneration) {
        if (!enabled) {
            return;
        }
        int form;
        int shadowCapacity = -1;
        long firstDiff = -2L;
        long shadowHash = 0L;
        long mirrorHash = 0L;
        if (desc.bufferHandle() == 0L) {
            form = FORM_STANDIN;
        } else if (shadow == null) {
            form = FORM_NO_SHADOW;
        } else {
            form = FORM_BYTES;
            shadowCapacity = shadow.capacity();
            if (mirror != null) {
                int bound = Math.min(shadowCapacity, Math.max(0, mirrorLogical));
                firstDiff = firstDiff(shadow, mirror, bound);
                shadowHash = hash(shadow, bound);
                mirrorHash = hash(mirror, bound);
            }
        }
        BlockState next = new BlockState(form, guestBuffer, desc.bufferHandle(), desc.offsetBytes(),
                desc.sizeBytes(), shadowCapacity, sinkCapacity, adoptedGeneration,
                adoptedRespecGeneration, mirrorGeneration, mirrorRespecGeneration,
                mirrorLogical, firstDiff, shadowHash, mirrorHash);
        long key = ((long) guestProgram << 32) | (blockIndex & 0xFFFFFFFFL);
        if (next.equals(LAST_BLOCK.get(key))) {
            return;
        }
        LAST_BLOCK.put(key, next);
        emit("FACET_QUAD_BLOCK " + describeBlock(guestProgram, blockIndex, blockName, point,
                guestBuffer, desc, next));
    }

    private static String describeBlock(int guestProgram, int blockIndex, String blockName,
                                        int point, int guestBuffer, BlockBufferDesc desc,
                                        BlockState state) {
        StringBuilder sb = new StringBuilder();
        sb.append("prog=").append(guestProgram);
        sb.append(" block=").append(blockIndex);
        sb.append(" name=").append(blockName);
        sb.append(" point=").append(point);
        sb.append(" guestBuf=").append(guestBuffer);
        sb.append(" descSink=").append(desc.bufferHandle());
        sb.append(" descOff=").append(desc.offsetBytes());
        sb.append(" descSize=").append(desc.sizeBytes());
        switch (state.form) {
            case FORM_STANDIN -> sb.append(" form=standin-zero");
            case FORM_NO_SHADOW -> sb.append(" form=no-shadow");
            default -> {
                sb.append(" shadowCap=").append(state.shadowCapacity);
                sb.append(" sinkCap=").append(state.sinkCapacity);
                sb.append(" gen=").append(state.adoptedGeneration).append('/')
                        .append(state.mirrorGeneration);
                sb.append(" rgen=").append(state.adoptedRespecGeneration).append('/')
                        .append(state.mirrorRespecGeneration);
                sb.append(" mirrorLogical=").append(state.mirrorLogical);
                sb.append(" firstDiff=").append(state.firstDiff);
                sb.append(" hash=").append(Long.toHexString(state.shadowHash)).append('/')
                        .append(Long.toHexString(state.mirrorHash));
            }
        }
        return sb.toString();
    }

    /** One printed block supply state; equality is the change rule of {@link #noteBlockState}. */
    private static final class BlockState {
        final int form;
        final int guestBuffer;
        final long sinkHandle;
        final long descOffset;
        final long descSize;
        final int shadowCapacity;
        final long sinkCapacity;
        final int adoptedGeneration;
        final int adoptedRespecGeneration;
        final int mirrorGeneration;
        final int mirrorRespecGeneration;
        final int mirrorLogical;
        final long firstDiff;
        final long shadowHash;
        final long mirrorHash;

        BlockState(int form, int guestBuffer, long sinkHandle, long descOffset, long descSize,
                   int shadowCapacity, long sinkCapacity, int adoptedGeneration,
                   int adoptedRespecGeneration, int mirrorGeneration, int mirrorRespecGeneration,
                   int mirrorLogical, long firstDiff, long shadowHash, long mirrorHash) {
            this.form = form;
            this.guestBuffer = guestBuffer;
            this.sinkHandle = sinkHandle;
            this.descOffset = descOffset;
            this.descSize = descSize;
            this.shadowCapacity = shadowCapacity;
            this.sinkCapacity = sinkCapacity;
            this.adoptedGeneration = adoptedGeneration;
            this.adoptedRespecGeneration = adoptedRespecGeneration;
            this.mirrorGeneration = mirrorGeneration;
            this.mirrorRespecGeneration = mirrorRespecGeneration;
            this.mirrorLogical = mirrorLogical;
            this.firstDiff = firstDiff;
            this.shadowHash = shadowHash;
            this.mirrorHash = mirrorHash;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof BlockState that)) {
                return false;
            }
            return this.form == that.form
                    && this.guestBuffer == that.guestBuffer
                    && this.sinkHandle == that.sinkHandle
                    && this.descOffset == that.descOffset
                    && this.descSize == that.descSize
                    && this.shadowCapacity == that.shadowCapacity
                    && this.sinkCapacity == that.sinkCapacity
                    && this.adoptedGeneration == that.adoptedGeneration
                    && this.adoptedRespecGeneration == that.adoptedRespecGeneration
                    && this.mirrorGeneration == that.mirrorGeneration
                    && this.mirrorRespecGeneration == that.mirrorRespecGeneration
                    && this.mirrorLogical == that.mirrorLogical
                    && this.firstDiff == that.firstDiff
                    && this.shadowHash == that.shadowHash
                    && this.mirrorHash == that.mirrorHash;
        }

        @Override
        public int hashCode() {
            return (int) (this.shadowHash * 31 + this.mirrorHash) + this.guestBuffer;
        }
    }

    // -- shared byte utilities -------------------------------------------------

    /**
     * The first offset in {@code [0, bound)} at which the two buffers' bytes
     * disagree, reading each in its own position-independent absolute form;
     * {@code -1} when the compared extent agrees. The extent is the caller's:
     * for blocks it is the shadow's capacity bounded by the mirror's logical
     * size (bytes past a mirror storage's logical size are reuse residue, not
     * content). The scan for the offset is capped at
     * {@link #BLOCK_COMPARE_BYTES}; a disagreement past the cap reports the
     * cap, which the hashes beside it still separate.
     */
    static long firstDiff(ByteBuffer a, ByteBuffer b, int bound) {
        int extent = Math.min(bound, Math.min(a.capacity(), b.capacity()));
        int scan = Math.min(extent, BLOCK_COMPARE_BYTES);
        for (int i = 0; i < scan; i++) {
            if (a.get(i) != b.get(i)) {
                return i;
            }
        }
        if (extent > scan) {
            // Past the scan cap only the presence of a difference is reported,
            // at the cap offset: the extent hash in the same line separates
            // the contents even when the offset cannot be named exactly.
            return hash(a, extent) != hash(b, extent) ? scan : -1L;
        }
        return -1L;
    }

    /**
     * The first absolute offset in {@code [start, start + bound)} at which
     * the two buffers' bytes disagree, {@code -1} when the compared extent
     * agrees or nothing in the range is comparable on both sides. The
     * assembler's attribute seat compares the exact span one draw reads.
     */
    static long firstDiffRange(ByteBuffer a, ByteBuffer b, long start, int bound) {
        if (start < 0 || bound <= 0 || start >= a.capacity() || start >= b.capacity()) {
            return -1L;
        }
        int extent = (int) Math.min((long) bound,
                Math.min(a.capacity() - start, b.capacity() - start));
        int base = (int) start;
        for (int i = 0; i < extent; i++) {
            if (a.get(base + i) != b.get(base + i)) {
                return start + i;
            }
        }
        return -1L;
    }

    /** A 64-bit FNV-1a hash over {@code [0, bound)} of the buffer, position-independent. */
    static long hash(ByteBuffer buffer, int bound) {
        int extent = Math.min(bound, buffer.capacity());
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < extent; i++) {
            hash ^= buffer.get(i) & 0xFFL;
            hash *= 0x100000001b3L;
        }
        return hash;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** The shared line bound: prints the line, or counts the suppression and marks the cap once. */
    private static synchronized void emit(String line) {
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_QUAD_SUPPLY_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        System.out.println("[Facet] " + line);
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void setEnabledForTest(boolean value) {
        enabled = value;
    }

    static synchronized void resetForTest() {
        lines = 0;
        suppressed = 0;
        capMarked = false;
        CENSUS.clear();
        LAST_BLOCK.clear();
    }

    static synchronized int linesForTest() {
        return lines;
    }

    static synchronized int suppressedForTest() {
        return suppressed;
    }

    static synchronized boolean capMarkedForTest() {
        return capMarked;
    }
}
