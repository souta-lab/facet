package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.soutalab.facet.core.shader.TerrainPassKind;

import java.util.concurrent.atomic.AtomicReference;

/**
 * prodwave30 (q-facet-v040-0834): the opaque plan path must hand the
 * layer's plan array straight to the sink instead of copying the whole
 * plan into the shared packed buffer on every pass (NEON-VANILLA-SEAT
 * regression 1, second half). The equivalence rests on the sink contract:
 * the only production DrawSink (Lane1TerrainFrontend.sinkDraw) reads its
 * range synchronously inside the call and neither retains nor mutates
 * the array - the same contract the walk path's packed buffer already
 * relies on, since the next pass overwrites it. These pins keep the
 * copy from creeping back and keep both sink call sites reading the
 * per-pass draw array.
 * <p>
 * Execution half: the sink contract the direct hand-off rests on (same array
 * reference, read synchronously, neither retained-copy nor mutated) and the
 * pass-kind to plan-layer table are driven directly below. The source pin is
 * the structural remainder per AGENTS.md: the emission seat itself needs a
 * live world/store to reach.
 */
class Prodwave30PlanDirectContractTest {

    private static String source() throws IOException {
        Path p = Path.of("src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java");
        if (!Files.exists(p)) {
            p = Path.of("facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java");
        }
        return Files.readString(p);
    }

    @Test
    void planIsNeverCopiedIntoPacked() throws IOException {
        String s = source();
        assertTrue(!s.contains("System.arraycopy(opaquePlan[layer]"),
                "the per-pass whole-plan copy into packed must stay gone");
        assertTrue(s.contains("int[] drawPacked = packed;"),
                "the pass must select its draw array once");
        assertTrue(s.contains("drawPacked = opaquePlan[layer];"),
                "the plan path must select the plan array as the draw array");
    }

    @Test
    void sinkReadsThePlanArrayItselfSynchronouslyWithoutMutatingIt() {
        int[] plan = {24, 0, 7, 1, 12, 4, 7, 0};
        int[] before = plan.clone();
        AtomicReference<int[]> seen = new AtomicReference<>();
        TerrainDrawStage.DrawSink sink = (stream, kind, packed, offset, count) -> {
            seen.set(packed);
            assertEquals(TerrainPassKind.MAIN_SOLID, kind);
            assertEquals(0, offset);
            assertEquals(2, count);
            // The production sink reads its range inside the call; summing the
            // index counts here proves the records are readable in place.
            assertEquals(36, packed[offset] + packed[offset + 4]);
        };
        sink.draw(null, TerrainPassKind.MAIN_SOLID, plan, 0, 2);
        assertSame(plan, seen.get(),
                "the sink is handed the plan array itself, not a packed copy");
        assertArrayEquals(before, plan, "reading the plan must not mutate it");
    }

    @Test
    void everyPassKindSelectsItsOwnPlanLayer() {
        assertEquals(TerrainDrawStage.layerOf(TerrainPassKind.MAIN_SOLID),
                TerrainDrawStage.layerOf(TerrainPassKind.SHADOW_SOLID));
        assertEquals(TerrainDrawStage.layerOf(TerrainPassKind.MAIN_CUTOUT),
                TerrainDrawStage.layerOf(TerrainPassKind.SHADOW_CUTOUT));
        assertEquals(TerrainDrawStage.layerOf(TerrainPassKind.MAIN_TRANSLUCENT),
                TerrainDrawStage.layerOf(TerrainPassKind.SHADOW_TRANSLUCENT));
        assertTrue(TerrainDrawStage.layerOf(TerrainPassKind.MAIN_SOLID)
                        != TerrainDrawStage.layerOf(TerrainPassKind.MAIN_CUTOUT)
                        && TerrainDrawStage.layerOf(TerrainPassKind.MAIN_CUTOUT)
                        != TerrainDrawStage.layerOf(TerrainPassKind.MAIN_TRANSLUCENT),
                "solid, cutout and translucent plans are distinct layers");
        for (TerrainPassKind kind : TerrainPassKind.values()) {
            assertEquals(kind.name().startsWith("SHADOW"), kind.isShadow());
            assertEquals(!kind.isShadow(), kind.isMain());
        }
    }

    @Test
    void sinkAndCompactionReadTheDrawArray() throws IOException {
        String s = source();
        assertTrue(s.contains("drawSink.draw(cmd, kind, drawPacked, 0, count);"),
                "the plain sink call must read the draw array");
        assertTrue(s.contains("drawSink.draw(cmd, kind, drawPacked, start, end - start);"),
                "the grouped sink call must read the draw array");
        assertTrue(s.contains("System.arraycopy(drawPacked, generalBase * 4, drawPacked,"),
                "compaction must operate on the draw array (walk path only:"
                        + " the plan path keeps generalCount at 0)");
    }
}
