package org.soutalab.facet.vulkan.terrain.lane1;

import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.CameraPose;
import org.soutalab.facet.core.frame.FrustumPlanes;
import org.soutalab.facet.core.geometry.PackedAxisQuad;
import org.soutalab.facet.core.shader.AttachmentFormatKey;
import org.soutalab.facet.core.shader.BlendStateSpec;
import org.soutalab.facet.core.shader.DescriptorBindingPlan;
import org.soutalab.facet.core.shader.SpirvModuleBundle;
import org.soutalab.facet.core.shader.TerrainPassKind;
import org.soutalab.facet.core.shader.TerrainStageProgram;
import org.soutalab.facet.vulkan.TestInstances;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * With the full-frame worker on, the game thread replaces sections while a frame is recorded. A frame whose passes each
 * read the live store draws a rebuilt section with half of its old tables, which shows as a one-frame flash.
 */
class OneTerrainVersionPerFrameTest {
    private static final CameraPose CAMERA = new CameraPose(8, 70, 8, 0, 0);

    private final TerrainSectionStore store = new TerrainSectionStore(new HostSlabSpace(1 << 20),
            new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
    private final TerrainWorld world = new TerrainWorld(this.store);
    private int[] drawn = new int[0];
    private final TerrainDrawStage stage = new TerrainDrawStage(this.world, new TerrainCullStage(this.world),
            (stream, kind, packed, offset, count) ->
                    this.drawn = Arrays.copyOfRange(packed, offset * 4, (offset + count) * 4));

    @Test
    void aSectionReplacedWhileAFrameIsRecordedWaitsForTheNextFrame() {
        this.store.upload(0, 0, 0, section(2), 1L);
        this.stage.prepareMainView(CAMERA, everything(), 1L);
        this.world.setFrameView(this.store.snapshotSlotView());
        int[] before = draw(TerrainPassKind.MAIN_TRANSLUCENT);

        this.store.upload(0, 0, 0, section(5), 1L);
        assertArrayEquals(before, draw(TerrainPassKind.MAIN_TRANSLUCENT), "same frame, same terrain");

        this.stage.prepareMainView(CAMERA, everything(), 2L);
        assertNull(this.world.frameView(), "a new frame picks its own version");
        assertEquals(5 * 6, draw(TerrainPassKind.MAIN_TRANSLUCENT)[0]);
    }

    @Test
    void theFrameIsFixedToTheVersionItsTablesHold() throws Exception {
        this.store.upload(0, 0, 0, section(2), 1L);
        Lane1TerrainFrontend frontend = frontend();
        set(frontend, "hiZValid", true);
        set(frontend, "hiZPyramidStoreGeneration", this.store.generation());

        assertEquals(this.store.generation(), frontend.fixFrameTerrain(1, false));
        assertEquals(this.store.generation(), this.world.frameView().generation);
        assertTrue(frontend.hiZValid());

        set(frontend, "hiZPyramidStoreGeneration", this.store.generation() - 1L);
        frontend.fixFrameTerrain(1, false);
        assertFalse(frontend.hiZValid(), "the old depth may hide what the changed section uncovers");
    }

    @Test
    void anOldRangeOutlivesTheFrameBeingRecorded() throws Exception {
        this.store.upload(0, 0, 0, section(2), 5L);
        Lane1TerrainFrontend frontend = frontend();
        long held = this.store.axisUsedBytes();
        this.store.remove(0, 0, 0, 5L);

        frontend.collectCompleted(5L);
        assertEquals(held, this.store.axisUsedBytes(), "submission 6 is still being recorded and may draw it");
        frontend.collectCompleted(6L);
        assertEquals(0L, this.store.axisUsedBytes());
    }

    private Lane1TerrainFrontend frontend() throws Exception {
        Lane1TerrainFrontend frontend = TestInstances.allocate(Lane1TerrainFrontend.class);
        set(frontend, "store", this.store);
        set(frontend, "descStore", this.store);
        set(frontend, "world", this.world);
        long[] synced = new long[4];
        Arrays.fill(synced, this.store.slotMutationSeq());
        set(frontend, "syncedDescSeq", synced);
        return frontend;
    }

    private int[] draw(TerrainPassKind kind) {
        this.stage.recordTerrainDrawsInScope(new TerrainDrawStageTest.FakeStream(), kind, program(kind));
        return this.drawn;
    }

    private static SectionGeometry section(int quads) {
        PackedAxisQuad[] faces = new PackedAxisQuad[quads];
        for (int i = 0; i < quads; i++) {
            faces[i] = PackedAxisQuad.of(i, 0, 0, 1, false, 1, 1, 0, 0, 0, 15, 15, 255, 0, 0, 0, 0);
        }
        return new SectionGeometry(List.of(), List.of(), List.of(faces), List.of(), List.of(), List.of(), new short[0]);
    }

    private static TerrainStageProgram program(TerrainPassKind kind) {
        return new TerrainStageProgram(kind, SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0), BlendStateSpec.opaque(1), 0.0f, true, true,
                DescriptorBindingPlan.empty());
    }

    private static FrustumPlanes everything() {
        float[] coefficients = new float[FrustumPlanes.FLOAT_COUNT];
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            coefficients[plane * 4 + 3] = 1f;
        }
        return FrustumPlanes.of(coefficients);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
