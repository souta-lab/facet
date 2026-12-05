package org.soutalab.facet.vulkan;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Deque;
import org.soutalab.facet.core.DebugProps;

/**
 * The coalesced font run: the pending glyph vertices, the buffer that holds them, the run key that closes a run, and
 * the submission of a completed run through the owner's sink.
 * <p>
 * Ownership (docs/history/refactoring-plan.md R3b, first half): this class owns the font domain's pending state - the bytes a
 * glyph append adds, the matrix/colour/alpha/texture witnesses that decide whether a glyph may join the open run, the
 * counters that say how the runs went out, and the retention of a run the sink refused or abandoned so its glyphs are
 * not lost. It owns no GL or Vulkan state, holds no backend reference, and never reads a field of the backend: the two
 * interfaces below are the whole contract, and both are implemented by the owner.
 * <p>
 * The method names are the ones the backend calls today ({@code facet$fontAppend},
 * {@code facet$flushPendingFontBatch}, {@code facet$fontMatrixBoundary}, {@code facet$fontBatchSummary},
 * {@code facet$setFontPreFlush}), so the wiring is one-to-one and the {@code FACET_VERIFY} line can be compared
 * byte for byte before and after.
 * <p>
 * Deliberately narrow: {@link FontRunState} exposes the fifteen values a font run needs, not the backend's fields.
 * That is the permanent shape for this domain (unlike the report's provisional widening), and it is why the class can
 * move again without touching the renderer.
 * <p>
 * Two things this class changes on purpose, both to be read in the record rather than inferred:
 * <ul>
 * <li><b>Retention.</b> Today a refused or abandoned run loses its glyphs: the flush marks the run inactive and zeroes
 * its bytes before it submits, so a {@code false} return or a thrown submission leaves nothing to retry. The existing
 * re-queue is group-level (the immediate window's abort path) and does not cover the run's own pending bytes. The
 * retention here is <em>implemented and unexercised</em> until a leg actually refuses a run - the counters in
 * {@link #facet$fontRetentionSummary()} say whether it fired, and nothing was added to
 * {@link #facet$fontBatchSummary()} so the verification line is unchanged either way.</li>
 * <li><b>The target witness.</b> The run key today has no target, so a run can span a switch between the main
 * framebuffer and another one and be drawn into the wrong pass; this class includes the target identity in the key.</li>
 * <li><b>The draw-state witness.</b> The owner's batch path reads the live blend/depth/cull/colour-mask/scissor state
 * when it builds the group a run is submitted as, so a run appended under one draw state and submitted under another
 * is drawn with the state of the submission. The key covered colour, texture, alpha test, target and matrices; it did
 * not cover the rest of the state the group captures. This class now does, through the default methods on
 * {@link FontRunState}, and counts the runs that witness closes in {@link #facet$fontStateSummary()}.</li>
 * </ul>
 */
public final class FontBatch {

    /**
     * Read-only view of the owner's state: the values that decide whether a glyph may join the open run and what the
     * run is drawn under. Implemented by the owner, pulled at append and flush time, never allocated per glyph.
     */
    public interface FontRunState {
        /** The device stalled or the capture is dirty: a run may not be started (the normal path owns the capture). */
        boolean stalled();

        /** Matrices are dirty in the mirror: the run's matrices would not be the ones it was appended under. */
        boolean matricesDirty();

        /** Whether the main framebuffer is the current render target. */
        boolean mainTarget();

        /** The identity of the current render target, for the per-target retention queue. */
        long targetIdentity();

        /** Whether {@code TEXTURE_2D} is enabled on the base unit. */
        boolean texture2dEnabled();

        /** The name bound on the base unit. */
        int boundTextureName();

        /** The white texture the run falls back to when no texture is bound. */
        int whiteTextureId();

        float colorRed();

        float colorGreen();

        float colorBlue();

        float colorAlpha();

        boolean alphaTestEnabled();

        float alphaFuncReference();

        /**
         * The alpha comparison function (the GL enum), which the group captures with the reference and the push block
         * carries at offset 100. It was not in the run key: a run held across a change of the function was drawn with
         * the function of its <em>submission</em> for every quad, which is the same hole the reference and the draw
         * state were put in the key to close. The default is 0, the shaders' "test disabled" value, so a state view
         * that does not answer it keeps the old behaviour exactly.
         */
        default int alphaFuncSelector() {
            return 0;
        }

        /** The current projection matrix, 16 floats. */
        float[] projection();

        /** The current model-view matrix, 16 floats. */
        float[] modelView();

        /**
         * The draw state the run's quads will actually be drawn under, read at submit time by the owner's batch
         * path: {@code ImmediateGroup} captures the decoded GL state (blend, depth, cull) and the scissor box into
         * the group it builds, and a group is only built when the held run is finally offered.
         * <p>
         * These are part of the run key for the same reason the matrices are, and the reason is measured twice over
         * already: a run held across a matrix change came out as garbled menu buttons, a rotated splash and
         * block-like copyright text, and the scissor had to be captured per group because a group spanning a scissor
         * change was clipped by whatever rectangle was live at record time. The colour, texture, alpha test, target
         * and matrices were in the key; the rest of the state the group captures was not, so a run appended under
         * one draw state and submitted under another is drawn with the state of the *submission*, not of its first
         * quad. That is the hole this witness closes.
         * <p>
         * Defaults are "no change": a state view that does not answer them keeps the old behaviour exactly, which is
         * what makes the wiring one commit per side.
         */
        default boolean depthTestEnabled() {
            return true;
        }

        /** Whether depth writes are on, which the group's pipeline state carries with the test. */
        default boolean depthWriteEnabled() {
            return true;
        }

        /** Whether blending is on. */
        default boolean blendEnabled() {
            return true;
        }

        /** Whether face culling is on (the glyph strip's winding is the game's, not this class's, to change). */
        default boolean cullEnabled() {
            return false;
        }

        /**
         * The cull triple the run must be closed across: the enable, the face and the winding, encoded as
         * {@code VulkanCullState} encodes it.
         * <p>
         * {@link #cullEnabled()} alone is one third of the state the group is drawn under. A caller that keeps culling
         * on and switches {@code glCullFace(GL_FRONT)} between two glyph runs changes which of the two windings
         * survives; a key that only sees the enable keeps one run open and draws the earlier quads under the later
         * face - the same hole the immediate pipelines had until the face reached them. The default answers the enable
         * with GL's default pair, so a view that does not implement this keeps the old behaviour exactly.
         */
        default int cullState() {
            return cullEnabled()
                    ? org.soutalab.facet.vulkan.VulkanCullState.encode(true, 0x0405, 0x0901)
                    : org.soutalab.facet.vulkan.VulkanCullState.NONE;
        }

        /** The colour write mask, {@code 0xF} when every channel is written. */
        default int colorMask() {
            return 0xF;
        }

        /**
         * The scissor rectangle the run will be clipped by, packed as {@code (x << 48) | (y << 32) | (w << 16) | h},
         * or {@code 0} when the scissor is off. Packed rather than four calls because this is read per glyph.
         */
        default long scissorKey() {
            return 0L;
        }

