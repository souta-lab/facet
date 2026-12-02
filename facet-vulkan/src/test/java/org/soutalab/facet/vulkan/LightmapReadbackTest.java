package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.nio.ByteBuffer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lightmap readback's pure halves: the texel census and the capture
 * comparison over synthetic texels, the grid/census/form line shapes,
 * the bound-extent registry, and the UV footprint census the assembler
 * seat prints (a {@link LightChainDump} walk over a synthetic shadow).
 * The device half (the probe's deferred copy) is exercised only by the
 * leg; its wiring is pinned by {@code LightmapReadbackWiringTest}.
 */
class LightmapReadbackTest {

    private static final int GL_UNSIGNED_BYTE = 0x1401;

    @Test void gateDefaultsOffAndFiltersUnset() {
        assertFalse(LightmapReadback.ENABLED, "no readback property in the test run");
        assertEquals(-1L, LightmapReadback.TARGET_PROGRAM, "no program filter in the test run");
        assertEquals(1, LightmapReadback.TARGET_UNIT, "the lightmap unit is the default target");
        assertEquals(LightmapReadback.DEFAULT_MAX_READS, LightmapReadback.MAX_READS);
        assertTrue(LightmapReadback.accepts(36L), "an unset filter accepts every sink program");
    }

    @Test void texelCensusCountsBlackAndChannelRanges() {
        // 2x2: one black texel, one white, one red-only, one dim green.
        ByteBuffer bytes = ByteBuffer.wrap(new byte[]{
                0, 0, 0, (byte) 255,
                (byte) 255, (byte) 255, (byte) 255, (byte) 255,
                (byte) 200, 0, 0, 0,
                0, 16, 0, (byte) 128,
        });
        LightmapReadback.TexelCensus census = LightmapReadback.censusTexels(bytes, 4);
        assertEquals(4, census.texels());
        assertEquals(1, census.black(), "only the all-zero RGB texel is black; alpha does not rescue it");
        assertEquals(0, census.min()[0]);
        assertEquals(255, census.max()[0]);
        assertEquals(255, census.max()[1], "the white texel's G is the channel max");
        assertEquals(271L, census.sum()[1], "G sums over all four texels: 0 + 255 + 0 + 16");
        assertEquals(0, census.min()[2]);
        assertEquals(255, census.max()[2]);
        assertEquals(200L + 255L, census.sum()[0]);
        assertTrue(census.fnv() != 0L, "the hash names the content");
        LightmapReadback.TexelCensus again = LightmapReadback.censusTexels(bytes, 4);
        assertEquals(census.fnv(), again.fnv(), "the hash is a pure function of the bytes");
    }

    @Test void captureDiffFindsTheFirstDifferingTexel() {
        ByteBuffer device = ByteBuffer.wrap(new byte[]{
                10, 20, 30, 40,
                50, 60, 70, 80,
                90, 100, 110, 120,
        });
        ByteBuffer same = ByteBuffer.wrap(new byte[]{
                10, 20, 30, 40,
                50, 60, 70, 80,
                90, 100, 110, 120,
        });
        LightmapReadback.CaptureDiff equal = LightmapReadback.diffCapture(device, same, 3);
        assertEquals(3, equal.equal());
        assertEquals(0, equal.maxAbsDiff());
        assertEquals(-1, equal.firstDiffTexel());
        assertNull(equal.deviceTexel());

        ByteBuffer drifted = ByteBuffer.wrap(new byte[]{
                10, 20, 30, 40,
                50, 65, 70, 80,
                0, 100, 110, 120,
        });
        LightmapReadback.CaptureDiff diff = LightmapReadback.diffCapture(device, drifted, 3);
        assertEquals(1, diff.equal());
        assertEquals(90, diff.maxAbsDiff(), "the largest channel difference anywhere, not just the first");
        assertEquals(1, diff.firstDiffTexel());
        assertEquals(60, diff.deviceTexel()[1]);
        assertEquals(65, diff.captureTexel()[1]);
    }

    @Test void gridLinePrintsStoredRgPairsPerRow() {
        ByteBuffer bytes = ByteBuffer.wrap(new byte[]{
                0x0A, 0x0B, 0, 0, (byte) 0xFF, 0x00, 0, 0,
                0x12, 0x34, 0, 0, 0x00, 0x00, 0, 0,
        });
        String row0 = LightmapReadback.gridLine(36L, 19L, bytes, 2, 0);
        assertTrue(row0.contains("FACET_LIGHTMAP_READBACK_GRID prog=36 gl=19 row=0 rg=0a0bff00"),
                "row 0 is the two texels' R,G pairs in order: " + row0);
        String row1 = LightmapReadback.gridLine(36L, 19L, bytes, 2, 1);
        assertTrue(row1.contains("row=1 rg=12340000"), "row 1 reads the second row's texels: " + row1);
    }

    @Test void censusAndFormLinesCarryTheirMarkers() {
        LightmapReadback.TexelCensus census = LightmapReadback.censusTexels(
                ByteBuffer.wrap(new byte[]{0, 0, 0, 0}), 1);
        String line = LightmapReadback.censusLine(36L, 1, 19L, 0xABCDL, 3L, 7L, 1, 1,
                VK10.VK_FORMAT_R8G8B8A8_UNORM, census, 2);
        assertTrue(line.contains("FACET_LIGHTMAP_READBACK prog=36 unit=1 gl=19 image=0xabcd gen=3 writes=7"),
                line);
        assertTrue(line.contains("size=1x1 fmt=R8G8B8A8_UNORM(37) texels=1 black=1 blackFrac=1.0"), line);
        assertTrue(line.contains("dropped=2"), line);
        String form = LightmapReadback.formLine(36L, 1, 19L, "layout", "layout=GENERAL");
        assertTrue(form.contains("FACET_LIGHTMAP_READBACK_FORM prog=36 unit=1 gl=19 form=layout detail=layout=GENERAL"),
                form);
    }

    @Test void supportedFormatsAreTheFourByteFamily() {
        assertTrue(LightmapReadback.supportedFormat(VK10.VK_FORMAT_R8G8B8A8_UNORM));
        assertTrue(LightmapReadback.supportedFormat(VK10.VK_FORMAT_B8G8R8A8_SRGB));
        assertFalse(LightmapReadback.supportedFormat(VK10.VK_FORMAT_R32_SFLOAT));
        assertFalse(LightmapReadback.supportedFormat(VK10.VK_FORMAT_R8G8_UNORM));
    }

    @Test void extentRegistryIsKeyedByProgramAndUnit() {
        long program = 0x5EEDL;
        assertNull(LightmapReadback.boundUnitExtent(program, 1), "nothing recorded yet");
        LightmapReadback.noteBoundUnitExtent(program, 1, 16, 16);
        int[] extent = LightmapReadback.boundUnitExtent(program, 1);
        assertEquals(16, extent[0]);
        assertEquals(16, extent[1]);
        assertNull(LightmapReadback.boundUnitExtent(program, 2), "another unit is another entry");
        assertNull(LightmapReadback.boundUnitExtent(program + 1, 1), "another program is another entry");
        LightmapReadback.noteBoundUnitExtent(program, 1, 32, 8);
        assertEquals(32, LightmapReadback.boundUnitExtent(program, 1)[0], "a changed extent replaces");
    }

    @Test void uvFootprintNamesTheTexelsTheValuesPointAt() {
        // Four vertices, UBYTE normalized pairs (u, v) with 2 pad bytes per vertex:
        // (0,0) -> texel (0,0); (255,255) -> (15,15); (128,0) -> (8,0); (0,128) -> (0,8).
        ByteBuffer shadow = ByteBuffer.allocate(16);
        shadow.put(0, (byte) 0).put(1, (byte) 0);
        shadow.put(4, (byte) 255).put(5, (byte) 255);
        shadow.put(8, (byte) 128).put(9, (byte) 0);
        shadow.put(12, (byte) 0).put(13, (byte) 128);
        LightChainDump.UvFootprint footprint = LightChainDump.censusLightUv(
                shadow, 0L, 4, GL_UNSIGNED_BYTE, 2, true, 4, 16, 16);
        assertEquals(4, footprint.verts());
        assertEquals(0, footprint.texelMin()[0]);
        assertEquals(15, footprint.texelMax()[0]);
        assertEquals(0, footprint.texelMin()[1]);
        assertEquals(15, footprint.texelMax()[1]);
        assertEquals(4, footprint.distinct(), "four distinct texels named");
        String line = LightChainDump.uvLine(36L, 44L, 2, 16, 16, footprint);
        assertTrue(line.contains("FACET_LIGHTCHAIN_UV prog=36 sinkProg=44 loc=2 extent=16x16 verts=4"), line);
        assertTrue(line.contains("texelX=[0..15] texelY=[0..15] distinct=4"), line);
        assertTrue(line.contains("maskRows=8080"), "row 0 names x=0 and x=8: " + line);
        assertTrue(line.contains(",8000,"), "row 8 names x=0 only: " + line);
    }

    @Test void uvFootprintRefusesAOneComponentColumn() {
        ByteBuffer shadow = ByteBuffer.allocate(8);
        assertNull(LightChainDump.censusLightUv(shadow, 0L, 4, GL_UNSIGNED_BYTE, 1, true, 2, 16, 16),
                "a one-component column has no second coordinate to footprint");
        String form = LightChainDump.uvFormLine(36L, 44L, 2, "noextent");
        assertTrue(form.contains("FACET_LIGHTCHAIN_UV prog=36 sinkProg=44 loc=2 form=noextent"), form);
    }
}
