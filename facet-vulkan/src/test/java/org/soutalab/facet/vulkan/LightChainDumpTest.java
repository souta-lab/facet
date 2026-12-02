package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.vulkan.VK10;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The light-chain dump's contracts, driven through its testable cores: the gate
 * (off unless the switch is passed), the target filter, the VkFormat vocabulary
 * (name, numeric class, normalized flag - the (b) candidate's discriminating
 * content), the three line forms, the GLSTATE std140 decode (the camera/fog
 * values the target family multiplies by), and the change-only emission
 * discipline with its process line bound.
 */
class LightChainDumpTest {

    @BeforeEach void resetEmission() {
        LightChainDump.resetForTest();
        LightChainDump.setMaxLinesForTest(LightChainDump.DEFAULT_MAX_LINES);
    }

    @Test void gateIsOffByDefault() {
        assertFalse(LightChainDump.ENABLED);
    }

    @Test void targetFilterAcceptsEveryProgramWhenUnset() {
        assertEquals(-1L, LightChainDump.TARGET_PROGRAM, "no filter property in the test run");
        assertTrue(LightChainDump.accepts(0L));
        assertTrue(LightChainDump.accepts(36L));
        assertTrue(LightChainDump.accepts(Long.MAX_VALUE));
    }

    @Test void formatVocabularyNamesClassAndNormalization() {
        assertEquals("R16G16_UNORM", LightChainDump.formatName(VK10.VK_FORMAT_R16G16_UNORM));
        assertEquals("UNORM", LightChainDump.formatClass(VK10.VK_FORMAT_R16G16_UNORM));
        assertTrue(LightChainDump.formatNormalized(VK10.VK_FORMAT_R16G16_UNORM),
                "UNORM reads normalized - the location-2 conversion question in one flag");

        assertEquals("R8G8B8A8_UNORM", LightChainDump.formatName(VK10.VK_FORMAT_R8G8B8A8_UNORM));
        assertEquals("R32G32B32A32_SFLOAT", LightChainDump.formatName(VK10.VK_FORMAT_R32G32B32A32_SFLOAT));
        assertEquals("FLOAT", LightChainDump.formatClass(VK10.VK_FORMAT_R32G32B32A32_SFLOAT));
        assertFalse(LightChainDump.formatNormalized(VK10.VK_FORMAT_R32G32B32A32_SFLOAT));

        assertEquals("UINT", LightChainDump.formatClass(VK10.VK_FORMAT_R32G32_UINT));
        assertFalse(LightChainDump.formatNormalized(VK10.VK_FORMAT_R32G32_UINT));
        assertEquals("SINT", LightChainDump.formatClass(VK10.VK_FORMAT_R8G8B8_SINT));
        assertEquals("SNORM", LightChainDump.formatClass(VK10.VK_FORMAT_R8_SNORM));
        assertTrue(LightChainDump.formatNormalized(VK10.VK_FORMAT_R8_SNORM));
        assertEquals("USCALED", LightChainDump.formatClass(VK10.VK_FORMAT_R16G16_USCALED));
        assertFalse(LightChainDump.formatNormalized(VK10.VK_FORMAT_R16G16_USCALED),
                "scaled is not normalized: the integer value delivered as a float, unscaled");
        assertEquals("SSCALED", LightChainDump.formatClass(VK10.VK_FORMAT_R8_SSCALED));
        assertEquals("D32_SFLOAT", LightChainDump.formatName(VK10.VK_FORMAT_D32_SFLOAT));
        assertEquals("VK_FORMAT_" + VK10.VK_FORMAT_UNDEFINED,
                LightChainDump.formatName(VK10.VK_FORMAT_UNDEFINED));
    }