        /**
         * The font atlas rectangle of the texture a glyph segment was appended under (QUEUE 631), or {@code null}
         * when that texture is not a registered page of the facet font atlas.
         * <p>
         * The game side already gathers every unicode page and the ASCII sheet into one atlas texture and draws
         * its own fast path from it; a segment that still arrives bound with a per-page texture (the window path's
         * glyphs, interleaved with atlas segments of the same string) would close the open run at the texture
         * witness and start another. With the page's rectangle the batch rewrites the segment's UVs into atlas
         * space as it copies them and keys the run by the atlas, so the two halves of one string stay one run.
         * The default is {@code null} - no aggregation - so a state view that does not answer it keeps the old
         * behaviour exactly.
         */
        default FontAtlasRemap atlasRemap(int texture) {
            return null;
        }
    }

    /**
     * The owner's submission of one completed run. Returning {@code false} means the run was refused; throwing means
     * it could not be submitted. Either way the batch retains the run and offers it again at the next flush, because a
     * refused run that is dropped is text drawn by nobody.
     */
    public interface RunSink {
        boolean submit(Run run);
    }

    interface MappedRun extends AutoCloseable {
        long address();

        int capacity();

        @Override
        void close();
    }

    @FunctionalInterface
    interface RunAllocator {
        MappedRun allocate(int capacity, int stride);
    }

    void setRunAllocator(RunAllocator allocator) {
        this.runAllocator = allocator;
    }

    /**
     * One completed run: the vertices and the state they were appended under. {@link #address} points into the
     * batch's pending buffer and is only valid for the duration of the {@link RunSink#submit} call - the batch copies
     * the bytes only if the run has to be retained.
     */
    public static final class Run {
        public final Object format;
        public final int stride;
        public final int formatId;
        public final long address;
        public final int vertexCount;
        final MappedRun mappedRun;
        public final int drawMode;
        public final int texture;
        public final boolean alphaTest;
        public final float alphaRef;
        public final float[] projection;
        public final float[] modelView;
        public final long targetIdentity;
        /** How this run was closed: {@code intervening}, {@code boundary} or {@code state-change}. */
        public final String how;

        Run(Object format, int stride, int formatId, long address, int vertexCount, int drawMode, int texture,
                boolean alphaTest, float alphaRef, float[] projection, float[] modelView, long targetIdentity,
                String how, MappedRun mappedRun) {
            this.format = format;
            this.stride = stride;
            this.formatId = formatId;
            this.address = address;
            this.vertexCount = vertexCount;
            this.mappedRun = mappedRun;
            this.drawMode = drawMode;
            this.texture = texture;
            this.alphaTest = alphaTest;
            this.alphaRef = alphaRef;
            this.projection = projection;
            this.modelView = modelView;
            this.targetIdentity = targetIdentity;
            this.how = how;
        }
    }

    /** A run the sink refused or that threw, kept with its own copy of the bytes until it can be offered again. */
    private static final class RetainedRun {
        final Object format;
        final int stride;
        final int formatId;
        final int drawMode;
        final int texture;
        final boolean alphaTest;
        final float alphaRef;
        final float[] projection;
        final float[] modelView;
        final long targetIdentity;
        final ByteBuffer vertices;
        final int vertexCount;

        RetainedRun(Run run, ByteBuffer copy) {
            this.format = run.format;
            this.stride = run.stride;
            this.formatId = run.formatId;
            this.drawMode = run.drawMode;
            this.texture = run.texture;
            this.alphaTest = run.alphaTest;
            this.alphaRef = run.alphaRef;
            this.projection = run.projection;
            this.modelView = run.modelView;
            this.targetIdentity = run.targetIdentity;
            this.vertices = copy;
            this.vertexCount = run.vertexCount;
        }
    }

    /**
     * Batching is unconditional: every glyph joins the open run rather than going back to its own
     * {@code submitImmediateBatch} call. (History: batching was adopted as the default after the one-flag A/B control
     * attributed crashes and picture changes to the coalescing rather than to the tree; the off arm was removed in
     * QUEUE 396.)
     */

    /**
     * Retention is unconditional, not a flag: a refused or abandoned run is kept and offered again, because a refused
     * run that is dropped is text drawn by nobody. (History: retention was the fix adopted as the default; the
     * diagnostic arm that dropped the run and counted it was removed in QUEUE 396 - correctness does not depend on a
     * lab flag, the same shape as the native texture copy.)
     */

    /** Bounds on the retention queue: a refused run is kept, but a session that can never submit must not grow. */
    private static final int MAX_RETAINED_RUNS = 64;

    /**
     * Consecutive refusals after which retained re-offers back off for {@link #RETAINED_BACKOFF_NANOS}. Three, so an
     * isolated refusal - the case the retention contract exists for - is still retried at the very next flush, and
     * only a run the sink keeps refusing pays the delay.
     */
    private static final int RETAINED_BACKOFF_REFUSALS = 3;
    /** How long retained re-offers pause once the backoff has engaged; see {@link #offer}. */
    private static final long RETAINED_BACKOFF_NANOS = 50_000_000L;
    private static final int MAX_RETAINED_BYTES = 4 * 1024 * 1024;

    /**
     * The colour witness's rule, unconditional since QUEUE 396 removed the mode switch.
     * <p>
     * The colour is <em>per vertex</em> for every font run: the glyph capture writes the live colour into the quad's
     * four bytes, the textured vertex stage passes {@code a_Color} through unchanged, and the fragment stage reads
     * {@code v_Color}. The push block's {@code u_ColorR/G/B} is read only by the GL_COMBINE branch, which is selected
     * by a <em>negative</em> alpha reference - a state no text draw uses. So for a run whose alpha reference is
     * non-negative the colour the group is submitted under cannot reach the picture, and a run may span a colour
     * change.
     * <p>
     * The adopted {@code combine} rule is that the colour is compared only where the push block's colour can reach
     * the picture. (History: {@code all} compared the colour on every run - the previous behaviour, and the side the
     * earlier acceptance was taken on - and {@code off} removed the witness everywhere; both arms were removed in
     * QUEUE 396. The merge {@code combine} buys is the one the {@code off} arm measured (menu runs 284 -> 123, frame
     * 3.8 -> 3.7 ms) without the one case that arm gets wrong.)
     */

    /**
     * Whether a run's colour has to match for the next glyph to join it.
     * <p>
     * The answer is "only under the combine": {@code immediate_tex_color.frag} multiplies the
     * sample by the <em>vertex</em> colour and reads {@code u_ColorR/G/B} only inside
     * {@code if (u_AlphaRef < 0.0)}, the GL_COMBINE branch a negative alpha reference selects. Every other branch -
     * the alpha test and the no-test path - never reads the push colour, so a run that spans a colour change draws
     * each quad with its own vertex colour and the picture is the one a run per colour would have produced.
     * <p>
     * The alpha reference is compared by the key on its own line, so a run can never span a change of the branch: when
     * the reference moves the run closes there whether or not the colour was compared. That is what makes this
     * narrowing safe rather than a bet - the only runs whose key loses the colour are the ones whose submission colour
     * the fragment stage cannot read.
     */
    static boolean facet$colourWitnessNeeded(float alphaReference) {
        return alphaReference < 0.0F;
    }

