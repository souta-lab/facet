package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.geometry.GeneralQuad;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.vulkan.SectionQuadCensus;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TerrainDrawStageTest {

    /** A frustum that contains everything: every plane is (0,0,0,1). */
    private static FrustumPlanes allInside() {
        float[] coefficients = new float[FrustumPlanes.FLOAT_COUNT];
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            coefficients[plane * 4 + 3] = 1f;
        }
        return FrustumPlanes.of(coefficients);
    }

    /** A frustum that only keeps x >= 0. */
    private static FrustumPlanes xPositive() {
        float[] coefficients = new float[FrustumPlanes.FLOAT_COUNT];
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            coefficients[plane * 4 + 3] = 1f;
        }
        coefficients[0] = 1f;      // left plane: x >= 0
        coefficients[3] = 0f;
        return FrustumPlanes.of(coefficients);
    }

    private static final class FakeStream implements VulkanCommandStream {
        final List<String> calls = new ArrayList<>();

        @Override
        public long nativeCommandBuffer() {
            return 42L;
        }

        @Override
        public void beginRendering(ActiveRenderTargets targets) {
            calls.add("begin");
        }

        @Override
        public void endRendering() {
            calls.add("end");
        }

        @Override
        public void bindTerrainProgram(TerrainStageProgram program) {
            calls.add(program.generalStream() ? "bind:general" : "bind");
        }

        @Override
        public int frameSlot() {
            return 0;
        }

        @Override
        public long frameId() {
            return 0L;
        }
    }

    private static TerrainStageProgram program() {
        return new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty());
    }

    private static TerrainWorld worldWithTwoSections() {
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        List<PackedAxisQuad> quads = List.of(
                PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0),
                PackedAxisQuad.of(1, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0));
        SectionGeometry geometry = new SectionGeometry(quads, List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        store.upload(0, 0, 0, geometry, 1L);
        store.upload(-2, 0, 0, geometry, 1L);
        return new TerrainWorld(store);
    }

    private static final class PackedDraws implements TerrainDrawStage.DrawSink {
        TerrainPassKind kind;
        int[] packed;
        int[] copy;
        int count;
        final List<int[]> groups = new ArrayList<>();

        @Override
        public void draw(VulkanCommandStream stream, TerrainPassKind kind, int[] packed,
                         int offset, int commandCount) {
            this.kind = kind;
            this.packed = packed;
            this.copy = Arrays.copyOfRange(packed, offset * 4, (offset + commandCount) * 4);
            this.count = commandCount;
            this.groups.add(new int[]{offset, commandCount});
        }
    }

    private static TerrainStageProgram programWithGeneralVariant() {
        SpirvModuleBundle bundle = SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203});
        TerrainStageProgram general = new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                bundle, AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty(), true);
        return new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                bundle, AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty(),
                false, general, org.soutalab.facet.core.shader.DepthCompareOp.DEFAULT);
    }

    @Test
    void cpuShadowSplitsSolidAxisByLightDirectionAndKeepsCutoutWhole() {
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        List<PackedAxisQuad> faces = new ArrayList<>();
        // Feed the store reversed face order so the test also exercises its bucketing.
        for (int face = 5; face >= 0; face--) {
            faces.add(PackedAxisQuad.of(0, 0, 0, face / 2, (face & 1) != 0,
                    1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0));
        }
        store.upload(0, 0, 0, new SectionGeometry(faces, faces, List.of(),
                List.of(), List.of(), List.of(), new short[0]), 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        stage.setFaceBucketCulling(true);
        stage.prepareShadowView(new CameraPose(8, 8, 8, 45, 30), allInside(), 160, 1L);

        stage.recordTerrainDrawsInScope(new FakeStream(), TerrainPassKind.SHADOW_SOLID, program());
        assertArrayEquals(new int[]{6, 0, 0, 0, 6, 2, 0, 0, 6, 5, 0, 0}, drawn.copy);

        stage.recordTerrainDrawsInScope(new FakeStream(), TerrainPassKind.SHADOW_CUTOUT, program());
        assertArrayEquals(new int[]{36, 6, 0, 0}, drawn.copy);

        stage.prepareMainView(new CameraPose(8, 8, 8, 45, 30), allInside(), 1L);
        stage.recordTerrainDrawsInScope(new FakeStream(), TerrainPassKind.MAIN_SOLID, program());
        assertArrayEquals(new int[]{36, 0, 0, 0}, drawn.copy);
    }

    @Test
    void recordEmitsOneDrawPerVisibleSectionLayer() {
        TerrainWorld world = worldWithTwoSections();
        TerrainCullStage cull = new TerrainCullStage(world);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, cull, drawn);
        stage.prepareMainView(new CameraPose(8, 70, 8, 0, 0), xPositive(), 1L);
        FakeStream stream = new FakeStream();
        ActiveRenderTargets targets = new ActiveRenderTargets(
                List.of(new ActiveRenderTargets.RenderTargetView(7L, 44,
                        ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                null, 64, 64);
        stage.recordTerrainPass(stream, TerrainPassKind.MAIN_SOLID, program(), targets);
        assertEquals(List.of("begin", "bind", "end"), stream.calls);
        assertEquals(1, drawn.count, "only the x >= 0 section survives the frustum");
        assertEquals(12, drawn.copy[0], "two quads, six vertices each");
        assertEquals(0, TerrainDrawStage.layerOf(drawn.kind));
    }

    /**
     * Method A (diagnosis T0-2): a program pair binds the axis program for the axis
     * run group and the general variant for the general group, and the sink draws
     * each group at its own offset - the two streams' fetch programs never share a
     * binding within one pass.
     */
    @Test
    void variantProgramBindsPerStreamGroup() {
        PackedAxisQuad axis = PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0,
                15, 15, 255, 0, 0, 0, 0);
        GeneralQuad general = new GeneralQuad(new float[12], 1, 0, 0, 0);
        SectionGeometry geometry = new SectionGeometry(List.of(axis), List.of(), List.of(),
                List.of(general), List.of(), List.of(), new short[0]);
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        store.upload(0, 0, 0, geometry, 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        stage.prepareMainView(new CameraPose(8, 70, 8, 0, 0), allInside(), 1L);
        FakeStream stream = new FakeStream();
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        stage.recordTerrainPass(stream, TerrainPassKind.MAIN_SOLID,
                programWithGeneralVariant(), targets);
        assertEquals(List.of("begin", "bind", "bind:general", "end"), stream.calls);
        assertEquals(2, drawn.groups.size());
        assertArrayEquals(new int[]{0, 1}, drawn.groups.get(0));
        assertArrayEquals(new int[]{1, 1}, drawn.groups.get(1));
    }

    /**
     * R-125 discriminator instrument 2 (CPU path): recording a pass over a watched
     * section leaves the issued command - firstQuad, quad count, slot - in the census,
     * read from the same packed emission the sink consumes.
     */
    @Test
    void watchedSectionCommandsAreCapturedAtEmission() {
        SectionQuadCensus.setWatchedForTest("14,3,12;13,2,13");
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        List<PackedAxisQuad> quads = List.of(
                PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0),
                PackedAxisQuad.of(1, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0));
        store.upload(14, 3, 12, new SectionGeometry(quads, List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]), 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        try {
            stage.prepareMainView(new CameraPose(8, 70, 8, 0, 0), allInside(), 1L);
            ActiveRenderTargets targets = new ActiveRenderTargets(
                    List.of(new ActiveRenderTargets.RenderTargetView(7L, 44,
                            ActiveRenderTargets.LoadOp.LOAD, ActiveRenderTargets.StoreOp.STORE)),
                    null, 64, 64);
            stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_SOLID, program(), targets);
            assertEquals(1, drawn.count);
            String summary = SectionQuadCensus.summary();
            assertTrue(summary.contains("cmds=[path=cpu l0/axis fq=0 n=2 slot=0]"), summary);
        } finally {
            SectionQuadCensus.clearSection(14, 3, 12);
            SectionQuadCensus.resetWatchedForTest();
        }
    }

    @Test
    void recordBeforePrepareThrows() {
        TerrainWorld world = worldWithTwoSections();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (cmd, kind, packed, offset, count) -> { });
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        assertThrows(IllegalStateException.class,
                () -> stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_SOLID,
                        program(), targets));
    }

    /**
     * Issue #442: the shadow distance gate (the pack's shadowDistanceRenderMul
     * resolved against the base distance, installed by the executor) culls
     * shadow sections beyond the gate - and nothing else: the ungated state
     * (undeclared) and the main pass are byte-identical to before, and a fresh
     * shadow view without an install drops the gate again.
     */
    @Test
    void shadowDistanceGateCullsOnlyTheShadowPassBeyondTheGate() {
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        List<PackedAxisQuad> quads = List.of(
                PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0),
                PackedAxisQuad.of(1, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0));
        SectionGeometry geometry = new SectionGeometry(quads, List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        store.upload(0, 0, 0, geometry, 1L);
        store.upload(10, 0, 0, geometry, 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        CameraPose origin = new CameraPose(0, 0, 0, 0, 0);
        // Keep the +Y faces lit so this fixture isolates the section distance gate.
        CameraPose shadowPose = new CameraPose(0, 0, 0, 0, 90);

        // Ungated (the undeclared state): both sections reach the shadow pass.
        stage.prepareShadowView(shadowPose, allInside(), 160.0f, 1L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.SHADOW_SOLID, program(), targets);
        assertEquals(2, drawn.count);

        // Gated at 100: the section centred ~168 blocks out is culled, the
        // near one (centre ~14 blocks out) stays.
        stage.prepareShadowView(shadowPose, allInside(), 160.0f, 2L);
        stage.prepareShadowDistanceGate(100.0f);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.SHADOW_SOLID, program(), targets);
        assertEquals(1, drawn.count);

        // The gate never touches the main pass.
        stage.prepareMainView(origin, allInside(), 3L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_SOLID, program(), targets);
        assertEquals(2, drawn.count);

        // A fresh shadow view without an install drops the gate again, so the
        // built-in path can never inherit a stale pack gate.
        stage.prepareShadowView(shadowPose, allInside(), 160.0f, 4L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.SHADOW_SOLID, program(), targets);
        assertEquals(2, drawn.count);
    }

    @Test
    void cpuVisibleCacheReusesEqualFrustumCoefficients() throws ReflectiveOperationException {
        TerrainWorld world = worldWithTwoSections();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (cmd, kind, packed, offset, count) -> { });
        var cachedFrustum = TerrainDrawStage.class.getDeclaredField("cachedFrustum");
        cachedFrustum.setAccessible(true);
        CameraPose pose = new CameraPose(0, 64, 0, 0, 0);
        FrustumPlanes first = allInside();
        stage.prepareMainView(pose, first, 1L);
        stage.recordTerrainDrawsInScope(new FakeStream(), TerrainPassKind.MAIN_SOLID, program());

        stage.prepareMainView(pose, allInside(), 2L);
        stage.recordTerrainDrawsInScope(new FakeStream(), TerrainPassKind.MAIN_SOLID, program());
        assertSame(first, cachedFrustum.get(stage));

        FrustumPlanes changed = xPositive();
        stage.prepareMainView(pose, changed, 3L);
        stage.recordTerrainDrawsInScope(new FakeStream(), TerrainPassKind.MAIN_SOLID, program());
        assertSame(changed, cachedFrustum.get(stage));
    }

    @Test
    void shadowGatherFeedsTheSinkFromTheRegistry() {
        TerrainWorld world = worldWithTwoSections();
        world.putBlockEntity(4, 64, 4, 99);
        world.putBlockEntity(-500, 64, -500, 98);
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (cmd, kind, packed, offset, count) -> { });
        FrustumPlanes frustum = xPositive();
        stage.prepareShadowView(new CameraPose(0, 64, 0, 0, 0), frustum, 160.0f, 1L);
        AtomicInteger gathered = new AtomicInteger();
        stage.gatherShadowBlockEntities(frustum, (x, y, z, type) -> {
            gathered.incrementAndGet();
            assertEquals(99, type);
        });
        assertEquals(1, gathered.get(), "only the in-frustum entity is gathered (G-7)");
        assertTrue(stage.diagnosticsSummary().contains("sections=2"));
    }

    @Test
    void generalDrawStartsAtTheSectionsRecordIndex() {
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        GeneralQuad quad = new GeneralQuad(new float[12], 1, 0, 0, 0);
        SectionGeometry fourGeneral = new SectionGeometry(List.of(), List.of(), List.of(),
                List.of(quad, quad, quad, quad), List.of(), List.of(), new short[0]);
        SectionGeometry oneGeneral = new SectionGeometry(List.of(), List.of(), List.of(),
                List.of(quad), List.of(), List.of(), new short[0]);
        store.upload(0, 0, 0, fourGeneral, 1L);
        store.upload(1, 0, 0, oneGeneral, 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        stage.prepareMainView(new CameraPose(8, 70, 8, 0, 0), allInside(), 1L);
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_SOLID, program(), targets);
        assertEquals(2, drawn.count, "one general draw per section");
        assertEquals(1, drawn.copy[3]);
        assertEquals(1, drawn.copy[7]);
        assertEquals(6, drawn.copy[4], "the second section has one quad");
        assertEquals(4, drawn.copy[5],
                "the second section's records start after the first section's four 84 B records");
    }

    @Test
    void packedEmissionPreservesOpaqueGroupingAndSortsTranslucentBackToFront() {
        PackedAxisQuad axis = PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0,
                15, 15, 255, 0, 0, 0, 0);
        GeneralQuad general = new GeneralQuad(new float[12], 1, 0, 0, 0);
        SectionGeometry geometry = new SectionGeometry(List.of(axis), List.of(axis, axis), List.of(axis),
                List.of(general, general), List.of(), List.of(general), new short[0]);
        // Use fresh slabs. Upload in reverse descriptor order so firstQuad and slot cannot be confused.
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        store.upload(1, 0, 0, geometry, 1L);
        store.upload(0, 0, 0, geometry, 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        stage.prepareMainView(new CameraPose(0, 0, 0, 0, 0), allInside(), 1L);
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_SOLID, program(), targets);
        assertArrayEquals(new int[]{
                6, 4, 0, 0,
                6, 0, 1, 0,
                12, 3, 0, 1,
                12, 0, 1, 1
        }, drawn.copy);
        int[] buffer = drawn.packed;

        stage.prepareMainView(new CameraPose(1, 0, 0, 0, 0), allInside(), 2L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets);
        // Back-to-front (issue #429 section 3): from (1, 0, 0), section (1, 0, 0)'s centre
        // is the farther one, so slot 1 emits before slot 0. Within a section the quads
        // order by centroid (BH-02): slot 1's axis quad (centroid x=16.5) is farther than
        // its general quad (x=16), so its axis run still precedes; slot 0's general quad
        // (centroid x=0) is farther than its axis quad (x=0.5), so slot 0's general run
        // now precedes its axis run.
        assertArrayEquals(new int[]{
                6, 3, 1, 0,
                6, 2, 1, 1,
                6, 5, 0, 1,
                6, 7, 0, 0
        }, drawn.copy);
        assertSame(buffer, drawn.packed, "a view change reuses the command buffer");
    }

    @Test
    void indirectPassUsesTheSinkWithoutPreparingACpuView() {
        TerrainWorld world = worldWithTwoSections();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world),
                (stream, kind, packed, offset, count) -> { throw new AssertionError("CPU draw"); });
        FakeStream commands = new FakeStream();
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        assertFalse(stage.indirectArmed(0));
        stage.setIndirectDrawSink((stream, kind, layer) -> {
            assertSame(commands, stream);
            assertEquals(TerrainPassKind.MAIN_CUTOUT, kind);
            assertEquals(1, layer);
            commands.calls.add("indirect");
        });
        stage.armIndirect(1);
        assertTrue(stage.indirectArmed(1));
        assertFalse(stage.indirectArmed(2));
        stage.recordTerrainPassIndirect(commands, TerrainPassKind.MAIN_CUTOUT, program(), targets);
        assertEquals(List.of("begin", "bind", "indirect", "end"), commands.calls);

        stage.setIndirectDrawSink(null);
        assertThrows(IllegalStateException.class,
                () -> stage.recordTerrainPassIndirect(commands, TerrainPassKind.MAIN_CUTOUT, program(), targets));
    }

    @Test
    void cullStageVisibilityMatchesTheDrawStage() {
        TerrainWorld world = worldWithTwoSections();
        TerrainCullStage cull = new TerrainCullStage(world);
        assertEquals(2, cull.visibleSections(allInside()).size());
        assertEquals(1, cull.visibleSections(xPositive()).size());
        assertEquals(10, TerrainCullStage.hiZPyramidLevels(1920, 1080));
    }

    @Test
    void opaqueCpuFallbackEmitsSectionsFrontToBackForEarlyZ() {
        TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
        List<PackedAxisQuad> quads = List.of(
                PackedAxisQuad.of(0, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0));
        SectionGeometry geometry = new SectionGeometry(quads, List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]);
        // TerrainSectionStore orders slots by key: (0,0,0)=slot 0, (5,0,0)=slot 1, (10,0,0)=slot 2.
        // Place camera at (168, 8, 8) (centre of slot 2) so slot order is strictly back-to-front.
        store.upload(10, 0, 0, geometry, 1L);
        store.upload(5, 0, 0, geometry, 1L);
        store.upload(0, 0, 0, geometry, 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        stage.setFaceBucketCulling(false);
        stage.prepareMainView(new CameraPose(168.0, 8.0, 8.0, 0f, 0f), allInside(), 1L);
        ActiveRenderTargets targets = new ActiveRenderTargets(List.of(), null, 64, 64);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_SOLID, program(), targets);
        assertEquals(3, drawn.count, "all three visible sections must emit");
        // Packed command layout: [firstQuad, quadCount, slot, stream].
        assertEquals(2, drawn.copy[2], "nearest section (slot 2) must emit first");
        assertEquals(1, drawn.copy[6], "middle section (slot 1) must emit second");
        assertEquals(0, drawn.copy[10], "farthest section (slot 0) must emit last");
    }
}