    @Test void layoutLineCarriesTheConvertedLocations() {
        // The FP2 terrain family's declared shape: integer tile position, integer
        // state, the vec2 in_light at location 2, colour, integer horizontals,
        // integer height, float height fraction - here with location 2 converted
        // to a normalized 16-bit pair, the (b) candidate's decisive reading.
        String line = LightChainDump.layoutLine(36L, 12, true,
                new int[]{0, 1, 2, 3, 4, 5, 6},
                new int[]{VK10.VK_FORMAT_R32G32B32_SINT, VK10.VK_FORMAT_R32_SINT,
                        VK10.VK_FORMAT_R16G16_UNORM, VK10.VK_FORMAT_R32G32B32_SFLOAT,
                        VK10.VK_FORMAT_R32G32_SINT, VK10.VK_FORMAT_R32_SINT,
                        VK10.VK_FORMAT_R32_SFLOAT},
                new int[]{0, 12, 16, 20, 32, 40, 44});
        assertTrue(line.contains("FACET_LIGHTCHAIN_LAYOUT"), line);
        assertTrue(line.contains("prog=36"), line);
        assertTrue(line.contains("src=span"), line);
        assertTrue(line.contains("stride=12"), line);
        assertTrue(line.contains("loc2=R16G16_UNORM(" + VK10.VK_FORMAT_R16G16_UNORM
                + ")/UNORM/norm=1/off=16"), line);
        assertTrue(line.contains("loc0=R32G32B32_SINT(" + VK10.VK_FORMAT_R32G32B32_SINT
                + ")/SINT/norm=0/off=0"), line);
        assertTrue(line.contains("loc6=R32_SFLOAT(" + VK10.VK_FORMAT_R32_SFLOAT
                + ")/FLOAT/norm=0/off=44"), line);
    }

    @Test void samplersLineCarriesEveryUnit() {
        String line = LightChainDump.samplersLine(36L,
                new long[]{19L, 23L},
                new long[]{0x1111L, 0x2222L},
                new long[]{0x3333L, 0x4444L},
                new int[]{512, 16},
                new int[]{512, 16},
                new int[]{VK10.VK_FORMAT_R8G8B8A8_UNORM, VK10.VK_FORMAT_R8G8B8A8_UNORM},
                new boolean[]{true, false});
        assertTrue(line.contains("FACET_LIGHTCHAIN_SAMPLERS"), line);
        assertTrue(line.contains("prog=36"), line);
        assertTrue(line.contains("unit0={gl=19 view=0x1111 image=0x3333 512x512 "
                + "R8G8B8A8_UNORM(" + VK10.VK_FORMAT_R8G8B8A8_UNORM + ") full=1}"), line);
        assertTrue(line.contains("unit1={gl=23 view=0x2222 image=0x4444 16x16 "
                + "R8G8B8A8_UNORM(" + VK10.VK_FORMAT_R8G8B8A8_UNORM + ") full=0}"), line);
    }