    /**
     * Which comparison closed the run, one slot per comparison in {@link #facet$fontRunMatches}, in the order the
     * method compares them. The question this answers is the one the run count raises: the world frame starts one run
     * per string segment, and the only way to fold two segments is to know which value differs between them.
     * Incremented once per closed run (94 a frame on the measured world scene), so it costs nothing.
     * <p>
     * Stage 8 (S8-d shrink): the slots are the shim's comparisons, not the seventeen hand-kept witnesses the batch
     * carried before. The pipeline state a run was opened under is one {@link PipelineStateKey} now (slot
     * {@code key}); what the key does not carry stays a named comparison of its own - the alpha pair the key has no
     * slot for, and the binding the run submits under (texture, the conditional colour, scissor, target, matrices).
     */
    private static final String[] WITNESS_NAMES = {"key", "alphaRef", "alphaFunc", "texture", "colour",
            "scissor", "target", "projection", "modelView"};
    private final int[] witnessMismatches = new int[WITNESS_NAMES.length];

    /** The run's vertices, owned by this batch and grown as needed; the font's own buffer is copied into it. */
    private ByteBuffer pendingVertices;
    private RunAllocator runAllocator;
    private MappedRun pendingMappedRun;
    private int pendingBytesUsed;
    private int pendingVertexCount;
    private Object pendingFormat;
    private int pendingStride;
    private int pendingFormatId;
    private int pendingDrawMode;
    /** The cheap state witnesses a run was started with: a change in any of them flushes it through the normal path. */
    private int pendingTexture = -1;
    private static final boolean APPEND_DEBUG = org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.fontAppend.debug");
    private int appendLogged;
    private long pendingColorBits;
    /**
     * The one state key the open run was started under (stage 8, S8-d shrink): the pipeline state the owner's view
     * reported, packed by {@link PipelineStateKey#pack} from the view's own values - see
     * {@link #facet$fontStateKey}. Before the shrink the run's identity was seventeen hand-kept witness fields
     * compared one by one; the key is that comparison in the upstream form, at the same granularity: the view never
     * witnessed blend factors, the depth function, lighting or the shade model, so the pack is fed constants for
     * those under its own erasure rules, and what the key has no slot for - the alpha reference and function - is
     * kept as a raw comparison beside it, the same residual shape the model path keeps beside its key.
     */
    private PipelineStateKey pendingKey;
    private float pendingAlphaRef;
    /** The alpha comparison function the open run was started under; see {@link FontRunState#alphaFuncSelector()}. */
    private int pendingAlphaFunc;
    private long pendingScissorKey;
    private boolean pendingActive;
    /** The matrix pair the open run was started under; a change flushes it, as the normal path's group key does. */
    private final float[] pendingProjection = new float[16];
    private final float[] pendingModelView = new float[16];
    /** The target the open run was appended for; a run is only re-offered to the target it was written for. */
    private long pendingTargetIdentity;

    /**
     * Flush invocations per caller-declared reason, including the ones that found no pending run.
     * <p>
     * The total alone said 3,962 calls a frame against 9 runs, but not which call site produced them - and the
     * state-change boundary turned out to be only 8% of it. Split by reason so the next reading names the site.
     */
    /** Which half of the work probe said yes, so a gate that does not reduce the calls can be read, not guessed. */
    private long workBecausePending;
    private long workBecauseCapture;

    private long flushCallsIntervening;
    private long flushCallsBoundary;
    private long flushCallsStateChange;

    /** Whether a flush is executing on this thread; the re-entrancy guard in {@link #facet$flushPendingFontBatch}. */
    private boolean flushInProgress;
    /** How many re-entrant flush calls the guard turned away; reported with the retention census. */
    private long flushReentriesSuppressed;

    /** Offers refused in a row, across the open run and the retained queue; reset by any accepted offer. */
    private int consecutiveOfferRefusals;
    /** While {@code System.nanoTime()} is below this, retained re-offers pause; set by {@link #offer}. */
    private long retainedRetryNotBeforeNanos;
    /** How many retained re-offers the backoff turned away; reported with the retention census. */
    private long retainedOffersThrottled;

    /** How each coalesced run was flushed: by an intervening submission, a boundary, or a state change. */
    private int flushedIntervening;
    private int flushedBoundary;
    private int flushedStateChange;
    /**
     * Runs that were closed because the draw state the group captures at submit time changed since the run's first
     * quad. Counted apart from {@link #flushedStateChange} so a leg can say whether the witness ever fired, and kept
     * out of {@code facet$fontBatchSummary()} because that string is quoted by past acceptances byte for byte.
     */
    private int flushedDrawState;
    /** Glyph quads appended to a run and runs started, so "batched" is a quantity and not a claim. */
    private long quadsAppended;
    private long batchesStarted;
    /**
     * Segments whose UVs were rewritten into the font atlas at append time (QUEUE 631). Counted apart and kept
     * out of {@code facet$fontBatchSummary()} for the same reason {@link #flushedDrawState} is: that string is
     * quoted by past acceptances byte for byte. The font census line carries this count instead.
     */
    private long atlasAggregatedSegments;
    private long appendNanos;
    /**
     * Degenerate separator vertices inserted between glyphs of a strip run (see {@link #facet$fontAppend}): the
     * joining triangles a strip would otherwise draw between consecutive glyphs are the user-visible bars.
     */
    private long stripSeparators;

    /**
     * Runs the sink refused or that threw, oldest first, with their own copy of the bytes. Kept per target: a run is
     * only re-offered when its own target is current, so a run for a framebuffer that is never bound again waits
     * instead of being drawn into another target's pass.
     */
    private final Deque<RetainedRun> retained = new ArrayDeque<RetainedRun>();
    private long retainedBytes;
    private long retainedRuns;
    private long retainedQuads;
    private long retainedDroppedRuns;
    private long retainedDroppedQuads;
    private long retainedBoundaryDroppedRuns;
    private long retainedBoundaryDroppedQuads;
    private long retainedReofferedRuns;
    private long retainedReofferedQuads;
    /** Bounded log for retained runs dropped at a frame boundary; see facet$dropRetainedAtFrameBoundary. */
    private int retainedBoundaryLogs;
    /** Bounded log for retained runs dropped due to cap overflow; see retain. */
    private int retainedOverflowLogs;

    private FontRunState state;
    private RunSink sink;
    /**
     * The capture-side per-string font buffer's flush, run at the top of {@link #facet$flushPendingFontBatch}: the
     * capture accumulates a string's glyphs itself and hands them over in one append, so every point that would flush
     * this run must first pull in whatever the capture is still holding.
     */
    private Runnable preFlush;

    /**
     * Whether the capture is holding glyphs this run has not seen yet.
     * <p>
     * The pre-flush hook above can only be asked by running it, and running it is what makes
     * {@code facet$flushPendingFontBatch} cost something (~20 ns) at the ~4,000 calls a frame the GlStateManager
     * setters produce. This answers the same question as one boolean read, so a caller can skip the call entirely
     * when there is neither a pending run nor anything buffered.
     */
    private java.util.function.BooleanSupplier captureWork;

    /** The owner's state view; called once at wiring time, never per glyph. */
    public void facet$setFontRunState(FontRunState state) {
        this.state = state;
    }

    /** The owner's submission; called once at wiring time. */
    public void facet$setFontRunSink(RunSink sink) {
        this.sink = sink;
    }

    /** Wires the capture's "am I holding glyphs" probe, so a flush with nothing to do can be skipped. */
    public void facet$setFontCaptureWork(java.util.function.BooleanSupplier probe) {
        this.captureWork = probe;
    }

