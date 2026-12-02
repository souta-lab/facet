package org.soutalab.facet.glcompat.ffp;

import org.joml.Matrix4f;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.states.Color4;

/**
 * Bounded per-draw matrix dump for the glprobe residual seat C (R-117): the draws the
 * converter passes present with an identity model-view-projection - a local quad lands
 * at exactly the screen-centre half-size an identity MVP produces, and the world-space
 * quads vanish off-screen. The FFP matrix supply chain has two seats that both produce
 * that signature and cannot be split statically: (a) the tracked matrix stacks in
 * {@code GLStateManager} are themselves identity at the draw (the game's camera setup
 * never entered the tracking), or (b) the stacks are right but the per-program
 * generation gate in {@link Uniforms} judged them unchanged and left the program's
 * initial (identity) MVP in place. This dump prints, for each FFP draw inside a small
 * frame window, the tracked model-view and projection (16 values each), the MVP the
 * program actually holds (the last values {@code uploadMatrices} sent it, or
 * {@code none} when it never received one), the current colour, and the program id -
 * the five readings the split turns on. A tracked stack that is already identity
 * convicts (a); a correct tracked stack beside {@code none} or a stale MVP convicts
 * (b).
 *
 * <p>Armed by {@code -Dfacet.debug.ffpMatrixDump=true}; the window is frames
 * {@code -Dfacet.debug.ffpMatrixDumpFrame} (default 0) through that frame plus
 * {@code -Dfacet.debug.ffpMatrixDumpFrames} (default 1), counted by {@link
 * ShaderManager#endFrame()}, and a hard cap of {@link #MAX_LINES} lines bounds the
 * whole dump whatever the window says. The cap is
 * {@code -Dfacet.debug.ffpMatrixDumpLimit} when set (values below 1 fall back to
 * the default of {@value #DEFAULT_MAX_LINES}, the cap every run before the
 * property existed was bounded by), and the first in-window line the cap
 * suppresses prints one {@code FACET_GLPROBE_FFP_MATRIX_CAP} marker, so a capped
 * dump is never silently indistinguishable from a complete one (glprobe
 * evolution stage 1, design section 4.2). The frame count starts at the process's
 * first frame, so an armed leg must aim the window at a frame after the world
 * exists - left at the default it spends the dump on the loading frame. The lines
 * pass through {@code FacetLogLimiter}'s per-tag bound (16 by default), so an
 * armed leg must also raise {@code -Dfacet.debug.logLinesPerTag} for the full
 * line budget to reach the log. The uploaded-matrix stash is keyed by program and
 * bounded to {@link #MAX_PROGRAMS} programs, evicting the least recently uploaded
 * entry past the bound: a program's own upload is always recorded, so a full stash
 * can never make a program that was sent a matrix read as {@code none}. This is a
 * diagnostic dump, not a permanent census: it exists to split one branch and goes
 * away with the fix.
 */
public final class FfpMatrixDump {

    /** The line cap every run before the limit property existed was bounded by. */
    static final int DEFAULT_MAX_LINES = 64;

    static final int MAX_LINES = boundedLimit(
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.ffpMatrixDumpLimit", DEFAULT_MAX_LINES), DEFAULT_MAX_LINES);
    static final int MAX_PROGRAMS = 64;

    private static volatile boolean enabled = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.debug.ffpMatrixDump");
    private static volatile int firstFrame = Math.max(0,
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.ffpMatrixDumpFrame", 0));
    private static volatile int frameCount = Math.max(1,
            org.soutalab.facet.core.FacetDebugFlags.probeInt("facet.debug.ffpMatrixDumpFrames", 1));

    private static int frame;
    private static int lines;
    private static boolean capMarked;
    // Access-ordered so the bound evicts the least recently uploaded program instead
    // of refusing new entries: program ids are monotonic and never reused, so a
    // refuse-at-cap stash would die permanently partway into a run and start
    // reporting "none" for programs that were in fact sent matrices - the exact
    // misreading this dump exists to prevent.
    private static final java.util.Map<Integer, Uploaded> UPLOADED =
            new java.util.LinkedHashMap<Integer, Uploaded>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<Integer, Uploaded> eldest) {
                    return size() > MAX_PROGRAMS;
                }
            };

    /** The matrices one program has actually been sent, per slot; null = never sent. */
    private static final class Uploaded {
        float[] modelView;
        float[] projection;
        float[] mvp;
    }

    private FfpMatrixDump() {}

    public static boolean enabled() {
        return enabled;
    }

    /** Advances the dump's frame clock; called once per rendered frame by ShaderManager. */
    public static synchronized void noteFrameEnd() {
        if (enabled) {
            frame++;
        }
    }

    /** Records the model-view matrix an upload actually sent the program. */
    public static void noteUploadedModelView(int programId, Matrix4f matrix) {
        if (!enabled) {
            return;
        }
        synchronized (FfpMatrixDump.class) {
            Uploaded uploaded = uploaded(programId);
            if (uploaded != null) {
                uploaded.modelView = copyOf(matrix);
            }
        }
    }

    /** Records the projection matrix an upload actually sent the program. */
    public static void noteUploadedProjection(int programId, Matrix4f matrix) {
        if (!enabled) {
            return;
        }
        synchronized (FfpMatrixDump.class) {
            Uploaded uploaded = uploaded(programId);
            if (uploaded != null) {
                uploaded.projection = copyOf(matrix);
            }
        }
    }

