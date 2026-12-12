package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.ActiveRenderTargets;
import org.soutalab.facet.core.frame.BlockEntitySink;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.frame.VulkanCommandStream;
import org.soutalab.facet.core.shader.PackTerrainDriver;
import org.soutalab.facet.core.shader.TerrainFetchBuffers;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainCullStage;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainDrawStage;
import org.soutalab.facet.vulkan.terrain.lane1.TerrainWorld;

import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The descriptor snapshot supply contract (Wave 4 seat A): the pack terrain vertex pull
 * reads the per-slot SectionDesc snapshot the terrain lane's executor writes into fetch
 * binding 48, but the supply chain behind that snapshot - {@code prepareFrame}'s staging
 * and {@code recordPass}'s upload - sits downstream of an adapter entrance that
 * early-returns for the whole pack-active window, and the pack side never called the
 * frontend either. The snapshot therefore stayed unpopulated and every section decoded
 * at the world origin. This contract pins the fix's shape:
 *
 * <ul>
 *   <li>the driver surface: {@code supplyFrameDescriptors} is a default no-op on
 *       {@link PackTerrainDriver}, so drivers without snapshots owe nothing;</li>
 *   <li>the draw stage's forwarding: an installed supply receives the call with the
 *       frame slot unchanged, and an uninstalled supply makes the call a no-op;</li>
 *   <li>the executor wiring by source shape: the supply is called with executeFrame's
 *       seat slot right after {@code prepareMainView} and before the first terrain
 *       recording in the frame;</li>
 *   <li>the frontend's supply by source shape: staging is extracted into
 *       {@code stageDescriptors()} (prepareFrame still calls it), the public supply runs
 *       staging then the per-slot upload, and the draw stage is wired to it next to the
 *       fetch-buffers provider.</li>
 * </ul>
 */
class PackDescriptorSupplyContractTest {

    // ------------------------------------------------------------ driver surface

    @Test
    void driverSupplyIsADefaultNoOp() throws Exception {
        Method supply = PackTerrainDriver.class.getMethod("supplyFrameDescriptors", int.class);
        assertTrue(supply.isDefault(), "supplyFrameDescriptors must stay a default method");
        RecordingDriver driver = new RecordingDriver();
        driver.supplyFrameDescriptors(2); // inherited default: records nothing, never throws
        assertTrue(driver.calls.isEmpty());
    }

    // ------------------------------------------------------------ stage forwarding

    @Test
    void drawStageForwardsSupplyToTheInstalledSeat() {
        TerrainDrawStage stage = bareStage();
        AtomicInteger suppliedSlot = new AtomicInteger(-1);
        stage.setDescriptorSupply(suppliedSlot::set);
        stage.supplyFrameDescriptors(3);
        assertEquals(3, suppliedSlot.get());
    }

    @Test
    void drawStageSupplyWithoutAnInstalledSeatIsANoOp() {
        bareStage().supplyFrameDescriptors(1); // must not throw
    }

    @Test
    void drawStageForwardsEverySlotInOrder() {
        TerrainDrawStage stage = bareStage();
        List<Integer> supplied = new ArrayList<>();
        stage.setDescriptorSupply(supplied::add);
        stage.supplyFrameDescriptors(0);
        stage.supplyFrameDescriptors(2);
        stage.supplyFrameDescriptors(1);
        stage.supplyFrameDescriptors(2);
        assertEquals(List.of(0, 2, 1, 2), supplied,
                "every frame's supply is forwarded with its slot unchanged, repeats included");
    }

    @Test
    void replacingOrClearingTheSupplyTakesEffectImmediately() {
        TerrainDrawStage stage = bareStage();
        List<Integer> first = new ArrayList<>();
        List<Integer> second = new ArrayList<>();
        stage.setDescriptorSupply(first::add);
        stage.supplyFrameDescriptors(1);
        stage.setDescriptorSupply(second::add);
        stage.supplyFrameDescriptors(2);
        assertEquals(List.of(1), first, "the replaced supply receives nothing further");
        assertEquals(List.of(2), second);
        stage.setDescriptorSupply(null);
        stage.supplyFrameDescriptors(3); // cleared seat: no-op, must not throw
        assertEquals(List.of(2), second);
    }