    /**
     * {@return whether a flush would have anything to do} - a pending run, or glyphs the capture is still holding.
     */
    public boolean facet$hasWork() {
        if (this.pendingActive) {
            this.workBecausePending++;
            return true;
        }
        java.util.function.BooleanSupplier probe = this.captureWork;
        if (probe != null && probe.getAsBoolean()) {
            this.workBecauseCapture++;
            return true;
        }
        return false;
    }

    /** {@return which half of the work probe said yes}. */
    public String fontWorkSummary() {
        return "pending=" + this.workBecausePending + " capture=" + this.workBecauseCapture;
    }

    /** Registers the capture's pre-flush hook; invoked with {@code null} to clear it. */
    public void facet$setFontPreFlush(Runnable hook) {
        this.preFlush = hook;
    }

    /**
     * Adds one glyph's vertices to the open run, starting a run if there is none, and returns whether the run took
     * them. {@code false} means the caller must submit the batch through the normal path instead.
     * <p>
     * The vertices are copied, not aliased: the font's buffer is refilled for the next glyph. On a strip or fan run a
     * pair of degenerate vertices is inserted first - a copy of the previous glyph's last vertex and a copy of the new
     * glyph's first - because a strip of 4N vertices draws 4N-2 triangles, so the last vertices of one glyph connect
     * to the first of the next and the connecting triangles are the 1-px bars between characters.
     */
    public boolean facet$fontAppend(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
                                      int vertexCount, int drawMode) {
        long started = System.nanoTime();
        try {
            if (vertexAddress == 0L || vertexCount <= 0 || vertexStride <= 0) {
                return false;
            }
            FontRunState view = this.state;
            if (view == null || this.sink == null) {
                return false;
            }
            if (view.stalled() || view.matricesDirty() || !view.mainTarget()) {
                // The normal path owns the capture (matrices, stall handling, target routing); a run is only started
                // from a state that has already been captured.
                return false;
            }
            int texture = view.texture2dEnabled() ? view.boundTextureName() : view.whiteTextureId();
            // QUEUE 631: a segment bound with a font page that lives in the facet atlas is keyed by the atlas
            // and its UVs are rewritten into atlas space below, so it joins the run the atlas-bound segments of
            // the same string opened instead of closing it at the texture witness. Only the textured colour
            // format (id 2, LegacyImmediateCapture.FORMAT_POSITION_TEX_COLOR) carries UVs at a fixed offset -
            // 12 bytes of position, then U and V - so only it can be rewritten; anything else keeps its key.
            FontAtlasRemap remap = null;
            if (formatId == 2) {
                remap = view.atlasRemap(texture);
                if (remap != null) {
                    texture = remap.atlasTexture;
                }
            }
            if (APPEND_DEBUG && appendLogged < 80) {
                appendLogged++;
                System.out.println("[Facet] FACET_FONTAPPEND tex=" + texture + " mode=" + drawMode
                        + " verts=" + vertexCount + " pendingTex=" + this.pendingTexture
                        + " pendingVerts=" + this.pendingVertexCount);
            }
            long colourBits = facet$fontColourBits(view);
            float alphaRef = view.alphaFuncReference();
            int alphaFunc = view.alphaFuncSelector();
            long scissorKey = view.scissorKey();
            PipelineStateKey key = facet$fontStateKey(view, formatId, vertexStride);
            if (this.pendingActive
                    && !facet$fontRunMatches(key, formatId, vertexStride, drawMode, texture, colourBits,
                            alphaRef, alphaFunc, scissorKey, view)) {
                facet$noteWitnessMismatch(key, formatId, vertexStride, drawMode, texture, colourBits,
                        alphaRef, alphaFunc, scissorKey, view);
                if (!key.equals(this.pendingKey) || this.pendingScissorKey != scissorKey) {
                    this.flushedDrawState++;
                }
                facet$flushPendingFontBatch("state-change");
            }
            if (!this.pendingActive) {
                this.pendingFormat = vertexFormat;
                this.pendingStride = vertexStride;
                this.pendingFormatId = formatId;
                this.pendingDrawMode = drawMode;
                this.pendingTexture = texture;
                this.pendingColorBits = colourBits;
                this.pendingKey = key;
                this.pendingAlphaRef = alphaRef;
                this.pendingAlphaFunc = alphaFunc;
                this.pendingScissorKey = scissorKey;
                System.arraycopy(view.projection(), 0, this.pendingProjection, 0, 16);
                System.arraycopy(view.modelView(), 0, this.pendingModelView, 0, 16);
                this.pendingTargetIdentity = view.targetIdentity();
                this.pendingBytesUsed = 0;
                this.pendingVertexCount = 0;
                this.pendingActive = true;
                this.batchesStarted++;
            }
            int bytes = vertexCount * vertexStride;
            boolean needsSeparator = this.pendingVertexCount > 0
                    && (drawMode == org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP
                            || drawMode == org.lwjgl.opengl.GL11.GL_TRIANGLE_FAN);
            int separatorBytes = needsSeparator ? 2 * vertexStride : 0;
            facet$ensurePendingFontCapacity(this.pendingBytesUsed + separatorBytes + bytes);
            long base = pendingAddress();
            if (needsSeparator) {
                long previousVertex = base + this.pendingBytesUsed - vertexStride;
                org.lwjgl.system.MemoryUtil.memCopy(previousVertex, base + this.pendingBytesUsed, vertexStride);
                org.lwjgl.system.MemoryUtil.memCopy(vertexAddress, base + this.pendingBytesUsed + vertexStride,
                        vertexStride);
                this.pendingBytesUsed += separatorBytes;
                this.pendingVertexCount += 2;
                this.stripSeparators++;
            }
            long destination = base + this.pendingBytesUsed;
            org.lwjgl.system.MemoryUtil.memCopy(vertexAddress, destination, bytes);
            if (remap != null) {
                // The separator's second vertex is a copy of this segment's first vertex taken from the source,
                // so it is rewritten together with the segment; the separator's first vertex is a copy of the
                // previous glyph's last vertex out of this buffer, already in atlas space from its own append.
                long first = needsSeparator ? destination - vertexStride : destination;
                int remappedVertices = vertexCount + (needsSeparator ? 1 : 0);
                for (int i = 0; i < remappedVertices; i++) {
                    long uv = first + (long) i * vertexStride + 12L;
                    org.lwjgl.system.MemoryUtil.memPutFloat(uv,
                            remap.remapU(org.lwjgl.system.MemoryUtil.memGetFloat(uv)));
                    org.lwjgl.system.MemoryUtil.memPutFloat(uv + 4L,
                            remap.remapV(org.lwjgl.system.MemoryUtil.memGetFloat(uv + 4L)));
                }
                this.atlasAggregatedSegments++;
            }
            this.pendingBytesUsed += bytes;
            this.pendingVertexCount += vertexCount;
            this.quadsAppended++;
            return true;
        } catch (RuntimeException | LinkageError error) {
            // The caller names the refusal; the run's state is left as it was so the bytes are not lost.
            return false;
        } finally {
            this.appendNanos += System.nanoTime() - started;
        }
    }

