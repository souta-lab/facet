package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.DepthCompareOp;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32A32_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32B32_UINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32G32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SFLOAT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_SINT;
import static org.lwjgl.vulkan.VK10.VK_FORMAT_R32_UINT;

/**
 * The window submission dump contract (LEG-HAND-VERTEXDUMP-2026-12-02
 * section 4, step 2): step 1 cleared the captured payload, so the
 * hand/model presentation split lives in the window's conversion of the
 * payload into a real draw, and the dump prints that conversion's facts
 * - the patched uniform slice read back, the repack's result and the
 * pipeline's attribute layout, the bind state, and the baked pipeline
 * state. This contract pins:
 *
 * <ul>
 *   <li>the gate discipline: disarmed, {@code create()} is null;</li>
 *   <li>the readback: matrices, the std140 normal matrix and the int
 *       fields are read from the slice through the field-offset lookup,
 *       and an undeclared field (offset &lt; 0, the patch writer's
 *       silent skip) reads back as absent, never as a value;</li>
 *   <li>the format conversion: the dump's format mapping and size table
 *       are the pipeline factory's own, and the attribute table packs
 *       offsets in list order to the pipeline stride;</li>
 *   <li>the bit-exact equality the verdict table reads, the
 *       configuration window and budgets, the kind filter, and the dump
 *       line's shape;</li>
 *   <li>the wiring by source shape: the dump exists only behind its
 *       debug gate, the windows observe through a null check at the
 *       submission seat, and the executor's baked-state accessor reads
 *       the same composition the pipeline request is built from.</li>
 * </ul>
 */
class HandWindowDumpContractTest {

    private static final float EPS = 1.0e-6f;

    /** The test slice's field offsets: four mat4 seats, the mat3, two ints. */
    private static final Map<String, Integer> OFFSETS = Map.of(
            "iris_ModelViewMatrix", 0,
            "iris_ModelViewMatrixInverse", 64,
            "iris_ProjectionMatrix", 128,
            "iris_ProjectionMatrixInverse", 192,
            "iris_NormalMatrix", 256,
            "renderStage", 304,
            "currentRenderedItemId", 308);

    private static ToIntFunction<String> offsets() {
        return name -> OFFSETS.getOrDefault(name, -1);
    }

    private static float[] identity() {
        float[] m = new float[16];
        m[0] = 1.0f;
        m[5] = 1.0f;
        m[10] = 1.0f;
        m[15] = 1.0f;
        return m;
    }

    private static MemorySegment slice() {
        // The production slice is a mapped native segment, so the fixture
        // is an aligned native allocation too (a heap byte[] segment would
        // refuse the aligned float/int accesses the readback performs).
        return Arena.ofAuto().allocate(512, 16);
    }

    private static void putMatrix(MemorySegment slice, int offset, float[] matrix) {
        for (int i = 0; i < 16; i++) {
            slice.set(ValueLayout.JAVA_FLOAT, offset + (long) i * Float.BYTES, matrix[i]);
        }
    }

    private static Lane2CaptureSession.Payload payload(float[] modelView, float[] projection,
                                                       long textureView, int renderedItemId) {
        return new Lane2CaptureSession.Payload(new byte[0], 4, 7, modelView, projection,
                textureView, 7L, 0, PackVertexRepack.DrawConstants.NONE, false, renderedItemId);
    }

    private static HandWindowDump.Submission submission(
            Lane2CaptureLedger.InputKind kind, Lane2CaptureSession.Payload payload,
            MemorySegment slice, ToIntFunction<String> offsets, long descriptorSet,
            PackFrameExecutor.WindowBakedState baked) {
        return new HandWindowDump.Submission(
                123L, 45L, kind, "gbuffers_entities", false, payload,
                new PackVertexRepack.Result(new byte[0], 24, 28, 0b101L, 1, 2),
                List.of(new PackVertexRepack.Attribute("iris_Vertex", 4,
                                PackVertexRepack.Scalar.FLOAT, 0),
                        new PackVertexRepack.Attribute("", 2,
                                PackVertexRepack.Scalar.FLOAT, 2)),
                111L, 222L, slice, offsets, 0xAAAAL, 0xBBBBL, descriptorSet, true,
                1280, 720, baked);
    }

