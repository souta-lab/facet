package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contracts for the draw-path L-M bundle (DP-22, DP-23, DP-24, DP-26).
 *
 * <p>The counter and gate seats are executed directly (issue #451): the
 * discard/draw statistics are independent counters, and the font-window gate
 * is a plain boolean whose suppression count only moves when noted. The
 * remaining pins are structural: the drop path inside {@code facet$drawModelRun},
 * the VERIFY line composition and the forge122 font capture live behind a live
 * backend / another module's classpath, so their wiring is pinned by source
 * shape while the values they move are judged by execution here.
 */
class DrawPathLmContractTest {

    /** DP-22: ModelReplay.facet$drawModelRun drops unrecorded runs without success accounting. */
    @Test
    void dp22DrawModelRunDropsWithoutSuccessAccounting() throws IOException {
        String backend = readSource(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(backend.contains("long modelRunDropped;"),
                "backend declares the modelRunDropped counter");

        String modelReplay = readSource(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java");
        int start = modelReplay.indexOf("void facet$drawModelRun(ImmediateGroup group) {");
        int end = modelReplay.indexOf("private static String facet$gameCaller()", start);
        assertTrue(start >= 0 && end > start, "drawModelRun method is located");
        String body = modelReplay.substring(start, end);

        int guard = body.indexOf("if (b.modelInstances == null || bindlessBinding == null) {");
        assertTrue(guard >= 0, "null-instance / null-bindless guard exists");
        int guardReturn = body.indexOf("return;", guard);
        assertTrue(guardReturn > guard, "guard returns immediately");
        String dropBlock = body.substring(guard, guardReturn + "return;".length());

        assertTrue(dropBlock.contains("b.modelRunDropped++;"),
                "drop path increments modelRunDropped");
        assertTrue(dropBlock.contains("b.frame.retiredImmediateGroups.add(group);"),
                "drop path retires the group");
        assertTrue(dropBlock.contains("b.immediateStatistics.noteImmediateGroupsDiscarded();"),
                "drop path counts the discarded group");
        assertFalse(dropBlock.contains("postClears"),
                "drop path leaves postClears for the drain caller to process");
        assertFalse(dropBlock.contains("noteGroupDrawCount"),
                "drop path does not record group draw count");
        assertFalse(dropBlock.contains("recordedImmediateGroups"),
                "drop path does not add to recordedImmediateGroups");

        int firstSuccess = body.indexOf("b.immediateStatistics.noteGroupDrawCount();");
        assertTrue(firstSuccess > guardReturn,
                "all success accounting occurs strictly after the drop guard return");
    }

    /** DP-23: modelInstancesFailed (all 3 latch sites), modelRunDropped, and modelMissingMeshes are exposed in VERIFY. */
    @Test
    void dp23ModelFailureCountersExposedInVerify() throws IOException {
        String modelReplay = readSource(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java");
        int appendStart = modelReplay.indexOf("boolean facet$appendModelInstance(");
        int appendEnd = modelReplay.indexOf("private boolean facet$tryModelReplayFastPath(", appendStart);
        assertTrue(appendStart >= 0 && appendEnd > appendStart, "appendModelInstance is located");
        String appendBody = modelReplay.substring(appendStart, appendEnd);
        int latchCount = countOccurrences(appendBody, "b.modelInstancesFailed = true;");
        assertEquals(3, latchCount, "all three failure-injection latch sites remain in appendModelInstance");

        String diag = readSource(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java");
        int anchor = diag.indexOf("+ \" modelDrawRefusals=\" + funnel.modelDrawRefusals");
        assertTrue(anchor >= 0, "modelDrawRefusals anchor is located in BackendDiagnostics");
        String window = diag.substring(anchor, Math.min(diag.length(), anchor + 400));
        assertTrue(window.contains("+ \" modelRunDropped=\" + funnel.modelRunDropped"),
                "VERIFY exposes modelRunDropped next to modelDrawRefusals");
        assertTrue(window.contains("+ \" modelInstancesFailed=\" + funnel.modelInstancesFailed"),
                "VERIFY unconditionally exposes modelInstancesFailed next to modelDrawRefusals");
        assertTrue(window.contains("+ \" modelMissingMeshes=\" + seatOwner.modelGeometry.modelMissingMeshes()"),
                "VERIFY exposes modelMissingMeshes next to modelDrawRefusals");
    }

    /** DP-24: FacetFontGlyphCapture counts null-backend drops and non-Vulkan per-quad refusals. */
    @Test
    void dp24FontGlyphCaptureCountsDropsAndNonVulkanRefusals() throws IOException {
        String capture = readSource(
                "forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java");
        int flushStart = capture.indexOf("public static void flushBufferedQuads(FacetBackend backend) {");
        int flushEnd = capture.indexOf("private static boolean ensureBufferedCapacity(int bytes) {", flushStart);
        assertTrue(flushStart >= 0 && flushEnd > flushStart, "flushBufferedQuads is located");
        String flushBody = capture.substring(flushStart, flushEnd);

        int nonVulkan = flushBody.indexOf("} else if (backend != null) {");
        assertTrue(nonVulkan >= 0, "non-Vulkan branch is located");
        int nullBranch = flushBody.indexOf("} else if (bufferedQuadCount > 0) {", nonVulkan);
        assertTrue(nullBranch > nonVulkan, "null-backend branch is located");
        String nonVulkanBody = flushBody.substring(nonVulkan, nullBranch);
        String nullBranchBody = flushBody.substring(nullBranch, flushBody.indexOf("} catch (Throwable error) {", nullBranch));

        assertTrue(nonVulkanBody.contains("if (backend.submitImmediateBatch("),
                "non-Vulkan branch inspects submitImmediateBatch return value");
        assertTrue(nonVulkanBody.contains("takenThisFlush++"),
                "non-Vulkan branch counts accepted quads");
        assertTrue(nonVulkanBody.contains("refusedQuads += bufferedQuadCount - takenThisFlush"),
                "non-Vulkan branch accounts unaccepted quads to refusedQuads");
        assertTrue(nonVulkanBody.contains("refuse(\"flush-quad-refused\""),
                "non-Vulkan branch records flush-quad-refused");
        assertTrue(nonVulkanBody.contains("accepted += takenThisFlush"),
                "non-Vulkan branch accounts accepted quads");

        assertTrue(nullBranchBody.contains("nullBackendDroppedQuads += bufferedQuadCount"),
                "null-backend branch counts dropped quads");
        assertTrue(nullBranchBody.contains("FACET_FONT_GLYPH_REFUSED reason=flush-no-backend"),
                "null-backend branch emits first-occurrence refusal log");

        assertTrue(capture.contains("+ \" nullBackendDroppedQuads=\" + nullBackendDroppedQuads"),
                "summary exposes nullBackendDroppedQuads");
    }

    /**
     * DP-26: Font window ownership suppresses legacy glBegin. (The VERIFY exposure of the
     * suppression counter was deleted with the old census fragments at S3-b E4-b1, Neon door
     * ruling section 3.1(3); the gate and its counter are what this contract pins.)
     */
    @Test
    void dp26FontWindowOwnershipSuppressesLegacyBegin() throws IOException {
        String capture = readSource(
                "forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java");
        int openStart = capture.indexOf("private static void openWindowBody(boolean unicode) {");
        int openEnd = capture.indexOf("public static boolean fastPathAvailable() {", openStart);
        assertTrue(openStart >= 0 && openEnd > openStart, "openWindowBody is located");
        String openBody = capture.substring(openStart, openEnd);
        assertTrue(openBody.contains("DirectGlCaptureEntry.beginFontWindow();"),
                "openWindowBody raises font window ownership flag when armed");

        int closeStart = capture.indexOf("public static void closeWindow() {");
        int closeEnd = capture.indexOf("private static void reset() {", closeStart);
        assertTrue(closeStart >= 0 && closeEnd > closeStart, "closeWindow is located");
        String closeBody = capture.substring(closeStart, closeEnd);
        assertEquals(2, countOccurrences(closeBody, "DirectGlCaptureEntry.endFontWindow();"),
                "closeWindow lowers font window ownership flag on both TIMINGS and non-TIMINGS paths");

        // The door itself: the hint's legacy begin consults the entry's gate and counts a
        // suppression instead of forwarding into the converter (source-pinned - the hint class
        // is not on this module's test classpath).
        String hint = readSource(
                "forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java");
        int beginStart = hint.indexOf("public static void glLegacyBegin(int mode) {");
        int beginEnd = hint.indexOf("public static void glLegacyEnd()", beginStart);
        assertTrue(beginStart >= 0 && beginEnd > beginStart, "glLegacyBegin is located");
        String beginBody = hint.substring(beginStart, beginEnd);
        assertTrue(beginBody.contains("DirectGlCaptureEntry.isFontWindowActive()"),
                "glLegacyBegin consults the font window gate");
        assertTrue(beginBody.contains("DirectGlCaptureEntry.noteFontWindowSuppressed()"),
                "glLegacyBegin counts a suppressed begin under the gate");

        // Behavioral verification of the capture entry's ownership gate itself.
        long before = DirectGlCaptureEntry.fontWindowSuppressed();
        DirectGlCaptureEntry.beginFontWindow();
        try {
            assertTrue(DirectGlCaptureEntry.isFontWindowActive(),
                    "the gate is active inside the window");
            DirectGlCaptureEntry.noteFontWindowSuppressed();
            assertEquals(before + 1L, DirectGlCaptureEntry.fontWindowSuppressed(),
                    "a suppression under the gate is counted");
        } finally {
            DirectGlCaptureEntry.endFontWindow();
        }
        assertFalse(DirectGlCaptureEntry.isFontWindowActive(),
                "the gate is inactive after endFontWindow, so a later begin is not suppressed");
        assertEquals(before + 1L, DirectGlCaptureEntry.fontWindowSuppressed(),
                "no further suppression is counted once the window has closed");
    }

    /** DP-22/DP-23 executed: discarded and drawn are independent counters. */
    @Test
    void discardedAndDrawnCountersMoveIndependently() {
        ImmediateStatistics stats = new ImmediateStatistics();
        assertEquals(0L, stats.immediateGroupsDiscarded());
        assertEquals(0L, stats.groupDrawCount());
        stats.noteImmediateGroupsDiscarded();
        stats.noteImmediateGroupsDiscarded();
        assertEquals(2L, stats.immediateGroupsDiscarded(),
                "each dropped run counts one discard");
        assertEquals(0L, stats.groupDrawCount(),
                "a discard records no group draw count - the DP-22 contract");
        stats.noteGroupDrawCount();
        assertEquals(1L, stats.groupDrawCount());
        assertEquals(2L, stats.immediateGroupsDiscarded(),
                "a successful draw does not un-count earlier discards");
        ImmediateStatistics fresh = new ImmediateStatistics();
        assertEquals(0L, fresh.immediateGroupsDiscarded(),
                "counters are per-instance, not shared statics");
        assertEquals(0L, fresh.groupDrawCount());
    }

    /** DP-26 executed: the font gate is a boolean, not a nesting counter. */
    @Test
    void fontWindowGateIsBooleanAndCountsOnlyNotedSuppressions() {
        long before = DirectGlCaptureEntry.fontWindowSuppressed();
        DirectGlCaptureEntry.endFontWindow();
        assertFalse(DirectGlCaptureEntry.isFontWindowActive(),
                "closing an unopened window is harmless and stays closed");
        DirectGlCaptureEntry.beginFontWindow();
        DirectGlCaptureEntry.beginFontWindow();
        try {
            assertTrue(DirectGlCaptureEntry.isFontWindowActive());
            assertEquals(before, DirectGlCaptureEntry.fontWindowSuppressed(),
                    "opening the window counts no suppression by itself");
            DirectGlCaptureEntry.noteFontWindowSuppressed();
            DirectGlCaptureEntry.noteFontWindowSuppressed();
            DirectGlCaptureEntry.noteFontWindowSuppressed();
            assertEquals(before + 3L, DirectGlCaptureEntry.fontWindowSuppressed(),
                    "each suppressed legacy begin counts exactly one");
        } finally {
            DirectGlCaptureEntry.endFontWindow();
        }
        assertFalse(DirectGlCaptureEntry.isFontWindowActive(),
                "one close ends the window even after two opens - a boolean gate,"
                        + " so closeWindow's two end paths cannot leave it stuck open");
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static String readSource(String repoRelative) throws IOException {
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
        throw new IllegalStateException("cannot locate " + repoRelative + " from " + Paths.get("").toAbsolutePath());
    }
}
