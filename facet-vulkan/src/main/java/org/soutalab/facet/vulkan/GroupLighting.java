package org.soutalab.facet.vulkan;

import org.soutalab.facet.shader.shaderpack.PackDirectives;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

/**
 * The lit group's light payload - the two GL lights rotated into model space, the ambient and each diffuse - with
 * the shared-array cache, the replay variants and the replay's projection and combine colour. Moved out of
 * {@link Lane2ImmediateRecorder} unchanged (2026-11-06).
 */
final class GroupLighting {
    private final Lane2ImmediateRecorder b;

    GroupLighting(Lane2ImmediateRecorder backend) {
        this.b = backend;
    }

    /**
     * The lit group's push payload: five vec4 - the two light directions rotated into model space, the scene ambient,
     * and each light's diffuse - or {@code null} when lighting is off.
     * <p>
     * GL lights live in eye space while the vertex shader only has model-space normals, so each eye-space direction is
     * pre-multiplied by the inverse modelview's rotation: {@code dot(N, M^-1 * L)} equals the fixed pipeline's
     * {@code dot(M^-T * N, L)} exactly for orthogonal transforms, which is every transform vanilla's lit draws use.
     * A disabled light's diffuse is zeroed rather than the direction skipped - the shader's dot stays a constant.
     */
    float[] facet$lightParams(int[] state, float[] modelView) {
        if (state == null || state.length < 9 || state[8] == 0 || modelView == null) {
            return null;
        }
        long generation = b.immediateState.lightGeneration();
        float[] last = this.lastLightParams;
        if (last != null && generation == this.lastImmediateLightGen && sameRotation(modelView, this.lastImmediateRotation)) {
            return last;
        }
        // Equal payloads share the previous array: the directions depend on the modelview's rotation only, and most
        // lit groups in a frame carry the same axis-aligned orientation - the per-group twenty-float allocation was
        // pure garbage for them. A changed payload gets a new array so groups already holding one keep its values.
        float[] computed = facet$lightParams(state, modelView, this.lightParamsScratch);
        if (computed == null) {
            return null;
        }
        this.lastImmediateLightGen = generation;
        copyRotation(modelView, this.lastImmediateRotation);
        if (last != null && java.util.Arrays.equals(last, computed)) {
            return last;
        }
        float[] fresh = computed.clone();
        this.lastLightParams = fresh;
        return fresh;
    }

    /** The identity rotation, in {@link ModelReplayInputCache#copyRotation}'s nine-float order. */
    private static final float[] IDENTITY_ROTATION = {1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f};

    private float[] lastHandLightParams;
    private long lastHandLightGen = -1L;
    private long lastHandLightKey = Long.MIN_VALUE;

    // #2761: the frame's hand-light inputs, supplied by the host frame feed
    // before the hand bracket draws. Era defaults (dynamic on, main-hand
    // model) until a supply lands, matching PackDirectives' own defaults.
    private static volatile int suppliedMainHandLightLevel;
    private static volatile int suppliedOffHandLightLevel;
    private static volatile boolean suppliedDynamicHandLight = true;
    private static volatile boolean suppliedOldHandLight = true;

    /**
     * Supplies the frame's held-item light levels and the active pack's
     * hand-light directives (#2761). This payload seat is the only reader
     * of {@link PackDirectives#isDynamicHandLight()} /
     * {@link PackDirectives#isOldHandLight()} in the vulkan module.
     */
    static void facet$supplyHandLight(int mainHandLightLevel, int offHandLightLevel,
            PackDirectives directives) {
        suppliedMainHandLightLevel = mainHandLightLevel;
        suppliedOffHandLightLevel = offHandLightLevel;
        if (directives != null) {
            suppliedDynamicHandLight = directives.isDynamicHandLight();
            suppliedOldHandLight = directives.isOldHandLight();
        } else {
            // No active pack: the era defaults stand, so a pack that was
            // removed (or replaced) cannot leave its flags behind.
            suppliedDynamicHandLight = true;
            suppliedOldHandLight = true;
        }
    }

    static int facet$suppliedMainHandLightLevel() {
        return suppliedMainHandLightLevel;
    }

    static int facet$suppliedOffHandLightLevel() {
        return suppliedOffHandLightLevel;
    }

