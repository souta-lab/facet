package org.soutalab.facet.vulkan;

import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;
import static org.lwjgl.vulkan.VK10.*;

/**
 * Native replay of compiled model display lists: the per-group mesh path and the instanced runs. Moved out of
 * {@link Lane2ImmediateRecorder} unchanged; the state it reads stays there.
 */
final class ModelReplay {
    private static final float[] PACK_ZERO_UV = {0.0f, 0.0f};
    private static final float[] PACK_FULL_BRIGHT_LIGHTMAP = {240.0f, 240.0f};
    private static final org.soutalab.facet.core.shader.PackVertexRepack.DrawConstants PACK_DEFAULT_CONSTANTS =
            new org.soutalab.facet.core.shader.PackVertexRepack.DrawConstants(
                    null, PACK_ZERO_UV, PACK_FULL_BRIGHT_LIGHTMAP, null);

    private final Lane2ImmediateRecorder b;

    // -- interface 2 receptacle (S3-a item 5) --------------------------------------
    // While a pack stage is active, replayed model draws belong to the stage's
    // gbuffers/shadow programs; the engine only holds the target and resolves through
    // it at draw time. With no target set nothing consults the field, so the native
    // replay path pays exactly nothing for the receptacle.

    private org.soutalab.facet.core.shader.NonTerrainPackTarget packTarget;

    ModelReplay(Lane2ImmediateRecorder backend) {
        this.b = backend;
    }

    /** Sets the active pack target, or {@code null} when no pack stage is active. */
    void facet$setPackTarget(org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        this.packTarget = target;
    }

    org.soutalab.facet.core.shader.NonTerrainPackTarget facet$packTarget() {
        return this.packTarget;
    }

    /**
     * The pipeline a pack program resolves to for replayed draws: the target's handle,
     * {@code NO_PIPELINE} for a program the stage omits, or
     * {@link org.soutalab.facet.vulkan.batch.ImmediateBatcher#PACK_NATIVE} with no pack.
     */
    long facet$packPipeline(String programName) {
        org.soutalab.facet.core.shader.NonTerrainPackTarget target = this.packTarget;
        return target == null
                ? org.soutalab.facet.vulkan.batch.ImmediateBatcher.PACK_NATIVE
                : target.pipelineHandle(programName);
    }

