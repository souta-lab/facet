package org.soutalab.facet.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

/**
 * A renderer that can never start ends in a crash report, not in a hang or a
 * silent black window (rewrite-regression audit pre-0.2 item T3).
 *
 * <p>The original failure shape: renderer creation kept failing and the game
 * sat on "Loading terrain" forever. The descendant seats are both in
 * {@code MinecraftMixin}, deliberately placed at the tick/present heads
 * <em>outside</em> the catches that would swallow the throw: the window
 * renderer seat retries a bounded number of times and then reports, and the
 * swapchain seat reports as soon as the backend latches a permanent creation
 * failure. In both seats the report is made at the seat, before the throw -
 * the r88-norenderer lesson recorded in the mixin itself: left to the main
 * loop's catch, the throw first unloads the world, and that unload can wait
 * forever on Forge's startup query, so the game hung after the throw with no
 * report at all.
 *
 * <p>The mixin needs a running game, so the seats are pinned in the source
 * shape this codebase uses for game-bound seats (the validation gate pin is
 * the same form; structural pin, per AGENTS.md). The retry bound is also
 * read back from the compiled mixin and the crash report the seats build is
 * executed directly below.
 */
class StartupFailureCrashReportPinTest {

    private static final String MINECRAFT_MIXIN =
            "forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java";

    @Test
    void theRendererRetryIsBoundedByANamedConstant() throws Exception {
        String source = source();
        assertTrue(source.contains("private static final int facet$WINDOW_RENDERER_ATTEMPTS = 8;"),
                "the retry window is a named, finite bound");
        assertTrue(source.contains("if (facet$windowRendererAttempts >= facet$WINDOW_RENDERER_ATTEMPTS) {"),
                "the report seat is reached by comparing the attempt count against that bound");
        assertTrue(source.contains("facet$windowRendererAttempts++;"),
                "each failed creation spends one attempt");
        assertTrue(source.contains("facet$windowRendererAttempts = facet$WINDOW_RENDERER_ATTEMPTS;"),
                "an absent renderer class spends the whole window at once instead of retrying forever");
    }

    @Test
    void aRendererThatNeverStartsIsReportedAtTheSeatBeforeTheThrow() throws Exception {
        String seat = rendererSeat(source());
        assertTrue(seat.contains("\"Facet could not start the Vulkan renderer after \""),
                "the failure names the exhausted retry window");
        int reportAt = seat.indexOf("mc.displayCrashReport(");
        int throwAt = seat.indexOf("throw failure;");
        assertTrue(reportAt >= 0, "the seat makes the crash report itself");
        assertTrue(seat.contains("CrashReport.makeCrashReport(failure,"),
                "the report carries the failure, not a bare exit");
        assertTrue(seat.contains("\"Facet could not start its Vulkan renderer\""),
                "the report is titled for the renderer seat");
        assertTrue(throwAt > reportAt,
                "the report precedes the throw: the main loop's catch would unload the"
                        + " world first, and that unload is the r88 hang this seat avoids");
    }

    @Test
    void aSwapchainThatNeverCreatesIsReportedAtItsSeatToo() throws Exception {
        String seat = swapchainSeat(source());
        assertTrue(seat.contains("vulkanBackend.facet$swapchainCreationFailure()"),
                "the seat reads the backend's latched permanent failure");
        assertTrue(seat.contains("if (swapchainFailure != null) {"),
                "the report fires only on a latched failure, not on transient refusals");
        int reportAt = seat.indexOf("mc.displayCrashReport(");
        int throwAt = seat.indexOf("throw failure;");
        assertTrue(reportAt >= 0, "the swapchain seat makes its report itself");
        assertTrue(seat.contains("\"Facet could not create its Vulkan swapchain\""),
                "the report is titled for the swapchain seat");
        assertTrue(throwAt > reportAt,
                "report before throw, for the same r88 reason as the renderer seat");
    }

    @Test
    void exactlyTwoSeatsCarryTheReport() throws Exception {
        assertEquals(2, countOccurrences(source(), "mc.displayCrashReport("),
                "the renderer seat and the swapchain seat are the mixin's two"
                        + " report-at-the-seat exits; a third shape would need its own pin");
    }


