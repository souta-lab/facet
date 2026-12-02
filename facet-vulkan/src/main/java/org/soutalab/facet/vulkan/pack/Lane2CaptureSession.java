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
                    textureSampler, entityId, constants, false, -1);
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

    private long frameId;
    private final Lane2CaptureLedger ledger = new Lane2CaptureLedger(256);
    private final List<Payload> payloads = new ArrayList<>();
    /**
     * The registered-input vertex dump (DIAG-HAND-TRANSFORM-2026-12-02
     * section 4, step 1), or null while its debug gate is off: the
     * session's disarmed state is the absence of the dump, so the capture
     * below pays one null check per input and nothing else.
     */
    private final HandVertexDump vertexDump = HandVertexDump.create();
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
        long id = ledger.capture(kind, translucent, samplesTexture,
                payload.formatId(), payload.vertexCount(), payload.drawMode(),
                boundTextureName, texture2dEnabled, skySubStage, shadowSupplySweepActive);
        if (id < 0L) {
            return -1L;
        }
        // Ids are sequential from 1 and payloads append in capture order, so the
        // payload of id n sits at index n - 1.
        payloads.add(payload);
        if (vertexDump != null && !shadowSupplySweepActive) {
            // The dump observes the main pass' registered inputs at the
            // funnel (both capture seats pass through here, and the
            // payload is immutable from this point on). The sweep's
            // shadow-only captures are not its subject.
            vertexDump.observe(frameId, id, kind, boundTextureName, payload);
        }
        return id;
    }

    /** The payload of one captured input, or null for an id this session never issued. */
    public Payload payload(long id) {
        int index = (int) (id - 1L);
        return index >= 0 && index < payloads.size() ? payloads.get(index) : null;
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

    /** Closes the session at settlement. */
    public void close() {
        ledger.close();
    }
}