    /** Records the MVP matrix an upload actually sent the program. */
    public static void noteUploadedMvp(int programId, Matrix4f matrix) {
        if (!enabled) {
            return;
        }
        synchronized (FfpMatrixDump.class) {
            Uploaded uploaded = uploaded(programId);
            if (uploaded != null) {
                uploaded.mvp = copyOf(matrix);
            }
        }
    }

    /**
     * One FFP draw: prints the tracked stacks, the program's uploaded MVP and the
     * current colour when the dump is armed, the frame is inside the window, and the
     * line budget remains. {@code matricesUploaded} says whether this draw's own
     * uniform upload re-sent the matrices (false = the generation gate kept the
     * program's previous values, which is branch (b)'s signature when the tracked
     * stacks are non-identity).
     */
    public static void noteDraw(int programId, boolean matricesUploaded) {
        if (!enabled) {
            return;
        }
        final String line;
        synchronized (FfpMatrixDump.class) {
            if (!claimLine()) {
                return;
            }
            Uploaded uploaded = UPLOADED.get(programId);
            Color4 color = GLStateManager.getColor();
            line = formatLine(frame, programId, matricesUploaded,
                    color.getRed(), color.getGreen(), color.getBlue(), color.getAlpha(),
                    copyOf(GLStateManager.getModelViewMatrix()),
                    copyOf(GLStateManager.getProjectionMatrix()),
                    uploaded == null ? null : uploaded.mvp,
                    uploaded == null ? null : uploaded.modelView,
                    uploaded == null ? null : uploaded.projection);
        }
        System.out.println(line);
    }

    private static Uploaded uploaded(int programId) {
        Uploaded uploaded = UPLOADED.get(programId);
        if (uploaded == null) {
            uploaded = new Uploaded();
            UPLOADED.put(programId, uploaded);
        }
        return uploaded;
    }

    private static boolean inWindow() {
        return frame >= firstFrame && frame < firstFrame + frameCount;
    }

    private static int boundedLimit(int value, int defaultValue) {
        return value >= 1 ? value : defaultValue;
    }

    /**
     * Claims one line of the dump budget: true (and the line counted) only inside the window.
     * A claim refused by the cap inside the window marks the cap once, so the readout
     * carries the fact it was truncated; a claim refused by the window is not a cap
     * event and marks nothing.
     */
    static synchronized boolean claimLine() {
        if (!inWindow()) {
            return false;
        }
        if (lines >= MAX_LINES) {
            if (!capMarked) {
                capMarked = true;
                System.out.println("[Facet] FACET_GLPROBE_FFP_MATRIX_CAP limit=" + MAX_LINES);
            }
            return false;
        }
        lines++;
        return true;
    }

    private static float[] copyOf(Matrix4f matrix) {
        if (matrix == null) {
            return null;
        }
        float[] out = new float[16];
        matrix.get(out);
        return out;
    }

    /**
     * The dump line's shape, pure for the contract tests. The uploaded MVP is the
     * decisive reading; when a program was never sent an MVP (it consumes the two
     * matrices separately, or the gate never let an upload through), the line says
     * {@code none} and carries the separately uploaded matrices instead when they
     * exist, so "never sent anything" and "sent the halves" stay distinguishable.
     */
    static String formatLine(int frame, int programId, boolean matricesUploaded,
                             float colorR, float colorG, float colorB, float colorA,
                             float[] trackedMv, float[] trackedProj,
                             float[] uploadedMvp, float[] uploadedMv, float[] uploadedProj) {
        StringBuilder line = new StringBuilder("[Facet] FACET_GLPROBE_FFP_MATRIX");
        line.append(" frame=").append(frame)
                .append(" prog=").append(programId)
                .append(" uploaded=").append(matricesUploaded)
                .append(" color=").append(colorR).append(',').append(colorG)
                .append(',').append(colorB).append(',').append(colorA)
                .append(" trackedMv=").append(matrixText(trackedMv))
                .append(" trackedProj=").append(matrixText(trackedProj))
                .append(" uploadedMvp=").append(matrixText(uploadedMvp));
        if (uploadedMvp == null && (uploadedMv != null || uploadedProj != null)) {
            line.append(" uploadedMv=").append(matrixText(uploadedMv))
                    .append(" uploadedProj=").append(matrixText(uploadedProj));
        }
        return line.toString();
    }

    private static String matrixText(float[] values) {
        if (values == null) {
            return "none";
        }
        StringBuilder text = new StringBuilder("[");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                text.append(',');
            }
            text.append(values[i]);
        }
        return text.append(']').toString();
    }

    // -- test seams (the flags are process properties; tests drive the state directly) --

    static synchronized void setEnabledForTest(boolean value) {
        enabled = value;
    }

    static synchronized void setWindowForTest(int first, int count) {
        firstFrame = first;
        frameCount = count;
    }

    static synchronized void resetForTest() {
        frame = 0;
        lines = 0;
        capMarked = false;
        UPLOADED.clear();
    }

    static synchronized boolean capMarkedForTest() {
        return capMarked;
    }

    static synchronized int frameForTest() {
        return frame;
    }

    static synchronized int linesForTest() {
        return lines;
    }

    static synchronized boolean inWindowForTest() {
        return inWindow();
    }

    static synchronized float[] uploadedMvpForTest(int programId) {
        Uploaded uploaded = UPLOADED.get(programId);
        return uploaded == null || uploaded.mvp == null ? null : uploaded.mvp.clone();
    }
}
