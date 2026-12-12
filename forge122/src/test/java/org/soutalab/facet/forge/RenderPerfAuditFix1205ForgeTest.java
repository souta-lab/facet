package org.soutalab.facet.forge;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.lod.LodQuad;
import org.soutalab.facet.forge.lod.ColumnarSpan;
import org.soutalab.facet.forge.lod.LodColumnIngester;
import org.soutalab.facet.forge.lod.LodPalette;
import org.soutalab.facet.forge.lod.LodTileMesher;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Contract tests for forge122 rendering and performance fixes:
 * LodTileMesher water depth under overhangs/bridges, LodColumnIngester section-boundary lighting,
 * ShaderFrameStateFeeder weatherEffects lightning scan, and SectionMesher fluidlogged alpha.
 * <p>
 * Structural-pin label (AGENTS.md, issue #451): three seats below are game-bound - the
 * lightning scan needs a live {@code World}, the section-boundary light sampling a loaded
 * {@code Chunk}, and {@code emitFluids} a meshing section - so their wiring stays pinned at
 * the source seam, explicitly. Everything reachable device-free is executed instead: the
 * water-depth mesh, the bolt position math the scan feeds, the dense-grid light ingestion,
 * and the fluid-alpha default the mesher reads.
 */
final class RenderPerfAuditFix1205ForgeTest {

    @Test
    void lodWaterDepthIgnoresOpaqueBridgeAboveWaterSurface() {
        LodPalette palette = new LodPalette();
        int stoneId = palette.registerSynthetic(0x808080, LodQuad.MAX_ALPHA_6, 0, LodQuad.MATERIAL_SAND_STONE, false);
        int waterId = palette.registerSynthetic(0x2F66B8, 46,
                ColumnarSpan.FLAG_WATER | ColumnarSpan.FLAG_TRANSLUCENT, LodQuad.MATERIAL_WATER, false);

        int w = 32;
        int h = 80;
        int[] matsWithBridge = new int[w * h * w];
        int[] matsOpen = new int[w * h * w];
        for (int z = 0; z < w; z++) {
            for (int x = 0; x < w; x++) {
                // Deep ocean floor at y=0..49, water at y=50..61 (depth 12)
                for (int y = 0; y < 50; y++) {
                    int idx = (y * w + z) * w + x;
                    matsWithBridge[idx] = stoneId;
                    matsOpen[idx] = stoneId;
                }
                for (int y = 50; y < 62; y++) {
                    int idx = (y * w + z) * w + x;
                    matsWithBridge[idx] = waterId;
                    matsOpen[idx] = waterId;
                }
                // Opaque bridge deck at y=70 above the water
                matsWithBridge[(70 * w + z) * w + x] = stoneId;
            }
        }

        LodTileMesher.Scratch scratch = new LodTileMesher.Scratch();
        LodTileMesher.MeshedTile openTile = LodTileMesher.mesh(
                LodColumnIngester.ingestDenseGrid(w, h, matsOpen, null, null, null, palette),
                palette, scratch);
        LodTileMesher.MeshedTile bridgeTile = LodTileMesher.mesh(
                LodColumnIngester.ingestDenseGrid(w, h, matsWithBridge, null, null, null, palette),
                palette, scratch);

        assertTrue(openTile.translucentQuadCount() > 0);
        assertEquals(openTile.translucentQuadCount(), bridgeTile.translucentQuadCount());
        LodQuad openWater = new LodQuad(
                openTile.translucentWords()[0], openTile.translucentWords()[1], openTile.translucentWords()[2]);
        LodQuad bridgeWater = new LodQuad(
                bridgeTile.translucentWords()[0], bridgeTile.translucentWords()[1], bridgeTile.translucentWords()[2]);
        assertEquals(openWater.colorR(), bridgeWater.colorR(),
                "opaque bridge above water must not overwrite waterFloorY and lighten deep water");
        assertEquals(openWater.alpha6(), bridgeWater.alpha6(),
                "opaque bridge above water must not reset water depth alpha absorption");
    }

    @Test
    void shaderFrameStateFeederScansWeatherEffectsForLightning() throws Exception {
        String src = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/forge/ShaderFrameStateFeeder.java"));
        int idx = src.indexOf("private static void fillLightning(");
        assertTrue(idx > 0);
        String body = src.substring(idx, src.indexOf("static Vector4f lightningBoltPositionOf", idx));
        assertTrue(body.contains("for (Entity entity : world.weatherEffects)"),
                "fillLightning must iterate world.weatherEffects where EntityLightningBolt lives");
        assertFalse(body.contains("for (Entity entity : world.loadedEntityList)"),
                "fillLightning must not iterate world.loadedEntityList");
    }

    @Test
    void lodColumnIngesterSamplesCrossSectionLightAndFourthFootprintCell() throws Exception {
        String src = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/forge/lod/LodColumnIngester.java"));
        assertTrue(src.contains("ebs.getBlockLight(bx + 1, sy, bz + 1)"),
                "2x2 emissive light propagation must include (bx+1, sy, bz+1)");
        assertTrue(src.contains("above.getSkyLight(bx, 0, bz)"),
                "sy == 15 section boundary must read sky light from the section above");
    }

    @Test
    void sectionMesherEmitFluidsPreservesFluidAlpha() throws Exception {
        String src = Files.readString(Path.of(
                "src/main/java/org/soutalab/facet/forge/terrain/SectionMesher.java"));
        int idx = src.indexOf("private void emitFluids(");
        assertTrue(idx > 0);
        String body = src.substring(idx, src.indexOf("private void writeFluidFace(", idx));
        assertTrue(body.contains("data.fluidAlpha(fluid)"),
                "emitFluids must pass data.fluidAlpha(fluid) into addGeneralQuad");
    }

    // ---- Execution tests (issue #451): the device-free seats behind the structural pins ----

    @Test
    void lightningBoltPositionIsCameraRelativeWithTheRenderingFlag() {
        org.joml.Vector4f bolt = ShaderFrameStateFeeder.lightningBoltPositionOf(
                110.5, 70.0, -40.25, new org.joml.Vector3d(100.0, 64.0, -50.0));
        assertEquals(10.5f, bolt.x, 0.0f);
        assertEquals(6.0f, bolt.y, 0.0f);
        assertEquals(9.75f, bolt.z, 0.0f);
        assertEquals(1.0f, bolt.w, 0.0f, "w is the rendering flag packs test, not a coordinate");
        org.joml.Vector4f atCamera = ShaderFrameStateFeeder.lightningBoltPositionOf(
                100.0, 64.0, -50.0, new org.joml.Vector3d(100.0, 64.0, -50.0));
        assertEquals(0.0f, atCamera.x, 0.0f);
        assertEquals(1.0f, atCamera.w, 0.0f,
                "a bolt at the camera still renders: position zero is not the no-bolt state");
    }

    @Test
    void denseGridIngestCarriesPerCellLightIntoSpansAndSplitsOnLightChange() {
        LodPalette palette = new LodPalette();
        int stoneId = palette.registerSynthetic(0x808080, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_SAND_STONE, false);
        int w = 2;
        int h = 2;
        int[] mats = new int[w * h * w];
        int[] sky = new int[w * h * w];
        int[] block = new int[w * h * w];
        // Column (0,0): stone at y=0 under dim sky with torch light, stone at y=1 in full sky.
        mats[(0 * w + 0) * w + 0] = stoneId;
        sky[(0 * w + 0) * w + 0] = 3;
        block[(0 * w + 0) * w + 0] = 5;
        mats[(1 * w + 0) * w + 0] = stoneId;
        sky[(1 * w + 0) * w + 0] = 15;
        block[(1 * w + 0) * w + 0] = 0;
        ColumnarSpan.ColumnGrid grid =
                LodColumnIngester.ingestDenseGrid(w, h, mats, sky, block, null, palette);
        assertEquals(2, grid.lengths[0],
                "a light change splits the run: the dim cell must not merge into the lit one");
        long dim = grid.spans[grid.offsets[0]];
        long lit = grid.spans[grid.offsets[0] + 1];
        assertEquals(3, ColumnarSpan.skyLight(dim));
        assertEquals(5, ColumnarSpan.blockLight(dim));
        assertEquals(15, ColumnarSpan.skyLight(lit));
        assertEquals(0, ColumnarSpan.blockLight(lit));
        assertEquals(0, ColumnarSpan.yMin(dim));
        assertEquals(1, ColumnarSpan.yMax(lit));
        assertEquals(0, grid.lengths[1], "an all-air column ingests to no spans");
    }

    @Test
    void fluidAlphaDefaultIsOpaqueForVanillaLiquids() throws Exception {
        // The seat emitFluids reads: BlockFaceData's default is the vanilla-liquid answer,
        // executed through a proxy so the interface default itself runs.
        assertTrue(org.soutalab.facet.forge.terrain.BlockFaceData.class
                        .getMethod("fluidAlpha", int.class).isDefault(),
                "fluidAlpha stays a default seat, not an abstract burden on every table");
        Object data = java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {org.soutalab.facet.forge.terrain.BlockFaceData.class},
                (proxy, method, args) -> {
                    if (method.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
        org.soutalab.facet.forge.terrain.BlockFaceData faceData =
                (org.soutalab.facet.forge.terrain.BlockFaceData) data;
        assertEquals(255, faceData.fluidAlpha(0));
        assertEquals(255, faceData.fluidAlpha(12345),
                "an unrecorded fluid state is opaque, never invisible");
    }
}