    static boolean facet$suppliedDynamicHandLight() {
        return suppliedDynamicHandLight;
    }

    static boolean facet$suppliedOldHandLight() {
        return suppliedOldHandLight;
    }

    /**
     * The pure hand-light core (#2761): the dynamic contribution level the
     * held items add to the hand payload. {@code dynamicHandLight=false}
     * is a hard off (zero for every hand/flag combination);
     * {@code oldHandLight=true} reads the main hand only; otherwise both
     * hands contribute, combined as max (the brighter held item dominates;
     * summation would exceed the vanilla light-level range).
     *
     * @return a one-element array holding the contribution level (0..15)
     */
    static float[] handLightContribution(int mainHandLightLevel, int offHandLightLevel,
            boolean dynamicHandLight, boolean oldHandLight) {
        if (!dynamicHandLight) {
            return new float[]{0f};
        }
        int level = oldHandLight ? mainHandLightLevel
                : Math.max(mainHandLightLevel, offHandLightLevel);
        return new float[]{Math.max(0, level)};
    }

    /** The cache key for the eye-space payload: generation plus every hand-light input. */
    static long facet$handLightCacheKey(long generation, int mainHandLightLevel,
            int offHandLightLevel, boolean dynamicHandLight, boolean oldHandLight) {
        long key = generation * 31L + mainHandLightLevel;
        key = key * 31L + offHandLightLevel;
        key = key * 31L + (dynamicHandLight ? 1L : 0L);
        key = key * 31L + (oldHandLight ? 1L : 0L);
        return key;
    }

    /**
     * The lit payload for a draw whose normals already live in eye space - the first-person hand bracket
     * (#1545 stage 2). Vanilla sets the two standard item lights inside the hand bracket, under the hand
     * modelview, and draws the held item under that same modelview, so the fixed-function result there is a
     * function of the hand transform alone. The group path's modelview for a hand-bracket ITEM group instead
     * carries the world camera rotation: the payload leg (q-facet-v040-1634, agera HD 620, CI run
     * 49024869732) observed the held group's direction pair rotating rigidly with camera yaw - the pair's
     * dot product preserved, the two directions swapped at yaw 180/270, the mirror symmetry of the standard
     * item light pair - while the group's lightmap pair and the hand seed stayed yaw-invariant. Building the
     * payload from that modelview therefore shades the held item by the background's direction. In the hand
     * bracket the stored eye-space directions are already the pair vanilla shades with, so the payload is
     * built with the identity rotation: the directions pass through, only normalised, with the same ambient
     * and diffuse terms as the general path.
     */
    float[] facet$lightParamsEyeSpace(int[] state) {
        if (state == null || state.length < 9 || state[8] == 0) {
            return null;
        }
        long generation = b.immediateState.lightGeneration();
        // #2761: the cache key carries the hand-light inputs as well as the
        // generation, so a torch swap (or a pack toggle) changes the payload
        // within one frame even when lightGeneration does not move.
        int mainLevel = suppliedMainHandLightLevel;
        int offLevel = suppliedOffHandLightLevel;
        boolean dynamic = suppliedDynamicHandLight;
        boolean old = suppliedOldHandLight;
        long handKey = facet$handLightCacheKey(generation, mainLevel, offLevel, dynamic, old);
        if (this.lastHandLightParams != null && generation == this.lastHandLightGen
                && handKey == this.lastHandLightKey) {
            return this.lastHandLightParams;
        }
        float[] computed = facet$lightParamsFromRotation(state, IDENTITY_ROTATION, this.lightParamsScratch);
        if (computed == null) {
            return null;
        }
        // Fold the dynamic contribution into the payload with max semantics
        // (design §3.4): the ambient term - the payload's player-brightness
        // seed - is raised to the held item's contribution fraction when
        // the held item is the brighter source.
        float contribution = handLightContribution(mainLevel, offLevel, dynamic, old)[0];
        if (contribution > 0f) {
            float fraction = Math.min(1f, contribution / 15f);
            computed[8] = Math.max(computed[8], fraction);
            computed[9] = Math.max(computed[9], fraction);
            computed[10] = Math.max(computed[10], fraction);
        }
        this.lastHandLightGen = generation;
        this.lastHandLightKey = handKey;
        if (this.lastHandLightParams != null && java.util.Arrays.equals(this.lastHandLightParams, computed)) {
            return this.lastHandLightParams;
        }
        float[] fresh = computed.clone();
        this.lastHandLightParams = fresh;
        return fresh;
    }

