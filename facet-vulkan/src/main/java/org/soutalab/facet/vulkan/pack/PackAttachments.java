/*
 * Built-in shader pack engine for Facet (LGPL-3.0).
 */
package org.soutalab.facet.vulkan.pack;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageCreateInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageSubresourceRange;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.shader.PackExecutionPlan;
import org.soutalab.facet.vulkan.VulkanContext;
import org.soutalab.facet.vulkan.hal.TransientAttachmentSlab;

import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;

import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static org.lwjgl.vulkan.VK13.VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_TRANSFER_READ_BIT;
import static org.lwjgl.vulkan.VK13.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK13.VK_FILTER_LINEAR;
import static org.lwjgl.vulkan.VK13.VK_FILTER_NEAREST;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_ASPECT_COLOR_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_ASPECT_DEPTH_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_GENERAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_LAYOUT_UNDEFINED;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_TILING_OPTIMAL;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_TYPE_2D;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_USAGE_SAMPLED_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_USAGE_STORAGE_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_USAGE_TRANSFER_DST_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
import static org.lwjgl.vulkan.VK13.VK_IMAGE_VIEW_TYPE_2D;
import static org.lwjgl.vulkan.VK13.VK_SAMPLE_COUNT_1_BIT;
import static org.lwjgl.vulkan.VK13.VK_SHARING_MODE_EXCLUSIVE;
import static org.lwjgl.vulkan.VK13.VK_SUCCESS;
import static org.lwjgl.vulkan.VK13.vkBindImageMemory;
import static org.lwjgl.vulkan.VK13.vkCmdCopyImage;
import static org.lwjgl.vulkan.VK13.vkCmdCopyImageToBuffer;
import static org.lwjgl.vulkan.VK13.vkCreateImage;
import static org.lwjgl.vulkan.VK13.vkCreateImageView;
import static org.lwjgl.vulkan.VK13.vkDestroyImage;
import static org.lwjgl.vulkan.VK13.vkDestroyImageView;
import static org.lwjgl.vulkan.VK13.vkGetImageMemoryRequirements;

/**
 * The pack's render targets as real Vulkan images, all bound into the shared
 * {@link TransientAttachmentSlab} (no per-target device memory). Ping-pong targets own two
 * images and a read/write index pair; the executor publishes alternate outputs after their producing pass.
 * Layouts are tracked per image and transitioned explicitly at pass boundaries.
 */
final class PackAttachments implements AutoCloseable {

    /**
     * The shared view emitted for a colour target skipped by an {@code activeColorNames}
     * filter (#1822): a pure constant value (null handle, UNDEFINED format, DONT_CARE
     * load/store), so every skipped slot in every pass can share the one instance.
     */
    static final ActiveRenderTargets.RenderTargetView NULL_COLOR_VIEW =
            new ActiveRenderTargets.RenderTargetView(
                    0L,
                    0,
                    ActiveRenderTargets.LoadOp.DONT_CARE,
                    ActiveRenderTargets.StoreOp.DONT_CARE);

    /** One physical image of a target. */
    static final class TargetImage {
        long image;
        long view;
        long sampledView;
        /** Per-level single-mip views and static Compute SPD descriptor sets (C-1b). */
        long[] spdMipViews;
        long[] spdPassSets;
        int layout = VK_IMAGE_LAYOUT_UNDEFINED;
        /** Pipeline stage mask(s) to which current SHADER_READ_ONLY contents are visible. */
        long visibleReadStages;
        /** Pipeline stage mask(s) that have read this image while in SHADER_READ_ONLY. */
        long readStagesUsed;
        /** True while this image has been bound as a colour/depth attachment without an intervening barrier. */
        boolean attachmentWritePending;
        /**
         * The next write of this image clears it: armed at (re)creation for every
         * image, and at every frame head for every image of a target whose spec
         * clears (both sides of a ping-pong pair - a pass may write either side
         * first: the read side for ordinary draws, the write side for
         * feedback-isolated draws and flip passes). A non-clearing target is
         * armed only until its first write, so its content is loaded - never
         * cleared - from then on.
         */
        boolean clearArmed = true;
        /** Written since the mip chain was last generated. */
        boolean mipDirty;
        /** P1-5: true when this image aliases slab memory with a disjoint-lifetime target. */
        boolean aliased;
        /**
         * Cached attachment views of this image (#1822): an attachment view is a pure
         * value of (view handle, format, load op) with store always STORE, and the view
         * handle changes only when the image is (re)bound or destroyed, so keying the
         * cache on the handle (and format) is exact - a stale entry can never be hit,
         * because a different handle or format rebuilds instead of returning it.
         */
        private ActiveRenderTargets.RenderTargetView cachedClearView;
        private ActiveRenderTargets.RenderTargetView cachedLoadView;
        private ActiveRenderTargets.RenderTargetView cachedDontCareView;

        /** The attachment view of this image with the given format and load choice, cached per image. */
        ActiveRenderTargets.RenderTargetView attachmentView(int format, boolean clear) {
            ActiveRenderTargets.RenderTargetView cached = clear ? cachedClearView : cachedLoadView;
            if (cached == null || cached.imageViewHandle() != view || cached.format() != format) {
                cached = new ActiveRenderTargets.RenderTargetView(
                        view,
                        format,
                        clear ? ActiveRenderTargets.LoadOp.CLEAR : ActiveRenderTargets.LoadOp.LOAD,
                        ActiveRenderTargets.StoreOp.STORE);
                if (clear) {
                    cachedClearView = cached;
                } else {
                    cachedLoadView = cached;
                }
            }
            return cached;
        }

        /**
         * The {@code DONT_CARE}-load variant of this image's attachment view (#1822):
         * the load-op-only rewrite the fullscreen optimizers apply to a view is a pure
         * function of (view handle, format, store op), so the result is cached per image
         * exactly like {@link #attachmentView} - the handle check makes a stale entry
         * unreachable, because a (re)bound or destroyed image presents a different handle
         * and rebuilds instead of returning it.
         */
        ActiveRenderTargets.RenderTargetView dontCareView(
                int format, ActiveRenderTargets.StoreOp storeOp) {
            ActiveRenderTargets.RenderTargetView cached = cachedDontCareView;
            if (cached == null || cached.imageViewHandle() != view
                    || cached.format() != format || cached.storeOp() != storeOp) {
                cached = new ActiveRenderTargets.RenderTargetView(
                        view,
                        format,
                        ActiveRenderTargets.LoadOp.DONT_CARE,
                        storeOp);
                cachedDontCareView = cached;
            }
            return cached;
        }

        TransientAttachmentSlab.Allocation allocation;
        long requirementSize;
        long requirementAlignment;
    }

    /**
     * Exact read-side parity tracker for all ping-pong targets (U-2 descriptor cache):
     * uses a single 64-bit bitmask when at most 64 ping-pong targets exist (every real
     * shader pack) and spills to an extra long[] word array if more than 64 are ever
     * registered, so {@link #stateHash()} returns an identical value whenever every
     * ping-pong target is back on the same read side instead of monotonically growing
     * on every flip.
     */
    static final class PingPongState {
        private long lowMask;
        private long[] extraMasks;
        private int count;

        int register() {
            int bit = count++;
            if (bit >= 64) {
                int word = (bit - 64) >>> 6;
                if (extraMasks == null) {
                    extraMasks = new long[word + 1];
                } else if (word >= extraMasks.length) {
                    extraMasks = java.util.Arrays.copyOf(extraMasks, word + 1);
                }
            }
            return bit;
        }

        void toggle(int bit) {
            if (bit < 0) {
                return;
            }
            if (bit < 64) {
                lowMask ^= (1L << bit);
            } else {
                int word = (bit - 64) >>> 6;
                extraMasks[word] ^= (1L << (bit & 63));
            }
        }

        void reset() {
            lowMask = 0L;
            if (extraMasks != null) {
                java.util.Arrays.fill(extraMasks, 0L);
            }
        }

        long stateHash() {
            if (extraMasks == null) {
                return lowMask;
            }
            long h = lowMask * 0x9E3779B97F4A7C15L;
            for (long word : extraMasks) {
                h = Long.rotateLeft(h ^ word, 13) * 0xBF58476D1CE4E5B9L;
            }
            return h;
        }

        /**
         * {@link #stateHash()} restricted to the ping-pong targets selected by
         * {@code wantedLow} / {@code wantedExtra}: flips of unselected targets do not
         * move the result. With an all-ones selection this equals {@link #stateHash()}.
         */
        long maskedStateHash(long wantedLow, long[] wantedExtra) {
            if (extraMasks == null) {
                return lowMask & wantedLow;
            }
            long h = (lowMask & wantedLow) * 0x9E3779B97F4A7C15L;
            for (int i = 0; i < extraMasks.length; i++) {
                long wanted = wantedExtra != null && i < wantedExtra.length ? wantedExtra[i] : 0L;
                h = Long.rotateLeft(h ^ (extraMasks[i] & wanted), 13) * 0xBF58476D1CE4E5B9L;
            }
            return h;
        }

    }

    /** A plan target: one image, or two for ping-pong. */
    private static final class Target {
        final PackExecutionPlan.RenderTargetSpec spec;
        final TargetImage[] images;
        final int pingPongBit;
        int readIndex;
        int width;
        int height;
        int mipLevels = 1;
        boolean spdMipEligible;

        Target(PackExecutionPlan.RenderTargetSpec spec, int pingPongBit) {
            this.spec = spec;
            this.pingPongBit = pingPongBit;
            this.images = new TargetImage[spec.pingPong() ? 2 : 1];
            for (int i = 0; i < images.length; i++) {
                images[i] = new TargetImage();
            }
        }

        TargetImage read() {
            return images[readIndex];
        }

        TargetImage write() {
            return images.length == 1 ? read() : images[1 - readIndex];
        }

        void flip() {
            if (images.length > 1) {
                readIndex = 1 - readIndex;
            }
        }
    }

    private final VulkanContext context;
    private final TransientAttachmentSlab slab;
    private final PackMipSpd mipSpd;
    private final Map<String, Target> targets = new LinkedHashMap<>();
    /**
     * Static-terrain shadow snapshot backing targets (keyed by original shadow output target name
     * such as {@code shadowtex0} / {@code shadowcolor0}). Populated only for shadow-cache-compatible
     * plans so dynamic-entity overlay updates can restore static terrain depth/color via
     * {@code vkCmdCopyImage} without re-rendering opaque terrain.
     */
    private final Map<String, Target> shadowTerrainSnapshots = new LinkedHashMap<>();
    private boolean terrainShadowSnapshotValid;
    private final Target[] distinctTargets;
    private final PingPongState pingPongState = new PingPongState();
    private final Set<String> storageTargets;
    private final int shadowExtent;
    /** R-333 Plan D: true when both depthtex1 and depthtex2 are consumed and hand depth echoes into depthtex1. */
    private final boolean distinctDepthtex2;
    /** P1-5: [firstPass, lastPass] intervals for disjoint-lifetime aliasing in TransientAttachmentSlab. */
    private final Map<String, int[]> aliasableLifetimes;
    private int aliasedTargetCount;
    private int viewWidth;
    private int viewHeight;

    PackAttachments(VulkanContext context, PackExecutionPlan plan, int shadowExtent,
                    Set<String> storageTargets) {
        this(context, plan, shadowExtent, storageTargets, Set.of());
    }

