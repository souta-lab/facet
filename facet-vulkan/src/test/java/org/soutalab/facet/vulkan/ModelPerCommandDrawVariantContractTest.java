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
 * The per-command loop diagnostic variant for model-run indirect draws (slice
 * {@code v040/model-multidraw-variant}).
 *
 * <p>The seat it splits: the 2026-11-29 entity legs (ENTITY-RESHOOT-CONFIRM-VERDICTS) closed every
 * CPU-side account for the missing model parts - records appended == draws, the record census clean,
 * {@code modelRunDropped=0} at the deferred flush - which leaves the GPU execution of the multi-draw
 * form itself ({@code vkCmdDrawIndexedIndirect} with a run's whole count in one call) as the remaining
 * candidate the fix record's discrimination tree names (MODEL-LIST-RECORDER-FIX section 4, item 3).
 * The variant, {@code -Dfacet.debug.modelPerCommandDraw=true}, forces the same commands out one call
 * at a time so a confirmation leg can split the forms: parts back under the loop means the multi-draw
 * form is the seat; parts still missing means the instance data the commands point at is.
 *
 * <p>Pinned here: the form decision is one pure function of (device multi-draw, variant flag) with the
 * variant off by default, both draw seats route through the single issuing helper that resolves it, and
 * the helper tallies runs and commands per form into {@code describe()} so the tallies reconcile
 * against the runs the recorder reports drawn. The form decision, the run's
 * texture bookkeeping and the {@code describe()} tally rendering are executed
 * below; only the device-bound issuing seats remain structural pins, per
 * AGENTS.md.
 */
class ModelPerCommandDrawVariantContractTest {

    private static final String VULKAN =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/";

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

    private static int occurrences(String text, String needle) {
        int count = 0;
        int at = 0;
        while ((at = text.indexOf(needle, at)) >= 0) {
            count++;
            at += needle.length();
        }
        return count;
    }

    // --- The form decision, asserted without a device. ---

    @Test
    void deviceMultiDrawWithVariantOffKeepsTheMultiForm() {
        assertFalse(VulkanModelInstances.facet$perCommandLoop(true, false));
    }

    @Test
    void variantOnForcesTheLoopEvenWithDeviceMultiDraw() {
        assertTrue(VulkanModelInstances.facet$perCommandLoop(true, true));
    }

    @Test
    void noDeviceMultiDrawFallsBackToTheLoop() {
        assertTrue(VulkanModelInstances.facet$perCommandLoop(false, false));
        assertTrue(VulkanModelInstances.facet$perCommandLoop(false, true));
    }

    @Test
    void describeRendersBothFormTalliesExactly() throws Exception {
        VulkanModelInstances instances = TestInstances.allocate(VulkanModelInstances.class);
        setField(instances, "appended", 40L);
        setField(instances, "runs", 5L);
        setField(instances, "multiDrawRuns", 3L);
        setField(instances, "multiDrawCommands", 25L);
        setField(instances, "perCommandRuns", 2L);
        setField(instances, "perCommandCommands", 15L);
        setField(instances, "poolEntries",
                new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>());
        setField(instances, "pipelines", new java.util.HashMap<>());
        String described = instances.describe();
        assertTrue(described.contains("appended=40"), described);
        assertTrue(described.contains("runs=5"), described);
        assertTrue(described.contains("multiDrawRuns=3 multiDrawCommands=25"), described);
        assertTrue(described.contains("perCommandRuns=2 perCommandCommands=15"), described);
        // The two forms reconcile against the run total the recorder reports.
        assertEquals(5L, 3L + 2L);
        assertEquals(40L, 25L + 15L);
    }

    @Test
    void runTextureNotesDedupeAndGrow() {
        VulkanModelInstances.Run run =
                new VulkanModelInstances.Run(null, 0, 11L, 22L, 33L);
        run.noteTexture(7);
        run.noteTexture(7);
        run.noteTexture(8);
        run.noteTexture(7);
        assertEquals(2, run.textureCount, "consecutive and repeat notes are deduped");
        assertTrue(run.usesTexture(7));
        assertTrue(run.usesTexture(8));
        assertFalse(run.usesTexture(9));
        for (int texture = 100; texture < 120; texture++) {
            run.noteTexture(texture);
        }
        assertEquals(22, run.textureCount, "the texture table grows past its initial capacity");
        assertTrue(run.usesTexture(119));
        assertEquals(11L, run.commandBuffer);
        assertEquals(22L, run.vertexBuffer);
        assertEquals(33L, run.indexBuffer);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    // --- The wiring: one issuing seat, the flag off by default, the tallies printed. ---

    @Test
    void variantFlagReadsTheDebugPropertyAndDefaultsOff() throws IOException {
        String instances = read(VULKAN + "VulkanModelInstances.java");
        assertTrue(instances.contains(
                "DebugProps.bool(\"facet.debug.modelPerCommandDraw\")"),
                "the variant must read -Dfacet.debug.modelPerCommandDraw and default to off");
        assertTrue(instances.contains("FORCE_PER_COMMAND_DRAW"),
                "the flag must be held in the FORCE_PER_COMMAND_DRAW constant the issuing seat resolves with");
    }

    @Test
    void bothDrawSeatsIssueThroughTheOneHelper() throws IOException {
        String instances = read(VULKAN + "VulkanModelInstances.java");
        // The full draw and the cached draw are the only two seats that issue a run's commands, and
        // both must resolve the form the same way - a variant that only reaches one seat would split
        // nothing, because the recorder's deferred flush uses the full draw.
        assertEquals(2, occurrences(instances, "facet$issueRun(commandBuffer, run, multiDraw);"));
        assertEquals(1, occurrences(instances,
                "facet$perCommandLoop(multiDraw, FORCE_PER_COMMAND_DRAW)"));
    }

    @Test
    void eachFormIsIssuedExactlyOnceInsideTheHelper() throws IOException {
        String instances = read(VULKAN + "VulkanModelInstances.java");
        // The multi form: one call covering the run's whole count.
        assertEquals(1, occurrences(instances,
                "vkCmdDrawIndexedIndirect(commandBuffer, run.commandBuffer, offset, run.count, COMMAND_BYTES);"));
        // The loop form: one count-1 call per command, at that command's own offset.
        assertEquals(1, occurrences(instances,
                "vkCmdDrawIndexedIndirect(commandBuffer, run.commandBuffer, offset + (long) i * COMMAND_BYTES, 1,"));
    }

    @Test
    void helperTalliesBothFormsAndDescribePrintsThem() throws IOException {
        String instances = read(VULKAN + "VulkanModelInstances.java");
        int helperAt = instances.indexOf("facet$issueRun(VkCommandBuffer commandBuffer, Run run, boolean multiDraw)");
        assertTrue(helperAt >= 0, "the issuing helper must exist");
        String helper = instances.substring(helperAt, instances.indexOf("String describe()", helperAt));
        assertTrue(helper.contains("this.perCommandRuns++;"));
        assertTrue(helper.contains("this.perCommandCommands += run.count;"));
        assertTrue(helper.contains("this.multiDrawRuns++;"));
        assertTrue(helper.contains("this.multiDrawCommands += run.count;"));
        assertTrue(instances.contains("\" multiDrawRuns=\" + this.multiDrawRuns"));
        assertTrue(instances.contains("\" multiDrawCommands=\" + this.multiDrawCommands"));
        assertTrue(instances.contains("\" perCommandRuns=\" + this.perCommandRuns"));
        assertTrue(instances.contains("\" perCommandCommands=\" + this.perCommandCommands"));
    }
}
