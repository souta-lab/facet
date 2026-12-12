package org.soutalab.facet.forge.terrain;

import net.minecraft.client.renderer.tileentity.TileEntityChestRenderer;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.math.BlockPos;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.frame.BakedGeometryStore;
import org.soutalab.facet.core.frame.StaticBlockEntityBake;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for the static block-entity bake producer (#429 section 2,
 * PERF-BUG-HUNT C-3): the harvested shapes carry the quad counts and bounds the
 * vanilla models and TESR placements produce, the matrix walker follows GL
 * composition, and the store the router reads reports geometry only where the
 * producer actually wrote quads - the property that keeps a TESR-target block
 * entity from vanishing behind a predicate-only geometry source.
 */
class StaticBeBakerTest {

    private static float[] bounds(List<StaticBeModelHarvest.Quad> quads) {
        float[] b = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE,
                -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
        for (StaticBeModelHarvest.Quad quad : quads) {
            float[] p = quad.positions();
            for (int c = 0; c < 4; c++) {
                for (int axis = 0; axis < 3; axis++) {
                    b[axis] = Math.min(b[axis], p[c * 3 + axis]);
                    b[axis + 3] = Math.max(b[axis + 3], p[c * 3 + axis]);
                }
            }
        }
        return b;
    }

    @Test
    void matComposesLikeGlPostMultiply() {
        // GL rotateY(+90) takes +X to -Z (right-handed, Y up).
        StaticBeModelHarvest.Mat mat = new StaticBeModelHarvest.Mat();
        mat.rotateY(Math.toRadians(90.0));
        float[] out = new float[3];
        mat.apply(1.0, 0.0, 0.0, out, 0);
        assertEquals(0.0f, out[0], 1e-6f);
        assertEquals(0.0f, out[1], 1e-6f);
        assertEquals(-1.0f, out[2], 1e-6f);
        // A later call applies inside the earlier one: translate then rotate moves
        // the origin along the rotated frame.
        StaticBeModelHarvest.Mat chain = new StaticBeModelHarvest.Mat();
        chain.rotateY(Math.toRadians(90.0));
        chain.translate(1.0, 0.0, 0.0);
        chain.apply(0.0, 0.0, 0.0, out, 0);
        assertEquals(0.0f, out[0], 1e-6f);
        assertEquals(-1.0f, out[2], 1e-6f);
    }

    @Test
    void settledChestHarvestsThreeBoxesInsideTheCell() {
        List<StaticBeModelHarvest.Quad> quads =
                StaticBeBaker.harvestChestShape(false, EnumFacing.SOUTH, false, false);
        // Lid, knob and below: one box each, six faces each.
        assertEquals(18, quads.size());
        float[] b = bounds(quads);
        assertTrue(b[0] >= 0.0f && b[3] <= 1.0f, "chest x inside the cell: " + b[0] + ".." + b[3]);
        assertTrue(b[2] >= 0.0f && b[5] <= 1.0f, "chest z inside the cell: " + b[2] + ".." + b[5]);
        assertEquals(0.0f, b[1], 1e-6f, "chest sits on the cell floor");
        assertEquals(0.875f, b[4], 1e-6f, "chest top is the vanilla 14px height");
        for (StaticBeModelHarvest.Quad quad : quads) {
            float[] uv = quad.uvs();
            for (float v : uv) {
                assertTrue(v >= 0.0f && v <= 1.0f, "sprite-local uv in range: " + v);
            }
        }
    }

    @Test
    void doubleChestSpansTwoCells() {
        List<StaticBeModelHarvest.Quad> quads =
                StaticBeBaker.harvestChestShape(true, EnumFacing.SOUTH, false, false);
        assertEquals(18, quads.size());
        float[] b = bounds(quads);
        assertTrue(b[3] - b[0] > 1.8f && b[3] - b[0] < 1.95f,
                "large chest is 30px wide: span " + (b[3] - b[0]));
    }

