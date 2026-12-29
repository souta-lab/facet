/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackMatrixMath;
import org.soutalab.facet.core.shader.PackDrawData;
import org.soutalab.facet.core.shader.PackSkyWeatherDirectives;
import org.soutalab.facet.core.shader.PackStageSlice;
import org.soutalab.facet.core.shader.PackVertexRepack;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;

import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The Lane 2 windows of the built-in pack engine, wired to one frame's capture
 * (Sol ruling, SOL-LANE2WINDOWS-RULING-2026-11-29, candidate A variant). The world
 * pass ran once in the game's own order; its main-target draw inputs were captured
 * at their submit seats into a {@link Lane2CaptureSession} instead of drawn. The
 * pack frame's windows - shadow, sky, entities, the translucent tail, the hand -
 * consume the capture here, each input exactly once, each outcome recorded against
 * its input id in the session's ledger, so capture and drawing are counted as
 * separate units and an input that reaches no window stays visible as unconsumed
 * instead of vanishing. The hand is its own window, seated after the
 * {@code depthtex2} snapshot - and so is the rest of the tail: the snapshot
 * is taken at the opaque boundary, so neither the tail nor the hand is part
 * of the snapshotted scene (EXE-04).
 *
 * <p>Every window draw is per draw end to end (the ruling's prerequisite), in
 * the native form of pack conversion audit P0-4: the captured vertices are
 * repacked against the program's reflected vertex ABI straight into the
 * executor's per-slot staging chain; the draw's own values (its model view -
 * in the shadow window, recomposed into the shadow viewpoint - its
 * projection, its colour) are patched into its own record of the draw SSBO,
 * which the program reads at the pushed draw index; its diffuse binding is
 * the draw's captured texture, bound through the program's material set;
 * and the frame's values ride the program's frame set, shared with the
 * passes. A draw the staging cannot hold is consumed as a counted skip,
 * never drawn with another draw's values.
 */
public final class PackLane2Windows implements PackFrameEnvironment.Lane2Windows {

    // Pre-resolved PackDrawData std430 field offsets (eliminates per-draw String lookups).
    private static final int OFF_MODEL_VIEW = PackDrawData.offsetOf("iris_ModelViewMatrix");
    private static final int OFF_MODEL_VIEW_INVERSE =
            PackDrawData.offsetOf("iris_ModelViewMatrixInverse");
    private static final int OFF_NORMAL_MATRIX = PackDrawData.offsetOf("iris_NormalMatrix");
    private static final int OFF_PROJECTION = PackDrawData.offsetOf("iris_ProjectionMatrix");
    private static final int OFF_PROJECTION_INVERSE =
            PackDrawData.offsetOf("iris_ProjectionMatrixInverse");
    private static final int OFF_COLOR_MODULATOR = PackDrawData.offsetOf("iris_ColorModulator");
    private static final int OFF_RENDER_STAGE = PackDrawData.offsetOf("renderStage");
    private static final int OFF_CURRENT_RENDERED_ITEM_ID =
            PackDrawData.offsetOf("currentRenderedItemId");
    private static final int OFF_ENTITY_COLOR = PackDrawData.offsetOf("entityColor");

    private final Lane2CaptureSession session;
    private PackFrameExecutor executor;
    private int slot;
    private PackFrameEnvironment env;
    /** The bound frame's shadow content policy (the pack's own directives). */
    private boolean shadowRenderEntities = true;
    private boolean shadowRenderBlockEntities = true;
    /**
     * The bound frame's entity shadow cull distance (the pack's
     * {@code entityShadowDistanceMul} scaled base distance, resolved by the
     * executor); negative when the multiplier is neutral, in which case no
     * caster is distance-gated (the pre-#442 behavior).
     */
    private float shadowEntityCullDistance = -1.0f;

    /** The bound frame's shadowPlayer policy: the grammar's default is off. */
    private boolean shadowRenderPlayer;
    /** The bound frame's clouds policy: true when the pack declared clouds=off. */
    private boolean cloudsOff;
    /** The bound frame's particle ordering (the pack's particles.ordering). */
    private org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings particleOrdering =
            org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings.MIXED;
    /** The bound frame's sky and weather display policy (the pack's own directives). */
    private PackSkyWeatherDirectives skyWeatherDirectives = PackSkyWeatherDirectives.DEFAULTS;


    // The uniform patch's matrix workspaces (#445): one set per window
    // instance, reused by every draw of every frame this instance serves, so
    // the per-draw patch allocates nothing. The patch runs inside the
    // bind/unbind bracket on the frame's recording thread, and no workspace
    // is retained past the patch that filled it - writeMatrix copies the
    // values into the draw's own record before the next draw runs - so the
    // reuse cannot leak one draw's values into another's.
    private final float[] scratchModelView = new float[16];
    private final float[] scratchInverse = new float[16];
    private final float[] scratchProjection = new float[16];
    private final float[] scratchProjectionInverse = new float[16];
    private final float[] scratchNormal = new float[9];
    private final float[] scratchShadowView = new float[16];
    private final float[] scratchFrameView = new float[16];
    private final float[] scratchFrameInverse = new float[16];
    private final float[] scratchInvertWorkspace = new float[16];
    private final float[] scratchWorldMatrix = new float[16];
    private final float[] scratchInvViewMatrix = new float[16];
    // The celestial sunPathRotation tilt's workspaces (item 6-kei), under
    // the same fill-and-consume-inside-one-patch discipline as the scratches
    // above.
    private final float[] celestialScratchA = new float[16];
    private final float[] celestialScratchB = new float[16];
    // Zero-copy read view staging (audit Step 4 finding 4): a ring-backed
    // input's captured matrices are staged here through the session's view
    // (Lane2CaptureSession.inputModelViewInto) instead of materializing the
    // payload's float[16] copies. Same reuse discipline as the patch
    // scratches above - filled and consumed inside one seat, never retained.
    private final float[] viewModelView = new float[16];
    private final float[] viewProjection = new float[16];
    private int lastActiveShadowCasterCount;
    // prodwave18b (PRODWAVE17 C2): one-entry memo for executor.windowAttributes - the
    // attribute list is a pure function of programName (cached permanently by the
    // executor after compile), and the same program usually repeats across consecutive
    // window draws, so the HashMap lookup is skipped on an identity hit.
    private String lastAttrProgram;
    private List<PackVertexRepack.Attribute> lastAttrList;
    // e266b: one-entry memo for target.pipelineHandle(programName), the
    // per-draw HashMap probe beside the attribute memo above. Keyed by
    // (target identity, program identity) and cleared in resetBindDiff()
    // at every window entry, because a reused stage target's handle map
    // is swapped between windows (shadow vs gbuffer sets are disjoint).
    // The validity flag is separate from the value so NO_PIPELINE (0L)
    // misses memoize too.
    private org.soutalab.facet.core.shader.NonTerrainPackTarget lastPipelineTarget;
    private String lastPipelineProgram;
    private int lastPipelineBlend;
    private long lastPipelineHandle;
    private boolean lastPipelineValid;
    // e266b: reusable per-draw facts snapshot, refilled once per tryDraw
    // (see Lane2CaptureSession.resolveInputFacts); never retained past
    // the draw it was filled for.
    private final Lane2CaptureSession.InputFacts drawFacts =
            new Lane2CaptureSession.InputFacts();
    /** The bound frame's composed shadow rebase (see {@link #shadowRebase}). */
    private final float[] shadowRebaseMatrix = new float[16];
    private int shadowRebaseState = SHADOW_REBASE_PENDING;
    private int shadowRebaseComputations;
    /** The bound frame's cached shadow projection & inverse (frame-invariant across all shadow draws). */
    private final float[] shadowProjectionMatrix = new float[16];
    private final float[] shadowProjectionInverseMatrix = new float[16];
    private int shadowProjectionState = SHADOW_REBASE_PENDING;
    private boolean shadowProjectionHasInverse;
    private int shadowProjectionComputations;
    /** The bound frame's composed celestial tilt rebase (see {@link #celestialRebase}). */
    private final float[] celestialRebaseMatrix = new float[16];
    private int celestialRebaseState = SHADOW_REBASE_PENDING;
    private int celestialRebaseComputations;

    private static final int SHADOW_REBASE_PENDING = 0;
    private static final int SHADOW_REBASE_AVAILABLE = 1;
    private static final int SHADOW_REBASE_UNAVAILABLE = 2;

    /**
     * Per-frame caches avoiding redundant 4x4 matrix inversions on repeated
     * draws. The original form kept only the most recent matrix, so a draw
     * sequence alternating between two transforms (A B A B - interleaved
     * passes over the same objects) re-inverted on every draw. Four exact-match
     * entries per matrix kind keep the alternating cases resident; a hit is
     * bit-exact (mat4Equals), the inversion itself is deterministic, and the
     * caches reset at bind like the single-entry form did, so a cached result
     * is always the value the single-entry form would have computed for the
     * same matrix in the same frame.
     */
    private static final int INVERSE_CACHE_ENTRIES = 4;
    private final float[] lastMainProjection = new float[16];
    private final float[] lastMainProjectionInverse = new float[16];
    private boolean lastMainProjectionValid;
    private boolean lastMainProjectionHasInverse;
    private int mainProjectionInversions;
    private final float[][] mainProjectionKeys = new float[INVERSE_CACHE_ENTRIES][16];
    private final float[][] mainProjectionInverses = new float[INVERSE_CACHE_ENTRIES][16];
    private final boolean[] mainProjectionValid = new boolean[INVERSE_CACHE_ENTRIES];
    private final boolean[] mainProjectionHasInverse = new boolean[INVERSE_CACHE_ENTRIES];
    private int mainProjectionNextSlot;

    private final float[] lastModelView = new float[16];
    private final float[] lastModelViewInverse = new float[16];
    private final float[] lastNormalMatrix = new float[9];
    private boolean lastModelViewValid;
    private boolean lastModelViewHasInverse;
    private int modelViewInversions;
    private final float[][] modelViewKeys = new float[INVERSE_CACHE_ENTRIES][16];
    private final float[][] modelViewInverses = new float[INVERSE_CACHE_ENTRIES][16];
    private final float[][] modelViewNormals = new float[INVERSE_CACHE_ENTRIES][9];
    private final boolean[] modelViewValid = new boolean[INVERSE_CACHE_ENTRIES];
    private final boolean[] modelViewHasInverse = new boolean[INVERSE_CACHE_ENTRIES];
    private int modelViewNextSlot;

    private void invalidateInverseCaches() {
        this.lastMainProjectionValid = false;
        this.lastModelViewValid = false;
        java.util.Arrays.fill(mainProjectionValid, false);
        java.util.Arrays.fill(modelViewValid, false);
        this.mainProjectionNextSlot = 0;
        this.modelViewNextSlot = 0;
    }

    // Reusable per-frame window buckets populated lazily in a single pass over inputs().
    private static final byte SHADOW_STATUS_ACTIVE = 0;
    private static final byte SHADOW_STATUS_DISABLED = 1;
    private static final byte SHADOW_STATUS_DISTANCE_CULLED = 2;

    private final ArrayList<Lane2CaptureLedger.Input> shadowOpaqueBucket = new ArrayList<>();
    private final ArrayList<Lane2CaptureLedger.Input> shadowTranslucentBucket = new ArrayList<>();
    private byte[] shadowOpaqueStatus = new byte[0];
    private byte[] shadowTranslucentStatus = new byte[0];
    private boolean hasActiveTranslucentShadowDraws;
    private final ArrayList<Lane2CaptureLedger.Input> skyBucket = new ArrayList<>();
    private final ArrayList<Lane2CaptureLedger.Input> entitiesBucket = new ArrayList<>();
    private final ArrayList<Lane2CaptureLedger.Input> tailBucket = new ArrayList<>();
    private final ArrayList<Lane2CaptureLedger.Input> handBucket = new ArrayList<>();
    private boolean bucketsBuilt;

    // Frame-scoped cross-pass (Shadow -> Main) staged vertex cache keyed by (input.id() - 1).
    // Allocated lazily on first write so frames without cross-pass caching pay zero array allocation.
    private static final int INITIAL_STAGED_CACHE_CAPACITY = 128;
    private int[] stagedCacheGen;
    private List<PackVertexRepack.Attribute>[] stagedCacheAttributes;
    private long[] stagedCacheBuffer;
    private long[] stagedCacheOffset;
    private int[] stagedCacheVertexCount;
    private int stagedCacheGeneration = 1;
    private int stagedCacheHighWater;

    // Reusable 1-element direct buffers + raw native addresses for nvkCmdBindVertexBuffers
    // to avoid per-draw MemoryStack.longs() / LongBuffer wrapper overhead (C-12).
    private final java.nio.LongBuffer vboRefBuf = org.lwjgl.BufferUtils.createLongBuffer(1);
    private final java.nio.LongBuffer vboOffsetBuf = org.lwjgl.BufferUtils.createLongBuffer(1);
    private final long vboRefAddr = org.lwjgl.system.MemoryUtil.memAddress(vboRefBuf);
    private final long vboOffsetAddr = org.lwjgl.system.MemoryUtil.memAddress(vboOffsetBuf);

    // Reusable L1-cached CPU staging for the 352-byte PackDrawData record (C-12):
    // avoids double-writing mapped HOST_VISIBLE GPU memory and eliminates per-draw
    // WindowDraw / MemorySegment.asSlice allocations. The backing store is an
    // int[] so the heap segment carries 4-byte alignment: patchUniforms patches
    // the record through aligned JAVA_INT / JAVA_FLOAT accesses, which the FFM
    // rejects on a byte[] segment (alignment 1) whatever the offset. The template
    // copy in and the commit copy out are byte-wise, so the staged bytes are
    // identical either way.
    private final MemorySegment drawRecordScratch = newDrawRecordScratch();

    /**
     * The draw-record scratch segment, backed by an {@code int[]} so the heap
     * segment carries 4-byte alignment. {@code patchUniforms} patches the
     * record through aligned {@code JAVA_INT} / {@code JAVA_FLOAT} accesses,
     * which the FFM rejects on an alignment-1 ({@code byte[]}) segment
     * whatever the offset - the frame-1 pack failure of 2026-12-10
     * (writeInt at renderStage offset 320, segment byteSize 352) was exactly
     * that rejection, and the {@code int[]} backing of 2efbe0396 is the fix.
     * The segment retains its backing array, and the template copy in / the
     * commit copy out are byte-wise, so the staged bytes are identical
     * either way. Pinned behaviourally by
     * {@code PackDrawRecordScratchAlignmentTest}.
     */
    static MemorySegment newDrawRecordScratch() {
        return MemorySegment.ofArray(
                new int[PackDrawData.STRIDE_BYTES / Integer.BYTES]);
    }

    // Reusable L1-cached CPU staging for CPU vertex repack (C-12): PackVertexRepack writes
    // attribute-by-attribute with strided offsets, which causes write-combining churn when
    // targeting mapped HOST_VISIBLE GPU memory directly, and PackRepackCache promotion
    // would otherwise read back from WC memory.
    private byte[] repackScratchBytes = new byte[8192];
    private MemorySegment repackScratchSegment = MemorySegment.ofArray(repackScratchBytes);
    private final long[] stagedBufferOffsetOut = new long[2];

    private byte[] ensureRepackScratch(int requiredBytes) {
        if (repackScratchBytes.length < requiredBytes) {
            int next = repackScratchBytes.length;
            while (next < requiredBytes && next > 0) {
                next <<= 1;
            }
            if (next < requiredBytes) {
                next = requiredBytes;
            }
            repackScratchBytes = new byte[next];
            repackScratchSegment = MemorySegment.ofArray(repackScratchBytes);
        }
        return repackScratchBytes;
    }

    private static boolean mat4Equals(float[] a, float[] b) {
        for (int i = 0; i < 16; i++) {
            if (Float.floatToRawIntBits(a[i]) != Float.floatToRawIntBits(b[i])) {
                return false;
            }
        }
        return true;
    }

    public PackLane2Windows(Lane2CaptureSession session) {
        this.session = session;
    }

    /** The capture this provider draws from (the runtime's seat read). */
    public Lane2CaptureSession session() {
        return session;
    }

    /** Binds the executor recording this frame (called by the executor itself). */
    void bind(PackFrameExecutor executor, int slot, PackFrameEnvironment env,
              boolean shadowRenderEntities, boolean shadowRenderBlockEntities,
              float shadowEntityCullDistance) {
        this.executor = executor;
        this.slot = slot;
        this.env = env;
        this.shadowRenderEntities = shadowRenderEntities;
        this.shadowRenderBlockEntities = shadowRenderBlockEntities;
        this.shadowEntityCullDistance = shadowEntityCullDistance;
        // One binding is one frame: the shadow rebase and shadow projection are
        // resolved once from the new frame's views on its first shadow draw.
        this.celestialRebaseState = SHADOW_REBASE_PENDING;
        this.shadowRebaseState = SHADOW_REBASE_PENDING;
        this.shadowProjectionState = SHADOW_REBASE_PENDING;
        this.shadowProjectionHasInverse = false;
        invalidateInverseCaches();
        clearBuckets();
        clearStagedVertexCache();
    }

    /**
     * Binds the frame's complete window policy in one call (called by the
     * executor itself): shadow caster toggles, shadow player gate, resolved
     * entity shadow cull distance, clouds-off tail skip, particle ordering and
     * sky/weather directives.
     */
    void bind(PackFrameExecutor executor, int slot, PackFrameEnvironment env,
              boolean shadowRenderEntities, boolean shadowRenderBlockEntities,
              boolean shadowRenderPlayer, float shadowEntityCullDistance, boolean cloudsOff,
              org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings particleOrdering,
              PackSkyWeatherDirectives skyWeatherDirectives) {
        this.executor = executor;
        this.slot = slot;
        this.env = env;
        this.shadowRenderEntities = shadowRenderEntities;
        this.shadowRenderBlockEntities = shadowRenderBlockEntities;
        this.shadowRenderPlayer = shadowRenderPlayer;
        this.shadowEntityCullDistance = shadowEntityCullDistance;
        this.cloudsOff = cloudsOff;
        this.particleOrdering = particleOrdering;
        this.skyWeatherDirectives = skyWeatherDirectives == null
                ? PackSkyWeatherDirectives.DEFAULTS : skyWeatherDirectives;
        this.celestialRebaseState = SHADOW_REBASE_PENDING;
        this.shadowRebaseState = SHADOW_REBASE_PENDING;
        this.shadowProjectionState = SHADOW_REBASE_PENDING;
        this.shadowProjectionHasInverse = false;
        invalidateInverseCaches();
        clearBuckets();
        clearStagedVertexCache();
    }

    /** Releases the frame binding at the end of the recording. */
    void unbind() {
        this.executor = null;
        this.env = null;
        this.celestialRebaseState = SHADOW_REBASE_PENDING;
        this.shadowRebaseState = SHADOW_REBASE_PENDING;
        this.shadowProjectionState = SHADOW_REBASE_PENDING;
        this.shadowProjectionHasInverse = false;
        clearBuckets();
        clearStagedVertexCache();
    }

    private void clearBuckets() {
        shadowOpaqueBucket.clear();
        shadowTranslucentBucket.clear();
        hasActiveTranslucentShadowDraws = false;
        skyBucket.clear();
        entitiesBucket.clear();
        tailBucket.clear();
        handBucket.clear();
        bucketsBuilt = false;
    }

    private static byte[] ensureStatusCapacity(byte[] arr, int index) {
        if (index < arr.length) {
            return arr;
        }
        return Arrays.copyOf(arr, Math.max(index + 1, Math.max(16, arr.length * 2)));
    }

    /**
     * Classifies a shadow-casting input once per frame reading its facts
     * through the session's zero-copy view (no payload materialization),
     * shared by {@link #drawShadow}, {@link #hasTranslucentShadowDraws},
     * {@link #consumeSkippedTranslucentShadowDraws}, and {@link #computeShadowCasterFingerprint}.
     */
    private byte classifyShadowInput(Lane2CaptureLedger.Input input) {
        Lane2CaptureLedger.InputKind kind = input.kind();
        boolean disabled = switch (kind) {
            // An item render is an entity-family caster: the dropped stack's
            // shadow answers the same shadowRenderEntities gate.
            case ENTITY, MODEL, ITEM -> {
                if (!shadowRenderEntities) {
                    yield true;
                }
                if (!shadowRenderPlayer) {
                    yield session.inputPlayer(input.id());
                }
                yield false;
            }
            case BLOCK_ENTITY, TESR -> !shadowRenderBlockEntities;
            default -> false;
        };
        if (disabled) {
            return SHADOW_STATUS_DISABLED;
        }
        if (shadowEntityCullDistance >= 0.0f && isEntityCaster(kind)
                && session.inputModelViewPresent(input.id())) {
            // The payload form's cull, read off the view: the model view's
            // translation column against the gate, strictly beyond is culled.
            double x = session.inputModelViewElement(input.id(), 12);
            double y = session.inputModelViewElement(input.id(), 13);
            double z = session.inputModelViewElement(input.id(), 14);
            double maxD = shadowEntityCullDistance;
            if (x * x + y * y + z * z > maxD * maxD) {
                return SHADOW_STATUS_DISTANCE_CULLED;
            }
        }
        return SHADOW_STATUS_ACTIVE;
    }

    /**
     * Lazily partitions {@code session.ledger().inputs()} into the six reusable
     * window buckets in a single linear pass per frame.
     */
    void ensureBuckets() {
        if (bucketsBuilt) {
            return;
        }
        shadowOpaqueBucket.clear();
        shadowTranslucentBucket.clear();
        hasActiveTranslucentShadowDraws = false;
        skyBucket.clear();
        entitiesBucket.clear();
        tailBucket.clear();
        handBucket.clear();
        List<Lane2CaptureLedger.Input> inputs = session.ledger().inputs();
        boolean particlesBefore = particleOrdering
                == org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings.BEFORE;
        for (int i = 0, n = inputs.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = inputs.get(i);
            if (input.castsShadow() || input.shadowOnly()) {
                byte status = classifyShadowInput(input);
                if (input.translucent()) {
                    int idx = shadowTranslucentBucket.size();
                    shadowTranslucentStatus = ensureStatusCapacity(shadowTranslucentStatus, idx);
                    shadowTranslucentStatus[idx] = status;
                    shadowTranslucentBucket.add(input);
                    if (status == SHADOW_STATUS_ACTIVE) {
                        hasActiveTranslucentShadowDraws = true;
                    }
                } else {
                    int idx = shadowOpaqueBucket.size();
                    shadowOpaqueStatus = ensureStatusCapacity(shadowOpaqueStatus, idx);
                    shadowOpaqueStatus[idx] = status;
                    shadowOpaqueBucket.add(input);
                }
            }
            if (input.window() == Lane2CaptureLedger.Window.SKY) {
                skyBucket.add(input);
            }
            if (input.window() == Lane2CaptureLedger.Window.ENTITIES && !input.translucent()) {
                entitiesBucket.add(input);
            } else if (particlesBefore && input.kind() == Lane2CaptureLedger.InputKind.PARTICLE) {
                entitiesBucket.add(input);
            }
            if (isTailInput(input, particleOrdering)) {
                tailBucket.add(input);
            }
            if (isHandInput(input)) {
                handBucket.add(input);
            }
        }
        bucketsBuilt = true;
    }

    List<Lane2CaptureLedger.Input> shadowOpaqueBucket() {
        ensureBuckets();
        return shadowOpaqueBucket;
    }

    List<Lane2CaptureLedger.Input> shadowTranslucentBucket() {
        ensureBuckets();
        return shadowTranslucentBucket;
    }

    List<Lane2CaptureLedger.Input> skyBucket() {
        ensureBuckets();
        return skyBucket;
    }

    List<Lane2CaptureLedger.Input> entitiesBucket() {
        ensureBuckets();
        return entitiesBucket;
    }

    List<Lane2CaptureLedger.Input> tailBucket() {
        ensureBuckets();
        return tailBucket;
    }

    List<Lane2CaptureLedger.Input> handBucket() {
        ensureBuckets();
        return handBucket;
    }

    void clearStagedVertexCache() {
        if (stagedCacheHighWater > 0) {
            Arrays.fill(stagedCacheAttributes, 0, stagedCacheHighWater, null);
            stagedCacheHighWater = 0;
        }
        stagedCacheGeneration++;
        if (stagedCacheGeneration == 0) {
            if (stagedCacheGen != null) {
                Arrays.fill(stagedCacheGen, 0);
            }
            stagedCacheGeneration = 1;
        }
    }

    @SuppressWarnings("unchecked")
    private void ensureStagedCacheCapacity(int required) {
        if (stagedCacheGen == null) {
            int cap = INITIAL_STAGED_CACHE_CAPACITY;
            while (cap < required) {
                cap <<= 1;
            }
            stagedCacheGen = new int[cap];
            stagedCacheAttributes = new List[cap];
            stagedCacheBuffer = new long[cap];
            stagedCacheOffset = new long[cap];
            stagedCacheVertexCount = new int[cap];
            return;
        }
        if (required <= stagedCacheGen.length) {
            return;
        }
        int next = stagedCacheGen.length;
        while (next < required) {
            next <<= 1;
        }
        stagedCacheGen = Arrays.copyOf(stagedCacheGen, next);
        stagedCacheAttributes = Arrays.copyOf(stagedCacheAttributes, next);
        stagedCacheBuffer = Arrays.copyOf(stagedCacheBuffer, next);
        stagedCacheOffset = Arrays.copyOf(stagedCacheOffset, next);
        stagedCacheVertexCount = Arrays.copyOf(stagedCacheVertexCount, next);
    }

    static boolean attributesEqual(List<PackVertexRepack.Attribute> a,
                                   List<PackVertexRepack.Attribute> b) {
        if (a == b) {
            return true;
        }
        if (a == null || b == null || a.size() != b.size()) {
            return false;
        }
        for (int i = 0, n = a.size(); i < n; i++) {
            if (!a.get(i).equals(b.get(i))) {
                return false;
            }
        }
        return true;
    }

    int findCachedStagedVertexIndex(long inputId, List<PackVertexRepack.Attribute> attributes) {
        int idx = (int) (inputId - 1L);
        if (stagedCacheGen == null || idx < 0 || idx >= stagedCacheGen.length
                || stagedCacheGen[idx] != stagedCacheGeneration) {
            return -1;
        }
        return attributesEqual(stagedCacheAttributes[idx], attributes) ? idx : -1;
    }

    void cacheStagedVertices(long inputId, List<PackVertexRepack.Attribute> attributes,
                             long buffer, long offset, int vertexCount) {
        int idx = (int) (inputId - 1L);
        if (idx < 0) {
            return;
        }
        ensureStagedCacheCapacity(idx + 1);
        stagedCacheGen[idx] = stagedCacheGeneration;
        stagedCacheAttributes[idx] = attributes;
        stagedCacheBuffer[idx] = buffer;
        stagedCacheOffset[idx] = offset;
        stagedCacheVertexCount[idx] = vertexCount;
        if (idx + 1 > stagedCacheHighWater) {
            stagedCacheHighWater = idx + 1;
        }
    }

    long cachedStagedBuffer(int cacheIdx) {
        return stagedCacheBuffer[cacheIdx];
    }

    long cachedStagedOffset(int cacheIdx) {
        return stagedCacheOffset[cacheIdx];
    }

    int cachedStagedVertexCount(int cacheIdx) {
        return stagedCacheVertexCount[cacheIdx];
    }

    // ------------------------------------------------------------------ shadow

    @Override
    public void drawShadow(VkCommandBuffer cmd,
                           org.soutalab.facet.core.shader.NonTerrainPackTarget target,
                           List<PackFrameEnvironment.ShadowBlockEntity> blockEntities,
                           boolean translucentPhase) {
        // The executor gathered the shadow window's block entities from the world as
        // today (their batches are viewpoint products - the ruling's one permitted
        // extra processing); they are censused as gathered, beside the capture. The
        // captured casters draw through this window: a gathered block entity's
        // batch is its captured TESR input (the same world object, drawn in the
        // main pass and classified as one since diagnosis T1-1 (1e)), recomposed
        // into the shadow viewpoint by the uniform patch. The session keeps the
        // gathered count and the drawn block-entity caster count as a pair, so
        // the shadow block entities are accounted for as drawn, not only as
        // gathered (T1-1 (1f)).
        // The window runs in two phases around the executor's shadowtex1
        // snapshot (BH10-3): this phase draws only the casters of its own
        // translucency, and the gathered census is reported once, on the
        // opaque phase's call.
        if (!translucentPhase) {
            session.noteShadowGatheredBlockEntities(blockEntities.size());
        }
        if (executor == null) {
            return;
        }
        resetBindDiff();
        ensureBuckets();
        ArrayList<Lane2CaptureLedger.Input> bucket =
                translucentPhase ? shadowTranslucentBucket : shadowOpaqueBucket;
        byte[] statuses = translucentPhase ? shadowTranslucentStatus : shadowOpaqueStatus;
        for (int i = 0, n = bucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = bucket.get(i);
            byte status = statuses[i];
            if (status == SHADOW_STATUS_DISABLED) {
                session.ledger().consumeSkippedShadow(input.id(),
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE);
            } else if (status == SHADOW_STATUS_DISTANCE_CULLED) {
                session.ledger().consumeSkippedShadow(input.id(),
                        Lane2CaptureLedger.SkipReason.DISTANCE_CULLED);
            } else {
                emit(input, input.shadowProgramName(), true, cmd, target);
            }
        }
    }

    @Override
    public boolean hasTranslucentShadowDraws() {
        if (executor == null) {
            return false;
        }
        ensureBuckets();
        return hasActiveTranslucentShadowDraws;
    }

    @Override
    public void consumeSkippedTranslucentShadowDraws() {
        if (executor == null) {
            return;
        }
        ensureBuckets();
        Lane2CaptureLedger ledger = session.ledger();
        for (int i = 0, n = shadowTranslucentBucket.size(); i < n; i++) {
            byte status = shadowTranslucentStatus[i];
            if (status == SHADOW_STATUS_DISABLED) {
                ledger.consumeSkippedShadow(shadowTranslucentBucket.get(i).id(),
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE);
            } else if (status == SHADOW_STATUS_DISTANCE_CULLED) {
                ledger.consumeSkippedShadow(shadowTranslucentBucket.get(i).id(),
                        Lane2CaptureLedger.SkipReason.DISTANCE_CULLED);
            }
        }
    }

    @Override
    public void skipShadowForCacheReuse() {
        session.noteShadowGatheredBlockEntities(0);
        ensureBuckets();
        Lane2CaptureLedger ledger = session.ledger();
        for (int i = 0, n = shadowOpaqueBucket.size(); i < n; i++) {
            ledger.consumeSkippedShadow(shadowOpaqueBucket.get(i).id(),
                    Lane2CaptureLedger.SkipReason.SHADOW_CACHE_REUSED);
        }
        for (int i = 0, n = shadowTranslucentBucket.size(); i < n; i++) {
            ledger.consumeSkippedShadow(shadowTranslucentBucket.get(i).id(),
                    Lane2CaptureLedger.SkipReason.SHADOW_CACHE_REUSED);
        }
    }

    @Override
    public void consumeSkippedMainDraws(boolean translucent) {
        ensureBuckets();
        Lane2CaptureLedger ledger = session.ledger();
        if (translucent) {
            consumeMainBucketAsSkipped(ledger, tailBucket);
        } else {
            consumeMainBucketAsSkipped(ledger, skyBucket);
            consumeMainBucketAsSkipped(ledger, entitiesBucket);
        }
    }

    @Override
    public void consumeSkippedHandDraws() {
        ensureBuckets();
        consumeMainBucketAsSkipped(session.ledger(), handBucket);
    }

    /**
     * Settles one window bucket's inputs as skipped under the directive
     * reason, for a frame whose draw windows the pack's directives
     * suppressed. An input already settled this frame - by an earlier
     * window's own directive skip, or by a repeated call over the same
     * bucket - is not consumed twice: the ledger counts a second consume
     * as a duplicate, and the frame's accounting must stay exact.
     */
    private static void consumeMainBucketAsSkipped(Lane2CaptureLedger ledger,
                                                   List<Lane2CaptureLedger.Input> bucket) {
        for (int i = 0, n = bucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = bucket.get(i);
            if (!ledger.consumedMain(input.id())) {
                ledger.consumeSkippedMain(input.id(),
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE);
            }
        }
    }

    /** Number of active shadow-casting Lane 2 inputs found by the most recent fingerprint pass. */
    int activeShadowCasterCount() {
        return lastActiveShadowCasterCount;
    }

    /**
     * Computes a deterministic, zero-allocation world-space fingerprint over all active
     * shadow-casting Lane 2 inputs (entities, models, block entities, TESRs, player, water)
     * that pass this frame's shadow content directives and entity shadow distance gate.
     *
     * <p>Rebases each caster's captured camera-relative {@code modelView} by
     * {@code gbufferModelViewInverse} and adds {@code (camX, camY, camZ)} so camera motion
     * does not spuriously dirty stationary block entities or static casters, while any mob
     * movement, spawn/despawn, limb animation, or chest/piston vertex update changes the hash
     * immediately.
     */
    long computeShadowCasterFingerprint(org.joml.Matrix4f gbufferModelViewInverse,
                                        double camX, double camY, double camZ) {
        boolean hasInvView = gbufferModelViewInverse != null;
        if (hasInvView) {
            gbufferModelViewInverse.get(scratchInvViewMatrix);
        }
        ensureBuckets();
        long hash = 0x9E3779B97F4A7C15L;
        int activeCount = 0;
        for (int pass = 0; pass < 2; pass++) {
            ArrayList<Lane2CaptureLedger.Input> bucket =
                    pass == 0 ? shadowOpaqueBucket : shadowTranslucentBucket;
            byte[] statuses = pass == 0 ? shadowOpaqueStatus : shadowTranslucentStatus;
            for (int i = 0, n = bucket.size(); i < n; i++) {
                if (statuses[i] != SHADOW_STATUS_ACTIVE) {
                    continue;
                }
                Lane2CaptureLedger.Input input = bucket.get(i);
                activeCount++;
                hash = mixHash(hash, input.kind().ordinal());
                hash = mixHash(hash, input.translucent() ? 1L : 0L);
                hash = mixHash(hash, input.vertexCount());
                hash = mixHash(hash, input.drawMode());
                if (session.inputRingBacked(input.id())) {
                    // The same fingerprint over the ring's native span: the
                    // facts through the view, the matrix staged in scratch,
                    // the vertex bytes hashed in place - the values mixed
                    // are the payload form's, term for term.
                    hash = mixHash(hash, session.inputEntityId(input.id()));
                    hash = mixHash(hash, session.inputPlayer(input.id()) ? 1L : 0L);
                    session.inputModelViewInto(input.id(), viewModelView);
                    hash = hashCasterTransform(hash, viewModelView,
                            hasInvView ? scratchInvViewMatrix : null,
                            scratchWorldMatrix, camX, camY, camZ);
                    hash = hashVertexBytesNative(hash,
                            session.inputVertexAddress(input.id()),
                            session.inputByteLength(input.id()));
                } else if (session.inputPresent(input.id())) {
                    // The heap form through the same view: the payload's own
                    // facts and array, read in place - no materialization
                    // exists on this store to pay for (H5, q-facet-v040-0892).
                    hash = mixHash(hash, session.inputEntityId(input.id()));
                    hash = mixHash(hash, session.inputPlayer(input.id()) ? 1L : 0L);
                    float[] heapModelView = null;
                    if (session.inputModelViewPresent(input.id())) {
                        session.inputModelViewInto(input.id(), viewModelView);
                        heapModelView = viewModelView;
                    }
                    hash = hashCasterTransform(hash, heapModelView,
                            hasInvView ? scratchInvViewMatrix : null,
                            scratchWorldMatrix, camX, camY, camZ);
                    hash = hashVertexBytes(hash, session.inputVertexBytes(input.id()));
                }
            }
        }
        hash = mixHash(hash, activeCount);
        lastActiveShadowCasterCount = activeCount;
        return hash;
    }

    static long hashCasterTransform(long hash, float[] modelView, float[] invView,
                                    float[] scratchWorld,
                                    double camX, double camY, double camZ) {
        if (modelView == null || modelView.length < 16) {
            return mixHash(hash, 0L);
        }
        float[] mat = modelView;
        if (invView != null) {
            PackMatrixMath.multiply(invView, modelView, scratchWorld);
            mat = scratchWorld;
        }
        // Quantize upper 3x3 rotation/scale to 1/256 and world translation to 1/64 block.
        for (int col = 0; col < 3; col++) {
            int base = col * 4;
            hash = mixHash(hash, Math.round(mat[base] * 256.0f));
            hash = mixHash(hash, Math.round(mat[base + 1] * 256.0f));
            hash = mixHash(hash, Math.round(mat[base + 2] * 256.0f));
        }
        double wx = invView != null ? mat[12] + camX : mat[12];
        double wy = invView != null ? mat[13] + camY : mat[13];
        double wz = invView != null ? mat[14] + camZ : mat[14];
        hash = mixHash(hash, Math.round(wx * 64.0d));
        hash = mixHash(hash, Math.round(wy * 64.0d));
        hash = mixHash(hash, Math.round(wz * 64.0d));
        return hash;
    }

    static long hashVertexBytes(long hash, byte[] vertices) {
        if (vertices == null) {
            return mixHash(hash, -1L);
        }
        int len = vertices.length;
        hash = mixHash(hash, len);
        if (len == 0) {
            return hash;
        }
        int stride = Math.max(4, (len / 64) & ~3);
        for (int i = 0; i + 3 < len; i += stride) {
            int word = (vertices[i] & 0xFF)
                    | ((vertices[i + 1] & 0xFF) << 8)
                    | ((vertices[i + 2] & 0xFF) << 16)
                    | ((vertices[i + 3] & 0xFF) << 24);
            hash = mixHash(hash, word);
        }
        // Always include the tail byte so end-of-buffer edits are never missed.
        hash = mixHash(hash, vertices[len - 1] & 0xFF);
        return hash;
    }

    /**
     * The native-span twin of {@link #hashVertexBytes}: the same sampled
     * words, assembled little-endian byte by byte out of the capture ring, so
     * a ring-backed caster and a heap-backed caster over the same bytes
     * fingerprint identically. A ring entry always has a byte span (possibly
     * empty), so the array form's null case never arises here; an empty span
     * takes the empty-array path.
     */
    static long hashVertexBytesNative(long hash, long address, int len) {
        hash = mixHash(hash, len);
        if (len == 0) {
            return hash;
        }
        int stride = Math.max(4, (len / 64) & ~3);
        for (int i = 0; i + 3 < len; i += stride) {
            long at = address + i;
            int word = (org.lwjgl.system.MemoryUtil.memGetByte(at) & 0xFF)
                    | ((org.lwjgl.system.MemoryUtil.memGetByte(at + 1) & 0xFF) << 8)
                    | ((org.lwjgl.system.MemoryUtil.memGetByte(at + 2) & 0xFF) << 16)
                    | ((org.lwjgl.system.MemoryUtil.memGetByte(at + 3) & 0xFF) << 24);
            hash = mixHash(hash, word);
        }
        // Always include the tail byte so end-of-buffer edits are never missed.
        hash = mixHash(hash, org.lwjgl.system.MemoryUtil.memGetByte(address + len - 1) & 0xFF);
        return hash;
    }

    private static long mixHash(long h, long v) {
        h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
        return h;
    }

    /**
     * Whether this frame's entity shadow distance culls the input: the gate
     * is installed (non-negative), the input is an entity caster, and its
     * captured model view places it strictly beyond the gate distance.
     */
    private boolean shadowDistanceCulled(Lane2CaptureLedger.Input input) {
        if (shadowEntityCullDistance < 0.0f || !isEntityCaster(input.kind())
                || !session.inputModelViewPresent(input.id())) {
            return false;
        }
        // The array form's test over the view's translation column: strictly
        // beyond the gate is culled, exactly at the gate is kept.
        double x = session.inputModelViewElement(input.id(), 12);
        double y = session.inputModelViewElement(input.id(), 13);
        double z = session.inputModelViewElement(input.id(), 14);
        double maxD = shadowEntityCullDistance;
        return x * x + y * y + z * z > maxD * maxD;
    }

    /**
     * The caster kinds the entity shadow distance applies to: entities and
     * their model/block-entity forms. Water is deliberately absent - it is a
     * terrain-side caster, not an entity caster, and its model view is not a
     * caster distance.
     */
    static boolean isEntityCaster(Lane2CaptureLedger.InputKind kind) {
        return switch (kind) {
            case ENTITY, MODEL, BLOCK_ENTITY, TESR, ITEM -> true;
            default -> false;
        };
    }

    /**
     * The eye-space distance of a captured draw from its model view: the
     * translation column's length (the model view is column-major, so the
     * translation sits at indices 12-14). A missing or short matrix yields
     * -1: no distance fact, never a cull.
     */
    static float modelViewDistance(float[] modelView) {
        if (modelView == null || modelView.length < 15) {
            return -1.0f;
        }
        double x = modelView[12];
        double y = modelView[13];
        double z = modelView[14];
        return (float) Math.sqrt(x * x + y * y + z * z);
    }

    /**
     * Whether a model view's distance exceeds the gate: strictly beyond is
     * culled, exactly at the gate is kept. A negative gate (multiplier
     * neutral) or a missing distance fact never culls.
     */
    static boolean shadowDistanceCulled(float[] modelView, float maxDistance) {
        if (maxDistance < 0.0f || modelView == null || modelView.length < 15) {
            return false;
        }
        double x = modelView[12];
        double y = modelView[13];
        double z = modelView[14];
        double maxD = maxDistance;
        return x * x + y * y + z * z > maxD * maxD;
    }

    // ------------------------------------------------------------------ sky

    @Override
    public void drawMainSky(VkCommandBuffer cmd,
                            org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        if (executor == null) {
            return;
        }
        resetBindDiff();
        ensureBuckets();
        for (int i = 0, n = skyBucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = skyBucket.get(i);
            // The pack's sky display directives gate the feature parts: an
            // input whose feature the pack turned off is consumed as
            // skipped under its own reason, never drawn and never lost -
            // the same consumption shape as the shadow window's casters.
            if (skyInputDisabled(skyWeatherDirectives, input)) {
                session.ledger().consumeSkippedMain(input.id(),
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE);
            } else {
                emit(input, input.programName(), false, cmd, target);
            }
        }
    }

    /**
     * Whether a sky input's feature is turned off by the frame's sky/weather
     * directives: the input's sub-stage names the feature - the sun, moon and
     * star quads carry their own sub-stages, and the disc parts (the dome and
     * horizon plane at {@code NONE}, the sunset glow fan, the below-horizon
     * void) follow the sky disc toggle, being the disc itself rather than a
     * body on it.
     */
    static boolean skyInputDisabled(PackSkyWeatherDirectives directives,
                                    Lane2CaptureLedger.Input input) {
        return switch (input.skySubStage()) {
            case SUN -> !directives.renderSun();
            case MOON -> !directives.renderMoon();
            case STARS -> !directives.renderStars();
            case NONE, SUNSET, VOID -> !directives.renderSkyDisc();
        };
    }

    /**
     * Whether a sky input rides the vanilla celestial bracket - the sun,
     * moon and star draws renderSky issues inside its
     * {@code RotY(-90°) * RotX(celestial * 360°)} bracket, the draws the
     * host's sunPathRotation Z turn applies to (Iris/OptiFine form). The
     * disc parts (dome, sunset fan, void) are drawn outside the bracket
     * and keep their captured transform.
     */
    static boolean celestialBracketInput(Lane2CaptureLedger.Input input) {
        return input.kind() == Lane2CaptureLedger.InputKind.SKY
                && switch (input.skySubStage()) {
                    case SUN, MOON, STARS -> true;
                    case NONE, SUNSET, VOID -> false;
                };
    }

    /**
     * The world-space celestial tilt {@code RotY(-90) * RotZ(sunPathRotation)
     * * RotY(90)}, column-major. Vanilla's celestial bracket carries the sun
     * quad by {@code RotY(-90) * RotX(celestial * 2pi)}; Iris/OptiFine insert
     * {@code RotZ(sunPathRotation)} inside that bracket, giving
     * {@code RotY(-90) * RotZ(sunPathRotation) * RotX(celestial * 2pi)}.
     * Pre-multiplying a captured bracket by this tilt is the same insertion:
     * {@code tilt * RotY(-90) * RotX(..) = RotY(-90) * RotZ(..) * RotX(..)},
     * so the quad centre lands on the feeder's sunDirectionWorld.
     *
     * <p>The pre-multiply form is deliberate (q-facet-v040-1136): the
     * bracket re-entry right-multiply it replaces assumed the captured
     * model view still carries the bracket, and the acceptance leg refuted
     * that premise - at noon with BSL's -40 degrees the quad moved ~39
     * degrees in azimuth at unchanged elevation (an east tilt, the
     * un-conjugated RotZ acting on a bracket-less capture) instead of onto
     * the glare below it. The world-space tilt needs no bracket premise:
     * it rotates whatever centre direction the capture presents, bracket
     * included or not, by the pack's path tilt.
     */
    static void celestialTilt(float sunPathRotationDegrees, float[] out,
                              float[] scratchA, float[] scratchB) {
        rotationY(-90.0, scratchA);
        rotationZ(sunPathRotationDegrees, scratchB);
        PackMatrixMath.multiply(scratchA, scratchB, out);
        rotationY(90.0, scratchA);
        PackMatrixMath.multiply(out, scratchA, scratchB);
        System.arraycopy(scratchB, 0, out, 0, 16);
    }

    /** Column-major right-handed rotation about Y, degrees. */
    private static void rotationY(double degrees, float[] out) {
        double rad = Math.toRadians(degrees);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        java.util.Arrays.fill(out, 0.0f);
        out[0] = cos;
        out[2] = -sin;
        out[5] = 1.0f;
        out[8] = sin;
        out[10] = cos;
        out[15] = 1.0f;
    }

    /** Column-major right-handed rotation about Z, degrees. */
    private static void rotationZ(double degrees, float[] out) {
        double rad = Math.toRadians(degrees);
        float cos = (float) Math.cos(rad);
        float sin = (float) Math.sin(rad);
        java.util.Arrays.fill(out, 0.0f);
        out[0] = cos;
        out[1] = sin;
        out[4] = -sin;
        out[5] = cos;
        out[10] = 1.0f;
        out[15] = 1.0f;
    }

    /**
     * The bound frame's celestial tilt rebase,
     * {@code frameView * tilt * inverse(frameView)}: pre-multiplying a
     * captured body draw by it tilts the draw in world space while leaving
     * the camera view untouched. Composed once per frame from the frame
     * block's own view and inverse (the shadow rebase's discipline); null
     * when the frame block declares neither, settling the frame un-tilted
     * rather than guessing.
     */
    private float[] celestialRebase(MemorySegment frame) {
        if (celestialRebaseState == SHADOW_REBASE_PENDING) {
            boolean readView = readMatrix(frame, "gbufferModelView", scratchFrameView);
            boolean readInverse = readView
                    && readMatrix(frame, "gbufferModelViewInverse", scratchFrameInverse);
            if (readView && !readInverse) {
                readInverse = PackMatrixMath.invert(
                        scratchFrameView, scratchFrameInverse, scratchInvertWorkspace);
            }
            composeCelestialRebase(readView ? scratchFrameView : null,
                    readInverse ? scratchFrameInverse : null,
                    skyWeatherDirectives.sunPathRotationDegrees());
        }
        return celestialRebaseState == SHADOW_REBASE_AVAILABLE ? celestialRebaseMatrix : null;
    }

    /**
     * Composes the celestial rebase from the frame's view pair into the
     * cached matrix, or marks it unavailable for this frame. Package-private
     * so the contract test can drive the composition and its once-per-frame
     * caching without a device.
     */
    float[] composeCelestialRebase(float[] frameView, float[] frameInverse,
                                   float sunPathRotationDegrees) {
        if (celestialRebaseState != SHADOW_REBASE_PENDING) {
            return celestialRebaseState == SHADOW_REBASE_AVAILABLE
                    ? celestialRebaseMatrix : null;
        }
        celestialRebaseComputations++;
        if (frameView == null || frameInverse == null
                || sunPathRotationDegrees == 0.0f
                || !Float.isFinite(sunPathRotationDegrees)) {
            celestialRebaseState = SHADOW_REBASE_UNAVAILABLE;
            return null;
        }
        celestialTilt(sunPathRotationDegrees, celestialScratchA,
                celestialScratchB, scratchWorldMatrix);
        PackMatrixMath.multiply(celestialScratchA, frameInverse, celestialScratchB);
        PackMatrixMath.multiply(frameView, celestialScratchB, celestialRebaseMatrix);
        celestialRebaseState = SHADOW_REBASE_AVAILABLE;
        return celestialRebaseMatrix;
    }

    /** How many times the celestial composition actually ran (the contract test's seam). */
    int celestialRebaseComputations() {
        return celestialRebaseComputations;
    }

    // ------------------------------------------------------------------ entities

    @Override
    public void drawMainEntities(VkCommandBuffer cmd,
                                 org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        if (executor == null) {
            return;
        }
        resetBindDiff();
        ensureBuckets();
        for (int i = 0, n = entitiesBucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = entitiesBucket.get(i);
            emit(input, input.programName(), false, cmd, target);
        }
    }

    // ------------------------------------------------------------------ tail

    @Override
    public void drawMainTranslucentTail(VkCommandBuffer cmd,
                                        org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        if (executor == null) {
            return;
        }
        resetBindDiff();
        ensureBuckets();
        for (int i = 0, n = tailBucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = tailBucket.get(i);
            // The pack's directives gate two tail families: the weather
            // directive gates the weather inputs, and clouds=off gates
            // the captured vanilla clouds. A turned-off input is consumed
            // as skipped under its own reason, never drawn and never
            // lost - the pack's own cloud work, if any, is its
            // programs', not this captured geometry's.
            if (tailInputDisabled(skyWeatherDirectives, input)
                    || (cloudsOff && input.kind() == Lane2CaptureLedger.InputKind.CLOUD)) {
                session.ledger().consumeSkippedMain(input.id(),
                        Lane2CaptureLedger.SkipReason.DISABLED_BY_DIRECTIVE);
            } else {
                emit(input, input.programName(), false, cmd, target);
            }
        }
    }

    /**
     * Whether a tail input is turned off by the frame's sky/weather
     * directives: only the weather inputs (the rain and snow streaks of the
     * weather phase) carry a directive in this window. Every other tail kind
     * keeps drawing - in particular the particles are not the weather
     * toggle's seat: the weather particles ride inside the shared particle
     * draws with no per-particle provenance (the named remainder on
     * {@link PackSkyWeatherDirectives}).
     */
    static boolean tailInputDisabled(PackSkyWeatherDirectives directives,
                                     Lane2CaptureLedger.Input input) {
        return input.kind() == Lane2CaptureLedger.InputKind.WEATHER
                && !directives.renderWeather();
    }

    // ------------------------------------------------------------------ hand

    @Override
    public void drawMainHand(VkCommandBuffer cmd,
                             org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        if (executor == null) {
            return;
        }
        resetBindDiff();
        ensureBuckets();
        for (int i = 0, n = handBucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = handBucket.get(i);
            emit(input, input.programName(), false, cmd, target);
        }
    }

    @Override
    public boolean hasMainHandInputs() {
        if (executor == null) {
            return false;
        }
        ensureBuckets();
        return !handBucket.isEmpty();
    }

    @Override
    public void drawMainHandDepthOnly(VkCommandBuffer cmd,
                                      org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        if (executor == null) {
            return;
        }
        resetBindDiff();
        ensureBuckets();
        for (int i = 0, n = handBucket.size(); i < n; i++) {
            Lane2CaptureLedger.Input input = handBucket.get(i);
            // Depth-only echo into depthtex1 (R-333 Plan D): replay without
            // re-consuming the ledger entry that drawMainHand already settled.
            tryDraw(input, input.programName(), false, cmd, target);
        }
    }

    /**
     * Whether an input belongs to the shadow window's call for one translucency
     * phase: the kind casters, and the shadow supply sweep's inputs (R-176
     * ruling) - a shadow-only input is eligible whatever its kind, because the
     * sweep drove it precisely for this window; the pack's directive gate is
     * applied by the caller, unchanged for both populations.
     */
    static boolean isShadowInput(Lane2CaptureLedger.Input input, boolean translucentPhase) {
        return (input.castsShadow() || input.shadowOnly())
                && input.translucent() == translucentPhase;
    }

    /**
     * Whether an input belongs to the translucent tail window: the tail-window kinds
     * and the translucent entity-window inputs, minus the hand. The tail draws
     * after the {@code depthtex2} snapshot (taken at the opaque boundary), so
     * none of it enters {@code depthtex2}; the hand is likewise excluded from
     * the tail and consumed by {@link #drawMainHand} after the snapshot
     * (EXE-04), so the two predicates partition the tail family with no overlap and
     * no gap.
     */
    static boolean isTailInput(Lane2CaptureLedger.Input input) {
        return isTailInput(input,
                org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings.MIXED);
    }

    /**
     * The tail predicate under a particle ordering: with {@code particles.ordering}
     * at BEFORE, particle inputs leave the tail - the entity window consumes them
     * ahead of the translucent terrain - and every other ordering (AFTER, and MIXED
     * as the mixed form this window's capture-order emission is) keeps them here.
     * The two windows' predicates stay complementary under every ordering, so a
     * particle is consumed exactly once either way.
     */
    static boolean isTailInput(Lane2CaptureLedger.Input input,
            org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings ordering) {
        if (ordering == org.soutalab.facet.shader.shaderpack.ParticleRenderingSettings.BEFORE
                && input.kind() == Lane2CaptureLedger.InputKind.PARTICLE) {
            return false;
        }
        return !input.shadowOnly()
                && !isHandInput(input)

                && (input.window() == Lane2CaptureLedger.Window.TRANSLUCENT_TAIL
                        || (input.window() == Lane2CaptureLedger.Window.ENTITIES
                                && input.translucent()));
    }

    /**
     * Whether a shadow caster input is the local player's draw, read off the
     * capture's own stamp: the render seat marked the player's draws as they
     * were submitted, since the payload's pack-space entity id cannot name the
     * player. A caster without a payload reads as not the player.
     */
    boolean isPlayerCaster(Lane2CaptureLedger.Input input) {
        return session.inputPlayer(input.id());
    }

    /**
     * The near end of an input's viewport depth range. The hand shares the scene's depth
     * buffer under a pack, where vanilla clears depth before it, so it takes the narrow
     * range around the middle that Iris's scaled hand projection produces: it then passes
     * in front of the world, and packs recognise it by its depth. No window mixes the
     * hand with other inputs, so the range is constant across one window's draws.
     */
    static float minDepth(Lane2CaptureLedger.Input input) {
        return isHandInput(input) ? (1.0f - FacetPackCompiler.HAND_DEPTH_SCALE) * 0.5f : 0.0f;
    }

    /** The far end of the range {@link #minDepth} opens. */
    static float maxDepth(Lane2CaptureLedger.Input input) {
        return isHandInput(input) ? (1.0f + FacetPackCompiler.HAND_DEPTH_SCALE) * 0.5f : 1.0f;
    }

    /** Whether an input is a hand draw, consumed by the hand window after the snapshot. */
    static boolean isHandInput(Lane2CaptureLedger.Input input) {
        return !input.shadowOnly()
                && input.kind() == Lane2CaptureLedger.InputKind.HAND;
    }

    // ------------------------------------------------------------------ emit

    /**
     * Emits one input into its window: repack, stage, bind, draw. The outcome -
     * drawn, or a skip under a named reason - is consumed against the input exactly
     * once in the ledger, so a window can neither double-draw an input nor lose one
     * silently.
     */
    private void emit(Lane2CaptureLedger.Input input, String programName, boolean shadow,
                      VkCommandBuffer cmd,
                      org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        Lane2CaptureLedger ledger = session.ledger();
        // C-12 time split (q-facet-v040-0652): the emit's recording time is measured here,
        // at the one seat every window draw passes through, and only while the measurement
        // family is collecting - the C-10 caller-side shape, so an instrument-OFF run pays
        // one folded branch per emit.
        long emitBeginNanos = org.soutalab.facet.vulkan.BackendCallCounters.enabled()
                ? System.nanoTime() : 0L;
        Lane2CaptureLedger.SkipReason skip = tryDraw(input, programName, shadow, cmd, target);
        if (emitBeginNanos != 0L) {
            org.soutalab.facet.vulkan.BackendCallCounters.noteLane2Emit(
                    System.nanoTime() - emitBeginNanos, skip == null);
        }
        // C-12 census (q-facet-v040-0606): one count per input consumed here - drawn inputs
        // carry the window path's per-draw fixed cost, skipped inputs do not.
        if (skip == null) {
            org.soutalab.facet.vulkan.BackendCallCounters.noteLane2WindowDraw(shadow);
        } else {
            org.soutalab.facet.vulkan.BackendCallCounters.noteLane2WindowSkip();
        }
        if (skip == null) {
            if (shadow) {
                ledger.consumeDrawnShadow(input.id());
                if (input.kind() == Lane2CaptureLedger.InputKind.BLOCK_ENTITY
                        || input.kind() == Lane2CaptureLedger.InputKind.TESR) {
                    session.noteShadowBlockEntityCasterDrawn();
                }
            } else {
                ledger.consumeDrawnMain(input.id());
            }
        } else {
            if (shadow) {
                ledger.consumeSkippedShadow(input.id(), skip);
            } else {
                ledger.consumeSkippedMain(input.id(), skip);
            }
        }
    }

    // The bind diff of the window call in flight (P0-4): consecutive draws
    // of one window call share their pipeline and extent more often than not
    // (a run of entities under one program), and the state the factory's
    // bind issues for them - pipeline, viewport, scissor, front face - is
    // identical, so only a change re-issues it. The diff is scoped to one
    // window call: between calls, other recorders (the terrain stages above
    // all) bind their own state into the same command buffer, so every
    // window entry resets it and a window's first draw always binds.
    private long diffPipeline;
    private int diffWidth = -1;
    private int diffHeight = -1;
    private long diffVertexBuffer;
    private long diffVertexOffset = -1L;

    private void resetBindDiff() {
        lastPipelineValid = false;
        drawFacts.payload = null;
        drawFacts.segment = null;
        drawFacts.bytes = null;
        drawFacts.constants = null;
        lastPipelineTarget = null;
        lastPipelineProgram = null;
        diffPipeline = 0L;
        diffWidth = -1;
        diffHeight = -1;
        diffVertexBuffer = 0L;
        diffVertexOffset = -1L;
        if (executor != null) {
            executor.resetWindowBindDiff();
        }
    }

    /** Records the draw of one input; returns the skip reason, or null when drawn. */
    private Lane2CaptureLedger.SkipReason tryDraw(Lane2CaptureLedger.Input input,
                                                  String programName, boolean shadow,
                                                  VkCommandBuffer cmd,
                                                  org.soutalab.facet.core.shader.NonTerrainPackTarget target) {
        if (programName == null) {
            return Lane2CaptureLedger.SkipReason.UNCLASSIFIED;
        }
        long pipeline;
        // The shadow programs have no attachments that take the game's blend.
        int gameBlend = shadow ? org.soutalab.facet.core.shader.GameBlendState.UNKNOWN
                : input.gameBlend();
        if (lastPipelineValid && lastPipelineTarget == target
                && lastPipelineProgram == programName && lastPipelineBlend == gameBlend) {
            pipeline = lastPipelineHandle;
        } else {
            pipeline = target.pipelineHandle(programName, gameBlend);
            lastPipelineTarget = target;
            lastPipelineProgram = programName;
            lastPipelineBlend = gameBlend;
            lastPipelineHandle = pipeline;
            lastPipelineValid = true;
        }
        if (pipeline == org.soutalab.facet.core.shader.NonTerrainPackTarget.NO_PIPELINE) {
            return Lane2CaptureLedger.SkipReason.NO_PROGRAM;
        }
        List<PackVertexRepack.Attribute> attributes;
        if (programName == lastAttrProgram) {
            attributes = lastAttrList;
        } else {
            attributes = executor.windowAttributes(programName);
            lastAttrProgram = programName;
            lastAttrList = attributes;
        }
        session.resolveInputFacts(input.id(), drawFacts);
        if (!drawFacts.present || attributes == null) {
            return Lane2CaptureLedger.SkipReason.ABI_UNSUPPORTED;
        }
        // Every path in this method reads the input through the session's
        // zero-copy view (H5, q-facet-v040-0892): the facts directly, the
        // vertex bytes as the ring span's segment for a ring-backed input or
        // the heap payload's own array otherwise. No payload is materialized
        // on either store - the repack cache probe and the fresh CPU repack
        // both take the segment form for ring-backed inputs.
        int srcFormatId = drawFacts.formatId;
        int srcDrawMode = drawFacts.drawMode;
        int srcEntityId = drawFacts.entityId;
        int srcBlockEntityId = drawFacts.blockEntityId;
        PackVertexRepack.DrawConstants srcConstants = drawFacts.constants;
        int srcVertexCount = drawFacts.vertexCount;
        MemorySegment srcSegment = drawFacts.segment;
        byte[] srcBytes = srcSegment == null ? drawFacts.bytes : null;
        PackStageSlice slice = shadow ? PackStageSlice.SHADOW : PackStageSlice.GBUFFER;
        // Repack avoidance, in order (C-12): the GPU compute repack prepared at
        // the head of the frame (device-local output), the O(1) cross-pass staged
        // reuse keyed by input id (no hashing or full-byte scan on Shadow -> Main /
        // Hand -> HandDepthOnly hits), the content-keyed repack cache (its
        // intra-frame tier, then the persistent cross-frame tier), and only then
        // a fresh CPU repack. The GPU preparation is keyed by input id for this
        // frame only and the cache key verifies full byte equality, so neither
        // kind of hit can alias a different vertex stream.
        PackGpuVertexRepack.PreparedDraw gpuPrepared =
                executor.lookupGpuRepacked(input.id(), shadow);
        PackRepackCache cache = null;
        PackRepackCache.CacheKey cacheKey = null;
        PackRepackCache.Hit cacheHit = null;
        int stagedIdx = -1;
        if (gpuPrepared == null) {
            stagedIdx = findCachedStagedVertexIndex(input.id(), attributes);
            if (stagedIdx < 0) {
                // The probe seat: the cache probe reads the input's bytes in
                // place on either store (segment form for the ring span,
                // array form for the heap payload's own array).
                cache = executor.repackCache();
                cacheHit = srcSegment != null
                        ? cache.lookupProbe(srcSegment, srcFormatId, srcDrawMode,
                                srcEntityId, srcBlockEntityId, srcConstants, attributes)
                        : cache.lookupProbe(srcBytes, srcFormatId, srcDrawMode,
                                srcEntityId, srcBlockEntityId, srcConstants, attributes);
                if (cacheHit == null) {
                    cacheKey = cache.materializeProbeKey();
                }
            }
        }
        long vb;
        long off;
        int vertexCount;
        int recordIndex;
        if (gpuPrepared != null || stagedIdx >= 0 || cacheHit != null) {
            recordIndex = executor.reserveWindowDrawIndex(slot);
            if (recordIndex < 0) {
                return Lane2CaptureLedger.SkipReason.STAGING_OVERFLOW;
            }
            if (gpuPrepared != null) {
                vb = gpuPrepared.buffer();
                off = gpuPrepared.offset();
                vertexCount = gpuPrepared.expandedVertexCount();
            } else if (stagedIdx >= 0) {
                // Cross-pass (Shadow -> Main / Hand -> HandDepthOnly) vertex
                // reuse: the same input was already repacked with identical
                // attributes into this frame's staging chain or persistent
                // cache, so skip hashing, repacking, and staging reservation.
                vb = stagedCacheBuffer[stagedIdx];
                off = stagedCacheOffset[stagedIdx];
                vertexCount = stagedCacheVertexCount[stagedIdx];
            } else {
                vb = cacheHit.buffer();
                off = cacheHit.offset();
                vertexCount = cacheHit.vertexCount();
                cacheStagedVertices(input.id(), attributes, vb, off, vertexCount);
            }
        } else {
            // C-12: repack into L1-cached CPU scratch first so PackVertexRepack's
            // strided per-attribute loops never churn write-combining GPU memory and
            // persistent-cache promotion never reads back from WC memory; then commit
            // to the staging chain with one sequential copy when not promoted.
            int payloadVertexCount = srcVertexCount;
            long byteSize = PackVertexRepack.expandedByteSize(
                    srcDrawMode, payloadVertexCount, attributes);
            if (byteSize < 0L) {
                return Lane2CaptureLedger.SkipReason.ABI_UNSUPPORTED;
            }
            recordIndex = executor.reserveWindowDrawIndex(slot);
            if (recordIndex < 0) {
                return Lane2CaptureLedger.SkipReason.STAGING_OVERFLOW;
            }
            if (byteSize <= Integer.MAX_VALUE) {
                byte[] scratch = ensureRepackScratch((int) byteSize);
                vertexCount = srcSegment != null
                        ? PackVertexRepack.repackExpandedInto(
                                srcSegment, srcFormatId, payloadVertexCount,
                                srcDrawMode, attributes, srcEntityId, srcBlockEntityId,
                                srcConstants, scratch, 0)
                        : PackVertexRepack.repackExpandedInto(
                                srcBytes, srcFormatId, payloadVertexCount,
                                srcDrawMode, attributes, srcEntityId, srcBlockEntityId,
                                srcConstants, scratch, 0);
                if (vertexCount <= 0) {
                    return Lane2CaptureLedger.SkipReason.ABI_UNSUPPORTED;
                }
                PackRepackCache.Hit promoted = cache.storePersistentIfAdmitted(
                        cacheKey, vertexCount, byteSize, repackScratchSegment);
                if (promoted != null) {
                    vb = promoted.buffer();
                    off = promoted.offset();
                } else {
                    executor.stageWindowVerticesFrom(slot, scratch, byteSize, stagedBufferOffsetOut);
                    vb = stagedBufferOffsetOut[0];
                    off = stagedBufferOffsetOut[1];
                    cache.recordIntraFrame(cacheKey, vb, off, vertexCount);
                }
            } else {
                PackFrameExecutor.WindowStagingLease staged =
                        executor.stageWindowVertices(slot, byteSize);
                if (staged == null) {
                    return Lane2CaptureLedger.SkipReason.STAGING_OVERFLOW;
                }
                vertexCount = srcSegment != null
                        ? PackVertexRepack.repackExpandedInto(
                                srcSegment, srcFormatId, payloadVertexCount,
                                srcDrawMode, attributes, srcEntityId, srcBlockEntityId,
                                srcConstants, staged.segment(), 0L)
                        : PackVertexRepack.repackExpandedInto(
                                srcBytes, srcFormatId, payloadVertexCount,
                                srcDrawMode, attributes, srcEntityId, srcBlockEntityId,
                                srcConstants, staged.segment(), 0L);
                if (vertexCount <= 0) {
                    return Lane2CaptureLedger.SkipReason.ABI_UNSUPPORTED;
                }
                PackRepackCache.Hit promoted = cache.storePersistentIfAdmitted(
                        cacheKey, vertexCount, byteSize, staged.segment());
                if (promoted != null) {
                    vb = promoted.buffer();
                    off = promoted.offset();
                } else {
                    cache.recordIntraFrame(cacheKey, staged.buffer(), staged.offset(), vertexCount);
                    vb = staged.buffer();
                    off = staged.offset();
                }
            }
            // Register the span this draw actually binds for the cross-pass
            // staged reuse, whichever store supplied it.
            cacheStagedVertices(input.id(), attributes, vb, off, vertexCount);
        }
        // C-12: stage the 352-byte draw record in L1-cached scratch, patch all fields
        // in RAM, and commit with one sequential 352-byte copy to mapped GPU memory.
        MemorySegment template = executor.windowDrawTemplate(slot, slice);
        MemorySegment.copy(template, 0L, drawRecordScratch, 0L, PackDrawData.STRIDE_BYTES);
        // The record patch's per-draw facts, through the zero-copy view on
        // both stores (H5, q-facet-v040-0892): the scalar facts directly, the
        // matrices staged into the view scratches - patchUniforms reads its
        // matrix inputs without mutating them, so the scratch staging is the
        // payload form's values, term for term. An input whose capture left a
        // matrix absent keeps the null the payload form passed.
        int drawRenderedItemId = drawFacts.renderedItemId;
        float[] drawModelView = null;
        if (drawFacts.modelViewPresent) {
            session.inputModelViewInto(drawFacts, viewModelView);
            drawModelView = viewModelView;
        }
        float[] drawProjection = null;
        if (drawFacts.projectionPresent) {
            session.inputProjectionInto(drawFacts, viewProjection);
            drawProjection = viewProjection;
        }
        // srcConstants is the same reference a second inputConstants(id)
        // would return (both stores carry it as-is); reuse it (e266b).
        patchUniforms(drawRecordScratch, executor.frameUniformSegment(slot, slice),
                input, shadow, drawRenderedItemId, srcConstants,
                drawModelView, drawProjection);
        executor.commitWindowDrawRecord(recordIndex, drawRecordScratch);
        int width = target.renderTargets().width();
        int height = target.renderTargets().height();
        if (!executor.bindWindowDrawSets(cmd, null, programName, slot, slice, env,
                drawFacts.textureView,
                drawFacts.textureSampler, recordIndex)) {
            return Lane2CaptureLedger.SkipReason.STAGING_OVERFLOW;
        }
        if (width != diffWidth || height != diffHeight) {
            try (org.lwjgl.system.MemoryStack stack = org.lwjgl.system.MemoryStack.stackPush()) {
                PackPipelineFactory.bindGraphics(cmd, stack, pipeline,
                        0f, 0f, width, height, minDepth(input), maxDepth(input), width, height);
            }
            diffPipeline = pipeline;
            diffWidth = width;
            diffHeight = height;
        } else if (pipeline != diffPipeline) {
            // Dynamic viewport, scissor, and front face persist across vkCmdBindPipeline
            // within the same window extent; only the pipeline handle needs rebinding.
            org.lwjgl.vulkan.VK10.vkCmdBindPipeline(cmd,
                    org.lwjgl.vulkan.VK10.VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            diffPipeline = pipeline;
        }
        if (vb != diffVertexBuffer || off != diffVertexOffset) {
            vboRefBuf.put(0, vb);
            vboOffsetBuf.put(0, off);
            org.lwjgl.vulkan.VK10.nvkCmdBindVertexBuffers(cmd, 0, 1,
                    vboRefAddr, vboOffsetAddr);
            diffVertexBuffer = vb;
            diffVertexOffset = off;
        }
        org.lwjgl.vulkan.VK10.vkCmdDraw(cmd, vertexCount, 1, 0, 0);
        return null;
    }

    /**
     * Patches one draw's record with its captured transforms.
     *
     * <p>The named frame uniforms are never patched (hunt L-E O-4): they are
     * not the record's fields at all - they keep the frame supply's global
     * meaning in the frame block, which the window only reads (the shadow
     * composition below) - and per-draw values go only to the record's
     * {@code iris_*} alias seats, the seats the lowered program reads its
     * per-draw supply through. The pre-P0-4 form patched a per-draw copy of
     * the block, where the same rule had to be kept by discipline; the
     * record's shape keeps it by construction.
     *
     * <p>The main windows' model view is the draw's captured one. The shadow
     * window recomposes it into the shadow viewpoint -
     * {@code shadowView * inverse(frameView) * captured}, both factors read
     * back from the frame block the frame supply filled - so a caster captured in
     * the world pass lands where the shadow camera sees it, without re-running
     * its renderer. The {@code shadowView * inverse(frameView)} factor is the
     * frame's, not the draw's, so it is composed once per frame and reused by
     * every shadow draw (see {@link #shadowRebase}); only the final multiply
     * by the draw's captured model view is per draw. The composed values fill the {@code iris_*} transform seats
     * (diagnosis T1-1 (1b)): a converted program's vertex stage reads its
     * per-draw transform through them ({@code iris_ftransform} is
     * {@code iris_ProjectionMatrix * iris_ModelViewMatrix * iris_Vertex}), and
     * the frame block carries the stage camera's matrices, not
     * this draw's - a Lane 2 draw left with those would be transformed by the
     * camera's own view a second time. The projection seat takes the draw's
     * captured projection in the main windows and the shadow camera's (read
     * back from the frame block) in the shadow window; the normal matrix is the
     * model view's, in the packer's own derivation.
     */
    private void patchUniforms(MemorySegment record, MemorySegment frame,
                               Lane2CaptureLedger.Input input, boolean shadow,
                               int renderedItemId,
                               PackVertexRepack.DrawConstants constants,
                               float[] modelView, float[] projection) {
        // The per-draw facts only this window knows (diagnosis T1-2): the
        // render stage of the captured input's kind - the frame block carries
        // the NONE fallback, and a program's stage comparisons (the sky
        // programs' sun / moon split) are meaningless until the draw's own
        // stage lands here - and the captured GL colour as the colour
        // modulator, for the draws whose colour arrives as fixed-function
        // state rather than as a vertex attribute. A draw that captured no
        // colour keeps the frame value (the state's, white by default) -
        // which is where the record started: nextWindowDraw initialised it
        // from the frame block.
        writeInt(record, OFF_RENDER_STAGE, renderStageOrdinal(input));
        writeInt(record, OFF_CURRENT_RENDERED_ITEM_ID, renderedItemId);
        float[] color = constants != null ? constants.color() : null;
        if (color != null && color.length > 0) {
            writeVec4(record, OFF_COLOR_MODULATOR,
                    color[0],
                    color.length > 1 ? color[1] : 1.0f,
                    color.length > 2 ? color[2] : 1.0f,
                    color.length > 3 ? color[3] : 1.0f);
        }
        // The draw's entity overlay (the hurt flash / team colour the capture
        // seat read off the texture environment), into the record's
        // entityColor field - the per-draw seat Iris's uniform of the same
        // name is redirected at on this route. A draw that captured no
        // overlay keeps the record's start value: the frame block's, which
        // no feeder writes, so it reads as (0,0,0,0) - no overlay.
        float[] overlay = constants != null ? constants.overlay() : null;
        if (overlay != null && overlay.length > 0) {
            writeVec4(record, OFF_ENTITY_COLOR,
                    overlay[0],
                    overlay.length > 1 ? overlay[1] : 0.0f,
                    overlay.length > 2 ? overlay[2] : 0.0f,
                    overlay.length > 3 ? overlay[3] : 0.0f);
        }
        // The captured model view is used as-is unless a shadow rebase
        // composes over it: multiply writes all 16 elements of its out
        // array, so staging the matrix into the scratch first would be a
        // dead copy on the rebase path and a pure copy on the plain path
        // (the caller's array - the payload's own, or the view scratch the
        // caller staged the ring's row into - is capture-owned and neither
        // writeMatrix nor resolveModelViewInverse mutates its input).
        if (shadow) {
            float[] rebase = shadowRebase(frame);
            if (rebase != null) {
                PackMatrixMath.multiply(rebase, modelView, scratchModelView);
                modelView = scratchModelView;
            }
        } else if (celestialBracketInput(input)) {
            // Item 6-kei (q-facet-v040-1113): the pack's sunPathRotation
            // tilts the celestial path, and the host applies the Z turn to
            // the vanilla sun/moon/star quads themselves, not only to the
            // sun-direction uniforms the pack's glare reads. Compose it
            // into the captured bracket transform so the quad centre lands
            // on the pack's sun direction; a zero rotation (undeclared, or
            // no pack window at all - this seat only runs under a pack)
            // returns the captured matrix untouched.
            float[] rebase = celestialRebase(frame);
            if (rebase != null && modelView != null) {
                PackMatrixMath.multiply(rebase, modelView, scratchModelView);
                modelView = scratchModelView;
            }
        }
        writeMatrix(record, OFF_MODEL_VIEW, modelView);
        if (resolveModelViewInverse(modelView)) {
            writeMatrix(record, OFF_MODEL_VIEW_INVERSE, lastModelViewInverse);
            writeNormalMatrix(record, OFF_NORMAL_MATRIX, lastNormalMatrix);
        }
        if (shadow) {
            if (resolveShadowProjection(frame)) {
                writeMatrix(record, OFF_PROJECTION, shadowProjectionMatrix);
                if (shadowProjectionHasInverse) {
                    writeMatrix(record, OFF_PROJECTION_INVERSE,
                            shadowProjectionInverseMatrix);
                }
            }
        } else {
            if (projection != null) {
                writeMatrix(record, OFF_PROJECTION, projection);
                if (resolveMainProjectionInverse(projection)) {
                    writeMatrix(record, OFF_PROJECTION_INVERSE, lastMainProjectionInverse);
                }
            }
        }
    }

    boolean resolveMainProjectionInverse(float[] projection) {
        if (lastMainProjectionValid && mat4Equals(projection, lastMainProjection)) {
            return lastMainProjectionHasInverse;
        }
        for (int slot = 0; slot < INVERSE_CACHE_ENTRIES; slot++) {
            if (mainProjectionValid[slot] && mat4Equals(projection, mainProjectionKeys[slot])) {
                System.arraycopy(projection, 0, lastMainProjection, 0, 16);
                System.arraycopy(mainProjectionInverses[slot], 0, lastMainProjectionInverse, 0, 16);
                lastMainProjectionHasInverse = mainProjectionHasInverse[slot];
                lastMainProjectionValid = true;
                return lastMainProjectionHasInverse;
            }
        }
        int slot = mainProjectionNextSlot;
        mainProjectionNextSlot = (slot + 1) % INVERSE_CACHE_ENTRIES;
        System.arraycopy(projection, 0, mainProjectionKeys[slot], 0, 16);
        mainProjectionInversions++;
        mainProjectionHasInverse[slot] = PackMatrixMath.invert(
                projection, mainProjectionInverses[slot], scratchInvertWorkspace);
        mainProjectionValid[slot] = true;
        System.arraycopy(projection, 0, lastMainProjection, 0, 16);
        System.arraycopy(mainProjectionInverses[slot], 0, lastMainProjectionInverse, 0, 16);
        lastMainProjectionHasInverse = mainProjectionHasInverse[slot];
        lastMainProjectionValid = true;
        return lastMainProjectionHasInverse;
    }

    int mainProjectionInversions() {
        return mainProjectionInversions;
    }

    boolean resolveModelViewInverse(float[] modelView) {
        if (lastModelViewValid && mat4Equals(modelView, lastModelView)) {
            return lastModelViewHasInverse;
        }
        for (int slot = 0; slot < INVERSE_CACHE_ENTRIES; slot++) {
            if (modelViewValid[slot] && mat4Equals(modelView, modelViewKeys[slot])) {
                System.arraycopy(modelView, 0, lastModelView, 0, 16);
                System.arraycopy(modelViewInverses[slot], 0, lastModelViewInverse, 0, 16);
                if (modelViewHasInverse[slot]) {
                    System.arraycopy(modelViewNormals[slot], 0, lastNormalMatrix, 0, 9);
                }
                lastModelViewHasInverse = modelViewHasInverse[slot];
                lastModelViewValid = true;
                return lastModelViewHasInverse;
            }
        }
        int slot = modelViewNextSlot;
        modelViewNextSlot = (slot + 1) % INVERSE_CACHE_ENTRIES;
        System.arraycopy(modelView, 0, modelViewKeys[slot], 0, 16);
        modelViewInversions++;
        modelViewHasInverse[slot] = PackMatrixMath.invert(
                modelView, modelViewInverses[slot], scratchInvertWorkspace);
        if (modelViewHasInverse[slot]) {
            PackMatrixMath.normalMatrix(modelViewInverses[slot], modelViewNormals[slot]);
        }
        modelViewValid[slot] = true;
        System.arraycopy(modelView, 0, lastModelView, 0, 16);
        System.arraycopy(modelViewInverses[slot], 0, lastModelViewInverse, 0, 16);
        if (modelViewHasInverse[slot]) {
            System.arraycopy(modelViewNormals[slot], 0, lastNormalMatrix, 0, 9);
        }
        lastModelViewHasInverse = modelViewHasInverse[slot];
        lastModelViewValid = true;
        return lastModelViewHasInverse;
    }

    int modelViewInversions() {
        return modelViewInversions;
    }

    /**
     * Resolves and caches {@code shadowProjection} and {@code shadowProjectionInverse}
     * once per frame (frame-invariant across all shadow draws). Prefers reading the
     * frame UBO's precomputed {@code shadowProjectionInverse} when declared; otherwise
     * inverts {@code shadowProjection} once into {@link #shadowProjectionInverseMatrix}.
     */
    private boolean resolveShadowProjection(MemorySegment frame) {
        if (shadowProjectionState == SHADOW_REBASE_PENDING) {
            boolean readProj = readMatrix(frame, "shadowProjection", scratchProjection);
            if (readProj && readMatrix(frame, "shadowProjectionInverse",
                    scratchProjectionInverse)) {
                composeShadowProjectionFromInverse(scratchProjection, scratchProjectionInverse);
            } else {
                composeShadowProjection(readProj ? scratchProjection : null);
            }
        }
        return shadowProjectionState == SHADOW_REBASE_AVAILABLE;
    }

    boolean composeShadowProjection(float[] shadowProj) {
        if (shadowProjectionState != SHADOW_REBASE_PENDING) {
            return shadowProjectionState == SHADOW_REBASE_AVAILABLE;
        }
        shadowProjectionComputations++;
        if (shadowProj != null) {
            System.arraycopy(shadowProj, 0, shadowProjectionMatrix, 0, 16);
            shadowProjectionHasInverse = PackMatrixMath.invert(
                    shadowProjectionMatrix, shadowProjectionInverseMatrix, scratchInvertWorkspace);
            shadowProjectionState = SHADOW_REBASE_AVAILABLE;
            return true;
        }
        shadowProjectionHasInverse = false;
        shadowProjectionState = SHADOW_REBASE_UNAVAILABLE;
        return false;
    }

    boolean composeShadowProjectionFromInverse(float[] shadowProj, float[] shadowProjInverse) {
        if (shadowProjectionState != SHADOW_REBASE_PENDING) {
            return shadowProjectionState == SHADOW_REBASE_AVAILABLE;
        }
        shadowProjectionComputations++;
        if (shadowProj != null) {
            System.arraycopy(shadowProj, 0, shadowProjectionMatrix, 0, 16);
            if (shadowProjInverse != null) {
                System.arraycopy(shadowProjInverse, 0, shadowProjectionInverseMatrix, 0, 16);
                shadowProjectionHasInverse = true;
            } else {
                shadowProjectionHasInverse = PackMatrixMath.invert(
                        shadowProjectionMatrix, shadowProjectionInverseMatrix,
                        scratchInvertWorkspace);
            }
            shadowProjectionState = SHADOW_REBASE_AVAILABLE;
            return true;
        }
        shadowProjectionHasInverse = false;
        shadowProjectionState = SHADOW_REBASE_UNAVAILABLE;
        return false;
    }

    int shadowProjectionComputations() {
        return shadowProjectionComputations;
    }

    float[] cachedShadowProjection() {
        return shadowProjectionState == SHADOW_REBASE_AVAILABLE ? shadowProjectionMatrix : null;
    }

    float[] cachedShadowProjectionInverse() {
        return shadowProjectionState == SHADOW_REBASE_AVAILABLE && shadowProjectionHasInverse
                ? shadowProjectionInverseMatrix : null;
    }

    /**
     * The bound frame's shadow rebase - {@code shadowView * inverse(frameView)},
     * both factors read from the frame block - or null when the composition
     * is unavailable for this frame (a named view undeclared in the block, or
     * the frame view singular). The two factors are frame-supply values that
     * keep the same meaning in every slice of the frame (the
     * {@link PackStageSlice} contract), so the composition - two slice reads,
     * an inversion and a multiply - runs on the frame's first shadow draw and
     * its result is reused by the rest: before #445 every shadow draw re-ran
     * all of it for a result that cannot differ within the frame. The outcome,
     * available or not, is the frame's; the cache resets at {@link #bind}.
     * The frame view's inverse itself is read back from the frame block when the
     * frame supply wrote it there (CS-1e: the feeder computes
     * {@code gbufferModelViewInverse} alongside the normalized
     * {@code gbufferModelView}); only a layout without the inverse falls
     * back to inverting the frame view here.
     */
    private float[] shadowRebase(MemorySegment frame) {
        if (shadowRebaseState == SHADOW_REBASE_PENDING) {
            boolean readShadow = readMatrix(frame, "shadowModelView", scratchShadowView);
            if (readShadow && readMatrix(frame, "gbufferModelViewInverse",
                    scratchFrameInverse)) {
                composeShadowRebaseFromInverse(scratchShadowView, scratchFrameInverse);
            } else {
                boolean read = readShadow
                        && readMatrix(frame, "gbufferModelView", scratchFrameView);
                composeShadowRebase(read ? scratchShadowView : null,
                        read ? scratchFrameView : null);
            }
        }
        return shadowRebaseState == SHADOW_REBASE_AVAILABLE ? shadowRebaseMatrix : null;
    }

    /**
     * Composes the shadow rebase from the frame's two views into the cached
     * matrix, or marks it unavailable for this frame; a frame whose rebase is
     * already settled returns the settled outcome without recomputing.
     * Package-private so the contract test can drive the composition and its
     * once-per-frame caching without a device; production reaches it only
     * through {@link #shadowRebase}.
     */
    float[] composeShadowRebase(float[] shadowView, float[] frameView) {
        if (shadowRebaseState != SHADOW_REBASE_PENDING) {
            return shadowRebaseState == SHADOW_REBASE_AVAILABLE ? shadowRebaseMatrix : null;
        }
        shadowRebaseComputations++;
        if (shadowView != null && frameView != null
                && PackMatrixMath.invert(frameView, scratchFrameInverse,
                        scratchInvertWorkspace)) {
            PackMatrixMath.multiply(shadowView, scratchFrameInverse, shadowRebaseMatrix);
            shadowRebaseState = SHADOW_REBASE_AVAILABLE;
            return shadowRebaseMatrix;
        }
        shadowRebaseState = SHADOW_REBASE_UNAVAILABLE;
        return null;
    }

    /**
     * The CS-1e form of the composition: the frame supply's own inverse of
     * the frame view, read back from the slice, stands in for the inversion
     * in {@link #composeShadowRebase}. The once-per-frame caching and the
     * settled-outcome semantics are the same; package-private for the same
     * contract-test seam.
     */
    float[] composeShadowRebaseFromInverse(float[] shadowView, float[] frameInverse) {
        if (shadowRebaseState != SHADOW_REBASE_PENDING) {
            return shadowRebaseState == SHADOW_REBASE_AVAILABLE ? shadowRebaseMatrix : null;
        }
        shadowRebaseComputations++;
        if (shadowView != null && frameInverse != null) {
            PackMatrixMath.multiply(shadowView, frameInverse, shadowRebaseMatrix);
            shadowRebaseState = SHADOW_REBASE_AVAILABLE;
            return shadowRebaseMatrix;
        }
        shadowRebaseState = SHADOW_REBASE_UNAVAILABLE;
        return null;
    }

    /** How many times the rebase composition actually ran (the contract test's seam). */
    int shadowRebaseComputations() {
        return shadowRebaseComputations;
    }

    /**
     * Writes a mat3 field of the draw record in std430 layout: three vec3
     * columns, each in a 16-byte column stride - the layout
     * {@link PackDrawData} declares for the record. The values are the
     * normal matrix of the draw's model view, derived from its inverse by
     * {@link PackMatrixMath#normalMatrix}.
     */
    private void writeNormalMatrix(MemorySegment record, int offset,
                                   float[] normalMatrix) {
        if (offset < 0) {
            return;
        }
        MemorySegment.copy(normalMatrix, 0, record, ValueLayout.JAVA_FLOAT, offset, 3);
        MemorySegment.copy(normalMatrix, 3, record, ValueLayout.JAVA_FLOAT, offset + 16L, 3);
        MemorySegment.copy(normalMatrix, 6, record, ValueLayout.JAVA_FLOAT, offset + 32L, 3);
    }

    /** Reads one mat4 field of the frame block into {@code out}; false when undeclared. */
    private boolean readMatrix(MemorySegment frame, String fieldName, float[] out) {
        int offset = executor.windowUniformFieldOffset(fieldName);
        if (offset < 0) {
            return false;
        }
        MemorySegment.copy(frame, ValueLayout.JAVA_FLOAT, offset, out, 0, 16);
        return true;
    }

    private void writeMatrix(MemorySegment record, int offset, float[] matrix) {
        if (offset < 0) {
            return;
        }
        MemorySegment.copy(matrix, 0, record, ValueLayout.JAVA_FLOAT, offset, 16);
    }

    private void writeInt(MemorySegment record, int offset, int value) {
        if (offset < 0) {
            return;
        }
        record.set(ValueLayout.JAVA_INT, offset, value);
    }

    private void writeVec4(MemorySegment record, int offset,
                           float x, float y, float z, float w) {
        if (offset < 0) {
            return;
        }
        record.set(ValueLayout.JAVA_FLOAT, offset, x);
        record.set(ValueLayout.JAVA_FLOAT, offset + (long) Float.BYTES, y);
        record.set(ValueLayout.JAVA_FLOAT, offset + 2L * Float.BYTES, z);
        record.set(ValueLayout.JAVA_FLOAT, offset + 3L * Float.BYTES, w);
    }

    /**
     * The MC_RENDER_STAGE_* ordinal of a captured input. A sky input reports
     * the sub-stage the capture seat read for it (render-stage subdivision,
     * EXE-08): the sunset glow fan, the sun and moon quads, the star field and
     * the below-horizon void carry their own stages, and the dome and horizon
     * plane - drawn outside every sub-section - report the plain SKY stage.
     * A hand draw splits solid from translucent on the input's own flag. The
     * numbers are the pack compiler's define table (FacetPackCompiler's
     * {@code renderStages}); the render-stage contract test pins the two
     * against each other.
     */
    static int renderStageOrdinal(Lane2CaptureLedger.Input input) {
        return switch (input.kind()) {
            case SKY -> switch (input.skySubStage()) {
                case SUNSET -> 2;
                case SUN -> 4;
                case MOON -> 5;
                case STARS -> 6;
                case VOID -> 7;
                case NONE -> 1;
            };
            case ENTITY, MODEL -> 11;
            // The glint, eyes and item kinds are draws of the entity pass
            // itself (overlays on the entity's own render, or the stack's
            // world render), so they report the entity stage; the glowing
            // pass is the stage table's own OUTLINE leg (OptiFine/Iris 14).
            case ARMOR_GLINT, SPIDER_EYES, ITEM -> 11;
            case ENTITY_GLOWING -> 14;
            // The beacon beam is a TESR draw (issue #429): the pack compiler's
            // render-stage table has no beacon-specific stage, so the beam
            // reports BLOCK_ENTITIES like the TESR it is captured from.
            case BLOCK_ENTITY, TESR, BEACON_BEAM -> 12;
            case PARTICLE -> 19;
            case HAND -> input.translucent() ? 23 : 16;
            case WATER -> 17;
            case CLOUD -> 20;
            case WEATHER -> 21;
            case DESTROY -> 13;
            case WORLD_BORDER -> 22;
            case OTHER -> 0;
        };
    }
}
