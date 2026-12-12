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
 * Source contracts for the S3R-3 landing-A wiring: the shared texture upload service is owned
 * by the context, its batches ride the NORMAL deferred entry (the buffer is the context's own
 * one-shot buffer, so the D1 external entry - for buffers another owner must never see
 * recycled - must not appear), the budget gate and the ledger settlement sit in the submitter,
 * the deferred poll drives the queue, teardown destroys the backing, and the texture routes
 * its verbatim full-level uploads through the service while transform-armed textures keep the
 * legacy path. The mechanism lives inside device-bound methods, so - like
 * {@link PresentTransitionFoldContractTest} - these pins are by source shape.
 * <p>
 * Structural seats (per AGENTS.md): the context/texture wiring above is
 * device-bound with no device-free execution seat. The two device-free seats
 * the wiring drives - the budget ledger's gate/settle account and the
 * service counters the summary line splices in - are executed directly below.
 */
class TextureUploadWiringContractTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String TEXTURE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java";
    private static final String DIAGNOSTICS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static String window(String text, String anchor, int length) {
        int start = text.indexOf(anchor);
        assertTrue(start >= 0, "anchor is present: " + anchor);
        return text.substring(start, Math.min(text.length(), start + length));
    }

    @Test
    void theContextOwnsTheServiceOnASlabBacking() throws IOException {
        String body = window(read(CONTEXT), "TextureUploadService facet$textureUploadService()", 3000);
        assertTrue(body.contains("facet$hostVisibleSlabs("), "the backing is a slab-pool slice");
        assertTrue(body.contains("new TextureUploadService(TEXTURE_STAGING_CAPACITY_BYTES, 16L)"),
                "the service is created with the recorded capacity");
    }

    @Test
    void batchesRideTheNormalDeferredEntryNeverTheExternalOne() throws IOException {
        String body = window(read(CONTEXT), "private long facet$submitTextureBatch(", 4200);
        assertTrue(body.contains("facet$submitDeferred(commandBuffer, 0L)"),
                "the batch buffer is the context's own and submits through the normal entry");
        assertFalse(body.contains("facet$submitDeferredExternal("),
                "the D1 external entry is for other-owned buffers and must not carry texture batches");
        assertTrue(body.contains("facet$submitDeferredTexture(commandBuffer, slices)"),
                "the coalesced form (q-facet-v040-1002) rides the normal deferred entry too,"
                        + " with the batch's slices on the entry for its reclaim to stamp");
        assertTrue(body.contains("facet$flushBatchedSubmits(FlushSubmitCaller.TEXTURE_STANDALONE)"),
                "the drain form still flushes before its stamp is read: a drain awaits its stamps");
    }

    @Test
    void theGateConsultsTheBudgetLedgerAndTheSubmitterSettlesIt() throws IOException {
        String context = read(CONTEXT);
        String gate = window(context, "private boolean facet$textureUploadMayIssue(", 1200);
        assertTrue(gate.contains("wouldExceed("), "the gate asks the ledger before issuing");
        assertTrue(gate.contains("noteDeferred("), "an over-budget request is noted as deferred");
        String submitter = window(context, "private long facet$submitTextureBatch(", 2600);
        assertTrue(submitter.contains("noteFlushed("), "submitted texture bytes enter the window account");
        assertTrue(submitter.contains("noteDeferredIssued("),
                "a previously deferred request settles its note when it submits");
    }

    @Test
    void thePollDrivesTheQueueAndTeardownDestroysTheBacking() throws IOException {
        String context = read(CONTEXT);
        String poll = window(context, "public int facet$pollDeferredSubmits()", 5200);
        assertTrue(poll.contains("facet$flushTextureUploads()"),
                "the deferred poll is the frame-side drive point");
        String delete = window(context, "public void delete()", 24000);
        assertTrue(delete.contains("destroyTextureStagingBacking()"),
                "context teardown destroys the shared staging backing");
    }

    @Test
    void theTextureRoutesVerbatimUploadsAndKeepsTransformedOnesLegacy() throws IOException {
        String texture = read(TEXTURE);
        String whole = window(texture, "private void copyToImage(ByteBuffer pixels, int pixelWidth, int pixelHeight,"
                + " int level, int offsetX, int offsetY)", 3800);
        assertTrue(whole.contains("facet$tryServiceUploadWhole("), "level-0 uploads try the service first");
        String level = window(texture, "private void copyMipLevelToImage(", 2600);
        assertTrue(level.contains("facet$tryServiceUploadLevel("), "single-level uploads try the service first");
        String armed = window(texture, "private boolean facet$uploadTransformArmed()", 400);
        assertTrue(armed.contains("poisonColour") && armed.contains("encodeIds"),
                "poison and coordinate-encode keep the transforming legacy path");
        String destroy = window(texture, "private void destroyImageResources()", 1800);
        assertTrue(destroy.contains("facet$drainTextureUploads()"),
                "image destroy/recreate drains the queue before retiring the handle");
        // q-facet-v040-1089: the drain alone does not protect the destroy - it has early
        // exits (the frame-riding yield, the re-entrant no-op) that leave the queue
        // non-empty, and a queued request freezes the raw handle it was enqueued with.
        // The destroy therefore cancels its own image's queued requests, and the cancel
        // must sit before the drain so the invariant holds even when the drain yields.
        int cancelAt = destroy.indexOf("cancelRequestsFor(this.image)");
        assertTrue(cancelAt >= 0,
                "image destroy cancels its own image's queued requests (q-facet-v040-1089)");
        assertTrue(cancelAt < destroy.indexOf("facet$drainTextureUploads()"),
                "the cancel runs before the drain, so a yielding drain cannot strand a request");
    }

    @Test
    void aBudgetDeferredEnqueueStaysQueuedInsteadOfUngatedDraining() throws IOException {
        // U1 (2026-12-09): the synchronous enqueue seat must not convert a budget
        // deferral into an ungated wait-drive. It runs the gated flush, snapshots a
        // still-queued request's source bytes (detaching them from the caller's
        // buffer), and returns with the request queued for the budget path.
        String body = window(read(CONTEXT), "public void facet$enqueueTextureUpload(", 900);
        assertTrue(body.contains("facet$flushTextureUploads()"),
                "the enqueue seat runs the gated flush first");
        assertTrue(body.contains("snapshotQueuedSource(request)"),
                "a still-queued request's bytes are detached from the caller's buffer");
        assertFalse(body.contains("facet$drainTextureUploads("),
                "the enqueue seat never wait-drives the queue ungated");
        assertFalse(body.contains("facet$awaitTextureStamp("),
                "the enqueue seat never awaits a texture stamp");
    }

    @Test
    void theSummaryLineCarriesTheFourCounters() throws IOException {
        String diagnostics = read(DIAGNOSTICS);
        assertTrue(diagnostics.contains("textureUploadSubmits="), "submits counter is spliced in");
        assertTrue(diagnostics.contains("textureUploadBytes="), "bytes counter is spliced in");
        assertTrue(diagnostics.contains("textureUploadDeferredBytes="), "deferred counter is spliced in");
        assertTrue(diagnostics.contains("textureUploadCancelled="), "cancelled counter is spliced in");
    }

    @Test
    void theGateAndSubmitterAccountsSettleAsTheWiringClaims() {
        // The exact call sequence the wiring pins describe: the gate asks
        // wouldExceed, notes an over-budget request deferred, and the
        // submitter settles with noteFlushed + noteDeferredIssued.
        UploadBudgetLedger ledger = new UploadBudgetLedger(100L, 1000L);
        assertFalse(ledger.wouldExceed(1L, 100L), "exactly at budget still issues");
        assertEquals(0L, ledger.noteFlushed(1L, 100L), "a full-but-not-over window overruns by 0");
        assertTrue(ledger.wouldExceed(1L, 1L), "one more byte in this window is over budget");
        assertFalse(ledger.wouldExceed(2L, 100L), "a fresh window reads empty to the pure query");
        assertTrue(ledger.noteDeferred(50L), "the over-budget request is noted deferred");
        assertEquals(50L, ledger.deferredOutstandingBytes());
        // Next frame the deferred bytes issue and settle their note.
        assertEquals(0L, ledger.noteFlushed(2L, 50L));
        ledger.noteDeferredIssued(50L);
        assertEquals(0L, ledger.deferredOutstandingBytes(), "the deferred note is settled");
        assertEquals(50L, ledger.deferredTotalBytes(), "the cumulative deferred total stays");
        assertEquals(150L, ledger.totalFlushedBytes());
        assertEquals(0L, ledger.totalOverrunBytes());
        // An ungated flush over budget is accounted as overrun, never refused.
        assertEquals(30L, ledger.noteFlushed(2L, 80L),
                "50 already in the window + 80 = 30 beyond the 100 budget");
        assertEquals(30L, ledger.windowOverrunBytes());
        assertEquals(30L, ledger.totalOverrunBytes());
    }

    @Test
    void theSummaryCountersMoveWithTheService() {
        TextureUploadService service = new TextureUploadService(4096L, 16L);
        assertEquals(0L, service.submits());
        assertEquals(0L, service.uploadedBytes());
        assertEquals(0L, service.cancelledRequests());
        service.enqueue(new TextureUploadService.UploadRequest(11L, 0, 7, false,
                TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(0, 0, 1, 0, 0, 0, 1, 1, 1), 0x1000L, 64L));
        service.enqueue(new TextureUploadService.UploadRequest(12L, 0, 7, false,
                TextureUploadService.Urgency.DEFERRABLE,
                new TextureUploadService.Region(0, 0, 1, 0, 0, 0, 1, 1, 1), 0x2000L, 32L));
        assertEquals(1, service.cancelRequestsFor(12L),
                "the destroy seat's cancel drops only its own image's request");
        assertEquals(1L, service.cancelledRequests(),
                "textureUploadCancelled counts the dropped request");
        TextureUploadService.FlushResult result = service.flush(0L, batch -> 100L);
        assertEquals(1, result.requestsSubmitted());
        assertEquals(1L, service.submits(), "textureUploadSubmits counts the batch");
        assertEquals(64L, service.uploadedBytes(),
                "textureUploadBytes counts only submitted bytes, not cancelled ones");
        assertEquals(0, service.pendingRequests());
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
