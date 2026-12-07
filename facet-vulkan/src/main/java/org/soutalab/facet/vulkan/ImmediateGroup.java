package org.soutalab.facet.vulkan;

import org.soutalab.facet.core.DebugProps;

/**
 * One accepted batch of immediate geometry, held from queueing through recording, submission and completion.
 * <p>
 * This class is the named form of the {@code Object[]} a group used to be: fifteen positional slots whose meaning lived
 * in comments at three construction sites and in the memory of every reader. The constructor names the eight fields a
 * group cannot exist without; the rest are assigned by name where they are produced, so the only positional contract
 * left is the one in this file.
 * <p>
 * The lifecycle is unchanged: {@code immediateGroups} holds the queue, {@code recordedImmediateGroups} the groups whose
 * draws have been recorded but not yet submitted, and {@code retiredImmediateGroups} the submitted ones whose meshes are
 * freed only after the fence says the GPU is done with them.
 */
public final class ImmediateGroup {

    /** The geometry: borrowed meshes (captured model groups) are owned by their lender and are not freed on retire. */
    public VulkanDynamicMesh mesh;
    /** Retained geometry generation held until this group is discarded or its submission completes. */
    LeasedResource.Lease<?> geometryLease;
    /** Column-major projection matrix captured at accept time. */
    public float[] projection;
    /** Column-major model-view matrix captured at accept time. */
    public float[] modelView;
    /** The vertex format id the group was built with. */
    public int formatId;
    /**
     * The GL draw mode this group's batches were offered with ({@code GL_QUADS} unless the accept path
     * stamped another). One group carries exactly one mode - the accept path's split predicate compares
     * it - because the draw side issues a non-quad group through the non-quad emitter, whose index
     * expansion is a function of the mode: a group that mixed modes would be re-expanded wrong. Groups
     * built off the accept path (the font sink, model capture) keep the quad default, the only mode
     * they ever carry.
     */
    public int drawMode = org.lwjgl.opengl.GL11.GL_QUADS;
    /**
     * The point size this group's point batches were offered under (GL_POINT_SIZE when the group opened), or
     * 1.0 for a group that carries no point batch. One group carries exactly one size for the same reason it
     * carries exactly one {@link #drawMode}: the draw record the colour family's point pipeline reads holds
     * one size per group (in the record pad's x), so the accept path's split predicate compares this too.
     * The value is the raw GL value the game set; the clamp to the device's effective range happens at the
     * one seat that writes the record, never here.
     */
    public float pointSize = 1.0f;

    /**
     * The width this group's line batches are drawn at (R-155): the width OpenGL was asked for, clamped to
     * the device's line-width range when the device was created with {@code wideLines} enabled, and 1.0
     * everywhere else - a device without the feature rasterizes lines one pixel wide whatever it is told,
     * which is also the value a non-line group carries. One group carries exactly one width, for the same
     * reason it carries one draw mode: the accept path's split predicate compares it, so two batches asking
     * different widths never share a draw. Captured when the group opens, like the scissor and the fog -
     * the live GL width at flush time is a later batch's, not this group's. Read only by the draw seats
     * that issue {@code vkCmdSetLineWidth} for a line-pipeline group.
     */
    public float lineWidth = 1.0f;

    /** The GL texture id this group's draws sample; 0 when untextured. */
    public int texture;

    /**
     * The wrapper {@link #texture} resolved to when the batch was accepted, and the registry's mutation count at that
     * moment. The draw site checks whether the registry moved before re-resolving: steady-state frames resolve nothing,
     * which is 159 map lookups a frame measured in the window recording's JFR samples.
     */
    public VulkanGlTexture textureImage;
    public long textureMutations;

