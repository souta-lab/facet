package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK13;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for final-form Step 3 (Transfer Prelude): {@code VulkanContext.flushUploads} must be able to
 * record the pending copies into the frame coordinator's open unified frame buffer instead of opening an
 * upload command buffer of its own and submitting it separately - gated by the
 * {@code facet.vulkan.unifiedTransferPrelude} probe, byte-identical to the legacy flush when the probe is
 * off or no frame buffer is recording.
 * <p>
 * The barrier pairing (UO-4) and the slot ledger are pinned by execution against the pure mask providers:
 * the prelude's closing barrier must make the copies' transfer writes visible to exactly the consumer set
 * the standalone flush's closing barrier names. The device-bound wiring (which buffer a flush records
 * into, where the slot mask drains) is pinned by source shape, the same treatment
 * {@link UploadCopyGroupingContractTest} gives the grouping that lives inside the same method.
 */
class TransferPreludeOrderingTest {

    private static final String CONTEXT =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java";
    private static final String COORDINATOR =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java";
    private static final String ADAPTER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java";
    private static final String GL_TEXTURE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java";
    private static final String LANE1_FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static String methodBody(String source, String signature, String nextSignature) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "missing method: " + signature);
        int end = source.indexOf(nextSignature, start);
        assertTrue(end > start, "method body must be delimited by " + nextSignature);
        return source.substring(start, end);
    }

    @Test
    void preludePreBarrierCoversPriorWritesAndHandsToTransfer() {
        long[] masks = VulkanContext.facet$preludePreBarrier2();
        assertEquals(VK13.VK_PIPELINE_STAGE_2_ALL_GRAPHICS_BIT | VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT
                | VK13.VK_PIPELINE_STAGE_2_HOST_BIT, masks[0],
                "the pre-copy barrier waits on every stage that may still read or write the ring and the destinations");
        assertEquals(VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT | VK13.VK_ACCESS_2_HOST_WRITE_BIT, masks[1],
                "prior transfer writes and host writes into the ring are the accesses being made finished");
        assertEquals(VK13.VK_PIPELINE_STAGE_2_TRANSFER_BIT, masks[2],
                "the copies themselves are transfer work");
        assertEquals(VK13.VK_ACCESS_2_TRANSFER_READ_BIT | VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT, masks[3],
                "the copies read the ring and write the destinations");
    }

    @Test
    void preludePostBarrierMakesCopiesVisibleToEveryConsumerStage() {
        long[] pre = VulkanContext.facet$preludePreBarrier2();
        long[] post = VulkanContext.facet$preludePostBarrier2();
        assertEquals(pre[2], post[0], "the closing barrier's source stage is the copies' own stage (pairing)");
        assertEquals(VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT, post[1],
                "the closing barrier flushes the copies' transfer writes");
        assertEquals(VK13.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT, post[2],
                "every later stage in the frame buffer may consume the copies");
        long consumers = VK13.VK_ACCESS_2_VERTEX_ATTRIBUTE_READ_BIT | VK13.VK_ACCESS_2_INDEX_READ_BIT
                | VK13.VK_ACCESS_2_SHADER_READ_BIT | VK13.VK_ACCESS_2_UNIFORM_READ_BIT
                | VK13.VK_ACCESS_2_TRANSFER_READ_BIT | VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT
                | VK13.VK_ACCESS_2_MEMORY_READ_BIT;
        assertEquals(consumers, post[3],
                "the visible-to set matches the standalone flush's closing barrier exactly");
    }

    @Test
    void barrierMasksAreFreshArraysAndMutationDoesNotStick() {
        long[] pre = VulkanContext.facet$preludePreBarrier2();
        long[] post = VulkanContext.facet$preludePostBarrier2();
        assertEquals(4, pre.length);
        assertEquals(4, post.length);
        long preSrc = pre[0];
        long postDst = post[3];
        pre[0] = 0L;
        post[3] = 0L;
        assertEquals(preSrc, VulkanContext.facet$preludePreBarrier2()[0],
                "each call hands out its own mask array");
        assertEquals(postDst, VulkanContext.facet$preludePostBarrier2()[3]);
    }

    @Test
    void preludeBarrierChainIsClosedUnderItsOwnStages() {
        long[] pre = VulkanContext.facet$preludePreBarrier2();
        long[] post = VulkanContext.facet$preludePostBarrier2();
        assertTrue((pre[0] & pre[2]) != 0L,
                "the pre barrier waits on the transfer stage the copies run on");
        assertEquals(pre[3] & VK13.VK_ACCESS_2_TRANSFER_WRITE_BIT, post[1],
                "exactly the copies' write access is flushed by the post barrier");
        assertTrue((post[3] & VK13.VK_ACCESS_2_TRANSFER_READ_BIT) != 0L,
                "a later transfer may read what the prelude copied");
        assertEquals(0L, post[1] & VK13.VK_ACCESS_2_TRANSFER_READ_BIT,
                "reads are not flushed as writes");
        assertTrue(VulkanContext.UNIFIED_TRANSFER_PRELUDE,
                "the prelude is default-on; settle/drain seats opt out per call, not by probe");
    }

    @Test
    void flushIsProbeGatedAndSettleForcesTheStandaloneSubmit() throws IOException {
        String source = read(CONTEXT);
        assertFalse(source.contains("probeBool(\"facet.vulkan.unifiedTransferPrelude\")"),
                "the prelude is gated by its own probe, default on since final-form Step 1");
        String flush = methodBody(source, "public void flushUploads()", "private void facet$flushUploads");
        assertTrue(flush.contains("facet$flushUploads(true);"),
                "the public flush allows the prelude");
        String settle = methodBody(source, "public void settleUploads()", "/**\n     * The canonical reserve figure");
        assertTrue(settle.contains("facet$flushUploads(false);"),
                "settleUploads must force the standalone submit: its wait only covers submitted work");
    }

    @Test
    void boundaryLeavesPendingCopiesToTheNextHeadPrelude() throws IOException {
        String context = read(CONTEXT);
        assertFalse(context.contains("flushUploadsStandalone"),
                "H6 removes the boundary standalone flush outright: no method, no caller");
        String coordinator = read(COORDINATOR);
        int finish = coordinator.indexOf("void facet$finishFrameBuffer()");
        assertTrue(finish >= 0, "the frame boundary seat must exist");
        String boundary = coordinator.substring(finish, finish + 1600);
        assertTrue(!boundary.contains("this.context.flushUploads"),
                "finishFrameBuffer must not flush at the boundary at all: copies still pending "
                        + "stay pending for the next frame's head prelude, which records them "
                        + "ahead of every draw of that frame - and folding them into this "
                        + "buffer would record them after the draws that read them");
        String frontend = read(LANE1_FRONTEND);
        assertTrue(frontend.contains(
                "if (!FrameCoordinator.frameBufferOpenAny() || VulkanContext.UNIFIED_TRANSFER_PRELUDE) {"),
                "Lane 1's descriptor seat flushes under the prelude, so the copies record into "
                        + "the frame buffer ahead of the cull/draw commands that consume them");
    }

    @Test
    void textureBatchesRideTheFrameBufferAndResolveAtItsReclaim() throws IOException {
        String context = read(CONTEXT);
        String submit = methodBody(context, "private long facet$submitTextureBatch",
                "private long facet$recordTextureBatchIntoFrame");
        assertTrue(submit.contains("facet$recordTextureBatchIntoFrame(frameBuffer, batch)"),
                "the texture submitter records into the open frame buffer under the prelude");
        assertTrue(submit.contains("!this.textureDrainActive"),
                "a wait-driving drain forces the standalone submit: it awaits the stamps it "
                        + "is handed, and a riding batch has none until the frame's reclaim");
        String record = methodBody(context, "private long facet$recordTextureBatchIntoFrame",
                "private void facet$recordTextureUploadWhole");
        assertTrue(record.contains("this.framePreludeTextureSlices.add"),
                "a riding batch accumulates its staging slices onto the frame's ledger");
        assertTrue(record.contains("return TextureUploadService.BatchSubmitter.FRAME_RIDING;"),
                "the submitter reports the ride, so the service marks the slices unstamped");
        String frameSubmit = methodBody(context, "public synchronized long facet$submitDeferredFrame",
                "public boolean facet$submitDeferredExternal");
        assertTrue(frameSubmit.contains("entry.textureStagingSlices = slices;"),
                "the frame's deferred entry takes the accumulated texture slices over");
        assertTrue(frameSubmit.contains("this.framePreludeTextureSlices.clear();"),
                "and the accumulator is drained, so the next frame starts empty");
        String reclaim = methodBody(context, "private void facet$reclaimDeferred",
                "private DeferredSubmit takeDeferredEntry");
        assertTrue(reclaim.contains("resolveFrameRiding(textureSlices[i], stamp)"),
                "the frame's reclaim stamps the riding slices with the batch's identity");
        String coordinator = read(COORDINATOR);
        int begin = coordinator.indexOf("this.frameBufferOpen = true;");
        assertTrue(begin >= 0, "beginFrame must mark the frame buffer open");
        String head = coordinator.substring(begin, begin + 2600);
        assertTrue(head.contains("this.context.facet$flushTextureUploads();"),
                "the frame head drives the texture queue too, so uploads queued before the "
                        + "frame land at the single frame buffer's head, ahead of every draw");
    }

    @Test
    void textureBatchStackFrameIsChunkedNotPerUploadNorPerBatch() throws IOException {
        // q-facet-v040-1331 + #1683: the code shape is the contract here. A whole upload
        // allocates a barrier, a copy, and a blit plus barrier per mip level from the
        // MemoryStack, so a stack frame shared across the whole batch grows with the batch
        // and a loading-finish drain of dozens of mipped textures crashed with
        // OutOfMemoryError: Out of stack space. The per-upload frame 0cb5326508c2 put in
        // its place pays a stackPush/pop per texture and is the seat the #1683 bisect
        // isolated for the RX BSL P50 step into the 6 ms band. The contract is therefore
        // the chunked middle: both batch recorders route through the chunk driver, the
        // driver alone opens stack frames (one per chunk of
        // TEXTURE_UPLOAD_STACK_CHUNK_UPLOADS uploads), and the per-upload helper opens
        // none of its own.
        String context = read(CONTEXT);
        String submit = methodBody(context, "private long facet$submitTextureBatch",
                "private long facet$recordTextureBatchIntoFrame");
        assertTrue(submit.contains("facet$recordTextureBatchChunked(commandBuffer, batch"),
                "the standalone batch records through the chunk driver");
        assertFalse(submit.contains("MemoryStack.stackPush()"),
                "the standalone batch must not open a stack frame of its own");
        String record = methodBody(context, "private long facet$recordTextureBatchIntoFrame",
                "private long facet$recordTextureBatchChunked");
        assertTrue(record.contains("facet$recordTextureBatchChunked(frameBuffer, batch"),
                "the frame-riding batch records through the chunk driver");
        assertFalse(record.contains("MemoryStack.stackPush()"),
                "the frame-riding batch must not open a stack frame of its own");
        String driver = methodBody(context, "private long facet$recordTextureBatchChunked",
                "private void facet$recordTextureUpload(");
        assertTrue(driver.contains("try (MemoryStack stack = MemoryStack.stackPush())"),
                "the chunk driver opens (and pops) one stack frame per chunk");
        assertTrue(driver.contains("TEXTURE_UPLOAD_STACK_CHUNK_UPLOADS"),
                "the chunk size is the named bounded constant, so the stack footprint "
                        + "stays capped no matter how large the batch is");
        String helper = methodBody(context, "private void facet$recordTextureUpload(",
                "private void facet$recordTextureUploadWhole");
        assertFalse(helper.contains("MemoryStack.stackPush()"),
                "the per-upload helper must not push/pop a frame per upload (the #1683 seat)");
    }

    @Test
    void preludeSlotsRideTheFrameEntryAndAreFreedAtItsReclaim() throws IOException {
        String source = read(CONTEXT);
        String frameFlush = methodBody(source, "private void facet$flushUploadsIntoFrame",
                "private long[] facet$recordPendingUploadBatch");
        assertTrue(frameFlush.contains("this.framePreludeUploadSlotMask |= uploadSlotMask;"),
                "a prelude flush accumulates the slots it read onto the frame's mask");
        assertTrue(frameFlush.contains(
                "facet$releaseUploadSlotsAfterFlush(this.uploadSlotFree, this.uploadSlotCursor, uploadSlotMask, true);"),
                "the slots are marked in flight, not freed - the frame has not run yet");
        String submit = methodBody(source, "public synchronized long facet$submitDeferredFrame",
                "public boolean facet$submitDeferredExternal");
        assertTrue(submit.contains("entry.uploadSlotMask = this.framePreludeUploadSlotMask;"),
                "the frame's deferred entry takes the accumulated mask over");
        assertTrue(submit.contains("this.framePreludeUploadSlotMask = 0L;"),
                "and the accumulator is drained, so the next frame starts empty");
    }

    @Test
    void preludeRecordsAtTheFrameHeadAndAtEachFlushPoint() throws IOException {
        String coordinator = read(COORDINATOR);
        int begin = coordinator.indexOf("this.frameBufferOpen = true;");
        assertTrue(begin >= 0, "beginFrame must mark the frame buffer open");
        String head = coordinator.substring(begin, begin + 1600);
        assertTrue(head.contains("if (VulkanContext.UNIFIED_TRANSFER_PRELUDE) {"),
                "the frame head carries the prelude seat under the probe");
        assertTrue(head.contains("this.context.flushUploads();"),
                "the seat is the flush itself, so the head copies land ahead of every draw");
        String open = methodBody(coordinator, "VkCommandBuffer facet$openFrameCommandBuffer()",
                "public static boolean captureActiveAny()");
        assertTrue(open.contains("this.commandState.recording()"),
                "the supplier answers only while the frame buffer is actually recording");
        String adapter = read(ADAPTER);
        assertTrue(adapter.contains(
                "context.facet$setOpenFrameBufferSupplier(this.frameCoordinator::facet$openFrameCommandBuffer);"),
                "the backend installs the coordinator as the context's open-frame source");
    }

    @Test
    void dirtyLightmapGateAnswersFromTheFiledHashBeforeTheRead() throws IOException {
        String texture = read(GL_TEXTURE);
        assertFalse(texture.contains("probeBool(\"facet.vulkan.dirtyLightmapGate\")"),
                "the light map gate is gated by its own probe, default on since final-form Step 1");
        String upload = methodBody(texture, "boolean uploadFromGlTexture(int glTextureId, int glTextureTarget, boolean budgeted)",
                "public boolean hasFullContent()");
        int gate = upload.indexOf("textureFiledContentHash(glTextureId, 0)");
        int read = upload.indexOf("readGlLevel0(glTextureId, glTextureTarget)");
        assertTrue(gate >= 0, "the gate reads the capture store's filed content hash");
        assertTrue(read > gate, "the gate is consulted before the level is read");
        assertTrue(upload.contains("glTextureId == LightmapIdSource.lightmapTextureId()"),
                "the gate is scoped to the light map only");
        assertTrue(upload.contains("this.lastLightmapFiledHash = this.pendingLightmapFiledHash;"),
                "a landed upload commits the fold it was built from");
    }

    /**
     * The copies are invalid inside a rendering instance, and {@code commandState} does not know the main instance
     * the converter keeps open between direct GL draws: the supplier has to end it before it hands the buffer out.
     */
    @Test
    void theFrameBufferIsHandedOutOnlyOutsideTheConvertersHeldInstance() throws IOException {
        String supplier = methodBody(read(COORDINATOR), "VkCommandBuffer facet$openFrameCommandBuffer()",
                "public static boolean captureActiveAny()");
        int close = supplier.indexOf("DirectGlFrameBridge.closeConverterRendering(this.commandBuffer);");
        assertTrue(close >= 0, "the converter's held instance is ended");
        assertTrue(close < supplier.indexOf("return this.commandBuffer;"), "before the buffer is handed out");
    }
}
