package org.soutalab.facet.forge.lod;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.soutalab.facet.core.lod.LodQuad;
import org.soutalab.facet.vulkan.FacetBackend;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * DIAG-LANE4 seats #3a / #3b / #5 (forge122 side):
 * <ul>
 *   <li>(a) a tile whose chunks exist only in {@code .flod} (RAM cache empty) is detected
 *       by the driver and scheduled by the clipmap ring;</li>
 *   <li>(b) L2 tiles fully covered by the L1 ring are not scheduled (inner-hole exclusion);</li>
 *   <li>(c) a {@code .flod} chunk read back through a differently-ordered palette restores
 *       the same material attributes (palette snapshot remapping).</li>
 * </ul>
 */
class FacetLodDriverClipmapAndDiskTest {

    private static class StubBackend implements FacetBackend {
        @Override
        public String getName() {
            return "stub";
        }

        @Override
        public void updateTimings() {
        }

        @Override
        public String getTransferQueueDebugString() {
            return "";
        }

        @Override
        public void delete() {
        }
    }

    /** Backend whose Lane 1 residency is a fixed set of section-Y values for chunk (0,0). */
    private static final class SectionStubBackend extends StubBackend {
        private final java.util.Set<Integer> residentSy = new java.util.HashSet<>();

        SectionStubBackend(int... syValues) {
            for (int sy : syValues) {
                residentSy.add(sy);
            }
        }

        @Override
        public boolean facet$lane1HasSection(int x, int y, int z) {
            return x == 0 && z == 0 && residentSy.contains(y);
        }
    }

    /** An 8x8 chunk grid whose only filled layer is at {@code layerY} (height {@code h}). */
    private static ColumnarSpan.ColumnGrid chunkGridAtLayer(LodPalette palette, int materialId,
                                                            int layerY, int h) {
        int w = 8;
        int[] mats = new int[w * h * w];
        for (int z = 0; z < w; z++) {
            for (int x = 0; x < w; x++) {
                mats[(layerY * w + z) * w + x] = materialId;
            }
        }
        return LodColumnIngester.ingestDenseGrid(w, h, mats, null, null, null, palette);
    }

    @Test
    void nearOverlapMaskRequiresSurfaceSectionResidency(@TempDir Path tmp) throws Exception {
        LodPalette palette = new LodPalette();
        int stone = palette.registerSynthetic(0x7F7F7F, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_SAND_STONE, false);
        LodDiskStore writer = new LodDiskStore(tmp);
        // Surface layer at y=32 => topmost span lives in section sy=2.
        writer.writeChunk(0, 0, 0, chunkGridAtLayer(palette, stone, 32, 48), palette);

        try (FacetLodDriver driver = new FacetLodDriver(tmp)) {
            assertEquals(0, driver.computeNearOverlapMask16(0, 0, 0, new SectionStubBackend(0)),
                    "only an underground section (sy=0) resident must not mask the surface");
            assertEquals(0, driver.computeNearOverlapMask16(0, 0, 0, new SectionStubBackend()),
                    "no resident section must not mask");
            assertEquals(1, driver.computeNearOverlapMask16(0, 0, 0, new SectionStubBackend(2)),
                    "surface section (sy=2) resident masks chunk (0,0) = bit 0");
        }
    }

    /** An 8x8 L1 chunk grid whose single column layer at y=0 uses {@code materialId}. */
    private static ColumnarSpan.ColumnGrid chunkGrid(LodPalette palette, int materialId) {
        int w = 8;
        int h = 16;
        int[] mats = new int[w * h * w];
        for (int z = 0; z < w; z++) {
            for (int x = 0; x < w; x++) {
                mats[(0 * w + z) * w + x] = materialId;
            }
        }
        return LodColumnIngester.ingestDenseGrid(w, h, mats, null, null, null, palette);
    }