    /** A GLSTATE head with known values at the std140 offsets the shader declares. */
    private static byte[] glStateHead() {
        ByteBuffer bytes = ByteBuffer.allocate(LightChainDump.GLSTATE_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        bytes.putFloat(0, 1.0f).putFloat(20, 1.0f).putFloat(40, 1.0f).putFloat(60, 1.0f);
        bytes.putInt(64, 3).putInt(68, -2).putInt(72, 7);
        bytes.putFloat(80, 0.5f).putFloat(84, 0.25f).putFloat(88, 0.75f);
        bytes.putFloat(96, 0.1f).putFloat(100, 0.2f).putFloat(104, 0.3f).putFloat(108, 1.0f);
        bytes.putFloat(112, 0.01f).putFloat(116, 10.0f).putFloat(120, 100.0f).putFloat(124, 1.5f);
        return bytes.array();
    }

    @Test void glStateLineDecodesTheStd140Layout() {
        String line = LightChainDump.glStateLine(36L, 0, glStateHead());
        assertTrue(line.contains("FACET_LIGHTCHAIN_GLSTATE"), line);
        assertTrue(line.contains("prog=36"), line);
        assertTrue(line.contains("posFloor=(3,-2,7)"), line);
        assertTrue(line.contains("posFract=(0.5,0.25,0.75)"), line);
        assertTrue(line.contains("fogColor=(0.1,0.2,0.3,1.0)"), line);
        assertTrue(line.contains("fogDensity=0.01"), line);
        assertTrue(line.contains("fogStart=10.0"), line);
        assertTrue(line.contains("fogEnd=100.0"), line);
        assertTrue(line.contains("fogScale=1.5"), line);
        assertTrue(line.contains("mvp=[1.0,0.0,0.0,0.0,0.0,1.0"), line);
    }

    @Test void emissionIsChangeOnlyAndBounded() {
        assertTrue(LightChainDump.emitNew("k1", "line one"));
        assertFalse(LightChainDump.emitNew("k1", "line one"), "an unchanged key stays silent");
        assertTrue(LightChainDump.emitNew("k2", "line two"));
        assertEquals(2, LightChainDump.linesForTest());

        LightChainDump.setMaxLinesForTest(2);
        assertFalse(LightChainDump.emitNew("k3", "line three"), "the bound refuses new keys");
        assertTrue(LightChainDump.capMarkedForTest(), "the first suppression marks the cap");
        assertEquals(1, LightChainDump.suppressedForTest());
        assertEquals(2, LightChainDump.linesForTest(), "suppressed lines never count as printed");
    }

    @Test void noteBlockEmitsTheDecodedStateOnlyForGlState() {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            LightChainDump.noteBlock(36L, 0, "GLSTATE", false, 7L, 0x99L, 0L, 128L, false,
                    glStateHead());
            LightChainDump.noteBlock(36L, 1, "QUAD_LISTS", true, 8L, 0x88L, 0L, 256L, false,
                    new byte[LightChainDump.BLOCK_HEAD_BYTES]);
            LightChainDump.noteBlock(36L, 0, "GLSTATE", false, 7L, 0x99L, 0L, 128L, false,
                    glStateHead());
        } finally {
            System.setOut(original);
        }
        String out = captured.toString(StandardCharsets.UTF_8);
        assertEquals(1, countOccurrences(out, "FACET_LIGHTCHAIN_BLOCK prog=36 binding=0"),
                "the repeated identical GLSTATE note stays silent: " + out);
        assertEquals(1, countOccurrences(out, "FACET_LIGHTCHAIN_GLSTATE"),
                "the decode follows the GLSTATE block exactly once: " + out);
        assertEquals(1, countOccurrences(out, "FACET_LIGHTCHAIN_BLOCK prog=36 binding=1"),
                "the storage block prints its own block line: " + out);
        assertTrue(out.contains("name=QUAD_LISTS"), out);
        assertTrue(out.contains("storage=1"), out);
    }

    @Test void noteBlockRecordsTheDummyStandIn() {
        String line = LightChainDump.blockLine(36L, 0, "GLSTATE", false, 0L, 0L, 0L, 64L, true, 0, 0);
        assertTrue(line.contains("dummy=1"), line);
        assertTrue(line.contains("buffer=0"), line);
    }

    // -- the assembler seats (the discrimination leg's carry-over) -----------

    private static final int GL_UNSIGNED_BYTE = 0x1401;
    private static final int GL_UNSIGNED_SHORT = 0x1403;
    private static final int GL_FLOAT = 0x1406;
    private static final int GL_DOUBLE = 0x140A;

    @Test void targetFilterAcceptsEitherProgramNumber() {
        assertTrue(LightChainDump.acceptsEither(36L, 7L));
        assertTrue(LightChainDump.acceptsEither(0L, 0L),
                "with no filter property set, every pair is inside the dump");
    }

    @Test void formatByteSizeMatchesTheSinkWalk() {
        assertEquals(1, LightChainDump.formatByteSize(VK10.VK_FORMAT_R8_UNORM));
        assertEquals(4, LightChainDump.formatByteSize(VK10.VK_FORMAT_R16G16_UNORM));
        assertEquals(4, LightChainDump.formatByteSize(VK10.VK_FORMAT_R8G8B8A8_UNORM));
        assertEquals(8, LightChainDump.formatByteSize(VK10.VK_FORMAT_R32G32_SFLOAT));
        assertEquals(12, LightChainDump.formatByteSize(VK10.VK_FORMAT_R32G32B32_SFLOAT));
        assertEquals(16, LightChainDump.formatByteSize(VK10.VK_FORMAT_R32G32B32A32_SFLOAT));
        assertEquals(16, LightChainDump.formatByteSize(999_999),
                "an unlisted format takes the walk's default, as the sink's table does");
    }

