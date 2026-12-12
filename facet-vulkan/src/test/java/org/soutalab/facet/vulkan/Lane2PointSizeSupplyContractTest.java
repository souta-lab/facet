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
 * The Lane 2 point-size supply (R-328): a point batch is rasterized at the size it asked
 * OpenGL for, not at the 1.0 the colour family's records shaders used to write.
 * <p>
 * The size travels per group: the accept path captures the offer's raw GL_POINT_SIZE onto
 * the group it opens (and splits a group whose open size another point offer does not
 * match), and the push block writer clamps that raw value to the device's effective range
 * - the same clamp the direct route applies to its push constant - into the record pad's
 * x at offset 208, where the two colour records vertex shaders read it as
 * {@code gl_PointSize}. The guest never writes {@code gl_PointSize} on this path (Lane 2
 * batches are fixed-function captures; a guest program's own point size is Lane 3's), so
 * the supply is unconditional: there is no per-program distinction to make.
 * <p>
 * The narrowed tally's meaning moved with the supply: a batch counts as narrowed only
 * when the clamp still moves its ask, so an in-range ask is no longer reported as drawn
 * at 1.0. These cases pin the seats that changed.
 * <p>
 * Structural pin note (AGENTS.md): the source/shader pins below cover the
 * device-bound recorder and shader seats; the clamp, split predicate, and
 * group-carried size are executed directly, exhaustively where finite.
 */
class Lane2PointSizeSupplyContractTest {

    @Test
    void aGroupCarriesTheDefaultSizeUntilOneIsStamped() {
        ImmediateGroup group = new ImmediateGroup(null, null, null,
                VulkanImmediateFormats.POSITION_COLOR, 0, 0L, null, 0L);
        assertEquals(1.0f, group.pointSize, "a group with no point batch carries the default size");
        group.pointSize = 3.0f;
        assertEquals(3.0f, group.pointSize, "the close stamps the open group's captured size");
    }

    @Test
    void sizesWithinTheTallyThresholdDoNotDiffer() {
        assertFalse(Lane2ImmediateRecorder.facet$pointSizesDiffer(2.0f, 2.0f));
        assertFalse(Lane2ImmediateRecorder.facet$pointSizesDiffer(2.0f, 2.005f),
                "a difference too small for the tally to report is too small to split a group");
        assertFalse(Lane2ImmediateRecorder.facet$pointSizesDiffer(1.0f, 1.0f));
    }

    @Test
    void sizesPastTheTallyThresholdDiffer() {
        assertTrue(Lane2ImmediateRecorder.facet$pointSizesDiffer(1.0f, 2.0f));
        assertTrue(Lane2ImmediateRecorder.facet$pointSizesDiffer(2.0f, 1.0f),
                "the comparison is symmetric: a smaller ask after a larger one splits too");
        assertTrue(Lane2ImmediateRecorder.facet$pointSizesDiffer(2.0f, 2.02f));
    }

