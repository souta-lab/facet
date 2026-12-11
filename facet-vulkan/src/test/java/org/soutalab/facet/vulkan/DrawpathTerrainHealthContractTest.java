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
 * Contracts for the drawpath audit's terrain/pack health wiring (DP-04, DP-05,
 * DP-36): the quantities a leg must gate on - executor disablement, head-of-line
 * blockage, slab capacity skips, latched pipeline failures, atlas backoffs, pack
 * terrain refusals and skipped regions - are counted at their seats and carried
 * into {@code FACET_VERIFY}. The seats live inside device-bound methods (a
 * frame recording, an atlas re-supply, a pipeline creation), so the wiring is
 * pinned by source contracts in the shape {@code FallbackWiringContractTest}
 * established.
 * <p>
 * Execution half: the health quantities' carriers are driven directly below
 * (the diagnostics record that keeps a failure line readable, its bounded
 * retention, and the offer-funnel census summary the verification line
 * carries). The source pin is the structural remainder per AGENTS.md: the
 * atlas failure seat itself needs a live device/atlas to reach.
 */
class DrawpathTerrainHealthContractTest {

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String DIAGNOSTICS =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java";
    private static final String ENGINE_A =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainEngineA.java";
    private static final String HOST =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainEngineAHost.java";
    private static final String RENDERER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainRenderer.java";
    private static final String COPY_READ_SIDE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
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

    private static int count(String text, String needle) {
        int found = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            found++;
            from += needle.length();
        }
        return found;
    }





    @Test
    void aRecordedHealthFailureStaysReadableAndIsPrintedOnce() {
        BackendDiagnostics diagnostics = new BackendDiagnostics();
        diagnostics.record("block atlas upload failed: probe");
        diagnostics.record("block atlas upload failed: probe");
        diagnostics.record("pack terrain refused: probe");
        assertEquals(3, diagnostics.lines().size(),
                "every recorded failure stays in the snapshot lines a leg reads");
        assertEquals(2, diagnostics.printedRecords.size(),
                "the printed record dedupes repeats so a per-frame failure cannot flood the log");
        assertTrue(diagnostics.lines().contains("block atlas upload failed: probe"));
    }

    @Test
    void diagnosticRetentionIsBoundedWithoutDroppingTheNewest() {
        BackendDiagnostics diagnostics = new BackendDiagnostics();
        for (int i = 0; i < 8200; i++) {
            diagnostics.addLine("line-" + i);
        }
        assertEquals(8192, diagnostics.lines().size(),
                "retention is capped so a run that never asks for diagnostics cannot grow without bound");
        assertEquals("line-8199", diagnostics.lines().get(diagnostics.lines().size() - 1),
                "the newest health line is the one retained");
        assertFalse(diagnostics.lines().contains("line-0"),
                "the oldest lines are the ones dropped");
    }

    @Test
    void offerFunnelDeathsAreCountedPerSeatAndSummarised() {
        long swallowed = OfferFunnelCensus.swallowed();
        long noData = OfferFunnelCensus.noData();
        long noAddress = OfferFunnelCensus.noAddress();
        OfferFunnelCensus.noteSwallowed();
        OfferFunnelCensus.noteSwallowed();
        OfferFunnelCensus.noteNoData();
        OfferFunnelCensus.noteNoAddress();
        assertEquals(swallowed + 2, OfferFunnelCensus.swallowed());
        assertEquals(noData + 1, OfferFunnelCensus.noData());
        assertEquals(noAddress + 1, OfferFunnelCensus.noAddress());
        assertEquals("swallowed=" + (swallowed + 2) + " noData=" + (noData + 1)
                        + " noAddress=" + (noAddress + 1),
                OfferFunnelCensus.summary(),
                "the verification line carries each pre-backend death seat separately");
    }

    @Test
    void atlasBackoffEntriesAreCountedAtTheFailureSeat() throws IOException {
        String copy = read(COPY_READ_SIDE);
        assertEquals(1, count(copy, "funnel.atlasRefreshFailures++"),
                "exactly one seat counts atlas backoff entries");
        int failed = copy.indexOf("block atlas upload failed");
        int counted = copy.indexOf("funnel.atlasRefreshFailures++");
        int backoff = copy.indexOf("funnel.atlasRefreshCountdown = 400", counted);
        assertTrue(failed >= 0 && counted > failed && backoff > counted,
                "the count sits in the failure catch, beside the backoff it names");
    }


}
