/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.util.ArrayList;
import java.util.List;

/**
 * One frame's Lane 2 capture (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29): the
 * payload store beside the pure accounting of {@link Lane2CaptureLedger}. The frame
 * coordinator opens a session at the world pass' head (the capture start of the
 * ruling's HEAD), the recorder and the model replay register every main-target draw
 * input they accept during the pass, and at the pass' return the session is sealed
 * and handed to the pack windows ({@link PackLane2Windows}), which consume each input
 * exactly once. Settlement - drop on pack success, ordered fixed-path replay on
 * failure - is the coordinator's, driven off this session's counters.
 *
 * <p>Payloads are the draw's own facts at the capture seat: the vertex bytes copied
 * out of the submission (the source memory is the game's and may be rewritten the
 * moment the call returns), the GL layout id and draw mode, the model view and
 * projection the draw was submitted under, the texture resolved at capture (image
 * view + sampler handles of the registry's texture object - the same lifetime the
 * fixed path's own queued groups rely on), the entity id for {@code mc_Entity}, and
 * the draw's constant attribute values for the layouts that carry an element outside
 * the vertex buffer.
 *
 * <p>Exclusive capture (final-form Step 4, {@link #armExclusive(PackCaptureRing)}):
 * a session the coordinator armed at the frame's head takes its inputs through
 * {@link #captureExclusive} instead - the vertex bytes land in the off-heap
 * {@link PackCaptureRing} and no payload is built at capture time. The payload
 * list keeps one null slot per ring entry so ids address both stores the same
 * way, and {@link #payload(long)} materializes a ring entry's payload on first
 * access and memoizes it. The mode is fixed for the session's whole frame (the
 * PC-2 contract: the fallback decision is made at the frame head, never
 * mid-frame), so the two stores never interleave within one session.
 */
public final class Lane2CaptureSession {

    /** One captured draw input's payload, addressed by its ledger id (id - 1 = index). */
    public record Payload(
            byte[] vertices,
            int formatId,
            int drawMode,
            float[] modelView,
            float[] projection,
            long textureView,
            long textureSampler,
            int entityId,
            int blockEntityId,
            PackVertexRepack.DrawConstants constants,
            boolean player,
            int renderedItemId) {

        /**
         * The convenience form for payloads captured outside any bracket (model
         * replay and test payloads): the player stamp reads false and the rendered
         * item reads -1, "no item being rendered", exactly as empty brackets do.
         */
        public Payload(byte[] vertices, int formatId, int drawMode, float[] modelView,
                       float[] projection, long textureView, long textureSampler,
                       int entityId, PackVertexRepack.DrawConstants constants) {
            this(vertices, formatId, drawMode, modelView, projection, textureView,
                    textureSampler, entityId, -1, constants, false, -1);
        }

        /** How many source vertices the payload carries (bytes / the layout's stride). */
        public int vertexCount() {
            var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(formatId);
            if (layout == null || layout.strideBytes() <= 0) {
                return 0;
            }
            return vertices.length / layout.strideBytes();
        }
    }

    private static final java.lang.foreign.ValueLayout.OfFloat TEX_COORD =
            java.lang.foreign.ValueLayout.JAVA_FLOAT_UNALIGNED.withOrder(java.nio.ByteOrder.LITTLE_ENDIAN);

    private long frameId;
    private final Lane2CaptureLedger ledger = new Lane2CaptureLedger(256);
    private final List<Payload> payloads = new ArrayList<>(256);
    private PackCaptureRing captureRing;
    private boolean exclusiveCapture;
    private long shadowGatheredBlockEntities;
    private long shadowBlockEntityCastersDrawn;
    private long shadowSweepFrustumHits;
    private long shadowSweepMainDriven;
    private long shadowSweepDriven;
    private long shadowSweepFailures;
    private long shadowEntitySweepFrustumHits;
    private long shadowEntitySweepMainDriven;
    private long shadowEntitySweepDriven;
    private long shadowEntitySweepFailures;
    private boolean shadowSupplySweepActive;

    public Lane2CaptureSession(long frameId) {
        this.frameId = frameId;
    }

