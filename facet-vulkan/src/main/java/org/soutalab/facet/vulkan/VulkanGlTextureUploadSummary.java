package org.soutalab.facet.vulkan;

/**
 * The upload-history summaries of {@link VulkanGlTexture} (#449): the counters that record what the mirror
 * uploads cost and what they carried, and the one-line summaries the frame census prints from them.
 * <p>
 * Everything here is static state written by the upload paths on {@link VulkanGlTexture} and read only by
 * these summaries, so the split changes no behaviour: the public entry points
 * ({@link VulkanGlTexture#fullUploadSummary()}, {@link VulkanGlTexture#capturedUploadSummary()},
 * {@link VulkanGlTexture#mirrorLevelSummary()}) stay on {@link VulkanGlTexture} as delegating wrappers and
 * keep the class-lock synchronisation the capture and mirror summaries were read under.
 */
final class VulkanGlTextureUploadSummary {

    /** Full-image uploads from GL: how often, how many bytes, how long, and which GL textures they came from. */
    static long fullUploads;
    static long fullUploadBytes;
    static long fullUploadNanos;

    /**
     * Calls that got past the serial check and then found the captured bytes identical to what the image already
     * holds, so no copy was recorded. Counted apart from {@link #fullUploads} because the two answer different
     * questions: the call count is what the accept path pays for the check, and this is how much of that check was
     * spent proving there was nothing to do.
     */
    static long fullUploadSkips;

    /** Upload calls the filed-hash gate answered without reading the level. */
    static long lightmapGateSkips;

    /**
     * Backlog applications skipped because the filed content hash matched the hash of what the image already
     * holds, so neither the queue drain nor the patch copies were paid. Counted apart from
     * {@link #fullUploadSkips}: that one is the whole-record path's skip, this is the atlas backlog's - the
     * F3+T re-stitch is the population, and the two numbers answer for different code.
     */
    static long backlogUploadSkips;

    /**
     * Where a full upload's wall time goes, so the 3.85 ms a call the census reports can be attributed.
     * <p>
     * The three parts are the only ones that can plausibly own it and they have different owners: {@code read} is the
     * stub's captured level (a copy out of the stub's own buffer), {@code hash} is this class's content digest, and
     * {@code copy} is the staging write plus the recorded copy and mip chain. The digest was a byte-at-a-time FNV loop
     * over the whole level - 1.05 million dependent multiplies for a 512x512 - and the census's {@code skips=0} says it
     * has never once paid for itself on the measured scene, so the split is what decides whether it stays.
     */
    static long fullUploadReadNanos;
    static long fullUploadHashNanos;
    static long fullUploadCopyNanos;

    // Int-keyed: this is written once per full upload and read by the census summary. Writes already happen under the
    // class lock, so the maps need no concurrency of their own.
    static final it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap fullUploadsByGlId =
            new it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap();
    static final it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap fullUploadBytesByGlId =
            new it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap();

    /**
     * {@return a one-line summary of the full GL uploads, so the cost of mirroring can be read next to the frames}.
     * <p>
     * A sprite patch that ends up triggering a whole-image readback is the case worth seeing: the count, the bytes and
     * the wall time together say whether the mirror path is CPU-bound on copies or waiting on the GPU.
     */
    static String fullUploadSummary() {
        StringBuilder text = new StringBuilder();
        text.append("count=").append(fullUploads)
                .append(" bytes=").append(fullUploadBytes)
                .append(" millis=").append(fullUploadNanos / 1000000L)
                .append(" skips=").append(fullUploadSkips)
                .append(" lightmapGateSkips=").append(lightmapGateSkips)
                .append(" backlogSkips=").append(backlogUploadSkips)
                .append(" parts[read=").append(fullUploadReadNanos / 1000000L)
                .append(" hash=").append(fullUploadHashNanos / 1000000L)
                .append(" copy=").append(fullUploadCopyNanos / 1000000L).append(']')
                .append(" byGlId=[");
        // Largest first and bounded: the question is which textures dominate, and a run with a hundred mirrored
        // names would otherwise put a hundred entries on a line printed every 120 frames.
        java.util.List<it.unimi.dsi.fastutil.ints.Int2IntMap.Entry> rows =
                new java.util.ArrayList<it.unimi.dsi.fastutil.ints.Int2IntMap.Entry>(
                        fullUploadsByGlId.int2IntEntrySet());
        rows.sort((a, b) -> Integer.compare(b.getIntValue(), a.getIntValue()));
        boolean first = true;
        for (int i = 0; i < rows.size() && i < 8; i++) {
            it.unimi.dsi.fastutil.ints.Int2IntMap.Entry entry = rows.get(i);
            if (!first) {
                text.append(' ');
            }
            first = false;
            text.append(entry.getIntKey()).append(':').append(entry.getIntValue())
                    .append('/').append(fullUploadBytesByGlId.get(entry.getIntKey()));
        }
        return text.append(']').toString();
    }


