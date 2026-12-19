package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The #1822 scratch contract for the deferred chain-pair clear colour.
 * <p>
 * The deferred arm of the pair-clear routing in
 * {@code Lane2ImmediateRecorder.recordImmediateOnlyPass} resolved the pair's
 * deferred clear colour through the copying getter
 * {@code chainPairDeferredClearColour}, paying one {@code float[4]} clone on
 * every deferred chain-pair clear. Its only use is the pair-clear audit line,
 * which reads the four components synchronously right after the routing and
 * retains nothing, so the arm now refills the recorder's existing
 * {@code pairClearColourScratch} through
 * {@code chainPairDeferredClearColourInto}.
 * <p>
 * The execution tests drive the production copy the into-form performs
 * ({@code GllessFrameTarget.facet$copyClearColourInto}) and judge by the
 * returned array: the caller's instance comes back, and every component is
 * overwritten. One assertion is a source pin, and says so per AGENTS.md:
 * which form the routing arm calls is a wiring shape no device-free execution
 * can observe (the window record itself is device-bound), so the shape itself
 * is the contract there. The pin is scoped to the deferred arm's lines.
 */
class DeferredClearColourScratchContractTest {

    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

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
        return direct;
    }

    @Test
    void theCopyReturnsTheCallersArrayWithEveryComponentOverwritten() {
        float[] source = {0.25f, 0.5f, 0.75f, 1.0f};
        float[] out = {9.0f, 8.0f, 7.0f, 6.0f};
        float[] filled = GllessFrameTarget.facet$copyClearColourInto(source, out);
        assertSame(out, filled);
        assertArrayEquals(new float[] {0.25f, 0.5f, 0.75f, 1.0f}, filled);
    }

    @Test
    void aSecondRefillLeavesNoComponentOfTheFirstBehind() {
        float[] out = new float[4];
        GllessFrameTarget.facet$copyClearColourInto(new float[] {1.0f, 1.0f, 1.0f, 1.0f}, out);
        float[] refilled = GllessFrameTarget.facet$copyClearColourInto(new float[] {0.0f, 0.0f, 0.0f, 0.0f}, out);
        assertSame(out, refilled);
        assertArrayEquals(new float[4], refilled);
    }

    @Test
    void theDeferredArmReadsThroughTheIntoForm() throws IOException {
        String recorder = read(RECORDER);
        int at = recorder.indexOf("pairClearAuditRoute = \"deferred\";");
        assertTrue(at >= 0, "the deferred pair-clear arm must be found");
        String arm = recorder.substring(at, at + 600);
        assertTrue(arm.contains("chainPairDeferredClearColourInto("),
                "the deferred arm must resolve through the into-form");
        assertTrue(arm.contains("pairClearColourScratch"),
                "the deferred arm must refill the recorder's pair-clear scratch");
        assertFalse(arm.contains("chainPairDeferredClearColour(chainIdentityValue)"),
                "the deferred arm must not pay the copying form's clone");
    }
}