    public long frameId() {
        return frameId;
    }

    /**
     * Re-stamps this session to its frame's post-snapshot identity (diagnosis
     * T0-1): the session opens at the world pass' head under the pre-advance
     * frame id, the camera boundary advances the counter inside the same
     * frame, and the settlement at the pass' return names the frame by the
     * post-advance id the seat was re-stamped to. Only the frame owner calls
     * this, at the advance itself; the payloads and the ledger are untouched.
     */
    public void restampFrameId(long frameId) {
        this.frameId = frameId;
    }

    /**
     * Resets this session for reuse on a new frame, clearing its ledger, payload list, and
     * per-frame shadow sweep counters while retaining backing array capacities.
     */
    public void reset(long frameId) {
        awaitRecording();
        this.frameId = frameId;
        this.ledger.reset();
        this.payloads.clear();
        // The exclusive mode is a per-frame decision the coordinator re-makes at
        // every capture open (PC-2): a reset session starts unarmed, and the
        // coordinator arms it again only when this frame is an exclusive frame.
        // The ring itself is the coordinator's; it is reset by the arm, not here,
        // so a session reset without a re-arm can never write into it.
        this.exclusiveCapture = false;
        this.captureRing = null;
        this.shadowGatheredBlockEntities = 0L;
        this.shadowBlockEntityCastersDrawn = 0L;
        this.shadowSweepFrustumHits = 0L;
        this.shadowSweepMainDriven = 0L;
        this.shadowSweepDriven = 0L;
        this.shadowSweepFailures = 0L;
        this.shadowEntitySweepFrustumHits = 0L;
        this.shadowEntitySweepMainDriven = 0L;
        this.shadowEntitySweepDriven = 0L;
        this.shadowEntitySweepFailures = 0L;
        this.shadowSupplySweepActive = false;
    }

    public Lane2CaptureLedger ledger() {
        return ledger;
    }

    /**
     * Opens the shadow supply sweep (R-176 ruling, NEON-R176-RULING-2026-12-01):
     * while it is open, captures register as shadow-only inputs - the sweep drives
     * renderers the game's own pass never issued draws for, and the pack's shadow
     * window is those inputs' only consumer. The sweep's driver (the forge122
     * world-pass seat) brackets its drive with this and
     * {@link #endShadowSupplySweep()}; outside the bracket every capture is a
     * main-pass input exactly as before.
     */
    public void beginShadowSupplySweep() {
        this.shadowSupplySweepActive = true;
    }

    /** Closes the shadow supply sweep; see {@link #beginShadowSupplySweep()}. */
    public void endShadowSupplySweep() {
        this.shadowSupplySweepActive = false;
    }

    /** Whether the shadow supply sweep is open on this session right now. */
    public boolean shadowSupplySweepActive() {
        return shadowSupplySweepActive;
    }

    /**
     * Registers one captured input and its payload. Inside the shadow supply
     * sweep the input is registered shadow-only (the sweep flag is passed
     * through to the ledger unchanged); outside it, as a main-pass input.
     *
     * @return the input's sequential id, or -1 when the session is no longer open
     *         (the ledger counts the late capture; the payload is not stored)
     */
    public long capture(Lane2CaptureLedger.InputKind kind, boolean translucent,
                        boolean samplesTexture, int boundTextureName,
                        boolean texture2dEnabled,
                        Lane2CaptureLedger.SkySubStage skySubStage, Payload payload) {
        return capture(kind, translucent, samplesTexture, boundTextureName, texture2dEnabled,
                skySubStage, payload, org.soutalab.facet.core.shader.GameBlendState.UNKNOWN);
    }

    /** The full form: {@code gameBlend} is the draw's blend state, packed by {@code GameBlendState}. */
    public long capture(Lane2CaptureLedger.InputKind kind, boolean translucent,
                        boolean samplesTexture, int boundTextureName,
                        boolean texture2dEnabled,
                        Lane2CaptureLedger.SkySubStage skySubStage, Payload payload,
                        int gameBlend) {
        long id = ledger.capture(kind, translucent, samplesTexture,
                payload.formatId(), payload.vertexCount(), payload.drawMode(),
                boundTextureName, texture2dEnabled, skySubStage, shadowSupplySweepActive,
                gameBlend);
        if (id < 0L) {
            return -1L;
        }
        // Ids are sequential from 1 and payloads append in capture order, so the
        // payload of id n sits at index n - 1.
        payloads.add(payload);
        return id;
    }

