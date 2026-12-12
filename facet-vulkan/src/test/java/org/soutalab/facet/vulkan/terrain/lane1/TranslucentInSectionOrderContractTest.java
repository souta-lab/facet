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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * BH-02, the in-section half of the translucent ordering (the section-granularity half
 * is {@link TranslucentSortContractTest}): within one section, translucent quads issue
 * back-to-front by centroid distance from the same sort origin the section order uses -
 * axis and general quads in one sequence - merged into runs of slab-consecutive quads.
 * A section with a single translucent quad emits exactly the range command it always
 * has, and the in-section order composes with the section order (far section first,
 * far quad first within it - no double inversion). The order is rebuilt on the section
 * order's own cadence, so a camera that crosses a section sees the flipped order on the
 * next pass.
 */
class TranslucentInSectionOrderContractTest {

    /** A frustum that contains everything: every plane is (0,0,0,1). */
    private static FrustumPlanes allInside() {
        float[] coefficients = new float[FrustumPlanes.FLOAT_COUNT];
        for (int plane = 0; plane < FrustumPlanes.PLANE_COUNT; plane++) {
            coefficients[plane * 4 + 3] = 1f;
        }
        return FrustumPlanes.of(coefficients);
    }

    private static final class FakeStream implements VulkanCommandStream {
        @Override
        public long nativeCommandBuffer() {
            return 42L;
        }

        @Override
        public void beginRendering(ActiveRenderTargets targets) {
        }

        @Override
        public void endRendering() {
        }

        @Override
        public void bindTerrainProgram(TerrainStageProgram program) {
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

    private static final class PackedDraws implements TerrainDrawStage.DrawSink {
        int[] copy = new int[0];
        int count;

        @Override
        public void draw(VulkanCommandStream stream, TerrainPassKind kind, int[] packed,
                         int offset, int commandCount) {
            this.copy = Arrays.copyOfRange(packed, offset * 4, (offset + commandCount) * 4);
            this.count = commandCount;
        }

        List<Integer> firstQuads() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                out.add(copy[i * 4 + 1]);
            }
            return out;
        }

