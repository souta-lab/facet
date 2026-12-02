package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.shader.uniforms.ShaderFrameState;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The centre-depth value computation contract (ledger R-171, Wave 3
 * carry-over from T0-5): T0-5 landed the supply seat - the frame state's
 * {@code centerDepthSmooth} feeding the std140 uniform, with no computation
 * behind it, so the value sat at its 0.5 placeholder and BSL's depth of
 * field focused at a constant wrong depth. This contract pins the
 * computation seat:
 *
 * <ul>
 *   <li>the smoothing recurrence itself: first sample snaps, the approach is
 *       exponential with the stated half-life, a zero half-life tracks the
 *       sample, a zero frame time moves nothing, and a NaN sample never
 *       enters the series;</li>
 *   <li>the frame-state connection: a polled sample is published into
 *       {@code ShaderFrameState.centerDepthSmooth}, the field the std140
 *       supply reads;</li>
 *   <li>the executor wiring by source shape: the poll runs at the head of
 *       {@code executeFrame}, the sample is recorded from
 *       {@code depthtex0} through the attachments' centre-texel copy into a
 *       transfer-destination readback buffer, and the sampler's lifetime is
 *       the executor's.</li>
 * </ul>
 *
 * The half-life's numeric value is a ruled constant carried in exactly one
 * seat ({@code PackCenterDepthSampler.HALF_LIFE_SECONDS}); these tests pin
 * the recurrence's form relative to that seat, not the number.
 */
class PackCenterDepthSmoothContractTest {

    private static final float EPS = 1.0e-6f;

    // ------------------------------------------------------------ recurrence

