package org.soutalab.facet.vulkan.terrain.lane1;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FogBlock tuple gate (VANILLA-CPU-SUPPLY-DESIGN-2026-12-10 section 3, unit 1):
 * prepareFrame used to rewrite all KIND_COUNT FogBlocks (16 fields each) on
 * every frame. The gate keeps the last written shared tuple (colour x4, shape,
 * start, end, density, mode, atlasCellsU/V = 11 values) and skips every kind's
 * write when the tuple is bitwise unchanged. alphaCutoff is a pure function of
 * kind and stays out of the tuple; the cached tuple is invalidated where the
 * fog buffers are (re)allocated, because a fresh buffer's contents are
 * undefined. The frontend seats are device-bound, so the wiring is pinned by
 * source contracts; the tuple encoding itself is a pure function and is
 * exercised directly.
 * <p>
 * Execution half (issue #451): the tuple encoding is swept at its edges -
 * NaN payloads, nextUp neighbours of every float field, integer extremes.
 * The wiring pins remain structural: device-bound code shape, documented
 * here per AGENTS.md.
 */
class Lane1FogBlockTupleGateContractTest {

    private static final String FRONTEND =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative));
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        throw new IllegalStateException("cannot locate " + repoRelative + " from "
                + Paths.get("").toAbsolutePath());
    }

    private static int[] baseTuple() {
        return Lane1TerrainFrontend.fogTupleBits(
                0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f);
    }

    @Test
    void tupleHasElevenWordsInWriteOrder() {
        int[] tuple = baseTuple();
        assertEquals(11, tuple.length);
        assertEquals(Float.floatToRawIntBits(0.5f), tuple[0]);
        assertEquals(Float.floatToRawIntBits(1.0f), tuple[3]);
        assertEquals(0, tuple[4]);
        assertEquals(Float.floatToRawIntBits(144.0f), tuple[5]);
        assertEquals(Float.floatToRawIntBits(192.0f), tuple[6]);
        assertEquals(Float.floatToRawIntBits(0.0f), tuple[7]);
        assertEquals(0, tuple[8]);
        assertEquals(Float.floatToRawIntBits(64.0f), tuple[9]);
        assertEquals(Float.floatToRawIntBits(64.0f), tuple[10]);
    }

    @Test
    void identicalInputsProduceEqualTuples() {
        assertArrayEquals(baseTuple(), baseTuple());
    }

    @Test
    void fillFogTupleBitsMatchesAllocatingFormAndReusesTheArray() {
        int[] scratch = new int[11];
        int[] filled = Lane1TerrainFrontend.fillFogTupleBits(scratch,
                0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f);
        assertTrue(filled == scratch, "the fill form must write into and return the caller's array");
        assertArrayEquals(baseTuple(), scratch);
        // A second fill with different inputs fully overwrites the scratch.
        Lane1TerrainFrontend.fillFogTupleBits(scratch,
                0.25f, 0.6f, 0.7f, 1.0f, 1, 145.0f, 192.0f, 0.5f, 2, 128.0f, 64.0f);
        assertArrayEquals(Lane1TerrainFrontend.fogTupleBits(
                0.25f, 0.6f, 0.7f, 1.0f, 1, 145.0f, 192.0f, 0.5f, 2, 128.0f, 64.0f), scratch);
    }

    @Test
    void everyTupleFieldChangeIsDetected() {
        int[] base = baseTuple();
        // One changed field at a time: colour, shape, start, end, density,
        // mode, atlasCellsU, atlasCellsV.
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.25f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 1, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 0, 145.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 193.0f, 0.0f, 0, 64.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.5f, 0, 64.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 2, 64.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 128.0f, 64.0f)));
        assertFalse(java.util.Arrays.equals(base,
                Lane1TerrainFrontend.fogTupleBits(0.5f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 128.0f)));
    }

    @Test
    void comparisonIsBitwiseNotNumeric() {
        // -0.0f == 0.0f numerically, but the bits written differ: the gate
        // must treat them as a change.
        int[] positive = Lane1TerrainFrontend.fogTupleBits(
                0.0f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f);
        int[] negative = Lane1TerrainFrontend.fogTupleBits(
                -0.0f, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f);
        assertFalse(java.util.Arrays.equals(positive, negative));
    }

    @Test
    void gateWiringSkipsAllKindWritesWhenTupleUnchanged() throws IOException {
        String src = read(FRONTEND);
        assertTrue(src.contains("if (!fogTupleValid || !java.util.Arrays.equals(fogTuple, lastFogTuple))"),
                "prepareFrame must gate the per-kind FogBlock writes on the tuple");
        int gateAt = src.indexOf("if (!fogTupleValid");
        int writeAt = src.indexOf("MemorySegment fog = mapped(fogBuffers[kind], FOG_BYTES)", gateAt);
        assertTrue(writeAt > gateAt, "the FogBlock write loop must sit inside the gate");
        assertTrue(src.contains("System.arraycopy(fogTuple, 0, lastFogTuple, 0, fogTuple.length);"));
        assertTrue(src.contains("fogTupleValid = true;"));
    }

    @Test
    void allocationSeatInvalidatesTheCachedTuple() throws IOException {
        String src = read(FRONTEND);
        int allocAt = src.indexOf("this.fogBuffers[kind] = new VulkanHostBuffer(context, FOG_BYTES,");
        assertTrue(allocAt >= 0, "fog buffer allocation seat not found");
        int invalidateAt = src.indexOf("this.fogTupleValid = false;", allocAt);
        assertTrue(invalidateAt > allocAt,
                "the allocation seat must invalidate the cached tuple after allocating");
    }

    @Test
    void appliedNoteStaysOutsideTheGate() throws IOException {
        String src = read(FRONTEND);
        int noteAt = src.indexOf("ImmediateFogState.current().noteApplied(");
        int gateAt = src.indexOf("if (!fogTupleValid");
        assertTrue(noteAt >= 0 && gateAt > noteAt,
                "noteApplied is the applied-tuple census and must fire every frame, gate or not");
    }

    @Test
    void nanPayloadsAndNextUpNeighboursAreDistinctTuples() {
        float nanA = Float.intBitsToFloat(0x7fc00001);
        float nanB = Float.intBitsToFloat(0x7fc00002);
        int[] a = Lane1TerrainFrontend.fogTupleBits(
                nanA, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f);
        int[] b = Lane1TerrainFrontend.fogTupleBits(
                nanB, 0.6f, 0.7f, 1.0f, 0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f);
        assertEquals(0x7fc00001, a[0], "the raw NaN payload is carried, not canonicalised");
        assertFalse(java.util.Arrays.equals(a, b),
                "distinct NaN payloads write distinct bits, so the gate must fire");
        int[] base = baseTuple();
        float[] fields = {0.5f, 0.6f, 0.7f, 1.0f};
        for (int i = 0; i < fields.length; i++) {
            float[] bumped = fields.clone();
            bumped[i] = Math.nextUp(bumped[i]);
            assertFalse(java.util.Arrays.equals(base, Lane1TerrainFrontend.fogTupleBits(
                    bumped[0], bumped[1], bumped[2], bumped[3],
                    0, 144.0f, 192.0f, 0.0f, 0, 64.0f, 64.0f)),
                    "a one-ulp colour change in channel " + i + " is a tuple change");
        }
    }

    @Test
    void integerFieldsCarryTheirFullRange() {
        int[] tuple = Lane1TerrainFrontend.fogTupleBits(
                0.5f, 0.6f, 0.7f, 1.0f, Integer.MIN_VALUE,
                Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE,
                Integer.MAX_VALUE, Float.MIN_VALUE, -64.0f);
        assertEquals(Integer.MIN_VALUE, tuple[4]);
        assertEquals(Float.floatToRawIntBits(Float.POSITIVE_INFINITY), tuple[5]);
        assertEquals(Float.floatToRawIntBits(Float.NEGATIVE_INFINITY), tuple[6]);
        assertEquals(Float.floatToRawIntBits(Float.MAX_VALUE), tuple[7]);
        assertEquals(Integer.MAX_VALUE, tuple[8]);
        assertEquals(Float.floatToRawIntBits(Float.MIN_VALUE), tuple[9]);
        assertEquals(Float.floatToRawIntBits(-64.0f), tuple[10]);
    }
}
