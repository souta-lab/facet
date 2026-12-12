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
 * {@code centerDepthSmooth} feeding the std140 uniform and the 1x1
 * {@code iris_centerDepthSmooth} texture - with no computation behind it, so
 * the value sat at its 0.5 placeholder and BSL's depth of field focused at a
 * constant wrong depth. This contract pins the computation seat:
 *
 * <ul>
 *   <li>the smoothing recurrence itself: first sample snaps, the approach is
 *       exponential with the stated half-life, a zero half-life tracks the
 *       sample, a zero frame time moves nothing, and a NaN sample never
 *       enters the series;</li>
 *   <li>the frame-state connection: a polled sample is published into
 *       {@code ShaderFrameState.centerDepthSmooth}, the field both supply
 *       paths read;</li>
 *   <li>the executor wiring by source shape: the poll runs before the T0-5
 *       supply in {@code executeFrame}, the sample is recorded from
 *       {@code depthtex0} through the attachments' centre-texel copy into a
 *       transfer-destination readback buffer, and the sampler's lifetime is
 *       the executor's.</li>
 * </ul>
 *
 * The half-life's numeric value is a ruled constant carried in exactly one
 * seat ({@code PackCenterDepthSampler.HALF_LIFE_SECONDS}); these tests pin
 * the recurrence's form relative to that seat, not the number.
 *
 * <p>Conversion note (issue #451): the recurrence and frame-state seats are
 * executed directly below, including their non-finite and boundary inputs.
 * The executor/sampler/attachments wiring pins remain source-shape
 * assertions because those seats are device-bound (they need a live
 * {@code VulkanContext}, command buffer and depth image) and the shape of
 * that wiring - poll before supply, record after FinalPass, centre-texel
 * copy into a transfer-destination cell, executor-owned lifetime - is
 * itself the contract, per AGENTS.md.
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


    // ------------------------------------------- recurrence boundary cases

    @Test
    void infiniteSamplesNeverEnterTheSeries() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        assertEquals(0.0f, smoothing.value(), EPS);
        smoothing.update(Float.POSITIVE_INFINITY, 1.0f / 60.0f, 0.1f);
        smoothing.update(Float.NEGATIVE_INFINITY, 1.0f / 60.0f, 0.1f);
        assertFalse(smoothing.initialized());
        smoothing.update(0.4f, 1.0f / 60.0f, 0.1f);
        assertEquals(0.4f, smoothing.update(Float.POSITIVE_INFINITY, 1.0f, 0.1f), EPS);
        assertEquals(0.4f, smoothing.update(Float.NEGATIVE_INFINITY, 1.0f, 0.1f), EPS);
        assertEquals(0.4f, smoothing.value(), EPS);
    }

    @Test
    void firstSampleSnapsRegardlessOfTiming() {
        for (float dt : new float[]{0.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY}) {
            CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
            assertEquals(0.8f, smoothing.update(0.8f, dt, 0.1f), EPS, "dt=" + dt);
            assertTrue(smoothing.initialized());
        }
        for (float halfLife : new float[]{0.0f, -0.1f, Float.NaN, Float.POSITIVE_INFINITY}) {
            CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
            assertEquals(0.8f, smoothing.update(0.8f, 1.0f / 60.0f, halfLife), EPS,
                    "halfLife=" + halfLife);
        }
    }

    @Test
    void nonPositiveOrNonFiniteHalfLifeTracksTheSample() {
        for (float halfLife : new float[]{-0.1f, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
            smoothing.update(0.2f, 1.0f / 60.0f, 0.1f);
            assertEquals(0.9f, smoothing.update(0.9f, 1.0f / 60.0f, halfLife), EPS,
                    "halfLife=" + halfLife);
        }
    }

    @Test
    void nonPositiveOrNonFiniteFrameTimeMovesNothing() {
        for (float dt : new float[]{-1.0f / 60.0f, Float.NaN, Float.POSITIVE_INFINITY,
                Float.NEGATIVE_INFINITY}) {
            CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
            smoothing.update(0.2f, 1.0f / 60.0f, 0.1f);
            assertEquals(0.2f, smoothing.update(0.9f, dt, 0.1f), EPS, "dt=" + dt);
            assertEquals(0.2f, smoothing.value(), EPS);
        }
    }

    @Test
    void halfAHalfLifeClosesTheSquareRootGap() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.0f, 1.0f / 60.0f, 0.1f);
        // factor = 1 - 2^(-1/2)
        assertEquals(0.2928932f, smoothing.update(1.0f, 0.05f, 0.1f), 1.0e-6f);
    }

    @Test
    void gapHalvesEveryHalfLifeAndNeverOvershoots() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.0f, 1.0f / 60.0f, 0.1f);
        float previous = 0.0f;
        for (int step = 1; step <= 10; step++) {
            float value = smoothing.update(1.0f, 0.1f, 0.1f);
            assertTrue(value > previous && value < 1.0f, "step " + step + ": " + value);
            assertEquals(1.0f - (float) Math.pow(0.5, step), value, 1.0e-6f);
            previous = value;
        }
    }

    @Test
    void tenHalfLivesInOneFrameConvergeWithoutOvershoot() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        smoothing.update(0.0f, 1.0f / 60.0f, 0.1f);
        // factor = 1 - 2^-10
        float value = smoothing.update(1.0f, 1.0f, 0.1f);
        assertEquals(0.99902344f, value, 1.0e-6f);
        assertTrue(value < 1.0f);
    }

    @Test
    void constantSampleStaysExactAndInstancesAreIndependent() {
        CenterDepthSmoothing a = new CenterDepthSmoothing();
        CenterDepthSmoothing b = new CenterDepthSmoothing();
        a.update(0.3f, 1.0f / 60.0f, 0.1f);
        for (int i = 0; i < 120; i++) {
            assertEquals(0.3f, a.update(0.3f, 1.0f / 60.0f, 0.1f), EPS);
        }
        assertFalse(b.initialized());
        assertEquals(0.7f, b.update(0.7f, 1.0f / 60.0f, 0.1f), EPS);
        assertEquals(0.3f, a.value(), EPS);
    }

    @Test
    void unitIntervalExtremesAndNoClamping() {
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        assertEquals(0.0f, smoothing.update(0.0f, 1.0f / 60.0f, 0.1f), EPS);
        assertEquals(1.0f, smoothing.update(2.0f, 0.1f, 0.1f), EPS,
                "the recurrence does not clamp samples to [0, 1]");
        assertEquals(0.0f, smoothing.update(-1.0f, 0.1f, 0.1f), EPS);
    }

    // ------------------------------------------ frame-state boundary cases

    @Test
    void applySampleHonoursACustomHalfLife() {
        ShaderFrameState state = new ShaderFrameState();
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        state.frameTime = 0.2f;
        PackCenterDepthSampler.applySample(smoothing, 0.0f, state, 0.2f);
        assertEquals(0.0f, state.centerDepthSmooth, EPS);
        PackCenterDepthSampler.applySample(smoothing, 1.0f, state, 0.2f);
        assertEquals(0.5f, state.centerDepthSmooth, EPS,
                "one custom half-life of frame time closes half the gap");
        PackCenterDepthSampler.applySample(smoothing, 0.25f, state, 0.0f);
        assertEquals(0.25f, state.centerDepthSmooth, EPS,
                "a zero custom half-life tracks the sample");
        PackCenterDepthSampler.applySample(smoothing, 0.75f, state, Float.NaN);
        assertEquals(0.75f, state.centerDepthSmooth, EPS,
                "a NaN custom half-life tracks the sample");
    }

    @Test
    void rejectedSampleRepublishesTheSmoothedValue() {
        ShaderFrameState state = new ShaderFrameState();
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        state.frameTime = 1.0f / 60.0f;
        PackCenterDepthSampler.applySample(smoothing, 0.25f, state);
        state.centerDepthSmooth = 0.99f;
        PackCenterDepthSampler.applySample(smoothing, Float.NaN, state);
        assertEquals(0.25f, state.centerDepthSmooth, EPS);
        state.centerDepthSmooth = 0.99f;
        PackCenterDepthSampler.applySample(smoothing, Float.POSITIVE_INFINITY, state);
        assertEquals(0.25f, state.centerDepthSmooth, EPS);
    }

    @Test
    void nonFiniteOrZeroFrameTimeLeavesThePublishedValue() {
        ShaderFrameState state = new ShaderFrameState();
        CenterDepthSmoothing smoothing = new CenterDepthSmoothing();
        state.frameTime = 1.0f / 60.0f;
        PackCenterDepthSampler.applySample(smoothing, 0.25f, state);
        for (float dt : new float[]{0.0f, -1.0f, Float.NaN, Float.POSITIVE_INFINITY}) {
            state.frameTime = dt;
            PackCenterDepthSampler.applySample(smoothing, 0.9f, state);
            assertEquals(0.25f, state.centerDepthSmooth, EPS, "frameTime=" + dt);
        }
    }

    @Test
    void halfLifeConstantIsFinite() {
        assertTrue(Float.isFinite(PackCenterDepthSampler.HALF_LIFE_SECONDS));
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
    void pollRunsBeforeTheSupplyInExecuteFrame() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int poll = executor.indexOf("centerDepthSampler.pollSample(slot, pack.frameState());");
        int supply = executor.indexOf("textures.setCenterDepthSmooth(pack.frameState().centerDepthSmooth);");
        assertTrue(poll >= 0, "the poll seat exists in executeFrame");
        assertTrue(supply >= 0, "the T0-5 supply seat exists in executeFrame");
        assertTrue(poll < supply, "the poll must run before the supply reads the state");
    }

    @Test
    void sampleIsRecordedAtTheCompositePhaseAndOwnedByTheExecutor() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains(
                        "builtCenterDepthSampler = new PackCenterDepthSampler(context, this.framesInFlight);")
                        && executor.contains("this.centerDepthSampler = builtCenterDepthSampler;"),
                "the executor creates the sampler with its frames-in-flight count");
        assertTrue(occurrences(executor, "centerDepthSampler.recordSample(cmd, attachments, slot);") >= 1,
                "the record hook runs at the frame tail after FinalPass");
        int finalBranch = executor.indexOf("OrderedPass.FinalPass finalPass");
        int recordCall = executor.indexOf("centerDepthSampler.recordSample(cmd, attachments, slot);");
        assertTrue(finalBranch >= 0 && recordCall > finalBranch,
                "the centre-depth sample is recorded after FinalPass at the frame tail");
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

    @Test
    void packHalfLifeDirectiveReachesTheSamplerThroughItsGuard() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains(
                        "builtCenterDepthSampler.setHalfLifeSeconds(pack.centerDepthHalfLife());"),
                "the executor applies the pack's centre-depth half-life directive");
        String sampler = source("org/soutalab/facet/vulkan/pack/PackCenterDepthSampler.java");
        assertTrue(sampler.contains("if (Float.isFinite(seconds) && seconds > 0.0f)"),
                "the device-bound setter only accepts a finite positive half-life");
    }
}