    PackAttachments(VulkanContext context, PackExecutionPlan plan, int shadowExtent,
                    Set<String> storageTargets, Set<String> boundTargetNames) {
        this.context = context;
        this.shadowExtent = shadowExtent;
        this.storageTargets = storageTargets;
        this.distinctDepthtex2 = hasHandDepthEcho(plan.passes());
        this.aliasableLifetimes = computeAliasableLifetimes(plan, storageTargets);
        int memoryType = context.memoryTypeIndex(0xFFFFFFFF,
                org.lwjgl.vulkan.VK13.VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT,
                "shader pack attachments");
        this.slab = new TransientAttachmentSlab(context.device(), memoryType);
        this.mipSpd = new PackMipSpd(context);
        Set<String> referencedTargets = referencedTargetsForAllocation(
                plan, storageTargets, boundTargetNames);
        for (PackExecutionPlan.RenderTargetSpec spec : plan.renderTargets()) {
            if (shouldAllocateTarget(spec, referencedTargets)) {
                int pingPongBit = spec.pingPong() ? pingPongState.register() : -1;
                targets.put(spec.name(), new Target(spec, pingPongBit));
            }
        }
        // depthtex2 is depthtex1 under its second name (P0-2) whenever the pack
        // does not require both depthtex1 (with hand) and depthtex2 (no hand).
        // When both are consumed (R-333 Plan D), depthtex2 keeps its own image
        // and HandPass echoes hand depth into depthtex1.
        Target depthtex1 = targets.get("depthtex1");
        if (!distinctDepthtex2 && depthtex1 != null && targets.containsKey("depthtex2")) {
            targets.put("depthtex2", depthtex1);
        }
        // S-4 layered partial update: allocate static-terrain snapshot backing targets for
        // ShadowPass output targets (shadowtex0 + shadowcolor*) when the plan is reuse-compatible.
        if (ShadowMapReuseController.isPlanCompatible(plan)) {
            for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
                if (pass instanceof PackExecutionPlan.OrderedPass.ShadowPass shadowPass) {
                    for (String outputName : shadowPass.outputTargets()) {
                        Target live = targets.get(outputName);
                        if (live != null && !shadowTerrainSnapshots.containsKey(outputName)) {
                            PackExecutionPlan.RenderTargetSpec snapSpec =
                                    new PackExecutionPlan.RenderTargetSpec(
                                            "__terrain_snap_" + outputName,
                                            live.spec.kind(),
                                            live.spec.format(),
                                            live.spec.sizeScale(),
                                            false,
                                            live.spec.clearColor(),
                                            false,
                                            false,
                                            live.spec.sizeScaleY(),
                                            live.spec.fixedWidth(),
                                            live.spec.fixedHeight(),
                                            false,
                                            live.spec.nearestFilter(),
                                            live.spec.hardwareFiltering());
                            shadowTerrainSnapshots.put(outputName, new Target(snapSpec, -1));
                        }
                    }
                }
            }
        }
        this.distinctTargets = new LinkedHashSet<>(targets.values()).toArray(new Target[0]);
    }

    // First-match loop instead of a stream pipeline: same short-circuit
    // (stops at the first echoing hand pass), same ruling for every pass
    // kind, no stream/lambda allocation per pack load.
    static boolean hasHandDepthEcho(List<PackExecutionPlan.OrderedPass> passes) {
        for (PackExecutionPlan.OrderedPass pass : passes) {
            if (pass instanceof PackExecutionPlan.OrderedPass.HandPass hand
                    && hand.depthEchoToDepthtex1()) {
                return true;
            }
        }
        return false;
    }

    boolean hasDistinctDepthtex2() {
        return distinctDepthtex2 && targets.containsKey("depthtex1")
                && targets.containsKey("depthtex2")
                && targets.get("depthtex1") != targets.get("depthtex2");
    }

    int aliasedTargetCount() {
        return aliasedTargetCount;
    }

    /**
     * B-4: collects every render target name referenced by any pass input/output,
     * storage binding, or shader descriptor binding so unreferenced
     * {@code shadowcolor*} / {@code colortex*} targets skip VRAM allocation.
     */
    static Set<String> referencedTargetsForAllocation(
            PackExecutionPlan plan, Set<String> storageTargets, Set<String> boundTargetNames) {
        Set<String> referenced = new java.util.HashSet<>();
        if (storageTargets != null) {
            for (String s : storageTargets) {
                referenced.add(org.soutalab.facet.core.shader.PackImageNames.canonical(s));
            }
        }
        if (boundTargetNames != null) {
            for (String s : boundTargetNames) {
                referenced.add(org.soutalab.facet.core.shader.PackImageNames.canonical(s));
            }
        }
        for (PackExecutionPlan.OrderedPass pass : plan.passes()) {
            for (String name : pass.inputTargets()) {
                referenced.add(org.soutalab.facet.core.shader.PackImageNames.canonical(name));
            }
            for (String name : pass.outputTargets()) {
                referenced.add(org.soutalab.facet.core.shader.PackImageNames.canonical(name));
            }
        }
        return referenced;
    }

    static boolean shouldAllocateTarget(
            PackExecutionPlan.RenderTargetSpec spec, Set<String> referencedTargets) {
        String name = spec.name();
        if ("colortex0".equals(name)
                || "depthtex0".equals(name)
                || "shadowtex0".equals(name)
                || "shadowcolor0".equals(name)) {
            return true;
        }
        if (spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.SHADOW_COLOR
                || spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.COLOR_TEXTURE) {
            return referencedTargets.contains(name);
        }
        return true;
    }

    /**
     * Computes [firstPass, lastPass] intervals for transient, single-image,
     * cleared-each-frame color targets eligible for disjoint-lifetime slab
     * aliasing (P1-5).
     */
    static Map<String, int[]> computeAliasableLifetimes(
            PackExecutionPlan plan, Set<String> storageTargets) {
        Map<String, int[]> intervals = new LinkedHashMap<>();
        List<PackExecutionPlan.OrderedPass> passes = plan.passes();
        for (int idx = 0; idx < passes.size(); idx++) {
            PackExecutionPlan.OrderedPass pass = passes.get(idx);
            for (String name : pass.inputTargets()) {
                recordLifetime(intervals, name, idx);
            }
            for (String name : pass.outputTargets()) {
                recordLifetime(intervals, name, idx);
            }
        }
        Map<String, int[]> eligible = new LinkedHashMap<>();
        for (PackExecutionPlan.RenderTargetSpec spec : plan.renderTargets()) {
            if (spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.COLOR_TEXTURE
                    && spec.clear()
                    && !spec.pingPong()
                    && !spec.mipmapEnabled()
                    && !"colortex0".equals(spec.name())
                    && !storageTargets.contains(spec.name())) {
                int[] range = intervals.get(spec.name());
                if (range != null) {
                    eligible.put(spec.name(), range);
                }
            }
        }
        return eligible;
    }

    private static void recordLifetime(Map<String, int[]> intervals, String name, int passIndex) {
        int[] range = intervals.get(name);
        if (range == null) {
            intervals.put(name, new int[]{passIndex, passIndex});
        } else {
            if (passIndex < range[0]) {
                range[0] = passIndex;
            }
            if (passIndex > range[1]) {
                range[1] = passIndex;
            }
        }
    }

    /**
     * The distinct physical targets, pre-materialized once at construction: an
     * aliased name (depthtex2) shares its Target with the name it aliases, and
     * the lifecycle loops below must create, arm and destroy each physical target
     * once without allocating a LinkedHashSet every frame.
     */
    private Target[] distinctTargets() {
        return distinctTargets;
    }

    // ------------------------------------------------------------------
    // Batched barriers (P0-1)
    //
    // Transitions no longer record a barrier each: they append to the
    // pending list below (the tracked layout moves immediately, so the
    // pass flow's logic reads the new state at once), and the accumulated
    // set is recorded as ONE vkCmdPipelineBarrier2 at the next use point -
    // the executor flushes before every rendering scope, dispatch and
    // terrain stage, and the copy/blit seats in this class flush before
    // their own commands. Every barrier carries the precise stage mask of
    // the layout it leaves and enters (stageMaskForLayout), never
    // ALL_COMMANDS: a full-pipeline drain per transition was the pack
    // frame's largest fixed synchronization tax on integrated GPUs.

    /** One accumulated image transition, in flush order. */
    record PendingBarrier(long image, int aspectMask, int baseMipLevel, int levelCount,
                          int oldLayout, int newLayout,
                          long srcStageMask, int srcAccessMask,
                          long dstStageMask, int dstAccessMask) {
    }

    /**
     * Appends one transition to the pending set, folding it into the latest
     * pending entry for the same image and subresource range when the two
     * chain (q-facet-v041-0032, the R1 seat): a stage that both samples and
     * writes a non-ping-pong target - BSL's translucent G-buffer half samples
     * depthtex0, which is also the stage's depth output - accumulates a
     * sampled-then-attachment pair for one image inside a single flush
     * window. No command is recorded between the two transitions (flush
     * points sit at every use point), so the intermediate layout is never
     * observed and the pair collapses to one transition from the first
     * layout to the last, keeping the first entry's source masks and the
     * second's destination masks. A round trip folds to an equal-layout
     * barrier, which records no layout change but still carries the
     * execution and memory dependency. The scan stops at the latest entry
     * for the same image: folding never reaches across a later entry for
     * that image, and entries for other images are independent.
     */
    static void appendFolded(List<PendingBarrier> pending, PendingBarrier next) {
        for (int i = pending.size() - 1; i >= 0; i--) {
            PendingBarrier prev = pending.get(i);
            if (prev.image() != next.image()) {
                continue;
            }
            if (prev.aspectMask() == next.aspectMask()
                    && prev.baseMipLevel() == next.baseMipLevel()
                    && prev.levelCount() == next.levelCount()
                    && prev.newLayout() == next.oldLayout()) {
                pending.set(i, new PendingBarrier(next.image(), next.aspectMask(),
                        next.baseMipLevel(), next.levelCount(),
                        prev.oldLayout(), next.newLayout(),
                        prev.srcStageMask(), prev.srcAccessMask(),
                        next.dstStageMask(), next.dstAccessMask()));
                return;
            }
            break;
        }
        pending.add(next);
    }

    /** Mutable reusable barrier slot for zero-allocation steady-state pass boundaries. */
    private static final class BarrierSlot {
        long image;
        int aspectMask;
        int baseMipLevel;
        int levelCount;
        int oldLayout;
        int newLayout;
        long srcStageMask;
        int srcAccessMask;
        long dstStageMask;
        int dstAccessMask;

        void set(long image, int aspectMask, int baseMipLevel, int levelCount,
                 int oldLayout, int newLayout,
                 long srcStageMask, int srcAccessMask,
                 long dstStageMask, int dstAccessMask) {
            this.image = image;
            this.aspectMask = aspectMask;
            this.baseMipLevel = baseMipLevel;
            this.levelCount = levelCount;
            this.oldLayout = oldLayout;
            this.newLayout = newLayout;
            this.srcStageMask = srcStageMask;
            this.srcAccessMask = srcAccessMask;
            this.dstStageMask = dstStageMask;
            this.dstAccessMask = dstAccessMask;
        }
    }

    private BarrierSlot[] pendingBarrierSlots = new BarrierSlot[16];
    private int pendingBarrierCount;
    private long pendingMemorySrcStage;
    private long pendingMemorySrcAccess;
    private long pendingMemoryDstStage;
    private long pendingMemoryDstAccess;
    private boolean pendingMemoryBarrier;

    private void addPendingBarrierRaw(long image, int aspectMask, int baseMipLevel, int levelCount,
                                      int oldLayout, int newLayout,
                                      long srcStageMask, int srcAccessMask,
                                      long dstStageMask, int dstAccessMask) {
        if (pendingBarrierCount == pendingBarrierSlots.length) {
            pendingBarrierSlots = java.util.Arrays.copyOf(pendingBarrierSlots, pendingBarrierSlots.length * 2);
        }
        BarrierSlot slot = pendingBarrierSlots[pendingBarrierCount];
        if (slot == null) {
            slot = new BarrierSlot();
            pendingBarrierSlots[pendingBarrierCount] = slot;
        }
        slot.set(image, aspectMask, baseMipLevel, levelCount, oldLayout, newLayout,
                srcStageMask, srcAccessMask, dstStageMask, dstAccessMask);
        pendingBarrierCount++;
    }

    private void appendFoldedPending(long image, int aspectMask, int baseMipLevel, int levelCount,
                                     int oldLayout, int newLayout,
                                     long srcStageMask, int srcAccessMask,
                                     long dstStageMask, int dstAccessMask) {
        for (int i = pendingBarrierCount - 1; i >= 0; i--) {
            BarrierSlot prev = pendingBarrierSlots[i];
            if (prev.image != image) {
                continue;
            }
            if (prev.aspectMask == aspectMask
                    && prev.baseMipLevel == baseMipLevel
                    && prev.levelCount == levelCount
                    && prev.newLayout == oldLayout) {
                prev.newLayout = newLayout;
                prev.dstStageMask = dstStageMask;
                prev.dstAccessMask = dstAccessMask;
                return;
            }
            break;
        }
        addPendingBarrierRaw(image, aspectMask, baseMipLevel, levelCount, oldLayout, newLayout,
                srcStageMask, srcAccessMask, dstStageMask, dstAccessMask);
    }

    private void recordAttachmentTransitionPending(TargetImage image, int aspectMask,
                                                   int mipLevels, int attLayout) {
        if (image.layout != attLayout) {
            long srcStage = (image.layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                    && image.readStagesUsed != 0L)
                    ? image.readStagesUsed
                    : stageMaskForLayout(image.layout);
            appendFoldedPending(image.image, aspectMask,
                    0, mipLevels, image.layout, attLayout,
                    srcStage, accessMaskFor(image.layout),
                    stageMaskForLayout(attLayout), accessMaskFor(attLayout));
            image.layout = attLayout;
            image.visibleReadStages = 0L;
            image.readStagesUsed = 0L;
            image.attachmentWritePending = true;
        } else if (image.attachmentWritePending) {
            int srcAccess = attLayout == VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                    ? VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    : VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            appendFoldedPending(image.image, aspectMask,
                    0, mipLevels, attLayout, attLayout,
                    stageMaskForLayout(attLayout), srcAccess,
                    stageMaskForLayout(attLayout), accessMaskFor(attLayout));
        } else {
            image.attachmentWritePending = true;
        }
    }

    private void recordSampledTransitionPending(TargetImage image, int aspectMask,
                                                int mipLevels, long consumerStageMask) {
        long effectiveStage = consumerStageMask != 0L
                ? consumerStageMask
                : stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        if (image.layout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            appendFoldedPending(image.image, aspectMask,
                    0, mipLevels, image.layout, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    stageMaskForLayout(image.layout), accessMaskFor(image.layout),
                    effectiveStage, VK_ACCESS_SHADER_READ_BIT);
            image.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            image.visibleReadStages = effectiveStage;
            image.readStagesUsed = effectiveStage;
            image.attachmentWritePending = false;
        } else {
            long missingStages = effectiveStage & ~image.visibleReadStages;
            if (missingStages != 0L) {
                long srcStage = image.visibleReadStages != 0L
                        ? image.visibleReadStages
                        : stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                appendFoldedPending(image.image, aspectMask,
                        0, mipLevels,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        srcStage, 0, missingStages, VK_ACCESS_SHADER_READ_BIT);
                image.visibleReadStages |= missingStages;
            }
            image.readStagesUsed |= effectiveStage;
        }
    }

    /**
     * The pipeline stages that access an image in the given layout - the
     * same family on both sides of a transition, because a layout's reads
     * and writes happen in the stages that layout serves. Sampled reads are
     * bounded to the shader stages that can sample (vertex texture fetch
     * included: pack vertex programs displace from sampled targets);
     * storage access to the fragment and compute stages that issue it.
     * Nothing here is ALL_COMMANDS - that is the point of the table.
     */
    static long stageMaskForLayout(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL ->
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL ->
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL ->
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
            case VK_IMAGE_LAYOUT_GENERAL ->
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                            | org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL ->
                    org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT;
            // UNDEFINED, and any layout with no recorded access pattern:
            // nothing has touched the image in it, so the top of the pipe
            // is the honest bound. (No target here is ever in a present
            // layout - the swapchain image is not a plan target.)
            default -> org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT;
        };
    }

    /**
     * Converts a {@code VkShaderStageFlags} bitmask (from a program's descriptor binding)
     * into the corresponding {@code VkPipelineStageFlags2} bitmask for narrowing
     * {@code VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL} barriers to only the shader stages
     * that actually read the binding (e.g. fragment-only fullscreen passes wait only on
     * {@code FRAGMENT_SHADER_BIT}, not vertex or compute). Falls back to the default
     * sampled-read stage mask when {@code vkShaderStageFlags == 0}.
     */
    static long pipelineStageMaskForShaderStages(int vkShaderStageFlags) {
        long mask = 0L;
        if ((vkShaderStageFlags & org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_VERTEX_BIT) != 0) {
            mask |= org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_VERTEX_SHADER_BIT;
        }
        if ((vkShaderStageFlags & org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_GEOMETRY_BIT) != 0) {
            mask |= org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_GEOMETRY_SHADER_BIT;
        }
        if ((vkShaderStageFlags & org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_TESSELLATION_CONTROL_BIT) != 0) {
            mask |= org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TESSELLATION_CONTROL_SHADER_BIT;
        }
        if ((vkShaderStageFlags & org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_TESSELLATION_EVALUATION_BIT) != 0) {
            mask |= org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TESSELLATION_EVALUATION_SHADER_BIT;
        }
        if ((vkShaderStageFlags & org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_FRAGMENT_BIT) != 0) {
            mask |= org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT;
        }
        if ((vkShaderStageFlags & org.lwjgl.vulkan.VK13.VK_SHADER_STAGE_COMPUTE_BIT) != 0) {
            mask |= org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
        }
        return mask != 0L ? mask : stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
    }

    /**
     * Pure state transition for preparing {@code image} as a colour or depth attachment.
     * Emits a layout transition barrier when changing layouts, or an equal-layout
     * attachment-to-attachment WAW/RAW barrier when {@code image} was already written in
     * {@code attLayout} without an intervening barrier (preserving VUID=0 when pure
     * graphics boundaries omit global {@code VkMemoryBarrier2}).
     */
    static void recordAttachmentTransition(List<PendingBarrier> pending, TargetImage image,
                                           int aspectMask, int mipLevels, int attLayout) {
        if (image.layout != attLayout) {
            long srcStage = (image.layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                    && image.readStagesUsed != 0L)
                    ? image.readStagesUsed
                    : stageMaskForLayout(image.layout);
            appendFolded(pending, new PendingBarrier(image.image, aspectMask,
                    0, mipLevels, image.layout, attLayout,
                    srcStage, accessMaskFor(image.layout),
                    stageMaskForLayout(attLayout), accessMaskFor(attLayout)));
            image.layout = attLayout;
            image.visibleReadStages = 0L;
            image.readStagesUsed = 0L;
            image.attachmentWritePending = true;
        } else if (image.attachmentWritePending) {
            int srcAccess = attLayout == VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                    ? VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT
                    : VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            appendFolded(pending, new PendingBarrier(image.image, aspectMask,
                    0, mipLevels, attLayout, attLayout,
                    stageMaskForLayout(attLayout), srcAccess,
                    stageMaskForLayout(attLayout), accessMaskFor(attLayout)));
        } else {
            image.attachmentWritePending = true;
        }
    }

    /**
     * Pure state transition for preparing {@code image} for sampled reading by
     * {@code consumerStageMask}. When {@code image} is already in
     * {@code SHADER_READ_ONLY_OPTIMAL}, only emits an availability-chained visibility
     * barrier if {@code consumerStageMask} includes shader stages that were not covered
     * by earlier transitions since the last write.
     */
    static void recordSampledTransition(List<PendingBarrier> pending, TargetImage image,
                                        int aspectMask, int mipLevels, long consumerStageMask) {
        long effectiveStage = consumerStageMask != 0L
                ? consumerStageMask
                : stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        if (image.layout != VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
            appendFolded(pending, new PendingBarrier(image.image, aspectMask,
                    0, mipLevels, image.layout, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    stageMaskForLayout(image.layout), accessMaskFor(image.layout),
                    effectiveStage, VK_ACCESS_SHADER_READ_BIT));
            image.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
            image.visibleReadStages = effectiveStage;
            image.readStagesUsed = effectiveStage;
            image.attachmentWritePending = false;
        } else {
            long missingStages = effectiveStage & ~image.visibleReadStages;
            if (missingStages != 0L) {
                long srcStage = image.visibleReadStages != 0L
                        ? image.visibleReadStages
                        : stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                appendFolded(pending, new PendingBarrier(image.image, aspectMask,
                        0, mipLevels,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        srcStage, 0, missingStages, VK_ACCESS_SHADER_READ_BIT));
                image.visibleReadStages |= missingStages;
            }
            image.readStagesUsed |= effectiveStage;
        }
    }

    /**
     * Accumulates one plan-level memory barrier (the executor's
     * {@code BarrierSpec} edges) into the pending set: it flushes with the
     * image barriers of the same pass boundary, in the same
     * {@code VkDependencyInfo}. Merging several specs unions their stage
     * and access masks - a safe over-approximation of the sequence.
     */
    void accumulateMemoryBarrier(PackExecutionPlan.BarrierSpec spec) {
        pendingMemorySrcStage |= spec.srcStageMask();
        pendingMemorySrcAccess |= spec.srcAccessMask();
        pendingMemoryDstStage |= spec.dstStageMask();
        pendingMemoryDstAccess |= spec.dstAccessMask();
        pendingMemoryBarrier = true;
    }

    /**
     * Image barriers recorded per {@code vkCmdPipelineBarrier2} slice in
     * {@link #flushBarriers}. One {@code VkImageMemoryBarrier2} is ~96 B on
     * the stack, so a slice stays near 12 KiB of the 64 KiB MemoryStack.
     */
    static final int BARRIER_SLICE = 128;

    /** End index (exclusive) of the barrier slice starting at {@code from}. */
    static int barrierSliceEnd(int from, int count) {
        return Math.min(from + BARRIER_SLICE, count);
    }

    /**
     * Records every accumulated barrier with {@code vkCmdPipelineBarrier2}
     * and clears the set. A no-op when nothing is pending, so flush points
     * cost nothing on passes that transition nothing.
     *
     * <p>The pending count is uncapped (the slot array doubles), so the
     * barriers are recorded in {@link #BARRIER_SLICE}-sized slices, each
     * under its own stack frame, instead of calloc-ing the whole set into
     * one frame (~96 B per barrier exhausts the stack near 680 pending).
     * Slices record in order and each transition is applied exactly once;
     * the accumulated memory barrier rides the first slice, and later
     * slices record after it, so the synchronization is never weaker than
     * the single combined call.
     */
    void flushBarriers(VkCommandBuffer cmd) {
        if (pendingBarrierCount == 0 && !pendingMemoryBarrier) {
            return;
        }
        boolean memoryPending = pendingMemoryBarrier;
        int from = 0;
        do {
            int to = barrierSliceEnd(from, pendingBarrierCount);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDependencyInfo dependency = VkDependencyInfo.calloc(stack).sType$Default();
                if (to > from) {
                    VkImageMemoryBarrier2.Buffer barriers =
                            VkImageMemoryBarrier2.calloc(to - from, stack);
                    for (int i = from; i < to; i++) {
                        BarrierSlot pending = pendingBarrierSlots[i];
                        VkImageMemoryBarrier2 b = barriers.get(i - from);
                        b.sType$Default()
                                .srcStageMask(pending.srcStageMask)
                                .srcAccessMask(pending.srcAccessMask)
                                .dstStageMask(pending.dstStageMask)
                                .dstAccessMask(pending.dstAccessMask)
                                .oldLayout(pending.oldLayout)
                                .newLayout(pending.newLayout)
                                .srcQueueFamilyIndex(org.lwjgl.vulkan.VK13.VK_QUEUE_FAMILY_IGNORED)
                                .dstQueueFamilyIndex(org.lwjgl.vulkan.VK13.VK_QUEUE_FAMILY_IGNORED)
                                .image(pending.image);
                        b.subresourceRange()
                                .aspectMask(pending.aspectMask)
                                .baseMipLevel(pending.baseMipLevel)
                                .levelCount(pending.levelCount)
                                .baseArrayLayer(0).layerCount(1);
                    }
                    dependency.pImageMemoryBarriers(barriers);
                }
                if (memoryPending) {
                    org.lwjgl.vulkan.VkMemoryBarrier2.Buffer memory =
                            org.lwjgl.vulkan.VkMemoryBarrier2.calloc(1, stack);
                    memory.get(0).sType$Default()
                            .srcStageMask(pendingMemorySrcStage)
                            .srcAccessMask(pendingMemorySrcAccess)
                            .dstStageMask(pendingMemoryDstStage)
                            .dstAccessMask(pendingMemoryDstAccess);
                    dependency.pMemoryBarriers(memory);
                }
                org.soutalab.facet.vulkan.BackendCallCounters.noteBarrier();
                org.lwjgl.vulkan.VK13.vkCmdPipelineBarrier2(cmd, dependency);
            }
            memoryPending = false;
            from = to;
        } while (from < pendingBarrierCount);
        pendingBarrierCount = 0;
        pendingMemoryBarrier = false;
        pendingMemorySrcStage = 0L;
        pendingMemorySrcAccess = 0L;
        pendingMemoryDstStage = 0L;
        pendingMemoryDstAccess = 0L;
    }

    /** Monotonic resize generation for P1-4 descriptor diff invalidation. */
    private long resizeGeneration;

    long resizeGeneration() {
        return resizeGeneration;
    }

    /**
     * Monotonic version of everything descriptor resolution can read from
     * this tracker (U-2): bumped when images are (re)created by a resize and
     * when a ping-pong target flips its read side. Layout notes and clear
     * arming do not move it - resolution never reads those.
     */
    private long attachmentVersion;
    /**
     * PR-A: when true, {@code shadowtex1} reads alias {@code shadowtex0} because
     * the frame's shadow stage had zero translucent shadow casters and skipped
     * the {@code shadowtex0 -> shadowtex1} snapshot copy and 2nd rendering scope.
     */
    private boolean shadowTex1AliasedToShadowTex0;

    long attachmentVersion() {
        return attachmentVersion;
    }

    /**
     * Current read-side parity state of all ping-pong targets (U-2 descriptor cache):
     * combined with {@link #resizeGeneration()}, uniquely identifies the exact set of
     * {@code VkImageView} handles {@code resolveWrites()} can read from this tracker
     * without monotonically invalidating the cache on every flip.
     */
    long pingPongStateHash() {
        return pingPongState.stateHash();
    }

    /** The ping-pong bit assigned to {@code name}, or -1 when it is not a ping-pong target. */
    int pingPongBitOf(String name) {
        Target target = targets.get(name);
        return target != null ? target.pingPongBit : -1;
    }

    /**
     * Ping-pong parity hash restricted to the targets selected by the given bit
     * selection (C-11): a flip of an unselected target leaves the result unchanged,
     * so a program's U-2 stamp only moves when a target it can actually read flips.
     */
    long pingPongStateHashMasked(long wantedLow, long[] wantedExtra) {
        return pingPongState.maskedStateHash(wantedLow, wantedExtra);
    }

    void setShadowTex1AliasedToShadowTex0(boolean aliased) {
        boolean effective = aliased
                && targets.containsKey("shadowtex0")
                && targets.containsKey("shadowtex1");
        if (this.shadowTex1AliasedToShadowTex0 != effective) {
            this.shadowTex1AliasedToShadowTex0 = effective;
            attachmentVersion++;
        }
    }

    boolean isShadowTex1AliasedToShadowTex0() {
        return shadowTex1AliasedToShadowTex0;
    }

    private Target readTarget(String name) {
        if (shadowTex1AliasedToShadowTex0 && "shadowtex1".equals(name)) {
            Target shadow0 = targets.get("shadowtex0");
            if (shadow0 != null) {
                return shadow0;
            }
        }
        return targets.get(name);
    }

    /** (Re)creates every image for the given view extent. Call only while no pack frame is in flight. */
    void resize(int newViewWidth, int newViewHeight) {
        if (newViewWidth == viewWidth && newViewHeight == viewHeight && viewWidth > 0) {
            return;
        }
        destroyImages();
        shadowTex1AliasedToShadowTex0 = false;
        resizeGeneration++;
        attachmentVersion++;
        viewWidth = newViewWidth;
        viewHeight = newViewHeight;
        for (Target target : distinctTargets()) {
            boolean shadowSized = target.spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.SHADOW_MAP
                    || target.spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.SHADOW_COLOR;
            // Per-axis sizing: a fixed extent pins the axis, otherwise the axis
            // scales the view extent (the plan's size.buffer.* resolution).
            target.width = shadowSized ? shadowExtent
                    : target.spec.fixedWidth() > 0 ? target.spec.fixedWidth()
                    : Math.max(1, Math.round(viewWidth * target.spec.sizeScale()));
            target.height = shadowSized ? shadowExtent
                    : target.spec.fixedHeight() > 0 ? target.spec.fixedHeight()
                    : Math.max(1, Math.round(viewHeight * target.spec.sizeScaleY()));
            target.mipLevels = target.spec.mipmapEnabled()
                    ? mipLevelsFor(target.width, target.height) : 1;
            for (TargetImage image : target.images) {
                image.clearArmed = true;
                image.mipDirty = false;
                createImage(target, image);
            }
        }
        for (Target snap : shadowTerrainSnapshots.values()) {
            snap.width = shadowExtent;
            snap.height = shadowExtent;
            snap.mipLevels = 1;
            for (TargetImage image : snap.images) {
                image.clearArmed = false;
                image.mipDirty = false;
                createImage(snap, image);
            }
        }
        terrainShadowSnapshotValid = false;
        // The slab's backing is replaced only while nothing is live, so the whole set's
        // footprint is claimed and released once up front: that single claim regrows the
        // slab to fit every image this resize will bind in one segment, and the per-image
        // claims below then fit without further growth.
        long footprint = 0L;
        for (Target target : distinctTargets()) {
            for (TargetImage image : target.images) {
                footprint += image.requirementSize + image.requirementAlignment;
            }
        }
        for (Target snap : shadowTerrainSnapshots.values()) {
            for (TargetImage image : snap.images) {
                footprint += image.requirementSize + image.requirementAlignment;
            }
        }
        if (footprint > 0L) {
            TransientAttachmentSlab.Allocation sizing = slab.acquire(footprint, 1L);
            slab.release(sizing);
        }
        // P1-5: bind non-aliasable targets first, then bind disjoint-lifetime
        // transient color targets with interval-based slab reuse so non-overlapping
        // targets alias memory in TransientAttachmentSlab.
        aliasedTargetCount = 0;
        List<Target> aliasable = new ArrayList<>();
        for (Target target : distinctTargets()) {
            if (aliasableLifetimes.containsKey(target.spec.name()) && target.images.length == 1) {
                aliasable.add(target);
            } else {
                for (TargetImage image : target.images) {
                    bindImage(target, image);
                }
            }
        }
        for (Target snap : shadowTerrainSnapshots.values()) {
            for (TargetImage image : snap.images) {
                bindImage(snap, image);
            }
        }
        aliasable.sort(java.util.Comparator.comparingInt(
                t -> aliasableLifetimes.get(t.spec.name())[0]));
        record ActiveAlias(TargetImage image, int lastPass) {}
        List<ActiveAlias> active = new ArrayList<>();
        for (Target target : aliasable) {
            int[] range = aliasableLifetimes.get(target.spec.name());
            boolean reused = false;
            var it = active.iterator();
            while (it.hasNext()) {
                ActiveAlias prev = it.next();
                if (prev.lastPass() < range[0]) {
                    if (prev.image().allocation != null) {
                        slab.release(prev.image().allocation);
                        prev.image().allocation = null;
                    }
                    prev.image().aliased = true;
                    it.remove();
                    reused = true;
                }
            }
            TargetImage image = target.images[0];
            bindImage(target, image);
            if (reused) {
                image.aliased = true;
                aliasedTargetCount++;
            }
            active.add(new ActiveAlias(image, range[1]));
        }
    }

    private void createImage(Target target, TargetImage out) {
        org.lwjgl.vulkan.VkDevice device = context.device();
        boolean depth = isDepth(target.spec);
        int usage = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
                | VK_IMAGE_USAGE_TRANSFER_DST_BIT
                | (depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT
                         : VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
        target.spdMipEligible = shouldUseComputeSpdMip(context.deviceType())
                && !depth && target.mipLevels > 1
                && mipSpd.supportsFormat(target.spec.format());
        if (!depth && (storageTargets.contains(target.spec.name()) || target.spdMipEligible)) {
            usage |= VK_IMAGE_USAGE_STORAGE_BIT;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(target.spec.format())
                    .mipLevels(target.mipLevels)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(target.width).height(target.height).depth(1);
            LongBuffer handle = stack.mallocLong(1);
            int result = vkCreateImage(device, imageInfo, null, handle);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImage for pack target "
                        + target.spec.name() + " failed: " + result);
            }
            out.image = handle.get(0);

            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, out.image, requirements);
            out.requirementSize = requirements.size();
            out.requirementAlignment = requirements.alignment();
        }
    }

    private void bindImage(Target target, TargetImage out) {
        org.lwjgl.vulkan.VkDevice device = context.device();
        boolean depth = isDepth(target.spec);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer handle = stack.mallocLong(1);
            out.allocation = slab.acquire(out.requirementSize, out.requirementAlignment);
            int result = vkBindImageMemory(device, out.image, out.allocation.memory(), out.allocation.offset());
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vkBindImageMemory for pack target "
                        + target.spec.name() + " failed: " + result);
            }

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(out.image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(target.spec.format());
            viewInfo.subresourceRange()
                    .aspectMask(depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            result = vkCreateImageView(device, viewInfo, null, handle);
            if (result != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImageView for pack target "
                        + target.spec.name() + " failed: " + result);
            }
            out.view = handle.get(0);
            if (target.mipLevels > 1) {
                // The sampled view spans the whole chain; the attachment view
                // above stays at level 0, the only level a rendering scope may
                // attach.
                viewInfo.subresourceRange().levelCount(target.mipLevels);
                result = vkCreateImageView(device, viewInfo, null, handle);
                if (result != VK_SUCCESS) {
                    throw new IllegalStateException("vkCreateImageView (sampled) for pack target "
                            + target.spec.name() + " failed: " + result);
                }
                out.sampledView = handle.get(0);
                if (target.spdMipEligible) {
                    long[] mipViews = new long[target.mipLevels];
                    mipViews[0] = out.view;
                    for (int level = 1; level < target.mipLevels; level++) {
                        viewInfo.subresourceRange().baseMipLevel(level).levelCount(1);
                        result = vkCreateImageView(device, viewInfo, null, handle);
                        if (result != VK_SUCCESS) {
                            throw new IllegalStateException("vkCreateImageView (spd mip " + level
                                    + ") for pack target " + target.spec.name() + " failed: " + result);
                        }
                        mipViews[level] = handle.get(0);
                    }
                    out.spdMipViews = mipViews;
                    out.spdPassSets = mipSpd.allocatePassSets(mipViews);
                }
            } else {
                out.sampledView = out.view;
            }
            out.layout = VK_IMAGE_LAYOUT_UNDEFINED;
        }
    }

    /**
     * Whether Compute SPD mipmap generation should be enabled for the active GPU.
     * <p>
     * Compute SPD requires {@code VK_IMAGE_USAGE_STORAGE_BIT} on mipmapped colour
     * render targets. On Intel Gen9.5 integrated GPUs (e.g. UHD 630 under Mesa ANV),
     * adding {@code VK_IMAGE_USAGE_STORAGE_BIT} forces the driver to disable CCS_E
     * lossless colour compression ({@code ISL_AUX_USAGE_NONE}) on those primary
     * render targets across every stage (gbuffers, deferred, composite, final),
     * severely amplifying shared-DDR bandwidth pressure. Integrated GPUs therefore
     * keep CCS_E enabled and fall back to {@code vkCmdBlitImage} for mip chains.
     */
    static boolean shouldUseComputeSpdMip(int deviceType) {
        return shouldUseComputeSpdMip(deviceType,
                org.soutalab.facet.vulkan.VulkanContext.driverId());
    }

    /**
     * The gate with the driver id taken explicitly (issue #6435): the one-arg
     * form reads {@code VulkanContext.driverId()}, a static set by whichever
     * device was created last in the process, which made the PackMipSpdTest
     * pin depend on test execution order in the JVM fork. Tests pin the
     * driver id through this seam instead of relying on the live static.
     */
    static boolean shouldUseComputeSpdMip(int deviceType, int driverId) {
        if (deviceType == org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU) {
            return false;
        }
        // packpath-attack-1205 A/B probe: an explicit -Dfacet.debug.probes=
        // facet.debug.packSpdMip=<bool> wins over the defaults below, so one jar
        // can still price both mip paths in an A/B leg.
        String probe = org.soutalab.facet.core.FacetDebugFlags.probeString("facet.debug.packSpdMip");
        if (probe != null) {
            return org.soutalab.facet.core.DebugProps.parse(probe, true);
        }
        // Measured (PR #592 A/B leg, RX 6400 / Mesa RADV, BSL fly RD12, warm
        // FACET_PASS_GPU n=11 per arm): the STORAGE bit that Compute SPD needs
        // taxes every mipmapped colour target on RADV (DCC loss) — the blit
        // path was faster on wholeFrameGpu (median 8176 -> 7123 us, -12.9%)
        // and gbuffers (-12.8%). Mesa RADV therefore takes the blit path by
        // default, like integrated GPUs. Other discrete drivers keep SPD:
        // the tax is unmeasured there. An unqueried driver id (-1) also keeps
        // the historical behaviour.
        return driverId
                != org.lwjgl.vulkan.KHRDriverProperties.VK_DRIVER_ID_MESA_RADV_KHR;
    }

    /** The full mip chain length of an extent: floor(log2(max(w, h))) + 1. */
    static int mipLevelsFor(int width, int height) {
        int max = Math.max(width, height);
        return max <= 1 ? 1 : 32 - Integer.numberOfLeadingZeros(max);
    }

    /**
     * The downsampling filter of one mip-generation blit. Colour chains
     * filter linearly; depth chains must not - a linear blend of two depth
     * values is a depth that exists nowhere in the scene, and the packs read
     * the depth chain as geometry (depth of field, SSAO), not as colour.
     */
    static int mipFilterFor(boolean depth) {
        return depth ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
    }

    /**
     * The blit filter for one target's chain: depth and integer-format
     * chains blit with nearest. An integer shadowcolor format
     * ({@code shadowcolor0Format = RGBA8UI} with mipmap generation on)
     * has no linear filtering in Vulkan - the sampler seat already
     * resolves integer targets to nearest for the same reason - so a
     * LINEAR mip blit over it is an invalid filter for the format,
     * not a downsample choice.
     */
    static int mipFilterFor(boolean depth, int format) {
        return depth || PackCustomImages.isIntegerFormat(format)
                ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
    }

    /**
     * Arms the frame's clears: every image of a target whose spec clears is
     * cleared by its first write of the frame. Both sides of a ping-pong pair
     * are armed - which side a pass writes first depends on the pass (ordinary
     * draws land on the read side, feedback-isolated draws and flip passes on
     * the write side), and arming only the write side left the read side
     * loaded with the previous frame's content forever once its creation arm
     * was consumed (ledger R-200, hunt O-1: even an odd flip count stayed
     * uncleared every frame, because the deferred flip pass consumed the one
     * armed side). Sampling never consumes an arm, so a side that is only
     * read this frame simply keeps its content. Non-clearing targets keep
     * the arm state their content dictates (armed only until first written
     * after a resize), so history content is loaded, never cleared.
     */
    void beginFrame() {
        for (Target target : distinctTargets()) {
            if (target.spec.clear()) {
                for (TargetImage image : target.images) {
                    image.clearArmed = true;
                    if (image.aliased) {
                        image.layout = VK_IMAGE_LAYOUT_UNDEFINED;
                        image.visibleReadStages = 0L;
                        image.readStagesUsed = 0L;
                        image.attachmentWritePending = false;
                    }
                }
            }
        }
    }

    static boolean isDepth(PackExecutionPlan.RenderTargetSpec spec) {
        return spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.DEPTH_TEXTURE
                || spec.kind() == PackExecutionPlan.RenderTargetSpec.Kind.SHADOW_MAP;
    }

    boolean has(String name) {
        return targets.containsKey(name);
    }

    int width(String name) {
        return targets.get(name).width;
    }

    int height(String name) {
        return targets.get(name).height;
    }

    PackExecutionPlan.RenderTargetSpec spec(String name) {
        return targets.get(name).spec;
    }

    /**
     * The spec for {@code name}, or {@code null} when the target is absent - the
     * single-lookup form of the {@code has(name)} + {@code spec(name)} pair
     * (prodwave24 C3). {@code targets} is not structurally modified while a
     * frame records (beginFrame only touches values), so one {@code get}
     * answers both questions with the same result.
     */
    PackExecutionPlan.RenderTargetSpec specOrNull(String name) {
        PackAttachments.Target target = targets.get(name);
        return target == null ? null : target.spec;
    }

    /** The image view sampled by later passes (the read side of a ping-pong pair). */
    long readView(String name) {
        return readTarget(name).read().sampledView;
    }

    /** The attachment image view on the read side of a target (used by Lane 4 Tier 1 compose). */
    long readAttachmentView(String name) {
        return readTarget(name).read().view;
    }

    /**
     * The cached {@code DONT_CARE}-load variant of the named target's current attachment
     * view (#1822), for the fullscreen optimizers' load-op-only rewrite. {@code alternate}
     * selects the same image {@link #activeTargets} built {@code current} from (the write
     * side of a ping-pong pair when the pass flips the target, the read side otherwise).
     * Returns {@code null} when the name is unknown or the image behind the name no longer
     * presents {@code current}'s handle - the caller then falls back to allocating the
     * rewritten view, so a lookup miss is never a behaviour change.
     */
    ActiveRenderTargets.RenderTargetView dontCareAttachmentView(
            String name, boolean alternate, ActiveRenderTargets.RenderTargetView current) {
        Target target = targets.get(name);
        if (target == null) {
            return null;
        }
        return dontCareViewFor(alternate ? target.write() : target.read(), current);
    }

    /** The per-image cached rewrite behind {@link #dontCareAttachmentView}, split out device-free. */
    static ActiveRenderTargets.RenderTargetView dontCareViewFor(
            TargetImage image, ActiveRenderTargets.RenderTargetView current) {
        if (image == null || current == null || image.view != current.imageViewHandle()) {
            return null;
        }
        return image.dontCareView(current.format(), current.storeOp());
    }

    /**
     * Whether the named target's sampled view spans a generated mip chain -
     * the ground truth the sampler LOD pin reads (issue #429 section 8-4):
     * only a target the plan declared mipmap-enabled carries levels past 0,
     * and only those levels are ever written (by the mip generation blits).
     */
    boolean hasMipChain(String name) {
        Target target = readTarget(name);
        return target != null && target.mipLevels > 1;
    }

    boolean pingPong(String name) {
        Target target = targets.get(name);
        return target != null && target.spec.pingPong();
    }

    long readImage(String name) {
        Target target = readTarget(name);
        return target == null ? 0L : target.read().image;
    }

    int readLayout(String name) {
        Target target = readTarget(name);
        return target == null ? VK_IMAGE_LAYOUT_UNDEFINED : target.read().layout;
    }

    int widthOf(String name) {
        Target target = targets.get(name);
        return target == null ? 0 : target.width;
    }

    int heightOf(String name) {
        Target target = targets.get(name);
        return target == null ? 0 : target.height;
    }

    /**
     * Exact snapshot of all mutable CPU-side attachment state (ping-pong read indices,
     * image layouts, read-stage visibility, pending attachment writes, clear-armed flags,
     * mip-dirty flags, shadowtex1 alias flag, and resize generation) used to validate and
     * replay pre-recorded primary command buffers for fullscreen pass chains.
     */
    static final class StateSnapshot {
        final long resizeGen;
        final boolean shadowTex1Aliased;
        final int[] readIndices;
        final int[] layouts;
        final long[] visibleReadStages;
        final long[] readStagesUsed;
        final boolean[] attachmentWritePending;
        final boolean[] clearArmed;
        final boolean[] mipDirty;
        final long[] halfResKeys;
        final int[] halfResLayouts;

        StateSnapshot(long resizeGen, boolean shadowTex1Aliased,
                      int[] readIndices, int[] layouts,
                      long[] visibleReadStages, long[] readStagesUsed,
                      boolean[] attachmentWritePending, boolean[] clearArmed,
                      boolean[] mipDirty,
                      long[] halfResKeys, int[] halfResLayouts) {
            this.resizeGen = resizeGen;
            this.shadowTex1Aliased = shadowTex1Aliased;
            this.readIndices = readIndices;
            this.layouts = layouts;
            this.visibleReadStages = visibleReadStages;
            this.readStagesUsed = readStagesUsed;
            this.attachmentWritePending = attachmentWritePending;
            this.clearArmed = clearArmed;
            this.mipDirty = mipDirty;
            this.halfResKeys = halfResKeys;
            this.halfResLayouts = halfResLayouts;
        }
    }

    StateSnapshot captureStateSnapshot() {
        int targetCount = distinctTargets.length;
        int imageCount = 0;
        for (int i = 0; i < targetCount; i++) {
            imageCount += distinctTargets[i].images.length;
        }
        int[] readIndices = new int[targetCount];
        int[] layouts = new int[imageCount];
        long[] visibleReadStages = new long[imageCount];
        long[] readStagesUsed = new long[imageCount];
        boolean[] attachmentWritePending = new boolean[imageCount];
        boolean[] clearArmed = new boolean[imageCount];
        boolean[] mipDirty = new boolean[imageCount];
        int imgIdx = 0;
        for (int i = 0; i < targetCount; i++) {
            Target t = distinctTargets[i];
            readIndices[i] = t.readIndex;
            for (TargetImage img : t.images) {
                layouts[imgIdx] = img.layout;
                visibleReadStages[imgIdx] = img.visibleReadStages;
                readStagesUsed[imgIdx] = img.readStagesUsed;
                attachmentWritePending[imgIdx] = img.attachmentWritePending;
                clearArmed[imgIdx] = img.clearArmed;
                mipDirty[imgIdx] = img.mipDirty;
                imgIdx++;
            }
        }
        int hrCount = halfResPool.size();
        long[] hrKeys = new long[hrCount];
        int[] hrLayouts = new int[hrCount];
        int hrIdx = 0;
        for (Long2ObjectMap.Entry<HalfResScratch> e : halfResPool.long2ObjectEntrySet()) {
            hrKeys[hrIdx] = e.getLongKey();
            hrLayouts[hrIdx] = e.getValue().layout;
            hrIdx++;
        }
        return new StateSnapshot(resizeGeneration, shadowTex1AliasedToShadowTex0,
                readIndices, layouts, visibleReadStages, readStagesUsed,
                attachmentWritePending, clearArmed, mipDirty, hrKeys, hrLayouts);
    }

    boolean matchesStateSnapshot(StateSnapshot snap) {
        if (snap == null || snap.resizeGen != resizeGeneration
                || snap.shadowTex1Aliased != shadowTex1AliasedToShadowTex0
                || snap.readIndices.length != distinctTargets.length) {
            return false;
        }
        int imgIdx = 0;
        for (int i = 0; i < distinctTargets.length; i++) {
            Target t = distinctTargets[i];
            if (snap.readIndices[i] != t.readIndex) {
                return false;
            }
            for (TargetImage img : t.images) {
                if (snap.layouts[imgIdx] != img.layout
                        || snap.visibleReadStages[imgIdx] != img.visibleReadStages
                        || snap.readStagesUsed[imgIdx] != img.readStagesUsed
                        || snap.attachmentWritePending[imgIdx] != img.attachmentWritePending
                        || snap.clearArmed[imgIdx] != img.clearArmed
                        || snap.mipDirty[imgIdx] != img.mipDirty) {
                    return false;
                }
                imgIdx++;
            }
        }
        if (snap.halfResKeys.length != halfResPool.size()) {
            return false;
        }
        for (int i = 0; i < snap.halfResKeys.length; i++) {
            HalfResScratch s = halfResPool.get(snap.halfResKeys[i]);
            if (s == null || s.layout != snap.halfResLayouts[i]) {
                return false;
            }
        }
        return true;
    }

    void applyStateSnapshot(StateSnapshot snap) {
        int imgIdx = 0;
        boolean changed = false;
        for (int i = 0; i < distinctTargets.length; i++) {
            Target t = distinctTargets[i];
            if (t.readIndex != snap.readIndices[i]) {
                t.readIndex = snap.readIndices[i];
                if (t.spec.pingPong()) {
                    pingPongState.toggle(t.pingPongBit);
                }
                changed = true;
            }
            for (TargetImage img : t.images) {
                img.layout = snap.layouts[imgIdx];
                img.visibleReadStages = snap.visibleReadStages[imgIdx];
                img.readStagesUsed = snap.readStagesUsed[imgIdx];
                img.attachmentWritePending = snap.attachmentWritePending[imgIdx];
                img.clearArmed = snap.clearArmed[imgIdx];
                img.mipDirty = snap.mipDirty[imgIdx];
                imgIdx++;
            }
        }
        for (int i = 0; i < snap.halfResKeys.length; i++) {
            HalfResScratch s = halfResPool.get(snap.halfResKeys[i]);
            if (s != null) {
                s.layout = snap.halfResLayouts[i];
            }
        }
        if (changed) {
            attachmentVersion++;
        }
    }

    /** Advances a ping-pong target: what was just written becomes what is read. */
    void flip(String name) {
        Target target = targets.get(name);
        if (target != null && target.spec.pingPong()) {
            target.flip();
            pingPongState.toggle(target.pingPongBit);
            attachmentVersion++;
        }
    }

    /**
     * Builds the attachment set for a pass's declared outputs: the one depth-kind output is
     * the depth attachment, the rest are color attachments in declared order.
     *
     * <p>A second depth-kind output is a plan error and fails here, explicitly: a rendering
     * scope holds exactly one depth attachment, and the previous shape of this method
     * silently demoted the extra depth target (the shadow pass's {@code shadowtex1}) to a
     * colour attachment. That put a depth format at the head of the colour format list the
     * pipeline factory was handed - BSL's shadow generation died on the resulting blend
     * count mismatch in Java, Complementary's passed the same list to
     * vkCreateGraphicsPipelines and segfaulted inside the ANV driver
     * (PACK-CONFIRM-LEG-VERDICTS-2026-11-29). Failing in Java keeps the next plan error of
     * this shape a readable frame failure instead of driver input.
     *
     * @param clear whether attachments clear on load; the first terrain kind of a stage clears
     *              (pack stages own their targets outright), later kinds and the non-terrain
     *              windows load, so what earlier kinds drew survives
     */
    ActiveRenderTargets activeTargets(List<String> outputNames, boolean clear) {
        return activeTargets(outputNames, clear, outputNames, null);
    }

    /** The format shape of one output set: colour formats in output order, plus the depth format (0 when none). */
    record FormatShape(List<Integer> colorFormats, int depthFormat) {
    }

    /**
     * The {@link FormatShape} of {@code outputNames}, read from the target
     * specs only - for pipeline prewarm (q-facet-v040-1697). Unlike
     * {@link #activeTargets} this touches no per-frame state (clearArmed,
     * mip dirtiness, flip parity), so asking for the shape never changes what
     * the pass that later builds the real targets does.
     */
    FormatShape formatShapeOf(List<String> outputNames) {
        List<Integer> colors = new ArrayList<>();
        int depthFormat = 0;
        for (String name : outputNames) {
            Target target = targets.get(name);
            if (target == null) {
                continue;
            }
            if (isDepth(target.spec)) {
                depthFormat = target.spec.format();
            } else {
                colors.add(target.spec.format());
            }
        }
        return new FormatShape(colors, depthFormat);
    }

    ActiveRenderTargets activeTargets(List<String> outputNames, boolean clear, Collection<String> alternateOutputs) {
        return activeTargets(outputNames, clear, alternateOutputs, null);
    }

    /**
     * Builds the dynamic-rendering attachment list for a pass. When {@code activeColorNames}
     * is non-null, any colour target not in {@code activeColorNames} is emitted with
     * {@code VK_NULL_HANDLE} ({@code imageView = 0L}), {@code VK_FORMAT_UNDEFINED} and
     * {@code DONT_CARE} load/store ops: Vulkan 1.3 dynamic rendering skips all load, clear,
     * and store memory traffic for null-view attachments while keeping
     * {@code colorAttachmentCount} aligned. The UNDEFINED format is load-bearing, not
     * cosmetic: without the {@code dynamicRenderingUnusedAttachments} feature (never
     * enabled here), VUID-vkCmdDraw-dynamicRenderingUnusedAttachments-08912 requires the
     * bound pipeline's {@code VkPipelineRenderingCreateInfo} format at a null-view index
     * to be VK_FORMAT_UNDEFINED, so every pipeline derivation must read the format from
     * these views (the DirectGl sink's NO_ATTACHMENT precedent), never from the target
     * spec. Skipped targets keep their {@code clearArmed} and {@code mipDirty} state
     * untouched so the first stage that actually writes them clears them normally.
     */
    ActiveRenderTargets activeTargets(List<String> outputNames, boolean clear,
                                      Collection<String> alternateOutputs,
                                      Collection<String> activeColorNames) {
        // Built into a plain array and handed over through the trusted-list
        // factory: the old ArrayList + record copyOf shape paid for two
        // backing arrays and the list object on every pass (#1822).
        ActiveRenderTargets.RenderTargetView[] colors =
                new ActiveRenderTargets.RenderTargetView[outputNames.size()];
        int colorCount = 0;
        ActiveRenderTargets.RenderTargetView depth = null;
        String depthName = null;
        int width = 0;
        int height = 0;
        // Indexed loop: this runs per pass/stage build (~7-12/frame) and the
        // enhanced-for iterator over the caller's output list was a per-call
        // allocation (#1822). The loop never mutates outputNames.
        for (int nameIdx = 0; nameIdx < outputNames.size(); nameIdx++) {
            String name = outputNames.get(nameIdx);
            Target target = targets.get(name);
            if (target == null) {
                continue;
            }
            boolean depthTarget = isDepth(target.spec);
            if (!depthTarget && activeColorNames != null && !activeColorNames.contains(name)) {
                colors[colorCount++] = NULL_COLOR_VIEW;
                width = Math.max(width, target.width);
                height = Math.max(height, target.height);
                continue;
            }
            TargetImage writeImage = alternateOutputs.contains(name) ? target.write() : target.read();
            // The load op is per target, not per pass: a target clears only
            // while its clear is armed (see TargetImage.clearArmed) and this
            // variant may clear at all. Building the view consumes the arm, so
            // the first writer of a frame clears a clearing target and every
            // later writer loads - and a non-clearing history target loads from
            // its second write onward, across frames.
            boolean clearThis = clear && writeImage.clearArmed;
            if (clear) {
                writeImage.clearArmed = false;
            }
            writeImage.mipDirty = true;
            ActiveRenderTargets.RenderTargetView view =
                    writeImage.attachmentView(target.spec.format(), clearThis);
            if (depthTarget) {
                if (depth != null) {
                    throw new IllegalStateException("pack pass outputs " + outputNames
                            + " name two depth targets (" + depthName + ", " + name
                            + "); a rendering scope holds one depth attachment");
                }
                depth = view;
                depthName = name;
            } else {
                colors[colorCount++] = view;
            }
            width = Math.max(width, target.width);
            height = Math.max(height, target.height);
        }
        if (width == 0) {
            width = viewWidth;
            height = viewHeight;
        }
        return new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(colors, colorCount), depth, width, height);
    }

    /** Transitions the write image of a target to an attachment layout. */
    void transitionWriteToAttachment(VkCommandBuffer cmd, String name) {
        transitionToAttachment(cmd, name, true);
    }

    void transitionToAttachment(VkCommandBuffer cmd, String name, boolean alternate) {
        transitionToAttachment(cmd, name, alternate, false);
    }

    /**
     * Transitions a target's write (or read, when {@code alternate == false}) image to its
     * attachment layout. When {@code discardPrevious} is true for a colour target, the barrier
     * keeps the prior layout's source stage/access masks for synchronization while declaring
     * {@code oldLayout = VK_IMAGE_LAYOUT_UNDEFINED}, letting Mesa ANV / RADV discard prior
     * colour and CCS/DCC aux contents without a decompress/resolve before full-screen overwrite.
     */
    void transitionToAttachment(VkCommandBuffer cmd, String name, boolean alternate,
                                boolean discardPrevious) {
        Target target = targets.get(name);
        if (target == null) {
            return;
        }
        boolean depth = isDepth(target.spec);
        int attLayout = depth
                ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        TargetImage image = alternate ? target.write() : target.read();
        if (discardPrevious && !depth) {
            transitionDiscarding(cmd, target, image, attLayout);
        } else {
            int aspectMask = depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
            recordAttachmentTransitionPending(image, aspectMask, target.mipLevels, attLayout);
        }
    }

    /** Transitions the read image of a target to shader-read layout, mip chain requested. */
    void transitionReadToSampled(VkCommandBuffer cmd, String name) {
        transitionReadToSampled(cmd, name, true,
                stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    }

    void transitionReadToSampled(VkCommandBuffer cmd, String name, boolean needsMip) {
        transitionReadToSampled(cmd, name, needsMip,
                stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL));
    }

    void transitionReadToSampled(VkCommandBuffer cmd, String name, boolean needsMip,
                                 long consumerStageMask) {
        Target target = readTarget(name);
        if (target == null) {
            return;
        }
        TargetImage read = target.read();
        if (needsMip && target.mipLevels > 1 && read.mipDirty) {
            // The chain is generated from the written level 0 before the image
            // is sampled: LOD reads (bloom, exposure, SSR, DoF) otherwise clamp
            // to level 0 whatever the shader asks for.
            generateMipmaps(cmd, target, read);
            read.mipDirty = false;
        }
        int aspectMask = isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        recordSampledTransitionPending(read, aspectMask, target.mipLevels, consumerStageMask);
    }

    /**
     * Transitions the read image of a depth target to {@code VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL}
     * so it can be simultaneously bound as a read-only depth attachment (for hardware Early-Z /
     * Depth Bounds Test) and sampled by the fragment shader in the same rendering scope.
     */
    void transitionReadToDepthReadOnly(VkCommandBuffer cmd, String name) {
        Target target = targets.get(name);
        if (target == null || !isDepth(target.spec)) {
            return;
        }
        transition(cmd, target, target.read(), VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL);
    }

    /**
     * Value-keyed memo for the pure {@link ActiveRenderTargets} transforms
     * below (#1822). {@link #deriveLoadVariant} and
     * {@link #discardUnusedColorAttachments} are pure functions of their
     * inputs, and the shadow stage rebuilds a value-equal input on every
     * frame in steady state (the views come from the per-image caches in
     * {@link TargetImage}), so a small memo serves the previously built
     * result instance instead of re-allocating the list, the rewritten
     * views, the {@code ActiveRenderTargets} and its defensive list copy
     * on every stage. Keys are compared by value (records and lists), so
     * any component change misses and rebuilds - a stale result is never
     * returned. The result is immutable, so sharing one instance across
     * frames is safe. Capacity covers the shadow stage's alternating
     * clear/load inputs with room to spare; eviction is round-robin and
     * only ever costs a rebuild. Synchronized because the transforms are
     * static; contention is one short lookup per shadow stage.
     */
    static final class TargetsTransformMemo {
        private static final int CAPACITY = 4;

        private record Entry(ActiveRenderTargets input, List<String> outputTargets,
                             Set<String> deadColorTargets, ActiveRenderTargets result) {

            // The key tables are frozen at store time: retaining the
            // caller's list/set live would let a later write through
            // them move this entry's key, so a lookup carrying the
            // mutated tables would match by identity and be served the
            // result computed for the values they held at store time -
            // the stale result the memo contract above rules out. The
            // copies keep null elements (the discard transform reads
            // null output names as non-colour slots) and the null
            // tables the load-variant memo stores. Copying happens
            // only on a memo miss, never on the steady-state lookup.
            private Entry {
                outputTargets = outputTargets == null ? null
                        : java.util.Collections.unmodifiableList(new ArrayList<>(outputTargets));
                deadColorTargets = deadColorTargets == null ? null
                        : java.util.Collections.unmodifiableSet(new LinkedHashSet<>(deadColorTargets));
            }
        }

        private final Entry[] entries = new Entry[CAPACITY];
        private int size;
        private int victim;

        synchronized ActiveRenderTargets lookup(ActiveRenderTargets input,
                                                List<String> outputTargets,
                                                Set<String> deadColorTargets) {
            for (int i = 0; i < size; i++) {
                Entry entry = entries[i];
                if (entry.input().equals(input)
                        && Objects.equals(entry.outputTargets(), outputTargets)
                        && Objects.equals(entry.deadColorTargets(), deadColorTargets)) {
                    return entry.result();
                }
            }
            return null;
        }

        synchronized void store(ActiveRenderTargets input, List<String> outputTargets,
                                Set<String> deadColorTargets, ActiveRenderTargets result) {
            entries[victim] = new Entry(input, outputTargets, deadColorTargets, result);
            victim = (victim + 1) % CAPACITY;
            if (size < CAPACITY) {
                size++;
            }
        }
    }

    private static final TargetsTransformMemo LOAD_VARIANT_MEMO = new TargetsTransformMemo();
    private static final TargetsTransformMemo DISCARD_UNUSED_MEMO = new TargetsTransformMemo();

    /**
     * Rewrites every colour attachment whose load op is {@code CLEAR} to
     * {@code DONT_CARE} (C-3a): a fullscreen pass that is opaque (blending off,
     * full RGBA write mask on every attachment it declares) and covers its whole
     * viewport overwrites every pixel of those attachments, so loading them - or
     * clearing them first - is dead bandwidth. The clear arm the caller consumed
     * stays consumed: the target's clear happened or was made moot by this pass'
     * own full overwrite.
     *
     * <p>The depth attachment is never rewritten: a fullscreen pass may still
     * depth-test against it.
     */
    ActiveRenderTargets discardColorClearLoads(ActiveRenderTargets targets) {
        return discardColorLoads(targets, false);
    }

    /**
     * C-3a / B-9: rewrites colour attachment {@code CLEAR} load ops (and {@code LOAD}
     * load ops when {@code includeLoad} is true, i.e. the fragment shader has no
     * {@code discard}/kill instruction) to {@code DONT_CARE}. Depth is never touched.
     */
    static ActiveRenderTargets discardColorLoads(ActiveRenderTargets targets, boolean includeLoad) {
        List<ActiveRenderTargets.RenderTargetView> current = targets.colorAttachments();
        int count = current.size();
        boolean needsChange = false;
        for (int i = 0; i < count; i++) {
            ActiveRenderTargets.LoadOp loadOp = current.get(i).loadOp();
            if (loadOp == ActiveRenderTargets.LoadOp.CLEAR
                    || (includeLoad && loadOp == ActiveRenderTargets.LoadOp.LOAD)) {
                needsChange = true;
                break;
            }
        }
        if (!needsChange) {
            return targets;
        }
        // Trusted-array build (#1822, same shape as activeTargets): the count
        // is exact and the array is not retained, so no ArrayList and no
        // record copyOf copy.
        ActiveRenderTargets.RenderTargetView[] colors =
                new ActiveRenderTargets.RenderTargetView[count];
        for (int i = 0; i < count; i++) {
            ActiveRenderTargets.RenderTargetView view = current.get(i);
            if (view.loadOp() == ActiveRenderTargets.LoadOp.CLEAR
                    || (includeLoad && view.loadOp() == ActiveRenderTargets.LoadOp.LOAD)) {
                colors[i] = new ActiveRenderTargets.RenderTargetView(view.imageViewHandle(),
                        view.format(), ActiveRenderTargets.LoadOp.DONT_CARE, view.storeOp());
            } else {
                colors[i] = view;
            }
        }
        return new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(colors, count), targets.depthAttachment(),
                targets.width(), targets.height());
    }

    /**
     * PR-A: rewrites colour attachments whose target names are in {@code deadColorTargets}
     * (provably unread by every pass in the pack) to {@code LoadOp.DONT_CARE} and
     * {@code StoreOp.DONT_CARE}, eliding dead clear/load/store VRAM bandwidth while
     * keeping the attachment format layout intact for pipeline compatibility.
     */
    static ActiveRenderTargets discardUnusedColorAttachments(
            ActiveRenderTargets targets, List<String> outputTargets, Set<String> deadColorTargets) {
        List<ActiveRenderTargets.RenderTargetView> current = targets.colorAttachments();
        int colorCount = current.size();
        if (deadColorTargets == null || deadColorTargets.isEmpty() || colorCount == 0) {
            return targets;
        }
        int foundColors = 0;
        boolean needsChange = false;
        for (int i = 0; i < outputTargets.size(); i++) {
            String name = outputTargets.get(i);
            if (name != null && !name.startsWith("depthtex") && !name.startsWith("shadowtex")) {
                if (foundColors < colorCount && !needsChange && deadColorTargets.contains(name)) {
                    ActiveRenderTargets.RenderTargetView view = current.get(foundColors);
                    if (view.loadOp() != ActiveRenderTargets.LoadOp.DONT_CARE
                            || view.storeOp() != ActiveRenderTargets.StoreOp.DONT_CARE) {
                        needsChange = true;
                    }
                }
                foundColors++;
            }
        }
        if (foundColors != colorCount || !needsChange) {
            return targets;
        }
        ActiveRenderTargets memoized = DISCARD_UNUSED_MEMO.lookup(
                targets, outputTargets, deadColorTargets);
        if (memoized != null) {
            return memoized;
        }
        // Trusted-array build (#1822, same shape as activeTargets): the
        // foundColors == colorCount check above guarantees the loop fills
        // exactly colorCount slots, and the array is not retained (only the
        // built record is memoized), so no ArrayList and no copyOf copy.
        ActiveRenderTargets.RenderTargetView[] colors =
                new ActiveRenderTargets.RenderTargetView[colorCount];
        int colorIdx = 0;
        for (int i = 0; i < outputTargets.size(); i++) {
            String name = outputTargets.get(i);
            if (name != null && !name.startsWith("depthtex") && !name.startsWith("shadowtex")) {
                ActiveRenderTargets.RenderTargetView view = current.get(colorIdx);
                if (deadColorTargets.contains(name)
                        && (view.loadOp() != ActiveRenderTargets.LoadOp.DONT_CARE
                            || view.storeOp() != ActiveRenderTargets.StoreOp.DONT_CARE)) {
                    colors[colorIdx] = new ActiveRenderTargets.RenderTargetView(view.imageViewHandle(),
                            view.format(), ActiveRenderTargets.LoadOp.DONT_CARE,
                            ActiveRenderTargets.StoreOp.DONT_CARE);
                } else {
                    colors[colorIdx] = view;
                }
                colorIdx++;
            }
        }
        ActiveRenderTargets result = new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(colors, colorCount), targets.depthAttachment(),
                targets.width(), targets.height());
        DISCARD_UNUSED_MEMO.store(targets, outputTargets, deadColorTargets, result);
        return result;
    }

    /**
     * P-1 (PRODPACK-2026-12-07): derives the all-LOAD variant of an attachment set
     * built with {@code clear=true}, without a second {@link #activeTargets} build.
     * The {@code clear=false} build of the same outputs produces exactly this set:
     * it consumes no {@code clearArmed} (consumption is gated on {@code clear}) and
     * every view it emits carries {@code LoadOp.LOAD} with the same handle, format
     * and store op, so rewriting the load ops of the clear variant is identical.
     * Returns the input unchanged when every view already loads.
     */
    static ActiveRenderTargets deriveLoadVariant(ActiveRenderTargets targets) {
        List<ActiveRenderTargets.RenderTargetView> current = targets.colorAttachments();
        int count = current.size();
        ActiveRenderTargets.RenderTargetView depth = targets.depthAttachment();
        boolean needsChange = depth != null && depth.loadOp() != ActiveRenderTargets.LoadOp.LOAD;
        if (!needsChange) {
            for (int i = 0; i < count; i++) {
                if (current.get(i).loadOp() != ActiveRenderTargets.LoadOp.LOAD) {
                    needsChange = true;
                    break;
                }
            }
        }
        if (!needsChange) {
            return targets;
        }
        ActiveRenderTargets memoized = LOAD_VARIANT_MEMO.lookup(targets, null, null);
        if (memoized != null) {
            return memoized;
        }
        // Trusted-array build (#1822, same shape as activeTargets): the count
        // is exact and the array is not retained (only the built record is
        // memoized), so no ArrayList and no record copyOf copy.
        ActiveRenderTargets.RenderTargetView[] colors =
                new ActiveRenderTargets.RenderTargetView[count];
        for (int i = 0; i < count; i++) {
            ActiveRenderTargets.RenderTargetView view = current.get(i);
            if (view.loadOp() != ActiveRenderTargets.LoadOp.LOAD) {
                colors[i] = new ActiveRenderTargets.RenderTargetView(view.imageViewHandle(),
                        view.format(), ActiveRenderTargets.LoadOp.LOAD, view.storeOp());
            } else {
                colors[i] = view;
            }
        }
        if (depth != null && depth.loadOp() != ActiveRenderTargets.LoadOp.LOAD) {
            depth = new ActiveRenderTargets.RenderTargetView(depth.imageViewHandle(),
                    depth.format(), ActiveRenderTargets.LoadOp.LOAD, depth.storeOp());
        }
        ActiveRenderTargets result = new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(colors, count), depth,
                targets.width(), targets.height());
        LOAD_VARIANT_MEMO.store(targets, null, null, result);
        return result;
    }

    /**
     * Publishes a layout the read image was moved to by a seat that records its own
     * barriers outside this tracker (the Lane 1 Hi-Z build, C-2a). The tracker's own
     * transitions keep working from the recorded layout, so the next boundary is a
     * no-op instead of a transition from a stale layout.
     */
    void noteReadLayout(String name, int layout) {
        Target target = readTarget(name);
        if (target != null) {
            TargetImage read = target.read();
            read.layout = layout;
            read.attachmentWritePending = false;
            if (layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL) {
                read.visibleReadStages = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
                read.readStagesUsed = org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT;
            } else {
                read.visibleReadStages = 0L;
                read.readStagesUsed = 0L;
            }
        }
    }

    /** Notes a storage-image write of a target's read image (a compute pass output). */
    void noteStorageWrite(String name) {
        Target target = targets.get(name);
        if (target == null) {
            return;
        }
        TargetImage read = target.read();
        read.mipDirty = true;
        read.clearArmed = false;
        read.visibleReadStages = 0L;
        read.readStagesUsed = 0L;
        read.attachmentWritePending = false;
    }

    /**
     * Generates the mip chain of one written image by successive blits. On
     * entry the image sits in its tracked layout; the entry transitions are
     * batched into a single barrier flush, and on exit every level has been
     * retired directly to SHADER_READ_ONLY_OPTIMAL with the tracked layout
     * saying so, so the caller's sampled transition elides.
     */
    private void generateMipmaps(VkCommandBuffer cmd, Target target, TargetImage image) {
        if (target.spdMipEligible && image.spdPassSets != null) {
            generateMipmapsSpd(cmd, target, image);
            return;
        }
        // Batch level 0 -> TRANSFER_SRC and all destination levels 1..mipLevels-1
        // (UNDEFINED -> TRANSFER_DST) into a single entry barrier, then retire each
        // finished level directly into SHADER_READ_ONLY_OPTIMAL so the caller's
        // sampled transition elides the redundant whole-chain barrier.
        barrierLevel(cmd, target, image, 0, image.layout, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        barrierLevels(cmd, target, image, 1, target.mipLevels - 1,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        flushBarriers(cmd);
        int aspectMask = isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        int filter = mipFilterFor(isDepth(target.spec), target.spec.format());
        int width = target.width;
        int height = target.height;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageBlit.Buffer blits = org.lwjgl.vulkan.VkImageBlit.calloc(1, stack);
            for (int level = 1; level < target.mipLevels; level++) {
                int nextWidth = Math.max(1, width >> 1);
                int nextHeight = Math.max(1, height >> 1);
                blits.get(0).srcSubresource()
                        .aspectMask(aspectMask)
                        .mipLevel(level - 1).baseArrayLayer(0).layerCount(1);
                blits.get(0).srcOffsets(0).set(0, 0, 0);
                blits.get(0).srcOffsets(1).set(width, height, 1);
                blits.get(0).dstSubresource()
                        .aspectMask(aspectMask)
                        .mipLevel(level).baseArrayLayer(0).layerCount(1);
                blits.get(0).dstOffsets(0).set(0, 0, 0);
                blits.get(0).dstOffsets(1).set(nextWidth, nextHeight, 1);
                org.lwjgl.vulkan.VK13.vkCmdBlitImage(cmd,
                        image.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        blits, filter);
                barrierLevel(cmd, target, image, level - 1,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                if (level + 1 < target.mipLevels) {
                    barrierLevel(cmd, target, image, level,
                            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                    flushBarriers(cmd);
                } else {
                    // Final mip level's transition to SHADER_READ_ONLY_OPTIMAL stays queued
                    // so it folds into the caller's next pass flushBarriers(cmd).
                    barrierLevel(cmd, target, image, level,
                            VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                }
                width = nextWidth;
                height = nextHeight;
            }
        }
        image.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        image.visibleReadStages = stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        image.readStagesUsed = 0L;
        image.attachmentWritePending = false;
    }

    /**
     * One mip level's layout transition, with the whole image's access
     * masks: accumulated like every transition (P0-1) - the mip generator
     * flushes the accumulated set before each blit that depends on it. The
     * {@code cmd} parameter is retained for call-shape stability with the
     * other transition seats; recording happens in {@link #flushBarriers}.
     */
    /**
     * Generates the colour mip chain via Compute SPD (C-1b): 4 mip levels per LDS
     * dispatch (2-3 dispatches + 2-3 barriers for 1280x720..3840x2160 instead of 10
     * serial BLORP {@code vkCmdBlitImage} passes + 10 barriers). On exit every mip level
     * sits uniformly in {@code VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL}.
     */
    private void generateMipmapsSpd(VkCommandBuffer cmd, Target target, TargetImage image) {
        barrierLevel(cmd, target, image, 0, image.layout, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        barrierLevels(cmd, target, image, 1, target.mipLevels - 1,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_GENERAL);
        flushBarriers(cmd);
        for (int p = 0; p < image.spdPassSets.length; p++) {
            int srcLevel = p * PackMipSpd.MIPS_PER_PASS;
            int batch = Math.min(PackMipSpd.MIPS_PER_PASS, target.mipLevels - 1 - srcLevel);
            int srcW = Math.max(1, target.width >> srcLevel);
            int srcH = Math.max(1, target.height >> srcLevel);
            mipSpd.recordPass(cmd, target.spec.format(), image.spdPassSets[p], srcW, srcH, batch, p == 0);
            barrierLevels(cmd, target, image, srcLevel + 1, batch,
                    VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            // Only intermediate SPD passes need an immediate flush (the next SPD pass reads
            // the newly generated mip); the final pass's transition folds into the caller's
            // single flushBarriers(cmd).
            if (p + 1 < image.spdPassSets.length) {
                flushBarriers(cmd);
            }
        }
        image.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        image.visibleReadStages = stageMaskForLayout(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        image.readStagesUsed = 0L;
        image.attachmentWritePending = false;
    }

    private void barrierLevel(VkCommandBuffer cmd, Target target, TargetImage image,
                              int level, int oldLayout, int newLayout) {
        barrierLevels(cmd, target, image, level, 1, oldLayout, newLayout);
    }

    private void barrierLevels(VkCommandBuffer cmd, Target target, TargetImage image,
                               int baseLevel, int levelCount, int oldLayout, int newLayout) {
        if (oldLayout == newLayout || levelCount <= 0) {
            return;
        }
        addPendingBarrierRaw(image.image,
                isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT,
                baseLevel, levelCount, oldLayout, newLayout,
                stageMaskForLayout(oldLayout), accessMaskFor(oldLayout),
                stageMaskForLayout(newLayout), accessMaskFor(newLayout));
    }

    /** Transitions the read image of a target to GENERAL (storage image access). */
    void transitionReadToGeneral(VkCommandBuffer cmd, String name) {
        Target target = readTarget(name);
        if (target == null) {
            return;
        }
        transition(cmd, target, target.read(), VK_IMAGE_LAYOUT_GENERAL);
    }

    /**
     * Accumulates one whole-image layout transition (P0-1): the tracked
     * layout moves now, the barrier records at the next flush. The
     * {@code cmd} parameter is retained for call-shape stability; recording
     * happens in {@link #flushBarriers}.
     */
    private void transition(VkCommandBuffer cmd, Target target, TargetImage image, int newLayout) {
        if (image.layout == newLayout) {
            return;
        }
        long srcStage = (image.layout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
                && image.readStagesUsed != 0L)
                ? image.readStagesUsed
                : stageMaskForLayout(image.layout);
        appendFoldedPending(image.image,
                isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT,
                0, target.mipLevels, image.layout, newLayout,
                srcStage, accessMaskFor(image.layout),
                stageMaskForLayout(newLayout), accessMaskFor(newLayout));
        image.layout = newLayout;
        image.visibleReadStages = 0L;
        image.readStagesUsed = 0L;
        image.attachmentWritePending = false;
    }

    private void transitionDiscarding(VkCommandBuffer cmd, Target target, TargetImage image, int newLayout) {
        if (image.layout == newLayout) {
            return;
        }
        appendFoldedPending(image.image,
                isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT,
                0, target.mipLevels, VK_IMAGE_LAYOUT_UNDEFINED, newLayout,
                stageMaskForLayout(image.layout), accessMaskFor(image.layout),
                stageMaskForLayout(newLayout), accessMaskFor(newLayout));
        image.layout = newLayout;
    }

    private static int accessMaskFor(int layout) {
        return switch (layout) {
            case VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL ->
                    VK_ACCESS_COLOR_ATTACHMENT_READ_BIT | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL ->
                    VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
            case VK_IMAGE_LAYOUT_DEPTH_READ_ONLY_OPTIMAL ->
                    VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_SHADER_READ_BIT;
            case VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL -> VK_ACCESS_SHADER_READ_BIT;
            // Storage images live in GENERAL and are both read and written by
            // shaders: a transition out of (or within) GENERAL with a zero
            // source mask orders nothing, so a compute write could still be
            // in flight when the next pass samples the target (shadow hunt
            // O-8, corroborated by bug hunt BH6-A).
            case VK_IMAGE_LAYOUT_GENERAL ->
                    VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL -> VK_ACCESS_TRANSFER_READ_BIT;
            case VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL -> VK_ACCESS_TRANSFER_WRITE_BIT;
            default -> 0;
        };
    }

    /** The VkFormat of one target, or 0 (VK_FORMAT_UNDEFINED) when the name is unknown. */
    int formatOf(String name) {
        Target target = targets.get(name);
        return target == null ? 0 : target.spec.format();
    }

    /** Whether a valid static-terrain shadow snapshot is ready for partial entity updates. */
    boolean hasTerrainShadowSnapshot() {
        return terrainShadowSnapshotValid && !shadowTerrainSnapshots.isEmpty();
    }

    /** Invalidates the static-terrain shadow snapshot (e.g., on pack switch). */
    void invalidateTerrainShadowSnapshot() {
        terrainShadowSnapshotValid = false;
    }

    /**
     * Captures the just-rendered static terrain shadow targets ({@code shadowtex0} and any
     * {@code shadowcolor*} outputs of {@code ShadowPass}) into their dedicated snapshot images
     * under a single batched {@code vkCmdPipelineBarrier2}. Leaves live targets transitioned
     * back to attachment layout (when {@code returnToAttachment} is true) ready for dynamic
     * caster drawing.
     */
    boolean snapshotStaticTerrainShadow(VkCommandBuffer cmd, List<String> shadowOutputTargets,
                                        boolean returnToAttachment) {
        if (shadowTerrainSnapshots.isEmpty() || shadowOutputTargets.isEmpty()) {
            return false;
        }
        // #1822 next38: plain exact-size array scratch instead of an ArrayList
        // plus its iterators; the names are consumed synchronously in this call.
        String[] names = new String[shadowOutputTargets.size()];
        int nameCount = 0;
        for (int i = 0; i < shadowOutputTargets.size(); i++) {
            String name = shadowOutputTargets.get(i);
            Target src = targets.get(name);
            Target dst = shadowTerrainSnapshots.get(name);
            if (src != null && dst != null && src.read().image != 0L && dst.write().image != 0L) {
                transition(cmd, src, src.read(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                transition(cmd, dst, dst.write(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                names[nameCount++] = name;
            }
        }
        if (nameCount == 0) {
            return false;
        }
        flushBarriers(cmd);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageCopy.Buffer regions = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
            for (int i = 0; i < nameCount; i++) {
                String name = names[i];
                Target src = targets.get(name);
                Target dst = shadowTerrainSnapshots.get(name);
                int aspect = isDepth(src.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
                regions.get(0).srcSubresource()
                        .aspectMask(aspect).mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).dstSubresource()
                        .aspectMask(aspect).mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).extent()
                        .width(Math.min(src.width, dst.width))
                        .height(Math.min(src.height, dst.height))
                        .depth(1);
                vkCmdCopyImage(cmd, src.read().image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        dst.write().image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
                // Transition snapshot to TRANSFER_SRC_OPTIMAL so subsequent restores or
                // consecutive full-render snapshots always get a proper TRANSFER sync barrier.
                transition(cmd, dst, dst.write(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                if (returnToAttachment) {
                    transition(cmd, src, src.write(),
                            isDepth(src.spec) ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                                    : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                }
            }
        }
        terrainShadowSnapshotValid = true;
        return true;
    }

    /**
     * Restores the static-terrain shadow snapshot back into the live shadow output targets
     * under a single batched {@code vkCmdPipelineBarrier2}, then transitions the live targets
     * to attachment layout with {@code clearArmed = false} so the dynamic overlay pass loads
     * the static terrain shadow map directly.
     */
    boolean restoreStaticTerrainShadow(VkCommandBuffer cmd, List<String> shadowOutputTargets) {
        if (!terrainShadowSnapshotValid || shadowTerrainSnapshots.isEmpty() || shadowOutputTargets.isEmpty()) {
            return false;
        }
        String[] names = new String[shadowOutputTargets.size()];
        int nameCount = 0;
        for (int i = 0; i < shadowOutputTargets.size(); i++) {
            String name = shadowOutputTargets.get(i);
            Target src = shadowTerrainSnapshots.get(name);
            Target dst = targets.get(name);
            if (src != null && dst != null && src.read().image != 0L && dst.write().image != 0L) {
                transition(cmd, src, src.read(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                transition(cmd, dst, dst.write(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                names[nameCount++] = name;
            }
        }
        if (nameCount == 0) {
            return false;
        }
        flushBarriers(cmd);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageCopy.Buffer regions = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
            for (int i = 0; i < nameCount; i++) {
                String name = names[i];
                Target src = shadowTerrainSnapshots.get(name);
                Target dst = targets.get(name);
                int aspect = isDepth(dst.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
                regions.get(0).srcSubresource()
                        .aspectMask(aspect).mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).dstSubresource()
                        .aspectMask(aspect).mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).extent()
                        .width(Math.min(src.width, dst.width))
                        .height(Math.min(src.height, dst.height))
                        .depth(1);
                vkCmdCopyImage(cmd, src.read().image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        dst.write().image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
                dst.write().clearArmed = false;
                dst.write().mipDirty = true;
                transition(cmd, dst, dst.write(),
                        isDepth(dst.spec) ? VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL
                                : VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            }
        }
        return true;
    }

    /** Copies one target's read image into another target's write image (the depthtex copies). */
    void copyReadToWrite(VkCommandBuffer cmd, String sourceName, String destName) {
        copyReadToWrites(cmd, sourceName, new String[]{destName}, 1);
    }

    /**
     * Copies one target's read image into multiple destination targets' write images under a
     * single {@code vkCmdPipelineBarrier2} (V040-FINAL-PLAN §2.2 P3/P4: minimal synchronization2
     * barriers when snapshotting {@code depthtex0} into both {@code depthtex1} and
     * {@code depthtex2}).
     */
    void copyReadToWrites(VkCommandBuffer cmd, String sourceName, List<String> destNames) {
        // #1822 next38: copy the caller's list into the array scratch once;
        // the single-destination entry point passes its array directly.
        copyReadToWrites(cmd, sourceName,
                destNames.toArray(new String[destNames.size()]), destNames.size());
    }

    private void copyReadToWrites(VkCommandBuffer cmd, String sourceName, String[] destNames, int destNameCount) {
        Target source = targets.get(sourceName);
        if (source == null || destNameCount == 0) {
            return;
        }
        Target[] dests = new Target[destNameCount];
        int destCount = 0;
        for (int i = 0; i < destNameCount; i++) {
            Target dest = targets.get(destNames[i]);
            if (dest != null) {
                dests[destCount++] = dest;
            }
        }
        if (destCount == 0) {
            return;
        }
        transition(cmd, source, source.read(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        for (int i = 0; i < destCount; i++) {
            Target dest = dests[i];
            transition(cmd, dest, dest.write(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        }
        flushBarriers(cmd);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageCopy.Buffer regions = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
            int srcAspect = isDepth(source.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
            for (int di = 0; di < destCount; di++) {
                Target dest = dests[di];
                regions.get(0).srcSubresource()
                        .aspectMask(srcAspect)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).dstSubresource()
                        .aspectMask(isDepth(dest.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).extent().width(Math.min(source.width, dest.width))
                        .height(Math.min(source.height, dest.height)).depth(1);
                vkCmdCopyImage(cmd, source.read().image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        dest.write().image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
            }
        }
    }

    /**
     * Snapshots one ping-pong target's read image into its own write image
     * (level 0): the write side starts the pass as a copy of the current
     * content, so a pass that must draw into the write side while sampling
     * the read side (feedback isolation) composites over the current frame
     * instead of replacing it with the write side's stale content (ledger
     * R-200, hunt O-3: the translucent G-buffer half flipping a feedback
     * target used to discard the deferred-lit opaque scene). The read image
     * is returned to the shader-read layout the pass flow expects; the write
     * image is left in TRANSFER_DST, and the caller's attachment transition
     * carries it on. No-op for single-image targets.
     */
    void copyReadToOwnWrite(VkCommandBuffer cmd, String name) {
        copyReadsToOwnWrites(cmd, new String[]{name}, 1);
    }

    /**
     * Batched form of {@link #copyReadToOwnWrite}: snapshots every ping-pong target in
     * {@code names} under a single pre-copy {@code vkCmdPipelineBarrier2} instead of one
     * barrier per target (V040-FINAL-PLAN §2.2 P3/P4).
     */
    void copyReadsToOwnWrites(VkCommandBuffer cmd, List<String> names) {
        copyReadsToOwnWrites(cmd, names.toArray(new String[names.size()]), names.size());
    }

    private void copyReadsToOwnWrites(VkCommandBuffer cmd, String[] names, int nameCount) {
        if (nameCount == 0) {
            return;
        }
        Target[] eligible = new Target[nameCount];
        int eligibleCount = 0;
        for (int i = 0; i < nameCount; i++) {
            Target target = targets.get(names[i]);
            if (target != null && target.images.length >= 2) {
                eligible[eligibleCount++] = target;
            }
        }
        if (eligibleCount == 0) {
            return;
        }
        for (int i = 0; i < eligibleCount; i++) {
            Target target = eligible[i];
            transition(cmd, target, target.read(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            transition(cmd, target, target.write(), VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        }
        flushBarriers(cmd);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            org.lwjgl.vulkan.VkImageCopy.Buffer regions = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
            for (int ei = 0; ei < eligibleCount; ei++) {
                Target target = eligible[ei];
                TargetImage read = target.read();
                TargetImage write = target.write();
                int aspect = isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
                regions.get(0).srcSubresource()
                        .aspectMask(aspect)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).dstSubresource()
                        .aspectMask(aspect)
                        .mipLevel(0).baseArrayLayer(0).layerCount(1);
                regions.get(0).extent().width(target.width).height(target.height).depth(1);
                vkCmdCopyImage(cmd, read.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        write.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL, regions);
                write.clearArmed = false;
                write.mipDirty = true;
                transition(cmd, target, read, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
        }
    }

    /**
     * Copies the centre texel of the named target's read image into
     * {@code buffer} at {@code offset} (the centre-depth sample, ledger R-171).
     * The image is left in TRANSFER_SRC_OPTIMAL in the layout tracker; the
     * next transition of the pass flow restores the layout it needs, exactly
     * as after {@link #copyReadToWrite}. Returns false when the target does
     * not exist or has no live image yet.
     */
    boolean copyReadCenterTexelToBuffer(VkCommandBuffer cmd, String name, long buffer, long offset) {
        Target target = targets.get(name);
        if (target == null || target.read().image == 0L) {
            return false;
        }
        return copyReadRegionToBuffer(cmd, target,
                Math.max(0, target.width / 2), Math.max(0, target.height / 2), 1, 1,
                buffer, offset);
    }

    /**
     * Copies one axis-aligned region of the named target's read image into
     * {@code buffer} at {@code offset}: the general form of
     * {@link #copyReadCenterTexelToBuffer}, exposed for the attachment
     * readback probe (the hunt-lg escalation, LEG-HUNTLG-ACCEPT-2026-12-02).
     * The region is clamped to the target extent by {@link #clampRegion}
     * and the copied texels land tightly packed (row length = the clamped
     * width), so a reader recomputes exactly the landed region from the
     * same clamp. The image is left in TRANSFER_SRC_OPTIMAL in the layout
     * tracker, under the same discipline as the centre-texel copy. Returns
     * false when the target does not exist, has no live image yet, or the
     * clamped region is empty.
     */
    boolean copyReadRegionToBuffer(VkCommandBuffer cmd, String name,
                                   int x, int y, int width, int height,
                                   long buffer, long offset) {
        Target target = targets.get(name);
        if (target == null || target.read().image == 0L) {
            return false;
        }
        return copyReadRegionToBuffer(cmd, target, x, y, width, height, buffer, offset);
    }

    private boolean copyReadRegionToBuffer(VkCommandBuffer cmd, Target target,
                                           int x, int y, int width, int height,
                                           long buffer, long offset) {
        int[] region = clampRegion(target.width, target.height, x, y, width, height);
        if (region == null) {
            return false;
        }
        transition(cmd, target, target.read(), VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        flushBarriers(cmd);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferImageCopy.Buffer regions = VkBufferImageCopy.calloc(1, stack);
            regions.get(0)
                    .bufferOffset(offset)
                    .bufferRowLength(region[2])
                    .bufferImageHeight(region[3]);
            regions.get(0).imageSubresource()
                    .aspectMask(isDepth(target.spec) ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            regions.get(0).imageOffset()
                    .x(region[0])
                    .y(region[1])
                    .z(0);
            regions.get(0).imageExtent().width(region[2]).height(region[3]).depth(1);
            vkCmdCopyImageToBuffer(cmd, target.read().image,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, regions);
        }
        return true;
    }

    /**
     * Clamps a requested copy region to an image extent: the returned
     * {x, y, width, height} is the request's intersection with the image,
     * or null when the intersection is empty (a non-positive request size,
     * or a request lying wholly outside the image). Pure, so the readback
     * probe recomputes exactly the region a copy landed.
     */
    static int[] clampRegion(int imageWidth, int imageHeight,
                             int x, int y, int width, int height) {
        int x0 = Math.max(0, Math.min(x, imageWidth));
        int y0 = Math.max(0, Math.min(y, imageHeight));
        int x1 = Math.max(0, Math.min(x + width, imageWidth));
        int y1 = Math.max(0, Math.min(y + height, imageHeight));
        if (x1 <= x0 || y1 <= y0) {
            return null;
        }
        return new int[]{x0, y0, x1 - x0, y1 - y0};
    }

    /**
     * One pooled half-resolution scratch attachment used by RenderGraph-selected half-res
     * fullscreen passes before {@link PackBilateralUpsampler} reconstructs the full-res target.
     * Deliberately created without {@code VK_IMAGE_USAGE_STORAGE_BIT} to keep CCS_E / DCC intact.
     */
    static final class HalfResScratch {
        final int format;
        final int width;
        final int height;
        long image;
        long view;
        TransientAttachmentSlab.Allocation allocation;
        int layout = VK_IMAGE_LAYOUT_UNDEFINED;

        /**
         * Cached DONT_CARE/STORE attachment view of this scratch (#1822): the
         * view is a pure value of (view handle, format) with load DONT_CARE and
         * store STORE fixed, and the handle changes only when the scratch image
         * is (re)created or destroyed, so keying the cache on the handle (and
         * format) is exact - a stale entry can never be hit, mirroring
         * TargetImage.attachmentView.
         */
        private ActiveRenderTargets.RenderTargetView cachedHalfResView;

        ActiveRenderTargets.RenderTargetView halfResView() {
            ActiveRenderTargets.RenderTargetView cached = cachedHalfResView;
            if (cached == null || cached.imageViewHandle() != view || cached.format() != format) {
                cached = new ActiveRenderTargets.RenderTargetView(
                        view, format,
                        ActiveRenderTargets.LoadOp.DONT_CARE,
                        ActiveRenderTargets.StoreOp.STORE);
                cachedHalfResView = cached;
            }
            return cached;
        }

        HalfResScratch(int format, int width, int height) {
            this.format = format;
            this.width = width;
            this.height = height;
        }
    }

    // Primitive long keys (#1822 next41): the old Map<Long, HalfResScratch> boxed a
    // Long on every per-frame lookup (acquireScaledScratch, matchesStateSnapshot,
    // applyStateSnapshot). The linked fastutil map keeps the same insertion-order
    // iteration the state snapshot capture relies on, with no key boxing.
    private final Long2ObjectLinkedOpenHashMap<HalfResScratch> halfResPool =
            new Long2ObjectLinkedOpenHashMap<>();

    /**
     * Returns (creating lazily at half the current view extent) a scratch colour image with
     * {@code format} for output index {@code slotIndex} of a half-res fullscreen pass.
     */
    HalfResScratch acquireHalfResScratch(int format, int slotIndex) {
        return acquireScaledScratch(format, slotIndex, 0.5f);
    }

    HalfResScratch acquireScaledScratch(int format, int slotIndex, float scale) {
        int halfW = Math.max(1, Math.round(viewWidth * scale));
        int halfH = Math.max(1, Math.round(viewHeight * scale));
        int scalePct = Math.round(scale * 100.0f);
        long key = (((long) format) << 16) | (((long) (scalePct & 0xFF)) << 8) | (slotIndex & 0xFFL);
        HalfResScratch existing = halfResPool.get(key);
        if (existing != null && existing.width == halfW && existing.height == halfH && existing.image != 0L) {
            return existing;
        }
        HalfResScratch scratch = new HalfResScratch(format, halfW, halfH);
        org.lwjgl.vulkan.VkDevice device = context.device();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkImageCreateInfo imageInfo = VkImageCreateInfo.calloc(stack)
                    .sType(org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO)
                    .imageType(VK_IMAGE_TYPE_2D)
                    .format(format)
                    .mipLevels(1)
                    .arrayLayers(1)
                    .samples(VK_SAMPLE_COUNT_1_BIT)
                    .tiling(VK_IMAGE_TILING_OPTIMAL)
                    .usage(VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE)
                    .initialLayout(VK_IMAGE_LAYOUT_UNDEFINED);
            imageInfo.extent().width(halfW).height(halfH).depth(1);
            LongBuffer handle = stack.mallocLong(1);
            int res = vkCreateImage(device, imageInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImage(halfResScratch) failed: " + res);
            }
            scratch.image = handle.get(0);

            VkMemoryRequirements req = VkMemoryRequirements.calloc(stack);
            vkGetImageMemoryRequirements(device, scratch.image, req);
            scratch.allocation = slab.acquire(req.size(), req.alignment());
            res = vkBindImageMemory(device, scratch.image,
                    scratch.allocation.memory(), scratch.allocation.offset());
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkBindImageMemory(halfResScratch) failed: " + res);
            }

            VkImageViewCreateInfo viewInfo = VkImageViewCreateInfo.calloc(stack)
                    .sType(org.lwjgl.vulkan.VK13.VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO)
                    .image(scratch.image)
                    .viewType(VK_IMAGE_VIEW_TYPE_2D)
                    .format(format);
            viewInfo.subresourceRange()
                    .aspectMask(VK_IMAGE_ASPECT_COLOR_BIT)
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
            res = vkCreateImageView(device, viewInfo, null, handle);
            if (res != VK_SUCCESS) {
                throw new IllegalStateException("vkCreateImageView(halfResScratch) failed: " + res);
            }
            scratch.view = handle.get(0);
        }
        halfResPool.put(key, scratch);
        return scratch;
    }

    /** Queues a sync2 transition of a half-res scratch image into {@code COLOR_ATTACHMENT_OPTIMAL}. */
    void transitionHalfResToAttachment(HalfResScratch scratch) {
        int prevLayout = scratch.layout;
        // Half-res scratch targets are always overwritten with LOAD_OP_DONT_CARE:
        // transitioning from VK_IMAGE_LAYOUT_UNDEFINED lets RADV/ANV skip stale DCC/CCS
        // decompression, and SHADER_READ_ONLY -> COLOR_ATTACHMENT is a pure WAR hazard
        // requiring only an execution dependency (srcAccess = 0).
        long srcStage = (prevLayout == VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL)
                ? org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT
                : (prevLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL
                        ? org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                        : org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT);
        int srcAccess = (prevLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                : 0;
        appendFoldedPending(
                scratch.image, VK_IMAGE_ASPECT_COLOR_BIT, 0, 1,
                VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL,
                srcStage, srcAccess,
                org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT,
                VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT);
        scratch.layout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
    }

    /** Queues a sync2 transition of a half-res scratch image into {@code SHADER_READ_ONLY_OPTIMAL}. */
    void transitionHalfResToSampled(HalfResScratch scratch) {
        int oldLayout = scratch.layout;
        long srcStage = (oldLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                ? org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT
                : org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_TOP_OF_PIPE_BIT;
        int srcAccess = (oldLayout == VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL)
                ? VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
                : 0;
        appendFoldedPending(
                scratch.image, VK_IMAGE_ASPECT_COLOR_BIT, 0, 1,
                oldLayout, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                srcStage, srcAccess,
                org.lwjgl.vulkan.VK13.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT,
                VK_ACCESS_SHADER_READ_BIT);
        scratch.layout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
    }

    /** Builds an {@link ActiveRenderTargets} scope targeting the given half-res scratch images. */
    ActiveRenderTargets halfResActiveTargets(List<HalfResScratch> scratches) {
        // Same trusted-array build as activeTargets (#1822): the scratch
        // count is exact, so no ArrayList and no record copyOf copy at all.
        ActiveRenderTargets.RenderTargetView[] colors =
                new ActiveRenderTargets.RenderTargetView[scratches.size()];
        int w = Math.max(1, viewWidth / 2);
        int h = Math.max(1, viewHeight / 2);
        int i = 0;
        // Indexed loop over the caller's scratch list: the enhanced-for
        // iterator was a per-call allocation on the half-res pass path (#1822).
        for (int sIdx = 0; sIdx < scratches.size(); sIdx++) {
            HalfResScratch s = scratches.get(sIdx);
            colors[i++] = s.halfResView();
            w = s.width;
            h = s.height;
        }
        return new ActiveRenderTargets(
                ActiveRenderTargets.immutableColorList(colors, i), null, w, h);
    }

    private void destroyImages() {
        // Accumulated transitions name the images about to be destroyed:
        // they must never reach a command buffer. Dropping them is safe -
        // the recreated images start from UNDEFINED with fresh tracking.
        pendingBarrierCount = 0;
        pendingMemoryBarrier = false;
        pendingMemorySrcStage = 0L;
        pendingMemorySrcAccess = 0L;
        pendingMemoryDstStage = 0L;
        pendingMemoryDstAccess = 0L;
        org.lwjgl.vulkan.VkDevice device = context.device();
        for (Target target : distinctTargets()) {
            destroyTargetImages(device, target);
        }
        for (HalfResScratch scratch : halfResPool.values()) {
            if (scratch.view != 0L) {
                vkDestroyImageView(device, scratch.view, null);
                scratch.view = 0L;
            }
            if (scratch.image != 0L) {
                vkDestroyImage(device, scratch.image, null);
                scratch.image = 0L;
            }
            if (scratch.allocation != null) {
                slab.release(scratch.allocation);
                scratch.allocation = null;
            }
            scratch.layout = VK_IMAGE_LAYOUT_UNDEFINED;
        }
        halfResPool.clear();
        for (Target snap : shadowTerrainSnapshots.values()) {
            destroyTargetImages(device, snap);
        }
        terrainShadowSnapshotValid = false;
        pingPongState.reset();
        context.noteImageViewRetired();
        mipSpd.resetDescriptorSets();
    }

    private void destroyTargetImages(org.lwjgl.vulkan.VkDevice device, Target target) {
        for (TargetImage image : target.images) {
            if (image.spdMipViews != null) {
                for (int level = 1; level < image.spdMipViews.length; level++) {
                    if (image.spdMipViews[level] != 0L) {
                        vkDestroyImageView(device, image.spdMipViews[level], null);
                    }
                }
                image.spdMipViews = null;
            }
            image.spdPassSets = null;
            if (image.sampledView != 0L && image.sampledView != image.view) {
                vkDestroyImageView(device, image.sampledView, null);
            }
            image.sampledView = 0L;
            if (image.view != 0L) {
                vkDestroyImageView(device, image.view, null);
                image.view = 0L;
            }
            if (image.image != 0L) {
                vkDestroyImage(device, image.image, null);
                image.image = 0L;
            }
            if (image.allocation != null) {
                slab.release(image.allocation);
                image.allocation = null;
            }
            image.layout = VK_IMAGE_LAYOUT_UNDEFINED;
            image.visibleReadStages = 0L;
            image.readStagesUsed = 0L;
            image.attachmentWritePending = false;
        }
        target.readIndex = 0;
    }

    @Override
    public void close() {
        destroyImages();
        mipSpd.close();
        slab.close();
    }
}