        List<Integer> indexCounts() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                out.add(copy[i * 4]);
            }
            return out;
        }

        List<Integer> slots() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                out.add(copy[i * 4 + 2]);
            }
            return out;
        }

        List<Integer> streams() {
            List<Integer> out = new ArrayList<>();
            for (int i = 0; i < count; i++) {
                out.add(copy[i * 4 + 3]);
            }
            return out;
        }
    }

    private static TerrainStageProgram program() {
        return new TerrainStageProgram(TerrainPassKind.MAIN_SOLID,
                SpirvModuleBundle.of(new int[]{0x07230203}, new int[]{0x07230203}),
                AttachmentFormatKey.of(new int[]{44}, 0, 0),
                BlendStateSpec.opaque(1), 0.0f, true, true, DescriptorBindingPlan.empty());
    }

    private static ActiveRenderTargets targets() {
        return new ActiveRenderTargets(List.of(), null, 64, 64);
    }

    /** An X-plane axis quad at the given plane, centroid (planeX, 4.5, 4.5). */
    private static PackedAxisQuad xPlane(int planeX) {
        return PackedAxisQuad.of(planeX, 4, 4, 0, false, 1, 1, 0, 0, 0,
                15, 15, 255, 0, 0, 0, 0);
    }

    /** A general quad in the plane x, centroid (x, 4.5, 4.5). */
    private static GeneralQuad generalAtX(float x) {
        return new GeneralQuad(new float[]{
                x, 4, 4, x, 5, 4, x, 5, 5, x, 4, 5}, 0, 0, 0, 0);
    }

    private static TerrainSectionStore store() {
        return new TerrainSectionStore(new HostSlabSpace(1 << 20),
                new HostSlabSpace(1 << 20), new HostSlabSpace(1 << 16));
    }

    private static SectionGeometry geometry(List<PackedAxisQuad> translucentAxis,
                                            List<GeneralQuad> translucentGeneral) {
        return new SectionGeometry(List.of(), List.of(), translucentAxis,
                List.of(), List.of(), translucentGeneral, new short[0]);
    }

    /** One section at the origin carrying the given translucent quads. */
    private static TerrainWorld oneSectionWorld(List<PackedAxisQuad> translucentAxis,
                                                List<GeneralQuad> translucentGeneral) {
        TerrainSectionStore store = store();
        store.upload(0, 0, 0, geometry(translucentAxis, translucentGeneral), 1L);
        return new TerrainWorld(store);
    }

    private static void recordFrom(TerrainDrawStage stage, double cameraX, long frameId) {
        stage.prepareMainView(new CameraPose(cameraX, 8, 8, 0, 0), allInside(), frameId);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT,
                program(), targets());
    }

    // -- (a) far before near from both camera sides ------------------------------

    @Test
    void twoQuadsInOneSectionIssueFarBeforeNearFromBothSides() {
        TerrainWorld world = oneSectionWorld(List.of(xPlane(2), xPlane(12)), List.of());

        PackedDraws west = new PackedDraws();
        TerrainDrawStage westStage = new TerrainDrawStage(world, new TerrainCullStage(world), west);
        recordFrom(westStage, -20, 1L);
        assertEquals(List.of(1, 0), west.firstQuads(),
                "from the west the x=12 quad (slab 1) issues before the x=2 quad (slab 0)");
        assertEquals(List.of(6, 6), west.indexCounts(),
                "the reversed order cannot merge: one command per quad");

        PackedDraws east = new PackedDraws();
        TerrainDrawStage eastStage = new TerrainDrawStage(world, new TerrainCullStage(world), east);
        recordFrom(eastStage, 40, 1L);
        assertEquals(List.of(0), east.firstQuads(),
                "from the east the far quad is slab 0 and the order is the slab order");
        assertEquals(List.of(12), east.indexCounts(),
                "slab order is slab-consecutive, so the two quads merge into one run");
    }

    // -- (b) the order updates when the camera crosses ---------------------------

    @Test
    void inSectionOrderUpdatesWhenTheCameraCrossesTheSection() {
        TerrainWorld world = oneSectionWorld(List.of(xPlane(2), xPlane(12)), List.of());
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);

        recordFrom(stage, -20, 1L);
        assertEquals(List.of(1, 0), drawn.firstQuads(), "west side: far quad first");

        recordFrom(stage, 40, 2L);
        assertEquals(List.of(0), drawn.firstQuads(),
                "after crossing to the east the order flips to the slab order");
        assertEquals(List.of(12), drawn.indexCounts());

        recordFrom(stage, -20, 3L);
        assertEquals(List.of(1, 0), drawn.firstQuads(),
                "crossing back west flips the order again");
    }

    // -- (c) a single translucent quad is untouched ------------------------------

    @Test
    void singleTranslucentQuadSectionEmitsItsRangeCommandUnchanged() {
        TerrainWorld world = oneSectionWorld(List.of(xPlane(5)), List.of());
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        recordFrom(stage, -20, 1L);
        assertEquals(1, drawn.count, "one quad, one command - the legacy range draw");
        assertEquals(List.of(6), drawn.indexCounts());
        assertEquals(List.of(0), drawn.firstQuads());
        assertEquals(List.of(0), drawn.slots());
        assertEquals(List.of(0), drawn.streams());

        TerrainWorld generalWorld = oneSectionWorld(List.of(), List.of(generalAtX(5)));
        PackedDraws generalDrawn = new PackedDraws();
        TerrainDrawStage generalStage = new TerrainDrawStage(
                generalWorld, new TerrainCullStage(generalWorld), generalDrawn);
        recordFrom(generalStage, -20, 1L);
        assertEquals(1, generalDrawn.count, "a lone general quad also keeps its range draw");
        assertEquals(List.of(1), generalDrawn.streams());
        assertEquals(List.of(0), generalDrawn.firstQuads());
    }

    // -- (d) section order and in-section order compose ---------------------------

    @Test
    void sectionOrderAndInSectionOrderComposeWithoutDoubleInversion() {
        TerrainSectionStore store = store();
        store.upload(0, 0, 0, geometry(List.of(xPlane(2), xPlane(12)), List.of()), 1L);
        store.upload(3, 0, 0, geometry(List.of(xPlane(2), xPlane(12)), List.of()), 1L);
        TerrainWorld world = new TerrainWorld(store);
        PackedDraws drawn = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), drawn);
        recordFrom(stage, -20, 1L);
        // Slots follow descriptor key order: (0,0,0)=0 with slab quads 0,1 and
        // (3,0,0)=1 with slab quads 2,3. From the west: the far section issues first,
        // and inside each section the far quad issues first.
        assertEquals(List.of(1, 1, 0, 0), drawn.slots(),
                "the far section's commands all precede the near section's");
        assertEquals(List.of(3, 2, 1, 0), drawn.firstQuads(),
                "within each section the far quad precedes the near quad - no double inversion");
        assertEquals(List.of(6, 6, 6, 6), drawn.indexCounts());
    }

    // -- axis and general quads share one sequence ---------------------------------

    @Test
    void axisAndGeneralQuadsInterleaveByCentroidDistance() {
        TerrainWorld world = oneSectionWorld(List.of(xPlane(2)), List.of(generalAtX(12)));

        PackedDraws west = new PackedDraws();
        TerrainDrawStage westStage = new TerrainDrawStage(world, new TerrainCullStage(world), west);
        recordFrom(westStage, -20, 1L);
        assertEquals(List.of(1, 0), west.streams(),
                "from the west the general quad at x=12 issues before the axis quad at x=2");
        assertEquals(List.of(0, 0), west.firstQuads(),
                "each command names its own stream's slab base");

        PackedDraws east = new PackedDraws();
        TerrainDrawStage eastStage = new TerrainDrawStage(world, new TerrainCullStage(world), east);
        recordFrom(eastStage, 40, 1L);
        assertEquals(List.of(0, 1), east.streams(),
                "from the east the axis quad is the far one and issues first");
    }

    // -- run merging -----------------------------------------------------------------

    @Test
    void slabConsecutiveRunsMergeIntoOneCommand() {
        TerrainWorld world = oneSectionWorld(
                List.of(xPlane(2), xPlane(3), xPlane(4)), List.of());

        PackedDraws east = new PackedDraws();
        TerrainDrawStage eastStage = new TerrainDrawStage(world, new TerrainCullStage(world), east);
        recordFrom(eastStage, 40, 1L);
        assertEquals(1, east.count,
                "from the east the sorted order is the slab order: one merged run");
        assertEquals(List.of(18), east.indexCounts());
        assertEquals(List.of(0), east.firstQuads());

        PackedDraws west = new PackedDraws();
        TerrainDrawStage westStage = new TerrainDrawStage(world, new TerrainCullStage(world), west);
        recordFrom(westStage, -20, 1L);
        assertEquals(List.of(2, 1, 0), west.firstQuads(),
                "from the west the order fully reverses and no two runs merge");
        assertEquals(List.of(6, 6, 6), west.indexCounts());
    }

    // -- the store's retained centroids -----------------------------------------------

    @Test
    void storeRetainsTranslucentCentroidsInRangeOrder() {
        TerrainSectionStore store = store();
        // Axis quad with extents: axis 0 maps U to Z (extent 2) and V to Y (extent 4),
        // so the centre of the face at min (2,4,4) is (2, 4+2, 4+1) = (2, 6, 5).
        PackedAxisQuad wide = PackedAxisQuad.of(2, 4, 4, 0, false, 2, 4, 0, 0, 0,
                15, 15, 255, 0, 0, 0, 0);
        store.upload(0, 0, 0, geometry(List.of(wide), List.of(generalAtX(12))), 1L);
        assertArrayEquals(new float[]{2f, 6f, 5f, 12f, 4.5f, 4.5f},
                store.translucentCentroidsRef(0, 0, 0), 1e-6f,
                "axis centroids first in slab order, then general, three floats each");

        store.upload(1, 0, 0, new SectionGeometry(List.of(xPlane(1)), List.of(), List.of(),
                List.of(), List.of(), List.of(), new short[0]), 1L);
        assertEquals(0, store.translucentCentroidsRef(1, 0, 0).length,
                "a section without translucent quads retains an empty centroid array");
        assertNull(store.translucentCentroidsRef(9, 9, 9),
                "a non-resident section has no retained centroids");
    }

    @Test
    void perSectionPlanCachePreservesExactOrderAcrossRotationSmallMoveAndBoundaryCrossing() {
        TerrainWorld world = oneSectionWorld(List.of(xPlane(2), xPlane(6), xPlane(12)), List.of());

        PackedDraws sink = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), sink);

        // 1. Camera at x = 20 looking west: farthest-first order is (2, 6, 12) -> merged [0] count 18.
        stage.prepareMainView(new CameraPose(20.0, 4.5, 4.5, 90f, 0f), allInside(), 1L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        int[] firstPacked = sink.copy.clone();
        assertEquals(List.of(0), sink.firstQuads());
        assertEquals(List.of(18), sink.indexCounts());

        // 2. Pure rotation at the exact same position: must hit the per-section cache and emit identical commands.
        stage.prepareMainView(new CameraPose(20.0, 4.5, 4.5, 135f, -20f), allInside(), 2L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        assertArrayEquals(firstPacked, sink.copy, "pure rotation must reuse exact packed plan");

        // 3. Small translation well within the triangle-inequality safe radius (< 0.5 * min(d_{k-1} - d_k) = 2.0):
        //    order cannot change, so cached plan remains bit-identical.
        stage.prepareMainView(new CameraPose(19.2, 4.6, 4.4, 90f, 0f), allInside(), 3L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        assertArrayEquals(firstPacked, sink.copy, "small move inside safe radius must reuse exact packed plan");

        // 4. Move to x = -20 (past all quads): cache invalidates and order reverses to [2, 1, 0].
        stage.prepareMainView(new CameraPose(-20.0, 4.5, 4.5, -90f, 0f), allInside(), 4L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        assertEquals(List.of(2, 1, 0), sink.firstQuads(),
                "crossing quad midpoints must re-sort accurately");
        assertEquals(List.of(6, 6, 6), sink.indexCounts());
    }

    @Test
    void equalOrderResortReusesCachedPackedCommandsAndEpoch() {
        TerrainWorld world = oneSectionWorld(List.of(xPlane(2), xPlane(6), xPlane(12)), List.of());

        PackedDraws sink = new PackedDraws();
        TerrainDrawStage stage = new TerrainDrawStage(world, new TerrainCullStage(world), sink);

        // Initial pass at x = 20 looking west -> builds packed cache.
        stage.prepareMainView(new CameraPose(20.0, 4.5, 4.5, 90f, 0f), allInside(), 1L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        long initialEpoch = stage.mainTranslucentPackedEpoch();
        int[] initialPacked = sink.copy.clone();
        assertTrue(initialEpoch > 0L);

        // Move > 1.0 block (so ensureTranslucentOrder re-sorts) while remaining strictly east of all quads:
        // resulting section order and in-section quad permutation are identical, so cachedPackedValid & epoch stay.
        stage.prepareMainView(new CameraPose(25.0, 4.5, 4.5, 90f, 0f), allInside(), 2L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        assertEquals(initialEpoch, stage.mainTranslucentPackedEpoch(),
                "content-identical resort must keep packed epoch unchanged");
        assertEquals(1L, stage.translucentPackedReuseOnEqualOrder(TerrainPassKind.MAIN_TRANSLUCENT));
        assertArrayEquals(initialPacked, sink.copy);

        // Move to x = -20 (flips quad order): cache invalidates and epoch advances.
        stage.prepareMainView(new CameraPose(-20.0, 4.5, 4.5, -90f, 0f), allInside(), 3L);
        stage.recordTerrainPass(new FakeStream(), TerrainPassKind.MAIN_TRANSLUCENT, program(), targets());
        assertTrue(stage.mainTranslucentPackedEpoch() > initialEpoch,
                "changed draw order must invalidate packed cache and advance epoch");
    }
}
