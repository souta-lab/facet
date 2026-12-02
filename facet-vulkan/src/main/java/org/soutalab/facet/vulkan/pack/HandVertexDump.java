/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.core.shader.GlVertexLayout;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackMatrixMath;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The registered-input vertex dump: step 1 of the R-358 discrimination
 * (DIAG-HAND-TRANSFORM-2026-12-02 section 4). The hand acceptance leg
 * proved registration recovered (HAND/MODEL inputs are captured and, per
 * LOGCHECK-HAND-LEDGER-2026-12-02, drawn on both GPUs with no ledger
 * skip), yet the presentation splits by GPU - nothing at all on UHD 630,
 * transform-broken geometry on RX 6400. The transform code is one path
 * with no GPU branch, so the split can only live in the payload values
 * themselves, and this instrument prints them: for each captured HAND /
 * MODEL input, the payload's model view and projection, the first raw
 * vertices, the capture seat's texture facts, and a CPU recomputation of
 * the clip / NDC coordinates the vertex stage will produce
 * ({@code projection * modelView * position}, the main windows' own
 * values - the shadow window's recomposition is not the payload's fact
 * and is not applied here). The recomputation is GPU-free, so whether
 * the two GPUs' dumps agree is itself the first discrimination axis of
 * the diagnosis' pre-registered verdict table.
 *
 * <p>The seat is the capture funnel ({@link Lane2CaptureSession#capture}):
 * every Lane 2 input of both capture seats - the model replay seat and
 * the immediate seat - passes through it with its ledger facts and its
 * payload side by side, and the payload is immutable after capture, so
 * the values read here are the values the windows consume. Two facts of
 * the diagnosis' list do not exist at this seat and are not invented:
 * the display-list id is dropped by the model seat before registration
 * (inputs of one list share that list's model view at capture, so list
 * groups are reconstructed from model-view equality in the dump), and
 * the model seat's raw bound texture name is replaced by its white
 * fallback before registration, so the ledger's bound texture name is
 * printed as recorded and the white-substitution case is read off the
 * payload's texture view beside it. The {@code seat} field is a derived
 * label from two hard facts: only the model seat ever classifies a
 * MODEL input, and only the immediate seat fills the rendered-item id
 * (inside its rendered-item bracket, which is where the first-person
 * held item is captured); a HAND input with no item id reads
 * {@code plain} - either seat's unbracketed draw, not told apart.
 *
 * <p>Armed by {@code -Dfacet.debug.handVertexDump=true} (default off).
 * While disarmed the session holds no dump at all - {@link #create}
 * returns null - so the capture path pays one null check per input and
 * nothing else. While armed, output is bounded three ways: a frame
 * window ({@code -Dfacet.debug.handVertexDumpFrame}, the first session
 * frame id, default 0; {@code -Dfacet.debug.handVertexDumpFrames}, the
 * window length, default 4), a per-kind budget per frame
 * ({@code -Dfacet.debug.handVertexDumpMaxPerKind}, default 16), and a
 * raw-vertex count per input
 * ({@code -Dfacet.debug.handVertexDumpVertices}, default 24). Shadow
 * supply sweep captures are not observed: the sweep's inputs exist for
 * the shadow window alone, and the symptom under discrimination is the
 * main windows' presentation.
 *
 * <p>Output: one {@code FACET_HAND_VERTEX_DUMP} line per observed input
 * (identity and texture facts, the two matrices, the first raw vertex
 * positions, and the clip statistics over every vertex), preceded once
 * per JVM by an {@code armed} line carrying the resolved configuration,
 * so a leg can prove from the log that the instrument was on.
 */
final class HandVertexDump {

    /** The parsed instrument configuration. */
    record Config(long firstFrame, long frameCount, int maxPerKind, int maxVertices) {

        /** Whether a session frame id falls inside the dump window. */
        boolean inWindow(long frameId) {
            return frameId >= firstFrame && frameId - firstFrame < frameCount;
        }
    }

    /**
     * The CPU-recomputed clip facts of one payload: how many vertices
     * land behind the eye ({@code wNegative}) or on it ({@code wZero}),
     * how many fall inside the Vulkan clip volume
     * ({@code inside}: w &gt; 0, |x| &le; w, |y| &le; w, 0 &le; z &le; w),
     * how many of the w &gt; 0 vertices fall below / above the z range,
     * how many produced a NaN, and the NDC bounding box over the
     * w &gt; 0, non-NaN vertices (NaN bounds when there are none), plus
     * the first vertex's clip coordinates.
     */
    record ClipStats(int n, int wPositive, int wNegative, int wZero, int inside,
                     int zBelow, int zAbove, int nan,
                     float minX, float minY, float minZ,
                     float maxX, float maxY, float maxZ,
                     float firstClipX, float firstClipY, float firstClipZ, float firstClipW) {

        static ClipStats empty() {
            return new ClipStats(0, 0, 0, 0, 0, 0, 0, 0,
                    Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN, Float.NaN,
                    Float.NaN, Float.NaN, Float.NaN, Float.NaN);
        }
    }

    /** The clip recomputation's vertex budget: a payload's vertex cap is far above any model list. */
    static final int MAX_CLIP_VERTICES = 65536;

    private static final AtomicBoolean ARMED_PRINTED = new AtomicBoolean();

    private final Config config;
    private int handSeen;
    private int modelSeen;

    /**
     * Builds the dump when armed, or returns null when the gate is off -
     * the session's disarmed state is the absence of the dump, so no
     * per-input cost exists beyond the session's null check.
     */
    static HandVertexDump create() {
        if (!DebugProps.bool("facet.debug.handVertexDump")) {
            return null;
        }
        Config config = parseConfig(
                Integer.getInteger("facet.debug.handVertexDumpFrame", 0),
                Integer.getInteger("facet.debug.handVertexDumpFrames", 4),
                Integer.getInteger("facet.debug.handVertexDumpMaxPerKind", 16),
                Integer.getInteger("facet.debug.handVertexDumpVertices", 24));
        if (ARMED_PRINTED.compareAndSet(false, true)) {
            System.out.println("FACET_HAND_VERTEX_DUMP armed frameWindow=["
                    + config.firstFrame() + "," + (config.firstFrame() + config.frameCount())
                    + ") maxPerKind=" + config.maxPerKind()
                    + " vertices=" + config.maxVertices());
            System.out.flush();
        }
        return new HandVertexDump(config);
    }

    HandVertexDump(Config config) {
        this.config = config;
    }

    /** The pure configuration parse: negative counts clamp to zero, a zero window dumps nothing. */
    static Config parseConfig(long firstFrame, long frameCount, int maxPerKind, int maxVertices) {
        return new Config(firstFrame,
                Math.max(0L, frameCount),
                Math.max(0, maxPerKind),
                Math.max(0, maxVertices));
    }

    /**
     * The derived seat label of one input (see the class doc): MODEL is
     * the model seat's alone; a rendered-item id is the immediate seat's
     * alone; anything else is not told apart.
     */
    static String seatOf(Lane2CaptureLedger.InputKind kind, int renderedItemId) {
        if (kind == Lane2CaptureLedger.InputKind.MODEL) {
            return "model";
        }
        return renderedItemId != -1 ? "item" : "plain";
    }

    /**
     * Observes one registered input at the capture funnel. Only HAND and
     * MODEL inputs inside the frame window and inside their kind's
     * per-frame budget produce a line; everything else returns at once.
     */
    void observe(long frameId, long id, Lane2CaptureLedger.InputKind kind,
                 int boundTextureName, Lane2CaptureSession.Payload payload) {
        if (kind != Lane2CaptureLedger.InputKind.HAND
                && kind != Lane2CaptureLedger.InputKind.MODEL) {
            return;
        }
        if (!config.inWindow(frameId)) {
            return;
        }
        if (kind == Lane2CaptureLedger.InputKind.HAND) {
            if (++handSeen > config.maxPerKind()) {
                return;
            }
        } else if (++modelSeen > config.maxPerKind()) {
            return;
        }
        System.out.println(describe(config, frameId, id, kind, boundTextureName, payload));
        System.out.flush();
    }

    /** The one dump line of an observed input, in full. */
    static String describe(Config config, long frameId, long id,
                           Lane2CaptureLedger.InputKind kind, int boundTextureName,
                           Lane2CaptureSession.Payload payload) {
        StringBuilder line = new StringBuilder(1024);
        line.append("FACET_HAND_VERTEX_DUMP frame=").append(frameId)
                .append(" id=").append(id)
                .append(" kind=").append(kind)
                .append(" seat=").append(seatOf(kind, payload.renderedItemId()))
                .append(" boundTex=").append(boundTextureName)
                .append(" texView=").append(payload.textureView())
                .append(" texSampler=").append(payload.textureSampler())
                .append(" entity=").append(payload.entityId())
                .append(" player=").append(payload.player())
                .append(" item=").append(payload.renderedItemId())
                .append(" fmt=").append(payload.formatId())
                .append(" mode=").append(payload.drawMode())
                .append(" verts=").append(payload.vertexCount());
        line.append(" mv=").append(matrixText(payload.modelView()));
        line.append(" proj=").append(matrixText(payload.projection()));
        float[] positions = positions(payload.vertices(), payload.formatId(),
                config.maxVertices());
        line.append(" pos=[");
        for (int i = 0; i + 2 < positions.length; i += 3) {
            if (i > 0) {
                line.append(';');
            }
            line.append('(').append(f4(positions[i])).append(',')
                    .append(f4(positions[i + 1])).append(',')
                    .append(f4(positions[i + 2])).append(')');
        }
        line.append(']');
        ClipStats stats = clipStats(payload.modelView(), payload.projection(),
                payload.vertices(), payload.formatId());
        line.append(" clip={n=").append(stats.n())
                .append(" wPos=").append(stats.wPositive())
                .append(" wNeg=").append(stats.wNegative())
                .append(" wZero=").append(stats.wZero())
                .append(" inside=").append(stats.inside())
                .append(" zBelow=").append(stats.zBelow())
                .append(" zAbove=").append(stats.zAbove())
                .append(" nan=").append(stats.nan())
                .append(" ndc=[").append(f4(stats.minX())).append(',')
                .append(f4(stats.minY())).append(',').append(f4(stats.minZ()))
                .append("..").append(f4(stats.maxX())).append(',')
                .append(f4(stats.maxY())).append(',').append(f4(stats.maxZ()))
                .append("] first=(").append(f4(stats.firstClipX())).append(',')
                .append(f4(stats.firstClipY())).append(',')
                .append(f4(stats.firstClipZ())).append(',')
                .append(f4(stats.firstClipW())).append(")}");
        return line.toString();
    }

    /**
     * The first {@code maxVertices} raw vertex positions of a payload,
     * flattened xyz, read with the repack's own convention (the layout
     * table's POSITION field, little-endian floats). Empty when the
     * format names no layout, the layout carries no float position, or
     * the payload holds no complete vertex.
     */
    static float[] positions(byte[] vertices, int formatId, int maxVertices) {
        GlVertexLayout.Layout layout = GlVertexLayout.layout(formatId);
        if (layout == null || vertices == null || maxVertices <= 0) {
            return new float[0];
        }
        GlVertexLayout.FieldSpec position = layout.field(GlVertexLayout.Field.POSITION);
        if (position == null || position.storage() != GlVertexLayout.Storage.FLOAT32
                || position.components() < 3 || layout.strideBytes() <= 0) {
            return new float[0];
        }
        int count = Math.min(maxVertices, vertices.length / layout.strideBytes());
        float[] out = new float[count * 3];
        ByteBuffer in = ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN);
        for (int v = 0; v < count; v++) {
            int base = v * layout.strideBytes() + position.offsetBytes();
            out[v * 3] = in.getFloat(base);
            out[v * 3 + 1] = in.getFloat(base + 4);
            out[v * 3 + 2] = in.getFloat(base + 8);
        }
        return out;
    }

    /**
     * Recomputes every vertex's clip coordinates on the CPU,
     * {@code projection * modelView * (x, y, z, 1)} in the matrix math's
     * column-major convention, and summarises them (see
     * {@link ClipStats}). An unusable matrix or layout yields
     * {@link ClipStats#empty()}; the vertex walk is capped at
     * {@link #MAX_CLIP_VERTICES} so a pathological payload cannot make
     * the instrument the frame's cost.
     */
    static ClipStats clipStats(float[] modelView, float[] projection,
                               byte[] vertices, int formatId) {
        if (modelView == null || modelView.length < 16
                || projection == null || projection.length < 16) {
            return ClipStats.empty();
        }
        GlVertexLayout.Layout layout = GlVertexLayout.layout(formatId);
        if (layout == null || vertices == null || layout.strideBytes() <= 0) {
            return ClipStats.empty();
        }
        GlVertexLayout.FieldSpec position = layout.field(GlVertexLayout.Field.POSITION);
        if (position == null || position.storage() != GlVertexLayout.Storage.FLOAT32
                || position.components() < 3) {
            return ClipStats.empty();
        }
        float[] combined = new float[16];
        PackMatrixMath.multiply(projection, modelView, combined);
        int count = Math.min(MAX_CLIP_VERTICES, vertices.length / layout.strideBytes());
        ByteBuffer in = ByteBuffer.wrap(vertices).order(ByteOrder.LITTLE_ENDIAN);
        int wPositive = 0;
        int wNegative = 0;
        int wZero = 0;
        int inside = 0;
        int zBelow = 0;
        int zAbove = 0;
        int nan = 0;
        float minX = Float.NaN;
        float minY = Float.NaN;
        float minZ = Float.NaN;
        float maxX = Float.NaN;
        float maxY = Float.NaN;
        float maxZ = Float.NaN;
        float firstX = Float.NaN;
        float firstY = Float.NaN;
        float firstZ = Float.NaN;
        float firstW = Float.NaN;
        for (int v = 0; v < count; v++) {
            int base = v * layout.strideBytes() + position.offsetBytes();
            float x = in.getFloat(base);
            float y = in.getFloat(base + 4);
            float z = in.getFloat(base + 8);
            float cx = combined[0] * x + combined[4] * y + combined[8] * z + combined[12];
            float cy = combined[1] * x + combined[5] * y + combined[9] * z + combined[13];
            float cz = combined[2] * x + combined[6] * y + combined[10] * z + combined[14];
            float cw = combined[3] * x + combined[7] * y + combined[11] * z + combined[15];
            if (v == 0) {
                firstX = cx;
                firstY = cy;
                firstZ = cz;
                firstW = cw;
            }
            if (Float.isNaN(cx) || Float.isNaN(cy) || Float.isNaN(cz) || Float.isNaN(cw)) {
                nan++;
                continue;
            }
            if (cw > 0.0f) {
                wPositive++;
                float nx = cx / cw;
                float ny = cy / cw;
                float nz = cz / cw;
                if (Math.abs(nx) <= 1.0f && Math.abs(ny) <= 1.0f
                        && nz >= 0.0f && nz <= 1.0f) {
                    inside++;
                }
                if (nz < 0.0f) {
                    zBelow++;
                } else if (nz > 1.0f) {
                    zAbove++;
                }
                if (Float.isNaN(minX)) {
                    minX = maxX = nx;
                    minY = maxY = ny;
                    minZ = maxZ = nz;
                } else {
                    minX = Math.min(minX, nx);
                    minY = Math.min(minY, ny);
                    minZ = Math.min(minZ, nz);
                    maxX = Math.max(maxX, nx);
                    maxY = Math.max(maxY, ny);
                    maxZ = Math.max(maxZ, nz);
                }
            } else if (cw < 0.0f) {
                wNegative++;
            } else {
                wZero++;
            }
        }
        return new ClipStats(count, wPositive, wNegative, wZero, inside,
                zBelow, zAbove, nan, minX, minY, minZ, maxX, maxY, maxZ,
                firstX, firstY, firstZ, firstW);
    }

    /** One matrix as sixteen fixed-point values, or {@code short} when it is not one. */
    private static String matrixText(float[] matrix) {
        if (matrix == null || matrix.length < 16) {
            return "short";
        }
        StringBuilder out = new StringBuilder(160);
        out.append('[');
        for (int i = 0; i < 16; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(f6(matrix[i]));
        }
        return out.append(']').toString();
    }

    private static String f4(float value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private static String f6(float value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }
}