    /**
     * A matrix change is a boundary for the coalesced font run. The run's quads were appended while these matrices were
     * current, and the submission path captures the matrices at submit time - so a run held across a matrix change
     * would be drawn with the transform of whatever came last (the measured symptom with the batching on: garbled menu
     * button labels, a rotated splash and block-like copyright text). Flushing before the change is applied keeps
     * every quad with the matrices it was written for.
     */
    public void facet$fontMatrixBoundary() {
        // Called on every matrix change in the game - thousands a frame - and 9 of those have a run to submit. With
        // neither a pending run nor glyphs held by the capture there is nothing to flush and nothing whose ordering a
        // skip could change, so the answer is known without asking. Measured before this gate: 3,280 of the 3,641
        // flushes in a frame came from here.
        if (!facet$hasWork()) {
            return;
        }
        facet$flushPendingFontBatch("state-change");
    }


    private float lastColorR = Float.NaN;
    private float lastColorG = Float.NaN;
    private float lastColorB = Float.NaN;
    private float lastColorA = Float.NaN;
    private long lastColorBits;

    /** The current colour as four quantised bytes packed into one long: the run's colour witness. */
    private long facet$fontColourBits(FontRunState view) {
        float r = view.colorRed();
        float g = view.colorGreen();
        float b = view.colorBlue();
        float a = view.colorAlpha();
        if (r == this.lastColorR && g == this.lastColorG && b == this.lastColorB && a == this.lastColorA) {
            return this.lastColorBits;
        }
        // Packed as four bytes, not as float bit patterns: the first version shifted each 32-bit pattern by 48/32/16/0
        // and masked the low 16 bits, which for ordinary colours (1.0f = 0x3F800000, 0.25f, 0.0f) is zero - the
        // witness was 0 for almost every colour, so runs merged across colour changes, including the shadow pass and
        // its light pass. The quantised byte is what the vertex data carries anyway.
        long bits = ((long) facet$colourByte(r) << 24)
                | ((long) facet$colourByte(g) << 16)
                | ((long) facet$colourByte(b) << 8)
                | facet$colourByte(a);
        this.lastColorR = r;
        this.lastColorG = g;
        this.lastColorB = b;
        this.lastColorA = a;
        this.lastColorBits = bits;
        return bits;
    }

    private static int facet$colourByte(float value) {
        int quantised = Math.round(value * 255.0f);
        return quantised < 0 ? 0 : Math.min(quantised, 255);
    }

    /**
     * The shim's state key for one segment: the view's pipeline state packed into the upstream
     * {@link PipelineStateKey}, the only state identity a run carries (stage 8, S8-d shrink).
     * <p>
     * The pack is fed the values the view actually witnesses - blend on/off, colour mask, depth test/write, the
     * encoded cull triple, the alpha test and function. The values the view has never witnessed (blend factors and
     * equations, the depth function, lighting, the shade model) are constants, under the pack's own erasure rules:
     * the witness granularity is exactly the one the seventeen hand-kept fields compared before the shrink, no
     * finer and no coarser. The format fold is the font path's own identity for (format id, stride); the key is
     * only ever compared against keys built here, never against the model or batcher keys.
     */
    private static PipelineStateKey facet$fontStateKey(FontRunState view, int formatId, int stride) {
        return PipelineStateKey.pack(formatId * 1_000_003 ^ stride,
                view.blendEnabled(), 0, 0, 0, 0, 0, 0,
                view.colorMask(),
                view.depthTestEnabled(), 0, view.depthWriteEnabled(),
                view.cullState(),
                view.alphaTestEnabled(), view.alphaFuncSelector(),
                false, 0);
    }

    private boolean facet$fontRunMatches(PipelineStateKey key, int formatId, int stride, int drawMode,
                                           int texture, long colourBits, float alphaRef, int alphaFunc,
                                           long scissorKey, FontRunState view) {
        // The matrix pair is part of the binding, exactly as it is for the normal path's group key: a run that spans
        // a matrix change is drawn with one matrix for all of its quads. Leaving it out was measured as the garbled
        // menu - the button labels, the rotated splash text and the copyright line came out as blocks while the
        // unscaled footer text stayed legible, because the scaled and rotated draws were merged into a run opened
        // under a different transform.
        // The draw state is the same contract one step further out: the owner's batch path reads the live state when
        // it builds the group, so a run held across a change of the state the key carries - or of the scissor, which
        // is binding rather than pipeline state - is drawn under the state of its submission rather than of its
        // first quad, and the tooltip's two passes are the measured case where that difference can be seen: the
        // shadow pass is submitted inside the vanilla disableDepth/enableDepth bracket and the main pass after it.
        // The format and the draw mode are the run's own parameters, compared raw beside the key; the alpha
        // reference and function are the key's residuals, compared raw for the same reason the model path keeps
        // its residuals beside its key: the key has no slot for them, and a change of the function with the test
        // disabled closes the run exactly as the hand-kept witness did.
        return this.pendingKey.equals(key)
                && this.pendingFormatId == formatId && this.pendingStride == stride
                && this.pendingDrawMode == drawMode
                && Float.compare(this.pendingAlphaRef, alphaRef) == 0
                && this.pendingAlphaFunc == alphaFunc
                && this.pendingTexture == texture
                && (!facet$colourWitnessNeeded(alphaRef) || this.pendingColorBits == colourBits)
                && this.pendingScissorKey == scissorKey
                && this.pendingTargetIdentity == view.targetIdentity()
                && java.util.Arrays.equals(this.pendingProjection, view.projection())
                && java.util.Arrays.equals(this.pendingModelView, view.modelView());
    }

    /**
     * Counts which comparison closed the run, in the same order {@link #facet$fontRunMatches} compares them, and
     * stops at the first difference: the run was closed by that one, and the ones after it were never asked. A
     * difference in the format or the draw mode is counted under {@code key}: the run's identity is its key and
     * its parameters together.
     */
    private void facet$noteWitnessMismatch(PipelineStateKey key, int formatId, int stride, int drawMode,
                                             int texture, long colourBits, float alphaRef, int alphaFunc,
                                             long scissorKey, FontRunState view) {
        int slot;
        if (!this.pendingKey.equals(key) || this.pendingFormatId != formatId || this.pendingStride != stride
                || this.pendingDrawMode != drawMode) {
            slot = 0;
        } else if (Float.compare(this.pendingAlphaRef, alphaRef) != 0) {
            slot = 1;
        } else if (this.pendingAlphaFunc != alphaFunc) {
            slot = 2;
        } else if (this.pendingTexture != texture) {
            slot = 3;
        } else if (facet$colourWitnessNeeded(alphaRef) && this.pendingColorBits != colourBits) {
            slot = 4;
        } else if (this.pendingScissorKey != scissorKey) {
            slot = 5;
        } else if (this.pendingTargetIdentity != view.targetIdentity()) {
            slot = 6;
        } else if (!java.util.Arrays.equals(this.pendingProjection, view.projection())) {
            slot = 7;
        } else {
            slot = 8;
        }
        this.witnessMismatches[slot]++;
    }

    /**
     * The witness census, for a leg to read: how many runs each witness closed. Deliberately not part of
     * {@link #facet$fontBatchSummary()}: that string is quoted by past acceptances and compared byte for byte.
     */
    public String facet$fontWitnessSummary() {
        // The rule's name, not just a boolean: "combine" is the shipped narrowing (the colour is a witness only
        // under the combine). The name stays in the line so a leg can tell the shipped rule from the removed arms
        // that compared the colour on every run or never did.
        StringBuilder out = new StringBuilder(160).append("colourWitness=")
                .append("combine").append(" by[");
        boolean first = true;
        for (int i = 0; i < this.witnessMismatches.length; i++) {
            if (this.witnessMismatches[i] == 0) {
                continue;
            }
            if (!first) {
                out.append(' ');
            }
            first = false;
            out.append(WITNESS_NAMES[i]).append('=').append(this.witnessMismatches[i]);
        }
        return out.append(']').toString();
    }

