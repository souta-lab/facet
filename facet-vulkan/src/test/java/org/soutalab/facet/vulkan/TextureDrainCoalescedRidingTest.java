package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression contract for #1560 (black static terrain with shader packs OFF while animated
 * sprites such as water stay coloured).
 *
 * <p>Coalesced non-drain texture batches ({@code facet$submitDeferredTexture}) mark their staging
 * slices {@code FRAME_RIDING} until reclaim resolves them. When the shared staging pool filled
 * with those coalesced slices during loading, a queued blank atlas upload (2048x1024 all zeros)
 * stayed queued behind them; {@code facet$drainTextureUploads()} at the atlas patch boundary
 * saw {@code hasFrameRiding() == true} and returned early without flushing or reclaiming those
 * deferred texture submits, letting all static sprite patches run first and then letting the
 * delayed zeroed whole-atlas upload overwrite the GPU atlas later.
 */
class TextureDrainCoalescedRidingTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";

    @Test
    void drainTextureUploadsReclaimsDeferredTextureSubmitsBeforeYieldingToOpenFrame() throws IOException {
        String src = read(CONTEXT);
        int start = src.indexOf("private void facet$drainTextureUploads(");
        assertTrue(start >= 0, "facet$drainTextureUploads must exist");
        int end = src.indexOf("private synchronized boolean facet$reclaimOneDeferredTextureSubmit(", start);
        assertTrue(end > start, "facet$reclaimOneDeferredTextureSubmit must follow drain");
        String drainBody = src.substring(start, end);

        int hasRiding = drainBody.indexOf("service.stagingPool().hasFrameRiding()");
        int reclaimCall = drainBody.indexOf("if (facet$reclaimOneDeferredTextureSubmit())");
        int yieldReturn = drainBody.indexOf("return;", reclaimCall);
        assertTrue(hasRiding >= 0 && reclaimCall > hasRiding && yieldReturn > reclaimCall,
                "facet$drainTextureUploads must reclaim deferred texture submits before yielding to hasFrameRiding()");

        int helperEnd = src.indexOf("public void facet$drainTextureUploads()", end);
        assertTrue(helperEnd > end);
        String helperBody = src.substring(end, helperEnd);
        assertTrue(helperBody.contains("facet$flushBatchedSubmits(FlushSubmitCaller.TEXTURE_STANDALONE);"),
                "reclaim helper must flush pending batched texture submits");
        assertTrue(helperBody.contains("facet$pollDeferredSubmits();"),
                "reclaim helper must poll already-completed deferred submits");
        assertTrue(helperBody.contains("facet$awaitDeferredEntry(entry, \"texture upload drain\");"),
                "reclaim helper must await the oldest deferred entry holding texture slices");
    }

    @Test
    void resolvingCoalescedRidingSlicesUnblocksQueuedBlankAtlasBeforePatchBoundary() {
        TextureUploadService service = new TextureUploadService(1024L, 1L);
        // Fill the entire staging pool with a coalesced FRAME_RIDING upload.
        TextureUploadService.UploadRequest modTex = new TextureUploadService.UploadRequest(
                10L, 0, 7, true, TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(0, 0, 1, 0, 0, 0, 16, 16, 1), 0x1000L, 1024L, 1);
        service.enqueue(modTex);
        long[] ridingOffset = new long[1];
        service.flush(0L, batch -> {
            ridingOffset[0] = batch.get(0).stagingOffset;
            return TextureUploadService.BatchSubmitter.FRAME_RIDING;
        });
        assertTrue(service.stagingPool().hasFrameRiding());
        assertEquals(0, service.pendingRequests());

        // Now enqueue a blank block-atlas upload that does not fit behind the riding slice.
        TextureUploadService.UploadRequest blankAtlas = new TextureUploadService.UploadRequest(
                13L, 0, 7, true, TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(0, 0, 1, 0, 0, 0, 16, 16, 1), 0x2000L, 512L, 1);
        service.enqueue(blankAtlas);
        TextureUploadService.FlushResult blocked = service.flush(0L, batch -> 1L);
        assertEquals(0, blocked.batchesSubmitted());
        assertEquals(1, service.pendingRequests(), "blank atlas stays queued while riding slice holds pool");

        // Reclaiming the coalesced deferred texture submit resolves the riding slice with its stamp.
        service.stagingPool().resolveFrameRiding(ridingOffset[0], 10L);
        assertFalse(service.stagingPool().hasFrameRiding());

        // Drain now retires the resolved slice and flushes the blank atlas before patches run.
        TextureUploadService.FlushResult drained = service.flush(10L, batch -> 11L);
        assertEquals(1, drained.batchesSubmitted());
        assertEquals(1, drained.requestsSubmitted());
        assertEquals(0, service.pendingRequests(), "blank atlas must be flushed before patch batch starts");
    }

    @Test
    void anIssuedUploadStillRunningOnTheGpuDoesNotCountAsQueued() {
        TextureUploadService service = new TextureUploadService(1024L, 1L);
        service.enqueue(new TextureUploadService.UploadRequest(
                10L, 0, 7, true, TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(0, 0, 1, 0, 0, 0, 8, 8, 1), 0x1000L, 256L, 1));
        assertFalse(service.allIssued(), "a queued upload has to be issued before the patches");

        service.flush(0L, batch -> 5L);

        assertTrue(service.stagingPool().hasOutstanding(), "the GPU has not confirmed the upload");
        assertTrue(service.allIssued(), "the patches may be recorded behind the running upload");
    }

    @Test
    void theAnimationPatchBatchOrdersBehindUploadsWithoutWaitingForThem() throws IOException {
        String texture = read("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java");
        int begin = texture.indexOf("public boolean beginPatchBatch()");
        String body = texture.substring(begin, texture.indexOf("public void endPatchBatch()", begin));
        assertTrue(body.contains("context.facet$issueQueuedTextureUploads();"),
                "queued uploads are issued before the tick's patches");
        assertFalse(body.contains("facet$drainTextureUploads("),
                "the client tick must not wait for the GPU to finish earlier uploads");
    }

    private static String read(String repoRelative) throws IOException {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        return new String(Files.readAllBytes(fromModule), StandardCharsets.UTF_8);
    }
}
