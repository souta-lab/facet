package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * L06-02: a deferred patch batch names the image, the extent and the staging slices it was deferred against,
 * so it has to be submitted before anything reuses or retires them.
 * <p>
 * Two whole-write entries broke that order. {@code copyToImage} reused the staging ring first - resetting the
 * cursor, overwriting the handed-out slices from offset 0, and on the growth path destroying the staging buffer
 * outright - and submitted the pending batch only afterwards, so the batch recorded copies of pixels that were
 * no longer the deferred ones, from a buffer that might no longer be the one the offsets were handed out of.
 * {@code recreateImageResources} retired the old image without touching the pending batch at all; the submit
 * guard in {@code transitionToShaderRead} then flushed it against the NEW image, declaring a sampled layout the
 * new image never had and copying rectangles measured for the old extent. The sibling entries
 * ({@code copyMipLevelToImage}, {@code transitionToShaderRead}) and the ring's own rule in
 * {@code reserveStagingSlice} - submit before reuse - already had the order right; these tests pin all three
 * whole-write entries to it.
 * <p>
 * The teardown entry {@code delete()} had the same hole in its sharpest form: it destroyed the staging buffer
 * and the image with a batch still open, and its own wait only confirms submissions already made, so nothing
 * ever submitted the batch at all. A late {@code endPatchBatch} would then record - or submit a command buffer
 * recorded earlier - against the zeroed image and staging handles. Its guard therefore also covers a batch
 * already flushed into its command buffer ({@code patchBatch != null}, no regions left pending), which the
 * whole-write guards never face: they run while the texture lives and the next flush would record the regions
 * first.
 * <p>
 * The read entry broke the same order from the other side (R-125). {@code readMirrorLevel} - the readback
 * behind the atlas establishment instrument and the bindless slot dump - called {@code ensureStaging} first
 * and submitted the pending batch only afterwards, so when the read's own demand outgrew the staging ring,
 * the growth path destroyed and reallocated the buffer the pending copies still read, and the late flush
 * copied the replacement buffer's unwritten bytes over the deferred rectangles: the R-125 poison cells and
 * one animated sprite landed as zeros in the very image the readback then reported. Its guard now precedes
 * {@code ensureStaging} like every other entry's.
 * <p>
 * The orderings live behind a live device, which the device-free drive cannot reach, so they are pinned as
 * source contracts in the shape {@code TextureUploadFaultTest} established.
 * <p>
 * Structural seats (per AGENTS.md): those submit-before-reuse orderings are
 * device-bound with no device-free execution seat. The one pure seat the
 * recreate entry drives - the mip-level count for the replacement extent -
 * is executed exhaustively below.
 */
class DeferredPatchBatchOrderTest {

    private static final String GUARD = "if (this.deferredCount > 0) submitPatchBatch();";

    @Test
    void aWholeImageUploadSubmitsThePendingBatchBeforeItReusesTheStagingRing() throws IOException {
        String source = textureSource();
        int entry = source.indexOf(
                "private void copyToImage(ByteBuffer pixels, int pixelWidth, int pixelHeight, int level,"
                        + " int offsetX, int offsetY)");
        assertTrue(entry >= 0, "copyToImage is declared");
        int end = source.indexOf("private void ensureStaging", entry);
        assertTrue(end > entry, "ensureStaging is declared after copyToImage");
        String body = source.substring(entry, end);
        int guard = body.indexOf(GUARD);
        int staging = body.indexOf("ensureStaging(bytes);");
        int pixels = body.indexOf("putStagingPixels(stagingAddress");
        assertTrue(guard >= 0, "copyToImage submits a pending deferred batch");
        assertTrue(staging > guard,
                "the submission precedes ensureStaging, whose cursor reset and possible buffer replacement"
                        + " would otherwise strand the slices the batch still reads");
        assertTrue(pixels > guard,
                "the submission precedes the pixel write at offset 0, which overwrites the ring from its start");
    }

    @Test
    void aRecreateSubmitsThePendingBatchBeforeItRetiresTheImageItNames() throws IOException {
        String source = textureSource();
        int entry = source.indexOf("private void recreateImageResources(int newWidth, int newHeight)");
        assertTrue(entry >= 0, "recreateImageResources is declared");
        int end = source.indexOf("private void destroyImageResources()", entry);
        assertTrue(end > entry, "destroyImageResources is declared after recreateImageResources");
        String body = source.substring(entry, end);
        int guard = body.indexOf(GUARD);
        int destroy = body.indexOf("destroyImageResources();");
        int create = body.indexOf("createImageResources(newWidth, newHeight);");
        assertTrue(guard >= 0, "recreateImageResources submits a pending deferred batch");
        assertTrue(destroy > guard,
                "the submission precedes the destroy, so the batch still lands on the image it was deferred"
                        + " against instead of being flushed onto its replacement");
        assertTrue(create > guard, "the submission precedes the replacement image's creation for the same reason");
    }