    private static boolean sameRotation(float[] mv, float[] cached) {
        return mv[0] == cached[0] && mv[1] == cached[1] && mv[2] == cached[2]
                && mv[4] == cached[3] && mv[5] == cached[4] && mv[6] == cached[5]
                && mv[8] == cached[6] && mv[9] == cached[7] && mv[10] == cached[8];
    }

    private static void copyRotation(float[] mv, float[] cached) {
        cached[0] = mv[0];
        cached[1] = mv[1];
        cached[2] = mv[2];
        cached[3] = mv[4];
        cached[4] = mv[5];
        cached[5] = mv[6];
        cached[6] = mv[8];
        cached[7] = mv[9];
        cached[8] = mv[10];
    }

    /** Filled by the two-arg form before it decides whether a group needs its own array. */
    final float[] lightParamsScratch = new float[20];
    float[] lastLightParams;
    private long lastImmediateLightGen = -1L;
    private final float[] lastImmediateRotation = new float[9];

    /**
     * The model replay's lit payload, rebuilt only when the rotation or the light state moved.
     * <p>
     * The replay path calls this per display-list replay - 2.5 M times in one pack leg - while the payload depends only
     * on {@code modelView[0..10]} and {@link Lane2ImmediateState#lightGeneration()}. A scene of entities sharing an
     * orientation repeats both, so the 3x3 inverse, two square roots and twenty stores were being done to arrive at
     * the bytes that were already in {@link #modelInstanceLight}. The scratch is the model path's own, never
     * {@link #lightParamsScratch}, because the two-arg form above writes that one for the per-group path.
     *
     * @return the payload to copy into the record, or null when the replay is unlit
     */
    float[] facet$replayLight(int[] state, float[] modelView) {
        if (state == null || state.length < 9 || state[8] == 0 || modelView == null) {
            return null;
        }
        long generation = b.immediateState.lightGeneration();
        if (b.modelReplayInputCache.reuseLightPayload(generation, modelView)) {
            return b.modelInstanceLight;
        }
        this.facet$lightParams(state, modelView, b.modelInstanceLight);
        b.modelReplayInputCache.noteLightPayload(generation, modelView);
        return b.modelInstanceLight;
    }

    /**
     * The replay's depth-remapped projection, rebuilt only when the live projection changes.
     * <p>
     * The remap is a 4x4 multiply with a constant matrix, and the projection is installed per pass, so nearly every
     * replay of a frame recomputed the same sixteen floats. The returned array is the model path's scratch; the group
     * that keeps a projection asks {@link #facet$shareProjection} for its own copy.
     */
    float[] facet$replayProjection(float[] projectionNow) {
        // The projection's version, not its contents: the remap is a 4x4 multiply and the cache used to read all sixteen
        // floats back to prove they had not moved. Every mutation of the projection stack bumps the version, so one
        // compare says the same thing.
        long projectionVersion = b.immediateState.projectionVersion();
        // R-287 residual seat 2: one read of the clip depth mode for the whole
        // seat - glClipControl bumps no projection version, so the cache key
        // must carry the mode explicitly or a mode flip returns the stale remap.
        int clipDepthMode = ClipControlState.current().depthMode();
        if (b.modelReplayInputCache.reuseProjection(projectionVersion, clipDepthMode)) {
            return b.modelReplayProjection;
        }
        Lane2ImmediateRecorder.remapClipDepth(projectionNow, b.modelReplayProjection,
                clipDepthMode == ClipControlState.ZERO_TO_ONE);
        b.modelReplayInputCache.noteProjection(projectionVersion, clipDepthMode);
        return b.modelReplayProjection;
    }

    /** As {@link #facet$lightParams(int[], float[])}, written into {@code into} when the caller copies it out at once. */
    float[] facet$lightParams(int[] state, float[] modelView, float[] into) {
        if (modelView == null || modelView.length < 11) {
            return null;
        }
        // One owner of "which floats of a modelview the payload depends on": the copy below is the array this function
        // reads, and the input cache keys on it too, so the two cannot drift. Reading the modelview directly here and
        // listing the nine indices again in the cache's key was two lists that could disagree.
        ModelReplayInputCache.copyRotation(modelView, b.lightRotationScratch);
        return facet$lightParamsFromRotation(state, b.lightRotationScratch, into);
    }