    @Test
    void flodOnlyTileIsDetectedWithEmptyRamCache(@TempDir Path tmp) throws Exception {
        LodPalette palette = new LodPalette();
        int stone = palette.registerSynthetic(0x7F7F7F, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_SAND_STONE, false);
        LodDiskStore writer = new LodDiskStore(tmp);
        writer.writeChunk(0, 1, 2, chunkGrid(palette, stone), palette);

        try (FacetLodDriver driver = new FacetLodDriver(tmp)) {
            assertEquals(0L, driver.chunkCacheBytes(), "RAM chunk cache starts empty");
            assertTrue(driver.hasAnyCachedChunkForTile(0, 1, 0, 0),
                    "tile (0,0) at L1 covers chunk (1,2), which exists only in .flod");
            assertFalse(driver.hasAnyCachedChunkForTile(0, 1, 9, 9),
                    "no chunk of tile (9,9) exists anywhere");
        }
    }

    @Test
    void l2TilesInsideTheL1RingAreNotScheduled(@TempDir Path tmp) throws Exception {
        FacetLodDriver.configure(true, 128, 96);
        LodPalette palette = new LodPalette();
        int stone = palette.registerSynthetic(0x7F7F7F, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_SAND_STONE, false);
        LodDiskStore writer = new LodDiskStore(tmp);
        // L2 tile (0,0) covers chunks x/z 0..7; L2 tile (3,0) covers chunks x 24..31.
        writer.writeChunk(0, 0, 0, chunkGrid(palette, stone), palette);
        writer.writeChunk(0, 24, 0, chunkGrid(palette, stone), palette);

        try (FacetLodDriver driver = new FacetLodDriver(tmp)) {
            assertTrue(driver.isCoveredByInnerRing(2, 0, 0),
                    "ring center offset is inside the inner-hole exclusion");
            assertFalse(driver.isCoveredByInnerRing(2, 3, 0),
                    "offset 3 is at/outside the exclusion radius");
            assertFalse(driver.isCoveredByInnerRing(1, 0, 0),
                    "L1 itself is never excluded");

            driver.updateClipmapRing(0, 2, 0.0, 0.0, new StubBackend());
            assertFalse(driver.isTileResidentOrQueued(2, 0, 0),
                    "L2 tile (0,0) is fully covered by the L1 ring and must not be scheduled");
            assertTrue(driver.isTileResidentOrQueued(2, 3, 0),
                    "L2 tile (3,0) is outside the inner hole and schedules from .flod");
        }
    }

    @Test
    void flodRoundTripThroughShuffledPaletteRestoresMaterialAttributes(@TempDir Path tmp) throws Exception {
        LodPalette writerPalette = new LodPalette();
        int stoneWriter = writerPalette.registerSynthetic(0x112233, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_SAND_STONE, false);
        int grassWriter = writerPalette.registerSynthetic(0x445566, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_GRASS, true);
        assertEquals(1, stoneWriter);
        assertEquals(2, grassWriter);

        LodDiskStore store = new LodDiskStore(tmp);
        store.writeChunk(0, 5, 6, chunkGrid(writerPalette, grassWriter), writerPalette);

        // Reader palette registered in the opposite order: grass gets id 1, stone id 2.
        LodPalette readerPalette = new LodPalette();
        int grassReader = readerPalette.registerSynthetic(0x445566, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_GRASS, true);
        readerPalette.registerSynthetic(0x112233, LodQuad.MAX_ALPHA_6, 0,
                LodQuad.MATERIAL_SAND_STONE, false);
        assertEquals(1, grassReader);

        ColumnarSpan.ColumnGrid loaded = store.readChunk(0, 5, 6, readerPalette);
        assertNotNull(loaded, "v2 payload with a palette snapshot must restore");
        boolean sawSpan = false;
        for (long span : loaded.spans) {
            if (span == 0L) {
                continue;
            }
            sawSpan = true;
            int matId = ColumnarSpan.materialId(span);
            assertEquals(grassReader, matId,
                    "span material id is remapped into the reader palette, not the writer's raw id");
            LodPalette.Entry e = readerPalette.entry(matId);
            assertEquals(0x445566, e.rgb24());
            assertEquals(LodQuad.MATERIAL_GRASS, e.materialClass());
            assertTrue(e.usesBiomeTint());
        }
        assertTrue(sawSpan, "the chunk grid carries at least one span");
    }
}
