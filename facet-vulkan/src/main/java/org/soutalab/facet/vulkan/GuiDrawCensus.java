package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.glcompat.DirectGlDrawState;
import org.soutalab.facet.core.glcompat.DrawCommand;
import org.soutalab.facet.core.glcompat.VertexBindingSpan;

/**
 * R-118's discrimination instrument: a debug-gated census of the draws whose screen-space
 * bounding box crosses one configured rectangle, built to name the single draw that paints
 * the diagonal black streak on JEI / Pixelmon creative-inventory screens (measured extent
 * about (577,9) to (524,199), which is why the default rectangle is x 520..585, y 5..205 in
 * screenshot pixels).
 * <p>
 * The static hunt (record PROMPT15-SEATS) refuted the line-widening and strip-conversion
 * candidates and left a candidate it could not seat: one late GUI-pass draw with a broken
 * vertex, a non-planar quad or a degenerate triangle sampling black. The source draw is not
 * statically identifiable because the tree had no per-draw census keyed on screen position -
 * the group-bounds diagnostic ({@code facet.vulkan.groupBounds}) reports a capped sample of
 * groups by format, not every group crossing a place. This census is the missing instrument:
 * while enabled it examines every accepted immediate group and every accepted direct-GL
 * (Lane 3) draw, and prints one {@code FACET_GUI_DRAW_CENSUS} line per draw whose projected
 * bounds intersect the rectangle, carrying (lane, drawMode, formatId, vertexCount, textureId,
 * depthTest, caller stack) - the exact tuple the seat analysis names as the discriminating
 * observation.
 * <p>
 * Seats:
 * <ul>
 *   <li><b>lane2</b> - the immediate accept path, noted from
 *       {@code Lane2ImmediateRecorder.closeCurrentImmediateGroupBody} beside the group-bounds
 *       hook. The bounds are computed with the same originals the bounds diagnostic reads:
 *       the group's own vertex memory at {@code mesh.vertexAddress()} under the mesh layout's
 *       stride and position offset, transformed by the group's stored projection x modelView,
 *       and mapped to pixels through the group's own captured viewport. The caller stack is
 *       captured where the group was created (the offer that opened it), not where it closed,
 *       so it names the drawing caller rather than the state change that happened to close
 *       the batch. A group is one accepted batch: consecutive offers the accept path merged
 *       share one line, with {@code batches} saying how many offers it holds.</li>
 *   <li><b>lane2q</b> - groups that bypass the accept path and enter through
 *       {@code facet$queueImmediateGroup} (the native framebuffer compositor and the model
 *       replay paths). Same bounds computation; the stack is the queueing stack.</li>
 *   <li><b>lane3</b> - {@code VulkanDirectGlSink.submitDraw}, noted once per accepted draw
 *       (after the pipeline exists, before the direct/held split, so held draws count once).
 *       A Lane 3 draw's transform lives inside the guest's own shader, so no screen bounds
 *       exist at the sink: these draws are recorded with {@code bbox=unknown(guestTransform)}
 *       rather than skipped, and the leg reads them by elimination - if no lane2 group
 *       crosses the rectangle in the streak's frame but the streak is on screen, the frame's
 *       lane3 lines are the suspect pool.</li>
 * </ul>
 * A lane2 group whose bounds cannot be computed either (no readable vertex memory, or every
 * vertex behind the camera, or no captured viewport) is likewise recorded with
 * {@code bbox=unknown(<reason>)} instead of being dropped silently.
 * <p>
 * Output discipline: one line per recorded draw on stdout under the {@code [Facet]} prefix,
 * like every other census, plus one {@code FACET_GUI_DRAW_CENSUS_FRAME} summary line per
 * frame (emitted when the next frame's first note arrives) carrying hits / printed /
 * suppressed / unknown counts, so a capped frame still states its totals. The per-frame cap
 * ({@code facet.debug.guiDrawCensusMaxPerFrame}, default 64) is shared by all lanes and by
 * unknown-bounds records: a pathological screen cannot flood the log, and suppression is
 * counted, never silent. A leg reading these lines passes
 * {@code -Dfacet.debug.logLinesPerTag=100000} as usual.
 * <p>
 * Vertex follow-up (added for the quad-naming pass): an admitted lane2 / lane2q group in
 * QUADS or TRIANGLE_STRIP mode with at most {@link #VERTEX_DUMP_MAX} vertices also prints
 * one {@code FACET_GUI_DRAW_CENSUS_VERT} line per vertex, carrying the stored position,
 * the projected screenshot pixel and the uv when the layout has one. A group line alone
 * reports the union bounds of every quad the group holds, which cannot split a two-quad
 * group into its individual quads; the vertex lines can - a displaced or degenerate
 * vertex is directly visible, and a clean quad's stored corners name the rectangle its
 * draw call was asked to paint.
 * <p>
 * Switches: {@code -Dfacet.debug.guiDrawCensus=true} (default off),
 * {@code -Dfacet.debug.guiDrawCensusRect=x0,y0,x1,y1} in screenshot pixels (default
 * {@code 520,5,585,205}), {@code -Dfacet.debug.guiDrawCensusMaxPerFrame=<n>} (default 64).
 * <p>
 * While disabled, the only cost at every seat is one read of the static-final
 * {@link #ENABLED}: the hooks are {@code if (ENABLED)} guards, the stack capture sits inside
 * the same guard at group creation, and no bounds are computed, no string is built and
 * nothing is allocated. That shape is pinned by {@code GuiDrawCensusWiringTest}.
 */
