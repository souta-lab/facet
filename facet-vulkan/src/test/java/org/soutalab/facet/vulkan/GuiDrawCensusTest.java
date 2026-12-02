package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-118's GUI draw census, driven through its two testable cores: the projected-bounds
 * accumulator (a synthetic GUI quad under the stored y-down ortho lands on the streak's
 * rectangle; one outside it does not; a quad behind the camera is counted, not measured)
 * and the per-frame ledger (the cap holds, suppression is counted, the frame summary
 * states the totals). The record path itself is exercised through the one seat that needs
 * no GPU: a group with no vertex memory is recorded as bbox=unknown with its fields,
 * never skipped silently.
 */
class GuiDrawCensusTest {

    /** The stored GUI ortho for an 854x480 screen: ndcX = 2x/854 - 1, ndcY = -2y/480 + 1. */
    private static float[] guiMvp() {
        float[] mvp = new float[16];
        mvp[0] = 2.0f / 854.0f;
        mvp[5] = -2.0f / 480.0f;
        mvp[10] = 1.0f;
        mvp[12] = -1.0f;
        mvp[13] = 1.0f;
        mvp[15] = 1.0f;
        return mvp;
    }

    private static final int[] VIEWPORT = {0, 0, 854, 480};

    private static void addQuad(GuiDrawCensus.Bounds bounds, float x0, float y0, float x1, float y1) {
        bounds.add(x0, y0, 0.0f);
        bounds.add(x1, y0, 0.0f);
        bounds.add(x1, y1, 0.0f);
        bounds.add(x0, y1, 0.0f);
    }

    @Test void quadCrossingTheStreakRectIntersects() {
        GuiDrawCensus.Bounds bounds = new GuiDrawCensus.Bounds();
        bounds.reset(guiMvp());
        addQuad(bounds, 530.0f, 20.0f, 570.0f, 190.0f);
        assertTrue(bounds.anyInFront());
        assertEquals(0, bounds.behind());
        float[] px = bounds.pixelBounds(VIEWPORT);
        assertEquals(530.0f, px[0], 0.6f);
        assertEquals(20.0f, px[1], 0.6f);
        assertEquals(570.0f, px[2], 0.6f);
        assertEquals(190.0f, px[3], 0.6f);
        assertTrue(bounds.intersects(VIEWPORT, GuiDrawCensus.RECT));
    }

    @Test void quadOutsideTheStreakRectDoesNotIntersect() {
        GuiDrawCensus.Bounds bounds = new GuiDrawCensus.Bounds();
        bounds.reset(guiMvp());
        addQuad(bounds, 100.0f, 300.0f, 200.0f, 400.0f);
        assertTrue(bounds.anyInFront());
        assertFalse(bounds.intersects(VIEWPORT, GuiDrawCensus.RECT));
    }

    @Test void quadBehindTheCameraIsCountedNotMeasured() {
        float[] mvp = guiMvp();
        mvp[11] = -1.0f; // w = -z: vertices at z = 1 sit behind the camera
        mvp[15] = 0.0f;
        GuiDrawCensus.Bounds bounds = new GuiDrawCensus.Bounds();
        bounds.reset(mvp);
        addQuad(bounds, 530.0f, 20.0f, 570.0f, 190.0f);
        assertFalse(bounds.anyInFront());
        assertEquals(4, bounds.behind());
    }

    @Test void projectMapsAStoredVertexToItsScreenshotPixel() {
        GuiDrawCensus.Bounds bounds = new GuiDrawCensus.Bounds();
        bounds.reset(guiMvp());
        float[] topLeft = bounds.project(530.0f, 20.0f, 0.0f, VIEWPORT);
        float[] bottomRight = bounds.project(570.0f, 190.0f, 0.0f, VIEWPORT);
        assertEquals(530.0f, topLeft[0], 0.6f);
        assertEquals(20.0f, topLeft[1], 0.6f);
        assertEquals(570.0f, bottomRight[0], 0.6f);
        assertEquals(190.0f, bottomRight[1], 0.6f);
    }

    @Test void projectReturnsNullBehindTheCamera() {
        float[] mvp = guiMvp();
        mvp[11] = -1.0f; // w = -z: a vertex at z = 0 sits on the camera plane
        mvp[15] = 0.0f;
        GuiDrawCensus.Bounds bounds = new GuiDrawCensus.Bounds();
        bounds.reset(mvp);
        assertNull(bounds.project(530.0f, 20.0f, 0.0f, VIEWPORT));
    }

    @Test void defaultRectIsTheStreakExtent() {
        assertArrayEquals(new int[] {520, 5, 585, 205}, GuiDrawCensus.RECT);
    }

    @Test void gateIsOffByDefault() {
        assertFalse(GuiDrawCensus.ENABLED);
    }

    @Test void frameLedgerCapHoldsAndSuppressionIsCounted() {
        GuiDrawCensus.FrameLedger ledger = new GuiDrawCensus.FrameLedger();
        assertNull(ledger.roll(100L), "no previous frame, no summary");
        int admitted = 0;
        for (int i = 0; i < 5; i++) {
            ledger.noteHit();
            if (ledger.admit(3)) {
                admitted++;
            }
        }
        assertEquals(3, admitted, "the cap admits exactly maxPerFrame lines");
        assertEquals(5, ledger.hits(), "hits keep counting past the cap");
        String summary = ledger.roll(101L);
        assertTrue(summary.contains("frame=100"), summary);
        assertTrue(summary.contains("hits=5"), summary);
        assertTrue(summary.contains("printed=3"), summary);
        assertTrue(summary.contains("suppressed=2"), summary);
        assertNull(ledger.roll(101L), "same frame again: nothing to report");
    }

    @Test void frameLedgerQuietFrameProducesNoSummary() {
        GuiDrawCensus.FrameLedger ledger = new GuiDrawCensus.FrameLedger();
        assertNull(ledger.roll(7L));
        assertNull(ledger.roll(8L), "a frame with no records stays silent");
    }

    @Test void groupWithoutVertexMemoryIsRecordedAsUnknownWithItsFields() {
        int[] state = {0, 0, 0, 1, 1, 0, 0, 2, 0, 0, 0, 0};
        ImmediateGroup group = new ImmediateGroup(null, new float[16], new float[16],
                6, 42, 0L, state, 0L);
        group.drawMode = org.lwjgl.opengl.GL11.GL_TRIANGLES;
        group.batches = 1;
        PrintStream original = System.out;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            GuiDrawCensus.noteGroup("lane2", 987_654L, group, "test#stack");
        } finally {
            System.setOut(original);
        }
        String line = captured.toString(StandardCharsets.UTF_8);
        assertTrue(line.contains("FACET_GUI_DRAW_CENSUS"), line);
        assertTrue(line.contains("frame=987654"), line);
        assertTrue(line.contains("lane=lane2"), line);
        assertTrue(line.contains("mode=TRIANGLES(4)"), line);
        assertTrue(line.contains("fmt=6"), line);
        assertTrue(line.contains("tex=42"), line);
        assertTrue(line.contains("depthTest=1"), line);
        assertTrue(line.contains("depthWrite=1"), line);
        assertTrue(line.contains("bbox=unknown(noVertexMemory)"), line);
        assertTrue(line.contains("stack=test#stack"), line);
    }
}