    /**
     * The supply seat's arithmetic is the direct route's clamp, shared rather than
     * re-implemented: the range edges and the degenerate values behave exactly as the
     * push constant's do.
     */
    @Test
    void theSupplyClampIsTheDirectRoutesClamp() {
        assertEquals(2.0f, VulkanDirectGlSink.clampPointSize(2.0f, 1.0f, 255.875f),
                "an in-range ask is supplied unchanged");
        assertEquals(255.875f, VulkanDirectGlSink.clampPointSize(300.0f, 1.0f, 255.875f),
                "an ask above the device's range is supplied at the range's top");
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(0.5f, 1.0f, 255.875f),
                "an ask below the effective minimum is supplied at the minimum");
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(0.0f, 1.0f, 255.875f),
                "a non-positive ask falls back to 1.0 before the clamp");
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(Float.NaN, 1.0f, 255.875f),
                "a NaN ask falls back to 1.0 before the clamp");
        assertEquals(1.0f, VulkanDirectGlSink.clampPointSize(7.0f, 1.0f, 1.0f),
                "with largePoints off the effective range collapses and every ask is supplied as 1.0");
    }

    @Test
    void theColourRecordsShadersReadTheSuppliedSize() throws IOException {
        for (String name : new String[] {"immediate_color_records.vert", "immediate_color_fallback.vert"}) {
            String shader = Files.readString(findShader(name));
            assertTrue(shader.contains("gl_PointSize = record.u_RecordPad.x;"),
                    name + " writes the record's supplied point size");
            assertFalse(shader.contains("gl_PointSize = 1.0;"),
                    name + " no longer replaces the asked size with 1.0");
        }
    }

    @Test
    void theRecorderSuppliesThePadFromTheGroupsSize() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("push.putFloat(208, facet$recordPointSize(group));"),
                "the push block writer writes the group's clamped size at the record pad's offset");
        assertTrue(backend.contains("VulkanDirectGlSink.clampPointSize(group.pointSize,"),
                "the supply clamps through the direct route's clamp, not a second implementation");
        assertTrue(backend.contains("this.facet$pointSizeRangeMin(), this.facet$pointSizeRangeMax());"),
                "the clamp's range is the context's published effective range");
    }

    @Test
    void theAcceptPathCapturesAndSplitsOnTheSize() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("this.currentGroupPointSize = offerPointSize;"),
                "the group open captures the offer's raw size");
        assertTrue(backend.contains("group.pointSize = this.currentGroupPointSize;"),
                "the group close stamps the captured size onto the group");
        assertTrue(backend.contains("|| facet$pointSizesDiffer(this.currentGroupPointSize, offerPointSize)"),
                "the split predicate refuses a merge across point sizes");
        assertTrue(backend.contains("&& !facet$pointSizesDiffer(this.currentGroupPointSize, offerPointSize)"),
                "the fast-merge predicate compares the size too");
    }

    @Test
    void theTallyComparesTheAskAgainstTheClampedDrawnSize() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("float drawnSize = VulkanDirectGlSink.clampPointSize(askedSize,"),
                "the tally's drawn size is the clamped supply, not the old fixed 1.0");
        assertTrue(backend.contains("if (Math.abs(askedSize - drawnSize) > 0.01F) {"),
                "a batch counts as narrowed only when the clamp still moves its ask");
    }

    @Test
    void thePushBlockKeyCoversTheSize() throws IOException {
        String backend = read(BACKEND);
        assertTrue(backend.contains("Float.floatToRawIntBits(group.pointSize)"),
                "the memoised push block is keyed by the size, so groups that differ only in size "
                        + "do not share a cached block");
    }

    @Test
    void clampMatchesTheRangeOracleAcrossAsksAndRanges() {
        float[][] ranges = {{1.0f, 1.0f}, {1.0f, 255.875f}, {2.0f, 8.0f}, {0.5f, 4.0f}};
        float[] asks = {Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                -3.0f, 0.0f, 0.25f, 0.5f, 1.0f, 2.0f, 4.0f, 8.0f, 300.0f};
        for (float[] range : ranges) {
            for (float ask : asks) {
                float sanitized = (!(ask > 0.0f) || Float.isInfinite(ask)) ? 1.0f : ask;
                float expected = Math.min(Math.max(sanitized, range[0]), range[1]);
                assertEquals(expected, VulkanDirectGlSink.clampPointSize(ask, range[0], range[1]),
                        "ask " + ask + " in range [" + range[0] + ", " + range[1] + "]");
            }
        }
    }

    @Test
    void differPredicateIsTheTallyThresholdExactly() {
        for (float base : new float[] {0.5f, 1.0f, 2.0f, 17.25f}) {
            assertFalse(Lane2ImmediateRecorder.facet$pointSizesDiffer(base, base + 0.009f));
            assertTrue(Lane2ImmediateRecorder.facet$pointSizesDiffer(base, base + 0.011f));
            assertTrue(Lane2ImmediateRecorder.facet$pointSizesDiffer(base + 0.011f, base),
                    "the split predicate is symmetric");
        }
        assertTrue(Lane2ImmediateRecorder.facet$pointSizesDiffer(Float.NaN, 1.0f) == false,
                "a NaN ask never splits a group on size alone");
    }

    @Test
    void groupsCarryIndependentSizes() {
        ImmediateGroup first = new ImmediateGroup(null, null, null,
                VulkanImmediateFormats.POSITION_COLOR, 0, 0L, null, 0L);
        ImmediateGroup second = new ImmediateGroup(null, null, null,
                VulkanImmediateFormats.POSITION_COLOR, 0, 0L, null, 0L);
        first.pointSize = 5.0f;
        assertEquals(5.0f, first.pointSize);
        assertEquals(1.0f, second.pointSize,
                "stamping one group never leaks its size into another");
    }

    private static final String BACKEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";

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
        return direct;
    }

    private static Path findShader(String name) throws IOException {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (int depth = 0; depth < 4 && dir != null; depth++) {
            Path candidate = dir.resolve("src/main/shaders").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            candidate = dir.resolve("facet-vulkan/src/main/shaders").resolve(name);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            dir = dir.getParent();
        }
        throw new IOException("shader not found: " + name);
    }
}
