package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.RenderTargetRegistry.TargetFormatClass;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The pure rules of QUEUE 404 (format-class-parameterised chain pairs), exercised without a device: the
 * request resolution, the widest-class comparison, the pair rebuild rule, the render-pass variant key and
 * the pipeline-key fold. The device-dependent halves (pass creation, the format feature check) are gated
 * on PC; what is pinned here is every decision that does not need a device, because a wrong decision here
 * is silent in game - the pair would come up in the wrong format and only the pixels would say so.
 * <p>
 * Structural pin note (AGENTS.md): the before-exists source pin guards a
 * code-shape contract (no class literal on either answer seat); the rules it
 * routes through are executed exhaustively here - every class pair through
 * widest, every GL request value in a sweep, the full rebuild truth table,
 * every forced-class name, and the key folds across all classes.
 */
class ChainPairFormatClassTest {

    // T5 / rule R1: the pin and the default resolution.
    @Test
    void aPinnedTargetNeverLeavesTheDefaultClass() {
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.pinnedOrRequested(true, 0x881A),
                "the main target asked for RGBA16F: pinned, so the request is not honoured");
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.pinnedOrRequested(true, 0x8C3A));
        assertEquals(TargetFormatClass.RGBA16_FLOAT, VulkanColorFormat.pinnedOrRequested(false, 0x881A),
                "an off-screen pair is not pinned: its request is honoured");
    }

    // T4 / rule R2: unrecorded, unmapped and non-colour requests resolve to the default class.
    @Test
    void anUnrecordedOrUnmappedRequestResolvesToTheDefault() {
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(0),
                "0 is what the stub answers for a texture it never recorded");
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(0x8059),
                "GL_RGBA8_SNORM is a real format the class table does not map");
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(0x81A6),
                "a depth internal format is not a colour class");
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(0x8058));
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(0x1908));
        assertEquals(TargetFormatClass.RGBA16_FLOAT, VulkanColorFormat.forRequest(0x881A));
        assertEquals(TargetFormatClass.RGBA32_FLOAT, VulkanColorFormat.forRequest(0x8814));
        assertEquals(TargetFormatClass.R11G11B10_FLOAT, VulkanColorFormat.forRequest(0x8C3A));
    }

    // T4 / rule R4 with the C2 correction: widest is by bytes per pixel, never by enum or Vk order.
    @Test
    void theWidestClassIsMeasuredInBytesPerPixel() {
        assertEquals(TargetFormatClass.RGBA32_FLOAT,
                VulkanColorFormat.widest(TargetFormatClass.RGBA32_FLOAT, TargetFormatClass.R11G11B10_FLOAT),
                "R11G11B10 outranks RGBA32F in both enum and Vk order but is 4 bytes against 16");
        assertEquals(TargetFormatClass.RGBA32_FLOAT,
                VulkanColorFormat.widest(TargetFormatClass.R11G11B10_FLOAT, TargetFormatClass.RGBA32_FLOAT));
        assertEquals(TargetFormatClass.RGBA16_FLOAT,
                VulkanColorFormat.widest(TargetFormatClass.RGBA8_UNORM, TargetFormatClass.RGBA16_FLOAT));
        assertEquals(TargetFormatClass.R11G11B10_FLOAT,
                VulkanColorFormat.widest(TargetFormatClass.RGBA8_UNORM, TargetFormatClass.R11G11B10_FLOAT),
                "equal bytes: the tie keeps the higher-precision packing, not the default");
        assertEquals(TargetFormatClass.RGBA8_UNORM,
                VulkanColorFormat.widest(TargetFormatClass.RGBA8_UNORM, TargetFormatClass.RGBA8_UNORM));
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.widest(null, null));
        assertEquals(TargetFormatClass.RGBA16_FLOAT,
                VulkanColorFormat.widest(null, TargetFormatClass.RGBA16_FLOAT));
    }

    // T3 / rule R3: the pair rebuild rule - a class change rebuilds like a resize does.
    @Test
    void aClassChangeRebuildsThePair() {
        assertFalse(GllessFrameTarget.facet$pairRebuildNeeded(true, true,
                TargetFormatClass.RGBA8_UNORM, TargetFormatClass.RGBA8_UNORM), "nothing changed");
        assertTrue(GllessFrameTarget.facet$pairRebuildNeeded(true, true,
                TargetFormatClass.RGBA8_UNORM, TargetFormatClass.RGBA16_FLOAT), "the class changed");
        assertTrue(GllessFrameTarget.facet$pairRebuildNeeded(false, true,
                TargetFormatClass.RGBA8_UNORM, TargetFormatClass.RGBA8_UNORM), "the size changed");
        assertTrue(GllessFrameTarget.facet$pairRebuildNeeded(true, false,
                TargetFormatClass.RGBA8_UNORM, TargetFormatClass.RGBA8_UNORM), "the shared mode changed");
    }

    // T2 / S4: the render-pass variant key separates (count, format) and nothing else.
    @Test
    void thePassVariantKeySeparatesCountAndFormat() {
        long oneRgba8 = Lane2ImmediateRecorder.facet$immediateTargetKey(37, 1, 130);
        assertEquals(oneRgba8, Lane2ImmediateRecorder.facet$immediateTargetKey(37, 1, 130), "the key is stable");
        assertNotEquals(oneRgba8, Lane2ImmediateRecorder.facet$immediateTargetKey(37, 2, 130),
                "the count is part of the key");
        assertNotEquals(oneRgba8, Lane2ImmediateRecorder.facet$immediateTargetKey(97, 1, 130),
                "the format is part of the key");
        assertNotEquals(Lane2ImmediateRecorder.facet$immediateTargetKey(97, 2, 130),
                Lane2ImmediateRecorder.facet$immediateTargetKey(109, 1, 130),
                "count and format do not trade places");
    }

    // T1 / S4: the pipeline-key fold - identity for the default class, separated and flag-preserving else.
    @Test
    void thePipelineKeyFoldIsTheIdentityForTheDefaultClass() {
        long key = 0x1234_5678_9ABC_DEF0L;
        assertEquals(key, Lane2ImmediateRecorder.facet$pipelineKey(key, 0),
                "class 0 folds to the key itself, so every existing pipeline cache entry stays valid");
        long lineKey = key | Lane2ImmediateRecorder.LINE_KEY_BIT;
        assertEquals(lineKey, Lane2ImmediateRecorder.facet$pipelineKey(lineKey, 0));
    }

    @Test
    void thePipelineKeyFoldSeparatesClassesAndKeepsTheLineBit() {
        long key = 0x1234_5678_9ABC_DEF0L;
        long folded16 = Lane2ImmediateRecorder.facet$pipelineKey(key, 1);
        long folded32 = Lane2ImmediateRecorder.facet$pipelineKey(key, 2);
        assertNotEquals(key, folded16);
        assertNotEquals(folded16, folded32, "two non-default classes must not share a pipeline entry");
        assertEquals(folded16, Lane2ImmediateRecorder.facet$pipelineKey(key, 1), "the fold is stable");

        long lineKey = key | Lane2ImmediateRecorder.LINE_KEY_BIT;
        long foldedLine = Lane2ImmediateRecorder.facet$pipelineKey(lineKey, 1);
        assertTrue((foldedLine & Lane2ImmediateRecorder.LINE_KEY_BIT) != 0,
                "a line batch keeps its line bit through the fold");
        assertEquals(0L, folded16 & Lane2ImmediateRecorder.LINE_KEY_BIT,
                "a non-line batch does not gain the line bit");
        assertNotEquals(foldedLine, folded16, "line and non-line batches of one class stay apart");
    }

    // T5 / rule R8: the forced-class property parse.
    @Test
    void theForcedClassParsesNamesAndRefusesTheRest() {
        assertNull(Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass(null));
        assertNull(Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass("default"));
        assertNull(Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass(""));
        assertEquals(TargetFormatClass.RGBA16_FLOAT,
                Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass("RGBA16_FLOAT"));
        assertEquals(TargetFormatClass.RGBA16_FLOAT,
                Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass("rgba16_float"),
                "the name is case-insensitive, like the other facet properties");
        assertNull(Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass("DEPTH32_FLOAT"),
                "a depth class is not a colour class: forcing one must not take effect");
        assertNull(Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass("not-a-class"));
    }

    // QUEUE 395 section 5.1: the window path's pair class - the forced class reaches pairs no
    // registration junction resolves (a ShaderGroup group pair), while an unforced run follows the pair.
    @Test
    void theWindowPairClassFollowsThePairUnlessForced() {
        assertEquals(TargetFormatClass.RGBA8_UNORM, Lane2ImmediateRecorder.facet$windowPairClass(
                null, false, TargetFormatClass.RGBA8_UNORM, null), "no forcing: the pair's class stands");
        assertEquals(TargetFormatClass.RGBA16_FLOAT, Lane2ImmediateRecorder.facet$windowPairClass(
                null, false, TargetFormatClass.RGBA16_FLOAT, null),
                "no forcing: a junction-resolved non-default class is followed, not re-resolved");
        assertEquals(TargetFormatClass.RGBA16_FLOAT, Lane2ImmediateRecorder.facet$windowPairClass(
                TargetFormatClass.RGBA16_FLOAT, false, TargetFormatClass.RGBA8_UNORM,
                TargetFormatClass.RGBA16_FLOAT), "forced: a group pair leaves the default class");
        assertEquals(TargetFormatClass.RGBA8_UNORM, Lane2ImmediateRecorder.facet$windowPairClass(
                TargetFormatClass.RGBA16_FLOAT, false, TargetFormatClass.RGBA8_UNORM,
                TargetFormatClass.RGBA8_UNORM),
                "forced but unusable on this device: the device check's fallback stands");
        assertEquals(TargetFormatClass.RGBA8_UNORM, Lane2ImmediateRecorder.facet$windowPairClass(
                TargetFormatClass.RGBA16_FLOAT, true, TargetFormatClass.RGBA8_UNORM,
                TargetFormatClass.RGBA16_FLOAT), "rule R1: a pinned identity is never forced");
    }

    // Stage 1 BGRA ignition / rule R1 revised: on a BGRA frame the pin serves the frame's class, because
    // the pinned target is composed into that frame, byte order included.
    @Test
    void aPinnedTargetOnABgraFrameIsServedTheFrameClass() {
        assertEquals(TargetFormatClass.BGRA8_UNORM, VulkanColorFormat.pinnedOrRequested(
                true, 0x881A, TargetFormatClass.BGRA8_UNORM),
                "pinned on a BGRA frame: BGRA, whatever GL asked for");
        assertEquals(TargetFormatClass.BGRA8_UNORM, VulkanColorFormat.pinnedOrRequested(
                true, 0x8058, TargetFormatClass.BGRA8_UNORM));
        assertEquals(TargetFormatClass.RGBA16_FLOAT, VulkanColorFormat.pinnedOrRequested(
                false, 0x881A, TargetFormatClass.BGRA8_UNORM),
                "unpinned: the frame's class does not leak into a pair's own resolution");
        assertEquals(TargetFormatClass.BGRA8_UNORM, Lane2ImmediateRecorder.facet$windowPairClass(
                TargetFormatClass.RGBA16_FLOAT, true, TargetFormatClass.RGBA8_UNORM,
                TargetFormatClass.RGBA16_FLOAT, TargetFormatClass.BGRA8_UNORM),
                "rule R1 on a BGRA frame: a pinned identity is never forced - it stays in the frame's class");
    }

    // R-06 residual (rebuild-crossing generation): the before-exists answer is the class the pair
    // will stand in - the frame's class, not a fixed default. A fixed RGBA answer agreed with the
    // materialised pair on every classical session, which is why it stayed invisible until Stage 1's
    // BGRA ignition gave the frame a second class: a prepare reading the answer before the pair
    // existed built its pipeline against the RGBA class pass, and the window then opened on the
    // pair's BGRA pass (02684, format axis, once per pair).
    @Test
    void anUnresolvedPairReadsAsTheFrameClass() {
        assertEquals(TargetFormatClass.RGBA8_UNORM, GllessFrameTarget.facet$unresolvedPairClass(
                null, TargetFormatClass.RGBA8_UNORM),
                "a classical frame: the before-exists answer is unchanged");
        assertEquals(TargetFormatClass.BGRA8_UNORM, GllessFrameTarget.facet$unresolvedPairClass(
                null, TargetFormatClass.BGRA8_UNORM),
                "a BGRA frame: the pair materialises in BGRA, so the before-exists answer is BGRA");
    }

    @Test
    void aLivePairClassIsFollowedWhateverTheFrameIs() {
        assertEquals(TargetFormatClass.RGBA16_FLOAT, GllessFrameTarget.facet$unresolvedPairClass(
                TargetFormatClass.RGBA16_FLOAT, TargetFormatClass.BGRA8_UNORM),
                "rule R5: a resolved pair's class is followed, never re-resolved against the frame");
        assertEquals(TargetFormatClass.RGBA8_UNORM, GllessFrameTarget.facet$unresolvedPairClass(
                TargetFormatClass.RGBA8_UNORM, TargetFormatClass.BGRA8_UNORM));
    }

    // The two before-exists answers (the format-class query and the class-preserving ensure) must
    // take the frame's class through the one pure rule, never a class literal of their own: a
    // literal on either side is the R-06 residual's shape, and the two sides disagreeing is the
    // inversion in the other direction.
    @Test
    void theBeforeExistsAnswersTakeTheFrameClassThroughThePureRule() throws IOException {
        String query = methodSlice(gllessSource(),
                "public TargetFormatClass chainPairFormatClass(long identity) {", 400);
        assertTrue(query.contains("facet$unresolvedPairClass("),
                "the query's before-exists answer goes through the pure rule");
        assertFalse(query.contains("TargetFormatClass.RGBA8_UNORM"),
                "the query names no class literal for an unresolved pair");
        String ensure = methodSlice(gllessSource(),
                "public void ensureChainPairColors(long identity, int attachments, int width, int height) {",
                1400);
        assertTrue(ensure.contains("facet$unresolvedPairClass("),
                "the class-preserving ensure's before-exists answer goes through the same rule");
        assertFalse(ensure.contains("TargetFormatClass.RGBA8_UNORM"),
                "the class-preserving ensure names no class literal for an unresolved pair");
    }

    @Test
    void widestIsCommutativeIdempotentAndBytesOrderedForEveryPair() {
        for (TargetFormatClass first : TargetFormatClass.values()) {
            assertEquals(first, VulkanColorFormat.widest(first, first), "idempotent for " + first);
            assertEquals(first, VulkanColorFormat.widest(first, null));
            assertEquals(first, VulkanColorFormat.widest(null, first));
            for (TargetFormatClass second : TargetFormatClass.values()) {
                TargetFormatClass widest = VulkanColorFormat.widest(first, second);
                assertEquals(widest, VulkanColorFormat.widest(second, first),
                        "widest commutes for " + first + "/" + second);
                assertTrue(widest.bytesPerPixel() >= first.bytesPerPixel()
                                && widest.bytesPerPixel() >= second.bytesPerPixel(),
                        "the widest is never narrower than either input");
                if (first.bytesPerPixel() != second.bytesPerPixel()) {
                    assertEquals(first.bytesPerPixel() > second.bytesPerPixel() ? first : second, widest,
                            "unequal widths: the wider class wins outright");
                }
            }
        }
    }

    @Test
    void everyUnmappedGlRequestInASweepResolvesToTheDefault() {
        java.util.Set<Integer> mapped = java.util.Set.of(0x1908, 0x8058, 0x881A, 0x8814, 0x8C3A);
        for (int gl = 0; gl <= 0xFFFF; gl++) {
            if (!mapped.contains(gl)) {
                assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(gl),
                        "unmapped GL internal format 0x" + Integer.toHexString(gl));
                assertNull(TargetFormatClass.forGlInternalFormat(gl),
                        "the mapping itself refuses 0x" + Integer.toHexString(gl));
            }
        }
        assertEquals(TargetFormatClass.RGBA8_UNORM, VulkanColorFormat.forRequest(-1));
        for (TargetFormatClass formatClass : TargetFormatClass.values()) {
            assertTrue(formatClass.bytesPerPixel() > 0);
            assertTrue(formatClass.vkFormat() > 0);
        }
    }

    @Test
    void theRebuildRuleTruthTableIsExhaustive() {
        for (boolean sameSize : new boolean[] {true, false}) {
            for (boolean sameMode : new boolean[] {true, false}) {
                for (TargetFormatClass current : TargetFormatClass.values()) {
                    for (TargetFormatClass next : TargetFormatClass.values()) {
                        boolean expected = !sameSize || !sameMode || current != next;
                        assertEquals(expected, GllessFrameTarget.facet$pairRebuildNeeded(
                                        sameSize, sameMode, current, next),
                                sameSize + "/" + sameMode + "/" + current + "->" + next);
                    }
                }
            }
        }
    }

    @Test
    void everyColourClassNameParsesAndEveryDepthNameRefuses() {
        for (TargetFormatClass formatClass : TargetFormatClass.values()) {
            TargetFormatClass parsed = Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass(
                    formatClass.name());
            if (formatClass.isDepth()) {
                assertNull(parsed, formatClass + " is not a colour class");
            } else {
                assertEquals(formatClass, parsed);
                assertEquals(formatClass, Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass(
                        formatClass.name().toLowerCase(java.util.Locale.ROOT)));
            }
        }
        assertEquals(TargetFormatClass.RGBA16_FLOAT,
                Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass(" RGBA16_FLOAT "),
                "surrounding whitespace is trimmed, like the other facet properties");
        assertNull(Lane2ImmediateRecorder.facet$parseForcedTargetFormatClass("RGBA16"));
    }

    @Test
    void thePipelineKeyFoldSeparatesEveryClassOrdinal() {
        long key = 0x0F0F_0F0F_0F0F_0F0FL;
        java.util.Set<Long> folded = new java.util.HashSet<>();
        for (TargetFormatClass formatClass : TargetFormatClass.values()) {
            long value = Lane2ImmediateRecorder.facet$pipelineKey(key, formatClass.ordinal());
            assertTrue(folded.add(value), "class " + formatClass + " shares a folded pipeline key");
            assertEquals(value, Lane2ImmediateRecorder.facet$pipelineKey(key, formatClass.ordinal()),
                    "the fold is deterministic for " + formatClass);
        }
        assertEquals(key, Lane2ImmediateRecorder.facet$pipelineKey(key, 0),
                "ordinal 0 is the default class and folds to identity");
    }

    @Test
    void thePassVariantKeySeparatesDepthFormatToo() {
        long base = Lane2ImmediateRecorder.facet$immediateTargetKey(37, 1, 130);
        assertNotEquals(base, Lane2ImmediateRecorder.facet$immediateTargetKey(37, 1, 129),
                "the depth format is part of the variant key");
        assertNotEquals(base, Lane2ImmediateRecorder.facet$immediateTargetKey(37, 1, 0));
        java.util.Set<Long> keys = new java.util.HashSet<>();
        for (int count = 1; count <= 8; count++) {
            for (TargetFormatClass formatClass : TargetFormatClass.values()) {
                assertTrue(keys.add(Lane2ImmediateRecorder.facet$immediateTargetKey(
                                formatClass.vkFormat(), count, 130)),
                        "count " + count + " class " + formatClass + " collides");
            }
        }
    }

    private static String gllessSource() throws IOException {
        return Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java"));
    }

    /** A slice of one method, from its signature, long enough to cover the lines this pin reads. */
    private static String methodSlice(String source, String signature, int length) {
        int start = source.indexOf(signature);
        assertTrue(start >= 0, "cannot find " + signature);
        return source.substring(start, Math.min(source.length(), start + length));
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