    /** Index of {@link #textureImage} in the shared texture array, or -1 when the group has none (section 11.8). */
    public int textureArrayIndex;
    /** The pipeline-state key the group was accepted under. */
    public long stateKey;
    /** The decoded GL state (blend, depth, cull and friends) used to build the push block. */
    /**
     * This group's own copy of the captured draw state.
     * <p>
     * Owned, not borrowed: the accept path captures into one reusable scratch array, and a group that kept the
     * reference was overwritten by every later capture - so every pending model group drew with whichever state the
     * last one left behind. The model path hands its capture straight in ({@code facet$enqueueModelMesh}), which is
     * exactly the shape that aliased. Copied on assignment instead, so a pooled group allocates nothing after its
     * first use and no group can see another's state.
     */
    public int[] state;
    /** The render target this group was accepted for: a pass retires only its own target's groups. */
    public long target;

    /** Group colour for the push block; {@code null} means 1.0 - model-mesh groups carry none. */
    public float[] color;
    /**
     * The texture-environment constant when this group must draw through the GL_COMBINE interpolate the fixed
     * pipeline would have used - the hurt flash and the team outline are the callers. {@code RGBA}, {@code null}
     * when no combine was in effect. The push block encodes it as a negative alpha reference plus the RGB slots.
     */
    public float[] combineColor;
    /**
     * The GL texture matrix's 2D affine at accept time - {@code [a,b,c,d,tx,ty]} for {@code u'=a*u+c*v+tx,
     * v'=b*u+d*v+ty} - or {@code null} when the texture matrix was identity. The item glint and the renderer's
     * own texture-matrix effects ride this; it is captured per group because the matrix changes per draw while the
     * shared mesh does not.
     */
    public float[] texMatrix;
    /** Set for a group that stands for a run of model instances ({@link VulkanModelInstances}); drawn as one call. */
    VulkanModelInstances.Run modelRun;
    /**
     * Whether this group's indices stand outside the accept path's flush accounting (flight A1): stamped at
     * accept time from the group's own creation, read at every place the counter is later adjusted - the
     * draw-side subtraction, the flush-end recompute and the two abort re-adds. An exempt group's indices were
     * never added to {@code pendingImmediateIndices}, so none of those places may subtract, recount or re-add
     * them either; the one-sided version of that mistake is the {@code -3168} defect the model-run rule fixed.
     * No group carries the mark in the shipped accounting (the exemption switch is retired); the
     * stamp and its adjustment sites stay so the counter's sites cannot disagree.
     */
    boolean indexFlushExempt;
    /**
     * The fixed-function lighting payload for a lit group: twenty floats laid out as five vec4 - the two light
     * directions already rotated into model space, the scene ambient, and each light's diffuse. {@code null} for an
     * unlit group, which is also how the draw loop knows whether to write the extended push range.
     */
    public float[] lightParams;
    /**
     * The world light level this batch was offered under, as the light-map coordinate pair the game set for the draw
     * ({@code OpenGlHelper.setLightmapTextureCoords}), or {@code null} when none had been captured yet. It travels in
     * the lit ITEM push block at 208 and is sampled against the light map, which is the term that makes an entity dark
     * at night; captured per group for the same reason as the fog, because it changes for every entity.
     */
    public float[] lightmapCoords;
    /**
     * The GL name bound on texture unit 1 when this group was offered, or 0 for a plain group
     * (q-facet-v040-0721). The prepare resolved this group's descriptor against the name's mirror;
     * the field keeps the fact with the group the way {@link #textureImage} keeps unit 0's.
     */
    public int unit1Texture;
    /**
     * The raw coordinate pair the unit-1 vertex stage samples at record offset 208, or {@code null}
     * when no coordinate had been captured - the writer then leaves the offset at its default and
     * the sample reads the texture's first texel column, the same fallback the lit coordinate uses.
     */
    public float[] unit1Coords;
    /**
     * The fixed-function fog this batch was offered under: eight floats {@code {selector, density, start, end, r, g, b,
     * weight}} in the push block's own layout, or {@code null} when fog was off. Captured per group rather than read at
     * flush time because {@code RenderGlobal.renderSky} enables fog for the sky dome and disables it again for the sun
     * and the moon inside one pass.
     */
    public float[] fog;
    /** Blend factors when the group needs them for the pipeline selection. */
    public int blendSrc;
    public int blendDst;
    /** The pipeline + descriptor chosen when the group was closed. */
    public PreparedImmediate prepared;
    /** How many OpenGL draw calls this group stands for: every counter that reports work counts batches. */
    public int batches;
    /** Viewport values captured at accept time for off-target passes. */
    public int[] viewportValues;
    /**
     * The game's clip rectangle and its enable bit, captured when this group was opened.
     * <p>
     * The scissor is command state and it is read where the group's rectangle becomes the Vulkan scissor - but it was
     * read from the *live* stub record at that point, so a group that spans a scissor change (the F3 overlay's list,
     * a scrolling panel) had its last rectangle applied to every batch in it. Captured here for the same reason the
     * fog and the state are: at group open the live state is the batch's own.
     */
    public int[] scissorBox;
    /** Whether the clip was enabled when this group was opened. */
    public boolean scissorEnabled;
    /**
     * Set by {@code -Dfacet.vulkan.probeHighlight} on the one group whose vertices were rewritten to opaque magenta.
     * <p>
     * The probe needs the fact at both ends: the close writes the poison, and the draw reads it back. A read-back that
     * still says magenta is what separates "the draw never reached the image" from "the vertices the draw read were not
     * the vertices the group was accepted with" - the frame arena hands the group a slice, and nothing had ever checked
     * that the slice still holds the batch by the time the command reads it.
     */
    public boolean probePoisoned;
    /**
     * Whether this group was closed while the {@code gui} bracket was open, stamped at the close site
     * only when the item-312 P0 census is on ({@code -Dfacet.vulkan.hudP0Frames}); always false with
     * the census off.
     * <p>
     * The census's flush fit identifies a gui window by the provenance of the groups it drains, not by
     * the bracket still being open when the flush runs: the HUD's groups are drained by the
     * frame-boundary flush after the bracket has closed, so a flush-time bracket read stamps the very
     * windows the fit exists to measure as not-gui (measured by leg-hud312: 300 frames, zero windows).
     * Captured at the close for the same reason as the fog and the state: at close the bracket state is
     * the batch's own.
     */
    public boolean closedInGuiSection;