    /**
     * Draws one captured display list natively, at the moment GL would have replayed it.
     * <p>
     * The recipe is the immediate path's own: the format-6 {@code POSITION_TEX} pipeline, the atlas and light map
     * descriptor, the combined matrix in the push constants, and a render pass opened for the duration because no pass
     * is open at {@code callList} time (measured: passOpen 0, passClosed 2003). The display list's vertices were captured
     * while {@code ModelRenderer} compiled it, and a display list is replayed under the current matrix rather than the
     * one it was compiled with - also measured - so the matrix used here is the one in effect now.
     * <p>
     * Lab switch: off, because this is a new draw path and the default must not change until a matched pair says the
     * image is the same. It was on for a while on the strength of terrain-only comparisons, which cannot see it: the
     * terrain-only scenes remove every entity before the capture. The entity scene then showed the difference - with the
     * draw on, the native path and the GL path differ on 18.49 % of the frame, and with only display list 2 taken
     * natively the difference is still 2.10 %, so the model geometry is not right yet. Keep it off until that is 0.
     */
    boolean facet$drawModelList(int listId, int boundTextureId) {
        // The Lane 2 capture (Sol ruling): a display list replayed inside the capture
        // zone draws immediately, in its own pass, which is exactly the bypass the
        // capture exists to close - so during a capture the native draw never runs.
        // The fallback this branch used to rely on does not exist for display lists:
        // the GL replay it fell back to travels the GLSM recorded-list path, which
        // never passes the immediate capture seat, so a refused list registered
        // nothing and the pack windows ran empty for every model draw - the
        // first-person arm most visibly (DIAG-HAND-MISSING-2026-12-02: HAND inputs
        // 0 in 161 capture snapshots, lane2ModelDrawRefusals=29917 in one leg).
        // The branch therefore registers the list's captured mesh into the open
        // capture itself, under the kind of the section surrounding the draw (the
        // capture seat's own classification in facet$captureModelInput), and
        // reports the draw as served: the caller cancels the GL replay, so the
        // geometry reaches the frame only through the pack windows and cannot be
        // drawn twice. A list whose mesh cannot be resolved keeps the counted
        // refusal and the GL fallback, unchanged.
        if (listId > 0 && b.frame.captureActive() && b.targetRegistry.currentIsMain()) {
            if (facet$registerCapturedModelList(listId, boundTextureId)) {
                b.lane2ModelCaptureRegistrations++;
                return true;
            }
            b.lane2ModelDrawRefusals++;
            return false;
        }
        // A display list name is at least 1 (GL reserves 0 for "no list"), so a non-positive id here means the caller
        // asked for a model draw when no list was current. That is not a missing mesh and must not be counted as one:
        // it was logged as FACET_MODEL_MISSING list=-1 with texture=107 on gv-model1, which reads as "this list failed
        // to capture" when the truth is "there was nothing to replay". Geometry drawn outside any list is immediate
        // geometry and belongs to the immediate path, which is where the caller should send it.
        if (listId <= 0) {
            b.modelNoListCalls++;
            return false;
        }
        if (VulkanDiagnostics.withinLimit(b.modelEntryLogs, 8)) {
            b.modelEntryLogs++;
            System.out.println("[Facet] FACET_MODEL_ENTRY list=" + listId + " texture=" + boundTextureId
                    + " modelDraw=" + Lane2ImmediateRecorder.modelDrawEnabled() + " targetKnown=" + b.targetRegistry.targetKnown()
                    + " frame=" + b.frame.frameId);
        }
        if (VulkanDiagnostics.enabled()) {
            // Phase B sizing: how many model draws share one (list, texture) in a frame, i.e. what an indirect multi-draw
            // would collapse. The collector reports on the frame change, so nothing new is printed from here.
            FacetModelBatchGroups.note(b.frame.frameId, listId, boundTextureId);
        }
        // Which render target each model replay lands on. The entity-outline pass binds its own framebuffer, sets
        // renderOutlines and re-runs the same display lists through RenderLivingBase.renderModel
        // (`RenderGlobal.java:683-694`), so the mobs' geometry arrives here with a target that is not the main one, and
        // the group is stamped with it. A replay that is refused leaves the outline target empty and the glow invisible,
        // and no counter distinguishes "refused here" from "never called": this line does.
        long callTarget = b.targetRegistry.currentIdentity();
        boolean offTargetCall = callTarget != b.targetRegistry.mainIdentity();
        if (offTargetCall) {
            b.modelOffTargetCalls++;
            // The limit is asked first, as on the layer path below: with the add first, the dedupe set kept
            // growing after the lines were spent - one entry per (list, target) per world, never cleared (audit F2).
            if (b.modelOffTargetLogs < b.MODEL_OFFTARGET_LOG_LIMIT
                    && b.owner.modelOffTargetLogged.add(listId + "@" + callTarget)) {
                b.modelOffTargetLogs++;
                VulkanDynamicMesh looked = b.owner.modelGeometry.meshFor(listId);
                System.out.println("[Facet] FACET_MODEL_OFFTARGET list=" + listId + " texture=" + boundTextureId
                        + " target=" + callTarget + " main=" + b.targetRegistry.mainIdentity()
                        + " modelDraw=" + Lane2ImmediateRecorder.modelDrawEnabled() + " frameTargetKnown=" + b.targetRegistry.targetKnown()
                        + " meshes=" + (b.owner.modelGeometry.modelMeshes() == null ? -1 : b.owner.modelGeometry.modelMeshes().size())
                        + " inTable=" + (looked != null) + " verts=" + (looked == null ? -1 : looked.vertexCount()));
            }
            if ((b.modelOffTargetCalls == 1 || b.modelOffTargetCalls % 32 == 0) && VulkanDiagnostics.enabled()) {
                System.out.println("[Facet] FACET_MODEL_OFFTARGET_BATCHES calls=" + b.modelOffTargetCalls
                        + " drawn=" + b.modelOffTargetDraws
                        + " missingMeshes=" + b.owner.modelGeometry.modelMissingMeshes()
                        + " refusals=" + b.modelDrawRefusals
                        + " lastRefusal=[" + b.modelLastRefusal + "]");
            }
        }
        if (!Lane2ImmediateRecorder.modelDrawEnabled() || !b.targetRegistry.targetKnown()) {
            return false;
        }
        if (b.MODEL_ONLY_LIST != 0 && listId != b.MODEL_ONLY_LIST) {
            return false;
        }
        VulkanDynamicMesh mesh = b.owner.modelGeometry.meshFor(listId);
        if ((mesh == null || mesh.isEmpty()) && b.context != null
                && VulkanModelQuadCapture.quadsForList(listId) > 0
                && (b.modelMeshBuiltCaptureVersion != VulkanModelQuadCapture.captureVersion()
                    || b.owner.modelGeometry.requestMissingCapturedListRebuild(
                            listId, VulkanModelQuadCapture.quadsForList(listId),
                            VulkanModelQuadCapture.captureVersion()))) {
            // The table is built at the frame's first terrain pass, and a model's own replay can come before the
            // next one: a list compiled in this frame is drawn for the first time in this frame, so the measured
            // shape was `FACET_MODEL_MISSING` for every list's first replay while every later replay drew (leg
            // gv-cohort-dl11ent: 8 missing against 38538 draws). The geometry is already captured, so the build is
            // asked for it here - the same call the pass makes, which reuses every mesh whose generation has not
            // moved - and the lookup is retried once. A list nobody captured keeps the old path.
            // Normally once per capture version. If a captured list is absent from
            // the GPU table after a world switch, perform one bounded reconciliation
            // for that list and version rather than silently losing its first draws.
            b.facet$buildModelMeshes();
            mesh = b.owner.modelGeometry.meshFor(listId);
        }
        if (mesh == null || mesh.isEmpty()) {
            if (org.soutalab.facet.core.state.RecordedListProbes.current().hasRecordedList(listId)) {
                // No model quads were captured for this list, but the capture layer recorded its commands - a
                // Tessellator draw compiled into the list, which is how a mod's skybox or sky dome is built. The GL
                // replay that follows this false return draws the recorded geometry, so this is not a missing mesh
                // and must not be counted as one: measured on ATM3 (leg r125-atm3-amd), Astral Sorcery's skybox
                // lists were reported as FACET_MODEL_MISSING eight times while the recorded replay drew them.
                // The recorded-list store itself stays behind the RecordedListProbe boundary (E5 seat C, Neon E4
                // ruling 2026-11-28): this class reads neither the capture package nor the converter.
                b.modelRecordedReplayCalls++;
                if (b.modelRecordedReplayLogs < 4) {
                    b.modelRecordedReplayLogs++;
                    System.out.println("[Facet] FACET_MODEL_RECORDED_REPLAY list=" + listId
                            + " texture=" + boundTextureId
                            + " (no captured model quads; the recorded display list draws it)"
                            + " caller=" + facet$gameCaller());
                }
                return false;
            }
            // Named rather than silent: a display list this renderer never captured is a piece of the scene that the GL
            // body would draw and that nothing draws without a context. Counting it is what turns "the model is missing"
            // into "list N, texture M, no mesh", which is the only form in which it can be fixed.
            b.owner.modelGeometry.noteMissingMesh();
            if (b.owner.modelGeometry.shouldLogMissingMesh(listId)) {
                System.out.println("[Facet] FACET_MODEL_MISSING list=" + listId + " texture=" + boundTextureId
                        + " capturedQuads=" + VulkanModelQuadCapture.quadsForList(listId)
                        + " captureVersion=" + VulkanModelQuadCapture.captureVersion()
                        + " cachedVersion=" + b.modelMeshBuiltCaptureVersion
                        + " meshBuildFailure=" + b.owner.modelGeometry.modelMeshFailure()
                        + " (no GPU mesh available; GL-less cannot replay this list)"
                        + " caller=" + facet$gameCaller());
            }
            return false;
        }
        // Declared outside the try because the finally below measures it: a local declared inside a try block is not
        // in scope in its finally.
        long modelEnqueueStart = b.BATCH_TIMINGS ? System.nanoTime() : 0L;
        try {
            // The texture the model is actually bound to, asked of GL at the moment of the replay: a player model samples
            // its own skin, not the block atlas the immediate path last used.
            int texture = boundTextureId != 0 ? boundTextureId : b.whiteTextureId();
            if (boundTextureId != 0 && b.textureRegistry != null) {
                VulkanGlTexture modelTexture = b.textureRegistry.get(boundTextureId);
                if (modelTexture == null || !modelTexture.hasFullContent()) {
                    // The same one-attempt supply the immediate path makes before its refusal: a display list's texture
                    // (a skin, a mod's machine atlas) is often bound around the replay without any upload the hooks saw,
                    // and refusing here made the model invisible rather than merely untextured. One attempt per content
                    // change, so a texture the stub holds no pixels for is not retried every frame.
                    b.facet$supplyMirrorForModel(boundTextureId);
                    modelTexture = b.textureRegistry.get(boundTextureId);
                }
                if (modelTexture == null) {
                    b.modelDrawRefusals++;
                    b.modelLastRefusal = "texture " + boundTextureId + " is not mirrored";
                    return false;
                }
            }
            // The live matrices, resolved once for both the guard and the unchanged path. A display list is replayed
            // under the matrix in effect at that moment, and the projection gets the same clip-depth remap the immediate
            // path uses. The mirror, not glGetFloatv: asking GL here was measured to give the orthographic projection the
            // HUD last installed - "proj=0.0,0.0,-1.0,-0.05" for the model group against the terrain's perspective
            // "0,0,-1.001,-1" - which is exactly what the one-quad image showed: model quads laid out in screen space.
            float[] projectionNow = b.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
            // Scratch, as is the remapped projection: a queued group clones what it keeps (enqueue below).
            float[] modelViewNow = b.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
            b.modelViewRelativizer.makeRelative(modelViewNow, listId);
            // The remap is cached by the projection contents: it is installed per pass, and this path asked for the same
            // sixteen floats once per replay. The suspicion that the live projection had already been remapped was tested
            // with a switch that copied it through unchanged: the difference grew from 4.56 % to 6.01 % of the crop, so the
            // remap is right and the switch was removed rather than kept.
            float[] projectionRemapped = b.lighting.facet$replayProjection(projectionNow);
            // A model is drawn through the lit ITEM pipeline, whose descriptor set needs the light map; with no mirror the
            // descriptor is 0 and the enqueue refuses. The terrain pass recovers the mirror before it gives up
            // (ensureLightmapMirror), and the model path has to do the same: the first-person arm is drawn before the
            // frame's first terrain pass and was the one refusal per plain leg - measured reason, leg gv-cohort-dl15:
            // "could not queue list 109 (prepareImmediate null (format=4 texture=108 (mirror has full content: descriptor
            // creation failed) pipeline=present))". The recovery is idempotent and does nothing once the mirror holds whole
            // content, so this costs one content check per model draw in the steady state. The check is the content, not
            // the field: an image a failed supply left behind is not a mirror the sampler can use.
            b.ensureUsableLightmap();
            // Resolved before the guard so a replay counts once either way: the light-map coordinate it samples and the
            // combine colour its record carries.
            float[] lightCoord = b.owner.facet$lightmapForGroup();
            float[] combineColor = b.lighting.facet$envCombineColor();
            // The whole replay, when it is the one this path resolved last time: measured need, leg r16b-model-growth-4k -
            // 2,509,753 replays in 112 frames and 781 ms in this path (311 ns a replay) while modelInstances reported 98
            // runs, i.e. about one per frame. A run only grows on a matching stateKey/target/projection/fog/viewport/pass,
            // so every replay of a run re-captured a state that could not have changed and re-resolved a texture, an
            // affine, a light map and a lit payload that were already in hand. A hit writes the same record bytes the
            // path below would and only pays for its own matrix; anything that differs takes the path below unchanged.
            //
            // Timed with the batch-timing switch: this bracket sits inside the enqueue's own, so a leg reports both the
            // guard's cost and the whole path's, and the difference is the preamble this path cannot remove (texture
            // lookup, matrix relativisation, projection remap) - the split r18g's 402 ns a replay could not name.
            long fastPathStart = b.BATCH_TIMINGS ? System.nanoTime() : 0L;
            boolean served = facet$tryModelReplayFastPath(listId, texture, mesh, projectionRemapped, modelViewNow,
                    lightCoord, combineColor);
            if (b.BATCH_TIMINGS) {
                b.modelReplayFastPath.noteAttempt(System.nanoTime() - fastPathStart, served);
            }
            if (served) {
                return true;
            }
            int[] state = b.facet$captureState();
            if (state == null) {
                // The live blend state cannot be expressed by the immediate pipeline; refuse this draw instead of
                // replaying it with a substituted factor.
                return facet$refuseUnsupportedBlendState(listId);
            }
            long key = b.facet$stateKey(VulkanImmediateFormats.ITEM, state);
            // The guard may have proved the versions and skipped the state, the colour and the affine: the tuple this
            // replay is about to record must still carry *this* replay's bytes. The version it stores was read before
            // the capture, and a value the versions do not cover (the light-map coordinate, the payload, the combine
            // colour) can change without moving any of them - so recording the previous replay's signature behind this
            // replay's version would let a later replay be served bytes that replay never resolved.
            ModelReplayFastPath fastPath = b.modelReplayFastPath;
            if (ModelReplayFastPath.sameVersions(fastPath.probe(), fastPath.cached())) {
                ModelReplayFastPath.Probe resolved = fastPath.probe();
                b.facet$stateSignature(resolved.signature);
                resolved.colourValid = b.hasColorMirrorValue();
                if (resolved.colourValid) {
                    resolved.colour[0] = b.immediateState.colorRed();
                    resolved.colour[1] = b.immediateState.colorGreen();
                    resolved.colour[2] = b.immediateState.colorBlue();
                    resolved.colour[3] = b.immediateState.colorAlpha();
                }
                resolved.affineValid = b.groupChange.facet$readTextureAffine(resolved.affine);
            }
            // The layer passes: a display list replayed under a texture other than the one it was compiled with. The
            // spider's red eyes are one (LayerSpiderEyes rebinds the eyes texture and draws the same lists again with
            // additive blending and full-brightness light-map coordinates), and it is the one model family whose
            // measured ratio did not come to 1.0 after the lighting fix (0.99 r but 0.64-0.66 g/b). The body and the
            // layer draw the same geometry, so the difference between them can only be the state printed here: the
            // blend factors, the alpha test, the lighting flag and the resulting pipeline key.
            // The limit is asked first: once the lines are spent, this was still a synchronized map lookup, a string
            // and a set insertion on every layer replay.
            if (b.modelLayerLogs < b.MODEL_LAYER_LOG_LIMIT && boundTextureId != 0
                    && boundTextureId != org.soutalab.facet.vulkan.VulkanModelQuadCapture.textureForList(listId)
                    && b.modelLayerLogged.add(listId + "|" + boundTextureId)) {
                b.modelLayerLogs++;
                System.out.println("[Facet] FACET_MODEL_LAYER list=" + listId
                        + " compileTexture=" + org.soutalab.facet.vulkan.VulkanModelQuadCapture.textureForList(listId)
                        + " replayTexture=" + boundTextureId
                        + " blend=" + state[0] + "(" + state[1] + "," + state[2] + ")"
                        + " depthTest=" + state[3] + " depthWrite=" + state[4] + " cull=" + state[5]
                        + " alphaRef=" + b.round3(Float.intBitsToFloat(state[6]))
                        + " depthFunc=" + state[7] + " lighting=" + state[8] + " key=" + key);
            }
            if (!b.modelStateLogged) {
                // What the model path is told about the state it draws under, once: the one-quad image showed the quads
                // over the terrain and the sky alike, and depth is the first thing that can do that.
                b.modelStateLogged = true;
                System.out.println("[Facet] FACET_MODEL_STATE list=" + listId + " depthTest=" + state[3]
                        + " depthWrite=" + state[4] + " cull=" + state[5] + " blend=" + state[0]
                        + " glDepthTest=" + org.lwjgl.opengl.GL11.glIsEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST)
                        + " glDepthMask=" + org.lwjgl.opengl.GL11.glGetBoolean(org.lwjgl.opengl.GL11.GL_DEPTH_WRITEMASK)
                        + " key=" + key);
            }
            // Gated and bounded: this line is per model list per frame, and on the operator's own session it was the
            // flood that pushed the game's log past 100,000 lines.
            if (VulkanDiagnostics.withinLimit(b.modelMatrixLines, b.MODEL_MATRIX_LINES)) {
                b.modelMatrixLines++;
                FacetLogLimiter.emit("[Facet] FACET_MODEL_MATRIX list=" + listId
                        + " liveMVt=(" + b.round3(modelViewNow[12]) + "," + b.round3(modelViewNow[13]) + ","
                        + b.round3(modelViewNow[14]) + ")"
                        + " capturedMVt=(" + org.soutalab.facet.vulkan.VulkanModelQuadCapture.firstStoredMatrixTranslation()
                        + ")"
                        + " liveProj=(" + b.round3(projectionNow[0]) + "," + b.round3(projectionNow[5]) + ","
                        + b.round3(projectionNow[10]) + ")");
            }

            if (!facet$enqueueModelMesh(mesh, texture, state, key, projectionRemapped, projectionNow, modelViewNow,
                    mesh.indexCount() / 6, combineColor, lightCoord)) {
                b.modelDrawRefusals++;
                b.modelLastRefusal = "could not queue list " + listId + " (" + b.modelQueueRefusal + ")";
                return false;
            }
            // Queued, not drawn: the draw happens in the window's pass, and the group counters (submitted/completed) are
            // what show that the queued batch was actually drawn. The caller cancels the GL replay on this basis.
            facet$noteModelReplayServed(texture, key, projectionRemapped, modelViewNow);
            b.modelDraws++;
            if (offTargetCall) {
                b.modelOffTargetDraws++;
            }
            return true;
        } catch (RuntimeException | LinkageError error) {
            b.modelDrawRefusals++;
            b.modelLastRefusal = String.valueOf(error);
            return false;
        } finally {
            // Timed only with the switch on: the question is whether a model replay's own CPU work is worth
            // attacking, or whether its drawn packet is all the frame pays for.
            if (b.BATCH_TIMINGS) b.modelStats.noteEnqueue(System.nanoTime() - modelEnqueueStart);
        }
    }

    /**
     * Counts and names one model replay refused because its live blend state cannot be expressed.
     * <p>
     * Package-private so the refusal's counter and message can be exercised without a device; the capture that
     * returned {@code null} has already left {@link Lane2ImmediateRecorder#facet$stateRefusalReason()} naming the
     * unsupported input.
     *
     * @return always false, so the caller can return the refusal directly
     */
    boolean facet$refuseUnsupportedBlendState(int listId) {
        b.modelDrawRefusals++;
        b.modelLastRefusal = "unsupported GL blend state for list " + listId + " ("
                + b.facet$stateRefusalReason() + ")";
        return false;
    }

    /**
     * Queues an existing mesh for the immediate window instead of drawing it in a pass of its own.
     * <p>
     * The model draw used to open a command buffer, record a pass and submit it inline at {@code callList}. That made it a
     * separate submission inside the frame: it did not participate in the ordering the immediate path maintains through its
     * window, and two identical runs did not produce the same picture in the model's band (measured: the default floor in
     * that band was 32 pixels, the experiment's own floor 1283). Queueing the mesh as a group of the window means the
     * flush that precedes the next GL draw records it in the same pass as everything else, in the same order.
     * <p>
     * The mesh is borrowed: the captured model meshes live for the whole run and are drawn every frame, so the retire
     * drain must not free them.
     */

    /**
     * Registers one refused display list's captured mesh into the open capture,
     * resolving what the native path below resolves for the same list: the mesh
     * (with the same bounded rebuild for a list captured after the table was
     * built), the replay texture with the same one-attempt mirror supply, and
     * the live matrices in the form the enqueue hands the capture seat - the
     * model view relativised to the list, the projection with the clip-depth
     * remap. Nothing is queued natively: the pack windows are the registration's
     * only consumer, which is the whole point of the capture branch above.
     *
     * @return whether the capture seat took the registration; false leaves the
     *         caller on the counted refusal and the GL fallback
     */
    private boolean facet$registerCapturedModelList(int listId, int boundTextureId) {
        VulkanDynamicMesh mesh = b.owner.modelGeometry.meshFor(listId);
        if ((mesh == null || mesh.isEmpty()) && b.context != null
                && VulkanModelQuadCapture.quadsForList(listId) > 0
                && (b.modelMeshBuiltCaptureVersion != VulkanModelQuadCapture.captureVersion()
                    || b.owner.modelGeometry.requestMissingCapturedListRebuild(
                            listId, VulkanModelQuadCapture.quadsForList(listId),
                            VulkanModelQuadCapture.captureVersion()))) {
            // The same first-replay reconciliation the native path performs: a
            // list compiled in this frame is drawn in this frame, before the
            // next terrain pass rebuilds the table.
            b.facet$buildModelMeshes();
            mesh = b.owner.modelGeometry.meshFor(listId);
        }
        if (mesh == null || mesh.isEmpty()) {
            return false;
        }
        int texture = boundTextureId != 0 ? boundTextureId : b.whiteTextureId();
        if (boundTextureId != 0) {
            if (b.textureRegistry == null) {
                b.textureRegistry = b.owner.facet$registry();
            }
            if (b.textureRegistry != null) {
                VulkanGlTexture modelTexture = b.textureRegistry.get(boundTextureId);
                if (modelTexture == null || !modelTexture.hasFullContent()) {
                    // The same one-attempt supply the native path makes before its
                    // own refusal: a display list's texture (a skin, a mod's
                    // machine atlas) is often bound around the replay without any
                    // upload the hooks saw.
                    b.facet$supplyMirrorForModel(boundTextureId);
                }
            }
        }
        float[] projectionNow = b.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        float[] modelViewNow = b.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
        b.modelViewRelativizer.makeRelative(modelViewNow, listId);
        // R-358 (F1): pack shaders receive raw OpenGL clip-space matrices because
        // ModGlslTranslator appends the single GL [-1,1] -> Vulkan [0,1] depth remap
        // in the vertex epilogue. Passing projectionRemapped here remapped clip depth
        // twice and corrupted iris_ProjectionMatrixInverse for hand and player models.
        return facet$captureModelInput(mesh, texture, projectionNow, modelViewNow,
                b.lighting.facet$envCombineColor(), b.owner.facet$lightmapForGroup());
    }

    /**
     * Registers one model mesh into the open Lane 2 capture (the ModelReplay entry
     * the ruling names as a capture seat). The mesh bytes are copied out of the
     * mesh's own vertex buffer - 28 bytes a vertex, drawn as quads, registered as
     * MODEL_LIST because the mesh's colour bytes are filler, not the draw's colour -
     * under the matrices the enqueue was handed.
     *
     * @return whether the mesh was registered (the session took the input)
     */
    private boolean facet$captureModelInput(VulkanDynamicMesh mesh, int texture,
            float[] projection, float[] modelView, float[] combineColor, float[] lightCoord) {
        if (mesh == null || !b.frame.captureActive() || !b.worldPassActive
                || !b.targetRegistry.currentIsMain()) {
            return false;
        }
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession session = b.frame.captureSession();
        if (session == null) {
            return false;
        }
        int vertexCount = mesh.vertexCount();
        long address = mesh.vertexAddress();
        long textureView = 0L;
        long textureSampler = 0L;
        if (texture != 0) {
            if (b.textureRegistry == null) {
                b.textureRegistry = b.owner.facet$registry();
            }
            VulkanGlTexture image = b.textureRegistry != null
                    ? b.textureRegistry.existingForSampling(texture) : null;
            if (image != null) {
                textureView = image.view();
                textureSampler = image.sampler();
            }
        }
        // The colour constant is the current glColor, the same feed the native
        // group path makes at this seat (facet$enqueueModelMesh's group colour):
        // the repack writes it as every vertex's colour, because the layout below
        // (MODEL_LIST) declares none of its own, and the window seat patches it
        // into the record's colour modulator for the programs that read that. The
        // combine constant is NOT the colour: it is the entity overlay (the hurt
        // flash / team colour), which the window seat patches into the record's
        // entityColor field. This seat used to hand the combine over as the
        // colour, so under a pack a hurt entity's modulator went (1,0,0,0.3) -
        // a multiply that zeroes the green/blue channels and scales the alpha,
        // not the mix toward red the fixed pipeline (and Iris's entityColor)
        // performs - and a program that never reads the modulator showed no
        // flash at all.
        float[] color = b.hasColorMirrorValue()
                ? new float[]{b.immediateState.colorRed(), b.immediateState.colorGreen(),
                        b.immediateState.colorBlue(), b.immediateState.colorAlpha()}
                : null;
        float[] overlay = combineColor != null && combineColor.length >= 4
                ? combineColor
                : null;
        float[] lightmap = lightCoord != null && lightCoord.length >= 2
                ? new float[]{lightCoord[0], lightCoord[1]}
                : PACK_FULL_BRIGHT_LIGHTMAP;
        var constants = (color == null && overlay == null && lightmap == PACK_FULL_BRIGHT_LIGHTMAP)
                ? PACK_DEFAULT_CONSTANTS
                : new org.soutalab.facet.core.shader.PackVertexRepack.DrawConstants(
                        color, PACK_ZERO_UV, lightmap, overlay);
        // The batch seat's rule (diagnosis T1-1 (1e)) applies at this seat too:
        // a model submitted inside the block-entity section is a block entity
        // draw whatever phase surrounds it. Most vanilla TESRs (chests, signs,
        // beds, banners, shulker boxes) reach the capture through this seat's
        // display lists, and an unconditional MODEL classification sent them
        // to gbuffers_entities instead of gbuffers_block (BH10-5). The hand
        // section is read ahead of it: a model list drawn while the hand
        // bracket is open is the first-person arm (or a model an item stack
        // renderer drives for what the hand holds), and the batch seat sends
        // the same draws to HAND. The two sections never compete for one list:
        // a TESR drive inside the hand render does not open the block-entity
        // bracket, which is why the held item's own batches are HAND inputs.
        org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind kind =
                org.soutalab.facet.vulkan.FramePassTimings.entityGlowingSectionActive()
                        ? org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ENTITY_GLOWING
                        : org.soutalab.facet.vulkan.FramePassTimings.armorGlintSectionActive()
                        ? org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ARMOR_GLINT
                        : org.soutalab.facet.vulkan.FramePassTimings.spiderEyesSectionActive()
                        ? org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.SPIDER_EYES
                        : (org.soutalab.facet.vulkan.FramePassTimings.itemSectionActive()
                        && !org.soutalab.facet.vulkan.FramePassTimings.handSectionActive())
                        ? org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.ITEM
                        : org.soutalab.facet.vulkan.FramePassTimings.handSectionActive()
                        ? org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.HAND
                        : org.soutalab.facet.vulkan.FramePassTimings.blockEntitiesSectionActive()
                        ? org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.TESR
                        : org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.MODEL;
        if (CAPTURE_MODEL_LIGHT_DEBUG_FRAME > 0
                && kind == org.soutalab.facet.core.shader.Lane2CaptureLedger.InputKind.HAND
                && b.frame.frameId >= CAPTURE_MODEL_LIGHT_DEBUG_FRAME && captureModelLightLines++ < 80) {
            // The pack-path HAND readout (issue #6485): the light coordinate this seat was handed, the
            // lightmap pair it actually registered (the full-bright fallback when the hand-over was null),
            // and the lightmap unit's enabled state at this moment - the two values that decide whether a
            // lit neighbour can brighten the arm inside the bracket or only outside it.
            // The blend flag is the exact value handed to the capture registration below as the
            // input's translucent argument, which Lane2CaptureLedger.Input.programName() maps to
            // gbuffers_hand_water (blend on) vs gbuffers_hand (blend off) for HAND inputs. Printing
            // it per input - with the per-frame ordinal and the vertex count, which separate the
            // arm body from the armwear overlay - pins which of the frame's HAND inputs carries
            // blend into the translucent hand program (issue #6485 follow-up).
            boolean captureBlend = b.immediateState.blendEnabled();
            if (b.frame.frameId != captureModelLightFrameId) {
                captureModelLightFrameId = b.frame.frameId;
                captureModelLightOrdinal = 0;
            }
            System.out.println("[Facet] FACET_CAPTURE_MODEL_LIGHT frame=" + b.frame.frameId
                    + " kind=" + kind
                    + " inputIndex=" + captureModelLightOrdinal++
                    + " blend=" + captureBlend
                    + " program=" + (captureBlend ? "gbuffers_hand_water" : "gbuffers_hand")
                    + " vertices=" + vertexCount
                    + " lightCoord=" + (lightCoord == null ? "null" : java.util.Arrays.toString(lightCoord))
                    + " lightmap=" + java.util.Arrays.toString(lightmap)
                    + " unitEnabled=" + b.lightmapUnitEnabled
                    + " entity=" + b.facet$currentEntityId()
                    + " item=" + b.facet$currentRenderedItemId()
                    + " texture=" + texture);
        }
        if (session.exclusiveCapture()) {
            // The exclusive registration (final-form Step 4), on the batch seat's
            // terms: the mesh bytes go straight from the mesh's own buffer into
            // the session's ring - no heap copy at this seat - and the matrices
            // are handed over uncloned (the ring copies them into its SoA
            // arrays). The byte-length cap is the legacy copy's own.
            int byteLength = 0;
            if (address != 0L && vertexCount > 0
                    && (long) vertexCount * 28L <= 64L * 1024L * 1024L) {
                byteLength = vertexCount * 28;
            }
            long id = session.captureExclusive(
                    kind,
                    b.immediateState.blendEnabled(), texture != 0, texture, texture != 0,
                    org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE,
                    byteLength > 0 ? address : 0L, byteLength,
                    org.soutalab.facet.core.shader.GlVertexLayout.MODEL_LIST, 7,
                    modelView, projection,
                    textureView, textureSampler, b.facet$currentEntityId(),
                    b.facet$currentBlockEntityId(), constants,
                    b.facet$currentEntityIsPlayer(), b.facet$currentRenderedItemId(),
                    b.immediateState.packedBlendState());
            if (id >= 0L && b.groupChange.facet$readTextureAffine(b.textureAffineScratch)) {
                session.transformTexCoords(id, b.textureAffineScratch);
            }
            return id >= 0L;
        }
        byte[] bytes = new byte[0];
        if (address != 0L && vertexCount > 0
                && (long) vertexCount * 28L <= 64L * 1024L * 1024L) {
            bytes = new byte[vertexCount * 28];
            org.lwjgl.system.MemoryUtil.memByteBuffer(address, bytes.length).get(bytes);
            if (b.groupChange.facet$readTextureAffine(b.textureAffineScratch)) {
                org.soutalab.facet.vulkan.pack.Lane2CaptureSession.transformTexCoords(
                        java.lang.foreign.MemorySegment.ofArray(bytes), VulkanImmediateFormats.ITEM,
                        b.textureAffineScratch);
            }
        }
        return session.capture(
                kind,
                b.immediateState.blendEnabled(), texture != 0, texture, texture != 0,
                org.soutalab.facet.core.shader.Lane2CaptureLedger.SkySubStage.NONE,
                new org.soutalab.facet.vulkan.pack.Lane2CaptureSession.Payload(
                        bytes, org.soutalab.facet.core.shader.GlVertexLayout.MODEL_LIST, 7,
                        modelView.clone(), projection.clone(),
                        // The funnel's open entity-id bracket (hunt L-E D-5), the
                        // same seat the immediate capture reads: a model draw is
                        // an entity's draw, and the pre-fix 0 named a real id.
                        // The player flag rides the same bracket pair.
                        textureView, textureSampler, b.facet$currentEntityId(),
                        b.facet$currentBlockEntityId(), constants,
                        b.facet$currentEntityIsPlayer(), b.facet$currentRenderedItemId()),
                b.immediateState.packedBlendState()) >= 0L;
    }
    /**
     * Perf seat 42 under #1822: the hand-UV census arming switch, latched once
     * at class init. {@link #facet$noteHandUv} runs on every hand-section model
     * mesh enqueue, so re-resolving the launch-time
     * {@code facet.vulkan.textureDiagnostics} probes token there paid a
     * synchronized {@code System.getProperty} lookup, the cached-token-map
     * comparison and the switch parse per call - flag off and the 64-line
     * budget spent included. Same latch shape as the sibling item-bind census
     * ({@code VulkanImmediateItemRecordsPipeline.ITEM_BIND_DIAGNOSTICS}), which
     * already latches this exact probe.
     */
    private static final boolean TEXTURE_DIAGNOSTICS_ARMED =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.textureDiagnostics");

    private static int handUvLogs;

    /**
     * q-0448: per-draw UV rectangle of a hand-section model mesh, read straight off the mesh's mapped
     * vertices (ITEM layout: UV at the layout's uv offset), so the real-image readback tiles can be
     * matched against the exact texel range the hand draw samples. Bounded; probe-gated.
     */
    private static void facet$noteHandUv(VulkanDynamicMesh mesh, int texture) {
        if (mesh == null || mesh.isEmpty() || !TEXTURE_DIAGNOSTICS_ARMED) {
            return;
        }
        if (handUvLogs >= 64) {
            return;
        }
        VulkanDynamicMesh.Layout layout = mesh.layout();
        if (layout == null || layout.uv < 0 || layout.stride <= 0) {
            return;
        }
        long base = mesh.vertexAddress();
        if (base == 0L) {
            return;
        }
        float uMin = Float.MAX_VALUE, uMax = -Float.MAX_VALUE, vMin = Float.MAX_VALUE, vMax = -Float.MAX_VALUE;
        int n = mesh.vertexCount();
        for (int i = 0; i < n; i++) {
            long at = base + (long) i * layout.stride + layout.uv;
            float u = org.lwjgl.system.MemoryUtil.memGetFloat(at);
            float v = org.lwjgl.system.MemoryUtil.memGetFloat(at + 4L);
            uMin = Math.min(uMin, u); uMax = Math.max(uMax, u);
            vMin = Math.min(vMin, v); vMax = Math.max(vMax, v);
        }
        handUvLogs++;
        System.out.println("[Facet] FACET_HAND_UV texture=" + texture + " verts=" + n
                + " u=[" + uMin + "," + uMax + "] v=[" + vMin + "," + vMax + "]");
    }

    boolean facet$enqueueModelMesh(VulkanDynamicMesh mesh, int texture, int[] state, long key,
            float[] projection, float[] rawProjection, float[] modelView, int quads, float[] combineColor, float[] lightCoord) {
        if (org.soutalab.facet.vulkan.FramePassTimings.handSectionActive()) {
            facet$noteHandUv(mesh, texture);
        }
        // The Lane 2 capture seat for the model bypass (Sol ruling): the mesh and
        // instance entries register into the capture here, before either fixed-path
        // route below takes them, so a model draw inside the capture zone reaches
        // the pack windows as a MODEL input like any other captured draw.
        // R-358 (F1): hand the raw OpenGL projection to the pack capture so clip depth
        // is remapped only once (by the lowered pack shader), while the fixed-path
        // routes below continue to consume the depth-remapped Vulkan projection.
        boolean captureRegistered = facet$captureModelInput(mesh, texture, rawProjection, modelView, combineColor, lightCoord);
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession captureSession = b.frame.captureSession();
        if (mesh != null && !mesh.isEmpty() && captureSession != null
                && captureSession.shadowSupplySweepActive()) {
            // The shadow supply sweep's own model draw (R-176 ruling): registered
            // above as a shadow-only capture input; neither fixed-path route below
            // may queue or draw it - the pack's shadow window is its only
            // consumer. Accepted, on the immediate seat's rule for the same case.
            return true;
        }
        if (captureRegistered && mesh != null && !mesh.isEmpty() && captureSession != null
                && captureSession.exclusiveCapture()) {
            // The exclusive capture's model draw (final-form Step 4): registered
            // into the ring above; neither fixed-path route below may queue it -
            // the pack windows are its only consumer, on the immediate seat's
            // exclusive rule. (A mesh the capture refused - an empty mesh never
            // registers - falls through to the routes below as before.)
            return true;
        }
        if (b.MODEL_INSTANCES && mesh != null && !mesh.isEmpty()
                && facet$appendModelInstance(mesh, texture, state, key, projection, modelView, quads, combineColor,
                        lightCoord)) {
            return true;
        }
        if (mesh == null || mesh.isEmpty()) {
            // Named, because the caller reports every false return with one message: "could not queue list N" merged
            // "the mesh is empty", "prepareImmediate found no pass/mirror/descriptor" and "the cached pipeline is
            // null", and the fix differs for each.
            b.modelQueueRefusal = mesh == null ? "mesh absent" : "mesh empty";
            return false;
        }
        // ITEM, because that is the format whose pipeline evaluates the fixed-function lighting: its lit variant reads
        // the vertex normal and the push block's five vec4 (the two light directions in model space, the scene ambient
        // and each light's diffuse) and multiplies the result into the vertex colour. The vertex stride is the same 28
        // bytes the check at the top of prepareImmediate compares against, so the mesh built above is what it wants.
        PreparedImmediate prepared = b.prepareImmediate(VulkanImmediateFormats.ITEM, texture, key, state);
        if (prepared == null || prepared.pipeline == null) {
            b.modelQueueRefusal = prepared == null
                    ? "prepareImmediate null (" + b.lastPrepareFailure + ")"
                    : "pipeline null for format " + VulkanImmediateFormats.ITEM + " key=0x" + Long.toHexString(key)
                            + " texture=" + texture;
            return false;
        }
        long target = b.targetRegistry.currentIdentity();
        if (b.modelMatrixLoggedCount < 8) {
            // A handful of model enqueues, each saying which kind of projection it is drawn under. One row was not enough: the
            // residual image still showed screen-space quads, so the question is whether the projection is wrong at every
            // enqueue or only at some of them - and whether the modelview's rotation/scale rows are the ones the part was
            // compiled with. projection[11] is -1 for a GL perspective and 0 for an orthographic projection.
            b.modelMatrixLoggedCount++;
            System.out.println("[Facet] FACET_MODEL_ENQ texture=" + texture
                    // The target the group is stamped with, against the main identity: a model group whose target is not
                    // the one the window draws is kept in the queue instead of drawn (`immediateGroupsKeptForOtherTargets`),
                    // which is the shape of "accepted and never drawn" that the format histograms show for id4 and id9.
                    + " target=0x" + Long.toHexString(target) + " main=0x" + Long.toHexString(b.targetRegistry.mainIdentity())
                    + " mainBound=" + b.targetRegistry.currentIsMain()
                    + " projKind=" + (Math.abs(projection[11] + 1.0f) < 0.01f ? "perspective" : "ortho")
                    + " proj11=" + b.round3(projection[11]) + " proj10=" + b.round3(projection[10])
                    + " proj14=" + b.round3(projection[14])
                    + " mvT=" + b.round3(modelView[12]) + "," + b.round3(modelView[13]) + "," + b.round3(modelView[14])
                    + " mvRow0=" + b.round3(modelView[0]) + "," + b.round3(modelView[1]) + "," + b.round3(modelView[2])
                    + " mvScale=" + b.round3((float) Math.sqrt(modelView[0] * modelView[0] + modelView[1] * modelView[1]
                            + modelView[2] * modelView[2])));
            System.out.println("[Facet] FACET_MODEL_BOUNDS "
                    + org.soutalab.facet.vulkan.VulkanModelQuadCapture.storedBoundsSummary());
        }
        // The replay hands in its scratch matrices, and a queued group keeps what it is given, so the
        // model view cannot be handed over directly. It goes through the recorder's share seat instead
        // of a per-draw clone (#1822 next91): an equal model view shares the previous snapshot - the
        // multi-part and repeated draws under one transform are the steady case - and a changed one
        // pays one copy that becomes the shared snapshot. Shared snapshots are never written after
        // handout (the share seat only ever replaces its reference), and a group's model view is read
        // but never written anywhere, so sharing cannot move a queued group's matrix.
        projection = b.facet$shareProjection(projection);
        modelView = b.facet$shareMatrix(modelView, false);
        ImmediateGroup group = ImmediateGroup.obtain(mesh, projection, modelView,
                VulkanImmediateFormats.ITEM, texture, key, state, target);
        group.prepared = prepared;
        group.combineColor = combineColor;
        // The current glColor, which the fixed pipeline multiplies into the vertex colour: the immediate path carries
        // it as the group colour for formats 6/7/9, and the ITEM replay needs the same feed - LayerSlimeGel's
        // glColor(1,1,1,0.25) was dropped here and drew the gel opaque white, and the hurt red never reached the model
        // vertices either. The lit vertex shader multiplies this into v_Color (skipped while a combine owns the
        // colour slots, so the red flash constant cannot tint twice).
        group.color = b.hasColorMirrorValue()
                ? b.groupColor(b.immediateState.colorRed(), b.immediateState.colorGreen(),
                        b.immediateState.colorBlue(), b.immediateState.colorAlpha())
                : null;
        group.texMatrix = b.groupChange.facet$textureAffine();
        group.lightParams = b.lighting.facet$lightParams(state, modelView);
        // The same rule as the immediate path, and it is the light-map unit's enable state that decides it - not the
        // pass. The model path's GUI-stage content is the inventory's player model and any TESR item (a chest, a
        // shulker box, a banner: RenderItem.renderItem sends those through
        // getTileEntityItemStackRenderer().renderByItem, RenderItem.java:144-148), and real OpenGL draws both with the
        // unit disabled - GuiInventory.java:154-165 only *disables* the unit at the end of its draw and never enables
        // it, so nothing lights the player model by the world either. A chest in the hotbar of a dark place was drawn
        // with the cave's light because this line took the captured coordinate unconditionally.
        group.lightmapCoords = lightCoord;
        group.fog = b.fog.snapshot();
        group.batches = quads;
        group.viewportValues = b.currentGroupViewportValues;
        // Borrowed: the mesh belongs to the capture that lent it and is drawn every frame, so the retire path
        // must not free it - which is the whole reason the stamp exists.
        group.stamp = GroupStamp.obtain(b.frame.frameId, (int) b.targetRegistry.generation(), true, b.worldEpoch);
        // The model path creates its own group, so the per-identity texture census has to see it here as well: with the
        // census only at the immediate path's creation site the verification line listed a single identity (the loading
        // screen's) while the world and the GUI stage had both been drawn, which reads as "those stages never ran".
        if (b.TARGET_CENSUS_ENABLED) {
            b.facet$noteTargetStage(target != Long.MIN_VALUE ? target : b.currentGroupTarget, texture, VulkanImmediateFormats.ITEM);
        }
        // Queued with the mutation stamp: a display-list replay adds a group outside closeCurrentImmediateGroup, and an
        // add that skipped the stamp left countGroupsForTarget's cached 0 standing for the rest of the frame.
        b.facet$queueImmediateGroup(group);
        b.immediateStatistics.noteImmediateGroupsClosed();
        if (b.GROUP_BOUNDS_DIAGNOSTICS) {
            // The model path creates its own group, so the bounds report has to be asked for here too: measured on leg
            // gv-cohort-dl16-bounds, a run filtered to format 4 spent its whole budget on the GUI groups (three per
            // frame) and never reported this one - the group the question was about. The line carries the projected
            // NDC bounds, which is what separates "outside the viewport" from "drawn and invisible".
            b.reports.reportGroupBounds(group);
        }
        if (target != b.targetRegistry.mainIdentity()) {
            // Off-target model batches are drawn in the pass that is open for their target, not carried in the queue.
            // The immediate window draws the groups of `currentRenderTarget` only (`flushImmediateWindow`: "others remain
            // owned in the queue") and runs on the main target later in the frame, so a group stamped with another
            // identity waits for a pass that belongs to it - which for the entity-outline framebuffer never comes,
            // because that framebuffer is cleared and consumed by the outline chain inside the same frame. That is the
            // offer path's own rule, written down as audit A10 ("the queue never sees a non-main group afterwards"), and
            // the model path has to follow it.
            //
            // Measured on the glow scene: 931 off-target model replays arrive from the outline pass
            // (`FACET_MODEL_OFFTARGET list=125 texture=124 target=… main=… inTable=true verts=24`) - the vanilla
            // outline loop does replay the mobs' display lists - and with this flush each of them is recorded into the
            // identity the chain adopts (`…_FLUSH batches+6 flushes+1 groupsLeft=0`, against
            // `FACET_OUTLINE_INPUT … identity=… texture=42`). Without it they sit in the queue: the visible frame
            // gains the outline pass's geometry (creeper green 1.017/0.971/1.003 with the flush, against 1.28/1.27/1.21
            // before it) and the outline image still holds only the item.
            // Coalesced to one flush per target change within a frame: the first off-target batch of a pass flushes the
            // batches of that pass, and the later batches of the same target/frame are left for the next change. Per
            // batch this was a submit and a wait each time (`frameIntervalP95Ms=1946`, world frames 43-63 -> 48).
            if (b.frame.frameId != b.modelOffTargetFlushedFrame || target != b.modelOffTargetFlushedTarget) {
                b.modelOffTargetFlushedFrame = b.frame.frameId;
                b.modelOffTargetFlushedTarget = target;
                long recordedBefore = b.immediateStatistics.immediateRecordedBatches();
                long flushesBefore = b.immediateStatistics.actualFlushes();
                // The target-change handoff is an ordering flush, not a draw boundary (the window
                // census' stamp in Lane2ImmediateRecorder).
                b.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
                b.facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_REPLAY_OFFTARGET);
                if (b.modelOffTargetFlushLogs < b.MODEL_OFFTARGET_FLUSH_LOG_LIMIT) {
                    b.modelOffTargetFlushLogs++;
                    System.out.println("[Facet] FACET_MODEL_OFFTARGET_FLUSH batches+"
                            + (b.immediateStatistics.immediateRecordedBatches() - recordedBefore)
                            + " flushes+" + (b.immediateStatistics.actualFlushes() - flushesBefore)
                            + " windowBusy=" + b.immediateWindowBusy
                            + " target=" + target + " groupsLeft=" + b.immediateGroups.size()
                            + " frame=" + b.frame.frameId);
                }
            } else {
                b.modelOffTargetCoalesced++;
            }
        }
        if (CrashBreadcrumbs.enabled()) {
            // The replay is queued: this is the operation a device loss after this point can be charged to, and
            // item 414's window held a first-ever model replay that no breadcrumb code could name.
            CrashBreadcrumbs.note3(CrashBreadcrumbs.MODEL_REPLAY, mesh.ownerList(), texture, key);
        }
        return true;
    }

    /** {@code -Dfacet.debug.modelLightFrame=N}: print the lighting inputs of the first 80 model instances from frame N on. */
    private static final long MODEL_LIGHT_DEBUG_FRAME = org.soutalab.facet.core.FacetDebugFlags.probeLong("facet.debug.modelLightFrame", 0L).longValue();
    private static int modelLightLines;

    /**
     * {@code -Dfacet.debug.captureModelLightFrame=N}: print the lightmap inputs of the first 80 HAND inputs
     * registered through {@code facet$captureModelInput} from frame N on (issue #6485). The native model-light
     * instrument above never fires on the pack path - {@code facet$tryCaptureModel} returns early into the
     * capture seat - so the pack path's HAND registration needs its own readout of the two values the seat
     * decides by: the light coordinate it was handed and whether the lightmap unit is enabled at that moment.
     * Each line also carries the live blend flag at capture (the input's translucent argument, which
     * routes HAND inputs to gbuffers_hand_water vs gbuffers_hand), the per-frame input ordinal and the
     * vertex count, so the arm body and the armwear overlay can be told apart per input.
     * Pair with the same frame's FACET_HAND_LIGHT lines to separate an in-bracket overwrite from a
     * world-pass / group-open leak.
     */
    private static final long CAPTURE_MODEL_LIGHT_DEBUG_FRAME = org.soutalab.facet.core.FacetDebugFlags.probeLong("facet.debug.captureModelLightFrame", 0L).longValue();
    private static int captureModelLightLines;
    private static long captureModelLightFrameId = -1L;
    private static int captureModelLightOrdinal;

    /**
     * Appends a model replay to the native instance run, preserving its lighting and alpha-test semantics.
     * Off-target replays remain in their own pass on the per-group path.
     */
    boolean facet$appendModelInstance(VulkanDynamicMesh mesh, int texture, int[] state, long key,
            float[] projection, float[] modelView, int quads, float[] combineColor, float[] lightCoord) {
        if (b.modelInstancesFailed || state.length <= 14 || !b.context.textureArraySupported()) {
            return false;
        }
        long target = b.targetRegistry.currentIdentity();
        if (target != b.targetRegistry.mainIdentity() || (state[8] != 0 && b.lightmapTexture == null)) {
            return false;
        }
        if (b.textureRegistry == null) {
            b.textureRegistry = b.owner.facet$registry();
        }
        VulkanGlTexture image = b.textureRegistry.get(texture);
        int textureIndex = image == null ? -1 : b.facet$bindlessIndex(image, texture);
        int lightmapIndex = state[8] == 0 ? textureIndex
                : b.facet$bindlessIndex(b.lightmapTexture, b.lightmapSourceGlId);
        if (textureIndex < 0 || lightmapIndex < 0) {
            return false;
        }
        if (b.modelInstances == null) {
            VulkanModelInstances created = new VulkanModelInstances(b.context,
                    b.context.bindlessBinding().descriptorSetLayout());
            try {
                if (!created.create()) {
                    created.delete();
                    b.modelInstancesFailed = true;
                    return false;
                }
            } catch (RuntimeException | LinkageError error) {
                System.out.println("[Facet] FACET_MODEL_INSTANCES create failed: " + error);
                created.delete();
                b.modelInstancesFailed = true;
                return false;
            }
            b.modelInstances = created;
            created.beginFrame(b.frame.frameId);
        }
        VulkanModelInstances instances = b.modelInstances;
        instances.syncPool(b.owner.modelGeometry.modelMeshes());
        int listId = mesh.ownerList();
        if (!instances.hasList(listId)) {
            instances.noteMissing();
            return false;
        }
        if (!instances.hasRoom()) {
            return false;
        }
        long targetKey = Lane2ImmediateRecorder.facet$immediateTargetKey(b.context.facet$frameColorFormat(),
                1, VulkanDepthFormat.chosen());
        int[] viewport = b.currentGroupViewportValues;
        ImmediateGroup open = b.openModelRunGroup;
        boolean extend = open != null && !b.immediateGroups.isEmpty()
                && b.immediateGroups.get(b.immediateGroups.size() - 1) == open
                && b.currentImmediateMesh == null
                && open.stateKey == key && open.target == target
                && open.blendColorR == b.rasterState.blendColorR()
                && open.blendColorG == b.rasterState.blendColorG()
                && open.blendColorB == b.rasterState.blendColorB()
                && open.blendColorA == b.rasterState.blendColorA()
                && !Lane2StencilState.splits(open.stencil, b.rasterState.stencilCapture())
                && open.depthRangeNear == b.rasterState.depthRangeNear()
                && open.depthRangeFar == b.rasterState.depthRangeFar()
                && java.util.Arrays.equals(open.projection, projection) && !b.fog.movedFrom(open.fog)
                && open.modelRun.pipeline.targetKey == targetKey
                && java.util.Arrays.equals(open.viewportValues, viewport)
                && open.stamp != null && open.stamp.frameId == b.frame.frameId
                && instances.sameBuffers(open.modelRun);
        if (!extend) {
            VulkanModelInstances.Pipeline pipeline;
            try {
                pipeline = instances.pipelineFor(targetKey, state, b.facet$blendState(state), state[3] != 0, state[4] != 0,
                        state[5], b.facet$vkCompareOp(state[7]));
            } catch (RuntimeException | LinkageError error) {
                System.out.println("[Facet] FACET_MODEL_INSTANCES pipeline failed: " + error);
                b.modelInstancesFailed = true;
                return false;
            }
            // Whatever the immediate path holds open is older than this replay and must be queued before it.
            b.closeCurrentImmediateGroup();
            ImmediateGroup group = ImmediateGroup.obtain(mesh, b.facet$shareProjection(projection),
                    b.facet$shareMatrix(modelView, false), VulkanImmediateFormats.ITEM,
                    texture, key, state, target);
            group.modelRun = instances.openRun(pipeline);
            // #1822: the blend colour this run was offered under, issued at its flush.
            group.blendColorR = b.rasterState.blendColorR();
            group.blendColorG = b.rasterState.blendColorG();
            group.blendColorB = b.rasterState.blendColorB();
            group.blendColorA = b.rasterState.blendColorA();
            // ... and the stencil state (#1822), on the colour's terms: a run extends only
            // while the capture holds (a disabled test is DISABLED on both sides).
            group.stencil = b.rasterState.stencilCapture();
            // ... and the depth range (#1822), which the run's viewport carries; ungated.
            group.depthRangeNear = b.rasterState.depthRangeNear();
            group.depthRangeFar = b.rasterState.depthRangeFar();
            group.fog = b.fog.snapshot();
            group.viewportValues = viewport;
            group.stamp = GroupStamp.obtain(b.frame.frameId, (int) b.targetRegistry.generation(), true, b.worldEpoch);
            // Same rule as the display-list path above: a model run is a queue addition of its own, so the count cache
            // must be invalidated with it - a model run's cached 0 is the pack-scale candidate in item 342's §8.
            b.facet$queueImmediateGroup(group);
            b.immediateStatistics.noteImmediateGroupsClosed();
            b.openModelRunGroup = group;
            open = group;
        }
        float[] colour = null;
        if (b.hasColorMirrorValue()) {
            colour = b.modelInstanceColour;
            colour[0] = b.immediateState.colorRed();
            colour[1] = b.immediateState.colorGreen();
            colour[2] = b.immediateState.colorBlue();
            colour[3] = b.immediateState.colorAlpha();
        }
        float[] affine = b.groupChange.facet$readTextureAffine(b.modelInstanceAffine) ? b.modelInstanceAffine : null;
        // Cached on the rotation and the light state: the same payload was rebuilt for every replay of a scene whose
        // entities share an orientation (2.5 M rebuilds in one pack leg; the cache's miss counter says how many remain).
        float[] light = b.lighting.facet$replayLight(state, modelView);
        if (MODEL_LIGHT_DEBUG_FRAME > 0 && b.frame.frameId >= MODEL_LIGHT_DEBUG_FRAME && modelLightLines++ < 80) {
            // One frame of the instances' lighting inputs, for a lit model whose shade differs from the reference:
            // the flag, the object-space light terms and the lightmap coordinate the shader will see, by list.
            float[] lm = b.owner.facet$lightmapForGroup();
            System.out.println("[Facet] FACET_MODEL_LIGHT list=" + listId + " lit=" + state[8] + " t=["
                    + modelView[12] + "," + modelView[13] + "," + modelView[14] + "] params="
                    + (light == null ? "null" : java.util.Arrays.toString(light)) + " lightmap="
                    + (lm == null ? "null" : java.util.Arrays.toString(lm)) + " colour="
                    + (colour == null ? "none" : java.util.Arrays.toString(colour)));
        }
        instances.append(open.modelRun, listId, modelView, colour, combineColor, affine, Float.intBitsToFloat(state[6]), state[14],
                light, lightCoord, textureIndex, lightmapIndex, texture);
        open.batches += quads;
        // The tuple this replay resolved, for the next replay to compare against: recorded only after the record was
        // written, so a tuple that could not be drawn is never offered as a hit.
        facet$noteModelReplayTuple(listId, mesh, texture, state, key, projection, modelView, colour, combineColor,
                affine, light, lightCoord, textureIndex, lightmapIndex);
        return true;
    }

    /**
     * Serves a replay from {@link ModelReplayFastPath}'s cached tuple when the live inputs are exactly the ones that
     * tuple was resolved from, and answers whether it did.
     * <p>
     * The guard is the whole contract: the identities that decide which objects the replay is about, then every value
     * the record carries besides the matrix, then the open run's own conditions - the same ones the unchanged path's
     * extend predicate checks. Any difference is a miss, counted, and the unchanged path runs; a hit writes the same
     * record bytes and only pays for its own matrix. The census-per-batch counters are applied here as well, from the
     * cached state, so a hit is still a batch in the report.
     */
    private boolean facet$tryModelReplayFastPath(int listId, int texture, VulkanDynamicMesh mesh,
            float[] projection, float[] modelView, float[] lightCoord, float[] combineColor) {
        if (!ModelReplayFastPath.ENABLED || b.modelInstances == null
                || b.context.facet$bindlessBindingOrNull() == null) {
            return false;
        }
        long target = b.targetRegistry.currentIdentity();
        if (target != b.targetRegistry.mainIdentity()) {
            // The instance path draws the main target only, and an off-target replay has its own pass: it keeps the
            // per-group path (and its coalesced flush), exactly as the unchanged path decides.
            return false;
        }
        ModelReplayFastPath fast = b.modelReplayFastPath;
        ModelReplayFastPath.Probe probe = fast.probe();
        probe.listId = listId;
        probe.texture = texture;
        probe.frameId = b.frame.frameId;
        probe.target = target;
        probe.pass = b;
        probe.meshTable = b.owner.modelGeometry.modelMeshes();
        probe.mesh = mesh;
        VulkanGlTexture textureImage = b.textureRegistry != null ? b.textureRegistry.get(texture) : null;
        probe.textureImage = textureImage;
        probe.textureKey = textureImage == null ? 0L : textureImage.key();
        probe.lightmapKey = b.lightmapTexture == null ? 0L : b.lightmapTexture.key();
        probe.openGroup = b.openModelRunGroup;
        probe.instances = b.modelInstances;
        probe.registry = b.textureRegistry;
        probe.bindlessBinding = b.context.facet$bindlessBindingOrNull();
        probe.lightmap = b.lightmapTexture;
        probe.combine = combineColor;
        // The four versions the value half is decided by. Read before the shape guard so a refused shape costs nothing:
        // they are four field reads, and the values behind them (the state capture, the colour, the affine) are the
        // expensive half this path exists to skip.
        probe.stateVersion = b.immediateState.stateVersion();
        probe.projectionVersion = b.immediateState.projectionVersion();
        probe.texMatrixVersion = b.immediateState.textureMatrixVersion();
        probe.envVersion = NativeTextureEnvironment.current().version();
        if (!fast.matchesShape(probe)) {
            fast.noteMiss(ModelReplayFastPath.MISS_SHAPE);
            return false;
        }
        // The value half. When the four versions are the tuple's, every value they cover - the nineteen state inputs,
        // the colour, the texture affine, the projection and the combine colour - is the one the tuple was recorded
        // from, so none of it is captured or compared: the hit writes the tuple's own bytes. Only when a version moved is
        // the full comparison run, which is the unchanged path and can still serve a hit when the values happen to be
        // equal. The projection, the light-map coordinate and the combine colour are handed to the guard as they are,
        // not copied into its scratch: the guard only reads them and a hit writes the cached tuple's bytes.
        boolean versionsProven = ModelReplayFastPath.sameVersions(probe, fast.cached());
        if (!versionsProven) {
            b.facet$stateSignature(probe.signature);
            probe.colourValid = b.hasColorMirrorValue();
            if (probe.colourValid) {
                probe.colour[0] = b.immediateState.colorRed();
                probe.colour[1] = b.immediateState.colorGreen();
                probe.colour[2] = b.immediateState.colorBlue();
                probe.colour[3] = b.immediateState.colorAlpha();
            }
            probe.affineValid = b.groupChange.facet$readTextureAffine(probe.affine);
        }
        probe.lightCoordValid = lightCoord != null;
        probe.combineValid = combineColor != null;
        // The lit payload is compared as the twenty floats the record carries. Its inputs (the light generation and
        // the modelview's rotation) are not a usable key: the payload is invariant under a change of modelview, so an
        // input-keyed guard refused every replay of the pack's scene (leg r19b: hit=0 of 2,940,981) while the bytes
        // repeated. facet$replayLight already asks its own cache first, so this is the same call the path made.
        float[] light = b.lighting.facet$replayLight(fast.cached().state, modelView);
        probe.lightValid = light != null;
        if (!fast.matchesValues(probe, projection, lightCoord, combineColor, light, versionsProven)) {
            fast.noteMiss(ModelReplayFastPath.MISS_INPUTS);
            return false;
        }
        ModelReplayFastPath.Probe cached = fast.cached();
        ImmediateGroup open = b.openModelRunGroup;
        if (open == null || b.immediateGroups.isEmpty()
                || b.immediateGroups.get(b.immediateGroups.size() - 1) != open
                || b.currentImmediateMesh != null
                || open.stateKey != cached.stateKey
                || open.blendColorR != b.rasterState.blendColorR()
                || open.blendColorG != b.rasterState.blendColorG()
                || open.blendColorB != b.rasterState.blendColorB()
                || open.blendColorA != b.rasterState.blendColorA()
                || Lane2StencilState.splits(open.stencil, b.rasterState.stencilCapture())
                || open.depthRangeNear != b.rasterState.depthRangeNear()
                || open.depthRangeFar != b.rasterState.depthRangeFar()
                || open.target != target
                || open.modelRun == null
                || open.modelRun.pipeline.targetKey != cached.targetKey
                || cached.targetKey != Lane2ImmediateRecorder.facet$immediateTargetKey(
                        b.context.facet$frameColorFormat(), 1, VulkanDepthFormat.chosen())
                || open.stamp == null || open.stamp.frameId != b.frame.frameId
                || !java.util.Arrays.equals(open.projection, projection)
                || b.fog.movedFrom(open.fog)
                || !java.util.Arrays.equals(open.viewportValues, b.currentGroupViewportValues)
                || !b.modelInstances.sameBuffers(open.modelRun)
                || !b.modelInstances.hasRoom()) {
            fast.noteMiss(ModelReplayFastPath.MISS_RUN);
            return false;
        }
        b.facet$noteStateStatistics(cached.state,
                PipelineStateKey.fromValue(cached.pipelineKey).colorMask());
        b.modelInstances.appendCached(open.modelRun, cached.firstIndex, cached.vertexOffset, cached.indexCount,
                modelView, cached.colourValid ? cached.colour : null,
                combineColor,
                cached.affineValid ? cached.affine : null, Float.intBitsToFloat(cached.state[6]), cached.state[14],
                light, lightCoord,
                cached.textureIndex, cached.lightmapIndex, cached.texture);
        open.batches += cached.quads;
        facet$noteModelReplayServed(texture, cached.stateKey, projection, modelView);
        b.modelDraws++;
        if (CrashBreadcrumbs.enabled()) {
            CrashBreadcrumbs.note3(CrashBreadcrumbs.MODEL_REPLAY, listId, texture, cached.stateKey);
        }
        fast.noteHit();
        return true;
    }

    /**
     * The repeat census and the packet identity both tails of this path keep: what the replay that just reached the
     * frame compared against, and what the next one will compare against.
     */
    private void facet$noteModelReplayServed(int texture, long key, float[] projection, float[] modelView) {
        b.modelStats.noteReplay(b.lastModelSeen
                && b.lastModelTexture == texture && b.lastModelStateKey == key
                && java.util.Arrays.equals(b.lastModelProjection, projection)
                && java.util.Arrays.equals(b.lastModelViewMatrix, modelView));
        System.arraycopy(projection, 0, b.lastModelProjection, 0, 16);
        System.arraycopy(modelView, 0, b.lastModelViewMatrix, 0, 16);
        b.lastModelTexture = texture;
        b.lastModelStateKey = key;
        b.lastModelSeen = true;
    }

    /** Records the tuple a replay resolved, for the next replay to compare against: see {@link ModelReplayFastPath}. */
    private void facet$noteModelReplayTuple(int listId, VulkanDynamicMesh mesh, int texture, int[] state, long key,
            float[] projection, float[] modelView, float[] colour, float[] combineColor, float[] affine,
            float[] light, float[] lightCoord, int textureIndex, int lightmapIndex) {
        ModelReplayFastPath fast = b.modelReplayFastPath;
        if (!ModelReplayFastPath.ENABLED) {
            return;
        }
        ImmediateGroup open = b.openModelRunGroup;
        int[] entry = b.modelInstances == null || open == null || open.modelRun == null
                ? null : b.modelInstances.poolEntry(listId);
        if (entry == null || mesh == null || mesh.isEmpty() || state == null || state.length <= 14) {
            fast.invalidate();
            return;
        }
        ModelReplayFastPath.Probe probe = fast.probe();
        probe.listId = listId;
        probe.texture = texture;
        probe.frameId = b.frame.frameId;
        probe.target = b.targetRegistry.currentIdentity();
        probe.pass = b;
        probe.targetKey = open.modelRun.pipeline.targetKey;
        probe.quads = mesh.indexCount() / 6;
        probe.textureIndex = textureIndex;
        probe.lightmapIndex = lightmapIndex;
        probe.stateKey = key;
        System.arraycopy(state, 0, probe.state, 0, Math.min(state.length, probe.state.length));
        b.facet$stateSignature(probe.signature);
        probe.colourValid = colour != null;
        if (probe.colourValid) {
            System.arraycopy(colour, 0, probe.colour, 0, 4);
        }
        probe.combine = combineColor;
        probe.combineValid = combineColor != null;
        probe.affineValid = affine != null;
        if (probe.affineValid) {
            System.arraycopy(affine, 0, probe.affine, 0, 6);
        }
        probe.lightValid = light != null;
        probe.lightCoordValid = lightCoord != null;
        probe.meshTable = b.owner.modelGeometry.modelMeshes();
        probe.mesh = mesh;
        VulkanGlTexture textureImage = b.textureRegistry != null ? b.textureRegistry.get(texture) : null;
        probe.textureImage = textureImage;
        probe.textureKey = textureImage == null ? 0L : textureImage.key();
        probe.lightmapKey = b.lightmapTexture == null ? 0L : b.lightmapTexture.key();
        probe.openGroup = open;
        probe.instances = b.modelInstances;
        probe.registry = b.textureRegistry;
        probe.bindlessBinding = b.context.facet$bindlessBindingOrNull();
        probe.lightmap = b.lightmapTexture;
        // The versions are deliberately not re-read here: they must be the ones the guard read *before* the values were
        // captured, or a state change between the capture and this record would store a version newer than the bytes
        // behind it - a false hit. An older version can only cost a full comparison later, which is the safe direction.
        probe.firstIndex = entry[0];
        probe.vertexOffset = entry[1];
        probe.indexCount = entry[2];
        // The resolved buffers are handed in as they are: note() is the one place that copies them into the tuple,
        // which is the copy a later hit reads and writes its record from.
        fast.note(probe, projection, light, lightCoord, combineColor);
    }

    /**
     * Records one instance run in place of its group: the group's viewport, a zero depth bias (model replays carry
     * none), then the run's one indirect call. The run binds its own pipeline layout, so the bind cache and the shared
     * push cache are cleared for whatever group follows.
     */
    void facet$drawModelRun(ImmediateGroup group) {
        if (b.openModelRunGroup == group) {
            b.openModelRunGroup = null;
        }
        org.soutalab.facet.vulkan.bindless.BindlessTextureBinding bindlessBinding =
                b.context.facet$bindlessBindingOrNull();
        if (b.modelInstances == null || bindlessBinding == null) {
            b.modelRunDropped++;
            b.frame.retiredImmediateGroups.add(group);
            b.immediateStatistics.noteImmediateGroupsDiscarded();
            return;
        }
        try (MemoryStack groupStack = MemoryStack.stackPush()) {
            // The pass' own render area, which a routed terrain pass (item 332) takes from the pair it attaches.
            b.facet$setGroupViewport(groupStack, group, b.passAreaWidth, b.passAreaHeight);
        }
        if (b.passBiasC != 0.0F || b.passBiasS != 0.0F) {
            org.lwjgl.vulkan.VK10.vkCmdSetDepthBias(b.frame.commandBuffer, 0.0F, 0.0F, 0.0F);
            b.passBiasC = 0.0F;
            b.passBiasS = 0.0F;
        }
        long textureSet = bindlessBinding.descriptorSet();
        VulkanModelInstances.Run run = group.modelRun;
        // Runs whose commands continue the previous run in the same buffer pair and whose state matches merge into
        // one indirect range; the merged draw happens at the flush below, after the group that ends the sequence.
        if (b.pendingModelActive && b.pendingModelTextureSet == textureSet
                && b.pendingModelRun.pipeline.handle == run.pipeline.handle
                && b.pendingModelRun.commandBuffer == run.commandBuffer
                && b.pendingModelRun.vertexBuffer == run.vertexBuffer
                && b.pendingModelRun.indexBuffer == run.indexBuffer
                && run.firstCommand == b.pendingModelRun.firstCommand + b.pendingModelRun.count
                && b.pendingModelViewportHash == group.viewportHash()
                && java.util.Arrays.equals(b.pendingModelProjection, group.projection)
                && b.pendingModelBlendColorR == group.blendColorR
                && b.pendingModelBlendColorG == group.blendColorG
                && b.pendingModelBlendColorB == group.blendColorB
                && b.pendingModelBlendColorA == group.blendColorA
                && !Lane2StencilState.splits(b.pendingModelStencil, group.stencil)
                && b.pendingModelDepthRangeNear == group.depthRangeNear
                && b.pendingModelDepthRangeFar == group.depthRangeFar
                && java.util.Arrays.equals(b.pendingModelFog, group.fog)) {
            b.pendingModelRun.count += run.count;
            b.modelRunsMerged++;
        } else {
            b.facet$flushPendingModelRun();
            b.pendingModelActive = true;
            b.pendingModelRun = run;
            b.pendingModelTextureSet = textureSet;
            b.pendingModelProjection = group.projection;
            b.pendingModelFog = group.fog;
            b.pendingModelViewportHash = group.viewportHash();
            b.pendingModelViewportValues = group.viewportValues;
            b.pendingModelScissorBox = group.scissorBox;
            b.pendingModelScissorEnabled = group.scissorEnabled;
            b.pendingModelBlendColorR = group.blendColorR;
            b.pendingModelBlendColorG = group.blendColorG;
            b.pendingModelBlendColorB = group.blendColorB;
            b.pendingModelBlendColorA = group.blendColorA;
            b.pendingModelStencil = group.stencil;
            // #1822: the run's depth range, issued with its viewport at the flush.
            b.pendingModelDepthRangeNear = group.depthRangeNear;
            b.pendingModelDepthRangeFar = group.depthRangeFar;
        }
        java.util.Arrays.fill(b.immediateBindCache, -1L);
        VulkanPushCache.SHARED.invalidate();
        int batches = group.batches;
        b.immediateStatistics.noteGroupDrawCount();
        b.immediateStatistics.addImmediateRecordedBatches(batches);
        b.immediateStatistics.noteImmediateGroupsDrawn();
        b.immediateStatistics.noteImmediateGroupsFlushed();
        b.frameDrawn++;
        b.drawnByFormat[VulkanImmediateFormats.ITEM] += batches;
        b.frame.recordedImmediateGroups.add(group);
        b.facet$recordQueuedClearsInPass(group.postClears, group.target);
        group.postClears = null;
    }

    /**
     * {@return the game frames that asked for a model list this renderer has no mesh for}, Facet's own frames
     * skipped. Printed once per missing list: ATM3 replays list 19119 every frame with no quad ever captured for it
     * (`facet/lists unresolvedTop=[19119:x740]`) while Celeritas draws a first-person arm Facet does not, and the
     * list id alone cannot say which renderer compiled it.
     */
    private static String facet$gameCaller() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StringBuilder out = new StringBuilder(320);
        int kept = 0;
        for (StackTraceElement frame : stack) {
            String owner = frame.getClassName();
            if (owner.startsWith("org.soutalab.") || owner.startsWith("org.taumc.") || owner.startsWith("org.lwjgl.")) {
                continue;
            }
            if (kept > 0) {
                out.append(" <- ");
            }
            appendSimpleClassName(out, owner);
            out.append('.').append(frame.getMethodName());
            if (++kept == 10) {
                break;
            }
        }
        return kept == 0 ? "[none]" : out.toString();
    }

    /**
     * Appends {@code className}'s simple name (everything after its last dot, the whole
     * name when it has none) to {@code out} from bounds, instead of copying it with
     * {@code substring} first: {@link #facet$gameCaller()} does this for up to ten frames
     * of each bounded missing-list line, and the line's builder is already there.
     */
    static void appendSimpleClassName(StringBuilder out, String className) {
        out.append(className, className.lastIndexOf('.') + 1, className.length());
    }
}
