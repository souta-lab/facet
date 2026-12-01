package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import it.unimi.dsi.fastutil.objects.Object2LongMap;
import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import org.soutalab.facet.harness.HarnessConfig;
import org.soutalab.facet.vulkan.DynamicLightService;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkRenderPassBeginInfo;
import org.lwjgl.vulkan.VkClearValue;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Terrain GPU backend implemented with Vulkan.
 * <p>
 * It consumes the same meshing output, the same per-section metadata, the same culling and batch assembly and the
 * same render lists as the OpenGL backend; only the GPU resources and the draw calls differ. Renders into the
 * game's framebuffer through {@link GllessFrameTarget}, which owns the colour and depth images outright.
 * <p>
 * Runs on the client/render thread with a current GL context, like the OpenGL backend it replaces.
 */
/**
 * The Lane 2 immediate-recording funnel: the backend's second seat after the S3-b E7 split.
 * Everything the monolith recorded - immediate groups, windows, chain pairs, the pack terrain
 * handoff, texture mirrors and the batcher - lives here, reached from the frame coordinator
 * for frame state and from the thin backend adapter for the installed surface.
 */
public final class Lane2ImmediateRecorder {

    final VulkanContext context;
    final FrameCoordinator frame;
    final BackendDiagnostics reports;
    PresentSwapchain presentSwapchain;
    VulkanBackendAdapter owner;

    /**
     * The render pass of the window currently recording, 0 between passes. The masked clear
     * form (a partial-{@code glColorMask} clear) builds its pipeline against the pass its draw
     * must be compatible with, and the queued-clear replay runs deep inside the group loop,
     * far from the {@code vkCmdBeginRenderPass} that chose the pass - so the begin site
     * publishes it here and both pass-end sites clear it.
     */
    long openPassRenderPass;

    /** The masked clear form's pipelines, created on first use; see {@link MaskedClearDraw}. */
    private MaskedClearDraw maskedClearDraw;

    /** {@return the masked clear form for this recorder's context}, creating it on first use. */
    MaskedClearDraw facet$maskedClearDraw() {
        if (this.maskedClearDraw == null) {
            this.maskedClearDraw = new MaskedClearDraw(this.context);
        }
        return this.maskedClearDraw;
    }

    Lane2ImmediateRecorder(VulkanContext context, FrameCoordinator frame, BackendDiagnostics reports) {
        this.context = context;
        this.frame = frame;
        this.reports = reports;
    }


    /**
     * Bytes per dynamic uniform block. Mirrors {@code FacetSolidUniforms} in
     * {@code facet-vulkan/src/main/shaders/terrain_solid.vert}: region offset, fog colour and parameters,
     * material flags and the (currently unused) chunk fade parameters.
     */
    static final int UNIFORM_BYTES = 80;

    FrameImageTarget frameTarget;

    /** The render-pass variant cache extracted from this class (monolith split Phase A2); see {@link Lane2RenderPassCache}. */
    final Lane2RenderPassCache renderPassCache = new Lane2RenderPassCache(this);

    /** The GL-state forwarding surface extracted from this class (monolith split Phase A3); see {@link Lane2GlStateForwarder}. */
    final Lane2GlStateForwarder glStateForwarder = new Lane2GlStateForwarder(this);

    /** The texture-mirror coordinator extracted from this class (monolith split Phase A4); see {@link Lane2TextureMirrorCoordinator}. */
    final Lane2TextureMirrorCoordinator textureMirrorCoordinator = new Lane2TextureMirrorCoordinator(this);

    /** The offscreen-FBO router extracted from this class (monolith split Phase B1); see {@link Lane2OffscreenFboRouter}. */
    final Lane2OffscreenFboRouter offscreenFboRouter = new Lane2OffscreenFboRouter(this);

    /** The clear coordinator extracted from this class (monolith split Phase B2); see {@link Lane2ClearCoordinator}. */
    final Lane2ClearCoordinator clearCoordinator = new Lane2ClearCoordinator(this);

    /** The pack capture bridge extracted from this class (monolith split Phase B3); see {@link Lane2PackCaptureBridge}. */
    final Lane2PackCaptureBridge packCaptureBridge = new Lane2PackCaptureBridge(this);

    /**
     * glClear attribution, counted where the request is read: {@code gameClearsLatchedForFrame} were issued while the
     * game's own main framebuffer was bound (they clear the delivered image), {@code gameClearsRoutedToPairs} while
     * one of its other framebuffers was (their pair carries them, exactly as it did before this latch existed, and the
     * frame image must not see them). Both are reported by {@code takeTimingSummary}, and the first few are printed as
     * {@code FACET_CLEAR_LATCH} lines with the values they carried. The game-clear census counters stay on the host
     * because the backend diagnostics line reads them (monolith split Phase B2).
     */
    int gameClearsRoutedToPairs;

    /** Queued-clears bookkeeping: attached to a group, latched for pass-begin, replayed inside a pass. */
    int gameClearsQueued;

    int gameClearsLatchedForPairs;

    long gameClearsAppliedInPass;

    /** Clears submitted as a one-off command buffer after the ordering flush already sent the draws (fixture clear-order). */
    int gameClearsSubmittedStandalone;

    /** Clears applied as vkCmdClearAttachments inside the target's own open pass (gameClear empty-queue, in-pass arm). */
    int gameClearsInPassArm;

    long uiRenderPass() {
        return this.renderPassCache.uiRenderPass();
    }

    long chainPairRenderPass() {
        return this.renderPassCache.chainPairRenderPass();
    }

    long chainPairRenderPass(int colorAttachments) {
        return this.renderPassCache.chainPairRenderPass(colorAttachments);
    }

    static long facet$chainPassKey(int colorCount, int vkFormat) {
        return Lane2RenderPassCache.facet$chainPassKey(colorCount, vkFormat);
    }

    long chainPairRenderPass(TargetFormatClass formatClass) {
        return this.renderPassCache.chainPairRenderPass(formatClass);
    }

    long chainPairRenderPass(int colorAttachments, TargetFormatClass formatClass) {
        return this.renderPassCache.chainPairRenderPass(colorAttachments, formatClass);
    }

    long chainPairVariantPass(int colorAttachments, TargetFormatClass formatClass) {
        return this.renderPassCache.chainPairVariantPass(colorAttachments, formatClass);
    }

    long frameVariantRenderPass(int colorAttachments, TargetFormatClass formatClass) {
        return this.renderPassCache.frameVariantRenderPass(colorAttachments, formatClass);
    }

    long formatClassPipelinePass(TargetFormatClass formatClass) {
        return this.renderPassCache.formatClassPipelinePass(formatClass);
    }

    boolean isChainPairRenderPass(long renderPass) {
        return this.renderPassCache.isChainPairRenderPass(renderPass);
    }

    int chainPairRenderPassColorCount(long renderPass) {
        return this.renderPassCache.chainPairRenderPassColorCount(renderPass);
    }

    boolean facet$passAttachesImage(long image) {
        return this.renderPassCache.facet$passAttachesImage(image);
    }


    /**
     * {@return the frame's own format class} (Stage 1 BGRA ignition, QUEUE 404 rule R1 revised): the class
     * the live frame target was allocated in, which is what the pin sites mean by "the frame's class". With
     * no target yet, the context's decision answers - the same value the target will be created in, because
     * target creation is what notes the decision final.
     */
    TargetFormatClass facet$frameFormatClass() {
        FrameImageTarget target = this.frameTarget;
        if (target instanceof GllessFrameTarget glless) {
            return glless.frameFormatClass();
        }
        return this.context.facet$frameFormatClass();
    }


    /** Creates (once) and returns the discard-depth variant chain pass for a non-default (count, class). */


    /** Creates (once) and returns a load/store-depth multi-target render pass for shader-pack terrain passes. */


    /** {@return whether a render pass is one of the chain-pair passes} (any colour count, any format class). */


    /**
     * A chain pair's depth is always discarded: a mod's own framebuffer draws through the chain-pair pass, never
     * through the frame pass again loading and storing the pair's depth. Pinned on: the switch was the A/B for
     * the picture, because the only thing that could say whether discarding the depth kept the picture was the
     * same-pose comparison, and that comparison adopted the discard side.
     */
    static final boolean CHAIN_PAIR_DISCARD_DEPTH = true;


    /**
     * {@code -Dfacet.vulkan.targetFormatClass=RGBA16_FLOAT} forces every chain pair's format class
     * (QUEUE 404, rule R8), so a leg can walk the non-default path whether or not the fixture's mods ask for
     * it. The default ({@code default}) lets the GL request decide. The main identity and identity 0 are
     * never forced (rule R1). An unrecognised or depth name is ignored, not fatal: a mistyped A/B arm must
     * not take the renderer down, and the census (QUEUE 405) is where the effective class is reported.
     * The force lands at the registration junction for raw pairs ({@link #facet$resolvePairFormat}) and
     * at the off-target window path for pairs no junction resolves ({@link #facet$pairClassForWindow} -
     * a ShaderGroup group pair, whose class the post chain's generation trace reports instead, QUEUE 395).
     */
    static final TargetFormatClass FORCED_TARGET_FORMAT_CLASS = facet$parseForcedTargetFormatClass(
            System.getProperty("facet.vulkan.targetFormatClass", "default"));


    /** {@return the class a {@code facet.vulkan.targetFormatClass} value names}, or null for no forcing. */
    static TargetFormatClass facet$parseForcedTargetFormatClass(String propertyValue) {
        if (propertyValue == null) {
            return null;
        }
        String name = propertyValue.trim();
        if (name.isEmpty() || name.equalsIgnoreCase("default")) {
            return null;
        }
        for (TargetFormatClass candidate : TargetFormatClass.values()) {
            if (!candidate.isDepth() && candidate.name().equalsIgnoreCase(name)) {
                return candidate;
            }
        }
        return null;
    }


    /** Host-side state bracket for pack terrain executions; see {@link PackStageStateGuard}. */
    final PackStageStateGuard packStageStateGuard = new PackStageStateGuard();

    static final boolean PACK_TERRAIN_PROGRAMS =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.packTerrainPrograms", "true"));

    /**
     * The item 328 rebuild discipline, applied to the pack route's shadow stage (shadow-diff-1): when on,
     * a shadow-stage batch rebuild that the frame's {@link TerrainFrameBudget} allowance does not cover is
     * deferred and the stored batch is drawn as-is (last-good reuse), instead of the pack route's usual
     * unconditional retire-and-rebuild. Off by default - the pack route then behaves exactly as before,
     * and the budget is never consulted or noted from this path.
     */
    static final boolean PACK_SHADOW_REBUILD_BUDGET =
            DebugProps.bool("facet.vulkan.packShadowRebuildBudget");

    /**
     * The Angelica (Iris) shadow result-cache shape, applied to the pack route's shadow stage
     * (alpha-shadow-cache-form; supersedes the alpha-shadow-interval record-skipping shape as the
     * replacement candidate): when on via {@code -Dfacet.vulkan.packShadowCache}, a recorded shadow
     * stage's terrain result - the chain pair's colour slots plus its depth - is blit-copied into a
     * dedicated snapshot chain pair ({@code ShadowRenderTargets.captureTerrainSnapshot} in the Angelica
     * reference). A later shadow stage whose gate passes restores the snapshot into the live pair with
     * the reverse copies ({@code restoreTerrainSnapshot}) and returns without recording terrain, so the
     * presentation of the capture instant is held explicitly in the snapshot images and re-presented -
     * unlike the interval shape, which simply left the live pair unsampled-over and let any other writer
     * of the pair disturb the "cached" map. The redraw gate is Angelica's pair of conditions: the sun's
     * rotation since the capture reaching {@code 0.03} degrees (the {@code ShadowGraphGate} threshold,
     * scaled by elevation) or the snapshot's age exceeding 250 ms (at most four terrain redraws a
     * second), plus the caster-set condition from the same relay list: the shadow camera having moved
     * a block or more since the capture (a new shadow list's worth of casters). Entity and other non-terrain casters are never part of the snapshot: they are recorded by
     * their own paths after the terrain stage, fresh every frame, over the restored terrain map. Off by
     * default - the state below is then never touched and the stage records exactly as before.
     */
    static final boolean PACK_SHADOW_CACHE =
            DebugProps.bool("facet.vulkan.packShadowCache");

    /** Angelica's snapshot age cap: a snapshot older than this is never restored (250 ms). */
    static final long PACK_SHADOW_CACHE_MAX_AGE_NANOS = 250_000_000L;

    /** Angelica's ShadowGraphGate base threshold: sun rotation, in degrees, that forces a redraw. */
    static final double PACK_SHADOW_CACHE_SUN_THRESHOLD_DEGREES = 0.03;

    /** Whether the snapshot pair currently holds a captured terrain result. */
    boolean packShadowCacheValid;

    /** Draw identity / snapshot identity / extent / colour count of the captured result. */
    long packShadowCacheIdentity;

    long packShadowCacheSnapshotIdentity;

    int packShadowCacheWidth;

    int packShadowCacheHeight;

    int packShadowCacheColors;

    /** Sun direction at the capture (unit vector, world space as read from the shadow model-view). */
    final float[] packShadowCacheSunDirection = new float[3];

    /** Shadow camera position at the capture (the shadow model-view's translation components). */
    final float[] packShadowCacheCameraPosition = new float[3];

    /** {@code System.nanoTime()} of the capture; the 250 ms age cap is measured against it. */
    long packShadowCacheCaptureNanos;

    long packShadowCacheCaptured;

    long packShadowCacheRestored;


    /**
     * {@return the dedicated snapshot chain-pair identity for a shadow draw identity}: a bijective mix
     * (xor with a constant, then multiply by an odd constant), so distinct draw identities keep distinct
     * snapshots, and the one fixed point of the mix is folded away so a snapshot never equals its OWN
     * draw identity. It does NOT keep snapshots disjoint from other draws' real identities: the mix's
     * image is the whole long space, so some draw's snapshot can equal another target's real identity.
     * Nothing calls this yet - the cache shape below is unwired - and wiring it requires forcing the
     * snapshot identity into a range real identities cannot occupy (or namespacing it in the registry)
     * first; the fold alone is not that guarantee. {@code PackShadowSnapshotIdentityTest} pins all three
     * properties, including the alias the fold cannot prevent.
     */
    static long facet$packShadowSnapshotIdentity(long drawIdentity) {
        long snapshot = (drawIdentity ^ 0x5A17CA5E57A70001L) * 0x9E3779B97F4A7C15L;
        return snapshot == drawIdentity ? snapshot ^ 1L : snapshot;
    }


    /**
     * {@return the sun direction implied by a shadow model-view matrix}: the negated third column of
     * its rotation (the world-space direction the shadow camera looks along, which for the shadow stage
     * is the sun's travel direction), normalised. Only changes in this vector are read (the gate's angle
     * and its vertical magnitude for the elevation scale), so a consistent sign convention is all the
     * gate needs.
     */
    static float[] facet$packShadowSunDirection(org.joml.Matrix4fc modelView) {
        float x = -modelView.m20();
        float y = -modelView.m21();
        float z = -modelView.m22();
        float length = (float) Math.sqrt(x * x + y * y + z * z);
        if (!(length > 0.0f) || !Float.isFinite(length)) {
            return new float[]{0.0f, -1.0f, 0.0f};
        }
        return new float[]{x / length, y / length, z / length};
    }


    /** {@return the angle between two unit sun directions, in degrees}. */
    static double facet$packShadowSunAngleDegrees(float[] a, float[] b) {
        double dot = a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
        dot = Math.max(-1.0, Math.min(1.0, dot));
        return Math.toDegrees(Math.acos(dot));
    }


    /**
     * {@return Angelica's elevation-scaled gate threshold, in degrees}: the base 0.03 degrees divided
     * by {@code max(0.5, sin^2(elevation))} of the captured sun - near the horizon the scale floor of
     * 0.5 doubles the threshold, suppressing the oversensitivity a raw angular gate has when the sun is
     * low and its azimuth swings fast (ShadowGraphGate's {@code deltaForElevation}).
     */
    static double facet$packShadowSunThresholdDegrees(float[] sunDirection) {
        double sinElevation = Math.min(1.0, Math.abs(sunDirection[1]));
        double scale = Math.max(0.5, sinElevation * sinElevation);
        return PACK_SHADOW_CACHE_SUN_THRESHOLD_DEGREES / scale;
    }


    /** {@return the shadow camera position read from a shadow model-view's translation}. */
    static float[] facet$packShadowCameraPosition(org.joml.Matrix4fc modelView) {
        return new float[]{modelView.m30(), modelView.m31(), modelView.m32()};
    }


    /**
     * {@return whether a pack shadow stage must record terrain instead of restoring the snapshot}:
     * always when no snapshot is valid or the target changed, otherwise only when the snapshot aged
     * past 250 ms, the sun rotated at least the elevation-scaled threshold since the capture, or the
     * shadow camera moved at least one block - the caster-set change Angelica's relay conditions
     * name as "a new shadow list arrived": a snapshot holds the casters of the volume it was captured
     * in, and a camera that left that volume by a block would present another volume's shadows.
     */
    static boolean facet$packShadowCacheDue(boolean valid, boolean targetChanged, long ageNanos,
                                              double sunAngleDegrees, double sunThresholdDegrees,
                                              boolean cameraMoved) {
        if (!valid || targetChanged) {
            return true;
        }
        return ageNanos > PACK_SHADOW_CACHE_MAX_AGE_NANOS || sunAngleDegrees >= sunThresholdDegrees
                || cameraMoved;
    }

    int packTerrainDrawnLogs;

    int packTerrainRefusedLogs;

    int packTerrainHandoffLogs;

    /** Package-private (not private) so BackendDiagnostics can carry it into FACET_VERIFY (DP-36). */
    long packTerrainSkippedRegions;

    /**
     * Every pack terrain refusal, counted at the report seat (drawpath audit DP-36):
     * unlike {@link #packTerrainRefusedLogs}, which caps the printed lines at 24, this
     * total is unbounded and is what {@code FACET_VERIFY} carries, so a leg can gate
     * on refusals it never saw printed.
     */
    long packTerrainRefused;


    /**
     * {@return the pipeline cache key for a batch offered under {@code classOrdinal}}: the state key with the
     * format class folded in (QUEUE 404, S4). Pure and static so the fold is pinned without a device.
     * <p>
     * The default class (ordinal 0) is the identity - the key's value does not change, so every cache that
     * compares keys (the pipeline caches, {@code prepareCache}'s entry key) hits exactly as before (rule R6).
     * A non-default class folds below {@link #TOPOLOGY_KEY_BITS}: the bits are saved, the fold runs with them clear,
     * and they are restored afterwards, so the fold can neither set a topology flag on a batch that lacks it nor
     * clear one a batch carries - the measured failure the line bit exists to prevent.
     */
    static long facet$pipelineKey(long stateKey, int classOrdinal) {
        if (classOrdinal == 0) {
            return stateKey;
        }
        long flag = stateKey & TOPOLOGY_KEY_BITS;
        long mixed = ((stateKey & ~TOPOLOGY_KEY_BITS) * 31L + classOrdinal) & ~TOPOLOGY_KEY_BITS;
        return mixed | flag;
    }


    /**
     * {@return the pipeline cache key with the target's colour count folded in}: the count beside the
     * class, in the same shape as {@link #facet$pipelineKey} - the topology bits saved and restored, the
     * fold below them. A count of one is the identity, so every batch offered for a one-colour target -
     * the whole shipped population before multi-target windows - keeps the very key it always had.
     * The fold is what stops a pipeline built for one colour answering for a target attaching several:
     * the state key alone cannot tell them apart, so without it the family caches below hand the
     * one-colour pipeline to the multi-target window under the same key. Pure and static so the fold
     * is pinned without a device.
     */
    static long facet$pipelineColorKey(long pipelineKey, int colorCount) {
        if (colorCount <= 1) {
            return pipelineKey;
        }
        long flag = pipelineKey & TOPOLOGY_KEY_BITS;
        long mixed = ((pipelineKey & ~TOPOLOGY_KEY_BITS) * 31L + colorCount) & ~TOPOLOGY_KEY_BITS;
        return mixed | flag;
    }


    /**
     * {@return the format class of the pair the current target's batches will be drawn into}: the frame's
     * class for identity 0 and the main identity (rule R1 - {@code RGBA8_UNORM} on a classic surface,
     * {@code BGRA8_UNORM} when the frame followed a BGRA one), the current identity's chain-pair class
     * otherwise. The prepare path reads this because a batch is offered while its target is current - the
     * same fact the state key's window term already relies on.
     */
    TargetFormatClass facet$currentPairFormatClass() {
        long identity = this.targetRegistry.currentIdentity();
        if (identity == 0L || identity == this.targetRegistry.mainIdentity()) {
            return facet$frameFormatClass();
        }
        GllessFrameTarget target = offTargetTarget();
        return target == null ? facet$frameFormatClass() : target.chainPairFormatClass(identity);
    }


    /**
     * Counts one framebuffer bit-count answer against the current target's pair class (QUEUE 405, S6):
     * the stub answers {@code GL_RED_BITS} and its siblings with the delivered frame's 8 bits, and while
     * a non-default pair is the current target that answer describes the frame, not the target being
     * drawn into. The census counts the disagreement; the answer itself is the stub's behaviour and
     * does not change here.
     */
    public void facet$noteTargetFormatBitsAnswer(int pname, int answeredBits) {
        TargetFormatCensus.noteBitsAnswer(pname, answeredBits, facet$currentPairFormatClass());
    }

    int targetWidth;

    int targetHeight;

    /**
     * The colour image the render pass being begun attaches, recorded when the framebuffer is chosen.
     * <p>
     * A published name that stands for this image must NOT be moved to the sampling layout before the pass begins. The
     * pass declares {@code GENERAL} for attachment 0, so the transition to {@code SHADER_READ_ONLY_OPTIMAL} recorded
     * immediately before {@code vkCmdBeginRenderPass} left the image in a layout the pass does not declare - which is
     * exactly {@code VUID-vkCmdBeginRenderPass-initialLayout-00900}, measured as 20 messages per run and about one per
     * frame after the first seconds, on a scene with no post chain. The published names and the attachment are the same
     * image ({@code facet$syncPublishedChainOutput} keeps only the names that stand for the attached pair image), so
     * the sampling-side transition at that site was moving the image the pass was about to attach.
     */
    long passAttachedColorImage;

    /**
     * Every colour image the pass being begun attaches, for a multi-target window (index = slot); null when the
     * pass attaches one colour image, which is what {@link #passAttachedColorImage} alone describes. The
     * sampling-side transition asks {@link #facet$passAttachesColorImage} so a name standing for any slot of
     * the tuple is kept out of the sampling layout exactly as slot 0's name is.
     */
    long[] passAttachedColorImages;

    /**
     * Depth image the pass being begun attaches (shared depth for a routed shadow/depth target), or 0 when the pass
     * uses a private depth image. Checked alongside {@link #passAttachedColorImage} so the sampling-side transition
     * never moves the pass's own depth attachment into {@code SHADER_READ_ONLY_OPTIMAL} right before
     * {@code vkCmdBeginRenderPass} (shadow §3.4 / item 537 wall (c)).
     */
    long passAttachedDepthImage;


    /** {@return whether the pass this window or terrain pass records attaches this image as color or depth}. */


    /** {@return whether the pass this window records attaches this image as one of its colour targets}. */
    boolean facet$passAttachesColorImage(long image) {
        if (image == 0L) {
            return false;
        }
        if (image == this.passAttachedColorImage) {
            return true;
        }
        long[] attached = this.passAttachedColorImages;
        if (attached != null) {
            for (long candidate : attached) {
                if (candidate == image) {
                    return true;
                }
            }
        }
        return false;
    }


    /**
     * The serial of the frame a once-per-frame latch belongs to.
     * <p>
     * Deliberately not {@code frameId}. That counter advances on the world render path, and a GUI screen skips it, so
     * during the main menu or the loading screen it stands still - and every latch keyed on it ("clear the pair once
     * per frame", "answer the next copy from this frame's readback") became once per <em>screen session</em> instead.
     * Measured (round 166, the main menu): the panorama's off-target pair was cleared on the first screen frame and
     * never again, so each present's cube faces were drawn over the previous present's, and the game's per-frame
     * 256x256 copy of that viewport was answered from the first readback (`textureCopiesServed=1953`,
     * `textureCopyReadbacks=1`). Both made the panorama unable to move cleanly.
     * <p>
     * The present serial is the frame notion that holds for a screen as well: a world frame presents exactly once, so
     * the two counters advance together while a world renders, and a screen - which presents without advancing
     * {@code frameId} - advances this one.
     */
    long facet$frameSerial() {
        return this.facet$presentCount;
    }


    /** Passes identity 0 (the window) drew before the game's own framebuffer was adopted, and the bounded log of them. */
    int windowDrawLogs;

    /** Loading-phase windows whose submission was marked as the frame the present may take (see the window close path). */
    int pairClearRefusalLogs;

    /** Clears recorded per pair; the attribution counters are separate and name the pair per identity. */
    int defaultPairClears;

    int chainPairClears;


    static final int GAME_CLEAR_LATCH_LINES =
            Integer.getInteger("facet.clearlatch.lines", 6).intValue();

    String lastOffTargetFailure = "none";

    /**
     * Off-target passes that failed target routing and were redirected into the frame image
     * (the catch in {@code recordImmediateOnlyPass} that sets {@link #lastOffTargetFailure}).
     * The failure text alone could not say how often the redirect happened; the redirect is a
     * silent picture change - the pass draws, into a different image - so it is counted, not
     * only narrated (drawpath audit DP-33). Package-private for the verification summary.
     */
    long offTargetRedirects;

    /**
     * Immediate batches this backend refused at the {@code submitImmediateBatch} entry, counted
     * unconditionally at the one funnel every offer passes through. The per-format refusal map
     * lives in the Forge layer and prints only under diagnostics on a modulo of the offers, so
     * on a default leg no always-readable number said how many offers were refused (drawpath
     * audit DP-01, aggregation side). Package-private for the verification summary.
     */
    long offerRefusals;

    VulkanGlTexture lightmapTexture;

    int atlasGlId = -1;

    int lightmapGlId = -1;

    long atlasRefreshCountdown;

    /**
     * Atlas mirror re-supplies that failed and entered the 400-frame backoff (drawpath
     * audit DP-04): while the atlas is unestablished, every terrain pass skips until the
     * backoff expires, so the number of times the backoff was entered belongs in
     * {@code FACET_VERIFY} rather than only in the record line of the moment.
     */
    long atlasRefreshFailures;

    long lightmapRefreshCountdown;


    /**
     * The OpenGL projection remapped from the OpenGL clip-depth range [-1, 1] to Vulkan's [0, 1]. Without it every
     * fragment below the near plane would clamp to depth 0 and the terrain would fight the depth buffer that
     * OpenGL wrote. Reused instead of allocated per frame.
     */
    final Matrix4f vulkanProjection = new Matrix4f();

    int command0Logged;

    final long[] readbackOffsets = new long[FrameCoordinator.READBACK_SLOTS];

    /** Test-only ({@code -Dfacet.vulkan.worldMatrixCensus=true}): print the world model-view once per run. */
    static final boolean WORLD_MATRIX_CENSUS =
            DebugProps.bool("facet.vulkan.worldMatrixCensus");

    boolean worldMatrixCensusDone;


    /**
     * {@code -Dfacet.vulkan.skyCensus=true}: one line per frame whose count of sky-sized {@code POSITION} batches
     * changed, with the first one's colour, fog and first vertex.
     * <p>
     * The sky band measured in round 29 differs between two consecutive frames of a still camera: one frame carries the
     * fog ramp from the sky colour to the fog colour, the next is the fog colour everywhere - which is also the clear
     * colour, so "the dome was not drawn" and "the dome was drawn fully fogged" look identical in the picture. The dome
     * is a 13x13 grid of quads (676 vertices, {@code RenderGlobal.renderSky}) and the horizon plane is the same size, so
     * a per-frame count of batches in that size band, with the state each was offered under, is what tells those two
     * apart without a second guess.
     */
    static final boolean SKY_CENSUS = DebugProps.bool("facet.vulkan.skyCensus");

    /**
     * {@code -Dfacet.vulkan.skyPoison=true}: draws the sky plane's group in magenta.
     * <p>
     * The plane is offered, closed and drawn every frame with the same matrices, fog and colour, and the picture still
     * differs between two consecutive frames. A colour the scene never contains separates the two remaining shapes:
     * magenta in both frames means the plane reaches the image and the difference is in its shading; magenta in one
     * frame only means the draw is issued but its pixels are not there.
     */
    static final boolean SKY_POISON = DebugProps.bool("facet.vulkan.skyPoison");

    /**
     * {@code -Dfacet.vulkan.skyNoFog=true}: draws the sky plane's group with the fog selector cleared.
     * <p>
     * The poison above cannot separate "the plane's pixels are missing" from "the plane is drawn fully fogged", because
     * a fully fogged plane is the fog colour whatever its own colour is. Clearing the selector can: an unfogged plane
     * is the sky colour, so a frame that stays the fog colour is a frame whose plane never reached the image.
     */
    static final boolean SKY_NO_FOG = DebugProps.bool("facet.vulkan.skyNoFog");

    /**
     * {@code -Dfacet.vulkan.skyNoDepth=true}: draws the sky plane's group with the depth test off.
     * <p>
     * The plane is offered, closed and drawn every frame, and the picture says its pixels reach the image only in some
     * frames. The depth test is the one input that can remove a draw whose command was issued: the plane is the first
     * draw of the frame, so anything left in the depth attachment is in front of it. This switch answers whether that
     * is what happens, without changing anything else about the draw.
     */
    static final boolean SKY_NO_DEPTH = DebugProps.bool("facet.vulkan.skyNoDepth");

    /**
     * {@code -Dfacet.debug.lineNoDepth=true}: draws the selection outline's strip with the depth test off.
     * <p>
     * The strip this renderer receives is byte-identical to vanilla's (the line-stream dump read all 48 batches of a
     * leg back with the static reconstruction, alpha column included), and the static reading cleared the depth side
     * item by item - yet real GL does not show the strip's fade-out diagonal across the targeted face and this
     * renderer does. What the static reading cannot settle is the <em>effective</em> depth value the segment's
     * fragments meet here, and this switch is that A/B: the same scene drawn once with the strip's depth test as
     * offered and once with it removed. If the diagonal's visibility is depth's doing, removing the test changes how
     * it shows; if it does not change, the difference lives in the GL stack's own line rasterisation. The edit is
     * deliberately narrow - the {@code POSITION_COLOR} line strip of eighteen vertices is the only batch the
     * selection outline arrives as, so nothing else in the frame moves.
     */
    static final boolean LINE_NO_DEPTH = DebugProps.bool("facet.debug.lineNoDepth");

    /**
     * Whether a batch is the selection outline's strip: the one population {@link #LINE_NO_DEPTH} edits.
     * Extracted so the gate's shape can be asserted without a device.
     */
    static boolean facet$lineNoDepthTarget(int formatId, int drawMode, int vertexCount) {
        return formatId == VulkanImmediateFormats.POSITION_COLOR
                && drawMode == org.lwjgl.opengl.GL11.GL_LINE_STRIP
                && vertexCount == 18;
    }

    static final int SKY_CENSUS_LIMIT =
            Integer.getInteger("facet.vulkan.skyCensusLines", 200).intValue();

    final SelectionMatrixDump selectionMatrixDump = SelectionMatrixDump.enabled()
            ? new SelectionMatrixDump(true, System.out::println) : null;

    int skyCensusBatches;


    String skyCensusFirst = "none";


    /**
     * The sky group as it was actually drawn, printed once per distinct state.
     * <p>
     * The offer census above answered "is the plane offered every frame" (yes) and left the frame-to-frame difference
     * downstream of the offer. This half answers the two questions the offer cannot: what matrices the group that holds
     * the plane was closed with, and whether that group reached a draw at all. A group whose model view is not the
     * camera is drawn somewhere else entirely, which looks exactly like a missing plane in the picture - and the clear
     * colour is the fog colour, so "not drawn" and "drawn fully fogged" are the same pixels.
     */
    static final int SKY_GROUP_LIMIT =
            Integer.getInteger("facet.vulkan.skyGroupLines", 80).intValue();

    String skyGroupStateThisFrame;


    /**
     * The sunset glow fan: {@code POSITION_COLOR}, 18 vertices, {@code GL_TRIANGLE_FAN}, drawn by
     * {@code RenderGlobal.renderSky} at {@code RenderGlobal:1383}. It is the other candidate for the sky band - a radial
     * gradient about the zenith - so the census counts it beside the plane rather than assuming which one the band is.
     */
    int skyFanBatches;

    String skyFanFirst = "none";


    /**
     * {@code -Dfacet.vulkan.skyFrameProbe=<n>}: for the frames from n on (bounded), read the frame image's sky band at
     * the frame boundary and print it beside the number of sky draws the frame issued.
     * <p>
     * The offer census says the plane is offered every frame, the group census says it is drawn every frame, and the
     * picture says its pixels are in one frame of a pair and not in the next. Those three can only all be true if the
     * loss is downstream of the draw, and the two candidates are the frame image and the present. This probe reads the
     * frame image itself, so the frame whose picture is flat is named: a flat frame image means the draw's pixels never
     * reached the image the present blits, and a gradient frame image beside a flat presented frame means the blit or
     * the present is where they went.
     * <p>
     * The band is the picture's top rows, which are the image's last rows: the frame image is in GL texture order (row 0
     * is the picture's bottom), the same order {@code readImageRectangle} returns.
     */
    static final long SKY_FRAME_PROBE = Long.getLong("facet.vulkan.skyFrameProbe", -1L).longValue();

    static final int SKY_FRAME_PROBE_LIMIT =
            Integer.getInteger("facet.vulkan.skyFrameProbeLimit", 24).intValue();


    /** Sky draws issued in the frame that is running; the probe prints it for the frame that just ended. */
    int skyDrawsThisFrame;

    /**
     * The same band read from the frame image immediately before the present blits it.
     * <p>
     * The boundary probe reads the image the frame left behind; this one reads it in the present that serves it. The two
     * together separate "the frame image never held the sky" from "it held it and the blit or the present lost it", which
     * is the only remaining pair of shapes for a draw that is issued, counted and absent from the picture.
     */
    int skyPresentProbeLines;

    /** Lines of the per-draw probe, bounded like the other two. */


    long activeImmediateTarget;

    /**
     * When and against which frame-target generation a queued group was built.
     * <p>
     * The five stages - queued, recorded, submitted, completed, retired - live in separate lists and counters, but a group
     * carried no record of the frame or the target it belonged to, so a group that outlived a frame-target recreation could
     * still be drawn with a pipeline and render pass built for a target that no longer exists. The stamp is that record, and
     * drawPendingImmediate refuses to draw a group whose target generation has been superseded.
     * <p>
     * The texture generation is deliberately not part of it: a group's vertices do not become invalid when a texture is
     * re-uploaded, and dropping the draw would lose geometry. Only the target identity decides.
     */
    // GroupStamp, PreparedImmediate and the typed group they ride in live in ImmediateGroup.java - the named form of
    // the Object[] every group used to be.

    /**
     * The target/alias/layout/clear census, whose ownership moved to {@link RenderTargetRegistry} in refactoring plan
     * R5. The generation it keeps is the single counter the immediate groups' stamps also read, so a group's staleness
     * check and a target replacement cannot disagree.
     */
    final RenderTargetRegistry targetRegistry = new RenderTargetRegistry();

    /**
     * GLSM stage 2 (glsm-stage2-design.md §3.1): the frame-target state machine. S2-2 moved
     * the clear issue/application state into its ClearState behind the stage-2 flag; stage 5
     * stage 7 removed the flag and the legacy owners (the registry's latch and ownership
     * rule, {@code GllessFrameTarget}'s latch fields, this class's carried-reservation
     * fields), so every clear site below reads this owner only.
     */
    final GlsmFrameState glsmFrameState = new GlsmFrameState();

    /**
     * Bumped when a world's resources are released, so a queued group from the previous world can never be drawn.
     * <p>
     * The window-owned backend outlives a world: on a quit to the title screen the world renderer detaches and
     * {@link #facet$releaseWorldResources()} frees the model meshes that captured model groups borrow their meshes
     * from. A group still in the queue at that moment would otherwise be drawn against a released buffer - the audit's
     * B10 gap. Groups carry the epoch they were accepted in; the draw side retires a stale one instead of dereferencing
     * it, and the teardown drops the queue rather than leaving it for the next world.
     */
    int worldEpoch;

    /** Groups retired by the one drain that has no later one: the backend's own last teardown. */
    long offTargetRecordedBatches, offTargetCompletedBatches;

    /**
     * Recordings unwound by the double window-flush failure path, so "the abandon also reset the command state"
     * is a number in the log rather than a claim about the code. A non-zero value beside
     * {@code orderingFlushFailures=0} is the fix working; a non-zero value beside a non-zero
     * {@code orderingFlushFailures} would say the unwind is not the whole story.
     */
    long abandonedWindowRecordings;


    /** {@return recordings unwound by the double window-flush failure path}. */
    public long abandonedWindowRecordings() {
        return this.abandonedWindowRecordings;
    }

    int currentGroupBatches;

    int[] currentGroupViewportValues;

    /** The lighting generation the open group was created under; see {@code Lane2ImmediateState.lightGeneration()}. */
    long currentGroupLightGeneration;

    /** The verification line's output contract, whose ownership moved to {@link BackendReport} in plan R1c. */
    final BackendReport report = new BackendReport();


    /** Presents seen, so the summary has a trigger on a path that runs while a GUI screen is open. */
    int facet$presentCount;


    /**
     * Groups that closed into a scissor they did not open under: the group opened with the scissor disabled
     * and the game enabled it before the close.
     * <p>
     * Counted in {@code scissorLateCapturedGroups}, separately from {@code scissorCapturedGroups} (the
     * ordinary open-time capture reaching the draw), so the two moments stay distinguishable. BH-09 used to
     * apply the live rectangle to such a group at close; since the 2026-11-29 removal the count is kept as
     * an instrument and the application is gone - the group's clip is its open-time capture, always.
     */
    PreparedImmediate currentPreparedImmediate;


    /** [accept, record, submit, fence-complete, pending, invalid, off-accept, off-record, off-complete]. */
    public long[] immediateExecutionCounters() {
        long pending = this.currentGroupUsed ? this.currentGroupBatches : 0;
        for (ImmediateGroup group : this.immediateGroups) pending += group.batches;
        return new long[] {this.immediateStatistics.immediateTaken(), this.immediateStatistics.immediateRecordedBatches(), this.immediateStatistics.immediateSubmittedBatches(),
                this.immediateStatistics.immediateCompletedBatches(), pending, this.immediateStatistics.invalidImmediateRecords(), this.acceptedForOtherTargets,
                this.offTargetRecordedBatches, this.offTargetCompletedBatches, this.immediateStatistics.immediateRetryCount()};
    }

    boolean windowOpen;

    int renderCalls;

    boolean swapchainProbeDone;

    VulkanSwapchain swapchain;


    /**
     * Consecutive refused swapchain creations, latched for the escalation the swap point polls through
     * {@link #facet$swapchainCreationFailure()}: a creation refusal is fail-closed with its reasons, but
     * on its own it only ever produced another skipped present, so a surface that refuses forever held the
     * game on a black window for the whole session. The record and the reset live in
     * {@link #ensureSwapchain()}, at the creation itself; the report and the throw live in the mixin,
     * because the present hook's catch would swallow a throw from here and this module cannot call
     * {@code displayCrashReport}.
     */
    final SwapchainCreationEscalation swapchainCreationEscalation = new SwapchainCreationEscalation();


    /** Passes a single frame can have; used to reserve uniform blocks before recording. */
    static final int MAX_UNIFORM_PASSES = 6;

    static final String[] GROUP_MARK_LABELS = new String[VulkanImmediateFormats.COUNT];

    static {
        for (int f = 0; f < GROUP_MARK_LABELS.length; f++) {
            GROUP_MARK_LABELS[f] = "g" + f;
        }
    }

    /**
     * The window slots: one pair per immediate window of the frame, up to {@link #WINDOW_SLOTS}. The single reserved
     * pair before this measured only whichever window ran last (about one in ten), so the integrated GPU's frame
     * outside the terrain passes - 1.6 of 2.3 ms on the UHD 630 - could not be attributed.
     */
    static final int WINDOW_SLOT_BASE = 16;

    static final int WINDOW_SLOTS = 12;

    final long[] windowTimestampTargets = new long[WINDOW_SLOTS];

    final java.util.Map<String, long[]> statisticsTotals =
            new Reference2ObjectOpenHashMap<>();

    int timestampSlots;


    /** The world-lifetime half of the Lane 1 residency: every section goes, the device stays. */
    void facet$releaseLane1World() {
        if (this.owner.lane1 != null) {
            this.owner.lane1.clearWorld();
        }
        this.owner.lane1PreparedFrame = -1L;
        this.owner.lane1CullDispatchedFrame = -1L;
    }


    /**
     * The batch factory this backend installs. Held as one instance per backend so {@link #uninstall()} can tell
     * "the factory currently installed is mine" from "a newer backend has installed its own since" - a fresh
     * {@code VulkanMultiDrawBatch::new} per call would defeat the comparison (BH10-13).
     */


    /** Human-readable state for logs and debug overlays; never null. */
    public String describe() {
        StringBuilder builder = new StringBuilder("vulkan");
        builder.append(" [").append(this.context.deviceName()).append(']');
        builder.append(" regions=").append(this.owner.lane1 == null ? 0 : this.owner.lane1.sectionCount());
        builder.append(" draws=").append(this.terrainStatistics.lastDrawCommands());
        builder.append(" sections=").append(this.terrainStatistics.lastSectionsDrawn());
        if (this.frameTarget != null) {
            builder.append(" target=").append(this.targetWidth).append('x').append(this.targetHeight);
        }
        for (String diagnostic : this.reports.lines()) {
            builder.append(" | ").append(diagnostic);
        }
        return builder.toString();
    }


    // ---------------------------------------------------------------- immediate-mode drawing (Forge API swap)

    /** The state the GlStateManager Mixin mirrors into; the draw entry turns it into a pipeline key. */
    final NativeRasterState rasterState = NativeRasterState.current();

    final Lane2ImmediateState immediateState = org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().immediate();


    /**
     * The mean colour of a small rectangle of an image, as {@code (r,g,b)}, read back through the copy path.
     * <p>
     * A patch rather than the whole frame: the question is only whether a region holds the game's picture or a flat
     * field, and 64x64 answers it at a cost a per-window trace can pay. The rectangle is the one the splash's logo
     * occupies, so a flat white patch is "no logo" and a dark patch is "logo".
     */
    String facet$patchMean(long image, int x, int y, int size) {
        if (image == 0L) {
            return "none";
        }
        int[] pixels = this.owner.facet$readImageRectangle(image, x, y, size, size);
        if (pixels == null || pixels.length < size * size) {
            return "unreadable";
        }
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        for (int index = 0; index < size * size; index++) {
            int value = pixels[index];
            red += (value >> 16) & 0xFF;
            green += (value >> 8) & 0xFF;
            blue += value & 0xFF;
        }
        long count = (long) size * size;
        return "(" + (red / count) + "," + (green / count) + "," + (blue / count) + ")";
    }


    /**
     * {@return a live chain pair's colour image handle}, preferring the current target's pair, or 0 when this is not
     * the GL-less target or no pair exists. The probes that call this are one-shot diagnostics on the splash's own
     * pair; with per-identity pairs the "the chain pair" question needs an identity, and the current one is the pair
     * the current pass would attach.
     */
    long facet$livePairImage() {
        GllessFrameTarget live = this.offTargetTarget();
        if (live == null) {
            return 0L;
        }
        long current = this.targetRegistry.currentIdentity();
        if (live.chainPairExists(current)) {
            return live.chainPairColorImage(current);
        }
        for (Long identity : live.chainPairIdentities()) {
            long image = live.chainPairColorImage(identity.longValue());
            if (image != 0L) {
                return image;
            }
        }
        return 0L;
    }


    /** {@return the same identity's live colour view}, following {@link #facet$livePairImage}'s pick. */
    long facet$livePairView() {
        GllessFrameTarget live = this.offTargetTarget();
        if (live == null) {
            return 0L;
        }
        long current = this.targetRegistry.currentIdentity();
        if (live.chainPairExists(current)) {
            return live.chainPairColorView(current);
        }
        for (Long identity : live.chainPairIdentities()) {
            long view = live.chainPairColorView(identity.longValue());
            if (view != 0L) {
                return view;
            }
        }
        return 0L;
    }


    /** Writes every chain pair at its own extent; see {@code Lane2ImmediateRecorder.DUMP_PAIRS_AT_PRESENT}. */
    void dumpChainPairs(String stage) {
        GllessFrameTarget glless = this.offTargetTarget();
        if (glless == null) {
            return;
        }
        for (Long chainId : new java.util.ArrayList<Long>(glless.chainPairIdentities())) {
            long image = glless.chainPairColorImage(chainId.longValue());
            long[] extent = glless.chainPairExtent(chainId.longValue());
            if (image == 0L || extent == null) {
                continue;
            }
            this.owner.facet$dumpOwnedImage("pair-0x" + Long.toHexString(chainId.longValue()), image,
                    "facet-" + stage + ".png", "identity=0x" + Long.toHexString(chainId.longValue())
                            + " extent=" + extent[0] + "x" + extent[1], (int) extent[0], (int) extent[1]);
        }
    }


    /** Framebuffer hint/probe failures the FramebufferMixin boundary swallowed (drawpath audit DP-34). */
    long framebufferHintFailures;


    /**
     * Counts a framebuffer hint/probe failure (DP-34). The FramebufferMixin seats are deliberately
     * unbreakable - a bind-size hint or a GL-error probe must never stop the frame - but swallowing
     * them silently made a persistently failing hint indistinguishable from a working one. Counted
     * always, printed for the first few with the seat's name, and read by the verify line as
     * {@code framebufferHintFailures}.
     */
    public void facet$noteFramebufferHintFailure(String seat, Throwable error) {
        this.framebufferHintFailures++;
        if (this.framebufferHintFailures <= 3) {
            System.out.println("[Facet] FACET_FRAMEBUFFER_HINT_FAILED seat=" + seat
                    + " failures=" + this.framebufferHintFailures + " error=" + describe(error));
        }
    }


    /** Vanilla's framebuffer composites (framebufferRenderExt), drawn as native operations. */
    final NativeFramebufferCompositor framebufferCompositor = new NativeFramebufferCompositor(this);


    /** Native replay of compiled model display lists: the per-group mesh path and the instanced runs. */
    final ModelReplay modelReplay = new ModelReplay(this);

    {
        // Eye planes are fixed under the model view at the glTexGen call, which is this mirror's.
        NativeTexGen.current().bindMatrices(this.immediateState);
    }

    String immediateLastRefusal = "unrecorded";

    /**
     * The typed form of the most recent refusal's kind, beside its text: {@code true} only when the
     * refusal that set {@link #immediateLastRefusal} was the custom-program shutter (a guest program
     * bound - Lane 3's work, refused before anything was appended). Reset with the text at every
     * offer's entry in {@code submitGeometryBatch}; set only in
     * {@link #facet$recordCustomProgramRefusal}. The one branching reader is the retained draw
     * entry (DP-02's exit in {@code FacetNativeDraw}), which must not pattern-match the reason
     * text to decide whether the Lane 3 excursion may take the draw.
     */
    boolean lastRefusalCustomProgram;

    /**
     * The shape the unrecorded marker stands for, stored primitive: the offer path used to build the full
     * "unrecorded (format=.. stride=.. mode=.. count=..)" string on every offered batch - ~300 string
     * concatenations plus their garbage per frame on a busy scene, for a message that is read only when a refusal
     * actually happens. The marker stays a real string so the report's .replace() and the startsWith checks keep
     * working; the detail is expanded at the read sites by {@link #facet$refusalText()}.
     */
    int immediateOfferFormat = -1;

    int immediateOfferStride, immediateOfferMode, immediateOfferVertices;

    /**
     * How many batches were offered. Not the shape of the current one: this field and {@code immediateOfferVertices}
     * used to be the same variable, so a refusal that reported "count=5" named a four-vertex batch (the field was set
     * to the batch's count and then incremented), and the summary's {@code offerCount} was that last count plus one
     * rather than a count of anything.
     */
    int immediateOfferCount;

    /** The checkpoint the offer path last passed, so an unnamed refusal can still say where it stopped. */
    int offerStage;

    /**
     * Whether the immediate path draws, off by default.
     * <p>
     * The counters are clean when it is on (over a thousand batches accepted per run, no validation message) but a
     * pixel comparison against the same run with it off measured a mean difference of 12.85/255 with 25.5% of pixels
     * differing by more than 32: the geometry is drawn in the right place through the right pipeline, yet the image is
     * not the same, because the pipeline still uses one fixed blend/depth/cull state instead of the state Minecraft
     * asked for, and because the flush runs a frame later. Defaulting to off keeps vanilla's own correct image while
     * that is finished; {@code -Dfacet.vulkan.immediate=true} turns it on for measurements.
     */
    static final boolean IMMEDIATE_DRAWING_ENABLED = DebugProps.bool("facet.vulkan.immediate", true);


    /** Total time spent inside submitImmediateBatch, so the hot path's cost is measured rather than asserted. */
    long immediateSubmitNanos;

    /**
     * Baseline at the first offer inside the world pass: menu/startup batches (atlas stitch, model init)
     * hit the offer path thousands of times while the JIT is still cold, which inflates the cumulative
     * immediateSubmitAvgNs far above what a steady-state call costs. The world-scoped average below
     * subtracts the counters at the moment the world pass first activates.
     */
    long immediateSubmitBaselineNanos = -1;

    long immediateSubmitBaselineOffered;

    /** Calls whose body took over 200µs: separates steady per-call cost from spike pollution in the average. */
    int immediateSubmitTailCalls;

    /** Histogram-ish spread: under 5µs / 5-50 / 50-200 / tail, so the average can be read against the mass. */
    int immediateSubmitUnder5, immediateSubmit5to50, immediateSubmit50to200;

    /**
     * What a tail call carried: a queue flush (immediateGroupsFlushed moved), a lazy texture mirror supply
     * (lazyMirrorSupplies moved), both, or neither (GC pause, JIT deopt, shader compile - the residue).
     */
    int tailCarriedFlush, tailCarriedSupply, tailCarriedBoth, tailCarriedNeither;

    int submitFlushesAtEntry, submitSuppliesAtEntry;

    /** CPU time of the same three inner calls, so wall minus CPU says which one blocks in a native call. */
    long appendCpuNanos;

    long preflightCpuNanos;

    long groupCreateCpuNanos;

    /**
     * Set whenever a mirrored matrix call changes the matrix state, so the next batch re-reads the live
     * matrices instead of every batch doing it: two glGetFloatv calls per batch measured 28 us of the
     * submission cost, and caching the reflected members only removed 4% of it.
     */
    boolean matricesDirty = true;


    /**
     * Whether the immediate path takes the projection and model-view matrices from the state mirror instead of reading
     * them from OpenGL. Now the default: the two were compared and agree exactly (matrixMirrorDelta proj:0.0 view:0.0)
     * and the frames are pixel-identical (mean absolute difference 0.000 against the GL-reading path), so the GL read
     * is one dependency the native path no longer needs. The property stays so a run can put the read back for
     * comparison - {@code -Dfacet.vulkan.mirroredMatrices=false}.
     */
    static final boolean MIRRORED_MATRICES =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.mirroredMatrices", "true"));


    /** Largest absolute element difference seen between the mirrored matrices and the ones read from OpenGL. */
    float mirroredModelViewDelta = -1.0f;

    int matrixComparisons;

    int matrixExactComparisons;

    /**
     * Multiplies that reached the mirror, from every owner: {@code GlStateManager.multMatrix} (hooked in
     * {@code GlStateManagerMixin}) and the item camera transform ({@code ForgeHooksClientMixin}). Read against the
     * stub's raw {@code glMultMatrixf} arrival census - the stub applies nothing on purpose, so arrivals without a
     * mirrored multiply are the signal that a raw call arrived with no owner.
     */
    int mirroredMultiplies;

    String matrixDump;

    boolean mirrorSeeded;

    int cameraSetupSeeds;

    int framesSeen;

    long currentViewportKey = -1L;

    /** The last viewport's extent, for the diagnostic lines that ask where a window drew. */
    int liveViewportWidth = -1;

    int liveViewportHeight = -1;

    long currentGroupTarget = Long.MIN_VALUE;

    long currentGroupViewport = Long.MIN_VALUE;

    int passSplits;

    float steadyProjectionDelta;

    float steadyModelViewDelta;

    int steadyComparisons;

    int translateCalls;

    int translateZeroCalls;

    final java.util.List<String> trace = new java.util.ArrayList<String>();

    float traceWorstDelta;

    float worstModelViewDelta;

    boolean worldPassActive;

    /**
     * True only inside {@code endWorldPass()}'s ordering flush, which runs after {@code worldPassActive} was
     * cleared: the group-decay census reads it to tell a world group closed by that flush from a GUI closure.
     */
    boolean endWorldPassFlush;


    boolean worldSnapshotValid;

    /** Composites offered while the default framebuffer was bound, taken into the shared image instead of refused. */
    int defaultFramebufferCompositesTaken;

    /** Acceptances counted across all formats, so the table can be printed incrementally. */
    int immediateAcceptedTotal;

    /**
     * Invalidation requests that were not honoured because there is no GL texture to re-read.
     * <p>
     * Non-zero in the GL-less configuration is expected and correct; the number is here so a reader can tell "the
     * mirror was kept because there is no GL" from "the mirror was dropped and the draw had nothing".
     */
    int textureInvalidationsKeptGlless;

    /**
     * Whether a GL-less invalidation keeps the mirror instead of marking it for a re-read that cannot happen.
     * <p>
     * The behaviour is the default; the switch exists as a measurement control, not as a way to run the renderer. The
     * question the panel's absence raised is whether format 6 draws nothing because their mirror is empty or because
     * the colourless pipeline reads the vertex buffer with the wrong layout, and both candidates moved between the
     * 12:52 run and this one. Two runs of one jar with only this flag apart separate them: with {@code false} the
     * invalidation takes the same path it took before the GL-less branch existed
     * ({@code VulkanTextureRegistry.invalidate} plus the direct atlas/light-map refresh), so a picture that still
     * shows the panel answers "the mirror path was not the missing piece" and names the pipeline as the cause.
     */
    static final boolean GLESS_KEEPS_INVALIDATIONS =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.glessKeepsInvalidations", "true"));

    /** Readbacks that were skipped because the announced pixels had already been applied to the sampled image. */
    int readbackSkippedAfterAnnouncement;

    /** Why a preflight returned no descriptor, split by cause so the refusal can be acted on. */
    int prepareDescriptorFailures;

    /**
     * Groups opened onto a name's own mirror although the name is a framebuffer's colour
     * attachment with no identity record ({@link #facet$unknownIdentityMirror}); counted at the
     * group-open gate by {@link #facet$noteUnknownIdentityMirrorFallback}.
     */
    int unknownIdentityMirrorFallbacks;

    /** Bounded FACET_UNKNOWN_IDENTITY_MIRROR window lines. */
    int unknownIdentityMirrorLogs;

    /** Preflights refused because no pass had run yet, and the frame range they happened in. */
    int prepareNoPassRefusals;

    long prepareNoPassFirstFrame = -1L;

    long prepareNoPassLastFrame = -1L;

    String lastPrepareFailure = "none";

    /**
     * Extra-slot publications ({@link #facet$publishFramebufferColorTextureAt}) refused at the
     * method's own gate, split by cause in the refusal line: no GL-less off-target exists in
     * this configuration, or the slot was not an extra slot at all. Both used to return in
     * silence while every sibling refusal in the publication family names itself.
     */
    int slotPublishRefusals;

    /**
     * Publications the swapchain's argument guard declined
     * ({@link PresentSwapchain#facet$publishFrameTexture}) although the recorder door that
     * offered them reports the publication as made; counted by
     * {@link #facet$notePublishFrameTextureRefusal}.
     */
    int publishFrameTextureRefusals;

    /** Bounded FACET_PUBLISH_FRAME_TEXTURE_REFUSED window lines. */
    int publishFrameTextureRefusalLogs;

    /** Cached highest line width the device can draw, or -1 before it has been asked. */
    float maxLineWidth = -1.0F;

    /** Cached lowest line width the device can draw, or -1 before it has been asked. */
    float minLineWidth = -1.0F;

    /** Line batches drawn by the line pipeline, and how many were refused for their width. */
    int lineBatchesNative;

    int lineBatchesRefusedForWidth;

    /** What the swapchain said about the last present: the report boolean alone does not say why it failed. */
    String lastPresentResult = "none";

    int presentAttempts;

    /**
     * Present calls the entry point declined before reaching the swapchain, so the reason in
     * {@code presentSkipReason} can be counted instead of only recorded. The fixture's picture assertion compares the
     * presented counter with its own world-frame counter, and a deficit has two very different causes - presents that
     * were declined, and presents that failed - which those two counters alone cannot tell apart (measured in the
     * 268-mod E2E leg: 146 presents against 153 world frames).
     */
    int presentSkips;

    /** {@link #presentSkips} split by the gate that returned: no target/stalled, no swapchain, no completed frame,
     * target unavailable. Printed on the FACET_PRESENT heartbeat, so a long run of skips names its gate. */
    final int[] presentSkipsByReason = new int[4];

    int presentFailures;

    /** Frame composites left to the present path because Vulkan had already shown the frame. */
    int glCompositesSkipped;

    int gameFramebufferAdopted;

    boolean gameFramebufferIsShared;

    /** The first GL error seen after the swap and the point that saw it, or null/0. */
    String firstGlErrorWhere;

    int firstGlErrorCode;

    long presentLagMax;

    long presentLagOne;

    long presentLagMore;

    boolean presentedImageDumpRequested;

    /** A presented frame has not reached the game's swap point yet, and how many swaps that skipped. */
    boolean swapPendingFromVulkan;

    int glSwapsSkipped;

    /** The path the fixture asked its presented-image dump to be written to, re-asked on a cadence. */
    java.nio.file.Path presentedDumpPath;

    /**
     * Write serials already attributed to a presented frame, by dump file name. Compared against the swapchain's
     * per-path serials each present: a name whose serial advanced was written by the present that just ran, so the
     * presented-frame counter names the frame that file holds even when several requests are pending at once.
     */
    final java.util.Map<String, Long> seenDumpWriteSerialByName = new java.util.HashMap<>();

    /** The presented-frame count that wrote each dump file, by file name. */
    final java.util.Map<String, Integer> presentedDumpWrittenFrames = new java.util.HashMap<>();

    /** How many times the present-time drain of pending immediate work failed, bounded for reporting. */
    int presentFlushFailures;

    /**
     * Presents where the present-time drain opened the unified frame buffer and the buffer was
     * still open at the {@code lastFrameReachedQueue} gate - the B4 exposure census: those drained
     * groups were not queued, so they missed that present. Structurally zero while
     * {@link #PRESENT_DRAIN_FINISH_GUARD} is on; a nonzero count names a guard-off run (or a
     * wiring regression) rather than a silent lag.
     */
    long presentDrainUnfinished;

    /**
     * Presented-image dumps held before swapchain creation or across a wrapper replacement.
     * <p>
     * The loading phase is the caller: {@code Minecraft.startGame} reaches {@code drawSplashScreen}
     * ({@code Minecraft.java:517}) before the first present, and the swapchain is created lazily on the present path -
     * so a request made from the splash's own head has nothing to write into yet. It used to be refused
     * ({@code return false}), and the fixture honestly recorded "the presented-image dump could not be requested" and
     * lost the frame. Held instead, and forwarded the moment the swapchain is created; if the creation fails the path
     * stays here and is named in the report rather than dropped silently.
     */
    final java.util.List<java.nio.file.Path> pendingPresentedDumps = new java.util.ArrayList<>();

    /** How many bound-pipeline/descriptor lines have been recorded; bounded so a run cannot flood. */
    int boundHandleLogs;

    /** Chain targets adopted from the renderer's own off-target image, and the ones refused. */
    int chainAdoptions;

    /** Input images registered before the chain preflight, and preflight refusals printed, both bounded. */
    int chainAdoptionDeclarations;

    int preflightRefusalsReported;

    /** Bounded: how many chain-input state lines this run has printed. */
    int chainInputReports;

    /**
     * Diagnostic for the chain's input image: batches recorded before each chain read, and how many groups were still
     * queued for the input's identity at that moment. The two are what tell "the silhouette is in the image" apart
     * from "the model path drew it and the chain read an image it had not reached yet".
     */
    long lastChainInputRecordedBatches = -1L;

    /**
     * Lab switch for the one ordering change this task makes: register the chain's reported input image before the
     * preflight that judges it. Default on; {@code -Dfacet.vulkan.chainPreflightAdoption=false} restores the old
     * order in the same jar, which is the A/B the chain's {@code postChains} counter is read against.
     */
    static final boolean CHAIN_PREFLIGHT_ADOPTION =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.chainPreflightAdoption", "true"));

    /** The framebuffer identity of the last bind the game made, i.e. what it is rendering into now. */
    long currentFramebufferIdentity;

    int chainAdoptionsRefused;

    /** How many lightmap identity lines have been recorded; bounded. */
    int lightmapIdentityLogs;

    /**
     * The publication census, whose ownership moved to {@link PublishedFrameTextures} in refactoring plan R1b: the
     * framebuffer-identity to colour-texture map, the GL-name to published-texture map and the counters. Which image a
     * name stands for is still decided here, because that reads the frame target and the off-target pairs, and the
     * plan moves those in R5 rather than now.
     */
    final PublishedFrameTextures publishedTextures = new PublishedFrameTextures();


    /** The immediate domain's counters (refactoring plan R2). */
    final ImmediateStatistics immediateStatistics = new ImmediateStatistics();


    /**
     * Why accepted batches open new groups, by cause. The frame pays per group, so "too many groups" is only
     * actionable together with which term of the merge predicate is binding.
     */
    final ImmediateGroupSplitCensus groupSplitCensus = new ImmediateGroupSplitCensus();


    /** Live unit-0 texture affine, read without allocating: see {@code facet$textureAffineMoved}. */
    final float[] textureAffineScratch = new float[6];

    /** The last array handed out by {@link #this.groupChange.facet$textureAffine()}; read-only after capture, like the others. */
    float[] lastTextureAffine;


    /**
     * The replay's own projection cache. Distinct from {@code lastSharedProjection}, which the close path feeds with a
     * depth-remapped copy - sharing one field would hand a remapped array to a caller that already remapped and vice
     * versa.
     */
    float[] lastReplayProjection;


    /**
     * {@return a projection array a group may keep}: the previous one while every element matches, else a copy of
     * {@code source}. The projection is constant through a pass, and the model replay cloned its scratch per draw.
     */
    float[] facet$shareProjection(float[] source) {
        float[] last = this.lastReplayProjection;
        if (last != null && last.length == source.length && java.util.Arrays.equals(last, source)) {
            return last;
        }
        float[] fresh = source.clone();
        this.lastReplayProjection = fresh;
        return fresh;
    }


    /** The target domain's counters (refactoring plan R2). */
    final TargetStatistics targetStatistics = new TargetStatistics();


    /** The terrain domain's counters (refactoring plan R2). */
    final TerrainStatistics terrainStatistics = new TerrainStatistics();


    /**
     * The frame-level terrain budget (item 328, V-03): per-frame vertex/draw caps with counted drops, and the
     * adaptive rebuild allowance with last-good reuse, consulted by {@code recordRenderPass} and keyed to
     * {@code frameId}. The counters it accumulates are reported by {@link BackendDiagnostics}.
     */
    long lastTerrainBudgetLineFrame = Long.MIN_VALUE;


    /** Consecutive packets that share a pipeline and descriptor set: what a multi-draw run could cover. */
    final PacketRunCensus packetRunCensus = new PacketRunCensus();


    /** The replay transform's composition, with its matrices and its cached inverse. */
    final ModelViewRelativizer modelViewRelativizer = new ModelViewRelativizer();


    /** The previous model replay's packet identity, so a replay that repeats it can be counted as mergeable. */
    final float[] lastModelProjection = new float[16];

    final float[] lastModelViewMatrix = new float[16];

    int lastModelTexture;

    long lastModelStateKey;

    boolean lastModelSeen;


    /** Blend-pair census: a map, not a count, so it stays with the draw path that fills it. */
    java.util.Map<Long, Integer> blendPairs = new java.util.HashMap<Long, Integer>();

    /**
     * Batches that were accepted and then dropped, by format id.
     * <p>
     * Sized from {@link VulkanImmediateFormats#COUNT}, not from the eight ids that existed when it was written: the
     * summary prints every id now, and an array that stops at 8 would have thrown on the first drop of a layout past
     * it. The increment site is the one seat that counts post-accept drops into
     * {@code postAcceptDroppedGroups} (the framebuffer-replacement drop in the ordering flush), which walks the
     * dropped groups anyway, so the per-format row is filled from the same loop with the same unit (batches).
     * Before that wiring the row had no increment site and read as an all-zero row (drawpath audit DP-10).
     */
    final int[] postAcceptDroppedByFormat = new int[VulkanImmediateFormats.COUNT];

    final int[] drawnByFormat = new int[VulkanImmediateFormats.COUNT];

    /** Accepted batches per vertex-format id, so the contribution of each shape is attributable (sky is id 6). */
    final int[] acceptedByFormat = new int[VulkanImmediateFormats.COUNT];

    /**
     * Non-quad groups the drain sent to the non-quad emitter, by GL primitive mode (0-7): the arrival
     * half of the strip/fan occurrence census (R-23). The count includes the groups the emitter itself
     * fell back to the direct draw for. Modes outside 0-7
     * (GL_QUAD_STRIP, GL_POLYGON) are not counted: the census's subjects sit inside the range, and the
     * increment sites guard the index so an exotic mode cannot throw inside the drain.
     */
    final long[] nonQuadOfferedByMode = new long[8];

    /** Non-quad groups the emitter itself drew, by GL primitive mode: the drawn half of the pair above. */
    final long[] nonQuadEmittedByMode = new long[8];

    /**
     * Non-quad groups the emitter delegated to the direct draw and the delegation drew, by GL
     * primitive mode: the census's third column (drawpath audit DP-12). Offered used to be
     * explainable only as emitted plus an unnamed difference - the completion legs measured
     * that difference at 42 for GL_TRIANGLE_STRIP - so the delegation is now counted where it
     * happens, and the per-mode identity offered = emitted + delegated + dropped closes
     * structurally instead of by subtraction.
     */
    final long[] nonQuadDelegatedByMode = new long[8];

    /**
     * Non-quad groups that reached the emitter and were drawn by neither route - the emitter's
     * own record refusal, or a delegation the direct draw dropped - by GL primitive mode: the
     * census's fourth column, completing the identity above. The same drops are also counted
     * globally in {@code batchDroppedDraws}; this column is their per-mode attribution.
     */
    final long[] nonQuadDroppedByMode = new long[8];

    /**
     * The pending font run, its boundary rule and the retention queue (refactoring plan R3b). The state view and the
     * sink are the backend's, because the state they read and the submission they make are its own.
     */
    final FontBatch fontBatch = new FontBatch();

    /** The font-run glue extracted from this class (monolith split Phase A1); see {@link Lane2FontBridge}. */
    final Lane2FontBridge fontBridge = new Lane2FontBridge(this);


    /** The font domain's fragment of the verification line (refactoring plan R2, stage 1). */
    final FontStatistics fontStats = new FontStatistics(this.fontBatch);


    /**
     * Whether a font-run sink submission is in flight right now (render thread only).
     * <p>
     * Set by {@link #facet$submitFontRun} around its {@code submitImmediateBatch} call and
     * read at the group close, which stamps the group {@link ImmediateGroup#fromFontRun}:
     * the close runs inside the submission, so the flag is the batch's own provenance, the
     * same shape as the section stamps the close reads from the bracket state. Saved and
     * restored around the call, so a submission the sink's own entry flush triggers cannot
     * leak the mark into an unrelated group.
     */
    boolean fontRunSubmitting;


    /**
     * {@code -Dfacet.vulkan.windowSplit=true}: the window's fixed cost, split into the parts that own it.
     * <p>
     * The project's own evidence names this as the open question: "the content of a window's ~10 us fixed cost is
     * unattributed" (window-census-2026-11-03.md), and the brackets that exist ({@code winHead}, {@code winPrefix},
     * {@code winPublish}, {@code winPassEnd}, {@code winBarrier}) are per-frame p50s at 0.1 ms resolution over 22
     * windows, which cannot separate a 2 us part from a 5 us one. These accumulate per window and are reported as
     * microseconds per window, so the next change has a number to move.
     * <p>
     * Off by default: seven clock pairs per window is 14 reads, and the shipping path pays none of them.
     */
    static final boolean WINDOW_SPLIT = DebugProps.bool("facet.vulkan.windowSplit");

    long wsRouteNanos;

    long wsPairNanos;

    /**
     * The off-target routing's own time, between the route mark and the publish mark.
     * <p>
     * It used to be in no counter at all: the publish site reset {@link #wsMark} after adding the publish interval,
     * so everything from the route mark to the publish - {@code ensureChainPair}, the stale-name scan,
     * {@code transitionPublishedFrameTextures(true)}, the pair clear, the framebuffer lookup and
     * {@code framebufferColorTexture} - was dropped. The reported {@code pair=0} was therefore not "the pair is
     * free", it was "the pair's cost is unmeasured", and the 0.1 ms a frame {@code winHead} reports is exactly this
     * interval. Accumulated here so the next change has a number to move.
     */
    long wsOffTargetNanos;

    /**
     * The off-target routing split into the five things it does.
     * <p>
     * The whole interval is 22 us a window on the shipped profile (13 of 23 windows are GregTech's post chain) and
     * every sub-mark that existed - {@code pair}, {@code publish}, {@code begin} - read 0, so the cost is in the
     * parts none of them covered: {@code ensureChainPair}'s memo, the stale-name scan, the published-name transition
     * walk, the pair clear, and the framebuffer/extent resolution. These five name them, and their sum is checked
     * against {@link #wsOffTargetNanos} so a part that is still uncovered shows up as a difference rather than as a
     * silent remainder.
     */
    long wsOffPairNanos;

    long wsOffSyncNanos;

    long wsOffTransitionNanos;

    long wsOffClearNanos;

    long wsOffFramebufferNanos;

    long wsPublishNanos;

    long wsBeginNanos;

    long wsCommandsNanos;

    long wsAcquireNanos;

    long wsReleaseNanos;

    long wsWindows;

    long wsMark;


    /**
     * The chain-pair identity whose clear the routing deferred to the pass that follows it, or 0 when none is waiting.
     * <p>
     * Set whenever the chain pair's clear is deferred into the pass that follows it (item 396: the
     * in-pass clear is unconditional; see {@code GllessFrameTarget.Pair.PAIR_CLEAR_IN_PASS}). The pass that
     * consumes it is recorded unconditionally a few
     * statements later in the same method, so the window between the two is a handful of field reads.
     */
    long pendingChainPairClear;


    /** How many colour attachments the pass consuming {@link #pendingChainPairClear} attaches (1 = ordinary). */
    int pendingChainPairClearColors = 1;


    /** The model domain's fragments of the verification line (refactoring plan R2, stage 2). */
    ModelStatistics modelStats;


    /** The texture domain's counters (refactoring plan R2, stage 3). */
    final TextureStatistics textureStats = new TextureStatistics();

    {
        this.fontBatch.facet$setFontRunState(new FontBatch.FontRunState() {
            @Override public boolean stalled() { return Lane2ImmediateRecorder.this.frame.gpuStalled; }
            @Override public boolean matricesDirty() { return Lane2ImmediateRecorder.this.matricesDirty; }
            @Override public boolean mainTarget() { return Lane2ImmediateRecorder.this.targetRegistry.currentIsMain(); }
            @Override public long targetIdentity() { return Lane2ImmediateRecorder.this.targetRegistry.currentIdentity(); }
            @Override public boolean texture2dEnabled() { return Lane2ImmediateRecorder.this.immediateState.texture2dEnabled(); }
            @Override public int boundTextureName() { return Lane2ImmediateRecorder.this.immediateState.boundTextureName(); }
            @Override public int whiteTextureId() { return Lane2ImmediateRecorder.this.whiteTextureId(); }
            @Override public float colorRed() { return Lane2ImmediateRecorder.this.immediateState.colorRed(); }
            @Override public float colorGreen() { return Lane2ImmediateRecorder.this.immediateState.colorGreen(); }
            @Override public float colorBlue() { return Lane2ImmediateRecorder.this.immediateState.colorBlue(); }
            @Override public float colorAlpha() { return Lane2ImmediateRecorder.this.immediateState.colorAlpha(); }
            @Override public boolean alphaTestEnabled() { return Lane2ImmediateRecorder.this.immediateState.alphaTestEnabled(); }
            @Override public float alphaFuncReference() { return Lane2ImmediateRecorder.this.immediateState.alphaFuncReference(); }
            // The comparison function travels with the reference: the group captures both (state[14] and state[6]) and
            // the push block carries both (offset 100 and 112), so a run held across a change of the function would be
            // drawn with the function of its submission for every quad - the same hole the reference closed.
            @Override public int alphaFuncSelector() { return Lane2ImmediateRecorder.this.immediateState.alphaFunc(); }
            @Override public float[] projection() { return Lane2ImmediateRecorder.this.glProjection; }
            @Override public float[] modelView() {
                return Lane2ImmediateRecorder.this.glModelView;
            }
            // The draw state the batch path reads at *submit* time and the coalesced run key has to see at *append*
            // time (task-66): a run held across a state change is submitted under the state the second pass has, not
            // the one the first quad was appended with. Vanilla's tooltip is the measured case - Forge brackets it
            // with disableDepth()/enableDepth(), the shadow pass is inside that bracket and the main pass outside it -
            // so a run that spanned it drew one of the two passes with the wrong depth state and 585 of 797 shadow
            // pixels lost their main stroke (73.4 % against the reference's 0). The font run key asks these instead.
            @Override public boolean depthTestEnabled() { return Lane2ImmediateRecorder.this.immediateState.depthTestEnabled(); }
            @Override public boolean depthWriteEnabled() { return Lane2ImmediateRecorder.this.immediateState.depthMask(); }
            @Override public boolean blendEnabled() { return Lane2ImmediateRecorder.this.immediateState.blendEnabled(); }
            @Override public int cullState() { return Lane2ImmediateRecorder.this.immediateState.cullState(); }
            @Override public int colorMask() { return Lane2ImmediateRecorder.this.immediateState.colorMask(); }
            @Override public long scissorKey() {
                if (!Lane2ImmediateRecorder.this.rasterState.scissorTest()
                        || !Lane2ImmediateRecorder.this.rasterState.scissorCalled()) {
                    return 0L;
                }
                return ((long) Lane2ImmediateRecorder.this.rasterState.scissorX() << 48)
                        | ((long) (Lane2ImmediateRecorder.this.rasterState.scissorY() & 0xFFFF) << 32)
                        | ((long) (Lane2ImmediateRecorder.this.rasterState.scissorWidth() & 0xFFFF) << 16)
                        | (Lane2ImmediateRecorder.this.rasterState.scissorHeight() & 0xFFFF);
            }
            // QUEUE 631: the game side registers each font page's atlas rectangle in FontAtlasRegistry when it
            // builds the atlas; the batch asks here so a page-bound segment can be keyed into the atlas instead
            // of closing the open run at the texture witness.
            @Override public FontAtlasRemap atlasRemap(int texture) {
                return FontAtlasRegistry.remapFor(texture);
            }
        });
        this.fontBatch.facet$setFontRunSink(new FontBatch.RunSink() {
            @Override public boolean submit(FontBatch.Run run) {
                return Lane2ImmediateRecorder.this.facet$submitFontRun(run);
            }
        });
        // Both native API setters and raw-GL adapter writes flush deferred glyphs before changing shared state.
        this.rasterState.beforeChange(() -> facet$fontDrawStateBoundary());
    }


    // The colour-texture census lives in publishedTextures (refactoring plan R1b).

    /**
     * Whether an identity has been bound as the game's main framebuffer. A primitive map, because this is written on
     * every framebuffer bind - hundreds to thousands a frame while block entities draw - and java.util's Map boxes the
     * key and the value on each put (profile: bindFramebuffer was 14.5% of client-thread CPU in a world leg).
     */
    final it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap framebufferIdentityIsMain =
            new it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap();

    /**
     * The colour texture names the game's own framebuffer reports, which is what identifies main-ness by attachment.
     * <p>
     * The object comparison ({@code mc.getFramebuffer() == bound}) is what the mixin can offer, and it is false for
     * the main framebuffer while the game is still starting up - the measured case is the splash, where the identity
     * whose colour texture is the game's own framebuffer routed to a pair and that pass's white clear wiped the logo.
     * A framebuffer's colour texture name is stable for the run, so the names a main bind ever reported are kept here
     * and an identity whose attachment is one of them is main. Re-read at adoption too, because the census for the
     * adopted identity is filled by the same bind that reports it.
     */
    final it.unimi.dsi.fastutil.ints.IntOpenHashSet mainFramebufferColorNames =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();


    /**
     * Depth publications the swapchain's argument guard declined
     * ({@link PresentSwapchain#facet$publishFrameDepthTexture}); every arm of that guard can
     * only arrive past this recorder's depth door and its own loud refusals, so each one
     * counted here is an internal inconsistency made visible. Counted by
     * {@link #facet$notePublishFrameDepthTextureRefusal}.
     */
    int publishFrameDepthTextureRefusals;

    /** Bounded FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED window lines. */
    int publishFrameDepthTextureRefusalLogs;

    /**
     * Publications whose arguments passed the swapchain's guards but whose wrapper the
     * texture registry declined to build - its {@code publishExternalImage} /
     * {@code publishExternalDepthImage} answered null - across both publication methods.
     * The colour doors report such a publication as made, so this tally is the only
     * publication-seat record that it did not stand. Counted by
     * {@link #facet$notePublishRegistryRefusal}.
     */
    int publishRegistryRefusals;

    /** Bounded FACET_PUBLISH_REGISTRY_REFUSED window lines. */
    int publishRegistryRefusalLogs;


    /**
     * The identity of {@code Minecraft.framebuffer}, as the game's own field reports it on every bind.
     * <p>
     * The field is the fact: {@code mc.getFramebuffer() == bound} is false for the framebuffer the splash runs under,
     * because the game has not adopted that object yet, while {@code mc.framebuffer} names it from {@code createDisplay}
     * onwards ({@code Minecraft.java:507}). The mixin reports it on every framebuffer bind, so the census knows which
     * identity is the game's own before that framebuffer is ever bound itself - and the same answer arrives later
     * through the adopt path, which is why this is a fact the census records rather than a second flag beside it.
     */
    long gameFramebufferIdentity = Long.MIN_VALUE;

    int framebufferColorTextureReports;

    int framebufferColorTextureLog;


    /** How many orthographic projections the mirror has been given; the GUI's own, if it arrives at all. */
    int orthoCalls;

    /** How many frame images the periodic dump has written; capped so a long run cannot fill the disk. */
    int frameDumpsWritten;

    String presentSkipReason = "never called";

    /** Textures supplied whole on their first offer, and the ones that could not be. */
    int lazyMirrorSupplies;

    /**
     * Mirrors with full content refreshed because the game wrote the texture through raw GL since - a write no upload
     * hook announces. JourneyMap allocates each 512x512 map tile with one glTexImage2D and then fills it with 16x16
     * glTexSubImage2D patches; the first (blank) image made the mirror "full", the lazy supply never looked again, and
     * every minimap tile was drawn transparent.
     */
    int rawWriteRefreshes;

    /**
     * Raw writes whose mirror already held the level's current serial, so no upload was asked for.
     * <p>
     * Counted apart from {@link #rawWriteRefreshes} because the two used to be one number and it read as "15.9
     * uploads a world frame" when the truth was "15.9 calls, none of which uploaded anything": the mirror's own
     * serial check answered every one of them. The name of the counter is now what it counts.
     */
    int rawWriteAlreadyCurrent;

    /** Per GL id: the stub's write epoch when the texture's write serial was last compared, so a quiet frame costs one read. */
    long[] rawWriteEpochChecked = new long[4096];

    /** Per GL id: the write serial the mirror was last refreshed for. */
    long[] rawWriteSerialApplied = new long[4096];

    int lazyMirrorFailures;

    /**
     * The same total split by the site that raised it: the lazy supply, a raw write applied in place, and a coalesced
     * raw write applied at the next window. One number could not say which of the three was failing, and the three
     * have different repairs - a supply that cannot read is a deferral, a raw write that cannot read is a write the
     * stub never captured. Measured on leg {@code r33a-accept}: 28,272 failures, all of them one site.
     */
    int lazyMirrorSupplyFailures;

    int rawWriteFailures;

    int coalescedRawWriteFailures;

    /**
     * Lazy supplies that did not build a mirror because the name stands for a framebuffer's colour attachment and the
     * stub holds no pixels for it. Counted apart from {@link #lazyMirrorFailures}: nothing failed to upload, the
     * content is the framebuffer's and arrives when its owner publishes the image.
     */
    int lazyMirrorDeferrals;

    /**
     * Uploads skipped because the level has provably nothing to read ({@code facet$levelHasNothingToRead}): no
     * captured record and no patch backlog. The upload would have thrown the capture-miss, so this is the same
     * decision without the exception - and it is counted, because "the mirror kept what it had" is a fact the picture
     * depends on and must not be silent.
     */
    int lazyMirrorEmptyDeferrals;

    /**
     * Binds where the lazy supply was skipped because the stub's level-0 write serial has not moved since the attempt
     * that failed. A texture the game allocated empty (a framebuffer attachment, say) carries no pixels for the supply
     * to read, fails the same way every bind, and cost 1,183 retries in one leg - the serial is the "new content"
     * signal, so the attempt is worth repeating only when a write actually arrived.
     */
    int lazyMirrorRetrySkips;

    /**
     * Last upload serial a lazy supply was attempted for, indexed by GL texture id. It was a
     * {@code HashMap<Integer, Long>}, which boxes two objects and hashes on every entity or TESR batch; the ids are small
     * and dense, so an array answers the same question without allocating on the accept path.
     */
    long[] lazySupplySerialByTexture = new long[4096];

    /** {@code true} where {@link #lazySupplySerialByTexture} holds a recorded attempt (serial 0 is a valid serial). */
    boolean[] lazySupplySerialRecorded = new boolean[4096];

    String lastLazyMirrorFailure = "none";

    /** Texture lifecycle: reallocations seen, and how often the sampled atlas/light map had to be re-established. */
    int glTextureDeletions;

    int atlasReestablished;

    int lightmapReestablished;

    /** The GL texture unit the light map is bound on, passed in from the mod side; -1 until it is known. */
    int lightmapUnit = -1;

    /**
     * The light-map coordinate pair the game last set, captured per draw from
     * {@code OpenGlHelper.setLightmapTextureCoords} (see {@code LightmapCoordsMixin}). It is per draw and not per
     * frame on purpose: it changes for every entity, TESR, held item and layer, and the group enqueued while it holds
     * belongs to that draw.
     */
    float lightmapCoordX;

    float lightmapCoordY;

    /**
     * Whether the light-map texture unit is enabled right now, from {@code EntityRenderer.enableLightmap()} /
     * {@code disableLightmap()} (SRG {@code func_180436_i} / {@code func_175072_h}). Defaults to <em>enabled</em> so a
     * dropped hook leaves the captured coordinate in place - the behaviour before this rule - rather than drawing every
     * entity full-bright. The two counters below are what say the hook ran.
     */
    boolean lightmapUnitEnabled = true;

    /**
     * The entity/block id bracket the forge side holds around the entity and
     * block-entity render calls (hunt L-E D-5): the id the pack's
     * {@code mc_Entity} seat must carry for a draw submitted inside the bracket,
     * resolved from the active pack's id maps by the mixins that open it. The
     * Lane 2 capture reads the top at capture time; an empty stack reads -1,
     * the repack's "no entity" value, which the ENTITY_INFO seat maps to the
     * Iris none slot - the pre-fix capture hardcoded 0, a real id belonging to
     * whichever entity the pack registered first. Same shape as the light-map
     * coordinate pair above: per draw, pushed and popped around the render
     * call that owns the draws, never frame state.
     */
    private final EntityIdStack entityIds = new EntityIdStack();

    /** Opens an entity-id bracket: draws captured until the matching pop carry {@code entityId}. */
    void pushCurrentEntityId(int entityId) {
        this.entityIds.push(entityId);
    }

    /** Closes the innermost entity-id bracket; an unbalanced pop leaves the empty reading. */
    void popCurrentEntityId() {
        this.entityIds.pop();
    }

    /** The innermost open bracket's id, or -1 (none) when no bracket is open. */
    int facet$currentEntityId() {
        return this.entityIds.current();
    }

    /**
     * The player bracket, opened beside the entity-id bracket while the local
     * player's own render call runs: the capture stamps its draws as the
     * player's, so the shadow window can apply the pack's {@code shadowPlayer}
     * directive - a fact the pack-space {@code mc_Entity} id cannot carry (the
     * player has no id-map entry of its own; an unmapped entity reads -1 like
     * any other). Pushes and pops pair per render call, so a depth count is
     * the whole state.
     */
    private int playerBracketDepth;

    /** Opens a player bracket: draws captured until the matching pop are the player's. */
    void pushCurrentEntityPlayer() {
        this.playerBracketDepth++;
    }

    /** Closes the innermost player bracket; an unbalanced pop leaves the empty reading. */
    void popCurrentEntityPlayer() {
        if (this.playerBracketDepth > 0) {
            this.playerBracketDepth--;
        }
    }

    /** Whether a player bracket is open at this capture point. */
    boolean facet$currentEntityIsPlayer() {
        return this.playerBracketDepth > 0;
    }

    /** The rendered-item bracket stack behind {@code currentRenderedItemId} (the entity stack's shape). */
    private final EntityIdStack renderedItemIds = new EntityIdStack();

    /** Opens a rendered-item bracket (the forge side, around one first-person item render call). */
    void pushCurrentRenderedItemId(int itemId) {
        this.renderedItemIds.push(itemId);
    }

    /** Closes the innermost rendered-item bracket. */
    void popCurrentRenderedItemId() {
        this.renderedItemIds.pop();
    }

    /** The innermost open rendered-item bracket's id, or -1 (none) when no bracket is open. */
    int facet$currentRenderedItemId() {
        return this.renderedItemIds.current();
    }

    /** Light maps taken again on demand inside the reallocation window, and the last failure doing so. */
    int lightmapSuppliedOnDemand;

    String lastLightmapSupplyFailure = "none";

    /**
     * Extents the light map's own pixel array answered because the stub had recorded none, and supply attempts skipped
     * because the level's content had not changed since the last one.
     * <p>
     * The pair is what separates "the mirror is established" from "nothing was tried": the first says the size came
     * from the DynamicTexture rather than from an allocation the stub may have missed, the second says a name nothing
     * can fill is not re-read on every pass.
     */
    int lightmapExtentFromOwner;

    int lightmapSupplyRetrySkips;

    /**
     * The light map supply's last answer per content serial - the same rule the registry's lookups and the lazy supply
     * follow. A refused readback is not free and the light map is asked for on every pass, so "nothing can fill this
     * name" is remembered only for the content it was asked about; the stub numbers every write to the level.
     */
    final MirrorDeferralGate lightmapSupplyAttempts = new MirrorDeferralGate();


    /** Bounded report counter for the light map mirror's decision. */
    int facet$lightmapReports;

    int animatedAnnounceDiagnostics;

    String lastInvalidationOrigin = "unknown";

    /** The texture ids whose invalidation origin has been printed. */
    final it.unimi.dsi.fastutil.ints.IntOpenHashSet invalidationOrigins =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    /** Acceptances split by whether the game had blending on, which is what translucency is here. */
    int immediateBlendedAccepted;

    int immediateOpaqueAccepted;

    /** One format-1 pipeline per off-target render pass: a pipeline belongs to the pass it was built for. */

    /** Off-target batches per render-target identity, so the per-target work has a size to plan against. */
    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap offTargetBatchesByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    /** Whether the game has set a colour yet, i.e. whether the state mirror's colour can be trusted. */
    boolean colorMirrorHasValue;

    /** Which source the format-7 colour came from, reported so a run says whether the mirror is really in use. */

    /**
     * Checks the state mirror's bound texture against what OpenGL answers.
     * <p>
     * The two announce paths used to read {@code GL_TEXTURE_BINDING_2D} with the comment that it is "the one place in this
     * renderer where a GL query buys something a hook cannot supply" - but {@code bindTexture} is one of the calls the
     * state mirror already hooks, so the mirror can supply it. This comparison is what decides that: a run reports how
     * many samples were taken and how many disagreed, and only a zero mismatch count justifies dropping the query
     * (completion condition (b) is about not needing GL reads, not about assuming they agree).
     */
    static final boolean COMPARE_BOUND_TEXTURE =
            DebugProps.bool("facet.vulkan.compareBoundTexture");

    void compareBoundTextureWithGl(int mirrored) {
        if (!COMPARE_BOUND_TEXTURE) {
            // Off by default: the comparison itself is a GL read, and the measurement that justified dropping the query
            // (525 samples, 0 mismatches) is recorded in the plan. Turn it on to re-check after a change to the mirror.
            return;
        }
        this.textureStats.noteBoundTextureComparison();
        int live = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
        if (live != mirrored) {
            this.textureStats.noteBoundTextureMismatch();
            if (this.textureStats.boundTextureMismatches() <= 3) {
                this.reports.record("bound texture mirror mismatch: mirror=" + mirrored + " gl=" + live);
            }
        }
    }


    /** Whether the entity layout's first refusal has been reported. */
    boolean entityProgramLogged;

    /** Which programs the custom-program shutter refused, and how often - the entity path's identity. */
    final java.util.LinkedHashMap<String, Integer> shaderProgramRefusedIds = new java.util.LinkedHashMap<>();

    /** (program, format) pairs already reported as drawn by the built-in pipeline under a bound program. */
    /** The same refusals grouped by program alone. */
    final it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap shaderProgramRefusedPrograms =
            new it.unimi.dsi.fastutil.ints.Int2IntLinkedOpenHashMap();

    /** Per target: batches dropped at a frame boundary because no pass ran for that identity (BH-15). */
    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap unflushedTargetDroppedByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();


    /** Per target: batches dropped at a frame boundary because no pass ran for that identity (BH-15). */
    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap unflushedTargetDroppedBatchesByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();


    /** {@return one line per target whose groups were dropped at a frame boundary}, or "none". */
    String unflushedTargetDropSummary() {
        if (this.unflushedTargetDroppedByTarget.isEmpty()) {
            return "none";
        }
        StringBuilder text = new StringBuilder();
        for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry
                : this.unflushedTargetDroppedByTarget.long2IntEntrySet()) {
            text.append(Long.toHexString(entry.getLongKey()))
                    .append(":frames=").append(entry.getIntValue())
                    .append(":batches=").append(this.unflushedTargetDroppedBatchesByTarget.get(entry.getLongKey()))
                    .append(' ');
        }
        return text.toString().trim();
    }


    /**
     * Drops the groups queued for targets that never got a pass this frame, counts them once per identity, and names
     * the boundary that did it.
     * <p>
     * A frame ends at one of two boundaries: {@code captureWorldSnapshot}, which every world frame reaches, and
     * {@code facet$frameBoundary}, which a menu-only frame reaches instead. They account for the same loss
     * differently, and the difference was measured rather than suspected - the round-14 calibrated world leg reported
     * {@code unflushedTargetGroupsDropped=98} beside {@code unflushedTargetDropTargets=[none]}. All 98 came from the
     * menu boundary, which counted the number of <em>groups</em>, recorded no identity, and logged nothing; the world
     * boundary counted <em>batches</em> and recorded both. So the counter mixed two units (one entry per group versus
     * one per batch), and the count could not be attributed to an image at all.
     * <p>
     * Both boundaries now go through here: batches at both sites (which is what the world site's own wording -
     * "dropped N accepted immediate batches" - has always meant), an identity per target at both sites, and a bounded
     * record line carrying the boundary's name. A counter that says geometry was accepted and never drawn has to name
     * the image it was accepted for; otherwise the next reader cannot tell a menu panorama from a mod's off-target
     * pass, and that is the difference between a known limitation and a picture that is silently missing.
     */
    void facet$dropUnflushedTargetGroups(String site) {
        if (this.immediateGroups.isEmpty()) {
            return;
        }
        int dropped = 0;
        java.util.LinkedHashSet<Long> targets = new java.util.LinkedHashSet<Long>();
        it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap batchesByTarget =
                new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        for (ImmediateGroup group : this.immediateGroups) {
            dropped += group.batches;
            targets.add(Long.valueOf(group.target));
            batchesByTarget.addTo(group.target, group.batches);
        }
        this.targetStatistics.addUnflushedTargetGroupsDropped(dropped);
        for (Long target : targets) {
            this.unflushedTargetDroppedByTarget.addTo(target.longValue(), 1);
            this.unflushedTargetDroppedBatchesByTarget.addTo(target.longValue(),
                    batchesByTarget.get(target.longValue()));
        }
        if (this.unflushedTargetGroupsDroppedLogged < UNFLUSHED_TARGET_LOG_LIMIT) {
            this.unflushedTargetGroupsDroppedLogged++;
            this.reports.record(site + " dropped " + dropped + " accepted immediate batches whose target never got a pass"
                    + " (targets=" + targets + ", total "
                    + this.targetStatistics.unflushedTargetGroupsDropped() + ")");
        }
        facet$discardImmediateGroups();
        this.pendingImmediateIndices = 0;
    }


    /**
     * Serves the queued groups of every target other than the bound one, each through a pass of its own, before
     * the boundary drop counts what is left (BH-15, the drain half of BH-14/15/16).
     * <p>
     * The first drain (e87aa0ec1) swapped the current-target fields and re-ran the single-target window body
     * under the swapped values: the body records its acquire/release barriers and opens its pass for the identity
     * it believes bound, while the frame's command buffer and the rest of its recorded state belong to the target
     * actually bound, and the next submit or wait answered VK_ERROR_DEVICE_LOST (reverted in e30a23cd6; the
     * incident record is docs/history/2026-10-11-drain-reverted-device-lost.md). The window body still reads
     * everything from the bound target - the registry identity its filter matches, the identity-keyed pair
     * framebuffer the pass opens against, the frame image's acquire/release decision - so a retarget is only
     * safe through the seat the game's own binds take: {@link RenderTargetRegistry#noteBind} moves the registry,
     * and the same guarded flush the bound target's serve uses then opens the newly bound target's own pass,
     * against its own framebuffer and its own acquire/release pair. The bind the frame was left with is restored
     * afterwards, so the next real bind sees the state it would have seen without the drain.
     * <p>
     * The drain adds no draw path of its own: the capture hold, the pack window's suppression and the
     * replacement drop inside the flush keep their say for every target served here, and whatever a target's
     * flush still cannot draw stays queued for the boundary drop's per-target counting, exactly as before. A
     * target whose queued groups the flush consumed counts one drained pass ({@code drainedOtherTargetPasses},
     * the counter the reverted drain's unit left behind, zero while the drain was reverted).
     */
    void facet$drainUnflushedTargetGroups() {
        if (this.immediateWindowBusy || this.immediateGroups.isEmpty()) {
            return;
        }
        long boundIdentity = this.targetRegistry.currentIdentity();
        boolean boundIsMain = this.targetRegistry.currentIsMain();
        java.util.LinkedHashSet<Long> targets = new java.util.LinkedHashSet<Long>();
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.target != boundIdentity) {
                targets.add(Long.valueOf(group.target));
            }
        }
        for (Long target : targets) {
            if (this.immediateGroups.isEmpty() || this.immediateWindowBusy) {
                break;
            }
            long identity = target.longValue();
            boolean isMain = identity == this.targetRegistry.mainIdentity()
                    || this.framebufferIdentityIsMain.get(identity);
            facet$serveQueuedTarget(identity, isMain, boundIdentity, boundIsMain);
        }
    }


    /**
     * Serves one queued target's groups through a pass of its own: the registry is moved to the target through
     * {@link RenderTargetRegistry#noteBind}, the guarded flush opens its window, and the bind the frame was left
     * with is restored - in a {@code finally}, because a flush that throws has still spent the bind, and leaving
     * the registry on the drained target would hand the next real bind a predecessor it never had.
     *
     * @return whether the flush consumed any of the target's queued groups
     */
    boolean facet$serveQueuedTarget(long identity, boolean isMain, long boundIdentity, boolean boundIsMain) {
        if (this.immediateWindowBusy) {
            return false;
        }
        int before = countGroupsForTarget(identity);
        if (before == 0) {
            return false;
        }
        this.targetRegistry.noteBind(identity, isMain,
                GllessFrameTarget.routeLabelForBinding(identity, isMain));
        this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_FRAME_END;
        try {
            flushPendingBeforeGlDraw();
        } finally {
            this.targetRegistry.noteBind(boundIdentity, boundIsMain,
                    GllessFrameTarget.routeLabelForBinding(boundIdentity, boundIsMain));
        }
        boolean served = countGroupsForTarget(identity) < before;
        if (served) {
            this.targetStatistics.noteDrainedOtherTargetPasses();
        }
        return served;
    }


    /** Groups dropped because no pass could draw their target, and passes that failed (BH-15). */
    int unflushedTargetGroupsDroppedLogged;

    /** How many of the boundary drops reach the record; the rest are in the counters. */
    static final int UNFLUSHED_TARGET_LOG_LIMIT =
            Integer.getInteger("facet.vulkan.unflushedTargetLog", 8).intValue();


    /**
     * The last non-main, non-zero identity a batch was accepted for in this frame (panorama read resolution).
     * <p>
     * A copy can read GL name 0 while the frame's content was drawn into a framebuffer whose identity is not the one
     * bound at the copy: measured on the menu, the panorama's cube faces are offered for identity 572879803 (routed to
     * the chain pair) and the copy into texture 20 then reads with {@code readFbo=0} and the default pair bound, which
     * resolved to an image the faces never wrote and returned uniform white. The read has to follow the image the
     * draws actually wrote, and this is that fact.
     */
    long lastDrawnOffTargetIdentity;

    long lastDrawnOffTargetFrame = -1L;

    /**
     * The present that last accepted a batch for {@link #lastDrawnOffTargetIdentity}, which is what "this frame" means
     * for a read that resolves through the last drawn target: {@code frameId} does not advance while a screen is up,
     * so a test against it stayed true for a whole screen session. See {@link #facet$frameSerial()}.
     */
    long lastDrawnOffTargetPresent = -1L;

    /**
     * OPT-09/BH-36: the terrain indirect path, on unless asked off with {@code -Dfacet.vulkan.indirectTerrain=false}.
     * <p>
     * The acceptance the plan names - identical submitted geometry and transparent order against the direct path -
     * was taken on the r213-indirect leg (frames=100/189, scene=terrain, AMD RX 6400): every batch offered went
     * indirect (offers=1725 calls=1725 draws=37162 fallbacks=0), the fixture's presented-image gate passed, and the
     * device's device contract line reports multiDrawIndirect=true. The path still declines a batch whose index
     * source is not uniform (BH-02's rule) or a device without the feature, and this flag remains for a leg that
     * wants the direct path back.
     */
    static final boolean TERRAIN_INDIRECT_ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.indirectTerrain", "true"));

    /**
     * E10-a's shadow-generation census (item 723, {@link VulkanGpuTerrainCensus}): created
     * lazily on the first terrain pass under {@code facet.vulkan.gpuTerrainCulling.census},
     * never when the flag is off — the off path allocates, binds and records nothing for it.
     */
    /** The last frame the census rollover ran for; the rollover is once per frame, not per pass. */
    long gpuTerrainCensusFrame = -1L;

    /** Set when census creation failed once: the census stays off rather than retrying per frame. */
    boolean gpuTerrainCensusFailed;

    /** The frame's view-projection matrix for the census, computed once per frame on first use. */
    float[] gpuTerrainCensusVp;

    long gpuTerrainCensusVpFrame = -1L;

    /**
     * The shadow stage's own view-projection slot (R-17 increment (iv)): the shadow stage
     * runs before the frame's terrain passes under the same frame id, with the light's
     * projection x modelView in place of the camera's, so its VP is cached apart from the
     * main stage's — a light VP composed into the shared slot would be read back by the
     * main stage's pass heads as the camera VP for the rest of the frame.
     */
    float[] gpuTerrainCensusVpShadow;

    long gpuTerrainCensusVpShadowFrame = -1L;

    /**
     * E10-b's drawing executor (item 723, {@link VulkanGpuTerrainDraw}): created lazily on
     * the first SOLID pass under {@code facet.vulkan.gpuTerrainCulling}, never when the
     * flag is off — the off path allocates, binds and records nothing for it.
     */
    /** Set when executor creation or its pass head failed once: it stays off rather than retrying per frame. */
    boolean gpuTerrainDrawFailed;

    /** The last frame the executor's pass head ran for; the pass head is once per frame, not per pass. */
    long gpuTerrainDrawFrame = -1L;


    // Tier-A terrain (new architecture, wave-2 cutover): the per-pass engines the
    // pass head armed for the current frame, keyed by pass identity. The map is
    // rebuilt when the frame id moves, so prepareFrame runs once per pass per frame.
    long terrainAArmedFrame = -1L;

    long terrainAArmedSlot = -1L;

    long terrainAArmedEpoch = -1L;

    /**
     * The recording epoch (T3 condition (2), INV-2c): how many times the
     * unified command buffer's current recording has been (re)started or
     * discarded. It advances when a recording is finished, when a fresh one
     * begins, and at every reset that discards the standing recording, so a
     * mid-frame split — the recovery and abandon paths — always lands the
     * next pass head in a new epoch. The Tier-A executors arm their
     * indirect streams under the epoch of the recording that produced them
     * and refuse to issue them into any other; the armed map below is keyed
     * by it for the same reason. It counts recordings, not submissions, and
     * is unrelated to the context's completed-submission epoch.
     */
    long recordingEpoch;

    /**
     * The shadow stage's own E10 census stream (E10 shadow preparation): a second
     * {@link VulkanGpuTerrainCensus} fed from the pack route's shadow stage. The shadow
     * population is collected under the light's view-projection, which the camera stream's
     * per-frame collection cannot hold (one plane set per frame), so the two streams never
     * share an instance. Created lazily on the first shadow stage under
     * {@code facet.vulkan.gpuTerrainCulling.shadowCensus}; never created while off.
     */
    /** The last frame the shadow census rollover ran for; once per frame, not per stage. */
    long shadowGpuTerrainCensusFrame = -1L;

    /** Set when shadow census creation failed once: the stream stays off rather than retrying. */
    boolean shadowGpuTerrainCensusFailed;

    /**
     * The shadow stage's own E10 executor arm (E10 shadow arm + issuance): a second
     * {@link VulkanGpuTerrainDraw} (pass ordinal 3, name {@code shadow}) fed from the pack
     * route's shadow stage. It collects, judges and dispatches generation (design section
     * 5.3 (c)); when this stage's program is on the GLSM region-table route, the pack loop
     * also issues its generated list as the stage's one draw (see
     * {@link GpuTerrainCulling#SHADOW_DRAW}). Created lazily on the first shadow stage
     * under {@code facet.vulkan.gpuTerrainCulling.shadowDraw}; never created while off.
     */
    /** The last frame the shadow arm's stage head ran for; once per frame, not per stage. */
    long shadowGpuTerrainDrawFrame = -1L;

    /** Set when shadow arm creation failed once: the arm stays off rather than retrying. */
    boolean shadowGpuTerrainDrawFailed;

    /** Whether this frame's shadow stage head recorded a generation dispatch (its arm is pending a route decision). */
    boolean shadowGpuTerrainDrawGenerated;

    /** This frame's pre-enumerated shadow visit count, as the stage head resolved it. */
    int shadowGpuTerrainDrawVisits;

    /**
     * The search context most recently noted through {@link #noteSearchContext} (E10-b
     * preparation): held here so a census created later in the frame still receives the
     * context of the lists being drawn, and forwarded to the census whenever it exists.
     */
    /** One {@code VkDrawIndexedIndirectCommand}: indexCount, instanceCount, firstIndex, vertexOffset, firstInstance. */
    /**
     * The within-leg equivalence check the plan's acceptance needs, and the reason it is a check rather than a picture.
     * <p>
     * Two legs of the same scene are not the same world - measured on this fixture, the section set differed 40 against
     * 53 and the presented frames by 35.5 %, which is bigger than the difference any submission change could produce.
     * So the indirect path, when {@code -Dfacet.vulkan.indirectCompare=true} is set, *also* enumerates the command
     * stream the direct loop would submit for the same batches - same count, same {@code (indexCount, firstIndex,
     * vertexOffset)} per command, same order - and both streams are folded into one checksum each. Equal counts and
     * equal checksums in a single leg is "identical submitted geometry and order" without a cross-boot caveat.
     */

    /** Folds one command's identity into a stream checksum, so order and content are both covered. */

    /** Batches that fell back to direct draws, and the last reason (a missing capability or a mixed index source). */

    /**
     * BH-10's histogram over the captured write masks: one slot per possible mask, index = the
     * {@code VK_COLOR_COMPONENT_*} nibble (0x0 = nothing written, 0x7 = RGB without alpha, 0xF = all four).
     * <p>
     * The last-mask field could only ever name one value, and the Fancy-cloud experiment needs to know <em>which</em>
     * masks were captured: the depth-only pass is exactly {@code 0x0}, so a run whose histogram holds only
     * {@code 0x7} (the GUI hover's alpha-masked highlight) says the depth-only pass was not in the frame at all -
     * the difference between "the mask reached the pipeline and changed nothing visible" and "the group this finding
     * is about never ran". Complete rather than bounded: 16 slots, no eviction.
     */
    final long[] colorMaskHistogram = new long[16];

    /**
     * Per-alpha-selector group counts, keyed primitively.
     * <p>
     * The draw loop counted these with {@code LinkedHashMap.merge(Integer, Long, ...)}: a Boxing Integer key, a fresh
     * Long per group and a lambda to add one, on every group of every window (~180 a frame). The map exists to print a
     * histogram, so the boxing is the entire cost of the instrument.
     */
    final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap alphaSelectorCounts =
            new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();


    /** Distinct references written to the push block, bounded: the game uses a handful (0.1, 0.5, 1/255, 0). */
    final it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet alphaReferenceValues =
            new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();

    /**
     * Batches a failed window flush puts back on the queue instead of throwing away.
     * <p>
     * The frame is abandoned either way, so nothing that was already recorded into it survives; but a group whose
     * recording never reached the queue has not been drawn, and clearing it here is what erased every entity and
     * held-item batch of the window - measured as {@code id4 28 accepted / 0 drawn} and {@code id9 228 / 0} with no
     * loss column in the per-format histogram to show it. Paired with the retained-batches counter
     * ({@code windowFlushRetainedBatches}): a group is either drawn or retained here - the flush seats no
     * longer drop, so the dropped-batches counter that once completed this pairing was removed with them
     * (drawpath audit DP-09).
     */
    String lastWindowFlushFailure = "none";

    /**
     * Ordering flushes that threw ({@code flushPendingBeforeGlDraw}'s catch), with their text and the batches they had
     * to drop. Bounded to the frame they happened in, for the same reason as the window-flush counters: this catch used
     * to latch the renderer for the whole session, and the user's loading screen was where it did.
     */
    String lastOrderingFlushFailure = "none";

    /** Ordering flushes skipped at a framebuffer replacement, and the batches the first of them had to drop. */
    int replaceBoundaryDropBatches;


    /**
     * Latches the stall from the context's device-loss fact (drawpath audit DP-17). The present path
     * observes a device loss first - a {@code VK_ERROR_DEVICE_LOST} from its acquire or present - and
     * routes it through the context's loss funnel, but the stall latch the resource-owning paths key
     * on is this class's own, and nothing carried the fact across: the frame loop kept recording and
     * presenting into the dead device, with only the present-failure counters moving. The present body
     * calls this at its head (so the frame about to be recorded sees the latch) and again after its
     * present attempt (so a loss that attempt itself observed is latched before the next frame). A
     * no-op while the context reports no loss, and after the latch has already fired.
     */
    void facet$noteStalledOnDeviceLoss() {
        if (!this.frame.gpuStalled && this.context != null && this.context.facet$isDeviceLost()) {
            this.frame.noteStalled();
        }
    }

    /** Inject a wait failure after this many waits; 0 disables. See the comment in waitForIdle. */
    static final int FAIL_IDLE_AFTER = Integer.getInteger("facet.vulkan.failIdleAfter", 0).intValue();

    /** The texture matrix the currently open group was accepted under; {@code null} for identity. */
    float[] currentGroupTexMatrix;

    /** The open texgen group's eye rows (NativeTexGen.eyeRows), or null for every other group. */
    float[] currentGroupTexGen;

    final float[] texGenScratch = new float[12];


    /** Groups drawn under a non-identity texture matrix - the glint and the renderer's own transforms. */
    int observedBlendSrc = -1;

    int observedBlendDst = -1;

    int currentGroupBlendSrc = -1;

    int currentGroupBlendDst = -1;

    static final boolean LIGHT_BIND_DIAGNOSTICS =
            DebugProps.bool("facet.vulkan.lightDiagnostics");

    int lightBindPrints;

    /** Set for reference captures: load the mod, run the fixture, install nothing, let OpenGL draw. */
    static final boolean REFERENCE_RENDER = DebugProps.bool("facet.vulkan.referenceRender");

    static final boolean TEXTURE_DIAGNOSTICS =
            DebugProps.bool("facet.vulkan.textureDiagnostics");

    final it.unimi.dsi.fastutil.ints.IntOpenHashSet diagnosedTextures =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    String blendOutlier;

    /** How many groups opened with each observed (src,dst) pair, so one run says whether they differ. */
    VulkanImmediateParticleRecordsPipeline descriptorProbe;

    /**
     * Flushes made by the world-to-GUI ordering rule in {@link #endWorldPass()} - the counter that names the rule.
     * <p>
     * A run with pending world-pass groups at the boundary prints a non-zero value here and the groups are drawn
     * before the GUI stage's depth-writing quad; without the rule the same groups were drawn afterwards and silently
     * failed their depth test while still counting as drawn.
     */

    // ---- the coalesced font glyph batch (task-59) ----------------------------------------------------------------
    //
    // 1.12.2's FontRenderer issues one tessellator.draw() per character, so every glyph was one window, one quad and
    // one submitImmediateBatch call - 1,012,751 of them in the user's session, 47,246 ms inside that call, 46.6 us per
    // glyph, all of it the per-call constant (state capture, state key, registry lookup, prepareImmediate, group key,
    // group creation, mesh append) recomputed for four vertices.
    //
    // The backend owns the pending run; the font appends to it. Ordering is safe by construction because the run is
    // flushed at the ENTRY of every other submission and at every group/pass/frame boundary, so held quads are always
    // appended before anything that came after them - never after. The counters say how each run went out, because a
    // batching that silently changed ordering is exactly the class of change this project has been bitten by.
    /**
     * The batching is unconditional.
     * <p>
     * It is 16x cheaper per glyph (the user's session with it on: 275,503 quads in 1,014 ms = 3.7 us per quad, against
     * 59 us with it off). It used to garble text, and the mechanism was that {@code submitImmediateBatch} captures the
     * bound texture and the matrices at *submission* time: a run flushed at an intervening submission - which is what
     * happens around the menu's buttons - was drawn with the intervening draw's texture and transform, while a run
     * flushed at a boundary (the footer text, drawn last) was correct. `facet$flushPendingFontBatch` now applies the
     * state the run was appended under and restores it afterwards, and the menu text is legible with the batching on
     * (compositor capture, jar 64923c0a: every button label, the splash line and the copyright line).
     */

    /**
     * The capture-side per-string font buffer's flush, run at the top of {@link #facet$flushPendingFontBatch}: the
     * capture accumulates a string's glyphs itself and hands them over in one append, so every point that would
     * flush this run must first pull in whatever the capture is still holding.
     */
    Runnable fontPreFlush;


    /** Registers the capture's pre-flush hook; invoked with {@code null} to clear it. */
    public void facet$setFontPreFlush(Runnable hook) {
        this.fontPreFlush = hook;
    }


    /** Wires the capture's "holding glyphs" probe so the state-change boundary can skip a flush that cannot matter. */
    public void facet$setFontCaptureWork(java.util.function.BooleanSupplier probe) {
        this.fontBatch.facet$setFontCaptureWork(probe);
    }


    /**
     * The glyph capture's own counter summary, wired by the capture so a leg can read it.
     * <p>
     * The capture prints {@code FACET_FONT_GLYPH_SUMMARY} from a JVM shutdown hook, and a shutdown hook's stdout is
     * not in the log (measured on leg {@code r39a-gate}: the line appears in no file of the run). That left the font
     * path's size unreadable from a leg even though the JFR census attributes 8.9% of a world frame to it - so "the
     * font path is cheap" and "no leg could see the font path" were the same absence. This is the same summary at the
     * one point a leg is guaranteed to reach while the log is still open: world teardown.
     */
    java.util.function.Supplier<String> fontCaptureSummary;


    /** Registers the capture's summary supplier; invoked with {@code null} to clear it. */
    public void facet$setFontCaptureSummary(java.util.function.Supplier<String> supplier) {
        this.fontCaptureSummary = supplier;
    }

    /** Diagnostic only: reading GL back per batch to compare against the mirror. Off in the normal path. */
    static final boolean MATRIX_DIAGNOSTICS =
            DebugProps.bool("facet.vulkan.matrixDiagnostics");

    /**
     * Diagnostic only: the per-group projected NDC bounds that {@link #reportGroupBounds} computes.
     * <p>
     * That method is the instrument a "geometry drawn in the wrong place" defect wants - vertex 0 cannot tell
     * "projects on-screen but is rejected by the depth test" from "never enters an accepted group", while the bounds
     * over the whole group can - and it had no caller. It is called here behind this switch so the default output is
     * exactly what it was: with the switch off, nothing calls it and no line is printed.
     * <p>
     * {@code -Dfacet.vulkan.groupBoundsFormat=<id>} reports one layout instead of every layout (which is what one
     * wedged frame needs: 8000 groups of every format bury the six that matter), and
     * {@code -Dfacet.vulkan.groupBoundsCount=<n>} raises the six-sample cap.
     */
    static final boolean GROUP_BOUNDS_DIAGNOSTICS =
            DebugProps.bool("facet.vulkan.groupBounds");

    static final int GROUP_BOUNDS_FORMAT =
            Integer.getInteger("facet.vulkan.groupBoundsFormat", -1).intValue();

    /**
     * The layouts {@link #reportGroupBounds} reports, from {@code groupBoundsFormat} as a comma-separated list.
     * <p>
     * A single id was enough while one question was being asked of one family. The sky is not one family: the sun and
     * the moon are {@code POSITION_TEX} (6) while the sky dome and the horizon plane are {@code POSITION} (7), and a
     * filter that can only name one of them hides whichever the artefact turns out to belong to - which is what
     * happened here. {@code -1} still means every layout.
     */
    static final boolean[] GROUP_BOUNDS_FORMATS = groupBoundsFormats();

    static boolean[] groupBoundsFormats() {
        if (GROUP_BOUNDS_FORMAT < 0) {
            return null;
        }
        boolean[] wanted = new boolean[VulkanImmediateFormats.COUNT + 1];
        for (String part : System.getProperty("facet.vulkan.groupBoundsFormat", "").split(",")) {
            try {
                int id = Integer.parseInt(part.trim());
                if (id >= 0 && id < wanted.length) {
                    wanted[id] = true;
                }
            } catch (NumberFormatException notAnId) {
                // An unreadable entry narrows nothing; the ids that did parse still apply.
            }
        }
        boolean any = false;
        for (boolean value : wanted) {
            any |= value;
        }
        return any ? wanted : null;
    }

    static boolean wantedGroupBoundsFormat(int formatId) {
        return GROUP_BOUNDS_FORMATS == null
                || (formatId >= 0 && formatId < GROUP_BOUNDS_FORMATS.length && GROUP_BOUNDS_FORMATS[formatId]);
    }

    static final int GROUP_BOUNDS_LIMIT =
            Integer.getInteger("facet.vulkan.groupBoundsCount", 200).intValue();

    /**
     * First frame {@code FACET_GROUP_BOUNDS} reports, so the bounded line budget reaches the frame under test.
     * <p>
     * {@code -Dfacet.vulkan.groupBoundsMinFrame=<n>}, default 0 (no filter). Measured need: a probe with
     * {@code groupBoundsFormat=2,5,6,7,10 groupBoundsCount=400} spent all 400 lines on the loading screen and produced
     * zero world-frame samples, which is the measurement that says the cap alone cannot reach the world. The filter is
     * checked before the cap for the same reason the format filter is.
     */
    static final long GROUP_BOUNDS_MIN_FRAME =
            Long.getLong("facet.vulkan.groupBoundsMinFrame", 0L).longValue();

    /**
     * Whether {@code FACET_GROUP_BOUNDS} reports only the groups created inside the HUD's drawing function.
     * {@code -Dfacet.vulkan.groupBoundsGuiOnly=true}; see its filter in {@code reportGroupBounds}.
     */
    static final boolean GROUP_BOUNDS_GUI_ONLY =
            DebugProps.bool("facet.vulkan.groupBoundsGuiOnly");

    /**
     * How many frames report the groups created inside the HUD's own drawing function.
     * <p>
     * {@code -Dfacet.vulkan.hudCaptureFrames=<n>}, default 0 (off). The missing HUD needed this and no existing line
     * could answer it: {@code FACET_TARGET_IMAGE} reports one line per <b>distinct identity</b> for the whole run, so
     * an identity that is bound from the loading phase onwards is reported once, with the texture the loading phase drew
     * - measured on leg r212-world-hud13, where the line that was read as "the GUI family's identity" (textures 46, 9)
     * is in fact the vanilla {@code LoadingScreenRenderer}'s own framebuffer (its dirt background and its font) and the
     * world-phase HUD never appeared in any line. This reports every group created while {@code FramePassTimings}'s
     * {@code gui} bracket is open - {@code GuiIngameMixin} brackets Forge's {@code func_175180_a} - with the identity,
     * the routing that identity's draws take, the image that route names, the format, the texture, the batch count, the
     * captured projection's diagonal and the group's viewport. Those five together separate "the HUD's batches never
     * arrive", "they arrive under an identity whose route is a pair" and "they arrive at the frame image with a
     * projection that puts them outside it".
     */
    static final int HUD_CAPTURE_FRAMES =
            Integer.getInteger("facet.vulkan.hudCaptureFrames", 0).intValue();

    /**
     * First frame {@code FACET_HUD_GROUP} reports, so the bounded budget reaches the world.
     * <p>
     * {@code -Dfacet.vulkan.hudCaptureMinFrame=<n>}, default 0. Measured need, first run of the probe (leg
     * r212-world-hud17, {@code hudCaptureFrames=3}): all three frames were frames 1-3 - the loading phase, where the
     * HUD's two groups are the vignette alone - so the world's HUD was never reported. Same rule, and the same reason,
     * as {@code groupBoundsMinFrame}.
     */
    static final long HUD_CAPTURE_MIN_FRAME =
            Long.getLong("facet.vulkan.hudCaptureMinFrame", 0L).longValue();

    /** Frames {@link #HUD_CAPTURE_FRAMES} has already reported, and the last frame it reported. */
    int hudCaptureFramesReported;

    long hudCaptureLastFrame = -1L;

    /**
     * Item 312's P0 measurement: how many frames report the HUD group census and run partition.
     * <p>
     * {@code -Dfacet.vulkan.hudP0Frames=<n>}, default 0 (off). The HUD cache design's gates G1-G4 are
     * stated in numbers no existing line prints: the flush's group-proportional microseconds, the
     * cacheable share of the HUD's groups under the exclusion rules, and the run count a layer would
     * face. This census counts the groups closed while the {@code gui} bracket is open (the same vantage
     * as {@link #facet$reportHudGroup}), classifies each against E1-E5 and the F1 replace reading in
     * {@link HudP0Census}, and pairs each gui flush window's wall time with the group count it recorded
     * so the flush cost can be fitted rather than guessed. It draws nothing and changes nothing.
     */
    static final int HUD_P0_FRAMES =
            Integer.getInteger("facet.vulkan.hudP0Frames", 0).intValue();

    /** First frame {@code FACET_HUD_P0} reports; same loading-phase reason as {@link #HUD_CAPTURE_MIN_FRAME}. */
    static final long HUD_P0_MIN_FRAME =
            Long.getLong("facet.vulkan.hudP0MinFrame", 0L).longValue();

    /** The frame the P0 census is accumulating, its accumulator, and how many frames it has reported. */
    long hudP0FrameId = -1L;

    HudP0Census.Frame hudP0Frame;

    int hudP0FramesReported;

    boolean hudP0SummaryPrinted;

    /** Flush-window (groups, nanos) pairs for the G1 fit, accumulated across the whole census. */
    final HudP0Census.FlushRegression hudP0FlushFit = new HudP0Census.FlushRegression();

    /** Running totals across reported frames, so the summary line states the G3/G4 inputs directly. */
    long hudP0TotalGroups;

    long hudP0TotalCacheable;

    long hudP0TotalCacheableStrict;

    long hudP0TotalRuns;

    long hudP0TotalRunsStrict;

    long hudP0TotalVertices;

    long hudP0TotalVertexBytes;

    /**
     * Diagnostic only: the rotations the mirror applied since this frame's camera boundary, oldest first.
     * <p>
     * A group's model-view is the camera base times whatever {@code GlStateManager.rotate} calls the pass made on top
     * of it, so a quad drawn in the wrong place can be a wrong base, a rotation that never arrived, one that arrived
     * twice, or one that landed on the other matrix stack. The base alone cannot tell those apart. This log, printed
     * beside the group's own model-view, is what does - and it is the measurement the sky defect needs, because the
     * only thing between the camera and the sun/moon quads is two rotations that the group's matrix should contain.
     * Bounded, so a frame that rotates a thousand models cannot grow it.
     */
    static final int ROTATION_LOG_LIMIT = 12;

    final java.util.ArrayDeque<String> rotationLog = new java.util.ArrayDeque<String>();

    /** The rotations in {@link #rotationLog} at the moment the current group's matrices were captured. */
    String currentGroupRotations = "";

    /**
     * Diagnostic only: {@code FACET_IMMEDIATE_ENQ} for every group instead of the first eight.
     * <p>
     * The first eight groups belong to the loading screen, so a run could not say which matrices the frame the defect
     * is in was drawn with. Off by default, and {@code -Dfacet.vulkan.enqFormat=<id>} narrows it to one layout.
     */
    static final boolean ENQ_ALL_GROUPS =
            DebugProps.bool("facet.vulkan.enqAll");

    static final int ENQ_FORMAT =
            Integer.getInteger("facet.vulkan.enqFormat", -1).intValue();

    /** Lines of {@code FACET_DRAW_SITE}, the draw-moment companion of {@code FACET_IMMEDIATE_ENQ}. */
    static final int DRAW_SITE_LIMIT =
            Integer.getInteger("facet.vulkan.drawSiteLines", 16).intValue();

    /** First frame {@code FACET_DRAW_SITE} reports, so a world-frame draw site is reachable with a bounded line count. */
    static final long DRAW_SITE_MIN_FRAME =
            Long.getLong("facet.vulkan.drawSiteMinFrame", 0L).longValue();

    /**
     * Whether {@code FACET_DRAW_SITE} is on, from {@code -Dfacet.vulkan.drawSite=true}.
     *
     * <p>It used to be reachable only through the enqueue switches ({@code enqAll} plus {@code enqFormat}), which
     * made it awkward to use for exactly the question it answers: {@code enqFormat} filters the enqueue line too, so
     * asking for one format's draws also silenced every other format's enqueue. Measured this round - with
     * {@code enqFormat=7} the log held only the eight first-8 enqueue lines and no draw sites at all. Its own switch
     * and its own format filter leave the enqueue lines alone and change no default.
     */
    static final boolean DRAW_SITE_ENABLED =
            DebugProps.bool("facet.vulkan.drawSite");

    /** One layout's draws, from {@code -Dfacet.vulkan.drawSiteFormat=<id>}; negative means every layout. */
    static final int DRAW_SITE_FORMAT =
            Integer.getInteger("facet.vulkan.drawSiteFormat", -1).intValue();

    /** Lines of {@code FACET_WINDOW_DRAW}, the identity -> image line. */
    static final int WINDOW_DRAW_LIMIT =
            Integer.getInteger("facet.vulkan.windowDrawLines", 6).intValue();

    /** First frame {@code FACET_WINDOW_DRAW} reports, for the same reason as {@link #DRAW_SITE_MIN_FRAME}. */
    static final long WINDOW_DRAW_MIN_FRAME =
            Long.getLong("facet.vulkan.windowDrawMinFrame", 0L).longValue();

    int crossPassComparisonsSkipped;

    boolean mirrorMidSetup;

    int midSetupComparisonsSkipped;

    String worstModelViewSample;

    static String fmt3(double value) {
        return String.format(java.util.Locale.ROOT, "%.2f", value);
    }

    int derivedProjections;

    int derivedProjectionRefusals;

    boolean derivedProjectionPending;

    int derivedProjectionComparisons;

    float derivedProjectionDelta = -1.0f;

    String derivedProjectionWorst;

    int derivedWriteIdentity;

    int derivedCompareIdentity;

    int lastMatrixMode = -1;

    final int[] loadIdentityByMode = new int[3];

    final int[] matrixModeCallsByMode = new int[3];

    int loadIdentityWhilePending;

    /** Per-channel counters: which mirror actually reaches the backend is measured, not assumed. */
    int frustumCalls;

    /**
     * The GLU channel: calls that reached the mirror, calls that could not, and the distinct shapes they installed.
     * <p>
     * {@code gluPerspective} is the one projection step no {@code GlStateManager} hook can carry, so these counters
     * say whether the channel is live at all: a zero with sky draws in the frame means the call never arrived here,
     * and a non-zero one with the identity still at the sky draw means it arrived and did not take. The shapes bound
     * the census line to one line per distinct projection rather than one per frame.
     */
    int mirroredGluPerspectives;

    int skippedGluPerspectives;

    final java.util.Set<String> gluPerspectiveShapes = new java.util.LinkedHashSet<String>();

    final java.util.Set<String> gluPerspectiveSkips = new java.util.LinkedHashSet<String>();

    int matrixModeCalls;

    int loadIdentityCalls;

    /**
     * Binds the hook skipped because the mirror already held the name. Counted here rather than in the mixin so it
     * prints in the same summary as {@code bindTextureCalls} (the forwards) and {@code immediateStateCalls} (every
     * mirror call): the chain's size is then visible in every leg instead of only in the bounded
     * {@code FACET_UNIT_BIND} lines, which is the reading that hid the per-glyph arrivals once already.
     */
    VulkanTextureRegistry textureRegistry;

    /**
     * The direct-GL converter's Vulkan sink and its attachment slab (S4): created once, with
     * the one texture registry, at {@code CopyReadSide.facet$registry()} and installed into
     * the converter's executor there. The frame bridge that feeds it binds when the fixed
     * four-stage core lands (S3-b integration).
     */
    VulkanDirectGlSink directGlSink;

    org.soutalab.facet.vulkan.hal.TransientAttachmentSlab directGlAttachmentSlab;

    int pendingImmediateIndices;

    /**
     * Immediate geometry grouped by the projection/model-view pair it was built with.
     * <p>
     * A diagnostic measured why this is required: Minecraft changes those matrices several times per frame (world
     * perspective, GUI ortho, identity), and a group whose first batch arrived under a different projection came out
     * with an identity projection and an NDC x of -100 - geometry far off-screen. One mesh and one draw per matrix
     * pair is a correctness requirement, not an optimisation.
     */
    final java.util.List<ImmediateGroup> immediateGroups = new java.util.ArrayList<ImmediateGroup>();

    VulkanDynamicMesh currentImmediateMesh;

    RetainedGeometryCache retainedGeometry;

    LeasedResource.Lease<VulkanDynamicMesh> currentGeometryLease;

    /** CPU time spent in the frame's own fence wait: the serialisation OPT-08's second step (two frames in flight) targets. */
    final float[] currentGroupProjection = new float[16];

    final float[] currentGroupModelView = new float[16];

    /** The four-float scratch {@code GL_CURRENT_COLOR} is read into, reused across groups rather than alloc/freed. */
    final java.nio.FloatBuffer colourScratch = org.lwjgl.system.MemoryUtil.memAllocFloat(4);

    /** Reusable 1-element structs for {@link #facet$setGroupViewport}, avoiding per-change MemoryStack+wrapper alloc. */


    /** The nine-float working matrix {@link #facet$lightParams} inverts the modelview's upper 3x3 into. */
    final float[] lightInverseScratch = new float[9];

    /**
     * The nine rotation floats {@link #facet$lightParams} reads, copied out of the modelview by
     * {@link ModelReplayInputCache#copyRotation}: the payload's only geometric input, named in one place rather than
     * read out of a sixteen-float matrix in two of them.
     */
    final float[] lightRotationScratch = new float[9];

    /** Shared immutable white for a group whose GL colour read failed; only ever read, never written. */
    static final float[] WHITE_GROUP_COLOR = {1.0f, 1.0f, 1.0f, 1.0f};

    /**
     * True when this group's vertices are baked with each batch's own modelView on append and the recorded modelView
     * is identity (OPT-18b). Only normal-free, unlit, unfogged formats under an axis-aligned matrix qualify: for them
     * {@code x' = sx*x + tx} in single precision is the product the shader would compute anyway, so a batch that
     * would have split on a different GUI matrix can still join this group.
     */
    boolean currentGroupPreTransformed;

    boolean currentGroupUsed;

    /**
     * The caller stack of the offer that opened the current group, captured only while the R-118 GUI
     * draw census is enabled ({@link GuiDrawCensus#ENABLED}); null in every other run, and read by the
     * census note at close. Captured at creation rather than close so the stack names the drawing
     * caller, not the state change that happened to close the batch.
     */
    String currentGroupCensusStack;

    /**
     * The open group's flush-accounting stamp (flight A1): decided where the group is created, read by the
     * accept path's counter addition in the same call, and copied onto the group at close. A separate scratch
     * rather than a read of the group-to-be because the addition runs before the group object exists.
     */
    boolean currentGroupIndexFlushExempt;

    int currentGroupFormatId;

    /**
     * The open group's GL draw mode, stamped onto the group at close ({@link ImmediateGroup#drawMode}).
     * Part of the group's identity since Stage 5 stage 6: the split predicate compares it, so a group
     * never mixes modes and the draw side can re-expand a non-quad group by its one mode. Lines already
     * split through the state key's line bit; this term is what separates the remaining modes (a
     * TRIANGLES batch from a TRIANGLE_STRIP batch of the same format and state, which used to merge
     * into one group whose mesh held both expansions concatenated).
     */
    int currentGroupDrawMode;

    /**
     * The point size the open group was opened under: the raw GL_POINT_SIZE of the offer that opened it.
     * The split predicate compares it for point batches, the close stamps it onto the group, and the push
     * block writer clamps it into the record pad. 1.0 while no point group is open.
     */
    float currentGroupPointSize = 1.0F;

    /**
     * The open group's effective line width (see {@link ImmediateGroup#lineWidth}): computed once per
     * line batch on the accept path, compared by both merge predicates, stamped onto the group at
     * close. 1.0 for a group of any other mode, which is what makes the comparison a plain group-state
     * term like the draw mode's.
     */
    float currentGroupLineWidth = 1.0F;


    int[] currentGroupState = new int[7];

    /**
     * The registry records the open group was built against. A texture re-created under the same GL name is a
     * different object - and a different descriptor - which is what the slow path's prepared-object comparison
     * catches; the fast path compares the records themselves for the same effect. {@code currentGroupLightmapImage}
     * is the same for the lightmap the lightmap-bearing formats' descriptors name.
     */
    org.soutalab.facet.vulkan.VulkanGlTexture currentGroupTextureImage;


    /**
     * The stub's upload serial for the open group's texture, captured where the group's mirror was resolved.
     * <p>
     * The fast merge used to gate on {@code VulkanTextureRegistry.captureStore().textureWriteEpoch()} alone, and that epoch is <em>global</em>:
     * every texture write anywhere moves it. The question the merge actually asks is whether the group's own texture was
     * written since its mirror was taken, and in a world scene the global epoch moves constantly - water, lava, fire,
     * chests and every animated mob re-upload something every frame - so the merge was refused for writes to textures
     * the group does not sample. Measured on leg {@code r39a-dist}: 894,800 of 2,005,142 offers merged (44.6%), and
     * {@code partCalls} shows the slow path's supply and prepare running on 51% of offers.
     * <p>
     * The per-texture serial is the same fact the supply path itself uses ({@code textureUploadSerial} is two map gets),
     * and it is read only when the global epoch moved, so the common case stays one field compare.
     */
    long currentGroupTextureSerial = Long.MIN_VALUE;


    /**
     * The draw records an indirect immediate run reads (architecture 11.13), held since Stage 5
     * stage 3 by the unified {@link InstanceDataStore}: one descriptor set per frame slot over
     * slices of the frame-linear ring, selected per window for the frame slot being built. Created
     * on the first converted window; null when its descriptor objects could not be created, which
     * keeps the per-group path.
     */
    InstanceDataStore drawRecords;


    /** Lock for the record store's first creation: the creation path runs on the prewarm thread too. */
    final Object drawRecordsLock = new Object();


    /**
     * {@return whether the draw-record store exists, creating it on first use}.
     * <p>
     * The store used to be created only at a window's start, but since Stage 5 S5-3 the particle family's
     * pipelines are built against its descriptor layout on the creation path - prepare, the prewarm's
     * creation actions and the descriptor probe - which can all run before the first window. The creation
     * is the window's own; a device that cannot give the store answers false, and the caller refuses by
     * name rather than building a pipeline whose layout lacks the records set.
     */
    boolean facet$ensureDrawRecords() {
        if (this.drawRecords != null) {
            return true;
        }
        synchronized (this.drawRecordsLock) {
            if (this.drawRecords == null) {
                this.drawRecords = InstanceDataStore.create(this.context);
            }
        }
        return this.drawRecords != null;
    }


    /**
     * {@code -Dfacet.vulkan.indirectImmediate=true}: record opaque textured and lit item groups as records plus
     * indirect commands, one command per group and one call per material run.
     * <p>
     * Off, and measured off: an A/B on the Susy world leg (2026-10-31, rc.12) read warm P50 2.391 ms with per-group
     * draws and 2.444 ms with the flag on - the run formation and its record buffer cost more CPU than the binds it
     * replaces at this scene's group count, and the draw count it saves is small next to the flush path's. The javadoc
     * here used to say "on by default", which the code has never been.
     */
    /**
     * {@code -Dfacet.vulkan.drawStateCensus=true}: the command state a colour group is actually drawn with.
     * <p>
     * {@code FACET_GROUP_BOUNDS} reports what was <em>captured</em> with the group; {@code facet$setGroupViewport}
     * is where that rectangle becomes the Vulkan viewport and scissor, after the clip intersection and after the dedup
     * against the previous group. Nothing printed the values that survive that conversion, so a group whose captured
     * box is right and whose applied box is empty read exactly like a group that was never clipped - which is the one
     * remaining group-unit difference between the invisible highlight and its visible neighbours. Four lines per side:
     * the RGB-only write mask (the highlight's) and the full mask (its neighbours', which are visible).
     */
    static final boolean DRAW_STATE_CENSUS = DebugProps.bool("facet.vulkan.drawStateCensus");

    static final long DRAW_STATE_MIN_FRAME =
            Long.getLong("facet.vulkan.drawStateMinFrame", 8L).longValue();

    int drawStateCensusRgbOnly;

    int drawStateCensusFull;

    /**
     * The immediate families' record-reading pipelines and their creation dispatch (Stage 5
     * stage 6); see {@link ImmediateRecordsPipelines}. The prepare branches resolve a group's
     * twin here, and the prewarm's creation actions build through the same dispatch.
     */
    final ImmediateRecordsPipelines recordsPipelines = new ImmediateRecordsPipelines(this);


    /** The non-quad emitter, built over the batch ring and rebuilt when the ring is recreated. */


    /**
     * The batch emitter (monolith split Phase B4): Stage 5 stage 4's batch capture and segment
     * execution, the direct twin draws and the pending-immediate drain. Pure extraction - the
     * recorder keeps one-line delegations under the original signatures.
     */
    final Lane2BatchEmitter batchEmitter = new Lane2BatchEmitter(this);

    final org.soutalab.facet.vulkan.batch.BatchPlanExecutor batchExecutor =
            new org.soutalab.facet.vulkan.batch.BatchPlanExecutor();

    /** Whether a capture segment is open (a beginFrame whose endFrame has not run yet). */


    /** Ordered population of an open batch segment: no ordered capture yet. */
    static final int BATCH_ORDERED_NONE = 0;

    /** Ordered population of an open batch segment: world-space, distance-keyed (stage 3). */
    static final int BATCH_ORDERED_WORLD = 1;

    /** Ordered population of an open batch segment: distanceless (GUI bracket / font runs). */
    static final int BATCH_ORDERED_PLAIN = 2;


    /** Pipeline keys for the batcher, interned per record-reading twin object. */


    /** What each interned pipeline key binds: the twin's handles and family. */


    /** The state tuples interned in the open segment; the list index is the state key (DrawSortKey packs 8 bits). */


    /** The per-texture bindings captured in the open segment, by GL texture name. */


    long batchDroppedDraws;

    long batchDiscardedSegments;

    /**
     * R-111 closed-buffer record attempts: how often a record call reached a seat guarded
     * on the frame command buffer's recording state and found it not recording - the
     * in-process half of the {@code commandBuffer-recording} VUID family, whose validation
     * messages carry neither the buffer handle nor the frame id, so the census could not
     * separate never-begun from already-ended statically. The window ruled on the guard
     * (Q12, and Q5-3 for the S1 dispatch and the timestamp writers, filed as R-120): the
     * caller seats hold the main contract (they skip span and body together), and these
     * hooks are the defense guard behind them - a firing counts and remembers the attempt
     * and suppresses the write, so a contract violation surfaces on these counters instead
     * of as a specification violation at the driver. The state the guards read is
     * {@code commandState.recording()}, the canonical tracker (Q12-3); the coordinator's
     * {@code frameBufferOpen} flag is the frame-level acceptance window and parts from
     * the tracker on the abandon seats, so it is not the guards' source. The span-writer
     * pair counts every named span, the pack pair files on the same counters under its
     * own site names, the by-name pair below only the two fixed-stage names the census
     * bursts came from, and the two entry counters sit on the callers of the cull / HiZ
     * record bodies (the bodies hold no coordinator and cannot read the frame state).
     * Always on, no property: the hooks ride the permanent timestamp path and cost a
     * comparison on a path that only stands when the buffer is closed.
     */
    long tsClosedBeginAttempts;

    long tsClosedCloseAttempts;

    long tsClosedCloseCullAttempts;

    long tsClosedCloseHizAttempts;

    long cullClosedAttempts;

    long hizClosedAttempts;

    /** The frame timestamp writers' closed attempts (R-101): gpuMark and the frame-end pair. */
    long timestampClosedAttempts;

    /** The most recent closed attempt's tuple, overwritten per attempt (no ring). */
    long tsClosedLastFrame;

    int tsClosedLastSlot;

    String tsClosedLastSite;

    long tsClosedLastEpoch;

    /** The second state tracker's reading at the last attempt: the two can disagree. */
    boolean tsClosedLastCmdRecording;

    /** Remembers one closed-buffer record attempt's tuple for the R-111 summary keys. */
    void facet$noteClosedRecordAttempt(String site) {
        this.tsClosedLastFrame = this.frame.frameId;
        this.tsClosedLastSlot = this.frame.frameSlot;
        this.tsClosedLastSite = site;
        this.tsClosedLastEpoch = this.recordingEpoch;
        this.tsClosedLastCmdRecording = this.frame.commandState != null && this.frame.commandState.recording();
    }


    /** What a batch pipeline key binds: one record-reading twin's handles, and its family shape. */


    /** {@code -Dfacet.vulkan.pumpBeforePresent=true}: service SDL's queue immediately before the present. */
    static final boolean PUMP_BEFORE_PRESENT = DebugProps.bool("facet.vulkan.pumpBeforePresent");

    /** Frame-target recreations refused because a recording was open; each is retried on the next recording. */
    long frameTargetRecreationDeferred;

    /** {@code -Dfacet.vulkan.debugFullscreenAfterFrames=N}: ask SDL for fullscreen on the Nth present (debug only). */
    static final int DEBUG_FULLSCREEN_AFTER_FRAMES =
            Integer.getInteger("facet.vulkan.debugFullscreenAfterFrames", -1);

    int debugFramesPresented;

    boolean debugFullscreenAsked;

    /**
     * {@code -Dfacet.vulkan.debugResizeAfterFrames=N} with {@code -Dfacet.vulkan.debugResizeTo=WxH}: ask SDL to
     * resize the window once, which is the surface-extent change that rebuilds the swapchain. The launcher's own death
     * happened on exactly that transition (fullscreen at a size the window was not created at), and the isolated
     * compositor never produces it by itself - its output matches the window it opened.
     */
    static final int DEBUG_RESIZE_AFTER_FRAMES =
            Integer.getInteger("facet.vulkan.debugResizeAfterFrames", -1);

    static final String DEBUG_RESIZE_TO = System.getProperty("facet.vulkan.debugResizeTo", "");

    int debugFramesSeen;

    boolean debugResizeAsked;

    void facet$debugMaybeResize() {
        if (DEBUG_RESIZE_AFTER_FRAMES < 0 || this.debugResizeAsked || DEBUG_RESIZE_TO.isEmpty()) {
            return;
        }
        if (++this.debugFramesSeen < DEBUG_RESIZE_AFTER_FRAMES) {
            return;
        }
        String[] parts = DEBUG_RESIZE_TO.split("x");
        if (parts.length != 2) {
            return;
        }
        this.debugResizeAsked = true;
        long window = FacetWindow.sdlWindowPointer();
        if (window == 0L) {
            return;
        }
        int width = Integer.parseInt(parts[0].trim());
        int height = Integer.parseInt(parts[1].trim());
        boolean ok = org.lwjgl.sdl.SDLVideo.SDL_SetWindowSize(window, width, height);
        System.out.println("[Facet] FACET_DEBUG_RESIZE frames=" + this.debugFramesSeen + " to=" + width + "x"
                + height + " ok=" + ok + " (the surface-extent change that rebuilds the swapchain)");
    }


    /**
     * The frame-stats report's switch, resolved through {@link HarnessConfig} like every other repeating
     * instrument's: {@code frameStats=true} in the harness file, or the legacy
     * {@code -Dfacet.vulkan.frameStats=true} spelling with the master switch on. It used to be a raw
     * {@code Boolean.getBoolean} read here, which the harness file could not name at all - the audit and
     * re-measurement runs that set it in the file printed no FACET_FRAME_STATS lines for exactly that
     * reason. When on: report the real interval between completed frames, once every 120 frames. Each
     * bracketed section can be short while the delivered rate is low, and that gap is what a user sees as
     * low FPS, so it is measured on the frame boundary instead of inferred from the sections.
     */
    static final boolean FRAME_STATS = HarnessConfig.bool("frameStats", false);

    /** Read once: these are consulted on frame and loading paths, not at startup only. */
    static final boolean HANDOFF_TIMINGS = DebugProps.bool("facet.vulkan.handoffTimings");

    static final String FRAME_DUMP_DIR = HarnessConfig.path("frameDumpDir");

    /**
     * On/off probes and the frame-dump cadence: consulted on present paths, so resolved once rather
     * than per frame. The mirror-dump family's one switch is {@code -Dfacet.vulkan.mirrorDump=<dir>}
     * with the value semantics {@link VulkanGlTexture#mirrorDumpConfigured()} defines (set and
     * non-empty); this field used to be an existence test on that property, so naming it at all - even
     * {@code =false}, even empty - turned the splash and box probes' readbacks on while the dumps they
     * feed wrote nothing (bughunt 09-03). The separate {@code -Dfacet.mirrorDump} key (held in
     * {@code CopyReadSide} with the probe) is not a switch: it is the probe spec naming which mirrors
     * {@code facet$mirrorProbe} dumps.
     */
    static final boolean MIRROR_DUMP_ON = VulkanGlTexture.mirrorDumpConfigured();

    static final int FRAME_DUMP_EVERY = HarnessConfig.integer("frameDumpEvery", 60);

    static final int FRAME_DUMP_COUNT = HarnessConfig.integer("frameDumpCount", 0);

    int frameIntervalCount;

    void facet$noteFrameBoundary(String where) {
        if (!FRAME_STATS) {
            return;
        }
        this.owner.frameStats.facet$frameStatsReport(where);
    }


    /** {@code -Dfacet.vulkan.windowDiag=true}: report what SDL and the Display shim say the window is, once a second. */
    static final boolean WINDOW_DIAG = DebugProps.bool("facet.vulkan.windowDiag");

    int windowDiagFrames;


    /** Index the group being accepted will carry into the shared array; -1 when it has none. */
    int currentGroupTextureIndex = -1;

    long textureIndexHits;

    long textureIndexMisses;

    org.soutalab.facet.vulkan.VulkanGlTexture currentGroupLightmapImage;


    /** The last colour array handed to a group; read-only after capture, so equal colours may share it. */
    float[] lastGroupColorArray;


    /** {@return the captured colour, reusing the previous array while every component matches}. */
    float[] groupColor(float red, float green, float blue, float alpha) {
        float[] last = this.lastGroupColorArray;
        if (last != null && last[0] == red && last[1] == green && last[2] == blue && last[3] == alpha) {
            return last;
        }
        float[] fresh = new float[] {red, green, blue, alpha};
        this.lastGroupColorArray = fresh;
        return fresh;
    }

    /**
     * The fog state at the moment the group was opened, beside {@code currentGroupState} and
     * {@code currentGroupModelView} and for the same reason.
     * <p>
     * Read at close time instead, it was the state of whatever the renderer had reached by then: {@code
     * RenderGlobal.renderSky} enables fog for the sky dome and disables it again a few statements later
     * ({@code RenderGlobal.java:1337} and {@code :1354}), so a group that was offered under fog and closed after the
     * disable came out with {@code fog == null} and the shaders' fog branch a no-op. Measured on the sky dome: the
     * band kept the dome's own flat colour (120,167,255) in both the fog-on and the fog-off leg, where vanilla ramps
     * to the fog colour (179,207,255) - i.e. the flag made no difference to the picture at all.
     */
    float[] currentGroupFog;

    /** The clip rectangle captured with the open group, or null when glScissor had not been called. */
    int[] currentGroupScissor;

    /** The previous group's clip rectangle; equal rectangles share it, as the colour and matrix captures do. */
    int[] lastGroupScissorBox;

    /** Whether the clip was enabled when the open group was created. */
    boolean currentGroupScissorEnabled;

    /** GL's polygon offset captured with the open group (BH-11: the live state is disabled around the overlay). */
    boolean currentGroupPolygonOffsetEnabled;

    float currentGroupPolygonOffsetFactor;

    float currentGroupPolygonOffsetUnits;

    /** The colour GL had current when a position-only batch was offered; null for every other format. */
    float[] currentGroupColor;

    /**
     * The fixed-function lighting payload of the batch that opened this group, captured at acceptance (BH-05).
     * <p>
     * It used to be computed in {@code closeCurrentImmediateGroup}, which reads the light directions, diffuse, ambient
     * and the enabled-light mask from the <em>live</em> immediate state: a draw accepted before a light change was
     * therefore shaded with the light that arrived later, and only the flush timing decided which. The group's own
     * model-view was already saved at acceptance, so the payload is now built from that pair here - the same design the
     * model-mesh path already used.
     */
    float[] currentGroupLightParams;

    /**
     * The light-map coordinate the group being built was offered with, decided at acceptance rather than at close.
     * <p>
     * The timing is the whole point: {@code endWorldPass()} clears {@code worldPassActive} <em>before</em> it flushes
     * the groups the world pass left pending (the flag at {@code :3650}, the flush at {@code :3665}), so a decision
     * read at close time would classify those world groups as GUI-stage and draw the hand and the entities
     * full-bright. Read here, at the moment the batch was offered, it is the same rule the colour, the lighting
     * payload and the fog already follow.
     */
    float[] currentGroupLightmapCoords;

    /** {@code -Dfacet.vulkan.alphaTest=false} turns the immediate path's alpha test off, for measurements. */
    static final boolean ALPHA_TEST_ENABLED = !"false".equalsIgnoreCase(
            System.getProperty("facet.vulkan.alphaTest", "true"));

    /**
     * {@code -Dfacet.vulkan.positionNormalDepthTest=false} builds the POSITION_NORMAL pipeline with its depth test
     * off, for the one measurement that separates a depth rejection from a lost draw.
     */
    static final boolean POSITION_NORMAL_DEPTH_TEST =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.positionNormalDepthTest", "true"));

    /**
     * The one-flag controls for BH-07 and BH-10. Each substitutes the value the pipeline baked before the finding was
     * fixed while leaving everything else - the capture, the key, the group - untouched, so the same build can be run
     * twice and the two pictures differ by the state and nothing else. This is the shape a picture claim about blend
     * alpha needs: with the default (correct) factors the RGB result of a draw is identical to the wrong-alpha one, so
     * only a controlled leg can show the difference at all.
     */
    static final boolean IMMEDIATE_BLEND_ALPHA = !"false".equalsIgnoreCase(
            System.getProperty("facet.vulkan.immediateBlendAlpha", "true"));

    static final boolean IMMEDIATE_BLEND_EQUATION = !"false".equalsIgnoreCase(
            System.getProperty("facet.vulkan.immediateBlendEquation", "true"));

    static final boolean IMMEDIATE_COLOR_MASK = !"false".equalsIgnoreCase(
            System.getProperty("facet.vulkan.immediateColorMask", "true"));

    /**
     * {@code -Dfacet.vulkan.groupScissor=false} restores the pre-fix shape of the clip rule for a measurement leg:
     * the rectangle is read from the live stub record when the group is flushed, and a change of it does not close the
     * group. Default on (the fix), so the shipped behaviour is the captured rectangle plus the boundary.
     */
    static final boolean GROUP_SCISSOR = !"false".equalsIgnoreCase(
            System.getProperty("facet.vulkan.groupScissor", "true"));

    /**
     * BH-04's colour half as a measurement control: {@code -Dfacet.vulkan.groupColour=false} stops the current colour
     * from closing a group, which is the pre-fix shape. The fixture's own probe (two POSITION batches, one red and one
     * green, identical otherwise) then merges and the second is drawn with the first colour, so the two legs differ in
     * the right rectangle and nowhere else.
     */
    static final boolean GROUP_COLOUR = !"false".equalsIgnoreCase(
            System.getProperty("facet.vulkan.groupColour", "true"));

    /**
     * How the game's {@code glScissor} box becomes the image's rows.
     * <p>
     * The shared frame image is stored bottom-up - the present blit reads it back to front to leave the swapchain
     * image upright, and says so where it does it ({@code VulkanSwapchain} "the shared image's row 0 is the picture's
     * bottom (GL texture order)"). GL's {@code glScissor} measures y from the bottom as well, so the box's rows in the
     * image are {@code y .. y+h} and no flip is needed. The first version flipped it ({@code targetHeight - (y + h)}),
     * which is the conversion for a top-down image: measured with the controlled clip probe, the rectangle landed on
     * the mirrored band and clipped the quad away entirely (FACET_GROUP_SCISSOR applied=0,360 639x84 for a quad the
     * presented frame shows at rows 360..443, whose image rows are 276..360).
     * <p>
     */
    /**
     * {@code -Dfacet.vulkan.alphaFuncOverride=<GL enum>} substitutes the alpha comparison function for a measurement
     * leg (BH-03). Default 0 = off, which is the shipped behaviour: the captured comparison is used. Vanilla asks for
     * GL_GREATER everywhere it calls {@code GlStateManager.alphaFunc}, so this is the only way to put a second
     * comparison in front of the same shader and see whether the selector is honoured.
     */
    static final int ALPHA_FUNC_OVERRIDE =
            Integer.getInteger("facet.vulkan.alphaFuncOverride", 0).intValue();

    int currentGroupTexture;

    long currentGroupStateKey;

    /**
     * {@code -Dfacet.vulkan.terrainToBoundTarget=false} opts out of drawing a terrain pass into the bound mod
     * framebuffer's chain pair instead of the game's framebuffer when a non-main framebuffer is bound (GTCEu's Bloom
     * layer). The route is the default (item 644): it stayed opt-in while the pair's deferred clear could land after
     * the pass and erase the mask the pass had just drawn - the routing half of item 384's bloom-halo verdict. That
     * erasure is fixed (the owed clear is consumed before the pass for both shapes of pair depth, 30854465a, and the
     * pair is acquired whole, abf094ae2; neither was in the verdict leg's build), so the gate the opt-in was holding
     * is the only thing left between the default build and the mask. The pair's depth is its own, not the game's, so
     * a bloom block behind a wall still enters the mask.
     */
    static final boolean TERRAIN_TO_BOUND_TARGET =
            facet$terrainToBoundTargetEnabled(System.getProperty("facet.vulkan.terrainToBoundTarget", "true"));


    /**
     * {@return whether the bound-target terrain route is on for the property's value}: on unless the value reads
     * "false". Package-private and static so the default is pinned without a device.
     */
    static boolean facet$terrainToBoundTargetEnabled(String property) {
        return !"false".equalsIgnoreCase(property);
    }

    long terrainPassesToBoundTarget;


    /** Item 384: read by BackendDiagnostics so the count reaches the summary line a leg actually surfaces. */
    long terrainPassesToBoundTarget() {
        return this.terrainPassesToBoundTarget;
    }


    // Item 644 follow-up (bloom-boundtarget-leg): the bound-target route's refusal census. The route's
    // success line and counter existed, but every refusal path was silent, so a leg whose counter read 0
    // (bdisc1, jar 1da94b21a: all FACET_VERIFY lines 0 against b644's 454) could not say which condition
    // failed. These counters are always on (one increment per non-main pass at most) and the refusal
    // prints are bounded, the depth route's census shape. Reason indexes:
    // 0=pair-owner-null 1=pair-mismatch 2=no-framebuffer 3=depth-route-preempted 4=pack-route-preempted.
    long boundTargetAttempts;

    final long[] boundTargetRefusals = new long[5];

    int boundTargetRefusalLogs;

    void facet$noteBoundTargetRefusal(int reason, String passName, long identity, String detail) {
        this.boundTargetRefusals[reason]++;
        if (this.boundTargetRefusalLogs < 12) {
            this.boundTargetRefusalLogs++;
            System.out.println("[Facet] FACET_BOUND_TARGET_CENSUS refusal=" + reason + " pass=" + passName
                    + " identity=0x" + Long.toHexString(identity) + " " + detail
                    + " frame=" + this.frame.frameId);
        }
    }

    String boundTargetCensusSummary() {
        return " boundTargetAttempts=" + this.boundTargetAttempts
                + " boundTargetRefusals[ownerNull=" + this.boundTargetRefusals[0]
                + " pairMismatch=" + this.boundTargetRefusals[1]
                + " noFramebuffer=" + this.boundTargetRefusals[2]
                + " depthPreempt=" + this.boundTargetRefusals[3]
                + " packPreempt=" + this.boundTargetRefusals[4] + "]";
    }


    // Item 644 next discrimination (bdisc2 §7): bdisc2 proved the route succeeds and the pair identity
    // the chain samples matches the routed identity, yet the halo patch stays (0,0,0). The remaining
    // split is (i) coverage, (ii) in-frame order, (iii) real image identity - none of which the
    // identity values alone can decide. These fields carry the draw-side half of that split; the
    // chain-input patch line carries the sample-side half through the same helper.
    int boundTargetCoverageLogs;

    /** Frame of the most recent successful bound-target route, -1 before the first. */
    long boundTargetLastRoutedFrame = -1L;


    /** The pair's live generation / colour view / last cleared frame, read at the caller's moment. */
    String facet$boundPairProbe(long identity) {
        GllessFrameTarget owner = offTargetTarget();
        return " pairGeneration=" + (owner == null ? -1L : owner.chainPairGeneration(identity))
                + " pairColorView=0x" + Long.toHexString(owner == null ? 0L : owner.chainPairColorView(identity))
                + " pairClearedFrame=" + this.targetRegistry.chainPairClearedFrame(identity)
                + " boundTargetLastRoutedFrame=" + this.boundTargetLastRoutedFrame;
    }

    /**
     * {@code -Dfacet.vulkan.terrainToDepthTarget=true}: draw a terrain pass into the bound framebuffer's chain pair
     * when that pair renders into the <em>shared depth image</em> the framebuffer's depth texture owns (item 332).
     * <p>
     * A different question from {@link #TERRAIN_TO_BOUND_TARGET}, which asks only "is a non-main framebuffer bound and
     * is a pair at the window's extent there" (GTCEu's bloom layer). This one asks about the depth: an Iris shadow
     * pass's terrain has to land in the depth image the shadow family shares, because that image is what the
     * pre-translucent depth copy reads and what the shadow samplers expect - drawing into the frame image leaves the
     * store's source image unwritten, which is the residual {@code SHADOW-NATIVE-DESIGN} §6 names. The routing rule is
     * pure function {@link #facet$routeTerrainToDepthTarget} and the extent it uses is the pair's own, never the
     * window's.
     * <p>
     * Off by default, and the whole route - the pass, its clear, the window's depth preservation and every census line
     * - lives inside the switch, so the default build records the same commands it did before this item. On lands with
     * the acceptance leg; making it the default is a separate item after that measurement.
     */
    static final boolean TERRAIN_TO_DEPTH_TARGET =
            DebugProps.bool("facet.vulkan.terrainToDepthTarget");

    /**
     * Item 537, the terrain shadow lookup: {@code -Dfacet.vulkan.terrainShadow} (default true, and inert unless
     * {@link #TERRAIN_TO_DEPTH_TARGET} routes a shadow pass). A shader pack's sun shadow is computed by its gbuffers
     * terrain program, which this backend does not run - the terrain is drawn by the built-in terrain shaders, also
     * into the shadow target when the route is on. So the frame's routed pass is captured here (its light-space
     * matrix, Vulkan projection x model-view, and the depth texture it drew into) and every later non-routed terrain
     * pass of the same frame samples that depth with the same matrix over the same camera-relative position the
     * shadow pass rasterised: a fragment the shadow map sees something nearer the light than keeps only part of its
     * sky light ({@link #TERRAIN_SHADOW_DARKNESS}). No capture in this frame, or a depth that does not publish, leaves
     * the pass exactly as before (u_ShadowEnabled 0).
     */
    static final boolean TERRAIN_SHADOW_LOOKUP =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.terrainShadow", "true"));

    /** Fraction of the sky light a shadowed fragment loses, {@code -Dfacet.vulkan.terrainShadowDarkness}. */
    static final float TERRAIN_SHADOW_DARKNESS = facet$shadowDarkness(
            System.getProperty("facet.vulkan.terrainShadowDarkness"));

    final Matrix4f terrainShadowMatrix = new Matrix4f();

    long terrainShadowFrame = Long.MIN_VALUE;

    int terrainShadowDepthTexture;

    int terrainShadowLogs;

    long terrainShadowPassesApplied;

    long terrainShadowPassesRefused;


    /** {@return the darkness property parsed and clamped to [0, 1]}, 0.45 when absent or malformed. Pure. */
    static float facet$shadowDarkness(String property) {
        if (property == null || property.isBlank()) {
            return 0.45f;
        }
        try {
            float value = Float.parseFloat(property.trim());
            return Float.isNaN(value) ? 0.45f : Math.max(0.0f, Math.min(1.0f, value));
        } catch (NumberFormatException malformed) {
            return 0.45f;
        }
    }


    /**
     * {@return why a non-routed terrain pass does not sample the frame's shadow capture}, or null when it does.
     * Static and pure so the rule is pinned without a device: the switch, a routed shadow pass earlier in this very
     * frame (a capture from another frame names a matrix and a depth the current camera did not draw), a depth texture
     * name, and a published native image for it.
     */
    static String facet$terrainShadowRefusal(boolean enabled, boolean routeEnabled, long captureFrame, long frame,
            int depthTexture, boolean published) {
        if (!enabled) {
            return "switch-off";
        }
        if (!routeEnabled) {
            return "route-off";
        }
        if (captureFrame != frame) {
            return "no-capture-this-frame";
        }
        if (depthTexture <= 0) {
            return "no-depth-texture";
        }
        if (!published) {
            return "depth-not-published";
        }
        return null;
    }


    int terrainDepthTargetDrawLogs;


    /** Bounded counters for the item 419 defect-1 pair census: the noted game depth and the judgment that reads it. */
    int depthNoteLogs;


    int pairWindowPreserveDepthLogs;


    /**
     * The render area of the pass currently open, in the images it attaches.
     * <p>
     * Two of the three sites that place geometry - {@code setViewportAndScissor} and {@code facet$setGroupViewport} -
     * are also reached from {@code drawPendingImmediate}, which an ordering flush can enter from any GL call inside the
     * pass, so the value has to live somewhere the pass's own locals cannot reach. It is written at each pass begin and
     * nowhere else, so a routed pass cannot leave its extent behind: every pass states its own area before its first
     * draw, and {@link #beginCommands} resets both to the window's extent for the same reason.
     */
    int passAreaWidth;

    int passAreaHeight;

    /** Core-owned native fullscreen pass registry and frame executor (Phase 0); no-op when no passes are registered. */
    final NativePassRegistry nativePassRegistry = new NativePassRegistry(this.targetRegistry);


    public NativePassRegistry nativePassRegistry() {
        return this.nativePassRegistry;
    }

    public RenderTargetRegistry targetRegistry() {
        return this.targetRegistry;
    }

    void facet$executeNativePasses(NativePassRegistry.PassStage stage) {
        this.packCaptureBridge.facet$executeNativePasses(stage);
    }


    /** The key of the group before the current one, kept only for the merge census's A-B-A count. */
    int censusPrevGroupFormatId = -1;

    int censusPrevGroupTexture = -1;

    long censusPrevGroupStateKey;

    /** Census-only NDC rectangles (minX, minY, maxX, maxY): the batch being offered and the open group's union. */
    final float[] censusBatchRect = new float[4];

    final float[] censusCurrentGroupRect = {Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};


    /**
     * The batch's rectangle in normalised device coordinates, from its positions (three floats at offset 0 in every
     * immediate layout) through the current projection and model view. A vertex behind the eye (w <= 0) makes the
     * rectangle the whole screen, so the census can only under-count disjoint batches, never over-count them.
     */
    void facet$censusBatchRect(long address, int stride, int count, float[] out) {
        facet$rectEmpty(out);
        float[] p = this.glProjection;
        float[] m = this.glModelView;
        int limit = Math.min(count, 4096);
        for (int i = 0; i < limit; i++) {
            long v = address + (long) i * stride;
            float x = org.lwjgl.system.MemoryUtil.memGetFloat(v);
            float y = org.lwjgl.system.MemoryUtil.memGetFloat(v + 4);
            float z = org.lwjgl.system.MemoryUtil.memGetFloat(v + 8);
            float ex = m[0] * x + m[4] * y + m[8] * z + m[12];
            float ey = m[1] * x + m[5] * y + m[9] * z + m[13];
            float ez = m[2] * x + m[6] * y + m[10] * z + m[14];
            float ew = m[3] * x + m[7] * y + m[11] * z + m[15];
            float cx = p[0] * ex + p[4] * ey + p[8] * ez + p[12] * ew;
            float cy = p[1] * ex + p[5] * ey + p[9] * ez + p[13] * ew;
            float cw = p[3] * ex + p[7] * ey + p[11] * ez + p[15] * ew;
            if (!(cw > 1.0e-6f)) {
                out[0] = -Float.MAX_VALUE; out[1] = -Float.MAX_VALUE; out[2] = Float.MAX_VALUE; out[3] = Float.MAX_VALUE;
                return;
            }
            float nx = cx / cw;
            float ny = cy / cw;
            if (nx < out[0]) out[0] = nx;
            if (ny < out[1]) out[1] = ny;
            if (nx > out[2]) out[2] = nx;
            if (ny > out[3]) out[3] = ny;
        }
        if (count > limit) {
            out[0] = -Float.MAX_VALUE; out[1] = -Float.MAX_VALUE; out[2] = Float.MAX_VALUE; out[3] = Float.MAX_VALUE;
        }
    }

    static void facet$rectEmpty(float[] r) {
        r[0] = Float.MAX_VALUE; r[1] = Float.MAX_VALUE; r[2] = -Float.MAX_VALUE; r[3] = -Float.MAX_VALUE;
    }

    static void facet$rectUnion(float[] into, float[] add) {
        if (add[0] < into[0]) into[0] = add[0];
        if (add[1] < into[1]) into[1] = add[1];
        if (add[2] > into[2]) into[2] = add[2];
        if (add[3] > into[3]) into[3] = add[3];
    }


    /** Closed rectangles: touching edges count as overlap, because a shared edge pixel can be covered by both. */
    static boolean facet$rectsOverlap(float[] a, float[] b) {
        return a[0] <= b[2] && b[0] <= a[2] && a[1] <= b[3] && b[1] <= a[3];
    }

    /**
     * The immediate families' pipelines live in {@link ImmediateRecordsPipelines} since Stage 5
     * stage 6: one branch-keyed cache per family there, concurrent because the pipeline
     * prewarm's background compiler puts finished pipelines into the same caches the render
     * thread reads (Stage 5 slice S5-0). The backend keeps only the resolution shape (branch
     * key, fallback standard, prewarm registration) in this class.
     */
    /**
     * Lit model display lists drawn as instance runs ({@link VulkanModelInstances}); on unless
     * {@code -Dfacet.native.modelInstances=false}, and only on a device with the shared texture array.
     */
    static final boolean MODEL_INSTANCES =
            !"false".equalsIgnoreCase(System.getProperty("facet.native.modelInstances"));

    VulkanModelInstances modelInstances;

    boolean modelInstancesFailed;

    /** The queued group that holds the open instance run, so a following replay can join it. */
    ImmediateGroup openModelRunGroup;

    final float[] modelInstanceAffine = new float[6];

    // Per-replay scratch: the instance path copies these into the mapped record buffer at once, and the group path
    // clones what it keeps. Each was a fresh array per model replay (~350 MB a warm minute in the Xaero scene's JFR).
    final float[] modelInstanceColour = new float[4];

    final float[] modelInstanceLight = new float[20];

    final float[] modelReplayView = new float[16];

    final float[] modelReplayProjection = new float[16];

    /**
     * The two per-replay values that depend on inputs a scene repeats: the lit payload (rotation + light generation)
     * and the depth-remapped projection (per pass). A miss rebuilds exactly the bytes a hit reuses; the counters say
     * how often the scene's own repetitions let the work be skipped. See {@link ModelReplayInputCache}.
     */
    final ModelReplayInputCache modelReplayInputCache = new ModelReplayInputCache();

    /**
     * The last model replay's whole resolved tuple, so the next replay that repeats it writes its record without
     * resolving anything but its own matrix. Its census is on the verification line as {@code modelFastPath}.
     * See {@link ModelReplayFastPath}.
     */
    final ModelReplayFastPath modelReplayFastPath = new ModelReplayFastPath();

    /**
     * The pipeline prewarm pair (Stage 5 slice S5-0): the compiler the creation actions are
     * registered with, and the scheduler that warms the startup set and compiles unknown keys
     * off the frame path. Recreated per world: the caches it fills are released on world leave
     * (they name that world's render pass), so its registrations die with them -
     * {@link #facet$closePipelinePrewarm} runs at the head of the release, and
     * {@link #facet$ensurePipelinePrewarm} builds a fresh pair for the next world.
     */
    PipelinePrewarm pipelinePrewarm;

    PipelinePrewarmCompiler pipelinePrewarmCompiler;

    /** Whether the startup warm set has been registered and warmed for the current world. */
    boolean pipelinePrewarmWarmed;

    /**
     * Bumped every time the prewarm pair is closed, so a creation action captured for an older
     * world can tell that the render pass it would build against is gone and refuse to run.
     */
    long pipelinePrewarmGeneration;

    /**
     * Set by the pipeline resolution when the material being prepared was drawn with the
     * family's standard pipeline because the exact one was still compiling: such a material is
     * transient and must not enter the prepare cache, or the fallback would outlive the compile
     * it was standing in for. Read and cleared by {@link #prepareImmediate} around its cache
     * store; the resolution runs on the same thread inside the same call.
     */
    boolean facet$lastPrepareWasFallback;

    int immediateDiagnostics;

    /** Additive mip bias; 0.0 is GL parity. Swept to separate the chain's content from the shader's LOD. */

    /**
     * Which immediate layouts this backend accepts, as a comma-separated list.
     * <p>
     * The default is {@code 1,3,4,5}: the three content layouts plus untextured colour geometry, which measured
     * pixel-identical to GL (0.00 mean difference, 0.0% of pixels over 8). The 24-byte {@code POSITION_TEX_COLOR}
     * family is excluded because in this scene it is the final full-screen composite - a 1280x720 quad with uv 0..1
     * and white vertices drawn to the default framebuffer - and taking it covered the whole picture; where that quad
     * belongs is the present-ownership question, not an immediate-path one.
     * <p>
     * The switch is also the attribution instrument: {@code -Dfacet.vulkan.immediateFormats=3} accepts only the
     * BLOCK family, so a difference can be pinned to one pipeline at a time.
     */
    static final String ACCEPTED_FORMATS = System.getProperty("facet.vulkan.immediateFormats", VulkanImmediateFormats.DEFAULT_ACCEPTED);


    /**
     * {@return one counter array as {@code [1:n,2:n,...]}, for every id the array covers}.
     * <p>
     * One reader for both per-format rows in the summary, and it walks the array's own length rather than a list
     * written by hand: the hand-written list stopped at 9 while the arrays were sized from
     * {@link VulkanImmediateFormats#COUNT}, so POSITION_NORMAL's arrivals and drops were counted and then not printed.
     * That is the same shape as the counters that used to stop at 6, 7 and 8 and hide the ids above them.
     */
    static String facet$perFormat(int[] counts) {
        StringBuilder text = new StringBuilder();
        for (int id = 1; id < counts.length; id++) {
            if (text.length() > 0) {
                text.append(',');
            }
            text.append(id).append(':').append(counts[id]);
        }
        return text.toString();
    }


    /**
     * The accepted immediate format ids, parsed once.
     * <p>
     * The check used to walk {@link #ACCEPTED_FORMATS} with {@code indexOf}/{@code substring}/{@code Integer.parseInt}
     * on every batch. The dense world scene (qmagnet's exhibition) offers a few hundred batches a frame and JFR put
     * ~1.5% of the client thread's samples inside that scan, so the ids are parsed once into a lookup table and the
     * per-batch question is a bounds-checked array read.
     */
    static final boolean[] ACCEPTED_FORMAT_TABLE = buildAcceptedFormats();

    static boolean[] buildAcceptedFormats() {
        boolean[] table = new boolean[VulkanImmediateFormats.COUNT + 1];
        for (String entry : ACCEPTED_FORMATS.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                int id = Integer.parseInt(trimmed);
                if (id >= 0 && id < table.length) {
                    table[id] = true;
                }
            } catch (NumberFormatException notAnId) {
                // An unreadable entry admits nothing; the ids that did parse still apply.
            }
        }
        return table;
    }

    static boolean facet$formatAccepted(int formatId) {
        boolean[] table = ACCEPTED_FORMAT_TABLE;
        return formatId >= 0 && formatId < table.length && table[formatId];
    }


    /**
     * {@return whether the layout's pipeline declares no texture coordinate at all}, so a batch that cannot sample is
     * not refused for a texture it does not read.
     * <p>
     * Two layouts are in this class: {@code POSITION} (7), the sky dome, the stars and the horizon plane, and
     * {@code POSITION_NORMAL} (10), the white box {@code Render.renderOffsetAABB} draws for a renderer-less entity.
     * Their shaders declare no sampler and their pipelines no texture attribute, so the texture that happens to be
     * bound when they arrive is irrelevant to the picture - and the guards below use that: a missing binding or a
     * mirror that cannot be built is not a reason to refuse them, and "textured batch with no texture bound" was
     * simply false for them. Both are drawn with the 1x1 white stand-in instead, the same substitution the
     * texturing-disabled case already makes.
     */
    static boolean facet$layoutHasNoTexture(int formatId) {
        return formatId == VulkanImmediateFormats.POSITION
                || formatId == VulkanImmediateFormats.POSITION_NORMAL;
    }


    /**
     * On by default: the window draws each batch in the frame that produced it, so the immediate path does not lag a
     * frame, and one window per frame is what keeps the frame intact - unlimited windows were measured as a black
     * frame, one per frame measures pixel-identical to GL on both GPUs.
     */
    static final boolean IMMEDIATE_WINDOWS_ENABLED =
            DebugProps.bool("facet.vulkan.immediateWindows", true);

    /**
     * Lab switch: let the frame's own GL composite be skipped once Vulkan has put the frame on the swapchain.
     * <p>
     * Off by default because the game's screenshot reads OpenGL's default framebuffer: with this on, that framebuffer keeps
     * whatever the last GL frame left there. The evidence for the frame becomes the presented image instead
     * ({@code -Dfacet.validation.dumpPresentedImage=true}), which is why this could only be attempted after that path
     * existed. The condition is a recorded fact - a frame really was presented from Vulkan - not a name or a counter.
     */
    static final boolean SKIP_GL_COMPOSITE =
            DebugProps.bool("facet.vulkan.skipGlComposite");

    /**
     * Whether the frame's final composite is the present path's job rather than an immediate batch.
     * <p>
     * Default on. Measured: AMD 18.19/18.81 -> 15.89 ms, Intel 42.66 -> 30.86 ms, and the screen-sized (1280x720)
     * mirror readback drops from 6.2 to 0.3 ms/frame - the frame's colour is then owned by the present path instead of
     * being read back out of OpenGL. The image differs by under one 8-bit step in 0.12% of pixels (mean absolute
     * difference 0.0155, max 7/255, zero in the sky): the composite it replaces is an opaque full-screen copy
     * (col=0xffffffff), so this is rounding, not a skipped blend or a missing element.
     * <p>
     * It could only become the default after the command-buffer-target acceptance was moved off
     * {@code POSITION_TEX_COLOR}: that fixture checks which render target a batch belongs to and in what order the
     * groups are flushed, and format 2 is exactly the composite this changes. It now draws {@code POSITION_COLOR} and
     * passes with this on and off, so the property stays covered.
     */
    /** Off by default: present the frame from the composite batch instead of letting GL blit it. */
    static final boolean PRESENT_FROM_COMPOSITE =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.presentFromComposite", "true"));

    /**
     * How many indices a window may hold before the accept path flushes it. 32768 since 2026-11-06: two same-jar A/Bs
     * against 8192 (l10flush 4 pairs: p50 0.941, p95 0.937; l26flush 5 pairs: p50 0.988, p95 0.995, p99 0.995, tick
     * frame 0.977) moved every percentile the same way and none the other - the GUI's font runs filled 8192 several
     * times a frame and each fill opened a window.
     */
    static final int IMMEDIATE_FLUSH_INDICES = 32768;

    /**
     * Flight A1, off by default: a retained acceptance's indices stay out of {@code pendingImmediateIndices}.
     * <p>
     * The counter exists to bound the geometry a window holds - the transient geometry's consumption of the
     * window's arena and index buffer. A retained group consumes none of that: it is recorded by binding its
     * own device mesh out of the retained-geometry cache and drawing indexed from it, so its index count is a
     * nominal value with no relation to the window's capacity. Counting it anyway made the retained traffic
     * the threshold's main tripper - the flight-c4 census measured the size flush inside a retained acceptance
     * at 95.2% of the cloud acceptance bracket - so each cloud cell's second colour-mask pass flushed the
     * window mid-acceptance. With this on, the accept path skips the addition for a retained group and stamps
     * the group {@link ImmediateGroup#indexFlushExempt}; the draw-side subtraction, the flush-end recompute
     * and the abort re-adds all read the stamp, so the counter's three adjustment sites stay in agreement.
     * Read once at class init, like the other per-run switches here.
     */
    static final boolean RETAINED_INDEX_FLUSH_EXEMPT =
            DebugProps.bool("facet.vulkan.retainedIndexFlushExempt");

    /**
     * Per-call isolation/inspection switches, read once at class init: each of these was re-queried through
     * {@code Boolean.getBoolean}/{@code Integer.getInteger} on every call it gated - the format-refusal check ran
     * a system-property lookup + boxing on every offered batch (~300/frame on a busy scene).
     */
    static final int REFUSE_IMMEDIATE_FORMAT =
            Integer.getInteger("facet.vulkan.refuseImmediateFormat", -1).intValue();

    static final boolean REFUSE_TERRAIN_PASS = DebugProps.bool("facet.vulkan.refuseTerrainPass");

    static final boolean GAME_CLEAR_LATCH =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.gameClearLatch", "true"));

    static final int PRESENTED_DUMP_EVERY =
            HarnessConfig.integer("presentedDumpEvery", 40);

    static final boolean CHAIN_FRAME_DUMP = DebugProps.bool("facet.vulkan.chainFrameDump");

    /**
     * {@code -Dfacet.debug.dumpPairsAtPresent=N}: at present N, write every chain pair (each mod or vanilla
     * framebuffer's own image) at its own extent into the game directory, to see where a framebuffer chain loses
     * its picture. Off (0) by default.
     */
    static final int DUMP_PAIRS_AT_PRESENT = Integer.getInteger("facet.debug.dumpPairsAtPresent", 0).intValue();

    static final int CHAIN_FRAME_DUMPS = Integer.getInteger("facet.vulkan.chainFrameDumps", 1).intValue();


    /** {@return a few numbers that tell a perspective projection from an orthographic one}. */
    static String projectionSummary(float[] projection) {
        if (projection == null || projection.length < 16) {
            return "none";
        }
        return String.format(java.util.Locale.ROOT, "[%.3f,%.3f,%.3f,%.3f]",
                Float.valueOf(projection[0]), Float.valueOf(projection[5]), Float.valueOf(projection[11]),
                Float.valueOf(projection[14]));
    }


    /** {@code -Dfacet.debug.sampleWindowImages=true}: read back the mean of each large window's textures. */
    static final boolean SAMPLE_WINDOW_IMAGES = DebugProps.bool("facet.debug.sampleWindowImages");

    int textureVertexDumps;

    int groupDetailDumps;


    /** {@code -Dfacet.debug.vertexDumpTexture=23}: dump the vertices of a group sampling that texture. */
    static final int VERTEX_DUMP_TEXTURE = Integer.getInteger("facet.debug.vertexDumpTexture", -1).intValue();


    /** {@code -Dfacet.debug.dumpTextureIds=23}: write those textures' images to the temp directory once. */
    static final it.unimi.dsi.fastutil.ints.IntOpenHashSet DUMP_TEXTURE_IDS = dumpTextureIds();

    int dumpedTextureImages;

    final it.unimi.dsi.fastutil.ints.IntOpenHashSet dumpedTextureIds = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    static it.unimi.dsi.fastutil.ints.IntOpenHashSet dumpTextureIds() {
        String spec = System.getProperty("facet.debug.dumpTextureIds");
        if (spec == null || spec.trim().isEmpty()) {
            return null;
        }
        it.unimi.dsi.fastutil.ints.IntOpenHashSet ids = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
        for (String part : spec.split(",")) {
            try {
                ids.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // A malformed entry selects nothing.
            }
        }
        return ids.isEmpty() ? null : ids;
    }


    /**
     * {@code -Dfacet.debug.replaceTextures=23:10}: draw groups that sample the first id with the second id's
     * descriptor, keeping the draw and its state. A replacement rather than a skip, because a skip changes what the
     * frame has drawn and therefore the copy chain's cache keys, which is a confound a replacement does not have.
     */
    static final it.unimi.dsi.fastutil.ints.Int2IntMap REPLACE_TEXTURE_IDS = replaceTextureIds();

    static it.unimi.dsi.fastutil.ints.Int2IntMap replaceTextureIds() {
        String spec = System.getProperty("facet.debug.replaceTextures");
        if (spec == null || spec.trim().isEmpty()) {
            return null;
        }
        it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap pairs = new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
        // -1 means "not named": an id is a GL name, and 0 is the valid "no texture" replacement.
        pairs.defaultReturnValue(-1);
        for (String part : spec.split(",")) {
            int colon = part.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            try {
                pairs.put(Integer.parseInt(part.substring(0, colon).trim()),
                        Integer.parseInt(part.substring(colon + 1).trim()));
            } catch (NumberFormatException ignored) {
                // A malformed pair selects nothing.
            }
        }
        return pairs.isEmpty() ? null : pairs;
    }


    /** {@code -Dfacet.debug.windowCensus=true}: name every window a menu frame draws. */
    static final boolean WINDOW_CENSUS = DebugProps.bool("facet.debug.windowCensus");

    int windowCensusLines;


    /** {@code -Dfacet.debug.skipTextures=3,4}: drop the draws that sample these GL texture names, for a probe. */
    static final it.unimi.dsi.fastutil.ints.IntOpenHashSet SKIP_TEXTURE_IDS = skipTextureIds();

    static it.unimi.dsi.fastutil.ints.IntOpenHashSet skipTextureIds() {
        String spec = System.getProperty("facet.debug.skipTextures");
        if (spec == null || spec.trim().isEmpty()) {
            return null;
        }
        it.unimi.dsi.fastutil.ints.IntOpenHashSet ids = new it.unimi.dsi.fastutil.ints.IntOpenHashSet();
        for (String part : spec.split(",")) {
            try {
                ids.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
                // A malformed entry simply does not select a texture.
            }
        }
        return ids.isEmpty() ? null : ids;
    }


    /** Every window that carried a hundred groups or more, and the groups they carried. */
    long largeWindows;

    long largeWindowGroups;


    /** How many large windows have had their routing logged. */
    int windowRouteLogs;

    /** Frames that ended without the delivered image receiving any clear; the afterimage's first measurable shape. */
    long framesWithNoClearAtAll;


    /** Reused by the window flush for its recording snapshot; see GllessFrameTarget.snapshotRecording(reuse). */
    org.soutalab.facet.vulkan.GllessFrameTarget.RecordingSnapshot windowRecordingSnapshot;

    boolean immediateWindowBusy;


    int lastReportedOutOfDate = -1;

    int lastReportedAcquireOutOfDate = -1;


    /**
     * Wall time of the game's batch call, measured by the caller (the mixin) around {@code submitImmediateBatch}.
     * <p>
     * The per-frame budget after the terrain passes (2.2 ms) and the handoffs (2.3 ms) left ~38.5 ms unaccounted for,
     * and the {@code immediate=false} A/B says it belongs to the immediate path. This is the instrument for the part of
     * that path the game calls.
     */
    public static long batchCallNanos;

    /** Long because one measured session uploaded 1.35e8 batches: an int overflows inside a day of play. */
    public static long batchCallCount;

    /**
     * The single most expensive batch call, and the total of the first 200.
     * <p>
     * The per-frame mean of this counter is 2.5x higher on Intel than on AMD even though the work is the same CPU-side
     * code and the call counts per frame match, which points at the mean being inflated by a few very slow calls - the
     * JIT compiling the path on a GPU that produces half as many frames. The maximum and the opening window separate
     * that from a real per-call difference.
     */
    public static long batchCallWorstNanos;

    /**
     * The batch call measured as CPU time instead of wall time.
     * <p>
     * Every part measured inside the call adds up to ~1.1 ms/frame (AMD) and ~3.2 ms/frame (Intel), while the wall time
     * around the same call is 3.8 / 10.2 ms/frame. If the CPU time matches the parts, the difference is time the thread
     * spent descheduled - contention with the server thread, the upload thread or the driver - and not work this call
     * does itself.
     */
    public static long batchCallCpuNanos;

    /**
     * The thread MXBean, looked up once.
     * <p>
     * OPT-01: this used to be `ManagementFactory.getThreadMXBean()` on every call - twice per immediate batch for the
     * preflight split, plus once per group and once per frame - and the lookup is a synchronised platform-MBean
     * resolution, not a field read. The instrument's own cost is part of what a performance run measures, so the bean
     * and its support flag are resolved once here.
     */
    static final java.lang.management.ThreadMXBean THREAD_MX_BEAN =
            java.lang.management.ManagementFactory.getThreadMXBean();


    /** Whether the JVM exposes per-thread CPU time here (it decides whether the split above means anything). */
    public static final boolean THREAD_CPU_SUPPORTED = THREAD_MX_BEAN.isCurrentThreadCpuTimeSupported();

    /**
     * How the render thread spent its non-running time, split by kind.
     * <p>
     * The batch call's wall time exceeds its CPU time by 2.0 ms/frame on AMD and 7.8 ms/frame on Intel. If these two
     * are near zero while that gap is large, the waiting is not Java-level contention but a native call blocking - the
     * bridge's synchronisation - which is a different fix.
     */
    static long threadWaitedMillis() {
        if (!THREAD_CPU_SUPPORTED) {
            return -1L;
        }
        java.lang.management.ThreadInfo info = THREAD_MX_BEAN.getThreadInfo(Thread.currentThread().getId());
        return info == null ? -1L : info.getWaitedTime();
    }

    static long threadBlockedMillis() {
        if (!THREAD_CPU_SUPPORTED) {
            return -1L;
        }
        java.lang.management.ThreadInfo info = THREAD_MX_BEAN.getThreadInfo(Thread.currentThread().getId());
        return info == null ? -1L : info.getBlockedTime();
    }


    /**
     * Whether the per-batch CPU split is measured at all.
     * <p>
     * OPT-01: the split costs two {@code getCurrentThreadCpuTime()} calls per immediate batch (preflight, group
     * creation, append and flush each take a start and an end), and it is instrumentation, not rendering. It is off by
     * default so a performance run measures the renderer rather than the meter; a run that wants the split turns it on
     * with {@code -Dfacet.vulkan.cpuSplit=true} and reports it as an instrumented run, which is the distinction
     * OPT-01's acceptance asks for.
     */
    public static final boolean CPU_SPLIT = DebugProps.bool("facet.vulkan.cpuSplit");


    /**
     * Whether the per-batch/per-group {@code System.nanoTime()} deltas the immediateStatistics *Nanos counters take
     * are read at all. The investigation added one nanoTime pair per stage of the batch-accept path - matrix copy,
     * state capture, state key, program query, preflight, clone, group create, append - eight-to-ten clock reads on a
     * ~3600-batch frame ≈ 1.3-1.9 ms/frame spent measuring, not drawing. Off by default; a diagnostics run
     * re-enables it. It is a member of the permanent instrument set, so the switch resolves through
     * {@link HarnessConfig} like the pass split's: the harness file's {@code batchTimings=true} reaches it, and
     * the legacy {@code -Dfacet.vulkan.batchTimings=true} spelling resolves through the same call. With it off
     * the counters read 0, which the reports already treat as a missing measurement.
     */
    public static final boolean BATCH_TIMINGS = HarnessConfig.bool("batchTimings", false)
            || VulkanDiagnostics.enabled();


    /** The thread's CPU time right now, or -1 when unsupported. */
    public static long threadCpuNanos() {
        if (!CPU_SPLIT) {
            return -1L;
        }
        return THREAD_CPU_SUPPORTED ? THREAD_MX_BEAN.getCurrentThreadCpuTime() : -1L;
    }

    public static long batchCallOpeningNanos;

    public static int batchCallOpeningCount;


    /** CPU time of the same handoffs, so wall minus CPU says how much of it is blocking in a native call. */
    int frameDrawn;

    int whiteTextureGlId;

    /** Opt-in: the per-target flush-entry census, whose lines only the end-of-run diagnostics read. */
    static final boolean FLUSH_ENTRY_CENSUS = DebugProps.bool("facet.vulkan.flushEntryCensus");

    /** Per target: groups present at flush entry and flush entries, to separate "never queued" from "not drawn". */
    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap flushEntryGroupsByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap flushEntryPassesByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    int blackTextureGlId;

    int blackTextureSubstitutions;

    int immediateTextureInvalidations;

    int directMirrorRefreshes;

    int atlasSourceGlId = -1;

    int lightmapSourceGlId = -1;

    int immediatePresentFailures;

    /**
     * Offered and accepted batch counts per format id.
     * <p>
     * Added to answer a specific question rather than to add telemetry: the GUI-visible difference is in the first-person
     * hand, and the first thing to know is which formats its batches carry and whether they are served by Vulkan at all.
     * Reported once, at a count a run actually crosses.
     */
    // Sized from the format table, not from the eight ids that existed when this was written: an array of 8 silently
    // truncated format 8 and 9 out of the per-format line, so batches that were offered and accepted (id8=128,
    // id9=228 in one run) never appeared in the table the evidence is read from - the histogram and the accepted
    // counters disagreed with each other and neither was wrong about what it had seen.
    final int[] immediateOfferedByFormat = new int[VulkanImmediateFormats.COUNT];

    final int[] immediateAcceptedByFormat = new int[VulkanImmediateFormats.COUNT];


    /**
     * Batches drawn, by format id - the counter that pairs with {@code acceptedByFormat}.
     * <p>
     * {@code immediateGroupsDrawn} says how many groups reached a pipeline in total; it cannot say which layout they
     * were, and a group is not the unit {@code acceptedByFormat} counts. The pair is read as
     * {@code acceptedByFormat[10]} against {@code drawnByFormat[10]}: measured on the full mask, 103 accepted against
     * 65 drawn, so the loss is real and per-batch rather than inferred from a group total.
     */

    /** {@return the per-offer-stage average nanoseconds, for the batch-timing summary}. */
    String offerStageNanosSummary() {
        StringBuilder text = new StringBuilder(" offerStages[nanosPerReached");
        boolean any = false;
        for (int stage = 1; stage < this.offerStageDeltas.length; stage++) {
            long[] entry = this.offerStageDeltas[stage];
            if (entry[1] > 0L) {
                text.append(" s").append(stage).append('=').append(entry[0] / entry[1]);
                any = true;
            }
        }
        // Empty when no offer was timed, in the batchTimingSummary convention: the diagnostics
        // line prints this unconditionally now, and an empty bracket would read as a measurement.
        return any ? text.append(']').toString() : "";
    }


    /**
     * Sets the offer stage and counts how many offers reached it (BH-15's open question).
     * <p>
     * The stage field alone reaches a report only when a refusal names it, so an offer that stops between the offer
     * increment and the acceptance increment leaves no trace: the terrain legs read {@code offTargetOffered=793} with
     * {@code acceptedForOtherTargets=7} and every refusal counter at zero, which is a contradiction no existing
     * counter resolves. This histogram is the counter that resolves it - the highest stage with a non-zero count is
     * where the missing offers stop.
     */
    void facet$offerStage(int stage) {
        if (BATCH_TIMINGS && stage > 0) {
            this.offerStageMarks[stage - 1] = System.nanoTime();
        }
        this.offerStage = stage;
        if (stage >= 0 && stage < this.offerStageReached.length) {
            this.offerStageReached[stage]++;
        }
    }


    /**
     * Prints where the chain pair is cleared in the frame, with the image and the identity that triggered it.
     * <p>
     * The panorama's faces draw into the chain pair, the copy reads that same image in the same frame, and it is
     * white even after the foreign clears are dropped - so the remaining wipe is the pair's own clear, which runs
     * once per frame ({@code chainPairClearedFrame}). Whether that clear is recorded before or after the faces' pass
     * is the fact this line carries, and it is bounded so a normal run is unchanged.
     */
    void facet$noteChainPairClear(String site) {
        if (this.chainPairClearLogs >= CHAIN_CLEAR_LOG_LIMIT) {
            return;
        }
        this.chainPairClearLogs++;
        GllessFrameTarget glless = offTargetTarget();
        System.out.println("[Facet] FACET_CHAIN_CLEAR frame=" + this.frame.frameId + " site=" + site
                + " image=0x" + Long.toHexString(glless == null ? 0L
                        : glless.chainPairColorImage(this.targetRegistry.currentIdentity()))
                + " target=" + this.targetRegistry.currentIdentity() + " onMain=" + this.targetRegistry.currentIsMain()
                + " activeTarget=" + this.activeImmediateTarget
                + " windowsThisFrame=" + this.immediateStatistics.immediateWindowsThisFrame()
                + " groupLoopIterations=" + this.immediateStatistics.groupLoopIterations()
                + " groupLoopCalls=" + this.immediateStatistics.groupLoopCalls()
                + ""
                + " offerCount=" + this.immediateOfferCount
                + " offerTotalMillis=" + (this.immediateSubmitNanos / 1000000L)
                + " offersLastFrame=" + this.immediateOffersLastFrame
                + " windowsTotal=" + this.immediateStatistics.immediateWindows()
                + " lastTerrainPassFrame=" + this.terrainStatistics.lastTerrainPassFrame()
                + " terrainRanThisFrame=" + (this.terrainStatistics.lastTerrainPassFrame() == this.frame.frameId));
    }


    /**
     * Reads the first vertex's colour word out of the group's own vertex memory, for the bounds line.
     * <p>
     * The stride is the group's own, and the colour is the last four bytes of the first vertex for every format the
     * immediate path accepts (POSITION_COLOR and POSITION_TEX_COLOR both end in the packed colour). Returns
     * {@code none} when the mesh has no readable address, so a missing value is never read as a zero colour.
     */
    String facet$firstVertexColour(ImmediateGroup group, VulkanDynamicMesh mesh) {
        long address = mesh.vertexAddress();
        int stride = mesh.layout() != null ? mesh.layout().stride : VulkanImmediateColourRecordsPipeline.VERTEX_BYTES;
        if (address == 0L || stride <= 0) {
            return "none";
        }
        int packed = org.lwjgl.system.MemoryUtil.memGetInt(address + (stride - 4));
        return "0x" + Integer.toHexString(packed);
    }


    /** The image/frame/completion-epoch of the last recorded group, for the copy's completion fact. */
    long lastDrawnImage;

    long lastDrawnFrame = -1L;

    long lastDrawnEpoch = -1L;


    /** Ids a delete has forgotten, so a stale upload cannot silently recreate their mirror. */
    final it.unimi.dsi.fastutil.ints.IntOpenHashSet forgottenByDelete =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    /** Ids whose mirror was filled by the splash's own upload path, dropped when the splash stops uploading. */
    final it.unimi.dsi.fastutil.ints.IntOpenHashSet splashCanvasIds =
            new it.unimi.dsi.fastutil.ints.IntOpenHashSet();

    /** Whether the splash uploaded anything in the current frame; the first frame without one ends the splash. */
    boolean splashUploadsThisFrame;

    /** Splash canvases whose mirrors were dropped at the end of the splash. */

    /** Format-2 groups sampling a mirror filled by the int[] announcement path (the splash's own canvas). */

    /** Bounded lines of {@code FACET_MIRROR_DRAW} (the panorama's descriptor/mirror line). */
    static final int MIRROR_DRAW_LOG_LIMIT =
            Integer.getInteger("facet.vulkan.mirrorDrawLog", 8).intValue();


    /** Bounded lines of {@code FACET_CHAIN_CLEAR}. */
    static final int CHAIN_CLEAR_LOG_LIMIT =
            Integer.getInteger("facet.vulkan.chainClearLog", 12).intValue();

    int chainPairClearLogs;


    /** Offers that reached each stage index; printed as {@code offerStages=[1:..,2:..]}. */
    final int[] offerStageReached = new int[16];


    /**
     * Where the draw loop was entered from, for the bounded {@code FACET_DRAW_SITE} record.
     * <p>
     * The queue counters say a group was drawn; they do not say into which pass. The three entries are the only ones
     * that exist - the ordering flush inside an open pass, an immediate-only window of its own, and the tail of a
     * terrain pass - and they differ in what the depth attachment holds when the group is tested against it, which is
     * the difference that decides whether a group drawn "successfully" can still leave no pixels.
     */
    String immediateDrawSite = "none";


    /**
     * How many immediate groups each draw site recorded, and how many batches they carried.
     * <p>
     * The window census (windowOpenSites) named <em>who opens</em> the frame's five windows; this names <em>who draws</em>
     * the groups, which is the other half of the question the failed pass-head experiment asked: its groups were moved
     * to a new site and the picture broke, so "which site drew them, how often, and did any site draw them twice" has
     * to be answerable before a second attempt. Counted per site, not per call, so a site that runs five times a frame
     * is still one row.
     */
    /**
     * The immediate windows' recording time, summed and counted over the whole run.
     * <p>
     * {@code FramePassTimings} reports a bracket's p50 <em>per call</em>, and the window path is reached from several
     * sites, so "the flush is 0.7 ms" and "there are five windows a frame" cannot be combined into a per-frame cost
     * without knowing how many recordings a frame actually has. These two fields are that denominator, and the summary
     * prints the frame-normalised millisecond figure beside the raw counters.
     */
    long windowRecordNanos;

    /** How many immediate windows recorded, over the whole run. */
    long windowRecords;

    final java.util.Map<String, Integer> groupsDrawnBySite = new java.util.LinkedHashMap<String, Integer>();

    /** The batch count per draw site, in the same order as {@link #groupsDrawnBySite}. */
    final java.util.Map<String, Integer> batchesDrawnBySite = new java.util.LinkedHashMap<String, Integer>();

    /** Groups enqueued with a target other than the main one (audit A10). */
    int groupsEnqueuedForOtherTargets;

    /** Batches accepted while a framebuffer other than the main one was bound (audit A10). */
    int acceptedForOtherTargets;

    /** Refusal reasons seen for batches offered while a non-main framebuffer was bound (audit A10). */
    final java.util.Map<String, Integer> offTargetRefusalsByReason =
            new java.util.LinkedHashMap<String, Integer>();

    int otherTargetGroupsFlushedByWindow;

    /** Groups seen at pass time and drawing passes, per target; the offers come from offTargetBatchesByTarget. */
    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap offTargetPassGroupsByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap offTargetDrawnByTarget =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    int immediateFlushNoPipeline;

    String immediateLastFlushError = "none";

    /** Scratch for the flush pass's kept groups; compacted back into {@link #immediateGroups} once per pass. */
    final java.util.List<ImmediateGroup> keptImmediateGroups = new java.util.ArrayList<ImmediateGroup>();

    VulkanImmediateColourRecordsPipeline immediatePipeline;

    /**
     * The scratch the per-call matrix builders fill in place of a fresh {@code new float[16]}: {@code ortho},
     * {@code frustum} and the perspective helper each built a throwaway array per call on a path the matrix census
     * counts in hundreds per frame. The consumers ({@code immediateState.loadMatrix}/{@code multiplyMatrix}) copy
     * the values out before returning, so sharing one array is safe.
     * <p>
     * <b>Every builder must fill all sixteen elements</b>, and that rule was broken here in a way that cost the main
     * menu its background: {@code ortho} writes {0,5,10,12,13,14,15} and the perspective builders write
     * {0,5,10,11,14}, so a perspective built after an ortho kept the ortho's translation in [12] and [13] and its 1
     * in [15]. A GL projection's [12]/[13] are the x/y terms of <em>w</em>, not a translation, so the panorama's
     * cube was divided by {@code w = -x + y - 0.101z + 1} instead of {@code w = -z}: measured on the main menu
     * (round 226, jar f9d64a91e), the six faces' clip-space corners came out at NDC x[-4.28..-0.08] y[0.25..3.12]
     * and painted 0.8% of the 256x256 box per frame, so the copy never repainted its rectangle and the menu's
     * background stayed the blur's own fixed point. The world was unaffected because its projection follows another
     * perspective rather than the GUI's ortho - which is exactly why the symptom looked like "the menu only".
     */
    final float[] matrixScratch = new float[16];


    /** The builders whose scratch matrix is zeroed before the write, resolved once from the property. */
    static final java.util.Set<String> SCRATCH_ZERO_BUILDERS = scratchZeroBuilders();


    /**
     * Which builders clear the shared scratch before writing it, from {@code -Dfacet.vulkan.scratchZero} as a comma
     * list of {@code ortho}, {@code perspective}, {@code frustum} and {@code glu}.
     * <p>
     * <b>Both directions of the inheritance are measured now; only one of them is in the default.</b> A perspective
     * built after an ortho kept the ortho's {@code [12]}, {@code [13]} and {@code [15]} - the main menu's panorama was
     * divided by {@code w = -x + y - 0.101z + 1} (round 226, jar f9d64a91e) - and, in the other direction, an
     * <b>ortho</b> built after a perspective keeps its {@code [11] = -1}: a GL projection's {@code [11]} is the z term
     * of <em>w</em>, which is -1 for a perspective and 0 for an orthographic projection, so the GUI's ortho came out
     * with {@code w = 1 - z}. Every GUI vertex is a pre-transformed quad in GUI space with {@code z} around -2000
     * (OPT-18b bakes the model-view into the vertices and records an identity model-view), so the divide collapsed each
     * quad to the screen centre: measured on leg r212-world-hud20/21 (jar 5d83e1df6482d825), every one of frame 130's
     * 23 HUD groups reports {@code ndc x[-0.00..0.00] y[-0.00..0.00]} with a correct ortho
     * ({@code m00=0.005 m11=-0.008}), the vignette's vertices {@code [0,240,-2090; 427,240,-2090; 427,0,-2090;
     * 0,0,-2090]} all clip to {@code (0,0,0.5,2091)} - {@code cw = 2091 = 1 - z} - and leg r212-world-hud19's
     * per-window readbacks of frame 130 show the frame image's hotbar band and crosshair patch unchanged across all
     * seven windows, so the draws rasterised nothing. The captured matrix confirms both halves at once: the remap in
     * {@code closeCurrentImmediateGroup} turns the inherited {@code [11] = -1} into {@code m22 = -0.501} and
     * {@code m32 = -0.5}, which is what the bounds line printed.
     * <p>
     * The property remains the bisect instrument: {@code frustum} and {@code glu} are deliberately not in the default,
     * because zeroing all four turned every presented frame black in round 226 and neither has been measured to need
     * it. <b>{@code ortho} is in the default as of round 248</b>, together with {@link #SELF_COMPOSITE_SKIP} and for a
     * stated reason: with the ortho repaired the HUD's quads project correctly - leg r212-world-hud23/26
     * (jar 578fbee77c33d8f4 / 3cc28cb1a40e0c32) reports {@code proj=[m00=0.005 m11=-0.008 m22=0.0 m32=-0.5]} and frame
     * 140's window 5 moves the frame image's hotbar band from the world's colour to the hotbar's own
     * {@code (66,54,41)} - and the game's finished-frame composite then paints that same image black unless it is
     * dropped, which the skip does by name. The two together are the measured pair: the leg with both reports
     * {@code presentedMean=71.3}, {@code hotbarBand=(72,60,49)} at the present, and a presented PNG carrying the
     * hotbar, the crosshair and the HUD text over the world (distinct 11932, was 2440 before the HUD and 1 with the
     * ortho repair alone).
     */
    static boolean scratchZeroWanted(String builder) {
        return SCRATCH_ZERO_BUILDERS.contains(builder.toLowerCase(java.util.Locale.ROOT));
    }

    static java.util.Set<String> scratchZeroBuilders() {
        java.util.Set<String> wanted = new java.util.HashSet<String>();
        for (String part : System.getProperty("facet.vulkan.scratchZero", "perspective,ortho").split(",")) {
            if (!part.trim().isEmpty()) {
                wanted.add(part.trim().toLowerCase(java.util.Locale.ROOT));
            }
        }
        return wanted;
    }

    final float[] glProjection = new float[16];

    final float[] glModelView = new float[16];


    /** A/B-only switch for proving the exact same JAR fixes deferred font-state ordering. Default on. */
    static final boolean FONT_DRAW_STATE_BOUNDARY_ENABLED =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.fontDrawStateBoundary", "true"));


    /**
     * A draw-state change is a boundary for the coalesced font run, exactly like a matrix change is: the run's quads
     * were appended under the old state and the group's capture reads the live one at submit, so a run that outlives
     * the change is drawn under state it was never written for. The measured case is the vanilla tooltip: Forge
     * brackets it with disableDepth()/enableDepth(), the run holding the shadow pass is still pending when the second
     * call arrives, and a flush that happens after it submits the run depth-tested - 585 of 797 shadow pixels then
     * lost their main stroke (73.4 %, instrument font-shadow-main-check.py). Flushing <em>before</em> the mutation -
     * not at the next append, which is already too late - keeps the run with the state it was captured under.
     *
     * <p>The same rule is applied by the stub for the callers that bypass this mirror (raw {@code GL11} calls land in
     * the stub's records, which the group capture reads live for blend/cull/colour-mask/scissor), and it
     * is why the flush is a no-op when the value does not change: {@code GlStateManager} calls its setters on its own
     * cache misses too, and a no-op must not split a run.
     */
    void facet$fontDrawStateBoundary() {
        if (!FONT_DRAW_STATE_BOUNDARY_ENABLED) {
            return;
        }
        // The GlStateManager setters call this on their own cache misses, ~4,000 times a frame, and 9 of those calls
        // have a run to submit. With neither a pending run nor glyphs held by the capture, the flush would run its
        // pre-flush hook (which finds nothing), find nothing pending and return - so the answer is known without
        // asking. Measured before this: fontFlushCalls 3,961.8/frame against fontRunsStarted 9.0.
        if (!this.fontBatch.facet$hasWork()) {
            return;
        }
        if (this.fontBatch.facet$hasPendingWork()) {
            facet$flushPendingFontBatch("state-change");
        }
    }

    public void setBlendEnabled(boolean enabled) {
        if (this.immediateState.blendEnabled() != enabled) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.blendEnabled(enabled);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setBlendFunc(int sourceRgb, int destRgb, int sourceAlpha, int destAlpha) {
        facet$fontDrawStateBoundary();
        this.immediateState.blendFunc(sourceRgb, destRgb, sourceAlpha, destAlpha);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    /** BH-07: the blend equation, on the mirror the capture reads when the stub is not installed (the bridge). */
    public void blendEquation(int rgbEquation, int alphaEquation) {
        facet$fontDrawStateBoundary();
        this.immediateState.blendEquation(rgbEquation, alphaEquation);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    /** BH-10: the colour write mask, on the same mirror and for the same reason as the equation above. */
    public void colorMask(int mask) {
        if (this.immediateState.colorMask() != mask) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.colorMask(mask);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    /** {@return whether the depth test is enabled in the state mirror}. */
    public boolean facet$depthTestEnabled() {
        return this.immediateState.depthTestEnabled();
    }


    /** {@return whether alpha testing is enabled in the state mirror}. */
    public boolean facet$alphaTestEnabled() {
        return this.immediateState.alphaTestEnabled();
    }


    /** {@return the two light directions as the fixed pipeline keeps them}. */
    public float[] facet$lightDirections() {
        return this.immediateState.lightDirections();
    }


    /** {@return the two lights' diffuse colours}. */
    public float[] facet$lightDiffuse() {
        return this.immediateState.lightDiffuse();
    }


    /** {@return the light-model ambient the shader lighting uses}. */
    public float[] facet$lightAmbient() {
        return this.immediateState.lightAmbient();
    }


    /** {@return whether fixed-function lighting is enabled in the state mirror}. */
    public boolean facet$lightingEnabled() {
        return this.immediateState.lightingEnabled();
    }


    /** {@return the shade model the mirror holds}, for the attribute stack's {@code GL_LIGHTING_BIT} snapshot. */
    public int facet$shadeModel() {
        return this.immediateState.shadeModel();
    }


    /**
     * Puts the lighting payload back to an attribute-stack snapshot; see
     * {@link Lane2ImmediateState#restoreLightState(float[], float[], float[], int)} for why this cannot go through
     * {@link #setLightPosition}.
     *
     * @return whether any value moved
     */
    public boolean facet$restoreLightState(float[] directions, float[] diffuse, float[] ambient, int shadeModel) {
        boolean changed = this.immediateState.restoreLightState(directions, diffuse, ambient, shadeModel);
        this.immediateStatistics.noteImmediateStateCalls();
        return changed;
    }


    /** {@return the device's 2D texture size limit}, which glGetIntegerv(GL_MAX_TEXTURE_SIZE) answers. */
    public int facet$maxTextureSize() {
        return this.context.maxImageDimension2D();
    }


    /**
     * {@return the highest line width the device can draw}, which the stub's line-width range answers
     * (GL_LINE_WIDTH_RANGE / GL_ALIASED_LINE_WIDTH_RANGE) report as the range's max. The range has to be
     * the device's: the stub answered the width currently set, so GLSM read the range as [1, 1] even on
     * devices whose range is wider and enabled its geometry-shader wide-line emulation - a stage the
     * mod-program lowering does not carry - and the first wide FFP line draw failed its link and GLSM
     * threw (demonica-gui-3, finding (c)).
     * <p>
     * The answer is gated on the wideLines feature the device was created with: while it is
     * disabled, the only width any draw may use is 1.0 (the DirectGl sink's dynamic line
     * width is clamped to exactly that), so the advertised range collapses to [1, 1] and the
     * emulation decision reads the same effective range the sink can actually issue.
     */
    public float facet$lineWidthRangeMax() {
        return this.context.wideLinesEnabled() ? facet$maxLineWidth() : 1.0f;
    }


    /**
     * {@return the smallest point size the device serves}, the low end of the range the point-size
     * queries (GL_POINT_SIZE_RANGE / GL_ALIASED_POINT_SIZE_RANGE) answer. The range is the
     * context's effective one: the device's limit with its minimum lifted to 1.0 when largePoints
     * was enabled at creation, and the collapsed [1.0, 1.0] when it was not.
     */
    public float facet$pointSizeRangeMin() {
        return this.context.pointSizeRangeMin();
    }


    /** {@return the largest point size the device serves}, the high end of the answered range. */
    public float facet$pointSizeRangeMax() {
        return this.context.pointSizeRangeMax();
    }


    /** {@return the device's point-size granularity}, which GL_POINT_SIZE_GRANULARITY answers. */
    public float facet$pointSizeGranularity() {
        return this.context.pointSizeGranularity();
    }


    /** {@return the alpha comparison the game last set}, as a GL enum. */
    public int facet$alphaTestFuncGl() {
        return this.immediateState.alphaFunc();
    }


    /** {@return the alpha comparison's reference value}. */
    public float facet$alphaTestReference() {
        return this.immediateState.alphaFuncReference();
    }


    /** {@return the depth comparison the game last set}, as a GL enum; the stub answers its query from here. */
    public int facet$depthFuncGl() {
        return this.immediateState.depthFunc();
    }


    /** {@return the game's current depth-write state}, for the clear latch's GL mask rule. */
    public boolean facet$depthWritesLive() {
        return this.immediateState.depthMask();
    }

    public void setDepthMask(boolean mask) {
        if (this.immediateState.depthMask() != mask) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.depthMask(mask);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setDepthTest(boolean enabled) {
        if (this.immediateState.depthTestEnabled() != enabled) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.depthTestEnabled(enabled);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    /**
     * The alpha test, which had no implementation at all.
     * <p>
     * The interface declared both halves as no-ops and the hook that feeds the comparison was named for
     * {@code alphaFunc}, so the mirrored state kept {@code alphaTestEnabled=false} and a reference of 0 for every
     * batch: {@code facet$captureState} read {@code ALPHA_TEST_ENABLED && alphaTestEnabled() ? reference : 0.0f},
     * which is 0 whatever the game asked for. Position-only and texture-family cutout batches are the ones that read
     * it, so this is the state half of the same defect as the mis-named hooks in {@code GlStateManagerMixin}.
     */
    public void setAlphaFunc(int glFunc, float reference) {
        if (this.immediateState.alphaFunc() != glFunc
                || this.immediateState.alphaFuncReference() != reference) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.alphaFunc(glFunc, reference);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setAlphaTestEnabled(boolean enabled) {
        this.immediateState.alphaTestEnabled(enabled);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setLightingEnabled(boolean enabled) {
        // In the group's captured state (state[8]) but never inside a run key change the append can see: a lighting
        // flip between two appends of one run submits the earlier quads under the newer lamp.
        if (this.immediateState.lightingEnabled() != enabled) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.lightingEnabled(enabled);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    /**
     * {@code EntityRenderer.enableLightmap()} / {@code disableLightmap()}: the light-map texture unit was enabled or
     * disabled. This is the state the full-bright rule keys on (see {@code facet$lightmapForGroup()}), because it is
     * the state real OpenGL modulates by - the unit is on for the entity pass, the hand and the block entities, and off
     * for the whole GUI stage.
     */
    public void setLightmapUnitEnabled(boolean enabled) {
        this.lightmapUnitEnabled = enabled;
        if (enabled) {
            this.immediateStatistics.noteLightmapUnitEnables();
        } else {
            this.immediateStatistics.noteLightmapUnitDisables();
        }
    }

    public void setLightEnabled(int index, boolean enabled) {
        this.immediateState.lightEnabled(index, enabled);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setLightPosition(int index, float x, float y, float z) {
        this.immediateState.setLightPosition(index, x, y, z);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setLightDiffuse(int index, float red, float green, float blue) {
        this.immediateState.setLightDiffuse(index, red, green, blue);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setLightAmbient(float red, float green, float blue) {
        this.immediateState.setLightAmbient(red, green, blue);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setShadeModel(int glMode) {
        // GL_FLAT and GL_SMOOTH are the two the mirror distinguishes; the shader path treats per-quad normals as flat.
        this.immediateState.shadeModel(glMode == 7424 ? Lane2ImmediateState.SHADE_FLAT : Lane2ImmediateState.SHADE_SMOOTH);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    // ----------------------------------------------------------------------------------------------
    // Fixed-function fog, mirrored from GlStateManager by GlStateManagerFogMixin.
    //
    // The immediate path had no fog of any kind, so every batch vanilla blends into the horizon - the
    // sky dome, the horizon plane, the water surface, the clouds - arrived as its own flat colour: the
    // sky dome is two flat grids and the fog ramp across them is the whole of its gradient. The state
    // is captured per batch (ImmediateFogState.snapshot, taken where the other per-group state is taken)
    // rather than read at flush time, because RenderGlobal.renderSky turns fog on for the dome and off
    // again for the sun and the moon inside the same pass.
    //
    // The values travel in a push-constant block appended after the existing 128 bytes:
    //   128 vec4 u_FogColor (rgb, mix weight)   144 vec4 u_FogParams (density, start, end, selector)
    //   160/176/192 vec4 the model view's three affine rows plus its translation
    // so the fog coordinate is the true eye-space distance for camera-space geometry (the sky) and for
    // object-space geometry (entities, TESRs) alike. The block ends at 208, the size the lit ITEM
    // pipeline already requires of the device, so nothing here asks the device for more than the tree
    // already did.
    // ----------------------------------------------------------------------------------------------

    /** The immediate path's fixed-function fog, mirrored from GlStateManager (see ImmediateFogState). */
    final ImmediateFogState fog = ImmediateFogState.current();


    /**
     * The lit ITEM family's fog: the block at 224..255 and the eye-space reconstruction in
     * {@code immediate_tex_color_lit.vert}. Always on, pinned: the fogged side was adopted after the within-run
     * A/B (two runs of the same scene differ on most of the frame - animated water/lava/fire textures, clouds and
     * entity animation phases are wall-clock driven, measured on legs r43b/r43c: 82% of the frame changed between
     * two runs that differed only in this flag - so the fixture flipped it between two consecutive frames of one
     * run, where the scene is the same scene). The push-block cache keys on it, so a cached block cannot carry
     * the unfogged arm's fog.
     */
    static final boolean LIT_FOG = true;

    /** Lit groups whose fog block was written: the number that says the fix is on the path, not merely compiled. */
    long litFogGroups;

    /**
     * Lit groups that carried fog but were drawn unfogged because their projection is not the perspective one the
     * eye-space reconstruction reads. Counted rather than silent: an orthographic lit draw with fog on is the only
     * shape that can land here, and the GUI (where it happens) has fog off.
     */
    long litFogSkippedNonPerspective;

    int litFogSkipLogs;

    public void setFogEnabled(boolean enabled) {
        this.fog.enabled(enabled);
        this.immediateStatistics.noteImmediateStateCalls();
        if (this.fog.logOpen()) this.fog.log("enable=" + enabled, this.frame.frameId);
    }

    public void setFogMode(int glMode) {
        this.fog.parameter(0x0B65, glMode);
        this.immediateStatistics.noteImmediateStateCalls();
        if (this.fog.logOpen()) this.fog.log("mode=" + glMode, this.frame.frameId);
    }

    public void setFogDensity(float density) {
        this.fog.parameter(0x0B62, density);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void setFogStart(float start) {
        this.fog.parameter(0x0B63, start);
        this.immediateStatistics.noteImmediateStateCalls();
        if (this.fog.logOpen()) this.fog.log("start=" + start, this.frame.frameId);
    }

    public void setFogEnd(float end) {
        this.fog.parameter(0x0B64, end);
        this.immediateStatistics.noteImmediateStateCalls();
        if (this.fog.logOpen()) this.fog.log("end=" + end, this.frame.frameId);
    }

    public void setFogColor(float red, float green, float blue) {
        this.fog.color(red, green, blue);
        this.immediateStatistics.noteImmediateStateCalls();
        if (this.fog.logOpen()) this.fog.log("colour=" + red + "," + green + "," + blue, this.frame.frameId);
    }

    public void setFogRadial(boolean radial) {
        this.fog.parameter(0x855A, radial ? 0x855B : 0x855C);
        this.immediateStatistics.noteImmediateStateCalls();
        if (this.fog.logOpen()) this.fog.log("radial=" + radial, this.frame.frameId);
    }


    /**
     * {@inheritDoc}
     * <p>
     * "Available" means the game's own fog state has reached this backend at least once ({@code fogMirrored}), not that
     * the feature is configured on. The difference matters to the caller: the GL-less stub's sky gate refuses a fogged
     * sky draw because the immediate path used to have no fog, and it may only stop refusing once the state the shaders
     * would use has really arrived. A mixin whose target names differed applies nothing and this stays false, so the
     * gate keeps refusing instead of letting the batch through with the field defaults.
     */
    public boolean immediateFogAvailable() {
        return this.fog.available();
    }


    /**
     * Records that a group's fog was captured at offer time while the live state at close time says something else.
     * <p>
     * This is the instrument for the defect the sky band measured: the snapshot used to be taken at close time, and
     * {@code RenderGlobal.renderSky} disables the fog a few statements after the dome draw, so a fogged group closed
     * later carried no fog and the picture was flat in both legs. The counter is bounded and named
     * {@code FACET_FOG_CAPTURE} in the report; a run whose captured and live selectors agree prints nothing.
     */
    static final int FOG_CAPTURE_LOG_LIMIT =
            Integer.getInteger("facet.vulkan.fogCaptureLog", 4).intValue();

    int fogCaptureDriftLogged;

    void facet$noteFogCaptureDrift(ImmediateGroup group) {
        if (this.fogCaptureDriftLogged >= FOG_CAPTURE_LOG_LIMIT) {
            return;
        }
        int captured = group.fog == null ? 0 : (int) group.fog[0];
        int live = this.fog.selector();
        boolean shadowed = group.fog != null && group.lightParams != null;
        if (captured == live && !shadowed) {
            return;
        }
        this.fogCaptureDriftLogged++;
        System.out.println("[Facet] FACET_FOG_CAPTURE frame=" + this.frame.frameId + " fmt=" + group.formatId
                + " batches=" + group.batches + " capturedSelector=" + captured + " liveSelector=" + live
                + " lightParams=" + (group.lightParams != null)
                + " fogEnabledNow=" + this.fog.enabled + " fogMirrored=" + this.fog.mirrored
                + " reason=[" + (shadowed
                        ? "the group carries the lit payload at 128..207 as well as a fog snapshot, and the lit payload"
                        + " is written last, so this group's fog block is shadowed"
                        : "the group was offered under one fog state and closed under another; the offered one is what"
                        + " the batch was drawn with") + "]");
    }


    /**
     * OPT-09/BH-36: records one batch's commands as indirect packets and issues them as few calls as the device's
     * {@code maxDrawIndirectCount} allows.
     * <p>
     * The packet layout is Vulkan's own: {@code indexCount, instanceCount, firstIndex, vertexOffset, firstInstance},
     * five uint32. That is exactly the mapping the plan asks for - {@code firstIndex} in index units, {@code
     * vertexOffset} signed and in vertex units, {@code firstInstance} 0 - and it is why the batch can be expressed at
     * all: every command of a batch shares the vertex buffer and (when the source is uniform) the index buffer, which
     * is the one binding an indirect call cannot vary.
     * <p>
     * Returns false, with the reason counted, whenever the batch cannot be expressed this way: the device has no
     * {@code multiDrawIndirect}, the limit is unknown, the source is not uniform across the batch, or the packet buffer
     * could not be created. The caller then draws the batch directly, so the fallback is a different way to submit the
     * same geometry rather than a drop.
     */

    /** Grows the indirect packet buffer to hold at least {@code bytes}; false when it could not be created. */

    /**
     * Writes the fog block (128..207) for one group into the shared push buffer.
     * <p>
     * The block layout, matching the fragment shaders' declaration: {@code u_FogColor} at 128 (rgb plus the blend
     * weight), {@code u_FogParams} at 144 (density, start, end, selector), and the model view's three affine rows at
     * 160/176/192 - each row's fourth component is that row's translation, so {@code eye = M * position} is three dot
     * products in the vertex shader. The selector is written even when the group has no fog, because the push buffer is
     * shared by every group in a flush and a stale selector from the previous group would fog this draw.
     */
    void facet$writeFogPush(ImmediateGroup group, ByteBuffer push) {
        float[] fog = group.fog;
        if (fog == null) {
            push.putFloat(144 + 12, 0.0f); // u_FogParams.w: 0 = mode NONE
            return;
        }
        float[] mv = group.modelView;
        if (WORLD_MATRIX_CENSUS && !worldMatrixCensusDone && mv != null && mv.length >= 16) {
            // One line for the whole capture, not one per group: the frame's model-view is what a comparison between
            // two runs has to hold equal, and two runs of one jar differ on a large share of their pixels with every
            // other recorded input equal.
            worldMatrixCensusDone = true;
            long h = 1125899906842597L;
            for (float v : mv) {
                h = 31 * h + Float.floatToIntBits(v);
            }
            System.out.println("FACET_WORLD_MATRIX modelViewHash=" + Long.toHexString(h)
                    + " modelView0=" + mv[0] + "," + mv[5] + "," + mv[10] + "," + mv[12] + "," + mv[13] + "," + mv[14]);
        }
        if (mv == null || mv.length < 16) {
            push.putFloat(144 + 12, 0.0f);
            return;
        }
        push.putFloat(128, fog[4]);
        push.putFloat(132, fog[5]);
        push.putFloat(136, fog[6]);
        push.putFloat(140, fog[7]);
        push.putFloat(144, fog[1]);
        push.putFloat(148, fog[2]);
        push.putFloat(152, fog[3]);
        push.putFloat(156, fog[0]);
        // Row 0 of the affine model view plus its translation: [m00 m01 m02 tx].
        push.putFloat(160, mv[0]);
        push.putFloat(164, mv[4]);
        push.putFloat(168, mv[8]);
        push.putFloat(172, mv[12]);
        push.putFloat(176, mv[1]);
        push.putFloat(180, mv[5]);
        push.putFloat(184, mv[9]);
        push.putFloat(188, mv[13]);
        push.putFloat(192, mv[2]);
        push.putFloat(196, mv[6]);
        push.putFloat(200, mv[10]);
        push.putFloat(204, mv[14]);
        this.fog.groups++;
    }


    /**
     * The lit ITEM family's fog block (224..255) and the two projection scales its vertex stage needs.
     * <p>
     * The lit block's 128..215 is the lighting payload and 208..215 the light-map coordinate, so the fog cannot share
     * the unlit families' 128..207 region - they would overwrite each other, which is why the lit family used to be
     * drawn with no fog at all. It has its own two vec4 at 224/240 now. The eye position that the unlit families get
     * from the model-view rows has to be reconstructed instead: this family's block carries the <em>combined</em>
     * projection (P * MV) at 0 and no model view, and for the perspective projection the world draws with,
     * {@code clip.x = P00 * eye.x}, {@code clip.y = P11 * eye.y} and {@code clip.w = -eye.z}. The two scales therefore
     * ride in the lighting payload's unused {@code .w} components ({@code u_Light0Dir.w}, {@code u_Light1Dir.w}),
     * which the lighting eval never reads.
     * <p>
     * Written for every lit group, selector 0 included, because the push buffer is shared by the whole flush and a
     * stale selector would fog the next draw. A group whose projection is not the perspective one (an orthographic GUI
     * projection, where the game has fog off anyway) is written with selector 0 and counted, so "the projection was not
     * one this reconstruction can read" is a number rather than a silently unfogged batch.
     */
    /** {@return the lit groups whose fog block was written} - the report's witness that the path is live. */
    long litFogGroupCount() {
        return this.litFogGroups;
    }


    /** {@return the lit groups drawn unfogged because their projection is not perspective}. */
    long litFogSkipCount() {
        return this.litFogSkippedNonPerspective;
    }

    void facet$writeLitFogPush(ImmediateGroup group, ByteBuffer push) {
        float[] projection = group.projection;
        // The exact shape the reconstruction reads: a symmetric perspective. P00 and P11 scale the eye's x and y,
        // P[11] = -1 makes clip.w the eye depth, and P02/P12/P03/P13 must be zero or clip.x/clip.y would carry an
        // eye.z or translation term the two scales cannot undo. A projection outside this set is drawn unfogged and
        // counted rather than reconstructed approximately.
        boolean perspective = projection != null && projection.length >= 16
                && Math.abs(projection[11] + 1.0f) < 1.0e-3f
                && Math.abs(projection[8]) < 1.0e-6f && Math.abs(projection[9]) < 1.0e-6f
                && Math.abs(projection[12]) < 1.0e-6f && Math.abs(projection[13]) < 1.0e-6f
                && projection[0] != 0.0f && projection[5] != 0.0f;
        float[] fog = group.fog;
        if (fog == null || !perspective) {
            push.putFloat(240 + 12, 0.0f); // u_FogParams.w: 0 = mode NONE
            if (fog != null) {
                this.litFogSkippedNonPerspective++;
                if (this.litFogSkipLogs < 4) {
                    this.litFogSkipLogs++;
                    System.out.println("[Facet] FACET_LIT_FOG_SKIPPED frame=" + this.frame.frameId
                            + " format=" + group.formatId + " batches=" + group.batches
                            + " reason=the projection is not the perspective one the eye-space reconstruction reads"
                            + " proj00=" + (projection == null ? Float.NaN : projection[0])
                            + " proj11=" + (projection == null ? Float.NaN : projection[11])
                            + " (drawn unfogged; the GUI is the caller and has fog off)");
                }
            }
            return;
        }
        push.putFloat(224, fog[4]);
        push.putFloat(228, fog[5]);
        push.putFloat(232, fog[6]);
        push.putFloat(236, fog[7]);
        push.putFloat(240, fog[1]);
        push.putFloat(244, fog[2]);
        push.putFloat(248, fog[3]);
        push.putFloat(252, fog[0]);
        // The projection's own two scale factors, in the .w components the lighting eval ignores:
        // u_Light0Dir.w at 128+12 and u_Light1Dir.w at 128+28. Written after the lighting loop above.
        push.putFloat(140, projection[0]);
        push.putFloat(156, projection[5]);
        this.litFogGroups++;
    }


    /** {@return whether a queued batch for this target samples the published outline image}. */
    boolean facet$queuedForTargetUsesPublished(long target) {
        if (this.presentSwapchain.publishedChainOutput == null || this.presentSwapchain.publishedChainTexture == 0) {
            return false;
        }
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.target == target && group.texture == this.presentSwapchain.publishedChainTexture) {
                return true;
            }
        }
        return false;
    }


    /** Called by the upload hook with the image the game is uploading, so the mirror need not read GL back. */


    /** How many animated sprite uploads flushed the queued immediate groups because one samples the atlas. */
    long animatedUploadFlushes;

    /** In-world animated sprite mirror updates: count, total and worst nanoseconds (see announceAnimatedUpload). */
    long inWorldAnimMirrorCalls;

    long inWorldAnimMirrorNanos;

    long inWorldAnimMirrorWorstNanos;


    /**
     * Diagnostic only: {@code -Dfacet.vulkan.skipAnimatedUploads=true} drops every animated sprite frame, so the
     * atlas keeps its first frame. It measures the ceiling of the animation path on tick frames (the aligned profile
     * r69prof put it at 85 samples against Celeritas's 31); never an acceptance configuration.
     */
    static final String SKIP_ANIMATED = System.getProperty("facet.vulkan.skipAnimatedUploads", "");

    /** {@code true} or {@code all}: return before anything. */
    static final boolean SKIP_ANIMATED_UPLOADS = "true".equals(SKIP_ANIMATED) || "all".equals(SKIP_ANIMATED);

    /** {@code flush}: everything but the flush of a queued group that samples the atlas. */
    static final boolean SKIP_ANIMATED_FLUSH = "flush".equals(SKIP_ANIMATED);

    /** {@code upload}: the checks and the flush, but not the mirror update (conversion, staging, copies). */
    static final boolean SKIP_ANIMATED_MIRROR = "upload".equals(SKIP_ANIMATED);

    /**
     * {@code load} / {@code world}: the whole path, but only before / only after the first world pass. Splits the
     * ~17,000 resource-loading uploads from the few hundred in-world ones (r79-source, r79-time).
     */
    static final boolean SKIP_ANIMATED_BEFORE_WORLD = "load".equals(SKIP_ANIMATED);

    static final boolean SKIP_ANIMATED_IN_WORLD = "world".equals(SKIP_ANIMATED);

    /** Set by the first world pass and never cleared: the boundary the load/world split asks about. */
    boolean worldPassSeen;


    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height) {
        this.textureMirrorCoordinator.announceDynamicTexture(glTextureId, pixels, width, height);
    }

    public void announceDynamicTexture(int glTextureId, int[] pixels, int width, int height, boolean fromSplash) {
        this.textureMirrorCoordinator.announceDynamicTexture(glTextureId, pixels, width, height, fromSplash);
    }

    boolean queuedGroupUsesTexture(int glTextureId) {
        return this.textureMirrorCoordinator.queuedGroupUsesTexture(glTextureId);
    }

    boolean queuedDrawableGroupUsesTexture(int glTextureId) {
        return this.textureMirrorCoordinator.queuedDrawableGroupUsesTexture(glTextureId);
    }

    public void announceTextureUpload(int glTextureId, java.awt.image.BufferedImage image) {
        this.textureMirrorCoordinator.announceTextureUpload(glTextureId, image);
    }

    public void beginAnimationUploads(int glTextureId) {
        this.textureMirrorCoordinator.beginAnimationUploads(glTextureId);
    }

    public void endAnimationUploads() {
        this.textureMirrorCoordinator.endAnimationUploads();
    }

    int animationAnnounceTarget(int bound) {
        return this.textureMirrorCoordinator.animationAnnounceTarget(bound);
    }

    public void announceAnimatedUpload(int[][] data, int width, int height, int x, int y) {
        this.textureMirrorCoordinator.announceAnimatedUpload(data, width, height, x, y);
    }

    public void invalidateTexture(int glTextureId) {
        this.textureMirrorCoordinator.invalidateTexture(glTextureId);
    }

    void facet$reportGllessInvalidation(int glTextureId) {
        this.textureMirrorCoordinator.facet$reportGllessInvalidation(glTextureId);
    }

    void facet$noteMirrorCurrent(int texture) {
        this.textureMirrorCoordinator.facet$noteMirrorCurrent(texture);
    }

    void ensureLightmapMirror() {
        this.textureMirrorCoordinator.ensureLightmapMirror();
    }

    static java.nio.ByteBuffer facet$argbToRgba(int[] pixels) {
        return Lane2TextureMirrorCoordinator.facet$argbToRgba(pixels);
    }

    void facet$lightmapStage(String stage) {
        this.textureMirrorCoordinator.facet$lightmapStage(stage);
    }

    boolean facet$uploadLightmapOwnerPixels(org.soutalab.facet.vulkan.VulkanGlTexture image, int[] pixels, int side) {
        return this.textureMirrorCoordinator.facet$uploadLightmapOwnerPixels(image, pixels, side);
    }

    boolean facet$supplyMirrorForModel(int glTextureId) {
        return this.textureMirrorCoordinator.facet$supplyMirrorForModel(glTextureId);
    }

    boolean facet$supplyMirror(int glTextureId, VulkanGlTexture existing) {
        return this.textureMirrorCoordinator.facet$supplyMirror(glTextureId, existing);
    }

    void facet$noteMirrorDeferred(int glTextureId, String why) {
        this.textureMirrorCoordinator.facet$noteMirrorDeferred(glTextureId, why);
    }

    static boolean facet$supplyFailureDropsMirror(boolean entryPreExisted, boolean mirrorHasFullContent) {
        return Lane2TextureMirrorCoordinator.facet$supplyFailureDropsMirror(entryPreExisted, mirrorHasFullContent);
    }

    void facet$debugMirrorRequest() {
        this.textureMirrorCoordinator.facet$debugMirrorRequest();
    }

    /**
     * Establishes the whole image for a directly sampled texture - the atlas or the light map - exactly once per generation.
     * <p>
     * A full readback is the only way to get a texture whose pixels never came through an announcement, so it stays. When the
     * announced pixels are already in this image the readback is redundant and is skipped, and the skip is counted: those
     * skips are the stream that used to run once per animation frame.
     * <p>
     * A readback that cannot answer is not the end of the supply: the game may have handed the whole surface over as an
     * announced image, and that is a source no readback has to serve. The fallback runs only after the readback has
     * <em>thrown</em>, so the healthy path pays neither the extra lookup nor a different order - and it is the same
     * announcement-then-capture order the invalidation path already uses, applied to the one supply that had no arm
     * for it. Without it the mirror is left content-less (round 8's honest state) while the pixels for it were already
     * in this process; the terrain pass then skips a frame it could have drawn.
     */
    void facet$establishAtlasImage(int glTextureId, VulkanGlTexture image, String what) {
        if (this.textureRegistry != null && this.textureRegistry.canSkipReadback(glTextureId)
                && !VulkanTextureRegistry.captureStore().textureHasPendingPatches(glTextureId, 0)) {
            // Pending backlog patches are real un-applied writes: skipping the re-read while they wait would
            // leave the mirror at the announced fraction forever.
            this.textureRegistry.consumeReadback(glTextureId);
            this.textureStats.noteDirectMirrorFromAnnouncement();
            this.readbackSkippedAfterAnnouncement++;
            facet$noteDirectSupply(what, glTextureId, image, "announcement-skip");
            return;
        }
        try {
            image.uploadFromGlTexture(glTextureId, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
        } catch (RuntimeException | LinkageError readbackFailure) {
            // The capture cannot answer for this name (no whole surface and no patch backlog in the stub - the
            // over-budget atlas of a large pack is the shape that was measured). An announcement is a whole surface by
            // definition, so it is asked for before the failure is allowed to leave the mirror empty - but only when
            // it describes the surface this name has now, because the atlas is announced once and re-stitched later.
            int[] current = textureSize(glTextureId);
            if (this.textureRegistry == null
                    || !this.textureRegistry.hasAnnouncedImageOfExtent(glTextureId, current[0], current[1])
                    || !this.textureRegistry.applyAnnouncedTo(image, glTextureId)) {
                throw readbackFailure;
            }
            this.textureStats.noteDirectMirrorFromAnnouncement();
            facet$noteDirectSupply(what, glTextureId, image, "announced-fallback");
            return;
        }
        if (this.textureRegistry != null) {
            this.textureRegistry.markFullyInitialized(glTextureId);
        }
        // Which of the two paths the atlas actually took, and what the mirror holds afterwards: the 268-mod E2E pack
        // reports atlasFull=false while its atlas descriptor shows 8192x8192 writes, and the supply arms above are
        // the only candidates. One bounded line per path answers it instead of another round of reading.
        facet$noteDirectSupply(what, glTextureId, image, "readback");
    }


    /** Names a directly sampled texture's supply arm and the mirror's state afterwards, bounded to a few lines each. */
    void facet$noteDirectSupply(String what, int glTextureId, VulkanGlTexture image, String arm) {
        if (this.directSupplyLogs >= 8) {
            return;
        }
        this.directSupplyLogs++;
        System.out.println("[Facet] FACET_DIRECT_SUPPLY what=" + what + " glTexture=" + glTextureId
                + " arm=" + arm + " mirror=" + (image == null ? "none" : image.width() + "x" + image.height())
                + " full=" + (image != null && image.hasFullContent())
                + " readbackSkips=" + this.readbackSkippedAfterAnnouncement);
    }


    /** Bounded count for {@link #facet$noteDirectSupply}. */
    int directSupplyLogs;


    /**
     * Handles a GL texture id being fully (re)allocated: a resource reload, a re-stitch, or an id that came back for
     * different content.
     * <p>
     * The mirror for the id is dropped before the new pixels are announced, so an image can never outlive the content it
     * was built from. The directly sampled textures release their reference and are re-established on the next frame from
     * the fresh image the registry creates; a descriptor is keyed by the image it samples, so it is recomputed rather
     * than reused.
     */
    public void onGlTextureReallocated(int glTextureId) {
        // A deleted name is no framebuffer's colour attachment any more; its next owner must not inherit the record.
        this.publishedTextures.forgetColorTexture(glTextureId);
        onGlTextureReallocated(glTextureId, -1, -1);
    }


    /**
     * As {@link #onGlTextureReallocated(int)}, with the incoming content's size so a same-size write keeps its mirror.
     * <p>
     * A full upload is only a new texture identity when the storage changed: {@code DynamicTexture.updateDynamicTexture}
     * reaches this method on every light-map refresh with the same id and the same 16x16, and forgetting the mirror each
     * time meant a new image, a new view and new descriptor keys per update - and a readback whenever the announce then
     * missed. A same-size write is a content replace instead: the entry is kept, marked stale, and the announcement that
     * follows fills it in place.
     */
    public void onGlTextureReallocated(int glTextureId, int width, int height) {
        this.glTextureDeletions++;
        // A reallocated id is a new identity: the lazy supply owes it a fresh attempt whatever the last serial was.
        if (glTextureId >= 0 && glTextureId < this.lazySupplySerialRecorded.length) {
            this.lazySupplySerialRecorded[glTextureId] = false;
            this.lazySupplySerialByTexture[glTextureId] = 0L;
        }
        boolean sameSize = width > 0 && height > 0 && this.textureRegistry != null
                && this.textureRegistry.hasEntry(glTextureId, width, height);
        if (sameSize) {
            // Marked stale, not refreshed: invalidateTexture would run the direct refresh path now, before the
            // announcement below lands, and read the texture back - the very cost this branch exists to avoid. The
            // stale mark alone keeps an unannounced write honest: the next lookup refreshes it if nothing arrives.
            this.textureRegistry.invalidate(glTextureId);
            return;
        }
        if (this.textureRegistry != null) {
            // A queued group that samples this id would resolve whatever mirror replaces it at draw time, or sample a view
            // whose image is about to be dropped. Drawing it first, against the state it was recorded with, keeps the
            // delete's ordering (the same rule the announcement path already follows for the same reason).
            if (!this.immediateWindowBusy && queuedGroupUsesTexture(glTextureId)) {
                facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_TEXTURE_LIFETIME);
            }
            this.textureRegistry.forgetTexture(glTextureId);
        }
        // Remembered so a later upload for a deleted id can be told from a re-creation (see announceDynamicTexture).
        this.forgottenByDelete.add(glTextureId);
        if (this.owner.atlasTexture != null && glTextureId == this.atlasSourceGlId) {
            this.owner.atlasTexture = null;
            this.atlasSourceGlId = 0;
            this.atlasGlId = 0;
            this.atlasRefreshCountdown = 0;
            this.atlasReestablished++;
        }
        if (this.lightmapTexture != null && glTextureId == this.lightmapSourceGlId) {
            this.lightmapTexture = null;
            this.lightmapSourceGlId = 0;
            this.lightmapGlId = 0;
            this.lightmapRefreshCountdown = 0;
            this.lightmapReestablished++;
        }
    }


    /** Split out of this class (2026-11-06); see GroupChange. */
    final GroupChange groupChange = new GroupChange(this);


    /** The lit group's light payload and replay variants; split out of this class (2026-11-06), see GroupLighting. */
    final GroupLighting lighting = new GroupLighting(this);


    void reportDirectMirrorRefreshes() {
        this.textureMirrorCoordinator.reportDirectMirrorRefreshes();
    }

    public void invalidateBoundTexture() {
        // The per-sprite invalidation the animation hook issues beside the announcement: 16 calls a tick, and the
        // only Facet work in the tick that no other name covers.
        FramePassTimings.begin("animInvalidate");
        try {
            this.lastInvalidationOrigin = "invalidateBoundTexture";
            int bound = NativeTextureBindings.current().texture2d();
            if (bound != 0) {
                invalidateTexture(bound);
            }
        } finally {
            FramePassTimings.end("animInvalidate");
        }
    }


    public void setTexture2dEnabled(boolean enabled) {
        this.immediateState.texture2dEnabled(enabled);
        this.immediateStatistics.noteImmediateStateCalls();
    }

    public void bindTexture(int glTextureId) {
        this.immediateState.bindTexture(glTextureId);
        this.immediateStatistics.noteImmediateStateCalls();
        this.textureStats.noteBindTextureCall();
    }


    /**
     * The skip the {@code GlStateManager.bindTexture} hook asks for before it forwards: the game calls that method for
     * every glyph, and the same font sheet is bound again each time, so the mirror call is a no-op. Measured on an F3
     * leg: 1,628,711 arrivals for 1,280,000 glyphs. The comparison is per unit inside the mirror, so a light-map bind
     * on unit 1 is never skipped because unit 0 happens to hold the same name.
     */
    public boolean skipUnchangedBind(int glTextureId) {
        if (!this.immediateState.bindWouldChangeNothing(glTextureId)) {
            return false;
        }
        this.textureStats.noteBindShortCircuit();
        return true;
    }

    public void setColor(float red, float green, float blue, float alpha) {
        // The state mirror already keeps this colour (immediateState.color); the flag only says whether the game has ever
        // set one, which is what decides between the mirror and the GL read on the position-only path.
        this.colorMirrorHasValue = true;
        this.immediateState.color(red, green, blue, alpha);
        // The stub answers glGetFloatv(GL_CURRENT_COLOR) from its own record; without this a mod that set a colour and
        // queried it back got the stub's default white.
        org.soutalab.facet.vulkan.GlsmImmediateState.current().color(red, green, blue, alpha);
        this.immediateStatistics.noteImmediateStateCalls();
    }


    public void activeTextureUnit(int unit) {
        this.immediateState.activeTextureUnit(unit);
    }

    public void depthFunc(int func) {
        if (this.immediateState.depthFunc() != func) {
            facet$fontDrawStateBoundary();
        }
        this.immediateState.depthFunc(func);
    }


    /** The game-side frames of the current call stack, innermost first: which call site this projection came from. */


    /** Opt-in trace of the matrix multiplies the mirror receives; see {@link #multiplyMatrix}. */
    static final boolean MATRIX_TRACE = DebugProps.bool("facet.vulkan.matrixTrace");

    static int matrixTraceDumps;


    public void matrixMode(int glMode) {
        this.glStateForwarder.matrixMode(glMode);
    }

    public void loadIdentity() {
        this.glStateForwarder.loadIdentity();
    }

    public void ortho(double left, double right, double bottom, double top, double near, double far) {
        this.glStateForwarder.ortho(left, right, bottom, top, near, far);
    }

    public void translate(double x, double y, double z) {
        this.glStateForwarder.translate(x, y, z);
    }

    public void rotate(float angle, float x, float y, float z) {
        this.glStateForwarder.rotate(angle, x, y, z);
    }

    public void scale(float x, float y, float z) {
        this.glStateForwarder.scale(x, y, z);
    }

    public void perspective(float fovDegrees, float aspect, float near, float far) {
        this.glStateForwarder.perspective(fovDegrees, aspect, near, far);
    }

    public boolean mirrorGluPerspective(float fovDegrees, float aspect, float near, float far) {
        return this.glStateForwarder.mirrorGluPerspective(fovDegrees, aspect, near, far);
    }

    void reportGluPerspective(float fovDegrees, float aspect, float near, float far, float[] before) {
        this.glStateForwarder.reportGluPerspective(fovDegrees, aspect, near, far, before);
    }

    void reportSkippedGluPerspective(float fovDegrees, float aspect, float near, float far) {
        this.glStateForwarder.reportSkippedGluPerspective(fovDegrees, aspect, near, far);
    }

    static String gluPerspectiveSite() {
        return Lane2GlStateForwarder.gluPerspectiveSite();
    }

    public void frustum(double left, double right, double bottom, double top, double near, double far) {
        this.glStateForwarder.frustum(left, right, bottom, top, near, far);
    }

    public void multiplyMatrix(java.nio.FloatBuffer buffer) {
        this.glStateForwarder.multiplyMatrix(buffer);
    }

    public void pushMatrix() {
        this.glStateForwarder.pushMatrix();
    }

    public void popMatrix() {
        this.glStateForwarder.popMatrix();
    }

    /**
     * Seeds the mirrored projection and modelview from OpenGL once, at the moment the world camera is fully applied.
     * <p>
     * The earlier seed ran at the first comparison, which is a moment when GL itself holds the identity - the first batch
     * of a frame is offered during a pass like the GUI's, after that pass reset both stacks - so it copied the wrong
     * moment rather than the wrong matrix. The camera setup is the right moment: {@code func_78479_a} has by then applied
     * the nausea wobble, {@code orientCamera}'s rotations and its interpolated eye-position translation, and nothing later
     * in the frame resets the stack until the next pass. It is one read, not two per batch, and it happens before the
     * comparison counters move, so they still measure tracking rather than the copy.
     */
    public void seedMirrorFromCameraSetup() {
        if (this.mirrorSeeded) {
            return;
        }
        this.mirrorSeeded = true;
        // Nothing to seed from: the matrices a GL read would return belong to a context that does not exist, and the
        // queries answer the identity. Seeding the mirror from that would replace a camera transform the hooks did
        // observe with the identity - measured, the world then draws from the origin as a wedge instead of a plane.
        // The mirror already holds what the hooked GlStateManager calls produced, and the projection comes from
        // applyDerivedProjection, so the honest answer is to leave it alone.
    }


    /** {@return one line per off-target render target that received batches}, for the per-target work's sizing. */
    public String offTargetSummary() {
        StringBuilder text = new StringBuilder();
        for (it.unimi.dsi.fastutil.longs.Long2IntMap.Entry entry : this.offTargetBatchesByTarget.long2IntEntrySet()) {
            text.append(entry.getLongKey()).append(':').append(entry.getIntValue())
                    .append('(').append(pairOfOffTargetIdentity(entry.getLongKey())).append(") ");
        }
        return text.length() == 0 ? "none" : text.toString().trim();
    }


    /**
     * Which of the two owned pairs an off-target identity's draws render into. The rule itself is stated once, in
     * {@link GllessFrameTarget#pairLabelForIdentity(long)}, which owns the pairs; this is the name the backend's
     * counters use so a reported identity is never read against the wrong image.
     */
    static String pairOfOffTargetIdentity(long identity) {
        return GllessFrameTarget.pairLabelForIdentity(identity);
    }


    /** {@return the owned pairs' own creation/clear/self-test counters, or "none" for the GL bridge}. */
    String frameTargetPairSummary() {
        GllessFrameTarget glless = offTargetTarget();
        return glless == null ? "none" : glless.pairSummary();
    }


    /**
     * {@return the last refusal reason}, with the "unrecorded" marker expanded into the shape the offer stored -
     * the string is built here, where a reader asked for it, instead of on every offered batch.
     */
    String facet$refusalText() {
        String reason = this.immediateLastRefusal;
        if (reason != null && "unrecorded".equals(reason) && this.immediateOfferFormat >= 0) {
            return "unrecorded (format=" + this.immediateOfferFormat + " stride=" + this.immediateOfferStride
                    + " mode=" + this.immediateOfferMode + " count=" + this.immediateOfferVertices + ")";
        }
        return reason;
    }

    /**
     * {@return whether the most recent refusal was the custom-program shutter} - the typed form of
     * the refusal {@link #lastRefusal()} names in text, for the retained draw entry's branch on the
     * kind (DP-02's exit). Read immediately after the refused offer returns, on the same thread;
     * the next offer resets it.
     */
    public boolean lastRefusalWasCustomProgram() {
        return this.lastRefusalCustomProgram;
    }

    public String lastRefusal() {
        if (this.immediateLastRefusal != null && this.immediateLastRefusal.startsWith("unrecorded")) {
            // The refusal never named itself; the stage says where the batch stopped. Stages are set at the checkpoints of
            // the offer path below, so a number here is a location and not a guess.
            return facet$refusalText() + " stage=" + this.offerStage;
        }
        return facet$refusalText();
    }


    /** Clear-mask-0 ordering flushes: {@code glClear(0)} clears nothing, so ordering it is not GL's contract. */
    long clearOrderFlushesZeroMask;

    /** {@return calls to {@link #flushBeforeClear} whose mask was 0}, so the share can be priced. */
    public long clearOrderZeroMaskFlushes() {
        return this.clearOrderFlushesZeroMask;
    }


    /**
     * Whether the ordering flush a {@code glClear} asks for can be skipped because the clear's own image has no
     * pending draws.
     * <p>
     * The flush exists for one rule (audit S10): what the renderer already accepted has to reach the image before the
     * clear erases it. It is a rule about <em>one image</em>. The queue, though, holds groups for every target the
     * frame has offered, and the flush draws all of them - so a clear on a mod's framebuffer used to submit the
     * window's own composite groups, which that clear cannot touch, and open a window for them.
     * <p>
     * Measured on leg {@code r61a-defer} (AMD RX 6400, 1680 world frames): {@code facet/clears[main=38690
     * foreign=8058]} - 27.8 clears a frame, 83% of them on the main framebuffer - and every foreign clear logged
     * {@code queued=1 lastQueuedTarget=0x0}: the queue held a group for the window identity, the clear named a mod's
     * framebuffer, and the flush drew the former for a clear that could not reach it. The marker route this replaced
     * (attach the clear to a queued group of its own target) never fired once - {@code clearOrderDeferred=0} - because
     * a mod clears its framebuffer right after binding it, before it has queued a draw.
     * <p>
     * So the question is not "can the clear ride the queue" but "does the clear's image have anything queued". The
     * answer is the same one {@link #facet$gameClear} acts on, read from the same state: the stub's current draw
     * framebuffer, resolved to an object identity the same way (the raw name first, then the colour texture the attach
     * recorded). Two identities share an image and must be treated as one: the main identity and identity 0 both draw
     * into the frame image ({@code routeLabelForBinding}); every other non-main identity owns its own chain pair.
     */
    static final boolean CLEAR_SKIP_FLUSH =
            DebugProps.bool("facet.vulkan.clearSkipFlush", true);


    /** Clear-order flushes skipped because the clear's own image had no pending draws. */
    long clearOrderSkipped;

    /** {@return clear-order flushes skipped by {@link #CLEAR_SKIP_FLUSH}}, so the window saving can be priced. */
    public long clearOrderSkippedFlushes() {
        return this.clearOrderSkipped;
    }


    /** The GL clear bits this renderer owns: colour (0x4000) and depth (0x0100). Stencil is not implemented. */
    static final int CLEAR_ORDER_MASK = 0x4100;


    /**
     * {@return whether a GL clear mask names an attachment this renderer owns}, the mask half of the clear-order rule.
     * <p>
     * A clear of neither colour nor depth erases nothing the renderer holds, so the accepted draws have nothing to be
     * ordered against. Stencil is the case that matters: the measured scene's dominant clear is ModularUI's
     * {@code Stencil#reset} (mask 0x400), issued between GUI widgets, and it used to submit the GUI batch it cannot
     * touch - one window per widget.
     */
    static boolean facet$clearNamesOwnedAttachment(int mask) {
        return (mask & CLEAR_ORDER_MASK) != 0;
    }


    /** Clear-order flushes skipped because the clear named neither colour nor depth. */
    long clearOrderNoTargetMask;

    /** {@return clear-order flushes skipped for a mask this renderer does not own}, so the share can be priced. */
    public long clearOrderNoTargetMaskFlushes() {
        return this.clearOrderNoTargetMask;
    }

    public void flushBeforeClear(int mask) {
        if (this.immediateWindowBusy) return; // bridge GL state restore must not recursively flush
        if (mask == 0) {
            this.clearOrderFlushesZeroMask++;
        }
        if (!facet$clearNamesOwnedAttachment(mask)) {
            // A clear of neither colour nor depth erases nothing this renderer owns, so there is nothing for the
            // accepted draws to be ordered against. The rule was written for mask 0 alone; the measured scene's
            // dominant clear is ModularUI's stencil reset (mask 0x400, `Stencil#reset`), which arrives between GUI
            // widgets and used to submit the GUI batch it cannot touch - one window per widget.
            this.clearOrderNoTargetMask++;
            this.immediateStatistics.noteClearOrderFlushes();
            return;
        }
        if (facet$carryMainClearInQueue(mask)) {
            // The clear rides the queue instead of opening a window for it: the pending groups and the clear are
            // recorded in one pass, in GL's own order (draws, then the clear that erases them). See
            // {@link #facet$carryMainClearInQueue}.
            this.immediateStatistics.noteClearOrderFlushes();
            return;
        }
        if (CLEAR_SKIP_FLUSH && !facet$clearNeedsOrderingFlush()) {
            this.clearOrderSkipped++;
            this.immediateStatistics.noteClearOrderFlushes();
            return;
        }
        // The clear-order flush is an ordering flush, not a draw boundary (the window census' stamp).
        this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
        facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_CLEAR_ORDER);
        this.immediateStatistics.noteClearOrderFlushes();
    }


    /**
     * {@code -Dfacet.vulkan.mainClearInQueue}: carry the main framebuffer's {@code glClear} in the draw queue.
     * <p>
     * The clear-order flush exists for one rule (audit S10): what the renderer already accepted has to reach the image
     * before the clear erases it. For the main framebuffer that rule was implemented by <em>submitting</em> the pending
     * groups - a window of their own - and then letting the frame machinery clear at the next pass begin. Two passes
     * where one would do, and the window is the expensive half: measured on leg {@code r63kpi-facet-r1}, 20.4
     * windows a frame at 20.94 us each, of which {@code clearOrderFlushes} 28.4 calls a frame leave 8.1 that actually
     * flush.
     * <p>
     * The queue already expresses the order the rule needs: a group carries the clears that arrived after it
     * ({@code ImmediateGroup.postClears}), and the window records them as one {@code vkCmdClearAttachments} between the
     * draws before and after - the route the non-main framebuffers have used since {@code facet$gameClear} was
     * written. So the main clear can ride the same carrier, and the flush it used to force is not needed at all.
     * <p>
     * The two decisions have to agree, because a "carry" here skips the flush and the clear's own route is then the
     * only thing that orders it. They are made in one place: this method attaches the clear to the last queued group of
     * the main image and records the mask it carried, and {@link #facet$takeCarriedMainClear} - called by the stub
     * once the clear has been OR'd into its pending mask - consumes that mask so the latch and the acquire do not apply
     * the same clear a second time. A mask that does not match the reservation is left pending, so a clear this method
     * did not carry still reaches the frame by the route it always had.
     * <p>
     * On by default on the alpha line (item 676's remainder): the frame-start main clear is the one ordering
     * entrance whose predicate provably fires on the queue a HUD frame leaves behind - the previous frame's
     * overlay groups are still queued for the main image, so {@link #facet$clearNeedsOrderingFlush} answers
     * true and the clear opens the frame-boundary drain window hud-leg-676 measured (drainWindows 1.0 a frame,
     * its time inside the world-side flush). Carried, that clear rides the last of those groups instead and
     * the drain's window is the next window's in-pass draw. {@code =false} restores the pre-carry route
     * exactly. The edge the original default-off left open - a carried clear whose group is discarded before
     * it is drawn - is closed by {@link #facet$rescueCarriedMainClearsFromDrop}: the discard hands the
     * clear back to the stub's pending mask, so the latch applies it as it would have had it never been
     * carried.
     */
    static final boolean MAIN_CLEAR_IN_QUEUE =
            DebugProps.bool("facet.vulkan.mainClearInQueue", true);


    /** Main-framebuffer clears carried by the queue instead of by a window of their own. */
    long mainClearsQueued;

    /** {@return main-framebuffer clears carried by the queue}, so the window saving can be priced. */
    public long mainClearsQueuedCount() {
        return this.mainClearsQueued;
    }


    /** Carried main clears handed back to the frame machinery because their group was discarded undrawn. */
    long mainClearsRescued;

    /** {@return carried main clears rescued at a queue discard}, so a leg can price the drop edge. */
    public long mainClearsRescuedCount() {
        return this.mainClearsRescued;
    }


    boolean facet$queueCanCarryMainClear(int mask) {
        return this.clearCoordinator.facet$queueCanCarryMainClear(mask);
    }


    /** Why {@link #facet$queueCanCarryMainClear} refused, one counter per reason, so a leg names the blocker. */
    long mainClearRefusedNoMask;

    long mainClearRefusedBusy;

    long mainClearRefusedForeign;

    long mainClearRefusedScissor;

    long mainClearRefusedNoTarget;

    long mainClearRefusedRawWrites;

    long mainClearRefusedNoGroup;


    /** {@return the refusal census, so a leg that carries nothing says which guard stopped it}. */
    String mainClearRefusalSummary() {
        return "noMask=" + this.mainClearRefusedNoMask + " busy=" + this.mainClearRefusedBusy
                + " foreign=" + this.mainClearRefusedForeign
                + " scissor=" + this.mainClearRefusedScissor + " noTarget=" + this.mainClearRefusedNoTarget
                + " rawWrites=" + this.mainClearRefusedRawWrites + " noGroup=" + this.mainClearRefusedNoGroup;
    }


    /**
     * GLSM stage 2 (S2-2): the carried main clear's reservation mask, read from the
     * ClearState, the reservation's only owner since stage 5 stage 7.
     */
    int facet$carriedReservationMask() {
        return this.glsmFrameState.clearState().carriedMask();
    }


    /** Drops the carried reservation in its only owner, the ClearState. */
    void facet$dropCarriedReservation() {
        this.glsmFrameState.clearState().clearCarried();
    }


    boolean facet$carryMainClearInQueue(int mask) {
        return this.clearCoordinator.facet$carryMainClearInQueue(mask);
    }


    /**
     * Consumes the stub's pending clear mask when the queue carried this clear, so the latch and the window acquire do
     * not apply it a second time.
     * <p>
     * Called by the entrance's clear recording after it has OR'd the clear into the pending mask. An exact match is
     * required: a mask that also carries a clear this method did not carry is left pending, and the frame machinery
     * applies it at the next pass begin - which is the order GL gives it anyway, because that clear came later.
     *
     * @return whether the mask was consumed
     */
    public boolean facet$takeCarriedMainClear(int mask) {
        int carried = facet$carriedReservationMask();
        if (!facet$carriedClearMatches(carried, mask)) {
            return false;
        }
        facet$dropCarriedReservation();
        FramebufferClearState.current().consumePending();
        return true;
    }


    /**
     * Whether the pending mask is exactly the clear the queue carried.
     * <p>
     * Extracted so the rule can be pinned without a device, the same shape as the other decision tables here. It is a
     * containment test rather than an equality one because the stub ORs the mask: a clear of colour+depth that follows
     * a depth-only clear of the same frame leaves {@code 0x4100} pending, and the carried clear is still the one that
     * has to be consumed. A mask carrying a bit the reservation does not name belongs to a clear this method did not
     * carry, and consuming it would drop that clear - so it is left pending for the frame machinery.
     */
    static boolean facet$carriedClearMatches(int carriedMask, int clearMask) {
        return carriedMask != 0 && (carriedMask & clearMask) == clearMask;
    }


    /** Drops a reservation that no clear consumed, so a later clear cannot be carried with an earlier one's values. */
    void facet$forgetCarriedMainClear() {
        facet$dropCarriedReservation();
    }


    /**
     * Hands the main clears riding the queue back to the frame machinery, before the queue is discarded.
     * <p>
     * A carried clear exists only as its group's {@code postClears} once the stub has consumed the pending
     * mask ({@link #facet$takeCarriedMainClear} spends the reservation at record time, while the group is
     * still queued), so a group discarded undrawn - a boundary drop, a replacement, an ordering flush that
     * failed - would take the frame's clear with it, and the image would keep the previous frame's picture
     * under the next one. The rescue re-pends each carried clear the discard set holds, under the owner and
     * with the values it was issued with, so the latch at the next pass begin applies it exactly as it would
     * have had the queue never carried it. Only main-image groups are scanned: a non-main framebuffer's
     * clear rides its own group by the {@code facet$gameClear} route and is owned by that image's latch,
     * and re-pending one of those as a main clear would erase the wrong image.
     */
    void facet$rescueCarriedMainClearsFromDrop() {
        long main = this.targetRegistry.mainIdentity();
        for (ImmediateGroup group : this.immediateGroups) {
            if ((group.target != main && group.target != 0L) || group.postClears == null) {
                continue;
            }
            for (QueuedClear clear : group.postClears) {
                // S2-2: the rescue is a transition inside the ClearState - the carried
                // clear folds back into the pending table under the main identity, and
                // the frame latch applies it at the next pass begin. No re-pend leaves
                // the state machine, and the issue is not counted twice: it was counted
                // when the queue took the clear.
                this.glsmFrameState.clearState().rescueCarriedToPending(main, clear.mask,
                        clear.rgba, clear.depth, clear.channelMask);
                this.mainClearsRescued++;
            }
        }
    }


    /**
     * {@return whether the clear about to be issued needs the ordering flush}, the predicate behind
     * {@link #CLEAR_SKIP_FLUSH}.
     * <p>
     * It answers the same question {@link #facet$gameClear} answers when the clear reaches the stub, and it answers it
     * from the same state: the stub's current draw framebuffer, resolved to an object identity the same way (the raw
     * name first, then the colour texture the attach recorded). The two must agree, because a "no" here skips the flush
     * and the clear's own route (in-pass, standalone or latch) is then the only thing that orders it.
     */
    boolean facet$clearNeedsOrderingFlush() {
        if (offTargetTarget() == null) {
            return true; // the GL bridge has no pair queue: the flush is the only ordering there is
        }
        if (COALESCE_RAW_WRITES && !this.pendingRawWrites.isEmpty()) {
            // The flush also records the coalesced texture copies. Skipping would move them past the clear, and a copy
            // into the very texture the clear covers is an ordering the queue does not express.
            return true;
        }
        int drawFbo = FramebufferBindings.current().drawFramebuffer();
        if (drawFbo < 0) {
            return true;
        }
        long identity = drawFbo <= 0 ? Long.MIN_VALUE
                : this.targetRegistry.identityForFramebufferName(drawFbo);
        if (identity == Long.MIN_VALUE && drawFbo > 0) {
            int colorTexture = FramebufferAttachmentTable.current().colorTexture(drawFbo);
            if (colorTexture != 0) {
                identity = facet$framebufferIdentityForColorTexture(colorTexture);
            }
        }
        return facet$clearNeedsOrderingFlushDecision(true, false,
                identity != Long.MIN_VALUE, facet$queueHoldsImageOf(identity));
    }


    /**
     * The decision table behind {@link #facet$clearNeedsOrderingFlush}, as a pure function so the rule can be pinned
     * without a device.
     * <p>
     * Each input is one of the reasons the flush is still needed, and the answer is "skip" only when none of them
     * applies:
     * <ul>
     * <li>{@code pairQueueAvailable} - the GL bridge has no pair queue, so the flush is the only ordering there is;</li>
     * <li>{@code rawWritesPending} - the flush also records the coalesced texture copies, and a copy into the texture
     *     the clear covers is an ordering the queue does not express;</li>
     * <li>{@code identityResolved} - an unresolved framebuffer cannot be shown to have nothing queued;</li>
     * <li>{@code imageHasPendingDraws} - the clear's own image has queued draws, which the clear must erase.</li>
     * </ul>
     */
    static boolean facet$clearNeedsOrderingFlushDecision(boolean pairQueueAvailable, boolean rawWritesPending,
                                                           boolean identityResolved, boolean imageHasPendingDraws) {
        return !pairQueueAvailable || rawWritesPending || !identityResolved || imageHasPendingDraws;
    }


    /**
     * {@return whether the queue holds a draw into the image {@code identity} renders into}, the carrier scan the clear
     * skip needs.
     * <p>
     * The main identity and identity 0 both draw into the frame image, so a clear on either is ordered against both;
     * every other non-main identity owns its own chain pair, so its draws are ordered against its own identity alone.
     */
    boolean facet$queueHoldsImageOf(long identity) {
        long main = this.targetRegistry.mainIdentity();
        boolean frameImage = identity == main || identity == 0L;
        if (this.currentGroupUsed) {
            long open = this.currentGroupTarget;
            if (open == identity || (frameImage && (open == main || open == 0L))) {
                return true;
            }
        }
        for (int i = this.immediateGroups.size() - 1; i >= 0; i--) {
            long target = this.immediateGroups.get(i).target;
            if (target == identity || (frameImage && (target == main || target == 0L))) {
                return true;
            }
        }
        return false;
    }

    public void blendFunc(int sourceFactor, int destinationFactor) {
        // Only the factors Vulkan and OpenGL actually define: one run showed every particle group capturing
        // (SRC_ALPHA, ONE_MINUS_SRC_ALPHA) - exactly the constants the family asserted - plus a single group capturing
        // (6, 7), which is not a blend factor pair at all and was enough to spoil the frame when the observed values were
        // used. A mirror that records a value the API does not define is worse than one that records nothing.
        facet$fontDrawStateBoundary();
        if (!isBlendFactor(sourceFactor) || !isBlendFactor(destinationFactor)) {
            this.immediateStatistics.noteBlendFuncIgnored();
            return;
        }
        // The 2-argument form *is* the state. It used to be read and thrown away - observedBlendSrc/Dst were written
        // but the mirror was not - so the mirror kept whatever the last 4-argument tryBlendFuncSeparate left, and a
        // batch drawn under the 2-argument pair was enqueued and had its pipeline built with the wrong factors. That
        // is not a cosmetic difference: LayerSpiderEyes calls enableBlend(); disableAlpha(); blendFunc(ONE, ONE) for
        // the additive red eye layer, and with the mirror still holding (SRC_ALPHA, ONE_MINUS_SRC_ALPHA) the layer
        // came out alpha-blended instead - measured as the eye's red channel matching the reference at 0.99 while
        // green and blue sat at 0.64-0.66, which is the signature of alpha-blending an additive layer.
        //
        // GL's glBlendFunc sets the RGB and alpha factors alike, which is exactly how GlStateManager.blendFunc(int,int)
        // behaves (it assigns srcFactor/dstFactor to the alpha fields too), so all four slots take the same pair.
        this.immediateState.blendFunc(sourceFactor, destinationFactor, sourceFactor, destinationFactor);
        this.immediateStatistics.noteImmediateStateCalls();
        this.immediateStatistics.noteBlendFuncTwoArgCalls();
        this.immediateStatistics.setLastTwoArgBlendPair("(" + sourceFactor + "," + destinationFactor + ")");
        this.observedBlendSrc = sourceFactor;
        this.observedBlendDst = destinationFactor;
        this.immediateStatistics.setBlendObserved(true);
        if (sourceFactor != 0x0302 || destinationFactor != 0x0303) {
            // Anything that is not the ordinary alpha pair, kept verbatim so the outlier can be read rather than decoded.
            this.blendOutlier = "blendFunc(" + sourceFactor + "," + destinationFactor + ") at frame " + this.framesSeen;
        }
    }


    /** The blend factors the GL and Vulkan enums define: zero, one, and the 0x0300..0x0307 range. */
    static boolean isBlendFactor(int factor) {
        return factor == 0 || factor == 1 || (factor >= 0x0300 && factor <= 0x0307);
    }


    /**
     * Tells the next {@link #bindFramebuffer} that the framebuffer being bound has a different size from the shared images.
     * <p>
     * A resize replaces the game framebuffer, so the bind that follows is a generation change rather than a pass change.
     * Flushing the previous pass at that point waits on a device that is in the middle of that replacement, and the wait
     * failing marks the device stalled - permanently, by design, since nothing clears that flag. Measured: one mid-run
     * resize froze the present path (presentedFromVulkan stuck at 355 while the same duration without a resize reached
     * 785). There is no ordering to preserve either: the previous framebuffer's contents have already been presented.
     * <p>
     * Only the <b>main</b> framebuffer can replace the shared images. The hint used to fire for every framebuffer whose
     * size differed, and the game binds framebuffers of other sizes on purpose - the vanilla loading screen's own
     * framebuffer is 468x1018 against the window's 854x480 - so the flag was set while nothing was being replaced and
     * the next ordering flush <b>dropped the pending groups</b> instead of drawing them
     * ({@code FACET_REPLACE_DROP batches=1 target=854x480 frameId=0}, measured on the splash's own composite batch at
     * startup). That drop is what kept the loading screen off the window. The caller says which framebuffer it is.
     */
    public void facet$noteBindSize(int width, int height, boolean mainFramebuffer) {
        if (mainFramebuffer) {
            // The game's own framebuffer has just told us the drawable size; a cached read that disagrees is stale
            // (a resize happened) and must not be served. This is what makes the cache safe for the resize paths.
            int[] cached = CopyReadSide.windowSizeCache;
            if (cached != null && (cached[0] != width || cached[1] != height)) {
                CopyReadSide.windowSizeCache = null;
            }
            if (this.frameTarget != null && !this.frameTarget.matches(width, height)) {
                this.targetRegistry.noteReplacementAnnounced();
            }
        }
    }


    /**
     * Records which identity the game's own framebuffer field names, and its colour and depth attachments.
     * <p>
     * Called by {@code FramebufferMixin} on every framebuffer bind, with {@code mc.framebuffer}'s identity, colour
     * texture name and depth texture name, each read from the framebuffer object itself at that moment. That is what
     * makes the splash's pass route to the frame image: the identity the game's own field names is main even before
     * it is adopted, and the routing rule is keyed on the identity. The depth name is the same fact for the depth
     * route's main-depth refusal (item 419): a deferred pipeline builds its targets over this one depth texture, and
     * the value read here is the value such a pipeline reads when it builds them, because both read the object's
     * current field and this report is refreshed on every bind while pipeline construction is rare.
     */
    public void facet$noteGameFramebuffer(long identity, int colorTexture, int depthTexture) {
        if (identity == 0L) {
            return;
        }
        int previousDepth = this.gameFramebufferDepthTexture;
        this.gameFramebufferIdentity = identity;
        this.framebufferIdentityIsMain.put(identity, true);
        if (colorTexture != 0) {
            this.mainFramebufferColorNames.add(colorTexture);
        }
        this.gameFramebufferColorTexture = colorTexture;
        this.gameFramebufferDepthTexture = depthTexture;
        // Item 419, defect 1: the noted depth is one half of the pair the main-depth refusal compares, and no
        // other line in the build prints it, so a refusal that never fires leaves no trace of the value it was
        // comparing against. Print on change only - adoption rewrites the game framebuffer's depthBuffer field
        // and a resize regenerates it, so the changes are exactly the moments the value can move - bounded, and
        // with the receiving instance, so a note that lands on a different backend than the one judging routes
        // is visible as exactly that when set against FACET_DEPTH_JUDGE.
        if (depthTexture != previousDepth && this.depthNoteLogs < 32) {
            this.depthNoteLogs++;
            System.out.println("[Facet] FACET_DEPTH_NOTE backend=0x"
                    + Integer.toHexString(System.identityHashCode(this))
                    + " game=0x" + Long.toHexString(identity)
                    + " color=" + colorTexture + " depth=" + depthTexture + " prevDepth=" + previousDepth
                    + " frame=" + this.frame.frameId);
        }
    }


    /** The game framebuffer's colour texture as of its latest bind; 0 until one is reported. */
    int gameFramebufferColorTexture;


    /** The game framebuffer's depth texture as of its latest bind; 0 until one is reported. */
    int gameFramebufferDepthTexture;


    /** The game framebuffer's GL name as last reported for its identity; 0 until one is reported. */
    int gameFramebufferObjectName;


    /**
     * {@return the game framebuffer's identity when a raw framebuffer's colour attachment is that framebuffer's current
     * colour texture}, else {@link Long#MIN_VALUE}.
     * <p>
     * A mod that binds {@code mc.getFramebuffer().framebufferObject} with a raw {@code glBindFramebuffer} draws into the
     * game's own image, but the raw bind used to be reported under a synthesized identity ({@code 1<<40 | name}) that no
     * pass and no image belongs to. Measured in All the Mods 3: the first-person hand is drawn that way into framebuffer
     * 143 (colour texture 144, the game framebuffer's own), every batch was queued for identity {@code 0x1000000008f}
     * and dropped at the frame boundary ({@code unflushedTargetDropTargets=[1000000008f:frames=1480:batches=17748]}),
     * and the presented frame had no hand where Celeritas draws one. The colour texture is compared rather than the GL
     * name because a name freed by a resize can be reused by a mod's own framebuffer, while the current attachment is
     * the fact of which image the draws reach.
     */
    public long facet$gameIdentityForRawColorTexture(int colorTexture) {
        if (colorTexture == 0 || colorTexture != this.gameFramebufferColorTexture
                || this.gameFramebufferIdentity == Long.MIN_VALUE) {
            return Long.MIN_VALUE;
        }
        return this.gameFramebufferIdentity;
    }


    /**
     * {@return whether a draw framebuffer is the window's own image}.
     * <p>
     * The projection guard refuses an identity projection because the world scene would be drawn with the wrong
     * transform - measured as a sky plane clipped to slivers of pure blue. A mod's off-target sprite capture is the other
     * case: it binds a 128x128 framebuffer, draws with whatever projection the game left (identity at mod-reload time)
     * and expects clip space. The guard has to tell the two apart by target, not by refusing both.
     */
    public boolean facet$isMainDrawTarget(int framebufferObject) {
        if (framebufferObject == 0) {
            return true;
        }
        long identity = this.targetRegistry.identityForFramebufferName(framebufferObject);
        return identity == this.targetRegistry.mainIdentity() || identity == this.gameFramebufferIdentity;
    }


    /** {@return whether GL's 2D texturing is enabled in the mirror}, for the legacy immediate-mode capture. */
    public boolean facet$texture2dEnabled() {
        return this.immediateState.texture2dEnabled();
    }


    /** {@return the identity the game's own framebuffer field names}, or {@code MIN_VALUE} when none was reported. */
    public long facet$gameFramebufferIdentity() {
        return this.gameFramebufferIdentity;
    }


    /** The vanilla framebuffer deletes its colour texture with the framebuffer, including on resize. */
    public void facet$forgetDeletedFramebuffer(long identity) {
        if (identity == 0L || identity == this.gameFramebufferIdentity || this.frame.gpuStalled
                || this.context.facet$isDeviceLost()) return;
        GllessFrameTarget target = offTargetTarget();
        if (target == null) return;
        this.owner.facet$forgetPublishedTarget(identity);
        this.publishedTextures.bindColorTexture(identity, 0, 0, 0);
        this.publishedTextures.bindDepthTexture(identity, 0);
        if (this.framebufferCache != null) this.framebufferCache.retireChainPair(identity);
        target.retireChainPair(identity);
        this.targetRegistry.forgetChainPair(identity);
        this.framebufferIdentityIsMain.remove(identity);
        this.rawDeletedAttachmentTargets.remove(Long.valueOf(identity));
    }


    /** Raw FBO deletion does not delete its colour texture: keep its image until the texture is also deleted. */
    final it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<java.util.Set<Long>> rawOrphanedTargets =
            new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<java.util.Set<Long>>();

    final java.util.Set<Long> rawDeletedAttachmentTargets = new java.util.HashSet<>();

    public void facet$rawAttachmentTextureDeleted(int framebuffer) {
        // Under the texture identity the image belongs to the texture, and its deletion is handled by rawTextureDeleted.
        if (RenderTargetRegistry.RAW_TEXTURE_IDENTITY) return;
        long identity = RenderTargetRegistry.rawFramebufferIdentity(framebuffer);
        GllessFrameTarget target = offTargetTarget();
        if (target != null && target.chainPairExists(identity)) {
            this.rawDeletedAttachmentTargets.add(Long.valueOf(identity));
        }
    }

    public void facet$rawAttachmentChanged(int framebuffer) {
        this.offscreenFboRouter.facet$rawAttachmentChanged(framebuffer);
    }


    static boolean facet$attachRelatchApplies(boolean selectTarget, long previousIdentity, long newIdentity,
            long currentIdentity) {
        return Lane2OffscreenFboRouter.facet$attachRelatchApplies(selectTarget, previousIdentity, newIdentity, currentIdentity);
    }


    public void facet$registerRawFramebuffer(int framebuffer, boolean selectTarget) {
        this.offscreenFboRouter.facet$registerRawFramebuffer(framebuffer, selectTarget);
    }


    TargetFormatCensus.Resolution facet$resolvePairFormat(long identity, int color, int colorCount) {
        return this.offscreenFboRouter.facet$resolvePairFormat(identity, color, colorCount);
    }


    /**
     * {@return the class the off-target window path ensures the identity's chain pair in}. A raw pair's
     * class was resolved at the registration junction ({@link #facet$resolvePairFormat}) and is followed
     * here, never re-resolved (rule R5). A pair no junction resolves - a ShaderGroup group pair, whose
     * identity is the framebuffer object's identity hash and which passes no registration - has no GL
     * request to resolve, so this is the one place its class is decided: the pair's own class as it stands,
     * or the forced class (QUEUE 404, rule R8) when one is set, so the forced arm of a leg reaches group
     * chains too (QUEUE 395, section 5.1). The main identity and identity 0 are never forced (rule R1),
     * and an unusable forced class falls back to the default through the same device check the junction
     * uses.
     */
    TargetFormatClass facet$pairClassForWindow(long identity, GllessFrameTarget target) {
        return facet$windowPairClass(FORCED_TARGET_FORMAT_CLASS,
                identity == 0L || identity == this.targetRegistry.mainIdentity(),
                target.chainPairFormatClass(identity),
                FORCED_TARGET_FORMAT_CLASS == null ? null
                        : facet$deviceCheckedFormatClass(FORCED_TARGET_FORMAT_CLASS),
                facet$frameFormatClass());
    }


    /**
     * The pure half of {@link #facet$pairClassForWindow} (the device check stays with the caller, as in
     * the rest of QUEUE 404's decisions): no forcing follows the pair, a pinned identity never leaves the
     * default, anything else takes the device-checked forced class.
     */
    static TargetFormatClass facet$windowPairClass(TargetFormatClass forcedClass, boolean pinned,
            TargetFormatClass pairClass, TargetFormatClass deviceCheckedForcedClass) {
        return facet$windowPairClass(forcedClass, pinned, pairClass, deviceCheckedForcedClass,
                TargetFormatClass.RGBA8_UNORM);
    }


    /**
     * {@link #facet$windowPairClass(TargetFormatClass, boolean, TargetFormatClass, TargetFormatClass)}
     * against the frame's own class: "the default" a pinned identity never leaves is the frame's class
     * (rule R1 as revised by Stage 1's BGRA ignition).
     */
    static TargetFormatClass facet$windowPairClass(TargetFormatClass forcedClass, boolean pinned,
            TargetFormatClass pairClass, TargetFormatClass deviceCheckedForcedClass,
            TargetFormatClass frameClass) {
        if (forcedClass == null) {
            return pairClass;
        }
        if (pinned) {
            return frameClass;
        }
        return deviceCheckedForcedClass;
    }


    void facet$noteFormatCensus(long identity, TargetFormatCensus.Resolution resolution,
            TargetFormatClass pairClass) {
        this.offscreenFboRouter.facet$noteFormatCensus(identity, resolution, pairClass);
    }


    /**
     * {@return {@code wanted} when this device can use it as a pair colour image, else the default class}.
     * The frame's own class is returned unchecked, as the classic default always was: on an RGBA frame it
     * is that default, and on a BGRA frame the frame decision itself already asked the device (the context
     * only follows a BGRA surface when the class is usable), so re-asking here would only duplicate it.
     */
    TargetFormatClass facet$deviceCheckedFormatClass(TargetFormatClass wanted) {
        if (wanted == facet$frameFormatClass()) {
            return wanted;
        }
        return VulkanColorFormat.usable(this.context.physicalDevice(), wanted)
                ? wanted : TargetFormatClass.RGBA8_UNORM;
    }


    public void facet$rawFramebufferDeleted(int framebuffer, int colorTexture) {
        if (framebuffer == 0 || this.frame.gpuStalled || this.context.facet$isDeviceLost()) return;
        // Deleting a framebuffer leaves its texture alive in GL; under the texture identity the image stays with it.
        if (RenderTargetRegistry.RAW_TEXTURE_IDENTITY) return;
        long identity = RenderTargetRegistry.rawFramebufferIdentity(framebuffer);
        GllessFrameTarget target = offTargetTarget();
        if (target == null || !target.chainPairExists(identity)) return;
        if (this.rawDeletedAttachmentTargets.remove(Long.valueOf(identity))) {
            facet$forgetDeletedFramebuffer(identity);
            return;
        }
        if (colorTexture == 0) colorTexture = this.publishedTextures.colorTextureName(identity);
        // No recorded name is not proof that the old texture was deleted; keep the image until teardown.
        if (colorTexture == 0) return;
        java.util.Set<Long> orphans = this.rawOrphanedTargets.get(colorTexture);
        if (orphans == null) {
            orphans = new java.util.HashSet<Long>();
            this.rawOrphanedTargets.put(colorTexture, orphans);
        }
        orphans.add(Long.valueOf(identity));
    }

    public void facet$rawTextureDeleted(int texture) {
        if (RenderTargetRegistry.RAW_TEXTURE_IDENTITY && texture != 0 && !this.frame.gpuStalled
                && !this.context.facet$isDeviceLost()) {
            long identity = RenderTargetRegistry.rawColorTextureIdentity(texture);
            GllessFrameTarget target = offTargetTarget();
            if (target != null && target.chainPairExists(identity)) {
                facet$forgetDeletedFramebuffer(identity);
            }
        }
        java.util.Set<Long> orphans = this.rawOrphanedTargets.remove(texture);
        if (orphans != null) {
            for (Long identity : orphans) facet$forgetDeletedFramebuffer(identity.longValue());
        }
        // The generation discipline for the name itself (item 328, V-04): the stub's delete funnel reaches this
        // hook on every route, so the records keyed by this texture name are forgotten here, where a recycled
        // name cannot inherit its predecessor's state. The vanilla TextureUtil route has always run the
        // reallocation forget below; a mod deleting a texture directly skipped it, and everything it covers -
        // the mirror registry, the publication colour record, the atlas/lightmap names - survived with the
        // dead name's state. The depth side was worse: the publication depth record's forget had no production
        // caller at all, and the shared depth store item 314 added was never forgotten, so a same-extent
        // recycled depth name silently inherited the previous texture's shared depth image.
        this.publishedTextures.forgetDepthTexture(texture);
        this.mainFramebufferColorNames.remove(texture);
        if (texture != 0 && !this.frame.gpuStalled && this.context != null && !this.context.facet$isDeviceLost()) {
            if (this.presentSwapchain.publishedFrameDepthKeys.containsKey(texture)) {
                // The depth publication over the store entry forgotten below dies with it: the wrapper would
                // otherwise keep naming an image the store no longer holds, under a name a recycled depth
                // texture could inherit - the same inheritance the record forget above exists to prevent.
                this.owner.facet$registry().unpublishExternalImage(texture);
                this.publishedTextures.removePublished(texture);
                this.presentSwapchain.publishedFrameImages.remove(texture);
                this.presentSwapchain.publishedFrameDepthKeys.remove(texture);
            }
            long depthKey = RenderTargetRegistry.rawColorTextureIdentity(texture);
            GllessFrameTarget target = offTargetTarget();
            if (target != null) {
                target.forgetSharedDepth(depthKey);
            }
            if (this.frameTarget instanceof GllessFrameTarget mainTarget && mainTarget != target) {
                mainTarget.forgetSharedDepth(depthKey);
            }
        }
        onGlTextureReallocated(texture);
    }


    /**
     * The colour texture behind a bound framebuffer, and its size.
     * <p>
     * The identity alone says which target a batch belongs to; this says which image stands for its pixels. With no
     * OpenGL context there is nothing to ask for an attachment, so the association is made where the framebuffer is
     * bound. It is what lets a pass that reads another pass's framebuffer - the entity outline reads the silhouette
     * framebuffer - be routed to the right image, and what lets the game's composite find that image by the texture
     * name it binds.
     */
    public void bindFramebufferColorTexture(long framebufferIdentity, int colorTexture, int width, int height) {
        this.publishedTextures.bindColorTexture(framebufferIdentity, colorTexture, width, height);
        if (colorTexture == 0 || width <= 0 || height <= 0) {
            return;
        }
        if (framebufferIdentity == this.targetRegistry.mainIdentity() && width > 0 && height > 0) {
            // The game's main framebuffer's own size, which is what the frame target must be: the GL viewport is set per
            // framebuffer bind, so sizing the target from it can adopt an off-target's extent (the loading screen's own
            // framebuffer is the measured case) and rebuild the target - which destroys the pairs and unpublishes every
            // name published over them, leaving the composite to sample an empty mirror (the white loading screen).
            this.mainFramebufferWidth = width;
            this.mainFramebufferHeight = height;
        }
        // The last framebuffer the game bound is the one it is rendering into, which is what the overlay-vs-blit
        // question needs; the alternative - asking GL - is exactly what the GL-less stub cannot answer.
        this.currentFramebufferIdentity = framebufferIdentity;
        this.framebufferColorTextureReports++;
        if (this.framebufferColorTextureLog < 6) {
            this.framebufferColorTextureLog++;
            this.reports.record("framebuffer colour texture: identity=" + framebufferIdentity + " texture=" + colorTexture
                    + " " + width + "x" + height);
        }
    }


    /**
     * The full colour attachment tuple behind a bound raw framebuffer (index = slot), as the GL stub recorded it.
     * Slot 0 is reported through {@link #bindFramebufferColorTexture}; this carries slots 1+ so the record can say
     * how many targets a multi-target framebuffer draws into - the fact an MRT window sizes itself by. A tuple
     * with nothing beyond slot 0 clears the identity's tuple record.
     */
    public void bindFramebufferColorAttachments(long framebufferIdentity, int[] colorTextures) {
        this.publishedTextures.bindColorAttachments(framebufferIdentity, colorTextures);
    }


    /**
     * The depth texture behind a bound raw framebuffer, as the GL stub recorded it. The window head reads the
     * record back ({@code publishedTextures.depthTexture}) to point the identity's chain pair at the shared
     * depth image for that texture — GL keys depth storage by the texture, and a framebuffer family sharing
     * one depth texture (Iris's shadow targets) must share one image here too. A zero name clears the record.
     */
    public void bindFramebufferDepthTexture(long framebufferIdentity, int depthTexture) {
        this.publishedTextures.bindDepthTexture(framebufferIdentity, depthTexture);
    }


    /**
     * Notes a render-target identity the first time a group is offered under it, so the line can be printed with the
     * group's own texture and format once they are known.
     * <p>
     * The missing HUD needed exactly this and nothing else could answer it: the HUD's batches are accepted and drawn,
     * but which of the renderer's images they land in is decided by the identity the game had bound when they were
     * offered, and no existing line names that mapping for a frame after frame 0 (`FACET_WINDOW_DRAW` is bounded,
     * and `pairLabelForIdentity` reports a label the attach does not follow). Bounded to
     * {@link #TARGET_IMAGE_LOG_LIMIT} distinct identities. The texture and format are printed because they are what
     * says which stage an identity carries: the HUD's families are the GUI and font textures, the world's are the
     * terrain and entity ones.
     *
     * @return the identity to print at the next group creation, or {@link Long#MIN_VALUE} when there is nothing to print
     */
    boolean facet$noteTargetIdentity(long identity) {
        if (identity == Long.MIN_VALUE || this.targetImageLogs >= TARGET_IMAGE_LOG_LIMIT
                || this.tracedTargetIdentities.contains(Long.valueOf(identity))) {
            return false;
        }
        this.tracedTargetIdentities.add(Long.valueOf(identity));
        this.targetImageLogs++;
        return true;
    }


    /**
     * Reports one group created inside the HUD's own drawing function; see {@link #HUD_CAPTURE_FRAMES}.
     * <p>
     * The identity is the one the group was accepted under, and the route is asked of the same rule the pass will apply
     * ({@code routeLabelForBinding}), with main-ness answered by the identity map as well as by the live bind: a group
     * created inside the HUD's bracket has the game's main framebuffer bound, but the census counts an identity that is
     * the game framebuffer's own object as main even when the object comparison missed it.
     */
    void facet$reportHudGroup(float[] projection) {
        if (HUD_CAPTURE_FRAMES <= 0 || !FramePassTimings.guiSectionActive()) {
            return;
        }
        if (this.frame.frameId < HUD_CAPTURE_MIN_FRAME) {
            return;
        }
        if (this.hudCaptureLastFrame != this.frame.frameId) {
            if (this.hudCaptureFramesReported >= HUD_CAPTURE_FRAMES) {
                return;
            }
            this.hudCaptureLastFrame = this.frame.frameId;
            this.hudCaptureFramesReported++;
        }
        long identity = this.currentGroupTarget;
        boolean isMain = this.targetRegistry.currentIsMain()
                || identity == this.gameFramebufferIdentity
                || identity == this.targetRegistry.mainIdentity();
        String route = GllessFrameTarget.routeLabelForBinding(identity, isMain);
        GllessFrameTarget target = offTargetTarget();
        long routed = "frame-image".equals(route) ? (this.frameTarget == null ? 0L : this.frameTarget.colorImage())
                : "chain-pair".equals(route) ? (target == null ? 0L : target.chainPairColorImage(identity))
                : "default-pair".equals(route) ? (target == null ? 0L : target.offTargetColorImage()) : 0L;
        System.out.println("[Facet] FACET_HUD_GROUP frame=" + this.frame.frameId
                + " group=" + this.immediateStatistics.immediateGroupsClosed()
                + " identity=0x" + Long.toHexString(identity)
                + " isMain=" + isMain + " route=" + route
                + " image=0x" + Long.toHexString(routed)
                + " format=" + this.currentGroupFormatId
                + " texture=" + this.currentGroupTexture
                + " batches=" + this.currentGroupBatches
                + " vertices=" + (this.currentImmediateMesh == null ? -1 : this.currentImmediateMesh.vertexCount())
                + " projDiag=" + round3(projection[0]) + "," + round3(projection[5]) + ","
                + round3(projection[10]) + "," + round3(projection[14])
                + " viewport=" + java.util.Arrays.toString(this.currentGroupViewportValues)
                + " worldPass=" + this.worldPassActive);
    }


    /**
     * Counts one group closed inside the HUD's bracket into the item-312 P0 census; see {@link #HUD_P0_FRAMES}.
     * <p>
     * Called from the same site as {@link #facet$reportHudGroup}, where the closing group's format,
     * texture, batches, captured state and target are all still the current-group fields. Main-ness is
     * answered by the same rule the HUD report uses, and a group sampling a published framebuffer colour
     * texture is flagged through the publication map, which is the E4 fact the census can state today.
     */
    void facet$noteHudP0Group() {
        if (HUD_P0_FRAMES <= 0 || !FramePassTimings.guiSectionActive()) {
            return;
        }
        if (this.frame.frameId < HUD_P0_MIN_FRAME || this.hudP0FramesReported >= HUD_P0_FRAMES) {
            return;
        }
        if (this.hudP0FrameId != this.frame.frameId) {
            facet$flushHudP0Frame();
            this.hudP0FrameId = this.frame.frameId;
            this.hudP0Frame = new HudP0Census.Frame();
        }
        long identity = this.currentGroupTarget;
        boolean isMain = this.targetRegistry.currentIsMain()
                || identity == this.gameFramebufferIdentity
                || identity == this.targetRegistry.mainIdentity();
        boolean samplesTarget = this.currentGroupTexture != 0
                && this.publishedTextures.identityForColorTexture(this.currentGroupTexture) != Long.MIN_VALUE;
        int vertices = this.currentImmediateMesh == null ? 0 : this.currentImmediateMesh.vertexCount();
        long vertexBytes = this.currentImmediateMesh == null ? 0L
                : (long) vertices * this.currentImmediateMesh.layout().stride;
        this.hudP0Frame.note(this.currentGroupState, isMain, samplesTarget,
                this.currentGroupBatches, vertices, vertexBytes);
    }


    /** Prints the accumulated frame's census line and folds it into the running totals. */
    void facet$flushHudP0Frame() {
        HudP0Census.Frame frame = this.hudP0Frame;
        if (frame == null || frame.groups == 0) {
            return;
        }
        // Consumed: the world-teardown call must not print the same frame a rollover already reported.
        this.hudP0Frame = null;
        this.hudP0FramesReported++;
        this.hudP0TotalGroups += frame.groups;
        this.hudP0TotalCacheable += frame.cacheable();
        this.hudP0TotalCacheableStrict += frame.cacheableStrict();
        this.hudP0TotalRuns += frame.runs();
        this.hudP0TotalRunsStrict += frame.runsStrict();
        this.hudP0TotalVertices += frame.vertices;
        this.hudP0TotalVertexBytes += frame.vertexBytes;
        System.out.println("[Facet] FACET_HUD_P0 frame=" + this.hudP0FrameId
                + " groups=" + frame.groups + " batches=" + frame.batches
                + " vertices=" + frame.vertices + " vertexBytes=" + frame.vertexBytes
                + " depthExcluded=" + frame.depthExcluded + " maskPartial=" + frame.maskPartial
                + " offTarget=" + frame.offTarget + " samplesTarget=" + frame.samplesTarget
                + " blendOff=" + frame.blendOff + " blendOver=" + frame.blendOver
                + " blendOther=" + frame.blendOther
                + " runs=" + frame.runs() + " runsStrict=" + frame.runsStrict()
                + " cacheable=" + frame.cacheable() + " cacheableStrict=" + frame.cacheableStrict()
                + (frame.sequenceOverflow ? " sequenceOverflow=1" : ""));
        if (this.hudP0FramesReported >= HUD_P0_FRAMES) {
            facet$printHudP0Summary();
        }
    }


    /** Prints the census summary once, at the budget's end or at world teardown, whichever comes first. */
    void facet$printHudP0Summary() {
        if (this.hudP0SummaryPrinted || this.hudP0FramesReported == 0) {
            return;
        }
        this.hudP0SummaryPrinted = true;
        double slope = this.hudP0FlushFit.slopeNanosPerGroup();
        double intercept = this.hudP0FlushFit.interceptNanos();
        System.out.println("[Facet] FACET_HUD_P0_SUMMARY frames=" + this.hudP0FramesReported
                + " groups=" + this.hudP0TotalGroups
                + " cacheable=" + this.hudP0TotalCacheable
                + " cacheableStrict=" + this.hudP0TotalCacheableStrict
                + " runs=" + this.hudP0TotalRuns + " runsStrict=" + this.hudP0TotalRunsStrict
                + " vertices=" + this.hudP0TotalVertices + " vertexBytes=" + this.hudP0TotalVertexBytes
                + " flushWindows=" + this.hudP0FlushFit.windows()
                + " flushGroups=" + this.hudP0FlushFit.totalGroups()
                + " flushSlopeNsPerGroup=" + (Double.isNaN(slope) ? "nan" : Long.toString(Math.round(slope)))
                + " flushInterceptNs=" + (Double.isNaN(intercept) ? "nan" : Long.toString(Math.round(intercept))));
    }


    /** Prints the line {@link #facet$noteTargetIdentity} collected, with the group's texture and format. */
    void facet$printTargetImage(long identity, int texture, int formatId) {
        boolean isMain = this.targetRegistry.currentIsMain();
        long[] colourTexture = framebufferColorTexture(identity);
        GllessFrameTarget target = offTargetTarget();
        String route = GllessFrameTarget.routeLabelForBinding(identity, isMain);
        long frameImage = this.frameTarget == null ? 0L : this.frameTarget.colorImage();
        /**
         * The second pair, for draws the game addresses to one of <em>its own</em> framebuffers - the entity-outline
         * silhouette is the measured case. {@link #ensureChainPair(int, int)} creates it on first use at the size the
         * game's framebuffer asks for, and the post chain adopts it as its input, so the chain reads the silhouette
         * rather than the copy of the whole scene the default pair holds.
         */
        long chainPair = target == null ? 0L : target.chainPairColorImage(identity);
        long defaultPair = target == null ? 0L : target.offTargetColorImage();
        long routed = "frame-image".equals(route) ? frameImage
                : "chain-pair".equals(route) ? chainPair
                : "default-pair".equals(route) ? defaultPair : 0L;
        System.out.println("[Facet] FACET_TARGET_IMAGE identity=0x" + Long.toHexString(identity)
                + " isMain=" + isMain + " route=" + route
                + " firstTexture=" + texture + " firstFormat=" + formatId
                + " colourTexture=" + (colourTexture == null || colourTexture.length == 0 ? "none"
                        : Integer.toString((int) colourTexture[0]))
                + " routedImage=0x" + Long.toHexString(routed)
                + " frameImage=0x" + Long.toHexString(frameImage)
                + " chainPair=0x" + Long.toHexString(chainPair)
                + " defaultPair=0x" + Long.toHexString(defaultPair));
    }


    /**
     * Records one group's identity, texture and format for the {@code targetStages} census.
     * <p>
     * <b>Measured limit:</b> with this call at both group-creation sites the verification line still listed a single
     * identity (the loading screen's) on world legs, so the world's and the GUI stage's groups do not come through
     * either site - the world's terrain sections are drawn by the terrain renderer, not as immediate groups. The
     * working instrument for this question is {@code FACET_TARGET_IMAGE}, which reported four identities including
     * the world's and the GUI family's on leg r212-world-hud13. This census is kept for the immediate path only and is
     * not evidence of absence for anything else.
     */
    void facet$noteTargetStage(long identity, int texture, int formatId) {
        // Every texture and format seen under each identity, so the stage an identity carries is readable from one line
        // even when the HUD's own families arrive long after that identity's first group. This is what places the HUD's
        // textures relative to the world's on the identity the routing sends to the chain pair.
        if (this.targetStageTextures.size() >= 16) {
            return;
        }
        it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet seenTextures = this.targetStageTextures.get(identity);
        if (seenTextures == null) {
            seenTextures = new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();
            this.targetStageTextures.put(identity, seenTextures);
        }
        if (seenTextures.size() < 24) {
            seenTextures.add(texture);
        }
        it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet seenFormats = this.targetStageFormats.get(identity);
        if (seenFormats == null) {
            seenFormats = new it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet();
            this.targetStageFormats.put(identity, seenFormats);
        }
        if (seenFormats.size() < 24) {
            seenFormats.add(formatId);
        }
    }


    /** The refused-program counts, formatted like the LinkedHashMap text they used to be printed as. */
    String programRefusalsText() {
        if (this.shaderProgramRefusedPrograms.isEmpty()) {
            return "{}";
        }
        StringBuilder text = new StringBuilder("{");
        for (it.unimi.dsi.fastutil.ints.Int2IntMap.Entry entry : this.shaderProgramRefusedPrograms.int2IntEntrySet()) {
            if (text.length() > 1) {
                text.append(", ");
            }
            text.append(entry.getIntKey()).append('=').append(entry.getIntValue());
        }
        return text.append('}').toString();
    }


    /** An int set formatted like the boxed set it replaced: {@code [3, 4]}. */
    static String formatIntSet(it.unimi.dsi.fastutil.ints.IntSet values) {
        if (values == null || values.isEmpty()) {
            return "[]";
        }
        StringBuilder text = new StringBuilder("[");
        it.unimi.dsi.fastutil.ints.IntIterator iterator = values.iterator();
        while (iterator.hasNext()) {
            if (text.length() > 1) {
                text.append(", ");
            }
            text.append(iterator.nextInt());
        }
        return text.append(']').toString();
    }


    /** {@return each identity seen, its route, and the textures and formats its groups carried}. */
    String facet$targetStagesSummary() {
        StringBuilder text = new StringBuilder();
        for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet> entry
                : this.targetStageTextures.long2ObjectEntrySet()) {
            long identity = entry.getLongKey();
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append("0x").append(Long.toHexString(identity)).append(':')
                    .append(GllessFrameTarget.routeLabelForBinding(identity,
                            identity == this.targetRegistry.mainIdentity()))
                    .append(":tex=").append(formatIntSet(entry.getValue()))
                    .append(":fmt=").append(formatIntSet(this.targetStageFormats.get(identity)));
        }
        return text.toString();
    }


    /** Distinct identities {@code FACET_TARGET_IMAGE} has reported; see {@link #facet$noteTargetIdentity}. */
    static final int TARGET_IMAGE_LOG_LIMIT =
            Integer.getInteger("facet.vulkan.targetImageLines", 12).intValue();

    /**
     * Whether the per-group target-identity census runs at all: {@code targetStageTextures}/{@code targetStageFormats}
     * and {@link #tracedTargetIdentities} are read only by the {@code targetStages} verification line and the bounded
     * {@code FACET_TARGET_IMAGE} census, but the tracking they feed ran two boxed map lookups and two set writes for
     * every closed group (~3600 groups/frame ≈ 0.5-1.0 ms/frame of pure diagnostic cost). Off by default;
     * {@code -Dfacet.vulkan.targetCensus=true} or a diagnostics run turns it back on.
     */
    static final boolean TARGET_CENSUS_ENABLED =
            DebugProps.bool("facet.vulkan.targetCensus") || VulkanDiagnostics.enabled();

    final java.util.Set<Long> tracedTargetIdentities = new java.util.HashSet<Long>();

    int targetImageLogs;

    /** Textures and formats seen per render-target identity, for {@code targetStages} in the verification line. */
    final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet>
            targetStageTextures = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<it.unimi.dsi.fastutil.ints.IntLinkedOpenHashSet>
            targetStageFormats = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>();

    /** The colour texture recorded for a framebuffer identity as {texture, width, height}, or null. */
    long[] framebufferColorTexture(long identity) {
        return this.publishedTextures.colorTexture(identity);
    }


    boolean facet$adoptRawFramebufferColorTexture(int glTextureName) {
        return this.offscreenFboRouter.facet$adoptRawFramebufferColorTexture(glTextureName);
    }


    /** Bounded FACET_SHARED_DEPTH window lines. */
    int sharedDepthWindowLogs;

    /** {@return the framebuffer identity whose colour attachment carries this GL texture name}, or {@code MIN_VALUE}. */
    long facet$framebufferIdentityForColorTexture(int glTextureName) {
        if (glTextureName == 0) {
            return Long.MIN_VALUE;
        }
        long identity = this.publishedTextures.identityForColorTexture(glTextureName);
        if (identity == Long.MIN_VALUE) {
            return identity;
        }
        return facet$validateColorTextureIdentity(glTextureName, identity);
    }


    /**
     * The size check half of {@link #facet$framebufferIdentityForColorTexture}, for a caller that already resolved
     * the identity.
     * <p>
     * The window head knows the identity - it is the target the pass is about to draw into - and it has already read
     * that identity's recorded attachment to size the pass. Asking the reverse map for the identity it just used, and
     * then the forward map for the attachment it already holds, was two lookups per off-target window (13 a frame on
     * the shipped profile) for an answer the caller had. The check itself stays: it is what stops a deleted
     * framebuffer's colour name from being taken for the next texture that reuses the name.
     */
    long facet$validateColorTextureIdentity(int glTextureName, long identity) {
        // The association is by name, and a name outlives its texture: a mod's framebuffer colour texture deleted
        // through raw GL leaves the record, and the name's next owner - ATM3's 8192x4096 block atlas - was then taken
        // for that framebuffer's image, its mirror superseded by the framebuffer's and the terrain drawn black. A name
        // whose current level 0 is not the size the framebuffer reported is not that attachment any more.
        long[] attachment = this.publishedTextures.colorTexture(identity);
        int width = VulkanTextureRegistry.captureStore().textureLevelParameter(glTextureName, 0, 0x1000);
        int height = VulkanTextureRegistry.captureStore().textureLevelParameter(glTextureName, 0, 0x1001);
        if (attachment != null && width > 0 && height > 0 && (attachment[1] != width || attachment[2] != height)) {
            this.publishedTextures.forgetColorTexture(glTextureName);
            if (this.staleColorTextureLogs++ < 4) {
                System.out.println("[Facet] FACET_STALE_COLOR_TEXTURE name=" + glTextureName + " is " + width + "x"
                        + height + " but was recorded as framebuffer 0x" + Long.toHexString(identity) + "'s "
                        + attachment[1] + "x" + attachment[2] + " colour attachment; the record is dropped");
            }
            return Long.MIN_VALUE;
        }
        return identity;
    }

    int staleColorTextureLogs;


    /**
     * Links a framebuffer's GL object name to its identity, from the mixin that sees both at bind time.
     * <p>
     * The map is what a {@code glReadPixels} on a framebuffer needs: the game binds the framebuffer by name for the
     * read, and which image its draws went into is answered by the identity - the object's, not the name's, because a
     * name can be deleted and reused while the object it used to name still holds the pixels the reader wants.
     */
    public void facet$noteFramebufferName(long identity, int framebufferObject) {
        this.targetRegistry.noteFramebufferName(identity, framebufferObject);
        if (identity == this.gameFramebufferIdentity) {
            // The game framebuffer's own name, kept beside its identity: the depth records are keyed by raw
            // identity and by name, not by the object's identity, so the main-depth resolution in the terrain
            // depth route needs the name to ask them about this framebuffer (item 419, defect 1).
            this.gameFramebufferObjectName = framebufferObject;
        }
    }


    /** {@return the identity a GL framebuffer name was reported under}, or {@link Long#MIN_VALUE} when unknown. */
    long facet$identityForFramebufferName(int framebufferObject) {
        return this.targetRegistry.identityForFramebufferName(framebufferObject);
    }


    boolean facet$publishFramebufferColorTexture(int glTextureName) {
        return this.offscreenFboRouter.facet$publishFramebufferColorTexture(glTextureName);
    }


    boolean facet$publishFramebufferColorTexture(int glTextureName, long knownIdentity, long[] knownReported) {
        return this.offscreenFboRouter.facet$publishFramebufferColorTexture(glTextureName, knownIdentity, knownReported);
    }


    static String facet$depthPublishRefusalReason(long image, long view, int[] extent, int layout) {
        return Lane2OffscreenFboRouter.facet$depthPublishRefusalReason(image, view, extent, layout);
    }


    static String facet$slotPublishRefusalReason(boolean offTargetPresent, int slot) {
        return Lane2OffscreenFboRouter.facet$slotPublishRefusalReason(offTargetPresent, slot);
    }


    /**
     * Counts one publication the swapchain's argument guard declined
     * ({@link PresentSwapchain#facet$publishFrameTexture}) and names the first few in the
     * log. The recorder doors that offer a publication treat it as made - they count it,
     * log FACET_FBO_TEXTURE_PUBLISHED and answer true - so a guard refusal the swapchain
     * used to keep to itself left the name unpublished (or holding a stale entry) behind a
     * success signal, and later sampling of the name resolved to nothing. The extent arm is
     * a state a caller can legitimately be in (the reported extent unresolved and the
     * target not yet sized); the name and image arms can only fire past the doors' own
     * loud refusals, so all three are counted under one tally with the reason named.
     */
    void facet$notePublishFrameTextureRefusal(int glTextureName, long image, int width, int height,
            String reason) {
        this.publishFrameTextureRefusals++;
        if (this.publishFrameTextureRefusalLogs < 8) {
            this.publishFrameTextureRefusalLogs++;
            System.out.println("[Facet] FACET_PUBLISH_FRAME_TEXTURE_REFUSED name=" + glTextureName
                    + " reason=" + reason
                    + " image=0x" + Long.toHexString(image)
                    + " size=" + width + "x" + height
                    + " (the swapchain declined a publication its caller reports as made)");
        }
    }


    boolean facet$publishFramebufferDepthTexture(int glTextureName) {
        return this.offscreenFboRouter.facet$publishFramebufferDepthTexture(glTextureName);
    }


    boolean facet$publishStandaloneDepthTexture(int glTextureName) {
        return this.offscreenFboRouter.facet$publishStandaloneDepthTexture(glTextureName);
    }


    /**
     * {@return whether a name no supply route could fill may be materialized as a standalone texture}:
     * it has recorded storage and no usable mirror yet, it is no framebuffer's colour or depth
     * attachment (those have owners - the publish and adopt routes - whose supply must not be shadowed),
     * it carries no depth record (a depth publication refused for an unrecorded layout heals on the next
     * prepare, and materializing under it would draw an empty depth instead of refusing), and the game
     * never wrote a pixel into its level 0 (a captured upload is then the supply, and the registry's own
     * refusal of its zero surface stands). Static and pure so the rule is pinned without a device.
     */
    static boolean facet$standaloneTextureMaterializable(boolean hasUsableMirror, boolean colourAttachment,
            boolean depthRecorded, boolean gamePixels, int width, int height) {
        return !hasUsableMirror && !colourAttachment && !depthRecorded && !gamePixels
                && width > 0 && height > 0;
    }


    /**
     * Materializes the mirror of a standalone texture the game allocated storage for but nothing
     * supplies - the colour twin of {@link #facet$publishStandaloneDepthTexture}'s case, for a name
     * whose only writer is a framebuffer copy (item 537: Iris's centre-depth alt texture, a 1x1 colour
     * texture no framebuffer attaches, filled by a copy out of the sampler's own framebuffer). GL
     * samples such a texture from the moment its storage exists, so the mod-program sampler resolution
     * materializes it at its recorded extent rather than refusing the draw; the refusal deadlocked the
     * measured case, because the copy's source pair is acquired by the very draw the missing image
     * refused. The registry's deferral in {@code get} is untouched - this is the sampler path's own
     * answer, reached only after the upload, publish and adopt routes have all declined.
     *
     * @return whether the name resolves to a mirror with an image now
     */
    boolean facet$materializeStandaloneTexture(int glTextureName) {
        VulkanTextureRegistry registry = this.owner.facet$registry();
        VulkanGlTexture existing = registry.existing(glTextureName);
        boolean hasUsableMirror = existing != null && existing.view() != 0L;
        boolean colourAttachment = FramebufferAttachmentTable.current().framebufferForColorTexture(glTextureName) != 0
                || facet$framebufferIdentityForColorTexture(glTextureName) != Long.MIN_VALUE;
        boolean depthRecorded = this.publishedTextures.identityForDepthTexture(glTextureName) != Long.MIN_VALUE
                || FramebufferAttachmentTable.current().framebufferForDepthTexture(glTextureName) != 0;
        boolean gamePixels = VulkanTextureRegistry.captureStore()
                .textureLevelHasGamePixels(glTextureName, 0);
        int width = VulkanTextureRegistry.captureStore().textureLevelParameter(
                glTextureName, 0, 0x1000);
        int height = VulkanTextureRegistry.captureStore().textureLevelParameter(
                glTextureName, 0, 0x1001);
        if (!facet$standaloneTextureMaterializable(hasUsableMirror, colourAttachment, depthRecorded,
                gamePixels, width, height)) {
            return false;
        }
        return registry.materializeAllocated(glTextureName) != null;
    }

    boolean facet$publishDepthFromSharedStore(int glTextureName, long identity) {
        return this.offscreenFboRouter.facet$publishDepthFromSharedStore(glTextureName, identity);
    }


    /**
     * Counts one depth publication the swapchain's argument guard declined
     * ({@link PresentSwapchain#facet$publishFrameDepthTexture}) and names the first few in
     * the log. The door that offers a depth publication
     * ({@link #facet$publishDepthFromSharedStore}) refuses every bad-argument case loudly
     * before the swapchain is called - no image, no view, no extent record, no layout
     * record, a size the texture's level parameters contradict - and the depth key it
     * passes is a synthesized identity that is never zero, so an arrival at the swapchain's
     * guard can only mean the two sides disagree about a fact both read: an internal
     * inconsistency, counted here instead of returning in silence.
     */
    void facet$notePublishFrameDepthTextureRefusal(int glTextureName, long image, int width, int height,
            String reason) {
        this.publishFrameDepthTextureRefusals++;
        if (this.publishFrameDepthTextureRefusalLogs < 8) {
            this.publishFrameDepthTextureRefusalLogs++;
            System.out.println("[Facet] FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED name=" + glTextureName
                    + " reason=" + reason
                    + " image=0x" + Long.toHexString(image)
                    + " size=" + width + "x" + height
                    + " (the swapchain declined a depth publication its door had already cleared)");
        }
    }


    /**
     * Counts one publication whose wrapper the texture registry declined to build - its
     * {@code publishExternalImage} / {@code publishExternalDepthImage} answered null after
     * the swapchain's guards had passed - and names the first few in the log. The registry
     * keeps its own refusal census (its failure count and patch-rejection lines), but at
     * the publication seat the colour doors had already gone on to count the publication,
     * log FACET_FBO_TEXTURE_PUBLISHED and answer true, so the name stood unpublished - a
     * previous wrapper for another image already unpublished - behind a success signal.
     * The depth door's own after-check answers false for the same event but names nothing;
     * this tally is where both are counted and named.
     */
    void facet$notePublishRegistryRefusal(int glTextureName, long image, int width, int height,
            boolean depth) {
        this.publishRegistryRefusals++;
        if (this.publishRegistryRefusalLogs < 8) {
            this.publishRegistryRefusalLogs++;
            System.out.println("[Facet] FACET_PUBLISH_REGISTRY_REFUSED name=" + glTextureName
                    + " reason=registry-refused kind=" + (depth ? "depth" : "colour")
                    + " image=0x" + Long.toHexString(image)
                    + " size=" + width + "x" + height
                    + " (the registry built no wrapper for a publication its guards had passed)");
        }
    }


    boolean facet$publishFramebufferColorTextureAt(int glTextureName, long identity, int slot,
            int width, int height) {
        return this.offscreenFboRouter.facet$publishFramebufferColorTextureAt(glTextureName, identity, slot, width, height);
    }


    /** The colour texture name standing for a framebuffer identity, or 0 when none was reported. */
    int framebufferColorTextureName(long identity) {
        long[] entry = framebufferColorTexture(identity);
        return entry == null ? 0 : (int) entry[0];
    }


    /**
     * {@return the GL texture name an off-target window just rendered into, or 0 when none is known}.
     * <p>
     * This is the name {@code invalidateRenderedTexture} must hear after the copy-back. Under the shared
     * (real-GL) target the draw landed in the framebuffer's own colour attachment, and the named attachment
     * query is the authoritative way to name it - that side is asked exactly as before. Under the GL-less
     * window the same query is unanswerable by construction: the stub declares that no framebuffer objects
     * exist and writes GL_NONE for every attachment pname, so the call returned 0, the texture the pass just
     * rendered into was never invalidated and name 0 collected a stale mark instead. The name is already
     * recorded: the framebuffer mixin reports the colour attachment with every bind precisely because GL
     * cannot be asked here, and the census that keeps it is the one the composite's publish path reads.
     *
     * @param identity the render-target identity the window's draws were accepted under
     * @param recorded the publication census that {@code bindFramebufferColorTexture} fills
     */
    static int offTargetRenderedTextureName(long identity, PublishedFrameTextures recorded) {
        return recorded.colorTextureName(identity);
    }

    public void bindFramebuffer(long targetIdentity, boolean isMain) {
        this.offscreenFboRouter.bindFramebuffer(targetIdentity, isMain);
    }

    public void viewport(int x, int y, int width, int height) {
        FramebufferViewportState.current().set(x, y, width, height);
        // No flush here. Every queued group is drawn with the current target's own viewport and scissor, so a viewport
        // change cannot strand or invalidate one; it only makes *new* offers outside the full-target contract, and those
        // are refused before acceptance, where the ordering flush already happens. Flushing here as well cost a whole
        // bridge round trip per viewport change - four full-screen blits plus two depth conversions - for nothing.
        // Packed so the comparison in the group key is one test rather than four.
        this.currentViewportKey = ((long) x << 42) ^ ((long) y << 21) ^ ((long) width << 10) ^ (long) height;
        this.liveViewportWidth = width;
        this.liveViewportHeight = height;
    }


    public void facet$frameBoundary() {
        this.packCaptureBridge.facet$frameBoundary();
    }

    public void beginWorldPass() {
        this.worldSnapshotValid = false;
        this.worldPassActive = true;
        this.worldPassSeen = true;
    }

    public void endWorldPass() {
        this.packCaptureBridge.endWorldPass();
    }


    void reportOutOfDateState() {
        this.packCaptureBridge.reportOutOfDateState();
    }


    public void captureWorldSnapshot() {
        this.packCaptureBridge.captureWorldSnapshot();
    }


    /**
     * Whether a particle-family batch with this texture can have its descriptor built at all.
     * <p>
     * The probe pipeline is created once and kept: the descriptor's inputs are the texture and the lightmap, not the
     * pipeline's state key, so any particle pipeline answers the same question about them.
     */
    boolean canBuildDescriptor(int boundTexture) {
        if (this.textureRegistry == null) {
            // Created on demand rather than only in the flush. This method runs as part of the acceptance decision, which
            // happens before any flush on the first frames - and dereferencing a null registry there threw, was caught, and
            // refused the batch with "copy failed: NullPointerException". The composite's layout arrives exactly then, which
            // is how twelve batches per run came to be mapped, in range, in the mask, with the right stride, and still
            // declined.
            this.textureRegistry = this.owner.facet$registry();
        }
        VulkanGlTexture texture = this.textureRegistry.get(boundTexture);
        if (texture == null && boundTexture != 0) {
            // The acceptance path resolves the same rule as prepareImmediate, so a batch is not refused for a name
            // whose image is simply not published yet.
            if (facet$publishFramebufferColorTexture(boundTexture)) {
                texture = this.textureRegistry.get(boundTexture);
            }
        }
        // Retried through the one route that can answer for the light map (see ensureUsableLightmap): a mirror whose
        // supply failed is asked for again here rather than sampled empty.
        ensureUsableLightmap();
        if (texture == null || this.lightmapTexture == null) {
            this.immediateLastRefusal = "the descriptor needs the light map and texture " + boundTexture + " (lightmap="
                    + (this.lightmapTexture != null) + " texture=" + (texture != null) + ")";
            return false;
        }
        if (!texture.hasFullContent()) {
            // A mirror that only ever received a partial write has undefined content outside that patch. Handing the batch to GL
            // is the honest outcome until the atlas or texture is supplied whole (audit A04).
            this.immediateLastRefusal = "the mirror for texture " + boundTexture
                    + " has never received its full content";
            this.immediateStatistics.notePartialMirrorRefusals();
            return false;
        }
        try {
            if (this.descriptorProbe == null) {
                // The render pass has to be the one this batch will be recorded into, chosen exactly as
                // prepareImmediate chooses it: the last pass that ran when there is one, and the standalone
                // frame-compatible pass when there is not. lastUiPass is null until the first pass of the backend
                // instance runs and this.terrain.pipelineFor(null) returns null, so requiring a terrain pipeline here refused
                // every particle batch offered before that first pass - 35 of them in regr4-glless, all before the
                // first terrain pass, and all of them silently: this branch recorded no reason, so the tally read
                // "unrecorded (format=5 ...) stage=10" and could not be told from the conditions that do name
                // themselves. The draw path already substitutes the standalone pass for exactly this case
                // (prepareImmediate and the flush path both use the terrain pass only when there is one), so this is
                // the draw path's own rule rather than a relaxation of the gate.
                long renderPass = uiRenderPass();
                // Stage 5 S5-3: the probe's vehicle is the record-reading twin now - the gate's position,
                // its conditions and its failure surface are unchanged (the stage-5 pack's section 3-4);
                // only the descriptor machinery's host moved, and the twin is built against the record
                // store's layout like every particle pipeline, so the store is ensured first.
                if (!facet$ensureDrawRecords()) {
                    throw new IllegalStateException("the draw-record store could not be created");
                }
                this.descriptorProbe = VulkanImmediateParticleRecordsPipeline.create(this.context, renderPass,
                        VulkanColorBlendState.of(false, 0, 0,
                                org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE,
                                org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                                org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD, org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD,
                                VulkanColorBlendState.allChannels()),
                        this.currentGroupPreTransformed && !this.facet$axisAlignedModelView(), false, VulkanCullState.NONE,
                        org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS_OR_EQUAL,
                        this.drawRecords.descriptorSetLayout());
            }
            boolean ok = facet$descriptorSet(
                    this.descriptorProbe.descriptorSetFor(texture, this.lightmapTexture), "probe") != 0L;
            this.immediateStatistics.setParticleDescriptorFailureReason(this.descriptorProbe.lastFailure());
            return ok;
        } catch (Throwable error) {
            // A refusal has to name itself: the gate's caller only fills in its generic sentence when nothing was
            // recorded, so a silent false here reads as "unrecorded (format=5 ...) stage=10".
            this.immediateLastRefusal = "the particle descriptor probe could not be built: " + describe(error);
            return false;
        }
    }


    /**
     * How many immediate batches this backend has been offered, as a monotonic ordering witness.
     * <p>
     * Read by the font's glyph batching ({@code FacetFontGlyphCapture}), which may hold a run of glyph quads and
     * submit them in one call - but only while nothing else is submitted in between. Between two glyphs of one string
     * nothing else draws; between two strings another batch can, and a held quad appended afterwards would be drawn on
     * top of that content instead of under it. Comparing this counter against the font's own submission count is what
     * makes the batching order-safe by construction, rather than assuming a string boundary the font cannot see.
     */
    public int facet$immediateSequence() {
        return this.immediateStatistics.immediateBatchesOffered();
    }


    /**
     * Appends one font glyph quad to the backend-owned pending run (task-59), instead of submitting it on its own.
     * <p>
     * The run is flushed before anything that came after it can be submitted - at the entry of
     * {@link #submitImmediateBatch}, at every group/pass/frame boundary, and when one of the cheap state witnesses
     * changes - so a held quad is always appended before later content, never after it. The witnesses are the values
     * that can differ between two glyphs of a string without a matrix change: the bound texture, the current colour,
     * the alpha test and its reference, the format/stride/mode. A matrix change is not batched at all: the normal path
     * captures the matrices and the next glyph starts a new run, which keeps the run's state identical to what the
     * first quad of the run would have been submitted with.
     *
     * @return whether the quad was appended; false means the caller must submit it through the normal path
     */
    public boolean facet$fontAppend(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
            int vertexCount, int drawMode) {
        // The pending run, its boundary rule and the retention queue moved to FontBatch (R3b).
        return this.fontBatch.facet$fontAppend(vertexFormat, vertexStride, formatId, vertexAddress, vertexCount,
                drawMode);
    }


    /**
     * {@return the retired bake census}. The font-run matrix bake was removed (rejected: leg r53b-bakeon coalesced
     * only 8 of 94 runs), so the counts are permanently zero; the line's shape is kept because the capture's
     * shutdown census prints it beside the batch summary.
     */
    public String facet$fontBakeSummary() {
        return "fontBakedSegments=0 fontBakedVertices=0 fontBake=off";
    }


    boolean facet$submitFontRun(FontBatch.Run run) {
        return this.fontBridge.facet$submitFontRun(run);
    }

    void facet$fontMatrixBoundary() {
        this.fontBridge.facet$fontMatrixBoundary();
    }

    void facet$flushPendingFontBatch(String how) {
        this.fontBridge.facet$flushPendingFontBatch(how);
    }

    public String facet$fontBatchSummary() {
        return this.fontBridge.facet$fontBatchSummary();
    }

    public String facet$fontRetentionSummary() {
        return this.fontBridge.facet$fontRetentionSummary();
    }

    public String facet$fontStateSummary() {
        return this.fontBridge.facet$fontStateSummary();
    }

    String facet$fontRunCensusLine() {
        return this.fontBridge.facet$fontRunCensusLine();
    }

    String facet$fontWitnessCensusLine() {
        return this.fontBridge.facet$fontWitnessCensusLine();
    }

    String facet$fontGlyphCensusLine() {
        return this.fontBridge.facet$fontGlyphCensusLine();
    }

    void facet$printFontRunCensus() {
        this.fontBridge.facet$printFontRunCensus();
    }

    void facet$installFontCensusExitHook() {
        this.fontBridge.facet$installFontCensusExitHook();
    }


    /**
     * Prints the window's fixed cost in microseconds per window, split into the parts that own it.
     * <p>
     * Only when {@code -Dfacet.vulkan.windowSplit=true}. The per-frame p50 brackets cannot separate a 2 us part from
     * a 5 us one at 0.1 ms resolution over 22 windows, which is why the project's own evidence still says the content
     * of a window's ~10 us is unattributed. The parts are: {@code route} (identity and target resolution),
     * {@code pair} (the chain pair's ensure, the published hand-back, the clear and the framebuffer), {@code publish}
     * (the colour-texture publication, a sub-part of {@code pair}), {@code begin} (the begin-info), {@code commands}
     * (the command buffer's begin and the stack push), {@code acquire} and {@code release} (the two barrier records).
     */
    void facet$printWindowSplit() {
        String line = facet$windowSplitLine();
        if (line != null) {
            System.out.println(line);
        }
    }


    /**
     * Prints the window split from the frame boundary, every {@link #WINDOW_SPLIT_REPORT_FRAMES} frames.
     * <p>
     * The world teardown print and the shutdown hook both failed to deliver the world's line on leg {@code r55a-split}:
     * the only line in the log was the menu phase's ({@code windows=361}), so the per-window split of the phase that
     * actually costs 0.4 ms a frame was unreadable in the leg that asked for it. The frame boundary is a point the log
     * always holds, and the counters are cumulative, so a periodic print is a running average rather than a window -
     * which is what the per-window numbers are for.
     */
    void facet$reportWindowSplitIfDue() {
        if (!WINDOW_SPLIT) {
            return;
        }
        if (++this.windowSplitReportFrames % WINDOW_SPLIT_REPORT_FRAMES != 0L) {
            return;
        }
        facet$printWindowSplit();
    }


    /** How often the window split is printed from the frame boundary; see {@link #facet$reportWindowSplitIfDue()}. */
    static final long WINDOW_SPLIT_REPORT_FRAMES = 600L;

    long windowSplitReportFrames;


    /**
     * {@return the {@code FACET_WINDOW_SPLIT} line, or {@code null} when the instrument is off or no window ran}.
     * <p>
     * Split out of the printer because the world's line was missing from legs that ended by process exit rather than
     * by a world teardown: {@code facet$releaseWorldResources} is the only caller, and a leg whose fixture quits
     * without leaving the world never reaches it. Measured on legs r45a/r45b and again on r46a/r46b, where the menu
     * line printed and the world's did not - so the world's off-target routing, the largest per-window item, was
     * unreadable in exactly the legs that measure it. The shutdown hook below prints the same string through
     * {@code FileDescriptor.out}, which is the file the process was started with and stays writable through Forge's
     * Log4j teardown.
     */
    String facet$windowSplitLine() {
        if (!WINDOW_SPLIT || this.wsWindows <= 0L) {
            return null;
        }
        long windows = this.wsWindows;
        return "[Facet] FACET_WINDOW_SPLIT windows=" + windows
                + " route=" + (this.wsRouteNanos / windows / 1000L)
                + " offTarget=" + (this.wsOffTargetNanos / windows / 1000L)
                + " off[pair=" + (this.wsOffPairNanos / windows / 1000L)
                + " sync=" + (this.wsOffSyncNanos / windows / 1000L)
                + " trans=" + (this.wsOffTransitionNanos / windows / 1000L)
                + " clear=" + (this.wsOffClearNanos / windows / 1000L)
                + " fb=" + (this.wsOffFramebufferNanos / windows / 1000L) + "]"
                + " pair=" + (this.wsPairNanos / windows / 1000L)
                + " publish=" + (this.wsPublishNanos / windows / 1000L)
                + " begin=" + (this.wsBeginNanos / windows / 1000L)
                + " commands=" + (this.wsCommandsNanos / windows / 1000L)
                + " acquire=" + (this.wsAcquireNanos / windows / 1000L)
                + " release=" + (this.wsReleaseNanos / windows / 1000L)
                + " (us per window; offTarget is the off-target routing before the publish, publish is inside it;"
                + " off[...] splits offTarget into ensureChainPair, the stale-name scan, the published-name"
                + " transition walk, the pair clear and the framebuffer/extent resolution)";
    }


    /**
     * Prints the window split at process exit, through the descriptor the process was started with.
     * <p>
     * Registered once per backend. A leg that ends by process exit never reaches {@code facet$releaseWorldResources},
     * and that is the leg whose world line the instrument exists for. Forge routes {@code System.out} into Log4j and
     * Log4j's own shutdown hook stops the appenders, so the line goes to {@code FileDescriptor.out} directly - the
     * same mechanism and the same reason as the GL stub's no-op census.
     */
    void facet$installWindowSplitExitHook() {
        if (!WINDOW_SPLIT || this.windowSplitExitHookInstalled) {
            return;
        }
        this.windowSplitExitHookInstalled = true;
        try {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                String line = facet$windowSplitLine();
                if (line == null) {
                    return;
                }
                try {
                    java.io.PrintStream stream = new java.io.PrintStream(
                            new java.io.FileOutputStream(java.io.FileDescriptor.out), true,
                            java.nio.charset.StandardCharsets.UTF_8);
                    stream.println(line);
                    stream.flush();
                } catch (RuntimeException | LinkageError error) {
                    System.out.println(line);
                }
            }, "facet-window-split"));
        } catch (RuntimeException | LinkageError ignored) {
            // A JVM that refuses a hook (shutting down already) must not fail the frame path.
        }
    }

    boolean windowSplitExitHookInstalled;


    /**
     * The mirrored matrices, for the GL reads the stub has to answer: vanilla reads the terrain's projection and
     * model-view through {@code glGetFloatv} ({@code ActiveRenderInfo.updateRenderInfo}), and it builds the frustum
     * the chunk traversal culls with from the same two reads ({@code ClippingHelperImpl}). {@code Lane2ImmediateState.matrix}
     * returns a copy, so a caller cannot write into the mirror through this.
     */
    public float[] facet$mirroredModelView() {
        return this.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
    }


    /**
     * The mirrored matrix of a GL matrix mode without copying, for a reader that copies it out at once (glGetFloatv).
     * The array is the mirror stack's own - do not write into it.
     */
    public float[] facet$peekMirroredMatrix(int mode) {
        return this.immediateState.peekMatrix(mode);
    }


    /** The mirrored projection; see {@link #facet$mirroredModelView()}. */
    public float[] facet$mirroredProjection() {
        return this.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
    }


    /** The mirrored texture matrix of the active unit, which is what the mirror's texture mode addresses. */
    public float[] facet$mirroredTexture() {
        return this.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_TEXTURE);
    }


    /** Whether the mirrored colour's red and green are both zero - the per-draw probe, without an array per call. */
    public boolean facet$mirroredColorRedGreenZero() {
        return this.immediateState.colorRed() == 0.0F && this.immediateState.colorGreen() == 0.0F;
    }


    /**
     * The colour the immediate path's mirror currently holds, as {r,g,b,a}.
     * <p>
     * Formats 6, 7 and 9 carry no colour in their vertices, so the group that draws them takes this value at the
     * moment the group opens - which makes it the only thing that says what colour a position-only batch was drawn
     * in. Read by the GL-less stub's own draw census ({@code FACET_DRAWARRAY_LAYOUT}), where "the sky plane is
     * drawn in the wrong colour" and "the wrong geometry was submitted" look identical in the frame.
     */
    public float[] facet$mirroredColor() {
        return new float[] {this.immediateState.colorRed(), this.immediateState.colorGreen(),
                this.immediateState.colorBlue(), this.immediateState.colorAlpha()};
    }


    /**
     * Writes the world projection the way {@code Project.gluPerspective} would, from the values Minecraft used.
     * <p>
     * The mirrored stack sees {@code loadIdentity} for the projection and never sees the frustum, so this is the only thing
     * that puts a real projection in it. The acceptance is the existing worst-sample counter: {@code matrixMirrorDelta}'s
     * projection term should fall from 2.0006 to near zero.
     */
    public void applyDerivedProjection(float fovDegrees, float aspect, float near, float far) {
        if (fovDegrees <= 0.0F || aspect <= 0.0F || near <= 0.0F || far <= near) {
            this.derivedProjectionRefusals++;
            return;
        }
        float radians = (float) Math.toRadians(fovDegrees * 0.5F);
        float f = 1.0F / (float) Math.tan(radians);
        float[] frustum = this.matrixScratch;
        // The panorama's projection: this is the one that inherited the GUI ortho's [12], [13] and [15] and divided
        // the cube by w = -x + y - 0.101z + 1 (round 226). See matrixScratch's note for the contract and
        // scratchZeroWanted for the bisect when a consumer turns out to depend on the inherited values.
        if (scratchZeroWanted("glu")) {
            java.util.Arrays.fill(frustum, 0.0F);
        }
        frustum[0] = f / aspect;
        frustum[5] = f;
        frustum[10] = (far + near) / (near - far);
        frustum[11] = -1.0F;
        frustum[14] = (2.0F * far * near) / (near - far);
        this.immediateState.setMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION, frustum);
        this.derivedProjections++;
        // The world pass installs a perspective projection; the overlay and the GUI install orthographic ones.
        // That is enough to tell the passes apart for the mirror comparison, which is only meaningful within one.
        this.worldPassActive = true;
        this.worldPassSeen = true;
        // The comparison cannot happen here: at this instant gluPerspective has not applied its result to GL yet, so GL
        // still holds the identity and any delta would measure the wrong thing. The flag defers it to the next hookable
        // operation after that call, which is the matrixMode(GL_MODELVIEW) that immediately follows it.
        this.derivedProjectionPending = true;
    }

    public boolean submitImmediateBatch(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
                                        int vertexCount, int drawMode) {
        // M-6 wired (FL-1 F-8): every immediate-run commit - the stub's glEnd / display-list
        // replay / drawArrays submissions and this backend's own captured-run flush - funnels
        // through this entry, so the commit is counted here, once per submission.
        if (NullRenderer.ENABLED) {
            // Null-renderer measurement mode (Stage 0): the batch is accepted and dropped. The
            // vertex memory is the caller's scratch, so nothing is owed for it; see NullRenderer.
            NullRenderer.noteImmediateBatchDropped(vertexCount);
            return true;
        }
        boolean accepted = submitGeometryBatch(vertexFormat, vertexStride, formatId, vertexAddress,
                vertexCount, drawMode, null);
        if (!accepted) {
            // The aggregate refusal count (DP-01): taken here, at the entry every offer funnels
            // through, so it covers every refusal seat below without each seat having to count
            // itself. The reason text stays where it already lives (lastRefusal).
            this.offerRefusals++;
        }
        return accepted;
    }


    /**
     * Whether fixed-function lighting is on in the mirror right now: a Mod's client-array geometry carries normals in
     * a layout only the lit ITEM pipeline shades, so the GL stub picks that layout for a lit draw and keeps its own for
     * an unlit one (whose group colour - a Mod's raw glColor - the ITEM layout's unlit shader would not apply).
     */
    public boolean fixedFunctionLightingEnabled() {
        return this.immediateState.lightingEnabled();
    }


    /** {@inheritDoc} This backend's retained geometry is its {@link NativeGeometryBuffer}. */
    public boolean acceptsRetainedGeometry() {
        return true;
    }


    /**
     * {@inheritDoc} The cast lives here, with the type: the interface carries the geometry as {@code Object}
     * because the type is this module's own.
     */
    public boolean submitRetainedGeometry(Object geometry, int drawMode) {
        return geometry instanceof NativeGeometryBuffer retained && submitRetainedGeometry(retained, drawMode);
    }


    /** {@inheritDoc} The mirror read the frontend's replay used to reach through a concrete-type test. */
    public boolean texture2dEnabled() {
        return facet$texture2dEnabled();
    }


    /** Minecraft/Forge retained geometry enters with its layout and ownership already known, not through GL arrays. */
    public boolean submitRetainedGeometry(NativeGeometryBuffer geometry, int drawMode) {
        if (geometry.vertexCount() == 0) {
            return true;
        }
        if (NullRenderer.ENABLED) {
            // Null-renderer measurement mode (Stage 0): accepted and dropped. Retained geometry
            // is pooled and found by id, not consumed by the submit, so nothing is owed; see
            // NullRenderer.
            NullRenderer.noteRetainedBatchDropped(geometry.vertexCount());
            return true;
        }
        return submitGeometryBatch(null, geometry.stride(), geometry.formatId(), geometry.address(),
                geometry.vertexCount(), drawMode, geometry);
    }

    boolean submitGeometryBatch(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
                                        int vertexCount, int drawMode, NativeGeometryBuffer retained) {
        // The Lane 2 capture seat (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29):
        // while a capture zone is open, a main-target batch offered inside the world
        // pass is registered into the frame's capture session before the fixed path
        // below prepares it as usual - the pack windows consume the capture at the
        // pass' return, and the queued group the fixed path builds is held by the
        // funnel instead of drawn. The registration copies the bytes out now: the
        // source memory is the game's and may be rewritten the moment this returns.
        facet$captureLane2Input(formatId, vertexAddress, vertexCount, drawMode);
        if (facet$shadowSupplySweepActive()) {
            // The shadow supply sweep's own draw (R-176 ruling): the batch was
            // registered above as a shadow-only capture input, and the fixed path
            // must neither prepare nor draw it - the pack's shadow window is its
            // only consumer, and a fixed-path group for it would either draw the
            // caster into the main view or be counted as a suppressed main group
            // at the settle, neither of which the sweep's draws are. Accepted,
            // on the null renderer's rule: the batch is accounted for, in the
            // ledger, and deliberately not drawn here.
            return true;
        }
        // The entry flush of the font batching (task-59): anything submitted while a glyph run is held means the run
        // came before this batch, so it goes out now - before this one is appended. This is the whole ordering
        // argument; without it a held quad would land after content that vanilla drew before it.
        if (this.fontBatch.facet$hasPendingWork()) {
            facet$flushPendingFontBatch("intervening");
        }
        int refusedFormat = REFUSE_IMMEDIATE_FORMAT;
        if (refusedFormat >= 0 && formatId == refusedFormat) {
            // Isolation switch: which family a wrong part of the picture belongs to, asked by removing one family at
            // a time rather than by reading the scene.
            this.immediateLastRefusal = "isolation: format " + formatId + " refused by property";
            this.immediateStatistics.noteRefusedBeforeAppend();
            return false;
        }
        if (SKY_CENSUS && formatId == 7 && vertexCount >= 600 && vertexCount <= 1000) {
            // The sky dome and the horizon plane are both 676 vertices; nothing else in the frame is in this band.
            // Recorded at the offer, which is where the group takes its colour and its fog snapshot.
            this.skyCensusBatches++;
            if (this.skyCensusBatches == 1) {
                this.skyCensusFirst = "count=" + vertexCount
                        + " colour=(" + facet$round3(this.immediateState.colorRed()) + ","
                        + facet$round3(this.immediateState.colorGreen()) + ","
                        + facet$round3(this.immediateState.colorBlue()) + ","
                        + facet$round3(this.immediateState.colorAlpha()) + ")"
                        + " fogSelector=" + this.fog.selector()
                        + " fogStart=" + this.fog.start + " fogEnd=" + this.fog.end
                        + " fogColour=(" + facet$round3(this.fog.red) + ","
                        + facet$round3(this.fog.green) + "," + facet$round3(this.fog.blue) + ")"
                        + " mvT=(" + facet$round3(this.glModelView[12]) + ","
                        + facet$round3(this.glModelView[13]) + ","
                        + facet$round3(this.glModelView[14]) + ")"
                        + " v0=(" + facet$round3(org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress)) + ","
                        + facet$round3(org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress + 4L)) + ","
                        + facet$round3(org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress + 8L)) + ")";
            }
        }
        if (SKY_CENSUS && formatId == 1 && vertexCount == 18 && drawMode == 6) {
            // The sunset glow fan: one centre vertex and seventeen rim vertices, drawn as a triangle fan with a
            // per-vertex alpha. Counted beside the plane because the band's shape - a radial gradient about the zenith -
            // is the fan's shape as much as the plane's, and only one of the two can be the frame-to-frame difference.
            this.skyFanBatches++;
            if (this.skyFanBatches == 1) {
                this.skyFanFirst = "count=" + vertexCount
                        + " colour=(" + facet$round3(this.immediateState.colorRed()) + ","
                        + facet$round3(this.immediateState.colorGreen()) + ","
                        + facet$round3(this.immediateState.colorBlue()) + ","
                        + facet$round3(this.immediateState.colorAlpha()) + ")"
                        + " fogSelector=" + this.fog.selector()
                        + " mvT=(" + facet$round3(this.glModelView[12]) + ","
                        + facet$round3(this.glModelView[13]) + ","
                        + facet$round3(this.glModelView[14]) + ")"
                        + " v0=(" + facet$round3(org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress)) + ","
                        + facet$round3(org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress + 4L)) + ","
                        + facet$round3(org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress + 8L)) + ")";
            }
        }
        // Cleared at entry so a refusal always carries its own reason. It used to keep whatever the previous call left -
        // a successful batch sets "none" - so 886 format-2 refusals per run were tallied under a reason that described the
        // batch before them, and the path that refused them was never named.
        // A non-null marker rather than null: one caller dereferences the reason, and null turned a stale reason into a
    // NullPointerException in the frame. "unrecorded" says the same thing without breaking that caller.
    // The marker carries what the batch is, so an unnamed refusal still says which kind of batch it was: with 967 of them
    // per run the tally could not tell one group from another. Naming the refusing condition itself is the next step; this
    // at least splits the group so that step has one target instead of one number.
    this.immediateOfferFormat = formatId;
    this.immediateOfferStride = vertexStride;
    this.immediateOfferMode = drawMode;
    this.immediateOfferVertices = vertexCount;
    this.immediateLastRefusal = "unrecorded";
    this.lastRefusalCustomProgram = false;
        if (REFERENCE_RENDER) {
            // Same reason as the pass entry: this method is called by the uploader hook directly, so reference mode has to
            // refuse it here as well.
            this.immediateLastRefusal = "reference render";
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
            return false;
        }
        // Content outside the world pass - the GUI, the font, the HUD, the hand - used to be refused here, which left it
        // to OpenGL. It does not need the world snapshot: the matrices a group is built from come from the live
        // GlStateManager mirror (glProjection/glModelView), which holds the orthographic projection outside the world pass
        // exactly as it holds the world projection inside it. So it is taken, and the counter says how much of the frame
        // arrives this way.
        if (!this.worldPassActive || !this.worldSnapshotValid) {
            this.targetStatistics.noteOutsideWorldPassAccepted();
        } else if (this.immediateSubmitBaselineNanos < 0) {
            this.immediateSubmitBaselineNanos = this.immediateSubmitNanos;
            this.immediateSubmitBaselineOffered = this.immediateStatistics.immediateBatchesOffered();
        }
        if (this.frame.gpuStalled) {
            this.immediateLastRefusal = "the GPU stalled; no further drawing until the renderer is rebuilt";
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
            return false;
        }
        if (!this.targetRegistry.currentIsMain()) {
            this.targetStatistics.noteOffTargetOffered();
            long offerIdentity = this.targetRegistry.currentIdentity();
            this.offTargetBatchesByTarget.put(offerIdentity,
                    this.offTargetBatchesByTarget.get(offerIdentity) + 1);
        }
        this.immediateStatistics.noteImmediateBatchesOffered();
        if (formatId >= 0 && formatId < this.immediateOfferedByFormat.length) {
            this.immediateOfferedByFormat[formatId]++;
        }
        this.immediateOfferCount++;
        this.immediateOffersThisFrame++;
        // The batch's own clock pair is read only by a run that asked for one of the two instruments that consume it:
        // the batch-timing summary and the frame budget's `batch` column. It used to be unconditional, which put two
        // nanoTime reads on every offered batch of every run - ~34 ns of a ~3.6 us batch, and the same defect the
        // font capture's per-glyph brackets had (26 reads a glyph). With neither instrument on, the counters read 0,
        // which the reports already treat as a missing measurement.
        boolean timeBatch = BATCH_TIMINGS || org.soutalab.facet.vulkan.FrameBudgetTimings.enabled();
        // The HUD's own share of the accept path: the `gui` bracket is the whole overlay, and this says how much of it
        // is this renderer's per-batch work rather than the game's. One static-field read when the HUD is not drawing.
        boolean guiBatch = org.soutalab.facet.vulkan.FramePassTimings.guiSectionActive();
        if (guiBatch) org.soutalab.facet.vulkan.FramePassTimings.begin("guiBatch");
        // The screen's share of the same accept path, and the HUD census' offer count over both UI
        // brackets: an open screen's batches were in no HUD population before the screen bracket.
        boolean screenBatch = org.soutalab.facet.vulkan.FramePassTimings.screenSectionActive();
        if (screenBatch) org.soutalab.facet.vulkan.FramePassTimings.begin("screenBatch");
        if (HudCensus.enabled() && (guiBatch || screenBatch)) {
            HudCensus.noteOffer(this.frame.frameId);
        }
        long submitStart = timeBatch ? System.nanoTime() : 0L;
        this.submitFlushesAtEntry = this.immediateStatistics.immediateGroupsFlushed();
        this.submitSuppliesAtEntry = this.lazyMirrorSupplies;
        try {
            boolean taken = submitImmediateBatchTimed(vertexFormat, vertexStride, formatId, vertexAddress,
                    vertexCount, drawMode, retained);
            if (!taken && !this.targetRegistry.currentIsMain()) {
                // Refused in this very call: attribute the reason now, because the offers arrive in one burst at the end of a
                // run and there is no later call to sample from.
                this.offTargetRefusalsByReason.merge(facet$refusalText(),
                        Integer.valueOf(1), Integer::sum);
            }
            return taken;
        } finally {
            if (guiBatch) org.soutalab.facet.vulkan.FramePassTimings.end("guiBatch");
            if (screenBatch) org.soutalab.facet.vulkan.FramePassTimings.end("screenBatch");
            if (timeBatch) {
                long submitNanos = System.nanoTime() - submitStart;
                this.immediateSubmitNanos += submitNanos;
                FrameBudgetTimings.addBatch(submitNanos);
                if (submitNanos > 200_000) {
                    this.immediateSubmitTailCalls++;
                    this.immediateStatistics.addImmediateSubmitTailNanos(submitNanos);
                    boolean carriedFlush = this.immediateStatistics.immediateGroupsFlushed() != this.submitFlushesAtEntry;
                    boolean carriedSupply = this.lazyMirrorSupplies != this.submitSuppliesAtEntry;
                    if (carriedFlush && carriedSupply) this.tailCarriedBoth++;
                    else if (carriedFlush) this.tailCarriedFlush++;
                    else if (carriedSupply) this.tailCarriedSupply++;
                    else this.tailCarriedNeither++;
                } else if (submitNanos > 50_000) {
                    this.immediateSubmit50to200++;
                } else if (submitNanos > 5_000) {
                    this.immediateSubmit5to50++;
                } else {
                    this.immediateSubmitUnder5++;
                }
            }
        }
    }


    /**
     * Appends one accepted batch to the open group's mesh, dispatching on the topology: a quad batch takes the
     * mesh's quad form (which addresses the shared pattern instead of writing indices, when the mesh's scheme
     * allows), every other mode takes the streamed form whose indices {@link TopologyIndexEmitter} writes into
     * the mesh. {@code modelView} is null for a plain copy, or the batch's matrix for a pre-transformed group.
     */
    boolean facet$appendImmediate(VulkanDynamicMesh mesh, long vertexAddress, int vertexStride,
            int vertexCount, int drawMode, float[] modelView, int alphaOffset) {
        if (drawMode == org.lwjgl.opengl.GL11.GL_QUADS) {
            return modelView == null
                    ? mesh.copyVerticesQuads(vertexAddress, vertexStride, vertexCount)
                    : mesh.copyVerticesTransformedQuads(vertexAddress, vertexStride, vertexCount, modelView);
        }
        return modelView == null
                ? mesh.copyVerticesExpanded(vertexAddress, vertexStride, vertexCount, drawMode, alphaOffset)
                : mesh.copyVerticesTransformedExpanded(vertexAddress, vertexStride, vertexCount, drawMode,
                        modelView, alphaOffset);
    }


    /** The body of {@link #submitImmediateBatch}, with the per-call cost measured by the caller. */
    boolean submitImmediateBatchTimed(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
                                              int vertexCount, int drawMode, NativeGeometryBuffer retained) {
        long batchStartedNanos = BATCH_TIMINGS ? System.nanoTime() : 0L;
        try {
            return this.submitImmediateBatchBody(vertexFormat, vertexStride, formatId, vertexAddress, vertexCount,
                    drawMode, retained);
        } finally {
            if (BATCH_TIMINGS) {
                long took = System.nanoTime() - batchStartedNanos;
                this.immediateStatistics.addSubmitBatchNanos(took);
                facet$noteBatchDuration(took);
                long checks = this.batchCheckNanos;
                if (checks > 0L && checks <= took) {
                    this.immediateStatistics.addBatchChecksNanos(checks);
                }
                this.batchCheckNanos = 0L;
                // The nine marks say which stage the rest of the batch's time is in; stages are monotonic within a batch.
                long[][] deltas = this.offerStageDeltas;
                for (int stage = 1; stage < this.offerStageMarks.length; stage++) {
                    long from = this.offerStageMarks[stage - 1];
                    long to = this.offerStageMarks[stage];
                    if (from > 0L && to >= from) {
                        deltas[stage][0] += to - from;
                        deltas[stage][1]++;
                    }
                    this.offerStageMarks[stage - 1] = 0L;
                }
                this.offerStageMarks[this.offerStageMarks.length - 1] = 0L;
            }
        }
    }

    boolean submitImmediateBatchBody(Object vertexFormat, int vertexStride, int formatId, long vertexAddress,
                                             int vertexCount, int drawMode, NativeGeometryBuffer retained) {
        if (COALESCE_RAW_WRITES && !this.pendingRawWrites.isEmpty() && !this.immediateWindowBusy) {
            // A batch is about to be accepted, and a pending copy has to be recorded before any draw that samples its
            // texture. That is a property of the texture, not of the acceptance: the first form of this branch flushed
            // and applied on *every* offer while anything was pending, which is one window for each offer in a mod's
            // copy-then-draw burst. Measured on the window census (leg r36win, the shipped profile): 9.2 of the 35.8
            // windows a frame came from this site, at ~17 us of recording each, and the copies they ordered were for
            // textures the offering batch did not sample. The gate below asks the question the rule actually needs -
            // does this batch sample a texture whose copy is still pending - and the copies left pending are recorded
            // at the next flush, after the groups queued before them, which is the order the rule asks for.
            if (!RAW_WRITE_SAMPLE_GATE) {
                this.rawWriteGateFlushes++;
                facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_RAW_WRITE_GATE);
                facet$applyPendingRawWrites();
            } else if (facet$pendingRawWriteSamples(formatId)) {
                this.rawWriteGateFlushes++;
                facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_RAW_WRITE_GATE);
                facet$applyPendingRawWrites();
            } else {
                this.rawWriteGateSkips++;
            }
        }
        long afterBatchStartNanos = BATCH_TIMINGS ? System.nanoTime() : 0L;
        if (this.frame.gpuStalled) {
            // A stalled GPU closes every entry that touches the frame target or the bridge: the injected timeout showed a
            // barrier recorded into a buffer that was never begun, and a framebuffer destroyed while a stale command buffer
            // still referenced it, both from paths that assumed the frame had been recorded.
            this.immediateLastRefusal = "the GPU stalled; no further drawing until the renderer is rebuilt";
            return false;
        }
        if (!IMMEDIATE_DRAWING_ENABLED) {
            // Comparison switch, default on: turning it off makes every immediate batch fall back to GL, which is
            // exactly the reference image the Vulkan path has to reproduce.
            this.immediateLastRefusal = "immediate drawing disabled by facet.vulkan.immediate=false";
            // Order (S10): what is already accepted is drawn before this batch goes to GL.
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
            return false;
        }
        if (formatId == VulkanImmediateFormats.POSITION_COLOR && NativeTexGen.current().eyeLinearST()) {
            // Texture-coordinate generation turns an untextured layout into a textured draw (the end portal's layers).
            formatId = VulkanImmediateFormats.POSITION_COLOR_TEXGEN;
        }
        if (FRAME_SIGNATURE) {
            // Repeatability: if a frame's batch traffic is byte-for-byte the previous frame's, its recording could be
            // reused instead of rebuilt. This hashes what decides a batch - format, state, texture, vertex count and the
            // first and last vertex's bytes - per frame, and compares the result with the previous frame's.
            //
            // Opt-in, because it is the only per-offer work in this method whose answer nothing on the shipped path
            // reads: the hash feeds one diagnostic counter (identicalFrameSignatures) and costs two memGetInt calls
            // plus six multiplies on every one of the ~220 offers a frame. The question it was written to answer -
            // "could a frame's recording be reused" - was answered by the census, and the reuse itself was never built.
            long hash = this.frame.frameBatchSignature;
            hash = (hash ^ formatId) * 1099511628211L;
            hash = (hash ^ (this.immediateState.boundTextureName())) * 1099511628211L;
            hash = (hash ^ vertexCount) * 1099511628211L;
            hash = (hash ^ vertexStride) * 1099511628211L;
            if (vertexAddress != 0L && vertexCount > 0) {
                hash = (hash ^ org.lwjgl.system.MemoryUtil.memGetInt(vertexAddress)) * 1099511628211L;
                hash = (hash ^ org.lwjgl.system.MemoryUtil.memGetInt(vertexAddress + (long) vertexStride
                        * (vertexCount - 1))) * 1099511628211L;
            }
            this.frame.frameBatchSignature = hash;
        }
        if ((formatId == 1 || formatId == 2) && this.frame.frameId > 300 && this.batchSiteSamples[formatId] < 3) {
            // Which caller produces the HUD/text batches, once per format: the counters say how many there are and the
            // formats say they are POSITION_COLOR and POSITION_TEX_COLOR, but not who draws them - and that decides whether
            // the cost belongs to the font path, the GUI or the world.
            this.batchSiteSamples[formatId]++;
            StackTraceElement[] site = new Throwable().getStackTrace();
            StringBuilder line = new StringBuilder("[Facet] FACET_BATCH_SITE format=" + formatId + " frames=");
            for (int i = 1; i < Math.min(site.length, 9); i++) {
                line.append(site[i].getClassName()).append('.').append(site[i].getMethodName()).append(' ');
            }
            System.out.println(line);
        }
        facet$offerStage(1);
        // The width this batch's group will draw at, for a line batch: the ask as the device honours it
        // (facet$effectiveLineWidth), computed here where the ask is read, compared by both merge
        // predicates below and stamped onto the group at its open. 1.0 for every other mode.
        float drawnLineWidth = 1.0F;
        String reason = VulkanImmediateDrawer.unsupportedReason(drawMode);
        if (reason != null && VulkanImmediateDrawer.isLineMode(drawMode)) {
            // Lines are drawn, not refused. The refusal that used to be here was right about one thing - the
            // pipelines are built with .lineWidth(1.0f), so a 2 px request would be drawn one pixel wide - and wrong
            // about the consequence: under the GL-less window the refusal is not "drawn by OpenGL", it is drawn by
            // nobody, which is why the block selection outline (glLineWidth(2.0), POSITION_COLOR) and the fishing
            // rod's line are missing from the frame. The batch is now accepted and drawn at the width the
            // device honours (R-155: the line pipeline declares the width dynamic and the draw seats set
            // the group's captured width), and a difference from the ask is *reported* instead of being
            // silent: lineBatchesNarrowed counts the batches whose drawn width is not the width they
            // asked for, and the first few name the requested and drawn widths.
            //
            // The format restriction (it used to require formatId == 1) is gone with it: the fishing rod's line is a
            // line batch of another format, and the line pipeline's own layout is what decides whether a batch fits.
            float askedWidth = this.facet$requestedLineWidth();
            drawnLineWidth = facet$effectiveLineWidth(askedWidth, this.context.wideLinesEnabled(),
                    this.facet$minLineWidth(), this.facet$maxLineWidth());
            if (Math.abs(askedWidth - drawnLineWidth) > 0.01F) {
                this.immediateStatistics.noteLineBatchesNarrowed();
                if (this.immediateStatistics.lineBatchesNarrowed() <= 4) {
                    System.out.println("[Facet] FACET_LINE_NARROWED requested=" + askedWidth
                            + " drawn=" + drawnLineWidth + " (device range [" + this.facet$minLineWidth()
                            + ", " + this.facet$maxLineWidth() + "], wideLines "
                            + (this.context.wideLinesEnabled() ? "enabled" : "not enabled")
                            + ") mode=" + drawMode + " format=" + formatId
                            + " - drawn rather than refused, because a refusal draws nothing under GL-less");
                }
            }
            reason = null;
        }
        // The point size this offer was made under, read once here: the group it opens (or joins) carries
        // it into its draw record, and the merge decisions below compare against the open group's own.
        // 1.0 for a non-point offer, which no reader consults.
        float offerPointSize = 1.0F;
        if (VulkanImmediateDrawer.isPointMode(drawMode)) {
            // Points are drawn, not refused: the colour family's point-list pipeline rasterizes them at
            // the size the group's draw record supplies (the record pad's x, clamped to the device's
            // effective range where the record is written). A batch is narrowed only when that clamp
            // actually moves its size - an ask inside the range is drawn at the size asked - and the
            // difference is *reported* instead of being silent, on the line width's terms above: under
            // the GL-less window a refusal is drawn by nobody.
            float askedSize = this.facet$requestedPointSize();
            offerPointSize = askedSize;
            float drawnSize = VulkanDirectGlSink.clampPointSize(askedSize,
                    this.facet$pointSizeRangeMin(), this.facet$pointSizeRangeMax());
            if (Math.abs(askedSize - drawnSize) > 0.01F) {
                this.immediateStatistics.notePointBatchesNarrowed();
                if (this.immediateStatistics.pointBatchesNarrowed() <= 4) {
                    System.out.println("[Facet] FACET_POINT_NARROWED requested=" + askedSize
                            + " drawn=" + drawnSize + " mode=" + drawMode + " format=" + formatId
                            + " - drawn rather than refused, because a refusal draws nothing under GL-less");
                }
            }
        }
        if (reason != null) {
            facet$noteFlushSite(2);
            this.immediateLastRefusal = reason;
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        if (formatId == 5 && this.lightCoordLogged < 4 && vertexAddress != 0 && vertexCount > 0) {
            // The raw light coordinates of a particle batch, a few times. The shader's conversion is right and the layout is
            // right, so what is left is whether the input matches what GL would use - the lightmap is at offset 24 in this
            // layout. Values near 0 would mean the batch is unlit rather than lit differently.
            this.lightCoordLogged++;
            try {
                long at = vertexAddress + 24;
                int first = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(at));
                int second = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(at + vertexStride));
                int last = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(
                        vertexAddress + 24 + (long) (vertexCount - 1) * vertexStride));
                float vx = org.lwjgl.system.MemoryUtil.memGetFloat(at - 24);
                float vy = org.lwjgl.system.MemoryUtil.memGetFloat(at - 24 + 4);
                float vz = org.lwjgl.system.MemoryUtil.memGetFloat(at - 24 + 8);
                System.out.println("[Facet] FACET_FMT5_POS first=(" + round3(vx) + "," + round3(vy) + "," + round3(vz)
                        + ") camera=(" + round3(this.glModelView[12]) + "," + round3(this.glModelView[13]) + ","
                        + round3(this.glModelView[14]) + ")");
                System.out.println("[Facet] FACET_LIGHTCOORD fmt=5 stride=" + vertexStride + " count=" + vertexCount
                        + " first=0x" + Integer.toHexString(first) + "(" + first + ")"
                        + " second=0x" + Integer.toHexString(second) + "(" + second + ")"
                        + " last=0x" + Integer.toHexString(last) + "(" + last + ")"
                        + " u_first=" + round3((first & 0xFF) / 16.0f) + " v_first=" + round3(((first >> 8) & 0xFF) / 16.0f)
                        + " uraw_first=" + round3(first / 256.0f));
                // Every vertex field of the first two vertices, once: whether the zero lights travel with a colour that
                // is also zero (padding never written) or a real particle that happened to be unlit.
                if (this.lightCoordLogged == 1) {
                    float tu0 = org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress + 12);
                    float tv0 = org.lwjgl.system.MemoryUtil.memGetFloat(vertexAddress + 16);
                    int c0 = org.lwjgl.system.MemoryUtil.memGetInt(vertexAddress + 20);
                    int lu0 = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(vertexAddress + 24));
                    int lv0 = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(vertexAddress + 26));
                    long v1 = vertexAddress + vertexStride;
                    float tu1 = org.lwjgl.system.MemoryUtil.memGetFloat(v1 + 12);
                    float tv1 = org.lwjgl.system.MemoryUtil.memGetFloat(v1 + 16);
                    int c1 = org.lwjgl.system.MemoryUtil.memGetInt(v1 + 20);
                    int lu1 = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(v1 + 24));
                    int lv1 = Short.toUnsignedInt(org.lwjgl.system.MemoryUtil.memGetShort(v1 + 26));
                    System.out.println("[Facet] FACET_FMT5_VERTEX"
                            + " v0 uv=(" + round3(tu0) + "," + round3(tv0) + ") color=0x"
                            + Integer.toHexString(c0) + " lmap=(" + lu0 + "," + lv0 + ")"
                            + " v1 uv=(" + round3(tu1) + "," + round3(tv1) + ") color=0x"
                            + Integer.toHexString(c1) + " lmap=(" + lu1 + "," + lv1 + ")");
                    StackTraceElement[] stack = new Throwable().getStackTrace();
                    StringBuilder frames = new StringBuilder();
                    for (int i = 1; i < Math.min(stack.length, 14); i++) {
                        frames.append(" <- ").append(stack[i].getClassName()).append('.')
                                .append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
                    }
                    System.out.println("[Facet] FACET_FMT5_SITE" + frames);
                }
            } catch (RuntimeException | LinkageError error) {
                this.lightCoordLogged = 4;
            }
        }
        int expectedStride = facet$expectedStride(formatId);
        // The property name says "present from composite", and that is what it is for - but with the check below it
        // currently presents nothing: measured compositePresentRefusals 1/frame and no present at all, because the
        // batch Minecraft composites with is drawn to the game framebuffer rather than to the screen. What the switch
        // controls in practice is which format-2 batches the present path may take; everything else falls through to
        // the immediate path. Recorded so the name is not read as evidence that a present happens.
        if (BATCH_TIMINGS) {
            this.batchCheckNanos = System.nanoTime() - afterBatchStartNanos;
        }
        facet$offerStage(2);
        if (formatId == 2 && SKIP_GL_COMPOSITE && this.owner.framePresentedFromVulkan > 0
                && this.targetRegistry.currentIsMain()) {
            // The frame is already on the swapchain (a present really happened for it), so the game's own composite would
            // copy the same picture into the default framebuffer a second time. Taken and drawn as nothing: this is the
            // "another path already did this" evidence the cancellation rule asks for, and it is checked per frame.
            //
            // The second half of the condition is the design fix the glow needed. Under the stub the game's composite is
            // issued with no Framebuffer bound, so the target is identity 0 rather than the main identity - and the
            // finished frame is then copied onto ITSELF from the frame image's own colour texture. That copy used to be
            // taken and drawn into the renderer's off-target pair, which is also the image the entity-outline chain
            // adopts as its input: the chain was handed a copy of the whole frame instead of the silhouette, and the
            // composite added a dimmed mirrored copy of the scene over it (measured offTargetByTarget=[0:104 ...]).
            // Skipping it here is what the swap point already does; the world pass, which also arrives with identity 0,
            // is untouched because it does not sample the frame's own colour texture.
            this.glCompositesSkipped++;
            return true;
        }
        facet$offerStage(3);
        if (formatId == 2 && PRESENT_FROM_COMPOSITE && (this.targetRegistry.currentIsMain()
                || facet$samplesBoundFramebufferColor(this.immediateState.boundTextureName()))) {
            // The audit's S17: this layout is not only the screen composite. `Framebuffer.func_178038_a` uses it to blend
            // an overlay *into* a framebuffer as well, and GUI, outlines, offscreen passes and postprocessing share it -
            // so presenting on the format alone cancels GL draws that were not composites. The two conditions that
            // distinguish the screen-only case are checked here, before anything is taken: the main framebuffer must be
            // the bound target, and the viewport must be the whole of it.
            // The audit asked for the framebuffer to be checked rather than the format alone. The stricter viewport
            // equality that was tried first turned out to refuse the legitimate composite as well - the game does not set
            // a viewport equal to the whole target at that moment - and with it the present never happened at all, which
            // the fixture noticed by never completing. The target check stays, because that is what distinguishes the
            // screen from an overlay blended into a framebuffer.
            // Reached only for a batch that is a candidate composite (the condition above). The earlier form refused
            // everything that was not bound to the screen, which sent the hand, overlays and mod batches to OpenGL -
            // and GL then drew them against a depth buffer the terrain had written, which is why the depth write-back
            // was needed at all. Those batches now fall through to the acceptance mask below (which accepts format 2)
            // and are drawn by the immediate path, so the depth return can go away: measured effect 0.0000 / 5-8 px
            // against a 0.0167 / 481 px floor on both GPUs once format 2 is taken natively.
            // Present the frame's content at the moment Minecraft composites it. The stack trace identified this batch
            // as Framebuffer.func_178038_a - the game framebuffer blitted onto the screen - and taking it cancels GL's
            // blit, so the screen shows the Vulkan present instead. It runs before the acceptance mask, which keeps
            // this layout on GL by default.
            // There is no GL composite to replace: the swap point presents the finished frame, so presenting here
            // would be a second one for the same frame. What separates the two kinds of format-2 quad is the texture
            // it samples: the frame's own blit samples this target's own colour image and stays refused, because
            // presenting it again is exactly the duplicate the swap point already avoided; anything else is an overlay
            // blended into the frame (the entity outline's composite is the case) and belongs to the acceptance mask
            // below. The question is answered from the map the game's own framebuffer binds fill, because the stub
            // cannot answer an attachment query.
            if (!facet$samplesCurrentTargetColor(this.immediateState.boundTextureName())) {
                this.immediateLastRefusal = null;
            } else {
                return false;
            }
        }
        if (this.immediateWindowBusy) {
            this.immediateLastRefusal = "reentrant upload during bridge handoff";
            return false;
        }
        facet$offerStage(4);
        if (!supportedImmediateTarget()) {
            // The gate names the failing condition itself; overwriting it here is what hid which one refused 820
            // format-2 batches in a run.
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
            return false;
        }
        facet$offerStage(5);
        if (!facet$formatAccepted(formatId)) {
            // Attribution switch: restricting which layouts this backend accepts makes the image difference
            // measurable per format instead of as one aggregate number. Refused batches are drawn by GL as usual.
            // The name is carried beside the number: "format 9 not in facet.vulkan.immediateFormats" does not say which
            // of the vanilla layouts the mask is holding back, and the mask is a comma-separated list of numbers.
            this.immediateLastRefusal = "format " + formatId + " ("
                    + VulkanImmediateFormats.nameOf(formatId) + ") not in facet.vulkan.immediateFormats";
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        facet$offerStage(6);
        // COUNT is the range the formats class declares; the previous bound was POSITION_NORMAL, which stopped
        // being the highest id once the 32-byte mod layout (id 11) existed - mapped, in the acceptance mask, and
        // refused here as "no such layout" (measured: FACET_REFUSALS_BY_FORMAT {11 no pipeline yet for a
        // 32-byte vertex (id 11, no such layout)=3}).
        if (formatId < 1 || formatId >= VulkanImmediateFormats.COUNT) {
            // The layout is identified structurally by the Mixin (element list, not class or stride), so an unknown
            // one is refused with its size rather than drawn with a pipeline that would misread its vertices. The upper
            // bound was 5, written before id 6 existed: position-plus-texture - the sky, the clouds, the water surface -
            // passed the mapping, passed the acceptance mask, and was then refused here as an unknown layout by a range
            // check that simply predated the format. It is the highest id the formats class declares, not a literal, for
            // the same reason: the literal was the defect.
            // Id 0 is the one case where the number says nothing at all: it is what the uploader passes when no layout
            // in the table matched, so the refusal has to point at the line that carries the shape rather than repeat
            // "no such layout". Measured: 138 offers in one GL-less leg read as `id0=138/0` here while the uploader's
            // own FACET_UNMAPPED line named them as PARTICLE_POSITION_TEX_COLOR_LMAP written `2,UV,Short` - two
            // layout constants said "Unsigned Short" (USHORT's name) for an element whose type is SHORT, and this
            // refusal was the end of a path that never mentioned the element list.
            this.immediateLastRefusal = formatId == 0
                    ? "no native layout for a " + vertexStride + "-byte vertex (id 0: the uploader's FACET_UNMAPPED"
                    + " and FACET_UNMAPPED_LAYOUT lines carry its element list, width, count and indices)"
                    : "no pipeline yet for a " + vertexStride + "-byte vertex (id " + formatId + ", no such layout)";
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        facet$offerStage(7);
        if (vertexStride != expectedStride) {
            // Both sides named: the layout the mapping chose and the width it actually has. The pair disagreed in silence
            // for two layouts - id 9 was accepted at 24 bytes while its format is 28 - and a refusal that reads
            // "id 9 has stride 28, expected 24" is what names the constant to fix.
            this.immediateLastRefusal = "layout id " + formatId + " ("
                    + VulkanImmediateFormats.nameOf(formatId) + ") has stride " + vertexStride + ", expected "
                    + expectedStride;
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        if (formatId == 3 || formatId == 5) {
            ensureUsableLightmap();
        }
        if ((formatId == 3 || formatId == 5) && this.lightmapTexture == null) {
            // Which of the two conditions kept the mirror from being taken is named, so this does not end as a branch
            // that never fires with no way to tell whether it is unreachable or merely rare.
            this.immediateLastRefusal = "lightmapped batch with no lightmap texture mirrored (id=" + this.lightmapGlId
                    + " unit=" + this.lightmapUnit + ")";
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        facet$offerStage(8);
        if (formatId >= 2 && this.immediateState.boundTextureName() == 0 && !facet$layoutHasNoTexture(formatId)) {
            this.immediateLastRefusal = "textured batch with no texture bound";
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        if (formatId == 3 && this.lightmapTexture == null) {
            // The BLOCK family samples the lightmap, so a missing mirror means the batch would be lit wrongly.
            this.immediateLastRefusal = "block batch with no lightmap texture mirrored";
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        long expandStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
        // The expansion itself no longer happens here: the count is all the accept path needs (the
        // refusal decision and the flush accounting), and the indices are written by
        // TopologyIndexEmitter into the group's mesh at append time - or not written at all, when
        // the group addresses the shared quad pattern (Stage 5 slice S5-0).
        int expandedIndices = TopologyIndexEmitter.indexCount(drawMode, vertexCount);
        if (BATCH_TIMINGS) facet$noteAcceptPart(PART_EXPAND, System.nanoTime() - expandStart);
        // The line modes' count is the alpha-aware one: a strip/loop segment that fades out to
        // alpha 0 at its far end is a pen move, not an edge, and the expansion drops it - so the
        // count the accounting adds here is the count the append below actually writes, which is
        // also the count the draw side subtracts from the mesh. The layout's alpha offset is
        // computed once and handed to the append, so both ends read the same bytes.
        int batchAlphaOffset = VulkanImmediateFormats.alphaOffset(formatId);
        if (expandedIndices > 0 && batchAlphaOffset >= 0
                && (drawMode == org.lwjgl.opengl.GL11.GL_LINE_STRIP
                        || drawMode == org.lwjgl.opengl.GL11.GL_LINE_LOOP)) {
            expandedIndices = TopologyIndexEmitter.indexCount(drawMode, vertexCount,
                    TopologyIndexEmitter.nativeAlpha(vertexAddress, vertexStride, batchAlphaOffset));
        }
        if (expandedIndices < 0) {
            this.immediateLastRefusal = "topology " + drawMode + " has no expansion";
            // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
            // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
            facet$flushBeforeRefusal();
            return false;
        }
        try {
            // The matrices are read from OpenGL at the moment the batch is built: Mixins cannot see the world
            // projection (it is installed by LWJGL 2's GLU utility class, outside the transforming loader -
            // matrixChannels=persp:0), while reading them on the render thread with the GL context current needs no
            // cooperation from any class and gives exactly what Minecraft is drawing with.
            long matrixCaptureStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
            facet$refreshMatricesIfDirty();
            if (BATCH_TIMINGS) facet$noteAcceptPart(PART_MATRIX, System.nanoTime() - matrixCaptureStart);
            int boundTexture = this.immediateState.boundTextureName();
            boolean usesWhiteTexture = !this.immediateState.texture2dEnabled() || facet$layoutHasNoTexture(formatId);
            if (usesWhiteTexture) {
                // Vanilla draws the sky with texturing switched off and the gradient in the vertex colours. Sampling
                // the texture that happens to be bound then washes that out - measured as the sky going flat, 74.7% of
                // the top third of the frame differing. A white 1x1 mirror leaves the vertex colours as they are.
                // The same substitution covers the layouts that have no texture coordinate at all (POSITION and
                // POSITION_NORMAL): their shaders declare no sampler, so any image is correct, and the white one is the
                // only one this path is guaranteed to be able to mirror.
                if (boundTexture != 0 && VulkanTextureFault.shouldFail("immediate")) {
                    this.textureUploadFailures++;
                    this.lastTextureUploadFailure = "immediate " + boundTexture;
                    this.immediateLastRefusal = "texture upload fault";
                    facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
                    return false;
                }
                boundTexture = whiteTextureId();
                this.currentImmediateTexture = boundTexture;
            } else {
                if (boundTexture != 0) {
                    // GL samples a never-allocated texture as black; draw it with a 1x1 black mirror instead of refusing the
                    // batch. The test is the stub's extent only: an earlier version asked the registry first, and a
                    // registry.get() on a name with no entry runs the capture path - per batch, in this hot loop. Measured
                    // on ATM3: warm P50 20.3 ms against 4.3 ms with the same flags and the previous jar.
                    //
                    // One lookup, not two: the width and the height are the same record (`texLevels` is keyed by
                    // (name, level)), so asking for them separately hashed the same key twice on every offer. Measured on
                    // the accept profile (leg r45b-accept, client thread, 1824 samples): the pair is ~0.2% of the frame,
                    // small but paid on each of ~220 offers.
                    long extentStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
                    boolean hasExtent = VulkanTextureRegistry.captureStore().textureLevelExtent(
                            boundTexture, 0, this.textureExtentScratch);
                    if (BATCH_TIMINGS) facet$noteAcceptPart(PART_EXTENT, System.nanoTime() - extentStart);
                    // Either dimension missing is "no extent": a valid upload records both, so a record with one zero
                    // cannot describe a surface. The test used to require both to be zero, which would let a half-record
                    // through to the sampler.
                    if (!hasExtent || this.textureExtentScratch[0] <= 0 || this.textureExtentScratch[1] <= 0) {
                        this.blackTextureSubstitutions++;
                        boundTexture = blackTextureId();
                        if (this.blackTextureSubstitutions == 1) {
                            System.out.println("[Facet] FACET_INCOMPLETE_TEXTURE_BLACK format=" + formatId
                                    + " (a bound texture with no recorded extent now samples black, as GL does)");
                        }
                    }
                }
                this.currentImmediateTexture = boundTexture;
                if (boundTexture != 0 && VulkanTextureFault.shouldFail("immediate")) {
                    this.textureUploadFailures++;
                    this.lastTextureUploadFailure = "immediate " + boundTexture;
                    this.immediateLastRefusal = "texture upload fault";
                    facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
                    return false;
                }
            }
            long matrixCopyStart = BATCH_TIMINGS ? System.nanoTime() : 0;
            if (MIRRORED_MATRICES && this.matricesDirty) {
                // peekMatrix: matrix() returns a sixteen-float copy that is fed straight to arraycopy here - an
                // allocation made only to be copied again. The stack's own array is the same sixteen floats.
                //
                // Gated on the dirty flag, which every matrix operation sets (loadIdentity, loadMatrix, ortho,
                // translate, rotate, scale, multiplyMatrix, push and pop): a batch offered without a matrix change since
                // the last one does not need the two 64-byte copies, and the merge predicate below still compares the
                // same values because nothing can have moved them. At ~280 batches a frame that is 560 copies and 560
                // sixteen-float comparisons removed whenever a tile entity draws several parts under one transform.
                System.arraycopy(this.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION), 0,
                        this.glProjection, 0, 16);
                System.arraycopy(this.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW), 0,
                        this.glModelView, 0, 16);
                this.matricesDirty = false;
            }
            if (BATCH_TIMINGS) this.immediateStatistics.addMatrixCopyNanos(System.nanoTime() - matrixCopyStart);
            long captureStart = BATCH_TIMINGS ? System.nanoTime() : 0;
            org.soutalab.facet.vulkan.FramePassTimings.begin("offCapture");
            // The key is cached on the same three versions the signature is (round 58) plus the layout id: the key is
            // a pure function of the signature and the id, so "the versions and the id are the ones the key was taken
            // under" is exactly "the key is the same". A hit skips the sixteen-int mapping, the hash and the per-offer
            // census, and leaves the scratch array stale - the slow path materialises it below, which is the only
            // place that reads the values.
            int[] state = this.facet$stateScratch;
            long stateKey = facet$offerStateKey(formatId);
            if (BATCH_TIMINGS) this.immediateStatistics.addStateKeyNanos(System.nanoTime() - captureStart);
            if (SKY_NO_DEPTH && formatId == 7 && vertexCount == 676) {
                // Diagnostic only: the same draw with the depth test removed, so the picture says whether the depth
                // attachment is what removes it. It edits the captured values, so it needs them materialised.
                facet$materializeOfferState();
                state[3] = 0;
                stateKey = facet$stateKey(formatId, state);
            }
            if (LINE_NO_DEPTH && facet$lineNoDepthTarget(formatId, drawMode, vertexCount)) {
                // Diagnostic only, the sky switch's shape aimed at the selection outline's strip: the same draw
                // with the depth test removed, so the A/B picture says whether the effective depth value is what
                // lets the fade-out diagonal show here while real GL hides it. It edits the captured values, so
                // it needs them materialised.
                facet$materializeOfferState();
                state[3] = 0;
                stateKey = facet$stateKey(formatId, state);
            }
            org.soutalab.facet.vulkan.FramePassTimings.end("offCapture");
            org.soutalab.facet.vulkan.FramePassTimings.begin("offPrepare");
            // A bound-texture term was tried here and reverted: the reuse predicate already compares
            // `currentGroupTexture != boundTexture` (below), and an A/B on two menu-hold legs of the same scene shows
            // the group ids are 45/46/48/49/50 both with and without it - it only split 901 groups into 1285.
            if (VulkanImmediateDrawer.isLineMode(drawMode)) {
                // A bit of its own, so the preflight can pick the line pipeline without being told the mode again.
                // The hash itself never sets it: see facet$stateKey, which masks it for exactly this reason.
                stateKey |= LINE_KEY_BIT;
            }
            if (VulkanImmediateDrawer.isPointMode(drawMode)) {
                // The point bit, on the line bit's terms: the preflight picks the point-list
                // pipeline from it, and the hash never sets it (facet$stateKey masks both).
                stateKey |= POINT_KEY_BIT;
            }
            // A batch drawn by a shader cannot be reproduced by this renderer's immediate pipeline, and taking it was
            // expensive in a way the frame showed: Minecraft's post-process chain (ShaderGroup) draws several
            // full-screen passes with real programs, each of which mirrored its source texture - measured at 898
            // readbacks, about 15 per frame, which is what turned the spectator spider scene into ~2 s per frame and
            // left the run unable to reach its capture tick on either GPU. Refused before anything is appended, so GL
            // keeps drawing those passes with the program that is actually bound. The question is per-batch state the
            // group key cannot see, so it is answered before the fast-merge decision - the fast path must not skip a
            // check that would have refused.
            long programQueryStart = BATCH_TIMINGS ? System.nanoTime() : 0;
            // The bound program is the register's published value only (E4-b2 point 6): the old
            // entrance query and its GL11.glGetInteger(GL_CURRENT_PROGRAM) fallback are gone, and
            // the refusal gate below reads nothing else.
            int boundProgram = org.soutalab.facet.vulkan.lane2.Lane2StateMirror.current().register().activeProgramId();
            if (BATCH_TIMINGS) {
                this.immediateStatistics.addProgramQueryNanos(System.nanoTime() - programQueryStart);
                this.immediateStatistics.noteBatchTimed();
            }
            this.immediateStatistics.noteProgramQueryCount();
            // A mod's own program is Lane 3's work (the direct-GL converter), never this path's: a batch
            // offered with a program bound is refused here so the GL capture draws it with the program
            // that is actually bound (ruling section 1.4 - the ModPrograms native prepare is retired).
            // The refusal is scoped by provenance (audit #37 A中-1, ruling #19233). A retained
            // VertexBuffer batch is fixed-function by construction - its semantics never were the
            // bound program's - so for the game's own buffers (sky, stars, horizon, Forge clouds)
            // the bound guest program is ambient state, and refusing would either hand a vanilla
            // draw to the converter (forbidden by v0.4.0 condition 2) or drop it for a guest
            // program's sake. Only a mod's own retained buffer (DrawProvenance.MOD) is the program
            // owner's work and stays refused, on its way to DP-02's exit or the Q5 counted skip.
            // An immediate batch (retained == null) is geometry the bound program's owner just
            // built, and stays refused unconditionally; a retained batch of unknown provenance
            // takes the vanilla-safe side and is served here.
            if (boundProgram != 0 && (retained == null || retained.provenance() == DrawProvenance.MOD)) {
                facet$offerStage(9);
                facet$recordCustomProgramRefusal(boundProgram, formatId, boundTexture);
                org.soutalab.facet.vulkan.FramePassTimings.end("offPrepare");
                facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
                return false;
            }
            // Every preflight comes before the append (audit A08). It used to run after `copyVertices` had already put the
            // vertices in the pending mesh, so a refused batch was drawn by GL **and** left sitting in the Vulkan queue,
            // ready to be flushed as a second copy of the same geometry. Refusing before anything is appended needs no
            // rollback and cannot double-draw.
            if (this.textureRegistry == null) {
                // The other place the acceptance needs it: this check runs while a batch is being offered, before any flush
                // has created the registry. Fixing only the descriptor probe left this one throwing, which the instrument
                // showed by reporting the identical reason after the first fix.
                this.textureRegistry = this.owner.facet$registry();
            }
            // OPT-18b's other half: a batch whose whole material already matches the open group's is deterministic in
            // everything the preflight computes - the pipeline and descriptor lookups are input-keyed - so the mirror
            // check, the prepare and the group-open all skip, and the vertices go straight to the append. Every term
            // the open predicate compares is compared here: the state terms by facet$groupMaterialMatches, the
            // descriptor-recreate term by the texture's registry record itself - a re-created image is a different
            // object, which is exactly what `prepared.descriptor != currentPreparedImmediate.descriptor` catches -
            // and the lightmap by its own record for the families that carry one.
            // The registry keeps a one-entry memo keyed by the GL name, so resolving the same name twice in a row is a
            // field compare rather than a second hash - which is why this asks directly instead of threading the earlier
            // lookup through.
            long registryStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
            org.soutalab.facet.vulkan.VulkanGlTexture liveTextureImage =
                    boundTexture == 0 ? null : this.owner.facet$registry().get(boundTexture);
            if (BATCH_TIMINGS) facet$noteAcceptPart(PART_REGISTRY, System.nanoTime() - registryStart);
            // Mark here unconditionally: the existing stage-9 mark sits inside a refusal-only branch, so the
            // interval that follows it averaged across whichever batches happened to mark both ends and read as an
            // artefact. From this point the marks measure the group decision and the append, which is where the accept
            // path's own cost lives.
            facet$offerStage(9);
            org.soutalab.facet.vulkan.FramePassTimings.end("offPrepare");
            org.soutalab.facet.vulkan.FramePassTimings.begin("offMerge");
            long acceptDecideStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
            // NO_MERGE is tested here too: without it the diagnostic only reached the slow path's predicate, which sees
            // batches whose key already differs, and a noMerge leg kept the shipped group count (r65nomerge: 115-117 a
            // frame against the control's 117-120), so it measured nothing.
            boolean fastMerged = !NO_MERGE && retained == null && this.currentImmediateMesh != null
                    && this.currentGroupFormatId == formatId
                    // The slow predicate's draw-mode term, which this expression previously lacked: the state key
                    // separates lines from non-lines with its one line bit and nothing finer, so GL_LINES,
                    // GL_LINE_STRIP and GL_LINE_LOOP batches of one format and state carry the same key - and a
                    // batch fast-merged past this term would be re-expanded in the open group's mode, not its own.
                    && this.currentGroupDrawMode == drawMode
                    // The point size's term, on the draw mode's: a draw record carries one size per group,
                    // so a point batch offered under another size cannot join the open group either. The
                    // comparison is unconditional because a non-point offer reads 1.0 on both sides.
                    && !facet$pointSizesDiffer(this.currentGroupPointSize, offerPointSize)
                    // The width term, on the draw mode's terms: two line batches asking different
                    // widths carry the same state key (the key's line bit says nothing finer), so
                    // without it the second would be drawn at the open group's width, not its own.
                    && this.currentGroupLineWidth == drawnLineWidth

                    && this.currentGroupTexture == boundTexture
                    && this.currentGroupStateKey == stateKey
                    && this.currentGroupTextureImage != null
                    && liveTextureImage == this.currentGroupTextureImage
                    && ((formatId != 1 && formatId != 3 && formatId != 5)
                            || this.lightmapTexture == this.currentGroupLightmapImage)
                    && facet$groupMaterialMatches(formatId)
                    // No write to *this group's* texture since its mirror was taken, which is where raw GL writes are
                    // brought into the mirror (and the queue flushed ahead of them): a write between two batches of one
                    // texture must not be merged past. The global epoch is the cheap first gate; when it moved, the
                    // group's own serial decides, because a write to another texture cannot stale this group's mirror.
                    && facet$groupTextureUnchanged(boundTexture);
            if (fastMerged) {
                this.immediateStatistics.noteFastMergedBatches();
            }
            // Stage 10 marks the end of the fast-merge decision: the interval from stage 9 is what that decision costs.
            facet$offerStage(10);
            if (BATCH_TIMINGS && acceptDecideStart != 0L) {
                this.acceptDecideNanos += System.nanoTime() - acceptDecideStart;
            }
            // The decision's bracket closes here, on both paths. It used to close at the end of the slow path only, so
            // a fast-merged batch - most of them - left it open: the depth never returned to zero, its time was never
            // added, and the next slow path's close attributed everything since the first unanswered open to "merge".
            // The accept-path split in docs/development.md was read as "offMerge 0.5 ms, ~0.43 us a batch, no hotspot"
            // from exactly that: what the bracket actually held was the slow path's prepareImmediate, group open and
            // mirror supply. The slow half is named by the offer-stage marks (stage 10 to 12, BATCH_TIMINGS) and by
            // acceptPreflightNanos, which is where to read it now that this bracket means only the predicate.
            org.soutalab.facet.vulkan.FramePassTimings.end("offMerge");
            long acceptPreflightStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
            if (!fastMerged) {
            // The accept path's own bracket for the section no bracket held: the mirror supply and the pipeline/descriptor
            // preparation. `offPrepare` closes before the merge decision and `offAppend` opens after the group is opened,
            // so everything between them - which is the whole slow path - was inside `batch` and inside no named part of
            // it. The JFR profile put `submitGeometryBatch` at 19.0% of the client thread and said half of it is the
            // window flush; this bracket is what says whether the other half is here or in the append.
            org.soutalab.facet.vulkan.FramePassTimings.begin("offPreflight");
            // Split of the 1.87 ms per batch call: the preflight (pipeline and descriptor preparation) against the rest
            // of the body (which the existing immediateSubmitNanos already times as a whole).
            long preflightStart = BATCH_TIMINGS ? System.nanoTime() : 0;
            long preflightCpuStart = BATCH_TIMINGS ? threadCpuNanos() : -1L;
            // A texture nothing has announced yet gets its one full supply here, before the preflight that refuses when no
            // mirror exists. Entity and TESR models sample their own skins and none of the upload hooks see them, so without
            // this their offers could never be accepted however correct the rest of the path was. Once per GL id.
            //
            // The lookup is the one the fast-merge decision above already made, not a second one: nothing between the two
            // points mutates the registry (the predicate reads the material and the stub's write epoch, and the memo is
            // only dropped by a table write), so the answer cannot have changed. It used to be asked twice per slow-path
            // batch - three times with the one inside prepareImmediate - and a memo miss is the whole get() body.
            org.soutalab.facet.vulkan.VulkanGlTexture existing = liveTextureImage;
            // Two cases, one supply: no mirror at all (entity and TESR models sample their own skins and no upload hook
            // sees them) and a mirror that has only ever received a partial write, whose content outside that patch is
            // undefined (audit A04). The second was missing, so a partially patched texture kept every batch going to GL -
            // measured as 801 format-5 refusals per run, all reading "the mirror for texture N has never received its
            // full content" - while the fix was the same full upload that was already written here.
            long supplyStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
            // Whether the supply below could have replaced the wrapper this offer already resolved. Only the branch
            // that hands a name with no complete mirror to facet$supplyMirror can create one (imageFor); the refresh
            // branch uploads into the wrapper it is given. The answer is what lets the preflight and the group open
            // reuse the wrapper instead of asking the registry the same question twice more in this offer.
            boolean wrapperMayHaveMoved = facet$supplyMayReplaceWrapper(boundTexture,
                    existing != null && existing.hasFullContent());
            if (wrapperMayHaveMoved) {
                facet$supplyMirror(boundTexture, existing);
            }
            else if (boundTexture > 0 && boundTexture != this.atlasGlId && boundTexture != this.lightmapGlId) {
                facet$refreshRawWrites(boundTexture, existing);
            }
            if (BATCH_TIMINGS) facet$noteAcceptPart(PART_SUPPLY, System.nanoTime() - supplyStart);
            this.slowPathWriteEpoch = VulkanTextureRegistry.captureStore().textureWriteEpoch();
            // The slow path is the only reader of the captured values, and the key cache may have left the scratch
            // array stale: materialise it here, once, before the preflight and the group open both read it.
            facet$materializeOfferState();
            long prepareStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
            PreparedImmediate prepared = prepareImmediate(formatId, boundTexture, stateKey, state,
                    liveTextureImage, !wrapperMayHaveMoved);
            if (BATCH_TIMINGS) facet$noteAcceptPart(PART_PREPARE, System.nanoTime() - prepareStart);
            long preflightCpuEnd = BATCH_TIMINGS ? threadCpuNanos() : -1L;
            if (BATCH_TIMINGS) this.immediateStatistics.addPrepareImmediateNanos(System.nanoTime() - preflightStart);
            if (preflightCpuStart >= 0 && preflightCpuEnd >= 0) this.preflightCpuNanos += preflightCpuEnd - preflightCpuStart;
            this.immediateStatistics.notePrepareImmediateCalls();
            org.soutalab.facet.vulkan.FramePassTimings.end("offPreflight");
            if (prepared == null) {
                // The reason comes from prepareImmediate, which is the one place that knows which of its conditions failed.
                this.immediateLastRefusal = "preflight: " + this.lastPrepareFailure;
                this.immediateStatistics.noteRefusedBeforeAppend();
                facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
                return false;
            }
            // Stage 11 marks the end of the preflight: the pipeline and descriptor are decided.
            facet$offerStage(11);
            // The pass identity joins the key here: a batch from another render target or viewport is not part of this
            // group, which is what stops two passes merging into one draw (audit S10).
            boolean samePass = this.currentGroupTarget == this.targetRegistry.currentIdentity()
                    && this.currentGroupViewport == this.currentViewportKey;
            if (!samePass && this.currentImmediateMesh != null) {
                this.passSplits++;
            }
            // The matrix half of the group key, pulled out of the big predicate so a split can name the matrix as its
            // cause. For a pre-transformed group the stored modelView is identity by construction - the batches it
            // holds are baked on append - so the only thing asked of the live matrix is the shape the appender can
            // still bake exactly: axis-aligned. A rotated batch opens its own ordinary group instead of joining.
            // Compared by value, not by a version counter: a version bumped by the matrix operations counts a
            // pushMatrix/popMatrix round trip as a change even though the values come back identical, and a tile entity
            // renderer does that between most of its parts. Measured: replacing these two comparisons with a counter
            // made the build 6.2% SLOWER (control ratio 1.062x over four clean repetitions), because the groups it
            // split were ones this comparison correctly kept together.
            boolean matrixMoved = !java.util.Arrays.equals(this.currentGroupProjection, this.glProjection)
                    || (this.currentGroupPreTransformed
                            ? !facet$axisAlignedModelView()
                            : !java.util.Arrays.equals(this.currentGroupModelView, this.glModelView));
            if (matrixMoved && this.currentImmediateMesh != null) {
                this.immediateStatistics.noteMatrixSplits();
            }
            // BH-09's group rule, completed: the clip rectangle is command state, so it must not go into the
            // pipeline key - but it is per-draw state, so a batch offered under a different rectangle cannot join
            // this group either. The rectangle is compared against the one captured when the group opened, at the
            // offer, and the four value readers are used rather than scissorBox() because this runs on every batch
            // and that method builds an array.
            boolean liveScissorApplies = this.rasterState.scissorTest()
                    && this.rasterState.scissorCalled();
            boolean scissorMoved = GROUP_SCISSOR && this.currentImmediateMesh != null
                    && !this.groupChange.facet$sameScissor(liveScissorApplies);
            if (scissorMoved) {
                this.immediateStatistics.noteScissorBoundarySplits();
            }
            // BH-05's remaining half: a light that moved without its enable bit moving. O(1) - the generation is a
            // counter, not a comparison of the twenty-float payload, which is why this can run on every batch.
            //
            // Only a *lit* group is split, and that is not an optimisation shortcut but the condition itself: the
            // payload is written into the push block only for a group that carries one (`facet$lightParams` returns
            // null when the lighting enable is off), so a light-value change cannot alter an unlit group's draw at
            // all. Measured before this condition: 416/425/316 splits per run, of which 2 closed a lit group - i.e.
            // ~414 group splits per run bought nothing. The enable is in the state key, so a lit batch can never join
            // an unlit group anyway, which is why testing the open group's own enable is enough.
            boolean lightParamsMoved = this.currentImmediateMesh != null
                    && this.currentGroupFormatId == VulkanImmediateFormats.ITEM
                    && this.currentGroupState.length > 8 && this.currentGroupState[8] != 0
                    && this.immediateState.lightGeneration() != this.currentGroupLightGeneration;
            if (lightParamsMoved) {
                this.immediateStatistics.noteLightParamBoundarySplits();
            }
            // The texture affine is per-draw state only for a layout that samples a texture. POSITION_COLOR (1),
            // POSITION (7) and POSITION_NORMAL (10) have no texture-coordinate attribute and their vertex shaders do
            // not even declare the affine's push slots (immediate_color.vert, immediate_position.vert), so splitting a
            // group because the mirror happened to hold a different texture matrix would change nothing the batch
            // draws - and format 1 alone is 52% of the offered batches. Measured before this: texture_affine was 71%
            // of all group splits.
            boolean affineRelevant = VulkanImmediateFormats.samplesTexture(formatId);
            // Which term actually refused the merge, counted where the decision is made. The census that reported
            // "texture 46%" was computed from the same captured values but not from the decision, and three diagnostic
            // flags that neutralised texture, format and state changed neither the group count nor the frame - so the
            // attribution was wrong and this is the truthful counter.
            if (MERGE_CENSUS) {
                if (retained != null) {
                    this.mergeRefusal("retained");
                } else if (this.currentImmediateMesh == null) {
                    this.mergeRefusal("no-mesh");
                } else if (this.currentGroupFormatId != formatId) {
                    // The pair, not just the fact: format is 55% of the group opens on the shipped profile (leg
                    // r40a-census: format 448,268 of 931,838), and which transition it is decides whether anything can
                    // be done about it. Formats 2 and 6 differ in the colour attribute - 6 takes the current colour
                    // from the push block and 2 takes it per vertex - so they cannot share a pipeline without a
                    // vertex conversion that would quantise the tint to eight bits. The pair says whether that is the
                    // transition at all.
                    this.mergeRefusal("format-" + this.currentGroupFormatId + ">" + formatId);
                    // Cross-tab, not a refusal: the keys start with "xtab-" and are not part of the sum that equals
                    // groupCreateCount. The two structural answers to format alternation - one pipeline for both
                    // layouts, or a second open group - only pay when the other terms would have merged: unifying the
                    // layout buys nothing for an alternation that also changes texture, and a second slot reorders
                    // draws, which is only invisible when the batch is opaque, depth-tested and depth-writing.
                    this.mergeRefusal("xtab-format-" + (this.currentGroupTexture == boundTexture ? "sametex" : "difftex")
                            + (this.immediateState.blendEnabled() ? "-blend"
                                    : (this.immediateState.depthTestEnabled() && this.immediateState.depthMask()
                                            ? "-opaque" : "-nodepth")));
                } else if (this.currentGroupTexture != boundTexture) {
                    this.mergeRefusal("texture");
                } else if (this.currentGroupStateKey != stateKey) {
                    this.mergeRefusal("state-key");
                } else if (!samePass) {
                    this.mergeRefusal("pass");
                } else if (scissorMoved) {
                    this.mergeRefusal("scissor");
                } else if (this.currentPreparedImmediate == null) {
                    this.mergeRefusal("no-prepared");
                } else if (this.currentPreparedImmediate.pipeline != prepared.pipeline) {
                    this.mergeRefusal("pipeline");
                } else if (this.currentPreparedImmediate.descriptor != prepared.descriptor) {
                    this.mergeRefusal("descriptor");
                } else if (matrixMoved) {
                    this.mergeRefusal("matrix");
                } else if (GROUP_COLOUR && (formatId == 7 || formatId == 6 || formatId == 9 || formatId == 4)
                        && this.colorMirrorHasValue && this.groupChange.facet$colourDiffers()) {
                    this.mergeRefusal("colour");
                } else if (affineRelevant && this.groupChange.facet$textureAffineMoved()) {
                    // Split by format and by whether the open group bakes its matrix into the vertices: an affine change
                    // in a pre-transformed group could be baked into its UVs instead of splitting it.
                    this.mergeRefusal("affine-f" + formatId + (this.currentGroupPreTransformed ? "-pre" : ""));
                } else if (this.currentGroupDrawMode != drawMode) {
                    this.mergeRefusal("draw-mode");
                } else if (facet$pointSizesDiffer(this.currentGroupPointSize, offerPointSize)) {
                    this.mergeRefusal("point-size");
                } else {
                    this.mergeRefusal("fog-or-light");
                }
            }
            // Diagnostic: -Dfacet.vulkan.noMerge=true refuses every merge, so one offer becomes one group and one draw. It exists to
            // measure the opposite end of the design: how a frame behaves when the accept path keeps no group state at all and the draw
            // count equals the offer count. Never an acceptance configuration - the draws that cannot merge are exactly the ones the
            // grouping exists to combine.
            if (NO_MERGE || retained != null || this.currentImmediateMesh == null
                    || this.currentGroupFormatId != formatId
                    || this.currentGroupDrawMode != drawMode
                    || facet$pointSizesDiffer(this.currentGroupPointSize, offerPointSize)
                    || this.currentGroupLineWidth != drawnLineWidth
                    || this.currentGroupTexture != boundTexture
                    || this.currentGroupStateKey != stateKey || !samePass
                    || scissorMoved
                    || this.currentPreparedImmediate == null
                    // The descriptor is built from the texture (its identity, never an index), so a
                    // texture change splits the group here as surely as at the texture term above.
                    || this.currentPreparedImmediate.pipeline != prepared.pipeline
                    || this.currentPreparedImmediate.descriptor != prepared.descriptor
                    || matrixMoved
                    // BH-04: the colour is part of the group's state, so a draw that arrives with a different current
                    // colour cannot join it - the colourless layouts carry it as the tint, and a batch appended after
                    // a glColor change used to be drawn with the previous colour. Compared only for the formats that
                    // take the colour from the mirror and only when the mirror has a value, which is exactly when the
                    // capture below reads it.
                    || (GROUP_COLOUR && (formatId == 7 || formatId == 6 || formatId == 9 || formatId == 4)
                            && this.colorMirrorHasValue && this.groupChange.facet$colourDiffers())
                    // BH-04, the other two halves: the texture affine and the fog are per-draw state as well, and both
                    // are captured once when the group opens. A batch offered after either changed used to be appended
                    // to the open group and drawn with the earlier value - the glint's scrolling affine and a quad drawn
                    // under a different fog bracket are the two shapes this closes. Both comparisons are null-safe:
                    // null means "identity affine" and "fog off" respectively, and those are states to compare too.
                    || (affineRelevant && this.groupChange.facet$textureAffineMoved())
                    || (formatId == VulkanImmediateFormats.POSITION_COLOR_TEXGEN && this.groupChange.facet$texGenMoved())
                    || this.groupChange.facet$fogMoved()
                    || lightParamsMoved) {
                // Which term refused the open group, counted. Asked only where a group is actually created (a few
                // hundred times a frame, not per offer), and asked with the same live state the predicate just read.
                // Behind the merge census flag: the classification repeats the predicate's matrix, colour, affine and
                // fog comparisons for every new group, which is diagnostic work on the shipping path.
                if (MERGE_CENSUS) this.groupSplitCensus.note(ImmediateGroupSplitCensus.classify(retained != null,
                        this.currentImmediateMesh == null,
                        this.currentImmediateMesh != null && this.currentGroupFormatId != formatId,
                        this.currentImmediateMesh != null && this.currentGroupTexture != boundTexture,
                        this.currentImmediateMesh != null && this.currentGroupStateKey != stateKey,
                        samePass, scissorMoved, this.currentPreparedImmediate == null,
                        this.currentPreparedImmediate != null && this.currentPreparedImmediate.pipeline != prepared.pipeline,
                        this.currentPreparedImmediate != null && this.currentPreparedImmediate.descriptor != prepared.descriptor,
                        !java.util.Arrays.equals(this.currentGroupProjection, this.glProjection),
                        false,
                        !this.currentGroupPreTransformed
                                && !java.util.Arrays.equals(this.currentGroupModelView, this.glModelView),
                        GROUP_COLOUR && (formatId == 7 || formatId == 6 || formatId == 9 || formatId == 4)
                                && this.colorMirrorHasValue && this.groupChange.facet$colourDiffers(),
                        this.groupChange.facet$textureAffineMoved(), this.groupChange.facet$fogMoved(), lightParamsMoved));
                // A new matrix pair means a new group: mixing them is what placed geometry off-screen.
                closeCurrentImmediateGroup();
                if (GuiDrawCensus.ENABLED) {
                    // The R-118 census's caller stack for the group opening here: this offer is its
                    // first batch, so the stack above the accept path names the drawing caller.
                    this.currentGroupCensusStack = GuiDrawCensus.callerStack();
                }
                long groupCreateStart = BATCH_TIMINGS ? System.nanoTime() : 0;
                long groupCreateCpuStart = BATCH_TIMINGS ? threadCpuNanos() : -1L;
                if (retained == null) {
                    this.currentImmediateMesh = facet$newImmediateMesh();
                } else {
                    if (this.retainedGeometry == null) {
                        this.retainedGeometry = new RetainedGeometryCache(this.context);
                    }
                    this.currentGeometryLease = this.retainedGeometry.acquire(retained, drawMode);
                    this.currentImmediateMesh = this.currentGeometryLease.value();
                }
                long groupCreateCpuEnd = BATCH_TIMINGS ? threadCpuNanos() : -1L;
                if (BATCH_TIMINGS) this.immediateStatistics.addGroupCreateNanos(System.nanoTime() - groupCreateStart);
                if (groupCreateCpuStart >= 0 && groupCreateCpuEnd >= 0) this.groupCreateCpuNanos += groupCreateCpuEnd - groupCreateCpuStart;
                this.immediateStatistics.noteGroupCreateCount();
                // The target and viewport belong to the group being created, here, and not to whichever group happened to be
                // first: they were recorded in an `if (!currentGroupUsed)` block that the creation path never reset, so every
                // group after the first kept the first group's target - the main framebuffer - and the batches offered while a
                // second framebuffer was bound were enqueued as main-target work. That is why the off-target pass found an
                // empty queue every run (audit A10/A32). Resetting the flag keeps the older path consistent as well.
                if (TARGET_CENSUS_ENABLED) {
                    facet$notePairNameSamplingDraw(boundTexture);
                }
                this.currentGroupTarget = this.targetRegistry.currentIdentity();
                this.currentGroupViewport = this.currentViewportKey;
                this.currentGroupUsed = false;
                this.currentGroupFog = null;
                this.currentGroupScissor = null;
                this.currentGroupScissorEnabled = false;
                this.currentGroupPolygonOffsetEnabled = false;
                this.currentGroupPolygonOffsetFactor = 0.0F;
                this.currentGroupPolygonOffsetUnits = 0.0F;
                this.currentGroupBatches = 0;
                this.currentGroupDrawMode = drawMode;
                this.currentGroupPointSize = offerPointSize;
                this.currentGroupLineWidth = drawnLineWidth;

                // Flight A1: the group's accounting stamp is decided here, where the retained offer is in
                // hand - a retained offer always opens its own group (the split predicate above), so this is
                // the one place the accept addition below and the close-side stamp take the same fact from.
                this.currentGroupIndexFlushExempt = RETAINED_INDEX_FLUSH_EXEMPT && retained != null;
                this.currentGroupViewportValues = currentViewport();
                this.currentPreparedImmediate = prepared;
                System.arraycopy(this.glProjection, 0, this.currentGroupProjection, 0, 16);
                // OPT-18b: the GUI-class layouts (the ones without a normal) are pre-transformed on append whenever the
                // batch's own matrix is a translate/scale/flip and the batch is unlit and unfogged - the exact
                // single-precision shape the shader would have computed. The group's recorded modelView is then
                // identity, so a batch drawn under a different GUI matrix can still join this group: the transform it
                // would have had is baked into its vertices instead of being carried in the group's push constants.
                // Everything else keeps the matrix as part of the key exactly as before.
                if (RETAINED_CENSUS) {
                    // Counted where the decision is made, not at the draw: a lease can be released before the group is
                    // recorded, and the draw-time census reported 3 retained groups a frame against 197 total.
                    if (retained != null) {
                        this.retainedAccept++;
                    } else if (facet$allowPreTransform(false, false,
                            facet$preTransformable(formatId, state))) {
                        this.preTransformEligible++;
                    }
                }
                // The pre-transform gate's mod-program input is always false here: a batch offered with a
                // program bound is refused at the offer site above, so no group that reaches this point is a
                // mod program's (their arbitrary GLSL vertex shaders were why the gate existed).
                this.currentGroupPreTransformed = facet$allowPreTransform(retained != null, false,
                        facet$preTransformable(formatId, state));
                if (this.currentGroupPreTransformed) {
                    this.immediateStatistics.notePreTransformedGroups();
                    java.util.Arrays.fill(this.currentGroupModelView, 0.0f);
                    this.currentGroupModelView[0] = 1.0f;
                    this.currentGroupModelView[5] = 1.0f;
                    this.currentGroupModelView[10] = 1.0f;
                    this.currentGroupModelView[15] = 1.0f;
                } else {
                    System.arraycopy(this.glModelView, 0, this.currentGroupModelView, 0, 16);
                }
                if (GROUP_BOUNDS_DIAGNOSTICS) {
                    // Captured with the matrices, not read at close time: the log belongs to the moment the group's
                    // matrices were taken, and a later group's rotations must not be attributed to this one.
                    this.currentGroupRotations = String.join(" ", this.rotationLog);
                }
                if (MERGE_CENSUS && this.openModelRunGroup != null && !this.immediateGroups.isEmpty()
                        && this.immediateGroups.get(this.immediateGroups.size() - 1) == this.openModelRunGroup) {
                    // An immediate group opened while a model instance run is open ends that run: which draws these are
                    // (format, blend, and the game class that issued them) decides what could be moved out of the way.
                    this.mergeRefusal("run-break-f" + formatId + "-b" + state[0] + "-" + facet$censusCaller());
                }
                if (MERGE_CENSUS) {
                    // Why this group was opened, counted where it is opened. The refusal census and the close census
                    // together explained 102 of 182 starts, so the rest must be openings this path reaches without either
                    // event - which is what this split finds out.
                    // The fields that differ, counted here rather than at the predicate: the predicate's own census
                    // disagreed with this one by a factor of three, and this one is consistent with the group count, so
                    // this is the side to trust. It is also what tells a group-reduction design where its ceiling is.
                    if (this.currentImmediateMesh == null) {
                        this.mergeRefusal("open-without-mesh");
                    } else if (this.currentGroupFormatId != formatId) {
                        this.mergeRefusal("open-format");
                    } else if (this.currentGroupTexture != boundTexture) {
                        this.mergeRefusal("open-texture");
                    } else if (this.currentGroupStateKey != stateKey) {
                        this.mergeRefusal("open-state-key");
                    } else {
                        this.mergeRefusal("open-other");
                    }
                    // The ceiling of a second open group: an opening whose key equals the group *before* the closing
                    // one is an A-B-A alternation a two-slot design could have merged. Counted by order freedom,
                    // because only opaque, depth-tested, depth-writing batches can be moved past the B group without
                    // changing the picture. "xtab-" keys are outside the refusal sum.
                    if (this.currentImmediateMesh != null) {
                        boolean aba = this.censusPrevGroupFormatId == formatId
                                && this.censusPrevGroupTexture == boundTexture
                                && this.censusPrevGroupStateKey == stateKey;
                        boolean orderFree = !this.immediateState.blendEnabled()
                                && this.immediateState.depthTestEnabled() && this.immediateState.depthMask();
                        this.mergeRefusal("xtab-open-" + (aba ? "aba" : "new") + (orderFree ? "-opaque" : "-ordered"));
                        if (aba) {
                            // Whether moving this batch back into A is invisible: it is when its screen rectangle does not
                            // meet B's (the closing group), because nothing B drew can then be over or under it.
                            facet$censusBatchRect(vertexAddress, vertexStride, vertexCount, this.censusBatchRect);
                            this.mergeRefusal("xtab-aba-" + (facet$rectsOverlap(this.censusBatchRect,
                                    this.censusCurrentGroupRect) ? "overlap" : "disjoint")
                                    + (orderFree ? "-opaque" : "-ordered"));
                        }
                    }
                    // The opening group starts its own union; the append below adds this batch.
                    facet$rectEmpty(this.censusCurrentGroupRect);
                    // A window boundary (no open mesh) ends the alternation: the next A cannot merge across a flush.
                    this.censusPrevGroupFormatId = this.currentImmediateMesh == null ? -1 : this.currentGroupFormatId;
                    this.censusPrevGroupTexture = this.currentGroupTexture;
                    this.censusPrevGroupStateKey = this.currentGroupStateKey;
                }
                // Assigned after the census: it compares the closing group's format and texture with this batch's, and
                // assigning first made those two terms never differ - every opening fell into open-state-key or
                // open-other (leg census-amd: 360k open-other, 0 open-format, 0 open-texture).
                this.currentGroupFormatId = formatId;
                this.currentGroupTexture = boundTexture;
                this.currentGroupStateKey = stateKey;
                // The group's own copy of the captured state. Without this the field stayed at its initialised
                // new int[7], closeCurrentImmediateGroup stored that zero array, and every group was drawn with blend,
                // depth test, depth write, culling and the alpha reference all off - a state-keyed pipeline cache whose
                // keys were right and whose values were empty. Cloned rather than referenced so the snapshot cannot be
                // overwritten by the next capture.
                long cloneStart = BATCH_TIMINGS ? System.nanoTime() : 0;
                // Copied into the field's own array rather than cloned into a new one: the group takes its own copy when
                // it is closed (ImmediateGroup owns its state), so this array only has to stay stable while the group is
                // open - one arraycopy, no allocation per group (~180 a frame).
                if (this.currentGroupState.length != state.length) {
                    this.currentGroupState = new int[state.length];
                }
                System.arraycopy(state, 0, this.currentGroupState, 0, state.length);
                if (BATCH_TIMINGS) this.immediateStatistics.addGroupCloneNanos(System.nanoTime() - cloneStart);
                this.immediateStatistics.noteGroupCloneCount();
                // The fog this batch was offered under, taken here for the same reason the state above is: at this
                // moment the live fog state is the batch's own, and by the time the group closes the game may have
                // bracketed the batch with enable/disable (the sky dome is exactly that case).
                this.currentGroupFog = this.fog.snapshot();
                // BH-09/OPT-10: the clip rectangle the batch was offered under, captured here rather than read at
                // flush time. Reading it live applied the last rectangle of a scissor change to every batch in the
                // group, which is the same "state must reach the group" rule the fog and the state follow.
                int[] liveScissor = this.rasterState.scissorBoxScratch();
                this.currentGroupScissor = liveScissor == null ? null : facet$shareScissor(liveScissor);
                this.currentGroupScissorEnabled = liveScissor != null
                        && this.rasterState.scissorTest();
                // BH-11: the polygon offset the batch was offered under, captured here for the same reason - vanilla
                // brackets the break overlay's draws with enable/disable, so reading it at draw time loses it.
                this.currentGroupPolygonOffsetEnabled = this.rasterState.polygonOffsetCalled()
                        && this.rasterState.polygonOffsetFillEnabled();
                this.currentGroupPolygonOffsetFactor = this.rasterState.polygonOffsetFactor();
                this.currentGroupPolygonOffsetUnits = this.rasterState.polygonOffsetUnits();
                // BH-05: the lighting belongs to the batch that opened the group, so it is read from the state saved
                // two lines above while that state is still the live one. Reading it at close time instead let a later
                // light change shade vertices that had already been accepted.
                // The payload attaches to exactly the layouts that carry a normal (carriesNormal): ITEM, whose
                // family has the lit pipeline, and the four textured-family normal layouts, which have lit
                // variants of their own (BH-29). Every other family reads its fog block at 128..207, the region
                // the lighting payload occupies, so a payload on, say, the sky dome (POSITION, format 7)
                // overwrote its fog selector and drew it unfogged: lighting left on by a mod toast's
                // enableGUIStandardItemLighting (Matter Overdrive's "Recipe Calculation") turned SkyFactory 4's sky
                // into a flat saturated band with a hard edge (legs sf4-intel/sf5-intel, 2026-11-06). Those families
                // evaluate no fixed-function lighting, so dropping the payload there changes nothing else - and
                // the rule's shape is what keeps the two sides in agreement: facet$lightParams returns null
                // unless the batch's own state carries the lighting bit, and pipeline creation selects the lit
                // form on that same bit, so a group carries the payload exactly when its pipeline reads the lit
                // record layout, and never otherwise.
                this.currentGroupLightParams = VulkanImmediateFormats.carriesNormal(formatId)
                        ? this.lighting.facet$lightParams(this.currentGroupState, this.currentGroupModelView) : null;
                // The lighting generation captured with the payload: the enable bit is already in the state key, but a
                // light whose direction or colour changed without a toggle must close the group as well, or the batches
                // after the change are drawn with the payload of the batch before it (BH-05's remaining half).
                this.currentGroupLightGeneration = this.immediateState.lightGeneration();
                // The light-map coordinate belongs to the batch as well, and it is decided here rather than at close
                // for the same reason and one more: this is the only moment at which `worldPassActive` still describes
                // the pass the batch was offered in (see currentGroupLightmapCoords).
                this.currentGroupLightmapCoords = this.owner.facet$lightmapForGroup();
                // Translucency is a state rather than a layout, so the per-format counters cannot see it. This pair can, and it
                // has to be counted here rather than where the flag is read for pipeline selection: at flush time the state
                // belongs to the group being flushed and blending is on for the whole family, which made the first version of
                // this instrument report every acceptance as blended. Here the state is the batch's own.
                // The live state rather than a slot in the captured array: at this moment - the batch being offered - the live
                // state is the batch's own. Reading state[0] here instead reported every batch as blended, which is how the
                // first attempt at this went wrong twice over: once by sampling at flush time and once by guessing the slot.
                if (this.immediateState.blendMixes()) {
                    this.immediateBlendedAccepted++;
                } else {
                    this.immediateOpaqueAccepted++;
                }
                // Position-only and colourless-textured content has no colour in its vertices: the game draws it with
                // whatever colour it had current, so that is read here, at the moment the batch is offered, and
                // carried with the group. Formats 6 and 9 (POSITION_TEX and its normal sibling) need the same tint -
                // they used to drop it, which is what a glColor-tinted sky or water quad would have lost.
                // The alpha is carried too, as the fourth element. The colourless shaders multiplied the texture by
                // the current RGB and hardcoded the fragment alpha to 1.0, so a blended draw in one of these layouts
                // came out opaque: measured on the underwater overlay (ItemRenderer.renderWaterOverlayTexture, a
                // full-screen POSITION_TEX quad drawn with SRC_ALPHA/ONE_MINUS_SRC_ALPHA and
                // GlStateManager.color(f, f, f, 0.5F) where f is the light at the eye - 0 five blocks under water),
                // the whole frame was one colour, pure black, against a dark blue underwater scene under real GL.
                // It is also what the stub's own refusal text said for another draw: "the group colour's alpha is
                // 0.046 ... the position shaders hardcode the fragment alpha to 1.0, so this translucent batch would
                // be drawn opaque". The four elements reach the shaders at offset 96 (the block's spare vec4, which
                // nothing reads today): writing the alpha is only half the fix, the two colourless vertex shaders
                // have to read it.
                if ((formatId == 7 || formatId == 6 || formatId == 9 || formatId == 4) && this.colorMirrorHasValue) {
                    // No GL query: the colour the game last set, from the same state mirror everything else uses.
                    this.textureStats.noteColorMirrorUse();
                    this.currentGroupColor = this.groupColor(this.immediateState.colorRed(),
                            this.immediateState.colorGreen(), this.immediateState.colorBlue(),
                            this.immediateState.colorAlpha());
                } else if (formatId == 7 || formatId == 6 || formatId == 9 || formatId == 4) {
                    // The colour read needs only a four-float scratch: one native buffer reused across groups rather
                    // than an alloc/free pair per group.
                    java.nio.FloatBuffer colour = this.colourScratch;
                    colour.clear();
                    try {
                        org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_CURRENT_COLOR, colour);
                        this.currentGroupColor = this.groupColor(colour.get(0), colour.get(1), colour.get(2),
                                colour.get(3));
                    } catch (RuntimeException | LinkageError error) {
                        // Read-only after the group holds it, so the shared white cannot be corrupted by a later
                        // group that draws it.
                        this.currentGroupColor = WHITE_GROUP_COLOR;
                    }
                } else {
                    this.currentGroupColor = null;
                }
                // The blend factors as they were when this group opened, captured here rather than read from the global
                // observation at draw time: the global value is whatever the most recent blendFunc call anywhere left, and
                // using it gave 0.31% against these factors' 0.21-0.23%. This is the per-group snapshot the audit's S07 asks
                // for, and it lives beside the state key for the same reason the matrices do.
                this.currentGroupBlendSrc = this.immediateStatistics.blendObserved() ? this.observedBlendSrc
                        : org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA;
                this.currentGroupBlendDst = this.immediateStatistics.blendObserved() ? this.observedBlendDst
                        : org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
                if (TARGET_CENSUS_ENABLED) {
                    Long pair = Long.valueOf((((long) this.currentGroupBlendSrc) << 20) | this.currentGroupBlendDst);
                    Integer seen = this.blendPairs.get(pair);
                    this.blendPairs.put(pair, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
                    facet$notePairNameSamplingDraw(boundTexture);
                }
                this.currentGroupTarget = this.targetRegistry.currentIdentity();
                this.currentGroupViewport = this.currentViewportKey;
                // Only a layout that samples a texture carries the affine: the colour- and position-only vertex
                // shaders have no texture coordinate and do not declare the push slots, so recording whatever the
                // mirror last held would put a value in the group's identity that no batch in it can draw with.
                this.currentGroupTexMatrix = affineRelevant ? this.groupChange.facet$textureAffine() : null;
                this.currentGroupTexGen = formatId == VulkanImmediateFormats.POSITION_COLOR_TEXGEN
                        ? this.groupChange.facet$texGenEyeRows(new float[12]) : null;
                if (MERGE_CENSUS && affineRelevant) {
                    this.groupSplitCensus.noteTextureAffine(this.currentGroupTexMatrix);
                }
                // The registry records this group was built against: the fast path asks "is the offer's image
                // still this object" instead of repeating the descriptor lookup the record decides. A re-created
                // texture is a different object, which is the slow path's `descriptor != prepared.descriptor` term.
                // A framebuffer's colour attachment is published over the framebuffer's image before the capture:
                // get() would otherwise create (or keep) an empty mirror for the name, and the group would draw from
                // it even after the prepare published the real image (Xaero's Minimap's see-through rotation pass).
                //
                // The refusal below reads this field rather than asking the registry a second time for the same name:
                // nothing between the two points mutates the table, and the field is assigned unconditionally in this
                // branch, so the answer is the same object. It was one lookup per opened group (~112 a frame) out of
                // the 462-569 the registry serves a frame (leg r35b-memo).
                boolean publishedHere = false;
                boolean unknownIdentityHere = false;
                if (boundTexture != 0
                        && this.presentSwapchain.publishedFrameImages.get(boundTexture) == 0L) {
                    long boundIdentity = facet$framebufferIdentityForColorTexture(boundTexture);
                    if (boundIdentity != Long.MIN_VALUE) {
                        facet$publishFramebufferColorTexture(boundTexture);
                        publishedHere = true;
                    } else if (facet$unknownIdentityMirror(0L, boundIdentity,
                            FramebufferAttachmentTable.current()
                                    .framebufferForColorTexture(boundTexture))) {
                        // The prepare gate in this same offer already gave the adoption its chance to
                        // record this name's framebuffer, and it found nothing: the group will sample
                        // the name's own mirror although the name is a framebuffer's colour attachment.
                        // The fallback stands (see facet$noteUnknownIdentityMirrorFallback), but from
                        // here it is counted and named instead of silent. The published image is the
                        // 0L the enclosing condition just read.
                        unknownIdentityHere = true;
                    }
                }
                // The wrapper this offer already resolved is the answer unless something between that lookup and here
                // could have replaced it: the supply (only when the mirror was incomplete) and the publish above (a
                // table write). Both are named rather than assumed, so the reuse cannot outlive its reason.
                this.currentGroupTextureImage = (wrapperMayHaveMoved || publishedHere)
                        ? this.owner.facet$registry().get(boundTexture)
                        : liveTextureImage;
                if (unknownIdentityHere && this.currentGroupTextureImage != null) {
                    facet$noteUnknownIdentityMirrorFallback(boundTexture, "group-open");
                }
                // The group's own freshness stamp, taken at the same point as its mirror: the fast merge compares this
                // against the live serial instead of refusing on any write anywhere (see the field's javadoc).
                this.currentGroupTextureSerial = boundTexture == 0 ? Long.MIN_VALUE
                        : VulkanTextureRegistry.captureStore().textureUploadSerial(boundTexture, 0);
                // Not registered in the shared texture array: no immediate pipeline reads an array index (the model
                // instance runs register their own textures), so registering every group's texture was a lookup per
                // group for nothing - and it filled the array's fixed capacity with GUI, font and mod tile textures
                // the model runs then could not get slots beside.
                this.currentGroupTextureIndex = -1;
                this.currentGroupLightmapImage = this.lightmapTexture;
            }
            // Stage 12 marks the end of the block that prepares the batch and opens its group.
            facet$offerStage(12);
            // Only a layout that samples a texture needs its bound name to have a mirror. Asked without that, this
            // refused every POSITION and POSITION_NORMAL batch that happened to be offered while a stale texture was
            // bound - measured on leg gv-vset-r30-site2, where the Sodium-style tooltip's own box (stride 12, four
            // vertices, POSITION) was refused with "the bound texture could not be mirrored" although it samples
            // nothing, and the option description therefore had no backdrop while its text (the font's own path)
            // drew normally.
            if (VulkanImmediateFormats.samplesTexture(formatId) && this.currentGroupTextureImage == null) {
                this.immediateLastRefusal = "the bound texture could not be mirrored";
                this.textureStats.noteTextureRefusalBeforeAccept();
                this.immediateStatistics.noteRefusedBeforeAppend();
                // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
                // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
                facet$flushBeforeRefusal();
                return false;
            }
            }
            if (BATCH_TIMINGS && acceptPreflightStart != 0L) {
                long now = System.nanoTime();
                this.acceptPreflightNanos += now - acceptPreflightStart;
                acceptPreflightStart = now;
            }
            facet$offerStage(13);
        if (formatId == 5 && !fastMerged && !canBuildDescriptor(boundTexture)) {
                // The particle family is the one that dropped: every post-accept drop counted so far is format 5, which is
                // the family whose descriptor needs the lightmap. Building it here, once, turns that drop into an ordinary
                // refusal - before acceptance, where GL still owns the draw. The descriptor depends on the textures rather
                // than on the pipeline's state key, so one pipeline is enough to ask the question.
                // The descriptor gate names what it was missing; overwriting it here is what kept 751 format-5
                // refusals per run reading as one unexplained sentence.
                if (this.immediateLastRefusal == null || this.immediateLastRefusal.isEmpty()) {
                    this.immediateLastRefusal = "the particle descriptor could not be built for this lightmap";
                }
                this.immediateStatistics.noteParticleDescriptorRefusals();
                this.immediateStatistics.noteRefusedBeforeAppend();
                // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
                // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
                facet$flushBeforeRefusal();
                return false;
            }

            long appendStart = BATCH_TIMINGS ? System.nanoTime() : 0;
            long appendCpuStart = BATCH_TIMINGS ? threadCpuNanos() : -1L;
            // A pre-transformed group bakes the live modelView into this batch's positions on append: the GUI matrices
            // that would have split the group are applied exactly here instead of being carried in its key.
            // The reuse census covers both families: it hashes the source block before either append, because the
            // question it answers (how much of this work repeats frame to frame) is about the offers, not about which
            // of the two append paths they take.
            org.soutalab.facet.vulkan.FramePassTimings.begin("offAppend");
            if (MERGE_CENSUS && retained == null) {
                // The open group's screen rectangle, the union of every batch it took (fast merge or not): what an
                // A-B-A opening has to stay clear of to be merged back into A without changing the picture.
                facet$censusBatchRect(vertexAddress, vertexStride, vertexCount, this.censusBatchRect);
                facet$rectUnion(this.censusCurrentGroupRect, this.censusBatchRect);
            }
            if (BATCH_REUSE_CENSUS) {
                // The census hashes the captured values, so it needs them materialised even on a fast merge.
                facet$materializeOfferState();
                facet$noteBatchReuse(vertexAddress, vertexCount, vertexStride, formatId, drawMode, state);
            }
            if (LineStreamDump.enabled() && formatId == VulkanImmediateFormats.POSITION_COLOR
                    && VulkanImmediateDrawer.isLineMode(drawMode)
                    && vertexCount <= LineStreamDump.MAX_VERTICES) {
                // The dump reads the captured values and the offered vertices themselves, so it needs the
                // state materialised even on a fast merge (the reuse census above, same reason) - and it
                // reads the source block here, at the last point where it is still the stream as offered,
                // before either append path copies it or bakes the model view into it.
                facet$materializeOfferState();
                LineStreamDump.noteLineBatch(drawMode, vertexCount, vertexStride, vertexAddress,
                        "depthTest=" + state[3] + " depthWrite=" + state[4] + " depthFunc=" + state[7]
                                + " blend=" + state[0]
                                + " alphaRef=" + Float.intBitsToFloat(state[6])
                                + " polyOff=" + (this.currentGroupPolygonOffsetEnabled ? 1 : 0)
                                + " polyFactor=" + this.currentGroupPolygonOffsetFactor
                                + " polyUnits=" + this.currentGroupPolygonOffsetUnits
                                + " preTx=" + (this.currentGroupPreTransformed ? 1 : 0));
            }
            boolean appended = retained != null || (this.currentGroupPreTransformed
                    ? (facet$isAffineIdentity(this.glModelView)
                            // An identity model view bakes nothing: the plain copy is the same bytes and skips the
                            // per-vertex matrix multiply (measured as 2.9% of client-thread CPU with the bake on).
                            ? facet$appendImmediate(this.currentImmediateMesh, vertexAddress, vertexStride,
                                    vertexCount, drawMode, null, batchAlphaOffset)
                            : facet$appendImmediate(this.currentImmediateMesh, vertexAddress, vertexStride,
                                    vertexCount, drawMode, this.glModelView, batchAlphaOffset))
                    : facet$appendImmediate(this.currentImmediateMesh, vertexAddress, vertexStride,
                            vertexCount, drawMode, null, batchAlphaOffset));
            long appendCpuEnd = BATCH_TIMINGS ? threadCpuNanos() : -1L;
            if (BATCH_TIMINGS) this.immediateStatistics.addAppendNanos(System.nanoTime() - appendStart);
            if (appendCpuStart >= 0 && appendCpuEnd >= 0) this.appendCpuNanos += appendCpuEnd - appendCpuStart;
            org.soutalab.facet.vulkan.FramePassTimings.end("offAppend");
            this.immediateStatistics.noteAppendCount();
            if (!appended) {
                this.immediateLastRefusal = "the pending batch buffer refused the vertices";
                // S10 is a GL-fallback rule: under GL-less the refused batch is drawn by nobody, so there is
                // nothing to order against. The helper keeps the flush for the switch that does hand it to GL.
                facet$flushBeforeRefusal();
                return false;
            }
            if (this.currentGroupPreTransformed) {
                this.immediateStatistics.notePreTransformedBatches();
                this.immediateStatistics.addPreTransformedVertices(vertexCount);
            }
            if (this.selectionMatrixDump != null && retained == null && !this.currentGroupPreTransformed
                    && this.targetRegistry.currentIsMain()
                    && facet$lineNoDepthTarget(formatId, drawMode, vertexCount)) {
                this.selectionMatrixDump.noteAccepted(this.frame.frameId, this.currentImmediateMesh, vertexAddress);
            }
            this.currentGroupUsed = true;
            this.currentGroupBatches++;
            if (!this.currentGroupIndexFlushExempt) {
                this.pendingImmediateIndices += expandedIndices;
            }
            if (retained != null) {
                // A retained mesh is immutable and may be used by many queued draws. Seal this draw now so a later
                // transient batch can never append into it; ordering/state capture still use the shared queue.
                closeCurrentImmediateGroup();
            }

            this.immediateStatistics.noteImmediateTaken();

            if (!this.targetRegistry.currentIsMain()) {
                // Offered for another framebuffer and accepted: the number that says whether these batches are taken at all,
                // since the queue never sees a non-main group afterwards (audit A10).
                this.acceptedForOtherTargets++;
                if (this.targetRegistry.currentIdentity() != 0L) {
                    this.lastDrawnOffTargetIdentity = this.targetRegistry.currentIdentity();
                    this.lastDrawnOffTargetFrame = this.frame.frameId;
                    this.lastDrawnOffTargetPresent = facet$frameSerial();
                }
            }

            facet$offerStage(14);
            if (formatId >= 0 && formatId < this.acceptedByFormat.length) {

                this.acceptedByFormat[formatId]++;

            }
            this.immediateStatistics.noteFrameAccepted();
            if (IMMEDIATE_WINDOWS_ENABLED && this.pendingImmediateIndices >= IMMEDIATE_FLUSH_INDICES) {
                // The window flush is recorded *inside* the accept call, so `immediateSubmitNanos` - the number the
                // plan read as "the accept path is 0.77 ms a frame" - contains it. The flush is already measured on
                // its own (`flush`, `winRecord`), so counting it here as well made the accept path look like the
                // frame's largest item when a third of it was the window it triggered. This bracket is the split:
                // acceptSpanSummary's flushMs is the part of the accept average that belongs to the flush.
                // Item 312 P0: this size-triggered window drains the same queue, so a gui window that
                // fires here is paired for the flush fit too; without it, a HUD large enough to trip
                // the threshold would drain unsampled and the fit would see only the small windows.
                // Same identification as the ordering flush: the groups it drains carry the stamp.
                // The busy case is excluded for the same reason the ordering flush returns early on
                // it: flushImmediateWindow no-ops while a window is already recording, so the pending
                // groups are not this call's to pair.
                int hudP0WindowGroups = HUD_P0_FRAMES > 0 && !this.immediateWindowBusy
                        ? this.immediateGroups.size() : 0;
                long hudP0WindowStartedNanos = hudP0WindowGroups > 0
                        && HudP0Census.guiClosedGroups(this.immediateGroups) > 0 ? System.nanoTime() : 0L;
                long acceptFlushStart = BATCH_TIMINGS ? System.nanoTime() : 0L;
                // The flight-c4 census (flight-c3-desk section 4): this firing is a size trip, counted
                // with the pending count it crossed at, and when the acceptance that tripped it is a
                // retained one the flush it forces is timed under the acceptance's own bracket, so
                // cloudAccept can be split into the acceptance and the window it tripped. The trip is
                // counted either way; the bracket wraps only the retained case, and it closes in the
                // finally below so a flush that threw still closes it.
                FramePassTimings.noteSizeFlushTrip(retained != null, this.pendingImmediateIndices);
                this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_SIZE;
                boolean retainedTrip = retained != null;
                if (retainedTrip) FramePassTimings.begin("acceptFlushRetained");
                try {
                    FramePassTimings.begin("flush");
                    try { facet$flushImmediateWindowForCause(GlDrawWindowCensus.CAUSE_SIZE); }
                    finally { FramePassTimings.end("flush"); }
                }
                catch (RuntimeException | LinkageError error) {
                    // Bounded, not latched (task-60). This catch used to call noteStalled(), which stops the renderer
                    // for the rest of the session: measured on the loading screen's font path at frame 0, where the
                    // latch then refused 678 of 723 draws and every later composite. A latch is only right for a
                    // device that has genuinely stopped - and that path is the wait timeout, which still latches. A
                    // window flush that throws is bounded to the window it belongs to: its batches are dropped and
                    // counted, the frame is abandoned, and the next frame tries again.
                    this.targetStatistics.noteWindowFlushFailures();
                    this.lastWindowFlushFailure = describeWithOrigin(error);
                    this.targetStatistics.setWindowFlushFailureFrame(this.frame.frameId);
                    // Retained, not dropped. The frame is abandoned, so a group whose recording already sits in the
                    // abandoned command buffer has to be recorded again - and the abort branch's own contract is the
                    // pattern: take the recording's counters back off, add its indices back, and put it at the front of
                    // the queue. The unrecorded remainder never left the queue and stays where it is. Clearing the
                    // whole queue here is what erased the window's entity and held-item batches; the drop was counted,
                    // but the per-format histogram has no loss column, so it read as "accepted and never drawn".
                    for (ImmediateGroup group : this.frame.recordedImmediateGroups) {
                        int batches = group.batches;
                        // An exempt group (flight A1) was never counted at accept, so putting it back must not
                        // put its indices in either - the re-add restores the pre-record count, nothing more.
                        if (!group.indexFlushExempt) {
                            this.pendingImmediateIndices += group.mesh.indexCount();
                        }
                        this.immediateStatistics.addImmediateRecordedBatches(-(batches));
                        if (group.target != this.targetRegistry.mainIdentity()) this.offTargetRecordedBatches -= batches;
                    }
                    this.groupQueueMutation++;
                    this.immediateGroups.addAll(0, this.frame.recordedImmediateGroups);
                    this.frame.recordedImmediateGroups.clear();
                    int retainedBatches = 0;
                    for (ImmediateGroup group : this.immediateGroups) {
                        retainedBatches += group.batches;
                    }
                    this.targetStatistics.addWindowFlushRetainedBatches(retainedBatches);
                    // The frame is left open by the failure, and the semaphores it would wait on are never consumed;
                    // abandoning it keeps the next beginFrame() from reporting an open frame instead of the failure.
// An abandoned frame is not "the frame is still recording": the flag must not route the
// next beginCommands into the buffer whose recording the abandon just discards.
this.frame.frameBufferOpen = false;
                    this.frameTarget.abandonFrame("immediate window submit failure");
                    // The abandoned frame's pack seat closes with it (D7 seat ruling:
                    // endNativeFrame on every exit path, abandon included).
                    org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                        org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.ABANDON);
                    // The Lane 3 frame publication closes with it (same all-exit discipline).
                    DirectGlFrameBridge.unbindFrame();
                    this.reports.record("window flush failed at frame " + this.frame.frameId + " (" + this.lastWindowFlushFailure
                            + "); retained " + retainedBatches + " accepted batches, none dropped, the next frame retries"
                            + " (windowFlushFailures=" + this.targetStatistics.windowFlushFailures() + ")");
                }
                finally {
                    // Counted on both paths: a flush that threw still spent the time, and leaving it out would make
                    // the accept average look cheaper exactly on the legs where the flush is expensive.
                    if (acceptFlushStart != 0L) this.acceptFlushNanos += System.nanoTime() - acceptFlushStart;
                    // The retained trip's bracket closes on both paths too, for the same reason.
                    if (retainedTrip) FramePassTimings.end("acceptFlushRetained");
                    // The fit pair follows the same rule: the ordering flush's note is in its finally
                    // too, so a window that threw is paired at both recording points or at neither.
                    if (hudP0WindowStartedNanos != 0L) {
                        this.hudP0FlushFit.note(hudP0WindowGroups, System.nanoTime() - hudP0WindowStartedNanos);
                    }
                }
            }
            if (this.immediateStatistics.immediateBatchesOffered() % 500 == 0 && VulkanDiagnostics.enabled()) {
                StringBuilder histogram = new StringBuilder("immediate formats offered/accepted:");
                for (int id = 0; id < this.immediateOfferedByFormat.length; id++) {
                    if (this.immediateOfferedByFormat[id] > 0) {
                        histogram.append(" id").append(id).append('=').append(this.immediateOfferedByFormat[id]).append('/')
                                .append(this.immediateAcceptedByFormat[id]);
                    }
                }
                this.reports.record(histogram.toString());
                System.out.println("facet " + histogram);
            }
            if (this.immediateStatistics.immediateTaken() == 500) {
                // One-shot snapshot of what happens to accepted batches: a batch counts as accepted only when GL's own
                // draw was cancelled, so anything accepted and not drawn is lost geometry.
                this.reports.record("immediate flush snapshot at 500 accepted: flushes=" + this.immediateStatistics.immediateGroupsFlushed()
                        + " drawn=" + this.immediateStatistics.immediateGroupsDrawn() + " discarded=" + this.immediateStatistics.immediateGroupsDiscarded()
                        + " keptForOtherTargets=" + this.immediateStatistics.immediateGroupsKeptForOtherTargets()
                        + " noPipeline=" + this.immediateFlushNoPipeline
                        + " lastError=" + this.immediateLastFlushError);
            }
            if (formatId >= 0 && formatId < this.immediateAcceptedByFormat.length) {
                this.immediateAcceptedByFormat[formatId]++;
                if (!this.targetRegistry.currentIsMain()) {
                    // Accepted for a framebuffer that is not the main one: this is the count that means the content is being
                    // drawn by Vulkan into one of the game's own targets, as opposed to merely offered to it.
                    this.targetStatistics.noteOffTargetAccepted();
                }
                // Printed incrementally rather than only in the end-of-run report, because a run that times out has no report and
                // still has evidence: the arrival census proved that on a partial Intel run carrying 674,500 uploads. The
                // acceptance side needed the same treatment - a count that only exists at the end cannot answer "was this taken"
                // for a run that never reached the end.
                this.immediateAcceptedTotal++;
                // Gated: one line per 500 accepted batches is a per-second line on the operator's own session, and it
                // is a synchronous stdout write on the render thread. The same numbers are in the report.
                if (this.immediateAcceptedTotal % 500 == 0 && VulkanDiagnostics.enabled()) {
                    StringBuilder accepted = new StringBuilder();
                    for (int i = 0; i < this.immediateAcceptedByFormat.length; i++) {
                        accepted.append(i).append(':').append(this.immediateAcceptedByFormat[i]).append(' ');
                    }
                    System.out.println("[Facet] FACET_ACCEPTED total=" + this.immediateAcceptedTotal
                            + " byFormat=[" + accepted.toString().trim() + "]"
                            + " blendingFactorsMix=" + this.immediateBlendedAccepted
                            + " blendingOff=" + this.immediateOpaqueAccepted);
                }
            }
            this.immediateLastRefusal = "none";
            return true;
        } catch (RuntimeException | LinkageError error) {
            this.immediateLastRefusal = "copy failed: " + describe(error);
            this.reports.record("immediate batch refused: " + describe(error));
            // Order (S10): what is already accepted is drawn before this batch goes to GL.
            facet$noteFlushSite(1);
            this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_BATCH_SUBMIT);
            return false;
        }
    }

    void facet$recordCustomProgramRefusal(int boundProgram, int formatId, int boundTexture) {
        if (formatId == 8 && !this.entityProgramLogged) {
            this.entityProgramLogged = true;
            System.out.println("[Facet] FACET_ENTITY_REFUSED program=" + boundProgram
                    + " texture=" + boundTexture);
            StackTraceElement[] entityStack = new Throwable().getStackTrace();
            StringBuilder entityFrames = new StringBuilder();
            for (int i = 1; i < Math.min(entityStack.length, 10); i++) {
                entityFrames.append(" <- ").append(entityStack[i].getClassName()).append('.')
                        .append(entityStack[i].getMethodName()).append(':').append(entityStack[i].getLineNumber());
            }
            System.out.println("[Facet] FACET_ENTITY_REFUSED_SITE" + entityFrames);
        }
        String programKey = boundProgram + "/fmt" + formatId;
        Integer seenCount = this.shaderProgramRefusedIds.get(programKey);
        this.shaderProgramRefusedIds.put(programKey,
                Integer.valueOf(seenCount == null ? 1 : seenCount.intValue() + 1));
        this.shaderProgramRefusedPrograms.put(boundProgram,
                this.shaderProgramRefusedPrograms.get(boundProgram) + 1);
        if (seenCount == null) {
            System.out.println("[Facet] FACET_SHADER_PROGRAM_REFUSED program=" + boundProgram
                    + " format=" + formatId
                    + " (first batch refused with this program bound)");
            StackTraceElement[] stack = new Throwable().getStackTrace();
            StringBuilder frames = new StringBuilder();
            for (int i = 1; i < Math.min(stack.length, 9); i++) {
                frames.append(" <- ").append(stack[i].getClassName()).append('.')
                        .append(stack[i].getMethodName()).append(':').append(stack[i].getLineNumber());
            }
            System.out.println("[Facet] FACET_SHADER_PROGRAM_REFUSED_SITE" + frames);
        }
        this.immediateLastRefusal = "no shader program could be prepared for this batch";
        this.lastRefusalCustomProgram = true;
        this.immediateStatistics.noteShaderProgramRefusals();
        this.immediateStatistics.noteRefusedBeforeAppend();
    }


    /**
     * Discards every queued group and returns its instance to the pool.
     * <p>
     * Only the sites where the group leaves every list at once belong here: a clear that follows an
     * {@code addAll(immediateGroups)} into the retired list is a reference move, not a death, and recycling there
     * would hand a still-live group back to the freelist.
     * <p>
     * The mesh is freed here, before the recycle, and that is load-bearing rather than tidy: a queued
     * group was never submitted, so nothing on the GPU can still name its bytes (the same reasoning the
     * stale-stamp retire path states), and {@link ImmediateGroup#recycle} only returns the group object -
     * it does not release the mesh. Discarding without this free leaked every dropped group's ring hold
     * (and arena pending count) for the rest of the process: one unflushed-target drop, ordering-flush
     * failure or stall drop on a slot raised that slot's hold floor permanently, its ring reset deferred
     * forever and the slot pinned at capacity - the permanent-pin seat the ring records separation
     * measured. Borrowed meshes are their lender's and are never freed here, exactly as the retire drain
     * rules them.
     */
    void facet$discardImmediateGroups() {
        // A main clear the queue is carrying rides one of these groups; hand it back before the group goes,
        // or the discard takes the frame's clear with it (see facet$rescueCarriedMainClearsFromDrop).
        facet$rescueCarriedMainClearsFromDrop();
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.mesh != null && (group.stamp == null || !group.stamp.meshBorrowed)) {
                group.mesh.delete();
            }
            ImmediateGroup.recycle(group);
        }
        this.groupQueueMutation++;
            this.immediateGroups.clear();
    }

    /**
     * The Lane 2 half of the pack window (Q-B ruling, OPUS-PACK-RUNTIME-RULING-2026-11-29):
     * while the window is open, queued groups aimed at the frame's main target are the
     * game's own world draws, and drawing them would overdraw the final output the pack
     * just recorded into the same images - so they are discarded here, at the flush
     * funnels every queued group must pass, and counted twice over: in the frame's
     * {@code packWindowSuppressed} census (the ruling's suppression count) and in the
     * post-accept drop census every other counted drop in this class reports through,
     * so the loss gate sees them like any other named loss. Off-target groups are not
     * the world the pack replaced and pass untouched. The discard itself follows
     * {@link #facet$discardImmediateGroups}' discipline per group (carried main
     * clears rescued back to pending first, meshes freed, groups recycled): a queued
     * group was never submitted, so nothing on the GPU can still name its bytes.
     * Outside the window this is one boolean read and returns.
     */
    // -- the Lane 2 capture (Sol ruling) --------------------------------------------
    // While the frame coordinator's capture zone is open, this recorder is the
    // capture's Lane 2 seat: batches are registered at submit (below), and the two
    // flush funnels hold their queued main-target groups behind a watermark marker
    // in the coordinator's ordered hold queue instead of drawing them.

    /** Native model-list draws refused during a capture (the caller fell back). */
    long lane2ModelDrawRefusals;

    long lane2ReplayMisses() {
        return this.packCaptureBridge.lane2ReplayMisses;
    }

    long lane2ModelDrawRefusals() {
        return this.lane2ModelDrawRefusals;
    }

    /**
     * Brings the mirrored GL matrices ({@code glModelView} / {@code glProjection})
     * current when a matrix operation has marked them dirty, reading them from
     * OpenGL at the moment of the call. The accept path calls this at its matrix
     * seat; the Lane 2 capture calls it first (diagnosis T1-1 (1a)), because the
     * capture sits ahead of that seat in {@code submitGeometryBatch} and a batch
     * submitted right after a matrix change was captured under the previous
     * batch's transform. Consuming the flag here is sound for the same reason:
     * the refreshed values are the ones GL holds at this submission, and no
     * matrix change can intervene between the capture and the accept seat
     * without marking the flag again.
     */
    private void facet$refreshMatricesIfDirty() {
        this.packCaptureBridge.facet$refreshMatricesIfDirty();
    }

    /**
     * Whether the frame's open capture is inside the shadow supply sweep
     * (R-176 ruling): the sweep drives renderers the game's own pass culled, and
     * while it runs, this backend's seats treat every offered batch as the
     * sweep's own - registered shadow-only, never prepared, never drawn, never
     * held. With no capture open, or outside the sweep's bracket, this is false
     * and every seat behaves exactly as before the ruling.
     */
    private boolean facet$shadowSupplySweepActive() {
        org.soutalab.facet.vulkan.pack.Lane2CaptureSession session = this.frame.captureSession();
        return session != null && session.shadowSupplySweepActive();
    }

    private void facet$captureLane2Input(int formatId, long vertexAddress,
                                           int vertexCount, int drawMode) {
        this.packCaptureBridge.facet$captureLane2Input(formatId, vertexAddress, vertexCount, drawMode);
    }

    /**
     * The funnel hold: while a capture is open and the current target is the main
     * target, registers a Lane 2 marker carrying the current main-group watermark
     * and reports the queued main groups held. The settle drops them (pack success)
     * or flushes up to the watermark in order (failure). Returns false when nothing
     * is held, so the caller's flush proceeds - for side targets exactly as without
     * a capture, since a flush never draws another target's groups.
     */
    private boolean facet$holdForCapture() {
        if (facet$shadowSupplySweepActive()) {
            // Inside the shadow supply sweep (R-176 ruling) there is nothing to
            // hold: the sweep's own draws never enter this queue (the submit seat
            // short-circuits them into the capture), so no marker may name them,
            // and the capture's own queued main groups stay exactly as they are
            // for the next ordinary hold after the sweep ends - the watermarks
            // are cumulative over the queue, and the settle's success drop takes
            // the queue whole, so an unmarked group cannot be stranded by this
            // return. Returning true keeps the caller's flush from drawing the
            // capture's inputs mid-pass.
            return true;
        }
        if (!this.frame.captureActive() || !this.targetRegistry.currentIsMain()) {
            return false;
        }
        long main = this.targetRegistry.mainIdentity();
        int watermark = 0;
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.target == 0L || group.target == main) {
                watermark++;
            }
        }
        if (watermark == 0) {
            return false;
        }
        final int mark = watermark;
        this.frame.holdEntry(new FrameCoordinator.HeldEntry() {
            @Override
            public FrameCoordinator.HeldKind kind() {
                return FrameCoordinator.HeldKind.LANE2;
            }

            @Override
            public void onPackSuccess() {
                // Dropped by the settle's own group drop, not here: the queue is
                // dropped once, whole, after every marker has run.
            }

            @Override
            public void onPackFailure() {
                facet$flushCapturedUpTo(mark);
            }
        });
        return true;
    }

    void facet$flushCapturedUpTo(int watermark) {
        this.packCaptureBridge.facet$flushCapturedUpTo(watermark);
    }

    /** The settle-success drop of the captured frame's queued main groups. */
    void facet$dropCapturedMainGroups() {
        facet$dropMainGroupsNow();
    }

    void facet$dropPackWindowMainGroups() {
        if (!this.frame.packWindowOpen() || this.immediateGroups.isEmpty()) {
            return;
        }
        facet$dropMainGroupsNow();
    }

    private void facet$dropMainGroupsNow() {
        if (this.immediateGroups.isEmpty()) {
            return;
        }
        long main = this.targetRegistry.mainIdentity();
        boolean anyMain = false;
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.target == 0L || group.target == main) {
                anyMain = true;
                break;
            }
        }
        if (!anyMain) {
            return;
        }
        facet$rescueCarriedMainClearsFromDrop();
        int droppedBatches = 0;
        java.util.Iterator<ImmediateGroup> it = this.immediateGroups.iterator();
        while (it.hasNext()) {
            ImmediateGroup group = it.next();
            if (group.target != 0L && group.target != main) {
                continue;
            }
            it.remove();
            droppedBatches += group.batches;
            if (group.formatId >= 0 && group.formatId < this.postAcceptDroppedByFormat.length) {
                this.postAcceptDroppedByFormat[group.formatId] += group.batches;
            }
            if (group.mesh != null && (group.stamp == null || !group.stamp.meshBorrowed)) {
                group.mesh.delete();
            }
            ImmediateGroup.recycle(group);
        }
        this.groupQueueMutation++;
        this.frame.notePackSuppressedLane2(droppedBatches);
        this.immediateStatistics.addPostAcceptDroppedGroups(droppedBatches);
    }


    /**
     * Frees the meshes of retired groups whose submissions the sequence watermark has covered.
     * <p>
     * Groups are tagged at retire time with the newest submission that can still name their arena bytes - the
     * submission that drew them, or 0 for a group that never reached the queue. A completion releases exactly the
     * groups its watermark covers: that is the shape that lets a slot be confirmed while a later submission is
     * still in flight without freeing the later one's geometry out from under it.
     */
    void releaseRetiredImmediateGroups() {
        if (this.frame.retiredImmediateGroups.isEmpty()) {
            return;
        }
        // Swap-remove rather than the iterator's remove(): iterator.remove() on an ArrayList shifts the whole tail
        // one slot per call, so draining N retired groups was O(N^2) element moves. A retire's place in this list is
        // positional noise - the watermark, not the order, decides who is released - so moving the tail into the hole
        // and re-reading the same index is correct and O(1) a removal.
        java.util.List<ImmediateGroup> retired = this.frame.retiredImmediateGroups;
        long completed = this.frame.scheduler.completedSubmitSequence();
        // Called once per confirmed submission, and the list holds every group still in flight: a scan that found
        // nothing releasable finds nothing again until the watermark moves or a group is added (a group's sequence is
        // set before it enters the list and never changes while it is there).
        if (completed == this.retiredScanCompleted && retired.size() == this.retiredScanSize) {
            return;
        }
        for (int i = 0; i < retired.size(); ) {
            ImmediateGroup group = retired.get(i);
            if (group.retireSequence > completed) {
                // Its submission is still in flight; the mesh stays until the watermark covers it.
                i++;
                continue;
            }
            this.immediateStatistics.addImmediateCompletedBatches(group.batches);
            if (group.target != this.targetRegistry.mainIdentity()) this.offTargetCompletedBatches += group.batches;
            if (group.stamp == null || !group.stamp.meshBorrowed) {
                // Borrowed meshes remain owned by their lender; owned meshes may retire on the watermark.
                group.mesh.delete();
            }
            ImmediateGroup tail = retired.remove(retired.size() - 1);
            if (i < retired.size()) {
                retired.set(i, tail);
            }
            // Recycle only after the group has left the retired list, preserving swap-remove O(1) compaction.
            ImmediateGroup.recycle(group);
        }
        this.retiredScanCompleted = completed;
        this.retiredScanSize = retired.size();
    }


    long retiredScanCompleted = Long.MIN_VALUE;

    int retiredScanSize = -1;


    /**
     * The captured drawing state of a group as one bracketed field, for {@code FACET_GROUP_BOUNDS}.
     * <p>
     * The array is {@code facet$captureState}'s own layout - {@code {blend, srcFactor, dstFactor, depthTest,
     * depthWrite, cull, alphaReference, depthFunc, lighting}} - and it is printed here because the NDC bounds next to
     * it cannot tell "the geometry is not where the panel is" from "the geometry is exactly where the panel is and the
     * depth test rejected it". The second needs the state, and the state was not in any per-group line.
     */
    static String stateText(int[] state) {
        if (state == null || state.length < 8) {
            return "[none]";
        }
        return "[blend=" + state[0] + " src=" + state[1] + " dst=" + state[2]
                // The appended slots, named here because these five numbers are what BH-07/BH-10/BH-03 moved: a reader
                // of a group line has to be able to see the alpha pair beside the RGB pair, the write mask, and the
                // comparison the batch was captured with.
                + (state.length > 14 ? " srcA=" + state[9] + " dstA=" + state[10]
                        + " mask=0x" + Integer.toHexString(state[11]) + " eq=" + state[12] + "/" + state[13]
                        + " alphaFunc=" + state[14] : " (pre-BH-07 array)")
                + " depthTest=" + state[3] + " depthWrite=" + state[4] + " cull=" + VulkanCullState.describe(state[5])
                + "(" + state[5] + ")"
                + " alphaRef=" + Float.intBitsToFloat(state[6]) + " depthFunc=" + state[7]
                // The other copy of the same facts, and the trap in reading it. The mirror is fed at the head of
                // every hooked GlStateManager call; the GL enable record behind glIsEnabled is fed by whatever
                // glEnable/glDisable the game issues, including any that does not go through GlStateManager at all.
                // **The two halves are read at different instants**: the state fields are the group's captured copy,
                // taken when its first batch was offered, while glBlend/glDepthTest are read here, when the group is
                // closed - which can be a later batch and even a later frame. A line whose halves disagree therefore
                // says "the state moved between the offer and the close" at least as often as it says "the mirror is
                // wrong", and only a comparison taken at the offer itself can tell those apart. Measured the hard way:
                // 146 groups printed `blend=0 ... glBlend=on`, which looked like a broken mirror; a reconcile that
                // compared the two *at the offer* found the blend bit already agreeing and left every GUI pixel
                // unchanged, so the reading was an artefact of the instrument, not a defect.
                + " glBlend=" + glEnabled(org.lwjgl.opengl.GL11.GL_BLEND)
                + " glDepthTest=" + glEnabled(org.lwjgl.opengl.GL11.GL_DEPTH_TEST)
                + " (gl* read at close, the state fields at the offer)" + "]";
    }


    /** The GL enable record's answer for one capability, or {@code ?} when the query itself is unavailable. */
    static String glEnabled(int capability) {
        try {
            return org.lwjgl.opengl.GL11.glIsEnabled(capability) ? "on" : "off";
        } catch (RuntimeException | LinkageError error) {
            return "?";
        }
    }


    /**
     * {@return whether the live modelView is a translate/scale/flip}, i.e. every off-axis element is exactly zero and
     * the matrix is affine. That is the matrix shape GUI and 2-D draws build. For it the CPU's single-precision
     * product {@code sx*x + tx} is bit-identical to the shader's full product, because the dropped terms are exact
     * zeroes - which is the only shape the transformed append may bake. A rotated matrix is not refused
     * anywhere: it simply stays on the matrix-keyed group rule.
     */
    boolean facet$axisAlignedModelView() {
        float[] m = this.glModelView;
        return m[1] == 0.0f && m[2] == 0.0f && m[3] == 0.0f
                && m[4] == 0.0f && m[6] == 0.0f && m[7] == 0.0f
                && m[8] == 0.0f && m[9] == 0.0f && m[11] == 0.0f
                && m[15] == 1.0f;
    }


    /**
     * {@return whether this batch may join or open a pre-transformed group} - the OPT-18b half of the matrix question.
     * <p>
     * Pre-transforming bakes each batch's modelView into its positions on append, which is legal exactly where the
     * transform cannot change anything the draw depends on: the normal-bearing formats would also need the
     * inverse-transpose (so ids 3, 4, 8, 9 and the composite layout stay out), lit batches compute view-space
     * lighting from the stored matrix (state slot 8), and fogged batches compute view-space distances. Outside those
     * cases the only requirement is the exact-product shape {@link #facet$axisAlignedModelView} checks.
     */
    boolean facet$preTransformable(int formatId, int[] state) {
        switch (formatId) {
            case 1:  // POSITION_TEX_LMAP_COLOR - lightmap is a per-vertex coordinate, unaffected by the modelView
            case 2:  // POSITION_TEX_COLOR
            case 5:  // particle layout - fog on in-world, so the world case filters itself below
            case 6:  // POSITION_TEX - the HUD's dominant layout
            case 7:  // POSITION
                break;
            default:
                return false;
        }
        if (state.length > 8 && state[8] != 0) {
            return false;
        }
        if (this.fog.enabled) {
            return false;
        }
        if (facet$axisAlignedModelView()) {
            return true;
        }
        // The textured family's vertex shader applies the projection only (immediate_tex_color.vert ends with
        // gl_Position = u_ProjectionMatrix * a_Position and its push block carries the texture matrix, not the model
        // view), so a rotated model view reaches the GPU only if it is baked here. The bake now applies the whole 3x3,
        // which is what makes that legal: the title screen's panorama is sixty-four tiles, each rotated and offset, and
        // without this every one of its 384 quads landed on the same place and the alpha stack converged to a single
        // sharp photograph instead of a blur. Formats 1, 2 and 6 are the layouts drawn through that family.
        // Only for batches drawn into a viewport narrower than the target - which is exactly the title screen's panorama:
        // GuiMainMenu draws its cube faces at a 256x256 viewport and copies that rectangle. The discriminator is the
        // viewport rather than "inside a world pass", because the world's own immediate batches are offered outside the
        // world pass brackets and so the pass gate never fired for them: every jar measured with that gate (final2,
        // final3, final4, final5) stayed at 2.02-2.20 ms p50 against 1.558 ms for the same code without the affine bath,
        // i.e. the slow path was still being taken. worldPassActive is also not the property that separates them.
        if (NO_AFFINE_BAKE) {
            return false;
        }
        boolean narrowerViewport = this.liveViewportWidth < this.targetWidth
                || this.liveViewportHeight < this.targetHeight;
        // The HUD too: GL computes P * (MV * v), and the axis-aligned HUD batches beside a rotated one are baked in that
        // order. A rotated batch left to the shader got (P * MV) * v instead, whose depth differs in the last bits - and
        // a minimap that clips with a depth mask and then draws its rotated player arrow with LEQUAL at the mask's own
        // depth (Xaero's Minimap) lost the arrow to that rounding. HUD batches are few and small, so the bake is cheap.
        if (!narrowerViewport && !FramePassTimings.guiSectionActive()) {
            return false;
        }
        boolean affine = this.glModelView[3] == 0.0f && this.glModelView[7] == 0.0f
                && this.glModelView[11] == 0.0f && this.glModelView[15] == 1.0f;
        return affine && (formatId == 1 || formatId == 2 || formatId == 6);
    }


    /**
     * Whether the open group's texture has been written since its mirror was taken - the fast merge's freshness term.
     * <p>
     * The global write epoch answers this for the whole process, and it is the cheap gate: when it has not moved, no
     * texture anywhere was written and the answer is yes without a lookup. When it has moved, the question is still
     * about one texture, and the group's own serial is the fact that decides it. The old form refused the merge on any
     * write anywhere, which in a world scene is every frame - water, lava, fire and every animated mob re-upload
     * something - so the merge was lost to writes the group does not sample.
     * <p>
     * A group with no texture ({@code boundTexture == 0}) has no serial to compare and keeps the global answer: its
     * batches sample nothing, so a write cannot stale them, but the epoch gate is what the slow path recorded and
     * changing that for the textureless case is not what this fixes.
     */
    boolean facet$groupTextureUnchanged(int boundTexture) {
        if (VulkanTextureRegistry.captureStore().textureWriteEpoch() == this.slowPathWriteEpoch) {
            return true;
        }
        return facet$groupTextureUnchanged(false, boundTexture, this.currentGroupTextureSerial,
                boundTexture == 0 ? Long.MIN_VALUE
                        : VulkanTextureRegistry.captureStore().textureUploadSerial(boundTexture, 0));
    }


    /**
     * The freshness decision itself, without the stub: {@code true} when the group's mirror is still the one the live
     * texture would supply.
     * <p>
     * Package-private and static so the table can be pinned without a device. The three inputs are the whole state the
     * decision has, and the case that matters is the third: the global epoch moved (some texture was written) but this
     * group's own serial did not, which is the merge the old form threw away.
     */
    static boolean facet$groupTextureUnchanged(boolean epochUnchanged, int boundTexture, long groupSerial,
            long liveSerial) {
        if (epochUnchanged) {
            return true;
        }
        return boundTexture != 0 && groupSerial == liveSerial;
    }


    /**
     * {@return the pending-index count after one group is drawn}, the accept path's flush bound.
     * <p>
     * The counter is the accept path's own: {@code pendingImmediateIndices} is incremented by the index count of
     * every counted batch and read against {@link #IMMEDIATE_FLUSH_INDICES} to bound how much geometry a window
     * holds before it is drawn. The second parameter names the groups the accept path never counted. A model-run
     * group is drawn from the replay's instance buffer and its indices were never added at accept time, so
     * subtracting it drove the counter negative - the baseline verify line carries
     * {@code pendingImmediateIndices=-3168} beside {@code modelDraws=88}, and a negative counter can never reach
     * the threshold, which is the bound the threshold exists for being dead rather than tight. Flight A1 added
     * the second never-counted family: a retained group stamped {@link ImmediateGroup#indexFlushExempt}, whose
     * indices the accept path deliberately skipped under its switch.
     * <p>
     * Static and package-private so the rule is pinned without a device: the two cases are "a group the accept path
     * counted" and "a group it did not", and the second must leave the counter alone rather than subtract from it.
     */
    static int facet$pendingIndicesAfterDraw(int pending, boolean neverCounted, int indexCount) {
        return neverCounted ? pending : pending - indexCount;
    }


    /**
     * {@return whether a still-queued group counts toward the pending-index counter} at the flush-end recompute.
     * The recompute is the counter's ground truth - it replaces the per-group decrements wholesale - so it must
     * apply the same counted / never-counted split as the accept addition and the draw subtraction: model runs
     * and, under flight A1's switch, exempt retained groups stand outside it, and a group without a mesh has no
     * indices to count. Static and package-private so the rule is pinned without a device, beside
     * {@link #facet$pendingIndicesAfterDraw}.
     */
    static boolean facet$countsTowardPendingIndices(ImmediateGroup group) {
        return group.modelRun == null && !group.indexFlushExempt && group.mesh != null;
    }


    /**
     * Whether the offered batch's state matches the open group term for term - the fast path's half of the group
     * predicate in {@code submitImmediateBatch}. The pipeline- and descriptor-object comparisons are implied rather
     * than repeated: the lookups those objects come from are input-keyed, so equal inputs return the same objects.
     * Each condition mirrors the slow predicate verbatim and is annotated there.
     */
    boolean facet$groupMaterialMatches(int formatId) {
        // The pass identity: a batch for another render target or viewport is not this group's (audit S10).
        if (this.currentGroupTarget != this.targetRegistry.currentIdentity()
                || this.currentGroupViewport != this.currentViewportKey) {
            return false;
        }
        // BH-09: the clip rectangle is per-draw state, compared against the group's opening capture.
        if (GROUP_SCISSOR && !this.groupChange.facet$sameScissor(
                this.rasterState.scissorTest()
                        && this.rasterState.scissorCalled())) {
            return false;
        }
        // BH-04: the current colour is group state for the colourless layouts (and for 9, the same rule as the slow path).
        if (GROUP_COLOUR && (formatId == 7 || formatId == 6 || formatId == 9 || formatId == 4)
                && this.colorMirrorHasValue && this.groupChange.facet$colourDiffers()) {
            return false;
        }
        // BH-04's other halves: texture affine and fog, captured once at open. The affine only exists for a layout
        // that samples a texture - the colour and position-only shaders have no texture coordinate at all, so holding
        // a group open across a changed mirror value is not a correctness risk for them (and format 1 is half the
        // offered batches).
        if (VulkanImmediateFormats.samplesTexture(formatId) && this.groupChange.facet$textureAffineMoved()
                || this.groupChange.facet$fogMoved()) {
            return false;
        }
        // BH12-1: the texgen eye rows are group state for the texgen layout alone - captured once at open into
        // currentGroupTexGen and pushed once per group as its texMatrix - so a batch offered after they moved
        // must not merge either. The slow predicate splits on this term; this gate compared every other term
        // and not this one, so consecutive texgen batches that differ only in the rows (the end portal's
        // parallax layers are the named population) fast-merged and drew with the first batch's rows.
        if (formatId == VulkanImmediateFormats.POSITION_COLOR_TEXGEN && this.groupChange.facet$texGenMoved()) {
            return false;
        }
        // BH-05: a moved light payload splits only a lit group - the enable is in the state key already.
        if (this.currentGroupState.length > 8 && this.currentGroupState[8] != 0
                && this.immediateState.lightGeneration() != this.currentGroupLightGeneration) {
            return false;
        }
        if (!java.util.Arrays.equals(this.currentGroupProjection, this.glProjection)) {
            return false;
        }
        // A pre-transformed group asks only that the live matrix stays exactly bakeable; an ordinary one asks for equality.
        return this.currentGroupPreTransformed
                ? facet$axisAlignedModelView()
                : java.util.Arrays.equals(this.currentGroupModelView, this.glModelView);
    }


    /** {@code -Dfacet.debug.noAffineBake}, read once: the pre-transform check asks it per offer. */
    static final boolean NO_AFFINE_BAKE = DebugProps.bool("facet.debug.noAffineBake");


    /**
     * The sixteen integers a batch's pipeline is keyed by, plus the raw inputs a replay can compare instead.
     * <p>
     * Split out of {@link #facet$captureState()} for the model replay path: the replay asks whether the state is the
     * one it resolved last time, and answering that from the raw inputs costs a comparison per input instead of the
     * whole capture. {@link #facet$stateFromSignature} is the only place the mapping lives, so a captured state and a
     * signature can never disagree about what the state would be - which is what lets a hit reuse the array.
     */
    static final int SIGNATURE_BLEND = 0;

    static final int SIGNATURE_SRC_RGB = 1;

    static final int SIGNATURE_DST_RGB = 2;

    static final int SIGNATURE_SRC_ALPHA = 3;

    static final int SIGNATURE_DST_ALPHA = 4;

    static final int SIGNATURE_EQ_RGB = 5;

    static final int SIGNATURE_EQ_ALPHA = 6;

    static final int SIGNATURE_COLOR_MASK = 7;

    static final int SIGNATURE_ALPHA_TEST = 8;

    static final int SIGNATURE_ALPHA_REF = 9;

    static final int SIGNATURE_ALPHA_FUNC = 10;

    static final int SIGNATURE_CULL = 11;

    static final int SIGNATURE_DEPTH_TEST = 12;

    static final int SIGNATURE_DEPTH_WRITE = 13;

    static final int SIGNATURE_DEPTH_FUNC = 14;

    static final int SIGNATURE_LIGHTING = 15;

    static final int SIGNATURE_ENV_MODE = 16;

    static final int SIGNATURE_ENV_RGB = 17;

    static final int SIGNATURE_WINDOW_TARGET = 18;

    /**
     * The culled face and the front-face winding, appended so the state's cull slot can carry all three parts.
     * <p>
     * The enable alone was enough while every pipeline baked GL's default pair (back, counter-clockwise). A mod that
     * asks for {@code GL_FRONT} or {@code glFrontFace(GL_CW)} needs its own pipeline, and a value the state does not
     * read would be a comparison the replay guard pays for and a change it cannot see.
     */
    static final int SIGNATURE_CULL_FACE = 19;

    static final int SIGNATURE_FRONT_FACE = 20;


    /** {@return the signature-cache hits and misses, for the verification summary}. */


    /** Fills {@code out} with the raw inputs of the state capture: see {@link #facet$stateFromSignature}. */


    /** The captured state's scratch: shared, so anything that keeps the values past the next offer must clone it. */
    final int[] facet$stateScratch = new int[16];

    String facet$signatureCacheSummary() {
        return this.glStateForwarder.facet$signatureCacheSummary();
    }

    static boolean facet$signatureCacheHit(long stateVersion, long environmentVersion, int windowTarget, long cachedStateVersion, long cachedEnvironmentVersion, int cachedWindowTarget) {
        return Lane2GlStateForwarder.facet$signatureCacheHit(stateVersion, environmentVersion, windowTarget, cachedStateVersion, cachedEnvironmentVersion, cachedWindowTarget);
    }

    void facet$stateSignature(int[] out) {
        this.glStateForwarder.facet$stateSignature(out);
    }

    void facet$stateSignature(int[] out, long stateVersion, NativeTextureEnvironment currentEnvironment, long environmentVersion, int windowTarget) {
        this.glStateForwarder.facet$stateSignature(out, stateVersion, currentEnvironment, environmentVersion, windowTarget);
    }

    static void facet$stateFromSignature(int[] signature, int[] state) {
        Lane2GlStateForwarder.facet$stateFromSignature(signature, state);
    }

    void facet$noteStateStatistics(int[] state, int rawColorMask) {
        this.glStateForwarder.facet$noteStateStatistics(state, rawColorMask);
    }

    int[] facet$captureState() {
        return this.glStateForwarder.facet$captureState();
    }

    long facet$offerStateKey(int formatId) {
        return this.glStateForwarder.facet$offerStateKey(formatId);
    }

    static int facet$offerKeyCacheSlot(int formatId) {
        return Lane2GlStateForwarder.facet$offerKeyCacheSlot(formatId);
    }

    static boolean facet$stateKeyCacheHit(long stateVersion, long environmentVersion, int windowTarget, int formatId, long cachedStateVersion, long cachedEnvironmentVersion, int cachedWindowTarget, int cachedFormat, boolean cachedValid) {
        return Lane2GlStateForwarder.facet$stateKeyCacheHit(stateVersion, environmentVersion, windowTarget, formatId, cachedStateVersion, cachedEnvironmentVersion, cachedWindowTarget, cachedFormat, cachedValid);
    }

    void facet$materializeOfferState() {
        this.glStateForwarder.facet$materializeOfferState();
    }

    void facet$materializeSignature(int[] signature, long started) {
        this.glStateForwarder.facet$materializeSignature(signature, started);
    }

    String facet$stateKeyCacheSummary() {
        return this.glStateForwarder.facet$stateKeyCacheSummary();
    }

    boolean facet$pendingRawWriteSamples(int formatId) {
        return this.glStateForwarder.facet$pendingRawWriteSamples(formatId);
    }

    void facet$applyPendingRawWrites() {
        this.glStateForwarder.facet$applyPendingRawWrites();
    }

    boolean facet$applyRawWrites(int texture, org.soutalab.facet.vulkan.VulkanGlTexture mirror) {
        return this.glStateForwarder.facet$applyRawWrites(texture, mirror);
    }

    static long facet$stateKey(int formatId, int[] state) {
        return Lane2GlStateForwarder.facet$stateKey(formatId, state);
    }

    void facet$closePipelinePrewarm() {
        this.glStateForwarder.facet$closePipelinePrewarm();
    }

    /**
     * The bound texture's recorded extent, {width, height}, filled by one stub lookup per offer.
     * <p>
     * Shared scratch like the state array: the accept path reads it immediately and keeps nothing.
     */
    final int[] textureExtentScratch = new int[2];


    /** {@return the offer state-key cache's hits and misses, for the verification summary}. */


    /**
     * The vertex width a layout id must have, in one place.
     * <p>
     * This was a twelve-term ternary chain in the accept path, evaluated on every offer (~220 a frame) to answer a
     * question whose answer is a constant per id. A switch is the same table the JIT builds for a dense int key, and
     * it keeps the mapping in one named place instead of inside a boolean expression - the chain had already grown
     * twice (ids 10 and 11) and each addition was a chance to put a term in the wrong position, which is exactly the
     * defect the stride check exists to catch.
     */
    static int facet$expectedStride(int formatId) {
        switch (formatId) {
            case VulkanImmediateFormats.COMBINE4: return VulkanImmediateTextureRecordsPipeline.COMBINE4_BYTES;
            case 11: return VulkanImmediateTextureRecordsPipeline.POSITION_TEX_NORMAL_FLOAT_BYTES;
            case 10: return VulkanImmediateTextureRecordsPipeline.POSITION_NORMAL_BYTES;
            case 9: return VulkanImmediateTextureRecordsPipeline.POSITION_TEX_NORMAL_BYTES;
            case 8: return VulkanImmediateTextureRecordsPipeline.POSITION_TEX_COLOR_NORMAL_BYTES;
            case 7: return VulkanImmediateTextureRecordsPipeline.POSITION_BYTES;
            case 6: return VulkanImmediateTextureRecordsPipeline.POSITION_TEX_BYTES;
            case 2: return VulkanImmediateTextureRecordsPipeline.VERTEX_BYTES;
            case 3: return VulkanImmediateBlockRecordsPipeline.VERTEX_BYTES;
            case 4: return VulkanImmediateItemRecordsPipeline.VERTEX_BYTES;
            case 5: return VulkanImmediateParticleRecordsPipeline.VERTEX_BYTES;
            default: return VulkanImmediateColourRecordsPipeline.VERTEX_BYTES;
        }
    }


    /**
     * The Vulkan blend state a captured group asks for, rebuilt from its own array.
     * <p>
     * One place owns the GL-to-Vulkan mapping for the whole immediate path, and the pipeline factories take the result
     * rather than nine loose integers that can be passed in the wrong order.
     */
    static VulkanColorBlendState facet$blendState(int[] state) {
        boolean blend = state[0] != 0;
        return VulkanColorBlendState.of(blend,
                state[1],
                state[2],
                state.length > 9 ? state[9] : org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE,
                state.length > 10 ? state[10] : org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA,
                state.length > 12 ? state[12] : org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD,
                state.length > 13 ? state[13] : org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD,
                state.length > 11 ? state[11] : VulkanColorBlendState.allChannels());
    }


    /**
     * The Vulkan blend op for one OpenGL blend equation. GL's constants are not Vulkan's and not ordinals of each
     * other, so this is a translation and not a cast; an equation this renderer does not know falls back to ADD, which
     * is GL's initial state and the one every caller in the fixture actually sets.
     */
    static int glBlendEquationToVk(int glEquation) {
        switch (glEquation) {
            case Lane2ImmediateState.BLEND_FUNC_SUBTRACT: return org.lwjgl.vulkan.VK10.VK_BLEND_OP_SUBTRACT;
            case Lane2ImmediateState.BLEND_FUNC_REVERSE_SUBTRACT:
                return org.lwjgl.vulkan.VK10.VK_BLEND_OP_REVERSE_SUBTRACT;
            case Lane2ImmediateState.BLEND_MIN: return org.lwjgl.vulkan.VK10.VK_BLEND_OP_MIN;
            case Lane2ImmediateState.BLEND_MAX: return org.lwjgl.vulkan.VK10.VK_BLEND_OP_MAX;
            case Lane2ImmediateState.BLEND_FUNC_ADD:
            default: return org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD;
        }
    }


    /**
     * The Vulkan compare op for one OpenGL depth function. {@code GlStateManager.depthFunc} passes the GL constant
     * verbatim; anything outside the eight standard functions falls back to LESS_OR_EQUAL, which is what the
     * pipeline used to bake unconditionally.
     */
    static int facet$vkCompareOp(int glFunc) {
        switch (glFunc) {
            case 512: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_NEVER;
            case 513: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS;
            case 514: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_EQUAL;
            case 515: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS_OR_EQUAL;
            case 516: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_GREATER;
            case 517: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_NOT_EQUAL;
            case 518: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_GREATER_OR_EQUAL;
            case 519: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_ALWAYS;
            default: return org.lwjgl.vulkan.VK10.VK_COMPARE_OP_LESS_OR_EQUAL;
        }
    }


    /**
     * The highest line width the device can draw, or 0 when it cannot draw wide lines at all.
     * <p>
     * {@code wideLines} is an optional Vulkan feature, so a renderer that has to run on a wide range of devices cannot
     * require it: the line width OpenGL was asked for is compared against this, and a batch that needs more is refused
     * with a reason and drawn by OpenGL, which is where it is correct today.
     */
    float facet$maxLineWidth() {
        if (this.maxLineWidth >= 0.0F) {
            return this.maxLineWidth;
        }
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkPhysicalDeviceProperties properties =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties(this.context.physicalDevice(), properties);
            org.lwjgl.vulkan.VkPhysicalDeviceLimits limits = properties.limits();
            // lineWidthRange is the limit; wideLines is a feature and is not queried separately because the two agree:
            // without the feature the range is [1, 1], so the width comparison below already refuses anything wider.
            this.maxLineWidth = limits.lineWidthRange(1);
        } catch (RuntimeException | LinkageError error) {
            this.maxLineWidth = 1.0F;
        }
        return this.maxLineWidth;
    }

    /** The lowest line width the device can draw, on {@link #facet$maxLineWidth()}'s terms. */
    float facet$minLineWidth() {
        if (this.minLineWidth >= 0.0F) {
            return this.minLineWidth;
        }
        try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkPhysicalDeviceProperties properties =
                    org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceProperties(this.context.physicalDevice(), properties);
            this.minLineWidth = properties.limits().lineWidthRange(0);
        } catch (RuntimeException | LinkageError error) {
            this.minLineWidth = 1.0F;
        }
        return this.minLineWidth;
    }

    /**
     * {@return the width a line batch asking for {@code asked} is drawn at} (R-155): the ask clamped to
     * the device's line-width range when the device was created with {@code wideLines} enabled, and 1.0
     * when it was not - a device created without the feature rasterizes lines one pixel wide whatever
     * it is told, and 1.0 is also the only width {@code vkCmdSetLineWidth} may be given there, so the
     * fallback is the honest value on both sides of the API. An ask that is not a positive number
     * draws at 1.0 (the read that produces the ask already falls back to 1.0 on failure; this is the
     * belt behind it, and it keeps a NaN out of the rasterizer).
     * <p>
     * Pure and static so the rule is pinnable without a device: it is the whole width policy - the
     * accept path computes a batch's drawn width with it, the merge predicates compare the result,
     * and the narrowing tally counts exactly the batches where it differs from the ask.
     */
    static float facet$effectiveLineWidth(float asked, boolean wideLinesEnabled,
            float rangeMin, float rangeMax) {
        if (!wideLinesEnabled || !(asked > 0.0F)) {
            return 1.0F;
        }
        return Math.max(rangeMin, Math.min(rangeMax, asked));
    }

    final java.nio.FloatBuffer lineWidthScratch = org.lwjgl.BufferUtils.createFloatBuffer(1);


    /** {@return the line width OpenGL currently has set}, or 1.0 when it cannot be read. */
    float facet$requestedLineWidth() {
        try {
            this.lineWidthScratch.clear();
            org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_LINE_WIDTH, this.lineWidthScratch);
            return this.lineWidthScratch.get(0);
        } catch (RuntimeException | LinkageError ignored) {
            return 1.0F;
        }
    }

    final java.nio.FloatBuffer pointSizeScratch = org.lwjgl.BufferUtils.createFloatBuffer(1);


    /**
     * {@return whether two point sizes differ by more than the accept path's own significance threshold} -
     * the same 0.01 the narrowed tally uses, so a difference too small to report is also too small to
     * split a group over.
     */
    static boolean facet$pointSizesDiffer(float first, float second) {
        return Math.abs(first - second) > 0.01F;
    }


    /**
     * {@return the point size a group's draw record carries}: the raw size the group was offered under,
     * clamped to the device's effective range - the same clamp ({@link VulkanDirectGlSink#clampPointSize})
     * the direct route applies where it pushes its point-size constant, so both routes rasterize a point
     * batch at the same size.
     */
    float facet$recordPointSize(ImmediateGroup group) {
        return VulkanDirectGlSink.clampPointSize(group.pointSize,
                this.facet$pointSizeRangeMin(), this.facet$pointSizeRangeMax());
    }


    /** {@return the point size OpenGL currently has set}, or 1.0 when it cannot be read. */
    float facet$requestedPointSize() {
        try {
            this.pointSizeScratch.clear();
            org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_POINT_SIZE, this.pointSizeScratch);
            return this.pointSizeScratch.get(0);
        } catch (RuntimeException | LinkageError ignored) {
            return 1.0F;
        }
    }

    static String facet$round3(float value) {
        return String.valueOf(Math.round(value * 1000.0f) / 1000.0f);
    }


    static String matrixText(float[] values) {
        return Lane2PackCaptureBridge.matrixText(values);
    }


    /**
     * {@return whether the accept path's supply branch can replace the texture wrapper the offer already resolved}.
     * <p>
     * The accept path resolves the bound name once, before its merge decision, and then runs one of two supplies:
     * {@code facet$supplyMirror} for a name with no mirror or one that has never received its full content, and
     * {@code facet$refreshRawWrites} otherwise. Only the first can create a wrapper ({@code imageFor}); the refresh
     * uploads into the wrapper it is given. So the wrapper stays current exactly when the mirror was already complete,
     * and that is the condition the preflight and the group open reuse it under.
     * <p>
     * Package-private and static so the rule can be pinned without a device: it is the whole justification for
     * skipping two registry lookups per slow-path offer, and a wrong answer here would hand a group a retired wrapper.
     */
    static boolean facet$supplyMayReplaceWrapper(int boundTexture, boolean mirrorComplete) {
        return boundTexture != 0 && !mirrorComplete;
    }


    /**
     * {@return a viewport or clip rectangle as {@code x,y wxh}, or {@code none}}.
     * <p>
     * The four numbers are the ones GL and the run both name rectangles by, so a captured clip can be compared with an
     * applied one without a reader counting array slots. {@code null} and a short array both mean "not captured", which
     * is a state of its own: a group with no clip is unclipped, not clipped to zero.
     */
    static String boxText(int[] box) {
        if (box == null) {
            return "none";
        }
        if (box.length < 4) {
            return "short(" + box.length + ")";
        }
        return box[0] + "," + box[1] + " " + box[2] + "x" + box[3];
    }


    /**
     * Brings a full mirror up to date with writes the game made through raw GL (see {@link #rawWriteRefreshes}).
     * Writes through TextureUtil arrive announced as well; for those the mirror's own serial check makes the call a
     * no-op once it has caught up. The atlas and the light map are refreshed by their own paths and never come here.
     */
    void facet$refreshRawWrites(int texture, org.soutalab.facet.vulkan.VulkanGlTexture mirror) {
        long epoch = VulkanTextureRegistry.captureStore().textureWriteEpoch();
        if (epoch == Long.MIN_VALUE) {
            return;
        }
        if (mirror == null || mirror.image() == 0L || mirror.view() == 0L || mirror.sampler() == 0L
                || !mirror.facet$ownsImage()) {
            // Nothing here can take content: a released wrapper, or one that shares an image the renderer owns (a
            // framebuffer's colour attachment, which is what a mod's post-processing copy samples). Asked before the
            // tracked/untracked split below: a texture whose GL name is past the tracked bound (a mod that allocates
            // many textures - GregTech's bloom does, once per frame) used to reach the upload from the untracked branch,
            // which threw requireOwned's IllegalStateException and paid the ordering flush before it, per batch.
            return;
        }
        if (texture >= RAW_WRITE_TRACKED_IDS) {
            // GL names are small and dense; a name past this bound is not worth an array that size. The mirror's
            // own serial check keeps the untracked call cheap when nothing changed.
            facet$applyRawWrites(texture, mirror);
            return;
        }
        if (texture >= this.rawWriteEpochChecked.length) {
            int grown = Math.min(RAW_WRITE_TRACKED_IDS, Math.max(texture + 1, this.rawWriteEpochChecked.length * 2));
            this.rawWriteEpochChecked = java.util.Arrays.copyOf(this.rawWriteEpochChecked, grown);
            this.rawWriteSerialApplied = java.util.Arrays.copyOf(this.rawWriteSerialApplied, grown);
        }
        if (this.rawWriteEpochChecked[texture] == epoch) {
            return;
        }
        // Checked at this epoch whatever the outcome: a failing upload is retried when the next write lands anywhere,
        // not on every batch.
        this.rawWriteEpochChecked[texture] = epoch;
        long serial = VulkanTextureRegistry.captureStore().textureUploadSerial(texture, 0);
        if (serial == Long.MIN_VALUE || serial == this.rawWriteSerialApplied[texture]) {
            return;
        }
        // The wrapper was checked at the top of this method: every path here has an owner of the image it may write.
        if (facet$applyRawWrites(texture, mirror)) {
            // Only after the upload succeeded: marking first made a failed upload look applied, and the write would
            // never be retried.
            this.rawWriteSerialApplied[texture] = serial;
        }
    }


    /** Opt-in: which call site opens each window flush, so the count can be attacked at its cause. */
    static final boolean FLUSH_REASON_CENSUS = DebugProps.bool("facet.vulkan.flushReasonCensus");

    final java.util.Map<String, Integer> flushReasons = new java.util.HashMap<String, Integer>();

    static final int FLUSH_REASON_FRAMES = 600;


    /** Records the call site of one flush, by the first stack frame outside this renderer. */
    void facet$noteFlushReason() {
        if (!FLUSH_REASON_CENSUS) {
            return;
        }
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        String reason = "unknown";
        for (StackTraceElement frame : trace) {
            String type = frame.getClassName();
            if (FrameCoordinator.isSeatClass(type)
                    || type.startsWith("java.")) {
                // The census call itself lives in this class, and getStackTrace is java.lang.Thread.
                continue;
            }
            reason = type.replaceAll("^.*\\.", "") + "." + frame.getMethodName();
            break;
        }
        this.flushReasons.merge(reason, Integer.valueOf(1), Integer::sum);
        this.flushReasonCount++;
    }

    long flushReasonCount;


    /**
     * {@return the flush-reason census, largest first}, for the diagnostics line.
     * <p>
     * The census itself prints to stdout every {@link #FLUSH_REASON_FRAMES} frames, but the log limiter keeps only the
     * first sixteen lines of a tag - and the first sixteen are all frame 0, the loading screen. The world phase's
     * reasons never reached a reader. This summary rides the one-line diagnostics instead, so a leg names the call
     * sites that open the frame's windows.
     */
    String flushReasonSummary() {
        String base;
        if (this.flushReasons.isEmpty()) {
            base = "none";
        } else {
            java.util.List<java.util.Map.Entry<String, Integer>> rows =
                    new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(this.flushReasons.entrySet());
            rows.sort((a, b) -> Integer.compare(b.getValue().intValue(), a.getValue().intValue()));
            StringBuilder line = new StringBuilder();
            for (int i = 0; i < rows.size() && i < 10; i++) {
                if (i > 0) line.append(' ');
                line.append(rows.get(i).getKey()).append('=').append(rows.get(i).getValue());
            }
            base = line.toString();
        }
        if (this.glDrawExemptedBindFlushes > 0 || this.glDrawExemptedAnnounceFlushes > 0) {
            // The E2 exemption's own count, on the same diagnostics line as the flush reasons: how many
            // ordering flushes it let pass without a window, split by the cause it exempted.
            base += " glDrawExempt[bindTarget=" + this.glDrawExemptedBindFlushes
                    + " announce=" + this.glDrawExemptedAnnounceFlushes + "]";
        }
        return base;
    }


    /** Prints the flush-reason census, largest first, every {@link #FLUSH_REASON_FRAMES} frames. */
    void facet$reportFlushReasons(boolean force) {
        if (!FLUSH_REASON_CENSUS || this.flushReasons.isEmpty()) {
            return;
        }
        if (!force && this.frame.frameId % FLUSH_REASON_FRAMES != 0L) {
            return;
        }
        java.util.List<java.util.Map.Entry<String, Integer>> rows =
                new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(this.flushReasons.entrySet());
        rows.sort((a, b) -> Integer.compare(b.getValue().intValue(), a.getValue().intValue()));
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < rows.size() && i < 10; i++) {
            line.append(' ').append(rows.get(i).getKey()).append('=').append(rows.get(i).getValue());
        }
        System.out.println("[Facet] FACET_FLUSH_REASONS frame=" + this.frame.frameId
                + " windows=" + this.immediateStatistics.immediateWindows() + " [" + line + "]");
        this.reports.record("flush reasons frame=" + this.frame.frameId + " [" + line + "]");
    }


    /** GL names up to this bound are tracked in the per-name arrays above. */
    static final int RAW_WRITE_TRACKED_IDS = 1 << 16;

    /**
     * Lab switch: {@code -Dfacet.vulkan.coalesceRawWrites=true} records a raw write ordered against queued work as a
     * pending copy instead of flushing a window for it. The copies are recorded after the queued groups they must
     * follow (at the next window flush, or at the first batch that samples them), so several writes between two windows
     * cost one window instead of one each. Measured: raw-write flushes are about seventeen a frame on a world scene and
     * a mod's bloom copies several framebuffers into textures before drawing any of them.
     */
    static final boolean COALESCE_RAW_WRITES =
            !"false".equals(System.getProperty("facet.vulkan.coalesceRawWrites", "true"));

    /**
     * On by default: a pending coalesced copy is applied before a batch only when that batch samples the copy's
     * texture. {@code -Dfacet.vulkan.rawWriteSampleGate=false} restores the unconditional flush, which is the
     * comparison arm for the window count this gate is meant to remove.
     * <p>
     * The rule the unconditional form was serving is "the copy must be recorded before any draw that samples it". A
     * batch that samples a different texture cannot see the copy, so flushing for it buys nothing and costs a window:
     * the copies stay pending, the groups queued before them are recorded at the next flush, and the copies are
     * recorded after those groups - which is the order the rule asks for. The two textures a batch can sample are the
     * bound one and, for the lightmapped layouts, the lightmap.
     */
    static final boolean RAW_WRITE_SAMPLE_GATE =
            !"false".equals(System.getProperty("facet.vulkan.rawWriteSampleGate", "true"));

    /** How many offers the gate let through without a flush, and how many it still flushed for. */
    long rawWriteGateSkips;

    long rawWriteGateFlushes;

    final it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<Lane2GlStateForwarder.PendingRawWrite> pendingRawWrites =
            new it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap<Lane2GlStateForwarder.PendingRawWrite>();


    /** Records every pending raw write after the queued groups already recorded; called once those are in the buffer. */

    /** The stub's write epoch when a batch last took the slow path; the fast merge requires it unchanged. */
    long slowPathWriteEpoch = Long.MIN_VALUE;


    /**
     * {@return whether queued work samples a texture}: the open group's batches or a group already in the queue.
     * <p>
     * The mirror re-fills from the GL texture, so a queued draw recorded after the write would sample content the game
     * had not written yet. When nothing queued names the texture, the write can be applied in place - which is what a
     * copy into a texture before the draw that samples it looks like, the measured case.
     */
    boolean facet$queuedWorkSamples(int texture) {
        if (this.currentGroupUsed && this.currentGroupTexture == texture) {
            return true;
        }
        if (facet$listSamplesTexture(this.immediateGroups, texture)
                || facet$listSamplesTexture(this.frame.retiredImmediateGroups, texture)
                || facet$listSamplesTexture(this.keptImmediateGroups, texture)) {
            return true;
        }
        return false;
    }


    /** {@return whether any group of a queue samples the texture}; the queues are short and this runs only on a write. */
    static boolean facet$listSamplesTexture(java.util.List<ImmediateGroup> groups, int texture) {
        for (int i = 0; i < groups.size(); i++) {
            ImmediateGroup group = groups.get(i);
            if (group.texture == texture || (group.modelRun != null && group.modelRun.usesTexture(texture))) {
                return true;
            }
        }
        return false;
    }


    /** {@return whether the mirror took the texture's current captured content}. */


    /** Records that the mirror already holds every write up to now - after a supply, or an announced upload. */


    /** {@return whether a 4x4 float matrix is the identity}, within a float's rounding of one. */
    static boolean facet$isAffineIdentity(float[] matrix) {
        if (matrix == null || matrix.length < 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            float expected = (i % 5 == 0) ? 1.0f : 0.0f;
            if (Math.abs(matrix[i] - expected) > 1.0E-6f) {
                return false;
            }
        }
        return true;
    }


    /**
     * The bit of a group's state key that marks a line batch ({@code GL_LINES} / {@code GL_LINE_STRIP}).
     * <p>
     * The bit is set by the accept path for a line draw and read by the prepare path to choose the line-list pipeline.
     * It is therefore <em>not</em> part of {@link #facet$stateKey}'s hash: see that method.
     */
    static final long LINE_KEY_BIT = 1L << 61;


    /**
     * The bit of a group's state key that marks a point batch ({@code GL_POINTS}).
     * <p>
     * The line bit's twin: set by the accept path for a point draw and read by the prepare path
     * to choose the point-list pipeline. It is likewise <em>not</em> part of
     * {@link #facet$stateKey}'s hash: see that method.
     */
    static final long POINT_KEY_BIT = 1L << 60;


    /**
     * The key bits the accept path stamps and the prepare path reads - the topology flags, as
     * one mask. Every fold of the key (the state hash itself, the pipeline key, the colour-count
     * key, the branch key) clears these bits before it runs and restores them after, so a fold
     * can neither set a topology flag on a batch that lacks it nor clear one a batch carries.
     */
    static final long TOPOLOGY_KEY_BITS = LINE_KEY_BIT | POINT_KEY_BIT;


    /**
     * Compares the mirrored matrix state with the matrices OpenGL reports, recording the largest difference seen.
     * <p>
     * This exists because the whole immediate path pays two {@code glGetFloatv} calls per matrix change (measured as
     * the dominant per-batch cost). If the mirrored stack is faithful, those calls can go away; if it is not, the
     * number says by how much, instead of leaving it to a guess.
     */
    void compareMirroredAndLiveMatrices() {
        if (this.matrixComparisons > 4000) {
            return;
        }
        // Skip while the mirror is still the zeroed array a reset leaves, which is the condition itself rather than a
        // proxy for it: a flag that cleared after one skip was too narrow, and the worst sample stayed a zeroed matrix.
        // Comparing an unset matrix with GL's measures the interval between two frames, not the mirror.
        float[] viewNow = this.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
        if (viewNow[0] == 0.0f && viewNow[5] == 0.0f && viewNow[12] == 0.0f && viewNow[13] == 0.0f && viewNow[14] == 0.0f) {
            this.midSetupComparisonsSkipped++;
            return;
        }
        if (!this.worldPassActive) {
            // Comparing here would compare the world pass's mirrored matrices with whatever pass is running - the overlay's
            // translate(0, 0, -2000) turned up in this counter exactly that way, in a run that passed. The comparison is
            // only meaningful while the pass that owns the mirror is the pass that is drawing, so it is skipped otherwise
            // and counted separately.
            this.crossPassComparisonsSkipped++;
            return;
        }
        this.matrixComparisons++;
        float projectionDelta = maxDelta(this.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION),
                this.glProjection);
        float modelViewDelta = maxDelta(this.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW),
                this.glModelView);
        // Dump the first comparison's sixteen elements from each side. The counter said the mirror is wrong
        // everywhere; whether that is a transpose, a clip-depth remap or a different stack cannot be read from a
        // maximum, and one dump answers it in a single run.
        boolean newWorst = projectionDelta > this.immediateStatistics.mirroredProjectionDelta()
                || modelViewDelta > this.mirroredModelViewDelta;
        if (newWorst || this.matrixDump == null) {
            this.matrixDump = "projMirror=" + java.util.Arrays.toString(this.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION))
                    + ";projGl=" + java.util.Arrays.toString(this.glProjection)
                    + ";viewMirror=" + java.util.Arrays.toString(this.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW))
                    + ";viewGl=" + java.util.Arrays.toString(this.glModelView);
        }
        this.immediateStatistics.setMirroredProjectionDelta(Math.max(this.immediateStatistics.mirroredProjectionDelta(), projectionDelta));
        this.mirroredModelViewDelta = Math.max(this.mirroredModelViewDelta, modelViewDelta);
        // The same two numbers, ignoring the first frames. The maximum includes the warm-up frames - the ones before the
        // backend existed, whose state the mirror cannot have - and a maximum that is dominated by warm-up says nothing
        // about whether the mirror tracks GL once both are running. Steady state is the question the removal of the
        // glGetFloatv reads depends on.
        if (this.framesSeen > 10) {
            this.steadyProjectionDelta = Math.max(this.steadyProjectionDelta, projectionDelta);
            this.steadyModelViewDelta = Math.max(this.steadyModelViewDelta, modelViewDelta);
            this.steadyComparisons++;
                // The worst modelview sample, with the pass identity attached. The earlier trace keyed on the projection delta and
            // therefore never recorded the sample the fixture fails on; this one is where both deltas are in scope, and it says
            // which render target and viewport the disagreeing comparison belongs to.
            if (modelViewDelta > this.worstModelViewDelta) {
                this.worstModelViewDelta = modelViewDelta;
                float[] mirrorView = this.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
                this.worstModelViewSample = "frame=" + this.framesSeen + " target=" + this.targetRegistry.currentIdentity()
                        + " viewport=" + this.currentViewportKey + " projDelta=" + projectionDelta
                        + " mirror[m0=" + fmt3(mirrorView[0]) + ",m5=" + fmt3(mirrorView[5]) + ",t=" + fmt3(mirrorView[12])
                        + "," + fmt3(mirrorView[13]) + "," + fmt3(mirrorView[14]) + "]";
            }
        }
        // How many comparisons matched exactly. A maximum on its own cannot tell "1130 samples, one of them wrong
        // somewhere" from "every sample wrong", and those two need different work: the first is one uncaptured
        // operation, the second is a broken mirror.
        if (projectionDelta == 0.0f && modelViewDelta == 0.0f) {
            this.matrixExactComparisons++;
        }
    }

    static float maxDelta(float[] left, float[] right) {
        float worst = 0.0f;
        for (int i = 0; i < 16; i++) {
            worst = Math.max(worst, Math.abs(left[i] - right[i]));
        }
        return worst;
    }


    /**
     * Opens a window for the pending immediate groups at the point that produced them.
     * <p>
     * On by default, and {@code -Dfacet.vulkan.immediateWindows=false} turns it off; the note that used to sit here
     * described the state while the feature was being finished, and by the time it shipped the default had been flipped
     * and the black frame it warned about was gone - the picture gate passes with windows on. Measured with them off
     * (world leg, AMD): 1.637 ms warm p50 against 1.586-1.642 with them on, so the mechanism is not a cost either way.
     */


    /**
     * {@return one line of the descriptor-set census, with an entry per immediate family}.
     * <p>
     * Audit B11: this used to sum only the block and particle caches and print a single number, so the textured and
     * item families - which allocate far more sets than either - were invisible, and the number that was printed read
     * as a total for the whole immediate path. The four families now have four counters and four entries. The
     * textured family is the largest by construction: it keeps a set per distinct texture view, so its row is the one
     * that moves when a scene samples many textures.
     */
    String descriptorSetCensus() {
        long block = this.recordsPipelines.facet$blockSetsCreated();
        long particle = this.recordsPipelines.facet$particleSetsCreated();
        long texture = VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_SETS_ALLOCATED.get();
        long item = VulkanImmediateItemRecordsPipeline.DESCRIPTOR_SETS_ALLOCATED.get();
        return "[texture=" + texture + ",item=" + item + ",block=" + block + ",particle=" + particle
                + ",total=" + (texture + item + block + particle) + "]";
    }


    /** Releases a mesh if it exists; returns 1 when something was released, so the teardown can count. */
    int releaseImmediateMesh(VulkanDynamicMesh mesh) {
        if (mesh == null) {
            return 0;
        }
        try {
            mesh.delete();
            return 1;
        } catch (RuntimeException | LinkageError error) {
            this.reports.record("teardown: mesh could not be released: " + describe(error));
            return 0;
        }
    }


    /** Runs a teardown step and counts it; a failure is reported rather than fatal (audit S15). */
    int releaseDirect(Runnable teardown) {
        if (teardown == null) {
            return 0;
        }
        try {
            teardown.run();
            return 1;
        } catch (RuntimeException | LinkageError error) {
            this.reports.record("teardown step failed: " + describe(error));
            return 0;
        }
    }


    /** {@return the pipeline prewarm census, for the diagnostic summaries}. */
    String facet$prewarmSummary() {
        PipelinePrewarm prewarm = this.pipelinePrewarm;
        return prewarm == null
                ? "prewarmFallbackDraws=0 prewarmReady=0 prewarmFailed=0"
                : prewarm.summary();
    }


    /**
     * {@return the key a prepare branch's cache is read under}. Every branch but the particle
     * family's reads under the prepared key itself; the particle family's key carries the blend
     * pair the family historically asserted, folded in by multiplication so a particle state and
     * a colour state never share an entry.
     * <p>
     * The render pass the pipeline is built against is folded into every family's key (R-06,
     * format axis). A pipeline names its creation pass, and the frame colour format's decision
     * moves once per session - the provisional classic answer first, the latched answer after -
     * so an entry built in the provisional window must never answer a draw under the pass the
     * latched decision built. Keyed on the state alone it did exactly that, and the draw bound a
     * pipeline whose pass declares R8G8B8A8 inside a pass declaring B8G8R8A8
     * (VUID-vkCmdDrawIndexed-renderPass-02684, a single event on each of the bundle final leg's
     * runs). The mod programs' caches key on the render pass for exactly this reason
     * ({@code ModPrograms.ModProgramKey}, {@code PassExecutor.PipelineKey}); here the handle is
     * mixed into the fold by {@link #facet$immediatePassMix} and folded under the topology bits
     * in the shape of {@link #facet$pipelineKey} - the bits saved, the fold run with them clear,
     * the bits restored - so the fold can neither set a topology flag on a batch that lacks it
     * nor clear one a batch carries, the measured failure the line bit exists to prevent. The price is
     * duplication: the same state builds once per pass it is drawn under. The live pass
     * population is the frame pass, the standalone UI pass, the chain-pair variants and the
     * format-class passes - a handful, bounded by the passes themselves.
     */
    static long facet$immediateBranchKey(int format, long key, long pass) {
        long branch = format == VulkanImmediateFormats.PARTICLE
                ? key * 31L + (((long) VK_BLEND_FACTOR_SRC_ALPHA) << 20) + VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA
                : key;
        long flag = branch & TOPOLOGY_KEY_BITS;
        long mixed = ((branch & ~TOPOLOGY_KEY_BITS) * 31L + facet$immediatePassMix(pass)) & ~TOPOLOGY_KEY_BITS;
        return mixed | flag;
    }


    /**
     * {@return the render pass handle mixed for the branch key's fold}: a murmur3 finalizer
     * over the handle, so every bit of the handle reaches the fold. The xor fold the mod
     * programs' key hashes with is not strong enough here - that hash only buckets a key whose
     * equals also compares the handle itself, while this fold IS the comparison, and the
     * handles the validation layer names are not raw pointers on the measured machines: the
     * bundle leg's 02684 body names 0x350000000035 and 0xa600000000a6, a small id repeated in
     * both halves, whose xor folds (0x3535, 0xa6a6) carry only the halves' xor - the term's
     * entropy shrinks to the id's. The finalizer is a bijection on the handle, so two distinct
     * passes keep distinct fold terms whatever shape the handle takes.
     */
    static long facet$immediatePassMix(long pass) {
        long mix = pass;
        mix ^= mix >>> 33;
        mix *= 0xff51afd7ed558ccdL;
        mix ^= mix >>> 33;
        return mix;
    }


    /** {@return the cached pipeline for a branch, or null when the branch has not built it}. */
    Object facet$cachedImmediatePipeline(int format, long branchKey) {
        return this.recordsPipelines.facet$cachedPipeline(format, branchKey);
    }


    /** Stores a pipeline in its branch's cache. */
    void facet$cacheImmediatePipeline(int format, long branchKey, Object pipeline) {
        this.recordsPipelines.facet$cachePipeline(format, branchKey, pipeline);
    }


    /**
     * Builds the pipeline for one prepared state through the family's record-reading
     * factory - the single creation path the prepare branches and the pipeline prewarm's
     * creation actions share, so a warmed pipeline is built by exactly the code a
     * frame-path miss would run. No cache is touched here. The dispatch itself lives with
     * the caches in {@link ImmediateRecordsPipelines} since Stage 5 stage 6: every family's
     * only form is the record-reading one.
     *
     * @return the built pipeline, or null when the factory declined
     */
    Object facet$createImmediatePipeline(int format, long key, int[] state, long pass, int targetColors) {
        return this.recordsPipelines.facet$createPipeline(format, key, state, pass, targetColors);
    }


    /**
     * {@return the branch's pipeline for this state, building and caching it on a miss} - the
     * synchronous form of the resolution, and the body of every prewarm creation action.
     */
    Object facet$getOrCreateImmediatePipeline(int format, long key, int[] state, long pass,
            int targetColors) {
        long branchKey = facet$immediateBranchKey(format, key, pass);
        Object pipeline = facet$cachedImmediatePipeline(format, branchKey);
        if (pipeline == null) {
            pipeline = facet$createImmediatePipeline(format, key, state, pass, targetColors);
            if (pipeline != null) {
                facet$cacheImmediatePipeline(format, branchKey, pipeline);
            }
        }
        return pipeline;
    }


    /**
     * {@return the pipeline a prepare branch draws this state with}. A cache hit is the exact
     * pipeline. On a miss, once the startup warm set has run, the exact pipeline is compiled on
     * the prewarm's background thread and this draw uses the family's standard pipeline (the
     * warmed legacy-blend state) instead - the fallback draw is counted on the prewarm, and the
     * caller keeps the material out of the prepare cache so the exact pipeline takes over from
     * the next prepare once it lands. Before the warm set has run, or when the async compile
     * has failed for the key, the miss resolves synchronously exactly as it always did. The
     * fallback serves single-colour targets only: the standard pipeline is built against the
     * one-colour terrain pass, so a target attaching several colours resolves synchronously
     * through the exact colour-aware path instead of drawing with a pipeline whose render
     * pass leaves the extra attachments unused (the pack-scene 02684 residual).
     * <p>
     * The standard is read under this draw's own pass, under the same key shape as the exact
     * key: the warm set warms the standards against the terrain pass, so a miss under another
     * pass finds no standard there and builds its exact pipeline synchronously - the substitute
     * is never a pipeline built against a different pass.
     */
    Object facet$resolveImmediatePipeline(int format, long key, int[] state, long pass,
            int targetColors) {
        long branchKey = facet$immediateBranchKey(format, key, pass);
        Object pipeline = facet$cachedImmediatePipeline(format, branchKey);
        if (pipeline != null) {
            return pipeline;
        }
        PipelinePrewarm prewarm = this.pipelinePrewarm;
        if (prewarm != null && this.pipelinePrewarmWarmed && !prewarm.isFailed(key)
                && prewarm.needsFallback(key) && targetColors <= 1) {
            facet$requestImmediatePipelinePrewarm(format, key, state, pass, targetColors);
            Object standard = facet$cachedImmediatePipeline(format, facet$immediateBranchKey(format,
                    facet$immediateStandardKey(format, key, state), pass));
            if (standard != null) {
                prewarm.noteFallbackDraw();
                this.facet$lastPrepareWasFallback = true;
                return standard;
            }
        }
        return facet$getOrCreateImmediatePipeline(format, key, state, pass, targetColors);
    }


    /**
     * Registers the creation action for one not-yet-known key and asks the prewarm to compile
     * it in the background. The state array is the caller's shared scratch, so it is cloned;
     * the action refuses to run for a world that has since ended (its render pass is gone).
     */
    void facet$requestImmediatePipelinePrewarm(int format, long key, int[] state, long pass,
            int targetColors) {
        PipelinePrewarmCompiler compiler = this.pipelinePrewarmCompiler;
        PipelinePrewarm prewarm = this.pipelinePrewarm;
        if (compiler == null || prewarm == null) {
            return;
        }
        final int[] capturedState = state.clone();
        final long generation = this.pipelinePrewarmGeneration;
        compiler.register(key, k -> generation == this.pipelinePrewarmGeneration
                && facet$getOrCreateImmediatePipeline(format, key, capturedState, pass, targetColors) != null);
        prewarm.request(key);
    }


    /**
     * {@return the prepared key of the family's standard state} - the legacy alpha blend with
     * depth testing on and depth writes off that the family's own default factory builds, and
     * the state the warm set guarantees is cached for every branch. The families with a lit
     * form key their pipeline on the lit bit, so their standard follows the batch's own: a
     * payload-carrying batch must be served by the lit standard while its exact pipeline
     * compiles, never by the unlit one - the unlit shader would read the record's lighting
     * block as fog, the flat-sky failure in miniature (BH-29).
     */
    long facet$immediateStandardKey(int format, long key, int[] state) {
        boolean lit = VulkanImmediateFormats.carriesNormal(format) && state.length > 8 && state[8] != 0;
        long standard = facet$stateKey(format, facet$immediateStandardState(1, true, false, false, lit));
        return standard | (key & TOPOLOGY_KEY_BITS);
    }


    /**
     * {@return one standard drawing state}, built by feeding a standard signature through the
     * same pure mapping a live capture takes, so the state - and therefore the prepared key -
     * is exactly the one a batch captured under that state would carry. {@code blend} is 0 for
     * opaque, 1 for the legacy alpha pair and 2 for additive; the depth function is GL_LEQUAL,
     * the cull face GL_BACK with GL_CCW winding, the texture environment MODULATE and the
     * target the delivered frame, matching the defaults a vanilla scene presents.
     */
    static int[] facet$immediateStandardState(int blend, boolean depthTest, boolean depthWrite,
            boolean cull, boolean lit) {
        int[] signature = new int[ModelReplayFastPath.SIGNATURE];
        if (blend != 0) {
            signature[SIGNATURE_BLEND] = 1;
            signature[SIGNATURE_SRC_RGB] = org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
            signature[SIGNATURE_DST_RGB] = blend == 2
                    ? org.lwjgl.opengl.GL11.GL_ONE : org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
            signature[SIGNATURE_SRC_ALPHA] = org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
            signature[SIGNATURE_DST_ALPHA] = blend == 2
                    ? org.lwjgl.opengl.GL11.GL_ONE : org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
            signature[SIGNATURE_EQ_RGB] = 0x8006; // GL_FUNC_ADD
            signature[SIGNATURE_EQ_ALPHA] = 0x8006; // GL_FUNC_ADD
        }
        signature[SIGNATURE_COLOR_MASK] = VulkanColorBlendState.allChannels();
        signature[SIGNATURE_CULL] = cull ? 1 : 0;
        signature[SIGNATURE_CULL_FACE] = 0x0405; // GL_BACK
        signature[SIGNATURE_FRONT_FACE] = 0x0901; // GL_CCW
        signature[SIGNATURE_DEPTH_TEST] = depthTest ? 1 : 0;
        signature[SIGNATURE_DEPTH_WRITE] = depthWrite ? 1 : 0;
        signature[SIGNATURE_DEPTH_FUNC] = 515; // GL_LEQUAL
        signature[SIGNATURE_LIGHTING] = lit ? 1 : 0;
        signature[SIGNATURE_ENV_MODE] = NativeTextureEnvironment.MODULATE;
        signature[SIGNATURE_WINDOW_TARGET] = 1;
        int[] state = new int[16];
        facet$stateFromSignature(signature, state);
        return state;
    }


    /**
     * Registers the M08 families' startup standard set with the prewarm and warms it, once per
     * world, at the first prepare that has a terrain pass to build against. The set is the
     * standard combinations of the design's estimate (formats x {opaque, alpha, additive} x
     * {depth test, depth write, cull, lit} pruned to the combinations each family actually
     * presents), 84 keys as written; every key's creation action runs the ordinary creation
     * path into the branch caches, so after this returns a standard state never compiles on
     * the frame path. Runs on the render thread, where blocking is the point of a warm-up.
     */
    void facet$ensurePipelinePrewarm() {
        if (this.pipelinePrewarmWarmed) {
            return;
        }
        // The terrain pipeline for the current pass is the world's presence: while it is null
        // the frame is a UI-only screen, whose draws keep the synchronous path - the warm set
        // is built against the terrain render pass, and this same instance is adopted by the
        // world renderer when one arrives.
        if (this.pipelinePrewarm == null) {
            this.pipelinePrewarmCompiler = new PipelinePrewarmCompiler();
            this.pipelinePrewarm = new PipelinePrewarm(this.pipelinePrewarmCompiler);
            this.context.facet$setPipelinePrewarm(this.pipelinePrewarm);
        }
        final long pass = uiRenderPass();
        final long generation = this.pipelinePrewarmGeneration;
        // {format, blend, depthTest, depthWrite, cull, lit, line}: blend 0 opaque, 1 alpha, 2 additive.
        final int[][] standardSet = {
                {0, 0, 1, 1, 0, 0, 0}, {0, 0, 1, 1, 0, 1, 0}, {0, 0, 1, 1, 1, 0, 0}, {0, 1, 1, 0, 0, 0, 0},
                {0, 1, 1, 0, 0, 1, 0}, {0, 1, 0, 0, 0, 0, 0}, {0, 1, 1, 0, 1, 0, 0}, {0, 2, 1, 0, 0, 0, 0},
                {1, 0, 1, 1, 0, 0, 0}, {1, 0, 1, 1, 0, 1, 0}, {1, 0, 1, 1, 1, 0, 0}, {1, 1, 1, 0, 0, 0, 0},
                {1, 1, 1, 0, 0, 1, 0}, {1, 1, 0, 0, 0, 0, 0}, {1, 1, 1, 0, 1, 0, 0}, {1, 2, 1, 0, 0, 0, 0},
                {0, 1, 1, 0, 0, 0, 1}, {0, 1, 0, 0, 0, 0, 1}, {0, 0, 1, 1, 0, 0, 1},
                {1, 1, 1, 0, 0, 0, 1}, {1, 1, 0, 0, 0, 0, 1}, {1, 0, 1, 1, 0, 0, 1},
                {2, 0, 1, 1, 0, 0, 0}, {2, 0, 1, 1, 0, 1, 0}, {2, 1, 1, 0, 0, 0, 0}, {2, 1, 1, 0, 0, 1, 0},
                {2, 1, 0, 0, 0, 0, 0}, {2, 2, 1, 0, 0, 0, 0},
                {6, 0, 1, 1, 0, 0, 0}, {6, 0, 1, 1, 0, 1, 0}, {6, 1, 1, 0, 0, 0, 0}, {6, 1, 1, 0, 0, 1, 0},
                {6, 1, 0, 0, 0, 0, 0}, {6, 2, 1, 0, 0, 0, 0},
                {7, 0, 1, 1, 0, 0, 0}, {7, 0, 1, 1, 0, 1, 0}, {7, 1, 1, 0, 0, 0, 0}, {7, 1, 1, 0, 0, 1, 0},
                {7, 1, 0, 0, 0, 0, 0}, {7, 2, 1, 0, 0, 0, 0},
                {8, 0, 1, 1, 0, 0, 0}, {8, 0, 1, 1, 0, 1, 0}, {8, 1, 1, 0, 0, 0, 0}, {8, 1, 1, 0, 0, 1, 0},
                {8, 1, 0, 0, 0, 0, 0}, {8, 2, 1, 0, 0, 0, 0},
                {9, 0, 1, 1, 0, 0, 0}, {9, 0, 1, 1, 0, 1, 0}, {9, 1, 1, 0, 0, 0, 0}, {9, 1, 1, 0, 0, 1, 0},
                {9, 1, 0, 0, 0, 0, 0}, {9, 2, 1, 0, 0, 0, 0},
                {10, 0, 1, 1, 0, 0, 0}, {10, 0, 1, 1, 0, 1, 0}, {10, 1, 1, 0, 0, 0, 0}, {10, 1, 1, 0, 0, 1, 0},
                {10, 1, 0, 0, 0, 0, 0}, {10, 2, 1, 0, 0, 0, 0},
                {11, 0, 1, 1, 0, 0, 0}, {11, 0, 1, 1, 0, 1, 0}, {11, 1, 1, 0, 0, 0, 0}, {11, 1, 1, 0, 0, 1, 0},
                {11, 1, 0, 0, 0, 0, 0}, {11, 2, 1, 0, 0, 0, 0},
                {13, 0, 1, 1, 0, 0, 0}, {13, 0, 1, 1, 0, 1, 0}, {13, 1, 1, 0, 0, 0, 0}, {13, 1, 1, 0, 0, 1, 0},
                {13, 1, 0, 0, 0, 0, 0}, {13, 2, 1, 0, 0, 0, 0},
                {12, 0, 1, 1, 0, 0, 0}, {12, 1, 1, 0, 0, 0, 0}, {12, 1, 0, 0, 0, 0, 0},
                {3, 0, 1, 1, 0, 0, 0}, {3, 0, 1, 1, 0, 1, 0}, {3, 1, 1, 0, 0, 0, 0}, {3, 1, 1, 0, 0, 1, 0},
                {4, 1, 1, 0, 0, 1, 0}, {4, 1, 0, 0, 0, 1, 0}, {4, 1, 0, 0, 0, 0, 0}, {4, 0, 1, 1, 0, 1, 0},
                {5, 1, 1, 0, 0, 0, 0}, {5, 2, 1, 0, 0, 0, 0}, {5, 0, 1, 1, 0, 0, 0},
        };
        for (int[] row : standardSet) {
            final int format = row[0];
            final int[] state = facet$immediateStandardState(row[1], row[2] != 0, row[3] != 0,
                    row[4] != 0, row[5] != 0);
            final long key = facet$stateKey(format, state) | (row[6] != 0 ? LINE_KEY_BIT : 0L);
            this.pipelinePrewarmCompiler.register(key, k -> generation == this.pipelinePrewarmGeneration
                    && facet$getOrCreateImmediatePipeline(format, key, state, pass, 1) != null);
            this.pipelinePrewarm.registerStartup(key);
        }
        this.pipelinePrewarm.warmUp(Integer.MAX_VALUE);
        this.pipelinePrewarmWarmed = true;
    }


    /**
     * Releases every immediate pipeline the backend built against a render pass, and empties the caches.
     * <p>
     * Each of these objects names a render pass at creation: the world's terrain pass for a world frame, the standalone
     * UI pass for a menu frame. The cache key folds the pass in (see {@link #facet$immediateBranchKey}), but the
     * entries are the pipeline objects themselves, and an object built against a pass the teardown destroys must not
     * outlive it - the teardown destroys the passes those objects were built against, and a later world whose
     * pass lands on the recycled handle would be handed the dead world's pipeline. This is called from the world-leave path and from the backend's own teardown;
     * because each map is emptied here, the second call finds nothing and releases nothing again, which is what makes
     * the release exactly-once on both paths.
     * <p>
     * The UI pipeline is not part of this: it is built against the standalone UI render pass, which the window keeps.
     */
    int facet$releaseImmediatePipelines() {
        // The prewarm stops first: its background compiler creates pipelines into the caches
        // this method is about to empty, against the render pass this world is giving up.
        facet$closePipelinePrewarm();
        this.framebufferCompositor.release();
        // Prepared materials retain these pipeline objects too. Terrain pass enums survive a world switch, so
        // comparing lastUiPass alone cannot invalidate materials whose Vulkan pipelines were just destroyed.
        java.util.Arrays.fill(this.prepareCache, null);
        int released = 0;
        // Every immediate family's pipelines live in the records host's caches (Stage 5 stage 6:
        // the record-reading forms are the only forms), so one walk releases them all. Each entry
        // is a pipeline layout, a descriptor set layout and one or more descriptor pools, and a
        // pool cannot be destroyed while a set allocated from it is alive, so a cache dropped
        // without the walk would leak the whole family. The host empties its caches as it goes,
        // so the second teardown path finds nothing and releases nothing again.
        released += this.recordsPipelines.facet$releaseAll();
        released += releaseDirect(this.immediatePipeline == null ? null : () -> this.immediatePipeline.delete());
        this.immediatePipeline = null;
        released += releaseDirect(this.descriptorProbe == null ? null : () -> this.descriptorProbe.delete());
        this.descriptorProbe = null;
        return released;
    }

    long flushBeforeGlDrawCalls;

    long flushBeforeGlDrawWithGroups;


    /**
     * The entrance the next flush arrives through, for the {@code FLUSH_ENTRY} breadcrumb (hs_err triage).
     * {@link #bindFramebuffer} stamps {@link #pendingFlushEntryKind} from {@link #flushEntryHint} just before
     * it flushes: the hint is raised only around the binds {@code facet$registerRawFramebuffer} makes, so a
     * flush the raw registration caused reads RAW_REGISTER and any other bind flush reads VANILLA_BIND.
     * {@link #flushPendingBeforeGlDraw} takes the pending kind at its head and resets it, so a kind is spent
     * by the first flush that follows its bind and cannot leak onto a later, unrelated flush.
     */
    int flushEntryHint = org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_OTHER;

    int pendingFlushEntryKind = org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_OTHER;


    /**
     * The flight-c4 window trigger stamp, kept on the entry kind's discipline directly above: an
     * entrance whose flush is not a draw boundary (the accept path's size bound, the frame boundary,
     * the present drain, a refusal / clear / copy ordering call) stamps this just before it flushes,
     * {@link #flushPendingBeforeGlDraw} takes and resets it at its head, and {@link #flushImmediateWindow}
     * takes it again at its own entry - so a stamp is spent by the first flush that follows it and
     * cannot leak onto a later, unrelated window. An entrance that stamps nothing reads as the gl-draw
     * trigger, which is what the unstamped entrances are: the draw and bind boundaries
     * {@link #flushPendingBeforeGlDraw} is named for.
     */
    int pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_GL_DRAW;


    /**
     * The E2 census' pending cause (item 695): which call point's ordering flush is in flight, stamped by
     * {@link #facet$flushPendingForGlDrawCause} around an entrance's flush call and read where
     * {@code flushImmediateWindow} confirms a window. Save/restore scoping is the
     * {@code facet$bindFromRawRegister} pattern: the stamp names the innermost entrance and cannot leak
     * onto a later, unrelated flush. The stamp is maintained whether or not the census is counting: the
     * E2 exemption ({@link #GL_DRAW_EXEMPT}) reads the same stamp on the shipping path, while the census'
     * own counting stays gated inside {@link GlDrawWindowCensus#noteWindow}.
     */
    int pendingGlDrawCause = GlDrawWindowCensus.CAUSE_OTHER;


    /**
     * The GL texture a texture announce's flush is ordered against, stamped beside
     * {@link #pendingGlDrawCause} by {@link #facet$flushPendingForTextureAnnounce}; 0 outside an
     * announce, where the exemption reads "texture unknown" and does not fire.
     */
    int pendingGlDrawTexture;


    /**
     * The E2 exemption (alpha): an ordering flush whose boundary the GL-less stub does not need opens no
     * window - the pending groups stay queued and are drawn by the next window for their target, in queue
     * order. On by default on the alpha line; {@code -Dfacet.vulkan.glDrawExempt=false} restores the
     * pre-exemption path exactly. Which causes are exempt, and why those are the safe ones, is written at
     * {@link #facet$glDrawExemptApplies}.
     */
    static final boolean GL_DRAW_EXEMPT =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.glDrawExempt", "true"));


    /**
     * Guard for the E2 {@link #GL_DRAW_EXEMPT} unbind edge, default ON since the probe proof
     * (lanechat #8232: the frozen jar with {@code -Dfacet.vulkan.glDrawExempt=false} alone presented
     * the GUI again): leaving the main framebuffer for the default framebuffer
     * ({@code bindFramebuffer(0L, false)} from {@code Framebuffer.unbindFramebuffer}) is not exempted,
     * so main-target HUD/GUI groups are flushed before {@code currentIdentity()} switches
     * to {@code 0L} ahead of {@code updateDisplay()} / {@code facet$presentFrame()}.
     * The exemption itself stays default-on for every other target bind; opt out with
     * {@code -Dfacet.vulkan.presentUnbindFlushGuard=false}.
     */
    static final boolean PRESENT_UNBIND_FLUSH_GUARD =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.presentUnbindFlushGuard", "true"));


    /**
     * Guard for {@link PresentSwapchain}'s present-time drain ordering, default ON since the B4
     * harm proof (OVERHAUL-B4-HARM-2026-11-26: with the guard off, groups drained by
     * {@code flushPendingBeforeGlDraw()} stay recorded in the open unified frame buffer, so they
     * mechanically miss the present that drained them - one frame late on the composite path, and
     * on the direct-present path potentially drawn into an already-presented, already-released
     * borrowed image). When enabled, {@code facet$finishFrameBuffer()} is called after
     * {@code flushPendingBeforeGlDraw()} inside {@code facet$presentFrameBody()} so any groups
     * drained there are ended and queued before {@code lastFrameReachedQueue} and
     * {@code swapchain.presentImage()}. Opt out with
     * {@code -Dfacet.vulkan.presentDrainFinishGuard=false} (comparison legs only). The flag
     * itself is retired by the R-07 present-submit slice, which makes the post-drain finish
     * unconditional.
     */
    static final boolean PRESENT_DRAIN_FINISH_GUARD =
            DebugProps.bool("facet.vulkan.presentDrainFinishGuard", true);


    /** Set across {@code bindFramebuffer(0L, false)} while leaving the main framebuffer. */
    boolean pendingGlDrawLeavingMainToDefault;


    /** Ordering flushes the exemption let pass without a window, by cause. */
    long glDrawExemptedBindFlushes;

    long glDrawExemptedAnnounceFlushes;


    /** Runs the ordering flush under the E2 census' {@code cause} stamp for the window it may open. */
    void facet$flushPendingForGlDrawCause(int cause) {
        // M-6 wired (FL-1 F-4): of this funnel's causes only CAUSE_BATCH_SUBMIT is the GL draw
        // entry (a draw submission flushing the queued groups first); the other causes are
        // F-3 ordering guarantees and keep their own census treatment.
        if (cause == GlDrawWindowCensus.CAUSE_BATCH_SUBMIT) {
        }
        int previous = this.pendingGlDrawCause;
        this.pendingGlDrawCause = cause;
        try {
            flushPendingBeforeGlDraw();
        } finally {
            this.pendingGlDrawCause = previous;
        }
    }


    /** Runs a texture announce's ordering flush under its cause stamp and its texture stamp. */
    void facet$flushPendingForTextureAnnounce(int glTextureId) {
        int previous = this.pendingGlDrawTexture;
        this.pendingGlDrawTexture = glTextureId;
        try {
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_TEXTURE_ANNOUNCE);
        } finally {
            this.pendingGlDrawTexture = previous;
        }
    }


    /** Opens the window under the E2 census' {@code cause} stamp (the size trigger's direct call). */
    void facet$flushImmediateWindowForCause(int cause) {
        // M-6 wired (FL-1 F-1): this funnel's only caller is the group queue's size trip
        // (CAUSE_SIZE); the capacity flush records into the single flush census here.
        if (cause == GlDrawWindowCensus.CAUSE_SIZE) {
        }
        int previous = this.pendingGlDrawCause;
        this.pendingGlDrawCause = cause;
        try {
            flushImmediateWindow();
        } finally {
            this.pendingGlDrawCause = previous;
        }
    }


    /**
     * {@return whether the ordering flush in flight may skip its window under the E2 exemption},
     * counting the skip it grants. Consulted only on the window path - never inside an open render
     * pass, whose in-pass ordering draw is not a window and is never exempted - and only with groups
     * queued, the open group already closed, so group boundaries are exactly what they would have
     * been with the window; only the draw's timing moves.
     * <p>
     * The exempt causes, from the item-695 census' candidate list, after reading what each boundary
     * actually orders:
     * <ul>
     *   <li><b>bind-framebuffer-target</b>: a bind reads nothing. The pending groups belong to the
     *   target still bound, and every consumer of that target's image carries its own ordering point -
     *   the chain-input flush before a post chain reads, the copy service's flushes before a copy or
     *   read-back, the bind back to the main target, the frame-boundary drain - so the groups are
     *   drawn, in order, by the next window for their target instead of by a window of their own
     *   here.</li>
     *   <li><b>texture-announce</b>: the flush exists for the queued groups that sample the announced
     *   texture - their prepared descriptors would otherwise sample the image the announce is about
     *   to replace. A window here draws only the current target's groups, so when no group for the
     *   current target samples the texture, the window protects nothing it exists to protect (the
     *   off-target samplers are not drawn by it either way) and only its fixed cost is real. When a
     *   current-target group does sample the texture, the flush runs exactly as before.</li>
     * </ul>
     * Not exempt: bind-framebuffer-main (the render-to-texture handoff - the minimap pattern's last
     * off-target groups are drawn by it), bind-framebuffer-raw, replay-offtarget (that flush <em>is</em>
     * the off-target groups' draw into the open pass, not an ordering formality), and every unstamped
     * entrance, which reads as {@code other}: unknown callers always flush.
     */
    boolean facet$glDrawExemptApplies() {
        switch (this.pendingGlDrawCause) {
            case GlDrawWindowCensus.CAUSE_BIND_FRAMEBUFFER_TARGET:
                if (PRESENT_UNBIND_FLUSH_GUARD && this.pendingGlDrawLeavingMainToDefault) {
                    return false;
                }
                this.glDrawExemptedBindFlushes++;
                return true;
            case GlDrawWindowCensus.CAUSE_TEXTURE_ANNOUNCE:
                if (this.pendingGlDrawTexture != 0
                        && !queuedDrawableGroupUsesTexture(this.pendingGlDrawTexture)) {
                    this.glDrawExemptedAnnounceFlushes++;
                    return true;
                }
                return false;
            default:
                return false;
        }
    }


    void facet$bindFromRawRegister(long identity, boolean isMain) {
        this.offscreenFboRouter.facet$bindFromRawRegister(identity, isMain);
    }


    /** Per-site flush counts: which refusal/order path opened the windows, by id. */
    final long[] flushSiteCounts = new long[16];

    static final String[] FLUSH_SITE_NAMES = {
        "other", "copy-catch", "unsupported-mode", "drawing-disabled", "format-2-run", "raw-write",
        "bind-framebuffer", "clear", "boundary", "present", "terrain-pass", "geometry"};

    void facet$noteFlushSite(int site) {
        if (site >= 0 && site < this.flushSiteCounts.length) {
            this.flushSiteCounts[site]++;
        }
    }


    /** {@return the per-site flush counts, named and non-zero only}, for the diagnostics line. */
    String flushSiteSummary() {
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < this.flushSiteCounts.length && i < FLUSH_SITE_NAMES.length; i++) {
            if (this.flushSiteCounts[i] == 0L) {
                continue;
            }
            if (line.length() > 0) line.append(' ');
            line.append(FLUSH_SITE_NAMES[i]).append('=').append(this.flushSiteCounts[i]);
        }
        return line.length() == 0 ? "none" : line.toString();
    }


    /**
     * The ordering flush a refusal site runs before it declines a batch.
     * <p>
     * The rule it serves is S10: what the renderer already accepted is drawn before the batch that is about to be
     * refused is handed to OpenGL. Under the GL-less renderer there is no OpenGL to hand it to - a refused batch is
     * drawn by nobody, which the refusal counters already name - so there is nothing for the accepted work to be
     * ordered against, and the window the flush opened is cost with no consequence. Measured on leg {@code r36win}
     * (the shipped profile, 2428 frames, AMD RX 6400): the warm window refuses nothing ({@code refusedBeforeAppend=0},
     * {@code offTargetRefusals=none}), so this changes no picture there; in a pack whose mods offer layouts the
     * immediate path declines it removes one window per refused batch, and a window is the renderer's most expensive
     * unit (35.8 a frame at ~17 us of recording each on that leg).
     * <p>
     * The comparison switch that <em>does</em> hand batches to GL ({@code -Dfacet.vulkan.immediate=false}) keeps the
     * flush, because there the rule is true again. The call sites keep their own {@code facet$noteFlushSite} calls:
     * that census counts requests, and a request that no longer opens a window is still the fact it records.
     */
    void facet$flushBeforeRefusal() {
        if (!IMMEDIATE_DRAWING_ENABLED) {
            // The refusal handoff is an ordering flush, not a draw boundary (the window census' stamp).
            this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
            facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_REFUSAL_ORDER);
        }
    }


    /**
     * The pre-terrain flush, with the bracket and the counters that say what it drained.
     * <p>
     * Read from the queue itself, not {@code DrawCounters.immediateGroups()}: that counter only runs when
     * {@code -Dfacet.vulkan.passCounts} is on, so every ordinary run reported {@code groupsPerFrame=0} for a flush
     * that was draining dozens of groups - the same "zero means the instrument is off" trap the group counter fell
     * into.
     */
    void facet$preflushBeforeTerrain() {
        org.soutalab.facet.vulkan.FramePassTimings.begin("terrainPreflush");
        try {
            this.preflushGroupsDrained += this.immediateGroups.size() + (this.currentImmediateMesh == null ? 0 : 1);
            // The pre-terrain drain orders the queued work ahead of the pass: an ordering flush,
            // not a draw boundary (the window census' stamp).
            this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
            flushPendingBeforeGlDraw();
            this.preflushFrames++;
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("terrainPreflush");
        }
    }


    /**
     * The deferred pre-terrain flush, for the pass' early returns.
     * <p>
     * The flush is recorded inside the pass's render pass, so a pass that returns before that point would leave
     * the sky, the void plane and the sun queued behind whatever draws next. Every early return calls this, which
     * is the same window the head of {@code facet$renderPass} used to open. The flush itself is not optional:
     * the sky, the void plane and the sun are queued immediate work that has to reach the image before the
     * terrain, or the void plane paints over the terrain it is hidden behind.
     */
    void facet$preflushIfDeferred() {
        facet$preflushBeforeTerrain();
    }

    void flushPendingBeforeGlDraw() {
        this.flushBeforeGlDrawCalls++;
        // The entrance kind the bind that led here stamped; taken and reset at the head so it is spent by
        // this call whether or not this call turns out to hold any groups.
        int flushEntryKind = this.pendingFlushEntryKind;
        this.pendingFlushEntryKind = org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY_OTHER;
        // The window trigger stamp follows the same discipline: taken and reset here, then handed to
        // flushImmediateWindow below so the window this call opens is counted under its real trigger.
        // An unstamped entrance reads as the gl-draw trigger - the draw and bind boundaries this
        // method is named for. The in-pass branch draws without opening a window and simply spends
        // the stamp.
        int windowTrigger = this.pendingWindowTrigger;
        this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_GL_DRAW;
        // The HUD census' call count: every entry, with the UI bracket state at the entry. The
        // facade is one static-final read while the census is off, the rule this hook's own
        // early-out below already follows.
        HudCensus.noteFlushCall(this.frame.frameId, FramePassTimings.uiSectionActive());
        if (this.immediateWindowBusy) return;
        // This hook runs on every GL draw call (1.35e8 in one measured session). With no group open, no geometry lease,
        // no held glyph run and no pre-closed groups queued, closing has nothing to do but take two timing brackets and
        // null two fields, so the common case returns before any of it. Pre-closed groups (retained submissions, model
        // replay, compositor submits) still need flushing even when nothing is currently open.
        boolean hasOpenWork = this.currentImmediateMesh != null
                || this.currentGeometryLease != null
                || this.fontBatch.facet$hasPendingWork();
        if (!hasOpenWork && this.immediateGroups.isEmpty()) {
            return;
        }
        if (hasOpenWork) {
            org.soutalab.facet.vulkan.FramePassTimings.begin("flushCloseGroup");
            try {
                closeCurrentImmediateGroup();
            } finally {
                org.soutalab.facet.vulkan.FramePassTimings.end("flushCloseGroup");
            }
            if (this.immediateGroups.isEmpty()) return;
        }
        this.flushBeforeGlDrawWithGroups++;
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            // One record per flush that actually holds groups: which entrance opened it, how much it held,
            // and the target the groups were offered under - the context the hs_err cluster's windows lacked.
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note3(
                    org.soutalab.facet.vulkan.CrashBreadcrumbs.FLUSH_ENTRY, flushEntryKind,
                    this.immediateGroups.size(), this.targetRegistry.currentIdentity());
        }
        // Counted here, not at the entry: the open group is appended to the list by closeCurrentImmediateGroup above,
        // so at the entry almost every call looked empty and the census attributed only the loading phase.
        facet$noteFlushReason();
        if (this.targetRegistry.replacementInProgress()) {
            // No ordering flush across a framebuffer replacement: the pending groups were offered for a framebuffer whose
            // size no longer exists, and drawing them now would need the very wait that stalls the device. They are counted
            // and dropped, which is the same rule the refusal sites follow - name the loss rather than claim a draw that
            // cannot happen.
            int dropped = 0;
            for (ImmediateGroup group : this.immediateGroups) {
                dropped += group.batches;
                // The per-format half of the same count (DP-10): the scalar above is per-event, so without
                // this the droppedByFormat row could only ever read zero. Same unit as drawnByFormat: batches.
                if (group.formatId >= 0 && group.formatId < this.postAcceptDroppedByFormat.length) {
                    this.postAcceptDroppedByFormat[group.formatId] += group.batches;
                }
            }
            this.immediateStatistics.addPostAcceptDroppedGroups(dropped);
            facet$discardImmediateGroups();
            if (this.replaceBoundaryDropBatches == 0) {
                this.replaceBoundaryDropBatches = dropped;
                System.out.println("[Facet] FACET_REPLACE_DROP batches=" + dropped + " target=" + this.targetWidth
                        + "x" + this.targetHeight + " frameId=" + this.frame.frameId);
            }
            return;
        }
        // The Lane 2 capture hold (Sol ruling): while a capture zone is open, queued
        // main-target groups are the capture's own inputs - held behind a watermark
        // marker in the coordinator's hold queue, not flushed. The settle drops them
        // (pack success) or flushes up to the watermark in order (failure).
        if (facet$holdForCapture()) {
            return;
        }
        // The pack window's Lane 2 suppression (Q-B ruling): queued main-target groups
        // are the game's own world draws over the pack's final and are dropped here,
        // before the exemption below can hold them for a later window of this frame.
        facet$dropPackWindowMainGroups();
        if (GL_DRAW_EXEMPT && !(this.frame.commandState != null && this.frame.commandState.inRenderPass())
                && facet$glDrawExemptApplies()) {
            // The E2 exemption: this boundary does not need the ordering, so no window opens and the
            // groups stay queued for the next window of their own target. The open group was already
            // closed above, so group boundaries are exactly what they would have been with the window;
            // only the draw's timing moves. The flush's window tail work (raw writes, flush statistics)
            // belongs to a window that did not happen and is left for the next one.
            return;
        }
        // Counted here, after the emptiness check: clearOrderFlushes counts *calls* (many return early), so it cannot
        // say how many handoffs a frame really makes. The wall time is what says whether a handoff is a stall.
        this.immediateStatistics.noteActualFlushes();
        long flushStartedNanos = BATCH_TIMINGS ? System.nanoTime() : 0;
        long flushCpuStartedNanos = BATCH_TIMINGS ? threadCpuNanos() : -1L;
        boolean guiFlush = FramePassTimings.guiSectionActive();
        // Item 312 P0: the flush window's group count is the pending list's size at entry (the caller
        // closed the open group before this point), and its wall time is fitted against that count in
        // HudP0Census.FlushRegression. Only gui windows are paired; the world flushes are not the HUD's.
        // A window is a gui window when it drains groups the gui bracket closed, which the bracket's
        // state at flush time (guiFlush) cannot identify: the HUD's own drain is the frame-boundary
        // flush after the bracket closes, and gating on guiFlush left that window unsampled - measured
        // by leg-hud312 as zero windows over 300 frames, so G1/G2 had no value rather than a wrong one.
        int hudP0FlushGroups = this.immediateGroups.size();
        boolean hudP0GuiWindow = HUD_P0_FRAMES > 0 && hudP0FlushGroups > 0
                && HudP0Census.guiClosedGroups(this.immediateGroups) > 0;
        long hudP0FlushStartedNanos = hudP0GuiWindow ? System.nanoTime() : 0L;
        // The HUD census' window attribution, on the same rule as the P0 fit but over both UI
        // brackets: entered while a UI bracket is open, or draining groups a UI bracket closed.
        // The screen's flush time gets its own bracket beside guiFlush, for the same reason its
        // batches did: before the screen bracket, an open screen's flushes were in no HUD name.
        boolean screenFlush = FramePassTimings.screenSectionActive();
        boolean hudCensusUiWindow = guiFlush || screenFlush;
        int hudCensusUiGroups = HudCensus.enabled()
                ? (hudCensusUiWindow ? hudP0FlushGroups : HudCensus.uiClosedGroups(this.immediateGroups))
                : 0;
        long hudCensusFlushStartedNanos = HudCensus.enabled() ? System.nanoTime() : 0L;
        try {
            FramePassTimings.begin("flush");
            if (guiFlush) FramePassTimings.begin("guiFlush");
            if (screenFlush) FramePassTimings.begin("screenFlush");
            try {
                if (this.frame.commandState != null && this.frame.commandState.inRenderPass()) {
                    // An ordering flush: the batch that is about to be refused is drawn by GL, so what is already
                    // accepted has to reach the image first, inside the pass that is already open.
                    this.immediateDrawSite = "order-flush-in-pass";
                    drawPendingImmediate(Long.valueOf(this.activeImmediateTarget));
                } else {
                    // The window's own census, taken before the window so a failure still names its caller.
                    facet$noteWindowOpenSite();
                    this.pendingWindowTrigger = windowTrigger;
                    flushImmediateWindow();
                    // The window's groups are in the command buffer now; copies ordered after them can be recorded.
                    facet$applyPendingRawWrites();
                }
            } finally {
                if (guiFlush) FramePassTimings.end("guiFlush");
                if (screenFlush) FramePassTimings.end("screenFlush");
                FramePassTimings.end("flush");
                if (hudP0FlushStartedNanos != 0L) {
                    this.hudP0FlushFit.note(hudP0FlushGroups, System.nanoTime() - hudP0FlushStartedNanos);
                }
                if (hudCensusFlushStartedNanos != 0L) {
                    HudCensus.noteActualFlush(this.frame.frameId, hudCensusUiWindow, hudCensusUiGroups,
                            System.nanoTime() - hudCensusFlushStartedNanos);
                }
            }
            this.immediateStatistics.noteOrderPreservingFlushes();
            long tookNanos = BATCH_TIMINGS ? System.nanoTime() - flushStartedNanos : 0;
            long flushCpuEndedNanos = BATCH_TIMINGS ? threadCpuNanos() : -1L;
            if (flushCpuStartedNanos >= 0 && flushCpuEndedNanos >= 0) {
                this.immediateStatistics.addActualFlushCpuNanos(flushCpuEndedNanos - flushCpuStartedNanos);
            }
            this.immediateStatistics.addActualFlushNanos(tookNanos);
            if (tookNanos > this.immediateStatistics.actualFlushWorstNanos()) {
                this.immediateStatistics.setActualFlushWorstNanos(tookNanos);
            }
        } catch (RuntimeException | LinkageError error) {
            // Bounded, not latched - the same rule the window-append catch follows (task-60). An exception in an ordering
            // flush is not a device that has stopped, and latching here is what the user felt: their own session latched
            // at frame 0 on the loading screen's font path (`FACET_STALL site=…FacetFontGlyphCapture.submit:455`),
            // after which every draw was refused for the rest of the run (79 "the GPU stalled" lines) and the window
            // never left the loading dirt. The batches this flush held cannot be handed back - their OpenGL draws were
            // cancelled when they were accepted - so they are counted and dropped and the next frame tries again. The
            // latch stays reachable from the wait-timeout path, which is where a device that has genuinely stopped is
            // detected.
            this.immediateStatistics.noteOrderingFlushFailures();
            this.lastOrderingFlushFailure = describe(error);
            int dropped = 0;
            for (ImmediateGroup group : this.immediateGroups) {
                dropped += group.batches;
            }
            this.immediateStatistics.addOrderingFlushDroppedBatches(dropped);
            facet$discardImmediateGroups();
            this.pendingImmediateIndices = 0;
            this.reports.record("ordering flush failed at frame " + this.frame.frameId + ", its " + dropped
                    + " accepted batches were dropped and the next frame retries (orderingFlushFailures="
                    + this.immediateStatistics.orderingFlushFailures() + "): " + describe(error));
        }
    }


    /** Synchronous same-target LOAD window; no draw command is emitted outside this backend's pass. */
    void flushImmediateWindow() {
        // The trigger stamp is taken at the entry, on the entry kind's discipline: spent by this call
        // whether or not this call turns out to open a window. The count itself is filed only once the
        // window is committed (below, where the busy flag is set), so an entry that returns early -
        // busy, an empty queue, a stalled device, no group for this target - counts no window.
        int windowTrigger = this.pendingWindowTrigger;
        this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_GL_DRAW;
        if (this.immediateWindowBusy) return;
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note(org.soutalab.facet.vulkan.CrashBreadcrumbs.WINDOW,
                    this.targetRegistry.currentIdentity(), this.immediateGroups.size());
        }
        // Kept from the reverted drain (e87aa0ec1): how many of the bound target's groups are present at flush entry,
        // and how often that target was visited. The drain itself is reverted - a device-lost regression outranks it -
        // but this counter is what said the one-shot identity's groups are not in the queue at a flush at all, and it
        // stays so the next attempt starts from that fact rather than rediscovering it.
        // The flush-entry census is opt-in: two HashMap merges with boxed keys plus a queue scan on every flush, in the
        // hottest recording path, for a line the diagnostics print only at the end of a run. Off by default; the summary
        // reads "none" when it stays off.
        if (FLUSH_ENTRY_CENSUS) {
            long flushIdentity = this.targetRegistry.currentIdentity();
            this.flushEntryGroupsByTarget.put(flushIdentity,
                    this.flushEntryGroupsByTarget.get(flushIdentity) + countGroupsForTarget(flushIdentity));
            this.flushEntryPassesByTarget.put(flushIdentity,
                    this.flushEntryPassesByTarget.get(flushIdentity) + 1);
        }
        closeCurrentImmediateGroup();
        if (this.immediateGroups.isEmpty()) return;
        // The Lane 2 capture hold (Sol ruling), at this funnel too: the window-cause
        // entries reach here without passing flushPendingBeforeGlDraw.
        if (facet$holdForCapture()) {
            return;
        }
        // The pack window's Lane 2 suppression (Q-B ruling), at this funnel too: the
        // window-cause entries reach here without passing flushPendingBeforeGlDraw.
        facet$dropPackWindowMainGroups();
        if (this.immediateGroups.isEmpty()) return;
        if (this.frame.gpuStalled) {
            // A stalled device cannot draw this window, and the batches it holds were already cancelled in OpenGL when
            // they were accepted, so they cannot be handed back. Throwing here reached Minecraft's render loop and the
            // client died on the crash screen - which the idle-failure injection measured as exit 124 with no report.
            // The loss is counted and named instead, so the run ends with a message and the verdict says the terrain is
            // not verified (audit: count every drop rather than claim a draw that did not happen).
            int dropped = 0;
            for (ImmediateGroup group : this.immediateGroups) {
                dropped += group.batches;
            }
            this.frame.submissionStatistics.noteStalledGeometryDrops();
            this.frame.submissionStatistics.addStalledGeometryDroppedBatches(dropped);
            if (this.frame.submissionStatistics.stalledGeometryDrops() <= 3) {
                this.reports.record("GPU stalled: dropping " + dropped + " accepted immediate batches (total "
                        + this.frame.submissionStatistics.stalledGeometryDroppedBatches() + ")");
            }
            facet$discardImmediateGroups();
            this.pendingImmediateIndices = 0;
            return;
        }
        // "Nested" means a window opened over a recording nobody can see end. The unified frame buffer is that
        // recording by design - it stays open across the frame's segments - so the flag, not the state, is what
        // tells "another window is mid-flush" from "the frame buffer is simply recording".
        if (this.frame.commandState.recording() && !this.frame.frameBufferOpen) {
            throw new IllegalStateException("nested immediate command recording");
        }
        if (!supportedImmediateTarget()) throw new IllegalStateException("accepted target disappeared before flush");
        // Frames can hold UI batches with no terrain pass ever run (the menu screen): the standalone
        // frame-compatible render pass records them the same way.
        long renderPassHandle = uiRenderPass();
        if (!this.windowOrderLogged) {
            // The one fact that separates the two remaining candidates for the unoccluded model quads: if a terrain pass has
            // already run in this frame, the depth buffer is populated and the fault is the depth values; if not, the window
            // draws into an empty one and the fault is the order.
            this.windowOrderLogged = true;
            System.out.println("[Facet] FACET_WINDOW_ORDER frame=" + this.frame.frameId + " lastTerrainPassFrame="
                    + this.terrainStatistics.lastTerrainPassFrame() + " terrainRanFirst=" + (this.terrainStatistics.lastTerrainPassFrame() == this.frame.frameId)
                    + " lastUiPass=none groups=" + this.immediateGroups.size());
        }
        if (countGroupsForTarget(this.targetRegistry.currentIdentity()) == 0) return; // others remain owned in the queue
        boolean offTarget = !this.targetRegistry.currentIsMain();
        long identity = this.targetRegistry.currentIdentity();
        // BH-26: the owner state a recording consumes lives on the GL-less frame target, while this field is the
        // FrameImageTarget interface - so the handle is resolved once here and both rollback sites use it. On the
        // bridge (real GL) the target is not a GllessFrameTarget and both calls are skipped, which is correct: there
        // is no owner state to put back.
        GllessFrameTarget gllessTarget = this.frameTarget instanceof GllessFrameTarget
                ? (GllessFrameTarget) this.frameTarget : null;
        // Whether this window's pass will attach the frame image. An off-target window records its pass against one
        // of the owned pairs, so the frame image's acquire/release pair would be two layout barriers around a pass
        // that never touches it - 26 vkCmdPipelineBarrier calls a frame on the measured scene, 13 of whose 23 windows
        // are GregTech's post chain. The predicate is the same one recordImmediateOnlyPass uses to pick the
        // framebuffer, and it is asked of the target because a pending game clear is recorded in the attachment
        // layout: a window that carries one keeps the full acquire. The release reads the same field, so the two are
        // always a pair even when the off-target path falls back to the frame image mid-record.
        boolean offTargetPass = offTarget && identity != 0L && offTargetTarget() != null;
        boolean frameImageAttached = gllessTarget == null || !offTargetPass
                || gllessTarget.frameImageAcquireNeeded();
        this.frame.windowFrameImageAttached = frameImageAttached;
        this.immediateWindowBusy = true;
        // The window is committed: count it under the trigger that opened it (flight-c4 census).
        FramePassTimings.noteWindowTrigger(windowTrigger);
        // The E2 census files the window under the cause its entrance stamped (item 695): counted here,
        // where the window is confirmed, so the busy / empty / target-less early returns above are not
        // windows and a window is never filed twice.
        GlDrawWindowCensus.noteWindow(this.pendingGlDrawCause);
        // One snapshot instance serves every window flush; its chain arrays grow only when more pairs appear.
        org.soutalab.facet.vulkan.FramePassTimings.begin("windowSetup");
        GllessFrameTarget.RecordingSnapshot recordingSnapshot;
        try {
            recordingSnapshot = gllessTarget == null ? null
                    : gllessTarget.snapshotRecording(this.windowRecordingSnapshot);
            this.windowRecordingSnapshot = recordingSnapshot;
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("windowSetup");
        }
        try {
            // Retry a pre-submit failure once. Never retry after vkQueueSubmit success/a fence timeout.
            for (int attempt = 0; attempt < 2; attempt++) {
                boolean opened = false;
                try {
                    this.frame.frameSubmitReachedQueue = false;
                    org.soutalab.facet.vulkan.FramePassTimings.begin("wfpBegin");
                    this.frameTarget.beginFrame();
                    org.soutalab.facet.vulkan.FramePassTimings.end("wfpBegin");
                    org.soutalab.facet.vulkan.FramePassTimings.begin("wfpMiddle");
                    opened = true;
                    // What the pair held when the composite sampled it. The composite's own group was drawn in an
                    // earlier window of this frame, so this boundary is the first point after that draw that is not
                    // inside a render pass; a pair that is already the game's picture here means the sample had the
                    // right source, and a pair that is still blank here means the composite read it before the game's
                    // draws landed - two different faults with the same present-time picture.
                    // The frame image at each of the first windows of frame 0, beside the marker clear at the head of
                    // its pass in the same run: "the composite wrote the white it sampled" and "a later window painted
                    // white over it" are the same final picture, and only the per-window state tells them apart.
                    if (((FRAME_CLEAR_MARK && this.frame.frameId == 0L)
                            || (FRAME_AT_WINDOW_FRAME >= 0L && this.frame.frameId == FRAME_AT_WINDOW_FRAME))
                            && this.frameBoundaryProbes < FRAME_AT_WINDOW_LINES
                            && this.frameTarget.colorImage() != 0L) {
                        this.frameBoundaryProbes++;
                        int[] framePixels = this.owner.facet$readImageRectangle(this.frameTarget.colorImage(), 0, 0,
                                this.targetWidth, this.targetHeight);
                        if (framePixels != null) {
                            String frameLine = "FACET_FRAME_AT_WINDOW frame=" + this.frame.frameId
                                    + " afterWindows=" + this.immediateStatistics.immediateWindowsThisFrame()
                                    + " windows=" + this.immediateStatistics.immediateWindows()
                                    + " drawnSoFar=" + this.immediateStatistics.immediateGroupsDrawn()
                                    + " " + PixelSignatures.facet$regionSignature(framePixels, this.targetWidth, this.targetHeight);
                            System.out.println("[Facet] " + frameLine);
                            this.reports.record(frameLine);
                        }
                    }
                    // Every window of frame 0, the centre of the frame image and of the pair, but only the changes are
                    // printed: the splash redraws its framebuffer many times in one presented frame, and the presented
                    // picture is whatever the last of those left. A state trace says which window whitened a frame
                    // image that already held the game's picture, which no single end-of-frame dump can.
                    if (FRAME_CLEAR_MARK && this.frame.frameId == 0L && this.targetWidth > 1024 && this.targetHeight > 1024
                            && this.splashFlipLogs < 240) {
                        long pairImage = this.facet$livePairImage();
                        String frameCentre = this.facet$patchMean(this.frameTarget.colorImage(), 928, 516, 64);
                        String pairCentre = pairImage == 0L ? "none" : this.facet$patchMean(pairImage, 928, 516, 64);
                        if (!frameCentre.equals(this.lastFrameCentre) || !pairCentre.equals(this.lastPairCentre)) {
                            this.lastFrameCentre = frameCentre;
                            this.lastPairCentre = pairCentre;
                            this.splashFlipLogs++;
                            String flipLine = "FACET_SPLASH_FLIP frame=" + this.frame.frameId
                                    + " afterWindows=" + this.immediateStatistics.immediateWindowsThisFrame()
                                    + " windows=" + this.immediateStatistics.immediateWindows()
                                    + " drawnSoFar=" + this.immediateStatistics.immediateGroupsDrawn()
                                    + " frameCentre=" + frameCentre + " pairCentre=" + pairCentre;
                            System.out.println("[Facet] " + flipLine);
                            this.reports.record(flipLine);
                        }
                    }
                    if (this.splashPairAfterCompositeArmed && !this.splashPairAfterCompositeDone) {
                        this.splashPairAfterCompositeDone = true;
                        GllessFrameTarget compositePair = offTargetTarget();
                        // The per-identity pairs landed: the splash's pair is whichever identity it bound, and this
                        // probe is a bounded one-shot, so it reads every chain pair rather than guessing at one.
                        for (Long chainId : compositePair == null
                                ? java.util.Collections.<Long>emptySet()
                                : compositePair.chainPairIdentities()) {
                            long compositeImage = compositePair.chainPairColorImage(chainId.longValue());
                            if (compositeImage == 0L) {
                                continue;
                            }
                            int[] compositePairPixels = this.owner.facet$readImageRectangle(compositeImage,
                                    0, 0, this.targetWidth, this.targetHeight);
                            if (compositePairPixels != null) {
                                String signature = PixelSignatures.facet$regionSignature(compositePairPixels, this.targetWidth,
                                        this.targetHeight);
                                String line = "FACET_SPLASH_PAIRPOST present=" + this.facet$presentCount
                                        + " windows=" + this.immediateStatistics.immediateWindows()
                                        + " windowsThisFrame=" + this.immediateStatistics.immediateWindowsThisFrame()
                                        + " drawnSoFar=" + this.immediateStatistics.immediateGroupsDrawn()
                                        + " pairImage=0x" + Long.toHexString(compositeImage)
                                        + " identity=0x" + Long.toHexString(chainId.longValue())
                                        + " " + signature;
                                System.out.println("[Facet] " + line);
                                this.reports.record(line);
                                java.nio.ByteBuffer pairPostRgba = org.lwjgl.system.MemoryUtil.memAlloc(
                                        this.targetWidth * this.targetHeight * 4);
                                try {
                                    for (int index = 0; index < compositePairPixels.length; index++) {
                                        int value = compositePairPixels[index];
                                        pairPostRgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                                        pairPostRgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                                        pairPostRgba.put(index * 4 + 2, (byte) (value & 0xFF));
                                        pairPostRgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                                    }
                                    VulkanGlTexture.dumpStageImage("splash-pairpost-p" + this.facet$presentCount,
                                            pairPostRgba, this.targetWidth, this.targetHeight);
                                } finally {
                                    org.lwjgl.system.MemoryUtil.memFree(pairPostRgba);
                                }
                            }
                        }
                    }
                    // The box *before* this window's draws, once, so the cube's own coverage is a measured mask rather
                    // than an inference. The copy path reads the same box right after the cube (one readback per frame
                    // is what the menu makes), so the two reads bracket exactly the cube's quads: everything the
                    // difference marks is what the cube painted, and everything it does not mark is what the cube
                    // leaves to whatever the previous frame left there. Bounded to one present and to identity 0.
                    // The splash's own frame image, once, before its first present: the launch splash is a single
                    // colour on screen, and a colour read of the image the present serves is what separates "the
                    // logo quad never reached the image" from "the image is right and the present serves white".
                    if (this.splashProbeCount < 3 && this.facet$presentCount >= 1
                            && this.frameTarget.colorImage() != 0L
                            && MIRROR_DUMP_ON) {
                        this.splashProbeCount++;
                        int[] whole = this.owner.facet$readImageRectangle(this.frameTarget.colorImage(), 0, 0,
                                this.targetWidth, this.targetHeight);
                        if (whole != null) {
                            java.nio.ByteBuffer rgba = org.lwjgl.system.MemoryUtil.memAlloc(
                                    this.targetWidth * this.targetHeight * 4);
                            try {
                                for (int index = 0; index < whole.length; index++) {
                                    int value = whole[index];
                                    rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                                    rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                                    rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                                    rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                                }
                                VulkanGlTexture.dumpStageImage("splash-p" + this.facet$presentCount, rgba,
                                        this.targetWidth, this.targetHeight);
                                // And the same frame the way a viewer shows it: the image is in GL texture order, so
                                // row 0 is the picture's bottom and the plain dump reads upside down. See
                                // dumpStageImageAsPicture for the two defects that misreading produced.
                                VulkanGlTexture.dumpStageImageAsPicture(
                                        "splash-p" + this.facet$presentCount + "-picture", rgba,
                                        this.targetWidth, this.targetHeight);
                                // The pair as well, in the same dump: the splash draws into its own Framebuffer,
                                // whose identity routes to the chain pair, and the composite only carries that image
                                // into the frame image. Two images, two dumps, so "the logo never landed in the pair"
                                // and "it landed and the composite lost it" are told apart by looking.
                                // The default pair too: identity 0's pass may attach either the frame image (what the
                                // present blits) or this pair, and the two rules that name it disagree (routeLabelForBinding
                                // says frame-image, pairLabelForIdentity says default-pair). Task-76 rules the ordering
                                // and the replacement-drop explanations out and leaves exactly this question, so the
                                // probe reads all three images and lets the pictures answer it.
                                // The handles, on one line: the published image the composite samples for GL name 6 and
                                // the pair the splash actually drew into. If they differ, the sample is stale by number
                                // rather than by symptom, and that is the round-232 suspicion stated as a fact.
                                GllessFrameTarget handles = offTargetTarget();
                                long publishedSix = this.presentSwapchain.publishedFrameImages.get(6);
                                boolean publishedIsLivePair = publishedSix != 0L && handles != null
                                        && handles.isChainPairColorImage(publishedSix);
                                StringBuilder chainHandles = new StringBuilder();
                                if (handles != null) {
                                    for (Long chainId : handles.chainPairIdentities()) {
                                        if (chainHandles.length() > 0) {
                                            chainHandles.append(',');
                                        }
                                        chainHandles.append("0x").append(Long.toHexString(chainId.longValue()))
                                                .append("=0x").append(Long.toHexString(
                                                        handles.chainPairColorImage(chainId.longValue())));
                                    }
                                }
                                System.out.println("[Facet] FACET_SPLASH_HANDLES present=" + this.facet$presentCount
                                        + " publishedName6=" + (publishedSix == 0L ? "none"
                                                : "0x" + Long.toHexString(publishedSix))
                                        + " chainPairs=[" + chainHandles + "]"
                                        + " publishedIsLivePair=" + publishedIsLivePair);
                                this.reports.record("FACET_SPLASH_HANDLES present=" + this.facet$presentCount
                                        + " publishedName6=" + (publishedSix == 0L ? "none"
                                                : "0x" + Long.toHexString(publishedSix))
                                        + " chainPairs=[" + chainHandles + "]"
                                        + " defaultPair=" + (handles == null ? "none"
                                                : "0x" + Long.toHexString(handles.offTargetColorImage()))
                                        + " frameImage=0x" + Long.toHexString(this.frameTarget.colorImage())
                                        + " publishedNames=" + this.presentSwapchain.publishedFrameNames());
                                GllessFrameTarget defaultPairTarget = offTargetTarget();
                                long defaultPairImage = defaultPairTarget == null ? 0L
                                        : defaultPairTarget.offTargetColorImage();
                                if (defaultPairImage != 0L) {
                                    int[] defaultPair = this.owner.facet$readImageRectangle(defaultPairImage, 0, 0,
                                            this.targetWidth, this.targetHeight);
                                    if (defaultPair != null) {
                                        java.nio.ByteBuffer defaultRgba = org.lwjgl.system.MemoryUtil.memAlloc(
                                                this.targetWidth * this.targetHeight * 4);
                                        try {
                                            for (int index = 0; index < defaultPair.length; index++) {
                                                int value = defaultPair[index];
                                                defaultRgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                                                defaultRgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                                                defaultRgba.put(index * 4 + 2, (byte) (value & 0xFF));
                                                defaultRgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                                            }
                                            VulkanGlTexture.dumpStageImage(
                                                    "splash-default-p" + this.facet$presentCount, defaultRgba,
                                                    this.targetWidth, this.targetHeight);
                                        } finally {
                                            org.lwjgl.system.MemoryUtil.memFree(defaultRgba);
                                        }
                                    }
                                }
                                GllessFrameTarget gllessSplash = offTargetTarget();
                                for (Long chainId : gllessSplash == null
                                        ? java.util.Collections.<Long>emptySet()
                                        : gllessSplash.chainPairIdentities()) {
                                    long splashPairImage = gllessSplash.chainPairColorImage(chainId.longValue());
                                    if (splashPairImage == 0L) {
                                        continue;
                                    }
                                    int[] pair = this.owner.facet$readImageRectangle(splashPairImage, 0, 0,
                                            this.targetWidth, this.targetHeight);
                                    if (pair != null) {
                                        java.nio.ByteBuffer pairRgba = org.lwjgl.system.MemoryUtil.memAlloc(
                                                this.targetWidth * this.targetHeight * 4);
                                        try {
                                            for (int index = 0; index < pair.length; index++) {
                                                int value = pair[index];
                                                pairRgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                                                pairRgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                                                pairRgba.put(index * 4 + 2, (byte) (value & 0xFF));
                                                pairRgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                                            }
                                            VulkanGlTexture.dumpStageImage("splash-pair-p" + this.facet$presentCount,
                                                    pairRgba, this.targetWidth, this.targetHeight);
                                        } finally {
                                            org.lwjgl.system.MemoryUtil.memFree(pairRgba);
                                        }
                                    }
                                }
                                this.reports.record("splash-time frame image dumped at present " + this.facet$presentCount
                                        + " (FACET_SPLASH_PROBE)");
                            } finally {
                                org.lwjgl.system.MemoryUtil.memFree(rgba);
                            }
                        }
                    }
                    if (!this.boxPreProbeDone && this.frame.frameId == 0L && this.targetRegistry.currentIdentity() == 0L
                            && this.frameTarget.colorImage() != 0L
                            && MIRROR_DUMP_ON
                            && this.facet$presentCount >= 100) {
                        this.boxPreProbeDone = true;
                        // Both ends of the picture's vertical axis: the panorama's own NDC y is positive in the
                        // renderer's arithmetic (0.25..3.12 for the six faces) while the image is in GL texture order
                        // (row 0 is the picture's bottom) and the copy reads rows 0..256. If the cube lands in the
                        // other half, the box the copy reads is never repainted by it - which is what the 0.9%
                        // measurement says - and the two dumps are what tells those two apart.
                        for (int band : new int[] {0, this.targetHeight - 256}) {
                        int[] box = this.owner.facet$readImageRectangle(this.frameTarget.colorImage(), 0, band, 256, 256);
                        if (box != null) {
                            java.nio.ByteBuffer rgba =
                                    org.lwjgl.system.MemoryUtil.memAlloc(256 * 256 * 4);
                            try {
                                for (int index = 0; index < box.length; index++) {
                                    int value = box[index];
                                    rgba.put(index * 4, (byte) ((value >> 16) & 0xFF));
                                    rgba.put(index * 4 + 1, (byte) ((value >> 8) & 0xFF));
                                    rgba.put(index * 4 + 2, (byte) (value & 0xFF));
                                    rgba.put(index * 4 + 3, (byte) ((value >>> 24) & 0xFF));
                                }
                                VulkanGlTexture.dumpStageImage("boxpre-" + band + "-p" + this.facet$presentCount,
                                        rgba, 256, 256);
                                this.reports.record("box-before-the-cube dumped at present " + this.facet$presentCount
                                        + " band=" + band + " (FACET_BOX_PRE)");
                            } finally {
                                org.lwjgl.system.MemoryUtil.memFree(rgba);
                            }
                        }
                        }
                    }
                    this.windowOpen = true;
                    long wsCommandsMark = WINDOW_SPLIT ? System.nanoTime() : 0L;
                    this.frame.beginFrame(false);
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        if (WINDOW_SPLIT) {
                            long now = System.nanoTime();
                            this.wsCommandsNanos += now - wsCommandsMark;
                            this.wsMark = now;
                        }
                        // The acquire barriers advance owner state that only a submission makes true - the first
                        // transition, the consumed clear, both layouts and both pairs' acquired flags. A record that is
                        // discarded before it reaches the queue must put that state back, or the re-record skips the
                        // transition and the clear it already consumed (BH-26).
                        try {
                            org.soutalab.facet.vulkan.FramePassTimings.end("wfpMiddle");
                            org.soutalab.facet.vulkan.FramePassTimings.begin("winBarrier");
                            this.frame.gpuMark("pre-acq2");
                            if (gllessTarget != null) {
                                gllessTarget.recordAcquireBarriers(this.frame.commandBuffer, frameImageAttached);
                            } else {
                                this.frameTarget.recordAcquireBarriers(this.frame.commandBuffer);
                            }
                            this.frame.gpuMark("acq2");
                            if (WINDOW_SPLIT) {
                                long now = System.nanoTime();
                                this.wsAcquireNanos += now - this.wsMark;
                                this.wsMark = now;
                            }
                            org.soutalab.facet.vulkan.FramePassTimings.end("winBarrier");
                            org.soutalab.facet.vulkan.FramePassTimings.begin("winRecord");
                            // S2 of the fixed template: the window's immediate groups
                            // record into the frame's main stage.
                            this.frame.markStage(FrameCoordinator.Stage.MAIN_RENDER);
                            long windowRecordStarted = System.nanoTime();
                            recordImmediateOnlyPass(stack);
                            long windowRecordTook = System.nanoTime() - windowRecordStarted;
                            this.windowRecordNanos += windowRecordTook;
                            FrameBudgetTimings.addRecord(windowRecordTook);
                            this.windowRecords++;
                            int arm = this.abBaselineArm ? 1 : 0;
                            this.windowRecordNanosByArm[arm] += windowRecordTook;
                            this.windowRecordsByArm[arm]++;
                            org.soutalab.facet.vulkan.FramePassTimings.end("winRecord");
                            org.soutalab.facet.vulkan.FramePassTimings.begin("winBarrier");
                            if (WINDOW_SPLIT) {
                                this.wsMark = System.nanoTime();
                            }
                            if (gllessTarget != null) {
                                gllessTarget.recordReleaseBarriers(this.frame.commandBuffer,
                                        this.frame.windowFrameImageAttached);
                            } else {
                                this.frameTarget.recordReleaseBarriers(this.frame.commandBuffer);
                            }
                            if (WINDOW_SPLIT) {
                                long now = System.nanoTime();
                                this.wsReleaseNanos += now - this.wsMark;
                            }
                            org.soutalab.facet.vulkan.FramePassTimings.end("winBarrier");
                        } catch (RuntimeException | LinkageError recordError) {
                            if (gllessTarget != null) {
                                gllessTarget.rollbackRecording(recordingSnapshot);
                            }
                            throw recordError;
                        }
                    }
                    org.soutalab.facet.vulkan.FramePassTimings.begin("winSubmit");
                    org.soutalab.facet.vulkan.FrameCoordinator.Submission submission =
                            this.frame.submitCommands();
                    org.soutalab.facet.vulkan.FramePassTimings.end("winSubmit");
                    // No drain here: the submission is queued and its semaphore contract is complete, so endFrame
                    // does not need the GPU to have finished - the wait used to be bookkeeping, and the poll keeps
                    // that bookkeeping without paying a queue-wide wait for it. Whatever is confirmed frees what its
                    // sequence covers; this window's own confirmation arrives at the next poll or at the bounded
                    // wait the next reuse of its slot pays.
                    //
                    // A window whose submission stayed in the frame's own recording (RECORDED) put nothing on the
                    // queue, so this poll cannot confirm anything the previous poll did not already see: the
                    // confirmation is lazy by construction and the next frame's begin polls. Measured on the KPI
                    // scene (leg r15split-amd, 2026-11-07), the GTCEu bloom chain's 15 windows a frame made this the
                    // window's largest unnamed item - 20.6 polls a frame, each a vkGetFenceStatus per pending slot,
                    // for a queue that had not been given anything since the frame opened.
                    org.soutalab.facet.vulkan.FramePassTimings.begin("winEnd");
                    if (facet$windowPollNeeded(submission)) {
                        this.frame.facet$pollCompletedSlots();
                    }
                    this.frameTarget.endFrame();
                    org.soutalab.facet.vulkan.FramePassTimings.end("winEnd");
                    opened = false;
                    this.terrainStatistics.notePassSubmissions();
                    this.immediateStatistics.noteImmediateWindows();
                    this.immediateStatistics.noteImmediateWindowsThisFrame();
                    // Who owns "a frame reached the queue": for a window that drew the window's own picture in a
                    // phase with no frame lifecycle - the splash and loading screens - that window IS the frame, and
                    // the submission just made is what the present takes. Without this the present skipped every
                    // loading frame with "no completed frame waiting" until a world or menu frame submit happened,
                    // which is the measured white phase at startup (the picture was in the frame image the whole
                    // time). The frame submit path stays the owner for real frames: this fires only for identity 0
                    // (the window) and only before a main framebuffer is adopted.
                    if (identity == 0L && this.targetRegistry.mainIdentity() == Long.MIN_VALUE) {
                        this.frame.lastFrameReachedQueue = true;
                        this.targetStatistics.noteWindowFramesMarkedPresentable();
                    }
                    if (offTarget) {
                        this.offTargetDrawnByTarget.put(identity, this.offTargetDrawnByTarget.get(identity) + 1);
                        this.targetStatistics.noteOffTargetCopiedBack(); // completed bridge return, not an empty offscreen copy
                        if (this.textureRegistry != null) {
                            this.textureRegistry.invalidateRenderedTexture(
                                    offTargetRenderedTextureName(identity, this.publishedTextures));
                        }
                    }
                    return;
                } catch (RuntimeException | LinkageError error) {
                    if (this.frame.frameSubmitReachedQueue || this.frame.scheduler.isPending(this.frame.frameSlot) || this.frame.gpuStalled) {
                        this.frame.noteStalled(); // no reset/retire/GL fallback while the GPU may own these resources
                        throw error;
                    }
                    // No queue submission: reset the failed attempt and restore recorded groups before releasing GL's semaphore.
                    FrameCoordinator.check(vkResetCommandBuffer(this.frame.commandBuffer, VK_COMMAND_BUFFER_RESET_RELEASE_RESOURCES_BIT),
                            "vkResetCommandBuffer(abort)");
                    // The reset discards the push constants the cache believes are still in this buffer.
                    VulkanPushCache.SHARED.invalidate();
                    this.frame.commandState.reset();
                    // The reset discards the recording: a new recording epoch (INV-2c).
                    this.recordingEpoch++;
                // A mid-frame reset discards the frame buffer too: the unified flag must not
                // describe a buffer whose next begin thinks it is still recording.
                this.frame.frameBufferOpen = false;
                    // BH-26: this recording is discarded before the queue ever saw it, and the recovery below
                    // re-records the acquire and release barriers on a fresh command buffer. Put the owner state back
                    // first, or the second recording sees the first one's consumption - the first transition, the
                    // consumed clear, the layouts - and skips the barrier the frame needs.
                    if (gllessTarget != null) {
                        gllessTarget.rollbackRecording(recordingSnapshot);
                    }
                    for (ImmediateGroup group : this.frame.recordedImmediateGroups) {
                        int batches = group.batches;
                        // An exempt group (flight A1) was never counted at accept, so putting it back must not
                        // put its indices in either - the re-add restores the pre-record count, nothing more.
                        if (!group.indexFlushExempt) {
                            this.pendingImmediateIndices += group.mesh.indexCount();
                        }
                        this.immediateStatistics.addImmediateRecordedBatches(-(batches));
                        if (group.target != this.targetRegistry.mainIdentity()) this.offTargetRecordedBatches -= batches;
                    }
                    this.groupQueueMutation++;
                    this.immediateGroups.addAll(0, this.frame.recordedImmediateGroups);
                    this.frame.recordedImmediateGroups.clear();
                    if (opened) {
                        this.frame.beginFrame(false);
                        this.frame.gpuMark("pre-acq3");
                        this.frameTarget.recordAcquireBarriers(this.frame.commandBuffer);
                        this.frame.gpuMark("acq3");
                        this.frameTarget.recordReleaseBarriers(this.frame.commandBuffer);
                        this.frame.submitCommands();
                        // The recovery submission is waited on its own slot - bounded, and the only completion the
                        // endFrame below needs confirmed before the frame may close.
                        if (!this.frame.waitForSlot(this.frame.frameSlot)) {
                            throw new IllegalStateException("bridge recovery did not complete", error);
                        }
                        this.frameTarget.endFrame();
                    }
                    if (attempt == 1) {
                        // Bounded, not latched (task-60). Two failed flushes of one window are the window's problem,
                        // not evidence that the device stopped: the wait counters of the leg this was measured on
                        // read submitTimeouts=0 and a 6 ms worst bootstrap wait, and no fence timeout was recorded.
                        // The window's groups are dropped and counted, the frame is abandoned, and the next frame
                        // tries again. gpuStalled stays reachable from the wait-timeout paths, which is where a
                        // device that has genuinely stopped is detected, and stallOrigin names that origin separately.
                        this.targetStatistics.noteWindowFlushFailures();
                        this.lastWindowFlushFailure = describeWithOrigin(error);
                        this.targetStatistics.setWindowFlushFailureFrame(this.frame.frameId);
                        // Retained, not dropped, and this is the site the measurement actually reaches: the abort
                        // branch above has already taken the recording's counters off and re-queued it, so everything
                        // still queued here is a group that has not been drawn. Clearing it is what erased every
                        // entity and held-item batch of the window - id4 33 accepted / 0 drawn, id9 228 / 0 - while the
                        // per-format histogram has no loss column to show it. The frame is abandoned either way, so
                        // the next attempt re-records these groups; a group is now drawn, retained or counted.
                        int retained = 0;
                        for (ImmediateGroup group : this.immediateGroups) {
                            retained += group.batches;
                        }
// An abandoned frame is not "the frame is still recording": the flag must not route the
// next beginCommands into the buffer whose recording the abandon just discards.
this.frame.frameBufferOpen = false;
                        // The abandoned frame's pack seat closes with it (D7 seat ruling:
                        // endNativeFrame on every exit path, abandon included).
                        org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                                org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.ABANDON);
                        // The Lane 3 frame publication closes with it (same all-exit discipline).
                        DirectGlFrameBridge.unbindFrame();
                        // The recording has to be unwound with the flag, or the state keeps saying "recording"
                        // while no frame buffer owns it. The recovery submission above is either deferred
                        // (the unified buffer: submitCommands() returns RECORDED without ending the buffer) or was
                        // waited on its own slot, so the buffer is not in flight and may be reset here. Without
                        // this the next ordering flush met `recording() && !frameBufferOpen` and threw "nested
                        // immediate command recording", dropping every batch it held: measured on RLCraft (leg
                        // w-rlcraft-amd, r126) as one double window-flush failure at frame 2 followed by four
                        // nested ordering flushes at frames 3-4 that dropped 2,050 accepted batches.
                        if (this.frame.commandBuffer != null && this.frame.commandState.recording()) {
                            FrameCoordinator.check(vkResetCommandBuffer(this.frame.commandBuffer,
                                    VK_COMMAND_BUFFER_RESET_RELEASE_RESOURCES_BIT),
                                    "vkResetCommandBuffer(abandoned window)");
                            // The reset discards the push constants the cache believes are still in this buffer.
                            VulkanPushCache.SHARED.invalidate();
                            this.frame.commandState.reset();
                            // The reset discards the recording: a new recording epoch (INV-2c).
                            this.recordingEpoch++;
                            this.abandonedWindowRecordings++;
                        }
                        this.targetStatistics.addWindowFlushRetainedBatches(retained);
                        this.frameTarget.abandonFrame("accepted geometry retained");
                        this.reports.record("window flush failed twice at frame " + this.frame.frameId + " ("
                                + this.lastWindowFlushFailure + "); retained " + retained
                                + " accepted batches, none dropped, the next frame retries (windowFlushFailures="
                                + this.targetStatistics.windowFlushFailures()
                                + ", abandonedRecordings=" + this.abandonedWindowRecordings + ")");
                        return;
                    }
                    this.immediateStatistics.noteImmediateRetryCount();
                    this.reports.record("retrying unsubmitted immediate window: " + describe(error));
                } finally { this.windowOpen = false; }
            }
        } finally { this.immediateWindowBusy = false; }
    }


    /**
     * {@return whether a light map mirror holding whole content is held}, re-taking it when it is not.
     * <p>
     * The callers used to test the field for {@code null}, which is the weaker question: a mirror whose supply failed
     * is an image no upload ever filled, and it is exactly the state in which the owner's pixels have to be asked for
     * again. The answer is the field's content, not its existence, so the descriptor decision and the model path see
     * the same rule the terrain pass does.
     */
    boolean ensureUsableLightmap() {
        if (this.lightmapTexture == null || !this.lightmapTexture.hasFullContent()) {
            ensureLightmapMirror();
        }
        return this.lightmapTexture != null && this.lightmapTexture.hasFullContent();
    }


    /** Bounded stage marker for the light map mirror's establishment. */


    /** Bounded stage counter for the light map mirror. */


    /** Bounded failure counter for the light map mirror. */
    int facet$lightmapFailures;


    /** Bounded fallback counter for the light map mirror. */
    int facet$lightmapFallbacks;

    /** The last answer to the draw-framebuffer query, and the bind serial it was taken at. */
    int cachedDrawFramebuffer;

    long cachedDrawFramebufferSerial = Long.MIN_VALUE;


    /**
     * {@return the bound draw framebuffer}, asked of GL only when a bind has happened since the last answer.
     * <p>
     * This is asked once per offered batch (~280 a frame) and each answer is a {@code glGetInteger} - a driver query
     * taken through the stub's trampoline under GL-less, and profiled at 7.6% of everything that runs inside the accept
     * path. The answer cannot change without a {@code glBindFramebuffer}, so the stub's bind serial is the cache key:
     * a stale answer is impossible while the serial is unchanged, and one bind invalidates it.
     */
    int drawFramebufferBinding() {
        long serial = FramebufferBindings.current().bindSerial();
        if (serial < 0L) {
            // No stub installed: the bridge owns a real GL context and there is nothing to cache against.
            return org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        }
        // With a stub, the answer is its own field: the query would travel the GL entry path only to read the same
        // value. The real-GL shape below stays for a renderer without the stub.
        int direct = FramebufferBindings.current().drawFramebuffer();
        if (direct >= 0) {
            return direct;
        }
        if (serial != this.cachedDrawFramebufferSerial) {
            this.cachedDrawFramebuffer = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
            this.cachedDrawFramebufferSerial = serial;
        }
        return this.cachedDrawFramebuffer;
    }

    boolean supportedImmediateTarget() {
        // Every condition names itself. One shared message covered all five and could not say which one refused, which is
        // how 870 format-2 refusals in a run stayed unnamed (measured: the stage marker said this gate, and the tally
        // still read "unrecorded").
        int fbo = drawFramebufferBinding();
        boolean sharedComposite = false;
        if (fbo == 0) {
            // No GL framebuffers exist under the stub, so every default-framebuffer draw - the world pass, menus, the
            // composite, overlays - lands in the owned image. This is that path and it must keep taking them.
            //
            // It was briefly changed to refuse them, on the theory that the finished-frame composite was being fed to
            // the entity-outline chain's off-target pair. The theory was wrong about the consequence and the change
            // froze every GL-less picture: the presented frame stopped advancing after world frame 3 while the run
            // still reported 63097 completed groups and successful presents, and the same frozen image (identical
            // sha256) appeared even with the glyph draws refused - so it was not caused by any one batch, it was the
            // world's own route into the image being refused.
            //
            // The defect that theory was reaching for was real and has since been fixed where it belonged, not here:
            // the two off-target pairs are split by identity (GllessFrameTarget's defaultPair for identity 0 and
            // chainPairs for the game's own framebuffers, de8233fdb), so the outline chain's input is the silhouette
            // the game drew rather than a copy of the finished frame. Measured on leg r44a-glow (AMD RX 6400, static
            // stack, keepEntities+captureEntities+glowEntities): postChains=149 postPasses=596 postAdopted=1, the
            // silhouette flushed 49 groups a frame into the chain's identity, nativeFramebufferComposites=168, and
            // the presented dump shows the white outline around the creeper, the zombie and the spider. This branch
            // therefore stays as it is: the default-framebuffer draw is the world's own route into the image.
            this.defaultFramebufferCompositesTaken++;
            sharedComposite = true;
            this.immediateLastRefusal = "taken: the glless default-framebuffer draw goes into the owned image";
        }
        // There used to be an `else if (fbo == 0)` here that redirected the default-framebuffer composite to the shared
        // image through adoptableFramebuffer(). It could not run: the branch above takes every fbo == 0 case, so the
        // redirect's body was unreachable while its comment read as if the redirect existed. The two branches wanted
        // the same thing - the composite's pixels in the image the next present shows - and the branch above already
        // does it, so the dead one is gone rather than reordered. adoptableFramebuffer() stays on the backend for the
        // adoption path that does use it (facet$adoptableFramebuffer).
        int[] viewport = currentViewport();
        if (viewport[0] < 0 || viewport[1] < 0) {
            this.immediateLastRefusal = "target: the viewport origin is " + viewport[0] + "," + viewport[1];
            return false;
        }
        // The composite redirected above already proved the shared target exists and matches: asking ensureFrameTarget()
        // again would re-read the bound GL framebuffer - still the default one - and refuse on what the redirect just
        // decided. The framebuffer violation below is equally about the bound object, so it is skipped the same way.
        boolean targetReady = sharedComposite
                ? this.frameTarget != null && this.frameTarget.matches(this.targetWidth, this.targetHeight)
                : this.owner.ensureFrameTarget();
        if (!targetReady) {
            this.immediateLastRefusal = "target: no frame target for " + this.targetWidth + "x" + this.targetHeight;
            return false;
        }
        // A GL viewport is a rectangle of the drawable, and any rectangle inside it is legal - the renderer applies it
        // as a Vulkan viewport and scissor rather than refusing the batch. Refusing was what kept the loading screen and
        // the main menu's panorama out of the frame: those are 256x256 draws made into the window (measured: drawFbo=0,
        // viewport 256x256, default framebuffer bound, `GuiMainMenu.renderSkybox` and Forge's splash), and every one of
        // them was answered "the viewport is 256x256, the target is 1280x720". Only a rectangle that does not fit inside
        // the target stays a refusal, with the numbers on the line: a viewport wider than the drawable is not something
        // to clip silently. (Measured and named, not fixed here: the game asks for 1281x720 on a 1280x720 target in the
        // frames before the world exists, which this rule still refuses.)
        if (viewport[2] <= 0 || viewport[3] <= 0) {
            this.immediateLastRefusal = "target: the viewport " + viewport[0] + "," + viewport[1] + " "
                    + viewport[2] + "x" + viewport[3] + " has no area";
            return false;
        }
        // A viewport larger than the target is legal in GL - it is clipped at rasterization - and it happens here: the
        // GUI-stage composite is drawn at ScaledResolution.getScaledWidth() * getScaleFactor() = 427 * 3 = 1281 columns
        // on a 1280-wide target (Minecraft.java:1007, measured by the projection worker). It is applied clipped to the
        // target rather than refused, because the alternative is a GUI stage drawn by nobody. The clip itself lives in
        // facet$setGroupViewport, which is where the group's rectangle becomes the Vulkan viewport and scissor.

        if (!sharedComposite) {
            String violation = this.frameTarget.currentFramebufferViolation();
            if (violation != null) {
                this.immediateLastRefusal = "target: " + violation;
                return false;
            }
        }
        return true;
    }


    /**
     * A prepared material, memoised by the three things that decide it.
     * <p>
     * The accept path resolves a material for every batch - about 1150 of them a frame against roughly 194 distinct
     * materials - and the resolution reaches the pipeline table, the texture registry and the pass layout. A batch's
     * material is a pure function of the vertex format, the bound texture name and the state key, so a direct-mapped
     * table of the last resolution of each triple answers most asks without repeating that walk. The table is emptied
     * when the pass changes, because the pipeline is chosen for the pass.
     * <p>
     * {@link PreparedImmediate} is final-fielded, so sharing one instance between two groups changes nothing a draw
     * reads.
     */
    PreparedImmediate prepareImmediate(int format, int textureId, long key, int[] state) {
        return prepareImmediate(format, textureId, key, state, null, false);
    }


    /**
     * {@return how many colour targets the framebuffer a prepare is being made for attaches}: the main
     * framebuffer's one, and for a mod's own framebuffer the publication record's count - the same record
     * the window sizes its pass from, so the pipeline and the pass cannot disagree about the target.
     * Seated here from the retired {@code ModPrograms} (ruling step 5): the standard prepare path reads it
     * for every batch, so it was never mod-program machinery.
     */
    int facet$currentTargetColors() {
        long identity = this.currentFramebufferIdentity;
        if (identity == this.targetRegistry.mainIdentity()) {
            return 1;
        }
        return Math.max(1, this.publishedTextures.colorAttachmentCount(identity));
    }


    /**
     * {@return whether a published colour name's image is stale}: the name was published over the frame
     * target's own colour image - the publication carries neither a chain-pair owner nor a depth record,
     * the two records that give a publication another liveness source - and the image it names is no
     * longer either live colour image the target holds (the frame image, or the off-target image).
     * This is the liveness rule {@link #facet$pruneStalePublishedNames} applies when it
     * runs; the resolutions that read the published table cannot wait for that walk, because the walk's
     * trigger does not watch the frame image and the borrowed swapchain image rotates under the
     * published name every frame. Static and pure so the rule is pinned without a device. Seated here
     * from the retired {@code ModPrograms} (ruling step 5, the stale-publication KEEP).
     */
    static boolean facet$staleFramePublication(long publishedImage, long frameColorImage,
            long offTargetColorImage, long publishedIdentity, long publishedDepthKey) {
        return publishedImage != 0L && publishedDepthKey == 0L && publishedIdentity == Long.MIN_VALUE
                && publishedImage != frameColorImage && publishedImage != offTargetColorImage;
    }


    /**
     * Whether a sampled name stands for a framebuffer's image while nothing can publish that
     * image for it: the stub's attachment table records the name as some framebuffer's colour
     * attachment (so the name's own mirror is not its content - the content is whatever the
     * framebuffer's draws produced), yet no identity record answers for the name and nothing is
     * published under it. The three inputs are the facts the two sampling gates already read:
     * the published image under the name, the identity the reverse map answers, and the
     * framebuffer the attachment table names (0 when the name is no attachment at all - an
     * ordinary texture, whose mirror IS its content and which is therefore not a fallback).
     * Static and pure so the rule is pinned without a device.
     */
    static boolean facet$unknownIdentityMirror(long publishedImage, long identity,
            int attachmentFramebuffer) {
        return publishedImage == 0L && identity == Long.MIN_VALUE && attachmentFramebuffer != 0;
    }


    /**
     * Counts one group that will sample a name's own mirror under the
     * {@link #facet$unknownIdentityMirror} condition, and names the first few in the log.
     * <p>
     * The fallback itself is kept, deliberately: a name sampled before its framebuffer was ever
     * bound has the mirror as its true content (nothing was drawn into the framebuffer yet), so
     * refusing the batch would punch a hole where GL draws the allocation. What changes is that
     * the substitution is no longer silent - the tally rides the verification line beside
     * {@code prepareDescriptorFailures}, so a run where a real target's draws are being missed
     * can be told from a run where mods merely sample fresh attachments.
     */
    void facet$noteUnknownIdentityMirrorFallback(int glTextureName, String gate) {
        this.unknownIdentityMirrorFallbacks++;
        if (this.unknownIdentityMirrorLogs < 8) {
            this.unknownIdentityMirrorLogs++;
            System.out.println("[Facet] FACET_UNKNOWN_IDENTITY_MIRROR name=" + glTextureName
                    + " gate=" + gate
                    + " framebuffer=" + FramebufferAttachmentTable.current()
                            .framebufferForColorTexture(glTextureName)
                    + " (a framebuffer's colour attachment with no identity record;"
                    + " the group samples the name's own mirror)");
        }
    }


    /**
     * {@link #prepareImmediate(int, int, long, int[])} with the texture's wrapper already resolved by the caller.
     * <p>
     * The accept path resolves the bound name before its merge decision (the predicate's identity term needs the
     * wrapper) and the supply it runs in between never replaces a wrapper: {@code facet$supplyMirror} creates one
     * only when the name had none or had never received its full content, and {@code facet$refreshRawWrites}
     * uploads into the wrapper it is given. So for every batch whose mirror was already complete, the lookup here
     * asked the registry the same question a second time in the same offer. The registry serves ~636 lookups a frame
     * on the shipped profile (leg r40a-census: {@code memo[hits=4240645 misses=290341]} over 7,118 frames) for ~237
     * offers, and a miss is the whole capture path, so the redundant ask is not free even when the memo answers it.
     * <p>
     * {@code liveKnown} is the caller's statement that nothing between its lookup and this call could have replaced
     * the wrapper; when it is false the lookup happens here exactly as before.
     */
    PreparedImmediate prepareImmediate(int format, int textureId, long key, int[] state,
            org.soutalab.facet.vulkan.VulkanGlTexture knownLive, boolean liveKnown) {
        facet$ensurePipelinePrewarm();
        Object pass = null;
        this.prepareCacheCalls++;
        // The format class of the target this batch was offered for (QUEUE 404, S4): folded into the key so
        // the pipeline caches and this cache tell classes apart, and handed to the uncached path so the
        // pipeline is built against a pass of that class. The batch's group key is not folded - the fold
        // happens here, at the pipeline boundary only, so groups do not split by class. For the default
        // class the fold is the identity and the pass choice is the one this code always made (rule R6).
        TargetFormatClass pairClass = facet$currentPairFormatClass();
        // The target's colour count, from the publication record: a multi-target window's pass
        // attaches that many colours, and the pipeline is built against that count's pass, so the
        // count is part of what a prepared material depends on and folds into the key beside the class.
        int targetColors = facet$currentTargetColors();
        long effectiveKey = facet$pipelineColorKey(facet$pipelineKey(key, pairClass.ordinal()),
                targetColors);
        // Keyed by the pass and by the texture's live wrapper key (view + generation), each held per slot. The first
        // version cleared the whole cache on every pass change and hashed the texture's upload serial - which an
        // animated atlas moves every tick - so half the asks missed (633,773 hits of 1,305,294 calls, 24,415 resets
        // in 12,213 frames). A prepared material only depends on the pass's render pass and on the image's view: new
        // pixels in the same image keep the descriptor valid, and a replaced image changes the wrapper key. A texture
        // whose mirror is not complete yet is never cached, so the supply inside the uncached path still runs for it.
        //
        // The lookup below is handed to the uncached path rather than made a second time there. Round 6 made the memo
        // store only positive answers, so for a name whose mirror is not complete - the population that is refused
        // rather than drawn - the memo answers nothing and a full lookup is what this call performs; the uncached path
        // then resolved the same name again, and its only contribution was to observe the deferral gate the first
        // lookup had written one statement earlier. Nothing between the two calls mutates the registry (same thread),
        // so the answer cannot have changed: the uncached path asks the registry again only where it publishes a
        // framebuffer image, which is a table write and therefore a different question.
        boolean resolvedKnown = textureId > 0 && this.textureRegistry != null;
        org.soutalab.facet.vulkan.VulkanGlTexture live = liveKnown
                ? knownLive
                : (resolvedKnown ? this.owner.facet$registry().get(textureId) : null);
        if (textureId > 0 && (live == null || !live.hasFullContent())) {
            return prepareImmediateUncached(format, textureId, effectiveKey, state, live, resolvedKnown,
                    pairClass, targetColors);
        }
        long textureKey = live == null ? 0L : live.key();
        // The lit families' descriptors also name the light map, which a resource reload replaces.
        long lightKey = this.lightmapTexture == null ? 0L : this.lightmapTexture.key();
        long mix = (((long) format) * 0x9E3779B97F4A7C15L)
                ^ (((long) textureId) * 0xC2B2AE3D27D4EB4FL)
                ^ (effectiveKey * 0x165667B19E3779F9L)
                ^ (textureKey * 0x27D4EB2F165667C5L)
                ^ ((long) System.identityHashCode(pass) * 0x94D049BB133111EBL)
                ^ (lightKey * 0xBF58476D1CE4E5B9L);
        int slot = (int) (mix >>> (64 - PREPARE_CACHE_BITS));
        // One array of entries rather than seven parallel arrays. The seven-array form read the same slot index out
        // of seven different arrays, so a lookup touched seven cache lines to answer one question - and this lookup
        // runs once per slow-path offer (~129 a frame) inside a method the batch-timing census puts at 493 ns. The
        // entry holds the six key fields and the value together, so a hit is one array load and one object.
        PrepareCacheEntry entry = this.prepareCache[slot];
        if (facet$prepareCacheHit(entry, pass, format, textureId, effectiveKey, textureKey, lightKey)) {
            this.prepareCacheHits++;
            return entry.value;
        }
        PreparedImmediate prepared = prepareImmediateUncached(format, textureId, effectiveKey, state, live,
                resolvedKnown, pairClass, targetColors);
        // A material the pipeline resolution served through the prewarm's fallback pipeline is
        // transient: storing it would keep the batch on the family's standard pipeline after
        // its exact pipeline lands in the branch cache.
        boolean fallback = this.facet$lastPrepareWasFallback;
        this.facet$lastPrepareWasFallback = false;
        if (prepared != null && !fallback) {
            if (entry == null) {
                entry = new PrepareCacheEntry();
                this.prepareCache[slot] = entry;
            }
            entry.pass = pass;
            entry.format = format;
            entry.textureId = textureId;
            entry.key = effectiveKey;
            entry.textureKey = textureKey;
            entry.lightKey = lightKey;
            entry.value = prepared;
        }
        return prepared;
    }


    /**
     * One prepared-material cache slot: the six inputs the answer depends on, plus the answer.
     * <p>
     * A plain mutable holder rather than a record: the table is direct-mapped and a slot is overwritten in place, so
     * the point is that the six comparisons and the value share one object instead of seven arrays. The fields are
     * package-private and the class is static and final so the JIT sees plain field loads with no accessor calls.
     */
    static final class PrepareCacheEntry {
        Object pass;
        int format;
        int textureId;
        long key;
        long textureKey;
        long lightKey;
        PreparedImmediate value;
    }


    /**
     * Whether a slot answers exactly this question - all six inputs equal, and a value to return.
     * <p>
     * Extracted so the predicate can be exercised without a device, the same shape as
     * {@link #facet$stateKeyCacheHit}: the table needs a context, but "which inputs make a hit" is a comparison, and
     * a green test here is not evidence that a material was reused. Every field is compared because every field is an
     * input: the pass decides the render pass the pipeline was built against, the format and the state key decide the
     * pipeline, the texture id and its wrapper key decide the descriptor, and the light map key decides the lit
     * families' descriptor. Dropping any one of them would return a material built for a different draw.
     */
    static boolean facet$prepareCacheHit(PrepareCacheEntry entry, Object pass, int format, int textureId,
            long key, long textureKey, long lightKey) {
        return entry != null
                && entry.value != null
                && entry.pass == pass
                && entry.format == format
                && entry.textureId == textureId
                && entry.key == key
                && entry.textureKey == textureKey
                && entry.lightKey == lightKey;
    }


    /**
     * 1024 entries, direct-mapped: a world frame asks for about 194 distinct materials, and 256 slots put that
     * population at a 76% load factor - two materials that hash to one slot evict each other on every frame, so the
     * table thrashes even though nothing new is being asked for. The census read 111,415 hits of 117,710 calls
     * (5.4% misses) against ~194 live materials, and a miss is not a lookup: it is the whole uncached path (pipeline
     * lookup, registry lookup, the framebuffer-attachment probes and the descriptor resolution). 1024 slots put the
     * same population at 19%, where a collision is rare rather than structural.
     * <p>
     * {@code -Dfacet.vulkan.prepareCacheBits=8} restores the old 256-slot table, so the same JAR can be run twice
     * and the two arms differ in the table and nothing else. Bounded to 6..12: below 6 the table is smaller than the
     * live population, above 12 the arrays are larger than the win is worth.
     */
    static final int PREPARE_CACHE_BITS =
            Math.max(6, Math.min(12, Integer.getInteger("facet.vulkan.prepareCacheBits", 10).intValue()));

    static final int PREPARE_CACHE_SIZE = 1 << PREPARE_CACHE_BITS;

    /**
     * The table itself: one entry per slot, holding the six key fields and the prepared material together.
     * <p>
     * It used to be seven parallel arrays indexed by the same slot, which meant a lookup read seven cache lines to
     * answer one question. The entry is allocated on the first store into its slot and then overwritten in place, so
     * the steady state allocates nothing.
     */
    final PrepareCacheEntry[] prepareCache = new PrepareCacheEntry[PREPARE_CACHE_SIZE];

    long prepareCacheHits;

    long prepareCacheCalls;


    /**
     * {@return the prepare cache census, as {@code hits/calls}}, with the table's size beside it.
     * <p>
     * The size is part of the census because the same JAR can be run at two sizes ({@code prepareCacheBits}) and a
     * hit rate without the table it was measured on cannot be compared with another arm's.
     */
    String prepareCacheSummary() {
        return this.prepareCacheHits + "/" + this.prepareCacheCalls + "@" + PREPARE_CACHE_SIZE;
    }


    /**
     * Resolves a batch's pipeline and descriptor set, sharing the caller's registry answer.
     *
     * @param resolved      the mirror {@link #prepareImmediate} resolved for {@code textureId}
     * @param resolvedKnown whether that value is the registry's answer for the name - a null answer included - rather
     *                      than "the name was not asked about". When it is, this method does not ask again: the lookup
     *                      it used to repeat is the same question with no table write in between, and for a name with
     *                      no mirror it is the whole cost of the call.
     */
    PreparedImmediate prepareImmediateUncached(int format, int textureId, long key, int[] state,
            org.soutalab.facet.vulkan.VulkanGlTexture resolved, boolean resolvedKnown,
            TargetFormatClass pairClass, int targetColors) {
        this.facet$lastPrepareWasFallback = false;
        // Split of the 1.09 ms per prepareImmediate call: the pipeline lookup and the texture registry lookup (which
        // can reach OpenGL and mirror an image) against the pipeline/descriptor branch below.
        long prepLookupStart = BATCH_TIMINGS ? System.nanoTime() : 0;
        // A fallback to the frame's world pipeline was tried here and measured preparePassFallbacks=0: the world
        // pipeline is absent at the same moments, which is what says those offers belong to the composite path's own
        // layout rule (FACET_COMPOSITE_LAYOUT_REFUSED) and are not entity models being turned away; only the named
        // failure reason below is kept, because it is what settled the question. Under the GL-less window the same
        // absence means a UI-only screen, and those batches must still draw: the standalone frame-compatible
        // render pass stands in.
        if (BATCH_TIMINGS) this.immediateStatistics.addPrepTerrainPipelineNanos(System.nanoTime() - prepLookupStart);
        // A registry created here was absent when the caller asked, so the caller's value is "no registry" rather
        // than an answer about this name and is not used below.
        if (this.textureRegistry == null) this.textureRegistry = this.owner.facet$registry();
        long prepRegistryStart = BATCH_TIMINGS ? System.nanoTime() : 0;
        VulkanGlTexture texture = resolvedKnown ? resolved : this.textureRegistry.get(textureId);
        // A framebuffer's colour attachment stands for the image that framebuffer draws into even when the stub keeps
        // a mirror under the name: a mod that allocates its attachment with glTexImage2D(null) gets an (empty) mirror,
        // and that mirror used to win. Xaero's Minimap's rotation pass then sampled black from texture 124 while its
        // scaling framebuffer held the map (pair dump, leg pairdump2-amd) - the minimap was see-through.
        long publishedImage = textureId == 0 ? 0L : this.presentSwapchain.publishedFrameImages.get(textureId);
        boolean unpublishedAttachment = textureId != 0 && texture != null
                && publishedImage == 0L
                && facet$framebufferIdentityForColorTexture(textureId) != Long.MIN_VALUE;
        // The unknown-identity twin of the check above: the attachment table records this name as a
        // framebuffer's colour attachment, but no identity record answers for it (the raw framebuffer
        // was never registered), so the check above cannot fire - and until this term existed the
        // publication block below was never entered for such a name while its mirror happened to be
        // complete, so the adoption inside the block never got its chance to record the framebuffer
        // and the group sampled the mirror (the allocation's content) while the framebuffer's draws
        // went into its pair. Entering the block is the whole fix at this gate; the residue the
        // adoption still cannot record is counted at the group-open gate. Asked only in the one
        // case the checks above leave open (mirror present, nothing published, no identity), so the
        // extra lookups never ride the published or ordinary-texture paths.
        boolean unknownIdentityAttachment = false;
        if (textureId != 0 && texture != null && publishedImage == 0L && !unpublishedAttachment) {
            unknownIdentityAttachment = facet$unknownIdentityMirror(publishedImage,
                    facet$framebufferIdentityForColorTexture(textureId),
                    FramebufferAttachmentTable.current().framebufferForColorTexture(textureId));
        }
        // The published twin of the check above: a name published over the frame target's own colour
        // image keeps naming that image after the image moves - the borrowed swapchain image rotates
        // every frame, and a borrow bypass swaps in the owned image - so the publication is stale and
        // the publish below re-runs against the live image rather than leaving the name pointing at an
        // already-presented one. The prune walk unpublishes such a name when it runs, but its trigger
        // does not watch the frame image.
        boolean staleFramePublication = false;
        if (textureId != 0 && texture != null && publishedImage != 0L) {
            GllessFrameTarget liveTarget = offTargetTarget();
            staleFramePublication = facet$staleFramePublication(publishedImage,
                    this.frameTarget == null ? 0L : this.frameTarget.colorImage(),
                    liveTarget == null ? 0L : liveTarget.offTargetColorImage(),
                    this.presentSwapchain.publishedFrameImageIdentities.get(textureId),
                    this.presentSwapchain.publishedFrameDepthKeys.get(textureId));
        }
        if (textureId != 0 && (texture == null || !texture.hasFullContent() || unpublishedAttachment
                || unknownIdentityAttachment || staleFramePublication)) {
            // No mirror under this name: if it is a framebuffer's colour attachment, the image that framebuffer draws
            // into is what it stands for (see facet$publishFramebufferColorTexture). Resolved here, where a bound
            // name becomes a descriptor, so every sampling path gets the same rule.
            boolean published = facet$publishFramebufferColorTexture(textureId);
            if (!published) {
                // Not one of the framebuffers the vanilla hooks report. A mod's own render target is created with raw
                // GL, so the stub records its colour attachment instead (FACET_RAW_FBO) - and this is where that
                // record becomes the same publication the vanilla path makes. Measured need: 62-89 batches per run in
                // the 268-mod E2E pack read "texture=506 (no mirror for this GL id)".
                //
                // The second publish is asked only when the adoption recorded something: a name that is neither a
                // reported framebuffer nor a raw one answers the same "no identity" both times, and the pair of calls
                // was two full resolutions (the identity, the attachment record, the level parameters) per offer for
                // an answer that could not have changed.
                if (facet$adoptRawFramebufferColorTexture(textureId)) {
                    published = facet$publishFramebufferColorTexture(textureId);
                }
            }
            if (published) {
                texture = this.textureRegistry.get(textureId);
            }
        }
        if (BATCH_TIMINGS) this.immediateStatistics.addPrepRegistryNanos(System.nanoTime() - prepRegistryStart);
        if (BATCH_TIMINGS) this.immediateStatistics.addPrepLookupNanos(System.nanoTime() - prepLookupStart);
        if (VulkanImmediateFormats.samplesTexture(format) && texture == null) {
            this.prepareDescriptorFailures++;
            // The two facts the "no mirror" line cannot say without: whether the stub recorded an extent for the
            // name (an upload happened at all) and whether the level-0 capture has game pixels (lazy supply could
            // have built a mirror from it). texture=506 on the E2E pack stayed mysterious through a whole leg
            // because the refusal could not tell "never uploaded" from "uploaded, supply failed once".
            int[] extent = this.textureRegistry == null ? new int[] { -1, -1 }
                    : new int[] {
                            VulkanTextureRegistry.captureStore().textureLevelParameter(textureId, 0, 0x1000),
                            VulkanTextureRegistry.captureStore().textureLevelParameter(textureId, 0, 0x1001) };
            this.lastPrepareFailure = "format=" + format + " texture=" + textureId
                    + " (no mirror for this GL id; registry=" + (this.textureRegistry == null ? "absent" : "present")
                    + " extent=" + extent[0] + "x" + extent[1]
                    + " uploadSerial=" + VulkanTextureRegistry.captureStore().textureUploadSerial(textureId, 0)
                    + " lazyFailure=" + this.lastLazyMirrorFailure
                    + " stateBoundBy=[" + this.immediateState.firstBindSite(textureId)
                    + " sites=" + this.immediateState.bindSiteCount()
                    + " unit0=" + this.immediateState.boundTextureName() + "])";
            return null;
        }
        if (VulkanImmediateFormats.samplesTexture(format) && !texture.hasFullContent()) {
            this.prepareDescriptorFailures++;
            this.lastPrepareFailure = "format=" + format + " texture=" + textureId
                    + " (no complete native image or initialized framebuffer attachment)";
            return null;
        }
        // The pass the pipeline is built against. A target attaching several colours takes that
        // count's chain pass: render-pass compatibility compares the attachment references
        // themselves, so a pipeline built against a one-colour pass bound in a multi-target window is
        // the 02684 mismatch - the window's reference [1] names an attachment while the pipeline's
        // pass has VK_ATTACHMENT_UNUSED there. The chain form stands in for the window's load/store
        // frame variant exactly as it does for mod programs, because load and store operations are
        // not part of compatibility. A one-colour target keeps the choice this code always made: the
        // frame pass for the frame's class, or - for a pair in any other class (QUEUE 404, S4) - the
        // class' frame-shaped pass, which is compatible with the pair's one-colour chain pass, so the
        // same pipeline draws in the window.
        long pass = targetColors > 1
                ? chainPairRenderPass(targetColors, pairClass)
                : pairClass != facet$frameFormatClass()
                        ? formatClassPipelinePass(pairClass)
                        : uiRenderPass();
        long prepBranchStart = BATCH_TIMINGS ? System.nanoTime() : 0;
        Object pipeline;
        long descriptor = 0;
        if (format == 5) {
            VulkanImmediateParticleRecordsPipeline value = (VulkanImmediateParticleRecordsPipeline)
                    facet$resolveImmediatePipeline(format, key, state, pass, targetColors);
            descriptor = facet$descriptorSet(value.descriptorSetFor(texture, this.lightmapTexture), "prepare"); pipeline = value;
        } else if (format == 4) {
            // Which variant each ITEM batch gets, split by stage. The GUI stage is where the hotbar and the inventory
            // items are drawn, and whether they arrive lit decides whether the light map can darken them at all: the
            // full-bright rule at facet$lightmapForGroup() writes a coordinate that only a lit group ever reads.
            boolean itemLit = state.length > 8 && state[8] != 0;
            if (itemLit) {
                this.immediateStatistics.noteItemLitGroups();
                if (!this.worldPassActive) this.immediateStatistics.noteItemLitGuiGroups();
            } else {
                this.immediateStatistics.noteItemUnlitGroups();
                if (!this.worldPassActive) this.immediateStatistics.noteItemUnlitGuiGroups();
            }
            VulkanImmediateItemRecordsPipeline value = (VulkanImmediateItemRecordsPipeline)
                    facet$resolveImmediatePipeline(format, key, state, pass, targetColors);
            // The lit variant samples the light map on a second binding; the unlit one has only the model texture, so
            // the set is built for the layout this variant declares. A lit batch with no mirrored light map gets
            // descriptor 0 and is refused by name rather than drawn with a zero view (see the pipeline's guard).
            descriptor = facet$descriptorSet(value.lit()
                    ? value.descriptorSetFor(texture, this.lightmapTexture)
                    : value.descriptorSetFor(texture), "prepare");
            pipeline = value;
        } else if (format == 3) {
            VulkanImmediateBlockRecordsPipeline value = (VulkanImmediateBlockRecordsPipeline)
                    facet$resolveImmediatePipeline(format, key, state, pass, targetColors);
            descriptor = facet$descriptorSet(value.descriptorSetFor(texture, this.lightmapTexture), "prepare"); pipeline = value;
        } else if (format == VulkanImmediateFormats.POSITION_COLOR_TEXGEN) {
            VulkanImmediateTextureRecordsPipeline value = (VulkanImmediateTextureRecordsPipeline)
                    facet$resolveImmediatePipeline(format, key, state, pass, targetColors);
            descriptor = facet$descriptorSet(value.descriptorSetFor(texture), "prepare");
            pipeline = value;
        } else if (format >= 2) {
            VulkanImmediateTextureRecordsPipeline value = (VulkanImmediateTextureRecordsPipeline)
                    facet$resolveImmediatePipeline(format, key, state, pass, targetColors);
            // BH-29: the lit variants declare the light map at binding 1, so their set is the pair set, as the
            // ITEM family's is. A lit batch whose pair cannot be built gets descriptor 0 and is refused by name
            // below rather than drawn sampling a zero view - POSITION_NORMAL is the one lit format the
            // samplesTexture check does not cover, so the refusal names the lit form explicitly there.
            descriptor = facet$descriptorSet(value.lit()
                    ? value.descriptorSetFor(texture, this.lightmapTexture)
                    : value.descriptorSetFor(texture), "prepare"); pipeline = value;
        } else {
            boolean lineBatch = (key & LINE_KEY_BIT) != 0;
            // No computeIfAbsent on the resolution either: it boxed the state key and allocated a capturing lambda
            // per batch. The resolver's explicit lookup, then creation, has the same shape as before.
            pipeline = facet$resolveImmediatePipeline(format, key, state, pass, targetColors);
            if (lineBatch) {
                this.lineBatchesNative++;
            }
        }
        if (BATCH_TIMINGS) this.immediateStatistics.addPrepBranchNanos(System.nanoTime() - prepBranchStart);
        boolean litTexturePipeline = pipeline instanceof VulkanImmediateTextureRecordsPipeline
                && ((VulkanImmediateTextureRecordsPipeline) pipeline).lit();
        if ((VulkanImmediateFormats.samplesTexture(format) || litTexturePipeline) && descriptor == 0) {
            // "pipeline or descriptor preflight failed" merged three different causes into one line and a decision could
            // not be made from it: no mirror, a mirror that never received its full content, or a descriptor that could
            // not be built for an image that does exist. The three are told apart here because the fix differs.
            this.prepareDescriptorFailures++;
            this.lastPrepareFailure = "format=" + format + " texture=" + textureId
                    + (texture == null ? " (no mirror)" : texture.hasFullContent()
                            ? " (mirror has full content: descriptor creation failed)" : " (mirror never fully initialized)")
                    + " pipeline=" + (pipeline == null ? "null" : "present");
            return null;
        }
        // A layout that samples no texture needs no descriptor: its pipeline is the untextured one and its colour
        // arrives in the push block. This asked "format 1 or a descriptor", which refused POSITION_NORMAL as well as
        // POSITION - measured on leg gv-vset-r27-fix, where the first half of this fix moved the refusal from the
        // preflight to here and the census read "7 preflight: format=7 texture=103 (no mirror) pipeline=present".
        return !VulkanImmediateFormats.samplesTexture(format) || descriptor != 0
                ? new PreparedImmediate(pipeline, descriptor, texture == null ? 0L : texture.key())
                : null;
    }


    /**
     * {@return the GL state a window could leave behind}, as a short string for comparison.
     * <p>
     * The framebuffer content survives a window (measured 150.47656 before and after) and the frame is black by capture
     * time, so the remaining candidates are the pieces of GL state the bridge's copies touch: a window runs depth
     * conversion with its own program, VAO and texture bindings, and GL's viewport, scissor and capabilities could
     * survive in a shape GL's later drawing does not expect.
     */


    /** {@return the mean of a small centre sample of the bound framebuffer}, or -1 when it cannot be read. */
    public static float sampleBoundFramebufferMean(int width, int height) {
        try {
            int size = 8;
            int x = Math.max(0, (width / 2) - (size / 2));
            int y = Math.max(0, (height / 2) - (size / 2));
            java.nio.ByteBuffer pixels = MemoryUtil.memAlloc(size * size * 4);
            try {
                org.lwjgl.opengl.GL11.glReadPixels(x, y, size, size, org.lwjgl.opengl.GL11.GL_RGBA,
                        org.lwjgl.opengl.GL11.GL_UNSIGNED_BYTE, pixels);
                long total = 0;
                for (int i = 0; i < size * size * 4; i++) {
                    total += pixels.get(i) & 0xFF;
                }
                return (float) ((double) total / (size * size * 4));
            } finally {
                MemoryUtil.memFree(pixels);
            }
        } catch (RuntimeException | LinkageError error) {
            return -1.0f;
        }
    }


    /**
     * {@return the GL name of a 1x1 white texture}, created once.
     * <p>
     * It stands in for "texturing is off": every immediate pipeline samples a texture, so the cheapest faithful
     * equivalent of no texture is a white one, which multiplies the vertex colours by one.
     */
    int whiteTextureId() {
        if (this.whiteTextureGlId == 0) {
            if (this.textureRegistry == null) this.textureRegistry = this.owner.facet$registry();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer pixel = stack.malloc(4);
                pixel.putInt(0, -1);
                this.whiteTextureGlId = this.textureRegistry.createTexture2d(1, 1, true, pixel);
            }
        }
        return this.whiteTextureGlId;
    }


    /**
     * {@return the GL name of a 1x1 black texture}, created once.
     * <p>
     * GL samples an incomplete texture as black. A draw that binds a name which was never allocated therefore has a
     * faithful result without any upload, and dropping the batch (the previous behaviour) loses the picture instead of
     * matching it: measured as the loading screen's background quad sampling texture 502, a name the stub never saw
     * allocated, plus the one COMPOSITE_REFUSED line for the same texture.
     */
    int blackTextureId() {
        if (this.blackTextureGlId == 0) {
            if (this.textureRegistry == null) this.textureRegistry = this.owner.facet$registry();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer pixel = stack.malloc(4);
                pixel.putInt(0, 0xFF000000);
                this.blackTextureGlId = this.textureRegistry.createTexture2d(1, 1, true, pixel);
            }
        }
        return this.blackTextureGlId;
    }


    /** Records the exception with its stack, so a failure identifies its own origin instead of being guessed at. */


    /**
     * Removes the pending groups that belong to one render target, leaving every other group in the queue.
     * <p>
     * The off-target pass runs before the main pass and filters to a single target. Retiring everything there - which is what
     * the code did before audit A32 - destroyed the main pass's accepted geometry: accepted, counted, and thrown away before it
     * could be drawn. Static and device-free so the CPU contract check can exercise the rule with two independent targets.
     *
     * @return how many groups were left behind for other targets
     */
    public static int retireGroupsForTarget(java.util.List<ImmediateGroup> groups, long targetIdentity) {
        return ImmediateGroupQueue.retireGroupsForTarget(groups, targetIdentity);
    }


    /** {@return how many non-empty pending groups belong to a target}, counted when a pass is about to run. */

    /**
     * Counts a group that samples a published name standing for the chain pair's image.
     * <p>
     * The fact the skip at {@code facet$transitionPublishedFrameTextures}' {@code noteSkippedForAttach} site needs
     * beside it: the pair's own pass refuses the sampling-side transition for a name that stands for the image it
     * attaches, and whether that refusal leaves a draw without the layout its descriptor declares depends on whether
     * any draw in the same frame samples that name at all. The count is per frame and reported with the skip, so the
     * two are read together.
     */
    void facet$notePairNameSamplingDraw(int boundTexture) {
        if (boundTexture == 0 || this.presentSwapchain.publishedFrameImages.isEmpty()) {
            return;
        }
        long publishedImage = this.presentSwapchain.publishedFrameImages.get(boundTexture);
        if (publishedImage == 0L) {
            return;
        }
        GllessFrameTarget offTarget = offTargetTarget();
        if (offTarget == null || !offTarget.isChainPairColorImage(publishedImage)) {
            return;
        }
        this.pairNameSamplingDraws++;
    }


    /** Groups that sampled a published chain-pair name, and the frame the last one was seen in. */
    long pairNameSamplingDraws;

    long pairNameSamplingDrawsFrame = -1L;

    /** Lines {@code FACET_PAIR_SKIP} has printed. */
    int pairSkipLogs;


    /**
     * Whether this group is the chain pair's own composite: it samples a published name standing for the pair image,
     * and the identity it was accepted under routes to that pair - so the pass that draws it is the pass that attaches
     * the very image it reads.
     * <p>
     * Measured (leg r212-world-hud35, jar 9f47d87489274db0): {@code FACET_PAIR_SKIP frame=0 name=6
     * attached=0x370000000037 identity=0x666c7da6 samplingDrawsThisRun=2,4,6,8} - the pair's pass refuses the
     * sampling-side transition for a name that stands for the image it attaches (that is what
     * {@code noteSkippedForAttach} counts, 39 in that leg) and two draws per occurrence sample that name inside that
     * same pass. Sampling an image a render pass attaches is a feedback loop unless a feedback loop layout is enabled,
     * and the descriptor those draws carry declares the sampling layout while the pass declares GENERAL - the two
     * VUID-vkCmdDraw-None-09600 messages this leaves behind. The predicate is decided at creation, from the group's own
     * identity, because by draw time {@code passAttachedColorImage} has moved on: an earlier attempt that asked it at
     * draw time matched nothing (leg r212-world-hud32, selfCompositeSkips unchanged at 199).
     * <p>
     * The draw is content-neutral in the same way the finished-frame composite is: it copies the image it is writing
     * into itself. The loading screen's visible pixels come from its own draws and from the identity-0 composite of the
     * published splash name into the frame image, which is a different group and is not matched here.
     */
    boolean facet$isPairSelfCompositeGroup(ImmediateGroup group) {
        if (group.texture == 0 || group.target == 0L) {
            return false;
        }
        GllessFrameTarget offTarget = offTargetTarget();
        long targetPair = offTarget == null ? 0L : offTarget.chainPairColorImage(group.target);
        if (targetPair == 0L) {
            return false;
        }
        // The offer-time fact is the bind census, not the publication: a name is published over the pair image when the
        // pair's pass runs, which is after the draws that sample it were offered. What is known here is which
        // framebuffer's colour attachment this name is - recorded at every bind - and which image that framebuffer's
        // draws route to.
        long owner = facet$framebufferIdentityForColorTexture(group.texture);
        if (owner == Long.MIN_VALUE || owner == 0L) {
            return false;
        }
        long mainIdentity = this.targetRegistry.mainIdentity();
        if (owner == mainIdentity || owner == this.gameFramebufferIdentity
                || this.framebufferIdentityIsMain.get(owner)) {
            return false;
        }
        // Self means the same image: the sampled name's framebuffer must route to the pair this group's pass writes.
        // Any chain pair was enough before, so a mod framebuffer drawn into another mod framebuffer was dropped as a
        // self composite - Xaero's Minimap's rotation pass sampling its scaling framebuffer wrote nothing, and the
        // minimap was see-through (pair dump, leg xmap2-pairs-amd: scaling pair held the map, rotation pair empty).
        return "chain-pair".equals(GllessFrameTarget.routeLabelForBinding(owner, false))
                && offTarget.chainPairColorImage(owner) == targetPair;
    }


    /**
     * Whether the in-process per-frame A/B runs: {@code -Dfacet.debug.abParity=<label>}, off by default.
     * <p>
     * Cross-leg A/B cannot be read on this machine: the same jar and flags measured p50 4.84 and 9.41 ms minutes
     * apart, and per-window counters inflate with the drift (0.17 to 0.36 ms for the same work). Alternating arms by
     * frame parity and accumulating the *same* in-process timers per arm compares the two inside one leg, where both
     * see the same machine state. The label only names the experiment in the summary.
     */
    static final String AB_PARITY_LABEL = System.getProperty("facet.debug.abParity", "");


    /** Whether the current frame is the baseline arm of the parity A/B. */
    boolean abBaselineArm;


    final long[] abFrameIntervalNanos = new long[2];

    final long[] abFrameIntervals = new long[2];

    /**
     * A per-arm histogram of frame intervals in whole milliseconds, 0..127, plus a tail bucket.
     * <p>
     * The mean is not usable here: the fixture's picture dumps and the occasional stall land on single frames and
     * inflate one arm's average by milliseconds (measured: a skip-push arm reading 14.6 ms against 10.2 ms for the
     * *unmodified* arm, which is physically backwards). A median from a millisecond histogram is immune to that.
     */
    static final int AB_INTERVAL_BUCKETS = 128;

    final int[][] abIntervalHistogram = new int[2][AB_INTERVAL_BUCKETS];


    /** Window-recording nanoseconds per arm, and the recordings each covers. */
    final long[] windowRecordNanosByArm = new long[2];

    final long[] windowRecordsByArm = new long[2];


    /**
     * Whether this group is the game's finished-frame composite drawn into the image it samples.
     * <p>
     * The per-group form of {@link #facet$isScreenSelfComposite}: the group carries the identity it was accepted
     * under and the texture it samples, so the question is asked of the group rather than of the live bind - which by
     * the time the group is drawn has usually moved on. The frame image's own published colour name is the main
     * framebuffer's colour attachment ({@code framebufferColorTextureName(mainIdentity)}), which is the name
     * {@code facet$publishFramebufferColorTexture} gives the frame image, and identity 0's draws are routed to the
     * frame image; so a group that matches both samples the image it is about to write.
     * <p>
     * This is a predicate, not a rule: {@link #SELF_COMPOSITE_SKIP} decides whether anything is done with it, and the
     * three shapes this rule had on 2026-10-11 (skip emptied the frame, routing identity 0 into the delivered image
     * wiped it, the pair lost the world) are why the switch exists before the default changes.
     */
    boolean facet$isSelfCompositeGroup(ImmediateGroup group) {
        if (this.frameTarget == null) {
            return false;
        }
        if (group.target != 0L || group.texture == 0) {
            return false;
        }
        long mainIdentity = this.targetRegistry.mainIdentity();
        if (mainIdentity == Long.MIN_VALUE) {
            return false;
        }
        // Measured with the parity A/B: caching this lookup against the identity and registry generation made no
        // difference (0.189 ms/window against 0.180 ms/window over 1724 and 1716 recordings), so the map lookup stays
        // as it is. The harness that measured it is kept below for the next candidate.
        return group.texture == framebufferColorTextureName(mainIdentity);
    }


    /** {@return how many pending non-empty groups belong to a target other than the main one}. */
    int pendingGroupsForOtherTargets() {
        int count = 0;
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.target != this.targetRegistry.mainIdentity()
                    && !group.mesh.isEmpty()) {
                count++;
            }
        }
        return count;
    }


    /**
     * The number of queued groups that would draw into {@code targetIdentity}.
     * <p>
     * The question is asked before every flush attempt - thousands of times a frame, because the game calls a GL draw or
     * bind constantly - and the queue holds a frame's groups, so answering it with a scan spent the flush path's budget
     * on counting. Membership changes only where the queue changes, so the answer is cached against a mutation stamp; a
     * repeat ask for the same target costs a compare. Mesh state cannot change while a group sits in the queue, because a
     * drawn group leaves it through the same mutations.
     * <p>
     * "The same mutations" is the whole contract, and three paths broke it: the native framebuffer composite, both model
     * replay paths and this class's own kept-only rebuild changed the queue without advancing the stamp, so a cached 0
     * stayed valid. The flush then took its "this target has no groups" early return, the group sat in the queue
     * undrawn, and the next frame boundary destroyed it - the 1-3 stale batches item 342 measured, and the reason a
     * composite group could live two seconds in the queue while identity 0 was the bound target. Adds and removals that
     * do not go through {@link #closeCurrentImmediateGroup()} must use {@link #facet$queueImmediateGroup(ImmediateGroup)}
     * or {@link #facet$retainQueuedImmediateGroups(java.util.List)}, where the mutation and the stamp cannot be written
     * separately.
     */
    long groupQueueMutation;

    long cachedCountTarget = Long.MIN_VALUE;

    long cachedCountMutation = -1L;

    int cachedCountValue;


    /**
     * Queues one group and advances the mutation stamp with the add.
     * <p>
     * For the paths that build their own group instead of closing an open immediate batch: the native framebuffer
     * composite ({@code NativeFramebufferCompositor}) and the two model replay paths ({@code ModelReplay}). They cannot
     * use {@link #closeCurrentImmediateGroup()}, which is why the stamp used to be missing there and the count cache
     * answered with a 0 that no longer described the queue.
     */
    void facet$queueImmediateGroup(ImmediateGroup group) {
        this.immediateGroups.add(group);
        this.groupQueueMutation++;
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            // Every group the window will draw passes this one queueing point, model groups included: the format,
            // the pipeline it was prepared with, and the target it is stamped for are what item 414's window
            // needed to name the immediate draws (Citadel's format-9 quads) and had no code for.
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note3(
                    org.soutalab.facet.vulkan.CrashBreadcrumbs.IMMEDIATE_GROUP, group.formatId,
                    group.prepared == null || group.prepared.pipeline == null
                            ? 0L : System.identityHashCode(group.prepared.pipeline),
                    group.target);
        }
        if (GuiDrawCensus.ENABLED) {
            // The R-118 census's queueing seat: groups built off the accept path (the native
            // framebuffer composite, the model replays) are examined here instead.
            GuiDrawCensus.noteGroup("lane2q", this.frame.frameId, group, null);
        }
    }


    /**
     * Rebuilds the queue as the kept groups of a finished window and advances the mutation stamp with the removal.
     * <p>
     * The flush leaves the other targets' groups where they are and drops the drawn ones; the cached count of the next
     * pass has to see that new membership, or it answers with the count from before the window ran.
     */
    void facet$retainQueuedImmediateGroups(java.util.List<ImmediateGroup> kept) {
        this.immediateGroups.clear();
        this.immediateGroups.addAll(kept);
        this.groupQueueMutation++;
    }


    /**
     * True while a command buffer this renderer is still recording can hold recorded work.
     * <p>
     * The retire queue may only run when nothing can reference what it destroys, and "every submission completed" is
     * not that statement: a frame's command buffer is recorded - windows recorded into it name framebuffers and images -
     * and still open long before it is submitted. Flushing retires in that window destroys objects the open command
     * buffer holds, which is the validation error VUID-vkEndCommandBuffer-commandBuffer-00059 and, once that submission
     * runs, the RADV GPUVM fault behind the tester's black screen.
     */
    static final boolean RETIRE_RECORDING_GUARD =
            DebugProps.bool("facet.vulkan.retireRecordingGuard", true);

    boolean facet$recordingOpen() {
        return RETIRE_RECORDING_GUARD && (this.frame.frameBufferOpen || this.immediateWindowBusy);
    }


    /**
     * {@return whether the queue holds any group for {@code targetIdentity}, of any kind} - mesh,
     * model run or retained. The terrain pass tail asks this before paying {@code drawPendingImmediate}'s
     * entry cost: unlike {@link #countGroupsForTarget} this counts model runs and mesh-less groups too,
     * because the flush would process those, and it keeps no cache, because the queue's membership is
     * exactly what the caller is about to test once. A plain field scan - no statistics, no allocation.
     */
    boolean facet$queuedForTarget(long targetIdentity) {
        java.util.List<ImmediateGroup> groups = this.immediateGroups;
        for (int i = 0; i < groups.size(); i++) {
            if (groups.get(i).target == targetIdentity) {
                return true;
            }
        }
        return false;
    }

    int countGroupsForTarget(long targetIdentity) {
        if (this.immediateGroups.isEmpty()) {
            return 0;
        }
        if (targetIdentity == this.cachedCountTarget && this.groupQueueMutation == this.cachedCountMutation) {
            return this.cachedCountValue;
        }
        int count = 0;
        for (ImmediateGroup group : this.immediateGroups) {
            if (group.target == targetIdentity && !group.mesh.isEmpty()) {
                count++;
            }
        }
        this.cachedCountTarget = targetIdentity;
        this.cachedCountMutation = this.groupQueueMutation;
        this.cachedCountValue = count;
        return count;
    }


    /** {@return a per-target line}: offers (the map the offer branch keeps), groups at pass time, drawing passes. */
    String offTargetPerTarget() {
        if (this.offTargetBatchesByTarget.isEmpty() && this.offTargetPassGroupsByTarget.isEmpty()) {
            return "none";
        }
        java.util.TreeSet<Long> ids = new java.util.TreeSet<Long>();
        ids.addAll(this.offTargetBatchesByTarget.keySet());
        ids.addAll(this.offTargetPassGroupsByTarget.keySet());
        ids.addAll(this.offTargetDrawnByTarget.keySet());
        StringBuilder summary = new StringBuilder();
        for (Long idBoxed : ids) {
            int offered = this.offTargetBatchesByTarget.get(idBoxed.longValue());
            // The units are named in the columns because they are not the same and reading them as if they were
            // produced a false mechanism: `offered` counts batches (one increment per accepted batch) while the pass
            // column counts groups, so "677 offered, 32 atPass" is not 645 lost groups - it is 677 batches in 32
            // groups that reached a pass. The row is evidence only when the two are read in their own units.
            summary.append(Long.toHexString(idBoxed.longValue()))
                    .append(":batchesOffered=").append(offered)
                    .append(",groupsAtPass=").append(this.offTargetPassGroupsByTarget.get(idBoxed.longValue()))
                    .append(",drawnPasses=").append(this.offTargetDrawnByTarget.get(idBoxed.longValue()))
                    .append(",pair=").append(pairOfOffTargetIdentity(idBoxed.longValue()))
                    .append(' ');
        }
        return summary.toString().trim();
    }


    /**
     * {@return whether the end of a window has to poll the frame slots}.
     * <p>
     * Only a window whose submission reached the queue can have changed what a poll would see. {@code RECORDED} is the
     * batched path's answer when the frame's command buffer is still open: the segment's commands stay in it and the
     * queue is given nothing until the frame boundary, so a poll here re-reads fences the previous poll already read.
     * {@code SKIPPED} is the stalled device's answer: nothing was recorded, so there is no fence to ask about. The
     * confirmation is lazy by design - the next frame's {@code beginCommands} polls - so skipping it defers
     * bookkeeping rather than losing it.
     * <p>
     * Measured on the KPI scene (leg {@code r15split-amd}, 2026-11-07, renderer {@code 1ae204dd}): 20.6 polls a frame
     * over 19.6 windows, of which the GTCEu bloom chain's 15 are all {@code RECORDED}. Extracted so the rule can be
     * exercised without a device; a green test here is not evidence that a poll was skipped in a frame.
     */
    static boolean facet$windowPollNeeded(org.soutalab.facet.vulkan.FrameCoordinator.Submission submission) {
        return submission == org.soutalab.facet.vulkan.FrameCoordinator.Submission.QUEUED;
    }


    /** Records a render pass containing nothing but the pending immediate groups. */
    void recordImmediateOnlyPass(MemoryStack stack) {
        // Everything this method does before the window's prefix: the target routing, the pair clear, the begin-info.
        // winRecord is 0.5 ms a frame over 35.8 windows and winPrefix/winPassEnd were added to split the remainder;
        // this bracket says whether the remainder is before the prefix or inside it. Opt-in like every other bracket.
        org.soutalab.facet.vulkan.FramePassTimings.begin("winHead");
        if (WINDOW_SPLIT) {
            this.wsMark = System.nanoTime();
        }
        this.terrainStatistics.noteImmediateOnlyPasses();
        this.targetRegistry.noteTargetKnown();
        if (this.frame.gpuStalled) {
            // The pass-level recording is closed too: with the buffer never begun, vkCmdBeginRenderPass, vkCmdSetViewport and
            // vkCmdSetScissor were still being recorded into it, which is what the steady-state injection reported.
            org.soutalab.facet.vulkan.FramePassTimings.end("winHead");
            return;
        }
        long renderPass = uiRenderPass();
        // The render pass this window's pass is actually begun with. It is the frame pass for every window that
        // attaches the frame image or one of the owned pairs, and the chain-pair pass for a mod's own framebuffer
        // (see the chain-identity branch below). Kept apart from {@code renderPass} so the off-target fallback path
        // still builds its framebuffer against the frame pass: a frame framebuffer begun with the chain-pair pass
        // would clear and discard the world's depth.
        long passRenderPass = renderPass;
        // Which image this pass draws into: the frame's, or one of the two owned pairs. The rule is by identity,
        // because identity is the only thing that separates the two streams that used to share one image.
        long framebuffer;
        // NOT "identity 0 is main". That was tried and it overdraws the frame: routing the default-framebuffer
        // passes into the delivered image makes the game's finished-frame composite - a copy of the image onto
        // itself under the stub - land on top of the world, and the presented frame came out a single colour
        // (presentedDistinctColours=1). Refusing those passes outright was tried before that and froze the picture,
        // because the same identity also carries the world pass. Both halves of that stream need different answers,
        // which is a design question (skip the self-composite, keep the pass) rather than a one-line routing change.
        //
        // What identity 0 keeps is the pair it has always written: it is the default framebuffer, and under the stub
        // its draws are the game's own finished-frame composites. Every OTHER non-main identity is one of the game's
        // framebuffers - the entity outline's `entityOutlineFramebuffer` is the measured one - and those get the
        // chain pair, which is the image the post chain adopts. That split is the fix for the shared pair: the chain
        // used to read an image the composite had just painted a copy of the whole scene into. It is a routing rule
        // and not a skip rule: both streams are still drawn, each into an image of its own.
        int passWidth = this.targetWidth;
        int passHeight = this.targetHeight;
        // Identity 0 is the window (GL name 0 is the default framebuffer), so its draws go to the frame image in every
        // phase - the loading screen's composite, the main menu's skybox faces and the world's finished-frame
        // composite alike. The earlier phase test sent them to a pair once a main framebuffer was adopted, and that
        // made the window's picture and the picture a name-0 copy reads two different images: measured on the menu,
        // the panorama's faces were drawn into the frame image while the copy that feeds the blur still read the pair,
        // and the presented menu came out flat and washed out (distinct 96k -> 21k, top mean (164,167,177) ->
        // (203,201,198)). One image for the window in both directions is vanilla's own semantics.
        boolean windowIdentity = this.targetRegistry.currentIdentity() == 0L;
        if (windowIdentity) {
            this.targetStatistics.noteWindowDrawsToFrameImage();
        }
        boolean chainIdentity = this.targetRegistry.currentIdentity() != 0L;
        GllessFrameTarget offTarget = (this.targetRegistry.currentIsMain() || windowIdentity) ? null : offTargetTarget();
        // The image this pass attaches, so the sampling-side transition below can leave it alone. Default is the frame
        // image, which is what both the plain path and the fallback path attach.
        this.passAttachedColorImage = this.frameTarget.colorImage();
        this.passAttachedColorImages = null;
        this.passAttachedDepthImage = 0L;
        if (WINDOW_SPLIT) {
            long now = System.nanoTime();
            this.wsRouteNanos += now - this.wsMark;
            this.wsMark = now;
        }
        // The off-target routing's own start, so its total is accumulated once at the end of the branch rather than
        // at the publish site (which a window with no reported colour texture never reaches).
        long wsOffTargetStart = WINDOW_SPLIT ? this.wsMark : 0L;
        long windowChainIdentity = 0L;
        long windowDepthKey = 0L;
        boolean windowSharedDepthUsed = false;
        if (offTarget != null) {
            try {
                if (chainIdentity) {
                    long chainIdentityValue = this.targetRegistry.currentIdentity();
                    windowChainIdentity = chainIdentityValue;
                    // The pair's extent is the framebuffer's own: a mod's 256x256 target keeps a 256x256 image, and
                    // the publish path's ensure agrees with this one so the two never fight over a size.
                    long[] fboExtent = framebufferColorTexture(chainIdentityValue);
                    int pairWidth = fboExtent != null && fboExtent.length >= 3 && fboExtent[1] > 0
                            ? (int) fboExtent[1] : this.targetWidth;
                    int pairHeight = fboExtent != null && fboExtent.length >= 3 && fboExtent[2] > 0
                            ? (int) fboExtent[2] : this.targetHeight;
                    // How many colour targets this framebuffer attaches, from the publication record's leading
                    // run of slots. More than one makes this a multi-target window: the pair needs a colour image
                    // per slot, the pass needs that many attachments, and the publication below has a name per
                    // slot to publish. One is the ordinary chain window and follows it exactly.
                    int windowColorCount = Math.max(1,
                            this.publishedTextures.colorAttachmentCount(chainIdentityValue));
                    // The pair is ensured in its resolved class, not merely kept at the class it happens to
                    // hold: a raw pair's class was resolved at the registration junction and is followed
                    // here, and a pair no junction resolves (a ShaderGroup group pair, whose identity is an
                    // object hash with no GL request behind it) is where the forced class of QUEUE 404 rule
                    // R8 lands - before this, such a pair kept its initial default class and the forced arm
                    // of a leg could not be walked on the chains a fixture actually runs (QUEUE 395, 5.1).
                    int ensureColorCount = RenderTargetRegistry.isRawColorDepthIdentity(chainIdentityValue)
                            ? Math.max(windowColorCount, offTarget.chainPairColorCount(chainIdentityValue))
                            : windowColorCount;
                    offTarget.ensureChainPairColors(chainIdentityValue, ensureColorCount, pairWidth, pairHeight,
                            facet$pairClassForWindow(chainIdentityValue, offTarget));
                    // The depth half of the same window: when the bound framebuffer's record names a depth
                    // texture, the pair borrows the shared depth image for that texture, so every framebuffer
                    // attaching the same depth texture (Iris's shadow family over one mainDepth) renders into
                    // one depth storage, as GL says. The depth texture's own extent decides; a mismatch with
                    // the pair's extent leaves the pair's private depth standing and is counted, not hidden.
                    // The two layers that can name it - the publication record and the stub's own record for the
                    // target bound right now - are resolved in one place, which the routed pass asks too. Measured
                    // on leg 14: the identity record was empty for the shadow framebuffers while the stub's record
                    // named their depth texture, and no pair ever borrowed a shared depth.
                    int[] windowDepthRecord = facet$depthTextureForTarget(chainIdentityValue);
                    int windowDepthTexture = windowDepthRecord == null ? 0 : windowDepthRecord[0];
                    long windowAttachedDepthImage = 0L;
                    if (windowDepthTexture != 0) {
                        int depthWidth = windowDepthRecord[1];
                        int depthHeight = windowDepthRecord[2];
                        if (depthWidth > 0 && depthHeight > 0) {
                            windowDepthKey = RenderTargetRegistry.rawColorTextureIdentity(windowDepthTexture);
                            boolean sharedDepth = offTarget.ensureChainPairSharedDepth(chainIdentityValue,
                                    windowDepthKey,
                                    depthWidth, depthHeight);
                            if (sharedDepth) {
                                windowAttachedDepthImage = offTarget.sharedDepthImage(windowDepthKey);
                                windowSharedDepthUsed = true;
                            }
                            if (this.sharedDepthWindowLogs < 8) {
                                this.sharedDepthWindowLogs++;
                                String depthTextureSource = windowDepthRecord[3] == 0
                                        ? "record" : "stub-bound-" + windowDepthRecord[3];
                                System.out.println("[Facet] FACET_SHARED_DEPTH identity=0x"
                                        + Long.toHexString(chainIdentityValue) + " depthTexture="
                                        + windowDepthTexture + " via=" + depthTextureSource
                                        + " size=" + depthWidth + "x" + depthHeight
                                        + " pairSize=" + pairWidth + "x" + pairHeight
                                        + " shared=" + sharedDepth
                                        + " sharedDepths=" + offTarget.sharedDepthCount());
                            }
                        }
                    }
                    long[] windowAttachedImages = null;
                    if (windowColorCount > 1) {
                        windowAttachedImages = new long[windowColorCount];
                        for (int slot = 0; slot < windowColorCount; slot++) {
                            windowAttachedImages[slot] =
                                    offTarget.chainPairColorImageAt(chainIdentityValue, slot);
                        }
                    }
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsOffPairNanos += now - this.wsMark;
                        this.wsMark = now;
                    }
                    // FACET-OUTLINE-COMPOSITE: the image this pair holds was sampled last frame by whatever
                    // composites it (the game's own outline composite binds the published name), so it can be in
                    // SHADER_READ_ONLY while this pass clears it - which declares GENERAL - and then attaches it. The
                    // hand-back is recorded before both. A pair recreated at a new size is unpublished here instead:
                    // its wrapper names a destroyed image, and a barrier on that is a validation error rather than a
                    // missing glow.
                    this.owner.facet$syncPublishedChainOutput(chainIdentityValue,
                            offTarget.chainPairColorImage(chainIdentityValue));
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsOffSyncNanos += now - this.wsMark;
                        this.wsMark = now;
                    }
                    // Every other published name gets the same hand-back here, before the clear and the attach: the
                    // sampling transition leaves the pair image in SHADER_READ_ONLY_OPTIMAL, and this pass begins with
                    // initialLayout GENERAL - which is VUID-vkCmdBeginRenderPass-initialLayout-00900 unless the image is
                    // moved back first. The two VUIDs are one lifecycle: sampled -> read-only, attached -> general.
                    FramePassTimings.begin("winTransition");
                    try {
                        // Narrowed to the images this pass is about to attach (both color targets and any borrowed
                        // shared depth image): handing back the depth image here closes the shadow §3.4 loop so the
                        // next pass attaching shadowtex0 transitions it from SHADER_READ_ONLY_OPTIMAL back to
                        // DEPTH_STENCIL_ATTACHMENT_OPTIMAL before clearing or attaching it.
                        if (windowAttachedImages != null) {
                            this.owner.facet$transitionPublishedFrameTextures(true,
                                    0L, windowAttachedDepthImage, windowAttachedImages);
                        } else {
                            this.owner.facet$transitionPublishedFrameTextures(true,
                                    offTarget.chainPairColorImage(chainIdentityValue), windowAttachedDepthImage);
                        }
                    } finally {
                        FramePassTimings.end("winTransition");
                    }
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsOffTransitionNanos += now - this.wsMark;
                        this.wsMark = now;
                    }
                    long windowHandoffSource = 0L;
                    if (RenderTargetRegistry.isRawColorDepthIdentity(chainIdentityValue)
                            && fboExtent != null && fboExtent[0] != 0L) {
                        int winColor0Tex = (int) fboExtent[0];
                        long existingOwner = this.presentSwapchain.publishedFrameImageIdentities.get(winColor0Tex);
                        boolean ownerExists = existingOwner != Long.MIN_VALUE && existingOwner != 0L
                                && offTarget.chainPairExists(existingOwner);
                        boolean ownerSizeMatches = ownerExists
                                && offTarget.chainPairWidth(existingOwner) == pairWidth
                                && offTarget.chainPairHeight(existingOwner) == pairHeight;
                        boolean ownerDepthMatches = ownerExists
                                && (windowDepthKey == 0L || offTarget.chainPairUsesSharedDepth(existingOwner, windowDepthKey));
                        windowHandoffSource = facet$resolvePackTerrainColorHandoffSource(chainIdentityValue,
                                chainIdentityValue, existingOwner,
                                this.targetRegistry.mainIdentity(), this.gameFramebufferIdentity,
                                ownerExists, ownerSizeMatches, ownerDepthMatches,
                                ownerExists && offTarget.chainPairAcquired(existingOwner),
                                ownerExists && this.targetRegistry.chainPairClearedFrame(existingOwner)
                                        == facet$frameSerial());
                    }
                    GlsmFrameState.PendingClear pendingForWindow =
                            facet$pendingClear(chainIdentityValue);
                    boolean explicitWinColorClear = pendingForWindow != null
                            && (pendingForWindow.mask & 0x4000) != 0;
                    boolean windowHandoffApplied = false;
                    if (windowHandoffSource != 0L && !explicitWinColorClear) {
                        int copied = facet$copyChainPairHandoffColors(offTarget, chainIdentityValue,
                                chainIdentityValue, windowHandoffSource, windowColorCount);
                        if (copied > 0) {
                            windowHandoffApplied = true;
                            if (facet$pairClearNeeded(RenderTargetRegistry.ImageSlot.CHAIN_PAIR,
                                    offTarget.chainPairAcquired(chainIdentityValue),
                                    this.targetRegistry.chainPairClearContentIdentity(chainIdentityValue),
                                    chainIdentityValue)
                                    && windowSharedDepthUsed && windowDepthKey != 0L
                                    && facet$routedDepthClearAllowed(windowDepthKey,
                                            offTarget.sharedDepthClearedFrameSerial(windowDepthKey),
                                            facet$frameSerial())) {
                                double depthVal = FramebufferClearState.current().depth();
                                if (offTarget.applyGameClearToChainPair(chainIdentityValue, this.frame.commandBuffer,
                                        0x0100, new float[4], depthVal)) {
                                    offTarget.noteSharedDepthCleared(windowDepthKey, facet$frameSerial());
                                }
                            }
                            this.targetRegistry.noteChainPairCleared(chainIdentityValue,
                                    facet$frameSerial(), chainIdentityValue);
                            if (windowSharedDepthUsed && windowDepthKey != 0L) {
                                offTarget.recordChainPairAttachAcquire(chainIdentityValue, windowDepthKey,
                                        this.frame.commandBuffer);
                            }
                        }
                    }
                    if (!windowHandoffApplied && facet$pairClearNeeded(RenderTargetRegistry.ImageSlot.CHAIN_PAIR,
                            offTarget.chainPairAcquired(chainIdentityValue),
                            this.targetRegistry.chainPairClearContentIdentity(chainIdentityValue),
                            chainIdentityValue)) {
                        if (windowSharedDepthUsed && windowDepthKey != 0L) {
                            // Shared-depth immediate pass: route through the shared-depth clear guard so a second
                            // member sharing depthtex0/shadowtex0 cannot wipe depth written earlier in the frame.
                            facet$consumeRoutedTargetClear(offTarget, chainIdentityValue, windowDepthKey);
                            offTarget.recordChainPairAttachAcquire(chainIdentityValue, windowDepthKey,
                                    this.frame.commandBuffer);
                        } else {
                            // Outside the pass, which is where the clear and its first-use barrier belong, and once per
                            // frame per content identity: the game clears a framebuffer when it binds it, and clearing per
                            // window would erase what an earlier window of the same frame already drew there. The acquire
                            // state is asked of the pair as well as the frame, because a pair recreated after this frame's
                            // clear is UNDEFINED again while the frame flag still says otherwise - which is the layout
                            // error a dimension change produced.
                            if (offTarget.chainPairNeedsSelfTest(chainIdentityValue)) {
                                // The one legal-use sequence of the images this pair now holds, recorded through the
                                // validation layer and reported once per creation: it is the same clear the ordinary path
                                // records, so it is the pair's first clear rather than an extra one.
                                this.reports.record(offTarget.chainPairSelfTest(chainIdentityValue, this.frame.commandBuffer));
                            } else if (facet$pendingClear(chainIdentityValue) != null) {
                                // A glClear the game issued for this framebuffer before it ever queued a draw - the
                                // queue-marker route found no group to carry it, so it latched here instead. It clears
                                // with the colour and depth the game latched, not whatever the stub reads now.
                                GlsmFrameState.PendingClear latched =
                                        facet$pendingClear(chainIdentityValue);
                                int latchedMask = latched.mask;
                                float[] latchedColour = new float[] {latched.red, latched.green,
                                        latched.blue, latched.alpha};
                                double latchedDepth = latched.depth;
                                facet$noteClearApplied(chainIdentityValue,
                                        RenderTargetRegistry.ImageSlot.CHAIN_PAIR,
                                        (latchedMask & 0x4000) != 0, true);
                                offTarget.applyGameClearToChainPair(chainIdentityValue, this.frame.commandBuffer,
                                        latchedMask, latchedColour, latchedDepth, latched.channelMask);
                            } else if (offTarget.deferChainPairClear(chainIdentityValue, this.frame.commandBuffer)) {
                                // The clear is recorded inside the pass below, as one vkCmdClearAttachments: the two
                                // barriers and the two vkCmdClear*Image calls it replaces are the window's largest named
                                // item (see GllessFrameTarget.Pair.PAIR_CLEAR_IN_PASS). The pass that follows always
                                // begins - this method records it unconditionally after the routing - so the deferral has
                                // exactly one consumer, and the fallback branch below records the ordinary clear if the
                                // routing fails before that pass is begun.
                                this.pendingChainPairClear = chainIdentityValue;
                                this.pendingChainPairClearColors = windowColorCount;
                            } else {
                                offTarget.clearChainPair(chainIdentityValue, this.frame.commandBuffer);
                            }
                            this.targetRegistry.noteChainPairCleared(chainIdentityValue,
                                    facet$frameSerial(), chainIdentityValue);
                            this.chainPairClears++;
                            // Order against the faces' own pass: the copy reads this pair and the faces drew into it, so
                            // a clear that lands after their DRAW_SITE is what leaves the copy white.
                            if (this.chainPairClearLogs < 6) {
                                this.chainPairClearLogs++;
                                System.out.println("[Facet] FACET_CHAIN_PAIR_CLEAR frame=" + this.frame.frameId
                                        + " site=" + this.immediateDrawSite
                                        + " drawsSoFar=" + this.immediateStatistics.immediateGroupsDrawn()
                                        + " windowsThisFrame=" + this.immediateStatistics.immediateWindowsThisFrame());
                            }
                            facet$noteChainPairClear("first-non-main-pass");
                        }
                    } else if (!windowHandoffApplied && windowSharedDepthUsed && windowDepthKey != 0L) {
                        offTarget.recordChainPairAttachAcquire(chainIdentityValue, windowDepthKey,
                                this.frame.commandBuffer);
                    }
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsOffClearNanos += now - this.wsMark;
                        this.wsMark = now;
                    }
                    // A mod's own framebuffer has no depth attachment, so its pass clears and discards the pair's
                    // depth instead of loading and storing it. The render pass is compatible with the frame pass'
                    // pipelines (same attachment formats, samples and subpass references - load and store operations
                    // are not part of the compatibility rule), so the same immediate and mod-program pipelines draw
                    // here. The framebuffer cache is keyed by render pass, so this pass gets its own handle.
                    // The pass is the (count, class) variant of this pair (QUEUE 404, S4): the pair's class
                    // is followed, never re-resolved here (rule R5). For the default class these are the
                    // same handles this code always used.
                    TargetFormatClass pairClass = offTarget.chainPairFormatClass(chainIdentityValue);
                    if (windowColorCount > 1) {
                        // The multi-target pass for this tuple: attachment count is part of render-pass
                        // compatibility, so neither the frame pass nor the one-colour chain pass can stand in
                        // for it, and the pipelines that draw here are the ones built against it (the
                        // mod-program cache keys on the render pass). When this framebuffer also carries a
                        // depth attachment (such as Iris G-buffer/shadow MRT passes), preserve depth with the
                        // load/store frame variant instead of the discard-depth chain pass, which would clear
                        // and discard depthtex0/shadowtex0.
                        passRenderPass = facet$preserveWindowDepth(TERRAIN_TO_DEPTH_TARGET, windowDepthRecord != null)
                                ? frameVariantRenderPass(windowColorCount, pairClass)
                                : chainPairRenderPass(windowColorCount, pairClass);
                        offTarget.recordChainPairColorAcquire(chainIdentityValue, this.frame.commandBuffer);
                        framebuffer = framebufferCache().chainPairMulti(passRenderPass, offTarget,
                                windowColorCount, this.targetWidth, this.targetHeight);
                    } else if (TERRAIN_TO_DEPTH_TARGET && windowDepthRecord != null) {
                        // Item 332: a window whose framebuffer records a depth texture carries depth, and the routed
                        // terrain pass has just written into the shared depth image this pair borrows. The
                        // discard-depth chain pass would CLEAR it (a fast clear) and then drop what this window's
                        // draws wrote (DONT_CARE), so a copy later in the frame would serve an empty image - the pair
                        // looks attached and the depth is gone. The frame pass loads and stores instead (passRenderPass
                        // keeps the frame pass it was initialised with); render-pass compatibility compares formats,
                        // samples and attachment references, not load and store ops, so the same pipelines draw here.
                        // Bounded census, because this is the branch the design review's §2.5 risk is measured by.
                        // (Item 419: e611cb5's separate CHAIN_PAIR_DISCARD_DEPTH arm is not carried over - on current
                        // main that arm is the final else below, generalised by pairClass, the constant being pinned.)
                        framebuffer = ensureChainPairFramebuffer(passRenderPass);
                        if (this.pairWindowPreserveDepthLogs < 8) {
                            this.pairWindowPreserveDepthLogs++;
                            long[] keptExtent = offTarget.chainPairExtent(chainIdentityValue);
                            System.out.println("[Facet] FACET_PAIR_WINDOW_PRESERVE_DEPTH identity=0x"
                                    + Long.toHexString(chainIdentityValue) + " extent="
                                    + (keptExtent == null ? "none" : keptExtent[0] + "x" + keptExtent[1])
                                    + " colors=" + windowColorCount + " frame=" + this.frame.frameId
                                    + " site=" + this.immediateDrawSite);
                        }
                    } else {
                        passRenderPass = chainPairRenderPass(pairClass);
                        framebuffer = ensureChainPairFramebuffer(passRenderPass);
                    }
                    this.passAttachedColorImage = offTarget.chainPairColorImage(chainIdentityValue);
                    this.passAttachedColorImages = windowAttachedImages;
                    this.passAttachedDepthImage = windowAttachedDepthImage;
                    // The pass's render area cannot exceed the framebuffer's - a chain pair at the game's
                    // framebuffer size (the fixture's 256x256) is smaller than the window's, and the render area
                    // must come from the pair, not from the frame.
                    int chainW = offTarget.chainPairWidth(chainIdentityValue);
                    int chainH = offTarget.chainPairHeight(chainIdentityValue);
                    if (chainW > 0 && chainH > 0) {
                        passWidth = chainW;
                        passHeight = chainH;
                    }
                    // The game's own framebuffer whose draws are landing in this pair: its colour texture name is what
                    // the game composites with, and under GL-less that texture has an extent and no pixels (the stub's
                    // glTexImage2D with a null pointer records the size and no data). Publishing the pair's image under
                    // that name is what gives the composite's batch something to sample - the same call the entity
                    // outline's adoption makes, applied here because the vanilla loading screen has no post chain to
                    // adopt anything: SplashProgress draws the Mojang logo into its own framebuffer and composites it,
                    // so with no entry in the registry the composite samples an empty mirror and the window shows a
                    // black loading screen. Nothing is created, resized, transitioned or freed here.
                    //
                    // The extent is the one already resolved above: `chainIdentityValue` IS
                    // `targetRegistry.currentIdentity()`, and nothing between the two reads mutates the stub's
                    // framebuffer-to-colour-texture table - `ensureChainPair` creates images, it does not touch the
                    // stub. The second lookup was a map read plus a fresh long[] per off-target window.
                    long[] reported = fboExtent;
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsOffFramebufferNanos += now - this.wsMark;
                        this.wsMark = now;
                    }
                    if (reported != null && reported[0] != 0L) {
                        // The image comes from the routing rule this identity's draws were accepted under, not from
                        // "the pair this pass happens to attach": two identities can be bound in one frame - the
                        // splash's own framebuffer and the game's main one - and publishing both of their colour
                        // textures over one image made framebufferRender's quad sample the main framebuffer's
                        // white-cleared picture instead of the splash's. Main goes to the frame image, identity 0 to
                        // the default pair, every other non-main identity to the chain pair.
                        long publishMark = WINDOW_SPLIT ? System.nanoTime() : 0L;
                        facet$publishFramebufferColorTexture((int) reported[0],
                                this.targetRegistry.currentIdentity(), reported);
                        if (windowColorCount > 1) {
                            // The tuple's other names: each slot's texture stands for that slot's image, so the
                            // passes that sample colortex1/2 find the pixels this pass wrote into them.
                            for (int slot = 1; slot < windowColorCount; slot++) {
                                int slotName = this.publishedTextures.colorTextureAt(chainIdentityValue, slot);
                                if (slotName != 0) {
                                    facet$publishFramebufferColorTextureAt(slotName, chainIdentityValue, slot,
                                            (int) reported[1], (int) reported[2]);
                                }
                            }
                        }
                        if (WINDOW_SPLIT) {
                            long now = System.nanoTime();
                            this.wsPublishNanos += now - publishMark;
                            this.wsMark = now;
                        }
                    }
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsMark = now;
                    }
                } else {
                    offTarget.ensureOffTarget(this.targetWidth, this.targetHeight);
                    // No hand-back here: the published image is the chain pair's, and this pass attaches the default
                    // pair. Transitioning the published image is the sampling site's job, below.
                    if (facet$pairClearNeeded(RenderTargetRegistry.ImageSlot.DEFAULT_PAIR,
                            offTarget.offTargetAcquired(),
                            this.targetRegistry.pairClearContentIdentity(RenderTargetRegistry.ImageSlot.DEFAULT_PAIR))) {
                        offTarget.clearOffTarget(this.frame.commandBuffer);
                        this.targetRegistry.notePairCleared(RenderTargetRegistry.ImageSlot.DEFAULT_PAIR,
                                facet$frameSerial(), this.targetRegistry.currentIdentity());
                        this.defaultPairClears++;
                    }
                    framebuffer = ensureOffTargetFramebuffer(renderPass);
                    this.passAttachedColorImage = offTarget.offTargetColorImage();
                    this.passAttachedColorImages = null;
                    if (WINDOW_SPLIT) {
                        long now = System.nanoTime();
                        this.wsMark = now;
                    }
                }
            } catch (RuntimeException | LinkageError error) {
                if (this.frame.gpuStalled) {
                    // Failed completion is not a target-routing failure. No pass may be
                    // recorded against either the retained pair or the main frame image.
                    throw error;
                }
                this.lastOffTargetFailure = describe(error);
                this.offTargetRedirects++;
                this.reports.record("off-target pass refused, drawing into the frame image instead: " + describe(error));
                // The acquire this window skipped has to be recorded here, before the pass that now attaches the
                // frame image: the image is in GENERAL and the pass declares the attachment layout, which is
                // VUID-vkCmdBeginRenderPass-initialLayout-00900 without it. The release reads the same field, so the
                // pair stays matched. Rare by construction (the off-target path is the one that just failed), so the
                // barrier it costs is not on the measured path.
                if (!this.frame.windowFrameImageAttached && this.frameTarget instanceof GllessFrameTarget gllessFallback) {
                    gllessFallback.recordAcquireBarriers(this.frame.commandBuffer, true);
                    this.frame.windowFrameImageAttached = true;
                }
                if (this.pendingChainPairClear != 0L) {
                    // The pass below attaches the frame image, not the pair the routing deferred a clear for, so the
                    // deferred clear has no consumer here: record it the ordinary way, outside the pass, and drop the
                    // deferral. The pair is cleared either way; only the command that performs it differs.
                    GllessFrameTarget deferredOwner = offTargetTarget();
                    if (deferredOwner != null) {
                        deferredOwner.clearChainPair(this.pendingChainPairClear, this.frame.commandBuffer);
                    }
                    this.pendingChainPairClear = 0L;
                    this.pendingChainPairClearColors = 1;
                }
                this.passAttachedColorImages = null;
                this.passAttachedDepthImage = 0L;
                windowSharedDepthUsed = false;
                // The rest of the pass state the routing reassigned goes back to the frame's with the
                // framebuffer: passRenderPass (a frame framebuffer begun with the chain-pair pass clears and
                // discards the world's depth, and a multi-target variant's attachment count does not match the
                // frame framebuffer's one colour image), passAttachedColorImage (the sampling-side transition
                // below skips the image this field names, so leaving it on the pair would move the frame image
                // the fallback actually attaches to SHADER_READ_ONLY ahead of a pass declaring GENERAL -
                // VUID-vkCmdBeginRenderPass-initialLayout-00900), and the pass extent (the pair's, smaller
                // than the frame's, would clip the fallback window's draws to the pair's rectangle).
                // Bughunt 2026-11-21 lane 01, finding 1.
                this.passAttachedColorImage = this.frameTarget.colorImage();
                passRenderPass = renderPass;
                passWidth = this.targetWidth;
                passHeight = this.targetHeight;
                framebuffer = ensureFramebuffer(renderPass);
            }
            if (WINDOW_SPLIT) {
                // The interval from the route mark to here is the off-target routing, and it used to be dropped: the
                // publish site reset the mark without adding it anywhere, so `pair` reported only the tail after the
                // publish and the routing's own cost appeared in no counter. It is the 0.1 ms a frame winHead reports,
                // and it is now named. Accumulated here rather than at the publish site: a window whose framebuffer
                // reported no colour texture still paid the routing, and leaving the mark unreset made the next
                // window's `pair` column carry it instead.
                this.wsOffTargetNanos += this.wsMark - wsOffTargetStart;
            }
        } else {
            framebuffer = ensureFramebuffer(renderPass);
        }
        if (WINDOW_SPLIT) {
            long now = System.nanoTime();
            this.wsPairNanos += now - this.wsMark;
            this.wsMark = now;
        }
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            // The handles this pass is about to begin against, for the ring the device-loss report dumps: an
            // address-only fault inside vkCmdBeginRenderPass cannot say whether the pass, the framebuffer or one of its
            // views was dead, and these numbers plus the frame cache's own note are what identify it (#423, item 372
            // audit section 5). The extent is the render area's, which a framebuffer too small for would also fault on.
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note4(
                    org.soutalab.facet.vulkan.CrashBreadcrumbs.WINDOW_PASS, passRenderPass, framebuffer,
                    ((long) passWidth << 32) | (passHeight & 0xffffffffL),
                    facet$framebufferGeneration(framebuffer));
        }
        org.lwjgl.vulkan.VkRenderPassBeginInfo begin =
                this.owner.facet$windowBeginInfo(passRenderPass, framebuffer, passWidth, passHeight);
        if (WINDOW_SPLIT) {
            long now = System.nanoTime();
            this.wsBeginNanos += now - this.wsMark;
            this.wsWindows++;
        }
        org.soutalab.facet.vulkan.FramePassTimings.end("winHead");
        // The window's own fixed cost, split off from the group loop: the two brackets that existed inside a window
        // (winBeginPass, wrecLoop) left ~10 us of the measured ~17 us per window unnamed on leg r36win (35.8 windows
        // a frame, winRecord 0.5-0.7 ms). This one is the sampling-side transitions and the probes between the begin
        // info and the pass; winPassEnd is the pass close. Both are opt-in like every other bracket
        // (-Dfacet.vulkan.passSplit / -Dfacet.vulkan.brackets).
        org.soutalab.facet.vulkan.FramePassTimings.begin("winPrefix");
        try {
        if (this.presentSwapchain.publishedChainOutput != null
                // This pass's own target: activeImmediateTarget is assigned only where the pass begins, below, so here it
                // still named the previous pass's target (found 2026-11-05 through the mod-program read barrier).
                && facet$queuedForTargetUsesPublished(this.targetRegistry.currentIdentity())) {
            // The immediate pipelines declare SHADER_READ_ONLY_OPTIMAL in their descriptors while the published
            // outline image can be in GENERAL here: an off-target pass hands it back before attaching it, and a frame
            // in which the chain did not run never moves it forward. The transition belongs to the submission that
            // draws the sampling batch - recorded outside the pass, before the draw, which is what this site is.
            this.presentSwapchain.publishedChainOutput.ensureSampledLayout(this.frame.commandBuffer);
        }
        // Every other name published over the pair's image gets the same transition at the same site. A name published
        // for a game framebuffer whose draws land in the pair (the vanilla loading screen's, measured) is sampled from a
        // pass whose descriptor declares SHADER_READ_ONLY while the pair's own layout is GENERAL: leaving it there is
        // exactly the VUID-vkCmdDraw-None-09600 the vsync leg reported on three distinct images at vkQueueSubmit. The
        // transition is recorded outside the pass, before the draw, like the outline's.
        // Its own bracket: the loop walks every published name (38 at the end of the measured run) and each name costs
        // hash lookups under VulkanGlTexture's monitor, so this is the candidate for the window's unnamed remainder.
        org.soutalab.facet.vulkan.FramePassTimings.begin("winPublish");
        try {
            this.owner.facet$transitionPublishedFrameTextures(false);
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("winPublish");
        }
        // The handle this pass actually records against, not the label: the copy's resolution question is whether
        // the image the window's draws land in is the image the copy reads, and a label that says "frame" while the
        // pass attaches something else is exactly that mismatch. Printed beside the frame image's current handle and
        // the chain pair's, so it compares with the copy's own readImage= without another leg.
        // The identity -> image line, bounded by a property and filterable by frame. The fixed six lines were all spent
        // on frame 0, so a question about a world frame (`which image does the HUD stage's identity attach?`) could not
        // be asked with the instrument that answers it. Same shape as FACET_GROUP_BOUNDS's groupBoundsMinFrame, which
        // was added for exactly this reason.
        if (windowIdentity && this.windowDrawLogs < WINDOW_DRAW_LIMIT && this.frame.frameId >= WINDOW_DRAW_MIN_FRAME) {
            this.windowDrawLogs++;
            System.out.println("[Facet] FACET_WINDOW_DRAW identity=0 image=frame"
                    + " phase=" + (this.targetRegistry.mainIdentity() == Long.MIN_VALUE ? "before-adoption" : "adopted")
                    + " attachedImage=0x" + Long.toHexString(this.passAttachedColorImage)
                    + " frameImage=0x" + Long.toHexString(this.frameTarget == null ? 0L : this.frameTarget.colorImage())
                    + " chainPair=0x" + Long.toHexString(offTargetTarget() == null ? 0L
                            : offTargetTarget().chainPairColorImage(this.targetRegistry.currentIdentity()))
                    + " frameSerial=" + facet$frameSerial() + " windowsThisFrame="
                    + this.immediateStatistics.immediateWindowsThisFrame());
        }
        // A measured marker, not a mode: the pair is cleared to magenta at the head of the frame's own window, once per
        // frame, just before the pass that draws the composite which samples it. The loading screen's composite paints
        // a flat white field although the pair holds the game's picture, the descriptor is rebuilt from the registry's
        // current wrapper at the draw and the geometry's texture coordinates span 0..1 - so what is left to separate is
        // "the draw reads the pair and its sample is white" from "the draw reads some other image". Magenta in the
        // frame image says the pair is the source. Recorded outside the pass, with the barrier the sampling draw needs.
        if (windowIdentity && PAIR_PROBE_CLEAR && this.pairProbeClearFrame != this.frame.frameId) {
            long probePair = this.facet$livePairImage();
            if (probePair != 0L) {
                this.pairProbeClearFrame = this.frame.frameId;
                org.lwjgl.vulkan.VkClearColorValue probeColour =
                        org.lwjgl.vulkan.VkClearColorValue.calloc(stack);
                probeColour.float32(0, 1.0f);
                probeColour.float32(1, 0.0f);
                probeColour.float32(2, 1.0f);
                probeColour.float32(3, 1.0f);
                org.lwjgl.vulkan.VkImageSubresourceRange probeRange =
                        org.lwjgl.vulkan.VkImageSubresourceRange.calloc(stack)
                                .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).levelCount(1).layerCount(1);
                vkCmdClearColorImage(this.frame.commandBuffer, probePair, VK_IMAGE_LAYOUT_GENERAL, probeColour, probeRange);
                org.lwjgl.vulkan.VkImageMemoryBarrier.Buffer probeBarrier =
                        org.lwjgl.vulkan.VkImageMemoryBarrier.calloc(1, stack);
                probeBarrier.get(0).sType$Default()
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT)
                        .oldLayout(VK_IMAGE_LAYOUT_GENERAL).newLayout(VK_IMAGE_LAYOUT_GENERAL)
                        .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                        .image(probePair).subresourceRange(probeRange);
                BackendCallCounters.noteBarrier();
                vkCmdPipelineBarrier(this.frame.commandBuffer, VK_PIPELINE_STAGE_TRANSFER_BIT,
                        VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT, 0, null, null, probeBarrier);
                String probeLine = "FACET_PAIR_PROBE_CLEAR frame=" + this.frame.frameId
                        + " pairImage=0x" + Long.toHexString(probePair) + " colour=magenta";
                System.out.println("[Facet] " + probeLine);
                this.reports.record(probeLine);
            }
        }
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("winPrefix");
        }
        // The window timestamps feed the GPU pass report and, through windowGpuMainNanos, the frame budget's gpu
        // column: -Dfacet.vulkan.frameBudget=true asks for that column, so it opens this path too. The cost (two
        // timestamp writes per window and one readback per frame) is paid only by a run that asked for a measurement.
        boolean timeImmediatePass = this.frame.timestampsUsable && this.frame.timestampPool != 0L
                && FrameCoordinator.facet$windowTimestampsActive();
        int windowSlot = timeImmediatePass && this.frame.windowTimestampCount < WINDOW_SLOTS
                ? WINDOW_SLOT_BASE + this.frame.windowTimestampCount : -1;
        if (windowSlot >= 0) {
            this.windowTimestampTargets[this.frame.windowTimestampCount] = this.targetRegistry.currentIdentity();
            this.frame.windowTimestampCount++;
            vkCmdWriteTimestamp(this.frame.commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, this.frame.timestampPool,
                    this.frame.facet$timestampPoolBase() + (windowSlot * 2));
        }
        this.frame.gpuMark(this.targetRegistry.currentIsMain() ? "win-begin" : "offwin-begin");
        FramePassTimings.begin("winBeginPass");
        BackendCallCounters.noteFboSwitch();
        vkCmdBeginRenderPass(this.frame.commandBuffer, begin, VK_SUBPASS_CONTENTS_INLINE);
        this.openPassRenderPass = passRenderPass;
        FramePassTimings.end("winBeginPass");
        if (this.pendingChainPairClear != 0L) {
            // The pair clear the routing deferred (GllessFrameTarget.Pair.PAIR_CLEAR_IN_PASS): one
            // vkCmdClearAttachments inside the pass, in place of two vkCmdClear*Image calls and the two barriers that
            // make them legal outside it. Recorded before the viewport and the draws, which is the order the clear had
            // when it was recorded outside the pass.
            long deferredClearIdentity = this.pendingChainPairClear;
            this.pendingChainPairClear = 0L;
            int deferredClearColors = this.pendingChainPairClearColors;
            this.pendingChainPairClearColors = 1;
            GllessFrameTarget deferredOwner = offTargetTarget();
            if (deferredOwner != null) {
                MaskedClearDraw masked = facet$maskedClearDraw();
                long maskedBefore = masked.maskedDraws();
                deferredOwner.recordChainPairDeferredClear(deferredClearIdentity, this.frame.commandBuffer,
                        passWidth, passHeight, deferredClearColors, passRenderPass, masked);
                if (masked.maskedDraws() != maskedBefore) {
                    // The masked form set the dynamic viewport and scissor to the clear rect,
                    // which the trackers do not describe: invalidate them so the window's own
                    // setViewportAndScissor below re-emits instead of matching a stale record.
                    this.passVpW = this.passVpH = this.passScW = this.passScH = -1;
                }
            }
        }
        this.activeImmediateTarget = this.targetRegistry.currentIdentity();
        // The window's pass area stays the frame's extent: a chain pair at its framebuffer's size (the minimap's,
        // the loading screen's 256x256) is smaller than the window, and narrowing the pass-level viewport and the
        // group rectangles to it would change what every existing off-target window draws. Only a routed terrain
        // pass states a different area, and it states its own.
        this.passAreaWidth = this.targetWidth;
        this.passAreaHeight = this.targetHeight;
        this.frame.commandState.beginPass(this.activeImmediateTarget);
        org.soutalab.facet.vulkan.VulkanDisplayListCensus.setRenderPassOpen(true);
        setViewportAndScissor(stack, this.passAreaWidth, this.passAreaHeight);
        // A measured marker, not a mode. The loading screen's frame image is uniform white, and on an image that is
        // already white "the composite wrote the white it sampled" and "nothing in the frame's pass wrote at all" are
        // the same picture. Clearing the frame image to a colour no game draw uses, at the head of the frame's own
        // pass, separates them: the marker still there at the end of the frame means every draw of that pass was lost,
        // and a white field means the composite's own sample was white. Once per frame, gated like the other probes.
        if (windowIdentity && FRAME_CLEAR_MARK && this.frameClearMarkFrame != this.frame.frameId) {
            this.frameClearMarkFrame = this.frame.frameId;
            org.lwjgl.vulkan.VkClearAttachment.Buffer markAttachment =
                    org.lwjgl.vulkan.VkClearAttachment.calloc(1, stack);
            markAttachment.get(0).aspectMask(VK_IMAGE_ASPECT_COLOR_BIT).colorAttachment(0);
            markAttachment.get(0).clearValue().color().float32(0, 0.0f);
            markAttachment.get(0).clearValue().color().float32(1, 1.0f);
            markAttachment.get(0).clearValue().color().float32(2, 0.0f);
            markAttachment.get(0).clearValue().color().float32(3, 1.0f);
            org.lwjgl.vulkan.VkClearRect.Buffer markRect = org.lwjgl.vulkan.VkClearRect.calloc(1, stack);
            markRect.get(0).rect().offset().set(0, 0);
            markRect.get(0).rect().extent().set(this.targetWidth, this.targetHeight);
            markRect.get(0).baseArrayLayer(0).layerCount(1);
            vkCmdClearAttachments(this.frame.commandBuffer, markAttachment, markRect);
        }
        if (!this.targetRegistry.currentIsMain()) {
            long passIdentity = this.targetRegistry.currentIdentity();
            this.offTargetPassGroupsByTarget.put(passIdentity,
                    this.offTargetPassGroupsByTarget.get(passIdentity) + countGroupsForTarget(passIdentity));
        }
        // A window of its own: its own render pass over the frame target, so the depth it tests against is whatever
        // that pass loads or the game's last clear left there.
        this.immediateDrawSite = "immediate-only-window";
        org.soutalab.facet.vulkan.FramePassTimings.begin("wrecLoop");
        drawPendingImmediate(Long.valueOf(this.activeImmediateTarget));
        org.soutalab.facet.vulkan.FramePassTimings.end("wrecLoop");
        // The pass close on its own (see winPrefix): the unnamed remainder of a window is either its prefix or this.
        FramePassTimings.begin("winPassEnd");
        vkCmdEndRenderPass(this.frame.commandBuffer);
        this.frame.commandState.endPass();
        this.openPassRenderPass = 0L;
        org.soutalab.facet.vulkan.VulkanDisplayListCensus.setRenderPassOpen(false);
        if (offTarget != null && windowSharedDepthUsed && windowDepthKey != 0L) {
            offTarget.recordChainPairAttachRelease(windowChainIdentity, windowDepthKey);
        }
        FramePassTimings.end("winPassEnd");
        this.frame.gpuMark("win-end");
        if (windowSlot >= 0) {
            vkCmdWriteTimestamp(this.frame.commandBuffer, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.frame.timestampPool,
                    this.frame.facet$timestampPoolBase() + (windowSlot * 2) + 1);
            this.frame.immediatePassTimed = true;
        }
    }


    /** Whether the ring's creation already failed once on this backend, so the fallback is recorded once. */
    boolean frameRingMeshFailed;


    /**
     * {@return the mesh a new immediate group writes into}: a slice of the per-frame linear ring when the ring
     * can serve the group (Stage 2), else an arena slice when one can be handed out, else an owning mesh when
     * the arena's slots are all held by submissions that have not completed.
     * <p>
     * The order is the A-to-B plan's: frame-lifetime geometry - the cloud transfers and {@code VertexBuffer.draw}
     * copies among them - belongs in the ring, whose bump-only slices cannot fragment a persistent allocator;
     * the arena stays as the counted fallback for a group the ring cannot serve (its slot exhausted, or the
     * group outgrew its reservation and promoted), and the owning mesh behind that. Every step down is bounded
     * and counted rather than silent: a frame whose groups are still held (waiting for another render target)
     * can leave both arena slots reserved, and the right answer then is the old behaviour for that group - its
     * own buffers - not a reset of memory a later submission may still be reading, and not a dropped draw.
     * <p>
     * One class never enters the ring (F-2 of the ring records separation): a group being built for a
     * non-main target. Its lifetime is governed by that target's pass schedule, not by the frame's - it
     * waits in the queue across frames until the target is drawn - so its mesh would hold its birth
     * slot's ring across every slot cycle in between, and the slot's reset would stay deferred for
     * exactly the long-lived shape the ring is worst at carrying. The arena-to-owning chain below is
     * its home instead: the same bounded degradation, without pinning the shared ring. The registry's
     * own routing answer decides ({@code currentIsMain}), so the mesh home and the draw routing can
     * never disagree about which target a group belongs to.
     */
    VulkanDynamicMesh facet$newImmediateMesh() {
        if (this.frame.frameArena == null) {
            this.frame.frameArena = new VulkanFrameArena(this.context);
        }
        if (this.targetRegistry.currentIsMain()) {
            try {
                VulkanDynamicMesh ringMesh = this.frame.frameArena.openRingMesh(
                        this.context.facet$frameLinearRing(), this.frame.frameSlot);
                if (ringMesh != null) {
                    return ringMesh;
                }
            } catch (RuntimeException | LinkageError failure) {
                // The ring could not be created (a device-side failure while the arena path may still work):
                // record it once and fall through, rather than refusing every group on the ring's account.
                if (!this.frameRingMeshFailed) {
                    this.frameRingMeshFailed = true;
                    this.reports.record("frame linear ring unavailable for immediate meshes: " + describe(failure)
                            + "; groups fall back to the frame arena");
                }
            }
        }
        VulkanDynamicMesh borrowed = this.frame.frameArena.openMesh();
        if (borrowed != null) {
            return borrowed;
        }
        this.frame.submissionStatistics.noteFrameArenaFallbackGroups();
        return new VulkanDynamicMesh(this.context);
    }


    /** Moves the open group into the flush list together with the matrices it was built with. */

    /** Group starts forced by a close (window/pass boundary), not by the merge predicate refusing. */
    long groupClosesForcingStart;

    void closeCurrentImmediateGroup() {
        if (MERGE_CENSUS && this.currentImmediateMesh != null) {
            // A close ends whatever group was open, so the next offer cannot merge into it and starts a new group for a
            // reason the merge predicate never evaluates. Counting the closes is the cheapest way to see whether these
            // boundaries, rather than the refusals, are what makes 182 groups out of 278 offers.
            this.groupClosesForcingStart++;
        }
        org.soutalab.facet.vulkan.FramePassTimings.begin("closeGroup");
        try {
            closeCurrentImmediateGroupBody();
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("closeGroup");
        }
    }

    final float[] closeProjectionScratch = new float[16];

    float[] lastSharedProjection;

    float[] lastSharedModelView;


    /** {@return the previous clip rectangle when {@code values} equals it, else a new copy that becomes the previous}. */
    int[] facet$shareScissor(int[] values) {
        int[] last = this.lastGroupScissorBox;
        if (last != null && java.util.Arrays.equals(last, values)) {
            return last;
        }
        int[] copy = values.clone();
        this.lastGroupScissorBox = copy;
        return copy;
    }


    /** {@return the last queued group's array when {@code values} equals it, else a new copy that becomes the last}. */
    float[] facet$shareMatrix(float[] values, boolean projection) {
        float[] last = projection ? this.lastSharedProjection : this.lastSharedModelView;
        if (last != null && java.util.Arrays.equals(last, values)) {
            return last;
        }
        float[] copy = values.clone();
        if (projection) {
            this.lastSharedProjection = copy;
        } else {
            this.lastSharedModelView = copy;
        }
        return copy;
    }

    void closeCurrentImmediateGroupBody() {
        // Group boundary for the font batching (task-59): a held run is closed out through the normal path here, so it
        // cannot be appended to a group that opens after it.
        if (this.fontBatch.facet$hasPendingWork()) {
            facet$flushPendingFontBatch("boundary");
        }
        if (this.currentImmediateMesh != null && this.currentGroupUsed) {
            // OpenGL's clip depth runs -1..1 and Vulkan's 0..1, the same remap the terrain projection uses.
            remapClipDepth(this.currentGroupProjection, this.closeProjectionScratch);
            // A group's matrices are read-only once it is queued (the compositor already shares one identity array
            // between groups), so consecutive groups with equal matrices share one array instead of two new ones each:
            // the per-group copies were the largest single item of the client thread's allocation.
            float[] projection = facet$shareMatrix(this.closeProjectionScratch, true);
            float[] modelView = facet$shareMatrix(this.currentGroupModelView, false);
            // The largest group the immediate path closed, in vertices. It is the number that says whether separate
            // batches merged into one draw: the S05 acceptance fixture draws two quads into a single batch and expects to
            // see eight vertices here, where the base-vertex defect would still have shown eight vertices but drawn the
            // second quad with the first quad's four.
            this.immediateStatistics.noteImmediateGroupsClosed();
            if (GroupDecayCensus.ENABLED) {
                GroupDecayCensus.noteClosure(this.worldPassActive, this.endWorldPassFlush);
            }
            int groupVertices = this.currentImmediateMesh.vertexCount();
            if (groupVertices > this.immediateStatistics.immediateMaxGroupVertices()) {
                this.immediateStatistics.setImmediateMaxGroupVertices(groupVertices);
            }
            if (this.formatProbeLogged < 6 && (this.currentGroupFormatId == 5 || this.currentGroupFormatId == 3)) {
                // Raw GL projection against the one that is actually stored and pushed, for the two families that both use
                // a light map. The stored one has been through remapClipDepth and the pushed one through vulkanProjection,
                // so if the depth row changes shape between the two, that is where a wrong depth (or a wrong place) comes
                // from - and the raw values on the left are what GL itself uses.
                this.formatProbeLogged++;
                System.out.println("[Facet] FACET_PROJ_PROBE fmt=" + this.currentGroupFormatId
                        + " rawDepth=(" + round3(this.glProjection[2]) + "," + round3(this.glProjection[6]) + ","
                        + round3(this.glProjection[10]) + "," + round3(this.glProjection[14]) + ")"
                        + " storedDepth=(" + round3(this.currentGroupProjection[2]) + ","
                        + round3(this.currentGroupProjection[6]) + "," + round3(this.currentGroupProjection[10]) + ","
                        + round3(this.currentGroupProjection[14]) + ")"
                        + " rawW=(" + round3(this.glProjection[11]) + "," + round3(this.glProjection[15]) + ")"
                        + " mvT=(" + round3(this.currentGroupModelView[12]) + "," + round3(this.currentGroupModelView[13])
                        + "," + round3(this.currentGroupModelView[14]) + ")"
                        // The mirror's own account of its contents: a texture that only ever received patches would be sampled
                        // in the parts that never arrived, which is what a black particle sprite would look like.
                        + " atlasFull=" + (this.owner.atlasTexture != null && this.owner.atlasTexture.hasFullContent())
                        + " lightmapFull=" + (this.lightmapTexture != null && this.lightmapTexture.hasFullContent())
                        + " groupTexFull=" + this.groupTextureFull());
            }
            // The panorama's six faces, in full and in order, because their *union* is the contract: vanilla's
            // drawPanorama rotates one base matrix by 90/180/-90 degrees about y (k=1..3) and by +/-90 about x
            // (k=4..5) inside a push/pop per face, and the camera sits inside the cube, so the six panels tile the
            // 256x256 viewport between them. Measured (round 224, leg r212-panbounds2-boxprobe): the box they paint is
            // about two thirds covered with one straight edge missing, which is the shape of a *missing neighbour*
            // rather than of a wrong projection - and the group bounds of one jitter all fall in one NDC quadrant
            // (groups 3..8, x <= -0.08, y >= 0.25), which six distinct panel orientations cannot do. The matrices say
            // whether the k rotations reached the group at all. Bounded to the first six panorama groups of the run,
            // which are the six faces of the first jitter.
            boolean panoramaFace = this.currentGroupTexture >= 46 && this.currentGroupTexture <= 51
                    && this.worldPassActive == false;
            if (this.immediateStatistics.immediateGroupsClosed() == 400 || this.immediateStatistics.immediateGroupsClosed() == 1500
                    || this.immediateStatistics.immediateGroupsClosed() == 4000 || this.immediateStatistics.immediateGroupsClosed() == 8000
                    || (panoramaFace && this.panoramaMatrixLogged < 6)) {
                if (panoramaFace && this.panoramaMatrixLogged < 6) {
                    this.panoramaMatrixLogged++;
                }
                // A late group, in full: the first eight groups belong to the loading screen and say nothing about the
                // matrices the frame itself is drawn with, which is what a picture made only of the clear colour
                // needs to be judged against.
                StringBuilder proj = new StringBuilder();
                StringBuilder mv = new StringBuilder();
                for (int i = 0; i < 16; i++) {
                    proj.append(round3(this.currentGroupProjection[i])).append(i == 15 ? "" : ",");
                    mv.append(round3(this.currentGroupModelView[i])).append(i == 15 ? "" : ",");
                }
                System.out.println("[Facet] FACET_MATRIX_DUMP group=" + this.immediateStatistics.immediateGroupsClosed()
                        + " fmt=" + this.currentGroupFormatId + " batches=" + this.currentGroupBatches
                        + " vertices=" + groupVertices + " indices=" + this.currentImmediateMesh.indexCount()
                        + " worldPass=" + this.worldPassActive
                        + " target=" + this.currentGroupTarget + " viewport=" + this.currentGroupViewport
                        + "\n  proj=[" + proj + "]\n  mv=[" + mv + "]"
                        + "\n  raw proj=[" + round3(this.glProjection[0]) + "," + round3(this.glProjection[5]) + ","
                        + round3(this.glProjection[10]) + "," + round3(this.glProjection[14]) + "]");
            }
            if (this.immediateMatrixLogged < 8
                    || (ENQ_ALL_GROUPS && (ENQ_FORMAT < 0 || ENQ_FORMAT == this.currentGroupFormatId))) {
                // The immediate path's own matrices and batch identity, for the first few groups: the first one was normal,
                // so the groups that draw the dark squares have to be found among the others. With
                // -Dfacet.vulkan.enqAll the print covers every group (optionally one format), because the first eight
                // belong to the loading screen and cannot say which matrices the frame an artefact is in was drawn with.
                this.immediateMatrixLogged++;
                System.out.println("[Facet] FACET_IMMEDIATE_ENQ frame=" + this.frame.frameId
                        + " group=" + this.immediateStatistics.immediateGroupsClosed() + " proj=" + round3(projection[2]) + ","
                        + round3(projection[6]) + "," + round3(projection[10]) + "," + round3(projection[14])
                        + " mvT=" + round3(modelView[12]) + "," + round3(modelView[13]) + "," + round3(modelView[14])
                        + " fmt=" + this.currentGroupFormatId + " texture=" + this.currentGroupTexture
                        // The group's own tint is NOT printed here: measured, this line runs before
                        // currentGroupColor is captured (NPE on the first leg that tried), so the draw-moment line
                        // FACET_DRAW_SITE carries it instead - there the colour is the one the draw uses.
                        + " batches=" + this.currentGroupBatches
                        + " target=" + this.currentGroupTarget
                        + " mirrored=" + (this.textureRegistry != null && this.currentGroupTexture != 0
                                && this.textureRegistry.get(this.currentGroupTexture) != null)
                        + " worldPass=" + this.worldPassActive);
            }
            // Both facts are available here and nowhere earlier: the identity the group was accepted under and the
            // texture and format it carries. Noting them at the open was tried and printed nothing, because the open
            // runs on a path that does not always reach a new group.
            if (TARGET_CENSUS_ENABLED) {
                if (facet$noteTargetIdentity(this.currentGroupTarget)) {
                    facet$printTargetImage(this.currentGroupTarget, this.currentGroupTexture, this.currentGroupFormatId);
                }
                facet$noteTargetStage(this.currentGroupTarget, this.currentGroupTexture, this.currentGroupFormatId);
            }
            facet$reportHudGroup(projection);
            facet$noteHudP0Group();
            ImmediateGroup group = ImmediateGroup.obtain(this.currentImmediateMesh, projection, modelView,
                    this.currentGroupFormatId, this.currentGroupTexture,
                    this.currentGroupStateKey, this.currentGroupState, this.currentGroupTarget);
            // Item 312 P0: the flush fit identifies a gui window by this stamp, not by the bracket
            // still being open when the window is flushed - the frame-boundary flush that drains the
            // HUD's groups runs after the bracket closes (see ImmediateGroup.closedInGuiSection).
            // Stamped beside the census note above, under the same bracket read, so the fit and the
            // census count the same population; the fit is not frame-budget gated, so neither is this.
            group.closedInGuiSection = HUD_P0_FRAMES > 0 && FramePassTimings.guiSectionActive();
            // The HUD census' wider stamp: either UI bracket (the overlay, or an open screen) open
            // at the close. Separate from the gui stamp because the item-312 population is the gui
            // bracket alone and must not widen under it; stamped only while the census runs.
            group.closedInUiSection = HudCensus.enabled() && FramePassTimings.uiSectionActive();
            if (group.closedInUiSection) {
                HudCensus.noteGroupClosed(this.frame.frameId);
            }
            // The S5-2 routing stamps: the same bracket read, unconditional (the census
            // stamps above are gated by their censuses and so cannot route on), and the
            // font-run provenance of the submission that built this group.
            group.closedInUiBracket = FramePassTimings.uiSectionActive();
            group.fromFontRun = this.fontRunSubmitting;
            group.drawMode = this.currentGroupDrawMode;
            group.pointSize = this.currentGroupPointSize;
            group.lineWidth = this.currentGroupLineWidth;

            group.color = this.currentGroupColor;
            group.blendSrc = this.currentGroupBlendSrc;
            group.blendDst = this.currentGroupBlendDst;
            group.prepared = this.currentPreparedImmediate;
            group.batches = this.currentGroupBatches;
            // Resolved when the batch was accepted; the draw site re-resolves only if the registry moved since.
            group.textureImage = this.currentGroupTextureImage;
            group.textureMutations = this.textureRegistry == null ? 0L : this.textureRegistry.mutations();
            // The index this group's texture occupies in the shared array, or -1 when it has none. A converted pipeline
            // reads it instead of binding a set of its own; the field exists now so the conversion has its input.
            group.textureArrayIndex = this.currentGroupTextureIndex;
            group.viewportValues = this.currentGroupViewportValues;
            // A texgen group carries its twelve generated-coordinate rows in the same slot; the push writer tells the two
            // apart by length.
            group.texMatrix = this.currentGroupTexGen != null ? this.currentGroupTexGen : this.currentGroupTexMatrix;
            // BH-05: the payload captured when this group was opened, not one rebuilt from the live light state now.
            group.lightParams = this.currentGroupLightParams;
            // The coordinate captured when the group was opened, not the live one: a group the world pass left pending
            // is flushed by endWorldPass after that method has already cleared worldPassActive, so the live value here
            // would say "GUI stage" about the hand and the entities. See currentGroupLightmapCoords.
            group.lightmapCoords = this.currentGroupLightmapCoords;
            // The state captured when the group was opened, not the live state: see currentGroupFog.
            group.fog = this.currentGroupFog;
            // BH-09's late capture, removed (2026-11-29 ruling, slice v040/bh09-rule-removal). The clip a group
            // carries is the one captured where it opened, and nothing else: the late record that used to be
            // taken here - re-reading the live scissor at close when the open-time capture had none - handed a
            // still-open group a clip it was never offered under. The settings screen's pane enables its
            // scissor after the sidebar's labels were offered, so the first pane batch to close the font group
            // clipped every label away (the screen side was fixed in 185bff804 by drawing the sidebar in the
            // scissor-off part of the frame; this slice removes the engine rule itself). The late case is
            // still counted, so the summary keeps saying how often a group closes into a scissor it did not
            // open under - the counter stays as the instrument, the application is gone.
            if (!this.currentGroupScissorEnabled && GROUP_SCISSOR
                    && this.rasterState.scissorTest()
                    && this.rasterState.scissorCalled()) {
                this.immediateStatistics.noteScissorLateCapturedGroups();
            }
            group.scissorBox = this.currentGroupScissor;
            group.scissorEnabled = this.currentGroupScissorEnabled;
            // The highlight probe's accept half: the group's vertex memory is rewritten here, while the batch is still
            // this frame's and before anything can have reused the slice. Bounded and off by default.
            this.highlightProbe.facet$probeHighlightAccept(group, group.mesh);
            group.polygonOffsetEnabled = this.currentGroupPolygonOffsetEnabled;
            group.polygonOffsetFactor = this.currentGroupPolygonOffsetFactor;
            group.polygonOffsetUnits = this.currentGroupPolygonOffsetUnits;
            facet$noteFogCaptureDrift(group);
            group.geometryLease = this.currentGeometryLease;
            this.currentGeometryLease = null;
            group.indexFlushExempt = this.currentGroupIndexFlushExempt;
            group.stamp = GroupStamp.obtain(this.frame.frameId, (int) this.targetRegistry.generation(),
                    group.geometryLease != null, this.worldEpoch);
            this.groupQueueMutation++;
                    this.immediateGroups.add(group);
            if (this.currentGroupTarget != this.targetRegistry.mainIdentity()
                    && this.groupCloseDebugLines < 12) {
                this.groupCloseDebugLines++;
                StackTraceElement[] stack = Thread.currentThread().getStackTrace();
                StringBuilder callers = new StringBuilder(160);
                for (int i = 2; i < Math.min(stack.length, 9); i++) {
                    callers.append(' ').append(stack[i].getClassName())
                            .append('#').append(stack[i].getMethodName());
                }
                System.out.println("[Facet] FACET_GROUP_CLOSE target=0x"
                        + Long.toHexString(this.currentGroupTarget) + " batches=" + group.batches
                        + " queued=" + this.immediateGroups.size() + " callers=" + callers);
            }
            if (GROUP_BOUNDS_DIAGNOSTICS) {
                // Off by default: with the switch off this method keeps the "no caller" property it had, and no line
                // reaches stdout or the report, so runs on the default flags stay comparable with older artifacts.
                this.reports.reportGroupBounds(group);
            }
            if (GuiDrawCensus.ENABLED) {
                // The R-118 census's accept-path seat: every group the immediate path closes is
                // examined here, with the caller stack captured where the group opened.
                GuiDrawCensus.noteGroup("lane2", this.frame.frameId, group, this.currentGroupCensusStack);
            }
        } else if (this.currentGeometryLease != null) {
            this.currentGeometryLease.close();
            this.currentGeometryLease = null;
        } else if (this.currentImmediateMesh != null) {
            this.currentImmediateMesh.delete();
        }
        this.currentImmediateMesh = null;
        this.currentGroupUsed = false;
        this.currentGroupIndexFlushExempt = false;
        this.currentGroupCensusStack = null;
    }


    /**
     * Ends the backend's use of the queue: the idle wait makes the recorded groups unreachable, and then everything the
     * queue still holds is retired.
     * <p>
     * The drain runs again after the move, not only before it. The groups moved here were never submitted, so they are
     * safe to free immediately, and leaving them in the retired list means the last teardown of the process - the one
     * call that has no later drain - would free their meshes never rather than late. Emptying the list in the same call
     * is what makes "released exactly once" true on the final path.
     */
    void discardImmediateGroups() {
        if (!waitForIdle()) return;
        releaseRetiredImmediateGroups();
        int held = this.immediateGroups.size();
        for (ImmediateGroup group : this.immediateGroups) {
            this.frame.retiredImmediateGroups.add(group);
        }
        this.groupQueueMutation++;
            this.immediateGroups.clear();
        this.pendingImmediateIndices = 0;
        if (this.currentGeometryLease != null) {
            this.currentGeometryLease.close();
            this.currentGeometryLease = null;
            this.currentImmediateMesh = null;
        } else if (this.currentImmediateMesh != null) {
            this.currentImmediateMesh.delete();
            this.currentImmediateMesh = null;
        }
        this.currentGroupUsed = false;
        this.immediateStatistics.addGroupsDiscardedAtFullTeardown(held);
        releaseRetiredImmediateGroups();
    }


    /**
     * BH-10's capture histogram as one bracketed field, non-zero slots only.
     * <p>
     * The number that decides the Fancy-cloud question is the {@code 0x0} slot: it is the depth-only pass. A leg
     * whose histogram has {@code 0x0:0} did not draw that pass, and no crop can show the mask's effect there however
     * the flags are set.
     */
    String colorMaskHistogramText() {
        StringBuilder text = new StringBuilder("[");
        boolean any = false;
        for (int mask = 0; mask < this.colorMaskHistogram.length; mask++) {
            if (this.colorMaskHistogram[mask] == 0L) {
                continue;
            }
            if (any) {
                text.append(' ');
            }
            text.append("0x").append(Integer.toHexString(mask)).append(':').append(this.colorMaskHistogram[mask]);
            any = true;
        }
        return text.append(']').toString();
    }


    /** {@return the selectors the push block carried, with their counts} - BH-03's written-value census. */
    String alphaSelectorSummary() {
        if (this.alphaSelectorCounts.isEmpty()) {
            return "none";
        }
        StringBuilder text = new StringBuilder("[");
        boolean first = true;
        for (it.unimi.dsi.fastutil.ints.Int2LongMap.Entry entry : this.alphaSelectorCounts.int2LongEntrySet()) {
            if (!first) {
                text.append(' ');
            }
            text.append("0x").append(Integer.toHexString(entry.getIntKey())).append(':')
                    .append(entry.getLongValue());
            first = false;
        }
        return text.append(']').toString();
    }


    /** {@return the distinct references the push block carried}, decoded, so a leg reads thresholds not bit patterns. */
    String alphaReferenceValueSummary() {
        if (this.alphaReferenceValues.isEmpty()) {
            return "none";
        }
        StringBuilder text = new StringBuilder("[");
        boolean first = true;
        for (int bits : this.alphaReferenceValues) {
            if (!first) {
                text.append(' ');
            }
            text.append(round3(Float.intBitsToFloat(bits)));
            first = false;
        }
        return text.append(']').toString();
    }


    /** The summary's statistics block; printed even when the instrument cannot run, with the reason. */
    String terrainStatisticsSummary() {
        if (this.frame.statisticsPool == 0L) {
            String reason = !this.context.pipelineStatisticsQuerySupported() ? "device"
                    : TerrainStatisticsReport.forceDisabled() ? "disabled" : "unavailable";
            return TerrainStatisticsReport.formatSummary(false, reason, 0L, 0L, 0L, 0L, this.statisticsTotals);
        }
        return TerrainStatisticsReport.formatSummary(true, "", this.frame.statisticsSamples, this.frame.statisticsDroppedPasses,
                this.frame.statisticsDroppedSamples, this.frame.statisticsReadFailures, this.statisticsTotals);
    }


    /**
     * When enabled, the immediate-draw isolation quad is recorded into the terrain pass alongside the terrain,
     * so the frame the validation harness checks carries a draw whose expected pixels are known exactly.
     * {@code -Dfacet.vulkan.uiTest=true}; a measurement switch, never a mode. (The switch's name predates the
     * removal of the UI test quad it originally also gated.)
     */
    static final boolean UI_TEST = DebugProps.bool("facet.vulkan.uiTest");

    final boolean uiTestEnabled = UI_TEST;


    /**
     * Whether the frame image is marked with a green field at the head of the frame's own pass, so "a draw that wrote
     * white" and "no draw that reached the image" are distinguishable on an image that starts white.
     * {@code -Dfacet.vulkan.frameClearMark=true}; a measurement switch, never a mode.
     */
    static final boolean FRAME_CLEAR_MARK = DebugProps.bool("facet.vulkan.frameClearMark");

    /** The frame whose marker clear has been recorded, so the mark is once per frame. */
    long frameClearMarkFrame = -1L;

    /** Frame-image readbacks taken at window boundaries in the marked run; bounded to the frame's first windows. */
    int frameBoundaryProbes;

    /**
     * A frame whose window boundaries read the frame image back, without the marker clear frame 0 carries.
     * <p>
     * {@code -Dfacet.vulkan.frameAtWindowFrame=<n>}, default -1 (off). The existing per-window readback is gated on
     * {@code frameClearMark} <b>and</b> {@code frameId == 0}, which is the loading phase - and the question it answers
     * ("did a draw's pixels reach the frame image, and does something later replace them?") is asked about a world
     * frame: measured on leg r212-world-hud18, the HUD's 23 groups per frame are created under the main identity with
     * {@code route=frame-image} and a GUI ortho projection, and the frame image at the present still holds the world at
     * the picture's bottom, where the hotbar would be. Those two facts together say the draws are recorded into the
     * frame image's pass and leave no pixels there; the per-window signature is what tells "never written" from
     * "written and then painted over", which no end-of-frame dump can.
     */
    static final long FRAME_AT_WINDOW_FRAME =
            Long.getLong("facet.vulkan.frameAtWindowFrame", -1L).longValue();

    /** How many window boundaries that frame reports; {@code -Dfacet.vulkan.frameAtWindowLines}, default 8. */
    static final int FRAME_AT_WINDOW_LINES =
            Integer.getInteger("facet.vulkan.frameAtWindowLines", 8).intValue();

    /**
     * Whether the game's finished-frame composite is dropped when it samples the image it is drawn into.
     * <p>
     * {@code -Dfacet.vulkan.skipSelfComposite=false} turns the drop off; it is <b>on by default as of round 248</b>,
     * together with {@code ortho} in {@link #scratchZeroWanted}, because the two are one contract: the ortho repair is
     * what makes the composite's full-screen quad draw at all, and without the drop that quad paints the frame image
     * black. The draw is {@code Minecraft.runGameLoop}'s {@code unbindFramebuffer()} + {@code framebufferRender}
     * ({@code Minecraft.java:1234-1237}), which runs after {@code EntityRenderer.updateCameraAndRender} - i.e. after
     * the HUD - with no framebuffer bound, so under GL-less it lands in the frame image (identity 0) and samples the
     * main framebuffer's colour texture, which the adoption path publishes over that same frame image.
     * <p>
     * Measured (leg r212-world-hud25, jar be90e52ccd1a2203, {@code scratchZero=perspective,ortho} alone): frame 150's
     * window readbacks stop at {@code windows=1188} and the present probe then reports {@code windows=1189}, so the
     * blackening draw is in the window the trace could not read; {@code FACET_MIRROR_DRAW frame=100 groupTexture=3
     * mirrorSource=none@1280x720 view=0xe900000000e9 target=0 batches=1} names the composite's source as the published
     * frame image view, and the presented image is a single black colour with the HUD gone
     * ({@code presentedDistinctColours=1 presentedMean=0.0}). Sampling an image while writing it as a colour attachment
     * is invalid usage unless a feedback loop is enabled, so a driver is free to return black.
     * <p>
     * With the drop (leg r212-world-hud26, jar 3cc28cb1a40e0c32): {@code selfCompositeSkips=103} at frame 100 and 167 at
     * frame 200 (one per frame), {@code presentedMean=71.3}, the present's {@code hotbarBand=(72,60,49)}, and the
     * presented PNG carries the hotbar, the crosshair and the HUD text over the world (distinct 11932). The counter
     * {@code selfCompositeSkips} is what makes the drop visible; only a group that samples the frame image's own
     * published colour name under identity 0 matches.
     */
    static final boolean SELF_COMPOSITE_SKIP =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.skipSelfComposite", "true"));

    /**
     * Whether every textured group's descriptor is rebuilt at the draw from the registry's current wrapper.
     * {@code -Dfacet.vulkan.rebuildDescriptors=true}; separates the set the prepare wrote from the set the draw binds.
     */
    static final boolean REBUILD_DESCRIPTORS_AT_DRAW =
            DebugProps.bool("facet.vulkan.rebuildDescriptors");

    /**
     * Whether the first presents report the frame image's and the pair's centre patch.
     * {@code -Dfacet.vulkan.presentPatch=true}; the present is the only point that says what the frame serves.
     * <p>
     * Both the count and the first present it reports are properties, because the phase is what the line means and the
     * default phase was the wrong one: with the count fixed at 8 every band this probe has ever printed came from
     * {@code frame=0} - the loading screen - where the frame image, the chain pair and the default pair all hold the
     * same full-screen composite, so "the hotbar band is the world's colour" was measured on a frame that had no hotbar
     * in any image. {@code -Dfacet.vulkan.presentPatchMinPresent} aims it at the world's own presents.
     */
    static final boolean PRESENT_PATCH_TRACE = DebugProps.bool("facet.vulkan.presentPatch");

    /**
     * Whether the present drains the bound target's pending immediate work before it blits, matching GL's
     * swap-point ordering. {@code -Dfacet.vulkan.presentFlushPending=false} keeps the old defer-to-the-next-
     * boundary behaviour for comparison legs.
     */
    static final boolean PRESENT_FLUSH_PENDING =
            !"false".equalsIgnoreCase(System.getProperty("facet.vulkan.presentFlushPending", "true"));

    /** How many presents report the patch line; {@code -Dfacet.vulkan.presentPatchLines}. */
    static final int PRESENT_PATCH_LINES =
            Integer.getInteger("facet.vulkan.presentPatchLines", 8).intValue();

    /** The first present (1-based) that reports it; {@code -Dfacet.vulkan.presentPatchMinPresent}. */
    static final int PRESENT_PATCH_MIN_PRESENT =
            Integer.getInteger("facet.vulkan.presentPatchMinPresent", 1).intValue();

    int presentPatchLogs;

    /**
     * Whether the chain pair is cleared to magenta at the head of the frame's own window, once per frame.
     * {@code -Dfacet.vulkan.pairProbeClear=true}; a measurement switch that makes the pair unmistakable to the draw
     * that samples it, never a mode.
     */
    static final boolean PAIR_PROBE_CLEAR = DebugProps.bool("facet.vulkan.pairProbeClear");

    long pairProbeClearFrame = -1L;

    /** The last traced centre colours, so the per-window trace prints changes rather than every window. */
    String lastFrameCentre = "";

    String lastPairCentre = "";

    /** Lines the flip trace has written; bounded so a scene that never settles cannot fill the log. */
    int splashFlipLogs;

    void recordHandoff(long nanos) {
        this.frame.handoffNanos += nanos;
        this.frame.handoffSamples++;
        if (nanos > this.frame.handoffWorstNanos) {
            this.frame.handoffWorstNanos = nanos;
        }
    }


    /** {@return the average and worst CPU time of the GL/Vulkan handoff since the last call, or null} */
    String takeHandoffSummary() {
        if (this.frame.handoffSamples == 0) {
            return null;
        }
        String summary = "handoff: avg " + (this.frame.handoffNanos / this.frame.handoffSamples / 1000L) + " us over "
                + this.frame.handoffSamples + " calls (" + this.frame.frameOpens + " opens, " + this.frame.frameCloses + " closes, "
                + this.renderCalls + " pass calls), worst " + (this.frame.handoffWorstNanos / 1000L) + " us";
        this.frame.frameOpens = 0;
        this.frame.frameCloses = 0;
        this.renderCalls = 0;
        this.frame.handoffNanos = 0L;
        this.frame.handoffSamples = 0L;
        this.frame.handoffWorstNanos = 0L;
        return summary;
    }

    public String getTransferQueueDebugString() {
        // The debug overlay shows this line, so it carries the backend's own state: without it a terrain pass that
        // silently skips (missing textures, no frame target, a failed pipeline) would look like a rendering bug.
        String handoff = takeHandoffSummary();
        String detail = this.frameTarget == null ? null : this.frameTarget.takeTimingSummary();
        String base = describe();
        String withHandoff = handoff == null ? base : base + " | " + handoff;
        String withDetail = detail == null ? withHandoff : withHandoff + " | " + detail;
        return withDetail + " | " + this.owner.verificationSummary();
    }


    /**
     * Prints the flush-reason census with the verification summary, which is known to reach the log.
     * <p>
     * The two halves have different prices and are therefore gated differently. {@code FACET_FLUSH_SOURCES} is the
     * stack-walk census ({@code -Dfacet.vulkan.flushReasonCensus}), which pays a {@code getStackTrace} per flush and
     * is why it is opt-in. {@code FACET_FLUSH_SITES} is the twelve-slot counter {@link #facet$noteFlushSite} keeps
     * on every call site, which costs one array increment and is always on - so it is printed whenever it holds
     * anything, and a leg no longer needs the expensive census to say which sites opened its windows. Measured on leg
     * {@code r41a-census}: the stack-walk census named the same sites the counters already had, at 13 post-chain
     * windows a frame, so the free half is the half a round should read first.
     */
    void facet$reportFlushReasonsForSummary() {
        StringBuilder sites = new StringBuilder();
        for (int i = 0; i < this.flushSiteCounts.length; i++) {
            if (this.flushSiteCounts[i] > 0) {
                sites.append(' ').append(i < FLUSH_SITE_NAMES.length ? FLUSH_SITE_NAMES[i] : String.valueOf(i))
                        .append('=').append(this.flushSiteCounts[i]);
            }
        }
        if (sites.length() > 0) {
            System.out.println("[Facet] FACET_FLUSH_SITES" + sites);
        }
        if (!FLUSH_REASON_CENSUS || this.flushReasons.isEmpty()) {
            return;
        }
        java.util.List<java.util.Map.Entry<String, Integer>> rows =
                new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(this.flushReasons.entrySet());
        rows.sort((a, b) -> Integer.compare(b.getValue().intValue(), a.getValue().intValue()));
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < rows.size() && i < 12; i++) {
            line.append(' ').append(rows.get(i).getKey()).append('=').append(rows.get(i).getValue());
        }
        System.out.println("[Facet] FACET_FLUSH_SOURCES total=" + this.flushReasonCount + " [" + line + "]");
        this.reports.record("flush sources total=" + this.flushReasonCount + " [" + line + "]");
    }

    void facet$printVerificationSummary(String trigger, boolean snapshot) {
        facet$reportFlushReasonsForSummary();
        if (!snapshot) {
            // The pass census line, at the same point and for the same reason as the flush census above:
            // its own shutdown hook does not reach the log in every teardown shape, and printing here does
            // not depend on that - world teardown and the fixture's final request are both inside the
            // log's lifetime.
            facet$printNoopCensus(trigger);
            // The font census, at the same point and for the same reason: its only other exits are the world
            // teardown a fixture that exits with its world loaded never reaches, and the exit hook below, whose
            // descriptor write a harness that kills the process never runs. Measured on the ImmediatelyFast
            // Gate 0 font legs: the FACET_VERIFY lines arrived through this very path while
            // FACET_FONT_WITNESS_CENSUS appeared in no file of the run, so the witness that closes the font
            // runs was unreadable in exactly the legs that measured the font scene. One-shot, so the teardown
            // call after this one prints nothing twice.
            facet$printFontRunCensus();
        }
        // The guard and the line's shape live in BackendReport now; the counter text is still this class's.
        this.report.printSummary(trigger, this.owner.verificationSummary(), snapshot);
    }


    /**
     * Prints the native pass registry's census line, naming the trigger. The old entrance no-op
     * censuses (FACET_NOOP_CENSUS / FACET_NOOP_DRAWING) were deleted with the old GLSM census
     * family at E4-b1 (Neon door ruling, family 8); this print keeps the registry's own line at the
     * same point in the verification summary.
     */
    void facet$printNoopCensus(String trigger) {
        System.out.println(this.nativePassRegistry.censusLine(trigger));
    }


    // ------------------------------------------------------------------ upload path


    /**
     * Decodes the first vertex of the first uploaded mesh and records it. The values the shader receives are the
     * only way to tell an attribute-layout problem from a transform problem, and the upload path already has the
     * bytes in hand.
     */
    /** Regions whose upload was abandoned because a resource could not be built. */
    int regionUploadFailures;

    String lastRegionUploadFailure = "none";

    /**
     * Sections a failed region upload left un-built, counted for the acceptance (BH-25). Before the fix the same
     * failure left them marked built, so this number was invisible: it was zero because nothing distinguished the two.
     */
    int sectionsLeftUnbuilt;


    // ------------------------------------------------------------------ draw path


    static boolean facet$routeTerrainToDepthTarget(boolean enabled, boolean currentIsMain, boolean depthIsMainDepth,
            long identity, boolean pairExists, int pairWidth, int pairHeight, int depthWidth, int depthHeight,
            boolean depthShared, int pairColorCount) {
        return Lane2OffscreenFboRouter.facet$routeTerrainToDepthTarget(enabled, currentIsMain, depthIsMainDepth, identity, pairExists, pairWidth, pairHeight, depthWidth, depthHeight, depthShared, pairColorCount);
    }


    static String facet$depthTargetRefusal(boolean enabled, boolean currentIsMain, boolean depthIsMainDepth,
            long identity, boolean pairExists, int pairWidth, int pairHeight, int depthWidth, int depthHeight,
            boolean depthShared, int pairColorCount) {
        return Lane2OffscreenFboRouter.facet$depthTargetRefusal(enabled, currentIsMain, depthIsMainDepth, identity, pairExists, pairWidth, pairHeight, depthWidth, depthHeight, depthShared, pairColorCount);
    }


    /**
     * Resolves the depth texture recorded for an identity's framebuffer, as {@code {texture, width, height, source}}.
     * <p>
     * Two layers, and they answer different questions. The publication record is filled at framebuffer-bind time by the
     * hint's raw-bind report; a bind that route does not report leaves the identity's entry empty (measured on the
     * shadow family, leg 14: the record was empty for the shadow framebuffers while the stub's own record named their
     * depth texture). The stub's record is keyed by the bound GL name, and a bind flushes the old target's window before
     * the identity switches, so it answers for the target that is bound now.
     * <p>
     * {@code source} is 0 when the publication record named the texture and the GL framebuffer name when the stub's
     * record did, so a census line can say which layer answered without a second lookup. Null when neither has a depth
     * texture for this identity. Both the window path and the routed pass ask this one question here rather than
     * carrying two copies of it.
     */
    int[] facet$depthTextureForTarget(long identity) {
        int depthTexture = this.publishedTextures.depthTexture(identity);
        int source = 0;
        if (depthTexture == 0) {
            int boundFbo = drawFramebufferBinding();
            if (boundFbo > 0) {
                depthTexture = FramebufferAttachmentTable.current().depthTexture(boundFbo);
                source = boundFbo;
            }
        }
        if (depthTexture == 0) {
            return null;
        }
        int[] size = textureSize(depthTexture);
        if (size == null || size.length < 2 || size[0] <= 0 || size[1] <= 0) {
            return new int[] {depthTexture, 0, 0, source};
        }
        return new int[] {depthTexture, size[0], size[1], source};
    }


    long[] facet$routeTerrainPassToDepthTarget(String passName, long renderPass) {
        return this.offscreenFboRouter.facet$routeTerrainPassToDepthTarget(passName, renderPass);
    }


    /**
     * {@return whether the depth half of a routed pass's owed clear may run in {@code frameSerial}}.
     * <p>
     * Two shapes of pair depth, two guards. A pair borrowing a shared depth image (a nonzero {@code depthKey}) is
     * guarded by the shared rule, {@link GllessFrameTarget#facet$sharedDepthClearNeeded}: once per frame per
     * depth key, because the family of framebuffers attaching that texture shares the one image. A pair on its
     * own depth (key 0) has no family to guard against - the image is this pair's alone - and the once-per-frame
     * rule for its depth half is the per-identity one the consume has already passed
     * ({@link #facet$pairClearNeeded}). The shared rule answers {@code false} for key 0 by design ("nothing to
     * guard"), so reading it directly here would strip the depth half of every private-depth pair's owed clear -
     * and refuse its self-test arm with it - leaving that clear pending for a later window to land after the
     * pass drew, which is the erasure item 384 measured on the bound-target route.
     * <p>
     * Package-private and static so the rule is pinned without a device, like the shared rule it extends.
     */
    static boolean facet$routedDepthClearAllowed(long depthKey, long clearedFrameSerial, long frameSerial) {
        return depthKey == 0L
                || GllessFrameTarget.facet$sharedDepthClearNeeded(depthKey, clearedFrameSerial, frameSerial);
    }


    void facet$consumeRoutedTargetClear(GllessFrameTarget owner, long identity, long depthKey) {
        this.clearCoordinator.facet$consumeRoutedTargetClear(owner, identity, depthKey);
    }


    /**
     * Opens a timed pass slot for the pack route, mirroring the native pass's arming in
     * {@code recordRenderPass}: the top-of-pipe write lands at the pass' head, and
     * {@link #facet$closePackPassTimestamp} writes the pair and registers the slot under the pack
     * stage's name at the pass' end. The pack route used to record no pass timestamps at all - it
     * returns from {@code recordRenderPass} before that method's own arming - so on a pack scene the
     * readback's pass map stayed empty, the frame budget's terrain column filed zero and
     * {@code FACET_PASS_GPU} never printed (shader-breakdown, 2026-11-27: both runs, 0 lines).
     *
     * @return the armed slot, or -1 when the instrument is not collecting for this frame -
     *         and likewise when the frame's buffer is not recording (the R-120 guard below),
     *         in which case the attempt is counted on the closed counters instead of written
     */
    int facet$beginPackPassTimestamp() {
        if (this.frame.timestampPool == 0L || !this.frame.timestampsUsable || this.timestampSlots >= WINDOW_SLOT_BASE) {
            return -1;
        }
        if (!facet$frameBufferRecording()) {
            // The recording-state precondition (Q5-3, R-120), the named pair's defense form
            // carried to the pack pair: a pack span never writes into a buffer that is not
            // recording. The attempt files on the closed counter and takes the
            // not-collecting shape - no write, -1 returned - and the peeked slot was never
            // consumed, so the close is the existing no-op.
            this.tsClosedBeginAttempts++;
            this.facet$noteClosedRecordAttempt("pack-begin");
            return -1;
        }
        int slot = this.timestampSlots;
        vkCmdWriteTimestamp(this.frame.commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, this.frame.timestampPool,
                this.frame.facet$timestampPoolBase() + (slot * 2));
        return slot;
    }


    /**
     * Closes a pack-route timed slot opened by {@link #facet$beginPackPassTimestamp}: the
     * bottom-of-pipe write after the pass' render pass has ended, and the slot's registration under
     * the pack stage's name ({@code shadow} while the pack renders its shadow map, {@code gbuffers}
     * otherwise) - the names the pack pipeline itself is structured by, which no
     * {@link TerrainRenderPass} can carry because one subpass object serves both stages.
     */
    void facet$closePackPassTimestamp(int slot, boolean shadowStage) {
        if (slot < 0) {
            return;
        }
        if (!facet$frameBufferRecording()) {
            // The R-120 guard, the named pair's close form carried to the pack pair: the
            // begin wrote into a recording buffer and this close finds it ended. The pair
            // is discarded unregistered and the slot count does not advance - the pack
            // pair advances at close, so a discarded pair consumes no slot - and the
            // attempt files on the closed counters instead of reaching the write.
            this.tsClosedCloseAttempts++;
            this.facet$noteClosedRecordAttempt(shadowStage ? "pack-shadow" : "pack-gbuffers");
            return;
        }
        vkCmdWriteTimestamp(this.frame.commandBuffer, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.frame.timestampPool,
                this.frame.facet$timestampPoolBase() + (slot * 2) + 1);
        this.frame.timestampPackPassNames.put(Integer.valueOf(slot), shadowStage ? "shadow" : "gbuffers");
        this.timestampSlots++;
    }


    /**
     * Opens a named native-route timed slot (G2-30's permanent G0 instruments on the fixed
     * stages): the begin takes the slot index immediately (advancing the count before the
     * top-of-pipe write), so a span opened inside another span never reuses the outer span's
     * slot; the close in {@link #facet$closeNamedPassTimestamp} only writes the pair's
     * second half and registers the name. The pre-D11-a discipline (begin peeking the current
     * index, close advancing it) made nested spans share one slot, and the inner close's
     * registration overwrote the outer span's name while the outer close advanced the count
     * past a slot nobody had opened (K3 census: S1_cull_lightgrid / S3_hiz vanished and
     * ghost slots inflated the unavailable count). Returns -1 when the pool is unusable, in
     * which case the close is a no-op and nothing is registered - and likewise when the
     * frame's buffer is not recording (the defense guard below), in which case the attempt
     * is counted on the closed counters instead of written.
     */
    int facet$beginNamedPassTimestamp() {
        if (this.frame.timestampPool == 0L || !this.frame.timestampsUsable || this.timestampSlots >= WINDOW_SLOT_BASE) {
            return -1;
        }
        if (!facet$frameBufferRecording()) {
            // The defense guard (Q12-1, Q12-4; Q5-3 files the timestamp writers under the
            // same precondition, R-120): a named span never writes into a buffer that is
            // not recording. The attempt files on the closed counter and takes the
            // pool-unusable shape - no write, no slot consumed, -1 returned.
            this.tsClosedBeginAttempts++;
            this.facet$noteClosedRecordAttempt("begin");
            return -1;
        }
        int slot = this.timestampSlots++;
        vkCmdWriteTimestamp(this.frame.commandBuffer, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, this.frame.timestampPool,
                this.frame.facet$timestampPoolBase() + (slot * 2));
        return slot;
    }


    /** Closes a slot opened by {@link #facet$beginNamedPassTimestamp} under the given stage name. */
    void facet$closeNamedPassTimestamp(int slot, String name) {
        if (slot < 0) {
            return;
        }
        if (!facet$frameBufferRecording()) {
            // The defense guard (Q12-4, R-120): the begin wrote into a recording buffer and
            // this close finds it ended. The pair is discarded unregistered, so the readback
            // never reads a half-written slot, and the attempt files on the closed counters
            // instead of reaching the write.
            this.tsClosedCloseAttempts++;
            if ("S1_cull_lightgrid".equals(name)) {
                this.tsClosedCloseCullAttempts++;
            } else if ("S3_hiz".equals(name)) {
                this.tsClosedCloseHizAttempts++;
            }
            this.facet$noteClosedRecordAttempt(name != null ? name : "close");
            return;
        }
        vkCmdWriteTimestamp(this.frame.commandBuffer, VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT, this.frame.timestampPool,
                this.frame.facet$timestampPoolBase() + (slot * 2) + 1);
        if (name != null) {
            this.frame.timestampPasses.put(Integer.valueOf(slot), name);
        }
    }


    /**
     * Whether the frame's command buffer is genuinely recording - the canonical state every
     * recording-state guard reads (Q12-3). The tracker mirrors the buffer's native begin/end
     * 1:1; the coordinator's {@code frameBufferOpen} flag is the frame-level acceptance window
     * and can part from the tracker on the abandon seats, so it is not the guards' source.
     */
    boolean facet$frameBufferRecording() {
        return this.frame.commandState != null && this.frame.commandState.recording();
    }


    /** The G2-30 report name of a main terrain layer pass, or null for kinds the report does not name. */
    static String facet$lane1PassTimingName(
            org.soutalab.facet.core.shader.TerrainPassKind kind) {
        return switch (kind) {
            case MAIN_SOLID -> "lane1_solid";
            case MAIN_CUTOUT -> "lane1_cutout";
            case MAIN_TRANSLUCENT -> "lane1_translucent";
            default -> null;
        };
    }


    /**
     * The routed terrain pass' hand-back and draw census, at the end of the pass (item 332).
     * <p>
     * No command is recorded here - the frame pass' {@code finalLayout} is the attachment layout the store now names -
     * but the store's record is what makes the depth copy's {@code oldLayout} readable later in the frame, and a copy
     * whose record says {@code UNDEFINED} discards the depth it is meant to serve (design review §2.4, R4). The draw
     * counts are the pass' own: {@code setLastDrawCommands(0)} ran before its draw loop, so a routed pass that reported
     * zero is a real "routed but empty" and not a stale count from the previous pass (acceptance A2).
     * <p>
     * A no-op for every pass of the default build and for every refused pass: {@code identity} is 0 there.
     */
    void facet$finishRoutedDepthPass(String passName, long identity, long depthKey, int areaWidth,
            int areaHeight) {
        if (identity == 0L) {
            return;
        }
        GllessFrameTarget depthOwner = offTargetTarget();
        if (depthOwner != null) {
            depthOwner.recordChainPairAttachRelease(identity, depthKey);
        }
        if (this.terrainDepthTargetDrawLogs < 12) {
            this.terrainDepthTargetDrawLogs++;
            System.out.println("[Facet] FACET_TERRAIN_DEPTH_TARGET_DRAW pass=" + passName
                    + " identity=0x" + Long.toHexString(identity)
                    + " commands=" + this.terrainStatistics.lastDrawCommands()
                    + " sections=" + this.terrainStatistics.lastSectionsDrawn()
                    + " merged=" + this.terrainStatistics.lastDrawCommandsMerged()
                    + " area=" + areaWidth + "x" + areaHeight);
        }
    }


    /**
     * {@code M * P} where {@code M} maps clip z from [-1, 1] to [0, 1] and leaves x, y and w alone. The Y axis is
     * handled by the negative-height viewport instead, so the OpenGL matrices and culling stay untouched.
     */
    Matrix4fc vulkanProjection(Matrix4fc projection) {
        this.vulkanProjection.set(projection);
        // z: OpenGL clip depth [-1, 1] to Vulkan [0, 1]  ->  row 2 becomes 0.5 * (row 2 + row 3)
        float c0z = 0.5f * (projection.m02() + projection.m03());
        float c1z = 0.5f * (projection.m12() + projection.m13());
        float c2z = 0.5f * (projection.m22() + projection.m23());
        float c3z = 0.5f * (projection.m32() + projection.m33());
        // No Y flip: the shared colour image already carries the orientation OpenGL expects, so flipping here (or
        // through a negative-height viewport) rendered the terrain mirror-imaged. Culling compensates instead: the
        // pipelines use VK_FRONT_FACE_CLOCKWISE, because the framebuffer Y axis runs the other way from OpenGL's
        // window coordinates, so GL's counter-clockwise front faces are Vulkan's clockwise ones.
        this.vulkanProjection.m02(c0z);
        this.vulkanProjection.m12(c1z);
        this.vulkanProjection.m22(c2z);
        this.vulkanProjection.m32(c3z);
        return this.vulkanProjection;
    }


    /**
     * {@return the creation generation the framebuffer cache stamped this handle with} (0 when the cache
     * holds no stamp for it - a handle from another creator, or already destroyed). Read by the window-pass
     * breadcrumb at begin time; every framebuffer {@code recordImmediateOnlyPass} begins is resolved through
     * the cache's {@code ensure*} routes, so a 0 there is itself a finding.
     */
    long facet$framebufferGeneration(long framebuffer) {
        return this.framebufferCache == null ? 0L : this.framebufferCache.framebufferGeneration(framebuffer);
    }


    /** The frame target's framebuffer for a render pass; see {@link FramebufferCache#frame}. */
    long ensureFramebuffer(long renderPass) {
        // The attachment view, not the sampling view: this builds a framebuffer over the depth image,
        // and a depth-only view cannot serve a stencil-bearing attachment.
        return framebufferCache().frame(renderPass, this.frameTarget.colorView(), this.frameTarget.depthStencilView(),
                this.targetWidth, this.targetHeight);
    }


    /** The default off-target pair's framebuffer, 0 without an owned pair; see {@link FramebufferCache#offTarget}. */
    long ensureOffTargetFramebuffer(long renderPass) {
        GllessFrameTarget glless = offTargetTarget();
        return glless == null ? 0L
                : framebufferCache().offTarget(renderPass, glless, this.targetWidth, this.targetHeight);
    }


    /** The current identity's chain-pair framebuffer, 0 without owned pairs; see {@link FramebufferCache#chainPair}. */
    long ensureChainPairFramebuffer(long renderPass) {
        GllessFrameTarget glless = offTargetTarget();
        return glless == null ? 0L
                : framebufferCache().chainPair(renderPass, glless, this.targetWidth, this.targetHeight);
    }


    /** Whether an ask for this many colour targets must be served by the multi-target cache entry. */
    static boolean facet$chainPairMultiTarget(int colorCount) {
        return colorCount > 1;
    }


    /**
     * The current identity's chain-pair framebuffer over {@code colorCount} colour targets, 0 without owned
     * pairs; see {@link FramebufferCache#chainPairMulti}. A pass built for several colour targets - the pack
     * terrain path's frame-variant pass declares that many colour attachments plus depth - cannot begin
     * against the one-colour entry's framebuffer, which declares two attachments whatever the pass says: the
     * attachment count is part of what the driver checks when the framebuffer is created
     * (VUID-VkFramebufferCreateInfo-attachmentCount-00876), so a multi-target ask goes to the multi-target
     * entry, the same split the window path makes. A one-colour ask keeps the legacy entry, and its shape,
     * exactly.
     */
    long ensureChainPairFramebuffer(long renderPass, int colorCount) {
        if (!facet$chainPairMultiTarget(colorCount)) {
            return ensureChainPairFramebuffer(renderPass);
        }
        GllessFrameTarget glless = offTargetTarget();
        return glless == null ? 0L
                : framebufferCache().chainPairMulti(renderPass, glless, colorCount, this.targetWidth,
                        this.targetHeight);
    }

    long ensureChainPairFramebuffer(long identity, long renderPass, int colorCount) {
        GllessFrameTarget glless = offTargetTarget();
        if (glless == null) {
            return 0L;
        }
        if (!facet$chainPairMultiTarget(colorCount)) {
            return framebufferCache().chainPair(identity, renderPass, glless, this.targetWidth, this.targetHeight);
        }
        return framebufferCache().chainPairMulti(identity, renderPass, glless, colorCount, this.targetWidth,
                this.targetHeight);
    }


    /** Created on first use: the registry it records into is built with the backend's other render-target state. */
    FramebufferCache framebufferCache() {
        if (this.framebufferCache == null) {
            this.framebufferCache = new FramebufferCache(this.context, this.targetRegistry);
        }
        return this.framebufferCache;
    }

    FramebufferCache framebufferCache;


    /** The owned off-target image pair, or null when this configuration has none (the GL bridge has real ones). */
    GllessFrameTarget offTargetTarget() {
        return this.frameTarget instanceof GllessFrameTarget ? (GllessFrameTarget) this.frameTarget : null;
    }


    /**
     * Lab switch for the clear-attribution latch, on by default, and the control the latch has to be measured against.
     * <p>
     * Off is the pre-latch behaviour: nothing consumes the stub's pending clears at a framebuffer change, so
     * {@code GllessFrameTarget.applyGameClears} reads whatever mask and live {@code glClearColor} are pending at the
     * <em>next</em> window acquire - which for the entity-outline framebuffer is its transparent black, applied to the
     * delivered image mid-frame. The latch has to be shown to change the picture, not just to compile, and this is how
     * one jar produces both legs: same build, same scene, same fixture, one property apart. The two runs and what they
     * measured are named in the task-8 report.
     * <p>
     * It is a nullable Boolean rather than a primitive so the report can say "the latch was on by default" instead of
     * reading a false as if it had been asked for.
     */

    static boolean facet$gameClearLatchEnabled() {
        return Lane2ClearCoordinator.facet$gameClearLatchEnabled();
    }


    /**
     * GLSM stage 2 (S2-2): the pending (latched) clear for an identity, read from the
     * ClearState's per-identity table, its only owner since stage 5 stage 7 deleted the
     * registry's single latch (which one identity's latch silently overwrote another's).
     * Reading consumes nothing.
     */
    GlsmFrameState.PendingClear facet$pendingClear(long identity) {
        return this.glsmFrameState.clearState().peek(identity);
    }


    /**
     * GLSM stage 2 (S2-2): records a clear's application against a slot, under the
     * ClearState's colour-clear ownership rule (the registry's rule, moved verbatim in
     * stage 2). A latched application also consumes the identity's pending record, at the
     * same point the registry's {@code noteClear} consumed its latch.
     *
     * @return whether the clear was accepted (not refused as another slot's collision)
     */
    boolean facet$noteClearApplied(long identity, RenderTargetRegistry.ImageSlot slot,
                                             boolean colour, boolean latched) {
        return this.glsmFrameState.clearState().noteClear(identity, slot, colour, latched);
    }


    /**
     * GLSM stage 2: hands the shared frame state to the frame target the backend currently
     * holds, called when a target is (re)created. The frame identity is a supplier, not a
     * value: the registry's main identity is established after targets exist and can be
     * re-established, and the latch's key must be the registry's answer at the moment of use.
     */
    void facet$attachFrameState() {
        GllessFrameTarget glless = offTargetTarget();
        if (glless != null) {
            glless.facet$attachGlsmFrameState(this.glsmFrameState,
                    () -> this.targetRegistry.mainIdentity());
        }
    }


    void facet$latchGameClearAtTargetChange() {
        this.clearCoordinator.facet$latchGameClearAtTargetChange();
    }


    /**
     * Records a non-main framebuffer's {@code glClear} into the command stream at the position it was issued.
     * <p>
     * Until this existed the clear was counted and dropped, so a {@code framebufferClear()} issued after a draw left
     * the draw in the picture - measured in the fixture's clear-order phase (the blue quad survived a clear that
     * should have erased it). The command that stands in for {@code glClear} depends on where the recording is:
     * inside the pair's own open pass it is {@code vkCmdClearAttachments}; outside a pass it is
     * {@code vkCmdClearColorImage}/{@code vkCmdClearDepthStencilImage} - both recorded after the draws they erase and
     * before the ones that follow, which is GL's own ordering. A pair that does not exist yet skips the replay because
     * its first-use clear already clears with the game's own colour.
     */
    public void facet$gameClear(int mask, int drawFbo) {
        this.clearCoordinator.facet$gameClear(mask, drawFbo);
    }


    void facet$noteGameClearRoute(int drawFbo, int mask, String route, long identity) {
        this.clearCoordinator.facet$noteGameClearRoute(drawFbo, mask, route, identity);
    }


    void facet$recordQueuedClearsInPass(java.util.List<QueuedClear> clears, long identity) {
        this.clearCoordinator.facet$recordQueuedClearsInPass(clears, identity);
    }


    int facet$maskedQueuedClearAttachments(long renderPass) {
        return this.clearCoordinator.facet$maskedQueuedClearAttachments(renderPass);
    }

    /** The count rule behind {@link #facet$maskedQueuedClearAttachments}: chain-pair passes answer their own count (0 = unknown, no masked form), the rest are one-colour. */
    static int facet$maskedClearAttachmentCount(boolean chainPairPass, int chainPairColorCount) {
        return chainPairPass ? chainPairColorCount : 1;
    }


    /** Bounded stack trace for off-target group closes, to find who empties the queue before a clear. */
    int groupCloseDebugLines;


    void facet$reportGameClearLatch(String route, int mask, float[] rgba, double depth) {
        this.clearCoordinator.facet$reportGameClearLatch(route, mask, rgba, depth);
    }


    /** The caller chain of a {@code glClear} routing decision, as {@code class#method} pairs up the stack. */
    static String callers(StackTraceElement[] stack) {
        StringBuilder out = new StringBuilder(200);
        for (int i = 2; i < Math.min(stack.length, 10); i++) {
            out.append(" <- ").append(stack[i].getClassName()).append('#').append(stack[i].getMethodName());
        }
        return out.toString();
    }


    /** Three decimals, the precision the renderer's own state lines use. */
    static float round3(float value) {
        return (float) (Math.round(value * 1000.0D) / 1000.0D);
    }


    /**
     * {@return whether the old frame target may be released and replaced}, given whether its framebuffers could be
     * freed.
     * <p>
     * The release's outcome is the gate, not a report. A cache that could not be emptied still holds framebuffers
     * built over the old target's views, so deleting those views would leave the next window beginning a pass against
     * a framebuffer naming dead attachments - the fault the audit of issue #423 describes (item 372 hole 1). A false
     * keeps the old target and retries the recreation on a later frame, the direction {@code settleGpu}'s own failure
     * already takes.
     */
    static boolean facet$frameTargetReplaceable(boolean framebuffersReleased) {
        return framebuffersReleased;
    }


    /**
     * Frees every cached framebuffer in place.
     *
     * @return whether they were all freed: false when the settle did not land, in which case nothing was touched and
     *     the caller must keep the target these handles name (see {@link #facet$frameTargetReplaceable})
     */
    boolean destroyFramebuffer() {
        // Full target teardown settles once and then frees every framebuffer in place; mid-session replacements
        // retire instead (FramebufferCache). VUID-vkDestroyFramebuffer-framebuffer-00892 is what the settle is for.
        if (this.framebufferCache == null || this.framebufferCache.isEmpty()) {
            return true;
        }
        if (!this.frame.settleGpu("framebuffer release")) {
            // Fail closed, exactly as the callers do: an unsettled GPU means these handles cannot be released yet.
            // Leaking them until process exit is the safe direction.
            return false;
        }
        this.framebufferCache.destroyAll();
        return true;
    }


    /**
     * Sets the pass' full-area viewport and scissor, in the extent the render area is measured in.
     * <p>
     * The extent is an argument rather than {@code targetWidth}/{@code targetHeight} because a routed terrain pass
     * (item 332) attaches a pair at that pair's own extent - the shadow pair is 2048x2048 while the window is not -
     * and a pass-level viewport or scissor left at the window's size would draw the shadow map into a window-sized
     * corner of it. A scissor rectangle that is not inside the render area is the other half of the same mistake
     * (VUID-vkCmdDrawIndexed-None-04789, which the item's acceptance leg gates on), so the area is passed in rather
     * than read from the window. Every other pass passes the frame's extent, which is what this always used.
     */
    void setViewportAndScissor(MemoryStack stack, int areaWidth, int areaHeight) {
        // Both are dynamic state, and dynamic state is not reset by vkCmdBeginRenderPass: within one command buffer
        // the values a previous window set are still in force. The trackers below already hold what the buffer has
        // (they are reset to their never-matching sentinels at beginCommands), so a window that wants the same
        // viewport and scissor as the last one emits nothing. On the measured scene that is 46 vkCmdSet* calls a
        // frame - two per window over 23 windows, of which 13 are GregTech's post chain at the same full-frame
        // extent.
        // P21: a window on the borrowed present image issues the flipped form - the viewport's
        // height negated (its origin stays 0 for the full rect) - because the borrowed image is
        // in display order while every rectangle here is GL order. The full-rect scissor is its
        // own flip, so only the viewport values differ; the trackers hold the issued values, so
        // a borrowed window and an owned window never dedup against each other.
        boolean flip = facet$currentTargetFlipped();
        int vpHeight = flip ? -areaHeight : areaHeight;
        if (this.passVpX == 0 && this.passVpY == 0 && this.passVpW == areaWidth
                && this.passVpH == vpHeight && this.passScX == 0 && this.passScY == 0
                && this.passScW == areaWidth && this.passScH == areaHeight) {
            this.immediateStatistics.noteStateSkipsViewport();
            return;
        }
        org.lwjgl.vulkan.VkViewport.Buffer viewport = org.lwjgl.vulkan.VkViewport.calloc(1, stack);
        // Positive height on owned targets: see vulkanProjection() for why the Vulkan convention is used unchanged.
        viewport.get(0).x(0.0f).y(0.0f).width(areaWidth).height(vpHeight)
                .minDepth(0.0f).maxDepth(1.0f);
        vkCmdSetViewport(this.frame.commandBuffer, 0, viewport);
        org.lwjgl.vulkan.VkRect2D.Buffer scissor = org.lwjgl.vulkan.VkRect2D.calloc(1, stack);
        scissor.get(0).offset().set(0, 0);
        scissor.get(0).extent().set(areaWidth, areaHeight);
        vkCmdSetScissor(this.frame.commandBuffer, 0, scissor);
        this.passVpX = this.passVpY = 0;
        this.passVpW = areaWidth;
        this.passVpH = vpHeight;
        this.passScX = this.passScY = 0;
        this.passScW = areaWidth;
        this.passScH = areaHeight;
    }


    /** Writes one dynamic uniform block and returns its byte offset. */

    /**
     * BH-03's selector for the fragment's alpha comparison: the game's own function (captured into the state array), or
     * the override {@code -Dfacet.glstub.alphaFuncOverride=<GL enum>} when one is set. The override exists so the
     * comparison switch can be verified as a one-jar A/B (GL_LEQUAL/GL_ALWAYS against GL_GREATER on the same cutout
     * geometry) without the fixture growing a knob for every piece of GL state; 0 means "use the game's own".
     */
    static int facet$alphaFuncSelector(int[] state) {
        int captured = state.length > 14 ? state[14] : 0;
        int override = NativeRasterState.alphaFuncOverride();
        // The override applies only where a comparison is in force. Slot 14 encodes "the test is disabled" as 0 - no
        // GL enum is 0 - so overriding a 0 would switch the test *on* with a reference the batch never asked for
        // (measured before this condition: the override leg's census read `[0x203:4536]` with no 0x0 slot at all,
        // i.e. the batches the game draws with the test off were compared against a threshold of 0 and discarded).
        // A measurement switch must change the one thing it names, not the enable as well.
        if (captured == 0) {
            return 0;
        }
        return override != 0 ? override : captured;
    }


    /** Swapchains dropped because the VSync option changed (task-56), so the rebuild is a number, not a claim. */


    /**
     * The pair's clear decision: once per frame per content identity, not once per frame.
     * <p>
     * A pair that already holds this frame's content from another identity is not cleared by this identity's pass -
     * the game clears a framebuffer when it binds it, but two identities sharing one pair means the second clear would
     * erase the first identity's picture. The refusal is counted and named rather than silent, because "the pair was
     * not cleared" and "nothing was drawn into it" look the same in a dump.
     *
     * @param acquired whether the pair's images exist (a recreated pair is UNDEFINED and must be cleared)
     * @param pairIdentity the identity owning the pair, used for the per-identity chain pairs; 0 for the slots that
     *        are not keyed by identity
     * @return whether the caller must record the clear
     */
    boolean facet$pairClearNeeded(RenderTargetRegistry.ImageSlot slot, boolean acquired,
            long contentIdentity) {
        return facet$pairClearNeeded(slot, acquired, contentIdentity, 0L);
    }

    boolean facet$pairClearNeeded(RenderTargetRegistry.ImageSlot slot, boolean acquired,
            long contentIdentity, long pairIdentity) {
        // The frame each pair was last cleared in is the registry's now; the policy below is the backend's, because it
        // is the pair's identity collision and not the registry's business which identity may clear it.
        long clearedFrame = slot == RenderTargetRegistry.ImageSlot.CHAIN_PAIR
                ? this.targetRegistry.chainPairClearedFrame(pairIdentity)
                : this.targetRegistry.pairClearedFrame(slot);
        if (!acquired || clearedFrame != facet$frameSerial()) {
            return true;
        }
        if (contentIdentity == this.targetRegistry.currentIdentity()) {
            // The ordinary repeat: this identity already had its clear this frame.
            return false;
        }
        this.targetStatistics.notePairClearsRefusedOtherIdentity();
        // The label is built here rather than at the call site: it is read only by this refusal, and the call site
        // runs once per off-target window (13 a frame on the measured world scene), so building it there spent a
        // String concatenation and a hex conversion per window on a line that almost never prints.
        String pair = slot == RenderTargetRegistry.ImageSlot.CHAIN_PAIR
                ? "chain-pair:" + Long.toHexString(pairIdentity) : "default-pair";
        this.targetStatistics.setLastPairClearRefusal(pair + ": identity 0x" + Long.toHexString(this.targetRegistry.currentIdentity())
                + " would have cleared a pair holding identity 0x" + Long.toHexString(contentIdentity)
                + "'s content (frame serial " + facet$frameSerial() + ")");
        if (this.pairClearRefusalLogs < 6) {
            this.pairClearRefusalLogs++;
            System.out.println("[Facet] FACET_PAIR_CLEAR_REFUSED " + this.targetStatistics.lastPairClearRefusal());
        }
        return false;
    }


    /**
     * Whether the bound texture is the colour image of the framebuffer the game is currently rendering into.
     * <p>
     * This is what separates the frame's own blit - already presented at the swap point, so GL's copy must stay
     * cancelled - from an overlay that samples a different texture and blends into the frame, such as the entity
     * outline's composite. Asked of the map the game's own binds fill rather than of GL, because under the GL-less
     * window the attachment query is unanswerable and {@link #facet$samplesBoundFramebufferColor(int)} is false
     * there for everything.
     */
    boolean facet$samplesCurrentTargetColor(int texture) {
        if (texture == 0 || this.currentFramebufferIdentity == 0L) {
            return false;
        }
        long[] reported = framebufferColorTexture(this.currentFramebufferIdentity);
        return reported != null && (int) reported[0] == texture;
    }


    /**
     * {@return whether the texture a batch samples is the colour attachment of the framebuffer bound right now}.
     * <p>
     * This is the material that tells a screen composite apart from the hand, an overlay or a mod's format-2 batch:
     * the composite reads the framebuffer it is about to be drawn over, the others do not. The audit asked for the
     * framebuffer to be checked rather than the vertex format alone (S17), and this is that check done on the texture
     * the batch actually binds.
     */
    boolean facet$samplesBoundFramebufferColor(int texture) {
        if (texture == 0) {
            return false;
        }
        int fbo = drawFramebufferBinding();
        if (fbo == 0) {
            return false;
        }
        int type = org.lwjgl.opengl.GL45C.glGetNamedFramebufferAttachmentParameteri(fbo,
                org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0, org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        if (type != org.lwjgl.opengl.GL11.GL_TEXTURE) {
            return false;
        }
        int attached = org.lwjgl.opengl.GL45C.glGetNamedFramebufferAttachmentParameteri(fbo,
                org.lwjgl.opengl.GL30C.GL_COLOR_ATTACHMENT0, org.lwjgl.opengl.GL30C.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        return attached != 0 && attached == texture;
    }


    /**
     * Resolves a texture to its index in the context's bindless array (Stage 5 stage 3, section
     * 3.1) - the re-pointing of the old per-backend texture array registration. Registration itself
     * is no longer demand-driven from here: the texture registry's lifecycle hooks feed the array
     * as textures are created and released (section 3.5), so this is a pure lookup of the handle
     * the registry assigned the texture's GL name. A texture without full content, a device (or
     * kill switch) without a binding, and a name the table never took all answer -1, which keeps
     * the caller on the per-texture path; the hit/miss counters keep their old meaning.
     */
int facet$bindlessIndex(org.soutalab.facet.vulkan.VulkanGlTexture texture, int glTextureId) {
        return this.batchEmitter.facet$bindlessIndex(texture, glTextureId);
    }


    /**
     * Builds a vertex mesh for every captured display list whose geometry changed, and retires the meshes whose lists
     * did (audit N02).
     * <p>
     * This is the model path's first step: the quads were captured while {@code ModelRenderer} compiled its parts into
     * display lists, and a GL display list is replayed under the current matrix (measured: the same list shows a
     * different translation at compile and replay time and still draws correctly), so the geometry only needs the
     * replay-time matrix. Building the mesh here, on the render thread at a safe point, keeps the {@code callList} hook
     * itself free of allocation. Nothing is drawn yet - the counter says how many lists have a mesh ready.
     * <p>
     * The unit of change is a display list's compile generation, not the number of lists in the capture. Every mesh is
     * stamped with the generation it was built from and is reused exactly as it is while its list's generation is
     * unchanged, so one new list no longer rebuilds every mesh in the scene and the rebuild cost stops growing with the
     * list count. A mesh whose generation has moved on - a recompile, a delete, or an id that came back - is retired
     * through {@link VulkanDynamicMesh#retire()}, which hands its buffers to the renderer's retire queue: they are
     * destroyed only after a wait that succeeded, never while a command buffer recorded earlier may still name them.
     * The table is replaced only after the whole build succeeded, so a failure leaves the previous meshes in place, and
     * the meshes that attempt created are released before it returns.
     */
    void facet$buildModelMeshes() {
        // The table, its generation-driven builder and the lending rule moved to ModelGeometryCache (R3a).
        // The capture version is recorded first so the model draw path can ask for one extra build per new capture
        // and no more (see facet$drawModelList): a list compiled after this build is not in the table.
        this.modelMeshBuiltCaptureVersion = org.soutalab.facet.vulkan.VulkanModelQuadCapture.captureVersion();
        this.owner.modelGeometry.build(this.context);
    }


    /**
     * The capture version of the last mesh-table build, so the draw path bounds its own rebuild to one per new
     * capture. A frame counter would have been one rebuild per frame and missed a list compiled after that frame's
     * build - which is the case being fixed; a per-list rule would rebuild once per list in a scene that compiles
     * many at once, and the first rebuild already covers them all.
     */
    int modelMeshBuiltCaptureVersion = -1;


    /** Whether the model meshes are built from the captured display lists (lab switch: off leaves GL drawing them). */
    // On by default since the staged acceptance: two scenes, both GPUs, the model draw inside the default's own
    // run-to-run floor (the spider scene's floor is 0 pixels and the effect 20 of 921600). -Dfacet.vulkan.modelMeshBuild=false
    // and -Dfacet.vulkan.modelDraw=false restore the previous behaviour.
    /** Long like the batch counter: one measured session draws models in the same six-figure volume. */
    static long modelDraws;

    int modelDrawRefusals;

    /** Model draws asked for with no display list current: immediate geometry, not a missing list. */
    int modelNoListCalls;

    /**
     * Model replays whose list has no captured quads but does have a recorded command list, so the GL replay draws it.
     * <p>
     * Kept apart from {@link #modelDrawRefusals} and from the missing-mesh counter: a list recorded by the stub is not
     * lost geometry, and counting it as missing made a mod's skybox read as a renderer defect (ATM3, leg r125-atm3-amd).
     */
    int modelRecordedReplayCalls;

    /** Bounded lines naming the lists that take the recorded replay, so the split is visible in the log. */
    int modelRecordedReplayLogs;

    /** Bounded entry lines: whether the model draw path is reached at all, and with which state. */
    int modelEntryLogs;

    /** How many build-summary lines have been printed; bounded, because the build repeats as lists appear. */
    String modelLastRefusal = "none";

    /** Whether a frame target exists, so a pass can be opened. */
    // frameTargetKnown moved to RenderTargetRegistry (refactoring plan R5), as a latch.
    /** Texture uploads that were made to fail, and the last one, for the failure-path acceptance. */
    int textureUploadFailures;

    String lastTextureUploadFailure = "none";

    /** The texture the immediate path most recently bound. */
    int currentImmediateTexture;

    /** One-shot: the frame's order, for settling whether the window runs before the terrain. */
    boolean windowOrderLogged;

    /** One-shot: the distinct projection depth rows the groups of a frame draw with. */
    int groupDepthRowsSeen;

    /** How many model enqueues have printed their matrices. */
    int modelMatrixLoggedCount;

    /** Model replays that arrived for a target other than the main one: the outline pass's, and anything else off-target. */
    int modelOffTargetCalls;

    int modelOffTargetDraws;

    int modelOffTargetLogs;

    /** How many flush-outcome lines have printed for off-target model batches, and the bound on them. */
    int modelOffTargetFlushLogs;

    static final int MODEL_OFFTARGET_FLUSH_LOG_LIMIT = 6;

    /** The frame and target the last coalesced off-target flush covered, and how many batches it coalesced. */
    long modelOffTargetFlushedFrame = -1L;

    long modelOffTargetFlushedTarget = Long.MIN_VALUE;

    int modelOffTargetCoalesced;

    /** The bound on {@link #modelOffTargetLogs}: the entity scene has one list set per off-target pass. */
    static final int MODEL_OFFTARGET_LOG_LIMIT = 24;

    /** Display lists seen replayed under a texture other than their compile texture, so a layer prints once. */
    final java.util.Set<String> modelLayerLogged = new java.util.HashSet<String>();

    int modelLayerLogs;

    /** The bound on {@link #modelLayerLogs}: the entity scene has one layer (the spider's eyes) per texture. */
    static final int MODEL_LAYER_LOG_LIMIT = 16;

    /** {@return whether the texture of the group being closed reports a complete mirror}. */
    boolean groupTextureFull() {
        try {
            if (this.textureRegistry == null || this.currentGroupTexture == 0) {
                return false;
            }
            org.soutalab.facet.vulkan.VulkanGlTexture texture =
                    this.textureRegistry.get(this.currentGroupTexture);
            return texture != null && texture.hasFullContent();
        } catch (RuntimeException | LinkageError error) {
            return false;
        }
    }


    /** How many immediate groups have printed their raw and stored projections. */
    int formatProbeLogged;

    /** How many particle batches have printed their light coordinates. */
    int lightCoordLogged;

    /** How many immediate groups have printed their matrices. */
    int immediateMatrixLogged;


    /** Panorama faces whose full matrices have been printed, bounded to the six of the first jitter (round 225). */
    int panoramaMatrixLogged;


    /** Whether the once-per-run box-before-the-cube dump has been taken (round 225's coverage mask). */
    boolean boxPreProbeDone;


    /** Bounded count for {@code FACET_MENU_GROUP}, the menu-phase group texture census. */


    /**
     * Whether the per-group push block is memoised: {@code -Dfacet.vulkan.pushBlockCache=true}, off by default.
     * <p>
     * The recording half of the immediate path is 0.95 ms a frame for ~330 groups, and two measurements narrowed it to
     * our own Java work: skipping every {@code vkCmdDrawIndexed} changed the frame by nothing, so the draw calls are
     * not the cost, and 95.9% of the batches repeat byte-identically frame to frame. What repeats is the block itself -
     * the combined matrix, the fog rows, the colour and the light-map coordinates, ~40 float writes plus a 4x4 product
     * per group. Memoising it by the group's inputs replaces that with a 216-byte copy.
     */
    static final boolean PUSH_BLOCK_CACHE = DebugProps.bool("facet.vulkan.pushBlockCache");

    /**
     * {@code -Dfacet.vulkan.frameSignature=true}: per-frame batch-traffic hash, for the "could a recording be reused"
     * census. Off by default - see the hashing site for why the shipped path does not pay for it.
     */
    static final boolean FRAME_SIGNATURE = DebugProps.bool("facet.vulkan.frameSignature");


    /** How many call-site samples were printed per format; three are enough to name the producer. */
    final int[] batchSiteSamples = new int[12];


    /** Time the current batch spent in the pre-draw checks, reported by the batch-timing summary. */
    long batchCheckNanos;


    /**
     * Timestamps of the offer stages of the current batch, in nanoseconds.
     * <p>
     * Sized to the stage numbering, which runs to 11: the first version had nine entries and an index out of range for the
     * last two stages, so the measurement stopped exactly where the queueing work begins.
     */
    final long[] offerStageMarks = new long[16];


    /** Per-stage totals and counts: [stage][0] nanos, [stage][1] batches that reached it. */

    /**
     * Per-batch cumulative times for the three spans of the accept path, filled only with batch timings on. The stage
     * marks cannot carry these: a mark set on one branch makes the interval it starts average across whichever batches
     * marked both ends, which is how a HashMap lookup read as nineteen microseconds.
     */
    long acceptDecideNanos;

    long acceptPreflightNanos;

    long acceptTailNanos;

    /**
     * The part of the accept path's own clock that belongs to the window flush it triggered.
     * <p>
     * {@code immediateSubmitNanos} brackets the whole accept call, and the accept call is where the index bound
     * ({@link #IMMEDIATE_FLUSH_INDICES}) is checked and {@code flushImmediateWindow} runs. The flush is measured on
     * its own as {@code flush}/{@code winRecord}, so counting it inside the accept average as well made the accept
     * path read as the frame's largest single item (0.77 ms of 1.36) when a third of that was the window it started.
     * Subtracting this from the accept total is what separates "the offer costs 2.5 us" from "the offer costs 1.7 us
     * and the window it triggered costs the rest".
     */
    long acceptFlushNanos;


    /**
     * The accept path's two unnamed spans, split so the next optimisation is named rather than guessed.
     * <p>
     * The offer-stage marks say the region between stage 8 and stage 9 costs ~2.2 us and the preflight ~6.8 us, but
     * neither interval has a named owner: the state capture and the key inside the first are measured at ~0.2 us
     * together, and the preflight's own `prepare` bracket covers the mirror supply, the raw-write refresh and the
     * material resolution as one number. These six counters split exactly those intervals - the topology expansion, the
     * matrix capture, the texture-extent lookup and the registry lookup in the first; the mirror supply and the
     * material resolution in the second - so a leg can say which call owns the microseconds instead of a reader
     * inferring it from the code. Filled only with {@code -Dfacet.vulkan.batchTimings=true}.
     */
    final long[] acceptPartsNanos = new long[6];

    final long[] acceptPartsCounts = new long[6];

    static final int PART_EXPAND = 0;

    static final int PART_MATRIX = 1;

    static final int PART_EXTENT = 2;

    static final int PART_REGISTRY = 3;

    static final int PART_SUPPLY = 4;

    static final int PART_PREPARE = 5;

    void facet$noteAcceptPart(int part, long nanos) {
        if (BATCH_TIMINGS) {
            this.acceptPartsNanos[part] += nanos;
            this.acceptPartsCounts[part]++;
        }
    }


    /**
     * The accept path's per-offer duration as a log2 histogram, beside the mean the other counters report.
     * <p>
     * Every accept-path number this project has quoted for ten rounds is a <em>mean</em>: {@code parts[registry]},
     * {@code offerStages[s10]}, {@code batchTimings[nanosPerOffer total]}. A mean over a short interval on a host with
     * an unrelated process holding a core is not a cost - one preemption of 100 us inside a 300 ns body moves the mean
     * by 100 us/n, and at ~665,000 offers a run a 1% preemption rate at 100 us adds ~1 us to every one of them. The
     * stage-8 interval is the proof that this is not hypothetical: its body is a stride compare, two format compares
     * and a null check, and it measures 755 ns.
     * <p>
     * So the mean is reported with the distribution it came from. Bucket {@code b} holds durations in
     * {@code [2^(b-1), 2^b)} nanoseconds, so the percentile bounds are exact upper bounds rather than interpolations:
     * {@code p50<=1024} with {@code max=1234567} says the median offer is a microsecond and the mean is a tail, and
     * {@code p50<=1024} with {@code max=4096} says the microsecond is real work. One array increment per offer, and
     * only under {@link #BATCH_TIMINGS}.
     */
    final long[] batchDistBuckets = new long[65];

    long batchDistMax;

    long batchDistCount;

    void facet$noteBatchDuration(long nanos) {
        this.batchDistCount++;
        if (nanos > this.batchDistMax) {
            this.batchDistMax = nanos;
        }
        // 0 lands in bucket 0; a positive duration lands in the bucket of its highest set bit, so bucket b covers
        // [2^(b-1), 2^b) and the array needs 65 slots for the 2^63 case.
        this.batchDistBuckets[nanos <= 0L ? 0 : 64 - Long.numberOfLeadingZeros(nanos)]++;
    }


    /**
     * {@return the duration at or below which {@code percent} of the samples fall}, from a log2 histogram.
     * <p>
     * Static and package-private so the arithmetic is testable without a device: a percentile that silently reads the
     * wrong bucket would make the distribution as misleading as the mean it is meant to check.
     */
    static long facet$batchDistPercentile(long[] buckets, long count, int percent) {
        if (count <= 0L || percent <= 0) {
            return 0L;
        }
        long target = (count * percent + 99L) / 100L;
        long seen = 0L;
        for (int bucket = 0; bucket < buckets.length; bucket++) {
            seen += buckets[bucket];
            if (seen >= target) {
                // Bucket 0 is "0 ns"; bucket b's exclusive upper bound is 2^b, and 2^63 does not fit a positive long.
                return bucket == 0 ? 0L : bucket >= 63 ? Long.MAX_VALUE : (1L << bucket);
            }
        }
        return Long.MAX_VALUE;
    }


    /** {@return the accept path's per-offer distribution, in nanoseconds, for the batch-timing line}. */
    String batchDistSummary() {
        if (this.batchDistCount == 0L) {
            return "batchDist[none]";
        }
        return "batchDist[p50<=" + facet$batchDistPercentile(this.batchDistBuckets, this.batchDistCount, 50)
                + " p95<=" + facet$batchDistPercentile(this.batchDistBuckets, this.batchDistCount, 95)
                + " p99<=" + facet$batchDistPercentile(this.batchDistBuckets, this.batchDistCount, 99)
                + " max=" + this.batchDistMax + " n=" + this.batchDistCount + "]";
    }


    /** {@return the accept path's three spans, in milliseconds, for the frame statistics}. */
    String acceptSpanSummary() {
        StringBuilder parts = new StringBuilder(" parts[");
        String[] names = {"expand", "matrix", "extent", "registry", "supply", "prepare"};
        for (int i = 0; i < names.length; i++) {
            if (i > 0) parts.append(' ');
            parts.append(names[i]).append('=').append(this.acceptPartsCounts[i] == 0L ? 0L
                    : this.acceptPartsNanos[i] / this.acceptPartsCounts[i]);
        }
        // The sample count each mean was taken over. Without it a part that runs on the slow path only (supply,
        // prepare: ~6 a frame) and one that runs on every offer (~53 a frame) print the same shape, and a leg-to-leg
        // comparison of the two means reads as a regression when it is a different population.
        StringBuilder calls = new StringBuilder(" partCalls[");
        for (int i = 0; i < names.length; i++) {
            if (i > 0) calls.append(' ');
            calls.append(this.acceptPartsCounts[i]);
        }
        return "accept[decideMs=" + (this.acceptDecideNanos / 1000000L)
                + " preflightMs=" + (this.acceptPreflightNanos / 1000000L)
                + " tailMs=" + (this.acceptTailNanos / 1000000L)
                // The window flush the accept call triggered, which immediateSubmitNanos also contains. Subtract it
                // from the accept total before calling the accept path the frame's largest item.
                + " flushMs=" + (this.acceptFlushNanos / 1000000L) + "]" + parts.append(']') + calls.append(']');
    }

    final long[][] offerStageDeltas = new long[16][2];


    /**
     * Measurement switch: counts this frame's immediate groups by the state that decides whether they could share one
     * command, and how many of them draw from the frame arena. Off by default.
     */
    static final boolean MERGE_CENSUS = DebugProps.bool("facet.vulkan.mergeCensus");

    /**
     * {@code -Dfacet.vulkan.splashCensus=true}: resolve each format-2 group's mirror source at the draw.
     * <p>
     * The lookup it gates is the only per-group registry read in the draw loop that no draw decision consumes: it
     * feeds {@code splashSourcedGroups} and arms the one-shot {@code FACET_SPLASH_PAIRPOST} readback. Both are
     * answers to the loading-screen question, which is closed, so the shipping path does not pay a hash under the
     * registry's monitor on every format-2 group of every window for them.
     */
    static final boolean SPLASH_CENSUS = DebugProps.bool("facet.vulkan.splashCensus");

    /** {@code -Dfacet.debug.retainedCensus=true}: how much of a frame is retained geometry, and how it repeats. */
    static final boolean RETAINED_CENSUS = DebugProps.bool("facet.debug.retainedCensus");

    /** {@code -Dfacet.debug.drawKeyCensus=true}: the distinct material keys a frame uses and how often they alternate. */
    static final boolean DRAW_KEY_CENSUS = DebugProps.bool("facet.debug.drawKeyCensus");

    /** {@code -Dfacet.debug.groupCensus=true}: the drawn groups' families and depth/blend state, for the ordering scope. */
    static final boolean GROUP_CENSUS = DebugProps.bool("facet.debug.groupCensus");

    /** Draws per family and state: texture/litItem/unlitItem/colour/other x blend x depthWrite (5 families x 4 states = 20 buckets; index family*4 + blend*2 + depthWrite). */
    final long[] groupCensusCounts = new long[20];

    long groupCensusMain;

    /** {@code -Dfacet.debug.bufferCensus=true}: how many distinct buffers a frame's groups draw from. */
    static final boolean BUFFER_CENSUS = DebugProps.bool("facet.debug.bufferCensus");

    final java.util.Set<Long> bufferCensusVertexBuffers = new java.util.HashSet<Long>();

    final java.util.Set<Long> bufferCensusIndexBuffers = new java.util.HashSet<Long>();

    long bufferCensusGroups;

    long bufferCensusArenaBacked;

    long bufferCensusOwning;

    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap drawKeyCounts =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    long drawKeyGroups;

    long drawKeySwitches;

    long arrayKeyGroups;

    long arrayKeySwitches;

    long arrayKeyPrevious;

    int arrayKeyLargest;

    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap arrayKeyCounts =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    long drawKeyPrevious;

    int drawKeyLargest;

    final java.util.Map<Integer, Integer> retainedCensusByMesh = new java.util.HashMap<Integer, Integer>();

    long retainedCensusGroups;

    long retainedAccept;

    long preTransformEligible;

    long retainedCensusRetained;

    int retainedCensusLargest;

    /** {@code -Dfacet.debug.itemCensus=true}: name the groups the item pipeline draws, up to a bound. */
    static final boolean ITEM_CENSUS = DebugProps.bool("facet.debug.itemCensus");

    static final int ITEM_CENSUS_LIMIT = Integer.getInteger("facet.debug.itemCensusLimit", 40);


    /** Keys the census run by pipeline alone, the ceiling a shared-descriptor design would reach (section 11.5). */
    static final boolean CENSUS_BY_PIPELINE = DebugProps.bool("facet.vulkan.mergeCensusPipelines");

    /** Refusals by the term that actually fired, filled only when {@link #MERGE_CENSUS} is on. */
    final java.util.Map<String, Integer> mergeRefusals = new java.util.TreeMap<>();


    /** The first Minecraft/mod class on the stack, for the census only (a stack walk per call). */
    static String facet$censusCaller() {
        return StackWalker.getInstance().walk(frames -> frames
                .map(StackWalker.StackFrame::getClassName)
                .filter(name -> !name.startsWith("org.soutalab") && !name.startsWith("org.taumc")
                        && !name.startsWith("org.embeddedt") && !name.startsWith("java.")
                        && !name.startsWith("org.lwjgl") && !name.contains("Tessellator")
                        && !name.contains("WorldVertexBufferUploader") && !name.contains("BufferBuilder")
                        && !name.contains("GlStateManager"))
                .findFirst().map(name -> name.substring(name.lastIndexOf('.') + 1)).orElse("?"));
    }

    void mergeRefusal(String term) {
        this.mergeRefusals.merge(term, 1, Integer::sum);
    }


    /** {@return the refusal census, truthful about which term refused}, or empty when unmeasured. */
    public String mergeRefusalSummary() {
        return this.mergeRefusals.toString();
    }

    /** Diagnostic only: refuses every merge, so one offer is one draw - the other end of the design. */
    static final boolean NO_MERGE = DebugProps.bool("facet.vulkan.noMerge");


    /**
     * Whether the per-component push census runs: {@code -Dfacet.debug.pushComponentCensus=true}, off by default.
     * <p>
     * The push-block memo hit 5% of the time although 95.9% of the batch bytes repeat, so one of the block's inputs
     * changes every frame. This compares each component - projection, model view, fog, light parameters, light-map
     * coordinates, state, colour, texture matrix - between consecutive frames, position by position, and prints how
     * many positions changed. A component near zero is stable and cacheable; a component near the group count is the
     * one that keeps the whole block from matching, and is then worth removing rather than caching.
     */
    static final boolean PUSH_COMPONENT_CENSUS =
            DebugProps.bool("facet.debug.pushComponentCensus");

    /** Component slots: projection, modelView, fog, lightParams, lightmapCoords, state, colour, texMatrix. */
    static final int PUSH_COMPONENTS = 12;

    /** How many groups one frame may census; the first frames are what the line reports. */
    static final int PUSH_COMPONENT_LIMIT = 512;

    final long[][] pushComponentHashes =
            new long[PUSH_COMPONENTS][PUSH_COMPONENT_LIMIT];

    final long[][] previousPushComponentHashes =
            new long[PUSH_COMPONENTS][PUSH_COMPONENT_LIMIT];

    final long[] pushComponentChanges = new long[PUSH_COMPONENTS];

    final long[] pushComponentSamples = new long[1];

    int pushComponentCount;

    int pushComponentFrames;

    /** The cap on memoised blocks; a world scene's working set is a few hundred. */
    static final int PUSH_BLOCK_LIMIT = 8192;

    /** The memoised push blocks, keyed by the group inputs that produce them. */
    final it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<byte[]> pushBlocks =
            new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<byte[]>();

    long pushBlockHits;

    long pushBlockMisses;

    long pushBlockClears;


    /**
     * Whether the cross-frame reuse census runs: {@code -Dfacet.vulkan.batchReuseCensus=true}, off by default.
     * <p>
     * Off because it is not cheap: measured on the standard scene it added ~1.3 ms a frame (the leg's interval was
     * 6.22 ms against a 4.88 ms baseline), which is the cost of hashing every batch's source block byte by byte. That
     * tax is why the census is a measurement rather than a feature, and why a real cache would have to earn its
     * lookup back with a cheaper identity than this hash.
     */
    static final boolean BATCH_REUSE_CENSUS =
            DebugProps.bool("facet.vulkan.batchReuseCensus");


    /**
     * How many offered batches are byte-identical repeats of one offered in the previous frame.
     * <p>
     * The immediate path costs 1.97 ms of a 4.88 ms frame (A/B: {@code -Dfacet.vulkan.immediate=false} falls to
     * 2.91 ms). The question the reference pool's item-mesh cache (Angelica) and immediate-mode batching
     * (ImmediatelyFast) both turn on is how much of that work repeats: a batch whose source bytes, state key, format
     * and matrix match one from the previous frame has nothing new to record, so its transform, append and group
     * could be reused rather than rebuilt.
     * <p>
     * Measured per accepted batch by hashing the source vertex block and comparing the tuple against the previous
     * frame's set. The hash reads the same bytes the transform reads, so it is cheap enough for a normal leg; the
     * counters decide whether a cache is worth building.
     */
    final java.util.HashSet<Long> batchReuseThisFrame = new java.util.HashSet<Long>();

    final java.util.HashSet<Long> batchReuseLastFrame = new java.util.HashSet<Long>();

    long batchReuseHits;

    long batchReuseMisses;


    /**
     * Which call site opens an immediate window, counted by the first game frame that names it.
     * <p>
     * Five windows a frame at ~0.15 ms each is the largest fixed cost left on the standard scene (measured: 4308
     * windows over 857 frames, winBarrier+winRecord+winSubmit+winEnd), and the question that decides whether any of
     * them can be removed is <em>who</em> opens them - the game's framebuffer switches, its clears, the terrain pass or
     * this renderer's own frame boundary. The 33 call sites cannot be told apart from the counters alone, so the
     * first few windows name their caller and the census counts the rest by that name.
     */
    final java.util.Map<String, Integer> windowOpenSites = new java.util.LinkedHashMap<String, Integer>();

    /** How many window openings carried a caller census; the rest are counted by site only. */
    int windowOpenSiteLogs;

    /**
     * The site that opened the window currently being recorded.
     * <p>
     * The draw-site census keys groups by {@code immediateDrawSite}, which is the constant
     * {@code immediate-only-window} for every group in this scene - so on its own it says "all groups are drawn in
     * immediate windows" and nothing about <em>which</em> window. Keyed by the opening site instead it answers the
     * question that decides where the window cost can be cut: which of the game's calls carries the group load, and
     * which opens a window that draws almost nothing. Measured that way on the standard scene (771 frames):
     * renderLayer 237,005 groups, beforeUnbind 17,041, worldPassEnd 1,542, clear 55 over 849 openings, present 4.
     */
    String lastWindowOpenSite = "none";

    /** Whether the window-open census runs, which is the same property as the draw-site census it feeds. */
    final boolean windowSiteCensusWanted = DRAW_SITE_CENSUS;


    /** The GL name whose uploads {@code FACET_UPLOAD_CALLER} reports without the sixteen-line bound, or -1. */
    static final int UPLOAD_CALLER_ID = Integer.getInteger("facet.vulkan.uploadCallerId", -1).intValue();

    public static int uploadCallerId() {
        return UPLOAD_CALLER_ID;
    }


    /** How many of the splash's first presents have had their frame image (and the pair) dumped. */
    int splashProbeCount;


    /**
     * The pair readback at the composite: armed when a group samples a published frame texture, taken at the first
     * window boundary after it. The present-time dumps read the pair long after the composite sampled it, so they
     * cannot say whether the pair already held the game's picture when the sample ran.
     */
    boolean splashPairAfterCompositeArmed;

    boolean splashPairAfterCompositeDone;

    String lastGroupDepthRow = "";

    /** Why the last model enqueue returned false; see {@link ModelReplay#facet$enqueueModelMesh}. Reported with the refusal. */
    String modelQueueRefusal = "none";

    /** One-shot: the state the model path is told about depth. */
    boolean modelStateLogged;

    /** Lines of {@code FACET_MODEL_MATRIX} written this run; see {@link VulkanDiagnostics}. */
    int modelMatrixLines;

    /** The bound for that line: it is per model list per frame, so it needs a cap even in a diagnostics run. */
    static final int MODEL_MATRIX_LINES = Integer.getInteger("facet.vulkan.modelMatrixLines", 200);


    /**
     * Whether anything has asked to sample the frame's own colour image through the {@code "frame-image"}
     * publication route this session (a mod program's main input, an immediate batch bound to the main
     * framebuffer's colour name). The borrowed present image is created without SAMPLED usage, so a frame
     * that samples the frame colour cannot hold a borrow: {@code PresentSwapchain} bypasses the borrow
     * while this latch stands, under the same existence rule the post-chain borrow condition applies to
     * its executor - a main-sampling chain that ran once is live machinery whose passes recur while its
     * feature is on (GTCEu's bloom samples main every frame, through {@code ModPrograms}, which the
     * post-chain condition never sees). A scene that never samples its frame colour never sets the latch
     * and keeps the direct present.
     */
    boolean mainColorSampled;


    /**
     * The frame whose {@code "frame-image"} publication was refused because the frame target held a live
     * present borrow, or {@link Long#MIN_VALUE} when no frame has been closed. The refusal keeps the
     * borrowed (non-SAMPLED) image out of every sampler descriptor; {@code ModPrograms} reads this to
     * refuse, for that one frame only, the blend-off pass into main that would otherwise composite the
     * refused chain's cleared intermediate over the world (the borrow closure's second half, the shape
     * {@code PostChainBridge} applies to a main-reading chain over a live borrow).
     */
    long mainColorSampledBorrowClosedFrame = Long.MIN_VALUE;


    /**
     * {@return whether a collected pass list can run natively this frame}.
     * <p>
     * Same readiness the frame path needs: a live frame target, a recording-capable command buffer and an unstalled
     * device. The executor itself is not built until a chain actually arrives, which is most games' never.
     */
    public boolean facet$postChainAvailable() {
        return this.frameTarget != null && !this.frame.gpuStalled && this.frame.commandBuffer != null
                && this.context != null;
    }


    /** Hashes one accepted batch's source bytes with its state and matrix, and counts a previous-frame repeat. */
    void facet$noteBatchReuse(long vertexAddress, int vertexCount, int vertexStride, int formatId,
            int drawMode, int[] state) {
        if (vertexAddress == 0L || vertexCount <= 0 || vertexStride <= 0) {
            return;
        }
        long hash = 0xcbf29ce484222325L;
        int bytes = vertexCount * vertexStride;
        for (int i = 0; i < bytes; i++) {
            hash ^= org.lwjgl.system.MemoryUtil.memGetByte(vertexAddress + i) & 0xFFL;
            hash *= 0x100000001b3L;
        }
        hash ^= ((long) formatId << 32) ^ drawMode;
        hash *= 0x100000001b3L;
        for (int i = 0; i < state.length; i++) {
            hash ^= state[i] & 0xFFFFFFFFL;
            hash *= 0x100000001b3L;
        }
        for (int i = 0; i < 16; i++) {
            hash ^= Float.floatToIntBits(this.glModelView[i]) & 0xFFFFFFFFL;
            hash *= 0x100000001b3L;
        }
        Long key = Long.valueOf(hash);
        if (this.batchReuseLastFrame.contains(key)) {
            this.batchReuseHits++;
        } else {
            this.batchReuseMisses++;
        }
        this.batchReuseThisFrame.add(key);
    }


    /** Publishes this frame's batch hashes as the previous frame's set, at the frame boundary. */
    void facet$swapBatchReuseFrames() {
        this.batchReuseLastFrame.clear();
        this.batchReuseLastFrame.addAll(this.batchReuseThisFrame);
        this.batchReuseThisFrame.clear();
    }


    /**
     * Whether the draw-site census runs: {@code -Dfacet.vulkan.drawSiteCensus=true}, off by default.
     * <p>
     * Off because it is on the shipping path: it built a string from two site names and touched two maps for every
     * drawn group (~330 a frame), which is a tax on the very path it measures. Its measurement is kept - the census
     * that attributed 237,005 groups to the terrain entry and 55 to the game's clear is recorded in the issue and in
     * this method's call site - and it is one property away when the question comes back.
     */
    static final boolean DRAW_SITE_CENSUS = DebugProps.bool("facet.vulkan.drawSiteCensus");


    /** Hashes each push-block component for this group, at its ordinal in the frame. */
    void facet$notePushComponents(ImmediateGroup group) {
        int index = this.pushComponentCount;
        if (index >= PUSH_COMPONENT_LIMIT) {
            return;
        }
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < 16; i++) {
            hash = facet$mixPushKey(hash, Float.floatToRawIntBits(group.projection[i]));
        }
        this.pushComponentHashes[0][index] = hash;
        hash = 0xcbf29ce484222325L;
        for (int i = 0; i < 16; i++) {
            hash = facet$mixPushKey(hash, Float.floatToRawIntBits(group.modelView[i]));
        }
        this.pushComponentHashes[1][index] = hash;
        this.pushComponentHashes[2][index] = facet$mixPushFloats(0xcbf29ce484222325L, group.fog);
        this.pushComponentHashes[3][index] = facet$mixPushFloats(0xcbf29ce484222325L, group.lightParams);
        this.pushComponentHashes[4][index] = facet$mixPushFloats(0xcbf29ce484222325L, group.lightmapCoords);
        hash = 0xcbf29ce484222325L;
        if (group.state != null) {
            for (int value : group.state) {
                hash = facet$mixPushKey(hash, value);
            }
        }
        this.pushComponentHashes[5][index] = hash;
        this.pushComponentHashes[6][index] = facet$mixPushFloats(0xcbf29ce484222325L, group.color);
        this.pushComponentHashes[7][index] = facet$mixPushFloats(0xcbf29ce484222325L, group.texMatrix);
        // The four identity fields the memo also keys on: if a group's ordinal is stable but its texture, format,
        // state key or combine colour moves, the block key moves with it - and only these can be doing that, because
        // the eight components above were measured at zero changes over 774 frames.
        this.pushComponentHashes[8][index] = facet$mixPushFloats(0xcbf29ce484222325L, group.combineColor);
        this.pushComponentHashes[9][index] = facet$mixPushKey(0xcbf29ce484222325L, group.formatId);
        this.pushComponentHashes[10][index] = facet$mixPushKey(0xcbf29ce484222325L, group.texture);
        this.pushComponentHashes[11][index] = facet$mixPushKey(0xcbf29ce484222325L, Float.floatToRawIntBits(
                (float) (group.stateKey ^ (group.stateKey >>> 40))));
        this.pushComponentCount++;
    }


    /** Compares this frame's component hashes with the previous frame's, position by position. */
    void facet$swapPushComponentFrame() {
        if (!PUSH_COMPONENT_CENSUS) {
            return;
        }
        int common = Math.min(this.pushComponentCount, this.pushComponentSamples[0] > 0
                ? Math.min(this.pushComponentCount, PUSH_COMPONENT_LIMIT) : 0);
        for (int component = 0; component < PUSH_COMPONENTS; component++) {
            for (int index = 0; index < common; index++) {
                this.pushComponentSamples[0]++;
                if (this.pushComponentHashes[component][index] != this.previousPushComponentHashes[component][index]) {
                    this.pushComponentChanges[component]++;
                }
            }
        }
        for (int component = 0; component < PUSH_COMPONENTS; component++) {
            System.arraycopy(this.pushComponentHashes[component], 0,
                    this.previousPushComponentHashes[component], 0, PUSH_COMPONENT_LIMIT);
        }
        this.pushComponentFrames++;
        this.pushComponentCount = 0;
        this.pushComponentSamples[0] = this.pushComponentSamples[0] > 0
                ? Math.max(1L, this.pushComponentSamples[0]) : 0L;
    }


    /** {@return the median interval in milliseconds for one arm, from its histogram} */
    double abMedianMillis(int arm) {
        int total = 0;
        for (int bucket = 0; bucket < AB_INTERVAL_BUCKETS; bucket++) {
            total += this.abIntervalHistogram[arm][bucket];
        }
        if (total == 0) {
            return -1.0;
        }
        int half = total / 2;
        int seen = 0;
        for (int bucket = 0; bucket < AB_INTERVAL_BUCKETS; bucket++) {
            seen += this.abIntervalHistogram[arm][bucket];
            if (seen >= half) {
                return bucket + 0.5;
            }
        }
        return AB_INTERVAL_BUCKETS;
    }


    /** {@return the parity A/B's two arms, as recorded milliseconds per window} */
    String abParitySummary() {
        if (AB_PARITY_LABEL.isEmpty()) {
            return "off";
        }
        long cachedRecords = this.windowRecordsByArm[0];
        long baselineRecords = this.windowRecordsByArm[1];
        double cachedMs = cachedRecords == 0 ? -1.0
                : Math.round((double) this.windowRecordNanosByArm[0] / 1000000.0 / cachedRecords * 1000.0) / 1000.0;
        double baselineMs = baselineRecords == 0 ? -1.0
                : Math.round((double) this.windowRecordNanosByArm[1] / 1000000.0 / baselineRecords * 1000.0) / 1000.0;
        long armFrames = this.abFrameIntervals[0];
        long armFramesBaseline = this.abFrameIntervals[1];
        return AB_PARITY_LABEL + " medianArm=" + abMedianMillis(0) + "ms/" + armFrames + " medianBaseline="
                + abMedianMillis(1) + "ms/" + armFramesBaseline + " meanArm="
                + (armFrames == 0 ? -1.0 : Math.round((double) this.abFrameIntervalNanos[0] / 1000000.0 / armFrames * 100.0) / 100.0)
                + " meanBaseline="
                + (armFramesBaseline == 0 ? -1.0 : Math.round((double) this.abFrameIntervalNanos[1] / 1000000.0 / armFramesBaseline * 100.0) / 100.0)
                + " recordCached=" + cachedMs + "ms/" + cachedRecords + " recordBaseline=" + baselineMs + "ms/"
                + baselineRecords;
    }


    /** {@return the per-component change census, one line} */
    String pushComponentSummary() {
        if (!PUSH_COMPONENT_CENSUS || this.pushComponentFrames == 0) {
            return "none";
        }
        String[] names = {"projection", "modelView", "fog", "lightParams", "lightmapCoords", "state", "color",
                "texMatrix", "combineColor", "formatId", "texture", "stateKey"};
        StringBuilder text = new StringBuilder("frames=").append(this.pushComponentFrames);
        for (int component = 0; component < PUSH_COMPONENTS; component++) {
            text.append(' ').append(names[component]).append('=').append(this.pushComponentChanges[component]);
        }
        return text.toString();
    }


    /** {@return a key over every group input the push block is built from}. */
    long facet$pushBlockKey(ImmediateGroup group) {
        long hash = 0xcbf29ce484222325L;
        hash = facet$mixPushKey(hash, group.formatId);
        hash = facet$mixPushKey(hash, group.texture);
        hash = facet$mixPushKey(hash, (int) group.stateKey);
        hash = facet$mixPushKey(hash, (int) (group.stateKey >>> 32));
        if (group.state != null) {
            for (int value : group.state) {
                hash = facet$mixPushKey(hash, value);
            }
        }
        for (int i = 0; i < 16; i++) {
            hash = facet$mixPushKey(hash, Float.floatToRawIntBits(group.projection[i]));
            hash = facet$mixPushKey(hash, Float.floatToRawIntBits(group.modelView[i]));
        }
        hash = facet$mixPushFloats(hash, group.color);
        hash = facet$mixPushFloats(hash, group.combineColor);
        hash = facet$mixPushFloats(hash, group.texMatrix);
        hash = facet$mixPushFloats(hash, group.lightParams);
        hash = facet$mixPushFloats(hash, group.lightmapCoords);
        // The lit fog is part of the block's content: the same group drawn unfogged writes selector 0 at 240,
        // and a cached block from that arm would otherwise be reused unchanged.
        hash = facet$mixPushKey(hash, 0x1f0);
        hash = facet$mixPushFloats(hash, group.fog);
        // The point size is block content too (the record pad's x at 208, for an unlit group): two groups
        // that differ only in the size their point batches asked for must not share a cached block.
        return facet$mixPushKey(hash, Float.floatToRawIntBits(group.pointSize));
    }

    static long facet$mixPushKey(long hash, int value) {
        hash ^= value & 0xFFFFFFFFL;
        return hash * 0x100000001b3L;
    }

    static long facet$mixPushFloats(long hash, float[] values) {
        if (values == null) {
            return facet$mixPushKey(hash, 0x5f3759df);
        }
        hash = facet$mixPushKey(hash, values.length);
        for (float value : values) {
            hash = facet$mixPushKey(hash, Float.floatToRawIntBits(value));
        }
        return hash;
    }


    /** Copies a memoised block into the push buffer; {@return false} when there is none for this key. */
    boolean facet$copyPushBlock(long key, java.nio.ByteBuffer push) {
        byte[] cached = this.pushBlocks.get(key);
        if (cached == null) {
            this.pushBlockMisses++;
            return false;
        }
        push.position(0);
        push.put(cached);
        push.position(0);
        this.pushBlockHits++;
        return true;
    }


    /**
     * Remembers the block just built, so the next group with the same inputs copies it instead.
     * <p>
     * The map is cleared at a frame boundary when it grows past its cap rather than refusing to store: the first
     * version refused, and the loading/splash frames - whose groups differ every frame - filled all 4096 slots before
     * the world ever offered a batch, so every world lookup missed. The working set is ~300 blocks, so a clear costs
     * one frame of misses and the map re-fills from the world's own offers.
     */
    void facet$storePushBlock(long key, java.nio.ByteBuffer push) {
        if (this.pushBlocks.size() >= PUSH_BLOCK_LIMIT) {
            return;
        }
        // 256, the widest block any family writes: the lit ITEM block's fog sits at 224..255, and a 216-byte copy
        // would leave those bytes as whatever the previous group left in the shared buffer.
        byte[] copy = new byte[256];
        int position = push.position();
        push.position(0);
        push.get(copy);
        push.position(position);
        this.pushBlocks.put(key, copy);
    }


    /** Counts one drawn group against the site that recorded it, and the batches it carried. */
    void facet$noteGroupDrawnAtSite(int batches) {
        if (!DRAW_SITE_CENSUS) {
            return;
        }
        String site = this.lastWindowOpenSite + "/" + this.immediateDrawSite;
        Integer groups = this.groupsDrawnBySite.get(site);
        this.groupsDrawnBySite.put(site, Integer.valueOf(groups == null ? 1 : groups.intValue() + 1));
        Integer carried = this.batchesDrawnBySite.get(site);
        this.batchesDrawnBySite.put(site, Integer.valueOf(carried == null ? batches : carried.intValue() + batches));
    }


    /** {@return the draw-site census as {@code site=groups/batches | ...}} */
    String drawSiteSummary() {
        if (this.groupsDrawnBySite.isEmpty()) {
            return "none";
        }
        StringBuilder text = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> entry : this.groupsDrawnBySite.entrySet()) {
            if (text.length() > 0) {
                text.append(" | ");
            }
            Integer batches = this.batchesDrawnBySite.get(entry.getKey());
            text.append(entry.getKey()).append('=').append(entry.getValue()).append('/')
                    .append(batches == null ? 0 : batches.intValue());
        }
        return text.toString();
    }


    /** {@code -Dfacet.debug.drawBench=N}: measure N bind+draw calls on the last mesh of a window. */
    static final int DRAW_BENCH = Integer.getInteger("facet.debug.drawBench", 0);

    transient VulkanDynamicMesh lastDrawnMesh;

    int drawBenchDone;

    long drawBenchBestNanos = Long.MAX_VALUE;


    /**
     * Debug: mirror one GL texture exactly the way a group draw resolves it. The tester's black screen ends on the
     * font atlas' 4096x4224 announcement upload, which needs a group that samples the atlas to happen - a leg whose
     * menus draw the atlas through the renderer's own font path never reaches it. This request is the bridge: it asks
     * the registry for that texture and uploads it, once, through the same code the group path uses.
     */
    static volatile int DEBUG_MIRROR_GL_ID;

    // Read once: this hook runs on every frame boundary, and a System.getProperty per frame is a map lookup inside
    // the frame cost for a property that cannot change after startup.
    static final String DEBUG_ANNOUNCE_REPEAT = System.getProperty("facet.debug.announceRepeat", "");

    static final String DEBUG_ANNOUNCE_GROWTH = System.getProperty("facet.debug.announceGrowth", "");

    static final String DEBUG_ANNOUNCE_LARGE = System.getProperty("facet.debug.announceLarge", "");

    static final boolean DEBUG_ANNOUNCE_ANY = !DEBUG_ANNOUNCE_REPEAT.isEmpty()
            || !DEBUG_ANNOUNCE_GROWTH.isEmpty() || !DEBUG_ANNOUNCE_LARGE.isEmpty();

    static final boolean DEBUG_ATLAS_QUAD = DebugProps.bool("facet.debug.drawAtlasQuad");


    public static void facet$requestDebugMirror(int glTextureId) {
        DEBUG_MIRROR_GL_ID = glTextureId;
    }


    void facet$runDrawBench() {
        if (DRAW_BENCH <= 0 || this.drawBenchDone >= 8 || this.lastDrawnMesh == null || this.frame.commandBuffer == null) {
            return;
        }
        this.drawBenchDone++;
        long start = System.nanoTime();
        for (int i = 0; i < DRAW_BENCH; i++) {
            this.lastDrawnMesh.bindAndDraw(this.frame.commandBuffer, this.immediateBindCache);
        }
        long total = System.nanoTime() - start;
        long perCall = total / DRAW_BENCH;
        // The first runs are cold: this path is entered once per window at most, so the JIT has had no reason to compile
        // it. The minimum over eight windows is the number to quote; a single run read 23 microseconds, which is the
        // cold figure and does not match the 5 microseconds the A/B (frame 7.0 -> 5.3 ms at 196 draws) implies.
        if (perCall < this.drawBenchBestNanos) {
            this.drawBenchBestNanos = perCall;
        }
        System.out.println("[Facet] FACET_DRAW_BENCH run=" + this.drawBenchDone + " n=" + DRAW_BENCH
                + " perCallNanos=" + perCall + " bestNanos=" + this.drawBenchBestNanos);
    }


    /** The terrain begin struct reused across passes, in the window cache's shape; see below. */
    org.lwjgl.vulkan.VkRenderPassBeginInfo cachedTerrainBegin;

    org.lwjgl.vulkan.VkRect2D cachedTerrainBeginArea;

    long cachedTerrainBeginPass;

    long cachedTerrainBeginFramebuffer;

    int cachedTerrainBeginWidth = -1;

    int cachedTerrainBeginHeight = -1;

    boolean cachedTerrainBeginValid;


    /**
     * {@return the terrain pass' render-pass begin info}, reusing the struct and its render area
     * while the pass, the framebuffer and the extent stay the same.
     * <p>
     * The terrain bracket used to calloc a begin struct on the memory stack and refill it on every
     * pass, although its four inputs change only when the routed target does - the same shape the
     * window path's {@link #facet$windowBeginInfo} cache already answers for its windows. The
     * terrain pass attaches no clear values (its attachments load), so the cached struct names none,
     * explicitly, where the stack calloc's zeroing used to say it implicitly. Compared field by
     * field, not by a hash, for the window cache's reason.
     */
    org.lwjgl.vulkan.VkRenderPassBeginInfo facet$terrainBeginInfo(long renderPass, long framebuffer,
                                                                              int width, int height) {
        if (this.cachedTerrainBegin == null) {
            // calloc, not malloc: the rebuild below writes every field of the begin info except pNext, and malloc
            // memory is not zeroed, so a malloc'd struct handed the driver whatever the reused heap block last held
            // as its pNext chain. A non-zero garbage pNext makes the driver walk a bogus extension chain inside
            // vkCmdBeginRenderPass - the biyu_bu v0.3.2 crash (GTX 1650 Ti / 581.29, first splash flush at frame=0,
            // nvoglv64.dll reading address -1) is that shape, and the window cache's fix (calloc + explicit
            // pNext(0L)) is the shape this cache was copied from before that fix landed. The area rect is calloc'd
            // for the same reason, even though both of its fields are rewritten: the cost is once per process, the
            // failure mode is not worth re-deriving if a field is ever added.
            this.cachedTerrainBegin = org.lwjgl.vulkan.VkRenderPassBeginInfo.calloc();
            this.cachedTerrainBeginArea = org.lwjgl.vulkan.VkRect2D.calloc();
            this.cachedTerrainBeginValid = false;
        }
        if (!this.cachedTerrainBeginValid || renderPass != this.cachedTerrainBeginPass
                || framebuffer != this.cachedTerrainBeginFramebuffer
                || width != this.cachedTerrainBeginWidth || height != this.cachedTerrainBeginHeight) {
            org.lwjgl.vulkan.VkRect2D area = this.cachedTerrainBeginArea;
            area.offset().set(0, 0);
            area.extent().set(width, height);
            this.cachedTerrainBegin.sType$Default().pNext(0L).renderPass(renderPass).framebuffer(framebuffer)
                    .renderArea(area).clearValueCount(0).pClearValues(null);
            this.cachedTerrainBeginPass = renderPass;
            this.cachedTerrainBeginFramebuffer = framebuffer;
            this.cachedTerrainBeginWidth = width;
            this.cachedTerrainBeginHeight = height;
            this.cachedTerrainBeginValid = true;
        }
        return this.cachedTerrainBegin;
    }


    /** Counts one window opening against the frame that asked for it, printing the first few callers. */
    void facet$noteWindowOpenSite() {
        if (!this.windowSiteCensusWanted) {
            // The census names the callers that open the frame's windows. It walks the stack, so it is not left on the
            // shipping path once it has answered: measured, the frame's five windows come from the terrain entry (2),
            // the game's framebuffer unbind, its clear, and the world pass' end.
            return;
        }
        String site = "unattributed";
        StackTraceElement[] frames = Thread.currentThread().getStackTrace();
        for (int i = 2; i < frames.length; i++) {
            String name = frames[i].getClassName();
            if (FrameCoordinator.isSeatClass(name)
                    || name.startsWith("java.lang.Thread")) {
                continue;
            }
            // Three frames: the first outside the backend is usually a mixin handler, and the caller behind it is
            // what says which game or mod draw forced the window.
            StringBuilder chain = new StringBuilder();
            for (int j = i; j < frames.length && j < i + 3; j++) {
                if (chain.length() > 0) chain.append('<');
                chain.append(frames[j].getClassName().replaceAll(".*\\.", "")).append('.')
                        .append(frames[j].getMethodName()).append(':').append(frames[j].getLineNumber());
            }
            site = chain.toString();
            break;
        }
        this.lastWindowOpenSite = site;
        Integer seen = this.windowOpenSites.get(site);
        this.windowOpenSites.put(site, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
        if (this.windowOpenSiteLogs < 12) {
            this.windowOpenSiteLogs++;
            System.out.println("[Facet] FACET_WINDOW_SITE frame=" + this.frame.frameId + " site=" + site
                    + " windowsThisFrame=" + this.immediateStatistics.immediateWindowsThisFrame()
                    + " groups=" + this.immediateGroups.size());
        }
    }


    /** {@return the window-opening census, largest first}, or {@code none} before the first window. */
    String windowOpenSiteSummary() {
        if (this.windowOpenSites.isEmpty()) {
            return "none";
        }
        java.util.List<java.util.Map.Entry<String, Integer>> entries =
                new java.util.ArrayList<java.util.Map.Entry<String, Integer>>(this.windowOpenSites.entrySet());
        entries.sort((left, right) -> Integer.compare(right.getValue().intValue(), left.getValue().intValue()));
        StringBuilder text = new StringBuilder();
        for (java.util.Map.Entry<String, Integer> entry : entries) {
            if (text.length() > 0) {
                text.append(" | ");
            }
            text.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return text.toString();
    }


    /**
     * Drops the splash's canvas mirrors once the splash stops uploading.
     * <p>
     * Called from the present hook, which every frame reaches - the world-frame callback does not run in the menu,
     * and that is exactly where the panorama's white lives. The rule is the same: the first frame with no splash
     * upload after one that had them ends the splash, and its canvases must not stay as any texture's content.
     */
    void facet$dropSplashCanvasesAtSplashEnd() {
        if (!this.splashCanvasIds.isEmpty() && !this.splashUploadsThisFrame) {
            for (int id : this.splashCanvasIds) {
                if (this.textureRegistry != null) {
                    // Same rule as the reallocated path: a queued group that samples the canvas is drawn before the
                    // mirror it names is forgotten.
                    if (!this.immediateWindowBusy && queuedGroupUsesTexture(id)) {
                        // An ordering flush (draw before the mirror is forgotten), not a draw boundary.
                        this.pendingWindowTrigger = FramePassTimings.WINDOW_TRIGGER_ORDER;
                        facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_TEXTURE_LIFETIME);
                    }
                    this.textureRegistry.forgetTexture(id);
                }
                this.targetStatistics.noteSplashCanvasInvalidations();
            }
            if (this.targetStatistics.splashCanvasInvalidations() <= 8) {
                this.reports.record("splash ended: dropped " + this.splashCanvasIds.size() + " splash canvas mirror(s) "
                        + this.splashCanvasIds + " (total " + this.targetStatistics.splashCanvasInvalidations() + ")");
            }
            this.splashCanvasIds.clear();
        }
        this.splashUploadsThisFrame = false;
    }


    /** The delivered image's size, from the frame target; the capture's size is not assumed to be it. */
    int immediateOffersThisFrame;


    /** Groups the pre-terrain flush handed over, and how many frames contributed. */
    long preflushGroupsDrained;

    long preflushFrames;

    long lastTerrainIndirectCalls;

    long lastDrawnGroups;

    long lastImmediateWindows;


    /** {@return windows per frame times 100, over the frames this report covers}. */
    long facet$windowsPerFrameX100() {
        long windows = this.immediateStatistics.immediateWindows();
        long delta = windows - this.lastImmediateWindows;
        this.lastImmediateWindows = windows;
        return Math.max(1, this.frameIntervalCount) == 0 ? 0 : (delta * 100L) / Math.max(1, this.frameIntervalCount);
    }

    long textureDrawNanos;

    long textureDrawCount;

    long itemDrawCount;

    long blockDrawCount;

    long particleDrawCount;

    long genericDrawCount;

    long itemDrawNanos;

    long blockDrawNanos;

    long particleDrawNanos;

    long genericDrawNanos;


    /** {@return the immediate groups drawn per frame over the report window}. */
    long facet$drawnGroupsPerFrame() {
        long drawn = this.immediateStatistics.groupDrawCount();
        long delta = drawn - this.lastDrawnGroups;
        this.lastDrawnGroups = drawn;
        return delta / Math.max(1, this.frameIntervalCount);
    }

    long lastTerrainIndirectDraws;


    /** {@return the terrain pass's per-frame recording counts}, as a log fragment. */
    String facet$terrainPerFrameSummary(int frames) {
        if (frames <= 0) {
            return "";
        }
        long calls = 0L;
        long draws = 0L;
        long callDelta = calls - this.lastTerrainIndirectCalls;
        long drawDelta = draws - this.lastTerrainIndirectDraws;
        this.lastTerrainIndirectCalls = calls;
        this.lastTerrainIndirectDraws = draws;
        return " terrainPerFrame[calls=" + (callDelta / frames) + " draws=" + (drawDelta / frames)
                + " drawsPerCall=" + (callDelta == 0 ? 0 : drawDelta / callDelta) + "]";
    }

    long terrainBindNanos;

    long terrainPassBeginNanos;

    long terrainUniformNanos;

    int immediateOffersLastFrame;

    public String facet$serveTextureCopy(int destName, int level, int xoffset, int yoffset,
            int x, int y, int width, int height, int readFbo) {
        return this.owner.copyReadSide.facet$serveTextureCopy(destName, level, xoffset, yoffset, x, y, width, height,
                readFbo);
    }

    public String facet$serveDepthCopy(int sourceDepthTexture, int destDepthTexture,
            int x, int y, int width, int height, int xoffset, int yoffset) {
        return this.owner.copyReadSide.facet$serveDepthCopy(sourceDepthTexture, destDepthTexture, x, y, width, height,
                xoffset, yoffset);
    }

    static String facet$layoutName(int layout) {
        return CopyReadSide.facet$layoutName(layout);
    }

    public boolean facet$readPixels(int readFbo, int x, int y, int width, int height,
            int format, int type, long address) {
        return this.owner.copyReadSide.facet$readPixels(readFbo, x, y, width, height, format, type, address);
    }

    public boolean facet$readPixels(int readFbo, int x, int y, int width, int height,
            int format, int type, long address, long capacity) {
        return this.owner.copyReadSide.facet$readPixels(readFbo, x, y, width, height, format, type, address, capacity);
    }

    public boolean facet$getTexImage(int textureName, int level, int format, int type, long address) {
        return this.owner.copyReadSide.facet$getTexImage(textureName, level, format, type, address);
    }

    public boolean facet$getTexImage(int textureName, int level, int format, int type, long address,
            long capacity) {
        return this.owner.copyReadSide.facet$getTexImage(textureName, level, format, type, address, capacity);
    }


    // The model-draw switches and the fence/descriptor fault switches stay on the backend, declared
    // inside the read side's old region: their readers are the model path (ModelReplay reads the two
    // MODEL fields directly) and the fence/descriptor paths, not the read side.

    /** {@return whether the native model draw experiment is enabled}. */
    public static boolean modelDrawEnabled() {
        return MODEL_DRAW;
    }


    /** Draws only this display list, for isolating one list (0 = all). */
    static final int MODEL_ONLY_LIST = Integer.getInteger("facet.vulkan.modelDrawOnlyList", 0).intValue();


    /**
     * Whether captured display lists are drawn natively.
     * <p>
     * On by default since the staged acceptance: the entity scene (frozen creeper/zombie/spider/enderman in the view
     * cone, captureEntities keeping the live frame) measures the native draw at 0.35 % on AMD and 0.16 % on Intel, at
     * or below the GL replay baseline the same scene takes (1.15 % on AMD) - the texture-ownership work that fixed the
     * light map's delivery is what made the models light correctly. A list whose capture or build fails returns false
     * and the GL replay is not cancelled, so the fallback is the replay that used to run anyway.
     * {@code -Dfacet.vulkan.modelDraw=false} restores the previous behaviour.
     */
    static final boolean MODEL_DRAW = DebugProps.bool("facet.vulkan.modelDraw", true);


    /**
     * Runs a descriptor-set request through the fault switch, so the refusal path can be exercised on a real GPU.
     * <p>
     * The value the pipelines return is what the callers already test against zero, so an injected failure is
     * indistinguishable from a driver refusal - which is exactly the case this is meant to cover.
     */
    static long facet$descriptorSet(long descriptorSet, String site) {
        if (VulkanDescriptorFault.shouldFail(site)) {
            return 0L;
        }
        return descriptorSet;
    }

    public static String facet$mirrorDims(int glTextureId) {
        return CopyReadSide.facet$mirrorDims(glTextureId);
    }

    public static String facet$mirrorProbe(int glTextureId) {
        return CopyReadSide.facet$mirrorProbe(glTextureId);
    }

    static int[] currentViewport() {
        return CopyReadSide.currentViewport();
    }

    static int[] cachedWindowFramebufferSize() {
        return CopyReadSide.cachedWindowFramebufferSize();
    }

    static int[] textureSize(int texture) {
        return CopyReadSide.textureSize(texture);
    }

    /**
     * Mid-frame clear ordering for a framebuffer whose draws the S10 flush already submitted: on, the clear is
     * recorded against the pair image in its own submission (queue order puts it after those draws); off, it
     * latches for the pair's next pass-begin (the pre-standalone behaviour, which leaves the readback observing
     * the uncleared image). Lab switch for A/B attribution.
     */
    static final boolean GAME_CLEAR_STANDALONE =
            !DebugProps.bool("facet.vulkan.disableGameClearStandalone");


    /**
     * Maps an OpenGL blend factor onto its Vulkan equivalent.
     * <p>
     * The numbers are the GL constants Minecraft's own enum carries, recorded here next to the mapping so the
     * correspondence is checkable rather than implied: 0 ZERO, 1 ONE, 768 SRC_COLOR, 769 ONE_MINUS_SRC_COLOR,
     * 770 SRC_ALPHA, 771 ONE_MINUS_SRC_ALPHA, 772 DST_ALPHA, 773 ONE_MINUS_DST_ALPHA, 774 DST_COLOR,
     * 775 ONE_MINUS_DST_COLOR, 776 SRC_ALPHA_SATURATE, 32769 CONSTANT_COLOR, 32770 ONE_MINUS_CONSTANT_COLOR,
     * 32771 CONSTANT_ALPHA, 32772 ONE_MINUS_CONSTANT_ALPHA. An unknown value returns -1 so the caller can refuse the
     * batch rather than silently blend differently.
     */
    static int glBlendFactorToVk(int glFactor) {
        switch (glFactor) {
            case 0: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ZERO;
            case 1: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
            case 768: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_COLOR;
            case 769: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_COLOR;
            case 770: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA;
            case 771: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
            case 772: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_DST_ALPHA;
            case 773: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_ALPHA;
            case 774: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_DST_COLOR;
            case 775: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_DST_COLOR;
            case 776: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA_SATURATE;
            case 32769: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_CONSTANT_COLOR;
            case 32770: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_COLOR;
            case 32771: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_CONSTANT_ALPHA;
            case 32772: return org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_CONSTANT_ALPHA;
            default: return -1;
        }
    }


    /**
     * Draws one synthetic {@code POSITION_COLOR} group with known NDC vertices through the immediate pipeline.
     * <p>
     * This is the isolation test the group-bounds measurement called for: the fixture's real batch is captured,
     * projects on-screen and is still invisible, and disabling the depth test changed nothing. Drawing a quad whose
     * vertices are already in normalised device coordinates, next to the UI test quad that is known to appear,
     * separates the two remaining possibilities with pixels: if this appears, the immediate pipeline rasterises and
     * the fault lies in the batch geometry or its transform; if it does not, the pipeline, its vertex layout or its
     * buffer binding is at fault. The quad is green so it cannot be confused with the red test batch or the textured
     * UI quad.
     */


    /** The model run waiting to be drawn: consecutive compatible runs merge into its command range. */
    VulkanModelInstances.Run pendingModelRun;

    long pendingModelTextureSet;

    float[] pendingModelProjection;

    float[] pendingModelFog;

    long pendingModelViewportHash = Long.MIN_VALUE;

    /**
     * The viewport and scissor the pending run is drawn under, captured from its first group when the run
     * was installed (merging only absorbs runs whose viewport hash matches, so the first group's rectangle
     * is the merged run's). Held as values, not as the group: groups are pooled and recycled, the flush is not.
     */
    int[] pendingModelViewportValues;

    int[] pendingModelScissorBox;

    boolean pendingModelScissorEnabled;

    boolean pendingModelActive;

    /** Model runs drawn and how many of those absorbed a following run; the ratio is the merge rate. */
    long modelRunsDrawn;

    long modelRunsMerged;

    /** Model runs dropped at draw time because modelInstances or bindlessBinding was absent (DP-22). */
    long modelRunDropped;


    /** Draws the model run held back for merging; called before anything else draws or the segment ends. */
    void facet$flushPendingModelRun() {
        if (!this.pendingModelActive) {
            return;
        }
        this.pendingModelActive = false;
        VulkanModelInstances.Run run = this.pendingModelRun;
        this.pendingModelRun = null;
        if (run == null || run.count <= 0 || this.modelInstances == null
                || this.context.facet$bindlessBindingOrNull() == null) {
            if (run != null && run.count > 0) {
                // A run the queue already accounted as drawn (facet$drawModelRun counts the group before
                // the deferred flush) vanished at the draw itself. Counted here, at the seat, under the same
                // counter as the queue-time drop, so opened/drawn/dropped runs reconcile in the summary and a
                // run can never again disappear with every counter reading clean.
                this.modelRunDropped++;
            }
            return;
        }
        // The run's own command state, re-issued at the draw. facet$drawModelRun set the viewport, the
        // scissor and the zero depth bias when the run was queued, but the draw is deferred for merging, and
        // a batch segment flushed in between re-issues its donor's viewport, scissor and depth bias
        // (BatchDrawSink.bindState) - while VulkanModelInstances.draw issues none of them. Without this the
        // run rasterizes under whatever the segment left behind: the BH-09 shape (state read at the wrong
        // time) one stage later, in the presentation of the run rather than in its recording.
        if (this.pendingModelViewportValues != null) {
            int[] rect = facet$viewportScissorRect(this.pendingModelViewportValues,
                    this.pendingModelScissorBox, this.pendingModelScissorEnabled,
                    this.passAreaWidth, this.passAreaHeight);
            facet$issueViewportScissor(rect);
        }
        if (this.passBiasC != 0.0F || this.passBiasS != 0.0F) {
            vkCmdSetDepthBias(this.frame.commandBuffer, 0.0F, 0.0F, 0.0F);
            this.passBiasC = 0.0F;
            this.passBiasS = 0.0F;
        }
        this.modelRunsDrawn++;
        facet$issueFrontFace(run.pipeline.frontFace);
        this.modelInstances.draw(this.frame.commandBuffer, run, this.pendingModelTextureSet,
                this.context.multiDrawIndirectEnabled(), this.pendingModelProjection, this.pendingModelFog);
    }


    /** Whether the last group drawn in this segment was a model run with the pipeline and set recorded below. */


    long modelBoundPipeline = -1L;

    long modelBoundTextureSet = -1L;


    /**
     * {@return whether the descriptor a queued item, block or particle group was prepared with is no longer
     * the set its pipeline's cache holds for the group's key} - the sibling families' shape of the textured
     * family's eviction case in {@link #drawPendingImmediate}.
     * <p>
     * Their caches are keyed by the pair key {@code (texture key * 31) + light map key} - the item family's
     * unlit variant by the texture key alone - because the light map is refreshed every few frames and a set
     * written against its previous view must not be served for the new one. The key is therefore recomputed
     * from the wrappers current at the draw, which makes the query answer "evicted" in the two cases that both
     * need the rebuild it gates: the entry was evicted and its set retired (the completion-gated free does not
     * count the group's still unrecorded use, so the flush would bind a freed set), or the light map moved
     * since the group was prepared and the cache under the current pair key names a different set, or none.
     * The map stays the single authority, exactly as for the textured family.
     */
    boolean facet$siblingSetEvicted(PreparedImmediate prepared, VulkanGlTexture currentTexture) {
        long lightmapKey = this.lightmapTexture == null ? 0L : this.lightmapTexture.key();
        if (prepared.pipeline instanceof VulkanImmediateItemRecordsPipeline itemPipeline) {
            long cacheKey = itemPipeline.lit()
                    ? (currentTexture.key() * 31L) + lightmapKey
                    : currentTexture.key();
            return !itemPipeline.facet$setStillCached(prepared.descriptor, cacheKey);
        }
        if (prepared.pipeline instanceof VulkanImmediateBlockRecordsPipeline blockPipeline) {
            return !blockPipeline.facet$setStillCached(prepared.descriptor,
                    (currentTexture.key() * 31L) + lightmapKey);
        }
        if (prepared.pipeline instanceof VulkanImmediateParticleRecordsPipeline particlePipeline) {
            return !particlePipeline.facet$setStillCached(prepared.descriptor,
                    (currentTexture.key() * 31L) + lightmapKey);
        }
        return false;
    }


    /**
     * Draws the pending groups, optionally only those belonging to one render target.
     * <p>
     * The filter is what makes an off-target pass possible: a Vulkan render pass cannot be begun inside another, so those
     * groups are drawn in their own pass and copied back, and they must not also be drawn in the frame's pass.
     */
    /**
     * Draws the immediate-mode batches accumulated since the last flush.
     * <p>
     * Timing note: the batches arrive while the frame is already past its terrain passes (entities, particles, the
     * GUI), and the bridge only owns the shared images inside a terrain pass. They are therefore drawn with the
     * <em>next</em> frame's first terrain pass, using that pass's own projection and model view. For content that
     * does not move between frames this is invisible; for moving content it is one frame of latency, and the proper
     * fix is a frame the renderer owns outright (stage 7 of the docs/plan.md stages). It is documented rather than
     * hidden.
     */
    /**
     * Frame start for the batch wiring (S5-2 execution record section 2-3): the adapter takes the frame
     * scheduler's slot - the same single source {@link InstanceDataStore#selectSlot} reads - and the frame's
     * first capture segment opens on it. Later segments of the same frame re-open on the same slot.
     */
void facet$beginBatcherFrame() {
        this.batchEmitter.facet$beginBatcherFrame();
    }


    /** Opens a capture segment on the frame's slot when none is open (a later drain segment of this frame). */


    /**
     * Closes the open capture segment and executes its plan, synchronously, at the point the caller has
     * reached. Every flush point is a place where a command that is not the segment's own is about to record,
     * so the segment's draws land exactly where the captured groups stood in the queue.
     *
     * @return whether a non-empty plan was executed
     */
boolean facet$flushBatchSegment() {
        return this.batchEmitter.facet$flushBatchSegment();
    }


    /** The pure half of {@link #facet$batchDistanceKey(ImmediateGroup, VulkanDynamicMesh, java.nio.ByteBuffer)}. */


    /**
     * Attempts to capture this group into the open batch segment at drain time (the capture
     * point is the drain, inside drawPendingImmediate's group loop, where the group's matrices
     * are already in the push block and its mesh is final). The prepared pipeline is the twin
     * itself - every family's only form is the record-reading one since Stage 5 stage 6, so
     * there is no original-to-twin resolution left to perform.
     * <p>
     * The translucent rule (Stage 5 stage 6): the order-free classification
     * ({@link #facet$batchOrderFree}) is widened from the particle family to the whole
     * twin population, with one population guard kept - a group from the UI bracket or a
     * font run is captured ordered unconditionally, because those populations observe
     * submission order even for a single opaque group (coplanar GUI quads at one depth
     * resolve by order under LESS_OR_EQUAL). A world group that is not order-free is
     * ordered; an order-free world group may fuse and move inside its segment. An ordered
     * world group additionally carries the stage-3 distance key
     * ({@link #facet$batchDistanceKey}), so the segment's world translucent draws rank
     * back-to-front; the UI-bracket and font populations carry none and keep capture order,
     * and the two populations never share a segment.
     * <p>
     * The bindless array form: a base-texture group whose texture the shared array holds is
     * captured against the prepared twin's array twin, its record carrying the array index,
     * flagged so the entry fuses across texture changes and binds no per-texture set. The
     * fallback identity is exact: with no binding (an unsupported device) the index lookup
     * answers -1 for every texture,
     * so every group takes the per-texture form below, byte for byte as before the array
     * form was wired.
     *
     * @return whether the group was captured; a group that is not captured is drawn by the caller
     *         through the direct twin fallback
     */
    // The capture half of the bindless slot dump instrument (see BindlessTextureBinding):
    // while -Dfacet.debug.bindlessSlotDump is set, the first captures of every group and
    // every capture of the dirt texture (gl 46, the video-settings background) are printed
    // with the texture name, the form taken and the array index the record was written
    // with, so a leg can compare what capture resolved against what the slot census found
    // in the array. Bounded and off the production path when the property is absent.
    static final boolean CAPTURE_DUMP_ENABLED =
            System.getProperty("facet.debug.bindlessSlotDump") != null;

    static int captureDumpBudget = 400;


boolean facet$tryCaptureBatchGroup(ImmediateGroup group, VulkanDynamicMesh mesh, PreparedImmediate prepared, java.nio.ByteBuffer push) {
        return this.batchEmitter.facet$tryCaptureBatchGroup(group, mesh, prepared, push);
    }


    /** {@return whether two groups carry the same command-state tuple a batch state key names}. */


    /** What a direct twin draw binds: the twin's handles, its records set index, its push size and its counter family. */


    /** The baked front face of a record-reading twin (the P21 issuer's base for a batch binding). */


    /** Binds a direct twin draw's pipeline, sets and push, in the order the records layout declares. */


    /** Counts one direct twin draw in its family's counters. */


    /**
     * Draws one non-quad group by re-expanding its vertices through the non-quad emitter
     * (Stage 5 stage 6): the group's raw vertices are staged into the frame ring in their
     * offered order and drawn once, with the expansion {@link TopologyIndexEmitter} defines
     * for the group's one draw mode - the same expansion the accept path applied per batch
     * when it built the mesh, re-derived here from the group's vertices because the mesh's
     * own stream concatenates the per-batch expansions and cannot be re-issued as one mode's
     * draw. The group's drawMode stamp (one group, one mode) is what makes the re-expansion
     * well-defined. The record and the binds are the direct fallback's
     * ({@link #facet$drawGroupDirect}); only the geometry source differs.
     * <p>
     * When the ring cannot stage the group - or no batch ring exists - the group falls back
     * to the direct draw: the mesh's own expanded stream is still the correct picture, only
     * issued through the mesh's buffers instead of the ring. The open batch segment has
     * already been flushed by the caller, so the staged bytes are read by this draw alone.
     *
     * @return true only when a draw was issued - by the emitter itself or by the direct-draw
     *         delegation; false when the group was dropped (and counted). See
     *         {@link #facet$drawParticleGroupFallback} for why the drop no longer reports
     *         success (drawpath audit DP-12)
     */
boolean facet$emitNonQuadGroup(ImmediateGroup group, VulkanDynamicMesh mesh, PreparedImmediate prepared, java.nio.ByteBuffer push) {
        return this.batchEmitter.facet$emitNonQuadGroup(group, mesh, prepared, push);
    }


    /**
     * Issues this group's polygon-offset depth bias: the drain loop's own block, factored so the batch
     * segment's re-issue path runs the identical decision (the counters included - a group re-issued after
     * a segment flush is issued twice, and the counters say so).
     */
    /**
     * Whether the current window draws into the borrowed present image (the P21 flip
     * predicate): the window's target is the main target and the frame target holds a live
     * borrow. Offscreen pair windows answer false - their images are owned and stay in GL
     * order, so their draws keep the positive viewport and the baked front face.
     */
    boolean facet$currentTargetFlipped() {
        long identity = this.activeImmediateTarget;
        if (identity != 0L && identity != this.targetRegistry.mainIdentity()) {
            return false;
        }
        GllessFrameTarget target = offTargetTarget();
        return target != null && target.hasLivePresentBorrow();
    }


    /**
     * Issues the dynamic front face for the pipeline a bind seat just bound (P21): the
     * pipeline's baked base, inverted while the window target is the borrowed present image
     * (whose negative-height viewport mirrors the winding). The pipelines declare the state
     * dynamic, so a draw whose command buffer never saw the call would read whatever the last
     * draw left - every bind seat issues it, and {@link #passFrontFace} dedups the repeats,
     * the same discipline as the depth bias below.
     */
    void facet$issueFrontFace(int baseFrontFace) {
        int effective = PresentFlip.frontFace(baseFrontFace, facet$currentTargetFlipped());
        if (effective != this.passFrontFace) {
            org.lwjgl.vulkan.VK13.vkCmdSetFrontFace(this.frame.commandBuffer, effective);
            this.passFrontFace = effective;
        }
    }


    void facet$issueGroupDepthBias(ImmediateGroup group) {
        boolean offsetEnabled = group.polygonOffsetEnabled;
        float constantFactor = offsetEnabled ? group.polygonOffsetUnits : 0.0F;
        float slopeFactor = offsetEnabled ? group.polygonOffsetFactor : 0.0F;
        // Issued for every group, not only when the game has called glPolygonOffset: the pipelines declare
        // depthBiasEnable statically, so a draw whose command buffer never saw vkCmdSetDepthBias is a
        // validation error (VUID-07834, measured) - and under GL-less an unwritten dynamic state is also
        // whatever the last draw left. Zeros are the state GL has when the offset is off.
        if (constantFactor != this.passBiasC || slopeFactor != this.passBiasS) {
            org.lwjgl.vulkan.VK10.vkCmdSetDepthBias(this.frame.commandBuffer, constantFactor, 0.0F, slopeFactor);
            this.passBiasC = constantFactor;
            this.passBiasS = slopeFactor;
        } else {
            // The common case - the game leaves the offset off - re-emits (0,0) for every group. The
            // skip is still VUID-07834-clean: the first group of the buffer always emits because the
            // tracker starts at NaN, and a later group's same-valued bias changes nothing the draw reads.
            this.immediateStatistics.noteStateSkipsDepthBias();
        }
        if (offsetEnabled) {
            this.immediateStatistics.noteImmediateDepthBiasedGroups();
        }
    }


    /**
     * Issues this group's line width, when the group draws through the line pipeline (R-155): the
     * line variant declares the width dynamic, so the draw reads the last value set in this command
     * buffer, and the group's own captured width is the only truthful one - the accept-vs-flush rule
     * the depth bias above follows (the game brackets its {@code glLineWidth} calls around the draws
     * that ask for them, so the live width at flush time is a later batch's). Issued for every line
     * group rather than deduped against a tracker: a bind of a pipeline that does not declare the
     * state can leave the value disturbed (the depth bias's VUID-07834 lesson), and line groups are
     * rare enough that the call is not a cost. A group of any other family or topology issues
     * nothing: no other pipeline declares the state, so nothing can read a stale width.
     */
    void facet$issueGroupLineWidth(ImmediateGroup group, PreparedImmediate prepared) {
        if (prepared != null
                && prepared.pipeline instanceof VulkanImmediateColourRecordsPipeline colour
                && colour.facet$lines()) {
            org.lwjgl.vulkan.VK10.vkCmdSetLineWidth(this.frame.commandBuffer, group.lineWidth);
        }
    }


void drawPendingImmediate(Long onlyTarget) {
        this.batchEmitter.drawPendingImmediate(onlyTarget);
    }


    /** Set when a group in the current flush asked for a sub-rectangle, so the pass viewport is restored once. */
    boolean groupViewportNarrowed;

    /**
     * OPT-10's record-side half: what the last dynamic-state commands in the current command buffer set. A group
     * whose rectangle or bias is what is already set does not re-emit the command - the values are ints or floats,
     * the comparison is exact, and the emitted state is identical either way. The -1/NaN sentinels are what makes
     * the first group in a buffer always emit: no real extent is negative and NaN never equals a real bias, which is
     * also what protects the pass paths that never run {@link #setViewportAndScissor} (the trackers then simply
     * never match and every group emits, exactly as before). Reset in {@link #beginCommands}, where the reset
     * command buffer's dynamic state is genuinely undefined.
     */
    int passVpX, passVpY, passVpW, passVpH;

    int passScX, passScY, passScW, passScH;

    float passBiasC = Float.NaN, passBiasS = Float.NaN;

    /**
     * The dynamic front face this command buffer was last issued (P21): the immediate pipelines
     * declare VK_DYNAMIC_STATE_FRONT_FACE, so the value is command state every bind seat issues
     * through {@link #facet$issueFrontFace} and this tracker dedups. -1 is the never-issued
     * sentinel (the real values are 0 and 1); reset in {@code FrameCoordinator.beginCommands}
     * with the other pass trackers, where the buffer's dynamic state is genuinely undefined.
     */
    int passFrontFace = -1;

    /**
     * OPT-12: {vertexBuffer, indexBuffer, vertexBindOffset, indexBindOffset, pipeline, descriptorSet} - what the
     * current command buffer actually has bound for the immediate-draw path. Consecutive groups in a flush repeat
     * pipeline, descriptor and arena buffers (~19 groups/frame); the dedup saves ~2-4 vkCmd calls per repeated
     * group. Refilled at the head of every {@link #drawPendingImmediate} - a -1 can never be a real handle, and any
     * other pass's binds between windows leave this stale, which is exactly what the fill discards.
     */
    final long[] immediateBindCache = new long[6];


    void facet$issueViewportScissor(int[] rect) {
        this.glStateForwarder.facet$issueViewportScissor(rect);
    }

    void facet$setGroupViewport(MemoryStack stack, ImmediateGroup group, int areaWidth, int areaHeight) {
        this.glStateForwarder.facet$setGroupViewport(stack, group, areaWidth, areaHeight);
    }

    /**
     * Applies one group's GL viewport as a Vulkan viewport and scissor.
     * <p>
     * <b>No y flip, and the earlier comment here said the opposite.</b> GL's viewport origin is the bottom-left and
     * Vulkan's is the top-left, so the conversion looks like a flip - but the shared image this renderer draws into is
     * itself in GL texture order, row 0 being the picture's bottom, because {@code VulkanSwapchain} presents it with
     * one read-back-to-front blit to leave the swapchain upright. With a positive viewport height, NDC -1 lands at
     * {@code viewport.y}, the region's first image row, which for a bottom-up image is the GL rectangle's own bottom
     * row. A GL rectangle (x, y_bottom, w, h) therefore maps to rows {@code y_bottom .. y_bottom+h} unchanged;
     * {@code targetHeight - (y_bottom + h)} is the conversion a top-down image would need.
     * <p>
     * Full-target rectangles are invariant under the flip, which is why this survived every full-frame leg and only
     * showed on sub-frame ones: the main menu's panorama renders its cube into {@code glViewport(0,0,256,256)}
     * ({@code GuiMainMenu.renderSkybox}), and the flip put it at the picture's top-left instead of its bottom-left -
     * measured as the sharp cube fragment in the top-left corner of an otherwise grey menu, with the copy path reading
     * the same wrong band back so the whole blur loop looked like it worked. The sibling scissor block below had
     * already been corrected to the unflipped form ("No y flip ... the flipped conversion clipped the wrong band"),
     * which left it intersecting an unflipped box with a flipped rectangle.
     * <p>
     * The rectangle a draw is issued under: the GL viewport clipped to the drawable, and that rectangle
     * intersected with the captured clip when one applies. Returned as
     * {@code {vpX, vpY, vpW, vpH, scX, scY, scW, scH}}; an empty intersection is a zero extent, which is
     * legal and rasterizes nothing.
     * <p>
     * Pure and static, so the arithmetic is asserted without a device: this is the one computation that
     * decides whether a correctly recorded draw lands on the image at all, and it is shared by the group
     * path ({@link #facet$setGroupViewport}) and the deferred model-run flush
     * ({@link #facet$flushPendingModelRun}), which must arrive at the same rectangle for the same inputs.
     * <p>
     * Clipped to the drawable: GL clips a viewport wider or taller than the drawable at rasterization, and the GUI
     * stage really does ask for 1281 columns on a 1280 target. The intersection is what Vulkan is given. The
     * drawable is the pass' render area, which for a routed terrain pass (item 332) is the pair's own extent - the
     * shadow pass' GL viewport is 2048 wide, and clipping it to the window would draw a quarter of the shadow map.
     * <p>
     * The clip is not y-flipped. The game measures the clip box from the bottom (GL's own convention, and
     * VintageDrawContext.enableScissor does the same), and the shared image the scissor applies to is in GL
     * texture order - row 0 is the picture's bottom (VulkanSwapchain blits it read back to front to leave the
     * swapchain upright). So the box's rows in that image are y..y+h unchanged. The flipped conversion
     * (targetHeight - (y+h)) clipped the wrong band: measured with blend-state's probe, a GL box (0,276,639,84)
     * was applied as 0,360 and the quad vanished, while its image rows are 276..359.
     */
    static int[] facet$viewportScissorRect(int[] viewport, int[] clip, boolean clipEnabled,
            int areaWidth, int areaHeight) {
        int x0 = Math.max(0, viewport[0]);
        int yBottom0 = Math.max(0, viewport[1]);
        int x1 = Math.min(areaWidth, viewport[0] + viewport[2]);
        int yBottom1 = Math.min(areaHeight, viewport[1] + viewport[3]);
        boolean empty = x1 <= x0 || yBottom1 <= yBottom0;
        int width = empty ? 0 : x1 - x0;
        int height = empty ? 0 : yBottom1 - yBottom0;
        int y = empty ? 0 : yBottom0;
        int scissorX = x0;
        int scissorY = y;
        int scissorWidth = width;
        int scissorHeight = height;
        if (clip != null && clipEnabled) {
            int clipX0 = clip[0];
            int clipY0 = clip[1];
            int clipX1 = clipX0 + clip[2];
            int clipY1 = clipY0 + clip[3];
            int intersectX0 = Math.max(scissorX, clipX0);
            int intersectY0 = Math.max(scissorY, clipY0);
            int intersectX1 = Math.min(scissorX + scissorWidth, clipX1);
            int intersectY1 = Math.min(scissorY + scissorHeight, clipY1);
            scissorX = intersectX0;
            scissorY = intersectY0;
            scissorWidth = Math.max(0, intersectX1 - intersectX0);
            scissorHeight = Math.max(0, intersectY1 - intersectY0);
        }
        return new int[] {x0, y, width, height, scissorX, scissorY, scissorWidth, scissorHeight};
    }


    /**
     * Prints the command state a colour group is drawn with, for the two populations that differ in the creative
     * inventory: the RGB-only write mask (the hovered-slot highlight, which leaves no pixels) and the full mask (the
     * groups around it, which are visible).
     * <p>
     * Everything printed here is the value that reached {@code vkCmdSetViewport} / {@code vkCmdSetScissor} - the
     * post-intersection, post-clip box - beside the box that was captured and the image the pass attached. A captured
     * box that is right and an applied box that is empty is the one shape that draws a correct quad and keeps it off
     * the image, and it was invisible in every existing line.
     */
    void facet$reportDrawnCommandState(ImmediateGroup group, int[] viewport,
                                                 int scissorX, int scissorY, int scissorWidth, int scissorHeight,
                                                 int[] clip, boolean clipEnabled, boolean emptyViewport) {
        if (!DRAW_STATE_CENSUS || group.formatId != VulkanImmediateFormats.POSITION_COLOR
                || group.state == null || group.state.length < 12 || this.frame.frameId < DRAW_STATE_MIN_FRAME) {
            return;
        }
        int mask = group.state[11];
        boolean rgbOnly = mask == 0x7;
        int used = rgbOnly ? this.drawStateCensusRgbOnly : this.drawStateCensusFull;
        if (used >= 4) {
            return;
        }
        if (rgbOnly) {
            this.drawStateCensusRgbOnly++;
        } else {
            this.drawStateCensusFull++;
        }
        System.out.println("[Facet] FACET_DRAW_STATE frame=" + this.frame.frameId
                + " rgbOnly=" + rgbOnly + " mask=0x" + Integer.toHexString(mask)
                + " target=" + group.target
                + " onMain=" + (group.target == this.targetRegistry.mainIdentity())
                + " passImage=0x" + Long.toHexString(this.passAttachedColorImage)
                + " pipeline=0x" + (group.prepared == null || group.prepared.pipeline == null ? "0"
                        : Integer.toHexString(System.identityHashCode(group.prepared.pipeline)))
                + " vpCaptured=" + java.util.Arrays.toString(viewport)
                + " vpApplied=" + this.passVpX + "," + this.passVpY + " " + this.passVpW + "x" + this.passVpH
                + " scissorApplied=" + this.passScX + "," + this.passScY + " " + this.passScW + "x" + this.passScH
                + " clip=" + java.util.Arrays.toString(clip) + " clipOn=" + clipEnabled
                + " emptyViewport=" + emptyViewport
                + " blend=" + (group.prepared == null || group.prepared.pipeline == null ? "none"
                        : group.prepared.pipeline instanceof VulkanImmediateColourRecordsPipeline colour
                                ? colour.facet$colorBlend().describe() : "other"));
    }


    /** Split out of this class (2026-11-06); see HighlightProbe. */
    final HighlightProbe highlightProbe = new HighlightProbe(this);


    /** Bounded lines of the narrow-to-full viewport transitions (see FACET_GROUP_VIEWPORT). */
    int immediateNarrowViewportLogs;


    /** Groups drawn with a viewport narrower than the target: the counter that says the sub-rect path is live. */
    long immediateNarrowViewports;

    /** Groups whose Vulkan scissor was the intersection of the target with the game's own glScissor box (BH-09). */
    long immediateScissoredGroups;

    /** Groups whose clipped viewport is empty: an off-drawable rectangle, which GL would also draw nothing for. */
    long immediateOffTargetViewports;


    /**
     * Writes {@code result = clipDepthRemap * projection}, the same z remap the terrain projection goes through, so a
     * matrix mirrored from OpenGL can be used unchanged for depth in Vulkan.
     */
    static void remapClipDepth(float[] projection, float[] result) {
        if (projection != result) {
            System.arraycopy(projection, 0, result, 0, 16);
        }
        result[2] = 0.5f * (projection[2] + projection[3]);
        result[6] = 0.5f * (projection[6] + projection[7]);
        result[10] = 0.5f * (projection[10] + projection[11]);
        result[14] = 0.5f * (projection[14] + projection[15]);
    }


    void captureGlMatrices() {
        this.packCaptureBridge.captureGlMatrices();
    }


    /**
     * Writes {@code projection * modelView} into the push constants.
     * <p>
     * Both are column-major 4x4 arrays in OpenGL's order, so this is the ordinary column-major multiply. The shader needs one
     * multiply afterwards, and the model view's translation - which the three-column form dropped - is carried by the product.
     */
    static void pushCombinedMatrixInto(float[] projection, float[] modelView, ByteBuffer push, int base) {
        if (modelView[0] == 1.0f && modelView[5] == 1.0f && modelView[10] == 1.0f && modelView[15] == 1.0f
                && modelView[1] == 0.0f && modelView[2] == 0.0f && modelView[3] == 0.0f
                && modelView[4] == 0.0f && modelView[6] == 0.0f && modelView[7] == 0.0f
                && modelView[8] == 0.0f && modelView[9] == 0.0f && modelView[11] == 0.0f
                && modelView[12] == 0.0f && modelView[13] == 0.0f && modelView[14] == 0.0f) {
            for (int i = 0; i < 16; i++) {
                push.putFloat(base + (i << 2), projection[i]);
            }
            return;
        }
        float p0 = projection[0], p1 = projection[1], p2 = projection[2], p3 = projection[3];
        float p4 = projection[4], p5 = projection[5], p6 = projection[6], p7 = projection[7];
        float p8 = projection[8], p9 = projection[9], p10 = projection[10], p11 = projection[11];
        float p12 = projection[12], p13 = projection[13], p14 = projection[14], p15 = projection[15];
        for (int col = 0; col < 16; col += 4) {
            float m0 = modelView[col];
            float m1 = modelView[col + 1];
            float m2 = modelView[col + 2];
            float m3 = modelView[col + 3];
            int dst = base + (col << 2);
            push.putFloat(dst, p0 * m0 + p4 * m1 + p8 * m2 + p12 * m3);
            push.putFloat(dst + 4, p1 * m0 + p5 * m1 + p9 * m2 + p13 * m3);
            push.putFloat(dst + 8, p2 * m0 + p6 * m1 + p10 * m2 + p14 * m3);
            push.putFloat(dst + 12, p3 * m0 + p7 * m1 + p11 * m2 + p15 * m3);
        }
    }


    /** The read side's door to {@link #settleGpu}: the settle itself stays private, under the declaration
     *  the device-lost contract pins, so {@code CopyReadSide} comes through here. */
    boolean facet$settleGpuForReadSide(String reason) {
        return this.frame.settleGpu(reason);
    }


    /** Slots confirmed by the bounded wait on the reuse path, counted separately from the polls. */

    boolean waitForIdle() {
        // A documented injection for the timeout path, which no ordinary run reaches: the audit asks for a safe fake
        // result here and a real latency test to be kept apart. It fires after a configured number of waits, not on the
        // first: failing the first wait stalls before the renderer exists, which is a start-up question rather than the
        // steady-state one this audit item describes, and the earlier run showed exactly that as a start-up abort.
        this.frame.submissionStatistics.noteIdleWait();
        if (FAIL_IDLE_AFTER > 0 && this.frame.submissionStatistics.idleWaits() >= FAIL_IDLE_AFTER) {
// An abandoned frame is not "the frame is still recording": the flag must not route the
// next beginCommands into the buffer whose recording the abandon just discards.
this.frame.frameBufferOpen = false;
            this.frame.submissionStatistics.noteInjectedIdleFailures();
            this.frame.noteStalled();
            // Nothing was submitted, so the frame's semaphores are never consumed. Leaving the frame open made the
            // caller's endFrame() wait in the GL write-back for a Vulkan signal that cannot come: the injected idle
            // failure then hung the client (exit 124, report missing) instead of ending the run with a message.
            this.frameTarget.abandonFrame("injected idle failure");
            return false;
        }
        // The frame's recorded draws sit in the open unified buffer, visible to no fence:
        // a wait that skipped them would answer "idle" while the draws the caller is about to read (the texture
        // copy's framebuffer readback is the measured case: its waitForIdle returned instantly and the PNG held
        // the pair's untouched clear) are still just commands. Submitting them first is what the wait means, and
        // `withFrameSemaphores=false` leaves the frame's acquire/done pair for the boundary to consume exactly
        // once - on this single queue, submission order already provides the ordering the pair encoded.
        submitOpenFrameBuffer();
        // Every pending slot, not only the current one: the callers of this method (the present, endFrame, teardown,
        // the recovery paths) need "the GPU has finished everything submitted". Each slot's own fence carries the
        // bounded wait; the single-fence tail the old shape kept here was the same wait the slot loop already does.
        for (int slot = 0; slot < FrameCoordinator.FRAME_SLOTS; slot++) {
            if (this.frame.scheduler.isPending(slot) && !this.frame.waitForSlot(slot)) {
                return false;
            }
        }
        if (this.frame.scheduler.completedSubmitSequence() >= this.frame.scheduler.submitSequence()) {
            this.frame.submissionPending = false;
        }
        // Deferred buffer retirement (OPT-07): the queue is idle and, when no recording is open, nothing can still
        // name these buffers - so this is the point that may free them. Freeing them while a recording exists is
        // exactly the invalidation the list was added to avoid, hence the explicit emptiness check rather than an
        // unconditional drain.
        if (!this.frame.frameBufferOpen && !this.immediateWindowBusy && !this.frame.commandState.recording()) {
            this.context.facet$destroyRetiredBuffers();
        }
        return true;
    }


    /**
     * Submits the recordings this frame has made so far, without consuming the frame's semaphores.
     * <p>
     * The frame's work sits in the open unified buffer until the boundary: a
     * mid-frame ordering point (the copy readback's {@link #waitForIdle} call, which a framebuffer-pixel read
     * must not race) would otherwise wait on fences that carry none of the recorded draws and read the image
     * before its content exists. Ending the buffer here and queueing its submission keeps the single-queue
     * order, and {@code withFrameSemaphores=false} leaves the frame's acquire signal for the boundary's own
     * submission to consume - the semaphore pair is signalled and waited exactly once, as it always was.
     * <p>
     * Ending the buffer here is a frame exit path for the pack seat opened on it, so the seat closes with
     * the buffer, in a finally, under the same BOUNDARY disposition the owner's frame end uses (D7 seat
     * ruling: endNativeFrame on every exit path). Without the close, the readback serve that drives this
     * call (the world capture's getTexImage / readPixels) left a seat holding an already-submitted buffer
     * behind it, and that seat's consumption then met {@code beginPackRecording} with the frame buffer no
     * longer open - the seated frame failed into backoff at the screenshot moment (diagnosis seat C). An
     * attempt the early close leaves unconsumed settles as abandoned, never as a frame failure.
     */
    void submitOpenFrameBuffer() {
        if (!this.frame.frameBufferOpen || this.immediateWindowBusy) {
            return;
        }
        if (this.frame.commandState.inRenderPass()) {
            vkCmdEndRenderPass(this.frame.commandBuffer);
            this.frame.commandState.endPass();
            this.openPassRenderPass = 0L;
        }
        try {
            this.frame.facet$finishFrameBuffer();
        } finally {
            org.soutalab.facet.vulkan.pack.ShaderPackRuntime.endNativeFrame(
                    org.soutalab.facet.vulkan.pack.ShaderPackRuntime.SeatCloseReason.BOUNDARY);
        }
        this.context.facet$flushBatchedSubmits();
    }

    /** The game's main framebuffer's own size, reported on its bind; 0 until it has been reported. */
    int mainFramebufferWidth;

    int mainFramebufferHeight;


    // ------------------------------------------------------------------ shared resources

    /** How many times the shared index buffer was regenerated; printed on the stats line. */
    long sharedIndexRegenerations;

    int alignmentFromDevice() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkPhysicalDeviceProperties properties = org.lwjgl.vulkan.VkPhysicalDeviceProperties.calloc(stack);
            vkGetPhysicalDeviceProperties(this.context.physicalDevice(), properties);
            long alignment = properties.limits().minUniformBufferOffsetAlignment();
            return (int) Math.min(Integer.MAX_VALUE, Math.max(1L, alignment));
        }
    }

    static long align(long value, int alignment) {
        long mask = alignment - 1;
        return (value + mask) & ~mask;
    }


    /** Short float formatting for the readback line. */
    static String fmt(float value) {
        return String.format(java.util.Locale.ROOT, "%.1f", Float.valueOf(value));
    }

    static String describe(Throwable error) {
        return error.getClass().getSimpleName() + ": " + String.valueOf(error.getMessage());
    }


    /**
     * {@link #describe} plus where it was thrown, for the one failure path whose cause is invisible without it.
     * <p>
     * The immediate window's flush catches this: measured on the entity leg, {@code windowFlushFailures=1} at frame 69
     * with 15,113 batches dropped - every format 4 and 9 group of the window, which is the entity and held-item path -
     * and {@code lastWindowFlushFailure} read only {@code IndexOutOfBoundsException: null}, because a message-less
     * exception prints as "null". The class alone cannot name the array, so the first frames of the stack travel with
     * it. Bounded to five frames: this runs once per failure.
     */
    static String describeWithOrigin(Throwable error) {
        StringBuilder line = new StringBuilder(describe(error));
        StackTraceElement[] frames = error.getStackTrace();
        for (int i = 0; i < frames.length && i < 5; i++) {
            line.append(i == 0 ? " at " : " <- ").append(frames[i].getClassName()).append('.')
                    .append(frames[i].getMethodName()).append(':').append(frames[i].getLineNumber());
        }
        return line.toString();
    }


    /** Per-region device memory. */


    static int facet$leadingColorAttachmentCount(int[] attachments) {
        return Lane2OffscreenFboRouter.facet$leadingColorAttachmentCount(attachments);
    }

    static boolean facet$allowPreTransform(boolean hasRetained, boolean hasModProgram, boolean preTransformable) {
        return !hasRetained && !hasModProgram && preTransformable;
    }


    /**
     * {@return the chain-pair identity whose colour contents should be handed off (copied) into {@code drawIdentity}}
     * before drawing, or {@code 0L} when no handoff applies.
     * <p>
     * Applies when {@code drawIdentity} could not directly reuse {@code existingPublishedOwner} solely because their
     * depth attachments differ (e.g. depth-free {@code deferred1} wrote {@code colortex0} ALT, and depth-attached
     * {@code gbuffers_water} / {@code gbuffers_hand} now draws onto the same {@code colortex0} ALT with
     * {@code depthtex0}). Without handing off colour, {@code drawIdentity}'s per-frame clear erases {@code deferred1}.
     */
    static long facet$resolvePackTerrainColorHandoffSource(long boundIdentity,
                                                             long drawIdentity,
                                                             long existingPublishedOwner,
                                                             long mainIdentity,
                                                             long gameFramebufferIdentity,
                                                             boolean ownerPairExists,
                                                             boolean ownerSizeMatches,
                                                             boolean ownerDepthMatches,
                                                             boolean ownerAcquired,
                                                             boolean ownerWrittenThisFrame) {
        if (drawIdentity == boundIdentity
                && existingPublishedOwner != Long.MIN_VALUE && existingPublishedOwner != 0L
                && existingPublishedOwner != drawIdentity
                && existingPublishedOwner != mainIdentity
                && existingPublishedOwner != gameFramebufferIdentity
                && ownerPairExists && ownerSizeMatches && !ownerDepthMatches && ownerAcquired
                && ownerWrittenThisFrame) {
            return existingPublishedOwner;
        }
        return 0L;
    }


    /** {@return whether an off-target immediate window must use the load/store depth render pass}. */
    static boolean facet$preserveWindowDepth(boolean terrainToDepthTarget, boolean hasDepthRecord) {
        return terrainToDepthTarget && hasDepthRecord;
    }


    /**
     * Copies slot 0 from {@code handoffSource} and any matching extra MRT slots from their current published
     * chain-pair owners into {@code drawIdentity}, returning the number of slots copied.
     */
    int facet$copyChainPairHandoffColors(GllessFrameTarget pairOwner,
                                                   long boundIdentity,
                                                   long drawIdentity,
                                                   long handoffSource,
                                                   int targetColors) {
        int copied = 0;
        if (pairOwner.copyChainPairColorSlot(handoffSource, 0, drawIdentity, 0, this.frame.commandBuffer)) {
            copied++;
        }
        for (int s = 1; s < targetColors; s++) {
            int slotName = this.publishedTextures.colorTextureAt(boundIdentity, s);
            if (slotName == 0) {
                continue;
            }
            long srcOwner = this.presentSwapchain.publishedFrameImageIdentities.get(slotName);
            int srcSlot = this.presentSwapchain.publishedFrameImageSlots.get(slotName);
            if (srcOwner != Long.MIN_VALUE && srcOwner != 0L && srcOwner != drawIdentity
                    && pairOwner.chainPairExists(srcOwner) && pairOwner.chainPairAcquired(srcOwner)) {
                if (pairOwner.copyChainPairColorSlot(srcOwner, srcSlot, drawIdentity, s, this.frame.commandBuffer)) {
                    copied++;
                }
            }
        }
        return copied;
    }
}