    private static PackFrameExecutor.WindowBakedState baked() {
        return new PackFrameExecutor.WindowBakedState(
                true, true, false, 4, DepthCompareOp.LESS, 126);
    }

    // ------------------------------------------------------------- gate

    @Test
    void createIsNullWhileTheGateIsOff() {
        System.clearProperty("facet.debug.handWindowDump");
        assertNull(HandWindowDump.create(),
                "the disarmed state is the absence of the dump");
    }

    @Test
    void createArmsWhenTheGateIsOn() {
        System.setProperty("facet.debug.handWindowDump", "1");
        try {
            assertNotNull(HandWindowDump.create());
        } finally {
            System.clearProperty("facet.debug.handWindowDump");
        }
    }

    // --------------------------------------------------------- readback

    @Test
    void readMatrixReadsBackThePatchedValues() {
        MemorySegment slice = slice();
        float[] matrix = identity();
        matrix[12] = 3.5f;
        matrix[13] = -2.25f;
        putMatrix(slice, OFFSETS.get("iris_ModelViewMatrix"), matrix);
        float[] read = HandWindowDump.readMatrix(slice, offsets(), "iris_ModelViewMatrix");
        assertNotNull(read);
        assertEquals(3.5f, read[12], EPS);
        assertEquals(-2.25f, read[13], EPS);
        assertEquals(1.0f, read[0], EPS);
        assertEquals(0.0f, read[1], EPS);
    }

    @Test
    void readbackIsAbsentForAnUndeclaredField() {
        MemorySegment slice = slice();
        ToIntFunction<String> none = name -> -1;
        assertNull(HandWindowDump.readMatrix(slice, none, "iris_ModelViewMatrix"),
                "offset < 0 is the writer's silent skip, read back as absent");
        assertNull(HandWindowDump.readNormalMatrix(slice, none, "iris_NormalMatrix"));
        assertNull(HandWindowDump.readInt(slice, none, "renderStage"));
        assertNull(HandWindowDump.readMatrix(null, offsets(), "iris_ModelViewMatrix"));
    }

    @Test
    void readNormalMatrixReadsTheStd140Columns() {
        MemorySegment slice = slice();
        int base = OFFSETS.get("iris_NormalMatrix");
        // Three columns at a 16-byte stride; the padding float of each
        // column carries junk the reader must not pick up.
        for (int col = 0; col < 3; col++) {
            for (int row = 0; row < 3; row++) {
                slice.set(ValueLayout.JAVA_FLOAT,
                        base + (long) col * 16 + (long) row * Float.BYTES,
                        col * 10.0f + row + 1.0f);
            }
            slice.set(ValueLayout.JAVA_FLOAT, base + (long) col * 16 + 12L, 999.0f);
        }
        float[] normal = HandWindowDump.readNormalMatrix(slice, offsets(), "iris_NormalMatrix");
        assertNotNull(normal);
        assertEquals(9, normal.length);
        assertEquals(1.0f, normal[0], EPS);
        assertEquals(3.0f, normal[2], EPS);
        assertEquals(11.0f, normal[3], EPS);
        assertEquals(23.0f, normal[8], EPS);
    }

    @Test
    void readIntReadsBackThePatchedValue() {
        MemorySegment slice = slice();
        slice.set(ValueLayout.JAVA_INT, OFFSETS.get("renderStage"), 11);
        slice.set(ValueLayout.JAVA_INT, OFFSETS.get("currentRenderedItemId"), -1);
        assertEquals(11, HandWindowDump.readInt(slice, offsets(), "renderStage"));
        assertEquals(-1, HandWindowDump.readInt(slice, offsets(), "currentRenderedItemId"));
    }

    // ---------------------------------------------------- format mirror