    /**
     * GL-less fills, split so a run can tell a mirror that was filled from the upload the game itself made apart from
     * one that was left empty because the stub had captured nothing.
     * <p>
     * Kept apart from {@link #fullUploads} on purpose: that one counts calls, and a call that ends in the miss below
     * still lands there, so it cannot answer "were the pixels in the image real". These two can.
     */
    static long capturedUploads;
    static long capturedUploadBytes;
    static long capturedUploadMisses;

    /**
     * {@return one line with the GL-less capture counters}, so a run log distinguishes "this mirror was filled from the
     * upload the game made" from "the stub had nothing and the mirror was deliberately left empty".
     * <p>
     * {@code filled} counts the images that actually received the captured pixels, {@code skippedNoCapture} the calls
     * that threw instead of uploading a buffer nothing had written. A run in which the block atlas renders has
     * {@code filled} at least one; a GL-less run with {@code skippedNoCapture} rising is a run in which the stub did
     * not see the game's upload, which is the one thing to check before looking at the frame.
     */
    static String capturedUploadSummary() {
        return "filled=" + capturedUploads + " bytes=" + capturedUploadBytes
                + " skippedNoCapture=" + capturedUploadMisses;
    }


    /**
     * Levels a patch left unwritten because the producer supplied no data for them, counted only where the producer's
     * own chain ended - see {@link #mirrorLevelSummary()}.
     */
    static long patchLevelsBeyondProducerChain;
    static long patchLevelsWritten;
    static final long[] PATCH_LEVEL_HISTOGRAM = new long[12];

    /**
     * Patches that left a level inside the sampler's reach unwritten.
     * <p>
     * Zero is the N07 guarantee: the sampler blends level 0 with level 1, so a producer that patched level 0 and not
     * level 1 would leave the frame reading last frame's blur. Counted per patch rather than derived, so it cannot be
     * hidden by another patch of the same texture having supplied more levels.
     */
    static long patchReachUnwritten;

    static long patchRefusals;

    /** The highest reach any sampler in this process was created with, so the census reports what was built. */
    static int samplerReachObserved = VulkanGlTexture.SAMPLER_MAX_LOD_DEFAULT;

    /**
     * {@return one line with the per-level patch census}, so a run says which mip levels the animated writes reached
     * and whether any level the sampler can read was left behind (audit N07).
     * <p>
     * {@code levels=[0:12 1:12 2:12 3:12 4:12]} is a producer that supplies its whole chain - Minecraft's
     * {@code TextureAtlasSprite} generates one per animated frame, and {@code TextureUtil.uploadTextureMipmap} hands
     * every level of it over. {@code levels=[0:12]} alone, with {@code beyondProducerChain} rising, is a producer that
     * supplies level 0 only; its higher levels then hold what the last whole upload or patch put there, which is the
     * same content OpenGL holds for that texture after the same {@code glTexSubImage2D}.
     * <p>
     * {@code samplerReach} is the highest level any sampler in this process was created with (the per-mirror
     * {@link VulkanGlTexture#samplerMaxLod}, whose default is {@link VulkanGlTexture#SAMPLER_MAX_LOD_DEFAULT}) and
     * {@code reachUnwritten} counts the patches that left a level inside that reach unwritten. That number being zero
     * is the guarantee audit N07 asks for: the levels the sampler can reach are the levels the producer patched. The
     * levels above the reach are counted separately and are not a staleness claim - the sampler never reads them, and
     * for a sprite inside the atlas they are other sprites' regions.
     */
    static String mirrorLevelSummary() {
        StringBuilder text = new StringBuilder("levels=[");
        for (int level = 0; level < PATCH_LEVEL_HISTOGRAM.length; level++) {
            if (PATCH_LEVEL_HISTOGRAM[level] > 0) {
                text.append(level).append(':').append(PATCH_LEVEL_HISTOGRAM[level]).append(' ');
            }
        }
        return text.append("] written=").append(patchLevelsWritten)
                .append(" beyondProducerChain=").append(patchLevelsBeyondProducerChain)
                .append(" samplerReach=").append(samplerReachObserved)
                .append(" reachUnwritten=").append(patchReachUnwritten)
                .append(" refusals=").append(patchRefusals).toString();
    }

}
