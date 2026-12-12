package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The named-attachment region readback probe contract (the hunt-lg
 * escalation, LEG-HUNTLG-ACCEPT-2026-12-02 verdict form 5): the shader
 * probe could not separate a missing snapshot, a depth range/orientation
 * mismatch, and a write-seat difference, so the raw texels of the named
 * attachments are read back at named frame points instead. This contract
 * pins:
 *
 * <ul>
 *   <li>the region copy's clamp: a request is intersected with the image
 *       extent, and an empty intersection copies nothing;</li>
 *   <li>the probe's pure maths: normalised regions rasterise and are
 *       centre-cropped to the texel cap, depth formats decode to their
 *       scalar values, statistics and pair comparisons (equality and the
 *       range-flip signature) are computed on the decoded values;</li>
 *   <li>the configuration parse: defaults, malformed entries dropped,
 *       coordinates clamped to the unit square;</li>
 *   <li>the wiring by source shape: the probe exists only when its debug
 *       gate arms it, the executor polls it beside the centre-depth
 *       sampler, captures ride the depth-copy seat, bracket the hand
 *       window, and land at the composite head, and the centre-texel copy
 *       is the region copy's 1x1 delegation.</li>
 * </ul>
 */
class PackAttachmentReadbackContractTest {

    private static final float EPS = 1.0e-6f;

    // ------------------------------------------------------------ clamp

    @Test
    void clampKeepsAnInsideRegionUntouched() {
        assertArrayEquals(new int[]{10, 20, 30, 40},
                PackAttachments.clampRegion(100, 100, 10, 20, 30, 40));
    }

    @Test
    void clampPullsANegativeOriginInside() {
        assertArrayEquals(new int[]{0, 0, 20, 20},
                PackAttachments.clampRegion(100, 100, -10, -10, 30, 30));
    }

    @Test
    void clampTrimsOverflowPastTheFarEdge() {
        assertArrayEquals(new int[]{90, 90, 10, 10},
                PackAttachments.clampRegion(100, 100, 90, 90, 30, 30));
    }

    @Test
    void clampRejectsAWhollyOutsideRegion() {
        assertNull(PackAttachments.clampRegion(100, 100, 200, 0, 10, 10));
        assertNull(PackAttachments.clampRegion(100, 100, 0, -50, 10, 10));
    }

    @Test
    void clampRejectsANonPositiveSize() {
        assertNull(PackAttachments.clampRegion(100, 100, 10, 10, 0, 10));
        assertNull(PackAttachments.clampRegion(100, 100, 10, 10, 10, -5));
    }

    // --------------------------------------------------------- pixelRect

    @Test
    void pixelRectRasterisesTheDefaultCentreRegion() {
        PackAttachmentReadbackProbe.Region centre =
                new PackAttachmentReadbackProbe.Region("center", 0.49f, 0.49f, 0.51f, 0.51f);
        assertArrayEquals(new int[]{627, 352, 26, 16},
                PackAttachmentReadbackProbe.pixelRect(1280, 720, centre));
    }

    @Test
    void pixelRectCentreCropsAnOversizedRegionToTheTexelCap() {
        PackAttachmentReadbackProbe.Region full =
                new PackAttachmentReadbackProbe.Region("full", 0.0f, 0.0f, 1.0f, 1.0f);
        int[] rect = PackAttachmentReadbackProbe.pixelRect(1024, 1024, full);
        assertArrayEquals(new int[]{480, 480, 64, 64}, rect);
        assertTrue((long) rect[2] * rect[3] <= PackAttachmentReadbackProbe.MAX_REGION_TEXELS);
    }

    @Test
    void pixelRectKeepsASmallRegionExact() {
        PackAttachmentReadbackProbe.Region corner =
                new PackAttachmentReadbackProbe.Region("corner", 0.0f, 0.0f, 0.125f, 0.125f);
        assertArrayEquals(new int[]{0, 0, 16, 10},
                PackAttachmentReadbackProbe.pixelRect(128, 80, corner));
    }

    // ------------------------------------------------------------- config

    @Test
    void configFallsBackToTheDepthtexDefaults() {
        PackAttachmentReadbackProbe.Config config =
                PackAttachmentReadbackProbe.parseConfig(null, null, null, 0, 4, 256);
        assertEquals(List.of("depthtex0", "depthtex1", "depthtex2"), config.targets());
        assertEquals(1, config.regions().size());
        assertEquals("center", config.regions().get(0).label());
        assertEquals(EnumSet.allOf(PackAttachmentReadbackProbe.Point.class), config.points());
    }

