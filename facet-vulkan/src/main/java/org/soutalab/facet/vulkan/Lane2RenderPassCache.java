package org.soutalab.facet.vulkan;

import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;

/**
 * The render-pass variant cache of {@link Lane2ImmediateRecorder}: the standalone UI pass, the
 * chain-pair passes and their format-class variants, and the frame variant passes, created lazily
 * and keyed by (colour count, format class). Extracted from the recorder (monolith split Phase A2,
 * pure extraction: no behaviour change); the recorder keeps one-line delegations under the original
 * signatures. The cached handles live here; {@code VulkanBackendAdapter}'s teardown destroys them
 * through this cache. The pass-attachment state the record core writes stays on the host.
 */
final class Lane2RenderPassCache {

    final Lane2ImmediateRecorder host;

    Lane2RenderPassCache(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    /** Standalone frame-compatible render pass for UI-only frames - only used when no terrain pass has run. */
    long uiRenderPass;

    /** The VkFormat {@link #uiRenderPass} was built for; 0 while none exists. */
    int uiRenderPassFormat;

    /** The chain-pair render pass handle, or 0 before the first mod-framebuffer window asked for it. */
    long chainPairRenderPass;

    /** The multi-target chain-pair render passes, indexed by colour attachment count (2..8 used). */
    final long[] chainPairRenderPassesByCount = new long[9];

    /**
     * The non-default-class chain-pair passes (QUEUE 404, S4), keyed by
     * {@link #facet$chainPassKey(int, int)}: only (count, class) combinations a pair actually resolved to
     * are created, so the default class - which keeps the two fields above - creates none of these.
     */
    final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap chainPairVariantPasses =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

    /** Load/store-depth multi-target render passes for shader-pack terrain passes (gbuffers_terrain / shadow). */
    final it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap frameVariantPasses =
            new it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap();

    /** The reverse of {@link #chainPairVariantPasses}: a variant pass handle to its colour count. */
    final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap chainPairVariantColorCounts =
            new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

    long uiRenderPass() {
        // The pass must declare the frame's format: before the first frame target exists the context's
        // decision can still be provisional (an RGBA answer a later BGRA surface would have moved), so a
        // cached pass built for another format is retired and rebuilt rather than handed out - a pass
        // whose attachment format disagrees with the framebuffer's image is a validation error, not a
        // picture difference.
        int frameFormat = this.host.context.facet$frameColorFormat();
        if (this.uiRenderPass != 0L && this.uiRenderPassFormat != frameFormat) {
            this.host.owner.retiredUiRenderPasses.add(this.uiRenderPass);
            this.uiRenderPass = 0L;
            this.host.reports.record("standalone UI render pass retired: the frame format moved to " + frameFormat);
        }
        if (this.uiRenderPass == 0L) {
            this.uiRenderPass = VulkanTerrainPipeline.createFrameRenderPass(this.host.context);
            this.uiRenderPassFormat = frameFormat;
            this.host.reports.record("standalone UI render pass created for the no-terrain-pass frame");
        }
        return this.uiRenderPass;
    }

    /**
     * The render pass a mod's own framebuffer draws through: the frame pass' attachments and subpass with the depth
     * attachment cleared and discarded. Created on first use, like the standalone UI pass.
     * <p>
     * Only the window path's chain-pair branch uses it. The terrain pass' bound-target path keeps the frame pass,
     * because terrain pipelines read and write the depth buffer. See
     * {@link VulkanTerrainPipeline#createChainPairRenderPass} for why the frame pass' pipelines are compatible with
     * this one and what it saves.
     */
    long chainPairRenderPass() {
        if (this.chainPairRenderPass == 0L) {
            this.chainPairRenderPass = VulkanTerrainPipeline.createChainPairRenderPass(this.host.context);
            this.host.reports.record("chain-pair render pass created (depth cleared and discarded)");
            TargetFormatClass frameClass = this.host.facet$frameFormatClass();
            System.out.println("[Facet] FACET_CHAIN_PASS class=" + frameClass
                    + " vk=" + frameClass.vkFormat() + " count=1 discard=true");
        }
        return this.chainPairRenderPass;
    }

    /**
     * The chain-pair render pass for a framebuffer with {@code colorAttachments} colour targets, cached per
     * count. Always the discard-depth form ({@link #CHAIN_PAIR_DISCARD_DEPTH} is pinned on): a multi-target
     * framebuffer's depth is the chain's own either way - no pass reads it back. A count of 1 is the ordinary
     * chain pass above.
     */
    long chainPairRenderPass(int colorAttachments) {
        if (colorAttachments <= 1) {
            return chainPairRenderPass();
        }
        long cached = this.chainPairRenderPassesByCount[colorAttachments];
        if (cached == 0L) {
            cached = VulkanTerrainPipeline.createChainPairRenderPass(this.host.context, colorAttachments);
            this.chainPairRenderPassesByCount[colorAttachments] = cached;
            this.host.reports.record("chain-pair MRT render pass created (colors=" + colorAttachments + ")");
            TargetFormatClass frameClass = this.host.facet$frameFormatClass();
            System.out.println("[Facet] FACET_CHAIN_PASS class=" + frameClass
                    + " vk=" + frameClass.vkFormat() + " count=" + colorAttachments + " discard=true");
        }
        return cached;
    }

    /**
     * {@return the variant key of a chain-pair render pass}: the (colour attachment count, Vk colour format)
     * pair, packed so the two dimensions cannot collide. Pure and static so the key is pinned without a
     * device (QUEUE 404, S4).
     */
    static long facet$chainPassKey(int colorCount, int vkFormat) {
        return ((long) colorCount << 32) | (vkFormat & 0xFFFF_FFFFL);
    }

    /**
     * The one-colour chain-pair pass for a pair allocated in {@code formatClass} (QUEUE 404, S4). The
     * frame's own class is the ordinary pass above - same handle, same creation order - so the shipped path
     * gains no pass and loses none (rule R6); any other class gets its own discard-depth pass in that
     * format, cached in the variant map. "The frame's own class" is what "default" means here since Stage
     * 1's BGRA ignition: on a BGRA frame the ordinary pass is the BGRA one, and an RGBA8 pair - the common
     * unresolved case - takes the variant map like any other non-frame class.
     */
    long chainPairRenderPass(TargetFormatClass formatClass) {
        if (formatClass == null || formatClass == this.host.facet$frameFormatClass()) {
            return chainPairRenderPass();
        }
        return chainPairVariantPass(1, formatClass);
    }

    /**
     * The chain-pair render pass for {@code colorAttachments} colour targets in {@code formatClass}
     * (QUEUE 404, S4): the variant keyed by (count, class). The frame's class delegates to the per-count
     * cache above, unchanged (rule R6).
     */
    long chainPairRenderPass(int colorAttachments, TargetFormatClass formatClass) {
        if (formatClass == null || formatClass == this.host.facet$frameFormatClass()) {
            return chainPairRenderPass(colorAttachments);
        }
        return chainPairVariantPass(Math.max(1, colorAttachments), formatClass);
    }

    long chainPairVariantPass(int colorAttachments, TargetFormatClass formatClass) {
        long key = facet$chainPassKey(colorAttachments, formatClass.vkFormat());
        long cached = this.chainPairVariantPasses.get(key);
        if (cached == 0L) {
            cached = VulkanTerrainPipeline.createChainPairRenderPass(this.host.context, colorAttachments,
                    formatClass.vkFormat());
            this.chainPairVariantPasses.put(key, cached);
            this.chainPairVariantColorCounts.put(cached, colorAttachments);
            this.host.reports.record("chain-pair variant render pass created (class=" + formatClass
                    + " colors=" + colorAttachments + ")");
            System.out.println("[Facet] FACET_CHAIN_PASS class=" + formatClass
                    + " vk=" + formatClass.vkFormat() + " count=" + colorAttachments
                    + " discard=true");
        }
        return cached;
    }

    long frameVariantRenderPass(int colorAttachments, TargetFormatClass formatClass) {
        int colors = Math.max(1, colorAttachments);
        TargetFormatClass effectiveClass = formatClass == null ? this.host.facet$frameFormatClass() : formatClass;
        long key = facet$chainPassKey(colors, effectiveClass.vkFormat());
        long cached = this.frameVariantPasses.get(key);
        if (cached == 0L) {
            cached = VulkanTerrainPipeline.createFrameRenderPass(this.host.context, colors, effectiveClass.vkFormat());
            this.frameVariantPasses.put(key, cached);
        }
        return cached;
    }

    /**
     * The frame-shaped pass (load/store, one colour) in {@code formatClass} - the pass immediate and
     * mod-program pipelines are built against when the current target is a non-default-class pair
     * (QUEUE 404, S4). A pipeline built against the 8-bit frame pass cannot be bound in a 16F chain pass:
     * render-pass compatibility compares attachment formats. This pass is compatible with the class'
     * one-colour chain pass (load/store operations are not compared), which is the same relation the frame
     * pass has to the ordinary chain pass. Only called for non-default classes; the handles are kept per
     * class in {@link #formatClassPipelinePasses}, apart from the discard-form variant map.
     */
    long formatClassPipelinePass(TargetFormatClass formatClass) {
        int slot = formatClass.ordinal();
        long cached = this.host.owner.formatClassPipelinePasses[slot];
        if (cached == 0L) {
            cached = VulkanTerrainPipeline.createFrameRenderPass(this.host.context, formatClass.vkFormat());
            this.host.owner.formatClassPipelinePasses[slot] = cached;
            this.host.reports.record("format-class pipeline render pass created (class=" + formatClass + ")");
            System.out.println("[Facet] FACET_CHAIN_PASS class=" + formatClass
                    + " vk=" + formatClass.vkFormat() + " count=1 discard=false");
        }
        return cached;
    }

    boolean isChainPairRenderPass(long renderPass) {
        if (renderPass == 0L) {
            return false;
        }
        if (renderPass == this.chainPairRenderPass) {
            return true;
        }
        for (int count = 2; count < this.chainPairRenderPassesByCount.length; count++) {
            if (this.chainPairRenderPassesByCount[count] == renderPass) {
                return true;
            }
        }
        return this.chainPairVariantColorCounts.containsKey(renderPass);
    }

    /**
     * {@return how many colour attachments a chain-pair render pass has}, or 0 when it is not one. The
     * contract is "how many colours", whatever the pass' format class: the window's clear-value count reads
     * it, and a variant pass must answer its count exactly like a default-class one.
     */
    int chainPairRenderPassColorCount(long renderPass) {
        if (renderPass != 0L && renderPass == this.chainPairRenderPass) {
            return 1;
        }
        for (int count = 2; count < this.chainPairRenderPassesByCount.length; count++) {
            if (this.chainPairRenderPassesByCount[count] == renderPass) {
                return count;
            }
        }
        return this.chainPairVariantColorCounts.getOrDefault(renderPass, 0);
    }

    boolean facet$passAttachesImage(long image) {
        if (image == 0L) {
            return false;
        }
        if (image == this.host.passAttachedDepthImage) {
            return true;
        }
        return this.host.facet$passAttachesColorImage(image);
    }
}
