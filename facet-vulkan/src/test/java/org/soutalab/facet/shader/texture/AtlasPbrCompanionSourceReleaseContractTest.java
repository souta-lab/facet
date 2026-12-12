package org.soutalab.facet.shader.texture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.features.PackCompilerCapabilities;
import org.soutalab.facet.shader.shaderpack.StringPair;
import org.soutalab.facet.vulkan.LightmapIdSource;

/**
 * The F-A contract (R-354 follow-up, NEON-UNRESOLVED-C section 1.1): the companion
 * offer's upload payload is one-shot staging whose life ends at the first GPU upload,
 * while its supply metadata lives until the next stitch. Before this fix the source
 * held the composed pyramids (up to a few hundred megabytes) for the process lifetime
 * because {@code hasNormals()} / {@code hasSpecular()} were derived from the payload's
 * presence, so clearing the payload would have falsified the supply for three other
 * consumers. These tests pin the separated lifetimes: release on success, retirement
 * on failure, generation-keyed atomicity, and the compiler macros that must survive
 * a release.
 * Structural seat (per AGENTS.md): the CopyReadSide wiring pin stays a source-shape
 * assertion because the establishment seat is device-bound; the source's own
 * lifetimes are executed directly.
 */
class AtlasPbrCompanionSourceReleaseContractTest {

    private static final byte[][] NORMALS = {new byte[16], new byte[4]};
    private static final byte[][] SPECULAR = {new byte[16]};

    @AfterEach
    void resetSupply() {
        AtlasPbrCompanionSource.clear();
        LightmapIdSource.installAtlasId(() -> -1);
    }

    private static AtlasPbrCompanionSource.Companions offerBothKinds() {
        AtlasPbrCompanionSource.offer(4242, 64, 64, NORMALS, 3, SPECULAR, 2);
        return AtlasPbrCompanionSource.current();
    }

    @Test
    void successfulUploadReleasesPayloadsAndKeepsTheSupplyMetadata() {
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();
        String summaryBefore = AtlasPbrCompanionSource.supplySummary();

        assertTrue(AtlasPbrCompanionSource.releasePayloads(offer.generation()),
                "the first release of the uploaded generation lands");

        AtlasPbrCompanionSource.Companions after = AtlasPbrCompanionSource.current();
        assertNotNull(after, "release replaces the offer with its metadata form, never clears it");
        assertNull(after.normalsLevels(), "the normals pyramid is released");
        assertNull(after.specularLevels(), "the specular pyramid is released");
        assertTrue(after.payloadConsumed(), "the offer records its payload as consumed");
        assertTrue(after.hasNormals(), "the supply fact survives the release");
        assertTrue(after.hasSpecular(), "the supply fact survives the release");
        assertEquals(3, after.normalsSprites());
        assertEquals(2, after.specularSprites());
        assertEquals(offer.atlasTextureId(), after.atlasTextureId());
        assertEquals(offer.width(), after.width());
        assertEquals(offer.height(), after.height());
        assertEquals(offer.generation(), after.generation(),
                "the generation is unchanged, so the establishment cadence stays a no-op");
        assertEquals(summaryBefore, AtlasPbrCompanionSource.supplySummary(),
                "the verify summary reads the same supply before and after the release");
    }

    @Test
    void releasedOfferStaysCurrentSoTheCadenceCannotDropLiveCompanions() {
        // The trap the naive clear() falls into: CopyReadSide's refresh reads
        // current() on its 400-frame cadence and drops the live GPU companions
        // when the offer reads as absent. The release must therefore keep a
        // paired, same-generation offer in place.
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();
        AtlasPbrCompanionSource.releasePayloads(offer.generation());

        AtlasPbrCompanionSource.Companions after = AtlasPbrCompanionSource.current();
        assertNotNull(after, "a released offer is still the current offer");
        assertEquals(4242, after.atlasTextureId(), "the pairing key survives");
        assertEquals(64, after.width(), "the pairing extent survives");
        assertEquals(64, after.height(), "the pairing extent survives");
        assertEquals(offer.generation(), after.generation(),
                "the generation seat sees the same generation and returns early");
    }

    @Test
    void packCompilerMacrosSurviveThePayloadRelease() {
        LightmapIdSource.installAtlasId(() -> 4242);
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();
        AtlasPbrCompanionSource.releasePayloads(offer.generation());

        List<StringPair> defines = FacetPackCompiler.defaultEnvironmentDefines(
                PackCompilerCapabilities.DEFAULT_VULKAN_13);
        assertTrue(defines.stream().anyMatch(p -> p.getKey().equals("MC_NORMAL_MAP")),
                "normals stay defined after the payload release: the GPU textures hold the supply");
        assertTrue(defines.stream().anyMatch(p -> p.getKey().equals("MC_SPECULAR_MAP")),
                "specular stays defined after the payload release");
    }

