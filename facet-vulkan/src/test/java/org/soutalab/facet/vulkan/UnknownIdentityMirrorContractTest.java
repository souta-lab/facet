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
 * The unknown-identity mirror fallback (AUDIT440 remainder; DS census Q1 row 36): a sampled
 * name that the stub's attachment table records as a framebuffer's colour attachment, but that
 * has no identity record and nothing published, used to be sampled from its own mirror with no
 * counter and no name - the mirror holds the allocation's content, not what the framebuffer's
 * draws produced. The fix is a counted fallback, not a refusal: a name sampled before its
 * framebuffer was ever bound has the mirror as its true content, so the batch must still draw.
 * <ul>
 *   <li>The pure decision {@link Lane2ImmediateRecorder#facet$unknownIdentityMirror} is pinned
 *   over its truth table: it holds only when all three facts line up, and in particular an
 *   ordinary texture (no attachment record) is NOT a fallback - its mirror is its content.</li>
 *   <li>The wiring is pinned at both gates the remainder named: the prepare gate admits the
 *   name to the publication block (where the raw-framebuffer adoption gets its chance), and
 *   the group-open gate counts the residue through the note method; the tally rides both
 *   verification lines beside {@code prepareDescriptorFailures}.</li>
 * </ul>
 * Whether a real modpack run exercises the residue is a leg question; this test pins only the
 * decision and the wiring. The decision is executed over its full truth table below; the
 * wiring pins are shape contracts - both gates are device-bound draw seats, so where the
 * decision is consulted cannot be observed headless and the seats' shape itself is the
 * contract (AGENTS.md).
 */
class UnknownIdentityMirrorContractTest {

    private static final String ROOT = "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";
    private static final String RECORDER = ROOT + "Lane2ImmediateRecorder.java";
    private static final String DIAGNOSTICS = ROOT + "BackendDiagnostics.java";

    @Test
    void decisionHoldsForAnUnpublishedAttachmentWithNoIdentity() {
        assertTrue(Lane2ImmediateRecorder.facet$unknownIdentityMirror(0L, Long.MIN_VALUE, 7),
                "nothing published, no identity record, and the name is a recorded colour"
                        + " attachment: the mirror fallback condition");
    }

    @Test
    void decisionFailsWhenTheNameIsPublished() {
        assertFalse(Lane2ImmediateRecorder.facet$unknownIdentityMirror(0x1234L, Long.MIN_VALUE, 7),
                "a published name samples the published image, never the mirror");
    }

    @Test
    void decisionFailsWhenAnIdentityRecordAnswers() {
        assertFalse(Lane2ImmediateRecorder.facet$unknownIdentityMirror(0L, 42L, 7),
                "a known identity is the publication gate's own case, not the unknown residue");
    }

    @Test
    void decisionFailsForAnOrdinaryTexture() {
        assertFalse(Lane2ImmediateRecorder.facet$unknownIdentityMirror(0L, Long.MIN_VALUE, 0),
                "no attachment record: an ordinary texture, whose mirror IS its content");
    }

    @Test
    void decisionTruthTableIsExactlyTheThreeFacts() {
        long[] published = {0L, 1L, -1L, 0x1234L};
        long[] identity = {Long.MIN_VALUE, 0L, 42L, -7L};
        int[] attachment = {0, 1, 7, -3};
        for (long pub : published) {
            for (long id : identity) {
                for (int att : attachment) {
                    boolean expected = pub == 0L && id == Long.MIN_VALUE && att != 0;
                    assertEquals(expected,
                            Lane2ImmediateRecorder.facet$unknownIdentityMirror(pub, id, att),
                            "published=" + pub + " identity=" + id + " attachment=" + att);
                }
            }
        }
    }

    @Test
    void prepareGateAdmitsTheUnknownIdentityAttachmentToThePublicationBlock() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("unknownIdentityAttachment || staleFramePublication"),
                "the prepare gate's publication block must be entered for the unknown-identity"
                        + " attachment, so the adoption inside it gets its chance");
        assertTrue(recorder.contains("facet$unknownIdentityMirror(publishedImage,"),
                "the prepare gate must derive the term from the pure decision");
    }

    @Test
    void groupOpenGateCountsTheResidueAndTheTallyRidesTheVerificationLines() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains(
                        "facet$noteUnknownIdentityMirrorFallback(boundTexture, \"group-open\")"),
                "the group-open gate must count the residue the adoption could not record");
        assertTrue(recorder.contains(
                        "unknownIdentityMirrorFallbacks=\" + this.unknownIdentityMirrorFallbacks"),
                "the recorder's verification line must carry the tally");
        assertTrue(read(DIAGNOSTICS).contains(
                        "unknownIdentityMirrorFallbacks=\" + funnel.unknownIdentityMirrorFallbacks"),
                "the backend verification line must carry the tally");
    }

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
}
