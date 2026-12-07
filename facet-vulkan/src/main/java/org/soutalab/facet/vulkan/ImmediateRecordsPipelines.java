package org.soutalab.facet.vulkan;

import java.util.concurrent.ConcurrentHashMap;

import static org.lwjgl.vulkan.VK10.VK_NULL_HANDLE;

/**
 * The permanent host of the immediate families' record-reading pipelines (Stage 5 stage 6
 * slice S6-b).
 *
 * <p>Every immediate family has exactly one pipeline form - the record-reading one - and this
 * class is where those pipelines live: one branch-keyed cache per family and the single
 * creation dispatch the prepare branches and the pipeline prewarm's creation actions share,
 * moved out of {@link Lane2ImmediateRecorder} when the per-group forms were deleted. The
 * branch key is the backend's own fold ({@code facet$immediateBranchKey}: the prepared key
 * folded with the target formats and color count, preserving topology bits), so an entry
 * for one attachment signature never answers under another (the R-06 format-axis contract), and the caches are concurrent
 * because the prewarm compiler thread runs the same creation path the render thread does -
 * the particle family's cache already had to be, for exactly that reason.
 *
 * <p>The particle family's dedicated accessor keeps the shape it had in its previous host:
 * the family has no per-group original to twin from, so its state arrives as creation
 * arguments and its cache is keyed by the branch key derived inside the accessor. The other
 * families' accessors are the same shape generalized - state in, twin out - which is what
 * lets the prepare resolve a group's twin directly instead of resolving an original and
 * asking for its twin at capture time.
 *
 * <p>Creation ensures the draw-record store first: every twin's layout names the store's set
 * layout, so a store that cannot be created declines the build, and the prepare then refuses
 * the batch by name, as it does for a failed descriptor.
 */
final class ImmediateRecordsPipelines {
    private final Lane2ImmediateRecorder b;

    // The branch key folds the prepared key with the target signature, so two
    // textured variants sharing a state and target would fold to the same key: the textured
    // family keeps one cache per variant, as the backend's dispatch did. The colour family's
    // three forms share one cache because the topology bits are part of the key itself.
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> texturePipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> positionTexPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> positionOnlyPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> positionTexColorNormalPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> positionTexNormalPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> positionNormalPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> texGenPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> combine4Pipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateColourRecordsPipeline> colourPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateItemRecordsPipeline> itemPipelines =
            new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, VulkanImmediateBlockRecordsPipeline> blockPipelines =
            new ConcurrentHashMap<>();
    /**
     * The particle family's record-reading pipelines, by the backend's branch key. Concurrent,
     * as the other families' caches are: the creation path is the backend's generic one, which
     * the prewarm compiler thread also runs.
     */
    private final ConcurrentHashMap<Long, VulkanImmediateParticleRecordsPipeline> particlePipelines =
            new ConcurrentHashMap<>();
    /**
     * The bindless array twins of base-texture record-reading pipelines, keyed by the records
     * twin they twin (the pipeline class keeps identity equality, so the key is the instance).
     * An array twin is a capture-time derivation of an already-resolved pipeline, not a branch
     * of the prepare dispatch, so it does not ride the branch-keyed caches; it is built once
     * per records twin and released with them in {@link #facet$releaseAll()}.
     */
    private final ConcurrentHashMap<VulkanImmediateTextureRecordsPipeline,
            VulkanImmediateTextureRecordsPipeline> textureArrayPipelines =
            new ConcurrentHashMap<>();
    /** Bindless array twins of BLOCK record-reading pipelines, keyed by the records twin they mirror. */
    private final ConcurrentHashMap<VulkanImmediateBlockRecordsPipeline,
            VulkanImmediateBlockRecordsPipeline> blockArrayPipelines =
            new ConcurrentHashMap<>();
    /** Bindless array twins of PARTICLE record-reading pipelines, keyed by the records twin they mirror. */
    private final ConcurrentHashMap<VulkanImmediateParticleRecordsPipeline,
            VulkanImmediateParticleRecordsPipeline> particleArrayPipelines =
            new ConcurrentHashMap<>();
    /** Bindless array twins of ITEM record-reading pipelines (unlit and lit), keyed by the records twin they mirror. */
    private final ConcurrentHashMap<VulkanImmediateItemRecordsPipeline,
            VulkanImmediateItemRecordsPipeline> itemArrayPipelines =
            new ConcurrentHashMap<>();