    /**
     * Whether this group was closed while a UI bracket (the HUD overlay or an open screen) was open.
     * <p>
     * The {@link HudCensus} counterpart of {@link #closedInGuiSection}: the wider stamp exists
     * because the screen bracket postdates the item-312 census, whose population is the {@code gui}
     * bracket alone and must not change under it. Stamped only while the HUD census runs, beside the
     * gui stamp, under the same close-site bracket read.
     */
    public boolean closedInUiSection;

    /**
     * Whether this group was closed while a UI bracket was open - the S5-2 routing stamp.
     * <p>
     * The same close-site bracket read as {@link #closedInUiSection}, but unconditional: the
     * census stamps above are gated by their censuses (with the census off they are always
     * false, by design), while the Stage 5 stage 4 migration routes on this question in every
     * configuration - a group the batcher wave takes must be identifiable as UI-section
     * regardless of which diagnostics happen to be on. The bracket state itself is kept
     * unconditionally ({@code FramePassTimings.uiSectionActive}), so the stamp costs one
     * boolean read per close.
     */
    public boolean closedInUiBracket;

    /**
     * Whether this group's batches were submitted by the font-run sink
     * ({@code facet$submitFontRun}).
     * <p>
     * Font runs reach the group queue through the ordinary submission path, so without a
     * stamp a font group is indistinguishable at the draw from any other group of its
     * format. The S5-2 font migration identifies its population by this stamp, set at the
     * close from the backend's sink-in-flight flag - the same "stamped at the close, from
     * the state that was the batch's own" shape as the section stamps above.
     */
    public boolean fromFontRun;

