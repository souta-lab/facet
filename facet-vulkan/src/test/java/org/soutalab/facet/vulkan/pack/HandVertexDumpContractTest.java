package org.soutalab.facet.vulkan.pack;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.core.shader.Lane2CaptureLedger;
import org.soutalab.facet.core.shader.PackVertexRepack;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The registered-input vertex dump contract (DIAG-HAND-TRANSFORM-2026-12-02
 * section 4, step 1): the hand/model presentation split lives in the
 * payload values, so the dump prints them with a CPU recomputation of
 * the clip coordinates. This contract pins:
 *
 * <ul>
 *   <li>the gate discipline: disarmed, {@code create()} is null and a
 *       capture session behaves exactly as without the instrument;
 *       armed, captures still register untouched beside the dump;</li>
 *   <li>the pure maths: raw positions are read with the repack's own
 *       layout convention, the clip recomputation applies
 *       {@code projection * modelView} in column-major order and counts
 *       the clip-volume facts the verdict table reads;</li>
 *   <li>the derived seat label: MODEL is the model seat's alone, a
 *       rendered-item id is the immediate seat's alone;</li>
 *   <li>the configuration window and budgets, and the dump line's
 *       shape;</li>
 *   <li>the wiring by source shape: the dump exists only behind its
 *       debug gate, and the capture session observes through a null
 *       check at the funnel.</li>
 * </ul>
 */
class HandVertexDumpContractTest {

    private static final float EPS = 1.0e-6f;

    private static float[] identity() {
        float[] m = new float[16];
        m[0] = 1.0f;
        m[5] = 1.0f;
        m[10] = 1.0f;
        m[15] = 1.0f;
        return m;
    }

    /** Format 7 (POSITION, stride 12) bytes for the given xyz triples. */
    private static byte[] positionBytes(float... xyz) {
        ByteBuffer buffer = ByteBuffer.allocate(xyz.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float value : xyz) {
            buffer.putFloat(value);
        }
        return buffer.array();
    }

    private static Lane2CaptureSession.Payload payload(byte[] vertices, int formatId,
                                                       float[] modelView, float[] projection,
                                                       long textureView, int renderedItemId) {
        return new Lane2CaptureSession.Payload(vertices, formatId, 7, modelView, projection,
                textureView, 0L, 0, PackVertexRepack.DrawConstants.NONE, false, renderedItemId);
    }

    // ------------------------------------------------------------- gate

    @Test
    void createIsNullWhileTheGateIsOff() {
        System.clearProperty("facet.debug.handVertexDump");
        assertNull(HandVertexDump.create(),
                "the disarmed state is the absence of the dump");
    }

    @Test
    void createArmsWhenTheGateIsOn() {
        System.setProperty("facet.debug.handVertexDump", "1");
        try {
            assertNotNull(HandVertexDump.create());
        } finally {
            System.clearProperty("facet.debug.handVertexDump");
        }
    }

    @Test
    void sessionCapturesUntouchedWhileDisarmed() {
        System.clearProperty("facet.debug.handVertexDump");
        Lane2CaptureSession session = new Lane2CaptureSession(42L);
        var hand = payload(positionBytes(0.0f, 0.0f, 0.5f), 7, identity(), identity(), 0L, -1);
        long id = session.capture(Lane2CaptureLedger.InputKind.HAND, false, false, 0, false,
                Lane2CaptureLedger.SkySubStage.NONE, hand);
        assertEquals(1L, id);
        assertEquals(hand, session.payload(id));
    }

    @Test
    void sessionCapturesUntouchedWhileArmed() {
        System.setProperty("facet.debug.handVertexDump", "1");
        // A frame window far from this session's frame: the dump stays
        // silent here, and the capture beside it is the assertion.
        System.setProperty("facet.debug.handVertexDumpFrame", "1000000");
        try {
            Lane2CaptureSession session = new Lane2CaptureSession(42L);
            var model = payload(positionBytes(0.0f, 0.0f, 0.5f), 7, identity(), identity(), 0L, -1);
            long id = session.capture(Lane2CaptureLedger.InputKind.MODEL, false, false, 0, false,
                    Lane2CaptureLedger.SkySubStage.NONE, model);
            assertEquals(1L, id);
            assertEquals(model, session.payload(id));
        } finally {
            System.clearProperty("facet.debug.handVertexDump");
            System.clearProperty("facet.debug.handVertexDumpFrame");
        }
    }