    @Test void layoutAsmLineCarriesBothSidesOfTheConversion() {
        String line = LightChainDump.layoutAsmLine(36L, 7L, false, 16,
                new int[]{0, 2},
                new int[]{VK10.VK_FORMAT_R32G32B32_SFLOAT, VK10.VK_FORMAT_R16G16_UNORM},
                new int[]{0, 12},
                " loc0=buf5/GL_FLOAT(5126)/sz=3/norm=0/off=0/stride=16"
                        + " loc2=buf5/GL_UNSIGNED_SHORT(5123)/sz=2/norm=1/off=12/stride=16");
        assertTrue(line.contains("FACET_LIGHTCHAIN_LAYOUT_ASM prog=36 sinkProg=7"), line);
        assertTrue(line.contains("form=repack stride=16 attribs=2"), line);
        assertTrue(line.contains("loc0=R32G32B32_SFLOAT(" + VK10.VK_FORMAT_R32G32B32_SFLOAT
                + ")/FLOAT/norm=0/off=0"), line);
        assertTrue(line.contains("loc2=R16G16_UNORM(" + VK10.VK_FORMAT_R16G16_UNORM
                + ")/UNORM/norm=1/off=12"),
                "the converted side carries the sink walk's cumulative offsets: " + line);
        assertTrue(line.contains("guest: loc0=buf5/GL_FLOAT(5126)"), line);
        assertTrue(line.contains("loc2=buf5/GL_UNSIGNED_SHORT(5123)/sz=2/norm=1/off=12/stride=16"),
                "the guest side carries the assembler's own resolution: " + line);
    }

    @Test void censusReadsTheNormalizedUshortColumn() {
        ByteBuffer shadow = ByteBuffer.allocate(64).order(ByteOrder.nativeOrder());
        int[][] verts = {{0, 0}, {100, 200}, {0, 0}, {65535, 32768}};
        for (int v = 0; v < verts.length; v++) {
            shadow.putShort(v * 4, (short) verts[v][0]);
            shadow.putShort(v * 4 + 2, (short) verts[v][1]);
        }
        LightChainDump.LightCensus census = LightChainDump.censusLight(
                shadow, 0L, 4, GL_UNSIGNED_SHORT, 2, true, 4);
        assertTrue(census != null);
        assertEquals(4, census.verts());
        assertEquals(2, census.dark(), "the two all-zero vertices are the dark ones");
        assertEquals(0.0, census.rawMin()[0]);
        assertEquals(65535.0, census.rawMax()[0]);
        assertEquals(32768.0, census.rawMax()[1]);
        assertEquals(1.0, census.nrmMax()[0]);
        assertEquals(32768.0 / 65535.0, census.nrmMax()[1], 1e-12);
        assertEquals(0.0, census.first()[0]);
        assertEquals(0.0, census.first()[1]);
    }

    @Test void censusReadsTheFloatColumnWithoutNormalizing() {
        ByteBuffer shadow = ByteBuffer.allocate(64).order(ByteOrder.nativeOrder());
        shadow.putFloat(0, 0.5f);
        shadow.putFloat(4, 0.25f);
        shadow.putFloat(8, 0.0f);
        shadow.putFloat(12, 0.0f);
        LightChainDump.LightCensus census = LightChainDump.censusLight(
                shadow, 0L, 8, GL_FLOAT, 2, false, 2);
        assertTrue(census != null);
        assertEquals(1, census.dark());
        assertEquals(0.5, census.rawMax()[0], 1e-6);
        assertTrue(census.nrmMin() == null && census.nrmMax() == null,
                "a type that does not normalize carries no normalized range");
    }