    @Test
    void firstSampleSnaps() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        assertFalse(smoothing.initialized());
        float value = smoothing.update(0.8f, 1.0f / 60.0f, 0.1f);
        assertEquals(0.8f, value, EPS);
        assertTrue(smoothing.initialized());
        assertEquals(0.8f, smoothing.value(), EPS);
    }

    @Test
    void oneHalfLifeClosesHalfTheGap() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.0f, 1.0f / 60.0f, 0.1f);
        float value = smoothing.update(1.0f, 0.1f, 0.1f);
        assertEquals(0.5f, value, EPS);
    }

    @Test
    void twoHalfLivesCloseThreeQuarters() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.0f, 1.0f / 60.0f, 0.1f);
        smoothing.update(1.0f, 0.1f, 0.1f);
        float value = smoothing.update(1.0f, 0.1f, 0.1f);
        assertEquals(0.75f, value, EPS);
    }

    @Test
    void approachIsSymmetric() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(1.0f, 1.0f / 60.0f, 0.1f);
        float value = smoothing.update(0.0f, 0.1f, 0.1f);
        assertEquals(0.5f, value, EPS);
    }

    @Test
    void zeroHalfLifeTracksTheSample() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.2f, 1.0f / 60.0f, 0.0f);
        assertEquals(0.9f, smoothing.update(0.9f, 1.0f / 60.0f, 0.0f), EPS);
    }

    @Test
    void zeroFrameTimeMovesNothing() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.2f, 1.0f / 60.0f, 0.1f);
        assertEquals(0.2f, smoothing.update(0.9f, 0.0f, 0.1f), EPS);
    }

    @Test
    void nanSampleNeverEntersTheSeries() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(Float.NaN, 1.0f / 60.0f, 0.1f);
        assertFalse(smoothing.initialized());
        smoothing.update(0.3f, 1.0f / 60.0f, 0.1f);
        assertEquals(0.3f, smoothing.update(Float.NaN, 1.0f / 60.0f, 0.1f), EPS);
        assertEquals(0.3f, smoothing.value(), EPS);
    }

    // ------------------------------------------------------ frame-state seat

    @Test
    void polledSampleIsPublishedIntoTheFrameState() {
        ShaderFrameState state = new ShaderFrameState();
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        state.frameTime = 1.0f / 60.0f;
        PackCenterDepthSampler.applySample(smoothing, 0.25f, state);
        assertEquals(0.25f, state.centerDepthSmooth, EPS);
        // One half-life of frame time closes exactly half the remaining gap,
        // whatever value the ruled constant carries.
        state.frameTime = PackCenterDepthSampler.HALF_LIFE_SECONDS;
        PackCenterDepthSampler.applySample(smoothing, 0.75f, state);
        assertEquals(0.5f, state.centerDepthSmooth, EPS);
    }

    @Test
    void nanSampleLeavesTheFrameStateUntouched() {
        ShaderFrameState state = new ShaderFrameState();
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        PackCenterDepthSampler.applySample(smoothing, Float.NaN, state);
        assertEquals(0.5f, state.centerDepthSmooth, EPS);
        assertFalse(smoothing.initialized());
    }

    @Test
    void smoothingIsEnabled() {
        assertTrue(PackCenterDepthSampler.HALF_LIFE_SECONDS > 0.0f,
                "the ruled half-life must keep smoothing on");
    }

    // ------------------------------------------------------------ wiring pins

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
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
    void pollRunsAtTheFrameHeadAndTheTextureSupplyIsGone() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int poll = executor.indexOf("centerDepthSampler.pollSample(slot, pack.frameState());");
        assertTrue(poll >= 0, "the poll seat exists in executeFrame");
        assertFalse(executor.contains("setCenterDepthSmooth"),
                "no texture supply call survives in the executor (audit P1-3)");
        assertFalse(executor.contains("recordCenterDepthUpload"),
                "no texture upload is recorded at the frame head (audit P1-3)");
        assertFalse(executor.contains("iris_centerDepthSmooth"),
                "no binding branch answers the abolished sampler name (audit P1-3)");

        String textures = source("org/soutalab/facet/vulkan/pack/PackTextures.java");
        assertFalse(textures.contains("iris_centerDepthSmooth"),
                "the 1x1 centre-depth texture is abolished (audit P1-3)");
        assertFalse(textures.contains("recordCenterDepthUpload"),
                "the recorded upload seat is abolished (audit P1-3)");
    }

    @Test
    void sampleIsRecordedAtTheCompositePhaseAndOwnedByTheExecutor() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains(
                        "builtCenterDepthSampler = new PackCenterDepthSampler(context, this.framesInFlight);")
                        && executor.contains("this.centerDepthSampler = builtCenterDepthSampler;"),
                "the executor creates the sampler with its frames-in-flight count");
        assertTrue(occurrences(executor, "centerDepthSampler.recordSample(cmd, attachments, slot);") >= 2,
                "the record hook covers the composite/final branches and the loop-end fallback");
        assertTrue(executor.contains("centerDepthSampler.close();"),
                "the sampler's lifetime is the executor's");
    }

    @Test
    void sampleCopiesTheCentreTexelOfDepthtex0IntoAReadbackBuffer() throws IOException {
        String sampler = source("org/soutalab/facet/vulkan/pack/PackCenterDepthSampler.java");
        assertTrue(sampler.contains("\"depthtex0\""), "the sampled target is depthtex0");
        assertTrue(sampler.contains("PackGpuBuffer.USAGE_TRANSFER_DST"),
                "the readback cells are transfer destinations");
        assertTrue(sampler.contains("attachments.copyReadCenterTexelToBuffer"),
                "the copy goes through the attachments' layout tracking");

        String attachments = source("org/soutalab/facet/vulkan/pack/PackAttachments.java");
        assertTrue(attachments.contains("copyReadCenterTexelToBuffer"),
                "the attachments expose the centre-texel copy");
        assertTrue(attachments.contains("vkCmdCopyImageToBuffer"),
                "the copy is an image-to-buffer transfer");
        assertTrue(attachments.contains("copyReadRegionToBuffer(cmd, target,")
                        && attachments.contains("Math.max(0, target.width / 2)")
                        && attachments.contains("Math.max(0, target.height / 2)"),
                "the centre-texel copy delegates to the region copy at the image centre");

        String buffer = source("org/soutalab/facet/vulkan/pack/PackGpuBuffer.java");
        assertTrue(buffer.contains("USAGE_TRANSFER_DST = 0x00000002"),
                "the transfer-destination usage constant exists");
    }
}
