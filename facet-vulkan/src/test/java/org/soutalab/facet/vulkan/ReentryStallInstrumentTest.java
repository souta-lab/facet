package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Item 675 candidate 0, the instrument-first step: the same-JVM re-entry stall's second phase sat inside
 * {@code VulkanContext.freeMemory} during the head of {@code facet$deleteSettled()}, after the device had
 * already been settled idle, and nothing in the log could say which segment stalled, which free was slow, or
 * how large it was. These tests pin the two instruments that separate that on the next leg: the slow-free
 * record in {@code freeMemory} and the per-segment brackets over the teardown head.
 * <p>
 * What this proves: the wiring's shape - the timing wraps the native call, the print is threshold-gated, the
 * brackets close in dependency order. It does not prove a driver stalls a free; that is the reproduction
 * leg's measurement (procedure fixed in the item 675 record).
 */
class ReentryStallInstrumentTest {

    /** freeMemory times the native call and records only a slow one, with the freed size and the slow totals. */
    @Test
    void freeMemoryRecordsOnlySlowCallsWithSizeAndTotals() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java"));
        int free = source.indexOf("public static void freeMemory(");
        assertTrue(free >= 0, "freeMemory is declared");
        String body = source.substring(free, free + 2600);
        int remove = body.indexOf("LIVE_ALLOCATIONS.remove(");
        int timed = body.indexOf("vkFreeMemory(device, memory, null);");
        int gate = body.indexOf("if (took > SLOW_FREE_MEMORY_NANOS) {");
        assertTrue(remove >= 0 && remove < timed,
                "the allocation is still untracked before the native free, as before the instrument");
        assertTrue(timed >= 0 && gate > timed, "the slow gate reads the span the native call took");
        assertTrue(body.contains("FACET_FREE_MEMORY_SLOW"), "the slow record carries its marker");
        assertTrue(body.contains("\" size=\""), "the record names the freed allocation's size");
        assertTrue(body.contains("slowCalls=") && body.contains("slowTotalMillis=")
                        && body.contains("slowWorstMillis="),
                "the record carries the cumulative slow count, total and worst");
        assertTrue(source.contains("SLOW_FREE_MEMORY_NANOS = 50_000_000L"),
                "the threshold is the frame boundary's 50 ms slow threshold");
    }

    /** The teardown head is bracketed segment by segment, in the sequence's own dependency order. */
    @Test
    void deleteSettledHeadIsBracketedBySegment() throws IOException {
        String source = Files.readString(findRepoFile(
                "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java"));
        int settled = source.indexOf("void facet$deleteSettled() {");
        assertTrue(settled >= 0, "the release sequence is declared");
        String head = source.substring(settled, settled + 9000);
        int indirect = head.indexOf("facet$deleteSegment(\"indirect\"");
        int drawRecords = head.indexOf("facet$deleteSegment(\"drawRecords\"");
        int modelInstances = head.indexOf("facet$deleteSegment(\"modelInstances\"");
        int nativePass = head.indexOf("facet$deleteSegment(\"nativePass\"");
        // Stage 5 stage 3 re-pin (count unchanged): the textureArray segment left the sequence
        // with the deleted per-backend texture array - the bindless binding is the context's to
        // delete, not a backend segment - so the head now closes at nativePass and no
        // textureArray bracket may reappear here.
        int textureArray = head.indexOf("facet$deleteSegment(\"textureArray\"");
        assertTrue(indirect >= 0 && indirect < drawRecords && drawRecords < modelInstances
                        && modelInstances < nativePass && textureArray < 0,
                "the head's brackets close in order: indirect, drawRecords, modelInstances, nativePass");
        int windowExit = head.indexOf("if (this.windowOwned) {");
        int releaseWorld = head.indexOf("facet$deleteSegment(\"releaseWorldResources\"");
        assertTrue(windowExit >= 0 && releaseWorld > windowExit,
                "the window-owned exit's world release is bracketed inside its branch");
        assertTrue(source.contains("FACET_DELETE_SETTLED_SLOW"),
                "a slow segment names itself under its marker");
        assertTrue(source.contains("took > 50_000_000L"),
                "the bracket threshold is the frame boundary's 50 ms slow threshold");
    }

    /** A fast segment is silent and returns the instant the next segment starts from. */
    @Test
    void fastSegmentPrintsNothingAndReturnsAFreshStart() {
        String printed = captureStdout(() -> {
            long started = System.nanoTime();
            long next = VulkanBackendAdapter.facet$deleteSegment("indirect", started);
            assertTrue(next >= started, "the next segment starts no earlier than this one did");
        });
        assertFalse(printed.contains("FACET_DELETE_SETTLED_SLOW"),
                "a segment under the threshold prints nothing");
    }

    /** A segment past the 50 ms threshold names itself under the marker, with its millis. */
    @Test
    void slowSegmentPrintsItsMarkerLine() {
        String printed = captureStdout(() -> {
            long started = System.nanoTime() - 60_000_000L;
            long next = VulkanBackendAdapter.facet$deleteSegment("drawRecords", started);
            assertTrue(next > started);
        });
        assertTrue(printed.contains("FACET_DELETE_SETTLED_SLOW segment=drawRecords millis="),
                "the slow record names the segment: " + printed);
    }

    /** The slow-free threshold is the frame boundary's 50 ms, read from the constant itself. */
    @Test
    void slowFreeThresholdIsFiftyMillis() throws Exception {
        java.lang.reflect.Field threshold =
                VulkanContext.class.getDeclaredField("SLOW_FREE_MEMORY_NANOS");
        threshold.setAccessible(true);
        assertEquals(50_000_000L, threshold.getLong(null));
    }

    private static String captureStdout(Runnable body) {
        PrintStream original = System.out;
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        System.setOut(new PrintStream(buffer, true, StandardCharsets.UTF_8));
        try {
            body.run();
        } finally {
            System.setOut(original);
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    /** Test working directories differ between the module gate and a repo-root run; both shapes are tried. */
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