    // -------------------------------------------------------- positions

    @Test
    void positionsReadTheLayoutOffsetAndStride() {
        // Format 4 (ITEM): stride 28, position at offset 0. Fill each
        // vertex with a distinct position and junk elsewhere.
        ByteBuffer buffer = ByteBuffer.allocate(3 * 28).order(ByteOrder.LITTLE_ENDIAN);
        for (int v = 0; v < 3; v++) {
            buffer.putFloat(v * 28, 10.0f + v);
            buffer.putFloat(v * 28 + 4, 20.0f + v);
            buffer.putFloat(v * 28 + 8, 30.0f + v);
        }
        float[] positions = HandVertexDump.positions(buffer.array(), 4, 24);
        assertEquals(9, positions.length);
        assertEquals(10.0f, positions[0], EPS);
        assertEquals(21.0f, positions[4], EPS);
        assertEquals(32.0f, positions[8], EPS);
    }

    @Test
    void positionsRespectTheVertexBudget() {
        byte[] bytes = positionBytes(1, 2, 3, 4, 5, 6, 7, 8, 9);
        assertEquals(6, HandVertexDump.positions(bytes, 7, 2).length);
        assertEquals(0, HandVertexDump.positions(bytes, 7, 0).length);
    }

    @Test
    void positionsAreEmptyForAnUnknownFormat() {
        assertEquals(0, HandVertexDump.positions(positionBytes(1, 2, 3), 12, 24).length);
        assertEquals(0, HandVertexDump.positions(new byte[0], 7, 24).length);
    }

    // -------------------------------------------------------- clipStats

    @Test
    void clipStatsCountsTheClipVolumeFacts() {
        byte[] bytes = positionBytes(
                0.5f, -0.5f, 0.5f,   // inside
                2.0f, 0.0f, 0.5f,    // outside on x
                0.0f, 0.0f, -0.5f,   // z below
                0.0f, 0.0f, 1.5f,    // z above
                0.0f, 0.0f, 0.0f);   // inside
        HandVertexDump.ClipStats stats =
                HandVertexDump.clipStats(identity(), identity(), bytes, 7);
        assertEquals(5, stats.n());
        assertEquals(5, stats.wPositive());
        assertEquals(0, stats.wNegative());
        assertEquals(2, stats.inside());
        assertEquals(1, stats.zBelow());
        assertEquals(1, stats.zAbove());
        assertEquals(0, stats.nan());
        assertEquals(0.0f, stats.minX(), EPS);
        assertEquals(2.0f, stats.maxX(), EPS);
        assertEquals(-0.5f, stats.minY(), EPS);
        assertEquals(-0.5f, stats.minZ(), EPS);
        assertEquals(1.5f, stats.maxZ(), EPS);
        assertEquals(0.5f, stats.firstClipX(), EPS);
        assertEquals(1.0f, stats.firstClipW(), EPS);
    }

    @Test
    void clipStatsCountsNegativeW() {
        float[] projection = identity();
        projection[11] = -1.0f; // w = -z
        projection[15] = 0.0f;
        HandVertexDump.ClipStats stats = HandVertexDump.clipStats(
                identity(), projection, positionBytes(0.0f, 0.0f, 1.0f), 7);
        assertEquals(1, stats.wNegative());
        assertEquals(0, stats.wPositive());
        assertEquals(0, stats.inside());
        assertTrue(Float.isNaN(stats.minX()), "no w > 0 vertex, no NDC bounds");
    }

    @Test
    void clipStatsAppliesTheModelViewBeforeTheProjection() {
        float[] modelView = identity();
        modelView[12] = 2.0f; // translate x by +2
        HandVertexDump.ClipStats stats = HandVertexDump.clipStats(
                modelView, identity(), positionBytes(0.0f, 0.0f, 0.5f), 7);
        assertEquals(2.0f, stats.firstClipX(), EPS);
        assertEquals(0, stats.inside(), "translated out of the volume on x");
    }

