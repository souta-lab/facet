package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts for q-facet-v040-1002: the TEXTURE_STANDALONE immediate flush is
 * coalesced. A standalone texture batch used to force a vkQueueSubmit of its own -
 * about one extra submit per frame in vanilla steady state (RESIDUAL-1001 section 2) -
 * only so its completion stamp could be read, because the timeline value is allocated
 * at flush time. The coalesced form instead lets the batch's deferred entry carry the
 * staging slices to the next natural flush point and reports FRAME_RIDING, so the
 * entry's reclaim stamps the slices with the carrying batch's identity - the ledger
 * the H6 frame-riding form already uses, which can only retire a slice late, never
 * early. The wait-driving drain keeps the old form entire: it awaits the stamps it is
 * handed, and a riding batch has no stamp until its reclaim, so a seat that may wait
 * never rides. The mechanism lives inside device-bound methods, so - like
 * {@link TextureUploadWiringContractTest} - these pins are by source shape.
 * <p>
 * Conversion (#451): the coalesced form's ledger is executed directly through
 * {@link TextureUploadService} - a FRAME_RIDING submit leaves slices unstamped and
 * unretirable until the carrying batch's reclaim resolves them - while the device-bound
 * recording seats in VulkanContext remain documented structural pins.
 */
class TextureStandaloneCoalesceContractTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static String methodBody(String text, String anchor, String nextAnchor) {
        int start = text.indexOf(anchor);
        assertTrue(start >= 0, "anchor is present: " + anchor);
        int end = text.indexOf(nextAnchor, start + anchor.length());
        assertTrue(end > start, "the following anchor is present: " + nextAnchor);
        return text.substring(start, end);
    }

    @Test
    void theCoalescedFormRidesTheDeferredEntryAndReportsRiding() throws IOException {
        String submit = methodBody(read(CONTEXT), "private long facet$submitTextureBatch(",
                "private long facet$recordTextureBatchIntoFrame");
        int guard = submit.indexOf("if (!this.textureDrainActive) {");
        int ride = submit.indexOf("facet$submitDeferredTexture(commandBuffer, slices);");
        int report = submit.indexOf("return TextureUploadService.BatchSubmitter.FRAME_RIDING;");
        assertTrue(guard >= 0 && ride > guard && report > ride,
                "outside a drain, the batch's entry carries its slices and the submitter"
                        + " reports the ride, so the service marks the slices unstamped");
        assertTrue(submit.substring(guard, ride).contains("slices[i] = batch.get(i).stagingOffset;"),
                "every resolved upload's staging slice rides the entry");
    }

    @Test
    void theDrainFormKeepsItsFlushAndStampRead() throws IOException {
        String submit = methodBody(read(CONTEXT), "private long facet$submitTextureBatch(",
                "private long facet$recordTextureBatchIntoFrame");
        int coalesced = submit.indexOf("facet$submitDeferredTexture(commandBuffer, slices);");
        int plain = submit.indexOf("facet$submitDeferred(commandBuffer, 0L);");
        int flush = submit.indexOf(
                "facet$flushBatchedSubmits(FlushSubmitCaller.TEXTURE_STANDALONE);");
        int stamp = submit.indexOf("facet$deferredBatchTimelineValue(token)");
        assertTrue(plain > coalesced && flush > plain && stamp > flush,
                "past the coalesced form's return, the drain form still submits, flushes"
                        + " under the TEXTURE_STANDALONE caller tag, and only then reads"
                        + " the batch's timeline value");
    }

    @Test
    void theEntryCarriesTheSlicesAndTheReclaimStampsThem() throws IOException {
        String context = read(CONTEXT);
        String entry = methodBody(context, "private long facet$submitDeferredTexture(",
                "public synchronized long facet$submitDeferredFrame");
        assertTrue(entry.contains("entry.textureStagingSlices = textureSlices;"),
                "the deferred entry takes the batch's slices over");
        assertTrue(entry.contains("entry.textureStagingService = textureSlices != null"),
                "and the owning service, cleared again for a plain entry so a pooled"
                        + " entry never carries a previous batch's slices");
        String reclaim = methodBody(context, "private void facet$reclaimDeferred",
                "private DeferredSubmit takeDeferredEntry");
        assertTrue(reclaim.contains("facet$resolveFrameRidingTextureSlices(entry);"),
                "every deferred entry's reclaim resolves carried texture slices, not"
                        + " only a frame entry's");
        assertTrue(reclaim.contains("resolveFrameRiding(textureSlices[i], stamp)"),
                "the resolution stamps each slice with the carrying batch's identity");
    }

    private static TextureUploadService.UploadRequest request(long image, long bytes) {
        return new TextureUploadService.UploadRequest(image, 0, 7, false,
                TextureUploadService.Urgency.IMMEDIATE,
                new TextureUploadService.Region(0, 0, 1, 0, 0, 0, 1, 1, 1), 0x1000L, bytes);
    }

    // Execution half: the coalesced submit reports FRAME_RIDING, so the service marks the
    // slices frame-riding - no stamp exists, releaseCompleted can never retire them early,
    // and only the reclaim's resolveFrameRiding stamps them for ordinary retirement.
    @Test
    void frameRidingSlicesStayUnstampedUntilTheReclaimResolvesThem() {
        TextureUploadService service = new TextureUploadService(4096L, 1L);
        service.enqueue(request(11L, 100L));
        service.enqueue(request(12L, 200L));
        long[] offsets = new long[2];
        TextureUploadService.FlushResult result = service.flush(0L, batch -> {
            for (int i = 0; i < batch.size(); i++) {
                offsets[i] = batch.get(i).stagingOffset;
            }
            return TextureUploadService.BatchSubmitter.FRAME_RIDING;
        });
        assertEquals(1, result.batchesSubmitted());
        assertEquals(2, result.requestsSubmitted());
        assertEquals(0, service.pendingRequests());
        TextureStagingPool pool = service.stagingPool();
        assertTrue(pool.hasFrameRiding(), "riding slices are marked, not stamped");
        assertEquals(0L, pool.oldestInFlightValue(), "a riding slice names no timeline value");
        assertEquals(300L, pool.usedBytes());

        pool.releaseCompleted(Long.MAX_VALUE);
        assertEquals(300L, pool.usedBytes(),
                "releaseCompleted never retires an unresolved riding slice");
        assertTrue(pool.hasOutstanding());

        pool.resolveFrameRiding(offsets[0], 42L);
        pool.resolveFrameRiding(offsets[1], 42L);
        assertFalse(pool.hasFrameRiding());
        assertEquals(42L, pool.oldestInFlightValue(),
                "the reclaim stamps slices with the carrying batch's identity");
        pool.releaseCompleted(41L);
        assertEquals(300L, pool.usedBytes(), "not retired before the carrying stamp completes");
        pool.releaseCompleted(42L);
        assertEquals(0L, pool.usedBytes(), "retired once the carrying batch completes");
        assertFalse(pool.hasOutstanding());
    }

    // Execution half, the drain form's contrast: a stamped submit retires by its own
    // timeline value with no reclaim resolution involved.
    @Test
    void stampedSlicesRetireByTheirOwnTimelineValue() {
        TextureUploadService service = new TextureUploadService(4096L, 1L);
        service.enqueue(request(11L, 100L));
        service.flush(0L, batch -> 7L);
        TextureStagingPool pool = service.stagingPool();
        assertFalse(pool.hasFrameRiding());
        assertEquals(7L, pool.oldestInFlightValue());
        pool.releaseCompleted(6L);
        assertEquals(100L, pool.usedBytes());
        pool.releaseCompleted(7L);
        assertEquals(0L, pool.usedBytes());
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