    ImmediateRecordsPipelines(Lane2ImmediateRecorder backend) {
        this.b = backend;
    }

    /** {@return the textured variant's cache for a format} - see the field note on why they are separate. */
    private ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> textureCache(int format) {
        switch (format) {
            case VulkanImmediateFormats.POSITION_COLOR_TEXGEN:
                return this.texGenPipelines;
            case VulkanImmediateFormats.COMBINE4:
                return this.combine4Pipelines;
            case VulkanImmediateFormats.POSITION_NORMAL:
                return this.positionNormalPipelines;
            case VulkanImmediateFormats.POSITION_TEX_NORMAL:
                return this.positionTexNormalPipelines;
            case VulkanImmediateFormats.POSITION_TEX_COLOR_NORMAL:
                return this.positionTexColorNormalPipelines;
            case VulkanImmediateFormats.POSITION:
                return this.positionOnlyPipelines;
            case VulkanImmediateFormats.POSITION_TEX:
                return this.positionTexPipelines;
            default:
                return this.texturePipelines;
        }
    }

    /** {@return the cached pipeline for a branch, or null when the branch has not built it}. */
    Object facet$cachedPipeline(int format, long branchKey) {
        switch (format) {
            case VulkanImmediateFormats.PARTICLE:
                return this.particlePipelines.get(Long.valueOf(branchKey));
            case VulkanImmediateFormats.ITEM:
                return this.itemPipelines.get(Long.valueOf(branchKey));
            case VulkanImmediateFormats.BLOCK:
                return this.blockPipelines.get(Long.valueOf(branchKey));
            case VulkanImmediateFormats.POSITION_COLOR:
                return this.colourPipelines.get(Long.valueOf(branchKey));
            default:
                return textureCache(format).get(Long.valueOf(branchKey));
        }
    }

    /** Stores a pipeline in its branch's cache. */
    void facet$cachePipeline(int format, long branchKey, Object pipeline) {
        switch (format) {
            case VulkanImmediateFormats.PARTICLE:
                this.particlePipelines.put(Long.valueOf(branchKey),
                        (VulkanImmediateParticleRecordsPipeline) pipeline);
                break;
            case VulkanImmediateFormats.ITEM:
                this.itemPipelines.put(Long.valueOf(branchKey),
                        (VulkanImmediateItemRecordsPipeline) pipeline);
                break;
            case VulkanImmediateFormats.BLOCK:
                this.blockPipelines.put(Long.valueOf(branchKey),
                        (VulkanImmediateBlockRecordsPipeline) pipeline);
                break;
            case VulkanImmediateFormats.POSITION_COLOR:
                this.colourPipelines.put(Long.valueOf(branchKey),
                        (VulkanImmediateColourRecordsPipeline) pipeline);
                break;
            default:
                textureCache(format).put(Long.valueOf(branchKey),
                        (VulkanImmediateTextureRecordsPipeline) pipeline);
                break;
        }
    }