    private long pendingAddress() {
        if (this.pendingMappedRun != null) {
            return this.pendingMappedRun.address();
        }
        return this.pendingVertices == null ? 0L
                : org.lwjgl.system.MemoryUtil.memAddress(this.pendingVertices, 0);
    }

    private void facet$ensurePendingFontCapacity(int bytes) {
        MappedRun mapped = this.pendingMappedRun;
        if (mapped != null && mapped.capacity() >= bytes) {
            return;
        }
        ByteBuffer buffer = this.pendingVertices;
        int capacity = Math.max(1024, Integer.highestOneBit(Math.max(1, bytes - 1)) * 2);
        if (this.runAllocator != null && (mapped != null || this.pendingBytesUsed == 0)) {
            MappedRun replacement = this.runAllocator.allocate(capacity, this.pendingStride);
            if (replacement != null) {
                if (mapped != null) {
                    org.lwjgl.system.MemoryUtil.memCopy(mapped.address(), replacement.address(), this.pendingBytesUsed);
                    mapped.close();
                }
                this.pendingMappedRun = replacement;
                return;
            }
        }
        if (buffer == null || buffer.capacity() < bytes) {
            ByteBuffer grown = org.lwjgl.system.MemoryUtil.memAlloc(capacity);
            if (mapped == null && this.pendingBytesUsed != 0) {
                org.lwjgl.system.MemoryUtil.memCopy(pendingAddress(),
                        org.lwjgl.system.MemoryUtil.memAddress(grown, 0), this.pendingBytesUsed);
            }
            if (buffer != null) {
                org.lwjgl.system.MemoryUtil.memFree(buffer);
            }
            this.pendingVertices = grown;
        }
        if (mapped != null) {
            org.lwjgl.system.MemoryUtil.memCopy(mapped.address(),
                    org.lwjgl.system.MemoryUtil.memAddress(this.pendingVertices, 0), this.pendingBytesUsed);
            this.pendingMappedRun = null;
            mapped.close();
        }
    }

    /**
     * The projection or model-view array a run carries, reused when it is unchanged from the previous run.
     * <p>
     * Every run used to clone both matrices - 128 bytes and a GC candidate per text run, twice that when the shadow pass
     * runs, for a frame with dozens of runs. The arrays are read-only once a run holds them (the sink copies them into the
     * renderer's state and a retained run is retried unchanged), so a run can share the previous run's array when the
     * values are the same, which they are for every run inside one GUI matrix.
     */
    private float[] matrixSnapshot(boolean projection) {
        float[] pending = projection ? this.pendingProjection : this.pendingModelView;
        float[] last = projection ? this.lastRunProjection : this.lastRunModelView;
        if (last != null && java.util.Arrays.equals(last, pending)) {
            return last;
        }
        float[] snapshot = pending.clone();
        if (projection) {
            this.lastRunProjection = snapshot;
        } else {
            this.lastRunModelView = snapshot;
        }
        return snapshot;
    }

    /** The last matrices handed to a run, for {@link #matrixSnapshot}. */
    private float[] lastRunProjection;
    private float[] lastRunModelView;

    /**
     * Closes the open run, offers it - and any run retained for the current target, oldest first - to the sink, and
     * counts how the run went out: an intervening submission, a group/pass/frame boundary, or a state change.
     * <p>
     * The run is marked inactive <em>before</em> the submission so the submission's own entry flush cannot see it
     * again. A run the sink refuses or that throws is copied into the retention queue instead of being dropped: it is
     * offered again at the next flush, and while a retained run waits for its target, later runs for that target queue
     * behind it so the glyphs cannot be drawn out of order.
     */
    public void facet$flushPendingFontBatch(String how) {
        if (this.flushInProgress) {
            // A flush submits the held run through the normal submission path, and that path re-enters this
            // method from its own flush points: the batch-entry flush, the group close, the pre-draw flush,
            // and the state-change boundary the submission's own state writes trip. While the submission can
            // complete, a nested call finds the run already detached or inactive and returns - but when the
            // submission cannot complete (an allocation refusal the sink reports as a retained run), every
            // nested call re-offers the retained run, whose submission re-enters again, and the render thread
            // never leaves the frame: measured on the integrated tree (NH pack, host-visible slab pool
            // exhausted by the title-transition burst), where the client thread spun in this cycle at a
            // bounded depth while presentation froze and the server thread kept running. The outer flush
            // already provides the ordering a nested one would, so a nested call has nothing to add: work
            // that becomes pending during a flush is taken by the next flush point, which every submission
            // entry and boundary provides.
            this.flushReentriesSuppressed++;
            if (this.flushReentriesSuppressed <= 4L) {
                System.out.println("[Facet] FACET_FONT_FLUSH_REENTRY suppressed how=" + how
                        + " count=" + this.flushReentriesSuppressed);
            }
            return;
        }
        this.flushInProgress = true;
        try {
            facet$flushPendingFontBatchBody(how);
        } finally {
            this.flushInProgress = false;
        }
    }

    private void facet$flushPendingFontBatchBody(String how) {
        // Every call is counted, before any early return: the classified counters below only move when a run was
        // actually open, so a stream of calls that find nothing to submit was invisible - which is the shape the
        // profile shows (4.5% of the warm window's self time against ~9.5 started runs a frame).
        int kind = "intervening".equals(how) ? 0 : ("boundary".equals(how) ? 1 : 2);
        if (kind == 0) {
            this.flushCallsIntervening++;
        } else if (kind == 1) {
            this.flushCallsBoundary++;
        } else {
            this.flushCallsStateChange++;
        }
        // The capture's own per-string buffer flushes through the same point as this pending run: whatever is about to
        // happen - an intervening submission, a boundary, a state change - every glyph the capture is holding belongs
        // before it, in the run this method is about to submit. Invoked unconditionally: the capture can hold a
        // segment while the pending run is empty.
        Runnable hook = this.preFlush;
        if (hook != null) {
            try {
                hook.run();
            } catch (Throwable ignored) {
                // A capture-side failure must not take the flush down with it.
            }
        }
        RunSink target = this.sink;
        FontRunState view = this.state;
        if (!this.pendingActive || target == null || view == null) {
            offerRetained(view, target);
            return;
        }
        if (kind == 0) {
            this.flushedIntervening++;
        } else if (kind == 1) {
            this.flushedBoundary++;
        } else {
            this.flushedStateChange++;
        }
        // The open run is built and marked inactive BEFORE anything is offered, as this method's contract has
        // always stated: offering a retained run submits through the sink, and the submission's own entry flush
        // re-enters this method (the leg-5 recursion path). While the run was still marked active at that point,
        // the nested flush saw it - hasPendingWork answered true for it - and offered it a second time at
        // whatever bytes it then held, after which this call offered it again and counted it twice. Built and
        // closed first, the nested flush finds no pending run and only re-offers what is still retained.
        Run run = new Run(this.pendingFormat, this.pendingStride, this.pendingFormatId,
                pendingAddress(), this.pendingVertexCount,
                this.pendingDrawMode, this.pendingTexture, this.pendingKey.alphaTestEnabled(), this.pendingAlphaRef,
                matrixSnapshot(true), matrixSnapshot(false), this.pendingTargetIdentity, how, this.pendingMappedRun);
        this.pendingMappedRun = null;
        this.pendingActive = false;
        this.pendingBytesUsed = 0;
        this.pendingVertexCount = 0;
        // The retained runs are older than the open one, so they are offered first: glyphs that were written before
        // this run must not be drawn after it. A run that is refused in this call is retained and left for the next
        // flush rather than offered again immediately - offering it twice in one flush asks the same question twice.
        try {
            offerRetained(view, target);
            // Keep the mapped reservation alive through the offer and any retention copy.
            // But an older run for the same target may still be waiting: offerRetained stops at the first
            // refusal, so a retained run that was just refused again is still queued, and offering this run
            // past it - if the sink takes it - draws the newer glyphs before the older ones, breaking the
            // order this class promises (audit-vulkan-core I1). Queue behind it instead; a target whose
            // submissions are being refused retains this run too, at the bounded copy cost retention
            // already pays.
            if (retainedFor(run.targetIdentity) || !offer(run, target)) {
                retain(run);
            }
        } finally {
            if (run.mappedRun != null) {
                run.mappedRun.close();
            }
        }
    }

