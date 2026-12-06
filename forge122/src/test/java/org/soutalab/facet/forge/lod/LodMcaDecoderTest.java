package org.soutalab.facet.forge.lod;

import net.minecraft.init.Blocks;
import net.minecraft.init.Bootstrap;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagByteArray;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the singleplayer .mca supply route (LodMcaDecoder): a hand-written Anvil region
 * file must be visible to the existence probe and decode into the same L1 grid shape the
 * live chunk path produces, without any live World.
 */
class LodMcaDecoderTest {

    @BeforeAll
    static void bootstrap() {
        Bootstrap.register();
    }

    /** Writes one chunk NBT into {@code r.0.0.mca} inside {@code regionDir} at sector 2. */
    private static void writeRegionWithChunk(Path regionDir, int chunkX, int chunkZ,
                                             NBTTagCompound chunkRoot) throws Exception {
        Files.createDirectories(regionDir);
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        CompressedStreamTools.writeCompressed(chunkRoot, baos);
        byte[] compressed = baos.toByteArray();

        int payloadBytes = 4 + 1 + compressed.length;
        int sectorCount = (payloadBytes + 4095) / 4096;
        int slot = (chunkZ & 31) * 32 + (chunkX & 31);
        Path mca = regionDir.resolve("r.0.0.mca");
        try (RandomAccessFile raf = new RandomAccessFile(mca.toFile(), "rw")) {
            raf.setLength(8192L + (long) sectorCount * 4096L);
            raf.seek((long) slot * 4L);
            raf.writeInt((2 << 8) | sectorCount);
            raf.seek(2L * 4096L);
            raf.writeInt(compressed.length + 1);
            raf.writeByte(1); // gzip, as CompressedStreamTools.writeCompressed produces
            raf.write(compressed);
        }
    }

    private static NBTTagCompound stoneChunk(int chunkX, int chunkZ) {
        byte[] blocks = new byte[4096];
        Arrays.fill(blocks, (byte) 1); // stone
        byte[] sky = new byte[2048];
        Arrays.fill(sky, (byte) 0xFF); // sky light 15 everywhere
        NBTTagCompound section = new NBTTagCompound();
        section.setByte("Y", (byte) 4); // y 64..79
        section.setTag("Blocks", new NBTTagByteArray(blocks));
        section.setTag("Data", new NBTTagByteArray(new byte[2048]));
        section.setTag("SkyLight", new NBTTagByteArray(sky));
        section.setTag("BlockLight", new NBTTagByteArray(new byte[2048]));
        NBTTagList sections = new NBTTagList();
        sections.appendTag(section);
        NBTTagCompound level = new NBTTagCompound();
        level.setInteger("xPos", chunkX);
        level.setInteger("zPos", chunkZ);
        level.setTag("Sections", sections);
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Level", level);
        return root;
    }

    @Test
    void decodesStoneChunkFromRegionFile(@TempDir Path tmp) throws Exception {
        Path regionDir = tmp.resolve("region");
        writeRegionWithChunk(regionDir, 0, 0, stoneChunk(0, 0));

        assertTrue(LodDiskStore.hasExistingMcaChunk(regionDir, 0, 0));
        assertFalse(LodDiskStore.hasExistingMcaChunk(regionDir, 1, 0));

        LodMcaDecoder.clearCache();
        assertTrue(LodMcaDecoder.hasChunk(regionDir, 0, 0));
        assertFalse(LodMcaDecoder.hasChunk(regionDir, 3, 3));
        assertFalse(LodMcaDecoder.hasChunk(regionDir, -40, 90));

        LodPalette palette = new LodPalette();
        int stoneMaterial = palette.idForState(Blocks.STONE.getDefaultState(), null, null);
        assertTrue(stoneMaterial != LodPalette.AIR_ID);

        ColumnarSpan.ColumnGrid grid = LodMcaDecoder.decodeChunkL1(regionDir, 0, 0, palette);
        assertNotNull(grid);
        assertEquals(LodColumnIngester.L1_CHUNK_COLS, grid.width);
        for (int col = 0; col < grid.width * grid.width; col++) {
            assertEquals(1, grid.lengths[col], "column " + col + " span count");
            long span = grid.spans[grid.offsets[col]];
            assertEquals(64, ColumnarSpan.yMin(span), "column " + col + " yMin");
            assertEquals(79, ColumnarSpan.yMax(span), "column " + col + " yMax");
            assertEquals(stoneMaterial, ColumnarSpan.materialId(span), "column " + col + " material");
            assertEquals(15, ColumnarSpan.skyLight(span), "column " + col + " skyLight");
        }

        assertNull(LodMcaDecoder.decodeChunkL1(regionDir, 7, 7, palette));
    }

    @Test
    void sectionlessChunkDecodesToEmptyGrid(@TempDir Path tmp) throws Exception {
        Path regionDir = tmp.resolve("region");
        NBTTagCompound level = new NBTTagCompound();
        level.setInteger("xPos", 2);
        level.setInteger("zPos", 0);
        NBTTagCompound root = new NBTTagCompound();
        root.setTag("Level", level);
        writeRegionWithChunk(regionDir, 2, 0, root);

        LodPalette palette = new LodPalette();
        ColumnarSpan.ColumnGrid grid = LodMcaDecoder.decodeChunkL1(regionDir, 2, 0, palette);
        assertNotNull(grid);
        assertEquals(LodColumnIngester.L1_CHUNK_COLS, grid.width);
        for (int len : grid.lengths) {
            assertEquals(0, len);
        }
    }
}
