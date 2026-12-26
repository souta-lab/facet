package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.soutalab.facet.vulkan.hal.VulkanDynamicRendering;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineColorBlendAttachmentState;
import org.lwjgl.vulkan.VkPipelineColorBlendStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDepthStencilStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineDynamicStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineInputAssemblyStateCreateInfo;
import org.lwjgl.vulkan.VkDescriptorImageInfo;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRasterizationStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPipelineVertexInputStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineViewportStateCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkVertexInputAttributeDescription;
import org.lwjgl.vulkan.VkVertexInputBindingDescription;

import java.nio.ByteBuffer;
import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The ITEM family's only pipeline form since Stage 5 stage 6: {@code POSITION_TEX_COLOR_NORMAL}
 * vertices whose per-group block comes from the draw records at set 1, with set 0 the
 * per-texture (and, for the lit variant, light-map) pair this class's descriptor machinery
 * builds.
 * <p>
 * This class is the record-reading twin the family's deleted per-group class grew through
 * its {@code createRecords} factory, separated into its own class when the per-group
 * form was deleted (stage 6 slice S6-b): the records form is no longer a variant of anything
 * - it is the family. The old factory forced the lit variant; this class builds both, because
 * stage 6's population includes the unlit groups the per-group path used to draw. The unlit
 * form pairs the shared record-reading textured shaders with this family's own attribute
 * layout (colour at 12, texture coordinates at 16 - the reverse of the textured family's
 * order, which the shader cannot see because it reads locations, not offsets); the lit form
 * keeps the lit record-reading vertex and the lit fragment, whose alpha and combine terms
 * still arrive by push constant - the batch draw sink pushes them per entry from the record
 * bytes, exactly as it does for the colour family.
 * <p>
 * Threading: render thread only (creation also runs on the pipeline prewarm thread, as every
 * immediate family's does, through {@link ImmediateRecordsPipelines}).
 */
public final class VulkanImmediateItemRecordsPipeline {
    /**
     * The ITEM layout: 3 floats position, 4 unsigned bytes colour, 2 floats texture coordinates, 3 signed bytes
     * normal and one padding byte - colour at offset 12, texture at 16, normal at 24. The normal is part of the
     * stride but not of the vertex input description, because the shader does not read it - Vulkan only requires the
     * attributes the shader consumes.
     */
    public static final int VERTEX_BYTES = 28;
    // 116, not 132: projection 64 + the model view's three affine columns 48 + alpha reference 4, all
    // inside the 128 bytes Vulkan guarantees (audit S19).
    // BH-30: the unlit variant pairs the shared immediate_tex_color pair, whose block now declares the fog region up
    // to byte 207. A 128-byte range would make the shader's block exceed the declared range (VUID on the push range),
    // so the unlit range grows to the 208 the shared layout needs; the lit range is unchanged at 216.
    private static final int PUSH_CONSTANT_BYTES = 208;


    /** Bounded census of the layout a descriptor is actually written with, for VUID-vkCmdDraw-None-09600. */
    private static int descLayoutLogs;
    private static int itemDescLogs;

    /**
     * One bounded FACET_ITEM_DESC line per newly created descriptor set, under the textureDiagnostics probe:
     * the log-side proof of which view/sampler handle a presented frame actually descriptorised, to be matched
     * against the FACET_SAMPLER lines of the same run (LEG444 design).
     */
    private static void facet$noteItemDesc(VulkanGlTexture texture) {
        if (!org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.textureDiagnostics")) {
            return;
        }
        if (!VulkanDiagnostics.withinLimit(itemDescLogs++, 128)) {
            return;
        }
        System.out.println("[Facet] FACET_ITEM_DESC obj=" + Integer.toHexString(System.identityHashCode(texture))
                + " size=" + texture.width() + "x" + texture.height()
                + " view=" + Long.toHexString(texture.view())
                + " sampler=" + Long.toHexString(texture.sampler())
                + " maxLod=" + texture.samplerMaxLod()
                + " key=" + Long.toHexString(texture.key()));
        // q-0448: the descriptor's own texture object is the one place the real image can be read back;
        // once per texture key, dump its device image level 0 (realimg- tiles) beside this line.
        if (REAL_IMAGE_DUMPED_KEYS.add(texture.key())) {
            texture.facet$dumpRealImageLevel0();
        }
    }

    /** Texture keys whose real image has already been dumped this run (q-0448, once per key). */
    private static final java.util.Set<Long> REAL_IMAGE_DUMPED_KEYS =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Read-only bind census for defect-1 discrimination 12 (q-facet-v040-0462): under the
     * textureDiagnostics probe, each newly written ITEM descriptor set names the texture key, view and
     * sampler handle it was written with, so a leg can match the handle against the FACET_SAMPLER
     * creation line (which now also prints its handle) and read the bound sampler's creation-time
     * filters directly instead of inferring them. Bounded like the other censuses here.
     */
    private static final boolean ITEM_BIND_DIAGNOSTICS =
            org.soutalab.facet.core.FacetDebugFlags.probeBool("facet.vulkan.textureDiagnostics");
    private static int itemBindLogs;

    static void facet$noteItemBind(VulkanGlTexture texture, boolean lit) {
        if (!ITEM_BIND_DIAGNOSTICS || texture == null || itemBindLogs >= 64) {
            return;
        }
        itemBindLogs++;
        System.out.println("[Facet] FACET_ITEM_BIND lit=" + lit
                + " size=" + texture.width() + "x" + texture.height()
                + " view=" + Long.toHexString(texture.view())
                + " sampler=" + Long.toHexString(texture.sampler())
                + " maxLod=" + texture.samplerMaxLod()
                + " key=" + texture.key());
    }

    /** Prints the layout of the descriptor write about to be issued, bounded, so the offending write names itself. */
    static void facet$noteDescWrite(org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer write, long image) {
        if (descLayoutLogs >= 24 || write == null || write.remaining() == 0) {
            return;
        }
        org.lwjgl.vulkan.VkDescriptorImageInfo.Buffer images = write.get(0).pImageInfo();
        int layout = images == null ? -1 : images.get(0).imageLayout();
        descLayoutLogs++;
        String name = layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_GENERAL ? "GENERAL"
                : layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL ? "SHADER_READ_ONLY"
                : layout == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL ? "TRANSFER_DST"
                : Integer.toString(layout);
        System.out.println("[Facet] FACET_DESC_WRITE layout=" + name + " image=0x" + Long.toHexString(image)
                + " view=" + (images == null ? "0" : Long.toHexString(images.get(0).imageView())) + " images="
                + (images == null ? 0 : images.remaining()));
    }

    /**
     * The lit variant's block: the shared 128 plus five vec4 - two model-space light directions, the scene ambient,
     * and each light's diffuse - plus the light-map coordinate pair at 208 and the fog block at 224/240, matching the
     * layout {@code immediate_tex_color_lit.vert} declares. The block is the one place the world light level can travel
     * for this batch: the ITEM layout's vertices carry position, texture, colour and normal, and no light coordinate.
     * <p>
     * 256, not 216: the fog block is the fix that ended this family's exemption from fog, and it needs the two vec4 past
     * the light coordinate. 216..223 stays free because the record-reading path stores its bindless texture index
     * there. The block is therefore exactly the 256 bytes Vulkan 1.4 guarantees, and the device contract in
     * {@code VulkanContext} names that number, so a narrower device is skipped at selection rather than failing inside
     * pipeline creation. Only the vertex stage reads the fog: it hands the fragment stage a flat pair, which is how the
     * record-reading variant's per-draw fog reaches it too.
     */
    private static final int PUSH_CONSTANT_BYTES_LIT = 256;

    /**
     * The narrow form's range: on a device below {@link #PUSH_CONSTANT_BYTES_LIT} the fragment stages declare at
     * most the shared 128-byte head - the lit fragment reads nothing past offset 124 (its fog arrives as varyings)
     * and the unlit records fragment declares no push block at all - so the range and the per-entry push both cap
     * at the 128 bytes Vulkan guarantees, and the lighting payload stays where it already lives: in the record.
     */
    private static final int PUSH_CONSTANT_FALLBACK_BYTES = 128;

    /**
     * {@return the lit variant's declared push range}, for the layout test that holds the shader's explicit offsets to
     * it: a range shorter than the block a stage declares is a pipeline-creation error, and the fog block at 224/240 is
     * what moved this number.
     */
    static int facet$pushBytesLit() {
        return PUSH_CONSTANT_BYTES_LIT;
    }

    private final VulkanContext context;
    private final int colorFormat;
    private final int depthFormat;
    /**
     * How many colour attachments the pass this pipeline is built against attaches. The blend state is
     * replicated once per attachment when the pipeline is created - the mod-program multi-target form,
     * because GL has one blend state for all draw buffers and the per-buffer form is not captured. One
     * is every pass this family was built against before multi-target targets existed; a factory that
     * builds for such a target sets this before the build, the way the variant fields are set.
     */
    private int colorAttachments = 1;
    /** When the vertex stage runs the fixed-function lighting eval and the normal attribute is real input. */
    private final boolean lit;
    /**
     * When the vertex stage applies the light map alone, with no lighting eval (item 29 (b)):
     * an unlit batch offered inside a light-map-enabled bracket - the first-person hand - is
     * modulated by the world light level in real GL, and the plain unlit form's missing
     * sample presented it full-bright. The descriptor is the lit form's pair and the
     * fragment is the lit family's; the vertex input stays the unlit three attributes,
     * because there is no normal eval to feed.
     */
    private final boolean lightmapOnly;

    /**
     * Descriptor sets this family has allocated, process-wide.
     * <p>
     * Its own counter rather than the textured family's: the summary prints one census entry per family (audit B11),
     * and incrementing the textured pipeline's static from here made "texture" a name for two families and hid which
     * one the sets belonged to.
     */
    public static final java.util.concurrent.atomic.AtomicLong DESCRIPTOR_SETS_ALLOCATED =
            new java.util.concurrent.atomic.AtomicLong();

    private long pipelineLayout = VK_NULL_HANDLE;
    private long pipeline = VK_NULL_HANDLE;
    private long descriptorSetLayout = VK_NULL_HANDLE;
    /**
     * Every descriptor pool this pipeline has allocated sets from, oldest first; all are destroyed in {@link #delete()}.
     * <p>
     * The item family had {@code maxSets(8192)} with {@code descriptorCount(64)} per set: the descriptor count is the
     * real bound, so it could allocate 64 sets and no more - the same audit-B03 lifetime as the textured pipeline,
     * with a larger-looking constant hiding it. The pools now grow on demand like that one, and the growth is counted
     * in the shared {@link VulkanImmediateTextureRecordsPipeline#descriptorPoolSummary()} line.
     */
    private final java.util.List<Long> descriptorPools = new java.util.ArrayList<Long>();
    private long descriptorSet = VK_NULL_HANDLE;

    // Primitive long keys, as in the texture family: one lookup per immediate batch.
    /** Sets this pipeline has retired from its cache to make room; counted, never silently dropped. */
    private int descriptorSetsRetired;
    /** Sets this pipeline has handed back to their pools through the completion-gated free. */
    private int descriptorSetsFreed;
    /**
     * Retired sets with the pool each belongs to, awaiting the completion-gated free that returns them.
     * <p>
     * This list used to be dead weight: nothing ever added to it, the cache had no eviction at all, and pool
     * consumption grew monotonically with distinct texture keys until the 64-pool ceiling refused every later
     * item batch (audit-vulkan-core D2, the item family's shape of it). Now a cache miss evicts the eldest
     * entries into this store, and a full batch is handed to {@link VulkanContext#facet$retireCleanup} -
     * OPT-04's completion basis. {@link #delete()} advances {@link #descriptorFreeGeneration} so a batch still
     * queued when its pools are destroyed drops itself instead of freeing into a dead pool.
     */
    private final RetiredDescriptorSets retiredSets = new RetiredDescriptorSets();
    /** The pool each live cached set was allocated from, so a retired set can be handed back to its own pool. */
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap poolByDescriptorSet =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();
    /** The pool the most recent successful allocation came from; read by the descriptor lookups once per miss. */
    private long lastAllocationPool;
    /** Advanced by {@link #delete()}; a queued descriptor free that sees a newer value owns nothing any more. */
    private long descriptorFreeGeneration;
    /** How many retired sets one completion-gated free hands back at a time. */
    private static final int RETIRED_FREE_BATCH = 32;
    /** Insertion order of the cached keys, so a miss can evict the eldest; the textured family's ring, same size. */
    private final long[] insertionOrderRing = new long[DESCRIPTOR_CACHE_LIMIT * 2];
    private int insertionOrderHead;
    private int insertionOrderTail;
    private int insertionOrderCount;

    /** The key and set of the last lookup, so a run of batches on one texture skips the map. */
    private long lastDescriptorKey = -1L;
    private long lastDescriptorSet;
    private long descriptorSlotHits;

    /**
     * Answered instead of a set when a new one has to be written and the textures' uploads are not issued yet.
     * <p>
     * The client thread prepares groups while the full-frame worker rebuilds the sets of queued ones, so everything
     * about the cache and its pools is done under the monitor of {@link #setsByTextureView}. Vulkan asks the same for
     * a pool: allocating from it and freeing into it must not overlap.
     */
    private static final long ISSUE_UPLOADS_FIRST = -1L;
    private final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap setsByTextureView =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

    private final VulkanColorBlendState colorBlend;
    /** The records set layout, owned by {@link InstanceDataStore}; this pipeline only references it. */
    private long recordsLayout = VK_NULL_HANDLE;
    /** Set 0 layout of the bindless texture array, when this variant samples through it instead of one texture. */
    private long arrayLayout = VK_NULL_HANDLE;
    private boolean arrayRecords;
    private boolean noDiscard;
    private final boolean depthTest;
    private final boolean depthWrite;
    private final int cull;
    /** The encoded polygon mode this pipeline baked (#1822); see {@link VulkanPolygonModeState}. */
    private final int polygonMode;
    /** The encoded logic op this pipeline baked (#1822); see {@link VulkanLogicOpState}. */
    private final int logicOp;
    /** The Vulkan compare op the mirrored {@code glDepthFunc} mapped to. */
    private final int depthCompareOp;

    private VulkanImmediateItemRecordsPipeline(VulkanContext context, int colorFormat, int depthFormat, VulkanColorBlendState colorBlend,
                                           boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp,
                                           int depthCompareOp, boolean lit, boolean lightmapOnly, long recordsSetLayout) {
        this.context = context;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        this.colorBlend = colorBlend;
        this.depthTest = depthTest;
        this.depthWrite = depthWrite;
        this.cull = cull;
        this.polygonMode = polygonMode;
        this.logicOp = logicOp;
        this.depthCompareOp = depthCompareOp;
        this.lit = lit;
        this.lightmapOnly = lightmapOnly;
        this.recordsLayout = recordsSetLayout;
    }

    /**
     * Creates the family's pipeline for one drawing state: the blend factors, blend equations
     * and colour write mask the batch was captured under (BH-07, BH-10), the depth test and its
     * write mask, and face culling, with the block taken from the records buffer at set 1.
     * These bake into the pipeline object, which is why the immediate path caches one per state
     * instead of forcing every batch through a single hardcoded combination.
     * <p>
     * The lit variant: the ITEM format's trailing normal stops being padding - it becomes the
     * attribute the fixed-function eval shades by, and the block grows to carry the light
     * directions, ambient and diffuse. The unlit variant is the same layout without the eval.
     */
    public static VulkanImmediateItemRecordsPipeline create(VulkanContext context, int colorFormat, int depthFormat,
                            VulkanColorBlendState colorBlend, boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp,
                            int depthCompareOp, boolean lit, boolean lightmapOnly, long recordsSetLayout, int colorAttachments) {
        if (context == null || colorFormat == VK_FORMAT_UNDEFINED) {
            throw new IllegalArgumentException("context and color format must be set");
        }
        if (colorBlend == null) {
            throw new IllegalArgumentException("colorBlend must be set");
        }
        if (recordsSetLayout == VK_NULL_HANDLE) {
            throw new IllegalStateException("the records pipeline needs the records set layout");
        }
        VulkanImmediateItemRecordsPipeline result = new VulkanImmediateItemRecordsPipeline(context, colorFormat, depthFormat,
                colorBlend, depthTest, depthWrite, cull, polygonMode, logicOp, depthCompareOp, lit, lightmapOnly, recordsSetLayout);
        result.colorAttachments = Math.max(1, colorAttachments);
        // BH-20: same transaction as the textured family - a failure in the pipeline stage used to leave the
        // descriptor set layout and the pipeline layout behind, since the half-built object is never returned and
        // never deleted.
        try {
            result.createPipelineLayout();
            result.createPipeline();
        } catch (RuntimeException | LinkageError error) {
            VulkanImmediateTextureRecordsPipeline.BUILD_ROLLBACKS.incrementAndGet();
            result.delete();
            throw error;
        }
        return result;
    }

    /**
     * Creates the bindless array twin of an already-built ITEM records pipeline: copies every
     * state carrier (render pass, blend, depth, cull, compare op, lit bit, records layout,
     * colour attachments) and binds the shared {@code BindlessDescriptorArray} at set 0. Neither
     * the unlit nor the lit array twin declares a push-constant block (all fragment terms arrive
     * as flat varyings off the record).
     */
    static VulkanImmediateItemRecordsPipeline create(
            VulkanContext context, int colorFormat, int depthFormat, VulkanColorBlendState colorBlend,
            boolean depthTest, boolean depthWrite, int cull, int polygonMode, int logicOp, int depthCompareOp, boolean lit,
            boolean lightmapOnly, long recordsSetLayout, int colorAttachments, boolean noDiscard) {
        VulkanImmediateItemRecordsPipeline result = new VulkanImmediateItemRecordsPipeline(
                context, colorFormat, depthFormat, colorBlend, depthTest, depthWrite,
                cull, polygonMode, logicOp, depthCompareOp, lit, lightmapOnly, recordsSetLayout);
        result.colorAttachments = Math.max(1, colorAttachments);
        result.noDiscard = noDiscard;
        try {
            result.createPipelineLayout();
            result.createPipeline();
        } catch (RuntimeException | LinkageError error) {
            VulkanImmediateTextureRecordsPipeline.BUILD_ROLLBACKS.incrementAndGet();
            result.delete();
            throw error;
        }
        return result;
    }

    public static VulkanImmediateItemRecordsPipeline createArrayLike(
            VulkanImmediateItemRecordsPipeline like, long arraySetLayout) {
        if (like == null || arraySetLayout == VK_NULL_HANDLE) {
            throw new IllegalArgumentException("like and arraySetLayout must be set");
        }
        VulkanImmediateItemRecordsPipeline result = new VulkanImmediateItemRecordsPipeline(
                like.context, like.colorFormat, like.depthFormat, like.colorBlend, like.depthTest, like.depthWrite,
                like.cull, like.polygonMode, like.logicOp, like.depthCompareOp, like.lit, like.lightmapOnly, like.recordsLayout);
        result.colorAttachments = like.colorAttachments;
        result.noDiscard = like.noDiscard;
        result.arrayRecords = true;
        result.arrayLayout = arraySetLayout;
        try {
            result.createPipelineLayout();
            result.createPipeline();
        } catch (RuntimeException | LinkageError error) {
            VulkanImmediateTextureRecordsPipeline.BUILD_ROLLBACKS.incrementAndGet();
            result.delete();
            throw error;
        }
        return result;
    }

    /** {@return whether this ITEM records pipeline can produce a bindless array twin}. */
    public boolean facet$bindlessArrayEligible() {
        return !this.arrayRecords;
    }

    /** {@return whether this variant samples the light map and carries the light-map term}. */
    public boolean lit() {
        return this.lit;
    }

    /** {@return whether this variant applies the light map alone, with no lighting eval (item 29 (b))}. */
    public boolean lightmapOnly() {
        return this.lightmapOnly;
    }

    /** {@return this pipeline's Vulkan handle, or 0 when it has none} (the batch draw sink binds it directly). */
    public long facet$handle() {
        return this.pipeline;
    }

    /**
     * The front face this pipeline's rasterizer baked, from its captured cull state. The pipeline
     * declares VK_DYNAMIC_STATE_FRONT_FACE (P21), so the value is only the base: the recorder's
     * issuer inverts it while the draw target is the borrowed present image.
     */
    public int facet$frontFace() {
        return VulkanCullState.vkFrontFace(this.cull);
    }

    /** {@return this pipeline's layout handle} (the batch draw sink binds descriptor sets against it). */
    public long facet$pipelineLayout() {
        return this.pipelineLayout;
    }

    /** {@return the blend state this pipeline was built with}. */
    public VulkanColorBlendState facet$colorBlend() {
        return this.colorBlend;
    }

    /** {@return whether face culling is on}. */
    public boolean facet$culls() {
        return VulkanCullState.culls(this.cull);
    }

    /** {@return the encoded cull state (enable, face and winding) this pipeline was built with}. */
    public int facet$cullState() {
        return this.cull;
    }

    /** {@return the depth compare op this pipeline was built with}. */
    public int facet$depthCompareOp() {
        return this.depthCompareOp;
    }

    /** {@return whether this pipeline writes depth}. */
    public boolean facet$depthWrites() {
        return this.depthWrite;
    }

    /** {@return whether this pipeline tests depth}. */
    public boolean facet$depthTests() {
        return this.depthTest;
    }

    /** {@return whether this pipeline blends}. */
    public boolean facet$blends() {
        return this.colorBlend != null && this.colorBlend.facet$blends();
    }

    /** {@return the push range this pipeline's layout declares}, so the draw clamps a wider shared block. */
    public int pushBytes() {
        if (this.arrayRecords) {
            return 0;
        }
        if (this.context.facet$pushConstantFallback()) {
            return PUSH_CONSTANT_FALLBACK_BYTES;
        }
        return this.lit || this.lightmapOnly ? PUSH_CONSTANT_BYTES_LIT : PUSH_CONSTANT_BYTES;
    }

    /**
     * The per-draw bind timings of the deleted per-group draw path
     * ({@code -Dfacet.vulkan.bindTimings=true} was their collection switch). Their writers
     * were that path's {@code draw} methods; the counters stay as this family's report surface
     * ({@code FrameStatsReport} reads them), reading zero deltas now that the binds they timed
     * are the batch sink's and the direct fallback's, which keep their own accounts.
     */
    public static long ITEM_PIPELINE_NANOS;
    public static long ITEM_DESCRIPTOR_NANOS;
    public static long ITEM_VIEW_NANOS;
    public static long ITEM_PUSH_NANOS;
    public static long ITEM_MESH_NANOS;

    public int vertexBytes() {
        return VERTEX_BYTES;
    }

    /**
     * {@return the descriptor set that samples the given texture}, creating and writing it on first use.
     * <p>
     * Each texture gets its own set, written **before** it is ever bound, because updating a set that a recording
     * command buffer has already bound is invalid without {@code UPDATE_AFTER_BIND} - and the validation layer said so
     * precisely: "VkDescriptorSet was destroyed or updated without UPDATE_AFTER_BIND", after which every following
     * command in that buffer failed with "commandBuffer must be in the recording state". Returns 0 when the pool is
     * exhausted, so the caller refuses the batch instead of drawing with a stale binding.
     */
    public long descriptorSetFor(VulkanGlTexture texture) {
        synchronized (this.setsByTextureView) {
            long set = facet$lookUpOrWrite(texture, false);
            if (set != ISSUE_UPLOADS_FIRST) {
                return set;
            }
        }
        // Outside the lock: issuing uploads can wait for staging space another thread still holds.
        try {
            texture.facet$issueQueuedUploads();
        } catch (RuntimeException | LinkageError error) {
            if (this.context.facet$isDeviceLost()) {
                throw error;
            }
            return 0L;
        }
        synchronized (this.setsByTextureView) {
            return facet$lookUpOrWrite(texture, true);
        }
    }

    private long facet$lookUpOrWrite(VulkanGlTexture texture, boolean uploadsIssued) {
        if (this.descriptorPools.isEmpty() || texture == null) {
            return 0L;
        }
        if (texture.view() == 0L) {
            // Same rule as the texture pipeline: a released view is refused by name rather than written into a
            // descriptor. Measured failure of the other choice: `u_Texture is using imageView VkImageView 0x0` followed
            // by VK_ERROR_DEVICE_LOST, which ends the session rather than one batch.
            VulkanImmediateTextureRecordsPipeline.ZERO_VIEW_REFUSALS++;
            return 0L;
        }
        if (texture.key() == this.lastDescriptorKey && this.lastDescriptorSet != 0L) {
            this.descriptorSlotHits++;
            return this.lastDescriptorSet;
        }
        // Long2LongOpenHashMap answers 0 for an absent key and no real set is 0, so one lookup replaces the
        // containsKey-then-get pair this used to pay for every textured group.
        long cached = this.setsByTextureView.get(texture.key());
        if (cached != 0L) {
            this.lastDescriptorKey = texture.key();
            this.lastDescriptorSet = cached;
            return cached;
        }
        if (!uploadsIssued) {
            return ISSUE_UPLOADS_FIRST;
        }
        facet$evictEldestDescriptorSets();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long set = allocateDescriptorSet(stack);
            if (set == 0L) {
                return 0L;
            }
            VkDescriptorImageInfo.Buffer image = VkDescriptorImageInfo.calloc(1, stack);
            image.get(0).imageLayout(texture.samplingLayout())
                    .imageView(texture.view())
                    .sampler(texture.sampler());
            org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer write =
                    org.lwjgl.vulkan.VkWriteDescriptorSet.calloc(1, stack);
            write.get(0).sType$Default()
                    .dstSet(set)
                    .dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(image);
            facet$noteDescWrite(write, texture.image());
            VulkanDescriptorWrites.note(write, "VulkanImmediateItemRecordsPipeline", texture.image());
            vkUpdateDescriptorSets(this.context.device(), write, null);
            facet$noteItemDesc(texture);
            facet$noteItemBind(texture, false);
            this.setsByTextureView.put(texture.key(), set);
            this.poolByDescriptorSet.put(set, this.lastAllocationPool);
            facet$noteCachedKey(texture.key());
            this.lastDescriptorKey = texture.key();
            this.lastDescriptorSet = set;
            VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_KEYS_CACHED.incrementAndGet();
            return set;
        } catch (RuntimeException | LinkageError error) {
            if (this.context.facet$isDeviceLost()) {
                throw error;
            }
            return 0L;
        }
    }

    /**
     * {@return the descriptor set that samples the batch's texture and the light map}, for the lit variant.
     * <p>
     * The key is the pair of {@link VulkanGlTexture#key()}s, and that is what makes it safe across a refresh: a key
     * folds in the view handle *and the generation*, which is bumped when the image view or the sampler is rebuilt
     * ({@code VulkanGlTexture} lines 1905, 1945, 2129). A set written before a rebuild therefore cannot be served
     * afterwards - the old key is simply never looked up again - and the light map, which is re-uploaded every few
     * frames, invalidates exactly the sets that named its previous view.
     * <p>
     * A wrapper whose view has been released is refused by name ({@code ZERO_VIEW_REFUSALS}) rather than written into
     * a descriptor: a zero view is the measured `imageView 0x0 is invalid or has been destroyed` ->
     * {@code VK_ERROR_DEVICE_LOST} chain, which ends the session rather than one batch. Returns 0, which the caller
     * turns into a named refusal; under the GL-less window a refused batch is drawn by nobody, and that is the honest
     * outcome while the wrapper has no view.
     */
    public long descriptorSetFor(VulkanGlTexture texture, VulkanGlTexture lightmap) {
        synchronized (this.setsByTextureView) {
            long set = facet$lookUpOrWrite(texture, lightmap, false);
            if (set != ISSUE_UPLOADS_FIRST) {
                return set;
            }
        }
        // Outside the lock: issuing uploads can wait for staging space another thread still holds.
        try {
            texture.facet$issueQueuedUploads();
            lightmap.facet$issueQueuedUploads();
        } catch (RuntimeException | LinkageError error) {
            if (this.context.facet$isDeviceLost()) {
                throw error;
            }
            return 0L;
        }
        synchronized (this.setsByTextureView) {
            return facet$lookUpOrWrite(texture, lightmap, true);
        }
    }

    private long facet$lookUpOrWrite(VulkanGlTexture texture, VulkanGlTexture lightmap, boolean uploadsIssued) {
        if (!(this.lit || this.lightmapOnly) || lightmap == null || texture == null || this.descriptorPools.isEmpty()) {
            return 0L;
        }
        if (texture.view() == 0L) {
            VulkanImmediateTextureRecordsPipeline.ZERO_VIEW_REFUSALS++;
            return 0L;
        }
        if (lightmap.view() == 0L || lightmap.sampler() == 0L) {
            // The light map is refreshed every few frames and a mirror mid-rebuild has no view yet. Binding it would be
            // the device-lost path; refusing costs the batch's world-light term for as long as the rebuild lasts, and
            // the counter says how often that happened.
            VulkanImmediateTextureRecordsPipeline.ZERO_VIEW_REFUSALS++;
            if (VulkanImmediateTextureRecordsPipeline.ZERO_VIEW_REFUSALS <= 4) {
                System.out.println("[Facet] FACET_ZERO_VIEW_REFUSAL key=0x"
                        + Long.toHexString(lightmap.key()) + " size=" + lightmap.width() + "x"
                        + lightmap.height() + " (the light map's view has been released; the lit batch is refused"
                        + " rather than binding a zero view)");
            }
            return 0L;
        }
        long descriptorKey = (texture.key() * 31L) + lightmap.key();
        if (descriptorKey == this.lastLitDescriptorKey && this.lastLitDescriptorSet != 0L) {
            return this.lastLitDescriptorSet;
        }
        long cachedSet = this.setsByTextureView.get(descriptorKey);
        if (cachedSet != 0L) {
            this.lastLitDescriptorKey = descriptorKey;
            this.lastLitDescriptorSet = cachedSet;
            return cachedSet;
        }
        if (!uploadsIssued) {
            return ISSUE_UPLOADS_FIRST;
        }
        facet$evictEldestDescriptorSets();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            long set = allocateDescriptorSet(stack);
            if (set == 0L) {
                return 0L;
            }
            VkDescriptorImageInfo.Buffer image = VkDescriptorImageInfo.calloc(1, stack);
            image.get(0).imageLayout(texture.samplingLayout())
                    .imageView(texture.view())
                    .sampler(texture.sampler());
            VkDescriptorImageInfo.Buffer lightImage = VkDescriptorImageInfo.calloc(1, stack);
            lightImage.get(0).imageLayout(lightmap.samplingLayout())
                    .imageView(lightmap.view())
                    .sampler(lightmap.sampler());
            org.lwjgl.vulkan.VkWriteDescriptorSet.Buffer write =
                    org.lwjgl.vulkan.VkWriteDescriptorSet.calloc(2, stack);
            write.get(0).sType$Default()
                    .dstSet(set)
                    .dstBinding(0)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(image);
            write.get(1).sType$Default()
                    .dstSet(set)
                    .dstBinding(1)
                    .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(1)
                    .pImageInfo(lightImage);
            facet$noteDescWrite(write, texture.image());
            VulkanDescriptorWrites.note(write, "VulkanImmediateItemRecordsPipeline", texture.image());
            vkUpdateDescriptorSets(this.context.device(), write, null);
            facet$noteItemDesc(texture);
            facet$noteItemBind(texture, true);
            this.setsByTextureView.put(descriptorKey, set);
            this.poolByDescriptorSet.put(set, this.lastAllocationPool);
            facet$noteCachedKey(descriptorKey);
            this.lastLitDescriptorKey = descriptorKey;
            this.lastLitDescriptorSet = set;
            VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_KEYS_CACHED.incrementAndGet();
            return set;
        } catch (RuntimeException | LinkageError error) {
            if (this.context.facet$isDeviceLost()) {
                throw error;
            }
            return 0L;
        }
    }

    /**
     * {@return whether {@code set} is still the descriptor set the cache holds for {@code key}}.
     * <p>
     * The textured family's query, asked of this family's own cache: a queued group's key can stand still while
     * its set dies - a run of misses on other textures evicts the entry (this cache's limit is the textured
     * family's 64), the set is retired, and the completion-gated free hands it back to its pool once the
     * submissions recorded so far complete, a gate that does not count the group's still unrecorded use. The
     * map is the authority: an evicted key is absent, and a key that missed again since names the replacement
     * set, never the retired one. For the lit variant the key is the pair key
     * {@code (texture.key() * 31) + lightmap.key()} this cache is keyed by, so the query is asked with the pair
     * key recomputed from the wrappers current at the draw: a light map refresh since the group was prepared
     * also answers false, which is correct - that set samples the previous light map and has to be rebuilt too.
     */
    public boolean facet$setStillCached(long set, long key) {
        synchronized (this.setsByTextureView) {
            return set != 0L && this.setsByTextureView.get(key) == set;
        }
    }

    private long lastLitDescriptorKey = -1L;
    private long lastLitDescriptorSet;

    /** Records a freshly cached key at the tail of the eviction ring; a full ring leaves the key unevictable. */
    private void facet$noteCachedKey(long key) {
        if (this.insertionOrderCount < this.insertionOrderRing.length) {
            this.insertionOrderRing[this.insertionOrderTail] = key;
            this.insertionOrderTail = (this.insertionOrderTail + 1) % this.insertionOrderRing.length;
            this.insertionOrderCount++;
        }
    }

    /**
     * Evicts the eldest cached sets until the cache is below its limit, retiring each with its pool.
     * <p>
     * A retired set is not freed here - the command buffers that recorded it may still be in flight, and OPT-04
     * makes GPU completion the only basis for releasing a resource - so it goes on the retired store, and a
     * full batch is handed to the completion-gated free. A slot cache naming an evicted set is dropped with it:
     * serving a set that is on its way back to its pool would be a use after free.
     */
    private void facet$evictEldestDescriptorSets() {
        while (this.setsByTextureView.size() >= DESCRIPTOR_CACHE_LIMIT && this.insertionOrderCount > 0) {
            long eldest = this.insertionOrderRing[this.insertionOrderHead];
            this.insertionOrderHead = (this.insertionOrderHead + 1) % this.insertionOrderRing.length;
            this.insertionOrderCount--;
            long removed = this.setsByTextureView.remove(eldest);
            if (removed != 0L) {
                this.descriptorSetsRetired++;
                if (removed == this.lastDescriptorSet) {
                    this.lastDescriptorKey = -1L;
                    this.lastDescriptorSet = 0L;
                }
                if (removed == this.lastLitDescriptorSet) {
                    this.lastLitDescriptorKey = -1L;
                    this.lastLitDescriptorSet = 0L;
                }
                long pool = this.poolByDescriptorSet.remove(removed);
                if (pool != 0L) {
                    this.retiredSets.add(pool, removed);
                    if (this.retiredSets.size() >= RETIRED_FREE_BATCH) {
                        facet$handOffRetiredSets();
                    }
                }
            }
        }
    }

    /**
     * Hands the retired sets to the completion-gated cleanup that frees them back into their pools.
     * <p>
     * A retired set's last recorded use belongs to a submission at or before the sequence current now, and
     * {@link VulkanContext#facet$retireCleanup} runs the free only once that sequence is confirmed complete -
     * the same basis {@link #delete()} destroys whole pools on. If this pipeline is deleted first, the
     * generation check drops the batch: its sets died with their pools and there is nothing left to free.
     */
    private void facet$handOffRetiredSets() {
        if (this.retiredSets.size() == 0) {
            return;
        }
        final java.util.Map<Long, long[]> byPool = this.retiredSets.drainGrouped();
        final long generation = this.descriptorFreeGeneration;
        final VulkanContext context = this.context;
        context.facet$retireCleanup("item.descriptorFree", () -> {
            if (generation != this.descriptorFreeGeneration) {
                return;
            }
            int freed = 0;
            // Per-chunk stack frames (q-facet-v040-1333): stack.longs copies the whole
            // retired array, so one frame for the drain grows with the backlog (8 B per set,
            // uncapped after a mass retire). vkFreeDescriptorSets consumes its copy at call
            // time, so freeing in bounded slices under fresh frames is equivalent.
            for (java.util.Map.Entry<Long, long[]> entry : byPool.entrySet()) {
                long[] sets = entry.getValue();
                for (int from = 0; from < sets.length; from += 512) {
                    int count = Math.min(512, sets.length - from);
                    try (MemoryStack stack = MemoryStack.stackPush()) {
                        java.nio.LongBuffer handles = stack.mallocLong(count);
                        handles.put(sets, from, count).flip();
                        int result;
                        synchronized (this.setsByTextureView) {
                            result = vkFreeDescriptorSets(context.device(),
                                    entry.getKey().longValue(), handles);
                        }
                        if (result == VK_SUCCESS) {
                            freed += count;
                        }
                    }
                }
            }
            this.descriptorSetsFreed += freed;
        });
    }

    /** {@return the descriptor cache's live, retired and freed counts, in the textured family's census shape}. */
    public String descriptorSetCensus() {
        return "descriptorSetsLive=" + this.setsByTextureView.size()
                + " descriptorSetsRetired=" + this.descriptorSetsRetired
                + " descriptorSetsAwaitingCompletion=" + this.retiredSets.size()
                + " descriptorSetsFreed=" + this.descriptorSetsFreed;
    }

    /**
     * Creates one more pool and appends it to {@link #descriptorPools}; the item family shares the textured family's
     * pool sizing and counters, because the failure it guards against is the same one (audit B03).
     *
     * @return the new pool, or {@link VK_NULL_HANDLE} when the pipeline has already grown to its limit
     */
    private long createDescriptorPool() {
        if (this.descriptorPools.size() >= DESCRIPTOR_POOL_LIMIT) {
            return VK_NULL_HANDLE;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            // Two samplers per lit set (texture and light map), one per unlit set.
            org.lwjgl.vulkan.VkDescriptorPoolSize.Buffer poolSize =
                    org.lwjgl.vulkan.VkDescriptorPoolSize.calloc(1, stack);
            poolSize.get(0).type(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                    .descriptorCount(DESCRIPTOR_SETS_PER_POOL * 2);
            org.lwjgl.vulkan.VkDescriptorPoolCreateInfo poolInfo =
                    org.lwjgl.vulkan.VkDescriptorPoolCreateInfo.calloc(stack).sType$Default()
                            // FREE so a retired set can be handed back individually once its last use has
                            // completed; without it a pool only ever fills.
                            .flags(VK_DESCRIPTOR_POOL_CREATE_FREE_DESCRIPTOR_SET_BIT)
                            .maxSets(DESCRIPTOR_SETS_PER_POOL).pPoolSizes(poolSize);
            LongBuffer poolHandle = stack.mallocLong(1);
            if (vkCreateDescriptorPool(this.context.device(), poolInfo, null, poolHandle) != VK_SUCCESS) {
                return VK_NULL_HANDLE;
            }
            this.descriptorPools.add(Long.valueOf(poolHandle.get(0)));
            VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_POOLS_CREATED.incrementAndGet();
            if (this.descriptorPools.size() > 1) {
                VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_POOL_GROWTHS.incrementAndGet();
                System.out.println("[Facet] FACET_IMMEDIATE_DESCRIPTORS item pipeline grew to "
                        + this.descriptorPools.size() + " pools: "
                        + VulkanImmediateTextureRecordsPipeline.descriptorPoolSummary());
            }
            return poolHandle.get(0);
        }
    }

    /**
     * {@return a descriptor set from one of this pipeline's pools, growing the pool list when every pool is
     * full}, or 0 when it cannot.
     * <p>
     * Pools are tried newest first, but every pool is tried: a retired set freed back into an older pool
     * leaves a slot only an all-pools search can reuse, and without the search the completion-gated free
     * would return slots nobody allocates from and the pool list would keep growing anyway.
     */
    private long allocateDescriptorSet(MemoryStack stack) {
        for (int round = 0; round < 2; round++) {
            for (int i = this.descriptorPools.size() - 1; i >= 0; i--) {
                Long pool = this.descriptorPools.get(i);
                org.lwjgl.vulkan.VkDescriptorSetAllocateInfo allocate =
                        org.lwjgl.vulkan.VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                                .descriptorPool(pool.longValue())
                                .pSetLayouts(stack.longs(this.descriptorSetLayout));
                LongBuffer handle = stack.mallocLong(1);
                if (vkAllocateDescriptorSets(this.context.device(), allocate, handle) == VK_SUCCESS) {
                    DESCRIPTOR_SETS_ALLOCATED.incrementAndGet();
                    this.lastAllocationPool = pool.longValue();
                    return handle.get(0);
                }
            }
            if (createDescriptorPool() == VK_NULL_HANDLE) {
                break;
            }
        }
        VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_ALLOCATION_FAILURES.incrementAndGet();
        return 0L;
    }

    /** Sets one pool holds and how many pools a pipeline may grow to, shared with the textured family. */
    private static final int DESCRIPTOR_SETS_PER_POOL = VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_SETS_PER_POOL;
    private static final int DESCRIPTOR_POOL_LIMIT = VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_POOL_LIMIT;
    /** How many live descriptor sets the cache keeps before evicting the eldest, shared with the textured family. */
    private static final int DESCRIPTOR_CACHE_LIMIT = VulkanImmediateTextureRecordsPipeline.DESCRIPTOR_CACHE_LIMIT;

    public void delete() {
        // Capture: the deferred teardown below must not destroy a pipeline this object is rebuilt into.
        long pipelineToDestroy = this.pipeline;
        long setLayoutToDestroy = this.descriptorSetLayout;
        long pipelineLayoutToDestroy = this.pipelineLayout;
        java.util.List<Long> poolsToDestroy = new java.util.ArrayList<Long>(this.descriptorPools);
        synchronized (this.setsByTextureView) {
            this.pipeline = VK_NULL_HANDLE;
            this.descriptorSetLayout = VK_NULL_HANDLE;
            this.pipelineLayout = VK_NULL_HANDLE;
            this.descriptorSet = VK_NULL_HANDLE;
            this.descriptorPools.clear();
            this.setsByTextureView.clear();
            this.poolByDescriptorSet.clear();
            // Any descriptor free still queued against these pools drops itself on this generation change: the sets
            // it names die with the pools destroyed below.
            this.descriptorFreeGeneration++;
            this.insertionOrderHead = 0;
            this.insertionOrderTail = 0;
            this.insertionOrderCount = 0;
            this.lastDescriptorKey = -1L;
            this.lastDescriptorSet = 0L;
            this.lastLitDescriptorKey = -1L;
            this.lastLitDescriptorSet = 0L;
            // Retired sets still awaiting their free are the pools' to release: the pool teardown below releases
            // them with every other set this pipeline allocated.
            this.retiredSets.clear();
        }
        if (this.context.facet$recordingOpen()) {
            // The open recording may have bound this pipeline and the sets of its pools; destroying either invalidates
            // it (leg uniEB names site=immediateitempipeline). Deferred to the frame boundary, where the frame's
            // recording has been ended and submitted.
            this.context.facet$retireCleanup("item.delete", () -> {
                if (pipelineToDestroy != VK_NULL_HANDLE) {
                    vkDestroyPipeline(this.context.device(), pipelineToDestroy, null);
                }
                for (int i = 0; i < poolsToDestroy.size(); i++) {
                    vkDestroyDescriptorPool(this.context.device(), poolsToDestroy.get(i).longValue(), null);
                }
                if (setLayoutToDestroy != VK_NULL_HANDLE) {
                    vkDestroyDescriptorSetLayout(this.context.device(), setLayoutToDestroy, null);
                }
                if (pipelineLayoutToDestroy != VK_NULL_HANDLE) {
                    vkDestroyPipelineLayout(this.context.device(), pipelineLayoutToDestroy, null);
                }
            });
            return;
        }
        if (pipelineToDestroy != VK_NULL_HANDLE) {
            vkDestroyPipeline(this.context.device(), pipelineToDestroy, null);
        }
        for (int i = 0; i < poolsToDestroy.size(); i++) {
            vkDestroyDescriptorPool(this.context.device(), poolsToDestroy.get(i).longValue(), null);
        }
        if (setLayoutToDestroy != VK_NULL_HANDLE) {
            vkDestroyDescriptorSetLayout(this.context.device(), setLayoutToDestroy, null);
        }
        if (pipelineLayoutToDestroy != VK_NULL_HANDLE) {
            vkDestroyPipelineLayout(this.context.device(), pipelineLayoutToDestroy, null);
        }
    }

    /** {@return how many colour attachments this pipeline's blend state was replicated for}. */
    public int facet$colorAttachments() {
        return this.colorAttachments;
    }

    private void createPipelineLayout() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            if (!this.arrayRecords) {
                // The lit variant samples the light map on a second binding, and it samples it in the *vertex* stage: the
                // fixed-function term it stands in for is a per-draw modulate, and the coordinate arrives as a push constant
                // (see LightmapCoordsMixin). A binding the layout does not declare is a shader-interface error, and one it
                // declares but the set does not fill is a descriptor error, so both variants get exactly theirs.
                org.lwjgl.vulkan.VkDescriptorSetLayoutBinding.Buffer binding =
                        org.lwjgl.vulkan.VkDescriptorSetLayoutBinding.calloc(this.lit || this.lightmapOnly ? 2 : 1, stack);
                int slot = 0;
                binding.get(slot++).binding(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                        .descriptorCount(1)
                        .stageFlags(this.lit || this.lightmapOnly ? (VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT)
                                : VK_SHADER_STAGE_FRAGMENT_BIT);
                if (this.lit || this.lightmapOnly) {
                    binding.get(slot++).binding(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER)
                            .descriptorCount(1)
                            .stageFlags(VK_SHADER_STAGE_VERTEX_BIT);
                }
                org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo layoutInfo =
                        org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo.calloc(stack).sType$Default()
                                .pBindings(binding);
                LongBuffer layoutHandle = stack.mallocLong(1);
                check(vkCreateDescriptorSetLayout(this.context.device(), layoutInfo, null, layoutHandle),
                        "vkCreateDescriptorSetLayout(immediate textured)");
                this.descriptorSetLayout = layoutHandle.get(0);
                // BH-20's acceptance hook: a failure *inside* the transaction, after the first handle exists, so the
                // rollback is exercised rather than assumed. The fault is one-shot (VulkanAllocationFault), so the first
                // build fails and the rollback runs; the next build - the one the acceptance requires to succeed - is
                // untouched.
                if (org.soutalab.facet.vulkan.VulkanAllocationFault.shouldFail(
                        "VulkanImmediateItemRecordsPipeline:afterLayout")) {
                    throw new IllegalStateException("injected pipeline-build failure (afterLayout)");
                }
                // The first of the pipeline's pools. maxSets was 8192 here while descriptorCount was 64, and the descriptor
                // count is the binding limit: the pool could never hold more than 64 sets. Both numbers are now
                // DESCRIPTOR_SETS_PER_POOL and allocateDescriptorSet grows a new pool when one is full (audit B03).
                if (createDescriptorPool() == VK_NULL_HANDLE) {
                    throw new IllegalStateException("vkCreateDescriptorPool(immediate item) failed");
                }
                org.lwjgl.vulkan.VkDescriptorSetAllocateInfo allocate =
                        org.lwjgl.vulkan.VkDescriptorSetAllocateInfo.calloc(stack).sType$Default()
                                .descriptorPool(this.descriptorPools.get(0).longValue())
                                .pSetLayouts(stack.longs(this.descriptorSetLayout));
                LongBuffer setHandle = stack.mallocLong(1);
                check(vkAllocateDescriptorSets(this.context.device(), allocate, setHandle),
                        "vkAllocateDescriptorSets(immediate item)");
                this.descriptorSet = setHandle.get(0);
                DESCRIPTOR_SETS_ALLOCATED.incrementAndGet();
            }
            VkPipelineLayoutCreateInfo create = VkPipelineLayoutCreateInfo.calloc(stack).sType$Default();
            if (this.recordsLayout == VK_NULL_HANDLE) {
                throw new IllegalStateException("the records pipeline needs the records set layout");
            }
            if (this.arrayRecords) {
                if (this.arrayLayout == VK_NULL_HANDLE) {
                    throw new IllegalStateException("the array-records pipeline needs the texture array layout");
                }
                create.pSetLayouts(stack.longs(this.arrayLayout, this.recordsLayout));
            } else {
                VkPushConstantRange.Buffer fragmentRange = VkPushConstantRange.calloc(1, stack);
                // The fragment stage still declares the whole block, so the range covers it even though the vertex stage
                // reads nothing from it; a range shorter than the declaration is a pipeline-creation error. pushBytes()
                // is the form-aware size: on a narrow device it caps at 128, which still covers every offset either
                // fragment stage declares (the lit one's last member ends at 128; the unlit one declares none).
                fragmentRange.get(0).stageFlags(VK_SHADER_STAGE_FRAGMENT_BIT).offset(0).size(pushBytes());
                create.pSetLayouts(stack.longs(this.descriptorSetLayout, this.recordsLayout))
                        .pPushConstantRanges(fragmentRange);
            }
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreatePipelineLayout(this.context.device(), create, null, handle),
                    "vkCreatePipelineLayout(immediate)");
            this.pipelineLayout = handle.get(0);
        }
    }

    private void createPipeline() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer vertexCode = SpirvShaders.load(this.arrayRecords
                    ? (this.lit
                            ? SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_ARRAY_VERTEX
                            : this.lightmapOnly
                            ? SpirvShaders.IMMEDIATE_TEX_COLOR_LIGHTMAP_ARRAY_VERTEX
                            : SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_VERTEX)
                    : (this.lit
                            ? SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_RECORDS_VERTEX
                            : this.lightmapOnly
                            ? SpirvShaders.IMMEDIATE_TEX_COLOR_LIGHTMAP_RECORDS_VERTEX
                            : SpirvShaders.IMMEDIATE_TEX_COLOR_RECORDS_VERTEX));
            // BH-30: the lit variant has its own fragment without the fog input/math - its push block spends 128..215
            // on the lighting payload, so the shared fragment's fog block cannot be declared there (and with the shared
            // fragment the pipeline failed to create at all: fragment input 2 with no matching vertex output, which
            // refused every lit ITEM/id9 batch, i.e. entities, the held item and TESR models).
            // The lightmap-only variant shares the lit fragment: its vertex emits exactly that
            // fragment's varyings, with the light-map sample in place of the lighting eval.
            boolean depthOnly = this.noDiscard && this.colorBlend.writeMask() == 0;
            String litArrayFrag = this.noDiscard
                    ? SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_ARRAY_OPAQUE_FRAGMENT
                    : SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_ARRAY_FRAGMENT;
            ByteBuffer fragmentCode = depthOnly ? null : SpirvShaders.load(this.arrayRecords
                    ? (this.lit || this.lightmapOnly
                            ? litArrayFrag
                            : SpirvShaders.IMMEDIATE_TEX_COLOR_ARRAY_FALLBACK_FRAGMENT)
                    : (this.lit || this.lightmapOnly
                            ? SpirvShaders.IMMEDIATE_TEX_COLOR_LIT_FRAGMENT
                            : SpirvShaders.IMMEDIATE_TEX_COLOR_RECORDS_FRAGMENT));
            long vertexModule = VK_NULL_HANDLE;
            long fragmentModule = VK_NULL_HANDLE;
            try {
                VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack).sType$Default();
                LongBuffer handle = stack.mallocLong(1);
                moduleInfo.pCode(vertexCode);
                check(vkCreateShaderModule(this.context.device(), moduleInfo, null, handle),
                        "vkCreateShaderModule(immediate vertex)");
                vertexModule = handle.get(0);
                if (!depthOnly) {
                    moduleInfo.pCode(fragmentCode);
                    check(vkCreateShaderModule(this.context.device(), moduleInfo, null, handle),
                            "vkCreateShaderModule(immediate fragment)");
                    fragmentModule = handle.get(0);
                }

                VkPipelineShaderStageCreateInfo.Buffer stages = VkPipelineShaderStageCreateInfo.calloc(
                        depthOnly ? 1 : 2, stack);
                stages.get(0).sType$Default().stage(VK_SHADER_STAGE_VERTEX_BIT).module(vertexModule)
                        .pName(stack.UTF8("main"));
                if (!depthOnly) {
                    stages.get(1).sType$Default().stage(VK_SHADER_STAGE_FRAGMENT_BIT).module(fragmentModule)
                            .pName(stack.UTF8("main"));
                }

                VkVertexInputBindingDescription.Buffer binding = VkVertexInputBindingDescription.calloc(1, stack);
                binding.get(0).binding(0).stride(VERTEX_BYTES).inputRate(VK_VERTEX_INPUT_RATE_VERTEX);
                VkVertexInputAttributeDescription.Buffer attributes =
                        VkVertexInputAttributeDescription.calloc(this.lit ? 4 : 3, stack);
                attributes.get(0).location(0).binding(0).format(VK_FORMAT_R32G32B32_SFLOAT).offset(0);
                // DefaultVertexFormats.ITEM's real order is POSITION_3F, COLOR_4UB, TEX_2F, NORMAL_3B, PADDING_1B -
                // colour at 12 and the texture coordinates at 16, the reverse of POSITION_TEX_COLOR's tex/colour
                // order. Earlier offsets read the colour bytes as texture coordinates; the latent bug never showed
                // because no ITEM-format batch arrived in any measured run (acceptedByFormat has been 4:0 to 4:1).
                attributes.get(1).location(1).binding(0).format(VK_FORMAT_R32G32_SFLOAT).offset(16);
                attributes.get(2).location(2).binding(0).format(VK_FORMAT_R8G8B8A8_UNORM).offset(12);
                if (this.lit) {
                    // The trailing normal, packed signed bytes the way BufferBuilder.normal writes them.
                    attributes.get(3).location(3).binding(0).format(VK_FORMAT_R8G8B8_SNORM).offset(24);
                }
                VkPipelineVertexInputStateCreateInfo vertexInput =
                        VkPipelineVertexInputStateCreateInfo.calloc(stack).sType$Default()
                                .pVertexBindingDescriptions(binding)
                                .pVertexAttributeDescriptions(attributes);

                VkPipelineInputAssemblyStateCreateInfo assembly =
                        VkPipelineInputAssemblyStateCreateInfo.calloc(stack).sType$Default()
                                .topology(VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST);
                VkPipelineViewportStateCreateInfo viewport =
                        VkPipelineViewportStateCreateInfo.calloc(stack).sType$Default()
                                .viewportCount(1).scissorCount(1);
                VkPipelineRasterizationStateCreateInfo raster =
                        VkPipelineRasterizationStateCreateInfo.calloc(stack).sType$Default()
                                .polygonMode(VulkanPolygonModeState.vkPolygonMode(this.polygonMode,
                                        this.context.fillModeNonSolidEnabled()))
                                // BH-11: the depth bias is command state (vkCmdSetDepthBias) so one pipeline serves every
                                // polygon offset the game sets; the enable bit is what has to be declared here, and it is a
                                // rasterization field - the multisample state next door has no such member.
                                .depthBiasEnable(true)
                                // The enable, the face and the winding are one encoded state (VulkanCullState): a
                                // mod's glCullFace(GL_FRONT) or glFrontFace(GL_CW) selects its own pipeline here
                                // instead of being drawn with GL's default pair.
                                .cullMode(VulkanCullState.vkCullMode(this.cull))
                                .frontFace(VulkanCullState.vkFrontFace(this.cull))
                                .lineWidth(1.0f);
                VkPipelineMultisampleStateCreateInfo multisample =
                        VkPipelineMultisampleStateCreateInfo.calloc(stack).sType$Default()
                                .rasterizationSamples(VK_SAMPLE_COUNT_1_BIT);
                // Depth test on so the geometry participates in the world, writes off because Minecraft's own
                // immediate path for this state does the same, and blending on so the alpha it carries is honoured.
                // Depth test back on with the comparison Minecraft's own immediate path uses (depth writes stay off,
                // which is what the state the fixture sets asks for). The previous round measured the quad appearing
                // with the test disabled; this run answers whether the comparison itself is what hides it.
                VkPipelineDepthStencilStateCreateInfo depth =
                        VkPipelineDepthStencilStateCreateInfo.calloc(stack).sType$Default()
                                .depthTestEnable(this.depthTest)
                                .depthWriteEnable(this.depthWrite)
                                .depthCompareOp(this.depthCompareOp);
                // #1822: GL's stencil defaults baked, the stencil states declared dynamic below.
                Lane2StencilState.bakeGlDefaults(depth);
                // One blend state per colour attachment of the pass this pipeline is built against: GL
                // has one blend state for all draw buffers unless a mod sets the per-buffer form, which
                // the capture does not hold, so the batch's state is replicated - the same form
                // VulkanModProgramPipeline's multi-target build uses. A one-colour pass keeps exactly
                // the single state this always built.
                int blendCount = Math.max(1, this.colorAttachments);
                VkPipelineColorBlendAttachmentState.Buffer blendAttachment =
                        VkPipelineColorBlendAttachmentState.calloc(blendCount, stack);
                for (int i = 0; i < blendCount; i++) {
                    blendAttachment.get(i)
                            .blendEnable(this.colorBlend.blend())
                            .srcColorBlendFactor(this.colorBlend.srcColor())
                            .dstColorBlendFactor(this.colorBlend.dstColor())
                            .colorBlendOp(this.colorBlend.colorOp())
                            .srcAlphaBlendFactor(this.colorBlend.srcAlpha())
                            .dstAlphaBlendFactor(this.colorBlend.dstAlpha())
                            .alphaBlendOp(this.colorBlend.alphaOp())
                            .colorWriteMask(this.colorBlend.writeMask());
                }
                VkPipelineColorBlendStateCreateInfo blend = VkPipelineColorBlendStateCreateInfo.calloc(stack)
                        .sType$Default().logicOpEnable(VulkanLogicOpState.vkLogicOpEnable(this.logicOp,
                                this.context.logicOpEnabled()))
                        .logicOp(VulkanLogicOpState.vkLogicOp(this.logicOp)).pAttachments(blendAttachment);
                VkPipelineDynamicStateCreateInfo dynamic = VkPipelineDynamicStateCreateInfo.calloc(stack)
                        .sType$Default()
                        .pDynamicStates(stack.ints(VK_DYNAMIC_STATE_VIEWPORT, VK_DYNAMIC_STATE_SCISSOR, VK_DYNAMIC_STATE_DEPTH_BIAS,
                                VK_DYNAMIC_STATE_BLEND_CONSTANTS,
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_FRONT_FACE,
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_CULL_MODE,
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_TEST_ENABLE,
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_WRITE_ENABLE,
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_DEPTH_COMPARE_OP,
                                // #1822: the five stencil states - the draw seats issue each
                                // group's GL stencil state (Lane2StencilState).
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_STENCIL_TEST_ENABLE,
                                org.lwjgl.vulkan.VK13.VK_DYNAMIC_STATE_STENCIL_OP,
                                VK_DYNAMIC_STATE_STENCIL_COMPARE_MASK, VK_DYNAMIC_STATE_STENCIL_WRITE_MASK,
                                VK_DYNAMIC_STATE_STENCIL_REFERENCE));

                VkGraphicsPipelineCreateInfo.Buffer create = VkGraphicsPipelineCreateInfo.calloc(1, stack);
                create.get(0).sType$Default()
                        .pStages(stages)
                        .pVertexInputState(vertexInput)
                        .pInputAssemblyState(assembly)
                        .pViewportState(viewport)
                        .pRasterizationState(raster)
                        .pMultisampleState(multisample)
                        .pDepthStencilState(depth)
                        .pColorBlendState(blend)
                        .pDynamicState(dynamic)
                        .layout(this.pipelineLayout)
                        .pNext(VulkanDynamicRendering.pipelineRenderingInfo(stack,
                                this.colorFormat, blendCount, this.depthFormat).address());
                LongBuffer pipelineHandle = stack.mallocLong(1);
                check(VulkanContext.createGraphicsPipelines(this.context.device(), create, pipelineHandle, "immediate-item"),
                        "vkCreateGraphicsPipelines(immediate)");
                this.pipeline = pipelineHandle.get(0);
            } finally {
                if (vertexModule != VK_NULL_HANDLE) {
                    vkDestroyShaderModule(this.context.device(), vertexModule, null);
                }
                if (fragmentModule != VK_NULL_HANDLE) {
                    vkDestroyShaderModule(this.context.device(), fragmentModule, null);
                }
                MemoryUtil.memFree(vertexCode);
                if (fragmentCode != null) {
                    MemoryUtil.memFree(fragmentCode);
                }
            }
        }
    }

    private static void check(int result, String what) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(what + " failed with VkResult " + result);
        }
    }

}