    /** Whether an older run for {@code targetIdentity} is still retained, waiting its turn. */
    private boolean retainedFor(long targetIdentity) {
        for (RetainedRun retained : this.retained) {
            if (retained.targetIdentity == targetIdentity) {
                return true;
            }
        }
        return false;
    }

    /**
     * Offers one run to the sink. {@code false} means it must be retained: the sink refused it, or it threw - and a
     * run whose submission threw is not a run that was drawn.
     */
    private boolean offer(Run run, RunSink target) {
        boolean accepted;
        try {
            accepted = target.submit(run);
        } catch (RuntimeException | LinkageError error) {
            accepted = false;
        }
        if (accepted) {
            this.consecutiveOfferRefusals = 0;
        } else {
            // A refused run is re-offered at every flush point until the frame boundary drops it, and every
            // attempt pays a full submission - which, when the refusal is an allocation failure in an exhausted
            // slab pool, pays the allocator's refusal diagnostics on top. Measured on the integrated tree's B2
            // run with the re-entrancy guard in place: 31,418 refusals in one run, visible as multi-second
            // presentation stalls at the camera teleports. After a short streak of consecutive refusals the
            // re-offers pause briefly; the run itself is still retained and still dropped at the same frame
            // boundary as before, so the ordering and loss contracts are unchanged - only the retry rate is.
            this.consecutiveOfferRefusals++;
            if (this.consecutiveOfferRefusals >= RETAINED_BACKOFF_REFUSALS) {
                this.retainedRetryNotBeforeNanos = System.nanoTime() + RETAINED_BACKOFF_NANOS;
            }
        }
        return accepted;
    }

    /** Copies a refused run out of the pending buffer, bounded, so the next glyph cannot overwrite it. */
    private void retain(Run run) {
        int bytes = run.vertexCount * run.stride;
        if (this.retained.size() >= MAX_RETAINED_RUNS || this.retainedBytes + bytes > MAX_RETAINED_BYTES) {
            this.retainedDroppedRuns++;
            this.retainedDroppedQuads += run.vertexCount / 4;
            if (this.retainedOverflowLogs < 4) {
                this.retainedOverflowLogs++;
                System.out.println("[Facet] FACET_FONT_RETAINED_DROPPED reason=cap-exceeded"
                        + " pendingRuns=" + this.retained.size() + " pendingBytes=" + this.retainedBytes
                        + " runBytes=" + bytes);
            }
            return;
        }
        ByteBuffer copy = org.lwjgl.system.MemoryUtil.memAlloc(bytes);
        org.lwjgl.system.MemoryUtil.memCopy(run.address, org.lwjgl.system.MemoryUtil.memAddress(copy, 0), bytes);
        this.retained.addLast(new RetainedRun(run, copy));
        this.retainedBytes += bytes;
        this.retainedRuns++;
        this.retainedQuads += run.vertexCount / 4;
    }

    /**
     * Drops every run still retained at a frame boundary. A run is retained because its target was not current when it
     * was written; if that target did not come back inside the same frame, offering the run in a later frame draws
     * glyphs at the previous frame's positions over the new picture - the ghosted tooltip shape. The boundary that
     * flushes the open run is the only place this can be decided, so it is called there.
     */
    public void facet$dropRetainedAtFrameBoundary() {
        // The queue the refusal streak was about is gone with the frame; the next frame's runs start unthrottled.
        this.consecutiveOfferRefusals = 0;
        this.retainedRetryNotBeforeNanos = 0L;
        if (this.retained.isEmpty()) {
            return;
        }
        int dropped = 0;
        while (!this.retained.isEmpty()) {
            RetainedRun run = this.retained.removeFirst();
            this.retainedBytes -= run.vertexCount * run.stride;
            org.lwjgl.system.MemoryUtil.memFree(run.vertices);
            this.retainedDroppedRuns++;
            this.retainedDroppedQuads += run.vertexCount / 4;
            this.retainedBoundaryDroppedRuns++;
            this.retainedBoundaryDroppedQuads += run.vertexCount / 4;
            dropped++;
        }
        if (this.retainedBoundaryLogs < 4) {
            this.retainedBoundaryLogs++;
            System.out.println("[Facet] FACET_FONT_RETAINED_DROPPED count=" + dropped + " at=frame-boundary");
        }
    }

    /** Re-offers the retained runs whose target is current, oldest first, stopping at the first that is refused. */
    private void offerRetained(FontRunState view, RunSink target) {
        if (this.retained.isEmpty() || view == null || target == null) {
            return;
        }
        long current = view.targetIdentity();
        while (!this.retained.isEmpty() && this.retained.peekFirst().targetIdentity == current) {
            if (System.nanoTime() < this.retainedRetryNotBeforeNanos) {
                // The backoff from a streak of refusals (see offer): the head run stays queued, in order, and
                // is offered again once the pause lapses or the frame boundary drops it.
                this.retainedOffersThrottled++;
                return;
            }
            // Detached before the offer, for the same reason the open run is marked inactive before its submission:
            // the submission's own entry flush re-enters this method, and a head still on the queue is offered again
            // by that nested call - the leg-5 Demonica run recursed on exactly that until the stack ran out, because
            // a retained run existed at all (under GLSM a startup font run is refused once and retained, where the
            // vanilla path retains nothing). A refused offer goes back at the head, so the oldest-first order and
            // the stop-at-first-refusal rule are unchanged.
            RetainedRun run = this.retained.removeFirst();
            Run offer = new Run(run.format, run.stride, run.formatId,
                    org.lwjgl.system.MemoryUtil.memAddress(run.vertices, 0), run.vertexCount, run.drawMode,
                    run.texture, run.alphaTest, run.alphaRef, run.projection, run.modelView, run.targetIdentity,
                    "retained", null);
            if (!offer(offer, target)) {
                this.retained.addFirst(run);
                return;
            }
            this.retainedReofferedRuns++;
            this.retainedReofferedQuads += run.vertexCount / 4;
            this.retainedBytes -= run.vertexCount * run.stride;
            org.lwjgl.system.MemoryUtil.memFree(run.vertices);
        }
    }

