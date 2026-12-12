package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;

import it.unimi.dsi.fastutil.objects.Object2LongOpenHashMap;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.NonTerrainPackTarget;
import org.soutalab.facet.shader.compiler.FacetPackCompiler;
import org.soutalab.facet.shader.shaderpack.loading.ProgramGroup;
import org.soutalab.facet.shader.shaderpack.loading.ProgramId;
import org.soutalab.facet.vulkan.FramePassTimings;
import org.soutalab.facet.vulkan.ImmediateStatistics;
import org.soutalab.facet.vulkan.Lane2ImmediateRecorder;
import org.soutalab.facet.vulkan.TestInstances;
import org.soutalab.facet.vulkan.VulkanContext;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source-shape pins for the bug-hunt-10 fixes (BH10-1..BH10-5): each fix's
 * seat keeps its decided form - the batch capture reads the draw's live
 * lightmap decision instead of a hardcoded fullbright pair, the world-pass
 * tails classify into their phase programs, the shadow window runs in two
 * phases around the shadowtex1 snapshot, the window uniform ring is sized
 * to the frame's captured demand, and the model seat applies the batch
 * seat's block-entities classification rule.
 */
class BugHunt10FixContractTest {

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        if (Files.isRegularFile(direct)) {
            return Files.readString(direct);
        }
        return Files.readString(Path.of("facet-vulkan").resolve(direct));
    }

    @Test
    void batchCaptureReadsTheLiveLightmapDecision() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("this.owner.facet$lightmapForCapture()"),
                "BH10-1: the batch capture seat reads the live lightmap decision");
        String adapter = source("org/soutalab/facet/vulkan/VulkanBackendAdapter.java");
        assertTrue(adapter.contains("facet$lightmapForCapture()"),
                "BH10-1: the backend adapter exposes the capture lightmap read");
        String copyReadSide = source("org/soutalab/facet/vulkan/CopyReadSide.java");
        assertTrue(copyReadSide.contains("facet$lightmapForCapture()"),
                "BH10-1: the copy read side carries the capture lightmap read");
    }

    /**
     * BH10-2, executed (issue #451): the three world-pass tail sections are
     * depth counters driven by the real bracket dispatch in
     * {@link org.soutalab.facet.vulkan.FramePassTimings}. Opening a bracket
     * must make its section answerable, nesting must keep it answerable, and
     * closing the outer bracket must close the section - with the timings
     * off, which is the shipping configuration the capture seat reads in.
     * This replaces the former source-grep pin of the three accessor names.
     */
    @Test
    void worldPassTailSectionsAreAnswerableWhileTheirBracketsAreOpen() {
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpDestroyProgress");
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpDestroyProgress");
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpWorldBorder");
        org.soutalab.facet.vulkan.FramePassTimings.begin("wpRenderLast");
        try {
            assertTrue(org.soutalab.facet.vulkan.FramePassTimings.destroyProgressSectionActive(),
                    "BH10-2: destroy progress is active inside its bracket");
            assertTrue(org.soutalab.facet.vulkan.FramePassTimings.worldBorderSectionActive(),
                    "BH10-2: world border is active inside its bracket");
            assertTrue(org.soutalab.facet.vulkan.FramePassTimings.renderLastSectionActive(),
                    "BH10-2: RenderWorldLast is active inside its bracket");
            org.soutalab.facet.vulkan.FramePassTimings.end("wpDestroyProgress");
            assertTrue(org.soutalab.facet.vulkan.FramePassTimings.destroyProgressSectionActive(),
                    "BH10-2: a nested bracket keeps the section active until the outer close");
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("wpDestroyProgress");
            org.soutalab.facet.vulkan.FramePassTimings.end("wpWorldBorder");
            org.soutalab.facet.vulkan.FramePassTimings.end("wpRenderLast");
        }
        assertFalse(org.soutalab.facet.vulkan.FramePassTimings.destroyProgressSectionActive());
        assertFalse(org.soutalab.facet.vulkan.FramePassTimings.worldBorderSectionActive());
        assertFalse(org.soutalab.facet.vulkan.FramePassTimings.renderLastSectionActive());
    }

    /** BH10-5's signal, executed the same way: the block-entities bracket. */
    @Test
    void blockEntitiesSectionIsAnswerableWhileItsBracketIsOpen() {
        org.soutalab.facet.vulkan.FramePassTimings.begin("blockEntities");
        try {
            assertTrue(org.soutalab.facet.vulkan.FramePassTimings.blockEntitiesSectionActive(),
                    "BH10-5: block entities are active inside their bracket");
        } finally {
            org.soutalab.facet.vulkan.FramePassTimings.end("blockEntities");
        }
        assertFalse(org.soutalab.facet.vulkan.FramePassTimings.blockEntitiesSectionActive());
    }

    @Test
    void worldPassTailsClassifyIntoTheirPhasePrograms() throws IOException {
        String recorder = source("org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java");
        assertTrue(recorder.contains("InputKind.DESTROY"),
                "BH10-2: destroy-progress batches classify as DESTROY");
        assertTrue(recorder.contains("InputKind.WORLD_BORDER"),
                "BH10-2: world-border batches classify as WORLD_BORDER");
        String compiler = source("org/soutalab/facet/shader/compiler/FacetPackCompiler.java");
        assertTrue(compiler.contains("ProgramId.DamagedBlock"),
                "BH10-2: the catalog carries the damaged-block program id");
        assertTrue(compiler.contains("no free slot to discard it into"),
                "BH10-2: writes past a program's declared draw buffers are discarded "
                        + "into noWrite union slots (the damagedblock substitution's shape)");
    }

    @Test
    void shadowWindowFiltersCastersByPhase() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(windows.contains("input.translucent() == translucentPhase"),
                "BH10-3: each shadow phase draws only the casters of its translucency");
        String environment = source("org/soutalab/facet/vulkan/pack/PackFrameEnvironment.java");
        assertTrue(environment.contains("boolean translucentPhase"),
                "BH10-3: the window interface carries the phase");
    }

    @Test
    void windowDrawRingIsSizedToTheFramesDemand() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains("beginWindowFrame(slot, windowDrawDemand)"),
                "BH10-4: the frame head counts the sealed capture's window demand");
        assertTrue(executor.contains("windowDrawCapacity"),
                "BH10-4: the ring capacity follows the demand, not the fixed budget");
        assertTrue(executor.contains("RetiredWindowDrawRing"),
                "BH10-4: a replaced ring retires under the frames-in-flight discipline");
    }

    @Test
    void modelSeatAppliesTheBlockEntitiesRule() throws IOException {
        String modelReplay = source("org/soutalab/facet/vulkan/ModelReplay.java");
        assertTrue(modelReplay.contains("blockEntitiesSectionActive()"),
                "BH10-5: the model seat reads the block-entities section");
        assertTrue(modelReplay.contains("InputKind.TESR"),
                "BH10-5: model draws inside the section classify as TESR");
    }
    // -- BH10 execution conversions (issue #451) --------------------------------

    private static Lane2CaptureLedger.Input input(Lane2CaptureLedger.InputKind kind,
                                                  boolean translucent, boolean shadowOnly) {
        return new Lane2CaptureLedger.Input(1L, kind, translucent, false, 0, 3, 4, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE, shadowOnly);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object getField(Object target, String name) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @Test
    void captureLightmapFollowsTheUnitWithoutNotingTheCensus() throws Exception {
        Class<?> copyType = Class.forName("org.soutalab.facet.vulkan.CopyReadSide");
        Object copy = TestInstances.allocate(copyType);
        Lane2ImmediateRecorder funnel = TestInstances.allocate(Lane2ImmediateRecorder.class);
        ImmediateStatistics statistics = new ImmediateStatistics();
        setField(funnel, "immediateStatistics", statistics);
        setField(funnel, "lightmapCoordX", 12.0f);
        setField(funnel, "lightmapCoordY", 34.0f);
        setField(funnel, "lightmapUnitEnabled", false);
        setField(statistics, "lightmapCoordCalls", 1L);
        setField(copy, "funnel", funnel);
        Method capture = copyType.getDeclaredMethod("facet$lightmapForCapture");
        capture.setAccessible(true);
        Method group = copyType.getDeclaredMethod("facet$lightmapForGroup");
        group.setAccessible(true);
        assertArrayEquals(new float[]{240.0f, 240.0f}, (float[]) capture.invoke(copy), 0.0f,
                "BH10-1: unit disabled reads the full-bright pair");
        assertEquals(0L, (Long) getField(statistics, "lightmapFullBrightGroups"),
                "BH10-1: the capture read must not note the census");
        assertArrayEquals(new float[]{240.0f, 240.0f}, (float[]) group.invoke(copy), 0.0f);
        assertEquals(1L, (Long) getField(statistics, "lightmapFullBrightGroups"));
        setField(funnel, "lightmapUnitEnabled", true);
        assertArrayEquals(new float[]{12.0f, 34.0f}, (float[]) capture.invoke(copy), 0.0f);
        setField(statistics, "lightmapCoordCalls", 0L);
        assertNull(capture.invoke(copy));
    }

    @Test
    void destroyAndWorldBorderInputsRouteToTheirPhasePrograms() {
        for (boolean translucent : new boolean[]{false, true}) {
            Lane2CaptureLedger.Input destroy =
                    input(Lane2CaptureLedger.InputKind.DESTROY, translucent, false);
            assertEquals("gbuffers_damagedblock", destroy.programName());
            assertEquals(ProgramId.DamagedBlock.getSourceName(), destroy.programName());
            assertEquals(Lane2CaptureLedger.Window.ENTITIES, destroy.window());
            assertFalse(destroy.castsShadow());
            Lane2CaptureLedger.Input border =
                    input(Lane2CaptureLedger.InputKind.WORLD_BORDER, translucent, false);
            assertEquals("gbuffers_textured_lit", border.programName());
            assertEquals(ProgramId.TexturedLit.getSourceName(), border.programName());
            assertEquals(Lane2CaptureLedger.Window.TRANSLUCENT_TAIL, border.window());
            assertFalse(border.castsShadow());
        }
        assertEquals(ProgramGroup.Gbuffers, ProgramId.DamagedBlock.getGroup());
        assertEquals(ProgramId.Terrain, ProgramId.DamagedBlock.getFallback().orElseThrow());
    }

    @Test
    void inheritedWritesPastTheDeclaredBuffersDiscardIntoFreeUnionSlots() throws Exception {
        Method remap = FacetPackCompiler.class.getDeclaredMethod(
                "remapFragOutputs", String.class, int[].class, int.class, String.class);
        remap.setAccessible(true);
        String fragment = """
                layout (location = 0) out vec4 iris_FragData0;
                layout (location = 1) out vec4 iris_FragData1;
                layout (location = 2) out vec4 iris_FragData2;
                """;
        String out = (String) remap.invoke(null, fragment, new int[]{0}, 3, "gbuffers_damagedblock");
        assertTrue(out.contains("layout (location = 0) out vec4 iris_FragData0;"));
        assertTrue(out.contains("layout (location = 1) out vec4 iris_FragData1;"));
        assertTrue(out.contains("layout (location = 2) out vec4 iris_FragData2;"));
        InvocationTargetException noSlot = assertThrows(InvocationTargetException.class,
                () -> remap.invoke(null, fragment, new int[]{0}, 1, "gbuffers_damagedblock"));
        assertTrue(noSlot.getCause() instanceof IllegalStateException);
        assertTrue(noSlot.getCause().getMessage().contains("no free slot to discard it into"));
        InvocationTargetException named = assertThrows(InvocationTargetException.class,
                () -> remap.invoke(null, "layout (location = 1) out vec4 packOutput;\n",
                        new int[]{0}, 3, "gbuffers_damagedblock"));
        assertTrue(named.getCause() instanceof IllegalStateException);
        assertTrue(named.getCause().getMessage().contains("no stage slot exists"));
    }

    @Test
    void unclassifiedBracketsDoNotActivateWorldTailSections() {
        FramePassTimings.end("wpDestroyProgress");
        assertFalse(FramePassTimings.destroyProgressSectionActive());
        FramePassTimings.beginUnclassified("wpDestroyProgress");
        try {
            assertFalse(FramePassTimings.destroyProgressSectionActive());
        } finally {
            FramePassTimings.endUnclassified("wpDestroyProgress");
        }
        FramePassTimings.begin("wpDestroyProgress");
        try {
            assertTrue(FramePassTimings.destroyProgressSectionActive());
        } finally {
            FramePassTimings.end("wpDestroyProgress");
        }
        assertFalse(FramePassTimings.destroyProgressSectionActive());
    }

    @Test
    void shadowPhasesPartitionEveryCasterExactlyOnce() {
        for (Lane2CaptureLedger.InputKind kind : Lane2CaptureLedger.InputKind.values()) {
            for (boolean translucent : new boolean[]{false, true}) {
                for (boolean shadowOnly : new boolean[]{false, true}) {
                    Lane2CaptureLedger.Input input = input(kind, translucent, shadowOnly);
                    boolean eligible = input.castsShadow() || shadowOnly;
                    boolean opaquePhase = PackLane2Windows.isShadowInput(input, false);
                    boolean translucentPhase = PackLane2Windows.isShadowInput(input, true);
                    String where = kind + " translucent=" + translucent + " shadowOnly=" + shadowOnly;
                    assertEquals(eligible, opaquePhase ^ translucentPhase, where);
                    assertEquals(eligible && !translucent, opaquePhase, where);
                    assertEquals(eligible && translucent, translucentPhase, where);
                }
            }
        }
    }

    @Test
    void shadowWindowInterfaceCarriesThePhaseAndNoneKeepsTheSnapshotPath() throws Exception {
        Method drawShadow = PackFrameEnvironment.Lane2Windows.class.getMethod("drawShadow",
                VkCommandBuffer.class, NonTerrainPackTarget.class, List.class, boolean.class);
        assertEquals(4, drawShadow.getParameterCount());
        assertEquals(boolean.class, drawShadow.getParameterTypes()[3]);
        PackFrameEnvironment.Lane2Windows none = PackFrameEnvironment.Lane2Windows.NONE;
        assertTrue(none.hasTranslucentShadowDraws());
        assertFalse(none.hasMainHandInputs());
        none.drawShadow(null, null, List.of(), false);
        none.drawShadow(null, null, List.of(), true);
        none.skipShadowForCacheReuse();
        none.consumeSkippedTranslucentShadowDraws();
    }

    @Test
    void windowRingGrowsToDemandAndRetiresTheReplacedRing() throws Exception {
        PackFrameExecutor executor = TestInstances.allocate(PackFrameExecutor.class);
        PackDescriptorManager descriptors = TestInstances.allocate(PackDescriptorManager.class);
        VulkanContext context = TestInstances.allocate(VulkanContext.class);
        setField(context, "imageViewRetireGeneration", new AtomicLong());
        setField(descriptors, "context", context);
        setField(descriptors, "slots", 2);
        setField(descriptors, "windowPools", new long[2]);
        setField(descriptors, "windowPoolCapacities", new int[2]);
        setField(descriptors, "windowPoolRetireGenerations", new long[]{-1L, -1L});
        Object2LongOpenHashMap<?>[] caches = new Object2LongOpenHashMap<?>[2];
        caches[0] = new Object2LongOpenHashMap<>();
        caches[1] = new Object2LongOpenHashMap<>();
        setField(descriptors, "materialSetCaches", caches);
        setField(executor, "descriptors", descriptors);
        setField(executor, "framesInFlight", 2);
        PackGpuBuffer ring = TestInstances.allocate(PackGpuBuffer.class);
        setField(executor, "windowDrawRing", ring);
        setField(executor, "windowDrawCapacity", 1024);
        List<?> retired = new ArrayList<>();
        setField(executor, "retiredWindowDrawRings", retired);
        long[] templates = {99L, 99L};
        setField(executor, "windowDrawTemplateSerial", templates);
        Method begin = PackFrameExecutor.class.getDeclaredMethod(
                "beginWindowFrame", int.class, int.class);
        begin.setAccessible(true);
        begin.invoke(executor, 0, 1024);
        assertEquals(1024, (Integer) getField(executor, "windowDrawCapacity"));
        assertSame(ring, getField(executor, "windowDrawRing"));
        assertTrue(retired.isEmpty());
        assertArrayEquals(new long[]{-1L, -1L}, templates);
        begin.invoke(executor, 1, 1025);
        assertEquals(2048, (Integer) getField(executor, "windowDrawCapacity"));
        assertNull(getField(executor, "windowDrawRing"));
        assertEquals(1, retired.size());
        Object retiredRing = retired.get(0);
        Method ringOf = retiredRing.getClass().getDeclaredMethod("ring");
        ringOf.setAccessible(true);
        assertSame(ring, ringOf.invoke(retiredRing));
        Method serialOf = retiredRing.getClass().getDeclaredMethod("retiredAtSerial");
        serialOf.setAccessible(true);
        assertEquals(2L, (Long) serialOf.invoke(retiredRing));
        begin.invoke(executor, 0, 1500);
        assertEquals(2048, (Integer) getField(executor, "windowDrawCapacity"));
        begin.invoke(executor, 1, 2048);
        assertEquals(1, retired.size());
        assertEquals(2048, (Integer) getField(descriptors, "windowDemand"));
    }

    @Test
    void tesrInputsRouteToBlockProgramsWhileModelInputsStayEntities() {
        Lane2CaptureLedger.Input tesrOpaque = input(Lane2CaptureLedger.InputKind.TESR, false, false);
        Lane2CaptureLedger.Input tesrTranslucent = input(Lane2CaptureLedger.InputKind.TESR, true, false);
        Lane2CaptureLedger.Input modelOpaque = input(Lane2CaptureLedger.InputKind.MODEL, false, false);
        Lane2CaptureLedger.Input modelTranslucent = input(Lane2CaptureLedger.InputKind.MODEL, true, false);
        assertEquals("gbuffers_block", tesrOpaque.programName());
        assertEquals("gbuffers_block_translucent", tesrTranslucent.programName());
        assertEquals("gbuffers_entities", modelOpaque.programName());
        assertEquals("gbuffers_entities_translucent", modelTranslucent.programName());
        for (Lane2CaptureLedger.Input input
                : List.of(tesrOpaque, tesrTranslucent, modelOpaque, modelTranslucent)) {
            assertEquals(Lane2CaptureLedger.Window.ENTITIES, input.window());
            assertTrue(input.castsShadow());
            assertEquals("shadow", input.shadowProgramName());
            assertTrue(PackLane2Windows.isEntityCaster(input.kind()));
        }
        FramePassTimings.begin("hand");
        try {
            assertTrue(FramePassTimings.handSectionActive());
            assertFalse(FramePassTimings.blockEntitiesSectionActive());
            FramePassTimings.begin("blockEntities");
            try {
                assertTrue(FramePassTimings.blockEntitiesSectionActive());
                assertTrue(FramePassTimings.handSectionActive());
            } finally {
                FramePassTimings.end("blockEntities");
            }
            assertTrue(FramePassTimings.handSectionActive());
            assertFalse(FramePassTimings.blockEntitiesSectionActive());
        } finally {
            FramePassTimings.end("hand");
        }
        assertFalse(FramePassTimings.handSectionActive());
    }
}
