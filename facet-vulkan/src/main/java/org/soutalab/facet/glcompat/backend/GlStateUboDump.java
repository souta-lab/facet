package org.soutalab.facet.glcompat.backend;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockBufferDesc;
import org.soutalab.facet.vulkan.shader.ModGlslTranslator.BlockBinding;

/**
 * The GLSTATE uniform block's actual values at Lane 3 draw time, built for the
 * R-287 discrimination leg (DIAG-R287-PRESENTATION section 4, item 1 - the
 * readout the prog41 dump leg handed over as its item 3 and no instrument
 * provided): for every draw whose program carries a uniform block listening at
 * guest binding point 0 - the FP2 LOD terrain family's {@code GLSTATE} block -
 * one line naming the resolved supply (the guest buffer, the indexed range it
 * was bound with, and the sink descriptor the resolve produced) and the first
 * {@value #BLOCK_BYTES} bytes at the resolved offset, read from the guest
 * buffer's CPU shadow - the very bytes the sink mirror is uploaded from.
 *
 * <p>The block layout the decode assumes is the family's own std140 layout
 * (prog41 shader originals): GlCamera 96 bytes (modelviewprojection 64,
 * position_floor at 64, position_fract at 80) and GlFog 32 bytes (color at
 * 96, density at 112, start at 116, end at 120, scale at 124). The decode is
 * printed beside the full raw hex of the same bytes, so a layout surprise is
 * recoverable from the log itself; the instrument takes no position on what
 * the values should be - the leg's pre-registered table compares them against
 * the GL-side fog state (fogStart 768 / fogEnd 1024, so end 1024 and scale
 * 1/256 with the sky colour are the healthy reading).
 *
 * <p>Emission is change-only per (program, block): the family's programs draw
 * tens of thousands of times per frame with a block that changes at most when
 * the guest rewrites it, so a per-draw line would spend the whole bound on the
 * first frame. Every distinct supply state - buffer, range, descriptor, and
 * bytes - prints exactly once, in draw order; a state that repeats prints
 * nothing. The forms with no bytes are verdicts of their own and print on the
 * same change rule: {@code form=standin-zero} when the resolve handed the sink
 * its zero stand-in (no buffer at the point, or a buffer the sink could not
 * materialise - the shader then reads zeros, fog colour (0,0,0,0) included),
 * and {@code form=no-shadow} when a materialised buffer has no CPU shadow to
 * read at this seat.
 *
 * <p>Armed by {@code -Dfacet.debug.glstateUboDump=true}, default off, and
 * bounded to {@link #MAX_LINES} printed lines per process; the bound is
 * {@code -Dfacet.debug.glstateUboDumpLimit} when set (values below 1 fall back
 * to the default of {@value #DEFAULT_MAX_LINES}), and the first change the
 * bound suppresses prints one {@code FACET_GLSTATE_UBO_CAP} marker. The lines
 * pass through {@code FacetLogLimiter}'s per-tag bound (16 by default), so an
 * armed leg must also raise {@code -Dfacet.debug.logLinesPerTag} for the full
 * budget to reach the log. Disarmed, the only cost at the draw seat is the
 * {@link #enabled()} read: no resolve result is retained and no byte is read.
 */
public final class GlStateUboDump {

    /** The line bound every run before the limit property existed was capped by. */
    static final int DEFAULT_MAX_LINES = 512;