    @Test
    void vertexFormatMirrorsTheFactoryMapping() {
        assertEquals(VK_FORMAT_R32_SFLOAT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.FLOAT, 1));
        assertEquals(VK_FORMAT_R32G32_SFLOAT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.FLOAT, 2));
        assertEquals(VK_FORMAT_R32G32B32_SFLOAT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.FLOAT, 3));
        assertEquals(VK_FORMAT_R32G32B32A32_SFLOAT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.FLOAT, 4));
        assertEquals(VK_FORMAT_R32_UINT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.UINT, 1));
        assertEquals(VK_FORMAT_R32G32B32A32_UINT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.UINT, 4));
        assertEquals(VK_FORMAT_R32_SINT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.SINT, 1));
        assertEquals(VK_FORMAT_R32G32B32_SINT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.SINT, 3));
        assertEquals(VK_FORMAT_R32G32B32A32_SINT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.SINT, 4));
        // The component count clamps to 1..4, as the factory's does.
        assertEquals(VK_FORMAT_R32_SFLOAT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.FLOAT, 0));
        assertEquals(VK_FORMAT_R32G32B32A32_SFLOAT,
                HandWindowDump.vertexFormat(PackVertexRepack.Scalar.FLOAT, 7));
    }

    @Test
    void formatSizeFollowsTheFactoryTable() {
        assertEquals(4, HandWindowDump.formatSize(VK_FORMAT_R32_SFLOAT));
        assertEquals(4, HandWindowDump.formatSize(VK_FORMAT_R32_UINT));
        assertEquals(8, HandWindowDump.formatSize(VK_FORMAT_R32G32_SFLOAT));
        assertEquals(8, HandWindowDump.formatSize(VK_FORMAT_R32G32_SINT));
        assertEquals(12, HandWindowDump.formatSize(VK_FORMAT_R32G32B32_UINT));
        assertEquals(16, HandWindowDump.formatSize(VK_FORMAT_R32G32B32A32_SFLOAT));
    }

    @Test
    void attributeFactsPackOffsetsInListOrder() {
        List<HandWindowDump.AttributeFact> facts = HandWindowDump.attributeFacts(List.of(
                new PackVertexRepack.Attribute("iris_Vertex", 4,
                        PackVertexRepack.Scalar.FLOAT, 0),
                new PackVertexRepack.Attribute("", 2,
                        PackVertexRepack.Scalar.FLOAT, 2),
                new PackVertexRepack.Attribute(null, 1,
                        PackVertexRepack.Scalar.UINT, 3)));
        assertEquals(3, facts.size());
        assertEquals(0, facts.get(0).offsetBytes());
        assertEquals(16, facts.get(1).offsetBytes());
        assertEquals(24, facts.get(2).offsetBytes());
        assertEquals(VK_FORMAT_R32_UINT, facts.get(2).format());
        assertEquals("", facts.get(2).name(), "a null reflected name reads as empty");
        assertEquals(28, HandWindowDump.pipelineStride(facts));
        assertEquals(0, HandWindowDump.pipelineStride(List.of()));
    }

    // ---------------------------------------------------------- equality

    @Test
    void matricesEqualIsBitExact() {
        float[] a = identity();
        float[] b = identity();
        assertTrue(HandWindowDump.matricesEqual(a, b));
        b[12] = 0.5f;
        assertFalse(HandWindowDump.matricesEqual(a, b));
        float[] negativeZero = identity();
        negativeZero[1] = -0.0f;
        assertFalse(HandWindowDump.matricesEqual(a, negativeZero),
                "a zero's sign is a bit difference, not an equality");
        float[] nanA = identity();
        nanA[0] = Float.NaN;
        float[] nanB = identity();
        nanB[0] = Float.NaN;
        assertTrue(HandWindowDump.matricesEqual(nanA, nanB),
                "the same NaN bits are the same value");
        assertFalse(HandWindowDump.matricesEqual(null, a));
        assertFalse(HandWindowDump.matricesEqual(a, null));
        assertFalse(HandWindowDump.matricesEqual(new float[8], a));
    }

    // ----------------------------------------------------------- config

    @Test
    void configWindowIsHalfOpenAndClamps() {
        HandWindowDump.Config config = HandWindowDump.parseConfig(10, 4, 16);
        assertFalse(config.inWindow(9));
        assertTrue(config.inWindow(10));
        assertTrue(config.inWindow(13));
        assertFalse(config.inWindow(14));
        HandWindowDump.Config clamped = HandWindowDump.parseConfig(0, -1, -2);
        assertEquals(0, clamped.frameCount());
        assertEquals(0, clamped.maxPerKind());
        assertFalse(clamped.inWindow(0));
    }

    // --------------------------------------------------------- describe

    @Test
    void describePrintsTheWholeFactSet() {
        MemorySegment slice = slice();
        float[] modelView = identity();
        modelView[12] = 3.5f;
        putMatrix(slice, OFFSETS.get("iris_ModelViewMatrix"), modelView);
        putMatrix(slice, OFFSETS.get("iris_ProjectionMatrix"), identity());
        putMatrix(slice, OFFSETS.get("iris_ModelViewMatrixInverse"), identity());
        putMatrix(slice, OFFSETS.get("iris_ProjectionMatrixInverse"), identity());
        slice.set(ValueLayout.JAVA_INT, OFFSETS.get("renderStage"), 11);
        slice.set(ValueLayout.JAVA_INT, OFFSETS.get("currentRenderedItemId"), -1);
        // The payload's projection differs from the slice's: projEq reads false.
        float[] payloadProjection = identity();
        payloadProjection[0] = 2.0f;
        var payload = payload(modelView, payloadProjection, 99L, -1);
        String line = HandWindowDump.describe(
                submission(Lane2CaptureLedger.InputKind.MODEL, payload, slice, offsets(),
                        0xCCCCL, baked()));
        assertTrue(line.startsWith("FACET_HAND_WINDOW_DUMP frame=123 id=45"), line);
        assertTrue(line.contains("kind=MODEL seat=model"), line);
        assertTrue(line.contains("prog=gbuffers_entities shadow=false"), line);
        assertTrue(line.contains("ubo={mv=["), line);
        assertTrue(line.contains("stage=11 item=-1"), line);
        assertTrue(line.contains("mvEq=true"), line);
        assertTrue(line.contains("projEq=false"), line);
        assertTrue(line.contains("repack={verts=24 stride=28 filled=0x5 unknown=1"
                + " droppedTail=2}"), line);
        assertTrue(line.contains("loc0:iris_Vertex:FLOATx4:fmt"
                + VK_FORMAT_R32G32B32A32_SFLOAT + ":off0"), line);
        assertTrue(line.contains("loc2:-:FLOATx2:fmt"
                + VK_FORMAT_R32G32_SFLOAT + ":off16"), line);
        assertTrue(line.contains("pipeStride=24"), line);
        assertTrue(line.contains("staged={buf=111 off=222}"), line);
        assertTrue(line.contains("bind={pipe=0xaaaa layout=0xbbbb set=0xcccc"
                + " texView=99 texSampler=7 texBound=true target=1280x720}"), line);
        assertTrue(line.contains("baked={depthTest=true depthWrite=true cullBack=false"
                + " compare=LESS topology=4 depthFormat=126}"), line);
    }

    @Test
    void describePrintsAbsentForUnwrittenFields() {
        ToIntFunction<String> none = name -> -1;
        var payload = payload(identity(), identity(), 0L, -1);
        String line = HandWindowDump.describe(
                submission(Lane2CaptureLedger.InputKind.HAND, payload, slice(), none,
                        0L, null));
        assertTrue(line.contains("kind=HAND seat=plain"), line);
        assertTrue(line.contains("ubo={mv=absent mvInv=absent proj=absent projInv=absent"
                + " normal=absent stage=absent item=absent}"), line);
        assertTrue(line.contains("mvEq=- projEq=-"), line);
        assertTrue(line.contains("set=0x0"), line);
        assertTrue(line.contains("baked=absent"), line);
    }

    // ---------------------------------------------------------- observe

    @Test
    void observeFiltersKindsAndBoundsPerKind() {
        HandWindowDump dump = new HandWindowDump(HandWindowDump.parseConfig(123, 1, 1));
        var payload = payload(identity(), identity(), 0L, -1);
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream original = System.out;
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            dump.observe(submission(Lane2CaptureLedger.InputKind.HAND, payload,
                    slice(), offsets(), 1L, baked()));
            dump.observe(submission(Lane2CaptureLedger.InputKind.HAND, payload,
                    slice(), offsets(), 1L, baked()));
            dump.observe(submission(Lane2CaptureLedger.InputKind.ENTITY, payload,
                    slice(), offsets(), 1L, baked()));
        } finally {
            System.setOut(original);
        }
        String out = captured.toString(StandardCharsets.UTF_8);
        assertEquals(1, out.lines().filter(line -> line.contains("FACET_HAND_WINDOW_DUMP"))
                        .count(),
                "the per-kind budget admits one HAND line; ENTITY is not observed");
    }

    // ----------------------------------------------------------- wiring

    private static String source(String relative) throws IOException {
        Path direct = Path.of("src/main/java").resolve(relative);
        String text = Files.isRegularFile(direct)
                ? Files.readString(direct)
                : Files.readString(Path.of("facet-vulkan").resolve(direct));
        return text.replace("\r\n", "\n");
    }

    @Test
    void dumpExistsOnlyBehindItsDebugGate() throws IOException {
        String dump = source("org/soutalab/facet/vulkan/pack/HandWindowDump.java");
        assertTrue(dump.contains("if (!DebugProps.bool(\"facet.debug.handWindowDump\"))"),
                "creation resolves through the shared switch parse");
        assertTrue(dump.contains("facet.debug.handWindowDumpFrame")
                        && dump.contains("facet.debug.handWindowDumpFrames")
                        && dump.contains("facet.debug.handWindowDumpMaxPerKind"),
                "the whole configuration surface is property-driven");
        assertTrue(dump.contains("FACET_HAND_WINDOW_DUMP"),
                "the readout marker exists");
    }

    @Test
    void windowsObserveThroughANullCheckAtTheSubmissionSeat() throws IOException {
        String windows = source("org/soutalab/facet/vulkan/pack/PackLane2Windows.java");
        assertTrue(windows.contains(
                        "private final HandWindowDump windowDump = HandWindowDump.create();"),
                "the windows hold the dump, or nothing while disarmed");
        assertTrue(windows.contains("if (windowDump != null)"),
                "the submission seat's only armed cost is the null check");
        assertTrue(windows.contains("windowDump.observe(new HandWindowDump.Submission("),
                "observation rides the draw's own submission facts");
        assertTrue(windows.contains("patchUniforms(ubo.segment(), payload, input, shadow);"),
                "the observation seat sits after the uniform patch it reads back");
    }

    @Test
    void seatLabelsMatchStepOnesSpelling() {
        assertEquals("model", HandWindowDump.seatOf(
                Lane2CaptureLedger.InputKind.MODEL, -1));
        assertEquals("model", HandWindowDump.seatOf(
                Lane2CaptureLedger.InputKind.MODEL, 42));
        assertEquals("item", HandWindowDump.seatOf(
                Lane2CaptureLedger.InputKind.HAND, 42));
        assertEquals("plain", HandWindowDump.seatOf(
                Lane2CaptureLedger.InputKind.HAND, -1));
    }

    @Test
    void bakedStateAccessorReadsThePipelineComposition() throws IOException {
        String executor = source("org/soutalab/facet/vulkan/pack/PackFrameExecutor.java");
        assertTrue(executor.contains(
                        "WindowBakedState windowBakedState(String programName,"
                                + " ActiveRenderTargets targets)"),
                "the accessor exists on the executor");
        assertTrue(executor.contains("spec.get().depthWrite()")
                        && executor.contains("spec.get().faceCullEnabled()")
                        && executor.contains("spec.get().depthCompareOp()"),
                "the accessor reads the program spec's own state");
        assertTrue(executor.contains("depthFormat != 0, spec.depthWrite(),"
                        + " spec.faceCullEnabled(),"),
                "the pipeline request is composed from the same spec and target facts");
    }
}