    /** {@return every flush asked for, including those that found no pending run}. */
    public long fontFlushCalls() {
        return this.flushCallsIntervening + this.flushCallsBoundary + this.flushCallsStateChange;
    }

    /** {@return flush calls by reason, for the report}. */
    public String fontFlushCallSummary() {
        return "intervening=" + this.flushCallsIntervening + " boundary=" + this.flushCallsBoundary
                + " stateChange=" + this.flushCallsStateChange;
    }

    /** {@return how many degenerate separator vertices the runs carried}. */
    public long fontStripSeparators() {
        return this.stripSeparators;
    }

    /** {@return how many font runs were started}. */
    public long fontRunsStarted() {
        return this.batchesStarted;
    }

    /** {@return how many quads the runs appended}. */
    public long fontQuadsAppended() {
        return this.quadsAppended;
    }

    /** The font batching's own census, for the report: how much was coalesced and how each run went out. */
    public String facet$fontBatchSummary() {
        return "fontRunsStarted=" + this.batchesStarted
                + " fontQuadsAppended=" + this.quadsAppended
                // The strip separators, counted where the run is built and reported here: the counter existed and was
                // incremented with no reporting site, so a run could not say whether the degenerate-vertex insertion
                // had happened at all - the same "instrument that cannot be read" shape the plan records.
                + " fontStripSeparators=" + this.stripSeparators
                + " flushedIntervening=" + this.flushedIntervening
                + " flushedBoundary=" + this.flushedBoundary
                + " flushedStateChange=" + this.flushedStateChange
                + " appendMillis=" + (this.appendNanos / 1000000L);
    }

    /**
     * The retention queue, for a leg to read: how many runs were refused and kept, how many glyph quads they hold, and
     * how many were dropped by the bound. Deliberately not part of {@link #facet$fontBatchSummary()}: that string is
     * quoted by past acceptances and compared byte for byte, so a new counter may not appear in it.
     */
    public String facet$fontRetentionSummary() {
        return "retainedRuns=" + this.retainedRuns
                + " retainedQuads=" + this.retainedQuads
                + " retainedPendingRuns=" + this.retained.size()
                + " retainedPendingBytes=" + this.retainedBytes
                + " retainedDroppedRuns=" + this.retainedDroppedRuns
                + " retainedDroppedQuads=" + this.retainedDroppedQuads
                + " fontFlushReentriesSuppressed=" + this.flushReentriesSuppressed
                + " retainedOffersThrottled=" + this.retainedOffersThrottled;
    }

    /** {@return runs dropped from the retention queue at a frame boundary}. */
    public long retainedBoundaryDroppedRuns() {
        return this.retainedBoundaryDroppedRuns;
    }

    /** {@return quads dropped from the retention queue at a frame boundary}. */
    public long retainedBoundaryDroppedQuads() {
        return this.retainedBoundaryDroppedQuads;
    }

    /** {@return retained runs successfully re-offered to the sink}. */
    public long retainedReofferedRuns() {
        return this.retainedReofferedRuns;
    }

    /** {@return retained quads successfully re-offered to the sink}. */
    public long retainedReofferedQuads() {
        return this.retainedReofferedQuads;
    }

    /** {@return the retention breakdown exposed on the VERIFY line (DP-11)}. */
    public String facet$fontRetentionVerifySummary() {
        return "fontRetainedRuns=" + this.retainedRuns
                + " fontRetainedQuads=" + this.retainedQuads
                + " fontRetainedDroppedRuns=" + this.retainedDroppedRuns
                + " fontRetainedDroppedQuads=" + this.retainedDroppedQuads
                + " fontRetainedBoundaryDroppedRuns=" + this.retainedBoundaryDroppedRuns
                + " fontRetainedBoundaryDroppedQuads=" + this.retainedBoundaryDroppedQuads
                + " fontRetainedReofferedRuns=" + this.retainedReofferedRuns
                + " fontRetainedReofferedQuads=" + this.retainedReofferedQuads;
    }

    /**
     * The draw-state witness, for a leg to read: how many runs were closed because the blend/depth/cull/colour-mask/
     * scissor state the owner captures at submit time changed since the run's first quad. Deliberately not part of
     * {@link #facet$fontBatchSummary()}: that string is quoted by past acceptances and compared byte for byte, so a
     * new counter may not appear in it.
     */
    public String facet$fontStateSummary() {
        // The pending run's draw state is read back out of its key (stage 8, S8-d shrink): the key is the only
        // place the state is kept now. Before the first run is opened there is no key, and the line reports the
        // same defaults the hand-kept fields were initialised with.
        PipelineStateKey key = this.pendingKey;
        return "fontDrawStateFlushes=" + this.flushedDrawState
                + " depthTest=" + (key == null || key.depthTestEnabled())
                + " depthWrite=" + (key == null || key.depthMask())
                + " blend=" + (key == null || key.blendEnabled())
                + " cull=" + org.soutalab.facet.vulkan.VulkanCullState.describe(key == null ? 0 : key.cullState())
                + "(" + (key == null ? 0 : key.cullState()) + ")"
                + " colorMask=" + Integer.toHexString(key == null ? 0xF : key.colorMask())
                + " scissor=" + Long.toHexString(this.pendingScissorKey);
    }

    /**
     * The atlas aggregation, for a leg to read: how many appended segments were keyed into the facet font atlas
     * with their UVs rewritten (QUEUE 631). Deliberately not part of {@link #facet$fontBatchSummary()}, for the
     * same byte-for-byte reason as the two summaries above; the font census line carries it.
     */
    public String facet$fontAggregationSummary() {
        return "fontAtlasAggregatedSegments=" + this.atlasAggregatedSegments;
    }

    /** {@return how many segments the atlas aggregation rewrote}; read by the owner's census and by tests. */
    public long fontAtlasAggregatedSegments() {
        return this.atlasAggregatedSegments;
    }

    /**
     * Whether a flush would find anything to do: an open run, or runs retained for a target that has not come back.
     * The owner's per-batch entry flush asks this first; with nothing open the call only counted itself, and that entry
     * runs on every uploaded batch (1.35e8 in one measured session).
     */
    public boolean facet$hasPendingWork() {
        return this.pendingActive || !this.retained.isEmpty();
    }

    /** Whether a run is open. Read by the owner's entry flush, which must close it before any other draw is recorded. */
    public boolean facet$fontRunOpen() {
        return this.pendingActive;
    }

    /** {@return the runs still retained for a target that has not come back}, for a leg that needs the number alone. */
    public int facet$retainedRunCount() {
        return this.retained.size();
    }

    /** Releases pending and retained font storage. */
    public void close() {
        if (this.pendingMappedRun != null) {
            this.pendingMappedRun.close();
            this.pendingMappedRun = null;
        }
        this.pendingActive = false;
        this.pendingBytesUsed = 0;
        this.pendingVertexCount = 0;
        for (RetainedRun run : this.retained) {
            org.lwjgl.system.MemoryUtil.memFree(run.vertices);
        }
        this.retained.clear();
        this.retainedBytes = 0;
        if (this.pendingVertices != null) {
            org.lwjgl.system.MemoryUtil.memFree(this.pendingVertices);
            this.pendingVertices = null;
        }
    }
}