    @Test
    void configParsesAndDeduplicatesTargets() {
        PackAttachmentReadbackProbe.Config config = PackAttachmentReadbackProbe.parseConfig(
                "depthtex0, colortex0 ,depthtex0", null, null, 0, 4, 256);
        assertEquals(List.of("depthtex0", "colortex0"), config.targets());
    }

    @Test
    void configDropsMalformedRegionsAndClampsCoordinates() {
        PackAttachmentReadbackProbe.Config config = PackAttachmentReadbackProbe.parseConfig(
                null, "pond=0.1,0.2,0.3,0.4;nonsense;flat=0.5,0.5,0.5,0.9;"
                        + "wide=-0.5,0.0,1.5,1.0;short=0.1,0.2,0.3",
                null, 0, 4, 256);
        assertEquals(2, config.regions().size());
        assertEquals("pond", config.regions().get(0).label());
        PackAttachmentReadbackProbe.Region wide = config.regions().get(1);
        assertEquals("wide", wide.label());
        assertEquals(0.0f, wide.x0(), EPS);
        assertEquals(1.0f, wide.x1(), EPS);
    }

    @Test
    void configSelectsOnlyNamedPoints() {
        PackAttachmentReadbackProbe.Config config = PackAttachmentReadbackProbe.parseConfig(
                null, null, "afterCopy,compositeHead,bogus", 0, 4, 256);
        assertEquals(EnumSet.of(PackAttachmentReadbackProbe.Point.AFTER_COPY,
                PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD), config.points());
    }

    @Test
    void configClampsNegativeWindowValuesToZero() {
        PackAttachmentReadbackProbe.Config config =
                PackAttachmentReadbackProbe.parseConfig(null, null, null, -3, -1, -9);
        assertEquals(0, config.firstFrame());
        assertEquals(0, config.frameCount());
        assertEquals(0, config.dumpLimit());
    }

    // ------------------------------------------------------ format decode