    @Test void censusRefusesWhatItCannotRead() {
        ByteBuffer shadow = ByteBuffer.allocate(64).order(ByteOrder.nativeOrder());
        assertTrue(LightChainDump.censusLight(shadow, 0L, 8, GL_DOUBLE, 2, false, 2) == null,
                "a type outside the census vocabulary is refused, not misread");
        assertTrue(LightChainDump.censusLight(shadow, 60L, 8, GL_FLOAT, 2, false, 2) == null,
                "a range that would leave the shadow is refused whole");
        assertTrue(LightChainDump.censusLight(shadow, 0L, 8, GL_FLOAT, 2, false, 0) == null,
                "an empty range is refused");
        assertTrue(LightChainDump.censusLight(shadow, 0L, 1, GL_UNSIGNED_BYTE, 1, true, 4) != null,
                "the byte column the terrain family is likeliest to carry reads fine");
    }

    @Test void lightLineCarriesTheCensus() {
        ByteBuffer shadow = ByteBuffer.allocate(64).order(ByteOrder.nativeOrder());
        int[][] verts = {{0, 0}, {100, 200}, {0, 0}, {65535, 32768}};
        for (int v = 0; v < verts.length; v++) {
            shadow.putShort(v * 4, (short) verts[v][0]);
            shadow.putShort(v * 4 + 2, (short) verts[v][1]);
        }
        LightChainDump.LightCensus census = LightChainDump.censusLight(
                shadow, 0L, 4, GL_UNSIGNED_SHORT, 2, true, 4);
        String line = LightChainDump.lightLine(36L, 7L, 2, 123,
                GL_UNSIGNED_SHORT, 2, true, 0L, 4, census);
        assertTrue(line.contains("FACET_LIGHTCHAIN_LIGHT prog=36 sinkProg=7"), line);
        assertTrue(line.contains("name=in_light loc=2 buf=123"), line);
        assertTrue(line.contains("type=GL_UNSIGNED_SHORT(5123)/size=2/norm=1"), line);
        assertTrue(line.contains("src=[0,+4) verts=4 dark=2"), line);
        assertTrue(line.contains("c1=[0.0,32768.0]"), line);
        assertTrue(line.contains("n0=[0.0,1.0]"), line);
        assertTrue(line.contains("first=(0.0,0.0)"), line);
    }

    @Test void lightFormLineNamesTheUnseenForms() {
        String generic = LightChainDump.lightFormLine(36L, 7L, 2, -1,
                GL_FLOAT, 4, false, "generic");
        assertTrue(generic.contains("src=generic"), generic);
        String noshadow = LightChainDump.lightFormLine(36L, 7L, 2, 55,
                GL_UNSIGNED_BYTE, 2, true, "noshadow");
        assertTrue(noshadow.contains("type=GL_UNSIGNED_BYTE(5121)/size=2/norm=1"), noshadow);
        assertTrue(noshadow.contains("src=noshadow"), noshadow);
    }

    @Test void noteSamplersResolvedPrintsTheUnresolvedUnitAsZeroed() {
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            LightChainDump.noteSamplersResolved(36L,
                    new long[]{19L, 77L},
                    new long[]{5L, 0L}, new long[]{6L, 0L},
                    new int[]{16, 0}, new int[]{16, 0},
                    new int[]{VK10.VK_FORMAT_R8G8B8A8_UNORM, 0},
                    new boolean[]{true, false});
        } finally {
            System.setOut(original);
        }
        String out = captured.toString(StandardCharsets.UTF_8);
        assertTrue(out.contains("unit0={gl=19, view=5, image=6, 16x16,"
                + " fmt=R8G8B8A8_UNORM(37), full=1}"), out);
        assertTrue(out.contains("unit1={gl=77, view=0, image=0, 0x0,"
                + " fmt=VK_FORMAT_0(0), full=0}"),
                "a unit whose pushed id names no mirror prints zeroed, never another unit's facts: " + out);
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            count++;
        }
        return count;
    }
}
