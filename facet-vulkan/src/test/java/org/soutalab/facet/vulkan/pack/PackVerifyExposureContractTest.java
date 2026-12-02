package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.WorldPassEndFailures;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Wave 4 verify exposure slice's contract (smoke pack section 4): the
 * readings a pack leg consumes - the forge seat's swallowed
 * world-pass-end failures, the centre-depth publication seat's current
 * value, and the last settled capture's shadow block-entity pair -
 * print on the FACET_VERIFY line, fed from the seats the pack names. Exposure
 * only: no reading here may steer the supply or the capture.
 */
class PackVerifyExposureContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    @Test
    void verifySummaryCarriesTheWave4ExposureReadings() {
        String summary = ShaderPackRuntime.verifySummary();
        assertTrue(summary.contains(" worldPassEndFailures=" + WorldPassEndFailures.count()),
                "the pack fragment prints the registry count: " + summary);
        assertTrue(summary.contains(
                        " packCenterDepthSmooth=" + PackCenterDepthSampler.lastPublishedValue()),
                "the pack fragment prints the published centre-depth value: " + summary);
        assertFalse(summary.contains("packCenterDepthUploads="),
                "the abolished texture upload has no count to print (audit P1-3): " + summary);
    }

    @Test
    void notedWorldPassEndFailureMovesTheSummaryReading() {
        long before = WorldPassEndFailures.count();
        WorldPassEndFailures.note();
        assertTrue(ShaderPackRuntime.verifySummary()
                        .contains(" worldPassEndFailures=" + (before + 1)),
                "a noted failure is the summary's next reading");
    }

    @Test
    void centreDepthPublicationSeatMirrorsTheValue() throws IOException {
        String sampler = source("org/soutalab/facet/vulkan/pack/PackCenterDepthSampler.java");
        int publish = sampler.indexOf("static void applySample(");
        int next = sampler.indexOf("public void close()", publish);
        assertTrue(publish >= 0 && next > publish, "publication seat not found");
        assertTrue(sampler.substring(publish, next).contains(
                        "lastPublishedValue = state.centerDepthSmooth;"),
                "the publication seat mirrors the frame state's value for the summary");

        String textures = source("org/soutalab/facet/vulkan/pack/PackTextures.java");
        assertFalse(textures.contains("setCenterDepthSmooth"),
                "the texture supply seat is abolished (audit P1-3)");
        assertFalse(textures.contains("recordCenterDepthUpload"),
                "the texture upload seat is abolished (audit P1-3)");
    }

    @Test
    void shadowBlockEntityPairIsSnapshottedAtTheSettleSeat() throws IOException {
        String coordinator = source("org/soutalab/facet/vulkan/FrameCoordinator.java");
        int settle = coordinator.indexOf("public void settleCapture(");
        int accessors = coordinator.indexOf("long lane2CapturesOpened()");
        assertTrue(settle >= 0 && accessors > settle, "settle seat not found");
        String body = coordinator.substring(settle, accessors);
        int ledger = body.indexOf("this.lastCaptureCounters = session.ledger().counters();");
        int gathered = body.indexOf(
                "this.lastCaptureShadowBeGathered = session.shadowGatheredBlockEntities();");
        int drawn = body.indexOf(
                "this.lastCaptureShadowBeDrawn = session.shadowBlockEntityCastersDrawn();");
        assertTrue(ledger >= 0 && gathered > ledger && drawn > ledger,
                "the pair is snapshotted at the settle seat, beside the ledger counters");
    }

    @Test
    void shadowBlockEntityPairPrintsBesideLane2LastCapture() throws IOException {
        String diagnostics = source("org/soutalab/facet/vulkan/BackendDiagnostics.java");
        int capture = diagnostics.indexOf("\" lane2LastCapture=\"");
        int gathered = diagnostics.indexOf("\" shadowBeGathered=\"");
        int drawn = diagnostics.indexOf("\" shadowBeDrawn=\"");
        assertTrue(capture >= 0 && gathered > capture && drawn > gathered,
                "the pair prints immediately after lane2LastCapture, gathered before drawn");
        assertTrue(diagnostics.contains("frame.lastCaptureShadowBeGathered()")
                        && diagnostics.contains("frame.lastCaptureShadowBeDrawn()"),
                "the printed pair is the frame's last-settled snapshot");
    }
}