    @Test
    void releaseOfAnOlderGenerationLeavesTheNewerOfferUntouched() {
        AtlasPbrCompanionSource.Companions first = offerBothKinds();
        AtlasPbrCompanionSource.offer(4242, 64, 64, NORMALS, 5, null, 0);
        AtlasPbrCompanionSource.Companions second = AtlasPbrCompanionSource.current();

        assertFalse(AtlasPbrCompanionSource.releasePayloads(first.generation()),
                "a stale generation releases nothing");

        AtlasPbrCompanionSource.Companions after = AtlasPbrCompanionSource.current();
        assertEquals(second.generation(), after.generation(), "the newer offer is still current");
        assertNotNull(after.normalsLevels(), "the newer offer's payload is intact");
        assertFalse(after.payloadConsumed(), "the newer offer's payload is still live");
        assertEquals(5, after.normalsSprites());
    }

    @Test
    void failedUploadRetiresThePayloadAndTheSupplyFacts() {
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();

        assertTrue(AtlasPbrCompanionSource.retireFailedOffer(offer.generation()),
                "the retirement of the failed generation lands");

        AtlasPbrCompanionSource.Companions after = AtlasPbrCompanionSource.current();
        assertNotNull(after, "retirement replaces the offer, never clears it");
        assertNull(after.normalsLevels(), "an unuploadable pyramid is not kept for retries");
        assertNull(after.specularLevels(), "an unuploadable pyramid is not kept for retries");
        assertTrue(after.payloadConsumed(), "the retired offer's payload is consumed");
        assertFalse(after.hasNormals(),
                "no GPU texture holds the companions, so the supply fact falls");
        assertFalse(after.hasSpecular(),
                "no GPU texture holds the companions, so the supply fact falls");
        String summary = AtlasPbrCompanionSource.supplySummary();
        assertTrue(summary.contains("normals=none") && summary.contains("specular=none"),
                "the verify summary reports the retired supply honestly: " + summary);
    }

    @Test
    void doubleReleaseIsIdempotentAndReleaseAfterRetireCannotResurrectTheSupply() {
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();
        assertTrue(AtlasPbrCompanionSource.releasePayloads(offer.generation()));
        assertFalse(AtlasPbrCompanionSource.releasePayloads(offer.generation()),
                "a second release of a consumed payload is a no-op");
        assertTrue(AtlasPbrCompanionSource.current().hasNormals(),
                "the no-op release leaves the supply facts untouched");

        AtlasPbrCompanionSource.Companions second = offerBothKinds();
        assertTrue(AtlasPbrCompanionSource.retireFailedOffer(second.generation()));
        assertFalse(AtlasPbrCompanionSource.releasePayloads(second.generation()),
                "a release arriving after the retirement changes nothing");
        assertFalse(AtlasPbrCompanionSource.current().hasNormals(),
                "the retired supply is not resurrected by the late release");
    }

    @Test
    void retireOfAnUnknownGenerationIsANoOp() {
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();

        assertFalse(AtlasPbrCompanionSource.retireFailedOffer(offer.generation() + 999),
                "a generation that is not current retires nothing");

        AtlasPbrCompanionSource.Companions after = AtlasPbrCompanionSource.current();
        assertNotNull(after.normalsLevels(), "the live payload is untouched");
        assertTrue(after.hasNormals(), "the live supply is untouched");
        assertFalse(after.payloadConsumed(), "the live payload is still live");
    }

    @Test
    void emptyOfferReleasesWithoutInventingSupply() {
        AtlasPbrCompanionSource.offer(4242, 64, 64, null, 0, null, 0);
        AtlasPbrCompanionSource.Companions offer = AtlasPbrCompanionSource.current();
        assertFalse(offer.hasNormals(), "an empty offer carries no supply");
        assertFalse(offer.hasSpecular(), "an empty offer carries no supply");

        assertTrue(AtlasPbrCompanionSource.releasePayloads(offer.generation()),
                "releasing an empty offer still records the consumption");

        AtlasPbrCompanionSource.Companions after = AtlasPbrCompanionSource.current();
        assertNull(after.normalsLevels());
        assertNull(after.specularLevels());
        assertFalse(after.hasNormals(), "the release invents no supply");
        assertFalse(after.hasSpecular(), "the release invents no supply");
        assertTrue(after.payloadConsumed());
    }

    @Test
    void copyReadSideReleasesAtTheGenerationSeatAndRetiresOnFailure() throws IOException {
        // The wiring half of the contract: the release call sits after the
        // generation seat inside the establishment method (the upload has
        // completed and the adapter owns the textures there), and the retire
        // call sits in the failure path beside the companion drop.
        String readSide = readRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java");
        int methodStart = readSide.indexOf("private void refreshAtlasPbrCompanions");
        int methodEnd = readSide.indexOf("private VulkanGlTexture uploadAtlasCompanion", methodStart);
        assertTrue(methodStart >= 0 && methodEnd > methodStart,
                "the establishment method is found");
        String method = readSide.substring(methodStart, methodEnd);

        int generationSeat = method.indexOf("seatOwner.atlasPbrGeneration = offer.generation();");
        int releaseSeat = method.indexOf("AtlasPbrCompanionSource.releasePayloads(offer.generation())");
        assertTrue(generationSeat >= 0, "the generation seat exists");
        assertTrue(releaseSeat > generationSeat,
                "the payload release sits after the generation seat, on the success path");
        int retireSeat = method.indexOf("AtlasPbrCompanionSource.retireFailedOffer(offer.generation())");
        assertTrue(retireSeat > generationSeat,
                "the retire call sits in the failure path after the success seat");
    }

