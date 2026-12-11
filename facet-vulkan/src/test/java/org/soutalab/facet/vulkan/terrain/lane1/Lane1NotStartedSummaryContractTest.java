package org.soutalab.facet.vulkan.terrain.lane1;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * The terminal VERIFY line's lane-1 key set (glprobe evolution stage 1, design
 * section 4.4): a run whose terrain frontend never started used to print a short
 * {@code lane1 sections=0 (not started)} form that omitted every key the line's
 * readers key on - {@code refusedUploads}, {@code axisUsed} and the rest were not
 * zero in such a run, they were unreadable (the E7-generation absence this section
 * exists to close). These tests pin the fixed form: the not-started summary
 * carries the started summary's exact key set with zero values and names the
 * absence at the end, and the backend adapter's null branch is wired to it.
 */
final class Lane1NotStartedSummaryContractTest {

    /** The started summary's keys, in emission order: the draw stage's segment, then the frontend's. */
    private static final String[] STARTED_KEYS = {
            "sections", "visible", "lastPassQuads", "axisBytes", "generalBytes", "auxBytes",
            "blockEntities", "sections", "axisUsed", "generalUsed", "auxUsed", "refusedUploads",
            "refusedAxis", "refusedGeneral", "refusedAux", "refusedCap", "atlasCells", "texCells"};

    @Test
    void notStartedSummaryCarriesEveryStartedKeyAtZero() {
        String summary = Lane1TerrainFrontend.NOT_STARTED_SUMMARY;

        Set<String> keys = new TreeSet<>();
        Matcher matcher = Pattern.compile("([A-Za-z]+)=").matcher(summary);
        while (matcher.find()) {
            keys.add(matcher.group(1));
        }
        assertEquals(new TreeSet<>(java.util.Arrays.asList(STARTED_KEYS)), keys,
                "the not-started form's key set is the started form's key set: " + summary);
        for (String key : STARTED_KEYS) {
            assertTrue(summary.contains(key + "=0"),
                    "every value is zero in a run that never started: " + key + " in " + summary);
        }
        assertTrue(summary.endsWith("(lane1 not started)"),
                "the absence is named at the end instead of the keys missing: " + summary);
    }

    /**
     * The wiring, executed (issue #451 conversion; was a source-string pin): an adapter whose
     * lane1 frontend never started prints the fixed key set at the head of its diagnostics
     * summary, not a short form that drops the readers' keys. The adapter is allocated without
     * its constructor - that needs a live VulkanContext - leaving lane1 null, which is exactly
     * the not-started state under test; every other field the summary reads is a zero counter.
     */
    @Test
    void adapterNullBranchPrintsTheFixedForm() throws Exception {
        org.soutalab.facet.vulkan.VulkanBackendAdapter adapter =
                org.soutalab.facet.vulkan.TestInstances.allocate(
                        org.soutalab.facet.vulkan.VulkanBackendAdapter.class);
        String summary = adapter.facet$lane1DiagnosticsSummary();
        assertTrue(summary.startsWith(Lane1TerrainFrontend.NOT_STARTED_SUMMARY),
                "the adapter's lane1 == null branch prints the fixed key set: " + summary);
    }
}