    @Test
    void aDeleteSubmitsTheOpenBatchBeforeItDestroysWhatTheBatchNames() throws IOException {
        String source = textureSource();
        int entry = source.indexOf("    public void delete() {");
        assertTrue(entry >= 0, "delete is declared");
        int end = source.indexOf("    private static int mipLevelsFor(", entry);
        assertTrue(end > entry, "mipLevelsFor is declared after delete");
        String body = source.substring(entry, end);
        int guard = body.indexOf("if (this.deferredCount > 0 || this.patchBatch != null) submitPatchBatch();");
        int staging = body.indexOf("destroyStaging();");
        int image = body.indexOf("destroyImageResources();");
        assertTrue(guard >= 0,
                "delete submits a pending deferred batch, including one already flushed into its command buffer");
        assertTrue(staging > guard,
                "the submission precedes destroyStaging, whose buffer the batch's copies still read");
        assertTrue(image > guard,
                "the submission precedes destroyImageResources, whose image the batch's copies still name");
    }

    @Test
    void aMirrorLevelReadSubmitsThePendingBatchBeforeItReusesTheStagingRing() throws IOException {
        String source = textureSource();
        int entry = source.indexOf("private java.nio.ByteBuffer readMirrorLevel(int level)");
        assertTrue(entry >= 0, "readMirrorLevel is declared");
        String body = source.substring(entry, Math.min(source.length(), entry + 3000));
        int guard = body.indexOf(GUARD);
        int staging = body.indexOf("ensureStaging(bytes);");
        assertTrue(guard >= 0, "readMirrorLevel submits a pending deferred batch");
        assertTrue(staging > guard,
                "the submission precedes ensureStaging, whose growth path destroys and reallocates the staging"
                        + " buffer the pending copies still read (R-125: the establishment readback flushed"
                        + " the pending poison cells from the replacement buffer and landed zeros over them)");
    }

    @Test
    void theMipLevelUploadKeepsTheSameOrder() throws IOException {
        String source = textureSource();
        int entry = source.indexOf("private void copyMipLevelToImage(");
        assertTrue(entry >= 0, "copyMipLevelToImage is declared");
        String body = source.substring(entry, Math.min(source.length(), entry + 6000));
        int guard = body.indexOf(GUARD);
        int staging = body.indexOf("ensureStaging(bytes);");
        assertTrue(guard >= 0, "copyMipLevelToImage submits a pending deferred batch");
        assertTrue(staging > guard, "the mip-level entry keeps the submit-before-staging order");
    }

    @Test
    void mipLevelsForCountsTheFullChainForTheReplacementExtent() throws Exception {
        var method = VulkanGlTexture.class.getDeclaredMethod(
                "mipLevelsFor", int.class, int.class);
        method.setAccessible(true);
        // Every power-of-two boundary: a 2^k extent has k+1 levels, one pixel
        // below it has k, and the smaller dimension never shortens the chain.
        for (int k = 0; k <= 15; k++) {
            int extent = 1 << k;
            assertEquals(k + 1, method.invoke(null, extent, 1),
                    extent + "x1 must carry " + (k + 1) + " levels");
            assertEquals(k + 1, method.invoke(null, 1, extent),
                    "the chain follows the larger dimension");
            if (k > 0) {
                assertEquals(k, method.invoke(null, extent - 1, extent - 1),
                        (extent - 1) + " stops one level short of " + extent);
            }
        }
        assertEquals(1, method.invoke(null, 1, 1), "a single pixel has no chain");
        assertEquals(11, method.invoke(null, 1920, 1080),
                "a 1080p extent chains down from 1920 (2^10 <= 1920 < 2^11)");
        // The audit-#347 bound: huge extents degrade to the cap, never to a hang.
        assertEquals(31, method.invoke(null, Integer.MAX_VALUE, Integer.MAX_VALUE),
                "the largest int extent is below 2^31, so the chain stops at 31");
        assertEquals(31, method.invoke(null, 1 << 30, 1));
    }

    private static String textureSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java"));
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