    @Test
    void driverDefaultSupplyIgnoresEverySlot() throws Exception {
        RecordingDriver driver = new RecordingDriver();
        for (int slot = -1; slot <= 4; slot++) {
            driver.supplyFrameDescriptors(slot);
        }
        assertTrue(driver.calls.isEmpty(),
                "the default supply owes nothing for any slot value");
    }

    private static TerrainDrawStage bareStage() {
        TerrainWorld world = new TerrainWorld(null);
        return new TerrainDrawStage(world, new TerrainCullStage(world),
                (stream, kind, packed, offset, count) -> {
                });
    }

    // ------------------------------------------------------------ wiring pins

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    @Test
    void executorSuppliesTheSeatSlotAfterMainViewBeforeRecording() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        int mainView = executor.indexOf("terrainDriver.prepareMainView(");
        int supply = executor.indexOf("terrainDriver.supplyFrameDescriptors(slot);");
        // The executor records terrain through the in-scope entry since
        // P0-3 (the stage scopes carry the bracket); either form is a
        // terrain recording for this pin's purpose.
        int firstRecord = executor.indexOf("recordTerrainDrawsInScope(", mainView);
        assertTrue(mainView >= 0, "prepareMainView call missing");
        assertTrue(supply > mainView, "supply must follow prepareMainView");
        assertTrue(firstRecord < 0 || supply < firstRecord,
                "supply must precede the first terrain recording");
    }

    @Test
    void frontendSupplyStagesThenUploadsAndIsWiredIntoTheDrawStage() throws IOException {
        String frontend = source(
                "org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java");
        assertTrue(frontend.contains("private void stageDescriptors()"),
                "staging must live in its extracted seat");
        assertTrue(frontend.contains("stageDescriptors();\n        LightGridBuilder.Result result;"),
                "prepareFrame must still stage through the extracted seat");
        assertTrue(frontend.contains("public void supplyFrameDescriptors(int seatSlot)"),
                "the public supply seat is missing");
        // C-10 (q-facet-v040-0606): the public seat is a thin timing wrapper; the
        // synchronized body carries the staging/upload sequence pinned below.
        int supply = frontend.indexOf("private synchronized void supplyFrameDescriptorsBody(int seatSlot");
        assertTrue(supply >= 0, "the synchronized supply body is missing");
        int stage = frontend.indexOf("stageDescriptors();", supply);
        int upload = frontend.indexOf("uploadFrameDescriptors(slot);", supply);
        assertTrue(stage > supply && upload > stage,
                "the supply must stage first, then upload the slot snapshot");
        assertTrue(frontend.contains("this.drawStage.setDescriptorSupply(this::supplyFrameDescriptors);"),
                "rebuildDrawStage must wire the supply next to the fetch-buffers provider");
    }

    // ------------------------------------------------------------ fake driver

    private static final class RecordingDriver implements PackTerrainDriver {
        final List<String> calls = new ArrayList<>();

        @Override
        public void prepareMainView(CameraPose cam, FrustumPlanes frustum, long frameId) {
            calls.add("prepareMainView");
        }

        @Override
        public void prepareShadowView(CameraPose shadowCam, FrustumPlanes shadowFrustum,
                                      float shadowDistance, long frameId) {
            calls.add("prepareShadowView");
        }

        @Override
        public void recordTerrainPass(VulkanCommandStream cmd, TerrainPassKind kind,
                                      TerrainStageProgram program, ActiveRenderTargets targets) {
            calls.add("recordTerrainPass");
        }

        @Override
        public void recordTerrainDrawsInScope(VulkanCommandStream cmd, TerrainPassKind kind,
                                              TerrainStageProgram program) {
            calls.add("recordTerrainDrawsInScope");
        }

        @Override
        public TerrainFetchBuffers terrainFetchBuffers(int frameSlot) {
            calls.add("terrainFetchBuffers");
            return null;
        }

        @Override
        public void gatherShadowBlockEntities(FrustumPlanes shadowFrustum, BlockEntitySink sink) {
            calls.add("gatherShadowBlockEntities");
        }

        @Override
        public String diagnosticsSummary() {
            return "recording";
        }
    }
}