    @Test
    void texelBytesFollowTheFormat() {
        assertEquals(4, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_D32_SFLOAT));
        assertEquals(4, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_D32_SFLOAT_S8_UINT));
        assertEquals(2, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_D16_UNORM));
        assertEquals(4, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_R8G8B8A8_UNORM));
        assertEquals(8, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_R16G16B16A16_SFLOAT));
        assertEquals(16, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_R32G32B32A32_SFLOAT));
        assertEquals(0, PackAttachmentReadbackProbe.texelBytes(VK10.VK_FORMAT_UNDEFINED));
    }

    @Test
    void decodeReadsD32FloatsLittleEndian() {
        byte[] bytes = new byte[12];
        putFloat(bytes, 0, 0.25f);
        putFloat(bytes, 4, 1.0f);
        putFloat(bytes, 8, 0.0f);
        float[] values = PackAttachmentReadbackProbe.decode(
                bytes, 0, VK10.VK_FORMAT_D32_SFLOAT, 3);
        assertArrayEquals(new float[]{0.25f, 1.0f, 0.0f}, values, EPS);
    }

    @Test
    void decodeRescalesD16Unorm() {
        byte[] bytes = {0x00, 0x00, (byte) 0xFF, (byte) 0xFF, 0x00, (byte) 0x80};
        float[] values = PackAttachmentReadbackProbe.decode(
                bytes, 0, VK10.VK_FORMAT_D16_UNORM, 3);
        assertEquals(0.0f, values[0], EPS);
        assertEquals(1.0f, values[1], EPS);
        assertEquals(32768.0f / 65535.0f, values[2], EPS);
    }

    @Test
    void decodeDeclinesColourFormats() {
        assertNull(PackAttachmentReadbackProbe.decode(
                new byte[16], 0, VK10.VK_FORMAT_R8G8B8A8_UNORM, 4));
    }

    @Test
    void rawWordsTakeTheFirstWordOfEachTexel() {
        byte[] bytes = new byte[16];
        putFloat(bytes, 0, 0.5f);
        putFloat(bytes, 8, 0.25f);
        int[] words = PackAttachmentReadbackProbe.rawWords(bytes, 0, 8, 2);
        assertEquals(Float.floatToRawIntBits(0.5f), words[0]);
        assertEquals(Float.floatToRawIntBits(0.25f), words[1]);
    }

    private static void putFloat(byte[] bytes, int offset, float value) {
        int bits = Float.floatToRawIntBits(value);
        bytes[offset] = (byte) bits;
        bytes[offset + 1] = (byte) (bits >>> 8);
        bytes[offset + 2] = (byte) (bits >>> 16);
        bytes[offset + 3] = (byte) (bits >>> 24);
    }

    // -------------------------------------------------------------- stats

    @Test
    void statsSummariseADecodedRegion() {
        PackAttachmentReadbackProbe.Stats stats = PackAttachmentReadbackProbe.stats(
                new float[]{0.0f, 1.0f, 0.5f, 0.25f}, 2, 2);
        assertEquals(4, stats.n());
        assertEquals(0.0f, stats.min(), EPS);
        assertEquals(1.0f, stats.max(), EPS);
        assertEquals(0.4375, stats.mean(), EPS);
        assertEquals(1, stats.eqOne());
        assertEquals(1, stats.eqZero());
        assertEquals(0, stats.nan());
        assertEquals(0.0f, stats.first(), EPS);
        assertEquals(0.25f, stats.centre(), EPS);
    }

    @Test
    void statsExcludeNaNFromTheAggregates() {
        PackAttachmentReadbackProbe.Stats stats = PackAttachmentReadbackProbe.stats(
                new float[]{Float.NaN, 0.5f}, 1, 2);
        assertEquals(2, stats.n());
        assertEquals(1, stats.nan());
        assertEquals(0.5f, stats.min(), EPS);
        assertEquals(0.5f, stats.max(), EPS);
        assertEquals(0.5, stats.mean(), EPS);
        assertEquals(0.5f, stats.centre(), EPS);
    }

    @Test
    void pairCountsExactCopiesAsEqual() {
        float[] values = {0.0f, 1.0f, 0.5f};
        PackAttachmentReadbackProbe.PairStats pair =
                PackAttachmentReadbackProbe.pair(values, values.clone(), 1.0e-4f);
        assertEquals(3, pair.n());
        assertEquals(3, pair.eq());
        assertEquals(0.0, pair.meanDiff(), EPS);
        assertEquals(0.0f, pair.maxAbsDiff(), EPS);
    }

    @Test
    void pairDetectsTheRangeFlipSignature() {
        float[] a = {0.25f, 0.75f};
        float[] b = {0.75f, 0.25f};
        PackAttachmentReadbackProbe.PairStats pair =
                PackAttachmentReadbackProbe.pair(a, b, 1.0e-4f);
        assertEquals(0, pair.eq());
        assertEquals(2, pair.flipEq());
        assertEquals(0.5f, pair.maxAbsDiff(), EPS);
    }

    @Test
    void pairTreatsTheEpsilonBoundaryAsEqual() {
        float eps = 0.0001220703125f; // 2^-13: exact in binary floating point
        PackAttachmentReadbackProbe.PairStats pair = PackAttachmentReadbackProbe.pair(
                new float[]{0.5f}, new float[]{0.5f + eps}, eps);
        assertEquals(1, pair.eq());
    }

    // ------------------------------------------------------- edge execution

    @Test
    void clampKeepsAnExactFitAndRejectsEdgeTouchingRegions() {
        assertArrayEquals(new int[]{0, 0, 100, 100},
                PackAttachments.clampRegion(100, 100, 0, 0, 100, 100),
                "a region exactly covering the image is untouched");
        assertNull(PackAttachments.clampRegion(100, 100, 100, 0, 10, 10),
                "a region starting at the far edge intersects nothing");
        assertNull(PackAttachments.clampRegion(100, 100, -10, 0, 10, 10),
                "a region ending exactly at the near edge intersects nothing");
        assertArrayEquals(new int[]{0, 0, 1, 100},
                PackAttachments.clampRegion(100, 100, -9, 0, 10, 100),
                "a one-texel sliver of overlap survives the clamp");
    }

    @Test
    void configEmptyStringsFallBackLikeAbsentValues() {
        PackAttachmentReadbackProbe.Config config =
                PackAttachmentReadbackProbe.parseConfig("", "", "", 0, 4, 256);
        assertEquals(List.of("depthtex0", "depthtex1", "depthtex2"), config.targets());
        assertEquals(1, config.regions().size());
        assertEquals(EnumSet.allOf(PackAttachmentReadbackProbe.Point.class), config.points());
    }

    @Test
    void decodeHonoursTheByteOffset() {
        byte[] bytes = new byte[16];
        putFloat(bytes, 0, 0.125f);
        putFloat(bytes, 8, 0.75f);
        float[] values = PackAttachmentReadbackProbe.decode(
                bytes, 8, VK10.VK_FORMAT_D32_SFLOAT, 1);
        assertArrayEquals(new float[]{0.75f}, values, EPS,
                "the offset selects the texel, not the buffer head");
    }

    @Test
    void pairNeverCountsNaNAsEqualOrFlipped() {
        PackAttachmentReadbackProbe.PairStats pair = PackAttachmentReadbackProbe.pair(
                new float[]{Float.NaN, 0.5f}, new float[]{Float.NaN, 0.5f}, 1.0e-4f);
        assertEquals(2, pair.n());
        assertEquals(1, pair.eq(), "only the finite identical texel is equal");
        assertEquals(1, pair.flipEq(),
                "the finite texel at 0.5 is its own flip; NaN contributes neither");
    }

    @Test
    void statsOfASingleTexelAreThatTexel() {
        PackAttachmentReadbackProbe.Stats stats = PackAttachmentReadbackProbe.stats(
                new float[]{0.375f}, 1, 1);
        assertEquals(1, stats.n());
        assertEquals(0.375f, stats.min(), EPS);
        assertEquals(0.375f, stats.max(), EPS);
        assertEquals(0.375, stats.mean(), EPS);
        assertEquals(0.375f, stats.first(), EPS);
        assertEquals(0.375f, stats.centre(), EPS);
    }

    // ------------------------------------------------------------ wiring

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
    void probeExistsOnlyBehindItsDebugGate() throws IOException {
        String probe = source("org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java");
        assertTrue(probe.contains("if (!DebugProps.bool(\"facet.debug.packAttachmentReadback\"))"),
                "creation resolves through the shared switch parse");
        assertTrue(probe.contains("facet.debug.packAttachmentReadbackTargets")
                        && probe.contains("facet.debug.packAttachmentReadbackRegions")
                        && probe.contains("facet.debug.packAttachmentReadbackPoints")
                        && probe.contains("facet.debug.packAttachmentReadbackFrame")
                        && probe.contains("facet.debug.packAttachmentReadbackFrames")
                        && probe.contains("facet.debug.packAttachmentReadbackDumpLimit"),
                "the whole configuration surface is property-driven");
        assertTrue(probe.contains("FACET_PACK_ATTACH_READBACK")
                        && probe.contains("FACET_PACK_ATTACH_READBACK_PAIR"),
                "the readout markers exist");
        assertTrue(probe.contains("attachments.copyReadRegionToBuffer"),
                "captures go through the attachments' layout tracking");
        assertTrue(probe.contains("PackGpuBuffer.USAGE_TRANSFER_DST"),
                "the readback cells are transfer destinations");
    }

    @Test
    void regionCopyIsTheGeneralFormOfTheCentreTexelCopy() throws IOException {
        String attachments = source("org/soutalab/facet/vulkan/pack/PackAttachments.java");
        assertTrue(attachments.contains("boolean copyReadRegionToBuffer(VkCommandBuffer cmd, String name,"),
                "the attachments expose the region copy");
        assertTrue(attachments.contains(".bufferRowLength(region[2])")
                        && attachments.contains(".bufferImageHeight(region[3])"),
                "the copied texels land tightly packed at the clamped width");
        assertTrue(attachments.contains("static int[] clampRegion("),
                "the clamp is a pure, shared computation");
    }

    @Test
    void executorOwnsTheProbeAndPollsItWithTheCentreDepthSampler() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains(
                        "builtAttachmentReadback = PackAttachmentReadbackProbe.create(context, this.framesInFlight);")
                        && executor.contains("this.attachmentReadback = builtAttachmentReadback;"),
                "the executor creates the probe with its frames-in-flight count");
        int pollSampler = executor.indexOf("centerDepthSampler.pollSample(slot, pack.frameState());");
        int pollProbe = executor.indexOf("attachmentReadback.poll(slot);");
        assertTrue(pollSampler >= 0 && pollProbe > pollSampler,
                "the probe poll rides the same frame-head seat as the sampler poll");
        assertTrue(executor.contains("attachmentReadback.close();"),
                "the probe's lifetime is the executor's");
    }

    @Test
    void capturesRideTheCopySeatBracketTheHandAndLandAtTheCompositeHead() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("attachmentReadback.captureAfterCopy(cmd, attachments,"),
                "the depth-copy seat captures source and destination");
        int beforeHand = executor.indexOf("PackAttachmentReadbackProbe.Point.BEFORE_HAND");
        int handStage = executor.indexOf("runHandStage(cmd, hand, slot, env);");
        int afterHand = executor.indexOf("PackAttachmentReadbackProbe.Point.AFTER_HAND");
        assertTrue(beforeHand >= 0 && beforeHand < handStage && handStage < afterHand,
                "the hand window is bracketed by captures");
        assertTrue(occurrences(executor,
                        "PackAttachmentReadbackProbe.Point.COMPOSITE_HEAD") >= 3,
                "the composite-head capture covers the composite, final and fallback seats");
        assertTrue(occurrences(executor, "attachmentReadback != null") >= 5,
                "every probe seat is null-guarded, so a disarmed executor records nothing");
    }
}
