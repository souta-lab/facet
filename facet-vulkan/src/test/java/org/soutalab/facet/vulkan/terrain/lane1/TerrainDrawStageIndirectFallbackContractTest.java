package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract for R-242 hardening: when an {@link TerrainDrawStage.IndirectDrawSink} reports
 * {@code canDrawIndirect() == false}, {@link TerrainDrawStage} must fall back to the CPU
 * {@link TerrainDrawStage.DrawSink} instead of issuing an indirect pass that silently drops terrain.
 */
final class TerrainDrawStageIndirectFallbackContractTest {

    @Test
    void fallsBackToCpuSinkWhenIndirectSinkReportsUnavailable() {
        TerrainSectionStore store = new TerrainSectionStore(
                new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 16));
        List<PackedAxisQuad> quads = List.of(
                PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0));
        SectionGeometry geometry = new SectionGeometry(quads, List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        store.upload(0, 0, 0, geometry, 1L);
        TerrainWorld world = new TerrainWorld(store);

        float[] coefficients = new float[FrustumPlanes.FLOAT_COUNT];
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            coefficients[plane * 4 + 3] = 1f;
        }
        FrustumPlanes openAll = FrustumPlanes.of(coefficients);

        AtomicInteger cpuDraws = new AtomicInteger();
        AtomicInteger indirectDraws = new AtomicInteger();

        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (stream, kind, packed, offset, count) -> cpuDraws.addAndGet(count));
        stage.setIndirectDrawSink(new TerrainDrawStage.IndirectDrawSink() {
            @Override
            public boolean canDrawIndirect() {
                return false;
            }

            @Override
            public void drawPass(VulkanCommandStream stream, TerrainPassKind kind, int layer) {
                indirectDraws.incrementAndGet();
            }
        });
        stage.armIndirect(0);

        VulkanCommandStream dummy = new VulkanCommandStream() {
            @Override public long nativeCommandBuffer() { return 1L; }
            @Override public void beginRendering(ActiveRenderTargets targets) {}
            @Override public void endRendering() {}
            @Override public void bindTerrainProgram(TerrainStageProgram program) {}
            @Override public int frameSlot() { return 0; }
            @Override public long frameId() { return 1L; }
        };

        TerrainStageProgram program = new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty());
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);

        stage.prepareMainView(new org.soutalab.facet.core.frame.CameraPose(0, 0, 0, 0, 0), openAll, 1L);
        stage.recordTerrainPassIndirect(dummy, TerrainPassKind.MAIN_SOLID, program, targets);

        assertEquals(0, indirectDraws.get(), "unavailable indirect sink must not be called");
        assertTrue(cpuDraws.get() > 0, "CPU fallback sink must draw the visible section");
    }
}