    /**
     * Inverts a rotation's upper 3x3 into {@code inv}, column-major, or writes the identity for a singular one.
     * <p>
     * Split out and static so the geometry the model replay trusts is testable without a device: {@code rotation} is
     * {@link ModelReplayInputCache#copyRotation}'s nine floats, the array the payload is built from, so a test of this
     * inverse is a test of the payload a hit reuses.
     */
    static void facet$invertRotation(float[] rotation, float[] inv) {
        // Named in row/col so the cofactors stay readable: a b c / d e f / g h i, with the rotation array holding the
        // modelview's column-major a=m[0], d=m[1], g=m[2], b=m[4] and so on.
        float a = rotation[0], d = rotation[1], g = rotation[2];
        float b = rotation[3], e = rotation[4], h = rotation[5];
        float c = rotation[6], f = rotation[7], i22 = rotation[8];
        float det = a * (e * i22 - f * h) - b * (d * i22 - f * g) + c * (d * h - e * g);
        if (Math.abs(det) < 1.0e-8f) {
            // A singular modelview degenerates the draw anyway; identity directions refuse nothing.
            java.util.Arrays.fill(inv, 0f);
            inv[0] = inv[4] = inv[8] = 1f;
            return;
        }
        float invDet = 1.0f / det;
        inv[0] = (e * i22 - f * h) * invDet; inv[1] = (f * g - d * i22) * invDet; inv[2] = (d * h - e * g) * invDet;
        inv[3] = (c * h - b * i22) * invDet; inv[4] = (a * i22 - c * g) * invDet; inv[5] = (b * g - a * h) * invDet;
        inv[6] = (b * f - c * e) * invDet; inv[7] = (c * d - a * f) * invDet; inv[8] = (a * e - b * d) * invDet;
    }

    /**
     * The lit payload from the nine rotation floats alone, in {@link ModelReplayInputCache#copyRotation}'s order.
     *
     * @param rotation the modelview's nine rotation floats: the payload's only geometric input
     */
    float[] facet$lightParamsFromRotation(int[] state, float[] rotation, float[] into) {
        if (state == null || state.length < 9 || state[8] == 0 || rotation == null) {
            return null;
        }
        // The inverse is a local working matrix: a member scratch rather than a nine-float allocation per lit group.
        facet$invertRotation(rotation, b.lightInverseScratch);
        float[] inv = b.lightInverseScratch;
        float[] params = into == null ? new float[20] : into;
        if (into != null) {
            java.util.Arrays.fill(params, 0f);
        }
        float[] dirs = b.immediateState.lightDirections();
        float[] diffuse = b.immediateState.lightDiffuse();
        float[] ambient = b.immediateState.lightAmbient();
        for (int i = 0; i < 2; ++i) {
            int eye = i * 3;
            float x = inv[0] * dirs[eye] + inv[3] * dirs[eye + 1] + inv[6] * dirs[eye + 2];
            float y = inv[1] * dirs[eye] + inv[4] * dirs[eye + 1] + inv[7] * dirs[eye + 2];
            float z = inv[2] * dirs[eye] + inv[5] * dirs[eye + 1] + inv[8] * dirs[eye + 2];
            float len = (float) Math.sqrt(x * x + y * y + z * z);
            if (len > 1.0e-6f) {
                float invLen = 1.0f / len;
                params[i * 4] = x * invLen;
                params[i * 4 + 1] = y * invLen;
                params[i * 4 + 2] = z * invLen;
            }
            int diffuseBase = 12 + i * 4;
            if (b.immediateState.lightEnabled(i)) {
                params[diffuseBase] = diffuse[eye];
                params[diffuseBase + 1] = diffuse[eye + 1];
                params[diffuseBase + 2] = diffuse[eye + 2];
            }
        }
        params[8] = ambient[0];
        params[9] = ambient[1];
        params[10] = ambient[2];
        return params;
    }

    /** Native material snapshot; no GL query, unit switching or state reconciliation at model replay. */
    float[] facet$envCombineColor() {
        return NativeTextureEnvironment.current().combinedColor();
    }

}