    /** The repo-root-relative read the other source-pinning contract tests use. */
    private static String readRepoFile(String relative) throws IOException {
        Path path = Path.of(relative);
        for (int i = 0; i < 6 && !Files.exists(path); i++) {
            path = Path.of("..").resolve(path);
        }
        if (!Files.exists(path)) {
            throw new IOException("repo file not found from the working directory: " + relative);
        }
        return Files.readString(path);
    }

    // ---- Execution strengthening (#451): generations, clearing, deferred composition.

    @Test
    void generationsIncreaseAndOffersCountEachPublication() {
        long offersBefore = AtlasPbrCompanionSource.offers();
        AtlasPbrCompanionSource.Companions first = offerBothKinds();
        AtlasPbrCompanionSource.Companions second = offerBothKinds();
        assertTrue(second.generation() > first.generation(),
                "every stitch is a new generation, even with identical content");
        assertEquals(offersBefore + 2, AtlasPbrCompanionSource.offers());
    }

    @Test
    void clearDropsTheSupplyAndLaterReleasesAreNoOps() {
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();
        AtlasPbrCompanionSource.clear();
        assertNull(AtlasPbrCompanionSource.current());
        assertEquals("none", AtlasPbrCompanionSource.supplySummary());
        assertFalse(AtlasPbrCompanionSource.releasePayloads(offer.generation()));
        assertFalse(AtlasPbrCompanionSource.retireFailedOffer(offer.generation()));
    }

    @Test
    void aNormalsOnlyOfferSuppliesOnlyNormals() {
        AtlasPbrCompanionSource.offer(4242, 64, 64, NORMALS, 3, null, 0);
        AtlasPbrCompanionSource.Companions offer = AtlasPbrCompanionSource.current();
        assertTrue(offer.hasNormals());
        assertFalse(offer.hasSpecular());
        String summary = AtlasPbrCompanionSource.supplySummary();
        assertTrue(summary.contains("atlas=4242"), summary);
        assertTrue(summary.contains("normals=3sprites"), summary);
        assertTrue(summary.contains("specular=none"), summary);
        assertTrue(AtlasPbrCompanionSource.releasePayloads(offer.generation()));
        assertTrue(AtlasPbrCompanionSource.current().hasNormals(),
                "the normals supply survives its payload release");
        assertFalse(AtlasPbrCompanionSource.current().hasSpecular());
    }

    @Test
    void retireAfterSuccessfulReleaseCannotDropTheSupply() {
        AtlasPbrCompanionSource.Companions offer = offerBothKinds();
        assertTrue(AtlasPbrCompanionSource.releasePayloads(offer.generation()));
        assertFalse(AtlasPbrCompanionSource.retireFailedOffer(offer.generation()),
                "a late failure record cannot falsify a supply that did upload");
        assertTrue(AtlasPbrCompanionSource.current().hasNormals());
        assertTrue(AtlasPbrCompanionSource.current().hasSpecular());
    }

    @Test
    void deferredComposerRunsOnceAndClears() {
        int[] runs = {0};
        AtlasPbrCompanionSource.registerDeferredComposer(() -> runs[0]++);
        assertTrue(AtlasPbrCompanionSource.hasDeferredComposer());
        AtlasPbrCompanionSource.materializeIfDeferred();
        assertEquals(1, runs[0]);
        assertFalse(AtlasPbrCompanionSource.hasDeferredComposer());
        AtlasPbrCompanionSource.materializeIfDeferred();
        assertEquals(1, runs[0], "materialising with nothing pending is a no-op");
    }

    @Test
    void aFreshOfferOrClearCancelsTheDeferredComposer() {
        int[] runs = {0};
        AtlasPbrCompanionSource.registerDeferredComposer(() -> runs[0]++);
        offerBothKinds();
        assertFalse(AtlasPbrCompanionSource.hasDeferredComposer(),
                "publishing an offer supersedes the deferred composition");
        AtlasPbrCompanionSource.registerDeferredComposer(() -> runs[0]++);
        AtlasPbrCompanionSource.clear();
        assertFalse(AtlasPbrCompanionSource.hasDeferredComposer());
        AtlasPbrCompanionSource.materializeIfDeferred();
        assertEquals(0, runs[0], "neither cancelled composer ever ran");
    }

    @Test
    void registeringASecondDeferredComposerReplacesTheFirst() {
        int[] first = {0};
        int[] second = {0};
        AtlasPbrCompanionSource.registerDeferredComposer(() -> first[0]++);
        AtlasPbrCompanionSource.registerDeferredComposer(() -> second[0]++);
        AtlasPbrCompanionSource.materializeIfDeferred();
        assertEquals(0, first[0], "only the latest stitch's composer is pending");
        assertEquals(1, second[0]);
    }
}