    @Test
    void bedPieceHarvestsSlabAndTwoLegs() {
        List<StaticBeModelHarvest.Quad> head =
                StaticBeBaker.harvestBedShape(EnumFacing.SOUTH, true);
        List<StaticBeModelHarvest.Quad> foot =
                StaticBeBaker.harvestBedShape(EnumFacing.SOUTH, false);
        // The two-sided slab plus its two single-sided legs.
        assertEquals(24, head.size());
        assertEquals(24, foot.size());
        float[] b = bounds(head);
        assertTrue(b[3] - b[0] > 0.99f && b[3] - b[0] < 1.01f,
                "bed piece spans the cell width: " + (b[3] - b[0]));
    }

    @Test
    void closedShulkerHarvestsBaseAndLid() {
        List<StaticBeModelHarvest.Quad> quads = StaticBeBaker.harvestShulkerShape(EnumFacing.UP);
        assertEquals(12, quads.size());
        float[] b = bounds(quads);
        assertTrue(b[1] >= -0.01f && b[4] <= 1.01f,
                "closed shulker stays in its cell vertically: " + b[1] + ".." + b[4]);
    }

    @Test
    void closedShulkerSideFacesOverlapCoplanarInTheSleeveBand() {
        // The precondition planShulker's cutout flag answers (q-facet-v040-0216):
        // the lid sleeves over the base, so on every side plane one base quad and
        // one lid quad are coplanar with partially overlapping spans. In that
        // band the texture's alpha is complementary between the two parts, so
        // the pair only composites correctly when clear texels discard.
        List<StaticBeModelHarvest.Quad> quads = StaticBeBaker.harvestShulkerShape(EnumFacing.UP);
        assertEquals(12, quads.size());
        int overlappingPairs = 0;
        for (int a = 0; a < quads.size(); a++) {
            for (int b = a + 1; b < quads.size(); b++) {
                float[] ba = bounds(List.of(quads.get(a)));
                float[] bb = bounds(List.of(quads.get(b)));
                for (int axis = 0; axis < 3; axis++) {
                    boolean flatA = ba[axis + 3] - ba[axis] < 1.0e-4f;
                    boolean flatB = bb[axis + 3] - bb[axis] < 1.0e-4f;
                    if (!flatA || !flatB || Math.abs(ba[axis] - bb[axis]) > 1.0e-4f) {
                        continue;
                    }
                    int u = (axis + 1) % 3;
                    int v = (axis + 2) % 3;
                    boolean overlapU = Math.min(ba[u + 3], bb[u + 3]) - Math.max(ba[u], bb[u]) > 0.01f;
                    boolean overlapV = Math.min(ba[v + 3], bb[v + 3]) - Math.max(ba[v], bb[v]) > 0.01f;
                    boolean partial = Math.abs(ba[u] - bb[u]) > 0.01f
                            || Math.abs(ba[u + 3] - bb[u + 3]) > 0.01f
                            || Math.abs(ba[v] - bb[v]) > 0.01f
                            || Math.abs(ba[v + 3] - bb[v + 3]) > 0.01f;
                    if (overlapU && overlapV && partial) {
                        overlappingPairs++;
                    }
                }
            }
        }
        assertEquals(4, overlappingPairs,
                "base and lid side quads overlap coplanar on all four sides");
    }

    @Test
    void floorSkullHarvestsOneBoxOnTheCellCentre() {
        List<StaticBeModelHarvest.Quad> quads =
                StaticBeBaker.harvestSkullShape(0, EnumFacing.UP, 0, 0.0f);
        assertEquals(6, quads.size());
        float[] b = bounds(quads);
        assertEquals(0.0f, b[1], 1e-6f);
        assertEquals(0.5f, b[4], 1e-6f);
        assertEquals(0.25f, b[0], 1e-6f);
        assertEquals(0.75f, b[3], 1e-6f);
        assertEquals(0.25f, b[2], 1e-6f);
        assertEquals(0.75f, b[5], 1e-6f);
    }

