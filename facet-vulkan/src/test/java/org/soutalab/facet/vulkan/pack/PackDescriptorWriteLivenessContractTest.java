package org.soutalab.facet.vulkan.pack;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.pack.PackDescriptorManager.Write;

/**
 * The freed-image guard at the pack descriptor write seat (rewrite-regression audit,
 * pre-0.2 extension, row X8).
 * <p>
 * The pack executor resolves descriptor writes from sources that are live by construction
 * - its own attachments, its own custom and fallback textures, its sampler cache, and
 * window-draw textures the Lane 2 seat zero-checks - but {@code writeSet} itself accepted
 * whatever handles it was handed, so the pack side of the census had no liveness check at
 * the seat where the handles reach a descriptor. A zero view written there names a
 * destroyed image at the draw, which is the device-lost shape of the original rc.4 defect.
 * The behavioural half pins the predicate kind by kind; the source half pins that
 * {@code writeSet} consults it before issuing the update, because the issuing half needs
 * a live device and belongs to the confirmation leg (structural seat:
 * that shape is the contract there, per AGENTS.md).
 */
class PackDescriptorWriteLivenessContractTest {

    private static final String MANAGER_SOURCE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackDescriptorManager.java";

    @Test
    void combinedImageNeedsBothViewAndSampler() {
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.combinedImage(0, 111L, 222L)));
        assertFalse(PackDescriptorManager.imageWriteIsLive(Write.combinedImage(0, 0L, 222L)),
                "a released view must be refused");
        assertFalse(PackDescriptorManager.imageWriteIsLive(Write.combinedImage(0, 111L, 0L)),
                "a combined write without a sampler names no sampler at the draw");
    }

    @Test
    void sampledAndStorageImagesNeedOnlyTheView() {
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.sampledImage(1, 111L)));
        assertFalse(PackDescriptorManager.imageWriteIsLive(Write.sampledImage(1, 0L)));
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.storageImage(2, 111L)));
        assertFalse(PackDescriptorManager.imageWriteIsLive(Write.storageImage(2, 0L)));
    }

    @Test
    void samplerOnlyNeedsTheSampler() {
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.samplerOnly(3, 222L)));
        assertFalse(PackDescriptorManager.imageWriteIsLive(Write.samplerOnly(3, 0L)));
    }

    @Test
    void bufferWritesAreNotThePredicatesConcern() {
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.uniformBuffer(0, 111L, 0L, 64L)));
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.storageBuffer(1, 111L, 0L, 64L)));
    }

    @Test
    void predicateBoundariesAreExact() {
        assertFalse(PackDescriptorManager.imageWriteIsLive(Write.combinedImage(0, 0L, 0L)));
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.combinedImage(0, 1L, 1L)),
                "any non-zero handle pair is live; zero is the destroyed sentinel");
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.uniformBuffer(0, 0L, 0L, 0L)),
                "buffer writes bypass the image predicate even with zero handles");
        assertTrue(PackDescriptorManager.imageWriteIsLive(Write.storageBuffer(1, 0L, 0L, 0L)));
    }

    @Test
    void writeSetConsultsThePredicateBeforeIssuing() throws IOException {
        String body = methodBody(managerSource(),
                "void writeSet(long set, List<Write> writes)", "public void close()");
        int gate = body.indexOf("imageWriteIsLive(write)");
        assertTrue(gate >= 0, "writeSet gates every image write on the liveness predicate");
        int refusal = body.indexOf("throw new IllegalStateException", gate);
        assertTrue(refusal > gate, "a dead write is refused by name at the seat");
        int issue = body.indexOf("vkUpdateDescriptorSets", gate);
        assertTrue(issue > refusal, "the update is issued only after the gate");
    }

    // ------------------------------------------------------------ source access

    private static String managerSource() throws IOException {
        return Files.readString(findRepoFile(MANAGER_SOURCE));
    }

    private static String methodBody(String source, String declaration, String nextMember) {
        int start = source.indexOf(declaration);
        assertTrue(start >= 0, "declaration present: " + declaration);
        int end = source.indexOf(nextMember, start);
        assertTrue(end > start, "next member present after " + declaration + ": " + nextMember);
        return source.substring(start, end);
    }

    private static Path findRepoFile(String relative) throws IOException {
        Path path = Paths.get(relative);
        for (int i = 0; i < 6 && !Files.exists(path); i++) {
            path = Paths.get("..").resolve(path);
        }
        if (!Files.exists(path)) {
            throw new IOException("repo file not found from the working directory: " + relative);
        }
        return path;
    }
}