    /**
     * Arms this session for exclusive capture on the given ring (final-form
     * Step 4): the coordinator calls this at the capture's open, before any
     * input is registered, when the frame head decided this frame captures
     * exclusive (the PC-2 frame-head decision). The ring is reset here, so its
     * entries align with this session's ids from the first input on. Arming a
     * session that already holds inputs is a programming error the caller
     * cannot make - the open is the only arm seat.
     */
    public void armExclusive(PackCaptureRing ring) {
        this.captureRing = ring;
        ring.reset();
        this.exclusiveCapture = true;
    }

    /** Whether this session captures exclusive (its inputs live in the ring). */
    public boolean exclusiveCapture() {
        return this.exclusiveCapture;
    }

    /**
     * Registers one captured input into the ring, the exclusive form of
     * {@link #capture}: the ledger registration is the legacy one's, argument
     * for argument (the shadow supply sweep flag passes through unchanged, so a
     * sweep input registers shadow-only exactly as before - PC-3), and the
     * payload facts go to the ring instead of a heap payload: {@code byteLength}
     * bytes are copied out of {@code vertexAddress} natively, the matrices are
     * copied into the ring's SoA arrays, and the payload slot for the id stays
     * null until {@link #payload(long)} materializes it. No {@code byte[]} is
     * allocated here.
     *
     * @return the input's sequential id, or -1 when the session is no longer
     *         open (the ledger counts the late capture; nothing is stored), or
     *         when the session is not armed exclusive (nothing is registered:
     *         the seats branch on {@link #exclusiveCapture()} first, so an
     *         unarmed call is a seat bug, not a capture)
     */
    public long captureExclusive(Lane2CaptureLedger.InputKind kind, boolean translucent,
                                 boolean samplesTexture, int boundTextureName,
                                 boolean texture2dEnabled,
                                 Lane2CaptureLedger.SkySubStage skySubStage,
                                 long vertexAddress, int byteLength, int formatId, int drawMode,
                                 float[] modelView, float[] projection,
                                 long textureView, long textureSampler, int entityId,
                                 int blockEntityId,
                                 PackVertexRepack.DrawConstants constants,
                                 boolean player, int renderedItemId) {
        return captureExclusive(kind, translucent, samplesTexture, boundTextureName,
                texture2dEnabled, skySubStage, vertexAddress, byteLength, formatId, drawMode,
                modelView, projection, textureView, textureSampler, entityId, blockEntityId,
                constants, player, renderedItemId,
                org.soutalab.facet.core.shader.GameBlendState.UNKNOWN);
    }

    /** The full form: {@code gameBlend} is the draw's blend state, packed by {@code GameBlendState}. */
    public long captureExclusive(Lane2CaptureLedger.InputKind kind, boolean translucent,
                                 boolean samplesTexture, int boundTextureName,
                                 boolean texture2dEnabled,
                                 Lane2CaptureLedger.SkySubStage skySubStage,
                                 long vertexAddress, int byteLength, int formatId, int drawMode,
                                 float[] modelView, float[] projection,
                                 long textureView, long textureSampler, int entityId,
                                 int blockEntityId,
                                 PackVertexRepack.DrawConstants constants,
                                 boolean player, int renderedItemId, int gameBlend) {
        if (!this.exclusiveCapture || this.captureRing == null) {
            return -1L;
        }
        var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(formatId);
        int stride = layout != null ? layout.strideBytes() : 0;
        int vertexCount = stride > 0 ? byteLength / stride : 0;
        long id = ledger.capture(kind, translucent, samplesTexture,
                formatId, vertexCount, drawMode,
                boundTextureName, texture2dEnabled, skySubStage, shadowSupplySweepActive,
                gameBlend);
        if (id < 0L) {
            return -1L;
        }
        // Ring entries append in capture order beside the payload slots, so the
        // entry of id n sits at index n - 1 in both stores.
        this.captureRing.appendEntry(vertexAddress, byteLength, formatId, drawMode,
                modelView, projection, textureView, textureSampler, entityId,
                blockEntityId, constants, player, renderedItemId);
        payloads.add(null);
        return id;
    }