    /**
     * {@return a hash of the group's viewport and scissor state}.
     * <p>
     * Two groups whose rectangles match can share one {@code vkCmdSetViewport}/{@code vkCmdSetScissor}, which is what
     * decides whether a run of groups is one command in the merge being measured.
     */
    public long viewportHash() {
        int[] viewport = this.viewportValues;
        long hash = 1469598103934665603L;
        if (viewport != null) {
            for (int i = 0; i < Math.min(4, viewport.length); i++) {
                hash = (hash ^ viewport[i]) * 1099511628211L;
            }
        }
        int[] clip = this.scissorBox;
        if (clip != null && this.scissorEnabled) {
            for (int i = 0; i < Math.min(4, clip.length); i++) {
                hash = (hash ^ clip[i]) * 1099511628211L;
            }
        }
        return hash;
    }

    /**
     * GL's polygon offset, captured when this group was opened.
     * <p>
     * The draw site used to read the live stub record, but vanilla brackets the break overlay with
     * {@code preRenderDamagedBlocks}/{@code postRenderDamagedBlocks} (RenderGlobal:1914-1925): the offset is enabled
     * for the overlay's own draw calls and disabled again immediately after, so a group holding those batches but
     * flushed later read the disabled state and got no bias - the accept-vs-flush class BH-04/BH-05 fixed for the
     * colour and the lighting.
     */
    public float polygonOffsetFactor;
    public float polygonOffsetUnits;
    public boolean polygonOffsetEnabled;
    /** Frame and target-generation stamp: groups of a destroyed frame target must be retired, not drawn. */
    public GroupStamp stamp;
    /**
     * {@code glClear}s the game issued against this group's target after this group was queued.
     * <p>
     * A clear is an ordered command, not a state: the game's own ordering puts it after the draws already queued and
     * before the ones that follow, and the deferred model only holds that order if the clear rides the queue with the
     * draws. Attaching it to the last queued group of the same target places it at exactly that position when the
     * target's pass drains. A group that is retired rather than drawn still carries its clears into the pass - the
     * clear erases earlier content even when the group it followed is itself dropped.
     */
    public java.util.List<QueuedClear> postClears;
    /**
     * The submission sequence that must be confirmed before this group's mesh may be freed: tagged when the group is
     * retired with the highest submission that could still name its arena bytes. 0 means nothing in flight reads
     * them (the group never reached a submission) and the mesh may go immediately.
     */
    public long retireSequence;

    public ImmediateGroup(VulkanDynamicMesh mesh, float[] projection, float[] modelView, int formatId, int texture,
            long stateKey, int[] state, long target) {
        this.mesh = mesh;
        this.projection = projection;
        this.modelView = modelView;
        this.formatId = formatId;
        this.texture = texture;
        this.stateKey = stateKey;
        this.state = sharedState(state);
        this.target = target;
    }

    /** The last state array handed to a constructed group; render thread only. */
    private static int[] lastSharedState;

    /**
     * {@return the previous group's state array when {@code source} equals it, else a new copy}. Only without the
     * pool: a pooled group writes into its own array on reuse, which a shared array cannot allow. Consecutive groups
     * mostly differ in texture or matrix, not state, and the per-group copy was 3.5% of the client thread's allocation.
     */
    private static int[] sharedState(int[] source) {
        if (source == null) {
            return null;
        }
        int[] last = lastSharedState;
        if (last != null && java.util.Arrays.equals(last, source)) {
            return last;
        }
        last = source.clone();
        lastSharedState = last;
        return last;
    }

    static long poolRecycled;
    static long poolCreated;
    static long poolReused;

    /** {@return a group initialised as if freshly constructed} */
    public static ImmediateGroup obtain(VulkanDynamicMesh mesh, float[] projection, float[] modelView, int formatId,
            int texture, long stateKey, int[] state, long target) {
        return new ImmediateGroup(mesh, projection, modelView, formatId, texture, stateKey, state, target);
    }