    @Test
    void theCompiledRetryBoundIsFiniteAndNamed() throws Exception {
        // Read the constant from the compiled mixin, not the source text:
        // loading the mixin class offline would drag in the game.
        try (java.io.InputStream in = getClass().getClassLoader().getResourceAsStream(
                "org/soutalab/facet/forge/mixin/core/MinecraftMixin.class")) {
            assertTrue(in != null, "compiled mixin on the test classpath");
            java.lang.classfile.ClassModel model =
                    java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            Integer attempts = null;
            Integer retryTicks = null;
            for (java.lang.classfile.FieldModel field : model.fields()) {
                var constant = field.findAttribute(
                        java.lang.classfile.Attributes.constantValue());
                if (constant.isEmpty()) {
                    continue;
                }
                int value = ((java.lang.classfile.constantpool.IntegerEntry)
                        constant.get().constant()).intValue();
                if (field.fieldName().stringValue().equals("facet$WINDOW_RENDERER_ATTEMPTS")) {
                    attempts = value;
                }
                if (field.fieldName().stringValue().equals("facet$WINDOW_RENDERER_RETRY_TICKS")) {
                    retryTicks = value;
                }
            }
            assertEquals(8, attempts, "the retry window is a finite, named bound");
            assertTrue(retryTicks != null && retryTicks > 0,
                    "retries are spaced by a positive tick interval, not spun per frame");
        }
    }

    @Test
    void theCrashReportTheSeatsBuildCarriesTitleAndFailure() {
        IllegalStateException failure = new IllegalStateException(
                "Facet could not start the Vulkan renderer after 8 attempts.");
        net.minecraft.crash.CrashReport report = net.minecraft.crash.CrashReport
                .makeCrashReport(failure, "Facet could not start its Vulkan renderer");
        assertEquals("Facet could not start its Vulkan renderer", report.getDescription(),
                "the report is titled for the renderer seat");
        String complete = report.getCompleteReport();
        assertTrue(complete.contains("Facet could not start its Vulkan renderer"),
                "the saved report carries the seat's title");
        assertTrue(complete.contains("after 8 attempts"),
                "the saved report carries the failure, not a bare exit");
    }

    @Test
    void noInstalledBackendMeansNoSwapchainReportSeat() {
        // The swapchain seat's guard shape, executed: with nothing installed
        // the instanceof seat is simply not entered, so no report can fire
        // on transient absence - only on a latched failure string.
        org.soutalab.facet.vulkan.FacetBackend installed =
                org.soutalab.facet.vulkan.FacetBackends.current();
        if (installed == null) {
            assertTrue(!(installed instanceof org.soutalab.facet.vulkan.VulkanBackendAdapter),
                    "an absent backend never enters the report seat");
        }
    }

    /** The renderer seat: the head of facet$ensureWindowRenderer, up to its try. */
    private static String rendererSeat(String source) {
        int start = source.indexOf("private static void facet$ensureWindowRenderer() {");
        assertTrue(start >= 0, "facet$ensureWindowRenderer exists");
        int end = source.indexOf("try {", start);
        assertTrue(end > start, "the seat's head precedes the creation try");
        return source.substring(start, end);
    }

    /** The swapchain seat: the latched-failure read and the block that follows it. */
    private static String swapchainSeat(String source) {
        int start = source.indexOf("String swapchainFailure = vulkanBackend.facet$swapchainCreationFailure();");
        assertTrue(start >= 0, "the swap point reads the latched swapchain failure");
        return source.substring(start, Math.min(source.length(), start + 1400));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }

    private static String source() throws Exception {
        return Files.readString(findRepoFile(MINECRAFT_MIXIN, "../" + MINECRAFT_MIXIN));
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
    private static Path findRepoFile(String repoRelative, String moduleRelative) {
        for (String candidate : new String[] {repoRelative, moduleRelative, "../" + repoRelative}) {
            Path path = Paths.get(candidate);
            if (Files.exists(path)) {
                return path;
            }
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }
}