    /**
     * Builds the pipeline for one prepared state through the family's record-reading factory -
     * the single creation path the prepare branches and the pipeline prewarm's creation
     * actions share, so a warmed pipeline is built by exactly the code a frame-path miss would
     * run. No cache is touched here.
     *
     * @return the built pipeline, or null when the factory declined
     */
    Object facet$createPipeline(int format, long key, int[] state, long targetKey) {
        int colorFormat = Lane2ImmediateRecorder.facet$targetColorFormat(targetKey);
        int depthFormat = Lane2ImmediateRecorder.facet$targetDepthFormat(targetKey);
        int targetColors = Lane2ImmediateRecorder.facet$targetColorCount(targetKey);
        if (format == VulkanImmediateFormats.PARTICLE) {
            // BH-07: the colour-blend state is the batch's own, like every other family's. This one used to assert
            // (SRC_ALPHA, ONE_MINUS_SRC_ALPHA) for the RGB pair and the family default for alpha whatever the capture
            // said; ParticleManager itself calls `blendFunc(SRC_ALPHA, ONE_MINUS_SRC_ALPHA)`, and GL's glBlendFunc sets
            // the RGB *and* the alpha pair to that same pair - so the alpha pair the pipeline baked was the wrong one
            // for every particle batch in the scene. The depth and cull arguments are left as this family asserted
            // them: they are a different finding's subject and changing them here would move an accepted picture.
            // The family's only form is the record-reading one, resolved through the dedicated accessor below;
            // the twin is built against the record store's layout, so the store is ensured first, and a store
            // that cannot be created declines the build (the prepare then refuses the batch by name, as it does
            // for a failed descriptor).
            if (!b.facet$ensureDrawRecords()) {
                return null;
            }
            return facet$recordsParticlePipeline(format, key, targetKey,
                    Lane2ImmediateRecorder.facet$blendState(state),
                    Lane2ImmediateRecorder.facet$vkCompareOp(state[7]));
        }
        // Every family's only form reads the draw records now, so the store is ensured for all
        // of them, where the per-group forms needed it only for their twins.
        if (!b.facet$ensureDrawRecords()) {
            return null;
        }
        long recordsLayout = b.drawRecords.descriptorSetLayout();
        if (format == VulkanImmediateFormats.ITEM) {
            // The lit bit only: the per-group lit/unlit census stays at the prepare branch, which
            // runs per group, while this creation path runs per distinct state.
            boolean itemLit = state.length > 8 && state[8] != 0;
            return VulkanImmediateItemRecordsPipeline.create(b.context, colorFormat, depthFormat,
                    Lane2ImmediateRecorder.facet$blendState(state),
                    state[3] != 0, state[4] != 0, state[5],
                    Lane2ImmediateRecorder.facet$vkCompareOp(state[7]), itemLit,
                    recordsLayout, targetColors);
        }
        if (format == VulkanImmediateFormats.BLOCK) {
            return VulkanImmediateBlockRecordsPipeline.create(b.context, colorFormat, depthFormat,
                    Lane2ImmediateRecorder.facet$blendState(state),
                    state[3] != 0, state[4] != 0, state[5],
                    Lane2ImmediateRecorder.facet$vkCompareOp(state[7]),
                    recordsLayout, targetColors);
        }
        if (format == VulkanImmediateFormats.POSITION_COLOR_TEXGEN) {
            return VulkanImmediateTextureRecordsPipeline.createForTexGen(b.context, colorFormat, depthFormat,
                    Lane2ImmediateRecorder.facet$blendState(state),
                    state[3] != 0, state[4] != 0, state[5],
                    Lane2ImmediateRecorder.facet$vkCompareOp(state[7]),
                    recordsLayout, targetColors);
        }
        if (format >= 2) {
            int compareOp = Lane2ImmediateRecorder.facet$vkCompareOp(state[7]);
            // BH-29: the four normal-carrying formats select their lit factory form on the state's lighting
            // bit (state[8]) - the same bit the recorder's payload attachment keys on, so the pipeline a state
            // builds and the record that state writes always agree on the lit layout.
            // Experiment switch for the POSITION_NORMAL box: every one of its batches reaches this draw and the
            // box is absent from the full-mask picture (62 accepted, 62 drawn, no pixels), while the same group
            // drawn with format 10 alone lands exactly where GROUP_BOUNDS puts it. Turning its depth test off
            // separates "the fragments are rejected by the depth the window draws against" from "the draw does not
            // reach the image at all". Default on, so the shipped behaviour is unchanged.
            boolean positionNormalDepthTest = state[3] != 0
                    && Lane2ImmediateRecorder.POSITION_NORMAL_DEPTH_TEST;
            VulkanColorBlendState colorBlend = Lane2ImmediateRecorder.facet$blendState(state);
            return format == VulkanImmediateFormats.COMBINE4
                    ? VulkanImmediateTextureRecordsPipeline.createForCombine4(
                    b.context, colorFormat, depthFormat, colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp,
                    recordsLayout, targetColors)
                    : format == VulkanImmediateFormats.POSITION_TEX_NORMAL_FLOAT
                    ? VulkanImmediateTextureRecordsPipeline.createForPositionTexNormalFloat(b.context,
                    colorFormat, depthFormat, colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout,
                    targetColors, state[8] != 0)
                    : format == VulkanImmediateFormats.POSITION_NORMAL
                    ? VulkanImmediateTextureRecordsPipeline.createForPositionNormal(b.context, colorFormat, depthFormat,
                    colorBlend, positionNormalDepthTest, state[4] != 0, state[5], compareOp, recordsLayout,
                    targetColors, state[8] != 0)
                    : format == VulkanImmediateFormats.POSITION_TEX_NORMAL
                    ? VulkanImmediateTextureRecordsPipeline.createForPositionTexNormal(b.context, colorFormat, depthFormat,
                    colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout, targetColors,
                    state[8] != 0)
                    : format == VulkanImmediateFormats.POSITION_TEX_COLOR_NORMAL
                    ? VulkanImmediateTextureRecordsPipeline.createForPositionTexColorNormal(b.context, colorFormat, depthFormat,
                    colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout, targetColors,
                    state[8] != 0)
                    : format == VulkanImmediateFormats.POSITION
                    ? VulkanImmediateTextureRecordsPipeline.createForPosition(b.context, colorFormat, depthFormat,
                    colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout, targetColors)
                    : format == VulkanImmediateFormats.POSITION_TEX
                    ? VulkanImmediateTextureRecordsPipeline.createForPositionTex(b.context, colorFormat, depthFormat,
                    colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout, targetColors)
                    : format == VulkanImmediateFormats.POSITION_TEX_COLOR
                            && (key & Lane2ImmediateRecorder.UNIT1_KEY_BIT) != 0
                    ? VulkanImmediateTextureRecordsPipeline.createForUnit1(b.context, colorFormat, depthFormat,
                    colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout, targetColors)
                    : VulkanImmediateTextureRecordsPipeline.create(b.context, colorFormat, depthFormat,
                    colorBlend, state[3] != 0, state[4] != 0, state[5], compareOp, recordsLayout, targetColors);
        }
        boolean lineBatch = (key & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0;
        boolean pointBatch = (key & Lane2ImmediateRecorder.POINT_KEY_BIT) != 0;
        VulkanColorBlendState colorBlend = Lane2ImmediateRecorder.facet$blendState(state);
        return pointBatch
                ? VulkanImmediateColourRecordsPipeline.createForPoints(b.context, colorFormat, depthFormat, colorBlend,
                        state[3] != 0, state[4] != 0, state[5],
                        Lane2ImmediateRecorder.facet$vkCompareOp(state[7]),
                        recordsLayout, targetColors)
                : lineBatch
                ? VulkanImmediateColourRecordsPipeline.createForLines(b.context, colorFormat, depthFormat, colorBlend,
                        state[3] != 0, state[4] != 0, state[5],
                        Lane2ImmediateRecorder.facet$vkCompareOp(state[7]),
                        recordsLayout, targetColors)
                : VulkanImmediateColourRecordsPipeline.create(b.context, colorFormat, depthFormat, colorBlend,
                        state[3] != 0, state[4] != 0, state[5],
                        Lane2ImmediateRecorder.facet$vkCompareOp(state[7]),
                        recordsLayout, targetColors);
    }

    /**
     * {@return the record-reading particle pipeline for one prepared state, created on first use for that
     * exact state}, or null when the record store does not exist yet (the caller ensures it first; a store
     * that cannot be created leaves the family with no pipeline, and the prepare refuses by name).
     * <p>
     * The particle family's twin access: unlike the other families the particle family has no per-group
     * original to twin from - since Stage 5 S5-3 its record-reading form is its only form - so the state
     * arrives as the creation arguments the backend's particle branch already computes, and the cache key
     * combines the prepared key with the attachment signature using the same fold as every branch.
     * The depth test, depth write and cull arguments are the
     * family's asserted constants (BH-07 leaves them as the family asserted them: depth test on, depth
     * writes off, no culling); the blend state is the batch's captured own, handed down by the caller,
     * and the colour count with it.
     */
    VulkanImmediateParticleRecordsPipeline facet$recordsParticlePipeline(int format, long key, long targetKey,
            VulkanColorBlendState colorBlend, int depthCompareOp) {
        long branchKey = Lane2ImmediateRecorder.facet$immediateBranchKey(format, key, targetKey);
        VulkanImmediateParticleRecordsPipeline twin =
                this.particlePipelines.get(Long.valueOf(branchKey));
        if (twin == null) {
            if (b.drawRecords == null) {
                return null;
            }
            int colorFormat = Lane2ImmediateRecorder.facet$targetColorFormat(targetKey);
            int depthFormat = Lane2ImmediateRecorder.facet$targetDepthFormat(targetKey);
            int colorAttachments = Lane2ImmediateRecorder.facet$targetColorCount(targetKey);
            twin = VulkanImmediateParticleRecordsPipeline.create(b.context, colorFormat, depthFormat, colorBlend,
                    true, false, VulkanCullState.NONE, depthCompareOp,
                    b.drawRecords.descriptorSetLayout(), colorAttachments);
            this.particlePipelines.put(Long.valueOf(branchKey), twin);
        }
        return twin;
    }

    /**
     * {@return the bindless array twin of a BLOCK records pipeline, built on first use}, or null
     * when no array layout is offered, the pipeline is already an array twin, or creation fails.
     */
    VulkanImmediateBlockRecordsPipeline facet$arrayBlockPipelineForBatch(
            VulkanImmediateBlockRecordsPipeline recordsTwin, long arraySetLayout) {
        if (recordsTwin == null || arraySetLayout == VK_NULL_HANDLE
                || !recordsTwin.facet$bindlessArrayEligible()) {
            return null;
        }
        VulkanImmediateBlockRecordsPipeline twin = this.blockArrayPipelines.get(recordsTwin);
        if (twin == null) {
            try {
                twin = VulkanImmediateBlockRecordsPipeline.createArrayLike(recordsTwin,
                        arraySetLayout);
            } catch (RuntimeException | LinkageError error) {
                return null;
            }
            this.blockArrayPipelines.put(recordsTwin, twin);
        }
        return twin;
    }

    /**
     * {@return the bindless array twin of a PARTICLE records pipeline, built on first use}, or
     * null when no array layout is offered, the pipeline is already an array twin, or creation fails.
     */
    VulkanImmediateParticleRecordsPipeline facet$arrayParticlePipelineForBatch(
            VulkanImmediateParticleRecordsPipeline recordsTwin, long arraySetLayout) {
        if (recordsTwin == null || arraySetLayout == VK_NULL_HANDLE
                || !recordsTwin.facet$bindlessArrayEligible()) {
            return null;
        }
        VulkanImmediateParticleRecordsPipeline twin = this.particleArrayPipelines.get(recordsTwin);
        if (twin == null) {
            try {
                twin = VulkanImmediateParticleRecordsPipeline.createArrayLike(recordsTwin,
                        arraySetLayout);
            } catch (RuntimeException | LinkageError error) {
                return null;
            }
            this.particleArrayPipelines.put(recordsTwin, twin);
        }
        return twin;
    }

    /**
     * {@return the bindless array twin of an ITEM records pipeline (unlit or lit), built on first
     * use}, or null when no array layout is offered, the pipeline is already an array twin, or
     * creation fails.
     */
    VulkanImmediateItemRecordsPipeline facet$arrayItemPipelineForBatch(
            VulkanImmediateItemRecordsPipeline recordsTwin, long arraySetLayout) {
        if (recordsTwin == null || arraySetLayout == VK_NULL_HANDLE
                || !recordsTwin.facet$bindlessArrayEligible()) {
            return null;
        }
        VulkanImmediateItemRecordsPipeline twin = this.itemArrayPipelines.get(recordsTwin);
        if (twin == null) {
            try {
                twin = VulkanImmediateItemRecordsPipeline.createArrayLike(recordsTwin,
                        arraySetLayout);
            } catch (RuntimeException | LinkageError error) {
                return null;
            }
            this.itemArrayPipelines.put(recordsTwin, twin);
        }
        return twin;
    }

    /**
     * {@return the bindless array twin of a base-texture records twin, built on first use}, or
     * null when the twin's variant has no array form (see
     * {@link VulkanImmediateTextureRecordsPipeline#facet$bindlessArrayEligible()}), when no
     * array layout is offered, or when the build fails - the capture then keeps the records
     * twin and its per-texture form, which is the fallback this slice exists beside, never a
     * dropped draw.
     *
     * @param recordsTwin   the prepared pipeline the capture resolved for the group
     * @param arraySetLayout the bindless texture array's set layout, from the context's binding
     */
    VulkanImmediateTextureRecordsPipeline facet$arrayPipelineForBatch(
            VulkanImmediateTextureRecordsPipeline recordsTwin, long arraySetLayout) {
        if (recordsTwin == null || arraySetLayout == VK_NULL_HANDLE
                || !recordsTwin.facet$bindlessArrayEligible()) {
            return null;
        }
        VulkanImmediateTextureRecordsPipeline twin = this.textureArrayPipelines.get(recordsTwin);
        if (twin == null) {
            try {
                twin = VulkanImmediateTextureRecordsPipeline.createArrayLike(recordsTwin,
                        arraySetLayout);
            } catch (RuntimeException | LinkageError error) {
                return null;
            }
            this.textureArrayPipelines.put(recordsTwin, twin);
        }
        return twin;
    }
    /** {@return the particle pipelines' summed descriptor-set count, for the backend's descriptor census}. */
    long facet$particleSetsCreated() {
        long total = 0;
        for (VulkanImmediateParticleRecordsPipeline twin : this.particlePipelines.values()) {
            total += twin.setsCreated;
        }
        return total;
    }

    /** {@return the block pipelines' summed descriptor-set count, for the backend's descriptor census}. */
    long facet$blockSetsCreated() {
        long total = 0;
        for (VulkanImmediateBlockRecordsPipeline twin : this.blockPipelines.values()) {
            total += twin.setsCreated;
        }
        return total;
    }

    /**
     * Deletes every cached pipeline of every family and empties the caches: the release the
     * backend's two teardown sites run, in place of the per-family cache walks they used to do
     * (and of the twin-map walks over the previous host's identity maps).
     *
     * @return how many pipelines were deleted, for the teardown sites' release count
     */
    int facet$releaseAll() {
        int released = 0;
        for (ConcurrentHashMap<Long, VulkanImmediateTextureRecordsPipeline> cache
                : java.util.List.of(this.texturePipelines, this.positionTexPipelines,
                        this.positionOnlyPipelines, this.positionTexColorNormalPipelines,
                        this.positionTexNormalPipelines, this.positionNormalPipelines,
                        this.texGenPipelines, this.combine4Pipelines)) {
            for (VulkanImmediateTextureRecordsPipeline pipeline : cache.values()) {
                pipeline.delete();
                released++;
            }
            cache.clear();
        }
        for (VulkanImmediateTextureRecordsPipeline pipeline : this.textureArrayPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.textureArrayPipelines.clear();
        for (VulkanImmediateBlockRecordsPipeline pipeline : this.blockArrayPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.blockArrayPipelines.clear();
        for (VulkanImmediateParticleRecordsPipeline pipeline : this.particleArrayPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.particleArrayPipelines.clear();
        for (VulkanImmediateItemRecordsPipeline pipeline : this.itemArrayPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.itemArrayPipelines.clear();
        for (VulkanImmediateColourRecordsPipeline pipeline : this.colourPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.colourPipelines.clear();
        for (VulkanImmediateItemRecordsPipeline pipeline : this.itemPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.itemPipelines.clear();
        for (VulkanImmediateBlockRecordsPipeline pipeline : this.blockPipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.blockPipelines.clear();
        for (VulkanImmediateParticleRecordsPipeline pipeline : this.particlePipelines.values()) {
            pipeline.delete();
            released++;
        }
        this.particlePipelines.clear();
        return released;
    }
}