    /** Releases a retired group's geometry lease. */
    public static void recycle(ImmediateGroup group) {
        if (group == null) {
            return;
        }
        if (group.geometryLease != null) {
            group.geometryLease.close();
            group.geometryLease = null;
        }
    }
}

/**
 * A {@code glClear} a group carries, to be replayed inside the pass right after the group's draws.
 * <p>
 * The mask is GL's own buffer mask (0x4000 colour, 0x0100 depth); the colour and depth are the values the game had
 * latched when it issued the clear, not whatever the stub state says at record time.
 */
final class QueuedClear {
    final int mask;
    final float[] rgba;
    final double depth;
    /**
     * The glColorMask channel mask (R=1, G=2, B=4, A=8) the clear was issued under. It rides
     * the clear itself - not the ClearState reservation, which is spent at record time while
     * the group is still queued - so the discard rescue and the in-pass replay both still
     * know it. The buffer mask cannot carry it: a partial mask still names the colour buffer.
     */
    final int channelMask;

    QueuedClear(int mask, float[] rgba, double depth) {
        this(mask, rgba, depth, 0xF);
    }

    QueuedClear(int mask, float[] rgba, double depth, int channelMask) {
        this.mask = mask;
        this.rgba = rgba;
        this.depth = depth;
        this.channelMask = channelMask;
    }
}

/**
 * The frame, target generation and world a group was accepted under.
 * <p>
 * A frame target replacement destroys the render pass and pipeline a stale group was built for, so drawing it would
 * bind the wrong thing; {@code targetGeneration} lets the draw side retire such a group instead. {@code meshBorrowed}
 * keeps the retire path from freeing a mesh that belongs to a lender (captured model meshes are drawn every frame).
 * <p>
 * {@code worldEpoch} is the same idea one lifetime up: a queued group can outlive its world, and the world teardown
 * releases the model meshes that a captured model group's mesh is borrowed from. {@code targetGeneration} says nothing
 * about that, and waiting for GPU idle ends GPU-side use rather than CPU-side ownership, so a group whose world is
 * gone is retired without being drawn.
 */
final class GroupStamp {
    long frameId;
    int targetGeneration;
    /** {@code true} when the mesh belongs to someone else and must not be freed when the group retires. */
    boolean meshBorrowed;
    /** The world the group was accepted in; a group from an older world must never be drawn. */
    int worldEpoch;

    GroupStamp(long frameId, int targetGeneration, boolean meshBorrowed, int worldEpoch) {
        this.frameId = frameId;
        this.targetGeneration = targetGeneration;
        this.meshBorrowed = meshBorrowed;
        this.worldEpoch = worldEpoch;
    }

    static GroupStamp obtain(long frameId, int targetGeneration, boolean meshBorrowed, int worldEpoch) {
        return new GroupStamp(frameId, targetGeneration, meshBorrowed, worldEpoch);
    }

    static void recycle(GroupStamp stamp) {
    }
}

/** The pipeline and descriptor a closed group was prepared to draw with. */
final class PreparedImmediate {
    final Object pipeline;
    final long descriptor;
    /**
     * The sampled wrapper's {@code key()} (view + generation) at prepare time, or 0 for an untextured group.
     * <p>
     * A group can outlive the texture it was prepared with: the wrapper is retired when the renderer replaces the image
     * (the measured case is {@code glTexture=22} unpublished at frame 0, moments after the group was enqueued), and the
     * descriptor then names a view that has been destroyed. Drawing it is not a missing batch but a device-lost class
     * failure, so the draw site compares this key against the registry's current wrapper and re-prepares the descriptor
     * when it has moved.
     */
    final long textureKey;

    PreparedImmediate(Object pipeline, long descriptor) {
        this(pipeline, descriptor, 0L);
    }

    PreparedImmediate(Object pipeline, long descriptor, long textureKey) {
        this.pipeline = pipeline;
        this.descriptor = descriptor;
        this.textureKey = textureKey;
    }
}