public final class GuiDrawCensus {

    /** The gate: one static-final boolean read per seat while off. */
    public static final boolean ENABLED = DebugProps.bool("facet.debug.guiDrawCensus");

    /** The watched rectangle in screenshot pixels: {minX, minY, maxX, maxY}. */
    static final int[] RECT = parseRect(org.soutalab.facet.core.FacetDebugFlags.probeString("facet.debug.guiDrawCensusRect"));

    /** Most census lines printed per frame, all lanes and unknown-bounds records together. */
    static final int MAX_PER_FRAME =
            Math.max(1, org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.guiDrawCensusMaxPerFrame", 64).intValue());

    /** Most vertices one admitted group may hold for the per-vertex dump to follow it. */
    static final int VERTEX_DUMP_MAX = 96;

    /** Caller-stack frames kept per record, after the instrument's own plumbing is trimmed. */
    private static final int STACK_FRAMES = 6;

    private static final FrameLedger LEDGER = new FrameLedger();

    /** The bounds accumulator of the note in flight; the seats all run on the render thread. */
    private static final Bounds BOUNDS = new Bounds();

    private GuiDrawCensus() {
    }

    private static int[] parseRect(String raw) {
        int[] rect = {520, 5, 585, 205};
        if (raw != null) {
            String[] parts = raw.split(",");
            if (parts.length == 4) {
                try {
                    for (int i = 0; i < 4; i++) {
                        rect[i] = Integer.parseInt(parts[i].trim());
                    }
                } catch (NumberFormatException ignored) {
                    rect = new int[] {520, 5, 585, 205};
                }
            }
        }
        return new int[] {Math.min(rect[0], rect[2]), Math.min(rect[1], rect[3]),
                Math.max(rect[0], rect[2]), Math.max(rect[1], rect[3])};
    }

    /**
     * Notes one accepted immediate group. {@code lane} is {@code "lane2"} for the accept path
     * and {@code "lane2q"} for the queueing path; {@code stack} is the caller stack captured at
     * the seat (group creation for lane2, queueing for lane2q), or null to capture here.
     * Enabled only - the caller guards on {@link #ENABLED}.
     */
    static void noteGroup(String lane, long frameId, ImmediateGroup group, String stack) {
        String summary = LEDGER.roll(frameId);
        if (summary != null) {
            System.out.println(summary);
        }
        VulkanDynamicMesh mesh = group.mesh;
        int vertices = mesh == null ? 0 : mesh.vertexCount();
        String head = " lane=" + lane
                + " mode=" + modeName(group.drawMode) + "(" + group.drawMode + ")"
                + " fmt=" + group.formatId
                + " verts=" + vertices
                + " batches=" + group.batches
                + " tex=" + group.texture
                + " depthTest=" + (group.state != null && group.state.length > 3 ? group.state[3] : -1)
                + " depthWrite=" + (group.state != null && group.state.length > 4 ? group.state[4] : -1)
                + " target=0x" + Long.toHexString(group.target);
        if (mesh == null || vertices <= 0 || mesh.vertexAddress() == 0L) {
            recordUnknown(frameId, head + " bbox=unknown(noVertexMemory)", stack);
            return;
        }
        int[] viewport = group.viewportValues;
        if (viewport == null || viewport.length < 4 || viewport[2] <= 0 || viewport[3] <= 0) {
            recordUnknown(frameId, head + " bbox=unknown(noViewport)", stack);
            return;
        }
        float[] mvp = new float[16];
        multiply(group.projection, group.modelView, mvp);
        BOUNDS.reset(mvp);
        VulkanDynamicMesh.Layout layout = mesh.layout();
        int stride = layout != null ? layout.stride : VulkanImmediateColourRecordsPipeline.VERTEX_BYTES;
        int position = layout != null ? layout.position : 0;
        long base = mesh.vertexAddress();
        for (int vertex = 0; vertex < vertices; vertex++) {
            long offset = base + (long) vertex * stride + position;
            BOUNDS.add(MemoryUtil.memGetFloat(offset), MemoryUtil.memGetFloat(offset + 4),
                    MemoryUtil.memGetFloat(offset + 8));
        }
        if (!BOUNDS.anyInFront()) {
            recordUnknown(frameId, head + " bbox=unknown(allBehind)", stack);
            return;
        }
        if (!BOUNDS.intersects(viewport, RECT)) {
            return;
        }
        float[] px = BOUNDS.pixelBounds(viewport);
        float[] ndc = BOUNDS.ndcBounds();
        LEDGER.noteHit();
        int seq = LEDGER.hits();
        if (LEDGER.admit(MAX_PER_FRAME)) {
            System.out.println("[Facet] FACET_GUI_DRAW_CENSUS frame=" + frameId
                    + " seq=" + seq
                    + head
                    + " bboxPx=[" + Math.round(px[0]) + "," + Math.round(px[1]) + ".."
                    + Math.round(px[2]) + "," + Math.round(px[3]) + "]"
                    + " ndc=[" + round2(ndc[0]) + "," + round2(ndc[1]) + ".."
                    + round2(ndc[2]) + "," + round2(ndc[3]) + "]"
                    + " vp=" + viewport[0] + "," + viewport[1] + " " + viewport[2] + "x" + viewport[3]
                    + " stack=" + (stack != null ? stack : callerStack()));
            if ((group.drawMode == org.lwjgl.opengl.GL11.GL_QUADS
                    || group.drawMode == org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP)
                    && vertices <= VERTEX_DUMP_MAX) {
                dumpVertices(frameId, seq, mesh, mvp, viewport, stride, position,
                        layout != null ? layout.uv : -1, vertices);
            }
        }
    }

    /**
     * Prints one {@code FACET_GUI_DRAW_CENSUS_VERT} line per vertex of an admitted group:
     * the stored position, its projected screenshot pixel ({@code px=behind} when the
     * vertex sits at or behind the camera) and the uv when the mesh layout carries one.
     * The reader regroups QUADS vertices in fours to recover each quad of the group.
     */
    private static void dumpVertices(long frameId, int seq, VulkanDynamicMesh mesh, float[] mvp,
            int[] viewport, int stride, int position, int uv, int vertices) {
        BOUNDS.reset(mvp);
        long base = mesh.vertexAddress();
        for (int vertex = 0; vertex < vertices; vertex++) {
            long offset = base + (long) vertex * stride + position;
            float x = MemoryUtil.memGetFloat(offset);
            float y = MemoryUtil.memGetFloat(offset + 4);
            float z = MemoryUtil.memGetFloat(offset + 8);
            float[] px = BOUNDS.project(x, y, z, viewport);
            StringBuilder line = new StringBuilder();
            line.append("[Facet] FACET_GUI_DRAW_CENSUS_VERT frame=").append(frameId)
                    .append(" seq=").append(seq)
                    .append(" vert=").append(vertex)
                    .append(" raw=(").append(round2(x)).append(',').append(round2(y)).append(',')
                    .append(round2(z)).append(')');
            if (px == null) {
                line.append(" px=behind");
            } else {
                line.append(" px=(").append(round1(px[0])).append(',').append(round1(px[1])).append(')');
            }
            if (uv >= 0) {
                long uvOffset = base + (long) vertex * stride + uv;
                line.append(" uv=(").append(round4(MemoryUtil.memGetFloat(uvOffset)))
                        .append(',').append(round4(MemoryUtil.memGetFloat(uvOffset + 4))).append(')');
            }
            System.out.println(line);
        }
    }

    /**
     * Notes one accepted Lane 3 draw. The guest shader owns the transform, so no screen
     * bounds exist at this seat: the record is unconditional (while enabled) and carries
     * {@code bbox=unknown(guestTransform)}. Enabled only - the caller guards on
     * {@link #ENABLED}.
     */
    static void noteLane3Draw(DirectGlDrawState state, VertexBindingSpan vertices, DrawCommand draw) {
        LEDGER.noteHit();
        LEDGER.noteUnknown();
        if (LEDGER.admit(MAX_PER_FRAME)) {
            int drawn = draw.indexed() ? draw.indexCount() : draw.vertexCount();
            long frame = LEDGER.currentFrame() == Long.MIN_VALUE ? -1L : LEDGER.currentFrame();
            System.out.println("[Facet] FACET_GUI_DRAW_CENSUS frame=" + frame
                    + " seq=" + LEDGER.hits()
                    + " lane=lane3"
                    + " mode=" + state.topology()
                    + " fmt=-1"
                    + " verts=" + drawn
                    + " spanVerts=" + (vertices == null ? -1 : vertices.vertexCount())
                    + " tex=-1"
                    + " depthTest=" + (state.renderState().depthTestEnabled() ? 1 : 0)
                    + " target=" + state.renderTargetId()
                    + " bbox=unknown(guestTransform)"
                    + " stack=" + callerStack());
        }
    }

    private static void recordUnknown(long frameId, String body, String stack) {
        LEDGER.noteHit();
        LEDGER.noteUnknown();
        if (LEDGER.admit(MAX_PER_FRAME)) {
            System.out.println("[Facet] FACET_GUI_DRAW_CENSUS frame=" + frameId
                    + " seq=" + LEDGER.hits()
                    + body
                    + " stack=" + (stack != null ? stack : callerStack()));
        }
    }

    /** Column-major {@code out = projection x modelView}, the group-bounds diagnostic's own order. */
    private static void multiply(float[] projection, float[] modelView, float[] out) {
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                float sum = 0.0f;
                for (int k = 0; k < 4; k++) {
                    sum += projection[k * 4 + row] * modelView[column * 4 + k];
                }
                out[column * 4 + row] = sum;
            }
        }
    }

    private static String round2(float value) {
        return Float.toString(Math.round(value * 100.0f) / 100.0f);
    }

    private static String round1(float value) {
        return Float.toString(Math.round(value * 10.0f) / 10.0f);
    }

    private static String round4(float value) {
        return Float.toString(Math.round(value * 10000.0f) / 10000.0f);
    }

    static String modeName(int glMode) {
        switch (glMode) {
            case org.lwjgl.opengl.GL11.GL_POINTS: return "POINTS";
            case org.lwjgl.opengl.GL11.GL_LINES: return "LINES";
            case org.lwjgl.opengl.GL11.GL_LINE_LOOP: return "LINE_LOOP";
            case org.lwjgl.opengl.GL11.GL_LINE_STRIP: return "LINE_STRIP";
            case org.lwjgl.opengl.GL11.GL_TRIANGLES: return "TRIANGLES";
            case org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP: return "TRIANGLE_STRIP";
            case org.lwjgl.opengl.GL11.GL_TRIANGLE_FAN: return "TRIANGLE_FAN";
            case org.lwjgl.opengl.GL11.GL_QUADS: return "QUADS";
            case org.lwjgl.opengl.GL11.GL_QUAD_STRIP: return "QUAD_STRIP";
            case org.lwjgl.opengl.GL11.GL_POLYGON: return "POLYGON";
            default: return "MODE_" + glMode;
        }
    }

    /**
     * The caller stack for a record: up to {@link #STACK_FRAMES} frames once the instrument's
     * own plumbing (this class and the three seat classes) is trimmed, so the first frame
     * names the code that drew - a mod, the GLSM hooks or the game's own GUI machinery.
     */
    static String callerStack() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        StringBuilder text = new StringBuilder(192);
        int kept = 0;
        for (int i = 1; i < trace.length && kept < STACK_FRAMES; i++) {
            String className = trace[i].getClassName();
            if (className.equals("org.soutalab.facet.vulkan.GuiDrawCensus")
                    || className.equals("org.soutalab.facet.vulkan.Lane2ImmediateRecorder")
                    || className.equals("org.soutalab.facet.vulkan.VulkanDirectGlSink")
                    || className.equals("org.soutalab.facet.vulkan.ModelReplay")
                    || className.equals("org.soutalab.facet.vulkan.NativeFramebufferCompositor")) {
                continue;
            }
            if (kept > 0) {
                text.append(';');
            }
            text.append(className).append('#').append(trace[i].getMethodName());
            kept++;
        }
        return text.length() == 0 ? "none" : text.toString();
    }

    /**
     * Per-frame accounting: the frame the census currently sits on, how many records it
     * produced, how many were printed, and how many carried unknown bounds. The cap is
     * enforced through {@link #admit}: a refused record is suppressed, and the refusal is
     * itself counted so the frame summary can state it.
     */
    static final class FrameLedger {
        private long currentFrame = Long.MIN_VALUE;
        private int hits;
        private int printed;
        private int unknown;

        /**
         * Moves the census to {@code frameId}; when the frame changes and the previous frame
         * produced any record, returns its summary line, else null.
         */
        String roll(long frameId) {
            if (frameId == this.currentFrame) {
                return null;
            }
            String summary = null;
            if (this.currentFrame != Long.MIN_VALUE && this.hits > 0) {
                summary = "[Facet] FACET_GUI_DRAW_CENSUS_FRAME frame=" + this.currentFrame
                        + " hits=" + this.hits
                        + " printed=" + this.printed
                        + " suppressed=" + (this.hits - this.printed)
                        + " unknown=" + this.unknown;
            }
            this.currentFrame = frameId;
            this.hits = 0;
            this.printed = 0;
            this.unknown = 0;
            return summary;
        }

        long currentFrame() {
            return this.currentFrame;
        }

        void noteHit() {
            this.hits++;
        }

        void noteUnknown() {
            this.unknown++;
        }

        int hits() {
            return this.hits;
        }

        /** Whether one more line may print this frame; a yes is spent immediately. */
        boolean admit(int maxPerFrame) {
            if (this.printed >= maxPerFrame) {
                return false;
            }
            this.printed++;
            return true;
        }
    }

    /**
     * Projected-bounds accumulator over one draw's vertices: applies the MVP per vertex,
     * keeps the NDC bounds of the vertices in front of the camera, and answers the
     * pixel-space bounds and the rectangle test. Vertices at or behind the camera
     * ({@code w <= 0}) are counted and excluded, the group-bounds diagnostic's own rule.
     */
    static final class Bounds {
        private final float[] mvp = new float[16];
        private float minX;
        private float maxX;
        private float minY;
        private float maxY;
        private int inFront;
        private int behind;

        void reset(float[] mvp) {
            System.arraycopy(mvp, 0, this.mvp, 0, 16);
            this.minX = Float.MAX_VALUE;
            this.maxX = -Float.MAX_VALUE;
            this.minY = Float.MAX_VALUE;
            this.maxY = -Float.MAX_VALUE;
            this.inFront = 0;
            this.behind = 0;
        }

        void add(float x, float y, float z) {
            float cx = (this.mvp[0] * x) + (this.mvp[4] * y) + (this.mvp[8] * z) + this.mvp[12];
            float cy = (this.mvp[1] * x) + (this.mvp[5] * y) + (this.mvp[9] * z) + this.mvp[13];
            float cw = (this.mvp[3] * x) + (this.mvp[7] * y) + (this.mvp[11] * z) + this.mvp[15];
            if (cw <= 0.0f) {
                this.behind++;
                return;
            }
            this.inFront++;
            float ndcX = cx / cw;
            float ndcY = cy / cw;
            this.minX = Math.min(this.minX, ndcX);
            this.maxX = Math.max(this.maxX, ndcX);
            this.minY = Math.min(this.minY, ndcY);
            this.maxY = Math.max(this.maxY, ndcY);
        }

        /**
         * Projects one stored vertex to screenshot pixels with the same mapping
         * {@link #pixelBounds} applies to the accumulated bounds, or returns null when
         * the vertex sits at or behind the camera (the {@link #add} exclusion rule).
         */
        float[] project(float x, float y, float z, int[] viewport) {
            float cx = (this.mvp[0] * x) + (this.mvp[4] * y) + (this.mvp[8] * z) + this.mvp[12];
            float cy = (this.mvp[1] * x) + (this.mvp[5] * y) + (this.mvp[9] * z) + this.mvp[13];
            float cw = (this.mvp[3] * x) + (this.mvp[7] * y) + (this.mvp[11] * z) + this.mvp[15];
            if (cw <= 0.0f) {
                return null;
            }
            float ndcX = cx / cw;
            float ndcY = cy / cw;
            return new float[] {
                    viewport[0] + (ndcX + 1.0f) * 0.5f * viewport[2],
                    viewport[1] + (1.0f - ndcY) * 0.5f * viewport[3]};
        }

        boolean anyInFront() {
            return this.inFront > 0;
        }

        int behind() {
            return this.behind;
        }

        /** {minNdcX, minNdcY, maxNdcX, maxNdcY} over the in-front vertices. */
        float[] ndcBounds() {
            return new float[] {this.minX, this.minY, this.maxX, this.maxY};
        }

        /**
         * {minPxX, minPxY, maxPxX, maxPxY} in screenshot pixels: x maps straight from NDC,
         * y flips (NDC +1 is the top of the screen in the stored GUI projection), the
         * convention the group-bounds readings were cross-checked against.
         */
        float[] pixelBounds(int[] viewport) {
            float x0 = viewport[0] + (this.minX + 1.0f) * 0.5f * viewport[2];
            float x1 = viewport[0] + (this.maxX + 1.0f) * 0.5f * viewport[2];
            float y0 = viewport[1] + (1.0f - this.maxY) * 0.5f * viewport[3];
            float y1 = viewport[1] + (1.0f - this.minY) * 0.5f * viewport[3];
            return new float[] {x0, y0, x1, y1};
        }

        /** Whether the pixel bounds and {@code rect} ({minX, minY, maxX, maxY}) overlap. */
        boolean intersects(int[] viewport, int[] rect) {
            float[] px = pixelBounds(viewport);
            return px[0] <= rect[2] && px[2] >= rect[0] && px[1] <= rect[3] && px[3] >= rect[1];
        }
    }
}
