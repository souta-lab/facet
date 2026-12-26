package org.soutalab.facet.vulkan.batch;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The plan's nine arrays are one frozen table read in lockstep by entry index, with only the
 * first {@code entryCount} slots live over the batcher's longer workspace arrays. A null or
 * short array must be refused by name at construction, not die unnamed mid-execute after
 * earlier entries already issued; fusion only reduces captured items, so entries past the
 * source count are a desync.
 */
class BatchPlanFrozenEntryContractTest {

    private static BatchPlan plan(int[] pipelines, int[] textures, boolean[] inRecord,
                                  int entryCount, int sourceItems) {
        return new BatchPlan(pipelines, new int[pipelines.length], new int[pipelines.length],
                new int[pipelines.length], new int[pipelines.length], new int[pipelines.length],
                textures, new int[pipelines.length], inRecord, entryCount, sourceItems);
    }

    @Test
    void workspaceViewWithFusedEntriesIsAccepted() {
        BatchPlan plan = plan(new int[]{7, 8, 0, 0}, new int[]{11, 22, 0, 0},
                new boolean[4], 2, 3);
        assertEquals(2, plan.entryCount());
        assertEquals(3, plan.sourceItems());
        assertEquals(8, plan.pipelineKey(1));
        assertEquals(22, plan.textureSlot(1));
    }

    @Test
    void emptyPlanIsAccepted() {
        BatchPlan plan = plan(new int[0], new int[0], new boolean[0], 0, 0);
        assertEquals(0, plan.entryCount());
    }

    @Test
    void nullArrayIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> plan(new int[]{7}, null, new boolean[1], 1, 1));
        assertTrue(e.getMessage().contains("textureSlots"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> new BatchPlan(null, new int[0], new int[0], new int[0], new int[0],
                        new int[0], new int[0], new int[0], new boolean[0], 0));
    }

    @Test
    void shortArrayIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> plan(new int[]{7, 8}, new int[]{11}, new boolean[2], 2, 2));
        assertTrue(e.getMessage().contains("textureSlots"), e.getMessage());
        assertThrows(IllegalArgumentException.class,
                () -> plan(new int[]{7, 8}, new int[]{11, 22}, new boolean[1], 2, 2));
    }

    @Test
    void negativeEntryCountIsRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> plan(new int[]{7}, new int[]{11}, new boolean[1], -1, 1));
        assertTrue(e.getMessage().contains("entryCount"), e.getMessage());
    }

    @Test
    void entriesPastSourceItemsAreRefusedByName() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> plan(new int[]{7, 8}, new int[]{11, 22}, new boolean[2], 2, 1));
        assertTrue(e.getMessage().contains("sourceItems"), e.getMessage());
    }
}