    /**
     * Applies the game's texture matrix to the texture coordinates of an input {@link #captureExclusive} just took.
     * The pack programs' own {@code gl_TextureMatrix[0]} is the identity for every draw, so a draw that moves its
     * texture (the enchantment glint, a charged creeper) must arrive with the movement already in its coordinates.
     *
     * @param affine {@code [a,b,c,d,tx,ty]}: {@code u'=a*u+c*v+tx, v'=b*u+d*v+ty}
     */
    public void transformTexCoords(long id, float[] affine) {
        int index = (int) (id - 1L);
        if (this.captureRing != null && index >= 0 && index < this.captureRing.entryCount()) {
            transformTexCoords(this.captureRing.entrySegment(index), this.captureRing.entryFormatId(index), affine);
        }
    }

    /** {@link #transformTexCoords(long, float[])} on captured bytes; a layout without texture coordinates is left alone. */
    public static void transformTexCoords(java.lang.foreign.MemorySegment vertices, int formatId, float[] affine) {
        var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(formatId);
        var texCoord = layout == null ? null
                : layout.field(org.soutalab.facet.core.shader.GlVertexLayout.Field.TEXCOORD);
        if (texCoord == null) {
            return;
        }
        int stride = layout.strideBytes();
        for (long at = texCoord.offsetBytes(), end = vertices.byteSize() - vertices.byteSize() % stride;
                at < end; at += stride) {
            float u = vertices.get(TEX_COORD, at);
            float v = vertices.get(TEX_COORD, at + 4L);
            vertices.set(TEX_COORD, at, affine[0] * u + affine[2] * v + affine[4]);
            vertices.set(TEX_COORD, at + 4L, affine[1] * u + affine[3] * v + affine[5]);
        }
    }

    /**
     * The payload of one captured input, or null for an id this session never issued.
     * A ring entry's payload is materialized on first access - its bytes copied
     * out of the ring, its matrices out of the SoA arrays - and memoized in the
     * payload slot, so every later read returns the same instance a legacy
     * capture would have stored.
     */
    public Payload payload(long id) {
        int index = (int) (id - 1L);
        if (index < 0 || index >= payloads.size()) {
            return null;
        }
        Payload payload = payloads.get(index);
        if (payload == null && this.captureRing != null
                && index < this.captureRing.entryCount()) {
            payload = new Payload(
                    this.captureRing.copyEntryBytes(index),
                    this.captureRing.entryFormatId(index),
                    this.captureRing.entryDrawMode(index),
                    this.captureRing.copyEntryModelView(index),
                    this.captureRing.copyEntryProjection(index),
                    this.captureRing.entryTextureView(index),
                    this.captureRing.entryTextureSampler(index),
                    this.captureRing.entryEntityId(index),
                    this.captureRing.entryBlockEntityId(index),
                    this.captureRing.entryConstants(index),
                    this.captureRing.entryPlayer(index),
                    this.captureRing.entryRenderedItemId(index));
            payloads.set(index, payload);
        }
        return payload;
    }

    // -- zero-copy read view (audit Step 4 finding 4) -------------------------
    //
    // The fact-level readers below answer from whichever store holds the
    // input - the ring's SoA arrays and native byte span for an exclusive
    // session, the heap payload otherwise - without materializing a ring
    // entry's byte[] / float[16] copies. Consumers that only need facts
    // (eligibility, classification, fingerprints, uniform patching) read
    // through this view; since H5 (q-facet-v040-0892) the CPU repack and its
    // cache also take the direct segment form (inputVertexSegment), so no
    // production consumer materializes a payload - payload(long) remains as
    // the settlement/test form. Absent
    // ids answer the neutral value of each type; callers that must tell
    // absence from a real zero check inputPresent(long) first, exactly as
    // they checked payload(long) for null before.

