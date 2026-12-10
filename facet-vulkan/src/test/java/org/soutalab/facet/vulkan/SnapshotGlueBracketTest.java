package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;

/**
 * W2-09 follow-up (q-facet-v040-1011): the {@code snapshotGlue} bracket that names the
 * drain/drop + counter-reconcile span of {@code Lane2ImmediateRecorder.captureWorldSnapshot}
 * is inclusive and report-only, so it must resolve in FramePassTimings' INSIDE table and stay
 * out of every set an instrument subtracts with - a name that entered one of those sets would
 * double-count its containment chain (the glue sits inside wpCamera, inside worldPass), the
 * kpi-8 v1 accident this family of designs exists to avoid.
 */
class SnapshotGlueBracketTest {
    private static String previousSplit;
    private static String previousMaster;

    @BeforeAll static void latchThePassSplitRouteOpen() {
        previousSplit = System.getProperty("facet.vulkan.passSplit");
        previousMaster = System.getProperty("facet.validation");
        System.setProperty("facet.vulkan.passSplit", "true");
        System.setProperty("facet.validation", "true");
    }

    @AfterAll static void restoreProperties() {
        restore("facet.vulkan.passSplit", previousSplit);
        restore("facet.validation", previousMaster);
    }

    private static void restore(String name, String previous) {
        if (previous == null) System.clearProperty(name);
        else System.setProperty(name, previous);
    }

    private static Object field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    @Test void snapshotGlueResolvesInsideOnly() throws Exception {
        String[] topLevel = (String[]) field(FramePassTimings.class, "TOP_LEVEL");
        String[] inside = (String[]) field(FramePassTimings.class, "INSIDE");
        int index = FramePassTimings.indexOfName("snapshotGlue");
        assertTrue(index >= topLevel.length,
                "snapshotGlue must resolve in the INSIDE table, got index " + index);
        assertEquals("snapshotGlue", inside[index - topLevel.length]);
        for (String top : topLevel) {
            assertNotEquals(top, "snapshotGlue",
                    "snapshotGlue must not be a top-level (subtracted) bracket");
        }
        String[][] otherBuckets = (String[][]) field(FrameBudgetTimings.class, "OTHER_BUCKETS");
        for (String[] bucket : otherBuckets) {
            for (String member : bucket) {
                assertNotEquals(member, "snapshotGlue",
                        "snapshotGlue must not join OTHER_BUCKETS (it is read by containment only)");
            }
        }
        String[] worldPassMembers = (String[]) field(FrameBudgetTimings.class, "WORLD_PASS_MEMBERS");
        for (String member : worldPassMembers) {
            assertNotEquals(member, "snapshotGlue",
                    "snapshotGlue must not join WORLD_PASS_MEMBERS (wpCamera already carries it)");
        }
    }
}