    @Test
    void storeReportsGeometryOnlyWhereQuadsWereWritten() {
        BakedGeometryStore store = new BakedGeometryStore();
        TileEntityChest chest = new TileEntityChest();
        chest.setPos(new BlockPos(3, 64, 5));

        // Nothing recorded: the router must keep the TESR.
        assertEquals(StaticBlockEntityBake.Route.TESR_NO_GEOMETRY,
                StaticBlockEntityRouter.decide(chest, TileEntityChestRenderer.class, store, null));

        // A decline records the visit but claims no geometry.
        store.putDecline(3, 64, 5, "TileEntityChestRenderer", "sig-a");
        assertFalse(store.hasBakedGeometry(3, 64, 5, "TileEntityChestRenderer"));
        assertEquals(StaticBlockEntityBake.Route.TESR_NO_GEOMETRY,
                StaticBlockEntityRouter.decide(chest, TileEntityChestRenderer.class, store, null));

        // A real bake flips the route.
        store.putBaked(3, 64, 5, "TileEntityChestRenderer", 18, "sig-a");
        assertTrue(store.hasBakedGeometry(3, 64, 5, "TileEntityChestRenderer"));
        assertEquals(StaticBlockEntityBake.Route.BAKE,
                StaticBlockEntityRouter.decide(chest, TileEntityChestRenderer.class, store, null));

        // A zero-quad write is refused outright: the store never claims phantom
        // geometry, and a caller trying to record one has a bug worth surfacing.
        assertThrows(IllegalArgumentException.class,
                () -> store.putBaked(9, 64, 9, "TileEntityChestRenderer", 0, "sig-a"));
        assertFalse(store.hasBakedGeometry(9, 64, 9, "TileEntityChestRenderer"));
    }

    @Test
    void stalenessFiresOncePerSignatureChange() {
        BakedGeometryStore store = new BakedGeometryStore();
        store.putBaked(1, 2, 3, "TileEntityChestRenderer", 18, "sig-a");
        assertFalse(store.noteStale(1, 2, 3, "TileEntityChestRenderer", "sig-a"));
        assertTrue(store.noteStale(1, 2, 3, "TileEntityChestRenderer", "sig-b"),
                "a changed signature requests exactly one remesh");
        assertFalse(store.noteStale(1, 2, 3, "TileEntityChestRenderer", "sig-b"),
                "the same new signature does not re-request while the remesh is in flight");
        // The producer's fresh write settles the record again.
        store.putBaked(1, 2, 3, "TileEntityChestRenderer", 18, "sig-b");
        assertFalse(store.noteStale(1, 2, 3, "TileEntityChestRenderer", "sig-b"));
        // Clearing the section drops the record entirely.
        store.clearSection(0, 0, 0);
        assertFalse(store.hasBakedGeometry(1, 2, 3, "TileEntityChestRenderer"));
    }

    @Test
    void rectangularEntitySkinsPreserveBothHalvesAndAlpha() throws Exception {
        int[] skin = {0x00ff00ff, 2, 3, 4, 5, 6, 7, 0xff123456};
        int[] square = EntityBakeSprite.squareSkin(skin, 4);
        assertEquals(16, square.length);
        for (int i = 0; i < square.length; i++) {
            assertEquals(skin[(i / 8) * 4 + i % 4], square[i]);
        }
        assertThrows(java.io.IOException.class, () -> EntityBakeSprite.squareSkin(skin, 8));
    }

    @Test
    void spriteTableCoversEveryBakedTexture() {
        // 7 chest (normal/trapped/ender + christmas, normal/trapped double +
        // christmas double), 16 bed colours, 16 shulker colours, 6 skull faces.
        assertEquals(45, StaticBeBaker.spriteNames().size());
        assertTrue(StaticBeBaker.spriteNames().contains("entity/chest/normal_double"));
        assertTrue(StaticBeBaker.spriteNames().contains("entity/bed/light_blue"));
        assertTrue(StaticBeBaker.spriteNames().contains("entity/shulker/shulker_purple"));
        assertTrue(StaticBeBaker.spriteNames().contains("entity/enderdragon/dragon"));
    }
}
