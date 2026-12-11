package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.WorldPassEndFailures;
import org.soutalab.facet.vulkan.TestInstances;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Wave 4 verify exposure slice's contract (smoke pack section 4): the
 * four readings a pack leg consumes - the forge seat's swallowed
 * world-pass-end failures, the centre-depth supply seat's current value and
 * real upload count, and the last settled capture's shadow block-entity pair -
 * print on the FACET_VERIFY line, fed from the seats the pack names. Exposure
 * only: no reading here may steer the supply or the capture.
 *
 * <p>Structural seats: the settle-seat snapshot and diagnostics print-order
 * pins read source text because both need a live frame/session to execute;
 * that shape is the contract there. The supply seat is executed directly.
 */
class PackVerifyExposureContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    @Test
    void verifySummaryCarriesTheWave4ExposureReadings() {
        String summary = ShaderPackRuntime.verifySummary();
        assertTrue(summary.contains(" worldPassEndFailures=" + WorldPassEndFailures.count()),
                "the pack fragment prints the registry count: " + summary);
        assertTrue(summary.contains(
                        " packCenterDepthSmooth=" + PackTextures.centerDepthSmoothValue()),
                "the pack fragment prints the supplied centre-depth value: " + summary);
        assertTrue(summary.contains(
                        " packCenterDepthUploads=" + PackTextures.centerDepthSmoothUploads()),
                "the pack fragment prints the real upload count: " + summary);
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
    void centreDepthSupplySeatMirrorsTheValueWithZeroTextureUploads() throws Exception {
        float before = PackTextures.centerDepthSmoothValue();
        try {
            PackTextures textures = TestInstances.allocate(PackTextures.class);
            textures.setCenterDepthSmooth(0.25f);
            assertEquals(0.25f, PackTextures.centerDepthSmoothValue(),
                    "the supply seat mirrors the frame state's value for the summary");
            assertTrue(ShaderPackRuntime.verifySummary().contains(" packCenterDepthSmooth=0.25"),
                    "the summary prints the supplied value");
        } finally {
            TestInstances.allocate(PackTextures.class).setCenterDepthSmooth(before);
        }
        assertEquals(0L, PackTextures.centerDepthSmoothUploads(),
                "P1-3 reads centerDepthSmooth from the std140 UBO directly (0 texture uploads)");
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