    /** The payload slot of an id, or null when the id is out of range or unmaterialized. */
    private Payload slot(int index) {
        return index >= 0 && index < this.payloads.size() ? this.payloads.get(index) : null;
    }

    /**
     * Whether one captured input's facts live in the capture ring rather than
     * in a heap payload. The exclusive mode is fixed at the frame head (PC-2),
     * so within one session an input is ring-backed from capture to settlement
     * even after {@link #payload(long)} memoizes a heap copy of it.
     */
    public boolean inputRingBacked(long id) {
        int index = (int) (id - 1L);
        return this.exclusiveCapture && this.captureRing != null
                && index >= 0 && index < this.payloads.size()
                && index < this.captureRing.entryCount();
    }

    /** Whether the session holds facts for this id at all (either store). */
    public boolean inputPresent(long id) {
        return slot((int) (id - 1L)) != null || inputRingBacked(id);
    }

    /**
     * The native address of one input's vertex bytes, or 0 when the input is
     * heap-backed or absent. A ring entry with zero byte length also answers
     * 0; pair with {@link #inputByteLength(long)} to tell the two apart.
     */
    public long inputVertexAddress(long id) {
        return inputRingBacked(id)
                ? this.captureRing.entryAddress((int) (id - 1L)) : 0L;
    }

    /**
     * One input's vertex bytes as a native segment read in place, or null when
     * the input is not ring-backed (a heap-backed input's bytes live in its
     * payload's array - see {@link #inputVertexBytes(long)}). The segment
     * aliases the capture ring and is valid for the consuming window's
     * lifetime, exactly like the ring entry it views.
     */
    public java.lang.foreign.MemorySegment inputVertexSegment(long id) {
        return inputRingBacked(id)
                ? this.captureRing.entrySegment((int) (id - 1L)) : null;
    }

    /**
     * One input's heap vertex array without materializing anything: the
     * payload's own array for a heap-backed input (or for a ring entry whose
     * payload was already materialized), null when the input is absent or is a
     * ring entry never materialized - the caller then takes the segment form
     * through {@link #inputVertexSegment(long)} instead.
     */
    public byte[] inputVertexBytes(long id) {
        Payload payload = slot((int) (id - 1L));
        return payload != null ? payload.vertices() : null;
    }