    @Test
    void clipStatsIsEmptyForAnUnusableMatrix() {
        assertEquals(0, HandVertexDump.clipStats(new float[8], identity(),
                positionBytes(0, 0, 0), 7).n());
        assertEquals(0, HandVertexDump.clipStats(identity(), identity(),
                positionBytes(0, 0, 0), 12).n());
    }

    // ------------------------------------------------------------- seat

    @Test
    void seatLabelFollowsTheTwoHardFacts() {
        assertEquals("model", HandVertexDump.seatOf(Lane2CaptureLedger.InputKind.MODEL, -1));
        assertEquals("model", HandVertexDump.seatOf(Lane2CaptureLedger.InputKind.MODEL, 5));
        assertEquals("item", HandVertexDump.seatOf(Lane2CaptureLedger.InputKind.HAND, 5));
        assertEquals("plain", HandVertexDump.seatOf(Lane2CaptureLedger.InputKind.HAND, -1));
        assertEquals("plain", HandVertexDump.seatOf(Lane2CaptureLedger.InputKind.TESR, -1));
    }

    // ----------------------------------------------------------- config

    @Test
    void configWindowIsHalfOpenAndClamps() {
        HandVertexDump.Config config = HandVertexDump.parseConfig(10, 4, 16, 24);
        assertFalse(config.inWindow(9));
        assertTrue(config.inWindow(10));
        assertTrue(config.inWindow(13));
        assertFalse(config.inWindow(14));
        HandVertexDump.Config clamped = HandVertexDump.parseConfig(0, -1, -2, -3);
        assertEquals(0, clamped.frameCount());
        assertEquals(0, clamped.maxPerKind());
        assertEquals(0, clamped.maxVertices());
        assertFalse(clamped.inWindow(0));
    }

    // --------------------------------------------------------- describe

    @Test
    void describePrintsTheWholeFactSet() {
        var payload = payload(positionBytes(0.25f, 0.5f, 0.75f), 7,
                identity(), identity(), 99L, -1);
        String line = HandVertexDump.describe(
                HandVertexDump.parseConfig(0, 4, 16, 24), 123L, 45L,
                Lane2CaptureLedger.InputKind.MODEL, 12, payload);
        assertTrue(line.startsWith("FACET_HAND_VERTEX_DUMP frame=123 id=45"));
        assertTrue(line.contains("kind=MODEL seat=model"));
        assertTrue(line.contains("boundTex=12 texView=99"));
        assertTrue(line.contains("verts=1"));
        assertTrue(line.contains("pos=[(0.2500,0.5000,0.7500)]"), line);
        assertTrue(line.contains("clip={n=1 wPos=1"), line);
        assertTrue(line.contains("inside=1"), line);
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
        String dump = source("org/soutalab/facet/vulkan/pack/HandVertexDump.java");
        assertTrue(dump.contains("if (!DebugProps.bool(\"facet.debug.handVertexDump\"))"),
                "creation resolves through the shared switch parse");
        assertTrue(dump.contains("facet.debug.handVertexDumpFrame")
                        && dump.contains("facet.debug.handVertexDumpFrames")
                        && dump.contains("facet.debug.handVertexDumpMaxPerKind")
                        && dump.contains("facet.debug.handVertexDumpVertices"),
                "the whole configuration surface is property-driven");
        assertTrue(dump.contains("FACET_HAND_VERTEX_DUMP"),
                "the readout marker exists");
    }

    @Test
    void sessionObservesThroughANullCheckAtTheFunnel() throws IOException {
        String session = source("org/soutalab/facet/vulkan/pack/Lane2CaptureSession.java");
        assertTrue(session.contains("private final HandVertexDump vertexDump = HandVertexDump.create();"),
                "the session holds the dump, or nothing while disarmed");
        assertTrue(session.contains("if (vertexDump != null && !shadowSupplySweepActive)"),
                "the funnel's only armed cost is the null check, and the sweep is excluded");
        assertTrue(session.contains("vertexDump.observe(frameId, id, kind, boundTextureName, payload);"),
                "observation rides the registration itself");
    }
}