    static final int MAX_LINES = boundedLimit(
            Integer.getInteger("facet.debug.glstateUboDumpLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);

    /** Bytes read per block: the GLSTATE block's full std140 extent. */
    static final int BLOCK_BYTES = 128;

    private static final int GL_UNIFORM_BUFFER = 0x8A11;

    private static final int FORM_BYTES = 0;
    private static final int FORM_STANDIN = 1;
    private static final int FORM_NO_SHADOW = 2;

    // The family's std140 member offsets (see the class doc).
    private static final int OFF_MVP = 0;
    private static final int OFF_POSITION_FLOOR = 64;
    private static final int OFF_POSITION_FRACT = 80;
    private static final int OFF_FOG_COLOR = 96;
    private static final int OFF_FOG_DENSITY = 112;
    private static final int OFF_FOG_START = 116;
    private static final int OFF_FOG_END = 120;
    private static final int OFF_FOG_SCALE = 124;

    private static volatile boolean enabled = DebugProps.bool("facet.debug.glstateUboDump");
    private static int lines;
    private static int suppressed;
    private static boolean capMarked;
    private static final Map<Long, State> LAST = new HashMap<>();

    private GlStateUboDump() {}

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    public static boolean enabled() {
        return enabled;
    }

    /**
     * The draw-seat entry: walks the program's blocks in the resolve's own
     * order (storage blocks consume no uniform index) and notes every uniform
     * block listening at guest binding point 0. Called by the assembler right
     * after the resolve it hands the sink, with that same resolve result, so
     * the line states the supply as the draw will consume it.
     */
    public static void noteDraw(int guestProgram, DirectGlRecords.Program program,
                                DirectGlResourceStore store, BlockBufferDesc[] resolved) {
        if (!enabled || program == null || program.compiled == null) {
            return;
        }
        var blocks = program.compiled.blocks();
        int uniformIndex = 0;
        for (int i = 0; i < blocks.size() && i < resolved.length; i++) {
            BlockBinding block = blocks.get(i);
            if ("buffer".equals(block.storage())) {
                continue;
            }
            Integer ledgerPoint = program.uniformBlockBindingPoints.get(uniformIndex);
            uniformIndex++;
            int point = DirectGlBlockBuffers.guestBindingPoint(block, ledgerPoint);
            if (point != 0) {
                continue;
            }
            int guestBuffer = store.getIndexedBufferBinding(GL_UNIFORM_BUFFER, point);
            long[] range = guestBuffer != 0
                    ? store.getIndexedBufferRange(GL_UNIFORM_BUFFER, point) : null;
            DirectGlRecords.Buffer record = guestBuffer != 0 ? store.buffers.get(guestBuffer) : null;
            noteBlock(guestProgram, i, block.name(), guestBuffer, range, resolved[i],
                    record != null ? record.shadow : null);
        }
    }

    /**
     * Notes one point-0 uniform block's supply state for one draw: builds the
     * candidate state (the resolved descriptor, the indexed range, and up to
     * {@value #BLOCK_BYTES} shadow bytes at the resolved offset), and prints
     * one line when - and only when - the state differs from the last state
     * printed for this (program, block). Package-private and driven directly
     * by the contract tests with a crafted shadow.
     */
    static synchronized void noteBlock(int guestProgram, int blockIndex, String blockName,
                                       int guestBuffer, long[] range, BlockBufferDesc desc,
                                       ByteBuffer shadow) {
        if (!enabled) {
            return;
        }
        int form;
        byte[] bytes = null;
        ByteOrder order = null;
        int shadowCapacity = -1;
        if (desc.bufferHandle() == 0L) {
            form = FORM_STANDIN;
        } else if (shadow == null) {
            form = FORM_NO_SHADOW;
        } else {
            form = FORM_BYTES;
            ByteBuffer view = shadow.duplicate();
            view.order(shadow.order());
            order = shadow.order();
            shadowCapacity = view.capacity();
            long offset = desc.offsetBytes();
            int start = offset <= 0 ? 0
                    : offset >= view.capacity() ? view.capacity() : (int) offset;
            int count = Math.min(BLOCK_BYTES, view.capacity() - start);
            bytes = new byte[count];
            view.position(start);
            view.get(bytes);
        }
        State next = new State(form, guestBuffer,
                range != null ? range[0] : -1L, range != null ? range[1] : -1L,
                desc.bufferHandle(), desc.offsetBytes(), desc.sizeBytes(), shadowCapacity, bytes);
        long key = ((long) guestProgram << 32) | (blockIndex & 0xFFFFFFFFL);
        if (next.equals(LAST.get(key))) {
            return;
        }
        if (lines >= MAX_LINES) {
            suppressed++;
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_GLSTATE_UBO_CAP limit=" + MAX_LINES);
            }
            return;
        }
        lines++;
        LAST.put(key, next);
        System.out.println("[Facet] FACET_GLSTATE_UBO " + describe(
                guestProgram, blockIndex, blockName, guestBuffer, range, desc, next, order));
    }

    private static String describe(int guestProgram, int blockIndex, String blockName,
                                   int guestBuffer, long[] range, BlockBufferDesc desc,
                                   State state, ByteOrder order) {
        StringBuilder sb = new StringBuilder();
        sb.append("prog=").append(guestProgram);
        sb.append(" block=").append(blockIndex);
        sb.append(" name=").append(blockName);
        sb.append(" point=0");
        sb.append(" guestBuf=").append(guestBuffer);
        if (range != null) {
            sb.append(" range=[").append(range[0]).append(',').append(range[1]).append(')');
        } else {
            sb.append(" range=whole");
        }
        sb.append(" descSink=").append(desc.bufferHandle());
        sb.append(" descOff=").append(desc.offsetBytes());
        sb.append(" descSize=").append(desc.sizeBytes());
        switch (state.form) {
            case FORM_STANDIN -> sb.append(" form=standin-zero");
            case FORM_NO_SHADOW -> sb.append(" form=no-shadow");
            default -> {
                sb.append(" shadowCap=").append(state.shadowCapacity);
                sb.append(" bytes=").append(state.bytes.length);
                if (state.bytes.length >= BLOCK_BYTES) {
                    sb.append(' ').append(decode(state.bytes, order));
                }
                sb.append(" hex=").append(hex(state.bytes));
            }
        }
        return sb.toString();
    }

    /**
     * The decoded GLSTATE fields over one full block: the camera summary
     * (matrix diagonal, position floor and fract) and the fog member values,
     * read as floats in the shadow's own byte order - the order the guest's
     * writes landed in, so the values are the ones the guest wrote.
     */
    static String decode(byte[] block, ByteOrder order) {
        ByteBuffer view = ByteBuffer.wrap(block).order(order);
        StringBuilder sb = new StringBuilder();
        sb.append("mvpDiag=(")
                .append(view.getFloat(OFF_MVP)).append(',')
                .append(view.getFloat(OFF_MVP + 20)).append(',')
                .append(view.getFloat(OFF_MVP + 40)).append(',')
                .append(view.getFloat(OFF_MVP + 60)).append(')');
        sb.append(" camFloor=(")
                .append(view.getFloat(OFF_POSITION_FLOOR)).append(',')
                .append(view.getFloat(OFF_POSITION_FLOOR + 4)).append(',')
                .append(view.getFloat(OFF_POSITION_FLOOR + 8)).append(')');
        sb.append(" camFract=(")
                .append(view.getFloat(OFF_POSITION_FRACT)).append(',')
                .append(view.getFloat(OFF_POSITION_FRACT + 4)).append(',')
                .append(view.getFloat(OFF_POSITION_FRACT + 8)).append(')');
        sb.append(" fogColor=(")
                .append(view.getFloat(OFF_FOG_COLOR)).append(',')
                .append(view.getFloat(OFF_FOG_COLOR + 4)).append(',')
                .append(view.getFloat(OFF_FOG_COLOR + 8)).append(',')
                .append(view.getFloat(OFF_FOG_COLOR + 12)).append(')');
        sb.append(" fogDensity=").append(view.getFloat(OFF_FOG_DENSITY));
        sb.append(" fogStart=").append(view.getFloat(OFF_FOG_START));
        sb.append(" fogEnd=").append(view.getFloat(OFF_FOG_END));
        sb.append(" fogScale=").append(view.getFloat(OFF_FOG_SCALE));
        return sb.toString();
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    /** One printed supply state; equality is the change rule of {@link #noteBlock}. */
    private static final class State {
        final int form;
        final int guestBuffer;
        final long rangeOffset;
        final long rangeSize;
        final long sinkHandle;
        final long descOffset;
        final long descSize;
        final int shadowCapacity;
        final byte[] bytes;

        State(int form, int guestBuffer, long rangeOffset, long rangeSize, long sinkHandle,
              long descOffset, long descSize, int shadowCapacity, byte[] bytes) {
            this.form = form;
            this.guestBuffer = guestBuffer;
            this.rangeOffset = rangeOffset;
            this.rangeSize = rangeSize;
            this.sinkHandle = sinkHandle;
            this.descOffset = descOffset;
            this.descSize = descSize;
            this.shadowCapacity = shadowCapacity;
            this.bytes = bytes;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof State that)) {
                return false;
            }
            return this.form == that.form
                    && this.guestBuffer == that.guestBuffer
                    && this.rangeOffset == that.rangeOffset
                    && this.rangeSize == that.rangeSize
                    && this.sinkHandle == that.sinkHandle
                    && this.descOffset == that.descOffset
                    && this.descSize == that.descSize
                    && this.shadowCapacity == that.shadowCapacity
                    && Arrays.equals(this.bytes, that.bytes);
        }

        @Override
        public int hashCode() {
            return Arrays.hashCode(this.bytes) * 31 + this.guestBuffer;
        }
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void setEnabledForTest(boolean value) {
        enabled = value;
    }

    static synchronized void resetForTest() {
        lines = 0;
        suppressed = 0;
        capMarked = false;
        LAST.clear();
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