    /** The byte length of one input's vertex span (0 when absent). */
    public int inputByteLength(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryByteLength(index);
        }
        Payload payload = slot(index);
        return payload != null && payload.vertices() != null ? payload.vertices().length : 0;
    }

    /** One input's vertex count (byte length / the layout's stride), 0 when absent. */
    public int inputVertexCount(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(
                    this.captureRing.entryFormatId(index));
            int stride = layout != null ? layout.strideBytes() : 0;
            return stride > 0 ? this.captureRing.entryByteLength(index) / stride : 0;
        }
        Payload payload = slot(index);
        return payload != null && payload.vertices() != null ? payload.vertexCount() : 0;
    }

    public int inputFormatId(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryFormatId(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.formatId() : 0;
    }

    public int inputDrawMode(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryDrawMode(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.drawMode() : 0;
    }

    public int inputEntityId(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryEntityId(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.entityId() : 0;
    }

    /**
     * The draw's block-entity id ({@code block.properties}), resolved through
     * the TESR bracket's own channel - a TESR no longer lands in the entity
     * stack, so the two ids never conflate in one slot. -1 outside a TESR
     * bracket and 0 for a missing input, matching {@link #inputEntityId}.
     */
    public int inputBlockEntityId(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryBlockEntityId(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.blockEntityId() : -1;
    }

    public int inputRenderedItemId(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryRenderedItemId(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.renderedItemId() : -1;
    }

    public long inputTextureView(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryTextureView(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.textureView() : 0L;
    }

    public long inputTextureSampler(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryTextureSampler(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.textureSampler() : 0L;
    }

    public boolean inputPlayer(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryPlayer(index);
        }
        Payload payload = slot(index);
        return payload != null && payload.player();
    }

    /** One input's draw constants (the reference both stores carry as-is), or null. */
    public PackVertexRepack.DrawConstants inputConstants(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.entryConstants(index);
        }
        Payload payload = slot(index);
        return payload != null ? payload.constants() : null;
    }

    /**
     * Whether one input carries a model view with at least the translation
     * column (indices 12-14): ring entries always do (the append copies a
     * full matrix), a heap payload does when its array is present and long
     * enough - the same guard the distance cull applied to the payload form.
     */
    public boolean inputModelViewPresent(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return true;
        }
        Payload payload = slot(index);
        return payload != null && payload.modelView() != null
                && payload.modelView().length > 14;
    }

    /** One element of one input's model view, read in place (0 when absent). */
    public float inputModelViewElement(long id, int element) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return this.captureRing.modelViewElement(index, element);
        }
        Payload payload = slot(index);
        return payload != null && payload.modelView() != null
                && element < payload.modelView().length
                ? payload.modelView()[element] : 0.0f;
    }

    /**
     * Copies one input's model view into the caller's 16-element array: the
     * ring's SoA row for a ring-backed input, the payload's own array
     * otherwise. Nothing is allocated either way; an absent input leaves the
     * destination untouched.
     */
    public void inputModelViewInto(long id, float[] dest) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            this.captureRing.modelViewInto(index, dest);
            return;
        }
        Payload payload = slot(index);
        if (payload != null && payload.modelView() != null) {
            System.arraycopy(payload.modelView(), 0, dest, 0,
                    Math.min(16, payload.modelView().length));
        }
    }

    /** The projection twin of {@link #inputModelViewPresent(long)}. */
    public boolean inputProjectionPresent(long id) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            return true;
        }
        Payload payload = slot(index);
        return payload != null && payload.projection() != null
                && payload.projection().length > 14;
    }

    /** The projection twin of {@link #inputModelViewInto(long, float[])}. */
    public void inputProjectionInto(long id, float[] dest) {
        int index = (int) (id - 1L);
        if (inputRingBacked(id)) {
            this.captureRing.projectionInto(index, dest);
            return;
        }
        Payload payload = slot(index);
        if (payload != null && payload.projection() != null) {
            System.arraycopy(payload.projection(), 0, dest, 0,
                    Math.min(16, payload.projection().length));
        }
    }

    /**
     * Caller-owned, reusable snapshot of one input's draw facts (e266b):
     * {@link #resolveInputFacts(long, InputFacts)} resolves the store
     * (index, ring-backed vs heap payload) exactly once and fills every
     * fact a window draw reads, replacing the ~16 per-draw
     * {@code inputXxx(id)} re-resolutions in PackLane2Windows.tryDraw.
     * No allocation per draw: the caller keeps one instance and refills
     * it per input. Field semantics are term-for-term those of the
     * individual accessors (absent ids answer the same neutral values).
     */
    public static final class InputFacts {
        int index;
        boolean ringBacked;
        Payload payload;
        boolean present;
        int formatId;
        int drawMode;
        int entityId;
        int blockEntityId;
        int renderedItemId;
        int vertexCount;
        PackVertexRepack.DrawConstants constants;
        java.lang.foreign.MemorySegment segment;
        byte[] bytes;
        long textureView;
        long textureSampler;
        boolean modelViewPresent;
        boolean projectionPresent;
    }

    /** Fills {@code facts} with one input's draw facts, resolving the store once. */
    public void resolveInputFacts(long id, InputFacts facts) {
        int index = (int) (id - 1L);
        facts.index = index;
        facts.ringBacked = inputRingBacked(id);
        facts.payload = slot(index);
        facts.present = facts.payload != null || facts.ringBacked;
        facts.bytes = facts.payload != null ? facts.payload.vertices() : null;
        if (facts.ringBacked) {
            facts.formatId = this.captureRing.entryFormatId(index);
            facts.drawMode = this.captureRing.entryDrawMode(index);
            facts.entityId = this.captureRing.entryEntityId(index);
            facts.blockEntityId = this.captureRing.entryBlockEntityId(index);
            facts.renderedItemId = this.captureRing.entryRenderedItemId(index);
            facts.constants = this.captureRing.entryConstants(index);
            facts.segment = this.captureRing.entrySegment(index);
            facts.textureView = this.captureRing.entryTextureView(index);
            facts.textureSampler = this.captureRing.entryTextureSampler(index);
            var layout = org.soutalab.facet.core.shader.GlVertexLayout.layout(facts.formatId);
            int stride = layout != null ? layout.strideBytes() : 0;
            facts.vertexCount = stride > 0
                    ? this.captureRing.entryByteLength(index) / stride : 0;
            facts.modelViewPresent = true;
            facts.projectionPresent = true;
        } else if (facts.payload != null) {
            Payload payload = facts.payload;
            facts.formatId = payload.formatId();
            facts.drawMode = payload.drawMode();
            facts.entityId = payload.entityId();
            facts.blockEntityId = payload.blockEntityId();
            facts.renderedItemId = payload.renderedItemId();
            facts.constants = payload.constants();
            facts.segment = null;
            facts.textureView = payload.textureView();
            facts.textureSampler = payload.textureSampler();
            facts.vertexCount = payload.vertices() != null ? payload.vertexCount() : 0;
            facts.modelViewPresent = payload.modelView() != null
                    && payload.modelView().length > 14;
            facts.projectionPresent = payload.projection() != null
                    && payload.projection().length > 14;
        } else {
            facts.formatId = 0;
            facts.drawMode = 0;
            facts.entityId = 0;
            facts.blockEntityId = -1;
            facts.renderedItemId = -1;
            facts.constants = null;
            facts.segment = null;
            facts.textureView = 0L;
            facts.textureSampler = 0L;
            facts.vertexCount = 0;
            facts.modelViewPresent = false;
            facts.projectionPresent = false;
        }
    }

    /** {@link #inputModelViewInto(long, float[])} served from resolved facts. */
    public void inputModelViewInto(InputFacts facts, float[] dest) {
        if (facts.ringBacked) {
            this.captureRing.modelViewInto(facts.index, dest);
            return;
        }
        if (facts.payload != null && facts.payload.modelView() != null) {
            System.arraycopy(facts.payload.modelView(), 0, dest, 0,
                    Math.min(16, facts.payload.modelView().length));
        }
    }

    /** {@link #inputProjectionInto(long, float[])} served from resolved facts. */
    public void inputProjectionInto(InputFacts facts, float[] dest) {
        if (facts.ringBacked) {
            this.captureRing.projectionInto(facts.index, dest);
            return;
        }
        if (facts.payload != null && facts.payload.projection() != null) {
            System.arraycopy(facts.payload.projection(), 0, dest, 0,
                    Math.min(16, facts.payload.projection().length));
        }
    }

    /** The executor-gathered shadow block entities of the shadow window (census only). */
    public void noteShadowGatheredBlockEntities(int count) {
        this.shadowGatheredBlockEntities += count;
    }

    public long shadowGatheredBlockEntities() {
        return shadowGatheredBlockEntities;
    }

    /**
     * One captured block entity input (BLOCK_ENTITY / TESR) drawn into the
     * shadow window. Kept beside {@link #shadowGatheredBlockEntities()} as the
     * drawn half of the pair (diagnosis T1-1 (1f)): the gather alone only ever
     * proved the entities were counted.
     */
    public void noteShadowBlockEntityCasterDrawn() {
        this.shadowBlockEntityCastersDrawn++;
    }

    public long shadowBlockEntityCastersDrawn() {
        return shadowBlockEntityCastersDrawn;
    }

    /**
     * One block entity the shadow supply sweep (R-176 Slice 2) found inside the
     * shadow frustum: it passed the pass predicate and the renderer check and
     * its render box intersects the shadow camera's frustum. The hits split
     * into {@link #shadowSweepMainDriven()} (the main pass already drove them;
     * the sweep must not drive them again) and {@link #shadowSweepDriven()}
     * (the sweep drove them itself); a hit whose drive threw lands in
     * {@link #shadowSweepFailures()} instead of the driven count, so
     * hits == mainDriven + driven + drive-failures holds per sweep (the
     * failure count additionally carries render boxes that threw when read,
     * which never become hits).
     */
    public void noteShadowSweepFrustumHit() {
        this.shadowSweepFrustumHits++;
    }

    public long shadowSweepFrustumHits() {
        return shadowSweepFrustumHits;
    }

    /** One sweep hit the main pass had already driven this pass (see {@link #noteShadowSweepFrustumHit()}). */
    public void noteShadowSweepMainDriven() {
        this.shadowSweepMainDriven++;
    }

    public long shadowSweepMainDriven() {
        return shadowSweepMainDriven;
    }

    /** One sweep hit the sweep drove itself (see {@link #noteShadowSweepFrustumHit()}). */
    public void noteShadowSweepDriven() {
        this.shadowSweepDriven++;
    }

    public long shadowSweepDriven() {
        return shadowSweepDriven;
    }

    /**
     * One sweep drive that threw (or whose render box threw when read): the
     * failure is isolated to that one block entity, the sweep continues.
     */
    public void noteShadowSweepFailure() {
        this.shadowSweepFailures++;
    }

    public long shadowSweepFailures() {
        return shadowSweepFailures;
    }

    /**
     * One entity the shadow entity supply sweep (R-176 Slice 3, ruling (f))
     * found renderable against the shadow camera: the main drive's
     * renderability verdict re-based on the shadow viewpoint (the render
     * manager's shouldRender against the shadow frustum, with the main
     * drive's own riding bypass and world-bounds sanity). The hits split
     * into {@link #shadowEntitySweepMainDriven()} (the main pass already
     * drove them; the sweep must not drive them again) and
     * {@link #shadowEntitySweepDriven()} (the sweep drove them itself); a
     * hit whose drive threw lands in {@link #shadowEntitySweepFailures()}
     * instead of the driven count, so hits == mainDriven + driven +
     * drive-failures holds per sweep (the failure count additionally
     * carries verdicts that threw when evaluated, which never become hits).
     */
    public void noteShadowEntitySweepFrustumHit() {
        this.shadowEntitySweepFrustumHits++;
    }

    public long shadowEntitySweepFrustumHits() {
        return shadowEntitySweepFrustumHits;
    }

    /** One entity sweep hit the main pass had already driven this pass (see {@link #noteShadowEntitySweepFrustumHit()}). */
    public void noteShadowEntitySweepMainDriven() {
        this.shadowEntitySweepMainDriven++;
    }

    public long shadowEntitySweepMainDriven() {
        return shadowEntitySweepMainDriven;
    }

    /** One entity sweep hit the sweep drove itself (see {@link #noteShadowEntitySweepFrustumHit()}). */
    public void noteShadowEntitySweepDriven() {
        this.shadowEntitySweepDriven++;
    }

    public long shadowEntitySweepDriven() {
        return shadowEntitySweepDriven;
    }

    /**
     * One entity sweep drive that threw (or whose renderability verdict
     * threw when evaluated): the failure is isolated to that one entity,
     * the sweep continues.
     */
    public void noteShadowEntitySweepFailure() {
        this.shadowEntitySweepFailures++;
    }

    public long shadowEntitySweepFailures() {
        return shadowEntitySweepFailures;
    }

    /** Seals the capture: no more inputs; the windows may consume. */
    public void seal() {
        ledger.seal();
    }

    public boolean sealed() {
        return ledger.state() != Lane2CaptureLedger.State.OPEN;
    }

    // Async submission can settle the producer before the worker consumes this
    // ledger. Keep it sealed until both sides are done, including failed tickets.
    private boolean recording;
    private boolean closePending;

    synchronized void beginRecording() {
        if (recording) {
            throw new IllegalStateException("Capture already recording for frame " + frameId);
        }
        recording = true;
    }

    synchronized void endRecording() {
        recording = false;
        if (closePending) {
            ledger.close();
            closePending = false;
        }
        notifyAll();
    }

    /** Only reuse or release the slot after its last reader has finished. */
    public synchronized void awaitRecording() {
        while (recording) {
            try {
                wait();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for capture " + frameId, e);
            }
        }
    }

    public synchronized void close() {
        if (recording) {
            closePending = true;
        } else {
            ledger.close();
        }
    }
}
